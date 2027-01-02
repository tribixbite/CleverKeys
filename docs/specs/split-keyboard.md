# Split keyboard

**Status:** implemented 2026-12-30. **Issue:** gh #115 (the split layout; the floating keyboard and
swiping on one half, also asked for there, are not part of this).

## Behaviour

On a wide screen the keyboard shows in two halves, one for each thumb. It is not a layout: whatever
layout is selected is cut in the middle and its halves are moved apart, with the number row, the
bottom row and the extra keys, and so are the symbol, Greek/Math, number and phone pages.

- **When.** The screen's smallest width is 600 dp or more (`Config.WIDE_DEVICE_THRESHOLD`): an
  unfolded phone or a tablet, either way up. The SMALLEST width, so a regular phone held sideways,
  and a folded foldable, keep the whole keyboard. Folding and unfolding switch at once.
- **Not** while the numpad is shown beside the letters (Settings → Input Behavior → Show Numpad): it
  already takes the extra width.
- **Settings → Appearance.** *Split keyboard* says where: **Never**, **Foldable phones** (the
  default) or **Foldable phones and tablets**. It names the devices rather than being on or off so
  that the default is one value everywhere and a backup restored on another kind of device means the
  same there. Gboard and Samsung Keyboard also start split on foldables, and Samsung's tablets start
  whole. *Repeat middle keys when split* is a switch, on by default. Both are visible but disabled
  on a device whose screen can never be wide enough.

## The cut

`KeyboardSplitter` (pure). No key changes its width and no row its offset, so H stays half a key
right of Y and the keys are where they are on the folded phone. That is what Samsung Keyboard does;
Gboard squares each half off instead, which puts H under Y (or nearly a key right of it) and gives
letters up to four widths.

| | |
|---|---|
| Cut | the middle of the keyboard, or `<keyboard split_at="…">` in key widths; `split_at="0"` = never |
| Gap | 26.25 % of the keyboard's width (2.6 keys on a ten-key row) |
| Side margins | 4 % each |

A key that lies across the cut:

1. the space bar, or a key as wide as one, is stretched over the gap and stays one key: a thumb finds
   it anywhere, and sliding along it moves the cursor as usual;
2. a key that types a character, with at least a quarter of its width on each side, is on both halves
   while *Repeat middle keys when split* is on (G and V on QWERTY, three letters on ЙЦУКЕН, the colon
   on the symbol pages). The copy stands in the gap, one key left of its right-hand neighbour, so
   turning the setting on or off moves no other key. It is left out where it would not leave half a
   key of empty strip;
3. anything else goes to the half it is more on, the left one when that is a tie.

A number pad cannot be cut in the middle, through its digits: `numeric.xml` and `pin.xml` declare
`split_at="1.5"`, the column edge left of 7 4 1, which puts the digits on the right half.

A layout stays whole when it is less than six keys wide and names no cut, or when every row already
leaves a key or more of empty space at the cut (a custom layout that is split by hand).

## Implementation

- `LayoutModifier` splits last, in `modify_layout` (after the number row and the extra keys) and in
  the three `modify_…` functions of the pages, while `Config.split_active`
  (`SplitKeyboardPrefs.active`, resolved in `Config.refresh`, which runs on every fold and
  configuration change).
- The result carries its cut, `KeyboardData.split` (`KeyboardSplit`: cut and gap in key widths). Its
  users read it instead of looking for a gap:
  - `KeyboardGeometry` (taps and TalkBack): the gap is shared by the two keys beside it. Any other gap
    still belongs to the key on its right.
  - `swipe/SplitGap` (both swipe engines): keys and trace are CLOSED before decoding. The right half
    moves back by the gap and a repeated key falls on its first copy, which leaves exactly the
    keyboard in one piece. Where the finger crossed, the samples over the gap are dropped and the
    crossing takes as much less time as it is shorter. The first and the last sample count for the
    nearer half, because G and V reach into the gap.
  - `LayoutLetterGrid` (autocorrect): the same neighbours as on the whole keyboard.
- Per-key customization is keyed by the key's own value, so both copies of a letter share it.
- Whether the device folds is `FoldStateTracker.isFoldableDevice` (hinge sensor), handed to `Config`
  as `Config.foldableDevice` by the service and by Settings.
- Both preferences are ordinary defaults for Backup & Restore and Reset; an import accepts only the
  three stored values of `split_keyboard` (`SplitKeyboardMode`).

## Accuracy

No swipes recorded on a split keyboard exist, so 283 recorded human ones (the bench's phone `note`,
`docs/eval/2026-12-21-keyboard-bench-data`) were moved onto it, letter by letter
(`SplitKeyboardSwipeReplayTest`). First choice right, of 283, measured 2026-12-30:

| | whole keyboard | split | split, gap not closed |
|---|---|---|---|
| CTC, no repeated letters | 263 | 264 | 251 |
| CTC, repeated letters, the nearer / the farther G and V | 263 | 265 / 264 | 240 / 245 |
| Geometric, no repeated letters | 203 | 223 | 226 |
| Geometric, repeated letters, nearer / farther | 203 | 222 / 221 | 211 / 217 |

Splitting costs no accuracy on either engine. The geometric engine's higher numbers on the split
keyboard are not a gain to count on: moving a swipe also changes its proportions. A person's own
swipes on a split keyboard remain to be measured.

## Tests

- `KeyboardSplitterTest` (pure): the rules above, and for every shipped layout that nothing overlaps,
  that every row keeps an empty strip, and that closing the halves gives back the layout.
- `swipe/SplitGapTest` (pure): the closed keys equal the whole keyboard's on every Latin layout; traces
  that cross, stray, begin and end in the gap.
- `swipe/SplitKeyboardSwipeReplayTest` (pure, needs the ONNX natives): the accuracy above.
- `SplitKeyboardLayoutTest` (mock): the real parser and `LayoutModifier`, the pages, `split_at`, the
  autocorrect grid.
- `SplitKeyboardPrefsTest`, `a11y/KeyboardGeometryTest` (pure): when it applies; who owns the gap.
- Not covered: a real foldable or tablet has to be checked by hand (fold and unfold with the keyboard
  open, both ways up, each page).
