package tribixbite.cleverkeys

import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Maintainer r44 (2026-12-01): the tag panel's "Tag already exists" line stayed on screen while a
 * different tag was typed, until the next successful Add. A refusal is about the text that was
 * refused, so any edit of the field (the keyboard writes the Editable directly) clears it.
 * Real views (the mock tier cannot construct them); nothing is saved: the only Add refused.
 */
@RunWith(AndroidJUnit4::class)
class ClipboardTagPanelErrorTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private fun views(root: View): List<View> =
        if (root is ViewGroup) listOf(root) + (0 until root.childCount).flatMap { views(root.getChildAt(it)) } else listOf(root)

    @Test
    fun aRefusedTagsMessageGoesAtTheNextEditOfTheField() {
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.Dark)
            val container = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            val entry = ClipboardEntry(content = "tag panel error test", timestamp = 1_700_000_000_000L, tags = listOf("work"))
            val field: EditText? = ClipboardTagPanel.populate(
                container, context, ClipboardHistoryService.get_service(context), ClipboardTab.PINNED, entry,
                onTagsChanged = {}, onClose = {},
            )
            assertNotNull("the Pinned tab has a tag panel", field)
            val add = views(container).filterIsInstance<TextView>()
                .single { it !is EditText && it.text.toString() == context.getString(R.string.clipboard_tag_add) }
            val duplicate = context.getString(R.string.clipboard_tag_error_duplicate)

            field!!.setText("work")
            add.performClick()
            val error = views(container).filterIsInstance<TextView>().single { it.text.toString() == duplicate }
            assertEquals("adding a tag the entry has is refused, visibly", View.VISIBLE, error.visibility)
            assertEquals("the refused text stays in the field to fix", "work", field.text.toString())

            field.text.append('s')
            assertEquals("typing another tag clears the refusal", View.GONE, error.visibility)

            field.text.clear()
            add.performClick()
            assertEquals("an empty Add is refused", View.VISIBLE, error.visibility)
            field.text.append('w')
            assertEquals("and that refusal goes at the next letter too", View.GONE, error.visibility)
        }
    }

    /**
     * The other half of 4804f299e: a chip change rebuilds the chips and the refusal with them.
     * Removing the entry's "work" chip writes its tags for a content no Pinned row holds (this
     * test's own text), so the database update matches no row and nothing is stored.
     */
    @Test
    fun aChipChangeClearsTheRefusal() {
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.Dark)
            val container = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            val entry = ClipboardEntry(content = "tag panel chip test ${System.nanoTime()}", timestamp = 1_700_000_000_000L, tags = listOf("work"))
            val field = ClipboardTagPanel.populate(
                container, context, ClipboardHistoryService.get_service(context), ClipboardTab.PINNED, entry,
                onTagsChanged = {}, onClose = {},
            )!!
            val add = views(container).filterIsInstance<TextView>()
                .single { it !is EditText && it.text.toString() == context.getString(R.string.clipboard_tag_add) }
            val duplicate = context.getString(R.string.clipboard_tag_error_duplicate)

            field.setText("work")
            add.performClick()
            val error = views(container).filterIsInstance<TextView>().single { it.text.toString() == duplicate }
            assertEquals("the duplicate is refused, visibly", View.VISIBLE, error.visibility)

            // The removable chip reads "work  ×" (createChip); tapping it removes the tag.
            views(container).filterIsInstance<TextView>()
                .single { it !is EditText && it.text.toString().startsWith("work") && it.text.toString().endsWith("×") }
                .performClick()
            assertEquals("a chip change clears the refusal", View.GONE, error.visibility)
            assertEquals("the field's text is left for the user", "work", field.text.toString())
        }
    }

    /**
     * 022fc76be: the input row (field, Add, close) is the panel's first child, so the short
     * landscape pane shows it before the chips. Asserted on the real view tree, not the source order.
     */
    @Test
    fun theInputRowIsThePanelsFirstChild() {
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.Dark)
            val container = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            val entry = ClipboardEntry(content = "tag panel order test", timestamp = 1_700_000_000_000L, tags = listOf("work"))
            val field = ClipboardTagPanel.populate(
                container, context, ClipboardHistoryService.get_service(context), ClipboardTab.TODOS, entry,
                onTagsChanged = {}, onClose = {},
            )
            assertNotNull("the To-dos tab has a tag panel", field)
            val first = container.getChildAt(0)
            val firstRow = views(first)
            assertEquals("the field is in the first row", true, firstRow.any { it === field })
            assertEquals(
                "Add is in the first row too", true,
                firstRow.filterIsInstance<TextView>().any { it.text.toString() == context.getString(R.string.clipboard_tag_add) },
            )
            assertEquals(
                "and the close button", true,
                firstRow.any { it.contentDescription?.toString() == context.getString(R.string.clipboard_close_tag_panel) },
            )
        }
    }

    /**
     * Audit 2026-12-24 M-40: under a light custom theme the pane's context is still the dark base
     * style, and the panel drew its near-white text on the theme's light background.
     */
    @Test
    fun populateUsesRuntimeColorsOnLightRuntimeThemeOverDarkXmlContext() {
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.Dark)
            val container = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            val entry = ClipboardEntry(content = "tag panel colour test", timestamp = 1_700_000_000_000L, tags = listOf("work"))
            val colors = ClipboardPaneThemePolicy.RuntimeColors(
                keyboardBackground = 0xFFFFFFFF.toInt(), key = 0xFFE0E0E0.toInt(), label = 0xFF111111.toInt(),
                subLabel = 0xFF555555.toInt(), activated = 0xFF0066CC.toInt(),
            )
            val field = ClipboardTagPanel.populate(
                container, context, ClipboardHistoryService.get_service(context), ClipboardTab.PINNED, entry,
                onTagsChanged = {}, onClose = {}, runtimeColors = colors,
            )!!
            assertEquals("typed text", colors.label, field.currentTextColor)
            assertEquals("hint", colors.subLabel, field.currentHintTextColor)
            val texts = views(container).filterIsInstance<TextView>()
            val chip = texts.single { it !is EditText && it.text.toString().startsWith("work") }
            assertEquals("chip text", colors.label, chip.currentTextColor)
            val heading = texts.single { it.text.toString() == context.getString(R.string.clipboard_current_tags) }
            assertEquals("section heading", colors.subLabel, heading.currentTextColor)
        }
    }
}
