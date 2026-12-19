package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * [WindowHeightRefit]: after a configuration change, the first layouts of the shown keyboard
 * window check that the window is as tall as its content, and ask for one more layout when it is
 * not (Saga r34, 2026-11-29: rotated back to portrait while hidden, the keyboard came back in a
 * 760 px window, the landscape height, with its content 886 px tall; the bottom row was off
 * screen and the Ctrl row sat under the gesture bar).
 */
class WindowHeightRefitTest {

    /**
     * Minecraft landscape resize (Saga .83, 2026-12-19): the service measures the input view at
     * the display's width before a show only when this says so, i.e. only after a configuration
     * change made while hidden, and only for the one show after it.
     */
    @Test
    fun onlyAConfigurationChangeWhileHiddenWantsAHeightBeforeTheNextShow() {
        val refit = WindowHeightRefit()
        assertThat(refit.wantsHeightBeforeShow).isFalse()
        refit.onConfigurationChanged(windowVisible = true)
        assertThat(refit.wantsHeightBeforeShow).isFalse()
        refit.onConfigurationChanged(windowVisible = false)
        assertThat(refit.wantsHeightBeforeShow).isTrue()
        refit.heightToSetBeforeShow(wantedHeight = 700, windowHeight = 600)
        assertThat(refit.wantsHeightBeforeShow).isFalse()
    }

    /** The Saga numbers: portrait content 886 px, window left at the landscape 760 px. */
    private val wanted = 886
    private val stale = 760

    @Test
    fun aWindowLeftAtTheOldHeightAfterAConfigurationChangeIsLaidOutAgain() {
        val refit = WindowHeightRefit()
        refit.onConfigurationChanged()
        assertThat(refit.onLayout(windowVisible = true, wantedHeight = wanted, actualHeight = stale)).isTrue()
        // The new layout fits: done, and nothing more is asked.
        assertThat(refit.onLayout(windowVisible = true, wantedHeight = wanted, actualHeight = wanted)).isFalse()
        assertThat(refit.isArmed).isFalse()
        assertThat(refit.onLayout(windowVisible = true, wantedHeight = wanted, actualHeight = stale)).isFalse()
    }

    @Test
    fun layoutsWhileTheWindowIsHiddenDoNotCount() {
        val refit = WindowHeightRefit()
        refit.onConfigurationChanged()
        // The rotation happens while the keyboard is hidden; the hidden window's layouts say
        // nothing about the height it will be shown at.
        assertThat(refit.onLayout(windowVisible = false, wantedHeight = 0, actualHeight = 0)).isFalse()
        assertThat(refit.onLayout(windowVisible = false, wantedHeight = wanted, actualHeight = wanted)).isFalse()
        assertThat(refit.isArmed).isTrue()
        // Shown later in the stale window: laid out again.
        assertThat(refit.onLayout(windowVisible = true, wantedHeight = wanted, actualHeight = stale)).isTrue()
    }

    @Test
    fun aShownWindowWithNoContentYetDoesNotEndTheCheck() {
        val refit = WindowHeightRefit()
        refit.onConfigurationChanged()
        // The input view is installed after the window is reported shown: an empty pass is not a fit.
        assertThat(refit.onLayout(windowVisible = true, wantedHeight = 0, actualHeight = 0)).isFalse()
        assertThat(refit.isArmed).isTrue()
        assertThat(refit.onLayout(windowVisible = true, wantedHeight = wanted, actualHeight = stale)).isTrue()
    }

    @Test
    fun withoutAConfigurationChangeNothingIsAsked() {
        // A window shorter than its content for another reason (split screen, a content pane
        // taller than the screen) is left to the system: only a configuration change or a
        // change of the keyboard's insets arms this.
        val refit = WindowHeightRefit()
        assertThat(refit.onLayout(windowVisible = true, wantedHeight = wanted, actualHeight = stale)).isFalse()
    }

    // ── Note10+ first show: the navigation bar inset arrives after the window was sized ────────

    /**
     * Samsung gesture navigation with the hint off, first show after the keyboard's process
     * started (r42 to r44, 2026-12-01): no configuration change, the window requested at 727 px
     * (105 px strip + 622 px of keys, no inset yet), then the 126 px navigation bar inset arrives
     * and the content is 853 px in the 727 px window. The inset change arms the check.
     */
    @Test
    fun aWindowSizedBeforeItsNavigationBarInsetArrivedIsLaidOutAgain() {
        val refit = WindowHeightRefit()
        // The first measure, without the inset: the window fits and nothing is armed.
        assertThat(refit.onLayout(windowVisible = true, wantedHeight = 727, actualHeight = 727)).isFalse()
        refit.onInsetsChanged()
        assertThat(refit.isArmed).isTrue()
        assertThat(refit.onLayout(windowVisible = true, wantedHeight = 853, actualHeight = 727)).isTrue()
        // The new layout holds the content: done.
        assertThat(refit.onLayout(windowVisible = true, wantedHeight = 853, actualHeight = 853)).isFalse()
        assertThat(refit.isArmed).isFalse()
        assertThat(refit.onLayout(windowVisible = true, wantedHeight = 853, actualHeight = 727)).isFalse()
    }

    @Test
    fun anInsetChangeWhileHiddenIsCheckedAtTheNextShownLayoutAndSetsNoHeightBeforeTheShow() {
        val refit = WindowHeightRefit()
        refit.onInsetsChanged()
        assertThat(refit.onLayout(windowVisible = false, wantedHeight = 853, actualHeight = 727)).isFalse()
        // Not a configuration change made while hidden: the old frame is of the same configuration.
        assertThat(refit.heightToSetBeforeShow(wantedHeight = 853, windowHeight = 727)).isNull()
        assertThat(refit.isHeightSet).isFalse()
        assertThat(refit.onLayout(windowVisible = true, wantedHeight = 853, actualHeight = 727)).isTrue()
    }

    @Test
    fun anInsetChangeStartsAFreshBoundedCheck() {
        val refit = WindowHeightRefit()
        refit.onConfigurationChanged()
        repeat(WindowHeightRefit.MAX_ATTEMPTS) { refit.onLayout(true, wanted, stale) }
        assertThat(refit.onLayout(true, wanted, stale)).isFalse()
        refit.onInsetsChanged()
        val asked = (1..10).count { refit.onLayout(windowVisible = true, wantedHeight = wanted, actualHeight = stale) }
        assertThat(asked).isEqualTo(WindowHeightRefit.MAX_ATTEMPTS)
        assertThat(refit.isArmed).isFalse()
    }

    @Test
    fun aWindowThatStaysShortIsAskedABoundedNumberOfTimes() {
        val refit = WindowHeightRefit()
        refit.onConfigurationChanged()
        val asked = (1..10).count { refit.onLayout(windowVisible = true, wantedHeight = wanted, actualHeight = stale) }
        assertThat(asked).isEqualTo(WindowHeightRefit.MAX_ATTEMPTS)
        assertThat(refit.isArmed).isFalse()
    }

    @Test
    fun eachConfigurationChangeStartsAFreshCheck() {
        val refit = WindowHeightRefit()
        refit.onConfigurationChanged()
        repeat(WindowHeightRefit.MAX_ATTEMPTS) { refit.onLayout(true, wanted, stale) }
        assertThat(refit.onLayout(true, wanted, stale)).isFalse()
        refit.onConfigurationChanged()
        assertThat(refit.onLayout(true, wanted, stale)).isTrue()
    }

    @Test
    fun aWindowAtLeastAsTallAsItsContentFitsAtOnce() {
        val refit = WindowHeightRefit()
        refit.onConfigurationChanged()
        // The visible rotation (the system re-shows the keyboard itself) normally fits at once.
        assertThat(refit.onLayout(windowVisible = true, wantedHeight = 760, actualHeight = 760)).isFalse()
        assertThat(refit.isArmed).isFalse()
    }

    @Test
    fun theWantedHeightOfAColumnIsItsChildrenAndPadding() {
        // The container: the 105 px suggestion strip over the 781 px keyboard, no padding. Measured
        // inside a 760 px window, LinearLayout clips its own height to 760 but its children keep
        // theirs, so their sum is what the window must hold.
        assertThat(WindowHeightRefit.columnHeight(paddingTop = 0, paddingBottom = 0, listOf(105, 781))).isEqualTo(wanted)
        assertThat(WindowHeightRefit.columnHeight(paddingTop = 4, paddingBottom = 6, listOf(100))).isEqualTo(110)
        assertThat(WindowHeightRefit.columnHeight(paddingTop = 0, paddingBottom = 0, emptyList())).isEqualTo(0)
    }

    // ── Saga r35: the height is set before the window is shown ────────────────────────────────

    /**
     * Rotated while hidden, shown in another app: the window gets the content's height before it
     * is shown, so the system's show animation starts from the right frame; after its first shown
     * layout it goes back to WRAP_CONTENT.
     */
    @Test
    fun aChangeWhileHiddenSetsTheHeightBeforeTheShowAndReleasesItAfterTheFirstLayout() {
        val refit = WindowHeightRefit()
        refit.onConfigurationChanged(windowVisible = false)
        assertThat(refit.heightToSetBeforeShow(wantedHeight = wanted, windowHeight = stale)).isEqualTo(wanted)
        assertThat(refit.isHeightSet).isTrue()
        // Hidden layouts do not release it; the first shown one does, once.
        assertThat(refit.releaseHeightAfterLayout(windowVisible = false)).isFalse()
        assertThat(refit.onLayout(windowVisible = true, wantedHeight = wanted, actualHeight = wanted)).isFalse()
        assertThat(refit.releaseHeightAfterLayout(windowVisible = true)).isTrue()
        assertThat(refit.releaseHeightAfterLayout(windowVisible = true)).isFalse()
        assertThat(refit.isHeightSet).isFalse()
    }

    /** A change made while the keyboard was shown keeps the old path: no height set at the next show. */
    @Test
    fun aChangeWhileShownSetsNoHeightBeforeTheNextShow() {
        val refit = WindowHeightRefit()
        refit.onConfigurationChanged(windowVisible = true)
        assertThat(refit.heightToSetBeforeShow(wanted, stale)).isNull()
        assertThat(refit.isHeightSet).isFalse()
        // The layout fix still runs for it.
        assertThat(refit.onLayout(true, wanted, stale)).isTrue()
    }

    /** The Saga sequence: rotated while shown (Chrome hides it), rotated back while hidden. */
    @Test
    fun aChangeWhileHiddenAfterOneWhileShownSetsTheHeight() {
        val refit = WindowHeightRefit()
        refit.onConfigurationChanged(windowVisible = true)
        refit.onConfigurationChanged(windowVisible = false)
        assertThat(refit.heightToSetBeforeShow(wanted, stale)).isEqualTo(wanted)
    }

    /** Asked once per change; a window already at the content's height, or nothing measured, sets nothing. */
    @Test
    fun theHeightIsSetOnlyWhenItDiffersAndOnlyOnce() {
        val refit = WindowHeightRefit()
        refit.onConfigurationChanged(windowVisible = false)
        assertThat(refit.heightToSetBeforeShow(wanted, wanted)).isNull()
        assertThat(refit.heightToSetBeforeShow(wanted, stale)).isNull()  // already asked for this change

        val unmeasured = WindowHeightRefit()
        unmeasured.onConfigurationChanged(windowVisible = false)
        assertThat(unmeasured.heightToSetBeforeShow(0, stale)).isNull()

        // Landscape content shown in a window left at the portrait height: set too (exact, both ways).
        val toLandscape = WindowHeightRefit()
        toLandscape.onConfigurationChanged(windowVisible = false)
        assertThat(toLandscape.heightToSetBeforeShow(wantedHeight = 544, windowHeight = 886)).isEqualTo(544)
    }

    /** A hide before the first shown layout gives the window its WRAP_CONTENT height back. */
    @Test
    fun aHideReleasesASetHeight() {
        val refit = WindowHeightRefit()
        refit.onConfigurationChanged(windowVisible = false)
        refit.heightToSetBeforeShow(wanted, stale)
        assertThat(refit.releaseHeightOnHide()).isTrue()
        assertThat(refit.releaseHeightOnHide()).isFalse()
        assertThat(refit.releaseHeightAfterLayout(windowVisible = true)).isFalse()
    }

    /**
     * Note10+ r37: the hidden window read 0, so the log said "Window 0 px from before a configuration
     * change". The old height reported is the window's height now, else that of its last shown layout.
     */
    @Test
    fun theOldHeightLoggedIsTheLastShownOneWhenTheHiddenWindowReadsZero() {
        val refit = WindowHeightRefit()
        assertThat(refit.oldHeightForLog(0)).isEqualTo(0)
        refit.onWindowLayout(windowVisible = true, windowHeight = stale)
        refit.onWindowLayout(windowVisible = false, windowHeight = 0) // hidden layouts do not count
        assertThat(refit.lastShownWindowHeight).isEqualTo(stale)
        assertThat(refit.oldHeightForLog(0)).isEqualTo(stale)
        assertThat(refit.oldHeightForLog(wanted)).isEqualTo(wanted)
    }
}
