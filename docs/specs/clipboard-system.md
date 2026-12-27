# Clipboard System Specification

## Feature Overview
**Feature Name**: Clipboard System (History + Pinned + Todos + Media)
**Priority**: P0
**Status**: Complete (v5 — `DATABASE_VERSION = 5`, `ClipboardDatabase.kt:2473`)
**Target Version**: v1.3.0

### Summary
Three-tab clipboard pane inside the IME with FTS4-powered search, tag-based filtering, per-entry todo workflow, inline editing, and media (images/video/PDF) support via content URI streaming.

### Motivation
Replace the legacy `clipboard_history` single-list with a triage-capable system:
- **History**: ephemeral, auto-captured, capped
- **Pinned**: curated reference copies, tagged
- **Todos**: actionable copies with status lifecycle (active / planned / completed)

Additionally, support non-text clipboard content (images, videos, GIFs, PDFs) and bypass Android's ~1MB Binder IPC limit for large text via `ContentResolver.openInputStream()`.

## Requirements

### Functional Requirements

1. **FR-1**: Capture system clipboard changes via `ClipboardManager.OnPrimaryClipChangedListener`
2. **FR-2**: Support text AND media content (`image/*`, `video/*`, `application/pdf`, `application/*`)
3. **FR-3**: Three tabs (HISTORY, PINNED, TODOS) with independent storage
4. **FR-4**: Per-entry actions: paste, pin, add-to-todo, edit, delete, tag, toggle status
5. **FR-5**: FTS4 full-text search (HISTORY) + regex mode via `.*` toggle
6. **FR-6**: Tag-based filtering (Any/All match modes) on Pinned + Todos
7. **FR-7**: Date-range filter on all tabs (Before/After)
8. **FR-8**: Status filter on Todos tab (Active/Planned/Completed)
9. **FR-9**: 100-item pagination when `filteredHistory.size > 100`
10. **FR-10**: Inline edit mode per entry with save/cancel/delete
11. **FR-11**: Inline tag panel for Pinned/Todos entries
12. **FR-12**: Export/import — dual format: JSON (text-only, lightweight) + ZIP (full backup with media)
13. **FR-13**: Paste media via `InputConnectionCompat.commitContent()` + FileProvider
14. **FR-14**: Cross-tab action feedback via tab icon pulse animation
15. **FR-15**: Password manager exclusion + media privacy gating

### Non-Functional Requirements

1. **NFR-1**: No ANR — all clipboard URI reads dispatched to `Dispatchers.IO`
2. **NFR-2**: Thumbnails stay under 10KB (SQLite CursorWindow 2MB safety)
3. **NFR-3**: Media files stored in app-private `filesDir/clipboard_media/{partition}/`, excluded from Auto Backup
4. **NFR-4**: Inline panels (no AlertDialog) to avoid IME window conflicts
5. **NFR-5**: Toast-free feedback inside IME (toasts render behind keyboard)
6. **NFR-6**: Operations reloading data must preserve page + expand state

### User Stories

- **As a** keyboard user, **I want** my recent copies in an accessible pane **so that** I don't leave my current app to retrieve them
- **As a** note-taker, **I want** to pin important snippets with tags **so that** I can recall them by topic
- **As a** task-tracker, **I want** to add clipboard content to a todo list **so that** my copies become actionable
- **As a** visual user, **I want** to copy images and paste them from my clipboard history **so that** media isn't silently dropped

## Technical Design

### Architecture

```
┌────────────────────────────────────────────────────────────┐
│                   ClipboardManager                         │
│            (pane-level state: search, tag mode)            │
├────────────────────────────────────────────────────────────┤
│         ClipboardHistoryView (NonScrollListView)           │
│     • ClipboardEntriesAdapter (getView, edit mode)         │
│     • onItemAddedToTab callback → manager pulse            │
├────────────────────────────────────────────────────────────┤
│            ClipboardHistoryService (singleton)             │
│     • addCurrentClip (main thread metadata + IO stream)    │
│     • pinEntry / unpinEntry → Boolean (dedup)              │
│     • addToTodo / setTodoStatus / setTodoTags              │
│     • setPinnedTags / getAllPinnedTags                     │
├────────────────────────────────────────────────────────────┤
│               ClipboardMediaManager                        │
│     • saveMedia (ContentResolver + partitioned storage)    │
│     • generateThumbnail (BitmapFactory/MMR/PdfRenderer)    │
│     • cleanupOrphans, deleteMedia                          │
├────────────────────────────────────────────────────────────┤
│                 ClipboardDatabase (V5)                     │
│  ┌────────────────┐  ┌────────────────┐  ┌──────────────┐  │
│  │ clipboard_     │  │ pinned_entries │  │ todo_entries │  │
│  │ history (FTS4) │  │ + tags TEXT    │  │ + tags TEXT  │  │
│  │ + mime_type    │  │ + mime_type    │  │ + status     │  │
│  │ + thumbnail    │  │ + thumbnail    │  │ + mime_type  │  │
│  │ + media_path   │  │ + media_path   │  │ + thumbnail  │  │
│  └────────────────┘  └────────────────┘  └──────────────┘  │
└────────────────────────────────────────────────────────────┘
```

### Component Breakdown

1. **`ClipboardManager.kt`**: Pane-level state (search mode, tag mode, current tab), tab switching, tab icon pulse animation, filter dialog orchestration.
2. **`ClipboardHistoryView.kt`**: Entry list (`BaseAdapter`), inline edit mode, expand/collapse state (keyed by row id), pagination, per-entry actions.
3. **`ClipboardHistoryService.kt`**: Singleton data layer. Handles `OnPrimaryClipChangedListener`, dispatches URI reads to IO, exposes CRUD with Boolean dedup return values.
4. **`ClipboardDatabase.kt`**: SQLite with FTS4 for history (FTS4, NOT FTS5 — FTS5 is unavailable on Android). V4 added `mime_type`, `thumbnail_blob`, `media_path` to all three tables; tags are a JSON array in the `tags` TEXT column. **V5 (#156, private copy)** adds `is_private` (INTEGER NOT NULL DEFAULT 0) and `source_package` (TEXT) to all three tables via `ALTER TABLE ADD COLUMN` — non-destructive and O(1), existing rows default to not-private with no provenance. `is_private` is STICKY: once any copy marks a row private it stays private, and the dedupe merge ORs it while taking the most-recent non-null `source_package` (`migrateV4toV5`, `ClipboardDatabase.kt:332`).
5. **`ClipboardMediaManager.kt`**: File I/O for media. MIME-aware thumbnail generation. Partitioned storage (`{id/1000}`). Orphan cleanup.
6. **`ClipboardTagDialog.kt`** (`ClipboardTagPanel` object): Inline programmatic tag panel — chips, suggestions, new-tag EditText. FlowLayout inner class for chip wrapping.
7. **`ClipboardEntry.kt`** / **`TodoEntry.kt`**: Data classes with mime/thumbnail/media fields plus derived `isMedia`/`isImage`/`isVideo`/`isPdf` helpers.
8. **`ui/settings/sections/ClipboardSection.kt`**: User toggles — password manager exclusion, media enabled, text-only, max-media-size, storage stats. (The old standalone `ClipboardSettingsActivity.kt` listed here was never declared in the manifest and never launched; deleted 2026-08-28.)

### Data Structures

```kotlin
data class ClipboardEntry(
    val content: String,                     // text or filename for media
    val timestamp: Long,
    val mimeType: String = "text/plain",
    val thumbnailBlob: ByteArray? = null,    // ≤10KB for media
    val mediaPath: String? = null,           // filesDir-relative
    val tags: List<String> = emptyList(),    // parsed from JSON column
    val todoStatus: String? = null,          // only set for TODOS tab entries
    val isPrivate: Boolean = false,          // #156 private copy (V5)
    val sourcePackage: String? = null,       // provenance (V5)
    val rowId: Long = 0,                     // SQLite row id of the tab's table
    val sizeBytes: Long = …                  // UTF-8 content + thumbnail bytes
) {
    val isMedia: Boolean get() = mimeType != "text/plain"
    val isImage: Boolean get() = mimeType.startsWith("image/")
    val isVideo: Boolean get() = mimeType.startsWith("video/")
    val isPdf:   Boolean get() = mimeType == "application/pdf"
}

enum class ClipboardTab { HISTORY, PINNED, TODOS }

object TodoEntry {
    const val STATUS_ACTIVE    = "active"
    const val STATUS_PLANNED   = "planned"
    const val STATUS_COMPLETED = "completed"
}
```

### API / Interface Design

```kotlin
// ClipboardHistoryService — key methods
fun pinEntry(clip: String, createdTimestamp: Long = now, mimeType: String = "text/plain",
             thumbnailBlob: ByteArray? = null, mediaPath: String? = null, …): Boolean
fun unpinEntry(clip: String)
fun addToTodo(clip: String, createdTimestamp: Long = now, ...): Boolean
fun removeTodoEntry(clip: String)
fun setTodoStatus(clip: String, status: String, rowId: Long = 0)
fun setPinnedTags(clip: String, tags: List<String>, rowId: Long = 0): Boolean
fun setTodoTags(clip: String, tags: List<String>, rowId: Long = 0): Boolean
fun getAllPinnedTags(): Set<String>
fun getAllTodoTags(): Set<String>

// ClipboardHistoryView — view-layer callbacks
var onItemAddedToTab: ((ClipboardTab, pulseCount: Int) -> Unit)?
var onEditModeEntered: (() -> Unit)?
var onEditModeExited:  (() -> Unit)?
```

### State Management

- **Pane-level** (`ClipboardManager`): `currentTab`, `searchMode`, `tagMode`, `tagEditText`, filter state (`tagFilter`, `tagMatchAll`, `statusFilter*`, `dateFilter*`)
- **Entry-level** (`ClipboardHistoryView`): `editingOriginalContent` (non-null = editing), `editingInProgressText`, `expandedStates: Map<Long, Boolean>` (keyed by row id), `currentPage`, `paginatedHistory`
- **Persistence**: SQLite for data, SharedPreferences for settings. No in-memory-only state that would need rehydration.

### Modal Modes (Mutually Exclusive)

| Mode | State | Enter | Exit | Priority |
|------|-------|-------|------|----------|
| Tag | `ClipboardManager.tagMode: Boolean` | Tap tags button | Tap close | 1 (highest) |
| Edit | `ClipboardHistoryView.editingOriginalContent != null` | Tap edit button | Save/cancel | 2 |
| Search | `ClipboardManager.searchMode: Boolean` | Tap search box | Tap X | 3 (lowest) |

Routing priority matches the IME key-event chain (see `.claude/skills/ime-key-routing/SKILL.md`).

## Implementation Plan

### Phase 1 (Complete): V2 → V3 schema
- Independent `pinned_entries` + `todo_entries` tables (COPY semantics)
- Drop boolean columns on `clipboard_history`
- Position as REAL for drag-and-drop midpoint insertion
- Tags (JSON) on pinned; status on todos

### Phase 2 (Complete): V3 → V4 schema
- ALTER TABLE ADD COLUMN `mime_type TEXT DEFAULT 'text/plain'` × 3 tables
- ALTER TABLE ADD COLUMN `thumbnail_blob BLOB` × 3 tables
- ALTER TABLE ADD COLUMN `media_path TEXT` × 3 tables
- Existing rows default to text/plain — zero-copy migration
- `ClipboardMediaManager` for file I/O and thumbnail generation
- `commitContent()` media paste via FileProvider
- Dual export (JSON + ZIP)
- Auto Backup exclusion for `clipboard_media/`

### Phase 3 (Complete): UX polish (v1.3.0)
- Switch `showText="true"` removed from filter Match-Any/All toggle (overflowed narrow IME panel) — replaced with dynamic TextView label
- Entry collapse prevented after pin/todo actions — `applyFilter(resetView=false)` preserves page + expand
- Tab icon pulse animation replaces invisible Toasts
- Triple-pulse for duplicates, single-pulse for success

## Testing Strategy

### Pure JVM Tests (`scripts/gradle-guard.sh runPureTests`)
- `ClipboardFixesJvmTest` (27) — slider mapping, expand state String keys, size limit guards
- `ClipboardPaginationTest` (20) — 100-item page boundary, page navigation
- `ClipboardDatabaseTest` additions — tags JSON round-trip, status transitions, media fields

### Instrumented Tests (`ew-cli`)
- Schema migration — V3 → V4 ALTER TABLE adds columns with correct defaults
- Media save/load round-trip — ContentResolver → filesDir → SQLite BLOB thumbnail
- commitContent — verify media reaches target app
- Import v2/v3 backup on v4 schema — backward compatibility
- Orphan cleanup — unreferenced media files deleted on startup

### Manual (User) Verification
- Copy image from Chrome → verify thumbnail in clipboard panel
- Copy >1MB text from a text/* content-URI app → verify streaming succeeds
- Pin/todo action → verify tab pulse (single for new, triple for duplicate)
- Filter dialog Match:Any/All toggle — no overlap on narrow panels, label updates

## Dependencies

### Internal
- `CleverKeysService.kt` — hosts the IME; owns the clipboard pane lifecycle
- `wiring/KeyboardComponentGraph.kt` (`object SuggestionBarPane`, formerly `SuggestionBarInitializer`) — swaps the content pane into `topPane`
- `KeyEventHandler.kt` + `KeyEventReceiverBridge.kt` — key routing for tag/edit/search modes
- `FileProvider` (AndroidManifest) — media paste via `commitContent()`

### External
- SQLite FTS4 (NOT FTS5 — unavailable on all Android builds)
- Android `MediaMetadataRetriever` (video thumbnails)
- Android `PdfRenderer` (PDF thumbnails, API 21+)
- `InputConnectionCompat` (androidx.core, for commitContent)

### Breaking Changes
- [x] V2 → V3 was breaking (schema rebuild)
- [ ] V3 → V4 is NOT breaking (ALTER TABLE ADD COLUMN with defaults)

## Security Considerations

- **Password manager exclusion**: Configurable `PASSWORD_MANAGER_PACKAGES` set (see `clipboard-privacy.md`)
- **Android 13+ IS_SENSITIVE flag**: Honored via `clipboard_respect_sensitive_flag`
- **Media files**: App-private `filesDir` with `MODE_PRIVATE`, FileProvider grants per-paste
- **Auto Backup exclusion**: `clipboard_media/` excluded from `backup_rules.xml` + `data_extraction_rules.xml` to prevent Google Drive leakage
- **External content URIs**: Copied to internal `filesDir` immediately — URI read permission expires when clipboard changes
- **Binder limit**: Raw text >1MB still fails at `getPrimaryClip()` itself — caught as `TransactionTooLargeException`

## Error Handling

| Scenario | Handling |
|----------|----------|
| `TransactionTooLargeException` on `getPrimaryClip()` | Log warning, drop clip |
| `SecurityException` on password-protected PDF | Catch, fall back to MIME icon |
| Corrupted video (native SIGSEGV risk) | Internal paths only — never pass external URIs to `MediaMetadataRetriever` |
| `commitContent()` not supported by target | Fall back to system clipboard with `FLAG_GRANT_READ_URI_PERMISSION` |
| Thumbnail generation fails | Store null — UI shows MIME-type icon |
| File/DB sync divergence | Orphan reconciliation on service start and post-import |
| EditText lost during view recycling | `activeEditingEditText` dynamic property: visibility + windowToken check + child-view fallback |

## Documentation Updates
- [x] `.claude/skills/clipboard-panel-architecture/SKILL.md` — high-level pane structure
- [x] `.claude/skills/clipboard-tag-system/SKILL.md` — tag storage + UI (new)
- [x] `.claude/skills/clipboard-todo-system/SKILL.md` — status cycle + rendering (new)
- [x] `.claude/skills/ime-visual-feedback/SKILL.md` — tab pulse pattern (new)
- [x] `.claude/skills/ime-key-routing/SKILL.md` — key routing chain, tag/edit/search priority
- [x] `docs/specs/clipboard-privacy.md` — password manager + media privacy
- [x] `docs/specs/clipboard-system.md` — this document
- [x] `memory/MEMORY.md` — V4 schema notes, IME visual-feedback gotchas

## Success Metrics

- Zero ANR events on `onPrimaryClipChanged()` under large-text + large-media workloads
- Schema migration V3 → V4 succeeds on fresh install AND on existing V3 DBs (zero data loss)
- Media capture drops no content when source app provides a content URI
- Tab pulse visible for every cross-tab action (user can tell success from duplicate without reading text)
- Filter dialog renders without layout overlap on all common IME heights (narrow panels included)

## Open Questions

1. Should history entries support tags? Currently only pinned/todos do. Adding tags to history would blur the ephemeral/curated boundary.
2. Should "add to todo" from a pinned entry default to the pinned entry's current tags? Currently todos start with empty tags.
3. ~~Drag-and-drop ordering within Pinned.~~ Built 2026-10-27 for Pinned and To-dos ("Reordering Pinned and To-dos rows" below).
4. ~~Clipboard follow after a cut or copy inside the editor.~~ Decided 2026-11-26 by the
   maintainer: such a fragment stays on the clipboard and is the row above the entry; Save never
   replaces it ("Editing a clipping in the pane", end of this spec).
5. ~~A History edit whose new text is already another History row: refuse or merge?~~ Decided
   2026-11-26 by the maintainer: it merges into that row ("Editing a clipping in the pane" →
   "A History edit into another row's text merges"). Pinned and To-dos still refuse.
6. ~~Single delete vs bulk delete of the current clip.~~ Decided 2026-12-01 by the maintainer
   (D5), replacing the 2026-11-27 answer that the difference could stay. **Deleting the current
   clip:** no delete in the pane empties Android's clipboard. Deleting ONE History row (its
   delete button, the editor's trash icon or a swipe, `ClipboardHistoryService.removeHistoryEntry`)
   whose text is Android's current clip leaves the clipboard as it is, exactly like a bulk
   "Delete results" / Select delete; the text stays pasteable with the paste key until something
   else is copied, Android's hourly auto-clear runs, or the user presses the Clear Clipboard key
   (`clear_clipboard`, the one command that empties it). The deleted row does not come back while
   its text stays on the clipboard ("Deleted clips across restarts"). History: from 2025-09-21 to
   2026-12-01 a single-row delete of the current clip also cleared Android's clipboard (audit D-4,
   `ac382bf00`, had narrowed it to the real clip and never a private row).

## Future Enhancements

- **Tag colors**: Per-tag color in `tags` JSON map, rendered in chips. Deferred — requires picker UI and migration.
- **Cloud sync**: Not planned — local-first is intentional for privacy.
- **Rich media preview**: Full-screen viewer on long-press for images/video/PDF. Deferred — current thumbnail strategy is sufficient for recognition.
- **Smart deduping**: Similar-but-not-identical text (e.g., trailing whitespace differences). Currently strict content-hash match.

---

**Created**: 2026-04-17
**Last Updated**: 2026-04-17
**Related Skills**: `clipboard-panel-architecture`, `clipboard-tag-system`, `clipboard-todo-system`, `ime-visual-feedback`, `ime-key-routing`

## Size filtering and confirmed result deletion (2.0 development)

The existing filter dialog offers inclusive minimum and optional maximum payload
size presets (1/10/100 kB, 1/10/100 MB, with any-size/no-maximum defaults).
Size includes UTF-8 content, thumbnail bytes and actual saved media length. It
excludes database overhead and counts a shared media file in each clipping; the
combined result size is not a promise of reclaimed disk space. Missing files
contribute zero file bytes. File stat and payload measurement run on IO during
loading, not row rendering or interactive filter passes. Rows show age and size.

Size combines with search (including regex), date, tags, private-only and todo
status filters. Bounds persist across tab switches and reset with Clear filters.
Invalid ranges disable Apply, together with the existing todo-status guard.

**Superseded 2026-10-07:** the "Delete results" button became "Select"; deleting
filtered results is now Select → select all matching → Delete selected (next
section). The confirmation, transaction and media rules below are unchanged and
now serve that one deletion path.

Delete results applied to ALL matching pages in the CURRENT tab. With no search
or size filter it can delete that tab's full visible result set (Todos retains
its active-only default until the user enables the other statuses). A mandatory
confirmation names the tab, count and combined clipping size; Cancel writes
nothing. Deleting History does not remove pinned/todo copies. Deleting Pinned
or Todos removes only the matching copies in that tab. OS clipboard is untouched.

The confirmation captures immutable entry versions, not a live query. Existing
SQLite row IDs are carried through all three loaders without a schema migration.
An IO transaction checks exact content, tab timestamp, MIME, path, privacy, source,
thumbnail, tags and todo status by ID before deleting. New/replaced/edited rows
are excluded. Per-row parameterized statements avoid SQLite variable limits for
multi-page batches; failures roll back the transaction. Media cleanup runs after
commit only for paths no table still references; existing startup orphan cleanup
recovers a crash between database commit and file removal. The UI reports actual
deleted versus confirmed counts or an error, reloads and clamps pagination.
Deletion is disabled during loading, inline editing, tag mode and another deletion;
pane cleanup dismisses pending confirmation. All new strings have 21 translated
resource variants alongside English.

Verified: 2,739 pure / 938 mock tests; all four new SQLite tests pass on isolated
Pixel7/API34 (205-row batch, version guards, tab/shared-media scope and rollback).
Minified release build and release lint pass; ARM64 signature, alignment and ZIP
integrity verified. Logs: `build/clipboard-bulk-{tests,ew,release}.log`.

Oct 6 Seeker checks pass for the verified APK: search isolates three private fixtures,
confirmation reports count/size, Cancel preserves them, minimum 1 kB leaves two,
and min 10 kB / max 1 kB shows an error and disables Apply. Found and fixed faint
Delete results text: background now follows colorKey, with explicit disabled dimming.
Kotlin/resource compilation and 15 focused clipboard state tests pass.

Oct 6 continued: the `7b763f5e...` APK passes on-device contrast, size-filtered
two-entry deletion, empty-result disablement and independent pinned/todo retention
after deleting all three history fixtures. The landscape filter fits with reachable
buttons. Landscape also exposed zero entry space when separate pagination/feedback
rows consume the short pane; pagination and feedback now share the result row.
Tab changes hide old deletion feedback. Summary/title use count-neutral labels,
translated by Gemini 3.8 in all 22 locales with placeholder validation.

The first compact layout still left only 31dp in Seeker landscape and clipped entry
text. `ClipboardPaneLayout` now measures actual available width: at 720dp or wider,
search/tab controls and result/paging/deletion controls share one horizontal row;
narrow panes retain two rows. Summary and feedback have bounded line counts (the
full text remains available to accessibility). The regression now requires a full
48dp entry viewport, across 720/890dp landscape and 400dp portrait, LTR/RTL,
paging and feedback states, including remeasurement of the same view.

The initial compact-viewport regression fails against the old APK and passes against
the revised layout. All four UI tests pass on isolated Pixel7/API34, including
framework-inflated button tint. Final Kotlin/resource compilation and 2,739 pure
tests pass. Full mock runs each passed 937/938 but failed different unchanged
timing checks (predictor latency, then asynchronous adaptation persistence); both
classes pass in isolation without relaxed limits. These runs are not a clean full
suite result; exact evidence and remaining checks are in `memory/todo.md`.

Reconnected cleanup deleted both remaining synthetic pinned/todo copies and
restored the private-copy toolbar OFF. Rotation 0/0, original IME and expanded
Quick Settings focus were read back; scratch UI XML was removed. No personal
clipping was selected for deletion, and the OS clipboard was never replaced.
The intermediate minified APK (`5bcb5cfc...`) passes the count-neutral title,
landscape confirmation/cancel/deletion and feedback-tab clearing checks. Its final
synthetic history fixture was removed and rotation/focus restored. The stronger 48dp viewport test now
passes all 24 width/direction/paging/feedback combinations;
all four UI tests pass on Pixel7/API34 (`a7874daa-ec83-4810-bd3e-8bf93564cf93`).
The intermediate APK fails the full-row requirement (`33a8b2cc-2d9f-4860-b127-a1005032c9f7`).
Kotlin/resource/app/test assembly and all 15 clipboard state guards pass.

Final responsive minified APK: release build/lint, signature v2, alignment and ZIP
CRC pass; Seeker installed SHA matches
`211798434811ca8e47d740e5b095ce7ae7ee38b52dc9b65b6c235c57b79d0526`.
Actual landscape shows the full clipping row and its edit/send actions. Portrait
paging fits after rotation; next/previous work across the real 32-page history,
keeping the total at 3,113 after deleting the test fixture. Confirmation, Cancel,
single-fixture deletion, empty-result disablement and tab-feedback clearing pass.
The nine tab/close host tests pass too. All synthetic records are removed; toolbar,
rotation, IME, empty test fields, scratch files and original focus are restored.
Manual follow-through remains for everyday media/filter combinations, native-language
review, enlarged text/accessibility and very short narrow split-screen panes.

SQLite transaction coverage runs only on an isolated
emulator, never the maintainer's database. Row swipe-to-delete was built later (2026-10-21, see
"Swipe to delete a row" below).

## Persistent selection, batch deletion and bulk actions (2026-10-07)

Maintainer requests: build one deletion out of several searches and size filters,
deselect some, add more, and confirm once; then (same day) "fix the rotation reset and
make selected entries persistent until tap deselect all/cancel or complete action
(delete or add to todo or pinned). also make a merge button that merges and clean button
that removes trailing spaces and inserted newlines." Selection mode replaced the earlier
"Delete results" button; there is one deletion path, not two.

**Entering and the controls.** The result row's **Select** button enters selection
mode (long-press stays "copy to the OS clipboard" in normal mode, so it is not the
entry gesture). Rows then show a 48dp checkbox and hide their per-entry actions;
tapping the text, thumbnail or checkbox toggles the row, and long-press toggles
instead of copying. The selection bar holds five 48dp icon actions with content
descriptions and API 26+ tooltips:

| Action | Effect |
|---|---|
| Select/deselect all matching | A tri-state checkbox (none/partial/all of the current matches selected). Not all → adds every row matching the current search and filters on ALL pages; all → removes them. |
| Clear selection (deselect all) | Deselects everything, including rows the current search/filters hide. Stays in selection mode with 0 selected. |
| More actions (⋮) | A list of the tab's bulk actions: Add to Pinned (not on Pinned), Add to Todos (not on Todos), Merge, Clean. Disabled tabs are never offered as targets. |
| Delete selected | Confirmation dialog, then the transactional delete. |
| Exit selection | Ends selection mode and forgets the selection. |

More actions and Delete are disabled with nothing selected, while loading, editing or
while a bulk action runs. Five icons, not seven: one "more" list keeps the bar at
240dp, so it still fits beside the results in a 720dp landscape pane with the 48dp
entry viewport intact.

The live count ("N selected", plural, polite live region) is the first line of the
result summary, above the unchanged results/size line. Every action result is written
to the polite live-region feedback line, so TalkBack announces it.

**Persistence.** The selection survives search text, regex, size/date/private/tag/
status filter changes and paging. It is NOT a filter: rows hidden by the current
search stay selected and take part in every action. "All matching" always means the
full filtered list, never the visible page.

It also survives everything that recreates or hides the pane: closing and reopening the
pane, switching to the emoji/GIF pane and back, hiding the keyboard, rotation (the host
app restarts input, which finishes the input view and closes the pane), switching
fields or apps, and the theme-change rebuild of the pane. It ends ONLY on Exit
selection, a completed bulk action (Delete, Add to Pinned, Add to Todos, Merge, Clean),
or — the one exception — its tab being disabled in Settings, since those rows can no
longer be shown. Clear selection empties it but stays in selection mode.

*Where it lives.* `ClipboardSelectionHolder` (clipboard/ClipboardSelectionHolder.kt) is
owned by the `ClipboardManager` instance the keyboard service keeps for its lifetime;
every inflated `ClipboardHistoryView` attaches to it (`attachSelectionHolder`). It holds
the `ClipboardSelection` — row ids plus 64-bit payload versions, never content — so
keeping it across hours costs a few bytes per selected row. It is in memory only: if
Android kills the keyboard process the selection is lost (no persistence to disk, by
design — a selection is a short-lived working set, and ids would not survive a restore).

*Reopening.* `resetSearchOnShow` reopens on History, or — while a selection exists — on
the selection's tab, so the checkboxes, the "N selected" count and the selection bar come
back. The search text is cleared as before (the selection does not depend on it). The
first load reconciles the selection: rows deleted, expired, re-captured or edited in the
meantime drop out (version-stamp rules below). A load for a different tab never
reconciles it (a re-inflated view briefly loads History before it is pointed at the
selection's tab; reconciling Pinned ids against History rows would empty it).

*Hiding.* `resetSearchOnHide` (pane close, pane switch, keyboard hide, input restart)
keeps the selection and dismisses only a pending dialog — an IME-attached window cannot
outlive the pane it belongs to. A dialog the user already confirmed has started its
action; it still completes.

**Tab behaviour (decision).** A selection belongs to the tab it started in (row ids are
per table) and the other tab icons stay hidden while it exists, so one selection, one
count and one set of actions are always in view; switching tabs requires Exit first.
Chosen over per-tab selections because those would leave invisible selections behind on
other tabs and make "N selected" and the actions ambiguous; the cost (exit to change
tab) is one tap, and the pane reopens on the selection's tab so it is never lost from
view. All three tabs support selection and every bulk action. Selection cannot start
during inline edit; edit, tags and paste are not offered on selection rows.

**Identity and stale rows.** `ClipboardSelection` stores the database row id plus a
64-bit payload version (timestamp, content, MIME, media path) per selected row.
Every completed load of the selection's tab reconciles: rows that vanished (deleted,
expired, re-captured with a new timestamp) or whose payload changed (edited) are dropped
from the selection and the count updates. Tag and todo-status edits keep the row selected.

**Frozen scope.** Every action resolves the selection against the tab's complete loaded
rows into a frozen `ClipboardDeleteSnapshot` (selected, unchanged rows) when its dialog
opens; the dialog states that scope and the action acts on exactly it.

**Delete selected.** The dialog states the count, tab and combined size. Confirming runs
the unchanged `ClipboardDatabase.deleteSnapshot` transaction: each row is re-checked by
id against the loaded version (content, timestamp, MIME, path, privacy, source, thumbnail,
tags, status), so anything changed after the dialog opened is skipped; any invalid
identity rolls the whole batch back. Post-commit media cleanup removes only files no table
still references. Feedback reports "Deleted X of N selected clippings."
Every bulk result line is also kept by `ClipboardManager` (not only written to the pane's
view): an action finishes asynchronously, and a pane rebuilt meanwhile (theme change,
keyboard hide/show) would otherwise drop it. The next pane re-renders it; a tab switch or a
new selection clears it (`ClipboardPaneThemeInvalidationTest`,
`ClipboardFilterDialogTest#bulkResultLineSurvivesAPaneRebuildMidAction`). While an action
runs, history-change callbacks are inert
(`ClipboardHistoryViewStateGuardsTest#historyChangeCallbacksAreInertWhileABulkActionRuns`).

**Add to Pinned / Add to Todos.** COPY semantics, exactly like the per-row pin and todo
buttons: `ClipboardHistoryService.copyEntriesTo` calls the same per-entry inserts
(`ClipboardDatabase.pinEntry` / `addTodoEntry`) for every row inside ONE transaction
(`runInTransaction`). Text and media rows are both copied (those tables hold MIME type,
thumbnail and media path); the privacy marker and provenance travel. Rows the target
already holds are counted as "already there", not duplicated; an insert the database
refuses is counted as failed. The originals stay. Copying is non-destructive, so choosing
the action in the list is the confirmation. Feedback: "Added X clippings to Pinned. Y
were already there." and the target tab icon pulses (once if anything was added, three
times if everything was already there).

**Merge.** Creates ONE new History clipping from the selected text clippings. Order:
oldest first by the timestamp each row shows (capture time in History, pin time in
Pinned, add time in Todos), ties by row id — independent of selection order, search and
page, so a selection always merges the same way. Joined by a single newline; each
clipping's text is kept verbatim. Media clippings are skipped and counted. Fewer than
two text clippings → refused with a message (selection kept). The result must fit the
per-clipping size limit (`clipboard_max_item_size_kb`, UTF-8 bytes; 0 = unlimited) or it
is refused with both sizes (selection kept). If any source is private the merged clipping
is private (merging must not strip protection); its provenance is empty. The
confirmation shows the count, size, skipped media, the privacy note and a one-line
preview (line breaks shown as ↵). The originals are kept. Stored via
`ClipboardHistoryService.addMergedClip` (works even when OS-clipboard monitoring is off —
it is an explicit user action), followed by the normal history limits, like any capture.
The merged text is then put on the OS clipboard (`placeMergedOnSystemClipboard`; maintainer
2026-11-11: pasting with the system paste or a shortcut must give it); a private merge goes
through the private-copy confirmation first (#156). Our own capture of that write only
moves the stored copy to the top (the duplicate rule).

**Clean.** In place, through the inline editor's own path (`editEntryContent`: blank and
size validation, per-table update, duplicate guard), so only the copies in the current
tab change; pinned/todo copies of the same text are separate rows and stay untouched.
Media rows are skipped; rows the transform leaves identical are reported as unchanged; a
row edited or removed since the confirmation, or whose cleaned text would duplicate
another row of the tab, is reported as failed. Each row's edit is its own transaction
(the edit helper cannot be nested — it ends its transaction early on a duplicate). The
confirmation shows the count that will change, the unchanged/media counts and a preview
of the first change; with nothing to change only a message is shown (selection kept).

The transform (`ClipboardTextCleaner`, Android-free, `ClipboardTextCleanerTest`):

Reworked 2026-11-18 to the maintainer's "find any line breaks that are mid-sentence and
remove them as well as remove extra spaces and white space" (the earlier length-only rules left
most phone and terminal clips "Nothing to clean"):

1. CRLF, lone CR, NEL and U+2028 become `\n`; U+2029 becomes a blank line.
2. Trailing whitespace is removed from every line and the end of the text: spaces, tabs,
   no-break and other Unicode spaces (U+00A0, U+2000–U+200A, U+202F, U+205F, U+3000) and
   U+FEFF. Blank lines at the start and end go.
3. Preformatted text keeps every line break and its indentation. One line is enough for a
   strong signal: a tab indent, a code fence, a line ending in `{` or `\` or starting with
   `}`, `//`, a block-comment opener, `#!`, `#include`, `<?`, `>>> ` or a `$ ` prompt before a
   command, real markup (closing or self-closing tag, tag with a quoted attribute, `<!`), or
   an assignment ending in `;`. Weak signals — an assignment (`name = value`), a call
   (`foo(x)`), a line opening with a statement keyword (`return`, `def`, `import`, …), a `;` line holding `=` or `(…)`, a `$ ` line, and other `;` line ends when one
   of these is present — must cover two lines and half the clip (audit 2026-11-18: one
   `Total = five apples`, `$ 5 off`, `<alice>` or `Bring water;` line used to stop all
   cleaning). A space-aligned table (two lines with a gap of 2+ spaces, not after sentence
   punctuation, ending at the same column) and any space-indented line that is not a wrap
   (rule 4) are preformatted too. The indent every line shares — spaces or tabs — is ignored
   for this test.
4. A space-indented line is a hanging-indent wrap — terminal output and Markdown renderers
   indent the continuation of a wrapped line (maintainer report 2026-11-11) — when the line
   before it does not end in `:`, `{`, `[`, `(` or `\`, is indented no deeper than it (after a
   list item: at the marker's indent or deeper, as copied chat answers lay it out), and the
   break is mid-sentence (rule 5).
5. A line break is removed when it is mid-sentence: neither neighbour is blank, the next line
   is not structural (bullet, numbered/lettered/roman item, checkbox, Markdown heading, quote,
   table row, horizontal rule) and does not start a chat or log message (`[10:31]`, `10:31`,
   a date, `<nick> `, `Name: `), no URL touches the break, the line before does not end a
   sentence (`.` `!` `?` `…` or CJK `。！？`, before closing quotes or brackets), and one of:
   the next line starts with a lowercase letter; the line before — as joined so far — is long
   (≥ 20 characters and ≥ 60% of the longest prose line) and does not end in a colon; it ends
   on an English connector word (`to`, `the`, `and`, …); the next line starts with a digit
   after a comma or a lowercase word (`came to\n42`); or a capitalised name is split across the
   break in a line holding a lowercase word (`We visited New\nYork`). In a hard-wrapped
   paragraph (two or more lines at ≥ 85% of the longest, ≥ 40 characters, more of them ending
   mid-sentence than at a sentence end) a full line's sentence end is a wrap too. So
   `Hello world\nhow are you` joins, while addresses, `Dear Sam,\nThanks…`, `Hello\nWorld`,
   unpunctuated lists, separate one-line messages and a break after a finished sentence stay.
   A list item joins a mid-sentence continuation; headings, quotes, table rows and rules never
   join the next line. Known limit: `Meeting with Bob\nBring laptop` reads as a split name
   and joins.
6. In prose leading white space goes (a list item keeps its indent beyond the shared one), a
   run of blank lines becomes one, and a tab or run of spaces inside a line becomes one space.
7. A removed break becomes one space (the next line's leading whitespace is dropped, so
   no double spaces), except: letter + hyphen at the line end followed by a lowercase
   letter is a word hyphenated by the line break and is rejoined without the hyphen
   (`exam-\nple` → `example`); the hyphen is kept, with no space, when the token already
   contains a hyphen (`state-of-\nthe-art`) or the next line starts with an uppercase
   letter or digit (`Jean-\nPaul`, `COVID-\n19`); a soft hyphen is always dropped; and
   Han/Hiragana/Katakana wraps join with no space.

Known limit: a compound that breaks at its own hyphen before a lowercase word
(`well-\nknown`) loses the hyphen. The transform is idempotent.

**Confirmed actions finish.** `ClipboardSelectionHolder.runConfirmed` runs the confirmed
work on IO on the holder's own scope — not the view's — so a keyboard hide, pane switch or
view detach right after confirming can neither cancel the transaction before it starts nor
drop its completion; the view attached at completion is refreshed through the holder's
observer. One action at a time; selection edits are refused while it runs. Success ends
selection mode; a failure (rolled back, or thrown) keeps the selection for a retry and
reports "Could not finish. Your selection is kept."

**IME dialogs never take window focus (device report, same day).** On the Saga (Android
14) typing in Chrome, tapping the Delete confirmation gave the dialog window input focus;
Chrome lost window focus and requested `HIDE_SOFT_INPUT` ~30 ms later (ImeTracker
`ORIGIN_CLIENT_HIDE_SOFT_INPUT`), `onFinishInputView` ran, and the dialog — a child of the
keyboard window — was dismissed before its button handler ran: nothing was deleted and
the keyboard closed. The filter dialog, whose controls take focus when shown, closed by
itself the same way. `Utils.show_dialog_on_ime` now applies `ImeDialogWindowPolicy`:
`FLAG_NOT_FOCUSABLE` (no `FLAG_ALT_FOCUSABLE_IM`), so the app's editor keeps focus and
the window may not use the input method; and `FLAG_WATCH_OUTSIDE_TOUCH`, because a
non-focusable window is not touch-modal — a touch outside (e.g. on the keyboard) cancels
the dialog instead of leaving it up. Widgets inside such dialogs must not open their own
focusable popups, so the filter dialog's size choosers are `ImeDialogSpinner`s (a
single-choice list in another non-focusable IME dialog, keyed to the keyboard's window
token — a sub-window cannot parent another).

**Spinner policy (2026-10-08).** Overriding the click is not enough: a dropdown-mode
spinner also opens its popup from the touch stream — AppCompat's and the framework's
`ForwardingListener` turn a long press or press-and-drag into `showPopup()`, a focusable
`ListPopupWindow`, which tore the filter dialog down on 2026-10-07. `ImeDialogSpinner`
therefore (1) passes `MODE_DIALOG` to `AppCompatSpinner`, so AppCompat builds no dropdown
popup or forwarding listener whatever the XML or theme says; (2) never hands a touch to
either superclass — `onTouchEvent` runs a plain tap recogniser (`SpinnerTapTracker`: DOWN then
UP inside the view is a click; leaving the view, CANCEL or a second pointer abandon it; a
long press released in place is still a tap) and calls `performClick`; (3) defaults to the
framework `android:spinnerStyle` and sets itself clickable — under the framework dialog
theme AppCompat's own default style resolves to nothing, which left the spinner
unclickable after it moved from `Spinner` to `AppCompatSpinner` (native failure
`ClipboardFilterDialogTest#sizeDialogRejectsInvertedBoundsAndCancelDoesNotApplyDraft`,
"Missing size option: 10 kB"). Every layout use also declares `android:spinnerMode="dialog"`
(`ImeDialogWindowTest` checks all three, plus the tap recogniser;
`ClipboardFilterDialogTest#sizeSpinnerLongPressAndDragOpenNoPopupAndKeepTheDialog` drives
long press, drag-off and release-in-place on the real dialog). The selection itself no longer depends on
any of this: it survives the input view finishing.

**Layout.** Narrow (tall) panes give the selection bar its own 48dp row. Wide panes
(≥720dp, i.e. landscape) put it beside the results; the hidden tab icons return
their width (the wide search bar is 212dp + 36dp per visible tab), so the count,
paging and the five actions fit at 720dp with the 48dp entry viewport intact
(`ClipboardPaneTintTest#selectionModeKeepsEntryViewportCountAndActionTargetsInLandscape`).

**Invariants (tests).** `ClipboardSelectionTest` (model: identity, persistence across
lists, coverage, reconcile, resolve, no content retained); `ClipboardSelectionHolderTest`
(start/keep/replace, confirmed-action lifecycle, failure keeps the selection, completion
reaches the currently attached view); `ClipboardHistoryViewStateGuardsTest` (all pages,
persistence across search/size/page, survival across view recreation, other-tab loads do
not reconcile, reload pruning, tab switch/exit, edit exclusion, bulk runners);
`ClipboardTabsAndPaneCloseTest` (hide keeps the selection and dismisses a pending dialog,
reopen restores the tab, disabled tab ends it, rebuild keeps it, explicit exit ends it);
`ClipboardBulkPlansTest` (merge order/joining/media/privacy/size limit, clean plan,
offered actions); `ClipboardBulkServiceTest` (one transaction, duplicate vs failure
counts, merge storage, in-place clean through the edit path); `ClipboardTextCleanerTest`;
`ImeDialogWindowTest` (window flags); `ClipboardMediaDeleteAffordanceTest` (real `getView`
selection row); native: `ClipboardDatabaseTest#selectionResolvedAfterReloadDeletesUnchangedRowsByIdentityAndKeepsCopies`,
the `ClipboardFilterDialogTest` 205-row delete flow and
`ClipboardFilterDialogTest#selectionSurvivesPaneRebuildAndBulkActionsCompleteOnTheDatabase`.
Device-only: whether a given host app still hides the keyboard for other reasons, real
rotation in apps that recreate their activity, and TalkBack wording.

### Clear system clipboard command (#168, 2026-10-06)

`clear_clipboard` is an opt-in command in the Clipboard category, assignable to a
short swipe, popover slot or extra key. It clears Android’s current clipboard and
shows success/failure in the suggestion bar. It never deletes saved history, pinned
entries, todos or their media, and never edits the target field or inline clipboard
editor. No confirmation is shown for this explicitly assigned single-item action;
Batch deletion (Delete selected) continues to require confirmation.

The shared platform operation uses `clearPrimaryClip()` on API 28+; API 24–27 (minSdk is 24)
replace the current clip with one empty plain-text item. Existing empty-text
ingestion rejects that fallback. The command does not read the clip, initialize
the history singleton, or require an InputConnection. Missing services, profile
restrictions and Binder/OEM failures produce failure feedback. Older apps checking
only `hasPrimaryClip()` may still see an empty item on API 24–27. See the
[Android ClipboardManager reference](https://developer.android.com/reference/android/content/ClipboardManager#clearPrimaryClip()).

# TODO: native-speaker review of the new 22-locale command/feedback wording.

Validation: core host suites 2,740 pure / 946 mock; final Android checks 6/6 include
real clipboard clearing with unchanged saved rows/media references, extra-key ID/title
search, correct recycled labels and opt-in state. The UI regression fails on the frozen
older APK. The minified Seeker build exposes 225 commands and the correct extra-key
row; no binding was saved and the device’s Android clipboard was preserved. The
maintainer should exercise the assigned command using a disposable copied clip.

### Native filter and deletion follow-up (October 6)

`ClipboardFilterDialogTest` now operates the actual nonfocusable IME filter dialog
through UIAutomator: invalid range, Cancel, valid Apply, tab persistence and Clear all
filters. Its confirmed-delete case creates 205 matching rows across multiple pages,
cancels once, then verifies immutable confirmation against a new row and an edited
row while preserving independent pinned/todo copies. Fixtures use unique prefixes
and remove only their own data. Full cloud evidence: [testing strategy](testing-strategy.md).

## Pasting large entries (2026-10-25, sized 2026-10-26)

Every clipboard text commit into the app (pane tap, the paste key in terminals and blind remote
fields, `paste_pinned_N`) goes through `LargeTextCommit`: ordered chunks inside one batch edit,
each at most 192 KiB on the wire (the larger of UTF-8 and UTF-16, whole code points), a refused
chunk retried in place and then reported in the bar. Chrome's own work dominates the paste time:
line-broken text costs one edit per newline (524,000 chars in 13,100 lines ≈ 340 s on the Saga at
any chunk size); without newlines each commit re-lays out the field, so fewer chunks are faster
(260,000 Hebrew chars 54 → 29 s). Measurements: `docs/eval/2026-10-26-large-paste-chunk-size.md`.
The pane itself shows such entries through bounded previews (next section).

## Bounded row previews (2026-10-26)

A row never binds an entry's full text. A TextView line-breaks all of its text even when it
shows one ellipsized line (`StaticLayout` → `LineBreaker.computeLineBreaks`), so three ~0.5 MB
entries kept the keyboard's main thread busy ~43 s on pane open and ~52 s on entering or leaving
Select mode (Saga 202, main-thread CPU), and a tap in that window was an input-dispatch ANR (5
kills on 2026-10-26; trace in `build/oct26-saga202-chunk/anr-dropbox.txt`).

- `clipboard/ClipboardPreviewPolicy` (pure) cuts the text every row binds: collapsed rows (and
  every Select-mode row) at 300 UTF-16 units / 2 lines, expanded rows at 20,000 units / 1,000
  lines. Cuts fall on a code-point boundary (a surrogate pair is never split; grapheme clusters
  may be), a cut text never ends in a line break, and `…` marks the cut. The cost is bounded by
  the limit: only the first `limit + 1` chars are read.
- It applies to History, Pinned, To-dos (status prefix and strikethrough on the shown text),
  search results, media labels and the Select-mode checkbox label (80 units, one line).
- An expanded row that was cut ends with "Showing the first N of M characters…" (code points,
  `clipboard_entry_preview_truncated`, 22 locales).
- Paste, copy, long-press copy, search (plain and regex, over `entry.content`) and every bulk
  action use the full text. The database still loads full rows on IO: reading three 0.5 MB
  rows took no measurable main-thread time, so no `substr()` column or schema change.
- The inline editor edits an entry an expanded row shows whole (`isEditableInline`) in one
  piece, as before; longer entries are edited a page at a time (next section). The note says
  so. (Between `5c97417e` and the paged editor such entries had no edit button.)
- Measured on Saga 202 (release, main-thread CPU s, the three entries of the chunk-size eval):
  pane open 41.7 → 0.10–0.13; enter Select 51.4 → 0.05; leave Select 52.1 → 0.04–0.08; expand the
  524K ASCII row 0.06, the emoji row 0.48, the Hebrew row 0.08; each search keystroke ≤ 0.06; the
  query `l0130` (text only past 520,000 chars) found the ASCII entry; the emoji entry pasted into
  Chrome with the full length and checksum (256,000 units). Tests: `ClipboardPreviewPolicyTest`
  (pure), `ClipboardLongEntryPreviewViewTest` (mock, the real `getView`).

## Paged editing of long entries (2026-10-26)

Maintainer request: "find a way to facilitate editing of 20k+ char entries". The inline editor
re-sets its whole text on every keystroke (IME-owned EditText, `setText` + `setSelection`), so a
0.5 MB entry cannot sit in the field. An entry is paged exactly when `isEditableInline` is false
(more than 20,000 UTF-16 units or 1,000 lines); shorter entries keep the single-page editor with
no pager.

- `clipboard/ClipboardEditPages` (pure). A page is at most 20,000 units / 1,000 lines. A page
  that hits the line limit ends after its last allowed line; one that hits the char limit ends
  after the last line break in the final quarter of its window, else after the last whitespace
  there, else at the limit. A cut never splits a surrogate pair or a CRLF. One page end reads at
  most one window. `Session` holds the entry as opened (`original`), a working copy with the
  other pages' edits, the page starts and the current index.
- Moving to another page first splices the field's text into the working copy (no prompt).
  Only that page is re-split: earlier pages are untouched, later pages keep their boundaries
  (shifted), an emptied page disappears. Next / previous are ±1 in the working copy, so after an
  edit that overflowed a page "next" shows the overflow. Each move costs O(entry) once (splice +
  the blank check below); typing costs one page.
- The view (`ClipboardHistoryView`): `editingPages` is non-null only for a paged edit; the field
  and `editingInProgressText` hold the current page. `edit_entry` opens page 1 with the caret at
  0; next / first / last put it at 0, previous at the page end. A move restarts the page's undo
  history (`InlineEditHistory`) and the swipe session. Select all, cut, copy and the editor
  commands act on the current page.
- Pager row above the field (`clipboard_entry_edit_pager`): "Page N of M"
  (`clipboard_edit_page`, a polite live region) between previous / next buttons (content
  descriptions `clipboard_edit_page_previous` / `_next`; long-press = first / last page, labelled
  for TalkBack by `clipboard_edit_page_first` / `_last`). Disabled buttons are dimmed. A paged
  field is capped to the pane's visible height minus the pager row and scrolls its own text:
  otherwise the pane's ScrollView, on focusing a field taller than itself, aligned the field's top
  with its own and scrolled the pager (and Save/Cancel) out of sight (seen on the Saga).
- Save splices the current page in and calls `editEntryContent(original, fullText, tab)` ONCE.
  It is enabled when the page or any other page has non-whitespace text (`othersBlank` is
  computed per move, not per keystroke). The service's size limit (`clipboard_max_item_size_kb`)
  and the existing errors apply. Cancel drops every page's edits.
- Optimistic concurrency: the UPDATE is keyed on the content the editor opened with, so a row
  that changed or was removed meanwhile matches nothing. `ClipboardEditPolicy.updateOutcome(0)`
  is the new `EditEntryResult.EntryChanged` (it was a generic `Error`); the editor stays open and
  shows `clipboard_edit_changed`. This applies to single-page edits too.
- Device (Saga 202, release `36970673…`, 2026-10-26, evidence `build/oct26-saga202-paged/`, not
  in git): 520,000-char History entry, 100,000-char Pinned and To-do entries imported through
  Backup & Restore → Import Clip. Main-thread CPU in a 1.5 s window after each key tap 20–70 ms
  (idle caret blink ≈ 10 ms in the same window), next / previous 30–80 ms, long-press to the last
  or first page ≈ 220 ms, open ≈ 90 ms, Save ≈ 80–100 ms. Edits on page 1, page 14 of 27 and the
  last page, navigation back with unsaved edits (page 1 kept them), Save; pasted into a Chrome
  textarea: length 520,011 and the expected UTF-16 checksum. Pinned (edit on page 3) and To-do
  (first and last page) likewise exact. No ANR or crash.
- Code `14277584`. Tests: `ClipboardEditPagesTest` (pure: boundaries, surrogates, CRLF, no-newline text, exact
  limits, agreement with `isEditableInline`, 520K round trip, splice / grow / shrink / empty /
  navigation), `ClipboardEditJvmTest` (`updateOutcome`), `ClipboardPagedEditViewTest` (mock, the
  real `getView`: one page bound, pager, unsaved edits across pages, one spliced save per tab,
  conflict, short entry unchanged), `ClipboardDatabaseTest` (instrumented, `EntryChanged`; not
  run in this change).

## Capture limits and the keyboard-shown catch-up (2026-10-08)

Saga report (2026-10-07): one of four clippings copied with Chrome's selection-toolbar
**Copy** never reached History; the keyboard's own Ctrl+C always did.

**What the platform allows (verified against AOSP 13/14 `ClipboardService`).** Reads and
`OnPrimaryClipChangedListener` callbacks are allowed for the app that has window focus and,
regardless of focus or visibility, for the **default input method** ("The default IME is
always allowed to access the clipboard"). A hidden CleverKeys keyboard is therefore NOT a
capture gap by itself: while CleverKeys is the selected keyboard and its process is alive with
the listener registered, a copy made in any app is delivered. `getPrimaryClip` returns nothing
while the device is locked.

**What cannot be captured.**

- Copies made while another keyboard is selected (the listener is unregistered with the IME
  service), or while the CleverKeys process is dead/restarting (e.g. reaped by the low-memory
  killer — observed on the Saga). Only the clip that is current when CleverKeys next sees the
  clipboard can be recovered; earlier copies in that window are gone.
- Clips set while the device is locked, until the next read after unlock.
- Content the system never hands to the IME: text beyond the Binder transaction limit, and
  content-URI items whose temporary read grant lapsed before they were read.
- Clips deliberately skipped: `IS_SENSITIVE` (API 33+), password-manager foreground package
  (needs Usage Access; fails open without it), over the per-item size limit, or history off.

**Catch-up.** `onStartInputView` calls `ClipboardHistoryService.on_keyboard_shown()`
(pinned by `CoreImeHygieneDriftTest#keyboardShownRunsTheClipboardCatchUp`):

1. If the listener is not registered (registration bailed at `onCreate` because the
   default-IME check failed — nothing retried it before), register it now; registration
   reads the current clip once, under the same "not yet observed" rule as step 2.
2. Otherwise, with history enabled, check the current clip and pass it to the normal
   capture path only if it is a set event the service has not observed
   (`ClipboardCatchUp.shouldRecord`). Identity is `ClipDescription.getTimestamp()` (API 26+;
   content hash on API 24–25). Every read — listener, registration, catch-up — marks the clip
   observed **before** any filter, so a skipped clip stays skipped. The password-manager skip
   marks the clip from its description only, so the secret is never read into the IME process.
   An `IS_SENSITIVE` clip is refused the same way, from its description; the flag is checked again
   on the clip that was read, in case it was replaced in between.

**Cost (2026-10-08).** On API 26+ the catch-up first reads only `primaryClipDescription`
and returns when its set timestamp equals the last observed one; the clip's content is
fetched over Binder only when it differs. On API 24–25 (no timestamp) the catch-up reads
nothing while the listener is registered: before API 29 the platform delivers
`onPrimaryClipChanged` to every registered listener regardless of focus or default-IME
status, so a registered listener has already observed every set event, and the only gap
(no listener) is covered by the registration read.

**Deleted clips across restarts (2026-10-08).** The observed identity is persisted in its
own SharedPreferences file, `clipboard_last_seen` (one string: `t:<timestamp>` or
`h:<32-bit content hash>`, never the clip's content; outside Auto Backup's allowlist and the
settings export; unreadable while the device is locked, when the clipboard is too). Before
this it lived only in memory, and the registration read that runs on every `on_startup` (IME
switch-back, process restart) re-recorded whatever was on the clipboard — so a clip deleted
from History (no delete in the pane empties the OS clipboard; see "Deleting the current clip" above) came back after the
service restarted. Now an observed clip is not re-recorded by registration or catch-up while
it stays on the clipboard. Limits, by design: on API 24–25 copying the same text again while
CleverKeys was not listening cannot be told apart from the earlier copy; turning clipboard
history back on deliberately records the current clip; the very first start after updating
has no stored identity and may record the current clip once.

Residual risks: on API 24–25 a password-manager copy that the listener skipped cannot be
marked (no timestamp without reading content). While the listener stays registered the
catch-up no longer reads at all on those versions, but a registration read after a restart
could record it unless it carries `IS_SENSITIVE` (API 33+ only) — the same exposure the
listener already has when the copy's app is not detected as the foreground app. The single
Saga miss was not reproduced and its exact cause is unconfirmed (logcat had rotated;
`exit-info` shows LOW_MEMORY kills of the CleverKeys process that evening).

Tests: `ClipboardCatchUpTest` (missed copy recorded on show; observed clip not re-recorded;
same text copied again recorded; history off reads nothing; IS_SENSITIVE and
password-manager clips stay skipped; unregistered listener re-registered on show; pure
decision; an unchanged clip is never re-fetched; API 25 catch-up reads nothing and its
password-manager copy is never recorded; a restarted service / IME switch-back does not
re-record an observed clip on API 34 or 25; the persisted identity is never content;
encode/decode). Device check: see `memory/todo.md` (October 7 afternoon).

## Media copies, transactions and per-row writes (v2.0 audit, 2026-12-24)

No schema change; rows written by older builds keep working as described.

- **Pin / Add to To-dos of media compares the file, not its name.** Many apps call every copied
  image `image.png`, so the second one used to be refused as already pinned. A media row is a
  duplicate when the target table holds the same `media_path` or the same file hash; a text only
  matches text rows. New copies store the file's SHA-256 as `content_hash`, as History does. Rows
  older builds copied hold the hash of the name; they are recognised by `media_path`, and a backup
  containing them is imported with the hash taken from the file name.
- **Status and tags are written by row id** (`setTodoEntryStatus`, `setPinnedEntryTags`,
  `setTodoEntryTags` take `rowId`; 0 falls back to the text).
- **Lookups and the writes that depend on them share one transaction**: adding a clip or media,
  clearing, expiry cleanup, both history limits.
- **Threads.** The startup expiry rescue/cleanup runs on IO, and so does the By Size limit when
  the capture is on the main thread (it asks the disk for every media file's size).
- **Journal mode stays the platform's default.** A write-ahead log would keep deleted clippings
  in the `-wal` file until a later checkpoint
  (`ClipboardDatabaseTest#clearedHistoryTextIsNotLeftInTheDatabaseFiles`).
- **Import**: a JSON `null` in an optional field counts as absent, and a v3+ row needs no legacy
  `timestamp`.
- **Media files**: partition names use ASCII digits in every locale; the file extension keeps only
  `a-z0-9.` of the MIME subtype; a file that can be neither moved nor copied stores no row; the
  orphan sweep also deletes `clip_*` partial copies older than an hour.
- **History switch**: turning it on from Settings records the current clip and registers the
  listener only while CleverKeys is the selected keyboard (`IMEStatusHelper.isDefaultIME`, which
  covers ROMs that mask it, GH #211).
- **Row messages** ("Copied to clipboard", a refused image paste, a failed share) show in the
  pane's result line (`ClipboardManager.showPaneMessage`), because Android 13+ shows no Toast of an
  input method.

## Swipe to delete a row (#175 part 2, 2026-10-21)

**Request.** GH #175(2): "Fcitx supports swipe-to-delete (left/right) on clipboard items, which
is sometimes faster and more satisfying than tapping each one individually." Before this a row
could be deleted only from its edit mode (Row 4 delete button), behind expansion for media, or
in bulk through Select.

**Behaviour.** In NORMAL mode — not in selection mode, not while any row is edited, not in the
tag panel, not while a bulk action runs — a horizontal swipe in either direction on a row of
any tab (History, Pinned, Todos; private entries included) removes it from THAT tab only, the
same as the row's own delete (`ClipboardHistoryService.removeFromTab`; Pinned and Todos are
independent COPY tables). Setting: **Swipe to delete clipboard entries**
(`clipboard_swipe_delete_enabled`, Boolean, default ON, Clipboard section; exported in
backups). Off: rows ignore horizontal swipes.

**Classification** (`ClipboardSwipePolicy`, pure). Undecided inside the platform touch slop
(taps and long-presses unchanged). Past it, horizontal only if |dx| > 2·|dy|, decided once;
a vertical drag is never claimed, so the pane's ScrollView scrolls as before. Once horizontal
the list cancels the row's children (no click or long-press), calls
`requestDisallowInterceptTouchEvent(true)` on its parent and the row follows the finger
(`translationX`, alpha 1 → 0.2 over a row width). Release beyond 35 % of the row width, or a
fling of at least 800 dp/s in the travel direction, commits; anything else springs back. A
second pointer springs it back.

**Deferred delete with Undo** (`ClipboardPendingDeletion`, pure). Committing hides the row
immediately (results, count and pages exclude it; reloads keep it hidden) and shows
"Deleted" in the result row's feedback line with an **Undo** button for 5 s. Undo un-hides it;
nothing was written, so there is no database restore path. The real delete runs when the
window ends, or at once when: the pane closes, switches or is rebuilt, the keyboard hides, the
tab switches, the search or any filter changes, selection mode, edit mode, the tag panel or a
bulk action starts, or another row is swiped (the earlier one commits first). One row is
pending at a time. The state is held by the service-scoped `ClipboardManager` (never by a view,
which a theme change rebuilds). If Android kills the keyboard process inside the window, only
the hide is lost: the entry was not deleted and stays. A delete that throws restores the row.

**Accessibility.** Each normal-mode row carries a TalkBack custom action "Delete" that takes
the same deferred path; the "Deleted" line is a polite live region and Undo is an ordinary
focusable button. The action is not gated by the swipe setting (the setting exists for
accidental swipes; a custom action is deliberate).

**Tests.** `ClipboardSwipePolicyTest` (slop, strict 2:1 ratio, 35 % threshold, same-direction
fling, fade, start gating, tracker), `ClipboardPendingDeletionTest` (timeout, every trigger,
undo, second swipe, failure) — pure; `ClipboardSwipeDeleteViewTest` (hide/undo/reload,
per-tab commit without a flash-back, view triggers, refusals, edit-mode delete shares the
path) and `ClipboardSwipeDeleteManagerTest` (feedback/Undo button, pane-level triggers,
per-tab service routing, ownership) — mock. The MotionEvent path itself is device-checked
only (`memory/todo.md`).

## Reordering Pinned and To-dos rows (2026-10-27)

**Request.** Maintainer: "todo items in clipboard should be rearrange-able". Both
`pinned_entries` and `todo_entries` already stored a REAL `position` (shown ascending) for
midpoint insertion, but nothing wrote it except appends (`max + 1`). Same code path for both
tabs, so Pinned gets it too.

**Order.** `ORDER BY position ASC, id ASC` everywhere (list, full list, export); the id tie-break
makes equal positions (possible after a merged import) display deterministically.

**Write** (`ClipboardReorderPolicy`, pure; `ClipboardDatabase.moveEntry`, one transaction). A move
names the moved row and the two VISIBLE rows it lands between (null = open end) by row id. The
database re-reads the table inside the transaction and plans against it, so a stale view is
refused (`Plan.Refused`: a row gone, neighbours out of order). Normally one UPDATE: the
neighbours' midpoint. An open end goes `END_STEP` (1.0) past the table's min / max — "top" means
above every row, including hidden ones. **Renumbering threshold:** when the neighbour gap is
`≤ MIN_GAP` (1e-6), a position is not finite, or two rows share a position, the whole table is
rewritten 1.0, 2.0, … in its new order (only changed rows written). From gaps of 1.0 that is after
about 20 consecutive drops into the same gap (2^-20 < 1e-6); a double near the positions in use
resolves far below the threshold, so a midpoint above it is always strictly between its
neighbours. Only `position` is written.

**Status groups.** The To-dos list is ONE order in which active, planned and completed rows
interleave; the status filter only hides rows. A move never changes status (only the Done and
Status buttons do). Rows hidden between the two neighbours keep their relative order, so ordering
the active rows (the default active-only view) never reshuffles planned or completed ones. We
chose this over "dragging across a group changes status" because there are no group sections on
screen to drag across, and a reorder silently changing status would surprise.

**Availability** (`ClipboardReorderPolicy.availability`). HIDDEN (no handle): History tab
(ordered by time), selection mode, any row in edit mode, a bulk action running. FILTERED (handle
dimmed to 0.3, touching it shows "Clear the search and filters to reorder" in the result row's
feedback line until the next results update where reordering is no longer paused; gesture
swallowed): a search or a date / size / private-only / tag filter — the
visible rows are then a scattered subset and a drop between two of them would land among unseen
rows. The status filter does NOT pause reordering (it is the default). AVAILABLE otherwise. A
pending swipe deletion does not block it (the hidden row is not a neighbour).

**Gesture** (`ClipboardHistoryView.handleReorderTouch`, ahead of the swipe tracker in
`dispatchTouchEvent`). A DOWN on a visible handle (24dp icon at the row's start, ±10dp, full row
height) starts the drag at once — no long press, so it never competes with long-press copy, and
the swipe-to-delete tracker never sees the gesture. The parent ScrollView is told not to
intercept. The row follows the finger (`translationY`, `translationZ` 8dp, keyboard background
forced opaque; `dragOffset` lets it go half a row past either end of the list so the first and
last slots are reachable), a 3dp label-coloured line marks the drop slot (`dropIndex`: other rows whose middle
is above the dragged row's centre), and holding within 40dp of the pane's top or bottom scrolls
it (`autoScrollStep`, up to 12dp per frame, deeper = faster; a viewport shorter than two bands —
the landscape pane, ~195 px on a Saga — uses bands of a third of its height). UP moves the entry to the slot
(page offset + slot in the current results); CANCEL, a data reload mid-drag or detaching puts the
row back unchanged. A second finger is ignored. Pages: a drag moves within the page; the
TalkBack moves cross page boundaries.

**Accessibility.** The row text (which already carries Delete) and the handle carry custom
actions **Move up**, **Move down** (not on the last row) and **Move to top** (from the third row,
where it differs from Move up), ids `clipboard_entry_move_up/down/top`; after a move the view
announces "Moved to position N of M". Offered only when AVAILABLE. The handle's content
description is "Drag to reorder".

**Persistence.** The database is the only store: pane close/reopen and keyboard restart reload
it. Backups already exported `position` for both tables and imports (export version ≥ 3) keep it,
so the order round-trips; a merged import may duplicate positions, which the next move renumbers.

**Tests.** `ClipboardReorderPolicyTest` (pure: midpoint, ends past the table, hidden rows keep
order, threshold and duplicate renumbering, 58 repeated halvings, refusals, neighbours, drop slot,
auto-scroll bands, availability, offered moves). `ClipboardReorderViewTest` (mock: neighbours sent
to the service, instant new order, Pinned path, active-only filter keeps statuses, refused and
no-op moves, filters pause it, History / Select / edit hide it, TalkBack moves and ids, handle
visibility/dimming in `getView`). `ClipboardReorderDatabaseTest` (instrumented: real SQL, reload
order, status/tags kept, renumbering, stale refusals, backup round trip). The MotionEvent path is
device-checked (`memory/todo.md`).

## Editing a clipping in the pane: wrapped lines, saves and the clipboard follow (2026-11-26)

Maintainer report: editing `https://github.com/rustdesk/rustdesk-server` into
`https://github.com/tribixbite/rustdesk-server` (the first `rustdesk`, the org segment) in a pane
where the URL wraps, "the checkmark does nothing", the space-bar slider "seems to reverse
direction", a tap at a line end lands before its last character, and afterwards "short swipe
paste function didn't paste it". Commits `584860d70`, `1a76f195e`, `8f7717df5`, `c9d61bcdd`,
`2ef336221`.

**Refused saves are shown.** A save the service refuses (DuplicateConflict, EntryChanged,
InvalidContent, Error) keeps the edit open and shows its reason on `clipboard_entry_edit_error`
(D-7). The re-bind that shows it used to run `setText` with the previous bind's TextWatcher still
attached; that watcher read the re-bind as typing and hid the line. getView now removes the old
watcher before `setText` (`.claude/skills/ime-key-routing/SKILL.md` "ListView Scrap View Architecture"). Device check
(Note10+, release r22, 2026-11-26): with a `…/tribixbite/rustdesk-server` row already in History
the checkmark did nothing and showed no message, and deleting that row made the same edit save at
once — the duplicate refusal, hidden, was the whole cause. The other hypothesis (the
insertion-handle popup over the checkmark after a tap near the right edge of wrapped line 1) did
not happen: the handle hangs below line 1 and never reaches the button column.

**A History edit into another row's text merges (maintainer decision 2026-11-26).** History is a
log of copies and never holds one text twice (a capture of an existing text moves that row to the
top, #108), so an inline History edit whose new text is another row's now means "this clipping is
that one": Save succeeds with no message, the edited row is deleted and the existing row moves to
the top as a fresh copy of the text would (timestamp now, expiry now + the History duration), in
one transaction (`ClipboardDatabase.updateHistoryEntryContentMerging`, chosen by
`ClipboardEditPolicy.duplicateAction`). Its #156 markers: private when EITHER row was (an edited
private row's text stays private), provenance the edited row's when it has one
(`ClipboardEditPolicy.mergedMarkers`). History rows carry no tags; the Pinned and To-dos copies of
either text are separate rows (COPY semantics) and are not touched, so the existing text keeps its
pins, to-dos and their tags, and the edited text's own copies stay too. Clipboard follow after a
merge (rules 1–2 below): when the edited row was the clip, or the clipboard is empty, the merged
text is put there; when the existing row is the clip, it already holds that text (no write); a
private merged row is never put there; another clip is left alone. A media row never absorbs text
(its content is a display name, and its content hash a file digest, so it is not even found as a
duplicate). Not merged: Pinned and To-dos (curated copies with their own tags, drag order and
To-do status; a merge would have to drop one row's), which keep refusing with "An entry with this
content already exists"; and Clean, which tidies a selection and still counts a cleaned text that
duplicates another row as failed. Tests: `ClipboardEditMergePolicyTest` (pure),
`ClipboardEditMergeTest` (mock: the maintainer's case — History [rustdesk URL (clip), fork URL],
edit the first into the second, Save → History [fork URL] and the clip is the fork URL — plus the
existing row as the clip, an empty clipboard, an old row, a private row, the fresh expiry, Pinned
refusing, Clean refusing), `ClipboardDatabaseTest` (instrumented: the merge SQL, sticky privacy, a
media row, no duplicate), and, instrumented and not run yet,
`EditedClipPasteInstrumentedTest.theMaintainersEditIntoAnExistingRowMergesAndThePasteGivesIt`,
`ClipboardSoftWrapEditTest.aRealTapOnSaveIntoAnExistingHistoryRowMergesIntoIt` and
`ClipboardSoftWrapEditTest.aRealTapOnSaveThatPinnedRefusesShowsWhy`.

**The edit field is `ClipboardEditField`** (an EditText subclass, `clipboard/ClipboardEditField.kt`):
- A tap past the midpoint of the last character of a line that wraps without a trailing space
  (a URL, a long word, CJK) goes AFTER that character (`SoftWrapTap`, pure). The platform clamps a
  tap to the last character's start on every line but the last (`Layout.getOffsetForHorizontal`),
  because that line-end offset is also the next line's first; TextView draws the caret there, at
  the next line's start. Caret and handle drags keep the platform's rule.
- Every caret / selection change is reported (`selectionListener`) and becomes the caret a row
  re-bind puts back, so a re-bind no longer moves a tapped caret back to where the keyboard last
  left it. getView reads that caret before its `setText`.
- The text toolbar's Cut / Copy / Paste go through the editor's own cut / copy / paste
  (`textMenuHandler`): the #156 confirmation before a private entry's text reaches Android's
  clipboard and an undo step; the fragment stays on the clipboard (below). Share on a PRIVATE
  entry asks first ("Share private text?"); on an ordinary entry Share and Select all stay the
  platform's.
- While a PRIVATE entry is edited the field guards its text (`guardsPrivateText`, decisions in
  `PrivateTextGuard`, #156, 2026-12-19): the text classifier is `TextClassifier.NO_OP` (API 26+:
  no Call / Open / Translate assist items, no smart selection), the selection toolbar keeps only
  the platform editor's own items (an allowlist by id: a phone maker's action often carries no
  intent, and Autofill sends the field to the autofill service), none that carries an intent
  (PROCESS_TEXT: Translate, dictionaries) or belongs to the assist group, a long press inside the selection (the platform's drag-out) is consumed, and a text drag
  that starts anyway (a mouse) is cancelled at `ACTION_DRAG_STARTED`, before any drop. Ordinary
  entries keep the platform's toolbar, classifier and drag. Tests: `PrivateTextGuardTest`,
  `ClipboardEditCutFollowTest`, instrumented `ClipboardPrivateTextGuardFieldTest`; the long-press
  and drag paths still need a device check.

**Cursor movement.** A cursor slider routed to the editor picks its arrow by the repeat's sign as
well as its kind (a slide that turns back sends a negative repeat; zero moves nothing). Left /
right step one code point (a surrogate pair whole, `ClipboardEditCaret`); up / down move one
visual line with `Selection.moveUp/moveDown` over the field's Layout, the logical-line code (only
`\n`) being the fallback for a field with no layout.

**Home, End and the document keys (maintainer decision D7, 2026-12-01).** Home / End go to the
start / end of the VISUAL line, as in an Android text field, with or without Shift (Shift moves
the selection's free end and keeps the anchor). Until then they went to the logical line's ends,
the whole entry for a URL that wraps. One rule differs from the platform's: on a line that wraps
inside a word End lands AFTER the line's last character (`Selection.moveToRightEdge` stops before
it, on the same clamp a tap gets); on a line that wraps at a space or ends with a line break it
lands before that character, and on the last line at the text's end (`ClipboardEditLineJump`,
pure). The offset after a wrapped line's last character is also the next line's first, and
TextView draws the caret there. The view therefore holds "this caret is the END of the line
above" while the selection is unchanged and no new touch began: End again stays, Home returns to
that line's start, up / down leave from that line. A tap or a caret drag that ends at a wrapped
line's end sets the same hold; a tap at the next line's start does not. Start and end are logical
offsets, also in a right-to-left paragraph. Document Start / End (`doc_home` / `doc_end`, the nav
key's corners) and Ctrl + Home / End go to the whole entry's start / end and select to it with
Shift; they did nothing in the editor before. Tests: `ClipboardEditLineJumpTest` (pure),
`InlineFieldShortcutTest` (mock routing), `ClipboardSoftWrapEditTest` (instrumented: a real Layout).

**Clipboard follow (`EditedClipFollow`).** The paste key and the paste short swipe ask the app to
paste ANDROID's clipboard, so a saved edit of a History row is put there too when Android's clip
is "the clipping the user is working with":
1. the row's text as the edit opened it, as is or in the form the History stores a copy in
   (URL-cleaned, trimmed) — 2026-11-23;
2. nothing: an empty clipboard (Android 13+ clears it an hour after the last copy), for one
   clipping edited or cleaned (`fillEmpty`; Clean on several rows passes false) — 2026-11-24;
Never followed: Pinned and To-dos rows (copies of a clipping, not the clipping), a private row or
one whose privacy cannot be read (#156), a non-text or unreadable clip, an OLD row's edit (the
clip is another clipping), and a fragment the editor itself cut or copied (below). Tests:
`EditedClipFollowTest` (pure), `ClipboardEditCutFollowTest` (mock, the real view and service over
a fake clipboard), `EditedClipPasteInstrumentedTest` (real IME and paste).

**A cut or copy inside the editor stays on the clipboard (maintainer decision 2026-11-26).** For
a day (`c9d61bcdd`) a third rule let Save replace a fragment the editor itself had cut or copied
while the row was the clip. Fable flagged the cost (a fragment copied to paste ELSEWHERE was
replaced by the whole entry at Save) and the maintainer chose the earlier behaviour: "anything cut
or copied appears above the entry being edited. The bug I reported was unrelated and was simply
editing the entry." The rule was removed (the options considered — follow only after a Cut, only
when the fragment was pasted back, only while the clip is a substring of the text — are moot). A
fragment cut or copied in the editor (Ctrl+X / Ctrl+C, the cut and copy keys, the field's text
toolbar) is the user's clip: the capture records it as a new History row above the entry, the
paste gives it, and the entry's Save leaves it there. Tests: `ClipboardEditCutFollowTest` (mock:
the fragment is the clip and the row above the edited entry after Save, for Cut, Copy and the
toolbar's Cut), `EditedClipFollowTest`, and
`EditedClipPasteInstrumentedTest.aFragmentCutInTheEditorIsWhatThePasteGivesAfterSave`.

## Oversized rows, text-URI clips, media sweep and backup gaps (2026-11-28)

Pre-tag Fable audits and the Note10+ r29 run. Existing text above is unchanged; where it differs
(the ">1MB text/* content-URI" test case under Testing), this section is current.
- **Import cap** (`4816f46ac`): an imported entry whose text is over
  `ClipboardSizePolicy.MAX_STORED_ITEM_BYTES` (1,024 KB UTF-8, the top of the capture cap) or whose
  tags JSON is over `MAX_STORED_TAGS_BYTES` (256 KB) is skipped and counted; the JSON, ZIP and
  full-backup restores say "N entries skipped: too large" (`clipboard_backup_skipped_too_large`).
- **Reader skip** (`4816f46ac`): a row over Android's 2 MiB CursorWindow threw on read and every
  reader returned the rows read so far (History emptied, `exportToJSON` null). The History, Pinned,
  To-do, tag-list and export queries select their large columns through `CASE WHEN <row fits>`
  plus a fits flag (`MAX_READ_ROW_BYTES` = 1,344 KB for content + tags + thumbnail): an oversized
  row comes back NULL, is left out and logged, and export counts it in `oversized_skipped`.
- **Text-URI clip** (`30f02f3fe`): Samsung passes a large text copy as a `content://` text URI.
  `readTextFromUri` returns Text / TooLarge / Unreadable, reads at most limit + 1 raw bytes (the
  per-item limit in UTF-8 bytes, as the plain path) and never a prefix; TooLarge is refused like an
  over-cap plain clip (`showTooLargeToast`, nothing stored). It used to store the first
  maxSizeBytes/2 characters with no message. An over-cap media URI is refused without a size
  message (2.1 TODO). Test: `ClipboardStoredLimitsTest`.
- **Media sweep** (`7aeb58d0d`): `getReferencedMediaPaths` returns null on any error (a partial
  read included); the startup sweep and both post-import sweeps skip `cleanupOrphans` on null, so a
  database read error no longer deletes every clipboard media file.
- **Backup gaps** (`90c55787f`): a full backup that leaves out the clipboard, its media or learned
  data names each missing `BackupSection` in its result, with the `oversized_skipped` count;
  restores read the file's `oversized_skipped`. An `OutOfMemoryError` building the clipboard JSON is
  caught: clipboard-only exports fail TOO_LARGE, a full backup lists the clipboard as missing.
  Streaming the export is a 2.1 TODO (`clipboardJsonInMemory`).
