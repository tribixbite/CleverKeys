package tribixbite.cleverkeys

import android.content.Context
import android.os.Handler
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection

/**
 * Bridge between KeyEventHandler and KeyboardReceiver.
 *
 * This class provides the KeyEventHandler.IReceiver implementation that
 * delegates all calls to a KeyboardReceiver instance. It solves the
 * initialization ordering problem where KeyEventHandler needs to be created
 * before KeyboardReceiver, but KeyEventHandler requires an IReceiver.
 *
 * Pattern: Delegation Bridge with Lazy Initialization
 * - KeyEventHandler is created first with this bridge
 * - Bridge holds a reference to KeyboardReceiver (initially null)
 * - KeyboardReceiver is created later and set via setReceiver()
 * - All calls are forwarded to the receiver once set
 *
 * This utility is extracted from CleverKeysService.java for better code organization
 * and testability (v1.32.390).
 *
 * @since v1.32.390
 */
class KeyEventReceiverBridge(
    private val keyboard2: CleverKeysService,
    private val handler: Handler
) : KeyEventHandler.IReceiver {

    private var receiver: KeyboardReceiver? = null
    private var contextTracker: PredictionContextTracker? = null

    /**
     * Set the KeyboardReceiver instance.
     * Must be called after KeyboardReceiver is created.
     *
     * @param receiver The KeyboardReceiver to delegate to
     */
    fun setReceiver(receiver: KeyboardReceiver) {
        this.receiver = receiver
    }

    /**
     * Set the PredictionContextTracker instance.
     * Must be called after contextTracker is created.
     * v1.2.7: Used for smart punctuation auto-space tracking.
     */
    fun setContextTracker(tracker: PredictionContextTracker) {
        this.contextTracker = tracker
    }

    /**
     * The service was destroyed: let go of the receiver (and through it the panes and views) and
     * the tracker. A late call answers as before the receiver was set.
     */
    fun clearReceiver() {
        receiver = null
        contextTracker = null
    }

    override fun handle_event_key(ev: KeyValue.Event) {
        receiver?.handle_event_key(ev)
    }

    override fun set_shift_state(state: Boolean, lock: Boolean) {
        receiver?.set_shift_state(state, lock)
    }

    override fun set_compose_pending(pending: Boolean) {
        receiver?.set_compose_pending(pending)
    }

    override fun selection_state_changed(selectionIsOngoing: Boolean) {
        receiver?.selection_state_changed(selectionIsOngoing)
    }

    override fun getCurrentInputConnection(): InputConnection? {
        return keyboard2.getCurrentInputConnection()
    }

    override fun getCurrentEditorInfo(): EditorInfo? {
        return keyboard2.currentInputEditorInfo
    }

    override fun getContext(): Context {
        return keyboard2
    }

    override fun getHandler(): Handler {
        return handler
    }

    override fun handle_text_typed(text: String) {
        receiver?.handle_text_typed(text)
    }

    override fun handle_backspace() {
        receiver?.handle_backspace()
    }

    override fun handle_non_text_input() {
        receiver?.handle_non_text_input()
    }

    /** Enter to the app: reaches the service's rotation show guard (a submit disarms it). */
    override fun onEditorSubmit() {
        receiver?.onEditorSubmit()
    }

    override fun handle_delete_last_word() {
        receiver?.handle_delete_last_word()
    }

    override fun isClipboardSearchMode(): Boolean {
        return receiver?.isClipboardSearchMode() ?: false
    }

    override fun appendToClipboardSearch(text: String) {
        receiver?.appendToClipboardSearch(text)
    }

    override fun backspaceClipboardSearch() {
        receiver?.backspaceClipboardSearch()
    }

    override fun exitClipboardSearchMode() {
        receiver?.exitClipboardSearchMode()
    }

    // Clipboard tag mode delegation — highest priority modal overlay
    override fun isClipboardTagMode(): Boolean {
        return receiver?.isClipboardTagMode() ?: false
    }

    override fun insertToClipboardTag(text: String) {
        receiver?.insertToClipboardTag(text)
    }

    override fun backspaceClipboardTag() {
        receiver?.backspaceClipboardTag()
    }

    // Clipboard edit mode delegation — same pattern as search
    override fun isClipboardEditMode(): Boolean {
        return receiver?.isClipboardEditMode() ?: false
    }

    override fun insertToClipboardEdit(text: String) {
        receiver?.insertToClipboardEdit(text)
    }

    override fun backspaceClipboardEdit() {
        receiver?.backspaceClipboardEdit()
    }

    override fun pasteToClipboardEdit() {
        receiver?.pasteToClipboardEdit()
    }

    override fun cutFromClipboardEdit() {
        receiver?.cutFromClipboardEdit()
    }

    override fun selectAllClipboardEdit() {
        receiver?.selectAllClipboardEdit()
    }

    override fun undoClipboardEdit() {
        receiver?.undoClipboardEdit()
    }

    override fun redoClipboardEdit() {
        receiver?.redoClipboardEdit()
    }

    override fun copyFromClipboardEdit() {
        receiver?.copyFromClipboardEdit()
    }

    override fun dispatchKeyToClipboardEdit(keyCode: Int) {
        receiver?.dispatchKeyToClipboardEdit(keyCode)
    }

    override fun extendClipboardEditSelection(keyCode: Int) {
        receiver?.extendClipboardEditSelection(keyCode)
    }

    override fun jumpClipboardEditToEdge(toEnd: Boolean, select: Boolean) {
        receiver?.jumpClipboardEditToEdge(toEnd, select)
    }

    override fun navigateClipboardEdit(command: EditorTextNavigation.Command): Boolean =
        receiver?.navigateClipboardEdit(command) ?: false

    // #41 v7: Emoji search delegation (was missing - caused routing to fail!)
    override fun isEmojiPaneOpen(): Boolean {
        return receiver?.isEmojiPaneOpen() ?: false
    }

    override fun appendToEmojiSearch(text: String) {
        receiver?.appendToEmojiSearch(text)
    }

    override fun backspaceEmojiSearch() {
        receiver?.backspaceEmojiSearch()
    }

    // GIF search delegation — same pattern as emoji/clipboard
    override fun isGifPaneOpen(): Boolean {
        return receiver?.isGifPaneOpen() ?: false
    }

    override fun appendToGifSearch(text: String) {
        receiver?.appendToGifSearch(text)
    }

    override fun backspaceGifSearch() {
        receiver?.backspaceGifSearch()
    }

    // Swipe typing into inline fields (InlineSwipeSession) — must delegate, or swiped words
    // silently go nowhere while a panel field is open.
    override fun inlineFieldState(field: InlineField): InlineFieldState? =
        receiver?.inlineFieldState(field)

    override fun replaceInInlineField(field: InlineField, start: Int, end: Int, text: String): Boolean =
        receiver?.replaceInInlineField(field, start, end, text) ?: false

    // #110: Backspace undo swipe — delegate to receiver
    override fun wasLastInputSwipe(): Boolean {
        return receiver?.wasLastInputSwipe() ?: false
    }

    override fun getLastAutoInsertedWord(): String? {
        return receiver?.getLastAutoInsertedWord()
    }

    override fun clearSwipeUndoState() {
        receiver?.clearSwipeUndoState()
    }

    // #110: Backspace undo autocorrect — delegate to receiver
    override fun getLastAutocorrectOriginalWord(): String? {
        return receiver?.getLastAutocorrectOriginalWord()
    }

    override fun clearAutocorrectUndoState() {
        receiver?.clearAutocorrectUndoState()
    }

    // v1.2.7: Smart punctuation - track if last space was auto-inserted
    override fun wasLastSpaceAutoInserted(): Boolean {
        return contextTracker?.lastSpaceWasAutoInserted ?: false
    }

    override fun setLastSpaceAutoInserted(value: Boolean) {
        if (value) {
            contextTracker?.lastSpaceWasAutoInserted = true
        } else {
            // SAS-1: clearing the flag also drops the stale position stamp
            contextTracker?.invalidateAutoSpacePending()
        }
    }

    // SAS-1: position-stamped auto-space pending state
    override fun getAutoSpaceStampedPosition(): Int {
        return contextTracker?.autoSpaceStampedPosition ?: -1
    }

    override fun markAutoSpacePending(expectedCursorPosition: Int) {
        contextTracker?.markAutoSpacePending(expectedCursorPosition)
    }

    override fun markAutoSpacePendingAfterTransit(expectedCursorPosition: Int, transitPosition: Int) {
        contextTracker?.markAutoSpacePending(expectedCursorPosition, transitPosition)
    }

    // Feature C: word-end / opening-apostrophe stamps (space before opening punctuation)
    override fun getWordEndStamp(): Int = contextTracker?.wordEndStamp ?: -1

    override fun markWordEnd(position: Int) {
        contextTracker?.markWordEnd(position)
    }

    override fun getOpeningApostropheStamp(): Int = contextTracker?.openingApostropheStamp ?: -1

    override fun markOpeningApostrophe(position: Int) {
        contextTracker?.markOpeningApostrophe(position)
    }

    override fun invalidateWordEnd() {
        contextTracker?.invalidateWordEnd()
    }

    // #151 TSR: owed-trailing-space consult-and-clear (dropped-space repair)
    override fun takeOwedTrailingSpace(): String? {
        return contextTracker?.takeOwedTrailingSpace()
    }

    // #156 / audit A-1: private-copy feedback via the suggestion bar. This was the THIRD
    // bridge-gap instance — the interface default is a no-op, so without this override every
    // copy_private feedback message (success, "no selection", dispatch failures) silently
    // vanished. Delegation completeness is now pinned by KeyEventReceiverBridgeDelegationTest.
    override fun onExplicitEditStarted() { receiver?.onExplicitEditStarted() }

    override fun showPrivateCopyFeedback(message: String) {
        receiver?.showPrivateCopyFeedback(message)
    }

    override fun showClipboardBarMessage(message: String): Boolean =
        receiver?.showClipboardBarMessage(message) ?: false

    override fun showProcessTextNotice(message: String) {
        receiver?.showProcessTextNotice(message)
    }

    companion object {
        /**
         * Create a KeyEventReceiverBridge.
         *
         * @param keyboard2 The CleverKeysService instance for InputConnection access
         * @param handler The Handler for event posting
         * @return A new KeyEventReceiverBridge instance
         */
        @JvmStatic
        fun create(keyboard2: CleverKeysService, handler: Handler): KeyEventReceiverBridge {
            return KeyEventReceiverBridge(keyboard2, handler)
        }
    }
}
