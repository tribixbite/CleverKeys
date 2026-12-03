# IME Key Routing Skill

Use this skill when adding new inline input modes to the keyboard (search boxes, edit fields, tag inputs, or any view that needs to receive typed text within the IME's own UI). This is the single most important pattern for clipboard and content pane features.

## The Core Problem

Android IMEs **cannot type into their own views**. When the user taps a key on CleverKeys, `KeyEventHandler.sendText()` sends the text to the **target app's InputConnection** (e.g., a text field in Chrome). There is no way to redirect this to an EditText or TextView inside the keyboard's own UI using standard Android APIs.

**Solution**: Intercept key events in `KeyEventHandler.sendText()` and route them to the correct internal view based on the current mode.

## The Routing Chain

```
Key press → KeyEventHandler.sendText(text)
    ↓
    Checks modes in PRIORITY ORDER:
    1. recv.isClipboardTagMode()    → recv.insertToClipboardTag(text)
    2. recv.isClipboardEditMode()   → recv.insertToClipboardEdit(text)
    3. recv.isClipboardSearchMode() → recv.appendToClipboardSearch(text)
    4. recv.isEmojiPaneOpen()       → recv.appendToEmojiSearch(text)
    5. recv.isGifPaneOpen()         → recv.appendToGifSearch(text)
    6. (none active)                → send to target app InputConnection
```

Backspace follows the **same priority chain** in `key_up()` for `KEYCODE_DEL` (the
`KeyValue.Kind.Keyevent` branch, `KeyEventHandler.kt:89` — note it is NOT `key_down()`;
`key_down()` only handles autocap stop and sliders).

**#110 Backspace undos (app editor, after the inline/modal branches):** suffix undo, then
`handleBackspaceUndoSwipe` (deletes `getLastAutoInsertedWord()` + its space; it defers whenever an
autocorrect undo is armed), then `handleBackspaceUndoAutocorrect` (replaces the
`getLastAutoInsertedWord()` text with `getLastAutocorrectOriginalWord()`). Both read records that
describe ONLY the last commit, so every other commit must end them: `onSuggestionSelected`
clears the autocorrect record on each acknowledged commit (swipe, continuous phrase word, bar
tap), `KeyEventHandler.commitClipboardText` clears both before a paste, a typed first letter
clears both, and `KeyboardReceiver.getLastAutocorrectOriginalWord` answers only while the last
commit source is AUTOCORRECT (`PredictionContextTracker.backspaceAutocorrectUndoOriginal`). The
record survived a swipe before 2026-11-29: `teh ` → `the`, swipe `world`, Backspace gave
`the teh ` and learned `teh` (Note10+ r32). Tests: `LearningFunnelBookkeepingTest` "#110
Backspace after a later commit" (real KeyEventHandler + KeyboardReceiver over the harness).
An emoji or punctuation after the word leaves the records: the readback refuses while it stands,
and once Backspace has removed it the corrected word is again last before the caret (kept as is).
**Every autocorrect undo offers the add (Saga r33, 2026-11-29):** the bar-tap undo
(`handleAutocorrectUndo`) and Backspace's (`LearningHooks.onAutocorrectUndone`, which now gets the
field's EditorInfo) both end in `SuggestionHandler.offerAddAfterAutocorrectUndo`: "Add “x” to
dictionary?" in the bar, never the add itself, never in a password / terminal / remote field, shown
in incognito. It records the word as the last autocorrect original with a non-AUTOCORRECT commit
source (as the typed-word prompt does), so neither undo fires again and the parked-caret sync keeps
the bar. Before, Backspace restored the word and left the bar on the autocorrect's
`original | correction` pair. Swipe undo is not an autocorrect
undo and offers nothing. Tests: `LearningFunnelBookkeepingTest`
`backspaceUndoOfAnAutocorrectOffersToAddTheRestoredWord` / `…OffersNothingInAPasswordField`.

**Bar prompts end at ANY text or selection event (D4, maintainer 2026-11-29):** "Add “x” to
dictionary?" (typed word, after an autocorrect undo) and "Prefer “x” when swiping?" carry a
`SuggestionHandler.PromptAnchor` (text around the caret right after the write that raised them);
`dismissBarPrompt()` is THE end of them (clears `specialPromptActive`, the word recorded as last
autocorrect original, the swipe offer, the bar). Called by: `KeyEventHandler.key_up` for every
Char/String/Keyevent/Editing/Slider/Macro/Template/Timestamp key and the IME action, `key_down` of a
slider, clipboard-pane text and media pastes (`LearningHooks.dismissBarPrompt`); SuggestionHandler's
`handleRegularTyping`, `handleBackspace`, `handleDeleteLastWord`, `handleNonTextInput` (Enter,
arrows, editing commands, a GIF via `KeyboardReceiver.insertGif`), swipe results,
`onInputFieldStarted`, `onEditorSessionChanged` (hide, restart, dictation write); and
`onEditorSelectionChanged` when the editor no longer shows the anchor (an app-side paste, a field
the app cleared, a caret the user placed, any non-empty selection). The R-7 race stays fixed by the
anchor itself: the prompt's own callbacks read the anchor's text, and a lagging editor that does
not show the raising space yet (`staleBefore`) keeps it too. An unreadable editor keeps the prompt
until one of the keyboard's own events. The autocorrect undo pair (`wrold | world`) is NOT anchored
(Backspace is its undo key). **Pastes and glued words (r35, 2026-11-30):** the paste key, Ctrl+V
and pane/terminal pastes report `LearningHooks.onTextPasted` (`KeyEventHandler.handlePaste`,
`commitClipboardText`); until the user types (`handleRegularTyping` reads and clears
`pastedTextAtCaret`; Backspace and a field start clear it) neither the `+word` chip nor the space's
add prompt names the word the paste left at the caret. The tracker splits words at digits and
`./:@#?&=%~\\`, so `pastetext` of `r35pastetext` looked like a word: `PredictionContextTracker.
caretInNonProseToken` (sync: `AutocorrectContextGuard.isCaretInNonProseToken` over the whitespace
token around the caret; typing: `noteTypedText`) keeps the chip off any piece of such a token, as
the add prompt already was (`isNonProseContext`). Smart punctuation (r35 finding 4, kept): only the
AUTOMATIC space (a suggestion/swipe commit's, `markAutoSpacePending`) is swallowed before `.`; the
space after a typed word is the user's even when autocorrect rewrote the word before it, so
`zorpf ` + `.` is `zorpf .` with or without a correction and its Backspace undo
(`OpeningPunctuationSpacingTest.aFullStopAfterAnAutocorrectUndoKeepsTheSpace…`). Tests:
`AddToDictionaryPromptTest` (one per event class, real handler routes; `aPasteOffersNoChip…`,
`aWordGluedToDigitsIsNeverOffered`), `KeyEventHandlerLearningHooksTest.everyWritingOrMovingKeyDismissesTheBarPromptFirst`,
`KeyboardReceiverPaneHostTest.gifTapWithMarkedIdCommitsTheCasePreservedUrl`. No prompt, chip or
undo offer in URI / e-mail fields at all (D3, `fieldOffersDictionaryAdds`).

**Resumed words are never autocorrected (r36, 2026-11-30, maintainer rule).** Pixel r36: paste
`hello zorpf` + space gave `hello corps `, `hello teh` + space `hello the ` (AnySoftKeyboard and
LatinIME leave pasted text alone). A word CleverKeys did not see the user type in this word is
RESUMED, and space (or a mark: only space ever corrected) commits it as it stands, I-casing included;
bar suggestions still show and a tapped one still replaces it. ONE signal for paste and caret:
`SuggestionHandler.pendingTypedWord == null` (the W5 learn-funnel field: set by the letter / ZWNJ /
ZWJ / spelling-mark branches of `handleRegularTyping`, dropped by cursor sync onto any other word,
by `onTextPasted` (paste key, pane, terminal, and since r36 the app-editor Ctrl+V / Ctrl+Shift+V
key event in `KeyEventHandler.key_up`, before the send), field start, commits). `handleBackspace` now
ADOPTS the word at the caret (a deleted letter makes a resumed word the user's, as a typed letter
already did), so autocorrect and learning agree: a resumed word is neither replaced nor learned as
typed until the user edits it. The space path and the bar highlight both pass it to
`SpaceCommitResolver.resolve(resumed = …)`, so nothing is highlighted as a replacement either.
`pastedTextAtCaret` stays separate: it only hides the `+word` chip / add prompt for a pasted
word (a caret-resumed unknown word still offers them). Mirrors AOSP LatinIME `Suggest`
(`|| wordComposer.isResumed()`). Tests: `AddToDictionaryPromptTest` "r36: resumed words…" (paste +
space / punctuation / `i`, paste + letter, paste + Backspace, caret after a word, typed-left-and-back,
caret + letter, typed control), `SpaceCommitPreviewTest.resumedWord_isNeverReplaced`,
`KeyEventHandlerLearningHooksTest.everyKeyboardPasteReportsItself`.

**Auto-capitalisation's Shift and shortcuts (2026-11-29):** auto-capitalisation's Shift (a FAKE,
unlocked Shift pointer) never latches while Ctrl, Alt, Meta or Fn is latched or locked
(`Pointers.set_fake_pointer_state`, `holdsChordModifier`), is removed when the user latches or locks
one of them (`dropAutocapShift`), and `Pointers.getModifiers` leaves it out of any set that holds
one (a finger-held Ctrl too). Caps lock and a Shift the user latched still join a chord. Found on
the Pixel r32: Ctrl locked, Ctrl+A at a field start re-latched Shift and the next Backspace went
out as Ctrl+Shift+Backspace, which opened Chrome's "Delete browsing data". Tests:
`ModifierLongPressLockTest` "auto-capitalisation and chords".

**Space-bar caret slider: left as it was (2026-11-29).** The Pixel r32 round measured a reversal
offset (caret 40, slide 160 px left and back to the press point → 50; right and back from 20 → 10;
one-direction slides symmetric). A fix (`f83795649`, position mapping) was reverted at the maintainer's
request: the slider's feel is the reference and must not change for 2.0. The likely cause, for a
future look only: the lead-in before the slider takes over (`swipe_dist_px`) counts on one leg, and
each move is scaled by the speed of the moment in `Pointers.Sliding.onTouchMove`.

**Unfinished word flush needs the editor (2026-11-29):** `SuggestionHandler.flushPendingTypedWord`
(Enter / the IME action, leaving the field, a swipe after typing) learns the typed word only while
the editor still shows it at the caret (`editorShowsTokenAtCaret`: an EMPTY read means the app
cleared the field; null, an unreadable editor, is no evidence). Pixel r32: `AbcdEfCdabC` in Settings
search, then the app's Clear (X), was learned on leaving. Tests: `LearningFunnelBookkeepingTest`
`aTypedWordTheApp…`.

## File Responsibilities

| Layer | File | Role |
|-------|------|------|
| **Router** | `KeyEventHandler.kt` | Checks mode flags, calls appropriate insert/backspace methods |
| **Interface** | `KeyEventHandler.IReceiver` | Defines mode check + text manipulation methods with default no-ops |
| **Delegation Bridge** | `KeyEventReceiverBridge.kt` | Proxies `IReceiver` calls to `KeyboardReceiver` — **KeyEventHandler's `recv` is THIS, not KeyboardReceiver** |
| **Receiver** | `KeyboardReceiver.kt` | Full `IReceiver` impl, delegates to managers |
| **Manager** | `ClipboardManager.kt` | Owns clipboard mode state, delegates to views |
| **View** | `ClipboardHistoryView.kt` | Owns the actual EditText/TextView and performs text manipulation |

> **⚠ CRITICAL**: `KeyEventHandler.recv` → `KeyEventReceiverBridge` → `KeyboardReceiver` → Manager.
> If you add methods to `IReceiver` + `KeyboardReceiver` but forget `KeyEventReceiverBridge`,
> calls silently fall through to `IReceiver` defaults (false/no-op). No crash, no log.
> This bug has occurred TWICE: emoji search (#41 v7) and tag mode.

## How to Add a New Input Mode

### Step 1: Define IReceiver methods (KeyEventHandler.kt)

Add to the `IReceiver` interface at the correct priority position:

```kotlin
interface IReceiver {
    // ... existing methods ...

    // NEW: My custom input mode
    fun isMyCustomMode(): Boolean = false
    fun insertToMyCustomMode(text: String) {}
    fun backspaceMyCustomMode() {}
}
```

**Default implementations return false/no-op** so existing IReceiver implementors don't break.

### Step 2: Add routing in sendText() and key_up() (KeyEventHandler.kt)

In `sendText()`, add the check **at the correct priority position**:

```kotlin
private fun sendText(text: CharSequence, isKeyRepeat: Boolean = false) {
    // Higher priority modes checked first
    if (recv.isClipboardTagMode()) { ... }
    if (recv.isClipboardEditMode()) { ... }

    // NEW: Insert before search mode if it should take priority over search
    if (recv.isMyCustomMode()) {
        recv.insertToMyCustomMode(text.toString())
        return
    }

    if (recv.isClipboardSearchMode()) { ... }
    // ...
}
```

In `key_up()` (the `Kind.Keyevent` branch), add KEYCODE_DEL handling in the same priority chain:

```kotlin
if (key.getKeyevent() == KeyEvent.KEYCODE_DEL && recv.isMyCustomMode()) {
    recv.backspaceMyCustomMode()
}
```

### Step 3: Add delegation in KeyEventReceiverBridge.kt

**This step is mandatory. Skipping it = silent no-op (the bug that hit emoji search and tag mode).**

The bridge proxies all `IReceiver` calls from `KeyEventHandler` to `KeyboardReceiver`. New methods need explicit delegation:

```kotlin
// In KeyEventReceiverBridge.kt — add alongside existing mode delegations
override fun isMyCustomMode(): Boolean {
    return receiver?.isMyCustomMode() ?: false
}

override fun insertToMyCustomMode(text: String) {
    receiver?.insertToMyCustomMode(text)
}

override fun backspaceMyCustomMode() {
    receiver?.backspaceMyCustomMode()
}
```

### Step 4: Implement in KeyboardReceiver.kt

```kotlin
override fun isMyCustomMode(): Boolean {
    return clipboardManager.isInMyCustomMode()
}

override fun insertToMyCustomMode(text: String) {
    clipboardManager.insertToMyCustom(text)
}

override fun backspaceMyCustomMode() {
    clipboardManager.backspaceFromMyCustom()
}
```

### Step 5: Add manager methods (ClipboardManager.kt)

```kotlin
// Mode state
private var myCustomMode = false
private var myCustomEditText: EditText? = null  // or TextView

fun isInMyCustomMode(): Boolean = myCustomMode

// ⚠ ALWAYS use setText + setSelection — NOT editable.replace() or EditText.append().
// Those methods don't reliably work when the IME owns the view.
// See KeyboardReceiver.kt:752 comment and GIF/emoji search implementations.
fun insertToMyCustom(text: String) {
    val et = myCustomEditText ?: return
    val current = et.text?.toString() ?: ""
    val newText = current + text
    et.setText(newText)
    et.setSelection(newText.length)
}

fun backspaceFromMyCustom() {
    val et = myCustomEditText ?: return
    val current = et.text?.toString() ?: ""
    if (current.isNotEmpty()) {
        val newText = current.dropLast(1)
        et.setText(newText)
        et.setSelection(newText.length)
    }
}
```

### Step 6: EditText/TextView setup

**Critical**: Set `inputType = InputType.TYPE_NULL` on any EditText within the IME:

```kotlin
val editText = EditText(context).apply {
    inputType = InputType.TYPE_NULL  // Prevents Android soft keyboard
    // We ARE the keyboard — input routed via KeyEventHandler
}
```

For `TextView` (like the search bar), use `text` property directly since it's not editable.

## Priority Rules

1. **Tag mode > Edit mode > Search mode** — Tag and edit are modal (one entry at a time). Search is ambient (filters while browsing).
2. **Clipboard modes > Emoji/GIF modes** — These are mutually exclusive panes, but the check order matters for safety.
3. **Mutual exclusion**: Entering edit mode clears search mode. Entering tag mode should block edit mode.
4. **Guard clicks**: All click handlers in getView() check `if (!isEditing())` to prevent conflicting states.

## The Inline View Pattern (NOT AlertDialog)

**NEVER use AlertDialog for input within the IME.**

AlertDialog creates a separate window (`TYPE_APPLICATION_ATTACHED_DIALOG`) that:
- Flickers and teleports (window positioning fights with IME window)
- Cannot reliably receive key events from the keyboard below
- Obscures the keyboard, breaking the user experience

**Instead, use inline views** embedded in the clipboard pane's own view hierarchy:
- **Search bar**: `TextView` in `clipboard_pane.xml`, always visible in the header row
- **Edit field**: `EditText` in `clipboard_history_entry.xml`, shown per-entry when editing
- **Tag panel**: `LinearLayout` in `clipboard_pane.xml`, replaces entry list when active

These views live inside the IME's own view tree, so:
- No separate window = no flicker/teleport
- Key routing works identically through the chain above
- The keyboard remains visible below the panel

## Existing Modes Reference

### Search Mode (ambient)
- **State**: `ClipboardManager.searchMode: Boolean`
- **View**: `TextView` (`clipboard_search`) in `clipboard_pane.xml`
- **Activation**: Tap search box → `searchMode = true`
- **Deactivation**: Tap X button or `clearSearch()`
- **Text ops**: `appendToSearch()`, `deleteFromSearch()` (character-level)

### Edit Mode (modal, per-entry)
- **State**: `ClipboardHistoryView.editingOriginalContent: String?` (non-null = active)
- **View**: `EditText` (`clipboard_entry_edit_field`) in `clipboard_history_entry.xml`
- **Activation**: Tap edit button → `edit_entry(pos)`
- **Deactivation**: Save or cancel → `cancelEdit()`
- **Text ops**: `insertEditText()`, `backspaceEditText()`, `pasteToEditText()`, etc.
- **Shift + arrow / Home / End**: the editor's key dispatch carries no meta state, so a shifted
  move goes through `IReceiver.extendClipboardEditSelection(keyCode)` (KeyEventHandler ~:202 →
  bridge → `KeyboardReceiver` → `ClipboardManager` → `ClipboardHistoryView.extendEditSelection`,
  which keeps the anchor). Before `62567fdcc` (2026-12-01) Shift + arrow only moved the caret there.
- **Home / End (maintainer D7, 2026-12-01)**: the VISUAL line's ends, with or without Shift
  (`ClipboardEditLineJump`, pure; `lineJumpTarget` in the view; the logical line only for a field
  with no layout). On a line that wraps inside a word End goes AFTER the last character (the
  platform stops before it), which is also the next line's first offset and where TextView
  draws the caret; the view holds "this caret is the line above's end" (`wrapEndSelection`)
  while the selection is unchanged and no new touch began, so End again stays, Home returns to
  that line's start and up / down leave from it. A tap or caret drag that ends at a wrapped
  line's end sets the same hold (`holdTouchedLineEnd`: finger on the line above the caret's
  Layout line); a handle's popup window does not. Sources of Home / End: the Shift key's nw / ne
  corners, Fn + left / right, both key events through `EDIT_MODE_DISPATCH_KEYS`.
- **Document Start / End**: `doc_home` / `doc_end` (the nav key's corners, Editing keys) and
  Ctrl + Home / End (key events) go through `IReceiver.jumpClipboardEditToEdge(toEnd, select)`
  → `ClipboardHistoryView.jumpEditToDocumentEdge`: the whole entry's start / end, Shift selects
  to it. Before D7 the Editing keys were swallowed in the editor and Ctrl + Home was a plain Home.
  Custom short-swipe / popover / palette COMMANDS `home`, `end`, the arrows, `backspace` … and
  legacy `CURSOR_*` are pressed as those layout keys (`CommandRouting.keyEventValue`, 2026-12-02),
  so they act on the editor exactly as the keys do; the executor sent them to the app before.
  Delete, Tab, Esc, the page keys and the IME action: see "Non-text keys behind an inline field".
  TODO: Ctrl + Left / Right move one character in the editor, not a word.
- **Lifecycle**: `onEditModeEntered` / `onEditModeExited` callbacks to lock UI

### Tag Mode (modal, pane-level)
- **State**: `ClipboardManager.tagMode: Boolean` (or `tagEditText != null`)
- **View**: Inline panel in `clipboard_pane.xml` (replaces entry list)
- **Activation**: Tap tags button → show tag panel
- **Deactivation**: Tap close → hide tag panel
- **Text ops**: `insertToTag()`, `backspaceFromTag()` (into tag name EditText)

## Common Gotchas

- **KeyEventReceiverBridge is the #1 cause of "input goes to app instead of panel"**. When adding new `IReceiver` methods, you must add delegation in THREE files: `IReceiver` (interface), `KeyEventReceiverBridge` (delegation), `KeyboardReceiver` (implementation). Missing the bridge = silent no-op with no crash or log. This has happened twice.
- **setText + setSelection, NEVER editable.replace() or append()**: `EditText.append()` and `Editable.replace()` don't reliably work when the IME owns the view. Always use `et.setText(newText); et.setSelection(newText.length)`.
- **inputType = TYPE_NULL**: Always set this on EditText within IME views. Without it, Android will try to show its own soft keyboard (which IS the current keyboard — infinite recursion). `setSelection()` and `selectionStart/End` operate on Editable spans and work correctly regardless of inputType.
- **Cursor clamping**: Always use `.coerceIn(0, editable.length)` when accessing `selectionStart`/`selectionEnd`. View recycling can leave stale cursor positions.
- **View recycling**: In `BaseAdapter.getView()`, use content-identity matching (not position) for tracking which entry is being edited. List positions shift when entries are added/deleted.
- **TextWatcher accumulation**: When using `EditText` in a recycled view, remove the old `TextWatcher` before adding a new one. Otherwise watchers accumulate on each `getView()` call. Use `view.getTag()`/`setTag()` to track the active TextWatcher per view instance. Remove it BEFORE the bind's `setText`: `TextView.setText` notifies every attached watcher even when the text is unchanged, so a watcher left on during a re-bind reacts to the re-bind as if the user typed (it hid the inline save error the re-bind was showing, `584860d70`, 2026-11-26).
- **PopupWindow in IME**: Must set `isFocusable = false` to prevent panel dismiss.
- **View.post() for detached views**: Use `Handler(Looper.getMainLooper()).post()` instead of `view.post()` — detached views silently drop runnables.

## ListView Scrap View Architecture (Critical for EditText in Adapters)

When a `BaseAdapter`'s `getView()` renders an `EditText` whose height can change (e.g., multiline after Enter), ListView calls `measureHeightOfChildren()` which invokes `getView()` with a **scrap view** — a detached, invisible view used only for measurement. This has severe consequences:

**The Problem**: If you cache a reference to the scrap view's EditText (e.g., `editingEditText = editField`), all subsequent key routing goes to an invisible detached view. The user presses keys but nothing appears to happen.

**Required Architecture** (implemented in `ClipboardHistoryView.getView()`):

1. **Scrap-safe reference caching**: Only cache `editingEditText = editField` when the reference is null (first render). Use `if (editingEditText == null) { editingEditText = editField }`.

2. **Dynamic recovery property** (`activeEditingEditText`): A computed property that validates the cached reference via `visibility == VISIBLE` AND `windowToken != null`, then falls back to scanning live child views. All text manipulation methods use this instead of the raw field. **CRITICAL**: Must check visibility, not just windowToken. When `loadDataAsync()` completes during edit mode, `notifyDataSetChanged()` can recycle the cached editField to a different position (GONE) while it retains a valid windowToken. Without the visibility check, setText goes to the invisible view.

3. **Setup OUTSIDE the guard**: Everything except the reference cache must run on every `getView()` call, because ListView may provide a different view instance for the same position:
   - remove the previous bind's TextWatcher (tag-based) BEFORE `setText` — see the gotcha above
   - read the caret to restore (`editingCursorPosition`) BEFORE `setText`: the field
     (`ClipboardEditField`) reports every selection change, `setText`'s reset to 0 included
   - `setSelection(cursorPos)` — `setText()` resets cursor to 0; must restore after every setText
   - the field's two listeners (`selectionListener`, `textMenuHandler`, below), set after `setSelection`
   - `setOnClickListener` — new button widgets need their handlers
   - add this bind's TextWatcher (it captures this row's save button and error line)
   A normal-mode bind removes the watcher and clears both listeners, so a recycled editor field
   never reports for the row being edited.

4. **Direct state sync**: Text manipulation methods must update `editingInProgressText` directly (not rely solely on TextWatcher), because the TextWatcher may be on a different view instance.

```
getView() call flow for editing row (order matters):
┌────────────────────────────────────────────────────────────┐
│ ALWAYS (every getView call):                               │
│  1. remove the previous bind's TextWatcher (tag-based)     │
│  2. cursorPos = editingCursorPosition ?: text.length       │
│  3. editField.setText(displayText)   ← no watcher attached │
│  4. editField.setSelection(cursorPos)                      │
│  5. selectionListener = { _, end → editingCursorPosition } │
│     textMenuHandler = { id → onEditFieldMenuItem(id) }     │
│  6. save / cancel / delete setOnClickListener(...)         │
│  7. add this bind's TextWatcher, tag it                    │
├────────────────────────────────────────────────────────────┤
│ GUARD (if editingEditText == null):                        │
│  • editingEditText = editField                             │
│  (prevents scrap view reference theft)                     │
└────────────────────────────────────────────────────────────┘
```

Why 1–2 come first (2026-11-26): with the old order (setText, then "remove old, add"), the previous
watcher saw the re-bind's setText as typing and cleared `editingErrorRes`, so every refused save
looked like a dead checkmark; and a caret read after setText would be setText's 0 (the field's
`selectionListener` reports it). The two listeners (`ClipboardEditField`):
- `selectionListener` — every caret / selection change (a tap, a handle drag, a long press, the
  keyboard's own setText / setSelection) becomes `editingCursorPosition`, so a re-bind keeps the
  caret where the user put it. Ignored outside an edit.
- `textMenuHandler` — the field's text toolbar (long press, double tap, the Paste bubble) offers
  Cut / Copy / Paste to the editor's own `cutFromEditText` / `copyFromEditText` /
  `pasteToEditText` first (the #156 private-entry confirmation, an undo step);
  everything else stays the platform's.
Tests: `ClipboardEditSaveErrorTest`, `ClipboardEditCaretTrackingTest`, `ClipboardEditCutFollowTest`
(mock; `ClipboardEditorRowFixture` gives a field whose setText resets the selection and notifies
every attached watcher, as the platform does).

## Testing

To verify a new input mode works:
1. Open the keyboard in a text field
2. Open the clipboard/emoji pane
3. Activate the new mode (tap the relevant UI element)
4. Type on the keyboard below
5. Verify text appears in the correct view (not in the target app's text field)
6. Verify backspace works
7. Deactivate the mode
8. Verify typing goes back to the target app

## Related Skills
- `content-pane-layout.md` — View hierarchy and pane switching
- `clipboard-panel-architecture.md` — Clipboard-specific tabs, filtering, pagination

## Explicit templates and suffixes (October 6 development)

TEMPLATE is an explicit ActionType/KeyValue kind; existing TEXT remains literal.
All key, short-swipe and popover routes use KeyEventHandler.execute_template/execute_suffix.
Both refuse the five inline panel/search/edit modes rather than targeting the app behind
them; templates additionally refuse passwords and unreadable selection state. Failure
returns false, shows existing IME feedback, and never falls back to typing the payload.
Accepted template edits clear prior swipe/context ownership without learning the payload.
Continuous segment commits carry EditorCommitGuard through InputCoordinator →
SuggestionHandler, verifying actual insertion before learning/undo ownership. Forced
separators use SuggestionHandler's bounded callback operation and preserve the same
learning handle; they do not re-record the word.

## Editing commands: one implementation (todo 12, 2026-10-12)

Every `KeyValue.Kind.Editing` command (copy, cut, paste, pasteAsPlainText, selectAll,
shareText, undo, redo, delete_word, forward_delete_word, delete_last_word, clear,
selection_cancel, doc_home/doc_end, autofill, textAssist, replaceText, copy_private,
clear_clipboard, append_possessive/append_apostrophe) runs ONLY in
`KeyEventHandler.handleEditingKey`:

```
Layout key ............................ Pointers → KeyEventHandler.key_up → handleEditingKey
Custom short swipe / popover / palette  Pointers.executeCustomShortSwipe
  COMMAND mapping (catalogue name, or     → Keyboard2View.onCustomShortSwipe
  legacy COPY/PASTE/PRIVATE_COPY/…)        → CommandRouting.editingValue(mapping)
                                           → _config.handler.key_up(editingKey) → handleEditingKey
```

So a mapping gets what the key gets: clipboard inline-edit routing (paste/cut/selectAll/clear
go to the edit field; other edits are swallowed — edit mode is modal), terminal paste from
the system clip, `recv.handle_non_text_input()` (typed-word end), copy/cut only with a
selection, and the text-action app chooser (`TextActionLauncher`; when the chooser cannot start,
Replace text falls back to the `android.R.id.replaceText` context-menu id and Text assist shows
"Action unavailable" — `e940262c`, because `android.R.id.textAssist` is handled by no editor).
Key-event COMMANDS (every catalogue command whose key is `Kind.Keyevent`: `home`, `end`, arrows,
page keys, `backspace`, `delete`, `enter`, `tab`, `esc`, F-keys, media/volume/app keys), the legacy
`CURSOR_LEFT` … `CURSOR_END` spellings and raw KEY_EVENT mappings take the same route
(`CommandRouting.keyEventValue` → `key_up(keyeventKey)`, 2026-12-02): the executor's own
`InputConnection.sendKeyEvent` copies sent a custom Home swipe to the app behind the open clipboard
entry editor, and skipped Backspace's swipe/autocorrect undo. `EditingCommandParityTest` compares
both surfaces for each of them too.
`CustomShortSwipeExecutor` returns false for any editing or key-event name and keeps no copy;
`Keyboard2View.executeEditingCommand` no longer exists. Suffix commands keep their own
branch in `onCustomShortSwipe` only so the haptic fires on success; templates likewise.
`EditingCommandParityTest` (mock) runs every Editing value through both entry points under
{selection, none} × {inline edit open, closed} × {app, terminal} and requires identical
editor/receiver effects — add any new Editing value there (it fails on an uncovered one).

## Editor-menu text actions (2026-10-13)

`textAssist`/`replaceText` (Editing.ASSIST/REPLACE) keep the `TextActionLauncher` app
chooser. `replaceTextMenu` (Editing.REPLACE_MENU, "Replacement Suggestions (Editor)") sends
the bare `android.R.id.replaceText` context-menu action — the pre-7d1a3271 layout-key
behaviour — with no chooser and no selection precondition; stock EditText shows its
SuggestionSpan popup for the word at the cursor. Since `d1acb09b` it first reads the text around the selection
start WITH styles: no SuggestionSpan (with suggestions, or misspelled/grammar) touching it →
"Action unavailable" and nothing sent — the popup could not open in any editor (Compose and
Chrome never return spans); the connection's own answer is IPC success and proves nothing. Text label "rplc" (single-font rule).

**Removed command `textAssistMenu` (2026-10-17).** `android.R.id.textAssist` is handled by no
editor (EditText's `onTextContextMenuItem` has no case; Chrome, Compose neither), so it was a
silent no-op. It is out of `CommandRegistry` (palette, search) but `Editing.ASSIST_MENU` and
the KeyValue name `textAssistMenu` stay: saved mappings, backups and custom layouts still
resolve, and `handleEditingKey` refuses it FIRST (before inline routing and
`handle_non_text_input`) with `R.string.text_assist_menu_removed`; KeyLabels reads the same
string. Pinned by `EditingCommandParityTest.removedTextAssistMenuRefusesVisiblyAndSendsNothing`.
Convention for future removals: keep the enum value and name, refuse visibly, drop the
catalogue entry and its strings.

## Blind fields: terminal-style input (2026-10-13)

`TerminalUtils.editorKind(editorInfo, customPackages)` is the ONE detector: user list and
built-in terminals → TERMINAL; RustDesk `com.carriez.flutter_hbb` and any
`inputType == TYPE_NULL` editor → REMOTE; else TEXT. `isTerminalApp` (= not TEXT) gates every
no-rewrite branch. In `KeyEventHandler`, delete text before the cursor ONLY through
`deleteBeforeCursor(conn, n)` (KEYCODE_DEL × n in terminal-style editors) — RustDesk forwards
a length-only diff, so `deleteSurroundingText(n)` reaches the remote as ONE Backspace. Paste
and pasteAsPlainText commit the system clip there; `clear` and suffix commands are refused;
cursor sync and the #78 editor scan never read the field (RustDesk's hidden field reads
1024 '1' placeholders). REMOTE delete-last-word is Ctrl+Backspace, TERMINAL is Ctrl+W.
A new editor-writing feature must ask `isTerminalApp` before any in-place rewrite;
`BlindFieldPolicyTest` models RustDesk and asserts what the remote receives.

**No learning there (maintainer decision 2026-11-28).** TERMINAL and REMOTE fields learn
nothing. `onInputFieldStarted` stores the field's `editorKind`; the handler's `fieldAllowsLearning`
(`LearningGate.fieldAllowsLearning`: incognito bit AND kind TEXT) is what every learn WRITE
passes: `addWordToContext`, adaptation `recordSelection`, `swipeCorrectionsAllowed`, swipe-ML
capture (incl. `SuggestionBridge` via `allowsPersonalizedLearning()`), and the receipt
replace/rollback calls. READS (next-word tiers, rescoring, `isInDictionary`) keep
`fieldAllowsPersonalizedLearning` alone so prediction is unchanged. A new learn path must take
`fieldAllowsLearning`; `LearningWiringDriftTest` lists the write sites.

## Terminal and blind fields: suggestion taps append, never delete (2026-10-15/17)

`TerminalSuggestionPolicy` (pure) filters the bar for `TERMINAL`/`REMOTE` editors: only words
that EXTEND the tracked word (case-insensitive prefix) are offered, shown with the user's own
letters (`HEl` → `HEllo`); a tap commits the remainder only (`hel` + `hello` → `lo `). A
correction, a contraction (`dont` → `don't`) or a chip left over from a changed word is refused
and nothing is sent; with no extension the bar is cleared. The exact-add `+word` chip and the
space-time "Add to dictionary?" prompt are NOT offered there (`fd3eec40`): Termux applies its
toolbar CTRL inside `commitText`, so the tracked word can be stale (`foocbar`) and nothing the
IME can read bounds what is on the line. Why any deletion is unsafe: `docs/specs/
termux_integration.md` "Why taps may not delete" (Termux source table + the D2/D4 device
evidence). Pinned by `TerminalSuggestionPolicyTest` and `TerminalTypedWordTrackingTest`.
Ordinary editors are unchanged.

## Shortcuts and paste inside inline fields (2026-10-13)

A Ctrl/Alt/Meta letter is a key EVENT (KeyModifier.applyCtrl), so `sendText`'s routing chain
never sees it. `key_up`'s Keyevent branch sends it to `handleInlineShortcut` while any inline
field is active (`!canUseEditorActions()`): in the clipboard entry editor Ctrl+V/X/C/A paste,
cut, copy and select all there, Ctrl+Z undoes, Ctrl+Shift+Z and Ctrl+Y redo; in
search/tag/emoji/GIF fields Ctrl+V pastes the clip into the field; any other shortcut is
swallowed. `handleEditingKey` routes the editing keys the same way (UNDO/REDO/COPY included in
the editor) and, for the other fields, PASTE/PASTE_PLAIN via `sendText`, dropping every other
command, never touching the app behind the panel. Pinned by `InlineFieldShortcutTest` (Saga:
Ctrl+V leaked to the app; Pixel 2026-10-14: Ctrl+Z did nothing in the editor).

## Non-text keys behind an inline field (pre-tag audit 2026-12-02)

Before: only Backspace, the editor's `EDIT_MODE_DISPATCH_KEYS` and Ctrl/Alt chords stayed inline;
every other key event and the IME action (`Event.ACTION` → `KeyboardReceiver` →
`performEditorAction` + `onEditorSubmit`) reached the app behind the panel (Chrome's URL bar
navigated; Forward Delete, the default layout's Backspace `ne` corner, deleted a character of its
text; arrows and the space-bar slider moved its caret). Now `KeyEventHandler.key_up` asks the
pure `InlineFieldKeyPolicy` after the existing inline branches (`handleInlineFieldAction`):

| Key | Clipboard entry editor (multi-line, caret) | Search / tag / emoji / GIF (one line, append-only, no submit) |
|---|---|---|
| IME action (Go/Search/Send/Next/Done) | line break (`dispatchKeyToClipboardEdit(ENTER)`, like its Enter) | swallowed |
| Enter | line break (unchanged, dispatch keys) | swallowed |
| Forward Delete | selection, else the next code point (`ClipboardEditCaret.stepForward`) via `replaceInInlineField` = one undo step; nothing at the end | swallowed |
| Tab (Shift+Tab too) | inserts `\t`, as a multi-line EditText does with a hardware Tab | swallowed |
| Arrows, Home/End | editor (unchanged) | swallowed |
| Cursor / selection sliders | editor (unchanged; selection sliders swallowed) | swallowed (`handleSlider`) |
| Esc, Page Up/Down, Insert, Menu, Scroll Lock, F-keys, zoom, search, any other | swallowed | swallowed |
| Media, volume, brightness, calculator/calendar/contacts/explorer/notification | still sent (system keys, not the field's) | still sent |

The action never runs `onEditorWordBoundary` / `handle_non_text_input` / `onEditorSubmit` while
inline. A custom-swipe `action` mapping is pressed through `key_up` (`Keyboard2View`), no longer
`service.triggerKeyboardEvent`. Multi-character TEXT macros and TIMESTAMP short swipes go to the
open inline field literally (`IKeyEventHandler.insert_inline_text` → `sendText`;
`CustomShortSwipeExecutor.formatTimestamp`); with no inline field the executor's literal app
commit is unchanged. Tests: `InlineFieldShortcutTest` (one row per key and field, incl. system
keys passing and the no-field control), `Keyboard2ViewCustomSwipeDispatchTest`
(`multiCharacterMacroGoesToTheOpenInlineFieldNotTheApp`, `timestampGoesToTheOpenClipboardEditorNotTheApp`,
`actionMappingNeverSubmitsTheAppBehindAnInlineField`).

**Inline editor undo is OUR history, not the platform's.** Every edit routed into the editor
is `setText()` + `setSelection()` (IME-owned views), and `TextView.setText` calls
`Editor.forgetUndoRedo()` for an editable buffer — so `onTextContextMenuItem(android.R.id.undo)`
would always find an empty stack. `ClipboardHistoryView` records each edit in
`InlineEditHistory` (pure, bounded; cleared on session start/exit). Any NEW mutation path in
the editor must record a before/after snapshot or undo will skip it. Undo/redo/copy reach the
view through IReceiver → `KeyEventReceiverBridge` → `KeyboardReceiver` → `ClipboardManager`.

**App-facing undo/redo are Ctrl+Z / Ctrl+Shift+Z key events (2026-10-15)**, not
`performContextMenuAction(undo/redo)`: only a stock EditText honours those ids; Chrome/WebView
and Compose return false, while all three map the shortcuts
(`docs/research/2026-10-15-ime-editor-actions.md`). Never send both — an EditText would undo
twice. In a terminal-style field (`isTerminalStyleEditor()`) they show "Action unavailable":
Ctrl+Z there is SIGTSTP. Pinned by `EditingCommandParityTest`.

## Editor commands: case, share, process text, word/line (2026-10-17)

From docs/research/2026-10-15-ime-editor-actions.md §4.2, all in `handleEditingKey`:

- **case_cycle** (Editing.CASE_CYCLE): selection, else the word touching the caret, else the
  word before spaces/tabs (`hello |`). `CaseCycle` (pure, keyboard-language locale) gives
  lower → Title → UPPER → lower; mixed → lower; uncased → "could not change". Verified write:
  `EditorTextWindowReader` window → finishComposingText → identical re-read → select target →
  `EditorReadback` must read exactly the original → commit → `matchesReplacement` → re-select
  the result (UTF-16 length may change: ß → SS). Refused with feedback in terminal-style
  editors, without readback, and behind ANY inline field.
- **word_left/right, select_word_left/right, select_word, select_line**: `EditorTextNavigation`
  (pure; word = letters/digits/marks + inner apostrophe + a Persian half-space between
  Arabic-script letters, by code point) over a readback window
  (256 chars; 4096 for lines). A word/line touching a cut window edge is refused, never guessed.
  No readback window, `moveCursorForceFallback`, or a refused `setSelection` → Ctrl(+Shift)+DPAD
  key events for moves/extends, and select_word/select_line as the editor's OWN keys
  (`EditorTextNavigation.keyPlan`, decided from text read around the cursor, no offsets):
  word = [Left to collapse a selection] [Ctrl+Left unless already at a word start] then one
  Ctrl+Shift+Right per covered word (Blink on Android ends a word move right at the word END);
  line = Home, Shift+End — the VISUAL line in Blink/EditText (readback path: logical line); a
  selection holding `\n` is refused in key mode. All reads/decisions precede the first key, so a
  refusal sends nothing. terminal-style → moves as Ctrl+arrow keys only, every selection command
  refused, no events.
  **`moveCursorForceFallback` is TRUE in every Chrome/WebView text field**: its password test
  `(inputType & TYPE_MASK_VARIATION & TYPE_TEXT_VARIATION_PASSWORD) != 0` matches any variation
  with bit 0x80, and Chromium's ImeUtils.computeEditorInfo gives text inputs / textareas
  WEB_EDIT_TEXT (0xa0; also WEB_EMAIL 0xd0, FILTER 0xb0, PHONETIC 0xc0). So Chrome never gets
  `setSelection` from the cursor slider or these commands; case_cycle does not consult the flag
  and works there by readback (Pixel 2026-10-17). Before that fix select_word/select_line had
  no key route and answered "Action unavailable" in Chrome. Inline
  clipboard editor: `navigateClipboardEdit` (IReceiver → bridge → KeyboardReceiver →
  ClipboardManager → ClipboardHistoryView), same rules over the whole text. Legacy
  WORD_LEFT/WORD_RIGHT mappings now route here (CommandRouting).
- **shareText**: IME-built ACTION_SEND chooser (`TextActionLauncher.share`) from
  `getSelectedText`; selection required; never the `android.R.id.shareText` id (EditText-only),
  so nothing shares twice. Refused in terminal-style editors; swallowed in inline fields
  (private entries must not leave through share).
- **textAssist / replaceText**: one implementation, two names/chooser titles. The selection's
  `EditorReadback` + field identity is registered in `ProcessTextReturn`; `ProcessTextActivity`
  (transparent, not exported, own task, never noHistory) starts the chooser FOR A RESULT (the
  system chooser forwards it: FLAG_ACTIVITY_FORWARD_RESULT). The service delivers on the next
  `onStartInput` (not our own package) or 3 s after the result:
  `KeyEventHandler.deliverProcessTextResult` inserts only into the same package/field/inputType
  with the identical receipt, after finishing composition, and verifies the replacement;
  otherwise the result goes to the clipboard with feedback. Only the latest request counts.
  The trampoline is started with NEW_TASK | CLEAR_TASK (`TRAMPOLINE_LAUNCH_FLAGS`): with
  NEW_TASK alone a chooser left open by Home kept the task and, on API 34's IntentResolver, the
  next press only brought that stale chooser back — the new request was never answered.
  End-to-end proof: `ProcessTextResultInstrumentedTest` (androidTest; editor and processor are
  Java activities in the TEST APK's own process — kotlin-stdlib and app classes are absent
  there — so CleverKeys sees a foreign app and the onStartInput delivery path runs; the
  chooser is tapped with UiAutomator; SystemUI's clipboard overlay is switched off via
  `device_config ... clipboard_overlay_enabled` because it covers the chooser's first target).
- **SuggestionSpan on commit**: swipe auto-insert passes the bar words, a tap replacing a swipe
  word passes that word + the bar, typed autocorrect passes the typed word;
  `SuggestionSpanPolicy` (≤5 alternatives, ≤48 chars, text fields allowing suggestions only)
  and `SuggestionSpanCommit` (flags 0, LatinIME pattern). Never in password, terminal-style or
  blind fields. The commit guard compares characters, so spans do not affect readback.
- `textAssistMenu` removed 2026-10-17 (see "Editor-menu text actions").

## Swipe typing into inline fields (2026-10-20)

Maintainer report: swipes with the clipboard entry editor open landed in the app behind the
panel. Tap typing goes through `sendText`'s chain, but a swiped word is committed by
`SuggestionHandler` — the ONE swipe pipeline — so the inline check lives there:

```
swipe end → InputCoordinator → SuggestionHandler.handleSwipePredictionResults
    inlineTargetProvider() (= KeyEventHandler.activeInlineTarget, wired in KeyboardComponentGraph)
      non-null → handleInlineSwipeResults: bar shows the slate, top word →
                 InlineSwipeSession.insert(target) → IReceiver.replaceInInlineField
                 → KeyEventReceiverBridge → KeyboardReceiver → ClipboardManager /
                   ClipboardHistoryView.replaceEditRange / EmojiSearchManager / GIF input
      null     → the app path, unchanged
bar tap  → SuggestionBridge → onSuggestionSelected(isManualSelection) → same provider check →
           commitInlineSuggestionTap: replaces the owned word, else inserts a new one
backspace → key_up: inline field active && LearningHooks.undoInlineSwipe() → removes the
           whole insertion (spaces included, a replaced selection restored); else the field's
           ordinary backspace
```

- `activeInlineField()` uses the SAME priority as `sendText` (tag > edit > search > emoji > GIF).
  New IReceiver methods `inlineFieldState(field)` / `replaceInInlineField(field, start, end, text)`
  are delegated by the bridge (`KeyEventReceiverBridgeDelegationTest` ratchet + a behavioural
  check in `InlineSwipeRoutingTest`).
- **Spacing** (`InlineWordPlanner`, pure): read from the FIELD's text, never the app's. Leading
  space unless at the start or after whitespace; trailing space only when the next character
  is a letter/digit (a swipe into the middle of text); no trailing auto-space at the end (the
  inline fields have no smart-punctuation swallow, and a query keeps no stray space). A
  selection is replaced.
- **Tap after a swipe** (2026-10-28): with no trailing auto-space, the space is owed to the next
  tap. `sendText` asks `LearningHooks.inlineSpaceBeforeTap` before every inline route →
  `InlineSwipeSession.spaceBeforeTap`: " " when ownership is valid, the insertion ended with the
  word (no trail), the typed text starts with a letter/digit and `auto_space_after_suggestion`
  is on; else "" (punctuation attaches: `word.`).
- **Word deletion** (2026-10-28): `delete_last_word` (Backspace NW flick), `delete_word`
  (extra key, palette, custom mapping; the backspace round-trip gesture that also produced it is
  gone with the curved gestures, nothing sets `Modifier.GESTURE`) and `forward_delete_word` in `handleEditingKey`, plus
  Ctrl+Backspace / Ctrl+Delete in `key_up` (checked BEFORE the inline backspace branches; they
  arrive as KEYCODE_DEL/FORWARD_DEL with Ctrl meta), go to `KeyEventHandler.deleteInlineWord` →
  `InlineWordDelete` (pure; `EditorTextNavigation` word boundaries, a selection is deleted as
  is) → `InlineTextTarget.replace(range, "")` — one `InlineEditHistory` step in the editor;
  append-only fields delete backward only. They used to be swallowed (`else -> {}`).
- **Word deletion in a URL** (2026-11-22, maintainer: "delete exactly one key/value pair (&
  as delimiter) when used on a URL", then "any text strings containing &key=value instead of
  requiring https or www", as a default-on setting `delete_word_url_pairs`, Input Behavior):
  a backward word delete whose caret is in a link or in any run holding `?key=` / `&key=`
  removes ONE `key=value` pair (`UrlQueryDelete`, pure; without a `?` the run's first segment is
  a pair only if it holds `=`, so `example.com/path&x=1` keeps its path). Callers check the
  setting (`Config.delete_word_url_pairs`; `InlineWordDelete(..., keyValuePairs)`). App side: `delete_word` tries
  `EditorUrlQueryDelete.apply` before Ctrl+Backspace (never in a terminal-style editor);
  `delete_last_word` tries it at the top of `handleDeleteLastWord`'s generic fallback (after the
  terminal branches and the swipe-undo of an auto-inserted word); inline fields through
  `InlineWordDelete.range`. A link = a non-space run holding `scheme://` or `www.`; query from
  the first `?` to the first `#`. The pair holding the caret goes (text after the caret too),
  or the one before it when the caret is right after a `&`; a pair with a later pair goes with
  the `&` after it, the last pair with the `&`/`?` before it, so the link stays valid. A caret in
  the fragment removes the fragment. Trailing `.,;:!` quotes and unbalanced `)]}>` are not the
  link's. The app edit is read (`EditorTextWindowReader`, reach 4096), composition finished,
  re-read unchanged, then ONE `deleteSurroundingText`; anything else (no link, a cut read, a
  refused finish) falls back to the old word delete. Before this, Ctrl+Backspace removed
  `email`, `=`, `utm_medium` … and `delete_last_word` a 50-character slice of the link.
  Pinned by `UrlQueryDeleteTest` (pure), `UrlQueryDeleteRoutingTest` (mock),
  `InlineSwipeSessionTest`.
- **Ownership** (`InlineSwipeSession`, pure): valid only while field, session (editor:
  `editingSession`, bumped per `edit_entry`; others: the view's identity), whole text and
  collapsed caret are exactly what the swipe/tap left. Any typed char, backspace, caret move,
  paste or undo voids it — the next tap then inserts instead of rewriting.
- **Undo history**: `replaceEditRange` records each swipe insert, bar replacement and
  backspace undo as its own `InlineEditHistory` step (`EditKind.OTHER`).
- **Learning: none.** Tap typing in inline fields returns from `sendText` before
  `handle_text_typed`, so it is never learned; swipes match. The inline branch skips app
  autocap (only the shift latch at swipe start cases the word), rescoring, possessives, final
  autocorrect, next-word appends, ML capture (`SuggestionBridge` also skips capture while an
  inline field is active), swipe-correction records and every learn funnel, and clears
  `wasLastInputSwipe`.
- **The app's InputConnection is never touched** while an inline field is active (no reads,
  composing, commits or deletes) — pinned by `InlineSwipeRoutingTest.assertAppUntouched`.
- Continuous (multi-word) swipe already refuses to start while an inline field is active
  (`Keyboard2View` checks `canUseEditorActions()`), so it never reaches these fields.
- Limitations: special bar chips (add to dictionary, `+word`, swipe-preference offers) are
  refused while an inline field owns typing — they act on the APP's typed word. Append-only
  fields (tag, clipboard/emoji/GIF search) always append at their end, like their tap typing.
  The field is resolved when the decode RESULT arrives: a swipe whose result lands after the
  editor closed goes to the app.
- **The slate an inline swipe leaves on the bar** (Saga r32, 2026-11-29): swipe `charlie` into
  the clipboard search, close the pane, and the main bar kept `charlie | charlotte | charles`; a
  tap typed it into the app. `SuggestionHandler` records the bar's `contentGeneration()` after
  the inline slate; `KeyboardReceiver.closeCurrentPaneRoutingState` (every pane close, the hide's
  reset and pane-to-pane switches) calls `CleverKeysService.onInlineFieldsClosed` →
  `SuggestionHandler.onInlineFieldsClosed`, which clears the bar while it is still at that
  generation and no inline field owns typing. A bar tap that finds the slate with its field gone
  (a close path that did not report it) is refused and clears the bar. Content the bar showed
  since (the app's own) is left alone. Pinned by `InlineSwipeRoutingTest` (4) and
  `KeyboardReceiverPaneHostTest.everyPaneCloseTellsTheServiceItsInlineFieldsWentAway`.

## Word characters: the Persian half-space (2026-10-23)

U+200C is a word character ONLY between two Arabic-script letters (`WordChars`, pure; marks
skipped), plus the cursor edge (half-space just typed after an Arabic letter, nothing or a
non-letter/Arabic letter after the cursor). Every word scanner ORs that clause into its own
base rule — never add a scanner with a private ZWNJ rule; call `WordChars`. Typing U+200C
after an Arabic letter APPENDS to the composing word (no W7 stem reset); after anything else
it ends the word as before. The composing-word tracker used to keep U+200C in every script —
it now matches the other scanners. Call-site list and rationale:
`docs/specs/dictionary-and-language-system.md` "Persian half-space and Arabic-script lookup
fold"; tests `WordCharsTest`, `PersianHalfSpaceBoundaryTest` (pure), `PersianHalfSpaceTypingTest`
(mock).

## Voice input: dictation routing (2026-10-29)

`voice_input` (KeyValue.Event.VOICE_INPUT → KeyboardReceiver → `CleverKeysService.onVoiceInputKey`
→ `stt.VoiceInputController`) classifies the field ONCE at start through `VoiceInputBridge.fieldKind`,
with the keyboard's own rules: active inline field (`KeyEventHandler.activeInlineTarget`) → INLINE
(final words via `InlineTextTarget.replace`, the app untouched); `SuggestionBar.isPasswordField` →
PASSWORD (refused); `TerminalUtils.isTerminalApp` → BLIND (commitText of confirmed words only — no
composing span, no read); else TEXT (composing tail + `commitText` of stable words). The pure
`stt.VoiceTextPlanner` decides the ops (spacing/case from the text before the caret, read once;
cancel = ClearComposing only). `onStartInputView`/`onFinishInputView`/`onWindowHidden` cancel.
Dictation does not learn (it never enters `sendText`). Spec: `docs/specs/voice-input.md`.

<!-- moved verbatim from CLAUDE.md on 2026-11-14 -->
## Bar prompts must not outlive a caret the user moved (2026-11-29)

`specialPromptActive` (autocorrect undo, add-to-dictionary, prefer-when-swiping) blocks every
prediction post. Since WP9 step 5 (`63ebf231`) cursor sync shares that pipeline, so from the first
autocorrection until the next typed letter a tap back into an earlier word showed nothing (2.0.0
report). `SuggestionHandler.handleCursorSyncPrediction` now ends the prompt when the synced word is
not the prompt's own word at the caret end; a sync ON that word (an editor read racing the
keyboard's own commit, R-7) keeps it. Any new bar prompt that sets the flag must name its word in
`syncedWordIsThePromptsWord`. `CursorSyncManualMoveTest` drives the service's selection route.

## Inline fields and auto-capitalisation (2026-11-30, r37)

Auto-capitalisation (`Autocapitalisation`, fed by `KeyEventHandler.started` / `onKeyboardReset`)
reads the APP's caret (`InputConnection.getCursorCapsMode`). While an inline field owns typing
(`isInlineFieldActive`: clipboard search/edit/tag, emoji/GIF search) its Shift is never latched,
and one already latched is dropped (`AutocapitalisationCallback`, `onInlineFieldOpened`). Normally a
pane key press spends it; the trap is a pane that comes back WITHOUT a key press (rotation reopen
with the search restored, a tap on the search box, an edit resumed when its tab's rows load):
`clip` + `x` typed `clipX`. No inline field computes caps from its own text (none ever did).

## Multi-step IME edits and selection callbacks (2026-11-09)

A delete followed by a commit makes the editor report a selection callback for EACH step, after
the code has already stamped its post-commit state. A stamp invalidated "on any other cursor
position" must own the intermediate position too (`markAutoSpacePending(stamp, transit)`); the
ellipsis chain broke on Chrome while mock tests (no callbacks) passed. Mock such paths with the
real tracker and queued callbacks. Clear a ranking change on a WHOLE human corpus: 400 of 2,291
azerty traces showed 0 regressions where all of them showed 6.

## From CLAUDE.md (moved 2026-12-02)

## Blind fields and EditorInfo fixtures (2026-10-13)

`TerminalUtils.editorKind` treats RustDesk and ANY `inputType == TYPE_NULL` editor as a blind
REMOTE field (terminal-style input). An objenesis/relaxed-mock `EditorInfo` has inputType 0,
so test fixtures modelling an ordinary editor must set `TYPE_CLASS_TEXT` (11 mock tests broke).

## Explicit editor edits and composition

`InputConnection.commitText` replaces an active composing span even when a different
selection was verified. Finish composition, require acknowledgement, and revalidate
exact editor/session readback before explicit template or suffix writes (2026-10-06).

## Owned editor selection callbacks

A suffix/separator callback accepted by SuggestionHandler's exact bounded ledger must
also bypass manual-caret consumers in the service. Otherwise cursor sync clears the
new auto-space stamp and continuous tracking cancels the phrase (2026-10-06).

## IME-side InputConnection results (2026-10-21)

Mutating calls (`performContextMenuAction`, `performEditorAction`, `commitText`, …) on the IME's
connection return the IPC's success (AOSP `IRemoteInputConnectionInvoker`), never the editor's
answer. A mock IC that returns false models nothing real; feedback built on it never fired.

## Modifier key events and Flutter apps (2026-11-23)

A modifier's own UP key event must carry the meta state AFTER release (a hardware keyboard's does).
Ours carried the modifier's bit, and Flutter (RustDesk) keeps its modifier state in step with each
event's meta state: it pressed Right-Ctrl/Shift itself and held it for all later input. Flutter's own
virtual-keyboard exception (#185292) only landed 2026-04-29. Modifier events go through
`KeyEventHandler.postKeyEvent`, not `sendKeyevent`, so auto-capitalisation does not read them as typing.
`Pointers.getModifiers` skips a pressed, still-latchable modifier (v1.2.2: a finger resting on Shift
must not capitalise the drawn keys), so a chord only works because `joinHeldModifiersToChord` strips
LATCHABLE from held modifiers at the NEXT key's down; `clearLatched` did it only at that key's up,
which missed the first key. A modifier double tap is timed (`DOUBLE_TAP_LOCK_MS`, from the first
release to the second PRESS); accessibility clicks enter with pointer id −2
(`Pointers.ACCESSIBILITY_POINTER_ID`) and, like TalkBack, lock on any second activation.

**Modifiers behind an inline field (ime F7, 2026-12-03).** A modifier pressed while an inline
field owns typing is the field's: `sendMetaKey` keeps its DOWN in the keyboard (`metaState` still
gets the bit, so the field's own chords and Shift+arrow selection work) and the app behind the
panel sees nothing (r49: Chrome logged a `Shift` keydown for a capital typed into the clipboard
search). `appMetaState` holds the bits of the modifiers whose DOWN the APP received. Rules, each
pinned in `ModifierKeyEventMetaStateTest`:
- the app gets a modifier's UP exactly when it got that modifier's DOWN, whoever owns typing at
  release (pressed in the app, released after the field opened: UP is sent; pressed in the field,
  released after it closed: nothing). Never "swallow every modifier event while inline": that
  strands a held modifier in the app, the 2026-11-23 bug again;
- every modifier event sent to the app carries `appMetaState`, never `metaState` (an UP that names
  a Shift pressed in the field makes Flutter press Shift itself);
- a modifier still held or locked when the field closes goes DOWN to the app before the next key
  (`showAppTheHeldModifiers`, run by `updateMetaState` at each modifier change and key);
- a system or media key sent from behind the field carries `appMetaState`.

## Compose/navigation tap lifecycle (GH #188, 2026-10-05)

- **Compose/navigation tap lifecycle (GH #188, 2026-10-05):** the bottom-row Compose key also has arrow subkeys. A deferred tap must fall through to shared latch handling after key-down; early key-up plus clearLatched cancels its prefix immediately. State-machine-only tests miss this; pin the pointer release path.
