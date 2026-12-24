package tribixbite.cleverkeys

/**
 * gh #130: pure decision logic for how the clipboard pane follows the active theme.
 *
 * The pane is inflated lazily and painted once (`applyRuntimeThemeColors`), so two
 * decisions govern whether the user ever sees the right colors:
 *
 *  1. [effectiveColor] — which color a programmatic read should use: for runtime themes
 *     (custom_/decorative_) the Theme object's color wins over the `?attr/` value the
 *     base XML style resolves to (runtime themes have no XML style, so the attr always
 *     resolves to the CleverKeysDark base — the "purple" of the report).
 *  2. [needsRebuild] — whether a cached pane, inflated + painted under a previous theme
 *     signature, must be dropped so the next open re-inflates under the current one.
 *     Without this the pane keeps the old theme, or the old font scale / display size /
 *     language ([InflationConfig]), until keyboard restart.
 *
 * Pure JVM on purpose: `ClipboardManager` is Android-bound (View inflation), so the
 * decision half lives here where `ClipboardPaneThemePolicyTest` can execute it — the
 * same seam split CustomSubLabelRenderingTest documents for the key-render paths.
 */
object ClipboardPaneThemePolicy {

    /**
     * The colors [tribixbite.cleverkeys.ClipboardManager.applyRuntimeThemeColors] paints —
     * a runtime theme's rendered identity for the pane. 0 means "theme doesn't define it".
     */
    data class RuntimeColors(
        val keyboardBackground: Int,
        val key: Int,
        val label: Int,
        val subLabel: Int,
        val activated: Int,
    )

    /**
     * The parts of the service's resource configuration that inflation bakes into the pane's
     * views: `sp` text sizes become pixels from [fontScale] and `dp` sizes from [densityDpi]
     * at inflate time, and the strings and layout direction come from [localeTags]. None of
     * them is re-read by an existing view, so a pane inflated before the user changed the
     * system font size, display size or language kept the old values until the IME process
     * restarted (todo item 4 finding, Saga 2026-10-28). Orientation and screen size are left
     * out on purpose: a rotation resizes the open pane in place (KeyboardReceiver.resizeOpenPane)
     * and must not cost its scroll and search state.
     */
    data class InflationConfig(
        val fontScale: Float,
        val densityDpi: Int,
        val localeTags: String,
    )

    /**
     * Everything that affects an inflated pane's look: the theme's name, the XML style
     * resource the pane was inflated under, for runtime themes the actual color values (so
     * editing the active custom theme's colors changes the signature even though the name
     * stays the same; [runtimeColors] is null for XML-style themes), and the resource
     * configuration it was inflated under ([inflation]).
     */
    data class ThemeSignature(
        val themeName: String,
        val themeResId: Int,
        val runtimeColors: RuntimeColors?,
        val inflation: InflationConfig,
    )

    /**
     * Whether a cached pane painted under [applied] must be rebuilt for [next].
     * Callers only ask while a pane is cached; an unknown (null) applied signature is
     * treated conservatively as "rebuild" — a wrongly-kept pane shows wrong colors,
     * a wrongly-dropped one only costs one re-inflation on next open.
     */
    fun needsRebuild(applied: ThemeSignature?, next: ThemeSignature): Boolean =
        applied != next

    /**
     * The color a programmatic read should use. For runtime themes a defined (non-zero)
     * runtime color wins; otherwise the XML-resolved attr value; otherwise [fallback].
     */
    fun effectiveColor(isRuntimeTheme: Boolean, runtimeColor: Int, xmlResolved: Int?, fallback: Int): Int =
        if (isRuntimeTheme && runtimeColor != 0) runtimeColor else (xmlResolved ?: fallback)

    /** What the tag panel draws with: its text, dimmed text, chip fill and section divider. */
    data class TagPanelColors(val label: Int, val subLabel: Int, val key: Int, val divider: Int)

    /**
     * The tag panel's colours: [runtime] (a runtime theme's, null for an XML theme) over what the
     * pane context's `?attr` colours resolve to. Under a runtime theme those are the dark base
     * style's, near-white on a light theme's background (audit 2026-12-24 M-40). The divider is
     * the text colour at 20%, so it shows on either.
     */
    fun tagPanelColors(runtime: RuntimeColors?, xmlLabel: Int?, xmlSubLabel: Int?, xmlKey: Int?): TagPanelColors {
        fun pick(runtimeColor: Int?, xml: Int?, fallback: Int) =
            effectiveColor(runtime != null, runtimeColor ?: 0, xml, fallback)
        val label = pick(runtime?.label, xmlLabel, 0xFFFFFFFF.toInt())
        return TagPanelColors(
            label = label,
            subLabel = pick(runtime?.subLabel, xmlSubLabel, 0x99FFFFFF.toInt()),
            key = pick(runtime?.key, xmlKey, 0xFF3A3A3A.toInt()),
            divider = (label and 0x00FFFFFF) or 0x33000000,
        )
    }

    /**
     * The filter icon's colour: [label] with no filter set; with one, the first of the theme's
     * [accents] (in preference order), then of [FILTER_FALLBACK_ACCENTS], that can be told from
     * the label as the icon is drawn on the search bar's [background] ([isDistinctFrom]) and read
     * on it
     * ([SuggestionBarPalette.MIN_CONTRAST]). When none reads, the distinct candidate with the most
     * contrast on the bar.
     *
     * Saga .83 / Pixel r39 (2026-11-30): the icon never showed a filter. It drew the theme's
     * `colorLabelActivated`, and every runtime theme (looks such as CleverKeys Aurora, the
     * decorative Cyberpunk / Electric Blue, custom ones) derives that from the label
     * (`Theme`: `pressedLabelColor ?: keyLabel`), as do some XML themes (white on white): "active"
     * and "normal" were one colour. A 0 accent is "undefined" and skipped.
     *
     * r40 (Saga .83, Note10+): accents that differed enough as opaque colours were still barely
     * visible, because the icon's strokes are partly transparent ([FILTER_ICON_ALPHA]): CleverKeys
     * Dark and Aurora moved 24-29 steps, Electric Blue's #3399FF fallback ~35. The difference is
     * now judged as drawn.
     */
    fun filterIconColor(hasFilters: Boolean, label: Int, accents: List<Int>, background: Int): Int {
        if (!hasFilters) return label
        val candidates = (accents.filter { it != 0 } + FILTER_FALLBACK_ACCENTS)
            .map { it or OPAQUE }
            .filter { isDistinctFrom(it, label, background) }
        return candidates.firstOrNull {
            SuggestionBarPalette.contrastRatio(it, background) >= SuggestionBarPalette.MIN_CONTRAST
        } ?: candidates.maxByOrNull { SuggestionBarPalette.contrastRatio(it, background) } ?: label
    }

    /**
     * Whether the icon tinted [a] can be told at a glance from the icon tinted [b], both drawn at
     * [FILTER_ICON_ALPHA] over the search bar's [background]: some RGB channel of the two drawn
     * colours differs by at least [MIN_DRAWN_STEP]. Aurora's lilac D9B8F3 against its label EDE7F2
     * is 47 steps opaque but 25 drawn (r40: "no change"), so it falls through to a fixed accent.
     */
    fun isDistinctFrom(a: Int, b: Int, background: Int): Boolean =
        intArrayOf(16, 8, 0).any { shift -> kotlin.math.abs(drawnChannel(a, background, shift) - drawnChannel(b, background, shift)) >= MIN_DRAWN_STEP }

    /** Channel [shift] of [color] drawn at [FILTER_ICON_ALPHA] over [background] (both opaque). */
    private fun drawnChannel(color: Int, background: Int, shift: Int): Float =
        FILTER_ICON_ALPHA * ((color ushr shift) and 0xFF) + (1f - FILTER_ICON_ALPHA) * ((background ushr shift) and 0xFF)

    /**
     * The alpha the filter icon's strokes are drawn with: `@android:drawable/ic_menu_sort_by_size`
     * is a partly transparent PNG and SRC_IN keeps that alpha. The lowest measured on a device
     * (Saga .83 r40, CleverKeys Dark; the Note10+ measured ~0.6).
     */
    const val FILTER_ICON_ALPHA = 0.54f

    /** The smallest step on screen [isDistinctFrom] counts as a different colour (r40: 24-35 read as none). */
    const val MIN_DRAWN_STEP = 48

    private const val OPAQUE = 0xFF000000.toInt()

    /**
     * Fixed accents for a theme with none of its own that works: the blue the icon always fell
     * back to, an amber, then white and black (one of them reads on any bar).
     */
    val FILTER_FALLBACK_ACCENTS: List<Int> = listOf(
        0xFF3399FF.toInt(), 0xFFFFB300.toInt(), 0xFFFFFFFF.toInt(), 0xFF000000.toInt(),
    )
}
