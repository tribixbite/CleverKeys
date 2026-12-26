package tribixbite.cleverkeys

import android.content.Context
import android.content.ContentResolver
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.net.Uri
import android.util.DisplayMetrics
import android.util.Log
import io.mockk.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.backup.BackupSourceInfo
import tribixbite.cleverkeys.backup.ShortSwipeImporter
import tribixbite.cleverkeys.backup.crypto.BackupCrypto
import tribixbite.cleverkeys.backup.crypto.BackupPassphraseStore
import tribixbite.cleverkeys.backup.crypto.EncryptedBackupFormat
import tribixbite.cleverkeys.customization.ShortSwipeCustomizationManager
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Stage B (backup encryption) — manager-level coverage.
 *
 * Proves the load-bearing invariant of design §6: an ENCRYPTED settings import
 * decrypts-then-produces the IDENTICAL [tribixbite.cleverkeys.backup.SettingsImportPlan]
 * as the equivalent plaintext JSON, so the pure preview/diff engine is untouched.
 * Also covers the export encryption policy (HEADLESS_MANDATORY encrypts; the plaintext
 * opt-out does not) and the wrong-passphrase failure surfacing as [BackupRestoreManager.BackupDecryptException].
 *
 * The plaintext↔encrypted symmetry uses the REAL [BackupCrypto] substrate (pure JVM);
 * only the Android boundary (Context/ContentResolver/prefs) is mocked, matching the
 * pattern in [BackupRestoreFullBackupTest].
 */
class BackupRestoreManagerEncryptionTest {

    private lateinit var context: Context
    private lateinit var contentResolver: ContentResolver
    private lateinit var packageManager: PackageManager
    private lateinit var resources: Resources
    private lateinit var prefs: SharedPreferences
    private lateinit var shortSwipeImporter: ShortSwipeImporter
    private lateinit var shortSwipeManager: ShortSwipeCustomizationManager
    private lateinit var passphraseStore: BackupPassphraseStore

    private val storedPassphrase = "correct horse battery staple"

    // A small, realistic settings-backup JSON (metadata + preferences).
    private val settingsJson = """
        {
          "metadata": { "app_version": "1.5.0", "screen_width": 1080, "screen_height": 2400, "screen_density": 3.0 },
          "preferences": {
            "swipe_typing_enabled": true,
            "ctc_beam_width": 120,
            "theme": "dark_material"
          }
        }
    """.trimIndent()

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0

        context = mockk(relaxed = true)
        contentResolver = mockk(relaxed = true)
        packageManager = mockk(relaxed = true)
        resources = mockk(relaxed = true)
        prefs = mockk(relaxed = true)
        shortSwipeImporter = mockk(relaxed = true) {
            coEvery { importFromJson(any(), any()) } returns 0
        }
        shortSwipeManager = mockk(relaxed = true)
        passphraseStore = mockk(relaxed = true)

        every { context.packageName } returns "tribixbite.cleverkeys"
        every { context.packageManager } returns packageManager
        every { context.resources } returns resources
        every { context.contentResolver } returns contentResolver
        every { context.cacheDir } returns File(System.getProperty("java.io.tmpdir"), "ck-test-cache").also { it.mkdirs() }
        every { context.filesDir } returns File(System.getProperty("java.io.tmpdir"), "ck-test-files")

        val pkgInfo = mockk<PackageInfo>(relaxed = true).also {
            it.versionName = "1.5.0-test"
            @Suppress("DEPRECATION")
            it.versionCode = 50
        }
        every { packageManager.getPackageInfo(any<String>(), 0) } returns pkgInfo

        val dm = mockk<DisplayMetrics>(relaxed = true).also {
            it.widthPixels = 1080
            it.heightPixels = 2400
            it.density = 3.0f
        }
        every { resources.displayMetrics } returns dm

        every { prefs.all } returns emptyMap()
        every { prefs.getString(any(), any()) } returns "{}"
        every { prefs.getStringSet(any(), any()) } returns emptySet()
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { prefs.edit() } returns editor
        every { editor.commit() } returns true

        // Passphrase store returns a FRESH array each call (the manager zeroes it).
        every { passphraseStore.hasPassphrase() } returns true
        every { passphraseStore.getPassphrase() } answers { storedPassphrase.toCharArray() }

        mockkStatic(DirectBootAwarePreferences::get_shared_preferences)
        every { DirectBootAwarePreferences.get_shared_preferences(any()) } returns prefs

        mockkObject(ShortSwipeCustomizationManager.Companion)
        every { ShortSwipeCustomizationManager.getInstance(any()) } returns shortSwipeManager
        coEvery { shortSwipeManager.loadMappings() } returns Unit
        every { shortSwipeManager.exportToJson() } returns "{}"
    }

    @After
    fun tearDown() {
        unmockkAll()
    }

    private fun newManager(): BackupRestoreManager =
        BackupRestoreManager(context, shortSwipeImporter, passphraseStore)

    /** A `content://` URI whose input stream yields [bytes] each time it is opened. */
    private fun uriForInput(bytes: ByteArray): Uri {
        val uri = mockk<Uri>(relaxed = true)
        every { uri.scheme } returns "content"
        every { uri.lastPathSegment } returns "backup.dat"
        every { contentResolver.openInputStream(uri) } answers { ByteArrayInputStream(bytes) }
        return uri
    }

    /** A `content://` output URI capturing everything written to [sink]. */
    private fun uriForOutput(sink: ByteArrayOutputStream): Uri {
        val uri = mockk<Uri>(relaxed = true)
        every { uri.scheme } returns "content"
        every { uri.lastPathSegment } returns "out.dat"
        every { contentResolver.openOutputStream(uri) } returns sink
        every { contentResolver.openOutputStream(uri, any()) } returns sink
        return uri
    }

    /**
     * A provider document as Android 10+ external storage behaves: mode "w" writes from offset 0
     * WITHOUT truncating, so a shorter rewrite keeps the old file's tail; "wt" truncates.
     */
    private class ProviderDocument(var bytes: ByteArray) {
        fun open(mode: String): java.io.OutputStream = object : ByteArrayOutputStream() {
            override fun close() {
                super.close()
                val written = toByteArray()
                bytes = if ("t" in mode) written
                else written + bytes.copyOfRange(minOf(written.size, bytes.size), bytes.size)
            }
        }
    }

    private fun encryptSettings(json: String): ByteArray =
        BackupCrypto.encrypt(
            json.toByteArray(Charsets.UTF_8),
            storedPassphrase.toCharArray(),
            EncryptedBackupFormat.SETTINGS_JSON,
            nowMillis = 1_700_000_000_000L,
        )

    /**
     * The documented automation target `Android/data/<package>/files/` (Note10+, 2026-12-26): only
     * the system may create that folder, through getExternalFilesDir. On a phone where nothing had
     * asked for it yet the export failed with "The file could not be found or opened".
     */
    @Test
    fun anExportIntoTheAppsOwnExternalFolderHasTheSystemCreateIt() {
        val shared = java.nio.file.Files.createTempDirectory("ck-shared").toFile()
        val own = File(shared, "files")
        every { context.getExternalFilesDir(null) } answers {
            shared.setWritable(true)
            own.apply { mkdirs() }
        }
        val target = File(own, "settings.json.ckenc")
        val uri = mockk<Uri>(relaxed = true)
        every { uri.scheme } returns "file"
        every { uri.path } returns target.absolutePath
        assertTrue("the test needs a folder the app cannot create in", shared.setWritable(false) && !File(shared, "x").mkdir())
        try {
            newManager().exportConfig(uri, prefs)
            assertTrue("the export is written", target.length() > 0)
        } finally {
            shared.setWritable(true)
            shared.deleteRecursively()
        }
    }

    // ── preview preservation ────────────────────────────────────────────────

    @Test
    fun encryptedImport_producesIdenticalPlanToPlaintext() {
        val mgr = newManager()

        val plaintextUri = uriForInput(settingsJson.toByteArray(Charsets.UTF_8))
        val encryptedUri = uriForInput(encryptSettings(settingsJson))

        val plainPlan = mgr.buildSettingsImportPlan(plaintextUri, prefs)
        val encPlan = mgr.buildSettingsImportPlan(encryptedUri, prefs)

        // SettingsImportPlan is a data class — structural equality proves the pure
        // preview engine sees exactly the same input for encrypted vs plaintext.
        //
        // ARC-036: `source` is the deliberate exception — it describes the CONTAINER, not the
        // payload, so it must differ. Normalizing it here keeps this test's original claim
        // (identical payload-derived plan) exact rather than weakening it to a field subset.
        assertEquals(
            "Encrypted import must build the identical SettingsImportPlan as plaintext",
            plainPlan, encPlan.copy(source = plainPlan.source),
        )
        assertTrue("plan should carry changes", encPlan.changes.isNotEmpty() || encPlan.parseSkippedKeys.isNotEmpty())

        // ARC-036: the header timestamp reaches the preview model instead of being discarded.
        // This is what the backup-encryption design's replay-risk acceptance (§7 residual #2)
        // leaned on — a replayed old backup must be visibly stale before the user taps Apply.
        assertEquals(
            "a plaintext source carries no export timestamp",
            BackupSourceInfo.PLAINTEXT, plainPlan.source,
        )
        assertTrue("an encrypted source is flagged as encrypted", encPlan.source.encrypted)
        assertEquals(
            "the CKENC1 header's AAD-covered export timestamp is preserved verbatim",
            java.lang.Long.valueOf(1_700_000_000_000L), encPlan.source.exportTimestampMs,
        )
    }

    // ── headless mandatory-encryption import gate (TOCTOU fix, 2026-07-18) ─────────

    @Test
    fun headlessMandatory_plaintextJsonImport_isRejectedAtManagerSeam() {
        // The load-bearing gate: under HEADLESS_MANDATORY the manager must refuse a
        // plaintext JSON payload on the SAME bytes it would parse — closing the
        // separate-stream TOCTOU in the Activity's up-front sniff. Nothing imported.
        val mgr = newManager()
        mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.HEADLESS_MANDATORY
        val uri = uriForInput(settingsJson.toByteArray(Charsets.UTF_8))
        try {
            mgr.buildSettingsImportPlan(uri, prefs)
            fail("HEADLESS_MANDATORY must reject a plaintext JSON import")
        } catch (e: BackupRestoreManager.BackupDecryptException) {
            assertTrue(
                "message should explain plaintext is not accepted via automation",
                e.message!!.contains("Plaintext"),
            )
        }
        // The short-swipe importer is only touched during APPLY; a rejected build
        // must never reach it.
        coVerify(exactly = 0) { shortSwipeImporter.importFromJson(any(), any()) }
    }

    @Test
    fun headlessMandatory_encryptedJsonImport_stillSucceeds() {
        // The legit encrypted path: an ENCRYPTED payload sniffs as ENCRYPTED, passes
        // the gate, decrypts, and produces a real plan under the SAME policy.
        val mgr = newManager()
        mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.HEADLESS_MANDATORY
        val uri = uriForInput(encryptSettings(settingsJson))

        val plan = mgr.buildSettingsImportPlan(uri, prefs)

        assertTrue(
            "encrypted import under HEADLESS_MANDATORY must still build a plan",
            plan.changes.isNotEmpty() || plan.parseSkippedKeys.isNotEmpty(),
        )
    }

    @Test
    fun uiDefault_plaintextJsonImport_isStillAccepted() {
        // Regression guard: the interactive (UI) path is NOT gated — a user-driven
        // plaintext import must keep working. Only HEADLESS_MANDATORY rejects.
        val mgr = newManager()
        mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.UI_DEFAULT
        val uri = uriForInput(settingsJson.toByteArray(Charsets.UTF_8))

        val plan = mgr.buildSettingsImportPlan(uri, prefs)

        assertTrue(
            "UI_DEFAULT plaintext import must still build a plan (not gated)",
            plan.changes.isNotEmpty() || plan.parseSkippedKeys.isNotEmpty(),
        )
    }

    @Test
    fun headlessMandatory_plaintextClipboardJsonImport_isRejected() {
        // Same gate, different action: clipboard JSON import also routes through
        // readJsonFromUri, so the plaintext payload is rejected before importFromJSON.
        val mgr = newManager()
        mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.HEADLESS_MANDATORY
        val clipboardJson = """{"version":4,"active":[],"pinned":[],"todo":[]}"""
        val uri = uriForInput(clipboardJson.toByteArray(Charsets.UTF_8))
        try {
            mgr.importClipboardHistory(uri)
            fail("HEADLESS_MANDATORY must reject a plaintext clipboard JSON import")
        } catch (e: BackupRestoreManager.BackupDecryptException) {
            assertTrue(e.message!!.contains("Plaintext"))
        }
    }

    @Test
    fun encryptedImport_wrongContentType_isRejectedBeforeParse() {
        val mgr = newManager()
        // Encrypt as CLIPBOARD_JSON, then try to import as SETTINGS → content-type mismatch.
        val wrongType = BackupCrypto.encrypt(
            settingsJson.toByteArray(Charsets.UTF_8),
            storedPassphrase.toCharArray(),
            EncryptedBackupFormat.CLIPBOARD_JSON,
            nowMillis = 1_700_000_000_000L,
        )
        val uri = uriForInput(wrongType)
        try {
            mgr.buildSettingsImportPlan(uri, prefs)
            fail("expected BackupDecryptException for content-type mismatch")
        } catch (e: BackupRestoreManager.BackupDecryptException) {
            assertTrue(e.message!!.contains("content-type"))
        }
    }

    @Test
    fun encryptedImport_wrongPassphrase_throwsDecryptException() {
        // Store a DIFFERENT passphrase than the one the file was encrypted with.
        every { passphraseStore.getPassphrase() } answers { "the-wrong-password".toCharArray() }
        val mgr = newManager()
        val uri = uriForInput(encryptSettings(settingsJson))
        try {
            mgr.buildSettingsImportPlan(uri, prefs)
            fail("expected BackupDecryptException for wrong passphrase")
        } catch (e: BackupRestoreManager.BackupDecryptException) {
            assertEquals(BackupRestoreManager.WRONG_PASSWORD_OR_CORRUPT, e.message)
        }
    }

    // ── export encryption policy ──────────────────────────────────────────────

    @Test
    fun headlessMandatoryExport_writesEncryptedContainer() {
        val mgr = newManager()
        mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.HEADLESS_MANDATORY
        val sink = ByteArrayOutputStream()
        val uri = uriForOutput(sink)

        mgr.exportConfig(uri, prefs)

        val out = sink.toByteArray()
        assertEquals(
            "export must be a CKENC1 encrypted container",
            EncryptedBackupFormat.PayloadKind.ENCRYPTED,
            EncryptedBackupFormat.sniff(out),
        )
        // The container round-trips back to a valid settings JSON under the passphrase.
        val payload = BackupCrypto.decrypt(out, storedPassphrase.toCharArray())
        assertEquals(EncryptedBackupFormat.SETTINGS_JSON, payload.contentType)
        assertTrue(String(payload.bytes, Charsets.UTF_8).contains("preferences"))
    }

    @Test
    fun uiPlaintextOptOut_writesPlaintextJson() {
        val mgr = newManager()
        mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.UI_PLAINTEXT_OPTOUT
        val sink = ByteArrayOutputStream()
        val uri = uriForOutput(sink)

        mgr.exportConfig(uri, prefs)

        val kind = EncryptedBackupFormat.sniff(sink.toByteArray())
        assertEquals(
            "plaintext opt-out must NOT encrypt",
            EncryptedBackupFormat.PayloadKind.PLAINTEXT_JSON, kind,
        )
    }

    /**
     * Audit 2026-12-02: the export seeded every `SETTINGS_DEFAULTS` key, so a device that had
     * never served German wrote `pref_german_swiss_spelling=false`, and an import always writes a
     * seeded-when-absent key ([tribixbite.cleverkeys.backup.SEEDED_WHEN_ABSENT_KEYS]): a de-CH
     * user who restored that file and then added German got ß instead of the seeded ss. Absent
     * stays absent in the file; a stored choice is still exported.
     */
    @Test
    fun export_omitsSeededWhenAbsentKeysUntilTheDeviceHoldsThem() {
        val key = LanguagePrefs.GERMAN_SWISS_SPELLING
        fun exportedPreferences(stored: Map<String, Any?>): com.google.gson.JsonObject {
            every { prefs.all } returns stored
            val mgr = newManager()
            mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.UI_PLAINTEXT_OPTOUT
            val sink = ByteArrayOutputStream()
            mgr.exportConfig(uriForOutput(sink), prefs)
            return com.google.gson.JsonParser.parseString(sink.toString(Charsets.UTF_8.name()))
                .asJsonObject.getAsJsonObject("preferences")
        }
        val absent = exportedPreferences(emptyMap())
        assertFalse("an absent seeded key must not be exported as its static default", absent.has(key))
        // Ordinary defaults are still seeded into the file.
        assertTrue(absent.has("swipe_typing_enabled"))
        for (choice in listOf(true, false)) {
            assertEquals(choice, exportedPreferences(mapOf(key to choice)).get(key).asBoolean)
        }
    }

    @Test
    fun uiDefaultExport_encryptsWhenPassphraseSet() {
        val mgr = newManager()
        mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.UI_DEFAULT
        val sink = ByteArrayOutputStream()
        val uri = uriForOutput(sink)

        mgr.exportConfig(uri, prefs)

        assertEquals(
            EncryptedBackupFormat.PayloadKind.ENCRYPTED,
            EncryptedBackupFormat.sniff(sink.toByteArray()),
        )
    }

    @Test
    fun uiDefaultExport_plaintextWhenNoPassphrase() {
        every { passphraseStore.hasPassphrase() } returns false
        every { passphraseStore.getPassphrase() } returns null
        val mgr = newManager()
        mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.UI_DEFAULT
        val sink = ByteArrayOutputStream()
        val uri = uriForOutput(sink)

        mgr.exportConfig(uri, prefs)

        assertEquals(
            "UI_DEFAULT with no passphrase falls back to plaintext",
            EncryptedBackupFormat.PayloadKind.PLAINTEXT_JSON,
            EncryptedBackupFormat.sniff(sink.toByteArray()),
        )
    }

    @Test
    fun headlessMandatoryExport_noPassphrase_throwsRatherThanWritePlaintext() {
        // This is the "Activity failed to fail-closed" guard: the manager must NOT
        // silently write plaintext to an attacker sink under HEADLESS_MANDATORY.
        every { passphraseStore.hasPassphrase() } returns false
        every { passphraseStore.getPassphrase() } returns null
        val mgr = newManager()
        mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.HEADLESS_MANDATORY
        val sink = ByteArrayOutputStream()
        val uri = uriForOutput(sink)

        // exportConfig wraps the IllegalStateException from encryptIfRequired.
        try {
            mgr.exportConfig(uri, prefs)
            fail("HEADLESS_MANDATORY export with no passphrase must throw, not write plaintext")
        } catch (e: Exception) {
            // wrapped as "Export failed: ..." — must NOT have written a plaintext JSON.
            assertEquals(0, sink.size())
        }
    }

    // ── #156 F7: passphrase resolved exactly ONCE per export ──────────────────────

    @Test
    fun jsonExport_resolvesPassphraseExactlyOnce() {
        // Before F7, willEncryptExport() resolved (Keystore unwrap + binder) once and
        // encryptIfRequired() resolved AGAIN — two round-trips + an extra plaintext heap copy.
        // Now a single resolveExportEncryption() must serve both the decision and the cipher input.
        clearMocks(passphraseStore, answers = false)
        every { passphraseStore.hasPassphrase() } returns true
        every { passphraseStore.getPassphrase() } answers { storedPassphrase.toCharArray() }

        val mgr = newManager()
        mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.UI_DEFAULT
        val sink = ByteArrayOutputStream()
        mgr.exportConfig(uriForOutput(sink), prefs)

        // The output must still be a real encrypted container (behavior preserved)…
        assertEquals(
            EncryptedBackupFormat.PayloadKind.ENCRYPTED,
            EncryptedBackupFormat.sniff(sink.toByteArray()),
        )
        // …and the passphrase was materialized only ONCE for the whole export op.
        verify(exactly = 1) { passphraseStore.getPassphrase() }
    }

    @Test
    fun plaintextOptOutExport_neverResolvesPassphrase() {
        // The plaintext opt-out short-circuits shouldEncrypt() → the passphrase is never unwrapped
        // (no Keystore binder round-trip, no plaintext heap copy) — strictly better than before.
        clearMocks(passphraseStore, answers = false)
        every { passphraseStore.hasPassphrase() } returns true
        every { passphraseStore.getPassphrase() } answers { storedPassphrase.toCharArray() }

        val mgr = newManager()
        mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.UI_PLAINTEXT_OPTOUT
        val sink = ByteArrayOutputStream()
        mgr.exportConfig(uriForOutput(sink), prefs)

        assertEquals(
            EncryptedBackupFormat.PayloadKind.PLAINTEXT_JSON,
            EncryptedBackupFormat.sniff(sink.toByteArray()),
        )
        verify(exactly = 0) { passphraseStore.getPassphrase() }
    }

    @Test
    fun importPassphraseOverride_isNeverUsedForExport() {
        // Even if an override is set (import escape hatch), export uses the STORED
        // passphrase only (design §4.2 — the single most important rule).
        every { passphraseStore.getPassphrase() } answers { "STORED-only".toCharArray() }
        val mgr = newManager()
        mgr.setImportPassphraseOverride("ATTACKER-supplied".toCharArray())
        mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.HEADLESS_MANDATORY
        val sink = ByteArrayOutputStream()
        val uri = uriForOutput(sink)

        mgr.exportConfig(uri, prefs)

        // Must decrypt with the STORED passphrase, and NOT with the override.
        val out = sink.toByteArray()
        val ok = BackupCrypto.decrypt(out, "STORED-only".toCharArray())
        assertEquals(EncryptedBackupFormat.SETTINGS_JSON, ok.contentType)
        try {
            BackupCrypto.decrypt(out, "ATTACKER-supplied".toCharArray())
            fail("export must NOT be decryptable with the import override passphrase")
        } catch (e: javax.crypto.AEADBadTagException) {
            // expected
        }
    }
    // ── review 2026-11-14: a set-but-unreadable password, null streams, truncation ──

    @Test
    fun uiDefaultExport_storedPasswordUnreadable_failsClosedInsteadOfWritingPlaintext() {
        // The Keystore key is gone (Keystore reset, or the prefs restored onto another device):
        // a password is SET, but getPassphrase() cannot unwrap it. The export used to take the
        // "no password configured" branch and write plaintext for a user who asked for encryption.
        every { passphraseStore.hasPassphrase() } returns true
        every { passphraseStore.getPassphrase() } returns null
        val mgr = newManager()
        mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.UI_DEFAULT
        val sink = ByteArrayOutputStream()

        try {
            mgr.exportConfig(uriForOutput(sink), prefs)
            fail("an unreadable stored password must fail the export")
        } catch (e: Exception) {
            assertEquals(IoFailureReason.BACKUP_PASSWORD_UNREADABLE, IoFailureClassifier.classify(e))
        }
        assertEquals("nothing may be written", 0, sink.size())
    }

    @Test
    fun export_providerReturnsNoStream_isAFailureNotASuccess() {
        val uri = mockk<Uri>(relaxed = true)
        every { uri.scheme } returns "content"
        every { contentResolver.openOutputStream(uri) } returns null
        every { contentResolver.openOutputStream(uri, any()) } returns null
        val mgr = newManager()
        mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.UI_PLAINTEXT_OPTOUT

        try {
            mgr.exportConfig(uri, prefs)
            fail("an export whose destination never opened must not report success")
        } catch (e: Exception) {
            assertEquals(IoFailureReason.FILE_NOT_FOUND, IoFailureClassifier.classify(e))
        }
    }

    @Test
    fun export_overALongerExistingDocument_leavesNoStaleTail() {
        val stale = ByteArray(64 * 1024) { 'x'.code.toByte() }
        val doc = ProviderDocument(stale)
        val uri = mockk<Uri>(relaxed = true)
        every { uri.scheme } returns "content"
        every { contentResolver.openOutputStream(uri) } answers { doc.open("w") }
        every { contentResolver.openOutputStream(uri, any()) } answers { doc.open(secondArg()) }
        val mgr = newManager()
        mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.UI_PLAINTEXT_OPTOUT

        mgr.exportConfig(uri, prefs)

        val text = String(doc.bytes, Charsets.UTF_8)
        assertTrue("the export is shorter than the stale file", text.length < stale.size)
        // The whole document must be the new JSON: a kept tail makes it unparseable.
        org.json.JSONObject(text)
    }

    /**
     * Review 2026-11-14 (low): a settings export copied every stored preference, so the
     * personal dictionary (`custom_words_<lang>`), disabled words and swipe priorities went into
     * a file people share as "my settings". Settings import already drops those keys (they belong
     * to the dictionary import, and a full backup carries them in its own dictionaries file).
     */
    @Test
    fun settingsExport_leavesOutThePersonalDictionaryKeys() {
        every { prefs.all } returns mapOf(
            "custom_words_en" to """{"zorblax":120}""",
            "disabled_words_en" to setOf("secretname"),
            "swipe_priority_en" to """{"zorblax":"HIGH"}""",
            "keyboard_height" to 35,
        )
        val sink = ByteArrayOutputStream()
        val mgr = newManager()
        mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.UI_PLAINTEXT_OPTOUT

        mgr.exportConfig(uriForOutput(sink), prefs)

        val preferences = org.json.JSONObject(String(sink.toByteArray(), Charsets.UTF_8)).getJSONObject("preferences")
        for (key in listOf("custom_words_en", "disabled_words_en", "swipe_priority_en")) {
            assertTrue("$key must not be in a settings export", !preferences.has(key))
        }
        assertEquals("ordinary settings are still exported", 35, preferences.getInt("keyboard_height"))
    }

    // ── Audit L-26 ──────────────────────────────────────────────────────────────

    /**
     * The override is documented as one-shot. It stayed set after use, and since a decrypt wipes
     * the array it used, the next import tried a password of NUL characters.
     */
    @Test
    fun oneShotImportPassphraseOverrideIsClearedAfterUseSoNextImportUsesStoredPassphrase() {
        val fromAnotherPhone = BackupCrypto.encrypt(
            settingsJson.toByteArray(Charsets.UTF_8), "another phone".toCharArray(),
            EncryptedBackupFormat.SETTINGS_JSON, nowMillis = 1_700_000_000_000L,
        )
        val mgr = newManager()
        mgr.setImportPassphraseOverride("another phone".toCharArray())
        val first = mgr.buildSettingsImportPlan(uriForInput(fromAnotherPhone), prefs)

        val second = mgr.buildSettingsImportPlan(uriForInput(encryptSettings(settingsJson)), prefs)

        assertEquals(first.changes, second.changes)
    }

    @Test
    fun exportConfigNeverReExportsDeprecatedStoredKeys() {
        val deprecated = mapOf(
            "neural_beam_width" to 8,
            "swipe_fuzzy_match_mode" to "edit_distance",
            "circle_sensitivity" to "2",
        )
        every { prefs.all } returns deprecated + ("keyboard_height" to 35)
        val sink = ByteArrayOutputStream()
        val mgr = newManager()
        mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.UI_PLAINTEXT_OPTOUT

        mgr.exportConfig(uriForOutput(sink), prefs)

        val preferences = org.json.JSONObject(String(sink.toByteArray(), Charsets.UTF_8)).getJSONObject("preferences")
        assertEquals(emptyList<String>(), deprecated.keys.filter { preferences.has(it) })
        assertEquals("a live setting is still exported", 35, preferences.getInt("keyboard_height"))
    }

    /** A Downloads row whose stream could not be opened stayed behind as an empty file. */
    @Test
    fun writeToDownloadsDeletesOrphanedMediaStoreRowWhenOpenOutputStreamFails() {
        val sdk = android.os.Build.VERSION.SDK_INT
        // A directory cannot be opened for writing, and its name puts EACCES in the exception text,
        // which is how the export recognises a scoped-storage refusal.
        val refused = File(context.cacheDir, "EACCES.json").apply { mkdirs() }
        val appDir = File(context.cacheDir, "external").apply { mkdirs() }
        try {
            ForcedSdkInt.set(30)
            every { context.getExternalFilesDir(null) } returns appDir
            val target = mockk<Uri>(relaxed = true)
            every { target.scheme } returns "file"
            every { target.path } returns refused.path
            val outcomes = listOf<() -> java.io.OutputStream?>({ null }, { throw java.io.IOException("no space left") })
            for (open in outcomes) {
                val row = mockk<Uri>()
                every { contentResolver.insert(any(), any()) } returns row
                every { contentResolver.openOutputStream(row) } answers { open() }
                val mgr = newManager()
                mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.UI_PLAINTEXT_OPTOUT

                mgr.exportConfig(target, prefs)

                verify(exactly = 1) { contentResolver.delete(row, null, null) }
                assertTrue("the export still lands in the app's folder", File(appDir, "EACCES.json").length() > 0)
            }
        } finally {
            ForcedSdkInt.set(sdk)
            refused.delete()
            appDir.deleteRecursively()
        }
    }

    /** The headless activity peeks at the file first: with another reader it refused what the import could read. */
    @Test
    fun theHeadlessSniffUsesTheManagersOwnReader() {
        val activity = SourceScan.read("src/main/kotlin/tribixbite/cleverkeys/activities/BackupRestoreActivity.kt")
        val sniff = SourceScan.functionBody(activity, "private fun sniffHeadlessImport")
        assertTrue("sniffHeadlessImport opens the file itself", !sniff.contains("contentResolver.openInputStream"))
    }
}
