package tribixbite.cleverkeys.clipboard

/**
 * Where Home and End take the caret in the clipboard pane's inline editor (pure). Maintainer
 * decision D7, 2026-12-01: "Home/End go to the start/end of the VISUAL line, like an Android text
 * field", with or without Shift. Before, they went to the ends of the logical line, which in an
 * entry without a line break (a URL that wraps over four lines) is the whole entry (Note10+ and
 * Saga .83, r46).
 *
 * One rule differs from the platform's on purpose. `Selection.moveToRightEdge` takes End to
 * `getLineEnd(line) - 1` on every line but the last: right after the visible text where the line
 * ends with a space or a line break, but BEFORE the last character where the line wraps inside a
 * word (a URL, a long word, CJK), the same clamp a tap gets there ([SoftWrapTap]). Here End on
 * such a line goes AFTER its last character ([Target.endOfWrappedLine]).
 *
 * That offset is also the next line's first, and TextView (no caret affinity) draws the caret
 * there. `Layout.getLineForOffset` says "next line" too, so a second End would walk on to the next
 * line's end and Home would not move. `ClipboardHistoryView` therefore remembers that the caret is
 * the END of the line above for as long as the selection stays the one End left (or the one a
 * tap at that line's end left, [touchLeftLineEnd]) and no new touch begins, and asks [lineOf]
 * which line the caret belongs to: End again stays, Home returns to that line's start, up and
 * down leave from that line.
 *
 * Start and end are LOGICAL (the line's first and last offsets), also in a right-to-left
 * paragraph, where the platform's Home goes to the line's left edge, its logical end.
 */
object ClipboardEditLineJump {

    /**
     * One laid-out line, as `ClipboardHistoryView` reads it from the field's Layout.
     *
     * @property start `Layout.getLineStart(line)`.
     * @property end `Layout.getLineEnd(line)`: the first offset NOT on this line; on a line that
     *   is not the last it is the next line's first offset.
     * @property isLast the field's last line.
     * @property lastChar the line's last character, `text[end - 1]`; null for an empty line.
     */
    data class Line(val start: Int, val end: Int, val isLast: Boolean, val lastChar: Char?)

    /**
     * Where a key takes the caret (or the selection's free end).
     *
     * @property offset the new offset.
     * @property endOfWrappedLine [offset] is the end of a line that wraps inside a word, so it is
     *   also the next line's first offset: the caller must remember which of the two it means.
     */
    data class Target(val offset: Int, val endOfWrappedLine: Boolean)

    /** Home: the line's first offset. */
    fun home(line: Line): Target = Target(line.start, endOfWrappedLine = false)

    /**
     * End: after the line's last visible character. The last line ends where the text does; a
     * line that ends with a line break or with whitespace (which hangs past the edge) ends before
     * that character, as in the platform; a line that wraps inside a word ends after its last
     * character.
     */
    fun end(line: Line): Target {
        val last = line.lastChar
        if (line.isLast || last == null || line.end <= line.start) return Target(line.end, endOfWrappedLine = false)
        if (hangsOrBreaks(last)) return Target(line.end - 1, endOfWrappedLine = false)
        return Target(line.end, endOfWrappedLine = true)
    }

    /**
     * The index of the line the offset [head] belongs to, where the Layout says [layoutLine]
     * (`getLineForOffset(head)`, starting at [layoutLineStart]). [heldLineEnd] is the offset the
     * last End key left at a wrapped line's end, while the selection is still that one (null
     * otherwise): a head on it at the very start of a line is the end of the line ABOVE.
     */
    fun lineOf(head: Int, layoutLine: Int, layoutLineStart: Int, heldLineEnd: Int?): Int =
        if (layoutLine > 0 && heldLineEnd != null && head == heldLineEnd && head == layoutLineStart) layoutLine - 1
        else layoutLine

    /**
     * Whether a touch that ended on layout line [touchLine] left the collapsed caret [caret] at
     * the END of the line above its Layout line ([caretLine], starting at [caretLineStart]): the
     * caret is that line's first offset, the text wrapped there inside a word ([charBefore] is
     * neither whitespace nor a break) and the finger was on the line above. That is what a tap or
     * a caret drag at a wrapped line's end produces (`SoftWrapTap`); a tap at the start of the
     * caret's own line gives the same offset and is NOT a line end.
     */
    fun touchLeftLineEnd(caret: Int, caretLine: Int, caretLineStart: Int, touchLine: Int, charBefore: Char): Boolean =
        caretLine > 0 && caret == caretLineStart && touchLine == caretLine - 1 && !hangsOrBreaks(charBefore)

    /** The same test as `SoftWrapTap`: whitespace hangs past the edge, a break ends the line. */
    private fun hangsOrBreaks(c: Char): Boolean = Character.isWhitespace(c) || Character.isSpaceChar(c)
}
