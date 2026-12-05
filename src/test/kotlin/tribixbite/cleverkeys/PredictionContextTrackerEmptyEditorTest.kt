package tribixbite.cleverkeys

import android.util.Log
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Regression tests for the "dirty message buffer" bug (#stale-suggestion):
 *
 * When a messaging app's SEND button empties the compose box, the IME stays
 * attached and NO onFinishInputView fires — so the session buffers survived
 * across messages. The last word of the previous message (typically one the
 * user picked from the suggestion bar, which [SuggestionHandler.updateContext]
 * explicitly stuffs into every buffer) leaked into the next message's
 * predictions, swipe decoding and learned bigrams.
 *
 * The fix: [PredictionContextTracker.synchronizeWithCursor] detects the
 * externally-emptied editor (both sides of the cursor read back empty),
 * resets ALL tracker session state via clearAll(), and raises a one-shot
 * flag that InputCoordinator consumes to reset the layers above (predictor
 * rolling window, suggestion bar, modal flags —
 * [SuggestionHandler.handleEditorClearedExternally]).
 */
class PredictionContextTrackerEmptyEditorTest {

    private lateinit var tracker: PredictionContextTracker
    private lateinit var ic: android.view.inputmethod.InputConnection

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0

        tracker = PredictionContextTracker()
        ic = mockk(relaxed = true)
    }

    @After
    fun teardown() {
        unmockkStatic(Log::class)
    }

    /** Simulate the post-tap-commit state: committed word in bigram context,
     *  plus a partial word being typed into what will become the next message. */
    private fun simulateSessionStateAfterSuggestionTap() {
        tracker.commitWord("hello", PredictionSource.CANDIDATE_SELECTION, autoInserted = false)
        tracker.appendToCurrentWord("hel")
    }

    @Test
    fun editorClearedExternally_resetsAllSessionState_andRaisesFlag() {
        simulateSessionStateAfterSuggestionTap()
        assertEquals(listOf("hello"), tracker.getContextWords())
        assertEquals(3, tracker.getCurrentWordLength())

        // SEND pressed: both sides of the cursor read back empty
        every { ic.getTextBeforeCursor(any(), any()) } returns ""
        every { ic.getTextAfterCursor(any(), any()) } returns ""

        tracker.synchronizeWithCursor(ic, "en", editorInfo = null)

        assertEquals("contextWords must not straddle messages", emptyList<String>(), tracker.getContextWords())
        assertEquals("composing buffer must be empty", 0, tracker.getCurrentWordLength())
        assertEquals("", tracker.getCurrentWordSuffix())
        assertTrue(tracker.getLastCommitSource() == PredictionSource.UNKNOWN)
        assertNull(tracker.getLastAutoInsertedWord())

        // One-shot flag for the layers above the tracker
        assertTrue("empty-editor reset must be signalled", tracker.consumeEmptyEditorReset())
        assertFalse("flag must be one-shot", tracker.consumeEmptyEditorReset())
    }

    @Test
    fun cursorParkedAtStartOfNonEmptyField_isNotAClear_noReset() {
        simulateSessionStateAfterSuggestionTap()

        // User moved the cursor to position 0 of text still present
        every { ic.getTextBeforeCursor(any(), any()) } returns ""
        every { ic.getTextAfterCursor(any(), any()) } returns "world"

        tracker.synchronizeWithCursor(ic, "en", editorInfo = null)

        assertEquals(listOf("hello"), tracker.getContextWords())
        assertFalse(tracker.consumeEmptyEditorReset())
    }

    @Test
    fun genuinelyEmptyNewField_withoutSessionState_raisesNoFlag() {
        // Fresh field / already-reset tracker: nothing to signal
        every { ic.getTextBeforeCursor(any(), any()) } returns ""
        every { ic.getTextAfterCursor(any(), any()) } returns ""

        tracker.synchronizeWithCursor(ic, "en", editorInfo = null)

        assertFalse(tracker.consumeEmptyEditorReset())
        assertEquals(0, tracker.getCurrentWordLength())
    }

    @Test
    fun normalMidWordSync_stillWorks_andKeepsContext() {
        simulateSessionStateAfterSuggestionTap()

        every { ic.getTextBeforeCursor(any(), any()) } returns "hello wor"
        every { ic.getTextAfterCursor(any(), any()) } returns ""

        tracker.synchronizeWithCursor(ic, "en", editorInfo = null)

        assertEquals("wor", tracker.getCurrentWord())
        assertEquals("context preserved while text exists", listOf("hello"), tracker.getContextWords())
        assertFalse(tracker.consumeEmptyEditorReset())
    }
}
