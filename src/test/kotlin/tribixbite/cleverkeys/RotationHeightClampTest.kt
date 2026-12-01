package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * [RotationHeightClamp] with the r41 device numbers (N1, 2026-11-30): Note10+ 1080 x 2280,
 * density 2.625, status bar 63 px; portrait window 1,432 px with a 30 % pane (684 + 748),
 * landscape keyboard 439 px, 30 % landscape pane 324 px.
 */
class RotationHeightClampTest {

    private val density = 2.625f

    @Test
    fun usableHeightFollowsTheOrientationNotTheBoundsRead() {
        assertThat(RotationHeightClamp.usableHeight(landscape = true, boundsWidth = 2280, boundsHeight = 1080, topInset = 63)).isEqualTo(1017)
        // Bounds still read in the old orientation: the side still comes from the new one.
        assertThat(RotationHeightClamp.usableHeight(landscape = true, boundsWidth = 1080, boundsHeight = 2280, topInset = 63)).isEqualTo(1017)
        assertThat(RotationHeightClamp.usableHeight(landscape = false, boundsWidth = 2280, boundsHeight = 1080, topInset = 63)).isEqualTo(2217)
        assertThat(RotationHeightClamp.usableHeight(landscape = true, boundsWidth = 0, boundsHeight = 1080, topInset = 63)).isEqualTo(0)
    }

    @Test
    fun theAppKeepsAQuarterOrNinetySixDp() {
        // 25 % of 1017 = 254 > 96 dp = 252.
        assertThat(RotationHeightClamp.minAppHeight(1017, density)).isEqualTo(254)
        assertThat(RotationHeightClamp.maxImeHeight(1017, density)).isEqualTo(763)
        // A short screen: 96 dp is more than a quarter.
        assertThat(RotationHeightClamp.minAppHeight(600, density)).isEqualTo(252)
        assertThat(RotationHeightClamp.maxImeHeight(0, density)).isEqualTo(0)
    }

    @Test
    fun theNote10PortraitWindowIsClampedForTheLandscapeScreen() {
        // The r41 repro: 1,432 px of portrait window over 1,017 px of landscape screen left Chrome 0 px.
        assertThat(RotationHeightClamp.shouldClampAtRotation(windowVisible = true, windowHeight = 1432, maxImeHeight = 763)).isEqualTo(763)
        // The Saga's 10 % pane (1,020 px over ~1,006) and a tall keyboard alone too.
        assertThat(RotationHeightClamp.shouldClampAtRotation(true, 1020, 754)).isEqualTo(754)
    }

    @Test
    fun noClampWhenHiddenOrAlreadyFitting() {
        assertThat(RotationHeightClamp.shouldClampAtRotation(windowVisible = false, windowHeight = 1432, maxImeHeight = 763)).isNull()
        assertThat(RotationHeightClamp.shouldClampAtRotation(true, 544, 763)).isNull()
        assertThat(RotationHeightClamp.shouldClampAtRotation(true, 763, 763)).isNull()
        assertThat(RotationHeightClamp.shouldClampAtRotation(true, 1432, 0)).isNull()
    }

    @Test
    fun thePaneIsCappedToWhatTheKeyboardLeaves() {
        // Note10+ landscape: 763 - 439 = 324, the 30 % pane exactly (Chrome content 254 px in the clean runs).
        val cap = RotationHeightClamp.paneHeightCap(maxImeHeight = 763, keyboardHeight = 439, density = density)
        assertThat(cap).isEqualTo(324)
        assertThat(RotationHeightClamp.effectivePaneHeight(324, cap)).isEqualTo(324)
        // A taller setting is cut to the cap; a smaller one stays.
        assertThat(RotationHeightClamp.effectivePaneHeight(500, cap)).isEqualTo(324)
        assertThat(RotationHeightClamp.effectivePaneHeight(108, cap)).isEqualTo(108)
        // Portrait: 2217 usable, max 1663, keyboard 748: the 684 px pane is not touched.
        val portrait = RotationHeightClamp.paneHeightCap(RotationHeightClamp.maxImeHeight(2217, density), 748, density)
        assertThat(RotationHeightClamp.effectivePaneHeight(684, portrait)).isEqualTo(684)
    }

    @Test
    fun aCappedPaneKeepsItsFloorAndUnknownHeightsDoNotCap() {
        // A keyboard leaving under 96 dp: the pane keeps 96 dp (252 px).
        assertThat(RotationHeightClamp.paneHeightCap(maxImeHeight = 763, keyboardHeight = 700, density = density)).isEqualTo(252)
        assertThat(RotationHeightClamp.paneHeightCap(0, 439, density)).isEqualTo(0)
        assertThat(RotationHeightClamp.paneHeightCap(763, 0, density)).isEqualTo(0)
        assertThat(RotationHeightClamp.effectivePaneHeight(684, 0)).isEqualTo(684)
    }
}
