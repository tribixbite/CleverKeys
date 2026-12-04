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
 * Compose UI tests for ThemeSettingsActivity (Custom Themes screen).
 *
 * Covers:
 *  - Activity launches without crash
 *  - Top bar title "Keyboard Themes"
 *  - Create-theme entry point (icon button or dialog trigger)
 *  - Theme editor flow: name field, color picker rows
 *  - Color picker dialog elements:
 *      • Hue / Saturation / Lightness / Opacity sliders (#35-related)
 *      • Hex input field (#93)
 *      • Quick-color swatches
 *      • Cancel / Apply buttons
 *  - Built-in themes section visible
 *
 * The picker's content is one vertically scrolling column: on a short screen (the 320x640 CI
 * AVD, a phone in landscape) its lower half, Cancel and Apply included, is below the dialog's
 * fold, so every lookup in it scrolls to its node before asserting or clicking (audit
 * 2026-12-03 §3.3: "The component is not displayed!" on the CI emulator). Labels come from the
 * app's resources, not English literals.
 */
@RunWith(AndroidJUnit4::class)
class ThemeSettingsActivityComposeTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ThemeSettingsActivity>()

    private fun str(id: Int): String = composeTestRule.activity.getString(id)

    @Test
    fun activity_launches() {
        composeTestRule.onNodeWithText(str(R.string.theme_settings_title), substring = true).assertIsDisplayed()
    }

    @Test
    fun createTheme_entryPointPresent() {
        composeTestRule.onNodeWithContentDescription(str(R.string.theme_create)).assertExists()
    }

    /** Opens the theme editor; the entry point is disabled at the custom-theme limit, said here. */
    private fun openCreateDialog() {
        composeTestRule.onNodeWithContentDescription(str(R.string.theme_create)).assertIsEnabled().performClick()
        composeTestRule.waitForIdle()
    }

    @Test
    fun openCreateThemeDialog_showsTitle() {
        openCreateDialog()
        composeTestRule.onNodeWithText(str(R.string.theme_create), substring = true).assertIsDisplayed()
    }

    @Test
    fun createThemeDialog_hasNameField() {
        openCreateDialog()
        composeTestRule.onNodeWithText(str(R.string.theme_name_label), substring = true).assertIsDisplayed()
    }

    @Test
    fun createThemeDialog_hasSaveButton() {
        openCreateDialog()
        composeTestRule.onNodeWithText(str(R.string.common_save), substring = true).assertIsDisplayed()
    }

    /** The editor's "Key Default" row (scrolled to: it sits in the editor's scrolling column). */
    private fun keyDefaultRow() = composeTestRule.onAllNodesWithText(str(R.string.theme_color_key_default))[0]

    private fun openColorPicker() {
        openCreateDialog()
        openKeyDefaultPicker()
    }

    private fun openKeyDefaultPicker() {
        keyDefaultRow().performScrollTo().performClick()
        composeTestRule.waitForIdle()
    }

    /** A node of the picker by its exact text, scrolled into the dialog's view. */
    private fun inPicker(text: String) = composeTestRule.onNodeWithText(text).performScrollTo()

    private fun hexField() = composeTestRule.onNodeWithContentDescription(str(R.string.theme_color_hex_desc))

    @Test
    fun colorPicker_hasHueSlider() {
        openColorPicker()
        inPicker(str(R.string.theme_color_hue)).assertIsDisplayed()
    }

    @Test
    fun colorPicker_hasSaturationSlider() {
        openColorPicker()
        inPicker(str(R.string.theme_color_saturation)).assertIsDisplayed()
    }

    @Test
    fun colorPicker_hasLightnessSlider() {
        openColorPicker()
        inPicker(str(R.string.theme_color_lightness)).assertIsDisplayed()
    }

    @Test
    fun colorPicker_hasOpacitySlider() {
        openColorPicker()
        // Exact text: the Creator behind the picker now also has "Key Fill Opacity" and "Key Border
        // Opacity" sliders (8b4c85c9), so a substring match found three nodes. The picker's own
        // label is exactly `theme_color_opacity` ("Opacity"), used nowhere else.
        inPicker(str(R.string.theme_color_opacity)).assertIsDisplayed()
    }

    @Test
    fun colorPicker_hasHexInput_93() {
        openColorPicker()
        hexField().performScrollTo().assertIsDisplayed()
    }

    /** How many nodes show [hex] as their text (the editor's rows show `#RRGGBB`). */
    private fun nodesShowing(hex: String): Int =
        composeTestRule.onAllNodesWithText(hex, substring = true).fetchSemanticsNodes().size

    @Test
    fun colorPicker_hexInputAcceptsRRGGBB_93() {
        // #93: the typed value is kept as typed, and Apply gives the row exactly that colour (no
        // lossy HSL round trip). Before the audit (2026-12-03 §1) this test typed and asserted
        // nothing, so a broken HexColorText.parse passed it.
        val red = "#FF0000"
        openCreateDialog()
        // Counted before the picker opens: its own field shows `#AARRGGBB`, which may contain it.
        val before = nodesShowing(red)
        openKeyDefaultPicker()
        hexField().performScrollTo().performTextReplacement(red)
        composeTestRule.waitForIdle()
        hexField().assertTextContains(red)
        inPicker(str(R.string.common_apply)).performClick()
        composeTestRule.waitForIdle()
        hexField().assertDoesNotExist()
        assertEquals("the Key Default row shows the typed colour after Apply", before + 1, nodesShowing(red))
    }

    @Test
    fun colorPicker_hasQuickColorsLabel() {
        openColorPicker()
        inPicker(str(R.string.theme_quick_colors)).assertIsDisplayed()
    }

    @Test
    fun colorPicker_hasCancelButton() {
        openColorPicker()
        inPicker(str(R.string.common_cancel)).assertIsDisplayed()
    }

    @Test
    fun colorPicker_hasApplyButton() {
        openColorPicker()
        inPicker(str(R.string.common_apply)).assertIsDisplayed()
    }

    @Test
    fun colorPicker_cancelButtonDismisses() {
        // Cancel closes the picker and leaves the row's colour as it was, even after an edit.
        val red = "#FF0000"
        openCreateDialog()
        // Counted before the picker opens: its own field shows `#AARRGGBB`, which may contain it.
        val before = nodesShowing(red)
        openKeyDefaultPicker()
        hexField().performScrollTo().performTextReplacement(red)
        composeTestRule.waitForIdle()
        inPicker(str(R.string.common_cancel)).performClick()
        composeTestRule.waitForIdle()
        hexField().assertDoesNotExist()
        assertEquals("Cancel leaves the row's colour unchanged", before, nodesShowing(red))
    }
}
