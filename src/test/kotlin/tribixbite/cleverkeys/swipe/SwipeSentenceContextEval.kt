package tribixbite.cleverkeys.swipe

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume
import org.junit.Test
import tribixbite.cleverkeys.NextWordPredictor
import tribixbite.cleverkeys.StaticContextLm
import tribixbite.cleverkeys.swipe.ctc.CtcScoringParams
import tribixbite.cleverkeys.swipe.geometric.GeoLayoutFixtures
import tribixbite.cleverkeys.swipe.geometric.GeoTestFixtures
import tribixbite.cleverkeys.swipe.geometric.GeometricEngineConfig
import tribixbite.cleverkeys.swipe.geometric.GeometricSwipeEngine
import tribixbite.cleverkeys.swipe.geometric.GeometricSwipeRequest
import tribixbite.cleverkeys.swipe.geometric.TracePoint
import java.io.File
import java.util.IdentityHashMap
import java.util.Random
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPInputStream
import kotlin.math.ln

/**
 * Opt-in: held-out human swipes in real sentence contexts, for tuning the static-LM
 * context weight and testing the geometric engine as a second opinion on sloppy swipes
 * (docs/eval/2026-12-22-swipe-context-and-tolerance.md).
 *
 * The FUTO val/test pools were collected from sentence prompts, so they are token-weighted ("the"
 * is the most frequent target), which is how people type; the 2026-09-26 replay weighted every
 * distinct word equally. Every trace the keyboard bench replays is excluded, so tuning here
 * cannot fit the bench. Contexts come from sentences the LM was not built on.
 *
 * Writes `build/swipe-context/slates.jsonl`: per trace the top [TOP] candidates (final score)
 * of the shipped decode, the geometric engine's top 8 (score 0..1000) and the CTC final of each
 * geometric word the beam did not hold, and per sampled context the LM's ln P(w|prev) and ln P(w) for
 * every candidate; and `bench.jsonl`, the bench's own replayed sentences, reported but never
 * tuned on. `SWIPE_CONTEXT_LIMIT` caps the traces, `SWIPE_CONTEXT_LM` names another model file.
 * Read by `scripts/swipe_context_sweep.py`.
 */
class SwipeSentenceContextEval {

    private class Trace(val id: String, val split: String, val word: String,
                        val x: DoubleArray, val y: DoubleArray, val t: DoubleArray)

    @Test
    fun dumpSlates() {
        Assume.assumeTrue("another eval is selected", listOf("SWIPE_BEAM", "SWIPE_RANKING").all { System.getenv(it) == null })
        val (traces, contexts, aliases) = inputs()
        val limit = System.getenv("SWIPE_CONTEXT_LIMIT")?.toInt() ?: Int.MAX_VALUE
        val lm = StaticContextLm.parse(File(System.getenv("SWIPE_CONTEXT_LM") ?: "src/main/assets/lm/en.cklm").readBytes()).withReplaceAliases(aliases)

        val geometric = Geometric()
        val dir = File("build/swipe-context").apply { mkdirs() }
        CtcReplayEngine.build("en").use { engine ->
            write(File(dir, "slates.jsonl"), engine, geometric, lm, traces.shuffled(Random(SEED)).take(limit)) { trace ->
                val pool = contexts[trace.word].orEmpty()
                val rng = Random(trace.id.hashCode().toLong())
                if (pool.isEmpty()) emptyList() else List(CONTEXTS) { pool[rng.nextInt(pool.size)] }
            }
            // The bench's own sentences, for REPORTING only: never read by the sweep's selection.
            val byWord = File("scripts/kb-bench/fixtures/replay_traces.jsonl").readLines().filter { it.isNotBlank() }
                .map { traceOf("bench", JSONObject(it)) }.associateBy { it.word }
            val previous = IdentityHashMap<Trace, String?>()
            val sentences = File("scripts/kb-bench/fixtures/sentences.txt").readLines()
                .filter { it.isNotBlank() && !it.startsWith("#") }
            for ((s, sentence) in sentences.withIndex()) {
                val words = sentence.split(' ')
                for ((i, word) in words.withIndex()) {
                    val t = byWord[word] ?: continue // one-letter words are tapped
                    previous[Trace("bench:$s.$i", "bench", word, t.x, t.y, t.t)] = words.getOrNull(i - 1)
                }
            }
            write(File(dir, "bench.jsonl"), engine, geometric, lm, previous.keys.sortedBy { it.id }) { listOf(previous[it] ?: "") }
        }
    }

    private data class Inputs(
        val traces: List<Trace>, val contexts: Map<String, List<String>>, val aliases: Map<String, String>,
    )

    /** The held-out traces, the contexts sampled for them and the contraction aliases. */
    private fun inputs(): Inputs {
        val home = System.getProperty("user.home") ?: System.getenv("HOME").orEmpty()
        val cache = File(System.getenv("HOME") ?: home, ".cache")
        val pools = listOf("val", "test").associateWith { File(cache, "cleverkeys-test/swipedata_${it}_all.jsonl.gz") }
        val contextDir = File(cache, "cleverkeys-corpora/static-lm-eval")
        val contextFiles = listOf("ewt_train_en.txt", "ood_test_en.txt", "heldout_en.txt").map { File(contextDir, it) }
        Assume.assumeTrue("ONNX natives absent", CtcReplayEngine.ortAvailable())
        Assume.assumeTrue("local pools absent", (pools.values + contextFiles).all { it.isFile })

        val bench = File("scripts/kb-bench/fixtures/replay_traces.jsonl").readLines().filter { it.isNotBlank() }
            .map { JSONObject(it) }.mapTo(HashSet()) { "${it.getString("split")}:${it.getLong("id")}" }
        val traces = pools.flatMap { (split, file) -> read(split, file) }.filter { it.id !in bench }
        println("[ctx] ${traces.size} traces (${bench.size} bench traces excluded)")

        val contexts = sampleContexts(contextFiles, traces.mapTo(HashSet()) { it.word })
        val aliases = JSONObject(File(CtcReplayEngine.EN_CONTRACTIONS).readText()).let { json ->
            json.keys().asSequence().associateWith { json.optString(it) }.filterValues { it.isNotEmpty() }
        }
        return Inputs(traces, contexts, aliases)
    }

    /**
     * `SWIPE_BEAM=1`: how many misses are SEARCH errors (the beam dropped a word the final score
     * prefers), and what a wider beam or another prune key recovers. Per trace: the target's own
     * score decoded alone, and per setting the target's rank, the winner and its score, and the
     * share of the trace's contexts whose sentence re-rank picks the target. The settings are
     * fixed here before any result is read; `scripts/swipe_beam_report.py` splits tune / confirm.
     */
    @Test
    fun beamSearch() {
        Assume.assumeTrue("set SWIPE_BEAM=1", System.getenv("SWIPE_BEAM") != null)
        val (traces, contexts, aliases) = inputs()
        val limit = System.getenv("SWIPE_CONTEXT_LIMIT")?.toInt() ?: Int.MAX_VALUE
        val lm = StaticContextLm.parse(File("src/main/assets/lm_swipe/en.cklm").readBytes()).withReplaceAliases(aliases)
        val sample = traces.shuffled(Random(SEED)).take(limit)
        val out = File("build/swipe-context/beam.jsonl").apply { parentFile.mkdirs() }
        CtcReplayEngine.build("en").use { engine ->
            val shipped = engine.scoringParams.copy(topK = TOP)
            val settings = LinkedHashMap<String, CtcScoringParams>()
            for (w in listOf(100, 200, 300, 600)) settings["w$w"] = shipped.copy(beamWidth = w)
            for (g in listOf(0.0, 0.25, 0.42, 0.65, 0.9)) for (b in listOf(0.5, 0.9882, 1.5, 2.0)) {
                settings["g$g/b$b"] = shipped.copy(gammaPrune = g, betaPrune = b)
            }
            val done = AtomicInteger()
            out.bufferedWriter().use { w ->
                sample.parallelStream().forEach { trace ->
                    val emissions = synchronized(engine) { engine.emissionsOf(trace.x, trace.y, trace.t) }
                    val known = engine.isLexiconWord(trace.word)
                    val pool = contexts[trace.word].orEmpty()
                    val rng = Random(trace.id.hashCode().toLong())
                    val prevs = if (pool.isEmpty()) emptyList() else List(CONTEXTS) { pool[rng.nextInt(pool.size)] }
                    val alone = if (known) engine.forcedEmissions(emissions, listOf(trace.word)).firstOrNull() else null
                    val runs = JSONObject()
                    for ((name, params) in settings) {
                        val slate = engine.decodeEmissions(emissions, params)
                        val bar = slate.take(8)
                        val hits = prevs.count { prev ->
                            bar.maxByOrNull { it.finalScore + SwipeSentenceContext.WEIGHT * ln(lm.contextRatio(prev, it.word).toDouble()) }
                                ?.word == trace.word
                        }
                        runs.put(name, JSONArray().put(slate.indexOfFirst { it.word == trace.word })
                            .put(slate.firstOrNull()?.word ?: "").put(slate.firstOrNull()?.finalScore ?: -999.0).put(hits))
                    }
                    val line = JSONObject().put("id", trace.id).put("word", trace.word).put("known", known)
                        .put("alone", alone?.finalScore ?: JSONObject.NULL).put("contexts", prevs.size).put("runs", runs).toString()
                    synchronized(w) { w.appendLine(line) }
                    done.incrementAndGet().let { if (it % 500 == 0) println("[beam] $it / ${sample.size}") }
                }
            }
            // One thread, after the parallel part: the relative cost of a wider beam.
            val timed = sample.take(300).map { engine.emissionsOf(it.x, it.y, it.t) }
            for (round in 1..2) for (name in listOf("w100", "w200", "w300", "w600")) {
                val ms = timed.map { e ->
                    val t0 = System.nanoTime(); engine.decodeEmissions(e, settings.getValue(name)); (System.nanoTime() - t0) / 1e6
                }.sorted()
                println("[beam] round $round $name median %.1f ms p90 %.1f ms".format(ms[ms.size / 2], ms[ms.size * 9 / 10]))
            }
        }
        println("[beam] wrote ${out.path}")
    }

    /**
     * `SWIPE_RANKING=<jsonl>`: the raw score parts of up to [RANKING_TOP] surviving candidates, so
     * `scripts/swipe_ranking_tune.py` can re-weigh length, frequency and context together without
     * decoding again. Every held-out trace is written (order: the same shuffle as [dumpSlates], so
     * the first 5,000 are the ones earlier rounds saw), then the synthetic traces of the named file
     * (`scripts/swipe_rare_word_traces.py`), which carry their own previous words in `prev`.
     * Writes `build/swipe-context/ranking.jsonl`: `n` is the trace's place in that shuffle and
     * `c` holds `[word, CTC log-score, ln frequency]` in the shipped order.
     */
    @Test
    fun dumpRankingParts() {
        val extra = System.getenv("SWIPE_RANKING")
        Assume.assumeTrue("set SWIPE_RANKING=<synthetic traces.jsonl>", extra != null)
        val (traces, contexts, _) = inputs()
        val rows = traces.shuffled(Random(SEED)).map { trace ->
            val pool = contexts[trace.word].orEmpty()
            val rng = Random(trace.id.hashCode().toLong())
            trace to if (pool.isEmpty()) emptyList() else List(CONTEXTS) { pool[rng.nextInt(pool.size)] }
        } + File(extra!!).readLines().filter { it.isNotBlank() }.map { line ->
            val json = JSONObject(line)
            val prev = json.getJSONArray("prev")
            traceOf(json.getString("split"), json) to List(prev.length()) { prev.getString(it) }
        }
        val out = File("build/swipe-context/ranking.jsonl").apply { parentFile.mkdirs() }
        val done = AtomicInteger()
        CtcReplayEngine.build("en").use { engine ->
            out.bufferedWriter().use { w ->
                rows.withIndex().toList().parallelStream().forEach { (n, row) ->
                    val (trace, prevs) = row
                    val emissions = synchronized(engine) { engine.emissionsOf(trace.x, trace.y, trace.t) }
                    val cands = engine.decodeEmissions(emissions, RANKING_TOP).map {
                        JSONArray().put(it.word).put("%.5f".format(it.ctcScore).toDouble()).put("%.5f".format(it.logFreq).toDouble())
                    }
                    val line = JSONObject().put("id", trace.id).put("n", n).put("word", trace.word)
                        .put("known", engine.isLexiconWord(trace.word)).put("prev", JSONArray(prevs)).put("c", JSONArray(cands)).toString()
                    synchronized(w) { w.appendLine(line) }
                    done.incrementAndGet().let { if (it % 1000 == 0) println("[ranking] $it / ${rows.size}") }
                }
            }
        }
        println("[ranking] wrote ${out.path}")
    }

    /** One JSON line per trace; traces are decoded in parallel, written in order of completion. */
    private fun write(
        out: File, engine: CtcReplayEngine, geometric: Geometric, lm: StaticContextLm, traces: List<Trace>,
        contextsOf: (Trace) -> List<String>,
    ) {
        val done = AtomicInteger()
        out.bufferedWriter().use { w ->
            traces.parallelStream().forEach { trace ->
                val emissions = synchronized(engine) { engine.emissionsOf(trace.x, trace.y, trace.t) }
                fun row(word: String, score: Double) = JSONArray().put(word).put("%.4f".format(score).toDouble())
                val beam = engine.decodeEmissions(emissions, TOP)
                val shape = geometric.decode(trace)
                val held = beam.mapTo(LinkedHashSet()) { it.word }
                val outside = shape.map { it.first }.filter { it !in held && engine.isLexiconWord(it) }
                val forced = if (outside.isEmpty()) emptyList() else engine.forcedEmissions(emissions, outside)
                val words = (held + forced.map { it.word }).toCollection(LinkedHashSet())
                val slates = JSONObject()
                    .put("base", JSONArray(beam.map { row(it.word, it.finalScore) }))
                    .put("geo", JSONArray(shape.map { row(it.first, it.second.toDouble()) }))
                    .put("forced", JSONArray(forced.map { row(it.word, it.finalScore) }))
                val sampled = JSONArray()
                for (prev in contextsOf(trace)) {
                    val scores = JSONObject()
                    // [ln P(w|prev), ln P(w), LM knows the word, the pair itself is listed]
                    for (word in words) scores.put(word, JSONArray()
                        .put(lnOf(lm.probability(prev, word))).put(lnOf(lm.unigram(word)))
                        .put(if (lm.contains(word)) 1 else 0)
                        .put(if (lm.listedProbability(prev, word) > 0f) 1 else 0))
                    sampled.put(JSONObject().put("prev", prev)
                        .put("known", prev.isNotEmpty() && lm.hasContext(prev)).put("lm", scores))
                }
                val line = JSONObject().put("id", trace.id).put("word", trace.word)
                    .put("known", engine.isLexiconWord(trace.word)).put("slates", slates).put("ctx", sampled).toString()
                synchronized(w) { w.appendLine(line) }
                val n = done.incrementAndGet()
                if (n % 500 == 0) println("[ctx] $n / ${traces.size}")
            }
        }
        println("[ctx] wrote ${out.path} (${out.length()} B)")
    }

    private fun lnOf(p: Float): Double = "%.4f".format(ln(maxOf(p.toDouble(), 1e-9))).toDouble()

    private fun read(split: String, file: File): List<Trace> =
        GZIPInputStream(file.inputStream()).bufferedReader().useLines { lines ->
            lines.map { traceOf(split, JSONObject(it)) }.filter { it.word.length >= 2 && it.x.size >= 2 }.toList()
        }

    private fun traceOf(split: String, row: JSONObject): Trace {
        val pts = row.getJSONArray("pts")
        fun column(i: Int) = DoubleArray(pts.length()) { pts.getJSONArray(it).getDouble(i) }
        return Trace("$split:${row.getLong("id")}", split, bare(row.getString("word")), column(0), column(1), column(2))
    }

    /** The words preceding each target in the held-out text, up to [POOL] per target. */
    private fun sampleContexts(files: List<File>, targets: Set<String>): Map<String, List<String>> {
        val pools = HashMap<String, ArrayList<String>>()
        for (file in files) file.forEachLine { line ->
            val tokens = NextWordPredictor.contextFromEditorText(line, Int.MAX_VALUE)
            for (i in 1 until tokens.size) {
                val word = bare(tokens[i])
                if (word !in targets) continue
                val pool = pools.getOrPut(word) { ArrayList() }
                if (pool.size < POOL) pool += tokens[i - 1]
            }
        }
        return pools
    }

    /** The trie's a–z spelling: FUTO writes `dont`, the text writes `don't`. */
    private fun bare(word: String): String = word.lowercase().filter { it in 'a'..'z' }

    private companion object {
        const val TOP = 20
        const val RANKING_TOP = 100
        const val CONTEXTS = 3
        const val POOL = 300
        const val SEED = 20261222L
    }

    /** The shipped geometric engine over the shipped QWERTY board, fed the same [0,1] trace. */
    private class Geometric {
        private val layout = GeoLayoutFixtures.loadShipped("latn_qwerty_us")
        private val dictionary = GeoTestFixtures.englishCkdt()
        private val engine = GeometricSwipeEngine(GeometricEngineConfig()).apply { warmUp(layout, dictionary) }
        private val width = 1000f
        private val height = width / layout.aspect
        private val letters = layout.keys.filter { it.isLetterNode && it.label.length == 1 }
        private val left = letters.minOf { (it.cx - it.w / 2) * width }
        private val right = letters.maxOf { (it.cx + it.w / 2) * width }
        private val top = letters.minOf { (it.cy - it.h / 2) * height }
        private val bottom = letters.maxOf { (it.cy + it.h / 2) * height }

        fun decode(t: Trace): List<Pair<String, Int>> {
            val points = t.x.indices.map {
                TracePoint(
                    left + t.x[it].toFloat() * (right - left), top + t.y[it].toFloat() * (bottom - top), t.t[it].toLong(),
                )
            }
            val result = engine.decode(GeometricSwipeRequest(points, width, height, layout, dictionary))
            return result.words.zip(result.scores).take(8)
        }
    }
}
