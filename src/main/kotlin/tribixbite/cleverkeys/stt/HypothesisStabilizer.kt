package tribixbite.cleverkeys.stt

import kotlin.math.abs

/**
 * Decides which words of a re-decoded transcript are stable, for engines whose every pass
 * re-decodes the whole utterance (attention encoder–decoders such as Moonshine v2 and Whistle).
 *
 * Rule (docs/research/2026-10-28-stt-engine-deep-dive.md §5.2, measured equal to batch WER at
 * 1 s chunks): a word is stable once TWO CONSECUTIVE passes agree on it and on every word before
 * it. Agreement compares a normalised form (case, surrounding punctuation), while the surface
 * form of the newer pass is the one kept, so "world" → "world," between passes still agrees.
 * A word is a [SpeechUnit]: in scripts written without spaces, one character, its marks included.
 *
 * Committed words never change afterwards: the editor already holds them. If a later pass
 * revises a committed word, the committed text wins and only the words after the committed
 * boundary are taken from the new pass (that is what "commit" means to a text field).
 *
 * Engine-neutral and pure (`HypothesisStabilizerTest`). Transducer engines that emit final
 * tokens directly do not need it; they report [SpeechHypothesis.stableWordCount] themselves.
 */
class HypothesisStabilizer {

    private val committed = ArrayList<SpeechUnit>()
    private var previous: List<SpeechUnit> = emptyList()

    /**
     * Fold one recognition pass. [passText] is the engine's whole transcript for the audio so
     * far; [isFinal] marks the last pass, which makes every word stable.
     */
    fun update(passText: String, isFinal: Boolean): SpeechHypothesis {
        val units = SpeechUnits.split(passText)
        val tail = tailAfterCommitted(units)
        if (isFinal) {
            committed += tail
            previous = units
            return SpeechHypothesis(SpeechUnits.join(committed), committed.size, isFinal = true)
        }
        // Agreement is measured past the committed boundary only: the committed words are
        // fixed whatever a pass says about them, so a pass that flips an early (committed)
        // word must not block the words after it from stabilising.
        val agree = agreedPrefix(tailAfterCommitted(previous), tail)
        if (agree > 0) committed += tail.subList(0, agree)
        previous = units
        val display = committed + tail.drop(agree)
        return SpeechHypothesis(SpeechUnits.join(display), committed.size, isFinal = false)
    }

    /**
     * The units of [units] that come after the committed ones. Taken by POSITION, a pass that
     * inserted or dropped a word before the boundary shifted the tail by one: the last committed
     * word came back ("after all. all.", Saga 2026-10-29) or the next word was lost. So the tail
     * starts after the pass's own copy of the last committed words (two, else one) when it is
     * found within [MAX_SHIFT] of the boundary; otherwise by position as before.
     *
     * That distance is right while only words can have been inserted or dropped. What decides is
     * everything before the boundary, in the committed text and in the pass, not the units at it:
     * 新しい市立 heard before a committed "iPhone 15" moves those two words by five.
     */
    private fun tailAfterCommitted(units: List<SpeechUnit>): List<SpeechUnit> {
        if (committed.isEmpty()) return units
        if (committed.any(SpeechUnits::isSpaceless) || units.take(committed.size).any(SpeechUnits::isSpaceless)) {
            return tailAfterCommittedCharacters(units)
        }
        val end = alignedEnd(committed.map { normalise(it.text) }, units.map { normalise(it.text) }, ANCHOR_WORDS) { MAX_SHIFT }
        return units.drop(end)
    }

    /**
     * [tailAfterCommitted] where text without spaces stands before the boundary. Two things differ.
     *
     * **The window.** One inserted or dropped word moves the boundary by as many characters as it
     * has, mostly one to four, and the last two words are four to six characters. So the anchor is
     * up to [ANCHOR_CHARACTERS] long. A short anchor recurs by chance (は and の are everywhere),
     * so the distance it may be found at grows with its length: 2k + 1 for k characters, which for
     * one character is the three places a word gets.
     *
     * **Punctuation.** A mark is a unit of its own here, every mark has the same (empty) comparison
     * form, and passes revise marks more than words. As part of an anchor, a committed 。 would
     * match any later 、 and drop the words between. So only units with letters or digits are
     * aligned, and then the marks that were committed after the last of them are skipped
     * ([revisedMarks]).
     */
    private fun tailAfterCommittedCharacters(units: List<SpeechUnit>): List<SpeechUnit> {
        val spoken = committed.map { normalise(it.text) }.filter { it.isNotEmpty() }
        val committedMarks = committed.takeLastWhile { normalise(it.text).isEmpty() }
        val forms = units.map { normalise(it.text) }
        val spokenAt = forms.indices.filter { forms[it].isNotEmpty() }
        val end = alignedEnd(spoken, spokenAt.map { forms[it] }, ANCHOR_CHARACTERS) { 2 * it + 1 }
        // By position, a pass shorter than the committed text ends before [end]: nothing is left.
        if (end > spokenAt.size) return emptyList()
        val tail = units.drop(if (end == 0) 0 else spokenAt[end - 1] + 1)
        return tail.drop(revisedMarks(committedMarks, tail.takeWhile { normalise(it.text).isEmpty() }))
    }

    /**
     * How many of the marks [heard] at the boundary stand for the ones [done] that were committed
     * there. Any closing mark may be a revision of another (。 and 、), one for one. An opening mark
     * belongs to the text after it, so a 「 is new after a committed 。, and the same one only if
     * as many were committed; then the marks before it are settled too.
     */
    private fun revisedMarks(done: List<SpeechUnit>, heard: List<SpeechUnit>): Int {
        val opened = done.count(::isOpening)
        val openings = heard.indices.filter { isOpening(heard[it]) }
        return when {
            openings.isEmpty() -> minOf(done.size, heard.size)
            opened == 0 -> minOf(done.size, openings.first())
            else -> openings[minOf(opened, openings.size) - 1] + 1
        }
    }

    /**
     * Where in [pass] the text of [done] ends: after the copy of its last [longest] (or fewer)
     * forms that is nearest to the position they had, at most [maxShift] (given their number) away.
     * The longest anchor that is found decides; without any, the position itself.
     */
    private inline fun alignedEnd(done: List<String>, pass: List<String>, longest: Int, maxShift: (Int) -> Int): Int {
        val c = done.size
        for (k in minOf(longest, c) downTo 1) {
            val anchor = done.subList(c - k, c)
            val shift = maxShift(k)
            var best = -1
            for (end in maxOf(k, c - shift)..minOf(pass.size, c + shift)) {
                if (pass.subList(end - k, end) == anchor && (best < 0 || abs(end - c) < abs(best - c))) best = end
            }
            if (best >= 0) return best
        }
        return c
    }

    /** Forget everything (a new utterance). */
    fun reset() {
        committed.clear()
        previous = emptyList()
    }

    companion object {
        /** Committed words matched to find where a pass's tail starts ([tailAfterCommitted]). */
        private const val ANCHOR_WORDS = 2

        /** How far (words) a pass may have shifted the committed boundary and still be aligned. */
        private const val MAX_SHIFT = 3

        /** Characters matched instead where the script has no spaces ([tailAfterCommittedCharacters]). */
        private const val ANCHOR_CHARACTERS = 6

        /**
         * A mark that opens what follows it: a bracket, an opening quotation mark or a currency
         * sign. A straight quotation mark does not say which it is and counts as closing.
         */
        private fun isOpening(mark: SpeechUnit): Boolean = when (Character.getType(mark.text.codePointAt(0))) {
            Character.START_PUNCTUATION.toInt(), Character.INITIAL_QUOTE_PUNCTUATION.toInt(), Character.CURRENCY_SYMBOL.toInt() -> true
            else -> false
        }

        /** Number of leading units [a] and [b] share under [normalise]. */
        private fun agreedPrefix(a: List<SpeechUnit>, b: List<SpeechUnit>): Int {
            val n = minOf(a.size, b.size)
            var i = 0
            while (i < n && normalise(a[i].text) == normalise(b[i].text)) i++
            return i
        }

        /**
         * The comparison form of a word: lower case, with leading/trailing characters that are
         * neither letters nor digits removed ("World," → "world", "'tis" → "tis"). Inner
         * apostrophes and hyphens stay ("don't", "e-mail"). So do combining marks, which are no
         * letters to Unicode but tell words apart: the vowel sign is all that differs in ที and ทิ.
         */
        fun normalise(word: String): String {
            val lower = word.lowercase()
            var start = 0
            while (start < lower.length) {
                val cp = lower.codePointAt(start)
                if (countsInWord(cp)) break
                start += Character.charCount(cp)
            }
            var end = lower.length
            while (end > start) {
                val cp = lower.codePointBefore(end)
                if (countsInWord(cp)) break
                end -= Character.charCount(cp)
            }
            return lower.substring(start, end)
        }

        private fun countsInWord(codePoint: Int): Boolean =
            SpeechUnits.isLetterOrDigit(codePoint) || SpeechUnits.isMark(codePoint)
    }
}
