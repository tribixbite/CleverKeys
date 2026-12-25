package tribixbite.cleverkeys

import android.content.res.Resources
import android.text.InputType
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import java.util.concurrent.ConcurrentHashMap

/**
 * Sentence context for swipes on the REAL swipe path
 * ([SuggestionHandler.handleSwipePredictionResults]). The rule is pinned by
 * `swipe.SwipeSentenceContextTest`; this class pins the wiring: the new order reaches the bar and
 * the auto-inserted word, and every case the wiring must leave alone is left alone.
 *
 * The model is a hand-built CKLM installed on the [BigramModel] singleton and removed afterwards.
 * Harness: mock tier, Objenesis-allocated SuggestionHandler, as [SwipeContractionChoiceTest].
 */
class SwipeSentenceContextCommitTest {

    private val objenesis = ObjenesisStd()

    private lateinit var contextTracker: PredictionContextTracker
    private lateinit var coordinator: PredictionCoordinator
    private lateinit var dictionary: DictionaryManager
    private lateinit var predictor: WordPredictor
    private lateinit var bar: SuggestionBar
    private lateinit var ic: InputConnection
    private lateinit var resources: Resources
    private lateinit var config: Config
    private lateinit var inputCoordinator: InputCoordinator

    /** The words the handler last pushed to the bar; getTopSuggestion answers from it. */
    private var barWords: List<String> = emptyList()

    /** "my life" is a stored pair; "my live" is not, so it gets the row's backoff. */
    private val lm: StaticContextLm = StaticContextLm.parse(
        StaticContextLmFixtures.encode(
            unigrams = mapOf("my" to 0.01, "life" to 0.001, "live" to 0.001, "name" to 0.001),
            table = mapOf("my" to mapOf("life" to 0.05, "name" to 0.4)),
        )
    )

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        mockkObject(Config.Companion)
        config = mockk(relaxed = true)
        config.auto_space_after_suggestion = true
        every { Config.globalConfig() } returns config

        dictionary = mockk(relaxed = true)
        every { dictionary.getCurrentLanguage() } returns "en"
        every { dictionary.isUserWordIgnoringCase(any()) } returns false
        predictor = mockk(relaxed = true)
        every { predictor.applyUserWordCaseToList(any()) } answers { firstArg() }
        coordinator = mockk(relaxed = true)
        every { coordinator.getDictionaryManager() } returns dictionary
        every { coordinator.getWordPredictor() } returns predictor

        contextTracker = mockk(relaxed = true)
        every { contextTracker.getLastCommitSource() } returns PredictionSource.UNKNOWN
        every { contextTracker.getLastAutoInsertedWord() } returns null
        every { contextTracker.wasLastInputSwipe() } returns true
        every { contextTracker.getCurrentWordLength() } returns 0
        every { contextTracker.getCurrentWord() } returns ""
        every { contextTracker.shouldSyncForInputType(any()) } returns true

        barWords = emptyList()
        bar = mockk(relaxed = true)
        every { bar.getMetaForSuggestion(any()) } returns null
        every { bar.setSuggestionsWithScores(any(), any(), any(), any()) } answers {
            barWords = firstArg<List<String>>().toList()
        }
        every { bar.getTopSuggestion() } answers { barWords.firstOrNull() }

        inputCoordinator = mockk(relaxed = true)
        every { inputCoordinator.getCurrentSwipeData() } returns null

        ic = mockk(relaxed = true)
        every { ic.getTextAfterCursor(any(), any()) } returns ""
        every { ic.getCursorCapsMode(any()) } returns 0
        resources = mockk(relaxed = true)

        BigramModel.getInstance(null).installSwipeLm("en", lm)
    }

    @After
    fun teardown() {
        swipeLms().keys.removeAll(setOf("en", "de"))
        unmockkAll()
    }

    // ------------------------------------------------------------------ fixtures

    private fun handler(): SuggestionHandler {
        val handler = objenesis.newInstance(SuggestionHandler::class.java)
        handler.setField("contextTracker", contextTracker)
        handler.setField("predictionCoordinator", coordinator)
        handler.setField("suggestionBar", bar)
        handler.setField("config", config)
        handler.setField("contractionManager", mockk<ContractionManager>(relaxed = true))
        handler.setField("keyeventhandler", mockk<KeyEventHandler>(relaxed = true))
        handler.setField("predictionTasks", mockk<PredictionTaskRunner>(relaxed = true))
        return handler
    }

    private fun field(inputType: Int = InputType.TYPE_CLASS_TEXT): EditorInfo =
        objenesis.newInstance(EditorInfo::class.java).apply {
            packageName = "com.example.notes"
            this.inputType = inputType
        }

    /** Swipe a trace the decoder reads as `live`, narrowly ahead of `life`, after [before]. */
    private fun swipeLife(
        before: String, editorInfo: EditorInfo = field(), origin: SuggestionOrigin = SuggestionOrigin.CTC,
        languages: List<String>? = null,
    ) {
        every { ic.getTextBeforeCursor(any(), any()) } returns before
        handler().handleSwipePredictionResults(
            listOf("live", "life", "love"), listOf(450, 420, 130), ic, editorInfo, resources,
            false, false, inputCoordinator, origin, languages
        )
    }

    private fun assertDecoderOrder(why: String) =
        assertWithMessage(why).that(barWords.take(3)).containsExactly("live", "life", "love").inOrder()

    @Test
    fun theWordTheSentenceFavoursIsShownFirstAndCommitted() {
        swipeLife("this is my ")

        assertWithMessage("bar after \"my\"").that(barWords.take(2)).containsExactly("life", "live").inOrder()
        verify { ic.commitText("life ", 1) }
    }

    @Test
    fun aSentenceStartKeepsTheDecoderOrder() {
        swipeLife("That is my. ")
        assertDecoderOrder("no previous word in the sentence")
    }

    @Test
    fun aPreviousWordTheModelDoesNotKnowKeepsTheDecoderOrder() {
        swipeLife("zyzzyva ")
        assertDecoderOrder("no context row")
    }

    @Test
    fun aGermanSwipeUsesTheGermanModel() {
        every { dictionary.getCurrentLanguage() } returns "de"
        BigramModel.getInstance(null).installSwipeLm("de", StaticContextLm.parse(StaticContextLmFixtures.encode(
            unigrams = mapOf("my" to 0.01, "life" to 0.001, "live" to 0.001, "love" to 0.001),
            table = mapOf("my" to mapOf("love" to 0.4)),
            language = "de",
        )))
        every { ic.getTextBeforeCursor(any(), any()) } returns "my "
        handler().handleSwipePredictionResults(
            listOf("live", "life", "love"), listOf(350, 330, 320), ic, field(), resources,
            false, false, inputCoordinator, SuggestionOrigin.CTC, null
        )
        assertWithMessage("the German table, not the English one, ranks the slate").that(barWords.first()).isEqualTo("love")
    }

    @Test
    fun anotherLanguageKeepsTheDecoderOrder() {
        every { dictionary.getCurrentLanguage() } returns "fr"
        swipeLife("this is my ")
        assertDecoderOrder("no French model")
    }

    @Test
    fun aMergedTwoLanguageSlateKeepsItsOrder() {
        swipeLife("this is my ", languages = listOf("en", "en", "fr"))
        assertDecoderOrder("merged slates are ranked by position, not by score")
    }

    @Test
    fun theGeometricEnginesSlateKeepsItsOrder() {
        swipeLife("this is my ", origin = SuggestionOrigin.GEOMETRIC)
        assertDecoderOrder("the weight was measured on CTC scores")
    }

    @Test
    fun aUserWordAtTheTopIsKept() {
        every { dictionary.isUserWordIgnoringCase("live") } returns true
        swipeLife("this is my ")
        assertDecoderOrder("the user's word wins")
    }

    /** The user's word settles it, so the editor (an IPC on the main thread) is not asked. */
    @Test
    fun aUserWordAtTheTopSkipsTheEditorRead() {
        fun contextReads(userWord: Boolean): Int {
            every { dictionary.isUserWordIgnoringCase("live") } returns userWord
            val asked = mutableListOf<Int>()
            every { ic.getTextBeforeCursor(any(), any()) } answers { asked += firstArg<Int>(); "this is my " }
            handler().handleSwipePredictionResults(
                listOf("live", "life", "love"), listOf(450, 420, 130), ic, field(), resources,
                false, false, inputCoordinator, SuggestionOrigin.CTC, null
            )
            return asked.count { it == 64 } // CONTRACTION_CONTEXT_CHARS
        }
        assertWithMessage("one sentence read fewer with a user word on top")
            .that(contextReads(userWord = true)).isEqualTo(contextReads(userWord = false) - 1)
    }

    @Test
    fun aPasswordFieldIsNeverReordered() {
        config.swipe_on_password_fields = true
        swipeLife("this is my ", field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD))
        assertDecoderOrder("password slate untouched")
    }

    @Test
    fun aBlindFieldIsNeverReordered() {
        swipeLife("this is my ", field(InputType.TYPE_NULL))
        assertDecoderOrder("text before the cursor cannot be trusted")
    }

    // ------------------------------------------------------------------ reflection

    @Suppress("UNCHECKED_CAST")
    private fun swipeLms(): ConcurrentHashMap<String, StaticContextLm> {
        val f = BigramModel::class.java.getDeclaredField("swipeLms")
        f.isAccessible = true
        return f.get(BigramModel.getInstance(null)) as ConcurrentHashMap<String, StaticContextLm>
    }

    private fun Any.setField(name: String, value: Any?) {
        val field = javaClass.declaredFields.firstOrNull { it.name == name }
        assertWithMessage(
            "field '$name' not found on ${javaClass.simpleName} — it was renamed or removed; " +
                "declared: ${javaClass.declaredFields.map { it.name }}"
        ).that(field).isNotNull()
        field!!.isAccessible = true
        field.set(this, value)
    }
}
