package tribixbite.cleverkeys

/**
 * Carries what the keyboard held at a rotation — a latched or locked Shift, caps lock, Ctrl, Alt,
 * Fn — to the keyboard shown after it (maintainer report 2026-11-22: Shift and Ctrl were gone
 * after every rotation). Any other configuration change restarts the keyboard the same way and
 * is carried the same way (2026-11-23: the system's dark mode, a font size, a resize).
 *
 * A rotation resets the keyboard view, which drops every modifier ([Keyboard2View.reset]), two or
 * three times: the IME's own restart for the new configuration (`onStartInputView`), the
 * configuration refresh right after it, and, in an app that recreates its window on rotation, the
 * new window's input start a few hundred milliseconds later. [heldFor] therefore offers the same
 * state to every reset in the window, not only the first.
 *
 * Never more than that: the carry is for the field the keyboard was over at the rotation (same
 * app and field id), it ends [WINDOW_MS] after the rotation (but see the app's hide below), at the user's first touch on the
 * keyboard ([onUserInput]: from then on the keyboard shows what they set), when input starts in
 * another app ([onStartInput]) and at teardown ([cancel]). A field that is not the rotated one —
 * the platform's fallback connection while a window is recreated, another field focused first —
 * gets nothing but does not end the carry, so the rotated field still gets it when it is bound.
 *
 * An app that hides the keyboard at the rotation and keeps it hidden (Chrome: Pixel 8 Pro, release
 * r31 at 856786f70, 2026-11-29; it keeps its window, so [RotationShowGuard] leaves its hide alone)
 * has the user tap the field to bring the keyboard back, often more than [WINDOW_MS] later, through
 * a new input view start. The maintainer's call: the latch survives that. So a hide inside the
 * window that the user did not make ([onWindowHidden]) keeps the carry for [HIDDEN_WINDOW_MS],
 * until the keyboard is next shown ([onWindowShown]): over the rotated field, the resets of that
 * show get the modifiers for the ordinary [WINDOW_MS] from it; over any other field the carry
 * ends. The user's own hide (Back, the hide_keyboard key, the tile), a hardware key typed
 * meanwhile ([onUserInput]) and input in another app end it as before. Only the first hide after
 * the rotation is extended: a hide after the keyboard came back is not the rotation's.
 *
 * Pure and single-threaded: the service drives it from the main thread with
 * `SystemClock.uptimeMillis()`. [T] is the held state ([Pointers.HeldModifier]s in the service).
 */
class RotationModifierCarry<T : Any> {

    /** Where a carry is in its life; see the class comment. */
    private enum class Phase {
        /** Right after the configuration change: its resets get the modifiers. */
        ROTATED,

        /** The app hid the keyboard at the rotation: waiting for the next show. */
        HIDDEN,

        /** Shown again after [HIDDEN]: that show's resets get the modifiers. */
        RESHOWN,
    }

    private class Carried<T>(val editor: EditorRef, val held: T, var deadlineMs: Long) {
        var phase = Phase.ROTATED

        fun isFor(other: EditorRef?): Boolean =
            other != null && other.packageName == editor.packageName && other.fieldId == editor.fieldId
    }

    private var carried: Carried<T>? = null

    /** Whether a rotation's modifiers are still on offer. */
    val isArmed: Boolean get() = carried != null

    /** The carry, or null once its deadline has passed at [nowMs] (which also ends it). */
    private fun live(nowMs: Long): Carried<T>? {
        val c = carried ?: return null
        if (nowMs > c.deadlineMs) {
            carried = null
            return null
        }
        return c
    }

    /**
     * The configuration (the orientation, the system's dark mode …) changed at [nowMs] with the
     * keyboard over [editor] holding [held] (null: nothing latched or locked). Replaces any earlier
     * carry; nothing held, or no editor, arms nothing. While a carry waits for the keyboard to be
     * shown again ([Phase.HIDDEN]) the change leaves it alone: the hidden keyboard holds nothing
     * the user set since, and the app's hide has already happened, so a fresh short carry would
     * expire before the user taps the field (rotating back while the keyboard is down).
     */
    fun onConfigurationChanged(editor: EditorRef?, held: T?, nowMs: Long) {
        if (live(nowMs)?.phase == Phase.HIDDEN) return
        carried = if (editor != null && held != null) Carried(editor, held, nowMs + WINDOW_MS) else null
    }

    /**
     * What to put back after a reset of the keyboard over [editor] at [nowMs], or null. The carry
     * stays armed for later resets until its window passes.
     */
    fun heldFor(editor: EditorRef?, nowMs: Long): T? {
        val c = live(nowMs) ?: return null
        return if (c.isFor(editor)) c.held else null
    }

    /**
     * The keyboard window was hidden at [nowMs]; [byUser] is true for the user's own hide. The
     * user's hide ends the carry. The first other hide inside the rotation's window is the app's
     * (Chrome hides the keyboard at the rotation) and keeps the carry for [HIDDEN_WINDOW_MS],
     * until the next show; any later hide leaves the deadline as it is.
     */
    fun onWindowHidden(byUser: Boolean, nowMs: Long) {
        val c = live(nowMs) ?: return
        if (byUser) {
            carried = null
            return
        }
        if (c.phase == Phase.ROTATED) {
            c.phase = Phase.HIDDEN
            c.deadlineMs = nowMs + HIDDEN_WINDOW_MS
        }
    }

    /**
     * The keyboard window was shown at [nowMs] over [editor] (the field its input view was last
     * started for). After the app's hide: over the rotated field, the resets of this show get the
     * modifiers for [WINDOW_MS] more (the input view start that restored them came just before);
     * over another field the carry ends. Any other show changes nothing.
     */
    fun onWindowShown(editor: EditorRef?, nowMs: Long) {
        val c = live(nowMs) ?: return
        if (c.phase != Phase.HIDDEN) return
        if (!c.isFor(editor)) {
            carried = null
            return
        }
        c.phase = Phase.RESHOWN
        c.deadlineMs = nowMs + WINDOW_MS
    }

    /** Input started for [packageName]: another app's input ends the carry. */
    fun onStartInput(packageName: String?) {
        val c = carried ?: return
        if (packageName != c.editor.packageName) carried = null
    }

    /** The user touched the keyboard: what it shows now is theirs. */
    fun onUserInput() {
        carried = null
    }

    /** Teardown. */
    fun cancel() {
        carried = null
    }

    companion object {
        /**
         * How long after the rotation its resets are still the rotation's. An app's relaunch
         * restarts input within ~0.4 s on the Pixel 8 Pro ([RotationShowGuard.WINDOW_MS] covers
         * a slow one in 2 s); a little more here, because the first touch on the keyboard ends the
         * carry anyway and a carry that ends too early loses the user's Ctrl.
         */
        const val WINDOW_MS = 3_000L

        /**
         * How long a carry waits, after the app hid the keyboard at the rotation, for the user to
         * show it again. Long enough to read the re-laid-out page and tap back into the field
         * (the Pixel report: well past [WINDOW_MS]); short enough that a Shift latched a minute
         * or more before does not reappear on a keyboard the user has forgotten about. The
         * carry also ends at once on the user's own hide, a hardware key, or another app's input.
         */
        const val HIDDEN_WINDOW_MS = 60_000L
    }
}
