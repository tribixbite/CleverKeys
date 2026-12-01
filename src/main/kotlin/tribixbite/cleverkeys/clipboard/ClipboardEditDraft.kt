package tribixbite.cleverkeys.clipboard

import tribixbite.cleverkeys.ClipboardEntry
import tribixbite.cleverkeys.ClipboardTab
import tribixbite.cleverkeys.InlineEditHistory

/**
 * An inline clipboard edit (History, Pinned or To-dos, paged or not) that is in progress while
 * its pane is not on screen (maintainer request 2026-11-29: "if the user has tapped edit for any
 * todo/clipboard/pinned entry, it should stay active/in edit mode (including edits) until the
 * user presses x or check").
 *
 * The view's edit session is suspended into a draft whenever the pane goes away — pane close,
 * another content pane opening, keyboard hide, app or field switch, the input restart a rotation
 * causes, a theme rebuild — and resumed when the pane opens again. Only Save (✓) and Cancel (✕)
 * end it, plus the row itself going (deleted, expired, cleared) or its tab being disabled.
 * While suspended no view is in edit mode, so typing goes to the app as usual.
 *
 * Identity is the row ([rowId] in [tab]'s table), with [originalContent] as the fallback for a
 * row re-inserted under a new id with the same text. [originalContent] is also what Save is keyed
 * on, exactly as in a live edit: a row whose text changed while the draft slept is resumed with
 * the "changed meanwhile" error instead of being overwritten.
 *
 * [pages], [history] and [errorRes] are the live in-process objects (the paged working copy, the
 * undo history, a refused save's message) and are never persisted; [ClipboardEditDraftStore]
 * writes only the text and selection. Main-thread confined like the view state it came from.
 *
 * @property fieldText what the edit field held: the whole entry, or the current page when paged.
 * @property selectionStart selection start in [fieldText]; equal to [selectionEnd] for a caret.
 */
class ClipboardEditDraft(
    val tab: ClipboardTab,
    val rowId: Long,
    val originalContent: String,
    val isPrivate: Boolean,
    val fieldText: String,
    val selectionStart: Int,
    val selectionEnd: Int,
    val pages: ClipboardEditPages.Session? = null,
    val history: InlineEditHistory? = null,
    val errorRes: Int? = null,
) {
    /** The text Save would write: the field's text, spliced into the working copy when paged. */
    fun fullText(): String = pages?.fullText(fieldText) ?: fieldText

    /** [selectionStart] / [selectionEnd] as offsets in [fullText]. */
    fun fullSelection(): Pair<Int, Int> {
        val base = pages?.pageStart ?: 0
        return (base + selectionStart) to (base + selectionEnd)
    }

    /**
     * The row this draft edits among a load of [tab] ([entries]), or null when it is gone. By
     * row id first (survives a text change), then by the opened text (a row re-inserted with a
     * new id). A row that is now media cannot be edited inline and counts as gone.
     */
    fun locate(entries: List<ClipboardEntry>): ClipboardEntry? {
        val byId = if (rowId > 0) entries.firstOrNull { it.rowId == rowId } else null
        val found = byId ?: entries.firstOrNull { it.content == originalContent }
        return found?.takeUnless { it.isMedia }
    }
}
