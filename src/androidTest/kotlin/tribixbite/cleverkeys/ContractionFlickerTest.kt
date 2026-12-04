package tribixbite.cleverkeys

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Tests for the contraction suggestion flicker bug.
 *
 * Bug: when touch-typing "its", paired contractions (it's, it'll, it'd) appeared briefly in the
 * suggestion bar and then disappeared: the keystroke's own commitText fired onUpdateSelection,
 * whose debounced cursor sync re-read the editor and re-posted the bar.
 *
 * As built (2.0): there is ONE prediction pipeline. Cursor sync
 * ([InputCoordinator.onCursorMoved] → [PredictionContextTracker.synchronizeWithCursor] →
 * [SuggestionHandler.handleCursorSyncPrediction]) shares the typing path's
 * `updatePredictionsForCurrentWord`, so both produce the same contraction-aware results
 * (bar-level coverage: [ContractionFlickerIntegrationTest]). The typing handlers also set
 * [PredictionContextTracker.expectingSelectionUpdate], which makes the next
 * `synchronizeWithCursor` skip the redundant sync their own commit triggers — pinned here.
 *
 * The editor is a real [EditText] reached through its own InputConnection holding
 * "hello world", a word that differs from the typed one: a sync that ran reads `world`, a
 * skipped one keeps the typed word. (The earlier `BaseInputConnection(editText, true)` fixture
 * exposed its own empty buffer, so every sync read "" and the skip was never distinguishable.)
 *
 * Bug does NOT manifest in Termux because terminal apps don't send onUpdateSelection callbacks.
 */
@RunWith(AndroidJUnit4::class)
class ContractionFlickerTest {

    private lateinit var context: Context
    private lateinit var contextTracker: PredictionContextTracker
    private lateinit var contractionManager: ContractionManager
    private lateinit var editText: EditText
    private lateinit var inputConnection: InputConnection

    companion object {
        private var sharedPredictor: WordPredictor? = null
        private var sharedContractionManager: ContractionManager? = null
        private var sharedConfig: Config? = null
        @Volatile private var initAttempted = false
    }

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        TestConfigHelper.ensureConfigInitialized(context)
        contextTracker = PredictionContextTracker()

        // A real InputConnection onto the EditText's own text, caret at the end.
        var ic: InputConnection? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            editText = EditText(context)
            editText.setText("hello world")
            editText.setSelection(editText.text.length)
            ic = editText.onCreateInputConnection(
                EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
            )
        }
        inputConnection = requireNotNull(ic) { "EditText must offer an InputConnection" }
        assertEquals(
            "fixture: the InputConnection must read the EditText's own text",
            "hello world", inputConnection.getTextBeforeCursor(64, 0)?.toString()
        )

        // One-time lazy initialization for prediction tests
        synchronized(ContractionFlickerTest::class.java) {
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
                } catch (e: OutOfMemoryError) {
                    android.util.Log.w("ContractionFlickerTest",
                        "WordPredictor init OOM — prediction tests will be skipped")
                    sharedPredictor = null
                }
            }
        }

        contractionManager = sharedContractionManager
            ?: ContractionManager(context).also { it.loadMappings() }
    }

    // =========================================================================
    // expectingSelectionUpdate flag — cursor sync suppression mechanism
    // =========================================================================

    @Test
    fun expectingSelectionUpdate_defaultsFalse() {
        // Fresh PredictionContextTracker should not suppress cursor sync
        assertFalse(
            "expectingSelectionUpdate should default to false",
            contextTracker.expectingSelectionUpdate
        )
    }

    @Test
    fun expectingSelectionUpdate_suppressesSynchronizeWithCursor() {
        // Simulate typing "its" character by character
        contextTracker.appendToCurrentWord("i")
        contextTracker.appendToCurrentWord("t")
        contextTracker.appendToCurrentWord("s")
        assertEquals("its", contextTracker.getCurrentWord())

        // Set flag as SuggestionHandler.handleRegularTyping() does
        contextTracker.expectingSelectionUpdate = true

        // Simulate cursor sync with a REAL InputConnection (not null).
        // synchronizeWithCursor should detect the flag, skip, and reset it.
        contextTracker.synchronizeWithCursor(inputConnection, "en", null)

        // Flag should be consumed (reset to false)
        assertFalse(
            "Flag should be consumed after synchronizeWithCursor",
            contextTracker.expectingSelectionUpdate
        )

        // Current word should be UNCHANGED — sync was skipped entirely
        assertEquals(
            "Current word should survive cursor sync when flag is set",
            "its",
            contextTracker.getCurrentWord()
        )
    }

    @Test
    fun withoutFlag_synchronizeWithCursorOverwritesCurrentWord() {
        // Without the fix: typing builds "its" but cursor sync reads from IC
        contextTracker.appendToCurrentWord("i")
        contextTracker.appendToCurrentWord("t")
        contextTracker.appendToCurrentWord("s")
        assertEquals("its", contextTracker.getCurrentWord())

        // Do NOT set expectingSelectionUpdate (simulating pre-fix behavior)
        assertFalse(contextTracker.expectingSelectionUpdate)

        // Cursor sync with real IC — WITHOUT the flag the sync runs and replaces the typed
        // word with the word at the caret. With the flag it doesn't (test above).
        contextTracker.synchronizeWithCursor(inputConnection, "en", null)

        assertEquals("without the flag the sync must read the editor", "world", contextTracker.getCurrentWord())
        assertFalse(contextTracker.expectingSelectionUpdate)
    }

    @Test
    fun flagIsSetPerKeystroke_lastKeystrokeProtected() {
        // Simulates rapid typing: each keystroke sets the flag.
        // With debouncing, only the LAST keystroke's cursor sync fires.
        // The flag from the last keystroke should still be set when sync fires.

        // Keystroke 1: "i" — sets flag
        contextTracker.appendToCurrentWord("i")
        contextTracker.expectingSelectionUpdate = true

        // Keystroke 1's cursor sync fires — consumes the flag
        contextTracker.synchronizeWithCursor(inputConnection, "en", null)
        assertFalse("Flag consumed after keystroke 1 sync", contextTracker.expectingSelectionUpdate)

        // Keystroke 2: "t" — sets flag again
        contextTracker.appendToCurrentWord("t")
        contextTracker.expectingSelectionUpdate = true

        // Keystroke 2's cursor sync fires — consumes the flag
        contextTracker.synchronizeWithCursor(inputConnection, "en", null)
        assertFalse("Flag consumed after keystroke 2 sync", contextTracker.expectingSelectionUpdate)

        // Keystroke 3: "s" — sets flag again
        contextTracker.appendToCurrentWord("s")
        contextTracker.expectingSelectionUpdate = true

        // Keystroke 3's cursor sync fires — flag was set, so sync is skipped
        contextTracker.synchronizeWithCursor(inputConnection, "en", null)

        // Flag consumed, current word preserved through all keystrokes
        assertFalse("Flag consumed after keystroke 3 sync", contextTracker.expectingSelectionUpdate)
        assertEquals(
            "Current word should remain 'its' after 3 flag-protected syncs",
            "its",
            contextTracker.getCurrentWord()
        )
    }

    @Test
    fun flagSetThenCleared_nextSyncProceeds() {
        // Verify the flag is consumed: set once, consumed once,
        // next sync proceeds normally (doesn't stay suppressed forever)
        contextTracker.expectingSelectionUpdate = true

        // First sync: flag consumed
        contextTracker.synchronizeWithCursor(inputConnection, "en", null)
        assertFalse("Flag should be consumed", contextTracker.expectingSelectionUpdate)

        // Second sync: no flag, sync should proceed normally
        contextTracker.appendToCurrentWord("x")
        contextTracker.synchronizeWithCursor(inputConnection, "en", null)

        // Sync ran: the word at the caret replaced the typed "x"
        assertEquals("the second sync must proceed", "world", contextTracker.getCurrentWord())
        assertFalse("No flag for second sync", contextTracker.expectingSelectionUpdate)
    }

    // =========================================================================
    // Paired contraction predictions — typing path must include them
    // =========================================================================

    @Test
    fun pairedContractions_itsReturnsApostropheVariants() {
        val variants = contractionManager.getPairedContractions("its")
        assertNotNull("'its' must have paired contractions", variants)
        assertTrue("Must include 'it's'", "it's" in variants!!)
    }

    @Test
    fun pairedContractions_wellReturnsWeLL() {
        val variants = contractionManager.getPairedContractions("well")
        assertNotNull("'well' must have paired contractions", variants)
        assertTrue("Must include 'we'll'", "we'll" in variants!!)
    }

    @Test
    fun pairedContractions_wereReturnsWeRe() {
        val variants = contractionManager.getPairedContractions("were")
        assertNotNull("'were' must have paired contractions", variants)
        assertTrue("Must include 'we're'", "we're" in variants!!)
    }

    @Test
    fun nonPairedMapping_doesNotHandlePairedWords() {
        // A REPLACE (non-paired) mapping would rewrite the word; a paired base must keep it.
        // "its" is a real word (paired) — getNonPairedMapping should return null.
        val result = contractionManager.getNonPairedMapping("its")
        assertNull(
            "'its' is a paired contraction — getNonPairedMapping must return null",
            result
        )
    }

    @Test
    fun nonPairedMapping_handlesNonPairedWords() {
        val result = contractionManager.getNonPairedMapping("dont")
        assertEquals("dont → don't", "don't", result)
    }

    // =========================================================================
    // Prefix length guard — paired contractions only for >= 3 char prefixes
    // =========================================================================

    @Test
    fun prefixGuard_singleCharHasPairedMappingsInData() {
        // Verify the data exists — "t" maps to "t's" in contraction_pairings.json
        val variants = contractionManager.getPairedContractions("t")
        assertNotNull("'t' must have paired contractions in data", variants)
        assertTrue("Must include 't's'", "t's" in variants!!)
    }

    @Test
    fun prefixGuard_twoCharHasPairedMappingsInData() {
        // "he" maps to "he's", "he'd", "he'll" in contraction_pairings.json
        val variants = contractionManager.getPairedContractions("he")
        assertNotNull("'he' must have paired contractions in data", variants)
        assertTrue("Must include 'he's'", "he's" in variants!!)
    }

    /**
     * These call the REAL [ContractionInjectionPolicy] rather than re-implementing the floor
     * inline. The inline copies silently kept asserting the pre-2026-08-29 rule after
     * SuggestionHandler moved on, which is how a mirror test becomes coverage theatre.
     */
    @Test
    fun prefixGuard_pipelineSkipsSingleCharPairedInjection() {
        val prefix = "t"
        val pairedVariants = ContractionInjectionPolicy.injectableVariants(
            prefix, contractionManager.getPairedContractions(prefix)
        )
        assertTrue(
            "Paired contractions must be skipped for single-char prefix 't'. Got: $pairedVariants",
            pairedVariants.isEmpty()
        )
    }

    @Test
    fun prefixGuard_pipelineSkipsTwoCharPronounPairedInjection() {
        // Two-letter PRONOUN bases stay blocked: `he` is a very high-frequency literal and
        // three injected variants would bury it.
        val prefix = "he"
        val pairedVariants = ContractionInjectionPolicy.injectableVariants(
            prefix, contractionManager.getPairedContractions(prefix)
        )
        assertTrue(
            "Paired contractions must be skipped for two-char prefix 'he'. Got: $pairedVariants",
            pairedVariants.isEmpty()
        )
    }

    /** UT-7's fix: `id` is the only two-letter base whose contraction may inject. */
    @Test
    fun prefixGuard_pipelineAllowsTwoCharFirstPersonPairedInjection() {
        val prefix = "id"
        val pairedVariants = ContractionInjectionPolicy.injectableVariants(
            prefix, contractionManager.getPairedContractions(prefix)
        )
        assertEquals(
            "Two-char first-person base 'id' must inject exactly [i'd]",
            listOf("i'd"), pairedVariants
        )
    }

    @Test
    fun prefixGuard_pipelineAllowsThreeCharPairedInjection() {
        val prefix = "its"
        val pairedVariants = ContractionInjectionPolicy.injectableVariants(
            prefix, contractionManager.getPairedContractions(prefix)
        )
        assertTrue("Must include 'it's'. Got: $pairedVariants", "it's" in pairedVariants)
    }

    /**
     * The doubled `I'll`: the binary-derived pairs and `contraction_pairings.json` both carry
     * `ill -> i'll`, and before the loader dedup the merged list held it twice — which the tap
     * path injected verbatim (bar ranks 0 AND 1, measured 2026-08-28).
     */
    @Test
    fun pairedContractions_holdNoDuplicateVariants() {
        // The bases known to pair must pair (a loader that paired nothing passed the old
        // `?: continue` loop); the possessive bases are checked only where present.
        val mustPair = listOf("ill", "id", "its", "well")
        for (base in mustPair + listOf("times", "boards")) {
            val variants = if (base in mustPair) {
                requireNotNull(contractionManager.getPairedContractions(base)) { "'$base' must pair" }
            } else {
                contractionManager.getPairedContractions(base) ?: continue
            }
            assertEquals(
                "'$base' must hold no repeated paired variant. Got: $variants",
                variants.size,
                variants.map { it.lowercase() }.toSet().size
            )
        }
    }

    @Test
    fun prefixGuard_nonPairedNotAffectedByLengthCheck() {
        // Non-paired contractions (dont → don't) should work at any length
        // because they transform predictions, not inject new ones
        val result = contractionManager.getNonPairedMapping("dont")
        assertEquals("Non-paired mapping should work regardless of length", "don't", result)
    }

    // =========================================================================
    // Full prediction pipeline — paired contractions in results
    // =========================================================================

    /** The predictor answers the contraction base; the bar-level `it's` is the Integration class's. */
    @Test
    fun predictionPipeline_itsReturnsPredictions() {
        assertNotNull("WordPredictor required", sharedPredictor)
        val predictor = sharedPredictor!!

        val result = predictor.predictWordsWithContext("its", emptyList())
        assertNotNull("Prediction result should not be null", result)
        assertTrue(
            "Predictor should return results for 'its'",
            result!!.words.isNotEmpty()
        )
    }
}
