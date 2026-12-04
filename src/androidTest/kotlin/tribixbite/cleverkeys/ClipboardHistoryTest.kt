package tribixbite.cleverkeys

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented tests for ClipboardHistoryService.
 * Tests clipboard history functionality including the TransactionTooLargeException fix (Issue #71).
 */
@RunWith(AndroidJUnit4::class)
class ClipboardHistoryTest {

    private lateinit var context: Context
    private var clipboardService: ClipboardHistoryService? = null

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext

        // Initialize Config for testing
        TestConfigHelper.ensureConfigInitialized(context)

        // Get clipboard service. Fail ALL tests loudly if it is unavailable —
        // every test body uses `clipboardService?.`, so a null service would
        // otherwise turn the whole class into silent no-op passes (ARC-044).
        clipboardService = ClipboardHistoryService.get_service(context)
        assertNotNull("ClipboardHistoryService must be available for this suite", clipboardService)
        // addClip() silently no-ops when history is disabled — assert the gate
        // is open so the add/remove tests below actually exercise storage. The gate is the
        // STORED setting (ClipboardHistoryService.storedCapture), not the in-memory Config,
        // which TestConfigHelper builds from a separate prefs file.
        assertTrue(
            "clipboard_history_enabled must be on for this suite to be meaningful",
            ClipboardCaptureSettings.fromSettings(storedPrefs()).historyEnabled
        )
    }

    @After
    fun cleanup() {
        // Clear test data
        clipboardService?.clearHistory()
    }

    /** The preferences the service reads its capture switches and limits from. */
    private fun storedPrefs() = DirectBootAwarePreferences.get_shared_preferences(context)

    // =========================================================================
    // Clipboard history operations tests
    // =========================================================================

    @Test
    fun testAddClipEntry() {
        val testClip = "Test clipboard entry ${System.currentTimeMillis()}"

        clipboardService?.addClip(testClip)

        val history = clipboardService?.clearExpiredAndGetHistory() ?: emptyList()
        val hasTestClip = history.any { it.content == testClip }
        assertTrue("Clipboard should contain added entry", hasTestClip)
    }

    @Test
    fun testAddEmptyClipRejected() {
        val initialHistory = clipboardService?.clearExpiredAndGetHistory() ?: emptyList()
        val initialSize = initialHistory.size

        clipboardService?.addClip("")
        clipboardService?.addClip("   ") // Whitespace only
        clipboardService?.addClip(null)

        val afterHistory = clipboardService?.clearExpiredAndGetHistory() ?: emptyList()
        assertEquals("Empty clips should not be added", initialSize, afterHistory.size)
    }

    @Test
    fun testRemoveClipEntry() {
        val testClip = "To be removed ${System.currentTimeMillis()}"

        clipboardService?.addClip(testClip)
        clipboardService?.removeHistoryEntry(testClip)

        val history = clipboardService?.clearExpiredAndGetHistory() ?: emptyList()
        val hasTestClip = history.any { it.content == testClip }
        assertFalse("Removed entry should not be in history", hasTestClip)
    }

    @Test
    fun testClearHistory() {
        clipboardService?.addClip("Test entry 1")
        clipboardService?.addClip("Test entry 2")
        clipboardService?.clearHistory()

        // Pinned rows live in their own table since schema v4, so History is simply empty.
        val history = clipboardService?.clearExpiredAndGetHistory() ?: emptyList()
        assertTrue("History must be empty after clear, was ${history.map { it.content }}", history.isEmpty())
    }

    // =========================================================================
    // History count limit (the old fixed 100-entry display cap of Issue #71 is gone:
    // the read returns every row unless the user's count limit applies)
    // =========================================================================

    @Test
    fun testHistoryReadHonoursTheStoredCountLimit() {
        clearAllTablesForEdit()
        val prefs = storedPrefs()
        val savedLimit = prefs.all["clipboard_history_limit"]
        val savedType = prefs.all["clipboard_limit_type"]
        try {
            prefs.edit().putInt("clipboard_history_limit", 3).putString("clipboard_limit_type", "count").commit()
            // Straight into the database, so only the read-side cut can keep the list at 3.
            val db = ClipboardDatabase.getInstance(context)
            val expiry = System.currentTimeMillis() + 3_600_000L
            for (i in 1..5) {
                assertTrue(db.addClipboardEntry("limit row $i", expiry))
                Thread.sleep(5)  // distinct timestamps, so the newest-first order is defined
            }
            val history = clipboardService!!.clearExpiredAndGetHistory().map { it.content }
            assertEquals(listOf("limit row 5", "limit row 4", "limit row 3"), history)
        } finally {
            val e = prefs.edit()
            if (savedLimit is Int) e.putInt("clipboard_history_limit", savedLimit) else e.remove("clipboard_history_limit")
            if (savedType is String) e.putString("clipboard_limit_type", savedType) else e.remove("clipboard_limit_type")
            e.commit()
        }
    }

    @Test
    fun testLargeClipboardDoesNotCrash() {
        // Add many entries to test the limit. Unique content per entry so the
        // consecutive-duplicate filter cannot swallow any of them.
        val marker = System.currentTimeMillis()
        repeat(50) { i ->
            clipboardService?.addClip("Test entry $i - $marker")
        }

        // Must not throw TransactionTooLargeException (Issue #71) — and other
        // exceptions are failures too, not something to swallow.
        val history = clipboardService?.clearExpiredAndGetHistory() ?: emptyList()

        assertTrue(
            "All 50 added entries must be retrievable (got ${history.size})",
            history.count { it.content.endsWith("- $marker") } == 50
        )
    }

    // =========================================================================
    // Pinned entries tests
    // =========================================================================

    @Test
    fun testPinEntry() {
        val testClip = "Pinned entry ${System.currentTimeMillis()}"

        clipboardService?.addClip(testClip)
        clipboardService?.pinEntry(testClip)

        val pinnedEntries = clipboardService?.getPinnedEntries() ?: emptyList()
        val hasPinned = pinnedEntries.any { it.content == testClip }
        assertTrue("Entry should be pinned", hasPinned)
    }

    @Test
    fun testUnpinEntry() {
        val testClip = "To unpin ${System.currentTimeMillis()}"

        clipboardService?.addClip(testClip)
        clipboardService?.pinEntry(testClip)
        clipboardService?.unpinEntry(testClip)

        val pinnedEntries = clipboardService?.getPinnedEntries() ?: emptyList()
        val hasPinned = pinnedEntries.any { it.content == testClip }
        assertFalse("Entry should be unpinned", hasPinned)
    }

    @Test
    fun testPinnedEntriesSurviveClear() {
        val pinnedClip = "Survives clear ${System.currentTimeMillis()}"

        clipboardService?.addClip(pinnedClip)
        clipboardService?.pinEntry(pinnedClip)
        clipboardService?.clearHistory()

        val pinnedEntries = clipboardService?.getPinnedEntries() ?: emptyList()
        val hasPinned = pinnedEntries.any { it.content == pinnedClip }
        assertTrue("Pinned entry should survive clear", hasPinned)

        // Clean up
        clipboardService?.unpinEntry(pinnedClip)
        clipboardService?.removeHistoryEntry(pinnedClip)
    }

    // =========================================================================
    // Storage stats tests
    // =========================================================================

    @Test
    fun testGetStorageStats() {
        clearAllTablesForEdit()
        clipboardService!!.addClip("Stats test entry")

        val stats = clipboardService!!.getStorageStats()
        assertTrue("one stored clip must be counted, was '$stats'", stats.startsWith("1 active entries ("))
        assertFalse("nothing is pinned, so no pinned line: '$stats'", stats.contains("pinned"))
    }

    // =========================================================================
    // Clipboard status tests
    // =========================================================================

    @Test
    fun testGetClipboardStatus() {
        // History on (setup asserts it): one of the three monitoring states, never the
        // "disabled" text.
        val status = clipboardService!!.getClipboardStatus()
        assertTrue(
            "unexpected status '$status'",
            status == "Clipboard access requires setting this keyboard as default input method" ||
                status == "Clipboard monitoring inactive - open keyboard to activate" ||
                status.startsWith("Clipboard monitoring active (")
        )

        // History off in the STORED settings: the status says so, whatever the listener state.
        val prefs = storedPrefs()
        val saved = prefs.all["clipboard_history_enabled"]
        try {
            prefs.edit().putBoolean("clipboard_history_enabled", false).commit()
            assertEquals("Clipboard history disabled in settings", clipboardService!!.getClipboardStatus())
        } finally {
            val e = prefs.edit()
            if (saved is Boolean) e.putBoolean("clipboard_history_enabled", saved) else e.remove("clipboard_history_enabled")
            e.commit()
        }
    }

    // =========================================================================
    // Size limit tests
    // =========================================================================

    @Test
    fun testLargeClipSizeCheck() {
        // storeClip refuses a clip over the stored per-item limit and keeps one under it.
        clearAllTablesForEdit()
        val maxKb = ClipboardHistoryLimits.fromSettings(storedPrefs()).maxItemSizeKb
        val tooLarge = "y".repeat(maxKb * 1024 + 1)
        val small = "x".repeat(100)

        clipboardService!!.addClip(tooLarge)
        clipboardService!!.addClip(small)

        val history = clipboardService!!.clearExpiredAndGetHistory().map { it.content }
        assertFalse("a clip over ${maxKb} KB must be refused", history.contains(tooLarge))
        assertTrue("a 100-byte clip must be stored", history.contains(small))
    }

    // =========================================================================
    // Change listener tests
    // =========================================================================

    @Test
    fun testSetChangeListener() {
        var listenerCalled = false
        val listener = ClipboardHistoryService.OnClipboardHistoryChange {
            listenerCalled = true
        }

        clipboardService?.setOnClipboardHistoryChange(listener)
        // Unique content, so the consecutive-duplicate filter cannot apply —
        // a successful insert MUST notify the registered listener.
        clipboardService?.addClip("Trigger listener ${System.currentTimeMillis()}")
        // Listener calls are delivered on the main thread (2026-10-25); this test runs off it.
        InstrumentationRegistry.getInstrumentation().waitForIdleSync()

        assertTrue("Change listener must fire when a unique clip is added", listenerCalled)

        // Clean up listener
        clipboardService?.setOnClipboardHistoryChange(null)
    }

    @Test
    fun testRemoveChangeListener() {
        var fired = false
        clipboardService!!.setOnClipboardHistoryChange(
            ClipboardHistoryService.OnClipboardHistoryChange { fired = true }
        )
        // Replacing the listener with null must stop the notifications.
        clipboardService!!.setOnClipboardHistoryChange(null)
        val clip = "No listener test ${System.currentTimeMillis()}"
        clipboardService!!.addClip(clip)
        InstrumentationRegistry.getInstrumentation().waitForIdleSync() // main-thread delivery

        assertFalse("a removed listener must not be called", fired)
        assertTrue("the clip is still stored", clipboardService!!.clearExpiredAndGetHistory().any { it.content == clip })
    }

    // =========================================================================
    // Inline edit: editEntryContent() — service-layer routing + validation
    //
    // Tests the public API that routes to the correct table, validates size
    // limits, and fires the change listener on success.
    // =========================================================================

    /** Helper: clear all 3 tables for edit test isolation */
    private fun clearAllTablesForEdit() {
        val db = ClipboardDatabase.getInstance(context)
        db.writableDatabase.delete("clipboard_entries", null, null)
        db.writableDatabase.delete("pinned_entries", null, null)
        db.writableDatabase.delete("todo_entries", null, null)
    }

    @Test
    fun testEditHistoryViaService() {
        clearAllTablesForEdit()
        clipboardService?.addClip("Service edit test")
        Thread.sleep(50)

        val result = clipboardService?.editEntryContent(
            "Service edit test", "Service edited", ClipboardTab.HISTORY
        )
        assertTrue("Should succeed", result is EditEntryResult.Success)

        val entries = clipboardService?.clearExpiredAndGetHistory() ?: emptyList()
        assertTrue("Should contain edited content", entries.any { it.content == "Service edited" })
        assertFalse("Should not contain original", entries.any { it.content == "Service edit test" })
    }

    @Test
    fun testEditPinnedViaService() {
        clearAllTablesForEdit()
        clipboardService?.pinEntry("Pin service test")

        val result = clipboardService?.editEntryContent(
            "Pin service test", "Pin service edited", ClipboardTab.PINNED
        )
        assertTrue("Should succeed", result is EditEntryResult.Success)

        val pinned = clipboardService?.getPinnedEntries() ?: emptyList()
        assertTrue(pinned.any { it.content == "Pin service edited" })
    }

    @Test
    fun testEditTodoViaService() {
        clearAllTablesForEdit()
        clipboardService?.addToTodo("Todo service test")

        val result = clipboardService?.editEntryContent(
            "Todo service test", "Todo service edited", ClipboardTab.TODOS
        )
        assertTrue("Should succeed", result is EditEntryResult.Success)

        // Service doesn't expose getTodoEntries() — use database directly
        val db = ClipboardDatabase.getInstance(context)
        val todos = db.getTodoEntries()
        assertTrue(todos.any { it.content == "Todo service edited" })
    }

    @Test
    fun testEditNoOpWhenUnchanged() {
        clearAllTablesForEdit()
        clipboardService?.addClip("Unchanged content")

        val result = clipboardService?.editEntryContent(
            "Unchanged content", "Unchanged content", ClipboardTab.HISTORY
        )
        assertTrue("No-op should return Success", result is EditEntryResult.Success)
    }

    @Test
    fun testEditWhitespaceOnlyChangePersists() {
        clearAllTablesForEdit()
        clipboardService?.addClip("Trim test")
        Thread.sleep(50)

        // UT-4: a whitespace-only change is a real edit — it must be written to the
        // DB verbatim, not silently swallowed by a trimmed-equality no-op guard.
        val result = clipboardService?.editEntryContent(
            "Trim test", "Trim test\n", ClipboardTab.HISTORY
        )
        assertTrue("Whitespace-only edit should succeed", result is EditEntryResult.Success)

        val entries = clipboardService?.clearExpiredAndGetHistory() ?: emptyList()
        assertTrue("Edited content with trailing newline must be stored verbatim",
            entries.any { it.content == "Trim test\n" })
        assertFalse("Original un-newlined content should be gone",
            entries.any { it.content == "Trim test" })
    }

    @Test
    fun testEditFiresChangeListener() {
        clearAllTablesForEdit()
        clipboardService?.addClip("Listener test")

        var listenerFired = false
        clipboardService?.setOnClipboardHistoryChange(
            ClipboardHistoryService.OnClipboardHistoryChange { listenerFired = true }
        )

        clipboardService?.editEntryContent(
            "Listener test", "Listener edited", ClipboardTab.HISTORY
        )
        InstrumentationRegistry.getInstrumentation().waitForIdleSync() // main-thread delivery

        assertTrue("Change listener should fire on successful edit", listenerFired)

        // Clean up listener
        clipboardService?.setOnClipboardHistoryChange(null)
    }

    @Test
    fun testEditDoesNotFireListenerOnNoOp() {
        clearAllTablesForEdit()
        clipboardService?.addClip("No-op listener")

        var listenerFired = false
        clipboardService?.setOnClipboardHistoryChange(
            ClipboardHistoryService.OnClipboardHistoryChange { listenerFired = true }
        )

        clipboardService?.editEntryContent(
            "No-op listener", "No-op listener", ClipboardTab.HISTORY
        )
        InstrumentationRegistry.getInstrumentation().waitForIdleSync() // main-thread delivery

        assertFalse("Listener should NOT fire on no-op", listenerFired)

        clipboardService?.setOnClipboardHistoryChange(null)
    }

    /**
     * Maintainer decision 2026-11-26: an inline History edit into another row's text merges into
     * that row (it was refused as DuplicateConflict). Pinned and To-dos still refuse.
     */
    @Test
    fun testEditDuplicateViaService() {
        clearAllTablesForEdit()
        clipboardService?.addClip("Entry X")
        clipboardService?.addClip("Entry Y")

        val result = clipboardService?.editEntryContent(
            "Entry X", "Entry Y", ClipboardTab.HISTORY
        )
        assertEquals(EditEntryResult.Success, result)
        val rows = ClipboardDatabase.getInstance(context).getActiveClipboardEntries().map { it.content }
        assertEquals("the edit merged into Entry Y", listOf("Entry Y"), rows)

        val db = ClipboardDatabase.getInstance(context)
        db.pinEntry("Pin X")
        db.pinEntry("Pin Y")
        assertEquals(
            EditEntryResult.DuplicateConflict,
            clipboardService?.editEntryContent("Pin X", "Pin Y", ClipboardTab.PINNED),
        )
    }

    @Test
    fun testEditCrossTabIndependence() {
        clearAllTablesForEdit()
        val content = "Cross-tab via service"
        clipboardService?.addClip(content)
        clipboardService?.pinEntry(content)
        clipboardService?.addToTodo(content)

        // Edit only the todo copy
        clipboardService?.editEntryContent(content, "Todo only edit", ClipboardTab.TODOS)

        // History and pinned should be unaffected
        val history = clipboardService?.clearExpiredAndGetHistory() ?: emptyList()
        val pinned = clipboardService?.getPinnedEntries() ?: emptyList()
        val db = ClipboardDatabase.getInstance(context)
        val todos = db.getTodoEntries()

        assertTrue(history.any { it.content == content })
        assertTrue(pinned.any { it.content == content })
        assertTrue(todos.any { it.content == "Todo only edit" })
        assertFalse(todos.any { it.content == content })
    }
}
