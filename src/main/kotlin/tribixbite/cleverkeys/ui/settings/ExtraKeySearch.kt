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
     * English search terms of the extra key [keyName] besides its titles: the id itself (shown on
     * every row, e.g. `accent_macron_below`) and the id read as words ("accent macron below"), so a
     * search for an accent's name finds it whatever glyph its title starts with.
     */
    fun keywords(keyName: String): List<String> =
        listOf(keyName, keyName.replace('_', ' ').trim()).distinct()
}
