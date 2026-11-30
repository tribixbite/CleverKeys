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
 * Armed by every configuration change; the first layout of the shown window that holds its
 * content ends it. A window that stays short (the system will not make it taller: split screen, a
 * content pane taller than the screen) is asked at most [MAX_ATTEMPTS] times, so this can never
 * loop. Without a configuration change it does nothing: a short window then is the system's call.
 */
class WindowHeightRefit {

    private var armed = false
    private var attempts = 0

    /** True while the layouts after the last configuration change are being checked. */
    val isArmed: Boolean get() = armed

    /** Any configuration change (a rotation above all), shown or hidden: check the next show. */
    fun onConfigurationChanged() {
        armed = true
        attempts = 0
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
