package tribixbite.cleverkeys

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.customization.ActionType
import tribixbite.cleverkeys.customization.CommandPaletteDialog
import tribixbite.cleverkeys.customization.CommandRegistry
import tribixbite.cleverkeys.customization.MappingSelection

/**
 * Rotating mid-edit keeps the palette's state (popover/palette audit, 2026-10-08): the open
 * step, the typed text and the pending label are rememberSaveable. Recreation is emulated with
 * [StateRestorationTester], which drops every `remember` and keeps only saved state.
 */
@RunWith(AndroidJUnit4::class)
class CommandPaletteStateRestorationTest {
    @get:Rule val rule = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int) = context.getString(id)
    private var result: MappingSelection? = null

    private fun show(): StateRestorationTester = StateRestorationTester(rule).apply {
        setContent { MaterialTheme { CommandPaletteDialog(onDismiss = {}, onMappingSelected = { result = it }) } }
    }

    @Test
    fun typedCustomTextAndTheOpenStepSurviveRecreation() {
        val restoration = show()
        rule.onNodeWithText(text(R.string.command_palette_custom_text_title)).performClick()
        rule.onNode(hasSetTextAction()).performTextInput("see you soon")

        restoration.emulateSavedInstanceStateRestore()

        rule.onNodeWithText(text(R.string.command_palette_title_custom_text)).assertExists()
        rule.onNodeWithText("see you soon").assertExists()
        rule.onNodeWithText(text(R.string.command_palette_use_text)).performClick()
        rule.onNodeWithText(text(R.string.command_palette_confirm)).performClick()
        rule.runOnIdle {
            assertEquals(ActionType.TEXT, result?.actionType)
            assertEquals("see you soon", result?.actionValue)
        }
    }

    @Test
    fun thePendingLabelStepSurvivesRecreation() {
        val restoration = show()
        rule.onNodeWithText(text(R.string.command_palette_custom_text_title)).performClick()
        rule.onNode(hasSetTextAction()).performTextInput("signature")
        rule.onNodeWithText(text(R.string.command_palette_use_text)).performClick()
        // The label step is open, prefilled with the first four characters; the user edits it.
        // Match the FIELD only: the step also draws a key-label preview showing the same text
        // (SubLabelSizing previews, f3fad66a), so a plain text matcher finds two nodes.
        rule.onNode(hasSetTextAction() and hasText("sign")).performTextReplacement("SIG")

        restoration.emulateSavedInstanceStateRestore()

        rule.onNode(hasSetTextAction() and hasText("SIG")).assertExists()
        rule.onNodeWithText(text(R.string.command_palette_confirm)).performClick()
        rule.runOnIdle {
            assertEquals("signature", result?.actionValue)
            assertEquals("SIG", result?.displayLabel)
        }
    }

    /** Audit H-30: confirming a command untouched keeps its icon, a blank label meaning the default. */
    @Test
    fun aCommandWithAnIconKeepsItWhenTheLabelStepIsConfirmedUntouched() {
        show()
        rule.onNode(hasSetTextAction()).performTextInput("copy")
        rule.onAllNodesWithText(text(CommandRegistry.getByName("copy")!!.nameRes))[0].performClick()
        rule.onNodeWithText(text(R.string.command_palette_confirm)).performClick()
        rule.runOnIdle {
            assertEquals("copy", result?.actionValue)
            assertEquals(CommandRegistry.getDisplayInfo("copy").displayText, result?.displayLabel)
            assertEquals(CommandRegistry.getDisplayInfo("copy").useKeyFont, result?.useKeyFont)
        }
    }
}
