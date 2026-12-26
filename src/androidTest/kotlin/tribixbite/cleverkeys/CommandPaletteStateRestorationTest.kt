package tribixbite.cleverkeys

import android.graphics.Rect
import android.os.SystemClock
import android.util.Log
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
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.fail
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
    @Volatile private var result: MappingSelection? = null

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
        confirmWithARealTap()
        assertEquals("copy", result?.actionValue)
        assertEquals(CommandRegistry.getDisplayInfo("copy").displayText, result?.displayLabel)
        assertEquals(CommandRegistry.getDisplayInfo("copy").useKeyFont, result?.useKeyFont)
    }

    /**
     * Taps Confirm on the screen, as a user does, instead of through the Compose rule. On API 35 the
     * label dialog, opening while the keyboard hides, can keep Compose's "pending measure/layout" flag
     * set until the next touch, though it is drawn, focused and answers taps. The rule waits for that
     * flag to clear before it touches anything, so it timed out (2026-12-26: 22 of 80 probe runs, on
     * old and new code alike; a real tap confirmed in all 22).
     *
     * Leaving the rule out also leaves out its clock: Compose draws no frame in a test until the clock
     * is advanced, so [awaitOnScreen] advances it, which does not wait for idle.
     *
     * A keyboard that slides up for the label field moves the dialog, so a tap can land where Confirm
     * was. Only then is it tapped again: a Confirm that stayed put and ignored a tap is a failure.
     */
    private fun confirmWithARealTap() {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val label = text(R.string.command_palette_confirm)
        fun confirmBounds(): Rect? = device.findObject(By.text(label))?.visibleBounds
        repeat(MAX_TAPS) {
            val tapped = awaitOnScreen(UI_TIMEOUT_MS) { confirmBounds() }
            assertNotNull("the label step shows \"$label\"", tapped)
            device.click(tapped!!.centerX(), tapped.centerY())
            if (awaitOnScreen(ANSWER_TIMEOUT_MS) { result } != null) return
            val now = confirmBounds()
            Log.i(TAG, "tap on \"$label\" at $tapped not answered; it is now at $now")
            assertNotEquals("\"$label\" stayed put and ignored a tap", tapped, now)
        }
        fail("\"$label\" kept moving through $MAX_TAPS taps")
    }

    /** Keeps Compose's test clock going until [read] returns something; null after [timeoutMs]. */
    private fun <T : Any> awaitOnScreen(timeoutMs: Long, read: () -> T?): T? {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            rule.mainClock.advanceTimeBy(POLL_MS)
            read()?.let { return it }
            SystemClock.sleep(POLL_MS)
        }
        return null
    }

    private companion object {
        const val TAG = "PaletteRestorationTest"
        const val UI_TIMEOUT_MS = 10_000L
        const val ANSWER_TIMEOUT_MS = 5_000L
        const val POLL_MS = 50L
        const val MAX_TAPS = 3
    }
}
