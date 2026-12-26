package tribixbite.cleverkeys

import android.content.Context
import android.content.res.Resources
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd

/**
 * The tappable "Added “x” to dictionary" confirmation (2026-09-26, user request): every IME path
 * that adds a word to the personal dictionary — the "Add to dictionary?" prompt, the "+word"
 * chip, the autocorrect undo — shows a bar confirmation whose second tap removes the word again
 * (the bar's two-tap state is [UndoableBarMessage], pinned in `UndoableBarMessageTest`).
 *
 * Pinned here, through the REAL [SuggestionHandler.onSuggestionSelected] entry the bar calls:
 *  - the confirmation is undoable only when the add actually INSERTED
 *    ([DictionaryManager.addUserWordOutcome] = ADDED) — undo must never delete a word the user had;
 *  - the undo removes the word and refreshes the predictors (so the swipe lexicon memo, keyed on
 *    `custom_words_<lang>` content, follows), and touches no text;
 *  - an undo after the dictionary language changed does nothing (the store is per language);
 *  - typing, backspace, a swipe or another suggestion tap dismisses the confirmation.
 *
 * The swipe "Prefer" offer's undo lives in `SwipeCorrectionOfferTest` (it needs that harness).
 * Harness: Objenesis-built handler, as `SuggestionTapAddAndIWordTest`.
 */
class DictionaryAddUndoTest {

    private val objenesis = ObjenesisStd()

    private lateinit var contextTracker: PredictionContextTracker
    private lateinit var coordinator: PredictionCoordinator
    private lateinit var dictionary: DictionaryManager
    private lateinit var predictor: WordPredictor
    private lateinit var bar: SuggestionBar
    private lateinit var ic: InputConnection
    private lateinit var resources: Resources
    private lateinit var config: Config
    private lateinit var context: Context

    private val undo = slot<() -> Unit>()
    private val shownMessage = slot<String>()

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
        config.word_prediction_enabled = true
        config.auto_space_after_suggestion = true // the default; the exact add follows it
        every { Config.globalConfig() } returns config

        dictionary = mockk(relaxed = true)
        // The outcome API (pre-tag audit 2026-11-28 follow-up): a relaxed enum default is not
        // "already stored", so both overloads are stubbed explicitly.
        every { dictionary.addUserWordOutcome(any(), any()) } returns DictionaryManager.UserWordAdd.NOT_NEW
        every { dictionary.getCurrentLanguage() } returns "en"
        every { dictionary.addUserWordOutcome(any()) } returns DictionaryManager.UserWordAdd.ADDED
        predictor = mockk(relaxed = true)
        every { predictor.autoDetectedSecondaryLanguage() } returns null
        coordinator = mockk(relaxed = true)
        every { coordinator.getDictionaryManager() } returns dictionary
        every { coordinator.getWordPredictor() } returns predictor

        contextTracker = mockk(relaxed = true)
        every { contextTracker.getLastCommitSource() } returns PredictionSource.UNKNOWN

        bar = mockk(relaxed = true)
        every { bar.getMetaForSuggestion(any()) } returns null
        every { bar.showUndoableMessage(capture(shownMessage), any(), capture(undo)) } just runs

        context = mockk(relaxed = true)
        every { context.getString(any(), *anyVararg()) } answers {
            val id = firstArg<Int>()
            @Suppress("UNCHECKED_CAST")
            val word = (args[1] as Array<Any?>).firstOrNull()
            when (id) {
                R.string.suggestion_added_to_dictionary -> "added:$word"
                R.string.suggestion_removed_from_dictionary -> "removed:$word"
                R.string.suggestion_prefer_when_swiping_added -> "prefers:$word"
                R.string.dict_error_add_word -> "failed:$word"
                else -> "string:$id"
            }
        }
        every { context.getString(R.string.suggestion_tap_again_to_undo) } returns "tap again"

        ic = mockk(relaxed = true)
        resources = mockk(relaxed = true)
    }

    @After
    fun teardown() = unmockkAll()

    private fun handler(): SuggestionHandler {
        val handler = objenesis.newInstance(SuggestionHandler::class.java)
        handler.setField("context", context)
        handler.setField("contextTracker", contextTracker)
        handler.setField("predictionCoordinator", coordinator)
        handler.setField("suggestionBar", bar)
        handler.setField("config", config)
        handler.setField("keyeventhandler", mockk<KeyEventHandler>(relaxed = true))
        handler.setField("predictionTasks", mockk<PredictionTaskRunner>(relaxed = true))
        return handler
    }

    private fun field(): EditorInfo =
        objenesis.newInstance(EditorInfo::class.java).apply {
            packageName = "com.example.notes"
            // An ordinary text field: an unset inputType is 0 = TYPE_NULL, a blind-field signal since 2026-10-13.
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }

    private fun SuggestionHandler.tap(wire: String) = onSuggestionSelected(wire, ic, field(), resources)

    // ------------------------------------------------------------- "Add to dictionary?"

    @Test
    fun theAddPromptConfirmationIsUndoable() {
        handler().tap(Suggestion.AddToDictionary("zebrafish").wire)

        verify(exactly = 1) { bar.showUndoableMessage("added:zebrafish", "tap again", any()) }
        verify(exactly = 0) { bar.showTemporaryMessage(any(), any(), any()) }
    }

    @Test
    fun undoingTheAddPromptRemovesTheWordAndRefreshesThePredictors() {
        handler().tap(Suggestion.AddToDictionary("zebrafish").wire)
        verify(exactly = 1) { coordinator.refreshCustomWords() }

        undo.captured.invoke()

        verify(exactly = 1) { dictionary.removeUserWord("zebrafish") }
        verify(exactly = 2) { coordinator.refreshCustomWords() }
        verify { bar.showTemporaryMessage("removed:zebrafish", any(), clearAfter = true) }
        verify(exactly = 0) { ic.commitText(any(), any()) }
        verify(exactly = 0) { ic.deleteSurroundingText(any(), any()) }
    }

    @Test
    fun anAddThatInsertedNothingIsNotUndoable() {
        // The user already had the word (another casing check passed the prompt, or another
        // writer stored it meanwhile): an undo would delete THEIR word.
        every { dictionary.addUserWordOutcome("zebrafish") } returns DictionaryManager.UserWordAdd.NOT_NEW

        handler().tap(Suggestion.AddToDictionary("zebrafish").wire)

        verify(exactly = 0) { bar.showUndoableMessage(any(), any(), any()) }
        verify(exactly = 1) { bar.showTemporaryMessage("added:zebrafish", any(), clearAfter = true) }
        verify(exactly = 0) { dictionary.removeUserWord(any()) }
    }

    @Test
    fun anUndoAfterTheLanguageChangedDoesNothing() {
        handler().tap(Suggestion.AddToDictionary("zebrafish").wire)
        every { dictionary.getCurrentLanguage() } returns "de"

        undo.captured.invoke()

        verify(exactly = 0) { dictionary.removeUserWord(any()) }
    }

    // ------------------------------------------------------------- "+word" chip

    @Test
    fun undoingAnExactAddRemovesTheWordButLeavesTheText() {
        every { contextTracker.getCurrentWord() } returns "kotl"
        handler().tap(Suggestion.ExactAdd("kotlin").wire)
        verify(exactly = 1) { ic.commitText("kotlin ", 1) }
        assertThat(shownMessage.captured).isEqualTo("added:kotlin")

        undo.captured.invoke()

        verify(exactly = 1) { dictionary.removeUserWord("kotlin") }
        // The committed word stays — only the dictionary entry is taken back.
        verify(exactly = 1) { ic.commitText(any(), any()) }
        verify(exactly = 1) { ic.deleteSurroundingText(any(), any()) }
    }

    // ------------------------------------------------------------- autocorrect undo

    /**
     * Learning-toggle audit G2 (maintainer decision 2026-11-29): tapping the original word to undo
     * an autocorrect restores it and OFFERS the add; it never adds by itself. The tap was an undo,
     * not a "save this word" — a surname undone in a private tab became a permanent dictionary
     * entry offered in every app and carried by every backup.
     */
    @Test
    fun theAutocorrectUndoOffersTheAddInsteadOfAddingIt() {
        every { contextTracker.getLastCommitSource() } returns PredictionSource.AUTOCORRECT
        every { contextTracker.getLastAutocorrectOriginalWord() } returns "teh"
        every { contextTracker.getLastAutoInsertedWord() } returns "the"
        editorShows("the ") // the undo acts only where the correction still stands

        handler().tap("teh")

        verify(exactly = 1) { ic.commitText("teh ", 1) }
        verify(exactly = 0) { dictionary.addUserWordOutcome(any()) }
        verify(exactly = 0) { dictionary.addUserWordOutcome(any(), any()) }
        verify(exactly = 0) { bar.showUndoableMessage(any(), any(), any()) }
        verify(exactly = 1) {
            bar.setSuggestionsWithScores(listOf(Suggestion.AddToDictionary("teh").wire), listOf(0), any(), any(), any())
        }
    }

    @Test
    fun theAutocorrectUndoAddIsUndoableToo() {
        every { contextTracker.getLastCommitSource() } returns PredictionSource.AUTOCORRECT
        every { contextTracker.getLastAutocorrectOriginalWord() } returns "teh"
        every { contextTracker.getLastAutoInsertedWord() } returns "the"
        editorShows("the ") // the undo acts only where the correction still stands

        val handler = handler()
        handler.tap("teh")
        verify(exactly = 0) { dictionary.addUserWordOutcome(any()) }
        // The add happens only on the offered prompt's tap.
        handler.tap(Suggestion.AddToDictionary("teh").wire)
        verify(exactly = 1) { dictionary.addUserWordOutcome("teh") }
        assertThat(shownMessage.captured).isEqualTo("added:teh")

        undo.captured.invoke()
        verify(exactly = 1) { dictionary.removeUserWord("teh") }
    }

    // ------------------------------------------- casing of the stored word (2026-11-25)
    //
    // Device report (Saga, Note10+, Pixel; release r16): a word typed at a field or sentence start
    // and then added was stored as `Grüezi` / `Parcero` because its capital came from
    // auto-capitalisation, and every later swipe or tap wrote it capitalised mid-sentence. Rule
    // ([UserWordCasing]): a word whose only capital is its first letter, sitting where
    // auto-capitalisation capitalises, is stored in lowercase; anywhere else the user's capital
    // is kept. The editor text before the cursor is the evidence, read after the word is in it.

    /** An ordinary sentence-capitalising field with auto-capitalisation on. */
    private fun capField(flags: Int = android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES): EditorInfo =
        field().apply { inputType = android.text.InputType.TYPE_CLASS_TEXT or flags }

    private fun SuggestionHandler.tapIn(wire: String, info: EditorInfo) =
        onSuggestionSelected(wire, ic, info, resources)

    private fun editorShows(textBeforeCursor: String) {
        every { ic.getTextBeforeCursor(any(), any()) } returns textBeforeCursor
    }

    @Test
    fun aFieldStartWordAddedFromThePromptIsStoredLowercase() {
        config.autocapitalisation = true
        editorShows("Grüezi ")

        handler().tapIn(Suggestion.AddToDictionary("Grüezi").wire, capField())

        verify(exactly = 1) { dictionary.addUserWordOutcome("grüezi") }
        verify(exactly = 0) { dictionary.addUserWordOutcome("Grüezi") }
        // The confirmation names what was stored, and its undo removes exactly that.
        assertThat(shownMessage.captured).isEqualTo("added:grüezi")
        undo.captured.invoke()
        verify(exactly = 1) { dictionary.removeUserWord("grüezi") }
    }

    @Test
    fun aWordAfterASentenceEndIsStoredLowercase() {
        config.autocapitalisation = true
        editorShows("Wir sind da. Grüezi ")

        handler().tapIn(Suggestion.AddToDictionary("Grüezi").wire, capField())

        verify(exactly = 1) { dictionary.addUserWordOutcome("grüezi") }
    }

    @Test
    fun aWordCapitalisedMidSentenceKeepsItsCapital() {
        // The user's own Shift (a name, a German noun): auto-capitalisation did not act there.
        config.autocapitalisation = true
        editorShows("und dann sagte er Grüezi ")

        handler().tapIn(Suggestion.AddToDictionary("Grüezi").wire, capField())

        verify(exactly = 1) { dictionary.addUserWordOutcome("Grüezi") }
        assertThat(shownMessage.captured).isEqualTo("added:Grüezi")
    }

    @Test
    fun withAutoCapitalisationOffTheCapitalIsTheUsers() {
        config.autocapitalisation = false
        editorShows("Grüezi ")

        handler().tapIn(Suggestion.AddToDictionary("Grüezi").wire, capField())

        verify(exactly = 1) { dictionary.addUserWordOutcome("Grüezi") }
    }

    @Test
    fun aFieldThatAsksForNoCapitalsKeepsTheUsersCapital() {
        config.autocapitalisation = true
        editorShows("Grüezi ")

        handler().tapIn(Suggestion.AddToDictionary("Grüezi").wire, capField(flags = 0))

        verify(exactly = 1) { dictionary.addUserWordOutcome("Grüezi") }
    }

    /**
     * A CAP_WORDS-only field is a name field: the word keeps the capital it was typed with
     * (Fable audit 2026-11-26; before, any position in it was folded and `Muster` was stored
     * lowercase).
     */
    @Test
    fun aWordsCapitalisingFieldKeepsTheNameAsTyped() {
        config.autocapitalisation = true
        editorShows("Hans Muster ")

        handler().tapIn(
            Suggestion.AddToDictionary("Muster").wire,
            capField(flags = android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        )

        verify(exactly = 1) { dictionary.addUserWordOutcome("Muster") }
    }

    /**
     * Fable review 2026-11-26: a person-name field keeps the name as typed whatever caps flags it
     * declares. A name field that also asks for CAP_SENTENCES (some contact forms set both)
     * folded `Kowalski` at its start to `kowalski`.
     */
    @Test
    fun aPersonNameFieldKeepsTheNameAsTyped() {
        config.autocapitalisation = true
        editorShows("Kowalski ")
        val handler = handler()
        val name = android.text.InputType.TYPE_TEXT_VARIATION_PERSON_NAME

        handler.tapIn(Suggestion.AddToDictionary("Kowalski").wire,
            capField(flags = name or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES))
        handler.tapIn(Suggestion.AddToDictionary("Kowalski").wire,
            capField(flags = name or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS))

        verify(exactly = 2) { dictionary.addUserWordOutcome("Kowalski") }
        verify(exactly = 0) { dictionary.addUserWordOutcome("kowalski") }
    }

    @Test
    fun internalCapitalsAndAllCapsAreKeptAtASentenceStart() {
        config.autocapitalisation = true
        val handler = handler()

        editorShows("McDonald ")
        handler.tapIn(Suggestion.AddToDictionary("McDonald").wire, capField())
        editorShows("NASA ")
        handler.tapIn(Suggestion.AddToDictionary("NASA").wire, capField())

        verify(exactly = 1) { dictionary.addUserWordOutcome("McDonald") }
        verify(exactly = 1) { dictionary.addUserWordOutcome("NASA") }
    }

    @Test
    fun theAutocorrectUndoAddStoresASentenceStartWordLowercase() {
        // `parcero` typed at a field start, auto-capitalised to `Parcero`, autocorrected to
        // `Parcel`; tapping the original restores `Parcero` in the field and adds `parcero`.
        config.autocapitalisation = true
        every { contextTracker.getLastCommitSource() } returns PredictionSource.AUTOCORRECT
        every { contextTracker.getLastAutocorrectOriginalWord() } returns "Parcero"
        every { contextTracker.getLastAutoInsertedWord() } returns "Parcel"
        editorShows("Parcel ")

        val handler = handler()
        handler.tapIn("Parcero", capField())
        editorShows("Parcero ")
        verify(exactly = 1) { ic.commitText("Parcero ", 1) }
        verify(exactly = 0) { dictionary.addUserWordOutcome(any()) }
        handler.tapIn(Suggestion.AddToDictionary("Parcero").wire, capField())

        verify(exactly = 1) { dictionary.addUserWordOutcome("parcero") }
        assertThat(shownMessage.captured).isEqualTo("added:parcero")
        undo.captured.invoke()
        verify(exactly = 1) { dictionary.removeUserWord("parcero") }
    }

    @Test
    fun theExactAddChipStoresASentenceStartWordLowercase() {
        config.autocapitalisation = true
        every { contextTracker.getCurrentWord() } returns "Kotl"
        editorShows("Kotlin ")

        handler().tapIn(Suggestion.ExactAdd("Kotlin").wire, capField())

        // The field keeps the capital the user saw; only the stored form is folded.
        verify(exactly = 1) { ic.commitText("Kotlin ", 1) }
        verify(exactly = 1) { dictionary.addUserWordOutcome("kotlin") }
    }

    @Test
    fun aWordTheEditorDoesNotShowIsStoredAsGiven() {
        // No evidence of where the word sits (the read failed or the text moved on): keep it.
        config.autocapitalisation = true
        editorShows("something else entirely ")

        handler().tapIn(Suggestion.AddToDictionary("Grüezi").wire, capField())

        verify(exactly = 1) { dictionary.addUserWordOutcome("Grüezi") }
    }

    @Test
    fun theSentenceStartTestFollowsTheEditorsCapsModeRules() {
        val s = UserWordCasing.AutoCapMode.SENTENCES
        assertThat(UserWordCasing.autoCapitalisesAfter("", s)).isTrue()
        assertThat(UserWordCasing.autoCapitalisesAfter("Hallo\n", s)).isTrue()
        assertThat(UserWordCasing.autoCapitalisesAfter("Really? ", s)).isTrue()
        assertThat(UserWordCasing.autoCapitalisesAfter("He said. \"", s)).isTrue()
        assertThat(UserWordCasing.autoCapitalisesAfter("(done.) ", s)).isTrue()
        // A dotted abbreviation does not end a sentence; nor does a period with no space after it.
        assertThat(UserWordCasing.autoCapitalisesAfter("see e.g. ", s)).isFalse()
        assertThat(UserWordCasing.autoCapitalisesAfter("end.", s)).isFalse()
        assertThat(UserWordCasing.autoCapitalisesAfter("und ", s)).isFalse()
        assertThat(UserWordCasing.autoCapitalisesAfter("", UserWordCasing.AutoCapMode.NONE)).isFalse()
    }

    @Test
    fun theStoredFormNeedsTheWordStandingAloneAndAKnownStart() {
        val s = UserWordCasing.AutoCapMode.SENTENCES
        val de = java.util.Locale.GERMAN
        // Only a whole-word match counts; a longer word containing it is no evidence.
        assertThat(UserWordCasing.storageForm("Grüezi", "Grüezimann ", s, false, de)).isEqualTo("Grüezi")
        // The read window cut the text before the word: its context is unknown.
        assertThat(UserWordCasing.storageForm("Grüezi", "Grüezi ", s, true, de)).isEqualTo("Grüezi")
        assertThat(UserWordCasing.storageForm("Grüezi", null, s, false, de)).isEqualTo("Grüezi")
        // Single letters and digits after the capital are not the auto-capital shape.
        assertThat(UserWordCasing.hasAutoCapitalShape("I")).isFalse()
        assertThat(UserWordCasing.hasAutoCapitalShape("A1")).isFalse()
        assertThat(UserWordCasing.hasAutoCapitalShape("iPhone")).isFalse()
        assertThat(UserWordCasing.hasAutoCapitalShape("Ärger")).isTrue()
        // The dictionary language's case mapping: Turkish dotted İ lowercases to a plain i.
        assertThat(
            UserWordCasing.storageForm("İstanbullu", "İstanbullu ", s, false, java.util.Locale.forLanguageTag("tr"))
        ).isEqualTo("istanbullu")
    }

    /**
     * Fable audit 2026-11-26: a CAP_WORDS-only field is a name field by convention (contact and
     * address forms), and there every capital is meant: auto-capitalisation capitalised it only
     * because the user would have typed it anyway. Folding `Kowalski` there stored a surname
     * lowercase. A sentence field keeps the sentence-start rule.
     */
    @Test
    fun aCapWordsFieldKeepsTheWordAsTypedAndASentenceFieldStillFolds() {
        val en = java.util.Locale.ENGLISH
        // A CAP_WORDS-only field declares no sentence caps: nothing to fold (2026-11-26: the old
        // WORDS mode meant exactly this, NONE).
        val words = UserWordCasing.AutoCapMode.of(autocapEnabled = true, capSentences = false, personName = false)
        assertThat(words).isEqualTo(UserWordCasing.AutoCapMode.NONE)
        assertThat(UserWordCasing.storageForm("Kowalski", "Kowalski ", words, false, en))
            .isEqualTo("Kowalski")
        assertThat(UserWordCasing.storageForm("Kowalski", "Anna Kowalski ", words, false, en))
            .isEqualTo("Kowalski")
        // A person-name field keeps its capitals even when it also asks for sentence caps.
        assertThat(UserWordCasing.AutoCapMode.of(autocapEnabled = true, capSentences = true, personName = true))
            .isEqualTo(UserWordCasing.AutoCapMode.NONE)
        assertThat(UserWordCasing.AutoCapMode.of(autocapEnabled = true, capSentences = true, personName = false))
            .isEqualTo(UserWordCasing.AutoCapMode.SENTENCES)
        assertThat(UserWordCasing.storageForm("Parcero", "Parcero ", UserWordCasing.AutoCapMode.SENTENCES, false, en))
            .isEqualTo("parcero")
    }

    // ------------------------------------------------------------- dismissal

    @Test
    fun typingALetterDismissesTheConfirmation() {
        handler().handleRegularTyping("a", ic, field())
        verify(exactly = 1) { bar.dismissMessageOnInput() }
    }

    @Test
    fun typingASpaceOrPunctuationDismissesTheConfirmation() {
        val handler = handler()
        handler.handleRegularTyping(" ", ic, field())
        handler.handleRegularTyping(".", ic, field())
        verify(exactly = 2) { bar.dismissMessageOnInput() }
    }

    // ------------------------------------------- multi-language list (2026-11-26)
    //
    // Pixel, English + Spanish with Auto-Detect: `parcero` added from the bar while typing Spanish
    // went to CUSTOM [EN]. Rule (maintainer decision via orchestrator, 2026-11-26): when
    // Auto-Detect has actually switched the next-word language to the secondary at the time of
    // the add, the word goes to the secondary's list; otherwise to the primary's.

    @Test
    fun aBarAddWhileAutoDetectHasSwitchedToTheSecondaryGoesToItsList() {
        every { predictor.autoDetectedSecondaryLanguage() } returns "es"
        every { dictionary.addUserWordOutcome("parcero", "es") } returns DictionaryManager.UserWordAdd.ADDED

        handler().tap(Suggestion.AddToDictionary("parcero").wire)

        verify(exactly = 1) { dictionary.addUserWordOutcome("parcero", "es") }
        verify(exactly = 0) { dictionary.addUserWordOutcome("parcero") }
        // The undo takes it out of the list it went to, even once detection has switched back.
        every { predictor.autoDetectedSecondaryLanguage() } returns null
        undo.captured.invoke()
        verify(exactly = 1) { dictionary.removeUserWord("parcero", "es") }
        verify(exactly = 0) { dictionary.removeUserWord("parcero") }
    }

    /** Fable finding 6: the autocorrect-undo add and the "+word" chip follow the same rule. */
    @Test
    fun theAutocorrectUndoAddGoesToTheDetectedSecondaryList() {
        every { predictor.autoDetectedSecondaryLanguage() } returns "es"
        every { dictionary.addUserWordOutcome("parce", "es") } returns DictionaryManager.UserWordAdd.ADDED
        every { contextTracker.getLastCommitSource() } returns PredictionSource.AUTOCORRECT
        every { contextTracker.getLastAutocorrectOriginalWord() } returns "parce"
        every { contextTracker.getLastAutoInsertedWord() } returns "parte"
        editorShows("parte ")

        val handler = handler()
        handler.tap("parce")
        verify(exactly = 0) { dictionary.addUserWordOutcome(any(), any()) }
        handler.tap(Suggestion.AddToDictionary("parce").wire)

        verify(exactly = 1) { dictionary.addUserWordOutcome("parce", "es") }
        verify(exactly = 0) { dictionary.addUserWordOutcome("parce") }
        undo.captured.invoke()
        verify(exactly = 1) { dictionary.removeUserWord("parce", "es") }
    }

    @Test
    fun theExactAddChipGoesToTheDetectedSecondaryList() {
        every { predictor.autoDetectedSecondaryLanguage() } returns "es"
        every { dictionary.addUserWordOutcome("parcero", "es") } returns DictionaryManager.UserWordAdd.ADDED
        every { contextTracker.getCurrentWord() } returns "parc"

        handler().tap(Suggestion.ExactAdd("parcero").wire)

        verify(exactly = 1) { dictionary.addUserWordOutcome("parcero", "es") }
        verify(exactly = 0) { dictionary.addUserWordOutcome("parcero") }
        undo.captured.invoke()
        verify(exactly = 1) { dictionary.removeUserWord("parcero", "es") }
    }

    @Test
    fun withoutADetectedSwitchABarAddGoesToThePrimaryList() {
        every { predictor.autoDetectedSecondaryLanguage() } returns null

        handler().tap(Suggestion.AddToDictionary("parcero").wire)

        verify(exactly = 1) { dictionary.addUserWordOutcome("parcero") }
        verify(exactly = 0) { dictionary.addUserWordOutcome(any(), any()) }
    }

    /** The real store: a language-addressed add writes that list only, and leaves the active set. */
    @Test
    fun aLanguageAddressedAddWritesOnlyThatLanguagesList() {
        val saved = mutableMapOf<String, String?>()
        val prefs = mockk<android.content.SharedPreferences>(relaxed = true)
        val editor = mockk<android.content.SharedPreferences.Editor>(relaxed = true)
        every { prefs.edit() } returns editor
        every { editor.putString(any(), any()) } answers { saved[firstArg()] = secondArg(); editor }
        every { prefs.getString(any(), any()) } answers { saved[firstArg()] ?: secondArg() }
        val manager = objenesis.newInstance(DictionaryManager::class.java)
        manager.setField("prefs", prefs)
        manager.setField("gson", com.google.gson.Gson())
        manager.setField("userWords", mutableSetOf<String>())
        manager.setField("currentLanguage", "en")

        assertThat(manager.addUserWord("parcero", "es")).isTrue()
        assertThat(manager.addUserWord("parcero", "es")).isFalse()

        assertThat(saved[LanguagePreferenceKeys.customWordsKey("es")]).contains("parcero")
        assertThat(saved).doesNotContainKey(LanguagePreferenceKeys.customWordsKey("en"))
        assertThat(manager.isUserWord("parcero")).isFalse()
        assertThat(manager.isUserWord("parcero", "es")).isTrue()

        manager.removeUserWord("parcero", "es")
        assertThat(manager.isUserWord("parcero", "es")).isFalse()
    }

    @Test
    fun backspaceDismissesTheConfirmation() {
        handler().handleBackspace()
        verify(exactly = 1) { bar.dismissMessageOnInput() }
    }

    @Test
    fun anotherSuggestionTapDismissesTheConfirmation() {
        runCatching { handler().tap("hello") }
        verify(atLeast = 1) { bar.dismissUndoableMessage() }
    }

    // ------------------------------------------------------------------ reflection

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
        throw AssertionError("field '$name' not found on ${javaClass.simpleName}")
    }

    // ------------------------------- refused add (pre-tag audit 2026-11-28 follow-up)
    //
    // DictionaryManager refuses an add into an unparsable stored list (it would have overwritten
    // it). The bar said "Added …" for that refusal; it now says the add failed, with no undo.

    @Test
    fun aRefusedBarAddSaysItFailedAndOffersNoUndo() {
        every { dictionary.addUserWordOutcome("zebrafish") } returns DictionaryManager.UserWordAdd.REFUSED_UNREADABLE_LIST

        handler().tap(Suggestion.AddToDictionary("zebrafish").wire)

        verify(exactly = 0) { bar.showUndoableMessage(any(), any(), any()) }
        verify(exactly = 1) { bar.showTemporaryMessage("failed:zebrafish", any(), clearAfter = true) }
    }

    @Test
    fun aRefusedExactAddSaysItFailed() {
        every { contextTracker.getCurrentWord() } returns "kotl"
        every { dictionary.addUserWordOutcome("kotlin") } returns DictionaryManager.UserWordAdd.REFUSED_UNREADABLE_LIST

        handler().tap(Suggestion.ExactAdd("kotlin").wire)

        verify(exactly = 0) { bar.showUndoableMessage(any(), any(), any()) }
        verify(exactly = 1) { bar.showTemporaryMessage("failed:kotlin", any(), clearAfter = true) }
    }

    @Test
    fun aRefusedAddIntoTheDetectedSecondaryListSaysItFailed() {
        every { predictor.autoDetectedSecondaryLanguage() } returns "es"
        every { dictionary.addUserWordOutcome("parcero", "es") } returns
            DictionaryManager.UserWordAdd.REFUSED_UNREADABLE_LIST

        handler().tap(Suggestion.AddToDictionary("parcero").wire)

        verify(exactly = 0) { bar.showUndoableMessage(any(), any(), any()) }
        verify(exactly = 1) { bar.showTemporaryMessage("failed:parcero", any(), clearAfter = true) }
    }
}
