package tribixbite.cleverkeys.clipboard

import android.content.Context
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.annotation.StringRes
import tribixbite.cleverkeys.ClipboardHistoryService
import tribixbite.cleverkeys.ClipboardHistoryService.StoreOutcome
import tribixbite.cleverkeys.R

/**
 * #156 Private copy — the SINGLE in-IME dispatch shared by both entry-point-A surfaces:
 * [tribixbite.cleverkeys.KeyEventHandler.handlePrivateCopy] (physical/editing-command routing) and
 * [tribixbite.cleverkeys.Keyboard2View]'s editing-pane action. Previously these were near-verbatim
 * copies that had already drifted (different empty-selection wording); unifying here makes the two
 * surfaces structurally incapable of diverging (Finding 9).
 *
 * Behavior (unchanged from both originals): read the current selection via
 * [InputConnection.getSelectedText]; on empty/no selection report [Outcome.NO_SELECTION]; otherwise store
 * the selection PRIVATELY via [ClipboardHistoryService.privateCopyOutcome] with the target editor's package
 * as provenance and report [Outcome.STORED] / [Outcome.UNAVAILABLE].
 *
 * SECURITY: delegates only to [ClipboardHistoryService.privateCopyOutcome] (the no-setPrimaryClip path) — it
 * NEVER touches the OS clipboard. Feedback is delivered via the [feedback] callback so each caller can
 * route it to the suggestion bar (Toasts are IME-suppressed on Android 13+).
 */
object PrivateCopyDispatch {

    /**
     * Outcome of a private-copy attempt, carrying the string resource of its suggestion-bar message.
     * The message is resolved against the caller's [Context] inside [execute] so the feedback shown
     * to the user follows the app locale (the suggestion bar renders whatever String it is given).
     */
    enum class Outcome(@StringRes val messageRes: Int) {
        /** There is no active selection to copy. Identical wording across both surfaces. */
        NO_SELECTION(R.string.private_copy_no_selection),

        /** The selection was stored privately. */
        STORED(R.string.private_copy_stored),

        /** The selection could not be stored (service unavailable, or the database refused it). */
        UNAVAILABLE(R.string.private_copy_unavailable)
    }

    /**
     * Execute a private copy of the current selection in [ic].
     *
     * @param ctx         a Context for resolving the singleton clipboard service.
     * @param ic          the active input connection to read the selection from.
     * @param editorInfo  the target editor's [EditorInfo]; its `packageName` is recorded as the
     *                    private entry's provenance (`source_package`). May be null.
     * @param feedback    invoked with the localized user-facing status message (routed to the suggestion
     *                    bar). Not invoked for a selection over the size limit: the service reports that itself.
     */
    fun execute(
        ctx: Context,
        ic: InputConnection,
        editorInfo: EditorInfo?,
        feedback: (String) -> Unit
    ) {
        val text = ic.getSelectedText(0)?.toString()
        if (text.isNullOrEmpty()) {
            feedback(ctx.getString(Outcome.NO_SELECTION.messageRes))
            return
        }
        // Provenance = the target editor's package (EditorInfo.packageName).
        val sourcePackage = editorInfo?.packageName
        val outcome = when (ClipboardHistoryService.privateCopyOutcome(ctx, text, sourcePackage)) {
            StoreOutcome.STORED -> Outcome.STORED
            // The service has said "too large" on this same bar; another message would replace it.
            StoreOutcome.TOO_LARGE -> return
            StoreOutcome.BLANK -> Outcome.NO_SELECTION
            StoreOutcome.OWN_EDIT, StoreOutcome.FAILED -> Outcome.UNAVAILABLE
        }
        feedback(ctx.getString(outcome.messageRes))
    }
}
