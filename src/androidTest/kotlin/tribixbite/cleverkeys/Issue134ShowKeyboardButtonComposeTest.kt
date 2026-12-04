package tribixbite.cleverkeys

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * #134: the "Show keyboard" button re-opens the IME after it lost focus. Its handler is
 * `focusRequester.requestFocus()` on the screen's hidden capture field + `showSoftInput`.
 */
@RunWith(AndroidJUnit4::class)
class Issue134ShowKeyboardButtonComposeTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ShortSwipeCustomizationActivity>()

    private val captureField get() = composeTestRule.onNode(hasSetTextAction())

    private fun captureFieldFocused(focused: Boolean): Boolean = composeTestRule
        .onAllNodes(hasSetTextAction() and SemanticsMatcher.expectValue(SemanticsProperties.Focused, focused))
        .fetchSemanticsNodes().isNotEmpty()

    @Test
    fun customizationScreen_hasShowKeyboardButton() {
        composeTestRule.onNodeWithContentDescription("Show keyboard").assertHasClickAction()
    }

    @Test
    fun showKeyboardButton_refocusesTheCaptureField() {
        // The screen focuses the capture field ~300 ms after opening; wait for that, then take
        // focus away (what an app switch or a dismissed keyboard leaves behind).
        composeTestRule.waitUntil(5_000) { captureFieldFocused(true) }
        composeTestRule.runOnUiThread {
            composeTestRule.activity.window.decorView.findFocus()?.clearFocus()
        }
        composeTestRule.waitUntil(5_000) { captureFieldFocused(false) }

        composeTestRule.onNodeWithContentDescription("Show keyboard").performClick()

        composeTestRule.waitUntil(5_000) { captureFieldFocused(true) }
        captureField.assertExists()
    }
}
