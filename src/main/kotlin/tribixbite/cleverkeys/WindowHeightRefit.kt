package tribixbite.cleverkeys

/**
 * Lays the keyboard window out again when, after a configuration change, it comes up shorter
 * than its content (Saga r34, 2026-11-29). Pure: the service feeds it ([CleverKeysService]
 * `_windowRefit`, wiring pinned by `WindowHeightRefitWiringTest`).
 *
 * The case: the keyboard up in Chrome, rotate to landscape (Chrome hides it), rotate back to
 * portrait while it is hidden, show it again. Its window came back 760 px tall, the landscape
 * height, around 886 px of portrait content, so the bottom row was off screen and the Ctrl row
 * sat under the gesture bar (4/4 trials, r32 and r34). Hiding and showing it again fixed it.
 *
 * Why: the IME window is `WRAP_CONTENT` ([WindowLayoutUtils.updateSoftInputWindowLayoutParams]),
 * so its height is the one the window manager last laid it out at. A window hidden through a
 * rotation keeps the frame of its last shown layout (the landscape one, with the new width). On
 * the next show the system's `ViewRootImpl` measures the content again against that frame when
 * the relayout reports a new configuration (`performTraversals`: `getRootMeasureSpec(mHeight, …)`
 * after `relayoutWindow`), the content is clipped to 760 px, and the window then holds exactly
 * what was measured. Nothing asked for another layout until the next hide and show. The keyboard
 * view itself had the portrait rows (164 px on the Saga), so the configuration was current; only
 * the window's height was stale. A new layout request measures against the display size again
 * and resizes the window to the content.
 *
 * Saga r35 (6 of 31 trials, 2026-11-30): the same rotation while hidden, then the keyboard shown
 * in ANOTHER app (Settings search). The layout fix above ran (its line is logged in good and bad
 * trials alike) and the window and its buffer ended right (886 px, frame top 1514), yet the
 * keyboard was drawn 126 px low: SurfaceFlinger had the `insets_animation` leash at y = 1640 =
 * 2400 − 760. The system starts the IME's show animation from the frame the window has when it
 * first draws (the stale 760 px one); the new layout came a frame later, while that animation (and
 * the app's control of the IME leash) was already running, and the leash kept the old position.
 * So for a configuration change made while the keyboard was hidden, the window's height is now set
 * BEFORE the window is shown ([heightToSetBeforeShow], from the service's `onWindowShown`, which
 * runs before `mWindow.show()`): the content is measured for the new configuration and the window's
 * layout height is set to exactly that, so the first frame, and the show animation started from it,
 * already have the right height. The window goes back to `WRAP_CONTENT` after its first shown
 * layout ([releaseHeightAfterLayout]) or a hide ([releaseHeightOnHide]), so later content changes
 * (a pane, the suggestion strip) size it as before.
 *
 * Armed by every configuration change; the first layout of the shown window that holds its
 * content ends it. A window that stays short (the system will not make it taller: split screen, a
 * content pane taller than the screen) is asked at most [MAX_ATTEMPTS] times, so this can never
 * loop. Without a configuration change it does nothing: a short window then is the system's call.
 */
class WindowHeightRefit {

    private var armed = false
    private var attempts = 0

    /** A configuration change came while the keyboard was hidden, and it has not been shown since. */
    private var changedWhileHidden = false

    /** The window's layout height is set to an exact value ([heightToSetBeforeShow]) until released. */
    private var heightSet = false

    /** The window's height at its last layout while shown, in px; 0 before the first one. */
    var lastShownWindowHeight = 0
        private set

    /** True while the layouts after the last configuration change are being checked. */
    val isArmed: Boolean get() = armed

    /** True while the window's height is held at the value [heightToSetBeforeShow] returned. */
    val isHeightSet: Boolean get() = heightSet

    /**
     * Any configuration change (a rotation above all), shown or hidden: check the next show.
     * [windowVisible] false: the keyboard was hidden, so its next show also gets its height set
     * before the window is shown ([heightToSetBeforeShow]).
     */
    fun onConfigurationChanged(windowVisible: Boolean = true) {
        armed = true
        attempts = 0
        if (!windowVisible) changedWhileHidden = true
    }

    /**
     * The keyboard is about to be shown (before its window is). After a configuration change made
     * while it was hidden, returns the exact height to give the window now: [wantedHeight], the
     * content measured for the new configuration, when the window's height from its last layout
     * ([windowHeight]) differs from it. Null otherwise (nothing changed while hidden, nothing
     * measured, or the window already fits). Asked once per such change.
     */
    fun heightToSetBeforeShow(wantedHeight: Int, windowHeight: Int): Int? {
        if (!changedWhileHidden) return null
        changedWhileHidden = false
        if (!armed || wantedHeight <= 0 || windowHeight == wantedHeight) return null
        heightSet = true
        return wantedHeight
    }

    /**
     * After a layout of the IME window: true when the caller must give the window back its
     * `WRAP_CONTENT` height, which is once the shown window has had its first layout at the height
     * set before the show.
     */
    fun releaseHeightAfterLayout(windowVisible: Boolean): Boolean {
        if (!heightSet || !windowVisible) return false
        heightSet = false
        return true
    }

    /**
     * One layout of the IME window: while it is shown ([windowVisible]), its [windowHeight] is the
     * height a later hidden-window check reports as the old one ([oldHeightForLog]).
     */
    fun onWindowLayout(windowVisible: Boolean, windowHeight: Int) {
        if (windowVisible && windowHeight > 0) lastShownWindowHeight = windowHeight
    }

    /**
     * The window's height before [heightToSetBeforeShow] changes it, for the log: [windowHeightNow],
     * or, when the hidden window reads 0 (Note10+ r37 logged "Window 0 px from before a
     * configuration change"), the height of its last shown layout; 0 when there was none.
     */
    fun oldHeightForLog(windowHeightNow: Int): Int =
        if (windowHeightNow > 0) windowHeightNow else lastShownWindowHeight

    /** The window was hidden: true when its height was still set and must go back to `WRAP_CONTENT`. */
    fun releaseHeightOnHide(): Boolean {
        if (!heightSet) return false
        heightSet = false
        return true
    }

    /**
     * One layout pass of the IME window.
     *
     * @param windowVisible whether the keyboard window is shown (a hidden window's layouts say
     *   nothing about the height it will be shown at)
     * @param wantedHeight the height the shown input view's content needs, in px (0 while no
     *   content is installed yet)
     * @param actualHeight the height the input view was given, in px
     * @return true when the caller must request a new layout of the input view
     */
    fun onLayout(windowVisible: Boolean, wantedHeight: Int, actualHeight: Int): Boolean {
        if (!armed || !windowVisible || wantedHeight <= 0) return false
        if (actualHeight >= wantedHeight) {
            armed = false
            return false
        }
        if (attempts >= MAX_ATTEMPTS) {
            armed = false
            return false
        }
        attempts++
        return true
    }

    companion object {
        /** New layouts asked for after one configuration change, at most. */
        const val MAX_ATTEMPTS = 2

        /**
         * The height a vertical column (the input view container: suggestion strip over the
         * keyboard) needs: its padding plus its shown children's measured heights with margins.
         * Measured in a window too short, the column clips its own height but its children keep
         * theirs, so their sum is the height the window must hold.
         */
        @JvmStatic
        fun columnHeight(paddingTop: Int, paddingBottom: Int, childHeights: List<Int>): Int =
            paddingTop + paddingBottom + childHeights.sum()
    }
}
