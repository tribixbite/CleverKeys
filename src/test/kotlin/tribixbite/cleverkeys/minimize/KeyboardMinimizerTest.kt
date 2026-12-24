package tribixbite.cleverkeys.minimize

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import tribixbite.cleverkeys.KeyValue
import tribixbite.cleverkeys.customization.CommandRegistry

/**
 * gh #175: which view the input window shows while the keyboard is minimized.
 * Views are plain strings here; the state machine is generic over the view type.
 */
class KeyboardMinimizerTest {

    private val shown = mutableListOf<String>()
    private var created = 0
    private val minimizer = KeyboardMinimizer<String>(
        show = { shown += it },
        createMinimized = { created++; "mini" },
    )

    @Test
    fun minimizeShowsTheMinimizedView_andExpandRestoresTheLastFullView() {
        minimizer.resolve("full")
        minimizer.minimize(MinimizedStyle.FAB) {}
        assertThat(minimizer.style).isEqualTo(MinimizedStyle.FAB)
        assertThat(shown).containsExactly("mini")

        minimizer.expand()
        assertThat(minimizer.style).isNull()
        assertThat(shown).containsExactly("mini", "full").inOrder()
    }

    @Test
    fun aViewTheKeyboardShowsWhileMinimized_isRememberedButTheMinimizedViewStays() {
        minimizer.resolve("full")
        minimizer.minimize(MinimizedStyle.BAR) {}
        // e.g. onStartInputView re-shows the prediction container, or a theme change inflates
        assertThat(minimizer.resolve("full2")).isEqualTo("mini")
        minimizer.expand()
        assertThat(shown.last()).isEqualTo("full2")
    }

    @Test
    fun hidingTheKeyboardResets_soItsNextShowIsFullSize() {
        minimizer.resolve("full")
        minimizer.minimize(MinimizedStyle.FAB) {}
        minimizer.reset()
        assertThat(minimizer.resolve("full")).isEqualTo("full")
    }

    /**
     * Hiding while minimized must put the full keyboard back in the input window. Clearing only
     * the style left the bar/button as the live view with style == null, so a tap on it
     * (expand) did nothing until the next onStartInputView (popover/palette audit, 2026-10-08).
     */
    @Test
    fun aResetWhileMinimized_showsTheFullKeyboardAgain() {
        minimizer.resolve("full")
        minimizer.minimize(MinimizedStyle.BAR) {}
        minimizer.reset()

        assertThat(minimizer.style).isNull()
        assertThat(shown.last()).isEqualTo("full")
    }

    @Test
    fun aResetWhenNotMinimized_showsNothing() {
        minimizer.resolve("full")
        minimizer.reset()
        assertThat(shown).isEmpty()
    }

    @Test
    fun theMinimizedViewIsCreatedOnce_andRestyledEachTime() {
        val styled = mutableListOf<MinimizedStyle>()
        minimizer.resolve("full")
        minimizer.minimize(MinimizedStyle.BAR) { styled += MinimizedStyle.BAR }
        minimizer.expand()
        minimizer.minimize(MinimizedStyle.FAB) { styled += MinimizedStyle.FAB }
        assertThat(created).isEqualTo(1)
        assertThat(styled).containsExactly(MinimizedStyle.BAR, MinimizedStyle.FAB).inOrder()
        // Showing the minimized view itself is not mistaken for a new full view.
        assertThat(minimizer.resolve("mini")).isEqualTo("mini")
        minimizer.expand()
        assertThat(shown.last()).isEqualTo("full")
    }

    @Test
    fun nothingToComeBackTo_minimizeIsIgnored() {
        minimizer.minimize(MinimizedStyle.FAB) {}
        assertThat(minimizer.style).isNull()
        assertThat(shown).isEmpty()
    }

    @Test
    fun expandWhenNotMinimizedIsANoOp() {
        minimizer.resolve("full")
        minimizer.expand()
        assertThat(shown).isEmpty()
    }

    // ---- FAB side (FabSidePolicy) and insets (MinimizedInsets), audit 2026-10-08 ----

    private val arabic = java.util.Locale.forLanguageTag("ar")
    private val english = java.util.Locale.ENGLISH
    private fun isRtlLocale(locale: java.util.Locale) = locale.language in setOf("ar", "fa", "he", "iw", "ur")

    @Test
    fun theButtonGoesLeftWhenAnyOfTheThreeSourcesIsRtl() {
        fun rtl(service: Boolean, system: java.util.Locale?, app: java.util.Locale?) =
            FabSidePolicy.isRtl(service, { system }, { app }, ::isRtlLocale)
        assertThat(rtl(service = true, system = english, app = english)).isTrue()
        // Saga 2026-10-07: system Arabic, but the app (no Arabic translation) resolved LTR.
        assertThat(rtl(service = false, system = arabic, app = null)).isTrue()
        // Per-app Persian locale while the system and service stay LTR.
        assertThat(rtl(service = false, system = english, app = java.util.Locale.forLanguageTag("fa"))).isTrue()
        assertThat(rtl(service = false, system = english, app = english)).isFalse()
        assertThat(rtl(service = false, system = null, app = null)).isFalse()
    }

    @Test
    fun theLocaleSourcesAreReadLazily_inOrder() {
        val read = mutableListOf<String>()
        val result = FabSidePolicy.isRtl(
            serviceRtl = false,
            systemLocale = { read += "system"; arabic },
            appLocale = { read += "app"; english },
            localeIsRtl = ::isRtlLocale,
        )
        assertThat(result).isTrue()
        assertThat(read).containsExactly("system")
        read.clear()
        FabSidePolicy.isRtl(true, { read += "system"; null }, { read += "app"; null }, ::isRtlLocale)
        assertThat(read).isEmpty()
    }

    @Test
    fun onlyAnAttachedFab_changesTheInsets() {
        var heightReads = 0
        val height = { heightReads++; 2400 }
        assertThat(MinimizedInsets.plan(MinimizedStyle.FAB, attached = true, height))
            .isEqualTo(MinimizedInsetsPlan(topInsets = 2400, touchRegionOnly = true))
        assertThat(MinimizedInsets.plan(MinimizedStyle.BAR, attached = true, height)).isNull()
        assertThat(MinimizedInsets.plan(null, attached = true, height)).isNull()
        assertThat(MinimizedInsets.plan(MinimizedStyle.FAB, attached = false, height)).isNull()
        assertThat(heightReads).isEqualTo(1)
    }

    /** Both commands are in the palette and resolve to their keyboard events. */
    @Test
    fun theCommandsAreCatalogued_andAreEventKeys() {
        assertThat(CommandRegistry.getByName("minimize_bar")).isNotNull()
        assertThat(CommandRegistry.getByName("minimize_fab")).isNotNull()
        assertThat(KeyValue.getKeyByName("minimize_bar").getEvent()).isEqualTo(KeyValue.Event.MINIMIZE_BAR)
        assertThat(KeyValue.getKeyByName("minimize_fab").getEvent()).isEqualTo(KeyValue.Event.MINIMIZE_FAB)
        // gh #175's explicit dismiss ("∨") sits beside the minimize commands.
        assertThat(CommandRegistry.getByName("hide_keyboard")).isNotNull()
        assertThat(KeyValue.getKeyByName("hide_keyboard").getEvent()).isEqualTo(KeyValue.Event.HIDE_KEYBOARD)
    }

    // ------------------------------------------ side insets (audit 2026-12-24, M-3)

    private fun fabX(left: Int, right: Int, rtl: Boolean, width: Int = 2000) =
        MinimizedFabLayout.fabCenterX(width, left, right, diameter = 100f, margin = 20f, rtl = rtl)

    /** Three-button navigation and a cutout sit at the side in landscape; the button stays clear of them. */
    @Test
    fun theButtonKeepsItsMarginFromASideNavigationBarOrCutout() {
        assertThat(fabX(0, 0, rtl = false)).isEqualTo(1930f)
        assertThat(fabX(0, 0, rtl = true)).isEqualTo(70f)
        assertThat(fabX(left = 80, right = 130, rtl = false)).isEqualTo(1800f)
        assertThat(fabX(left = 80, right = 130, rtl = true)).isEqualTo(150f)
    }

    @Test
    fun aWindowTooNarrowForTheMarginsCentresTheButtonBetweenTheInsets() {
        assertThat(fabX(left = 40, right = 0, rtl = false, width = 160)).isEqualTo(100f)
        assertThat(fabX(left = 40, right = 0, rtl = true, width = 160)).isEqualTo(100f)
    }

    @Test
    fun theBarsChevronIsCentredInTheVisibleWidth() {
        assertThat(MinimizedFabLayout.contentCenterX(2000, 0, 0)).isEqualTo(1000f)
        assertThat(MinimizedFabLayout.contentCenterX(2000, insetLeft = 0, insetRight = 200)).isEqualTo(900f)
    }

    /** The view feeds those insets from the same reader as the key view (system bars and cutout). */
    @Test
    fun theMinimizedViewReadsTheInsetsTheKeysUse() {
        val source = java.io.File("src/main/kotlin/tribixbite/cleverkeys/minimize/MinimizedKeyboardView.kt").readText()
        assertThat(source).contains("WindowLayoutUtils.readSystemBarInsets(")
        assertThat(source).doesNotContain("Type.navigationBars()")
    }

    // ------------------------------------------ service teardown (audit 2026-12-24, M-4)

    @Test
    fun releaseForgetsBothViewsAndTheStyle_andShowsNothing() {
        minimizer.resolve("full")
        minimizer.minimize(MinimizedStyle.BAR) {}
        shown.clear()

        minimizer.release()

        assertThat(minimizer.style).isNull()
        assertThat(minimizer.minimized).isNull()
        assertThat(shown).isEmpty()
        // The full view went too: with nothing to come back to, minimizing is ignored.
        minimizer.minimize(MinimizedStyle.FAB) {}
        assertThat(minimizer.style).isNull()
    }
}
