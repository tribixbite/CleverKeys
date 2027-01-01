package tribixbite.cleverkeys.stt

import tribixbite.cleverkeys.langpack.LanguagePackSwap

/**
 * The user's choice of voice pack, by PACK ID, per language (docs/specs/voice-input.md "Choosing
 * between installed packs"). Pure: no Android type, no engine name. A pack is named only by the id
 * in its manifest, so a pack for any engine can be chosen.
 *
 * [byLanguage] maps a language as the pack manifests spell it (`en`, `de`) to the id of the pack
 * chosen for it. [fallback] is the pack chosen last; it is used only for a language NO installed
 * pack lists, where every pack is a stand-in and the rule before was "the first by name".
 *
 * A choice never has to be valid: an id that is not installed, or whose pack does not list the
 * language, is passed over by [select] and the rule without a choice applies.
 */
data class VoicePackChoice(
    val byLanguage: Map<String, String> = emptyMap(),
    val fallback: String? = null,
) {
    /** Nothing chosen: every language follows the rule without a choice. */
    val isEmpty: Boolean get() = byLanguage.isEmpty() && fallback == null

    /**
     * This choice after the user picked the pack of [manifest]: it is chosen for every language it
     * lists (choices for other languages are kept) and becomes the [fallback].
     */
    fun choosing(manifest: VoicePackManifest): VoicePackChoice =
        VoicePackChoice(byLanguage + manifest.languages.associateWith { manifest.id }, manifest.id)

    /** This choice with nothing pointing at pack [id] (the pack was removed). */
    fun without(id: String): VoicePackChoice =
        VoicePackChoice(byLanguage.filterValues { it != id }, fallback.takeIf { it != id })

    /**
     * The pack to use for [language] (`en`, `en-US`, `de_DE`, …) among [packs], the installed
     * packs this build can run, in their listing order (by name).
     *
     *  - Some packs list the language: the one chosen for it when it is among them, else the
     *    first. A pack chosen for another language, or the [fallback], never takes a language
     *    it does not list away from a pack that lists it.
     *  - No pack lists it: the [fallback] when it is installed, else the first pack (a model for
     *    another language still beats none, as before).
     *
     * Null only when [packs] is empty.
     */
    fun select(packs: List<VoicePackManager.InstalledPack>, language: String?): VoicePackManager.InstalledPack? {
        val listed = normalize(language)?.let { selectListed(packs, it) }
        return listed ?: packs.firstOrNull { it.manifest.id == fallback } ?: packs.firstOrNull()
    }

    /** The pack for [language] exactly as a manifest spells it; null when no pack lists it. */
    private fun selectListed(packs: List<VoicePackManager.InstalledPack>, language: String): VoicePackManager.InstalledPack? {
        val serving = packs.filter { language in it.manifest.languages }
        val chosen = byLanguage[language]
        return serving.firstOrNull { it.manifest.id == chosen } ?: serving.firstOrNull()
    }

    /**
     * What the pack list shows for one pack: [inUseFor] are its languages that another installed
     * pack lists too and for which this pack is the one used; [canChoose] is true when another
     * pack is used for one of those shared languages, so picking this one changes something.
     * A pack that shares no language with another has neither (nothing to choose, nothing shown).
     */
    data class Usage(val inUseFor: List<String>, val canChoose: Boolean)

    /** [Usage] of every pack in [packs] (the list [select] takes), by pack id. */
    fun usage(packs: List<VoicePackManager.InstalledPack>): Map<String, Usage> = packs.associate { pack ->
        val shared = pack.manifest.languages.filter { language -> packs.count { language in it.manifest.languages } > 1 }
        val (own, others) = shared.partition { selectListed(packs, it) == pack }
        pack.manifest.id to Usage(inUseFor = own, canChoose = others.isNotEmpty())
    }

    /**
     * The stored form: `language=id` entries joined by commas, sorted, the fallback under
     * [FALLBACK_KEY] (`de=de-x,en=en-y,*=en-y`). Empty for an empty choice.
     */
    fun encode(): String {
        val entries = byLanguage.toSortedMap().map { (language, id) -> "$language$ASSIGN$id" }
        return (entries + listOfNotNull(fallback?.let { "$FALLBACK_KEY$ASSIGN$it" })).joinToString(SEPARATOR)
    }

    companion object {
        /** Nothing chosen. */
        val EMPTY = VoicePackChoice()

        /** The key of the [fallback] entry in the stored form. */
        const val FALLBACK_KEY = "*"

        private const val ASSIGN = "="
        private const val SEPARATOR = ","

        /** Longest stored form read; anything longer is not something this class wrote. */
        const val MAX_ENCODED_CHARS = 4096

        /** A language as a manifest may spell it (`VoicePackManifest` accepts the same shape). */
        private val LANGUAGE = Regex("^[a-z]{2,3}(?:-[a-z0-9]{2,8})?$")

        /**
         * The language part of a locale tag, lower case (`en-US`, `en_US` → `en`), as the pack
         * manifests list languages. Null for null or blank.
         */
        fun normalize(language: String?): String? =
            language?.lowercase()?.substringBefore('-')?.substringBefore('_')?.takeIf { it.isNotBlank() }

        /**
         * Read a stored form. Never throws: an entry that is not `language=id` with a valid
         * language and a valid pack id is dropped, so a damaged or hand-edited value can at worst
         * lose the choice, never name a path or break the keyboard.
         */
        fun decode(text: String?): VoicePackChoice {
            if (text.isNullOrEmpty() || text.length > MAX_ENCODED_CHARS) return EMPTY
            val byLanguage = LinkedHashMap<String, String>()
            var fallback: String? = null
            for (entry in text.split(SEPARATOR)) {
                val key = entry.substringBefore(ASSIGN, missingDelimiterValue = "")
                val id = entry.substringAfter(ASSIGN, missingDelimiterValue = "")
                if (!LanguagePackSwap.VALID_PACK_CODE.matches(id)) continue
                when {
                    key == FALLBACK_KEY -> fallback = id
                    LANGUAGE.matches(key) -> byLanguage[key] = id
                }
            }
            return VoicePackChoice(byLanguage, fallback)
        }
    }
}

/**
 * Where the [VoicePackChoice] is kept. [VoicePackManager] reads it for every
 * [VoicePackManager.activePack] and writes it when the user picks a pack or removes a chosen one;
 * the app keeps it in the settings file (`VoicePacks`), tests in memory.
 */
interface VoicePackChoiceStore {
    /** The stored choice; [VoicePackChoice.EMPTY] when none was made. */
    fun load(): VoicePackChoice

    fun save(choice: VoicePackChoice)

    /** A choice that lives as long as this object (tests, and a manager built without a store). */
    class InMemory(@Volatile private var choice: VoicePackChoice = VoicePackChoice.EMPTY) : VoicePackChoiceStore {
        override fun load(): VoicePackChoice = choice
        override fun save(choice: VoicePackChoice) {
            this.choice = choice
        }
    }
}
