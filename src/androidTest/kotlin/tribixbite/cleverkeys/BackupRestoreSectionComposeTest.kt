package tribixbite.cleverkeys

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.backup.BackupExportNaming
import tribixbite.cleverkeys.backup.crypto.BackupPassphraseStore
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale

/**
 * Settings → "Backup & Restore" (`BackupRestoreSection`): each button opens the system file picker
 * the user expects, and the "Export unencrypted…" opt-out does what its dialog promises.
 *
 * No real picker opens: an [Instrumentation.ActivityMonitor] answers every create/open-document
 * request in-process (cancelled, or with a `content://` Uri), and the section's manager is a
 * recording fake installed through [SettingsActivity.testBackupRestoreManagerOverride].
 *
 * Pinned:
 *  - The ten buttons: each export asks the picker to CREATE the right file name and type, each
 *    import to OPEN the right types (a miswired button would write a clipboard file where the user
 *    asked for settings, or offer a picker the file cannot be chosen in).
 *  - With a backup password, exports are offered as `<name>.ckenc` (ARC-035), and the opt-out is
 *    shown; without one, it is not.
 *  - Opt-out Cancel leaves the next export encrypted.
 *  - Opt-out confirm arms ONE plaintext export (plain name, UI_PLAINTEXT_OPTOUT policy), after
 *    which the offer label returns and the next export is encrypted again.
 */
@RunWith(AndroidJUnit4::class)
class BackupRestoreSectionComposeTest {

    /** Policies the fake saw at each settings export, in order. */
    private val exportPolicies: MutableList<BackupRestoreManager.EncryptionPolicy> =
        Collections.synchronizedList(mutableListOf())

    private class RecordingManager(
        context: Context,
        private val policies: MutableList<BackupRestoreManager.EncryptionPolicy>,
    ) : BackupRestoreManager(context) {
        override fun exportConfig(uri: Uri, prefs: SharedPreferences): Int {
            policies.add(encryptionPolicy)
            return EXPORT_COUNT
        }
    }

    init {
        // Installed before the rule launches the activity (see BackupRestoreActivityImportPreviewTest).
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        BackupPassphraseStore(ctx).clear()
        SettingsActivity.testBackupRestoreManagerOverride = RecordingManager(ctx, exportPolicies)
    }

    @get:Rule
    val composeRule = createAndroidComposeRule<SettingsActivity>()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private fun text(id: Int) = context.getString(id)

    /** Picker requests seen, and whether the next one is answered with a file. */
    private val pickerRequests: MutableList<Intent> = Collections.synchronizedList(mutableListOf())
    @Volatile private var answerWithFile = false

    private val pickerMonitor = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            if (intent.action != Intent.ACTION_CREATE_DOCUMENT && intent.action != Intent.ACTION_OPEN_DOCUMENT) {
                return null
            }
            pickerRequests.add(Intent(intent))
            return if (answerWithFile) {
                Instrumentation.ActivityResult(Activity.RESULT_OK, Intent().setData(Uri.parse("content://test/backup")))
            } else {
                Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
    }

    @Before
    fun setUp() {
        instrumentation.addMonitor(pickerMonitor)
        composeRule.runOnUiThread { composeRule.activity.backupRestoreSectionExpanded = true }
        composeRule.waitForIdle()
    }

    @After
    fun tearDown() {
        instrumentation.removeMonitor(pickerMonitor)
        BackupPassphraseStore(context).clear()
        SettingsActivity.testBackupRestoreManagerOverride = null
    }

    /** What the Backup Password block does on Set: store it, and tell the Activity. */
    private fun setBackupPassword() {
        BackupPassphraseStore(context).setPassphrase("section-test-pass".toCharArray())
        composeRule.runOnUiThread { composeRule.activity.backupPasswordSet = true }
        composeRule.waitForIdle()
    }

    /** Tap [labelRes] and return the picker request it made. */
    private fun tapForPicker(labelRes: Int): Intent {
        val before = pickerRequests.size
        composeRule.onNodeWithText(text(labelRes)).performScrollTo().performClick()
        composeRule.waitUntil(5_000) { pickerRequests.size > before }
        composeRule.waitForIdle()
        return pickerRequests[before]
    }

    private fun assertCreates(request: Intent, fileName: String, mime: String) {
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, request.action)
        assertEquals(fileName, request.getStringExtra(Intent.EXTRA_TITLE))
        assertEquals(mime, request.type)
    }

    private fun assertOpens(request: Intent, mime: String) {
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.action)
        val types = request.getStringArrayExtra(Intent.EXTRA_MIME_TYPES).orEmpty().toList()
        assertTrue("$mime missing from $types", mime in types)
    }

    private fun dialogButton(labelRes: Int) =
        composeRule.onNode(hasText(text(labelRes)) and hasAnyAncestor(isDialog()))

    @Test
    fun eachButtonOpensTheMatchingPicker() {
        assertCreates(tapForPicker(R.string.backup_section_export_config), "cleverkeys-config.json", "application/json")
        assertOpens(tapForPicker(R.string.backup_section_import_config), "application/json")
        assertCreates(tapForPicker(R.string.backup_section_export_dict), "cleverkeys-dictionary.json", "application/json")
        assertOpens(tapForPicker(R.string.backup_section_import_dict), "application/json")
        assertCreates(tapForPicker(R.string.backup_section_export_clip), "cleverkeys-clipboard.json", "application/json")
        assertOpens(tapForPicker(R.string.backup_section_import_clip), "application/json")
        assertCreates(tapForPicker(R.string.backup_section_export_zip), "cleverkeys-clipboard-full.zip", "application/zip")
        assertOpens(tapForPicker(R.string.backup_section_import_zip), "application/zip")

        val day = { SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) }
        val dayBefore = day()
        val full = tapForPicker(R.string.backup_section_export_full)
        // Named for the day it was made (#142); either side of a midnight the tap straddled.
        val title = full.getStringExtra(Intent.EXTRA_TITLE)
        assertTrue(
            "dated full-backup name, got $title",
            title in setOf("cleverkeys_full_backup_$dayBefore.zip", "cleverkeys_full_backup_${day()}.zip"),
        )
        assertCreates(full, title!!, "application/zip")
        assertOpens(tapForPicker(R.string.backup_section_import_full), "application/zip")

        assertTrue("a cancelled picker exports nothing", exportPolicies.isEmpty())
    }

    @Test
    fun withoutAPasswordThereIsNoUnencryptedOptOut() {
        composeRule.onNodeWithText(text(R.string.backup_section_export_config)).performScrollTo()
        composeRule.onNodeWithText(text(R.string.backup_section_plaintext_offer)).assertDoesNotExist()
    }

    @Test
    fun withAPasswordExportsAreOfferedEncrypted() {
        setBackupPassword()
        val ckenc = BackupExportNaming.CKENC_SUFFIX
        val mime = BackupExportNaming.CKENC_MIME
        assertCreates(tapForPicker(R.string.backup_section_export_config), "cleverkeys-config.json$ckenc", mime)
        assertCreates(tapForPicker(R.string.backup_section_export_dict), "cleverkeys-dictionary.json$ckenc", mime)
        assertCreates(tapForPicker(R.string.backup_section_export_clip), "cleverkeys-clipboard.json$ckenc", mime)
        composeRule.onNodeWithText(text(R.string.backup_section_plaintext_offer)).performScrollTo().assertExists()
    }

    @Test
    fun cancellingTheOptOutLeavesTheNextExportEncrypted() {
        setBackupPassword()
        composeRule.onNodeWithText(text(R.string.backup_section_plaintext_offer)).performScrollTo().performClick()
        composeRule.onNodeWithText(text(R.string.backup_section_plaintext_dialog_title)).assertExists()
        dialogButton(R.string.common_cancel).performClick()

        composeRule.onNodeWithText(text(R.string.backup_section_plaintext_armed)).assertDoesNotExist()
        answerWithFile = true
        val request = tapForPicker(R.string.backup_section_export_config)
        assertEquals("cleverkeys-config.json${BackupExportNaming.CKENC_SUFFIX}", request.getStringExtra(Intent.EXTRA_TITLE))
        composeRule.waitUntil(5_000) { exportPolicies.isNotEmpty() }
        assertEquals(listOf(BackupRestoreManager.EncryptionPolicy.UI_DEFAULT), exportPolicies.toList())
    }

    @Test
    fun theOptOutArmsExactlyOnePlaintextExport() {
        setBackupPassword()
        composeRule.onNodeWithText(text(R.string.backup_section_plaintext_offer)).performScrollTo().performClick()
        dialogButton(R.string.backup_section_plaintext_dialog_confirm).performClick()
        composeRule.onNodeWithText(text(R.string.backup_section_plaintext_armed)).performScrollTo().assertExists()

        answerWithFile = true
        val first = tapForPicker(R.string.backup_section_export_config)
        assertCreates(first, "cleverkeys-config.json", "application/json")
        composeRule.waitUntil(5_000) { exportPolicies.size == 1 }
        assertEquals(BackupRestoreManager.EncryptionPolicy.UI_PLAINTEXT_OPTOUT, exportPolicies[0])

        // The result dialog reports the count; the armed label is over.
        val exported = context.getString(R.string.backup_result_settings_exported, EXPORT_COUNT)
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText(exported, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        dialogButton(R.string.common_ok).performClick()
        composeRule.onNodeWithText(text(R.string.backup_section_plaintext_armed)).assertDoesNotExist()
        composeRule.onNodeWithText(text(R.string.backup_section_plaintext_offer)).performScrollTo().assertExists()

        val second = tapForPicker(R.string.backup_section_export_config)
        assertEquals("cleverkeys-config.json${BackupExportNaming.CKENC_SUFFIX}", second.getStringExtra(Intent.EXTRA_TITLE))
        composeRule.waitUntil(5_000) { exportPolicies.size == 2 }
        assertEquals(BackupRestoreManager.EncryptionPolicy.UI_DEFAULT, exportPolicies[1])
    }

    private companion object {
        const val EXPORT_COUNT = 7
    }
}
