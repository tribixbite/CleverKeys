package tribixbite.cleverkeys.stt.gemini

import tribixbite.cleverkeys.stt.SpeechHypothesis
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * One real-time streaming dictation session against `gemini-transcribe-live-1`
 * over `BidiGenerateContent` v1beta.
 *
 * Behaviour matches the Gemini Live Transcribe contract:
 *  - **SMART mode** (`mode="SMART"`): `inputTranscription.text` returns the full
 *    cumulative/updated transcript for the session (treat null/omitted as `""`), so we replace
 *    [smartBuffer] instead of appending and emit it as a revisable hypothesis until [finish].
 *  - **VERBATIM mode** (`mode="VERBATIM"`): each `inputTranscription` finalizes the current
 *    utterance immediately via [Listener.onSegmentFinal], committing words as you speak.
 *  - In both modes, `interimInputTranscription.text` is kept separate from the committed buffer
 *    and shown as a pending preview via [Listener.onPartial].
 *
 * Threading: [connect] and [sendAudio] / [finish] run on the caller's worker/capture thread;
 * callbacks fire on the WebSocket reader thread. [cancel] and [close] are safe from any thread.
 */
class GeminiLiveSession(
    private val apiKey: String,
    private val mode: String = GeminiVoiceConfig.MODE_SMART,
    private val languageCode: String? = null,
    private val translateTargetCode: String? = null,
    private val customVocabulary: List<String> = emptyList(),
    private val sampleRate: Int = GeminiVoiceConfig.SAMPLE_RATE,
    private val listener: Listener,
    private val webSocketFactory: () -> GeminiWebSocket = {
        GeminiWebSocket(apiKey = apiKey)
    },
    private val setupTimeoutMs: Long = DEFAULT_SETUP_TIMEOUT_MS,
    private val finishTimeoutMs: Long = DEFAULT_FINISH_TIMEOUT_MS,
) : Closeable {

    interface Listener {
        /** A live partial update (interim transcript or SMART cumulative buffer). */
        fun onPartial(hypothesis: SpeechHypothesis)

        /** A finalized utterance in VERBATIM mode (commit and keep listening). */
        fun onSegmentFinal(hypothesis: SpeechHypothesis)

        /** A fatal transport or API error ended the session. */
        fun onError(message: String, cause: Throwable? = null)
    }

    private val isTranslateMode = !translateTargetCode.isNullOrBlank()
    private val isSmartMode = !isTranslateMode && !mode.equals(GeminiVoiceConfig.MODE_VERBATIM, ignoreCase = true)
    private val setupLatch = CountDownLatch(1)
    private val finishLatch = CountDownLatch(1)
    private val cancelled = AtomicBoolean(false)
    private val finishing = AtomicBoolean(false)
    private val errorReported = AtomicBoolean(false)
    private val setupError = AtomicReference<Throwable?>(null)

    @Volatile
    private var socket: GeminiWebSocket? = null

    @Volatile
    private var readerThread: Thread? = null

    /** SMART mode cumulative document buffer (replace, never append). */
    @Volatile
    private var smartBuffer = ""

    /** Live Translate cumulative translated output buffer (`outputTranscription`). */
    @Volatile
    private var translateBuffer = ""

    /** Latest interim tail (kept separate from [smartBuffer]). */
    @Volatile
    private var lastInterim = ""

    val isCancelled: Boolean get() = cancelled.get()

    /** Connect, send `setup`, and block until `setupComplete` arrives (or throw on error). */
    fun connect() {
        if (cancelled.get()) return
        val ws = webSocketFactory()
        socket = ws
        ws.connect()
        if (cancelled.get()) {
            ws.close()
            return
        }
        val t = Thread({ readLoop(ws) }, "gemini-live-reader").apply {
            isDaemon = true
            start()
        }
        readerThread = t
        val setupJson = if (isTranslateMode) {
            GeminiLiveProtocol.buildTranslateSetupMessage(
                targetLanguageCode = translateTargetCode!!,
                model = GeminiVoiceConfig.TRANSLATE_MODEL,
            )
        } else {
            GeminiLiveProtocol.buildSetupMessage(
                model = GeminiVoiceConfig.MODEL,
                mode = mode,
                languageCode = languageCode,
                customVocabulary = customVocabulary,
            )
        }
        ws.sendText(setupJson)
        if (!setupLatch.await(setupTimeoutMs, TimeUnit.MILLISECONDS)) {
            close()
            throw IOException("Timed out waiting for Gemini setupComplete")
        }
        setupError.get()?.let {
            close()
            throw it
        }
    }

    /** Stream one chunk of normalized mono float PCM `[-1f, 1f]` at [sampleRate]. */
    fun sendAudio(pcm: FloatArray, length: Int = pcm.size) {
        if (cancelled.get() || length <= 0) return
        val ws = socket ?: return
        val pcmBytes = GeminiLiveProtocol.floatPcmToLe16Bytes(pcm, 0, length)
        ws.sendText(GeminiLiveProtocol.buildAudioChunkMessage(pcmBytes, sampleRate))
    }

    /**
     * Flush remaining audio via Hybrid VAD (`audioStreamEnd: true`), wait briefly for the server's
     * final transcription + turn completion, and return the final [SpeechHypothesis].
     */
    fun finish(): SpeechHypothesis {
        if (cancelled.get()) return EMPTY_FINAL
        finishing.set(true)
        val ws = socket
        if (ws != null && !ws.isClosed) {
            try {
                ws.sendText(GeminiLiveProtocol.buildAudioStreamEndMessage())
                val waitMs = if (isTranslateMode) maxOf(finishTimeoutMs, TRANSLATE_FINISH_TIMEOUT_MS) else finishTimeoutMs
                finishLatch.await(waitMs, TimeUnit.MILLISECONDS)
            } catch (_: Exception) {
                // Socket closed while finishing: return whatever we already received.
            }
        }
        close()
        val finalText = when {
            isTranslateMode -> translateBuffer
            isSmartMode -> smartBuffer.ifBlank { lastInterim }
            else -> lastInterim
        }.trim()
        val words = SpeechHypothesis.splitWords(finalText)
        return SpeechHypothesis(finalText, words.size, isFinal = true)
    }

    /** Abandon the session immediately. Safe from any thread. */
    fun cancel() {
        cancelled.set(true)
        setupLatch.countDown()
        finishLatch.countDown()
        close()
    }

    override fun close() {
        setupLatch.countDown()
        finishLatch.countDown()
        socket?.close()
        socket = null
    }

    private fun readLoop(ws: GeminiWebSocket) {
        try {
            while (!cancelled.get() && !ws.isClosed) {
                when (val frame = ws.readMessage()) {
                    is GeminiWebSocket.Frame.Message -> handleMessage(frame.text)
                    is GeminiWebSocket.Frame.Closed -> {
                        if (setupLatch.count > 0 && !cancelled.get()) {
                            setupError.compareAndSet(null, IOException("Gemini closed (${frame.code}): ${frame.reason}"))
                        } else if (!finishing.get() && !cancelled.get() && frame.code != 1000) {
                            reportError("Gemini closed (${frame.code}): ${frame.reason}")
                        }
                        break
                    }
                }
            }
        } catch (e: Exception) {
            if (!cancelled.get() && !finishing.get()) {
                if (setupLatch.count > 0) {
                    setupError.compareAndSet(null, e)
                } else {
                    reportError(e.message ?: "Connection lost", e)
                }
            }
        } finally {
            setupLatch.countDown()
            finishLatch.countDown()
        }
    }

    private fun handleMessage(json: String) {
        for (event in GeminiLiveProtocol.parseServerMessage(json)) {
            if (cancelled.get()) return
            when (event) {
                GeminiLiveProtocol.ServerEvent.SetupComplete -> {
                    setupLatch.countDown()
                }
                is GeminiLiveProtocol.ServerEvent.OutputTranscript -> {
                    if (!isTranslateMode || event.text.isEmpty()) continue
                    translateBuffer = appendTranslateChunk(translateBuffer, event.text)
                    if (!finishing.get()) {
                        listener.onPartial(SpeechHypothesis(translateBuffer, stableWordCount = 0, isFinal = false))
                    }
                }
                is GeminiLiveProtocol.ServerEvent.InterimTranscript -> {
                    if (isTranslateMode) continue
                    lastInterim = event.text.trim()
                    if (isSmartMode) {
                        val combined = joinSmartPreview(smartBuffer, lastInterim)
                        listener.onPartial(SpeechHypothesis(combined, stableWordCount = 0, isFinal = false))
                    } else {
                        listener.onPartial(SpeechHypothesis(lastInterim, stableWordCount = 0, isFinal = false))
                    }
                }
                is GeminiLiveProtocol.ServerEvent.FinalTranscript -> {
                    if (isTranslateMode) continue
                    val finalized = event.text.trim()
                    lastInterim = ""
                    if (isSmartMode) {
                        // Replace, do not append: SMART mode emits the full updated transcript.
                        smartBuffer = finalized
                        if (!finishing.get()) {
                            listener.onPartial(SpeechHypothesis(smartBuffer, stableWordCount = 0, isFinal = false))
                        }
                    } else if (!finishing.get() && finalized.isNotEmpty()) {
                        val count = SpeechHypothesis.splitWords(finalized).size
                        listener.onSegmentFinal(SpeechHypothesis(finalized, stableWordCount = count, isFinal = true))
                    } else if (finishing.get() && finalized.isNotEmpty()) {
                        // Keep finalized text arriving during flush so finish() returns all of it.
                        lastInterim = if (lastInterim.isEmpty()) finalized else "$lastInterim $finalized"
                    }
                }
                GeminiLiveProtocol.ServerEvent.TurnComplete -> {
                    if (finishing.get()) {
                        finishLatch.countDown()
                    }
                }
                is GeminiLiveProtocol.ServerEvent.GoAway -> {
                    // Server will disconnect soon; stop waiting if finishing.
                    if (finishing.get()) finishLatch.countDown()
                }
                is GeminiLiveProtocol.ServerEvent.Error -> {
                    val err = IOException(event.message)
                    if (setupLatch.count > 0) {
                        setupError.compareAndSet(null, err)
                        setupLatch.countDown()
                    } else {
                        reportError(event.message, err)
                        finishLatch.countDown()
                    }
                }
                GeminiLiveProtocol.ServerEvent.Other -> Unit
            }
        }
    }

    private fun reportError(message: String, cause: Throwable? = null) {
        if (errorReported.compareAndSet(false, true)) {
            listener.onError(message, cause)
        }
    }

    companion object {
        const val DEFAULT_SETUP_TIMEOUT_MS = 10_000L
        const val DEFAULT_FINISH_TIMEOUT_MS = 2_500L
        const val TRANSLATE_FINISH_TIMEOUT_MS = 5_000L
        private val EMPTY_FINAL = SpeechHypothesis("", 0, isFinal = true)

        internal fun joinSmartPreview(committed: String, interim: String): String {
            if (committed.isBlank()) return interim
            if (interim.isBlank()) return committed
            // Interim sometimes already starts with the committed buffer or only the new turn.
            return if (interim.startsWith(committed)) interim else "$committed $interim"
        }

        internal fun appendTranslateChunk(existing: String, chunk: String): String {
            if (chunk.isEmpty()) return existing
            if (existing.isEmpty()) return chunk.trimStart()
            val prevEndsSpace = existing.last().isWhitespace()
            val nextStartsSpace = chunk.first().isWhitespace()
            val nextStartsPunct = chunk.first() in ",.!?;:)]}"
            return when {
                prevEndsSpace || nextStartsSpace || nextStartsPunct -> existing + chunk
                else -> "$existing $chunk"
            }
        }
    }
}
