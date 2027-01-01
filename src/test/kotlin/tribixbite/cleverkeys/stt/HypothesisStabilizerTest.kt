package tribixbite.cleverkeys.stt

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** [HypothesisStabilizer]: the two-pass agreement rule and its "commits never change" guarantee. */
class HypothesisStabilizerTest {

    @Test
    fun aWordIsStableOnlyOnceTwoConsecutivePassesAgree() {
        val s = HypothesisStabilizer()
        val p1 = s.update("hello", isFinal = false)
        assertThat(p1.stableWordCount).isEqualTo(0)
        assertThat(p1.text).isEqualTo("hello")
        val p2 = s.update("hello world", isFinal = false)
        assertThat(p2.stableWords).containsExactly("hello")
        assertThat(p2.pendingWords).containsExactly("world")
        val p3 = s.update("hello world how", isFinal = false)
        assertThat(p3.stableWords).containsExactly("hello", "world").inOrder()
    }

    @Test
    fun agreementIgnoresCaseAndSurroundingPunctuationButKeepsTheNewerSurfaceForm() {
        val s = HypothesisStabilizer()
        s.update("Hello world", isFinal = false)
        val p = s.update("hello, world. And", isFinal = false)
        assertThat(p.stableWords).containsExactly("hello,", "world.").inOrder()
    }

    @Test
    fun aRevisedPendingWordIsNotCommitted() {
        val s = HypothesisStabilizer()
        s.update("I scream", isFinal = false)
        val p = s.update("ice cream", isFinal = false)
        assertThat(p.stableWordCount).isEqualTo(0)
        assertThat(p.text).isEqualTo("ice cream")
    }

    @Test
    fun committedWordsNeverChangeEvenIfALaterPassRevisesThem() {
        val s = HypothesisStabilizer()
        s.update("the cat sat", isFinal = false)
        s.update("the cat sat on", isFinal = false) // commits the cat sat
        val p = s.update("a cat sat on the mat", isFinal = false)
        assertThat(p.text).isEqualTo("the cat sat on the mat")
        // Agreement past the committed boundary: both passes say "on" after "… sat".
        assertThat(p.stableWords).containsExactly("the", "cat", "sat", "on").inOrder()
    }

    /**
     * Saga 2026-10-29: "…but it spit us unusual after all. all." — a pass after the speech ended
     * inserted a word BEFORE the committed boundary, and the tail was taken by position, so the
     * last committed word came back as a new one. The tail must follow the committed words.
     */
    @Test
    fun aWordInsertedBeforeTheBoundaryDoesNotRepeatACommittedWord() {
        val s = HypothesisStabilizer()
        s.update("but it spit us unusual after all.", isFinal = false)
        s.update("but it spit us unusual after all.", isFinal = false) // all 7 committed
        val p = s.update("but it spit out us unusual after all.", isFinal = false)
        assertThat(p.text).isEqualTo("but it spit us unusual after all.")
        assertThat(p.pendingWords).isEmpty()
        val f = s.update("but it spit out us unusual after all.", isFinal = true)
        assertThat(f.text).isEqualTo("but it spit us unusual after all.")
    }

    @Test
    fun aWordDroppedBeforeTheBoundaryDoesNotLoseTheNextWord() {
        val s = HypothesisStabilizer()
        s.update("the cat sat on", isFinal = false)
        s.update("the cat sat on", isFinal = false) // "the cat sat on" committed
        val f = s.update("the cat on the mat", isFinal = true)
        assertThat(f.text).isEqualTo("the cat sat on the mat")
    }

    @Test
    fun theFinalPassMakesEveryWordStable() {
        val s = HypothesisStabilizer()
        s.update("good morning", isFinal = false)
        val f = s.update("good morning everyone.", isFinal = true)
        assertThat(f.isFinal).isTrue()
        assertThat(f.stableWordCount).isEqualTo(3)
        assertThat(f.text).isEqualTo("good morning everyone.")
    }

    @Test
    fun stableCountIsMonotone() {
        val s = HypothesisStabilizer()
        val passes = listOf("one", "one two", "one two three", "one", "one two three four")
        var last = 0
        for (p in passes) {
            val h = s.update(p, isFinal = false)
            assertThat(h.stableWordCount).isAtLeast(last)
            last = h.stableWordCount
        }
    }

    /**
     * A KNOWN LIMIT, not a wish: why `scripts/build_voice_pack.py` builds no Japanese, Chinese,
     * Thai or Lao pack. A word is what stands between spaces, so in such a script the whole
     * segment is one word.
     * TODO: split these scripts into units before they get a pack, then turn this test round.
     */
    @Test
    fun textWithoutSpacesIsOneWordAndWhatFollowsItsCommitIsLost() {
        val s = HypothesisStabilizer()
        // While the speaker talks each pass is another "word": nothing is ever committed.
        assertThat(s.update("うちの中学は", isFinal = false).stableWordCount).isEqualTo(0)
        assertThat(s.update("うちの中学は弁当", isFinal = false).stableWordCount).isEqualTo(0)
        // Two passes without new text (a hesitation) commit all of it as one word…
        assertThat(s.update("うちの中学は弁当", isFinal = false).stableWordCount).isEqualTo(1)
        // …and the rest of the segment counts as a revision of that word: dropped, final included.
        assertThat(s.update("うちの中学は弁当を買う", isFinal = false).text).isEqualTo("うちの中学は弁当")
        assertThat(s.update("うちの中学は弁当を買う。", isFinal = true).text).isEqualTo("うちの中学は弁当")
    }

    @Test
    fun normaliseStripsOnlyTheOutside() {
        assertThat(HypothesisStabilizer.normalise("Don't,")).isEqualTo("don't")
        assertThat(HypothesisStabilizer.normalise("\"E-mail\"")).isEqualTo("e-mail")
        assertThat(HypothesisStabilizer.normalise("...")).isEqualTo("")
    }
}
