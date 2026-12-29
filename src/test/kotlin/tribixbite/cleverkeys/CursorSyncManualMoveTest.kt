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
 * Cursor-aware predictions after a MANUAL caret move (maintainer report 2026-11-29, release
 * 2.0.0 of 2026-11-23): type `hello world `, tap back into `hello`, and the bar must show
 * candidates for the word at the caret; a bar tap must replace that word only.
 *
 * Mock tier. REAL: the handler's typing / cursor-sync / commit bodies (Objenesis-allocated), the
 * tracker, the shared resolver/planner/memo. The editor is a StringBuilder with a movable caret.
 * Prediction tasks queue and run on demand; the main-thread post runs inline. The service's
 * `onUpdateSelection` route is modelled in [selectionUpdate]: the handler's owned-callback gate,
 * then (unowned, collapsed, moved) the tracker's synchronous cursor bookkeeping and the debounced
 * sync InputCoordinator.onCursorMoved runs (run here without the 100 ms wait).
 */
class CursorSyncManualMoveTest {

    private val objenesis = ObjenesisStd()

    private lateinit var config: Config
    private lateinit var tracker: PredictionContextTracker
    private lateinit var predictor: WordPredictor
    private lateinit var bar: SuggestionBar
    private lateinit var ic: InputConnection
    private lateinit var handler: SuggestionHandler

    private val editor = StringBuilder()
    private var caret = 0

    /** An editor still answering from before the keyboard's last write: (text, caret); null = current. */
    private var staleView: Pair<String, Int>? = null

    /** The caret the editor last reported (onUpdateSelection's old position). */
    private var reportedCaret = 0
    private val pendingTasks = ArrayList<Runnable>()

    /** Every (partial, context) the handler asked the predictor for, oldest first. */
    private val requests = mutableListOf<Pair<String, List<String>>>()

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
        config.show_exact_typed_word = false
        config.next_word_prediction_enabled = true
        config.on_device_learning_enabled = false
        config.auto_space_after_suggestion = true
        config.auto_space_before_suggestion = true
        config.custom_terminal_packages = emptySet()
        config.primary_language = "en"
        every { Config.globalConfig() } returns config
        every { Config.globalConfigOrNull() } returns config

        tracker = PredictionContextTracker()

        predictor = mockk(relaxed = true)
        requests.clear()
        every { predictor.predictWordsWithContext(any(), any()) } answers {
            requests += firstArg<String>() to secondArg<List<String>>().toList()
            when (firstArg<String>()) {
                "hel" -> WordPredictor.PredictionResult(listOf("help", "hello", "held"), listOf(90, 80, 70))
                else -> WordPredictor.PredictionResult(listOf(firstArg<String>()), listOf(10))
            }
        }
        every { predictor.autoCorrect(any()) } answers {
            when (firstArg<String>()) { "wrold" -> "world"; else -> firstArg() }
        }
        every { predictor.isInDictionary(any()) } returns true
        every { predictor.isInDictionary(any(), any()) } returns true
        every { predictor.isWordDisabled(any()) } returns false
        every { predictor.applyUserWordCaseToList(any()) } answers { firstArg() }
        val coordinator = mockk<PredictionCoordinator>(relaxed = true)
        every { coordinator.getWordPredictor() } returns predictor

        barWords = emptyList()
        bar = mockk(relaxed = true)
        every { bar.getMetaForSuggestion(any()) } returns null
        every { bar.setSuggestionsWithScores(any(), any(), any(), any(), any()) } answers {
            barWords = firstArg<List<String>>().toList()
        }
        every { bar.setSuggestionsWithScores(any(), any(), any()) } answers {
            barWords = firstArg<List<String>>().toList()
        }
        every { bar.clearSuggestions() } answers { barWords = emptyList() }
        every { bar.getTopSuggestion() } answers { barWords.firstOrNull() }

        editor.setLength(0)
        caret = 0
        reportedCaret = 0
        ic = mockk(relaxed = true)
        every { ic.getTextBeforeCursor(any(), any()) } answers {
            val (text, at) = staleView ?: (editor.toString() to caret)
            text.substring(maxOf(0, at - firstArg<Int>()), at)
        }
        every { ic.getTextAfterCursor(any(), any()) } answers {
            val (text, at) = staleView ?: (editor.toString() to caret)
            text.substring(at, minOf(text.length, at + firstArg<Int>()))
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
        // The add-to-dictionary confirmation an autocorrect undo shows reads its text here.
        handler.setField("context", mockk<android.content.Context>(relaxed = true))
    }

    @After
    fun teardown() = unmockkAll()

    // ------------------------------------------------------------------ fixtures

    private fun field(): EditorInfo = objenesis.newInstance(EditorInfo::class.java).apply {
        packageName = "com.example.notes"
        inputType = InputType.TYPE_CLASS_TEXT
    }

    private fun runPredictions() {
        while (pendingTasks.isNotEmpty()) {
            val queued = pendingTasks.toList()
            pendingTasks.clear()
            queued.forEach { it.run() }
        }
    }

    /**
     * CleverKeysService.onUpdateSelection for a collapsed caret at [caret]: the owned-callback
     * gate, then for an unowned update the learning check (where the build has it) and, when the
     * caret moved, InputCoordinator.onCursorMoved's bookkeeping plus its debounced sync.
     */
    private fun selectionUpdate(info: EditorInfo) {
        val old = reportedCaret
        val new = caret
        reportedCaret = new
        handler.onEditorSelectionChanged(new, new) {
            unownedSelectionUpdate(old, new)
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

    /** SuggestionHandler.onUnownedSelectionUpdate (2026-11-26); absent in older builds. */
    private fun unownedSelectionUpdate(old: Int, new: Int) {
        val method = SuggestionHandler::class.java.methods.firstOrNull { it.name == "onUnownedSelectionUpdate" }
            ?: return
        method.invoke(handler, old, old, new, new, ic)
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

    /** The user taps into the text: only the editor knows; it reports the new caret. */
    private fun moveCaretTo(position: Int, info: EditorInfo) {
        caret = position
        selectionUpdate(info)
    }

    /** A swipe decode auto-inserting the slate's first word (InputCoordinator sets the swipe flag). */
    private fun swipe(vararg slate: String, info: EditorInfo) {
        tracker.setWasLastInputSwipe(true)
        handler.handleSwipePredictionResults(
            slate.toList(), slate.indices.map { 100 - it }, ic, info, mockk<Resources>(relaxed = true),
            false, false, inputCoordinator
        )
        runPredictions()
        selectionUpdate(info)
    }

    private val inputCoordinator: InputCoordinator by lazy {
        mockk<InputCoordinator>(relaxed = true).also { every { it.getCurrentSwipeData() } returns null }
    }

    private fun tap(word: String, info: EditorInfo) {
        handler.onSuggestionSelected(word, ic, info, mockk<Resources>(relaxed = true), isManualSelection = true)
        selectionUpdate(info)
    }

    // ------------------------------------------------------------------ the reported case

    @Test
    fun aManualCaretMoveIntoAnEarlierWordShowsItsCandidatesAndATapReplacesOnlyIt() {
        val info = field()
        type("hello world ", info)
        assertWithMessage("precondition").that(editor.toString()).isEqualTo("hello world ")

        moveCaretTo("hel".length, info)
        assertWithMessage("the tracker synced the word at the caret").that(tracker.getCurrentWord()).isEqualTo("hel")
        assertWithMessage("the bar shows candidates for the word at the caret")
            .that(barWords).containsAtLeast("help", "hello", "held")

        tap("help", info)
        assertWithMessage("the tap replaced only the word at the caret")
            .that(editor.toString()).isEqualTo("help world ")
    }

    /** The last word typed was autocorrected (`wrold` → `world`): its undo offer is on the bar. */
    @Test
    fun aManualCaretMoveAfterAnAutocorrectionShowsTheCandidatesOfTheWordAtTheCaret() {
        val info = field()
        type("hello wrold ", info)
        assertWithMessage("precondition: space autocorrected").that(editor.toString()).isEqualTo("hello world ")

        moveCaretTo("hel".length, info)
        assertWithMessage("the bar shows candidates for the word at the caret")
            .that(barWords).containsAtLeast("help", "hello", "held")

        tap("help", info)
        assertWithMessage("the tap replaced only the word at the caret")
            .that(editor.toString()).isEqualTo("help world ")
    }

    /** Swiped words: the bar holds the last swipe's alternates until the caret moves. */
    @Test
    fun aManualCaretMoveAfterSwipedWordsShowsTheCandidatesOfTheWordAtTheCaret() {
        val info = field()
        swipe("hello", "jello", info = info)
        swipe("world", "would", info = info)
        assertWithMessage("precondition").that(editor.toString()).isEqualTo("hello world ")

        moveCaretTo("hel".length, info)
        assertWithMessage("the bar shows candidates for the word at the caret")
            .that(barWords).containsAtLeast("help", "hello", "held")

        tap("help", info)
        assertWithMessage("the tap replaced only the word at the caret")
            .that(editor.toString()).isEqualTo("help world ")
    }

    /** Typed `hello`, swiped `world`: the caret goes back into the typed word. */
    @Test
    fun aManualCaretMoveIntoATypedWordAfterASwipeShowsItsCandidates() {
        val info = field()
        type("hello ", info)
        swipe("world", "would", info = info)
        assertWithMessage("precondition").that(editor.toString()).isEqualTo("hello world ")

        moveCaretTo("hel".length, info)
        assertWithMessage("the bar shows candidates for the word at the caret")
            .that(barWords).containsAtLeast("help", "hello", "held")

        tap("help", info)
        assertWithMessage("the tap replaced only the word at the caret")
            .that(editor.toString()).isEqualTo("help world ")
    }

    /** An unknown word raised the add-to-dictionary prompt; the caret then goes into another word. */
    @Test
    fun aManualCaretMoveAfterTheAddToDictionaryPromptShowsTheCandidatesOfTheWordAtTheCaret() {
        every { predictor.isInDictionary("zorp", any()) } returns false
        every { predictor.isInDictionary("zorp") } returns false
        val info = field()
        type("hello zorp ", info)
        assertWithMessage("precondition: the add prompt").that(barWords.single()).contains("zorp")

        moveCaretTo("hel".length, info)
        assertWithMessage("the bar shows candidates for the word at the caret")
            .that(barWords).containsAtLeast("help", "hello", "held")

        tap("help", info)
        assertWithMessage("the tap replaced only the word at the caret")
            .that(editor.toString()).isEqualTo("help zorp ")
    }

    /**
     * R-7 (WP9, 2026-07-20) stays fixed: a cursor sync that reads the editor before the
     * autocorrection's own write landed (it still shows `wrold|`) is about the prompt's word, and
     * the undo prompt survives it.
     */
    @Test
    fun aSyncOnTheAutocorrectedWordItselfKeepsTheUndoPrompt() {
        val info = field()
        type("hello wrold ", info)
        val prompt = barWords.toList()
        assertWithMessage("precondition: the undo prompt").that(prompt).containsExactly("wrold", "world").inOrder()

        staleView = "hello wrold" to "hello wrold".length
        reportedCaret = editor.length
        selectionUpdate(info)
        staleView = null
        assertWithMessage("a stale readback of the corrected word keeps the prompt").that(barWords).isEqualTo(prompt)
        tap("wrold", info)
        assertWithMessage("the undo still works").that(editor.toString()).isEqualTo("hello wrold ")
    }

    /**
     * The caret moved back to the end of the corrected word: the undo looks for the word and its
     * space before the caret, so a tap on the offer changed nothing there (audit 2026-12-27, 2.3).
     */
    @Test
    fun theCaretBackAtTheEndOfTheAutocorrectedWordEndsTheUndoPrompt() {
        val info = field()
        type("hello wrold ", info)
        moveCaretTo("hello world".length, info)
        assertWithMessage("no offer that does nothing").that(barWords).doesNotContain("wrold")
        assertWithMessage("nothing to undo here").that(tracker.getLastAutocorrectOriginalWord()).isNull()
    }

    // ------------------------------------------------------------------ context at the caret

    /**
     * 2026-12-09 finding: a tap into the middle of `brown` predicted with context `[a, book]`, the
     * last words typed, instead of the words before the caret. After a caret move that is not
     * the echo of a typed letter, the context is read from the editor text before the word.
     */
    @Test
    fun aCaretMoveIntoEarlierTextPredictsWithTheWordsBeforeTheCaret() {
        val info = field()
        type("the quick brown fox read a book ", info)
        assertWithMessage("typed context").that(tracker.getContextWords()).containsExactly("a", "book").inOrder()

        moveCaretTo("the quick br".length, info)

        assertWithMessage("the tracker synced the word at the caret").that(tracker.getCurrentWord()).isEqualTo("br")
        assertWithMessage("the request for the word at the caret")
            .that(requests.last()).isEqualTo("br" to listOf("the", "quick"))
        assertWithMessage("the tracker's context follows the caret")
            .that(tracker.getContextWords()).containsExactly("the", "quick").inOrder()
    }

    /** A sentence end before the word: no context crosses it (as the learn path and the park path). */
    @Test
    fun aCaretMoveAfterASentenceEndPredictsWithoutContext() {
        val info = field()
        type("we left. then a book ", info)

        moveCaretTo("we left. th".length, info)

        assertWithMessage("the request for the word at the caret")
            .that(requests.last()).isEqualTo("th" to emptyList<String>())
    }

    /**
     * Terminal and blind (REMOTE) fields: the editor readback is not the user's text, so the
     * keystroke-tracked context stays (.claude/skills/ime-key-routing/SKILL.md, blind fields) and the cursor sync does
     * not replace it.
     */
    @Test
    fun aTerminalFieldKeepsTheKeystrokeContext() {
        val info = field().apply { packageName = "com.termux" }
        type("echo hello wor", info)
        val typedContext = tracker.getContextWords()

        moveCaretTo("ech".length, info)

        assertWithMessage("context in a terminal after a caret move")
            .that(tracker.getContextWords()).isEqualTo(typedContext)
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
