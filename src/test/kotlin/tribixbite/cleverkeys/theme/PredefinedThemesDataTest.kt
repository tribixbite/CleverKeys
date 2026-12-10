package tribixbite.cleverkeys.theme

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import org.junit.Test
import tribixbite.cleverkeys.SuggestionBarPalette

/**
 * The 18 decorative themes' data (coverage audit 2026-12-09 row 33): ids are unique and every id
 * resolves where the app looks it up, and each key's label reads on its fill. The suggestion bar's
 * contrast is `SuggestionBarPaletteTest`.
 *
 * Contrast is computed as the keyboard draws: `Theme`'s runtime constructor gives letter keys the
 * `keyDefault` fill and modifier / special keys (Shift; Enter, Backspace, arrows, the switchers)
 * `keyModifier` / `keySpecial` composited over `keyDefault`, and all of them the one `keyLabel`
 * (a decorative theme has no per-role label colour). The floors:
 *  - letter keys [LETTER_MIN] = 4.5:1, WCAG 1.4.3 AA for text. Lowest measured 2026-12-09:
 *    Hot Pink 5.37:1.
 *  - modifier and special keys [FUNCTION_MIN] = 2.0:1, a floor for a glyph that is plainly
 *    visible, not a WCAG level. Cyberpunk drew its cyan labels on a cyan Enter / Backspace
 *    (1.00:1, invisible) and Hot Pink magenta on hot pink (1.12:1); both special fills were
 *    darkened (same hue) on 2026-12-09. Below WCAG's 3:1 for large text, as measured then:
 *    Electric Blue 2.33, Desert 2.62, Emerald 2.75 and Ocean 2.93 special keys, Hot Pink 2.51
 *    after the fix: left as designed, a call for the maintainer.
 *
 * Mock tier: the schemes are Compose [Color]s, and `ThemeProvider` takes a Context.
 */
class PredefinedThemesDataTest {

    private val themes = getAllPredefinedThemesList()

    @Test
    fun thereAreEighteenThemesWithUniqueIdsAndNames() {
        assertThat(themes).hasSize(18)
        assertWithMessage("theme ids").that(themes.map { it.id }).containsNoDuplicates()
        assertWithMessage("English names").that(themes.map { it.name }).containsNoDuplicates()
        assertWithMessage("name resources").that(themes.map { it.nameRes }).containsNoDuplicates()
        assertWithMessage("description resources").that(themes.map { it.descriptionRes }).containsNoDuplicates()
        assertThat(themes.filter { it.nameRes == 0 || it.descriptionRes == 0 }.map { it.id }).isEmpty()
        // Each theme sits in the category it says, and no category but Custom is empty.
        for ((category, list) in getAllPredefinedThemes()) {
            assertWithMessage("category of ${list.map { it.id }}").that(list.map { it.category }.toSet())
                .containsExactly(category)
        }
        assertThat(getAllPredefinedThemes().keys).containsExactlyElementsIn(ThemeCategory.entries - ThemeCategory.CUSTOM)
    }

    @Test
    fun everyIdResolvesInTheRegistryAndInTheThemeProvider() {
        val customThemes = mockk<CustomThemeManager>()
        every { customThemes.getAllCustomThemeIds() } returns emptyList()
        val provider = ThemeProvider(mockk<Context>(relaxed = true), customThemes)
        // The provider's private id → scheme table is what a stored `theme` pref resolves through.
        val decorativeScheme = ThemeProvider::class.java
            .getDeclaredMethod("getDecorativeColorScheme", String::class.java)
            .apply { isAccessible = true }

        for (theme in themes) {
            assertWithMessage("getThemeById(${theme.id})").that(getThemeById(theme.id)).isEqualTo(theme)
            assertWithMessage("getThemesByCategory(${theme.category})")
                .that(getThemesByCategory(theme.category)).contains(theme)
            val providerId = "decorative_${theme.id}"
            assertWithMessage("isAvailable($providerId)").that(provider.isAvailable(providerId)).isTrue()
            assertWithMessage("the scheme $providerId resolves to")
                .that(decorativeScheme.invoke(provider, providerId)).isEqualTo(theme.colorScheme)
        }
        // And Theme Manager offers exactly these, no more (a listed id without a scheme would
        // render the fallback).
        val offered = provider.getAllThemeIds()
            .filterKeys { it in ThemeCategory.entries.map { c -> c.displayName } }
            .values.flatten()
        assertThat(offered).containsExactlyElementsIn(themes.map { "decorative_${it.id}" })
        assertThat(provider.isAvailable("decorative_no_such_theme")).isFalse()
    }

    private fun contrast(label: Color, fill: Color): Double =
        SuggestionBarPalette.contrastRatio(label.compositeOver(fill).toArgb(), fill.toArgb())

    @Test
    fun letterKeyLabelsMeetWcagAaOnTheirFill() {
        val low = themes.mapNotNull { t ->
            val s = t.colorScheme
            val ratio = contrast(s.keyLabel, s.keyDefault)
            if (ratio < LETTER_MIN) "${t.id} %.2f:1".format(ratio) else null
        }
        assertWithMessage("letter-key label vs fill below $LETTER_MIN:1").that(low).isEmpty()
    }

    @Test
    fun modifierAndSpecialKeyLabelsAreVisibleOnTheirFills() {
        val low = themes.flatMap { t ->
            val s = t.colorScheme
            listOf("modifier" to s.keyModifier, "special" to s.keySpecial).mapNotNull { (role, fill) ->
                val drawn = fill.compositeOver(s.keyDefault)
                val ratio = contrast(s.keyLabel, drawn)
                if (ratio < FUNCTION_MIN) "${t.id} $role %.2f:1".format(ratio) else null
            }
        }
        assertWithMessage("function-key label vs fill below $FUNCTION_MIN:1").that(low).isEmpty()
    }

    private companion object {
        const val LETTER_MIN = 4.5
        const val FUNCTION_MIN = 2.0
    }
}
