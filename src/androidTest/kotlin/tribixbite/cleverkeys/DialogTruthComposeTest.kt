package tribixbite.cleverkeys

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Dialog-truth tests: verify that confirm/dismiss callbacks fire correctly
 * and that the OPPOSITE callback never fires for the same interaction.
 *
 * These exercise the dialogs in isolation via `createComposeRule().setContent`,
 * which lets us inject mock callbacks and capture exactly which fired. This
 * catches a class of bug that simple "is the dialog displayed?" tests cannot:
 *
 *   - Cancel that secretly applies state
 *   - Apply that fails to deliver the value
 *   - Create button enabled with empty/invalid input
 *
 * Each test wraps the composable in MaterialTheme + Surface to mirror the
 * real activity context (some Material3 widgets crash without a theme).
 *
 * The picker is one vertically scrolling column: on a short screen (the CI AVD) its lower half,
 * Cancel and Apply included, is below the dialog's fold, so every node is scrolled to before it
 * is asserted or clicked (audit 2026-12-03 §3: "not displayed" / callbacks never fired on CI).
 * Labels come from the app's resources, as the dialog's own `stringResource` calls do.
 */
@RunWith(AndroidJUnit4::class)
class DialogTruthComposeTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun str(id: Int, vararg args: Any): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(id, *args)

    /** The picker's node with exactly [text], scrolled into the dialog's view. */
    private fun node(text: String, substring: Boolean = false) =
        composeTestRule.onNodeWithText(text, substring = substring).performScrollTo()

    // =========================================================================
    // ColorPickerDialog (#93)
    // =========================================================================

    @Test
    fun colorPicker_cancel_doesNotInvokeOnColorSelected() {
        var selectedColor: Color? = null
        var dismissed = false

        composeTestRule.setContent {
            MaterialTheme {
                Surface {
                    ColorPickerDialog(
                        initialColor = Color.Red,
                        attributeName = "Test",
                        onDismiss = { dismissed = true },
                        onColorSelected = { selectedColor = it }
                    )
                }
            }
        }

        node(str(R.string.common_cancel)).performClick()
        composeTestRule.waitForIdle()

        assertNull("Cancel must NOT call onColorSelected", selectedColor)
        assertTrue("Cancel must call onDismiss", dismissed)
    }

    @Test
    fun colorPicker_apply_invokesOnColorSelectedWithInitialColor() {
        var selectedColor: Color? = null

        composeTestRule.setContent {
            MaterialTheme {
                Surface {
                    ColorPickerDialog(
                        initialColor = Color.Red,
                        attributeName = "Test",
                        onDismiss = {},
                        onColorSelected = { selectedColor = it }
                    )
                }
            }
        }

        node(str(R.string.common_apply)).performClick()
        composeTestRule.waitForIdle()

        assertNotNull("Apply must call onColorSelected", selectedColor)
        // Don't compare to Color.Red exactly — Color.hsl() round-trips with FP
        // noise. Verify the picker delivered SOMETHING resembling red:
        // R channel high, G/B low.
        val c = selectedColor!!
        assertTrue(
            "Apply should deliver red-ish color (R=${c.red}, G=${c.green}, B=${c.blue})",
            c.red > 0.8f && c.green < 0.2f && c.blue < 0.2f
        )
    }

    @Test
    fun colorPicker_apply_doesNotImplicitlyDismiss() {
        // ColorPickerDialog calls onColorSelected on Apply but does NOT call
        // onDismiss — the caller is responsible for dismissing. This is
        // deliberate so callers can run code (save preview, etc.) before
        // closing. Lock the contract here so a future "convenience" change
        // doesn't silently break callers.
        var dismissed = false
        var colorSelected = false

        composeTestRule.setContent {
            MaterialTheme {
                Surface {
                    ColorPickerDialog(
                        initialColor = Color.Blue,
                        attributeName = "Test",
                        onDismiss = { dismissed = true },
                        onColorSelected = { colorSelected = true }
                    )
                }
            }
        }

        node(str(R.string.common_apply)).performClick()
        composeTestRule.waitForIdle()

        assertTrue("Apply fires onColorSelected", colorSelected)
        assertFalse("Apply must NOT auto-fire onDismiss", dismissed)
    }

    @Test
    fun colorPicker_rendersAttributeNameInTitle() {
        composeTestRule.setContent {
            MaterialTheme {
                Surface {
                    ColorPickerDialog(
                        initialColor = Color.Green,
                        attributeName = "Border Color",
                        onDismiss = {},
                        onColorSelected = {}
                    )
                }
            }
        }

        // Title is "Select <attributeName>"
        node(str(R.string.theme_select_attribute, "Border Color")).assertIsDisplayed()
    }

    @Test
    fun colorPicker_hueSliderPresent() {
        composeTestRule.setContent {
            MaterialTheme {
                Surface {
                    ColorPickerDialog(
                        initialColor = Color.Yellow,
                        attributeName = "Test",
                        onDismiss = {},
                        onColorSelected = {}
                    )
                }
            }
        }

        // The dialog renders Hue, Saturation, Lightness, Opacity labels.
        node(str(R.string.theme_color_hue)).assertIsDisplayed()
        node(str(R.string.theme_color_saturation)).assertIsDisplayed()
        node(str(R.string.theme_color_lightness)).assertIsDisplayed()
    }
}
