package tribixbite.cleverkeys.stt.transducer

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * [TinyAsrGreedySearch] with scripted networks (pure). The scripts are per joiner CALL, not per
 * frame: one frame can be asked several times.
 */
class TinyAsrGreedySearchTest {

    private val vocab = 6
    private val durations = 5

    /** RNN-T logits whose maximum is at [token]. */
    private fun rnnt(token: Int): FloatArray = FloatArray(vocab) { if (it == token) 5f else -1f }

    /** TDT logits: the best token is [token], the best duration [duration]. */
    private fun tdt(token: Int, duration: Int): FloatArray =
        rnnt(token) + FloatArray(durations) { if (it == duration) 3f else 0f }

    private val stateless = TinyAsrGreedySearch.Predictor { h, state ->
        assertThat(state).isNull()
        TinyAsrGreedySearch.Prediction(FloatArray(h.size) { h[it].toFloat() }, null)
    }

    /** Runs [script] (one entry a joiner call) and returns the tokens and the frame of each call. */
    private fun run(search: TinyAsrGreedySearch, frames: Int, script: List<FloatArray>): Pair<List<Int>, List<Int>> {
        val visited = ArrayList<Int>()
        val out = search.decode(frames, null, stateless, { t, _ -> script[visited.size].also { visited += t } })
        return out!!.toList() to visited
    }

    @Test
    fun withoutDurationsATokenStaysOnItsFrameAndABlankAdvancesOne() {
        val (tokens, visited) = run(TinyAsrGreedySearch(2, vocab, 0), 3, listOf(3, 4, 0, 0, 5, 0).map(::rnnt))
        assertThat(tokens).containsExactly(3, 4, 5).inOrder()
        assertThat(visited).containsExactly(0, 0, 0, 1, 2, 2).inOrder()
    }

    @Test
    fun withDurationsATokenAdvancesByItsDurationAndABlankByAtLeastOne() {
        val script = listOf(
            tdt(3, 2), // frame 0 → 2
            tdt(4, 0), // stays on 2
            tdt(0, 3), // blank: 1 + argmax(durations[1:]) = 3, → 5
            tdt(0, 0), // blank with duration 0 best: the first of the rest, 1, → 6
            tdt(5, 4), // past the end
        )
        val (tokens, visited) = run(TinyAsrGreedySearch(2, vocab, durations), 7, script)
        assertThat(tokens).containsExactly(3, 4, 5).inOrder()
        assertThat(visited).containsExactly(0, 2, 2, 5, 6).inOrder()
    }

    @Test
    fun theHistoryStartsAllBlankAndSlidesOnlyOnAnEmission() {
        val histories = ArrayList<List<Long>>()
        val joinedWith = ArrayList<List<Float>>()
        val predictor = TinyAsrGreedySearch.Predictor { h, state -> histories += h.toList(); stateless.predict(h, state) }
        val script = listOf(2, 0, 5, 1, 0)
        TinyAsrGreedySearch(3, vocab, 0).decode(2, null, predictor, { _, d -> rnnt(script[joinedWith.size]).also { joinedWith += d.toList() } })
        // All blanks, not the [-1, -1, 0] of TransducerGreedySearch.
        assertThat(histories).containsExactly(listOf(0L, 0L, 0L), listOf(0L, 0L, 2L), listOf(0L, 2L, 5L), listOf(2L, 5L, 1L)).inOrder()
        assertThat(joinedWith).containsExactly(
            listOf(0f, 0f, 0f), listOf(0f, 0f, 2f), listOf(0f, 0f, 2f), listOf(0f, 2f, 5f), listOf(2f, 5f, 1f),
        ).inOrder()
    }

    @Test
    fun aRunThatDoesNotAdvanceIsCutAtThreeForRnntAndFiveForTdt() {
        // Graphs that emit for ever without advancing: bounded, and the count restarts each frame.
        fun visits(search: TinyAsrGreedySearch, logits: FloatArray): List<Int> {
            val visited = ArrayList<Int>()
            val out = search.decode(3, null, stateless, { t, _ -> visited += t; logits })
            assertThat(out!!.toList()).isEqualTo(List(visited.size) { 1 })
            return visited
        }
        assertThat(visits(TinyAsrGreedySearch(2, vocab, 0), rnnt(1))).isEqualTo(List(9) { it / 3 })
        assertThat(visits(TinyAsrGreedySearch(2, vocab, durations), tdt(1, 0))).isEqualTo(List(15) { it / 5 })
    }

    @Test
    fun anAdvanceInBetweenRestartsTheRun() {
        // Two stays, an advance, then four stays: neither run reaches five.
        val script = listOf(tdt(1, 0), tdt(1, 0), tdt(1, 1), tdt(1, 0), tdt(1, 0), tdt(1, 0), tdt(1, 0), tdt(0, 1))
        val (tokens, visited) = run(TinyAsrGreedySearch(2, vocab, durations), 2, script)
        assertThat(tokens).hasSize(7)
        assertThat(visited).containsExactly(0, 0, 0, 1, 1, 1, 1, 1).inOrder()
    }

    @Test
    fun aRecurrentDecoderGetsItsOwnStateBackOnlyAfterAnEmission() {
        val states = ArrayList<List<Float>>()
        val predictor = TinyAsrGreedySearch.Predictor { _, state ->
            states += state!!.toList()
            TinyAsrGreedySearch.Prediction(floatArrayOf(0f), FloatArray(2) { state[it] + 1f })
        }
        val script = listOf(tdt(3, 1), tdt(0, 1), tdt(4, 1))
        var calls = 0
        val out = TinyAsrGreedySearch(2, vocab, durations).decode(3, FloatArray(2), predictor, { _, _ -> script[calls++] })
        assertThat(out).isEqualTo(intArrayOf(3, 4))
        assertThat(states).containsExactly(listOf(0f, 0f), listOf(1f, 1f), listOf(2f, 2f)).inOrder()
    }

    @Test
    fun tiesTakeTheFirstAndNaNsEndTheSearch() {
        val search = TinyAsrGreedySearch(2, vocab, 0)
        val (tokens, _) = run(search, 1, listOf(floatArrayOf(-1f, 5f, 5f, -1f, -1f, -1f), rnnt(0)))
        assertThat(tokens).containsExactly(1)
        assertThat(search.decode(2, null, stateless, { _, _ -> FloatArray(vocab) { Float.NaN } })).isEmpty()
        // NaN for the blank only: nothing compares greater, so it is a blank although 3 is high.
        assertThat(search.decode(2, null, stateless, { _, _ -> rnnt(3).also { it[0] = Float.NaN } })).isEmpty()
        // NaN for another token: passed over, before the maximum and after it.
        for (nan in listOf(1, 5)) {
            val (found, _) = run(search, 1, listOf(rnnt(3).also { it[nan] = Float.NaN }, rnnt(0)))
            assertThat(found).containsExactly(3)
        }
        // The durations follow the same rule: NaN for duration 0 keeps it, NaN for 4 is passed over.
        val tdt = TinyAsrGreedySearch(2, vocab, durations)
        val (_, stays) = run(tdt, 2, listOf(tdt(3, 2).also { it[vocab] = Float.NaN }, tdt(0, 1), tdt(0, 1)))
        assertThat(stays).containsExactly(0, 0, 1).inOrder()
        val (_, moves) = run(tdt, 2, listOf(tdt(3, 1).also { it[vocab + 4] = Float.NaN }, tdt(0, 1)))
        assertThat(moves).containsExactly(0, 1).inOrder()
    }

    @Test
    fun noFramesMeansNoNetworkRuns() {
        var runs = 0
        val out = TinyAsrGreedySearch(2, vocab, 0)
            .decode(0, null, { h, s -> runs++; stateless.predict(h, s) }, { _, _ -> runs++; rnnt(1) })
        assertThat(out).isEmpty()
        assertThat(runs).isEqualTo(0)
    }

    @Test
    fun cancellationStopsEvenWhileAFrameKeepsEmitting() {
        var joins = 0
        val out = TinyAsrGreedySearch(2, vocab, durations).decode(10, null, stateless, { _, _ -> joins++; tdt(1, 0) }) { joins == 2 }
        assertThat(out).isNull()
        assertThat(joins).isEqualTo(2)
    }

    @Test
    fun anotherNumberOfLogitsAndBadSettingsAreRefused() {
        val search = TinyAsrGreedySearch(2, vocab, durations)
        // Exactly vocabulary plus durations: without them, and with one more, the split is wrong.
        assertThrows(IllegalStateException::class.java) { search.decode(1, null, stateless, { _, _ -> rnnt(0) }) }
        assertThrows(IllegalStateException::class.java) { search.decode(1, null, stateless, { _, _ -> tdt(0, 0) + 0f }) }
        assertThrows(IllegalArgumentException::class.java) { search.decode(-1, null, stateless, { _, _ -> tdt(0, 0) }) }
        assertThrows(IllegalArgumentException::class.java) { TinyAsrGreedySearch(0, vocab, 0) }
        assertThrows(IllegalArgumentException::class.java) { TinyAsrGreedySearch(2, 1, 0) }
        // One duration (only "0 frames") would leave a blank nothing to choose from.
        for (n in listOf(-1, 1, 33)) assertThrows(IllegalArgumentException::class.java) { TinyAsrGreedySearch(2, vocab, n) }
    }
}
