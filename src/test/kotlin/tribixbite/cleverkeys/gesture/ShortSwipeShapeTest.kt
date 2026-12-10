package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/**
 * [ShortSwipeShape]: the word/flick separator of fix A (docs/audit/2026-12-10-short-swipe-subkey-audit.md,
 * section 6). Key centres on the audit's 108 x 160 px grid: t (486, 80), h (594, 240),
 * e (270, 80), w (162, 80), r (378, 80), y (594, 80), p (1026, 80), o (918, 80), l (972, 240).
 */
class ShortSwipeShapeTest {

    private fun measure(points: List<Pair<Float, Float>>, end: Pair<Float, Float> = points.last()) =
        ShortSwipeShape.measure(points.size, { points[it].first }, { points[it].second },
            points.first().first, points.first().second, end.first, end.second)

    private val t = 486f to 80f
    private val h = 594f to 240f
    private val e = 270f to 80f
    private val w = 162f to 80f
    private val r = 378f to 80f
    private val y = 594f to 80f
    private val p = 1026f to 80f
    private val o = 918f to 80f
    private val l = 972f to 240f

    /** Linear interpolation through [waypoints], [perSegment] samples per segment. */
    private fun through(vararg waypoints: Pair<Float, Float>, perSegment: Int = 10): List<Pair<Float, Float>> {
        val out = arrayListOf(waypoints.first())
        for ((a, b) in waypoints.toList().zipWithNext()) {
            for (i in 1..perSegment) {
                val f = i.toFloat() / perSegment
                out += (a.first + (b.first - a.first) * f) to (a.second + (b.second - a.second) * f)
            }
        }
        return out
    }

    @Test
    fun the_isWordShaped_byBend() {
        val m = measure(through(t, h, e))
        assertThat(m.bend).isWithin(0.01f).of(0.74f)
        assertThat(m.isWordShaped).isTrue()
    }

    @Test
    fun pool_isWordShaped_byBend() {
        val m = measure(through(p, o, l))
        assertThat(m.bend).isWithin(0.01f).of(0.60f)
        assertThat(m.isWordShaped).isTrue()
    }

    /** w, e, r, back to e: a straight line that runs a full chord past the release. */
    @Test
    fun were_isWordShaped_byOvershoot() {
        val m = measure(through(w, e, r, e))
        assertThat(m.bend).isWithin(0.001f).of(0f)
        assertThat(m.overshoot).isWithin(0.01f).of(1.0f)
        assertThat(m.isWordShaped).isTrue()
    }

    @Test
    fun they_isWordShaped() {
        val m = measure(through(t, h, e, y))
        assertThat(m.bend).isWithin(0.01f).of(1.48f)
        assertThat(m.overshoot).isWithin(0.01f).of(2.0f)
        assertThat(m.isWordShaped).isTrue()
    }

    @Test
    fun aStraightStroke_isNotWordShaped() {
        val m = measure(through(t, t.first + 100f to t.second - 70f))
        assertThat(m.bend).isWithin(0.001f).of(0f)
        assertThat(m.overshoot).isWithin(0.001f).of(0f)
        assertThat(m.isWordShaped).isFalse()
    }

    /** A flick bowed sideways by 15 % of its length at the middle: bend 0.15. */
    @Test
    fun aFifteenPercentBow_isNotWordShaped() {
        val length = 120f
        val pts = (0..20).map { j ->
            val f = j / 20f
            (t.first + length * f) to (t.second + 0.15f * length * sin(PI * f).toFloat())
        }
        val m = measure(pts)
        assertThat(m.bend).isWithin(0.005f).of(0.15f)
        assertThat(m.isWordShaped).isFalse()
    }

    /** A flick that hooks straight back 20 % of its length before the lift: overshoot 0.25. */
    @Test
    fun aTwentyPercentHook_isNotWordShaped() {
        val end = t.first + 120f to t.second
        val pts = through(t, end) + listOf(end.first - 24f to end.second)
        val m = measure(pts)
        assertThat(m.overshoot).isWithin(0.005f).of(0.25f)
        assertThat(m.isWordShaped).isFalse()
    }

    /** A path that starts by moving backwards (behind the touch-down) counts as overshoot too. */
    @Test
    fun travelBehindTheStart_countsAsOvershoot() {
        val m = measure(through(t, t.first - 80f to t.second, t.first + 100f to t.second))
        assertThat(m.overshoot).isWithin(0.005f).of(0.8f)
        assertThat(m.isWordShaped).isTrue()
    }

    /** The thresholds are inclusive. */
    @Test
    fun theThresholdsAreInclusive() {
        assertThat(ShortSwipeShape.Measure(ShortSwipeShape.WORD_BEND_RATIO, 0f).isWordShaped).isTrue()
        assertThat(ShortSwipeShape.Measure(0f, ShortSwipeShape.WORD_OVERSHOOT_RATIO).isWordShaped).isTrue()
        assertThat(ShortSwipeShape.Measure(0.29f, 0.59f).isWordShaped).isFalse()
    }

    /** A release on the touch-down point has no chord: no shape, never word-shaped, no NaN. */
    @Test
    fun aZeroLengthChord_isHandled() {
        val m = measure(through(t, h, t), end = t)
        assertThat(m).isEqualTo(ShortSwipeShape.Measure.NONE)
        assertThat(m.isWordShaped).isFalse()
    }

    @Test
    fun noSamples_isHandled() {
        val m = ShortSwipeShape.measure(0, { 0f }, { 0f }, 0f, 0f, 10f, 0f)
        assertThat(m).isEqualTo(ShortSwipeShape.Measure.NONE)
    }
}
