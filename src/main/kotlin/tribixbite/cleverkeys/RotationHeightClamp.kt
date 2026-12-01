package tribixbite.cleverkeys

/**
 * How tall the keyboard window may be on a screen, so the app above it keeps a usable height
 * (N1, r40/r41 2026-11-30). Pure: the service feeds it ([CleverKeysService] `_rotationClamp*`,
 * wiring pinned by `RotationHeightClampWiringTest`).
 *
 * The bug: Chrome textarea, clipboard pane open, rotate to landscape. The window manager lays the
 * rotated screen out with the keyboard window at the height it last asked for, the PORTRAIT one
 * (Note10+: 1,432 px with a 30 % pane; Saga: about 1,350 px), clipped to the landscape screen
 * (1,017 px below the status bar), until the keyboard's own first rotated layout and draw reach
 * it. When that draw came after Chrome's (Saga: 67-74 ms against Chrome's 32-34 ms; clean runs
 * drew at 26 ms), Chrome laid its page out 0 px tall (`Ignoring invalid surface size 2282x0`),
 * blurred it and deactivated its InputConnection while its view stayed the served one; the
 * rotation show guard then brought the keyboard back over a page that drops every edit. A 10 %
 * pane (1,020 px portrait on the Saga) and a 40 % keyboard alone did it too, more rarely.
 *
 * Two parts use this policy:
 *  - at a rotation while shown, the service gives the window an exact height no taller than
 *    [maxImeHeight] of the NEW screen and lets that layout reach the window manager before the
 *    input restart and the configuration refresh run ([shouldClampAtRotation]);
 *  - after every shown layout, an open content pane is capped so the keyboard and the pane fit
 *    the same height ([paneHeightCap]).
 */
object RotationHeightClamp {

    /** The app keeps at least this much of the usable height, in dp ... */
    const val MIN_APP_DP = 96f

    /** ... and at least this fraction of it, whichever is larger. */
    const val MIN_APP_FRACTION = 0.25f

    /**
     * A capped content pane keeps at least this height, in dp: the landscape pane's search row
     * and one full 48 dp entry (CLAUDE.md testing policy, Seeker 2026-10-06). A user's own smaller
     * pane setting stays smaller.
     */
    const val PANE_FLOOR_DP = 96f

    /**
     * The height the screen gives windows below the status bar: the larger side in portrait, the
     * smaller in landscape. Taking the side from [landscape] keeps a bounds read that has not yet
     * followed the rotation from handing back the old orientation's height. [topInset] is the
     * status bar (and cutout) height. 0 when the bounds are unknown.
     */
    fun usableHeight(landscape: Boolean, boundsWidth: Int, boundsHeight: Int, topInset: Int): Int {
        if (boundsWidth <= 0 || boundsHeight <= 0) return 0
        val side = if (landscape) minOf(boundsWidth, boundsHeight) else maxOf(boundsWidth, boundsHeight)
        return (side - topInset.coerceAtLeast(0)).coerceAtLeast(0)
    }

    /** The height the app keeps on a screen of [usableHeight] px: [MIN_APP_DP] or [MIN_APP_FRACTION]. */
    fun minAppHeight(usableHeight: Int, density: Float): Int =
        maxOf(MIN_APP_DP * density, usableHeight * MIN_APP_FRACTION).toInt()

    /** The tallest the keyboard window may be on a screen of [usableHeight] px; 0 when unknown. */
    fun maxImeHeight(usableHeight: Int, density: Float): Int {
        if (usableHeight <= 0) return 0
        return (usableHeight - minAppHeight(usableHeight, density)).coerceAtLeast(0)
    }

    /**
     * The exact height to give the window at a rotation, or null to leave it alone: only when it
     * is shown ([windowVisible]) and its height now ([windowHeight], the old orientation's) is
     * taller than [maxImeHeight] allows on the new screen.
     */
    fun shouldClampAtRotation(windowVisible: Boolean, windowHeight: Int, maxImeHeight: Int): Int? {
        if (!windowVisible || maxImeHeight <= 0 || windowHeight <= maxImeHeight) return null
        return maxImeHeight
    }

    /**
     * The tallest an open content pane may be when the keyboard below it is [keyboardHeight] px:
     * what [maxImeHeight] leaves, but never under [PANE_FLOOR_DP] (a keyboard that tall leaves the
     * app less than its minimum rather than a pane with no room for an entry). 0 (no cap) when
     * either height is unknown.
     */
    fun paneHeightCap(maxImeHeight: Int, keyboardHeight: Int, density: Float): Int {
        if (maxImeHeight <= 0 || keyboardHeight <= 0) return 0
        return maxOf(maxImeHeight - keyboardHeight, (PANE_FLOOR_DP * density).toInt())
    }

    /** The pane height to use: the setting's [percentHeight], under [cap] when there is one (> 0). */
    fun effectivePaneHeight(percentHeight: Int, cap: Int): Int =
        if (cap > 0 && percentHeight > cap) cap else percentHeight
}
