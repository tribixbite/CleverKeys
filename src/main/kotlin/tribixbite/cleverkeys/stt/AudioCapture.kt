package tribixbite.cleverkeys.stt

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.util.concurrent.atomic.AtomicReference

/**
 * A source of mono float PCM for a [SpeechSession]. The microphone in production
 * ([MicrophoneCapture]); a WAV or a synthetic signal in tests.
 */
interface PcmSource : AutoCloseable {
    /** Start delivering audio. Throws [MicUnavailableException] when the device refuses. */
    fun start()

    /**
     * Fill [buffer] with up to its size of samples in [-1, 1]; blocks until some are available.
     * Returns the count (0 at the end of a finite source), or -1 on a device error.
     */
    fun read(buffer: FloatArray): Int

    /**
     * Release the device. Safe from any thread, during a blocked [read] (which it ends), more than
     * once, and before [start], which then opens nothing. The device is released when it returns.
     */
    override fun close()
}

/** The microphone could not be opened (busy in a call, policy, permission revoked mid-way). */
class MicUnavailableException(message: String) : Exception(message)

/**
 * The microphone through [AudioRecord]: 16 kHz, mono, 16-bit PCM, `VOICE_RECOGNITION` source
 * (tuned for ASR: no automatic gain tricks meant for calls). Opened only while voice input is
 * listening and released at once afterwards; nothing is written anywhere — samples go straight
 * from the recorder's buffer to the recogniser and are dropped.
 *
 * The internal buffer holds [BUFFER_SECONDS] of audio so a slow recognition pass (the decoder
 * re-decodes the utterance once per second) never overruns the recorder.
 *
 * When something with a better claim to the microphone (a call) takes it, the system keeps the
 * recorder running and feeds it zeros. That ends the stream once it has lasted [SILENCED_MILLIS]:
 * as a finite source ends when something was heard before, so the words are kept, else as a
 * device error.
 */
class MicrophoneCapture(
    private val sampleRate: Int,
    /** Held while the recorder is open. */
    private val focus: MicFocus = MicFocus.None,
    private val silenceWatch: MicSilenceWatch = MicSilenceWatch.Platform,
    /** Creates the recorder for a buffer of the given bytes; replaceable so tests can refuse. */
    private val openRecorder: (sampleRate: Int, bufferBytes: Int) -> AudioRecord = { rate, bytes -> voiceRecognitionRecorder(rate, bytes) },
) : PcmSource {

    /**
     * The open recorder. Atomic because [BufferedPcmSource]'s reader thread closes it when it
     * gives up by itself while the consumer may close it too (review 2026-11-14): exactly one
     * of them takes it out and ends it ([end]), with everything held around it.
     */
    private val record = AtomicReference<AudioRecord?>(null)

    /** Set by [close]: a [start] it overtook releases the recorder it opened. */
    @Volatile
    private var closed = false
    private var shorts = ShortArray(0)

    /** The registration of [silenceWatch]. Written before [record] is set, read by whoever ends it. */
    private var silence: AutoCloseable? = null

    /** When the system started to feed this recorder zeros ([System.nanoTime]), null while it does not. */
    @Volatile
    private var silencedSince: Long? = null

    /** A sample other than zero was read. Reader thread only. */
    private var heardAnything = false

    @SuppressLint("MissingPermission") // MicPermissionGate checked RECORD_AUDIO before any start()
    override fun start() {
        if (closed) return
        val min = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) throw MicUnavailableException("getMinBufferSize=$min")
        val bytes = maxOf(min, sampleRate * 2 * BUFFER_SECONDS)
        val r = try {
            openRecorder(sampleRate, bytes)
        } catch (e: SecurityException) {
            // The permission was revoked since the gate checked it: the controller reports that
            // as "permission missing", not as a busy microphone (review 2026-11-14).
            throw e
        } catch (e: Exception) {
            throw MicUnavailableException("AudioRecord: ${e.message}")
        }
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            r.release()
            throw MicUnavailableException("AudioRecord not initialised")
        }
        // Both before the recorder starts: what plays now must not be the first thing it hears, and
        // a call already running is reported only to a callback registered by then.
        focus.take()
        var started = false
        try {
            silence = silenceWatch.watch(r) { silenced ->
                silencedSince = if (silenced) silencedSince ?: System.nanoTime() else null
            }
            r.startRecording()
            if (r.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw MicUnavailableException("recorder did not start (microphone busy?)")
            }
            started = true
        } catch (e: IllegalStateException) {
            throw MicUnavailableException("startRecording: ${e.message}")
        } finally {
            if (!started) end(r)
        }
        record.set(r)
        if (closed) close() // it came before the recorder was there to take
    }

    override fun read(buffer: FloatArray): Int {
        val r = record.get() ?: return -1
        if (shorts.size < buffer.size) shorts = ShortArray(buffer.size)
        var n = r.read(shorts, 0, buffer.size)
        // No samples from a recorder still open is not its end (the platform restores its track
        // after a route change or an audio-server restart): ask again, but not for ever.
        val giveUp = System.nanoTime() + EMPTY_READ_MILLIS * 1_000_000
        while (n == 0) {
            if (closed) return 0
            if (System.nanoTime() > giveUp) return -1
            Thread.sleep(EMPTY_READ_POLL_MILLIS)
            n = (record.get() ?: return 0).read(shorts, 0, buffer.size)
        }
        if (n < 0) return -1
        for (i in 0 until n) {
            if (shorts[i] != 0.toShort()) heardAnything = true
            buffer[i] = shorts[i] / 32768f
        }
        val since = silencedSince
        if (since != null && System.nanoTime() - since > SILENCED_MILLIS * 1_000_000) return if (heardAnything) 0 else -1
        return n
    }

    /**
     * Ends [r] and gives back what was held around it. Called once per recorder, by the thread that
     * took it out of [record] or by a [start] that never put it there, so the order holds.
     */
    private fun end(r: AudioRecord) {
        // First: a released recorder no longer knows its callback (logged at every stop on phones).
        silence?.close()
        silence = null
        try {
            r.stop()
        } catch (_: IllegalStateException) {
            // Never started or already stopped.
        }
        r.release()
        // Last: the music must not resume into an open recorder.
        focus.release()
    }

    override fun close() {
        closed = true
        // None yet: a [start] still opening it sees [closed] and ends it itself.
        record.getAndSet(null)?.let(::end)
    }

    companion object {
        const val BUFFER_SECONDS = 4

        /** How long a recorder may deliver nothing before it counts as failed. */
        private const val EMPTY_READ_MILLIS = 1_000L
        private const val EMPTY_READ_POLL_MILLIS = 10L

        /** Shorter silences (another recorder starting and stopping) are left alone. */
        internal const val SILENCED_MILLIS = 500L

        @SuppressLint("MissingPermission") // MicPermissionGate checked RECORD_AUDIO before any start()
        private fun voiceRecognitionRecorder(sampleRate: Int, bufferBytes: Int): AudioRecord =
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes)
    }
}

/**
 * Decouples reading the microphone from recognising it (device test 2026-10-29).
 *
 * The recogniser runs one pass per second of audio and every pass re-decodes the utterance, so
 * passes get slower as the utterance grows. When the capture thread both read the recorder and
 * ran those passes, a pass longer than the recorder's ring (4 s) overran it: on the Saga
 * AudioFlinger logged "RecordThread: buffer overflow" after ~35 s of speech and whole sentences
 * were missing from the final text. Here a dedicated thread ([THREAD_NAME]) keeps draining
 * [inner] into a queue, so the device ring never fills; the recogniser takes from the queue at
 * its own pace, and [read] hands it EVERYTHING queued (up to its buffer) so a recogniser that
 * fell behind can decode the backlog in one pass and catch up.
 *
 * Bounds: after [maxSamples] in total the reader stops and the source ends, as if the recorder
 * had (the listening period's own limit is shorter). Memory is bounded by [maxQueuedSamples]:
 * a recogniser that has that much audio unread is not catching up, and the source ends the same
 * way (2026-10-31: endpointing lets a period run for minutes, so the total is no longer a memory
 * bound). Audio stays in memory only. Whenever the reader stops by itself it closes [inner] at
 * once (the microphone goes off even while the backlog is still being recognised), and [close]
 * closes it again, which [PcmSource.close] allows.
 *
 * [read] keeps returning queued audio after [close], then 0 — the caller drains what was
 * spoken before stop was pressed. A device error ends the stream with -1 after the audio
 * queued before it.
 */
class BufferedPcmSource(
    private val inner: PcmSource,
    private val maxSamples: Int,
    private val maxQueuedSamples: Int = maxSamples,
    private val blockSamples: Int = DEFAULT_BLOCK_SAMPLES,
) : PcmSource {

    private val queue = java.util.concurrent.LinkedBlockingQueue<FloatArray>()

    /** Samples put in [queue] and not yet read. */
    private val queued = java.util.concurrent.atomic.AtomicLong()

    @Volatile
    private var running = false

    /** Set by [close], for good: a [start] after it (or racing it) leaves nothing open. */
    @Volatile
    private var closed = false

    @Volatile
    private var reader: Thread? = null
    private val closeLock = Any()

    /** The queue head being consumed (or a sticky end marker), and how far into it. */
    private var carry: FloatArray? = null
    private var carryOffset = 0

    override fun start() {
        if (closed) return // close() already ended the stream
        inner.start() // a refusal reaches the caller before any thread exists
        synchronized(closeLock) {
            if (closed) {
                // Closed while the device was opening, so close() may have found nothing to release.
                inner.close()
                return
            }
            running = true
            reader = Thread(::readLoop, THREAD_NAME).apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun readLoop() {
        val block = FloatArray(blockSamples)
        var total = 0L
        var failed = false
        try {
            while (running && total < maxSamples) {
                val n = inner.read(block)
                if (n < 0) {
                    failed = true
                    break
                }
                if (n == 0) break
                val take = minOf(n.toLong(), maxSamples - total).toInt()
                if (queued.get() + take > maxQueuedSamples) break // the consumer stalled
                queued.addAndGet(take.toLong())
                queue.put(block.copyOf(take))
                total += take
            }
        } catch (e: Exception) {
            // The recorder failed mid-read (released under us, device error): end with an error
            // unless we were closing anyway.
            failed = running
        } finally {
            // Leaving by itself (backlog bound, session cap, end or error of the device stream):
            // release the recorder NOW, so the microphone and its privacy indicator go off while
            // the consumer is still draining the backlog (review 2026-11-14: it stayed open for
            // up to MAX_BACKLOG_SECONDS). When close() stopped us it releases the recorder itself.
            if (running) {
                try {
                    inner.close()
                } catch (_: Exception) {
                    // Already failed or released; the stream ends either way.
                }
            }
            queue.put(if (failed) ERROR else END)
        }
    }

    override fun read(buffer: FloatArray): Int {
        var n = 0
        while (n < buffer.size) {
            // Block only for the first piece; after that take what is already queued.
            val piece = carry ?: (if (n == 0) queue.take() else queue.poll()) ?: break
            if (piece === END || piece === ERROR) {
                carry = piece // sticky: every later read reports the end too
                return if (n > 0) n else if (piece === ERROR) -1 else 0
            }
            val k = minOf(buffer.size - n, piece.size - carryOffset)
            System.arraycopy(piece, carryOffset, buffer, n, k)
            queued.addAndGet(-k.toLong())
            n += k
            carryOffset += k
            if (carryOffset == piece.size) {
                carry = null
                carryOffset = 0
            } else {
                carry = piece
            }
        }
        return n
    }

    override fun close() {
        closed = true
        synchronized(closeLock) {
            running = false
            // Let the reader finish its current block (≤ blockSamples of audio, the last thing
            // said before stop) before the recorder is released, so it never reads a released
            // AudioRecord. A read that is stuck gets no longer than this.
            val r = reader
            r?.join(JOIN_MILLIS)
            inner.close()
            r?.join(JOIN_MILLIS)
            reader = null
            // A reader still stuck in the device (or never started) will not end the stream; the
            // consumer must not wait for it. After the reader's own end this one is never reached.
            queue.put(END)
        }
    }

    companion object {
        const val THREAD_NAME = "voice-mic-reader"

        /** 100 ms reads: low latency, and the reader re-checks [running] ten times a second. */
        const val DEFAULT_BLOCK_SAMPLES = 1_600

        private const val JOIN_MILLIS = 500L

        private val END = FloatArray(0)
        private val ERROR = FloatArray(0)
    }
}
