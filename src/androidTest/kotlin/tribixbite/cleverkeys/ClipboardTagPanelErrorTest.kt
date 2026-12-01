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
}
