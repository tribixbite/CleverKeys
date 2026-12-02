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
 * 3999) and its lower-case tail is empty or an ordinal suffix, and
 *  - a bare numeral or an ordinal with a head of two or more capitals (`XIX`, `IVe`, `IIde`,
 *    `IVth`, `XXIst`) matches in every language;
 *  - a ONE-capital head is a sentence-start capital far more often than a numeral (pre-tag audit
 *    P2, 2026-12-02: `Mst`, `Lrd`, `Ver`, `Ith`, `Cde` were never corrected), so it matches only
 *    as the French ordinals of `I`, `V` and `X` (`Ier`, `Ire`, `Ière`, `Ve`, `Vème`, `Xe`) and
 *    only while French is active. `Vth` / `Xth` are kept out: English writes them with digits
 *    (`5th`), and `Ith` is a typo of `It`. `Le`, `Ce`, `De`, `Me` are words, not ordinals.
 *
 * A lone `I`, `V` or `X` is left to the existing rules (`I` is the pronoun). Lower-case words
 * and every other Title-case word (`mix`, `Vie`, `Xix`) never match: only deliberate capitals do.
 * An all-caps valid numeral that is also a typo (`LIV` for `LIVE`) is kept as typed: in capitals
 * it is as likely the numeral (54, `Leo XIV`), and no clean rule separates the two.
 *
 * Pure: no Android imports.
 */
object RomanNumeralWord {

    /** Standard Roman numerals 1..3999; the empty string matches the regex, so callers check length. */
    private val NUMERAL = Regex("M{0,3}(CM|CD|D?C{0,3})(XC|XL|L?X{0,3})(IX|IV|V?I{0,3})")

    /**
     * Ordinal endings written after a numeral of two or more capitals: French `e`, `er`, `re`,
     * `ère`, `ème` (and the unaccented `eme`, `ere`), `de`/`nd` (second); English `st`, `nd`,
     * `rd`, `th`.
     */
    private val ORDINAL_SUFFIXES = setOf("e", "er", "re", "ère", "ere", "ème", "eme", "de", "nd", "st", "rd", "th")

    /** French ordinals of a one-capital numeral: `I` is premier / première, `V` and `X` take `e`. */
    private val ONE_CAPITAL_FRENCH_ORDINALS: Map<Char, Set<String>> = mapOf(
        'I' to setOf("er", "re", "ère", "ere"),
        'V' to setOf("e", "ème", "eme"),
        'X' to setOf("e", "ème", "eme"),
    )

    /**
     * True when [word] is an upper-case Roman numeral or a Roman ordinal (`XIX`, `IVe`, `IVth`;
     * `Ier`, `Ve` only while French is active).
     *
     * @param languages the active languages as base subtags ([CorrectionLanguages.of]); empty is
     *   "not known" and reads as French active, the behaviour before languages were consulted.
     */
    fun matches(word: String, languages: Set<String> = emptySet()): Boolean {
        val headEnd = word.indexOfFirst { !it.isUpperCase() }.let { if (it < 0) word.length else it }
        val head = word.substring(0, headEnd)
        val tail = word.substring(headEnd)
        if (head.isEmpty() || !NUMERAL.matches(head)) return false
        if (head.length >= 2) return tail.isEmpty() || tail in ORDINAL_SUFFIXES
        // One capital: a French ordinal of I, V or X, and only for a French user.
        if (languages.isNotEmpty() && "fr" !in languages) return false
        return ONE_CAPITAL_FRENCH_ORDINALS[head[0]]?.contains(tail) == true
    }
}
