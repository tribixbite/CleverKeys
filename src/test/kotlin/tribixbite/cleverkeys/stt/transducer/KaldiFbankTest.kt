package tribixbite.cleverkeys.stt.transducer

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.ln

/**
 * [KaldiFbank] against kaldi-native-fbank 1.24.0, the library sherpa-onnx computes a
 * transducer's features with.
 *
 * Fixtures (`src/test/resources/stt/fbank/`): `*.s16le` is 16 kHz mono PCM cut from the tracked
 * LibriSpeech sample (`src/androidTestModels/assets/voicepack/sample.wav`, CC BY 4.0), and
 * `*.fbank80.f32le` is what `scripts/research/stt/fbank_reference/dump_fbank.cc` wrote for it
 * with sherpa-onnx's default options. Regenerate both with that folder's README.
 */
class KaldiFbankTest {

    private val dir = File("src/test/resources/stt/fbank")
    private val fbank = KaldiFbank()

    private fun pcm(name: String): FloatArray {
        val bytes = File(dir, name).readBytes()
        val shorts = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        // The reference program scales the same way: int16 / 32768 in single precision.
        return FloatArray(shorts.remaining()) { shorts.get(it) / 32768f }
    }

    private fun reference(name: String): FloatArray {
        val floats = ByteBuffer.wrap(File(dir, name).readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(floats.remaining()).also { floats.get(it) }
    }

    /** Largest absolute difference, in natural-log units. */
    private fun maxDifference(a: FloatArray, b: FloatArray): Float {
        assertThat(a.size).isEqualTo(b.size)
        var worst = 0f
        for (i in a.indices) worst = maxOf(worst, abs(a[i] - b[i]))
        return worst
    }

    /**
     * What the engine relies on to decode a growing segment: frames whose window lies inside
     * the audio do not change when audio is appended, so a pass may take them from the pass
     * before. Bit for bit, at lengths around the frame and shift boundaries.
     */
    @Test
    fun settledFramesAreTheSameHoweverMuchAudioFollows() {
        val samples = pcm("speech_20833.s16le")
        val whole = fbank.compute(samples)
        for (n in listOf(0, 1, 279, 280, 281, 439, 440, 441, 600, 8_000, 16_000, 16_001, 16_079, 16_080, 20_832, 20_833)) {
            val settled = fbank.settledFrames(n)
            val prefix = fbank.compute(samples, n)
            assertWithMessage("settled frames of $n samples").that(settled).isAtMost(fbank.frameCount(n))
            assertWithMessage("frames of $n samples that the whole signal changes")
                .that(prefix.copyOf(settled * 80).contentEquals(whole.copyOf(settled * 80))).isTrue()
            // The first frame past the settled ones does reach beyond the audio: it differs
            // (speech is not its own mirror image), or the count would be too cautious.
            if (settled < fbank.frameCount(n) && n >= 600 && n < 20_000) {
                assertWithMessage("frame $settled of $n samples").that(
                    prefix.copyOfRange(settled * 80, (settled + 1) * 80).contentEquals(whole.copyOfRange(settled * 80, (settled + 1) * 80)),
                ).isFalse()
            }
            // Taking the settled frames from the shorter signal gives the whole signal's features.
            assertWithMessage("reuse from $n samples").that(fbank.compute(samples, samples.size, prefix, settled).contentEquals(whole)).isTrue()
        }
        assertThat(fbank.settledFrames(279)).isEqualTo(0)
        assertThat(fbank.settledFrames(280)).isEqualTo(1)
        assertThat(fbank.settledFrames(440)).isEqualTo(2)
        assertThat(fbank.settledFrames(16_000)).isEqualTo(99)
    }

    @Test
    fun moreKnownFramesThanAreSettledOrHeldAreRefused() {
        val samples = pcm("speech_20833.s16le")
        val whole = fbank.compute(samples)
        val settled = fbank.settledFrames(samples.size)
        assertThrows(IllegalArgumentException::class.java) { fbank.compute(samples, samples.size, whole, settled + 1) }
        assertThrows(IllegalArgumentException::class.java) { fbank.compute(samples, samples.size, FloatArray(79), 1) }
        assertThrows(IllegalArgumentException::class.java) { fbank.compute(samples, samples.size, whole, -1) }
    }

    @Test
    fun geometryIsTheReferences() {
        assertThat(fbank.frameLength).isEqualTo(400)
        assertThat(fbank.frameShift).isEqualTo(160)
        assertThat(fbank.fftSize).isEqualTo(512)
        assertThat(fbank.numBins).isEqualTo(80)
    }

    @Test
    fun speechMatchesKaldiNativeFbank() {
        assertWithMessage("run from the project root").that(dir.isDirectory).isTrue()
        val samples = pcm("speech_20833.s16le")
        val expected = reference("speech_20833.fbank80.f32le")
        assertThat(samples.size).isEqualTo(20_833)
        val actual = fbank.compute(samples)
        assertThat(actual.size).isEqualTo(130 * 80)
        // Both sides work in single precision but with different FFTs (the reference: kissfft in
        // float; here: radix-2 in double), so they agree to rounding, not bit for bit. The
        // speech fixture spans -15.9..+5.5; 2e-3 is 1/10,000 of that range. A review's fifteen
        // deliberately wrong variants (window, order, reflection, mel edges, floor) were off by 0.24 or more.
        assertThat(maxDifference(actual, expected)).isLessThan(TOLERANCE)
    }

    @Test
    fun aSignalShorterThanOneFrameIsReflectedAsTheReferenceDoes() {
        // 250 samples against a 400-sample frame: both frames reflect at the start AND the end.
        val samples = pcm("short_250.s16le")
        val expected = reference("short_250.fbank80.f32le")
        assertThat(fbank.frameCount(samples.size)).isEqualTo(2)
        assertThat(maxDifference(fbank.compute(samples), expected)).isLessThan(TOLERANCE)
    }

    @Test
    fun theSamplesArgumentLimitsWhatIsRead() {
        val samples = pcm("speech_20833.s16le")
        val padded = samples.copyOf(samples.size + 5_000).also { it.fill(0.5f, samples.size, it.size) }
        assertThat(fbank.compute(padded, samples.size)).isEqualTo(fbank.compute(samples))
        assertThrows(IllegalArgumentException::class.java) { fbank.compute(samples, samples.size + 1) }
        assertThrows(IllegalArgumentException::class.java) { fbank.compute(samples, -1) }
    }

    @Test
    fun frameCountRoundsToTheNearestShift() {
        assertThat(fbank.frameCount(0)).isEqualTo(0)
        assertThat(fbank.frameCount(79)).isEqualTo(0)
        assertThat(fbank.frameCount(80)).isEqualTo(1)
        assertThat(fbank.frameCount(239)).isEqualTo(1)
        assertThat(fbank.frameCount(240)).isEqualTo(2)
        assertThat(fbank.frameCount(16_000)).isEqualTo(100)
        assertThat(fbank.compute(FloatArray(0))).isEmpty()
        assertThat(fbank.compute(FloatArray(79))).isEmpty()
    }

    @Test
    fun silenceIsTheLogFloorInEveryBin() {
        val out = fbank.compute(FloatArray(1_600))
        assertThat(out.size).isEqualTo(10 * 80)
        val floor = ln(KaldiFbank.FLOAT_EPSILON)
        for (v in out) assertThat(v).isEqualTo(floor)
    }

    @Test
    fun aConstantSignalIsSilenceOnceItsOffsetIsRemoved() {
        val out = fbank.compute(FloatArray(1_600) { 0.25f })
        // Not exactly the floor: removing the mean in single precision leaves rounding noise.
        for (v in out) assertThat(v).isLessThan(-12f)
    }

    @Test
    fun implausibleOptionsAreRefused() {
        assertThrows(IllegalArgumentException::class.java) { KaldiFbank(KaldiFbank.Options(numBins = 2)) }
        assertThrows(IllegalArgumentException::class.java) { KaldiFbank(KaldiFbank.Options(sampleRate = 4_000)) }
        assertThrows(IllegalArgumentException::class.java) { KaldiFbank(KaldiFbank.Options(frameShiftMs = 0f)) }
        assertThrows(IllegalArgumentException::class.java) { KaldiFbank(KaldiFbank.Options(frameLengthMs = 1_000f)) }
        assertThrows(IllegalArgumentException::class.java) { KaldiFbank(KaldiFbank.Options(lowFreq = 9_000f)) }
        assertThrows(IllegalArgumentException::class.java) { KaldiFbank(KaldiFbank.Options(highFreq = 9_000f)) }
        assertThrows(IllegalArgumentException::class.java) { KaldiFbank(KaldiFbank.Options(preemphasis = 1.5f)) }
        // A one-sample shift (320,000 frames for 20 s), a shift past the frame, a non-number.
        assertThrows(IllegalArgumentException::class.java) { KaldiFbank(KaldiFbank.Options(frameShiftMs = 0.0625f)) }
        assertThrows(IllegalArgumentException::class.java) { KaldiFbank(KaldiFbank.Options(frameShiftMs = 26f)) }
        assertThrows(IllegalArgumentException::class.java) { KaldiFbank(KaldiFbank.Options(frameShiftMs = 1e9f)) }
        assertThrows(IllegalArgumentException::class.java) { KaldiFbank(KaldiFbank.Options(frameShiftMs = Float.NaN)) }
        // An odd frame with a shift of half of it or more reflects differently in the reference.
        assertThrows(IllegalArgumentException::class.java) {
            KaldiFbank(KaldiFbank.Options(sampleRate = 22_050, frameLengthMs = 25f, frameShiftMs = 13.7f))
        }
    }

    @Test
    fun otherGeometriesAreAcceptedAndMoreAudioThanTheCapIsRefused() {
        // 551-sample (odd) frame with a 220-sample shift: allowed, less than half the frame.
        val odd = KaldiFbank(KaldiFbank.Options(sampleRate = 22_050))
        assertThat(odd.frameLength).isEqualTo(551)
        assertThat(odd.frameShift).isEqualTo(220)
        assertThat(odd.fftSize).isEqualTo(1_024)
        assertThat(odd.compute(FloatArray(2_205)).size).isEqualTo(10 * 80)
        // 256 bins at a 1 ms shift: 2^24 values is 65,536 frames, 65.5 s.
        val dense = KaldiFbank(KaldiFbank.Options(numBins = 256, frameShiftMs = 1f, lowFreq = 0f, highFreq = 0f))
        assertThrows(IllegalArgumentException::class.java) { dense.compute(FloatArray(16 * 65_600)) }
    }

    private companion object {
        const val TOLERANCE = 2e-3f
    }
}
