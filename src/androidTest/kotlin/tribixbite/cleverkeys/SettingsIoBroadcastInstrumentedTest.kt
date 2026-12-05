package tribixbite.cleverkeys

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.clipboard.sanitize.SanitizationConfig
import tribixbite.cleverkeys.ui.settings.io.handleCustomRulesPicked
import tribixbite.cleverkeys.ui.settings.io.performFullBackupImport
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The two Settings imports whose success is announced to the running keyboard by a local
 * broadcast (2026-12-04 coverage lane). The JVM tiers cannot reach these: the broadcast builds an
 * `Intent`, an android.jar stub there (`SettingsBackupHandlersTest` / `SettingsClipboardHandlersTest`
 * cover every other branch of the same handlers).
 *
 * - A full-backup restore must tell the keyboard to reload its dictionary
 *   ([BackupRestoreActivity.ACTION_DICTIONARY_IMPORTED]) and show "restored"; without the
 *   broadcast the keyboard keeps typing with the pre-restore words until it restarts.
 * - A custom sanitization-rules import must tell the clipboard service to drop its cached rules
 *   ([SettingsActivity.ACTION_SANITIZATION_RULES_CHANGED]); without it, copied links keep being
 *   cleaned with the old rules.
 *
 * Both run against a real [SettingsActivity] and the real [BackupRestoreManager] with `file:` URIs
 * in the cache directory, and put back what they changed.
 */
@RunWith(AndroidJUnit4::class)
class SettingsIoBroadcastInstrumentedTest {

    @get:Rule
    val compose = createAndroidComposeRule<SettingsActivity>()

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val scratch = File(context.cacheDir, "settings-io-broadcast").apply { mkdirs() }
    private val receivers = mutableListOf<BroadcastReceiver>()

    @After
    fun cleanUp() {
        val lbm = LocalBroadcastManager.getInstance(context)
        receivers.forEach { lbm.unregisterReceiver(it) }
        scratch.deleteRecursively()
    }

    /** A latch released by the first local broadcast of [action]. */
    private fun awaitBroadcast(action: String): CountDownLatch {
        val latch = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) = latch.countDown()
        }
        receivers += receiver
        LocalBroadcastManager.getInstance(context).registerReceiver(receiver, IntentFilter(action))
        return latch
    }

    private fun awaitResultDialog() {
        compose.waitUntil(timeoutMillis = 30_000) { compose.activity.backupRestoreViewModel.showResultDialog }
    }

    @Test
    fun aFullBackupRestoreTellsTheKeyboardToReloadAndSaysRestored() {
        // This device's own backup: restoring it changes nothing the test has to put back.
        val backup = File(scratch, "full.zip")
        val exporter = BackupRestoreManager(context).apply {
            encryptionPolicy = BackupRestoreManager.EncryptionPolicy.UI_PLAINTEXT_OPTOUT
        }
        val exported = exporter.exportFullBackup(Uri.fromFile(backup), compose.activity.prefs)
        assertTrue("the backup to restore was written: ${exported.errorMessage}", exported.success)
        val reload = awaitBroadcast(BackupRestoreActivity.ACTION_DICTIONARY_IMPORTED)

        compose.runOnUiThread { compose.activity.performFullBackupImport(Uri.fromFile(backup)) }

        assertTrue("the keyboard was told to reload", reload.await(30, TimeUnit.SECONDS))
        awaitResultDialog()
        assertEquals(
            compose.activity.getString(R.string.backup_result_full_restored_title),
            compose.activity.backupRestoreViewModel.resultTitle,
        )
    }

    @Test
    fun aCustomRulesImportStoresTheFileAndTellsTheClipboardService() {
        val stored = SanitizationConfig.customFile(context)
        val previous = stored.takeIf { it.exists() }?.readText()
        val prefs = compose.activity.prefs
        val previousUri = prefs.getString("clipboard_custom_rules_uri", null)
        val rules = """{"providers": {"shop": {"urlPattern": "^https?://shop\\.example", "rules": ["ref"]}}}"""
        val picked = File(scratch, "rules.json").apply { writeText(rules) }
        val changed = awaitBroadcast(SettingsActivity.ACTION_SANITIZATION_RULES_CHANGED)

        try {
            compose.runOnUiThread { compose.activity.handleCustomRulesPicked(Uri.fromFile(picked)) }

            assertTrue("the clipboard service was told", changed.await(30, TimeUnit.SECONDS))
            assertEquals(rules, stored.readText())
            assertEquals(Uri.fromFile(picked).toString(), prefs.getString("clipboard_custom_rules_uri", null))
        } finally {
            if (previous != null) stored.writeText(previous) else stored.delete()
            prefs.edit().putString("clipboard_custom_rules_uri", previousUri).commit()
        }
    }
}
