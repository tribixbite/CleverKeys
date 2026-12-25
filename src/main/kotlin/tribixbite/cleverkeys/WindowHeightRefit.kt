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
 * Not for a first show that comes before the window's first traversal (2026-12-24): the views are
 * attached to nothing then and the keyboard view does not know the navigation bar's inset, so the
 * height would be that much too small (760 px for 886 px on the Saga). The system sizes that show.
 *
 * Note10+ first show (2026-12-01, the 2.0 known issue "Samsung gesture navigation with the hint
 * off"): the same short window with no configuration change at all. The first measure of a new
 * IME window has no bottom inset yet (the window's insets arrive with its first relayout, and
 * Samsung's no-hint overlay sets the `navigation_bar_height` resource the keyboard falls back on
 * to 0), so the window is requested at 727 px. The relayout then delivers the 126 px navigation
 * bar inset (the bar with the hide-keyboard button, shown while a keyboard is up), the keyboard
 * view grows to hold it, but the platform measures it again in the same pass against the 727 px
 * frame it was just given, and the view's own layout request stops at its parents, which are
 * still marked for that first layout. Result: 853 px of content in a 727 px window, the bottom
 * padding cut off, the bottom key row at the screen edge under the system's bar, until
 * something else asked for a layout (1.4 to 4.6 s later in r42 to r44, by a typed key or a
 * rotation). So a change of the keyboard's system-bar insets arms the same check
 * ([onInsetsChanged]): the layout that follows it compares the window with its content.
 *
 * Armed by every configuration change and every change of the keyboard's system-bar insets; the
 * first layout of the shown window that holds its content ends it. A window that stays short (the
 * system will not make it taller: split screen, a content pane taller than the screen) is asked at
 * most [MAX_ATTEMPTS] times, so this can never loop. Without either change it does nothing: a
 * short window then is the system's call.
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

    /**
     * Will the next show set the window's height ([heightToSetBeforeShow] may return a value)?
     * Only after a configuration change made while hidden. The caller measures the input view at
     * the display's width only then: Minecraft landscape resize (Saga .83, 2026-12-19), that
     * measure ran on every show, and Minecraft re-shows the keyboard after every character. The
     * display's width (2282 px, the cutout left out) is not the IME window's (2400 px), and the
     * keyboard kept the key width of that measure, 118 px short of the window, until the next
     * real layout.
     */
    val wantsHeightBeforeShow: Boolean get() = changedWhileHidden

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
     * The keyboard view's system-bar insets changed (the navigation bar's height above all), with
     * or without a configuration change: the keyboard's height changed with them, so the next
     * shown layouts check that the window holds it. Unlike [onConfigurationChanged] this never
     * asks for a height set before the show: the window's old frame is of the same configuration.
     */
    fun onInsetsChanged() {
        armed = true
        attempts = 0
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
