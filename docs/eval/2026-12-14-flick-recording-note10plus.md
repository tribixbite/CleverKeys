# First human flick recording: Note10+ (2026-12-14)

The first human session of the Swipe Debug "Short/long swipe collisions" activity
(spec [`docs/specs/swipe-playground.md`](../specs/swipe-playground.md)), the evidence the F2 plan
waited for ([§D.4](../plans/2026-12-12-f2-north-subkey-plan.md)). One maintainer session, one
phone, one layout: read it as a first data point, not a population.

## Session

| | |
|---|---|
| Device | Samsung SM-N975U1 (Note10+), Android 12, 420 dpi, portrait, keyboard height 27 % |
| Build | debug `020a250ea` (apk sha256 `5eede8df…`), Max Distance 140 %, Min 28 % |
| Layout | QWERTY (US), the debug app's default: **no north subkeys, so no N block** |
| Prompts | 149, all recorded, none skipped; 4.6 min (seed 660034176030482) |
| Data | `~/.cache/cleverkeys-test/flick-sessions/note10plus_20261214_133635.json` (local trace pool, not in git) |

Report: `python3 tools/flick_session_report.py <export.json>`.

## Results

Distance = farthest point from touch-down, % of the start key's diagonal (the unit of
`short_gesture_max_distance`).

| Block | n | Correct | Distance min / p10 / median / p90 / max | Duration median / max |
|---|---|---|---|---|
| NE flicks | 35 | 32 | 35 / 42 / 58 / 70 / **86** | 142 / 183 ms |
| Short words | 64 | 63 | **63** / 86 / 131 / 193 / 219 | 200 / 508 ms |
| Taps | 40 | 40 | 0 / 0 / 1 / 2 / 3 | 90 / 108 ms |
| Holds | 10 | 10 | 1 / 1 / 3 / 5 / 5 | 1146 / 1333 ms |

Misses:
- NE `"` on m: angle 11°, 77 %, crossed into k, so a word candidate; word candidates accept only
  the exact sector (north, empty here) → word swipe "mk".
- NE `4` on r: angle 22°, 49 %, word candidate, the same path → word swipe "r".
- NE `"` on m: touch-down landed on the key below m (start key is an icon key); a miss-hit.
- Word "aw" → "ae" at 105 %: the decoder's choice, not a short/long collision.

## Findings

1. **Distance does not separate flicks from short words.** Flicks reached at most 86 % of the
   diagonal, short words started at 63 % ("we" 63 %, "as" 74 %): they overlap from 63 to 86 %.
   More than half of the word swipes ended under the 140 % cap and still committed the word: the
   path-shape test (`d4e84701e`) does the separating, 63/64 here. A lower Max Distance default
   would not help this user; nothing here argues for one.
2. **North-east flicks drift toward north.** Release angles 11-38° (intended 45°), median offset
   −21°; 16 of 35 ended inside the north sector (the classifier's own `direction16` put 17 there,
   one on the 22.5° edge). On this layout north is empty: non-candidate flicks keep the ±1 bin
   fallback in `Pointers` (`resolveNearestShortSwipe`) and found the NE subkey, which saved 14 of
   them; the 2 word candidates did not (see misses). **On a layout with north subkeys** (the
   maintainer's SwiftKey-style layout) those flicks would type the NORTH subkey. That is the case
   for a release-angle rule or a wider NE sector, not for a distance change.
3. Taps and holds are cleanly separated (taps ≤ 3 % and ≤ 108 ms; holds ≤ 5 % and ≥ 1.1 s).

## Open

- A session on a layout WITH north subkeys (an N block) is needed before choosing an angle rule:
  it shows whether N flicks drift the other way (toward NE/NW) and how far the two overlap.
- More people and phones; this is one hand on one 6.8" phone.
