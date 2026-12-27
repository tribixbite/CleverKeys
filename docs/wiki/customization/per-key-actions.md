---
title: Per-Key Actions
description: Customize what each swipe direction does
category: Customization
difficulty: advanced
related_spec: ../specs/customization/per-key-actions-spec.md
---

# Per-Key Actions

Customize what happens when you swipe in each of the 8 directions from any key. Assign characters, actions, or macros to each swipe direction.

## Quick Summary

| What | Description |
|------|-------------|
| **Purpose** | Customize subkey actions per direction |
| **Access** | Settings > Activities > Short Swipe Calibration > Customize Per-Key Actions, or hold a key with the [Subkey Popover](../gestures/subkey-popover.md) on |
| **Directions** | 8 directions (N, NE, E, SE, S, SW, W, NW) |

## Understanding Subkeys

Each key has up to 8 subkey positions:

```
    NW   N   NE
      \  |  /
   W -- KEY -- E
      /  |  \
    SW   S   SE
```

When you short swipe in a direction, the corresponding subkey is activated. With the
[Subkey Popover](../gestures/subkey-popover.md) on, holding the key shows the same eight
slots around your finger.

## How to Customize

### From Settings

1. Open CleverKeys Settings (gear icon)
2. In the **Activities** section, tap **Short Swipe Calibration**, then **Customize Per-Key Actions** (settings search also finds it)
3. The screen shows your actual keyboard. **Tap the key** you want to customize; a
   magnified key opens with its 8 directions, and below it a **Subkeys** list of all eight
   directions clockwise from north: what each one does and where it comes from (see
   [Where each subkey comes from](#where-each-subkey-comes-from))
4. **Tap a direction**. The [Command Palette](command-palette.md) opens:
   - for an empty direction, pick a command, or one of the quick actions (Dynamic
     template, Custom Text, Send Intent, Timestamp);
   - for a direction you already customized, the palette opens in that action's editor,
     filled in. Back out of the editor to choose a different action;
   - for a subkey the current **built-in** layout defines, you are asked first whether to
     change the layout (in a copy) or all layouts — see
     [Changing a layout's own subkey](#changing-a-layouts-own-subkey)
5. Confirm the label shown on the key. The mapping is saved immediately

The list of your custom mappings on the key screen lets you delete one. **Reset All** in the
top bar asks first, naming how many custom mappings it removes, and then offers **Undo**;
it is greyed out when there is nothing to reset. It removes custom short
swipes only: subkeys stored in a layout and modified layout copies stay as they are.

Enter, Space and Tab can be customized like any other key; the dialog names them ("Enter")
and the mapping is drawn and performed on that key. After saving, the "Mapped …" message
names the command (for example "Voice input (on device)").

### Where each subkey comes from

Each row of the **Subkeys** list carries a badge:

| Badge | Meaning |
|-------|---------|
| **Layout** | The current layout's own subkey (from its XML) |
| **Built-in** | A subkey of the shared bottom row or another part every layout shares. Changing it always makes a custom short swipe; it never edits a layout |
| **Extra key** | An extra key placed in that corner (Settings → Extra Keys) |
| **Hidden** | A layout subkey that Extra Keys has turned off |
| **Custom** | Your custom short swipe. When it covers another subkey the row says which one it replaces ("Replaces …") |
| **Removed** | A subkey you removed with a custom mapping |

### Changing a layout's own subkey

Changing or removing a subkey that the current **built-in** layout defines asks **Change a
subkey of the layout?** first:

- **Create copy** saves the change in a copy of the layout named "<layout> (modified)". The
  copy takes the layout's place in your layout list and keeps its language, theme and key
  spacing choices. The built-in layout itself never changes. Later edits of that layout's
  subkeys change the copy directly, without asking again.
- **Change in all layouts** makes a custom short swipe instead, as before 2.0: it applies to
  that key in every layout.

A layout you made or imported yourself (including a modified copy) is edited in place. An
action that a layout file cannot hold (for example pasting a pinned clip) is saved as a custom
short swipe, and a message says so.

In **Layout Manager** a copy is marked "Modified copy of <layout>" and offers **Revert to
original**: the built-in layout takes its place again, the changed subkeys are discarded, and
its language, theme and key spacing choices are kept. Backup & Restore and **Export XML**
carry a copy like any custom layout.

### From the Keyboard (Subkey Popover)

With **Subkey popover on hold** turned on (Settings > Gesture Tuning):

1. **Hold** the key until the popover opens
2. To add an action, slide to an empty slot (shown as **+**) and let go. The command
   palette opens for that key and direction
3. To change an action, rest your finger on its slot for 3 seconds. The edit screen says
   where the subkey comes from and offers **Edit**, **Reassign**, **Restore default** (when
   your action covers a layout subkey) and **Remove**

Both routes follow the same rules, including the copy question for a built-in layout's own
subkey. See [Subkey Popover](../gestures/subkey-popover.md).

## Available Actions

| Action | Description |
|--------|-------------|
| **Characters** | Any Unicode character |
| **Delete Word** | Delete previous word (in text with `key=value` pairs, such as a link: one pair) |
| **Cursor Left/Right** | Move cursor |
| **Home/End** | Jump to line start/end |
| **Tab** | Insert tab character |
| **Escape** | Send escape key |
| **Undo/Redo** | Undo or redo action |
| **Copy/Cut/Paste** | Clipboard operations (terminal-aware — see below) |
| **Select All** | Select all text |
| **Word Left/Right, Select Word Left/Right** | Move by a word, or extend the selection by a word |
| **Select Word / Select Line** | Select the word or line at the cursor |
| **Cycle Case** | lower → Title → UPPER for the selection or the word at the cursor |
| **Share** | Share the selected text in any app |
| **Append 's / Append apostrophe** | Attach an exact suffix to the last verified word; Backspace undoes only that suffix |
| **Dynamic template** | Expand clipboard, selection, UUID or a caret marker (see below) |
| **Timestamp** | Insert current date/time using a date pattern (see below) |

### Timestamp Action

The **Timestamp** action type inserts the current date and/or time, formatted via a [DateTimeFormatter](https://developer.android.com/reference/java/time/format/DateTimeFormatter) pattern, the same as for [timestamp keys](timestamp-keys.md). At swipe time the current time is formatted in the language of your phone and typed.

| Pattern | Example output |
|---------|----------------|
| `yyyy-MM-dd HH:mm` | `2026-05-22 14:30` |
| `yyyy-MM-dd` | `2026-05-22` |
| `HH:mm` | `14:30` |
| `yyyy-MM-dd'T'HH:mm:ssXXX` | `2026-05-22T14:30:00+02:00` (ISO 8601) |

Any valid DateTimeFormatter pattern works, and the dialog shows what it types. Put text that is not part of the date in single quotes, square brackets included: `'['HH:mm']'` types `[14:30]`. On Android 7 patterns are read by the older SimpleDateFormat. The Command Palette dialog also offers a few preset chips covering the common date/time formats.

## Dynamic Templates

Choose **Dynamic template** in the command palette, or enable that option in the
custom-text editor. The per-key screen and popover assignment use the same editor.
Existing **Custom text** mappings remain literal, including text like `{uuid}`.

| Token | Result |
|-------|--------|
| `{clipboard}` | Current plain clipboard text; media/URI clips are refused |
| `{selection}` | Selected text, or empty text at a confirmed collapsed caret |
| `{uuid}` | One UUIDv4 per invocation; repeated tokens share that UUID |
| `{cursor}` | One caret marker, removed from the inserted text |

For example, `[{selection}]({cursor})` wraps a selected label and leaves the caret
inside the parentheses. `{{uuid}}` inserts the literal text `{uuid}`. Tokens inside
clipboard or selected text are inserted literally; they are not expanded again.

Templates are limited to 4,096 UTF-16 units, and expanded text to 65,536. Unknown
tokens, unmatched braces, duplicate caret markers and unavailable token inputs are
refused before editing. The editor must provide selection/content readback; password
fields and active clipboard, emoji or GIF editors refuse these actions. Assignment
previews never read your clipboard or selection. Template text is not automatically
added to personalized vocabulary.

If an app accepts the text but refuses caret movement, the text may remain inserted
and the action reports failure. CleverKeys does not retry or erase an uncertain edit.
An app can partially accept an edit; inspect the field before invoking it again.

Custom-layout syntax: `{}:template:'[{selection}]({cursor})'`, or
`:template symbol='{}':'[{selection}]({cursor})'`. XML export preserves the explicit
TEMPLATE type, quotes and backslashes; mappings and backups retain the same type.

## Common Customizations

### Adding Frequently Used Symbols

Place symbols you use often in easy-to-reach positions:

| Key | Direction | Suggestion |
|-----|-----------|------------|
| **e** | South | @ (email) |
| **s** | East | $ (currency) |
| **p** | North | % (percent) |

### Programming Shortcuts

For developers:

| Key | Direction | Action |
|-----|-----------|--------|
| **Shift** | NW | Escape |
| **Shift** | SE | Tab |
| **a** | NW | Home |
| **a** | SW | End |

### Navigation Optimization

Put navigation actions where you can reach them:

| Key | Direction | Action |
|-----|-----------|--------|
| **Backspace** | West | Delete Word |
| **Space** | Subkeys | Cursor movement |

### Pinned Clipboard Actions

Insert pinned clipboard entries directly via swipe gestures, without opening the clipboard panel. Five positional commands are available:

| Command | Description |
|---------|-------------|
| `paste_pinned_1` | Insert 1st pinned clipboard entry |
| `paste_pinned_2` | Insert 2nd pinned clipboard entry |
| `paste_pinned_3` | Insert 3rd pinned clipboard entry |
| `paste_pinned_4` | Insert 4th pinned clipboard entry |
| `paste_pinned_5` | Insert 5th pinned clipboard entry |

Pinned entries are counted in their stored order: a new pin is added after the existing ones, so `paste_pinned_1` is the oldest pin unless you reordered them. On a locked device the commands do nothing. If you request an index that exceeds the number of pinned items (e.g., `paste_pinned_3` with only 2 pins), a toast notification tells you how many are available instead of inserting anything.

To set up:

1. Go to **Settings > Activities > Short Swipe Calibration > Customize Per-Key Actions** and tap a key and direction,
   or let go on an empty slot of the [Subkey Popover](../gestures/subkey-popover.md)
2. In the command palette, search for "paste_pinned" or browse the **Clipboard** category
3. Select the desired slot (1-5)

> [!TIP]
> Pin your most-used text snippets (email signature, address, code boilerplate) and bind them to swipe directions for instant insertion.

### Terminal-Aware Actions

**Paste** adapts when you type in a terminal app such as Termux:

| Action | Standard Apps | Terminal Apps |
|--------|---------------|---------------|
| **Paste** | Android paste action | Types the current clipboard text directly |
| **Copy** | Android copy action | Same |
| **Cut** | Android cut action | Same |

Terminals usually ignore Android's paste action, so CleverKeys inserts the clipboard text
itself. This is automatic for known terminal apps; add others under **Settings > Advanced >
Custom terminal packages** (see [Advanced Settings](../settings/advanced.md)).

### Custom Text Input

When using the **Custom Text** quick action, you can enter up to **4096 characters** per action. This is useful for long templates, code snippets, or multi-line text blocks.

The text input field includes a **paste button** (icon in the trailing position) for pasting from the system clipboard. This is provided because Compose dialogs do not always receive paste commands from the IME reliably.

## Tips and Tricks

- **Start small**: Customize a few keys first, learn them, then add more
- **Muscle memory**: Keep frequently used actions in consistent positions
- **Backup**: Export your customizations before making major changes
- **Per-layout**: Customizations can be layout-specific

> [!TIP]
> Consider your typing patterns. If you frequently type certain symbols, put them in easy-to-swipe positions.

## Resetting Customizations

To remove your custom short swipes, use **Reset All** in the top bar of the Customize Per-Key
Actions screen (it asks first and offers **Undo**). Subkeys stored in a layout and modified
layout copies stay; revert a modified copy from **Layout Manager** (**Revert to original**).

## Settings

| Setting | Location | Description |
|---------|----------|-------------|
| **Customize Per-Key Actions** | Activities > Short Swipe Calibration | Visual subkey editor |
| **Subkey popover on hold** | Gesture Tuning | Assign and edit slots from the keyboard |
| **Backup & Restore** | Backup & Restore section | Save/restore customizations |

## Related Features

- [Short Swipes](../gestures/short-swipes.md) - How to trigger subkeys
- [Backup & Restore](../troubleshooting/backup-restore.md) - Save customizations
- [Extra Keys](extra-keys.md) - Enable predefined keys on your layout

## Technical Details

See [Per-Key Actions Technical Specification](../specs/customization/per-key-actions-spec.md).

## Explicit Apostrophe Suffix Commands

Assign **Append 's** or **Append apostrophe** to a short swipe, popover slot, ordinary
layout key or Extra Keys. After `James`, Append 's produces `James's`; after `parents`,
Append apostrophe produces `parents'`. The command makes the spelling explicit and
does not infer singular/plural grammar. Literal apostrophe flicks and TEXT snippets
continue to use their existing behavior.

The command requires the exact last word and caret position to remain verified.
It attaches before that word's single owned trailing space, or inserts no space when
the original commit was spaceless. It refuses selected ranges, password fields,
inline editors, terminals and remote-desktop fields (see
[Advanced Settings](../settings/advanced.md#terminal-apps)) and stale editor/word ownership. Observed caret movement, changing
fields or preferences, typing another character, or invoking a duplicate suffix
invalidates attachment. Android does not identify which operation caused a selection
callback: an identical manual move during the brief owned-callback window can be
ambiguous, so cross-editor manual testing remains necessary.

Immediately press Backspace to undo only the suffix, preserving the base word and
its spacing. A refused or partial undo consumes that key press so whole-word swipe
undo cannot delete the word underneath it. An uncertain editor write can leave text
or a selection changed; there is no blind retry or compensating deletion.

Personalized learning replaces the exact owned commit with the full suffixed word.
Undo uses a fresh identity to replace it back; fragments like `s` are not separately
learned. If a learning receipt expires after the text edit, the text remains and
learning context is cleared rather than inventing another observation. Owned counts
can be reversed; old timestamps and vocabulary evictions are not restored.
