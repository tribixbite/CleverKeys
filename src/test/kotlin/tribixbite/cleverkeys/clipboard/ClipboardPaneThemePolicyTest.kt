package tribixbite.cleverkeys.clipboard

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import tribixbite.cleverkeys.ClipboardPaneThemePolicy
import tribixbite.cleverkeys.ClipboardPaneThemePolicy.InflationConfig
import tribixbite.cleverkeys.ClipboardPaneThemePolicy.RuntimeColors
import tribixbite.cleverkeys.ClipboardPaneThemePolicy.ThemeSignature

/**
 * gh #130: the pure color-resolution + pane-rebuild decisions the clipboard pane runs on.
 *
 * Companion to ClipboardPaneThemeInvalidationTest (which proves ClipboardManager.setConfig
 * actually consults these decisions) — here the decisions themselves are executed:
 *
 *  - effectiveColor: which color a programmatic read uses — runtime theme's value when
 *    active and defined, else the XML-resolved ?attr, else the fallback;
 *  - needsRebuild: when a cached pane painted under one theme signature must be dropped —
 *    including the name-unchanged case of EDITING the active custom theme's colors.
 */
class ClipboardPaneThemePolicyTest {

    private val purple = 0xFF6650A4.toInt() // the CleverKeysDark base — the report's "purple"
    private val userBg = 0xFF102030.toInt()
    private val userLabel = 0xFFEEDDCC.toInt()

    /** The resource configuration a pane is usually inflated under (font scale 1.0). */
    private val scale1 = InflationConfig(fontScale = 1.0f, densityDpi = 420, localeTags = "en-US")

    private fun colors(bg: Int = userBg, label: Int = userLabel) =
        RuntimeColors(keyboardBackground = bg, key = 0xFF223344.toInt(), label = label,
            subLabel = 0xFF99AABB.toInt(), activated = 0xFF33FF99.toInt())

    // ------------------------------------------------------------- effectiveColor

    @Test
    fun runtimeThemeColorBeatsTheBaseStyleAttr() {
        assertWithMessage(
            "#130's report: with a custom theme active, ?attr resolves to the base style " +
                "(purple) — the custom theme's own color must win"
        ).that(
            ClipboardPaneThemePolicy.effectiveColor(
                isRuntimeTheme = true, runtimeColor = userBg, xmlResolved = purple, fallback = 0
            )
        ).isEqualTo(userBg)
    }

    @Test
    fun undefinedRuntimeColorFallsBackToTheResolvedAttr() {
        // 0 = "the theme doesn't define this color" — the attr the pane inflated with stands.
        assertThat(
            ClipboardPaneThemePolicy.effectiveColor(
                isRuntimeTheme = true, runtimeColor = 0, xmlResolved = purple, fallback = 1
            )
        ).isEqualTo(purple)
    }

    @Test
    fun xmlStyleThemesIgnoreAnyStaleRuntimeColor() {
        // After switching custom -> built-in, a stale runtime color must never leak through.
        assertThat(
            ClipboardPaneThemePolicy.effectiveColor(
                isRuntimeTheme = false, runtimeColor = userBg, xmlResolved = purple, fallback = 1
            )
        ).isEqualTo(purple)
    }

    @Test
    fun unresolvableAttrLandsOnTheFallback() {
        assertThat(
            ClipboardPaneThemePolicy.effectiveColor(
                isRuntimeTheme = false, runtimeColor = 0, xmlResolved = null, fallback = purple
            )
        ).isEqualTo(purple)
    }

    // --------------------------------------------------------------- needsRebuild

    @Test
    fun unchangedSignatureKeepsTheCachedPane() {
        val sig = ThemeSignature("custom_abc", 0, colors(), scale1)
        assertWithMessage("re-propagating an unchanged config must not cost a re-inflation")
            .that(ClipboardPaneThemePolicy.needsRebuild(sig.copy(), sig)).isFalse()
    }

    @Test
    fun switchingThemesRebuilds() {
        val custom = ThemeSignature("custom_abc", 0, colors(), scale1)
        val dark = ThemeSignature("dark", 2131099999, null, scale1)
        assertThat(ClipboardPaneThemePolicy.needsRebuild(custom, dark)).isTrue()
        assertThat(ClipboardPaneThemePolicy.needsRebuild(dark, custom)).isTrue()
    }

    @Test
    fun editingTheActiveCustomThemesColorsRebuildsEvenThoughTheNameIsUnchanged() {
        val before = ThemeSignature("custom_abc", 0, colors(bg = userBg), scale1)
        val after = ThemeSignature("custom_abc", 0, colors(bg = 0xFF000000.toInt()), scale1)
        assertWithMessage(
            "editing the active custom theme keeps its name — only the color values " +
                "change, and that must still drop the cached pane"
        ).that(ClipboardPaneThemePolicy.needsRebuild(before, after)).isTrue()
    }

    @Test
    fun switchingBetweenTwoBuiltInStylesRebuilds() {
        val dark = ThemeSignature("dark", 100, null, scale1)
        val light = ThemeSignature("light", 101, null, scale1)
        assertThat(ClipboardPaneThemePolicy.needsRebuild(dark, light)).isTrue()
    }

    // ------------------------------------------- needsRebuild: resource configuration

    @Test
    fun fontScaleChangeRebuilds() {
        val before = ThemeSignature("dark", 100, null, scale1)
        val after = before.copy(inflation = scale1.copy(fontScale = 2.0f))
        assertWithMessage(
            "todo item 4: sp sizes are fixed at inflation — a new font scale must rebuild"
        ).that(ClipboardPaneThemePolicy.needsRebuild(before, after)).isTrue()
    }

    @Test
    fun densityChangeRebuilds() {
        val before = ThemeSignature("dark", 100, null, scale1)
        val after = before.copy(inflation = scale1.copy(densityDpi = 480))
        assertThat(ClipboardPaneThemePolicy.needsRebuild(before, after)).isTrue()
    }

    @Test
    fun localeChangeRebuilds() {
        val before = ThemeSignature("dark", 100, null, scale1)
        val after = before.copy(inflation = scale1.copy(localeTags = "de-DE"))
        assertWithMessage("the pane's strings are resolved at inflation")
            .that(ClipboardPaneThemePolicy.needsRebuild(before, after)).isTrue()
    }

    @Test
    fun unknownAppliedSignatureRebuildsConservatively() {
        // A pane exists but nothing recorded what painted it: wrongly keeping it shows
        // wrong colors; wrongly dropping it costs one re-inflation. Drop it.
        assertThat(
            ClipboardPaneThemePolicy.needsRebuild(null, ThemeSignature("dark", 100, null, scale1))
        ).isTrue()
    }

    // ─── The filter icon's tint (Saga .83 r39, 2026-11-30) ───

    /**
     * Saga .83 r39 (`g-2-pane.png`, `g-4-reopen-top.png`): with the To-dos status filter set the
     * filter icon drew the label colour, pixel for pixel as without one. CleverKeys Aurora is a
     * runtime look, and a runtime [tribixbite.cleverkeys.Theme] derives `activatedColor` from the
     * label (Theme.kt: `pressedLabelColor ?: keyLabel`), so "active" and "normal" were one colour.
     * A runtime theme's accent is its bar highlight (`suggestionHighConfidenceColor`). Aurora's
     * own (D9B8F3) is too close to its label once drawn (r40,
     * [theFilterTintDiffersFromTheLabelAsDrawnOnTheSearchBar]), so a custom theme's clearly
     * different accent stands in here.
     */
    @Test
    fun aRuntimeLookWhoseActivatedColourIsItsLabelTintsTheFilterWithItsAccent() {
        val label = 0xFFEDE7F2.toInt()
        val barHighlight = 0xFFFF6E40.toInt()
        val searchBar = 0xFF1D1924.toInt()

        val active = ClipboardPaneThemePolicy.filterIconColor(
            hasFilters = true, label = label, accents = listOf(label, barHighlight), background = searchBar,
        )

        assertWithMessage("a set filter must not draw the label colour").that(active).isNotEqualTo(label)
        assertThat(active).isEqualTo(barHighlight)
        assertThat(
            ClipboardPaneThemePolicy.filterIconColor(false, label, listOf(label, barHighlight), searchBar)
        ).isEqualTo(label)
    }

    /**
     * The icon as it is DRAWN: `ic_menu_sort_by_size` is a system PNG whose strokes are partly
     * transparent, and SRC_IN keeps that alpha, so the tint shows blended with the search bar.
     * Measured on devices (r40): CleverKeys Dark (132,125,143) → (156,149,167) on the Saga, 24
     * steps; Aurora 29 (Saga) and (132,162,162) → (92,151,151) (Note10+); Electric Blue
     * (0,137,173) → (31,102,173) (Note10+), which is #00D4FF and the #3399FF fallback at ~0.6 over
     * #001A33. All passed the opaque-colour check and read as "no change". The rule now judges the
     * blend at the icon's alpha and wants a clear step on screen.
     */
    @Test
    fun theFilterTintDiffersFromTheLabelAsDrawnOnTheSearchBar() {
        // (name, label, the theme's accents as the manager passes them, search bar colour)
        val themes = listOf(
            Triple("CleverKeys Aurora", 0xFFEDE7F2.toInt(), listOf(0xFFEDE7F2.toInt(), 0xFFD9B8F3.toInt())) to 0xFF1D1924.toInt(),
            Triple("CleverKeys Dark", 0xFFEDE7F2.toInt(), listOf(0xFFEDE7F2.toInt(), 0xFFD9B8F3.toInt())) to 0xFF2A2430.toInt(),
            Triple("Electric Blue", 0xFF00D4FF.toInt(), listOf(0xFF00D4FF.toInt(), 0xFF00F0FF.toInt())) to 0xFF001A33.toInt(),
        )
        for ((theme, bar) in themes) {
            val (name, label, accents) = theme
            val tint = ClipboardPaneThemePolicy.filterIconColor(true, label, accents, bar)
            val step = drawnStep(tint, label, bar, MEASURED_ICON_ALPHA)
            assertWithMessage("$name: the tint ${hex(tint)} against the label ${hex(label)} as drawn on ${hex(bar)}")
                .that(step).isAtLeast(CLEAR_STEP_ON_SCREEN)
            assertWithMessage("$name: readable on the bar")
                .that(tribixbite.cleverkeys.SuggestionBarPalette.contrastRatio(tint, bar))
                .isAtLeast(tribixbite.cleverkeys.SuggestionBarPalette.MIN_CONTRAST)
        }
    }

    /** The largest channel step between [a] and [b], each drawn at [alpha] over [bar]. */
    private fun drawnStep(a: Int, b: Int, bar: Int, alpha: Double): Int = intArrayOf(16, 8, 0).maxOf { shift ->
        fun drawn(c: Int) = alpha * ((c ushr shift) and 0xFF) + (1 - alpha) * ((bar ushr shift) and 0xFF)
        kotlin.math.abs(drawn(a) - drawn(b)).roundToIntCompat()
    }

    private fun Double.roundToIntCompat(): Int = kotlin.math.round(this).toInt()

    private fun hex(c: Int) = "#%06X".format(c and 0xFFFFFF)

    /** An XML theme with its own accent (Dark: #3399ff on a white label) keeps it. */
    @Test
    fun aThemesOwnDistinctAccentIsKept() {
        val label = 0xFFFFFFFF.toInt()
        val activated = 0xFF3399FF.toInt()
        assertThat(
            ClipboardPaneThemePolicy.filterIconColor(true, label, listOf(activated, label), 0xFF222222.toInt())
        ).isEqualTo(activated)
    }

    /**
     * No accent of the theme can be told from the label or read on the bar (themes whose
     * colorLabelActivated is the label, #ffffff on white text; an accent equal to the bar): a fixed
     * accent readable on the bar, never the label.
     */
    @Test
    fun withoutAUsableAccentTheFilterStillDiffersFromTheLabel() {
        val white = 0xFFFFFFFF.toInt()
        val dark = 0xFF202020.toInt()
        val sameAsBar = dark
        val color = ClipboardPaneThemePolicy.filterIconColor(true, white, listOf(white, sameAsBar, 0), dark)
        assertThat(color).isNotEqualTo(white)
        assertThat(tribixbite.cleverkeys.SuggestionBarPalette.contrastRatio(color, dark))
            .isAtLeast(tribixbite.cleverkeys.SuggestionBarPalette.MIN_CONTRAST)

        // A light bar whose label is black and the fallback blue unreadable: another fixed accent.
        val black = 0xFF000000.toInt()
        val blueBar = 0xFF3399FF.toInt()
        val onBlue = ClipboardPaneThemePolicy.filterIconColor(true, black, listOf(black), blueBar)
        assertThat(onBlue).isNotEqualTo(black)
        assertThat(onBlue).isNotEqualTo(blueBar)
    }

    /** The manager draws the filter icon through [ClipboardPaneThemePolicy.filterIconColor], with the bar highlight as an accent. */
    @Test
    fun theFilterIconIsTintedThroughThePolicyWithTheRuntimeAccent() {
        val src = tribixbite.cleverkeys.KotlinSourceScan.stripComments(
            java.io.File(tribixbite.cleverkeys.KotlinSourceScan.sourceRoot, "clipboard/ClipboardManager.kt").readText()
        )
        val tint = src.substringAfter("private fun updateFilterIconTint()").substringBefore("\n    }\n")
        assertThat(tint).contains("ClipboardPaneThemePolicy.filterIconColor(hasFilters, label, accents, searchBar)")
        assertThat(tint).contains("runtimeBarHighlight()")
        assertThat(src).contains("return theme.suggestionHighConfidenceColor")
    }

    private companion object {
        /** The lowest alpha measured on the icon's strokes (Saga .83 r40, CleverKeys Dark: ~0.54). */
        const val MEASURED_ICON_ALPHA = 0.54

        /** A step the devices' readers called clear; 24-35 (r40) read as no change. */
        const val CLEAR_STEP_ON_SCREEN = 40
    }

    // ------------------------------------------------------------- tagPanelColors

    /**
     * Audit 2026-12-24 M-40: the tag panel read only `?attr` colours, which under a runtime theme
     * are the dark base style's: near-white text on a light theme's background.
     */
    @Test
    fun theTagPanelUsesARuntimeThemesColoursOverTheBaseStyles() {
        val light = RuntimeColors(
            keyboardBackground = 0xFFFFFFFF.toInt(), key = 0xFFE0E0E0.toInt(), label = 0xFF111111.toInt(),
            subLabel = 0xFF555555.toInt(), activated = 0xFF0066CC.toInt(),
        )
        val dark = Triple(0xFFFFFFFF.toInt(), 0xFFCCCCCC.toInt(), 0xFF333333.toInt())
        val c = ClipboardPaneThemePolicy.tagPanelColors(light, dark.first, dark.second, dark.third)
        assertThat(c.label).isEqualTo(light.label)
        assertThat(c.subLabel).isEqualTo(light.subLabel)
        assertThat(c.key).isEqualTo(light.key)
        assertWithMessage("the divider is a faint line in the text's colour, visible on a light pane")
            .that(c.divider).isEqualTo(0x33111111)
    }

    @Test
    fun theTagPanelKeepsAnXmlThemesColoursAndTheFallbacks() {
        val xml = ClipboardPaneThemePolicy.tagPanelColors(null, 0xFFFFFFFF.toInt(), 0xFFCCCCCC.toInt(), 0xFF333333.toInt())
        assertThat(xml).isEqualTo(ClipboardPaneThemePolicy.TagPanelColors(
            0xFFFFFFFF.toInt(), 0xFFCCCCCC.toInt(), 0xFF333333.toInt(), 0x33FFFFFF))
        val none = ClipboardPaneThemePolicy.tagPanelColors(null, null, null, null)
        assertThat(none).isEqualTo(ClipboardPaneThemePolicy.TagPanelColors(
            0xFFFFFFFF.toInt(), 0x99FFFFFF.toInt(), 0xFF3A3A3A.toInt(), 0x33FFFFFF))
    }
}
