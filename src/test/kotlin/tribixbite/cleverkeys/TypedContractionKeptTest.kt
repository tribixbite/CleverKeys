package tribixbite.cleverkeys

import android.content.Context
import android.content.res.AssetManager
import android.os.Handler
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
import org.junit.After
import org.junit.AfterClass
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.autocorrect.AutocorrectMemo
import tribixbite.cleverkeys.autocorrect.SecondaryBypassEval
import tribixbite.cleverkeys.langpack.LanguagePackManager
import java.io.File
import java.io.FileInputStream

/**
 * r37 (Note10+, release 2ccf4fd8d, en primary + fr secondary): a French elision typed in full was
 * autocorrected away at the space: `so c'est ` → `So cest `, `j'ai` → `jai`, `qu'il` → `quill`, and
 * the autocorrect undo then offered "Add 'C'est' to dictionary?" (logcat
 * `build/nov30-r37-note10/logcat-r6-cest.txt`: `Secondary dictionary: 0 matches for 'c'est'`,
 * `AUTO-CORRECT (channel): 'c'est' → 'cest'`, `EXACT ADD: Added 'c'est'`).
 *
 * Every dictionary stores an elision apostrophe-free (`cest`); the English list held `cest` (until
 * 2026-12-01, ForeignLeakDriftTest) and holds `jai` too (contraction_collisions_fr.json), so with English active the typing path demotes them
 * from REPLACE to PAIRED and the autocorrect sweep finds the English entry `cest`. With French as
 * the primary the sweep's alias re-route turned `cest` back into `c'est`; the secondary has no
 * alias map, so the apostrophe-free key was committed.
 *
 * Mock tier. REAL: the handler's typing/space/bar bodies (Objenesis), the tracker, the shared
 * resolver/planner/memo, [ContractionManager.loadTypingMappings] over the shipped contraction
 * files, and [WordPredictor.autoCorrect] / [WordPredictor.isInDictionary] over the shipped
 * dictionaries with the production contraction-key rules (primary aliases into the map, secondary
 * keys through [WordPredictor.addSecondaryContractionKey]). The bar's prefix ranking is scripted as
 * the device logged it: nothing for the apostrophe form, the apostrophe-free key first for its key.
 */
class TypedContractionKeptTest {

    companion object {
        private lateinit var enFr: WordPredictor
        private lateinit var frOnly: WordPredictor
        private lateinit var frEn: WordPredictor
        private lateinit var enIt: WordPredictor
        private lateinit var enDe: WordPredictor
        private lateinit var enEs: WordPredictor
        private lateinit var enOnly: WordPredictor

        /** A predictor as PredictionCoordinator loads it ([MultilingualTypingFixture.predictor]). */
        private fun predictor(primary: String, secondary: String?): WordPredictor =
            MultilingualTypingFixture.predictor(primary, secondary)

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            SecondaryBypassEval.setUpClass()
            enFr = predictor("en", "fr")
            frEn = predictor("fr", "en")
            frOnly = predictor("fr", null)
            enIt = predictor("en", "it")
            enDe = predictor("en", "de")
            enEs = predictor("en", "es")
            enOnly = predictor("en", null)
        }

        @JvmStatic
        @AfterClass
        fun tearDownClass() = SecondaryBypassEval.tearDownClass()
    }

    private val objenesis = ObjenesisStd()
    private lateinit var config: Config
    private lateinit var handler: SuggestionHandler
    private lateinit var ic: InputConnection
    private lateinit var tracker: PredictionContextTracker
    private val editor = StringBuilder()
    private var caret = 0

    /** The caret the editor last reported (onUpdateSelection's old position). */
    private var reportedCaret = 0
    private val pendingTasks = ArrayList<Runnable>()

    /** Each bar post: words and the highlighted index. */
    private val posts = ArrayList<Pair<List<String>, Int?>>()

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
        mockkStatic(android.os.Trace::class)
        every { android.os.Trace.beginSection(any()) } returns Unit
        every { android.os.Trace.endSection() } returns Unit

        mockkObject(Config.Companion)
        config = mockk(relaxed = true)
        config.word_prediction_enabled = true
        config.autocorrect_enabled = true
        config.autocapitalize_i_words = true
        config.show_exact_typed_word = true
        config.next_word_prediction_enabled = false
        config.on_device_learning_enabled = false
        config.custom_terminal_packages = emptySet()
        every { Config.globalConfig() } returns config
        every { Config.globalConfigOrNull() } returns config
    }

    @After
    fun teardown() = unmockkAll()

    // ------------------------------------------------------------------ fixtures

    /** The handler over [real]'s autocorrect and dictionary, and a real typing ContractionManager. */
    private fun lab(real: WordPredictor, primary: String, secondary: String?) {
        config.primary_language = primary

        val assets = mockk<AssetManager>()
        every { assets.open(any()) } answers { FileInputStream(File("src/main/assets", firstArg<String>())) }
        val context = mockk<Context>(relaxed = true)
        every { context.assets } returns assets
        every { context.applicationContext } returns context
        val packs = mockk<LanguagePackManager>(relaxed = true)
        every { packs.getContractionsPath(any()) } returns null
        mockkObject(LanguagePackManager.Companion)
        every { LanguagePackManager.getInstance(any()) } returns packs
        val contractions = ContractionManager(context)
        contractions.loadTypingMappings(primary, secondary)
        // As KeyboardComponentGraph wires them (audit A.1): one contraction authority.
        real.setContractionDemotions(contractions)

        // The bar's prefix ranking as the device logged it; autocorrect and the dictionary are real.
        val predictor = mockk<WordPredictor>(relaxed = true)
        every { predictor.predictWordsWithContext(any(), any()) } answers {
            val w = firstArg<String>().lowercase()
            if ('\'' in w) WordPredictor.PredictionResult(emptyList(), emptyList())
            else WordPredictor.PredictionResult(listOf(w, "destroy"), listOf(90, 10))
        }
        every { predictor.autoCorrect(any()) } answers { real.autoCorrect(firstArg<String>()) }
        every { predictor.isInDictionary(any()) } answers { real.isInDictionary(firstArg<String>()) }
        every { predictor.isInDictionary(any(), any()) } answers { real.isInDictionary(firstArg<String>()) }
        every { predictor.isInCombinedDictionary(any()) } answers { real.isInCombinedDictionary(firstArg<String>()) }
        every { predictor.isKnownElision(any()) } answers { real.isKnownElision(firstArg<String>()) }
        // The active languages gate the I-word capital and are part of the memo key (2026-12-02).
        every { predictor.correctionLanguages() } answers { real.correctionLanguages() }
        every { predictor.isWordDisabled(any()) } returns false
        every { predictor.applyUserWordCaseToList(any()) } answers { firstArg() }
        val coordinator = mockk<PredictionCoordinator>(relaxed = true)
        every { coordinator.getWordPredictor() } returns predictor
        // The active language, as the possessive gates read it (English `'s` only).
        val dictionaries = mockk<DictionaryManager>(relaxed = true)
        every { dictionaries.getCurrentLanguage() } returns primary
        every { coordinator.getDictionaryManager() } returns dictionaries

        val bar = mockk<SuggestionBar>(relaxed = true)
        every { bar.getMetaForSuggestion(any()) } returns null
        every { bar.setSuggestionsWithScores(any(), any(), any(), any(), any()) } answers {
            posts.add(firstArg<List<String>>().toList() to arg<Int?>(3))
        }

        // A caret-tracking editor (as CursorSyncManualMoveTest): the device's cursor sync re-reads
        // `c'est` as one word after the apostrophe (logcat `synchronizeWithCursor: prefix='c'est'`).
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
            val t = firstArg<CharSequence>().toString()
            editor.insert(caret, t)
            caret += t.length
            true
        }
        every { ic.deleteSurroundingText(any(), any()) } answers {
            val before = firstArg<Int>()
            editor.delete(caret - before, caret)
            caret -= before
            true
        }
        every { ic.getCursorCapsMode(any()) } returns 0

        pendingTasks.clear()
        posts.clear()
        val tasks = mockk<PredictionTaskRunner>(relaxed = true)
        every { tasks.cancelAndSubmit(any()) } answers { pendingTasks.add(firstArg()) }
        val main = mockk<Handler>(relaxed = true)
        every { main.post(any()) } answers { firstArg<Runnable>().run(); true }

        tracker = PredictionContextTracker()
        handler = objenesis.newInstance(SuggestionHandler::class.java)
        handler.setField("contextTracker", tracker)
        handler.setField("predictionCoordinator", coordinator)
        handler.setField("suggestionBar", bar)
        handler.setField("config", config)
        handler.setField("contractionManager", contractions)
        handler.setField("keyeventhandler", mockk<KeyEventHandler>(relaxed = true))
        handler.setField("predictionTasks", tasks)
        handler.setField("mainHandler", main)
        handler.setField("fieldAllowsPersonalizedLearning", true)
        handler.setField("autocorrectMemo", AutocorrectMemo())
        handler.setField("context", mockk<Context>(relaxed = true))
    }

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
     * CleverKeysService.onUpdateSelection for the caret now: the owned-callback gate, then for an
     * unowned update that moved the caret InputCoordinator.onCursorMoved's sync.
     */
    private fun selectionUpdate(info: EditorInfo) {
        val old = reportedCaret
        val new = caret
        reportedCaret = new
        handler.onEditorSelectionChanged(new, new) {
            if (old != new) {
                tracker.onCursorPositionChanged(new)
                tracker.synchronizeWithCursor(ic, "en", info)
                if (tracker.getCurrentWord().isNotEmpty()) handler.handleCursorSyncPrediction(ic, info)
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

    /**
     * Types [word] into an empty field, presses space; returns the editor text, the bar post
     * just before the space and every bar post after it.
     */
    private fun typeThenSpace(word: String): Triple<String, Pair<List<String>, Int?>?, List<List<String>>> {
        editor.setLength(0)
        caret = 0
        reportedCaret = 0
        posts.clear()
        tracker = PredictionContextTracker()
        handler.setField("contextTracker", tracker)
        handler.setField("pendingTypedWord", null)
        handler.setField("pendingJoinerStem", null)
        val info = field()
        type(word, info)
        val post = posts.lastOrNull()
        val before = posts.size
        type(" ", info)
        return Triple(editor.toString(), post, posts.drop(before).map { it.first })
    }

    private fun assertKept(setup: String, word: String) {
        val (text, post, afterSpace) = typeThenSpace(word)
        assertWithMessage("$setup: `$word` + space").that(text).isEqualTo("$word ")
        val words = post?.first.orEmpty()
        assertWithMessage("$setup: `$word` gets no add-to-dictionary chip (bar $words)")
            .that(words.any { Suggestion.parse(it) is Suggestion.ExactAdd }).isFalse()
        val highlighted = post?.second?.let { words[it] }
        assertWithMessage("$setup: the bar highlights what space commits for `$word` (bar $words)")
            .that(highlighted).isEqualTo(word)
        assertWithMessage("$setup: no add-to-dictionary prompt after `$word ` (bar $afterSpace)")
            .that(afterSpace.flatten().any { Suggestion.parse(it) is Suggestion.AddToDictionary }).isFalse()
    }

    // ------------------------------------------------------------------ the reported cases

    @Test
    fun aFrenchElisionTypedInFullIsKeptWithFrenchAsTheSecondary() {
        lab(enFr, "en", "fr")
        for (w in listOf("c'est", "j'ai", "qu'il", "l'homme", "aujourd'hui", "C'est")) assertKept("en+fr", w)
        assertKept("en+fr (English contraction)", "don't")
    }

    @Test
    fun aFrenchElisionTypedInFullIsKeptWithFrenchAsThePrimary() {
        lab(frOnly, "fr", null)
        for (w in listOf("c'est", "j'ai", "qu'il", "l'homme")) assertKept("fr", w)
        lab(frEn, "fr", "en")
        for (w in listOf("c'est", "j'ai", "qu'il", "l'homme")) assertKept("fr+en", w)
        assertKept("fr+en (English contraction)", "don't")
    }

    @Test
    fun otherSecondaryLanguagesContractionsTypedInFullAreKept() {
        lab(enIt, "en", "it")
        for (w in listOf("l'acqua", "dell'acqua")) assertKept("en+it", w)
        lab(enDe, "en", "de")
        for (w in listOf("geht's", "gibt's")) assertKept("en+de", w)
        // Spanish ships no contraction file (empty on purpose): an English contraction still is one.
        lab(enEs, "en", "es")
        assertKept("en+es", "don't")
    }

    /**
     * Audit A.4 / D5 (2026-11-30): an elision outside the shipped tables is a word too when its
     * clitic is in the language's closed set and the rest is a word of that language (`qu'à`: the
     * pairs file holds `qu'a` only; `l'œil`: the table spells `l'oeil`), typographic `’` included.
     */
    @Test
    fun elisionsOutsideTheTablesAreKept() {
        lab(enFr, "en", "fr")
        for (w in listOf("qu'à", "l'œil", "l’œil", "s'y", "n'y")) assertKept("en+fr", w)
        lab(frOnly, "fr", null)
        for (w in listOf("qu'à", "l'œil")) assertKept("fr", w)
    }

    /** Audit A.4 / D4: the accent left out of an elision is put back at the space, not prompted for. */
    @Test
    fun anUnaccentedElisionIsCorrectedAtTheSpace() {
        lab(enFr, "en", "fr")
        assertWithMessage("en+fr: l'ecole + space").that(typeThenSpace("l'ecole").first).isEqualTo("l'école ")
    }

    /** Typos are still corrected: the rule is the shipped contraction forms, nothing looser. */
    @Test
    fun typosAreStillCorrected() {
        lab(enFr, "en", "fr")
        assertWithMessage("en+fr: teh").that(typeThenSpace("teh").first).isEqualTo("the ")
    }

    // ------------------------------------------------------------------ a language that is not active

    /**
     * [word] + space leaves [word] in the editor, and the bar never highlighted another word for
     * it (the highlight is what space commits). An unknown word may get the add chip and prompt.
     */
    private fun assertLeftAsTyped(setup: String, word: String) {
        val (text, post, _) = typeThenSpace(word)
        assertWithMessage("$setup: `$word` + space").that(text).isEqualTo("$word ")
        val words = post?.first.orEmpty()
        val highlighted = post?.second?.let { words[it] }
        assertWithMessage("$setup: the bar highlights nothing but `$word` for it (bar $words)")
            .that(highlighted == null || highlighted == word).isTrue()
    }

    /**
     * 2026-12-01 (`docs/eval/2026-12-01-foreign-leaks.md`, "a foreign contraction typed with ONE
     * language active"): a contraction of a language that is not active is in no table, so
     * autocorrect read it as a typo of an apostrophe-free list word. French only: `can't` →
     * `tant`, `don't` → `dont`, `i'm` → `ibm`. English only: `c'est` → `best`, `j'ai` → `jai`,
     * `qu'il` → `quill`, `l'homme` → `homme`. A word typed with its apostrophe is left as typed.
     */
    @Test
    fun aForeignContractionTypedWithOneLanguageActiveIsLeftAsTyped() {
        lab(frOnly, "fr", null)
        // `she's` and `geht's`: a final `'s` is no possessive in French, so the base is not
        // corrected either (they were `se's` and `gent's`).
        for (w in listOf("can't", "don't", "Can't", "that's", "she's", "geht's")) assertLeftAsTyped("fr", w)
        // The I-word capital is English's (2026-12-02, IWordCapital): with only French active the
        // English `i'm` is a foreign contraction like the others, left as typed, setting on or off.
        assertLeftAsTyped("fr", "i'm")
        config.autocapitalize_i_words = false
        assertLeftAsTyped("fr (I-word capital off)", "i'm")
        config.autocapitalize_i_words = true
        // With English active it is capitalised, as always.
        lab(frEn, "fr", "en")
        assertWithMessage("fr+en: i'm + space").that(typeThenSpace("i'm").first).isEqualTo("I'm ")

        lab(enOnly, "en", null)
        for (w in listOf("c'est", "j'ai", "qu'il", "l'homme", "C'est", "c’est", "d'accord", "qu'elle")) assertLeftAsTyped("en", w)
    }

    /** With the other language active the same words are that language's, as before. */
    @Test
    fun theSameWordsAreStillKnownWhenTheirLanguageIsActive() {
        lab(frEn, "fr", "en")
        for (w in listOf("can't", "don't")) assertKept("fr+en", w)
        lab(enFr, "en", "fr")
        for (w in listOf("c'est", "qu'il", "d'accord")) assertKept("en+fr", w)
    }

    /**
     * What a correction of an apostrophe word may still do: reach a contraction of an active
     * language (the apostrophe typed, a letter wrong) or repair a possessive's base with the
     * suffix kept. And the apostrophe-free typos and alias keys are autocorrect's as before.
     */
    @Test
    fun typosAroundAnApostropheAndPlainTyposAreStillCorrected() {
        lab(enOnly, "en", null)
        assertWithMessage("en: dom't").that(typeThenSpace("dom't").first).isEqualTo("don't ")
        assertWithMessage("en: embeer's").that(typeThenSpace("embeer's").first).isEqualTo("ember's ")
        assertWithMessage("en: dont").that(typeThenSpace("dont").first).isEqualTo("don't ")
        assertWithMessage("en: teh").that(typeThenSpace("teh").first).isEqualTo("the ")
        assertKept("en", "don't")
        lab(frOnly, "fr", null)
        assertWithMessage("fr: cest").that(typeThenSpace("cest").first).isEqualTo("c'est ")
        assertWithMessage("fr: l'ecole").that(typeThenSpace("l'ecole").first).isEqualTo("l'école ")
        // `im` without an apostrophe is an ordinary French typo since it left the French list.
        assertWithMessage("fr: im").that(typeThenSpace("im").first).isEqualTo("il ")
    }

    /**
     * 2026-12-02 (D1 follow-up): a typo of a contraction typed WITH its apostrophe reaches the
     * contraction of either active language. Before, with English and French both active,
     * `dom't` and `c'esst` stayed as typed: the sweep's winner was the apostrophe-free key
     * (`dont`, a French word, so the typing mappings demote the English alias; `cest`, a key of
     * the secondary only), and [tribixbite.cleverkeys.autocorrect.TypedApostropheGuard] refuses
     * an apostrophe-free result. The apostrophe the user typed says which reading is meant.
     */
    @Test
    fun aTypoOfEitherActiveLanguagesContractionIsCorrected() {
        lab(enFr, "en", "fr")
        assertWithMessage("en+fr: dom't").that(typeThenSpace("dom't").first).isEqualTo("don't ")
        assertWithMessage("en+fr: c'esst").that(typeThenSpace("c'esst").first).isEqualTo("c'est ")
        lab(frEn, "fr", "en")
        assertWithMessage("fr+en: dom't").that(typeThenSpace("dom't").first).isEqualTo("don't ")
        assertWithMessage("fr+en: c'esst").that(typeThenSpace("c'esst").first).isEqualTo("c'est ")
        // The apostrophe-free French word is still French with French active: no rewrite of `dont`.
        assertKept("en+fr", "dont")
        assertKept("fr+en", "dont")
    }

    /** The guard's protections stand: one active language never reaches the other's contraction. */
    @Test
    fun aTypoOfAnInactiveLanguagesContractionIsStillLeftAsTyped() {
        lab(frOnly, "fr", null)
        for (w in listOf("dom't", "i'm", "don't")) assertLeftAsTyped("fr", w)
        lab(enOnly, "en", null)
        for (w in listOf("c'esst", "c'est", "j'ai")) assertLeftAsTyped("en", w)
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
        throw AssertionError("field '$name' not found on ${javaClass.simpleName}")
    }
}
