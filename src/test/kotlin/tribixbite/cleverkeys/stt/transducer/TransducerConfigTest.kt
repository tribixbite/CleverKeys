package tribixbite.cleverkeys.stt.transducer

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assert.assertThrows
import org.junit.Test

/** [TransducerConfig] parsing and its bounds (pure). */
class TransducerConfigTest {

    @Test
    fun theSmallestFileTakesTheDefaults() {
        val c = TransducerConfig.parse("""{"contextSize": 3, "vocabSize": 500}""")
        assertThat(c.contextSize).isEqualTo(3)
        assertThat(c.vocabSize).isEqualTo(500)
        assertThat(c.inlineMarks).isFalse()
        assertThat(c.minSeconds).isEqualTo(1.0)
        assertThat(c.maxSegmentSeconds).isEqualTo(10)
        assertThat(c.features).isEqualTo(KaldiFbank.Options())
    }

    @Test
    fun everyFieldIsRead() {
        val c = TransducerConfig.parse(
            """{"contextSize": 2, "vocabSize": 4128, "inlineMarks": true, "minSeconds": 0.5, "maxSegmentSeconds": 15,
                "features": {"sampleRate": 16000, "numBins": 64, "frameLengthMs": 32, "frameShiftMs": 16,
                             "lowFreq": 0, "highFreq": 7600, "preemphasis": 0, "removeDcOffset": false}}"""
        )
        assertThat(c.inlineMarks).isTrue()
        assertThat(c.minSeconds).isEqualTo(0.5)
        assertThat(c.maxSegmentSeconds).isEqualTo(15)
        assertThat(c.features).isEqualTo(
            KaldiFbank.Options(
                numBins = 64, frameLengthMs = 32f, frameShiftMs = 16f, lowFreq = 0f, highFreq = 7600f,
                preemphasis = 0f, removeDcOffset = false,
            )
        )
    }

    @Test
    fun aNumberSpelledAsNaNIsNeverTakenAsANumber() {
        // The desktop org.json falls back to the default for the string "NaN"; Android's parses
        // it to NaN, which the range check then refuses. Either way no NaN reaches the engine.
        val c = runCatching { TransducerConfig.parse("""{"contextSize": 3, "vocabSize": 500, "minSeconds": "NaN"}""") }
        c.onSuccess { assertThat(it.minSeconds).isEqualTo(TransducerConfig.DEFAULT_MIN_SECONDS) }
        c.onFailure { assertThat(it).isInstanceOf(IllegalArgumentException::class.java) }
        val f = runCatching { TransducerConfig.parse("""{"contextSize": 3, "vocabSize": 500, "features": {"lowFreq": "Infinity"}}""") }
        f.onSuccess { assertThat(it.features.lowFreq).isEqualTo(KaldiFbank.Options().lowFreq) }
        f.onFailure { assertThat(it).isInstanceOf(IllegalArgumentException::class.java) }
    }

    @Test
    fun valuesOutOfRangeAndOtherFilesAreRefused() {
        val bad = listOf(
            """{}""",
            """{"contextSize": 3}""",
            """{"contextSize": 0, "vocabSize": 500}""",
            """{"contextSize": 17, "vocabSize": 500}""",
            """{"contextSize": 3, "vocabSize": 1}""",
            """{"contextSize": 3, "vocabSize": 70000}""",
            """{"contextSize": 3, "vocabSize": 500, "minSeconds": -1}""",
            """{"contextSize": 3, "vocabSize": 500, "minSeconds": 0}""",
            """{"contextSize": 3, "vocabSize": 500, "minSeconds": 0.4}""",
            """{"contextSize": 3, "vocabSize": 500, "minSeconds": 6}""",
            """{"contextSize": 3, "vocabSize": 500, "maxSegmentSeconds": 1}""",
            """{"contextSize": 3, "vocabSize": 500, "maxSegmentSeconds": 600}""",
            """{"contextSize": 3, "vocabSize": 500, "minSeconds": 4, "maxSegmentSeconds": 3}""",
            """{"contextSize": 3, "vocabSize": 500, "features": {"sampleRate": 8000}}""",
            """{"contextSize": 3, "vocabSize": 500, "features": {"numBins": 2}}""",
            """{"contextSize": 3, "vocabSize": 500, "features": {"frameShiftMs": 0.0625}}""",
            """{"contextSize": 3, "vocabSize": 500, "features": {"highFreq": 9000}}""",
            """[1, 2]""",
            """not json""",
        )
        for (json in bad) {
            val e = assertThrows(json, Exception::class.java) { TransducerConfig.parse(json) }
            // A refusal by the parser's own checks, not a crash that happens to be an exception.
            assertWithMessage(json).that(e is IllegalArgumentException || e is org.json.JSONException).isTrue()
        }
    }
}
