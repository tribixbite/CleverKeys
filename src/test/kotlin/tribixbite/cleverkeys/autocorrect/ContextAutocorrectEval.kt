package tribixbite.cleverkeys.autocorrect

import android.os.Trace
import android.util.Log
import io.mockk.every
import io.mockk.just
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkAll
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import tribixbite.cleverkeys.Config
import tribixbite.cleverkeys.Defaults
import tribixbite.cleverkeys.ShippedTapDictionary
import tribixbite.cleverkeys.StaticContextLm
import tribixbite.cleverkeys.WordPredictor
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ln

/**
 * Opt-in measurement: does the previous word help space-bar autocorrect choose
 * (docs/eval/2026-12-22-context-autocorrect.md)?
 *
 * `CK_CONTEXT_PAIRS=<tsv>` from `scripts/tap_context_pairs.py` (split, set, previous word, typed,
 * intended), `CK_CONTEXT_SPLIT=DEV|TEST` (default DEV; TEST is read once, for the chosen setting),
 * `CK_CONTEXT_LIMIT` pairs per set, `CK_CONTEXT_SETTINGS=<model>:<weight>:<prior>,...` where model
 * is `tap` or `swipe`. Production `autoCorrect` runs once without context and once per setting;
 * the rows go to `build/eval/context-autocorrect/<split>.jsonl`.
 */
class ContextAutocorrectEval {

    private data class Pair5(val set: String, val prev: String, val typed: String, val target: String)
    private data class Setting(val model: String, val weight: Float, val prior: Double)

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun measure() {
        val file = System.getenv("CK_CONTEXT_PAIRS")?.let(::File)
        assumeTrue("set CK_CONTEXT_PAIRS", file?.isFile == true)
        mockkStatic(Log::class, Trace::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Trace.beginSection(any()) } just runs
        every { Trace.endSection() } just runs
        KeyAdjacency.setLayoutLetters(emptyMap())
        KeyAdjacency.resetLayout()

        val split = System.getenv("CK_CONTEXT_SPLIT") ?: "DEV"
        val limit = System.getenv("CK_CONTEXT_LIMIT")?.toInt() ?: 5_000
        val settings = (System.getenv("CK_CONTEXT_SETTINGS") ?: DEV_GRID).split(',').map {
            val (m, w, a) = it.split(':')
            Setting(m, w.toFloat(), a.toDouble())
        }
        val loaded = ShippedTapDictionary.withContractionAliases()
        val predictor = predictor(loaded)
        val models = mapOf("tap" to "lm", "swipe" to "lm_swipe").mapValues { (_, dir) ->
            StaticContextLm.parse(File("src/main/assets/$dir/en.cklm").readBytes()).withReplaceAliases(loaded.aliases)
        }
        val tokens = models.keys.associateWith { m ->
            val corpus = JSONObject(File("src/main/assets/${if (m == "tap") "lm" else "lm_swipe"}/en.json").readText()).getJSONObject("corpus")
            val weights = corpus.getJSONObject("weights")
            weights.keys().asSequence().sumOf { weights.getDouble(it) * corpus.getJSONObject("trainTokens").getDouble(it) }
        }
        val pairs = file!!.readLines().map { it.split('\t') }.filter { it[0] == split }
            .map { Pair5(it[1], it[2], it[3], it[4]) }
            .filter { loaded.dictionary.containsKey(it.target) && !loaded.dictionary.containsKey(it.typed) && it.typed !in loaded.aliases }
            .groupBy { it.set }.flatMap { (_, rows) -> rows.shuffled(java.util.Random(SEED)).take(limit) }
        println("[context] $split: ${pairs.groupingBy { it.set }.eachCount()}, ${settings.size} settings")

        fun ok(out: String, target: String) = out.equals(target, true) || out.equals(loaded.aliases[target], true)
        val fixed = Array(settings.size) { ConcurrentHashMap<String, AtomicInteger>() }
        val broken = Array(settings.size) { ConcurrentHashMap<String, AtomicInteger>() }
        val right = ConcurrentHashMap<String, AtomicInteger>()
        val done = AtomicInteger()
        val out = File("build/eval/context-autocorrect/$split.jsonl").apply { parentFile.mkdirs() }
        out.bufferedWriter().use { writer ->
            pairs.parallelStream().forEach { p ->
                val base = predictor.autoCorrect(p.typed, AutocorrectTuning.DEFAULT)
                val outs = settings.map { s ->
                    val lm = models.getValue(s.model)
                    predictor.autoCorrect(p.typed, AutocorrectTuning.DEFAULT, contextCost = { word ->
                        -s.weight * ln(ratio(lm, p.prev, word, tokens.getValue(s.model), s.prior)).toFloat()
                    })
                }
                val was = ok(base, p.target)
                if (was) right.getOrPut(p.set) { AtomicInteger() }.incrementAndGet()
                outs.forEachIndexed { i, o ->
                    if (ok(o, p.target) && !was) fixed[i].getOrPut(p.set) { AtomicInteger() }.incrementAndGet()
                    if (!ok(o, p.target) && was) broken[i].getOrPut(p.set) { AtomicInteger() }.incrementAndGet()
                }
                val line = JSONObject().put("set", p.set).put("prev", p.prev).put("typed", p.typed).put("target", p.target)
                    .put("base", base).put("out", JSONArray(outs)).toString()
                synchronized(writer) { writer.appendLine(line) }
                done.incrementAndGet().let { if (it % 1000 == 0) println("[context] $it / ${pairs.size}") }
            }
        }
        for (set in pairs.map { it.set }.distinct()) {
            val n = pairs.count { it.set == set }
            println("[context] $set: $n pairs, right without context ${right[set]}")
            settings.forEachIndexed { i, s ->
                println("[context]   $set $s fixed ${fixed[i][set] ?: 0} broken ${broken[i][set] ?: 0}")
            }
        }
    }

    /** `(seen + prior) / (expected + prior)`; see `scripts/swipe_ranking_tune.py`. */
    private fun ratio(lm: StaticContextLm, prev: String, word: String, tokens: Double, prior: Double): Double {
        if (!lm.hasContext(prev)) return 1.0
        val plain = lm.contextRatio(prev, word).toDouble()
        val expected = tokens * lm.unigram(prev) * lm.unigram(word)
        return (plain * expected + prior + 1e-9) / (expected + prior + 1e-9)
    }

    private fun predictor(loaded: ShippedTapDictionary.Loaded): WordPredictor {
        val config = org.objenesis.ObjenesisStd().newInstance(Config::class.java).apply {
            autocorrect_enabled = true
            autocorrect_min_word_length = Defaults.AUTOCORRECT_MIN_WORD_LENGTH
            autocorrect_char_match_threshold = Defaults.AUTOCORRECT_CHAR_MATCH_THRESHOLD
            autocorrect_max_length_diff = Defaults.AUTOCORRECT_MAX_LENGTH_DIFF
            autocorrect_confidence_min_frequency = Defaults.AUTOCORRECT_MIN_FREQUENCY
            autocorrect_prefix_length = Defaults.AUTOCORRECT_PREFIX_LENGTH
        }
        val p = org.objenesis.ObjenesisStd().newInstance(WordPredictor::class.java)
        fun set(name: String, value: Any?) =
            WordPredictor::class.java.getDeclaredField(name).apply { isAccessible = true }.set(p, value)
        set("dictionary", AtomicReference<MutableMap<String, Int>>(loaded.dictionary))
        set("prefixIndex", AtomicReference<MutableMap<String, MutableSet<String>>>(loaded.prefixIndex))
        set("contractionAliases", loaded.aliases)
        set("customAndUserWords", emptySet<String>())
        set("disabledWords", mutableSetOf<String>())
        set("userWordOriginalCase", ConcurrentHashMap<String, String>())
        set("config", config)
        set("cachedMaxFreqForSize", -1)
        set("secondaryIndex", null)
        set("secondaryLanguageCode", "none")
        return p
    }

    private companion object {
        const val SEED = 20261222L
        val DEV_GRID = listOf("tap", "swipe").flatMap { m ->
            listOf("0", "1").flatMap { a -> listOf("0.03", "0.06", "0.1", "0.15", "0.2", "0.3").map { w -> "$m:$w:$a" } }
        }.joinToString(",")
    }
}
