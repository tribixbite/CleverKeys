package tribixbite.cleverkeys

/**
 * A suggestion-bar notice that belongs to the field whose input is (re)starting, so it must
 * not be dropped by that start.
 *
 * Why (2026-12-03, `ProcessTextResultInstrumentedTest.replaceText_fieldChangedWhileAway_…`):
 * a process-text result that cannot go back into its field is put on the clipboard with the
 * notice "…copied to the clipboard". The result is delivered from `onStartInput`, and the
 * input view of the SAME field starts a moment later; `onStartInputView` drops any bar message
 * on a new field (a confirmation belongs to the field it was shown in), so the notice was
 * shown and cleared within 1 ms on every emulator, and the user saw a silent clipboard write.
 *
 * So the notice waits: [onInputViewStarted] (called by the service AFTER it dropped the old
 * field's message) shows it on the bar of the field that just started. When no input view
 * starts within [graceMs] (the keyboard stays hidden, or it is already up and nothing
 * restarts), the fallback shows it on the bar if the keyboard is on screen, otherwise as a
 * Toast — the same rule as the clipboard size refusal.
 *
 * Main thread only. The scheduler and the outputs are injected so the rule is a pure JVM test
 * (`DeferredBarNoticeTest`).
 */
class DeferredBarNotice(
    private val schedule: (Runnable, Long) -> Unit,
    private val unschedule: (Runnable) -> Unit,
    /** Show on the bar unconditionally (the input view is starting). */
    private val showOnBar: (String) -> Unit,
    /** Show on the bar only while the keyboard is on screen; false when not shown. */
    private val showOnBarIfShown: (String) -> Boolean,
    private val toast: (String) -> Unit,
    private val graceMs: Long = DEFAULT_GRACE_MS,
) {
    private var pending: String? = null

    private val fallback = Runnable {
        val message = pending ?: return@Runnable
        pending = null
        if (!showOnBarIfShown(message)) toast(message)
    }

    /** Queue [message]; a newer notice replaces one not yet shown. */
    fun show(message: String) {
        pending = message
        unschedule(fallback)
        schedule(fallback, graceMs)
    }

    /** The service's `onStartInputView`, after it dropped the previous field's message. */
    fun onInputViewStarted() {
        val message = pending ?: return
        pending = null
        unschedule(fallback)
        showOnBar(message)
    }

    companion object {
        /** Longer than a field's input view takes to start after its `onStartInput`. */
        const val DEFAULT_GRACE_MS = 2_000L
    }
}
