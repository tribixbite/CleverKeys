package tribixbite.cleverkeys.ml.gesture

/**
 * The privacy fence of recorded gesture sessions (Swipe Debug screen,
 * `docs/specs/swipe-playground.md` § Recorded sessions): a press is traced, and a finished trace
 * leaves the IME, only while ALL hold.
 *
 *  1. Debug mode is on. The Swipe Debug screen turns it on only while it is visible (I-1), so
 *     every ordinary keyboard use fails here.
 *  2. The bound editor belongs to this app (its own test field): the same second fence as
 *     `PlaygroundTraceRecorder` and `DebugLoggingManager.sendDebugLog`. A stale or spoofed debug
 *     flag must never trace what the user types into another app. An editor with no package
 *     (none bound, or a field that reports none) fails closed.
 *  3. That editor is neither a password field nor one that asks for no personalized learning.
 *     In split screen this app's own settings are edited while the debug screen is visible
 *     (audit M-16).
 *
 * Callers: `CleverKeysService.isGestureTraceRecording`, read at touch-down
 * (`Keyboard2View.gestureTraceActive` → `Pointers.onTouchDown`) and again at release
 * (`Keyboard2View.onGestureTraced`). Pure, so the decision is pinned by `GestureTraceFenceTest`.
 */
object GestureTraceFence {

    /**
     * @param debugMode the IME's debug mode (`DebugLoggingManager.isDebugMode`)
     * @param editorPackage the bound editor's package (`EditorInfo.packageName`), null when unknown
     * @param ownPackage this app's package name
     * @param isPasswordField the editor hides what is typed (`SuggestionBar.isPasswordField`)
     * @param noPersonalizedLearning the editor sets `IME_FLAG_NO_PERSONALIZED_LEARNING`
     */
    fun isRecording(
        debugMode: Boolean,
        editorPackage: String?,
        ownPackage: String,
        isPasswordField: Boolean = false,
        noPersonalizedLearning: Boolean = false,
    ): Boolean =
        debugMode && editorPackage != null && editorPackage == ownPackage &&
            !isPasswordField && !noPersonalizedLearning
}
