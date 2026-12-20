package tribixbite.cleverkeys

import android.content.Intent
import android.os.Build
import android.view.ActionMode
import android.view.ContextThemeWrapper
import android.view.Menu
import android.view.MenuInflater
import android.view.View
import android.view.textclassifier.TextClassifier
import android.widget.PopupMenu
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.clipboard.ClipboardEditField
import tribixbite.cleverkeys.clipboard.PrivateTextGuard

/**
 * #156 on a real [ClipboardEditField]: while it guards a PRIVATE entry's text
 * ([ClipboardEditField.guardsPrivateText]) its text classifier is the no-op one and its selection
 * toolbar hides the items that hand the selection to another app (PROCESS_TEXT, the classifier's
 * assist items); off again, the platform's classifier and toolbar return. The JVM tests cover the
 * decisions (PrivateTextGuardTest) and the list's wiring (ClipboardEditCutFollowTest); this one the
 * platform calls they rely on. The long press and drag paths need a device check (memory/todo.md).
 */
@RunWith(AndroidJUnit4::class)
class ClipboardPrivateTextGuardFieldTest {

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private fun newField(): ClipboardEditField =
        ClipboardEditField(ContextThemeWrapper(instrumentation.targetContext, android.R.style.Theme_DeviceDefault))

    @Test
    fun aGuardedFieldUsesTheNoOpClassifierAndGivesThePlatformsBack() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return // no TextClassifier before API 26
        onMain {
            val field = newField()
            val platform = field.textClassifier
            field.guardsPrivateText = true
            assertSame("a private entry's field classifies nothing", TextClassifier.NO_OP, field.textClassifier)
            field.guardsPrivateText = false
            assertEquals("the platform's classifier is back", platform.javaClass, field.textClassifier.javaClass)
            if (platform !== TextClassifier.NO_OP) assertNotSame(TextClassifier.NO_OP, field.textClassifier)
        }
    }

    @Test
    fun aGuardedToolbarHidesOtherAppsActionsAndKeepsTheEditorsOwn() {
        onMain {
            val field = newField()
            val callback = field.customSelectionActionModeCallback
            assertNotNull("the field filters its selection toolbar", callback)

            fun toolbar(): Menu {
                val menu = PopupMenu(field.context, field).menu
                menu.add(Menu.NONE, android.R.id.cut, 0, "Cut")
                menu.add(Menu.NONE, android.R.id.shareText, 1, "Share")
                menu.add(Menu.NONE, Menu.NONE, 2, "Translate").intent = Intent(Intent.ACTION_PROCESS_TEXT)
                menu.add(PrivateTextGuard.TEXT_ASSIST_ID, PrivateTextGuard.TEXT_ASSIST_ID, 3, "Call")
                return menu
            }
            fun visible(menu: Menu) = (0 until menu.size()).filter { menu.getItem(it).isVisible }.map { menu.getItem(it).title.toString() }

            val ordinary = toolbar()
            assertTrue(callback!!.onPrepareActionMode(NoActionMode, ordinary))
            assertEquals("an ordinary entry's toolbar is the platform's", listOf("Cut", "Share", "Translate", "Call"), visible(ordinary))

            field.guardsPrivateText = true
            val private = toolbar()
            assertTrue(callback.onPrepareActionMode(NoActionMode, private))
            assertEquals("a private entry's toolbar keeps only the editor's own items", listOf("Cut", "Share"), visible(private))
            assertTrue("a click on an assist item is swallowed", callback.onActionItemClicked(NoActionMode, private.getItem(3)))
            assertFalse("Cut stays the editor's", callback.onActionItemClicked(NoActionMode, private.getItem(0)))
        }
    }

    /** The callback reads nothing from its mode; ActionMode is abstract, so a do-nothing one. */
    private object NoActionMode : ActionMode() {
        override fun setTitle(title: CharSequence?) = Unit
        override fun setTitle(resId: Int) = Unit
        override fun setSubtitle(subtitle: CharSequence?) = Unit
        override fun setSubtitle(resId: Int) = Unit
        override fun setCustomView(view: View?) = Unit
        override fun invalidate() = Unit
        override fun finish() = Unit
        override fun getMenu(): Menu? = null
        override fun getTitle(): CharSequence? = null
        override fun getSubtitle(): CharSequence? = null
        override fun getCustomView(): View? = null
        override fun getMenuInflater(): MenuInflater? = null
    }
}
