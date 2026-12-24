package tribixbite.cleverkeys.stt

import com.google.common.truth.Truth.assertWithMessage
import io.mockk.mockk
import android.media.AudioRecord
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Review 2026-11-14 (Voice, low): [MicrophoneCapture.start] wrapped EVERY exception from the
 * recorder's construction in [MicUnavailableException], so the controller's
 * `catch (e: SecurityException)` (the "microphone permission missing" message) could never run
 * and a revoked permission was reported as a busy microphone. A [SecurityException] now reaches
 * the caller as itself; other failures are still "unavailable".
 *
 * Mock tier: `AudioRecord.getMinBufferSize` is mocked over the android.jar stub.
 */
class MicrophoneCaptureStartTest {

    @Before
    fun setUp() {
        mockkStatic(AudioRecord::class)
        every { AudioRecord.getMinBufferSize(any(), any(), any()) } returns 3_200
    }

    @After
    fun tearDown() = unmockkAll()

    @Test
    fun aSecurityExceptionReachesTheCaller() {
        val mic = MicrophoneCapture(16_000) { _, _ -> throw SecurityException("RECORD_AUDIO revoked") }
        val thrown = runCatching { mic.start() }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(SecurityException::class.java)
    }

    @Test
    fun otherFailuresAreStillUnavailable() {
        val mic = MicrophoneCapture(16_000) { _, _ -> throw IllegalArgumentException("bad rate") }
        val thrown = runCatching { mic.start() }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(MicUnavailableException::class.java)
    }

    /**
     * A blocking read may return 0 samples while the recorder is still recording (the platform
     * restoring its track). [BufferedPcmSource] takes 0 for the end of the stream, so it ended
     * the dictation.
     */
    @Test
    fun aReadWithoutSamplesIsRetriedNotTheEndOfTheStream() {
        val counts = ArrayDeque(listOf(0, 0, 160))
        val recorder = mockk<AudioRecord>(relaxed = true) {
            every { state } returns AudioRecord.STATE_INITIALIZED
            every { recordingState } returns AudioRecord.RECORDSTATE_RECORDING
            every { read(any<ShortArray>(), any(), any()) } answers { counts.removeFirst() }
        }
        val mic = MicrophoneCapture(16_000) { _, _ -> recorder }
        mic.start()
        assertThat(mic.read(FloatArray(1_600))).isEqualTo(160)
    }

    /** ... but a recorder that never delivers again is a device error, not a hang. */
    @Test
    fun aRecorderThatStaysEmptyIsADeviceError() {
        val recorder = mockk<AudioRecord>(relaxed = true) {
            every { state } returns AudioRecord.STATE_INITIALIZED
            every { recordingState } returns AudioRecord.RECORDSTATE_RECORDING
            every { read(any<ShortArray>(), any(), any()) } returns 0
        }
        val mic = MicrophoneCapture(16_000) { _, _ -> recorder }
        mic.start()
        assertThat(mic.read(FloatArray(1_600))).isEqualTo(-1)
    }

    // ── audio focus and a silenced microphone (audit 2026-12-24, L-15) ──────────────────

    private class CountingFocus : MicFocus {
        var taken = 0
        var released = 0
        override fun take() { taken++ }
        override fun release() { released++ }
    }

    private fun recorder(recording: Boolean = true, sample: Short = 0) = mockk<AudioRecord>(relaxed = true) {
        every { state } returns AudioRecord.STATE_INITIALIZED
        every { recordingState } returns if (recording) AudioRecord.RECORDSTATE_RECORDING else AudioRecord.RECORDSTATE_STOPPED
        every { read(any<ShortArray>(), any(), any()) } answers { firstArg<ShortArray>().fill(sample); 160 }
    }

    @Test
    fun audioFocusIsHeldWhileTheMicrophoneIsOpen() {
        val focus = CountingFocus()
        val mic = MicrophoneCapture(16_000, focus) { _, _ -> recorder() }
        mic.start()
        assertThat(focus.taken to focus.released).isEqualTo(1 to 0)
        mic.close()
        mic.close() // the end of the period closes it from two threads
        assertThat(focus.taken to focus.released).isEqualTo(1 to 1)
    }

    @Test
    fun aMicrophoneThatDoesNotStartGivesTheFocusBack() {
        val focus = CountingFocus()
        val mic = MicrophoneCapture(16_000, focus) { _, _ -> recorder(recording = false) }
        assertThat(runCatching { mic.start() }.exceptionOrNull()).isInstanceOf(MicUnavailableException::class.java)
        assertThat(focus.taken).isEqualTo(focus.released)
    }

    /** A call takes the microphone: the system feeds zeros, and the period listened on to nothing. */
    @Test
    fun aSilencedMicrophoneEndsTheStream() {
        for ((sample, end) in listOf(1_000.toShort() to 0, 0.toShort() to -1)) {
            lateinit var silence: (Boolean) -> Unit
            var watching = true
            val watch = MicSilenceWatch { _, onSilenced -> silence = onSilenced; AutoCloseable { watching = false } }
            val mic = MicrophoneCapture(16_000, MicFocus.None, watch) { _, _ -> recorder(sample = sample) }
            val buffer = FloatArray(160)
            mic.start()
            assertThat(mic.read(buffer)).isEqualTo(160)

            silence(true)
            assertWithMessage("a moment of it is left alone").that(mic.read(buffer)).isEqualTo(160)
            silence(false)
            Thread.sleep(MicrophoneCapture.SILENCED_MILLIS + 50)
            assertWithMessage("and counts from its last start").that(mic.read(buffer)).isEqualTo(160)

            silence(true)
            Thread.sleep(MicrophoneCapture.SILENCED_MILLIS + 50)
            assertWithMessage("first sample $sample").that(mic.read(buffer)).isEqualTo(end)
            mic.close()
            assertThat(watching).isFalse()
        }
    }
}
