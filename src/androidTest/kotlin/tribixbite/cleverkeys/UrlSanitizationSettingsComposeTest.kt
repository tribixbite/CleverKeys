package tribixbite.cleverkeys

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Compose UI tests for the URL handling subsection of the Clipboard
 * settings (Chunk 4 of clipboard URL sanitization feature).
 *
 * Verifies:
 *   1. Subsection title "URL handling" is reachable after expanding Clipboard.
 *   2. All three switches render with their canonical labels.
 *   3. The "Browse..." button stays hidden until the third toggle (custom rules)
 *      is enabled — gating prevents accidental SAF picks.
 *   4. The scope-note disclosure ("Android system clipboard is not modified")
 *      is always visible to set user expectations.
 *
 * Section title uses substring matching because it carries an emoji prefix
 * ("📋 Clipboard"); switch labels are exact strings.
 */
@RunWith(AndroidJUnit4::class)
class UrlSanitizationSettingsComposeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<SettingsActivity>()

    /**
     * Reset the three sanitization toggles before each test so prior tests
     * (alphabetical order on emulator.wtf) can't leak persisted state into the
     * next case via SharedPreferences.
     *
     * JUnit @Rule.before() runs BEFORE @Before, so the activity has already
     * read prefs by the time we get here. We commit fresh prefs and recreate
     * the activity so its onCreate re-reads them — the recreate() must run
     * on the main thread.
     */
    @Before
    fun clearSanitizationPrefs() {
        val instr = InstrumentationRegistry.getInstrumentation()
        val ctx = instr.targetContext
        DirectBootAwarePreferences.get_shared_preferences(ctx)
            .edit()
            .remove("clipboard_sanitize_links_enabled")
            .remove("clipboard_embed_enrich_enabled")
            .remove("clipboard_custom_rules_enabled")
            .remove("clipboard_custom_rules_uri")
            .commit()
        instr.runOnMainSync { composeRule.activity.recreate() }
        composeRule.waitForIdle()
    }

    /** The browse case turns "Use custom rules" on in the real prefs: clear them again. */
    @After
    fun restoreSanitizationPrefs() {
        DirectBootAwarePreferences.get_shared_preferences(InstrumentationRegistry.getInstrumentation().targetContext)
            .edit()
            .remove("clipboard_sanitize_links_enabled")
            .remove("clipboard_embed_enrich_enabled")
            .remove("clipboard_custom_rules_enabled")
            .remove("clipboard_custom_rules_uri")
            .commit()
    }

    @Test
    fun urlHandling_subsectionVisibleAfterExpandingClipboard() {
        composeRule.onNodeWithText("Clipboard", substring = true)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("URL handling")
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun threeSwitches_allDefaultOff() {
        composeRule.onNodeWithText("Clipboard", substring = true)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Sanitize tracking parameters")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("Enrich embeds for sharing")
            .performScrollTo()
            .assertIsDisplayed()
        composeRule.onNodeWithText("Use custom rules")
            .performScrollTo()
            .assertIsDisplayed()
        // Each switch reads OFF (test audit 2026-12-03: only "Use custom rules" was checked,
        // indirectly, through the Browse button it reveals).
        for (title in listOf("Sanitize tracking parameters", "Enrich embeds for sharing", "Use custom rules")) {
            composeRule.onNode(isToggleable() and hasAnyAncestor(hasText(title)))
                .performScrollTo()
                .assertIsOff()
        }
        composeRule.onNodeWithText("Browse for custom.substitutions.json")
            .assertDoesNotExist()
    }

    @Test
    fun browseButton_hiddenUntilCustomRulesEnabled() {
        composeRule.onNodeWithText("Clipboard", substring = true)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        // Initially hidden — the third toggle defaults OFF
        composeRule.onNodeWithText("Browse for custom.substitutions.json")
            .assertDoesNotExist()
        // Enable custom rules
        composeRule.onNodeWithText("Use custom rules")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        // Now visible
        composeRule.onNodeWithText("Browse", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
    }

    @Test
    fun scopeNoteVisible() {
        // 2026-07-03: the note was reworded when the system-clipboard write-back
        // feature landed (da3f3d536) — the old "Android system clipboard is not
        // modified" wording no longer exists (modification is now opt-in,
        // default ON). Assert on a stable substring of the current note
        // (SettingsActivity "Note: cleaning runs when CleverKeys saves a clip…").
        composeRule.onNodeWithText("Clipboard", substring = true)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("cleaning runs when CleverKeys saves a clip", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
    }
}
