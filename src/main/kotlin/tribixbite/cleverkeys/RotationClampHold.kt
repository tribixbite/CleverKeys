package tribixbite.cleverkeys

/**
 * How long the rotation's exact window height ([RotationHeightClamp.shouldClampAtRotation]) stays
 * on the keyboard window (N1 residual, r42 2026-12-01). Pure and single-threaded; the service
 * drives it from the main thread (wiring pinned by `RotationHeightClampWiringTest`).
 *
 * r42 set the clamp before the input restart and "released it after the restart". The restart
 * itself already released it: `InputMethodService.resetStateForNewConfiguration` re-creates the
 * root view and shows the window again, and the show runs `updateFullscreenMode`, whose
 * `onConfigureWindow` (and the service's own `updateSoftInputWindowLayoutParams`) put the window
 * back to `WRAP_CONTENT`. The restart's input view start then reopened the pane at the landscape
 * setting (Saga .83 r42: `switchToContentPaneMode: height=324` in every pane run) because the pane
 * cap had been dropped at the rotation and comes only from a later shown layout (252 px, logged
 * 150-200 ms later). For that layout the keyboard window was 565 + 324 = 889 px, taller than the
 * 859 px Chrome's page has in landscape on that phone: the 0 px page N1 is about.
 *
 * The phases:
 * - [onClamped]: the window got its exact height at the rotation; the layouts that follow still
 *   hold the old orientation's views ([Phase.BEFORE_RESTART]: no refit, no pane cap from them).
 * - [onRestartDone]: the input restart ran. Shown: the exact height is put back
 *   ([Action.REASSERT]) and held until the first layout of the new views ([Phase.AFTER_RESTART]).
 *   Hidden (the app hid the keyboard meanwhile): nothing left to protect ([Action.RELEASE]).
 * - [onShownLayout]: that first layout measured the new keyboard, so the pane cap can be set; the
 *   cap goes in first and the release after it ([Action.CAP_THEN_RELEASE], [Phase.RELEASING]).
 * - [onReleased]: the window is `WRAP_CONTENT` again, at keyboard + capped pane.
 * - [onHiddenOrExpired]: the window was hidden, or [MAX_HOLD_MS] passed without a shown layout:
 *   release at once, so a stale exact height never reaches a later show.
 */
class RotationClampHold {

    /** Where the hold is; [Phase.NONE] when no exact height is on the window. */
    enum class Phase {
        /** No rotation clamp on the window. */
        NONE,

        /** Clamped at the rotation; the restart (posted) has not run. Layouts hold the old views. */
        BEFORE_RESTART,

        /** The restart ran with the window shown; the exact height was put back. */
        AFTER_RESTART,

        /** The pane cap was handed over; the release is posted behind it. */
        RELEASING,
    }

    /** What the service does with the window's height after a step. */
    enum class Action {
        /** Nothing. */
        NONE,

        /** Set the exact clamped height on the window again (the restart reset it). */
        REASSERT,

        /** Cap the open pane for the measured keyboard, then (posted after it) release. */
        CAP_THEN_RELEASE,

        /** Put the window back to `WRAP_CONTENT` now. */
        RELEASE,
    }

    /** The current phase. */
    var phase: Phase = Phase.NONE
        private set

    /** True while an exact rotation height is (or is about to stay) on the window. */
    val isHeld: Boolean get() = phase != Phase.NONE

    /** The window got its exact height at a rotation (before the posted restart). */
    fun onClamped() {
        phase = Phase.BEFORE_RESTART
    }

    /**
     * The posted input restart and configuration refresh ran; [windowVisible] is the window's
     * state after them. Only a hold still before its restart acts.
     */
    fun onRestartDone(windowVisible: Boolean): Action {
        if (phase != Phase.BEFORE_RESTART) return Action.NONE
        return if (windowVisible) {
            phase = Phase.AFTER_RESTART
            Action.REASSERT
        } else {
            phase = Phase.NONE
            Action.RELEASE
        }
    }

    /**
     * A layout of the shown window. Before the restart it holds the old views (nothing to do);
     * after it, the new keyboard is measured: cap the pane, then release.
     */
    fun onShownLayout(): Action {
        if (phase != Phase.AFTER_RESTART) return Action.NONE
        phase = Phase.RELEASING
        return Action.CAP_THEN_RELEASE
    }

    /** The window went back to `WRAP_CONTENT`. */
    fun onReleased() {
        phase = Phase.NONE
    }

    /** The window was hidden, or [MAX_HOLD_MS] passed: release now if anything is held. */
    fun onHiddenOrExpired(): Action {
        if (phase == Phase.NONE) return Action.NONE
        phase = Phase.NONE
        return Action.RELEASE
    }

    companion object {
        /**
         * The longest the exact height stays without the layout that ends it. The restart and its
         * first layout take ~50-130 ms (Saga .83, Note10+ r42); a second covers a slow device
         * without leaving a short window up for long.
         */
        const val MAX_HOLD_MS = 1_000L
    }
}
