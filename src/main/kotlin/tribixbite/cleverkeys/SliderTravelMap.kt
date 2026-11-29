package tribixbite.cleverkeys

/**
 * Where a slider gesture (the space-bar caret slider, [Pointers.Sliding]) has taken its value, as
 * a function of where the finger is, so a finger that comes back to a point brings the value back
 * to what it was there.
 *
 * The slider speeds up with the finger ([Pointers.Sliding]'s speed gain): ground covered for the
 * first time counts [moveTo]'s `gain` times. Before 2026-11-29 every move was multiplied by the
 * gain of the moment, so the way back counted at a different rate from the way out, and the caret
 * did not return to its start (Pixel 8 Pro r32: caret 40, slide left and back → 50). Here the gain
 * applies only to new ground; ground the finger has covered before maps back to the value it had
 * there (a monotone, piecewise-linear map from finger travel to slider travel, extended at either
 * end as the finger goes further than before).
 *
 * Positions are in pixels along the slide (positive in the slide's first direction); 0 is where
 * the slider took over. Pure JVM; one instance per slide.
 */
internal class SliderTravelMap {

    /** Finger travel at the map's points, ascending; [values] holds the slider travel there. */
    private var positions = FloatArray(INITIAL_CAPACITY)
    private var values = FloatArray(INITIAL_CAPACITY)
    private var size = 1 // the origin: (0, 0)

    /**
     * The slider travel for the finger at [position], having come from the previous [moveTo] (or
     * the origin). Ground beyond the furthest point reached on either side extends the map by
     * [gain] slider pixels per finger pixel; ground already covered reads the map.
     */
    fun moveTo(position: Float, gain: Float): Float {
        val first = positions[0]
        val last = positions[size - 1]
        return when {
            position > last -> values[size - 1].plus((position - last) * gain).also { append(position, it) }
            position < first -> values[0].minus((first - position) * gain).also { prepend(position, it) }
            else -> valueAt(position)
        }
    }

    /** Linear interpolation inside the covered range [positions] (binary search for the segment). */
    private fun valueAt(position: Float): Float {
        var lo = 0
        var hi = size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (positions[mid] <= position) lo = mid else hi = mid
        }
        val p0 = positions[lo]
        val p1 = positions[hi]
        if (p1 == p0) return values[lo]
        return values[lo] + (values[hi] - values[lo]) * (position - p0) / (p1 - p0)
    }

    private fun append(position: Float, value: Float) {
        ensureCapacity()
        positions[size] = position
        values[size] = value
        size++
    }

    private fun prepend(position: Float, value: Float) {
        ensureCapacity()
        System.arraycopy(positions, 0, positions, 1, size)
        System.arraycopy(values, 0, values, 1, size)
        positions[0] = position
        values[0] = value
        size++
    }

    private fun ensureCapacity() {
        if (size < positions.size) return
        positions = positions.copyOf(size * 2)
        values = values.copyOf(size * 2)
    }

    private companion object {
        /** About two seconds of moves at 60 Hz before the first growth. */
        const val INITIAL_CAPACITY = 128
    }
}
