package tribixbite.cleverkeys

import android.content.Context
import android.os.Handler
import android.util.Log
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.autocorrect.AutocorrectMemo
import tribixbite.cleverkeys.autocorrect.FrequencyFloor
import java.util.concurrent.ConcurrentHashMap

/**
 * Pre-tag audit P5 (543a8fda7), the predictor's half. [AutocorrectMemoLanguageSwapTest] pins that
 * the space-commit memo's key holds the languages in order and a correction-state token, with a
 * STUB predictor that hands out both. Nothing pinned that the real [WordPredictor] hands out a
 * token that changes when what it corrects into changes: with `correctionStateToken()` constant,
 * or a secondary publish that forgot to rebuild the correction gate, that test stays green and a
 * pack re-imported for the active secondary serves the old correction from the memo.
 *
 * Here the handler's memo reads a real `WordPredictor` (its `autoCorrect` counted, everything
 * else its own code): the token is the same object between two reads with nothing loaded in
 * between (a per-call identity would make every read a miss and put the sweep back on the main
 * thread at every space), and every secondary publish (the same language again, another
 * language, none) is a miss.
 *
 * Mock tier: Objenesis handler and predictor with the fields these paths read, as in
 * [AutocorrectMemoLanguageSwapTest] and [SecondaryDisabledReloadRaceTest].
 */
class AutocorrectMemoPredictorStateTest {

    private val objenesis = ObjenesisStd()
    private lateinit var handler: SuggestionHandler
    private lateinit var predictor: WordPredictor
    private var sweeps = 0

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0

        val config = objenesis.newInstance(Config::class.java)
        config.autocorrect_enabled = true
        config.autocorrect_min_word_length = 2
        config.autocorrect_char_match_threshold = 0.65f
        config.autocorrect_max_length_diff = 2
        config.autocorrect_confidence_min_frequency = FrequencyFloor.SLIDER_MIN
        config.autocorrect_prefix_length = 0

        predictor = spyk(objenesis.newInstance(WordPredictor::class.java))
        predictor.setField("context", mockk<Context>(relaxed = true))
        predictor.setField("config", config)
        predictor.setField("currentLanguage", "en")
        predictor.setField("dictionaryLanguageOrNull", "en")
        predictor.setField("customAndUserWords", emptySet<String>())
        predictor.setField("disabledWords", mutableSetOf<String>())
        predictor.setField("userWordOriginalCase", ConcurrentHashMap<String, String>())
        // The sweep itself is not under test: count it.
        every { predictor.autoCorrect(any<String>()) } answers {
            sweeps++
            firstArg()
        }
        predictor.publish(NormalizedPrefixIndex(), "fr")

        handler = objenesis.newInstance(SuggestionHandler::class.java)
        handler.setField(SuggestionHandler::class.java, "config", config)
        handler.setField(SuggestionHandler::class.java, "predictionTasks", mockk<PredictionTaskRunner>(relaxed = true))
        handler.setField(SuggestionHandler::class.java, "mainHandler", mockk<Handler>(relaxed = true))
        handler.setField(SuggestionHandler::class.java, "autocorrectMemo", AutocorrectMemo())
    }

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun `with nothing loaded in between the predictor's state is one identity and the memo serves`() {
        assertWithMessage("a published correction state").that(predictor.correctionStateToken()).isNotNull()
        assertWithMessage("the same state object on every read")
            .that(predictor.correctionStateToken()).isSameInstanceAs(predictor.correctionStateToken())
        assertWithMessage("languages, primary first").that(predictor.correctionLanguages().toList())
            .containsExactly("en", "fr").inOrder()

        memoized("hvae")
        memoized("hvae")
        assertWithMessage("sweeps for two reads of the same word, nothing loaded in between").that(sweeps).isEqualTo(1)
    }

    @Test
    fun `the same secondary published again is a memo miss`() {
        memoized("hvae")
        predictor.publish(NormalizedPrefixIndex(), "fr") // the pack re-imported: same languages, new lists
        memoized("hvae")
        assertWithMessage("sweeps after the secondary was published again").that(sweeps).isEqualTo(2)
    }

    @Test
    fun `the same word after another previous word is a memo miss`() {
        every { predictor.autoCorrectAfter(any(), any()) } answers {
            sweeps++
            firstArg()
        }
        memoized("wich", "file")
        memoized("wich", "file")
        assertWithMessage("sweeps after the same previous word").that(sweeps).isEqualTo(1)
        memoized("wich", "coffee")
        assertWithMessage("sweeps after another previous word").that(sweeps).isEqualTo(2)
        memoized("wich")
        assertWithMessage("sweeps without one").that(sweeps).isEqualTo(3)
    }

    @Test
    fun `another secondary and no secondary are memo misses with the languages they leave`() {
        memoized("hvae")

        predictor.publish(NormalizedPrefixIndex(), "de")
        assertWithMessage("languages after German replaced French")
            .that(predictor.correctionLanguages().toList()).containsExactly("en", "de").inOrder()
        memoized("hvae")
        assertWithMessage("sweeps after another secondary was published").that(sweeps).isEqualTo(2)

        predictor.publish(null, "none")
        assertWithMessage("languages after the secondary was unloaded")
            .that(predictor.correctionLanguages().toList()).containsExactly("en")
        memoized("hvae")
        assertWithMessage("sweeps after the secondary was unloaded").that(sweeps).isEqualTo(3)
    }

    // ── fixtures ────────────────────────────────────────────────────────────────────────

    /** `SuggestionHandler.memoizedAutoCorrect` (private): what the space path and the bar call. */
    private fun memoized(word: String, previous: String? = null): String {
        val method = SuggestionHandler::class.java.getDeclaredMethod(
            "memoizedAutoCorrect", Predictor::class.java, String::class.java, String::class.java
        )
        method.isAccessible = true
        return method.invoke(handler, predictor, word, previous) as String
    }

    /** `WordPredictor.publishSecondary` (private): what every secondary load and unload calls. */
    private fun WordPredictor.publish(index: NormalizedPrefixIndex?, language: String) {
        val method = WordPredictor::class.java.getDeclaredMethod(
            "publishSecondary", NormalizedPrefixIndex::class.java, String::class.java, Set::class.java
        )
        method.isAccessible = true
        method.invoke(this, index, language, emptySet<String>())
    }

    private fun Any.setField(name: String, value: Any?) = setField(WordPredictor::class.java, name, value)

    private fun Any.setField(owner: Class<*>, name: String, value: Any?) {
        val field = owner.getDeclaredField(name)
        field.isAccessible = true
        field.set(this, value)
    }
}
