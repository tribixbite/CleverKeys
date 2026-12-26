package tribixbite.cleverkeys

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.net.Uri
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.backup.SettingsImportPlan
import tribixbite.cleverkeys.backup.crypto.BackupCrypto
import tribixbite.cleverkeys.backup.crypto.BackupPassphraseStore
import tribixbite.cleverkeys.backup.crypto.EncryptedBackupFormat
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * A headless settings import that adds keys starting other apps asks on screen and imports only on
 * yes (audit item H-2, 2026-12-25): the real activity, dialog, decryption and import; only the
 * stored backup password is a stand-in. Restores the one setting it writes.
 */
@RunWith(AndroidJUnit4::class)
class BackupRestoreActivityNewIntentsTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val device get() = UiDevice.getInstance(instrumentation)
    private val prefs: SharedPreferences get() = DirectBootAwarePreferences.get_shared_preferences(context)
    private lateinit var dir: File
    private var savedExtraKeys: String? = null
    private val reads = AtomicInteger(0)

    private val password = "new-intents-pass"
    private val extraKeys = """["tab","go:intent:'{\"name\":\"Probe\",\"action\":\"probe.ACTION\",\"packageName\":\"probe.pkg\"}'"]"""

    private inner class FakeStore : BackupPassphraseStore(context) {
        override fun hasPassphrase() = true
        override fun getPassphrase() = password.toCharArray()
        override fun setPassphrase(passphrase: CharArray) {}
        override fun clear() {}
    }

    @Before
    fun setUp() {
        savedExtraKeys = prefs.getString(EXTRA_KEYS, null)
        prefs.edit().remove(EXTRA_KEYS).commit()
        dir = requireNotNull(context.getExternalFilesDir(null)).resolve("new-intents").apply { deleteRecursively(); mkdirs() }
        val store = FakeStore()
        BackupRestoreActivity.testPassphraseStoreOverride = store
        BackupRestoreActivity.testManagerOverride = object : BackupRestoreManager(context, passphraseStore = store) {
            override fun buildSettingsImportPlan(uri: Uri, prefs: SharedPreferences): SettingsImportPlan {
                reads.incrementAndGet()
                return super.buildSettingsImportPlan(uri, prefs)
            }
        }
        BackupRestoreActivity.resetHeadlessRateLimitForTest()
    }

    @After
    fun tearDown() {
        BackupRestoreActivity.testManagerOverride = null
        BackupRestoreActivity.testPassphraseStoreOverride = null
        BackupRestoreActivity.resetHeadlessRateLimitForTest()
        prefs.edit().putString(EXTRA_KEYS, savedExtraKeys).commit()
        dir.deleteRecursively()
    }

    private fun importOf(keys: String): Intent {
        val container = BackupCrypto.encrypt(
            """{"metadata":{},"preferences":{"$EXTRA_KEYS":$keys}}""".toByteArray(), password.toCharArray(),
            EncryptedBackupFormat.SETTINGS_JSON, System.currentTimeMillis(),
        )
        val file = File(dir, "${System.nanoTime()}.ckenc").apply { writeBytes(container) }
        return Intent(context, BackupRestoreActivity::class.java)
            .setAction(BackupRestoreActivity.ACTION_IMPORT_SETTINGS).setData(Uri.fromFile(file))
    }

    private fun awaitQuestion() {
        assertNotNull(
            "the question lists what the key starts",
            device.wait(Until.findObject(By.textContains("probe.ACTION")), TIMEOUT_MS),
        )
        assertEquals("nothing is written before the answer", null, prefs.getString(EXTRA_KEYS, null))
    }

    private fun tapImport() {
        val button = device.wait(
            Until.findObject(By.text(context.getString(R.string.backup_intents_import))), TIMEOUT_MS,
        )
        assertNotNull("the import button", button)
        // Compose puts the disabled state on the button around the text.
        val clickable = generateSequence(button) { it.parent }.first { it.isClickable }
        assertTrue("the button takes taps after the reading time", clickable.wait(Until.enabled(true), TIMEOUT_MS))
        clickable.click()
    }

    private fun awaitEnd(scenario: ActivityScenario<BackupRestoreActivity>) {
        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        while (scenario.state != Lifecycle.State.DESTROYED && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertEquals("the activity ends", Lifecycle.State.DESTROYED, scenario.state)
    }

    private fun imported() = prefs.getString(EXTRA_KEYS, null).orEmpty().contains("probe.ACTION")

    @Test
    fun aYesImportsWhatWasReadOnce() {
        ActivityScenario.launch<BackupRestoreActivity>(importOf(extraKeys)).use { scenario ->
            awaitQuestion()
            tapImport()
            awaitEnd(scenario)
        }
        assertTrue(imported())
        assertEquals("the file is read once", 1, reads.get())
    }

    @Test
    fun cancelImportsNothing() {
        ActivityScenario.launch<BackupRestoreActivity>(importOf(extraKeys)).use { scenario ->
            awaitQuestion()
            device.findObject(By.text(context.getString(R.string.common_cancel))).click()
            awaitEnd(scenario)
        }
        assertFalse(prefs.contains(EXTRA_KEYS))
    }

    @Test
    fun backImportsNothing() {
        ActivityScenario.launch<BackupRestoreActivity>(importOf(extraKeys)).use { scenario ->
            awaitQuestion()
            device.pressBack()
            awaitEnd(scenario)
        }
        assertFalse(prefs.contains(EXTRA_KEYS))
    }

    @Test
    fun leavingTheScreenImportsNothing() {
        ActivityScenario.launch<BackupRestoreActivity>(importOf(extraKeys)).use { scenario ->
            awaitQuestion()
            device.pressHome()
            awaitEnd(scenario)
        }
        assertFalse(prefs.contains(EXTRA_KEYS))
    }

    @Test
    fun theQuestionSurvivesARotation() {
        // Turned back while the question is still on screen, not after the activity ended: with the
        // portrait launcher in front, API 35 and 36 kept the window manager's lock on landscape
        // (userRotation=1 in its log) although the setting read 0 again, and every later screen of
        // the shard opened in landscape (2026-12-26). UserRotation cannot see that: the launcher
        // itself is upright.
        val rotation = UserRotation({ device.executeShellCommand(it).trim() }, ::displayOrientation, ::within, TAG)
        ActivityScenario.launch<BackupRestoreActivity>(importOf(extraKeys)).use { scenario ->
            try {
                awaitQuestion()
                rotation.requirePortrait()
                rotation.toLandscape()
                device.waitForIdle()
                awaitQuestion()
                rotation.restore()
                device.waitForIdle()
                awaitQuestion()
                tapImport()
                awaitEnd(scenario)
            } finally {
                rotation.restore()
            }
        }
        assertTrue(imported())
        assertEquals(1, reads.get())
    }

    private fun displayOrientation(): Int =
        if (device.displayWidth < device.displayHeight) Configuration.ORIENTATION_PORTRAIT
        else Configuration.ORIENTATION_LANDSCAPE

    private fun within(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            if (System.currentTimeMillis() >= deadline) return false
            Thread.sleep(50)
        }
        return true
    }

    /** Well past the 2 s spacing, so it is the open question that refuses the second import. */
    @Test
    fun aSecondImportIsRefusedWhileOneAsks() {
        ActivityScenario.launch<BackupRestoreActivity>(importOf(extraKeys)).use { scenario ->
            awaitQuestion()
            BackupRestoreActivity.resetHeadlessRateLimitForTest()
            context.startActivity(importOf("""["esc"]""").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Thread.sleep(2_000)
            assertEquals("only the first file was read", 1, reads.get())
            assertFalse("nothing is written", prefs.contains(EXTRA_KEYS))
            if (scenario.state != Lifecycle.State.DESTROYED) scenario.onActivity { it.finish() }
        }
    }

    @Test
    fun aBackupWithoutSuchKeysIsImportedWithoutAQuestion() {
        ActivityScenario.launch<BackupRestoreActivity>(importOf("""["esc"]""")).use { awaitEnd(it) }
        assertEquals("""["esc"]""", prefs.getString(EXTRA_KEYS, null))
    }

    private companion object {
        const val TAG = "NewIntentsTest"
        const val EXTRA_KEYS = "custom_extra_keys"
        const val TIMEOUT_MS = 15_000L
    }
}
