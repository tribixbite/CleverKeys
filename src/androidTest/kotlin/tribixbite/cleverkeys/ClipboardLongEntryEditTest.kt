package tribixbite.cleverkeys

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ScrollView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Maintainer soak bug 2026-10-25 (memory/todo.md item 8 b): editing a LONG clipboard entry
 * (seen on the To-do tab; History and Pinned share the same editor) looked broken — "no text
 * inserts". Reproduced on Saga 202 (release of 2026-10-21):
 *
 *  1. The editor row grows with its text (maxLines 50) inside the pane's ScrollView, but the
 *     edit field was never focused, so TextView never brought the caret into view. Once the
 *     entry is taller than the pane's visible list (about 7 lines on a portrait Saga, 2–3 in
 *     the ~120dp landscape pane) the caret starts at the end, below the viewport, and every
 *     typed character lands there unseen.
 *  2. Tapping the text to move the caret hid the keyboard and discarded the edit when the tap
 *     hit a word the spell checker had underlined: `inputType="none"` in XML is the "unset"
 *     value, so the EditText stayed TYPE_CLASS_TEXT with suggestions, and the spell checker's
 *     SuggestionsPopupWindow is focusable — it took window focus from the app, which then
 *     hid the keyboard (ImeTracker ORIGIN_CLIENT_HIDE_SOFT_INPUT, the same mechanism as the
 *     IME dialogs in [ImeDialogWindowPolicy]). Long entries carry many flagged words.
 *
 * Hosted in [ClipboardEditTestActivity] with a fixed-height ScrollView around the list, the
 * production pane's structure (ScrollView → ClipboardHistoryView).
 */
@RunWith(AndroidJUnit4::class)
class ClipboardLongEntryEditTest {

    private lateinit var context: Context

    /** Twice the line count that fills [PANE_HEIGHT_PX], so the end starts off screen. */
    private val longEntry = (1..40).joinToString("\n") { "line $it of a long to-do entry" }

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        TestConfigHelper.ensureConfigInitialized(context)
        clearTables()
    }

    @After
    fun teardown() = clearTables()

    /** The hosted view's attach-time load reads the REAL tables, so each test starts empty. */
    private fun clearTables() {
        val db = ClipboardDatabase.getInstance(context).writableDatabase
        db.delete("clipboard_entries", null, null)
        db.delete("pinned_entries", null, null)
        db.delete("todo_entries", null, null)
    }

    private fun setField(obj: Any, fieldName: String, value: Any?) {
        val field = obj::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        field.set(obj, value)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> getField(obj: Any, fieldName: String): T? {
        val field = obj::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        return field.get(obj) as? T
    }

    private class Hosted(
        val scenario: ActivityScenario<ClipboardEditTestActivity>,
        val chv: ClipboardHistoryView,
        val pane: ScrollView,
    )

    /** The list inside a [PANE_HEIGHT_PX] ScrollView, showing [entries] on [tab]. */
    private fun host(entries: List<ClipboardEntry>, tab: ClipboardTab): Hosted {
        val instr = InstrumentationRegistry.getInstrumentation()
        val scenario = ActivityScenario.launch(ClipboardEditTestActivity::class.java)
        lateinit var chv: ClipboardHistoryView
        lateinit var pane: ScrollView
        scenario.onActivity { activity ->
            val themed = ContextThemeWrapper(activity, R.style.Dark)
            chv = ClipboardHistoryView(themed, null)
            setField(chv, "currentTab", tab)
            setField(chv, "paginatedHistory", entries)
            pane = ScrollView(themed)
            pane.addView(chv, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            activity.container.addView(pane, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, PANE_HEIGHT_PX
            ))
        }
        // Attaching starts the view's own async load of the real (cleared) tables, which
        // replaces the rows; let it finish, then show the test rows.
        settle()
        instr.runOnMainSync {
            setField(chv, "paginatedHistory", entries)
            getField<BaseAdapter>(chv, "clipboardAdapter")!!.notifyDataSetChanged()
        }
        instr.waitForIdleSync()
        return Hosted(scenario, chv, pane)
    }

    /** The visible edit field (the view's own scrap-safe lookup). */
    private fun editField(chv: ClipboardHistoryView): EditText {
        val getter = ClipboardHistoryView::class.java.getDeclaredMethod("getActiveEditingEditText")
        getter.isAccessible = true
        return getter.invoke(chv) as EditText
    }

    /** Lets layout, the pre-draw caret scroll and any posted work run. */
    private fun settle() {
        val instr = InstrumentationRegistry.getInstrumentation()
        instr.waitForIdleSync()
        Thread.sleep(300)
        instr.waitForIdleSync()
    }

    /** A view's top and bottom in window coordinates. */
    private fun windowSpan(v: android.view.View): IntRange {
        val loc = IntArray(2).also { v.getLocationInWindow(it) }
        return loc[1]..(loc[1] + v.height)
    }

    /**
     * True when the caret's whole line lies inside the field's own text viewport (the field
     * scrolls its text, 1a2060bc2) AND inside the pane's visible viewport.
     */
    private fun caretLineVisible(et: EditText, pane: ScrollView): Boolean {
        val layout = et.layout ?: return false
        val line = layout.getLineForOffset(et.selectionEnd.coerceAtLeast(0))
        val field = windowSpan(et)
        val paneSpan = windowSpan(pane)
        val textTop = field.first + et.totalPaddingTop
        val textBottom = field.last - et.totalPaddingBottom
        val top = textTop - et.scrollY + layout.getLineTop(line)
        val bottom = textTop - et.scrollY + layout.getLineBottom(line)
        return top >= textTop && bottom <= textBottom && top >= paneSpan.first && bottom <= paneSpan.last
    }

    /** True when the row's [id] button is shown and lies wholly inside the pane's viewport. */
    private fun buttonInPane(chv: ClipboardHistoryView, id: Int, pane: ScrollView): Boolean {
        val button = chv.getChildAt(0)?.findViewById<android.view.View>(id) ?: return false
        if (!button.isShown) return false
        val b = windowSpan(button)
        val p = windowSpan(pane)
        return b.first >= p.first && b.last <= p.last
    }

    /** The checks after each keystroke: ✓ / ✕ in the pane, the caret line in field and pane, focus. */
    private fun assertEditorUsable(hosted: Hosted, et: EditText, step: String) {
        val instr = InstrumentationRegistry.getInstrumentation()
        var saveShown = false
        var cancelShown = false
        var caretShown = false
        instr.runOnMainSync {
            saveShown = buttonInPane(hosted.chv, R.id.clipboard_entry_save, hosted.pane)
            cancelShown = buttonInPane(hosted.chv, R.id.clipboard_entry_cancel, hosted.pane)
            caretShown = caretLineVisible(et, hosted.pane)
        }
        assertTrue("$step: ✓ (save) lies within the pane", saveShown)
        assertTrue("$step: ✕ (cancel) lies within the pane", cancelShown)
        assertTrue("$step: the caret line (where the typed text went) is visible in the field and the pane", caretShown)
        assertTrue("$step: the editor holds focus, so its caret is drawn", et.isFocused)
    }

    /**
     * The editor of an entry taller than the pane (1a2060bc2, Note10+ r33): the FIELD is capped to
     * the pane and scrolls its own text, so the row's ✓ / ✕ stay reachable; the caret line follows
     * typing inside the field. Until r34 this asserted the opposite precondition (the editor row
     * taller than the pane), which the cap removed on purpose.
     */
    private fun assertCaretFollowsTyping(tab: ClipboardTab, status: String?) {
        val entry = ClipboardEntry(content = longEntry, timestamp = 1_700_000_000_000L, todoStatus = status)
        val hosted = host(listOf(entry), tab)
        val instr = InstrumentationRegistry.getInstrumentation()
        try {
            instr.runOnMainSync { hosted.chv.edit_entry(0) }
            settle()
            lateinit var et: EditText
            instr.runOnMainSync { et = editField(hosted.chv) }
            var contentHeight = 0
            var textViewport = 0
            instr.runOnMainSync {
                contentHeight = et.layout.height
                textViewport = et.height - et.totalPaddingTop - et.totalPaddingBottom
            }
            assertTrue(
                "precondition: the entry's text ($contentHeight px) is taller than the field ($textViewport px), so the field scrolls",
                contentHeight > textViewport
            )
            assertTrue("the field is capped to the pane", et.height <= hosted.pane.height)

            // Typing at the end, where the caret starts.
            instr.runOnMainSync { hosted.chv.insertEditText("Z") }
            settle()
            assertEquals("typed text lands at the end, where the caret starts", longEntry + "Z", et.text.toString())
            assertEditorUsable(hosted, et, "typing at the end")

            // Typing in the middle: the caret moves up into text the field has scrolled past.
            val middle = longEntry.indexOf("line 20 ")
            instr.runOnMainSync { et.setSelection(middle) }
            settle()
            instr.runOnMainSync { hosted.chv.insertEditText("M") }
            settle()
            assertEquals(
                "typed text lands at the moved caret",
                longEntry.substring(0, middle) + "M" + longEntry.substring(middle) + "Z",
                et.text.toString()
            )
            assertEquals("the caret follows the typed character", middle + 1, et.selectionEnd)
            assertEditorUsable(hosted, et, "typing in the middle")
        } finally {
            hosted.scenario.close()
        }
    }

    @Test
    fun typingIntoALongTodoEntryKeepsTheCaretOnScreen() =
        assertCaretFollowsTyping(ClipboardTab.TODOS, TodoEntry.STATUS_ACTIVE)

    @Test
    fun typingIntoALongHistoryEntryKeepsTheCaretOnScreen() =
        assertCaretFollowsTyping(ClipboardTab.HISTORY, null)

    @Test
    fun theEditorRunsNoSpellCheckWhoseFocusablePopupWouldHideTheKeyboard() {
        val entry = ClipboardEntry(content = longEntry, timestamp = 1_700_000_000_000L)
        val hosted = host(listOf(entry), ClipboardTab.PINNED)
        val instr = InstrumentationRegistry.getInstrumentation()
        try {
            instr.runOnMainSync { hosted.chv.edit_entry(0) }
            settle()
            instr.runOnMainSync {
                val et = editField(hosted.chv)
                // isSuggestionsEnabled gates the SpellChecker and its focusable SuggestionsPopupWindow.
                assertFalse("no spell checker / suggestion popup on the IME's own editor", et.isSuggestionsEnabled)
                // The keyboard IS the input method here; never ask the platform to show one.
                assertFalse(et.showSoftInputOnFocus)
            }
        } finally {
            hosted.scenario.close()
        }
    }

    /**
     * Saga 2026-10-26 (release 5eefd162): in edit mode the trash button did nothing — five taps,
     * the row stayed in edit mode — while save and cancel in the row above responded. Taps here
     * are REAL touches at the button's screen centre (UiDevice), not performClick, so the whole
     * dispatch path (pane ScrollView → list → row → button column) is exercised.
     */
    private fun tapCentreOf(id: Int, hosted: Hosted) {
        val instr = InstrumentationRegistry.getInstrumentation()
        var x = 0
        var y = 0
        instr.runOnMainSync {
            val row = hosted.chv.getChildAt(0)
            val button = row.findViewById<android.view.View>(id)
            assertTrue("precondition: button ${context.resources.getResourceEntryName(id)} is shown", button.isShown)
            val loc = IntArray(2).also { button.getLocationOnScreen(it) }
            x = loc[0] + button.width / 2
            y = loc[1] + button.height / 2
        }
        val device = UiDevice.getInstance(instr)
        // UiDevice.click is false only for a point off the display: say where it was.
        assertTrue(
            "tap at ($x, $y) is on the display (${device.displayWidth}x${device.displayHeight}, rotation ${device.displayRotation})",
            device.click(x, y),
        )
        settle()
    }

    /**
     * Edit the stored History row [content], tap button [id] in the editor, and require edit
     * mode to end; [deletes] says whether the row must then be gone from the database (the
     * trash button) or still there (cancel). The row comes from the real service, so it carries
     * the row id the editor's delete looks the edited row up by.
     */
    private fun assertEditButtonEndsEditMode(id: Int, content: String, deletes: Boolean) {
        val db = ClipboardDatabase.getInstance(context)
        assertTrue(db.addClipboardEntry(content, System.currentTimeMillis() + 3_600_000L))
        val entry = requireNotNull(
            ClipboardHistoryService.get_service(context)!!.clearExpiredAndGetHistory().singleOrNull { it.content == content }
        ) { "the stored row must load" }
        val hosted = host(listOf(entry), ClipboardTab.HISTORY)
        val instr = InstrumentationRegistry.getInstrumentation()
        try {
            instr.runOnMainSync { hosted.chv.edit_entry(0) }
            settle()
            var editing = false
            instr.runOnMainSync { editing = hosted.chv.isEditing() }
            assertTrue("precondition: edit mode", editing)
            tapCentreOf(id, hosted)
            instr.runOnMainSync { editing = hosted.chv.isEditing() }
            assertFalse("a tap on ${context.resources.getResourceEntryName(id)} must leave edit mode", editing)
            val stored = db.getActiveClipboardEntries().any { it.content == content }
            if (deletes) assertFalse("the trash button must delete the edited row", stored)
            else assertTrue("cancel must keep the row", stored)
        } finally {
            hosted.scenario.close()
        }
    }

    @Test
    fun aTapOnCancelLeavesEditMode() =
        assertEditButtonEndsEditMode(R.id.clipboard_entry_cancel, "short entry", deletes = false)

    @Test
    fun aTapOnDeleteInTheEditorReachesTheButtonForAShortEntry() =
        assertEditButtonEndsEditMode(R.id.clipboard_entry_delete, "short entry", deletes = true)

    @Test
    fun aTapOnDeleteInTheEditorReachesTheButtonForALongEntry() =
        assertEditButtonEndsEditMode(R.id.clipboard_entry_delete, longEntry, deletes = true)

    /**
     * CI 2026-12-04 (run 47429130978): deleting the only row from the editor crashed the main
     * thread in `ClipboardEntriesAdapter.getItemId` — a `ListView.FocusSelector` posted by an
     * earlier layout ran `setSelectionFromTop(0, …)` after the rows were emptied but before the
     * relayout, and the adapter indexed an empty list. This makes that exact framework call
     * deterministically: rows emptied and announced, then the stale position, no layout between.
     */
    @Test
    fun aStaleListPositionAfterTheLastRowIsDeletedDoesNotCrash() {
        val hosted = host(listOf(ClipboardEntry(content = "only row", timestamp = 1L, rowId = 7)), ClipboardTab.PINNED)
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                setField(hosted.chv, "paginatedHistory", emptyList<ClipboardEntry>())
                getField<BaseAdapter>(hosted.chv, "clipboardAdapter")!!.notifyDataSetChanged()
                // What ListView.FocusSelector.run does with the position it remembered.
                hosted.chv.setSelectionFromTop(0, 0)
                assertEquals(
                    "an out-of-range position has no row id",
                    android.widget.AdapterView.INVALID_ROW_ID,
                    hosted.chv.adapter.getItemId(0)
                )
            }
        } finally {
            hosted.scenario.close()
        }
    }

    /**
     * Persistent edits (maintainer 2026-11-29): an edit suspended when the pane went away
     * (rotation and theme rebuilds recreate the view) comes back in a NEW view with its text,
     * its selection range and focus, so typing goes into the field again. The pure/mock tiers
     * cover the state (ClipboardEditDraftViewTest); this checks the real widget: the one-shot
     * selection lands on the attached field and the caret is drawn (focused).
     */
    @Test
    fun aSuspendedEditResumesInARecreatedViewWithItsSelectionAndFocus() {
        val entry = ClipboardEntry(content = "persistent draft entry", timestamp = 1_700_000_000_000L, rowId = 41)
        val instr = InstrumentationRegistry.getInstrumentation()
        lateinit var draft: tribixbite.cleverkeys.clipboard.ClipboardEditDraft
        val first = host(listOf(entry), ClipboardTab.PINNED)
        try {
            instr.runOnMainSync { first.chv.edit_entry(0) }
            settle()
            instr.runOnMainSync {
                first.chv.insertEditText("!")
                editField(first.chv).setSelection(2, 5)
            }
            settle()
            instr.runOnMainSync {
                draft = first.chv.suspendEdit()!!
                assertFalse("suspended: typing goes to the app", first.chv.isEditing())
            }
        } finally {
            first.scenario.close()
        }

        val second = host(emptyList(), ClipboardTab.PINNED)
        try {
            instr.runOnMainSync {
                // The production order (ClipboardManager.resetSearchOnShow): setTab first, which
                // starts the tab's load and marks the rows not ready, then resumeEdit, then the
                // rows land. Saga r33: without setTab the view's attach-time load of the empty
                // Pinned table had already finished, the draft resumed at once against no rows,
                // missed row 41 and ended (NPE on the absent edit field). The real load started
                // here reads the empty table; it is cancelled so that the rows below stand for it.
                second.chv.setTab(ClipboardTab.PINNED)
                getField<kotlinx.coroutines.Job>(second.chv, "loadJob")?.cancel()
                // A read that ends before the launching thread suspends lands inside setTab, too
                // early to cancel (API 35, run 52031423519): the empty table then counts as loaded
                // and the draft ends. In the app the read holds the draft's row; here it cannot.
                setField(second.chv, "dataReady", false)
                second.chv.resumeEdit(draft)
                assertFalse("the draft waits for the tab's rows", second.chv.isEditing())
                second.chv.acceptLoadedHistory(listOf(entry), ClipboardTab.PINNED)
            }
            settle()
            lateinit var et: EditText
            var editing = false
            instr.runOnMainSync {
                editing = second.chv.isEditing()
                et = editField(second.chv)
            }
            assertTrue("the recreated view is editing again", editing)
            assertEquals("persistent draft entry!", et.text.toString())
            assertEquals("selection start", 2, et.selectionStart)
            assertEquals("selection end", 5, et.selectionEnd)
            assertTrue("the field holds focus, so keys and the caret are live", et.isFocused)
            // Typing replaces the restored selection, as in any editor.
            instr.runOnMainSync { second.chv.insertEditText("Z") }
            settle()
            instr.runOnMainSync { assertEquals("peZstent draft entry!", et.text.toString()) }
        } finally {
            second.scenario.close()
        }
    }

    private companion object {
        /** A short pane, as on a phone with the keyboard below it (~7 editor lines). */
        const val PANE_HEIGHT_PX = 500
    }
}
