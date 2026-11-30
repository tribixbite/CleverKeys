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

    /** An editor still answering from before the keyboard's last write: (text, caret); null = current. */
    private var staleView: Pair<String, Int>? = null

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
        staleView = null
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


    // ------------------------------------------------------------------ r35: pastes and glued words

    /**
     * A paste the way the paste key, Ctrl+V and the clipboard pane do it: KeyEventHandler reports
     * it ([KeyEventHandler.LearningHooks.onTextPasted]), the app writes the text, its selection
     * update follows.
     */
    private fun paste(text: String, info: EditorInfo) {
        handler.onTextPasted()
        editor.insert(caret, text); caret += text.length
        selectionUpdate(info)
    }

    private fun chips() = barWords.filter { it.startsWith(Suggestion.EXACT_ADD_PREFIX) }

    /** Saga r35: pasting `r35pastetext` left a `+pastetext` chip on the bar. */
    @Test
    fun aPasteOffersNoChipOrPromptForThePastedWord() {
        val info = start(field())
        paste("hello zor", info)
        assertWithMessage("no +word chip for the word a paste left at the caret").that(chips()).isEmpty()

        setup()
        val again = start(field())
        paste("hello zorp", again)
        type(" ", again)
        assertWithMessage("no add prompt for a pasted word").that(barWords).doesNotContain(addPrompt("zorp"))
    }

    /** Typing onto the pasted word makes it the user's: the chip is back (the control). */
    @Test
    fun typingAfterAPasteOffersTheChipAgain() {
        val info = start(field())
        paste("hello zo", info)
        type("r", info)
        assertWithMessage("the user typed onto it").that(chips()).containsExactly(Suggestion.ExactAdd("zor").wire)
    }

    /**
     * `r35pastetext`: the tracker splits words at digits (prediction keeps `pastetext`), but no
     * offer may name a split piece of an alphanumeric token, pasted or typed — the same rule the
     * add prompt follows for a token with digits (AutocorrectContextGuard.isNonProseContext).
     */
    @Test
    fun aWordGluedToDigitsIsNeverOffered() {
        val info = start(field())
        type("r35zor", info)
        assertWithMessage("no +zor chip inside `r35zor`").that(chips()).isEmpty()
        type("p ", info)
        assertWithMessage("no add prompt for `zorp` of `r35zorp`").that(barWords).doesNotContain(addPrompt("zorp"))

        setup()
        val caretInside = start(field())
        editor.append("zor35"); caret = 3; selectionUpdate(caretInside)
        assertWithMessage("no chip for the caret in `zor|35`").that(chips()).isEmpty()
    }

    // ------------------------------------------------------------------ r36: resumed words keep their spelling

    /** The keyboard's Backspace on a collapsed caret: the editor drops a char, the handler sees it, the caret is reported. */
    private fun backspace(info: EditorInfo) {
        editor.deleteCharAt(caret - 1); caret--
        handler.handleBackspace(ic, info)
        runPredictions()
        selectionUpdate(info)
    }

    /** The user taps the caret to [position] (a manual move: the editor reports it, cursor sync reads the word there). */
    private fun caretTo(position: Int, info: EditorInfo) {
        caret = position
        selectionUpdate(info)
    }

    /**
     * Pixel r36: paste `hello zorpf`, type a space, and the field read `hello corps `; `hello teh`
     * gave `hello the `. A word CleverKeys did not see typed is never replaced at a space or mark
     * (maintainer rule 2026-11-30; AOSP LatinIME `Suggest`: no auto-correction while
     * `WordComposer.isResumed()`).
     */
    @Test
    fun aPastedWordIsNotAutocorrectedBySpace() {
        val info = start(field())
        paste("hello wrold", info)
        type(" ", info)
        assertWithMessage("a space after a pasted word keeps it").that(editor.toString()).isEqualTo("hello wrold ")
        assertWithMessage("no autocorrect undo pair on the bar").that(barWords).doesNotContain("world")
        // Nor is it learned as typed usage: only words the user typed reach the learn funnel.
        io.mockk.verify(exactly = 0) { predictor.addWordToContext("wrold", any()) }
        io.mockk.verify(exactly = 0) { predictor.addWordToContext("world", any()) }
    }

    @Test
    fun aPastedWordIsNotAutocorrectedByPunctuation() {
        for (mark in listOf(".", ",", "?")) {
            setup()
            val info = start(field())
            paste("hello wrold", info)
            type(mark, info)
            assertWithMessage("`$mark` after a pasted word keeps it").that(editor.toString()).isEqualTo("hello wrold$mark")
        }
    }

    /** I-word casing is a replacement too: a pasted `i` stays as it was pasted. */
    @Test
    fun aPastedIIsNotRecased() {
        val info = start(field())
        paste("so i", info)
        type(" ", info)
        assertWithMessage("a pasted `i` keeps its case").that(editor.toString()).isEqualTo("so i ")
    }

    /** Typing onto the pasted word makes it the user's: autocorrect applies as to any typed word. */
    @Test
    fun typingALetterOntoAPastedWordMakesItTheUsersAndAutocorrectApplies() {
        val info = start(field())
        paste("hello wrol", info)
        type("d ", info)
        assertWithMessage("typed onto it: corrected at the space").that(editor.toString()).isEqualTo("hello world ")
        assertWithMessage("the undo pair is offered").that(barWords).containsExactly("wrold", "world").inOrder()
    }

    /** Deleting a letter of the pasted word makes it the user's too. */
    @Test
    fun deletingALetterOfAPastedWordMakesItTheUsersAndAutocorrectApplies() {
        val info = start(field())
        paste("hello wroldx", info)
        backspace(info)
        type(" ", info)
        assertWithMessage("edited with Backspace: corrected at the space").that(editor.toString()).isEqualTo("hello world ")
    }

    /** The caret placed after a word already in the field (a tap, an input restart): the word is resumed. */
    @Test
    fun aWordTheCaretWasPutAfterIsNotAutocorrectedBySpace() {
        val info = start(field())
        editor.append("wrold here")
        caretTo(5, info)
        type(" ", info)
        assertWithMessage("a space after a word the caret was moved to keeps it").that(editor.toString()).isEqualTo("wrold  here")
    }

    /** Typed, left (caret moved away), come back to: resumed, as LatinIME restarts suggestions there. */
    @Test
    fun aTypedWordTheCaretLeftAndCameBackToIsNotAutocorrectedBySpace() {
        val info = start(field())
        type("hello wrold", info)
        caretTo(2, info)
        caretTo(editor.length, info)
        type(" ", info)
        assertWithMessage("resumed: kept").that(editor.toString()).isEqualTo("hello wrold ")
    }

    /** The control for the caret case: a letter typed onto the resumed word makes it the user's. */
    @Test
    fun typingALetterOntoAWordTheCaretWasPutAfterMakesItTheUsers() {
        val info = start(field())
        editor.append("wrol here")
        caretTo(4, info)
        type("d ", info)
        assertWithMessage("typed onto it: corrected").that(editor.toString()).isEqualTo("world  here")
    }

    /** The control: a word typed whole is still corrected at the space. */
    @Test
    fun aTypedWordIsStillAutocorrectedBySpace() {
        val info = start(field())
        type("hello wrold ", info)
        assertWithMessage("typed: corrected").that(editor.toString()).isEqualTo("hello world ")
    }

    // ------------------------------------------------------------------ D4: every event dismisses

    /** `hello zorp ` raised "Add “zorp” to dictionary?" in an ordinary field. */
    private fun raisePrompt(): EditorInfo {
        val info = start(field())
        type("hello zorp ", info)
        assertWithMessage("precondition: the add prompt").that(barWords).containsExactly(addPrompt("zorp"))
        return info
    }

    private fun assertDismissed(event: String) {
        assertWithMessage("$event: the prompt left the bar").that(barWords).doesNotContain(addPrompt("zorp"))
        assertWithMessage("$event: the prompt state ended").that(handler.getField("specialPromptActive")).isEqualTo(false)
        assertWithMessage("$event: its word is no longer the bar's").that(tracker.getLastAutocorrectOriginalWord()).isNull()
    }

    /** A selection the editor reports (start != end), as onUpdateSelection would. */
    private fun selectionRange(start: Int, end: Int, info: EditorInfo) {
        reportedCaret = end
        caret = end
        handler.onEditorSelectionChanged(start, end) {
            handler.onUnownedSelectionUpdate(start, end, start, end, ic)
        }
        runPredictions()
    }

    @Test
    fun theKeyboardsOwnCallbacksKeepThePrompt() {
        val info = raisePrompt()
        // The space's own selection callback arrives again (late, coalesced): the editor still shows `zorp |`.
        selectionUpdate(info)
        assertWithMessage("own callback").that(barWords).containsExactly(addPrompt("zorp"))
        // R-7: a callback answered by an editor that does not show the space yet.
        staleView = "hello zorp" to "hello zorp".length
        handler.onEditorSelectionChanged(caret, caret) {}
        staleView = null
        assertWithMessage("stale callback").that(barWords).containsExactly(addPrompt("zorp"))
        assertWithMessage("still the prompt's state").that(handler.getField("specialPromptActive")).isEqualTo(true)
    }

    @Test
    fun typingALetterDismissesThePrompt() {
        val info = raisePrompt()
        type("a", info)
        assertDismissed("a letter")
    }

    @Test
    fun aSpaceOrPunctuationDismissesThePrompt() {
        var info = raisePrompt()
        type(" ", info)
        assertDismissed("a second space")
        setup(); info = raisePrompt()
        type(",", info)
        assertDismissed("a comma")
    }

    @Test
    fun anEmojiDismissesThePrompt() {
        val info = raisePrompt()
        val emoji = "😀"
        editor.insert(caret, emoji); caret += emoji.length
        handler.handleRegularTyping(emoji, ic, info)
        runPredictions(); selectionUpdate(info)
        assertDismissed("an emoji")
    }

    @Test
    fun backspaceDismissesThePrompt() {
        val info = raisePrompt()
        // KeyEventHandler: the key event deletes one character, then handle_backspace.
        editor.deleteCharAt(caret - 1); caret--
        handler.handleBackspace(ic, info)
        assertDismissed("Backspace")
        selectionUpdate(info)
        assertWithMessage("Backspace: the caret's word, not the prompt").that(barWords).doesNotContain(addPrompt("zorp"))
    }

    /** Backspace's #110 autocorrect undo raises the add offer; that same Backspace keeps it, the next ends it. */
    @Test
    fun theOfferABackspaceUndoRaisedSurvivesThatBackspaceOnly() {
        val info = start(field())
        type("hello wrold ", info)
        // KeyEventHandler.handleBackspaceUndoAutocorrect: restore, report, then handle_backspace.
        editor.setLength(0); editor.append("hello wrold "); caret = editor.length
        handler.onAutocorrectUndone("world", "wrold", originalCompleted = true, ic = ic, editorInfo = info)
        handler.handleBackspace(ic, info)
        assertWithMessage("the undo's own Backspace keeps its offer").that(barWords).containsExactly(addPrompt("wrold"))
        editor.deleteCharAt(caret - 1); caret--
        handler.handleBackspace(ic, info)
        assertWithMessage("the next Backspace ends it").that(barWords).doesNotContain(addPrompt("wrold"))
    }

    @Test
    fun wordDeleteDismissesThePrompt() {
        val info = raisePrompt()
        handler.handleDeleteLastWord(ic, info)
        assertDismissed("delete word")
    }

    @Test
    fun enterArrowsTheActionAndEditingCommandsDismissThePrompt() {
        // KeyEventHandler reports each of them through handle_non_text_input.
        val info = raisePrompt()
        handler.handleNonTextInput(info)
        assertDismissed("a non-text key")
    }

    @Test
    fun aCaretMoveDismissesThePromptEvenOntoItsOwnWord() {
        var info = raisePrompt()
        moveCaretTo("hel".length, info)
        assertDismissed("a caret moved into another word")
        assertWithMessage("the bar follows the caret").that(barWords).containsAtLeast("help", "hello", "held")

        setup(); info = raisePrompt()
        moveCaretTo("hello zorp".length, info)
        assertDismissed("a caret moved to the end of the prompt's word")
    }

    @Test
    fun aSelectionDismissesThePrompt() {
        val info = raisePrompt()
        selectionRange(0, "hello".length, info)
        assertDismissed("a selection made in the app")
    }

    @Test
    fun anAppSidePasteDismissesThePrompt() {
        // The app's own Paste (toolbar, long press): only its selection update reaches the keyboard.
        val info = raisePrompt()
        val pasted = "and more "
        editor.insert(caret, pasted); caret += pasted.length
        selectionUpdate(info)
        assertDismissed("an app-side paste")
    }

    @Test
    fun anAppClearingTheFieldDismissesThePrompt() {
        // Chrome's address bar: the text was deleted and the prompt stayed (maintainer report).
        val info = raisePrompt()
        editor.setLength(0); caret = 0
        selectionUpdate(info)
        assertDismissed("the field cleared by the app")
    }

    @Test
    fun aSwipeDismissesThePrompt() {
        val info = raisePrompt()
        tracker.setWasLastInputSwipe(true)
        val coordinator = mockk<InputCoordinator>(relaxed = true).also { every { it.getCurrentSwipeData() } returns null }
        handler.handleSwipePredictionResults(
            listOf("world", "would"), listOf(100, 99), ic, info, mockk<Resources>(relaxed = true), false, false, coordinator
        )
        runPredictions()
        assertDismissed("a swipe")
    }

    @Test
    fun aFieldSwitchOrHidingTheKeyboardDismissesThePrompt() {
        var info = raisePrompt()
        handler.onInputFieldStarted(field(), restarting = false, ic = ic)
        assertDismissed("another field")
        setup(); info = raisePrompt()
        // onFinishInputView, an input restart and a dictation write end the editor session.
        handler.onEditorSessionChanged()
        assertDismissed("keyboard hidden / voice write")
    }

    @Test
    fun theOfferAfterAnAutocorrectUndoIsDismissedToo() {
        val info = start(field())
        type("hello wrold ", info)
        tap("wrold", info)
        assertWithMessage("precondition: the offer").that(barWords).containsExactly(addPrompt("wrold"))
        editor.deleteCharAt(caret - 1); caret--
        handler.handleBackspace(ic, info)
        assertWithMessage("Backspace ended the offer").that(barWords).doesNotContain(addPrompt("wrold"))
        assertWithMessage("its state too").that(handler.getField("specialPromptActive")).isEqualTo(false)
    }

    @Test
    fun thePreferWhenSwipingOfferIsDismissedByBackspaceAndACaretMove() {
        val info = start(field())
        type("hello ", info)
        val show = SuggestionHandler::class.java.getDeclaredMethod(
            "showSwipePreferenceOffer", String::class.java, InputConnection::class.java
        ).apply { isAccessible = true }
        show.invoke(handler, "git", ic)
        val offer = Suggestion.PreferSwipeWord("git").wire
        assertWithMessage("precondition: the offer").that(barWords).contains(offer)
        editor.deleteCharAt(caret - 1); caret--
        handler.handleBackspace(ic, info)
        assertWithMessage("Backspace ended the offer").that(barWords).doesNotContain(offer)
        assertWithMessage("no offer kept").that(handler.getField("swipePreferenceOffer")).isNull()

        show.invoke(handler, "git", ic)
        moveCaretTo(0, info)
        assertWithMessage("a caret move ended the offer").that(barWords).doesNotContain(offer)
    }

    /** The user taps into the text: only the editor knows; it reports the new caret. */
    private fun moveCaretTo(position: Int, info: EditorInfo) {
        caret = position
        selectionUpdate(info)
    }

    private fun Any.getField(name: String): Any? {
        var cls: Class<*>? = javaClass
        while (cls != null) {
            cls.declaredFields.firstOrNull { it.name == name }?.let { it.isAccessible = true; return it.get(this) }
            cls = cls.superclass
        }
        error("no field $name on ${javaClass.name}")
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
