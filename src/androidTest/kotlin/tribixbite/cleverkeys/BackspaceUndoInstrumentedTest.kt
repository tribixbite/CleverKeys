package tribixbite.cleverkeys

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #110: the [PredictionContextTracker] state that decides what Backspace undoes.
 *
 * As built (2026-11-29): the keyboard receiver answers "is this an autocorrect undo?" with
 * [PredictionContextTracker.backspaceAutocorrectUndoOriginal] (KeyboardReceiver
 * `getLastAutocorrectOriginalWord`), which returns the typed original only while the autocorrect
 * is still the LAST commit. `KeyEventHandler.handleBackspaceUndoSwipe` undoes a swipe when that
 * answer is null and a last auto-inserted word exists — it no longer reads `wasLastInputSwipe()`,
 * which `onSuggestionSelected` clears before Backspace arrives.
 *
 *   | State            | getLastAutoInsertedWord | backspaceAutocorrectUndoOriginal |
 *   |------------------|-------------------------|----------------------------------|
 *   | Swipe undo       | non-null                | null                             |
 *   | Autocorrect undo | non-null                | the typed original               |
 *   | Neither          | null                    | null                             |
 */
@RunWith(AndroidJUnit4::class)
class BackspaceUndoInstrumentedTest {

    private lateinit var context: Context
    private lateinit var contextTracker: PredictionContextTracker

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        TestConfigHelper.ensureConfigInitialized(context)
        contextTracker = PredictionContextTracker()
    }

    /** Type [typed], let space autocorrect it to [corrected], as SuggestionHandler records it. */
    private fun autocorrect(typed: String, corrected: String) {
        typed.forEach { contextTracker.appendToCurrentWord(it.toString()) }
        assertEquals(typed, contextTracker.getCurrentWord())
        contextTracker.commitWord(corrected, PredictionSource.AUTOCORRECT, true)
        contextTracker.setLastAutocorrectOriginalWord(typed)
    }

    // =========================================================================
    // State discrimination through the production discriminator
    // =========================================================================

    @Test
    fun stateDiscrimination_swipeUndoState() {
        contextTracker.commitWord("hello", PredictionSource.SWIPE, true)
        assertEquals("hello", contextTracker.getLastAutoInsertedWord())
        assertNull("a swipe commit is not an autocorrect undo",
            contextTracker.backspaceAutocorrectUndoOriginal())
    }

    @Test
    fun stateDiscrimination_autocorrectUndoState() {
        autocorrect("teh", "the")
        assertEquals("the", contextTracker.getLastAutoInsertedWord())
        assertEquals("teh", contextTracker.backspaceAutocorrectUndoOriginal())
    }

    @Test
    fun stateDiscrimination_staleOriginalWithoutAutocorrectCommitIsNotAnUndo() {
        // Both words recorded but the last commit was not an autocorrect (the record also carries
        // the add-to-dictionary prompt's word): Backspace must not restore the old typo.
        contextTracker.commitWord("the", PredictionSource.USER_TYPED_TAP, true)
        contextTracker.setLastAutocorrectOriginalWord("teh")
        assertNull(contextTracker.backspaceAutocorrectUndoOriginal())
    }

    @Test
    fun stateDiscrimination_laterSwipeCommitEndsTheAutocorrectUndo() {
        // Note10+ r32 (2026-11-29): `teh` → `the`, swipe `world`, Backspace gave `the teh`.
        autocorrect("teh", "the")
        contextTracker.commitWord("world", PredictionSource.SWIPE, true)
        assertEquals("the original is still recorded", "teh", contextTracker.getLastAutocorrectOriginalWord())
        assertNull("but the autocorrect is no longer the last commit",
            contextTracker.backspaceAutocorrectUndoOriginal())
        assertEquals("the swipe is what Backspace undoes", "world", contextTracker.getLastAutoInsertedWord())
    }

    @Test
    fun stateDiscrimination_neitherState() {
        autocorrect("teh", "the")
        contextTracker.clearLastAutoInsertedWord()
        contextTracker.clearAutocorrectTracking()
        assertNull(contextTracker.getLastAutoInsertedWord())
        assertNull(contextTracker.backspaceAutocorrectUndoOriginal())
    }

    // =========================================================================
    // BUG FIX: wasLastInputSwipe race condition
    // =========================================================================

    @Test
    fun bugFix_swipeUndoWorksAfterSuggestionSelected() {
        // Swipe starts, then the auto-insert runs onSuggestionSelected (clears the flag) and
        // records the commit. The undo decision must still see a swipe undo.
        contextTracker.setWasLastInputSwipe(true)
        contextTracker.setWasLastInputSwipe(false)
        contextTracker.commitWord("hello", PredictionSource.SWIPE, true)

        assertFalse(contextTracker.wasLastInputSwipe())
        assertEquals("hello", contextTracker.getLastAutoInsertedWord())
        assertNull(contextTracker.backspaceAutocorrectUndoOriginal())
    }

    // =========================================================================
    // Config.backspace_undo_autocorrect
    // =========================================================================

    @Test
    fun config_backspaceUndoAutocorrectDefaultTrue() {
        assertTrue("#110 autocorrect undo is on by default", Defaults.BACKSPACE_UNDO_AUTOCORRECT)
    }

    // =========================================================================
    // Autocorrect tracking lifecycle
    // =========================================================================

    @Test
    fun autocorrectTracking_clearResetsToNull() {
        autocorrect("teh", "the")
        contextTracker.clearAutocorrectTracking()
        assertNull(contextTracker.getLastAutocorrectOriginalWord())
        assertNull(contextTracker.backspaceAutocorrectUndoOriginal())
    }

    @Test
    fun autocorrectTracking_clearAllResetsEverything() {
        autocorrect("teh", "the")
        contextTracker.setWasLastInputSwipe(true)

        contextTracker.clearAll()

        assertNull(contextTracker.getLastAutoInsertedWord())
        assertNull(contextTracker.backspaceAutocorrectUndoOriginal())
        assertFalse(contextTracker.wasLastInputSwipe())
    }

    @Test
    fun autocorrectTracking_swipeDoesNotSetOriginalWord() {
        contextTracker.setWasLastInputSwipe(true)
        contextTracker.commitWord("hello", PredictionSource.SWIPE, true)

        assertEquals("hello", contextTracker.getLastAutoInsertedWord())
        assertNull("Swipe should NOT set autocorrect original word",
            contextTracker.getLastAutocorrectOriginalWord())
    }
}
