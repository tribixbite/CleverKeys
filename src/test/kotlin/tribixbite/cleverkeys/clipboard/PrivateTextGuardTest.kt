package tribixbite.cleverkeys.clipboard

import android.content.Intent
import android.view.Menu
import android.view.MenuItem
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Test

/**
 * #156: the decisions that keep a PRIVATE clipboard entry's selection inside the IME while it is
 * edited, apart from the confirmations Cut, Copy and Share ask for (ClipboardEditField
 * .guardsPrivateText). Mock tier: [Menu] / [MenuItem] are android.jar interfaces.
 */
class PrivateTextGuardTest {

    /** A toolbar item as the Editor builds it: [id] in [group], carrying an intent or not. */
    private fun item(id: Int, group: Int = Menu.NONE, withIntent: Boolean = false): MenuItem {
        val item = mockk<MenuItem>(relaxed = true)
        every { item.itemId } returns id
        every { item.groupId } returns group
        every { item.intent } returns if (withIntent) mockk<Intent>() else null
        return item
    }

    private fun menuOf(vararg items: MenuItem): Menu {
        val menu = mockk<Menu>()
        every { menu.size() } returns items.size
        every { menu.getItem(any()) } answers { items[firstArg()] }
        return menu
    }

    @Test
    fun processTextAndAssistItemsAreOutbound() {
        assertWithMessage("a PROCESS_TEXT item (Translate, a dictionary) carries its intent")
            .that(PrivateTextGuard.isOutbound(Menu.NONE, Menu.NONE, hasIntent = true)).isTrue()
        assertWithMessage("the classifier's primary assist item (Call, Open)")
            .that(PrivateTextGuard.isOutbound(PrivateTextGuard.TEXT_ASSIST_ID, PrivateTextGuard.TEXT_ASSIST_ID, false)).isTrue()
        assertWithMessage("a secondary assist item (its own id, the assist group)")
            .that(PrivateTextGuard.isOutbound(Menu.NONE, PrivateTextGuard.TEXT_ASSIST_ID, false)).isTrue()
    }

    @Test
    fun theEditorsOwnItemsStay() {
        for (id in listOf(android.R.id.cut, android.R.id.copy, android.R.id.paste, android.R.id.selectAll, android.R.id.shareText)) {
            assertWithMessage("item $id is the editor's own (Share asks first)")
                .that(PrivateTextGuard.isOutbound(id, Menu.NONE, hasIntent = false)).isFalse()
        }
    }

    /** v2.0 audit L-20: a maker's own item (Samsung's, Xiaomi's) carries no intent and an unknown id. */
    @Test
    fun unknownOemActionWithoutIntentIsHiddenByAllowlist() {
        assertThat(PrivateTextGuard.isOutbound(0x7f0a1234, Menu.NONE, hasIntent = false)).isTrue()
        assertWithMessage("Autofill hands the field to the autofill service")
            .that(PrivateTextGuard.isOutbound(android.R.id.autofill, Menu.NONE, hasIntent = false)).isTrue()
        for (id in listOf(android.R.id.undo, android.R.id.redo, android.R.id.pasteAsPlainText, android.R.id.replaceText)) {
            assertWithMessage("item $id edits the field only")
                .that(PrivateTextGuard.isOutbound(id, Menu.NONE, hasIntent = false)).isFalse()
        }
    }

    /**
     * The toolbar of a private entry shows no outbound item. Without the hiding, the PROCESS_TEXT
     * item fired its intent with the selection: the Editor runs it before any callback.
     */
    @Test
    fun hideOutboundItemsHidesOnlyThem() {
        val cut = item(android.R.id.cut)
        val share = item(android.R.id.shareText)
        val translate = item(Menu.NONE, withIntent = true)
        val call = item(PrivateTextGuard.TEXT_ASSIST_ID, group = PrivateTextGuard.TEXT_ASSIST_ID)

        assertThat(PrivateTextGuard.hideOutboundItems(menuOf(cut, share, translate, call))).isEqualTo(2)

        for (gone in listOf(translate, call)) {
            verify { gone.isVisible = false }
            verify { gone.isEnabled = false }
        }
        for (kept in listOf(cut, share)) {
            verify(exactly = 0) { kept.isVisible = any() }
            verify(exactly = 0) { kept.isEnabled = any() }
        }
    }

    /** `Editor.touchPositionIsInSelection`: a long press there drags the text out. */
    @Test
    fun aLongPressInsideTheSelectionWouldDragItOut() {
        assertThat(PrivateTextGuard.startsDragOut(19, 27, 19)).isTrue()
        assertThat(PrivateTextGuard.startsDragOut(19, 27, 26)).isTrue()
        assertWithMessage("either selection order").that(PrivateTextGuard.startsDragOut(27, 19, 22)).isTrue()
    }

    @Test
    fun otherLongPressesAreThePlatforms() {
        assertWithMessage("past the selection's end").that(PrivateTextGuard.startsDragOut(19, 27, 27)).isFalse()
        assertWithMessage("before it").that(PrivateTextGuard.startsDragOut(19, 27, 18)).isFalse()
        assertWithMessage("a caret, no selection").that(PrivateTextGuard.startsDragOut(22, 22, 22)).isFalse()
        assertWithMessage("no touch (an accessibility long click)").that(PrivateTextGuard.startsDragOut(19, 27, -1)).isFalse()
    }

    @Test
    fun onlyATextViewsOwnDragIsRecognised() {
        assertThat(PrivateTextGuard.isEditorTextDragClass("android.widget.Editor\$DragLocalState")).isTrue()
        assertThat(PrivateTextGuard.isEditorTextDragClass("android.widget.Editor")).isFalse()
        assertThat(PrivateTextGuard.isEditorTextDragClass(null)).isFalse()
        assertWithMessage("a drag with no local state").that(PrivateTextGuard.isEditorTextDrag(null)).isFalse()
        assertWithMessage("another app's or view's state").that(PrivateTextGuard.isEditorTextDrag("text")).isFalse()
    }
}
