package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The path-containment measure (robustness audit 2026-12-10, F2 follow-up): the share of a
 * gesture's path, by length, inside its starting key's box grown by a margin. Pure.
 */
class ShortSwipeContainmentTest {

    /** A 108 x 160 px key at the origin. */
    private val l = 0f; private val t = 0f; private val r = 108f; private val b = 160f

    private fun share(xs: FloatArray, ys: FloatArray, margin: Float = 0f) =
        ShortSwipeContainment.shareInside(xs.size, { xs[it] }, { ys[it] }, l, t, r, b, margin)

    @Test
    fun aPathInsideTheKey_isAllInside() {
        assertThat(share(floatArrayOf(54f, 60f, 70f), floatArrayOf(80f, 70f, 40f))).isWithin(1e-6f).of(1f)
    }

    @Test
    fun aStrokeFromTheCentreToTheNextRowsCentre_isAboutHalfInside() {
        // s to e on the default grid: (54, 80) to (108, -80); the key's top edge is crossed at half.
        assertThat(share(floatArrayOf(54f, 108f), floatArrayOf(80f, -80f))).isWithin(1e-4f).of(0.5f)
    }

    @Test
    fun theMeasureIsByLength_notBySampleCount() {
        // The same 160 px straight stroke up, once in 2 samples and once with 20 extra samples
        // crowded inside the key: the share does not change.
        val sparse = share(floatArrayOf(54f, 54f), floatArrayOf(80f, -80f))
        val ys = FloatArray(22) { if (it < 21) 80f - it * 1f else -80f }
        val dense = share(FloatArray(22) { 54f }, ys)
        assertThat(sparse).isWithin(1e-4f).of(0.5f)
        assertThat(dense).isWithin(1e-4f).of(0.5f)
    }

    @Test
    fun aMargin_countsTheBandAroundTheKeyAsInside() {
        // 80 px inside, 80 px above; a 20 px margin moves 20 px of it inside: 100 of 160.
        assertThat(share(floatArrayOf(54f, 54f), floatArrayOf(80f, -80f), margin = 20f)).isWithin(1e-4f).of(0.625f)
    }

    @Test
    fun segmentsOutsideAndCrossingTheBox_contributeOnlyTheirInsidePart() {
        // Starts left of the key, crosses it horizontally at mid-height, ends right of it: 108 of 300.
        assertThat(share(floatArrayOf(-96f, 204f), floatArrayOf(80f, 80f))).isWithin(1e-4f).of(0.36f)
        // Entirely outside, parallel to an edge.
        assertThat(share(floatArrayOf(-50f, -10f), floatArrayOf(10f, 10f))).isWithin(1e-6f).of(0f)
    }

    @Test
    fun aPathWithNoLength_neverLeftTheKey() {
        assertThat(share(floatArrayOf(54f), floatArrayOf(80f))).isWithin(1e-6f).of(1f)
        assertThat(share(floatArrayOf(54f, 54f), floatArrayOf(80f, 80f))).isWithin(1e-6f).of(1f)
    }
}
