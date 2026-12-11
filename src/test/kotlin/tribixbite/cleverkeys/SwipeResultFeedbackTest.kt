package tribixbite.cleverkeys

import android.content.res.Resources
import android.text.InputType
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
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
import tribixbite.cleverkeys.swipe.CtcAdapterHarness.Companion.setField

/**
 * What the user gets when a word swipe cannot become a word (robustness audit 2026-12-10):
 *
 * - **F12, empty slate.** Both engines found no word for the path. The bar used to clear with
 *   no text and no notice; it now says so ("No word found…"), and nothing is typed: the path
 *   was a word attempt, so a first letter would be one more thing to delete.
 * - **F10, password field.** With "Swipe on Password Fields" off, a decoded swipe used to be
 *   dropped here: nothing typed in a masked field, one bullet too few. The touch layer now
 *   treats a swipe there as a tap (Config's password override), and this handler, the last line,
 *   types the first letter instead of nothing. The decoded word itself never reaches the field
 *   or the bar.
 *
 * Mock tier, the [SwipeAutocapCommitTest] harness: an Objenesis-allocated SuggestionHandler
 * with only the fields the swipe path reads.
 */
class SwipeResultFeedbackTest {

    private val objenesis = ObjenesisStd()
    private lateinit var bar: SuggestionBar
    private lateinit var ic: InputConnection
    private lateinit var resources: Resources
    private lateinit var config: Config
    private lateinit var inputCoordinator: InputCoordinator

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
        config.swipe_on_password_fields = false
        every { Config.globalConfig() } returns config
        bar = mockk(relaxed = true)
        ic = mockk(relaxed = true)
        every { ic.getTextBeforeCursor(any(), any()) } returns ""
        every { ic.getTextAfterCursor(any(), any()) } returns ""
        resources = mockk(relaxed = true)
        every { resources.getString(R.string.swipe_no_word_found) } returns "No word found"
        inputCoordinator = mockk(relaxed = true)
        every { inputCoordinator.getCurrentSwipeData() } returns null
    }

    @After
    fun teardown() = unmockkAll()

    private fun handler(): SuggestionHandler {
        val coordinator = mockk<PredictionCoordinator>(relaxed = true)
        val predictor = mockk<WordPredictor>(relaxed = true)
        every { predictor.applyUserWordCaseToList(any()) } answers { firstArg() }
        every { coordinator.getWordPredictor() } returns predictor
        val tracker = mockk<PredictionContextTracker>(relaxed = true)
        every { tracker.getLastCommitSource() } returns PredictionSource.UNKNOWN
        every { tracker.getCurrentWord() } returns ""
        val handler = objenesis.newInstance(SuggestionHandler::class.java)
        handler.setField("contextTracker", tracker)
        handler.setField("predictionCoordinator", coordinator)
        handler.setField("suggestionBar", bar)
        handler.setField("config", config)
        handler.setField("contractionManager", mockk<ContractionManager>(relaxed = true))
        handler.setField("keyeventhandler", mockk<KeyEventHandler>(relaxed = true))
        handler.setField("predictionTasks", mockk<PredictionTaskRunner>(relaxed = true))
        return handler
    }

    private fun field(variation: Int): EditorInfo =
        objenesis.newInstance(EditorInfo::class.java).apply {
            packageName = "com.example.login"
            inputType = InputType.TYPE_CLASS_TEXT or variation
        }

    private fun swipe(predictions: List<String>, editor: EditorInfo, shiftActive: Boolean = false) =
        handler().handleSwipePredictionResults(
            predictions, predictions.map { 100 }, ic, editor, resources, shiftActive, false, inputCoordinator
        )

    /** F12: an empty slate says so in the bar and types nothing. */
    @Test
    fun anEmptySlate_showsABarMessage_andTypesNothing() {
        swipe(emptyList(), field(InputType.TYPE_TEXT_VARIATION_NORMAL))
        verify { bar.showTemporaryMessage("No word found", any(), true) }
        verify(exactly = 0) { ic.commitText(any(), any()) }
    }

    /** F10: in a password field without the opt-in, the swipe types its first letter, not nothing. */
    @Test
    fun aPasswordFieldWithoutTheOptIn_typesTheFirstLetter() {
        swipe(listOf("hunter"), field(InputType.TYPE_TEXT_VARIATION_PASSWORD))
        verify { ic.commitText("h", 1) }
        verify(exactly = 0) { ic.commitText(match { it.length > 1 }, any()) }
        verify(exactly = 0) { bar.setSuggestionsWithScores(match { "hunter" in it }, any(), any(), any()) }
    }

    /** F10: Shift latched at the swipe's start capitalises that letter, as a tap would. */
    @Test
    fun aPasswordFieldWithShift_typesTheCapitalFirstLetter() {
        swipe(listOf("hunter"), field(InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD), shiftActive = true)
        verify { ic.commitText("H", 1) }
    }
}
