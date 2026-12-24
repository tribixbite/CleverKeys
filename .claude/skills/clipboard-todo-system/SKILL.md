---
name: clipboard-todo-system
description: "Use when touching CleverKeys clipboard todo entries: the status cycle, done button, rendering, filter integration, or extending the todo system."
---

# Clipboard Todo System Skill

Use this skill when touching todo entries: status cycle, done-button behavior, visual rendering, filter integration, or extending the todo system.

## Conceptual Model

A **todo** is a *copy* of a clipboard entry (text or media) with added workflow state:
- `status`: one of `active` / `planned` / `completed` (default `active`)
- `tags`: JSON array (shared system with pinned — see `../clipboard-tag-system/SKILL.md`)

No completion timestamp is stored: `status` is the only workflow state (there has never been a
`completed_at` column; audit D-8).

**COPY semantics:** When a user taps "add to todo" on a history or pinned entry, the content is duplicated into `todo_entries`. Mutations on the original history/pinned entry do NOT propagate. Deleting the history entry does NOT remove the todo.

## Data Model

`clipboard/TodoEntry.kt`:

```kotlin
const val STATUS_ACTIVE = "active"
const val STATUS_PLANNED = "planned"
const val STATUS_COMPLETED = "completed"
val VALID_STATUSES = setOf(STATUS_ACTIVE, STATUS_PLANNED, STATUS_COMPLETED)

val isCompleted: Boolean get() = status == STATUS_COMPLETED
val isPlanned:   Boolean get() = status == STATUS_PLANNED
val isActive:    Boolean get() = status == STATUS_ACTIVE
```

Stored as a TEXT column, not an enum ordinal: forward compatible and readable in SQL. The list
rows are `ClipboardEntry` objects carrying `todoStatus`.

## Status Cycle

### Cycle Button (status icon, row 2)

Cycles through all three states forward: `active → planned → completed → active`
(`ClipboardHistoryView.cycleTodoStatus(entry)` → `service.setTodoStatus(entry.content, next, entry.rowId)` →
`loadDataAsync()`). An unknown status value goes to `active`.

### Done Button (quick toggle)

The Done button (row 2) toggles directly between `active ↔ completed`, **skipping `planned`**
(completed → active, anything else → completed).

**Rationale:** Users typically want "mark done" as a single tap. Two buttons serve two workflows: cycle for triage, done for completion. Don't consolidate them.

## Visual Rendering (in `getView()` for TODOS tab)

| Status | Prefix | Strikethrough on the shown text | Status button alpha |
|--------|--------|---------------|-------|
| active | (none) | no | 1.0 |
| planned | `[plan] ` | no | 0.7 |
| completed | `[done] ` | yes | 0.4 |

The row text is built by `ClipboardEntry.getFormattedTodoText(context, prefix, shown, note, metaColor)`:
the prefix comes from `TodoEntry.statusPrefix` (strings `clipboard_todo_prefix_planned` /
`clipboard_todo_prefix_done`), a `StrikethroughSpan` covers the shown text of a completed todo, and
the metadata suffix and any truncation note are dimmed with the effective sub-label colour
(`ClipboardPaneThemePolicy.effectiveColor`, #130: the runtime theme's value when one is active).
Prefix and strikethrough are display only: stored and searched content never carries them, so
don't add the prefix to indexed content.

## Feedback for Add-to-Todo Action

When a user taps "add to todo" from the History or Pinned tab, the user stays on the current tab. Feedback is the **tab icon pulse** (see `../ime-visual-feedback/SKILL.md`):

```kotlin
onItemAddedToTab?.invoke(ClipboardTab.TODOS, if (added) 1 else 3)
```

- Single pulse (count=1): first-time add succeeded
- Triple pulse (count=3): duplicate, the entry already exists in `todo_entries`

**Service contract:** `ClipboardHistoryService.addToTodo()` returns `Boolean`: `true` = new row
inserted, `false` = duplicate, no DB change. Pinning uses the same contract and pulse.

## Filter Integration

The filter dialog shows a **Status filter** section **only on the TODOS tab**: Active / Planned /
Completed checkboxes. At least one must be checked (Apply is disabled when all three are
unchecked).

In `applyFilter()` a todo is shown when its status's flag (`statusFilterActive` /
`statusFilterPlanned` / `statusFilterCompleted`) is set; an unknown status is treated as active.

**Default filter state:** only **Active** is checked: planned and completed todos are hidden until the user widens the filter in the dialog. The state is kept across tab switches and pane reopens (`../clipboard-panel-architecture/SKILL.md` § Filters persist until the user clears them). Because the default HIDES data, `hasActiveFilters()` reports the status filter as active whenever any of the three statuses is unchecked, including the default, so the filter icon in the search bar is tinted on the TODOS tab by default (audit D-3: the icon must never claim "no filters" while rows are being hidden).

## Order (reorderable, 2026-10-27)

Todos display by `position ASC, id ASC`; new todos append at `max + 1`. Users reorder by dragging
the row's handle or with TalkBack Move up / Move down / Move to top — see
`../clipboard-panel-architecture/SKILL.md` "Reorder Pinned / To-dos rows". Status is NOT a grouping: the
list is one order where statuses interleave, a move never changes status, and with the default
active-only filter only active rows are reordered (hidden planned/completed rows keep their
relative order because the write is the midpoint between the two VISIBLE neighbours). Reordering
pauses while a search or a non-status filter is active.

## Common Operations

### Add a fourth status (e.g., `blocked`)

1. Add `const val STATUS_BLOCKED = "blocked"` in `TodoEntry.kt`
2. Add to `VALID_STATUSES` set
3. Extend `cycleTodoStatus()` cycle — decide insertion point (before or after `completed`)
4. Add visual case: prefix (`statusPrefix`), strikethrough rule, status button alpha in `getView()`
5. Add a filter checkbox in the dialog XML and `ClipboardManager.kt`, and a state boolean in
   `ClipboardHistoryView` (`setStatusFilter`)
6. Extend `applyFilter()` status check

### Rename "planned" to "deferred"

**Don't rename the constant**: the DB stores it as TEXT and existing rows would break. Keep the
value `"planned"` (or add a migration) and change only the UI label (the prefix string and the
filter dialog).

## Common Gotchas

- **`setTodoStatus()` writes the row id:** like tags, a status change goes to `entry.rowId` (0 falls back to the content). Content is not unique per table: two images can share a display name, and a text can equal one.
- **`loadDataAsync()` after status change:** Required to pick up the new status and re-filter. `applyFilter(resetView=false)` preserves page + expand state so the user's place is kept.
- **Expand state survives status change:** the expand map is keyed by row id.

## Related Skills
- `../clipboard-panel-architecture/SKILL.md` — 3-tab layout, button column structure
- `../clipboard-tag-system/SKILL.md` — todos use the same tag system as pinned
- `../ime-visual-feedback/SKILL.md` — tab pulse on add-to-todo
- `../ime-key-routing/SKILL.md` — edit mode on todos reuses the same priority chain
