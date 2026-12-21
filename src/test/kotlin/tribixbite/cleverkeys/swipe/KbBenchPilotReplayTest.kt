package tribixbite.cleverkeys.swipe

import com.google.common.truth.Truth.assertWithMessage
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
 * Replays the cross-keyboard bench pilot's CleverKeys swipes (Note10+, 2026-12-20,
 * `docs/eval/2026-12-21-keyboard-bench.md`) through the shipped decoders on the JVM.
 *
 * The injected gestures are read from the committed injector scripts
 * (`docs/eval/2026-12-21-keyboard-bench-data/pilot-note/raw/cleverkeys-{synth,replay}-*-000.inj`,
 * kept unpacked beside `raw.tar.xz` for this test; screen px
 * with per-point times; the last point is the UP) and mapped onto the keyboard view the way the
 * phone saw them: see [NoteGeometry]. The recognizer's sample filter (noise threshold, the 500 ms
 * gap rule, the lift sample) is applied as `ImprovedSwipeGestureRecognizer` does, so the CTC input
 * is the phone's `ctcTrace`.
 *
 * Prints every word's CTC slate, greedy string and geometric top 3 (`[kbb]` lines) and the same
 * synthetic gestures re-timed with finger-like holds (`[hold]` lines); asserts top-1 floors and the
 * fact behind the empty commit. Findings: `docs/eval/2026-12-20-bench-pilot-swipe-misses.md`.
 */
class KbBenchPilotReplayTest {

    /**
     * The Note10+'s CleverKeys geometry in screen px (1080×2280, 420 dpi, density 2.625), from the
     * bench screenshot `note/shots/kb-cleverkeys-s.jpg` (key edges) and the shipped dimensions:
     * suggestion bar 40 dp = 105 px from the IME top (1427, the host app's IME inset), so the
     * keyboard view starts at 1532; its first row starts `margin_top` 3 dp = 7.875 px lower.
     * Rows are 156 px (key tops 1545/1701/1856/2013 in the screenshot); the letter cells span
     * x 11.5..1068.5 (10 keys of 105.7 px, symmetric side margins).
     */
    object NoteGeometry {
        const val VIEW_TOP = 1532f
        const val MARGIN_TOP = 7.875f
        const val MARGIN_LEFT = 11.5f
        const val KEY_W = 105.7f
        const val ROW_H = 156f
        val boxLeft = MARGIN_LEFT
        val boxRight = MARGIN_LEFT + 10 * KEY_W
        val boxTop = VIEW_TOP + MARGIN_TOP
        val boxBottom = boxTop + 3 * ROW_H

        /** True when a DOWN at screen y [y] finds no key row (`KeyboardGeometry.rowAt`). */
        fun inTopMargin(y: Float): Boolean = y - VIEW_TOP < MARGIN_TOP
    }

    data class Pt(val x: Float, val y: Float, val t: Long)

    data class Gesture(val file: String, val item: Int, val word: Int, val target: String, val pts: List<Pt>)

    /** Parses `trace LABEL T X Y ...` lines; targets from the matching results jsonl. */
    private fun gestures(mode: String, set: String): List<Gesture> {
        val inj = File("$DATA/raw/cleverkeys-$mode-$set-000.inj")
        val targets = HashMap<Int, List<String>>()
        File("$DATA/results-cleverkeys-$mode-$set.jsonl").readLines().filter { it.isNotBlank() }.forEach {
            val o = JSONObject(it)
            if (o.has("field")) targets[o.getInt("i")] = o.getString("letters").split(' ')
        }
        return inj.readLines().filter { it.startsWith("trace ") }.map { line ->
            val p = line.trim().split(Regex("\\s+"))
            val (iTok, wTok) = p[1].split('.')
            val item = iTok.removePrefix("i").toInt()
            val word = wTok.removePrefix("w").toInt()
            val pts = (2 until p.size step 3).map { Pt(p[it + 1].toFloat(), p[it + 2].toFloat(), p[it].toLong()) }
            Gesture(inj.name, item, word, targets[item]?.getOrNull(word) ?: "?", pts)
        }
    }

    /**
     * The phone's CTC trace: the DOWN, then every MOVE at least [NOISE_PX] from the last accepted
     * sample and at most 500 ms after it (a longer gap re-anchors and drops that sample), then the
     * UP as the lift sample when it is later than the last accepted one.
     */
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

    private fun ctcInput(trace: List<Pt>): Triple<DoubleArray, DoubleArray, DoubleArray> {
        val g = NoteGeometry
        return Triple(
            DoubleArray(trace.size) { ((trace[it].x - g.boxLeft) / (g.boxRight - g.boxLeft)).toDouble() },
            DoubleArray(trace.size) { ((trace[it].y - g.boxTop) / (g.boxBottom - g.boxTop)).toDouble() },
            DoubleArray(trace.size) { trace[it].t.toDouble() },
        )
    }

    @Test
    fun benchPilotDiagnostic() {
        Assume.assumeTrue("ONNX natives absent", CtcReplayEngine.ortAvailable())
        Assume.assumeTrue("bench data absent", File(DATA).isDirectory)
        val geoLayout = GeoLayoutFixtures.loadShipped("latn_qwerty_us")
        val geoW = 1000f
        val geoH = geoW / geoLayout.aspect
        val letters = geoLayout.keys.filter { it.isLetterNode && it.label.length == 1 }
        val gl = letters.minOf { (it.cx - it.w / 2) * geoW }; val gr = letters.maxOf { (it.cx + it.w / 2) * geoW }
        val gt = letters.minOf { (it.cy - it.h / 2) * geoH }; val gb = letters.maxOf { (it.cy + it.h / 2) * geoH }
        val geo = GeometricSwipeEngine(GeometricEngineConfig())
        geo.warmUp(geoLayout, GeoTestFixtures.englishCkdt())
        val correct = HashMap<String, Int>()
        val total = HashMap<String, Int>()
        var iveDownInMargin = false
        CtcReplayEngine.build("en").use { engine ->
            for (mode in listOf("synth", "replay")) for (set in listOf("sentences", "contractions", "short", "long")) {
                for (g in gestures(mode, set)) {
                    val trace = ctcTrace(g.pts)
                    val (x, y, t) = ctcInput(trace)
                    val slate = engine.decode(x, y, t)
                    val greedy = engine.decodeDetailed(x, y, t).greedy
                    val n = NoteGeometry
                    val geoTrace = trace.map {
                        TracePoint(
                            gl + (it.x - n.boxLeft) / (n.boxRight - n.boxLeft) * (gr - gl),
                            gt + (it.y - n.boxTop) / (n.boxBottom - n.boxTop) * (gb - gt),
                            it.t,
                        )
                    }
                    val geoTop = geo.decode(GeometricSwipeRequest(geoTrace, geoW, geoH, geoLayout, GeoTestFixtures.englishCkdt()))
                        .words.take(3)
                    val dropped = if (NoteGeometry.inTopMargin(g.pts.first().y)) " DOWN-IN-TOP-MARGIN" else ""
                    val hit = slate.words.firstOrNull() == g.target
                    total.merge(mode, 1, Int::plus)
                    if (hit) correct.merge(mode, 1, Int::plus)
                    if (mode == "replay" && g.target == "ive") iveDownInMargin = dropped.isNotEmpty()
                    val ok = if (hit) "ok  " else "MISS"
                    println(
                        "[kbb] $ok $mode/$set i${g.item}.w${g.word} '${g.target}' ctc=${slate.words.take(5)} " +
                            "scores=${slate.scores.take(5)} greedy='$greedy' geo=$geoTop pts=${g.pts.size}->${trace.size} " +
                            "dur=${g.pts.last().t}ms$dropped"
                    )
                }
            }
        }
        println("[kbb] CTC top-1 correct: synth ${correct["synth"]}/${total["synth"]}, replay ${correct["replay"]}/${total["replay"]}")
        // The device's empty commit: the replayed I've DOWN lies in the 3 dp margin_top band, which
        // KeyboardGeometry now gives to the first row (KeyboardGeometryTest pins the hit test).
        assertWithMessage("replayed I've DOWN in the top-margin band").that(iveDownInMargin).isTrue()
        // Floors one below the 2026-12-20 measurement (synth 52/58, replay 52/57; `call` is a
        // 330/327 tie that an execution-provider difference may flip). A better decoder passes.
        assertWithMessage("synthetic words decoded").that(correct["synth"] ?: 0).isAtLeast(51)
        assertWithMessage("replayed words decoded").that(correct["replay"] ?: 0).isAtLeast(51)
    }

    /** Key centre of [c] on the Note's CleverKeys letter cells (screen px). */
    private fun keyCentre(c: Char): Pair<Float, Float> {
        val rows = listOf("qwertyuiop" to 0f, "asdfghjkl" to 0.5f, "zxcvbnm" to 1.5f)
        for ((r, row) in rows.withIndex()) {
            val i = row.first.indexOf(c)
            if (i >= 0) return (NoteGeometry.boxLeft + (row.second + i + 0.5f) * NoteGeometry.KEY_W) to
                (NoteGeometry.boxTop + (r + 0.5f) * NoteGeometry.ROW_H)
        }
        error("no key $c")
    }

    /**
     * [pts] with a hold of [holdMs] at every interior letter of [word] (twice that at a doubled
     * letter): the sample nearest each letter's key, searched forward, is repeated every 8 ms with
     * a 2 px wobble (so the noise filter keeps it), and the rest of the gesture moves later. FUTO's
     * held-out traces slow to ~10 % of their median speed at interior keys and ~5 % at doubled
     * ones; the bench's synthetic paths do not slow down at all.
     */
    private fun withHolds(pts: List<Pt>, word: String, holdMs: Long): List<Pt> {
        if (holdMs <= 0) return pts
        val holdAt = HashMap<Int, Long>()
        var from = 1
        val letters = word.filterIndexed { i, c -> i == 0 || c != word[i - 1] }
        for ((li, c) in letters.withIndex()) {
            val (cx, cy) = keyCentre(c)
            val end = pts.size - 1
            val idx = (from until end).minByOrNull { hypot(pts[it].x - cx, pts[it].y - cy) } ?: continue
            from = idx + 1
            if (li == 0 || li == letters.length - 1) continue
            val doubled = word.contains("$c$c")
            holdAt[idx] = if (doubled) 2 * holdMs else holdMs
        }
        val out = ArrayList<Pt>()
        var shift = 0L
        for ((i, p) in pts.withIndex()) {
            out.add(p.copy(t = p.t + shift))
            val h = holdAt[i] ?: continue
            var k = 0L
            while (k < h) {
                k += 8
                val wob = if ((k / 8) % 2 == 0L) 0f else 2f
                out.add(Pt(p.x + wob, p.y, p.t + shift + k))
            }
            shift += h
        }
        return out
    }

    @Test
    fun syntheticHoldsDiagnostic() {
        Assume.assumeTrue("ONNX natives absent", CtcReplayEngine.ortAvailable())
        Assume.assumeTrue("bench data absent", File(DATA).isDirectory)
        CtcReplayEngine.build("en").use { engine ->
            val misses = HashMap<Long, Int>()
            for (set in listOf("sentences", "contractions", "short", "long")) for (g in gestures("synth", set)) {
                val tops = listOf(0L, 20L, 40L, 80L).map { hold ->
                    val (x, y, t) = ctcInput(ctcTrace(withHolds(g.pts, g.target, hold)))
                    hold to engine.decode(x, y, t).words.take(2)
                }
                for ((hold, words) in tops) if (words.firstOrNull() != g.target) misses.merge(hold, 1, Int::plus)
                println("[hold] synth/$set i${g.item}.w${g.word} '${g.target}' " +
                    tops.joinToString(" ") { (h, w) -> "${h}ms=${w}" })
            }
            println("[hold] synthetic misses by hold: $misses")
            // 2026-12-20: 6 / 3 / 2 / 1 misses at 0 / 20 / 40 / 80 ms. Finger-like holds help CTC.
            assertWithMessage("a 20 ms hold per key makes synthetic swipes no worse")
                .that(misses[20L] ?: 0).isAtMost(misses[0L] ?: 0)
        }
    }

    private companion object {
        // The rc.2 pilot on the Note10+, not phase 2's `note/` (rc.3, y clamp): the assertions below
        // pin facts of the pilot run.
        const val DATA = "docs/eval/2026-12-21-keyboard-bench-data/pilot-note"
        /** `Defaults.SWIPE_NOISE_THRESHOLD`. */
        const val NOISE_PX = 1.26f
    }
}
