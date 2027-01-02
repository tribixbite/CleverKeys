package tribixbite.cleverkeys.a11y

import tribixbite.cleverkeys.KeyValue
import tribixbite.cleverkeys.KeyboardData
import tribixbite.cleverkeys.KeyboardSplit

/**
 * Pure-JVM keyboard hit-test geometry, extracted verbatim from
 * `Keyboard2View.getRowAtPosition` + `getKeyAtPosition` so that touch/swipe
 * hit-testing and the TalkBack virtual-view tree share ONE source of truth.
 *
 * Kept Android-free (no `android.graphics.Rect`) so it can be unit-tested on the
 * JVM: bounds are carried by [KeyBounds] (Float edges), the caller converts to a
 * `Rect` when populating an `AccessibilityNodeInfo`.
 *
 * ## Which geometry?
 * This uses the **hit-test cell geometry** — full `key.width * keyWidth` cells,
 * y measured from [Params.marginTop] (`_config.marginTop`), x from
 * [Params.marginLeft] (`maxOf(config.margin_left, insetsLeft)`). This is the
 * *tappable* area, NOT the visual-inset cells `onDraw` renders (which shrink by
 * `tc.margin_left`/`tc.horizontal_margin`). Accessibility bounds must equal the
 * area a user's tap actually lands on, so we deliberately do NOT reuse the
 * `onDraw` insets here.
 */
object KeyboardGeometry {

    /**
     * Layout parameters that vary per measure pass. Sourced by the view from
     * `_config.marginTop`, `maxOf(config.margin_left, insetsLeft)`, `_keyWidth`,
     * and `_tc.row_height`. Passing them in keeps this object stateless & pure.
     *
     * @param keyWidth width of one relative key-width unit, in px (`_keyWidth`).
     * @param rowHeight height of one relative row-height unit, in px (`tc.row_height`).
     * @param marginTop top offset of the first row, in px (`_config.marginTop`).
     *   NOTE: this is the raw config margin, NOT `tc.margin_top` (which adds
     *   `vertical_margin/2`) — the hit-tester uses the raw value.
     * @param marginLeft left offset of the first key in each row, in px
     *   (`maxOf(config.margin_left, insetsLeft)`). NOT `tc.margin_left`.
     */
    data class Params(
        val keyWidth: Float,
        val rowHeight: Float,
        val marginTop: Float,
        val marginLeft: Float,
    )

    /** Float-edged bounds of one virtual key cell (hit-test geometry). */
    data class KeyBounds(val left: Float, val top: Float, val right: Float, val bottom: Float)

    /**
     * One virtual view: its flat row-major id, the underlying layout [Key], and
     * its hit-test [bounds]. [kv] is the key's primary value (`key.keys[0]`),
     * carried for convenience; it may be null for placeholder cells (which
     * [computeKeyRects] excludes, so [kv] is non-null in produced rects).
     */
    data class KeyRect(
        val virtualId: Int,
        val key: KeyboardData.Key,
        val kv: KeyValue,
        val bounds: KeyBounds,
    )

    /**
     * The key at [tx],[ty], or null if outside the keyboard.
     *
     * VERBATIM transplant of `Keyboard2View.getRowAtPosition` +
     * `getKeyAtPosition`, including all three slop rules and the a/l-row special
     * case. Do not "clean up" — the exact behaviour is depended on by every
     * user's tap AND swipe hit-testing (swipe tracing calls this per point).
     *
     *  - left-of-row slop: if `tx < marginLeft` and the row has an 'a' key,
     *    return 'a' (extends 'a''s zone to the left margin); any other row gives its first key
     *    (2026-12-27; it was null, so touches at the left screen edge did nothing).
     *  - gap slop: if `tx < xRight` for a key, return that key (the gap before a
     *    key belongs to it). The gap of a split keyboard is shared instead: its near half belongs
     *    to the key on its left, so a tap just past `t` does not type `y` from the other half.
     *  - right slop: if past the last key's right edge, return the last key.
     *  - top slop: the `margin_top` band above the first row (`0 <= ty < marginTop`) belongs to
     *    the first row (2026-12-20).
     */
    fun keyAt(keyboard: KeyboardData, params: Params, tx: Float, ty: Float): KeyboardData.Key? =
        keyAt(keyboard.rows, params, tx, ty, keyboard.split)

    /**
     * [keyAt] operating directly on a row list. `internal` so the pure-JVM
     * geometry test can drive it with hand-built [KeyboardData.Row]s without
     * needing an Android XML parser to construct a full [KeyboardData].
     */
    internal fun keyAt(
        rows: List<KeyboardData.Row>,
        params: Params,
        tx: Float,
        ty: Float,
        split: KeyboardSplit? = null,
    ): KeyboardData.Key? {
        val row = rowAt(rows, params, ty)
        // Mirrors getKeyAtPosition: uses the passed-in marginLeft (which the view
        // computes dynamically as maxOf(config.margin_left, insetsLeft) to avoid a
        // stale _marginLeft from a delayed onMeasure).
        var x = params.marginLeft

        if (row == null) {
            return null
        }

        // Check if this row contains 'a' and 'l' keys (middle letter row in QWERTY)
        val hasAAndLKeys = rowContainsAAndL(row)
        var aKey: KeyboardData.Key? = null
        var lKey: KeyboardData.Key? = null

        if (hasAAndLKeys) {
            // Find the 'a' and 'l' keys in this row
            for (key in row.keys) {
                if (isCharacterKey(key, 'a')) aKey = key
                if (isCharacterKey(key, 'l')) lKey = key
            }
        }

        // Check if touch is before the first key and we have 'a' key - extend its touch zone
        if (tx < x && aKey != null) {
            return aKey
        }

        // The margin left of any other row belongs to its first key, as the one on the right belongs
        // to the last: it returned null, so a tap or a swipe that began there was ignored whole.
        if (tx < x) {
            return row.keys.firstOrNull()
        }

        for ((index, key) in row.keys.withIndex()) {
            val xLeft = x + key.shift * params.keyWidth
            val xRight = xLeft + key.width * params.keyWidth

            if (index > 0 && tx < zoneLeft(x, xLeft, params, split)) {
                return row.keys[index - 1]
            }
            // GAP FIX: If touch is in the gap before this key (xLeft),
            // consider it part of this key for swiping purposes.
            if (tx < xRight) {
                return key
            }
            x = xRight
        }

        // GAP FIX: If we reached here, tx > last key's right edge.
        // Return the last key in the row to handle right-margin slop.
        if (row.keys.isNotEmpty()) {
            return row.keys[row.keys.size - 1]
        }

        return null
    }

    /**
     * Where the touch zone of a key starts: at [gapLeft], the right edge of the key before it, so
     * that the gap is its own; or at the middle of the gap when that is the [split] keyboard's.
     */
    private fun zoneLeft(gapLeft: Float, keyLeft: Float, params: Params, split: KeyboardSplit?): Float {
        if (split == null) return gapLeft
        val middle = params.marginLeft + split.middle * params.keyWidth
        return if (middle > gapLeft && middle < keyLeft) (gapLeft + keyLeft) / 2f else gapLeft
    }

    /**
     * Verbatim transplant of `Keyboard2View.getRowAtPosition`. The a/l special
     * case lives in [keyAt]; row selection itself only needs the y walk.
     */
    private fun rowAt(rows: List<KeyboardData.Row>, params: Params, ty: Float): KeyboardData.Row? {
        var y = params.marginTop

        if (ty < y) {
            // The `margin_top` band (3 dp) above the first row is inside the view and belongs to
            // that row. It used to return null, and a DOWN there found no key, so Keyboard2View
            // ignored the whole touch: a swipe starting at the top edge of the q-row typed nothing
            // (cross-keyboard bench pilot, 2026-12-20, replayed `I've`;
            // docs/eval/2026-12-20-bench-pilot-swipe-misses.md). Above the view (a finger that slid
            // up past the keyboard mid-swipe) is still no row.
            return if (ty >= 0f) rows.firstOrNull() else null
        }

        for (row in rows) {
            val rowBottom = y + (row.shift + row.height) * params.rowHeight

            if (ty < rowBottom) {
                return row
            }
            y = rowBottom
        }

        return null
    }

    /**
     * Hit-test cell rects for every non-placeholder key, in row-major order.
     * The list index equals each rect's [KeyRect.virtualId], so the a11y helper
     * can assign stable flat ids from a single walk.
     *
     * Geometry matches [keyAt] exactly (same x/y accumulation), so a
     * `keyAt(center)` lookup always resolves back to the rect's key. Placeholder
     * cells (`key.keys[0] == null`) advance the x cursor but produce NO rect and
     * do NOT consume a virtual id.
     */
    fun computeKeyRects(keyboard: KeyboardData, params: Params): List<KeyRect> =
        computeKeyRects(keyboard.rows, params)

    /**
     * [computeKeyRects] operating directly on a row list. `internal` for the
     * same pure-JVM testability reason as [keyAt].
     */
    internal fun computeKeyRects(rows: List<KeyboardData.Row>, params: Params): List<KeyRect> {
        val rects = ArrayList<KeyRect>()
        var y = params.marginTop
        var virtualId = 0

        for (row in rows) {
            val yTop = y + row.shift * params.rowHeight
            val yBottom = y + (row.shift + row.height) * params.rowHeight
            var x = params.marginLeft

            for (key in row.keys) {
                val xLeft = x + key.shift * params.keyWidth
                val xRight = xLeft + key.width * params.keyWidth

                val kv = key.keys[0]
                if (kv != null) {
                    rects.add(
                        KeyRect(
                            virtualId = virtualId++,
                            key = key,
                            kv = kv,
                            bounds = KeyBounds(xLeft, yTop, xRight, yBottom),
                        )
                    )
                }
                x = xRight
            }

            y = yBottom
        }

        return rects
    }

    /**
     * The bounds of [key] (by identity) on [keyboard], or null when it is not on it: the same
     * rect math as [computeKeyRects]. For the short-swipe containment measure
     * (ShortSwipeContainment), which needs the starting key's own box.
     */
    fun keyBounds(keyboard: KeyboardData, params: Params, key: KeyboardData.Key): KeyBounds? =
        keyBounds(keyboard.rows, params, key)

    /** [keyBounds] on a row list; `internal` for pure-JVM tests, as [keyAt]. */
    internal fun keyBounds(rows: List<KeyboardData.Row>, params: Params, key: KeyboardData.Key): KeyBounds? {
        var y = params.marginTop
        for (row in rows) {
            val yTop = y + row.shift * params.rowHeight
            val yBottom = y + (row.shift + row.height) * params.rowHeight
            var x = params.marginLeft
            for (k in row.keys) {
                val xLeft = x + k.shift * params.keyWidth
                val xRight = xLeft + k.width * params.keyWidth
                if (k === key) return KeyBounds(xLeft, yTop, xRight, yBottom)
                x = xRight
            }
            y = yBottom
        }
        return null
    }

    /**
     * Finite TalkBack ownership entries matching [keyAt]'s first-match slop rules.
     * Entries are row-major and may overlap when an a/l row has a real key before `a`: `a` owns
     * the left-edge slop, while the earlier key keeps its physical cell, and the helper resolves
     * the overlap with the same row-major first match as [keyAt].
     * Physical key rectangles remain available through [computeKeyRects] for swipe-model centers.
     */
    fun computeAccessibilityKeyRects(
        keyboard: KeyboardData,
        params: Params,
        hostWidth: Float,
    ): List<KeyRect> = computeAccessibilityKeyRects(keyboard.rows, params, hostWidth, keyboard.split)

    internal fun computeAccessibilityKeyRects(
        rows: List<KeyboardData.Row>,
        params: Params,
        hostWidth: Float,
        split: KeyboardSplit? = null,
    ): List<KeyRect> {
        require(hostWidth >= 0f) { "hostWidth must be non-negative" }
        val rects = ArrayList<KeyRect>()
        var y = params.marginTop
        var virtualId = 0
        for ((rowIndex, row) in rows.withIndex()) {
            val yBottom = y + (row.shift + row.height) * params.rowHeight
            // The first row owns the margin_top band in [keyAt] (rowAt), so its TalkBack rects
            // start at the view top too.
            val rowTop = if (rowIndex == 0) 0f else y
            var x = params.marginLeft
            val extendLeftToEdge = rowContainsAAndL(row)
            for ((index, key) in row.keys.withIndex()) {
                val physicalLeft = x + key.shift * params.keyWidth
                val physicalRight = physicalLeft + key.width * params.keyWidth
                val kv = key.keys[0]
                if (kv != null) {
                    // The left margin: `a`'s in an a/l row, else the first key's, as in [keyAt].
                    val ownsLeftMargin = if (extendLeftToEdge) isCharacterKey(key, 'a') else index == 0
                    val left = when {
                        ownsLeftMargin -> 0f
                        index == 0 -> x
                        else -> zoneLeft(x, physicalLeft, params, split)
                    }
                    val next = row.keys.getOrNull(index + 1)
                    val right = if (next == null) hostWidth else {
                        // This key's own right edge, or the middle of the split keyboard's gap.
                        zoneLeft(physicalRight, physicalRight + next.shift * params.keyWidth, params, split)
                    }
                    val boundedLeft = left.coerceIn(0f, hostWidth)
                    val boundedRight = right.coerceIn(0f, hostWidth)
                    if (boundedRight > boundedLeft && yBottom > rowTop) {
                        rects.add(
                            KeyRect(
                                virtualId++, key, kv,
                                KeyBounds(boundedLeft, rowTop, boundedRight, yBottom),
                            )
                        )
                    }
                }
                x = physicalRight
            }
            y = yBottom
        }
        return rects
    }

    // ── helpers (verbatim from Keyboard2View) ────────────────────────────────

    /** Check if this row contains both 'a' and 'l' keys (the middle QWERTY row). */
    private fun rowContainsAAndL(row: KeyboardData.Row): Boolean {
        var hasA = false
        var hasL = false
        for (key in row.keys) {
            if (isCharacterKey(key, 'a')) hasA = true
            if (isCharacterKey(key, 'l')) hasL = true
            if (hasA && hasL) return true
        }
        return false
    }

    /** Check if a key represents the specified character. */
    private fun isCharacterKey(key: KeyboardData.Key, character: Char): Boolean {
        val kv = key.keys[0] ?: return false
        return kv.getKind() == KeyValue.Kind.Char && kv.getChar() == character
    }
}
