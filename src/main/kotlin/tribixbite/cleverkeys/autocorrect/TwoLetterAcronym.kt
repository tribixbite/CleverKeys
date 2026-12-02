package tribixbite.cleverkeys.autocorrect

/**
 * A two-letter word typed in capitals (`NT`, `TV`, `UK`, `HD`) is an acronym typed on purpose and
 * is never a typo for autocorrect to fix (2026-12-01).
 *
 * The r47 Saga .83 round: `NT` + space committed `NE` in French and Italian, `MT` in Portuguese,
 * `NY` in Spanish, and `N'T` in English (the contraction key `nt`). The four non-English results
 * appeared when the junk entry `nt` (web text's English n't) left those lists in `f3b74626f`: the
 * list word, not any rule, had kept the acronym. At two letters every other two-letter word is
 * one edit away, so a correction is a guess, while two capitals in a row are a deliberate act
 * (Shift twice, or caps lock).
 *
 * Longer all-caps words are left to autocorrect on purpose: `TEH` → `THE` is the classic typo a
 * caps-lock typist relies on it for. A lone capital (`I`, `A`) and Title case (`Nt`) never match.
 *
 * Pure: no Android imports.
 */
object TwoLetterAcronym {

    /** True when [word] is exactly two letters, both upper case. */
    fun matches(word: String): Boolean =
        word.length == 2 && word.all { it.isLetter() && it.isUpperCase() }
}
