package tribixbite.cleverkeys.ui.settings.io

import android.content.Context
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.Runs
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import io.mockk.verifyOrder
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.BackupRestoreManager
import tribixbite.cleverkeys.BackupRestoreManager.ClipboardExportResult
import tribixbite.cleverkeys.BackupRestoreManager.EncryptionPolicy
import tribixbite.cleverkeys.EncryptedImportKind
import tribixbite.cleverkeys.IoFailureReason
import tribixbite.cleverkeys.PendingPassphraseImport
import tribixbite.cleverkeys.R
import tribixbite.cleverkeys.backup.BackupExportName
import tribixbite.cleverkeys.backup.crypto.BackupPassphraseStore
import tribixbite.cleverkeys.clipboard.sanitize.SanitizationConfig
import tribixbite.cleverkeys.ui.settings.io.SettingsActivityHarness.Companion.str
import tribixbite.cleverkeys.ui.settings.saveSetting
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files

/**
 * The clipboard part of Backup & Restore and the custom sanitization-rules import
 * (`SettingsClipboardHandlers.kt`, 2026-12-04 coverage lane; 4.9 % of lines before).
 *
 * Custom rules: the picked JSON is validated before it replaces the stored copy, so a broken or
 * empty file never wipes rules that work, and a good one is stored, remembered and announced to
 * the running clipboard service. Clipboard export/import: the result dialogs say what a plaintext
 * export left out (private entries, oversized rows), an encrypted file asks for a password and
 * remembers WHICH import to retry (JSON or ZIP), and failures name a localized reason.
 *
 * See [SettingsActivityHarness] for what is real and what is mocked. The rules-changed broadcast
 * builds an `Intent`, whose constructor is an android.jar stub on the JVM, so
 * [notifySanitizationRulesChanged] is stubbed and recorded here; the rest of the import runs as
 * shipped against a real file in a temporary `filesDir`.
 */
class SettingsClipboardHandlersTest {

    private lateinit var dir: File
    private lateinit var h: SettingsActivityHarness
    private val statuses = mutableListOf<String>()

    @Before
    fun setup() {
        dir = Files.createTempDirectory("ck-clip-handlers").toFile()
        h = SettingsActivityHarness(dir)
        SettingsActivityHarness.drainTrackers()
        mockkStatic("tribixbite.cleverkeys.ui.settings.io.SettingsClipboardHandlersKt")
        every { any<Context>().notifySanitizationRulesChanged() } just Runs
        every { h.activity.clipboardCustomRulesStatus = capture(statuses) } just Runs
    }

    @After
    fun teardown() {
        SettingsActivityHarness.drainTrackers()
        unmockkAll()
        dir.deleteRecursively()
    }

    private val vm get() = h.vm
    private val rulesFile get() = SanitizationConfig.customFile(h.appContext)

    // ─── Custom sanitization rules ───────────────────────────────────────

    private val twoProviders = """
        {"providers": {
          "shop": {"urlPattern": "^https?://shop\\.example", "rules": ["ref", "utm_source"]},
          "news": {"urlPattern": "^https?://news\\.example", "rules": ["fbclid"]}
        }}
    """.trimIndent()

    private val previousRules = """{"providers": {"old": {"urlPattern": "^https?://old\\.example", "rules": ["x"]}}}"""

    /** Rules that already work, stored by an earlier import. */
    private fun storePreviousRules() {
        rulesFile.parentFile!!.mkdirs()
        rulesFile.writeText(previousRules)
    }

    private fun pick(name: String, content: String?) = h.document(name).also { uri ->
        every { h.resolver.openInputStream(uri) } answers { content?.let { ByteArrayInputStream(it.toByteArray()) } }
    }

    @Test
    fun aValidRulesFileIsStoredRememberedAndAnnounced() {
        val uri = pick("rules.json", twoProviders)

        h.activity.handleCustomRulesPicked(uri)
        h.finish(SettingsImports.clipboardRules)

        // Stored in app-private storage (the url_rules directory did not exist yet).
        assertThat(rulesFile.readText()).isEqualTo(twoProviders)
        // The URI is persisted by the work itself, then the running service is told.
        verifyOrder {
            h.prefsEditor.putString("clipboard_custom_rules_uri", "content://test/document/rules.json")
            h.prefsEditor.apply()
            h.appContext.notifySanitizationRulesChanged()
        }
        verify { h.activity.saveSetting("clipboard_custom_rules_uri", "content://test/document/rules.json") }
        verify { h.activity.clipboardCustomRulesUri = "content://test/document/rules.json" }
        assertThat(statuses.last()).isEqualTo(str(R.plurals.clipboard_rules_providers_loaded, 2))
    }

    @Test
    fun aMalformedRulesFileKeepsTheRulesThatWork() {
        storePreviousRules()
        val uri = pick("broken.json", """{"providers": {"shop": """)

        h.activity.handleCustomRulesPicked(uri)
        h.finish(SettingsImports.clipboardRules)

        assertThat(rulesFile.readText()).isEqualTo(previousRules)
        assertThat(statuses.last()).startsWith("#${R.string.clipboard_rules_invalid_detail}[")
        verify { Toast.makeText(h.activity, R.string.clipboard_rules_invalid, Toast.LENGTH_LONG) }
        verify(exactly = 0) { h.prefsEditor.putString(any(), any()) }
        verify(exactly = 0) { any<Context>().notifySanitizationRulesChanged() }
    }

    /**
     * Audit M-53: the picked file was read whole into memory whatever its size. The bundled rules
     * are 106 KiB; a file past 1 MiB is refused before it is parsed.
     */
    @Test
    fun anOversizedCustomRulesFileIsRejectedWithoutReplacingExistingRules() {
        storePreviousRules()
        val uri = pick("huge.json", twoProviders + " ".repeat(1024 * 1024))

        h.activity.handleCustomRulesPicked(uri)
        h.finish(SettingsImports.clipboardRules)

        assertThat(rulesFile.readText()).isEqualTo(previousRules)
        assertThat(statuses.last())
            .isEqualTo(str(R.string.clipboard_rules_invalid_detail, str(R.string.io_error_too_large)))
        verify(exactly = 0) { h.prefsEditor.putString(any(), any()) }
        verify(exactly = 0) { any<Context>().notifySanitizationRulesChanged() }
    }

    @Test
    fun aRulesFileWithNoUsableProviderKeepsTheRulesThatWork() {
        storePreviousRules()
        // Parses, but its only provider has an invalid urlPattern and is dropped.
        val uri = pick("empty.json", """{"providers": {"bad": {"urlPattern": "([", "rules": ["x"]}}}""")

        h.activity.handleCustomRulesPicked(uri)
        h.finish(SettingsImports.clipboardRules)

        assertThat(rulesFile.readText()).isEqualTo(previousRules)
        assertThat(statuses.last()).isEqualTo(str(R.string.clipboard_rules_zero_providers))
        verify(exactly = 0) { h.prefsEditor.putString(any(), any()) }
        verify(exactly = 0) { any<Context>().notifySanitizationRulesChanged() }
    }

    @Test
    fun anUnreadablePickKeepsTheRulesThatWorkAndSaysItCouldNotOpen() {
        storePreviousRules()
        val revoked = pick("gone.json", content = null)  // the provider returns no stream

        h.activity.handleCustomRulesPicked(revoked)
        h.finish(SettingsImports.clipboardRules)

        assertThat(rulesFile.readText()).isEqualTo(previousRules)
        assertThat(statuses.last())
            .isEqualTo(str(R.string.clipboard_rules_invalid_detail, str(R.string.clipboard_rules_open_failed)))

        val missing = h.document("missing.json")
        every { h.resolver.openInputStream(missing) } throws FileNotFoundException("No such document")
        h.activity.handleCustomRulesPicked(missing)
        h.finish(SettingsImports.clipboardRules)

        assertThat(rulesFile.readText()).isEqualTo(previousRules)
        assertThat(statuses.last()).isEqualTo(str(R.string.clipboard_rules_invalid_detail, "No such document"))
        verify(exactly = 0) { any<Context>().notifySanitizationRulesChanged() }
    }

    @Test
    fun theRulesStatusDescribesWhatIsStoredOnDisk() {
        every { h.activity.clipboardCustomRulesUri } returns null
        h.activity.recomputeCustomRulesStatus()
        assertThat(statuses.last()).isEmpty()

        // A URI was remembered but its copy is gone (cleared storage): say so.
        every { h.activity.clipboardCustomRulesUri } returns "content://test/document/rules.json"
        h.activity.recomputeCustomRulesStatus()
        assertThat(statuses.last()).isEqualTo(str(R.string.clipboard_rules_uri_no_copy))

        rulesFile.parentFile!!.mkdirs()
        rulesFile.writeText("[]")  // valid JSON, not a ruleset
        h.activity.recomputeCustomRulesStatus()
        assertThat(statuses.last()).startsWith("#${R.string.clipboard_rules_saved_malformed}[")

        rulesFile.writeText(twoProviders)
        h.activity.recomputeCustomRulesStatus()
        assertThat(statuses.last()).isEqualTo(str(R.plurals.clipboard_rules_providers_loaded, 2))
    }

    // ─── Pickers ─────────────────────────────────────────────────────────

    @Test
    fun theClipboardPickersOfferTheRealNameAndAcceptEncryptedFiles() {
        val store = mockk<BackupPassphraseStore> { every { hasPassphrase() } returns true }
        every { h.activity.backupPassphraseStore } returns store
        every { h.activity.pendingPlaintextExport } returns false
        val jsonOut = mockk<ActivityResultLauncher<BackupExportName>>(relaxed = true)
        val zipOut = mockk<ActivityResultLauncher<BackupExportName>>(relaxed = true)
        val jsonIn = mockk<ActivityResultLauncher<Array<String>>>(relaxed = true)
        val zipIn = mockk<ActivityResultLauncher<Array<String>>>(relaxed = true)
        every { h.activity.clipboardExportLauncher } returns jsonOut
        every { h.activity.clipboardZipExportLauncher } returns zipOut
        every { h.activity.clipboardImportLauncher } returns jsonIn
        every { h.activity.clipboardZipImportLauncher } returns zipIn
        val jsonTypes = slot<Array<String>>()
        val zipTypes = slot<Array<String>>()
        every { jsonIn.launch(capture(jsonTypes)) } returns Unit
        every { zipIn.launch(capture(zipTypes)) } returns Unit

        h.activity.exportClipboardHistory()
        h.activity.exportClipboardZip()
        h.activity.importClipboardHistory()
        h.activity.importClipboardZip()

        // A password is set, so the files are written encrypted and named so (ARC-035).
        verify { jsonOut.launch(BackupExportName("cleverkeys-clipboard.json.ckenc", "application/octet-stream")) }
        verify { zipOut.launch(BackupExportName("cleverkeys-clipboard-full.zip.ckenc", "application/octet-stream")) }
        // An encrypted export is application/octet-stream: without "*/*" the picker greys it out.
        assertThat(jsonTypes.captured.toList()).containsExactly("application/json", "*/*")
        assertThat(zipTypes.captured.toList())
            .containsExactly("application/zip", "application/x-zip-compressed", "*/*")
    }

    // ─── Clipboard JSON export ───────────────────────────────────────────

    @Test
    fun aClipboardExportSaysWhatAPlaintextFileLeftOut() {
        val uri = h.document("cleverkeys-clipboard.json")
        every { h.manager.exportClipboardHistory(uri) } returns ClipboardExportResult(exportedCount = 12)

        h.activity.performClipboardExport(uri)
        h.finish()

        assertThat(vm.resultTitle).isEqualTo(str(R.string.clipboard_backup_export_success_title))
        assertThat(vm.resultMessage).isEqualTo(
            paragraphs(
                str(R.plurals.clipboard_backup_exported_entries, 12),
                str(R.string.common_file_name, "cleverkeys-clipboard.json"),
                str(R.string.clipboard_backup_json_scope),
            )
        )

        every { h.manager.exportClipboardHistory(uri) } returns
            ClipboardExportResult(exportedCount = 12, privateSkipped = 2, oversizedSkipped = 1)
        h.activity.performClipboardExport(uri, plaintextOptOut = true)
        h.finish()

        assertThat(vm.resultMessage).isEqualTo(
            paragraphs(
                str(R.plurals.clipboard_backup_exported_entries, 12),
                str(R.string.common_file_name, "cleverkeys-clipboard.json"),
                str(R.string.clipboard_backup_json_scope),
                str(R.plurals.clipboard_backup_private_excluded_export, 2),
                str(R.string.backup_result_oversized_excluded, 1),
            )
        )
        verifyOrder {
            h.manager.encryptionPolicy = EncryptionPolicy.UI_DEFAULT
            h.manager.exportClipboardHistory(uri)
            h.manager.encryptionPolicy = EncryptionPolicy.UI_PLAINTEXT_OPTOUT
            h.manager.exportClipboardHistory(uri)
        }
    }

    @Test
    fun aFailedClipboardExportShowsTheLocalizedReason() {
        val uri = h.document("c.json")
        every { h.manager.exportClipboardHistory(uri) } throws SecurityException("Permission Denial: uid 10123")

        h.activity.performClipboardExport(uri)
        h.finish()

        assertThat(vm.resultTitle).isEqualTo(str(R.string.clipboard_backup_export_failed_title))
        assertThat(vm.resultMessage).isEqualTo(
            str(R.string.clipboard_backup_export_failed, str(IoFailureReason.PERMISSION_DENIED.messageRes))
        )
    }

    // ─── Clipboard ZIP export ────────────────────────────────────────────

    @Test
    fun aClipboardZipExportCountsEntriesAndMediaAndWarnsOnlyWhenNeeded() {
        val uri = h.document("cleverkeys-clipboard-full.zip")
        every { h.manager.exportClipboardHistoryZip(uri) } returns
            ClipboardExportResult(exportedCount = 30, mediaFilesIncluded = 5)

        h.activity.performClipboardZipExport(uri)
        h.finish()

        val clean = vm.resultMessage
        assertThat(vm.resultTitle).isEqualTo(str(R.string.clipboard_backup_zip_export_success_title))
        assertThat(clean).contains(str(R.string.common_file_name, "cleverkeys-clipboard-full.zip"))
        assertThat(clean).contains(str(R.plurals.clipboard_backup_zip_entries, 30))
        assertThat(clean).contains(str(R.plurals.clipboard_backup_zip_media_files, 5))
        assertThat(clean).endsWith(str(R.string.clipboard_backup_zip_restore_hint))
        assertThat(clean).doesNotContain("#${R.plurals.clipboard_backup_zip_private_excluded}")
        assertThat(clean).doesNotContain("#${R.string.backup_result_oversized_excluded}")

        every { h.manager.exportClipboardHistoryZip(uri) } returns
            ClipboardExportResult(exportedCount = 30, mediaFilesIncluded = 5, privateSkipped = 4, oversizedSkipped = 2)
        h.activity.performClipboardZipExport(uri, plaintextOptOut = true)
        h.finish()

        assertThat(vm.resultMessage).contains(str(R.plurals.clipboard_backup_zip_private_excluded, 4))
        assertThat(vm.resultMessage).contains(str(R.string.backup_result_oversized_excluded, 2))
    }

    @Test
    fun aFailedClipboardZipExportShowsTheZipFailureDialog() {
        val uri = h.document("c.zip")
        every { h.manager.exportClipboardHistoryZip(uri) } throws java.io.IOException("ENOSPC")

        h.activity.performClipboardZipExport(uri)
        h.finish()

        assertThat(vm.resultTitle).isEqualTo(str(R.string.clipboard_backup_zip_export_failed_title))
        assertThat(vm.resultMessage).isEqualTo(
            str(R.string.clipboard_backup_zip_export_failed, str(IoFailureReason.OUT_OF_SPACE.messageRes))
        )
    }

    // ─── Clipboard imports ───────────────────────────────────────────────

    @Test
    fun clipboardImportsShowTheirOwnSuccessTitles() {
        val json = h.document("c.json")
        val zip = h.document("c.zip")
        every { h.manager.importClipboardHistory(json) } returns BackupRestoreManager.ClipboardImportResult(importedCount = 3)
        every { h.manager.importClipboardHistoryZip(zip) } returns BackupRestoreManager.ClipboardImportResult(importedCount = 3)

        h.activity.performClipboardImport(json)
        h.finish()
        assertThat(vm.resultTitle).isEqualTo(str(R.string.clipboard_backup_import_success_title))

        h.activity.performClipboardZipImport(zip)
        h.finish()
        assertThat(vm.resultTitle).isEqualTo(str(R.string.clipboard_backup_zip_import_success_title))

        // Each started from the stored password, not one typed for an earlier file.
        verifyOrder {
            h.manager.setImportPassphraseOverride(null)
            h.manager.importClipboardHistory(json)
            h.manager.setImportPassphraseOverride(null)
            h.manager.importClipboardHistoryZip(zip)
        }
    }

    @Test
    fun anEncryptedClipboardFileAsksForAPasswordForTheRightImport() {
        val json = h.document("c.json.ckenc")
        val zip = h.document("c.zip.ckenc")
        val noPassword = BackupRestoreManager.BackupDecryptException("none", reason = IoFailureReason.NO_BACKUP_PASSWORD)
        every { h.manager.importClipboardHistory(json) } throws noPassword
        every { h.manager.importClipboardHistoryZip(zip) } throws noPassword

        h.activity.performClipboardImport(json)
        h.finish()
        assertThat(vm.pendingPassphraseImport).isEqualTo(PendingPassphraseImport(EncryptedImportKind.CLIPBOARD, json))

        vm.dismissPassphrasePrompt()
        h.activity.performClipboardZipImport(zip)
        h.finish()
        assertThat(vm.pendingPassphraseImport).isEqualTo(PendingPassphraseImport(EncryptedImportKind.CLIPBOARD_ZIP, zip))
        assertThat(vm.showResultDialog).isFalse()
    }

    @Test
    fun anEncryptedClipboardFileOfAnotherKindFailsWithoutAPrompt() {
        val zip = h.document("full.zip.ckenc")
        every { h.manager.importClipboardHistoryZip(zip) } throws
            BackupRestoreManager.BackupDecryptException("kind", reason = IoFailureReason.WRONG_BACKUP_KIND)

        h.activity.performClipboardZipImport(zip)
        h.finish()

        assertThat(vm.pendingPassphraseImport).isNull()
        assertThat(vm.resultTitle).isEqualTo(str(R.string.clipboard_backup_zip_import_failed_title))
        assertThat(vm.resultMessage).isEqualTo(
            str(R.string.clipboard_backup_zip_import_failed, str(IoFailureReason.WRONG_BACKUP_KIND.messageRes))
        )
    }

    @Test
    fun aDamagedClipboardFileShowsTheImportFailureDialog() {
        val json = h.document("c.json")
        every { h.manager.importClipboardHistory(json) } throws
            Exception("Import failed", java.io.EOFException("truncated"))

        h.activity.performClipboardImport(json)
        h.finish()

        assertThat(vm.pendingPassphraseImport).isNull()
        assertThat(vm.resultTitle).isEqualTo(str(R.string.clipboard_backup_import_failed_title))
        assertThat(vm.resultMessage).isEqualTo(
            str(R.string.clipboard_backup_import_failed, str(IoFailureReason.INVALID_FORMAT.messageRes))
        )
    }
}
