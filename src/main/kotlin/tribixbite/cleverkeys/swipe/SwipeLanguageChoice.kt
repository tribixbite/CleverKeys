package tribixbite.cleverkeys.swipe

import java.util.Locale
import tribixbite.cleverkeys.swipe.ctc.CtcLanguageSupport

/**
 * Which language a swipe on a layout is decoded in.
 *
 * Tap typing merges the primary and the secondary dictionary, so it completes Russian words on a
 * ЙЦУКЕН board whichever of the two Russian is. A swipe is decoded in ONE language, chosen before
 * the decode, and that was always the primary: with English as the primary no English word can be
 * swiped on ЙЦУКЕН, so every swipe answered "No word found" (#31, discussion #9, 2026-12-30).
 * When the board's script is not one the primary is written in but is one the active secondary is
 * written in, the swipe is decoded in the secondary instead.
 *
 * Pure (no Android). The decision uses the layout's `script` attribute, as [SwipeEngineRouter]
 * does, and a table of the scripts languages are written in. An unknown layout script or language
 * changes nothing: the primary stays.
 */
object SwipeLanguageChoice {

    /**
     * @property language the language to decode in.
     * @property secondary the active secondary a decode may still merge; null once the swipe IS
     *   decoded in the secondary, since the primary has no word on that board to add.
     * @property usesSecondary true when [language] is the secondary, standing in for the primary.
     */
    data class Choice(val language: String, val secondary: String?, val usesSecondary: Boolean) {
        /**
         * Per-word language labels for a slate of [size] words, or null when the primary decoded
         * it. The suggestion pipeline judges an unlabelled slate by the primary language, which
         * would offer English `'s` forms of words that are not English.
         */
        fun labels(size: Int): List<String>? = if (usesSecondary) List(size) { language } else null
    }

    private const val LATIN = "latin"
    private const val CYRILLIC = "cyrillic"
    private const val ARABIC = "arabic"
    private const val DEVANAGARI = "devanagari"
    private const val BENGALI = "bengali"

    /**
     * Layout `script` attributes that name one writing system in several ways: the Persian and
     * Urdu boards declare their own names for the Arabic script.
     */
    private val SCRIPT_ALIASES = mapOf("persian" to ARABIC, "urdu" to ARABIC)

    /**
     * The script(s) each language is written in, by base subtag, in the spelling of the layouts'
     * `script` attribute. Covers every bundled dictionary, every published language pack and the
     * languages of the shipped non-Latin boards. A language absent here is unknown, never Latin.
     */
    private val SCRIPTS_OF: Map<String, Set<String>> = buildMap {
        fun put(script: String, vararg languages: String) {
            for (l in languages) this[l] = this[l].orEmpty() + script
        }
        put(
            LATIN,
            "af", "az", "bs", "ca", "cs", "cy", "da", "de", "en", "eo", "es", "et", "eu", "fi", "fil", "fo",
            "fr", "ga", "gd", "gl", "ha", "hr", "hu", "id", "ig", "is", "it", "jv", "la", "lb", "lt", "lv",
            "mg", "mi", "ms", "mt", "nb", "nl", "nn", "no", "oc", "pl", "pt", "ro", "sk", "sl", "so", "sq",
            "sr", "sv", "sw", "tl", "tr", "uz", "vi", "xh", "yo", "zu",
        )
        put(CYRILLIC, "be", "bg", "kk", "ky", "mk", "mn", "os", "ru", "sr", "tg", "tt", "uk")
        put(ARABIC, "ar", "ckb", "fa", "ps", "sd", "ug", "ur")
        put(DEVANAGARI, "hi", "mr", "ne", "sa")
        put(BENGALI, "as", "bn")
        put("armenian", "hy")
        put("georgian", "ka")
        put("greek", "el")
        put("gujarati", "gu")
        put("hangul", "ko")
        put("hebrew", "he", "iw", "yi")
        put("kannada", "kn")
        put("sinhala", "si")
        put("tamil", "ta")
    }

    /** True or false when both [language] and [layoutScript] are known, null otherwise. */
    private fun writtenIn(language: String, layoutScript: String): Boolean? =
        SCRIPTS_OF[CtcLanguageSupport.normalize(language)]?.contains(layoutScript)

    /**
     * @param layoutScript the layout's `script` attribute.
     * @param primary the language the dictionary is loaded for (a layout's own language binding
     *   already replaces it).
     * @param secondary the ACTIVE secondary (`Config.active_secondary_language`), null with
     *   Multi-Language off or on a layout with a language binding.
     */
    fun choose(layoutScript: String?, primary: String, secondary: String?): Choice {
        val asIs = Choice(primary, secondary, usesSecondary = false)
        if (secondary == null || layoutScript.isNullOrBlank()) return asIs
        val declared = layoutScript.trim().lowercase(Locale.ROOT)
        val script = SCRIPT_ALIASES[declared] ?: declared
        val switch = writtenIn(primary, script) == false && writtenIn(secondary, script) == true
        return if (switch) Choice(secondary, null, usesSecondary = true) else asIs
    }
}
