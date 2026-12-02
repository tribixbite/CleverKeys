package tribixbite.cleverkeys.clipboard

import org.junit.Assert.assertEquals
import org.junit.Test
import tribixbite.cleverkeys.clipboard.ClipboardEditLineJump.Line
import tribixbite.cleverkeys.clipboard.ClipboardEditLineJump.Target

/**
 * Maintainer decision D7 (2026-12-01): Home / End in the clipboard entry editor go to the ends of
 * the VISUAL line. The line shapes below are what `ClipboardHistoryView` reads from the field's
 * Layout; `ClipboardSoftWrapEditTest` (instrumented) drives the same keys over a real one.
 */
class ClipboardEditLineJumpTest {

    private val url = "https://github.com/rustdesk/rustdesk-server"

    /** `https://github.com/rustdesk` | `/rustdesk-server`: the wrap is inside the URL. */
    private val urlLine0 = Line(start = 0, end = 27, isLast = false, lastChar = url[26])
    private val urlLine1 = Line(start = 27, end = url.length, isLast = true, lastChar = url.last())

    @Test
    fun homeGoesToTheVisualLinesStartNotTheEntrys() {
        assertEquals(Target(27, endOfWrappedLine = false), ClipboardEditLineJump.home(urlLine1))
        assertEquals(Target(0, endOfWrappedLine = false), ClipboardEditLineJump.home(urlLine0))
    }

    @Test
    fun endOnALineThatWrapsInsideAWordGoesAfterItsLastCharacter() {
        // The platform's End stops at 26, before the `k` (Selection.moveToRightEdge: lineEnd - 1).
        assertEquals(Target(27, endOfWrappedLine = true), ClipboardEditLineJump.end(urlLine0))
    }

    @Test
    fun endOnTheLastLineIsTheTextsEnd() {
        assertEquals(Target(url.length, endOfWrappedLine = false), ClipboardEditLineJump.end(urlLine1))
    }

    @Test
    fun endOnALineThatWrapsAtASpaceStopsBeforeTheHangingSpace() {
        // "hello world" laid out as `hello ` | `world`.
        assertEquals(Target(5, endOfWrappedLine = false), ClipboardEditLineJump.end(Line(0, 6, isLast = false, lastChar = ' ')))
        // A no-break space hangs too.
        assertEquals(Target(5, endOfWrappedLine = false), ClipboardEditLineJump.end(Line(0, 6, isLast = false, lastChar = ' ')))
    }

    @Test
    fun endOnALineThatEndsWithALineBreakStopsBeforeTheBreak() {
        // "ab\ncd": line 0 is `ab\n`.
        assertEquals(Target(2, endOfWrappedLine = false), ClipboardEditLineJump.end(Line(0, 3, isLast = false, lastChar = '\n')))
        // An empty paragraph `\n` between two others: its end is its start.
        assertEquals(Target(3, endOfWrappedLine = false), ClipboardEditLineJump.end(Line(3, 4, isLast = false, lastChar = '\n')))
    }

    @Test
    fun endOnAnEmptyLastLineStays() {
        assertEquals(Target(3, endOfWrappedLine = false), ClipboardEditLineJump.end(Line(3, 3, isLast = true, lastChar = null)))
    }

    /**
     * Offset 27 is both line 0's end and line 1's start, and the Layout calls it line 1. While the
     * selection is the one End left, it is the end of line 0: a second End stays and Home returns
     * to line 0's start. A caret that got to 27 any other way (a tap at line 1's start, an arrow)
     * is on line 1, where the caret is drawn.
     */
    @Test
    fun aCaretEndLeftAtAWrappedLinesEndBelongsToThatLine() {
        val afterEnd = ClipboardEditLineJump.end(urlLine0)
        val held = afterEnd.offset.takeIf { afterEnd.endOfWrappedLine }
        assertEquals(0, ClipboardEditLineJump.lineOf(head = 27, layoutLine = 1, layoutLineStart = 27, heldLineEnd = held))
        assertEquals("End again stays", afterEnd, ClipboardEditLineJump.end(urlLine0))
        assertEquals("Home returns to the line's start", 0, ClipboardEditLineJump.home(urlLine0).offset)

        assertEquals(1, ClipboardEditLineJump.lineOf(head = 27, layoutLine = 1, layoutLineStart = 27, heldLineEnd = null))
        assertEquals("without the hold End goes to line 1's end", url.length, ClipboardEditLineJump.end(urlLine1).offset)
    }

    @Test
    fun theHoldAppliesOnlyToItsOwnOffsetAtALinesStart() {
        // Another offset on line 1.
        assertEquals(1, ClipboardEditLineJump.lineOf(head = 30, layoutLine = 1, layoutLineStart = 27, heldLineEnd = 27))
        // A stale hold on an offset that is no longer a line start (the text was re-laid out).
        assertEquals(1, ClipboardEditLineJump.lineOf(head = 27, layoutLine = 1, layoutLineStart = 25, heldLineEnd = 27))
        // The first line has no line above.
        assertEquals(0, ClipboardEditLineJump.lineOf(head = 0, layoutLine = 0, layoutLineStart = 0, heldLineEnd = 0))
    }

    /**
     * A tap (or a caret drag) at the end of wrapped line 0 leaves the caret on 27 with the finger
     * on line 0; a tap at line 1's start leaves the same offset with the finger on line 1.
     */
    @Test
    fun aTouchOnTheLineAboveTheCaretAtAWrapMeansThatLinesEnd() {
        fun touched(touchLine: Int, charBefore: Char = url[26], caretLineStart: Int = 27) =
            ClipboardEditLineJump.touchLeftLineEnd(caret = 27, caretLine = 1, caretLineStart = caretLineStart, touchLine = touchLine, charBefore = charBefore)
        assertEquals(true, touched(touchLine = 0))
        assertEquals("a tap at the caret's own line start", false, touched(touchLine = 1))
        assertEquals("a caret inside line 1", false, touched(touchLine = 0, caretLineStart = 20))
        assertEquals("a line break is not a wrap", false, touched(touchLine = 0, charBefore = '\n'))
        assertEquals("a wrap at a space: the caret is the next line's start", false, touched(touchLine = 0, charBefore = ' '))
        assertEquals(false, ClipboardEditLineJump.touchLeftLineEnd(caret = 0, caretLine = 0, caretLineStart = 0, touchLine = 0, charBefore = 'a'))
    }
}
