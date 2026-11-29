package tribixbite.cleverkeys

import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.net.Uri
import android.util.DisplayMetrics
import android.util.Log
import com.google.common.truth.Truth.assertThat
import io.mockk.*
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.backup.BackupSection
import tribixbite.cleverkeys.backup.ShortSwipeImporter
import tribixbite.cleverkeys.contextaware.BigramStore
import tribixbite.cleverkeys.contextaware.TrigramStore
import tribixbite.cleverkeys.customization.ShortSwipeCustomizationManager
import tribixbite.cleverkeys.personalization.UserVocabulary
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Pre-tag Fable audit (2026-11-28, LOW): a full backup reported success with sections missing.
 * A clipboard that could not be read (`exportToJSON` → null) was left out silently, learned-data
 * failures were only logged, and the `oversized_skipped` count the clipboard export writes was
 * never read. And (item 7) an `OutOfMemoryError` building the clipboard JSON escaped
 * `catch (e: Exception)` and ended the process.
 *
 * Every export result now lists the sections it could not include ([BackupSection]) and the
 * entries left out as too large to read; a restore reports the entries its file left out.
 * Mock tier, the [BackupRestoreFullBackupTest] boundary: the manager's own code runs unmocked.
 */
class BackupExportCompletenessTest {

    private lateinit var context: Context
    private lateinit var contentResolver: ContentResolver
    private lateinit var prefs: SharedPreferences
    private lateinit var clipboardDb: ClipboardDatabase
    private lateinit var bigrams: BigramStore
    private lateinit var trigrams: TrigramStore
    private lateinit var vocabulary: UserVocabulary
    private val output = ByteArrayOutputStream()

    private fun clipboardJson(oversized: Int = 0) = JSONObject().apply {
        put("active_entries", org.json.JSONArray())
        put("pinned_entries", org.json.JSONArray())
        put("todo_entries", org.json.JSONArray())
        put("total_active", 0); put("total_pinned", 0); put("total_todo", 0)
        put("export_date", "2026-11-28 00:00:00")
        if (oversized > 0) put("oversized_skipped", oversized)
    }

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        context = mockk(relaxed = true)
        contentResolver = mockk(relaxed = true)
        val packageManager = mockk<PackageManager>(relaxed = true)
        val resources = mockk<Resources>(relaxed = true)
        every { context.packageName } returns "tribixbite.cleverkeys"
        every { context.packageManager } returns packageManager
        every { context.resources } returns resources
        every { context.contentResolver } returns contentResolver
        every { context.filesDir } returns File(System.getProperty("java.io.tmpdir"), "ck-completeness-files")
        every { context.cacheDir } returns
            File(System.getProperty("java.io.tmpdir"), "ck-completeness-cache").also { it.mkdirs() }
        val pkgInfo = mockk<PackageInfo>(relaxed = true).also { it.versionName = "2.0.0-test" }
        every { packageManager.getPackageInfo(any<String>(), 0) } returns pkgInfo
        val dm = mockk<DisplayMetrics>(relaxed = true).also { it.widthPixels = 1080; it.heightPixels = 2400 }
        every { resources.displayMetrics } returns dm

        prefs = mockk(relaxed = true)
        every { prefs.all } returns emptyMap()
        every { prefs.getString(any(), any()) } returns "{}"
        every { prefs.getStringSet(any(), any()) } returns emptySet()
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { prefs.edit() } returns editor
        every { editor.commit() } returns true
        mockkStatic(DirectBootAwarePreferences::get_shared_preferences)
        every { DirectBootAwarePreferences.get_shared_preferences(any()) } returns prefs

        clipboardDb = mockk(relaxed = true)
        mockkObject(ClipboardDatabase.Companion)
        every { ClipboardDatabase.getInstance(any()) } returns clipboardDb
        every { clipboardDb.exportToJSON(any(), any()) } returns clipboardJson()
        every { clipboardDb.getReferencedMediaPaths(any()) } returns emptySet()
        every { clipboardDb.getAllReferencedMediaPaths() } returns emptySet()
        every { clipboardDb.importFromJSON(any()) } returns intArrayOf(0, 0, 0, 0, 0, 0)

        mockkObject(ShortSwipeCustomizationManager.Companion)
        val ssm = mockk<ShortSwipeCustomizationManager>(relaxed = true)
        every { ShortSwipeCustomizationManager.getInstance(any()) } returns ssm
        every { ssm.exportToJson() } returns "{}"
        mockkConstructor(ClipboardMediaManager::class)
        every { anyConstructed<ClipboardMediaManager>().cleanupOrphans(any()) } returns Unit

        // The learned stores read cleanly unless a test makes one fail.
        bigrams = mockk(relaxed = true) { every { getKnownLanguages() } returns emptySet() }
        trigrams = mockk(relaxed = true) { every { getKnownLanguages() } returns emptySet() }
        vocabulary = mockk(relaxed = true) { every { exportToJson() } returns "[]" }
        mockkObject(BigramStore.Companion, TrigramStore.Companion, UserVocabulary.Companion)
        every { BigramStore.getInstance(any()) } returns bigrams
        every { TrigramStore.getInstance(any()) } returns trigrams
        every { UserVocabulary.getInstance(any()) } returns vocabulary
    }

    @After
    fun tearDown() = unmockkAll()

    private fun manager() = BackupRestoreManager(context, mockk<ShortSwipeImporter>(relaxed = true))

    private fun outputUri(): Uri = mockk<Uri>(relaxed = true).also {
        every { it.scheme } returns "content"
        every { contentResolver.openOutputStream(it) } returns output
        every { contentResolver.openOutputStream(it, any()) } returns output
    }

    private fun inputUri(bytes: ByteArray): Uri = mockk<Uri>(relaxed = true).also {
        every { it.scheme } returns "content"
        every { contentResolver.openInputStream(it) } answers { ByteArrayInputStream(bytes) }
    }

    // ── full backup ───────────────────────────────────────────────────────────────────

    @Test
    fun aCompleteFullBackupListsNoMissingSection() {
        val result = manager().exportFullBackup(outputUri(), prefs)
        assertThat(result.success).isTrue()
        assertThat(result.failedSections).isEmpty()
        assertThat(result.oversizedSkipped).isEqualTo(0)
    }

    @Test
    fun anUnreadableClipboardIsListedAsMissing() {
        every { clipboardDb.exportToJSON(any(), any()) } returns null
        val result = manager().exportFullBackup(outputUri(), prefs)
        assertThat(result.success).isTrue()
        assertThat(result.failedSections).contains(BackupSection.CLIPBOARD)
    }

    @Test
    fun runningOutOfMemoryOnTheClipboardIsListedAsMissingNotACrash() {
        every { clipboardDb.exportToJSON(any(), any()) } throws OutOfMemoryError("Java heap space")
        val result = manager().exportFullBackup(outputUri(), prefs)
        assertThat(result.success).isTrue()
        assertThat(result.failedSections).contains(BackupSection.CLIPBOARD)
    }

    @Test
    fun unreadableMediaReferencesAreListedAsMissing() {
        every { clipboardDb.getReferencedMediaPaths(any()) } returns null
        val result = manager().exportFullBackup(outputUri(), prefs)
        assertThat(result.success).isTrue()
        assertThat(result.failedSections).containsExactly(BackupSection.CLIPBOARD_MEDIA)
    }

    @Test
    fun aFailedLearnedStoreIsListedAsMissing() {
        every { trigrams.getKnownLanguages() } throws IllegalStateException("trigram db locked")
        val result = manager().exportFullBackup(outputUri(), prefs)
        assertThat(result.success).isTrue()
        assertThat(result.failedSections).containsExactly(BackupSection.LEARNED_DATA)
    }

    @Test
    fun oversizedClipboardRowsAreCounted() {
        every { clipboardDb.exportToJSON(any(), any()) } returns clipboardJson(oversized = 3)
        assertThat(manager().exportFullBackup(outputUri(), prefs).oversizedSkipped).isEqualTo(3)
    }

    // ── single-section exports ────────────────────────────────────────────────────────

    @Test
    fun theDictionaryExportListsAFailedLearnedStore() {
        every { vocabulary.exportToJson() } throws IllegalStateException("vocabulary unreadable")
        val summary = manager().exportDictionaries(outputUri())
        assertThat(summary.failedSections).containsExactly(BackupSection.LEARNED_DATA)
    }

    @Test
    fun theClipboardExportsCountOversizedRows() {
        every { clipboardDb.exportToJSON(any(), any()) } returns clipboardJson(oversized = 2)
        assertThat(manager().exportClipboardHistory(outputUri()).oversizedSkipped).isEqualTo(2)
        assertThat(manager().exportClipboardHistoryZip(outputUri()).oversizedSkipped).isEqualTo(2)
    }

    @Test
    fun runningOutOfMemoryOnAClipboardExportIsAReportedFailure() {
        every { clipboardDb.exportToJSON(any(), any()) } throws OutOfMemoryError("Java heap space")
        val thrown = runCatching { manager().exportClipboardHistory(outputUri()) }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(Exception::class.java)
        assertThat(IoFailureClassifier.classify(thrown!!)).isEqualTo(IoFailureReason.TOO_LARGE)
    }

    @Test
    fun aClipboardZipWhoseMediaCannotBeListedFails() {
        every { clipboardDb.getReferencedMediaPaths(any()) } returns null
        assertThat(runCatching { manager().exportClipboardHistoryZip(outputUri()) }.isFailure).isTrue()
    }

    // ── restores read the file's count ────────────────────────────────────────────────

    @Test
    fun aClipboardRestoreReportsTheRowsItsFileLeftOut() {
        val bytes = clipboardJson(oversized = 4).toString().toByteArray(Charsets.UTF_8)
        val result = manager().importClipboardHistory(inputUri(bytes))
        assertThat(result.sourceOversizedSkipped).isEqualTo(4)
    }
}
