package tribixbite.cleverkeys.stt

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import tribixbite.cleverkeys.R
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/**
 * What the voice controller needs from the keyboard service. Implemented by
 * `VoiceInputBridge` (root package) over the InputConnection, the inline fields, the
 * suggestion bar and the keyboard view; a fake in tests.
 *
 * All calls happen on the main thread.
 */
interface VoiceHost {
    val context: Context
    val prefs: SharedPreferences

    /** How the focused field takes dictation right now. */
    fun fieldKind(): VoiceFieldKind

    /**
     * The field's text before the caret (bounded), or null when it is unknown: BLIND fields
     * (never read) and editors that did not answer the read.
     */
    fun textBefore(kind: VoiceFieldKind): String?

    /** "Auto space after a suggestion" — the trailing-space convention. */
    fun trailingSpace(): Boolean

    /**
     * Identifies the field a write of [kind] would reach now: equal tokens mean the same field,
     * null means there is none. Taken when a period starts and compared before every write and
     * before the microphone opens, so dictation only ever reaches the field it started in.
     */
    fun fieldToken(kind: VoiceFieldKind): Any?

    /** Apply [ops] to the field of [kind]. Returns false when the field is gone or must not take text. */
    fun apply(kind: VoiceFieldKind, ops: List<VoiceTextOp>): Boolean

    /** Show the listening indicator ([loading] while the model loads) with the current tail. */
    fun showListening(loading: Boolean, pendingText: String, onStop: () -> Unit, onCancel: () -> Unit)

    fun hideListening()

    /** A short message in the suggestion bar. */
    fun message(text: String)

    /** A TalkBack announcement (no-op when accessibility is off). */
    fun announce(text: String)

    /** Start the transparent permission activity. */
    fun requestMicPermission()

    /** Open Settings on the Voice input section. */
    fun openVoiceSettings()

    /** Open the app's system settings page (permission blocked). */
    fun openAppSystemSettings()

    /** The language the keyboard is typing in now (`en`, `de`, …), for picking a pack. */
    fun language(): String?

    /** Dictation changed the field: drop the keyboard's typed-word state. */
    fun onFieldEditedExternally()
}

/**
 * Voice input inside the keyboard: the key press → permission gate → model load → microphone →
 * streaming recognition → editor operations loop, driven by the pure [VoiceSessionMachine],
 * [MicPermissionGate] and [VoiceTextPlanner] (docs/specs/voice-input.md).
 *
 * Engine-neutral: the pack is resolved through [SpeechEngineRegistry]; nothing here names an
 * engine. A listening period is split into speech segments at pauses by [SegmentedRecognizer]
 * (one engine session per segment, each segment's final committed as it ends), so it may run
 * up to [VoicePeriodLimits.MAX_SESSION_SECONDS] and stops by itself after
 * [VoicePeriodLimits.IDLE_STOP_SECONDS] without speech
 * (spec FR-10). Threads (spec "Threads and the microphone"): the state machine, UI and editor
 * writes run on the main thread; the model loads on [worker]; each listening period has its own
 * capture thread, which waits for the process's one microphone slot ([MIC_SLOT]), opens the
 * microphone and runs recognition passes. Whatever ends the period closes its microphone at once
 * from a thread of its own, so a pass still running or a read that never returns cannot keep it
 * open. Late results from an abandoned period are dropped by a generation counter, and the
 * machine ignores events that no longer fit its state.
 *
 * Privacy: audio lives only in the capture thread's buffers for the duration of a period; it is
 * never written, logged or sent (the app has no network permission).
 */
class VoiceInputController(
    private val host: VoiceHost,
    private val registry: SpeechEngineRegistry = SpeechEngineRegistry.DEFAULT,
    private val packs: () -> VoicePackManager = { VoicePacks.manager(host.context) },
    // The recorder is drained on its own thread so a slow recognition pass never overruns it.
    private val capture: (sampleRate: Int) -> PcmSource = {
        BufferedPcmSource(MicrophoneCapture(it, AudioManagerMicFocus(host.context)), maxSamples = it * (VoicePeriodLimits.MAX_SESSION_SECONDS + CAPTURE_SLACK_SECONDS), maxQueuedSamples = it * MAX_BACKLOG_SECONDS)
    },
) {
    private val main = Handler(Looper.getMainLooper())
    private val workerThread = HandlerThread("voice-input").apply { start() }
    private val worker = Handler(workerThread.looper)

    private val machine = VoiceSessionMachine()

    /** Bumped for every listening period; a callback carrying an older value is stale. */
    private var generation = 0

    private var kind = VoiceFieldKind.TEXT
    private var planner: VoiceTextPlanner? = null

    // Worker-owned engine cache (loaded on first use, released when idle).
    private var engine: SpeechEngine? = null

    /**
     * The pack [engine] was loaded from, manifest included: a new build of a pack is installed in
     * the directory of the one it replaces, so the directory cannot tell them apart.
     */
    private var enginePack: VoicePackManager.InstalledPack? = null

    /**
     * The language [engine] was last asked for ([ensureEngine]), so a change of packs or of the
     * user's choice can ask which pack that language gets now ([onPacksChanged]). Worker-owned.
     */
    private var engineLanguage: String? = null

    /** The manager this controller listens to for imports and removals ([onPacksChanged]). */
    private var watchedPacks: VoicePackManager? = null

    /**
     * One listening period's capture: its own recogniser, microphone and stop flag, so ending one
     * period can never stop (or fail to stop) another's. Handed to its capture thread; the main
     * thread keeps it in [activePeriod] only until the period ends.
     */
    private class CapturePeriod(val generation: Int, val recognizer: SegmentedRecognizer, val source: PcmSource) {
        /** No more audio wanted: decode what was heard, or nothing after a cancel. */
        @Volatile
        var stopRequested = false
    }

    private var activePeriod: CapturePeriod? = null

    /** The field this period writes to ([VoiceHost.fieldToken]); null = none, nothing is written. */
    private var fieldToken: Any? = null

    private val releaseIdleEngine = Runnable { worker.post { releaseEngine() } }

    val state: VoiceState get() = machine.state

    /** The voice_input key / command. */
    fun onKeyPressed() {
        if (machine.isActive) {
            dispatch(VoiceEvent.Toggle)
            return
        }
        val fieldKind = host.fieldKind()
        val facts = VoicePacks.facts(host.context, host.prefs, fieldRefused = fieldKind == VoiceFieldKind.PASSWORD)
        when (MicPermissionGate.decide(MicPermissionGate.Trigger.KEY_PRESS, facts)) {
            MicPermissionGate.Decision.PROCEED -> {
                kind = fieldKind
                dispatch(VoiceEvent.Toggle)
            }
            MicPermissionGate.Decision.REQUEST_PERMISSION -> host.requestMicPermission()
            MicPermissionGate.Decision.EXPLAIN_BLOCKED ->
                explainThenOpen(MicPermissionGate.Decision.EXPLAIN_BLOCKED, R.string.voice_msg_blocked, host::openAppSystemSettings)
            MicPermissionGate.Decision.EXPLAIN_DISABLED ->
                explainThenOpen(MicPermissionGate.Decision.EXPLAIN_DISABLED, R.string.voice_msg_disabled, host::openVoiceSettings)
            MicPermissionGate.Decision.NEED_PACK ->
                explainThenOpen(MicPermissionGate.Decision.NEED_PACK, R.string.voice_msg_need_pack, host::openVoiceSettings)
            MicPermissionGate.Decision.FIELD_REFUSED -> host.message(text(R.string.voice_msg_password))
        }
    }

    private var lastExplained: MicPermissionGate.Decision? = null
    private var lastExplainedAt = 0L

    /**
     * First press: say what is missing in the bar (opening a screen would hide the keyboard
     * and the message with it). A second press while the message shows opens the screen that
     * fixes it.
     */
    private fun explainThenOpen(decision: MicPermissionGate.Decision, message: Int, open: () -> Unit) {
        val now = android.os.SystemClock.uptimeMillis()
        if (lastExplained == decision && now - lastExplainedAt < EXPLAIN_REPEAT_MILLIS) {
            lastExplained = null
            open()
            return
        }
        lastExplained = decision
        lastExplainedAt = now
        val msg = text(message) + " " + text(R.string.voice_msg_tap_again)
        host.message(msg)
        host.announce(msg)
    }

    /** The bar's ✕, keyboard hidden: abandon any listening period and drop the composing tail. */
    fun cancel() {
        if (machine.isActive) dispatch(VoiceEvent.Cancel)
    }

    /**
     * Another field took the input (`onStartInputView`): end the period without writing.
     * The current connection is the NEW field's; the old field already kept its underlined
     * words when it lost focus, and the keyboard can no longer reach it (spec FR-8).
     */
    fun onFieldChanged() {
        if (machine.isActive) dispatch(VoiceEvent.FieldChanged)
    }

    /**
     * The user is about to edit the field by hand (a key, a paste, a swiped word). The editor
     * replaces a composing span with whatever is committed next, so the underlined words are made
     * ordinary text first; the dictation goes on after the edit.
     */
    fun onManualEdit() {
        val ops = planner?.onManualEdit() ?: return
        if (ops.isEmpty() || !write(ops)) return
        if (machine.state == VoiceState.LISTENING) showPending("")
    }

    /**
     * The editor reported a selection. One made in the middle of a spoken phrase, with no composing
     * span left to write into ([composingStart] < 0), would be replaced by the phrase's next words
     * (or deleted by a cancel's clear), so the period ends without a write. A caret, or a span the
     * editor still underlines, changes nothing.
     */
    fun onSelectionChanged(selStart: Int, selEnd: Int, composingStart: Int) {
        if (selStart == selEnd || composingStart >= 0) return
        if (kind == VoiceFieldKind.TEXT && planner?.phraseOpen == true) onFieldChanged()
    }

    /**
     * A clipboard, emoji or GIF pane's field took typing over or gave it back. A dictation into
     * the app ends when one takes over (its underlined words are kept as text, or the next emoji
     * would replace them), and a dictation into such a field ends when that field is gone.
     */
    fun onInlineFieldsChanged() {
        if (!machine.isActive) return
        if (kind == VoiceFieldKind.INLINE) {
            if (!inOwnField()) onFieldChanged()
        } else if (host.fieldKind() == VoiceFieldKind.INLINE) {
            planner?.onManualEdit()?.let { if (it.isNotEmpty() && inOwnField()) host.apply(kind, it) }
            onFieldChanged()
        }
    }

    /**
     * Memory pressure (`CleverKeysService.onTrimMemory`, `TrimRelease.VOICE_ENGINE`): free the
     * loaded model now instead of [ENGINE_IDLE_MILLIS] after the last period (Android 17 memory
     * plan §5 P2). The shipped engine holds 130-220 MB of native memory (its inference sessions,
     * by pack size) that the platform would otherwise keep charged to the keyboard's process for
     * up to a minute after dictation.
     *
     * Only while no period is preparing or listening: a period in progress keeps its model, and
     * its end starts the usual idle timer. The release is queued on the worker like every other
     * engine operation, so a key press right after it loads a fresh model behind it.
     *
     * @return true when the model (if any) is being released, false when a period kept it.
     */
    fun releaseEngineIfIdle(): Boolean {
        if (machine.isActive) return false
        main.removeCallbacks(releaseIdleEngine)
        worker.post { releaseEngine() }
        return true
    }

    /** Service destroyed: cancel and free the model and the worker thread. */
    fun release() {
        cancel()
        main.removeCallbacks(releaseIdleEngine)
        worker.post {
            releaseEngine()
            watchedPacks?.removeChangeListener(::onPacksChanged)
            watchedPacks = null
            workerThread.quitSafely()
        }
    }

    /**
     * A pack was imported or removed, or the user chose another one, on whatever thread did it:
     * a model whose pack is gone, replaced or no longer the one its language gets is freed now,
     * not a minute later. A running period keeps its model; the next one compares packs itself
     * ([ensureEngine]).
     */
    private fun onPacksChanged() {
        main.post {
            if (machine.isActive) return@post
            worker.post {
                val loaded = enginePack ?: return@post
                val manager = packs()
                if (loaded !in manager.installedPacks() || manager.activePack(engineLanguage) != loaded) releaseEngine()
            }
        }
    }

    // ---- state machine plumbing ----------------------------------------------------------

    private fun dispatch(event: VoiceEvent) {
        for (action in machine.on(event)) perform(action)
    }

    private fun perform(action: VoiceAction) {
        when (action) {
            VoiceAction.Prepare -> prepare()
            VoiceAction.StartStreaming -> startStreaming()
            // The recorder closes now and the capture thread decodes the rest; the bar keeps
            // showing the last partial until the final result replaces it.
            VoiceAction.Finish -> activePeriod?.let(::closeMicrophone)
            is VoiceAction.Apply -> applyHypothesis(action.hypothesis)
            is VoiceAction.ApplySegment -> applySegment(action.hypothesis)
            VoiceAction.Abort -> {
                abortCapture()
                dropTail()
                endPeriod()
                host.announce(text(R.string.voice_announce_cancelled))
            }
            VoiceAction.Release -> {
                abortCapture()
                endPeriod()
                host.announce(text(R.string.voice_announce_stopped))
            }
            VoiceAction.Done -> {
                endPeriod()
                host.announce(text(R.string.voice_announce_stopped))
            }
            is VoiceAction.Report -> {
                abortCapture()
                dropTail()
                endPeriod()
                val msg = text(failureMessage(action.reason))
                host.message(msg)
                host.announce(msg)
            }
        }
    }

    private fun prepare() {
        val gen = ++generation
        fieldToken = host.fieldToken(kind)
        planner = VoiceTextPlanner(kind, host.textBefore(kind), matchSentenceCase = true, trailingSpace = host.trailingSpace())
        host.showListening(loading = true, pendingText = "", onStop = ::onKeyPressed, onCancel = ::cancel)
        main.removeCallbacks(releaseIdleEngine)
        val language = host.language()
        worker.post {
            val failure = try {
                ensureEngine(language)
                null
            } catch (e: NoPackException) {
                VoiceFailure.NO_PACK
            } catch (e: Exception) {
                Log.e(TAG, "Voice model load failed", e)
                VoiceFailure.PACK_UNREADABLE
            } catch (e: OutOfMemoryError) {
                // Uncaught it would end the keyboard. The engine freed what it had opened.
                Log.e(TAG, "Out of memory loading the voice model", e)
                VoiceFailure.PACK_UNREADABLE
            }
            main.post {
                if (gen != generation) return@post
                dispatch(if (failure == null) VoiceEvent.Ready else VoiceEvent.Failed(failure))
            }
        }
    }

    /** Worker thread: load (or reuse) the engine for the active pack. */
    private fun ensureEngine(language: String?) {
        val manager = packs()
        if (watchedPacks !== manager) {
            watchedPacks?.removeChangeListener(::onPacksChanged)
            manager.addChangeListener(::onPacksChanged)
            watchedPacks = manager
        }
        val pack = manager.activePack(language)
        if (pack == null) {
            releaseEngine() // of a pack removed since
            throw NoPackException()
        }
        if (engine != null && enginePack == pack) {
            engineLanguage = language
            return
        }
        releaseEngine()
        val factory = when (val r = registry.resolve(pack.manifest)) {
            is SpeechEngineRegistry.Resolution.Supported -> r.factory
            is SpeechEngineRegistry.Resolution.Unsupported -> throw SpeechEngineException(r.failure.logMessage)
        }
        engine = factory.load(pack.dir, SpeechEngineOptions())
        enginePack = pack
        engineLanguage = language
        Log.i(TAG, "Voice engine loaded: ${pack.manifest.id} ${engine?.memoryReport()}")
    }

    private fun releaseEngine() {
        engine?.close()
        engine = null
        enginePack = null
        engineLanguage = null
    }

    private fun startStreaming() {
        val gen = generation
        val eng = engine ?: run {
            dispatch(VoiceEvent.Failed(VoiceFailure.PACK_UNREADABLE))
            return
        }
        // The field may have changed while the model loaded: never listen for another one.
        if (!inOwnField()) {
            dispatch(VoiceEvent.FieldChanged)
            return
        }
        val period = CapturePeriod(gen, SegmentedRecognizer(eng), capture(eng.sampleRate))
        activePeriod = period
        Thread({ captureLoop(period, eng.sampleRate) }, "voice-capture").start()
    }

    /** The microphone is open: only now does the bar (and TalkBack) say it is listening. */
    private fun onMicrophoneOpen() {
        if (machine.state != VoiceState.LISTENING) return
        showPending("")
        host.announce(text(R.string.voice_announce_listening))
    }

    /**
     * Capture thread: microphone → segmenter → one engine session per segment; results posted
     * to the main thread in order (a segment's final before anything of the next segment).
     */
    private fun captureLoop(period: CapturePeriod, sampleRate: Int) {
        val gen = period.generation
        val r = period.recognizer
        val source = period.source
        val started = System.nanoTime()
        var ownsSlot = false
        var freeModel = false
        try {
            ownsSlot = awaitMicrophoneSlot(period)
            if (r.isCancelled) return
            if (!period.stopRequested) {
                if (!ownsSlot) {
                    Log.w(TAG, "Microphone unavailable: an earlier period still holds it")
                    post(gen) { dispatch(VoiceEvent.Failed(VoiceFailure.MIC_UNAVAILABLE)) }
                    return
                }
                if (!listen(period, sampleRate, started)) return
            }
            val final = if (ownsSlot) r.finish() else NOTHING_HEARD
            if (r.isCancelled) return
            Log.i(TAG, "Voice period: ${r.segmentsFinished} segment(s), ${(System.nanoTime() - started) / 1_000_000} ms")
            // The source can also end by itself with the period still LISTENING: BufferedPcmSource
            // ends the stream at its backlog or length bound, and a device stream may end. Stop
            // the period as a press would, or the machine drops this final (it applies one only
            // while FINISHING) and stays LISTENING with no microphone behind it.
            post(gen) {
                if (machine.state == VoiceState.LISTENING) dispatch(VoiceEvent.Toggle)
                dispatch(VoiceEvent.Final(final))
            }
        } catch (e: Exception) {
            Log.e(TAG, "Voice recognition failed", e)
            post(gen) { dispatch(VoiceEvent.Failed(VoiceFailure.ENGINE_ERROR)) }
        } catch (e: OutOfMemoryError) {
            // Uncaught it would end the keyboard. The model is most of the memory in use: free it.
            Log.e(TAG, "Out of memory recognising speech", e)
            post(gen) { dispatch(VoiceEvent.Failed(VoiceFailure.ENGINE_ERROR)) }
            freeModel = true
        } finally {
            // Returns only once the recorder is released, so the next period's cannot overlap it.
            runCatching { source.close() }
            runCatching { r.close() }
            if (ownsSlot) MIC_SLOT.release()
            // After the session is closed, which the model must outlive.
            if (freeModel) main.post { releaseEngineIfIdle() }
        }
    }

    /**
     * Take [MIC_SLOT], waiting for an abandoned period to finish the pass it is in. False when
     * [period] was stopped meanwhile, or when the slot stayed taken for [SLOT_WAIT_MILLIS].
     */
    private fun awaitMicrophoneSlot(period: CapturePeriod): Boolean {
        val deadline = System.nanoTime() + SLOT_WAIT_MILLIS * 1_000_000
        while (!period.stopRequested) {
            if (MIC_SLOT.tryAcquire(SLOT_POLL_MILLIS, TimeUnit.MILLISECONDS)) return true
            if (System.nanoTime() > deadline) return false
        }
        return false
    }

    /**
     * Open the microphone and recognise until the period stops, then recognise what was spoken
     * before the stop. False when the period ended another way (a failure was posted, or it was
     * cancelled): there is no final result then.
     */
    private fun listen(period: CapturePeriod, sampleRate: Int, started: Long): Boolean {
        val gen = period.generation
        val r = period.recognizer
        val source = period.source
        // Large enough to take a whole backlog in one read: one accept = one decode, so a
        // recogniser that fell behind catches up (BufferedPcmSource returns what is queued).
        val buffer = FloatArray(sampleRate * READ_MAX_SECONDS)
        try {
            source.start()
        } catch (e: MicUnavailableException) {
            Log.w(TAG, "Microphone unavailable: ${e.message}")
            post(gen) { dispatch(VoiceEvent.Failed(VoiceFailure.MIC_UNAVAILABLE)) }
            return false
        } catch (e: SecurityException) {
            post(gen) { dispatch(VoiceEvent.Failed(VoiceFailure.PERMISSION_MISSING)) }
            return false
        }
        post(gen, ::onMicrophoneOpen)
        var autoStopped = false
        while (!period.stopRequested && !r.isCancelled) {
            val n = source.read(buffer)
            if (n < 0) {
                if (period.stopRequested) break // closed under the read: the end, not a failure
                post(gen) { dispatch(VoiceEvent.Failed(VoiceFailure.MIC_UNAVAILABLE)) }
                return false
            }
            if (n == 0) break
            postUpdates(gen, r.accept(buffer.copyOf(n)))
            val stop = if (autoStopped) null else VoicePeriodLimits.autoStop((System.nanoTime() - started) / 1e9, r.inSegment, r.secondsSinceSpeech)
            if (stop != null) {
                autoStopped = true
                Log.i(TAG, "Voice period stops by itself: $stop")
                post(gen) { if (machine.state == VoiceState.LISTENING) dispatch(VoiceEvent.Toggle) }
            }
        }
        source.close()
        // Stop pressed: the recorder is closed. Audio spoken before stop that the recogniser had
        // not reached yet is still queued — decode it (segments may still end in it); the caller
        // runs the final pass of the open segment.
        while (!r.isCancelled) {
            val n = source.read(buffer)
            if (n <= 0) break
            postUpdates(gen, r.accept(buffer.copyOf(n)))
        }
        return !r.isCancelled
    }

    private fun postUpdates(gen: Int, updates: List<SegmentedRecognizer.Update>) {
        for (u in updates) {
            val event = when (u) {
                is SegmentedRecognizer.Update.Partial -> VoiceEvent.Partial(u.hypothesis)
                is SegmentedRecognizer.Update.SegmentFinal -> VoiceEvent.SegmentFinal(u.hypothesis)
            }
            post(gen) { dispatch(event) }
        }
    }

    private fun post(gen: Int, block: () -> Unit) {
        main.post { if (gen == generation) block() }
    }

    /** The field a write reaches now is the one this period started in. */
    private fun inOwnField(): Boolean = fieldToken.let { it != null && host.fieldToken(kind) == it }

    /**
     * Write [ops] to the period's own field. False when nothing was written and the period ended:
     * another field has the input ([VoiceEvent.FieldChanged], no write), or the field refused.
     */
    private fun write(ops: List<VoiceTextOp>): Boolean {
        if (!inOwnField()) {
            dispatch(VoiceEvent.FieldChanged)
            return false
        }
        if (!host.apply(kind, ops)) {
            // The field went away under us: stop listening.
            dispatch(VoiceEvent.Cancel)
            return false
        }
        return true
    }

    /** Cancelled or failed: the underlined words go, if the field is still theirs. */
    private fun dropTail() {
        val ops = planner?.onCancel() ?: return
        if (inOwnField()) host.apply(kind, ops)
    }

    private fun showPending(pendingText: String) =
        host.showListening(loading = false, pendingText = pendingText, onStop = ::onKeyPressed, onCancel = ::cancel)

    /** The user edited the field since the last words: continue from the text as it is now. */
    private fun currentPlanner(): VoiceTextPlanner? = planner?.also {
        if (it.contextStale && inOwnField()) it.refreshContext(host.textBefore(kind))
    }

    private fun applyHypothesis(h: SpeechHypothesis) {
        val p = currentPlanner() ?: return
        val ops = p.onHypothesis(h)
        if (ops.isNotEmpty()) {
            if (!write(ops)) return
            host.onFieldEditedExternally()
        }
        if (!h.isFinal && machine.state == VoiceState.LISTENING) showPending(h.pendingWords.joinToString(" "))
    }

    /**
     * A committed segment: commit its text and continue listening; the bar's pending tail is
     * empty until the next segment speaks.
     */
    private fun applySegment(h: SpeechHypothesis) {
        val p = currentPlanner() ?: return
        val ops = p.onSegmentEnd(h)
        if (ops.isNotEmpty()) {
            if (!write(ops)) return
            host.onFieldEditedExternally()
        }
        if (machine.state == VoiceState.LISTENING) showPending("")
    }

    private fun abortCapture() {
        val period = activePeriod ?: return
        period.recognizer.cancel()
        closeMicrophone(period)
    }

    /**
     * Close [period]'s microphone now, whatever its capture thread is doing. On a thread of its
     * own because a close may wait for the recorder's reader (the main thread must not), and the
     * capture thread may be inside a pass or a read that never returns.
     */
    private fun closeMicrophone(period: CapturePeriod) {
        if (period.stopRequested) return
        period.stopRequested = true
        Thread({
            try {
                period.source.close()
            } catch (e: Exception) {
                Log.w(TAG, "Closing the microphone failed: ${e.message}")
            }
        }, "voice-mic-close").start()
    }

    private fun endPeriod() {
        generation++
        activePeriod = null
        fieldToken = null
        planner = null
        host.hideListening()
        main.removeCallbacks(releaseIdleEngine)
        main.postDelayed(releaseIdleEngine, ENGINE_IDLE_MILLIS)
    }

    private fun failureMessage(reason: VoiceFailure): Int = when (reason) {
        VoiceFailure.NO_PACK -> R.string.voice_msg_need_pack
        VoiceFailure.PACK_UNREADABLE -> R.string.voice_msg_pack_unreadable
        VoiceFailure.ENGINE_ERROR -> R.string.voice_msg_engine_error
        VoiceFailure.MIC_UNAVAILABLE -> R.string.voice_msg_mic_unavailable
        VoiceFailure.PERMISSION_MISSING -> R.string.voice_msg_permission
        VoiceFailure.FIELD_REFUSED -> R.string.voice_msg_password
    }

    private fun text(id: Int): String = host.context.getString(id)

    private class NoPackException : Exception()

    companion object {
        private const val TAG = "VoiceInput"

        /**
         * The process's one microphone (and recognition) slot. Held by a capture thread from before
         * it opens the microphone until its recorder and session are released, so periods never
         * overlap, not even across a recreated keyboard service.
         */
        private val MIC_SLOT = Semaphore(1)

        /** How often a waiting period checks whether it was stopped. */
        private const val SLOT_POLL_MILLIS = 50L

        /** Longer than any recognition pass; past it the recorder before is stuck in the system. */
        private const val SLOT_WAIT_MILLIS = 10_000L

        /** The result of a period stopped before its microphone opened. */
        private val NOTHING_HEARD = SpeechHypothesis("", 0, isFinal = true)

        /** Largest single read from the buffered microphone (a backlog decoded in one pass). */
        private const val READ_MAX_SECONDS = 8

        /**
         * Audio the buffered microphone may hold not yet recognised (~4.5 MB): a recogniser
         * this far behind is not catching up, and the period ends as if the recorder had.
         */
        private const val MAX_BACKLOG_SECONDS = 70

        /** Recorder audio allowed beyond the session limit (the stop is posted, then acted on). */
        private const val CAPTURE_SLACK_SECONDS = 10


        /** A second key press within this window opens the screen an explanation names. */
        private const val EXPLAIN_REPEAT_MILLIS = 4_000L

        /** Free the model this long after the last period (RAM matters in an IME process). */
        private const val ENGINE_IDLE_MILLIS = 60_000L
    }
}
