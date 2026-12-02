package tribixbite.cleverkeys.swipe

import java.text.Normalizer

/**
 * A swipe never offers or commits a word that is ONE key (maintainer, 2026-12-01: "one letter
 * words shouldnt be swipe targets").
 *
 * A gesture is decoded as a swipe only after it crossed two distinct keys
 * (`ImprovedSwipeGestureRecognizer`), so a word typed with a single key press (`a`, `I`, `x`,
 * Russian `я`, Greek `η`) is always a tap and never what the finger drew. Both engines still
 * returned such words: the CTC beam accepts a depth-1 trie node and the geometric
 * `TemplateGenerator` builds a single-key template, and the English list holds every letter
 * `a`–`z`. On 6,277 real English traces of longer words (FUTO, the shipped lexicon) `a` or `u`
 * was the top result of 2 and in the top three of 14, always for a two-letter word starting with
 * that letter (`as`, `at`, `up`); `docs/eval/2026-12-01-foreign-leaks.md` has the replay.
 *
 * ## What counts as one key
 *
 * The slate does not carry the key sequence, so the test is on the word: exactly one code point
 * after NFC, and that code point a letter. Deliberately NOT "one user-perceived character":
 *
 *  - a grapheme of several code points is several key presses and can be a whole word people
 *    swipe: Bengali `কি` (what), Hindi `की` (of), a consonant + virama + consonant conjunct. Kept;
 *  - a precomposed Hangul syllable (`나`, I) is one code point typed with two or three jamo
 *    keys. Kept;
 *  - a CJK ideograph is a whole word and no single key of any layout here. Kept (no engine emits
 *    one today; the rule must not start dropping them if one ever does);
 *  - a digit, symbol or emoji is not a letter and is not this rule's business. Kept.
 *
 * Everything else that is one letter is one key in every layout the engines serve (Latin with
 * accents, Cyrillic, Greek, Hebrew, Arabic, Armenian, Georgian, kana, the Indic independent
 * letters): filtered. A user word of one letter is filtered too; it is still a tap.
 *
 * ## Why here and not in the decoders
 *
 * Measured both ways on the same replay (`docs/eval/2026-12-01-foreign-leaks.md`, "One-letter
 * swipe results"): removing the one-letter words from the lexicon trie and dropping them from
 * the returned slate give the same top three for every trace, because the beam (width 100) and
 * the returned slate are far wider than the bar, so a one-letter word never used up a slot a
 * longer word needed. One filter at the single swipe-results seam
 * (`SuggestionHandler.handleSwipePredictionResults`) therefore covers CTC, geometric, the
 * dual-language slate and any later engine, including a user word either engine merged in.
 *
 * Taps are untouched: nothing on the typing path calls this.
 *
 * Pure JVM, no Android imports.
 */
object SwipeOneKeyWordFilter {

    /** A swipe slate with its parallel lists, after the filter. */
    data class Slate(
        val words: List<String>,
        /** Parallel to [words] when the input list was; passed through unchanged when it was not. */
        val scores: List<Int>?,
        /** Parallel to [words] when the input list was; passed through unchanged when it was not. */
        val languages: List<String>?,
        /** How many words the filter removed (0 = the input lists, same instances). */
        val removed: Int,
    )

    /** The marker a raw decoder candidate may carry in front of its word (`raw:word`). */
    private const val RAW_PREFIX = "raw:"

    private const val HANGUL_SYLLABLES_FIRST = 0xAC00
    private const val HANGUL_SYLLABLES_LAST = 0xD7A3

    /**
     * True when [word] is typed with a single key press: exactly one code point after NFC, a
     * letter, and neither a precomposed Hangul syllable nor an ideograph (class doc).
     */
    fun isOneKeyWord(word: String): Boolean {
        val bare = word.removePrefix(RAW_PREFIX)
        if (bare.isEmpty()) return false
        // Longer than two UTF-16 units is never one code point, composed or not, except a base
        // letter followed by combining marks; NFC folds those that have a precomposed letter
        // (`e` + U+0301 is the é key), and a sequence it cannot fold is several presses.
        val composed = if (bare.length == 1) bare else Normalizer.normalize(bare, Normalizer.Form.NFC)
        if (composed.codePointCount(0, composed.length) != 1) return false
        val cp = composed.codePointAt(0)
        if (!Character.isLetter(cp)) return false
        if (cp in HANGUL_SYLLABLES_FIRST..HANGUL_SYLLABLES_LAST) return false
        return !Character.isIdeographic(cp)
    }

    /**
     * [words] without its one-key words ([isOneKeyWord]), order kept. [scores] and [languages]
     * lose the same positions when they are parallel to [words]; a list of another size was never
     * aligned and is returned as given (the caller already treats it as unusable). When nothing is
     * removed the three input lists are returned as they came.
     */
    fun apply(words: List<String>, scores: List<Int>?, languages: List<String>?): Slate {
        if (words.none(::isOneKeyWord)) return Slate(words, scores, languages, 0)
        val keep = words.indices.filter { !isOneKeyWord(words[it]) }
        return Slate(
            words = keep.map { words[it] },
            scores = scores?.let { if (it.size == words.size) keep.map { i -> it[i] } else it },
            languages = languages?.let { if (it.size == words.size) keep.map { i -> it[i] } else it },
            removed = words.size - keep.size,
        )
    }
}
