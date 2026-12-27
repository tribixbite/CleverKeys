---
title: Per-Key Actions — Technical Specification
description: Full short-swipe customization system covering all 8 directions per key with TEXT/COMMAND/KEY_EVENT/INTENT/TIMESTAMP/TEMPLATE action types and a 246-command registry
user_guide: /wiki/customization/per-key-actions/
status: implemented
version: v2.0.0
---

# Per-Key Actions Technical Specification


## Overview

Short Swipe Customization allows users to fully customize the 8-direction swipe gestures for every key on the keyboard. Each key has 8 subkey positions (N, NE, E, SE, S, SW, W, NW) that can be customized with text input, commands, key events, Android Intents, timestamps or dynamic templates through a dedicated settings UI or the subkey popover.

## Key Files

| File | Class/Function | Purpose |
|------|----------------|---------|
| `src/main/kotlin/tribixbite/cleverkeys/customization/SwipeDirection.kt` | `SwipeDirection` | Enum for 8 directions |
| `src/main/kotlin/tribixbite/cleverkeys/customization/ActionType.kt` | `ActionType` | Enum for action types |
| `src/main/kotlin/tribixbite/cleverkeys/customization/ShortSwipeMapping.kt` | `ShortSwipeMapping` | Data model for custom mapping |
| `src/main/kotlin/tribixbite/cleverkeys/customization/ShortSwipeCustomizationManager.kt` | `ShortSwipeCustomizationManager` | JSON persistence, CRUD operations |
| `src/main/kotlin/tribixbite/cleverkeys/customization/CustomShortSwipeExecutor.kt` | `CustomShortSwipeExecutor` | Executes commands via InputConnection |
| `src/main/kotlin/tribixbite/cleverkeys/customization/IntentDefinition.kt` | `IntentDefinition`, `IntentTargetType` | Intent data model, presets, Gson-safe parsing |
| `src/main/kotlin/tribixbite/cleverkeys/customization/IntentEditorDialog.kt` | `IntentEditorDialog` | UI for configuring intents (presets, manual fields, extras) |
| `src/main/kotlin/tribixbite/cleverkeys/customization/CommandRegistry.kt` | `CommandRegistry` | 246 searchable commands in 21 categories |
| `src/main/kotlin/tribixbite/cleverkeys/customization/XmlAttributeMapper.kt` | `XmlAttributeMapper` | XML round-trip for all action types incl. INTENT |
| `src/main/kotlin/tribixbite/cleverkeys/KeyValueParser.kt` | `parseIntentKeydef()` | Parses `intent:'json'` from layout XML |
| `src/main/kotlin/tribixbite/cleverkeys/Pointers.kt` | touch-up short-gesture branch of `onTouchUp` | Checks custom mappings first, then calls `IPointerEventHandler.onCustomShortSwipe` |
| `src/main/kotlin/tribixbite/cleverkeys/Keyboard2View.kt` | `onCustomShortSwipe()` | Routes a mapping to the key handler (`CommandRouting`) or the executor |
| `src/main/kotlin/tribixbite/cleverkeys/KeyEventHandler.kt` | Integration | Executes custom commands |

## Architecture

```
Settings UI
       |
       v
+----------------------------------+
| ShortSwipeCustomization          | -- User selects key, direction, action
| Activity                         |
+----------------------------------+
       |
       v
+----------------------------------+
| ShortSwipeCustomization          | -- CRUD for mappings
| Manager                          | -- JSON persistence
+----------------------------------+
       |
       v (on gesture)
+----------------------------------+
| Pointers.onTouchUp (short swipe) | -- Check custom mapping first
+----------------------------------+
       |
       v (if custom found)
+----------------------------------+
| Keyboard2View.onCustomShortSwipe | -- Typed, editing, key-event, suffix and
|                                  |    template actions go to KeyEventHandler
+----------------------------------+
       |
       v (everything else)
+----------------------------------+
| CustomShortSwipeExecutor         | -- Execute TEXT/COMMAND/INTENT/TIMESTAMP
| .execute()                       |
+----------------------------------+
       |
       v (if INTENT)
+----------------------------------+
| IntentDefinition.parseFromGson() | -- Null-safe JSON deserialization
| validateIntent()                 | -- URI scheme, not this app
| context.startActivity/Service/   | -- Dispatch by IntentTargetType
|   sendBroadcast                  |
+----------------------------------+
```

## Data Model

### SwipeDirection

```kotlin
enum class SwipeDirection {
    N,   // North (up)
    NE,  // Northeast
    E,   // East (right)
    SE,  // Southeast
    S,   // South (down)
    SW,  // Southwest
    W,   // West (left)
    NW   // Northwest
}
```

### ActionType

`ActionType` persists the stable enum names `TEXT`, `COMMAND`, `KEY_EVENT`,
`INTENT`, `TIMESTAMP` and `TEMPLATE`. Its user-visible labels and descriptions are string
resources (`displayNameRes` and `descriptionRes`), resolved at the UI boundary.
Literal TEXT does not interpret a timestamp pattern or a dynamic template.

### ShortSwipeMapping

```kotlin
data class ShortSwipeMapping(
    val keyCode: String,           // Key identifier (e.g., "a", "e", "shift")
    val direction: SwipeDirection, // One of 8 directions
    val displayText: String,       // Max 4 chars for visual display
    val actionType: ActionType,    // TEXT, COMMAND, KEY_EVENT, INTENT, TIMESTAMP or TEMPLATE
    val actionValue: String,       // Text content, command name, keycode, JSON IntentDefinition, pattern or template
    val useKeyFont: Boolean = false // Use special_font.ttf for icons
)
```

## Storage Format

File: `short_swipe_customizations.json`

```json
{
  "version": 2,
  "mappings": {
    "a": {
      "N": { "displayText": "@", "actionType": "TEXT", "actionValue": "@", "useKeyFont": false },
      "NE": { "displayText": "sel", "actionType": "COMMAND", "actionValue": "selectAll", "useKeyFont": false }
    },
    "e": {
      "NW": { "displayText": "", "actionType": "COMMAND", "actionValue": "home", "useKeyFont": true }
    },
    "t": {
      "N": {
        "displayText": "wifi",
        "actionType": "INTENT",
        "actionValue": "{\"name\":\"Wi-Fi Settings\",\"action\":\"android.settings.WIFI_SETTINGS\"}",
        "useKeyFont": false
      }
    },
    "d": { "N": { "displayText": "date", "actionType": "TIMESTAMP", "actionValue": "yyyy-MM-dd", "useKeyFont": false } }
  }
}
```

## Available Commands

CommandRegistry contains 246 commands in 21 categories (`Category` enum, `CommandRegistry.kt:56`; `ALL_COMMANDS`). The full list by category is in the [Command Palette guide](../../customization/command-palette.md#available-commands). Examples:

### Core Categories

| Category | Example Commands |
|----------|------------------|
| `CLIPBOARD` | copy, copy_private, clear_clipboard, paste, cut, pasteAsPlainText |
| `EDITING` | undo, redo, clear, case_cycle, autofill, append_possessive, append_apostrophe |
| `CURSOR` | cursor_left, cursor_right, left, right, word_left, word_right |
| `NAVIGATION` | home, end, page_up, page_down, doc_home, doc_end |
| `SELECTION` | selection_cursor_left, selection_cursor_right, selection_cancel, select_word, select_line |
| `DELETE` | delete_word, forward_delete_word, delete_last_word, backspace, delete |
| `MODIFIERS` | shift, ctrl, alt, meta, fn |
| `FUNCTION_KEYS` | f1-f12 |
| `SPECIAL_KEYS` | esc, enter, tab, menu, insert, scroll_lock, compose |
| `EVENTS` | config, change_method, action, capslock, ctrl_lock, voice_input, minimize_bar, theme_next |
| `MEDIA` | media_play_pause, volume_up, volume_down |
| `SYSTEM` | search, calculator, calendar, brightness_up |

### Diacritics Categories

| Category | Example Commands |
|----------|------------------|
| `DIACRITICS` | accent_aigu, combining_grave, combining_aigu |
| `DIACRITICS_SLAVONIC` | combining_titlo, combining_palatalization |
| `DIACRITICS_ARABIC` | combining_fatha, combining_kasra, combining_sukun |
| `HEBREW` | dagesh, qamats, tsere |

## Public API

### ShortSwipeCustomizationManager

```kotlin
// ShortSwipeCustomizationManager.kt (signatures; a singleton, see getInstance)
class ShortSwipeCustomizationManager private constructor(private val context: Context) {
    suspend fun loadMappings()

    fun getMapping(keyCode: String, direction: SwipeDirection): ShortSwipeMapping?
    fun getMappingsForKey(keyCode: String): Map<SwipeDirection, ShortSwipeMapping>
    fun getAllMappings(): List<ShortSwipeMapping>

    suspend fun setMapping(mapping: ShortSwipeMapping)
    suspend fun removeMapping(keyCode: String, direction: SwipeDirection): Boolean
    suspend fun removeMappingsForKey(keyCode: String): Int

    // Reset All and its Undo
    suspend fun resetAll(): List<ShortSwipeMapping>
    suspend fun restoreAfterReset(removed: List<ShortSwipeMapping>): Int

    // Backup
    fun exportToJson(): String
    suspend fun importFromJson(json: String, merge: Boolean = false): Int
    suspend fun restoreFromJson(json: String)

    companion object {
        fun getInstance(context: Context): ShortSwipeCustomizationManager
    }
}
```

Stored entries this version cannot use (an unknown direction, an invalid pattern or template)
are kept as stored and written back (`StoredShortSwipes`), so one of them does not cost the
user the others.

### CustomShortSwipeExecutor

```kotlin
// CustomShortSwipeExecutor.kt:27 (abridged; a null inputConnection returns false first)
class CustomShortSwipeExecutor(private val context: Context) {
    fun execute(mapping: ShortSwipeMapping, inputConnection: InputConnection?, editorInfo: EditorInfo?): Boolean {
        return when (mapping.actionType) {
            ActionType.TEXT -> executeTextInput(mapping.actionValue, inputConnection)
            ActionType.COMMAND -> executeCommandByName(mapping.actionValue, inputConnection, editorInfo)
            // A raw key code is pressed through KeyEventHandler.key_up by
            // Keyboard2View.onCustomShortSwipe (CommandRouting.keyEventValue).
            ActionType.KEY_EVENT -> false
            ActionType.INTENT -> executeIntent(mapping.actionValue)
            ActionType.TIMESTAMP -> executeTimestamp(mapping.actionValue, inputConnection)
            // Templates never reach the executor: Keyboard2View routes them through
            // KeyEventHandler.execute_template (see "Dynamic templates" below).
            ActionType.TEMPLATE -> false
        }
    }
}
```

`ActionType` has six values (`ActionType.kt`): `TEXT`, `COMMAND`, `KEY_EVENT`, `INTENT`,
`TIMESTAMP`, `TEMPLATE`. Editing command names (`copy`, `paste`, `selectAll`, …) and key-event
commands (`home`, `end`, arrows, `backspace`, …) are pressed as the equivalent layout key would be
(`CommandRouting.editingValue` / `keyEventValue`) before the executor is reached.

### Single-apostrophe text actions

For TEXT mappings whose entire value is ASCII apostrophe or U+2019, Keyboard2View
uses the ordinary KeyEventHandler route with empty modifiers before invoking the
custom executor. Smart Punctuation can then reclaim only a verified automatic space;
manual whitespace and opening-quote behavior retain ordinary-key semantics. The same
route supports inline search/edit fields and typed-text bookkeeping. Successful actions
retain the normal custom-swipe haptic.

Other text macros remain literal. A multi-character apostrophe-s macro is not a possessive
transaction and does not provide suffix-only undo. Explicit suffix commands require
separate verified attachment and undo state; see "Verified suffix transactions and learning" below.

### Timestamp Action Type

The TIMESTAMP action type formats the current time with the pattern in `actionValue` and commits the result via `InputConnection.commitText`. `TimestampFormatter` reads the pattern, as it does for timestamp keys and for the dialog's preview and check: see [Timestamp Keys, "The two formatters"](timestamp-keys-spec.md#the-two-formatters). A pattern it cannot format types nothing.

Invalid patterns are caught and result in a no-op (`false` return). Preset chips in `CommandPaletteDialog` provide the common patterns (`yyyy-MM-dd`, `HH:mm`, `yyyy-MM-dd HH:mm`, ISO 8601, etc.); users can also enter any custom pattern.

### Terminal-Aware Paste

Both the `AvailableCommand.PASTE` and `CommandRegistry` "paste" paths use `handlePaste()`. For terminal targets (built-in detection plus **Settings > Advanced > Custom terminal packages**) it reads the system clip and commits its text directly; other editors keep `performContextMenuAction(android.R.id.paste)`:

```kotlin
// CustomShortSwipeExecutor.kt
private fun handlePaste(inputConnection: InputConnection, editorInfo: EditorInfo?): Boolean {
    return if (TerminalUtils.isTerminalApp(editorInfo, Config.globalConfigOrNull()?.custom_terminal_packages)) {
        pasteFromSystemClipboard(inputConnection)
    } else {
        inputConnection.performContextMenuAction(android.R.id.paste)
    }
}
```

`pasteFromSystemClipboard` coerces the first clip item to text and calls `commitText`; a null or empty clip inserts nothing. `KeyEventHandler.handlePaste()` applies the same rule to the regular paste key. Terminals usually implement neither the context-menu paste nor a Ctrl+V key event through the IME, which is why an earlier Ctrl+V approach was replaced.

### Pinned Clipboard Commands (paste_pinned_N)

Five commands (`paste_pinned_1` through `paste_pinned_5`) allow direct insertion of pinned clipboard entries by position, without opening the clipboard panel.

**CommandRegistry registration:**

```kotlin
// Category.CLIPBOARD entries in CommandRegistry (names and descriptions are string resources)
Command("paste_pinned_1", R.string.cmd_paste_pinned_1, R.string.cmd_paste_pinned_1_desc, Category.CLIPBOARD,
    keywords = listOf("pin", "pinned", "clipboard", "paste", "1", "first")),
// ... through paste_pinned_5
```

**Execution in CustomShortSwipeExecutor** (`executePastePinned`, `CustomShortSwipeExecutor.kt:511`, abridged):

```kotlin
private fun executePastePinned(commandName: String, inputConnection: InputConnection): Boolean {
    // Extract the 1-based index from command name (e.g., "paste_pinned_3" -> 3)
    val index = commandName.removePrefix("paste_pinned_").toIntOrNull()
    if (index == null || index < 1) return false

    // The clipboard pane is closed on a locked screen; a gesture must not read out of it either.
    val directBoot = DirectBootManager.getInstance(context)
    if (directBoot.isDeviceLocked || !directBoot.isUserUnlocked) return false

    val db = ClipboardDatabase.getInstance(context)
    val pinnedEntries = db.getPinnedEntries()

    if (index > pinnedEntries.size) {
        showToast(/* R.plurals.short_swipe_pinned_entry_missing: index, pinnedEntries.size */)
        return false
    }

    val entry = pinnedEntries[index - 1] // Convert to 0-based
    // Chunked like every clipboard-entry commit
    if (!LargeTextCommit.commit(inputConnection, entry.content)) return false
    return true
}
```

Key implementation details:
- Uses `ClipboardDatabase.getInstance(context)` singleton to access the clipboard database
- `getPinnedEntries()` returns entries ordered by `position` ascending, then id (`ClipboardDatabase.kt:961`: the user-defined sort order)
- Refused while the device is locked
- Index is 1-based in the command name, converted to 0-based for list access
- Graceful failure: shows a toast with the actual pinned count if the index exceeds available entries
- All exceptions caught and surfaced as a toast ("Failed to read pinned entry"), never crashes

### Text Limit (MAX_ACTION_LENGTH)

The `actionValue` field on `ShortSwipeMapping` is capped at `MAX_ACTION_LENGTH` (4096 characters). This limit applies to all action types — TEXT input content, COMMAND names, KEY_EVENT codes, and serialized INTENT JSON.

```kotlin
companion object {
    const val MAX_ACTION_LENGTH = 4096
}
```

The previous limit was 100 characters, which was insufficient for long text snippets, multi-line templates, and serialized intent JSON payloads.

### Paste Button in Custom Text Input

The `CommandPaletteDialog` text input field includes a trailing paste `IconButton`. This exists because Jetpack Compose `Dialog` does not reliably receive `performContextMenuAction(android.R.id.paste)` from the IME — the paste action is silently dropped.

The workaround reads directly from `ClipboardManager`:

```kotlin
trailingIcon = {
    IconButton(onClick = {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val clip = clipboard?.primaryClip
        if (clip != null && clip.itemCount > 0) {
            val pasteText = clip.getItemAt(0).coerceToText(context).toString()
            if (pasteText.isNotEmpty()) {
                val combined = text + pasteText
                onTextChange(combined.take(ShortSwipeMapping.MAX_ACTION_LENGTH))
            }
        }
    }) {
        Icon(imageVector = Icons.Filled.Create, contentDescription = stringResource(R.string.command_palette_paste_desc))
    }
}
```

The pasted content is appended to existing text and truncated to `MAX_ACTION_LENGTH`.

### CommandRegistry

```kotlin
object CommandRegistry {
    data class Command(
        val name: String,                      // persisted; KeyValue.getKeyByName() name
        @StringRes val nameRes: Int,           // cmd_<id>
        @StringRes val descriptionRes: Int,    // cmd_<id>_desc
        val category: Category,
        val symbol: String? = null,
        val keywords: List<String> = emptyList()   // English search aids
    )

    val ALL_COMMANDS: List<Command>
    val totalCount: Int

    fun getByCategory(): Map<Category, List<Command>>
    fun getByCategory(category: Category): List<Command>
    internal fun search(query: String, text: ResultText, english: ResultText? = null): List<Command>
    internal fun searchRanked(query: String, text: ResultText, english: ResultText? = null): List<Command>
    fun getByName(name: String): Command?
    fun getKeyValue(commandName: String): KeyValue?
    fun getDisplayInfo(commandName: String): CommandDisplayInfo
}
```

## Intent Action Type

The INTENT action type allows users to fire Android Intents directly from a swipe gesture. This enables launching apps, starting services and sending broadcasts.

### IntentDefinition

```kotlin
data class IntentDefinition(
    val name: String = "",                        // Human-readable label
    val targetType: IntentTargetType = IntentTargetType.ACTIVITY,  // ACTIVITY, SERVICE, or BROADCAST
    val action: String? = null,                   // e.g., "android.intent.action.VIEW"
    val data: String? = null,                     // URI, e.g., "https://google.com"
    val type: String? = null,                     // MIME type, e.g., "text/plain"
    val packageName: String? = null,              // Target package
    val className: String? = null,                // Target component class
    val extras: Map<String, String>? = null       // Key-value extras (String values only)
)

enum class IntentTargetType {
    ACTIVITY,   // Start an activity (most common)
    SERVICE,    // Start a foreground/background service
    BROADCAST   // Send a broadcast intent
}
```

### Gson-Safe Parsing

Gson uses `sun.misc.Unsafe` to instantiate Kotlin data classes, bypassing the constructor. This means non-nullable fields with Kotlin defaults (`name: String = ""`) become `null` when the JSON key is absent. `IntentDefinition.parseFromGson()` re-applies Kotlin defaults after deserialization:

```kotlin
companion object {
    fun parseFromGson(json: String): IntentDefinition? {
        // (wrapped in try/catch: any exception returns null)
        val raw = Gson().fromJson(json, IntentDefinition::class.java) ?: return null
        return IntentDefinition(
            name = raw.name ?: "",
            targetType = raw.targetType ?: IntentTargetType.ACTIVITY,
            // nullable fields pass through unchanged
            action = raw.action, data = raw.data, type = raw.type,
            packageName = raw.packageName, className = raw.className,
            extras = raw.extras
        )
    }
}
```

### Intent Validation

Before execution, `CustomShortSwipeExecutor.validateIntent()` checks:

| Check | Rule |
|-------|------|
| Action or package | Must have at least one of `action` or `packageName` |
| Not CleverKeys itself | `packageName` is not this app, `className` and `action` do not start with one of its package names (either build). An intent to itself also reaches components closed to other apps, and a definition may come from somebody else's layout file |
| URI scheme | If `data` set, `Uri.parse()` result must have a non-blank scheme |

Note: `Uri.parse()` on Android never throws; it silently produces an opaque URI. The scheme check catches malformed URIs like `"not a uri"`.

### Intent Execution Flow

When both `data` and `type` are set, `Intent.setDataAndType()` must be used. Calling `Intent.setData()` clears the type and vice versa — this is an Android API pitfall that was caught in code review.

```kotlin
when {
    hasData && hasType -> intent.setDataAndType(Uri.parse(data), type)
    hasData -> intent.data = Uri.parse(data)
    hasType -> intent.type = type
}
```

Dispatch by target type:
- **ACTIVITY**: `context.startActivity(intent)` with `FLAG_ACTIVITY_NEW_TASK`; `ActivityNotFoundException` becomes a message. There is no pre-check: since Android 11 `resolveActivity()` and `getPackageInfo()` report every app outside the manifest's `<queries>` as missing, while `startActivity()` reaches it.
- **SERVICE**: `context.startService(intent)`; a `null` result (no such service, or not visible to this app) is reported as "app not found".
- **BROADCAST**: `context.sendBroadcast(intent)`.

Extras are stored as text and sent as strings, except the three `com.termux.RUN_COMMAND_*` ones
Termux reads as a string array (`ARGUMENTS`, split at commas, `\,` for a literal comma) or a
boolean (`BACKGROUND`, `REPLACE_COMMA_ALTERNATIVE_CHARS_IN_ARGUMENTS`): `IntentDefinition.typedExtra`.

Termux commands do not run in 2.0. Termux protects `RunCommandService` with the permission
`com.termux.permission.RUN_COMMAND`, which this app does not request (nor `com.termux` in
`<queries>`), so the two Termux presets are not offered (`IntentDefinition.TERMUX_PRESETS`; once the
permission is requested, append them to `PRESET_ENTRIES`). A mapping saved earlier, or typed by hand,
is still sent; its failure is reported as the missing permission.

### Intent Presets (10 built-in)

| Preset | Target | Action | Use Case |
|--------|--------|--------|----------|
| Open Browser | ACTIVITY | `VIEW` | Open URL in browser |
| Share Text | ACTIVITY | `SEND` | Share text via share sheet |
| Dial Phone | ACTIVITY | `DIAL` | Open phone dialer |
| Send Email | ACTIVITY | `SENDTO` | Open email composer |
| Open Settings | ACTIVITY | `SETTINGS` | System settings |
| Wi-Fi Settings | ACTIVITY | `WIFI_SETTINGS` | Wi-Fi settings page |
| Bluetooth Settings | ACTIVITY | `BLUETOOTH_SETTINGS` | Bluetooth settings page |
| Open Camera | ACTIVITY | `IMAGE_CAPTURE` | Launch camera |
| Open Maps | ACTIVITY | `VIEW` (geo:) | Open maps with query |
| Web Search | ACTIVITY | `WEB_SEARCH` | Web search |

### XML Round-Trip (Layout Import/Export)

Export XML and modified layout copies write every action type with one serializer,
`XmlAttributeMapper.layoutValue`, in the `label:action` form the layout parser reads back as the
same action — e.g. `Open:intent:'{"name":"Open Browser",…}'`, `hell:'hello'`, `{}:template:'…'`.
`KeyValueParser.parseIntentKeydef()` reads an intent as a key of its own kind (`Kind.Intent`), and
the keyboard starts that intent when the key is pressed; text is never read as an intent. Saving a
layout that adds intents lists them and asks first (`LayoutIntents`), and so does importing a
backup that adds some (`ImportedIntents`). Inside the
quotes a backslash escapes the next character (`\\`, `\'`). Files exported before 2026-10-30
(a bare `'hello'`, `intent:'…'`) import as before: such a subkey types its quoted source until the
layout is exported again.

### ShortSwipeMapping Factory & Accessor

```kotlin
// Factory method
ShortSwipeMapping.intent(keyCode, direction, displayText, intentJson, useKeyFont)

// Accessor — uses parseFromGson for null safety
fun getIntentDefinition(): IntentDefinition? {
    return if (actionType == ActionType.INTENT) {
        IntentDefinition.parseFromGson(actionValue)
    } else null
}
```

The `actionValue` for INTENT mappings is a JSON string capped at `MAX_ACTION_LENGTH` (4096 chars).

## Implementation Details

### Integration with Pointers.kt

Custom mappings are checked before built-in subkeys, in the touch-up short-gesture branch
of `Pointers.onTouchUp`. There is no `handleShortGesture` method. For a found mapping
(`Pointers.kt:1440-1466`):

1. Modifiers, dead keys, compose, timestamp, macro and slider commands are emitted through
   the key pipeline like a layout subkey (`CommandRouting.keyPipelineValue`).
2. Otherwise the one-shot modifiers are spent and `_handler.onCustomShortSwipe(mapping, mods)`
   is called with the user's modifiers.
3. `Keyboard2View.onCustomShortSwipe` (`Keyboard2View.kt:1288`) routes typed values, the two
   suffix commands, templates, editing commands and key-event commands through
   `KeyEventHandler`; anything left goes to `CustomShortSwipeExecutor.execute`.

### Modifier Key Support

Custom mappings are looked up before the check that blocks built-in sublabel gestures while a
modifier is active on a character key, so they work with Shift/Ctrl/Alt active. A mapping
that presses a key applies the user's held, latched or locked modifiers; auto-capitalisation's
Shift is released first and does not apply.

### Icon Font Rendering

A mapping with `useKeyFont = true` draws its `displayText` with the keyboard's icon font
(`Theme.Computed.Key.label_paint(special_font = true, …)`), as layout keys with icon symbols do.

### Direction Zone Colors (UI)

The customization UI uses distinct colors for each direction (`ShortSwipeCustomizationActivity.kt:891-898`, drawn at 25% alpha):

| Direction | Color |
|-----------|-------|
| NW | Red (#FF6B6B) |
| N | Teal (#4ECDC4) |
| NE | Yellow (#FFE66D) |
| W | Mint (#95E1D3) |
| E | Coral (#F38181) |
| SW | Purple (#AA96DA) |
| S | Cyan (#72D4E8) |
| SE | Pink (#FCBAD3) |

## October 6 routing regressions

A custom single ASCII or curly apostrophe uses ordinary key punctuation routing.
With readable selection data, it can reclaim an owned automatic space only at a
collapsed selection with a matching cursor stamp. Reported ranges and manual spaces
are preserved; editors without selection data retain the existing text/ownership fallback.
Multi-character TEXT actions remain literal. `SmartAutoSpaceTest` and
`Keyboard2ViewCustomSwipeDispatchTest` protect these boundaries.

`PointersGestureRoutingTest` loads an actual persisted custom mapping on a cold start
with swipe typing disabled, protecting GH #145 without requiring a model load.
Full validation is recorded in [testing strategy](https://github.com/tribixbite/CleverKeys/blob/main/docs/specs/testing-strategy.md).
Explicit suffix transactions and dynamic templates are implemented below.

## Explicit dynamic templates

`ActionType.TEMPLATE` and `KeyValue.Kind.Template` hold a validated template payload.
`DynamicTemplate` parses doubled brace escapes and the four fixed tokens in one pass.
Provider values are memoized per invocation and never parsed recursively. Bounds are
UTF-16 units: 4,096 input, 65,536 expanded. Existing TEXT values bypass this parser.

The shared `KeyEventHandler.execute_template` guards all five inline modes and the
editor identity/start epoch. `EditorReadback` captures a bounded prefix/suffix,
absolute selection endpoints and exact selected text. Resolution and validation happen
before one `commitText`, including absolute-offset overflow checks; replacement readback verifies the collapsed end and surrounding
text. A cursor marker then uses `setSelection` with a UTF-16 offset and verifies it.
False/throwing/partial writes and failed cursor moves return failure without retries or
compensating deletions. Batch editing would not make the operation atomic.

Only plain `ClipData.Item.text` is read, only when requested; content coercion/network
reads are absent. Password fields fail closed. Editing invalidates old word/space/undo
and prediction ownership through `LearningHooks.onExplicitEdit`; payload data does not
enter the learning funnel. Failure feedback uses the suggestion bar. The custom-gesture
path returns immediately after TEMPLATE handling, including failure, so a rejected
payload cannot fall through as an ordinary named command or literal string.

Both assignment contexts use `CommandPaletteDialog` and its template editor. JSON,
backup and XML preserve TEMPLATE. `KeyValueParser` supports both quoted template
syntaxes; prefixed template, timestamp and intent payloads share quote parsing that
preserves escaped apostrophes and backslashes.
Coverage lives in `KeyValueParserTest` and native `DynamicTemplateTest`. Final run
counts belong to the [testing strategy source](https://github.com/tribixbite/CleverKeys/blob/main/docs/specs/testing-strategy.md).

## Verified suffix transactions and learning

`append_possessive` / `append_apostrophe` map to Editing keys and are included in the
command/Extra Keys catalogs, labels and accessibility descriptions. The shared key
handler guards inline priority and invokes SuggestionHandler. Custom gestures route
these commands directly with success-only feedback rather than executing raw TEXT.

SuggestionHandler captures WordEditReceipt after a successful candidate commit or
verified typed-word boundary: editor identity/session, Config generation/language,
exact VerifiedSuffixEdit and the latest opaque LearningCommit. At invocation it
revalidates collapsed editor readback and full word+owned separator.

A space the user types immediately after completing a word is recorded as that word's
attachable separator (`James` + typed space + Append 's → `James's `). The command is an
explicit request to edit the word just completed, and that space is the boundary that
completed it; the receipt holds the caret and guard text of that exact moment. A space
typed anywhere else is never attachable: any later edit, caret move or field change
expires the receipt first. This does not change smart punctuation, which still preserves
typed spaces for punctuation keys. VerifiedSuffixEdit
requires acknowledged composition completion and unchanged readback before selecting
only the owned tail, writing the exact suffix/space, and reading back. A false or
throwing result is reconciled only when the desired edit is observed exactly, without
retry. Suffix-only undo precedes legacy word undo and consumes an attempted failed undo.

Predictor's typed receipt API validates instance/commit/epoch, prior context, immutable
learning gates, language and store mutation versions. ContextModel aggregates receipts
from actual writes; disabled/no-op sinks produce none. Replacement validates under
bigram→trigram→vocabulary locks (never held across InputConnection), consumes the old
identity, reverses owned increments, restores prior context and records the full new
word with a fresh handle. Config/field permission/language away-and-back and store
reset/import/cleanup expire handles permanently. Timestamps/cap evictions are not rewound;
persistence is not an atomic storage transaction. The existing word-based rollback
API remains separate; suffix replacement never uses its spelling fallback.

### Editor callback limitation

Android selection callbacks contain no operation ID and arrive asynchronously; API 24–27
TextView/WebView/Compose editors and Chrome can report them several main-loop turns late
(Saga, Android 14, Chrome: before the fix, the Backspace after "Append apostrophe" deleted
two characters instead of undoing the suffix). Suffix writes and continuous separators
accept their own expected original-caret/tail-selection/final-caret callbacks through an
`OwnedSelectionLedger` of at most three entries that expires by consumption, by a later
operation, or after a 2-second monotonic bound — not on the next loop turn. Each accepted
callback also requires the same session and an exact readback of the operation's final
state. A word receipt additionally accepts the two carets just before its word (left by a
separate separator or partial-deletion write in the same commit), again only on exact
readback, so typing "I" then swiping "want" keeps "Append 's" available. Real ranged
selections, unmatched or expired callbacks invalidate ownership.

Cost: the receipt is one editor readback (three InputConnection reads; the whole-word
check reuses its guard text), and the final callback after each plain word reads nothing,
because every command re-verifies the receipt in full. Deferring the commit-time readback
was rejected: its caret is what proves the cursor never left the word. The shared selection gate keeps UI
notifications unconditional, while consumed owned events bypass continuous cancellation
and manual cursor synchronization; otherwise stale coordinates would erase the new
auto-space stamp. An identical manual away/back sequence
inside that window (up to 2 seconds) can be indistinguishable from delayed owned callbacks.
This limitation requires cross-editor device testing; it is not an absolute guarantee
that every cursor excursion can be identified.

Template execution finishes composition and verifies the same editor/selection before
its single text write. Refusal to finish composition aborts before insertion. A partial
write or rejected caret move is reported without repeating or compensating the text.
