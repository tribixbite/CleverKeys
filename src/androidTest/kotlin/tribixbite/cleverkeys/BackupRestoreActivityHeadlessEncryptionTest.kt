package tribixbite.cleverkeys

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.backup.crypto.BackupCrypto
import tribixbite.cleverkeys.backup.crypto.BackupPassphraseStore
import tribixbite.cleverkeys.backup.crypto.EncryptedBackupFormat
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Instrumented coverage (LAN phones / GitHub emulator job) of the exported-activity
 * enforcement policy (design §4.3 / §8.3). NOT runnable on the ARM64 Termux
 * device — instrumented only.
 *
 * Uses [BackupRestoreActivity.testManagerOverride] (a recording fake) +
 * [BackupRestoreActivity.testPassphraseStoreOverride] so we can assert the
 * Activity fails closed / rejects plaintext BEFORE ever touching the real manager.
 *
 * Asserts:
 *  - No passphrase → every action refuses (recording manager never invoked).
 *  - Passphrase set → `EXPORT_SETTINGS` invokes the exporter under HEADLESS_MANDATORY.
 *  - Passphrase set, target inside the app's private storage → refused, exporter never invoked.
 *  - Headless `IMPORT_SETTINGS` with a PLAINTEXT `json_base64` payload → rejected, no apply.
 *  - Headless `IMPORT_SETTINGS` with a valid CKENC ciphertext → applied.
 */
@RunWith(AndroidJUnit4::class)
class BackupRestoreActivityHeadlessEncryptionTest {

    private lateinit var context: Context
    private lateinit var tmpDir: File
    private val passphrase = "activity-headless-pass-42"

    private val exportCalls = AtomicInteger(0)
    private val importCalls = AtomicInteger(0)

    /** Recording fake: counts invocations without doing real IO. */
    private inner class RecordingManager(ctx: Context, store: BackupPassphraseStore) :
        BackupRestoreManager(ctx, passphraseStore = store) {
        override fun exportConfig(uri: Uri, prefs: SharedPreferences): Int {
            exportCalls.incrementAndGet()
            return 0
        }
        override fun buildSettingsImportPlan(uri: Uri, prefs: SharedPreferences) =
            tribixbite.cleverkeys.backup.SettingsImportPlan(
                sourceVersion = "test",
                sourceScreen = tribixbite.cleverkeys.backup.ScreenMetrics(1080, 2400, 3.0f),
                currentScreen = tribixbite.cleverkeys.backup.ScreenMetrics(1080, 2400, 3.0f),
                changes = emptyList(),
                parseSkippedKeys = emptyList(),
                internalRemoves = emptyList(),
                shortSwipeImportSize = 0,
                shortSwipeImportRawJson = null,
            ).also { importCalls.incrementAndGet() }
    }

    /** Passphrase store fake with a togglable presence. */
    private inner class FakeStore(private val present: Boolean) : BackupPassphraseStore(context) {
        override fun hasPassphrase() = present
        override fun getPassphrase() = if (present) passphrase.toCharArray() else null
        override fun setPassphrase(passphrase: CharArray) {}
        override fun clear() {}
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        // Export targets go to the app's EXTERNAL files dir (`/sdcard/Android/data/<pkg>/files`),
        // a documented headless target. `cacheDir` is private storage, which
        // HeadlessTargetGuard (0ab644195) refuses before the manager runs.
        val shared = context.getExternalFilesDir(null) ?: error("no external files dir on this device")
        tmpDir = shared.resolve("activity-enc").apply { deleteRecursively(); mkdirs() }
        exportCalls.set(0)
        importCalls.set(0)
        // Sequential instrumented tests run inside the 2s window — clear the static
        // rate-limit so the second+ action isn't throttled.
        BackupRestoreActivity.resetHeadlessRateLimitForTest()
    }

    @After
    fun tearDown() {
        tmpDir.deleteRecursively()
        BackupRestoreActivity.testManagerOverride = null
        BackupRestoreActivity.testPassphraseStoreOverride = null
    }

    private fun install(present: Boolean) {
        val store = FakeStore(present)
        BackupRestoreActivity.testPassphraseStoreOverride = store
        BackupRestoreActivity.testManagerOverride = RecordingManager(context, store)
    }

    private fun exportIntent(dir: File = tmpDir): Intent {
        val out = File(dir, "out-${System.nanoTime()}.json")
        return Intent(context, BackupRestoreActivity::class.java).apply {
            action = BackupRestoreActivity.ACTION_EXPORT_SETTINGS
            data = Uri.fromFile(out)
        }
    }

    @Test
    fun noPassphrase_exportRefused_managerNeverInvoked() {
        install(present = false)
        ActivityScenario.launch<BackupRestoreActivity>(exportIntent()).use { }
        Thread.sleep(500)
        assertEquals("export must be refused when no passphrase set", 0, exportCalls.get())
    }

    @Test
    fun withPassphrase_exportInvokesManager() {
        install(present = true)
        ActivityScenario.launch<BackupRestoreActivity>(exportIntent()).use { }
        Thread.sleep(800)
        assertEquals("export should run under mandatory encryption", 1, exportCalls.get())
    }

    /**
     * A target inside the app's private storage is refused before the manager runs, even with a
     * backup password set (HeadlessTargetGuard, pre-tag audit 2026-11-28): an export there would
     * replace the app's own files with ciphertext.
     */
    @Test
    fun withPassphrase_exportIntoPrivateStorage_isRefused() {
        install(present = true)
        val privateDir = context.cacheDir.resolve("activity-enc-private").apply { deleteRecursively(); mkdirs() }
        try {
            ActivityScenario.launch<BackupRestoreActivity>(exportIntent(privateDir)).use { }
            Thread.sleep(800)
            assertEquals("an export into private storage must be refused", 0, exportCalls.get())
        } finally {
            privateDir.deleteRecursively()
        }
    }

    @Test
    fun headlessImport_plaintextBase64_isRejected() {
        install(present = true)
        val plaintextJson = """{"metadata":{},"preferences":{"keyboard_height":50}}"""
        val b64 = android.util.Base64.encodeToString(
            plaintextJson.toByteArray(Charsets.UTF_8), android.util.Base64.DEFAULT
        )
        val intent = Intent(context, BackupRestoreActivity::class.java).apply {
            action = BackupRestoreActivity.ACTION_IMPORT_SETTINGS
            putExtra("json_base64", b64)
        }
        ActivityScenario.launch<BackupRestoreActivity>(intent).use { }
        Thread.sleep(800)
        assertEquals("plaintext headless import must be rejected", 0, importCalls.get())
    }

    /**
     * TOCTOU closure at the MANAGER seam: the real [BackupRestoreManager] under HEADLESS_MANDATORY
     * refuses a plaintext file at the same read that hands bytes to the parser
     * (`enforceHeadlessEncryptionPolicy`), independently of the Activity's up-front sniff (which
     * [headlessImport_plaintextBase64_isRejected] covers). Called directly, because through the
     * Activity the sniff rejects first and the manager is never reached.
     *
     * Control: the same file under the interactive UI_DEFAULT policy builds a plan, so the refusal
     * is the headless policy's doing and not a parse failure of the fixture.
     */
    @Test
    fun realManager_headlessMandatory_rejectsPlaintextAtReadSeam() {
        val plain = File(tmpDir, "plain-${System.nanoTime()}.json").apply {
            writeText("""{"metadata":{},"preferences":{"keyboard_height":50}}""")
        }
        val scratch = context.getSharedPreferences("headless_seam_scratch", Context.MODE_PRIVATE)
        scratch.edit().clear().commit()
        try {
            val mgr = BackupRestoreManager(context, passphraseStore = FakeStore(present = true)).apply {
                encryptionPolicy = BackupRestoreManager.EncryptionPolicy.HEADLESS_MANDATORY
            }
            assertThrows(BackupRestoreManager.BackupDecryptException::class.java) {
                mgr.buildSettingsImportPlan(Uri.fromFile(plain), scratch)
            }
            assertTrue("nothing may be written by a refused import", scratch.all.isEmpty())

            mgr.encryptionPolicy = BackupRestoreManager.EncryptionPolicy.UI_DEFAULT
            val plan = mgr.buildSettingsImportPlan(Uri.fromFile(plain), scratch)
            assertTrue(
                "the interactive policy accepts the same plaintext file",
                plan.changes.any { it.key == "keyboard_height" },
            )
        } finally {
            scratch.edit().clear().commit()
            plain.delete()
        }
    }

    /** Cache files this invocation's `json_base64` decode may have left behind. */
    private fun base64TempFiles(): List<File> =
        context.cacheDir.listFiles().orEmpty()
            .filter { it.name.startsWith("import_base64_") }

    /**
     * ARC-033: the decoded `json_base64` payload lands in `cacheDir/import_base64_<ts>.json`
     * and nothing used to delete it — every automation run left one file of UNENCRYPTED
     * backup content there forever. [BackupRestoreActivity.onDestroy] now removes it.
     *
     * The REJECTED path is the one asserted here on purpose: the file is written before the
     * plaintext-payload refusal runs, so a cleanup placed only inside the import functions
     * would leak on exactly the hostile invocations that matter most.
     */
    @Test
    fun headlessImport_rejectedBase64Payload_leavesNoTempFileBehind() {
        install(present = true)
        base64TempFiles().forEach { it.delete() }

        val plaintextJson = """{"metadata":{},"preferences":{"keyboard_height":50}}"""
        val b64 = android.util.Base64.encodeToString(
            plaintextJson.toByteArray(Charsets.UTF_8), android.util.Base64.DEFAULT
        )
        val intent = Intent(context, BackupRestoreActivity::class.java).apply {
            action = BackupRestoreActivity.ACTION_IMPORT_SETTINGS
            putExtra("json_base64", b64)
        }
        ActivityScenario.launch<BackupRestoreActivity>(intent).use { }
        Thread.sleep(800)

        assertEquals(
            "rejected inline import must not leave a decoded payload in cacheDir",
            emptyList<String>(),
            base64TempFiles().map { it.name },
        )
    }

    /** Same cleanup on the ACCEPTED path, after the import has run to completion. */
    @Test
    fun headlessImport_acceptedBase64Payload_leavesNoTempFileBehind() {
        install(present = true)
        base64TempFiles().forEach { it.delete() }

        val json = """{"metadata":{},"preferences":{"keyboard_height":50}}"""
        val container = BackupCrypto.encrypt(
            json.toByteArray(Charsets.UTF_8),
            passphrase.toCharArray(),
            EncryptedBackupFormat.SETTINGS_JSON,
            System.currentTimeMillis(),
        )
        val b64 = android.util.Base64.encodeToString(container, android.util.Base64.DEFAULT)
        val intent = Intent(context, BackupRestoreActivity::class.java).apply {
            action = BackupRestoreActivity.ACTION_IMPORT_SETTINGS
            putExtra("json_base64", b64)
        }
        ActivityScenario.launch<BackupRestoreActivity>(intent).use { }
        Thread.sleep(800)

        assertEquals("accepted inline import should have reached the manager", 1, importCalls.get())
        assertEquals(
            "successful inline import must not leave a decoded payload in cacheDir",
            emptyList<String>(),
            base64TempFiles().map { it.name },
        )
    }

    @Test
    fun headlessImport_encryptedBase64_isApplied() {
        install(present = true)
        val json = """{"metadata":{},"preferences":{"keyboard_height":50}}"""
        val container = BackupCrypto.encrypt(
            json.toByteArray(Charsets.UTF_8),
            passphrase.toCharArray(),
            EncryptedBackupFormat.SETTINGS_JSON,
            System.currentTimeMillis(),
        )
        val b64 = android.util.Base64.encodeToString(container, android.util.Base64.DEFAULT)
        val intent = Intent(context, BackupRestoreActivity::class.java).apply {
            action = BackupRestoreActivity.ACTION_IMPORT_SETTINGS
            putExtra("json_base64", b64)
        }
        ActivityScenario.launch<BackupRestoreActivity>(intent).use { }
        Thread.sleep(800)
        assertEquals("valid ciphertext import should reach the manager", 1, importCalls.get())
    }
}
