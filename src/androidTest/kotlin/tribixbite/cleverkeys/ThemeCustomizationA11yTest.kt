package tribixbite.cleverkeys

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.theme.darkKeyboardColorScheme

/**
 * Audit 2026-12-24 M-48: Theme Manager and the colour picker for screen readers and large fingers
 * (rotation: `Issue93ThemeHexInputComposeTest`). Labels come from the app's resources, so the test runs in any locale.
 */
@RunWith(AndroidJUnit4::class)
class ThemeCustomizationA11yTest {

    @get:Rule
    val rule = createComposeRule()

    private fun str(id: Int): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private val presets = listOf(
        R.string.theme_color_name_red, R.string.theme_color_name_green, R.string.theme_color_name_blue,
        R.string.theme_color_name_yellow, R.string.theme_color_name_cyan, R.string.theme_color_name_magenta,
        R.string.theme_builtin_white_name, R.string.theme_builtin_black_name,
    )

    @Test
    fun themeCardHasSelectedSemanticsAndHidesDecorativePreview() {
        rule.setContent {
            MaterialTheme {
                Column {
                    ThemeCard("Chosen", darkKeyboardColorScheme(), isCustom = true, isSelected = true, onSelect = {}, onEdit = {})
                    ThemeCard("Other", darkKeyboardColorScheme(), isCustom = true, isSelected = false, onSelect = {})
                }
            }
        }
        rule.onNode(hasText("Chosen") and hasClickAction()).assertIsSelected()
        rule.onNode(hasText("Other") and hasClickAction()).assertIsNotSelected()
        // The sample keys are a picture of the theme, not text to read out. In the merged tree, the
        // one a screen reader gets: there a card's text is the list of its children's texts.
        for (letter in listOf("Q", "W", "E", "R", str(R.string.theme_trail_label))) {
            rule.onAllNodesWithText(letter).assertCountEquals(0)
        }
        // Material's own size (40 dp drawn in a 48 dp slot), not the 32 dp the card used to force.
        rule.onNodeWithContentDescription(str(R.string.theme_edit_desc))
            .assertWidthIsAtLeast(40.dp).assertHeightIsAtLeast(40.dp)
    }

    @Test
    fun quickColoursAreNamedButtonsOfFullSize() {
        rule.setContent { MaterialTheme { ColorPickerDialog(Color.Gray, "Key", onDismiss = {}, onColorSelected = {}) } }
        for (name in presets) {
            rule.onNode(hasContentDescription(str(name)) and hasClickAction()).performScrollTo()
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
    }
}
