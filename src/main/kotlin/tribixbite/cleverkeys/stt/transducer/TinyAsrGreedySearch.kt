package tribixbite.cleverkeys.stt.transducer

/**
 * Greedy search for the TinyASR transducers as sherpa-onnx exports them: an RNN-T or a TDT
 * (token-and-duration) joiner, and a decoder that is either stateless or recurrent.
 *
 * A port of `greedy_search` in sherpa-onnx's `scripts/tiny_asr/test_onnx.py` (Apache-2.0, commit
 * 97df3ce0e78f33b742f9b309a669c6973e581484) for one utterance. Against [TransducerGreedySearch]:
 *
 * - the history starts as all blanks;
 * - the joiner returns [numDurations] more logits after the token logits. With durations a blank
 *   advances `1 + argmax(durations[1:])` frames and a token `argmax(durations)` frames, which may
 *   be none; without them a blank advances one frame and a token none, so one frame can give
 *   several tokens;
 * - a run of emissions that do not advance is cut: the [maxRepeats]th of them advances one frame;
 * - the decoder may carry a state, fed back after every emission;
 * - `<unk>` is a token like any other here; [TokenTable.decodeWithoutSpecials] keeps it out of the
 *   text.
 *
 * It always ends: every [maxRepeats] joiner calls advance at least one frame, so [decode] makes at
 * most `frames * maxRepeats` of them and returns at most that many tokens whatever the graphs say.
 *
 * Pure (`TinyAsrGreedySearchTest`): the model calls are behind [Predictor] and
 * [TransducerGreedySearch.Joiner].
 */
class TinyAsrGreedySearch(
    /** Tokens of history the decoder reads (`context_size` in the decoder's metadata). */
    private val contextSize: Int,
    /** Number of token logits the joiner returns first (`vocab_size`). */
    private val vocabSize: Int,
    /** Number of duration logits after them (`num_durations`); 0 for an RNN-T joiner. */
    private val numDurations: Int,
) {
    init {
        require(contextSize in 1..MAX_CONTEXT) { "context size $contextSize" }
        require(vocabSize in 2..TokenTable.MAX_TOKENS) { "vocabulary size $vocabSize" }
        require(isDurationCount(numDurations)) { "$numDurations durations" }
    }

    /** What the decoder returned: its output, and the state for its next run (null when stateless). */
    class Prediction(val output: FloatArray, val state: FloatArray?)

    /**
     * The decoder network for a history of exactly `contextSize` token ids. [predict] gets the
     * state its previous call returned, and the initial state of [decode] the first time.
     */
    fun interface Predictor {
        fun predict(history: LongArray, state: FloatArray?): Prediction
    }

    /** Emissions in a row that may stay on one frame: upstream's five for TDT, three for RNN-T. */
    private val maxRepeats = if (numDurations > 0) MAX_REPEATS_TDT else MAX_REPEATS_RNNT

    /**
     * The token ids of [frames] encoder frames, or null when [isCancelled] turned true (it is
     * read before every joiner call, so at least once a frame visited).
     *
     * @param initialState the recurrent decoder's start state (zeros), null for a stateless one.
     * @throws IllegalStateException when the joiner does not return exactly
     *   `vocabSize + numDurations` logits.
     */
    fun decode(
        frames: Int,
        initialState: FloatArray?,
        predictor: Predictor,
        joiner: TransducerGreedySearch.Joiner,
        isCancelled: () -> Boolean = { false },
    ): IntArray? {
        require(frames in 0..Int.MAX_VALUE / maxRepeats) { "$frames frames" }
        if (frames == 0) return IntArray(0)
        val history = LongArray(contextSize) { BLANK.toLong() }
        // The class bound: no more emissions than joiner calls, no more calls than this.
        val tokens = IntArray(frames * maxRepeats)
        var count = 0
        var prediction = predictor.predict(history, initialState)
        var t = 0
        var repeats = 0
        while (t < frames) {
            if (isCancelled()) return null
            val logits = joiner.join(t, prediction.output)
            check(logits.size == vocabSize + numDurations) {
                "joiner returned ${logits.size} logits for $vocabSize tokens and $numDurations durations"
            }
            val token = argmax(logits, 0, vocabSize)
            var step = when {
                numDurations == 0 -> if (token == BLANK) 1 else 0
                // A blank must advance, so its duration 0 is not a candidate.
                token == BLANK -> 1 + argmax(logits, vocabSize + 1, logits.size)
                else -> argmax(logits, vocabSize, logits.size)
            }
            if (token != BLANK) {
                tokens[count++] = token
                System.arraycopy(history, 1, history, 0, contextSize - 1)
                history[contextSize - 1] = token.toLong()
                prediction = predictor.predict(history, prediction.state)
            }
            repeats = if (step == 0) repeats + 1 else 0
            if (repeats == maxRepeats) {
                step = 1
                repeats = 0
            }
            t += step
        }
        return tokens.copyOf(count)
    }

    /**
     * Offset from [from] of the largest of `values[from until until]`; the first of equal ones.
     *
     * NaN compares greater than nothing and nothing compares greater than it. So a NaN at [from]
     * stays the answer (for the tokens: a blank, which advances), and a NaN anywhere else is
     * passed over. NumPy's argmax, which the reference uses, would return the NaN; a healthy
     * graph returns none.
     */
    private fun argmax(values: FloatArray, from: Int, until: Int): Int {
        var best = from
        for (i in from + 1 until until) if (values[i] > values[best]) best = i
        return best - from
    }

    companion object {
        private const val BLANK = TransducerGreedySearch.BLANK

        /** Largest decoder context accepted (the exports use 2 and 6). */
        private const val MAX_CONTEXT = 16

        /** Most duration logits accepted (the TDT exports have 5: 0 to 4 frames). */
        const val MAX_DURATIONS = 32

        private const val MAX_REPEATS_TDT = 5
        private const val MAX_REPEATS_RNNT = 3

        /** None, or at least two: with only duration 0 a blank would have no way to advance. */
        fun isDurationCount(n: Int): Boolean = n == 0 || n in 2..MAX_DURATIONS
    }
}
