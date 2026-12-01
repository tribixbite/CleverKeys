package tribixbite.cleverkeys

/**
 * THE combined-dictionary predicate: "is this word a word of the user's active dictionaries right
 * now?" (maintainer decisions D2/D5, 2026-11-29). Pure JVM; the production instance lives in
 * `WordPredictor` (`isInCombinedDictionary`), which owns the lexicons and evaluates it LIVE on
 * every call, so a dictionary removed and added back counts again at once.
 *
 * One predicate, two kinds of consumer, never anything else:
 *
 * | Gate | Consumer | Rule |
 * |---|---|---|
 * | WRITE (D5, learn time) | vocabulary usage (`WordPredictor.recordContextCommit` → `PersonalizationEngine`), context LM n-grams (`ContextModel.recordCommit` / its rollback), selection adaptation (`SuggestionHandler` → `UserAdaptationManager`), swipe corrections (`SuggestionHandler.recordSwipeCorrection`) | a usage is recorded only for a word that [isKnown]; an n-gram only when EVERY word in it [isKnown] |
 * | USE (D2, suggestion time) | completions' learned boosts, autocorrect's typed-word check, next-word (the predicted word AND the context words of a learned pair/triple), swipe rescoring evidence, the add-to-dictionary prompt | learned data about a word counts only while the word [isKnown]; the slates themselves come from the dictionaries |
 *
 * Stored learned data is NEVER deleted, pruned or rewritten because a word is not known (maintainer,
 * 2026-11-29: "if the user accidentally or purposefully temporarily removes a large custom
 * dictionary all related learning would be lost as soon as anything is typed. and browsing learned
 * data should never hide anything"). The typo purge that used to delete such n-grams is gone; the
 * Browse screens, exports and backups show everything stored.
 *
 * ## The combined dictionary ([isKnownWord], supplied by `WordPredictor`)
 *
 * 1. the PRIMARY language's lexicon map: the bundled dictionary with the user's custom words
 *    (`custom_words_<lang>`) and the Android UserDictionary merged in, and the contraction alias
 *    keys (`dont`); keyed through the existing lookup fold (lowercase, ArabicScriptFold for
 *    fa/ckb; `groß` matches a list that spells `gross`);
 * 2. the tracked custom/user-word set;
 * 3. the loaded SECONDARY (bilingual) lexicon, by one of its exact spellings (`école`, not
 *    `ecole`: the same test as `WordPredictor.isInDictionary`);
 *
 * minus the words the user DISABLED in that language (a custom or user-dictionary word overrides
 * a disable of the same word, as `WordPredictor.isWordDisabled` already decides for the slates).
 *
 * ## Token rules (here, so every consumer agrees)
 *
 * - case is folded: `Hello`, `HELLO` and `hello` are one word;
 * - the typographic apostrophe `’` is the ASCII `'`;
 * - an apostrophe form is known when it, its apostrophe-free alias key (`don't` → `dont`, how
 *   every bundled dictionary stores contractions and elisions: `c'est` → `cest`) or, for a
 *   possessive, its base (`git's` → `git`) is;
 * - a hyphenated compound is known when the whole token or EVERY non-empty part is
 *   (`well-known`); a misspelled part makes it unknown;
 * - nothing else: a number (`123`), an unaccented spelling of an accented primary word (`cafe`
 *   beside `café`) or a word of no active language is not known.
 *
 * ## Not loaded yet
 *
 * While no lexicon is loaded nothing is known, so nothing is learned (fail closed: the maintainer's
 * rule is "do not learn a word that is not in the dictionary", and an unloaded dictionary proves
 * nothing either way). The load takes about a second after the keyboard starts.
 *
 * @param isKnownWord combined-dictionary membership for one lowercase, apostrophe-normalised token
 */
class LearnableWordPolicy(private val isKnownWord: (String) -> Boolean) {
    companion object {
        /** Lowercase, trim, and fold the typographic apostrophe onto the ASCII one. */
        internal fun normalize(word: String): String =
            word.trim().lowercase().replace('’', '\'')
    }

    /** Is [word] in the combined dictionary right now (see the class doc)? */
    fun isKnown(word: String): Boolean {
        val w = normalize(word)
        if (w.isEmpty()) return false
        if (isKnownToken(w)) return true
        if ('-' !in w) return false
        val parts = w.split('-').filter { it.isNotEmpty() }
        return parts.isNotEmpty() && parts.all { isKnownToken(it) }
    }

    /**
     * May [word] be recorded into a learned store (the WRITE gate, D5)? Exactly [isKnown]: the
     * same answer the USE gate gives, so what is learned is what can later be used.
     */
    fun isLearnable(word: String): Boolean = isKnown(word)

    /** One hyphen-free token: lexicon membership plus the apostrophe forms. */
    private fun isKnownToken(w: String): Boolean {
        if (isKnownWord(w)) return true
        if ('\'' !in w) return false
        // Contraction alias key ("don't" -> "dont") — the lexicon stores the apostrophe-free form.
        if (isKnownWord(w.replace("'", ""))) return true
        // Possessive of a known base ("git's" -> "git").
        return w.endsWith("'s") && w.length > 2 && isKnownWord(w.dropLast(2))
    }
}
