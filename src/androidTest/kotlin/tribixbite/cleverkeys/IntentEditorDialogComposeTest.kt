package tribixbite.cleverkeys

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.customization.IntentDefinition
import tribixbite.cleverkeys.customization.IntentEditorDialog
import tribixbite.cleverkeys.customization.IntentTargetType

/**
 * The intent editor (short-swipe "Intent" action, [IntentEditorDialog]): what the user types or
 * picks is what the saved [IntentDefinition] carries, and Save is offered only for a definition
 * that can be started.
 *
 * Pinned:
 *  - Save needs a name AND (an action OR a package) — the two ways Android can resolve an intent.
 *  - Blank optional fields are saved as null, not as "" (an empty data URI or MIME type would
 *    make the started intent match nothing).
 *  - A preset chip fills every field (localized name, target type, extras) and hides the presets.
 *  - Extras: re-adding a key replaces its value, a blank key is ignored, Remove drops the row.
 *  - Edit mode starts from the given definition, shows no presets, and keeps untouched fields.
 *  - The target-type dropdown's choice is saved.
 *  - Close dismisses without saving.
 *  - The whole draft, extras included, survives an activity recreation (rememberSaveable +
 *    ExtrasSaver, audit 2026-10-08).
 */
@RunWith(AndroidJUnit4::class)
class IntentEditorDialogComposeTest {

    @get:Rule
    val rule = createComposeRule()

    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int) = context.getString(id)

    private var saved: IntentDefinition? = null
    private var dismissed = 0

    private fun show(initial: IntentDefinition? = null) {
        rule.setContent {
            MaterialTheme {
                IntentEditorDialog(
                    initialIntent = initial,
                    onDismiss = { dismissed++ },
                    onConfirm = { saved = it },
                )
            }
        }
    }

    private fun showRestorable(): StateRestorationTester = StateRestorationTester(rule).apply {
        setContent {
            MaterialTheme {
                IntentEditorDialog(onDismiss = { dismissed++ }, onConfirm = { saved = it })
            }
        }
    }

    /** The text field whose label is [labelRes]. */
    private fun field(labelRes: Int): SemanticsNodeInteraction =
        rule.onNode(hasSetTextAction() and hasText(text(labelRes)))

    private fun type(labelRes: Int, value: String) {
        field(labelRes).performScrollTo().performTextInput(value)
    }

    private fun saveButton() = rule.onNodeWithText(text(R.string.common_save))

    private fun skipPresets() {
        rule.onNodeWithText(text(R.string.intent_editor_create_custom)).performClick()
    }

    private fun addExtra(key: String, value: String) {
        type(R.string.intent_editor_extra_key_label, key)
        type(R.string.intent_editor_extra_value_label, value)
        rule.onNodeWithContentDescription(text(R.string.intent_editor_add_extra_desc))
            .performScrollTo().performClick()
    }

    @Test
    fun saveNeedsANameAndAnActionOrAPackage() {
        show()
        skipPresets()
        saveButton().assertIsNotEnabled()

        type(R.string.intent_editor_name_label, "My macro")
        saveButton().assertIsNotEnabled() // a name alone resolves nothing

        type(R.string.intent_editor_action_label, "android.intent.action.VIEW")
        saveButton().assertIsEnabled()

        field(R.string.intent_editor_action_label).performScrollTo().performTextClearance()
        saveButton().assertIsNotEnabled()

        type(R.string.intent_editor_package_label, "com.example.app")
        saveButton().assertIsEnabled() // an explicit package is the other way to resolve

        field(R.string.intent_editor_name_label).performScrollTo().performTextReplacement("   ")
        saveButton().assertIsNotEnabled() // a blank name is no name
    }

    @Test
    fun savedDefinitionCarriesTheTypedFieldsAndNullsForBlankOnes() {
        show()
        skipPresets()
        type(R.string.intent_editor_name_label, "Open app")
        type(R.string.intent_editor_package_label, "com.example.app")
        type(R.string.intent_editor_class_label, "com.example.app.MainActivity")
        // Whitespace only: treated as not given.
        type(R.string.intent_editor_data_label, "   ")
        addExtra("mode", "compact")

        saveButton().performClick()

        rule.runOnIdle {
            assertEquals(
                IntentDefinition(
                    name = "Open app",
                    targetType = IntentTargetType.ACTIVITY,
                    action = null,
                    data = null,
                    type = null,
                    packageName = "com.example.app",
                    className = "com.example.app.MainActivity",
                    extras = mapOf("mode" to "compact"),
                ),
                saved,
            )
            assertEquals("saving is not a dismiss", 0, dismissed)
        }
    }

    /**
     * A value pasted with a stray space or tab (copied from a web page or a terminal) is
     * saved without it: CustomShortSwipeExecutor hands the stored strings to Intent,
     * ComponentName and Uri.parse unchanged, where "com.example.app " names no package and the
     * swipe silently does nothing (2026-12-04). Extra values keep their spaces; only the key,
     * an identifier, is trimmed.
     */
    @Test
    fun pastedFieldsAreSavedWithoutSurroundingWhitespace() {
        show()
        skipPresets()
        type(R.string.intent_editor_name_label, "  Open app ")
        type(R.string.intent_editor_action_label, " android.intent.action.VIEW  ")
        type(R.string.intent_editor_data_label, " https://example.com/a ")
        type(R.string.intent_editor_mime_label, " text/plain ")
        type(R.string.intent_editor_package_label, "com.example.app ")
        type(R.string.intent_editor_class_label, "\tcom.example.app.MainActivity ")
        addExtra(" mode ", " two words ")

        saveButton().performClick()

        rule.runOnIdle {
            assertEquals(
                IntentDefinition(
                    name = "Open app",
                    targetType = IntentTargetType.ACTIVITY,
                    action = "android.intent.action.VIEW",
                    data = "https://example.com/a",
                    type = "text/plain",
                    packageName = "com.example.app",
                    className = "com.example.app.MainActivity",
                    extras = mapOf("mode" to " two words "),
                ),
                saved,
            )
        }
    }

    @Test
    fun aPresetFillsEveryFieldAndSavesAsThePreset() {
        val preset = IntentDefinition.PRESET_ENTRIES.first { it.definition.targetType == IntentTargetType.SERVICE }
        val label = text(preset.labelRes)
        show()

        rule.onNodeWithText(label).performScrollTo().performClick()

        // The chips are gone once one is chosen.
        rule.onNodeWithText(text(R.string.intent_editor_quick_presets)).assertDoesNotExist()
        saveButton().assertIsEnabled()
        saveButton().performClick()

        rule.runOnIdle {
            // The name is the localized chip label; everything else is the preset's.
            assertEquals(preset.definition.copy(name = label), saved)
        }
    }

    @Test
    fun reAddingAnExtraKeyReplacesItsValueAndRemoveDropsIt() {
        show()
        skipPresets()
        type(R.string.intent_editor_name_label, "Extras")
        type(R.string.intent_editor_action_label, "android.intent.action.SEND")

        addExtra("k", "first")
        addExtra("k", "second")
        rule.onNodeWithText(context.getString(R.string.intent_editor_extra_row, "k", "first")).assertDoesNotExist()
        rule.onNodeWithText(context.getString(R.string.intent_editor_extra_row, "k", "second")).assertExists()

        // A blank key adds nothing (and keeps what the user typed as the value).
        type(R.string.intent_editor_extra_value_label, "orphan")
        rule.onNodeWithContentDescription(text(R.string.intent_editor_add_extra_desc))
            .performScrollTo().performClick()
        rule.onNodeWithText(context.getString(R.string.intent_editor_extra_row, "", "orphan")).assertDoesNotExist()

        saveButton().performClick()
        rule.runOnIdle { assertEquals(mapOf("k" to "second"), saved?.extras) }

        rule.onNodeWithContentDescription(text(R.string.common_remove)).performScrollTo().performClick()
        rule.onNodeWithText(context.getString(R.string.intent_editor_extra_row, "k", "second")).assertDoesNotExist()
        saveButton().performClick()
        rule.runOnIdle { assertNull("no extras left: saved as null, not an empty map", saved?.extras) }
    }

    @Test
    fun editModeStartsFromTheDefinitionAndKeepsUntouchedFields() {
        val existing = IntentDefinition(
            name = "Ping",
            targetType = IntentTargetType.BROADCAST,
            action = "com.example.PING",
            data = "content://x/1",
            type = "text/plain",
            packageName = "com.example",
            className = null,
            extras = mapOf("a" to "1", "b" to "2"),
        )
        show(existing)

        rule.onNodeWithText(text(R.string.intent_editor_title_edit)).assertExists()
        rule.onNodeWithText(text(R.string.intent_editor_quick_presets)).assertDoesNotExist()
        rule.onNode(hasSetTextAction() and hasText("com.example.PING")).assertExists()

        field(R.string.intent_editor_data_label).performScrollTo().performTextReplacement("content://x/2")
        saveButton().performClick()

        rule.runOnIdle { assertEquals(existing.copy(data = "content://x/2"), saved) }
    }

    @Test
    fun theChosenTargetTypeIsSaved() {
        show()
        skipPresets()
        type(R.string.intent_editor_name_label, "Broadcast it")
        type(R.string.intent_editor_action_label, "com.example.PING")

        rule.onNodeWithContentDescription(text(R.string.intent_editor_select_target_type_desc))
            .performScrollTo().performClick()
        rule.onNodeWithText(IntentTargetType.BROADCAST.name).performClick()
        saveButton().performClick()

        rule.runOnIdle { assertEquals(IntentTargetType.BROADCAST, saved?.targetType) }
    }

    @Test
    fun closeDismissesWithoutSaving() {
        show()
        skipPresets()
        type(R.string.intent_editor_name_label, "Unsaved")
        type(R.string.intent_editor_action_label, "android.intent.action.VIEW")

        rule.onNodeWithContentDescription(text(R.string.common_close)).performClick()

        rule.runOnIdle {
            assertEquals(1, dismissed)
            assertNull(saved)
        }
    }

    @Test
    fun theDraftAndItsExtrasSurviveRecreation() {
        val restoration = showRestorable()
        skipPresets()
        type(R.string.intent_editor_name_label, "Draft")
        type(R.string.intent_editor_action_label, "android.intent.action.SEND")
        addExtra("one", "1")
        addExtra("two", "2")

        restoration.emulateSavedInstanceStateRestore()

        // Presets stay skipped, and Save takes the restored draft as it was.
        rule.onNodeWithText(text(R.string.intent_editor_quick_presets)).assertDoesNotExist()
        saveButton().performClick()
        rule.runOnIdle {
            assertEquals(
                IntentDefinition(
                    name = "Draft",
                    action = "android.intent.action.SEND",
                    extras = mapOf("one" to "1", "two" to "2"),
                ),
                saved,
            )
        }
    }
}
