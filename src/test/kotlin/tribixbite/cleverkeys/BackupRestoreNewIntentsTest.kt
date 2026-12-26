package tribixbite.cleverkeys

import android.content.ContentResolver
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.net.Uri
import android.util.DisplayMetrics
import android.util.Log
import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.backup.ShortSwipeImportMode
import tribixbite.cleverkeys.backup.ShortSwipeImporter
import tribixbite.cleverkeys.backup.crypto.BackupCrypto
import tribixbite.cleverkeys.backup.crypto.BackupPassphraseStore
import tribixbite.cleverkeys.backup.crypto.EncryptedBackupFormat
import tribixbite.cleverkeys.customization.ShortSwipeCustomizationManager
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * An import that adds keys starting other apps asks first (audit item H-2, 2026-12-25), on each
 * way through the real [BackupRestoreManager]: the previewed settings import
 * ([BackupRestoreManager.applySettingsImportPlan]), the headless one
 * ([BackupRestoreManager.importConfig]) and the full restore. Nothing is written before a yes or
 * after a no, the file is opened once, and what was asked about is what is written.
 */
class BackupRestoreNewIntentsTest {

    private val root = File("build/test-work/backup-new-intents")
    private val cache = File(root, "cache")
    private val media = File(root, "files/clipboard_media/a.bin")
    private lateinit var context: Context
    private lateinit var contentResolver: ContentResolver
    private lateinit var clipboardDb: ClipboardDatabase
    private lateinit var shortSwipeImporter: ShortSwipeImporter
    private lateinit var phoneSwipes: ShortSwipeCustomizationManager
    private val prefs = TypedFakePreferences(mapOf("custom_words_en" to """{"alpha":100}"""))
    private val before = prefs.values.toMap()
    private var opened = 0

    private val intent = """{"name":"Call","action":"android.intent.action.VIEW","data":"tel:1"}"""
    private val extraKeys = """["tab","go:intent:'${intent.replace("\"", "\\\"")}'"]"""
    private val shortSwipes =
        """{"version":2,"mappings":{"a":{"N":{"displayText":"x","actionType":"TEXT","actionValue":"x"}}}}"""
    private val config = """{"preferences":{"custom_extra_keys":$extraKeys},"short_swipe_customizations":$shortSwipes}"""
    private val plainConfig = """{"preferences":{"custom_extra_keys":["tab"]}}"""

    @Before
    fun setUp() {
        root.deleteRecursively()
        cache.mkdirs()
        media.parentFile!!.mkdirs()
        media.writeText("original")
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        contentResolver = mockk(relaxed = true)
        val packages = mockk<PackageManager>(relaxed = true) {
            every { getPackageInfo(any<String>(), 0) } returns mockk<PackageInfo>(relaxed = true).also { it.versionName = "test" }
        }
        val display = mockk<DisplayMetrics>(relaxed = true).also {
            it.widthPixels = 1080; it.heightPixels = 2400; it.density = 3f
        }
        val res = mockk<Resources>(relaxed = true) { every { displayMetrics } returns display }
        context = mockk(relaxed = true) {
            every { packageName } returns "tribixbite.cleverkeys"
            every { packageManager } returns packages
            every { resources } returns res
            every { filesDir } returns File(root, "files")
            every { cacheDir } returns cache
        }
        every { context.contentResolver } returns contentResolver
        shortSwipeImporter = mockk(relaxed = true) {
            coEvery { importFromJson(any(), any()) } returns 1
        }
        mockkStatic(DirectBootAwarePreferences::get_shared_preferences)
        every { DirectBootAwarePreferences.get_shared_preferences(any()) } returns prefs
        clipboardDb = mockk(relaxed = true) {
            every { getAllReferencedMediaPaths() } returns emptySet()
            every { importFromJSON(any()) } returns IntArray(6)
        }
        mockkObject(ClipboardDatabase.Companion)
        every { ClipboardDatabase.getInstance(any()) } returns clipboardDb
        phoneSwipes = mockk(relaxed = true) { every { exportToJson() } returns "{}" }
        mockkObject(ShortSwipeCustomizationManager.Companion)
        every { ShortSwipeCustomizationManager.getInstance(any()) } returns phoneSwipes
        mockkConstructor(ClipboardMediaManager::class)
        every { anyConstructed<ClipboardMediaManager>().getMediaFile(any()) } answers { File(root, "files/${firstArg<String>()}") }
        every { anyConstructed<ClipboardMediaManager>().generateThumbnail(any(), any()) } returns null
        every { anyConstructed<ClipboardMediaManager>().cleanupOrphans(any()) } returns Unit
    }

    @After
    fun tearDown() {
        unmockkAll()
        root.deleteRecursively()
    }

    private fun manager(store: BackupPassphraseStore? = null) =
        if (store == null) BackupRestoreManager(context, shortSwipeImporter)
        else BackupRestoreManager(context, shortSwipeImporter, passphraseStore = store)

    /** A document that serves [first] once and something else to whoever opens it again. */
    private fun document(first: ByteArray): Uri {
        val uri = mockk<Uri>(relaxed = true) {
            every { scheme } returns "content"
            every { lastPathSegment } returns "backup"
        }
        every { contentResolver.openInputStream(uri) } answers {
            ByteArrayInputStream(if (opened++ == 0) first else "changed".toByteArray())
        }
        return uri
    }

    private fun fullBackup(config: String): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            listOf(
                BackupRestoreManager.ENTRY_MANIFEST to """{"format":"cleverkeys_full_backup",
                    "format_version":${BackupRestoreManager.FULL_BACKUP_FORMAT_VERSION},"app_version":"test"}""",
                BackupRestoreManager.ENTRY_CONFIG to config,
                BackupRestoreManager.ENTRY_DICTIONARIES to """{"custom_words_by_language":{"en":{"gamma":120}}}""",
                BackupRestoreManager.ENTRY_CLIPBOARD_JSON to """{"total_active":0,"total_pinned":0,"total_todo":0}""",
                "clipboard_media/a.bin" to "replacement",
                "clipboard_media/b.bin" to "new",
            ).forEach { (name, text) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
    }.toByteArray()

    private fun assertNothingWritten() {
        assertThat(prefs.values).isEqualTo(before)
        assertThat(prefs.commits).isEqualTo(0)
        assertThat(media.readText()).isEqualTo("original")
        assertThat(File(media.parentFile, "b.bin").exists()).isFalse()
        assertThat(cache.list().orEmpty().toList()).isEmpty()
        coVerify(exactly = 0) { shortSwipeImporter.importFromJson(any(), any()) }
        coVerify(exactly = 0) { shortSwipeImporter.restore(any()) }
        verify(exactly = 0) { clipboardDb.importFromJSON(any()) }
    }

    private val asked = mutableListOf<List<String>>()

    /** Records the question, checks that nothing is written yet, and answers [yes]. */
    private fun answer(yes: Boolean): (List<String>) -> Boolean = {
        asked += it
        assertNothingWritten()
        yes
    }

    private fun storedExtraKeys() = prefs.values["custom_extra_keys"] as? String

    // ── Headless settings import ─────────────────────────────────────────────

    @Test
    fun aRefusedSettingsImportWritesNothing() {
        val result = manager().importConfig(document(config.toByteArray()), prefs, answer(false))
        assertThat(asked).containsExactly(listOf(intent))
        assertThat(result.declined).isTrue()
        assertNothingWritten()
    }

    @Test
    fun anAcceptedSettingsImportWritesWhatWasAskedAbout() {
        val result = manager().importConfig(document(config.toByteArray()), prefs, answer(true))
        assertThat(asked).containsExactly(listOf(intent))
        assertThat(result.declined).isFalse()
        assertThat(storedExtraKeys()).contains("tel:1")
        coVerify(exactly = 1) { shortSwipeImporter.importFromJson(any(), false) }
        assertThat(opened).isEqualTo(1)
    }

    @Test
    fun aCallerThatCannotAskInstallsNoSuchKeys() {
        assertThat(manager().importConfig(document(config.toByteArray()), prefs).declined).isTrue()
        opened = 0
        assertThat(manager().importFullBackup(document(fullBackup(config)), prefs).declined).isTrue()
        assertNothingWritten()
    }

    @Test
    fun aBackupWithoutNewIntentsIsImportedWithoutAQuestion() {
        val result = manager().importConfig(document(plainConfig.toByteArray()), prefs, answer(false))
        assertThat(asked).isEmpty()
        assertThat(result.declined).isFalse()
        assertThat(storedExtraKeys()).isEqualTo("""["tab"]""")
    }

    // ── Previewed settings import ────────────────────────────────────────────

    @Test
    fun aPreviewedImportAsksOnlyAboutWhatTheUserKeptIn() {
        val m = manager()
        val plan = m.buildSettingsImportPlan(document(config.toByteArray()), prefs)

        val refused = m.applySettingsImportPlan(
            plan, emptySet(), ShortSwipeImportMode.MERGE, prefs, ShortSwipeImportMode.MERGE, approveIntents = answer(false),
        )
        assertThat(refused.declined).isTrue()
        assertNothingWritten()

        val without = m.applySettingsImportPlan(
            plan, setOf("custom_extra_keys"), ShortSwipeImportMode.SKIP, prefs, ShortSwipeImportMode.SKIP,
            approveIntents = answer(false),
        )
        assertThat(without.declined).isFalse()
        assertThat(asked).hasSize(1)
        assertThat(opened).isEqualTo(1)
    }

    // ── Full restore ─────────────────────────────────────────────────────────

    @Test
    fun aRefusedFullRestoreWritesNothing() {
        val result = manager().importFullBackup(document(fullBackup(config)), prefs, answer(false))
        assertThat(asked).containsExactly(listOf(intent))
        assertThat(result.declined).isTrue()
        assertThat(result.success).isFalse()
        assertNothingWritten()
    }

    @Test
    fun anAcceptedFullRestoreWritesEverythingItRead() {
        val result = manager().importFullBackup(document(fullBackup(config)), prefs, answer(true))
        assertThat(asked).containsExactly(listOf(intent))
        assertThat(result.errorMessage).isNull()
        assertThat(result.success).isTrue()
        assertThat(storedExtraKeys()).contains("tel:1")
        assertThat(prefs.values["custom_words_en"].toString()).contains("gamma")
        assertThat(media.readText()).isEqualTo("replacement")
        assertThat(File(media.parentFile, "b.bin").readText()).isEqualTo("new")
        verify(exactly = 1) { clipboardDb.importFromJSON(any()) }
        assertThat(cache.list().orEmpty().toList()).isEmpty()
        assertThat(opened).isEqualTo(1)
    }

    @Test
    fun aFullRestoreWithoutNewIntentsAsksNothing() {
        val result = manager().importFullBackup(document(fullBackup(plainConfig)), prefs, answer(false))
        assertThat(asked).isEmpty()
        assertThat(result.success).isTrue()
    }

    /** What the phone's own short swipes start already is not new to it. */
    @Test
    fun aFullRestoreComparesWithThePhonesShortSwipes() {
        every { phoneSwipes.exportToJson() } returns """{"version":2,"mappings":{"q":{"N":
            {"displayText":"x","actionType":"INTENT","actionValue":"${intent.replace("\"", "\\\"")}"}}}}"""
        val result = manager().importFullBackup(document(fullBackup(config)), prefs, answer(false))
        assertThat(asked).isEmpty()
        assertThat(result.success).isTrue()
    }

    /** The answer can take minutes and the process can die: no decrypted file waits with the user. */
    @Test
    fun noDecryptedFileExistsWhileAnEncryptedRestoreAsks() {
        val store = mockk<BackupPassphraseStore>(relaxed = true) {
            every { hasPassphrase() } returns true
            every { getPassphrase() } answers { "secret".toCharArray() }
        }
        val container = BackupCrypto.encrypt(
            fullBackup(config), "secret".toCharArray(), EncryptedBackupFormat.FULL_BACKUP_ZIP, 0L,
        )
        // assertNothingWritten, run by the question, finds the cache directory empty.
        val result = manager(store).importFullBackup(document(container), prefs, answer(true))
        assertThat(asked).containsExactly(listOf(intent))
        assertThat(result.success).isTrue()
        assertThat(media.readText()).isEqualTo("replacement")
    }

    @Test
    fun aRestoreThatFailsAfterTheYesIsStillRolledBack() {
        every { clipboardDb.importFromJSON(any()) } throws RuntimeException("disk full")
        val result = manager().importFullBackup(document(fullBackup(config)), prefs, answer(true))
        assertThat(result.success).isFalse()
        assertThat(result.declined).isFalse()
        assertThat(prefs.values).isEqualTo(before)
        assertThat(media.readText()).isEqualTo("original")
        assertThat(File(media.parentFile, "b.bin").exists()).isFalse()
        assertThat(cache.list().orEmpty().toList()).isEmpty()
    }
}
