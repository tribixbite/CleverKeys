package tribixbite.cleverkeys

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.ceil

/**
 * Maintainer 2026-11-26, the inline clipboard editor on a URL that wraps mid-word: edit
 * `https://github.com/rustdesk/rustdesk-server` into `https://github.com/tribixbite/rustdesk-server`
 * (the first `rustdesk`, the org segment). Real layout, real taps (UiDevice), real History rows:
 *
 *  1. "tapping the end of a line puts the cursor BEFORE the last character of that line" —
 *     the platform never maps a tap to a soft-wrapped line's end offset (Layout clamps to the
 *     start of the last character); [ClipboardEditField] maps a tap past its midpoint there.
 *  2. Up / down (arrow keys, a vertical slider) moved by LOGICAL line: in a URL without line
 *     breaks, up went to the very start and down to the very end. They move one visual line,
 *     as in an app's field (Selection.moveUp/moveDown over the field's Layout).
 *  3. "the entry cant be saved - the checkmark does nothing" — the fork's URL was already a History
 *     row (device-confirmed, Note10+), the save was refused as a duplicate and the reason never
 *     reached the screen (the row re-bind hid it). A History edit into another row's text now
 *     merges into it (maintainer decision 2026-11-26); a refusal elsewhere (Pinned) shows why.
 *
 * The pane is sized so line 0 ends with the org segment (`https://github.com/rustdesk` |
 * `/rustdesk-server`), where the user taps to edit it, as on a ~360–412 dp phone pane: the field's
 * content is wider than that prefix and narrower than the prefix plus the next `/`. Minikin breaks
 * a URL before a single slash (WordBreaker's email/URL rules), and a field that broke anywhere
 * would overflow at that same `/`, so line 0 ends there either way, with a letter. Hosted in
 * [ClipboardEditTestActivity] (ScrollView → list, the production pane's structure).
 */
@RunWith(AndroidJUnit4::class)
class ClipboardSoftWrapEditTest {

    private lateinit var context: Context
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private val url = "https://github.com/rustdesk/rustdesk-server"
    private val edited = "https://github.com/tribixbite/rustdesk-server"
    private val org = url.indexOf("rustdesk")

    @Before
    fun setup() {
        context = instrumentation.targetContext
        TestConfigHelper.ensureConfigInitialized(context)
    }

    private fun setField(obj: Any, name: String, value: Any?) {
        val f = obj::class.java.getDeclaredField(name)
        f.isAccessible = true
        f.set(obj, value)
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> getField(obj: Any, name: String): T? {
        val f = obj::class.java.getDeclaredField(name)
        f.isAccessible = true
        return f.get(obj) as? T
    }

    private class Hosted(
        val scenario: ActivityScenario<ClipboardEditTestActivity>,
        val chv: ClipboardHistoryView,
        val pane: ScrollView,
    )

    private fun settle() {
        instrumentation.waitForIdleSync()
        Thread.sleep(300)
        instrumentation.waitForIdleSync()
    }

    /** The list in a [PANE_HEIGHT_PX] ScrollView showing [entries] on History, editing row 0. */
    private fun hostEditing(entries: List<ClipboardEntry>, tab: ClipboardTab = ClipboardTab.HISTORY): Hosted {
        val scenario = ActivityScenario.launch(ClipboardEditTestActivity::class.java)
        lateinit var chv: ClipboardHistoryView
        lateinit var pane: ScrollView
        scenario.onActivity { activity ->
            val themed = ContextThemeWrapper(activity, R.style.Dark)
            chv = ClipboardHistoryView(themed, null)
            setField(chv, "currentTab", tab)
            pane = ScrollView(themed)
            pane.addView(chv, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            activity.container.addView(pane, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, PANE_HEIGHT_PX))
        }
        settle()  // the view's own load replaces the rows on attach; show the test rows after it
        instrumentation.runOnMainSync {
            setField(chv, "paginatedHistory", entries)
            getField<BaseAdapter>(chv, "clipboardAdapter")!!.notifyDataSetChanged()
        }
        settle()
        instrumentation.runOnMainSync { chv.edit_entry(0) }
        settle()
        return Hosted(scenario, chv, pane)
    }

    private fun editField(chv: ClipboardHistoryView): EditText {
        val getter = ClipboardHistoryView::class.java.getDeclaredMethod("getActiveEditingEditText")
        getter.isAccessible = true
        return getter.invoke(chv) as EditText
    }

    /**
     * Narrow the pane until the field's line 0 is `https://github.com/rustdesk`: content width
     * between the widths of that prefix and of the prefix plus the `/` after it. Returns the field.
     */
    private fun wrapAfterTheOrg(hosted: Hosted): EditText {
        var delta = 0
        var target = 0
        instrumentation.runOnMainSync {
            val et = editField(hosted.chv)
            val content = et.width - et.totalPaddingLeft - et.totalPaddingRight
            delta = hosted.pane.width - content
            val shorter = et.paint.measureText(url, 0, org + "rustdesk".length)
            val longer = et.paint.measureText(url, 0, org + "rustdesk".length + 1)
            target = ceil((shorter + longer) / 2f).toInt()
            hosted.pane.layoutParams = hosted.pane.layoutParams.apply { width = target + delta }
        }
        settle()
        lateinit var et: EditText
        instrumentation.runOnMainSync { et = editField(hosted.chv) }
        val layout = et.layout
        assertNotNull("the field is laid out", layout)
        assertTrue("precondition: the URL wraps (${layout.lineCount} lines)", layout.lineCount >= 2)
        val end = layout.getLineEnd(0)
        assertEquals(
            "precondition: line 0 ends with the org segment, got \"${url.substring(0, end)}\"",
            org + "rustdesk".length, end,
        )
        return et
    }

    /** A real touch at the field's local content position ([x], line [line]'s middle). */
    private fun tapInField(et: EditText, x: Float, line: Int) {
        var sx = 0
        var sy = 0
        instrumentation.runOnMainSync {
            val loc = IntArray(2).also { et.getLocationOnScreen(it) }
            val layout = et.layout
            sx = (loc[0] + et.totalPaddingLeft - et.scrollX + x).toInt()
            sy = loc[1] + et.totalPaddingTop - et.scrollY + (layout.getLineTop(line) + layout.getLineBottom(line)) / 2
        }
        assertTrue(UiDevice.getInstance(instrumentation).click(sx, sy))
        settle()
        Thread.sleep(400)  // past the double-tap timeout, so a later tap is not a double tap
    }

    private fun tapCentreOf(id: Int, hosted: Hosted) {
        var x = 0
        var y = 0
        instrumentation.runOnMainSync {
            val button = hosted.chv.getChildAt(0).findViewById<View>(id)
            assertTrue("precondition: ${context.resources.getResourceEntryName(id)} is shown", button.isShown)
            val loc = IntArray(2).also { button.getLocationOnScreen(it) }
            x = loc[0] + button.width / 2
            y = loc[1] + button.height / 2
        }
        assertTrue(UiDevice.getInstance(instrumentation).click(x, y))
        settle()
    }

    @Test
    fun aTapAtTheEndOfAWrappedLinePutsTheCaretAfterItsLastCharacter() {
        val hosted = hostEditing(listOf(ClipboardEntry(content = url, timestamp = 1_700_000_000_000L)))
        try {
            val et = wrapAfterTheOrg(hosted)
            val layout = et.layout
            val lineEnd = layout.getLineEnd(0)

            // Just inside the visible end of line 0: on the last glyph's trailing half.
            tapInField(et, layout.getLineRight(0) - 2f, 0)

            var caret = -1
            instrumentation.runOnMainSync { caret = et.selectionStart }
            assertEquals(
                "a tap at the end of \"${url.substring(0, lineEnd)}\" goes after its last character",
                lineEnd, caret,
            )
            // And typing there edits after that character: Backspace removes the tapped one.
            instrumentation.runOnMainSync { hosted.chv.backspaceEditText() }
            assertEquals(url.removeRange(lineEnd - 1, lineEnd), et.text.toString())
        } finally {
            hosted.scenario.close()
        }
    }

    @Test
    fun aTapInsideAWrappedLineStillLandsWhereTapped() {
        val hosted = hostEditing(listOf(ClipboardEntry(content = url, timestamp = 1_700_000_000_000L)))
        try {
            val et = wrapAfterTheOrg(hosted)
            val layout = et.layout
            // Between the 2nd and 3rd character of "github" on line 0.
            val target = url.indexOf("github") + 2
            val x = (layout.getPrimaryHorizontal(target) + layout.getPrimaryHorizontal(target - 1)) / 2f + 1f

            tapInField(et, x, 0)

            var caret = -1
            instrumentation.runOnMainSync { caret = et.selectionStart }
            assertEquals(target, caret)
        } finally {
            hosted.scenario.close()
        }
    }

    /** Screen position of the field's local content point ([x], [yInLayout]). */
    private fun screenOf(et: EditText, x: Float, yInLayout: Float): Pair<Int, Int> {
        var sx = 0
        var sy = 0
        instrumentation.runOnMainSync {
            val loc = IntArray(2).also { et.getLocationOnScreen(it) }
            sx = (loc[0] + et.totalPaddingLeft - et.scrollX + x).toInt()
            sy = (loc[1] + et.totalPaddingTop - et.scrollY + yInLayout).toInt()
        }
        return sx to sy
    }

    /**
     * Maintainer 2026-12-01: "select text by tapping to activate text selection then swiping
     * straight across … misses the last character for lines that wrap". Long press a word on
     * line 0 (the selection handles come up), then swipe the END handle along the line past its
     * end. The handle moves character by character once inside the wrapped word and the platform
     * clamps it before the line's last character; [ClipboardEditField] moves it to the line end.
     */
    @Test
    fun theEndHandleSwipedAlongAWrappedLineSelectsItsLastCharacter() {
        val hosted = hostEditing(listOf(ClipboardEntry(content = url, timestamp = 1_700_000_000_000L)))
        try {
            val et = wrapAfterTheOrg(hosted)
            val layout = et.layout
            val lineEnd = layout.getLineEnd(0)
            val inGithub = url.indexOf("github") + 2
            val midY = (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f
            val (px, py) = screenOf(et, layout.getPrimaryHorizontal(inGithub), midY)
            val device = UiDevice.getInstance(instrumentation)
            assertTrue("long press", device.swipe(px, py, px, py, 120))
            settle()
            var selEnd = -1
            var selStart = -1
            instrumentation.runOnMainSync { selStart = et.selectionStart; selEnd = et.selectionEnd }
            assertTrue("precondition: the long press selected a word ($selStart..$selEnd)", selEnd > selStart)
            assertTrue("precondition: the selection ends on line 0", selEnd < lineEnd)

            // The end handle hangs below the line at the selection's end; grab its middle.
            val handleY = layout.getLineBottom(0) + 12f * et.resources.displayMetrics.density
            val (hx, hy) = screenOf(et, layout.getPrimaryHorizontal(selEnd) + 2f, handleY)
            val (ex, _) = screenOf(et, layout.getLineRight(0) + 16f, handleY)
            assertTrue("handle swipe", device.swipe(hx, hy, ex, hy, 80))
            settle()

            instrumentation.runOnMainSync { selStart = et.selectionStart; selEnd = et.selectionEnd }
            assertEquals(
                "the selection ends after line 0's last character: \"${url.substring(selStart.coerceAtLeast(0), selEnd.coerceAtLeast(0))}\"",
                lineEnd, selEnd,
            )
        } finally {
            hosted.scenario.close()
        }
    }

    /**
     * The START handle needs no correction (reviewed 2026-12-01, `SoftWrapTap.endMovedAlone`): the
     * offset after a wrapped line's last character is the next line's first, and the platform
     * reaches it when the handle is dropped at that line's start. Long press `server` on line 1,
     * swipe the start handle to line 1's left edge: the selection begins exactly at line 0's end
     * and leaves out its last character, and [ClipboardEditField] does not move either end.
     */
    @Test
    fun theStartHandleDroppedAtTheNextLinesStartBeginsAfterTheWrappedLinesLastCharacter() {
        val hosted = hostEditing(listOf(ClipboardEntry(content = url, timestamp = 1_700_000_000_000L)))
        try {
            val et = wrapAfterTheOrg(hosted)
            val layout = et.layout
            val lineEnd = layout.getLineEnd(0)
            val inServer = url.indexOf("server") + 3
            val midY = (layout.getLineTop(1) + layout.getLineBottom(1)) / 2f
            val (px, py) = screenOf(et, layout.getPrimaryHorizontal(inServer), midY)
            val device = UiDevice.getInstance(instrumentation)
            assertTrue("long press", device.swipe(px, py, px, py, 120))
            settle()
            var selEnd = -1
            var selStart = -1
            instrumentation.runOnMainSync { selStart = et.selectionStart; selEnd = et.selectionEnd }
            assertTrue("precondition: the long press selected a word ($selStart..$selEnd)", selEnd > selStart)
            assertTrue("precondition: the selection starts on line 1, after its first character", selStart > lineEnd)
            val endBefore = selEnd

            // The start handle hangs below the line, left of the selection's start; grab it there.
            val handleY = layout.getLineBottom(1) + 12f * et.resources.displayMetrics.density
            val (hx, hy) = screenOf(et, layout.getPrimaryHorizontal(selStart) - 2f, handleY)
            val (ex, _) = screenOf(et, 0f, handleY)
            assertTrue("handle swipe", device.swipe(hx, hy, (ex - 2).coerceAtLeast(0), hy, 80))
            settle()

            instrumentation.runOnMainSync { selStart = et.selectionStart; selEnd = et.selectionEnd }
            assertEquals(
                "the selection begins at line 1's start, which is line 0's end: \"${url.substring(selStart.coerceAtLeast(0), selEnd.coerceAtLeast(0))}\"",
                lineEnd, selStart,
            )
            assertEquals("the end the start handle did not touch stays", endBefore, selEnd)
        } finally {
            hosted.scenario.close()
        }
    }

    /** The same for the caret itself dragged along the text (no handles): it ends at the line end. */
    @Test
    fun theCaretDraggedToTheEndOfAWrappedLineGoesAfterItsLastCharacter() {
        val hosted = hostEditing(listOf(ClipboardEntry(content = url, timestamp = 1_700_000_000_000L)))
        try {
            val et = wrapAfterTheOrg(hosted)
            val layout = et.layout
            val lineEnd = layout.getLineEnd(0)
            val inGithub = url.indexOf("github") + 2
            val x = layout.getPrimaryHorizontal(inGithub)
            tapInField(et, x, 0)
            val midY = (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f
            val (sx, sy) = screenOf(et, x, midY)
            val (ex, _) = screenOf(et, layout.getLineRight(0) + 16f, midY)
            assertTrue("caret drag", UiDevice.getInstance(instrumentation).swipe(sx, sy, ex, sy, 60))
            settle()
            var caret = -1
            var anchor = -1
            instrumentation.runOnMainSync { anchor = et.selectionStart; caret = et.selectionEnd }
            assertEquals("a drag moves the caret, it does not select", anchor, caret)
            assertEquals("the caret dragged past line 0's end lands after its last character", lineEnd, caret)
        } finally {
            hosted.scenario.close()
        }
    }

    @Test
    fun upAndDownMoveOneVisualLine() {
        val hosted = hostEditing(listOf(ClipboardEntry(content = url, timestamp = 1_700_000_000_000L)))
        try {
            val et = wrapAfterTheOrg(hosted)
            val layout = et.layout
            val onLine1 = layout.getLineStart(1) + 3
            instrumentation.runOnMainSync { et.setSelection(onLine1) }

            instrumentation.runOnMainSync { hosted.chv.dispatchKeyToEditText(KeyEvent.KEYCODE_DPAD_UP) }
            var caret = -1
            instrumentation.runOnMainSync { caret = et.selectionStart }
            assertEquals("up lands on line 0, not at the text's start", 0, layout.getLineForOffset(caret))
            assertNotEquals("up from the 4th character of line 1 is not offset 0", 0, caret)

            instrumentation.runOnMainSync { hosted.chv.dispatchKeyToEditText(KeyEvent.KEYCODE_DPAD_DOWN) }
            instrumentation.runOnMainSync { caret = et.selectionStart }
            assertEquals("down returns to line 1, not the text's end", onLine1, caret)
        } finally {
            hosted.scenario.close()
        }
    }

    @Test
    fun aRealTapOnSaveAfterEditingMidUrlSavesTheEdit() {
        val history = requireNotNull(ClipboardHistoryService.get_service(context)) { "no clipboard service" }
        instrumentation.runOnMainSync {
            history.removeHistoryEntry(edited)
            history.addClip(url)
        }
        val stamp = requireNotNull(history.historyEntryTimestamp(url)) { "the URL row was not stored" }
        val hosted = hostEditing(listOf(ClipboardEntry(content = url, timestamp = stamp)))
        try {
            val et = wrapAfterTheOrg(hosted)
            // A real tap puts the caret on line 1 (mid-URL), then the org segment is replaced.
            tapInField(et, et.layout.getPrimaryHorizontal(et.layout.getLineStart(1) + 2), 1)
            instrumentation.runOnMainSync { hosted.chv.replaceEditRange(org, org + "rustdesk".length, "tribixbite") }
            assertEquals(edited, et.text.toString())

            tapCentreOf(R.id.clipboard_entry_save, hosted)

            var editing = true
            instrumentation.runOnMainSync { editing = hosted.chv.isEditing() }
            assertFalse("a tap on Save with the caret mid-URL saves and leaves edit mode", editing)
            assertNotNull("the History row now holds the edit", history.historyEntryTimestamp(edited))
        } finally {
            hosted.scenario.close()
            instrumentation.runOnMainSync {
                history.removeHistoryEntry(url)
                history.removeHistoryEntry(edited)
            }
        }
    }

    @Test
    fun aRealTapOnSaveIntoAnExistingHistoryRowMergesIntoIt() {
        val history = requireNotNull(ClipboardHistoryService.get_service(context)) { "no clipboard service" }
        instrumentation.runOnMainSync {
            history.addClip(edited)  // the fork's URL is already a History row
            history.addClip(url)
        }
        val stamp = requireNotNull(history.historyEntryTimestamp(url)) { "the URL row was not stored" }
        val hosted = hostEditing(listOf(ClipboardEntry(content = url, timestamp = stamp)))
        try {
            wrapAfterTheOrg(hosted)
            instrumentation.runOnMainSync { hosted.chv.replaceEditRange(org, org + "rustdesk".length, "tribixbite") }

            tapCentreOf(R.id.clipboard_entry_save, hosted)

            var editing = true
            instrumentation.runOnMainSync { editing = hosted.chv.isEditing() }
            assertFalse("the checkmark saves: the edit merges into the fork's row", editing)
            assertTrue("the edited row is gone", history.historyEntryTimestamp(url) == null)
            assertTrue("the fork's row moved to the top", (history.historyEntryTimestamp(edited) ?: 0L) > stamp)
        } finally {
            hosted.scenario.close()
            instrumentation.runOnMainSync {
                history.removeHistoryEntry(url)
                history.removeHistoryEntry(edited)
            }
        }
    }

    @Test
    fun aRealTapOnSaveThatPinnedRefusesShowsWhy() {
        val db = ClipboardDatabase.getInstance(context)
        instrumentation.runOnMainSync {
            db.pinEntry(edited)  // the fork's URL is already a pinned row
            db.pinEntry(url)
        }
        val hosted = hostEditing(listOf(ClipboardEntry(content = url, timestamp = 1_700_000_000_000L)), ClipboardTab.PINNED)
        try {
            wrapAfterTheOrg(hosted)
            instrumentation.runOnMainSync { hosted.chv.replaceEditRange(org, org + "rustdesk".length, "tribixbite") }

            tapCentreOf(R.id.clipboard_entry_save, hosted)

            var editing = false
            var shown = false
            var message = ""
            instrumentation.runOnMainSync {
                editing = hosted.chv.isEditing()
                val error = hosted.chv.getChildAt(0).findViewById<TextView>(R.id.clipboard_entry_edit_error)
                shown = error.isShown
                message = error.text.toString()
            }
            assertTrue("Pinned rows are curated copies: a duplicate is refused and the edit stays open", editing)
            assertTrue("the checkmark must not look dead: the reason is on screen", shown)
            assertEquals(context.getString(R.string.clipboard_edit_duplicate), message)
        } finally {
            hosted.scenario.close()
            instrumentation.runOnMainSync {
                db.unpinEntry(url)
                db.unpinEntry(edited)
            }
        }
    }

    private companion object {
        /** A phone pane above the keyboard. */
        const val PANE_HEIGHT_PX = 500
    }
}
