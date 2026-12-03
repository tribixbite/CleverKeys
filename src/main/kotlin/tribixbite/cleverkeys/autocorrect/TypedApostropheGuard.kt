package tribixbite.cleverkeys.autocorrect

/**
 * A word the user typed WITH an apostrophe is never rewritten into a different word, and never
 * loses its apostrophe (2026-12-01).
 *
 * The reports, from `WordIdentityMatrixTest`'s table over the shipped lists: with only French
 * active, `i'm` + space committed `ibm` and `can't` committed `tant`; with only English active,
 * `c'est` committed `best`, `qu'il` `quill`, `j'ai` `jai` and `l'homme` `homme`. The typed word is
 * a contraction or elision of a language that is not active, so it is in no table
 * ([SpaceCommitResolver]'s `isKnownContraction` is false) and `WordPredictor.autoCorrect` reads
 * it as a typo: its candidates are the apostrophe-free list words, so the result is either the
 * word minus its apostrophe (`jai`) or a neighbour of that (`best`). Neither is what a person who
 * went to the apostrophe key meant. Typing the apostrophe is deliberate; the word is left exactly
 * as typed.
 *
 * What a correction of an apostrophe word may still do, because the apostrophe survives and the
 * result is a word the keyboard knows:
 *
 *  1. become a contraction or elision of an ACTIVE language: `dom't` → `don't`, `c'esst` →
 *     `c'est`, `do'nt` → `don't`, and the accent put back on an elision (`l'ecole` → `l'école`,
 *     `l'universita` → `l'università`);
 *  2. where the typing language has the `'s` possessive (English), have its possessive BASE
 *     corrected with the suffix kept verbatim (`embeer's` → `ember's`, `teh's` → `the's`):
 *     `WordPredictor.autoCorrect` step 1.6 corrects the text before a final `'s` or `'` exactly
 *     as it would correct that text typed alone, and re-appends the suffix. In any other
 *     language a final `'s` is not a possessive, and that step turned French-only `she's` into
 *     `se's` and `geht's` into `gent's`; there the word stands.
 *
 * Everything else is refused and the typed word stands. Known residue of rule 2: with English
 * as the typing language a foreign `'s` word whose base is not a list word has its base corrected
 * like any unknown possessive (`geht's` → `get's`); the apostrophe and suffix are kept, and the
 * base typed alone would be corrected the same way. A typo of a contraction whose apostrophe-free
 * key is a WORD of the other active language is no longer turned into that word (en + fr `dom't`
 * was `dont`, French *whose*); since 2026-12-02 it is repaired instead, as is a typo of a
 * contraction of the SECONDARY language (`c'esst` with English primary), by
 * [ApostropheContractionRoute] in `WordPredictor.autoCorrect` (rule 1's target, reached).
 *
 * A typed word without an apostrophe is not this guard's business (`dont` → `don't`, `cest` →
 * `c'est`, `teh` → `the` are decided by autocorrect as before), nor is a typed contraction of an
 * active language, which the resolver keeps before autocorrect is asked.
 *
 * Pure: no Android imports.
 */
object TypedApostropheGuard {

    /** The straight and the typographic apostrophe; a word may be typed with either. */
    private fun isApostrophe(c: Char): Boolean = c == '\'' || c == '’'

    /** [word] carries an apostrophe (`'` or `’`). */
    fun hasApostrophe(word: String): Boolean = word.any(::isApostrophe)

    /**
     * May [corrected] replace the typed word [typed]? True for every typed word without an
     * apostrophe; for one with an apostrophe only under the two rules of the class doc.
     *
     * @param possessiveLanguage the typing language forms possessives with `'s` (English): rule 2
     *   applies. False refuses a possessive-base correction as well.
     * @param isKnownContraction the resolver's predicate: a contraction or elision of an active
     *   language in its apostrophe form (`SuggestionHandler.typedFormIsKnownContraction`).
     */
    fun allows(
        typed: String,
        corrected: String,
        possessiveLanguage: Boolean,
        isKnownContraction: (String) -> Boolean,
    ): Boolean {
        if (!hasApostrophe(typed)) return true
        if (!hasApostrophe(corrected)) return false
        if (isKnownContraction(corrected)) return true
        return possessiveLanguage && isPossessiveBaseCorrection(typed, corrected)
    }

    /**
     * [corrected] is [typed] with only the text before its final possessive suffix changed: both
     * end in the same `'s` / `’s` / bare apostrophe, taken from the LAST apostrophe on (the shape
     * `WordPredictor.autoCorrect` step 1.6 produces; it re-appends the typed suffix verbatim).
     */
    private fun isPossessiveBaseCorrection(typed: String, corrected: String): Boolean {
        val typedAt = typed.indexOfLast(::isApostrophe)
        val correctedAt = corrected.indexOfLast(::isApostrophe)
        val suffix = typed.substring(typedAt + 1)
        if (suffix.isNotEmpty() && !suffix.equals("s", ignoreCase = true)) return false
        return typed.substring(typedAt).equals(corrected.substring(correctedAt), ignoreCase = true)
    }
}
