package tribixbite.cleverkeys

import android.content.res.Resources
import android.os.Handler
import android.text.InputType
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.InputConnection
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

/**
 * The bar's dictionary prompts ("Add “x” to dictionary?", the `+x` chip, the offer after an
 * autocorrect undo) and the fields they may appear in (maintainer decision D3, 2026-11-29).
 *
 * Mock tier. REAL: the handler's typing / cursor-sync / commit bodies (Objenesis-allocated), the
 * tracker, the shared resolver/planner/memo. The editor is a StringBuilder with a movable caret;
 * prediction tasks queue and run on demand; the main-thread post runs inline. The service's
 * `onUpdateSelection` route is modelled in [selectionUpdate] (the handler's selection gate, then
 * for an unowned collapsed move the tracker's bookkeeping and the debounced cursor sync).
 */
class AddToDictionaryPromptTest {

    private val objenesis = ObjenesisStd()

    private lateinit var config: Config
    private lateinit var tracker: PredictionContextTracker
    private lateinit var predictor: WordPredictor
    private lateinit var bar: SuggestionBar
    private lateinit var ic: InputConnection
    private lateinit var handler: SuggestionHandler

    private val editor = StringBuilder()
    private var caret = 0

    /** The caret the editor last reported (onUpdateSelection's old position). */
    private var reportedCaret = 0
    private val pendingTasks = ArrayList<Runnable>()

    /** Words the handler last pushed to the bar. */
    private var barWords: List<String> = emptyList()

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.d(any(), any<String>(), any()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        mockkObject(Config.Companion)
        config = mockk(relaxed = true)
        config.word_prediction_enabled = true
        config.autocorrect_enabled = true
        config.autocapitalize_i_words = true
        config.autocapitalisation = false
        config.show_exact_typed_word = true
        config.next_word_prediction_enabled = false
        config.on_device_learning_enabled = false
        config.auto_space_after_suggestion = true
        config.auto_space_before_suggestion = true
        config.backspace_undo_autocorrect = true
        config.custom_terminal_packages = emptySet()
        config.primary_language = "en"
        every { Config.globalConfig() } returns config
        every { Config.globalConfigOrNull() } returns config

        tracker = PredictionContextTracker()

        predictor = mockk(relaxed = true)
        every { predictor.predictWordsWithContext(any(), any()) } answers {
            when (firstArg<String>()) {
                "hel" -> WordPredictor.PredictionResult(listOf("help", "hello", "held"), listOf(90, 80, 70))
                "zor", "zorp" -> WordPredictor.PredictionResult(listOf("zone"), listOf(50))
                else -> WordPredictor.PredictionResult(listOf(firstArg<String>()), listOf(10))
            }
        }
        every { predictor.autoCorrect(any()) } answers {
            when (firstArg<String>()) { "wrold" -> "world"; else -> firstArg() }
        }
        // `zorp` and `wrold` are the unknown words; everything else is in the dictionary.
        val unknown = setOf("zorp", "zor", "wrold")
        every { predictor.isInDictionary(any()) } answers { firstArg<String>().lowercase() !in unknown }
        every { predictor.isInDictionary(any(), any()) } answers { firstArg<String>().lowercase() !in unknown }
        every { predictor.isWordDisabled(any()) } returns false
        every { predictor.applyUserWordCaseToList(any()) } answers { firstArg() }
        val coordinator = mockk<PredictionCoordinator>(relaxed = true)
        every { coordinator.getWordPredictor() } returns predictor
        every { coordinator.getDictionaryManager() } returns null

        barWords = emptyList()
        bar = mockk(relaxed = true)
        every { bar.getMetaForSuggestion(any()) } returns null
        every { bar.setSuggestionsWithScores(any(), any(), any(), any(), any()) } answers {
            barWords = firstArg<List<String>>().toList()
        }
        every { bar.clearSuggestions() } answers { barWords = emptyList() }
        every { bar.getTopSuggestion() } answers { barWords.firstOrNull() }
        every { bar.isShowingMessage() } returns false

        editor.setLength(0)
        caret = 0
        reportedCaret = 0
        ic = mockk(relaxed = true)
        every { ic.getTextBeforeCursor(any(), any()) } answers {
            editor.substring(maxOf(0, caret - firstArg<Int>()), caret)
        }
        every { ic.getTextAfterCursor(any(), any()) } answers {
            editor.substring(caret, minOf(editor.length, caret + firstArg<Int>()))
        }
        every { ic.getSelectedText(any()) } returns null
        every { ic.finishComposingText() } returns true
        every { ic.commitText(any(), any()) } answers {
            val text = firstArg<CharSequence>().toString()
            editor.insert(caret, text)
            caret += text.length
            true
        }
        every { ic.deleteSurroundingText(any(), any()) } answers {
            val start = maxOf(0, caret - firstArg<Int>())
            val end = minOf(editor.length, caret + secondArg<Int>())
            editor.delete(start, end)
            caret = start
            true
        }
        every { ic.getCursorCapsMode(any()) } returns 0
        every { ic.getExtractedText(any(), any()) } answers {
            objenesis.newInstance(ExtractedText::class.java).apply {
                text = editor.toString()
                startOffset = 0
                selectionStart = caret
                selectionEnd = caret
            }
        }

        val contractions = mockk<ContractionManager>(relaxed = true)
        every { contractions.isKnownContraction(any()) } returns false
        every { contractions.isContractionKey(any()) } returns false
        every { contractions.getNonPairedMapping(any()) } returns null
        every { contractions.generatePossessive(any()) } returns null

        pendingTasks.clear()
        val tasks = mockk<PredictionTaskRunner>(relaxed = true)
        every { tasks.cancelAndSubmit(any()) } answers { pendingTasks.add(firstArg()) }
        val main = mockk<Handler>(relaxed = true)
        every { main.post(any()) } answers { firstArg<Runnable>().run(); true }

        val keyEvents = mockk<KeyEventHandler>(relaxed = true)
        every { keyEvents.isCurrentEditor(any(), any()) } answers { firstArg<InputConnection?>() === ic }

        handler = objenesis.newInstance(SuggestionHandler::class.java)
        handler.setField("contextTracker", tracker)
        handler.setField("predictionCoordinator", coordinator)
        handler.setField("suggestionBar", bar)
        handler.setField("config", config)
        handler.setField("contractionManager", contractions)
        handler.setField("keyeventhandler", keyEvents)
        handler.setField("predictionTasks", tasks)
        handler.setField("mainHandler", main)
        handler.setField("fieldAllowsPersonalizedLearning", true)
        handler.setField("autocorrectMemo", AutocorrectMemo())
        handler.setField("context", mockk<android.content.Context>(relaxed = true))
    }

    @After
    fun teardown() = unmockkAll()

    // ------------------------------------------------------------------ fixtures

    private fun field(variation: Int = 0): EditorInfo = objenesis.newInstance(EditorInfo::class.java).apply {
        packageName = "com.example.browser"
        inputType = InputType.TYPE_CLASS_TEXT or variation
    }

    private fun uriField() = field(InputType.TYPE_TEXT_VARIATION_URI)
    private fun emailField() = field(InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
    private fun webEmailField() = field(InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS)

    /** The service's field start: the per-field state ([SuggestionHandler.onInputFieldStarted]). */
    private fun start(info: EditorInfo): EditorInfo {
        handler.setField("fieldInputTypeForbidsLearning", !LearningGate.inputTypeAllowsLearning(info.inputType))
        return info
    }

    private fun runPredictions() {
        while (pendingTasks.isNotEmpty()) {
            val queued = pendingTasks.toList()
            pendingTasks.clear()
            queued.forEach { it.run() }
        }
    }

    /** CleverKeysService.onUpdateSelection for a collapsed caret (see the class doc). */
    private fun selectionUpdate(info: EditorInfo) {
        val old = reportedCaret
        val new = caret
        reportedCaret = new
        handler.onEditorSelectionChanged(new, new) {
            handler.onUnownedSelectionUpdate(old, old, new, new, ic)
            if (old != new) {
                tracker.onCursorPositionChanged(new)
                tracker.synchronizeWithCursor(ic, "en", info)
                val prefix = tracker.getCurrentWord()
                if (prefix.isNotEmpty()) {
                    handler.handleCursorSyncPrediction(ic, info)
                } else if (tracker.getLastAutocorrectOriginalWord() == null &&
                    tracker.getLastCommitSource() != PredictionSource.SWIPE
                ) {
                    handler.handleCursorParkPrediction(info, ic)
                }
            }
        }
        runPredictions()
    }

    /** Types like the IME does: the letter reaches the editor, the handler sees it, the editor reports the caret. */
    private fun type(text: String, info: EditorInfo) {
        for (c in text) {
            editor.insert(caret, c)
            caret++
            handler.handleRegularTyping(c.toString(), ic, info)
            runPredictions()
            selectionUpdate(info)
        }
    }

    private fun tap(word: String, info: EditorInfo) {
        handler.onSuggestionSelected(word, ic, info, mockk<Resources>(relaxed = true), isManualSelection = true)
        selectionUpdate(info)
    }

    private fun addPrompt(word: String) = Suggestion.AddToDictionary(word).wire

    // ------------------------------------------------------------------ D3: field rule

    @Test
    fun anOrdinaryFieldOffersTheAddPrompt() {
        val info = start(field())
        type("hello zorp ", info)
        assertWithMessage("the control: an ordinary field asks").that(barWords).containsExactly(addPrompt("zorp"))
    }

    @Test
    fun theChromeAddressBarNeverOffersTheAddPrompt() {
        for (info in listOf(uriField(), emailField(), webEmailField())) {
            setup()
            start(info)
            type("hello zorp ", info)
            assertWithMessage("no add prompt in a field of inputType 0x%s", Integer.toHexString(info.inputType))
                .that(barWords).doesNotContain(addPrompt("zorp"))
        }
    }

    @Test
    fun theTypedWordChipIsNotOfferedInAnAddressField() {
        val ordinary = start(field())
        type("zor", ordinary)
        assertWithMessage("the control: the +word chip while typing").that(barWords)
            .contains(Suggestion.ExactAdd("zor").wire)

        setup()
        val uri = start(uriField())
        type("zor", uri)
        assertWithMessage("no +word chip in a URI field").that(barWords.filter { it.startsWith("exact_add:") }).isEmpty()
    }

    @Test
    fun anAutocorrectUndoInAnAddressFieldOffersNoAdd() {
        val info = start(uriField())
        type("hello wrold ", info)
        assertWithMessage("precondition: autocorrected").that(editor.toString()).isEqualTo("hello world ")
        tap("wrold", info)
        assertWithMessage("the undo restored the typed word").that(editor.toString()).isEqualTo("hello wrold ")
        assertWithMessage("no add offer after the undo").that(barWords).doesNotContain(addPrompt("wrold"))
    }

    @Test
    fun aBackspaceAutocorrectUndoInAnAddressFieldOffersNoAdd() {
        val info = start(emailField())
        type("hello wrold ", info)
        // KeyEventHandler's #110 undo restores the word, then reports it (the real route's callback).
        handler.onAutocorrectUndone("world", "wrold", originalCompleted = true, ic = ic, editorInfo = info)
        assertWithMessage("no add offer after the Backspace undo").that(barWords).doesNotContain(addPrompt("wrold"))
    }

    private fun Any.setField(name: String, value: Any?) {
        var cls: Class<*>? = javaClass
        while (cls != null) {
            val f = cls.declaredFields.firstOrNull { it.name == name }
            if (f != null) {
                f.isAccessible = true
                f.set(this, value)
                return
            }
            cls = cls.superclass
        }
        error("no field $name on ${javaClass.name}")
    }
}
