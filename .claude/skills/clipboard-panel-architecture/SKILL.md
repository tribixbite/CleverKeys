---
name: clipboard-panel-architecture
description: "Use when working on CleverKeys clipboard tabs, entry rendering, inline editing, selection, pagination, search/filter, or adding clipboard features."
---

# Clipboard Panel Architecture Skill

Use this skill when working on clipboard tabs, entry rendering, inline editing, selection,
pagination, search/filter, or adding new clipboard features. Siblings: `../clipboard-tag-system/SKILL.md`
(tag storage, chips, tag filter), `../clipboard-todo-system/SKILL.md` (status cycle, rendering),
`../ime-key-routing/SKILL.md` (how keys, swipes and shortcuts reach the pane's fields),
`../ime-visual-feedback/SKILL.md` (IME-safe feedback), `../content-pane-layout/SKILL.md` (view hierarchy and pane
switching).

Dated device narratives that used to sit here are in
`docs/history/skills-archive-2026-12-03.md` § clipboard-panel-architecture.

## Key Files

| File | Purpose |
|------|---------|
| `res/layout/clipboard_pane.xml` | Panel layout: search bar, tabs, content area, tag panel, pagination |
| `res/layout/clipboard_history_entry.xml` | Per-entry layout: text, thumbnail, button column (4 rows) |
| `clipboard/ClipboardManager.kt` | Pane-level state (service-scoped): search, tag mode, edit lock UI, tab switching, drafts, selection |
| `clipboard/ClipboardHistoryView.kt` | Entry list: adapter, getView(), inline edit, expand states |
| `clipboard/ClipboardHistoryService.kt` | Singleton data layer: CRUD, history/pinned/todo operations |
| `clipboard/ClipboardDatabase.kt` | SQLite: `DATABASE_VERSION = 5` (v5 = GH #156 private copy: `is_private`, `source_package`; every migration here is CREATE-COPY-DROP-RENAME), FTS4 search (FTS5 is unavailable on Android builds), tag JSON, todo status, media |
| `clipboard/ClipboardEntry.kt` | Entry class: content, timestamp, mimeType, tags, todoStatus |
| `clipboard/ClipboardTagDialog.kt` | `object ClipboardTagPanel`: the inline tag panel (file named Dialog, builds an inline panel) |
| `KeyEventHandler.kt` | Key routing: tag > edit > search priority chain |
| `KeyboardReceiver.kt` | IReceiver implementation delegating to ClipboardManager |

## Panel Layout Structure

```
clipboard_pane.xml (ClipboardPaneLayout: LinearLayout, VERTICAL, match_parent)
| Controls container: search + result rows (vertical narrow, horizontal at ≥720dp)
|
+-- Search bar row (LinearLayout, HORIZONTAL, 40dp, colorKey bg)
|   +-- tab_history (ImageView, 36dp, ic_tab_history)
|   +-- tab_pinned (ImageView, 36dp, ic_tab_pinned)
|   +-- tab_todos (ImageView, 36dp, ic_tab_todos)
|   +-- clipboard_search (TextView, weight=1, "Search...")
|   +-- clipboard_search_clear (ImageButton, 28dp, GONE)
|   +-- clipboard_regex_toggle (TextView, ".*", 28dp, GONE)
|   +-- clipboard_date_filter (ImageButton, 32dp)
|   +-- clipboard_close_button (ImageButton, 32dp)
|
+-- Result row (48dp minimum): [selection count (selection mode)] summary + deletion feedback,
|   |                            pagination controls, Select (GONE in selection mode)
|   +-- Pagination controls are GONE when ≤100 results; feedback is GONE until deletion
+-- Selection bar (48dp, GONE unless selecting): select/deselect-all-matching toggle,
|   clear selection, more actions (⋮), delete selected, exit — 5 × 48dp ImageButtons
|
+-- Divider (View, 1dp, clipboard_divider_color)
|
+-- Content ScrollView (id: clipboard_content_scroll, weight=1)
|   +-- ClipboardHistoryView (NonScrollListView)
|       +-- [entries rendered by ClipboardEntriesAdapter.getView()]
|
+-- Tag panel (id: clipboard_tag_panel, weight=1, GONE)
    +-- Tag panel content (populated programmatically)
```

Pagination lives inside the result row; `ClipboardPaneLayout` uses measured width (not
orientation) to put search/results side by side at ≥720dp, so a short landscape pane (default
120dp) keeps a full entry/action row. Require at least 48dp of entry viewport, not a partly
clipped row. **Content area and tag panel are mutually exclusive**: when the tag panel is
VISIBLE, the content scroll is GONE, and vice versa.

## Entry Layout Structure

```
clipboard_history_entry.xml (LinearLayout, HORIZONTAL)
|
+-- Thumbnail container (FrameLayout, 48dp, GONE for text)
|   +-- thumbnail (ImageView)
|   +-- play_badge (ImageView, GONE)
|
+-- Text content (TextView, style=clipboardEntry, weight=1)
+-- Edit field (`tribixbite.cleverkeys.clipboard.ClipboardEditField`, an EditText subclass, GONE,
|   inputType=textMultiLine|textNoSuggestions; showSoftInputOnFocus=false is set in getView — no
|   public XML attribute)
|
+-- Button column (LinearLayout, VERTICAL, right-aligned)
    +-- Row 1: Primary (expand, edit, paste) — always visible in normal mode
    +-- Row 2: Secondary (pin/unpin/todo/done/status/tags) — shown on expand
    +-- Row 3: Edit buttons (save, cancel) — shown during edit mode
    +-- Row 4: Delete row (delete) — shown during edit mode, isolated
```

## Three Tabs

| Tab | Backing Store | Extra Fields | Actions |
|-----|--------------|--------------|---------|
| HISTORY | `clipboard_history` FTS4 | — | pin, todo, delete (in edit) |
| PINNED | `pinned_entries` | tags (JSON) | unpin, todo, tags |
| TODOS | `todo_entries` | tags (JSON), status | done, status cycle, tags, delete (in edit) |

Tab switching: `ClipboardManager.switchToTab()` → `ClipboardHistoryView.setTab()` → `loadDataAsync()`.
Pinned and Todos are COPY tables: pinning or todoing copies the entry, and changes to one copy do
not affect the other.

## Data Flow

```
User action (tap tab, type search, scroll page)
    ↓
ClipboardManager (state management)
    ↓
ClipboardHistoryView.loadDataAsync()      ← cancels the previous load job
    ↓ (Dispatchers.IO)
ClipboardDatabase.get*Entries()
    ↓ (Dispatchers.Main)
history = entries
applyFilter() → applyPagination() → adapter.notifyDataSetChanged()
    ↓
getView() renders each entry with tab-aware button visibility
```

## Modal Modes (Mutual Exclusion)

The clipboard pane has four mutually exclusive modes.

### 1. Normal Mode (default)
- Entry list visible, search works, tabs switchable
- Tap entry text to expand → shows secondary buttons
- Tap paste/pin/todo/tags buttons for actions

### 2. Edit Mode (per-entry, in ClipboardHistoryView)

Key routing into the field, the Home/End/Document keys, undo and shortcuts are in
`../ime-key-routing/SKILL.md` (§ Existing Modes Reference, § Shortcuts and paste inside inline fields,
§ Non-text keys behind an inline field). This section is the pane side.

- **State**: `editingOriginalContent: String?` (non-null = active)
- **Enter**: edit button → `edit_entry(pos)`
- **A private field outlives its edit until its row is bound again**: its `textMenuHandler` is bound
  with the privacy it had (`boundPrivate`) and swallows every action once the session is over;
  `cancelEdit()` rebinds at once, Save and Delete wait for the reload (`endEdit(rebindNow)`).
- **Exit**: Save/cancel → `cancelEdit()` / `save_edit()`. These are the ONLY ends of a session,
  plus its row going. Pane close etc. SUSPEND it (Persistent edits below).
- **UI lock**: `onEditModeEntered` dims tabs, search, pagination; search mode is cleared and tab
  switching blocked. Other rows' edit pencils are disabled while `isEditing()` (an edit or a
  resumed draft): `isEnabled`/`isClickable` false, alpha `EDIT_LOCKED_ALPHA` (0.3, the tabs'
  dim), contentDescription untouched; set in `getView` AFTER `setOnClickListener` (which makes a
  view clickable again). Test:
  `ClipboardEditDraftViewTest.otherRowsEditPencilsAreDisabledWhileAnEditIsActive`.
- **Key routing**: `isClipboardEditMode() → insertToClipboardEdit()` (tab-agnostic: same chain
  for history, pinned, todos).
- **View recycling and the scrap view**: every text method uses `activeEditingEditText`; getView
  sets up caret, listeners and TextWatcher on EVERY call and guards only the `editingEditText`
  cache; `editingInProgressText` is synced directly as well as by the TextWatcher, and
  `save_edit()` reads it, not the widget. The required bind order and why:
  `../ime-key-routing/SKILL.md` § ListView Scrap View Architecture.
- **Reopen at the top**: `resetSearchOnShow` without a draft calls `showNewestRow()`: clears
  focus inside `clipboard_content_scroll` and `scrollTo(0, 0)` (the ScrollView keeps its old
  offset, and a focused row view is kept on screen when rows are inserted above it). With a
  draft the view scrolls to the edited row itself. Tests:
  `ClipboardTabsAndPaneCloseTest.reopeningThePane…ShowsTheNewestRow` /
  `…LeavesTheScrollToTheResumedRow`.
- **`ClipboardEditField`** (`clipboard/ClipboardEditField.kt`, `@SuppressLint("AppCompatCustomView")`:
  the IME theme is never AppCompat). Three changes from a stock EditText:
  - *Tap at a wrapped line's end*: the platform never maps a tap to a soft-wrapped line's end
    offset (`Layout.getOffsetForHorizontal` clamps to the last character's start except on the
    last line), so on a line that ends in a letter (a URL, a long word, CJK) a tap at the end
    lands BEFORE the last character. `getOffsetForPosition` applies `SoftWrapTap` (pure): a tap
    past the last character's midpoint goes to the line's end offset. TextView still draws that
    caret at the next line's start (no caret affinity; same logical position). Unchanged: the
    last line, lines ending in whitespace / a break, a line end whose last character runs against
    the paragraph, and caret / handle DRAGS (package-private `getOffsetAtCoordinate`). Tests:
    `SoftWrapTapTest`, `ClipboardSoftWrapEditTest` (instrumented).
  - *Caret tracking*: `selectionListener` reports every selection change (a tap, a handle drag,
    a long press, the keyboard's own setText / setSelection); it becomes `editingCursorPosition`,
    so a row re-bind (a refused save showing why, a page move, a load landing mid-edit) keeps
    the caret where the user put it. Ignored outside an edit. Test:
    `ClipboardEditCaretTrackingTest`.
  - *Text toolbar routing*: `onTextContextMenuItem` offers Cut / Copy / Paste (and paste as plain
    text) to `textMenuHandler` first → the view's `cutFromEditText` / `copyFromEditText` (then
    the selection collapses to its end, as the platform's copy does) / `pasteToEditText`. The
    platform's own versions skip the #156 private-entry confirmation and the undo history.
    Select all, Share and the text classifier's actions stay the platform's. TODO in code: Share
    on a private entry still reaches the share sheet unasked. Test: `ClipboardEditCutFollowTest`.
- **Arrow keys and the cursor slider**: `KeyEventHandler.handleSlider` maps a slider to an arrow
  by its repeat's SIGN as well as its kind (a slide is one slider key for its whole length;
  Pointers sends a negative repeat when the finger turns back; a zero repeat moves nothing),
  then `dispatchKeyToEditText` moves: left / right one code point (`ClipboardEditCaret`, a
  surrogate pair whole), up / down one VISUAL line via `Selection.moveUp/moveDown` over the
  field's Layout; the logical-line code (only `\n`) is the fallback for a field with no layout.
  Tests: `ClipboardEditLineJumpTest`, `KeyEventHandlerSliderTest`, `ClipboardEditCaretTest`,
  `ClipboardSoftWrapEditTest.homeAndEndGoToTheEndsOfTheVisualLine` / `.upAndDownMoveOneVisualLine`.
- **Undo, copy and shortcuts**: undo is the view's own `InlineEditHistory` (bounded 100 steps /
  1M chars, one step per typed word); any new mutation path must record a before/after snapshot.
  Copy from the editor is an ordinary copy (it lands in history like a cut; private entries ask
  first, #156 gate).
- **Save follows to Android's clipboard (`EditedClipFollow`)**: the paste key / paste short swipe
  paste ANDROID's clipboard, so a saved History edit is put there too when the clip is "the
  clipping the user is working with": the row's text as opened (as is, or in its stored
  URL-cleaned / trimmed form), or an EMPTY clipboard (one clipping edited or cleaned; the hourly
  auto-clear). Never followed: Pinned / To-dos (copies), private rows, an old row's edit, a clip
  another app put there, and a fragment the editor itself cut or copied (maintainer 2026-11-26:
  "anything cut or copied appears above the entry being edited": the fragment is captured as a
  History row above the entry, stays the clip, and Save leaves it). Tests: `EditedClipFollowTest`
  (pure), `ClipboardEditCutFollowTest` (mock, real view + service),
  `EditedClipPasteInstrumentedTest`.
- **Save into another History row's text merges (maintainer 2026-11-26)**: `editEntryContent` on
  History calls `ClipboardDatabase.updateHistoryEntryContentMerging`: when another History row
  holds the new text (`ClipboardEditPolicy.duplicateAction` = MERGE: History, a text row), the
  edited row is deleted and the existing row moves to the top as a fresh copy would (timestamp
  now, expiry from `freshExpiryTimestamp()`, privacy OR'ed, provenance the edited row's), no
  error. The follow then works as usual. Pinned / To-dos still return DuplicateConflict (curated
  copies: tags, drag order, status) and show `clipboard_edit_duplicate`; Clean
  (`editEntryFollowingClipboard(…, mergeHistoryDuplicate = false)`) still counts a duplicate as
  failed. Tests: `ClipboardEditMergePolicyTest`, `ClipboardEditMergeTest`, `ClipboardDatabaseTest`
  (instrumented).
- **Every edit field fits the pane**: `fitEditFieldHeight` caps single-page fields like paged
  ones (`maxHeight` = viewport − the field's top margin; paged also − the pager row); the 50-line
  `maxLines` cap applies only before the pane is laid out. A fitting field is aligned with the
  viewport bottom on focus, so the row top (✓ / ✕ / trash) stays visible and the field scrolls
  its own text to the caret. Test:
  `ClipboardPagedEditViewTest.aLongSinglePageFieldIsCappedToThePaneSoItsButtonsStayReachable`.
- **The controls above the field**: the field's focus scroll brings only the FIELD into view;
  the button column starts 7 dp above it (field top margin 14 dp). The posted focus block calls
  `revealEditControls(row)` for every edit: scrolls up to the higher of the pager (when visible)
  and `clipboard_entry_edit_buttons`. Test:
  `ClipboardPagedEditViewTest.afterFocusThePaneIsScrolledBackSoSaveAndCancelAreVisible`.
- **Focus and long entries**: getView posts `requestFocus()` on the visible edit field. TextView
  draws its caret and scrolls it into view only while focused; unfocused, an entry taller than
  the pane puts the caret, and every typed character, out of sight. View focus inside the IME
  window never takes window focus from the app. Never let a FOCUSABLE popup open from the field:
  `inputType="none"` is the attribute's unset value (EditText stays TYPE_CLASS_TEXT with
  suggestions), and tapping a spell-checker-underlined word opens the focusable
  SuggestionsPopupWindow, the app loses window focus and hides the keyboard (same mechanism as
  `ImeDialogWindowPolicy`). Tests: `ClipboardHistoryViewStateGuardsTest` (mock),
  `ClipboardLongEntryEditTest` (instrumented).
- **Trash in edit mode**: `delete_entry` deletes the EDITED row (by `isEditingEntry`), never
  `paginatedHistory[pos]` (the bound position can name another row once the list reloaded).
  Test: `ClipboardHistoryViewStateGuardsTest.deleteWhileEditing_deletesTheEditedRowEvenAfterTheListShifted`.

**Persistent edits (2026-11-29, maintainer: "it should stay active/in edit mode (including
edits) until the user presses x or check")**:
- *Suspend*: every path where the pane goes away (`resetSearchOnHide`: pane close, another pane
  opening, keyboard hide, app/field switch, the rotation's input restart; `invalidatePane` and
  `cleanup`: theme rebuild, service shutdown) calls `ClipboardManager.suspendEditMode()` →
  `ClipboardHistoryView.suspendEdit()`, which returns a `ClipboardEditDraft` (tab, rowId, text as
  opened, field text, selection, the live `ClipboardEditPages.Session`, undo history, error) and
  leaves edit mode WITHOUT `onEditDraftEnded`. The view is then not editing, so
  `isClipboardEditMode()` is false and typing goes to the app while the draft is dormant. Tab
  switch (`switchToTab`, locked while editing) and the tag panel still cancel.
- *Where it lives*: `ClipboardEditDraftKeeper` in the service-scoped `ClipboardManager` (like the
  selection holder), never on a view. `onEditDraftEnded` (Save, Cancel, delete, a resumed
  draft's row gone) discards it.
- *Resume*: `resetSearchOnShow` opens on the draft's tab (before the selection's; a draft on a
  tab disabled in Settings is dropped), then `resumeEdit(draft)`; `tryResumeDraft` runs when a
  load of that tab lands (`acceptLoadedHistory`). It finds the row by rowId, else by the opened
  text (re-inserted row), restores text, caret (`editingCursorPosition`) and a one-shot selection
  range (`pendingEditSelection`, applied in the posted focus block, so scrap binds never consume
  it), the same page of a paged edit, undo history; re-locks the chrome via `onEditModeEntered`.
  The row being edited always passes `applyFilter` (date/size/private-only/status filters cannot
  hide it; the search box is cleared on show anyway) and the list moves to the page holding it;
  the bind's `requestFocus` scrolls the pane to it.
- *Row gone* (deleted, expired, cleared, now media; never pruned by the History limits, see
  below) → the draft is dropped silently. *Row text changed meanwhile* (matched by rowId) →
  resumes with `clipboard_edit_changed`: Save stays keyed on the text as opened, so it is refused
  rather than overwriting; the user can copy their text or cancel. A History save that merges
  into another row ends the draft like any save.
- *Row identity in binds*: `isEditingEntry` matches by rowId when both sides have one, else by
  content.
- *Process death* (`ClipboardEditDraftStore`, `noBackupFilesDir/clipboard_edit_draft.bin`): a
  NON-private draft is written on every suspend (serialised on the main thread, written on a
  single IO thread, atomic rename) and read at most once per process by the first `current()`
  that finds no draft in memory. Only tab, rowId, opened text, full edited text and selection are
  stored; a paged draft is re-split on read and opens on the page holding the caret; undo history
  is not stored. A PRIVATE (#156) draft is memory-only (writing one deletes any file): a second
  plain copy outside the DB would outlive the row's own expiry/deletion. `noBackupFilesDir` is
  outside Android auto-backup/device transfer and the app's Backup & Restore (rows + prefs, never
  files), so drafts are in no backup. Deleted on Save/Cancel/row gone/tab disabled; a row deleted
  while the draft sleeps on disk is noticed at the next pane opening. Not covered: edits typed
  after the last suspend when the process dies with the pane on screen.
- *The service knows the row*: `ClipboardHistoryService.setEditDraftRow(tab, rowId)` is called by
  the view at `edit_entry` / `tryResumeDraft` and cleared at `cancelEdit` / a resumed draft whose
  row is gone; a fresh process reads it once from the disk copy's header
  (`ClipboardEditDraftStore.readRow`, no text read). History pruning keeps that row:
  `applySizeLimit(max, keepRowId)` (still counts toward the limit) and
  `applySizeLimitBytes(…, keepRowId)` → `ClipboardSizePolicy.idsOverSizeBudget(…, keepRowId)`
  (its bytes count first); otherwise a capture, a Cut/Copy inside the editor among them, prunes
  the edited row. Expiry is NOT exempt (Entry Duration is a retention promise). `clearHistory()`
  and an expiry that removed the draft's History row delete the disk copy at once
  (`endHistoryEditDraft`), so the edited plaintext never outlives its row; the in-memory copy
  ends at the next opening. Disabling History does not end a draft (its row stays). Tests:
  `ClipboardStoredLimitsTest.aDraftsHistoryRowIsKept…`, `…clearingHistoryDeletesAHistoryDraft…`,
  `…expiringTheDraftsRowDeletesTheDraft`, `ClipboardSizeBudgetTest.theEditedRowStays…`.
- Tests: `ClipboardEditDraftTest` (pure), `ClipboardEditDraftViewTest` (mock, real view +
  adapter), `ClipboardTabsAndPaneCloseTest` (manager),
  `ClipboardLongEntryEditTest.aSuspendedEditResumesInARecreatedViewWithItsSelectionAndFocus`
  (instrumented).

**Paged editing (2026-10-26, todo 22)**: an entry over 20,000 units / 1,000 lines (not
`isEditableInline`) is edited one page at a time. `clipboard/ClipboardEditPages` (pure) splits
pages (line break in the window's last quarter, else whitespace, else the limit; never inside
a surrogate pair or CRLF) and its `Session` keeps the working copy. `editingPages` non-null =
paged; then the field and `editingInProgressText` hold ONLY the current page. Never put the
full text in the field (every keystroke re-sets it). Moves (`editPageNext/Previous/First/
Last`, pager row `clipboard_entry_edit_pager`, long-press = first/last) splice the field's text
in first, re-split only that page, restart the page's undo history and swipe session. Save =
`session.fullText(page)` → ONE `editEntryContent(original, full, tab)`. A row changed meanwhile →
`EditEntryResult.EntryChanged` (UPDATE keyed on the opened content) → `clipboard_edit_changed`,
session kept. Tests: `ClipboardEditPagesTest` (pure), `ClipboardPagedEditViewTest` (mock). Spec:
`docs/specs/clipboard-system.md` "Paged editing of long entries".

### 3. Tag Mode (pane-level, in ClipboardManager)
- **State**: `tagMode: Boolean` + `tagEditText: EditText?`
- **Enter**: tags button → `showTagPanel(entry, tab)`. **Exit**: close → `hideTagPanel()`
- **UI**: content scroll GONE, tag panel VISIBLE (opened scrolled to its top). Panel contents,
  storage and chips: `../clipboard-tag-system/SKILL.md`.
- **Key routing**: `isClipboardTagMode() → insertToClipboardTag()`, highest priority in the chain.
- **The tag panel borrows the search box**: `showTagPanel` clears the search, then writes its
  header ("Tags: <entry>") into the box. It is the ONLY mode that does (edit mode leaves the
  user's query; dialogs never touch it). While open, the clear (X) and regex toggle stay hidden
  (`updateSearchClearVisibility` checks `tagMode`) and taps on the box, the X and the toggle are
  ignored (`onSearchBoxTapped` / `onSearchClearTapped` / `onRegexToggleTapped`). The pagination
  bar stays hidden while the panel is open.
- Tests: `ClipboardTabsAndPaneCloseTest.theTagPanelsHeaderShowsNoClearOrRegexButtonAndIsNoQuery`,
  `theTagPanelPutsItsInputRowFirstForTheShortLandscapePane`.

### 4. Selection Mode (2026-10-07, state in a service-scoped holder)
- **State**: `ClipboardSelectionHolder` (clipboard/ClipboardSelectionHolder.kt), owned by the
  service-lifetime `ClipboardManager` and attached to every inflated view
  (`attachSelectionHolder`). The view's `selection` is a getter onto it. NEVER put selection
  state back on the view: views are recreated on theme change, and the pane closes on
  rotation / keyboard hide / app switch, yet the selection must survive all of them. (After a
  rotation the service reopens the pane it closed, `reopenRotationPane`, so a rotation reads as
  close + reopen: `resetSearchOnHide` then `resetSearchOnShow`.)
- **Enter**: result-row **Select** button → `ClipboardManager.enterSelectionMode()` →
  `startSelection()` (refused during edit or while a bulk action runs). Long-press is NOT the
  entry gesture (it copies to the OS clipboard in normal mode; in selection mode it toggles).
- **Rows**: checkbox `clipboard_entry_select` VISIBLE, all action rows GONE, tint behind
  selected rows; text/thumbnail/checkbox toggle by entry identity (`bindSelectionRow`).
- **Persistence**: survives search/regex/filter/page changes AND pane close/reopen, pane
  switch, keyboard hide, rotation, field/app switch and theme rebuild. `resetSearchOnHide`,
  `cleanup` and `invalidatePane` only `dismissPendingDialog()`; `resetSearchOnShow` reopens on
  the selection's tab. `acceptLoadedHistory(entries, loadedTab)` reconciles only loads of the
  selection's own tab.
- **Ends ONLY on**: Exit selection, a completed bulk action, or its tab being disabled in
  Settings. Clear selection empties it but stays in selection mode. Process death loses it.
- **Model**: `ClipboardSelection` keeps rowId → 64-bit payload version only.
- **Actions**: bar = select-all toggle (every page), clear, ⋮ more (Add to Pinned/Todos, Merge,
  Clean — `ClipboardBulkPlans.actionsFor`), delete, exit. All resolve `selectionSnapshot()` (a
  frozen `ClipboardDeleteSnapshot`) and run through `ClipboardSelectionHolder.runConfirmed` on
  the HOLDER's scope (never `viewScope`): the transaction starts on IO at once and survives a
  pane teardown; success ends selection, failure keeps it. Deletion is confirmed first; database
  row identity/version guards skip new or changed rows, and other-tab copies stay. Service entry
  points: `deleteSnapshot`, `copyEntriesTo` (one transaction), `addMergedClip`, `applyClean`
  (through `editEntryContent`). They run on IO and must not call the view listener directly
  (`loadDataAsync` ignores reloads while an action runs). Text transform: `ClipboardTextCleaner`
  (pure).
- **Dialogs**: all go through `Utils.show_dialog_on_ime`, which is NON-FOCUSABLE
  (`ImeDialogWindowPolicy`). A focusable IME dialog lets Chrome hide the keyboard mid-tap and
  tears the dialog down before its button runs. Never put a dropdown `Spinner` (focusable popup)
  in an IME dialog: use `ImeDialogSpinner`, and declare `android:spinnerMode="dialog"` on it (a
  dropdown spinner's touch-forwarding listener opens the focusable popup on long press /
  press-and-drag even when `performClick` is overridden). The class forces dialog mode, bypasses
  superclass touch handling and uses the framework `android:spinnerStyle` (AppCompat's default
  style is empty under the framework dialog theme, which left it unclickable).
- The bulk result line is kept in `ClipboardManager.lastBulkFeedback` and re-rendered by
  `getClipboardPane`; clear it only via `clearBulkFeedback()` (tab switch, new selection).
- Non-current tab icons are GONE while selecting, which also gives `ClipboardPaneLayout`
  (wide search = 212dp + 36dp per visible tab) room for the 240dp bar beside the results in
  landscape; narrow panes put the bar on its own row.

## Expand/Collapse State

- Tracked by **row id** (`expandedKey`): `expandedStates: MutableMap<Long, Boolean>` (not position, content, or timestamp, which imported rows can share)
- Single tap on text/chevron toggles expansion
- Expanded: up to 20,000 chars / 1,000 lines (maxLines=MAX_VALUE) + secondary buttons, and
  "Showing the first N of M characters…" when that cut the entry. Collapsed: single line, no
  secondary buttons.
- **Rows never bind the full text**: every binding goes through `ClipboardPreviewPolicy.forRow`
  (collapsed / Select mode 300 chars, expanded 20,000). A TextView line-breaks ALL its text even
  with maxLines=1, so 0.5 MB entries froze the main thread ~50 s per bind. Paste/copy/search use
  `entry.content`. Any new row text path must use the preview too. Tests:
  `ClipboardPreviewPolicyTest`, `ClipboardLongEntryPreviewViewTest`.
- Cleared on tab switch, page change, or filter change (`applyFilter(resetView=true)`);
  preserved on data reloads after pin/todo/delete actions (`applyFilter(resetView=false)`).

## Pagination

100 items per page (`ITEMS_PER_PAGE`); the bar shows when `filteredHistory.size > 100`;
`applyPagination()` slices `filteredHistory` at `currentPage`.

## Search and Filter Pipeline

```
searchFilter (String) + regexMode (Boolean) + dateFilter (timestamp + direction)
+ tagFilter (Set<String> + matchAll) + statusFilter (active/planned/completed booleans)
+ sizeFilter (inclusive minimum/maximum payload bytes)
    ↓
applyFilter(resetView=true) — filters full history → filteredHistory, resets page + expand
applyFilter(resetView=false) — refilters but preserves page position + expand states
    ↓
applyPagination(clearExpandedStates) — slices filteredHistory → paginatedHistory
    ↓
adapter.notifyDataSetChanged()
```

Pass `resetView=false` when reloading data after an action (pin, todo, delete), `true` only when
the filter criteria themselves changed. Regex uses `expandGlobShorthand()` for `*`/`?` glob
support.

### Filter Dialog (`clipboard_filter_dialog.xml`)
- Opened via the filter icon in the search bar
- All tabs: size + privacy + date; PINNED adds tags; TODOS adds status + tags
- Size filter: UTF-8 text + thumbnails + saved media bytes, measured off the UI thread
- **Date filter**: Enable toggle + Before/After radio + DatePicker (spinner mode)
- **Status filter** (TODOS) and **tag filter**: `../clipboard-todo-system/SKILL.md` § Filter Integration,
  `../clipboard-tag-system/SKILL.md` § Tag Filtering
- **Filter icon tint**: never `colorLabelActivated` alone (runtime themes derive it from the
  label). `ClipboardPaneThemePolicy.filterIconColor` picks activated, then the bar highlight,
  then fixed accents, the first distinct from the label and readable on the search bar
  (`colorKey`). Distinct is judged as drawn: `ic_menu_sort_by_size` is a partly transparent PNG
  (SRC_IN keeps its alpha), so both colours are blended at `FILTER_ICON_ALPHA` over the bar and
  must differ by `MIN_DRAWN_STEP` (48) on some channel. The To-dos default status filter (Active
  only) counts as a filter (audit D-3: it hides rows); changing that is a maintainer decision.

## Filters persist until the user clears them (2026-11-30, maintainer decision)

`ClipboardHistoryView.setTab` (a tab switch, and the pane reopen, which re-targets the list at its
tab) keeps every filter. Scopes: size, date and private-only are pane-wide; tags are per tab
(`tagFiltersByTab`: the tab left keeps its set, the tab entered gets its own back); the status
filter applies to To-dos only and is never reset. `clearAllFilters` (the dialog's Clear) clears
every tab. A rebuilt pane (theme change: `invalidatePane`, `cleanup`) gets them back through
`ClipboardManager.keptFilters` (`paneFilters` / `restorePaneFilters`, `ClipboardPaneFilters`). In
memory only: not across a process restart. The search TEXT still clears on a manual close.
`resetSearchOnShow` tints the filter icon for the reopened tab. Pinned by
`ClipboardFiltersPersistTest`.

## Search, filters and the tag panel across a rotation

A rotation is a close (`resetSearchOnHide`) + reopen (`resetSearchOnShow`).
`ClipboardRotationCarry` (pure, service-scoped in the manager like the draft keeper) takes
`ClipboardPaneViewState` (tab, box text, search mode, regex, `ClipboardListFilters` from
`ClipboardHistoryView.filterState()`) at a close whose orientation differs from the one the pane
opened in, and the reopen within `RotationShowGuard.WINDOW_MS` puts it back after `setTab`
(`restoreFilters`, `setSearchText`). No service signal is used; any close + reopen in one
orientation still starts fresh. Search mode returns only without a draft.

- **Every reopen in the rotation's window**: a close of a pane that is not open is a no-op for
  the carry (`RotationPaneRestore` reopens the pane through the SWITCH_CLIPBOARD opener, whose
  own routing clear calls `resetSearchOnHide()` on the already-closed pane). A rotation's close starts a window (`RotationShowGuard.WINDOW_MS`) in
  which every reopen gets the state back and every further SYSTEM close re-takes what the pane
  shows; the user's close (`byUser = true`: the close button, the clipboard key, another pane)
  ends it. `KeyboardReceiver.closeCurrentPaneRoutingState(byUser)` defaults to true; only
  `resetContentPaneState` (the system close, e.g. Chrome hiding the keyboard during a rotation)
  passes false.
- **Rotations the pane stays open through**: most rotations do NOT close the pane.
  `CleverKeysService.onConfigurationChanged` (rotation branch, before super) calls
  `ClipboardManager.onOrientationChanged` → `ClipboardRotationCarry.onRotated`: an open pane
  takes the new orientation and a system close within `WINDOW_MS` of it is a rotation's.
- **Tag panel**: `currentViewState` carries an empty box and the panel itself
  (`ClipboardTagPanelState`: entry content + typed tag); `resetSearchOnShow` reopens it through
  `reopenTagPanel` (fresh entry from `ClipboardHistoryService.findTaggableEntry`, so the panel
  never writes a stale tag list back), skipped when a draft resumes or the row is gone.
- Tests: `ClipboardRotationCarryTest` (pure; `theOpenersCloseOfAClosedPaneKeepsTheCarry`,
  `everySystemReopenWithinTheRotationsWindowGetsTheStateBack`,
  `theUsersCloseOrTheWindowsEndStopsTheRotationsCarry`, `aRotationThePaneStaysOpenThrough…`),
  `ClipboardTabsAndPaneCloseTest` (`aRotationKeeps…`,
  `aRotationsStateSurvivesTheOpenersCloseAndEveryReopenInItsWindow`,
  `aRotationThePaneStaysOpenThroughStillCarries…`, `aRotationCarriesTheTagPanel…`,
  `…TaggedRowIsGone…`, `aTagPanelClosedBeforeTheRotationIsNotCarried`),
  `KeyboardReceiverPaneHostTest.theInputViewsFinishClosesTheClipboardPaneAsTheSystem`,
  `RotationUserInputWiringTest.aRotationIsReportedToTheClipboardCarry`. The show-guard half:
  `../keyboard-tile-and-minimize/SKILL.md`.

## The search box and the editor take typing: no app auto-capitalisation (2026-11-30, r37)

`ClipboardManager.setOnInlineFieldOpened` (wired by `KeyboardReceiver` to
`CleverKeysService.onInlineFieldOpened` → `KeyEventHandler.onInlineFieldOpened`) drops
auto-capitalisation's Shift, which was computed for the app's caret. It runs when the search box
is tapped, when a rotation's search is restored (`restoreRotatedViewState`), when the tag panel
opens, and when a new or resumed edit is live (`ClipboardHistoryView.onEditFieldOwnsTyping`; not
`onEditModeEntered`, which fires BEFORE `isEditing()` is true). The service also calls it after
`reopenRotationPane`. The rule itself: `../ime-key-routing/SKILL.md` § Inline fields and
auto-capitalisation. Pinned by `InlineFieldAutocapShiftTest`.

## Action Feedback

- Toasts are invisible in the IME (they render behind the keyboard panel); use in-view feedback
  (`../ime-visual-feedback/SKILL.md`). Toasts are fine in settings activities.
- **Tab icon pulse**: pinning or adding to todos from another tab pulses the target tab icon via
  the view's `onItemAddedToTab` callback (set in `ClipboardManager`): once for a new copy, three
  times for a duplicate (`../clipboard-todo-system/SKILL.md` § Feedback for Add-to-Todo Action).

## Adding New Entry Buttons

1. Add `<View>` in `clipboard_history_entry.xml` inside the appropriate row
2. Add `findViewById` in `ClipboardHistoryView.getView()`
3. Set visibility in the tab-aware `when (currentTab)` block
4. Add click handler with `if (!isEditing())` guard
5. Implement the action (call service method + `loadDataAsync()`)

## Adding New Inline Panels

Follow the tag panel pattern:

1. Add a container in `clipboard_pane.xml` (GONE, weight=1)
2. Add mode state in `ClipboardManager.kt` (boolean + view refs)
3. Add show/hide methods that toggle visibility with content scroll
4. Wire key routing if the panel has text input (see `../ime-key-routing/SKILL.md`)
5. Add callback from `ClipboardHistoryView` to `ClipboardManager`
6. Clean up in `ClipboardManager.cleanup()`

## Common Gotchas

- **Edit suppression**: `on_clipboard_history_change()` and `onWindowVisibilityChanged()` return
  early during edit mode to prevent view recreation that would reset the EditText.
- **Non-breaking spaces**: timestamps use ` ` to prevent wrapping mid-unit ("2 min ago").
- **View recycling**: `getView()` receives recycled views. Always reset ALL visibility states.
  Never cache a reference to a scrap view's widgets without a guard (`../ime-key-routing/SKILL.md`
  § ListView Scrap View Architecture).
- **Row identity**: never track a row by list position (it changes when entries are added,
  deleted or filtered). Expand state keys on the row id, the edited row on rowId/content, the
  selection on rowId.

## URL Sanitization (Chunk 3, v1.4.0+)

Inserted clipboard text is run through a URL sanitizer BEFORE the database write, in
`ClipboardHistoryService.addClip()`: privacy gates (password manager check, IS_SENSITIVE flag) →
size cap → `_sanitizationConfig.sanitizer().process(text)` → insert.

Sanitizer files live in `clipboard/sanitize/`:
- `UrlSanitizer.kt` — provider matching + `process()` + `stripQueryParams()`
- `SanitizationConfig.kt` — toggle resolution + lazy cache + `rebuild()` on settings change
- `RulesetParser.kt` — ClearURLs JSON parser + ruleset merge

Three independent boolean toggles in `Config.kt` ("Chunk 3"), all default OFF:
- `clipboard_sanitize_links_enabled` — bundled `assets/url_rules/clearurls.json`
- `clipboard_embed_enrich_enabled` — bundled `assets/url_rules/embed_enrich.json`
- `clipboard_custom_rules_enabled` (+ `clipboard_custom_rules_uri`) — user-supplied JSON via SAF

NoOpSanitizer is returned when all are off (no asset access). Settings UI broadcasts
`SettingsActivity.ACTION_SANITIZATION_RULES_CHANGED` on any toggle change; ClipboardHistoryService
drops its cached sanitizer in response (`SanitizationConfig.rebuild()`).

When debugging "sanitizer didn't strip my URL", check in order:
1. Is `clipboard_sanitize_links_enabled` true (not just `embed_enrich`)?
2. Is the domain in `assets/url_rules/clearurls.json`? If not, only globalRules apply: only the
   `utm_*`, `fbclid`, `gclid` family is stripped.
3. Is the specific param name in any rule regex for the matched provider? `Regex.matches(name)` is
   case-insensitive but exact-match: `aff_short` doesn't match `aff_request_id`.

See `docs/wiki/specs/clipboard/url-sanitization-spec.md` for the full algorithm + code refs.

## Clear current Android clipboard (#168)

`clear_clipboard` is an opt-in Editing command, separate from the pane’s confirmed
Delete results action. Ordinary keys and custom gestures call
`ClipboardHistoryService.clearSystemClipboard(context)` and show suggestion-bar
feedback. It must bypass inline edit routing and never obtain an InputConnection
or initialize the saved-history singleton. API 28+ clear natively; API 21–27 use
an empty plain-text clip, rejected by the existing ingestion guard. Do not call
`clearHistory()` or remove media for this action. Real clipboard tests belong on
an isolated emulator; preserve the Seeker’s clipboard during UI validation.

## Inline entry editor: shortcuts, undo history, copy (2026-10-13/15)

Canonical text: `../ime-key-routing/SKILL.md` § Shortcuts and paste inside inline fields (Ctrl shortcuts,
the editor's own undo history, swallowed commands) and Edit Mode above (history bounds, copy).
Ctrl+V and the paste key also paste the clip into the search and tag fields; Share is swallowed
in inline fields.

## Swipe typing in the entry editor, tag entry and search (2026-10-20)

Swiped words go into the active inline field, never the app behind the panel, through
`ClipboardManager.replaceInInlineField` → `ClipboardHistoryView.replaceEditRange` (editor, one
`InlineEditHistory` step each) or the tag/search setText paths (`setSearchText` is the one
writer of the search query). Nothing is learned. Full route and rules: `../ime-key-routing/SKILL.md`
§ Swipe typing into inline fields.

## Swipe to delete a row (GH #175 part 2, 2026-10-21)

A horizontal swipe (either direction) on a row in NORMAL mode deletes it from the current tab
only, by the same per-tab path as the edit-mode/media delete button,
`ClipboardHistoryService.removeFromTab(tab, content)` (an extension, so mocked services still
record the per-tab member; history remove / unpin / un-todo; media file removed once no table
references it). The same text on another tab stays (COPY tables). Private entries included.
Every row delete passes the row's id (`removeFromTab(tab, content, rowId)` →
`removeRowById` → `ClipboardDatabase.removeEntryById`): deletes exactly that row, never a
same-content row of the other kind (an image row's content is its file name; old builds made
text rows with that name, and a content-keyed delete took the image and its file, Saga
2026-12-04, `ClipboardRowDeleteIsolationTest`). rowId 0 falls back to the content-keyed members,
which delete one kind only (text rows, or rows naming the target's own media file).
The entry editor's save and Clean go the same way: `editEntryContent(old, new, tab, rowId)` /
`editEntryFollowingClipboard(..., rowId)` → `ClipboardDatabase.update*EntryContent(old, new, rowId)`
write exactly row `rowId`, and only while it is a text row still holding `old` (else
EntryChanged); rowId 0 writes the oldest text row holding `old`. Never a media row, never an
identical sibling (`ClipboardRowEditIsolationTest`, 2026-12-04).
Setting `clipboard_swipe_delete_enabled` (default ON, Clipboard section); off = rows ignore
horizontal swipes.

No row delete (button, editor trash icon, swipe) and no bulk delete empties Android's clipboard
(maintainer D5, 2026-12-01). Only `clear_clipboard` does. Test: `ClipboardServiceHygieneTest`.

- **Gesture** (`ClipboardSwipePolicy` + `ClipboardSwipeTracker`, pure, in
  `clipboard/ClipboardSwipePolicy.kt`): observed in `ClipboardHistoryView.dispatchTouchEvent`
  (sees every event whichever child took DOWN). Nothing happens inside the touch slop. Past it
  the drag is classified ONCE: horizontal only if |dx| > 2·|dy|. Only then does the view send
  the children a CANCEL (no click / long-press fires), call
  `parent.requestDisallowInterceptTouchEvent(true)` and move the row (`translationX`, alpha
  down to 0.2). Vertical drags are never claimed, so the ScrollView scrolls as before. Release
  past 35 % of the row width, or a fling ≥ 800 dp/s in the travel direction, commits;
  otherwise the row springs back (150 ms). A second pointer springs it back. Swipes start only
  when `swipeAllowed`: setting on, not selecting, no row in edit mode, no bulk action running
  (the tag panel hides the list, so no row is reachable there).
- **Pending deletion** (`ClipboardPendingDeletion`, pure state machine, owned by the
  service-scoped `ClipboardManager` and attached to each inflated view via
  `attachPendingDeletion`; never view state). One row at a time, identity = tab + content (the
  per-table delete key). `begin` hides it (applyFilter excludes it from results, count and
  pages; reloads keep it hidden); "Deleted" shows in `clipboard_bulk_feedback` (polite live
  region) with the `clipboard_swipe_undo` button beside Select for `UNDO_WINDOW_MS` = 5 s. Undo
  un-hides; NOTHING is written, so there is no restore path. A failed delete reports RESTORED
  (the entry is still in the database).
- **Commit triggers** (`CommitReason`): TIMEOUT (main-looper timer), NEXT_SWIPE (another row
  swiped: the first commits first), PANE_HIDDEN (`resetSearchOnHide`: pane close, pane switch,
  keyboard hide, rotation's onFinishInputView), PANE_INVALIDATED (`invalidatePane`, `cleanup`),
  TAB_SWITCH (`switchToTab` and `ClipboardHistoryView.setTab`), FILTER_CHANGE
  (`applyFilter(resetView = true)`: search, regex, size/date/private/tag/status filters, clear
  filters), SELECTION (`enterSelectionMode`/`startSelection`), EDIT (`edit_entry`), TAG_PANEL
  (`showTagPanel`), BULK_ACTION (`runBulk`). A page change does NOT commit (the hidden row stays
  hidden). On COMMITTED the view drops the row from its loaded list at once so it cannot flash
  back before the reload the service's change notification triggers.
- **Process death** inside the window loses only the hide: nothing was deleted, the entry stays.
- **Accessibility**: each normal-mode row's text carries a "Delete" custom action (a platform
  `View.AccessibilityDelegate` shared by the list, action id `R.id.clipboard_entry_delete`,
  label `common_delete`; the row's entry is in the text view's tag of the same id, rebound on
  every getView, so recycled rows never act on another entry; host tests inject a mock
  delegate into `deleteActionDelegate` because the stub constructor throws) that runs the
  same deferred path (`deferDelete`). Not `ViewCompat.addAccessibilityAction`: it keeps its
  list in a view tag, which relaxed-mock rows in the host tests return as a bare Object. It is
  NOT gated by the swipe setting (the setting prevents accidental swipes; a custom action is
  deliberate); removed in selection and edit mode.
- **Recycled rows**: `getView` cancels any animation and resets `translationX`/alpha on every
  row except the one being dragged.
- Tests: `ClipboardSwipePolicyTest`, `ClipboardPendingDeletionTest` (pure),
  `ClipboardSwipeDeleteViewTest`, `ClipboardSwipeDeleteManagerTest` (mock). The touch path
  itself (MotionEvent dispatch, VelocityTracker) has no host test; it needs a device check.

## Reorder Pinned / To-dos rows (2026-10-27)

Drag handle `clipboard_entry_drag_handle` (first child of the entry row, `clipboardEntryButton`
style, `ic_drag_handle`) on PINNED/TODOS rows. Full design: `docs/specs/clipboard-system.md`
"Reordering Pinned and To-dos rows".

- **Write path**: `moveEntryTo(entry, targetIndex)` (index in `filteredHistory`) →
  `ClipboardReorderPolicy.neighbours` (the VISIBLE rows around the slot, by `rowId`) →
  `ClipboardHistoryService.moveInTab` → `ClipboardDatabase.moveEntry`, which re-reads the table in
  its transaction and applies `ClipboardReorderPolicy.plan`: one midpoint UPDATE, open ends past
  the table's min/max, renumber 1.0… when the gap ≤ `MIN_GAP` (1e-6), on duplicates or non-finite
  positions; stale requests refused. Then the view reorders `history` locally (no flash) and the
  change notification reloads. Only `position` is written; status/tags untouched.
- **Availability** (`reorderAvailability()`): HIDDEN on History, in Select mode, while editing,
  during a bulk action; FILTERED (handle alpha 0.3, touch → `onReorderUnavailable` → manager's
  `showReorderUnavailableHint`, cleared by `updateResultSummary` once no longer FILTERED) with a
  search or date/size/private/tag filter. The To-dos STATUS filter does not count. Any new filter
  must be added to `hasNonStatusFilter()`.
- **Gesture**: `handleReorderTouch` runs FIRST in `dispatchTouchEvent`; a DOWN on the handle
  (±10dp, full row height) owns the whole gesture, so the swipe tracker, clicks and long-press
  never see it. Row offset `dragOffset` (half a row past either list end, else the end slots are
  unreachable), drop slot `dropIndex`, line drawn in `dispatchDraw`, edge auto-scroll of the
  parent ScrollView via `postOnAnimation` (bands shrink to a third of a viewport shorter than two
  bands, i.e. the landscape pane). `applyPagination` and detach cancel a drag (rows are
  rebound); `getView` resets `translationY/Z` on every row but the dragged one.
- **TalkBack**: one shared `RowActionDelegate` reads two tags, `R.id.clipboard_entry_delete`
  (Delete) and `R.id.clipboard_entry_drag_handle` (moves, also on the handle). Actions come from
  `rowAccessibilityActions(host)`, testable without the stub `AccessibilityNodeInfo`.
- Tests: `ClipboardReorderPolicyTest` (pure), `ClipboardReorderViewTest` (mock),
  `ClipboardReorderDatabaseTest` (instrumented).

<!-- moved verbatim from CLAUDE.md on 2026-11-14 -->
## Large commits and batch edits (2026-10-25)

One `commitText` crosses binder as UTF-8 in a ONE-WAY transaction limited to half of the ~1 MB
buffer, so a 524,000-char paste failed with FAILED BINDER TRANSACTION and returned false,
silently. `LargeTextCommit` sends chunks of 192 KiB WIRE BYTES (not chars) in one batch edit.
Chrome never answers `getTextBeforeCursor` inside a batch edit (each call hit the 2 s timeout):
never read back between chunks; retry a refused chunk in place and report an incomplete paste.
Paste time is Chrome's, not IPC (2026-10-26): every `\n` becomes its own edit (13,100 lines ≈
340 s at any chunk size) and each commit re-lays out the field, so fewer chunks help only
newline-free text. Time pastes by `input` events over CDP, never by eye.

## Size guards on read, import and URI capture (2026-11-28)

Spec: `docs/specs/clipboard-system.md` "Oversized rows, text-URI clips, media sweep and backup gaps".
- Every reader selects large columns through `CASE WHEN <row fits>` (`MAX_READ_ROW_BYTES`): an
  oversized row is NULL and left out, never a thrown CursorWindow read that cuts the list. A new
  query over clipboard content must use the same guard.
- Imports skip entries over `MAX_STORED_ITEM_BYTES` / `MAX_STORED_TAGS_BYTES` and count them.
- A `content://` text clip over the item cap is refused with the size message, never truncated
  (`readTextFromUri` → `UriText.TooLarge`).
- `getReferencedMediaPaths` null = read failed: never run an orphan sweep on it.
