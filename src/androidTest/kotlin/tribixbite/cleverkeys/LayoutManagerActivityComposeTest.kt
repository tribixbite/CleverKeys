package tribixbite.cleverkeys

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Compose UI tests for LayoutManagerActivity.
 *
 * Smoke + structural checks. The "Add Layout" extended FAB is not clicked with an injected touch
 * (inset/positioning issues at the orchestrator's test resolution); its click action is invoked
 * through semantics instead, which needs no touch position. The dialog's tabs (System /
 * Predefined / Custom) are exercised in LayoutManagerLandscapeAddLayoutTest.
 */
@RunWith(AndroidJUnit4::class)
class LayoutManagerActivityComposeTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<LayoutManagerActivity>()

    @Test
    fun activity_launches() {
        composeTestRule.onNodeWithText("Keyboard Layouts", substring = true).assertIsDisplayed()
    }

    @Test
    fun addLayout_fabOpensAddLayoutDialog() {
        val res = composeTestRule.activity.resources
        // The Predefined tab exists only inside the Add Layout dialog, so it identifies the dialog.
        val predefinedTabInDialog =
            hasText(res.getString(R.string.layout_manager_tab_predefined)) and hasAnyAncestor(isDialog())
        composeTestRule.onNode(predefinedTabInDialog).assertDoesNotExist()
        // ExtendedFAB merges its Text into the FAB's onClick semantics — the standalone Text
        // isn't reachable. The Icon's contentDescription is exposed regardless of merge strategy,
        // and in the merged tree that node is the FAB itself.
        // Mutation check 2026-12-04: asserting only assertHasClickAction stayed green with
        // `onClick = { }`, so the click is performed and its effect (the dialog) asserted.
        composeTestRule.onNodeWithContentDescription(res.getString(R.string.layout_manager_add))
            .assertExists()
            .assertHasClickAction()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeTestRule.waitForIdle()
        composeTestRule.onNode(predefinedTabInDialog).assertIsDisplayed()
    }
}
