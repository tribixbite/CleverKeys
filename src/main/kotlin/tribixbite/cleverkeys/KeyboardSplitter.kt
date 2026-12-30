package tribixbite.cleverkeys

import tribixbite.cleverkeys.swipe.KeyLetter

/**
 * Where a split keyboard was cut, in key widths from the left edge of its keys: the halves meet
 * at [cut] when the keyboard is in one piece, and everything right of it stands [gap] further
 * right. A repeated middle key ([KeyboardSplitter]) reaches into the gap from both sides, so the
 * empty strip is narrower than [gap] in its row.
 */
data class KeyboardSplit(val cut: Float, val gap: Float) {
    /** The middle of the gap: what is right of it belongs to the right half. */
    val middle: Float get() = cut + gap / 2f

    /** Where a key centred at [x] stands on the keyboard in one piece. */
    fun close(x: Float): Float = if (x < middle) x else x - gap
}

/**
 * Splits a keyboard into two halves for a wide screen (an unfolded phone, a tablet): it is cut in
 * the middle and the halves are moved apart (spec `docs/specs/split-keyboard.md`).
 *
 * It works on any layout after [LayoutModifier] has finished it, so the bottom row, the number row
 * and the extra keys are split too. No key changes its width and no row its offset: H stays half a
 * key right of Y, as on the folded phone. A key that lies across the cut
 *
 * - is stretched over the gap when it is the space bar (or as wide as one);
 * - is on both halves when it types a character and repeated keys are on (G and V on QWERTY, the
 *   colon on a symbol page), which adds a key in the gap and moves nothing;
 * - goes to the half it is more on otherwise, the left one when that is a tie.
 */
object KeyboardSplitter {

    /** The gap and each side margin, as shares of the keyboard's own width. */
    const val GAP_SHARE = 0.2625f
    const val MARGIN_SHARE = 0.04f

    /** Below this width (in keys) a keyboard has too few columns to be worth two halves. */
    private const val MIN_WIDTH = 6f

    /** How much of a key must be on each side of the cut for it to be repeated. */
    private const val MIN_SHARE_PER_SIDE = 0.25f

    /** The empty strip a repeated key must leave between its two copies, in keys. */
    private const val MIN_STRIP = 0.5f

    /** An empty strip this wide at the cut, in every row, means the layout is split already. */
    private const val OWN_GAP = 1f

    private const val EPSILON = 0.01f

    /** The rows of a split keyboard, their total [width] in keys, margins included, and the cut. */
    class SplitRows(val rows: List<KeyboardData.Row>, val width: Float, val split: KeyboardSplit)

    /** [kw] in two halves, or [kw] itself when it is not to be split ([splitRows]). */
    fun split(kw: KeyboardData, repeatMiddleKeys: Boolean): KeyboardData {
        if (kw.split != null) return kw
        val halves = splitRows(kw.rows, kw.keysWidth, repeatMiddleKeys, kw.split_at) ?: return kw
        return kw.splitInto(halves)
    }

    /**
     * [rows], [width] keys wide, in two halves. [at] is the layout's own cut (`split_at`), null for
     * the middle. Null when the keyboard stays whole: `split_at="0"` (or any cut outside it), fewer
     * than [MIN_WIDTH] keys across without a cut of its own, or a layout that is split already.
     */
    fun splitRows(rows: List<KeyboardData.Row>, width: Float, repeatMiddleKeys: Boolean, at: Float?): SplitRows? {
        if (at == null && width < MIN_WIDTH) return null
        val cut = at ?: (width / 2f)
        if (cut <= 0f || cut >= width || hasOwnGap(rows, cut)) return null
        val gap = width * GAP_SHARE
        val margin = width * MARGIN_SHARE
        val halves = rows.map { splitRow(it, cut, gap, margin, repeatMiddleKeys) }
        return SplitRows(halves, width + gap + 2 * margin, KeyboardSplit(cut + margin, gap))
    }

    private fun splitRow(row: KeyboardData.Row, cut: Float, gap: Float, margin: Float, repeat: Boolean): KeyboardData.Row {
        val out = ArrayList<KeyboardData.Key>(row.keys.size + 1)
        var end = 0f // the right edge of the last key placed
        fun place(key: KeyboardData.Key, left: Float, width: Float = key.width) {
            out.add(key.copy(width = width, shift = left - end))
            end = left + width
        }
        forEachCell(row) { key, left, right ->
            // How far the key would reach into the gap on the left half, and on the right one.
            val pastLeft = right - cut
            val pastRight = cut - left
            val least = minOf(pastLeft, pastRight)
            when {
                pastLeft <= EPSILON -> place(key, margin + left)
                pastRight <= EPSILON -> place(key, margin + gap + left)
                isSpace(key) || least > gap / 2f -> place(key, margin + left, key.width + gap)
                repeat && isCharacter(key) && least >= key.width * MIN_SHARE_PER_SIDE && key.width <= gap - MIN_STRIP -> {
                    place(key, margin + left)
                    place(key, margin + gap + left)
                }
                pastLeft <= pastRight + EPSILON -> place(key, margin + left)
                else -> place(key, margin + gap + left)
            }
        }
        return row.copy(keys = out)
    }

    /** Whether every row already leaves [OWN_GAP] at the cut, the space bar's row aside. */
    private fun hasOwnGap(rows: List<KeyboardData.Row>, cut: Float): Boolean {
        var seen = false
        for (row in rows) {
            var leftEnd: Float? = null
            var rightStart: Float? = null
            var spaceOnCut = false
            forEachCell(row) { key, left, right ->
                when {
                    left < cut && right > cut && isSpace(key) -> spaceOnCut = true
                    (left + right) / 2f <= cut -> leftEnd = right
                    rightStart == null -> rightStart = left
                }
            }
            if (spaceOnCut) continue
            val from = leftEnd ?: return false
            val to = rightStart ?: return false
            if (to - from < OWN_GAP) return false
            seen = true
        }
        return seen
    }

    /** Every key of [row] with its left and right edge, in keys. */
    private inline fun forEachCell(row: KeyboardData.Row, action: (key: KeyboardData.Key, left: Float, right: Float) -> Unit) {
        var x = 0f
        for (key in row.keys) {
            val left = x + key.shift
            x = left + key.width
            action(key, left, x)
        }
    }

    private fun isSpace(key: KeyboardData.Key): Boolean =
        key.keys[0]?.let { it.getKind() == KeyValue.Kind.Char && it.getChar() == ' ' } == true

    /** Whether [key] types a character. Shift, Delete and the like are never repeated. */
    private fun isCharacter(key: KeyboardData.Key): Boolean {
        val kv = key.keys[0] ?: return false
        return kv.getKind() == KeyValue.Kind.Char && !kv.getChar().isWhitespace() || KeyLetter.centreLetterOf(kv) != null
    }
}
