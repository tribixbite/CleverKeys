package tribixbite.cleverkeys.clipboard

import android.annotation.SuppressLint
import android.content.Context
import android.text.Layout
import android.text.Selection
import android.util.AttributeSet
import android.view.MotionEvent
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
 *    and so does the end selection handle dragged to it ([correctEndHandleDrag]).
 *  - Every caret / selection change is reported to [selectionListener], so the view's tracked
 *    caret (what a row re-bind puts back after its setText) follows where the user tapped, dragged
 *    a handle or long-pressed. Before, only the keyboard's own edits moved the tracked caret, so a
 *    re-bind (a refused save showing its reason, a page move, a load landing during the edit) put
 *    the caret back where the keyboard last left it: "it is just in the wrong place".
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
        if (constructed) correctEndHandleDrag(selStart, selEnd)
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
     * notification). The handle remembers its own last offset (the clamp), so it only writes the
     * clamp again after a redraw synced it to the corrected end; that write would buzz
     * (`TEXT_HANDLE_MOVE`), so haptics are off for it and back on in the same posted step.
     */
    private fun correctEndHandleDrag(selStart: Int, selEnd: Int) {
        val prevStart = lastSelStart
        val prevEnd = lastSelEnd
        lastSelStart = selStart
        lastSelEnd = selEnd
        // The start handle's moves fail this too: its clamp stands (SoftWrapTap.endMovedAlone).
        if (!SoftWrapTap.endMovedAlone(prevStart, prevEnd, selStart, selEnd)) {
            if (selStart != prevStart) handleCorrectedEnd = -1
            return
        }
        val layout = layout ?: return
        val end = lineEndAt(layout, layout.getLineForOffset(selEnd)) ?: return
        val corrected = SoftWrapTap.offsetForEndHandle(selEnd, end)
        if (corrected == selEnd || !calledFromSelectionHandle()) return
        // The platform putting the clamp back after an earlier correction: its buzz is not a move.
        val silence = prevEnd == handleCorrectedEnd && isHapticFeedbackEnabled
        if (silence) isHapticFeedbackEnabled = false
        post {
            if (silence) isHapticFeedbackEnabled = true
            val content = text ?: return@post
            if (selectionStart == selStart && selectionEnd == selEnd && corrected <= content.length) {
                handleCorrectedEnd = corrected
                Selection.setSelection(content, selStart, corrected)
            }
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
     * ([SoftWrapTap.offsetForDrag], the tap rule). Only a selection the platform changed during this
     * event is corrected, so a scroll or a still finger never moves a caret the user placed.
     *
     * The Editor puts the clamp back on every move and buzzes (`TEXT_HANDLE_MOVE`) whenever that
     * differs from the current selection, so with the corrected end in place, each move would
     * buzz. While the end is the corrected one, haptics are off for the platform's handling and
     * back on after it; the one tick lost is a move that left the line end.
     *
     * A selection HANDLE's drag never reaches this method (the handles are popup windows); the
     * end handle is corrected from [onSelectionChanged] instead.
     */
    @SuppressLint("ClickableViewAccessibility") // performClick is the platform's, unchanged
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val dragging = action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP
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
        if (!dragging) {
            correctedFocus = -1
            return handled
        }
        val anchor = selectionStart
        val focus = selectionEnd
        if (anchor < 0 || focus < 0 || (anchor == anchorBefore && focus == focusBefore)) {
            if (action == MotionEvent.ACTION_UP) correctedFocus = -1
            return handled
        }
        val layout = layout
        val content = text
        val corrected = if (layout == null) focus else {
            val focusLine = layout.getLineForOffset(focus)
            val touchLine = layout.getLineForVertical((event.y - totalPaddingTop + scrollY).toInt())
            val end = lineEndAt(layout, focusLine)
            if (end == null) focus else SoftWrapTap.offsetForDrag(focus, focusLine, touchLine, localX(event.x), end)
        }
        if (corrected != focus && content != null) {
            // A collapsed caret moves as a whole; a selection keeps its anchor (the end that stays).
            Selection.setSelection(content, if (anchor == focus) corrected else anchor, corrected)
            correctedFocus = if (action == MotionEvent.ACTION_UP) -1 else corrected
        } else {
            correctedFocus = -1
        }
        return handled
    }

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
