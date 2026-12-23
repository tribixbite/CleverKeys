package tribixbite.cleverkeys.autocorrect

import android.content.Context
import android.os.Trace
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.BigramModel
import tribixbite.cleverkeys.Config
import tribixbite.cleverkeys.Defaults
import tribixbite.cleverkeys.ShippedTapDictionary
import tribixbite.cleverkeys.StaticContextLm
import tribixbite.cleverkeys.WordPredictor
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * The previous word in space-bar autocorrect ([AutocorrectSentenceContext]), through
 * `WordPredictor.autoCorrectAfter` on the shipped dictionary and model.
 */
class AutocorrectSentenceContextTest {

    private lateinit var predictor: WordPredictor

    @Before
    fun setUp() {
        mockkStatic(Log::class, Trace::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Trace.beginSection(any()) } just runs
        every { Trace.endSection() } just runs
        KeyAdjacency.setLayoutLetters(emptyMap())
        KeyAdjacency.resetLayout()
        val loaded = ShippedTapDictionary.withContractionAliases()
        val lm = StaticContextLm.parse(File("src/main/assets/lm_swipe/en.cklm").readBytes()).withReplaceAliases(loaded.aliases)
        val bigrams = mockk<BigramModel>(relaxed = true)
        every { bigrams.swipeLmFor(any(), "en") } returns lm
        val config = ObjenesisStd().newInstance(Config::class.java).apply {
            autocorrect_enabled = true
            autocorrect_min_word_length = Defaults.AUTOCORRECT_MIN_WORD_LENGTH
            autocorrect_char_match_threshold = Defaults.AUTOCORRECT_CHAR_MATCH_THRESHOLD
            autocorrect_max_length_diff = Defaults.AUTOCORRECT_MAX_LENGTH_DIFF
            autocorrect_confidence_min_frequency = Defaults.AUTOCORRECT_MIN_FREQUENCY
            autocorrect_prefix_length = Defaults.AUTOCORRECT_PREFIX_LENGTH
        }
        predictor = ObjenesisStd().newInstance(WordPredictor::class.java)
        set("context", mockk<Context>(relaxed = true))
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
        set("currentLanguage", "en")
        set("dictionaryLanguageOrNull", "en")
        set("bigramModel", bigrams)
    }

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun `the previous word picks between two plausible corrections`() {
        // Each is wrong without context and right with it (development half of the evaluation).
        for ((previous, typed, wanted) in listOf(
            Triple("we", "ony", "only"), Triple("it", "migh", "might"), Triple("nobel", "leace", "peace"),
        )) {
            assertWithMessage("$typed alone").that(predictor.autoCorrect(typed)).isNotEqualTo(wanted)
            assertWithMessage("$previous $typed").that(predictor.autoCorrectAfter(typed, previous)).isEqualTo(wanted)
        }
    }

    @Test
    fun `a word that is right, or has no plausible correction, stays whatever comes before it`() {
        for (typed in listOf("eating", "with", "sheikh", "zzxqvk")) {
            assertWithMessage(typed).that(predictor.autoCorrectAfter(typed, "been")).isEqualTo(typed)
        }
    }

    @Test
    fun `a previous word the model does not know changes nothing`() {
        for (typed in listOf("ony", "migh", "teh")) {
            assertThat(predictor.autoCorrectAfter(typed, "zyzzyva")).isEqualTo(predictor.autoCorrect(typed))
        }
    }

    @Test
    fun `another typing language is left alone`() {
        set("currentLanguage", "de")
        set("dictionaryLanguageOrNull", "de")
        assertThat(predictor.autoCorrectAfter("ony", "we")).isEqualTo(predictor.autoCorrect("ony"))
    }

    @Test
    fun `the previous word is read from the text in front of the typed word`() {
        fun read(text: String?, typed: String) = AutocorrectSentenceContext.previousWord(text, typed)
        assertThat(read("the file wich", "wich")).isEqualTo("file")
        // At the space press the space is already in the editor.
        assertThat(read("the file wich ", "wich")).isEqualTo("file")
        // A sentence start has none; an editor that does not show the word is not trusted.
        assertThat(read("Done. Wich", "Wich")).isEqualTo("")
        assertThat(read("Wich", "Wich")).isEqualTo("")
        assertThat(read("the file", "wich")).isNull()
        assertThat(read(null, "wich")).isNull()
    }

    private fun set(name: String, value: Any?) =
        WordPredictor::class.java.getDeclaredField(name).apply { isAccessible = true }.set(predictor, value)
}
