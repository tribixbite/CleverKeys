---
name: ime-key-routing
description: "Use when adding an inline input field inside the CleverKeys keyboard UI (search boxes, edit fields, tag inputs), or before touching editor commands, blind/terminal fields, bar prompts, Backspace undo or modifier key events."
---

# IME Key Routing Skill

Use this skill when adding an inline input mode to the keyboard (search boxes, edit fields, tag
inputs, any view inside the IME's own UI that receives typed text), and before touching editor
commands, blind/terminal fields, bar prompts, Backspace undo or modifier key events.

Dated device narratives that used to sit here are in
`docs/history/skills-archive-2026-12-03.md` § ime-key-routing.

## The Core Problem

Android IMEs **cannot type into their own views**. When the user taps a key,
`KeyEventHandler.sendText()` sends the text to the **target app's InputConnection**. No standard
Android API redirects it to an EditText or TextView inside the keyboard's own UI.

**Solution**: intercept key events in `KeyEventHandler.sendText()` and route them to the correct
internal view based on the current mode.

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
`KeyValue.Kind.Keyevent` branch). It is NOT in `key_down()`, which only handles autocap stop and
sliders.

## File Responsibilities

| Layer | File | Role |
|-------|------|------|
| **Router** | `KeyEventHandler.kt` | Checks mode flags, calls the insert/backspace methods |
| **Interface** | `KeyEventHandler.IReceiver` | Mode checks + text methods, default no-ops |
| **Delegation bridge** | `wiring/KeyEventReceiverBridge.kt` | Proxies `IReceiver` calls to `KeyboardReceiver`. **KeyEventHandler's `recv` is THIS, not KeyboardReceiver** |
| **Receiver** | `KeyboardReceiver.kt` | Full `IReceiver` implementation, delegates to managers |
| **Manager** | `clipboard/ClipboardManager.kt` | Owns clipboard mode state, delegates to views |
| **View** | `clipboard/ClipboardHistoryView.kt` | Owns the EditText/TextView and performs text manipulation |

> **CRITICAL**: `KeyEventHandler.recv` → `KeyEventReceiverBridge` → `KeyboardReceiver` → Manager.
> A new `IReceiver` method needs THREE files: the interface, the bridge delegation and the
> `KeyboardReceiver` implementation. Without the bridge, calls fall through to the `IReceiver`
> defaults (false/no-op): no crash, no log, input goes to the app instead of the panel. It has
> happened twice (emoji search #41 v7, tag mode). `KeyEventReceiverBridgeDelegationTest` is the
> ratchet.

## How to Add a New Input Mode

### Step 1: Define IReceiver methods (KeyEventHandler.kt)

```kotlin
interface IReceiver {
    fun isMyCustomMode(): Boolean = false
    fun insertToMyCustomMode(text: String) {}
    fun backspaceMyCustomMode() {}
}
```

Defaults return false/no-op so existing implementors do not break.

### Step 2: Add routing in sendText() and key_up() (KeyEventHandler.kt)

In `sendText()`, add the check at the correct priority position:

```kotlin
if (recv.isMyCustomMode()) {
    recv.insertToMyCustomMode(text.toString())
    return
}
```

In `key_up()` (the `Kind.Keyevent` branch), add `KEYCODE_DEL` handling in the same chain:

```kotlin
if (key.getKeyevent() == KeyEvent.KEYCODE_DEL && recv.isMyCustomMode()) {
    recv.backspaceMyCustomMode()
}
```

### Step 3: Add delegation in KeyEventReceiverBridge.kt

Mandatory (see File Responsibilities). One override per new method:

```kotlin
override fun isMyCustomMode(): Boolean = receiver?.isMyCustomMode() ?: false
override fun insertToMyCustomMode(text: String) { receiver?.insertToMyCustomMode(text) }
override fun backspaceMyCustomMode() { receiver?.backspaceMyCustomMode() }
```

### Step 4: Implement in KeyboardReceiver.kt

Each override delegates to the manager (`clipboardManager.isInMyCustomMode()` …).

### Step 5: Add manager methods (ClipboardManager.kt)

```kotlin
private var myCustomMode = false
private var myCustomEditText: EditText? = null  // or TextView

fun isInMyCustomMode(): Boolean = myCustomMode

fun insertToMyCustom(text: String) {
    val et = myCustomEditText ?: return
    val newText = (et.text?.toString() ?: "") + text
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

ALWAYS `setText` + `setSelection`, never `Editable.replace()` or `EditText.append()`: they do not
work reliably when the IME owns the view (the GIF and emoji search inputs use the same pattern).

### Step 6: EditText/TextView setup

Set `inputType = InputType.TYPE_NULL` on any EditText within the IME. Without it Android tries to
show its own soft keyboard, which IS the current keyboard. `setSelection()` and
`selectionStart/End` work regardless of inputType. For a `TextView` (the search bar) set `text`
directly.

## Priority Rules

1. **Tag mode > Edit mode > Search mode.** Tag and edit are modal (one entry at a time); search
   is ambient (filters while browsing).
2. **Clipboard modes > Emoji/GIF modes.** The panes are mutually exclusive; the order is a safety
   net.
3. **Mutual exclusion**: entering edit mode clears search mode; tag mode blocks edit mode.
4. **Guard clicks**: click handlers in `getView()` check `if (!isEditing())`.

## The Inline View Pattern (NOT AlertDialog)

**NEVER use AlertDialog for input within the IME.** It creates a separate window
(`TYPE_APPLICATION_ATTACHED_DIALOG`) that flickers and teleports (its positioning fights the IME
window), cannot reliably receive key events from the keyboard below, and covers the keyboard.

Use inline views in the pane's own view hierarchy; the routing chain then works unchanged and
the keyboard stays visible:
- **Search bar**: `TextView` in `clipboard_pane.xml`, always visible in the header row
- **Edit field**: `EditText` in `clipboard_history_entry.xml`, shown per entry when editing
- **Tag panel**: `LinearLayout` in `clipboard_pane.xml`, replaces the entry list when active

## Existing Modes Reference

Pane-side state, lifecycle and UI of these modes: `../clipboard-panel-architecture/SKILL.md` § Modal Modes.

### Search Mode (ambient)
- **State**: `ClipboardManager.searchMode: Boolean`
- **View**: `TextView` (`clipboard_search`) in `clipboard_pane.xml`
- **Activation**: tap the search box. **Deactivation**: the X button or `clearSearch()`
- **Text ops**: `appendToSearch()`, `deleteFromSearch()` (character-level)

### Edit Mode (modal, per-entry)
- **State**: `ClipboardHistoryView.editingOriginalContent: String?` (non-null = active)
- **View**: `EditText` (`clipboard_entry_edit_field`) in `clipboard_history_entry.xml`
- **Activation**: edit button → `edit_entry(pos)`. **Deactivation**: save or cancel → `cancelEdit()`
- **Text ops**: `insertEditText()`, `backspaceEditText()`, `pasteToEditText()`, etc.
- **Lifecycle**: `onEditModeEntered` / `onEditModeExited` callbacks lock the UI
- **Shift + arrow / Home / End**: the editor's key dispatch carries no meta state, so a shifted
  move goes through `IReceiver.extendClipboardEditSelection(keyCode)` (bridge →
  `KeyboardReceiver` → `ClipboardManager` → `ClipboardHistoryView.extendEditSelection`, which
  keeps the anchor).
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
  to it.
- Custom short-swipe / popover / palette COMMANDS (`home`, `end`, arrows, `backspace` …, legacy
  `CURSOR_*`) act on the editor exactly as the keys do: § Editing commands: one implementation.
  Delete, Tab, Esc, the page keys and the IME action: § Non-text keys behind an inline field.
- TODO: Ctrl + Left / Right move one character in the editor, not a word.

### Tag Mode (modal, pane-level)
- **State**: `ClipboardManager.tagMode: Boolean` (and `tagEditText`)
- **View**: inline panel in `clipboard_pane.xml` (replaces the entry list)
- **Activation**: tags button. **Deactivation**: close button
- **Text ops**: `insertToTag()`, `backspaceFromTag()` (into the tag name EditText)

## Common Gotchas

- **Bridge delegation, `setText` + `setSelection`, `TYPE_NULL`**: see File Responsibilities and
  How to Add a New Input Mode steps 5–6.
- **Cursor clamping**: use `.coerceIn(0, editable.length)` when reading
  `selectionStart`/`selectionEnd`. View recycling can leave stale cursor positions.
- **View recycling**: in `BaseAdapter.getView()` match the edited entry by identity, not
  position. Positions shift when entries are added or deleted.
- **TextWatcher accumulation**: in a recycled view remove the old `TextWatcher` (tracked with
  `view.getTag()`/`setTag()`) before adding a new one, and remove it BEFORE the bind's `setText`:
  `TextView.setText` notifies every attached watcher even when the text is unchanged, so a watcher
  left on during a re-bind reacts as if the user typed (`584860d70`).
- **PopupWindow in IME**: set `isFocusable = false` or the panel is dismissed.
- **View.post() for detached views**: use `Handler(Looper.getMainLooper()).post()`; detached
  views silently drop runnables.

## ListView Scrap View Architecture (Critical for EditText in Adapters)

When a `BaseAdapter`'s `getView()` renders an `EditText` whose height can change (multiline after
Enter), ListView calls `measureHeightOfChildren()`, which invokes `getView()` with a **scrap
view**: a detached, invisible view used only for measurement. If the scrap view's EditText is
cached (`editingEditText = editField`), all key routing goes to an invisible view and typing
appears to do nothing.

**Required architecture** (implemented in `ClipboardHistoryView.getView()`):

1. **Scrap-safe reference caching**: cache only when the reference is null
   (`if (editingEditText == null) { editingEditText = editField }`).

2. **Dynamic recovery property** (`activeEditingEditText`): validates the cached reference via
   `visibility == VISIBLE` AND `windowToken != null`, then falls back to scanning live child
   views. All text manipulation uses it, never the raw field. The visibility check is required:
   when `loadDataAsync()` completes during edit mode, `notifyDataSetChanged()` can recycle the
   cached field to another position (GONE) while it keeps a valid windowToken.

3. **Setup OUTSIDE the guard**: everything except the reference cache runs on every `getView()`
   call, because ListView may hand a different view instance for the same position. Order:

```
ALWAYS (every getView call for the editing row):
  1. remove the previous bind's TextWatcher (tag-based)
  2. cursorPos = editingCursorPosition ?: text.length
  3. editField.setText(displayText)          ← no watcher attached
  4. editField.setSelection(cursorPos)       ← setText reset the caret to 0
  5. selectionListener = { _, end → editingCursorPosition }
     textMenuHandler = { id → onEditFieldMenuItem(id) }
  6. save / cancel / delete setOnClickListener(...)
  7. add this bind's TextWatcher (captures this row's save button and error line), tag it
GUARD (if editingEditText == null):
  editingEditText = editField
```

   Steps 1–2 come first because a watcher attached during `setText` reads the re-bind as typing
   (it cleared `editingErrorRes`, so every refused save looked like a dead checkmark), and the
   field (`ClipboardEditField`) reports every selection change, `setText`'s reset to 0 included.
   A normal-mode bind removes the watcher and clears both listeners, so a recycled editor field
   never reports for the row being edited.

4. **Direct state sync**: text manipulation methods update `editingInProgressText` directly, not
   only through the TextWatcher, which may sit on a different view instance.

What the field's two listeners do: `../clipboard-panel-architecture/SKILL.md` § Modal Modes, Edit Mode
(`ClipboardEditField`). Tests: `ClipboardEditSaveErrorTest`, `ClipboardEditCaretTrackingTest`,
`ClipboardEditCutFollowTest` (mock; `ClipboardEditorRowFixture` gives a field whose setText
resets the selection and notifies every attached watcher, as the platform does).

## Testing

To verify a new input mode: open the keyboard in a text field, open the pane, activate the mode,
type, and check that text and Backspace act on the pane's view and not on the app's field; then
deactivate the mode and check typing goes back to the app.

## Backspace undos in the app editor (#110)

After the inline/modal branches, Backspace tries in order: suffix undo, then
`handleBackspaceUndoSwipe` (deletes `getLastAutoInsertedWord()` + its space; it defers whenever an
autocorrect undo is armed), then `handleBackspaceUndoAutocorrect` (replaces the
`getLastAutoInsertedWord()` text with `getLastAutocorrectOriginalWord()`).

- Both read records that describe ONLY the last commit, so every other commit must end them:
  `onSuggestionSelected` clears the autocorrect record on each acknowledged commit (swipe,
  continuous phrase word, bar tap), `KeyEventHandler.commitClipboardText` clears both before a
  paste, a typed first letter clears both, and `KeyboardReceiver.getLastAutocorrectOriginalWord`
  answers only while the last commit source is AUTOCORRECT
  (`PredictionContextTracker.backspaceAutocorrectUndoOriginal`).
- An emoji or punctuation after the word leaves the records: the readback refuses while it
  stands, and once Backspace has removed it the corrected word is again last before the caret.
- **Every autocorrect undo offers the add**: the bar-tap undo (`handleAutocorrectUndo`) and
  Backspace's (`LearningHooks.onAutocorrectUndone`, which gets the field's EditorInfo) both end
  in `SuggestionHandler.offerAddAfterAutocorrectUndo`: "Add “x” to dictionary?" in the bar, never
  the add itself, never in a password / terminal / remote field, shown in incognito. It records
  the word as the last autocorrect original with a non-AUTOCORRECT commit source (as the
  typed-word prompt does), so neither undo fires again and the parked-caret sync keeps the bar.
  Swipe undo is not an autocorrect undo and offers nothing.
- Tests: `LearningFunnelBookkeepingTest` "#110 Backspace after a later commit" (real
  KeyEventHandler + KeyboardReceiver over the harness),
  `backspaceUndoOfAnAutocorrectOffersToAddTheRestoredWord` / `…OffersNothingInAPasswordField`.

## Bar prompts end at any text or selection event (D4, 2026-11-29)

"Add “x” to dictionary?" (typed word, after an autocorrect undo) and "Prefer “x” when swiping?"
carry a `SuggestionHandler.PromptAnchor` (text around the caret right after the write that raised
them). `dismissBarPrompt()` is THE end of them (clears `specialPromptActive`, the word recorded as
last autocorrect original, the swipe offer, the bar). Callers:

- `KeyEventHandler.key_up` for every Char/String/Keyevent/Editing/Slider/Macro/Template/Timestamp
  key and the IME action, `key_down` of a slider, clipboard-pane text and media pastes
  (`LearningHooks.dismissBarPrompt`);
- SuggestionHandler's `handleRegularTyping`, `handleBackspace`, `handleDeleteLastWord`,
  `handleNonTextInput` (Enter, arrows, editing commands, a GIF via `KeyboardReceiver.insertGif`),
  swipe results, `onInputFieldStarted`, `onEditorSessionChanged` (hide, restart, dictation write);
- `onEditorSelectionChanged` when the editor no longer shows the anchor (an app-side paste, a
  field the app cleared, a caret the user placed, any non-empty selection).

The R-7 race stays fixed by the anchor itself: the prompt's own callbacks read the anchor's text,
and a lagging editor that does not show the raising space yet (`staleBefore`) keeps it too. An
unreadable editor keeps the prompt until one of the keyboard's own events. The autocorrect undo
pair (`wrold | world`) is NOT anchored (Backspace is its undo key). No prompt, chip or undo offer
in URI / e-mail fields at all (D3, `fieldOffersDictionaryAdds`).

**Pastes and glued words (r35):** the paste key, Ctrl+V and pane/terminal pastes report
`LearningHooks.onTextPasted` (`KeyEventHandler.handlePaste`, `commitClipboardText`); until the
user types (`handleRegularTyping` reads and clears `pastedTextAtCaret`; Backspace and a field
start clear it) neither the `+word` chip nor the space's add prompt names the word the paste left
at the caret. The tracker splits words at digits and `./:@#?&=%~\\`, so
`PredictionContextTracker.caretInNonProseToken` (sync:
`AutocorrectContextGuard.isCaretInNonProseToken` over the whitespace token around the caret;
typing: `noteTypedText`) keeps the chip off any piece of such a token, as the add prompt already
was (`isNonProseContext`).

**Smart punctuation (r35 finding 4, kept):** only the AUTOMATIC space (a suggestion/swipe
commit's, `markAutoSpacePending`) is swallowed before `.`; the space after a typed word is the
user's even when autocorrect rewrote the word before it, so `zorpf ` + `.` is `zorpf .` with or
without a correction and its Backspace undo
(`OpeningPunctuationSpacingTest.aFullStopAfterAnAutocorrectUndoKeepsTheSpace…`).

Tests: `AddToDictionaryPromptTest` (one per event class, real handler routes;
`aPasteOffersNoChip…`, `aWordGluedToDigitsIsNeverOffered`),
`KeyEventHandlerLearningHooksTest.everyWritingOrMovingKeyDismissesTheBarPromptFirst`,
`KeyboardReceiverPaneHostTest.gifTapWithMarkedIdCommitsTheCasePreservedUrl`.

## Bar prompts must not outlive a caret the user moved (2026-11-29)

`specialPromptActive` (autocorrect undo, add-to-dictionary, prefer-when-swiping) blocks every
prediction post, and cursor sync shares that pipeline (WP9 step 5, `63ebf231`).
`SuggestionHandler.handleCursorSyncPrediction` ends the prompt when the synced word is not the
prompt's own word at the caret end; a sync ON that word (an editor read racing the keyboard's own
commit, R-7) keeps it. Any new bar prompt that sets the flag must name its word in
`syncedWordIsThePromptsWord`. `CursorSyncManualMoveTest` drives the service's selection route.

## Resumed words are never autocorrected (r36, 2026-11-30, maintainer rule)

A word CleverKeys did not see the user type in this word is RESUMED (pasted, or the caret was
placed after it). Space, or a mark (only space ever corrected), commits it as it stands, I-casing
included; bar suggestions still show and a tapped one still replaces it. Mirrors AOSP LatinIME
`Suggest` (`|| wordComposer.isResumed()`).

- ONE signal for paste and caret: `SuggestionHandler.pendingTypedWord == null` (the W5
  learn-funnel field). It is set by the letter / ZWNJ / ZWJ / spelling-mark branches of
  `handleRegularTyping`; dropped by cursor sync onto any other word, by `onTextPasted` (paste
  key, pane, terminal, and the app-editor Ctrl+V / Ctrl+Shift+V key event in
  `KeyEventHandler.key_up`, before the send), field start and commits.
- `handleBackspace` ADOPTS the word at the caret (a deleted letter makes a resumed word the
  user's, as a typed letter does), so autocorrect and learning agree: a resumed word is neither
  replaced nor learned as typed until the user edits it.
- The space path and the bar highlight both pass it to `SpaceCommitResolver.resolve(resumed = …)`,
  so nothing is highlighted as a replacement either.
- `pastedTextAtCaret` stays separate: it only hides the `+word` chip / add prompt for a pasted
  word (a caret-resumed unknown word still offers them).
- Tests: `AddToDictionaryPromptTest` "r36: resumed words…",
  `SpaceCommitPreviewTest.resumedWord_isNeverReplaced`,
  `KeyEventHandlerLearningHooksTest.everyKeyboardPasteReportsItself`.

## Auto-capitalisation's Shift and shortcuts (2026-11-29)

Auto-capitalisation's Shift (a FAKE, unlocked Shift pointer) never latches while Ctrl, Alt, Meta
or Fn is latched or locked (`Pointers.set_fake_pointer_state`, `holdsChordModifier`), is removed
when the user latches or locks one of them (`dropAutocapShift`), and `Pointers.getModifiers`
leaves it out of any set that holds one (a finger-held Ctrl too). Caps lock and a Shift the user
latched still join a chord. Otherwise Ctrl+A at a field start re-latches Shift and the next
Backspace goes out as Ctrl+Shift+Backspace. Tests: `ModifierLongPressLockTest`
"auto-capitalisation and chords".

## Space-bar caret slider: left as it was (2026-11-29)

A measured reversal offset in the slider (a slide out and back does not return the caret to its
start) is NOT to be fixed for 2.0: a position-mapping fix (`f83795649`) was reverted at the
maintainer's request because the slider's feel is the reference. Likely cause, for a future look
only: the lead-in before the slider takes over (`swipe_dist_px`) counts on one leg, and each move
is scaled by the speed of the moment in `Pointers.Sliding.onTouchMove`.

## Unfinished word flush needs the editor (2026-11-29)

`SuggestionHandler.flushPendingTypedWord` (Enter / the IME action, leaving the field, a swipe
after typing) learns the typed word only while the editor still shows it at the caret
(`editorShowsTokenAtCaret`: an EMPTY read means the app cleared the field; null, an unreadable
editor, is no evidence). Tests: `LearningFunnelBookkeepingTest` `aTypedWordTheApp…`.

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
learning handle; they do not re-record the word. What the suffix commands mean:
`../contraction-system/SKILL.md` § Explicit suffix commands.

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
go to the edit field; other edits are swallowed, edit mode is modal), terminal paste from
the system clip, `recv.handle_non_text_input()` (typed-word end), copy/cut only with a
selection, and the text-action app chooser (§ Editor-menu text actions).

Key-event COMMANDS (every catalogue command whose key is `Kind.Keyevent`: `home`, `end`, arrows,
page keys, `backspace`, `delete`, `enter`, `tab`, `esc`, F-keys, media/volume/app keys), the
legacy `CURSOR_LEFT` … `CURSOR_END` spellings and raw KEY_EVENT mappings take the same route
(`CommandRouting.keyEventValue` → `key_up(keyeventKey)`, 2026-12-02), so they act on an open
clipboard entry editor and get Backspace's swipe/autocorrect undo exactly as the layout keys do.
`CustomShortSwipeExecutor` returns false for any editing or key-event name and keeps no copy.
Suffix commands and templates keep their own branch in `onCustomShortSwipe` only so the haptic
fires on success.

`EditingCommandParityTest` (mock) runs every Editing value and key-event command through both
entry points under {selection, none} × {inline edit open, closed} × {app, terminal} and requires
identical editor/receiver effects. Add any new Editing value there (it fails on an uncovered one).

## Editor-menu text actions (2026-10-13)

- `textAssist` / `replaceText` (Editing.ASSIST/REPLACE) open the `TextActionLauncher` app
  chooser; the full process-text path is in § Editor commands. When the chooser cannot start,
  Replace text falls back to the `android.R.id.replaceText` context-menu id and Text assist
  shows "Action unavailable" (`e940262c`).
- `replaceTextMenu` (Editing.REPLACE_MENU, "Replacement Suggestions (Editor)") sends the bare
  `android.R.id.replaceText` context-menu action with no chooser and no selection precondition;
  stock EditText shows its SuggestionSpan popup for the word at the cursor. It first reads the
  text around the selection start WITH styles (`d1acb09b`): no SuggestionSpan (with suggestions,
  or misspelled/grammar) touching it → "Action unavailable" and nothing sent. The popup could not
  open in any editor without one (Compose and Chrome never return spans), and the connection's
  own answer proves nothing (§ IME-side InputConnection results). Text label "rplc" (single-font
  rule).
- **Removed command `textAssistMenu` (2026-10-17).** `android.R.id.textAssist` is handled by no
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
`deleteBeforeCursor(conn, n)` (KEYCODE_DEL × n in terminal-style editors): RustDesk forwards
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
IME can read bounds what is on the line. Why any deletion is unsafe:
`docs/specs/termux_integration.md` "Why taps may not delete". Pinned by
`TerminalSuggestionPolicyTest` and `TerminalTypedWordTrackingTest`. Ordinary editors are
unchanged.

## Shortcuts and paste inside inline fields (2026-10-13)

A Ctrl/Alt/Meta letter is a key EVENT (KeyModifier.applyCtrl), so `sendText`'s routing chain
never sees it. `key_up`'s Keyevent branch sends it to `handleInlineShortcut` while any inline
field is active (`!canUseEditorActions()`): in the clipboard entry editor Ctrl+V/X/C/A paste,
cut, copy and select all there, Ctrl+Z undoes, Ctrl+Shift+Z and Ctrl+Y redo; in
search/tag/emoji/GIF fields Ctrl+V pastes the clip into the field; any other shortcut is
swallowed. `handleEditingKey` routes the editing keys the same way (UNDO/REDO/COPY included in
the editor) and, for the other fields, PASTE/PASTE_PLAIN via `sendText`, dropping every other
command, never touching the app behind the panel. Pinned by `InlineFieldShortcutTest`.

**Inline editor undo is OUR history, not the platform's.** Every edit routed into the editor
is `setText()` + `setSelection()`, and `TextView.setText` calls `Editor.forgetUndoRedo()` for an
editable buffer, so `onTextContextMenuItem(android.R.id.undo)` would always find an empty stack.
`ClipboardHistoryView` records each edit in `InlineEditHistory` (pure, bounded; cleared on
session start/exit). Any NEW mutation path in the editor must record a before/after snapshot or
undo will skip it. Undo/redo/copy reach the view through IReceiver → `KeyEventReceiverBridge` →
`KeyboardReceiver` → `ClipboardManager`.

**App-facing undo/redo are Ctrl+Z / Ctrl+Shift+Z key events (2026-10-15)**, not
`performContextMenuAction(undo/redo)`: only a stock EditText honours those ids; Chrome/WebView
and Compose return false, while all three map the shortcuts
(`docs/research/2026-10-15-ime-editor-actions.md`). Never send both: an EditText would undo
twice. In a terminal-style field (`isTerminalStyleEditor()`) they show "Action unavailable":
Ctrl+Z there is SIGTSTP. Pinned by `EditingCommandParityTest`.

## Non-text keys behind an inline field (pre-tag audit 2026-12-02)

No key event and no IME action may reach the app behind an open inline field.
`KeyEventHandler.key_up` asks the pure `InlineFieldKeyPolicy` after the existing inline branches
(`handleInlineFieldAction`):

| Key | Clipboard entry editor (multi-line, caret) | Search / tag / emoji / GIF (one line, append-only, no submit) |
|---|---|---|
| IME action (Go/Search/Send/Next/Done) | line break (`dispatchKeyToClipboardEdit(ENTER)`, like its Enter) | swallowed |
| Enter | line break (dispatch keys) | swallowed |
| Forward Delete | selection, else the next code point (`ClipboardEditCaret.stepForward`) via `replaceInInlineField` = one undo step; nothing at the end | swallowed |
| Tab (Shift+Tab too) | inserts `\t`, as a multi-line EditText does with a hardware Tab | swallowed |
| Arrows, Home/End | editor | swallowed |
| Cursor / selection sliders | editor (selection sliders swallowed) | swallowed (`handleSlider`) |
| Esc, Page Up/Down, Insert, Menu, Scroll Lock, F-keys, zoom, search, any other | swallowed | swallowed |
| Media, volume, brightness, calculator/calendar/contacts/explorer/notification | still sent (system keys, not the field's) | still sent |

The action never runs `onEditorWordBoundary` / `handle_non_text_input` / `onEditorSubmit` while
inline. A custom-swipe `action` mapping is pressed through `key_up` (`Keyboard2View`), not
`service.triggerKeyboardEvent`. Multi-character TEXT macros and TIMESTAMP short swipes go to the
open inline field literally (`IKeyEventHandler.insert_inline_text` → `sendText`;
`CustomShortSwipeExecutor.formatTimestamp`); with no inline field the executor's literal app
commit is unchanged. Tests: `InlineFieldShortcutTest` (one row per key and field, incl. system
keys passing and the no-field control), `Keyboard2ViewCustomSwipeDispatchTest`
(`multiCharacterMacroGoesToTheOpenInlineFieldNotTheApp`, `timestampGoesToTheOpenClipboardEditorNotTheApp`,
`actionMappingNeverSubmitsTheAppBehindAnInlineField`).

## Modifiers with macros, custom swipes and inline chords (2026-12-24)

- **Inline chords:** only Ctrl (with or without Shift) runs a shortcut in an inline field. Any chord
  with Alt or Meta is swallowed (`handleInlineShortcut`).
- **Custom short swipes** press their key with the user's modifiers, as a layout subkey does
  (`IPointerEventHandler.onCustomShortSwipe(mapping, mods)`): locked Shift + a custom Home selects.
  Auto-capitalisation's Shift is left out (`Pointers.userModifiers`).
- **Macros** (`KeyEventHandler.MacroSession`): steps are 33 ms apart. Until the last running macro
  ends, the user's modifiers stay up (`mods_changed` only remembers them) and auto-capitalisation is
  paused once for all of them. The macro stops when another APP's field starts (unless a step was an
  intent). Another field of the same app does not stop it: a Tab step, one-time-code boxes and apps
  that restart their own field all change it on purpose. Tests: `ModifierKeyEventMetaStateTest`.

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
  line = Home, Shift+End, which is the VISUAL line in Blink/EditText (readback path: logical
  line); a selection holding `\n` is refused in key mode. All reads/decisions precede the first
  key, so a refusal sends nothing. terminal-style → moves as Ctrl+arrow keys only, every
  selection command refused, no events.
  **`moveCursorForceFallback` is TRUE in every Chrome/WebView text field**: its password test
  `(inputType & TYPE_MASK_VARIATION & TYPE_TEXT_VARIATION_PASSWORD) != 0` matches any variation
  with bit 0x80, and Chromium's ImeUtils.computeEditorInfo gives text inputs / textareas
  WEB_EDIT_TEXT (0xa0; also WEB_EMAIL 0xd0, FILTER 0xb0, PHONETIC 0xc0). So Chrome never gets
  `setSelection` from the cursor slider or these commands; case_cycle does not consult the flag
  and works there by readback. Inline clipboard editor: `navigateClipboardEdit` (IReceiver →
  bridge → KeyboardReceiver → ClipboardManager → ClipboardHistoryView), same rules over the
  whole text. Legacy WORD_LEFT/WORD_RIGHT mappings route here (CommandRouting).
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
  next press only brought that stale chooser back.
  End-to-end proof: `ProcessTextResultInstrumentedTest` (androidTest; editor and processor are
  Java activities in the TEST APK's own process, where kotlin-stdlib and app classes are
  absent, so CleverKeys sees a foreign app and the onStartInput delivery path runs; the
  chooser is tapped with UiAutomator; SystemUI's clipboard overlay is switched off via
  `device_config ... clipboard_overlay_enabled` because it covers the chooser's first target).
- **SuggestionSpan on commit**: swipe auto-insert passes the bar words, a tap replacing a swipe
  word passes that word + the bar, typed autocorrect passes the typed word;
  `SuggestionSpanPolicy` (≤5 alternatives, ≤48 chars, text fields allowing suggestions only)
  and `SuggestionSpanCommit` (flags 0, LatinIME pattern). Never in password, terminal-style or
  blind fields. The commit guard compares characters, so spans do not affect readback.

## Swipe typing into inline fields (2026-10-20)

Tap typing goes through `sendText`'s chain, but a swiped word is committed by
`SuggestionHandler`, the ONE swipe pipeline, so the inline check lives there:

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
  IReceiver methods `inlineFieldState(field)` / `replaceInInlineField(field, start, end, text)`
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
  (extra key, palette, custom mapping; nothing sets `Modifier.GESTURE` since the curved gestures
  went) and `forward_delete_word` in `handleEditingKey`, plus Ctrl+Backspace / Ctrl+Delete in
  `key_up` (checked BEFORE the inline backspace branches; they arrive as KEYCODE_DEL/FORWARD_DEL
  with Ctrl meta), go to `KeyEventHandler.deleteInlineWord` → `InlineWordDelete` (pure;
  `EditorTextNavigation` word boundaries, a selection is deleted as is) →
  `InlineTextTarget.replace(range, "")`: one `InlineEditHistory` step in the editor;
  append-only fields delete backward only.
- **Word deletion in a URL** (2026-11-22, default-on setting `delete_word_url_pairs`, Input
  Behavior): a backward word delete whose caret is in a link or in any run holding `?key=` /
  `&key=` removes ONE `key=value` pair (`UrlQueryDelete`, pure; without a `?` the run's first
  segment is a pair only if it holds `=`, so `example.com/path&x=1` keeps its path). Callers
  check the setting (`Config.delete_word_url_pairs`; `InlineWordDelete(..., keyValuePairs)`).
  App side: `delete_word` tries `EditorUrlQueryDelete.apply` before Ctrl+Backspace (never in a
  terminal-style editor); `delete_last_word` tries it at the top of `handleDeleteLastWord`'s
  generic fallback (after the terminal branches and the swipe-undo of an auto-inserted word);
  inline fields through `InlineWordDelete.range`. A link = a non-space run holding `scheme://`
  or `www.`; query from the first `?` to the first `#`. The pair holding the caret goes (text
  after the caret too), or the one before it when the caret is right after a `&`; a pair with a
  later pair goes with the `&` after it, the last pair with the `&`/`?` before it, so the link
  stays valid. A caret in the fragment removes the fragment. Trailing `.,;:!` quotes and
  unbalanced `)]}>` are not the link's. The app edit is read (`EditorTextWindowReader`, reach
  4096), composition finished, re-read unchanged, then ONE `deleteSurroundingText`; anything
  else (no link, a cut read, a refused finish) falls back to the plain word delete. Pinned by
  `UrlQueryDeleteTest` (pure), `UrlQueryDeleteRoutingTest` (mock), `InlineSwipeSessionTest`.
- **Ownership** (`InlineSwipeSession`, pure): valid only while field, session (editor:
  `editingSession`, bumped per `edit_entry`; others: the view's identity), whole text and
  collapsed caret are exactly what the swipe/tap left. Any typed char, backspace, caret move,
  paste or undo voids it; the next tap then inserts instead of rewriting.
- **Undo history**: `replaceEditRange` records each swipe insert, bar replacement and
  backspace undo as its own `InlineEditHistory` step (`EditKind.OTHER`).
- **Learning: none.** Tap typing in inline fields returns from `sendText` before
  `handle_text_typed`, so it is never learned; swipes match. The inline branch skips app
  autocap (only the shift latch at swipe start cases the word), rescoring, possessives, final
  autocorrect, next-word appends, ML capture (`SuggestionBridge` also skips capture while an
  inline field is active), swipe-correction records and every learn funnel, and clears
  `wasLastInputSwipe`.
- **The app's InputConnection is never touched** while an inline field is active (no reads,
  composing, commits or deletes); pinned by `InlineSwipeRoutingTest.assertAppUntouched`.
- Continuous (multi-word) swipe refuses to start while an inline field is active
  (`Keyboard2View` checks `canUseEditorActions()`), so it never reaches these fields.
- Limitations: special bar chips (add to dictionary, `+word`, swipe-preference offers) are
  refused while an inline field owns typing, because they act on the APP's typed word.
  Append-only fields (tag, clipboard/emoji/GIF search) always append at their end, like their
  tap typing. The field is resolved when the decode RESULT arrives: a swipe whose result lands
  after the editor closed goes to the app.
- **The slate an inline swipe leaves on the bar** (2026-11-29): `SuggestionHandler` records the
  bar's `contentGeneration()` after the inline slate; `KeyboardReceiver.closeCurrentPaneRoutingState`
  (every pane close, the hide's reset and pane-to-pane switches) calls
  `CleverKeysService.onInlineFieldsClosed` → `SuggestionHandler.onInlineFieldsClosed`, which
  clears the bar while it is still at that generation and no inline field owns typing. A bar tap
  that finds the slate with its field gone (a close path that did not report it) is refused and
  clears the bar. Content the bar showed since (the app's own) is left alone. Pinned by
  `InlineSwipeRoutingTest` and
  `KeyboardReceiverPaneHostTest.everyPaneCloseTellsTheServiceItsInlineFieldsWentAway`.

## Word characters: the Persian half-space (2026-10-23)

U+200C is a word character ONLY between two Arabic-script letters (`WordChars`, pure; marks
skipped), plus the cursor edge (half-space just typed after an Arabic letter, nothing or a
non-letter/Arabic letter after the cursor). Every word scanner ORs that clause into its own
base rule. Never add a scanner with a private ZWNJ rule; call `WordChars`. Typing U+200C
after an Arabic letter APPENDS to the composing word (no W7 stem reset); after anything else
it ends the word. Call-site list and rationale:
`docs/specs/dictionary-and-language-system.md` "Persian half-space and Arabic-script lookup
fold"; tests `WordCharsTest`, `PersianHalfSpaceBoundaryTest` (pure), `PersianHalfSpaceTypingTest`
(mock). Dictionary side (lookup fold, half-space inside dictionary words):
`../dictionary-pipeline/SKILL.md` § Arabic-script lookup fold and the Persian half-space.

## Voice input: dictation routing (2026-10-29)

`voice_input` (KeyValue.Event.VOICE_INPUT → KeyboardReceiver → `CleverKeysService.onVoiceInputKey`
→ `stt.VoiceInputController`) classifies the field ONCE at start through `VoiceInputBridge.fieldKind`,
with the keyboard's own rules: active inline field (`KeyEventHandler.activeInlineTarget`) → INLINE
(final words via `InlineTextTarget.replace`, the app untouched); `SuggestionBar.isPasswordField` →
PASSWORD (refused); `TerminalUtils.isTerminalApp` → BLIND (commitText of confirmed words only, no
composing span, no read); else TEXT (composing tail + `commitText` of stable words). The pure
`stt.VoiceTextPlanner` decides the ops (spacing/case from the text before the caret, read once;
cancel = ClearComposing only). `onFinishInputView`/`onWindowHidden` cancel; `onStartInput` of a new
editor and `onStartInputView` end it without a write. Each period is bound to the field it started in
(`VoiceHost.fieldToken`), and what the user does meanwhile is reported to the controller: edits
through `KeyEventHandler.onUserEdit` (a new key path that edits the app must go through
`onUserEditStarting`, or the edit replaces the underlined words), swipes, selections, and inline
fields opening or closing (spec FR-8, "Threads and the microphone").
Dictation does not learn (it never enters `sendText`). Spec: `docs/specs/voice-input.md`.

## Inline fields and auto-capitalisation (2026-11-30, r37)

Auto-capitalisation (`Autocapitalisation`, fed by `KeyEventHandler.started` / `onKeyboardReset`)
reads the APP's caret (`InputConnection.getCursorCapsMode`). While an inline field owns typing
(`isInlineFieldActive`: clipboard search/edit/tag, emoji/GIF search) its Shift is never latched,
and one already latched is dropped (`AutocapitalisationCallback`, `onInlineFieldOpened`). Normally a
pane key press spends it; the trap is a pane that comes back WITHOUT a key press (rotation reopen
with the search restored, a tap on the search box, an edit resumed when its tab's rows load):
`clip` + `x` typed `clipX`. No inline field computes caps from its own text. Which clipboard
events report an opened field: `../clipboard-panel-architecture/SKILL.md` § The search box and the editor
take typing.

<!-- moved verbatim from CLAUDE.md on 2026-11-14 -->
## Multi-step IME edits and selection callbacks (2026-11-09)

A delete followed by a commit makes the editor report a selection callback for EACH step, after
the code has already stamped its post-commit state. A stamp invalidated "on any other cursor
position" must own the intermediate position too (`markAutoSpacePending(stamp, transit)`); the
ellipsis chain broke on Chrome while mock tests (no callbacks) passed. Mock such paths with the
real tracker and queued callbacks. (The whole-corpus rule for ranking changes that was moved here
with this section is in `../contraction-system/SKILL.md` §12 rule 5.)

## Blind fields and EditorInfo fixtures (2026-10-13)

An objenesis/relaxed-mock `EditorInfo` has inputType 0 = `TYPE_NULL`, which
`TerminalUtils.editorKind` reads as a blind REMOTE field (§ Blind fields: terminal-style input).
Test fixtures modelling an ordinary editor must set `TYPE_CLASS_TEXT` (11 mock tests broke).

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

## Media keys: CleverKeys sends, Android picks the player (2026-12-22)

`media_*` (layout key, custom swipe, popover) is a `Keyevent`: `key_up` → `postKeyEvent` →
`InputConnection.sendKeyEvent` to the focused app; unhandled there, the app's view root (Chromium: its
own handler) gives it to `MediaSessionService`, which alone chooses the receiver: the media button
session, else the "Last MediaButtonReceiver". CleverKeys cannot aim it: targeting a session needs
`MediaSessionManager.getActiveSessions` = notification-listener access (not requested).

"Play/pause does nothing" is therefore checked on the system side first:
- `dumpsys media_session`: event list, "Media button session is", "Last MediaButtonReceiver".
- Our events are recognisable in logcat: `flags=0x6 … eventTime=1000000, downTime=1000000`
  (`KeyEvent(1, 1, …)`), with `pkg=` the focused app, not CleverKeys.
- Android 17 ignores players with usage alarm, ringtone, notification or notification-event when it
  picks the session (`IGNORED_AUDIO_USAGE_TYPES_FOR_PLAYBACK_TRACKING`; behind a flag in AOSP,
  unconditional in Samsung's S938U1UESEDZL3 `services.jar`). Maintainer's phone, 2026-12-22: Spotify
  played as the clock's alarm sound (USAGE_ALARM), never became the button session, and each press
  went to UniFi Protect, the remembered receiver. Ordinary playback (USAGE_MEDIA) makes a player the session.

Checked on a Pixel 11 Pro (Android 17), custom swipe → `media_play_pause`, Chrome holding the session:
toggled from a web textarea, native EditText, Termux and the open emoji pane. A page that calls
`preventDefault()` on the key swallows it; a dispatch straight to `MediaSessionService` works there.
Not adopted: no real app seen swallowing it, it changes nothing about which player is chosen, and
an app that wants the key (a remote desktop) would stop getting it.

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
panel sees nothing. `appMetaState` holds the bits of the modifiers whose DOWN the APP received.
Rules, each pinned in `ModifierKeyEventMetaStateTest`:
- the app gets a modifier's UP exactly when it got that modifier's DOWN, whoever owns typing at
  release (pressed in the app, released after the field opened: UP is sent; pressed in the field,
  released after it closed: nothing). Never "swallow every modifier event while inline": that
  strands a held modifier in the app, the 2026-11-23 bug again;
- every modifier event sent to the app carries `appMetaState`, never `metaState` (an UP that names
  a Shift pressed in the field makes Flutter press Shift itself);
- a modifier still held or locked when the field closes goes DOWN to the app before the next key
  (`showAppTheHeldModifiers`, run by `updateMetaState` at each modifier change and key);
- a system or media key sent from behind the field carries `appMetaState`.

**Chords the keyboard makes itself (2026-12-24).** `send_key_down_up(keyCode, metaState)` with a
modifier the app has not seen go down (terminal word delete Ctrl+W, undo Ctrl+Z, select-word Ctrl+Shift+Right)
presses it before the key and releases it after, in `MetaKey` order and reversed:
`Ctrl↓ W↓ W↑ Ctrl↑`, the same four events a tapped Ctrl then `w` gives. A modifier the app already
saw (held, latched, locked: in `appMetaState`) gets no second DOWN and no early UP. One it saw that
the chord does NOT have is released around the chord and pressed again (2026-12-25): with Shift
locked, Undo is `Shift↑ Ctrl↓ Z↓ Z↑ Ctrl↑ Shift↓`, else a remote desktop reads Ctrl+Shift+Z, a redo.
A call with meta state 0 is still two events, a held Shift left alone. Do not release held modifiers
around such a plain key: it would put Shift UP/DOWN pairs around every terminal Backspace.

**Backspace with only Shift on goes out plain (2026-12-26).** Compose's text field ignores
Shift+Backspace, so with auto-capitalisation's Shift on after `abc. ` the first press did nothing.
Ordinary editors get DEL with meta state 0 (auto-capitalisation then also sees a deletion);
terminals, blind fields and Ctrl/Alt chords keep Shift.

**A deleted selection moves only its END** ((0,5)→(0,0)): ask `InputCoordinator.leavesCaretToSync`,
never `oldSelStart != newSelStart`, whether the typed word must be read again.

## Compose/navigation tap lifecycle (GH #188, 2026-10-05)

The bottom-row Compose key also has arrow subkeys. A deferred tap must fall through to shared
latch handling after key-down; early key-up plus clearLatched cancels its prefix immediately.
State-machine-only tests miss this; pin the pointer release path.

## Related Skills
- `../content-pane-layout/SKILL.md`: view hierarchy and pane switching
- `../clipboard-panel-architecture/SKILL.md`: clipboard tabs, edit mode state, filtering, pagination
- `../contraction-system/SKILL.md`: suffix command semantics, typed contractions
