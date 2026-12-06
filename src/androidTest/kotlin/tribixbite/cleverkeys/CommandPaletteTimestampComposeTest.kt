package tribixbite.cleverkeys

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.customization.ActionType
import tribixbite.cleverkeys.customization.CommandPaletteDialog
import tribixbite.cleverkeys.customization.MappingSelection
import tribixbite.cleverkeys.customization.ShortSwipeMapping
import tribixbite.cleverkeys.customization.SwipeDirection
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The command palette's timestamp editor (`TimestampPatternDialog`, issue #141), reached from
 * the palette's Timestamp tile or by editing a saved timestamp mapping.
 *
 * Pinned:
 *  - A new timestamp starts from the first preset, shows a live preview, and a blank or invalid
 *    pattern says so and cannot be used.
 *  - A preset chip fills in its pattern; using it goes through the label step and saves a
 *    TIMESTAMP mapping whose default label is the start of what it would insert now.
 *  - Cancel returns to the palette and saves nothing.
 *  - Editing a saved timestamp opens the editor filled in and keeps the mapping's own label.
 */
@RunWith(AndroidJUnit4::class)
class CommandPaletteTimestampComposeTest {

    @get:Rule
    val rule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private var result: MappingSelection? = null

    private fun show(mapping: ShortSwipeMapping? = null) {
        rule.setContent {
            MaterialTheme {
                CommandPaletteDialog(onDismiss = {}, onMappingSelected = { result = it }, initialMapping = mapping)
            }
        }
    }

    /** The pattern field (its label is part of the field's text). */
    private fun patternField() = rule.onNode(hasSetTextAction() and hasText(text(R.string.command_palette_pattern_label)))

    private fun usePattern() = rule.onNodeWithText(text(R.string.command_palette_use_pattern))

    @Test
    fun aNewTimestampValidatesItsPatternAndSavesAPresetThroughTheLabelStep() {
        show()
        rule.onNodeWithText(text(R.string.command_palette_timestamp_title)).performClick()

        rule.onNodeWithText(text(R.string.command_palette_timestamp_dialog_title)).assertExists()
        patternField().assert(hasText("yyyy-MM-dd"))
        rule.onNodeWithText(text(R.string.command_palette_pattern_preview, ""), substring = true).assertExists()
        usePattern().assertIsEnabled()

        patternField().performTextReplacement("")
        rule.onNodeWithText(text(R.string.command_palette_pattern_blank)).assertExists()
        usePattern().assertIsNotEnabled()

        // An unterminated quote is not a SimpleDateFormat pattern.
        patternField().performTextReplacement("yyyy-MM-dd'T")
        usePattern().assertIsNotEnabled()
        rule.onNodeWithText(text(R.string.command_palette_pattern_preview, ""), substring = true).assertDoesNotExist()

        rule.onNodeWithText(text(R.string.command_palette_ts_time_sec)).performClick()
        patternField().assert(hasText("HH:mm:ss"))
        usePattern().assertIsEnabled().performClick()

        // The label step describes the action; its default label is what the key would insert now.
        rule.onNodeWithText("HH:mm:ss", substring = true).assertExists()
        val expectedLabel = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date()).take(4)
        rule.onNodeWithText(text(R.string.command_palette_confirm)).performClick()

        rule.runOnIdle {
            val selection = result!!
            assertEquals(ActionType.TIMESTAMP, selection.actionType)
            assertEquals("HH:mm:ss", selection.actionValue)
            assertEquals(false, selection.useKeyFont)
            // The first four characters of the formatted time, "HH:m" (the clock may have moved on).
            assertTrue(
                "label ${selection.displayLabel} is not the start of a formatted time like $expectedLabel",
                Regex("\\d\\d:\\d").matches(selection.displayLabel),
            )
        }
    }

    @Test
    fun cancellingThePatternEditorReturnsToThePaletteAndSavesNothing() {
        show()
        rule.onNodeWithText(text(R.string.command_palette_timestamp_title)).performClick()
        rule.onNodeWithText(text(R.string.common_cancel)).performClick()

        rule.onNodeWithText(text(R.string.command_palette_timestamp_dialog_title)).assertDoesNotExist()
        rule.onNodeWithText(text(R.string.command_palette_title_select)).assertExists()
        rule.runOnIdle { assertNull(result) }
    }

    @Test
    fun editingASavedTimestampOpensItFilledInAndKeepsItsLabel() {
        show(ShortSwipeMapping("a", SwipeDirection.N, "time", ActionType.TIMESTAMP, "h:mm a"))

        patternField().assert(hasText("h:mm a"))
        usePattern().performClick()
        rule.onNodeWithText(text(R.string.command_palette_confirm)).performClick()

        rule.runOnIdle {
            assertEquals(MappingSelection("time", ActionType.TIMESTAMP, "h:mm a", useKeyFont = false), result)
        }
    }
}
