package tribixbite.cleverkeys

import android.app.Instrumentation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.net.Uri
import androidx.lifecycle.Lifecycle
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.backup.ScreenMetrics
import tribixbite.cleverkeys.backup.SettingsImportPlan
import tribixbite.cleverkeys.backup.crypto.BackupCrypto
import tribixbite.cleverkeys.backup.crypto.BackupPassphraseStore
import tribixbite.cleverkeys.backup.crypto.EncryptedBackupFormat
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The headless (`am start`, Termux, Tasker) entry point [BackupRestoreActivity], past the
 * encryption gates [BackupRestoreActivityHeadlessEncryptionTest] covers: where each invocation
 * goes, what it refuses, and what it writes.
 *
 * Pinned:
 *  - Opened without a backup action, or with one that carries no file, it sends the user to
 *    Settings' Backup & Restore section and runs nothing.
 *  - A second action within [BackupRestoreActivity.MIN_HEADLESS_ACTION_SPACING_MS] is refused.
 *  - A target served by the app's own FileProvider is refused (it serves private files).
 *  - An undecodable `json_base64` extra imports nothing and leaves no scratch file.
 *  - The `--es passphrase` import override is honoured ONLY when the user enabled it.
 *  - Dictionary and clipboard exports write an encrypted `CKENC1` file, and a dictionary import
 *    tells the keyboard to reload ([BackupRestoreActivity.ACTION_DICTIONARY_IMPORTED]).
 */
@RunWith(AndroidJUnit4::class)
class BackupRestoreActivityHeadlessDispatchTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private lateinit var outDir: File

    private val storedPassphrase = "dispatch-stored-pass"
    private val exportCalls = AtomicInteger(0)
    private val importCalls = AtomicInteger(0)

    /** Activities the one under test tried to start (intercepted, never launched). */
    private val startedActivities: MutableList<Intent> = Collections.synchronizedList(mutableListOf())
    private val startMonitor = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            if (intent.component?.className != SettingsActivity::class.java.name) return null
            startedActivities.add(Intent(intent))
            return Instrumentation.ActivityResult(0, null)
        }
    }

    private inner class FakeStore(private val present: Boolean) : BackupPassphraseStore(context) {
        override fun hasPassphrase() = present
        override fun getPassphrase() = if (present) storedPassphrase.toCharArray() else null
        override fun setPassphrase(passphrase: CharArray) {}
        override fun clear() {}
    }

    /** Counts calls without touching the user's settings. */
    private inner class RecordingManager(store: BackupPassphraseStore) :
        BackupRestoreManager(context, passphraseStore = store) {
        override fun exportConfig(uri: Uri, prefs: SharedPreferences): Int {
            exportCalls.incrementAndGet()
            return 0
        }

        override fun buildSettingsImportPlan(uri: Uri, prefs: SharedPreferences): SettingsImportPlan {
            importCalls.incrementAndGet()
            return emptyPlan()
        }
    }

    /**
     * Really decrypts the settings file (into a scratch prefs file) and records whether that
     * worked, then hands back an empty plan, so nothing is applied to the user's settings.
     */
    private inner class DecryptProbeManager(store: BackupPassphraseStore) :
        BackupRestoreManager(context, passphraseStore = store) {
        val outcomes: MutableList<Boolean> = Collections.synchronizedList(mutableListOf())
        override fun buildSettingsImportPlan(uri: Uri, prefs: SharedPreferences): SettingsImportPlan {
            val scratch = context.getSharedPreferences("headless_dispatch_scratch", Context.MODE_PRIVATE)
            try {
                super.buildSettingsImportPlan(uri, scratch)
                outcomes.add(true)
            } catch (e: Exception) {
                outcomes.add(false)
                throw e
            }
            return emptyPlan()
        }
    }

    private fun emptyPlan() = SettingsImportPlan(
        sourceVersion = "test",
        sourceScreen = ScreenMetrics(1080, 2400, 3.0f),
        currentScreen = ScreenMetrics(1080, 2400, 3.0f),
        changes = emptyList(),
        parseSkippedKeys = emptyList(),
        internalRemoves = emptyList(),
        shortSwipeImportSize = 0,
        shortSwipeImportRawJson = null,
    )

    @Before
    fun setUp() {
        val shared = context.getExternalFilesDir(null) ?: error("no external files dir on this device")
        outDir = shared.resolve("activity-dispatch").apply { deleteRecursively(); mkdirs() }
        BackupRestoreActivity.resetHeadlessRateLimitForTest()
        instrumentation.addMonitor(startMonitor)
    }

    @After
    fun tearDown() {
        instrumentation.removeMonitor(startMonitor)
        outDir.deleteRecursively()
        BackupRestoreActivity.testManagerOverride = null
        BackupRestoreActivity.testPassphraseStoreOverride = null
        BackupRestoreActivity.resetHeadlessRateLimitForTest()
        DirectBootAwarePreferences.get_shared_preferences(context).edit()
            .remove(BackupRestoreActivity.PREF_ALLOW_INTENT_PASSPHRASE).commit()
        context.getSharedPreferences("headless_dispatch_scratch", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun installRecording(present: Boolean = true) {
        val store = FakeStore(present)
        BackupRestoreActivity.testPassphraseStoreOverride = store
        BackupRestoreActivity.testManagerOverride = RecordingManager(store)
    }

    private fun intent(action: String?, data: Uri? = null) =
        Intent(context, BackupRestoreActivity::class.java).apply {
            this.action = action
            this.data = data
        }

    private fun outFile(name: String) = File(outDir, "${System.nanoTime()}-$name")

    /** Launch, wait for the invocation to finish itself, and return its final state. */
    private fun runToEnd(intent: Intent): Lifecycle.State {
        ActivityScenario.launch<BackupRestoreActivity>(intent).use { scenario ->
            val deadline = System.currentTimeMillis() + 10_000
            while (scenario.state != Lifecycle.State.DESTROYED && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
            }
            return scenario.state
        }
    }

    private fun assertRedirectedToBackupSection() {
        assertEquals("exactly one redirect", 1, startedActivities.size)
        assertEquals("backup_restore", startedActivities[0].getStringExtra(SettingsActivity.EXTRA_SCROLL_TO))
    }

    private fun isEncryptedBackup(file: File): Boolean {
        val head = file.inputStream().use { it.readNBytesCompat(EncryptedBackupFormat.HEADER_LEN) }
        return EncryptedBackupFormat.headlessImportGate(head) == EncryptedBackupFormat.HeadlessImportGate.PROCEED
    }

    private fun java.io.InputStream.readNBytesCompat(n: Int): ByteArray {
        val buf = ByteArray(n)
        var filled = 0
        while (filled < n) {
            val r = read(buf, filled, n - filled)
            if (r < 0) break
            filled += r
        }
        return buf.copyOf(filled)
    }

    @Test
    fun openedWithoutAnActionItSendsTheUserToTheBackupSection() {
        installRecording()
        assertEquals(Lifecycle.State.DESTROYED, runToEnd(intent(action = null)))
        assertRedirectedToBackupSection()
        assertEquals(0, exportCalls.get() + importCalls.get())
    }

    @Test
    fun aBackupActionWithoutAFileRunsNothingAndRedirects() {
        installRecording()
        runToEnd(intent(BackupRestoreActivity.ACTION_EXPORT_SETTINGS))
        assertRedirectedToBackupSection()
        assertEquals("nothing to export to", 0, exportCalls.get())
    }

    @Test
    fun aSecondActionWithinTheSpacingIsRefused() {
        installRecording()
        // A fake clock: on a slow emulator one activity launch can take longer than the spacing,
        // and with the real clock the "too soon" export was accepted (CI run 47472164991).
        var now = 1_000_000L
        BackupRestoreActivity.headlessClock = { now }
        val spacing = BackupRestoreActivity.MIN_HEADLESS_ACTION_SPACING_MS

        runToEnd(intent(BackupRestoreActivity.ACTION_EXPORT_SETTINGS, Uri.fromFile(outFile("a.json"))))
        now += spacing - 1
        runToEnd(intent(BackupRestoreActivity.ACTION_EXPORT_SETTINGS, Uri.fromFile(outFile("b.json"))))
        assertEquals("the second export, inside the spacing, must not run", 1, exportCalls.get())

        // The refused action did not restart the spacing: from the accepted one, a full spacing
        // later a new action is accepted again.
        now += 1
        runToEnd(intent(BackupRestoreActivity.ACTION_EXPORT_SETTINGS, Uri.fromFile(outFile("c.json"))))
        assertEquals(2, exportCalls.get())
    }

    @Test
    fun aTargetServedByTheAppsOwnFileProviderIsRefused() {
        installRecording()
        val target = Uri.parse("content://${context.packageName}.fileprovider/clipboard_media/x.json")
        assertEquals(Lifecycle.State.DESTROYED, runToEnd(intent(BackupRestoreActivity.ACTION_EXPORT_SETTINGS, target)))
        assertEquals(0, exportCalls.get())
        assertTrue("a refusal is not a redirect", startedActivities.isEmpty())
    }

    @Test
    fun aUserPrefixedOwnFileProviderTargetIsRefused() {
        installRecording()
        val target = Uri.parse("content://0@${context.packageName}.fileprovider/clipboard_media/x.json")
        assertEquals(Lifecycle.State.DESTROYED, runToEnd(intent(BackupRestoreActivity.ACTION_EXPORT_SETTINGS, target)))
        assertEquals(0, exportCalls.get())
        assertTrue("a refusal is not a redirect", startedActivities.isEmpty())
    }

    /**
     * Android 13+ blocks another app's explicit intent that matches no filter, and these tests run
     * inside the app, where nothing is blocked: ask the package manager. The wiki's
     * `am start … --es json_base64 …` has no data URI (Saga, 2026-12-26).
     */
    @Test
    fun anImportWithoutADataUriMatchesAFilter() {
        fun matches(action: String) = context.packageManager
            .queryIntentActivities(Intent(action).setPackage(context.packageName), 0)
            .any { it.activityInfo.name == BackupRestoreActivity::class.java.name }
        for (action in listOf(
            BackupRestoreActivity.ACTION_IMPORT_SETTINGS,
            BackupRestoreActivity.ACTION_IMPORT_DICTIONARIES,
            BackupRestoreActivity.ACTION_IMPORT_CLIPBOARD,
        )) assertTrue(action, matches(action))
        assertFalse("an export needs its file", matches(BackupRestoreActivity.ACTION_EXPORT_SETTINGS))
    }

    @Test
    fun anUndecodableBase64ExtraImportsNothingAndLeavesNoScratchFile() {
        installRecording()
        val scratchBefore = context.cacheDir.listFiles().orEmpty().count { it.name.startsWith("import_base64_") }
        // A lone base64 character can never be decoded.
        runToEnd(intent(BackupRestoreActivity.ACTION_IMPORT_SETTINGS).putExtra("json_base64", "A"))
        assertEquals(0, importCalls.get())
        assertEquals(
            scratchBefore,
            context.cacheDir.listFiles().orEmpty().count { it.name.startsWith("import_base64_") },
        )
    }

    /** A settings backup encrypted with a password other than the stored one. */
    private fun settingsEncryptedWith(passphrase: String): File {
        val json = """{"metadata":{},"preferences":{"keyboard_height":50}}"""
        val container = BackupCrypto.encrypt(
            json.toByteArray(Charsets.UTF_8), passphrase.toCharArray(),
            EncryptedBackupFormat.SETTINGS_JSON, System.currentTimeMillis(),
        )
        return outFile("other-pass.ckenc").apply { writeBytes(container) }
    }

    private fun importWithIntentPassphrase(toggleOn: Boolean): List<Boolean> {
        val store = FakeStore(present = true)
        val probe = DecryptProbeManager(store)
        BackupRestoreActivity.testPassphraseStoreOverride = store
        BackupRestoreActivity.testManagerOverride = probe
        DirectBootAwarePreferences.get_shared_preferences(context).edit()
            .putBoolean(BackupRestoreActivity.PREF_ALLOW_INTENT_PASSPHRASE, toggleOn).commit()

        val file = settingsEncryptedWith("the-other-password")
        runToEnd(
            intent(BackupRestoreActivity.ACTION_IMPORT_SETTINGS, Uri.fromFile(file))
                .putExtra("passphrase", "the-other-password")
        )
        return probe.outcomes.toList()
    }

    @Test
    fun theIntentPassphraseIsIgnoredUnlessTheUserAllowedIt() {
        assertEquals(
            "toggle off: the stored password is used, and it does not open this file",
            listOf(false), importWithIntentPassphrase(toggleOn = false),
        )
    }

    @Test
    fun theIntentPassphraseOpensTheFileWhenTheUserAllowedIt() {
        assertEquals(listOf(true), importWithIntentPassphrase(toggleOn = true))
    }

    @Test
    fun dictionaryExportIsEncryptedAndItsImportTellsTheKeyboardToReload() {
        val store = FakeStore(present = true)
        BackupRestoreActivity.testPassphraseStoreOverride = store
        BackupRestoreActivity.testManagerOverride = BackupRestoreManager(context, passphraseStore = store)

        val file = outFile("dict.ckenc")
        runToEnd(intent(BackupRestoreActivity.ACTION_EXPORT_DICTIONARIES, Uri.fromFile(file)))
        assertTrue("the export wrote a file", file.length() > 0)
        assertTrue("a headless dictionary export is always encrypted", isEncryptedBackup(file))

        val reloaded = CountDownLatch(1)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) = reloaded.countDown()
        }
        val lbm = LocalBroadcastManager.getInstance(context)
        lbm.registerReceiver(receiver, IntentFilter(BackupRestoreActivity.ACTION_DICTIONARY_IMPORTED))
        try {
            BackupRestoreActivity.resetHeadlessRateLimitForTest()
            runToEnd(intent(BackupRestoreActivity.ACTION_IMPORT_DICTIONARIES, Uri.fromFile(file)))
            assertTrue("the keyboard is told to reload its dictionary", reloaded.await(5, TimeUnit.SECONDS))
        } finally {
            lbm.unregisterReceiver(receiver)
        }
    }

    @Test
    fun clipboardExportIsEncrypted() {
        val store = FakeStore(present = true)
        BackupRestoreActivity.testPassphraseStoreOverride = store
        BackupRestoreActivity.testManagerOverride = BackupRestoreManager(context, passphraseStore = store)

        val file = outFile("clip.ckenc")
        runToEnd(intent(BackupRestoreActivity.ACTION_EXPORT_CLIPBOARD, Uri.fromFile(file)))
        assertTrue("the export wrote a file", file.length() > 0)
        assertTrue("a headless clipboard export is always encrypted", isEncryptedBackup(file))
    }

    @Test
    fun aSettingsExportThatFailsStillEndsTheInvocation() {
        val store = FakeStore(present = true)
        BackupRestoreActivity.testPassphraseStoreOverride = store
        BackupRestoreActivity.testManagerOverride = object : BackupRestoreManager(context, passphraseStore = store) {
            override fun exportConfig(uri: Uri, prefs: SharedPreferences): Int {
                exportCalls.incrementAndGet()
                throw java.io.IOException("disk full")
            }
        }
        val state = runToEnd(intent(BackupRestoreActivity.ACTION_EXPORT_SETTINGS, Uri.fromFile(outFile("f.json"))))
        assertEquals(1, exportCalls.get())
        assertEquals("a failed export must not leave the invisible activity open", Lifecycle.State.DESTROYED, state)
    }
}
