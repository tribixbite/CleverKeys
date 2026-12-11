package tribixbite.cleverkeys

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * How much of a short gesture's path lies inside the key it started on: the "path containment"
 * measure (maintainer proposal, 2026-12-10; docs/audit/2026-12-10-swipe-robustness-and-settings-audit.md
 * F2). Pure and android-free, so it is tested on the plain JVM (`ShortSwipeContainmentTest`).
 *
 * The proposal: a gesture may take a subkey only when more than a share of its path lies inside
 * its starting key, so that a straight stroke to another letter ("see" on a layout with a subkey
 * north of every letter) is a word. Measured on 98,695 real word swipes and synthetic deliberate
 * flicks (`scripts/swipe_settings_sweep.py containment`), it does not separate the two: a
 * straight two-letter stroke and an overshooting flick of the same length are the same stroke,
 * so containment acts as a length cap. At every share and margin that keeps deliberate flicks of
 * up to 170 px within one point of today, it rescues none of the 22 lost "see" swipes and at most
 * 3 of the 15 "by"; at 50 % with no margin it rescues 16 and 14 but loses 25 to 38 % of
 * 110-170 px flicks and 48 to 64 % of 170-260 px ones. So it does NOT decide anything:
 * [ShortSwipeShape] stays the only word rule in the short-swipe zone. [Pointers] logs the share in
 * debug builds next to the shape measures, so recordings of real flicks can settle the threshold
 * (the open question in the audit) without another build.
 *
 * ## Measure
 *
 * [shareInside]: the length of the path inside the key's bounds, grown by a margin on every side,
 * over the path's length. By LENGTH, not by sample count, so the answer does not depend on the
 * touch panel's rate or on where the finger slowed down. The path is the touch-down point, the
 * recognizer's accepted samples, and the release point.
 */
object ShortSwipeContainment {

    /** The margin the debug log reports alongside the bare key, in key widths. */
    const val LOG_MARGIN_KEY_WIDTHS = 0.20f

    /**
     * Share (0..1) of the polyline through [count] points read via [xAt]/[yAt] whose length lies
     * inside the box ([left], [top], [right], [bottom]) grown by [margin] px on every side. A path
     * with no length (a single point, or every point the same) counts as entirely inside: it never
     * left the key. Each segment is clipped to the box (Liang-Barsky), so a segment crossing the
     * edge contributes exactly its inside part.
     */
    fun shareInside(
        count: Int,
        xAt: (Int) -> Float,
        yAt: (Int) -> Float,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        margin: Float,
    ): Float {
        val l = left - margin
        val t = top - margin
        val r = right + margin
        val b = bottom + margin
        var total = 0.0
        var inside = 0.0
        for (i in 1 until count) {
            val ax = xAt(i - 1).toDouble()
            val ay = yAt(i - 1).toDouble()
            val dx = xAt(i) - ax
            val dy = yAt(i) - ay
            val seg = sqrt(dx * dx + dy * dy)
            if (!(seg > 0.0)) continue
            total += seg
            val clipped = clipFraction(ax, ay, dx, dy, l.toDouble(), t.toDouble(), r.toDouble(), b.toDouble())
            inside += seg * clipped
        }
        return if (total > 0.0) (inside / total).toFloat() else 1f
    }

    /**
     * Fraction (0..1) of the segment from ([ax], [ay]) along ([dx], [dy]) that lies inside the box
     * [l]..[r] x [t]..[b]: Liang-Barsky parametric clipping.
     */
    private fun clipFraction(ax: Double, ay: Double, dx: Double, dy: Double, l: Double, t: Double, r: Double, b: Double): Double {
        var t0 = 0.0
        var t1 = 1.0
        // Each edge: p * u <= q along the segment parameter u.
        val ps = doubleArrayOf(-dx, dx, -dy, dy)
        val qs = doubleArrayOf(ax - l, r - ax, ay - t, b - ay)
        for (k in 0 until 4) {
            val p = ps[k]
            val q = qs[k]
            if (p == 0.0) {
                if (q < 0.0) return 0.0 // parallel to this edge and outside it
            } else {
                val u = q / p
                if (p < 0.0) t0 = max(t0, u) else t1 = min(t1, u)
            }
        }
        return if (t1 > t0) t1 - t0 else 0.0
    }
}
