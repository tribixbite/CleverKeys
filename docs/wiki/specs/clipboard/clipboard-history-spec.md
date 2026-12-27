---
title: Clipboard History - Technical Specification
description: Persistent clipboard tabs, size filters, persistent selection with bulk actions, and capture catch-up
user_guide: /wiki/clipboard/clipboard-history/
status: implemented
version: v1.4.0
schema_version: v5
---

# Clipboard History Technical Specification

## Overview

The clipboard history system maintains a persistent store of copied content — text, images, videos, PDFs, and other media — with support for independent pinned and todo tables, search, auto-expiry, pagination, media thumbnails, and privacy protection.

## Key Components

| Component | File | Purpose |
|-----------|------|---------|
| ClipboardDatabase | `ClipboardDatabase.kt` | SQLite storage, CRUD, migration, export/import |
| ClipboardHistoryService | `ClipboardHistoryService.kt` | System clipboard listener, IO dispatch, media capture |
| ClipboardHistoryView | `ClipboardHistoryView.kt` | UI panel, adapter, thumbnail rendering, paste |
| ClipboardMediaManager | `ClipboardMediaManager.kt` | Media file storage, thumbnails, cleanup |
| ClipboardManager | `ClipboardManager.kt` | Clipboard pane lifecycle, tab wiring, pagination |
| ClipboardEntry | `ClipboardEntry.kt` | Data model for clipboard items |
| PinnedEntry | `PinnedEntry.kt` | Data model for pinned items (COPY semantics) |
| TodoEntry | `TodoEntry.kt` | Data model for todo items (COPY semantics) |
| Config | `Config.kt` | Clipboard preferences and toggles |

## Size Filtering, Selection and Bulk Actions

The active tab’s query combines text, date/tag/type filters, and minimum/maximum
payload bytes before pagination. Size bounds remain active when switching tabs;
clearing all filters resets them. The native dialog disables Apply for an inverted
range and preserves previous bounds on Cancel.

Batch work goes through a persistent selection (2026-10-07). **Select** enters
selection mode: rows show a checkbox, tapping (or long-pressing) a row toggles it, and
per-row actions are hidden. The selection bar has five actions:

| Action | Effect |
|--------|--------|
| Select/deselect all matching | Tri-state; adds every row matching the current search and filters on all pages, or removes them when all are selected |
| Clear selection | Deselects everything (including rows the current search hides); stays in selection mode |
| More actions (⋮) | **Add to Pinned** (not on Pinned), **Add to Todos** (not on Todos), **Merge**, **Clean**; disabled tabs are never offered as targets |
| Delete selected | Confirmation, then a transactional delete |
| Exit selection | Ends selection mode and forgets the selection |

The selection holds row ids plus a 64-bit payload version per row, never content. It is
not a filter: it survives search, regex, size/date/private/tag/status filter changes and
paging. It also survives closing and reopening the pane, switching to the emoji/GIF pane
and back, hiding the keyboard, rotation, switching fields or apps, and the theme rebuild;
the pane reopens on the selection's tab. It ends only on **Exit selection**, a completed
bulk action (Delete, Add to Pinned, Add to Todos, Merge, Clean), or its tab being disabled
in Settings. It lives in memory in `ClipboardSelectionHolder`, so it is lost if Android
kills the keyboard process. A selection belongs to the tab it started in; the other tab
icons are hidden until Exit. Every completed load of that tab drops rows that vanished or
whose payload changed.

Each action freezes the selected, unchanged rows into a snapshot when its dialog opens.
**Delete selected** re-checks each row by identity in one transaction, preserves new or
changed rows and copies in other tabs, and removes media only when no tab references it.
**Add to Pinned/Todos** copy rows (text and media) in one transaction; rows already present
are counted, not duplicated. **Merge** creates one new History clipping from the selected
text rows, oldest first, joined by newlines; media is skipped, the result must fit
`clipboard_max_item_size_kb`, and it is private if any source is private. **Clean** edits
text rows in place (trailing whitespace removed, soft line breaks inside paragraphs
joined) through the inline-edit path. A failed action keeps the selection. Reported
payload bytes are not a disk-reclamation estimate. The `clear_clipboard` command clears
only Android’s system clipboard; it does not invoke database deletion.

### Swipe to delete a row (#175 part 2, 2026-10-21)

In normal mode (not selecting, not editing, not in the tag panel, no bulk action running) a
horizontal swipe on a row deletes it from the current tab only, through the same per-tab path
as the row's delete button (`removeFromTab`: history remove / unpin / un-todo, media removed
when unreferenced). Classification (`ClipboardSwipePolicy`): nothing inside the touch slop;
past it horizontal only if |dx| > 2·|dy|, else the ScrollView keeps the drag. A claimed row
follows the finger; release beyond 35 % of its width or a ≥ 800 dp/s same-direction fling
commits, otherwise it springs back. The row is hidden at once and "Deleted" + **Undo** show in
the result row for 5 s (`ClipboardPendingDeletion`, held by the service-scoped
`ClipboardManager`); Undo writes nothing. The delete runs at the end of the window, or at once
on pane close/rebuild, keyboard hide, tab switch, search or filter change, selection, edit,
tag panel, a bulk action, or the next swipe. Process death in the window keeps the entry.
TalkBack: a "Delete" custom action per row takes the same path. Setting
`clipboard_swipe_delete_enabled` (default on) turns the gesture off.

**Keyboard dialogs.** Confirmation, filter and size-chooser dialogs shown from the keyboard
are non-focusable (`ImeDialogWindowPolicy`: `FLAG_NOT_FOCUSABLE` plus
`FLAG_WATCH_OUTSIDE_TOUCH`), so the app's editor keeps focus and the host app does not hide
the keyboard when a dialog button is tapped; a touch outside cancels the dialog.

`ClipboardFilterDialogTest` covers the actual size dialog and a 205-result batch,
including Cancel, new/edit races, and pinned/todo copy preservation.
[Internal architecture and validation](https://github.com/tribixbite/CleverKeys/blob/main/docs/specs/clipboard-system.md) documents
the database predicates and snapshot transaction. Full-run results are recorded in
[testing strategy](https://github.com/tribixbite/CleverKeys/blob/main/docs/specs/testing-strategy.md).

## Capture While the Keyboard Is Closed (2026-10-08)

As the default input method, CleverKeys may read the clipboard and receive change
callbacks regardless of focus or keyboard visibility (AOSP 13/14 `ClipboardService`), so a
copy made while the keyboard is merely hidden is captured normally. Copies are missed only
while no listener is registered: another keyboard is selected, the CleverKeys process is
dead or restarting, or registration failed at `onCreate`.

`onStartInputView` calls `ClipboardHistoryService.on_keyboard_shown()`: an unregistered
listener is registered again (which reads the current clip); otherwise, with history
enabled, the current clip is read once and recorded only if it is a set event not already
observed (`ClipboardCatchUp`, keyed by `ClipDescription` timestamp; content hash on API
24–25). Every read marks the clip observed before filtering, so skipped (`IS_SENSITIVE`,
password manager, size) and user-deleted clips are not re-added. Only the clip that is
current at that moment can be recovered; earlier copies made during the gap are lost.
Tests: `src/test/kotlin/tribixbite/cleverkeys/clipboard/ClipboardCatchUpTest.kt`.

## Data Models

### ClipboardEntry (v5)

```kotlin
// ClipboardEntry.kt:17 (abridged)
class ClipboardEntry(
    @JvmField val content: String,
    @JvmField val timestamp: Long,
    @JvmField val mimeType: String = MIME_TEXT_PLAIN,
    @JvmField val thumbnailBlob: ByteArray? = null,
    @JvmField val mediaPath: String? = null,
    @JvmField val tags: List<String> = emptyList(),
    @JvmField val todoStatus: String? = null,
    // #156: private-copy marker (v5). isPrivate → lock badge + confirm before the OS clipboard;
    // sourcePackage → provenance line ("via <app>" / "direct launch").
    @JvmField val isPrivate: Boolean = false,
    @JvmField val sourcePackage: String? = null,
    @JvmField val rowId: Long = 0,
) {
    val isMedia: Boolean get() = mimeType != MIME_TEXT_PLAIN
    val isImage: Boolean get() = mimeType.startsWith("image/")
    val isVideo: Boolean get() = mimeType.startsWith("video/")
    val isPdf: Boolean get() = mimeType == "application/pdf"
    val hasThumbnail: Boolean get() = thumbnailBlob != null

    companion object {
        const val MIME_TEXT_PLAIN = "text/plain"
    }
}
```

### PinnedEntry (v4)

```kotlin
// PinnedEntry.kt — independent table, COPY semantics from history (abridged: the class also
// carries the row id and, since v5, isPrivate and sourcePackage)
data class PinnedEntry(
    val content: String,
    val contentHash: String,
    val createdTimestamp: Long,
    val pinnedTimestamp: Long,
    val position: Double,       // REAL for drag-and-drop midpoint insertion
    val tags: List<String>,     // JSON array in TEXT column
    val mimeType: String = ClipboardEntry.MIME_TEXT_PLAIN,
    val thumbnailBlob: ByteArray? = null,
    val mediaPath: String? = null
)
```

### TodoEntry (v4)

```kotlin
// TodoEntry.kt — independent table, COPY semantics from history (abridged: the class also
// carries the row id and, since v5, isPrivate and sourcePackage)
data class TodoEntry(
    val content: String,
    val contentHash: String,
    val createdTimestamp: Long,
    val addedTimestamp: Long,
    val position: Double,
    val status: String,         // 'active' | 'planned' | 'completed'
    val tags: List<String>,
    val mimeType: String = ClipboardEntry.MIME_TEXT_PLAIN,
    val thumbnailBlob: ByteArray? = null,
    val mediaPath: String? = null
)
```

## Storage Schema (v5)

### clipboard_entries — history only

```sql
CREATE TABLE clipboard_entries (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    content TEXT NOT NULL,
    timestamp INTEGER NOT NULL,
    expiry_timestamp INTEGER NOT NULL,
    content_hash TEXT NOT NULL,
    mime_type TEXT DEFAULT 'text/plain',     -- v4
    thumbnail_blob BLOB,                     -- v4: ≤10KB WebP thumbnail
    media_path TEXT,                          -- v4: internal file path
    is_private INTEGER NOT NULL DEFAULT 0,   -- v5: #156 private copy
    source_package TEXT                       -- v5: #156 provenance
);
CREATE INDEX idx_content_hash ON clipboard_entries(content_hash);
CREATE INDEX idx_timestamp ON clipboard_entries(timestamp DESC);
CREATE INDEX idx_expiry ON clipboard_entries(expiry_timestamp);
```

### pinned_entries — independent from history

```sql
CREATE TABLE pinned_entries (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    content TEXT NOT NULL,
    content_hash TEXT NOT NULL,
    created_timestamp INTEGER NOT NULL,
    pinned_timestamp INTEGER NOT NULL,
    position REAL NOT NULL,                  -- drag-and-drop midpoint insertion
    tags TEXT DEFAULT '[]',                  -- JSON array
    mime_type TEXT DEFAULT 'text/plain',     -- v4
    thumbnail_blob BLOB,                     -- v4
    media_path TEXT,                          -- v4
    is_private INTEGER NOT NULL DEFAULT 0,   -- v5
    source_package TEXT                       -- v5
);
CREATE INDEX idx_pinned_hash ON pinned_entries(content_hash);
CREATE INDEX idx_pinned_pos ON pinned_entries(position ASC);
```

### todo_entries — independent from history

```sql
CREATE TABLE todo_entries (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    content TEXT NOT NULL,
    content_hash TEXT NOT NULL,
    created_timestamp INTEGER NOT NULL,
    added_timestamp INTEGER NOT NULL,
    position REAL NOT NULL,
    status TEXT DEFAULT 'active',            -- 'active' | 'planned' | 'completed'
    tags TEXT DEFAULT '[]',
    mime_type TEXT DEFAULT 'text/plain',     -- v4
    thumbnail_blob BLOB,                     -- v4
    media_path TEXT,                          -- v4
    is_private INTEGER NOT NULL DEFAULT 0,   -- v5
    source_package TEXT                       -- v5
);
CREATE INDEX idx_todo_hash ON todo_entries(content_hash);
CREATE INDEX idx_todo_pos ON todo_entries(position ASC);
CREATE INDEX idx_todo_status ON todo_entries(status);
```

### Migration Chain

| Version | Change | Strategy |
|---------|--------|----------|
| v1→v2 | Add `is_todo` column | ALTER TABLE ADD COLUMN |
| v2→v3 | Independent pinned/todo tables | CREATE-COPY-DROP-RENAME (pre-API 34 compat) |
| v3→v4 | Media columns (mime_type, thumbnail_blob, media_path) | ALTER TABLE ADD COLUMN × 9 |
| v4→v5 | Private copy (#156): `is_private INTEGER NOT NULL DEFAULT 0`, `source_package TEXT` on all three tables | ALTER TABLE ADD COLUMN × 6 (`migrateV4toV5`, `ClipboardDatabase.kt:332`); `DATABASE_VERSION = 5` (`:2473`) |

All migrations are non-destructive. v2→v3 uses COPY semantics: pinned/todo entries are copied to new tables AND remain in history.

## Clipboard Monitoring

### System Clipboard Listener

```kotlin
// ClipboardHistoryService.kt — outline of captureClip(catchUp); addCurrentClip() = captureClip(false)
private fun captureClip(catchUp: Boolean) {
    // 1. Check clipboard_history_enabled
    // 2. Check password manager exclusion (best-effort foreground app detection)
    // 3. Check Android 13+ IS_SENSITIVE flag
    // 4. For each ClipData item:
    //    - If item.text != null: addClip(text) on main thread
    //    - If item.uri != null: dispatch to Dispatchers.IO → processClipUri(uri)
}
```

### Duplicate Handling — Move to Top (#108)

Copying text that is already in history does NOT create a second row and does NOT get silently ignored — the existing entry is moved to the top by refreshing its timestamps:

```kotlin
// ClipboardDatabase.kt:360-372 (inside addClipboardEntry)
db.rawQuery(duplicateQuery, arrayOf(contentHash, trimmedContent, currentTime.toString())).use { cursor ->
    if (cursor.moveToFirst()) {
        // #108: Move duplicate to top by updating its timestamp instead of ignoring
        val existingId = cursor.getLong(0)
        val updateValues = ContentValues().apply {
            put(COLUMN_TIMESTAMP, currentTime)
            put(COLUMN_EXPIRY_TIMESTAMP, expiryTimestamp)
        }
        db.update(TABLE_CLIPBOARD, updateValues, "$COLUMN_ID = ?", arrayOf(existingId.toString()))
        return true
    }
}
```

Duplicates are detected by `content_hash` + exact content match against non-expired entries. Media entries get the same treatment via their SHA-256 content hash (`ClipboardDatabase.kt:445`, "Duplicate media moved to top"). Pinned and todo tables behave differently: adding an already-pinned/already-todo item is rejected (`return false`) with no timestamp refresh — their ordering is user-managed (drag positions), not recency-based.

### Content URI Processing (IO thread)

```kotlin
// ClipboardHistoryService.kt — runs on Dispatchers.IO
private fun processClipUri(uri: Uri) {
    val mimeType = contentResolver.getType(uri) ?: "application/octet-stream"
    if (mimeType.startsWith("text/")) {
        // Stream text via ContentResolver (bypasses Binder ~1MB limit)
        val text = readTextFromUri(uri)
        if (text != null) addClip(text)
    } else {
        // Media: check text-only and media-enabled toggles
        if (cfg.clipboard_text_only || !cfg.clipboard_media_enabled) return
        val result = mediaManager.saveMedia(uri, mimeType, maxMediaBytes)
        addMediaClip(result.displayName, result.mimeType, result.thumbnailBlob, ...)
    }
}
```

### Media Settings Gating

| Check Point | Setting | Behavior When Disabled |
|-------------|---------|----------------------|
| Capture | `clipboard_media_enabled` | Media URIs silently dropped |
| Capture | `clipboard_text_only` | Media URIs silently dropped |
| Display | `clipboard_text_only` | Media entries filtered from all tabs |
| Paste | (always allowed) | Falls back to text if media paste unsupported |

## Media Storage Architecture

### ClipboardMediaManager

```
filesDir/
└── clipboard_media/
    ├── 000/          ← partition 000 (content hash bucket)
    │   ├── a1b2c3.jpg
    │   └── d4e5f6.webp
    ├── 001/          ← partition 001
    └── ...
```

- **Partitioned storage**: `{partition}/{sha256_hash}.{ext}`, where the partition is the content hash's `hashCode()` (as unsigned) modulo 1000, zero-padded to three digits (`ClipboardMediaManager.kt:119-124`) — spreads files over up to 1000 directories
- **Max media file**: configurable `clipboard_max_media_size_mb` (default 10MB, max 50MB)
- **External URIs copied immediately**: content:// URIs expire when clipboard changes

### Thumbnail Generation by MIME Type

| MIME Type | Method | Output |
|-----------|--------|--------|
| `image/*` (static) | `BitmapFactory` + `inSampleSize` | 80×80 WebP ≤10KB |
| `image/gif`, `image/webp` (animated) | `BitmapFactory` first frame | 80×80 WebP ≤10KB |
| `video/*` | `MediaMetadataRetriever.getFrameAtTime(0)` | 80×80 WebP ≤10KB |
| `application/pdf` | `PdfRenderer` first page | 80×80 WebP ≤10KB |
| Unknown | No thumbnail | UI shows MIME-type icon |

- Thumbnails ≤10KB stored as BLOB in SQLite (CursorWindow is 2MB; 10KB × 200 rows = safe)
- Animated detection: RIFF header VP8X chunk for WebP, NETSCAPE2.0 block for GIF

### Orphan Cleanup

`cleanupOrphans()` runs on service startup and after import:
1. Query all `media_path` values from all 3 tables
2. Scan `clipboard_media/` directories
3. Delete files not referenced by any table
4. Remove empty partition directories

## Tab System

| Tab | Enum | Data Source | Query |
|-----|------|-------------|-------|
| History | `ClipboardTab.HISTORY` | `clipboard_entries` | `clearExpiredAndGetHistory()` |
| Pinned | `ClipboardTab.PINNED` | `pinned_entries` | `getPinnedEntries()` ORDER BY position |
| Todos | `ClipboardTab.TODOS` | `todo_entries` | `getTodoEntries()` ORDER BY position |

### Pin/Todo Semantics (COPY, not MOVE)

- **Pin from History**: COPIES content to `pinned_entries`. History entry stays (subject to expiry).
- **Todo from History**: COPIES content to `todo_entries`. History entry stays.
- Re-copying same text does NOT affect pinned/todo copies.
- Deleting from history does NOT affect pinned/todo copies.
- Media fields (mimeType, thumbnailBlob, mediaPath) are carried on pin/todo.

### Tab Data Loading

```kotlin
// ClipboardHistoryView.kt — async off UI thread
private fun loadDataAsync() {
    loadJob?.cancel()
    loadJob = viewScope?.launch {
        val entries = withContext(Dispatchers.IO) {
            when (currentTab) {
                ClipboardTab.HISTORY -> service?.clearExpiredAndGetHistory() ?: emptyList()
                ClipboardTab.PINNED -> database.getPinnedEntries()
                ClipboardTab.TODOS -> database.getTodoEntries()
            }
        }
        // Filter out media entries when text-only mode active
        if (Config.globalConfig().clipboard_text_only) {
            entries = entries.filter { !it.isMedia }
        }
        history = entries
        applyFilter()
    }
}
```

## Pagination

- 100 items per page (`ITEMS_PER_PAGE = 100`)
- Search filters ALL items before pagination
- Pagination bar shows `currentPage / totalPages` with ◀ ▶ navigation

## View Rendering

### Adapter (ClipboardEntriesAdapter)

```kotlin
override fun getView(pos: Int, v: View?, parent: ViewGroup): View {
    val entry = paginatedHistory[pos]
    if (entry.isMedia) {
        // Show thumbnail container (48×48dp)
        if (entry.hasThumbnail) {
            // Decode BLOB to bitmap — no file I/O on UI thread
            val bitmap = BitmapFactory.decodeByteArray(entry.thumbnailBlob, 0, ...)
            thumbnailView.setImageBitmap(bitmap)
        } else {
            // Fallback: MIME-type icon (ic_media_image, ic_media_video, ic_media_pdf, ic_media_file)
            thumbnailView.setImageResource(getMimeTypeIcon(entry.mimeType))
        }
        // Animated badge for GIF/animated WebP
        playBadge.visibility = if (isAnimated) VISIBLE else GONE
    }
    // Text entry: show formatted text with relative timestamp ("2h ago")
}
```

### Paste

```kotlin
fun paste_entry(pos: Int) {
    val entry = paginatedHistory[pos]
    if (entry.isMedia && entry.mediaPath != null) {
        // Media paste via commitContent (API 25+) — uses FileProvider URI
        val success = ClipboardHistoryService.pasteMedia(entry.mimeType, entry.mediaPath)
        if (!success) Toast("Cannot paste media here")
    } else {
        ClipboardHistoryService.paste(entry.content)  // Text paste
    }
}
```

## Export/Import (dual format)

### JSON Export (text-only)

```json
{
    "export_version": 5,
    "app_version": "2.0.0",
    "export_date": "2026-03-26 12:00:00",
    "active_entries": [
        { "content": "text here", "timestamp": 1711468800000, "expiry_timestamp": ...,
          "mime_type": "text/plain" }
    ],
    "pinned_entries": [
        { "content": "pinned text", "content_hash": "...", "created_timestamp": ...,
          "pinned_timestamp": ..., "position": 1.0, "tags": "[]", "mime_type": "text/plain" }
    ],
    "todo_entries": [
        { "content": "todo text", "content_hash": "...", "created_timestamp": ...,
          "added_timestamp": ..., "position": 1.0, "status": "active", "tags": "[]",
          "mime_type": "text/plain" }
    ]
}
```

### ZIP Export (full backup with media)

```
clipboard_backup.zip
├── clipboard_data.json    ← Same JSON structure with media metadata
└── clipboard_media/       ← Raw media files by content hash
    ├── a1b2c3.jpg
    └── d4e5f6.mp4
```

### Import Compatibility

| Source Format | Target Schema | Behavior |
|--------------|---------------|----------|
| v2 JSON | v5 | Entries get `mime_type='text/plain'`, no media fields |
| v3 JSON | v5 | Entries get `mime_type='text/plain'`, no media fields |
| v4 / v5 JSON | v5 | Text entries imported, media entries skipped (no files) |
| v4 / v5 ZIP | v5 | Media extracted, thumbnails regenerated, full restore |

### Full Backup ZIP

Clipboard data is also included in the new one-click **Full Backup** ZIP (`cleverkeys_full_backup_<date>.zip`), alongside settings and dictionaries. The clipboard section uses the same `clipboard_data.json` + `clipboard_media/` layout described above and the same `ClipboardDatabase.exportToJSON` / `importFromJSON` round-trip — duplicates are skipped on import. See the [Backup & Restore user guide](../../troubleshooting/backup-restore.md) for the ZIP layout, manifest format, and forward-compat rules.

## Configuration

| Setting | Key | Default | Range |
|---------|-----|---------|-------|
| Clipboard History | `clipboard_history_enabled` | true | bool |
| History Limit | `clipboard_history_limit` | 0 (unlimited) | 0–500 entries (`SettingsRanges.CLIPBOARD_HISTORY_LIMIT`; stored as a string) |
| Entry Duration | `clipboard_history_duration` | -1 (never) | minutes, -1=never |
| Max Item Size (text) | `clipboard_max_item_size_kb` | 512 | 64-1024 KB |
| Text-Only Mode | `clipboard_text_only` | false | bool — hides all media |
| Media Clipboard | `clipboard_media_enabled` | true | bool — enables media capture |
| Max Media Size | `clipboard_max_media_size_mb` | 10 | 1-50 MB |
| Pinned Tab | `clipboard_pinned_enabled` | true | bool — show/hide tab |
| Todo Tab | `clipboard_todo_enabled` | true | bool — show/hide tab |
| Swipe to Delete | `clipboard_swipe_delete_enabled` | true | bool — swipe a row to delete it (5 s Undo) |
| Exclude PWMs | `clipboard_exclude_password_managers` | true | bool |
| Sensitive Flag | `clipboard_respect_sensitive_flag` | true | bool (Android 13+) |
| Pane Height | `clipboard_pane_height_percent` | 30 | 10-50% of the keyboard area |

## Privacy and access control

Privacy controls — password-manager exclusion, the Android 13+ `IS_SENSITIVE` flag, and media gating — are documented in [Clipboard Privacy](privacy-spec.md). Summary:

- Clipboard media excluded from Android Auto Backup (`backup_rules.xml`, `data_extraction_rules.xml`)
- Android 13+ IS_SENSITIVE flag respected — the reliable password-manager protection
- Best-effort password-manager exclusion via foreground app detection (normally inert: usage access is never requested)
- No INTERNET permission — all processing is local
- Media files stored in app-private `filesDir` (not accessible to other apps)

See [Clipboard Privacy](privacy-spec.md) for the full exclusion list, foreground-app detection code path, and media-gating logic.

## Related Specifications

- [Clipboard Privacy](privacy-spec.md) — password manager exclusion, IS_SENSITIVE handling, media gating
- [Text Selection](../../clipboard/text-selection.md) - User guide to selecting the text that gets copied
