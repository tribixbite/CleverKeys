package tribixbite.cleverkeys.autocorrect

import android.util.Log
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.util.concurrent.atomic.AtomicReference
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.Config
import tribixbite.cleverkeys.WordPredictor

/**
 * Pins the fork's autocorrect length-bucket index (2026-08-30) against the legacy
 * full-dictionary walk.
 *
 * The production sweep is allowed to be faster, never different: for the same
 * dictionary/config the bucketed path must return exactly what a predictor with no
 * index returns. The test also pins that a dictionary mutation of the SAME size
 * retires the index (an added target must become reachable at once), and that replacing
 * the map with another of the same size does not serve the old bucket.
 *
 * Harness: Objenesis-built predictors with private fields injected, like
 * [AutoCorrectEndToEndTest]. Mock tier because `autoCorrect` logs through `android.util.Log`.
 */
class AutocorrectSweepIndexTest {

    companion object {
        private lateinit var config: Config

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            mockkStatic(Log::class)
            every { Log.d(any(), any()) } returns 0
            every { Log.i(any(), any()) } returns 0
            every { Log.w(any(), any<String>()) } returns 0
            every { Log.e(any(), any()) } returns 0
            every { Log.e(any(), any(), any()) } returns 0
        }

        @JvmStatic
        @AfterClass
        fun tearDownClass() = unmockkStatic(Log::class)

        private fun dict(): LinkedHashMap<String, Int> = linkedMapOf(
            "the" to 1_000_000,
            "ten" to 900_000,
            "tea" to 850_000,
            "hello" to 800_000,
            "help" to 750_000,
            "helm" to 700_000,
            "luna" to 650_000,
            "lune" to 600_000,
            "question" to 550_000,
            "quest" to 500_000,
            "because" to 450_000,
            "become" to 400_000,
            "tomorrow" to 350_000,
            "tomato" to 300_000,
        )
    }

    @Before
    fun resetConfig() {
        config = org.objenesis.ObjenesisStd().newInstance(Config::class.java).apply {
            autocorrect_enabled = true
            autocorrect_min_word_length = 2
            autocorrect_char_match_threshold = 0.65f
            autocorrect_max_length_diff = 2
            autocorrect_confidence_min_frequency = FrequencyFloor.SLIDER_MIN
            autocorrect_prefix_length = 0
            swipe_debug_detailed_logging = false
        }
    }

    private fun predictor(
        dictionary: MutableMap<String, Int>,
        withBuckets: Boolean,
        disablePrefilter: Boolean = false,
    ): WordPredictor {
        val p = org.objenesis.ObjenesisStd().newInstance(WordPredictor::class.java)
        setField(p, "dictionary", AtomicReference(dictionary))
        setField(p, "prefixIndex", AtomicReference(HashMap<String, MutableSet<String>>()))
        setField(p, "contractionAliases", emptyMap<String, String>())
        setField(p, "customAndUserWords", emptySet<String>())
        setField(p, "disabledWords", mutableSetOf<String>())
        setField(p, "shadowedBaseFrequencies", HashMap<String, Int>())
        setField(p, "userWordOriginalCase", HashMap<String, String>())
        setField(p, "config", config)
        setField(p, "cachedMaxFreqForSize", -1)
        setField(p, "dictionaryLanguageOrNull", "en")
        setField(p, "autocorrectPrefilterDisabled", disablePrefilter)
        if (withBuckets) {
            setField(p, "autocorrectBuckets", null)
            setField(p, "autocorrectBucketsDict", null)
            setField(p, "autocorrectBucketsSize", -1)
            setField(p, "autocorrectBucketsGeneration", 0L)
            setField(p, "autocorrectBucketsLock", Any())
        }
        return p
    }

    private fun setField(instance: WordPredictor, name: String, value: Any?) {
        val field = WordPredictor::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(instance, value)
    }

    private fun getField(instance: WordPredictor, name: String): Any? {
        val field = WordPredictor::class.java.getDeclaredField(name)
        field.isAccessible = true
        return field.get(instance)
    }

    private fun assertSameAsLegacy(vararg inputs: String) {
        val legacy = predictor(dict(), withBuckets = false)
        val optimized = predictor(dict(), withBuckets = true)
        var changed = 0
        for (input in inputs) {
            val want = legacy.autoCorrect(input)
            val got = optimized.autoCorrect(input)
            assertWithMessage("bucketed sweep diverged for '$input'").that(got).isEqualTo(want)
            if (want != input) changed++
        }
        assertWithMessage("test inputs must exercise real corrections").that(changed).isAtLeast(1)
    }

    @Test
    fun bucketedSweep_matchesLegacy_fullLengthBand() {
        assertSameAsLegacy(
            "teh", "hte", "helo", "hlep", "lna", "questin", "becuase", "tommorow",
            "ten", "tea", "hello", "zqjxvqz",
        )
    }

    @Test
    fun bucketedSweep_matchesLegacy_withPrefixFilter() {
        config.autocorrect_prefix_length = 2
        assertSameAsLegacy("teh", "helo", "questin", "becuase", "tommorow")
    }

    @Test
    fun bucketedSweep_matchesLegacy_withTighterAndWiderLengthBands() {
        config.autocorrect_max_length_diff = 0
        assertSameAsLegacy("teh", "helo", "lna")
        config.autocorrect_max_length_diff = 3
        assertSameAsLegacy("teh", "helo", "lna", "questin", "becuase")
    }

    @Test
    fun anIncrementalEditOfTheSameSize_retiresTheIndex() {
        val p = predictor(dict(), withBuckets = true)
        // Build the index.
        assertEquals("the", p.autoCorrect("teh"))
        assertWithMessage("index built").that(getField(p, "autocorrectBuckets")).isNotNull()

        // Same-size swap: remove "the", add "tea" (both are dictionary entries; the map size
        // does not change, so only the explicit invalidation can tell the sweep about it).
        val update = WordPredictor::class.java.getDeclaredMethod(
            "handleIncrementalUpdate", Map::class.java, Set::class.java,
        ).apply { isAccessible = true }
        update.invoke(p, mapOf("tea" to 1_000_000), setOf("the"))

        assertNull("the index must be retired by a dictionary edit",
            getField(p, "autocorrectBuckets"))
        // A fresh legacy predictor over the mutated map is the oracle.
        @Suppress("UNCHECKED_CAST")
        val mutated = (getField(p, "dictionary") as AtomicReference<MutableMap<String, Int>>).get()
        val oracle = predictor(LinkedHashMap(mutated), withBuckets = false)
        for (input in listOf("teh", "teaa", "tea", "ten")) {
            assertWithMessage("post-edit '$input'").that(p.autoCorrect(input))
                .isEqualTo(oracle.autoCorrect(input))
        }
        assertNotEquals("the removed target must not be offered", "the", p.autoCorrect("teh"))
    }

    @Test
    fun replacingTheMapWithOneOfTheSameSize_doesNotServeTheOldIndex() {
        val p = predictor(dict(), withBuckets = true)
        assertEquals("the", p.autoCorrect("teh"))

        val replacement = dict().apply {
            remove("the")
            this["tea"] = 1_000_000
        }
        setField(p, "dictionary", AtomicReference(replacement))
        // No explicit invalidation: the identity check alone must rebuild.
        val oracle = predictor(LinkedHashMap(replacement), withBuckets = false)
        assertEquals(oracle.autoCorrect("teh"), p.autoCorrect("teh"))
        assertNotEquals("the", p.autoCorrect("teh"))
    }

    /**
     * The ±length pre-filter in `gatedCandidates` must only ever SKIP candidates the weighted
     * DP would reject. A predictor with the filter disabled (the pre-2026-12 path: every
     * candidate gets the DP) is the oracle for a corpus that mixes same-length typo classes,
     * one- and two-char length diffs, accented and non-Latin words (which bypass the ASCII
     * filter), short words (where the substitution allowance is widest) and unknowns.
     */
    @Test
    fun prefilter_isExactlyEquivalentToTheFullWeightedSweep() {
        val words = listOf(
            "casa", "case", "casi", "cassa", "casse", "casta", "cesto", "cesso", "città",
            "citta", "perché", "perche", "poiché", "poiche", "luna", "lune", "lunetta",
            "sole", "sola", "solo", "soli", "sale", "salire", "salto", "saltare",
            "bello", "bella", "belli", "belle", "banca", "banco", "bagno", "bagni",
            "mangiare", "mangiato", "mandare", "mandato", "mentre", "monte", "monteverde",
            "questo", "questa", "questi", "queste", "quello", "quella", "quelli",
            "трава", "трави", "книга", "книги",
        )
        val dictionary = LinkedHashMap<String, Int>()
        words.forEachIndexed { i, w -> dictionary[w] = 1_000_000 - i * 7_000 }
        val corpus = listOf(
            // same length, 1–2 substitutions / transpositions
            "caza", "caze", "cesa", "citta", "perche", "poiche", "lna", "sle", "solo", "salli",
            "bela", "banca", "bango", "banco", "qesto", "qusta", "queli",
            // ±1 and ±2 (insertions/deletions)
            "casaa", "cassaa", "cass", "cassa", "cestoo", "cest", "perch", "perchee",
            "lunettaa", "lunett", "sallire", "saliree", "mangiatoo", "mangiat", "mandatto",
            // accents (non-ASCII: must bypass the ASCII pre-filter and still match)
            "città", "cittá", "perchè", "perchèe", "poichè", "poichèe",
            // non-Latin (also bypasses the ASCII pre-filter)
            "травы", "книгаа", "книг",
            // short words, where the substitution allowance is widest
            "sl", "so", "bn", "cs", "tz",
            // unknown / no correction expected
            "zzzzzz", "qwrtp", "xkcd",
        )
        val filtered = predictor(LinkedHashMap(dictionary), withBuckets = true)
        val oracle = predictor(LinkedHashMap(dictionary), withBuckets = true, disablePrefilter = true)
        var changed = 0
        for (input in corpus) {
            val want = oracle.autoCorrect(input)
            val got = filtered.autoCorrect(input)
            assertWithMessage("pre-filter diverged for '$input'").that(got).isEqualTo(want)
            if (want != input) changed++
        }
        assertWithMessage("corpus must exercise real corrections").that(changed).isAtLeast(5)
    }
}
