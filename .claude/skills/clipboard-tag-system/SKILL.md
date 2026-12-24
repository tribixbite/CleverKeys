---
name: clipboard-tag-system
description: "Use when adding or changing CleverKeys clipboard tags: tag storage, the inline tag panel, tag filtering or pane tag mode, or extending tags to new tabs."
---

# Clipboard Tag System Skill

Use this skill when adding/changing tag-related features: tag storage, the inline tag panel UI, tag-based filtering, or extending tags to new tabs. Pane-level tag MODE (state, search-box header, rotation carry): `../clipboard-panel-architecture/SKILL.md` § Modal Modes, Tag Mode.

## Storage Model

Tags are stored as a **JSON array in a TEXT column** on the `pinned_entries` and `todo_entries` tables. The `clipboard_history` (FTS4) table does **not** have tags: history is ephemeral and positional; tags are a property of curated entries only.

```sql
-- Column definition (applies to pinned_entries and todo_entries)
tags TEXT DEFAULT '[]'
```

**Canonical form:** `["tag1","tag2"]` (JSON). Empty = `[]`, never `null`.

**Why JSON in TEXT instead of a join table:**
- Typical entry has 0-3 tags; join overhead is disproportionate
- Tags are always read together with the entry (no partial reads)
- Schema simplicity: no migration needed to add tags to todo_entries in V4

**Parsing:** `ClipboardEntry.tags: List<String>` is filled by the database layer through `PinnedEntry.tagsFromJson` / `TodoEntry.tagsFromJson` (`org.json.JSONArray`; a malformed value reads as no tags). Writes go through `setPinnedEntryTags` / `setTodoEntryTags`, also `JSONArray`.

## Tag Normalization

All tags are **lowercased and trimmed** at insert time:

```kotlin
val newTag = newTagInput.text.toString().trim().lowercase()
```

So `"Work"` and `"work"` are one tag, whitespace never creates phantom tags, and tag-match filtering uses plain equality.

## Tag Panel UI (`ClipboardTagDialog.kt`)

The file is named `Dialog` but the object is `ClipboardTagPanel`: it builds an **inline panel**, not an AlertDialog (`../ime-key-routing/SKILL.md` § The Inline View Pattern).

**Entry point:** `ClipboardTagPanel.populate(container, context, service, tab, entry, onTagsChanged, onClose)`; returns `null` for HISTORY or a null service.

**Layout produced** (programmatic, inside `clipboard_tag_panel_content: LinearLayout`). The input row comes FIRST so it is on screen in the short landscape pane (`INPUT_ROW_MIN_DP` 48dp):

```
┌─────────────────────────────────────────────┐
│ [ New tag...             ] [ Add ] [X close]│  ← EditText + Add + close
│ (inline error line, hidden until a refusal) │
├─────────────────────────────────────────────┤
│ Tags: <entry preview>                       │
├─────────────────────────────────────────────┤
│ Current tags                                │
│ [tag1 ×] [tag2 ×]                           │  ← FlowLayout (wraps)
├─────────────────────────────────────────────┤
│ Add from existing                           │
│ [+ other] [+ ideas]                         │  ← unused tags from other entries
└─────────────────────────────────────────────┘
```

Add refuses an empty tag and one the entry already has; both show in the inline error line (Toasts are invisible in the IME, `../ime-visual-feedback/SKILL.md`), which is hidden again on any edit of the field or chip change.

**FlowLayout** (nested class): a minimal custom `ViewGroup` that wraps chips horizontally. Cheaper than importing Flexbox.

**Chip styling:**
- Current tag chips: `"<tag>  ×"` format, `labelColor` text, full-opacity bg
- Suggestion chips: `"+ <tag>"` format, `subLabelColor` text, 70% alpha bg
- Background: rounded `GradientDrawable` (12dp corner radius, `colorKey` as base)

## Key Routing Integration

The new-tag `EditText` (`inputType = InputType.TYPE_NULL`) receives typed characters through the IME key-routing chain: `sendText()` → `recv.isClipboardTagMode()` → `recv.insertToClipboardTag(text)` → `ClipboardManager.insertToTag()` (`setText` + `setSelection`). Tag mode has the highest priority in the chain and is modal. Chain, bridge and field rules: `../ime-key-routing/SKILL.md`.

## Tab-Awareness

| Tab | Has tags? | Service method |
|-----|-----------|----------------|
| HISTORY | No | — |
| PINNED | Yes | `service.setPinnedTags(content, tags, rowId)` |
| TODOS | Yes | `service.setTodoTags(content, tags, rowId)` |

The tag button is only rendered in row 2 (secondary buttons) for pinned/todos tabs.

## Saving Flow

Every tag mutation (add/remove/suggestion-tap/new-tag) follows:

1. Mutate local `currentTags: MutableList<String>`
2. Call `saveTags(service, tab, content, currentTags)`, which routes to the correct service method based on tab
3. Call `onTagsChanged()`, which triggers `ClipboardHistoryView.loadDataAsync()`
4. Call `refreshChips()`, which rebuilds the chip containers

**Content-based identity:** `saveTags()` passes `entry.content` as the key. Tag mutations don't re-order entries, and if the entry was deleted elsewhere the save is a no-op.

## Tag Filtering

The filter dialog (`clipboard_filter_dialog.xml`) shows a checkbox per tag returned from `service.getAllPinnedTags()` or `getAllTodoTags()`, plus a Match mode (Any/All). The selection is kept per tab (`../clipboard-panel-architecture/SKILL.md` § Filters persist until the user clears them).

**Filter evaluation** (in `ClipboardHistoryView.applyFilter`): with `tagFilterMatchAll` every tag in `tagFilterSelected` must be on the entry, otherwise any one is enough.

**Match-mode label UX:** The Switch has NO `showText="true"`: on narrow IME panels the track's minimum width overflows. A sibling TextView `filter_tags_match_label` shows `"Match: Any"` / `"Match: All"` and is updated via `OnCheckedChangeListener`.

## Common Operations

### Add a new tag-carrying tab
1. Add `tags TEXT DEFAULT '[]'` to the table DDL in `ClipboardDatabase.onCreate()`
2. Add migration step in the next `onUpgrade()` version
3. Add `setXxxTags`/`getAllXxxTags` methods on `ClipboardHistoryService`
4. Extend `ClipboardTagPanel.populate()`'s `when (tab)` switch to include the new tab
5. Extend `saveTags()`'s `when (tab)` switch
6. Add the tag button to the tab-aware `when (currentTab)` block in `getView()`
7. Extend filter dialog to show tag section for the new tab

### Extend with tag colors
Currently tags are plain text. To add color:
1. Add `tagColors TEXT DEFAULT '{}'` column (JSON map: tagName → hex color)
2. Apply color to chip background in `createChip()` via `GradientDrawable.setColor()`
3. Add a color picker in the `Add` flow

## Common Gotchas

- **Don't assume FTS:** Tags are NOT indexed by FTS4. Tag reads are linear scans of the tags column, which is fine for <10k entries; beyond that a join table would be needed.
- **The filter's tag set is not cached:** `getAllPinnedTags()` / `getAllTodoTags()` scan the table on every call. Rebuild the filter dialog on re-open rather than caching in the Manager.
- **Tag mode blocks tab switching** (`canSwitchTabs()`). This is intentional: the panel's "Current tags" reflects one entry.

## Related Skills
- `../clipboard-panel-architecture/SKILL.md` — where the tag panel sits in the overall pane
- `../ime-key-routing/SKILL.md` — how typed characters reach the new-tag EditText
- `../ime-visual-feedback/SKILL.md` — why the Add-button errors use inline state instead of Toast
- `../clipboard-todo-system/SKILL.md` — todos also use tags; filter integration is parallel
