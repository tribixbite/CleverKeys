package tribixbite.cleverkeys.ml.gesture

import com.google.common.truth.Truth.assertThat
import org.json.JSONObject
import org.junit.Test

/**
 * The recorded-session model of the Swipe Debug screen (docs/specs/swipe-playground.md
 * § Recorded sessions): F2 §D.4 prompt generation from a layout and from the fallback lists,
 * seed-determined shuffling, the cursor with skip and undo, the match rule and the per-block
 * summary arithmetic. Pure JVM (org.json only).
 */
class GestureSessionTest {

    private fun key(label: String, n: String? = null, ne: String? = null, subkeys: Boolean = n != null || ne != null) =
        LayoutDescription.LayoutKey(label, n, ne, subkeys)

    /** A QWERTY-shaped layout: digits north-east on the top row, symbols north below. */
    private val qwerty = LayoutDescription(
        "latn_qwerty_test",
        listOf(
            "qwertyuiop".mapIndexed { i, c -> key(c.toString(), n = "${(i + 1) % 10}", ne = "!@#$%^&*()"[i].toString()) },
            "asdfghjkl".mapIndexed { i, c -> key(c.toString(), n = "-+=_/:;'\""[i].toString(), ne = if (i == 8) "~" else null) },
            "zxcvbnm".mapIndexed { i, c -> key(c.toString(), n = if (i % 2 == 0) "<>[]"[i / 2].toString() else null, ne = if (c == 'm') "?" else null) },
        )
    )

    private fun gesture(outcome: GestureOutcome?, distDp: Double, emitted: String? = null) =
        RecordedGesture(JSONObject().put("probe", true), outcome, emitted, distDp)

    // ── prompt generation ──────────────────────────────────────────────────────────────────

    @Test
    fun fallbackBuildsThePlansBlocksInOrderWithTheirCounts() {
        val built = CollisionPrompts.build(layout = null, seed = 7L)

        assertThat(built.source).isEqualTo(PromptSource.FALLBACK)
        val byBlock = built.prompts.groupingBy { it.block }.eachCount()
        assertThat(byBlock[PromptBlock.N]).isEqualTo(12 * CollisionPrompts.SUBKEY_REPS)
        assertThat(byBlock[PromptBlock.NE]).isEqualTo(4 * CollisionPrompts.SUBKEY_REPS)
        assertThat(byBlock[PromptBlock.W]).isEqualTo(8 * CollisionPrompts.WORD_REPS)
        assertThat(byBlock[PromptBlock.T]).isEqualTo(CollisionPrompts.TAP_COUNT)
        assertThat(byBlock[PromptBlock.H]).isEqualTo(CollisionPrompts.HOLD_COUNT)
        // Blocks are contiguous, in D.4 order, and indices are positions.
        assertThat(built.prompts.map { it.block }.distinct())
            .containsExactly(PromptBlock.N, PromptBlock.NE, PromptBlock.W, PromptBlock.T, PromptBlock.H).inOrder()
        assertThat(built.prompts.map { it.index }).isEqualTo(built.prompts.indices.toList())
        assertThat(built.prompts.filter { it.block == PromptBlock.N }.all { it.keyLabel == null && it.direction == "n" }).isTrue()
        assertThat(built.prompts.filter { it.block == PromptBlock.N }.map { it.target }.toSet())
            .isEqualTo(CollisionPrompts.FALLBACK_NORTH.toSet())
    }

    @Test
    fun layoutPromptsUseTheLayoutsOwnSubkeysSpreadAlongEachRow() {
        val built = CollisionPrompts.build(qwerty, seed = 1L)
        assertThat(built.source).isEqualTo(PromptSource.LAYOUT)

        val north = built.prompts.filter { it.block == PromptBlock.N }
        // 4 per row on 3 rows; the bottom row has only 4 keys with a north subkey (z c b m).
        val northKeys = north.map { it.keyLabel!! to it.target }.toSet()
        assertThat(northKeys).containsExactly(
            "q" to "1", "r" to "4", "u" to "7", "p" to "0",   // spread over 10 keys: 0, 3, 6, 9
            "a" to "-", "f" to "_", "h" to ":", "l" to "\"",  // spread over 9: 0, 3, 5, 8
            "z" to "<", "c" to ">", "b" to "[", "m" to "]",
        )
        assertThat(north).hasSize(12 * CollisionPrompts.SUBKEY_REPS)
        assertThat(north.all { it.direction == "n" && it.expected == Expectation.SUBKEY }).isTrue()

        val ne = built.prompts.filter { it.block == PromptBlock.NE }.map { it.keyLabel!! to it.target }.toSet()
        // 4 from the top row, then up to 3 from the rows below (only l and m have one).
        assertThat(ne).containsExactly("q" to "!", "r" to "$", "u" to "&", "p" to ")", "l" to "~", "m" to "?")

        val holds = built.prompts.filter { it.block == PromptBlock.H }
        assertThat(holds).hasSize(CollisionPrompts.HOLD_COUNT)
        assertThat(holds.all { it.expected == Expectation.POPOVER && it.keyLabel == it.target }).isTrue()
    }

    @Test
    fun wordsAndTapsKeepOnlyWhatTheLayoutCanType() {
        val noY = LayoutDescription(null, qwerty.rows.map { row -> row.filter { it.label != "y" } })
        val built = CollisionPrompts.build(noY, seed = 3L)

        assertThat(built.prompts.filter { it.block == PromptBlock.W }.map { it.target }.toSet())
            .containsExactlyElementsIn(CollisionPrompts.WORDS - "by")
        val taps = built.prompts.filter { it.block == PromptBlock.T }
        assertThat(taps.map { it.target }).doesNotContain("y")
        assertThat(taps).hasSize(CollisionPrompts.TAP_COUNT)
    }

    @Test
    fun tapsKeepSentenceOrderWithTheirWord() {
        val taps = CollisionPrompts.build(null, seed = 99L).prompts.filter { it.block == PromptBlock.T }
        val expected = CollisionPrompts.TAP_SENTENCE.replace(" ", "").take(CollisionPrompts.TAP_COUNT)
        assertThat(taps.joinToString("") { it.target }).isEqualTo(expected)
        assertThat(taps.first().context).isEqualTo("the")
        assertThat(taps[3].context).isEqualTo("quick")
    }

    @Test
    fun theSeedDeterminesTheOrder() {
        val a = CollisionPrompts.build(qwerty, seed = 42L).prompts
        val b = CollisionPrompts.build(qwerty, seed = 42L).prompts
        val c = CollisionPrompts.build(qwerty, seed = 43L).prompts

        assertThat(a).isEqualTo(b)
        assertThat(a).isNotEqualTo(c)
        // A different seed reorders within blocks; it never changes what is asked.
        assertThat(a.map { it.copy(index = 0) }.groupBy { it.block }.mapValues { it.value.sortedBy(SessionPrompt::toString) })
            .isEqualTo(c.map { it.copy(index = 0) }.groupBy { it.block }.mapValues { it.value.sortedBy(SessionPrompt::toString) })
    }

    @Test
    fun spreadTakesTheEndsAndEvenlySpacedMiddles() {
        assertThat(CollisionPrompts.spread((0..9).toList(), 4)).containsExactly(0, 3, 6, 9).inOrder()
        assertThat(CollisionPrompts.spread((0..2).toList(), 4)).containsExactly(0, 1, 2).inOrder()
        assertThat(CollisionPrompts.spread((0..8).toList(), 1)).containsExactly(4)
        assertThat(CollisionPrompts.spread(emptyList<Int>(), 3)).isEmpty()
    }

    @Test
    fun freePlayHasNoPrompts() {
        assertThat(SessionActivity.FREE_PLAY.recordsSession).isFalse()
        assertThat(SessionActivity.FREE_PLAY.buildPrompts(qwerty, 1L).prompts).isEmpty()
        assertThat(SessionActivity.SHORT_LONG_COLLISIONS.recordsSession).isTrue()
    }

    // ── progress, skip, undo ──────────────────────────────────────────────────────────────

    private fun session(prompts: List<SessionPrompt>) =
        GestureSession(SessionActivity.SHORT_LONG_COLLISIONS, prompts, 5L, PromptSource.LAYOUT, "x", 1_000L)

    private val three = listOf(
        SessionPrompt(0, PromptBlock.N, Expectation.SUBKEY, "5", "g", "n"),
        SessionPrompt(1, PromptBlock.W, Expectation.WORD, "see"),
        SessionPrompt(2, PromptBlock.T, Expectation.TAP, "e", "e", context = "the"),
    )

    @Test
    fun recordSkipAndUndoMoveTheCursorAndFinish() {
        val s = session(three)
        assertThat(s.current).isEqualTo(three[0])

        s.record(gesture(GestureOutcome.SHORT_SWIPE, 20.0, "5"), "5", null, emptyList(), 2_000L)
        assertThat(s.cursor).isEqualTo(1)
        assertThat(s.skip(2_100L)).isTrue()
        assertThat(s.resultAt(1)).isInstanceOf(PromptResult.Skipped::class.java)

        // Undo takes back the skip; the prompt is asked again.
        assertThat(s.undo()).isTrue()
        assertThat(s.current).isEqualTo(three[1])
        assertThat(s.resultAt(1)).isNull()

        s.record(gesture(GestureOutcome.WORD_SWIPE, 40.0), "see ", "see", emptyList(), 3_000L)
        s.record(gesture(GestureOutcome.TAP, 2.0, "e"), "e", null, emptyList(), 4_000L)
        assertThat(s.status).isEqualTo(SessionStatus.COMPLETED)
        assertThat(s.finishedAtMs).isEqualTo(4_000L)
        assertThat(s.current).isNull()
        assertThat(s.record(gesture(GestureOutcome.TAP, 1.0), "x", null, emptyList(), 5_000L)).isNull()
        assertThat(s.skip(5_000L)).isFalse()

        // Undo after the last prompt reopens the session.
        assertThat(s.undo()).isTrue()
        assertThat(s.status).isEqualTo(SessionStatus.IN_PROGRESS)
        assertThat(s.finishedAtMs).isNull()
        assertThat(s.current).isEqualTo(three[2])
    }

    @Test
    fun undoAtTheStartAndAfterAbandonDoesNothing() {
        val s = session(three)
        assertThat(s.undo()).isFalse()
        s.record(gesture(GestureOutcome.TAP, 1.0), "g", null, emptyList(), 2_000L)
        s.abandon(2_500L)
        assertThat(s.status).isEqualTo(SessionStatus.ABANDONED)
        assertThat(s.finishedAtMs).isEqualTo(2_500L)
        assertThat(s.undo()).isFalse()
        assertThat(s.record(gesture(GestureOutcome.TAP, 1.0), "e", null, emptyList(), 3_000L)).isNull()
    }

    /**
     * Change audit 2026-12-18 (nit): a layout that yields no prompt left the session IN_PROGRESS
     * with no current prompt, so the screen showed a panel whose only way out was Abandon.
     */
    @Test
    fun aSessionWithNoPromptsIsCompleteAtOnce() {
        val s = session(emptyList())
        assertThat(s.status).isEqualTo(SessionStatus.COMPLETED)
        assertThat(s.isFinished).isTrue()
        assertThat(s.finishedAtMs).isEqualTo(1_000L)
        assertThat(s.current).isNull()
        assertThat(s.skip(2_000L)).isFalse()
        assertThat(s.undo()).isFalse()
        assertThat(s.record(gesture(GestureOutcome.TAP, 1.0), "g", null, emptyList(), 2_000L)).isNull()
        assertThat(s.summary()).isEmpty()
    }

    // ── matching ──────────────────────────────────────────────────────────────────────────

    @Test
    fun aMatchNeedsTheAskedClassificationAndTheAskedText() {
        val s = session(three)
        // The north flick on g came out as a word "go": wrong class, wrong text.
        val r0 = s.record(gesture(GestureOutcome.WORD_SWIPE, 60.0), "go ", "go", emptyList(), 1L)!!
        assertThat(r0.outcomeMatched).isFalse()
        assertThat(r0.matched).isFalse()
        assertThat(r0.committed).isEqualTo("go")
        // "see" typed as See (an unintended Shift) still matches; trailing space trimmed.
        val r1 = s.record(gesture(GestureOutcome.WORD_SWIPE, 50.0), "See ", "See", emptyList(), 2L)!!
        assertThat(r1.matched).isTrue()
        // A tap that typed the right letter but was read as a short swipe is not a match.
        val r2 = s.record(gesture(GestureOutcome.SHORT_SWIPE, 25.0), "e", null, emptyList(), 3L)!!
        assertThat(r2.outcomeMatched).isFalse()
        assertThat(r2.matched).isFalse()
    }

    @Test
    fun subkeysCompareExactlyAndHoldsMatchOnThePopoverAlone() {
        val subkey = SessionPrompt(0, PromptBlock.N, Expectation.SUBKEY, "q", "a", "n")
        assertThat(GestureSession.matches(subkey, true, "Q")).isFalse()
        assertThat(GestureSession.matches(subkey, true, "q")).isTrue()
        val hold = SessionPrompt(0, PromptBlock.H, Expectation.POPOVER, "k", "k")
        assertThat(GestureSession.matches(hold, true, "")).isTrue()
        assertThat(GestureSession.matches(hold, false, "k")).isFalse()
        assertThat(Expectation.SUBKEY.acceptsOutcome(GestureOutcome.CUSTOM_SHORT_SWIPE)).isTrue()
        assertThat(Expectation.POPOVER.acceptsOutcome(GestureOutcome.TAP)).isFalse()
    }

    // ── summary ───────────────────────────────────────────────────────────────────────────

    @Test
    fun summaryCountsPerBlockWithMatchedShareOfRecordedAndTheMedianDistance() {
        val prompts = List(4) { SessionPrompt(it, PromptBlock.N, Expectation.SUBKEY, "5", "g", "n") } +
            List(2) { SessionPrompt(4 + it, PromptBlock.W, Expectation.WORD, "by") }
        val s = session(prompts)
        s.record(gesture(GestureOutcome.SHORT_SWIPE, 30.0), "5", null, emptyList(), 1L)
        s.record(gesture(GestureOutcome.SHORT_SWIPE, 10.0), "5", null, emptyList(), 2L)
        s.skip(3L)
        s.record(gesture(GestureOutcome.WORD_SWIPE, 20.0), "by", "by", emptyList(), 4L)
        // Block W: nothing recorded yet for one prompt, the other skipped.
        s.skip(5L)

        val summary = s.summary()
        assertThat(summary.map { it.block }).containsExactly(PromptBlock.N, PromptBlock.W).inOrder()
        val n = summary[0]
        assertThat(n.prompts).isEqualTo(4)
        assertThat(n.recorded).isEqualTo(3)
        assertThat(n.skipped).isEqualTo(1)
        assertThat(n.matched).isEqualTo(2)
        assertThat(n.matchedPercent).isWithin(1e-9).of(200.0 / 3)
        assertThat(n.medianDistDp).isEqualTo(20.0)
        val w = summary[1]
        assertThat(w.recorded).isEqualTo(0)
        assertThat(w.skipped).isEqualTo(1)
        assertThat(w.matchedPercent.isNaN()).isTrue()
        assertThat(w.medianDistDp.isNaN()).isTrue()
    }

    @Test
    fun medianOfEvenAndOddCounts() {
        assertThat(GestureSession.median(listOf(4.0, 1.0, 3.0))).isEqualTo(3.0)
        assertThat(GestureSession.median(listOf(4.0, 1.0, 3.0, 2.0))).isEqualTo(2.5)
        assertThat(GestureSession.median(emptyList()).isNaN()).isTrue()
    }

    @Test
    fun recordedGestureParsesThePayloadAndToleratesGaps() {
        val payload = JSONObject()
            .put("classification", JSONObject().put("outcome", "short_swipe").put("emitted", "5"))
            .put("release", JSONObject().put("dist_dp", 31.5))
        val g = RecordedGesture.parse(payload)
        assertThat(g.outcome).isEqualTo(GestureOutcome.SHORT_SWIPE)
        assertThat(g.emitted).isEqualTo("5")
        assertThat(g.distDp).isEqualTo(31.5)

        val empty = RecordedGesture.parse(JSONObject())
        assertThat(empty.outcome).isNull()
        assertThat(empty.emitted).isNull()
        assertThat(empty.distDp.isNaN()).isTrue()
    }

    /** M-18: an export runs off the main thread while the session goes on; it writes a copy. */
    @Test
    fun snapshotIsolatesExportFromSubsequentMutations() {
        val prompts = CollisionPrompts.build(layout = null, seed = 7L).prompts.take(3)
        val live = GestureSession(SessionActivity.SHORT_LONG_COLLISIONS, prompts, 7L, PromptSource.FALLBACK, null, 100L)
        live.skip(110L)

        val copy = live.snapshot()
        live.skip(120L)
        live.abandon(130L)

        assertThat(copy.cursor).isEqualTo(1)
        assertThat(copy.status).isEqualTo(SessionStatus.IN_PROGRESS)
        assertThat(copy.finishedAtMs).isNull()
        assertThat(copy.resultAt(0)).isEqualTo(live.resultAt(0))
        assertThat(copy.resultAt(1)).isNull()
        assertThat(copy.prompts).isEqualTo(live.prompts)
        // And the other way round.
        val finished = live.snapshot()
        assertThat(finished.status).isEqualTo(SessionStatus.ABANDONED)
        assertThat(finished.finishedAtMs).isEqualTo(130L)
        copy.undo()
        assertThat(live.resultAt(0)).isNotNull()
    }
}
