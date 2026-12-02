package tribixbite.cleverkeys.autocorrect

/**
 * An upper-case Roman numeral, alone or as an ordinal, is typed on purpose and is never a typo
 * for autocorrect to fix (2026-12-01).
 *
 * French writes centuries and ordinals as `XIXe`, `IVe`, `Ier`, `IIe` (siècle, arrondissement);
 * English as `IVth`; every language writes `XIV`, `XIX`. The r47 Pixel round found French-only
 * `IVe` + space committing `Vie`: it survived before only because the French list held the junk
 * entry `ive` (web text's English I've, dropped in `f3b74626f`), not because anything understood
 * the numeral. A numeral of letters (`XIX` → `SIX` is one edit) is just as exposed.
 *
 * The rule: the word's upper-case head is a VALID Roman numeral (standard subtractive form, 1 to
 * 3999) and its lower-case tail is empty or an ordinal suffix. A bare numeral needs two letters,
 * so a lone `I`, `V` or `X` is left to the existing rules (`I` is the pronoun). Lower-case or
 * Title-case words (`mix`, `Vie`) never match: only the deliberate capitals do.
 *
 * Pure: no Android imports.
 */
object RomanNumeralWord {

    /** Standard Roman numerals 1..3999; the empty string matches the regex, so callers check length. */
    private val NUMERAL = Regex("M{0,3}(CM|CD|D?C{0,3})(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})")

    /**
     * Ordinal endings written after a Roman numeral: French `e`, `er`, `re`, `ère`, `ème` (and the
     * unaccented `eme`, `ere`), `de`/`nd` (second); English `st`, `nd`, `rd`, `th`.
     */
    private val ORDINAL_SUFFIXES = setOf("e", "er", "re", "ère", "ere", "ème", "eme", "de", "nd", "st", "rd", "th")

    /** True when [word] is an upper-case Roman numeral or a Roman ordinal (`XIX`, `IVe`, `Ier`, `IVth`). */
    fun matches(word: String): Boolean {
        val headEnd = word.indexOfFirst { !it.isUpperCase() }.let { if (it < 0) word.length else it }
        val head = word.substring(0, headEnd)
        val tail = word.substring(headEnd)
        if (head.isEmpty() || !NUMERAL.matches(head)) return false
        return if (tail.isEmpty()) head.length >= 2 else tail in ORDINAL_SUFFIXES
    }
}
