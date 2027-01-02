package tribixbite.cleverkeys.stt

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import tribixbite.cleverkeys.stt.VoiceTextOp.ClearComposing
import tribixbite.cleverkeys.stt.VoiceTextOp.Commit
import tribixbite.cleverkeys.stt.VoiceTextOp.SetComposing

/**
 * [VoiceTextPlanner]: what each field kind receives. A small editor model applies the
 * operations the way `InputConnection` does (commit replaces the composing span), so the tests
 * assert the resulting field text as well as the operations.
 */
class VoiceTextPolicyTest {

    /** commitText / setComposingText semantics on a caret-at-end buffer. */
    private class FakeEditor(initial: String) {
        var committed = initial
        var composing = ""
        val text get() = committed + composing

        fun apply(ops: List<VoiceTextOp>) {
            for (op in ops) when (op) {
                is Commit -> { committed += op.text; composing = "" }
                is SetComposing -> composing = op.text
                ClearComposing -> composing = ""
                VoiceTextOp.FinishComposing -> { committed += composing; composing = "" }
            }
        }
    }

    private fun partial(text: String, stable: Int) = SpeechHypothesis(text, stable, isFinal = false)
    private fun final(text: String) = SpeechHypothesis(text, SpeechHypothesis.splitWords(text).size, isFinal = true)

    @Test
    fun textFieldsShowThePendingTailAsComposingAndCommitStableWords() {
        val ed = FakeEditor("")
        val p = VoiceTextPlanner(VoiceFieldKind.TEXT, textBefore = "")
        val ops1 = p.onHypothesis(partial("Hello", 0))
        assertThat(ops1).containsExactly(SetComposing("Hello"))
        ed.apply(ops1)
        val ops2 = p.onHypothesis(partial("Hello world", 1))
        assertThat(ops2).containsExactly(Commit("Hello"), SetComposing(" world")).inOrder()
        ed.apply(ops2)
        assertThat(ed.committed).isEqualTo("Hello")
        assertThat(ed.composing).isEqualTo(" world")
        ed.apply(p.onHypothesis(final("Hello world.")))
        assertThat(ed.text).isEqualTo("Hello world.")
        assertThat(ed.composing).isEmpty()
        assertThat(p.finished).isTrue()
    }

    @Test
    fun aLeadingSpaceSeparatesDictationFromTheWordBefore() {
        val ed = FakeEditor("I said")
        val p = VoiceTextPlanner(VoiceFieldKind.TEXT, textBefore = "I said")
        ed.apply(p.onHypothesis(final("Hello there")))
        assertThat(ed.text).isEqualTo("I said hello there")
        // After a space nothing is added; punctuation attaches.
        val ed2 = FakeEditor("I said ")
        ed2.apply(VoiceTextPlanner(VoiceFieldKind.TEXT, "I said ").onHypothesis(final("Hello")))
        assertThat(ed2.text).isEqualTo("I said hello")
        val ed3 = FakeEditor("wait")
        ed3.apply(VoiceTextPlanner(VoiceFieldKind.TEXT, "wait").onHypothesis(final(", what?")))
        assertThat(ed3.text).isEqualTo("wait, what?")
    }

    @Test
    fun sentenceCaseFollowsTheTextBefore() {
        fun run(before: String, said: String, match: Boolean = true): String {
            val ed = FakeEditor(before)
            ed.apply(VoiceTextPlanner(VoiceFieldKind.TEXT, before, matchSentenceCase = match).onHypothesis(final(said)))
            return ed.text
        }
        assertThat(run("", "hello there")).isEqualTo("Hello there")
        assertThat(run("Done. ", "next one")).isEqualTo("Done. Next one")
        assertThat(run("line\n", "new line")).isEqualTo("line\nNew line")
        assertThat(run("and then", "The dog ran")).isEqualTo("and then the dog ran")
        assertThat(run("and then", "A dog")).isEqualTo("and then a dog")
        assertWithMessageI(run("and then", "I left"), "and then I left")
        assertWithMessageI(run("and then", "I'm here"), "and then I'm here")
        assertThat(run("and then", "NASA called")).isEqualTo("and then NASA called")
        assertThat(run("and then", "iPhone")).isEqualTo("and then iPhone")
        assertThat(run("and then", "The dog", match = false)).isEqualTo("and then The dog")
    }

    private fun assertWithMessageI(actual: String, expected: String) = assertThat(actual).isEqualTo(expected)

    @Test
    fun trailingSpaceIsAddedAfterTheFinalTextWhenAutoSpaceIsOn() {
        val ed = FakeEditor("")
        ed.apply(VoiceTextPlanner(VoiceFieldKind.TEXT, "", trailingSpace = true).onHypothesis(final("Hi")))
        assertThat(ed.text).isEqualTo("Hi ")
        val empty = VoiceTextPlanner(VoiceFieldKind.TEXT, "", trailingSpace = true)
        assertThat(empty.onHypothesis(final(""))).isEmpty()
    }

    @Test
    fun cancelDropsTheComposingTailButKeepsCommittedWords() {
        val ed = FakeEditor("")
        val p = VoiceTextPlanner(VoiceFieldKind.TEXT, "")
        ed.apply(p.onHypothesis(partial("one two three", 2)))
        assertThat(ed.composing).isEqualTo(" three")
        ed.apply(p.onCancel())
        assertThat(ed.text).isEqualTo("One two")
        assertThat(p.onHypothesis(partial("one two three four", 4))).isEmpty()
    }

    @Test
    fun blindFieldsGetAppendOnlyStableWordsAndNoComposing() {
        val p = VoiceTextPlanner(VoiceFieldKind.BLIND, textBefore = null)
        assertThat(p.onHypothesis(partial("ls minus", 0))).isEmpty()
        assertThat(p.onHypothesis(partial("ls minus la", 2))).containsExactly(Commit("ls minus"))
        // A revision of the pending tail sends nothing.
        assertThat(p.onHypothesis(partial("ls minus al", 2))).isEmpty()
        assertThat(p.onHypothesis(final("ls minus al"))).containsExactly(Commit(" al"))
        // Every op is a Commit: nothing ever rewrites or deletes.
        val all = VoiceTextPlanner(VoiceFieldKind.BLIND, null).let { b ->
            listOf(partial("a", 0), partial("a b", 1), partial("a c", 1), final("a c d")).flatMap { b.onHypothesis(it) } + b.onCancel()
        }
        assertThat(all.all { it is Commit }).isTrue()
    }

    @Test
    fun blindFieldsKeepTheEnginesCasingAndAddNoLeadingSpace() {
        val p = VoiceTextPlanner(VoiceFieldKind.BLIND, null)
        assertThat(p.onHypothesis(final("Hello."))).containsExactly(Commit("Hello."))
    }

    @Test
    fun inlineFieldsGetStableWordsOnlyWithSpacingFromTheField() {
        val p = VoiceTextPlanner(VoiceFieldKind.INLINE, textBefore = "cat")
        assertThat(p.onHypothesis(partial("Videos of", 1))).containsExactly(Commit(" videos"))
        assertThat(p.onHypothesis(final("Videos of dogs"))).containsExactly(Commit(" of dogs"))
        val trailing = VoiceTextPlanner(VoiceFieldKind.INLINE, "", trailingSpace = true)
        assertThat(trailing.onHypothesis(final("dog"))).containsExactly(Commit("Dog"))
    }

    @Test
    fun passwordFieldsReceiveNothing() {
        val p = VoiceTextPlanner(VoiceFieldKind.PASSWORD, "")
        assertThat(p.onHypothesis(partial("secret", 1))).isEmpty()
        assertThat(p.onHypothesis(final("secret"))).isEmpty()
        assertThat(p.onCancel()).isEmpty()
    }

    @Test
    fun anEmptyFinalAfterPartialsClearsTheComposingSpan() {
        val ed = FakeEditor("")
        val p = VoiceTextPlanner(VoiceFieldKind.TEXT, "")
        ed.apply(p.onHypothesis(partial("uh", 0)))
        val ops = p.onHypothesis(final(""))
        assertThat(ops).containsExactly(ClearComposing)
        ed.apply(ops)
        assertThat(ed.text).isEmpty()
    }

    // ---- segments (endpointing, FR-10) ----------------------------------------------------

    /** Feed whole segments: partials then a segment final, the period's final last. */
    private fun dictate(p: VoiceTextPlanner, ed: FakeEditor?, vararg segments: String): List<VoiceTextOp> {
        val all = ArrayList<VoiceTextOp>()
        segments.forEachIndexed { i, seg ->
            val words = SpeechHypothesis.splitWords(seg)
            all += p.onHypothesis(partial(seg, maxOf(0, words.size - 1))).also { ed?.apply(it) }
            val last = i == segments.lastIndex
            all += (if (last) p.onHypothesis(final(seg)) else p.onSegmentEnd(final(seg))).also { ed?.apply(it) }
        }
        return all
    }

    @Test
    fun segmentsJoinWithOneSpaceAndCapitaliseAfterASentenceEnd() {
        val ed = FakeEditor("")
        dictate(VoiceTextPlanner(VoiceFieldKind.TEXT, ""), ed, "Hello there.", "How are you?", "Fine")
        assertThat(ed.text).isEqualTo("Hello there. How are you? Fine")
        assertThat(ed.composing).isEmpty()
    }

    @Test
    fun aSegmentThatContinuesASentenceIsNotCapitalised() {
        // The engine capitalises every segment's first word; a cut at a pause mid-sentence
        // must not leave "the dog ran And then".
        val ed = FakeEditor("")
        dictate(VoiceTextPlanner(VoiceFieldKind.TEXT, ""), ed, "The dog ran", "And then it stopped.", "I think")
        assertThat(ed.text).isEqualTo("The dog ran and then it stopped. I think")
    }

    @Test
    fun autoSpaceBetweenSegmentsNeverDoubles() {
        val ed = FakeEditor("Notes. ")
        dictate(VoiceTextPlanner(VoiceFieldKind.TEXT, "Notes. ", trailingSpace = true), ed, "One.", "Two", "three.")
        assertThat(ed.text).isEqualTo("Notes. One. Two three. ")
        assertThat(ed.text).doesNotContain("  ")
    }

    @Test
    fun aSegmentFinalCommitsItsComposingTailAndTheNextStartsFresh() {
        val ed = FakeEditor("")
        val p = VoiceTextPlanner(VoiceFieldKind.TEXT, "")
        ed.apply(p.onHypothesis(partial("first part", 1)))
        assertThat(ed.composing).isEqualTo(" part")
        val end = p.onSegmentEnd(final("first part."))
        assertThat(end).containsExactly(Commit(" part."))
        ed.apply(end)
        assertThat(ed.composing).isEmpty()
        assertThat(p.finished).isFalse()
        // The next segment's hypotheses count words from zero again.
        ed.apply(p.onHypothesis(partial("Second", 0)))
        assertThat(ed.composing).isEqualTo(" Second")
        ed.apply(p.onHypothesis(final("Second part.")))
        assertThat(ed.text).isEqualTo("First part. Second part.")
        assertThat(p.finished).isTrue()
    }

    @Test
    fun anEmptySegmentChangesNothing() {
        val ed = FakeEditor("")
        val p = VoiceTextPlanner(VoiceFieldKind.TEXT, "", trailingSpace = true)
        ed.apply(p.onHypothesis(partial("uh", 0)))
        ed.apply(p.onSegmentEnd(final("")))
        assertThat(ed.text).isEmpty()
        ed.apply(p.onHypothesis(final("Okay.")))
        assertThat(ed.text).isEqualTo("Okay. ")
    }

    @Test
    fun blindFieldsSeparateSegmentsWithASpaceAndStayAppendOnly() {
        // The keyboard never reads a blind field, but it knows what it wrote itself.
        val ops = dictate(VoiceTextPlanner(VoiceFieldKind.BLIND, textBefore = null), null, "Hello.", "Ls minus la", "and grep")
        assertThat(ops.all { it is Commit }).isTrue()
        assertThat(ops.joinToString("") { (it as Commit).text }).isEqualTo("Hello. Ls minus la and grep")
    }

    @Test
    fun inlineFieldsTakeSegmentsLikeText() {
        val p = VoiceTextPlanner(VoiceFieldKind.INLINE, textBefore = "cat")
        val ops = dictate(p, null, "Videos.", "Of dogs")
        assertThat(ops.joinToString("") { (it as Commit).text }).isEqualTo(" videos. Of dogs")
    }

    @Test
    fun passwordFieldsIgnoreSegmentsToo() {
        assertThat(VoiceTextPlanner(VoiceFieldKind.PASSWORD, "").onSegmentEnd(final("secret"))).isEmpty()
    }

    @Test
    fun firstPersonIRecognition() {
        assertThat(VoiceTextPlanner.isFirstPersonI("I")).isTrue()
        assertThat(VoiceTextPlanner.isFirstPersonI("I’ll")).isTrue()
        assertThat(VoiceTextPlanner.isFirstPersonI("I've,")).isTrue()
        assertThat(VoiceTextPlanner.isFirstPersonI("It")).isFalse()
    }

    // ── The user edits while dictating (2026-12-24) ─────────────────────────────────────

    /** A user's edit of the field: what the planner does before it, then the edit itself. */
    private fun FakeEditor.userTypes(p: VoiceTextPlanner, typed: String) {
        apply(p.onManualEdit())
        committed += typed
    }

    /** What the controller does before each result: read the field again after an edit. */
    private fun FakeEditor.hear(p: VoiceTextPlanner, h: SpeechHypothesis, segmentEnd: Boolean = false) {
        if (p.contextStale) p.refreshContext(text)
        apply(if (segmentEnd) p.onSegmentEnd(h) else p.onHypothesis(h))
    }

    @Test
    fun anEditKeepsTheTailAndTheRestOfThePhraseFollowsIt() {
        val ed = FakeEditor("")
        val p = VoiceTextPlanner(VoiceFieldKind.TEXT, textBefore = "", trailingSpace = true)
        ed.hear(p, partial("Buy some milk", 1))
        assertThat(p.phraseOpen).isTrue()
        ed.userTypes(p, " (2) ")
        assertThat(ed.text).isEqualTo("Buy some milk (2) ")
        // Until the segment ends nothing is underlined: the next key would replace it.
        ed.hear(p, partial("Buy some milk and bread", 4))
        assertThat(ed.text).isEqualTo("Buy some milk (2) and")
        assertThat(ed.composing).isEmpty()
        ed.hear(p, final("Buy some milk and bread."), segmentEnd = true)
        assertThat(ed.text).isEqualTo("Buy some milk (2) and bread. ")
        assertThat(p.phraseOpen).isFalse()
        // The next segment underlines again.
        ed.hear(p, partial("Then go", 1))
        assertThat(ed.text).isEqualTo("Buy some milk (2) and bread. Then go")
        assertThat(ed.composing).isEqualTo(" go")
    }

    @Test
    fun anEditWithNothingMoreSpokenAddsNothing() {
        val ed = FakeEditor("")
        val p = VoiceTextPlanner(VoiceFieldKind.TEXT, textBefore = "", trailingSpace = true)
        ed.hear(p, partial("Hello world", 1))
        ed.userTypes(p, " ")
        ed.hear(p, final("Hello world"))
        assertThat(ed.text).isEqualTo("Hello world ")
        assertThat(p.onCancel()).isEmpty()
    }

    /** The next segment's case and spacing follow what the user typed between the two. */
    @Test
    fun anEditBetweenSegmentsSetsTheNextOnesContext() {
        val ed = FakeEditor("")
        val p = VoiceTextPlanner(VoiceFieldKind.TEXT, textBefore = "")
        ed.hear(p, final("Hello world."), segmentEnd = true)
        ed.userTypes(p, " and")
        ed.hear(p, final("Goodbye"))
        assertThat(ed.text).isEqualTo("Hello world. and goodbye")
    }

    /** An editor that does not answer, and a blind field (never read), go on from the planner's own text. */
    @Test
    fun anEditInAFieldThatCannotBeReadKeepsTheWords() {
        val p = VoiceTextPlanner(VoiceFieldKind.TEXT, textBefore = "")
        p.onHypothesis(partial("Hello world", 1))
        assertThat(p.onManualEdit()).containsExactly(VoiceTextOp.FinishComposing)
        p.refreshContext(null)
        assertThat(p.contextStale).isFalse()
        assertThat(p.onHypothesis(final("Hello world again"))).containsExactly(Commit(" again"))

        val blind = VoiceTextPlanner(VoiceFieldKind.BLIND, textBefore = null)
        blind.onHypothesis(partial("ls minus", 1))
        assertThat(blind.onManualEdit()).isEmpty()
        assertThat(blind.contextStale).isFalse()
        assertThat(blind.onHypothesis(final("ls minus l"))).containsExactly(Commit(" minus l"))
    }

    @Test
    fun aForcedCutDropsTheClosingSentenceMarkOfItsLastWord() {
        assertThat(final("at least had.").withoutClosingSentenceMark()).isEqualTo(final("at least had"))
        assertThat(final("shapely app?").withoutClosingSentenceMark().text).isEqualTo("shapely app")
        assertThat(final("and so on…").withoutClosingSentenceMark().text).isEqualTo("and so on")
        assertThat(final("really?!").withoutClosingSentenceMark().text).isEqualTo("really")
        // Commas, marks inside the segment and a word without a mark are left alone.
        val untouched = final("Open for them. The story, then,")
        assertThat(untouched.withoutClosingSentenceMark()).isSameInstanceAs(untouched)
        assertThat(final("One. Two.").withoutClosingSentenceMark().text).isEqualTo("One. Two")
        // An abbreviation keeps its dots.
        assertThat(final("in the U.S.").withoutClosingSentenceMark().text).isEqualTo("in the U.S.")
        assertThat(final("at nine a.m.").withoutClosingSentenceMark().text).isEqualTo("at nine a.m.")
        // A last word that is only marks goes; an empty final stays empty.
        assertThat(final("and then …").withoutClosingSentenceMark()).isEqualTo(final("and then"))
        assertThat(final("").withoutClosingSentenceMark()).isEqualTo(final(""))
        assertThat(final(".").withoutClosingSentenceMark()).isEqualTo(final(""))
        // Stability never exceeds the words left.
        assertThat(SpeechHypothesis("a b …", 3, isFinal = true).withoutClosingSentenceMark().stableWordCount).isEqualTo(2)
    }

    /** The Pixel 8 Pro run of 2026-12-30: "…at least had. Been removed…" at a forced cut. */
    @Test
    fun theSegmentAfterAForcedCutContinuesTheSentence() {
        val ed = FakeEditor("")
        val p = VoiceTextPlanner(VoiceFieldKind.TEXT, "")
        ed.apply(p.onSegmentEnd(final("Surface dust, at least had.").withoutClosingSentenceMark()))
        ed.apply(p.onHypothesis(final("Been removed and the furniture gave a hint.")))
        assertThat(ed.text).isEqualTo("Surface dust, at least had been removed and the furniture gave a hint.")
        // A segment that ended at a pause keeps its full stop and the next keeps its capital.
        val ed2 = FakeEditor("")
        val p2 = VoiceTextPlanner(VoiceFieldKind.TEXT, "")
        ed2.apply(p2.onSegmentEnd(final("It is done.")))
        ed2.apply(p2.onHypothesis(final("Been there.")))
        assertThat(ed2.text).isEqualTo("It is done. Been there.")
    }

    /** A mark the editor already holds is not taken back: committed words are never rewritten. */
    @Test
    fun aClosingMarkCommittedBeforeTheForcedCutStays() {
        val ed = FakeEditor("")
        val p = VoiceTextPlanner(VoiceFieldKind.TEXT, "")
        ed.apply(p.onHypothesis(partial("It is done.", 3)))
        ed.apply(p.onSegmentEnd(final("It is done.").withoutClosingSentenceMark()))
        assertThat(ed.text).isEqualTo("It is done.")
    }

    // ---- scripts written without spaces (SpeechUnits) --------------------------------------

    @Test
    fun japaneseAndChineseSegmentsJoinWithoutASpace() {
        for (trailing in listOf(false, true)) {
            val ed = FakeEditor("")
            dictate(VoiceTextPlanner(VoiceFieldKind.TEXT, "", trailingSpace = trailing), ed, "パンを買う。", "パンを買う。", "終わり")
            assertThat(ed.text).isEqualTo("パンを買う。パンを買う。終わり")
            val zh = FakeEditor("他说")
            dictate(VoiceTextPlanner(VoiceFieldKind.TEXT, "他说", trailingSpace = trailing), zh, "这并不是告别，", "这是开始。")
            assertThat(zh.text).isEqualTo("他说这并不是告别，这是开始。")
        }
    }

    @Test
    fun thaiAndLaoSegmentsKeepTheSpaceBetweenClauses() {
        for (trailing in listOf(false, true)) {
            val ed = FakeEditor("")
            dictate(VoiceTextPlanner(VoiceFieldKind.TEXT, "", trailingSpace = trailing), ed, "แจเนียล เลนเชิญ", "ผู้เชี่ยวชาญ")
            assertThat(ed.text.trimEnd()).isEqualTo("แจเนียล เลนเชิญ ผู้เชี่ยวชาญ")
            assertThat(ed.text.endsWith(" ")).isEqualTo(trailing)
            val lo = FakeEditor("")
            dictate(VoiceTextPlanner(VoiceFieldKind.TEXT, "", trailingSpace = trailing), lo, "ໃນປີ 1963 ນໍ້າຖ້ວມ", "ຢຸດລົງ")
            assertThat(lo.text.trimEnd()).isEqualTo("ໃນປີ 1963 ນໍ້າຖ້ວມ ຢຸດລົງ")
        }
    }

    @Test
    fun aSpaceStandsBetweenLatinTextAndASpacelessScriptAcrossSegments() {
        val ed = FakeEditor("hello")
        dictate(VoiceTextPlanner(VoiceFieldKind.TEXT, "hello"), ed, "日本", "World")
        assertThat(ed.text).isEqualTo("hello 日本 world")
        // A Han character outside the basic plane is two chars, neither of them a letter.
        val rare = FakeEditor("hello")
        rare.apply(VoiceTextPlanner(VoiceFieldKind.TEXT, "hello").onHypothesis(final("𠮷野家")))
        assertThat(rare.text).isEqualTo("hello 𠮷野家")
        // A mark attaches to the word before it, and a fullwidth one brings its own space.
        val marks = FakeEditor("hello")
        dictate(VoiceTextPlanner(VoiceFieldKind.TEXT, "hello"), marks, "。", "50円です。")
        assertThat(marks.text).isEqualTo("hello。50円です。")
    }

    @Test
    fun aCommitBoundaryInsideTextWithoutSpacesAddsNone() {
        val ed = FakeEditor("")
        val p = VoiceTextPlanner(VoiceFieldKind.TEXT, "")
        val ops = p.onHypothesis(partial("うちの中学は", 3))
        assertThat(ops).containsExactly(Commit("うちの"), SetComposing("中学は")).inOrder()
        ed.apply(ops)
        ed.apply(p.onHypothesis(partial("うちの中学は50円", 7)))
        assertThat(ed.committed).isEqualTo("うちの中学は50")
        assertThat(ed.composing).isEqualTo("円")
        ed.apply(p.onHypothesis(final("うちの中学は50円の iPhone です")))
        assertThat(ed.text).isEqualTo("うちの中学は50円の iPhone です")
        // Thai: glued inside the clause, and the model's own space where it put one.
        val th = FakeEditor("")
        val t = VoiceTextPlanner(VoiceFieldKind.TEXT, "")
        val text = "ในปี 1963 น้ำท่วม"
        for (n in 0..SpeechHypothesis.splitWords(text).size) {
            th.apply(t.onHypothesis(partial(text, n)))
            assertThat(th.text).isEqualTo(text)
        }
    }

    @Test
    fun blindAndInlineFieldsAppendTextWithoutSpacesAsItIs() {
        val blind = VoiceTextPlanner(VoiceFieldKind.BLIND, null)
        assertThat(blind.onHypothesis(partial("うちの中学", 3))).containsExactly(Commit("うちの"))
        assertThat(blind.onSegmentEnd(final("うちの中学。"))).containsExactly(Commit("中学。"))
        assertThat(blind.onHypothesis(final("弁当"))).containsExactly(Commit("弁当"))
        val inline = VoiceTextPlanner(VoiceFieldKind.INLINE, "猫の")
        assertThat(inline.onHypothesis(partial("動画を", 2))).containsExactly(Commit("動画"))
        assertThat(inline.onHypothesis(final("動画を見る"))).containsExactly(Commit("を見る"))
    }

    @Test
    fun theFullwidthFullStopEndsASentence() {
        val ed = FakeEditor("終わり。")
        ed.apply(VoiceTextPlanner(VoiceFieldKind.TEXT, "終わり。").onHypothesis(final("hello there")))
        assertThat(ed.text).isEqualTo("終わり。Hello there")
        for (mark in listOf("！", "？")) {
            val e = FakeEditor("何$mark ")
            e.apply(VoiceTextPlanner(VoiceFieldKind.TEXT, "何$mark ").onHypothesis(final("hello")))
            assertThat(e.text).isEqualTo("何$mark Hello")
        }
    }

    /** Japanese and Chinese have no sentence case: a Latin letter glued to them is a spelling. */
    @Test
    fun latinLettersGluedToASpacelessScriptKeepTheirCase() {
        fun run(before: String, said: String): String {
            val ed = FakeEditor(before)
            ed.apply(VoiceTextPlanner(VoiceFieldKind.TEXT, before).onHypothesis(final(said)))
            return ed.text
        }
        assertThat(run("昨日、", "Tシャツを買った")).isEqualTo("昨日、Tシャツを買った")
        assertThat(run("", "iPhoneを買った")).isEqualTo("iPhoneを買った")
        assertThat(run("昨日、", "ＮＨＫで見た")).isEqualTo("昨日、ＮＨＫで見た")
        assertThat(run("昨日", "中学は")).isEqualTo("昨日中学は")
    }

    /**
     * A known limit, not a wish (TODO at `VoiceTextPlanner.casedUnits`): committed before the
     * character it is glued to was heard, the letter still looks like a capitalised word.
     */
    @Test
    fun knownLimitALatinLetterCommittedBeforeItsKanaIsLowered() {
        val ed = FakeEditor("昨日、")
        val p = VoiceTextPlanner(VoiceFieldKind.TEXT, "昨日、")
        ed.apply(p.onHypothesis(partial("T", 1)))
        ed.apply(p.onHypothesis(final("Tシャツを買った")))
        assertThat(ed.text).isEqualTo("昨日、tシャツを買った")
    }

    @Test
    fun aForcedCutDropsAFullwidthClosingMark() {
        fun cut(text: String) = final(text).withoutClosingSentenceMark()
        assertThat(cut("弁当を買う。").text).isEqualTo("弁当を買う")
        assertThat(cut("弁当を買う。").stableWordCount).isEqualTo(5)
        assertThat(cut("本当！？").text).isEqualTo("本当")
        assertThat(cut("弁当を、買う").text).isEqualTo("弁当を、買う")
        assertThat(cut("弁当を、").text).isEqualTo("弁当を、")
        assertThat(cut("彼は言う「はい。」").text).isEqualTo("彼は言う「はい。」")
        assertThat(cut("ในปี 1963.").text).isEqualTo("ในปี 1963")
        // The next segment goes straight on.
        val ed = FakeEditor("")
        val p = VoiceTextPlanner(VoiceFieldKind.TEXT, "", trailingSpace = true)
        ed.apply(p.onHypothesis(partial("弁当を買う。", 4)))
        ed.apply(p.onSegmentEnd(cut("弁当を買う。")))
        ed.apply(p.onHypothesis(final("つもりだ。")))
        assertThat(ed.text).isEqualTo("弁当を買うつもりだ。")
    }

    @Test
    fun anEditInsideTextWithoutSpacesGoesOnWithoutASpace() {
        val ed = FakeEditor("")
        val p = VoiceTextPlanner(VoiceFieldKind.TEXT, "")
        ed.apply(p.onHypothesis(partial("ผู้เชี่ยวช", 2)))
        // The user deletes nothing and types nothing that shows: the caret moved and came back.
        ed.apply(p.onManualEdit())
        p.refreshContext(ed.text)
        ed.apply(p.onHypothesis(final("ผู้เชี่ยวชาญ 50")))
        assertThat(ed.text).isEqualTo("ผู้เชี่ยวชาญ 50")
        // A Latin word typed in between is a word of its own.
        val typed = FakeEditor("")
        val q = VoiceTextPlanner(VoiceFieldKind.TEXT, "")
        typed.apply(q.onHypothesis(partial("ผู้เชี่ยวช", 2)))
        typed.apply(q.onManualEdit())
        typed.committed += " ok"
        q.refreshContext(typed.text)
        typed.apply(q.onHypothesis(final("ผู้เชี่ยวชาญ")))
        assertThat(typed.text).isEqualTo("ผู้เชี่ยวช ok าญ")
    }
}
