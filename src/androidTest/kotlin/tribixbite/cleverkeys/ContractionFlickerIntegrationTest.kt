package tribixbite.cleverkeys

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Integration test for the contraction suggestion flicker bug.
 *
 * Creates real SuggestionHandler + SuggestionBar + PredictionContextTracker wired together and
 * drives both entries of the ONE prediction pipeline: the typing path
 * ([SuggestionHandler.handleRegularTyping]) and the cursor-sync path
 * ([PredictionContextTracker.synchronizeWithCursor] then
 * [SuggestionHandler.handleCursorSyncPrediction], the two calls
 * [InputCoordinator.onCursorMoved]'s debounced runnable makes). Both share
 * `updatePredictionsForCurrentWord` (contraction injection, exact-add), so a cursor sync after a
 * keystroke cannot replace the bar with contraction-less results; SuggestionBar also skips the
 * re-render for an identical list. (Before WP9 step 6 a separate InputCoordinator pipeline
 * lacked paired contractions; these tests used to mirror that removed path inline.)
 */
@RunWith(AndroidJUnit4::class)
class ContractionFlickerIntegrationTest {

    private lateinit var context: Context
    private lateinit var contextTracker: PredictionContextTracker
    private lateinit var contractionManager: ContractionManager
    private lateinit var suggestionBar: SuggestionBar
    private lateinit var suggestionHandler: SuggestionHandler
    private lateinit var editText: EditText

    companion object {
        private var sharedPredictor: WordPredictor? = null
        private var sharedContractionManager: ContractionManager? = null
        private var sharedConfig: Config? = null
        private var sharedPredictionCoordinator: PredictionCoordinator? = null
        @Volatile private var initAttempted = false

        /** Upper bound for one prediction to reach the bar; generous for interpreted builds. */
        private const val BAR_TIMEOUT_MS = 10_000L
    }

    private var exactTypedWordBefore = false

    @After
    fun restoreSharedConfig() {
        sharedConfig?.show_exact_typed_word = exactTypedWordBefore
    }

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        TestConfigHelper.ensureConfigInitialized(context)
        contextTracker = PredictionContextTracker()

        // One-time heavy initialization
        synchronized(ContractionFlickerIntegrationTest::class.java) {
            if (!initAttempted) {
                initAttempted = true
                try {
                    sharedConfig = Config.globalConfig()
                    sharedConfig!!.autocorrect_enabled = true
                    sharedConfig!!.word_prediction_enabled = true

                    sharedContractionManager = ContractionManager(context)
                    sharedContractionManager!!.loadMappings()

                    sharedPredictor = WordPredictor()
                    sharedPredictor!!.setContext(context)
                    sharedPredictor!!.setConfig(sharedConfig!!)
                    sharedPredictor!!.loadDictionary(context, "en")

                    sharedPredictionCoordinator = PredictionCoordinator(context, sharedConfig!!)
                } catch (e: OutOfMemoryError) {
                    android.util.Log.w("ContractionFlickerIntTest",
                        "WordPredictor init OOM — tests will be skipped")
                    sharedPredictor = null
                }
            }
        }

        assertNotNull("WordPredictor required", sharedPredictor)
        // Two exact_add tests turn show_exact_typed_word on in the shared in-memory Config; put it
        // back after each test so a later test in the same process sees the real value.
        exactTypedWordBefore = sharedConfig!!.show_exact_typed_word

        contractionManager = sharedContractionManager!!

        // Create SuggestionBar on main thread (it's a View)
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            suggestionBar = SuggestionBar(context)
            latch.countDown()
        }
        latch.await(5, TimeUnit.SECONDS)

        // Create a stub IReceiver — SuggestionHandler only uses keyeventhandler.send_key_down_up()
        // which calls recv.getCurrentInputConnection()?.sendKeyEvent(), so null IC = no-op
        val stubReceiver = object : KeyEventHandler.IReceiver {
            override fun handle_event_key(ev: KeyValue.Event) {}
            override fun set_shift_state(state: Boolean, lock: Boolean) {}
            override fun set_compose_pending(pending: Boolean) {}
            override fun selection_state_changed(selectionIsOngoing: Boolean) {}
            override fun getCurrentInputConnection(): InputConnection? = null
            override fun getHandler(): Handler = Handler(Looper.getMainLooper())
            override fun handle_text_typed(text: String) {}
        }
        val keyEventHandler = KeyEventHandler(stubReceiver)

        // Wire up PredictionCoordinator with the shared WordPredictor via reflection
        val predCoord = sharedPredictionCoordinator!!
        try {
            val wpField = PredictionCoordinator::class.java.getDeclaredField("wordPredictor")
            wpField.isAccessible = true
            wpField.set(predCoord, sharedPredictor)
        } catch (e: Exception) {
            android.util.Log.w("ContractionFlickerIntTest",
                "Could not inject WordPredictor via reflection: ${e.message}")
        }
        assertNotNull("WordPredictor must be accessible", predCoord.getWordPredictor())

        // Create SuggestionHandler with all real dependencies
        suggestionHandler = SuggestionHandler(
            context, sharedConfig!!, contextTracker,
            predCoord, contractionManager, keyEventHandler
        )
        suggestionHandler.setSuggestionBar(suggestionBar)

        // The editor the cursor-sync tests read, created on the main thread (it's a View)
        val editLatch = CountDownLatch(1)
        val holder = arrayOfNulls<EditText>(1)
        Handler(Looper.getMainLooper()).post {
            holder[0] = EditText(context)
            editLatch.countDown()
        }
        editLatch.await(5, TimeUnit.SECONDS)
        editText = holder[0]!!
    }

    private val textEditorInfo: EditorInfo
        get() = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }

    /**
     * Puts [text] in the editor with the caret at its end, empties the bar so nothing a previous
     * step posted can satisfy an assertion, then runs the production cursor-sync pair on the
     * main thread (where InputCoordinator's sync handler runs it) through the EditText's own
     * InputConnection, and waits for the posted predictions.
     */
    private fun cursorSyncAtEndOf(text: String) {
        val done = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            editText.setText(text)
            editText.setSelection(text.length)
            val info = textEditorInfo
            val ic = editText.onCreateInputConnection(info)
            suggestionBar.setSuggestionsWithScores(emptyList(), emptyList())
            contextTracker.expectingSelectionUpdate = false
            contextTracker.synchronizeWithCursor(ic, "en", info)
            suggestionHandler.handleCursorSyncPrediction(ic, info)
            done.countDown()
        }
        assertTrue("cursor sync did not run on the main thread", done.await(5, TimeUnit.SECONDS))
        awaitBar { it.isNotEmpty() }
    }

    // =========================================================================
    // Core integration test: typing path shows contractions
    // =========================================================================

    @Test
    fun typingIts_suggestionBarShowsPairedContractions() {
        // Simulate typing "i", "t", "s" through the REAL SuggestionHandler
        suggestionHandler.handleRegularTyping("i", null, null)
        suggestionHandler.handleRegularTyping("t", null, null)
        suggestionHandler.handleRegularTyping("s", null, null)

        // Wait for the async prediction to post to the SuggestionBar
        val suggestions = awaitBar { s -> s.any { it == "it's" } }
        assertTrue(
            "After typing 'its', suggestion bar must include 'it's'. Got: $suggestions",
            suggestions.any { it == "it's" }
        )
    }

    // =========================================================================
    // Race condition test: cursor sync now produces SAME results (no flicker)
    // =========================================================================

    @Test
    fun cursorSync_producesIdenticalContractionSuggestions() {
        // Step 1: Type "its" — should show "it's" in suggestions
        suggestionHandler.handleRegularTyping("i", null, null)
        suggestionHandler.handleRegularTyping("t", null, null)
        suggestionHandler.handleRegularTyping("s", null, null)

        val suggestionsBeforeSync = awaitBar { s -> s.any { it == "it's" } }
        assertTrue(
            "Pre-condition: 'it's' must be in suggestions. Got: $suggestionsBeforeSync",
            suggestionsBeforeSync.any { it == "it's" }
        )

        // Step 2: the cursor sync the keystroke's commit triggers, through the production
        // pair, after emptying the bar so step 1's content cannot satisfy the assertion.
        cursorSyncAtEndOf("hello its")
        assertEquals("the sync must read the word at the caret", "its", contextTracker.getCurrentWord())

        // Step 3: the cursor-sync result ALSO contains "it's" (one shared pipeline).
        val suggestionsAfterSync = suggestionBar.getCurrentSuggestions()
        assertTrue(
            "After cursor sync, 'it's' must STILL be in suggestions. Got: $suggestionsAfterSync",
            suggestionsAfterSync.any { it == "it's" }
        )
    }

    // =========================================================================
    // Prefix length guard: single-char prefix must NOT inject paired contractions
    // =========================================================================

    @Test
    fun typingSingleChar_noPairedContractionInjected() {
        // Type just "t" — the suggestion bar should show high-frequency words
        // like "the", NOT "t's" (which was being injected at score +500)
        suggestionHandler.handleRegularTyping("t", null, null)

        // Waiting for "the" (asserted below) is what proves the prediction for "t" has landed,
        // so the absence of "t's" is checked against it, not against an empty bar.
        val suggestions = awaitBar { s -> s.any { it.lowercase() == "the" } }
        // "t's" should not appear because prefix "t" (len 1) < 3 char minimum
        assertFalse(
            "After typing 't', suggestion bar must NOT include 't's' (prefix too short). Got: $suggestions",
            suggestions.any { it == "t's" }
        )
        // "the" should still be the top suggestion from frequency ranking
        assertTrue(
            "After typing 't', 'the' should be in suggestions. Got: $suggestions",
            suggestions.any { it.lowercase() == "the" }
        )
    }

    // =========================================================================
    // exact_add pipeline symmetry: both pipelines produce "+word" for unknown words
    // =========================================================================

    @Test
    fun typingUnknownWord_showsExactAddSuggestion() {
        // Type "xyzq" — not a dictionary word, should show exact_add
        sharedConfig!!.show_exact_typed_word = true
        suggestionHandler.handleRegularTyping("x", null, null)
        suggestionHandler.handleRegularTyping("y", null, null)
        suggestionHandler.handleRegularTyping("z", null, null)
        suggestionHandler.handleRegularTyping("q", null, null)

        val suggestions = awaitBar { s -> s.any { it.startsWith("exact_add:") || it == "+xyzq" } }
        // The SuggestionHandler pipeline should produce an exact_add entry.
        // SuggestionBar renders "exact_add:xyzq" as "+xyzq" in the UI,
        // but getCurrentSuggestions() returns the raw word list.
        assertTrue(
            "Unknown word 'xyzq' should produce exact_add suggestion. Got: $suggestions",
            suggestions.any { it.startsWith("exact_add:") || it == "+xyzq" }
        )
    }

    @Test
    fun cursorSync_preservesExactAddForUnknownWord() {
        // Type "xyzq", verify exact_add appears, then simulate cursor sync
        // and verify exact_add is STILL present (pipeline symmetry)
        sharedConfig!!.show_exact_typed_word = true
        suggestionHandler.handleRegularTyping("x", null, null)
        suggestionHandler.handleRegularTyping("y", null, null)
        suggestionHandler.handleRegularTyping("z", null, null)
        suggestionHandler.handleRegularTyping("q", null, null)

        val suggestionsBeforeSync = awaitBar { s -> s.any { it.startsWith("exact_add:") || it == "+xyzq" } }
        assertTrue(
            "Pre-condition: typing 'xyzq' must offer exact_add. Got: $suggestionsBeforeSync",
            suggestionsBeforeSync.any { it.startsWith("exact_add:") || it == "+xyzq" }
        )

        // The cursor sync through the production pair, onto the bar emptied first.
        cursorSyncAtEndOf("hello xyzq")
        assertEquals("the sync must read the word at the caret", "xyzq", contextTracker.getCurrentWord())

        val suggestionsAfterSync = suggestionBar.getCurrentSuggestions()
        assertTrue(
            "Cursor sync must offer exact_add for unknown word 'xyzq'. Got: $suggestionsAfterSync",
            suggestionsAfterSync.any { it == "exact_add:xyzq" || it == "+xyzq" }
        )
    }

    // =========================================================================
    // SuggestionBar deduplication test
    // =========================================================================

    @Test
    fun suggestionBar_skipsReRenderForIdenticalContent() {
        // Set suggestions
        val words = listOf("it's", "its", "itself")
        val scores = listOf(5000, 4000, 3000)
        Handler(Looper.getMainLooper()).post {
            suggestionBar.setSuggestionsWithScores(words, scores)
        }
        drainMainThread()

        val before = suggestionBar.getCurrentSuggestions()
        assertEquals("it's", before[0])
        val generation = suggestionBar.contentGeneration()

        // Post IDENTICAL suggestions — must be a no-op: every applied content change bumps the
        // bar generation, so an unchanged generation proves the re-render was skipped.
        Handler(Looper.getMainLooper()).post {
            suggestionBar.setSuggestionsWithScores(words, scores)
        }
        drainMainThread()

        assertEquals("identical content must not re-render", generation, suggestionBar.contentGeneration())
        assertEquals("Suggestions should remain identical", before, suggestionBar.getCurrentSuggestions())

        // Control: different content does re-render.
        Handler(Looper.getMainLooper()).post {
            suggestionBar.setSuggestionsWithScores(listOf("its", "itself"), listOf(4000, 3000))
        }
        drainMainThread()
        assertNotEquals("different content must re-render", generation, suggestionBar.contentGeneration())
    }

    @Test
    fun suggestionBar_updatesWhenContentDiffers() {
        val words1 = listOf("its", "itself")
        val words2 = listOf("it's", "its", "itself")
        Handler(Looper.getMainLooper()).post {
            suggestionBar.setSuggestionsWithScores(words1, listOf(100, 90))
        }
        drainMainThread()
        assertEquals(2, suggestionBar.getCurrentSuggestions().size)

        // Post DIFFERENT suggestions — should update
        Handler(Looper.getMainLooper()).post {
            suggestionBar.setSuggestionsWithScores(words2, listOf(5000, 100, 90))
        }
        drainMainThread()
        assertEquals(3, suggestionBar.getCurrentSuggestions().size)
        assertTrue(suggestionBar.getCurrentSuggestions().contains("it's"))
    }

    /**
     * The bar's suggestions once [ready] holds for them, polled until [BAR_TIMEOUT_MS]. Predictions
     * run on a worker and reach the bar through a main-thread post, so a fixed wait races them: a
     * 1 s sleep lost on an interpreted debug build (GrapheneOS runs no JIT and does not compile a
     * debuggable app, ~5x slower; Pixel 8 Pro 2026-12-08). On timeout the last list read is
     * returned, so the caller's assertion fails printing what the bar held.
     */
    private fun awaitBar(ready: (List<String>) -> Boolean): List<String> {
        val deadline = SystemClock.uptimeMillis() + BAR_TIMEOUT_MS
        while (true) {
            drainMainThread()
            val current = suggestionBar.getCurrentSuggestions()
            if (ready(current) || SystemClock.uptimeMillis() >= deadline) return current
            Thread.sleep(50)
        }
    }

    /** Drain pending main thread posts to ensure SuggestionBar updates are applied */
    private fun drainMainThread() {
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post { latch.countDown() }
        latch.await(2, TimeUnit.SECONDS)
    }
}
