package tribixbite.cleverkeys

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.prefs.ExtraKeysPreference

/**
 * Compose UI tests for ExtraKeysConfigActivity.
 *
 * Covers:
 *  - Activity launches with title "Extra Keys Configuration"
 *  - Search field with placeholder "Search extra keys..."
 *  - Reset to Defaults button reachable
 *  - Search field accepts text
 */
@RunWith(AndroidJUnit4::class)
class ExtraKeysConfigActivityComposeTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<ExtraKeysConfigActivity>()

    /**
     * The rows' displayed text, read from the app's resources (the test runs in English
     * on the emulators, but reading them keeps the test locale-proof). Since 7ad13dadc a
     * row shows its title and description only, so the raw ids `autofill`,
     * `clear_clipboard` and `voice_input` no longer appear in any row and the tests
     * find rows by these strings; the ids are still typed into the search box, which
     * matches ids as well as titles (`ExtraKeySearch.filter`).
     */
    private val res get() = composeTestRule.activity.resources
    private val CLEAR_TITLE get() = res.getString(R.string.cmd_clear_clipboard)
    private val CLEAR_DESC get() = res.getString(R.string.cmd_clear_clipboard_desc)
    private val VOICE_TITLE get() = res.getString(R.string.cmd_voice_input)
    private val VOICE_DESC get() = res.getString(R.string.cmd_voice_input_desc)
    private val AUTOFILL_TITLE get() = res.getString(R.string.extra_key_title_autofill)

    @Test
    fun activity_launches() {
        composeTestRule.onNodeWithText("Extra Keys Configuration", substring = true)
            .assertIsDisplayed()
    }

    @Test
    fun searchField_present() {
        composeTestRule.onNodeWithText("Search extra keys", substring = true).assertIsDisplayed()
    }

    @Test
    fun searchField_acceptsInput() {
        composeTestRule.onNodeWithText("Search extra keys", substring = true)
            .performTextInput("voice_input")
        composeTestRule.onNode(hasSetTextAction()).assertTextEquals("voice_input")
        // The filter keeps the matching row (found by its title and description).
        composeTestRule.onNode(hasText(VOICE_TITLE) and !hasSetTextAction(), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        composeTestRule.onNode(hasText(VOICE_DESC) and !hasSetTextAction(), useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun clearSystemClipboardIsVisibleAndOptIn() {
        val search = composeTestRule.onNode(hasSetTextAction())
        search.performTextInput("clear_clipboard")
        composeTestRule.onNodeWithText("Editing", substring = false).assertExists()
        // Rows show only their title and description since 7ad13dadc (no raw key id).
        // Find the row by its title, then check its description too: a recycled row
        // that kept an old key's title would not also carry this key's description.
        composeTestRule.onNode(hasText(CLEAR_TITLE) and !hasSetTextAction(), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        composeTestRule.onNode(hasText(CLEAR_DESC) and !hasSetTextAction(), useUnmergedTree = true)
            .assertIsDisplayed()
        composeTestRule.onAllNodes(isToggleable()).assertCountEquals(1)
        composeTestRule.onNode(isToggleable()).assertIsOff()

        // A user can search the displayed label, not only the internal identifier.
        search.performTextClearance()
        search.performTextInput(CLEAR_TITLE)
        composeTestRule.onNode(hasText(CLEAR_TITLE) and !hasSetTextAction(), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        composeTestRule.onNode(hasText(CLEAR_DESC) and !hasSetTextAction(), useUnmergedTree = true)
            .assertIsDisplayed()
    }

    /** 2026-10-29: the on-device voice input key is listed (System group) and opt-in. */
    @Test
    fun voiceInputIsVisibleInSystemCategoryAndOptIn() {
        composeTestRule.onNode(hasSetTextAction()).performTextInput("voice_input")
        composeTestRule.onNodeWithText("System", substring = true).assertExists()
        composeTestRule.onNode(hasText(VOICE_TITLE) and !hasSetTextAction(), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        composeTestRule.onNode(hasText(VOICE_DESC) and !hasSetTextAction(), useUnmergedTree = true)
            .assertIsDisplayed()
        composeTestRule.onAllNodes(isToggleable()).assertCountEquals(1)
        composeTestRule.onNode(isToggleable()).assertIsOff()
    }

    @Test
    fun resetToDefaults_buttonReachable() {
        composeTestRule.onNodeWithText("Reset to Defaults", substring = true)
            .performScrollTo().assertIsDisplayed()
    }

    @Test
    fun autofillIsVisibleInSystemCategoryWithoutChangingItsPreference() {
        composeTestRule.onNode(hasSetTextAction()).performTextInput("autofill")
        composeTestRule.onNodeWithText("System", substring = true).assertExists()
        composeTestRule.onNode(hasText(AUTOFILL_TITLE) and !hasSetTextAction(), useUnmergedTree = true)
            .performScrollTo().assertIsDisplayed()
        composeTestRule.onAllNodes(isToggleable()).assertCountEquals(1)
    }

    @Test
    fun keysRemainReachableInLandscapeAndSearchSurvivesRecreation() {
        val prefs = DirectBootAwarePreferences.get_shared_preferences(composeTestRule.activity)
        val key = ExtraKeysPreference.prefKeyOfKeyName("autofill")
        val initiallyEnabled = prefs.getBoolean(key, ExtraKeysPreference.defaultChecked("autofill"))
        val startOrientation = composeTestRule.activityRule.scenario.currentOrientation()
        try {
            landscapeSearchSurvivesRecreation(prefs, key, initiallyEnabled)
        } finally {
            // Later tests start in the orientation this one found (r37: a Saga lying flat stayed
            // in landscape for the rest of the run).
            composeTestRule.activityRule.scenario.restoreOrientation(startOrientation, "ExtraKeysConfigTest")
        }
    }

    /**
     * Scroll the row into view and see it there. The window shrinks while the keyboard opens
     * (`adjustResize`), and the lazy list drops a row that this leaves outside the viewport, so
     * the scroll and the look are repeated together until the list has settled.
     */
    private fun bringAutofillRowIntoView() {
        var last: Throwable? = null
        try {
            composeTestRule.waitUntil(10_000) {
                last = runCatching {
                    composeTestRule.onNode(hasScrollToIndexAction())
                        .performScrollToNode(hasText(AUTOFILL_TITLE) and !hasSetTextAction())
                    composeTestRule.onNode(hasText(AUTOFILL_TITLE) and !hasSetTextAction(), useUnmergedTree = true)
                        .performScrollTo().assertIsDisplayed()
                }.exceptionOrNull()
                last == null
            }
        } catch (timeout: Throwable) {
            throw AssertionError("The Autofill row cannot be brought into view", last ?: timeout)
        }
    }

    private fun landscapeSearchSurvivesRecreation(
        prefs: android.content.SharedPreferences,
        key: String,
        initiallyEnabled: Boolean,
    ) {
        composeTestRule.activityRule.scenario.onActivity {
            it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
        composeTestRule.waitUntil(10_000) {
            composeTestRule.activity.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        }
        val search = composeTestRule.onNode(hasSetTextAction())
        search.performTextInput("autofill")
        bringAutofillRowIntoView()

        composeTestRule.activityRule.scenario.recreate()
        composeTestRule.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        composeTestRule.onNode(hasSetTextAction()).assertTextEquals("autofill")
        bringAutofillRowIntoView()
        // Inspect preferences rather than all lazy semantics: rows outside the viewport
        // are deliberately detached, and this test must not toggle a user's extra key.
        org.junit.Assert.assertEquals(initiallyEnabled,
            prefs.getBoolean(key, ExtraKeysPreference.defaultChecked("autofill")))
    }
}
