package tribixbite.cleverkeys.stt.transducer

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin

/**
 * Kaldi log mel filterbank features, the input of icefall/k2 Zipformer transducers.
 *
 * A port of the part of kaldi-native-fbank (Apache-2.0; `feature-window.cc`, `feature-fbank.cc`,
 * `mel-computations.cc`, release 1.24.0) that sherpa-onnx runs for an offline transducer with its
 * default `FeatureExtractorConfig` (`sherpa-onnx/csrc/offline-stream.cc`): samples in [-1, 1],
 * no dither, frames placed with `snip_edges = false` (frame count = samples / shift rounded to
 * nearest, the edges filled by reflection), DC offset removed, preemphasis, a Povey window, the
 * power spectrum of the zero-padded frame, triangular filters evenly spaced on Kaldi's mel
 * scale, and `ln(max(energy, FLT_EPSILON))`.
 *
 * Immutable after construction and safe to share between threads: [compute] keeps its work
 * arrays on its own stack frame. Pure (`KaldiFbankTest` compares it with kaldi-native-fbank's
 * own output for the same samples).
 */
class KaldiFbank(val options: Options = Options()) {

    /** Defaults are sherpa-onnx's, which the published transducer packs were exported for. */
    data class Options(
        val sampleRate: Int = 16_000,
        val numBins: Int = 80,
        val frameLengthMs: Float = 25f,
        val frameShiftMs: Float = 10f,
        /** Lower edge of the first filter, Hz. */
        val lowFreq: Float = 20f,
        /** Upper edge of the last filter, Hz; zero or negative is an offset from Nyquist. */
        val highFreq: Float = -400f,
        val preemphasis: Float = 0.97f,
        val removeDcOffset: Boolean = true,
    )

    /** Samples in one analysis frame (400 at the defaults). */
    val frameLength: Int = (options.sampleRate * 0.001f * options.frameLengthMs).toInt()

    /** Samples between frame starts (160 at the defaults). */
    val frameShift: Int = (options.sampleRate * 0.001f * options.frameShiftMs).toInt()

    /** The frame zero-padded to a power of two for the FFT (512 at the defaults). */
    val fftSize: Int

    val numBins: Int get() = options.numBins

    private val window: FloatArray
    private val cosTable: DoubleArray
    private val sinTable: DoubleArray
    private val bitReversed: IntArray

    /** Filter [b] covers FFT bins `melOffset[b] until melOffset[b] + melWeights[b].size`. */
    private val melOffset: IntArray
    private val melWeights: Array<FloatArray>

    init {
        require(options.sampleRate in 8_000..48_000) { "sample rate ${options.sampleRate}" }
        require(options.numBins in 3..256) { "mel bins ${options.numBins}" }
        // The shift is bounded from below (a pack asking for one-sample steps would make a
        // 20 s segment 320,000 frames) and by the frame (no gaps between frames).
        require(frameLength in 2..MAX_FRAME_LENGTH && frameShift >= options.sampleRate / 1000 && frameShift <= frameLength) {
            "frame of $frameLength samples every $frameShift"
        }
        // The reference computes the last frames from a trimmed remainder of the signal, and
        // for an odd frame with a shift of at least half of it that reflects one sample
        // differently from [extract] (review, 2026-12-30). No published model uses such a
        // frame; refuse it instead of differing silently.
        require(frameLength % 2 == 0 || 2 * frameShift < frameLength) {
            "an odd frame of $frameLength samples with a shift of $frameShift is not supported"
        }
        require(options.preemphasis in 0f..1f) { "preemphasis ${options.preemphasis}" }
        var n = 1
        while (n < frameLength) n = n shl 1
        fftSize = n

        // feature-window.cc GetWindow("povey"): a Hann window raised to 0.85, zero at both ends.
        val a = 2.0 * PI / (frameLength - 1)
        window = FloatArray(frameLength) { (0.5 - 0.5 * cos(a * it)).pow(0.85).toFloat() }

        val half = fftSize / 2
        cosTable = DoubleArray(half) { cos(2.0 * PI * it / fftSize) }
        sinTable = DoubleArray(half) { sin(2.0 * PI * it / fftSize) }
        val bits = Integer.numberOfTrailingZeros(fftSize)
        bitReversed = IntArray(fftSize) { Integer.reverse(it) ushr (32 - bits) }

        // mel-computations.cc InitKaldiMelBanks, VTLN warp 1.0, htk_mode false.
        val nyquist = 0.5f * options.sampleRate
        val high = if (options.highFreq > 0f) options.highFreq else nyquist + options.highFreq
        require(options.lowFreq >= 0f && options.lowFreq < nyquist && high > 0f && high <= nyquist && high > options.lowFreq) {
            "mel range ${options.lowFreq}..$high Hz against Nyquist $nyquist"
        }
        val binWidth = options.sampleRate.toFloat() / fftSize
        val melLow = melScale(options.lowFreq)
        val melDelta = (melScale(high) - melLow) / (options.numBins + 1)
        val offsets = IntArray(options.numBins)
        val weights = arrayOfNulls<FloatArray>(options.numBins)
        for (bin in 0 until options.numBins) {
            val left = melLow + bin * melDelta
            val center = melLow + (bin + 1) * melDelta
            val right = melLow + (bin + 2) * melDelta
            val row = FloatArray(half)
            var first = -1
            var last = -1
            for (i in 0 until half) {
                val mel = melScale(binWidth * i)
                if (mel > left && mel < right) {
                    row[i] = if (mel <= center) (mel - left) / (center - left) else (right - mel) / (right - center)
                    if (first == -1) first = i
                    last = i
                }
            }
            // A filter narrower than the FFT bin spacing holds no bin; the reference then uses an
            // all-zero filter (as librosa and torchaudio do) instead of failing.
            if (first == -1) {
                offsets[bin] = 0
                weights[bin] = FloatArray(0)
            } else {
                offsets[bin] = first
                weights[bin] = row.copyOfRange(first, last + 1)
            }
        }
        melOffset = offsets
        melWeights = Array(options.numBins) { weights[it]!! }
    }

    /**
     * Frames [samples] of audio yield: `samples / frameShift` rounded to nearest
     * (feature-window.cc `NumFrames` with `snip_edges = false`, input finished).
     */
    fun frameCount(samples: Int): Int = if (samples <= 0) 0 else (samples + frameShift / 2) / frameShift

    /**
     * How many leading frames of a signal of [samples] values stay the same however much audio
     * is appended: the frames whose window ends inside the signal. Later frames reach past the
     * end and are filled by reflection, so they change when the signal grows. (A first frame
     * that starts before sample 0 reflects around the start, which appending does not move.)
     */
    fun settledFrames(samples: Int): Int {
        // Frame f covers [f * shift + shift / 2 - length / 2, … + length); it ends inside the
        // signal when that upper bound is at most `samples`.
        val room = samples.toLong() - (frameShift / 2 - frameLength / 2 + frameLength)
        if (room < 0) return 0
        return minOf(room / frameShift + 1, frameCount(samples).toLong()).toInt()
    }

    /**
     * The features of the first [samples] values of [pcm] (mono, [-1, 1], at
     * [Options.sampleRate]): `frameCount(samples) * numBins` floats, frame by frame.
     *
     * A caller that decodes a growing signal again and again passes what it computed last time:
     * the first [knownFrames] frames are copied from [known] instead of being computed. They
     * must be frames of this same signal that were settled when computed
     * ([settledFrames] of the length they were computed for).
     *
     * @throws IllegalArgumentException for more audio than gives 2^24 values, or for more known
     *   frames than [known] holds or this signal has settled.
     */
    fun compute(pcm: FloatArray, samples: Int = pcm.size, known: FloatArray = NO_FRAMES, knownFrames: Int = 0): FloatArray {
        require(samples in 0..pcm.size) { "$samples samples of ${pcm.size}" }
        val frames = frameCount(samples)
        require(frames.toLong() * options.numBins <= MAX_OUTPUT_VALUES) { "$frames frames of ${options.numBins} bins" }
        require(knownFrames in 0..settledFrames(samples) && knownFrames.toLong() * options.numBins <= known.size) {
            "$knownFrames known frames (${known.size} values) for a signal with ${settledFrames(samples)} settled"
        }
        val out = FloatArray(frames * options.numBins)
        if (frames == 0) return out
        System.arraycopy(known, 0, out, 0, knownFrames * options.numBins)
        val frame = FloatArray(frameLength)
        val re = DoubleArray(fftSize)
        val im = DoubleArray(fftSize)
        val power = FloatArray(fftSize / 2)
        for (f in knownFrames until frames) {
            extract(pcm, samples, f, frame)
            process(frame)
            powerSpectrum(frame, re, im, power)
            val base = f * options.numBins
            for (bin in 0 until options.numBins) {
                val w = melWeights[bin]
                val offset = melOffset[bin]
                var energy = 0f
                for (k in w.indices) energy += w[k] * power[offset + k]
                out[base + bin] = ln(max(energy, FLOAT_EPSILON))
            }
        }
        return out
    }

    /**
     * Frame [f] of the signal: its midpoint is `f * shift + shift / 2`, and samples before the
     * start or past the end are taken by reflection (feature-window.cc `ExtractWindow`).
     */
    private fun extract(pcm: FloatArray, samples: Int, f: Int, frame: FloatArray) {
        val start = frameShift.toLong() * f + frameShift / 2 - frameLength / 2
        if (start >= 0 && start + frameLength <= samples) {
            System.arraycopy(pcm, start.toInt(), frame, 0, frameLength)
            return
        }
        for (s in 0 until frameLength) {
            var i = s + start
            // -1 → 0, -2 → 1; n → n - 1, n + 1 → n - 2; repeated for a signal shorter than a frame.
            while (i < 0 || i >= samples) i = if (i < 0) -i - 1 else 2L * samples - 1 - i
            frame[s] = pcm[i.toInt()]
        }
    }

    /** DC removal, preemphasis and the window, in the reference's order and in single precision. */
    private fun process(frame: FloatArray) {
        if (options.removeDcOffset) {
            var sum = 0f
            for (v in frame) sum += v
            val mean = sum / frameLength
            for (i in frame.indices) frame[i] -= mean
        }
        val c = options.preemphasis
        if (c != 0f) {
            for (i in frameLength - 1 downTo 1) frame[i] -= c * frame[i - 1]
            frame[0] -= c * frame[0]
        }
        for (i in frame.indices) frame[i] *= window[i]
    }

    /**
     * `|FFT|²` of the zero-padded [frame] for bins `0 until fftSize / 2` (the filters never reach
     * the Nyquist bin). An iterative radix-2 transform in double precision: 512 points a frame
     * and 100 frames a second is far below anything worth a faster real-input transform.
     */
    private fun powerSpectrum(frame: FloatArray, re: DoubleArray, im: DoubleArray, power: FloatArray) {
        for (i in 0 until fftSize) {
            val j = bitReversed[i]
            re[j] = if (i < frameLength) frame[i].toDouble() else 0.0
            im[j] = 0.0
        }
        var size = 2
        while (size <= fftSize) {
            val halfSize = size / 2
            val step = fftSize / size
            var start = 0
            while (start < fftSize) {
                var k = 0
                for (j in start until start + halfSize) {
                    val wr = cosTable[k]
                    val wi = -sinTable[k]
                    val tr = re[j + halfSize] * wr - im[j + halfSize] * wi
                    val ti = re[j + halfSize] * wi + im[j + halfSize] * wr
                    re[j + halfSize] = re[j] - tr
                    im[j + halfSize] = im[j] - ti
                    re[j] += tr
                    im[j] += ti
                    k += step
                }
                start += size
            }
            size = size shl 1
        }
        for (i in power.indices) power[i] = (re[i] * re[i] + im[i] * im[i]).toFloat()
    }

    companion object {
        /** `std::numeric_limits<float>::epsilon()`, the reference's floor under the logarithm. */
        const val FLOAT_EPSILON = 1.1920929e-7f

        /** Longest frame accepted (a pack's config is input): 4,096 samples is 85 ms at 48 kHz. */
        private const val MAX_FRAME_LENGTH = 4_096

        /** Most values one [compute] returns: 64 MiB of floats, 35 minutes at the defaults. */
        private const val MAX_OUTPUT_VALUES = 1L shl 24

        private val NO_FRAMES = FloatArray(0)

        /** Kaldi's mel scale, in single precision as the reference computes it. */
        private fun melScale(freq: Float): Float = 1127f * ln(1f + freq / 700f)
    }
}
