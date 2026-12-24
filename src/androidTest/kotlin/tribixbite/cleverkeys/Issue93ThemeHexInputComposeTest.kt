package tribixbite.cleverkeys

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #93: the colour picker's hex field takes a typed `#RRGGBB` and Apply gives the edited row
 * exactly that colour.
 *
 * The editor and the picker are scrolling columns; on a short screen (the CI AVD, landscape) the
 * "Key Default" row and the picker's buttons are below the fold, so each is scrolled to before
 * it is clicked (audit 2026-12-03 §3, F4). Labels come from the app's resources.
 */
@RunWith(AndroidJUnit4::class)
class Issue93ThemeHexInputComposeTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ThemeSettingsActivity>()

    private fun str(id: Int): String = composeTestRule.activity.getString(id)

    private fun hexField() = composeTestRule.onNodeWithContentDescription(str(R.string.theme_color_hex_desc))

    /** Themes screen → "Create Theme" (disabled at the custom-theme limit: said, not a silent no-op). */
    private fun openEditor() {
        composeTestRule.onNodeWithContentDescription(str(R.string.theme_create)).assertIsEnabled().performClick()
        composeTestRule.waitForIdle()
    }

    /** Editor → its "Key Default" row → the colour picker. */
    private fun openKeyDefaultPicker() {
        composeTestRule.onAllNodesWithText(str(R.string.theme_color_key_default))[0].performScrollTo().performClick()
        composeTestRule.waitForIdle()
    }

    /** How many nodes show [hex] in their text (the editor's rows show `#RRGGBB`). */
    private fun nodesShowing(hex: String): Int =
        composeTestRule.onAllNodesWithText(hex, substring = true).fetchSemanticsNodes().size

    @Test
    fun themeSettings_hasHexInputField() {
        openEditor()
        openKeyDefaultPicker()
        hexField().performScrollTo().assertIsDisplayed()
    }

    @Test
    fun themeSettings_hexInputAcceptsRRGGBB() {
        val red = "#FF0000"
        val green = "#00FF00"
        openEditor()
        val redBefore = nodesShowing(red)
        val greenBefore = nodesShowing(green)
        openKeyDefaultPicker()
        // Typed as typed (HexColorText keeps the user's spelling, no rewrite to #FFFF0000) ...
        hexField().performScrollTo().performTextReplacement(red)
        composeTestRule.waitForIdle()
        hexField().assertTextContains(red)
        // ... and a second value replaces the first (the colour's resync does not bring red back).
        hexField().performTextReplacement(green)
        composeTestRule.waitForIdle()
        hexField().assertTextContains(green)
        composeTestRule.onNodeWithText(str(R.string.common_apply)).performScrollTo().performClick()
        composeTestRule.waitForIdle()
        hexField().assertDoesNotExist()
        assertEquals("Key Default shows the last typed colour after Apply", greenBefore + 1, nodesShowing(green))
        assertEquals("the first typed colour was not applied", redBefore, nodesShowing(red))
    }

    /** Audit 2026-12-24 M-48: a rotation recreates the activity; the colour being mixed was lost. */
    @Test
    fun themeSettings_colourBeingMixedSurvivesRecreation() {
        openEditor()
        openKeyDefaultPicker()
        hexField().performScrollTo().performTextReplacement("#123456")
        composeTestRule.waitForIdle()
        composeTestRule.activityRule.scenario.recreate()
        composeTestRule.waitForIdle()
        hexField().performScrollTo().assertTextContains("#123456")
    }
}
