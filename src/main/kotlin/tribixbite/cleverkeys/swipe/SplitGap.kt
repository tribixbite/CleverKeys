package tribixbite.cleverkeys.swipe

import tribixbite.cleverkeys.KeyboardSplit
import tribixbite.cleverkeys.a11y.KeyboardGeometry
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToLong

/**
 * The gap of a split keyboard in view px ([KeyboardSplit]), and what the swipe engines do with it.
 *
 * Both engines compare a swipe with keys that lie side by side: the CTC encoder learned from such
 * keyboards, and the geometric one scores distances. On a split keyboard the finger spends part of
 * the swipe over nothing. So an engine decodes the keyboard CLOSED: the keys of the right half
 * ([closeKeys]) and the trace ([closeTrace]) move back by the gap, and what is left is exactly the
 * keyboard in one piece, which is what the split one was cut from (`KeyboardSplitter`).
 */
internal class SplitGap(val start: Float, val end: Float) {

    val width: Float get() = end - start
    private val middle: Float get() = (start + end) / 2f

    /**
     * [rects] on the closed keyboard, index by index; null for the second copy of a key that is on
     * both halves, which lands on the first.
     */
    fun closeKeys(rects: List<KeyboardGeometry.KeyRect>): List<KeyboardGeometry.KeyRect?> = rects.map { rect ->
        val b = rect.bounds
        val closed = when {
            // Over the whole gap: the space bar.
            b.left < start && b.right > end -> b.copy(right = b.right - width)
            (b.left + b.right) / 2f < middle -> b
            else -> b.copy(left = b.left - width, right = b.right - width)
        }
        // Only a copy reaches into the gap from the right.
        val isCopy = closed !== b && b.left < end && rects.any {
            it !== rect && it.kv == rect.kv && it.bounds.top == b.top && abs(it.bounds.left - closed.left) < SAME_PLACE_PX
        }
        if (isCopy) null else rect.copy(bounds = closed)
    }

    /** A trace in view px with one timestamp (ms) per point. */
    class Trace(val x: FloatArray, val y: FloatArray, val t: LongArray)

    /** [x] on the closed keyboard; anywhere inside the gap is the seam between the halves. */
    private fun close(x: Float): Float = when {
        x <= start -> x
        x >= end -> x - width
        else -> start
    }

    /**
     * The trace on the closed keyboard. Where the finger crossed from one half to the other, the
     * samples over the gap are dropped and the time of the crossing shrinks with its length, so
     * the finger keeps its speed; without that it would seem to stop at the seam, on T, G or V.
     * A finger that only strayed into the gap and came back keeps its samples, at the seam. The
     * first and the last sample count for the nearer half: G and V reach into the gap, and a swipe
     * may well begin or end there.
     */
    fun closeTrace(x: FloatArray, y: FloatArray, t: LongArray): Trace {
        val n = x.size
        val outX = FloatArray(n)
        val outY = FloatArray(n)
        val outT = LongArray(n)
        var size = 0
        var cut = 0L // ms removed so far
        fun side(i: Int): Int = when {
            x[i] <= start -> -1
            x[i] >= end -> 1
            i == 0 || i == n - 1 -> if (x[i] < middle) -1 else 1
            else -> 0
        }
        fun add(i: Int) {
            outX[size] = close(x[i])
            outY[size] = y[i]
            outT[size] = t[i] - cut
            size++
        }
        var last = -1 // the last sample on a half
        for (i in 0 until n) {
            val s = side(i)
            if (s == 0) continue
            if (last >= 0) {
                if (side(last) == s) {
                    for (j in last + 1 until i) add(j)
                } else {
                    var length = 0f
                    for (j in last + 1..i) length += hypot(x[j] - x[j - 1], y[j] - y[j - 1])
                    val closed = hypot(close(x[i]) - close(x[last]), y[i] - y[last])
                    val elapsed = t[i] - t[last]
                    val kept = if (length > 0f) (elapsed * (closed / length).coerceAtMost(1f)).roundToLong() else elapsed
                    cut += elapsed - kept.coerceIn(minOf(1L, elapsed), maxOf(1L, elapsed))
                }
            }
            add(i)
            last = i
        }
        return Trace(outX.copyOf(size), outY.copyOf(size), outT.copyOf(size))
    }

    companion object {
        private const val SAME_PLACE_PX = 1f

        /** The gap of a keyboard shown with [params], or null when it is in one piece. */
        fun of(split: KeyboardSplit?, params: KeyboardGeometry.Params): SplitGap? {
            if (split == null) return null
            val start = params.marginLeft + split.cut * params.keyWidth
            return SplitGap(start, start + split.gap * params.keyWidth)
        }
    }
}
