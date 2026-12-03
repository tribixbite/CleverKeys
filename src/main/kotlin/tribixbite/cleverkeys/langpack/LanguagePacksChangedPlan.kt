package tribixbite.cleverkeys.langpack

/**
 * What a language-packs broadcast reloads (`CleverKeysService.onLanguagePacksChanged`), decided
 * after the Config refresh re-resolved the active languages. Pure; extracted from the service so
 * the decision has a JVM test (pre-tag coverage audit 2026-12-02, `LanguagePacksChangedTest`).
 *
 * - The SECONDARY is reloaded here only when the refresh left it unchanged: a pack re-imported for
 *   the active secondary changes no resolution, so nothing else reloads it. A secondary that
 *   became available (a pack imported for a stored-but-missing secondary) or went away is a
 *   resolution change: the refresh's ActiveLanguageSync loads or drops it, and a reload here would
 *   load it twice.
 * - The PRIMARY is reloaded when its pack changed under the same language
 *   ([PrimaryPackStamp.primaryNeedsReload]); a language change reloads through ActiveLanguageSync.
 */
internal object LanguagePacksChangedPlan {

    /** The languages to reload; null = none. [stamp] is the primary stamp to keep (null = keep the old one). */
    data class Plan(val reloadSecondary: String?, val reloadPrimary: String?, val stamp: PrimaryPackStamp?)

    /**
     * @param secondaryBefore the active secondary before the refresh.
     * @param secondaryAfter the active secondary after it.
     * @param primary the active primary after it (null: no Config).
     * @param known the stamp of the primary dictionary last loaded.
     * @param now the stamp of [primary]'s installed pack now (null when [primary] is null).
     */
    fun plan(
        secondaryBefore: String?,
        secondaryAfter: String?,
        primary: String?,
        known: PrimaryPackStamp?,
        now: PrimaryPackStamp?,
    ): Plan = Plan(
        reloadSecondary = secondaryAfter?.takeIf { it == secondaryBefore },
        reloadPrimary = primary?.takeIf { now != null && PrimaryPackStamp.primaryNeedsReload(known, now) },
        stamp = now,
    )
}
