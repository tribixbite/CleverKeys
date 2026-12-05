package tribixbite.cleverkeys.autocorrect

import android.util.Log
import io.mockk.every
import io.mockk.just
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkStatic
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.BinaryDictionaryParser
import tribixbite.cleverkeys.Config
import tribixbite.cleverkeys.WordPredictor

/**
 * On-demand autocorrect PERFORMANCE harness (not a regression test).
 *
 * Uses only stable APIs so the same file compiles against a baseline checkout:
 *
 * ```
 * scripts/gradle-guard.sh runMockTests -PtestClass=autocorrect.AutocorrectBenchmark
 * ```
 *
 * Prints, for the real bundled 300k-word Italian pack: the dictionary-parse time, the lazy
 * autocorrect index build, and median/p90 µs per `autoCorrect` over a typo corpus and a mixed
 * corpus. Each measurement is the median of 15 rounds after 8 warmup rounds.
 */
class AutocorrectBenchmark {

    companion object {
        private lateinit var predictor: WordPredictor
        private lateinit var typoCorpus: List<String>
        private lateinit var mixedCorpus: List<String>

        private const val PACK = "scripts/dictionaries/langpack-it-plus.zip"

        @JvmStatic
        @BeforeClass
        fun setUp() {
            mockkStatic(Log::class)
            every { Log.d(any(), any()) } returns 0
            every { Log.i(any(), any()) } returns 0
            every { Log.w(any(), any<String>()) } returns 0
            every { Log.e(any(), any()) } returns 0
            every { Log.e(any(), any(), any()) } returns 0
            mockkStatic(android.os.Trace::class)
            every { android.os.Trace.beginSection(any()) } just runs
            every { android.os.Trace.endSection() } just runs

            val bytes = ZipFile(File(PACK)).use { zip ->
                zip.getInputStream(zip.getEntry("dictionary.bin")).use { it.readBytes() }
            }

            // Parse timing: fresh presized maps, median of 5 (JIT warm after round 1).
            val parseTimes = ArrayList<Double>()
            var dict: LinkedHashMap<String, Int>? = null
            var index: LinkedHashMap<String, MutableSet<String>>? = null
            for (round in 0 until 5) {
                val d = LinkedHashMap<String, Int>(400_002)
                val i = LinkedHashMap<String, MutableSet<String>>(32_768)
                val t = System.nanoTime()
                val result = BinaryDictionaryParser.parseWithPrefixIndex(
                    ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN), d, i
                )
                check(result is BinaryDictionaryParser.Result.Loaded) { "pack dictionary did not parse: $result" }
                parseTimes += (System.nanoTime() - t) / 1e6
                dict = d
                index = i
            }
            parseTimes.sort()
            println("[bench] dictionary parse median=${"%.1f".format(parseTimes[parseTimes.size / 2])} ms " +
                "min=${"%.1f".format(parseTimes.first())} max=${"%.1f".format(parseTimes.last())} " +
                "(${dict!!.size} words, ${index!!.size} prefixes)")
            for (p in listOf("c", "ca", "cas", "casa", "s", "st", "sta", "star")) {
                println("[bench] prefix '$p' -> ${index!![p]?.size ?: 0} candidate words")
            }

            val aliases = HashMap<String, String>()
            val config = org.objenesis.ObjenesisStd().newInstance(Config::class.java).apply {
                autocorrect_enabled = true
                autocorrect_min_word_length = 2
                autocorrect_char_match_threshold = 0.65f
                autocorrect_max_length_diff = 2
                autocorrect_confidence_min_frequency = 100
                autocorrect_prefix_length = 0
                swipe_debug_detailed_logging = false
            }

            predictor = org.objenesis.ObjenesisStd().newInstance(WordPredictor::class.java)
            setField("dictionary", java.util.concurrent.atomic.AtomicReference(dict))
            setField("prefixIndex", java.util.concurrent.atomic.AtomicReference(index))
            setField("contractionAliases", aliases)
            setField("realWordContractionKeys", emptySet<String>())
            setField("customAndUserWords", emptySet<String>())
            setField("disabledWords", mutableSetOf<String>())
            setField("shadowedBaseFrequencies", HashMap<String, Int>())
            setField("userWordOriginalCase", HashMap<String, String>())
            setField("config", config)
            setField("cachedMaxFreqForSize", -1)
            setField("dictionaryLanguageOrNull", "it")
            // Production publishes the gate at dictionary load; set it so the harness measures the
            // serving path (a null gate would re-derive one per autoCorrect call).
            setField("correctionGate", CorrectionGate("it", WordOrigins.NONE, setOf("it")))
            setField("autocorrectBuckets", null)
            setField("autocorrectBucketsDict", null)
            setField("autocorrectBucketsSize", -1)
            setField("autocorrectBucketsGeneration", 0L)
            setField("autocorrectBucketsLock", Any())

            // Index build: force a rebuild and time it.
            val genField = WordPredictor::class.java.getDeclaredField("autocorrectBucketsGeneration")
            genField.isAccessible = true
            val bucketsField = WordPredictor::class.java.getDeclaredField("autocorrectBuckets")
            bucketsField.isAccessible = true
            val build = WordPredictor::class.java.getDeclaredMethod("autocorrectBucketsFor", Map::class.java)
            build.isAccessible = true
            genField.set(predictor, (genField.get(predictor) as Long) + 1)
            bucketsField.set(predictor, null)
            val t = System.nanoTime()
            build.invoke(predictor, dict)
            println("[bench] autocorrect index build: ${"%.1f".format((System.nanoTime() - t) / 1e6)} ms")

            val words = ZipFile(File(PACK)).use { zip ->
                zip.getInputStream(zip.getEntry("unigrams.txt")).bufferedReader().useLines { lines ->
                    lines.map { it.trim() }
                        .filter { it.length in 5..10 && it.all { c -> c in 'a'..'z' || c in "àèéìíòóùú'" } }
                        .distinct()
                        .take(120)
                        .toList()
                }
            }
            typoCorpus = words.mapIndexed { i, w -> typo(w, i % 3) }
            mixedCorpus = buildList {
                for ((i, w) in words.withIndex()) add(if (i % 2 == 0) typo(w, i % 3) else w)
            }
            repeat(8) { round -> typoCorpus.forEachIndexed { i, w -> predictor.autoCorrect(if (round % 2 == 0) w else typo(w, i % 3)) } }
        }

        @JvmStatic
        @AfterClass
        fun tearDown() {
            unmockkStatic(Log::class)
            unmockkStatic(android.os.Trace::class)
        }

        private fun typo(word: String, kind: Int): String {
            if (word.length < 4) return word + "x"
            return when (kind) {
                0 -> word.substring(0, 1) + word[2] + word[1] + word.substring(3) // adjacent swap
                1 -> word.substring(0, 1) + 'x' + word.substring(2)               // substitution
                else -> word.substring(0, word.length / 2) + word.substring(word.length / 2 + 1) // deletion
            }
        }

        private fun setField(name: String, value: Any?) {
            val field = WordPredictor::class.java.getDeclaredField(name)
            field.isAccessible = true
            field.set(predictor, value)
        }
    }

    private fun measure(name: String, corpus: List<String>, rounds: Int = 15) {
        val times = ArrayList<Double>(rounds)
        repeat(rounds) {
            val t = System.nanoTime()
            for (w in corpus) predictor.autoCorrect(w)
            times += (System.nanoTime() - t).toDouble() / corpus.size
        }
        times.sort()
        val med = times[times.size / 2]
        val p90 = times[(times.size * 9 / 10).coerceAtMost(times.size - 1)]
        println("[bench] $name (${corpus.size} words x $rounds): median=${"%.0f".format(med / 1000)} µs/op " +
            "p90=${"%.0f".format(p90 / 1000)} µs/op min=${"%.0f".format(times.first() / 1000)} µs/op")
    }

    @Test
    fun bench() {
        measure("typos", typoCorpus)
        measure("mixed", mixedCorpus)
        for (p in listOf("c", "ca", "cas", "casa")) {
            val times = ArrayList<Double>(9)
            repeat(6) { predictor.predictWordsWithScores(p) }
            repeat(9) {
                val t = System.nanoTime()
                predictor.predictWordsWithScores(p)
                times += (System.nanoTime() - t) / 1e3
            }
            times.sort()
            println("[bench] predict('$p') median=${"%.0f".format(times[times.size / 2])} µs")
        }
    }
}
