package tribixbite.cleverkeys.stt

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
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

    // ---- scripts written without spaces: a unit is a character (SpeechUnits) -------------------

    @Test
    fun textWithoutSpacesCommitsCharacterByCharacterAndLosesNothing() {
        val s = HypothesisStabilizer()
        assertThat(s.update("うちの中学は", isFinal = false).stableWordCount).isEqualTo(0)
        // The second pass agrees on the six characters it shares with the first.
        val p = s.update("うちの中学は弁当", isFinal = false)
        assertThat(p.stableWords.joinToString("")).isEqualTo("うちの中学は")
        assertThat(p.text).isEqualTo("うちの中学は弁当")
        // A hesitation (two equal passes) commits the rest, and what is said next still arrives.
        assertThat(s.update("うちの中学は弁当", isFinal = false).stableWordCount).isEqualTo(8)
        assertThat(s.update("うちの中学は弁当を買う", isFinal = false).text).isEqualTo("うちの中学は弁当を買う")
        val f = s.update("うちの中学は弁当を買う。", isFinal = true)
        assertThat(f.text).isEqualTo("うちの中学は弁当を買う。")
        assertThat(f.stableWordCount).isEqualTo(f.words.size)
    }

    /** Commit [committed] (two equal passes), then end the segment with [final]. */
    private fun commitThenFinal(committed: String, final: String): String {
        val s = HypothesisStabilizer()
        s.update(committed, isFinal = false)
        val p = s.update(committed, isFinal = false)
        assertThat(p.stableWordCount).isEqualTo(p.words.size)
        val f = s.update(final, isFinal = true)
        assertThat(f.stableWordCount).isEqualTo(f.words.size)
        return f.text
    }

    @Test
    fun aWordInsertedBeforeTheBoundaryOfTextWithoutSpacesRepeatsNothing() {
        // Two and three characters, far from the boundary and close to it.
        assertThat(commitThenFinal("昨日は大学で友達に", "昨日は市立大学で友達に会った。")).isEqualTo("昨日は大学で友達に会った。")
        assertThat(commitThenFinal("昨日は大学で友達に", "昨日は大学で新しい友達に会った。")).isEqualTo("昨日は大学で友達に会った。")
        assertThat(commitThenFinal("昨日は大学で友達", "昨日は大学で新しい友達に会った。")).isEqualTo("昨日は大学で友達に会った。")
        // Thai: the inserted word is four units (a vowel sign or tone mark is none).
        assertThat(commitThenFinal("เขาไปโรงเรียน", "เขาเคยไปโรงเรียนแล้ว")).isEqualTo("เขาไปโรงเรียนแล้ว")
    }

    @Test
    fun aWordDroppedBeforeTheBoundaryOfTextWithoutSpacesLosesNothing() {
        assertThat(commitThenFinal("昨日は市立大学で友達に", "昨日は大学で友達に会った。")).isEqualTo("昨日は市立大学で友達に会った。")
        assertThat(commitThenFinal("昨日は大学で新しい友達に", "昨日は大学で友達に会った。")).isEqualTo("昨日は大学で新しい友達に会った。")
        assertThat(commitThenFinal("昨日は大学で新しい友達", "昨日は大学で友達に会った。")).isEqualTo("昨日は大学で新しい友達に会った。")
    }

    /** A passage said twice: its own characters recur, and the copy nearest the boundary counts. */
    @Test
    fun aRepeatedPhraseWithoutSpacesIsKept() {
        assertThat(commitThenFinal("はい、はい", "はい、はい、はい。")).isEqualTo("はい、はい、はい。")
        assertThat(commitThenFinal("弁当を買う。", "弁当を買う。弁当を買う。")).isEqualTo("弁当を買う。弁当を買う。")
    }

    /**
     * A mark is a unit of its own here and passes disagree about marks most of all: one that was
     * committed and then revised must neither pull the boundary to another mark nor shift it.
     */
    @Test
    fun aRevisedMarkAtTheBoundaryOfTextWithoutSpacesLosesNoWords() {
        assertThat(commitThenFinal("昨日は。", "昨日は大学、行った。")).isEqualTo("昨日は。大学、行った。")
        assertThat(commitThenFinal("昨日は。", "昨日は、大学に行った。")).isEqualTo("昨日は。大学に行った。")
        assertThat(commitThenFinal("今日は、雨", "今日は雨が降る。")).isEqualTo("今日は、雨が降る。")
        assertThat(commitThenFinal("今日は雨", "今日は、雨が降る。")).isEqualTo("今日は雨が降る。")
        assertThat(commitThenFinal("「はい」", "「はい」。次")).isEqualTo("「はい」。次")
    }

    /** [commitThenFinal] for each `committed to final`, next to the text it has to give. */
    private fun assertFinals(vararg cases: Pair<Pair<String, String>, String>) {
        val actual = cases.associate { (passes, _) -> passes to commitThenFinal(passes.first, passes.second) }
        assertThat(actual).containsExactlyEntriesIn(cases.toMap())
    }

    /**
     * The boundary lies behind Latin words or numbers, but what a pass inserts before it is text
     * without spaces: it moves by characters, further than words ever move it.
     */
    @Test
    fun charactersInsertedBeforeABoundaryBetweenWordsRepeatNothing() {
        assertFinals(
            ("昨日は大学で iPhone 15" to "昨日は新しい市立大学で iPhone 15 を買った。") to "昨日は大学で iPhone 15 を買った。",
            ("เขาไปโรงเรียนปี 1963 2000" to "เขาเคยไปที่โรงเรียนปี 1963 2000 แล้ว") to "เขาไปโรงเรียนปี 1963 2000 แล้ว",
            // Nothing committed is a character: only the pass shows what shifted the boundary.
            ("NHK 15" to "今日の朝のNHK 15 を見た。") to "NHK 15 を見た。",
        )
    }

    @Test
    fun charactersDroppedBeforeABoundaryBetweenWordsLoseNothing() {
        assertFinals(
            ("昨日は新しい市立大学で iPhone 15" to "昨日は大学で iPhone 15 を買った。") to "昨日は新しい市立大学で iPhone 15 を買った。",
            ("เขาเคยไปที่โรงเรียนปี 1963 2000" to "เขาไปโรงเรียนปี 1963 2000 แล้ว") to "เขาเคยไปที่โรงเรียนปี 1963 2000 แล้ว",
        )
    }

    /** What opens a quotation or an amount belongs to the text after it: no revision of a 。. */
    @Test
    fun anOpeningMarkAfterTheBoundaryIsNotTakenForARevisedClosingOne() {
        assertFinals(
            ("今日は。" to "今日は「雨」だ。") to "今日は。「雨」だ。",
            ("今日は。" to "今日は、「雨」だ。") to "今日は。「雨」だ。",
            ("今日は。" to "今日は￥100だ。") to "今日は。￥100だ。",
            // Committed itself, it is not written twice, whatever stands before it now.
            ("今日は「" to "今日は「雨」だ。") to "今日は「雨」だ。",
            ("今日は「" to "今日は。「雨」だ。") to "今日は「雨」だ。",
            ("今日は。「" to "今日は「雨」だ。") to "今日は。「雨」だ。",
            ("「" to "「はい」") to "「はい」",
        )
    }

    /**
     * Each prefix is heard twice, so all of it is committed before the text goes on: every space
     * then stands at a commit boundary once, where only the unit after it knows about it.
     */
    @Test
    fun spacesInsideThaiAndLaoTextSurvive() {
        for (text in listOf("แจเนียล เลนเชิญผู้เชี่ยวชาญ", "ໃນປີ 1963 ນໍ້າຖ້ວມ", "iPhoneを買った Android も")) {
            val units = SpeechUnits.split(text)
            val s = HypothesisStabilizer()
            for (n in 1..units.size) {
                // Whole units: a prefix that ends inside one is a revision of it, not growth.
                val prefix = SpeechUnits.join(units.take(n))
                val grown = s.update(prefix, isFinal = false)
                assertThat(grown.text).isEqualTo(prefix)
                assertWithMessage(prefix).that(grown.stableWordCount).isEqualTo(n - 1)
                val settled = s.update(prefix, isFinal = false)
                assertThat(settled.text).isEqualTo(prefix)
                assertWithMessage(prefix).that(settled.stableWordCount).isEqualTo(n)
            }
            assertThat(s.update(text, isFinal = true).text).isEqualTo(text)
        }
    }

    /** The vowel sign or tone mark is the difference between two Thai or Lao units. */
    @Test
    fun aRevisedVowelSignIsARevisionNotAnAgreement() {
        val s = HypothesisStabilizer()
        s.update("ที", isFinal = false)
        assertThat(s.update("ทิ", isFinal = false).stableWordCount).isEqualTo(0)
        assertThat(HypothesisStabilizer.normalise("น้")).isNotEqualTo(HypothesisStabilizer.normalise("นี"))
        // Han outside the basic plane are letters too, and two of them are not equal.
        assertThat(HypothesisStabilizer.normalise("𠮷")).isNotEqualTo(HypothesisStabilizer.normalise("𠀋"))
        assertThat(HypothesisStabilizer.normalise("。")).isEqualTo("")
    }

    /** A revised pass may put a Latin word right behind a committed one: they must stay two units. */
    @Test
    fun theStableCountStaysTrueWhenARevisionWouldFuseTwoLatinWords() {
        val s = HypothesisStabilizer()
        s.update("A", isFinal = false)
        assertThat(s.update("A", isFinal = false).stableWords).containsExactly("A")
        val f = s.update("あB", isFinal = true)
        assertThat(f.words).containsExactly("A", "B").inOrder()
        assertThat(f.stableWordCount).isEqualTo(2)
    }

    @Test
    fun normaliseStripsOnlyTheOutside() {
        assertThat(HypothesisStabilizer.normalise("Don't,")).isEqualTo("don't")
        assertThat(HypothesisStabilizer.normalise("\"E-mail\"")).isEqualTo("e-mail")
        assertThat(HypothesisStabilizer.normalise("...")).isEqualTo("")
    }
}
