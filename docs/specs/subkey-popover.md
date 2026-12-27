# Subkey popover (hold-then-select)

**Status:** implemented 2026-09-30; audit fixes 2026-10-08 (typed custom slots, TalkBack, second finger, blank slots, saveable editors); modifiers 2026-11-23; command keys (Esc, Tab, ABC, 123+…) 2026-11-24; device feel check pending. **Owner request:** "the more traditional hold-then-select
subkey popover found in mainstream keyboards".

## Behaviour

1. **Open.** Holding a character key past `longpress_timeout` without moving (the same
   stillness rule that separates a hold from a swipe: 8 dp, `Config.HOLD_STILLNESS_DP`, since
   2026-12-10; a raw 15 px before) opens a popover. It is a 3×3 grid centred
   on the finger (clamped inside the keyboard, see Architecture): the 8 subkey slots around a
   neutral centre that shows the held key. Each cell is one key wide (at most a third of the view, for a space bar) and one row tall, so the
   finger reaches a slot by moving about one key.
2. **Slots.** Each slot shows what a short swipe in that direction would do:
   - the user's custom mapping if there is one;
   - otherwise the layout's subkey, with the current modifiers applied (shift gives `!` over `1` where the layout says so);
   - otherwise nothing ("empty", drawn as a faint `+`).

   A slot mapped to the `removed` placeholder counts as empty. On a key that cannot carry
   mappings (no key code, e.g. a multi-character label) an empty slot is drawn blank and is
   never selected or ticked: it reads as the neutral zone.
3. **Select.** Finger displacement from the grid centre picks the slot:
   - inside the neutral rectangle (width and height are percentages of the key's width and height, set by the user): no slot;
   - outside it: the 45° sector of the displacement, with dx and dy normalised by the cell size so the sector borders run along the grid diagonals.

   The selected slot scales up further (from 1.0 to 1.3, spring) and a light haptic tick marks each change.
4. **Release.**
   - In the neutral zone: nothing happens.
   - On a default subkey: it is emitted exactly as a short swipe would emit it (shift capitalisation of word labels, dead keys latch).
   - On a custom mapping: it is executed. A *typed* mapping — single-character custom text, or a
     catalogue command naming a character key (`nbsp`) — is emitted through the key pipeline
     exactly like a default subkey, so autocapitalisation, smart punctuation, automatic space and
     typed-word/terminal tracking apply (see Command routing). Multi-character text stays a
     literal macro.
   - On an empty slot: the popover closes and the **assign** screen opens for (key, direction).
5. **Dwell to edit.** Resting on an assigned slot (default or custom) for 3 s closes the popover and opens the **edit** screen for that slot; the release that follows does nothing. From 0.8 s a progress border runs clockwise from the top centre around the **whole popover** (a faint full track, then the fill), so the user can see it coming and move away. It was first a ring around the selected cell, which sat under the finger (owner report 2026-10-01).
6. **Scope.** Keys whose main value is a Char or String and not special, and the modifiers a
   double tap locks (`KeyValue.FLAG_DOUBLE_TAP_LOCK`: Shift, Ctrl, Fn, Alt, Meta) while the
   double-tap lock (`lock_double_tap`) is on, since a double tap then locks them (2026-11-23,
   maintainer: "make it so holding ctrl and shift activate the subkey popup instead", then
   "shouldnt Fn key follow suit?"). With that setting off, or under TalkBack, their hold still
   locks, and so does the hold of one with nothing to show (an empty grid would replace the
   lock). A neutral release on one does nothing (a latch already there stays). A modifier press
   that has typed with another key (a chord: Ctrl+C with two fingers) opens nothing.

   **Command keys** open it too, when they have something to show (a layout subkey or a custom
   mapping) (2026-11-24, maintainer: "shouldnt the esc and tab and ABC key show popup subkeys on
   long press too?"): the Event keys (ABC, 123+, emoji, the pane and layout switches) and the
   editing commands, whose hold did nothing, and the key events nobody holds to repeat (Esc, Tab,
   Insert, F1–F12, Menu, play/pause/stop/next) (`Pointers.isPopoverCommandKey`). With nothing to
   show they keep their old hold: Esc repeats, ABC does nothing and still switches on release.

   Keys that already own the hold keep their behaviour:
   - keys with arrow subkeys (the nav key between space and Enter; not space) enter TrackPoint,
     a modifier given arrow subkeys included (maintainer 2026-11-23: "dont overwrite the
     trackpoint style nav for holding the nav key");
   - the dead keys latch;
   - backspace repeats or selects;
   - `modify_long_press` remaps (voice/IME switch);
   - Enter and the editor action key (Send, Go, Search…): a slow press of the key that sends must
     still send, and a neutral release sends nothing, so their subkeys stay a short swipe;
   - the arrows, page and line jumps, forward delete and the volume, brightness, zoom and seek
     keys keep their hold (`KEYEVENTS_KEEPING_THEIR_HOLD`): they repeat when
     `keyrepeat_backspace_only` is off; with it on (the default) only Backspace and the arrows
     repeat (#81), the others act once. Device check 2026-11-25 (Saga, release r8): Enter, Send and
     a volume key held 2.2 s, no popover, one action. An arrow as a key's main value counts as
     navigation since 2026-11-25 (`Pointers.handleLongPress` asked only `hasNavigationSubkeys`, so a
     custom layout's arrow key acted once; `ReleaseClaimGestureModesTest`).

   On eligible keys the popover **replaces key repeat** while it is enabled; repeating a letter
   (or an Esc or Tab that has subkeys) by holding is what it gives up.

   The `modify_long_press` rule only remaps Event keys. It is checked before the command-key rule,
   so voice typing and the keyboard switch keep their remap; pinned by a test.

   - **TalkBack.** While touch exploration is on (`AccessibilityManager.isTouchExplorationEnabled`)
     the popover never opens: it is drawn only and exposes no accessibility nodes, so a blind
     user would get a silent hold. Those keys keep their previous hold (key repeat).
     The same eight slots reach TalkBack users as custom accessibility actions on each key
     (2026-10-26): `Pointers.accessibilityShortSwipeSlots` resolves them with
     `SubkeyPopoverSlots.resolve` (custom before default, `removed` = empty, short gestures
     off = none), `a11y/ShortSwipeAccessibilityActions` names them ("Clipboard manager
     (Southwest)"), and `Pointers.performAccessibilityShortSwipe` dispatches the chosen one
     through the real `emitSubkeyValue` / `executeCustomShortSwipe`. Pinned by
     `ShortSwipeAccessibilityActionsTest` (pure), `PointersAccessibilityShortSwipeTest` (mock,
     event-for-event parity with a real flick) and `KeyboardAccessibilityInstrumentedTest`.
7. **Second finger.** A new finger landing while the popover is open dismisses it, as mainstream
   keyboards do. The first finger's release is then inert (nothing typed, no latch cleared); the
   new finger behaves as any second pointer, so a shift it latches survives.

## Assign / edit screens

- `SubkeyAssignActivity` is a translucent dialog activity started from the IME with a new task and excluded from recents. Finishing it returns to the app that was being typed in.
- It **reuses** the per-key customisation pieces:
  - `CommandPaletteDialog` picks the action;
  - `SubkeyKeyContext.resolveCode` finds the key on the keyboard's current layout entry, and `KeySubkeySources` resolves the slot, exactly as the per-key dialog's rows (`subkeyAssignSlot`);
  - `SubkeyEditPolicy` (pure) decides where an edit, removal or restore goes and `SubkeySlotActions` carries it out — the same two objects behind Settings → Short Swipe Customization's per-key dialog (subkey-customization-current.md "One policy for both screens");
  - `ShortSwipeAssignment` saves custom mappings with the confirmation toast; `ShortSwipeCustomizationManager` stores them.
- **Layout subkeys (2026-10-30).** Changing or removing a subkey the current BUILT-IN layout defines asks *"Change a subkey of the layout?"* (`LayoutCopyQuestionDialog`, shared with the per-key dialog): **Create copy** writes "<layout> (modified)" in the layout's place (`LayoutSubkeyEditor`), **Change in all layouts** makes the global custom mapping or `removed` blank this screen always made before. On a custom layout (a copy, an imported layout) the edit goes into its XML without the question. A slot that is not the layout's own (bottom row, Extra key, a custom mapping) is a custom mapping as before. Without a running keyboard the slot falls back to what the popover reported, and every edit is a custom mapping.
- **Assign:** opens the palette directly.
- **Edit:** shows what the slot does, not just its label:
  - the label as the popover draws it (key-font icons through the key font), the action type and the slot's source badge (Layout / Built-in / Extra key / Hidden / Custom / Removed, `SubkeySourceBadge`), the layout's name for a layout subkey, and "Replaces …" when a custom mapping hides a subkey;
  - the action itself: a command's name and description; the full custom text; an intent's name, target type, action, data, MIME type, package/class and extras; a timestamp pattern with a live preview; or "built-in subkey from the keyboard layout" for a layout default.

  It offers:
  - *Edit* (custom mappings, except raw key events): the palette opens straight into that action's own editor, filled in — the text editor, the intent editor, the pattern dialog, or the label step for a command — with the existing label kept. Backing out of the editor lands on the full list, so the same screen also reassigns. Settings → Customize Per-Key Actions opens existing mappings the same way (`CommandPaletteDialog(initialMapping = …)`);
  - *Reassign* (the palette, empty);
  - *Remove*: a layout's own subkey is removed from the layout (after the copy question on a built-in layout); otherwise a custom mapping over an empty slot is deleted, and a shown subkey, or a custom mapping over one, is replaced by the `removed` placeholder (`SubkeyEditPolicy.globalRemoval`);
  - *Restore default*: only when a custom mapping hides a subkey (`SubkeyEditPolicy.restore`).
- *Remove* is drawn in the error colour.
- Removing uses the existing `removed` command, so no storage change.
- **Palette layout** (2026-10-01): a compact title row with the key and direction as subtitle; the search field stays fixed; Template / Custom text / Send intent / Timestamp are one row of four compact tiles that is the list's first item, so it scrolls away (while searching, only matching tiles stay); category headers stick while their commands scroll; the dialog fills 96 % × 94 % of the window.
- **Rotation** (2026-10-08): the palette's edit state (search, typed text, template mode, the open step, the pending label, intent and timestamp drafts), the intent editor's fields and the assign screen's open palette are `rememberSaveable`, so rotating mid-edit keeps them. Commands are saved by name and intents as their JSON.

## Command routing

A custom mapping (short swipe or popover slot) runs through `CustomShortSwipeExecutor`, with events and editing actions finished by `Keyboard2View.onCustomShortSwipe`. Mappings whose effect lives in the key pipeline are instead emitted like a layout subkey (`CommandRouting.keyPipelineValue` → `Pointers.emitSubkeyValue` → `KeyEventHandler`):
- modifiers and dead keys (latch onto the next key), `compose`, timestamp, macro and slider keys. Before 2026-10-01 they reached `onCustomShortSwipe`, logged "Unhandled KeyValue kind" and did nothing;
- typed values (2026-10-08): single-character TEXT (one code point, not a control character) and catalogue commands that resolve to a Char key or a non-echo String key (`space`, `nbsp`, niqqud, combining marks). The executor's raw `commitText` skipped autocap, smart punctuation, automatic space, inline search/edit routing and typed-word/terminal tracking. Multi-character TEXT stays a literal macro (`'s` is not split into keys). `Keyboard2View.onCustomShortSwipe` types the same values (`CommandRouting.typedValue`) for callers that reach it directly. `shareText` now invokes the field's Share action; it used to only copy. `CommandRoutingTest` guards the whole catalogue: every command reaches a path that performs it.
- An activity rather than an in-IME dialog, because the palette has a search field. The IME cannot type into its own window, and nothing hosts Compose in the IME window today.

## Settings

| key | type | default | notes |
|---|---|---|---|
| `subkey_popover_enabled` | Boolean | `true` | An upgrade from below config v5 is seeded `false` by `SubkeyPopoverMigration` only when its letter keys repeat (`keyrepeat_enabled` on, `keyrepeat_backspace_only` off), unless it has already chosen (revised 2026-11-23; it seeded every upgrade off). A device already past v5 keeps what it has. |
| `subkey_popover_neutral_width` | Int % of key width | 60 | 20–150 |
| `subkey_popover_neutral_height` | Int % of key height | 60 | 20–150 |

They live under Gesture tuning, beside the other hold and short-swipe settings. Every setting is
read through `ConfigSnapshot`, captured at touch-down (ARC-072).

## Architecture

- `SubkeyPopoverGeometry` (pure): `slotAt(dx, dy, cellW, cellH, neutralW, neutralH): SwipeDirection?`.
- `SubkeyPopoverSlots` (pure): the eight `Slot`s for a key, given a custom-mapping lookup and a modifier function.
- `Pointers`:
  - `FLAG_P_POPOVER_MODE`, plus a `popover` state on the pointer (origin, slots, active slot, dwell timer).
  - A branch in `handleLongPress` opens it.
  - `onTouchMove` updates it and returns early (no swipe path, no slider).
  - `onTouchUp` resolves it through the extracted `emitSubkeyValue` (shared with the short-swipe path).
  - `onTouchCancel` dismisses it.
- `IPointerEventHandler`: `onSubkeyPopoverShow / Update / Dismiss`, `onSubkeyAssignRequested(SubkeyAssignRequest)` and `isTouchExplorationEnabled()`. All have default bodies (no-op / false), so test fakes need no changes.
  - `onTouchDown` closes an open popover (second finger); `onTouchCancel` and `clear()` dismiss it and stop its dwell timer.
- `SubkeyAssignExtras` (pure) writes and reads the request as the assign activity's intent extras.
- `Keyboard2View` draws the open popover last in `onDraw` through `SubkeyPopoverRenderer` (theme key paints; open, selection-scale and dwell-ring animation; no per-frame allocation).
  - It is drawn inside the key view, not in a `PopupWindow`, because touch coordinates in an IME window are clamped to the view: a slot outside the view could never be reached.
  - So the grid is clamped inside the view (`SubkeyPopoverGeometry.gridCentre`) and hit-tested in its drawn coordinates. The clamp's height stops at the navigation bar: the view reaches under it (`_insets_bottom`), and a bottom-row key's cells were drawn behind the system's buttons (2026-11-24, `Keyboard2ViewPopoverMetricsTest`).
  - A clamped grid can leave the resting finger over a slot, so selection waits until the finger moves (`isArmed`, 15 % of a cell) — an unmoved release never types anything.

## Tests

- `SubkeyPopoverGeometryTest` and `SubkeyPopoverSlotsTest` (pure).
- `SubkeyPopoverMigrationTest`.
- `PointersSubkeyPopoverTest` (mock tier, built like `PointersShortSwipeCustomOverrideTest`): open on hold; a neutral release emits nothing; a slot release emits the default or custom mapping; single-character text and Char-kind commands are typed through the pipeline; a custom dead-key mapping latches; an empty slot asks for assign; the 3 s dwell asks for edit and leaving a slot cancels it; repeat is not started; TalkBack keeps the old hold; a second finger dismisses (inert release, B's shift stays latched); blank slots are not selected; cancel/clear dismiss; modifier, navigation-subkey and long-press-remapped keys keep their hold; shift through a layout modmap types `!` over `1`; Esc, Tab and ABC show their subkeys and emit the chosen one, a neutral release on ABC switches nothing, a custom mapping on Esc opens it, a command key with nothing to show keeps its hold, Enter, the action key, an arrow and volume up keep theirs.
- `PointersShortSwipeCustomOverrideTest`: the same routing for plain short swipes (typed single characters and Char-kind commands, literal multi-character macros, a dead-key mapping latches).
- `CommandRoutingTest` (pure): pipeline vs executor routing; every Char/String-kind catalogue command is typed through the pipeline; every catalogue command has a path.
- `SubkeyAssignExtrasTest` (pure): the assign request round-trips through the intent extras.
- `SubkeyEditPolicyTest`, `SubkeyAssignSlotTest` (pure): the shared edit rule, and the screen resolving its slot like the per-key dialog. `SubkeyAssignScreenSourcesComposeTest` (instrumented): the source badge and "Replaces …", Remove on a built-in layout's subkey asks, Create copy writes the modified copy, Change in all layouts keeps the global `removed` mapping.
- Drift guards: `SettingsDefaultsDriftTest`, `SettingsResetPolicyTest`, `ConfigSnapshotFixture`.
