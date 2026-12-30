package tribixbite.cleverkeys

import android.content.Context
import android.content.res.Resources
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import tribixbite.cleverkeys.ml.SwipeMLData
import tribixbite.cleverkeys.swipe.CtcEngineAdapter
import tribixbite.cleverkeys.swipe.GeometricEngineAdapter
import tribixbite.cleverkeys.swipe.SwipeEngineRouter
import tribixbite.cleverkeys.swipe.SwipeLanguageChoice
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException

/**
 * Owns a single-threaded prediction executor and its in-flight tasks, exposing a small
 * cancel/submit/shutdown surface. Pure JVM (no Android types) so it is unit-testable.
 *
 * ## Two priority slots (WP9 audit M-2, 2026-08-11)
 *
 * The runner tracks the in-flight task of each slot independently while still executing
 * everything on ONE thread (so callers keep single-thread confinement of their own state):
 *
 *  - **Foreground** ([cancelAndSubmit]) — user-visible work whose result is awaited (a swipe
 *    decode, a typing prediction). A new foreground submission cancels the previous foreground
 *    task AND any in-flight background task: the newest user gesture always wins the thread.
 *  - **Background** ([submitBackground]) — opportunistic work nobody is waiting on (an engine
 *    prewarm). A new background submission cancels only the previous *background* task; it
 *    NEVER cancels foreground work. This is the M-2 fix: before it existed, a prewarm posted
 *    from `onStartInputView` could cancel an in-flight swipe decode, silently losing the swipe.
 *
 * Both slots run FIFO on the same executor, so a queued background task delays (but never
 * cancels) a later foreground task; that is bounded by the prewarm's own build cost and was
 * the pre-existing behavior.
 *
 * Every submitted task starts with a cleared interrupt status: cancelling a *running* task
 * interrupts the shared worker thread, and a task that returns without consuming that
 * interrupt would otherwise leak the flag into the next task (which typically treats
 * `isInterrupted` as "I was superseded, drop my result" — a silent result loss).
 *
 * Submissions after [shutdown] are silently dropped rather than throwing, which matches the
 * lifecycle where predictions can be requested while the IME is tearing down.
 */
class PredictionTaskRunner(
    private val executor: ExecutorService = Executors.newSingleThreadExecutor(),
    /**
     * Receives anything a task lets escape (review 2026-11-14). `ExecutorService.submit` keeps
     * a task's throwable inside its Future and nothing here ever reads those Futures, so before
     * this sink an Error from a decode or a prewarm vanished without a trace. Called on the
     * worker thread; the swipe adapters log it. The default does nothing, for callers (and
     * tests) with nowhere to report to.
     */
    private val onTaskError: (Throwable) -> Unit = {},
) {
    @Volatile
    private var currentTask: Future<*>? = null

    @Volatile
    private var backgroundTask: Future<*>? = null

    /** What [backgroundTask] was submitted for ([submitBackground]); null for an unkeyed one. */
    @Volatile
    private var backgroundKey: Any? = null

    /** True once the underlying executor has been shut down. */
    val isShutdown: Boolean
        get() = executor.isShutdown

    /** Cancels (interrupting) the currently-running FOREGROUND task, if any. */
    fun cancelCurrent() {
        currentTask?.cancel(true)
    }

    /** Cancels (interrupting) the currently-running BACKGROUND task, if any. */
    fun cancelBackground() {
        backgroundTask?.cancel(true)
    }

    /**
     * Cancels the in-flight foreground AND background tasks, then submits [task] in the
     * foreground slot; a no-op if the executor is already shut down.
     */
    fun cancelAndSubmit(task: Runnable) {
        cancelCurrent()
        cancelBackground()
        if (executor.isShutdown) return
        currentTask = submitGuarded(task)
    }

    /**
     * Submits [task] in the foreground slot WITHOUT cancelling foreground work already queued or
     * running: tasks run in submission order. Cancels an in-flight background task (a prewarm),
     * as [cancelAndSubmit] does, so the user's work gets the thread next. For work where every
     * submission must be answered (swipe decodes, robustness audit 2026-12-10 F11: a newer swipe
     * used to cancel the older one's decode and the first word was lost). A no-op after shutdown.
     *
     * [keepBackgroundFor] is the key of a background task that prepares exactly what [task] needs:
     * that one is left to finish, since a cancelled build starts again from nothing inside [task]
     * (audit M-20). It runs first either way; there is one thread.
     */
    fun submitQueued(keepBackgroundFor: Any? = null, task: Runnable) {
        if (keepBackgroundFor == null || backgroundKey != keepBackgroundFor) cancelBackground()
        if (executor.isShutdown) return
        currentTask = submitGuarded(task)
    }

    /**
     * Submits [task] in the background slot, superseding (cancelling) only a previous
     * background task. Foreground work in flight is left running — see the class KDoc.
     * A no-op if the executor is already shut down.
     *
     * [key] names what [task] prepares, for [submitBackgroundUnlessRunning] and [submitQueued];
     * null when nothing may keep it.
     */
    fun submitBackground(key: Any? = null, task: Runnable) {
        cancelBackground()
        backgroundKey = key
        if (executor.isShutdown) return
        backgroundTask = submitGuarded(task)
    }

    /**
     * [submitBackground], except that a background task submitted for an equal [key] that is still
     * queued or running is LEFT ALONE and [task] is dropped. Returns whether [task] was submitted.
     *
     * For warm-ups whose result does not depend on anything but [key]: superseding one with an
     * identical one only throws away the work done so far. Measured 2026-12-11 (CI run
     * 48715514126, API 34 emulator): `onStartInputView` prewarms the CTC engine on every show,
     * and with a show every ~0.6 s the en trie build (~0.5-0.7 s there) was cancelled by the next
     * show 23 times out of 29 during a 30-cycle show/hide loop. It never stayed built, every swipe
     * after such a burst would have paid the cold build, and each attempt held 20-30 MiB of build
     * garbage. A decode ([cancelAndSubmit]) still cancels the warm-up as before.
     *
     * Call from one thread (the main thread, as the adapters' warm-ups do): the check and the
     * submission are not atomic with respect to each other.
     */
    fun submitBackgroundUnlessRunning(key: Any, task: Runnable): Boolean {
        val running = backgroundTask
        if (running != null && !running.isDone && backgroundKey == key) return false
        submitBackground(key, task)
        return true
    }

    /** Submits [task] with a stale-interrupt clear, swallowing post-shutdown rejection. */
    private fun submitGuarded(task: Runnable): Future<*>? = try {
        executor.submit {
            // Drop an interrupt left over from a cancelled predecessor before this task's own
            // work starts (see class KDoc). Harmless for this task's own cancellation: a task
            // cancelled while still queued never runs at all, and a cancel landing after this
            // point sets the flag again.
            Thread.interrupted()
            try {
                task.run()
            } catch (t: Throwable) {
                // Report, then rethrow so the Future still records the failure as before.
                onTaskError(t)
                throw t
            }
        }
    } catch (e: RejectedExecutionException) {
        null
    }

    /** Cancels the in-flight tasks and shuts the executor down, interrupting running work. */
    fun shutdown() {
        cancelCurrent()
        cancelBackground()
        executor.shutdownNow()
    }

    /**
     * Blocks until the worker thread has actually finished, or [timeoutMs] elapses.
     *
     * Exists so an owner holding a NATIVE resource can release it safely. [shutdown] only
     * *requests* termination — `shutdownNow` interrupts the worker, but a task already inside a
     * native call (an ORT `session.run`) keeps running until that call returns. Closing the
     * session at that moment is undefined behaviour in ONNX Runtime, so the only safe release
     * point is after the thread is confirmed dead.
     *
     * @return true if the executor terminated within the timeout — i.e. it is now safe to free
     *   anything the worker was using. False means a task is still running and the caller must
     *   NOT release native state; leaking it until process death is the correct trade.
     */
    fun awaitTermination(timeoutMs: Long): Boolean = try {
        executor.awaitTermination(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
    } catch (e: InterruptedException) {
        // Restore the flag and report "not terminated" — the caller's contract is to skip the
        // release, which is the safe direction.
        Thread.currentThread().interrupt()
        false
    }
}

/**
 * Thin swipe-gesture / ML front-end and cursor-sync bookkeeper (WP9 R-1 step 6).
 *
 * Owns:
 * - Swipe gesture completion → swipe decode request ([handleSwipeTyping] →
 *   [performCtcSwipeTyping] / [performGeometricSwipeTyping], incl. the stale-input guard)
 * - Swipe ML trace capture ([getCurrentSwipeData] / [resetSwipeData]) — consumed by
 *   SuggestionHandler (auto-insert path) and SuggestionBridge (tap path) via MLDataCollector
 * - Cursor-sync bookkeeping: SAS-1 position invalidation, the 100ms debounce, and
 *   [PredictionContextTracker.synchronizeWithCursor] ([onCursorMoved])
 * - View-side helpers for the unified commit path (haptics, latched-shift clear,
 *   keyboard height)
 *
 * Does NOT own suggestion presentation or the commit engine: both the swipe-results flow
 * ([handlePredictionResults]) and the cursor-sync prediction+post phase delegate to
 * [SuggestionHandler] — THE single pipeline (possessive augmentation, password guard,
 * contraction injection, exact-add, `specialPromptActive` prompt guard, and the one
 * deletion/spacing/tracking commit engine). InputCoordinator's divergent duplicates were
 * deleted in R-1 step 6 (see docs/history/audits/remediation/3-core-ime.md).
 *
 * This is also the planned insertion site for the R-1 step 7 SwipeEngineRouter (geometric
 * engine for non-QWERTY layouts): any engine's prediction list feeds the same
 * [SuggestionHandler.handleSwipePredictionResults] seam.
 */
class InputCoordinator(
    private val context: Context,
    private var config: Config,
    private val contextTracker: PredictionContextTracker,
    private val predictionCoordinator: PredictionCoordinator,
    private var suggestionBar: SuggestionBar?,
    private val keyboardViewProvider: () -> Keyboard2View
) {

    /**
     * Audit A-2: late-bound view — theme changes replace the service's view instance, so a
     * constructor-captured val would read geometry from (and post haptics to) the detached
     * old view after any theme change. Pinned by [KeyboardViewLateBindingDriftTest].
     */
    private val keyboardView: Keyboard2View get() = keyboardViewProvider()

    companion object {
        private const val TAG = "InputCoordinator"

        // v1.2.6: Debounce delay for cursor sync (ms)
        // Prevents excessive IPC calls during drag selection
        private const val CURSOR_SYNC_DEBOUNCE_MS = 100L

        /**
         * Does a selection update leave a caret whose word must be read again? Yes for a caret at
         * another place and for a selection that ended, wherever it did: deleting one collapses it
         * to its START, so (0,5)→(0,0) moves only the end. That case was missed, and after Select
         * all + Backspace the next word was joined to the deleted one (rc.4, Note10+, 2026-12-26).
         */
        @JvmStatic
        fun leavesCaretToSync(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int): Boolean =
            newSelStart == newSelEnd && (oldSelStart != newSelStart || oldSelEnd != newSelEnd)

        /**
         * Did a selection end at its own start, as deleting one does? The word tracked before it is
         * gone, so the sync does not wait: a letter typed within the debounce was joined to the
         * deleted word (Select all, Backspace, `teh ` gave `Helter `; both Pixels, 2026-12-26).
         */
        @JvmStatic
        fun endsSelectionAtItsStart(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int): Boolean =
            oldSelStart != oldSelEnd && newSelStart == newSelEnd && newSelStart == minOf(oldSelStart, oldSelEnd)

        /**
         * Pure identity check for the cold-start swipe replay guard (F4), extracted so it is
         * unit-testable without constructing an [InputCoordinator].
         *
         * The replay may run seconds after the swipe; if the input field changed in the meantime
         * the framework hands out a NEW [InputConnection] and [EditorInfo], so reference identity
         * against the live pair reliably detects staleness. When the live pair is unavailable
         * ([hasLiveInput] false — e.g. no provider wired) we fall back to only requiring the
         * captured connection to be non-null (best-effort defensive guard).
         */
        internal fun isReplayInputStillCurrent(
            capturedIc: InputConnection?,
            capturedEditor: EditorInfo?,
            liveIc: InputConnection?,
            liveEditor: EditorInfo?,
            hasLiveInput: Boolean
        ): Boolean {
            if (!hasLiveInput) return capturedIc != null
            return capturedIc != null && capturedIc === liveIc && capturedEditor === liveEditor
        }
    }

    // Engine creation, callbacks and shutdown are serialized on the main thread. A retired
    // service can remain reachable through framework back callbacks, so shutdown must drop
    // its heavy engines and reject late callbacks rather than relying on service collection.
    private var closed = false

    // v1.2.6: Handler for debouncing cursor sync
    private val syncHandler = Handler(Looper.getMainLooper())
    private var pendingSyncRunnable: Runnable? = null

    // Debug logger for SwipeDebugActivity integration
    // Only active when debug mode is enabled in settings
    private var debugLogger: ((String) -> Unit)? = null

    /**
     * Sets the debug logger for pipeline visibility.
     * When set, debug messages appear in SwipeDebugActivity instead of logcat.
     *
     * @param logger Lambda that broadcasts debug messages to SwipeDebugActivity
     */
    fun setDebugLogger(logger: ((String) -> Unit)?) {
        debugLogger = logger
    }

    /**
     * Supplies the CURRENTLY-active input connection + editor info (i.e.
     * `InputMethodService.currentInputConnection` / `currentInputEditorInfo` at call time).
     *
     * Used by the cold-start swipe replay to detect that the input field changed between the
     * swipe and the (possibly seconds-later) engine-ready callback, so the replay does not
     * commit text into a stale/other field. Optional — if unset the replay falls back to a
     * best-effort guard on the captured references only.
     */
    fun interface CurrentInputProvider {
        fun current(): Pair<InputConnection?, EditorInfo?>
    }

    private var currentInputProvider: CurrentInputProvider? = null

    /** Wires the live-input provider (see [CurrentInputProvider]); set by the service. */
    fun setCurrentInputProvider(provider: CurrentInputProvider?) {
        currentInputProvider = provider
    }

    /**
     * WP9 R-1 steps 4+6: SuggestionHandler that owns the ENTIRE swipe result flow — bar
     * presentation (possessives, password guard, shift/caps transform) AND the commit engine.
     * Wired post-construction (SH is created alongside this IC) to avoid a circular constructor
     * dependency. Step 6 removed the legacy IC-only path and the `unified_swipe_pipeline` flag:
     * an unwired delegate (misconfigured unit context) now clears the bar and logs instead of
     * running a divergent fallback.
     */
    private var swipeResultDelegate: SuggestionHandler? = null

    /** Wires the unified-swipe delegate (see [swipeResultDelegate]); set by KeyboardComponentGraph. */
    fun setSwipeResultDelegate(handler: SuggestionHandler?) {
        swipeResultDelegate = handler
    }

    /**
     * WP9 R-1 steps 5+6: SuggestionHandler that owns the cursor-sync prediction flow.
     * [onCursorMoved]'s debounced runnable — after the (retained) cursor bookkeeping +
     * [PredictionContextTracker.synchronizeWithCursor] — routes the prediction+post phase to
     * [SuggestionHandler.handleCursorSyncPrediction]: SH's single guarded pipeline (contraction
     * injection, exact-add, I-word cap, capitalization-from-prefix, AND the `specialPromptActive`
     * prompt guard) — structurally resolving R-7. Step 6 deleted the legacy
     * `triggerPredictionsForPrefix` fallback along with the `unified_swipe_pipeline` flag.
     */
    private var cursorSyncDelegate: SuggestionHandler? = null

    /** Wires the unified cursor-sync delegate (see [cursorSyncDelegate]); set by KeyboardComponentGraph. */
    fun setCursorSyncDelegate(handler: SuggestionHandler?) {
        cursorSyncDelegate = handler
    }

    // Swipe ML data collection
    private var currentSwipeData: SwipeMLData? = null

    // v1.32.926: Track if shift was active when current swipe started (for capitalize first letter)
    private var wasShiftActiveAtSwipeStart: Boolean = false
    // v1.33.8: Track if shift was LOCKED (caps lock) when swipe started (for ALL CAPS output)
    private var wasShiftLockedAtSwipeStart: Boolean = false

    /**
     * Updates configuration.
     *
     * @param newConfig Updated configuration
     */
    fun setConfig(newConfig: Config) {
        config = newConfig
    }

    /**
     * Updates suggestion bar reference.
     * Called when suggestion bar is created in onStartInputView.
     *
     * @param suggestionBar Suggestion bar instance
     */
    fun setSuggestionBar(suggestionBar: SuggestionBar?) {
        this.suggestionBar = suggestionBar
    }

    // ==================== v1.2.6: Cursor-Aware Prediction ====================

    /**
     * Called when cursor position changes (tap, arrow keys, cut/paste).
     * Debounces rapid cursor movements (e.g., during drag selection) and
     * triggers synchronization of prediction context with actual text.
     *
     * @param newPosition New cursor position (for logging)
     * @param ic InputConnection to read text from
     * @param language Primary language code (for CJK detection)
     * @param editorInfo Editor info for input type checks
     * @param selectionDeleted the move ended a selection at its start ([endsSelectionAtItsStart]):
     *   sync in the next main-thread message, before a following key press is handled
     */
    fun onCursorMoved(
        newPosition: Int,
        ic: InputConnection?,
        language: String = "en",
        editorInfo: EditorInfo? = null,
        selectionDeleted: Boolean = false,
    ) {
        if (closed) return
        // SAS-1: cursor movement invalidates the pending auto-space swallow unless
        // it reports exactly the stamped position (the auto-space commit's own
        // onUpdateSelection callback). Synchronous — must run before any debounce.
        contextTracker.onCursorPositionChanged(newPosition)

        // Cancel any pending sync
        pendingSyncRunnable?.let { syncHandler.removeCallbacks(it) }

        // Schedule new sync with debounce delay
        pendingSyncRunnable = Runnable {
            if (closed) return@Runnable
            // The field may have changed within the debounce: the captured connection then reads
            // the OLD field's word into the new field's typed word.
            if (!isReplayInputStillCurrent(ic, editorInfo)) return@Runnable
            contextTracker.synchronizeWithCursor(ic, language, editorInfo)

            // Trigger predictions for the synced word
            // v1.2.7 FIX: Use PREFIX ONLY for prediction lookup, not fullWord
            // When cursor is at "per|fect", we want "per" matches (person, perhaps), not "perfect" matches
            // The suffix is only used for deletion when a prediction is selected
            val prefix = contextTracker.getCurrentWord()
            val suffix = contextTracker.getCurrentWordSuffix()

            if (prefix.isNotEmpty()) {
                // WP9 R-1 steps 5+6: route the prediction+post phase to SuggestionHandler's single
                // guarded pipeline (contraction injection, exact-add, I-word cap,
                // capitalization-from-prefix, `specialPromptActive` prompt guard) via the
                // already-synced contextTracker.currentWord — structurally resolving R-7. The
                // bookkeeping above (onCursorPositionChanged, debounce, synchronizeWithCursor with
                // the caller's language) stays here. Step 6 deleted the legacy IC-only pipeline;
                // an unwired delegate means a misconfigured harness, not a fallback.
                cursorSyncDelegate?.handleCursorSyncPrediction(ic, editorInfo)
                    ?: android.util.Log.e(TAG, "cursorSyncDelegate not wired — cursor-sync predictions dropped")
            } else {
                // v1.2.6 FIX: Don't clear suggestions if showing special prompts or swipe corrections
                // After autocorrect/swipe, cursor moves to after space (prefix empty), but we want
                // to keep showing suggestions for undo/correction/add-to-dictionary. Only there: at
                // any other caret the undo pair goes (2026-12-26: a tap on it hit other text).
                cursorSyncDelegate?.dropUndoPairTheCaretLeft(ic, editorInfo)
                val hasAutocorrectUndo = contextTracker.getLastAutocorrectOriginalWord() != null
                val hasSwipeCorrections = contextTracker.getLastCommitSource() == PredictionSource.SWIPE

                if (!hasAutocorrectUndo && !hasSwipeCorrections) {
                    // Next-word call-site 4 (audit §4.4): cursor parked with no
                    // partial word — route through SuggestionHandler so the
                    // opt-in next-word feature can surface context-only
                    // candidates. With the feature (or master learning gate)
                    // off, the delegate clears the bar exactly as before.
                    // L5 (resolved): the InputConnection rides along so the
                    // delegate can predict from the text before the parked
                    // cursor instead of session-typed context.
                    cursorSyncDelegate?.handleCursorParkPrediction(editorInfo, ic)
                        ?: suggestionBar?.clearSuggestions()
                } else {
                    debugLogger?.invoke("🔄 Preserving suggestions (autocorrect=$hasAutocorrectUndo, swipe=$hasSwipeCorrections)")
                }
            }

            debugLogger?.invoke("🎯 Cursor sync: pos=$newPosition, prefix='$prefix', suffix='$suffix'")
        }
        syncHandler.postDelayed(pendingSyncRunnable!!, if (selectionDeleted) 0L else CURSOR_SYNC_DEBOUNCE_MS)
    }

    /**
     * Text was selected (or the selection changed): what is typed next replaces it, so it goes on
     * from the word part BEFORE the selection, not from the word tracked at the old caret. That
     * word used to stay until 100 ms after the first letter over the selection, and typing faster
     * joined the two and corrected the result over the user's text: `One hello two`, `hello`
     * selected, `teh ` gave `Otwitch  two` (Saga, 2026-12-26). Debounced like a caret move (a
     * dragged handle); only the tracked word is read and an autocorrect undo pair dropped, the
     * rest of the bar is left as it is.
     */
    fun onSelectionMade(ic: InputConnection?, language: String = "en", editorInfo: EditorInfo? = null) {
        if (closed) return
        pendingSyncRunnable?.let { syncHandler.removeCallbacks(it) }
        pendingSyncRunnable = Runnable {
            if (closed || !isReplayInputStillCurrent(ic, editorInfo)) return@Runnable
            contextTracker.synchronizeWithCursor(ic, language, editorInfo)
            if (cursorSyncDelegate?.dropUndoPairTheCaretLeft(ic, editorInfo) == true) suggestionBar?.clearSuggestions()
        }
        syncHandler.postDelayed(pendingSyncRunnable!!, CURSOR_SYNC_DEBOUNCE_MS)
    }

    /**
     * Cancels any pending cursor sync.
     * Call when input view is finishing or resetting.
     */
    fun cancelPendingCursorSync() {
        pendingSyncRunnable?.let { syncHandler.removeCallbacks(it) }
        pendingSyncRunnable = null
    }

    /**
     * Releases coordinator resources: cancels any pending cursor sync and stops the
     * geometric/CTC adapters' background threads (if they were ever created). (Step 6: IC no
     * longer owns a prediction executor — the single suggestion executor lives on
     * SuggestionHandler and is shut down there; step 8 adds the geometric decode thread and
     * G5 the CTC decode thread, owned here.)
     */
    fun shutdown() {
        if (closed) return
        closed = true
        cancelPendingCursorSync()
        currentSwipeData = null
        // The framework can keep a retired service, and so this object, reachable.
        suggestionBar = null
        detachSwipeEngines()
        // No swipe of a closed coordinator commits; none may hold a later one back.
        _commitOrder?.clear()
    }

    /**
     * Memory trim (`CleverKeysService.onTrimMemory`, [TrimRelease.SWIPE_LEXICONS]): retires both
     * swipe adapters the way [shutdown] does (their lexicon tries, the CTC encoder's ONNX session,
     * the geometric index, and their decode threads) but leaves the coordinator open. The next
     * [prewarmGeometricEngine] (each input view start) or swipe creates fresh adapters, which
     * rebuild from the dictionaries. A decode in flight on a retired adapter is interrupted by
     * its shutdown; one that completes anyway delivers as it would have, since the coordinator
     * stays open (at the trim levels that call this, the keyboard is not on screen).
     */
    fun releaseSwipeEngines() {
        if (closed) return
        detachSwipeEngines()
        // A decode interrupted by the retirement never answers: drop the waiting swipes so the
        // next one is not held back for SwipeCommitOrder's stale limit (F11).
        _commitOrder?.clear()
    }

    private fun detachSwipeEngines() {
        val retiredGeometric = geometricAdapter
        val retiredCtc = ctcAdapter
        geometricAdapter = null
        ctcAdapter = null
        // A still-running worker keeps its own adapter alive until it returns. Detaching
        // ownership here releases idle tries without clearing maps under an active decode.
        retiredGeometric?.shutdown()
        retiredCtc?.shutdown()
    }

    /**
     * Resets swipe data tracking.
     * Called when starting new input or switching apps.
     */
    fun resetSwipeData() {
        currentSwipeData = null
    }

    /**
     * Gets current swipe ML data for storage.
     * @return Current swipe data or null if no swipe in progress
     */
    fun getCurrentSwipeData(): SwipeMLData? = currentSwipeData

    /**
     * Handle prediction results from async swipe typing prediction — thin delegation to
     * [SuggestionHandler.handleSwipePredictionResults], THE single swipe-results pipeline
     * (bar presentation + possessives + password guard + the unified commit engine).
     *
     * WP9 step 3 (2026-07-20): the shift/caps-lock-at-swipe-start state is CARRIED by the swipe
     * request (threaded through [handleSwipeTyping] → AsyncPredictionHandler → here). The carried
     * [shiftActive] / [shiftLocked] default to this instance's fields so callers that don't thread
     * the state (none in production — the async callback always passes it) stay behavior-identical.
     * WP9 step 6: the legacy IC-only presentation/commit path and the `unified_swipe_pipeline`
     * flag were deleted; the delegate is mandatory (KeyboardComponentGraph wires it) and an unwired
     * delegate clears the bar and logs rather than running a divergent fallback.
     *
     * @param shiftActive True if shift was latched (single tap) when the swipe started.
     * @param shiftLocked True if shift was LOCKED (caps lock) when the swipe started.
     * @param origin the [SuggestionOrigin] of the engine that ACTUALLY decoded this swipe
     *   (audit M2 — each dispatch path passes its own engine, so a geometric decode under
     *   ctc mode's non-served-language fallthrough is tagged GEOMETRIC).
     *   Null falls back to the old mode-derived approximation
     *   ([SuggestionOrigin.forSwipeEngineMode]) for callers predating the threading.
     * @param languages CK-150-024 — optional per-word source language parallel to [predictions],
     *   supplied ONLY by the dual-language CTC decode whose merged slate mixes lexicons. Null
     *   (every other path) leaves the language-wide possessive gate in charge.
     */
    fun handlePredictionResults(
        predictions: List<String>?,
        scores: List<Int>?,
        ic: InputConnection?,
        editorInfo: EditorInfo?,
        resources: Resources,
        shiftActive: Boolean = wasShiftActiveAtSwipeStart,
        shiftLocked: Boolean = wasShiftLockedAtSwipeStart,
        origin: SuggestionOrigin? = null,
        languages: List<String>? = null,
        commitGuard: EditorCommitGuard? = null
    ) {
        if (closed) return
        // Keep the fields in sync with the request-carried state (single source of truth for the
        // default-param seam used by tests and the oracle).
        wasShiftActiveAtSwipeStart = shiftActive
        wasShiftLockedAtSwipeStart = shiftLocked

        val delegate = swipeResultDelegate
        if (delegate == null) {
            android.util.Log.e(TAG, "swipeResultDelegate not wired — swipe predictions dropped")
            suggestionBar?.clearSuggestions()
            return
        }
        delegate.handleSwipePredictionResults(
            predictions, scores, ic, editorInfo, resources, shiftActive, shiftLocked, this, origin,
            languages, commitGuard
        )
    }

    // ── Thin view-side helpers for the unified commit path (SuggestionHandler-owned since
    // step 6; IC keeps the Keyboard2View reference, so these stay here) ─────────────────────

    /** Haptic feedback for a completed swipe auto-insert (was IC.autoInsertTopSuggestion's). */
    internal fun triggerSwipeCompleteHaptic() {
        keyboardView.triggerHaptic(HapticEvent.SWIPE_COMPLETE)
    }

    /**
     * Clears the latched (single-tap) shift indicator after a shift+swipe commit — the word is
     * already capitalized, so the NEXT word should be lowercase. Caps lock is never cleared here.
     * Posted to the view's thread (was IC.onSuggestionSelected's post-commit clearing).
     */
    internal fun clearLatchedShiftAfterSwipe() {
        if (closed) return
        keyboardView.post {
            if (closed) return@post
            keyboardView.clearLatchedModifiers()
        }
    }

    /** Current keyboard view height in px — for swipe ML data capture (MLDataCollector). */
    internal fun keyboardHeightPx(): Int = keyboardView.height

    /**
     * Whether the input captured at swipe time is still the field that would receive text now,
     * used to decide if a deferred cold-start swipe replay may safely commit.
     *
     * When a [CurrentInputProvider] is wired (production), compares the captured connection AND
     * editor info against the live ones by reference identity — an input-field switch replaces
     * both, so a mismatch means the target moved. Without a provider (e.g. some unit contexts),
     * falls back to a best-effort check that the captured connection is at least non-null.
     */
    private fun isReplayInputStillCurrent(
        capturedIc: InputConnection?,
        capturedEditor: EditorInfo?
    ): Boolean {
        if (closed) return false
        val provider = currentInputProvider
        val live = provider?.current()
        return isReplayInputStillCurrent(
            capturedIc = capturedIc,
            capturedEditor = capturedEditor,
            liveIc = live?.first,
            liveEditor = live?.second,
            hasLiveInput = provider != null
        )
    }

    /**
     * Handle swipe typing gesture completion.
     * @param wasShiftActive v1.32.926: True if shift was latched (single tap) - capitalize first letter
     * @param wasShiftLocked v1.33.8: True if shift was locked (caps lock) - uppercase entire word
     */
    /** Per-request guard/acknowledgement used by the serialized continuous phrase queue. */
    class SwipeCommitControl(
        val isCurrent: () -> Boolean,
        val complete: (String?) -> Unit,
        val prepareCommit: () -> Unit = {},
        val commitGuard: EditorCommitGuard? = null,
    )

    fun handleSwipeTyping(
        swipedKeys: List<KeyboardData.Key>,
        swipePath: List<android.graphics.PointF>?,
        timestamps: List<Long>?,
        ic: InputConnection?,
        editorInfo: EditorInfo?,
        resources: Resources,
        wasShiftActive: Boolean = false,  // v1.32.926: Track if shift was latched when swipe started
        wasShiftLocked: Boolean = false,  // v1.33.8: Track if shift was LOCKED (caps lock) when swipe started
        control: SwipeCommitControl? = null,
        // Short-word fix (2026-10-07): the UNSMOOTHED trace plus one finger-lift sample, for
        // the CTC encoder only (it was trained on raw samples). swipePath/timestamps stay the
        // recognizer's smoothed path, which the geometric engine was tuned on. Null (callers
        // without a recognizer trace) → CTC falls back to swipePath.
        ctcTrace: RawSwipeTrace? = null,
    ) {
        if (closed || control?.isCurrent() == false) { control?.complete(null); return }
        // Claim this swipe's place in the commit order (robustness audit 2026-12-10, F11; review
        // 2026-11-14 M16). Every path below resolves it exactly once: a commit through
        // [SwipeCommitOrder.deliver], which waits for every earlier swipe, or an abandon.
        val sequence = commitOrder().claim()
        // v1.32.926: Store shift state for capitalize first letter in onSuggestionSelected
        wasShiftActiveAtSwipeStart = wasShiftActive
        // v1.33.8: Store caps lock state for ALL CAPS transformation in onSuggestionSelected
        wasShiftLockedAtSwipeStart = wasShiftLocked

        // Clear auto-inserted word tracking when new swipe starts
        contextTracker.clearLastAutoInsertedWord()

        // F10 (robustness audit 2026-12-10): a password field without the opt-in is never decoded.
        // The touch layer already treats gestures there as taps (Config.snapshotSwipeTyping); a
        // swipe that still arrives (the field changed under it) types its first letter, through
        // the same result pipeline, whose password guard types exactly that letter.
        if (SuggestionBar.isPasswordField(editorInfo) && !config.swipe_on_password_fields) {
            val first = swipedKeys.firstOrNull()?.keys?.get(0)?.takeIf { it.getKind() == KeyValue.Kind.Char }?.getChar()
            if (first == null) { abandonSwipe(sequence, control); return }
            // Checked against the live field in its turn like every decoded slate (audit M-17):
            // held behind a slow decode, the letter could land in whatever field came next.
            deliverSlate(sequence, control, ic, editorInfo, "password letter", capture = null, reportCommittedWord = false) {
                handlePredictionResults(listOf(first.toString()), listOf(100), ic, editorInfo, resources, wasShiftActive, wasShiftLocked,
                    commitGuard = control?.commitGuard)
            }
            return
        }
        // No live `swipe_typing_enabled` check here (robustness audit 2026-12-10, F8): the touch
        // layer decided this gesture was a word under the snapshot it captured at touch-down
        // (Pointers only latches or classifies a word with swipe typing on). Re-reading the live
        // flag at the swipe's END dropped a swipe whose setting flipped mid-gesture (turning on
        // "short swipes only" does that) with nothing typed.
        // A one-key letter segment is an observed explicit choice, not a failed-decode guess.
        // English I/a are valid words even though their path cannot satisfy model length gates.
        // The language is the one the engines below decode, which a layout may bind.
        val swipeLanguage = swipeLanguageOn(keyboardView.getKeyboard()).language
        if (control != null && swipeLanguage == "en" && swipedKeys.distinct().size == 1) {
            val char = swipedKeys.first().keys[0]?.takeIf { it.getKind() == KeyValue.Kind.Char }?.getChar()
            if (char == 'i' || char == 'a') {
                deliverSlate(sequence, control, ic, editorInfo, "one-key", capture = null) {
                    contextTracker.setWasLastInputSwipe(true)
                    handlePredictionResults(listOf(char.toString()), listOf(100), ic, editorInfo, resources, wasShiftActive, wasShiftLocked, commitGuard = control.commitGuard)
                }
                return
            }
        }
        // WP9 R-1 step 7: mode+layout-routed engine selection (swipe_engine_mode pref —
        // ctc (default) = CTC trie-beam on Latin layouts, geometric elsewhere;
        // geometric = SHARK2 everywhere). One engine owns each swipe end-to-end; both feed
        // the same SuggestionHandler seam downstream. The router is total — there is no
        // "no engine" outcome, so every layout swipes.
        when (SwipeEngineRouter.route(
            keyboardView.getKeyboard(), SwipeEngineRouter.Mode.fromPref(config.swipe_engine_mode)
        )) {
            SwipeEngineRouter.Engine.GEOMETRIC -> performGeometricSwipeTyping(
                swipedKeys, swipePath, timestamps, ic, editorInfo, resources,
                wasShiftActive, wasShiftLocked, control, rawTrace = ctcTrace, sequence = sequence
            )
            SwipeEngineRouter.Engine.CTC -> performCtcSwipeTyping(
                swipedKeys, swipePath, timestamps, ic, editorInfo, resources,
                wasShiftActive, wasShiftLocked, control, ctcTrace, sequence
            )
        }
    }

    /**
     * Cross-engine swipe COMMIT order (robustness audit 2026-12-10, F11; review 2026-11-14 M16):
     * a swipe's word is committed only after every earlier swipe's, whichever engine and decode
     * finish first, and no word is dropped for being late. Main thread only. Created on first use
     * (the coordinator is allocated without its constructor in JVM tests).
     */
    private var _commitOrder: SwipeCommitOrder? = null

    private fun commitOrder(): SwipeCommitOrder =
        _commitOrder ?: SwipeCommitOrder().also { _commitOrder = it }

    /**
     * Commits a decoded slate for swipe [sequence] in its turn ([commitOrder]). The field check
     * runs at commit time, since an earlier slow decode may have held this one back while the
     * field changed.
     *
     * [capture] is THIS swipe's ML trace ([beginSwipeCapture]). It becomes [currentSwipeData]
     * only when the swipe commits (change audit 2026-12-18, finding 7): with two swipes queued
     * (F11), the field written at dispatch held the second swipe's trace when the first word
     * was stored, pairing word 1 with trace 2. Null for a slate no engine decoded.
     *
     * [reportCommittedWord] false tells [control] nothing was committed as a word (the first
     * letter of a swipe in a password field).
     */
    private fun deliverSlate(
        sequence: Long,
        control: SwipeCommitControl?,
        ic: InputConnection?,
        editorInfo: EditorInfo?,
        engineName: String,
        capture: SwipeMLData?,
        reportCommittedWord: Boolean = true,
        commit: () -> Unit,
    ) {
        // A swipe SwipeCommitOrder already gave up on (its stale limit, or a clear) drops this
        // delivery unrun; its control must still be acknowledged, or a continuous phrase waiting
        // on it stalls (change audit 2026-12-18, finding 9).
        if (!commitOrder().isPending(sequence)) { control?.complete(null); return }
        commitOrder().deliver(sequence) {
            if (closed || control?.isCurrent() == false) { control?.complete(null); return@deliver }
            if (isReplayInputStillCurrent(ic, editorInfo)) {
                currentSwipeData = capture
                control?.prepareCommit()
                commit()
                control?.complete(if (reportCommittedWord) contextTracker.getLastAutoInsertedWord() else null)
            } else {
                // A continuous phrase waits for this acknowledgement; never leave it pending.
                control?.complete(null)
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) android.util.Log.d(TAG, "Dropping $engineName decode: input field changed since swipe")
            }
        }
    }

    /** Swipe [sequence] ends with nothing to commit (later swipes stop waiting for it). */
    private fun abandonSwipe(sequence: Long, control: SwipeCommitControl?) {
        commitOrder().abandon(sequence)
        control?.complete(null)
    }

    /**
     * Marks swipe state + prepares the ML trace capture shared by BOTH engines (WP9 step 8):
     * sets `wasLastInputSwipe`, snapshots the raw path/timestamps into the returned capture (which
     * [deliverSlate] makes [currentSwipeData] when this swipe commits), and
     * records the gesture tracker's key sequence (ML data only — each engine recalculates keys
     * from the raw path independently).
     *
     * [engine] tags the capture with the decoder that produced its suggestions — the only
     * two values written today are [SwipeMLData.ENGINE_CTC] and
     * [SwipeMLData.ENGINE_GEOMETRIC], one per call site, since those are the only two
     * engines that survive ([SwipeMLData.ENGINE_NEURAL] is retained for READING exports
     * captured before the neural engine's removal on 2026-08-18). The layout name is read
     * from the live keyboard. Audit n-2 (2026-08-11): without those two fields a
     * ЙЦУКЕН/Dvorak geometric trace is indistinguishable from a QWERTY CTC one in an ML
     * export, so a future model-training corpus built from exports would silently mix
     * incompatible key geometries.
     */
    private fun beginSwipeCapture(
        swipedKeys: List<KeyboardData.Key>,
        swipePath: List<android.graphics.PointF>?,
        timestamps: List<Long>?,
        resources: Resources,
        engine: String,
        rawTrace: RawSwipeTrace? = null,
    ): SwipeMLData {
        // Mark that last input was a swipe for ML data collection
        contextTracker.setWasLastInputSwipe(true)

        // Prepare ML data (will be saved if user selects a prediction)
        val metrics = resources.displayMetrics
        val capture = SwipeMLData(
            "", "user_selection",
            metrics.widthPixels, metrics.heightPixels,
            keyboardView.height,
            layoutName = keyboardView.getKeyboard()?.name ?: SwipeMLData.UNKNOWN,
            engine = engine
        )

        // Add swipe path points with timestamps
        if (swipePath != null && timestamps != null && swipePath.size == timestamps.size) {
            swipePath.indices.forEach { i ->
                val point = swipePath[i]
                val timestamp = timestamps[i]
                capture.addRawPoint(point.x, point.y, timestamp)
            }
        }

        // The CTC encoder's raw trace (unsmoothed + lift), whichever engine decodes: the
        // smoothed path above is not what CTC featurizes (typing audit, 2026-10-08).
        rawTrace?.let { trace ->
            for (i in trace.points.indices) {
                capture.addRawTracePoint(trace.points[i].x, trace.points[i].y, trace.timestamps[i])
            }
        }

        // Build key sequence from swiped keys for ML data ONLY
        swipedKeys.forEach { key ->
            key.keys[0]?.let { kv ->
                if (kv.getKind() == KeyValue.Kind.Char) {
                    capture.addRegisteredKey(kv.getChar().toString())
                }
            }
        }

        // Swipe Playground (2026-09-03): snapshot the ACTIVE layout's per-key hit-test
        // boxes into the trace. Captured here — at swipe time, from the same
        // KeyboardGeometry rect math hit-testing uses — because a later layout switch
        // would make a results-time snapshot describe the wrong keyboard. Char keys only:
        // occlusion analysis relates the finger path to letters, and modifier/edge cells
        // would double the payload for no analytical value. Raw px in the keyboard-view
        // frame, the same frame the raw touch points were sampled in (see KeyGeom KDoc).
        val kb = keyboardView.getKeyboard()
        val geomParams = keyboardView.geometryParams()
        if (kb != null && geomParams != null) {
            capture.setKeyGeometry(
                tribixbite.cleverkeys.a11y.KeyboardGeometry.computeKeyRects(kb, geomParams)
                    .mapNotNull { kr ->
                        kr.kv.takeIf { it.getKind() == KeyValue.Kind.Char }?.let {
                            SwipeMLData.KeyGeom(
                                it.getChar().toString(),
                                kr.bounds.left, kr.bounds.top,
                                kr.bounds.right, kr.bounds.bottom
                            )
                        }
                    }
            )
        }
        return capture
    }

    // ── WP9 R-1 steps 7-8: geometric engine path (non-QWERTY layouts) ──────────────────

    /** Test override for where [recordDecodeTime] writes; null means [SwipePerformanceStats]. */
    internal var performanceStatsRecorder: ((Long) -> Unit)? = null

    /**
     * Counts a decode that began at [startedNanos] and just answered (audit M-14: nothing had
     * written these figures since the neural engine went). Not for a password field or one that
     * asks for no personalized learning; the user's consent is checked by the store.
     */
    private fun recordDecodeTime(startedNanos: Long, editorInfo: EditorInfo?) {
        if (SuggestionBar.isPasswordField(editorInfo)) return
        if (editorInfo != null && !LearningGate.fieldAllowsPersonalizedLearning(editorInfo.imeOptions)) return
        val elapsedMs = (System.nanoTime() - startedNanos) / 1_000_000L
        val record = performanceStatsRecorder ?: { ms -> SwipePerformanceStats.getInstance(context).recordPrediction(ms) }
        runCatching { record(elapsedMs) }.onFailure { android.util.Log.w(TAG, "Decode time not recorded", it) }
    }

    private var geometricAdapter: GeometricEngineAdapter? = null

    private fun geometricAdapterOrCreate(): GeometricEngineAdapter =
        geometricAdapter ?: GeometricEngineAdapter(context).also { geometricAdapter = it }

    /**
     * Decodes a non-QWERTY swipe with the geometric engine (off the main thread) and feeds
     * the result into the SAME pipeline as CTC results — [handlePredictionResults] →
     * [SuggestionHandler.handleSwipePredictionResults] — so the geometric path inherits the
     * password guard, possessive augmentation, shift/caps transform, and THE commit engine.
     * An empty decode (no dictionary for the language, dead layout, degenerate trace) flows
     * through as an empty prediction list → the pipeline clears the bar.
     */
    private fun performGeometricSwipeTyping(
        swipedKeys: List<KeyboardData.Key>,
        swipePath: List<android.graphics.PointF>?,
        timestamps: List<Long>?,
        ic: InputConnection?,
        editorInfo: EditorInfo?,
        resources: Resources,
        wasShiftActive: Boolean,
        wasShiftLocked: Boolean,
        control: SwipeCommitControl? = null,
        // ML capture only: the geometric engine always decodes the smoothed swipePath.
        rawTrace: RawSwipeTrace? = null,
        // This swipe's place in [commitOrder], claimed in handleSwipeTyping (F11).
        sequence: Long,
    ) {
        if (swipePath.isNullOrEmpty() || timestamps == null) { abandonSwipe(sequence, control); return }
        val keyboard = keyboardView.getKeyboard() ?: run { abandonSwipe(sequence, control); return }
        val params = keyboardView.geometryParams() ?: run { abandonSwipe(sequence, control); return }
        val frameW = keyboardView.width.toFloat()
        val frameH = keyboardView.height.toFloat()
        if (frameW <= 0f || frameH <= 0f) { abandonSwipe(sequence, control); return }

        // Same swipe-state + ML-trace capture as the CTC path (D5 collection works
        // identically for geometric selections), tagged with the geometric engine + layout
        // so ML exports stay separable from QWERTY/CTC traces (audit n-2).
        val capture = beginSwipeCapture(swipedKeys, swipePath, timestamps, resources, SwipeMLData.ENGINE_GEOMETRIC, rawTrace)

        val languageChoice = swipeLanguageOn(keyboard)
        val language = languageChoice.language
        val decodeStarted = System.nanoTime()
        geometricAdapterOrCreate().decodeAsync(
            keyboard, params, frameW, frameH, swipePath, timestamps, language
        ) { result ->
            recordDecodeTime(decodeStarted, editorInfo)
            if (control?.isCurrent() == false) { abandonSwipe(sequence, control); return@decodeAsync }
            // F11: committed in swipe order, after every earlier swipe (a CTC failure re-decoded
            // here may finish after a newer swipe; its word still goes first). The replayed
            // InputConnection/EditorInfo are checked at commit time (audit M-2): a decode can land
            // after the field changed (cold Tier-A build takes 150-400 ms).
            deliverSlate(sequence, control, ic, editorInfo, "geometric", capture) {
                handlePredictionResults(
                    result.words, result.scores, ic, editorInfo, resources,
                    wasShiftActive, wasShiftLocked,
                    // M2: tag with the engine that ACTUALLY decoded (a hybrid/ctc-mode
                    // non-QWERTY swipe is geometric, not the mode's namesake engine).
                    // ARC-097: derived from the routed Engine rather than written as an
                    // origin literal, so the engine→origin mapping has exactly ONE
                    // implementation — the one SuggestionProvenanceTest pins for totality.
                    SuggestionOrigin.forRoutedEngine(SwipeEngineRouter.Engine.GEOMETRIC),
                    languages = languageChoice.labels(result.words.size),
                    commitGuard = control?.commitGuard
                )
            }
        }
    }

    // ── G5: CTC engine path (QWERTY-Latin layouts under ctc mode) ───────────────────────

    /**
     * The language a swipe on [keyboard] is decoded in: the dictionary's current one (the primary,
     * or the layout's own binding), or the active secondary on a board the primary is not written
     * in ([SwipeLanguageChoice], #31). The dispatchers and the prewarm all ask here.
     *
     * TODO: a swiped word's correction offer and dictionary add are still filed under the
     * primary ([SuggestionHandler.activeLanguageCode]), as a tapped secondary word's are.
     */
    private fun swipeLanguageOn(keyboard: KeyboardData?): SwipeLanguageChoice.Choice =
        SwipeLanguageChoice.choose(
            layoutScript = keyboard?.script,
            primary = predictionCoordinator.getDictionaryManager()?.getCurrentLanguage()
                ?: config.primary_language,
            secondary = config.active_secondary_language,
        )

    private var ctcAdapter: CtcEngineAdapter? = null

    private fun ctcAdapterOrCreate(): CtcEngineAdapter =
        ctcAdapter ?: CtcEngineAdapter(context).also { ctcAdapter = it }

    /**
     * Decodes a swipe with the CTC engine (off the main thread) and feeds the result
     * into the SAME pipeline as geometric results — [handlePredictionResults]
     * → [SuggestionHandler.handleSwipePredictionResults] — inheriting the password
     * guard, possessive augmentation, shift/caps transform, and THE commit engine.
     * A degenerate trace flows through as an empty prediction list → the pipeline clears the bar.
     * A decode that FAILS does not: since ARC-083 the adapter reports it through
     * `onDecodeFailure` and this swipe is re-dispatched to [performGeometricSwipeTyping],
     * because an empty slate is indistinguishable from "no candidates" downstream.
     *
     * Audit M1 — the CTC model is layout-agnostic but the lexicon + λ preset are
     * per-language, and only the languages [tribixbite.cleverkeys.swipe.ctc.CtcLanguageSupport]
     * reports are served (en/fr/de/es, it/pt/sv on the provisional tier, ru on the val-only tier,
     * **plus any imported Latin language pack this device measured as a–z-typeable** —
     * [tribixbite.cleverkeys.swipe.ctc.CtcImportedPackSupport], 2026-08-29), so the active
     * language is read BEFORE dispatch: an unserved-language swipe falls through to
     * [performGeometricSwipeTyping]. Net ctc-mode semantics: CTC(served language,
     * alphabet-complete layout) / geometric(everything else) — every cell keeps swipe.
     * The adapter keeps its own language gate as defense-in-depth.
     *
     * The dynamic half deliberately flows through the SAME `supportsLanguage` gate rather than a
     * parallel check: `CtcLanguageSupport.sourceFor` consults the static table first and the
     * installed packs on a miss, so the dispatcher, the prewarm, `CtcScoringParams.presetFor` and
     * the settings fallback card all resolve one membership answer. Nothing below changed when
     * imported packs became serveable, which is the point.
     */
    private fun performCtcSwipeTyping(
        swipedKeys: List<KeyboardData.Key>,
        swipePath: List<android.graphics.PointF>?,
        timestamps: List<Long>?,
        ic: InputConnection?,
        editorInfo: EditorInfo?,
        resources: Resources,
        wasShiftActive: Boolean,
        wasShiftLocked: Boolean,
        control: SwipeCommitControl? = null,
        ctcTrace: RawSwipeTrace? = null,
        // This swipe's place in [commitOrder], claimed in handleSwipeTyping (F11).
        sequence: Long,
    ) {
        val languageChoice = swipeLanguageOn(keyboardView.getKeyboard())
        val language = languageChoice.language
        // GH #186/#61: the ACTIVE secondary (null on a layout with a language binding), so a
        // bound layout's swipes never merge in another language's lexicon. Null too when the
        // secondary is itself the decode language ([SwipeLanguageChoice]).
        val secondaryLanguage = languageChoice.secondary
            ?.takeIf { it != language && CtcEngineAdapter.supportsLanguage(it) }
        if (!CtcEngineAdapter.supportsLanguage(language)) {
            // M1: CTC serves only the languages CtcLanguageSupport reports (en/fr/de/es, the
            // provisional it/pt/sv since 2026-08-18, ru since 2026-08-29, and since the same day
            // any imported Latin pack measured a–z-typeable), so any other language falls through
            // to the geometric engine, which decodes ANY layout in ANY language. Before
            // 2026-08-18 the QWERTY-Latin family fell through to the neural transformer instead;
            // with that engine removed this is unconditional. This is the cell a Ukrainian- or
            // Turkish-on-QWERTY user lands in — Dutch left it when its pack became serveable, and
            // it must never return without dispatching.
            performGeometricSwipeTyping(
                swipedKeys, swipePath, timestamps, ic, editorInfo, resources,
                wasShiftActive, wasShiftLocked, control, rawTrace = ctcTrace, sequence = sequence
            )
            return
        }
        if (swipePath.isNullOrEmpty() || timestamps == null) { abandonSwipe(sequence, control); return }
        val keyboard = keyboardView.getKeyboard() ?: run { abandonSwipe(sequence, control); return }
        val params = keyboardView.geometryParams() ?: run { abandonSwipe(sequence, control); return }
        val frameW = keyboardView.width.toFloat()
        val frameH = keyboardView.height.toFloat()
        if (frameW <= 0f || frameH <= 0f) { abandonSwipe(sequence, control); return }

        // Three reasons to hand this swipe to geometric, checked together because they have the
        // same remedy:
        //  1. the router gates on layout METADATA (the script attribute), but this layout may
        //     still lack one of the ACTIVE LANGUAGE's alphabet keys, so no CtcLayout can be built
        //     and the bar would be left empty. Geometric decodes it fine. Memoized — the decode
        //     below reuses this geometry build. Since the multi-script wiring the alphabet is
        //     per language, so the language has to be passed in: `cyrl_jcuken_ru` supports ru and
        //     not en, `latn_qwerty_us` the reverse;
        //  2. the ONNX session for THIS LANGUAGE'S encoder failed to load
        //     MAX_MODEL_LOAD_ATTEMPTS times and latched. Without this check the decode returns
        //     an EMPTY slate, which the shared pipeline cannot distinguish from "no candidates"
        //     — the bar clears and swipe silently stops working, with nothing logged at the
        //     point of failure and nothing for the user to act on. That was the app's only
        //     remaining path to no engine at all once `ctc` became the default and neural was
        //     deleted. The latch is per model asset, so a dead script graph cannot disable
        //     English;
        //  3. the language's lexicon SOURCE is absent. New with the multi-script wiring: a
        //     langpack-sourced language (ru) is served only while its pack is installed, and
        //     `pref_primary_language` is a plain string a backup import can set to a language
        //     whose pack was never imported. Same empty-slate failure as (2) if unchecked.
        val ctcAdapter = ctcAdapterOrCreate()
        if (ctcAdapter.isModelPermanentlyUnavailable(language) ||
            !ctcAdapter.hasLexiconSource(language) ||
            !ctcAdapter.supportsLayout(keyboard, params, frameW, frameH, language)
        ) {
            performGeometricSwipeTyping(
                swipedKeys, swipePath, timestamps, ic, editorInfo, resources,
                wasShiftActive, wasShiftLocked, control, rawTrace = ctcTrace, sequence = sequence
            )
            return
        }

        // Same swipe-state + ML-trace capture as the geometric path, tagged with
        // the CTC engine + layout so ML exports stay separable per decoder (audit n-2).
        val capture = beginSwipeCapture(swipedKeys, swipePath, timestamps, resources, SwipeMLData.ENGINE_CTC, ctcTrace)

        // The CTC encoder featurizes the unsmoothed trace (+ lift sample) when the gesture layer
        // supplied one; every geometric hand-off in this function keeps the smoothed swipePath.
        val decodeStarted = System.nanoTime()
        ctcAdapterOrCreate().decodeAsync(
            keyboard, params, frameW, frameH,
            ctcTrace?.points ?: swipePath, ctcTrace?.timestamps ?: timestamps,
            language, secondaryLanguage,
            onDecodeFailure = {
                // ARC-083 — the fourth reason to hand this swipe to geometric, and the only one
                // that cannot be checked before dispatch: the decode itself failed. The three
                // gates above cover state that is knowable up front (unserved language,
                // letter-incomplete layout, LATCHED session, absent lexicon source); this covers
                // a TRANSIENT fault — an ORT hiccup inside session.run, a decode racing a
                // layout/trie swap, an encoder load failing for the first time. Nothing latched,
                // so CTC serves the next swipe as usual; this one gets the engine that can still
                // decode it, instead of the empty slate that used to clear the bar
                // indistinguishably from "no candidates". Runs on the main thread (the adapter
                // posts it), which is where performGeometricSwipeTyping must be called.
                //
                // Terminal: the geometric path never routes back here, so a failure costs at
                // most one extra decode per swipe, and a geometric failure falls through to its
                // own empty result — the final fallback.
                //
                // F11 (robustness audit 2026-12-10): a newer swipe no longer cancels this one.
                // Its geometric result is committed in this swipe's turn ([commitOrder]), before
                // any newer word, so re-decoding it cannot reorder them (review 2026-11-14 M16).
                if (!commitOrder().isPending(sequence)) {
                    control?.complete(null) // abandoned meanwhile (stale, or the coordinator closed)
                } else if (control?.isCurrent() != false && isReplayInputStillCurrent(ic, editorInfo)) {
                    performGeometricSwipeTyping(
                        swipedKeys, swipePath, timestamps, ic, editorInfo, resources,
                        wasShiftActive, wasShiftLocked, control, rawTrace = ctcTrace, sequence = sequence
                    )
                } else {
                    abandonSwipe(sequence, control)
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) android.util.Log.d(TAG, "Dropping CTC geometric fallback: input changed")
                }
            },
        ) { result ->
            recordDecodeTime(decodeStarted, editorInfo)
            if (control?.isCurrent() == false) { abandonSwipe(sequence, control); return@decodeAsync }
            // F11: committed in swipe order (an earlier swipe on the other engine, or a slow cold
            // decode, goes first). The replayed InputConnection/EditorInfo are checked at commit
            // time (audit M-2): the cold path builds the ONNX session + 98k-word trie, and a
            // same-field restart or an app switch replaces both handles.
            deliverSlate(sequence, control, ic, editorInfo, "CTC", capture) {
                handlePredictionResults(
                    result.words, result.scores, ic, editorInfo, resources,
                    wasShiftActive, wasShiftLocked,
                    // M2: this dispatch IS the CTC adapter, so the tag is exact.
                    // ARC-097: same single-implementation rule as the geometric callback.
                    SuggestionOrigin.forRoutedEngine(SwipeEngineRouter.Engine.CTC),
                    // CK-150-024: non-null only for a dual-language merged slate, or for one
                    // decoded in the secondary because the board cannot write the primary.
                    result.languages ?: languageChoice.labels(result.words.size), control?.commitGuard
                )
            }
        }
    }

    /**
     * Proactive background warm-up of the geometric/CTC engine (WP9 step 8 duty 4): called on
     * keyboard shows (CleverKeysService.onStartInputView, a rotation's included), on a switch of the
     * text layout (PreferenceUIUpdateHandler) and after a language or lexicon change, so the
     * first swipe avoids the synchronous cold build (geometric: 150-400 ms Tier-A index; ctc: ONNX session +
     * 98k-word trie). Posted to the view so the frame dimensions are the post-layout ones;
     * a no-op unless the router would pick GEOMETRIC or CTC.
     *
     * [rewarm] true (a lexicon or settings change, [CleverKeysService.requestGeometricRewarm])
     * replaces a warm-up already in flight, which may be building the previous lexicon; false
     * (a keyboard show) keeps one for the same languages (CTC) or the same layout and language
     * (geometric, audit M-20) running instead of restarting it, so a show/hide faster than the
     * build no longer restarts it on every show
     * ([PredictionTaskRunner.submitBackgroundUnlessRunning], 2026-12-11).
     */
    fun prewarmGeometricEngine(rewarm: Boolean = false) {
        if (closed || !config.swipe_typing_enabled) return
        val mode = SwipeEngineRouter.Mode.fromPref(config.swipe_engine_mode)
        keyboardView.post {
            if (closed) return@post
            val keyboard = keyboardView.getKeyboard() ?: return@post
            val params = keyboardView.geometryParams() ?: return@post
            val frameW = keyboardView.width.toFloat()
            val frameH = keyboardView.height.toFloat()
            if (frameW <= 0f || frameH <= 0f) return@post
            // The dispatcher's own choice, so the engine warmed is the one the next swipe uses.
            val languageChoice = swipeLanguageOn(keyboard)
            val language = languageChoice.language
            when (SwipeEngineRouter.route(keyboard, mode)) {
                SwipeEngineRouter.Engine.GEOMETRIC ->
                    geometricAdapterOrCreate().warmUpAsync(keyboard, params, frameW, frameH, language, supersedeSameKey = rewarm)
                // G5: front-load the ONNX session + 98k-word trie build (~100-300 ms
                // background) so the first ctc swipe decodes in warm-path time.
                // Warm the engine that will ACTUALLY serve this (layout, language) pair —
                // the CTC dispatch falls through to geometric for an unsupported language
                // or a letter-incomplete Latin layout, and warming CTC for those would
                // leave the real engine cold. `warmUpAsync` itself no-ops on an unsupported
                // language, so the geometric branch here is what actually front-loads the
                // fallthrough case.
                SwipeEngineRouter.Engine.CTC -> {
                    val ctc = ctcAdapterOrCreate()
                    // Same three conditions the dispatcher applies, so prewarm never warms an
                    // engine the next swipe will not use: a dead session means geometric serves
                    // it, and warming CTC would leave geometric cold for the swipe that follows.
                    val ctcServes = !ctc.isModelPermanentlyUnavailable(language) &&
                        CtcEngineAdapter.supportsLanguage(language) &&
                        ctc.hasLexiconSource(language) &&
                        ctc.supportsLayout(keyboard, params, frameW, frameH, language)
                    when {
                        ctcServes -> {
                            // One left over from the previous layout: nobody waits for it (M-20).
                            geometricAdapter?.cancelWarmUp()
                            // Same ACTIVE secondary the dispatcher merges (GH #186/#61).
                            val secondary = languageChoice.secondary
                            ctc.warmUpAsync(
                                keyboard, params, frameW, frameH, language, secondary,
                                supersedeSameLanguages = rewarm,
                            )
                        }
                        // Keep this call on ONE line: CoreImeHygieneDriftTest source-scans
                        // for the literal `geometricAdapterOrCreate().warmUpAsync`.
                        else -> geometricAdapterOrCreate().warmUpAsync(keyboard, params, frameW, frameH, language, supersedeSameKey = rewarm)
                    }
                }
            }
        }
    }
}
