package tribixbite.cleverkeys

/**
 * French and Italian elision as a RULE (multilingual lookup audit A.4, 2026-11-30): a closed set of
 * clitics, one apostrophe, then a word of the language that begins with a vowel or `h`
 * (`l'école`, `qu'à`, `s'y`, `dell'anno`, `un'altra`, `c'è`).
 *
 * The shipped tables (`contractions_fr.json`, `contraction_pairs_fr.json`, the Italian pair) hold
 * 25,578 + 471 French and 22,238 + 154 Italian forms, but they cannot hold every elision of every
 * word, and they spell some forms one way only (`l'oeil`, not `l'œil`; `qu'a`, not `qu'à`). A form
 * outside them was treated as a typo and swept by autocorrect (`qu'à` → `qua`), and an elision
 * typed without its accent (`l'ecole`) became the bare `ecole`. This object only parses; the
 * predictor decides whether the remainder is a word ([WordPredictor.elisionReading]).
 *
 * Pure JVM (no Android types), so the parsing rules are pinned in `runPureTests`.
 */
object ElisionRule {

    /**
     * Each language's elided clitics, lowercase, without the apostrophe. French: the articles and
     * pronouns `l d j n m t s c`, `qu` and its compounds `jusqu lorsqu puisqu quoiqu`. Italian: the
     * articles and articulated prepositions `l un dell all nell sull dall`, the demonstratives
     * `quell quest`, `c` (`c'è`) and `d` (`d'oro`).
     */
    private val CLITICS: Map<String, Set<String>> = mapOf(
        "fr" to setOf("l", "d", "j", "n", "m", "t", "s", "c", "qu", "jusqu", "lorsqu", "puisqu", "quoiqu"),
        "it" to setOf("l", "un", "dell", "all", "nell", "sull", "dall", "quell", "quest", "c", "d"),
    )

    /**
     * One-letter words an elision can end in. The bundled French and Italian lists hold NO
     * one-letter word (measured 2026-11-30: `à`, `a`, `y`, `è` are absent), so these cannot be
     * looked up: fr `qu'à`, `jusqu'à`, `s'y`, `n'y`, `l'a`; it `c'è`.
     */
    private val ONE_LETTER_WORDS: Map<String, Set<String>> = mapOf(
        "fr" to setOf("a", "à", "y"),
        "it" to setOf("è"),
    )

    /** The straight and the typographic apostrophe; the typed one is kept in every rewrite. */
    private const val APOSTROPHES = "'’"

    /** A typed elision cut at its apostrophe; [prefix] is the clitic plus that apostrophe, as typed. */
    data class Parts(val prefix: String, val clitic: String, val remainder: String)

    /** Languages (base subtags) with an elision rule. */
    val languages: Set<String> get() = CLITICS.keys

    /**
     * [word] as an elision of [language] (a base subtag such as `fr`), or null: exactly one
     * apostrophe, a clitic of the language's set before it (any case), and after it a letters-only
     * remainder that begins with a vowel, `y` or `h` once accents are removed (`à`, `œil`, `homme`).
     */
    fun split(word: String, language: String): Parts? {
        val clitics = CLITICS[language] ?: return null
        val at = word.indexOfFirst { it in APOSTROPHES }
        if (at <= 0 || at != word.indexOfLast { it in APOSTROPHES }) return null
        val clitic = word.substring(0, at)
        val remainder = word.substring(at + 1)
        if (clitic.lowercase() !in clitics) return null
        if (remainder.isEmpty() || !remainder.all { it.isLetter() }) return null
        if (!startsElidable(remainder)) return null
        return Parts(word.substring(0, at + 1), clitic.lowercase(), remainder)
    }

    /**
     * [remainder] is one of [language]'s one-letter words the bundled list cannot hold
     * ([ONE_LETTER_WORDS]); the predictor counts it as a word of that language.
     */
    fun isOneLetterWord(remainder: String, language: String): Boolean =
        remainder.lowercase() in (ONE_LETTER_WORDS[language] ?: emptySet())

    /** The remainder's first letter, accents removed, is a vowel, `y` or `h` (`œ` and `æ` count). */
    private fun startsElidable(remainder: String): Boolean {
        val first = AccentNormalizer.normalize(remainder.substring(0, 1)).firstOrNull() ?: return false
        return first in "aeiouyh"
    }
}
