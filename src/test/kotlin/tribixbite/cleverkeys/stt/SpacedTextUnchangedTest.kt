package tribixbite.cleverkeys.stt

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import kotlin.random.Random

/**
 * Dictated text in a script that puts spaces between words comes out as it did before
 * [SpeechUnits]: generated dictations run through [HypothesisStabilizer],
 * [withoutClosingSentenceMark] and [VoiceTextPlanner], and through the frozen copies of their
 * predecessors (`LegacySpacedText.kt`); every hypothesis and every editor operation must be equal.
 *
 * Deterministic: a fixed seed per script. Four classes of input are left out of the generator,
 * because there a difference is intended and reviewed:
 *  - words that end in a combining mark (decomposed "café", Arabic with vowel signs): marks now
 *    count in the comparison form, so a revised vowel sign is a revision;
 *  - emoji with a variation selector (U+FE0F), which is such a mark: "❤️" now has a comparison form;
 *  - vertical tab and U+001C to U+001F between words: `Character.isWhitespace` is the rule on every
 *    platform now, the regex `\s` was ASCII on the JVM and Unicode on Android;
 *  - a field whose text ends in a Chinese, Japanese or fullwidth character or mark: no space is
 *    written after its marks and 。！？ end a sentence.
 */
class SpacedTextUnchangedTest {

    /** What a dictation does, in order. */
    private sealed interface Step {
        /** A recognition pass over the open segment. */
        data class Pass(val text: String) : Step

        /** The user edits the field, whose text before the caret is then [before]. */
        data class Edit(val before: String) : Step

        /** The last pass of a segment; [forcedCut] when the length limit ended it. */
        data class SegmentEnd(val text: String, val forcedCut: Boolean) : Step

        /** The last pass of the dictation. */
        data class Final(val text: String) : Step
    }

    private data class Dictation(
        val kind: VoiceFieldKind,
        val before: String?,
        val matchCase: Boolean,
        val trailingSpace: Boolean,
        val steps: List<Step>,
    )

    /** The output after one step: the hypothesis, null for an edit, and the editor operations. */
    private data class Output(val hypothesis: SpeechHypothesis?, val ops: List<VoiceTextOp>)

    private val vocabulary = mapOf(
        "Latin" to listOf(
            "hello", "Hello", "world", "world.", "World,", "I", "I'm", "it’s", "U.S.", "a.m.", "e-mail", "5", "o'clock", "the", "The",
            "cat?", "sat!", "on", "Dr.", "iPhone", "NASA", "ok", "naïve", "né", "Ärger", "straße.", "¿Qué?", "«oui»",
        ),
        "Cyrillic" to listOf(
            "привет", "Привет", "мир", "мир.", "Мир,", "я", "Я", "кто-то", "США", "т.е.", "что?", "да!", "и", "в", "Ёлка", "объём", "«да»", "1963",
        ),
        "Greek" to listOf(
            "γεια", "Γεια", "κόσμε", "κόσμε.", "Κόσμε,", "και", "Και", "ο", "ΟΔΟΣ", "π.χ.", "Ελλάδα;", "ναι!", "«ναι»", "24",
        ),
        "Hangul" to listOf(
            "부모가", "저지르는", "큰", "실수", "실수.", "중", "하나는", "아이를,", "것이다.", "것이다", "뭐?", "네!", "50원", "TV를", "iPhone",
        ),
    )

    /** In every script: marks that stand alone and the quotes and dashes around words. */
    private val sharedWords = listOf("…", "wait…", "—", "-", "\"quoted\"", "“curly”", "(paren)", "?!", "🙂")

    private val fieldTexts = listOf(
        "", "Hello", "Hello ", "Hello.", "Hello. ", "line\n", "x,", "what?", "a (", "e…", "tab\t", "café", "5", "x\u00A0", "мир", "мир. ", "κόσμε", "네", "네.",
    )

    private val separators = listOf(" ", " ", " ", " ", "  ", "\n", "\t", "\r\n", "\u000C")

    private fun <T> Random.pick(from: List<T>): T = from[nextInt(from.size)]
    private fun Random.chance(probability: Double): Boolean = nextDouble() < probability

    /** [words] as another pass may hear them: words replaced, added, dropped, re-marked, re-cased. */
    private fun Random.revised(words: List<String>, vocabulary: List<String>): List<String> {
        val out = words.toMutableList()
        repeat(pick(listOf(0, 0, 0, 1, 1, 2, 4))) {
            if (out.isEmpty()) return out
            val i = nextInt(out.size)
            when (nextInt(5)) {
                0 -> out[i] = pick(vocabulary)
                1 -> out.add(i, pick(vocabulary))
                2 -> out.removeAt(i)
                3 -> out[i] = out[i].trimEnd('.', ',', '!', '?') + pick(listOf("", ".", ",", "?", "!"))
                else -> out[i] = out[i].replaceFirstChar { if (it.isUpperCase()) it.lowercase() else it.uppercase() }
            }
        }
        return out
    }

    private fun Random.spoken(words: List<String>): String =
        (if (chance(0.2)) pick(separators) else "") + words.joinToString("") { it + pick(separators) }

    private fun Random.dictation(index: Int, vocabulary: List<String>): Dictation {
        val kind = pick(listOf(VoiceFieldKind.TEXT, VoiceFieldKind.TEXT, VoiceFieldKind.BLIND, VoiceFieldKind.INLINE))
        val steps = ArrayList<Step>()
        val segments = nextInt(1, 4)
        for (segment in 1..segments) {
            val said = List(nextInt(0, 12)) { pick(vocabulary) }
            var heard = 0
            while (heard < said.size) {
                heard = minOf(said.size, heard + nextInt(0, 4))
                val pass = revised(said.take(heard), vocabulary)
                steps += Step.Pass(spoken(pass))
                // A hesitation: the next pass hears the same, so all of it is committed.
                if (chance(0.25)) steps += Step.Pass(spoken(pass))
                if (chance(0.08)) steps += Step.Edit(pick(fieldTexts))
            }
            val last = spoken(revised(said, vocabulary))
            steps += if (segment == segments) Step.Final(last) else Step.SegmentEnd(last, forcedCut = chance(0.4))
        }
        // The four combinations of the planner's two flags take turns.
        return Dictation(kind, if (kind == VoiceFieldKind.BLIND) null else pick(fieldTexts), index and 1 == 0, index and 2 == 0, steps)
    }

    private fun current(d: Dictation): List<Output> {
        var stabilizer = HypothesisStabilizer()
        val planner = VoiceTextPlanner(d.kind, d.before, d.matchCase, d.trailingSpace)
        return d.steps.map { step ->
            when (step) {
                is Step.Pass -> stabilizer.update(step.text, isFinal = false).let { Output(it, planner.onHypothesis(it)) }
                is Step.Edit -> Output(null, planner.onManualEdit()).also { planner.refreshContext(step.before) }
                is Step.SegmentEnd -> {
                    val whole = stabilizer.update(step.text, isFinal = true)
                    val h = if (step.forcedCut) whole.withoutClosingSentenceMark() else whole
                    stabilizer = HypothesisStabilizer()
                    Output(h, planner.onSegmentEnd(h))
                }
                is Step.Final -> stabilizer.update(step.text, isFinal = true).let { Output(it, planner.onHypothesis(it)) }
            }
        }
    }

    private fun legacy(d: Dictation): List<Output> {
        var stabilizer = LegacyHypothesisStabilizer()
        val planner = LegacyVoiceTextPlanner(d.kind, d.before, d.matchCase, d.trailingSpace)
        return d.steps.map { step ->
            when (step) {
                is Step.Pass -> stabilizer.update(step.text, isFinal = false).let { Output(it, planner.onHypothesis(it)) }
                is Step.Edit -> Output(null, planner.onManualEdit()).also { planner.refreshContext(step.before) }
                is Step.SegmentEnd -> {
                    val whole = stabilizer.update(step.text, isFinal = true)
                    val h = if (step.forcedCut) whole.legacyWithoutClosingSentenceMark() else whole
                    stabilizer = LegacyHypothesisStabilizer()
                    Output(h, planner.onSegmentEnd(h))
                }
                is Step.Final -> stabilizer.update(step.text, isFinal = true).let { Output(it, planner.onHypothesis(it)) }
            }
        }
    }

    @Test
    fun spacedTextComesOutAsBeforeSpeechUnits() {
        var dictations = 0
        var hypotheses = 0
        var midSegmentCommits = 0
        for ((script, words) in vocabulary) {
            val random = Random(script.hashCode())
            repeat(DICTATIONS_PER_SCRIPT) { index ->
                val d = random.dictation(index, words + sharedWords)
                val actual = current(d)
                val expected = legacy(d)
                for ((i, step) in d.steps.withIndex()) {
                    assertWithMessage("$script dictation $index, step $i $step of $d").that(actual[i]).isEqualTo(expected[i])
                }
                dictations++
                hypotheses += actual.count { it.hypothesis != null }
                midSegmentCommits += d.steps.indices.count { i -> d.steps[i] is Step.Pass && actual[i].ops.any { it is VoiceTextOp.Commit } }
            }
        }
        println("spaced text unchanged: $dictations dictations, $hypotheses hypotheses, $midSegmentCommits passes that committed words")
        // The comparison means little if the generator hardly ever commits before a segment ends.
        assertThat(midSegmentCommits).isGreaterThan(dictations)
    }

    private companion object {
        const val DICTATIONS_PER_SCRIPT = 2_000
    }
}
