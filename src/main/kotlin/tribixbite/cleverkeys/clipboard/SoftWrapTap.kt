package tribixbite.cleverkeys.clipboard

/**
 * Where a tap on a soft-wrapped line of the clipboard editor puts the caret (pure).
 *
 * Maintainer 2026-11-26: "tapping the end of a line puts the cursor BEFORE the last character of
 * that line (for wraparounds like urls)". That is the platform's rule: `Layout.getOffsetForHorizontal`
 * never returns a line's end offset unless it is the LAST line (AOSP Layout.java, `max =
 * tl.getOffsetToLeftRightOf(lineEnd - lineStart, …)`), because on a soft-wrapped line that offset
 * is also the next line's first, where TextView draws the caret (it has no caret affinity). A line
 * that wraps at a space loses nothing: the space hangs past the edge, so "before the last
 * character" is right after the visible text. A line that wraps INSIDE a word — a URL, a long
 * word, CJK, which breaks between any two ideographs — loses its last character: a tap at its end
 * landed one character early and a Backspace there deleted the wrong one.
 *
 * Here a tap past the midpoint of such a line's last character goes after it ([LineEnd.lineEnd]),
 * so typing and Backspace act where the user tapped. TextView still DRAWS that caret at the start
 * of the next line (the same logical position). `ClipboardEditField.getOffsetForPosition` feeds
 * this from the field's Layout for taps; `ClipboardEditField.onTouchEvent` applies the same rule to
 * the moving end of a drag across the text (a long-press selection swipe, a dragged caret), which
 * the platform maps through its package-private `getOffsetAtCoordinate` (maintainer 2026-12-01),
 * on every move of a gesture in which the platform moves that end ([DragEnd]).
 * The end selection handle, whose touches never reach the field, goes to the line end whenever the
 * platform drags it onto that clamp ([offsetForEndHandle]).
 */
object SoftWrapTap {

    /**
     * The end of one laid-out line, as `ClipboardEditField` reads it from the field's Layout.
     *
     * @property lineEnd `Layout.getLineEnd(line)`: the first offset NOT on this line; for a
     *   soft-wrapped line it is also the next line's first offset.
     * @property isLastLine the field's last line (Layout lets a tap there reach [lineEnd]).
     * @property lastChar the line's last character, `text[lineEnd - 1]`.
     * @property clampOffset the last offset a tap on this line can reach in the platform: the start
     *   of the line's last character (grapheme cluster), `Layout.getOffsetForHorizontal` past the
     *   line's end.
     * @property leadingX horizontal position of that character's leading edge
     *   (`Layout.getPrimaryHorizontal(clampOffset)`).
     * @property trailingX horizontal position of its trailing edge, the line's visible end
     *   (`Layout.getLineRight` in a left-to-right paragraph, `getLineLeft` in a right-to-left one).
     * @property rtl the paragraph runs right to left.
     * @property directionsAgree the last character runs in the paragraph's direction.
     */
    data class LineEnd(
        val lineEnd: Int,
        val isLastLine: Boolean,
        val lastChar: Char,
        val clampOffset: Int,
        val leadingX: Float,
        val trailingX: Float,
        val rtl: Boolean,
        val directionsAgree: Boolean,
    )

    /**
     * The caret offset for a tap at local horizontal position [tapX] on the line [end] describes,
     * where the platform chose [platformOffset]. Only the platform's clamp at the end of a line that
     * wraps inside a word changes, and only when the tap is past the last character's midpoint in
     * the reading direction. Everything else keeps the platform's choice: the last line, a line
     * that ends with whitespace or a line break, and a line end whose last character runs against
     * the paragraph (which edge is "past" it then depends on the bidi runs).
     */
    fun offsetForTap(platformOffset: Int, tapX: Float, end: LineEnd): Int {
        if (end.isLastLine || platformOffset != end.clampOffset || end.clampOffset >= end.lineEnd) return platformOffset
        if (!end.directionsAgree || hangsOrBreaks(end.lastChar)) return platformOffset
        val midpoint = (end.leadingX + end.trailingX) / 2f
        val pastMidpoint = if (end.rtl) tapX <= midpoint else tapX >= midpoint
        return if (pastMidpoint) end.lineEnd else platformOffset
    }

    /**
     * The moving end of a drag across the text after the platform placed it at [focus] (on layout
     * line [focusLine]) with the finger at local horizontal [touchX] over line [touchLine]: the tap
     * rule, applied only when the end is on the finger's line or the one above it (the Editor
     * lifts the touch point by a finger offset once a selection drag changes lines). An end on a
     * later line is a line end already corrected — that offset is also the next line's first — and
     * must not be pushed along that next line.
     */
    fun offsetForDrag(focus: Int, focusLine: Int, touchLine: Int, touchX: Float, end: LineEnd): Int {
        if (focusLine != touchLine && focusLine != touchLine - 1) return focus
        return offsetForTap(focus, touchX, end)
    }

    /**
     * Whether the platform is moving the selection's END (or the caret, both ends at once) in the
     * touch gesture `ClipboardEditField.onTouchEvent` is handling: the condition for applying
     * [offsetForDrag] to a move, whether or not that move changed the selection.
     *
     * It has to outlive the move that changed the selection. The platform puts a dragged end on
     * a wrapped line's clamp as soon as the finger passes the midpoint of the line's SECOND-last
     * character and changes nothing after that; the finger passes the last character's midpoint,
     * where [offsetForTap] moves the end, some moves later. A rule applied only to the changing
     * move corrected flicks and missed every drag at a finger's speed (Saga, 2026-12-01).
     *
     * A move that changes the START alone turns it off: then the end is the anchor (a selection
     * dragged backwards), which must stay where the user put it, and a start is never corrected
     * ([endMovedAlone]).
     */
    class DragEnd {
        /** True from the first move of this gesture on which the platform moved the end. */
        var platformMovesEnd: Boolean = false
            private set

        /** A new gesture, or the current one over (lifted, cancelled). */
        fun reset() {
            platformMovesEnd = false
        }

        /**
         * The platform handled one move: the selection went from ([startBefore], [endBefore]) to
         * ([start], [end]). A move that changed nothing keeps what the earlier moves said.
         */
        fun onMoveHandled(startBefore: Int, endBefore: Int, start: Int, end: Int) {
            if (end != endBefore) platformMovesEnd = true
            else if (start != startBefore) platformMovesEnd = false
        }
    }

    /**
     * Where the END selection handle goes when the platform dragged it to [focus]. A handle's
     * touches never reach the field, so the finger's position is unknown; the platform maps every
     * finger position from the middle of the line's second-last character to past its end onto
     * the clamp, and an end handle dragged there is taken to mean the end of the line, so a swipe
     * of the handle along a line that wraps inside a word selects all of it (maintainer
     * 2026-12-01). The cost: the end handle cannot stop between that line's last two characters
     * (the keyboard's Shift + Left can: `ClipboardHistoryView.extendEditSelection`). Same exclusions as [offsetForTap].
     */
    fun offsetForEndHandle(focus: Int, end: LineEnd): Int = offsetForTap(focus, end.trailingX, end)

    /**
     * Where the caret goes when its own handle (the teardrop below it), moving the caret from a
     * window of its own, put it on [caret]: the line end, by the reasoning and with the cost of
     * [offsetForEndHandle] — the finger is unknown, and that handle can then not leave the caret
     * between the line's last two characters (a tap and the arrow keys can). Where the platform
     * passes the handle's touches to the field instead, [offsetForDrag] decides with the finger.
     */
    fun offsetForCaretHandle(caret: Int, end: LineEnd): Int = offsetForTap(caret, end.trailingX, end)

    /**
     * Whether a selection change from ([prevStart], [prevEnd]) to ([selStart], [selEnd]) is the END
     * moving alone over a real selection: the only change [offsetForEndHandle] may correct.
     *
     * The START handle is deliberately never corrected (reviewed against AOSP Editor.java
     * `SelectionHandleView`, 2026-12-01). It maps the finger through the same clamp, so dragged
     * along a wrapped line past its end it stops before the line's last character — but there the
     * clamp is a position the user can see and may want (a selection that begins WITH that
     * character; the handle is drawn before it), while the offset after the character is the
     * next line's first, which the platform reaches and draws when the handle is dropped at that
     * line's start. Nothing is unreachable, unlike the end handle, whose "whole line" offset is
     * drawn on the next line. Moving a start from the clamp to the line end would also take away
     * the only way to begin a selection with the line's last character.
     */
    fun endMovedAlone(prevStart: Int, prevEnd: Int, selStart: Int, selEnd: Int): Boolean =
        selStart == prevStart && selEnd != prevEnd && selEnd > selStart

    /**
     * Whitespace hangs past the line's edge (a no-break space included) and a line or paragraph
     * break ends the line: the offset before either is already right after the visible text.
     */
    private fun hangsOrBreaks(c: Char): Boolean = Character.isWhitespace(c) || Character.isSpaceChar(c)
}
