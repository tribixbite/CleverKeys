package tribixbite.cleverkeys.swipe

import tribixbite.cleverkeys.KeyboardData
import tribixbite.cleverkeys.swipe.ctc.CtcLanguageSupport
import tribixbite.cleverkeys.swipe.ctc.CtcScriptSupport

/** Pure diagnosis behind the Settings swipe-engine fallback card (ARC-086). */
object SwipeEngineFallback {
    data class LayoutFacts(
        val displayName: String,
        val script: String?,
        /** Emission-alphabet letters absent from centre (tap) key values. */
        val missingCentreLetters: String,
        /** Missing centre letters that do exist on a corner/subkey. */
        val cornerOnlyLetters: String,
        /**
         * The language the layout is bound to (Layout Manager, GH #186/#61), or null when it
         * follows the primary. A bound layout is typed — and swiped — in this language only.
         */
        val boundLanguage: String? = null,
    )

    enum class LayoutReason {
        SCRIPT_NOT_ROUTED,
        LETTERS_CORNER_ONLY,
        ALPHABET_INCOMPLETE,
    }

    data class LayoutFinding(
        val layout: LayoutFacts,
        val reason: LayoutReason,
        val lettersForDisplay: String,
    )

    data class Diagnosis(
        /** The primary language is unserved and some layout (or the default board) is typed in it. */
        val languageFallback: Boolean,
        val layoutFindings: List<LayoutFinding>,
        /** Languages CTC does not serve that a layout is bound to (distinct, primary excluded). */
        val boundLanguageFallbacks: List<String> = emptyList(),
    ) {
        val hasAny: Boolean
            get() = languageFallback || layoutFindings.isNotEmpty() || boundLanguageFallbacks.isNotEmpty()
    }

    /**
     * Diagnose the same ordered gates production dispatch uses. A language failure suppresses
     * layout details because changing the board cannot make an unserved language CTC-capable.
     *
     * Each layout is judged in the language it is typed in: its [LayoutFacts.boundLanguage], else
     * [language] (the primary). The swipe path does the same: `InputCoordinator.performCtcSwipeTyping`
     * asks for the dictionary's current language, which a bound layout sets (Saga r32, 2026-11-29:
     * a ЙЦУКЕН board bound to Russian was reported as missing a–z under an English primary while
     * CTC served it). The primary's own fallback is reported only while some layout follows it.
     */
    fun diagnose(
        mode: SwipeEngineRouter.Mode,
        language: String?,
        layouts: List<LayoutFacts>,
    ): Diagnosis {
        if (mode == SwipeEngineRouter.Mode.GEOMETRIC) return Diagnosis(false, emptyList())
        val primaryInUse = layouts.isEmpty() || layouts.any { it.boundLanguage == null }
        val primaryServed = CtcLanguageSupport.isSupported(language)
        val boundUnserved = layouts.mapNotNull { it.boundLanguage }
            .distinct()
            .filter { !CtcLanguageSupport.isSupported(it) && !(primaryInUse && it == language) }

        val findings = layouts.mapNotNull { layout ->
            // An unserved language is the whole reason for its layouts; the board is irrelevant.
            if (!CtcLanguageSupport.isSupported(layout.boundLanguage ?: language)) return@mapNotNull null
            if (!CtcScriptSupport.isRoutableScript(layout.script)) {
                return@mapNotNull LayoutFinding(layout, LayoutReason.SCRIPT_NOT_ROUTED, "")
            }
            if (layout.missingCentreLetters.isEmpty()) return@mapNotNull null
            val missing = layout.missingCentreLetters.toSet()
            val cornerOnly = layout.cornerOnlyLetters.toSet()
            if (missing.isNotEmpty() && missing.all { it in cornerOnly }) {
                LayoutFinding(
                    layout,
                    LayoutReason.LETTERS_CORNER_ONLY,
                    formatLetters(layout.missingCentreLetters),
                )
            } else {
                LayoutFinding(
                    layout,
                    LayoutReason.ALPHABET_INCOMPLETE,
                    formatLetters(layout.missingCentreLetters),
                )
            }
        }
        return Diagnosis(primaryInUse && !primaryServed, findings, boundUnserved)
    }

    /**
     * Measure [KeyboardData] using the same centre-value definition as CtcEngineAdapter.
     *
     * @param language the language the layout is typed in: its binding, else the primary
     * @param unnamedName display name used when the layout has no (or a blank) `name`; callers
     *   with a Context pass the localized `R.string.swipe_engine_fallback_unnamed_layout`, which
     *   keeps this object free of Android resources and pure-JVM testable.
     * @param boundLanguage the layout's language binding, recorded on the facts (null = primary)
     */
    fun factsFor(
        layout: KeyboardData,
        language: String?,
        unnamedName: String,
        boundLanguage: String? = null,
    ): LayoutFacts {
        val alphabet = CtcScriptSupport.alphabetFor(language).toSet()
        val centres = HashSet<Char>()
        val corners = HashSet<Char>()
        for (row in layout.rows) {
            for (key in row.keys) {
                KeyLetter.centreLetterOf(key.keys.getOrNull(0))?.let(centres::add)
                for (i in 1 until key.keys.size) {
                    KeyLetter.centreLetterOf(key.keys[i])?.let(corners::add)
                }
            }
        }
        val missing = alphabet.filterNot { it in centres }.sorted()
        return LayoutFacts(
            displayName = layout.name?.takeIf { it.isNotBlank() } ?: unnamedName,
            script = layout.script,
            missingCentreLetters = missing.joinToString(""),
            cornerOnlyLetters = missing.filter { it in corners }.joinToString(""),
            boundLanguage = boundLanguage,
        )
    }

    /**
     * [diagnose] over the configured layouts, each paired with its language binding (null =
     * follows [primaryLanguage]), as `LayoutsPreference.loadLayoutsWithBindings` reads them: each
     * board is measured against the alphabet of the language it is typed in. An unbound board the
     * primary is not written in is swiped in [secondaryLanguage] when that one fits
     * ([SwipeLanguageChoice], the swipe path's own rule), so it is judged as if bound to it.
     *
     * @param secondaryLanguage the active secondary, null when there is none
     */
    fun diagnoseBoards(
        mode: SwipeEngineRouter.Mode,
        primaryLanguage: String?,
        boards: List<Pair<KeyboardData, String?>>,
        unnamedName: String,
        secondaryLanguage: String? = null,
    ): Diagnosis = diagnose(
        mode,
        primaryLanguage,
        boards.map { (layout, bound) ->
            val own = bound ?: primaryLanguage
                ?.let { SwipeLanguageChoice.choose(layout.script, it, secondaryLanguage) }
                ?.takeIf { it.usesSecondary }?.language
            factsFor(layout, own ?: primaryLanguage, unnamedName, own)
        },
    )

    private fun formatLetters(raw: String): String {
        val letters = raw.toSet().sorted()
        if (letters.isEmpty()) return ""
        val shown = letters.take(8).joinToString(", ")
        return if (letters.size > 8) "$shown…" else shown
    }
}
