package tribixbite.cleverkeys.clipboard

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * [ClipboardRotationCarry]: the pane's search and filters come back after the close and reopen a
 * rotation causes (Pixel r34, 2026-11-29: a To-dos search for `fill` was gone), and only then.
 * Orientations are `Configuration.ORIENTATION_PORTRAIT` (1) and `_LANDSCAPE` (2).
 */
class ClipboardRotationCarryTest {

    private val carry = ClipboardRotationCarry<String>(windowMs = 2_000)

    @Test
    fun aCloseInAnotherOrientationIsARotationAndItsReopenGetsTheStateBack() {
        carry.onShown(PORTRAIT)
        carry.onHidden(LANDSCAPE, nowMs = 10_000) { "fill" }

        assertThat(carry.take(nowMs = 10_400)).isEqualTo("fill")
        assertThat(carry.take(nowMs = 10_500)).isNull()  // once
    }

    @Test
    fun aCloseAndReopenInOneOrientationStartFresh() {
        carry.onShown(PORTRAIT)
        var asked = false
        carry.onHidden(PORTRAIT, nowMs = 10_000) { asked = true; "fill" }

        assertThat(asked).isFalse()
        assertThat(carry.take(nowMs = 10_100)).isNull()
    }

    @Test
    fun aReopenAfterTheWindowIsTheUsersOwnAndStartsFresh() {
        carry.onShown(PORTRAIT)
        carry.onHidden(LANDSCAPE, nowMs = 10_000) { "fill" }

        assertThat(carry.take(nowMs = 12_001)).isNull()
    }

    @Test
    fun aLaterPlainCloseDropsWhatARotationKept() {
        carry.onShown(PORTRAIT)
        carry.onHidden(LANDSCAPE, nowMs = 10_000) { "fill" }
        // No reopen in between would be unusual, but the user's own close ends it.
        carry.onShown(LANDSCAPE)
        carry.onHidden(LANDSCAPE, nowMs = 10_200, byUser = true) { "other" }

        assertThat(carry.take(nowMs = 10_300)).isNull()
    }

    /**
     * Pixel / Note10+ r35: the reopen goes through the clipboard opener, whose routing-state clear
     * (`closeCurrentPaneRoutingState`) "closes" the pane again before it shows. That close of a
     * pane that is not open must not drop the rotation's state.
     */
    @Test
    fun theOpenersCloseOfAClosedPaneKeepsTheCarry() {
        carry.onShown(PORTRAIT)
        carry.onHidden(LANDSCAPE, nowMs = 10_000) { "fill" }
        carry.onHidden(LANDSCAPE, nowMs = 10_150, byUser = true) { "nothing open" }

        assertThat(carry.take(nowMs = 10_160)).isEqualTo("fill")
    }

    /**
     * Chrome: the rotation's reset reopens the pane, Chrome then hides the keyboard (a second
     * system close, now in the new orientation) and the show guard reopens it again. Every reopen
     * within the rotation's window gets the state back.
     */
    @Test
    fun everySystemReopenWithinTheRotationsWindowGetsTheStateBack() {
        carry.onShown(PORTRAIT)
        carry.onHidden(LANDSCAPE, nowMs = 10_000) { "fill" }
        assertThat(carry.take(nowMs = 10_100)).isEqualTo("fill")
        carry.onShown(LANDSCAPE)
        carry.onHidden(LANDSCAPE, nowMs = 10_300) { "fill" }  // the app hides the keyboard

        assertThat(carry.take(nowMs = 10_450)).isEqualTo("fill")
    }

    /** Within that window the user's own close still ends it, and so does the window's end. */
    @Test
    fun theUsersCloseOrTheWindowsEndStopsTheRotationsCarry() {
        carry.onShown(PORTRAIT)
        carry.onHidden(LANDSCAPE, nowMs = 10_000) { "fill" }
        assertThat(carry.take(nowMs = 10_100)).isEqualTo("fill")
        carry.onShown(LANDSCAPE)
        carry.onHidden(LANDSCAPE, nowMs = 10_300, byUser = true) { "fill" }
        assertThat(carry.take(nowMs = 10_400)).isNull()

        carry.onShown(PORTRAIT)
        carry.onHidden(LANDSCAPE, nowMs = 20_000) { "fill" }
        assertThat(carry.take(nowMs = 20_100)).isEqualTo("fill")
        carry.onShown(LANDSCAPE)
        carry.onHidden(LANDSCAPE, nowMs = 22_100) { "fill" }  // a system close after the window
        assertThat(carry.take(nowMs = 22_200)).isNull()
    }

    @Test
    fun aCloseWithoutAnOpeningOrAKnownOrientationCarriesNothing() {
        carry.onHidden(LANDSCAPE, nowMs = 10_000) { "fill" }
        assertThat(carry.take(nowMs = 10_100)).isNull()

        carry.onShown(ClipboardRotationCarry.UNKNOWN_ORIENTATION)
        carry.onHidden(LANDSCAPE, nowMs = 10_000) { "fill" }
        assertThat(carry.take(nowMs = 10_100)).isNull()

        carry.onShown(PORTRAIT)
        carry.onHidden(ClipboardRotationCarry.UNKNOWN_ORIENTATION, nowMs = 10_000) { "fill" }
        assertThat(carry.take(nowMs = 10_100)).isNull()
    }

    @Test
    fun eachReopenStartsANewPaneSession() {
        carry.onShown(PORTRAIT)
        carry.onHidden(LANDSCAPE, nowMs = 10_000) { "fill" }
        assertThat(carry.take(nowMs = 10_300)).isEqualTo("fill")
        // Reopened in landscape, rotated back: carried again.
        carry.onShown(LANDSCAPE)
        carry.onHidden(PORTRAIT, nowMs = 20_000) { "fill 2" }
        assertThat(carry.take(nowMs = 20_300)).isEqualTo("fill 2")
    }

    private companion object {
        const val PORTRAIT = 1
        const val LANDSCAPE = 2
    }
}
