package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import tribixbite.cleverkeys.RotationClampHold.Action
import tribixbite.cleverkeys.RotationClampHold.Phase

/**
 * [RotationClampHold] (N1 residual, r42 2026-12-01): the rotation's exact window height lasts
 * through the input restart (which reset it to WRAP_CONTENT) until the first layout of the new
 * views has capped the pane. Pure tier.
 */
class RotationClampHoldTest {

    @Test
    fun theRestartPutsTheHeightBackAndTheFirstNewLayoutCapsThenReleases() {
        val hold = RotationClampHold()
        hold.onClamped()
        assertWithMessage("layouts before the restart hold the old views: nothing to cap from them")
            .that(hold.onShownLayout()).isEqualTo(Action.NONE)
        assertThat(hold.isHeld).isTrue()
        assertWithMessage("the restart reset the window to WRAP_CONTENT: the exact height goes back")
            .that(hold.onRestartDone(windowVisible = true)).isEqualTo(Action.REASSERT)
        assertThat(hold.phase).isEqualTo(Phase.AFTER_RESTART)
        assertWithMessage("the first layout of the new keyboard: pane cap first, release after it")
            .that(hold.onShownLayout()).isEqualTo(Action.CAP_THEN_RELEASE)
        assertWithMessage("still held until the posted release runs").that(hold.isHeld).isTrue()
        assertThat(hold.onShownLayout()).isEqualTo(Action.NONE)
        hold.onReleased()
        assertThat(hold.isHeld).isFalse()
    }

    @Test
    fun aRestartWithTheWindowHiddenReleasesAtOnce() {
        val hold = RotationClampHold()
        hold.onClamped()
        assertThat(hold.onRestartDone(windowVisible = false)).isEqualTo(Action.RELEASE)
        assertThat(hold.isHeld).isFalse()
    }

    @Test
    fun aHideOrTheTimeoutReleasesWhateverIsHeld() {
        for (phaseSetup in listOf<(RotationClampHold) -> Unit>(
            { it.onClamped() },
            { it.onClamped(); it.onRestartDone(true) },
            { it.onClamped(); it.onRestartDone(true); it.onShownLayout() },
        )) {
            val hold = RotationClampHold().also(phaseSetup)
            assertThat(hold.onHiddenOrExpired()).isEqualTo(Action.RELEASE)
            assertThat(hold.isHeld).isFalse()
        }
        assertWithMessage("nothing held: nothing to release")
            .that(RotationClampHold().onHiddenOrExpired()).isEqualTo(Action.NONE)
    }

    @Test
    fun withoutAClampNothingActs() {
        val hold = RotationClampHold()
        assertThat(hold.onRestartDone(windowVisible = true)).isEqualTo(Action.NONE)
        assertThat(hold.onShownLayout()).isEqualTo(Action.NONE)
        assertThat(hold.isHeld).isFalse()
    }

    @Test
    fun aSecondRestartAfterTheFirstChangesNothing() {
        val hold = RotationClampHold()
        hold.onClamped()
        hold.onRestartDone(windowVisible = true)
        assertThat(hold.onRestartDone(windowVisible = true)).isEqualTo(Action.NONE)
        assertThat(hold.phase).isEqualTo(Phase.AFTER_RESTART)
    }
}
