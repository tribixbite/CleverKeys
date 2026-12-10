package tribixbite.cleverkeys

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Shape of a short gesture's path, measured against its CHORD (the straight line from the
 * touch-down point to the release point). Pure and android-free, so it is tested on the plain
 * JVM (`ShortSwipeShapeTest`).
 *
 * Why it exists (docs/audit/2026-12-10-short-swipe-subkey-audit.md, route 1): a word candidate
 * that ends inside the short-swipe zone used to take the subkey of whichever 45° sector the
 * release vector fell in. The eight sectors cover the whole circle, so a "the" that lifted a
 * little high on `e` typed `t`'s north-west `%`, and "were" tilted up typed `w`'s `2`. A
 * deliberate corner flick is a straight stroke; a word of three or more letters is not. Two
 * measures separate them:
 *
 * - [Measure.bend]: the largest perpendicular distance of any sample from the chord, divided by
 *   the chord length. "the" centre to centre: 0.74; "pool": 0.60; a 15 % bowed flick: <= 0.15.
 * - [Measure.overshoot]: the farthest travel along the chord BEYOND the release point, or
 *   BEHIND the touch-down point, divided by the chord length. "were" (w, e, r, back to e): 1.0;
 *   "they": 2.0; a flick that hooks back 20 % of its length before lifting: 0.25.
 *
 * Bend ignores travel along the chord, so a small hook at the end of a flick costs nothing;
 * path-length / displacement does not (a 20 % hook already gives 1.5), which is why that ratio
 * was not used (audit section 6, "Separators considered").
 *
 * Thresholds ([WORD_BEND_RATIO], [WORD_OVERSHOOT_RATIO]) are the audit's, checked on its model
 * (`scripts/short_swipe_route_model.py`): on 98,896 real swipes they turn 151 of 158 candidate
 * subkey outcomes into words, and synthetic deliberate flicks keep their subkey at the as-built
 * rate until they hook back by a third of their length.
 */
object ShortSwipeShape {

    /** Bend (perpendicular deviation / chord) at or above which a path is word-shaped. */
    const val WORD_BEND_RATIO = 0.30f

    /** Overshoot (travel past either chord end / chord) at or above which a path is word-shaped. */
    const val WORD_OVERSHOOT_RATIO = 0.60f

    /** Chords shorter than this (px) have no direction to measure against. */
    private const val MIN_CHORD_PX = 1e-3f

    /**
     * Both ratios for one path. A degenerate chord (release on the touch-down point) yields
     * zeros: there is no direction to deviate from, so the shape gives no word evidence and the
     * caller's other rules decide.
     */
    data class Measure(val bend: Float, val overshoot: Float) {
        /** True when the path is clearly not a straight corner flick: a word swipe. */
        val isWordShaped: Boolean
            get() = bend >= WORD_BEND_RATIO || overshoot >= WORD_OVERSHOOT_RATIO

        companion object {
            /** No measurable shape (zero-length chord or no samples). */
            val NONE = Measure(0f, 0f)
        }
    }

    /**
     * Measures [count] path samples read through [xAt]/[yAt] against the chord from
     * ([startX], [startY]) to ([endX], [endY]). Index-based accessors keep this free of any
     * point class (the recognizer holds `android.graphics.PointF`, tests plain floats).
     */
    fun measure(
        count: Int,
        xAt: (Int) -> Float,
        yAt: (Int) -> Float,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
    ): Measure {
        val cx = endX - startX
        val cy = endY - startY
        val chord = sqrt(cx * cx + cy * cy)
        if (count <= 0 || !(chord > MIN_CHORD_PX)) return Measure.NONE
        // Unit vector along the chord.
        val ux = cx / chord
        val uy = cy / chord
        var maxPerp = 0f
        var maxOver = 0f
        for (i in 0 until count) {
            val rx = xAt(i) - startX
            val ry = yAt(i) - startY
            val along = rx * ux + ry * uy // signed distance along the chord from the start
            val perp = abs(rx * uy - ry * ux) // distance from the chord's line
            maxPerp = max(maxPerp, perp)
            // Beyond the release point (along > chord) or behind the start (along < 0).
            maxOver = max(maxOver, max(along - chord, -along))
        }
        return Measure(maxPerp / chord, maxOver / chord)
    }
}
