package tribixbite.cleverkeys.ui.settings

/**
 * Settings search over the Extra Keys catalogue (pure, unit-tested in `runPureTests`).
 *
 * Every extra key is a search entry of its own (Saga device finding 2026-11-29: "macron below"
 * and "ring below", the GH #187 dead keys, found nothing — the only Extra Keys entry was the
 * screen itself). A result opens Extra Keys with [EXTRA_FOCUS_KEY] set to the key's id: the
 * screen filters to that id and highlights the row, so the user lands on the checkbox they
 * searched for.
 *
 * Kept out of `ExtraKeysPreference` (an Android Preference subclass): its companion would class-
 * load the Android outer type under pure JVM tests.
 */
internal object ExtraKeySearch {

    /** Intent extra of `ExtraKeysConfigActivity`: the key id to filter to and highlight. */
    const val EXTRA_FOCUS_KEY = "tribixbite.cleverkeys.extra_keys.FOCUS_KEY"

    /**
     * English search terms of the extra key [keyName] besides its titles: the id itself (e.g.
     * `accent_macron_below`, the name layouts and custom extra keys use; rows no longer show it,
     * Saga r34) and the id read as words ("accent macron below"), so a search for an accent's name
     * finds it whatever glyph its title starts with.
     */
    fun keywords(keyName: String): List<String> =
        listOf(keyName, keyName.replace('_', ' ').trim()).distinct()

    /**
     * The text the Extra Keys search box opens with for a Settings result's [focusKey]: the title
     * its row shows ([titleOf], `ExtraKeysPreference.keyTitle` in the UI language), never the
     * internal id (Saga r33, 2026-11-29: the box read `accent_macron`, `f12_placeholder`). Empty
     * without a focus key.
     */
    fun initialQuery(focusKey: String?, titleOf: (String) -> String): String =
        focusKey?.let(titleOf).orEmpty()

    /**
     * Whether [keyName]'s row is the one a Settings result opened the screen for, outlined while
     * the search box still holds that result's [initialQuery]. Once the user edits the box the
     * outline goes, as before.
     */
    fun isFocusRow(keyName: String, focusKey: String?, query: String, titleOf: (String) -> String): Boolean =
        focusKey != null && keyName == focusKey && query == initialQuery(focusKey, titleOf)

    /**
     * The extra keys the search box shows for [query]: all of [keys] for a blank query, else those
     * whose id, title ([titleOf]) or description ([descriptionOf]) contains it, ignoring case.
     */
    fun filter(
        keys: Iterable<String>,
        query: String,
        titleOf: (String) -> String,
        descriptionOf: (String) -> String?,
    ): List<String> =
        if (query.isBlank()) keys.toList()
        else keys.filter { keyName ->
            keyName.contains(query, ignoreCase = true) ||
                titleOf(keyName).contains(query, ignoreCase = true) ||
                descriptionOf(keyName)?.contains(query, ignoreCase = true) == true
        }
}
