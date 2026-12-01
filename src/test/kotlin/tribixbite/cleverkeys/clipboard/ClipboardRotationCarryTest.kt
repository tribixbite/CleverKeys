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

    /**
     * Saga .83 r39 (`build/nov30-r39-saga83/logcat-a2h.txt`, 5/5 sessions): the pane opened in
     * portrait, Chrome hid the keyboard at the first rotation (carried, reopened in landscape),
     * then the rotation back to portrait kept the pane open (no close at all), and at the next
     * rotation to landscape Chrome hid it again, 5.5 s after the first close. That close was in
     * the orientation the pane had last been opened in, after the first rotation's window: the
     * search `clip` and the Pinned tab were dropped. A rotation the pane stays open through now
     * counts, so the close that follows it within the window is that rotation's.
     */
    @Test
    fun aRotationThePaneStaysOpenThroughMakesTheNextSystemCloseARotations() {
        carry.onShown(PORTRAIT)
        carry.onHidden(LANDSCAPE, nowMs = 10_000) { "clip" }  // Chrome hides at the first rotation
        assertThat(carry.take(nowMs = 10_130)).isEqualTo("clip")
        carry.onShown(LANDSCAPE)

        carry.onRotated(PORTRAIT, nowMs = 12_640)  // back to portrait: the pane stays open
        carry.onRotated(LANDSCAPE, nowMs = 15_450)  // to landscape again
        carry.onHidden(LANDSCAPE, nowMs = 15_515) { "clip" }  // Chrome hides again

        assertThat(carry.take(nowMs = 15_645)).isEqualTo("clip")
    }

    /** The same when the very first close comes in the orientation the pane opened in (P → L → P). */
    @Test
    fun twoRotationsBackToTheOpeningOrientationStillCarry() {
        carry.onShown(PORTRAIT)
        carry.onRotated(LANDSCAPE, nowMs = 10_000)
        carry.onRotated(PORTRAIT, nowMs = 13_000)
        carry.onHidden(PORTRAIT, nowMs = 13_080) { "clip" }

        assertThat(carry.take(nowMs = 13_200)).isEqualTo("clip")
    }

    /**
     * A rotation long before a close does not make it a rotation's (a hide minutes later, an app
     * switch), and the user's own close right after a rotation still ends the carry.
     */
    @Test
    fun aRotationOutsideTheWindowOrTheUsersCloseCarriesNothing() {
        carry.onShown(PORTRAIT)
        carry.onRotated(LANDSCAPE, nowMs = 10_000)
        carry.onHidden(LANDSCAPE, nowMs = 60_000) { "clip" }
        assertThat(carry.take(nowMs = 60_100)).isNull()

        carry.onShown(PORTRAIT)
        carry.onRotated(LANDSCAPE, nowMs = 70_000)
        carry.onHidden(LANDSCAPE, nowMs = 70_100, byUser = true) { "clip" }
        assertThat(carry.take(nowMs = 70_200)).isNull()
    }

    /** A rotation while the pane is closed is nothing to the carry (the next opening starts fresh). */
    @Test
    fun aRotationWhileClosedChangesNothing() {
        carry.onRotated(LANDSCAPE, nowMs = 10_000)
        carry.onShown(LANDSCAPE)
        carry.onHidden(LANDSCAPE, nowMs = 10_100) { "clip" }

        assertThat(carry.take(nowMs = 10_200)).isNull()
    }

    private companion object {
        const val PORTRAIT = 1
        const val LANDSCAPE = 2
    }
}
