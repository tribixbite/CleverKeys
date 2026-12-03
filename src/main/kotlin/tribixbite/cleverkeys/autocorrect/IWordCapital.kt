package tribixbite.cleverkeys.autocorrect

/**
 * Issue #72's English I-word capital (`i` → `I`, `i'm` → `I'm`), only while English is one of the
 * user's languages (2026-12-02).
 *
 * The re-casing ran for every language, so with only Italian active the article `i` (`i libri`)
 * became `I` on space, on the bar and on a swipe commit. The same rule as autocorrect's targets
 * ([CorrectionTargets]): an English rule never reaches a user who has not enabled English. An
 * unknown language set (empty: no predictor loaded yet) keeps the old behaviour
 * ([CorrectionLanguages.englishActive]).
 *
 * Pure: no Android imports.
 */
object IWordCapital {

    /** The English I-words, lowercase. */
    val WORDS: Set<String> = setOf("i", "i'm", "i'll", "i'd", "i've")

    /**
     * [word] with its first letter capitalised when it is an English I-word, the setting is on
     * ([enabled]) and English is active ([languages]); otherwise [word] unchanged.
     */
    fun apply(word: String, enabled: Boolean, languages: Set<String>): String {
        if (!enabled || word.lowercase() !in WORDS) return word
        if (!CorrectionLanguages.englishActive(languages)) return word
        return word.replaceFirstChar { it.uppercaseChar() }
    }
}
