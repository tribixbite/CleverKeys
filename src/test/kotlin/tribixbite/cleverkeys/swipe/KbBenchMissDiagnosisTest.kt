package tribixbite.cleverkeys.swipe

import com.google.common.truth.Truth.assertWithMessage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume
import org.junit.Test
import tribixbite.cleverkeys.swipe.geometric.GeoLayoutFixtures
import tribixbite.cleverkeys.swipe.geometric.GeoTestFixtures
import tribixbite.cleverkeys.swipe.geometric.GeometricEngineConfig
import tribixbite.cleverkeys.swipe.geometric.GeometricSwipeEngine
import tribixbite.cleverkeys.swipe.geometric.GeometricSwipeRequest
import tribixbite.cleverkeys.swipe.geometric.TracePoint
import java.io.File
import kotlin.math.hypot

/**
 * Replays CleverKeys' missed replay-sentence items of the cross-keyboard bench (phase 2,
 * 2.0.0-rc.3 on the Note10+, Saga and Pixel 8 Pro; `docs/eval/2026-12-21-keyboard-bench.md`)
 * through the shipped decoders on the JVM. Generalises [KbBenchPilotReplayTest] (one phone,
 * pilot data) to the three phase-2 phones.
 *
 * Input per phone: the committed injector scripts of the missed items,
 * `docs/eval/2026-12-21-keyboard-bench-data/<phone>/misses/cleverkeys-replay-sentences-iNNN.inj`
 * (screen px with per-point ms times; the last point is the UP) and the `.json` beside each
 * (target and what the phone committed). An item missed on one phone but not on another is also
 * read from the other phone's unpacked `raw/` batch, when present, as a reference decode.
 *
 * Mapping: x from the phone's `geometry-cleverkeys.json` (letter cells from the q-key's left
 * edge to the p-key's right edge, edge-calibrated by probe taps); y from the key-row cells
 * measured on the bench screenshot `<phone>/shots/kb-cleverkeys.png` (see [PhoneBox]), because
 * the calibration's row centres are probe-hit medians, up to 10 px off the drawn rows on the
 * Pixel. The CTC input is that letter-cell box normalised to [0,1], the recognizer's sample filter
 * applied as in [KbBenchPilotReplayTest].
 *
 * Output: `[kbmd]` lines and `build/kbbench-miss-diagnosis/decodes.jsonl` (one JSON object per
 * word gesture), consumed by the miss-diagnosis figures and tables in
 * `docs/eval/2026-12-21-keyboard-bench-data/miss-diagnosis/`. Diagnostic: the only assertions
 * are that the data was found and every gesture decoded.
 */
class KbBenchMissDiagnosisTest {

    /**
     * The CleverKeys letter-cell box of one phone, in screen px.
     *
     * @param top the q-row cell's top edge: the keyboard view's top plus `margin_top` (3 dp), i.e.
     *   half the inter-row gap above the first key cap on the screenshot.
     * @param rowH the row pitch between key-cap tops on the screenshot.
     */
    data class PhoneBox(val phone: String, val left: Float, val right: Float, val top: Float, val rowH: Float) {
        val bottom: Float get() = top + 3 * rowH
    }

    data class Pt(val x: Float, val y: Float, val t: Long)

    data class Gesture(
        val phone: String,
        val item: Int,
        val word: Int,
        val target: String,
        val committed: String?,
        val source: String,
        val pts: List<Pt>,
    )

    /**
     * Screenshot-measured rows (key-cap tops 1546/1702/1858/2013 on the Note10+, 1630/1795/1959/2123
     * on the Saga, 1537/1690/1844/1997 on the Pixel; the view's background begins at 1532 / 1619 /
     * 1525, `margin_top` 3 dp = 7.875 px at density 2.625).
     */
    private val rowCells = mapOf(
        "note" to (1539.875f to 156f),
        "saga" to (1626.9f to 164.2f),
        "pixel" to (1532.0f to 153.2f),
    )

    private fun box(phone: String): PhoneBox {
        val g = JSONObject(File("$DATA/$phone/geometry-cleverkeys.json").readText())
        val keys = g.getJSONObject("keys")
        val kw = g.getDouble("key_w").toFloat()
        val (top, rowH) = rowCells.getValue(phone)
        return PhoneBox(
            phone,
            keys.getJSONArray("q").getDouble(0).toFloat() - kw / 2,
            keys.getJSONArray("p").getDouble(0).toFloat() + kw / 2,
            top,
            rowH,
        )
    }

    /** `trace iN.wM T X Y T X Y ...` lines of [inj], restricted to [items] when non-null. */
    private fun traces(inj: File, items: Set<Int>?): List<Triple<Int, Int, List<Pt>>> =
        inj.readLines().filter { it.startsWith("trace ") }.mapNotNull { line ->
            val p = line.trim().split(Regex("\\s+"))
            val (iTok, wTok) = p[1].split('.')
            val item = iTok.removePrefix("i").toInt()
            if (items != null && item !in items) return@mapNotNull null
            val word = wTok.removePrefix("w").toInt()
            val pts = (2 until p.size step 3).map { Pt(p[it + 1].toFloat(), p[it + 2].toFloat(), p[it].toLong()) }
            Triple(item, word, pts)
        }

    /** Target and committed words per item from the phone's results jsonl. */
    private fun results(phone: String): Map<Int, Pair<List<String>, String>> {
        val f = File("$DATA/$phone/results-cleverkeys-replay-sentences.jsonl")
        if (!f.isFile) return emptyMap()
        return f.readLines().filter { it.isNotBlank() }.map { JSONObject(it) }.filter { it.has("field") }
            .associate { it.getInt("i") to (it.getString("letters").split(' ') to it.getString("field")) }
    }

    /** Every missed item's gestures per phone, plus reference gestures for items missed elsewhere. */
    private fun gestures(): List<Gesture> {
        val missed = PHONES.associateWith { phone ->
            File("$DATA/$phone/misses").listFiles { f -> f.name.matches(Regex("cleverkeys-replay-sentences-i\\d+\\.inj")) }
                ?.sortedBy { it.name }.orEmpty()
        }
        val missedItems = missed.mapValues { (_, files) ->
            files.map { it.name.substringAfterLast("-i").removeSuffix(".inj").toInt() }.toSet()
        }
        val allItems = missedItems.values.flatten().toSet()
        val out = ArrayList<Gesture>()
        for (phone in PHONES) {
            val res = results(phone)
            fun add(item: Int, word: Int, pts: List<Pt>, source: String) {
                val (targets, field) = res[item] ?: (emptyList<String>() to "")
                val typed = field.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                // Word-aligned only when the counts match; otherwise the commit is left null.
                val committed = if (typed.size == targets.size) typed[word].lowercase() else null
                out.add(Gesture(phone, item, word, targets.getOrNull(word) ?: "?", committed, source, pts))
            }
            for (f in missed.getValue(phone)) for ((item, word, pts) in traces(f, null)) add(item, word, pts, "misses/${f.name}")
            val reference = allItems - missedItems.getValue(phone)
            val rawDir = File("$DATA/$phone/raw")
            if (reference.isNotEmpty() && rawDir.isDirectory) {
                rawDir.listFiles { f -> f.name.matches(Regex("cleverkeys-replay-sentences-\\d+\\.inj")) }
                    ?.sortedBy { it.name }
                    ?.forEach { f -> for ((item, word, pts) in traces(f, reference)) add(item, word, pts, "raw/${f.name}") }
            }
        }
        return out
    }

    /** As [KbBenchPilotReplayTest]: DOWN, MOVEs ≥ [NOISE_PX] apart and ≤ 500 ms after the last kept one, the UP. */
    private fun ctcTrace(pts: List<Pt>): List<Pt> {
        val out = arrayListOf(pts.first())
        var lastT = pts.first().t
        for (i in 1 until pts.size - 1) {
            val p = pts[i]
            val dt = p.t - lastT
            if (dt <= 0) continue
            if (dt > 500) { lastT = p.t; continue }
            val l = out.last()
            if (hypot(p.x - l.x, p.y - l.y) < NOISE_PX) continue
            out.add(p); lastT = p.t
        }
        val up = pts.last()
        if (up.t > out.last().t) out.add(up)
        return out
    }

    @Test
    fun benchMissDiagnostic() {
        Assume.assumeTrue("ONNX natives absent", CtcReplayEngine.ortAvailable())
        Assume.assumeTrue("bench data absent", PHONES.all { File("$DATA/$it/misses").isDirectory })
        val all = gestures()
        Assume.assumeTrue("no missed replay-sentence items", all.isNotEmpty())
        val geoLayout = GeoLayoutFixtures.loadShipped("latn_qwerty_us")
        val geoW = 1000f
        val geoH = geoW / geoLayout.aspect
        val letters = geoLayout.keys.filter { it.isLetterNode && it.label.length == 1 }
        val gl = letters.minOf { (it.cx - it.w / 2) * geoW }; val gr = letters.maxOf { (it.cx + it.w / 2) * geoW }
        val gt = letters.minOf { (it.cy - it.h / 2) * geoH }; val gb = letters.maxOf { (it.cy + it.h / 2) * geoH }
        val geo = GeometricSwipeEngine(GeometricEngineConfig())
        geo.warmUp(geoLayout, GeoTestFixtures.englishCkdt())
        val outDir = File("build/kbbench-miss-diagnosis").apply { mkdirs() }
        var decoded = 0
        File(outDir, "decodes.jsonl").printWriter().use { w ->
            CtcReplayEngine.build("en").use { engine ->
                for (phone in PHONES) {
                    val b = box(phone)
                    for (g in all.filter { it.phone == phone }) {
                        val trace = ctcTrace(g.pts)
                        val x = DoubleArray(trace.size) { ((trace[it].x - b.left) / (b.right - b.left)).toDouble() }
                        val y = DoubleArray(trace.size) { ((trace[it].y - b.top) / (b.bottom - b.top)).toDouble() }
                        val t = DoubleArray(trace.size) { trace[it].t.toDouble() }
                        val slate = engine.decode(x, y, t)
                        val greedy = engine.decodeDetailed(x, y, t).greedy
                        // The target scored against the top word on the same emissions: separates
                        // "the beam never had it" from "it lost on frequency".
                        val rivals = (listOf(g.target) + slate.words.take(2)).distinct()
                        val forced = engine.forcedDecode(rivals, x, y, t)
                        val geoTrace = trace.map {
                            TracePoint(
                                gl + (it.x - b.left) / (b.right - b.left) * (gr - gl),
                                gt + (it.y - b.top) / (b.bottom - b.top) * (gb - gt),
                                it.t,
                            )
                        }
                        val geoRes = geo.decode(GeometricSwipeRequest(geoTrace, geoW, geoH, geoLayout, GeoTestFixtures.englishCkdt()))
                        decoded++
                        val o = JSONObject()
                            .put("phone", phone).put("item", g.item).put("word", g.word)
                            .put("target", g.target).put("committed", g.committed ?: JSONObject.NULL)
                            .put("source", g.source)
                            .put("box", JSONArray(listOf(b.left, b.right, b.top, b.rowH)))
                            .put("ctc_words", JSONArray(slate.words.take(5)))
                            .put("ctc_scores", JSONArray(slate.scores.take(5)))
                            .put("greedy", greedy)
                            .put("target_freq", engine.frequencyOf(g.target) ?: JSONObject.NULL)
                            .put("forced", JSONArray(forced.map {
                                JSONObject().put("word", it.word).put("final", it.finalScore)
                                    .put("ctc", it.ctcScore).put("logFreq", it.logFreq)
                                    .put("freq", engine.frequencyOf(it.word) ?: JSONObject.NULL)
                            }))
                            .put("geo_words", JSONArray(geoRes.words.take(3)))
                            .put("geo_scores", JSONArray(geoRes.scores.take(3)))
                            .put("pts_in", g.pts.size).put("pts_ctc", trace.size)
                            .put("dur_ms", g.pts.last().t - g.pts.first().t)
                        w.println(o.toString())
                        val tag = if (slate.words.firstOrNull() == g.target) "ok  " else "MISS"
                        println(
                            "[kbmd] $tag $phone i${g.item}.w${g.word} '${g.target}' dev=${g.committed} " +
                                "ctc=${slate.words.take(3)} ${slate.scores.take(3)} greedy='$greedy' " +
                                "geo=${geoRes.words.take(3)} ${geoRes.scores.take(3)} " +
                                "forced=${forced.map { "${it.word}:ctc=${"%.2f".format(it.ctcScore)},lf=${"%.2f".format(it.logFreq)}" }} " +
                                "pts=${g.pts.size}->${trace.size} src=${g.source}"
                        )
                    }
                }
            }
        }
        assertWithMessage("every gesture decoded").that(decoded).isEqualTo(all.size)
    }

    private companion object {
        const val DATA = "docs/eval/2026-12-21-keyboard-bench-data"
        val PHONES = listOf("note", "saga", "pixel")
        /** `Defaults.SWIPE_NOISE_THRESHOLD`. */
        const val NOISE_PX = 1.26f
    }
}
