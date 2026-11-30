package tribixbite.cleverkeys

import android.content.Context
import android.content.res.AssetManager
import android.os.Handler
import android.text.InputType
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import com.google.common.truth.Truth.assertWithMessage
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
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
 * Every dictionary stores an elision apostrophe-free (`cest`); the English list holds `cest` and
 * `jai` too (contraction_collisions_fr.json), so with English active the typing path demotes them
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
        private const val DICT = "src/main/assets/dictionaries"
        private lateinit var enFr: WordPredictor
        private lateinit var frOnly: WordPredictor
        private lateinit var frEn: WordPredictor
        private lateinit var enIt: WordPredictor
        private lateinit var enDe: WordPredictor
        private lateinit var enEs: WordPredictor

        /** The shipped `contractions_<lang>.json` (apostrophe-free key → display form), lowercased. */
        private fun aliases(language: String): Map<String, String> {
            val file = File("$DICT/contractions_$language.json")
            if (!file.isFile) return emptyMap()
            val type = object : TypeToken<Map<String, String>>() {}.type
            val raw: Map<String, String> = file.reader(Charsets.UTF_8).use { Gson().fromJson(it, type) }
            return raw.entries.associate { it.key.lowercase() to it.value.lowercase() }
        }

        /** [language]'s primary map with its contraction keys merged as loadContractionKeysIntoMaps does. */
        private fun primaryWithAliases(language: String): Triple<HashMap<String, Int>, HashMap<String, MutableSet<String>>, Map<String, String>> {
            if (language == "en") {
                val en = ShippedTapDictionary.withContractionAliases()
                return Triple(en.dictionary, en.prefixIndex, en.aliases)
            }
            val (dict, prefix) = SecondaryBypassEval.primaryDictionary(language)
            val realWordBases = ShippedTapDictionary.realWordContractionBases()
            val kept = LinkedHashMap<String, String>()
            for ((bare, apo) in aliases(language)) {
                if (bare in realWordBases) continue
                kept[bare] = apo
                dict[bare] = dict[apo] ?: dict[bare] ?: 5000
                for (len in 1..minOf(3, bare.length)) prefix.getOrPut(bare.substring(0, len)) { HashSet() }.add(bare)
            }
            return Triple(dict, prefix, kept)
        }

        /** A predictor as PredictionCoordinator loads it: [primary] with aliases, [secondary]'s index with its keys. */
        private fun predictor(primary: String, secondary: String): WordPredictor {
            val (dict, prefix, primaryAliases) = primaryWithAliases(primary)
            val p = SecondaryBypassEval.predictor(primary, dict, prefix, primaryAliases, secondary)
            val f = WordPredictor::class.java.getDeclaredField("secondaryIndex").apply { isAccessible = true }
            val index = f.get(p) as NormalizedPrefixIndex
            for (key in aliases(secondary).keys) WordPredictor.addSecondaryContractionKey(index, key)
            return p
        }

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            SecondaryBypassEval.setUpClass()
            enFr = predictor("en", "fr")
            frEn = predictor("fr", "en")
            frOnly = predictor("fr", "en").also { p ->
                WordPredictor::class.java.getDeclaredField("secondaryIndex").apply { isAccessible = true }.set(p, null)
                WordPredictor::class.java.getDeclaredField("secondaryLanguageCode").apply { isAccessible = true }.set(p, "none")
            }
            enIt = predictor("en", "it")
            enDe = predictor("en", "de")
            enEs = predictor("en", "es")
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
        every { predictor.isWordDisabled(any()) } returns false
        every { predictor.applyUserWordCaseToList(any()) } answers { firstArg() }
        val coordinator = mockk<PredictionCoordinator>(relaxed = true)
        every { coordinator.getWordPredictor() } returns predictor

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

    /** Typos are still corrected: the rule is the shipped contraction forms, nothing looser. */
    @Test
    fun typosAreStillCorrected() {
        lab(enFr, "en", "fr")
        assertWithMessage("en+fr: teh").that(typeThenSpace("teh").first).isEqualTo("the ")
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
