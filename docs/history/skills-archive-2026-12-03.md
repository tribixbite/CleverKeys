# Skill text archived on 2026-12-03

The six skills below were deduplicated and pruned on 2026-12-03. The rules they state stayed in
the skills (`.claude/skills/<name>.md`); what follows is the earlier wording of the passages that
were shortened, kept for its dates, device rounds, counts and before/after notes. Each block is
verbatim from the skill at commit `c455a6d65`, with the line range it had there. Names, counts and
line references in this file are as they were written and may be stale; the skills are current.

## ime-key-routing

### Dated paragraphs that sat under "The Routing Chain": #110 Backspace undos, bar prompts (D4), resumed words (r36), auto-capitalisation and chords, space-bar slider, unfinished word flush (lines 29-128)

~~~~text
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
~~~~

### Edit Mode: Shift+arrow, Home/End (D7), Document Start/End, with the before/after notes (lines 316-338)

~~~~text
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
~~~~

### Scrap view bind order: why steps 1-2 come first; the two ClipboardEditField listeners (lines 403-416)

~~~~text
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
~~~~

### Shortcuts inside inline fields (device notes); non-text keys behind an inline field (behaviour before the 2026-12-02 audit) (lines 541-560)

~~~~text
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
~~~~

### moveCursorForceFallback in Chrome: device note and the earlier behaviour (lines 622-631)

~~~~text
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
~~~~

### Swipe typing into inline fields: the report that started it (lines 659-662)

~~~~text
## Swipe typing into inline fields (2026-10-20)

Maintainer report: swipes with the clipboard entry editor open landed in the app behind the
panel. Tap typing goes through `sendText`'s chain, but a swiped word is committed by
~~~~

### Inline word deletion and URL pair deletion, with the maintainer's wording and the earlier behaviour (lines 694-722)

~~~~text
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
~~~~

### The slate an inline swipe leaves on the bar (Saga r32) (lines 744-753)

~~~~text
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
~~~~

### Word characters: the Persian half-space (with the tracker's earlier rule) (lines 755-766)

~~~~text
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
~~~~

### Bar prompts must not outlive a caret the user moved (2.0.0 report) (lines 780-789)

~~~~text
<!-- moved verbatim from CLAUDE.md on 2026-11-14 -->
## Bar prompts must not outlive a caret the user moved (2026-11-29)

`specialPromptActive` (autocorrect undo, add-to-dictionary, prefer-when-swiping) blocks every
prediction post. Since WP9 step 5 (`63ebf231`) cursor sync shares that pipeline, so from the first
autocorrection until the next typed letter a tap back into an earlier word showed nothing (2.0.0
report). `SuggestionHandler.handleCursorSyncPrediction` now ends the prompt when the synced word is
not the prompt's own word at the caret end; a sync ON that word (an editor read racing the
keyboard's own commit, R-7) keeps it. Any new bar prompt that sets the flag must name its word in
`syncedWordIsThePromptsWord`. `CursorSyncManualMoveTest` drives the service's selection route.
~~~~

### Multi-step IME edits and selection callbacks (with the corpus sentence now in contraction-system §12) (lines 801-808)

~~~~text
## Multi-step IME edits and selection callbacks (2026-11-09)

A delete followed by a commit makes the editor report a selection callback for EACH step, after
the code has already stamped its post-commit state. A stamp invalidated "on any other cursor
position" must own the intermediate position too (`markAutoSpacePending(stamp, transit)`); the
ellipsis chain broke on Chrome while mock tests (no callbacks) passed. Mock such paths with the
real tracker and queued callbacks. Clear a ranking change on a WHOLE human corpus: 400 of 2,291
azerty traces showed 0 regressions where all of them showed 6.
~~~~

### Modifiers behind an inline field (r49 observation) (lines 850-864)

~~~~text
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
~~~~

## contraction-system

### Opening paragraph with the file counts (lines 6-8)

~~~~text
The system spans ~30 source files, 22 shipped data files, 32 test files and 4 generator scripts.
It has been broken and repaired several times in the same way, so the invariants below are not
style preferences — each one is a shipped regression that reached users.
~~~~

### Shipped inventory as verified 2026-08-21 to 2026-11-26 (lines 42-50)

~~~~text
### Shipped inventory (verified 2026-08-21; fr pairs updated 2026-09-01; fr/it re-keyed 2026-11-07; it misspellings dropped 2026-11-19; fr/it counts re-verified 2026-11-26 with `build_contraction_collisions.py --check` and the JSON key counts)

```
contractions_fr.json     25,578   contraction_pairs_fr.json   471   collisions_fr   284
contractions_it.json     22,238   contraction_pairs_it.json   154   collisions_it   102
contractions_de.json         21   (no pairs file)                   collisions_de     7
contractions_en.json        119   contraction_pairings.json 1,744   collisions_en     8 (10 before 2026-11-25)
contractions_nl.json        118   (import-only pack language)
es / pt / sv / id / ms / sw / tl = 0 entries — EMPTY ON PURPOSE, see §7
~~~~

### §3 with the count history of the English REPLACE set (lines 69-82)

~~~~text
English does not use `contractions_en.json` as its source of truth. `loadEnglishBase()`:

1. loads `contractions.bin` (fast binary path) or `contractions_non_paired.json` (121 keys),
2. loads `contraction_pairings.json` (1,744 paired bases),
3. **reclassifies**: removes every pairing base from the non-paired map.

Step 3 is the 2026-07-23 fix. Without it, typing `well` produced `we'll` and the word "well" was
destroyed in its own slot.

**The effective English REPLACE set is `(base ∪ contractions_en) − pairings` = 101 keys** (106 + `etoo` on 2026-09-26; −`lets` on 2026-10-07; −`dart`/`sharia`/`shias`/`shiism`/`secy` on 2026-11-25, all now PAIRED — §6c rules 7–8).

Anything that models English — the sidecar generator, the runtime scanner, a data test — must
subtract the pairings. Two of the three once disagreed, and that disagreement is exactly how a
live bug was found (§5).
~~~~

### §4 "One contraction authority on the tap path" with the 2026-12-01 list cleaning (lines 94-108)

~~~~text
**One contraction authority on the tap path (audit A.1, 2026-11-30).** The third loader still reads
the primary file raw (it also feeds the prefix index and the dictionary frequencies of the keys),
but every rewrite it drives asks `WordPredictor.replaceAliasFor(key)`, which drops a key the
typing mappings DEMOTED for the active pair (`ContractionManager.isDemoted`, the keys
`ContractionCollisionDemotion.demote` moved, published per load; interface `ContractionDemotions`,
wired `KeyboardComponentGraph` → `PredictionCoordinator.setContractionDemotions` → each predictor).
Before it, the sidecars guarded the bar only: fr + en typed `my`/`love`/`day`/`men` committed
`m'y`/`l'ove`/`d'ay`/`m'en` (180 fr REPLACE keys are English list words), en + de `im` → `I'm`,
en + fr `dont` → `don't`. Consequence to know: a key is demoted whenever the OTHER list holds it,
junk or not (the criterion is membership), so the lists themselves had to be cleaned
(2026-12-01, `ForeignLeakDriftTest`, `docs/eval/2026-12-01-foreign-leaks.md`): `im` left the
fr/es/it/pt/sv lists and `cest` the English one, so en + fr `im` → `I'm` and fr + en `cest` →
`c'est` again. fr + en `jai` is still demoted (the English list keeps `jai`, a name), so it is
kept as typed with `j'ai` on the bar; fr alone rewrites it. A pack's `contractions.json` has no sidecar, so its keys
are only demoted by the selection-time scan (§8). Pinned by `CrossLanguageContractionAliasTest`.
~~~~

### §5: `im` history and the re-add bug with its counts (lines 145-158)

~~~~text
`im` was destroyed in **every** non-English bundled language. Since 2026-12-01 only the German
list holds `im` (the other five held the English key as web-text noise), so `collisions_en` lists
`im` → `de` alone.

### The re-add bug — the trap most likely to recur

`loadEnglishBase` reclassifies 14 pairing bases OUT of the non-paired map. `loadTypingMappings`
then calls `loadLanguageContractions("en")`, and `contractions_en.json` **repeats all 14**. When
`loadContractionsFromStream` tested only "already non-paired?", it found them absent (they had
just been removed) and put them straight back as REPLACE — silently undoing the 2026-07-23 fix on
the typing path.

**The paired map is authoritative.** A later REPLACE-mode file may never override a key that is
already a paired base, whichever language supplied it.
~~~~

### §6b second trap (overlap counts) and §6c placement history (lines 206-224)

~~~~text
**Second trap, same area**: `loadPairedContractions` (English) and `loadLanguagePairedContractions`
(per-language) merge into the SAME map, and only the second had a membership check. English loads
`contraction_pairings.json` on top of the pairs `loadBinaryContractions` already derived from
`contractions.bin`, and the two overlap on 599 of 2,258 bases — so `getPairedContractions("ill")`
returned `["i'll", "i'll"]` and the bar showed `I'll` at ranks 0 AND 1. Both loaders are now
earlier-wins with a membership check. The swipe path never showed it: `ContractionOverlay.apply`
dedups on emit.

## 6c. Swipe placement of PAIRED variants (2026-09-26) — where a variant lands on the slate

`ContractionOverlay` decides WHERE a paired variant goes; getting it wrong hides a correct
mapping exactly like §6b, because slots 5+ are off-screen and auto-insert commits rank 0.

History: `b2d7b908` (2026-07-22) spliced **every** variant after its base, and "would"'s two
variants pushed "world" from #2 to #4. It then moved **all** variants to the slate tail — which
made swiping `she'd` auto-insert `shed`, with `she'd` at slot 5–9, for the whole paired pronoun
set (`shed/id/ill/wed/shell/well/hell`). Reported 2026-09-26 (learning-system audit RC1 + RC3).

The rule now:
~~~~

### §6c rule 2 with the shipped-base counts (lines 226-242)

~~~~text
1. **Projection variant** = its apostrophe-free form IS the decoded surface (`shed`→`she'd`).
   At most **one** per base is **spliced** beside it: the NON-possessive projection with the
   highest known pairing frequency, at whatever rank the base sits.
2. **Possessive projection** (`teams`→`team's`, 593 shipped bases) — spliced beside its base
   **only when the base is the decoder's confident pick** (2026-09-26, maintainer: "bump team's
   when the decoder is confident in teams"): input **rank 0** AND runner-up score **< top / 2**
   (`ContractionOverlay.isConfidentTop`, `POSSESSIVE_SPLICE_RUNNER_UP_DIVISOR = 2`). Why the
   margin, not rank 0 alone: both engines score a within-slate softmax × 1000, so the ratio IS
   confidence; with the runner-up within 2x (`teams` 900 / `trams` 600) the trace is unsettled
   and the possessive would push a live competitor down — the would/world displacement. Half is
   the pipeline's existing "contestable rank 0" line (`SwipeContextRescorer.R_MIN = 0.5`;
   `CtcFuzzyRescue` caps rescued words strictly below it), kept as a separate constant so a
   rescorer retune cannot move placement. Measured CTC runner-up/top median 0.254 (CK-150-025),
   so splicing is the common case. The possessive's frequency may be **unknown** (the 510
   bin-derived ones, `alzheimers`→`alzheimer's`) — it only picks among the base's own
   possessives (known beats unknown, then higher, then list order). The swipe shape of `team's`
   IS `teams`, so confidence says nothing about the reading: **never ahead** (rule 4).
~~~~

### §6c rule 6 with the two-letter base count (lines 282-289)

~~~~text
6. **Letter plurals are never offered (2026-10-07).** A possessive projection of a base shorter
   than `ContractionOverlay.SHORT_BASE_LENGTH_FLOOR` (= the tap path's
   `ContractionInjectionPolicy.MIN_BASE_LENGTH`, 3) is dropped — not spliced, not tailed. The 17
   two-letter pairing bases plus bin-derived `zs` (`is`→`i's`, `as`→`a's`, `vs`→`v's`, `ms`→`m's` …)
   are letter plurals; before this every confident `is`/`as` swipe showed `i's`/`a's` at slot 1.
   The data stays (the tap path already ignored it); the rule covers any future short entry.
   The D1 augment has the matching guard: `ContractionManager.canTakePossessive` excludes the
   English closed classes, so no `the's`/`as'`/`this'`/`his'` is appended.
~~~~

### §6c: where the pairing frequencies came from; the bin-only gap sweep; etoo (lines 308-364)

~~~~text
**The frequency is BASE-scoped in storage** (`base → variant → freq`) — that is the runtime
contract — but since 2026-09-26 every non-possessive variant carries **one value file-wide**,
because a variant's corpus frequency does not depend on which trace reached it. Only the copy
under a *projection* base is read; the `she → she'd` copy is a completion of a different trace.

**Where the numbers come from (2026-09-26).** `contraction_pairings.json` was imported from
Unexpected-Keyboard in `f7f77d85` with no generator here: upstream (`migration2/
process_contractions.py`) copied each apostrophe word's frequency from the ORIGINAL UK English
dictionary, and nine pronoun bases (`well wed id hell ill shed shell whore` + `it`) were appended
by hand with a flat `200`. Neither was on today's lexicon scale (`we → we'll` was **252**, a zipf
~7.5 word; the flat 200 promoted `she'll` over `shell` and `who're` over `whore`). Now:

```sh
python3 scripts/extract_apostrophe_words.py --en-pairing-frequencies           # rewrite
python3 scripts/extract_apostrophe_words.py --en-pairing-frequencies --check   # exit 1 on drift
```

fits an **isotonic zipf→byte map on `en_enhanced.json` itself** (98,069 words with a wordfreq
zipf; Spearman 0.9997, **residual 0 on every word** — the lexicon IS a monotone function of
wordfreq 3.1 zipf, ~19 bytes per zipf unit over 4–6.5) and writes each non-possessive variant's
own zipf (apostrophe form, `en`) through it — 80 variants / 93 entries. **Possessives keep the
upstream values** (never promoted, so the value only orders several projections of one base;
10 of their 42 above-margin leads disagree with wordfreq — `ones/one's`, `kings/king's` — which
is why the possessive rule stays). `EXTRA_EN_PAIRINGS` adds `its → it's`, which previously lived
only in `contractions.bin` (no frequency → tail, off-screen). `contractions.bin` does not carry
frequencies and regenerates byte-identical; collision sidecars are unaffected.

**The bin-only gap, swept (2026-09-26).** `loadBinaryContractions` DERIVES a paired base for every
paired display form in the binary (`base = form minus apostrophes`), so a pair can exist at
runtime with no frequency whenever the pairing file lists the variant only under a *different*
base. Sweep of every derived pair: 513 lack a frequency — 510 possessives (out of scope: never
promoted; since 2026-09-26 spliced beside a CONFIDENT rank-0 base without needing a frequency, §6c
rule 2) and three non-possessive
projections, now pinned by `BundledContractionDataTest`:

| pair | listed only under | measured (variant vs base byte) | outcome |
|---|---|---|---|
| `whys → why's` | `why` | 166 vs 157 (zipf 3.01 vs 2.52, lead 9) | **added**; `why's` rank 0 over `whys` |
| `natl → nat'l` | `nat` | 159 vs 158 (near tie) | **added**; `natl` keeps rank 0, `nat'l` at #1 |
| `etoo → eto'o` | `eto` | base not in the lexicon | **moved to REPLACE** — see below |

`etoo` is not an `en_enhanced.json` word, only an injected pseudo-word, so it has no base frequency
and a frequency could only splice `eto'o` BEHIND the raw `etoo` (which would auto-insert). It is now
a REPLACE mapping (2026-09-26): hand-curated `"etoo": "eto'o"` in `contractions_non_paired.json` (no
script generates that file), `contractions.bin` rebuilt with

```sh
D=src/main/assets/dictionaries
python3 scripts/generate_binary_contractions.py $D/contractions_non_paired.json \
    $D/contraction_pairings.json $D/contractions.bin
```

(byte-identical on unchanged inputs — verify with `cmp` before trusting a diff), and the sidecars
re-run (`build_contraction_collisions.py`: unchanged, `etoo` is in no other lexicon; en now counts
107 REPLACE keys). Since `eto'o` is a non-paired VALUE, `loadBinaryContractions` no longer derives an
`etoo` paired base at all; `eto → eto'o` stays a non-projection completion. Swiping `etoo` now shows
`eto'o` in the slot. The pairing file is 1,790 entries.
~~~~

### §6d "Why not the frequency" with the commit (lines 381-385)

~~~~text
- **Why not the frequency.** Before this, EN CTC filed `she'd` under `shed` in the trie
  (max-per-surface — lifting `shed`) while placement compared `she'd`'s PAIRING frequency with
  `shed`'s LEXICON frequency, neither touched by the user word: `shed` stayed the auto-insert, so
  the swipe offer could not include joiner words (commit `8a62400c`). The trie lift is KEPT —
  it makes the trace the user keeps swiping decode to that surface more readily.
~~~~

### §6d CKDT branch before the separate projection (lines 391-396)

~~~~text
- **fr/it cannot regress for anyone without such a word** — the map is empty, rule 0 never
  fires. WITH a user `l'une`, `lune` is kept at #1, never destroyed. The CKDT branch used to be
  worse than that: `CtcAzProjection.projectLexicon` gave the surface's accent-display slot to the
  highest-frequency form, i.e. the user word at 255, so every decoded `lune` was REPLACED. Joiner
  user words are now projected separately (`projectWithoutJoinerDisplay`): they raise the
  surface frequency (max) but own no display entry.
~~~~

### §12 rule 5: the 2026-11-07 / 11-09 / 11-19 re-keying chronology and its counts (lines 544-575)

~~~~text
5. **A key must be what the decoder SPELLS, accents folded (2026-11-07).** The generator used to
   build keys as `word.replace("'", "")`, keeping accents (`dêtre`); the CTC beam emits a–z, an
   accented key is not injectable, and the reachability filter silently dropped 9,354 fr + ~1,100 it
   elisions (`d'être`, `l'été`, `dov'è`) as "dead" — the maintainer found it by failing to swipe
   `d'être`. `rekey_unreachable` now re-keys an unreachable key to `project_az(key)` (Python port of
   `CtcAzProjection`, ß/œ/æ/ø expansions included), or to a word's DISPLAYED form when that
   projection is already a lexicon surface (`dame` → `d'âme`, paired by the ordinal guard).
   Reachable keys (a curated accented display form like `légal`) are never touched, and hyphenated
   values are never re-keyed (hyphen compounds are curated; reviving 1,449 fr of them put
   `d'auteurs-compositeurs-interprètes` at the emit budget). The generator reads the SHIPPED files
   back as input, so a bad run's additions persist until removed by hand. A big "dead"
   count in a regeneration is a bug signal, not cleanup.
   Reachable is not competitive: at the floor (fr 68) `d'être` (`être` 144) still loses its own
   d-e-t-r-e trace to `d'été`/`d'ère`/`dette`. Raising elisions to `freq(base) − margin` was
   measured and NOT shipped — every margin cost real words (15: 6 lost, 50: 1) and
   `CoreImeHygieneDriftTest` pins one injection frequency per lexicon; the patch and numbers wait
   for the maintainer in `docs/eval/2026-11-09-elision-base-frequency.md`. Clear a ranking change
   on the WHOLE corpus: 400 traces showed 0 regressions where 2,179 showed 6.
   **"Emitted" is not "swipeable" (2026-11-09).** `emitted_forms` counts what ANY engine emits,
   so an accented lexicon word whose projection a real word wins (it `cè` → `ce`, 173 vs 85) looks
   reachable but the CTC beam never produces it: `c'è` was unswipeable. Fix by a curated row keyed
   by the winning word (it `ce`/`se`/`ne` → PAIRED). Re-check with: every key either a–z or equal
   to `display_forms(lexicon)[project_az(key)]`. And ASK carries unaccented duplicates
   (`l'etoile`, `l'ame`) that took the projection key first: `rekey_unreachable` now respells a
   held value when hunspell rejects its elided word, EXCEPT a 1990-reform spelling (`reform_fold`:
   `l'ile`, `d'oeil`, `entrainement`, `s'avèrera` — hunspell rejects them, but they are valid and
   the static LM names them, so `StaticLmAssetDriftTest` fails if they go) and `RESPELL_KEEP`
   (fr `email`; the it `attivita` row went 2026-11-18 when it.cklm was rebuilt). Net change: 4 fr + 3 it values.
   Misspelled DISPLAY forms the ASK lists carry (it `qual'è`, `qual'era`, masculine `un'altrettanto`,
   `un'appassionato`, typo bases `un'importate`/`un'insegnate`) are dropped by `MISSPELLED_DISPLAY`
   (2026-11-19) before reachability, from the extraction AND the shipped files read back — deleting
   them from the JSON alone would not survive a regeneration. `ItalianAccentSpellingDriftTest` pins it.
~~~~

### §13 dead data, as resolved (lines 582-591)

~~~~text
## 13. Known dead data — RESOLVED

`contraction_pairings_cleaned.json` (32 entries, 5,177 bytes) had **zero** code references
(verified 2026-08-21 across `src/`, `scripts/`, `tools/`, including the one dynamic route —
`detectAvailableV2Dictionaries` enumerates `assets/dictionaries/` but filters on
`endsWith("_enhanced.bin")`). **DELETED** in `030265ee`. Re-confirmed absent 2026-09-01, and
both contraction gates green after the deletion: `swipe.BundledContractionDataTest` 18/18,
`swipe.ContractionCollisionDataTest` 6/6.

No known dead data remains in `assets/dictionaries/`.
~~~~

### Contraction frequency tables (en count as first written) (lines 606-617)

~~~~text
## Contraction frequency tables (2026-11-25)

`dictionaries/contraction_frequencies_<lang>.json` (alias key → frequency, lexicon scale) is applied by
`CtcContractionKeys.inject`: a new key enters at `max(floor, table)`, a key the lexicon already holds is
RAISED to the table value, never lowered. Shipped: `en` (93 pronoun aliases, `extract_apostrophe_words.py
--en-alias-frequencies`) and `fr` (elisions, `scripts/build_elision_frequencies.py`). Never put these raises
in `en_enhanced.json`: `ContractionOverlay`'s real-word guard reads an alias key's ORDINAL there (junk
alias ≥ 1200 → shown as its contraction); raising `dont` to rank 67 made the bar show `dont`, and the
isotonic fit moved `we'd` behind `wed` (8 red display tests). A swipe replay scores the decoded spelling
and cannot see the display layer: run `CtcContractionDisplayTest` and `PairingBaseFrequenciesTest` too.
Name a new asset `contraction_*`: `generateBinaryDictionaries` turns every other dictionaries/*.json
into a stray `.bin`.
~~~~

### A contraction typed in full: why it broke on the Note10+; the unknown-apostrophe examples (lines 632-659)

~~~~text
Why it broke (Note10+ en + fr secondary): `WordPredictor.autoCorrect` checks the typed word against
the dictionaries, which store the elision apostrophe-free, so `c'est` went to the sweep, whose best
candidate was the English list entry `cest` (the en list held `cest` until 2026-12-01 and still holds `jai`; collisions_fr.json).
With French as the PRIMARY the sweep's alias re-route (`finalizeCorrection`: `cest` → `c'est`) hid
it; the secondary has no alias map (its keys only, `addSecondaryContractionKey`). The French primary
still offered "Add c'est to dictionary?" after the space (`isInDictionary("c'est")` is false for
every language), as did en + it for `l'acqua`. The swipe/selection commit path has skipped
autocorrect for a known contraction since v1.1.87 (`KNOWN CONTRACTION` in `onSuggestionSelected`).
`LearnableWordPolicy` already counted `c'est` through its key, so the word is learned as `c'est`.
A typed form that is not a shipped contraction (`c'esst`, `d'ont`) is not "known"; what happens
to it is the next subsection. Spanish,
Portuguese and the others ship no contraction file (§7), so nothing changes there. Pinned by
`TypedContractionKeptTest` (mock, real typing mappings and dictionaries, cursor-sync harness:
the device re-reads `c'est` as one word after the apostrophe, `synchronizeWithCursor`).

### A typed apostrophe word that is NOT known keeps its apostrophe (2026-12-01)

"Gets no protection" used to mean worse than uncorrected: a contraction of a language that is
not active went to the sweep, whose candidates are apostrophe-free list words, and came back as
a different word. French only: `i'm` → `ibm`, `can't` → `tant`, `don't` → `dont`, `she's` →
`se's`. English only: `c'est` → `best`, `j'ai` → `jai`, `qu'il` → `quill`, `l'homme` → `homme`.
`SpaceCommitResolver.resolve` now asks `autocorrect/TypedApostropheGuard.allows` about the
RESULT: for a typed word with `'`/`’` that is not known, a correction stands only when it is
itself a known contraction/elision of an active language (`dom't` → `don't`, `c'esst` → `c'est`
with French primary, `l'ecole` → `l'école`), or, with English as the typing language
(`shouldAugmentPossessives`, the same gate as the possessive suggestions), the same possessive
with its base corrected (`embeer's` → `ember's`, autocorrect step 1.6). Otherwise the word is
left as typed. Things to know before touching it:
~~~~

## clipboard-panel-architecture

### Edit Mode bullets with their device rounds (r22 to r43): reopen at the top, UI lock, ClipboardEditField, slider, save follow, merge, field height, focus, rotation carry, filter tint, tag panel header, persistent edits (lines 118-151)

~~~~text
- **Reopen at the top (Note10+ r33, 2026-11-29)**: `resetSearchOnShow` without a draft calls `showNewestRow()`: clears focus inside `clipboard_content_scroll` and `scrollTo(0, 0)`. The ScrollView kept its old offset, and a focused row view is kept on screen when rows are inserted above it, so after new copies the pane opened past the newest rows. With a draft the view scrolls to the edited row itself. Tests: `ClipboardTabsAndPaneCloseTest.reopeningThePane…ShowsTheNewestRow` / `…LeavesTheScrollToTheResumedRow`.
- **UI lock**: `onEditModeEntered` callback dims tabs, search, pagination. Other rows' edit pencils are disabled while `isEditing()` (an edit or a resumed draft): `isEnabled`/`isClickable` false, alpha `EDIT_LOCKED_ALPHA` (0.3, the tabs' dim), contentDescription untouched; set in `getView` AFTER `setOnClickListener` (which makes a view clickable again). Saga r33 2026-11-29: they looked enabled and a tap did nothing. Test: `ClipboardEditDraftViewTest.otherRowsEditPencilsAreDisabledWhileAnEditIsActive`.
- **Key routing**: `isClipboardEditMode() → insertToClipboardEdit()` (tab-agnostic — same chain for history, pinned, todos)
- Search mode cleared on enter. Tab switching blocked.
- **Text manipulation**: All methods use `activeEditingEditText` (dynamic property with visibility + windowToken validation + child view fallback) — see `ime-key-routing.md` "ListView Scrap View Architecture"
- **View recycling**: getView() sets up cursor, click listeners, TextWatcher on EVERY call (not just first render). Only the `editingEditText` reference cache is guarded. Order matters: the previous bind's watcher comes off and the caret to restore is read BEFORE `setText` (`ime-key-routing.md` "ListView Scrap View Architecture" diagram); the old order hid every refused save's inline error (`584860d70`).
- **State tracking**: `editingInProgressText` is synced directly in text manipulation methods AND via TextWatcher (belt-and-suspenders). `save_edit()` reads from `editingInProgressText` (not EditText widget).
- **`ClipboardEditField` (2026-11-26)**: the edit field's EditText subclass (`clipboard/ClipboardEditField.kt`, `@SuppressLint("AppCompatCustomView")`: the IME theme is never AppCompat). Three changes from a stock EditText:
  - *Tap at a wrapped line's end*: the platform never maps a tap to a soft-wrapped line's end offset (`Layout.getOffsetForHorizontal` clamps to the last character's start except on the last line), so on a line that ends in a letter (a URL, a long word, CJK) a tap at the end landed BEFORE the last character. `getOffsetForPosition` applies `SoftWrapTap` (pure): a tap past the last character's midpoint goes to the line's end offset. TextView still draws that caret at the next line's start (no caret affinity; same logical position). Unchanged: the last line, lines ending in whitespace / a break, a line end whose last character runs against the paragraph, and caret / handle DRAGS (package-private `getOffsetAtCoordinate`). Tests: `SoftWrapTapTest`, `ClipboardSoftWrapEditTest` (instrumented).
  - *Caret tracking*: `selectionListener` reports every selection change; it becomes `editingCursorPosition`, so a row re-bind (a refused save showing why, a page move, a load landing mid-edit) keeps the caret where the user tapped instead of where the keyboard last moved it. Test: `ClipboardEditCaretTrackingTest`.
  - *Text toolbar routing*: `onTextContextMenuItem` offers Cut / Copy / Paste (and paste as plain text) to `textMenuHandler` first → the view's `cutFromEditText` / `copyFromEditText` (then the selection collapses to its end, as the platform's copy does) / `pasteToEditText`. The platform's own versions skipped the #156 private-entry confirmation and the undo history. The cut / copied fragment stays on Android's clipboard after Save (below). Select all, Share and the text classifier's actions stay the platform's. TODO in code: Share on a private entry still reaches the share sheet unasked. Test: `ClipboardEditCutFollowTest`.
- **Arrow keys and the cursor slider (2026-11-26)**: `KeyEventHandler.handleSlider` maps a slider to an arrow by its repeat's SIGN as well as its kind (a slide is one slider key for its whole length; Pointers sends a negative repeat when the finger turns back; a zero repeat moves nothing), then `dispatchKeyToEditText` moves: left / right one code point (`ClipboardEditCaret`, a surrogate pair whole), up / down one VISUAL line via `Selection.moveUp/moveDown` over the field's Layout (what an app's EditText does); the old logical-line code (only `\n`) is the fallback for a field with no layout. Home / End go to the VISUAL line's ends and Document Start / End to the entry's (D7, 2026-12-01: `ClipboardEditLineJump`, `ime-key-routing.md` "Edit Mode"). Tests: `ClipboardEditLineJumpTest`, `ClipboardSoftWrapEditTest.homeAndEndGoToTheEndsOfTheVisualLine`, `KeyEventHandlerSliderTest`, `ClipboardEditCaretTest`, `ClipboardSoftWrapEditTest.upAndDownMoveOneVisualLine`.
- **Save follows to Android's clipboard (`EditedClipFollow`, 2026-11-23/24/26)**: the paste key / paste short swipe paste ANDROID's clipboard, so a saved History edit is put there too when the clip is "the clipping the user is working with": the row's text as opened (as is, or in its stored URL-cleaned / trimmed form), or an EMPTY clipboard (one clipping edited or cleaned; the hourly auto-clear). Never followed: Pinned / To-dos (copies), private rows, an old row's edit, a clip another app put there, and a fragment the editor itself cut or copied — maintainer decision 2026-11-26: "anything cut or copied appears above the entry being edited", so the fragment is captured as a History row above the entry, stays the clip, and Save leaves it (a day-long rule from `c9d61bcdd` that let Save replace it was removed). Tests: `EditedClipFollowTest` (pure), `ClipboardEditCutFollowTest` (mock, real view + service), `EditedClipPasteInstrumentedTest`.
- **Save into another History row's text merges (maintainer decision 2026-11-26)**: `editEntryContent` (the inline editor) on History calls `ClipboardDatabase.updateHistoryEntryContentMerging`: when another History row holds the new text (`ClipboardEditPolicy.duplicateAction` = MERGE: History, a text row), the edited row is deleted and the existing row moves to the top as a fresh copy would (timestamp now, expiry from `freshExpiryTimestamp()`, privacy OR'ed, provenance the edited row's), no error. The follow then works as usual (the edited row was the clip or the clipboard is empty → the merged text goes there; the existing row as the clip already holds it). Pinned / To-dos still return DuplicateConflict (curated copies: tags, drag order, status) and show `clipboard_edit_duplicate`; Clean (`editEntryFollowingClipboard(…, mergeHistoryDuplicate = false)`) still counts a duplicate as failed. Device check (Note10+, r22): the maintainer's dead checkmark was exactly this hidden duplicate refusal. Tests: `ClipboardEditMergePolicyTest`, `ClipboardEditMergeTest`, `ClipboardDatabaseTest` (instrumented).
- **Every edit field fits the pane (Note10+ r33, 2026-11-29)**: `fitEditFieldHeight` caps single-page fields like paged ones (`maxHeight` = viewport − the field's top margin; paged also − the pager row); the 50-line `maxLines` cap applies only before the pane is laid out. A ~7,900-char row under the paging threshold opened taller than the pane: the caret scroll took the row top (✓ / ✕ / trash in the button column) out of view and drags inside the scrollable field never scrolled the pane back. A fitting field is aligned with the viewport bottom on focus, so the row top stays visible and the field scrolls its own text to the caret. Test: `ClipboardPagedEditViewTest.aLongSinglePageFieldIsCappedToThePaneSoItsButtonsStayReachable`.
- **The controls above the field (r34, 2026-11-29)**: the field's focus scroll brings only the FIELD into view; the button column starts 7 dp above it (field top margin 14 dp), so a reopened draft showed ✓ / ✕ partly under the pane header. The posted focus block now calls `revealEditControls(row)` for every edit (was `revealEditPager`, paged only): scrolls up to the higher of the pager (when visible) and `clipboard_entry_edit_buttons`. The field cap leaves exactly that top margin, so the field and its caret still fit. Test: `ClipboardPagedEditViewTest.afterFocusThePaneIsScrolledBackSoSaveAndCancelAreVisible`.
- **Focus and long entries (2026-10-25)**: getView posts `requestFocus()` on the visible edit field. TextView draws its caret and scrolls it into view (bringPointIntoView → requestRectangleOnScreen → the pane's ScrollView) only while focused; unfocused, an entry taller than the pane put the caret, and every typed character, out of sight. View focus inside the IME window never takes window focus from the app. Never let a FOCUSABLE popup open from the field: `inputType="none"` is the attribute's unset value (EditText stays TYPE_CLASS_TEXT with suggestions), and tapping a spell-checker-underlined word opened the focusable SuggestionsPopupWindow, the app lost window focus and hid the keyboard (same mechanism as `ImeDialogWindowPolicy`). Tests: `ClipboardHistoryViewStateGuardsTest` (mock), `ClipboardLongEntryEditTest` (instrumented).

- **Search and filters across a rotation (Pixel r34, 2026-11-29)**: a rotation is a close (`resetSearchOnHide`) + reopen (`resetSearchOnShow`); the reopen used to start fresh (empty box, History, default filters) while the draft beside it came back. `ClipboardRotationCarry` (pure, service-scoped in the manager like the draft keeper) takes `ClipboardPaneViewState` (tab, box text, search mode, regex, `ClipboardListFilters` from `ClipboardHistoryView.filterState()`) at a close whose orientation differs from the one the pane opened in, and the reopen within `RotationShowGuard.WINDOW_MS` puts it back after `setTab` (`restoreFilters`, `setSearchText`). No service signal is used (the pane has none); any close + reopen in one orientation still starts fresh. Search mode returns only without a draft. Tests: `ClipboardRotationCarryTest` (pure), `ClipboardTabsAndPaneCloseTest.aRotationKeeps…`.
  - **Every reopen in the rotation's window (Pixel / Note10+ r35, 2026-11-30)**: in Chrome the pane stays open through the rotation's reset, Chrome hides the keyboard (the system close, `resetContentPaneState` → `closeCurrentPaneRoutingState(byUser = false)` → `resetSearchOnHide(byUser = false)`), the show guard brings it back and `RotationPaneRestore` reopens the pane through the SWITCH_CLIPBOARD opener, whose own routing clear called `resetSearchOnHide()` on the already-closed pane — and that dropped the carry before `resetSearchOnShow` could take it (History, empty box, `Results: 5639`). Now a close of a pane that is not open is a no-op for the carry; a rotation's close starts a window (`RotationShowGuard.WINDOW_MS`) in which every reopen gets the state back and every further SYSTEM close re-takes what the pane shows; the user's close (`byUser = true`: the close button, the clipboard key, another pane) ends it. `KeyboardReceiver.closeCurrentPaneRoutingState(byUser)` defaults to true; only `resetContentPaneState` passes false. Tests: `ClipboardRotationCarryTest.theOpenersCloseOfAClosedPaneKeepsTheCarry` / `everySystemReopenWithinTheRotationsWindowGetsTheStateBack` / `theUsersCloseOrTheWindowsEndStopsTheRotationsCarry`, `ClipboardTabsAndPaneCloseTest.aRotationsStateSurvivesTheOpenersCloseAndEveryReopenInItsWindow`, `KeyboardReceiverPaneHostTest.theInputViewsFinishClosesTheClipboardPaneAsTheSystem`.
  - **Rotations the pane stays open through (Saga .83 r39, 2026-11-30)**: most rotations do NOT close the pane, so the carry's "opened in" orientation went stale and a later Chrome hide in that orientation (outside the first window) dropped the state. `CleverKeysService.onConfigurationChanged` (rotation branch, before super) calls `ClipboardManager.onOrientationChanged` → `ClipboardRotationCarry.onRotated`: an open pane takes the new orientation and a system close within `WINDOW_MS` of it is a rotation's. Tests: `ClipboardRotationCarryTest.aRotationThePaneStaysOpenThrough…`, `ClipboardTabsAndPaneCloseTest.aRotationThePaneStaysOpenThroughStillCarries…`, `RotationUserInputWiringTest.aRotationIsReportedToTheClipboardCarry`.
- **Filter icon tint (r39)**: never use `colorLabelActivated` alone — runtime themes derive it from the label. `ClipboardPaneThemePolicy.filterIconColor` picks activated, then the bar highlight, then fixed accents, the first distinct from the label and readable on the search bar (`colorKey`). **Distinct is judged as drawn (r40)**: `ic_menu_sort_by_size` is a partly transparent PNG (SRC_IN keeps its alpha, ~0.54 Saga / ~0.6 Note10+), so both colours are blended at `FILTER_ICON_ALPHA` over the bar and must differ by `MIN_DRAWN_STEP` (48) on some channel; Aurora / CleverKeys Dark now get #3399FF, Electric Blue amber. The To-dos default status filter (Active only) still counts as a filter (audit D-3: it hides rows); changing that is a maintainer decision.
- **The tag panel borrows the search box (r40)**: `showTagPanel` clears the search, then writes its header ("Tags: <entry>") into the box. It is the ONLY mode that does (edit mode leaves the user's query; dialogs never touch it). `currentViewState` therefore carries an empty box and the panel itself (`ClipboardTagPanelState`: entry content + typed tag); `resetSearchOnShow` reopens it through `reopenTagPanel` (fresh entry from `ClipboardHistoryService.findTaggableEntry`, so the panel never writes a stale tag list back), skipped when a draft resumes or the row is gone. The pagination bar stays hidden while the panel is open (rows load after the reopen). Tests: `ClipboardTabsAndPaneCloseTest.aRotationCarriesTheTagPanel…`, `…TaggedRowIsGone…`, `aTagPanelClosedBeforeTheRotationIsNotCarried`.
- **Inline-field report timing (r39 `oneX`)**: `onEditModeEntered` fires BEFORE `isEditing()` is true (mutual exclusion); the "inline field owns typing" report (drops the app's auto-cap Shift) is `ClipboardHistoryView.onEditFieldOwnsTyping`, called once a new or resumed edit is live. The tag panel reports when it opens.
- **Persistent edits (2026-11-29, maintainer: "it should stay active/in edit mode (including edits) until the user presses x or check")**:
  - *Suspend*: every path that used to cancel an edit because the pane went away — `resetSearchOnHide` (pane close, another pane opening, keyboard hide, app/field switch, the rotation's input restart), `invalidatePane` and `cleanup` (theme rebuild, service shutdown) — calls `ClipboardManager.suspendEditMode()` → `ClipboardHistoryView.suspendEdit()`, which returns a `ClipboardEditDraft` (tab, rowId, text as opened, field text, selection, the live `ClipboardEditPages.Session`, undo history, error) and leaves edit mode WITHOUT `onEditDraftEnded`. The view is then not editing, so `isClipboardEditMode()` is false and typing goes to the app while the draft is dormant. Tab switch (`switchToTab`, locked while editing) and the tag panel still cancel.
  - *Where it lives*: `ClipboardEditDraftKeeper` in the service-scoped `ClipboardManager` (like the selection holder), never on a view. `onEditDraftEnded` (Save, Cancel, delete, a resumed draft's row gone) discards it.
  - *Resume*: `resetSearchOnShow` opens on the draft's tab (before the selection's; a draft on a tab disabled in Settings is dropped), then `resumeEdit(draft)`; `tryResumeDraft` runs when a load of that tab lands (`acceptLoadedHistory`). It finds the row by rowId, else by the opened text (re-inserted row), restores text, caret (`editingCursorPosition`) and a one-shot selection range (`pendingEditSelection`, applied in the posted focus block, so scrap binds never consume it), the same page of a paged edit, undo history; re-locks the chrome via `onEditModeEntered`. The row being edited always passes `applyFilter` (date/size/private-only/status filters cannot hide it; the search box is cleared on show anyway) and the list moves to the page holding it; the bind's `requestFocus` scrolls the pane to it.
  - *Row gone* (deleted, expired, cleared, now media; never pruned by the History limits, see below) → the draft is dropped silently (no new string; logged nowhere user-visible). *Row text changed meanwhile* (matched by rowId) → resumes with `clipboard_edit_changed`: Save stays keyed on the text as opened, so it is refused rather than overwriting; the user can copy their text or cancel. A History save that merges into another row ends the draft like any save.
  - *Row identity in binds*: `isEditingEntry` matches by rowId when both sides have one, else by content (the old content-only match broke a resumed draft whose row's text changed).
  - *Process death* (`ClipboardEditDraftStore`, `noBackupFilesDir/clipboard_edit_draft.bin`): a NON-private draft is written on every suspend (serialised on the main thread, written on a single IO thread, atomic rename) and read at most once per process by the first `current()` that finds no draft in memory. Only tab, rowId, opened text, full edited text and selection are stored; a paged draft is re-split on read and opens on the page holding the caret; undo history is not stored. A PRIVATE (#156) draft is memory-only (writing one deletes any file): a second plain copy outside the DB would outlive the row's own expiry/deletion. `noBackupFilesDir` is outside Android auto-backup/device transfer and the app's Backup & Restore (rows + prefs, never files), so drafts are in no backup. Deleted on Save/Cancel/row gone/tab disabled; a row deleted while the draft sleeps on disk is noticed at the next pane opening. Not covered: edits typed after the last suspend when the process dies with the pane on screen.
  - *The service knows the row (audit 2026-12-02)*: `ClipboardHistoryService.setEditDraftRow(tab, rowId)` is called by the view at `edit_entry` / `tryResumeDraft` and cleared at `cancelEdit` / a resumed draft whose row is gone; a fresh process reads it once from the disk copy's header (`ClipboardEditDraftStore.readRow`, no text read). History pruning keeps that row: `applySizeLimit(max, keepRowId)` (still counts toward the limit) and `applySizeLimitBytes(…, keepRowId)` → `ClipboardSizePolicy.idsOverSizeBudget(…, keepRowId)` (its bytes count first). Before, a capture — a Cut/Copy inside the editor among them — pruned the edited row: the draft was dropped silently at the next opening, or Save failed for good ("changed meanwhile"). Expiry is NOT exempt (Entry Duration is a retention promise). `clearHistory()` and an expiry that removed the draft's History row delete the disk copy at once (`endHistoryEditDraft`), so the edited plaintext never outlives its row; the in-memory copy ends at the next opening. Disabling History does not end a draft (its row stays). Tests: `ClipboardStoredLimitsTest.aDraftsHistoryRowIsKept…`, `…clearingHistoryDeletesAHistoryDraft…`, `…expiringTheDraftsRowDeletesTheDraft`, `ClipboardSizeBudgetTest.theEditedRowStays…`.
  - *Trash in edit mode*: `delete_entry` deletes the EDITED row (by `isEditingEntry`), never `paginatedHistory[pos]`: the button's bound position named the Cut fragment's new row once the list reloaded. Test: `ClipboardHistoryViewStateGuardsTest.deleteWhileEditing_deletesTheEditedRowEvenAfterTheListShifted`.
  - Tests: `ClipboardEditDraftTest` (pure), `ClipboardEditDraftViewTest` (mock, real view + adapter), `ClipboardTabsAndPaneCloseTest` (manager), `ClipboardLongEntryEditTest.aSuspendedEditResumesInARecreatedViewWithItsSelectionAndFocus` (instrumented).
~~~~

### Tag Mode: search row and panel order (r43) (lines 173-179)

~~~~text
- **Search row while open (r43)**: the box holds the panel's header, not a query: the clear (X) and
  regex toggle stay hidden (`updateSearchClearVisibility` checks `tagMode`) and taps on the box, the X
  and the toggle are ignored (`onSearchBoxTapped` / `onSearchClearTapped` / `onRegexToggleTapped`).
- **Panel order (r43, landscape)**: input row first (field + Add + close, `INPUT_ROW_MIN_DP` 48dp),
  then the error line, the entry preview and the chips: the 252-324 px landscape pane showed only the
  first row. Tests: `ClipboardTabsAndPaneCloseTest.theTagPanelsHeaderShowsNoClearOrRegexButtonAndIsNoQuery`,
  `theTagPanelPutsItsInputRowFirstForTheShortLandscapePane`.
~~~~

### Filter icon tint as first written; Action Feedback (lines 282-290)

~~~~text
- Filter icon tint: `R.attr.colorLabelActivated` when active, `R.attr.colorLabel` when default

## Action Feedback

- **Tab icon pulse**: When pinning or adding to todos from another tab, the target tab icon
  pulses (scale 1.0→1.5→1.0 over 350ms) via `onItemAddedToTab` callback
- Callback set in `ClipboardManager` on `clipboardHistoryView.onItemAddedToTab`
- No text/toasts — Toasts are invisible in IME context (render behind keyboard panel)
- Duplicate detection: `addToTodo()` returns Boolean, no pulse on duplicate (already exists)
~~~~

### Todo Status System, Tag System and Common Gotchas as they stood (lines 311-343)

~~~~text
## Todo Status System

Three states cycle: `active` → `planned` → `completed` → `active`

| Status | Visual | Alpha |
|--------|--------|-------|
| active | (no prefix) | 1.0 |
| planned | `[plan] ` prefix | 0.7 |
| completed | `[done] ` prefix + strikethrough | 0.4 |

Done button toggles between active ↔ completed directly.
Status button cycles through all three states.

## Tag System

- Tags stored as JSON array in TEXT column: `["tag1","tag2"]`
- Operations via `ClipboardHistoryService`: `setPinnedTags()`, `setTodoTags()`, `getAllPinnedTags()`, `getAllTodoTags()`
- Tag chips use `FlowLayout` (custom ViewGroup) for horizontal wrapping
- Current tags shown as removable chips (tap × to remove)
- Suggestion chips show unused tags from other entries (tap + to add)
- New tag input at bottom with Add button

## Common Gotchas

- **COPY semantics**: Pinning/todoing copies the entry (independent from history). Changes to one don't affect the other.
- **Content-based identity**: Edit/expand states track by content string, not list position. Position changes when entries are added/deleted/filtered.
- **Async loading**: `loadDataAsync()` cancels previous load job. Rapid tab switches won't cause stale data overwrites.
- **Edit suppression**: `on_clipboard_history_change()` and `onWindowVisibilityChanged()` return early during edit mode to prevent view recreation that would reset the EditText.
- **Non-breaking spaces**: Timestamps use `\u00A0` to prevent wrapping mid-unit (e.g., "2\u00A0min\u00A0ago").
- **View recycling**: `getView()` receives recycled views. Always reset ALL visibility states — never assume a view starts in a particular state.
- **ListView scrap views**: When EditText height changes (e.g., newline inserted), ListView calls `getView()` with invisible scrap views for measurement. NEVER cache references to scrap view widgets without a guard. See `ime-key-routing.md` "ListView Scrap View Architecture" for the required pattern.
- **FTS4**: The project uses FTS4 (not FTS5) because FTS5 is unavailable on all Android builds.
- **IME Toasts invisible**: Android Toasts render behind the keyboard panel (lower Z-order). Use tab icon pulse (`onItemAddedToTab`) or in-view feedback instead. Toasts are OK for non-IME contexts (settings activities).
~~~~

### URL sanitization entry point with line references (lines 346-357)

~~~~text
## URL Sanitization (Chunk 3, v1.4.0+)

Inserted clipboard text is run through a URL sanitizer BEFORE the database write,
at `ClipboardHistoryService.addClip()` line ~288. Sequence is:

```
addClip(rawText)
  ↓ privacy gates (password manager check, IS_SENSITIVE flag)
  ↓ size cap (MAX_CLIP_LEN)
  ↓ _sanitizationConfig.sanitizer().process(text)
  ↓ database.insertEntry()
```
~~~~

### Inline entry editor shortcuts/undo/copy and swipe typing summaries, with device-check status (lines 400-422)

~~~~text
## Inline entry editor: shortcuts, undo history, copy (2026-10-13/15)

While the entry editor is open, Ctrl+V/X/C/A act on it, Ctrl+Z and the undo key undo,
Ctrl+Shift+Z / Ctrl+Y and the redo key redo, and every other shortcut or editing command is
swallowed, never reaching the app behind the panel (`KeyEventHandler.handleInlineShortcut`;
`3439fff0`, `d599f84a`). Undo is the view's own `InlineEditHistory` (pure, bounded 100 steps /
1M chars, one step per typed word, cleared on session start/exit) because every routed edit is
`setText()`, which calls `Editor.forgetUndoRedo()` — any new mutation path in the editor must
record a before/after snapshot or undo skips it. Copy from the editor is an ordinary copy (it
lands in history like a cut; private entries ask first, #156 gate); Share is swallowed in inline
fields. Ctrl+V and the paste key also paste the clip into the search and tag fields. Routing
detail: `ime-key-routing.md` "Shortcuts and paste inside inline fields". Device: Pixel
2026-10-13/14 Ctrl+V in the editor PASS (`build/oct14-pixel/65–67`); Ctrl+Z/Ctrl+Y/Ctrl+C in
the editor not yet device-checked (`memory/todo.md` "Open now").

## Swipe typing in the entry editor, tag entry and search (2026-10-20)

Swiped words go into the active inline field instead of the app behind the panel:
`SuggestionHandler` asks `KeyEventHandler.activeInlineTarget()` and writes through
`ClipboardManager.replaceInInlineField` → `ClipboardHistoryView.replaceEditRange` (editor, one
`InlineEditHistory` step each) or the tag/search setText paths (`setSearchText` is the one
writer of the search query). Bar taps replace the swiped word there; backspace removes it.
Nothing is learned. Full route and rules: `ime-key-routing.md` "Swipe typing into inline fields".
~~~~

### The search box and the editor take typing (r37 wording) (lines 534-542)

~~~~text
## The search box and the editor take typing: no app auto-capitalisation (2026-11-30, r37)

`ClipboardManager.setOnInlineFieldOpened` (wired by `KeyboardReceiver` to
`CleverKeysService.onInlineFieldOpened` → `KeyEventHandler.onInlineFieldOpened`) runs when the search
box is tapped, when a rotation's search is restored (`restoreRotatedViewState`) and when an edit is
started or resumed (`onEditModeEntered`): auto-capitalisation's Shift, computed for the app's caret,
is dropped there. The service also calls it after `reopenRotationPane`. Without it, every rotation
with the search or edit field active typed a capital (`clip` + `x` → `clipX`; Saga .83, Note10+).
Pinned by `InlineFieldAutocapShiftTest`; see `keyboard-tile-and-minimize.md` for the carry half.
~~~~

## clipboard-tag-system

### Storage rationale and the parsing note (lines 16-23)

~~~~text
**Why JSON in TEXT instead of a join table:**
- Typical entry has 0-3 tags; join overhead is disproportionate
- Tags are always read together with the entry (no partial reads)
- Schema simplicity — no migration needed to add tags to todo_entries in V4
- Full-text queries across tags work via SQL `LIKE '%"query"%'` scans (acceptable for small clipboard size)

**Parsing:** `ClipboardEntry.tags: List<String>` is populated by the database layer from the JSON column via a lightweight split (no full JSON parser — tags are whitespace-safe lowercase tokens).

~~~~

### Tag panel layout before the input row moved first (lines 37-57)

~~~~text
## Tag Panel UI (`ClipboardTagDialog.kt`)

Misnomer: the file is named `Dialog` but the object is `ClipboardTagPanel` — it builds an **inline panel**, not an AlertDialog (see `ime-key-routing.md` for why dialogs don't work in IME).

**Entry point:** `ClipboardTagPanel.populate(container, context, service, tab, entry, onTagsChanged, onClose)`

**Layout produced** (programmatic, inside `clipboard_tag_panel_content: LinearLayout`):

```
┌─────────────────────────────────────────────┐
│ Tags: <40-char preview>...        [X close] │
├─────────────────────────────────────────────┤
│ Current tags                                │
│ [tag1 ×] [tag2 ×]                           │  ← FlowLayout (wraps)
├─────────────────────────────────────────────┤
│ Add from existing                           │
│ [+ other] [+ ideas]                         │  ← unused tags from siblings
├─────────────────────────────────────────────┤
│ [ New tag...                    ] [ Add ]   │  ← EditText + button
└─────────────────────────────────────────────┘
```
~~~~

### Key routing integration (lines 66-79)

~~~~text
## Key Routing Integration

The new-tag `EditText` receives typed characters via the IME key-routing chain (see `ime-key-routing.md`):

```
Key press → KeyEventHandler.sendText()
    → recv.isClipboardTagMode()          // from ClipboardManager.tagMode
    → recv.insertToClipboardTag(text)    // delegates to ClipboardManager.insertToTag()
    → et.setText(current + text); et.setSelection(newText.length)
```

**Mandatory:** `inputType = InputType.TYPE_NULL` on the EditText. Without it, Android tries to show its own soft keyboard (which IS us — infinite recursion).

**Tag mode has highest priority** in the routing chain (before edit mode, search mode, emoji/GIF). It's modal — tapping the tag button while in edit mode is blocked by `if (!isEditing())` guards.
~~~~

### Tag filtering with the evaluation snippet (lines 102-118)

~~~~text
## Tag Filtering

Filter dialog (`clipboard_filter_dialog.xml`) shows a checkbox per tag returned from `service.getAllPinnedTags()` or `getAllTodoTags()`. The user selects tags and a Match mode (Any/All).

**Filter evaluation** (in `ClipboardHistoryView.applyFilter`):
```kotlin
if (tagFilter.isNotEmpty()) {
    val entryTags = entry.tags.toSet()
    val match = if (tagMatchAll)
        tagFilter.all { it in entryTags }       // ALL selected tags must be on entry
    else
        tagFilter.any { it in entryTags }       // ANY selected tag is enough
    if (!match) return@filter false
}
```

**Match-mode label UX:** The Switch has NO `showText="true"` — on narrow IME panels the track's minimum width overflows. Instead, a sibling TextView `filter_tags_match_label` shows `"Match: Any"` / `"Match: All"` and is updated via `OnCheckedChangeListener`. See `clipboard-panel-architecture.md` "Common Gotchas" for history.
~~~~

### Common gotchas (lines 137-142)

~~~~text
## Common Gotchas

- **Don't assume FTS:** Tags are NOT indexed by FTS4. Tag searches are linear scans of the tags column — fine for <10k entries, would need a join table if that grew.
- **JSON fragility:** The tags column uses simple JSON array syntax. Don't insert tags containing `"` or `,` — the trim/lowercase guard should prevent this, but explicitly reject them in new UIs.
- **Filter tag set is cached:** `getAllPinnedTags()` / `getAllTodoTags()` scan both tables every call. Rebuild the filter dialog on re-open rather than caching in the Manager.
- **Tag mode blocks tab switching:** When `tagMode == true`, all tab click handlers return early. This is intentional — the tag panel's "Current tags" reflects one entry; switching tabs mid-edit would lose state.
~~~~

## clipboard-todo-system

### Data model snippets, status cycle code, visual rendering as first documented (lines 16-92)

~~~~text
## Data Model

### `TodoEntry.kt` constants

```kotlin
const val STATUS_ACTIVE = "active"
const val STATUS_PLANNED = "planned"
const val STATUS_COMPLETED = "completed"
val VALID_STATUSES = setOf(STATUS_ACTIVE, STATUS_PLANNED, STATUS_COMPLETED)
```

Stored as a TEXT column, not an enum ordinal — forward compat and inspection-friendly via SQL.

### Status derived helpers

```kotlin
val isCompleted: Boolean get() = status == STATUS_COMPLETED
val isPlanned:   Boolean get() = status == STATUS_PLANNED
val isActive:    Boolean get() = status == STATUS_ACTIVE
```

### Display helper

`TodoEntry.getFormattedText()` returns a `SpannableString`:
- `[done] ` prefix (for completed) or `[plan] ` prefix (for planned), no prefix for active
- The prefix is styled with a span so it can be dimmed/tinted differently from the body
- No strikethrough span here — strikethrough is applied on the TextView in `getView()` (keeps the raw string plain for search + filter)

## Status Cycle

### Cycle Button (status icon, row 2)

Cycles through all three states forward:
`active → planned → completed → active`

Implementation in `ClipboardHistoryView.cycleTodoStatus(entry)`:

```kotlin
val next = when (entry.todoStatus) {
    TodoEntry.STATUS_ACTIVE    -> TodoEntry.STATUS_PLANNED
    TodoEntry.STATUS_PLANNED   -> TodoEntry.STATUS_COMPLETED
    TodoEntry.STATUS_COMPLETED -> TodoEntry.STATUS_ACTIVE
    else                       -> TodoEntry.STATUS_ACTIVE
}
service?.setTodoStatus(entry.content, next)
loadDataAsync()
```

The `else` branch defends against unknown status values (e.g., future schema additions).

### Done Button (quick toggle)

The Done button (row 2) toggles directly between `active ↔ completed`, **skipping `planned`**:

```kotlin
val newStatus = if (entry.todoStatus == TodoEntry.STATUS_COMPLETED)
    TodoEntry.STATUS_ACTIVE
else
    TodoEntry.STATUS_COMPLETED
service?.setTodoStatus(entry.content, newStatus)
```

**Rationale:** Users typically want "mark done" as a single tap. Three-state cycling is discoverable but slow for the common case. Two buttons serve two workflows: cycle for triage, done for completion.

## Visual Rendering (in `getView()` for TODOS tab)

| Status | Prefix | Alpha | Strikethrough |
|--------|--------|-------|---------------|
| active | (none) | 1.0 | no |
| planned | `[plan] ` | 0.7 | no |
| completed | `[done] ` | 0.4 | yes |

**Alpha** applied on the whole row view, so the button column dims along with the text — signalling the entry is less actionable.

**Strikethrough** applied via `Paint.STRIKE_THRU_TEXT_FLAG` on the text view's `paintFlags`. Not stored in the data, so re-rendering the entry elsewhere (e.g., history search) shows plain text.

**Prefix color:** styled with a span in `getFormattedText()` using theme attr `colorSubLabel` so it reads as metadata rather than content.
~~~~

### Add-to-todo feedback and filter integration with snippets (lines 94-136)

~~~~text
## Feedback for Add-to-Todo Action

When a user taps "add to todo" from History or Pinned tab, the entry is **not** visually moved to the Todos tab (user stays on their current tab). Feedback comes from the **tab icon pulse** pattern (see `ime-visual-feedback.md`):

```kotlin
// In todo_entry(entry)
val added = service.addToTodo(entry.content, entry.timestamp, ...)
onItemAddedToTab?.invoke(ClipboardTab.TODOS, if (added) 1 else 3)
```

- Single pulse (count=1): first-time add succeeded
- Triple pulse (count=3): duplicate — entry already exists in `todo_entries`

**Service contract:** `ClipboardHistoryService.addToTodo()` returns `Boolean`:
- `true` — new row inserted
- `false` — duplicate (matched by content hash), no DB change

Without this Boolean contract, the view can't distinguish the two cases and would pulse once always.

## Filter Integration

The filter dialog shows a **Status filter** section **only on the TODOS tab**. Three checkboxes:
- [ ] Active
- [ ] Planned
- [ ] Completed

At least one must be checked (Apply button is disabled when all three are unchecked — prevents the empty-result state).

### Filter evaluation in `applyFilter()`

```kotlin
if (statusFilterActive || statusFilterPlanned || statusFilterCompleted) {
    val show = when (entry.todoStatus) {
        TodoEntry.STATUS_ACTIVE    -> statusFilterActive
        TodoEntry.STATUS_PLANNED   -> statusFilterPlanned
        TodoEntry.STATUS_COMPLETED -> statusFilterCompleted
        else                       -> statusFilterActive  // unknown status treated as active
    }
    if (!show) return@filter false
}
```

**Default filter state:** on first open only **Active** is checked — planned and completed todos are hidden until the user widens the filter in the dialog (active-first UX; the state also resets to active-only on every tab switch via `setTab`). Because that default HIDES data, `hasActiveFilters()` reports the status filter as active whenever any of the three statuses is unchecked — including the default — so the filter icon in the search bar is tinted on the TODOS tab by default (audit D-3: the icon must never claim "no filters" while rows are being hidden).
~~~~

### Common gotchas (lines 165-171)

~~~~text
## Common Gotchas

- **Done button vs Status button confusion:** Both rely on `entry.todoStatus`, but Done is a toggle (binary) and Status cycles (ternary). Users often tap wrong first; that's fine — another tap fixes it. Don't consolidate them.
- **`setTodoStatus()` uses content as key:** Like tags, status mutations key on content. If two todos have identical content (shouldn't happen post-dedup in `addToTodo`), both rows change. Dedup at add-time prevents this.
- **`loadDataAsync()` after status change:** Required to pick up the new status and re-filter. The callback chain (`applyFilter(resetView=false)`) preserves page + expand state so the user's place is kept.
- **Strikethrough is view-only:** Clipboard search / FTS match content without `[done] ` prefix. Don't add the prefix to indexed content — it'd break text searches.
- **Expand state survives status change:** Expand map is keyed by timestamp, so toggling status on an expanded entry keeps it expanded after reload.
~~~~

## dictionary-pipeline

### What the app does not load; the contractions_en / non_paired note (lines 31-41)

~~~~text
### What the App Does NOT Load
| File | Status | Notes |
|------|--------|-------|
| `en_enhanced.txt` | Deleted | V1 word list. DELETED 2026-07-03 (was never loaded at runtime). |
| ~~`contraction_pairings_cleaned.json`~~ | Deleted | Cleaned subset, never referenced in code. DELETED (`030265ee`); absence re-confirmed 2026-09-01. |

`contractions_en.json` IS loaded (`ContractionManager.loadLanguageContractions("en")`, the tap
path's alias set) and is NOT a mirror of `contractions_non_paired.json`: 119 vs 120 keys at HEAD
(2026-10-23). `lets` is only in `contractions_en.json` (tap alias `lets` + space → `let's`; PAIRED
for swipe since 2026-10-07), `etoo` and `high-falutin` only in `non_paired`. See
`contraction-system.md` §6c.7 before touching either.
~~~~

### One-letter words and curation-file parsing (lines 87-87)

~~~~text
One-letter words survive only by carryover (`len(w)==1` keeps a word only if already shipped), so no non-en dictionary has any (it `è`, fr `à`, es `y`); adding them is a maintainer decision (it attempt failed the tap gate, `docs/eval/2026-11-19-italian-accent-spellings.md`). Curation files accept accented Latin since 2026-11-19 and refuse a malformed line (they used to skip it silently).
~~~~

### Rebuild Contractions command (lines 109-115)

~~~~text
### Rebuild Contractions
```bash
python3 generate_binary_contractions.py \
  ../src/main/assets/dictionaries/contractions_non_paired.json \
  ../src/main/assets/dictionaries/contraction_pairings.json \
  ../src/main/assets/dictionaries/contractions.bin
```
~~~~

### Contraction System overview and the old Modifying the English Dictionary steps (lines 144-173)

~~~~text
## Contraction System

### How It Works
1. **Load**: `ContractionManager.loadMappings()` loads `contractions.bin` (or JSON fallback)
2. **Decode**: CTC and geometric decode letter-only surfaces, then apply their canonical display overlays.
3. **Present**: `SuggestionHandler` preserves paired collisions and confidence-sensitive possessive ordering; there is no unconditional +1000 swipe contraction boost. See `contraction-system.md` before modifying these rules.
4. **Per-language**: `loadLanguageContractions(langCode)` adds language-specific mappings (fr, it, etc.)

### Contraction Files Explained
- **`contractions_non_paired.json`** (119 entries): Direct mappings where the apostrophe-free form is NOT a real word. `dont→don't`, `cant→can't`, `im→i'm`
- **`contraction_pairings.json`** (10,637 lines): Mappings where the base IS a real word. `well→we'll`, `shell→she'll`. Includes every possessive (`aaron→aaron's`).
- ~~**`contraction_pairings_cleaned.json`**~~: real contractions only, no possessives. Never loaded; DELETED (`030265ee`).

### Adding a Contraction
1. Add to `contractions_non_paired.json` (swipe REPLACE set). Add it to `contractions_en.json`
   too only when the tap path should alias it; the two files differ by design (Pitfall 3)
2. Rebuild binary: `python3 generate_binary_contractions.py ...`
3. Copy `contractions.bin` to assets

## Modifying the English Dictionary

### Adding Words
1. Add to `scripts/dictionaries/en/en_words.txt` (sorted alphabetically)
2. Rebuild: `python3 build_dictionary.py --lang en --input dictionaries/en/en_words.txt --output ../src/main/assets/dictionaries/en_enhanced.bin --use-wordfreq`
3. Verify word count matches

### Removing Words (Misspellings, Offensive)
1. Remove from `scripts/dictionaries/en/en_words.txt`
2. Rebuild binary (same command as above)
3. Document removals in commit message and spec
~~~~

### Bundled word counts and their history (lines 196-202)

~~~~text

### Bundled in App
en (98,098 since 2026-12-01; 98,099 since 2026-11-29; was 98,140), es (50k), fr/de/it/pt/sv (40k each) — dictionaries only (prefix
boosts are dead; see Pitfalls). Note: 98,140 is the dictionary record count
(all distinct, verified); the CTC a–z trie holds 98,122 distinct SURFACES
after the strip-policy dedupe (`CtcBundledLexiconEmitBudgetTest`) — different
numbers measuring different things, both correct.
~~~~

### Runtime policies: terminal offers, two frequency scales (lines 231-241)

~~~~text
- **No dictionary offers in terminal or blind fields** (`fd3eec40`): the exact-add chip and the
  "Add to dictionary?" prompt are suppressed wherever the tracked word cannot be verified
  (`TerminalUtils.editorKind` ≠ TEXT). Termux offered `+foocbar` after a toolbar Ctrl+C.
- **Two frequency scales** (`ee32d912`; CLAUDE.md "tap predictor and swipe lexicon use different
  frequency scales"): the tap predictor loads `en_enhanced.bin` (rank byte, 0 = most common);
  `en_enhanced.json` is the CTC swipe lexicon on a compressed 134..255 scale, and 98,139 of
  98,140 words differ between them (`help`/`hello` are 39 ranks apart, not 20). Any JVM tap
  harness must load the `.bin` through `ShippedTapDictionary`; `ShippedTapDictionaryDriftTest`
  pins fixture == production load and forbids a tap harness built from the JSON. The autocorrect
  constant `DROPPED_DOUBLE_MARGIN_STEPS = 64` (DD-M) was tuned on the `.bin` scale — an M
  measured on the JSON (the first M=32) kept `helo` → `help` on phones.
~~~~

### Common Pitfalls 1-6 (lines 253-265)

~~~~text
## Common Pitfalls

1. **`en_enhanced.txt` is NOT the source of truth** — it's vestigial V1. The real source is `scripts/dictionaries/en/en_words.txt` and the `.bin` is what ships.
2. **`build_langpack.py` requires `--input` or `--dict`** — it cannot generate words from nothing.
3. **`contractions_en.json` and `contractions_non_paired.json` are NOT mirrors** (119 vs 120 keys, 2026-10-23). `en.json` keeps the tap alias `lets` on purpose (`contraction-system.md` §6c.7); `non_paired` carries `etoo` and `high-falutin`. Both load; "sync them" would re-break `lets`.
4. **Prefix boosts are DEAD — do not regenerate them.** Their only consumer (the neural beam search) was deleted with the neural engine on 2026-08-18 (ADR-011); `src/main/assets/prefix_boosts/` no longer exists, and every `boost` flag in `build_all_languages.py` is `False` (2026-09-03) so a bulk rebuild cannot resurrect the tree. `LanguagePackManager` still ACCEPTS a pack-side `prefix_boost.bin` and copies it on import (so old packs install cleanly) but nothing reads it back.
5. **`build_all_languages.py` refuses to regenerate en in bulk runs** — the English dict is frozen at 98,098 words; rebuild it only deliberately via `build_wordlist.py --lang en --write`.
6. **Removing an English word = `en_blocklist.txt` + `build_wordlist.py --lang en --write`** (2026-11-29: `youl`, then a
   41-word junk pass; method, removed list and the borderline words KEPT: `docs/audit/2026-11-29-english-junk-words.md`).
   The build reproduces HEAD exactly except that it re-adds `etoo` (a contraction key, force-kept as `func`),
   which is an injected-only alias by design, so `etoo` is blocklisted too. Diff the json (one line) and the
   CKDT canonical list before committing; copy `en_enhanced.json` to `web_demo/` (byte copy).
   Pinned by `EnglishJunkWordDriftTest` (every blocklisted word absent from bin + json).
~~~~

### Frequency scales (as moved from CLAUDE.md); secondary language accents and learned pairs with every example (lines 399-447)

~~~~text
<!-- moved verbatim from CLAUDE.md on 2026-11-14 -->
## Tap predictor vs swipe lexicon frequency scales

The tap predictor (autocorrect, suggestion bar) loads `en_enhanced.bin` (rank 0..255, full
spread); the CTC swipe lexicon uses `en_enhanced.json` (compressed 134..255). They are NOT
`byte = 255 − rank`: 98,139/98,140 words differ (help 180 vs 218). Autocorrect harnesses that
read the JSON measured the wrong dictionary; DD-M's M=32 failed on the Pixel (2026-10-12).

## Secondary language: accents and learned pairs (r35, 2026-11-30)

- **Accent-free secondary words autocorrect like the primary's.** The primary's sweep reads an accent
  variant as its cheapest edit (`FuzzyPrefixMatcher.ACCENT_VARIANT_COST`, KeyAdjacency puts é on e),
  so es primary corrects `tambien` → `también`; the secondary lexicon reached only step 1's
  exact-spelling bypass, so en+es `tambien` became `ambien` and en+fr `tres` became `trees`.
  `WordPredictor.autoCorrect` step 1.1 (`secondaryAccentTwin`): when the typed word is not a primary
  word and the secondary index files a different spelling under its accent-free key, that spelling
  (the group's most common, not disabled) is the correction. Same length gate as the sweep.
  **Bounded since audit A.2 (2026-11-30):** the twin yields to the primary-only correction (the
  sweep run with `secondaryBypassMargin = Int.MIN_VALUE`) when that is ONE edit from the typed
  word (substitution, insertion, deletion, adjacent swap: `WordPredictor.isOneEditApart`) and MORE
  common (`SECONDARY_ACCENT_TWIN_MARGIN_STEPS` = 0, `secondaryWordYields`; at 64 en+fr `spe` still
  became `spé`, rank 173, over `sep`, en rank 143), or further away and more common by more than
  `SECONDARY_ACCENT_TWIN_FAR_MARGIN_STEPS` = 64 (en+fr `fenetre`'s sweep pick `centre`, en 105,
  two edits, must not beat `fenêtre`, fr 120). The r35 twins lead widely:
  `très` fr 59 vs `trees` en 115, `también` es 60 vs `ambien` en 189. Unbounded (first version, `90fe2306d`), any accent-free spelling of a
  rare secondary word was rewritten: en+fr `thes` → `thés`, `spe` → `spé`, `ote` → `ôte`, en+de
  `hor` → `hör`, `ubt` → `übt`, en+it `ando` → `andò` (7,845 such keys for en+fr, 280 one edit from
  an English word of rank ≤ 110). Kept: `tambien` → `también`, `tres` → `très`, `fenetre` →
  `fenêtre`. Step 1.1 has its own constant: `SecondaryBypassEval` measures step 1 only (its inputs
  are exact secondary words, which step 1 returns before 1.1), so its numbers do not move.
  Pinned over the shipped en/es/fr/de/it `.bin` by `autocorrect/SecondaryAccentAutocorrectTest` (mock).
  Still open (2.1): the reverse gap D13 — a third of common French accent words are not corrected
  for en+fr because the English list holds the bare form (`meme`, `deja`, `apres`), and step 1
  returns first.
- **Learned n-grams are filed by the dictionary that holds their words**
  (`ContextModel.languageFor`, set as `ContextModel.ngramLanguage` = `WordPredictor.ngramLanguageOf`):
  a pair with a secondary-only word and no primary-only word goes to the secondary store (`c'est →
  merci` was `en`), the mirror case to the primary (also fixes pairs typed during Auto-Detect's lag),
  anything else (all words in both or neither, a MIXED pair such as `the → château`) to the active
  next-word language as before. **Membership is rank-aware since audit A.3 (2026-11-30)**
  (`ContextModel.rankedMembership`, `WordPredictor.PAIR_LANGUAGE_MARGIN_STEPS` = 64): a word both
  lists hold belongs only to the one ranking it 64+ byte steps more common, else to neither; an
  apostrophe form is looked up through its apostrophe-free key (`c'est` → `cest`, en 199 vs fr 135),
  `’` read as `'`. So `c'est → très` is French and `merci → beaucoup` too (both were undecided:
  the English list holds `très`, `merci`, `beaucoup`), and `the → fenêtre` is mixed, i.e. the active
  language (`the`: fr rank 88). Pinned by `PairLanguageMembershipTest` (mock). Reads use the same rule over the context words (next-word
  candidates, context boosts, evidence), so French pairs are offered after a French word while
  English is active; rollbacks undo the store the record chose. Tests:
  `ContextModelLanguageTest` (pure), `WordPredictorSecondaryLexiconTest.learnedNgramsAreFiled…`.
~~~~

### Correction origins: the r48 report (lines 449-453)

~~~~text
## Correction origins: no correction into an inactive language (2026-12-02)

r48: with only fr/es/it/pt active, `TEH` + space committed `THE` (the lists hold `the`, rank 64-89).
R2 (dropping the English words) stays rejected; the lists, ranks, swipe lexicons and completions
are unchanged. What changed is only what space may CORRECT TO.
~~~~

### Correction origins: adjudication and counts incl. v1 (lines 472-476)

~~~~text
  English phrases or elisions, it `all` from `all'`). Review of every disagreement:
  `scripts/data/correction-origins-review-2026-12-02.tsv`; adjudication rule: a native reading that
  is rare, regional or fixed-phrase only (fr `if` yew, `are` unit; sv `and` duck) stays tagged when the
  spelling is a frequent English word. Counts: de 856, es 505, fr 655, it 771, pt 1,098, sv 903 tagged
  (v1: 122-194). Review table: `docs/eval/2026-12-02-correction-origins.tsv`.
~~~~

### Cross-language overlap with the options as first listed (lines 511-536)

~~~~text
## Cross-language overlap of the bundled lists (measured 2026-11-30, r37; no data changed)

The Latin lists hold each other's function words: fr ranks `the` 88, `of` 95, `and` 102, `you` 114
(0 = most common … 255); es ranks them 89–119; en ranks `cest` 199, `jai` 165, `très` 204, `bien`
175, `que` 147, `para` 146, `mañana` 209 (`cest` left the English list on 2026-12-01, § Foreign leaks). Of en's 100 most frequent words 75 are in the fr list and
77 in the es list (2 of them in the other list's common band, rank ≤ 64); of fr's top 100, 64 are
in en. Shared words with a rank gap ≥ 64 steps: en/fr 249 clearly English (`the to and of in is
that for you it with this`) and 837 clearly French (`de la le et les est en des un que pas il`);
en/es 212 / 518; en/de 192 / 504; fr/es 110 / 111. Computed by reading the shipped CKDT bins
(format: § Inspect a Binary Dictionary), lowercased, best rank per surface.

Where they come from: `build_wordlist.py` keeps band 1 (rank < `--band`) unless a NEGATIVE fires,
and the foreign-dominance negative only looks at `at_risk` words: length ≥ 3, the TARGET language's
wordfreq zipf < 3.5 and no positive oracle. Web/subtitle text code-switches, so `the`, `and`, `you`
have zipf ≥ 3.5 in French and are never tested; two-letter words (`of`, `to`, `is`) are exempt by
length. Elision keys enter en through English web text (`cest`, `jai`).

Where it bit (option (a) below APPLIED 2026-11-30, audit A.3, see § Secondary language): `ContextModel.languageFor` (e86bf25cb) treated ANY presence as membership, so `the`
counts as French and `the → fenêtre` is filed `fr`, `también → the` `es`. Options, none applied
(maintainer's call): (a) rank-aware membership at filing time: a word belongs to the language that
ranks it ≥ N steps better (N = 64 sorts the lists above as a reader would), no data change;
(b) extend the build's foreign filter to high-zipf foreign function words (compare zipf in the
foreign language against the target's, without the `zc < 3.5` gate, length ≥ 2) and regenerate fr/es/
de/it/pt with an eval (the tap/swipe gates and next-word); (c) both. (a) is local and reversible;
(b) also helps the slates (a French user never needs `the` offered as French) but is a full
dictionary regeneration with eval cost.
~~~~
