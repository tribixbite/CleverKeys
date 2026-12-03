package tribixbite.cleverkeys

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Instrumented tests for post-v1.3.0 review fixes.
 *
 * Covers:
 * - Item 10: ClipboardMediaManager on an unlocked device (its Direct Boot guard lets the file
 *   operations run): each operation is checked against real files under `clipboard_media/`
 * - Item 8:  Timestamp-based expand state keying (ClipboardEntry.timestamp uniqueness)
 * - Item 3:  applySizeLimitBytes counts the media file on disk
 *
 * DESTRUCTIVE on a phone in use: the clipboard tests delete every row of the app's real
 * `clipboard_entries` table, and the media tests run `clearAll()` / `cleanupOrphans()` on the real
 * `clipboard_media/` directory, which deletes every saved clipboard image. Fine on an emulator.
 *
 * Test audit 2026-12-03: four tests that called only platform APIs (UserManager, a
 * ContentObserver whose latch was never awaited, `Settings.Secure.getUriFor`,
 * InputMethodManager) are gone, as is a duplicate of [testTimestampSurvivesContentEdit]; the
 * media-manager tests used to call and return, or assert `>= 0`.
 */
@RunWith(AndroidJUnit4::class)
class PostReviewFixesInstrumentedTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        TestConfigHelper.ensureConfigInitialized(context)
    }

    // =========================================================================
    // Item 10: Direct Boot guard for ClipboardMediaManager
    // =========================================================================

    @Test
    fun testClipboardMediaManagerSaveMediaOnUnlockedDevice() {
        // Verify that ClipboardMediaManager doesn't throw on an unlocked device.
        // saveMedia with a bogus URI should return null (no crash from Direct Boot guard).
        val manager = ClipboardMediaManager(context)
        val result = manager.saveMedia(
            android.net.Uri.parse("content://fake/nonexistent"),
            "image/jpeg"
        )
        // Expected: null (URI doesn't exist), NOT a crash from Direct Boot
        assertNull("Should return null for invalid URI, not crash", result)
    }

    /** A file strictly inside `clipboard_media/<partition>/` under the app's files dir. */
    private fun mediaFile(partition: String, name: String, bytes: Int = 16): File =
        File(context.filesDir, "${ClipboardMediaManager.MEDIA_DIR}/$partition/$name").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(bytes))
        }

    @Test
    fun testClipboardMediaManagerDeleteMediaOnUnlockedDevice() {
        val manager = ClipboardMediaManager(context)
        val file = mediaFile("t01", "delete.jpg")
        manager.deleteMedia("${ClipboardMediaManager.MEDIA_DIR}/t01/delete.jpg")
        assertFalse("deleteMedia removes the file", file.exists())
        assertFalse("and its now-empty partition directory", file.parentFile!!.exists())
        // A missing file is a no-op, not a crash.
        manager.deleteMedia("${ClipboardMediaManager.MEDIA_DIR}/t01/delete.jpg")
    }

    @Test
    fun testClipboardMediaManagerClearAllOnUnlockedDevice() {
        val manager = ClipboardMediaManager(context)
        val a = mediaFile("t02", "a.jpg")
        val b = mediaFile("t03", "b.png")
        manager.clearAll()
        assertFalse(a.exists())
        assertFalse(b.exists())
        val base = File(context.filesDir, ClipboardMediaManager.MEDIA_DIR)
        assertTrue("the media directory is recreated, empty", base.isDirectory && base.listFiles()!!.isEmpty())
    }

    @Test
    fun testClipboardMediaManagerCleanupOrphansOnUnlockedDevice() {
        val manager = ClipboardMediaManager(context)
        val kept = mediaFile("t04", "kept.jpg")
        val orphan = mediaFile("t04", "orphan.jpg")
        val orphanAlone = mediaFile("t05", "alone.jpg")
        manager.cleanupOrphans(setOf("${ClipboardMediaManager.MEDIA_DIR}/t04/kept.jpg"))
        assertTrue("a referenced file stays", kept.exists())
        assertFalse("an unreferenced file goes", orphan.exists())
        assertFalse(orphanAlone.exists())
        assertFalse("an emptied partition directory goes", orphanAlone.parentFile!!.exists())
        kept.delete()
        kept.parentFile!!.delete()
    }

    @Test
    fun testClipboardMediaManagerStorageStatsOnUnlockedDevice() {
        val manager = ClipboardMediaManager(context)
        val (countBefore, sizeBefore) = manager.getStorageStats()
        val file = mediaFile("t06", "stats.bin", bytes = 10 * 1024)
        try {
            val (count, size) = manager.getStorageStats()
            assertEquals("one more file", countBefore + 1, count)
            assertEquals("10 KB more", sizeBefore + 10 * 1024, size)
        } finally {
            file.delete()
            file.parentFile!!.delete()
        }
    }

    // =========================================================================
    // Item 8: Timestamp-based expand state keying
    // =========================================================================

    @Test
    fun testClipboardEntryTimestampsAreUniqueAcrossAdds() {
        // Verify that entries added with small delays have unique timestamps
        val db = ClipboardDatabase.getInstance(context)
        db.writableDatabase.delete("clipboard_entries", null, null)

        val futureExpiry = System.currentTimeMillis() + 3600_000L
        db.addClipboardEntry("Entry A", futureExpiry)
        Thread.sleep(5) // Small delay for timestamp uniqueness
        db.addClipboardEntry("Entry B", futureExpiry)
        Thread.sleep(5)
        db.addClipboardEntry("Entry C", futureExpiry)

        val entries = db.getActiveClipboardEntries()
        assertEquals("Should have 3 entries", 3, entries.size)

        // All timestamps should be unique
        val timestamps = entries.map { it.timestamp }.toSet()
        assertEquals("All timestamps should be unique", 3, timestamps.size)

        // Clean up
        db.writableDatabase.delete("clipboard_entries", null, null)
    }

    @Test
    fun testTimestampSurvivesContentEdit() {
        // Verify that editing content doesn't change the timestamp
        // (critical for timestamp-keyed expand state stability)
        val db = ClipboardDatabase.getInstance(context)
        db.writableDatabase.delete("clipboard_entries", null, null)

        val futureExpiry = System.currentTimeMillis() + 3600_000L
        db.addClipboardEntry("Original", futureExpiry)
        val originalTs = db.getActiveClipboardEntries()[0].timestamp

        // Edit the content
        db.updateHistoryEntryContent("Original", "Edited")
        val editedTs = db.getActiveClipboardEntries()[0].timestamp

        assertEquals("Timestamp should survive content edit", originalTs, editedTs)

        // Clean up
        db.writableDatabase.delete("clipboard_entries", null, null)
    }

    // =========================================================================
    // Item 3: applySizeLimitBytes Pair return + media path cleanup
    // (Additional integration-level tests beyond ClipboardMediaDatabaseTest)
    // =========================================================================

    @Test
    fun testApplySizeLimitBytesTextOnlyReturnsPairWithEmptyPaths() {
        // Text-only entries should return empty media paths list
        val db = ClipboardDatabase.getInstance(context)
        db.writableDatabase.delete("clipboard_entries", null, null)

        val futureExpiry = System.currentTimeMillis() + 3600_000L
        // Add 2MB+ of text entries to exceed 1MB limit
        // Each entry must have UNIQUE content (dedup rejects duplicates)
        for (i in 1..2100) {
            db.addClipboardEntry("Entry_${i}_${"X".repeat(1000)}", futureExpiry)
            Thread.sleep(1)
        }

        val (removed, mediaPaths) = db.applySizeLimitBytes(1)
        assertTrue("Should delete oldest entries to get under 1MB", removed > 0)
        assertTrue("Text-only entries have no media paths", mediaPaths.isEmpty())

        // Clean up
        db.writableDatabase.delete("clipboard_entries", null, null)
    }

    /**
     * The media file on disk counts toward the size limit when `filesDir` is given: two media
     * rows whose rows are a few KB but whose files are 600 KB each go over 1 MB together, so the
     * older one is removed and its media path returned. The same rows without `filesDir` fit
     * (the control), so the result can only come from reading the files. The newest row is
     * always kept ([ClipboardSizePolicy.idsOverSizeBudget]), so one row could never show it.
     */
    @Test
    fun testApplySizeLimitBytesWithActualMediaFileOnDisk() {
        val db = ClipboardDatabase.getInstance(context)
        db.writableDatabase.delete("clipboard_entries", null, null)

        val olderPath = "${ClipboardMediaManager.MEDIA_DIR}/test_aslb/older.jpg"
        val newerPath = "${ClipboardMediaManager.MEDIA_DIR}/test_aslb/newer.jpg"
        val older = mediaFile("test_aslb", "older.jpg", bytes = 600 * 1024)
        val newer = mediaFile("test_aslb", "newer.jpg", bytes = 600 * 1024)
        try {
            val futureExpiry = System.currentTimeMillis() + 3600_000L
            for ((name, path) in listOf("older.jpg" to olderPath, "newer.jpg" to newerPath)) {
                db.addMediaClipboardEntry(
                    content = name,
                    expiryTimestamp = futureExpiry,
                    mimeType = "image/jpeg",
                    thumbnailBlob = ByteArray(5000),
                    mediaPath = path,
                    contentHash = "sha256_$name"
                )
                Thread.sleep(5) // distinct timestamps: the limit keeps rows newest first
            }
            assertEquals(2, db.getActiveClipboardEntries().size)

            val (removedWithoutFiles, _) = db.applySizeLimitBytes(1)
            assertEquals("rows alone are ~10 KB: nothing goes without filesDir", 0, removedWithoutFiles)

            val (removed, mediaPaths) = db.applySizeLimitBytes(1, context.filesDir)
            assertEquals("1.2 MB of files over a 1 MB limit: the older row goes", 1, removed)
            assertEquals(listOf(olderPath), mediaPaths)
            assertEquals(listOf("newer.jpg"), db.getActiveClipboardEntries().map { it.content })
        } finally {
            older.delete()
            newer.delete()
            older.parentFile!!.delete()
            db.writableDatabase.delete("clipboard_entries", null, null)
        }
    }

    // =========================================================================
    // Item 5 + 7: Compilation-level verification
    // (Rename + toast removal verified by successful compilation)
    // =========================================================================

    @Test
    fun testClipboardEntryIsMediaProperty() {
        // ClipboardEntry.isMedia (media columns since schema v4; the schema is v5)
        val textEntry = ClipboardEntry("hello", System.currentTimeMillis())
        assertFalse("Text entry should not be media", textEntry.isMedia)

        val imageEntry = ClipboardEntry(
            "photo.jpg", System.currentTimeMillis(),
            mimeType = "image/jpeg",
            mediaPath = "media/photo.jpg"
        )
        assertTrue("Image entry should be media", imageEntry.isMedia)
        assertTrue("Should be image", imageEntry.isImage)
        assertFalse("Should not be video", imageEntry.isVideo)
    }

    @Test
    fun testClipboardEntryHasThumbnailProperty() {
        val withThumb = ClipboardEntry(
            "photo.jpg", System.currentTimeMillis(),
            mimeType = "image/jpeg",
            thumbnailBlob = ByteArray(100)
        )
        assertTrue("Should have thumbnail", withThumb.hasThumbnail)

        val noThumb = ClipboardEntry(
            "photo.jpg", System.currentTimeMillis(),
            mimeType = "image/jpeg"
        )
        assertFalse("Should not have thumbnail", noThumb.hasThumbnail)
    }
}
