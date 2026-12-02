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
import java.io.File

/**
 * Maintainer, 2026-12-01: "one letter words shouldnt be swipe targets double check they arent."
 * They were: the CTC beam accepts a depth-1 trie word and the geometric engine builds a
 * single-key template, the English list holds `a`–`z`, and nothing downstream filtered the slate,
 * so a short a→s swipe could commit `a` (2 of 6,277 real English traces had `a` on top, 14 had a
 * one-letter word in the top three; `docs/eval/2026-12-01-foreign-leaks.md`).
 *
 * These drive the real swipe-results entry point ([SuggestionHandler.handleSwipePredictionResults])
 * with slates as an engine returns them and require that a one-key word is neither shown nor
 * committed, in the app path and in an inline field; the rule's own cases (scripts, graphemes,
 * Hangul) are `swipe.SwipeOneKeyWordFilterTest`. That taps are untouched is by construction (the
 * filter is only called there); `onlyTheSwipeResultsPathCallsTheFilter` pins it.
 *
 * Harness: mock tier, Objenesis-allocated SuggestionHandler (same pattern as
 * [SwipeAutocapCommitTest] and [InlineSwipeRoutingTest]).
 */
class SwipeOneKeyWordResultTest {

    private val objenesis = ObjenesisStd()

    private lateinit var contextTracker: PredictionContextTracker
    private lateinit var coordinator: PredictionCoordinator
    private lateinit var bar: SuggestionBar
    private lateinit var ic: InputConnection
    private lateinit var resources: Resources
    private lateinit var config: Config
    private lateinit var inputCoordinator: InputCoordinator
    private lateinit var editorInfo: EditorInfo

    /** The words the handler last pushed to the bar; null until it pushes or clears. */
    private var barWords: List<String>? = null
    private var barScores: List<Int>? = null
    private var barGeneration = 0

    /** A clipboard entry editor as the swipe pipeline sees it. */
    private class FakeEditor(var text: String, var caret: Int = text.length) : InlineTextTarget {
        override val field = InlineField.CLIPBOARD_EDIT
        override fun state() = InlineFieldState(text, caret, caret, 7L)
        override fun replace(start: Int, end: Int, text: String): Boolean {
            this.text = this.text.substring(0, start) + text + this.text.substring(end)
            caret = start + text.length
            return true
        }
    }

    private var inlineTarget: InlineTextTarget? = null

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
        config.autocapitalisation = true
        config.autocapitalize_i_words = true
        config.auto_space_after_suggestion = true
        config.swipe_engine_mode = "ctc"
        every { Config.globalConfig() } returns config

        val predictor = mockk<WordPredictor>(relaxed = true)
        every { predictor.applyUserWordCaseToList(any()) } answers { firstArg() }
        coordinator = mockk(relaxed = true)
        every { coordinator.getDictionaryManager() } returns mockk(relaxed = true)
        every { coordinator.getWordPredictor() } returns predictor

        contextTracker = mockk(relaxed = true)
        every { contextTracker.getLastCommitSource() } returns PredictionSource.UNKNOWN
        every { contextTracker.getLastAutoInsertedWord() } returns null
        every { contextTracker.wasLastInputSwipe() } returns true
        every { contextTracker.getCurrentWordLength() } returns 0
        every { contextTracker.getCurrentWord() } returns ""
        every { contextTracker.shouldSyncForInputType(any()) } returns true

        barWords = null
        barScores = null
        barGeneration = 0
        bar = mockk(relaxed = true)
        every { bar.getMetaForSuggestion(any()) } returns null
        every { bar.setSuggestionsWithScores(any(), any(), any(), any()) } answers {
            barWords = firstArg<List<String>>().toList()
            barScores = secondArg<List<Int>?>()?.toList()
            barGeneration++
        }
        every { bar.clearSuggestions() } answers { barWords = emptyList(); barScores = emptyList(); barGeneration++ }
        every { bar.contentGeneration() } answers { barGeneration }
        every { bar.getTopSuggestion() } answers { barWords?.firstOrNull() }

        inputCoordinator = mockk(relaxed = true)
        every { inputCoordinator.getCurrentSwipeData() } returns null

        ic = mockk(relaxed = true)
        every { ic.getTextBeforeCursor(any(), any()) } returns ""
        every { ic.getTextAfterCursor(any(), any()) } returns ""
        every { ic.getCursorCapsMode(any()) } returns 0
        resources = mockk(relaxed = true)
        editorInfo = objenesis.newInstance(EditorInfo::class.java).apply {
            packageName = "com.example.notes"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        inlineTarget = null
    }

    @After
    fun teardown() = unmockkAll()

    private fun handler(): SuggestionHandler {
        val handler = objenesis.newInstance(SuggestionHandler::class.java)
        handler.setField("contextTracker", contextTracker)
        handler.setField("predictionCoordinator", coordinator)
        handler.setField("suggestionBar", bar)
        handler.setField("config", config)
        handler.setField("contractionManager", mockk<ContractionManager>(relaxed = true))
        handler.setField("keyeventhandler", mockk<KeyEventHandler>(relaxed = true))
        handler.setField("predictionTasks", mockk<PredictionTaskRunner>(relaxed = true))
        handler.setInlineTargetProvider { inlineTarget }
        return handler
    }

    /** A swipe whose engine slate is [words], best first, with descending scores. */
    private fun SuggestionHandler.swipe(vararg words: String, languages: List<String>? = null) =
        handleSwipePredictionResults(
            words.toList(), words.indices.map { 900 - 100 * it }, ic, editorInfo, resources,
            false, false, inputCoordinator, SuggestionOrigin.CTC, languages
        )

    // ── the app path ──────────────────────────────────────────────────────────────

    /** The measured case: `a` on top of a swiped `as` (FUTO replay, `['a', 'as', 'aa', 'at', 'an']`). */
    @Test
    fun aOneLetterTopResultIsNotCommittedTheNextWordIs() {
        handler().swipe("a", "as", "aa", "at", "an")

        verify(exactly = 0) { ic.commitText("a ", any()) }
        verify { ic.commitText("as ", 1) }
        assertWithMessage("the bar shows the slate without the one-letter word")
            .that(barWords).containsExactly("as", "aa", "at", "an").inOrder()
        assertWithMessage("each kept word keeps its own score")
            .that(barScores).containsExactly(800, 700, 600, 500).inOrder()
    }

    /** `['as', 'a', 'at', 'ass', 'an']`: the common shape, a one-letter word in the top three. */
    @Test
    fun aOneLetterWordIsNotOfferedBesideTheSwipedWord() {
        handler().swipe("as", "a", "at", "ass", "an")

        verify { ic.commitText("as ", 1) }
        assertWithMessage("the bar").that(barWords).containsExactly("as", "at", "ass", "an").inOrder()
    }

    /** `i` would be re-cased to `I` for the bar and the commit; it must be gone before that. */
    @Test
    fun theLetterIIsNeitherOfferedNorCommittedAsAPronoun() {
        handler().swipe("i", "in", "it")

        verify(exactly = 0) { ic.commitText("I ", any()) }
        verify { ic.commitText("in ", 1) }
        assertWithMessage("the bar").that(barWords).containsExactly("in", "it").inOrder()
    }

    @Test
    fun aSlateOfOnlyOneLetterWordsCommitsNothingAndClearsTheBar() {
        handler().swipe("a", "u")

        verify(exactly = 0) { ic.commitText(any(), any()) }
        assertWithMessage("the bar was cleared, not filled").that(barWords).isEmpty()
    }

    /** A one-letter word of another alphabet is one key as well (Russian `я`, `в`). */
    @Test
    fun aOneLetterCyrillicWordIsNotASwipeResult() {
        handler().swipe("я", "яд", "в")

        verify { ic.commitText("яд ", 1) }
        assertWithMessage("the bar").that(barWords).containsExactly("яд")
    }

    /** One grapheme typed with two keys is a real swipe target (Bengali `কি`, "what"). */
    @Test
    fun aWordOfOneGraphemeAndSeveralKeysIsStillCommitted() {
        handler().swipe("কি", "কী")

        verify { ic.commitText("কি ", 1) }
        assertWithMessage("the bar").that(barWords).containsExactly("কি", "কী").inOrder()
    }

    /** The dual-language slate's per-word labels stay with their words (the possessive gate reads them). */
    @Test
    fun aDualLanguageSlateStaysAlignedAfterTheDrop() {
        // `a` (fr) is dropped with its label, so `teams` is still the English word of the slate.
        handler().swipe("a", "teams", "tes", languages = listOf("fr", "en", "fr"))

        verify { ic.commitText("teams ", 1) }
        assertWithMessage("the engine words, in order, lead the bar")
            .that(barWords!!.take(2)).containsExactly("teams", "tes").inOrder()
        assertWithMessage("no one-letter word, and no possessive of the French `tes`")
            .that(barWords!!.none { it == "a" || it.startsWith("tes'") }).isTrue()
    }

    // ── an inline field (clipboard editor, search) ────────────────────────────────

    @Test
    fun aOneLetterTopResultIsNotInsertedIntoAnInlineField() {
        val editor = FakeEditor("Meet")
        inlineTarget = editor

        handler().swipe("a", "at", "as")

        assertWithMessage("the field").that(editor.text).isEqualTo("Meet at")
        assertWithMessage("the bar").that(barWords).containsExactly("at", "as").inOrder()
        verify(exactly = 0) { ic.commitText(any(), any()) }
    }

    @Test
    fun aSlateOfOnlyOneLetterWordsLeavesAnInlineFieldUntouched() {
        val editor = FakeEditor("Meet")
        inlineTarget = editor

        handler().swipe("a")

        assertWithMessage("the field").that(editor.text).isEqualTo("Meet")
        assertWithMessage("the bar was cleared").that(barWords).isEmpty()
    }

    // ── taps are not swipes ───────────────────────────────────────────────────────

    /**
     * The filter is called from the swipe-results path and nowhere else: a typed `a` or `I`, a
     * tap prediction and a tapped bar word never pass it.
     */
    @Test
    fun onlyTheSwipeResultsPathCallsTheFilter() {
        val callers = File("src/main/kotlin").walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name != "SwipeOneKeyWordFilter.kt" }
            .filter { "SwipeOneKeyWordFilter." in it.readText() }
            .map { it.name }.toList()
        assertWithMessage("files calling SwipeOneKeyWordFilter").that(callers).containsExactly("SuggestionHandler.kt")

        val handler = File("src/main/kotlin/tribixbite/cleverkeys/SuggestionHandler.kt").readText()
        assertWithMessage("calls in SuggestionHandler.kt")
            .that(Regex("SwipeOneKeyWordFilter\\.").findAll(handler).count()).isEqualTo(1)
        val swipeResults = handler.substringAfter("fun handleSwipePredictionResults(").substringBefore("fun onSuggestionSelected(")
        assertWithMessage("the one call is in handleSwipePredictionResults, before the inline-field branch")
            .that(swipeResults.substringBefore("inlineTargetProvider?.invoke()")).contains("SwipeOneKeyWordFilter.apply(")
    }

    // ── reflection ────────────────────────────────────────────────────────────────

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
