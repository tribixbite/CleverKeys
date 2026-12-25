package tribixbite.cleverkeys.customization

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.Toast
import java.util.Locale
import tribixbite.cleverkeys.BuildConfig
import tribixbite.cleverkeys.ClipboardDatabase
import tribixbite.cleverkeys.DirectBootManager
import tribixbite.cleverkeys.KeyValue
import tribixbite.cleverkeys.LargeTextCommit
import tribixbite.cleverkeys.R

/**
 * Executes custom short swipe actions.
 * Handles TEXT, COMMAND, INTENT and TIMESTAMP action types. Editing and key-event commands and
 * raw KEY_EVENT mappings are pressed through `KeyEventHandler.key_up` by
 * `Keyboard2View.onCustomShortSwipe` instead ([CommandRouting]).
 */
class CustomShortSwipeExecutor(private val context: Context) {

    /** Creates the empty intent [executeIntent] fills in; JVM tests replace it (android.jar stub). */
    internal var newIntent: () -> android.content.Intent = { android.content.Intent() }

    /** Shows a failure to the user; JVM tests replace it. */
    internal var notifyUser: (String) -> Unit = ::showToast

    /**
     * Execute a custom short swipe mapping.
     *
     * @param mapping The mapping to execute
     * @param inputConnection The input connection to the text field
     * @param editorInfo The editor info for the current text field
     * @return true if the action was executed successfully
     */
    fun execute(
        mapping: ShortSwipeMapping,
        inputConnection: InputConnection?,
        editorInfo: EditorInfo?
    ): Boolean {
        if (inputConnection == null) {
            Log.w(TAG, "Cannot execute mapping: no input connection")
            return false
        }

        return when (mapping.actionType) {
            ActionType.TEXT -> executeTextInput(mapping.actionValue, inputConnection)
            ActionType.COMMAND -> executeCommandByName(mapping.actionValue, inputConnection, editorInfo)
            // A raw key code is pressed through KeyEventHandler.key_up by
            // Keyboard2View.onCustomShortSwipe (CommandRouting.keyEventValue), like the layout key
            // with that code; a direct caller gets a refusal, never a copy that bypasses the
            // clipboard entry editor's routing (2026-12-02).
            ActionType.KEY_EVENT -> false
            ActionType.INTENT -> executeIntent(mapping.actionValue)
            ActionType.TIMESTAMP -> executeTimestamp(mapping.actionValue, inputConnection)
            // Templates require the shared router’s current session and inline-mode guard, so
            // Keyboard2View.onCustomShortSwipe runs them (execute_template) before it ever calls
            // this method. The branch is unreachable from that caller but stays: the `when` is
            // exhaustive, and a direct caller must get a refusal, never the payload typed raw.
            ActionType.TEMPLATE -> false
        }
    }

    /**
     * Execute a TIMESTAMP action: commit the current time in [pattern] ([TimestampFormatter]).
     *
     * @param pattern a timestamp pattern (e.g. "yyyy-MM-dd HH:mm")
     * @param ic Target [InputConnection]
     * @return true on successful commit; false if [ic] is null, the pattern fails to
     *         format (e.g. malformed at runtime), or commitText returns false.
     */
    private fun executeTimestamp(pattern: String, ic: InputConnection?): Boolean {
        if (ic == null) {
            Log.w(TAG, "Cannot execute TIMESTAMP: input connection is null")
            return false
        }
        val formatted = formatTimestamp(pattern) ?: return false
        return try {
            val committed = ic.commitText(formatted, 1)
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Executed TIMESTAMP action: pattern='$pattern' -> '$formatted' (committed=$committed)")
            committed
        } catch (e: Exception) {
            Log.e(TAG, "Failed to execute TIMESTAMP action", e)
            false
        }
    }

    /**
     * Execute a command by name, supporting both AvailableCommand enum (SCREAMING_SNAKE)
     * and CommandRegistry names (camelCase).
     */
    private fun executeCommandByName(
        commandName: String,
        inputConnection: InputConnection,
        editorInfo: EditorInfo?
    ): Boolean {
        // Editing commands (copy, paste, undo, clear, textAssist, copy_private …) are not run
        // here: their one implementation is KeyEventHandler.handleEditingKey, which
        // Keyboard2View.onCustomShortSwipe reaches before this executor (todo 12, 2026-10-12).
        // A direct caller gets false — "needs keyboard-level handling" — never a second copy.
        // Key-event commands (home, end, arrows, backspace, delete, enter …, legacy CURSOR_*) are
        // pressed the same way (CommandRouting.keyEventValue): this executor sent them to the
        // app's InputConnection even with the clipboard entry editor open (2026-12-02).
        if (CommandRouting.editingValue(commandName) != null || CommandRouting.keyEventValue(commandName) != null) {
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Key command $commandName - requires key handler")
            return false
        }

        // First try the legacy AvailableCommand enum
        val legacyCommand = AvailableCommand.fromString(commandName)
        if (legacyCommand != null) {
            return executeCommand(legacyCommand, inputConnection, editorInfo)
        }

        // Try CommandRegistry for the full 143+ command set
        val registryCommand = CommandRegistry.getByName(commandName)
        if (registryCommand != null) {
            return executeRegistryCommand(registryCommand, inputConnection, editorInfo)
        }

        Log.w(TAG, "Unknown command: $commandName")
        return false
    }

    /**
     * Execute an intent action: a custom short swipe's, or a layout key's (`label:intent:'json'`,
     * run by `KeyEventHandler`). Failures are toasted and return false.
     */
    fun executeIntent(intentJson: String): Boolean {
        var intentDef: IntentDefinition? = null
        return try {
            intentDef = IntentDefinition.parseFromGson(intentJson)
            if (intentDef == null) {
                Log.e(TAG, "Failed to parse intent JSON")
                return false
            }

            // Validate intent before execution
            val validationError = validateIntent(intentDef)
            if (validationError != null) {
                Log.w(TAG, "Intent validation failed: $validationError")
                notifyUser(context.getString(R.string.short_swipe_intent_failed, validationError))
                return false
            }

            val intent = newIntent()

            // Set basic fields - use setDataAndType when both are present to avoid
            // mutual clearing (Intent.setData clears type, Intent.setType clears data)
            if (!intentDef.action.isNullOrBlank()) intent.action = intentDef.action
            val hasData = !intentDef.data.isNullOrBlank()
            val hasType = !intentDef.type.isNullOrBlank()
            when {
                hasData && hasType -> intent.setDataAndType(
                    android.net.Uri.parse(intentDef.data),
                    intentDef.type
                )
                hasData -> intent.data = android.net.Uri.parse(intentDef.data)
                hasType -> intent.type = intentDef.type
            }
            if (!intentDef.packageName.isNullOrBlank()) intent.`package` = intentDef.packageName

            // Set component if both package and class are provided
            if (!intentDef.packageName.isNullOrBlank() && !intentDef.className.isNullOrBlank()) {
                intent.setClassName(intentDef.packageName, intentDef.className)
            }

            // Set extras
            intentDef.extras?.forEach { (key, value) ->
                when (val typed = IntentDefinition.typedExtra(key, value)) {
                    is Boolean -> intent.putExtra(key, typed)
                    is Array<*> -> intent.putExtra(key, typed.filterIsInstance<String>().toTypedArray())
                    else -> intent.putExtra(key, value)
                }
            }

            // Add flags
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)

            when (intentDef.targetType) {
                // Start it and see: on Android 11+ resolveActivity and getPackageInfo answer "not
                // found" for every app outside the manifest's <queries>, installed or not, while
                // startActivity itself is not limited by package visibility.
                IntentTargetType.ACTIVITY -> try {
                    context.startActivity(intent)
                } catch (e: android.content.ActivityNotFoundException) {
                    Log.w(TAG, "No activity found to handle intent: ${intentDef.name}")
                    notifyUser(
                        if (intentDef.className.isNullOrBlank()) {
                            context.getString(R.string.short_swipe_intent_no_app, intentDef.name)
                        } else {
                            context.getString(R.string.short_swipe_intent_app_not_found)
                        }
                    )
                    return false
                }
                // startService answers null for a service that is not there (or not visible).
                IntentTargetType.SERVICE -> if (context.startService(intent) == null) {
                    Log.w(TAG, "No service found for intent: ${intentDef.name}")
                    notifyUser(context.getString(refusalMessage(intentDef, R.string.short_swipe_intent_app_not_found)))
                    return false
                }
                IntentTargetType.BROADCAST -> context.sendBroadcast(intent)
            }

            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Executed INTENT action: ${intentDef.name}")
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "Permission denied for intent", e)
            notifyUser(context.getString(refusalMessage(intentDef, R.string.short_swipe_intent_permission_denied)))
            false
        } catch (e: Exception) {
            Log.e(TAG, "Failed to execute INTENT action", e)
            notifyUser(
                context.getString(
                    R.string.short_swipe_intent_failed,
                    e.message?.take(40) ?: context.getString(R.string.common_unknown_error)
                )
            )
            false
        }
    }

    /**
     * What to tell the user about an intent that was not started: [fallback], or for a Termux command
     * that Termux wants a permission this app does not request (audit H-29). Android answers such a
     * command with "no such service" or a SecurityException, depending on whether this app can see
     * Termux, and neither message would say that the user's action itself is fine.
     */
    private fun refusalMessage(intentDef: IntentDefinition?, fallback: Int): Int {
        val lacksTermuxPermission = intentDef?.action == IntentDefinition.TERMUX_RUN_COMMAND &&
            context.checkSelfPermission(IntentDefinition.TERMUX_PERMISSION) != PackageManager.PERMISSION_GRANTED
        return if (lacksTermuxPermission) R.string.short_swipe_intent_termux_refused else fallback
    }

    /**
     * Validate an IntentDefinition before execution.
     * @return Localized, user-visible error message if invalid (shown in a toast), null if valid.
     */
    private fun validateIntent(intentDef: IntentDefinition): String? {
        // Must have either action or package+class
        if (intentDef.action.isNullOrBlank() && intentDef.packageName.isNullOrBlank()) {
            return context.getString(R.string.short_swipe_intent_missing_target)
        }

        if (targetsThisApp(intentDef)) return context.getString(R.string.short_swipe_intent_own_app)

        // Validate URI format if data is provided
        // Uri.parse() never throws, so we check scheme presence for non-empty URIs
        if (!intentDef.data.isNullOrBlank()) {
            val uri = android.net.Uri.parse(intentDef.data)
            if (uri.scheme.isNullOrBlank()) {
                return context.getString(R.string.short_swipe_intent_uri_no_scheme, intentDef.data)
            }
        }

        return null
    }

    /**
     * Whether [intentDef] names CleverKeys itself (either build) or one of its internal actions.
     * An intent this app sends to itself also reaches components closed to every other app, and
     * the definition may come from a layout file somebody else wrote. The keyboard's own screens
     * have commands instead.
     */
    private fun targetsThisApp(intentDef: IntentDefinition): Boolean {
        val own = setOf(context.packageName, OWN_PACKAGE, "$OWN_PACKAGE.debug").map { it.lowercase(Locale.ROOT) }
        fun clean(value: String?) = value.orEmpty().trim().lowercase(Locale.ROOT)
        return clean(intentDef.packageName) in own ||
            listOf(clean(intentDef.className), clean(intentDef.action)).any { name -> own.any { name.startsWith("$it.") } }
    }

    /**
     * Check if an intent is valid and can be executed.
     * Useful for UI validation before saving.
     */
    fun canExecuteIntent(intentDef: IntentDefinition): Pair<Boolean, String?> {
        val error = validateIntent(intentDef)
        return Pair(error == null, error)
    }

    /**
     * Execute a command from the CommandRegistry.
     */
    // android.R.id.undo/redo are int constants (added API 23, below minSdk 24) inlined at
    // compile time; every supported device interprets them natively. The InlinedApi
    // suppression dates from the minSdk-21 era, when API 21-22 fell back to a safe no-op.
    @SuppressLint("InlinedApi")
    private fun executeRegistryCommand(
        command: CommandRegistry.Command,
        inputConnection: InputConnection,
        editorInfo: EditorInfo?
    ): Boolean {
        return try {
            // Map CommandRegistry commands to actions
            val success = when (command.name) {
                // Editing commands (copy, paste, cut, selectAll, pasteAsPlainText, shareText, undo,
                // redo, delete_word, doc_home/doc_end, clear …) never reach this `when`: see the
                // CommandRouting.editingValue guard in executeCommandByName.

                // Pinned clipboard entry insertion
                "paste_pinned_1", "paste_pinned_2", "paste_pinned_3",
                "paste_pinned_4", "paste_pinned_5" -> {
                    executePastePinned(command.name, inputConnection)
                }

                // Key-event commands (left … scroll_lock: arrows, Home/End, page keys, Backspace,
                // Delete, Enter, Tab, Esc, F-keys, media, volume, brightness, zoom, app keys) never
                // reach this `when`: see the CommandRouting.keyEventValue guard in
                // executeCommandByName. (The old selectLeft … selectToLineEnd and delete_line
                // branches named no catalogue command and could not be reached.)

                // `space` is typed through the key pipeline (CommandRouting.keyPipelineValue);
                // this branch serves only a direct caller.
                "space" -> sendKeyEvent(inputConnection, KeyEvent.KEYCODE_SPACE)

                // Language toggle commands (v1.2.0) - handled via KeyValue
                "primaryLangToggle", "secondaryLangToggle",
                // Keyboard event commands - handled via KeyValue
                "config", "switch_text", "switch_numeric", "switch_emoji",
                "switch_back_emoji", "switch_clipboard", "switch_back_clipboard",
                "switch_forward", "switch_backward", "switch_greekmath",
                "change_method", "change_method_prev", "action", "capslock", "ctrl_lock",
                "voice_typing", "voice_typing_chooser", "voice_input",
                // Text action command (textAssist/replaceText are editing keys, routed above)
                "showTextMenu",
                // Timestamp commands
                "timestamp_date", "timestamp_time", "timestamp_datetime",
                "timestamp_time_seconds", "timestamp_date_short", "timestamp_date_long",
                "timestamp_time_12h", "timestamp_iso" -> {
                    // These commands need KeyValue-based handling through the keyboard service
                    // Return the KeyValue result which will be processed by Keyboard2View
                    val keyValue = KeyValue.getKeyByName(command.name)
                    if (keyValue != null) {
                        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Command ${command.name} -> KeyValue routing")
                        // Signal that this needs keyboard-level handling
                        // The actual execution happens in Keyboard2View.executeCustomShortSwipeMapping()
                        false // Return false to indicate keyboard-level handling needed
                    } else {
                        Log.w(TAG, "No KeyValue found for command: ${command.name}")
                        false
                    }
                }

                // Fallback: try to get KeyValue for character-based commands
                // (Hebrew niqqud, Arabic vowels, combining diacritics, etc.)
                else -> {
                    val keyValue = KeyValue.getKeyByName(command.name)
                    if (keyValue != null) {
                        when (keyValue.getKind()) {
                            KeyValue.Kind.Char -> {
                                inputConnection.commitText(keyValue.getChar().toString(), 1)
                            }
                            KeyValue.Kind.String -> {
                                inputConnection.commitText(keyValue.getString(), 1)
                            }
                            // Key-event keys never get here (CommandRouting.keyEventValue guard).
                            else -> {
                                Log.w(TAG, "Unsupported KeyValue kind for command: ${command.name}")
                                false
                            }
                        }
                    } else {
                        Log.w(TAG, "Unimplemented CommandRegistry command: ${command.name}")
                        false
                    }
                }
            }
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Executed registry command: ${command.name} -> $success")
            success
        } catch (e: Exception) {
            Log.e(TAG, "Failed to execute registry command: ${command.name}", e)
            false
        }
    }

    /**
     * Execute a text input action - insert text directly.
     */
    private fun executeTextInput(text: String, inputConnection: InputConnection): Boolean {
        return try {
            inputConnection.commitText(text, 1)
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Executed TEXT action: $text")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to execute TEXT action", e)
            false
        }
    }

    /**
     * Execute a command action.
     */
    // android.R.id.undo/redo are int constants (added API 23, below minSdk 24) inlined at
    // compile time; every supported device interprets them natively. The InlinedApi
    // suppression dates from the minSdk-21 era, when API 21-22 fell back to a safe no-op.
    @SuppressLint("InlinedApi")
    private fun executeCommand(
        command: AvailableCommand?,
        inputConnection: InputConnection,
        editorInfo: EditorInfo?
    ): Boolean {
        if (command == null) {
            Log.w(TAG, "Cannot execute null command")
            return false
        }

        return try {
            val success = when (command) {
                // Editing commands: one implementation, KeyEventHandler.handleEditingKey, reached
                // through Keyboard2View.onCustomShortSwipe (CommandRouting.editingValue). Unreachable
                // via executeCommandByName's guard; false here keeps a direct caller off a copy.
                AvailableCommand.COPY, AvailableCommand.PRIVATE_COPY, AvailableCommand.PASTE,
                AvailableCommand.CUT, AvailableCommand.SELECT_ALL, AvailableCommand.UNDO,
                AvailableCommand.REDO, AvailableCommand.CURSOR_DOC_START,
                AvailableCommand.CURSOR_DOC_END, AvailableCommand.DELETE_WORD,
                AvailableCommand.TEXT_ASSIST, AvailableCommand.REPLACE_TEXT,
                AvailableCommand.WORD_LEFT, AvailableCommand.WORD_RIGHT -> false

                // Cursor moves: the layout keys left … end, pressed through KeyEventHandler.key_up
                // by Keyboard2View.onCustomShortSwipe (CommandRouting.keyEventValue), so they reach
                // the open clipboard entry editor (2026-12-02). Unreachable via
                // executeCommandByName's guard; false keeps a direct caller off a copy that sent
                // them to the app behind it.
                AvailableCommand.CURSOR_LEFT, AvailableCommand.CURSOR_RIGHT,
                AvailableCommand.CURSOR_UP, AvailableCommand.CURSOR_DOWN,
                AvailableCommand.CURSOR_HOME, AvailableCommand.CURSOR_END -> false

                // System commands - these return KeyValue for special handling
                AvailableCommand.SWITCH_IME -> {
                    // This needs to be handled at a higher level (KeyEventHandler)
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "SWITCH_IME command - requires IME service handling")
                    false
                }
                AvailableCommand.VOICE_INPUT -> {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "VOICE_INPUT command - requires IME service handling")
                    false
                }

                // Layout switching commands - require keyboard service handling
                AvailableCommand.SWITCH_FORWARD -> {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "SWITCH_FORWARD command - requires keyboard service handling")
                    false
                }
                AvailableCommand.SWITCH_BACKWARD -> {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "SWITCH_BACKWARD command - requires keyboard service handling")
                    false
                }

                // Text processing commands - require keyboard view handling
                AvailableCommand.SHOW_TEXT_MENU -> {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "SHOW_TEXT_MENU command - selecting word to show toolbar")
                    false
                }

                // Language switching commands - require keyboard service handling
                AvailableCommand.PRIMARY_LANG_TOGGLE -> {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "PRIMARY_LANG_TOGGLE command - requires keyboard service handling")
                    false
                }
                AvailableCommand.SECONDARY_LANG_TOGGLE -> {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "SECONDARY_LANG_TOGGLE command - requires keyboard service handling")
                    false
                }
            }
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Executed COMMAND action: ${command.name} -> $success")
            success
        } catch (e: Exception) {
            Log.e(TAG, "Failed to execute COMMAND action: ${command.name}", e)
            false
        }
    }

    /**
     * Send a simple key event (down + up).
     */
    private fun sendKeyEvent(inputConnection: InputConnection, keyCode: Int): Boolean {
        val downTime = System.currentTimeMillis()
        val downEvent = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, keyCode, 0)
        val upEvent = KeyEvent(downTime, downTime, KeyEvent.ACTION_UP, keyCode, 0)

        return inputConnection.sendKeyEvent(downEvent) && inputConnection.sendKeyEvent(upEvent)
    }

    /**
     * Convert a command to a KeyValue for integration with existing keyboard logic.
     * Returns null for commands that should be executed directly via InputConnection.
     */
    fun commandToKeyValue(command: AvailableCommand): KeyValue? {
        return when (command) {
            AvailableCommand.SWITCH_IME -> KeyValue.getKeyByName("switch_im_picker")
            AvailableCommand.VOICE_INPUT -> KeyValue.getKeyByName("voice_input")
            else -> null // Execute directly via InputConnection
        }
    }

    /**
     * Insert the Nth pinned clipboard entry (1-indexed).
     * Reads from ClipboardDatabase.getPinnedEntries() which returns entries ordered
     * by timestamp ASC (oldest pin first). If the entry doesn't exist
     * (fewer pinned items than requested), shows a toast notification. Does nothing on a locked
     * device: a gesture on the lock screen's password field pasted private entries (M-52).
     */
    private fun executePastePinned(commandName: String, inputConnection: InputConnection): Boolean {
        // Extract the 1-based index from command name (e.g., "paste_pinned_3" -> 3)
        val index = commandName.removePrefix("paste_pinned_").toIntOrNull()
        if (index == null || index < 1) {
            Log.w(TAG, "Invalid paste_pinned command: $commandName")
            return false
        }

        // The clipboard pane is closed on a locked screen; a gesture must not read out of it either.
        val directBoot = DirectBootManager.getInstance(context)
        if (directBoot.isDeviceLocked || !directBoot.isUserUnlocked) {
            Log.w(TAG, "paste_pinned_$index refused: the device is locked")
            return false
        }

        return try {
            val db = ClipboardDatabase.getInstance(context)
            val pinnedEntries = db.getPinnedEntries()

            if (index > pinnedEntries.size) {
                showToast(
                    context.resources.getQuantityString(
                        R.plurals.short_swipe_pinned_entry_missing,
                        pinnedEntries.size,
                        index,
                        pinnedEntries.size
                    )
                )
                Log.w(TAG, "paste_pinned_$index: only ${pinnedEntries.size} pinned entries exist")
                return false
            }

            val entry = pinnedEntries[index - 1] // Convert to 0-based
            // Chunked like every clipboard-entry commit: one commitText of a large entry
            // exceeds the binder limit and is dropped (Saga 2026-10-25).
            if (!LargeTextCommit.commit(inputConnection, entry.content)) {
                Log.w(TAG, "paste_pinned_$index: the editor connection refused part of the entry")
                showToast(context.getString(R.string.clipboard_paste_incomplete))
                return false
            }
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Pasted pinned entry #$index: ${entry.content.take(30)}...")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to paste pinned entry #$index", e)
            showToast(context.getString(R.string.short_swipe_pinned_read_failed))
            false
        }
    }

    /** Show a brief toast on the main thread. Safe to call from any thread. */
    private fun showToast(message: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        private const val TAG = "ShortSwipeExecutor"

        /** The code namespace, which every internal action and component name starts with. */
        private const val OWN_PACKAGE = "tribixbite.cleverkeys"

        /**
         * A TIMESTAMP mapping's text: now, in [pattern] ([TimestampFormatter]); null for a pattern
         * that does not format. `Keyboard2View.onCustomShortSwipe` uses it to route the text into
         * an open inline field; [execute] commits the same text to the app.
         */
        fun formatTimestamp(pattern: String): String? = TimestampFormatter.format(pattern).also {
            if (it == null) Log.e(TAG, "Invalid timestamp pattern: '$pattern'")
        }
    }
}
