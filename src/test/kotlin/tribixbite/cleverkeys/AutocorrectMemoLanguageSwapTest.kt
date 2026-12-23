package tribixbite.cleverkeys

import android.os.Handler
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.autocorrect.AutocorrectMemo
import tribixbite.cleverkeys.autocorrect.FrequencyFloor

/**
 * Pre-tag audit P5 (2026-12-02): the space-commit memo must not survive a language change.
 *
 * `SuggestionHandler`'s memo key held the active languages as an unordered set, so swapping the
 * primary and the secondary (en+fr → fr+en) with no letter typed kept the key, and space committed
 * the OLD primary's correction until the next word or cursor sync cleared the memo. The key now
 * holds the languages in order (primary first) and the predictor's correction-state token, which
 * changes on every dictionary load and secondary publish (`WordPredictor.correctionStateToken`).
 *
 * Mock tier: the handler is an Objenesis instance with only the fields the memo path reads, as in
 * [RetiredPredictorReleaseTest]; the predictor is a stub whose correction follows its primary.
 */
class AutocorrectMemoLanguageSwapTest {

    private val objenesis = ObjenesisStd()
    private lateinit var handler: SuggestionHandler

    /** The stub predictor's state: its languages (primary first) and its correction-state token. */
    private var languages: Set<String> = linkedSetOf("en", "fr")
    private var token: Any = Any()
    private var computations = 0

    private val predictor: Predictor = mockk<Predictor>(relaxed = true).also { p ->
        every { p.correctionLanguages() } answers { languages }
        every { p.correctionStateToken() } answers { token }
        // The primary's list decides the correction, as autoCorrect's targets do.
        every { p.autoCorrect("hvae") } answers {
            computations++
            if (languages.first() == "en") "have" else "avec"
        }
    }

    @Before
    fun setUp() {
        val config = objenesis.newInstance(Config::class.java)
        config.autocorrect_enabled = true
        config.autocorrect_min_word_length = 2
        config.autocorrect_char_match_threshold = 0.65f
        config.autocorrect_max_length_diff = 2
        config.autocorrect_confidence_min_frequency = FrequencyFloor.SLIDER_MIN
        config.autocorrect_prefix_length = 0
        handler = objenesis.newInstance(SuggestionHandler::class.java)
        handler.setField("config", config)
        handler.setField("predictionTasks", mockk<PredictionTaskRunner>(relaxed = true))
        handler.setField("mainHandler", mockk<Handler>(relaxed = true))
        handler.setField("autocorrectMemo", AutocorrectMemo())
    }

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun `swapping primary and secondary recomputes the correction`() {
        assertWithMessage("en+fr").that(memoized("hvae")).isEqualTo("have")
        assertWithMessage("same state: served from the memo").that(memoized("hvae")).isEqualTo("have")
        assertWithMessage("one sweep for two identical reads").that(computations).isEqualTo(1)

        // The swap republishes the gate; the stub keeps the token to isolate the order alone.
        languages = linkedSetOf("fr", "en")

        assertWithMessage("fr+en after the swap, no letter typed").that(memoized("hvae")).isEqualTo("avec")
    }

    @Test
    fun `a dictionary reload with the same languages recomputes the correction`() {
        assertWithMessage("before the reload").that(memoized("hvae")).isEqualTo("have")
        token = Any() // what a dictionary load or a secondary publish does (a new correction gate)
        memoized("hvae")
        assertWithMessage("the reload is a memo miss").that(computations).isEqualTo(2)
    }

    // ── fixtures ────────────────────────────────────────────────────────────────────────

    private fun memoized(word: String): String {
        val method = SuggestionHandler::class.java.getDeclaredMethod(
            "memoizedAutoCorrect", Predictor::class.java, String::class.java, String::class.java
        )
        method.isAccessible = true
        return method.invoke(handler, predictor, word, null) as String
    }

    private fun Any.setField(name: String, value: Any?) {
        val field = javaClass.getDeclaredField(name)
        field.isAccessible = true
        field.set(this, value)
    }
}
