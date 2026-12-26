package tribixbite.cleverkeys.ui.settings.io

import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.BackupRestoreManager
import tribixbite.cleverkeys.BackupRestoreManager.EncryptionPolicy
import tribixbite.cleverkeys.DirectBootAwarePreferences
import tribixbite.cleverkeys.EncryptedImportKind
import tribixbite.cleverkeys.IoFailureReason
import tribixbite.cleverkeys.PendingPassphraseImport
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.backup.BackupExportName
import tribixbite.cleverkeys.backup.BackupSection
import tribixbite.cleverkeys.backup.LegacyWordExclusions
import tribixbite.cleverkeys.backup.SettingsImportPlan
import tribixbite.cleverkeys.backup.ShortSwipeImportMode
import tribixbite.cleverkeys.backup.crypto.BackupPassphraseStore
import tribixbite.cleverkeys.ui.settings.io.SettingsActivityHarness.Companion.str
import tribixbite.cleverkeys.ui.settings.loadCurrentSettings
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Backup & Restore's settings and full-backup handlers (`SettingsBackupHandlers.kt`, 2026-12-04
 * coverage lane; 19.8 % of lines before). What a user depends on here:
 *
 * - an export honours the encryption choice (the "Export unencrypted…" opt-out, else encrypt when
 *   a password is set), and the picker is seeded with the name the file will really have;
 * - an import starts from the stored password, while a retry keeps the one just typed;
 * - an encrypted file asks for a password only when a password can help, and remembers which
 *   import and which file to retry; a newer-version or damaged file says so instead;
 * - every failure dialog names a localized reason, never the exception's developer text;
 * - a restore that failed pushes nothing to protected storage and reloads nothing;
 * - the result dialogs report what was and was not included (private entries, failed sections).
 *
 * See [SettingsActivityHarness] for what is real and what is mocked.
 */
class SettingsBackupHandlersTest {

    private lateinit var dir: File
    private lateinit var h: SettingsActivityHarness

    @Before
    fun setup() {
        dir = Files.createTempDirectory("ck-backup-handlers").toFile()
        h = SettingsActivityHarness(dir)
        SettingsActivityHarness.drainTrackers()
    }

    @After
    fun teardown() {
        SettingsActivityHarness.drainTrackers()
        unmockkAll()
        dir.deleteRecursively()
    }

    private val vm get() = h.vm

    private fun assertFailureDialog(titleRes: Int, bodyRes: Int, reason: IoFailureReason) {
        assertThat(vm.showResultDialog).isTrue()
        assertThat(vm.resultTitle).isEqualTo(str(titleRes))
        assertThat(vm.resultMessage).isEqualTo(str(bodyRes, str(reason.messageRes)))
    }

    // ─── Settings export ─────────────────────────────────────────────────

    @Test
    fun aSettingsExportReportsTheCountAndTheFileName() {
        val uri = h.document("cleverkeys-config.json")
        every { h.manager.exportConfig(uri, h.prefs) } returns 42

        h.activity.performConfigExport(uri)
        h.finish()

        assertThat(vm.showResultDialog).isTrue()
        assertThat(vm.resultTitle).isEqualTo(str(R.string.backup_result_export_success_title))
        assertThat(vm.resultMessage).isEqualTo(
            paragraphs(
                str(R.string.backup_result_settings_exported, 42),
                str(R.string.common_file_name, "cleverkeys-config.json"),
                str(R.string.backup_result_config_export_hint),
            )
        )
    }

    @Test
    fun anExportSetsItsEncryptionPolicyBeforeWritingAnything() {
        val uri = h.document("a.json")

        h.activity.performConfigExport(uri, plaintextOptOut = true)
        h.finish()
        h.activity.performConfigExport(uri)
        h.finish()

        verifyOrder {
            h.manager.encryptionPolicy = EncryptionPolicy.UI_PLAINTEXT_OPTOUT
            h.manager.exportConfig(uri, h.prefs)
            h.manager.encryptionPolicy = EncryptionPolicy.UI_DEFAULT
            h.manager.exportConfig(uri, h.prefs)
        }
    }

    @Test
    fun aFailedExportShowsTheLocalizedReasonNotTheExceptionText() {
        val uri = h.document("a.json")
        every { h.manager.exportConfig(uri, h.prefs) } throws
            IOException("write failed: ENOSPC (No space left on device)")

        h.activity.performConfigExport(uri)
        h.finish()

        assertFailureDialog(
            R.string.backup_result_export_failed_title, R.string.backup_result_config_export_failed,
            IoFailureReason.OUT_OF_SPACE,
        )
        assertThat(vm.resultMessage).doesNotContain("ENOSPC")
    }

    // ─── Picker names ────────────────────────────────────────────────────

    private fun passphrase(set: Boolean, optOutArmed: Boolean = false) {
        val store = mockk<BackupPassphraseStore> { every { hasPassphrase() } returns set }
        every { h.activity.backupPassphraseStore } returns store
        every { h.activity.pendingPlaintextExport } returns optOutArmed
    }

    @Test
    fun theFullBackupPickerOffersTodaysDatedNameEncryptedWhenAPasswordIsSet() {
        val launcher = mockk<ActivityResultLauncher<BackupExportName>>(relaxed = true)
        every { h.activity.fullBackupExportLauncher } returns launcher
        val offered = mutableListOf<BackupExportName>()
        every { launcher.launch(capture(offered)) } returns Unit
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

        passphrase(set = true)
        h.activity.exportFullBackup()
        passphrase(set = true, optOutArmed = true)
        h.activity.exportFullBackup()
        passphrase(set = false)
        h.activity.exportFullBackup()

        assertThat(offered).containsExactly(
            BackupExportName("cleverkeys_full_backup_$today.zip.ckenc", "application/octet-stream"),
            BackupExportName("cleverkeys_full_backup_$today.zip", "application/zip"),
            BackupExportName("cleverkeys_full_backup_$today.zip", "application/zip"),
        ).inOrder()
    }

    @Test
    fun theSettingsPickersOfferThePlainNameAndAcceptEncryptedFiles() {
        passphrase(set = false)
        val configOut = mockk<ActivityResultLauncher<BackupExportName>>(relaxed = true)
        val configIn = mockk<ActivityResultLauncher<Array<String>>>(relaxed = true)
        val fullIn = mockk<ActivityResultLauncher<Array<String>>>(relaxed = true)
        every { h.activity.configExportLauncher } returns configOut
        every { h.activity.configImportLauncher } returns configIn
        every { h.activity.fullBackupImportLauncher } returns fullIn
        val configTypes = slot<Array<String>>()
        val fullTypes = slot<Array<String>>()
        every { configIn.launch(capture(configTypes)) } returns Unit
        every { fullIn.launch(capture(fullTypes)) } returns Unit

        h.activity.exportConfiguration()
        h.activity.importConfiguration()
        h.activity.importFullBackup()

        // No password: a plaintext export, named and typed as JSON.
        verify { configOut.launch(BackupExportName("cleverkeys-config.json", "application/json")) }
        // An encrypted backup is application/octet-stream: without "*/*" the picker greys it out.
        assertThat(configTypes.captured.toList()).containsExactly("application/json", "*/*")
        assertThat(fullTypes.captured.toList())
            .containsExactly("application/zip", "application/x-zip-compressed", "*/*")
    }

    @Test
    fun aPickerThatCannotOpenSaysWhyInAToast() {
        passphrase(set = false)
        val launcher = mockk<ActivityResultLauncher<BackupExportName>>()
        every { h.activity.configExportLauncher } returns launcher
        every { launcher.launch(any()) } throws SecurityException("Permission Denial: no picker")

        h.activity.exportConfiguration()

        verify {
            android.widget.Toast.makeText(
                h.activity,
                str(R.string.common_file_picker_failed, str(IoFailureReason.PERMISSION_DENIED.messageRes)),
                android.widget.Toast.LENGTH_SHORT,
            )
        }
    }

    // ─── Settings import and the passphrase prompt ───────────────────────

    private fun plan(nothingToImport: Boolean): SettingsImportPlan =
        mockk { every { hasNothingToImport } returns nothingToImport }

    @Test
    fun anImportIdenticalToTheCurrentSettingsSaysNoChangesAndOpensNoPreview() {
        val uri = h.document("same.json")
        every { h.manager.buildSettingsImportPlan(uri, h.prefs) } returns plan(nothingToImport = true)

        h.activity.performConfigImport(uri)
        h.finish()

        assertThat(vm.settingsPreviewPlan).isNull()
        assertThat(vm.resultTitle).isEqualTo(str(R.string.backup_result_no_changes_title))
        assertThat(vm.resultMessage).isEqualTo(str(R.string.backup_result_settings_no_changes))
    }

    @Test
    fun anImportWithChangesOpensThePreviewAndAppliesNothingYet() {
        val uri = h.document("new.json")
        val changes = plan(nothingToImport = false)
        every { h.manager.buildSettingsImportPlan(uri, h.prefs) } returns changes

        h.activity.performConfigImport(uri)
        h.finish()

        assertThat(vm.settingsPreviewPlan).isSameInstanceAs(changes)
        assertThat(vm.showResultDialog).isFalse()
        verify(exactly = 0) { h.manager.applySettingsImportPlan(any(), any(), any(), any(), any(), any(), any()) }
    }

    @Test
    fun aFirstImportClearsAnyTypedPasswordBeforeReading() {
        val uri = h.document("a.json")
        every { h.manager.buildSettingsImportPlan(uri, h.prefs) } returns plan(nothingToImport = true)

        h.activity.performConfigImport(uri)
        h.finish()

        verifyOrder {
            h.manager.encryptionPolicy = EncryptionPolicy.UI_DEFAULT
            h.manager.setImportPassphraseOverride(null)
            h.manager.buildSettingsImportPlan(uri, h.prefs)
        }
    }

    @Test
    fun anEncryptedFileWithNoStoredPasswordAsksForOneAndRemembersTheFile() {
        val uri = h.document("a.json.ckenc")
        every { h.manager.buildSettingsImportPlan(uri, h.prefs) } throws
            BackupRestoreManager.BackupDecryptException("no password", reason = IoFailureReason.NO_BACKUP_PASSWORD)

        h.activity.performConfigImport(uri)
        h.finish()

        assertThat(vm.pendingPassphraseImport).isEqualTo(PendingPassphraseImport(EncryptedImportKind.SETTINGS, uri))
        assertThat(vm.passphrasePromptError).isNull()
        assertThat(vm.showResultDialog).isFalse()
    }

    @Test
    fun aRetryUsesTheTypedPasswordAndAWrongOneAsksAgainWithTheError() {
        val uri = h.document("a.json.ckenc")
        every { h.manager.buildSettingsImportPlan(uri, h.prefs) } throws
            BackupRestoreManager.BackupDecryptException("tag mismatch")  // WRONG_PASSWORD_OR_CORRUPT
        val typed = "hunter2".toCharArray()

        h.activity.retryEncryptedImport(PendingPassphraseImport(EncryptedImportKind.SETTINGS, uri), typed)
        h.finish()

        verifyOrder {
            h.manager.setImportPassphraseOverride(typed)
            h.manager.buildSettingsImportPlan(uri, h.prefs)
        }
        verify(exactly = 0) { h.manager.setImportPassphraseOverride(null) }
        assertThat(vm.pendingPassphraseImport).isEqualTo(PendingPassphraseImport(EncryptedImportKind.SETTINGS, uri))
        assertThat(vm.passphrasePromptError).isEqualTo(str(IoFailureReason.WRONG_PASSWORD_OR_CORRUPT.messageRes))
    }

    @Test
    fun anEncryptedFileNoPasswordCanOpenFailsInsteadOfPromptingForever() {
        val uri = h.document("future.json.ckenc")
        every { h.manager.buildSettingsImportPlan(uri, h.prefs) } throws
            BackupRestoreManager.BackupDecryptException("format 9", reason = IoFailureReason.NEWER_VERSION)

        h.activity.performConfigImport(uri)
        h.finish()

        assertThat(vm.pendingPassphraseImport).isNull()
        assertFailureDialog(
            R.string.backup_result_import_failed_title, R.string.backup_result_read_backup_failed,
            IoFailureReason.NEWER_VERSION,
        )
    }

    @Test
    fun aDamagedSettingsFileShowsTheFormatReason() {
        val uri = h.document("broken.json")
        every { h.manager.buildSettingsImportPlan(uri, h.prefs) } throws
            Exception("Import failed", java.util.zip.ZipException("bad entry"))

        h.activity.performConfigImport(uri)
        h.finish()

        assertThat(vm.pendingPassphraseImport).isNull()
        assertFailureDialog(
            R.string.backup_result_import_failed_title, R.string.backup_result_read_backup_failed,
            IoFailureReason.INVALID_FORMAT,
        )
    }

    @Test
    fun aRetryRunsTheImportItWasShownForOnTheSameFile() {
        val typed = "pw".toCharArray()
        val clip = h.document("clip.json.ckenc")
        val zip = h.document("clip.zip.ckenc")
        val full = h.document("full.zip.ckenc")
        every { h.manager.importClipboardHistory(clip) } returns BackupRestoreManager.ClipboardImportResult()
        every { h.manager.importClipboardHistoryZip(zip) } returns BackupRestoreManager.ClipboardImportResult()
        every { h.manager.importFullBackup(full, h.prefs, any()) } returns fullImport(success = false)

        h.activity.retryEncryptedImport(PendingPassphraseImport(EncryptedImportKind.CLIPBOARD, clip), typed)
        h.finish()
        h.activity.retryEncryptedImport(PendingPassphraseImport(EncryptedImportKind.CLIPBOARD_ZIP, zip), typed)
        h.finish()
        h.activity.retryEncryptedImport(PendingPassphraseImport(EncryptedImportKind.FULL_BACKUP, full), typed)
        h.finish()

        verifyOrder {
            h.manager.setImportPassphraseOverride(typed)
            h.manager.importClipboardHistory(clip)
            h.manager.setImportPassphraseOverride(typed)
            h.manager.importClipboardHistoryZip(zip)
            h.manager.setImportPassphraseOverride(typed)
            h.manager.importFullBackup(full, h.prefs, any())
        }
        verify(exactly = 0) {
            h.manager.importClipboardHistory(neq(clip))
            h.manager.importClipboardHistoryZip(neq(zip))
            h.manager.setImportPassphraseOverride(null)
        }
    }

    // ─── Applying a previewed settings import ────────────────────────────

    @Test
    fun appliedSettingsAreCopiedForDirectBootAndShown() {
        val p = plan(nothingToImport = false)
        val result = BackupRestoreManager.ImportResult(importedCount = 3)
        every {
            h.manager.applySettingsImportPlan(p, setOf("x"), ShortSwipeImportMode.MERGE, h.prefs, ShortSwipeImportMode.SKIP, any(), any())
        } returns result

        h.activity.applyPlannedSettings(p, setOf("x"), ShortSwipeImportMode.MERGE, ShortSwipeImportMode.SKIP)
        h.finish()

        verifyOrder {
            h.manager.applySettingsImportPlan(p, setOf("x"), ShortSwipeImportMode.MERGE, h.prefs, ShortSwipeImportMode.SKIP, LegacyWordExclusions.NONE, any())
            DirectBootAwarePreferences.copy_preferences_to_protected_storage(h.appContext, h.prefs)
            h.activity.loadCurrentSettings()
        }
        assertThat(vm.resultTitle).isEqualTo(str(R.string.backup_result_import_success_title))
    }

    @Test
    fun aFailedApplyStillReloadsWhatIsStoredButCopiesNothing() {
        val p = plan(nothingToImport = false)
        every { h.manager.applySettingsImportPlan(any(), any(), any(), any(), any(), any(), any()) } throws
            IOException("commit failed")

        h.activity.applyPlannedSettings(p, emptySet(), ShortSwipeImportMode.SKIP, ShortSwipeImportMode.SKIP)
        h.finish()

        verify(exactly = 0) { DirectBootAwarePreferences.copy_preferences_to_protected_storage(any(), any()) }
        verify(exactly = 1) { h.activity.loadCurrentSettings() }
        assertFailureDialog(
            R.string.backup_result_import_failed_title, R.string.backup_result_apply_settings_failed,
            IoFailureReason.READ_WRITE,
        )
    }

    // ─── Full backup ─────────────────────────────────────────────────────

    private fun fullExport(
        success: Boolean = true,
        privateSkipped: Int = 0,
        totalBytes: Long = 0,
        failedSections: Set<BackupSection> = emptySet(),
        errorReason: IoFailureReason? = null,
    ) = BackupRestoreManager.FullBackupResult(
        success = success, configIncluded = true, dictionaryCount = 2, clipboardEntryCount = 17,
        mediaFileCount = 4, totalBytes = totalBytes, privateSkipped = privateSkipped,
        errorReason = errorReason, failedSections = failedSections,
    )

    private fun fullImport(success: Boolean, errorReason: IoFailureReason? = null) =
        BackupRestoreManager.FullBackupImportResult(
            success = success, configImported = success, configKeysApplied = 0, customWordsImported = 0,
            disabledWordsImported = 0, clipboardEntriesImported = 0, clipboardEntriesSkipped = 0,
            mediaFilesRestored = 0, errorReason = errorReason,
        )

    @Test
    fun aFullBackupReportsEachSectionAndWarnsOnlyWhenSomethingWasLeftOut() {
        val uri = h.document("full.zip")
        every { h.manager.exportFullBackup(uri, h.prefs) } returns fullExport()

        h.activity.performFullBackupExport(uri)
        h.finish()

        val clean = vm.resultMessage
        assertThat(vm.resultTitle).isEqualTo(str(R.string.backup_result_full_backup_success_title))
        assertThat(clean).contains(str(R.string.common_file_name, "full.zip"))
        assertThat(clean).contains(str(R.string.backup_result_full_config_included))
        assertThat(clean).contains(str(R.string.backup_result_full_dictionary_languages, 2))
        assertThat(clean).contains(str(R.string.backup_result_full_clipboard_entries, 17))
        assertThat(clean).contains(str(R.string.backup_result_full_media_files, 4))
        assertThat(clean).doesNotContain("#${R.string.backup_result_full_bytes_streamed}")
        assertThat(clean).doesNotContain("#${R.plurals.backup_result_private_excluded_full_backup}")
        assertThat(clean).doesNotContain("#${R.string.backup_result_sections_missing}")

        every { h.manager.exportFullBackup(uri, h.prefs) } returns
            fullExport(privateSkipped = 3, totalBytes = 5000, failedSections = setOf(BackupSection.CLIPBOARD_MEDIA))
        h.activity.performFullBackupExport(uri, plaintextOptOut = true)
        h.finish()

        val gaps = vm.resultMessage
        assertThat(gaps).contains(str(R.string.backup_result_full_bytes_streamed, 5000L))
        assertThat(gaps).contains(str(R.plurals.backup_result_private_excluded_full_backup, 3))
        assertThat(gaps).contains(
            str(R.string.backup_result_sections_missing, str(BackupSection.CLIPBOARD_MEDIA.labelRes))
        )
    }

    @Test
    fun aFullBackupThatReportsFailureShowsItsReasonNotSuccess() {
        val uri = h.document("full.zip")
        every { h.manager.exportFullBackup(uri, h.prefs) } returns
            fullExport(success = false, errorReason = IoFailureReason.PERMISSION_DENIED)

        h.activity.performFullBackupExport(uri)
        h.finish()

        assertFailureDialog(
            R.string.backup_result_full_backup_failed_title, R.string.backup_result_full_backup_write_failed,
            IoFailureReason.PERMISSION_DENIED,
        )
    }

    @Test
    fun aFailedRestoreTouchesNeitherProtectedStorageNorTheShownSettings() {
        val uri = h.document("full.zip")
        every { h.manager.importFullBackup(uri, h.prefs, any()) } returns
            fullImport(success = false, errorReason = IoFailureReason.INVALID_FORMAT)

        h.activity.performFullBackupImport(uri)
        h.finish()

        verify(exactly = 0) { DirectBootAwarePreferences.copy_preferences_to_protected_storage(any(), any()) }
        verify(exactly = 0) { h.activity.loadCurrentSettings() }
        assertFailureDialog(
            R.string.backup_result_full_import_failed_title, R.string.backup_result_full_import_failed,
            IoFailureReason.INVALID_FORMAT,
        )
    }

    @Test
    fun anEncryptedFullBackupAsksForAPasswordForThatFile() {
        val uri = h.document("full.zip.ckenc")
        every { h.manager.importFullBackup(uri, h.prefs, any()) } throws
            BackupRestoreManager.BackupDecryptException("no password", reason = IoFailureReason.NO_BACKUP_PASSWORD)

        h.activity.performFullBackupImport(uri)
        h.finish()

        assertThat(vm.pendingPassphraseImport).isEqualTo(PendingPassphraseImport(EncryptedImportKind.FULL_BACKUP, uri))
        assertThat(vm.showResultDialog).isFalse()
    }

    @Test
    fun aRestoreThatThrowsShowsTheFullBackupFailureDialog() {
        val uri = h.document("full.zip")
        every { h.manager.importFullBackup(uri, h.prefs, any()) } throws java.io.FileNotFoundException("gone")

        h.activity.performFullBackupImport(uri)
        h.finish()

        assertThat(vm.pendingPassphraseImport).isNull()
        assertFailureDialog(
            R.string.backup_result_full_import_failed_title, R.string.backup_result_full_import_failed,
            IoFailureReason.FILE_NOT_FOUND,
        )
    }

    // ─── Keys that start other apps ──────────────────────────────────────

    /** Runs [import] with the real question, answers it with [yes], and returns what it asked about. */
    private fun answering(yes: Boolean, import: () -> Unit): List<String> {
        mockkStatic(Toast::class)
        every { Toast.makeText(any(), any<Int>(), any()) } returns mockk(relaxed = true)
        SettingsImports.newIntents.attach(this)
        try {
            import()
            val asked = runBlocking { withTimeout(5_000) { SettingsImports.newIntents.asked.filterNotNull().first() } }
            asked.answer(yes)
            h.finish()
            return asked.intents
        } finally {
            SettingsImports.newIntents.detach(this, finishing = true)
        }
    }

    /** No result dialog, nothing copied or reloaded: only a short message that nothing changed. */
    private fun assertDeclinedQuietly() {
        verify(exactly = 1) { Toast.makeText(any(), R.string.backup_intents_declined, any()) }
        verify(exactly = 0) { DirectBootAwarePreferences.copy_preferences_to_protected_storage(any(), any()) }
        verify(exactly = 0) { h.activity.loadCurrentSettings() }
        assertThat(vm.showResultDialog).isFalse()
    }

    @Test
    fun aSettingsImportAsksOnScreenAndANoReportsNoResult() {
        val p = plan(nothingToImport = false)
        every { h.manager.applySettingsImportPlan(p, any(), any(), any(), any(), any(), any()) } answers {
            BackupRestoreManager.ImportResult(declined = !lastArg<(List<String>) -> Boolean>()(listOf("one")))
        }
        val import = { h.activity.applyPlannedSettings(p, emptySet(), ShortSwipeImportMode.MERGE, ShortSwipeImportMode.SKIP) }

        assertThat(answering(yes = false, import)).containsExactly("one")
        assertDeclinedQuietly()

        answering(yes = true, import)
        assertThat(vm.resultTitle).isEqualTo(str(R.string.backup_result_import_success_title))
    }

    @Test
    fun aFullRestoreAsksOnScreenAndANoReportsNoResult() {
        val uri = h.document("full.zip")
        val answers = mutableListOf<Boolean>()
        // The yes ends in a failure: a success sends a broadcast, whose Intent the JVM cannot build.
        every { h.manager.importFullBackup(uri, h.prefs, any()) } answers {
            val yes = lastArg<(List<String>) -> Boolean>()(listOf("one"))
            answers += yes
            fullImport(success = false, errorReason = IoFailureReason.READ_WRITE).copy(declined = !yes)
        }

        assertThat(answering(yes = false) { h.activity.performFullBackupImport(uri) }).containsExactly("one")
        assertDeclinedQuietly()

        answering(yes = true) { h.activity.performFullBackupImport(uri) }
        assertThat(vm.showResultDialog).isTrue()
        assertThat(answers).containsExactly(false, true).inOrder()
    }
}
