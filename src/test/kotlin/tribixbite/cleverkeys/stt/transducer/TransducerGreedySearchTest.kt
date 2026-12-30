package tribixbite.cleverkeys.stt.transducer

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

/** [TransducerGreedySearch] with scripted networks (pure). */
class TransducerGreedySearchTest {

    private val vocab = 6

    /** Logits whose maximum is at [best]. */
    private fun peak(best: Int): FloatArray = FloatArray(vocab) { if (it == best) 5f else -1f }

    /** A decoder whose output is its history, so a joiner can see what the search fed it. */
    private val echo = TransducerGreedySearch.Predictor { h -> FloatArray(h.size) { h[it].toFloat() } }

    @Test
    fun blanksAreSkippedAndOneTokenIsTakenPerFrame() {
        val script = intArrayOf(0, 3, 3, 0, 4, 0)
        val search = TransducerGreedySearch(contextSize = 3, vocabSize = vocab)
        val out = search.decode(script.size, echo, { t, _ -> peak(script[t]) })
        assertThat(out).isEqualTo(intArrayOf(3, 3, 4))
    }

    @Test
    fun theHistoryStartsBlankAndSlidesOnlyOnAnEmission() {
        val script = intArrayOf(2, 0, 5, 1, 0)
        val histories = ArrayList<List<Long>>()
        val joinedWith = ArrayList<List<Float>>()
        val predictor = TransducerGreedySearch.Predictor { h -> histories += h.toList(); echo.predict(h) }
        val out = TransducerGreedySearch(3, vocab).decode(script.size, predictor, { t, d -> joinedWith += d.toList(); peak(script[t]) })
        assertThat(out).isEqualTo(intArrayOf(2, 5, 1))
        // One decoder run to start and one per emitted token; none for the blank frames.
        assertThat(histories).containsExactly(
            listOf(-1L, -1L, 0L), listOf(-1L, 0L, 2L), listOf(0L, 2L, 5L), listOf(2L, 5L, 1L),
        ).inOrder()
        // Each frame is joined with the decoder output for the tokens emitted BEFORE it.
        assertThat(joinedWith).containsExactly(
            listOf(-1f, -1f, 0f), listOf(-1f, 0f, 2f), listOf(-1f, 0f, 2f), listOf(0f, 2f, 5f), listOf(2f, 5f, 1f),
        ).inOrder()
    }

    @Test
    fun theUnknownTokenIsABlank() {
        val script = intArrayOf(3, 4, 3)
        val out = TransducerGreedySearch(2, vocab, unknownId = 4).decode(3, echo, { t, _ -> peak(script[t]) })
        assertThat(out).isEqualTo(intArrayOf(3, 3))
    }

    @Test
    fun logitsPastTheVocabularyAndTiesAndNaNsDoNotWin() {
        val search = TransducerGreedySearch(2, vocab)
        // A joiner with duration outputs after the tokens: the large value at index 6 is not a token.
        assertThat(search.decode(1, echo, { _, _ -> peak(2) + floatArrayOf(99f) })).isEqualTo(intArrayOf(2))
        // Equal maxima: the first wins, as std::max_element.
        assertThat(search.decode(1, echo, { _, _ -> floatArrayOf(-1f, 5f, 5f, -1f, -1f, -1f) })).isEqualTo(intArrayOf(1))
        // All NaN: nothing compares greater than index 0, so the frame is a blank.
        assertThat(search.decode(2, echo, { _, _ -> FloatArray(vocab) { Float.NaN } })).isEmpty()
    }

    @Test
    fun noFramesMeansNoNetworkRuns() {
        var runs = 0
        val out = TransducerGreedySearch(3, vocab).decode(0, { runs++; FloatArray(1) }, { _, _ -> runs++; peak(1) })
        assertThat(out).isEmpty()
        assertThat(runs).isEqualTo(0)
    }

    @Test
    fun cancellationStopsBeforeTheNextFrame() {
        var joins = 0
        var cancelled = false
        val out = TransducerGreedySearch(3, vocab).decode(10, echo, { _, _ -> if (++joins == 4) cancelled = true; peak(1) }) { cancelled }
        assertThat(out).isNull()
        assertThat(joins).isEqualTo(4)
    }

    @Test
    fun aShortJoinerOutputAndBadSettingsAreRefused() {
        val search = TransducerGreedySearch(3, vocab)
        assertThrows(IllegalStateException::class.java) { search.decode(1, echo, { _, _ -> FloatArray(vocab - 1) }) }
        assertThrows(IllegalArgumentException::class.java) { search.decode(-1, echo, { _, _ -> peak(1) }) }
        assertThrows(IllegalArgumentException::class.java) { TransducerGreedySearch(0, vocab) }
        assertThrows(IllegalArgumentException::class.java) { TransducerGreedySearch(3, 1) }
        assertThrows(IllegalArgumentException::class.java) { TransducerGreedySearch(3, vocab, unknownId = vocab) }
    }
}
