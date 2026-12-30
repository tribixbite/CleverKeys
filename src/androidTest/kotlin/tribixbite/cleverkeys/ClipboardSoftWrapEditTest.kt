package tribixbite.cleverkeys

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.text.Selection
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.textclassifier.TextClassifier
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
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.ceil
import kotlin.math.roundToInt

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

    /** `clipboard_history_enabled` as found, put back after the test (null: it was unset). */
    private var savedHistoryEnabled: Boolean? = null

    @Before
    fun setup() {
        context = instrumentation.targetContext
        TestConfigHelper.ensureConfigInitialized(context)
        // The real-tap Save cases store History rows through ClipboardHistoryService.addClip,
        // which drops every clip while history is off: set it explicitly instead of depending on
        // what an earlier test or the phone's owner left there (audit 2026-12-03 §3).
        val prefs = DirectBootAwarePreferences.get_shared_preferences(context)
        savedHistoryEnabled = if (prefs.contains(HISTORY_KEY)) prefs.getBoolean(HISTORY_KEY, true) else null
        @Suppress("ApplySharedPref")
        assertTrue(prefs.edit().putBoolean(HISTORY_KEY, true).commit())
    }

    @After
    fun restoreHistorySetting() {
        val edit = DirectBootAwarePreferences.get_shared_preferences(context).edit()
        savedHistoryEnabled.let { if (it == null) edit.remove(HISTORY_KEY) else edit.putBoolean(HISTORY_KEY, it) }
        @Suppress("ApplySharedPref")
        edit.commit()
    }

    /** [v] density-independent pixels in this device's pixels. */
    private fun dp(v: Float): Float = v * context.resources.displayMetrics.density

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
    ) {
        /** Touch-downs the host window has received ([ClipboardEditTestActivity.touchDowns]). */
        fun touchDowns(): Int {
            var n = 0
            scenario.onActivity { n = it.touchDowns }
            return n
        }
    }

    private fun settle() {
        instrumentation.waitForIdleSync()
        Thread.sleep(300)
        instrumentation.waitForIdleSync()
    }

    /**
     * Ends any injected touch stream the input dispatcher still holds open, so the next gesture
     * starts from "no pointer down". Saga (API 34) full run 2026-12-12: twice the dispatcher logged
     * "Conflicting pointer actions: Down received while already down or hovering" at the start of a
     * gesture that followed another injected gesture in the same test, then dropped every later
     * event ("the pointer is not down") and refused the injection; both tests passed alone. A
     * CANCEL with no pointer down is dropped harmlessly, so its result is ignored.
     */
    private fun resetTouchStream() {
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        cancel.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            instrumentation.uiAutomation.injectInputEvent(cancel, true)
        } finally {
            cancel.recycle()
        }
        instrumentation.waitForIdleSync()
    }

    /**
     * Runs one injected gesture from a clean touch stream; when the dispatcher refuses it, resets
     * and tries once more, logging the retry. Only injection is retried, never an assertion about
     * what the gesture did.
     */
    private fun gesture(label: String, inject: () -> Boolean) {
        resetTouchStream()
        if (inject()) return
        Log.w(TAG, "RETRY: the input dispatcher refused '$label'; touch stream reset, injecting again")
        resetTouchStream()
        assertTrue(label, inject())
    }

    /** The list in a [PANE_HEIGHT_DP] ScrollView showing [entries] on History, editing row 0. */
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
            activity.container.addView(pane, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, dp(PANE_HEIGHT_DP).roundToInt()))
        }
        settle()  // the view's own load replaces the rows on attach; show the test rows after it
        instrumentation.runOnMainSync {
            // On a slow emulator that load can outlast settle() and replace the rows below, and
            // the edit then has no field (API 35, scheduled run 52510595889, 2026-12-29).
            getField<kotlinx.coroutines.Job>(chv, "loadJob")?.cancel()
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
    private fun wrapAfterTheOrg(hosted: Hosted): EditText = wrapAfter(hosted, url, org + "rustdesk".length)

    /**
     * Narrow the pane until the field's line 0 is the first [chars] characters of [text] (the
     * row being edited): content width halfway between that prefix's width and the width of one
     * character more. Returns the field.
     */
    private fun wrapAfter(hosted: Hosted, text: String, chars: Int): EditText {
        var delta = 0
        var target = 0
        instrumentation.runOnMainSync {
            val et = editField(hosted.chv)
            val content = et.width - et.totalPaddingLeft - et.totalPaddingRight
            delta = hosted.pane.width - content
            val shorter = et.paint.measureText(text, 0, chars)
            val longer = et.paint.measureText(text, 0, chars + 1)
            target = ceil((shorter + longer) / 2f).toInt()
            hosted.pane.layoutParams = hosted.pane.layoutParams.apply { width = target + delta }
        }
        settle()
        lateinit var et: EditText
        instrumentation.runOnMainSync { et = editField(hosted.chv) }
        val layout = et.layout
        assertNotNull("the field is laid out", layout)
        assertTrue("precondition: the text wraps (${layout.lineCount} lines)", layout.lineCount >= 2)
        val end = layout.getLineEnd(0)
        assertEquals("precondition: line 0 is the first $chars characters, got \"${text.substring(0, end)}\"", chars, end)
        return et
    }

    /**
     * A real touch at the field's local content position ([x], line [line]'s middle), rounded to
     * the nearest screen pixel (truncating moved every tap up to a pixel left, which at mdpi is a
     * large share of a glyph). Fails, naming the window state, when the touch did not reach the
     * test window at all: a caret left where it was must not read as a wrong offset.
     */
    private fun tapInField(hosted: Hosted, et: EditText, x: Float, line: Int) {
        var sx = 0
        var sy = 0
        instrumentation.runOnMainSync {
            val loc = IntArray(2).also { et.getLocationOnScreen(it) }
            val layout = et.layout
            sx = (loc[0] + et.totalPaddingLeft - et.scrollX + x).roundToInt()
            sy = loc[1] + et.totalPaddingTop - et.scrollY + (layout.getLineTop(line) + layout.getLineBottom(line)) / 2
        }
        val downsBefore = hosted.touchDowns()
        gesture("tap at ($sx, $sy)") { UiDevice.getInstance(instrumentation).click(sx, sy) }
        settle()
        assertTrue(
            "the tap at ($sx, $sy) never reached the test window (touch-downs $downsBefore → ${hosted.touchDowns()})" +
                ImeTestSupport.diagnostics(),
            hosted.touchDowns() > downsBefore,
        )
        Thread.sleep(400)  // past the double-tap timeout, so a later tap is not a double tap
    }

    /**
     * An x on line 0's LAST glyph, [fraction] of the way across it (0 = its left edge). Placing
     * taps relative to the measured glyph keeps them on the same side of its midpoint on every
     * density, where a fixed 2 px inside the line end left a sub-pixel margin at mdpi (audit
     * 2026-12-03 §3: the CI "off by one").
     */
    private fun onLastGlyph(et: EditText, fraction: Float): Float {
        val layout = et.layout
        val right = layout.getLineRight(0)
        val left = layout.getPrimaryHorizontal(layout.getLineEnd(0) - 1)
        return left + fraction * (right - left)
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
        val device = UiDevice.getInstance(instrumentation)
        // UiDevice.click is false only for a point off the display: say where it was.
        assertTrue(
            "tap at ($x, $y) is on the display (${device.displayWidth}x${device.displayHeight}, rotation ${device.displayRotation})",
            device.click(x, y),
        )
        settle()
    }

    @Test
    fun aTapAtTheEndOfAWrappedLinePutsTheCaretAfterItsLastCharacter() {
        val hosted = hostEditing(listOf(ClipboardEntry(content = url, timestamp = 1_700_000_000_000L)))
        try {
            val et = wrapAfterTheOrg(hosted)
            val layout = et.layout
            val lineEnd = layout.getLineEnd(0)

            // On the last glyph's trailing half (three quarters across it).
            tapInField(hosted, et, onLastGlyph(et, 0.75f), 0)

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
            // Three quarters across the 2nd character: past its midpoint on any density (it was
            // the midpoint + 1 px, which a truncated screen coordinate could undo at mdpi).
            val glyphLeft = layout.getPrimaryHorizontal(target - 1)
            val x = glyphLeft + 0.75f * (layout.getPrimaryHorizontal(target) - glyphLeft)

            tapInField(hosted, et, x, 0)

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
            sx = (loc[0] + et.totalPaddingLeft - et.scrollX + x).roundToInt()
            sy = (loc[1] + et.totalPaddingTop - et.scrollY + yInLayout).roundToInt()
        }
        return sx to sy
    }

    /**
     * A long press on the word at [offset] of [line], as the user's: the word is selected and the
     * selection handles come up. Returns the selection.
     *
     * The phone's smart selection is switched off for this field first. On a device with a text
     * classifier (Saga, 2026-12-01: `AiAiTextClassifier … onSuggestSelection`) the long press grows
     * to the whole URL about two seconds later, on any EditText; the handle tests need a selection
     * that ends inside a line.
     */
    private fun longPressWord(et: EditText, offset: Int, line: Int): Pair<Int, Int> {
        instrumentation.runOnMainSync {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) et.setTextClassifier(TextClassifier.NO_OP)
        }
        val layout = et.layout
        val midY = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f
        val (px, py) = screenOf(et, layout.getPrimaryHorizontal(offset), midY)
        gesture("long press") { UiDevice.getInstance(instrumentation).swipe(px, py, px, py, 120) }
        settle()
        return selectionOf(et)
    }

    private fun selectionOf(et: EditText): Pair<Int, Int> {
        var start = -1
        var end = -1
        instrumentation.runOnMainSync { start = et.selectionStart; end = et.selectionEnd }
        return start to end
    }

    /** Where a finger grabs the selection or insertion handle that hangs below [line] at [offset]. */
    private fun handleBelow(et: EditText, offset: Int, line: Int, dx: Float): Pair<Int, Int> {
        val layout = et.layout
        val handleY = layout.getLineBottom(line) + dp(12f)
        return screenOf(et, layout.getPrimaryHorizontal(offset) + dx, handleY)
    }

    /** One finger held down across several moves: UiDevice.swipe lifts at the end of each. */
    private inner class Finger(var x: Int, val y: Int) {
        private val downTime = SystemClock.uptimeMillis()

        init {
            gesture("finger down") { inject(MotionEvent.ACTION_DOWN) }
            Thread.sleep(60)
        }

        private fun inject(action: Int): Boolean {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x.toFloat(), y.toFloat(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            return try {
                instrumentation.uiAutomation.injectInputEvent(event, true)
            } finally {
                event.recycle()
            }
        }

        private fun send(action: Int) = assertTrue("inject", inject(action))

        /** Slide to [toX] in [steps] moves a frame apart, then rest so posted work and a redraw run. */
        fun slideTo(toX: Int, steps: Int = 20) {
            val fromX = x
            for (i in 1..steps) {
                x = fromX + (toX - fromX) * i / steps
                send(MotionEvent.ACTION_MOVE)
                Thread.sleep(16)
            }
            Thread.sleep(300)
        }

        /**
         * Lifts the finger. Called from `finally`, so a refused UP is logged and the stream reset
         * instead of throwing: an assertion here would replace the failure that got us here.
         */
        fun lift() {
            if (!inject(MotionEvent.ACTION_UP)) {
                Log.w(TAG, "the input dispatcher refused the finger's UP; touch stream reset")
                resetTouchStream()
            }
            settle()
        }
    }

    /**
     * Maintainer 2026-12-01: "select text by tapping to activate text selection then swiping
     * straight across … misses the last character for lines that wrap". Long press a word on
     * line 0 (the selection handles come up), then swipe the END handle along the line past its
     * end. A handle that moves character by character is clamped by the platform before the
     * line's last character; [ClipboardEditField] moves the end to the line end.
     *
     * AOSP's handle moves character by character only while it is inside a word (after the user
     * shrank a selection into it); from a word boundary it expands by word and reaches this
     * line's end by itself, which would pass without the correction. So the selection's end is
     * first put inside the line's last word, `rus|tdesk`.
     */
    @Test
    fun theEndHandleSwipedAlongAWrappedLineSelectsItsLastCharacter() {
        val hosted = hostEditing(listOf(ClipboardEntry(content = url, timestamp = 1_700_000_000_000L)))
        try {
            val et = wrapAfterTheOrg(hosted)
            val layout = et.layout
            val lineEnd = layout.getLineEnd(0)
            val (pressedStart, pressedEnd) = longPressWord(et, url.indexOf("github") + 2, 0)
            assertTrue("precondition: the long press selected a word ($pressedStart..$pressedEnd)", pressedEnd > pressedStart)
            assertTrue("precondition: the selection ends on line 0 ($pressedStart..$pressedEnd, line end $lineEnd)", pressedEnd < lineEnd)
            val inLastWord = org + 3
            instrumentation.runOnMainSync { Selection.setSelection(et.text, pressedStart, inLastWord) }
            settle()

            val (hx, hy) = handleBelow(et, inLastWord, 0, dp(0.75f))
            val ex = hx + (layout.getLineRight(0) + dp(16f) - layout.getPrimaryHorizontal(inLastWord)).toInt()
            gesture("handle swipe") { UiDevice.getInstance(instrumentation).swipe(hx, hy, ex, hy, 80) }
            settle()

            val (selStart, selEnd) = selectionOf(et)
            assertEquals(
                "the selection ends after line 0's last character: $selStart..$selEnd \"${url.substring(selStart.coerceAtLeast(0), selEnd.coerceAtLeast(0))}\"",
                lineEnd, selEnd,
            )
            assertEquals("the start the end handle did not touch stays", pressedStart, selStart)
        } finally {
            hosted.scenario.close()
        }
    }

    /**
     * The end handle taken past a wrapped line's end and then back along the line WITHOUT lifting
     * must follow the finger. With the selection's end on the line end (also the next line's
     * first offset) the platform's handle believes it is on the next line, and a move back along
     * the line above is then "a move to another line", which snaps to a word end: in a token
     * that spans lines (a hash) the end jumped FORWARD to the token's end, lines below the finger
     * (reviewed against AOSP `Editor.SelectionHandleView.updatePosition`, 2026-12-01).
     * [ClipboardEditField] keeps the handle on the line it is dragged along.
     */
    @Test
    fun theEndHandleDraggedBackFromAWrappedLinesEndFollowsTheFinger() {
        val hosted = hostEditing(listOf(ClipboardEntry(content = HASH, timestamp = 1_700_000_000_000L)))
        try {
            val et = wrapAfter(hosted, HASH, HASH_LINE_CHARS)
            val layout = et.layout
            val lineEnd = layout.getLineEnd(0)
            val (pressedStart, pressedEnd) = longPressWord(et, 10, 0)
            assertTrue("precondition: the long press selected the token ($pressedStart..$pressedEnd)", pressedEnd > pressedStart)
            val selFrom = 5
            val endAt = lineEnd - 5
            instrumentation.runOnMainSync { Selection.setSelection(et.text, selFrom, endAt) }
            settle()

            val (hx, hy) = handleBelow(et, endAt, 0, dp(0.75f))
            val finger = Finger(hx, hy)
            try {
                finger.slideTo(hx + (layout.getLineRight(0) + dp(16f) - layout.getPrimaryHorizontal(endAt)).toInt())
                assertEquals("past the line's end, the selection ends after its last character", selFrom to lineEnd, selectionOf(et))

                val back = lineEnd - 3
                finger.slideTo(hx + (layout.getPrimaryHorizontal(back) - layout.getPrimaryHorizontal(endAt)).roundToInt())
                assertEquals("three characters back along the line, the end follows the finger", selFrom to back, selectionOf(et))

                finger.slideTo(hx + (layout.getLineRight(0) + dp(16f) - layout.getPrimaryHorizontal(endAt)).toInt())
                assertEquals("and to the line's end again", selFrom to lineEnd, selectionOf(et))
            } finally {
                finger.lift()
            }
            assertEquals("lifting the finger keeps the selection", selFrom to lineEnd, selectionOf(et))
        } finally {
            hosted.scenario.close()
        }
    }

    /**
     * The START handle needs no correction (reviewed 2026-12-01, `SoftWrapTap.endMovedAlone`): the
     * offset after a wrapped line's last character is the next line's first, and the platform
     * reaches it when the handle is dropped at that line's start. With a selection inside line 1
     * of a token that spans the lines, swipe the start handle to line 1's left edge: the
     * selection begins exactly at line 0's end and leaves out its last character, and
     * [ClipboardEditField] does not move either end.
     *
     * In a token, because AOSP's handle moves by character only inside a word: at the URL's
     * wrap, a word boundary (`rustdesk` | `/rustdesk-server`), it expands by word from line 1's
     * start to the start of line 0's `rustdesk` (Saga, 2026-12-01), which is the platform's
     * word snapping and nothing this field decides.
     */
    @Test
    fun theStartHandleDroppedAtTheNextLinesStartBeginsAfterTheWrappedLinesLastCharacter() {
        val hosted = hostEditing(listOf(ClipboardEntry(content = HASH, timestamp = 1_700_000_000_000L)))
        try {
            val et = wrapAfter(hosted, HASH, HASH_LINE_CHARS)
            val layout = et.layout
            val lineEnd = layout.getLineEnd(0)
            val (pressedStart, pressedEnd) = longPressWord(et, lineEnd + 8, 1)
            assertTrue("precondition: the long press selected the token ($pressedStart..$pressedEnd)", pressedEnd > pressedStart)
            val startAt = lineEnd + 6
            val selTo = lineEnd + 12
            instrumentation.runOnMainSync { Selection.setSelection(et.text, startAt, selTo) }
            settle()

            // The start handle hangs below the line, left of the selection's start; grab it there.
            val (hx, hy) = handleBelow(et, startAt, 1, -dp(0.75f))
            val (ex, _) = screenOf(et, 0f, 0f)
            gesture("handle swipe") { UiDevice.getInstance(instrumentation).swipe(hx, hy, (ex - dp(0.75f).roundToInt()).coerceAtLeast(0), hy, 80) }
            settle()

            val (selStart, selEnd) = selectionOf(et)
            assertEquals(
                "the selection begins at line 1's start, which is line 0's end: $selStart..$selEnd \"${HASH.substring(selStart.coerceAtLeast(0), selEnd.coerceAtLeast(0))}\"",
                lineEnd, selStart,
            )
            assertEquals("the end the start handle did not touch stays", selTo, selEnd)
        } finally {
            hosted.scenario.close()
        }
    }

    /**
     * The same for the caret itself dragged along the text (no handles): it ends at the line end.
     * The swipe is slow (7 px a move), as a finger's: the platform puts the caret on its clamp
     * while the finger is still over the second-last character, and no later move changes it.
     */
    @Test
    fun theCaretDraggedToTheEndOfAWrappedLineGoesAfterItsLastCharacter() {
        val hosted = hostEditing(listOf(ClipboardEntry(content = url, timestamp = 1_700_000_000_000L)))
        try {
            val et = wrapAfterTheOrg(hosted)
            val layout = et.layout
            val lineEnd = layout.getLineEnd(0)
            val inGithub = url.indexOf("github") + 2
            val x = layout.getPrimaryHorizontal(inGithub)
            tapInField(hosted, et, x, 0)
            val midY = (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f
            val (sx, sy) = screenOf(et, x, midY)
            val (ex, _) = screenOf(et, layout.getLineRight(0) + dp(16f), midY)
            gesture("caret drag") { UiDevice.getInstance(instrumentation).swipe(sx, sy, ex, sy, 60) }
            settle()
            val (anchor, caret) = selectionOf(et)
            assertEquals("a drag moves the caret, it does not select", anchor, caret)
            assertEquals("the caret dragged past line 0's end lands after its last character", lineEnd, caret)

            // And one continuous drag there and back: the caret follows the finger both ways.
            tapInField(hosted, et, x, 0)
            val finger = Finger(sx, sy)
            try {
                finger.slideTo(ex, steps = 60)
                assertEquals("held past line 0's end, the caret is after its last character", lineEnd to lineEnd, selectionOf(et))
                val back = lineEnd - 3
                finger.slideTo(screenOf(et, layout.getPrimaryHorizontal(back), midY).first)
                assertEquals("three characters back along the line, the caret follows the finger", back to back, selectionOf(et))
            } finally {
                finger.lift()
            }
        } finally {
            hosted.scenario.close()
        }
    }

    /**
     * The caret dragged by its own handle (the teardrop below it): past the line's end it lands
     * after the last character (Saga .83, 2026-12-01: it stopped before it, and typing gave
     * `ClipboardEditFielxd.kt`), and back along the line without lifting it follows the finger.
     * On Android 13 the handle's window moves the caret itself; later versions pass its touches
     * to the field. Both end here.
     */
    @Test
    fun theCaretHandleDraggedToTheEndOfAWrappedLineGoesAfterItsLastCharacter() {
        val hosted = hostEditing(listOf(ClipboardEntry(content = url, timestamp = 1_700_000_000_000L)))
        try {
            val et = wrapAfterTheOrg(hosted)
            val layout = et.layout
            val lineEnd = layout.getLineEnd(0)
            val inGithub = url.indexOf("github") + 2
            tapInField(hosted, et, layout.getPrimaryHorizontal(inGithub), 0)
            assertEquals("precondition: the tap put the caret in `github`", inGithub to inGithub, selectionOf(et))

            val (hx, hy) = handleBelow(et, inGithub, 0, 0f)
            val finger = Finger(hx, hy)
            try {
                finger.slideTo(hx + (layout.getLineRight(0) + dp(16f) - layout.getPrimaryHorizontal(inGithub)).toInt(), steps = 60)
                assertEquals("past line 0's end the caret is after its last character", lineEnd to lineEnd, selectionOf(et))

                val back = lineEnd - 3
                finger.slideTo(hx + (layout.getPrimaryHorizontal(back) - layout.getPrimaryHorizontal(inGithub)).roundToInt())
                assertEquals("three characters back along the line, the caret follows the finger", back to back, selectionOf(et))

                finger.slideTo(hx + (layout.getLineRight(0) + dp(16f) - layout.getPrimaryHorizontal(inGithub)).toInt())
                assertEquals("and to the line's end again", lineEnd to lineEnd, selectionOf(et))
            } finally {
                finger.lift()
            }
            assertEquals("lifting the finger keeps the caret", lineEnd to lineEnd, selectionOf(et))
            // Typing there goes after the line's last character.
            instrumentation.runOnMainSync { hosted.chv.backspaceEditText() }
            assertEquals(url.removeRange(lineEnd - 1, lineEnd), et.text.toString())
        } finally {
            hosted.scenario.close()
        }
    }

    /**
     * Shift + an arrow selects (Saga .83 and Note10+, 2026-12-01: it only moved the caret). From
     * the second-last character of the wrapped line 0: Shift + Right twice selects across the
     * line's last character, which the handles cannot be stopped before; Shift + Left gives it
     * back, and from a caret selects backwards with the caret's place as the anchor.
     */
    @Test
    fun shiftWithAnArrowSelectsCharacterByCharacterAcrossTheWrap() {
        val hosted = hostEditing(listOf(ClipboardEntry(content = url, timestamp = 1_700_000_000_000L)))
        try {
            val et = wrapAfterTheOrg(hosted)
            val lineEnd = et.layout.getLineEnd(0)
            val from = lineEnd - 2
            fun key(keyCode: Int) = instrumentation.runOnMainSync { hosted.chv.extendEditSelection(keyCode) }
            instrumentation.runOnMainSync { et.setSelection(from) }

            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertEquals("Shift + Right selects one character, up to the last one's start", from to lineEnd - 1, selectionOf(et))
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertEquals("and then the line's last character", from to lineEnd, selectionOf(et))
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertEquals("and on into line 1", from to lineEnd + 1, selectionOf(et))
            key(KeyEvent.KEYCODE_DPAD_LEFT)
            key(KeyEvent.KEYCODE_DPAD_LEFT)
            assertEquals("Shift + Left gives characters back", from to lineEnd - 1, selectionOf(et))
            key(KeyEvent.KEYCODE_DPAD_LEFT)
            key(KeyEvent.KEYCODE_DPAD_LEFT)
            assertEquals("past the anchor the selection grows the other way", from - 1 to from, selectionOf(et))
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            val (downStart, downEnd) = selectionOf(et)
            assertEquals("Shift + Down keeps the anchor", from, downStart)
            assertEquals("and takes the free end one visual line down", 1, et.layout.getLineForOffset(downEnd))

            // The plain arrow still only moves: it collapses the selection.
            instrumentation.runOnMainSync { hosted.chv.dispatchKeyToEditText(KeyEvent.KEYCODE_DPAD_LEFT) }
            assertEquals(from to from, selectionOf(et))
        } finally {
            hosted.scenario.close()
        }
    }

    /**
     * Maintainer decision D7, 2026-12-01: Home / End go to the ends of the VISUAL line, like an
     * Android text field (Note10+ and Saga .83, r46: they went to the whole entry's start / end,
     * the logical line of a URL). On line 0, which wraps inside the URL, End lands AFTER the
     * line's last character, not on the platform's clamp before it; that offset is also line 1's
     * first, and it stays line 0's end for the keys that follow: End again stays, Home returns to
     * line 0's start, Down leaves from line 0.
     */
    @Test
    fun homeAndEndGoToTheEndsOfTheVisualLine() {
        val hosted = hostEditing(listOf(ClipboardEntry(content = url, timestamp = 1_700_000_000_000L)))
        try {
            val et = wrapAfterTheOrg(hosted)
            val lineEnd = et.layout.getLineEnd(0)
            fun key(keyCode: Int) = instrumentation.runOnMainSync { hosted.chv.dispatchKeyToEditText(keyCode) }
            fun caretAt(offset: Int) = instrumentation.runOnMainSync { et.setSelection(offset) }

            caretAt(lineEnd + 3)
            key(KeyEvent.KEYCODE_MOVE_HOME)
            assertEquals("Home on line 1 goes to line 1's start, not the entry's", lineEnd to lineEnd, selectionOf(et))
            key(KeyEvent.KEYCODE_MOVE_END)
            assertEquals("End from line 1's start goes to line 1's end", url.length to url.length, selectionOf(et))

            caretAt(5)
            key(KeyEvent.KEYCODE_MOVE_END)
            assertEquals("End on line 0 goes after its last character, not to the entry's end", lineEnd to lineEnd, selectionOf(et))
            key(KeyEvent.KEYCODE_MOVE_END)
            assertEquals("End again stays at line 0's end", lineEnd to lineEnd, selectionOf(et))
            key(KeyEvent.KEYCODE_MOVE_HOME)
            assertEquals("Home from line 0's end returns to line 0's start", 0 to 0, selectionOf(et))

            key(KeyEvent.KEYCODE_MOVE_END)
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            val (down, _) = selectionOf(et)
            assertTrue("Down from line 0's end lands on line 1 past its start, got $down", down > lineEnd)
            key(KeyEvent.KEYCODE_MOVE_HOME)
            key(KeyEvent.KEYCODE_DPAD_UP)
            assertEquals("Up from line 1's start is line 0's start", 0 to 0, selectionOf(et))

            // Typing at line 0's end edits after its last character.
            key(KeyEvent.KEYCODE_MOVE_END)
            instrumentation.runOnMainSync { hosted.chv.backspaceEditText() }
            assertEquals(url.removeRange(lineEnd - 1, lineEnd), et.text.toString())
        } finally {
            hosted.scenario.close()
        }
    }

    /** Shift + Home / End select to the visual line's ends and keep the anchor (D7). */
    @Test
    fun shiftWithHomeOrEndSelectsToTheEndsOfTheVisualLine() {
        val hosted = hostEditing(listOf(ClipboardEntry(content = url, timestamp = 1_700_000_000_000L)))
        try {
            val et = wrapAfterTheOrg(hosted)
            val lineEnd = et.layout.getLineEnd(0)
            fun shift(keyCode: Int) = instrumentation.runOnMainSync { hosted.chv.extendEditSelection(keyCode) }

            instrumentation.runOnMainSync { et.setSelection(5) }
            shift(KeyEvent.KEYCODE_MOVE_END)
            assertEquals("Shift + End selects to line 0's end, its last character included", 5 to lineEnd, selectionOf(et))
            shift(KeyEvent.KEYCODE_MOVE_END)
            assertEquals("and stays there", 5 to lineEnd, selectionOf(et))
            shift(KeyEvent.KEYCODE_MOVE_HOME)
            assertEquals("Shift + Home takes the free end to line 0's start, past the anchor", 0 to 5, selectionOf(et))

            instrumentation.runOnMainSync { et.setSelection(lineEnd + 3) }
            shift(KeyEvent.KEYCODE_MOVE_HOME)
            assertEquals("Shift + Home on line 1 stops at line 1's start", lineEnd to lineEnd + 3, selectionOf(et))
            shift(KeyEvent.KEYCODE_MOVE_END)
            assertEquals("Shift + End from there runs to line 1's end", lineEnd + 3 to url.length, selectionOf(et))
        } finally {
            hosted.scenario.close()
        }
    }

    /**
     * A caret a TAP put at wrapped line 0's end (offset 27, drawn at line 1's start) is line 0's
     * for Home and End; the same offset reached by a tap at line 1's start is line 1's.
     */
    @Test
    fun homeAndEndAfterATapAtAWrappedLinesEndActOnThatLine() {
        val hosted = hostEditing(listOf(ClipboardEntry(content = url, timestamp = 1_700_000_000_000L)))
        try {
            val et = wrapAfterTheOrg(hosted)
            val layout = et.layout
            val lineEnd = layout.getLineEnd(0)
            fun key(keyCode: Int) = instrumentation.runOnMainSync { hosted.chv.dispatchKeyToEditText(keyCode) }

            // Line 1's start first: the caret's handle (shown for some seconds after a tap) hangs
            // below the caret, and after the Home below it would cover line 1's start.
            tapInField(hosted, et, 1f, 1)
            assertEquals("precondition: the tap is at line 1's start", lineEnd to lineEnd, selectionOf(et))
            key(KeyEvent.KEYCODE_MOVE_HOME)
            assertEquals("Home stays at line 1's start", lineEnd to lineEnd, selectionOf(et))
            key(KeyEvent.KEYCODE_MOVE_END)
            assertEquals("End goes to line 1's end", url.length to url.length, selectionOf(et))

            tapInField(hosted, et, onLastGlyph(et, 0.75f), 0)
            assertEquals("precondition: the tap is at line 0's end", lineEnd to lineEnd, selectionOf(et))
            key(KeyEvent.KEYCODE_MOVE_END)
            assertEquals("End stays at the tapped line's end", lineEnd to lineEnd, selectionOf(et))
            key(KeyEvent.KEYCODE_MOVE_HOME)
            assertEquals("Home goes to the tapped line's start", 0 to 0, selectionOf(et))
        } finally {
            hosted.scenario.close()
        }
    }

    /**
     * Document Start / End (the nav key's corners, and Ctrl + Home / End) go to the whole
     * entry's start / end and select to it with Shift (D7; they did nothing in the editor).
     */
    @Test
    fun documentStartAndEndGoToTheEntrysEnds() {
        val hosted = hostEditing(listOf(ClipboardEntry(content = url, timestamp = 1_700_000_000_000L)))
        try {
            val et = wrapAfterTheOrg(hosted)
            val lineEnd = et.layout.getLineEnd(0)
            fun jump(toEnd: Boolean, select: Boolean) =
                instrumentation.runOnMainSync { hosted.chv.jumpEditToDocumentEdge(toEnd, select) }

            instrumentation.runOnMainSync { et.setSelection(lineEnd + 3) }
            jump(toEnd = false, select = false)
            assertEquals("Document Start from line 1 is the entry's start", 0 to 0, selectionOf(et))
            instrumentation.runOnMainSync { et.setSelection(5) }
            jump(toEnd = true, select = false)
            assertEquals("Document End from line 0 is the entry's end", url.length to url.length, selectionOf(et))

            instrumentation.runOnMainSync { et.setSelection(5) }
            jump(toEnd = true, select = true)
            assertEquals("Shift + Document End selects to the entry's end", 5 to url.length, selectionOf(et))
            jump(toEnd = false, select = true)
            assertEquals("Shift + Document Start then selects back to its start, same anchor", 0 to 5, selectionOf(et))
            jump(toEnd = false, select = false)
            assertEquals("the plain jump collapses the selection", 0 to 0, selectionOf(et))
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
            tapInField(hosted, et, et.layout.getPrimaryHorizontal(et.layout.getLineStart(1) + 2), 1)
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
        const val TAG = "ClipboardSoftWrapIT"
        /** A phone pane above the keyboard: 500 px on the 2.625x Pixel 7 these cases were tuned on. */
        const val PANE_HEIGHT_DP = 190f

        /** [Config]'s clipboard history switch ([ClipboardHistoryService.addClip] drops clips when off). */
        const val HISTORY_KEY = "clipboard_history_enabled"

        /** One token without a break opportunity or a word boundary: it wraps wherever the line is full. */
        const val HASH = "0123456789abcdef0123456789abcdef01234567"

        /** Characters of [HASH] on line 0 in the hash tests. */
        const val HASH_LINE_CHARS = 23
    }
}
