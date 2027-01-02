package tribixbite.cleverkeys.swipe

import com.google.common.truth.Truth.assertWithMessage
import org.json.JSONObject
import org.junit.Assume
import org.junit.Test
import tribixbite.cleverkeys.KeyboardData
import tribixbite.cleverkeys.KeyboardSplit
import tribixbite.cleverkeys.KeyboardSplitter
import tribixbite.cleverkeys.a11y.KeyboardGeometry
import tribixbite.cleverkeys.swipe.ctc.CtcAzProjection
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.pow

/**
 * Swipe typing on the split keyboard decodes as well as on the whole one.
 *
 * No swipes recorded on a split keyboard exist, so recorded human ones are moved onto it: the
 * bench's replayed traces (`KbBenchPilotReplayTest`; screen px on a phone's ten-key board), whose
 * words are known. Each letter's nearest sample is found in order, every such sample moves with
 * its key, the samples between two letters move in proportion, and a stretch that got longer
 * (across the gap) also takes longer. The finger's own wobble and its misses stay.
 *
 * Measured 2026-12-30 on the 283 traces of the bench's phone `note` (`raw.tar.xz`), first choice
 * right: 263 on the whole keyboard. Split: 264 without the second G and V, 265 with them, 264 when
 * the farther of the two is swiped. Decoded with the gap left in ([SplitGap] unused): 251, 240 and
 * 245. This test runs the 57 traces committed unpacked.
 */
class SplitKeyboardSwipeReplayTest {

    private data class Gesture(val target: String, val x: FloatArray, val y: FloatArray, val t: LongArray)

    /** The `trace LABEL T X Y ...` lines of the injector scripts, with the word each one spells. */
    private fun gestures(): List<Gesture> {
        val out = ArrayList<Gesture>()
        for (set in listOf("sentences", "contractions", "short", "long")) {
            val targets = HashMap<Int, List<String>>()
            File("$DATA/results-cleverkeys-replay-$set.jsonl").readLines().filter { it.isNotBlank() }.forEach {
                val o = JSONObject(it)
                if (o.has("letters")) targets[o.getInt("i")] = o.getString("letters").split(' ')
            }
            for (line in File("$DATA/raw/cleverkeys-replay-$set-000.inj").readLines().filter { it.startsWith("trace ") }) {
                val p = line.trim().split(Regex("\\s+"))
                val (item, word) = p[1].split('.')
                val target = targets[item.drop(1).toInt()]?.getOrNull(word.drop(1).toInt()) ?: continue
                val n = (p.size - 2) / 3
                out.add(
                    Gesture(
                        target,
                        FloatArray(n) { p[3 + 3 * it].toFloat() },
                        FloatArray(n) { p[4 + 3 * it].toFloat() },
                        LongArray(n) { p[2 + 3 * it].toLong() },
                    )
                )
            }
        }
        return out
    }

    private class Board(val params: KeyboardGeometry.Params, rows: List<KeyboardData.Row>, split: KeyboardSplit? = null) {
        val rects = KeyboardGeometry.computeKeyRects(rows, params)
        val gap = SplitGap.of(split, params)

        fun centres(c: Char): List<Pair<Float, Float>> = rects.filter { KeyLetter.centreLetterOf(it.kv) == c }
            .map { (it.bounds.left + it.bounds.right) / 2f to (it.bounds.top + it.bounds.bottom) / 2f }
    }

    private val rows = LayoutXmlRows.parse(File("src/main/layouts/latn_qwerty_us_gboard_style.xml"))

    /**
     * Moves a swipe over [from] onto [to] (see the class comment), or null for a word it cannot
     * place. A word's G and V are the ones nearer the letter before, or with [farSide] the farther
     * ones.
     */
    private fun transfer(g: Gesture, from: Board, to: Board, farSide: Boolean): Gesture? {
        val word = g.target.filterIndexed { i, c -> i == 0 || c != g.target[i - 1] }
        val n = g.x.size
        if (word.length < 2 || n < word.length || word.any { it !in 'a'..'z' }) return null
        // Which sample is at which letter: a monotonic assignment with the least total distance.
        val src = word.map { from.centres(it).single() }
        val cost = Array(word.length) { DoubleArray(n) { Double.MAX_VALUE } }
        val back = Array(word.length) { IntArray(n) }
        for (l in word.indices) {
            var bestPrev = Double.MAX_VALUE; var bestAt = -1
            for (i in 0 until n) {
                if (l > 0 && i > 0 && cost[l - 1][i - 1] < bestPrev) { bestPrev = cost[l - 1][i - 1]; bestAt = i - 1 }
                val d = hypot((g.x[i] - src[l].first) / from.params.keyWidth, (g.y[i] - src[l].second) / from.params.rowHeight).toDouble().pow(2)
                if (l == 0) { if (i == 0) cost[l][i] = d } else if (bestAt >= 0) { cost[l][i] = d + bestPrev; back[l][i] = bestAt }
            }
        }
        val at = IntArray(word.length)
        at[word.length - 1] = n - 1
        for (l in word.length - 1 downTo 1) at[l - 1] = back[l][at[l]]
        val sx = to.params.keyWidth / from.params.keyWidth
        val sy = to.params.rowHeight / from.params.rowHeight
        // The key of each letter on the split keyboard: G and V may have two.
        val dst = ArrayList<Pair<Float, Float>>()
        for (l in word.indices) {
            val c = to.centres(word[l])
            val near = if (l > 0) dst[l - 1] else word.drop(1).firstNotNullOfOrNull { to.centres(it).singleOrNull() } ?: c[0]
            val sorted = c.sortedBy { abs(it.first - near.first) }
            dst.add(if (farSide) sorted.last() else sorted.first())
        }
        val ox = FloatArray(n); val oy = FloatArray(n)
        for (l in 1 until word.length) {
            val a = at[l - 1]; val b = at[l]
            var total = 0f
            for (i in a + 1..b) total += hypot(g.x[i] - g.x[i - 1], g.y[i] - g.y[i - 1])
            var run = 0f
            for (i in a..b) {
                if (i > a) run += hypot(g.x[i] - g.x[i - 1], g.y[i] - g.y[i - 1])
                val f = if (total > 0f) run / total else 0f
                val dx = (dst[l - 1].first - src[l - 1].first * sx) * (1 - f) + (dst[l].first - src[l].first * sx) * f
                val dy = (dst[l - 1].second - src[l - 1].second * sy) * (1 - f) + (dst[l].second - src[l].second * sy) * f
                ox[i] = g.x[i] * sx + dx; oy[i] = g.y[i] * sy + dy
            }
        }
        val ot = LongArray(n); var clock = 0.0
        for (i in 1 until n) {
            val was = hypot((g.x[i] - g.x[i - 1]) * sx, (g.y[i] - g.y[i - 1]) * sy)
            val now = hypot(ox[i] - ox[i - 1], oy[i] - oy[i - 1])
            val stretch = if (was > 1f && now > was) (now / was).toDouble().pow(0.5) else 1.0
            clock += (g.t[i] - g.t[i - 1]) * stretch
            ot[i] = clock.toLong()
        }
        // A longer segment has the same number of samples: fill in to the phone's ~16 ms.
        val fx = ArrayList<Float>(); val fy = ArrayList<Float>(); val ft = ArrayList<Long>()
        for (i in 0 until n) {
            if (i > 0) {
                val steps = ((ot[i] - ot[i - 1]) / 17).toInt()
                for (s in 1..steps) {
                    val f = s / (steps + 1f)
                    fx.add(ox[i - 1] + (ox[i] - ox[i - 1]) * f); fy.add(oy[i - 1] + (oy[i] - oy[i - 1]) * f)
                    ft.add(ot[i - 1] + ((ot[i] - ot[i - 1]) * f).toLong())
                }
            }
            fx.add(ox[i]); fy.add(oy[i]); ft.add(ot[i])
        }
        return Gesture(g.target, fx.toFloatArray(), fy.toFloatArray(), ft.toLongArray())
    }

    private val az = CharArray(26) { 'a' + it }

    /** How many of [gs] decode to their word first on [board], through the shipped mapping. */
    private fun hits(engine: CtcReplayEngine, board: Board, gs: List<Gesture>, label: String): Int {
        val keys = board.gap?.closeKeys(board.rects)?.filterNotNull() ?: board.rects
        val built = CtcMappedLayoutBuilder.build(keys, az, CtcAzProjection::project)!!
        val decoder = engine.decoderFor(built.layout)
        val right = gs.count { g ->
            val c = board.gap?.closeTrace(g.x, g.y, g.t) ?: SplitGap.Trace(g.x, g.y, g.t)
            val words = decoder.decode(
                DoubleArray(c.x.size) { ((c.x[it] - built.originX) * built.invW).toDouble() },
                DoubleArray(c.y.size) { ((c.y[it] - built.originY) * built.invH).toDouble() },
                DoubleArray(c.t.size) { c.t[it].toDouble() },
            ).map { it.word }
            (words.firstOrNull() == g.target).also { if (!it) println("[split] $label MISS '${g.target}' ${words.take(4)}") }
        }
        println("[split] $label: $right/${gs.size}")
        return right
    }

    @Test
    fun recordedSwipesDecodeOnTheSplitKeyboardAsOnTheWholeOne() {
        Assume.assumeTrue("ONNX natives absent", CtcReplayEngine.ortAvailable())
        val n = KbBenchPilotReplayTest.NoteGeometry
        val whole = Board(KeyboardGeometry.Params(n.KEY_W, n.ROW_H, n.VIEW_TOP + n.MARGIN_TOP, n.MARGIN_LEFT), rows)
        val recorded = gestures().filter { it.target.length > 1 }
        assertWithMessage("recorded swipes").that(recorded.size).isAtLeast(50)
        CtcReplayEngine.build("en").use { engine ->
            val before = hits(engine, whole, recorded, "whole")
            for (repeat in listOf(false, true)) {
                val s = KeyboardSplitter.splitRows(rows, 10f, repeat, null)!!
                // An unfolded phone: 2256 px wide at density 3, 1 % side margins, 171 px rows.
                val split = Board(KeyboardGeometry.Params(2211f / s.width, 171f, 9f, 22.5f), s.rows, s.split)
                for (farSide in if (repeat) listOf(false, true) else listOf(false)) {
                    val moved = recorded.mapNotNull { transfer(it, whole, split, farSide) }
                    assertWithMessage("every swipe could be moved").that(moved).hasSize(recorded.size)
                    // One word of slack: a near-tie can fall either way.
                    assertWithMessage("repeated letters: $repeat, the far ones: $farSide")
                        .that(hits(engine, split, moved, "split repeat=$repeat far=$farSide")).isAtLeast(before - 1)
                }
            }
        }
    }

    private companion object {
        const val DATA = "docs/eval/2026-12-21-keyboard-bench-data/pilot-note"
    }
}
