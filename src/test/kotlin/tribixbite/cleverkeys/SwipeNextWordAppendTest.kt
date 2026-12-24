package tribixbite.cleverkeys

import android.content.res.Resources
import android.os.Handler
import android.text.InputType
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.InputConnection
import com.google.common.truth.Truth.assertThat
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
 * Next-word candidates appended after a swipe (next-word call-site 3; test-coverage audit
 * 2026-12-09, row 14). After a swipe auto-inserts its word the bar keeps the swipe's
 * alternates (the user may still correct the swipe) and appends at most
 * [NextWordPredictor.MAX_SWIPE_APPEND] next-word candidates: none already on the bar, `i`
 * capitalized, tagged [SuggestionOrigin.NEXT_WORD] (so a tap appends instead of replacing). The
 * append is computed off the main thread and is dropped when the bar changed in the meantime.
 *
 * Mock tier. REAL: [SuggestionHandler.handleSwipePredictionResults] and its commit path,
 * [NextWordPredictor] (tier gate, candidate generation over the predictor's static seed), the
 * tracker. The editor is a StringBuilder; prediction tasks queue until [runPredictions]; the
 * main-thread post runs inline. The bar records what it is given and bumps its content generation
 * on every change, as the real bar does.
 */
class SwipeNextWordAppendTest {

    private val objenesis = ObjenesisStd()

    private lateinit var config: Config
    private lateinit var tracker: PredictionContextTracker
    private lateinit var predictor: WordPredictor
    private lateinit var bar: SuggestionBar
    private lateinit var ic: InputConnection
    private lateinit var handler: SuggestionHandler

    private val editor = StringBuilder()
    private var caret = 0
    private val pendingTasks = ArrayList<Runnable>()

    private var barWords: List<String> = emptyList()
    private var barMetas: List<SuggestionMeta> = emptyList()
    private var barGeneration = 0

    /** The shipped continuations the predictor offers after the swiped word, best first. */
    private var seed: List<StaticBigramSeed.Continuation> = emptyList()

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
        config.autocorrect_enabled = false
        config.autocapitalize_i_words = true
        config.autocapitalisation = false
        config.show_exact_typed_word = false
        config.next_word_prediction_enabled = true
        config.next_word_use_learned = false
        config.on_device_learning_enabled = false
        config.auto_space_after_suggestion = true
        config.auto_space_before_suggestion = true
        config.custom_terminal_packages = emptySet()
        config.primary_language = "en"
        every { Config.globalConfig() } returns config
        every { Config.globalConfigOrNull() } returns config

        tracker = PredictionContextTracker()

        predictor = mockk(relaxed = true)
        every { predictor.predictWordsWithContext(any(), any()) } answers {
            WordPredictor.PredictionResult(listOf(firstArg<String>()), listOf(10))
        }
        every { predictor.autoCorrect(any()) } answers { firstArg() }
        every { predictor.isInDictionary(any()) } returns true
        every { predictor.isInDictionary(any(), any()) } returns true
        every { predictor.isWordDisabled(any()) } returns false
        every { predictor.applyUserWordCaseToList(any()) } answers { firstArg() }
        every { predictor.getStaticNextWordSeed(any(), any()) } answers { seed }
        val coordinator = mockk<PredictionCoordinator>(relaxed = true)
        every { coordinator.getWordPredictor() } returns predictor

        barWords = emptyList()
        barMetas = emptyList()
        barGeneration = 0
        bar = mockk(relaxed = true)
        every { bar.getMetaForSuggestion(any()) } answers {
            barMetas.getOrNull(barWords.indexOf(firstArg<String>()))
        }
        every { bar.contentGeneration() } answers { barGeneration }
        every { bar.setSuggestionsWithScores(any(), any(), any(), any(), any()) } answers {
            show(firstArg(), thirdArg())
        }
        every { bar.setSuggestionsWithScores(any(), any(), any()) } answers { show(firstArg(), thirdArg()) }
        every { bar.clearSuggestions() } answers { show(emptyList(), null) }
        every { bar.getTopSuggestion() } answers { barWords.firstOrNull() }

        editor.setLength(0)
        caret = 0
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

    private fun show(words: List<String>?, metas: List<SuggestionMeta>?) {
        val next = words.orEmpty().toList()
        val nextMetas = metas.orEmpty().toList()
        if (next != barWords || nextMetas != barMetas) {
            barWords = next
            barMetas = nextMetas
            barGeneration++
        }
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

    private val inputCoordinator: InputCoordinator by lazy {
        mockk<InputCoordinator>(relaxed = true).also { every { it.getCurrentSwipeData() } returns null }
    }

    /** A swipe decode whose top word the handler auto-inserts; the append task is left queued. */
    private fun swipe(vararg slate: String, info: EditorInfo = field()) {
        tracker.setWasLastInputSwipe(true)
        handler.handleSwipePredictionResults(
            slate.toList(), slate.indices.map { 100 - it }, ic, info, mockk<Resources>(relaxed = true),
            false, false, inputCoordinator
        )
    }

    private fun continuations(vararg words: String) =
        words.mapIndexed { i, w -> StaticBigramSeed.Continuation(w, 1f - i * 0.1f) }

    private fun nextWordEntries() = barWords.filterIndexed { i, _ -> barMetas.getOrNull(i)?.origin == SuggestionOrigin.NEXT_WORD }

    // ------------------------------------------------------------------ the append

    @Test
    fun theSwipeAlternatesStayAndAtMostTwoNextWordCandidatesFollow() {
        seed = continuations("world", "there", "again")

        swipe("hello", "jello")
        assertWithMessage("precondition: the swipe auto-inserted its word").that(editor.toString()).isEqualTo("hello ")
        runPredictions()

        assertWithMessage("alternates first, then MAX_SWIPE_APPEND next-word candidates in seed order")
            .that(barWords).containsExactly("hello", "jello", "world", "there").inOrder()
        assertWithMessage("the appended entries are next-word entries (a tap appends after the swipe)")
            .that(nextWordEntries()).containsExactly("world", "there").inOrder()
        assertWithMessage("the cap is the published constant").that(NextWordPredictor.MAX_SWIPE_APPEND).isEqualTo(2)
    }

    @Test
    fun aCandidateAlreadyOnTheBarIsNotAppendedAgainAndIIsCapitalized() {
        seed = continuations("jello", "i", "world")

        swipe("hello", "jello")
        runPredictions()

        assertWithMessage("jello is an alternate already; i reads I")
            .that(barWords).containsExactly("hello", "jello", "I", "world").inOrder()
        assertWithMessage("only the appended entries are next-word entries")
            .that(nextWordEntries()).containsExactly("I", "world").inOrder()
    }

    /** The bar moved on (a typed letter, another swipe) before the append landed: the stale append is dropped. */
    @Test
    fun anAppendForABarThatChangedMeanwhileIsDropped() {
        seed = continuations("world", "there")

        swipe("hello", "jello")
        show(listOf("hellos"), null) // anything else replaced the bar before the worker ran
        runPredictions()

        assertWithMessage("the newer bar is left alone").that(barWords).containsExactly("hellos")
    }

    /**
     * L-7: the context was read again on the worker, where the main thread may already have
     * committed the next word (and `PredictionContextTracker` is not thread-safe).
     */
    @Test
    fun appendNextWordUsesMainThreadContextSnapshotEvenIfTrackerMutatesBeforeWorkerRuns() {
        val asked = ArrayList<List<String>>()
        every { predictor.getStaticNextWordSeed(any(), any()) } answers {
            asked += firstArg<Any>().let { if (it is List<*>) it.map(Any?::toString) else listOf(it.toString()) }
            continuations("world")
        }

        swipe("hello", "jello")
        tracker.commitWord("elsewhere", PredictionSource.USER_TYPED_TAP, false)
        runPredictions()

        assertThat(asked).isNotEmpty()
        assertWithMessage("the lookup is for the word the swipe typed").that(asked.flatten()).contains("hello")
        assertThat(asked.flatten()).doesNotContain("elsewhere")
    }

    @Test
    fun withNextWordOffTheBarHoldsOnlyTheAlternates() {
        config.next_word_prediction_enabled = false
        seed = continuations("world", "there")

        swipe("hello", "jello")
        runPredictions()

        assertWithMessage("no next-word candidates").that(barWords).containsExactly("hello", "jello").inOrder()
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
