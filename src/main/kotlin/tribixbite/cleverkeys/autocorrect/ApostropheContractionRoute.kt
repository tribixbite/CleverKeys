package tribixbite.cleverkeys.autocorrect

/**
 * The correction of a word typed WITH an apostrophe into a contraction of EITHER active language
 * (D1 follow-up, 2026-12-02).
 *
 * ## The gap it closes
 *
 * [TypedApostropheGuard] lets a typed apostrophe word be corrected only into a contraction or
 * elision of an active language. `WordPredictor.autoCorrect` reaches one through the sweep of the
 * PRIMARY list, whose contraction keys are re-routed to their display form (`dont` → `don't`).
 * Two cases fell through with English and French both active:
 *
 *  - en + fr `dom't`: the sweep's winner is `dont`, but `dont` is a French word, so the typing
 *    mappings demote the English alias to PAIRED and the predictor's re-route declines it; the
 *    result `dont` has no apostrophe and the guard refuses it. fr + en `dom't`: `dont` is a native
 *    French list word and the English alias lives only in the secondary.
 *  - en + fr `c'esst`: `cest` is a key of the secondary (French) table only, which the primary
 *    sweep never visits.
 *
 * The typed apostrophe settles the reading the demotion protects against: a person who typed
 * `dom't` did not mean French *dont*.
 *
 * ## The rule
 *
 * [forms] is the typing mappings' REPLACE table of every active language, demoted keys included,
 * restricted to the keys the language's `contraction_frequencies_<lang>.json` attests (English 81,
 * French 5,406; `ContractionManager.crossLanguageApostropheForms`, built once per language change;
 * empty with one language active, where the primary sweep already covers its own keys). The
 * restriction is load-bearing: the full Italian table holds `lhome` → `l'home`, and en + it French
 * `l'homme` became `l'home` one deletion away (`WordIdentityMatrixTest`). A typed word with
 * exactly one apostrophe and letters on both sides is matched, in this order:
 *
 *  1. its apostrophe-free key exactly (`do'nt` → key `dont` → `don't`: only the apostrophe moved);
 *  2. ONE edit (deletion, adjacent swap, substitution, insertion; a–z) on one side of the
 *     apostrophe, the other side typed exactly as the contraction has it: `dom't` (suffix `t`
 *     intact, prefix `dom` → `don`), `c'esst` (prefix `c` intact, suffix `esst` → `est`).
 *
 * The first edit class with a hit decides; two different contractions there is no decision
 * (null). A key the [isDisabled] predicate rejects is skipped.
 *
 * ## Cost
 *
 * Lookups only, no iteration over a dictionary: for an edited side of m letters at most
 * 1 + m + (m − 1) + 26m + 26(m + 1) hash lookups (~300 for m = 6), each on a short String.
 * The caller runs it only when the typed word carries an apostrophe AND the ordinary pipeline
 * left it as typed or returned a form the guard would refuse; every other keystroke pays one
 * `indexOf` check in the caller.
 *
 * Pure JVM (no Android types).
 */
object ApostropheContractionRoute {

    private fun isApostrophe(c: Char): Boolean = c == '\'' || c == '’'

    /**
     * The display form (lowercase, as the table spells it) [lowerTyped] corrects to, or null.
     *
     * @param lowerTyped the typed word, lowercase, apostrophe as typed (`'` or `’`).
     * @param forms apostrophe-free key → display form of every active language's REPLACE entry.
     * @param isDisabled a key the user disabled in Dictionary Manager (never a target).
     */
    fun find(lowerTyped: String, forms: Map<String, String>, isDisabled: (String) -> Boolean): String? {
        if (forms.isEmpty()) return null
        val at = lowerTyped.indexOfFirst(::isApostrophe)
        if (at <= 0 || at == lowerTyped.length - 1 || at != lowerTyped.indexOfLast(::isApostrophe)) return null
        val prefix = lowerTyped.substring(0, at)
        val suffix = lowerTyped.substring(at + 1)
        if (!prefix.all { it.isLetter() } || !suffix.all { it.isLetter() }) return null

        // 1. Only the apostrophe is misplaced.
        val exact = prefix + suffix
        forms[exact]?.let { display -> if (shape(display) != null && !isDisabled(exact)) return display }

        // 2. One edit on one side, the other side intact. Classes in order of how certain a typo
        // they are; the first class with a hit decides.
        for (edit in EDIT_CLASSES) {
            var hit: String? = null
            var ambiguous = false
            fun consider(key: String, editedPrefix: Boolean) {
                val display = forms[key] ?: return
                val parts = shape(display) ?: return
                // The side that was not edited must be the contraction's, exactly.
                val intactMatches = if (editedPrefix) parts.second == suffix else parts.first == prefix
                if (!intactMatches || isDisabled(key)) return
                if (hit == null) hit = display else if (hit != display) ambiguous = true
            }
            edit(prefix) { edited -> consider(edited + suffix, editedPrefix = true) }
            edit(suffix) { edited -> consider(prefix + edited, editedPrefix = false) }
            if (ambiguous) return null
            if (hit != null) return hit
        }
        return null
    }

    /** A display form's two sides of its one apostrophe, or null when it has not exactly one. */
    private fun shape(display: String): Pair<String, String>? {
        val at = display.indexOfFirst(::isApostrophe)
        if (at < 0 || at != display.indexOfLast(::isApostrophe)) return null
        return display.substring(0, at) to display.substring(at + 1)
    }

    private const val LETTERS = "abcdefghijklmnopqrstuvwxyz"

    /** One edit of a side, each variant handed to the callback (an empty result is skipped). */
    private val EDIT_CLASSES: List<(String, (String) -> Unit) -> Unit> = listOf(
        // Deletion: an extra key (`esst` → `est`).
        { s, out -> if (s.length > 1) for (i in s.indices) out(s.removeRange(i, i + 1)) },
        // Adjacent swap (`nto` → `not`).
        { s, out ->
            for (i in 0 until s.length - 1) {
                if (s[i] == s[i + 1]) continue
                val c = s.toCharArray()
                c[i] = s[i + 1]; c[i + 1] = s[i]
                out(String(c))
            }
        },
        // Substitution: a wrong key (`dom` → `don`).
        { s, out ->
            for (i in s.indices) for (l in LETTERS) {
                if (l == s[i]) continue
                val c = s.toCharArray()
                c[i] = l
                out(String(c))
            }
        },
        // Insertion: a missed key (`cst` → `cest`).
        { s, out ->
            for (i in 0..s.length) for (l in LETTERS) {
                out(StringBuilder(s.length + 1).append(s, 0, i).append(l).append(s, i, s.length).toString())
            }
        },
    )
}
