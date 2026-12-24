package tribixbite.cleverkeys

import java.text.Normalizer

/**
 * Utility for normalizing accented characters for dictionary lookup.
 *
 * The swipe decoders emit a 26-letter alphabet (a-z only). They cannot
 * distinguish between "café" and "cafe" - both produce identical swipe
 * trajectories. This normalizer strips diacritical marks to enable matching
 * NN output to canonical (accented) dictionary forms.
 *
 * ## Usage
 * ```kotlin
 * val normalizer = AccentNormalizer
 * normalizer.normalize("café")     // Returns "cafe"
 * normalizer.normalize("naïve")    // Returns "naive"
 * normalizer.normalize("señor")    // Returns "senor"
 * normalizer.normalize("München")  // Returns "munchen"
 * ```
 *
 * ## Algorithm
 * 1. Convert to lowercase
 * 2. Apply Unicode NFD normalization (decomposes characters)
 * 3. Remove combining diacritical marks (U+0300-U+036F)
 * 4. Handle special characters (ß → ss, ø → o, etc.)
 *
 * @since v1.2.0 - Multilanguage support
 */
object AccentNormalizer {

    // Combining diacritical marks (accents, umlauts, etc.) are U+0300 to U+036F, which covers
    // most Latin diacritics; step 3 of [normalize] drops exactly that range.
    private const val COMBINING_FIRST = '\u0300'
    private const val COMBINING_LAST = '\u036F'

    // Special character replacements that aren't handled by NFD
    private val SPECIAL_REPLACEMENTS = mapOf(
        'ß' to "ss",    // German sharp s
        'ø' to "o",     // Nordic slashed o
        'Ø' to "o",
        'ð' to "d",     // Icelandic eth
        'Ð' to "d",
        'þ' to "th",    // Icelandic thorn
        'Þ' to "th",
        'æ' to "ae",    // Ligature ae
        'Æ' to "ae",
        'œ' to "oe",    // Ligature oe
        'Œ' to "oe",
        'ł' to "l",     // Polish slashed l
        'Ł' to "l",
        'đ' to "d",     // Croatian/Vietnamese d with stroke
        'Đ' to "d",
        'ı' to "i",     // Turkish dotless i
        'ħ' to "h",     // Maltese h with stroke
        'Ħ' to "h"
    )

    /**
     * Normalize a word by removing diacritical marks.
     *
     * @param word The word to normalize (may contain accents)
     * @return Normalized form with accents stripped, lowercase
     */
    fun normalize(word: String): String {
        if (word.isEmpty()) return word

        // Final Fable audit M6 (2026-11-28): this runs once per dictionary word at load
        // (NormalizedPrefixIndex.addWord), and used to make 18 String.replace passes and a Regex
        // per word. An ASCII word has no special letter, NFD leaves it unchanged and it has no
        // combining mark, so it only needs lowercasing. AccentNormalizerTest pins the output
        // against the old regex implementation over the shipped word lists.
        if (word.all { it.code < 0x80 }) return word.lowercase()

        // Step 1: Handle special characters first. One pass is the same as one replace per
        // letter in turn: every replacement is ASCII, so none creates another special letter.
        val lower = word.lowercase()
        val result = StringBuilder(lower.length + 4)
        for (c in lower) {
            val replacement = SPECIAL_REPLACEMENTS[c]
            if (replacement != null) result.append(replacement) else result.append(c)
        }

        // Step 2: Apply NFD normalization (decomposes accented characters)
        // e.g., "é" (U+00E9) becomes "e" (U+0065) + "́" (U+0301)
        val normalized = Normalizer.normalize(result, Normalizer.Form.NFD)

        // Step 3: Remove combining diacritical marks
        val out = StringBuilder(normalized.length)
        for (c in normalized) if (c !in COMBINING_FIRST..COMBINING_LAST) out.append(c)
        return out.toString()
    }

    /**
     * Cyrillic letters that NFD splits into another letter plus a mark but that are letters of
     * their alphabets with a key of their own, away from that other letter: й (ru, uk, bg, …),
     * ї (uk), ў (be), ѓ and ќ (mk). A typed `и` beside `т` is a slip of the finger, not a `й` whose
     * breve was left out. `ё` is not one: it is a subkey of `е` and usually written `е`.
     */
    private const val DISTINCT_CYRILLIC = "йїўѓќЙЇЎЃЌ"

    /** Every letter with a one-letter base sits below this (Latin, Greek, Cyrillic, Vietnamese). */
    private const val BASE_TABLE_SIZE = 0x2000

    /** [baseLetter] results by code; 0 = not asked yet. Racing threads store the same value. */
    private val baseLetters = CharArray(BASE_TABLE_SIZE)

    /**
     * [letter] without its accent (`é` → `e`, `ø` → `o`, `ё` → `е`), or [letter] itself when it has
     * none, when its plain form is not one letter (`ß`, `æ`), or when it is one of
     * [DISTINCT_CYRILLIC]. An array read after the first time a letter is asked about.
     */
    fun baseLetter(letter: Char): Char {
        if (letter.code < 0x80 || letter.code >= BASE_TABLE_SIZE) return letter
        val known = baseLetters[letter.code]
        if (known.code != 0) return known
        val base = if (letter in DISTINCT_CYRILLIC) letter else normalize(letter.toString()).singleOrNull() ?: letter
        baseLetters[letter.code] = base
        return base
    }

    /**
     * True when [typed] is [letter] itself or [letter] without its accent (`e` for `é`, `o` for
     * `ø`; not `и` for `й`, see [baseLetter]). Both lowercase.
     */
    fun isLetterOrItsBase(typed: Char, letter: Char): Boolean =
        typed == letter || (letter.code >= 0x80 && baseLetter(letter) == typed)

    /**
     * Check if a word contains any accented characters.
     *
     * @param word The word to check
     * @return true if word differs from its normalized form
     */
    fun hasAccents(word: String): Boolean {
        return word != normalize(word)
    }

    /**
     * Normalize a word while preserving original case pattern.
     *
     * Useful for touch typing where user's capitalization should be preserved.
     *
     * @param word The word to normalize
     * @return Normalized form preserving original case pattern
     */
    fun normalizePreservingCase(word: String): String {
        if (word.isEmpty()) return word

        val normalized = normalize(word)

        // Detect case pattern
        val isAllUpper = word.all { !it.isLetter() || it.isUpperCase() }
        val isFirstUpper = word.firstOrNull()?.isUpperCase() == true

        return when {
            isAllUpper -> normalized.uppercase()
            isFirstUpper -> normalized.replaceFirstChar { it.uppercase() }
            else -> normalized
        }
    }

    /**
     * Build an accent mapping from a list of canonical words.
     *
     * Groups words by their normalized form. Words that normalize to the same
     * key can be looked up together (e.g., "schon" and "schön" both map to "schon").
     *
     * @param words List of canonical (accented) words with frequencies
     * @return Map of normalized form to list of (canonical, frequency) pairs
     */
    fun buildAccentMap(words: List<Pair<String, Int>>): Map<String, List<Pair<String, Int>>> {
        val accentMap = mutableMapOf<String, MutableList<Pair<String, Int>>>()

        for ((canonical, frequency) in words) {
            val normalized = normalize(canonical)
            accentMap.getOrPut(normalized) { mutableListOf() }
                .add(Pair(canonical, frequency))
        }

        // Sort each list by frequency (highest first) for quick best-match lookup
        for ((_, forms) in accentMap) {
            forms.sortByDescending { it.second }
        }

        return accentMap
    }

    /**
     * Get the best canonical form for a normalized word.
     *
     * When multiple accented forms map to the same normalized key,
     * returns the most frequent one.
     *
     * @param normalized The normalized (accent-stripped) word
     * @param accentMap The accent mapping from buildAccentMap()
     * @return Best canonical form, or null if not found
     */
    fun getBestCanonical(normalized: String, accentMap: Map<String, List<Pair<String, Int>>>): String? {
        val forms = accentMap[normalized] ?: return null
        return forms.firstOrNull()?.first
    }

    /**
     * Get all canonical forms for a normalized word.
     *
     * @param normalized The normalized (accent-stripped) word
     * @param accentMap The accent mapping from buildAccentMap()
     * @return List of canonical forms sorted by frequency, empty if not found
     */
    fun getAllCanonicals(normalized: String, accentMap: Map<String, List<Pair<String, Int>>>): List<String> {
        val forms = accentMap[normalized] ?: return emptyList()
        return forms.map { it.first }
    }
}
