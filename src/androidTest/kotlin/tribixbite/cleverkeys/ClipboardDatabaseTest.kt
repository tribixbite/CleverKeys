package tribixbite.cleverkeys

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.clipboard.ClipboardSelection

/**
 * Instrumented tests for ClipboardDatabase.
 * Tests SQLite CRUD operations for clipboard entries, pin/todo management,
 * expiry cleanup, size limits, and export/import.
 */
@RunWith(AndroidJUnit4::class)
class ClipboardDatabaseTest {

    private lateinit var context: Context
    private lateinit var db: ClipboardDatabase

    // Expiry 1 hour from now (well within active range)
    private val futureExpiry = System.currentTimeMillis() + 3600_000L
    // Expiry in the past (already expired)
    private val pastExpiry = System.currentTimeMillis() - 3600_000L

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        // Config must be initialized — importFromJSON calls Config.globalConfig()
        TestConfigHelper.ensureConfigInitialized(context)
        db = ClipboardDatabase.getInstance(context)
        // Clear ALL tables for test isolation (history, pinned and todo are independent tables since v3)
        db.writableDatabase.delete("clipboard_entries", null, null)
        db.writableDatabase.delete("pinned_entries", null, null)
        db.writableDatabase.delete("todo_entries", null, null)
    }

    @After
    fun cleanup() {
        db.writableDatabase.delete("clipboard_entries", null, null)
        db.writableDatabase.delete("pinned_entries", null, null)
        db.writableDatabase.delete("todo_entries", null, null)
    }

    // =========================================================================
    // Basic add/retrieve tests
    // =========================================================================

    @Test
    fun testAddClipboardEntry() {
        val added = db.addClipboardEntry("Hello world", futureExpiry)
        assertTrue("Should add entry successfully", added)
    }

    @Test
    fun testAddAndRetrieveEntry() {
        db.addClipboardEntry("Test content", futureExpiry)
        val entries = db.getActiveClipboardEntries()
        assertEquals("Should have 1 active entry", 1, entries.size)
        assertEquals("Content should match", "Test content", entries[0].content)
    }

    @Test
    fun testAddMultipleEntries() {
        db.addClipboardEntry("First", futureExpiry)
        db.addClipboardEntry("Second", futureExpiry)
        db.addClipboardEntry("Third", futureExpiry)
        val entries = db.getActiveClipboardEntries()
        assertEquals("Should have 3 entries", 3, entries.size)
    }

    @Test
    fun testAddNullContent() {
        val result = db.addClipboardEntry(null, futureExpiry)
        assertFalse("Null content should return false", result)
    }

    @Test
    fun testAddBlankContent() {
        val result = db.addClipboardEntry("   ", futureExpiry)
        assertFalse("Blank content should return false", result)
    }

    @Test
    fun testAddEmptyContent() {
        val result = db.addClipboardEntry("", futureExpiry)
        assertFalse("Empty content should return false", result)
    }

    @Test
    fun testDuplicateEntryMovedToTop() {
        // #108: Duplicate entries are moved to top (timestamp updated), not rejected.
        // addClipboardEntry returns true because the operation succeeds (entry is reordered).
        db.addClipboardEntry("Duplicate", futureExpiry)
        val result = db.addClipboardEntry("Duplicate", futureExpiry)
        assertTrue("Duplicate entry should succeed (moved to top)", result)
        assertEquals("Should still have 1 entry", 1, db.getActiveClipboardEntries().size)
    }

    @Test
    fun testTrimmedContentStored() {
        db.addClipboardEntry("  trimmed  ", futureExpiry)
        val entries = db.getActiveClipboardEntries()
        assertEquals("Content should be trimmed", "trimmed", entries[0].content)
    }

    // =========================================================================
    // Expiry tests
    // =========================================================================

    @Test
    fun testExpiredEntriesNotActive() {
        db.addClipboardEntry("Expired", pastExpiry)
        val active = db.getActiveClipboardEntries()
        assertTrue("Expired entries should not appear in active list", active.isEmpty())
    }

    @Test
    fun testCleanupExpiredEntries() {
        db.addClipboardEntry("Expired", pastExpiry)
        db.addClipboardEntry("Active", futureExpiry)

        val (cleaned, _) = db.cleanupExpiredEntries()
        assertEquals("Should clean 1 expired entry", 1, cleaned)
        assertEquals("Should have 1 total entry left", 1, db.getTotalEntryCount())
    }

    @Test
    fun testCleanupExpiredEntriesDoesNotAffectPinnedTable() {
        // v3 COPY semantics: pinEntry() copies to pinned_entries; the expired
        // history row in clipboard_entries is still deleted by cleanup.
        db.addClipboardEntry("Pinned expired", pastExpiry)
        db.pinEntry("Pinned expired")

        val (cleaned, _) = db.cleanupExpiredEntries()
        assertEquals("Expired history row should be cleaned", 1, cleaned)
        // Pinned copy survives in independent table
        assertEquals("Pinned copy survives in pinned_entries", 1, db.getPinnedEntries().size)
        assertEquals("Pinned expired", db.getPinnedEntries()[0].content)
    }

    // =========================================================================
    // TODO item protection — regression tests for #70 fix (7dfac6ad2)
    // Historical bug (schema v2, flag columns since replaced by the v3 tables):
    // cleanup queries only checked is_pinned=0, not is_todo=0.
    // TODO items (is_todo=1, is_pinned=0) were silently deleted by all 4
    // cleanup paths: cleanupExpiredEntries, clearAllEntries, applySizeLimit,
    // applySizeLimitBytes.
    // =========================================================================

    @Test
    fun testCleanupExpiredEntriesDoesNotAffectTodoTable() {
        // v3 COPY semantics: addTodoEntry() copies to todo_entries; the expired
        // history rows in clipboard_entries are still cleaned up.
        db.addClipboardEntry("Buy milk", pastExpiry)
        db.addTodoEntry("Buy milk")
        // Regular expired entry — also deleted
        db.addClipboardEntry("Ephemeral", pastExpiry)

        val (cleaned, _) = db.cleanupExpiredEntries()
        assertEquals("Both expired history rows should be cleaned", 2, cleaned)
        assertEquals("clipboard_entries should be empty", 0, db.getTotalEntryCount())
        // Todo copy survives in independent table
        assertEquals("Todo should survive in todo_entries", 1, db.getTodoEntries().size)
        assertEquals("Buy milk", db.getTodoEntries()[0].content)
    }

    @Test
    fun testClearAllEntriesPreservesTodoItems() {
        db.addClipboardEntry("Regular 1", futureExpiry)
        db.addClipboardEntry("Regular 2", futureExpiry)
        db.addClipboardEntry("My todo", futureExpiry)
        db.addTodoEntry("My todo")

        val result = db.clearAllEntries()
        assertTrue(result.isSuccess)
        // clearAllEntries() returns Pair<deletedCount, mediaPaths>
        val (deletedCount, _) = result.getOrNull()!!
        assertEquals("Should only delete non-todo, non-pinned entries", 3, deletedCount)
        // Todo lives in independent table — clipboard_entries rows all deleted
        assertEquals("Todo should survive in todo_entries table", 1, db.getTodoEntries().size)
        assertEquals("My todo", db.getTodoEntries()[0].content)
    }

    @Test
    fun testApplySizeLimitDoesNotAffectTodoTable() {
        // v3 COPY semantics: applySizeLimit operates on clipboard_entries only;
        // todo_entries is unaffected. The "Todo item" row in clipboard_entries
        // counts toward the limit like any other entry.
        for (i in 1..5) {
            db.addClipboardEntry("Regular $i", futureExpiry)
            Thread.sleep(10)
        }
        db.addClipboardEntry("Todo item", futureExpiry)
        db.addTodoEntry("Todo item")

        // 6 entries in clipboard_entries; limit to 2 → remove 4 oldest
        val (removed, _) = db.applySizeLimit(2)
        assertEquals("Should remove 4 oldest history entries", 4, removed)
        assertEquals("Should have 2 newest history entries", 2, db.getTotalEntryCount())
        // Todo copy in independent table is unaffected
        assertEquals("Todo should survive in todo_entries", 1, db.getTodoEntries().size)
    }

    @Test
    fun testApplySizeLimitCountWithTodoCopy() {
        // v3 COPY semantics: todo copy in clipboard_entries counts toward limit
        val largeContent = "X".repeat(1024) // 1KB
        db.addClipboardEntry(largeContent, futureExpiry)
        db.addClipboardEntry("Todo survives", futureExpiry)
        db.addTodoEntry("Todo survives")

        val (removed, _) = db.applySizeLimit(0) // 0 is a no-op per the code
        assertEquals("Size limit 0 should be no-op", 0, removed)

        // Add a 3rd entry; clipboard_entries now has 3 rows
        db.addClipboardEntry("Regular 2", futureExpiry)
        // Limit to 1 → remove 2 oldest (largeContent + "Todo survives")
        val (removed2, _) = db.applySizeLimit(1)
        assertEquals("Should remove 2 oldest history entries", 2, removed2)
        // Todo copy in independent table is unaffected
        assertEquals("Todo should survive in todo_entries", 1, db.getTodoEntries().size)
    }

    @Test
    fun testCleanupDeletesAllExpiredHistoryButPinnedTodoTablesSurvive() {
        // v3: All 3 history rows are expired → all cleaned from clipboard_entries.
        // Pinned/todo copies in independent tables are unaffected.
        db.addClipboardEntry("Pinned item", pastExpiry)
        db.pinEntry("Pinned item")
        db.addClipboardEntry("Todo item", pastExpiry)
        db.addTodoEntry("Todo item")
        db.addClipboardEntry("Regular expired", pastExpiry)

        val (cleaned, _) = db.cleanupExpiredEntries()
        assertEquals("All 3 expired history rows should be cleaned", 3, cleaned)
        assertEquals("clipboard_entries should be empty", 0, db.getTotalEntryCount())
        assertEquals("Pinned copy survives", 1, db.getPinnedEntries().size)
        assertEquals("Todo copy survives", 1, db.getTodoEntries().size)
    }

    @Test
    fun testClearAllDeletesHistoryButPinnedTodoTablesSurvive() {
        // v3: clearAllEntries() wipes clipboard_entries. Pinned/todo in
        // independent tables are unaffected.
        db.addClipboardEntry("Regular", futureExpiry)
        db.addClipboardEntry("Pinned", futureExpiry)
        db.pinEntry("Pinned")
        db.addClipboardEntry("Todo", futureExpiry)
        db.addTodoEntry("Todo")

        db.clearAllEntries()
        assertEquals("clipboard_entries should be empty", 0, db.getTotalEntryCount())
        assertEquals("Pinned copy survives in pinned_entries", 1, db.getPinnedEntries().size)
        assertEquals("Todo copy survives in todo_entries", 1, db.getTodoEntries().size)
    }

    // =========================================================================
    // Long overflow protection — regression test for #70 fix (7dfac6ad2)
    // Bug: System.currentTimeMillis() + Long.MAX_VALUE wraps to negative,
    // causing entries to expire immediately during import.
    // =========================================================================

    @Test
    fun testImportWithNeverExpireDoesNotOverflow() {
        // The production expiry an import writes (ClipboardDatabase.restoredRowExpiry): a stored
        // "never expire" duration (-1) must give Long.MAX_VALUE, never now + MAX_VALUE wrapped negative.
        val prefs = context.getSharedPreferences("clipboard_db_test_expiry", Context.MODE_PRIVATE)
        try {
            val now = System.currentTimeMillis()
            prefs.edit().putString(ClipboardHistoryService.PREF_HISTORY_DURATION, "-1").commit()
            assertEquals("never-expire import", Long.MAX_VALUE, ClipboardDatabase.restoredRowExpiry(prefs, now))
            // Control: a finite stored duration is honoured as now + minutes.
            prefs.edit().putString(ClipboardHistoryService.PREF_HISTORY_DURATION, "60").commit()
            assertEquals("60-minute import", now + 3_600_000L, ClipboardDatabase.restoredRowExpiry(prefs, now))
        } finally {
            prefs.edit().clear().commit()
        }
    }

    @Test
    fun testImportRoundTripPreservesTodo() {
        // v3: Export includes all 3 tables. clipboard_entries has both rows;
        // todo_entries has 1 row. Clear all tables before reimport.
        db.addClipboardEntry("Active", futureExpiry)
        db.addClipboardEntry("My todo", futureExpiry)
        db.addTodoEntry("My todo")

        val exported = db.exportToJSON()!!
        // Clear ALL tables to avoid duplicate skips
        db.writableDatabase.delete("clipboard_entries", null, null)
        db.writableDatabase.delete("todo_entries", null, null)

        val result = db.importFromJSON(exported)
        assertEquals("Should import 2 active (both history rows)", 2, result[0])
        assertEquals("Should import 1 todo", 1, result[2])

        // Verify imported todo survives cleanup
        db.cleanupExpiredEntries()
        assertEquals("Todo should survive cleanup after import", 1, db.getTodoEntries().size)
    }

    // =========================================================================
    // Remove tests
    // =========================================================================

    @Test
    fun testRemoveClipboardEntry() {
        db.addClipboardEntry("Remove me", futureExpiry)
        // removeClipboardEntry returns media_path (null for text-only) — non-null would indicate media
        db.removeClipboardEntry("Remove me")
        assertEquals(0, db.getTotalEntryCount())
    }

    @Test
    fun testRemoveNonexistentEntry() {
        val mediaPath = db.removeClipboardEntry("Nonexistent")
        assertNull("Should return null for nonexistent entry", mediaPath)
    }

    @Test
    fun testRemoveNullContent() {
        val mediaPath = db.removeClipboardEntry(null)
        assertNull("Should return null for null content", mediaPath)
    }

    @Test
    fun testClearAllEntries() {
        db.addClipboardEntry("Entry 1", futureExpiry)
        db.addClipboardEntry("Entry 2", futureExpiry)
        db.addClipboardEntry("Pinned", futureExpiry)
        db.pinEntry("Pinned")

        val result = db.clearAllEntries()
        assertTrue("clearAllEntries should succeed", result.isSuccess)
        // v3 COPY semantics: clearAllEntries deletes ALL rows from clipboard_entries.
        // Pinned copy lives in independent pinned_entries table and is unaffected.
        assertEquals("clipboard_entries should be empty", 0, db.getTotalEntryCount())
        assertEquals("Pinned copy survives in pinned_entries", 1, db.getPinnedEntries().size)
    }

    // =========================================================================
    // Pin status tests
    // =========================================================================

    @Test
    fun testSetPinnedStatus() {
        db.addClipboardEntry("Pin me", futureExpiry)
        val pinned = db.pinEntry("Pin me")
        assertTrue("Should pin entry", pinned)

        val pinnedEntries = db.getPinnedEntries()
        assertEquals("Should have 1 pinned entry", 1, pinnedEntries.size)
        assertEquals("Pin me", pinnedEntries[0].content)
    }

    @Test
    fun testUnpinEntry() {
        db.addClipboardEntry("Unpin me", futureExpiry)
        db.pinEntry("Unpin me")
        db.unpinEntry("Unpin me")

        val pinnedEntries = db.getPinnedEntries()
        assertTrue("Should have no pinned entries", pinnedEntries.isEmpty())
    }

    @Test
    fun testPinnedCopyDoesNotRemoveFromHistory() {
        // v3 COPY semantics: pinEntry() copies to pinned_entries but the
        // original history row in clipboard_entries remains visible.
        db.addClipboardEntry("Pinned", futureExpiry)
        db.pinEntry("Pinned")

        val active = db.getActiveClipboardEntries()
        assertEquals("History entry should still be visible (COPY semantics)", 1, active.size)
        assertEquals("Pinned", active[0].content)
        assertEquals("Pinned copy also in pinned_entries", 1, db.getPinnedEntries().size)
    }

    @Test
    fun testSetPinnedStatusNullContent() {
        val result = db.pinEntry(null)
        assertFalse("Null content should return false", result)
    }

    // =========================================================================
    // Todo status tests
    // =========================================================================

    @Test
    fun testSetTodoStatus() {
        db.addClipboardEntry("Todo item", futureExpiry)
        val result = db.addTodoEntry("Todo item")
        assertTrue("Should set todo status", result)

        val todoEntries = db.getTodoEntries()
        assertEquals("Should have 1 todo entry", 1, todoEntries.size)
        assertEquals("Todo item", todoEntries[0].content)
    }

    @Test
    fun testClearTodoStatus() {
        db.addClipboardEntry("Not todo", futureExpiry)
        db.addTodoEntry("Not todo")
        db.removeTodoEntry("Not todo")

        val todoEntries = db.getTodoEntries()
        assertTrue("Should have no todo entries", todoEntries.isEmpty())
    }

    @Test
    fun testSetTodoStatusNullContent() {
        val result = db.addTodoEntry(null)
        assertFalse("Null content should return false", result)
    }

    // =========================================================================
    // Count tests
    // =========================================================================

    @Test
    fun testGetTotalEntryCount() {
        db.addClipboardEntry("Entry 1", futureExpiry)
        db.addClipboardEntry("Entry 2", futureExpiry)
        assertEquals(2, db.getTotalEntryCount())
    }

    @Test
    fun testGetTotalEntryCountEmpty() {
        assertEquals(0, db.getTotalEntryCount())
    }

    @Test
    fun testGetActiveEntryCount() {
        db.addClipboardEntry("Active", futureExpiry)
        db.addClipboardEntry("Expired", pastExpiry)
        db.addClipboardEntry("Pinned", futureExpiry)
        db.pinEntry("Pinned")

        val activeCount = db.getActiveEntryCount()
        // Active includes: non-expired + pinned
        assertEquals("Active count should include active + pinned", 2, activeCount)
    }

    // =========================================================================
    // Storage stats tests
    // =========================================================================

    @Test
    fun testGetStorageStats() {
        // v3: getStorageStats() aggregates across all 3 tables via UNION ALL.
        // activeEntries = historyEntries (non-expired rows in clipboard_entries)
        db.addClipboardEntry("Active entry", futureExpiry)
        db.addClipboardEntry("Pinned entry", futureExpiry)
        db.pinEntry("Pinned entry")

        val stats = db.getStorageStats()
        // totalEntries = 2 history + 1 pinned copy = 3
        assertEquals(3, stats.totalEntries)
        // activeEntries = historyEntries = 2 (both in clipboard_entries, non-expired)
        assertEquals(2, stats.activeEntries)
        assertEquals(1, stats.pinnedEntries)
        assertTrue("Total size should be > 0", stats.totalSizeBytes > 0)
    }

    @Test
    fun testGetDatabaseStats() {
        db.addClipboardEntry("Entry", futureExpiry)
        val result = db.getDatabaseStats()
        assertTrue("getDatabaseStats should succeed", result.isSuccess)
        val stats = result.getOrNull()!!
        assertEquals(1, stats["total_entries"])
    }

    // =========================================================================
    // Size limit tests
    // =========================================================================

    @Test
    fun testApplySizeLimitRemovesOldest() {
        for (i in 1..5) {
            db.addClipboardEntry("Entry $i", futureExpiry)
            Thread.sleep(10) // Ensure different timestamps
        }
        val (removed, _) = db.applySizeLimit(3)
        assertEquals("Should remove 2 oldest entries", 2, removed)
    }

    @Test
    fun testApplySizeLimitNoOpWhenUnderLimit() {
        db.addClipboardEntry("Entry 1", futureExpiry)
        db.addClipboardEntry("Entry 2", futureExpiry)
        val (removed, _) = db.applySizeLimit(10)
        assertEquals("Should remove nothing when under limit", 0, removed)
    }

    @Test
    fun testApplySizeLimitZero() {
        val (removed, mediaPaths) = db.applySizeLimit(0)
        assertEquals(0, removed)
        assertEquals(emptyList<String>(), mediaPaths)
    }

    @Test
    fun testApplySizeLimitSurfacesPrunedMediaPaths() {
        // D-5 (2026-09-06 audit): count-based pruning must surface the doomed rows'
        // media_path values (like applySizeLimitBytes) so the service can delete the
        // on-disk files — previously the rows were DELETEd blind and media orphaned
        // until the next process start's cleanupOrphans.
        db.addMediaClipboardEntry(
            content = "old.png", expiryTimestamp = futureExpiry, mimeType = "image/png",
            thumbnailBlob = null, mediaPath = "clipboard_media/007/old.png", contentHash = "h1"
        )
        Thread.sleep(10)
        db.addClipboardEntry("newer 1", futureExpiry)
        Thread.sleep(10)
        db.addClipboardEntry("newer 2", futureExpiry)

        val (removed, mediaPaths) = db.applySizeLimit(2)

        assertEquals("Should prune the single oldest entry", 1, removed)
        assertEquals(listOf("clipboard_media/007/old.png"), mediaPaths)
    }

    // =========================================================================
    // Export/Import tests
    // =========================================================================

    @Test
    fun testExportToJSON() {
        db.addClipboardEntry("Active 1", futureExpiry)
        db.addClipboardEntry("Pinned 1", futureExpiry)
        db.pinEntry("Pinned 1")
        db.addClipboardEntry("Todo 1", futureExpiry)
        db.addTodoEntry("Todo 1")

        val json = db.exportToJSON()
        assertNotNull("Export should return JSON", json)
        assertTrue("Should have active_entries", json!!.has("active_entries"))
        assertTrue("Should have pinned_entries", json.has("pinned_entries"))
        assertTrue("Should have todo_entries", json.has("todo_entries"))
        assertEquals("Export version should be 5 (v5 private-copy schema)", 5, json.getInt("export_version"))
    }

    @Test
    fun testExportEmptyDB() {
        val json = db.exportToJSON()
        assertNotNull(json)
        assertEquals(0, json!!.getInt("total_active"))
        assertEquals(0, json.getInt("total_pinned"))
        assertEquals(0, json.getInt("total_todo"))
    }

    @Test
    fun testImportFromJSON() {
        // Create export data
        db.addClipboardEntry("Export me", futureExpiry)
        val exported = db.exportToJSON()!!

        // Clear DB
        db.writableDatabase.delete("clipboard_entries", null, null)
        assertEquals(0, db.getTotalEntryCount())

        // Import
        val result = db.importFromJSON(exported)
        // result = [activeAdded, pinnedAdded, todoAdded, duplicatesSkipped]
        assertEquals("one history row imported", 1, result[0])
        assertEquals("nothing pinned or todo in the export", 0, result[1] + result[2])
        assertEquals(listOf("Export me"), db.getActiveClipboardEntries().map { it.content })
    }

    @Test
    fun testImportSkipsDuplicates() {
        db.addClipboardEntry("Already here", futureExpiry)
        val exported = db.exportToJSON()!!

        // Import same data again
        val result = db.importFromJSON(exported)
        // All entries should be skipped as duplicates
        assertEquals("Duplicates should be skipped", 1, result[3])
    }

    @Test
    fun testExportImportRoundTrip() {
        // v3: clipboard_entries has 3 rows (Active, Pinned, Todo);
        // pinned_entries has 1, todo_entries has 1. Clear all before reimport.
        db.addClipboardEntry("Active entry", futureExpiry)
        db.addClipboardEntry("Pinned entry", futureExpiry)
        db.pinEntry("Pinned entry")
        db.addClipboardEntry("Todo entry", futureExpiry)
        db.addTodoEntry("Todo entry")

        val exported = db.exportToJSON()!!

        // Clear ALL tables to avoid duplicate skips
        db.writableDatabase.delete("clipboard_entries", null, null)
        db.writableDatabase.delete("pinned_entries", null, null)
        db.writableDatabase.delete("todo_entries", null, null)
        val result = db.importFromJSON(exported)

        assertEquals("Should import 3 active (all history rows)", 3, result[0])
        assertEquals("Should import 1 pinned", 1, result[1])
        assertEquals("Should import 1 todo", 1, result[2])
    }

    // =========================================================================
    // ClipboardEntry model tests
    // =========================================================================

    @Test
    fun testClipboardEntryRelativeTime() {
        val recentEntry = ClipboardEntry("Recent", System.currentTimeMillis())
        val relativeTime = recentEntry.relativeTime()
        assertNotNull(relativeTime)
        assertEquals(RelativeTime.JustNow, relativeTime)
        // Resolves through the app-locale resource, never an empty label.
        assertEquals(
            context.getString(R.string.clipboard_time_just_now),
            recentEntry.getRelativeTime(context.resources)
        )
    }

    @Test
    fun testClipboardEntryRelativeTimeMinutes() {
        val fiveMinAgo = System.currentTimeMillis() - (5 * 60 * 1000)
        val entry = ClipboardEntry("Old", fiveMinAgo)
        assertEquals("Should show minutes", RelativeTime.MinutesAgo(5), entry.relativeTime())
    }

    @Test
    fun testClipboardEntryRelativeTimeHours() {
        val twoHoursAgo = System.currentTimeMillis() - (2 * 60 * 60 * 1000)
        val entry = ClipboardEntry("Older", twoHoursAgo)
        assertEquals("Should show hours", RelativeTime.HoursAgo(2), entry.relativeTime())
    }

    @Test
    fun testClipboardEntryFormatDate() {
        // A fixed instant, so the expected text is known: "MMM d" in the default locale, local time.
        val ts = java.util.GregorianCalendar(2024, java.util.Calendar.MARCH, 7, 12, 0).timeInMillis
        val expected = java.text.SimpleDateFormat("MMM d", java.util.Locale.getDefault()).format(java.util.Date(ts))
        assertEquals(expected, ClipboardEntry("Test", ts).formatDate())
        // The entry's own timestamp drives it, not the current time.
        assertNotEquals(expected, ClipboardEntry("Test", ts + 86_400_000L * 40).formatDate())
    }

    @Test
    fun testClipboardEntryGetFormattedText() {
        val entry = ClipboardEntry("Test content", System.currentTimeMillis())
        val formatted = entry.getFormattedText(context)
        assertNotNull(formatted)
        assertTrue("Formatted text should contain content", formatted.toString().contains("Test content"))
    }

    // =========================================================================
    // Ordering tests
    // =========================================================================

    @Test
    fun testActiveEntriesOrderedByTimestampDesc() {
        db.addClipboardEntry("First", futureExpiry)
        Thread.sleep(50)
        db.addClipboardEntry("Second", futureExpiry)
        Thread.sleep(50)
        db.addClipboardEntry("Third", futureExpiry)

        val entries = db.getActiveClipboardEntries()
        assertEquals("Third", entries[0].content) // Most recent first
        assertEquals("Second", entries[1].content)
        assertEquals("First", entries[2].content)
    }

    // =========================================================================
    // #108: Duplicate reorder — dedup should update timestamp, not just skip
    // =========================================================================

    @Test
    fun testDuplicateEntryReorderedToTop() {
        // #108: Re-adding a duplicate should update its timestamp, making it
        // appear first in DESC-ordered active entries list.
        db.addClipboardEntry("Alpha", futureExpiry)
        Thread.sleep(50)
        db.addClipboardEntry("Beta", futureExpiry)
        Thread.sleep(50)
        // Re-add Alpha — should move it to top via timestamp update
        db.addClipboardEntry("Alpha", futureExpiry)

        val entries = db.getActiveClipboardEntries()
        assertEquals("Should still have 2 entries (deduplicated)", 2, entries.size)
        assertEquals("Alpha should be first (moved to top)", "Alpha", entries[0].content)
        assertEquals("Beta should be second", "Beta", entries[1].content)
    }

    @Test
    fun testDuplicateEntryTimestampActuallyUpdated() {
        // #108: Verify the timestamp is updated, not just the dedup count.
        db.addClipboardEntry("Stamp test", futureExpiry)
        val beforeEntries = db.getActiveClipboardEntries()
        val timestampBefore = beforeEntries[0].timestamp

        Thread.sleep(50)
        db.addClipboardEntry("Stamp test", futureExpiry)
        val afterEntries = db.getActiveClipboardEntries()
        val timestampAfter = afterEntries[0].timestamp

        assertTrue("Timestamp should increase after dedup reorder",
            timestampAfter > timestampBefore)
    }

    @Test
    fun testDuplicateEntryExpiryUpdated() {
        // #108: Dedup reorder also refreshes the expiry timestamp.
        val shortExpiry = System.currentTimeMillis() + 60_000L // 1 minute
        val longExpiry = System.currentTimeMillis() + 7_200_000L // 2 hours
        db.addClipboardEntry("Expiry test", shortExpiry)

        Thread.sleep(50)
        // Re-add with longer expiry
        db.addClipboardEntry("Expiry test", longExpiry)

        // The stored expiry must be the refreshed one (the short one would still be in the future,
        // so "still active" alone cannot tell the two apart).
        assertEquals("Entry should still be active", 1, db.getActiveClipboardEntries().size)
        db.readableDatabase.rawQuery(
            "SELECT expiry_timestamp FROM clipboard_entries WHERE content = ?", arrayOf("Expiry test")
        ).use { c ->
            assertTrue(c.moveToFirst())
            assertEquals("dedup re-add refreshes expiry_timestamp", longExpiry, c.getLong(0))
        }
    }

    // =========================================================================
    // Pinned/todo ordering — verify ASC timestamp order
    // =========================================================================

    @Test
    fun testPinnedEntriesOrderedByTimestampAsc() {
        // Pinned entries use ORDER BY timestamp ASC — oldest first, providing
        // a stable ordering where the first-pinned item stays at the top.
        db.addClipboardEntry("Pin1", futureExpiry)
        Thread.sleep(50)
        db.addClipboardEntry("Pin2", futureExpiry)
        Thread.sleep(50)
        db.addClipboardEntry("Pin3", futureExpiry)

        db.pinEntry("Pin1")
        db.pinEntry("Pin2")
        db.pinEntry("Pin3")

        val pinned = db.getPinnedEntries()
        assertEquals(3, pinned.size)
        // ASC: oldest first
        assertEquals("Pin1", pinned[0].content)
        assertEquals("Pin2", pinned[1].content)
        assertEquals("Pin3", pinned[2].content)
    }

    @Test
    fun testTodoEntriesOrderedByTimestampAsc() {
        // Todo entries also use ASC ordering (checklist order matches creation order).
        db.addClipboardEntry("Todo1", futureExpiry)
        Thread.sleep(50)
        db.addClipboardEntry("Todo2", futureExpiry)
        Thread.sleep(50)
        db.addClipboardEntry("Todo3", futureExpiry)

        db.addTodoEntry("Todo1")
        db.addTodoEntry("Todo2")
        db.addTodoEntry("Todo3")

        val todos = db.getTodoEntries()
        assertEquals(3, todos.size)
        // ASC: oldest first
        assertEquals("Todo1", todos[0].content)
        assertEquals("Todo2", todos[1].content)
        assertEquals("Todo3", todos[2].content)
    }

    @Test
    fun testRepinnedEntryMovesToEnd() {
        // Unpin + repin creates a fresh row with position at the end.
        // The original creation timestamp is NOT preserved.
        db.addClipboardEntry("StablePin", futureExpiry)
        Thread.sleep(50)
        db.addClipboardEntry("LaterPin", futureExpiry)

        db.pinEntry("StablePin")   // position ~1.0
        db.pinEntry("LaterPin")    // position ~2.0

        // Unpin and repin StablePin — gets new position (3.0)
        db.unpinEntry("StablePin")
        db.pinEntry("StablePin")

        val pinned = db.getPinnedEntries()
        assertEquals(2, pinned.size)
        // LaterPin keeps position 2.0; StablePin moves to end (3.0)
        assertEquals("LaterPin", pinned[0].content)
        assertEquals("StablePin", pinned[1].content)
    }

    // =========================================================================
    // Commit a9010cb84: TODO items excluded from History tab
    // Bug: getActiveClipboardEntries() didn't filter is_todo=0, so TODO items
    // appeared in both History and Todos tabs.
    // =========================================================================

    @Test
    fun testTodoCopyDoesNotRemoveFromHistory() {
        // v3 COPY semantics: addTodoEntry() copies to todo_entries; the
        // original history row in clipboard_entries remains visible.
        db.addClipboardEntry("Regular item", futureExpiry)
        db.addClipboardEntry("Todo item", futureExpiry)
        db.addTodoEntry("Todo item")

        val active = db.getActiveClipboardEntries()
        assertEquals("History should have both entries (COPY semantics)", 2, active.size)
        assertEquals("Todo should also be in todo_entries", 1, db.getTodoEntries().size)
    }

    @Test
    fun testTodoCopySemantics() {
        // v3 COPY: Item B exists in BOTH clipboard_entries and todo_entries
        db.addClipboardEntry("Item A", futureExpiry)
        db.addClipboardEntry("Item B", futureExpiry)
        db.addTodoEntry("Item B")

        val active = db.getActiveClipboardEntries()
        val todos = db.getTodoEntries()

        // Item B in both history and todo (COPY semantics)
        assertTrue("Item B should be in todo list", todos.any { it.content == "Item B" })
        assertTrue("Item B should also be in active list", active.any { it.content == "Item B" })
        // Item A only in history
        assertTrue("Item A should be in active list", active.any { it.content == "Item A" })
        assertFalse("Item A should NOT be in todo list", todos.any { it.content == "Item A" })
    }

    @Test
    fun testRemoveTodoDoesNotAffectHistory() {
        // v3 COPY: history row always visible; removing from todo_entries
        // only affects the todo table.
        db.addClipboardEntry("Unmarked todo", futureExpiry)
        db.addTodoEntry("Unmarked todo")

        // History row is always visible in v3
        assertEquals("History entry always visible", 1, db.getActiveClipboardEntries().size)
        assertEquals("Todo copy exists", 1, db.getTodoEntries().size)

        // Remove from todo
        db.removeTodoEntry("Unmarked todo")

        // History entry unchanged, todo copy gone
        assertEquals("History entry still present", 1, db.getActiveClipboardEntries().size)
        assertEquals("Todo copy removed", 0, db.getTodoEntries().size)
    }

    // =========================================================================
    // Commit 8c5a1c4c5: getStorageStats byte accuracy
    // Verifies SQL aggregation (LENGTH(CAST(content AS BLOB))) matches
    // expected UTF-8 byte counts for known content.
    // =========================================================================

    @Test
    fun testStorageStatsByteAccuracyAscii() {
        // ASCII: 1 byte per char
        val content = "Hello" // 5 bytes UTF-8
        db.addClipboardEntry(content, futureExpiry)

        val stats = db.getStorageStats()
        assertEquals("Total size should be 5 bytes for ASCII 'Hello'",
            5L, stats.totalSizeBytes)
    }

    @Test
    fun testStorageStatsByteAccuracyMultipleEntries() {
        db.addClipboardEntry("AAA", futureExpiry) // 3 bytes
        db.addClipboardEntry("BBBBB", futureExpiry) // 5 bytes

        val stats = db.getStorageStats()
        assertEquals("Total size should sum all entries", 8L, stats.totalSizeBytes)
        assertEquals("Total entries should be 2", 2, stats.totalEntries)
    }

    @Test
    fun testStorageStatsPinnedSizeIsolated() {
        // v3: pinEntry() copies to pinned_entries; history row remains.
        // getStorageStats() sums across all 3 tables.
        db.addClipboardEntry("Regular", futureExpiry) // 7 bytes
        db.addClipboardEntry("Pinned!", futureExpiry) // 7 bytes
        db.pinEntry("Pinned!")

        val stats = db.getStorageStats()
        // Total = history(14) + pinned(7) = 21 bytes
        assertEquals("Total size: 14 history + 7 pinned", 21L, stats.totalSizeBytes)
        assertEquals("History size should be 14 bytes", 14L, stats.activeSizeBytes)
        assertEquals("Pinned size should be 7 bytes", 7L, stats.pinnedSizeBytes)
        assertEquals("Pinned count should be 1", 1, stats.pinnedEntries)
    }

    @Test
    fun testStorageStatsActiveIncludesPinned() {
        // "Active" = non-expired HISTORY rows (getStorageStats counts clipboard_entries only; the
        // pinned copy lives in pinned_entries). "PinnedActive" counts through its history row.
        db.addClipboardEntry("Active", futureExpiry) // non-expired, not pinned
        db.addClipboardEntry("PinnedActive", futureExpiry)
        db.pinEntry("PinnedActive")
        db.addClipboardEntry("Expired", pastExpiry) // expired, not pinned

        val stats = db.getStorageStats()
        assertEquals("Total entries should be 3", 3, stats.totalEntries)
        // Active = the two non-expired history rows; the expired one is not counted
        assertEquals("Active counts non-expired history rows", 2, stats.activeEntries)
    }

    @Test
    fun testStorageStatsEmptyDB() {
        val stats = db.getStorageStats()
        assertEquals(0, stats.totalEntries)
        assertEquals(0, stats.activeEntries)
        assertEquals(0, stats.pinnedEntries)
        assertEquals(0L, stats.totalSizeBytes)
        assertEquals(0L, stats.activeSizeBytes)
        assertEquals(0L, stats.pinnedSizeBytes)
    }

    // =========================================================================
    // Commit 8c5a1c4c5: applySizeLimitBytes — SQL LENGTH(CAST) approach
    // Verifies oldest entries are deleted when total size exceeds limit.
    // =========================================================================

    /** Three ~400 KB history rows (1.2 MB) against a 1 MB budget: the oldest must go. */
    private fun addThreeLargeRows(oldest: String = "A", middle: String = "B", newest: String = "C") {
        db.addClipboardEntry(oldest.repeat(400_000), futureExpiry)
        Thread.sleep(10)
        db.addClipboardEntry(middle.repeat(400_000), futureExpiry)
        Thread.sleep(10)
        db.addClipboardEntry(newest.repeat(400_000), futureExpiry)
    }

    @Test
    fun testApplySizeLimitBytesRemovesOldest() {
        addThreeLargeRows()
        val (removed, _) = db.applySizeLimitBytes(1)
        assertEquals("1.2 MB over a 1 MB budget prunes exactly the oldest row", 1, removed)
        assertEquals(
            listOf("C", "B"),
            db.getActiveClipboardEntries().map { it.content.take(1) },
        )
    }

    @Test
    fun testApplySizeLimitBytesUnderBudgetRemovesNothing() {
        db.addClipboardEntry("A".repeat(1024), futureExpiry)
        db.addClipboardEntry("B".repeat(1024), futureExpiry)
        val (removed, _) = db.applySizeLimitBytes(1)
        assertEquals("2 KB under a 1 MB budget", 0, removed)
        assertEquals(2, db.getTotalEntryCount())
    }

    @Test
    fun testApplySizeLimitBytesZeroIsNoOp() {
        db.addClipboardEntry("Content", futureExpiry)
        val (removed, _) = db.applySizeLimitBytes(0)
        assertEquals("Zero limit should be no-op", 0, removed)
        assertEquals("Entry should still exist", 1, db.getTotalEntryCount())
    }

    @Test
    fun testApplySizeLimitBytesNegativeIsNoOp() {
        db.addClipboardEntry("Content", futureExpiry)
        val (removed, _) = db.applySizeLimitBytes(-5)
        assertEquals("Negative limit should be no-op", 0, removed)
    }

    @Test
    fun testApplySizeLimitBytesPreservesPinnedEntries() {
        // The oldest history row is also pinned. Pruning removes its HISTORY row (over budget),
        // but the pinned copy lives in pinned_entries and must survive.
        addThreeLargeRows(oldest = "P")
        assertTrue(db.pinEntry("P".repeat(400_000)))
        val (removed, _) = db.applySizeLimitBytes(1)
        assertEquals(1, removed)
        assertEquals(listOf("C", "B"), db.getActiveClipboardEntries().map { it.content.take(1) })
        assertEquals("pinned copy survives the prune", listOf("P"), db.getPinnedEntries().map { it.content.take(1) })
    }

    @Test
    fun testApplySizeLimitBytesPreservesTodoEntries() {
        addThreeLargeRows(oldest = "T")
        assertTrue(db.addTodoEntry("T".repeat(400_000)))
        val (removed, _) = db.applySizeLimitBytes(1)
        assertEquals(1, removed)
        assertEquals(listOf("C", "B"), db.getActiveClipboardEntries().map { it.content.take(1) })
        assertEquals("todo copy survives the prune", listOf("T"), db.getTodoEntries().map { it.content.take(1) })
    }

    // =========================================================================
    // Commit 2d283f2eb: Import transaction integrity
    // Verifies import is atomic (all-or-nothing via transaction wrapping).
    // =========================================================================

    @Test
    fun testImportTransactionAllOrNothing() {
        // Successful import: all entries should be present
        db.addClipboardEntry("Export1", futureExpiry)
        db.addClipboardEntry("Export2", futureExpiry)
        val exported = db.exportToJSON()!!

        db.writableDatabase.delete("clipboard_entries", null, null)
        val result = db.importFromJSON(exported)
        val totalImported = result[0] + result[1] + result[2]
        assertEquals("All entries should be imported", 2, totalImported)
    }

    @Test
    fun testImportFailurePropagatesAndRollsBack() {
        // CK-150-019: a failure inside the import transaction must PROPAGATE. It used to be
        // swallowed and reported as partial counts, so BackupRestoreManager's media rollback
        // and its `success = false` result were unreachable — a failed import told the user it
        // had worked and left the committed media files behind.
        db.addClipboardEntry("Pre-existing", futureExpiry)

        val badImport = JSONObject().apply {
            put("export_version", 2)
            put("active_entries", JSONArray().apply {
                put(JSONObject().apply {
                    put("content", "Row before the failure")
                    put("timestamp", System.currentTimeMillis())
                })
                // No "content" key — getString() throws mid-transaction.
                put(JSONObject().apply {
                    put("timestamp", System.currentTimeMillis())
                })
            })
        }

        try {
            db.importFromJSON(badImport)
            fail("A failed import must throw, not return partial counts")
        } catch (_: Exception) {
            // expected
        }

        assertEquals("Transaction must roll back entirely", 1, db.getTotalEntryCount())
        assertFalse(
            "No row from the failed import may survive",
            db.getActiveClipboardEntries().any { it.content == "Row before the failure" }
        )
    }

    @Test
    fun testImportWithInvalidJsonReturnsZeros() {
        // Completely invalid JSON structure — should not crash
        val badJson = JSONObject().apply {
            put("export_version", 2)
            // Missing active_entries, pinned_entries, todo_entries arrays
        }

        val result = db.importFromJSON(badJson)
        val totalImported = result[0] + result[1] + result[2]
        assertEquals("Invalid JSON should import 0 entries", 0, totalImported)
        assertEquals("No entries in DB after failed import", 0, db.getTotalEntryCount())
    }

    @Test
    fun testImportWithEmptyArrays() {
        val emptyJson = JSONObject().apply {
            put("export_version", 2)
            put("active_entries", JSONArray())
            put("pinned_entries", JSONArray())
            put("todo_entries", JSONArray())
        }

        val result = db.importFromJSON(emptyJson)
        assertEquals("Active imported", 0, result[0])
        assertEquals("Pinned imported", 0, result[1])
        assertEquals("Todo imported", 0, result[2])
        assertEquals("Duplicates", 0, result[3])
    }

    /**
     * ARC-034: the three import loops used to run `0 until entries.length()` with no ceiling,
     * so a hand-built export could make one array drive unbounded INSERT+dedup work inside a
     * single transaction. Each array is now capped at
     * [ClipboardDatabase.MAX_IMPORT_ENTRIES_PER_ARRAY]; the overflow is DROPPED (a clipboard
     * import is additive, so a partial one is still useful) and reported in result slot 4.
     *
     * Deliberately +3 over the cap rather than a large multiple: the assertion is about the
     * boundary, and every extra element is a real INSERT on the emulator.
     */
    @Test
    fun testImportCapsEachArrayAndReportsTheTruncation() {
        val overCap = ClipboardDatabase.MAX_IMPORT_ENTRIES_PER_ARRAY + 3
        val now = System.currentTimeMillis()
        val json = JSONObject().apply {
            put("export_version", 2)
            put("active_entries", JSONArray().apply {
                for (i in 0 until overCap) {
                    put(JSONObject().apply {
                        // Distinct content → distinct hash → nothing is skipped as a duplicate,
                        // so `added` isolates the cap from the dedup path.
                        put("content", "flood entry $i")
                        put("timestamp", now + i)
                    })
                }
            })
            put("pinned_entries", JSONArray())
            put("todo_entries", JSONArray())
        }

        val result = db.importFromJSON(json)

        assertEquals(
            "active import stops at the per-array cap",
            ClipboardDatabase.MAX_IMPORT_ENTRIES_PER_ARRAY, result[0]
        )
        assertEquals("no duplicates in this payload", 0, result[3])
        assertEquals("the 3 over-cap entries are reported as truncated", 3, result[4])
        assertEquals(
            "and nothing beyond the cap reached the table",
            ClipboardDatabase.MAX_IMPORT_ENTRIES_PER_ARRAY, db.getTotalEntryCount()
        )
    }

    @Test
    fun testImportAtExactlyTheArrayCapIsNotTruncated() {
        // The cap must be inclusive: a payload of exactly MAX must import whole, with 0
        // truncated. An off-by-one here would silently drop a user's last entry.
        val atCap = ClipboardDatabase.MAX_IMPORT_ENTRIES_PER_ARRAY
        val now = System.currentTimeMillis()
        val json = JSONObject().apply {
            put("export_version", 2)
            put("active_entries", JSONArray().apply {
                for (i in 0 until atCap) {
                    put(JSONObject().apply {
                        put("content", "at-cap entry $i")
                        put("timestamp", now + i)
                    })
                }
            })
        }

        val result = db.importFromJSON(json)

        assertEquals("a payload of exactly the cap imports whole", atCap, result[0])
        assertEquals("and reports no truncation", 0, result[4])
    }

    @Test
    fun testImportPreservesExistingEntries() {
        // Existing entry should not be overwritten by import
        db.addClipboardEntry("Existing", futureExpiry)

        val importJson = JSONObject().apply {
            put("export_version", 2)
            put("active_entries", JSONArray().apply {
                put(JSONObject().apply {
                    put("content", "New import")
                    put("timestamp", System.currentTimeMillis())
                })
            })
            put("pinned_entries", JSONArray())
            put("todo_entries", JSONArray())
        }

        db.importFromJSON(importJson)
        assertEquals("Should have both existing and imported", 2, db.getTotalEntryCount())
        assertTrue(db.getActiveClipboardEntries().any { it.content == "Existing" })
    }

    // =========================================================================
    // Commit 90d126a5b: ClipboardEntry.getFormattedText span structure
    // Verifies SpannableStringBuilder output has correct span placement.
    // =========================================================================

    @Test
    fun testGetFormattedTextContainsTimestamp() {
        val entry = ClipboardEntry("Test content", System.currentTimeMillis())
        val formatted = entry.getFormattedText(context)
        val text = formatted.toString()

        assertTrue("Should contain original content", text.startsWith("Test content"))
        // Separator uses non-breaking spaces (\u00A0) to prevent line-wrap
        assertTrue("Should contain separator", text.contains("\u00A0\u00B7\u00A0"))
        assertTrue("Should contain relative time", text.contains("Just\u00A0now"))
    }

    @Test
    fun testGetFormattedTextHasColorSpan() {
        val entry = ClipboardEntry("Span test", System.currentTimeMillis())
        val formatted = entry.getFormattedText(context)

        // Should have exactly one ForegroundColorSpan on the timestamp portion
        val spans = formatted.getSpans(0, formatted.length,
            android.text.style.ForegroundColorSpan::class.java)
        assertEquals("Should have exactly 1 color span", 1, spans.size)

        // Span should start after the content
        val spanStart = formatted.getSpanStart(spans[0])
        assertEquals("Span should start at content length",
            "Span test".length, spanStart)
    }

    @Test
    fun testGetFormattedTextSpanDoesNotCoverContent() {
        val entry = ClipboardEntry("Content here", System.currentTimeMillis())
        val formatted = entry.getFormattedText(context)

        val spans = formatted.getSpans(0, "Content here".length,
            android.text.style.ForegroundColorSpan::class.java)
        // No span should cover the content portion (only the timestamp)
        for (span in spans) {
            val start = formatted.getSpanStart(span)
            assertTrue("Span should not start within content", start >= "Content here".length)
        }
    }

    @Test
    fun testGetFormattedTextWithEmptyishContent() {
        // Single character content — edge case for span placement
        val entry = ClipboardEntry("X", System.currentTimeMillis())
        val formatted = entry.getFormattedText(context)

        assertTrue("Should start with X", formatted.toString().startsWith("X"))
        val spans = formatted.getSpans(0, formatted.length,
            android.text.style.ForegroundColorSpan::class.java)
        assertEquals(1, spans.size)
        assertEquals("Span starts at position 1", 1, formatted.getSpanStart(spans[0]))
    }

    // =========================================================================
    // Inline edit: updateHistoryEntryContent / updatePinnedEntryContent /
    // updateTodoEntryContent — EditEntryResult sealed class
    //
    // Verifies content + hash update, dedup conflict, blank rejection,
    // timestamp/position/tags/status preservation, cross-table independence.
    // =========================================================================

    /** Helper: clear ALL 3 tables for edit test isolation */
    private fun clearAllTables() {
        db.writableDatabase.delete("clipboard_entries", null, null)
        db.writableDatabase.delete("pinned_entries", null, null)
        db.writableDatabase.delete("todo_entries", null, null)
    }

    @Test
    fun testEditHistoryEntryContent() {
        clearAllTables()
        db.addClipboardEntry("Original text", futureExpiry)

        val result = db.updateHistoryEntryContent("Original text", "Edited text")
        assertTrue("Edit should succeed", result is EditEntryResult.Success)

        val entries = db.getActiveClipboardEntries()
        assertEquals(1, entries.size)
        assertEquals("Edited text", entries[0].content)
    }

    @Test
    fun testEditPinnedEntryContent() {
        clearAllTables()
        db.pinEntry("Pinned original")

        val result = db.updatePinnedEntryContent("Pinned original", "Pinned edited")
        assertTrue("Edit should succeed", result is EditEntryResult.Success)

        val entries = db.getPinnedEntries()
        assertEquals(1, entries.size)
        assertEquals("Pinned edited", entries[0].content)
    }

    @Test
    fun testEditTodoEntryContent() {
        clearAllTables()
        db.addTodoEntry("Todo original")

        val result = db.updateTodoEntryContent("Todo original", "Todo edited")
        assertTrue("Edit should succeed", result is EditEntryResult.Success)

        val entries = db.getTodoEntries()
        assertEquals(1, entries.size)
        assertEquals("Todo edited", entries[0].content)
    }

    @Test
    fun testEditContentHashRecomputed() {
        clearAllTables()
        db.addClipboardEntry("Hash test", futureExpiry)

        db.updateHistoryEntryContent("Hash test", "Hash changed")

        // Verify hash correctness by checking that dedup works with the new hash
        // Adding another entry with old content should succeed (no longer in table)
        val added = db.addClipboardEntry("Hash test", futureExpiry)
        assertTrue("Old content should be addable again (hash cleared)", added)
        assertEquals(2, db.getActiveClipboardEntries().size)
    }

    @Test
    fun testEditRejectsDuplicateInSameTable() {
        clearAllTables()
        db.addClipboardEntry("Entry A", futureExpiry)
        db.addClipboardEntry("Entry B", futureExpiry)

        // Try to edit "Entry A" to "Entry B" — should conflict
        val result = db.updateHistoryEntryContent("Entry A", "Entry B")
        assertTrue("Should be DuplicateConflict", result is EditEntryResult.DuplicateConflict)

        // Verify neither entry was modified
        val entries = db.getActiveClipboardEntries()
        assertEquals(2, entries.size)
        assertTrue(entries.any { it.content == "Entry A" })
        assertTrue(entries.any { it.content == "Entry B" })
    }

    /**
     * Maintainer decision 2026-11-26: the inline editor's History update MERGES into a row that
     * already holds the new text: the edited row is removed and the existing one moves to the top
     * with a fresh expiry, as a new copy of that text would (ClipboardDatabase.addClipboardEntry's
     * #108 move). The plain update above keeps refusing (Clean uses it).
     */
    @Test
    fun testMergingEditFoldsIntoTheExistingHistoryRow() {
        clearAllTables()
        db.addClipboardEntry("https://github.com/tribixbite/rustdesk-server", futureExpiry)
        Thread.sleep(5)
        db.addClipboardEntry("https://github.com/rustdesk/rustdesk-server", futureExpiry)
        val oldTop = db.historyEntryTimestamp("https://github.com/rustdesk/rustdesk-server")!!
        Thread.sleep(5)
        val freshExpiry = System.currentTimeMillis() + 7_200_000L

        val result = db.updateHistoryEntryContentMerging(
            "https://github.com/rustdesk/rustdesk-server", "https://github.com/tribixbite/rustdesk-server", freshExpiry,
        )

        assertEquals(EditEntryResult.Success, result)
        val entries = db.getActiveClipboardEntries()
        assertEquals("one row remains", listOf("https://github.com/tribixbite/rustdesk-server"), entries.map { it.content })
        assertTrue("it moved to the top", entries.single().timestamp > oldTop)
    }

    @Test
    fun testMergingEditKeepsPrivacySticky() {
        clearAllTables()
        db.addClipboardEntry("shared text", futureExpiry, isPrivate = false)
        db.addClipboardEntry("secret draft", futureExpiry, isPrivate = true, sourcePackage = "org.vault")

        assertEquals(EditEntryResult.Success, db.updateHistoryEntryContentMerging("secret draft", "shared text", futureExpiry))

        val merged = db.getActiveClipboardEntries().single()
        assertEquals("shared text", merged.content)
        assertTrue("an edited private row keeps the merged text private (#156)", merged.isPrivate)
        assertEquals("org.vault", merged.sourcePackage)
    }

    @Test
    fun testMergingEditNeverFoldsIntoAMediaRow() {
        clearAllTables()
        db.addMediaClipboardEntry("IMG_2041.png", futureExpiry, "image/png", null, "clipboard_media/1/IMG_2041.png", "sha-1")
        db.addClipboardEntry("a caption", futureExpiry)

        val result = db.updateHistoryEntryContentMerging("a caption", "IMG_2041.png", futureExpiry)

        // A media row's content_hash is its file's SHA-256, never the text hash, so it is not even
        // found as a duplicate: the caption is edited in place and the picture's row is untouched.
        assertEquals(EditEntryResult.Success, result)
        val entries = db.getActiveClipboardEntries()
        assertEquals(2, entries.size)
        assertTrue("the picture is still a picture", entries.any { it.content == "IMG_2041.png" && it.isMedia })
        assertTrue("the edited caption is a text row", entries.any { it.content == "IMG_2041.png" && !it.isMedia })
    }

    @Test
    fun testMergingEditWithoutADuplicateIsAPlainEdit() {
        clearAllTables()
        db.addClipboardEntry("Entry A", futureExpiry)
        val stamp = db.historyEntryTimestamp("Entry A")!!

        assertEquals(EditEntryResult.Success, db.updateHistoryEntryContentMerging("Entry A", "Entry A2", futureExpiry))

        assertEquals("the edit keeps the row's place", stamp, db.historyEntryTimestamp("Entry A2"))
        assertEquals(1, db.getActiveClipboardEntries().size)
    }

    @Test
    fun testEditRejectsDuplicateInPinnedTable() {
        clearAllTables()
        db.pinEntry("Pin A")
        db.pinEntry("Pin B")

        val result = db.updatePinnedEntryContent("Pin A", "Pin B")
        assertTrue("Should be DuplicateConflict", result is EditEntryResult.DuplicateConflict)
    }

    @Test
    fun testEditRejectsDuplicateInTodoTable() {
        clearAllTables()
        db.addTodoEntry("Todo A")
        db.addTodoEntry("Todo B")

        val result = db.updateTodoEntryContent("Todo A", "Todo B")
        assertTrue("Should be DuplicateConflict", result is EditEntryResult.DuplicateConflict)
    }

    @Test
    fun testEditRejectsBlankContent() {
        clearAllTables()
        db.addClipboardEntry("Non-blank", futureExpiry)

        val resultEmpty = db.updateHistoryEntryContent("Non-blank", "")
        assertTrue("Empty should be InvalidContent", resultEmpty is EditEntryResult.InvalidContent)

        val resultBlank = db.updateHistoryEntryContent("Non-blank", "   ")
        assertTrue("Whitespace should be InvalidContent", resultBlank is EditEntryResult.InvalidContent)

        // Verify original unchanged
        assertEquals("Non-blank", db.getActiveClipboardEntries()[0].content)
    }

    @Test
    fun testEditNoOpWhenContentUnchanged() {
        clearAllTables()
        db.addClipboardEntry("Same content", futureExpiry)

        val result = db.updateHistoryEntryContent("Same content", "Same content")
        assertTrue("No-op should return Success", result is EditEntryResult.Success)
    }

    // ─── UT-4: whitespace/newline-only edits are real edits and persist verbatim ───

    @Test
    fun testEditTrailingNewlineOnlyPersists() {
        clearAllTables()
        db.addClipboardEntry("Newline edit", futureExpiry)

        val result = db.updateHistoryEntryContent("Newline edit", "Newline edit\n")
        assertTrue("Trailing-newline edit should succeed", result is EditEntryResult.Success)

        val entries = db.getActiveClipboardEntries()
        assertEquals(1, entries.size)
        assertEquals("Trailing newline must be stored verbatim", "Newline edit\n", entries[0].content)
    }

    @Test
    fun testEditLeadingWhitespaceOnlyPersistsInPinned() {
        clearAllTables()
        db.pinEntry("Indent edit")

        val result = db.updatePinnedEntryContent("Indent edit", "  Indent edit")
        assertTrue("Leading-whitespace edit should succeed", result is EditEntryResult.Success)

        val entries = db.getPinnedEntries()
        assertEquals(1, entries.size)
        assertEquals("Leading whitespace must be stored verbatim", "  Indent edit", entries[0].content)
    }

    @Test
    fun testEditInternalWhitespaceOnlyPersistsInTodo() {
        clearAllTables()
        db.addTodoEntry("Spacing edit here")

        val result = db.updateTodoEntryContent("Spacing edit here", "Spacing  edit\nhere")
        assertTrue("Internal-whitespace edit should succeed", result is EditEntryResult.Success)

        val entries = db.getTodoEntries()
        assertEquals(1, entries.size)
        assertEquals("Internal whitespace must be stored verbatim", "Spacing  edit\nhere", entries[0].content)
    }

    @Test
    fun testEditWhitespaceRemovalPersists() {
        clearAllTables()
        db.addClipboardEntry("Strip me", futureExpiry)
        db.updateHistoryEntryContent("Strip me", "Strip me\n")

        // Removing the whitespace again is also a real edit
        val result = db.updateHistoryEntryContent("Strip me\n", "Strip me")
        assertTrue("Whitespace-removal edit should succeed", result is EditEntryResult.Success)
        assertEquals("Strip me", db.getActiveClipboardEntries()[0].content)
    }

    @Test
    fun testDeleteAfterWhitespaceEdit() {
        clearAllTables()
        db.addClipboardEntry("Delete after edit", futureExpiry)
        db.updateHistoryEntryContent("Delete after edit", "Delete after edit\n")

        // Content-keyed delete must find the row by its exact stored content
        db.removeClipboardEntry("Delete after edit\n")
        assertEquals("Edited entry must be deletable", 0, db.getActiveClipboardEntries().size)
    }

    @Test
    fun testUnpinAfterWhitespaceEdit() {
        clearAllTables()
        db.pinEntry("Unpin after edit")
        db.updatePinnedEntryContent("Unpin after edit", "Unpin after edit\n")

        db.unpinEntry("Unpin after edit\n")
        assertEquals("Edited pinned entry must be unpinnable", 0, db.getPinnedEntries().size)
    }

    @Test
    fun testTodoStatusAfterWhitespaceEdit() {
        clearAllTables()
        db.addTodoEntry("Status after edit")
        db.updateTodoEntryContent("Status after edit", "Status after edit\n")

        val updated = db.setTodoEntryStatus("Status after edit\n", "completed")
        assertTrue("Status update must find whitespace-edited entry", updated)
    }

    @Test
    fun testEditWhitespaceOnlyContentStillRejected() {
        clearAllTables()
        db.addClipboardEntry("Keep me", futureExpiry)

        val result = db.updateHistoryEntryContent("Keep me", " \n\t ")
        assertTrue("Whitespace-only content must stay InvalidContent",
            result is EditEntryResult.InvalidContent)
        assertEquals("Keep me", db.getActiveClipboardEntries()[0].content)
    }

    @Test
    fun testEditPreservesTimestamp() {
        clearAllTables()
        val beforeAdd = System.currentTimeMillis()
        db.addClipboardEntry("Timestamp test", futureExpiry)
        Thread.sleep(50)

        val originalTimestamp = db.getActiveClipboardEntries()[0].timestamp
        assertTrue("Timestamp should be set", originalTimestamp >= beforeAdd)

        db.updateHistoryEntryContent("Timestamp test", "Timestamp edited")

        val editedTimestamp = db.getActiveClipboardEntries()[0].timestamp
        assertEquals("Timestamp should be preserved after edit", originalTimestamp, editedTimestamp)
    }

    @Test
    fun testEditPreservesTodoStatus() {
        clearAllTables()
        db.addTodoEntry("Status test")
        db.setTodoEntryStatus("Status test", "completed")

        db.updateTodoEntryContent("Status test", "Status edited")

        // Verify status was preserved — check via raw query since getTodoEntries
        // doesn't expose status directly through ClipboardEntry
        val cursor = db.readableDatabase.rawQuery(
            "SELECT status FROM todo_entries WHERE content = ?",
            arrayOf("Status edited")
        )
        cursor.use {
            assertTrue("Should find edited entry", it.moveToFirst())
            assertEquals("Status should be preserved", "completed", it.getString(0))
        }
    }

    @Test
    fun testEditPreservesPinnedPosition() {
        clearAllTables()
        db.pinEntry("First pin")
        db.pinEntry("Second pin")
        db.pinEntry("Third pin")

        // Get position of second pin before edit
        val posBefore = db.readableDatabase.rawQuery(
            "SELECT position FROM pinned_entries WHERE content = ?",
            arrayOf("Second pin")
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getDouble(0)
        }

        db.updatePinnedEntryContent("Second pin", "Second pin edited")

        val posAfter = db.readableDatabase.rawQuery(
            "SELECT position FROM pinned_entries WHERE content = ?",
            arrayOf("Second pin edited")
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getDouble(0)
        }

        assertEquals("Position should be preserved", posBefore, posAfter, 0.001)
    }

    @Test
    fun testEditPreservesTags() {
        clearAllTables()
        db.pinEntry("Tagged entry")
        db.setPinnedEntryTags("Tagged entry", listOf("work", "important"))

        db.updatePinnedEntryContent("Tagged entry", "Tagged edited")

        val tags = db.readableDatabase.rawQuery(
            "SELECT tags FROM pinned_entries WHERE content = ?",
            arrayOf("Tagged edited")
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getString(0)
        }

        assertTrue("Tags should contain 'work'", tags.contains("work"))
        assertTrue("Tags should contain 'important'", tags.contains("important"))
    }

    @Test
    fun testEditCrossTableIndependence() {
        // COPY semantics: editing in one tab must NOT affect copies in other tabs
        clearAllTables()
        val content = "Cross-table test"
        db.addClipboardEntry(content, futureExpiry)
        db.pinEntry(content)
        db.addTodoEntry(content)

        // Edit only the pinned copy
        val result = db.updatePinnedEntryContent(content, "Pinned only edit")
        assertTrue("Should succeed", result is EditEntryResult.Success)

        // History and todo copies should be unaffected
        assertEquals(content, db.getActiveClipboardEntries()[0].content)
        assertEquals(content, db.getTodoEntries()[0].content)
        assertEquals("Pinned only edit", db.getPinnedEntries()[0].content)
    }

    @Test
    fun testEditNonexistentEntryReturnsError() {
        clearAllTables()

        val result = db.updateHistoryEntryContent("Does not exist", "New content")
        // 2026-10-26 (todo 22): a missing row is the optimistic-concurrency conflict.
        assertTrue("Should return EntryChanged for missing entry", result is EditEntryResult.EntryChanged)
    }

    @Test
    fun anEditOfAnEntryThatChangedSinceItWasOpenedIsRefused() {
        clearAllTables()
        assertTrue(db.addClipboardEntry("opened text", futureExpiry))
        // another writer changes the row after the editor opened "opened text"
        assertEquals(EditEntryResult.Success, db.updateHistoryEntryContent("opened text", "changed elsewhere"))

        val result = db.updateHistoryEntryContent("opened text", "the editor's version")

        assertEquals(EditEntryResult.EntryChanged, result)
        assertEquals(listOf("changed elsewhere"), db.getActiveClipboardEntries().map { it.content })
    }
    @Test
    fun bulkSnapshotAcrossPagesSkipsNewAndEditedEntries() {
        repeat(205) { assertTrue(db.addClipboardEntry("bulk-$it", futureExpiry)) }
        val snapshot = ClipboardDeleteSnapshot(ClipboardTab.HISTORY, db.getActiveClipboardEntries())
        assertEquals(205, snapshot.entries.size)
        assertTrue(db.addClipboardEntry("new-after-confirmation", futureExpiry))
        assertEquals(EditEntryResult.Success, db.updateHistoryEntryContent("bulk-0", "changed-after-confirmation"))
        assertEquals(204, db.deleteSnapshot(snapshot).getOrThrow().first)
        assertEquals(setOf("new-after-confirmation", "changed-after-confirmation"),
            db.getActiveClipboardEntries().map { it.content }.toSet())
    }

    @Test
    fun bulkSnapshotsAreTabScopedAndRetainSharedMediaReferences() {
        val media = "clipboard_media/test/shared.png"
        assertTrue(db.addMediaClipboardEntry("media", futureExpiry, "image/png", byteArrayOf(1), media, "bulk-media-fixture-hash"))
        assertTrue(db.pinEntry("media", System.currentTimeMillis(), "image/png", byteArrayOf(1), media))
        assertTrue(db.addTodoEntry("media", System.currentTimeMillis(), "image/png", byteArrayOf(1), media))
        val history = ClipboardDeleteSnapshot(ClipboardTab.HISTORY, db.getActiveClipboardEntries())
        assertEquals(setOf(media), db.deleteSnapshot(history).getOrThrow().second)
        assertEquals(1, db.getPinnedEntries().size)
        assertEquals(1, db.getTodoEntries().size)
        assertTrue(db.isMediaPathReferenced(media))
        assertEquals(1, db.deleteSnapshot(ClipboardDeleteSnapshot(ClipboardTab.PINNED, db.getPinnedEntries())).getOrThrow().first)
        assertTrue(db.isMediaPathReferenced(media))
        assertEquals(1, db.deleteSnapshot(ClipboardDeleteSnapshot(ClipboardTab.TODOS, db.getTodoEntries())).getOrThrow().first)
        assertFalse(db.isMediaPathReferenced(media))
    }

    @Test
    fun bulkSnapshotRollsBackWhenAnyIdentityIsInvalid() {
        db.addClipboardEntry("retained-on-error", futureExpiry)
        val rows = db.getActiveClipboardEntries() + ClipboardEntry("invalid", 1, rowId = 0)
        assertTrue(db.deleteSnapshot(ClipboardDeleteSnapshot(ClipboardTab.HISTORY, rows)).isFailure)
        assertEquals(listOf("retained-on-error"), db.getActiveClipboardEntries().map { it.content })
    }

    @Test
    fun bulkSnapshotSkipsMetadataChangesAndRepeatedConfirmationIsHarmless() {
        db.pinEntry("tagged", System.currentTimeMillis())
        val snapshot = ClipboardDeleteSnapshot(ClipboardTab.PINNED, db.getPinnedEntries())
        db.setPinnedEntryTags("tagged", listOf("changed"))
        assertEquals(0, db.deleteSnapshot(snapshot).getOrThrow().first)
        val current = ClipboardDeleteSnapshot(ClipboardTab.PINNED, db.getPinnedEntries())
        assertEquals(1, db.deleteSnapshot(current).getOrThrow().first)
        assertEquals(0, db.deleteSnapshot(current).getOrThrow().first)
    }

    /**
     * Persistent selection (2026-10-07) against real rows: a selection built on one load,
     * reconciled against a reload in which one row was edited, deletes only the unchanged
     * rows — by row identity — and leaves the edited row and the pinned COPY in place.
     */
    @Test
    fun selectionResolvedAfterReloadDeletesUnchangedRowsByIdentityAndKeepsCopies() {
        repeat(3) { assertTrue(db.addClipboardEntry("sel-$it", futureExpiry)) }
        assertTrue(db.pinEntry("sel-0", System.currentTimeMillis()))
        val selection = ClipboardSelection(ClipboardTab.HISTORY)
        assertEquals(3, selection.selectAll(db.getActiveClipboardEntries()))
        assertEquals(EditEntryResult.Success, db.updateHistoryEntryContent("sel-1", "sel-1 edited"))
        val reloaded = db.getActiveClipboardEntries()
        assertEquals(1, selection.reconcile(reloaded))
        val snapshot = selection.resolve(reloaded)
        assertEquals(2, db.deleteSnapshot(snapshot).getOrThrow().first)
        assertEquals(listOf("sel-1 edited"), db.getActiveClipboardEntries().map { it.content })
        assertEquals(listOf("sel-0"), db.getPinnedEntries().map { it.content })
    }

    // =========================================================================
    // Fable audit H3 (2026-11-28): a row over the 2 MiB CursorWindow hid History.
    // The readers' catch returned the rows read so far, so one such row emptied History (or cut
    // it at that row), and exportToJSON returned null, which made a full backup leave the
    // clipboard out. Only an import could store one. Rows are inserted raw here, as an old
    // import did, to reach the readers.
    // =========================================================================

    /** Text over every read budget and over the CursorWindow (2.5 MB of ASCII). */
    private val oversized = "o".repeat(2_500_000)

    private fun insertRaw(table: String, content: String, tags: String? = null, extra: android.content.ContentValues.() -> Unit = {}) {
        val now = System.currentTimeMillis()
        val values = android.content.ContentValues().apply {
            put("content", content)
            put("content_hash", content.hashCode().toString())
            when (table) {
                "clipboard_entries" -> { put("timestamp", now); put("expiry_timestamp", futureExpiry) }
                "pinned_entries" -> { put("created_timestamp", now); put("pinned_timestamp", now); put("position", 99.0) }
                "todo_entries" -> { put("created_timestamp", now); put("added_timestamp", now); put("position", 99.0); put("status", "active") }
            }
            if (tags != null) put("tags", tags)
            extra()
        }
        assertTrue("raw insert into $table", db.writableDatabase.insert(table, null, values) != -1L)
    }

    @Test
    fun anOversizedHistoryRowDoesNotHideTheOtherRows() {
        db.addClipboardEntry("newest", futureExpiry)
        insertRaw("clipboard_entries", oversized) { put("timestamp", 1L) } // between the two by age
        db.addClipboardEntry("oldest", futureExpiry)
        // Make "newest" the newest and "oldest" the oldest.
        db.writableDatabase.execSQL("UPDATE clipboard_entries SET timestamp = 2 WHERE content = 'newest'")
        db.writableDatabase.execSQL("UPDATE clipboard_entries SET timestamp = 0 WHERE content = 'oldest'")

        val contents = db.getActiveClipboardEntries().map { it.content }

        assertEquals(listOf("newest", "oldest"), contents)
    }

    @Test
    fun anOversizedPinnedOrTodoRowDoesNotHideTheOtherRows() {
        assertTrue(db.pinEntry("pinned ok", System.currentTimeMillis()))
        assertTrue(db.setPinnedEntryTags("pinned ok", listOf("work")))
        insertRaw("pinned_entries", oversized)
        assertTrue(db.addTodoEntry("todo ok"))
        assertTrue(db.setTodoEntryTags("todo ok", listOf("home")))
        insertRaw("todo_entries", oversized)
        // Tags alone over the budget hide nothing either.
        insertRaw("pinned_entries", "big tags", tags = "[\"" + "t".repeat(2_500_000) + "\"]")

        assertEquals(listOf("pinned ok"), db.getPinnedEntries().map { it.content })
        assertEquals(listOf("pinned ok"), db.getPinnedEntriesFull().map { it.content })
        assertEquals(listOf("todo ok"), db.getTodoEntries().map { it.content })
        assertEquals(listOf("todo ok"), db.getTodoEntriesFull().map { it.content })
        // The tag list read survives the oversized tags row too, and still returns the real tags.
        assertTrue("work" in db.getAllPinnedTags())
        assertTrue("home" in db.getAllTodoTags())
    }

    @Test
    fun exportLeavesOutAnOversizedRowInsteadOfReturningNull() {
        db.addClipboardEntry("kept history", futureExpiry)
        insertRaw("clipboard_entries", oversized)
        assertTrue(db.pinEntry("kept pinned", System.currentTimeMillis()))
        insertRaw("pinned_entries", oversized)
        assertTrue(db.addTodoEntry("kept todo"))
        insertRaw("todo_entries", oversized)

        val json = db.exportToJSON()
        assertNotNull("one oversized row must not drop the whole clipboard from a backup", json)
        json!!
        fun contents(key: String) = (0 until json.getJSONArray(key).length()).map { json.getJSONArray(key).getJSONObject(it).getString("content") }
        assertEquals(listOf("kept history"), contents("active_entries"))
        assertEquals(listOf("kept pinned"), contents("pinned_entries"))
        assertEquals(listOf("kept todo"), contents("todo_entries"))
        assertEquals("the left-out rows are counted", 3, json.getInt("oversized_skipped"))
    }

    @Test
    fun importSkipsAndCountsEntriesOverTheClippingCap() {
        val cap = ClipboardSizePolicy.MAX_STORED_ITEM_BYTES.toInt()
        val now = System.currentTimeMillis()
        fun entry(content: String, tags: String? = null) = JSONObject().apply {
            put("content", content)
            put("timestamp", now)
            put("position", 1.0)
            if (tags != null) put("tags", tags)
        }
        val json = JSONObject().apply {
            put("export_version", 5)
            put("active_entries", JSONArray().apply {
                put(entry("small history"))
                put(entry("h".repeat(cap)))      // exactly at the cap: kept
                put(entry("H".repeat(cap + 1)))  // one byte over: skipped
            })
            put("pinned_entries", JSONArray().apply {
                put(entry("P".repeat(cap + 1)))
                put(entry("small pinned", tags = "[\"" + "t".repeat(ClipboardSizePolicy.MAX_STORED_TAGS_BYTES.toInt()) + "\"]"))
                put(entry("pinned ok"))
            })
            put("todo_entries", JSONArray().apply { put(entry("T".repeat(cap + 1))); put(entry("todo ok")) })
        }

        val result = db.importFromJSON(json)

        assertEquals("history imported", 2, result[0])
        assertEquals("pinned imported", 1, result[1])
        assertEquals("todo imported", 1, result[2])
        assertEquals("not duplicates", 0, result[3])
        assertEquals("too large: one per table, plus the oversized tags", 4, result[5])
        assertEquals(2, db.getActiveClipboardEntries().size)
        assertEquals(listOf("pinned ok"), db.getPinnedEntries().map { it.content })
        assertEquals(listOf("todo ok"), db.getTodoEntries().map { it.content })
    }

    // =========================================================================
    // #156: privacy of an edited row (real SQLite)
    // =========================================================================

    /** One text row as an older build could have left it, bypassing the capture's de-duplication. */
    private fun insertTextRow(content: String, isPrivate: Boolean, source: String? = null, expiry: Long = futureExpiry) {
        val values = android.content.ContentValues().apply {
            put("content", content)
            put("content_hash", content.hashCode().toString())
            put("timestamp", System.currentTimeMillis())
            put("expiry_timestamp", expiry)
            put("is_private", if (isPrivate) 1 else 0)
            if (source != null) put("source_package", source)
        }
        assertTrue(db.writableDatabase.insert("clipboard_entries", null, values) > 0)
    }

    @Test
    fun pinAndTodoOfAWhitespaceEditedPrivateEntryKeepTextMarkerAndSource() {
        assertTrue(db.addClipboardEntry("secret", futureExpiry, isPrivate = true, sourcePackage = "com.bank"))
        val edited = "  secret\n"
        assertEquals(EditEntryResult.Success, db.updateHistoryEntryContent("secret", edited))

        assertTrue(db.pinEntry(edited))
        assertTrue(db.addTodoEntry(edited))

        val pinned = db.getPinnedEntriesFull().single()
        val todo = db.getTodoEntriesFull().single()
        assertEquals(edited, pinned.content)
        assertEquals(edited, todo.content)
        assertTrue(pinned.isPrivate)
        assertTrue(todo.isPrivate)
        assertEquals("com.bank", pinned.sourcePackage)
        assertEquals("com.bank", todo.sourcePackage)
        assertTrue(db.isPinned(edited))
        assertTrue(db.isTodo(edited))
        assertFalse("the same text again is a duplicate", db.pinEntry(edited))
    }

    @Test
    fun getPrivateMarkerFindsThePrivateRowBehindAnOrdinaryOne() {
        insertTextRow("same", isPrivate = false)
        insertTextRow("same", isPrivate = true, source = "com.bank")
        assertEquals(Pair(true, "com.bank"), db.getPrivateMarker("same"))
    }

    @Test
    fun historyEntryIsPrivateLooksPastMediaAndExpiredRows() {
        assertTrue(db.addMediaClipboardEntry("secret.png", futureExpiry, "image/png", null, "clipboard_media/0/a.png", "sha"))
        insertTextRow("secret.png", isPrivate = false, expiry = pastExpiry)
        insertTextRow("secret.png", isPrivate = true)
        assertEquals(true, db.historyEntryIsPrivate("secret.png"))

        assertTrue(db.addClipboardEntry("ordinary", futureExpiry))
        assertEquals(false, db.historyEntryIsPrivate("ordinary"))
        assertNull(db.historyEntryIsPrivate("never stored"))
    }

    // =========================================================================
    // v2.0 audit M-39 / L-19 / L-20
    // =========================================================================

    @Test
    fun setTodoStatusAndTagsByRowIdDoNotMutateSameNamedMediaRow() {
        val image = "clipboard_media/001/${"a1".repeat(32)}.png"
        db.addTodoEntry("photo.png")
        db.addTodoEntry("photo.png", mimeType = "image/png", mediaPath = image)
        db.pinEntry("photo.png")
        db.pinEntry("photo.png", mimeType = "image/png", mediaPath = image)
        val todoText = db.getTodoEntries().single { it.mediaPath == null }
        val pinnedText = db.getPinnedEntries().single { it.mediaPath == null }

        assertTrue(db.setTodoEntryStatus("photo.png", TodoEntry.STATUS_COMPLETED, todoText.rowId))
        assertTrue(db.setTodoEntryTags("photo.png", listOf("work"), todoText.rowId))
        assertTrue(db.setPinnedEntryTags("photo.png", listOf("home"), pinnedText.rowId))

        val todos = db.getTodoEntries().associateBy { it.mediaPath }
        assertEquals(TodoEntry.STATUS_COMPLETED, todos.getValue(null).todoStatus)
        assertEquals(listOf("work"), todos.getValue(null).tags)
        assertEquals(TodoEntry.STATUS_ACTIVE, todos.getValue(image).todoStatus)
        assertEquals(emptyList<String>(), todos.getValue(image).tags)
        val pins = db.getPinnedEntries().associateBy { it.mediaPath }
        assertEquals(listOf("home"), pins.getValue(null).tags)
        assertEquals(emptyList<String>(), pins.getValue(image).tags)
    }

    @Test
    fun importFromJsonHandlesNullMediaPathSourcePackageAndV3TimestampsWithoutLegacyTimestamp() {
        val row = """{"content":"x","created_timestamp":1000,"pinned_timestamp":2000,"added_timestamp":2000,
            "position":1.0,"media_path":null,"source_package":null}"""
        val counts = db.importFromJSON(JSONObject(
            """{"export_version":3,"pinned_entries":[$row],"todo_entries":[$row]}"""))

        assertEquals("pinned rows added", 1, counts[1])
        assertEquals("to-do rows added", 1, counts[2])
        for (entry in listOf(db.getPinnedEntries().single(), db.getTodoEntries().single())) {
            assertNull(entry.mediaPath)
            assertNull(entry.sourcePackage)
            assertEquals(2000L, entry.timestamp)
        }
        assertEquals(1000L, db.getPinnedEntriesFull().single().createdTimestamp)
    }

    /**
     * Clear history removes the text from the database's files too, not only from the list. This
     * holds with the platform's journal mode (secure delete, journal emptied at commit); a
     * write-ahead log keeps deleted rows on disk until a later checkpoint.
     */
    @Test
    fun clearedHistoryTextIsNotLeftInTheDatabaseFiles() {
        val marker = "ck-cleared-${System.nanoTime()}"
        db.addClipboardEntry(marker, futureExpiry)
        db.clearAllEntries().getOrThrow()

        val file = context.getDatabasePath("clipboard_history.db")
        val holding = file.parentFile!!.listFiles { f -> f.name.startsWith(file.name) }!!
            .filter { String(it.readBytes(), Charsets.ISO_8859_1).contains(marker) }
        assertEquals("files still holding the cleared text", emptyList<String>(), holding.map { it.name })
    }
}
