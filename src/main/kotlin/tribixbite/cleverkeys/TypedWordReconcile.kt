package tribixbite.cleverkeys

/**
 * Whether the word the keyboard tracks as being typed is still in the editor (N-f, Note10+ r41
 * 2026-11-30). Pure: [SuggestionHandler.reconcileTypedWordWithEditor] reads the editor and acts.
 *
 * The case: after the N1 rotation the keyboard typed `Xyz` into a Chrome page that had blurred and
 * dropped every edit (the field stayed empty). A tap on the field focused the page again, and
 * Chrome sent only a show request: no new input start, no selection update. The keyboard still
 * held `Xyz` as the word in progress, so the next letter predicted `xyzq`, offered `+Xyzq`, and
 * arrived lowercase in an empty field (auto-capitalisation thought it was mid-word).
 */
object TypedWordReconcile {

    /** Extra characters read before the caret beyond the word itself (a cheap, bounded read). */
    const val READ_MARGIN = 8

    /** The characters to read before the caret for a tracked [word]. */
    fun readLength(word: String): Int = word.length + READ_MARGIN

    /**
     * True when the editor's [textBeforeCursor] does not end with the tracked [word], so the word
     * never reached the editor (or is gone) and must be dropped. False with no word, and false
     * when the read failed (null): an unanswered read proves nothing.
     */
    fun editorLacksTypedWord(word: String, textBeforeCursor: CharSequence?): Boolean {
        if (word.isEmpty() || textBeforeCursor == null) return false
        return !textBeforeCursor.toString().endsWith(word)
    }
}
