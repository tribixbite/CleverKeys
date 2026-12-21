package tribixbite.cleverkeys

import android.view.KeyEvent

/**
 * What a non-text key does while one of the IME's own inline fields owns typing (the clipboard
 * entry editor, clipboard search, tag entry, emoji / GIF search). Pure: key codes are
 * compile-time constants.
 *
 * Pre-tag audit 2026-12-02: [KeyEventHandler.key_up] kept only Backspace, the editor's arrows /
 * Enter / Home / End and Ctrl/Alt chords inside the field; every other key event (Forward Delete
 * on the default layout's Backspace corner, Tab, Esc, the page keys, and in the search fields
 * Enter and the arrows) and the IME action (Go / Search / Send) went to the app hidden behind the
 * panel: Chrome's URL bar navigated, its caret moved, Delete removed a character of its text.
 *
 * Decisions, per field (documented in `.claude/skills/ime-key-routing/SKILL.md`):
 * - Clipboard entry editor (multi-line, has a caret): the IME action breaks the line as Enter
 *   does there ([Action.LINE_BREAK]); Forward Delete deletes the selection or the character after
 *   the caret ([Action.FORWARD_DELETE]); Tab inserts a tab, as a multi-line EditText does with a
 *   hardware Tab ([Action.INSERT_TAB]). Arrows, Enter, Home / End are handled before this policy
 *   (`EDIT_MODE_DISPATCH_KEYS`).
 * - Search and tag fields (one line, append-only, no caret, no submit): the action, Enter, Tab,
 *   Delete, the arrows, Home / End are swallowed.
 * - Every field: Esc, Page Up / Down, Insert, Menu, Scroll Lock, the F-keys and every other key
 *   aimed at the focused window are swallowed ([Action.SWALLOW]); keys aimed at the system or the
 *   media session (media, volume, brightness, the app-launch keys) still go out
 *   ([Action.PASS_THROUGH]): they do not act on any text field.
 */
object InlineFieldKeyPolicy {

    enum class Action {
        /** Not the field's: send it as before (system and media keys). */
        PASS_THROUGH,
        /** Meaningless in this field: nothing happens, nothing reaches the app. */
        SWALLOW,
        /** Clipboard entry editor: a line break, as its Enter key gives. */
        LINE_BREAK,
        /** Clipboard entry editor: delete the selection, else the character after the caret. */
        FORWARD_DELETE,
        /** Clipboard entry editor: insert a tab character. */
        INSERT_TAB,
    }

    /** Keys that act on the system or the media session, not on the focused field. */
    private val SYSTEM_KEYS = setOf(
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
        KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
        KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_RECORD,
        KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
        KeyEvent.KEYCODE_BRIGHTNESS_UP, KeyEvent.KEYCODE_BRIGHTNESS_DOWN,
        KeyEvent.KEYCODE_CALCULATOR, KeyEvent.KEYCODE_CALENDAR, KeyEvent.KEYCODE_CONTACTS,
        KeyEvent.KEYCODE_EXPLORER, KeyEvent.KEYCODE_NOTIFICATION,
    )

    /** What the key event [keyCode] does in [field]. */
    fun forKey(field: InlineField, keyCode: Int): Action = when {
        keyCode in SYSTEM_KEYS -> Action.PASS_THROUGH
        field != InlineField.CLIPBOARD_EDIT -> Action.SWALLOW
        keyCode == KeyEvent.KEYCODE_ENTER -> Action.LINE_BREAK
        keyCode == KeyEvent.KEYCODE_FORWARD_DEL -> Action.FORWARD_DELETE
        keyCode == KeyEvent.KEYCODE_TAB -> Action.INSERT_TAB
        else -> Action.SWALLOW
    }

    /** What the IME action (Go / Search / Send / Next / Done) does in [field]: never the app's. */
    fun forEditorAction(field: InlineField): Action =
        if (field == InlineField.CLIPBOARD_EDIT) Action.LINE_BREAK else Action.SWALLOW
}
