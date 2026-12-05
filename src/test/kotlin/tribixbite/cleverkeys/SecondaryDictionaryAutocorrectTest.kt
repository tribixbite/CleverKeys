package tribixbite.cleverkeys

import android.util.Log
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.util.concurrent.atomic.AtomicReference
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.autocorrect.FrequencyFloor

/**
 * Dual-language autocorrect: with a non-English PRIMARY dictionary (Italian here) and an
 * English SECONDARY dictionary active, a real English word must be recognized as legitimate
 * vocabulary and left alone instead of being swept into an Italian lookalike.
 *
 * The fork's original fix (2026-08-30) added a secondary-index membership check to step 1.
 * Upstream now has the same check plus its evaluated `secondaryWordYields` bypass margin
 * (docs/eval/2026-11-26-secondary-bypass-gate.md): a primary correction must be far more
 * frequent than the secondary word to win. These tests pin the practical outcome on the
 * fork's Italian+English pair.
 *
 * Harness: Objenesis-built predictors with private fields injected, mirroring
 * [tribixbite.cleverkeys.autocorrect.AutoCorrectEndToEndTest]. Mock tier for `Log`.
 */
class SecondaryDictionaryAutocorrectTest {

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
            config = org.objenesis.ObjenesisStd().newInstance(Config::class.java)
        }

        @JvmStatic
        @AfterClass
        fun tearDownClass() = unmockkStatic(Log::class)
    }

    @Before
    fun resetConfig() {
        config.autocorrect_enabled = true
        config.autocorrect_min_word_length = 2
        config.autocorrect_char_match_threshold = 0.65f
        config.autocorrect_max_length_diff = 2
        config.autocorrect_confidence_min_frequency = FrequencyFloor.SLIDER_MIN
        config.autocorrect_prefix_length = 0
        config.swipe_debug_detailed_logging = false
    }

    private fun italianPrimary(): LinkedHashMap<String, Int> = linkedMapOf(
        "ciao" to 990_000,
        "che" to 950_000,
        "tre" to 800_000,
    )

    private fun englishSecondary(): NormalizedPrefixIndex {
        val index = NormalizedPrefixIndex()
        index.addWord("the", 20)
        index.addWord("hello", 10)
        index.addWord("because", 30)
        index.addWord("thanks", 40)
        return index
    }

    private fun predictor(secondary: NormalizedPrefixIndex?): WordPredictor {
        val p = org.objenesis.ObjenesisStd().newInstance(WordPredictor::class.java)
        setField(p, "dictionary", AtomicReference(italianPrimary()))
        setField(p, "prefixIndex", AtomicReference(HashMap<String, MutableSet<String>>()))
        setField(p, "contractionAliases", emptyMap<String, String>())
        setField(p, "customAndUserWords", emptySet<String>())
        setField(p, "disabledWords", mutableSetOf<String>())
        setField(p, "shadowedBaseFrequencies", HashMap<String, Int>())
        setField(p, "userWordOriginalCase", HashMap<String, String>())
        setField(p, "config", config)
        setField(p, "cachedMaxFreqForSize", -1)
        setField(p, "recentWords", mutableListOf<String>())
        setField(p, "dictionaryLanguageOrNull", "it")
        setField(p, "currentLanguage", "it")
        setField(p, "autocorrectBuckets", null)
        setField(p, "autocorrectBucketsDict", null)
        setField(p, "autocorrectBucketsSize", -1)
        setField(p, "autocorrectBucketsGeneration", 0L)
        setField(p, "autocorrectBucketsLock", Any())
        if (secondary != null) {
            setField(p, "secondaryIndex", secondary)
            setField(p, "secondaryLanguageCode", "en")
            setField(p, "secondaryDisabledWords", emptySet<String>())
        }
        return p
    }

    private fun setField(instance: WordPredictor, name: String, value: Any?) {
        val field = WordPredictor::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(instance, value)
    }

    @Test
    fun englishWordInSecondaryDictionaryIsNotAutocorrectedUnderItalianPrimary() {
        val p = predictor(englishSecondary())
        assertEquals("the", p.autoCorrect("the"))
        assertEquals("hello", p.autoCorrect("hello"))
        assertEquals("because", p.autoCorrect("because"))
    }

    @Test
    fun casingOfAKnownSecondaryWordIsPreserved() {
        val p = predictor(englishSecondary())
        assertEquals("The", p.autoCorrect("The"))
        assertEquals("Because", p.autoCorrect("Because"))
    }

    @Test
    fun withoutTheSecondaryDictionaryTheSameEnglishWordIsMangled() {
        val p = predictor(secondary = null)
        // Control: "the" is not in the Italian primary vocabulary and has no secondary
        // index to protect it, so the sweep rewrites it into an Italian lookalike.
        assertNotEquals("the", p.autoCorrect("the"))
    }

    @Test
    fun primaryLanguageTypoCorrectionStillWorksWithASecondaryLoaded() {
        val p = predictor(englishSecondary())
        // Doubled-letter elongation of "ciao" must still fire: the sweep is not disabled.
        assertEquals("ciao", p.autoCorrect("cciao"))
    }

    @Test
    fun secondaryMembershipRespectsADisabledWord() {
        val p = predictor(englishSecondary())
        @Suppress("UNCHECKED_CAST")
        val disabled = WordPredictor::class.java.getDeclaredField("disabledWords").let {
            it.isAccessible = true
            it.get(p) as MutableSet<String>
        }
        disabled.add("the")
        val result = p.autoCorrect("the")
        assertWithMessage("a user-disabled word must not be frozen by secondary membership")
            .that(result).isNotEqualTo("the")
    }
}
