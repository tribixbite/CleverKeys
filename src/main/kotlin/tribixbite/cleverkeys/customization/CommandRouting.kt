package tribixbite.cleverkeys.customization

import tribixbite.cleverkeys.KeyValue

/**
 * Which execution path a custom mapping (custom short swipe or popover slot) takes.
 *
 * Most commands run through [CustomShortSwipeExecutor], with the keyboard-level ones (events,
 * editing actions) finished by `Keyboard2View.onCustomShortSwipe`. Some mappings must instead be
 * pressed through the key pipeline (`Pointers.emitSubkeyValue` → `KeyEventHandler`), exactly as
 * a layout's own subkey is, because their effect lives there:
 * - a modifier or dead key (`shift`, `ctrl`, `accent_aigu`, `superscript`) latches onto the
 *   next key typed;
 * - `compose` waits for the next key;
 * - timestamp, macro and slider keys are evaluated by `KeyEventHandler` on key-up;
 * - a TYPED value — a single-character TEXT mapping, or a catalogue command that resolves to a
 *   character or string key (`space`, `nbsp`, niqqud, combining marks) — gets autocapitalisation,
 *   smart punctuation, automatic-space handling, inline search/edit routing and typed-word /
 *   terminal tracking only through `KeyEventHandler`. The executor's raw `commitText` bypassed
 *   all of them (popover/palette audit, 2026-10-08).
 *
 * Editing commands (copy, paste, undo, clear, text assist, private copy …) have ONE
 * implementation, `KeyEventHandler.handleEditingKey`: [editingValue] names the key, and
 * `Keyboard2View.onCustomShortSwipe` presses it through `KeyEventHandler.key_up`, so a mapping
 * gets the layout key's inline-editor routing, terminal paste and typed-word bookkeeping
 * (todo 12, 2026-10-12; `EditingCommandParityTest`).
 *
 * Key-event commands (`home`, `end`, the arrows, page keys, `backspace`, `delete`, `enter`, `tab`,
 * `esc`, F-keys, media keys …), the legacy cursor names (`CURSOR_LEFT` … `CURSOR_END`) and raw
 * KEY_EVENT mappings are pressed the same way ([keyEventValue]): `KeyEventHandler.key_up` owns the
 * clipboard entry editor's routing (Home / End to the visual line's ends, maintainer decision D7)
 * and Backspace's undo rules, which the executor's own `InputConnection.sendKeyEvent` copies
 * bypassed: with the editor open a custom Home swipe moved the caret of the app behind the panel
 * (2026-12-02; `EditingCommandParityTest`).
 *
 * Multi-character TEXT mappings stay literal macros on the executor: splitting `'s` or a
 * signature into keys would change their semantics (CLAUDE.md "Custom apostrophe routing").
 */
object CommandRouting {

    /** Key kinds that only work when pressed through the key pipeline. */
    private val KEY_PIPELINE_KINDS: Set<KeyValue.Kind> = setOf(
        KeyValue.Kind.Modifier,
        KeyValue.Kind.Compose_pending,
        KeyValue.Kind.Template,
        KeyValue.Kind.Timestamp,
        KeyValue.Kind.Intent,
        KeyValue.Kind.Macro,
        KeyValue.Kind.Slider,
        KeyValue.Kind.Hangul_initial,
        KeyValue.Kind.Hangul_medial,
    )

    /**
     * The key to press for [mapping], or null when it runs through the executor. COMMAND mappings
     * (never the `removed` placeholder) and single-character TEXT mappings qualify.
     */
    fun keyPipelineValue(mapping: ShortSwipeMapping): KeyValue? = when {
        mapping.isRemoval -> null
        mapping.actionType == ActionType.COMMAND -> keyPipelineValue(mapping.actionValue)
        mapping.actionType == ActionType.TEXT -> typedTextValue(mapping.actionValue)
        else -> null
    }

    /** The key to press for the command named [commandName], or null (see [keyPipelineValue]). */
    fun keyPipelineValue(commandName: String): KeyValue? {
        // getKeyByName is total: an unknown name comes back as a String key, which is not a
        // pipeline kind, so legacy AvailableCommand names (SCREAMING_SNAKE) fall through to null.
        val kv = KeyValue.getKeyByName(commandName)
        return kv.takeIf { it.getKind() in KEY_PIPELINE_KINDS || isTypedCommandKey(commandName, it) }
    }

    /**
     * The Editing-kind key a COMMAND [mapping] names, or null. Accepts the catalogue name
     * (`copy`, `pasteAsPlainText`, `clear` …) and the legacy SCREAMING_SNAKE AvailableCommand
     * spelling stored by pre-catalogue mappings (`COPY`, `PRIVATE_COPY`, `TEXT_ASSIST` …).
     */
    fun editingValue(mapping: ShortSwipeMapping): KeyValue? =
        if (mapping.isRemoval || mapping.actionType != ActionType.COMMAND) null
        else editingValue(mapping.actionValue)

    /** The Editing-kind key the command named [commandName] denotes, or null. */
    fun editingValue(commandName: String): KeyValue? {
        // Legacy names match case-insensitively, exactly as the executor's AvailableCommand.fromString.
        val name = legacyEditingName(commandName) ?: commandName
        return KeyValue.getKeyByName(name).takeIf { it.getKind() == KeyValue.Kind.Editing }
    }

    /** The editing key's catalogue name for a legacy AvailableCommand spelling (`SELECT_ALL` → `selectAll`), or null. */
    internal fun legacyEditingName(commandName: String): String? =
        AvailableCommand.fromString(commandName)?.let { LEGACY_EDITING_NAMES[it] }

    /**
     * Legacy AvailableCommands that are editing keys, with the key's catalogue name. The other
     * AvailableCommands are key events ([LEGACY_KEY_EVENT_NAMES]) or stay on the
     * executor/view (layout/IME switches …).
     */
    private val LEGACY_EDITING_NAMES: Map<AvailableCommand, String> = mapOf(
        AvailableCommand.COPY to "copy",
        AvailableCommand.PRIVATE_COPY to "copy_private",
        AvailableCommand.PASTE to "paste",
        AvailableCommand.CUT to "cut",
        AvailableCommand.SELECT_ALL to "selectAll",
        AvailableCommand.UNDO to "undo",
        AvailableCommand.REDO to "redo",
        AvailableCommand.CURSOR_DOC_START to "doc_home",
        AvailableCommand.CURSOR_DOC_END to "doc_end",
        AvailableCommand.DELETE_WORD to "delete_word",
        AvailableCommand.TEXT_ASSIST to "textAssist",
        AvailableCommand.REPLACE_TEXT to "replaceText",
        // 2026-10-17: word moves have their own editing keys; the executor's Ctrl+Left copy is gone.
        AvailableCommand.WORD_LEFT to "word_left",
        AvailableCommand.WORD_RIGHT to "word_right",
    )

    /**
     * The key-event key ([KeyValue.Kind.Keyevent]) a mapping presses, or null: a COMMAND naming one
     * (catalogue name or legacy cursor spelling, see [keyEventValue] by name) or a raw KEY_EVENT
     * mapping's key code. `Keyboard2View.onCustomShortSwipe` presses it through
     * `KeyEventHandler.key_up`, exactly as the layout key with that code.
     */
    fun keyEventValue(mapping: ShortSwipeMapping): KeyValue? = when {
        mapping.isRemoval -> null
        mapping.actionType == ActionType.COMMAND -> keyEventValue(mapping.actionValue)
        mapping.actionType == ActionType.KEY_EVENT ->
            mapping.getKeyEventCode()?.let { KeyValue.keyeventKey(it.toString(), it, 0) }
        else -> null
    }

    /** The key-event key the command named [commandName] denotes, or null (see [keyEventValue]). */
    fun keyEventValue(commandName: String): KeyValue? {
        // Legacy names match case-insensitively, exactly as the executor's AvailableCommand.fromString.
        val name = AvailableCommand.fromString(commandName)?.let { LEGACY_KEY_EVENT_NAMES[it] } ?: commandName
        return KeyValue.getKeyByName(name).takeIf { it.getKind() == KeyValue.Kind.Keyevent }
    }

    /** Legacy AvailableCommand cursor moves, with the layout key each one is. */
    private val LEGACY_KEY_EVENT_NAMES: Map<AvailableCommand, String> = mapOf(
        AvailableCommand.CURSOR_LEFT to "left",
        AvailableCommand.CURSOR_RIGHT to "right",
        AvailableCommand.CURSOR_UP to "up",
        AvailableCommand.CURSOR_DOWN to "down",
        AvailableCommand.CURSOR_HOME to "home",
        AvailableCommand.CURSOR_END to "end",
    )

    /**
     * The TYPED part of [keyPipelineValue]: a character or string key that `KeyEventHandler.key_up`
     * types directly. `Keyboard2View.onCustomShortSwipe` uses it for callers that reach the view
     * without going through `Pointers`; latching kinds need a pointer and are never returned.
     */
    fun typedValue(mapping: ShortSwipeMapping): KeyValue? =
        keyPipelineValue(mapping)?.takeIf { it.getKind() == KeyValue.Kind.Char || it.getKind() == KeyValue.Kind.String }

    /**
     * [text] as one typed key when it is exactly one code point and not a control character
     * (a newline or tab mapping keeps its literal commit). A BMP character is a Char key, the
     * same value a layout key for it carries; a supplementary character (most emoji) is a
     * String key, which `KeyEventHandler` types the same way.
     */
    internal fun typedTextValue(text: String): KeyValue? {
        if (text.isEmpty() || text.codePointCount(0, text.length) != 1) return null
        val cp = text.codePointAt(0)
        if (Character.isISOControl(cp)) return null
        return if (text.length == 1) KeyValue.makeCharKey(text[0]) else KeyValue.makeStringKey(text)
    }

    /**
     * A catalogue command whose name resolves to a real character or string key. A String key
     * that merely spells the command's own name is getKeyByName's "unknown name" fallback, not a
     * key: those commands are handled by name on the executor (`CommandRoutingTest`).
     */
    private fun isTypedCommandKey(commandName: String, kv: KeyValue): Boolean = when (kv.getKind()) {
        KeyValue.Kind.Char -> true
        KeyValue.Kind.String -> kv.getString() != commandName
        else -> false
    }
}
