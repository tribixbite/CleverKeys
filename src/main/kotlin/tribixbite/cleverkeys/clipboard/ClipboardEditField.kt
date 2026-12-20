package tribixbite.cleverkeys.clipboard

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.text.Layout
import android.text.Selection
import android.util.AttributeSet
import android.view.ActionMode
import android.view.DragEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.textclassifier.TextClassifier
import android.widget.EditText

/**
 * The clipboard pane's inline entry editor (`clipboard_entry_edit_field`), an [EditText] the IME
 * owns: the keyboard writes it with setText / setSelection (ClipboardHistoryView), and touches on
 * it are the platform's own (caret, selection handles, the text toolbar). Two things differ from a
 * stock EditText (maintainer 2026-11-26, a URL that wraps mid-word):
 *
 *  - A tap at the end of a line that wraps inside a word puts the caret AFTER the line's last
 *    character ([getOffsetForPosition] → [SoftWrapTap]); the platform puts it before. A drag that
 *    selects across such a line end, or drags the caret there, does the same ([onTouchEvent]),
 *    and so do the end selection handle and the caret's own handle dragged to it
 *    ([correctEndHandleDrag], [correctCaretHandleDrag]).
 *  - Every caret / selection change is reported to [selectionListener], so the view's tracked
 *    caret (what a row re-bind puts back after its setText) follows where the user tapped, dragged
 *    a handle or long-pressed. Before, only the keyboard's own edits moved the tracked caret, so a
 *    re-bind (a refused save showing its reason, a page move, a load landing during the edit) put
 *    the caret back where the keyboard last left it: "it is just in the wrong place".
 *  - While a PRIVATE entry is edited ([guardsPrivateText], #156), its selected text cannot leave
 *    the IME through the text toolbar's other apps' actions or a drag; the toolbar's Cut, Copy and
 *    Share ask first ([textMenuHandler]).
 *
 * A plain [EditText], not AppCompatEditText: the IME's theme is never a Theme.AppCompat
 * (same reason as `EmojiGridView.EmojiView`).
 */
@SuppressLint("AppCompatCustomView") // AppCompat widgets cannot work in the IME's theme
class ClipboardEditField @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : EditText(context, attrs) {

    /**
     * Told the new selection ([start], [end]) after every change, the keyboard's own setText /
     * setSelection included (they leave the tracked caret where they set it anyway). Null until
     * the list binds the row; the platform calls [onSelectionChanged] from TextView's constructor,
     * before this property's initializer runs, which is why it is nullable and read defensively.
     */
    var selectionListener: ((start: Int, end: Int) -> Unit)? = null

    override fun onSelectionChanged(selStart: Int, selEnd: Int) {
        super.onSelectionChanged(selStart, selEnd)
        selectionListener?.invoke(selStart, selEnd)
        if (constructed) {
            correctEndHandleDrag(selStart, selEnd)
            correctCaretHandleDrag(selStart, selEnd)
        }
    }

    /**
     * False while TextView's constructor runs: it calls [onSelectionChanged] before this class's
     * property initializers, when every field below still holds its JVM default.
     */
    private val constructed: Boolean = true

    /** The selection the last [onSelectionChanged] reported, to tell which end moved. */
    private var lastSelStart = -1
    private var lastSelEnd = -1

    /** The end this view last moved to a line end for the end handle, or -1. */
    private var handleCorrectedEnd = -1

    /**
     * The offset the end handle put the selection's end on before this view moved it to
     * [handleCorrectedEnd] (the platform's clamp, on the line the handle is dragged along), or -1.
     * While the end stays on [handleCorrectedEnd] the handle is told this instead
     * ([getSelectionEnd]).
     */
    private var endHandleClamp = -1

    /**
     * The end selection handle dragged along a line that wraps inside a word stopped before the
     * line's last character (maintainer 2026-12-01: "select text by tapping to activate text
     * selection then swiping straight across … misses the last character for lines that wrap").
     * The handle maps the finger through the package-private `getOffsetAtCoordinate`, and its
     * touches arrive in its own popup window, never here, so the only hook is this selection
     * change. When the END handle (anchor unchanged, focus moved, a real selection) lands on a
     * wrap clamp, the end moves to the line end ([SoftWrapTap.offsetForEndHandle]).
     *
     * A handle move is recognised by `Editor$SelectionHandleView` on the call stack (read only
     * once the cheap checks say a correction is due): the keyboard's own Shift+arrow selection,
     * a tap, Select all and undo come from elsewhere and keep the platform's offsets. If a
     * vendor renames the class, the platform's behaviour simply stands.
     *
     * The correction is posted, not done inside this callback (it runs inside the text's span
     * notification). From then on the handle is told the clamp ([getSelectionEnd]). Should that
     * not reach a vendor's handle, it adopts the corrected end at the next redraw and writes the
     * clamp again on the next move; that write would buzz (`TEXT_HANDLE_MOVE`), so haptics are
     * off for it and back on in the same posted step.
     */
    private fun correctEndHandleDrag(selStart: Int, selEnd: Int) {
        val prevStart = lastSelStart
        val prevEnd = lastSelEnd
        val correctedBefore = handleCorrectedEnd
        lastSelStart = selStart
        lastSelEnd = selEnd
        // The end left the corrected line end (whoever moved it): the handle is told the truth again.
        if (selEnd != handleCorrectedEnd) forgetHandleCorrection()
        // The start handle's moves fail this too: its clamp stands (SoftWrapTap.endMovedAlone).
        if (!SoftWrapTap.endMovedAlone(prevStart, prevEnd, selStart, selEnd)) return
        val layout = layout ?: return
        val end = lineEndAt(layout, layout.getLineForOffset(selEnd)) ?: return
        val corrected = SoftWrapTap.offsetForEndHandle(selEnd, end)
        if (corrected == selEnd || !calledFromSelectionHandle()) return
        // The platform putting the clamp back after an earlier correction: its buzz is not a move.
        val silence = prevEnd == correctedBefore && isHapticFeedbackEnabled
        if (silence) isHapticFeedbackEnabled = false
        post {
            if (silence) isHapticFeedbackEnabled = true
            val content = text ?: return@post
            if (selectionStart == selStart && selectionEnd == selEnd && corrected <= content.length) {
                handleCorrectedEnd = corrected
                endHandleClamp = selEnd
                Selection.setSelection(content, selStart, corrected)
            }
        }
    }

    private fun forgetHandleCorrection() {
        handleCorrectedEnd = -1
        endHandleClamp = -1
    }

    /** The line end this view last moved the caret to for the caret's handle, or -1. */
    private var caretHandleCorrected = -1

    /** The clamp the caret's handle had put the caret on then (what it is told, [getSelectionStart]), or -1. */
    private var caretHandleClamp = -1

    /**
     * The caret dragged by its own handle (the teardrop below it) to the end of a line that wraps
     * inside a word stopped before the line's last character too (Saga .83, 2026-12-01: typing
     * there gave `ClipboardEditFielxd.kt`). Where the platform forwards that handle's touches to
     * the field (`InsertionHandleView.touchThrough`) the drag is corrected in [onTouchEvent], with
     * the finger's position. Where the handle is a window that moves the caret itself (Android
     * 13, Saga .144: `InsertionHandleView.updateSelection`), the finger is unknown, as for the end
     * selection handle, and the same rule applies: a caret that handle puts on the clamp goes to
     * the line end ([SoftWrapTap.offsetForCaretHandle]), and the handle is told the clamp from
     * then on ([getSelectionStart]) so that it stays under the line it is dragged along and
     * follows the finger back.
     *
     * The cost: there, the caret's handle cannot leave the caret between such a line's last two
     * characters. A tap on the last character's leading half does, and so do the arrow keys.
     */
    private fun correctCaretHandleDrag(selStart: Int, selEnd: Int) {
        if (selStart != caretHandleCorrected || selEnd != selStart) forgetCaretCorrection()
        if (selStart != selEnd || selStart < 0) return
        val layout = layout ?: return
        val end = lineEndAt(layout, layout.getLineForOffset(selStart)) ?: return
        val corrected = SoftWrapTap.offsetForCaretHandle(selStart, end)
        if (corrected == selStart || !writtenByTheCaretHandle()) return
        post {
            val content = text ?: return@post
            if (selectionStart == selStart && selectionEnd == selStart && corrected <= content.length) {
                caretHandleCorrected = corrected
                caretHandleClamp = selStart
                Selection.setSelection(content, corrected)
            }
        }
    }

    private fun forgetCaretCorrection() {
        caretHandleCorrected = -1
        caretHandleClamp = -1
    }

    /** Whether the running selection change is the caret handle's own window moving the caret. */
    private fun writtenByTheCaretHandle(): Boolean = Thread.currentThread().stackTrace.any {
        it.className == INSERTION_HANDLE_CLASS && it.methodName == HANDLE_WRITE_METHOD
    }

    /**
     * The selection's start, except for the caret's handle while the caret is on the line end
     * this view moved it to ([correctCaretHandleDrag]): the handle is told the clamp it chose,
     * for the reasons given at [getSelectionEnd]. Without it the handle jumped to the next line's
     * start at the next redraw and wrote the clamp back on the finger's next move.
     */
    override fun getSelectionStart(): Int {
        val start = super.getSelectionStart()
        if (!constructed || caretHandleCorrected < 0 || start != caretHandleCorrected || caretHandleClamp < 0) return start
        return if (askedByAHandleAboutItself("getSelectionStart", INSERTION_HANDLE_CLASS)) caretHandleClamp else start
    }

    /**
     * The selection's end, except for the end selection handle while the end is the line end
     * this view moved it to ([correctEndHandleDrag]): the handle is told the offset it chose
     * itself, the platform's clamp on the line it is dragged along.
     *
     * That line end is also the next line's first offset, and a handle that reads it takes
     * itself to be on the NEXT line (`HandleView.positionAtCursorOffset`, at each redraw). A
     * move back along the line the finger is on then counts as a move to another line, which
     * snaps to a word end (`SelectionHandleView.updatePosition`): the end stuck at the line end
     * until the finger left the word, or, in a token that spans lines (a hash), jumped FORWARD to
     * the token's end (reproduced on a Saga, Android 13, 2026-12-01). It also wrote the clamp
     * back on every move, which this view corrected again, 30 times a second. Told the clamp, the
     * handle stays where it put itself: it hangs under the line's end, moves back character by
     * character, and writes the clamp only when it really returns to it.
     *
     * Only `SelectionHandleView.getCurrentCursorOffset` is answered so (the handle's question
     * about ITSELF; the start handle asks for the start there). Everything else — the start
     * handle reading the other end, the highlight, Copy, the keyboard — gets the real end. The
     * call stack is read only while a correction is in place.
     */
    override fun getSelectionEnd(): Int {
        val end = super.getSelectionEnd()
        // `constructed` is false inside TextView's constructor, where the fields are still 0.
        if (!constructed || handleCorrectedEnd < 0 || end != handleCorrectedEnd || endHandleClamp < 0) return end
        return if (askedByAHandleAboutItself("getSelectionEnd", SELECTION_HANDLE_CLASS)) endHandleClamp else end
    }

    /**
     * Whether the running call of this class's [getter] comes straight from [handleClass]'s
     * `getCurrentCursorOffset()`, the handle asking where it stands itself.
     */
    private fun askedByAHandleAboutItself(getter: String, handleClass: String): Boolean {
        val stack = Thread.currentThread().stackTrace
        val self = stack.indexOfFirst { it.methodName == getter && it.className == OWN_CLASS }
        val caller = stack.getOrNull(self + 1)
        return self >= 0 && caller != null &&
            caller.className == handleClass && caller.methodName == HANDLE_OWN_OFFSET_METHOD
    }

    /** An edit can shift the selection without a selection change: the remembered offsets are stale. */
    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        if (constructed) {
            forgetHandleCorrection()
            forgetCaretCorrection()
        }
    }

    /** Whether the running selection change comes from a selection handle's drag. */
    private fun calledFromSelectionHandle(): Boolean =
        Thread.currentThread().stackTrace.any { it.className == SELECTION_HANDLE_CLASS }

    /**
     * Offered the text toolbar's / context menu's action first (a long press, a double tap, the
     * caret's Paste bubble); true when it handled the action, and then the platform's own does not
     * run. The list binds it to the editor's own cut, copy and paste, so those keep the editor's
     * rules: the #156 private-entry confirmation (the platform's copy put a private entry's text
     * on Android's clipboard without asking) and an undo step (2026-11-26). Null outside an edit:
     * everything is the platform's.
     */
    var textMenuHandler: ((id: Int) -> Boolean)? = null

    override fun onTextContextMenuItem(id: Int): Boolean =
        textMenuHandler?.invoke(id) == true || super.onTextContextMenuItem(id)

    /**
     * True while the entry being edited is PRIVATE (#156; the list sets it on every bind of the
     * edited row and clears it when the field is recycled). Cut, Copy and Share ask first
     * ([textMenuHandler]); every other way the platform offers to hand the selection to another
     * app is closed while this is on ([PrivateTextGuard] has the paths):
     *
     *  - the text classifier is the no-op one (API 26+), so the platform makes no assist items
     *    (Call, Open, Translate) and no smart selection; off again, the platform's default returns;
     *  - the toolbar's PROCESS_TEXT and assist items that do appear are hidden
     *    ([PrivateTextMenuFilter]);
     *  - a long press inside the selection, which would drag the text out, is taken by this view
     *    ([onLongPress]), and a text drag that starts anyway (a mouse) is cancelled at its start,
     *    before any drop ([onDragEvent]).
     *
     * Off (an ordinary entry, no edit), the platform's behaviour is unchanged.
     */
    var guardsPrivateText: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            // null puts back the platform's default classifier (TextView.getTextClassifier).
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) setTextClassifier(if (value) TextClassifier.NO_OP else null)
        }

    /**
     * The offset the current touch went down on, or -1 outside a touch: what [onLongPress] asks
     * about, as the Editor asks its own last-down position.
     */
    private var downOffset = -1

    /**
     * The custom selection-toolbar callback: hides the outbound items of a private entry's toolbar
     * ([PrivateTextGuard.hideOutboundItems]). The Editor adds the PROCESS_TEXT items after this
     * callback's create and fires them before its click, so the hiding happens on prepare, which
     * runs after both and again on every refresh of the toolbar. A click on an assist item, which
     * does reach this callback first, is swallowed as well. For an ordinary entry it changes nothing.
     */
    private inner class PrivateTextMenuFilter : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean = true

        override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean {
            if (guardsPrivateText) PrivateTextGuard.hideOutboundItems(menu)
            return true
        }

        override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean =
            guardsPrivateText && PrivateTextGuard.isOutbound(item)

        override fun onDestroyActionMode(mode: ActionMode) = Unit
    }

    /**
     * A long press on a private entry's selection, where the platform would drag the text out of
     * the field ([PrivateTextGuard.startsDragOut]), is consumed here. The View then reports the
     * long press as handled, so the Editor neither drags nor reselects, and the selection and its
     * toolbar stay. Every other long press (and every long press on an ordinary entry) is the
     * platform's.
     */
    private fun onLongPress(): Boolean =
        guardsPrivateText && PrivateTextGuard.startsDragOut(selectionStart, selectionEnd, downOffset)

    /**
     * A text drag from a TextView of the IME starting while a private entry is edited (the mouse
     * path, which does not go through a long press) is cancelled on its start, before any window
     * can receive a drop; drop targets see the text only at the drop. The field stays out of that
     * drag. Every other drag event (a drop INTO the field included) is the platform's.
     */
    override fun onDragEvent(event: DragEvent): Boolean {
        if (event.action == DragEvent.ACTION_DRAG_STARTED && guardsPrivateText &&
            PrivateTextGuard.isEditorTextDrag(event.localState)
        ) {
            cancelDragAndDrop()
            return false
        }
        return super.onDragEvent(event)
    }

    init {
        customSelectionActionModeCallback = PrivateTextMenuFilter()
        setOnLongClickListener { onLongPress() }
    }

    /**
     * The platform's offset for a touch at ([x], [y]), with the soft-wrap correction of
     * [SoftWrapTap]. The Editor maps a tap (and a long press, a double tap, a drop) through this
     * public method, so overriding it moves exactly those; a drag across the text goes through the
     * package-private `getOffsetAtCoordinate` and is corrected afterwards in [onTouchEvent].
     */
    override fun getOffsetForPosition(x: Float, y: Float): Int {
        val platform = super.getOffsetForPosition(x, y)
        if (platform < 0) return platform
        val layout = layout ?: return platform
        val end = lineEndAt(layout, layout.getLineForOffset(platform)) ?: return platform
        return SoftWrapTap.offsetForTap(platform, localX(x), end)
    }

    /**
     * Whether this view switched off its haptic feedback for the drag correction below, so it puts
     * back exactly what it changed.
     */
    private var hapticsSuppressedForDrag = false

    /**
     * A drag across the text — a long press or double tap and then a swipe, which selects
     * (maintainer 2026-12-01: "select text by tapping to activate text selection then swiping
     * straight across … misses the last character for lines that wrap"), or dragging the caret
     * itself — is mapped by the Editor through `getOffsetAtCoordinate`, which this class cannot
     * override, so a swipe to the end of a line that wraps inside a word stopped before its last
     * character, exactly as a tap did. After the platform handles each move, a moving end it put
     * on that clamp, with the finger past the last character's midpoint, goes after the character
     * ([SoftWrapTap.offsetForDrag], the tap rule).
     *
     * The rule is applied on every move (and the lift) of a gesture in which the platform has
     * moved the end or the caret ([SoftWrapTap.DragEnd]), not only on the move that changed the
     * selection. The platform reaches the clamp while the finger is still over the SECOND-last
     * character, from its midpoint on, and then changes nothing more however far the finger goes;
     * corrected only on that one move, a drag at a finger's speed never got past the clamp (Saga,
     * 2026-12-01: 7 px a move ended on 26 of 27), and only a flick that crossed both midpoints
     * within one move did. A gesture in which the platform never moved the end — a tap, a scroll,
     * a long press held still, a selection whose START is being dragged — is left alone, so a
     * caret the user placed never moves under a still or scrolling finger.
     *
     * The Editor puts the clamp back on every move and buzzes (`TEXT_HANDLE_MOVE`) whenever that
     * differs from the current selection, so with the corrected end in place, each move would
     * buzz. While the end is the corrected one, haptics are off for the platform's handling and
     * back on after it; the one tick lost is a move that left the line end.
     *
     * A selection HANDLE's drag never reaches this method (the handles are popup windows); the
     * end handle is corrected from [onSelectionChanged] instead. The caret's handle reaches it
     * only where the platform forwards its touches to the field (`InsertionHandleView.touchThrough`);
     * elsewhere it is corrected from [onSelectionChanged] as well ([correctCaretHandleDrag]).
     */
    @SuppressLint("ClickableViewAccessibility") // performClick is the platform's, unchanged
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val dragging = action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP
        if (action == MotionEvent.ACTION_DOWN) downOffset = getOffsetForPosition(event.x, event.y)
        val anchorBefore = selectionStart
        val focusBefore = selectionEnd
        val atCorrectedEnd = dragging && correctedFocus >= 0 && focusBefore == correctedFocus
        if (atCorrectedEnd && isHapticFeedbackEnabled) {
            isHapticFeedbackEnabled = false
            hapticsSuppressedForDrag = true
        }
        val handled = try {
            super.onTouchEvent(event)
        } finally {
            if (hapticsSuppressedForDrag) {
                isHapticFeedbackEnabled = true
                hapticsSuppressedForDrag = false
            }
        }
        // The long press of this touch, if any, has happened by its lift.
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) downOffset = -1
        if (!dragging) {
            // A new gesture, a cancelled one, another finger: nothing is being dragged any more.
            correctedFocus = -1
            dragEnd.reset()
            return handled
        }
        val anchor = selectionStart
        val focus = selectionEnd
        if (action == MotionEvent.ACTION_MOVE) dragEnd.onMoveHandled(anchorBefore, focusBefore, anchor, focus)
        val lifted = action == MotionEvent.ACTION_UP
        val layout = layout
        val content = text
        val corrected = if (!dragEnd.platformMovesEnd || anchor < 0 || focus < 0 || layout == null) focus else {
            val focusLine = layout.getLineForOffset(focus)
            val touchLine = layout.getLineForVertical((event.y - totalPaddingTop + scrollY).toInt())
            val end = lineEndAt(layout, focusLine)
            if (end == null) focus else SoftWrapTap.offsetForDrag(focus, focusLine, touchLine, localX(event.x), end)
        }
        if (corrected != focus && content != null) {
            // A collapsed caret moves as a whole; a selection keeps its anchor (the end that stays).
            Selection.setSelection(content, if (anchor == focus) corrected else anchor, corrected)
            correctedFocus = if (lifted) -1 else corrected
        } else if (focus != correctedFocus || lifted) {
            // Still on the corrected end (a move the platform ignored): it stays the corrected one.
            correctedFocus = -1
        }
        if (lifted) dragEnd.reset()
        return handled
    }

    /** Whether the platform is moving the selection's end (or the caret) in the current gesture. */
    private val dragEnd = SoftWrapTap.DragEnd()

    /** The moving end this view last moved past a wrap clamp during the current drag, or -1. */
    private var correctedFocus = -1

    /**
     * [SoftWrapTap.LineEnd] for [line] of [layout], or null when the platform's choice stands
     * outright: a one-line field, the last line (Layout already reaches its end) or an offset
     * outside the text.
     */
    private fun lineEndAt(layout: Layout, line: Int): SoftWrapTap.LineEnd? {
        val content = text ?: return null
        if (layout.lineCount < 2 || line < 0 || line >= layout.lineCount - 1) return null
        val lineEnd = layout.getLineEnd(line)
        if (lineEnd <= 0 || lineEnd > content.length) return null
        val rtl = layout.getParagraphDirection(line) == Layout.DIR_RIGHT_TO_LEFT
        val trailingX = if (rtl) layout.getLineLeft(line) else layout.getLineRight(line)
        // The platform's own last reachable offset on this line: what a touch beyond its end gets.
        val clamp = layout.getOffsetForHorizontal(line, if (rtl) trailingX - 1f else trailingX + 1f)
        return SoftWrapTap.LineEnd(
            lineEnd = lineEnd,
            isLastLine = false,
            lastChar = content[lineEnd - 1],
            clampOffset = clamp,
            leadingX = layout.getPrimaryHorizontal(clamp),
            trailingX = trailingX,
            rtl = rtl,
            directionsAgree = layout.isRtlCharAt(lineEnd - 1) == rtl,
        )
    }

    private companion object {
        /** AOSP's selection handle (android/widget/Editor.java), seen on the call stack only. */
        const val SELECTION_HANDLE_CLASS = "android.widget.Editor\$SelectionHandleView"

        /** AOSP's caret handle (the same file), seen on the call stack only. */
        const val INSERTION_HANDLE_CLASS = "android.widget.Editor\$InsertionHandleView"

        /** A handle's `getCurrentCursorOffset()`: the offset it stands on (a selection handle's own end). */
        const val HANDLE_OWN_OFFSET_METHOD = "getCurrentCursorOffset"

        /** A handle's `updateSelection(offset)`: its own window writing the selection. */
        const val HANDLE_WRITE_METHOD = "updateSelection"

        /** This class's runtime name (a release build renames it), to find its frame on the stack. */
        val OWN_CLASS: String = ClipboardEditField::class.java.name
    }

    /**
     * [x] in the Layout's coordinates, exactly as TextView's own (hidden)
     * `convertToLocalHorizontalCoordinate` computes it for [getOffsetForPosition].
     */
    private fun localX(x: Float): Float {
        val inside = (x - totalPaddingLeft).coerceAtLeast(0f).coerceAtMost((width - totalPaddingRight - 1).toFloat())
        return inside + scrollX
    }
}
