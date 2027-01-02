package tribixbite.cleverkeys.stt.transducer

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtSession
import ai.onnxruntime.OrtSession.SessionOptions.ExecutionMode
import ai.onnxruntime.TensorInfo
import tribixbite.cleverkeys.stt.HypothesisStabilizer
import tribixbite.cleverkeys.stt.SpeechEngine
import tribixbite.cleverkeys.stt.SpeechEngineException
import tribixbite.cleverkeys.stt.SpeechEngineFactory
import tribixbite.cleverkeys.stt.SpeechEngineOptions
import tribixbite.cleverkeys.stt.SpeechHypothesis
import tribixbite.cleverkeys.stt.SpeechMemoryReport
import tribixbite.cleverkeys.stt.SpeechSession
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.math.max
import kotlin.math.min

/**
 * An offline Zipformer transducer (icefall/k2 export: `encoder`, `decoder`, `joiner` graphs and
 * `tokens.txt`) on the ONNX Runtime the app ships. Built for Peel Listen 1; it also runs
 * sherpa-onnx's exports of TinyASR, whose search is another loop ([TinyAsrGreedySearch], chosen by
 * `transducer.json`, see [TransducerConfig.Search]).
 *
 * The model takes a finished piece of audio, so live text comes from decoding the open segment
 * again: once a second of new audio has arrived, [Session.accept] computes the features of
 * everything received, runs the encoder over all of it and searches greedily; the engine-neutral [HypothesisStabilizer] commits a word once two
 * passes agree on it. Measured as a simulation in
 * `docs/research/2026-12-29-tinyasr-ecosystem-and-new-models.md` section 11: a pass costs
 * 55–75 ms per second of open segment on a fast phone core, which is why the pack's
 * `maxSegmentSeconds` defaults to 10. A caller that fell behind hands its backlog over in one
 * call and gets one pass for it, so passes follow the recogniser's pace.
 *
 * Nothing outside this package and `SpeechEngineRegistry` names it.
 *
 * TODO: registered on the research branch only; its packs build (`scripts/build_voice_pack.py
 * --variant peel-listen-1` and `--variant tinyasr-<language>`) and none is published. Spec:
 * `docs/specs/voice-input.md` "Offline transducer engine". Phone runs (that document, section 14: Pixel 8 Pro,
 * 2026-12-30): the encoder is 84 % of a pass; with the settings of [OrtSettings] a pass over a
 * 4.5–11 s clip takes a median 0.3 s. Open: a person speaking, other phones, and a cut at
 * `maxSegmentSeconds` can still split a word between two segments.
 */
class OfflineTransducerEngine private constructor(
    private val env: OrtEnvironment,
    private val config: TransducerConfig,
    private val encoder: OrtSession,
    private val decoder: OrtSession,
    private val joiner: OrtSession,
    private val tokens: TokenTable,
    /** What the decoder's `state` input takes; null for a stateless decoder. */
    private val decoderState: DecoderState?,
    private val report: SpeechMemoryReport,
) : SpeechEngine {

    private val fbank = KaldiFbank(config.features)
    private val statelessSearch = TransducerGreedySearch(config.contextSize, config.vocabSize, tokens.idOf(UNKNOWN_PIECE))
    private val tinyAsrSearch = TinyAsrGreedySearch(config.contextSize, config.vocabSize, config.numDurations)
    private val minSamples = (config.minSeconds * TransducerConfig.SAMPLE_RATE).toInt()

    override val sampleRate: Int = TransducerConfig.SAMPLE_RATE
    override val maxSegmentSeconds: Int = config.maxSegmentSeconds

    override fun newSession(): SpeechSession = Session()

    /**
     * The load report; once passes have run its detail also says where their time went
     * (features, encoder, search), summed over every session of this engine.
     */
    override fun memoryReport(): SpeechMemoryReport {
        val n = timedPasses.get()
        if (n == 0L) return report
        fun ms(nanos: AtomicLong) = nanos.get() / 1_000_000
        return report.copy(
            detail = "${report.detail}; $n passes: features ${ms(featureNanos)} ms " +
                "(${reusedFrames.get()} of ${totalFrames.get()} frames reused), encoder ${ms(encoderNanos)} ms, search ${ms(searchNanos)} ms",
        )
    }

    private val timedPasses = AtomicLong()
    private val featureNanos = AtomicLong()
    private val encoderNanos = AtomicLong()
    private val searchNanos = AtomicLong()
    private val reusedFrames = AtomicLong()
    private val totalFrames = AtomicLong()

    /** Set first by [close]: a pass in flight stops at its next frame and no new pass starts. */
    @Volatile
    private var closed = false

    /**
     * Every pass holds the READ lock for its whole duration and [close] takes the WRITE lock, so
     * the native sessions are freed only once no pass is inside ONNX Runtime (the keyboard can be
     * destroyed mid-dictation and close the engine from another thread). Never call [close] from
     * inside a pass: a read lock cannot be upgraded.
     */
    private val runLock = ReentrantReadWriteLock()
    private val released = AtomicBoolean(false)

    override fun close() {
        closed = true
        runLock.writeLock().lock()
        try {
            if (!released.compareAndSet(false, true)) return
            for (s in listOf(encoder, decoder, joiner)) {
                try {
                    s.close()
                } catch (_: OrtException) {
                    // Already closed; nothing to release.
                }
            }
        } finally {
            runLock.writeLock().unlock()
        }
    }

    private inline fun <T> guarded(ifClosed: T, pass: () -> T): T {
        val lock = runLock.readLock()
        lock.lock()
        try {
            return if (closed) ifClosed else pass()
        } finally {
            lock.unlock()
        }
    }

    internal inner class Session : SpeechSession {
        /** All audio of the segment; a pass reads `0 until length`. */
        private var pcm = FloatArray(TransducerConfig.SAMPLE_RATE * 4)
        private var length = 0

        /** [length] at the last pass: the next one waits for [passInterval] more. */
        private var decodedLength = 0

        /** New audio the next pass waits for, from what the last pass cost ([samplesBeforeNextPass]). */
        private var passInterval = PASS_SAMPLES
        private var text = ""
        private val stabilizer = HypothesisStabilizer()

        /**
         * The last pass's features and how many of their leading frames more audio cannot
         * change ([KaldiFbank.settledFrames] of the real audio, never of the silence a short
         * segment is padded with): the next pass computes only the frames after them.
         */
        private var lastFeatures = FloatArray(0)
        private var settledFrames = 0

        /** Frames this session took from an earlier pass; read by the engine test. */
        internal var reusedFrames = 0L
            private set
        private var finished = false

        @Volatile
        private var cancelled = false
        override val isCancelled: Boolean get() = cancelled

        private val stopped: Boolean get() = cancelled || closed

        /** Passes run so far (each one encodes the whole segment); read by the engine test. */
        internal var passes = 0
            private set

        override fun accept(pcm: FloatArray): SpeechHypothesis? = guarded(null) {
            if (stopped || finished) return@guarded null
            append(pcm)
            if (length - decodedLength < passInterval) null else pass(final = false)
        }

        override fun finish(): SpeechHypothesis = guarded(SpeechHypothesis("", 0, isFinal = true)) {
            if (stopped) return@guarded SpeechHypothesis("", 0, isFinal = true)
            if (finished) return@guarded stabilizer.update("", isFinal = true)
            finished = true
            // Nothing new since the last pass: its text stands. No audio at all: no text.
            if (length == decodedLength) return@guarded stabilizer.update(text, isFinal = true)
            pass(final = true) ?: SpeechHypothesis("", 0, isFinal = true)
        }

        override fun cancel() {
            cancelled = true
        }

        override fun close() {
            cancelled = true
        }

        private fun append(more: FloatArray) {
            val wanted = length.toLong() + more.size
            // The keyboard's segmenter forces a boundary at maxSegmentSeconds; audio far past it
            // means a caller without one, and an unbounded buffer is the wrong answer to that.
            if (wanted > hardLimitSamples) {
                throw SpeechEngineException("segment over ${hardLimitSamples / TransducerConfig.SAMPLE_RATE} s; end it and open a new session")
            }
            if (wanted > pcm.size) pcm = pcm.copyOf(max(wanted, min(pcm.size * 2L, hardLimitSamples.toLong())).toInt())
            System.arraycopy(more, 0, pcm, length, more.size)
            length += more.size
        }

        /** Decode everything received and fold it into the stabilizer. Null when cancelled. */
        private fun pass(final: Boolean): SpeechHypothesis? {
            val started = System.nanoTime()
            val ids = try {
                decodeSegment()
            } catch (e: OrtException) {
                throw SpeechEngineException("transducer inference failed: ${e.message}", e)
            } catch (e: RuntimeException) {
                // The contract allows only SpeechEngineException out of a session. The graphs'
                // names, ranks and types are checked at load; this is the backstop for what a
                // run can still return (a dimension the export left symbolic, an empty tensor).
                throw SpeechEngineException("transducer graphs returned something unexpected: ${e.message}", e)
            } ?: return null
            passInterval = samplesBeforeNextPass((System.nanoTime() - started) / 1_000_000)
            passes++
            decodedLength = length
            text = when {
                config.search == TransducerConfig.Search.TINYASR -> tokens.decodeWithoutSpecials(ids).trim()
                config.inlineMarks -> InlineMarks.apply(tokens.decode(ids))
                else -> tokens.decode(ids).trim()
            }
            return stabilizer.update(text, isFinal = final)
        }

        private fun decodeSegment(): IntArray? {
            // The model needs a minimum of audio (Peel: one second); the rest is silence.
            val samples = max(length, minSamples)
            val input = if (samples <= pcm.size) pcm else pcm.copyOf(samples)
            if (samples > length && input === pcm) java.util.Arrays.fill(pcm, length, samples, 0f)
            val t0 = System.nanoTime()
            val features = fbank.compute(input, samples, lastFeatures, settledFrames)
            val frames = features.size / fbank.numBins
            reusedFrames += settledFrames
            this@OfflineTransducerEngine.reusedFrames.addAndGet(settledFrames.toLong())
            totalFrames.addAndGet(frames.toLong())
            lastFeatures = features
            settledFrames = fbank.settledFrames(length)
            val t1 = System.nanoTime()
            featureNanos.addAndGet(t1 - t0)
            if (frames == 0 || stopped) return if (stopped) null else IntArray(0)

            var encoded = FloatArray(0)
            var encodedFrames = 0
            var dim = 0
            OnnxTensor.createTensor(env, FloatBuffer.wrap(features), longArrayOf(1, frames.toLong(), fbank.numBins.toLong())).use { x ->
                OnnxTensor.createTensor(env, LongBuffer.wrap(longArrayOf(frames.toLong())), longArrayOf(1)).use { xLens ->
                    encoder.run(mapOf(ENCODER_FEATURES to x, ENCODER_LENGTHS to xLens)).use { out ->
                        val t = out.get(ENCODER_OUT).orElseThrow { IllegalStateException("no $ENCODER_OUT") } as OnnxTensor
                        val shape = t.info.shape
                        check(shape.size == 3 && shape[0] == 1L && shape[1] in 0L..frames.toLong() && shape[2] in 1L..MAX_DIM) {
                            "encoder output ${shape.contentToString()}"
                        }
                        val lens = out.get(ENCODER_OUT_LENGTHS).orElseThrow { IllegalStateException("no $ENCODER_OUT_LENGTHS") } as OnnxTensor
                        encodedFrames = lens.longBuffer.get(0).toInt()
                        check(encodedFrames in 0..shape[1].toInt()) { "encoder length $encodedFrames of ${shape[1]}" }
                        dim = shape[2].toInt()
                        encoded = FloatArray(shape[1].toInt() * dim).also { t.floatBuffer.get(it) }
                    }
                }
            }
            val t2 = System.nanoTime()
            encoderNanos.addAndGet(t2 - t1)
            if (stopped) return null

            val logits = FloatArray(config.vocabSize + config.numDurations)
            val joiner = TransducerGreedySearch.Joiner { frame, decoderOut ->
                OnnxTensor.createTensor(env, FloatBuffer.wrap(encoded, frame * dim, dim), longArrayOf(1, dim.toLong())).use { e ->
                    OnnxTensor.createTensor(env, FloatBuffer.wrap(decoderOut), longArrayOf(1, decoderOut.size.toLong())).use { d ->
                        this@OfflineTransducerEngine.joiner.run(mapOf(JOINER_ENCODER to e, JOINER_DECODER to d)).use { out ->
                            val buf = (out.get(0) as OnnxTensor).floatBuffer
                            // Exactly the vocabulary and the declared durations: more would mean the
                            // pack's token table is not this joiner's.
                            check(buf.remaining() == logits.size) {
                                "joiner returned ${buf.remaining()} logits for ${config.vocabSize} tokens and ${config.numDurations} durations"
                            }
                            buf.get(logits)
                            // One array for the whole pass: the search reads it before the next call.
                            logits
                        }
                    }
                }
            }
            val ids = when (config.search) {
                TransducerConfig.Search.STATELESS ->
                    statelessSearch.decode(encodedFrames, { history -> predict(history, null).output }, joiner) { stopped }
                TransducerConfig.Search.TINYASR ->
                    tinyAsrSearch.decode(encodedFrames, decoderState?.zeros(), ::predict, joiner) { stopped }
            }
            searchNanos.addAndGet(System.nanoTime() - t2)
            timedPasses.incrementAndGet()
            return ids
        }

        /** One decoder run; [state] is null exactly when the decoder has no state input. */
        private fun predict(history: LongArray, state: FloatArray?): TinyAsrGreedySearch.Prediction =
            OnnxTensor.createTensor(env, LongBuffer.wrap(history), longArrayOf(1, history.size.toLong())).use { y ->
                if (state == null) return runDecoder(mapOf(DECODER_HISTORY to y), null)
                val shape = checkNotNull(decoderState) { "a state for a stateless decoder" }
                OnnxTensor.createTensor(env, FloatBuffer.wrap(state), shape.tensorShape()).use { s ->
                    runDecoder(mapOf(DECODER_HISTORY to y, DECODER_STATE to s), shape)
                }
            }

        private fun runDecoder(inputs: Map<String, OnnxTensor>, state: DecoderState?): TinyAsrGreedySearch.Prediction =
            decoder.run(inputs).use { out ->
                // A stateless decoder has one output, whatever the export called it (checkGraphs).
                val t = (if (state == null) out.get(0) else out.get(DECODER_OUT).orElseThrow { IllegalStateException("no $DECODER_OUT") }) as OnnxTensor
                check(t.info.shape.let { it.size == 2 && it[0] == 1L && it[1] in 1L..MAX_DIM }) {
                    "decoder output ${t.info.shape.contentToString()}"
                }
                val next = state?.let {
                    val n = out.get(DECODER_NEXT_STATE).orElseThrow { IllegalStateException("no $DECODER_NEXT_STATE") } as OnnxTensor
                    // What comes out goes back in, so it must be the shape the input takes.
                    check(n.info.shape.contentEquals(it.tensorShape())) { "decoder state ${n.info.shape.contentToString()}" }
                    FloatArray(it.size).also { values -> n.floatBuffer.get(values) }
                }
                TinyAsrGreedySearch.Prediction(FloatArray(t.info.shape[1].toInt()).also { t.floatBuffer.get(it) }, next)
            }
    }

    /** A segment may run this far past the declared maximum before [Session.accept] refuses. */
    private val hardLimitSamples: Int = (config.maxSegmentSeconds + HARD_LIMIT_SLACK_SECONDS) * TransducerConfig.SAMPLE_RATE

    /** The `[N, layers, width]` state of a recurrent decoder, as its graph declares it, for N = 1. */
    private class DecoderState(private val layers: Int, private val width: Int) {
        val size: Int get() = layers * width
        fun tensorShape(): LongArray = longArrayOf(1, layers.toLong(), width.toLong())

        /** The state a segment starts with. */
        fun zeros(): FloatArray = FloatArray(size)
    }

    /** Registered under [ENGINE_ID] in `SpeechEngineRegistry` (research branch; see the class TODO). */
    object Factory : SpeechEngineFactory {
        override val engineId: String = ENGINE_ID

        /**
         * 1: graphs for [TransducerGreedySearch]. 2 (2027-01-01): graphs that need
         * [TinyAsrGreedySearch]. Version 1 alone exists only in earlier commits of the branch this
         * was written on: it ignores the config's `search` field, so it must refuse such a pack,
         * which the registry does at import ("needs a newer CleverKeys"). Released builds have no
         * engine of this id and refuse either kind for that reason.
         *
         * [load] is not told which version the manifest declared, so a pack that declares 1 and
         * asks for the newer loop is not refused here; the pack builder keeps the two in step.
         */
        override val versions: IntRange = 1..2

        override fun load(packDir: File, options: SpeechEngineOptions): SpeechEngine {
            val started = System.nanoTime()
            val missing = REQUIRED_FILES.filterNot { File(packDir, it).isFile }
            if (missing.isNotEmpty()) throw SpeechEngineException("transducer pack is missing $missing")
            val config = try {
                TransducerConfig.parse(readCapped(File(packDir, CONFIG_FILE), TransducerConfig.MAX_FILE_BYTES).toString(Charsets.UTF_8))
            } catch (e: Exception) {
                throw SpeechEngineException("Unreadable $CONFIG_FILE: ${e.message}", e)
            } catch (e: StackOverflowError) {
                // Android's org.json recurses without a depth limit: 64 KiB of "[" is enough.
                throw SpeechEngineException("Unreadable $CONFIG_FILE: nested too deeply", e)
            }
            val tokens = try {
                TokenTable.parse(readCapped(File(packDir, TOKENS_FILE), TokenTable.MAX_FILE_BYTES).toString(Charsets.UTF_8))
            } catch (e: Exception) {
                throw SpeechEngineException("Unreadable $TOKENS_FILE: ${e.message}", e)
            }
            if (tokens.size != config.vocabSize) {
                throw SpeechEngineException("$TOKENS_FILE has ${tokens.size} tokens, $CONFIG_FILE says ${config.vocabSize}")
            }
            val settings = OrtSettings.of(options)
            val env = OrtEnvironment.getEnvironment()
            val opened = ArrayList<OrtSession>(3)
            try {
                fun sessionOptions(settings: SessionSettings) = OrtSession.SessionOptions().also { so ->
                    try {
                        settings.applyTo(so)
                    } catch (e: Throwable) {
                        so.close()
                        throw e
                    }
                }
                sessionOptions(settings.encoderSession()).use { encoderOptions ->
                  sessionOptions(settings.searchSession()).use { searchOptions ->
                    fun open(name: String, so: OrtSession.SessionOptions) =
                        env.createSession(File(packDir, name).path, so).also { opened += it }
                    val encoder = open(ENCODER, encoderOptions)
                    val decoder = open(DECODER, searchOptions)
                    val joiner = open(JOINER, searchOptions)
                    val decoderState = checkGraphs(config, encoder, decoder, joiner)
                    val report = SpeechMemoryReport(
                        modelBytes = REQUIRED_FILES.sumOf { File(packDir, it).length() },
                        loadMillis = (System.nanoTime() - started) / 1_000_000,
                        detail = "offline transducer, ${config.search.id} search, context ${config.contextSize}, ${config.vocabSize} tokens, CPU EP, " +
                            "${settings.threads} threads, arena ${if (settings.arena) "on" else "off"}" +
                            ", search ${settings.searchThreads}" +
                            (if (settings.spin) "" else ", spin off") +
                            (if (settings.planReuse) ", plan reuse" else ", parallel plan") +
                            settings.encoderOptimization?.let { ", opt ${it.hint}" }.orEmpty(),
                    )
                    return OfflineTransducerEngine(env, config, encoder, decoder, joiner, tokens, decoderState, report)
                  }
                }
            } catch (e: Throwable) {
                // Everything, not only exceptions: the graphs are native memory nothing else frees.
                opened.forEach { runCatching { it.close() } }
                when (e) {
                    is SpeechEngineException -> throw e
                    is Exception, is OutOfMemoryError ->
                        throw SpeechEngineException("Could not load the transducer graphs: ${e.message}", e)
                    else -> throw e
                }
            }
        }

        /**
         * The graphs must be the three this engine feeds, with the sizes the config declares.
         * Returns the decoder's state shape, or null for a stateless decoder.
         */
        private fun checkGraphs(config: TransducerConfig, encoder: OrtSession, decoder: OrtSession, joiner: OrtSession): DecoderState? {
            fun need(ok: Boolean, what: () -> String) {
                if (!ok) throw SpeechEngineException("transducer graphs do not match $CONFIG_FILE: ${what()}")
            }
            /** The shape of a tensor of [type] and [rank]; anything else refuses the pack. */
            fun shape(what: String, info: NodeInfo?, type: OnnxJavaType, rank: Int): LongArray {
                val tensor = info?.info as? TensorInfo
                need(tensor != null && tensor.type == type && tensor.shape.size == rank) {
                    "$what is ${tensor?.let { "${it.type} of rank ${it.shape.size}" } ?: "not a tensor"}, expected $type of rank $rank"
                }
                return tensor!!.shape
            }
            // First, because a mix-up of loop and graphs can fit every shape below (the Spanish
            // TinyASR export has Peel's) and would only show as wrong text. Peel Listen 1 says
            // "zipformer2"; what else a stateless export may say, or nothing, is not our business.
            val modelType = encoder.metadata.getCustomMetadataValue(META_MODEL_TYPE).orElse("")
            need((modelType == MODEL_TYPE_TINYASR) == (config.search == TransducerConfig.Search.TINYASR)) {
                "encoder $META_MODEL_TYPE \"${modelType.take(MAX_SHOWN_METADATA)}\" with search \"${config.search.id}\""
            }
            need(encoder.inputNames == setOf(ENCODER_FEATURES, ENCODER_LENGTHS)) { "encoder inputs ${encoder.inputNames}" }
            need(encoder.outputNames.containsAll(listOf(ENCODER_OUT, ENCODER_OUT_LENGTHS))) { "encoder outputs ${encoder.outputNames}" }
            // Whether the decoder is recurrent is the graph's to say; the config must agree.
            val recurrent = DECODER_STATE in decoder.inputNames
            need(recurrent == config.recurrentDecoder) {
                "decoder inputs ${decoder.inputNames}, recurrentDecoder ${config.recurrentDecoder}"
            }
            val decoderInputs = if (recurrent) setOf(DECODER_HISTORY, DECODER_STATE) else setOf(DECODER_HISTORY)
            need(decoder.inputNames == decoderInputs) { "decoder inputs ${decoder.inputNames}" }
            need(joiner.inputNames == setOf(JOINER_ENCODER, JOINER_DECODER)) { "joiner inputs ${joiner.inputNames}" }
            val decoderOutputsFit =
                if (recurrent) decoder.outputNames == setOf(DECODER_OUT, DECODER_NEXT_STATE) else decoder.outputNames.size == 1
            need(decoderOutputsFit && joiner.outputNames.size == 1) {
                "decoder outputs ${decoder.outputNames}, joiner outputs ${joiner.outputNames}"
            }
            // Every tensor the engine feeds or reads, by element type and rank. A dimension the
            // export left symbolic reads as -1 and is checked on every pass instead.
            val bins = shape("encoder $ENCODER_FEATURES", encoder.inputInfo[ENCODER_FEATURES], OnnxJavaType.FLOAT, 3)[2]
            need(bins == -1L || bins == config.features.numBins.toLong()) { "encoder takes $bins feature bins" }
            shape("encoder $ENCODER_LENGTHS", encoder.inputInfo[ENCODER_LENGTHS], OnnxJavaType.INT64, 1)
            shape("encoder $ENCODER_OUT", encoder.outputInfo[ENCODER_OUT], OnnxJavaType.FLOAT, 3)
            shape("encoder $ENCODER_OUT_LENGTHS", encoder.outputInfo[ENCODER_OUT_LENGTHS], OnnxJavaType.INT64, 1)
            val context = shape("decoder $DECODER_HISTORY", decoder.inputInfo[DECODER_HISTORY], OnnxJavaType.INT64, 2)[1]
            need(context == -1L || context == config.contextSize.toLong()) { "decoder context $context" }
            val decoderOut = if (recurrent) decoder.outputInfo[DECODER_OUT] else decoder.outputInfo.values.first()
            shape("decoder output", decoderOut, OnnxJavaType.FLOAT, 2)
            val state = if (recurrent) {
                val (batch, layers, width) = shape("decoder $DECODER_STATE", decoder.inputInfo[DECODER_STATE], OnnxJavaType.FLOAT, 3)
                // The engine allocates it, so its size must be written in the graph and bounded.
                need((batch == -1L || batch == 1L) && layers in 1L..MAX_STATE_LAYERS && width in 1L..MAX_DIM) {
                    "decoder $DECODER_STATE of $batch x $layers x $width"
                }
                shape("decoder $DECODER_NEXT_STATE", decoder.outputInfo[DECODER_NEXT_STATE], OnnxJavaType.FLOAT, 3)
                DecoderState(layers.toInt(), width.toInt())
            } else {
                null
            }
            shape("joiner $JOINER_ENCODER", joiner.inputInfo[JOINER_ENCODER], OnnxJavaType.FLOAT, 2)
            shape("joiner $JOINER_DECODER", joiner.inputInfo[JOINER_DECODER], OnnxJavaType.FLOAT, 2)
            val logits = shape("joiner output", joiner.outputInfo.values.first(), OnnxJavaType.FLOAT, 2)[1]
            need(logits == -1L || logits == (config.vocabSize + config.numDurations).toLong()) {
                "joiner returns $logits logits for ${config.vocabSize} tokens and ${config.numDurations} durations"
            }
            return state
        }

        private fun readCapped(file: File, maxBytes: Long): ByteArray {
            require(file.length() <= maxBytes) { "${file.length()} bytes, at most $maxBytes" }
            return file.readBytes()
        }
    }

    /**
     * The ONNX Runtime settings. With no hints (what the keyboard passes):
     * [SpeechEngineOptions.threads] threads and the CPU arena on, as the app runs its other
     * voice engine.
     *
     * Measured in the app on a Pixel 8 Pro (research note sections 14.5 and 14.6): against one
     * thread with the arena off (the model's own `low-memory.cfg`, and this engine's first
     * default) the median pass fell from 0.5 s to 0.3 s and no pass took over a second, for
     * 75 to 100 MB more peak memory; after [close] the native heap was back at its level before
     * the load in every one of six load–use–close cycles. The decoder and joiner sessions get
     * ONE thread: with the encoder's two the engine used 30 % more CPU for the same text and no
     * faster a pass (section 14.7). Spinning stays on: with it off a pass took nearly twice as
     * long for the same CPU. The encoder session is created in parallel execution mode, which
     * shortens the load and costs CPU on every pass ([encoderSession]); [planReuse] is the other
     * side of that trade. [encoderOptimization] is there to measure the load. The hints exist for
     * comparisons. Pure (`OfflineTransducerEngineTest`).
     */
    internal data class OrtSettings(
        val threads: Int,
        val arena: Boolean,
        /** Threads of the decoder and joiner sessions: one unless a hint says the encoder's. */
        val searchThreads: Int = 1,
        /** Whether idle intra-op threads spin before they sleep (ONNX Runtime's default). */
        val spin: Boolean = true,
        /**
         * Whether the encoder session is sequential, so that ONNX Runtime plans which buffers its
         * nodes can share: the same text after a longer load.
         */
        val planReuse: Boolean = false,
        /** The encoder's graph optimisation level; null leaves ONNX Runtime's default (all). */
        val encoderOptimization: GraphOptimization? = null,
    ) {
        /**
         * The encoder's session: in parallel mode unless [planReuse], for what that leaves out of
         * session creation and not for parallel nodes.
         *
         * In sequential mode ONNX Runtime 1.21.1's memory planner (`allocation_planner.cc`,
         * `ComputeSingleStreamReusePlan`) looks for a dead buffer to reuse for every node output:
         * `FindReusableTensor` walks a list of them, and since shapes with symbolic sizes never
         * match, the list only grows. On a TinyASR encoder (nearly 10,000 nodes) that quadratic
         * scan is most of the load. Parallel mode skips it, and with it `FindReusableInput`, so
         * nodes do not work in place either. It needs two inter-op threads: with one there is no
         * inter-op pool and `inference_session.cc` falls back to sequential mode.
         *
         * The price is CPU while dictating. On the CPU provider the whole plan is one task on the
         * inter-op pool, and the thread that called `run` waits for it in a loop that spins
         * (`StreamExecutionContext::WaitAll`): one more busy core for as long as the encoder runs.
         * On a Pixel 8 Pro the default loaded 4.3 to 8.7 s sooner and used 27 to 37 % more CPU
         * (research note section 16). `session.inter_op.allow_spinning=0` does not change that: it
         * only makes the pool's own idle threads sleep at once between passes instead of spinning
         * for a while first.
         *
         * TODO: the maintainer has not decided this trade (`memory/todo.md`). Turning the buffer
         *  search off in sequential mode would avoid it, but the option for that
         *  (`enable_mem_reuse`) is neither in the Java API nor a config key.
         */
        fun encoderSession(): SessionSettings = SessionSettings(
            executionMode = if (planReuse) ExecutionMode.SEQUENTIAL else ExecutionMode.PARALLEL,
            intraOpThreads = threads,
            interOpThreads = if (planReuse) 1 else 2,
            arena = arena,
            optimization = encoderOptimization?.level,
            configEntries = spinEntries() + if (planReuse) emptyMap() else mapOf(INTER_OP_SPINNING to "0"),
        )

        /**
         * The session of the decoder and of the joiner: small graphs with little to plan, run once
         * a token, where the hand-over to another thread would be paid every time.
         */
        fun searchSession(): SessionSettings = SessionSettings(
            executionMode = ExecutionMode.SEQUENTIAL,
            intraOpThreads = searchThreads,
            interOpThreads = 1,
            arena = arena,
            optimization = null,
            configEntries = spinEntries(),
        )

        private fun spinEntries(): Map<String, String> = if (spin) emptyMap() else mapOf(INTRA_OP_SPINNING to "0")

        /** The levels below ONNX Runtime's default, by the [hint] value that asks for each. */
        enum class GraphOptimization(val hint: String, val level: OrtSession.SessionOptions.OptLevel) {
            NONE("none", OrtSession.SessionOptions.OptLevel.NO_OPT),
            BASIC("basic", OrtSession.SessionOptions.OptLevel.BASIC_OPT),
            EXTENDED("extended", OrtSession.SessionOptions.OptLevel.EXTENDED_OPT),
        }

        companion object {
            const val INTER_OP_SPINNING = "session.inter_op.allow_spinning"
            const val INTRA_OP_SPINNING = "session.intra_op.allow_spinning"

            fun of(options: SpeechEngineOptions): OrtSettings {
                val threads = if (options.engineHints[HINT_THREADS] == "one") 1 else options.threads.coerceIn(1, 8)
                return OrtSettings(
                    threads = threads,
                    arena = options.engineHints[HINT_ARENA] != "off",
                    searchThreads = if (options.engineHints[HINT_SEARCH_THREADS] == "options") threads else 1,
                    spin = options.engineHints[HINT_SPIN] != "off",
                    planReuse = options.engineHints[HINT_PLAN] == "reuse",
                    encoderOptimization = GraphOptimization.entries.find { it.hint == options.engineHints[HINT_OPTIMIZATION] },
                )
            }
        }
    }

    /** What one ONNX Runtime session is created with; a plain value, so that a test can read it. */
    internal data class SessionSettings(
        val executionMode: ExecutionMode,
        val intraOpThreads: Int,
        val interOpThreads: Int,
        val arena: Boolean,
        /** Null leaves ONNX Runtime's default (all optimisations). */
        val optimization: OrtSession.SessionOptions.OptLevel?,
        val configEntries: Map<String, String>,
    ) {
        fun applyTo(options: OrtSession.SessionOptions) {
            options.setExecutionMode(executionMode)
            options.setIntraOpNumThreads(intraOpThreads)
            options.setInterOpNumThreads(interOpThreads)
            options.setCPUArenaAllocator(arena)
            // The encoder's input grows with every pass: no fixed memory pattern.
            options.setMemoryPatternOptimization(false)
            optimization?.let(options::setOptimizationLevel)
            configEntries.forEach(options::addConfigEntry)
        }
    }

    companion object {
        const val ENGINE_ID = "zipformer-transducer-offline"

        /** `engineHints["threads"] = "one"`: one thread instead of [SpeechEngineOptions.threads]. */
        const val HINT_THREADS = "threads"

        /** `engineHints["arena"] = "off"`: without ONNX Runtime's CPU arena. */
        const val HINT_ARENA = "arena"

        /** `engineHints["search"] = "options"`: the encoder's thread count for the decoder and joiner too. */
        const val HINT_SEARCH_THREADS = "search"

        /** `engineHints["spin"] = "off"`: the intra-op threads sleep at once when idle (the inter-op ones always do). */
        const val HINT_SPIN = "spin"

        /** `engineHints["plan"] = "reuse"`: the encoder in sequential mode, with buffer reuse planned. */
        const val HINT_PLAN = "plan"

        /** `engineHints["opt"] = "none" | "basic" | "extended"`: the encoder's graph optimisation level. */
        const val HINT_OPTIMIZATION = "opt"

        const val ENCODER = "encoder.onnx"
        const val DECODER = "decoder.onnx"
        const val JOINER = "joiner.onnx"
        const val TOKENS_FILE = "tokens.txt"
        const val CONFIG_FILE = "transducer.json"
        val REQUIRED_FILES = listOf(ENCODER, DECODER, JOINER, TOKENS_FILE, CONFIG_FILE)

        /** Least new audio a pass waits for: one second, the interval the research note priced. */
        const val PASS_SAMPLES = TransducerConfig.SAMPLE_RATE

        /**
         * New audio the next pass waits for after one that took [lastPassMillis]: twice that
         * much audio, at least [PASS_SAMPLES]. A pass re-decodes the whole open segment, so on a
         * slow core it outgrows a second; a fixed one-second interval would then run passes back
         * to back for the rest of the segment. Twice the cost keeps recognition to about half of
         * one core. Capped so a single slow pass (a busy phone) cannot silence live text.
         */
        internal fun samplesBeforeNextPass(lastPassMillis: Long): Int =
            (2 * lastPassMillis.coerceIn(0, MAX_PACED_PASS_MILLIS) * TransducerConfig.SAMPLE_RATE / 1_000).toInt()
                .coerceAtLeast(PASS_SAMPLES)

        private const val MAX_PACED_PASS_MILLIS = 2_000L

        private const val HARD_LIMIT_SLACK_SECONDS = 30
        private const val MAX_DIM = 4_096L

        /** Most layers of decoder state accepted (the recurrent TinyASR decoders have 2). */
        private const val MAX_STATE_LAYERS = 16L
        private const val UNKNOWN_PIECE = "<unk>"

        // The encoder's own statement of what it is (ONNX custom metadata).
        private const val META_MODEL_TYPE = "model_type"
        private const val MODEL_TYPE_TINYASR = "tiny_asr"

        /** Longest metadata value repeated in a message; it is pack input. */
        private const val MAX_SHOWN_METADATA = 32

        // Tensor names of an icefall/k2 transducer export.
        private const val ENCODER_FEATURES = "x"
        private const val ENCODER_LENGTHS = "x_lens"
        private const val ENCODER_OUT = "encoder_out"
        private const val ENCODER_OUT_LENGTHS = "encoder_out_lens"
        private const val DECODER_HISTORY = "y"
        private const val DECODER_OUT = "decoder_out"
        private const val DECODER_STATE = "state"
        private const val DECODER_NEXT_STATE = "next_state"
        private const val JOINER_ENCODER = "encoder_out"
        private const val JOINER_DECODER = "decoder_out"
    }
}
