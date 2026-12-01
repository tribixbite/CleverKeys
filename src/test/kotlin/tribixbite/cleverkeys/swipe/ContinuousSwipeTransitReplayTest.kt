package tribixbite.cleverkeys.swipe

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assume
import org.junit.Test
import tribixbite.cleverkeys.gesture.ContinuousSwipe
import tribixbite.cleverkeys.swipe.geometric.GeoLayoutFixtures
import tribixbite.cleverkeys.swipe.geometric.GeoTestFixtures
import tribixbite.cleverkeys.swipe.geometric.GeometricEngineConfig
import tribixbite.cleverkeys.swipe.geometric.GeometricSwipeEngine
import tribixbite.cleverkeys.swipe.geometric.GeometricSwipeRequest
import tribixbite.cleverkeys.swipe.geometric.LayoutGeometry
import tribixbite.cleverkeys.swipe.geometric.SwipeKey
import tribixbite.cleverkeys.swipe.geometric.TracePoint
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Continuous multiword swipe, end to end in the pure tier: a whole phrase drawn as ONE gesture
 * (word path → transit to the spacebar → 280 ms dwell → transit to the next word's first key →
 * next word path) goes through the REAL segmenter ([ContinuousSwipe]) and then through both
 * shipping decoders — the CTC encoder + beam ([CtcReplayEngine]) and the geometric engine.
 *
 * ## Why (Saga device finding, 2026-11-29, release r32)
 *
 * Synthetic `input motionevent` phrases kept order and spacing but corrupted short words:
 * `go to the park` → `Gon bron vtec bark`, `it is the end` → `Itv bias vtec bend`. The same
 * words with NO samples between them decoded perfectly. The transit samples (last letter →
 * spacebar, spacebar → next first letter) were being decoded as part of the words, adding the
 * bottom-row letters they pass over. Real fingers always make that transit, so this test draws
 * it the way a finger does: at the same speed as the word itself, through the rows between.
 *
 * ## Geometry
 *
 * The shipped `latn_qwerty_us` layout with the standard bottom row (spacebar 2.8–7.2 key
 * widths, the 4th row), on a 1000×500 px key area (the fixture's 2:1 aspect). Key lookup and
 * the spacebar's physical/inner-80% test mirror `Keyboard2View.sampleContinuousSwipe`. The CTC
 * input is normalized over the letter-key bounding box, as `CtcEngineAdapter` does; the
 * geometric engine gets raw px over the whole key area, as `GeometricEngineAdapter` does.
 */
class ContinuousSwipeTransitReplayTest {

    private val layout: LayoutGeometry = GeoLayoutFixtures.loadShipped("latn_qwerty_us")
    private val areaW = 1000f
    private val areaH = areaW / layout.aspect

    /** Letter keys by their single lowercase letter. */
    private val letterKeys: Map<Char, SwipeKey> = layout.keys
        .filter { it.isLetterNode && it.label.length == 1 }
        .associateBy { it.label[0].lowercaseChar() }

    /** The spacebar: the widest key of the bottom (last) row. */
    private val space: SwipeKey = layout.keys.filter { it.row == layout.keys.maxOf { k -> k.row } }.maxBy { it.w }

    /** Key width in px: what the view passes the segmenter as its scale. */
    private val keyWidthPx = letterKeys.getValue('q').w * areaW

    // Letter-key bounding box (px), the CTC model's [0,1] frame.
    private val boxLeft = letterKeys.values.minOf { (it.cx - it.w / 2) * areaW }
    private val boxRight = letterKeys.values.maxOf { (it.cx + it.w / 2) * areaW }
    private val boxTop = letterKeys.values.minOf { (it.cy - it.h / 2) * areaH }
    private val boxBottom = letterKeys.values.maxOf { (it.cy + it.h / 2) * areaH }

    private fun centre(c: Char): Pair<Float, Float> = letterKeys.getValue(c).let { it.cx * areaW to it.cy * areaH }

    private fun letterAt(x: Float, y: Float): String? = letterKeys.entries.firstOrNull { (_, k) ->
        val l = (k.cx - k.w / 2) * areaW; val r = (k.cx + k.w / 2) * areaW
        val t = (k.cy - k.h / 2) * areaH; val b = (k.cy + k.h / 2) * areaH
        x >= l && x < r && y >= t && y < b
    }?.key?.toString()

    private data class P(val x: Float, val y: Float, val t: Long)

    /**
     * Polyline through [stops] at a constant [STEP_PX] per [STEP_MS] (a finger's steady speed),
     * starting at time [t0]. The first stop is included; each later stop is reached exactly.
     */
    private fun polyline(stops: List<Pair<Float, Float>>, t0: Long, includeFirst: Boolean = true): List<P> {
        val out = ArrayList<P>()
        var t = t0
        if (includeFirst) out.add(P(stops[0].first, stops[0].second, t))
        for (i in 1 until stops.size) {
            val (x0, y0) = stops[i - 1]; val (x1, y1) = stops[i]
            val n = max(1, (hypot(x1 - x0, y1 - y0) / STEP_PX).roundToInt())
            for (s in 1..n) {
                t += STEP_MS
                val f = s / n.toFloat()
                out.add(P(x0 + (x1 - x0) * f, y0 + (y1 - y0) * f, t))
            }
        }
        return out
    }

    /**
     * One phrase gesture. [transit] true draws the finger's path from the last letter to the
     * dwell point and from the dwell point to the next first letter; false jumps straight
     * there (the device control that decoded perfectly). [dwellX] is where on the spacebar the
     * finger rests, as a fraction of the spacebar width.
     */
    private fun phraseGesture(words: List<String>, transit: Boolean, dwellX: Float): List<P> {
        val dwell = ((space.cx - space.w / 2) + space.w * dwellX) * areaW to space.cy * areaH
        val out = ArrayList<P>()
        var t = 0L
        for ((i, word) in words.withIndex()) {
            val stops = word.map(::centre)
            if (i > 0) {
                if (transit) out.addAll(polyline(listOf(dwell, stops[0]), t, includeFirst = false))
                else { t += STEP_MS; out.add(P(stops[0].first, stops[0].second, t)) }
                t = out.last().t
                out.addAll(polyline(stops, t, includeFirst = false))
            } else out.addAll(polyline(stops, t))
            t = out.last().t
            if (i < words.size - 1) {
                if (transit) out.addAll(polyline(listOf(stops.last(), dwell), t, includeFirst = false))
                else { t += STEP_MS; out.add(P(dwell.first, dwell.second, t)) }
                t = out.last().t
                // Rest on the spacebar past the 280 ms dwell.
                repeat((DWELL_HOLD_MS / STEP_MS).toInt()) { t += STEP_MS; out.add(P(dwell.first, dwell.second, t)) }
            }
        }
        return out
    }

    /** Feeds [gesture] through the real segmenter exactly as `Keyboard2View` does. */
    private fun segment(gesture: List<P>): List<ContinuousSwipe.Segment<String>> {
        val segments = ArrayList<ContinuousSwipe.Segment<String>>()
        val swipe = ContinuousSwipe<String>(segments::add, keyWidthPx) { error("overflow") }
        val sl = (space.cx - space.w / 2) * areaW; val sr = (space.cx + space.w / 2) * areaW
        val st = (space.cy - space.h / 2) * areaH; val sb = (space.cy + space.h / 2) * areaH
        val ix = (sr - sl) * 0.1f; val iy = (sb - st) * 0.1f
        for (p in gesture) {
            val physical = p.x >= sl && p.x <= sr && p.y >= st && p.y <= sb
            val inside = p.x >= sl + ix && p.x <= sr - ix && p.y >= st + iy && p.y <= sb - iy
            swipe.sample(p.x, p.y, p.t + EPOCH, p.t, letterAt(p.x, p.y), physical, inside)
        }
        val last = gesture.last()
        swipe.finish(ContinuousSwipe.Sample(last.x, last.y, last.t + EPOCH + STEP_MS))
        return segments
    }

    private fun ctcWord(engine: CtcReplayEngine, s: ContinuousSwipe.Segment<String>): String? {
        val pts = s.ctcSamples
        val x = DoubleArray(pts.size) { ((pts[it].x - boxLeft) / (boxRight - boxLeft)).toDouble() }
        val y = DoubleArray(pts.size) { ((pts[it].y - boxTop) / (boxBottom - boxTop)).toDouble() }
        val t = DoubleArray(pts.size) { pts[it].timestamp.toDouble() }
        return engine.decode(x, y, t).words.firstOrNull()
    }

    private fun geoWord(engine: GeometricSwipeEngine, s: ContinuousSwipe.Segment<String>): String? {
        val trace = s.samples.map { TracePoint(it.x, it.y, it.timestamp) }
        return engine.decode(GeometricSwipeRequest(trace, areaW, areaH, layout, GeoTestFixtures.englishCkdt())).words.firstOrNull()
    }

    private data class Outcome(val label: String, val ctc: List<String?>, val geo: List<String?>, val segments: Int)

    private fun run(words: List<String>, transit: Boolean, dwellX: Float, ctc: CtcReplayEngine, geo: GeometricSwipeEngine): Outcome {
        val segments = segment(phraseGesture(words, transit, dwellX))
        val label = "'${words.joinToString(" ")}' transit=$transit dwellX=$dwellX"
        val outcome = Outcome(label, segments.map { ctcWord(ctc, it) }, segments.map { geoWord(geo, it) }, segments.size)
        println("[transit] $label segments=${outcome.segments} keys=${segments.map { it.keys.joinToString("") }} " +
            "ctc=${outcome.ctc} geo=${outcome.geo}")
        return outcome
    }

    @Test
    fun transitSamplesDoNotLeakIntoShortWords() {
        Assume.assumeTrue(
            "ONNX natives absent — run via gradle so extractOrtNative + onnxruntime.native.path are set",
            CtcReplayEngine.ortAvailable(),
        )
        val geo = GeometricSwipeEngine(GeometricEngineConfig())
        geo.warmUp(layout, GeoTestFixtures.englishCkdt())
        CtcReplayEngine.build("en").use { ctc ->
            val failures = ArrayList<String>()
            for (phrase in PHRASES) {
                val words = phrase.split(' ')
                // The no-transit control first: it isolates the segmentation from the decoders.
                val control = run(words, transit = false, dwellX = 0.5f, ctc, geo)
                // The short-word phrases from the device report must decode exactly with clean
                // segments, or the comparison below would pin a decoder miss as "correct".
                // `hello world` is the device's working control: its straight-line `hello`
                // decodes `help` on both engines without any transit (the double `l` collapses
                // in a synthetic trace), so it is held to its control only.
                if (phrase in SHORT_WORD_PHRASES && (control.ctc != words || control.geo != words)) {
                    failures += "${control.label}: control decoded ctc=${control.ctc} geo=${control.geo}"
                }
                for (dwellX in DWELL_POSITIONS) {
                    val o = run(words, transit = true, dwellX = dwellX, ctc, geo)
                    if (o.segments != words.size) { failures += "${o.label}: ${o.segments} segments"; continue }
                    // Each engine is held to its own no-transit decode: the transit must change
                    // nothing a clean segment would have produced.
                    if (o.ctc != control.ctc) failures += "${o.label}: CTC ${o.ctc} vs control ${control.ctc}"
                    if (o.geo != control.geo) failures += "${o.label}: geometric ${o.geo} vs control ${control.geo}"
                }
            }
            assertWithMessage("continuous-swipe transit leaked into the words:\n" + failures.joinToString("\n"))
                .that(failures).isEmpty()
        }
    }

    private companion object {
        val SHORT_WORD_PHRASES = listOf("go to the park", "it is the end", "we are here", "the quick brown fox")
        val PHRASES = SHORT_WORD_PHRASES + "hello world"
        /** Where on the spacebar the finger rests: left, centre and right of the inner 80 %. */
        val DWELL_POSITIONS = listOf(0.25f, 0.5f, 0.75f)
        const val STEP_PX = 12f
        const val STEP_MS = 16L
        const val DWELL_HOLD_MS = 320L
        const val EPOCH = 1_700_000_000_000L
    }
}
