package tribixbite.cleverkeys.clipboard

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * [SoftWrapTap] (maintainer 2026-11-26, clipboard editor): "tapping the end of a line puts the
 * cursor BEFORE the last character of that line (for wraparounds like urls)".
 *
 * The platform does that on purpose: `Layout.getOffsetForHorizontal` never returns a line's end
 * offset unless it is the last line (AOSP Layout.java, `max = getOffsetToLeftRightOf(lineEnd…)`),
 * because on a soft-wrapped line that offset is also the next line's first, where TextView draws
 * the caret. A line that wraps at a space loses nothing (the space hangs past the edge, so
 * "before the last character" is after the visible text); a line that wraps INSIDE a word — a
 * URL, a long word, CJK, which breaks between any two ideographs — loses its last character.
 * A tap past that character's midpoint now goes after it. Pure tier; the real-layout taps are
 * `ClipboardSoftWrapEditTest` (instrumented).
 */
class SoftWrapTapTest {

    /**
     * `https://github.com/rust` | `desk/rustdesk-server` — the maintainer's URL wrapped inside the
     * org segment. Line 0 ends at 23; its last character `t` spans x 300..310.
     */
    private val urlLine = SoftWrapTap.LineEnd(
        lineEnd = 23, isLastLine = false, lastChar = 't', clampOffset = 22,
        leadingX = 300f, trailingX = 310f, rtl = false, directionsAgree = true,
    )

    @Test
    fun aTapPastTheLastCharactersMidpointGoesAfterIt() {
        assertWithMessage("past the glyph's end").that(SoftWrapTap.offsetForTap(22, 312f, urlLine)).isEqualTo(23)
        assertWithMessage("on its trailing half").that(SoftWrapTap.offsetForTap(22, 306f, urlLine)).isEqualTo(23)
        assertWithMessage("exactly on the midpoint").that(SoftWrapTap.offsetForTap(22, 305f, urlLine)).isEqualTo(23)
    }

    @Test
    fun aTapOnTheLastCharactersLeadingHalfStaysBeforeIt() {
        assertThat(SoftWrapTap.offsetForTap(22, 304f, urlLine)).isEqualTo(22)
    }

    @Test
    fun aTapElsewhereOnTheLineKeepsThePlatformsChoice() {
        assertThat(SoftWrapTap.offsetForTap(10, 140f, urlLine)).isEqualTo(10)
        assertWithMessage("even far right, when the platform chose another offset")
            .that(SoftWrapTap.offsetForTap(21, 312f, urlLine)).isEqualTo(21)
    }

    @Test
    fun aLineWrappedAtASpaceKeepsTheCaretAfterTheVisibleText() {
        // "meet me at the " | "station": the hanging space is invisible; before it is the end.
        val spaced = urlLine.copy(lastChar = ' ')
        assertThat(SoftWrapTap.offsetForTap(22, 400f, spaced)).isEqualTo(22)
        assertWithMessage("a no-break space hangs the same way")
            .that(SoftWrapTap.offsetForTap(22, 400f, urlLine.copy(lastChar = ' '))).isEqualTo(22)
    }

    @Test
    fun aLineEndedByABreakKeepsTheCaretBeforeTheBreak() {
        assertThat(SoftWrapTap.offsetForTap(22, 400f, urlLine.copy(lastChar = '\n'))).isEqualTo(22)
        assertThat(SoftWrapTap.offsetForTap(22, 400f, urlLine.copy(lastChar = ' '))).isEqualTo(22)
    }

    @Test
    fun theLastLineIsLeftToThePlatform() {
        // There the platform already reaches the end offset itself.
        assertThat(SoftWrapTap.offsetForTap(42, 400f, urlLine.copy(isLastLine = true, lineEnd = 43, clampOffset = 43))).isEqualTo(42)
    }

    @Test
    fun cjkWrappedBetweenIdeographsGetsTheSameCorrection() {
        // "東京都渋谷区神" | "南…": CJK lines break between any two characters, no space at all.
        val cjk = SoftWrapTap.LineEnd(
            lineEnd = 7, isLastLine = false, lastChar = '神', clampOffset = 6,
            leadingX = 288f, trailingX = 336f, rtl = false, directionsAgree = true,
        )
        assertThat(SoftWrapTap.offsetForTap(6, 330f, cjk)).isEqualTo(7)
        assertThat(SoftWrapTap.offsetForTap(6, 300f, cjk)).isEqualTo(6)
    }

    @Test
    fun anEmojiAtTheLineEndIsCrossedWhole() {
        // The platform's clamp is the START of the last cluster (a surrogate pair here).
        val emoji = urlLine.copy(lineEnd = 24, lastChar = '\uDE00', clampOffset = 22, leadingX = 290f, trailingX = 314f)
        assertThat(SoftWrapTap.offsetForTap(22, 310f, emoji)).isEqualTo(24)
    }

    @Test
    fun aRightToLeftLineEndsOnTheLeft() {
        // An Arabic/Hebrew paragraph: its last character's trailing edge is the LEFT one.
        val rtl = SoftWrapTap.LineEnd(
            lineEnd = 18, isLastLine = false, lastChar = 'ש', clampOffset = 17,
            leadingX = 22f, trailingX = 12f, rtl = true, directionsAgree = true,
        )
        assertWithMessage("left of the midpoint is past it").that(SoftWrapTap.offsetForTap(17, 14f, rtl)).isEqualTo(18)
        assertThat(SoftWrapTap.offsetForTap(17, 20f, rtl)).isEqualTo(17)
    }

    @Test
    fun aMixedDirectionLineEndIsLeftToThePlatform() {
        // A Latin URL at the end of an RTL line (or the reverse): which edge is "past" depends on
        // the bidi runs; the platform's own choice stands.
        assertThat(SoftWrapTap.offsetForTap(22, 312f, urlLine.copy(directionsAgree = false))).isEqualTo(22)
    }

    // ── Drags (maintainer 2026-12-01: "select text by tapping to activate text selection then
    // swiping straight across … misses the last character for lines that wrap") ──

    @Test
    fun aDragToTheEndOfAWrappedLineGoesAfterItsLastCharacter() {
        // The moving end on line 0's clamp, the finger on line 0 past the `t`'s midpoint.
        assertThat(SoftWrapTap.offsetForDrag(22, focusLine = 0, touchLine = 0, touchX = 312f, end = urlLine)).isEqualTo(23)
        assertWithMessage("on the glyph's leading half it stays before it")
            .that(SoftWrapTap.offsetForDrag(22, focusLine = 0, touchLine = 0, touchX = 302f, end = urlLine)).isEqualTo(22)
    }

    @Test
    fun aDragWhoseFingerIsOneLineBelowStillCounts() {
        // Once a selection drag changes lines the Editor lifts the touch point by a finger offset.
        assertThat(SoftWrapTap.offsetForDrag(22, focusLine = 0, touchLine = 1, touchX = 312f, end = urlLine)).isEqualTo(23)
    }

    @Test
    fun aDragEndOnALaterLineThanTheFingerIsLeftAlone() {
        // A corrected line end is also the next line's first offset: with a one-character next
        // line, the tap rule would push the end along that line too.
        val oneCharNext = urlLine.copy(lineEnd = 24, clampOffset = 23, lastChar = 'd', leadingX = 0f, trailingX = 9f)
        assertThat(SoftWrapTap.offsetForDrag(23, focusLine = 1, touchLine = 0, touchX = 312f, end = oneCharNext)).isEqualTo(23)
        assertWithMessage("nor two lines above the finger")
            .that(SoftWrapTap.offsetForDrag(22, focusLine = 0, touchLine = 2, touchX = 312f, end = urlLine)).isEqualTo(22)
    }

    @Test
    fun theEndHandleOnTheClampSelectsTheWholeLine() {
        assertThat(SoftWrapTap.offsetForEndHandle(22, urlLine)).isEqualTo(23)
        assertWithMessage("anywhere else on the line it stays")
            .that(SoftWrapTap.offsetForEndHandle(15, urlLine)).isEqualTo(15)
    }

    @Test
    fun theEndHandleKeepsThePlatformsRuleWhereTheTapRuleDoes() {
        assertWithMessage("a line wrapped at a space").that(SoftWrapTap.offsetForEndHandle(22, urlLine.copy(lastChar = ' '))).isEqualTo(22)
        assertWithMessage("the last line").that(SoftWrapTap.offsetForEndHandle(22, urlLine.copy(isLastLine = true))).isEqualTo(22)
        assertWithMessage("a mixed-direction end").that(SoftWrapTap.offsetForEndHandle(22, urlLine.copy(directionsAgree = false))).isEqualTo(22)
        val rtl = SoftWrapTap.LineEnd(
            lineEnd = 18, isLastLine = false, lastChar = 'ש', clampOffset = 17,
            leadingX = 22f, trailingX = 12f, rtl = true, directionsAgree = true,
        )
        assertWithMessage("a right-to-left line").that(SoftWrapTap.offsetForEndHandle(17, rtl)).isEqualTo(18)
    }

    // ── The START handle (reviewed 2026-12-01 against AOSP Editor.SelectionHandleView): it hits
    // the same clamp, and that is left alone. Selection 10..40 over the wrapped URL; line 0 is
    // 0..23, its clamp 22, and 23 is also line 1's first offset. ──

    @Test
    fun theEndMovingAloneIsTheOnlyChangeTheHandleCorrectionTakes() {
        assertWithMessage("the end handle dragged onto the clamp")
            .that(SoftWrapTap.endMovedAlone(prevStart = 10, prevEnd = 21, selStart = 10, selEnd = 22)).isTrue()
        assertWithMessage("nothing moved").that(SoftWrapTap.endMovedAlone(10, 22, 10, 22)).isFalse()
        assertWithMessage("a collapsed caret").that(SoftWrapTap.endMovedAlone(22, 21, 22, 22)).isFalse()
        assertWithMessage("a reversed (Shift+Left) selection")
            .that(SoftWrapTap.endMovedAlone(prevStart = 23, prevEnd = 23, selStart = 23, selEnd = 22)).isFalse()
        assertWithMessage("the first change after construction or a cleared selection")
            .that(SoftWrapTap.endMovedAlone(prevStart = -1, prevEnd = -1, selStart = 10, selEnd = 22)).isFalse()
    }

    @Test
    fun theStartHandleDraggedOntoTheClampStaysBeforeTheLastCharacter() {
        // Swiped right along line 0 past its end: the platform stops it at 22, drawn before the
        // `t`, and the selection begins with that `t`. That is a position the user can see.
        assertThat(SoftWrapTap.endMovedAlone(prevStart = 21, prevEnd = 40, selStart = 22, selEnd = 40)).isFalse()
    }

    @Test
    fun theStartHandleDroppedAtTheNextLinesStartAlreadyBeginsAfterTheLastCharacter() {
        // Line 1's first offset IS line 0's end (23): the platform reaches it on line 1, so a
        // selection that leaves out line 0's last character needs no correction.
        assertThat(urlLine.lineEnd).isEqualTo(23)
        assertThat(SoftWrapTap.endMovedAlone(prevStart = 22, prevEnd = 40, selStart = 23, selEnd = 40)).isFalse()
        assertWithMessage("and an end sitting on a clamp is not touched by a start move")
            .that(SoftWrapTap.endMovedAlone(prevStart = 10, prevEnd = 22, selStart = 5, selEnd = 22)).isFalse()
    }

    /**
     * Saga, 2026-12-01 (`ClipboardSoftWrapEditTest`, 26 of 27): the caret dragged at a finger's
     * speed. The platform put it on the clamp (22) while the finger was over the second-last
     * character and changed nothing on the later moves; the correction looked only at a move
     * that changed the selection, when the finger was not yet past the last character's midpoint.
     */
    @Test
    fun aSlowDragIsStillTheEndsDragOnTheMovesThatChangeNothing() {
        val drag = SoftWrapTap.DragEnd()
        drag.onMoveHandled(startBefore = 21, endBefore = 21, start = 22, end = 22)
        assertWithMessage("the move that reached the clamp: the finger (x 296) is before the midpoint")
            .that(SoftWrapTap.offsetForDrag(22, focusLine = 0, touchLine = 0, touchX = 296f, end = urlLine)).isEqualTo(22)
        drag.onMoveHandled(startBefore = 22, endBefore = 22, start = 22, end = 22)
        drag.onMoveHandled(startBefore = 22, endBefore = 22, start = 22, end = 22)
        assertWithMessage("moves the platform ignored keep the gesture a drag of the end")
            .that(drag.platformMovesEnd).isTrue()
        assertWithMessage("so the move past the midpoint (x 307) is corrected")
            .that(SoftWrapTap.offsetForDrag(22, focusLine = 0, touchLine = 0, touchX = 307f, end = urlLine)).isEqualTo(23)
    }

    @Test
    fun aGestureInWhichThePlatformMovesNothingIsNoDrag() {
        val drag = SoftWrapTap.DragEnd()
        assertThat(drag.platformMovesEnd).isFalse()
        // A scroll, or a finger resting on a caret that sits on the clamp.
        drag.onMoveHandled(startBefore = 22, endBefore = 22, start = 22, end = 22)
        assertThat(drag.platformMovesEnd).isFalse()
    }

    @Test
    fun aDragThatMovesTheStartAloneIsNotTheEndsDrag() {
        val drag = SoftWrapTap.DragEnd()
        // A selection dragged backwards: the end (22, on the clamp) is the anchor.
        drag.onMoveHandled(startBefore = 15, endBefore = 22, start = 12, end = 22)
        assertThat(drag.platformMovesEnd).isFalse()
        // Forwards again past the anchor: the end moves.
        drag.onMoveHandled(startBefore = 12, endBefore = 22, start = 15, end = 23)
        assertThat(drag.platformMovesEnd).isTrue()
        // And back: the start alone.
        drag.onMoveHandled(startBefore = 15, endBefore = 23, start = 9, end = 23)
        assertThat(drag.platformMovesEnd).isFalse()
    }

    @Test
    fun aNewGestureStartsWithoutTheLastOnesDrag() {
        val drag = SoftWrapTap.DragEnd()
        drag.onMoveHandled(startBefore = 21, endBefore = 21, start = 22, end = 22)
        drag.reset()
        assertThat(drag.platformMovesEnd).isFalse()
    }

    /** Saga .83, 2026-12-01: the caret's handle past the line end left the caret before the last character. */
    @Test
    fun theCaretHandleOnTheClampGoesToTheLineEnd() {
        assertThat(SoftWrapTap.offsetForCaretHandle(22, urlLine)).isEqualTo(23)
        assertWithMessage("anywhere else on the line it stays")
            .that(SoftWrapTap.offsetForCaretHandle(21, urlLine)).isEqualTo(21)
        assertWithMessage("a line wrapped at a space keeps the platform's caret")
            .that(SoftWrapTap.offsetForCaretHandle(22, urlLine.copy(lastChar = ' '))).isEqualTo(22)
        assertWithMessage("and so does the last line")
            .that(SoftWrapTap.offsetForCaretHandle(22, urlLine.copy(isLastLine = true))).isEqualTo(22)
    }
}
