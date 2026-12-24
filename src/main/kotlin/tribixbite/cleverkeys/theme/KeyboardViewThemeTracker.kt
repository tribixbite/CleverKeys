package tribixbite.cleverkeys.theme

import tribixbite.cleverkeys.prefs.ConfigSnapshot

/**
 * What one keyboard view's colours were built from. Two stamps are equal exactly when a view
 * inflated now would draw the same colours as the view that carries the older stamp.
 */
data class KeyboardViewThemeStamp(
    /** The style id `Config.theme` resolved to (0 = config not loaded yet). */
    val styleId: Int,
    /** The EFFECTIVE theme name (`Config.themeName`, after per-layout bindings). */
    val themeName: String,
    /**
     * Runtime (`custom_` / `decorative_`) and Monet themes: the colours ThemeProvider holds for
     * [themeName] — `null` when that theme no longer exists (the view falls back). Monet styles
     * read the system palette, which a new wallpaper changes under the same style id and name
     * (audit 2026-12-24 M-42). Always null for the other XML themes, whose colours come from the
     * style [styleId] names.
     */
    val runtimeColors: KeyboardColorScheme?,
    /**
     * Runtime themes only: what besides the colours the view is built from — the resolved
     * [ThemeSpec] of a version-2 custom theme or an embedded layout theme (geometry, hints,
     * preview), so an edit that changes only those still re-inflates. Null otherwise.
     */
    val runtimeAppearance: Any? = null,
) {
    companion object {
        /**
         * Stamp the theme a view inflated now would use. [runtimeColors] is consulted only for
         * runtime theme names (`ThemeProvider.getColorScheme`, an in-memory lookup) and the Monet
         * ones (there it reads the system palette's colour resources).
         */
        fun of(
            styleId: Int,
            themeName: String,
            runtimeAppearance: (String) -> Any? = { null },
            runtimeColors: (String) -> KeyboardColorScheme?,
        ): KeyboardViewThemeStamp {
            val runtime = ConfigSnapshot.isRuntimeThemeName(themeName)
            return KeyboardViewThemeStamp(
                styleId = styleId,
                themeName = themeName,
                runtimeColors = if (runtime || themeName in MonetSeedScheme.THEME_NAMES) runtimeColors(themeName) else null,
                runtimeAppearance = if (runtime) runtimeAppearance(themeName) else null,
            )
        }
    }
}

/**
 * Decides when the IME's keyboard view must be re-inflated because its theme changed
 * (Pixel 2026-10-25).
 *
 * The keyboard view bakes its colours in at inflation, so every appearance change needs a new
 * view. Style id and theme name changes reach `CleverKeysService.onThemeChanged` through
 * `ConfigurationManager`; an EDIT of a custom theme changes neither (the store is another prefs
 * file), so the stamp also carries the displayed runtime theme's colours. The service:
 *  - stamps every keyboard view in `inflate_view` ([onKeyboardViewInflated]);
 *  - on `ACTION_THEME_CHANGED` rebuilds at once only while the keyboard is shown and the view
 *    is stale ([shouldRebuildOnThemeBroadcast]) — a hidden keyboard waits;
 *  - in `onStartInputView` rebuilds whatever is stale ([shouldRebuildOnShow]).
 * No theme-version counter is needed and nothing is rebuilt when the displayed colours did not
 * change (a save of another theme, a broadcast after `onThemeChanged` already re-inflated).
 */
class KeyboardViewThemeTracker(private val currentStamp: () -> KeyboardViewThemeStamp) {

    /** The stamp of the keyboard view currently in use; null before the first inflation. */
    private var viewStamp: KeyboardViewThemeStamp? = null

    /** Record what the keyboard view that was just inflated is built from. */
    fun onKeyboardViewInflated() {
        viewStamp = currentStamp()
    }

    /** True when a view inflated now would differ from the current one. */
    fun isViewStale(): Boolean {
        val now = currentStamp()
        return now.styleId != 0 && now != viewStamp
    }

    /**
     * `ACTION_THEME_CHANGED`, after the config refresh: rebuild now? Hidden → false; the next
     * [shouldRebuildOnShow] sees the same staleness, so nothing has to be remembered.
     * [forced] (the "Restart keyboard" button) forgets the view's stamp, so the view is stale
     * whatever its colours: rebuilt now when shown, else by the next [shouldRebuildOnShow].
     */
    fun shouldRebuildOnThemeBroadcast(inputViewShown: Boolean, forced: Boolean = false): Boolean {
        if (forced) viewStamp = null
        return inputViewShown && isViewStale()
    }

    /** `onStartInputView`: rebuild before showing? */
    fun shouldRebuildOnShow(): Boolean = isViewStale()
}
