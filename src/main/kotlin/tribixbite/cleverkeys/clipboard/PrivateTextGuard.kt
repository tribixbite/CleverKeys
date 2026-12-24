package tribixbite.cleverkeys.clipboard

import android.annotation.SuppressLint
import android.view.Menu
import android.view.MenuItem

/**
 * The decisions behind [ClipboardEditField.guardsPrivateText] (#156): the paths by which a PRIVATE
 * clipboard entry's selected text could leave the IME from its inline editor without the
 * confirmation that Cut, Copy and Share ask for (ClipboardHistoryView.onEditFieldMenuItem).
 *
 *  - The text toolbar's items that hand the selection to another app: the PROCESS_TEXT
 *    activities (Translate, a dictionary, a search app; `Editor.ProcessTextIntentActionsHandler`
 *    adds each as an item carrying its intent and fires that intent BEFORE any callback of ours
 *    could refuse it), and the text classifier's assist items (Call, Open, Translate, Email; group
 *    and primary id `TextView.ID_ASSIST`, which is `android.R.id.textAssist`). They are hidden
 *    ([hideOutboundItems]); the field's classifier is also the no-op one, so no assist item is
 *    produced at all where the platform honours it.
 *  - Drag and drop of the selection out of the field: a long press inside a selection while the
 *    toolbar is up starts a global drag carrying the text (`Editor.performLongClick` →
 *    `startDragAndDrop`, `DRAG_FLAG_GLOBAL`). [startsDragOut] tells the field such a long press is
 *    coming so it can take it first; [isEditorTextDrag] recognises the drag itself (a mouse drag
 *    starts one from a move, not a long press) so the field can cancel it before any drop.
 *
 * Pure apart from the [Menu] / [MenuItem] interfaces, so the JVM tests drive it with mocks.
 */
internal object PrivateTextGuard {

    /**
     * `TextView.ID_ASSIST` (hidden), the text classifier's assist items' group and the primary
     * one's id. The constant is compiled in, so reading it on API 24–25 is harmless; no item there
     * carries it.
     */
    @SuppressLint("InlinedApi")
    const val TEXT_ASSIST_ID: Int = android.R.id.textAssist

    /** The class of the local state `Editor.startDragAndDrop` gives a text drag (seen by name only). */
    const val EDITOR_DRAG_STATE_CLASS: String = "android.widget.Editor\$DragLocalState"

    /** The platform editor's own items: they change or copy the field's text, and Share asks first. */
    @SuppressLint("InlinedApi")
    private val EDITOR_ITEM_IDS = setOf(
        android.R.id.selectAll, android.R.id.cut, android.R.id.copy, android.R.id.paste,
        android.R.id.pasteAsPlainText, android.R.id.replaceText, android.R.id.undo, android.R.id.redo,
        android.R.id.shareText,
    )

    /**
     * Whether a text-toolbar item with [itemId] in [groupId] may hand the selection to another app
     * without asking: any item that carries an intent (PROCESS_TEXT), the assist items, and any
     * item that is not the platform editor's own ([EDITOR_ITEM_IDS]). A phone maker's action has
     * its own id and often no intent, so nothing tells where it sends the text (v2.0 audit L-20);
     * Autofill sends the field to the autofill service. Share is allowed: the editor asks before
     * it shares (ClipboardHistoryView.confirmPrivateShare).
     */
    fun isOutbound(itemId: Int, groupId: Int, hasIntent: Boolean): Boolean =
        hasIntent || groupId == TEXT_ASSIST_ID || itemId !in EDITOR_ITEM_IDS

    /** [isOutbound] for a [MenuItem]. */
    fun isOutbound(item: MenuItem): Boolean = isOutbound(item.itemId, item.groupId, item.intent != null)

    /**
     * Hide and disable every [isOutbound] item of [menu] (the floating toolbar shows only items
     * that are visible and enabled). Items are hidden rather than removed: PROCESS_TEXT items all
     * share the id `Menu.NONE`, so `removeItem(id)` could not tell them apart. Returns how many
     * were hidden.
     */
    fun hideOutboundItems(menu: Menu): Int {
        var hidden = 0
        for (i in 0 until menu.size()) {
            val item = menu.getItem(i)
            if (isOutbound(item)) {
                item.isVisible = false
                item.isEnabled = false
                hidden++
            }
        }
        return hidden
    }

    /**
     * Whether a long press that went down on [touchOffset] would drag the selection
     * ([selStart], [selEnd], either order) out of the field: there is a selection and the touch is
     * inside it, as `Editor.touchPositionIsInSelection` decides. A negative [touchOffset] (no
     * touch, e.g. an accessibility long click) never is.
     */
    fun startsDragOut(selStart: Int, selEnd: Int, touchOffset: Int): Boolean {
        if (touchOffset < 0 || selStart < 0 || selEnd < 0) return false
        val lo = minOf(selStart, selEnd)
        val hi = maxOf(selStart, selEnd)
        return lo != hi && touchOffset >= lo && touchOffset < hi
    }

    /** Whether a drag's [localState] is a TextView's own text drag (`Editor.DragLocalState`). */
    fun isEditorTextDrag(localState: Any?): Boolean = isEditorTextDragClass(localState?.javaClass?.name)

    /** [isEditorTextDrag] by the local state's class name (the JVM test cannot make the platform's). */
    fun isEditorTextDragClass(className: String?): Boolean = className == EDITOR_DRAG_STATE_CLASS
}
