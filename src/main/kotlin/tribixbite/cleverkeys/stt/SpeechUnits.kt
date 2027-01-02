package tribixbite.cleverkeys.stt

/**
 * The smallest piece of a transcript that live text commits: a word, or in a script written
 * without spaces between words, one character ([SpeechUnits]).
 *
 * @property text the unit as it is typed, never empty and without whitespace.
 * @property spaceBefore true when whitespace stood before it in the transcript.
 */
data class SpeechUnit(val text: String, val spaceBefore: Boolean)

/**
 * The one split and the one join of dictated text (pure; `SpeechUnitsTest`).
 *
 * Live text needs pieces that two recognition passes can agree on. Between spaces that is a word,
 * but Japanese, Chinese, Thai, Lao, Khmer and Burmese put none between words: a whole segment would
 * be one piece that changes with every pass. Finding their words needs a dictionary, and the
 * platform's (`java.text.BreakIterator`) differs between Android and the JVM, so the piece there is
 * a character with the marks that belong to it. A character is small, but a commit only needs the
 * text before it to be settled, not a word to be complete.
 *
 * [split] depends on the text alone, and [join] puts one space where there was whitespace. Hence
 * text in any other script, Korean included (it writes spaces), splits at whitespace only and joins
 * with single spaces. `split(join(units)) == units` up to the first unit's `spaceBefore`.
 */
object SpeechUnits {

    /**
     * Split at whitespace, then each part into its characters of a spaceless script and the runs of
     * everything else ("iPhoneを買った" → `iPhone`, `を`, `買`, `っ`, `た`).
     */
    fun split(text: String): List<SpeechUnit> {
        val units = ArrayList<SpeechUnit>()
        var start = -1 // where the open unit starts; -1 between units
        var spaceBefore = false
        var previous = 0
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val space = isSpace(cp)
            if (start >= 0 && (space || startsUnit(previous, cp))) {
                units += SpeechUnit(text.substring(start, i), spaceBefore)
                start = -1
                spaceBefore = false
            }
            if (space) {
                spaceBefore = true
            } else {
                if (start < 0) start = i
                // An attached mark leaves the character it belongs to as the one that decides.
                if (start == i || !attaches(cp) || cp in STACKERS) previous = cp
            }
            i += Character.charCount(cp)
        }
        if (start >= 0) units += SpeechUnit(text.substring(start), spaceBefore)
        return units
    }

    /**
     * The text of [units]: a space before each that had one, none before the first.
     *
     * Units taken from two passes can meet without a space where they would read, and split, as one
     * word ("A" committed, then "B" from a pass that heard "あB"). Those get a space too, so a count
     * of units stays true for the joined text.
     */
    fun join(units: List<SpeechUnit>): String {
        val out = StringBuilder()
        for (unit in units) {
            if (out.isNotEmpty() && (unit.spaceBefore || wouldFuse(out, unit.text))) out.append(' ')
            out.append(unit.text)
        }
        return out.toString()
    }

    /** True for a character of a script that has no spaces between words. */
    fun isSpaceless(unit: SpeechUnit): Boolean = isSpaceless(unit.text.codePointAt(0))

    /** True when [text] ends in a character of a spaceless script (its marks looked through). */
    fun endsSpaceless(text: CharSequence): Boolean = lastBase(text)?.let(::isSpaceless) ?: false

    /** True when [text] ends in a Chinese or Japanese character or mark. */
    fun endsCjk(text: CharSequence): Boolean = lastBase(text)?.let(::isCjk) ?: false

    /**
     * True when nothing stands between [before] and [after] although they are separate sentences or
     * clauses: both sides are Chinese or Japanese, or [before] ends in one of their marks, whose
     * own width is the space ("買う。50円"). Thai, Lao, Khmer and Burmese do put a space between
     * clauses, so they are not meant here.
     */
    fun meetWithoutSpace(before: CharSequence, after: String): Boolean {
        val last = lastBase(before) ?: return false
        if (!isCjk(last) || after.isEmpty()) return false
        return isCjk(after.codePointAt(0)) || !isLetterOrDigit(last)
    }

    /**
     * A letter or digit, by code point. The `Char` test fails for every character outside the basic
     * plane, rare Han among them; 〇 (zero) is a number that Unicode counts as neither. The further
     * Han planes are named because an older Android does not know all of their characters.
     */
    fun isLetterOrDigit(codePoint: Int): Boolean =
        Character.isLetterOrDigit(codePoint) || codePoint == IDEOGRAPHIC_ZERO || codePoint in HAN_PLANES

    /** A combining mark: part of the character before it, and no letter to Unicode. */
    fun isMark(codePoint: Int): Boolean = when (Character.getType(codePoint)) {
        Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt() -> true
        else -> false
    }

    private fun wouldFuse(before: CharSequence, after: String): Boolean =
        lastBase(before)?.let { !startsUnit(it, after.codePointAt(0)) } ?: false

    /** With no whitespace between them, does [cp] begin a new unit after the character [previous]? */
    private fun startsUnit(previous: Int, cp: Int): Boolean =
        !attaches(cp) && previous !in STACKERS && (isSpaceless(previous) || isSpaceless(cp))

    /**
     * The character at the end of [text] that decides, in [split], whether a new unit begins after
     * it: the last one that is not an attached mark. Marks that follow a space (or nothing) have no
     * such character; there [split] goes by the first of them, and so does this.
     */
    private fun lastBase(text: CharSequence): Int? {
        var firstMark: Int? = null
        var end = text.length
        while (end > 0) {
            val cp = Character.codePointBefore(text, end)
            if (firstMark != null && isSpace(cp)) return firstMark
            if (!attaches(cp) || cp in STACKERS) return cp
            firstMark = cp
            end -= Character.charCount(cp)
        }
        return firstMark
    }

    /**
     * Characters that are never a unit's start: marks (variation selectors are marks), the joiners,
     * and the three the font draws on the letter before them though Unicode calls them letters:
     * Thai and Lao AM (a mark and a vowel in one) and the halfwidth katakana voicing marks.
     */
    private fun attaches(cp: Int): Boolean =
        isMark(cp) || cp == ZWNJ || cp == ZWJ || cp == THAI_SARA_AM || cp == LAO_AM || cp in HALFWIDTH_VOICING

    /** `Char.isWhitespace`, not the regex `\s`: that is ASCII on the JVM and Unicode on Android. */
    private fun isSpace(cp: Int): Boolean = Character.isWhitespace(cp) || Character.isSpaceChar(cp)

    private fun isSpaceless(cp: Int): Boolean =
        cp >= FIRST_SPACELESS && cp != BAHT && cp != RIEL &&
            (inRanges(SOUTH_EAST_ASIAN, cp) || (isCjk(cp) && !isFullwidthAlphanumeric(cp)))

    private fun isCjk(cp: Int): Boolean = cp >= FIRST_SPACELESS && inRanges(CJK, cp)

    /** ＮＨＫ and １９ are words and numbers like their ASCII forms: one run, not single letters. */
    private fun isFullwidthAlphanumeric(cp: Int): Boolean = cp in 0xFF10..0xFF19 || cp in 0xFF21..0xFF3A || cp in 0xFF41..0xFF5A

    private fun inRanges(ranges: Array<IntRange>, cp: Int): Boolean = ranges.any { cp in it }

    private const val IDEOGRAPHIC_ZERO = 0x3007
    private val HAN_PLANES = 0x20000..0x3FFFF
    private const val ZWNJ = 0x200C
    private const val ZWJ = 0x200D
    private const val THAI_SARA_AM = 0x0E33
    private const val LAO_AM = 0x0EB3

    // Currency signs that Unicode keeps in the Thai and Khmer blocks: ฿100 is one unit like $100.
    private const val BAHT = 0x0E3F
    private const val RIEL = 0x17DB

    private val HALFWIDTH_VOICING = 0xFF9E..0xFF9F

    /** Burmese virama and Khmer coeng: the letter after one is written under the letter before it. */
    private val STACKERS = setOf(0x1039, 0x17D2)

    /** Below every range here: Latin, Greek, Cyrillic, Arabic and Indic text skips the tables. */
    private const val FIRST_SPACELESS = 0x0E00

    // Ranges rather than Character.UnicodeScript, whose tables grow with the Android version: the
    // same text must split alike on every device and in the tests. Punctuation that Latin text uses
    // too (… “ ”) is in none of them.

    private val SOUTH_EAST_ASIAN = arrayOf(
        0x0E00..0x0E7F, // Thai
        0x0E80..0x0EFF, // Lao
        0x1000..0x109F, // Myanmar
        0x1780..0x17FF, // Khmer
        0x19E0..0x19FF, // Khmer Symbols
        0xA9E0..0xA9FF, // Myanmar Extended-B
        0xAA60..0xAA7F, // Myanmar Extended-A
    )

    private val CJK = arrayOf(
        0x2E80..0x2FDF, // CJK and Kangxi radicals
        0x3001..0x303F, // CJK Symbols and Punctuation: 、 。 「 」 々 〇 (U+3000 is a space)
        0x3040..0x309F, // Hiragana, with the iteration marks ゝ ゞ
        0x30A0..0x30FF, // Katakana, with ・, the prolonged sound mark ー and ヽ ヾ
        0x31F0..0x31FF, // Katakana Phonetic Extensions
        0x3400..0x4DBF, // Han Extension A
        0x4E00..0x9FFF, // Han
        0xF900..0xFAFF, // CJK Compatibility Ideographs
        0xFE30..0xFE4F, // CJK Compatibility Forms (vertical punctuation)
        0xFF01..0xFF9F, // Fullwidth forms ， ！ ？ and halfwidth katakana; halfwidth Hangul follows
        0xFFE0..0xFFE6, // Fullwidth signs ￥ ￦
        0x1AFF0..0x1B16F, // Kana supplements and extensions
        HAN_PLANES, // Further Han extensions
    )
}
