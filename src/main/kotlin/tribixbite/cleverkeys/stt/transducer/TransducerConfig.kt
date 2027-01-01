package tribixbite.cleverkeys.stt.transducer

import org.json.JSONObject

/**
 * What a transducer pack says about its graphs (`transducer.json`), written by the pack builder
 * from the model's own metadata.
 *
 * ```
 * { "contextSize": 3, "vocabSize": 500, "inlineMarks": true,
 *   "minSeconds": 1.0, "maxSegmentSeconds": 10,
 *   "features": { "numBins": 80, "frameLengthMs": 25, "frameShiftMs": 10,
 *                 "lowFreq": 20, "highFreq": -400, "preemphasis": 0.97, "removeDcOffset": true } }
 * ```
 *
 * A TinyASR export adds the loop its graphs need (its pack declares engine version 2, see
 * `OfflineTransducerEngine.Factory.versions`):
 *
 * ```
 * { "contextSize": 2, "vocabSize": 2080, "minSeconds": 0.5,
 *   "search": "tinyasr", "numDurations": 5, "recurrentDecoder": true }
 * ```
 *
 * `features` and each of its fields are optional (sherpa-onnx's defaults, see [KaldiFbank]).
 * The file is pack input: every number is bounded here or by the class that consumes it.
 * Pure (`TransducerConfigTest`).
 */
data class TransducerConfig(
    /** Tokens of history the decoder reads. */
    val contextSize: Int,
    /** Token logits the joiner returns; must equal the size of `tokens.txt`. */
    val vocabSize: Int,
    /** True when the model writes `<cap>`-style marks that [InlineMarks] turns into text. */
    val inlineMarks: Boolean,
    /** Audio shorter than this is padded with silence (0.5 to 5; one second when omitted). */
    val minSeconds: Double,
    /** See `SpeechEngine.maxSegmentSeconds`. */
    val maxSegmentSeconds: Int,
    val features: KaldiFbank.Options,
    /** Which search loop the graphs were trained for. */
    val search: Search = Search.STATELESS,
    /** Duration logits the joiner returns after the token logits; 0 for none. */
    val numDurations: Int = 0,
    /** True when the decoder takes and returns a state. The engine holds the graph to it. */
    val recurrentDecoder: Boolean = false,
) {
    /** The search loops the engine has, by their name in the file. */
    enum class Search(val id: String) {
        /** [TransducerGreedySearch]; what a file without the field means. */
        STATELESS("stateless"),

        /** [TinyAsrGreedySearch]. */
        TINYASR("tinyasr"),
    }

    companion object {
        /** Voice packs are 16 kHz (`VoicePackManifest`); the features are built for that rate. */
        const val SAMPLE_RATE = 16_000

        /** Largest `transducer.json` read into memory. */
        const val MAX_FILE_BYTES = 64L * 1024

        /**
         * One pass re-decodes the whole open segment and costs 55–75 ms per second of it on a
         * fast phone core and about twice that on a mid one (research note of 2026-12-29,
         * section 11), so the segment is capped well under an attention model's 20–30 s.
         */
        const val DEFAULT_MAX_SEGMENT_SECONDS = 10

        /** Peel Listen 1's own minimum (`peel_listen.py` pads to one second). */
        const val DEFAULT_MIN_SECONDS = 1.0
        private val SEGMENT_RANGE = 2..30

        /**
         * @throws IllegalArgumentException (or `org.json.JSONException`) for a file that is not
         *   this format or holds a value out of range.
         */
        fun parse(json: String): TransducerConfig {
            val o = JSONObject(json)
            val contextSize = o.getInt("contextSize")
            val vocabSize = o.getInt("vocabSize")
            // The same bounds TransducerGreedySearch and TokenTable enforce, reported here with
            // the field's name.
            require(contextSize in 1..16) { "contextSize $contextSize" }
            require(vocabSize in 2..TokenTable.MAX_TOKENS) { "vocabSize $vocabSize" }
            // Never below half a second: the segmenter can open a segment with one 32 ms hop,
            // and a Zipformer's front end cannot take a handful of frames.
            val minSeconds = o.optDouble("minSeconds", DEFAULT_MIN_SECONDS)
            require(minSeconds >= 0.5 && minSeconds <= 5.0) { "minSeconds $minSeconds" }
            val maxSegment = o.optInt("maxSegmentSeconds", DEFAULT_MAX_SEGMENT_SECONDS)
            require(maxSegment in SEGMENT_RANGE) { "maxSegmentSeconds $maxSegment" }
            require(minSeconds <= maxSegment) { "minSeconds $minSeconds over maxSegmentSeconds $maxSegment" }
            // Read strictly when present: a loop this build lacks, or a count that is not a
            // number, must refuse the pack and not fall back to a loop that types nonsense.
            val search = if (o.has("search")) {
                val id = o.getString("search")
                requireNotNull(Search.entries.firstOrNull { it.id == id }) { "search \"${id.take(32)}\"" }
            } else {
                Search.STATELESS
            }
            val numDurations = if (o.has("numDurations")) o.getInt("numDurations") else 0
            require(TinyAsrGreedySearch.isDurationCount(numDurations)) { "numDurations $numDurations" }
            val recurrentDecoder = if (o.has("recurrentDecoder")) o.getBoolean("recurrentDecoder") else false
            require(search == Search.TINYASR || (numDurations == 0 && !recurrentDecoder)) {
                "numDurations and recurrentDecoder need search \"${Search.TINYASR.id}\""
            }
            val inlineMarks = o.optBoolean("inlineMarks", false)
            // That loop's text leaves out every `<…>` piece, and marks are such pieces.
            require(!(inlineMarks && search == Search.TINYASR)) { "inlineMarks needs search \"${Search.STATELESS.id}\"" }
            val f = o.optJSONObject("features") ?: JSONObject()
            val d = KaldiFbank.Options()
            require(f.optInt("sampleRate", SAMPLE_RATE) == SAMPLE_RATE) { "sample rate must be $SAMPLE_RATE" }
            val features = KaldiFbank.Options(
                sampleRate = SAMPLE_RATE,
                numBins = f.optInt("numBins", d.numBins),
                frameLengthMs = f.optDouble("frameLengthMs", d.frameLengthMs.toDouble()).toFloat(),
                frameShiftMs = f.optDouble("frameShiftMs", d.frameShiftMs.toDouble()).toFloat(),
                lowFreq = f.optDouble("lowFreq", d.lowFreq.toDouble()).toFloat(),
                highFreq = f.optDouble("highFreq", d.highFreq.toDouble()).toFloat(),
                preemphasis = f.optDouble("preemphasis", d.preemphasis.toDouble()).toFloat(),
                removeDcOffset = f.optBoolean("removeDcOffset", d.removeDcOffset),
            )
            // Constructing the extractor runs its own bounds (frame, shift, mel range).
            KaldiFbank(features)
            return TransducerConfig(
                contextSize = contextSize,
                vocabSize = vocabSize,
                inlineMarks = inlineMarks,
                minSeconds = minSeconds,
                maxSegmentSeconds = maxSegment,
                features = features,
                search = search,
                numDurations = numDurations,
                recurrentDecoder = recurrentDecoder,
            )
        }
    }
}
