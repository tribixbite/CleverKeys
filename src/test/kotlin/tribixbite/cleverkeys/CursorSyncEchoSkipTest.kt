package tribixbite.cleverkeys

import android.os.Handler
import android.text.InputType
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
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
 * The cursor sync after the keyboard's own typed letter (Pixel 8 Pro verbose log, 2026-12-09:
 * 1.27 predictions per tap, the second from `synchronizeWithCursor` ~120 ms after the tap with the
 * same prefix and result). The echo of a typed letter must not run the prediction again; a caret
 * the user moved must.
 *
 * Mock tier. REAL: [InputCoordinator.onCursorMoved] (its debounce and sync runnable; the
 * coordinator is Objenesis-allocated with a recording [Handler] for the 100 ms delay, which
 * [elapseDebounce] fires), the [SuggestionHandler] typing / cursor-sync / park bodies, the
 * tracker. The only mirrored piece is `CleverKeysService.onUpdateSelection`'s ten lines of glue
 * ([selectionUpdate]): the owned-callback gate, the unowned update, then onCursorMoved for a
 * collapsed moved caret. The editor is a StringBuilder with a movable caret; prediction tasks
 * run on demand and the main-thread post runs inline.
 */
class CursorSyncEchoSkipTest {

    private val objenesis = ObjenesisStd()

    private lateinit var config: Config
    private lateinit var tracker: PredictionContextTracker
    private lateinit var predictor: WordPredictor
    private lateinit var bar: SuggestionBar
    private lateinit var ic: InputConnection
    private lateinit var handler: SuggestionHandler
    private lateinit var coordinator: InputCoordinator

    private val editor = StringBuilder()
    private var caret = 0
    private var reportedCaret = 0
    private val pendingTasks = ArrayList<Runnable>()

    /** The debounced sync runnables InputCoordinator posted and has not removed. */
    private val delayed = ArrayList<Runnable>()

    /** Prefixes the predictor was asked for, in order. */
    private val predicted = ArrayList<String>()

    /** What the bar shows, and its content generation (bumped on every applied change). */
    private var barWords: List<String> = emptyList()
    private var barGeneration = 0

    /** End of the last reported selection; null = a caret at [reportedCaret]. */
    private var reportedSelectionEnd: Int? = null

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
        config.next_word_prediction_enabled = false
        config.on_device_learning_enabled = false
        config.custom_terminal_packages = emptySet()
        config.primary_language = "en"
        every { Config.globalConfig() } returns config
        every { Config.globalConfigOrNull() } returns config

        tracker = PredictionContextTracker()

        predicted.clear()
        predictor = mockk(relaxed = true)
        every { predictor.predictWordsWithContext(any(), any()) } answers {
            val prefix = firstArg<String>()
            predicted += prefix
            WordPredictor.PredictionResult(listOf(prefix + "x", prefix + "y"), listOf(90, 80))
        }
        every { predictor.autoCorrect(any()) } answers { firstArg() }
        every { predictor.isInDictionary(any()) } returns true
        every { predictor.isInDictionary(any(), any()) } returns true
        every { predictor.isWordDisabled(any()) } returns false
        every { predictor.applyUserWordCaseToList(any()) } answers { firstArg() }
        val predictions = mockk<PredictionCoordinator>(relaxed = true)
        every { predictions.getWordPredictor() } returns predictor

        barWords = emptyList()
        barGeneration = 0
        bar = mockk(relaxed = true)
        every { bar.getMetaForSuggestion(any()) } returns null
        every { bar.contentGeneration() } answers { barGeneration }
        every { bar.setSuggestionsWithScores(any(), any(), any(), any(), any()) } answers {
            val words = firstArg<List<String>>().toList()
            // The real bar skips an identical repaint without bumping its generation.
            if (words != barWords) { barWords = words; barGeneration++ }
        }
        every { bar.clearSuggestions() } answers { barWords = emptyList(); barGeneration++ }
        every { bar.getTopSuggestion() } answers { barWords.firstOrNull() }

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
        every { ic.getCursorCapsMode(any()) } returns 0
        // `ExtractedTextRequest()` is an android.jar stub that throws here.
        EditorSelectionReader.newExtractedTextRequest = { objenesis.newInstance(ExtractedTextRequest::class.java) }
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
        handler.setField("predictionCoordinator", predictions)
        handler.setField("suggestionBar", bar)
        handler.setField("config", config)
        handler.setField("contractionManager", contractions)
        handler.setField("keyeventhandler", keyEvents)
        handler.setField("predictionTasks", tasks)
        handler.setField("mainHandler", main)
        handler.setField("fieldAllowsPersonalizedLearning", true)
        handler.setField("autocorrectMemo", AutocorrectMemo())
        handler.setField("context", mockk<android.content.Context>(relaxed = true))

        // The real coordinator, minus its constructor (which builds a main-looper Handler).
        delayed.clear()
        val syncHandler = mockk<Handler>(relaxed = true)
        every { syncHandler.postDelayed(any(), any()) } answers {
            if (secondArg<Long>() == 0L) firstArg<Runnable>().run() else delayed += firstArg<Runnable>()
            true
        }
        every { syncHandler.removeCallbacks(any<Runnable>()) } answers { delayed.remove(firstArg<Runnable>()); Unit }
        coordinator = objenesis.newInstance(InputCoordinator::class.java)
        coordinator.setField("config", config)
        coordinator.setField("contextTracker", tracker)
        coordinator.setField("predictionCoordinator", predictions)
        coordinator.setField("suggestionBar", bar)
        coordinator.setField("syncHandler", syncHandler)
        coordinator.setCursorSyncDelegate(handler)
    }

    @After
    fun teardown() {
        EditorSelectionReader.newExtractedTextRequest = { ExtractedTextRequest() }
        unmockkAll()
    }

    // ------------------------------------------------------------------ fixtures

    private fun field(pkg: String = "com.example.notes"): EditorInfo =
        objenesis.newInstance(EditorInfo::class.java).apply {
            packageName = pkg
            inputType = InputType.TYPE_CLASS_TEXT
        }

    private fun runPredictions() {
        while (pendingTasks.isNotEmpty()) {
            val queued = pendingTasks.toList()
            pendingTasks.clear()
            queued.forEach { it.run() }
        }
    }

    /** CleverKeysService.onUpdateSelection for a collapsed caret at [caret] (see the class KDoc). */
    private fun selectionUpdate(info: EditorInfo) = selectionUpdate(caret, caret, info)

    /** CleverKeysService.onUpdateSelection from the last reported selection to [start]..[end]. */
    private fun selectionUpdate(start: Int, end: Int, info: EditorInfo) {
        val oldStart = reportedCaret
        val oldEnd = reportedSelectionEnd ?: oldStart
        reportedCaret = start
        reportedSelectionEnd = end
        handler.onEditorSelectionChanged(start, end) {
            handler.onUnownedSelectionUpdate(oldStart, oldEnd, start, end, ic)
            if (InputCoordinator.leavesCaretToSync(oldStart, oldEnd, start, end)) {
                coordinator.onCursorMoved(
                    start, ic, "en", info,
                    selectionDeleted = InputCoordinator.endsSelectionAtItsStart(oldStart, oldEnd, start, end),
                )
            } else if (start != end) {
                coordinator.onSelectionMade(ic, "en", info)
            }
        }
    }

    /** The 100 ms debounce runs out: the sync runnable still posted fires. */
    private fun elapseDebounce() {
        val due = delayed.toList()
        delayed.clear()
        due.forEach { it.run() }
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
            elapseDebounce()
        }
    }

    /** The user taps into the text: only the editor knows; it reports the new caret. */
    private fun moveCaretTo(position: Int, info: EditorInfo) {
        caret = position
        selectionUpdate(info)
        elapseDebounce()
    }

    // ------------------------------------------------------------------ a deleted selection

    /** Note10+, rc.4: `hello`, Select all, Backspace, `teh` offered to add `HelloTeh` to the dictionary. */
    @Test
    fun theWordAfterADeletedSelectionIsNotJoinedToTheDeletedOne() {
        val info = field()
        type("hello", info)
        selectionUpdate(0, 5, info) // Ctrl+A
        editor.setLength(0)
        caret = 0
        selectionUpdate(0, 0, info) // the selection is deleted: (0,5) → (0,0)
        elapseDebounce()

        assertWithMessage("the deleted word is forgotten").that(tracker.getCurrentWord()).isEmpty()
        type("teh", info)
        assertWithMessage("the new word").that(tracker.getCurrentWord()).isEqualTo("teh")
    }

    /** Pixels, 2026-12-26: the next letter came inside the 100 ms debounce, `teh ` became `Helter `. */
    @Test
    fun aLetterTypedRightAfterADeletedSelectionStartsANewWord() {
        val info = field()
        type("hello", info)
        selectionUpdate(0, 5, info)
        editor.setLength(0)
        caret = 0
        selectionUpdate(0, 0, info)

        // No elapseDebounce() before the letter.
        type("t", info)

        assertWithMessage("the new word").that(tracker.getCurrentWord()).isEqualTo("t")
        assertWithMessage("never predicted for a joined word").that(predicted).doesNotContain("hellot")
    }

    /**
     * Saga, 2026-12-26: `One hello two`, `hello` selected, `teh ` typed fast over it. The letters
     * joined `two`, the word at the old caret, and its correction deleted the user's text.
     */
    @Test
    fun aLetterTypedOverASelectionGoesOnFromTheTextBeforeIt() {
        val info = field()
        type("One hello two", info)
        caret = 4 // what the editor reads before and after a selection of "hello"
        every { ic.getTextAfterCursor(any(), any()) } answers {
            editor.substring(9, minOf(editor.length, 9 + firstArg<Int>()))
        }
        selectionUpdate(4, 9, info)
        elapseDebounce()
        assertWithMessage("no word stands before the selection").that(tracker.getCurrentWord()).isEmpty()

        handler.handleRegularTyping("t", ic, info)
        assertWithMessage("the word typed over it").that(tracker.getCurrentWord()).isEqualTo("t")
    }

    /** Half a word selected: typing over it continues the half that stays. */
    @Test
    fun aSelectionInsideAWordLeavesThePartBeforeIt() {
        val info = field()
        type("hello", info)
        val before = barWords
        caret = 3
        selectionUpdate(3, 5, info)
        elapseDebounce()

        assertWithMessage("the part before the selection").that(tracker.getCurrentWord()).isEqualTo("hel")
        assertWithMessage("the bar is left as it is").that(barWords).isEqualTo(before)
    }

    /** What a space leaves after correcting `teh` in [text]: the undo pair on the bar, held like a prompt. */
    private fun correctedTehAtTheEndOf(text: String) {
        editor.append(text)
        caret = editor.length
        reportedCaret = caret
        tracker.setLastAutoInsertedWord("the")
        tracker.setLastAutocorrectOriginalWord("teh")
        tracker.setLastCommitSource(PredictionSource.AUTOCORRECT)
        handler.setField("specialPromptActive", true)
        barWords = listOf("teh", "the")
    }

    /** Pixel 11 Pro, Note10+ 2026-12-26: `teh | the` stayed at any caret with no word before it. */
    @Test
    fun theUndoPairLeavesTheBarWhenTheCaretLeavesTheCorrection() {
        correctedTehAtTheEndOf("hello the ")
        moveCaretTo(0, field())

        assertWithMessage("the bar").that(barWords).doesNotContain("teh")
        assertWithMessage("nothing to undo here").that(tracker.getLastAutocorrectOriginalWord()).isNull()
    }

    /**
     * Pixel 8 Pro, 2026-12-26: 50 ms after a tap on `One` the bar still showed `teh | the` while
     * the words for `One` were computed, and a tap on `teh` replaced `One`.
     */
    @Test
    fun theUndoPairLeavesTheBarAtOnceWhenTheCaretLandsOnAWord() {
        correctedTehAtTheEndOf("one hello the ")
        var shownAtRequest: List<String>? = null
        every { predictor.predictWordsWithContext("one", any()) } answers {
            shownAtRequest = barWords
            WordPredictor.PredictionResult(emptyList(), emptyList())
        }
        moveCaretTo(3, field())

        assertWithMessage("the words for the new caret were asked for").that(shownAtRequest).isNotNull()
        assertWithMessage("the bar meanwhile").that(shownAtRequest).isEmpty()
    }

    @Test
    fun theUndoPairLeavesTheBarWhenTextIsSelected() {
        correctedTehAtTheEndOf("hello the ")
        caret = 0
        every { ic.getSelectedText(any()) } returns "hello"
        selectionUpdate(0, 5, field())
        elapseDebounce()

        assertWithMessage("the bar").that(barWords).isEmpty()
        assertWithMessage("nothing to undo here").that(tracker.getLastAutocorrectOriginalWord()).isNull()
    }

    /** Pre-tag audit 2026-12-27, 2.2: an editor that answers "" to every read proves nothing. */
    @Test
    fun theUndoPairStaysInAnEditorThatReadsBackNothing() {
        correctedTehAtTheEndOf("hello the ")
        every { ic.getTextBeforeCursor(any(), any()) } returns ""
        every { ic.getExtractedText(any(), any()) } returns null
        reportedCaret = caret - 1
        selectionUpdate(field())
        elapseDebounce()

        assertWithMessage("the bar").that(barWords).containsExactly("teh", "the").inOrder()
        assertWithMessage("still undoable").that(tracker.getLastAutocorrectOriginalWord()).isEqualTo("teh")
    }

    /**
     * Pre-tag audit 2026-12-27, 2.3: with "Backspace undoes autocorrect" off, Backspace took the
     * space after the correction and the bar kept `teh | the`, whose `teh` then did nothing.
     */
    @Test
    fun theUndoPairLeavesTheBarWhenTheSpaceAfterTheCorrectionIsDeleted() {
        correctedTehAtTheEndOf("hello the ")
        editor.setLength(editor.length - 1)
        caret = editor.length
        selectionUpdate(field())
        elapseDebounce()

        assertWithMessage("the bar").that(barWords).doesNotContain("teh")
        assertWithMessage("nothing to undo here").that(tracker.getLastAutocorrectOriginalWord()).isNull()
    }

    /** Control: the caret update of the correction's own write keeps the pair. */
    @Test
    fun theUndoPairStaysWhileTheCaretIsAtTheCorrection() {
        correctedTehAtTheEndOf("hello the ")
        reportedCaret = caret - 1
        selectionUpdate(field())
        elapseDebounce()

        assertWithMessage("the bar").that(barWords).containsExactly("teh", "the").inOrder()
        assertWithMessage("still undoable").that(tracker.getLastAutocorrectOriginalWord()).isEqualTo("teh")
    }

    @Test
    fun onlyASelectionThatEndedAtItsStartIsSyncedAtOnce() {
        fun atOnce(oldStart: Int, oldEnd: Int, start: Int, end: Int) =
            InputCoordinator.endsSelectionAtItsStart(oldStart, oldEnd, start, end)
        assertWithMessage("deleted").that(atOnce(0, 5, 0, 0)).isTrue()
        assertWithMessage("deleted, selected backwards").that(atOnce(7, 4, 4, 4)).isTrue()
        assertWithMessage("typed over").that(atOnce(4, 7, 5, 5)).isFalse()
        assertWithMessage("a caret moved").that(atOnce(3, 3, 4, 4)).isFalse()
        assertWithMessage("a selection resized").that(atOnce(0, 5, 0, 3)).isFalse()
    }

    @Test
    fun onlyACaretThatMovedOrEndedASelectionIsSynced() {
        fun syncs(oldStart: Int, oldEnd: Int, start: Int, end: Int) =
            InputCoordinator.leavesCaretToSync(oldStart, oldEnd, start, end)
        assertWithMessage("moved").that(syncs(3, 3, 4, 4)).isTrue()
        assertWithMessage("a selection deleted, collapsing to its start").that(syncs(0, 5, 0, 0)).isTrue()
        assertWithMessage("a selection typed over").that(syncs(4, 7, 5, 5)).isTrue()
        assertWithMessage("a selection made").that(syncs(5, 5, 0, 5)).isFalse()
        assertWithMessage("nothing changed").that(syncs(3, 3, 3, 3)).isFalse()
    }

    // ------------------------------------------------------------------ the echo

    /** The production issue: a typed letter plus its own caret echo predicts once, not twice. */
    @Test
    fun aTypedLetterAndItsCaretEchoPredictOnce() {
        val info = field()
        type("he", info)
        predicted.clear()

        type("l", info)

        assertWithMessage("predictions for one typed letter, including its caret echo's sync")
            .that(predicted).containsExactly("hel")
        assertWithMessage("the bar shows the typed word's candidates")
            .that(barWords).containsExactly("helx", "hely").inOrder()
        assertWithMessage("the sync still read the editor").that(tracker.getCurrentWord()).isEqualTo("hel")
    }

    /** Several letters typed inside one debounce window: one prediction each, and none for the sync. */
    @Test
    fun lettersTypedFasterThanTheDebounceStillPredictOnceEach() {
        val info = field()
        type("w", info)
        predicted.clear()

        for (c in "ord") {
            editor.insert(caret, c)
            caret++
            handler.handleRegularTyping(c.toString(), ic, info)
            runPredictions()
            selectionUpdate(info)
        }
        elapseDebounce()

        assertWithMessage("one prediction per typed letter, none for the collapsed sync")
            .that(predicted).containsExactly("wo", "wor", "word").inOrder()
    }

    /** An editor that reports two typed letters in one callback: still their echo. */
    @Test
    fun anEchoCoalescingTwoTypedLettersIsStillAnEcho() {
        val info = field()
        type("w", info)
        predicted.clear()

        for (c in "or") {
            editor.insert(caret, c)
            caret++
            handler.handleRegularTyping(c.toString(), ic, info)
            runPredictions()
        }
        selectionUpdate(info)
        elapseDebounce()

        assertWithMessage("the coalesced echo adds no prediction").that(predicted).containsExactly("wo", "wor").inOrder()
    }

    // ------------------------------------------------------------------ real moves still re-predict

    /**
     * The hardest case for the skip: the user taps after an EARLIER `the`, where the prefix, the
     * (session-typed) context words, the field and the bar are all the same as after the typed
     * one. Only the caret differs, so only the move itself can say the sync must re-predict.
     */
    @Test
    fun aManualMoveToAnIdenticalWordElsewhereStillRePredicts() {
        val info = field()
        type("the cat the", info)
        predicted.clear()

        moveCaretTo("the".length, info)

        assertWithMessage("the sync read the word at the new caret").that(tracker.getCurrentWord()).isEqualTo("the")
        assertWithMessage("a caret the user moved is predicted for, even for the same word")
            .that(predicted).containsExactly("the")
    }

    @Test
    fun aManualMoveIntoAnotherWordRePredictsForThatWord() {
        val info = field()
        type("hello world", info)
        predicted.clear()

        moveCaretTo("hel".length, info)

        assertWithMessage("the word at the new caret is predicted").that(predicted).containsExactly("hel")
        assertWithMessage("the bar follows the caret").that(barWords).containsExactly("helx", "hely").inOrder()
    }

    /** A move back to where the typed word ends, after a move away: re-predicted, not skipped. */
    @Test
    fun aMoveBackToTheTypedWordAfterAMoveAwayRePredicts() {
        val info = field()
        type("the cat", info)
        moveCaretTo("th".length, info)
        predicted.clear()

        moveCaretTo(editor.length, info)

        assertWithMessage("returning to the typed word is a manual move").that(predicted).containsExactly("cat")
    }

    /** Something else repainted the bar after the typed letter's prediction: the sync restores it. */
    @Test
    fun aBarChangedByAnythingElseIsRePredictedOnTheEcho() {
        val info = field()
        type("ca", info)
        predicted.clear()

        editor.insert(caret, 't'); caret++
        handler.handleRegularTyping("t", ic, info)
        runPredictions()
        // e.g. a message or another feature replaced the bar before the echo's sync ran.
        barWords = listOf("other"); barGeneration++
        selectionUpdate(info)
        elapseDebounce()

        assertWithMessage("typing, then the sync because the bar moved on")
            .that(predicted).containsExactly("cat", "cat").inOrder()
        assertWithMessage("the bar shows the word's candidates again").that(barWords).containsExactly("catx", "caty").inOrder()
    }

    /**
     * Audit 2026-12-24, L-1: the caret moved in one field and the user reached another within the
     * debounce. The sync read the old field's text into the new field's typed word.
     */
    @Test
    fun debouncedCursorSyncDropsWhenFocusedFieldChangedBeforeTimerFires() {
        val info = field()
        var live: Pair<InputConnection?, EditorInfo?> = ic to info
        coordinator.setCurrentInputProvider { live }
        type("hello world", info)
        predicted.clear()
        caret = "hel".length
        selectionUpdate(info)
        assertWithMessage("one sync pending").that(delayed).hasSize(1)

        live = mockk<InputConnection>(relaxed = true) to field("com.example.other")
        tracker.clearAll()
        elapseDebounce()

        assertWithMessage("the old field's word").that(tracker.getCurrentWord()).isEmpty()
        assertWithMessage("predictions for the old field").that(predicted).isEmpty()
    }

    // ------------------------------------------------------------------ debounce and blind fields

    /** InputCoordinator's debounce: two moves inside 100 ms run one sync, for the last caret. */
    @Test
    fun twoRapidManualMovesRunOneSyncForTheLastCaret() {
        val info = field()
        type("alpha beta", info)
        predicted.clear()

        caret = "al".length
        selectionUpdate(info)
        caret = "alpha be".length
        selectionUpdate(info)
        assertWithMessage("one sync pending after two moves").that(delayed).hasSize(1)
        elapseDebounce()

        assertWithMessage("only the last caret is predicted for").that(predicted).containsExactly("be")
    }

    /**
     * A terminal (Termux): the sync never reads the editor there, the keystroke-tracked word is
     * the only record, and the echo of a typed letter adds no second prediction either.
     */
    @Test
    fun aTerminalsTypedLetterEchoPredictsOnceAndKeepsTheTrackedWord() {
        val info = field(pkg = "com.termux")
        type("ls", info)
        predicted.clear()

        type("b", info)

        assertWithMessage("the tracked word stays the keystroke record").that(tracker.getCurrentWord()).isEqualTo("lsb")
        assertWithMessage("one prediction for the typed letter").that(predicted).containsExactly("lsb")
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
