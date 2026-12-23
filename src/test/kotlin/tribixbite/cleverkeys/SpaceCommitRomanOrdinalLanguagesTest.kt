package tribixbite.cleverkeys

import android.os.Handler
import android.util.Log
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.autocorrect.AutocorrectMemo
import tribixbite.cleverkeys.autocorrect.FrequencyFloor
import tribixbite.cleverkeys.autocorrect.SpaceCommit

/**
 * Pre-tag audit P2 (7fa765ee2): the space path hands the predictor's ACTIVE LANGUAGES to the
 * Roman-numeral rule, so a one-capital "ordinal" (`Ier`, `Ve`) is kept as typed only while French
 * is active, and is corrected like any other sentence-start typo otherwise.
 *
 * `RomanNumeralWordTest` and `SpaceCommitPreviewTest` pin the rule and the resolver's parameter;
 * this pins the last link, `SuggestionHandler.resolveSpaceCommit`, which is what a space press and
 * the bar highlight actually call: without the languages passed there the resolver reads "not
 * known" as French active, and an English-only user's `Ier` is never corrected.
 *
 * Mock tier: the handler is an Objenesis instance with only the fields this path reads, as in
 * [AutocorrectMemoLanguageSwapTest]; the predictor is a stub with a fixed correction table.
 */
class SpaceCommitRomanOrdinalLanguagesTest {

    private val objenesis = ObjenesisStd()
    private lateinit var handler: SuggestionHandler

    /** The stub predictor's active languages, primary first. */
    private var languages: Set<String> = linkedSetOf("en")

    private val predictor: Predictor = mockk<Predictor>(relaxed = true).also { p ->
        every { p.correctionLanguages() } answers { languages }
        every { p.correctionStateToken() } returns null
        // What the dictionary sweep would answer (lowercase, as autoCorrect returns list words).
        every { p.autoCorrect(any()) } answers {
            when (firstArg<String>()) {
                "Ier" -> "her"
                "Ve" -> "we"
                "Mst" -> "must"
                else -> firstArg()
            }
        }
    }

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0

        val config = objenesis.newInstance(Config::class.java)
        config.autocorrect_enabled = true
        config.autocorrect_min_word_length = 2
        config.autocorrect_char_match_threshold = 0.65f
        config.autocorrect_max_length_diff = 2
        config.autocorrect_confidence_min_frequency = FrequencyFloor.SLIDER_MIN
        config.autocorrect_prefix_length = 0
        // capitalizeIWord reads the global Config.
        mockkObject(Config.Companion)
        every { Config.globalConfig() } returns config

        val coordinator = mockk<PredictionCoordinator>()
        every { coordinator.getWordPredictor() } returns predictor
        every { coordinator.getDictionaryManager() } returns null
        val contractions = mockk<ContractionManager>()
        every { contractions.isKnownContraction(any()) } returns false

        handler = objenesis.newInstance(SuggestionHandler::class.java)
        handler.setField("config", config)
        handler.setField("predictionCoordinator", coordinator)
        handler.setField("contractionManager", contractions)
        handler.setField("predictionTasks", mockk<PredictionTaskRunner>(relaxed = true))
        handler.setField("mainHandler", mockk<Handler>(relaxed = true))
        handler.setField("autocorrectMemo", AutocorrectMemo())
    }

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun `with English alone a one-capital ordinal shape is corrected at space`() {
        languages = linkedSetOf("en")
        assertWithMessage("en: Ier").that(spaceCommit("Ier"))
            .isEqualTo(SpaceCommit(SpaceCommit.Kind.AUTOCORRECT, "Her"))
        assertWithMessage("en: Ve").that(spaceCommit("Ve"))
            .isEqualTo(SpaceCommit(SpaceCommit.Kind.AUTOCORRECT, "We"))
    }

    @Test
    fun `with French active the French ordinals of I and V are kept as typed`() {
        languages = linkedSetOf("en", "fr")
        assertWithMessage("en+fr: Ier").that(spaceCommit("Ier"))
            .isEqualTo(SpaceCommit(SpaceCommit.Kind.KEEP, "Ier"))
        languages = linkedSetOf("fr")
        assertWithMessage("fr: Ve").that(spaceCommit("Ve"))
            .isEqualTo(SpaceCommit(SpaceCommit.Kind.KEEP, "Ve"))
    }

    @Test
    fun `a capital plus an English ordinal tail is a typo in every language`() {
        for (active in listOf(linkedSetOf("en"), linkedSetOf("fr"), linkedSetOf("en", "fr"))) {
            languages = active
            assertWithMessage("$active: Mst").that(spaceCommit("Mst"))
                .isEqualTo(SpaceCommit(SpaceCommit.Kind.AUTOCORRECT, "Must"))
        }
    }

    // ── fixtures ────────────────────────────────────────────────────────────────────────

    /** What space commits for [word] in a prose field, through the handler's own decision. */
    private fun spaceCommit(word: String): SpaceCommit {
        val method = SuggestionHandler::class.java.getDeclaredMethod(
            "resolveSpaceCommit",
            String::class.java,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            String::class.java,
            kotlin.jvm.functions.Function0::class.java,
        )
        method.isAccessible = true
        val isNonProse: () -> Boolean = { false }
        return method.invoke(handler, word, false, false, false, null, isNonProse) as SpaceCommit
    }

    private fun Any.setField(name: String, value: Any?) {
        val field = javaClass.getDeclaredField(name)
        field.isAccessible = true
        field.set(this, value)
    }
}
