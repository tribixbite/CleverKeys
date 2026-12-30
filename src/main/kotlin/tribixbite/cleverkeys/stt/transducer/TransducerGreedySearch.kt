package tribixbite.cleverkeys.stt.transducer

/**
 * Greedy search for a stateless transducer (icefall/k2 Zipformer: encoder, a decoder that sees
 * only the last [contextSize] tokens, and a joiner).
 *
 * A port of the standard path of sherpa-onnx's
 * `offline-transducer-greedy-search-decoder.cc` (Apache-2.0) for one utterance: the history
 * starts as `[-1, …, -1, 0]`, each encoder frame is joined with the current decoder output, and
 * the best token is appended unless it is the blank (id 0) or the unknown token. At most one
 * token is emitted per frame, and the decoder runs again only after an emission, so a frame of
 * silence costs one joiner call.
 *
 * The model calls are behind [Predictor] and [Joiner], which keeps this class pure
 * (`TransducerGreedySearchTest`) and the ONNX Runtime code in the engine.
 *
 * TODO: Peel Listen 1's own script decodes with a modified beam search of four paths; this is
 * the greedy search the desk measurements in
 * `docs/research/2026-12-29-tinyasr-ecosystem-and-new-models.md` were made with. The TinyASR
 * exports' loop (several tokens a frame, optional durations, a recurrent decoder) is a
 * different function in the reference and is not ported.
 */
class TransducerGreedySearch(
    /** Tokens of history the decoder reads (`context_size` in the decoder's metadata). */
    private val contextSize: Int,
    /** Number of token logits the joiner returns (`vocab_size`). */
    private val vocabSize: Int,
    /** Id of `<unk>`, treated as a blank as the reference does; -1 when the table has none. */
    private val unknownId: Int = -1,
) {
    init {
        require(contextSize in 1..MAX_CONTEXT) { "context size $contextSize" }
        require(vocabSize in 2..TokenTable.MAX_TOKENS) { "vocabulary size $vocabSize" }
        require(unknownId in -1 until vocabSize) { "unknown id $unknownId" }
    }

    /** The decoder network: the output for a history of exactly `contextSize` token ids. */
    fun interface Predictor {
        fun predict(history: LongArray): FloatArray
    }

    /** The joiner network: at least `vocabSize` logits for encoder frame [frame]. */
    fun interface Joiner {
        fun join(frame: Int, decoderOut: FloatArray): FloatArray
    }

    /**
     * The token ids of [frames] encoder frames, or null when [isCancelled] turned true (it is
     * read before every frame).
     *
     * @throws IllegalStateException when the joiner returns fewer than `vocabSize` logits.
     */
    fun decode(frames: Int, predictor: Predictor, joiner: Joiner, isCancelled: () -> Boolean = { false }): IntArray? {
        require(frames >= 0) { "$frames frames" }
        val history = LongArray(contextSize) { -1L }
        history[contextSize - 1] = BLANK.toLong()
        val tokens = IntArray(frames)
        var count = 0
        if (frames == 0) return tokens
        var decoderOut = predictor.predict(history)
        for (t in 0 until frames) {
            if (isCancelled()) return null
            val logits = joiner.join(t, decoderOut)
            check(logits.size >= vocabSize) { "joiner returned ${logits.size} logits for a vocabulary of $vocabSize" }
            // The reference takes the argmax after a log-softmax, which does not move it. The
            // first of equal maxima wins (std::max_element); a NaN never compares greater.
            var best = 0
            for (i in 1 until vocabSize) if (logits[i] > logits[best]) best = i
            if (best != BLANK && best != unknownId) {
                tokens[count++] = best
                System.arraycopy(history, 1, history, 0, contextSize - 1)
                history[contextSize - 1] = best.toLong()
                decoderOut = predictor.predict(history)
            }
        }
        return tokens.copyOf(count)
    }

    companion object {
        const val BLANK = 0

        /** Largest decoder context accepted (published models use 2 or 3). */
        private const val MAX_CONTEXT = 16
    }
}
