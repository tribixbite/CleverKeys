# F2, the north-subkey collision: decision map, benchmark and plan (2026-12-12)

Finding F2 of `docs/audit/2026-12-10-swipe-robustness-and-settings-audit.md`: on a layout with a
subkey north of a letter (the shipped SwiftKey-style layout has one on every letter), a short
word drawn as one straight stroke toward the row above ("see", "by", "aw") is released inside
the North sector of its starting key and types the subkey. Maintainer constraints for this
study: the north subkeys stay where they are; the path-containment rule stays out of
production; no production code changes; no phone.

Branch `agent/f2-plan` from `origin/develop` `3acad5db6`. Nothing under `src/main` was touched.
Changed: `scripts/short_swipe_route_model.py` (the current tree's flags, a metric parameter,
`trace_features` / `route_fast`), `scripts/swipe_settings_sweep.py` (modes `selfcheck`, `kotlin`,
`f2`, `f2report`, `f2svg`), this document, its figures and its generated tables.

## 0. What was run, what was read, what is synthetic

| Tier | Meaning |
|---|---|
| **Run (real code)** | `ShortWordSubkeyRouteTest` (the registered guard, real `Pointers` on the JVM) on the first 15,000 corpus rows at this branch's head; used only to check the model (section B.1). |
| **Run (model)** | The route model at the current tree (`m.current(g)`: shape test, time-on-key dwell, F3 `swipe_min_distance_percent`, F4 path rescue, F5 wide-key cap, F6 non-character boundary) on **98,695 real word swipes** (`~/.cache/cleverkeys-test/futo_train100k.jsonl.gz`: 98,896 words of two or more letters, 201 of them not starting on a letter). |
| **Synthetic** | Every deliberate flick, tap and hold, and the two-letter words "hi" and "aw". **No recording of a deliberate flick, tap or hold exists** in `~/.cache/cleverkeys-test` (searched for flick, subkey, short, tap, hold; the directory holds word-swipe corpora, decoder outputs and voice samples only). Every number about flicks, taps or holds below comes from a generator and is labelled SYNTHETIC. |
| **Read** | Derived from the source. Marked "read". |

The task named `combined_english_swipes.jsonl.gz` as the 98,695-trace file. That file holds 8,607
swipes; the audits' 98,695 are the FUTO file above, which is what was replayed here.

Real words per case of interest: "see" 43, "by" 828 (4 more start off a letter), "no" 131,
"we" 46, "as" 896, "it" 1,070, "the" 9,015, "hi" 1, "aw" 0.

**Writer and device ids.** The corpus has none. Each row carries only the recording canvas
size (501 distinct sizes in 100,000 rows, 318 to 516 dp wide, all 170 dp tall for three rows).
The canvas is used as a device proxy: canvases were ranked by row count and dealt alternately
to a tuning set and an evaluation set (248 canvases each; 53,675 and 45,020 letter-start words),
so no canvas is in both. This is a split by device class, not by person.

## A. Decision map: every gate between touch-down and commit

All line numbers are `src/main/kotlin/tribixbite/cleverkeys/` at `3acad5db6`. "Diagonal" is
`Keyboard2View.getKeyHypotenuse` (`Keyboard2View.kt:1213-1237`): the hypotenuse of the starting
key's own cell, `sqrt((key.width x keyWidth)^2 + (row.height x row_height)^2)`. Reference phone
1080 x 2340 px at 27 % height: letter cell 108 x 160 px (41 x 61 dp at 420 dpi), diagonal 193 px.

### A.1 Thresholds

| # | Gate | Unit | Default (reference px) | Slider / stored range | Evaluated at |
|---|---|---|---|---|---|
| 1 | Long-press timeout `longpress_timeout` | ms | 600 | slider 200-1000 (`Config.kt:907`), import and read clamp 50-2000 (`Config.kt:1005`, `1699`) | timer started at touch-down `Pointers.kt:1118-1120`, `1819-1823`; stopped when a word latches (`1590`) |
| 2 | Hold stillness radius `HOLD_STILLNESS_DP` | dp, fixed | 8 dp (21 px) | none (`Config.kt:2329`, `1915`) | `Pointers.kt:2193`: the farthest point since touch-down (`1415`) must be within it when the timer fires |
| 3 | Eager slider / Event subkey `swipe_dist` | (value / 25) x screen short side / 10, px, **Manhattan** | 23 -> 99 px | slider 5-30 (`InputBehaviorSection.kt:352-362`), import and read 1-50 (`Config.kt:1015`, `1676-1678`) | every MOVE, `Pointers.kt:1469-1473`; acts only toward a Slider subkey, or an Event subkey when the gesture cannot be a word (`1496`). No shipped letter has either, so it does not decide letters. |
| 4 | Sample accepted: noise `swipe_noise_threshold` | raw px | 1.26 | 0.5-10 (`Config.kt:947`) | `ImprovedSwipeGestureRecognizer.kt:193`; also dropped: clock not advanced (`172`), gap over 500 ms (`182`) |
| 5 | Key registered: dwell `swipe_min_dwell_time` while faster than `swipe_high_velocity_threshold` | ms; px/s | 7 ms; 1000 px/s | 0-50 (`Config.kt:933`); 200-2000 (`949`) | `SwipeKeyRegistrar.kt:112` |
| 6 | Key registered: travel `swipe_min_key_distance`; not among the last 5 keys | raw px; keys | 15 px; 5 | 15-80 (`Config.kt:945`); fixed (`SwipeKeyRegistrar.kt:56`) | `SwipeKeyRegistrar.kt:127` |
| 7 | **Word candidacy**: path longer than `swipe_min_distance_percent` and two letter keys registered | % of a one-unit key's WIDTH | 67 % -> 72 px | 15-100 (`Config.kt:939`) | every accepted sample `ImprovedSwipeGestureRecognizer.kt:219`; again at release (`promoteWordCandidacy`, `Pointers.kt:624`, `737`, `891`) |
| 8 | **Short/long boundary** `short_gesture_max_distance`: displacement from the TOUCH-DOWN point | % of key diagonal | 141 % -> 272 px = 2.52 key widths = 1.70 key heights | slider 50-200, import 50-200, read clamp 50-200 (`Config.kt:913`, `1885-1886`; `SettingsValidation.kt:435`; `GestureTuningSection.kt:105-123`) | every MOVE and the UP: `noteDistanceFromStart` `Pointers.kt:1397-1407` (called `1461`, `427`, `1621`); again at release `703-704`, `715`. With short gestures off the boundary is gate 9 instead (`1399-1403`). Non-character keys use the default 141 % at release whatever the slider says (`703-704`, `3066`). |
| 9 | **Short-swipe minimum** `short_gesture_min_distance`: release displacement | % of key diagonal | 28 % -> 54 px = 0.50 key widths = 0.34 key heights | slider 10-60 (`Config.kt:910`, `GestureTuningSection.kt:84-96`), import and read 10-95 (`Config.kt:1008`, `1887-1890`), then `min <= max` (`consistentShortGestureMin`, `Config.kt:968`) | `ConfigSnapshot.kt:191-197` via `Pointers.kt:1140-1143`; used at `690`, `715`, and for the Backspace / nav-key tap test (`478`, `519`). On a key wider than one unit it is capped at `swipe_dist_px x 0.8` but not below a one-unit key's minimum. |
| 10 | Mid-move word latch | boolean | gate 7 AND gate 8 crossed AND a letter start | | `Pointers.kt:1586-1591` |
| 11 | Touch-up classifier | px, ms | crossed gate 8 AND (path >= half a key width OR elapsed > `tap_duration_threshold` 150 ms, slider 50-500) | `Config.kt:927` | `GestureClassifier.kt:51-61` at `Pointers.kt:604`; SWIPE without candidacy is demoted to TAP (`623-629`). Reduces to "crossed gate 8" (audit section 5). |
| 12 | Release sector | degrees | 16 bins of 22.5 deg paired into eight 45 deg sectors; North = within 22.5 deg of straight up | none | `Pointers.kt:717-720`, table `3168-3172` |
| 13 | Shape test (word candidates only) | ratio of the down-to-release chord | bend >= 0.30 or overshoot >= 0.60 -> word | constants (`ShortSwipeShape.kt`) | `Pointers.kt:750-778` |
| 14 | Subkey lookup | sectors | word candidate: the exact sector only (`808-809`); otherwise the sector, then one 22.5 deg bin either side (`817`, `resolveNearestShortSwipe` `1248`); a custom mapping first (`785-793`) | none | as cited |
| 15 | Empty-sector word fallback | boolean | candidate and nothing in the sector -> word | none | `Pointers.kt:850-857` |
| 16 | Return-trip rescue | px, ratio | candidate, path >= one key width, release displacement < path / 2 -> word | constants | `Pointers.kt:891-901` |
| 17 | Path containment | share of path length inside the start key | **logged only** in verbose builds; decides nothing | none | `Pointers.kt:752-770`, `ShortSwipeContainment.kt` |

### A.2 Order of evaluation

Touch-down (`onTouchDown`, `Pointers.kt:1039`):

1. Capture the settings snapshot (`1058`); every later gate reads this copy.
2. Start the recognizer for the pointer that owns the path (`1068-1080`); defer the letter's
   key-down (`1101-1113`); start the long-press timer, gate 1 (`1118-1120`).

Every MOVE (`onTouchMove`, `1409`):

3. Record the farthest distance from the touch-down point (`1415`), which gate 2 reads.
4. Gate 8: set `hasLeftStartingKey` once the displacement exceeds Max Distance (`1461`). It
   never clears.
5. Gate 3: slider or Event subkey (`1469-1513`). Not reached by letters on shipped layouts.
6. Feed the recognizer (`1517`, `1566`): gates 4, 5, 6, then gate 7.
7. Gate 10: candidate and past the boundary and a letter start -> latch as a word and stop the
   long-press timer (`1586-1591`). The release then commits the word (`430-436`).

Timer (`handleLongPress`, `2109`), if it fires first:

8. Gate 2: the finger never left the 8 dp radius -> subkey popover (`2204`), or modifier lock,
   or key repeat. Otherwise the timer does nothing and never fires again.

Touch-up (`onTouchUp`, `402`), when no word latched and no popover opened:

9. The release point is the UP position (`409-410`); gate 8 once more for it (`427`).
10. Gate 11 (`604`): past the boundary and a candidate -> **word** (`638-645`). Past the
    boundary and not a candidate -> TAP, and for a letter the short-swipe branch is closed
    (`681`), so the result is step 15 or 16.
11. Inside the boundary: gates 9 and 8 on the release displacement (`715`). Shorter than the
    minimum -> step 15. Otherwise:
12. Gate 12 picks the sector (`717-720`). Gate 7 is re-read (`737`).
13. Candidate: gate 13 (`750-778`): bent or overshooting -> **word**.
14. Gate 14: a custom mapping in the sector -> run it (`789-793`). Candidate: the exact
    sector's subkey -> **subkey** (`835-837`); empty -> gate 15, **word** (`850-857`).
    Not a candidate: sector, then +/- one bin -> **subkey**, else step 15.
15. Gate 16 (`891-901`): **word**.
16. **Tap**: the deferred letter is typed (`905-907`).

F2 is step 14 for a straight candidate: nothing after gate 13 looks at the gesture again, so a
straight two-letter stroke and a deliberate flick that crossed into a second key are the same
input to the same lookup. The only settings that move that outcome are gate 8 (a longer stroke
is a word before step 11 is reached) and, at its extreme, gate 9.

Tap against flick is gate 9 alone. Hold against everything else is gates 1 and 2. Flick against
word is gate 8, then gates 7, 13 and the sector's contents.

## B. Benchmark

Full tables (744 lines, generated): [`assets/2026-12-12-f2/f2-benchmark-tables.md`](assets/2026-12-12-f2/f2-benchmark-tables.md),
sections R0 to R12. The tables below are excerpts; every number is in that file.

### B.1 Method and checks

- **One pass per trace, every threshold pair from it.** The recognizer never reads Min or Max
  Distance, and the mid-move latch is "candidate in the loop and some sample farther than Max
  from the touch-down point". `trace_features` keeps what the verdict depends on;
  `route_fast` gives the outcome for any (min, max, metric, subkey table).
  `swipe_settings_sweep.py selfcheck`: **638,976 comparisons against the full `route()`, 0
  mismatches** (4,000 corpus rows on three geometries, 1,312 synthetic gestures, 16 threshold
  pairs, three metrics, three layouts).
- **Model against the real code at this head.** `ShortWordSubkeyRouteTest` (34 tests, green)
  replays the first 15,000 corpus rows through the real `Pointers`:
  `{Nothing=11, Subkey=4, Tap=186, Word=14799}`. The model with `current(g)` gives the same
  outcome on **14,973 of 15,000**; the 27 others all start on Shift or Backspace, which the
  model does not route. Every letter-start row is identical.
- **Metrics.** `diag`: percent of the key diagonal (as built). `mean`: percent of the mean key
  size (w + h) / 2. `dir` (exploratory, not requested): percent of the key's extent along the
  gesture's own direction, i.e. of its height due north and of its width due east.
- **Equivalent cutoffs.** On the reference key the diagonal is 193.0 px and the mean size
  134.0 px, ratio 1.4405. "Mean 40.3 / 203.1 %" is the same 54 / 272 px as "diag 28 / 141 %"
  there. On other key shapes the two then differ.
- **Layouts.** Default QWERTY (corner subkeys), SwiftKey-style (north on every letter,
  north-east on the top row), julow (cardinal word shortcuts on 8 letters). The letter grid is
  the same for all three; only the subkey table changes.
- **Geometries.** 1080 x 2340 at 20, 27, 35, 45, 60 % keyboard height (the height slider is
  20-60); 720 x 1600 and 1440 x 3120 at 27 %; landscape 2340 x 1080 at 40 % (the landscape
  default); and "native": every trace on the aspect ratio of its own recording canvas, at
  420 dpi. Rows other than native stretch the normalised traces to the key grid, which assumes
  the writer scales the gesture with the keys.
- **Synthetic gestures** (generators in `swipe_settings_sweep.py`; 30 per key and subkey):
  flicks from a random point in the middle 60 % of the key, aim noise 8 degrees (SD), 60-180 ms,
  bow up to 6 %, in three PHYSICAL length bands, 23-42 dp, 42-65 dp and 65-99 dp (the audits'
  60-110, 110-170, 170-260 px at 420 dpi; 3.6 to 15.7 mm). Lengths do not scale with the key.
  Taps and holds: a press that drifts 0-4, 4-10 or 10-20 dp, and 700-900 ms holds drifting
  0-3 or 8-14 dp. Two-letter words: waypoints uniform in the middle 60 % of each key.
- **Outcome classes.** Word swipes: word; subkey (word -> flick error); first letter (the
  gesture is rejected as a word and the starting letter is typed); hold (the finger had not
  moved 8 dp when the long-press timer fired: 65 of 98,695 at every setting on the reference).
  Flicks: intended subkey; another subkey (wrong direction); word (flick -> word error);
  plain letter (rejection).

### B.2 Effective distances

Letter key, north. Width and height multiples are of the key's own cell.

| Geometry | Key px | diag / mean | Min 10 % | Min 28 % | Min 60 % | Max 50 % | Max 141 % | Max 200 % |
|---|---|---|---|---|---|---|---|---|
| 1080 x 2340, 27 % | 108 x 160 | 1.44 | 19 px, 7.4 dp, 0.18 w, 0.12 h | 54 px, 20.6 dp, 0.50 w, 0.34 h | 116 px, 44 dp, 1.07 w, 0.72 h | 96 px, 37 dp, 0.89 w, 0.60 h | 272 px, 104 dp, 2.52 w, 1.70 h | 386 px, 147 dp, 3.57 w, 2.41 h |
| 1080 x 2340, 20 % | 108 x 118 | 1.42 | 16 px, 6.1 dp | 45 px, 17 dp | 96 px, 37 dp | 80 px, 31 dp | 226 px, 86 dp, 1.91 h | 321 px, 122 dp, 2.71 h |
| 1080 x 2340, 45 % | 108 x 267 | 1.54 | 29 px, 11 dp | 81 px, 31 dp | 173 px, 66 dp | 144 px, 55 dp | 406 px, 154 dp, 3.76 w, 1.52 h | 575 px, 219 dp, 5.33 w |
| 1080 x 2340, 60 % | 108 x 355 | 1.60 | 37 px, 14 dp | 104 px, 40 dp | 223 px, 85 dp | 186 px, 71 dp | 524 px, 200 dp, 4.85 w | 743 px, 283 dp, 6.88 w |
| 720 x 1600, 27 % | 72 x 109 | 1.44 | 13 px, 6.5 dp | 37 px, 18 dp | 79 px, 39 dp | 65 px, 33 dp | 185 px, 92 dp | 262 px, 131 dp |
| landscape 2340 x 1080, 40 % | 234 x 109 | 1.50 | 26 px, 9.8 dp | 72 px, 28 dp | 155 px, 59 dp | 129 px, 49 dp, 1.18 h | 364 px, 139 dp, 1.56 w, 3.33 h | 517 px, 197 dp, 4.72 h |

The same slider numbers read as percent of the mean size on the reference key: 141 % = 189 px
(0.98 of today's 193 px per 100 %), **200 % = 268 px, today's default**.

Centre to centre, as percent of the diagonal on the reference key: "we" 56 %, "see" 87 %,
"hi" 118 %, "by" 168 %, "no" 186 %. Max 200 % puts every one of them inside the short zone.

### B.3 Joint Min x Max, reference geometry, real word swipes

98,695 swipes; counts. "First letter" is on the default layout. Identical under `mean` at the
equivalent percentages (R2-mean), as it must be.

| Min / Max (diag) | Window | SwiftKey: subkey | "see" /43 | "by" /828 | "no" /131 | Default: subkey | First letter | julow: subkey | Latched mid-move |
|---|---|---|---|---|---|---|---|---|---|
| 10 / 50 (both bottoms) | 19-96 px | 2 | 0 | 0 | 0 | 2 | 129 | 73 | 99.7 % |
| 28 / 50 | 54-96 px | 2 | 0 | 0 | 0 | 1 | 130 | 57 | 99.7 % |
| 28 / 70 | 54-135 px | 6 | 0 | 0 | 0 | 4 | 128 | 287 | 99.5 % |
| 28 / 90 | 54-174 px | 11 | 2 | 1 | 0 | 6 | 126 | 595 | 98.6 % |
| 28 / 100 | 54-193 px | 15 | 4 | 1 | 0 | 8 | 125 | 715 | 97.8 % |
| 28 / 120 | 54-232 px | 28 | 13 | 3 | 0 | 12 | 125 | 841 | 94.5 % |
| 28 / 140 | 54-270 px | 49 | 22 | 13 | 0 | 15 | 123 | 935 | 89.5 % |
| **28 / 141 (shipped)** | 54-272 px | **52** | **22** | **15** | 0 | 16 | 122 | 943 | 89.3 % |
| 28 / 170 | 54-328 px | 194 | 23 | 148 | 5 | 23 | 119 | 1,449 | 83.1 % |
| 28 / 200 | 54-386 px | **588** | 23 | **538** | 8 | 28 | 119 | 3,056 | 74.8 % |
| 10 / 200 | 19-386 px | 588 | 23 | 538 | 8 | 29 | 118 | 3,072 | 74.8 % |
| 60 / 141 | 116-272 px | 49 | 22 | 15 | 0 | 14 | 265 | 805 | 89.3 % |
| 60 / 200 (both tops) | 116-386 px | 585 | 23 | 538 | 8 | 26 | 262 | 2,918 | 74.8 % |
| 60 / 50 (min clamped to 50) | 96-96 px | 0 | 0 | 0 | 0 | 0 | 182 | 0 | 99.7 % |
| 95 / 141 (import maximum) | 183-272 px | 36 | 17 | 14 | 0 | 9 | **1,370** | 289 | 89.3 % |
| mean 40.3 / 141 (slider number kept, unit changed) | 54-189 px | 15 | 4 | 1 | 0 | 8 | 125 | 700 | 98.0 % |
| mean 40.3 / 200 | 54-268 px | 47 | 22 | 12 | 0 | 14 | 124 | 930 | 89.8 % |

Most of julow's count is the word itself by another route: at the shipped setting 834 of 943
are "as" typing the `as ` shortcut, 14 "by" typing `by `, 10 "it" typing `it `; "see" typing
`so ` (16) is a real error.

Reading it:

- **Max is the only setting that moves F2 on real words.** "see" goes wrong from Max 75 % up
  and saturates at 22-23 of 43 from 140 %; "by" starts at 80 %, is 15 of 828 at the default and
  **538 of 828 (65 %) at the slider's top**. All SwiftKey-style word -> subkey errors: 2 at 50 %,
  11 at 90 %, 52 at 141 %, 588 at 200 %.
- **Min does nothing for F2** until it is so high that the words become first letters instead:
  first-letter outcomes are 122 up to Min 35 %, 133 at 40 %, 174 at 50 %, 265 at 60 % (the
  slider's top) and 1,370 at 95 % (reachable by import).
- The default layout has the same slope at a tenth of the size: 1, 6, 16, 28 subkeys at Max
  50, 90, 141, 200 %.

### B.4 The same pairs, SYNTHETIC flicks, taps and holds

Percent of each synthetic set, reference geometry. "Lost as" is the long band.

| Min / Max (diag) | SwiftKey north kept, short / medium / long | Long ones lost as word / plain letter / other subkey | Default corners kept | Rolling tap 4-10 dp -> subkey (SwiftKey / default) | Sliding tap 10-20 dp -> subkey | Drifting hold 8-14 dp -> subkey |
|---|---|---|---|---|---|---|
| 10 / 50 | 76.2 / 0 / 0 | 61.9 / 38.1 / 0 | 74.5 / 0 / 0 | 11.0 / 18.6 | 28.2 / 45.1 | 25.8 |
| 28 / 50 | 76.2 / 0 / 0 | 61.9 / 38.1 / 0 | 74.5 / 0 / 0 | 0 / 0 | 0 / 0 | 0 |
| 28 / 70 | 99.7 / 45.1 / 0 | 61.9 / 38.1 / 0 | 99.6 / 43.5 / 0 | 0 | 0 | 0 |
| 28 / 90 | 99.7 / 99.5 / 4.6 | 59.0 / 36.4 / 0 | 99.6 / 99.4 / 4.3 | 0 | 0 | 0 |
| 28 / 100 | 99.7 / 99.5 / 27.3 | 45.1 / 27.6 / 0 | 99.6 / 99.4 / 27.0 | 0 | 0 | 0 |
| 28 / 120 | 99.7 / 99.5 / 70.8 | 18.1 / 11.0 / 0.1 | 99.6 / 99.4 / 69.9 | 0 | 0 | 0 |
| 28 / 135 | 99.7 / 99.5 / 99.4 | 0.5 / 0 / 0.1 | 99.6 / 99.4 / 99.4 | 0 | 0 | 0 |
| **28 / 141 (shipped)** | 99.7 / 99.5 / 99.4 | 0.5 / 0 / 0.1 | 99.6 / 99.4 / 99.4 | 0 | 0 | 0 |
| 28 / 200 | 99.7 / 99.5 / 99.4 | 0.5 / 0 / 0.1 | 99.6 / 99.4 / 99.4 | 0 | 0 | 0 |
| 15 / 141 | 99.7 / 99.5 / 99.4 | 0.5 / 0 / 0.1 | 99.6 / 99.4 / 99.4 | 0 / 0 | 24.9 / 38.7 | 13.1 / 21.0 |
| 40 / 141 | 61.7 / 99.5 / 99.4 | 0.5 / 0 / 0.1 | 62.9 / 99.4 / 99.4 | 0 | 0 | 0 |
| 60 / 141 | **0** / 88.2 / 99.4 | 0.5 / 0 / 0.1 | 0 / 89.1 / 99.4 | 0 | 0 | 0 |
| 60 / 200 | 0 / 88.2 / 99.4 | 0.5 / 0 / 0.1 | 0 / 89.1 / 99.4 | 0 | 0 | 0 |
| 60 / 50 (clamped: 96-96 px) | 0 / 0 / 0 | 61.9 / 38.1 / 0 | 0 / 0 / 0 | 0 | 0 | 0 |
| 60 / 70 (116-135 px) | 0 / 33.8 / 0 | 61.9 / 38.1 / 0 | 0 / 33.2 / 0 | 0 | 0 | 0 |
| 95 / 141 | 0 / 0 / 83.2 | 0.3 / 16.4 / 0.1 | 0 / 0 / 84.1 | 0 | 0 | 0 |

- A flick longer than Max is not a subkey: 62 % of the long north flicks are decoded as words
  (they crossed two letters) and 38 % type the plain letter, at every Max that cuts them.
- **No synthetic flick of up to 99 dp gains anything from a Max above 135 %.** What 142-200 %
  buys is flicks of 104 to 147 dp (16 to 23 mm); what it costs is section B.3.
- A wrong-direction subkey is 0.1 % at every setting (1 of 780 north flicks; aim noise 8 degrees
  against a 22.5 degree half-sector). Still holds open the popover at every setting (100 %).
- Clean taps (0-4 dp) never type a subkey from Min 10 % up; 2.7 % do at 5 %.

### B.5 The two metrics, and the third

At equal physical cutoffs on the reference key the metrics are the same numbers. They part
with the key shape. Same SETTING on every geometry (diag 28 / 141, mean 40.3 / 203.1,
dir 34 / 170; all 54 / 272 px due north on the reference key):

| Geometry | Metric | Max, px north / east | Max in key heights | SwiftKey: subkey | "see" /43 | "by" /828 | Default: subkey | First letter | Latched | SYN north flicks kept, s / m / l |
|---|---|---|---|---|---|---|---|---|---|---|
| 27 % (108 x 160) | diag = mean | 272 / 272 | 1.70 | 52 | 22 | 15 | 16 | 122 | 89.3 % | 99.7 / 99.5 / 99.4 |
| | dir | 272 / 184 | 1.70 | 91 | 23 | 49 | 20 | 121 | 91.3 % | 98.3 / 99.5 / 99.4 |
| 20 % (108 x 118) | diag | 226 / 226 | 1.91 | 72 | 13 | 43 | 14 | 121 | 92.5 % | 99.7 / 99.4 / 65.9 |
| | mean | 230 / 230 | 1.94 | 78 | 13 | 49 | 14 | 121 | 91.9 % | 99.7 / 99.4 / 68.7 |
| 35 % (108 x 207) | diag | 330 / 330 | 1.59 | 53 | 31 | 8 | 17 | 124 | 86.9 % | 86.5 / 99.5 / 99.4 |
| | mean | 320 / 320 | 1.54 | 48 | 30 | 4 | 16 | 124 | 88.0 % | 91.7 / 99.5 / 99.4 |
| 45 % (108 x 267) | diag | 406 / 406 | 1.52 | 62 | 33 | 4 | 30 | 137 | 83.1 % | 55.5 / 99.4 / 99.4 |
| | mean | 380 / 380 | 1.43 | 51 | 23 | 3 | 27 | 129 | 86.4 % | 65.4 / 99.4 / 99.4 |
| | dir | 453 / 184 | 1.70 | 105 | 38 | 32 | 34 | 120 | 87.1 % | 29.2 / 99.4 / 99.4 |
| 60 % (108 x 355) | diag | 524 / 524 | 1.47 | 134 | 31 | 4 | 66 | 185 | 75.9 % | 11.4 / 99.4 / 99.2 |
| | mean | 471 / 471 | 1.32 | 77 | 22 | 2 | 52 | 158 | 83.4 % | 30.3 / 99.4 / 99.2 |
| 720 x 1600, 27 % | diag = mean | 185 / 185 | 1.69 | 50 | 23 | 13 | 15 | 122 | 89.0 % | 99.5 / 99.4 / 82.3 |
| 1440 x 3120, 27 % | diag = mean | 363 / 363 | 1.70 | 52 | 22 | 15 | 16 | 123 | 89.3 % | 99.7 / 99.5 / 99.4 |
| landscape (234 x 109) | diag | 364 / 364 | 3.33 | 216 | 2 | 202 | 19 | 134 | 93.3 % | 72.9 / 99.7 / 99.4 |
| | mean | 349 / 349 | 3.19 | 216 | 2 | 202 | 19 | 134 | 93.8 % | 80.4 / 99.7 / 99.4 |
| | dir | 186 / 398 | 1.70 | 139 | 2 | 124 | 22 | 133 | 91.5 % | 99.2 / 99.7 / 63.5 |
| native aspect (about 107 x 149) | diag | 258 / 258 | 1.73 | 54 | 17 | 21 | 15 | 122 | 89.7 % | 99.7 / 99.5 / 97.8 |
| | mean | 260 / 260 | 1.74 | 55 | 17 | 21 | 16 | 121 | 89.6 % | 99.7 / 99.5 / 99.1 |

- **The unit changes little at the default height and nothing at 27 %.** Mean size grows more
  slowly than the diagonal as the keyboard gets taller (ratio 1.42 at 20 %, 1.60 at 60 %), so
  on tall keyboards the mean-size window is smaller in px: fewer word errors (SwiftKey-style 51
  against 62 at 45 %, 77 against 134 at 60 %; first letters 129 against 137, 158 against 185)
  and more of the short synthetic flicks survive the minimum (65 % against 56 % at 45 %).
- **The minimum outgrows a physical flick on tall keyboards under either unit.** At 45 % height
  Min 28 % is 81 px = 31 dp and 44.1 % of the 23-42 dp flicks type the plain letter; at 60 %
  it is 104 px = 40 dp and 88.5 % do. This rests on the assumption that a flick's length is
  physical, which no recording confirms.
- **Phone width does nothing by construction** (720 and 1440 px rows): every percent-of-key
  threshold scales with the trace. The 720 px row differs only where the synthetic flicks, fixed
  in dp, meet a Max of 92 dp (long band 82 % kept).
- **Landscape moves the problem to "by"**: two rows up is 218 px against a 364 px boundary, and
  202 of 828 type `:` at the default.
- `dir` is worse than both on real words at the same north cutoff (91 against 52): it widens
  the window toward the diagonals. It is not pursued.

### B.6 Tuned on one half of the devices, reported on the other

For each metric the Max value was chosen on the TUNE canvases (53,675 words, 248 canvases) to
minimise SwiftKey-style word errors (subkey + first letter + hold), among values that keep the
synthetic north flicks of the stated bands within 2 points of the shipped setting. Held-out =
the other 248 canvases (45,020 words). "see" and "by" are over all rows.

| Replay | If real flicks are | Metric | Chosen Max | px north | Tune errors | Held-out errors | "see" /43 | "by" /828 | SYN north kept, s / m / l |
|---|---|---|---|---|---|---|---|---|---|
| reference | shipped | diag | 141 | 272 | 101 | 136 (0.302 %) | 22 | 15 | 99.7 / 99.5 / 99.4 |
| reference | <= 42 dp | diag | 60 | 116 | 77 | 119 (0.264 %) | 0 | 0 | 99.7 / 11.3 / 0 |
| | | mean | 90 | 121 | 77 | 120 | 0 | 0 | 99.7 / 18.5 / 0 |
| reference | <= 65 dp | diag | 90 | 174 | 78 | 122 (0.271 %) | 2 | 1 | 99.7 / 99.5 / 4.6 |
| | | mean | 130 | 174 | 79 | 122 | 3 | 1 | 99.7 / 99.5 / 5.1 |
| reference | <= 99 dp | diag | 135 | 261 | 95 | 135 (0.300 %) | 21 | 9 | 99.7 / 99.5 / 99.4 |
| | | mean | 200 | 268 | 98 | 136 | 22 | 12 | 99.7 / 99.5 / 99.4 |
| native | shipped | diag | 141 | 258 | 99 | 143 (0.318 %) | 17 | 21 | 99.7 / 99.5 / 97.8 |
| native | <= 65 dp | diag | 95 | 174 | 79 | 126 (0.280 %) | 3 | 1 | 99.7 / 99.5 / 5.1 |
| | | mean | 140 | 179 | 79 | 126 | 3 | 1 | 99.7 / 99.5 / 11.7 |
| native | <= 99 dp | diag | 140 | 257 | 97 | 142 (0.315 %) | 17 | 18 | 99.7 / 99.5 / 96.3 |

(`dir` rows and the native <= 42 dp rows are in R7.) The held-out numbers move with the tuned
ones, so the word side is not overfit. The chosen Max is set entirely by the flick-length
assumption: 60 %, 90 % or 135 % of the diagonal for flicks of up to 42, 65 or 99 dp. The two
metrics tie within three words everywhere. **The real data cannot choose between those rows;
only the length of real flicks can.**

### B.7 Layout, and the named cases

Real words on the reference geometry (R5):

| Min / Max | Layout | Word | Subkey | First letter | Hold | Most frequent subkey outcomes |
|---|---|---|---|---|---|---|
| 28 / 141 | default | 98,492 | 16 | 122 | 65 | it `8` 3, the `%` 3, in `*` 2, the `5` 2 |
| | SwiftKey-style | 98,458 | 52 | 120 | 65 | see `#` 22, by `:` 14, it `8` 3, the `5` 3 |
| | julow | 97,576 | 943 | 111 | 65 | as `as ` 834, see `so ` 16, by `by ` 14, it `it ` 10 |
| 10 / 50 | all three | 98,451-98,499 | 2 / 2 / 73 | 129 / 129 / 106 | 65 | julow: as `as ` 58 |
| 60 / 200 | default | 98,342 | 26 | 262 | 65 | on `[` 4, the `%` 3, in `*` 3 |
| | SwiftKey-style | 97,784 | 585 | 261 | 65 | by `:` 523, see `#` 23, by `'` 12, no `;` 8 |
| | julow | 95,452 | 2,918 | 260 | 65 | as 712, it 708, by 523, to 266, on `(` 188, in `I'd ` 72 |

Real return-trip words (first letter = last letter, three letters or more): 3,411 of 3,413 are
words at every setting. Synthetic return trips ("pop", "did", "mom", "dad", "eye", "wow"):
540 of 540 at every setting.

Synthetic two-letter words, subkey outcomes of 300 (R4; the uniform start and end points make
these harsher than real traces, e.g. synthetic "we" tilts into `2` 42 times of 300 on the
default layout where the 46 real ones never do):

| Min / Max | Layout | see | by | hi | no | aw |
|---|---|---|---|---|---|---|
| 28 / 141 | default | 0 | 0 | 0 | 0 | 0 |
| | SwiftKey-style | 172 | 38 | 0 | 0 | 187 |
| | julow | 98 | 38 | 276 | 1 | 113 |
| 28 / 100 | SwiftKey-style | 96 | 0 | 0 | 0 | 116 |
| 28 / 70 | SwiftKey-style | 12 | 0 | 0 | 0 | 38 |
| 28 / 200 | SwiftKey-style | 172 | 281 | 0 | 25 | 187 |
| | julow | 98 | 281 | 300 | 227 | 113 |

"hi" and "no" are safe on the SwiftKey-style layout because h to i and n to o point north-east,
where its second and third rows have nothing; julow has `=` north-east of h and `:` north-east
of n. "aw" behaves like "see" (the same vector).

### B.8 Candidate recognition signals

Each rule is applied at step 14 only: a straight word candidate about to take the subkey of its
release sector becomes a word when the rule fires. Reference geometry; real word counts and
synthetic flick percentages (R8).

| Rule | Max | SwiftKey: subkey | "see" /43 | "by" /828 | Default: subkey | julow: subkey | SYN SwiftKey north kept, s / m / l | SYN default corners kept |
|---|---|---|---|---|---|---|---|---|
| none (shipped) | 141 | 52 | 22 | 15 | 16 | 943 | 99.7 / 99.5 / 99.4 | 99.6 / 99.4 / 99.4 |
| C: release more than 11.25 degrees off the sector axis | 141 | 23 | 3 | 8 | 12 | 752 | 95.9 / 89.2 / 88.8 | 93.8 / 89.0 / 88.4 |
| C at 8 degrees | 141 | 18 | 0 | 6 | 12 | 626 | 91.9 / 79.5 / 78.8 | 87.8 / 77.1 / 76.0 |
| C at 15 degrees | 141 | 31 | 7 | 11 | 13 | 838 | 99.0 / 96.2 / 95.9 | 97.4 / 95.4 / 95.2 |
| B: release in the middle 60 % box of another letter | 141 | 27 | 6 | 9 | 12 | 406 | 93.1 / 75.4 / 80.4 | 93.0 / 90.0 / 89.8 |
| B and C | 141 | 31 | 8 | 11 | 14 | 835 | 99.2 / 95.8 / 95.0 | 97.7 / 97.4 / 97.9 |
| containment, 50 % (the disabled rule) | 141 | 19 | 6 | 1 | 9 | 282 | 92.2 / 75.9 / 53.3 | 90.9 / 63.2 / 37.2 |
| slow lift, under 300 px/s in the last 40 ms | 141 | 40 | 11 | 14 | 15 | 686 | not measurable (see below) | |
| none | 200 | 588 | 23 | 538 | 28 | 3,056 | 99.7 / 99.5 / 99.4 | 99.6 / 99.4 / 99.4 |
| C | 200 | 316 | 3 | 297 | 19 | 2,132 | 95.9 / 89.2 / 88.8 | 93.8 / 89.0 / 88.4 |
| containment, 50 % | 200 | 23 | 7 | 1 | 12 | 288 | 92.2 / 75.9 / 53.3 | 90.9 / 63.2 / 37.2 |
| none | 100 | 15 | 4 | 1 | 8 | 715 | 99.7 / 99.5 / 27.3 | 99.6 / 99.4 / 27.0 |
| C | 100 | 11 | 1 | 1 | 6 | 582 | 95.9 / 89.2 / 24.1 | 93.8 / 89.0 / 23.8 |

What the gestures at the decision point look like (R9; North sector, shipped settings):

| Group | n | Chord, px, p10 / p50 / p90 | In key heights | Degrees off north | Duration ms | Lift speed px/s |
|---|---|---|---|---|---|---|
| REAL word candidates typing a north subkey (see 22, by 15, se, de, dee) | 40 | 174 / 224 / 267 | 1.09 / 1.40 / 1.67 | 5.5 / 15.7 / 21.7 | 125 / 250 / 538 | 6 / 581 / 3,021 |
| SYNTHETIC north flicks, short | 780 | 64 / 84 / 105 | 0.40 / 0.52 / 0.66 | 1.2 / 6.0 / 13.5 | 71 / 119 / 167 | by construction |
| SYNTHETIC, medium | 780 | 115 / 138 / 164 | 0.72 / 0.87 / 1.02 | same | same | |
| SYNTHETIC, long | 780 | 178 / 212 / 251 | 1.11 / 1.33 / 1.57 | same | same | |

- **Length.** 37 of the 40 real errors are longer than one key height; the 10th percentile is
  1.09 key heights (174 px, 66 dp). A north flick would have to be longer than the key it
  starts on is tall to be confused with them. Whether real flicks are is the open fact.
- **Angle (rule C).** The real words lie 5.5 to 21.7 degrees off north, median 15.7 (the row
  stagger: s to e is 18.6 degrees). Rule C rescues 19 of 22 "see" and 7 of 15 "by". Its cost is
  exactly the share of flicks aimed more than 11.25 degrees off axis, which the generator SETS
  through its 8 degree noise (16 % of a normal distribution). With 4 degrees it would be 0.5 %.
  The cost column is an assumption, not a measurement.
- **Containment** is the best word-side rule (19 left of 52, "by" 1 of 15; it is the only rule
  that also holds at Max 200) and the worst flick-side one, as section 12 of the audit found:
  it acts as a length cap at about 0.6 key heights from a centre start.
- **Lift speed and duration do not separate on the word side alone.** Half of the real errors
  lift faster than 581 px/s, and a 300 px/s rule rescues 11 of 22 "see" and 1 of 15 "by". The
  synthetic flicks move at constant speed, so their side of this rule says nothing.
- Rule B fails on its own terms (north flicks from the lower rows end in the middle of the key
  above: 75 % of medium ones kept).

## C. Figures

All under [`assets/2026-12-12-f2/`](assets/2026-12-12-f2/), generated by
`python3 scripts/swipe_settings_sweep.py f2svg` from the benchmark output. Paths marked
"captured" are corpus traces on the reference key grid; paths marked "illustrative" are drawn.

| Figure | Shows |
|---|---|
| [`f2-key-see-swiftkey.svg`](assets/2026-12-12-f2/f2-key-see-swiftkey.svg) | The key `s`, its neighbours' hitboxes and all 43 captured "see" swipes: 22 typed `#` (red), 21 were words (green). Panel B moves every touch-down to one point and draws the exact Min and Max rings, the eight sector boundaries, the accepted north-subkey region, and three illustrative north flicks. |
| [`f2-key-by-swiftkey.svg`](assets/2026-12-12-f2/f2-key-by-swiftkey.svg) | The same for `b` and the first 60 captured "by" swipes. |
| [`f2-metric-sliders.svg`](assets/2026-12-12-f2/f2-metric-sliders.svg) | Diagonal against mean key size, side by side, at the bottom (10 / 50), default (28 / 141) and top (60 / 200) of the sliders: rings on the key grid, px and key-width and key-height multiples, and the shortest captured word swipe still accepted as a word under each. |
| [`f2-metric-by-height.svg`](assets/2026-12-12-f2/f2-metric-by-height.svg) | One setting at keyboard heights 20, 27, 35, 45, 60 %: where the short/long boundary falls under diagonal, mean size and directional extent. |
| [`f2-max-curves.svg`](assets/2026-12-12-f2/f2-max-curves.svg) | Error rate against Max Distance: real "see" / "by" / "no" typing a subkey (top), synthetic north flicks kept by length band (bottom); slider minimum, default and maximum marked. |
| [`f2-min-curves.svg`](assets/2026-12-12-f2/f2-min-curves.svg) | Error rate against Min Distance: synthetic taps and holds typing a subkey, short flicks typing the plain letter; slider and import bounds marked. |
| [`f2-joint-heatmap.svg`](assets/2026-12-12-f2/f2-joint-heatmap.svg) | Min x Max jointly: real word -> subkey counts and synthetic medium flicks kept. |
| [`f2-separation.svg`](assets/2026-12-12-f2/f2-separation.svg) | The decision point: release distance against degrees off north for the 40 real word errors and the synthetic flicks, with Min, Max, the s-to-e distance and rule C's 11.25 degrees. |

Shortest captured word accepted as a word (SwiftKey-style; farthest reach from its touch-down
point): an "as" of 72 px at 10 / 50 and at 28 / 141 (empty East sector); at 60 / 200 the 72 px
"as" is under the minimum and types `a`, and the shortest accepted is a 104 px return-trip
trace. Under mean size with the same slider numbers: "as" 72 px at 10 / 50 and 28 / 141, 81 px
at 60 / 200.

## D. Recommendation

### D.1 What the evidence does and does not establish

Established on real word swipes:

1. F2 is a function of Max Distance and of nothing else that is shipped. Errors start where
   the boundary passes the distance to the row above (75-80 % of the diagonal) and the slider's
   upper third (141-200 %) multiplies them by eleven on the SwiftKey-style layout and by 1.75 on
   the default layout.
2. Min Distance above 35 % turns real two-letter words into first letters (122 -> 265 at the
   slider's top, 1,370 at the import maximum).
3. Diagonal against mean size is not the question at the default keyboard height. On tall
   keyboards mean size gives a smaller window and fewer word errors.
4. The real word errors are long (over one key height) and off axis (median 15.7 degrees).

Not established, because no deliberate flick, tap or hold has been recorded:

5. How long real flicks are. Every choice of Max between 60 % and 135 % is "right" for some
   assumed flick length (B.6).
6. How well real flicks are aimed, which is the whole cost of rule C.
7. Whether a flick's length follows the key size or the finger, which is the whole case for or
   against a unit change and for the minimum on tall keyboards.
8. How far real taps and holds drift, which is the case for the bottom of the Min slider.

### D.2 Answers

**Narrow the sliders?** Yes at the ends the real data condemns; the other ends wait.

| Slider end | Today | Effective on the reference key | Evidence | Proposal |
|---|---|---|---|---|
| Max top | 200 % | 386 px = 147 dp = 2.41 key heights | REAL: SwiftKey-style word errors 52 -> 588, "by" 65 % wrong; default 16 -> 28; words latched mid-move 89 % -> 75 %. SYNTHETIC: nothing up to 99 dp needs more than 135 %. | **141 %** (the default becomes the top). Impractical above: 170 % already loses 148 of 828 "by". |
| Max bottom | 50 % | 96 px = 37 dp = 0.60 key heights | REAL: best for words (2 subkeys). SYNTHETIC: 24 % of 23-42 dp flicks and every longer one are lost. | Keep until flicks are recorded. Practical only if real flicks are under 37 dp. |
| Min top | 60 % (import 95 %) | 116 px = 44 dp = 1.07 key widths (183 px) | REAL: first letters 122 -> 265 (-> 1,370). SYNTHETIC: no 23-42 dp flick survives 60 %. | **40 %** (first letters 133; SYNTHETIC short flicks 62 % kept). Import clamps instead of accepting 95. |
| Min bottom | 10 % | 19 px = 7.4 dp, under Android's 8 dp touch slop; 6.5 dp on a 720 px phone | SYNTHETIC only: 11-19 % of 4-10 dp rolling taps type a subkey at 10 %, none at 15 %; 10-20 dp slides still do at 15 % (25-39 %) and stop at 30 %. | **15 %** on the touch-slop argument alone; anything higher needs tap recordings. |

Every position the narrowed sliders would still offer, at its corners (R12, reference key):

| Min / Max | Window | REAL SwiftKey: subkey ("see", "by") | REAL default: subkey / first letter | SYN north flicks kept, s / m / l | SYN sliding tap / drifting hold -> subkey (SwiftKey) |
|---|---|---|---|---|---|
| 15 / 50 | 29-96 px, 11-37 dp | 2 (0, 0) | 2 / 129 | 76.2 / 0 / 0 | 24.9 / 13.1 |
| 15 / 90 | 29-174 px, 11-66 dp | 11 (2, 1) | 7 / 125 | 99.7 / 99.5 / 4.6 | 24.9 / 13.1 |
| 15 / 141 | 29-272 px, 11-104 dp | 52 (22, 15) | 17 / 121 | 99.7 / 99.5 / 99.4 | 24.9 / 13.1 |
| 28 / 50 | 54-96 px, 21-37 dp | 2 (0, 0) | 1 / 130 | 76.2 / 0 / 0 | 0 / 0 |
| 28 / 90 | 54-174 px, 21-66 dp | 11 (2, 1) | 6 / 126 | 99.7 / 99.5 / 4.6 | 0 / 0 |
| 28 / 141 (default) | 54-272 px, 21-104 dp | 52 (22, 15) | 16 / 122 | 99.7 / 99.5 / 99.4 | 0 / 0 |
| 40 / 50 | 77-96 px, 29-37 dp | 2 (0, 0) | 1 / 141 | 38.1 / 0 / 0 | 0 / 0 |
| 40 / 90 | 77-174 px, 29-66 dp | 11 (2, 1) | 6 / 137 | 61.7 / 99.5 / 4.6 | 0 / 0 |
| 40 / 141 | 77-272 px, 29-104 dp | 52 (22, 15) | 16 / 133 | 61.7 / 99.5 / 99.4 | 0 / 0 |

Impractical positions that remain: 40 / 50 is a 19 px (7 dp) window that keeps 38 % of short
synthetic flicks and no longer one. Hence the next answer.

**Enforce a min/max relationship?** Min <= Max is enforced already (read, slider, calibration
screen). It is not enough: with the two equal no short swipe can match (60 / 50: every
synthetic flick lost, B.4), and a narrow window is nearly the same (60 / 70: 0 / 34 / 0 % kept).
Proposal: Max >= Min + 30 points (58 px = 22 dp on the reference key), applied where
`consistentShortGestureMin` is applied, pulling Min down. With the narrowed ranges only the
Min 21-40 / Max 50-69 corner is affected. The 30 is a judgement from synthetic flick bands.

**Change units?** Not now. Mean size is the better-behaved unit on tall keyboards (B.5), but
the gain is 11 to 57 word errors in 98,695 at 45-60 % height, it rests on traces stretched to
those heights, and the larger effect on tall keyboards (the minimum outgrowing the flick) is
the same under both units. A unit that does not grow with the key at all (dp, or percent of the
key WIDTH) is the alternative the recordings at two heights would decide; it was not run here.
If the unit does change later, 200 % of mean size is today's 141 % of the diagonal on the
default key, so the Max slider could keep its numbers with the proposed top.

**Add a recognition signal?** Not yet. The only candidates with a real effect on the word side
are rule C (release angle) and containment; containment's flick cost is known to be high, and
rule C's is an assumption about aim (B.8). Rule C at 11.25 or 15 degrees is the one to test on
recorded flicks: the recording needs only the angle the debug build already logs.

**A lower Max default (90 %) instead of a signal?** It is the strongest single lever: 20 of 22
"see" and 14 of 15 "by" become words, the default layout's subkey errors go from 16 to 6, and
97.8-98.6 % of words latch mid-move. The cost is every flick longer than 174 px = 66 dp
(1.09 key heights): 59 % of those are decoded as words and 36 % type the plain letter. It is
the right default if real flicks are shorter than a key is tall, and a regression if they are
not. This is the question the recording answers first.

### D.3 Existing settings and imported backups

> **Decided 2026-12-13 (maintainer):** Max Distance is capped AND defaulted at **140 %** (not 141),
> stored and imported values above it become 140; diagonal units, north-subkey placement and Min
> Distance behaviour are unchanged (the Min range and the Max >= Min + 30 rule below were NOT
> adopted); containment stays off. Implemented as `CONFIG_VERSION` 8, the read clamp, and the
> import's `LEGACY_WIDER_INT_RANGES` conversion. Lowering the default further or a release-angle
> rule waits for the human recordings (D.4).

As built: `short_gesture_max_distance` is clamped to 50-200 when read and a backup value outside
50-200 is SKIPPED ("out of range"), not clamped; `short_gesture_min_distance` is read and
imported over 10-95 (the `ImportEnvelope`, wider than the 10-60 slider on purpose so old
backups restore) and then held at or below Max. Nothing rewrites the stored value.

For the narrowed ranges (Max 50-141, Min 15-40, Max >= Min + 30):

| Case | Proposed behaviour | Why |
|---|---|---|
| Stored Max 142-200 | One migration (`CONFIG_VERSION` 8, like v7's `swipe_min_distance`): write 141. Read clamp 50-141 as the second line. | A value the slider cannot show must not stay in effect; the user sees 141 and can find the setting. Behaviour change for that user: flicks of 104-147 dp stop being subkeys. |
| Stored Min 41-95 | Same migration: write 40. | As above; first letters fall for that user. |
| Stored Min 10-14 | Same migration: write 15. | |
| Stored pair closer than 30 points | Min is lowered to Max - 30, at read and in the migration. | Min is the cheaper one to move: it has no effect on words below 35 %. |
| Backup with Max 142-200, Min 10-14 or 41-95 | Import ACCEPTS the old envelope and converts to the nearest end, reported in the import preview as "141 (was 200)", as the `swipe_min_distance` conversion is. | Skipping would keep the device's current value and silently drop the user's intent; the old values were valid when exported. |
| Backup values outside the old envelopes | Skipped, as today. | Never valid. |
| Calibration screen | Uses the same ranges and the same relationship (it reads `SettingsRanges`). | One definition. |
| Tests | `SettingsRangeDriftTest`, `GestureSettingsImportRangesTest`, a migration test on the v7 pattern. | |

None of this is implemented.

### D.4 Recording protocol (the missing evidence)

> **Superseded for capture (2026-12-13):** the Swipe Debug Log's Activity dropdown now runs this
> protocol in the app ("Short/long swipe collisions"): blocks N, NE, W, T, H with a recorded seed,
> prompts built from the running layout's own subkeys, every press traced with its raw points, key
> geometry, thresholds and classification, and a JSON export or copy at the end. No verbose build,
> adb or logcat is needed, and steps 1 (Min 10 / Max 200 for the window) and 2 below no longer
> apply: the raw path is kept whatever the classification. Spec and schemas:
> `docs/specs/swipe-playground.md` § Recorded sessions. Steps 3-6 (blocks, devices and heights,
> reduction, decisions) stand.

Purpose: the length and aim of deliberate flicks, and the drift of taps and holds. No new build
is needed: a local release build already logs every short gesture in verbose mode
(`SHORT_SWIPE: key= dx= dy= dist= angle= dir=`, `SHORT_SWIPE_SHAPE: bend= overshoot= inside=`,
`SHORT_SWIPE_RESULT`, `Gesture classified ... time=`; `Pointers.kt:631-636`, `728-734`,
`764-769`, `828-832`). Read, not run on a phone.

1. **Setup.** A locally built release APK (`./build-on-termux.sh release --no-install`, verbose
   logging on; such a build logs typed text, so record only in a scratch field and never ship
   it). SwiftKey-style layout. **Min Distance 10, Max Distance 200** for the session, so that
   every flick of 7 to 147 dp is inside the logged window whatever its length; restore the
   user's values afterwards. Subkey popover on hold left on.
2. **Capture.** `adb -s <phone> logcat -v threadtime -s Pointers > flicks-<phone>-<height>-<block>.log`
   from the host, started before each block.
3. **Blocks** (one file each, so the block is the label; the logged `key=` and `dir=` check it):

   | Block | Prompt | Count |
   |---|---|---|
   | N | the north subkey of 12 letters, 4 per row: `2 5 8 0`, `@ & + (`, `_ " : /`, five times each in shuffled order | 60 |
   | NE | the top row's north-east symbols `% | ] {`, and on the default layout the corners of `t l m`, five times each | 35 |
   | W | the words see, by, aw, hi, no, we, as, it swiped at normal speed, eight times each, shuffled | 64 |
   | T | 40 single-letter taps typed as part of a sentence | 40 |
   | H | 10 holds that open the popover | 10 |

   About 210 gestures, ten minutes. Each prompt is one gesture; a wrong result is not retried
   (the error is data).
4. **Devices and heights.** Pixel 8 Pro, one Saga, the Seeker, each at 27 % and 45 % keyboard
   height in portrait (the two heights answer the unit question), plus one landscape run.
   Two people at least; one person's flicks do not make a range.
5. **Reduction.** Per block N and NE: the distribution of `dist` in dp and in key heights, and
   of the angle off the sector axis; the share that registered a second key (`wordCandidate=`).
   Per W: `dist`, angle, `inside`. Per T and H: `dist` of every press that reached the log.
6. **Decisions it supports.**
   - 99th percentile of north-flick length under 1.0 key height (160 px, 61 dp) at 27 % ->
     lower the Max default toward 90 % (D.2).
   - 95 % of flicks within 11.25 (or 15) degrees of their axis -> rule C costs under 5 % and is
     worth building.
   - Flick length in dp the same at 27 % and 45 % -> the thresholds should not grow with the
     key height; choose a width-based or dp unit.
   - Tap and hold drift: the floor of Min.
   - The same files give the containment share for real flicks, the question the audit left.

### D.5 The smallest product decision the evidence supports

Keep F2's containment rule off and the defaults as they are, and stop offering Max Distance
above its 141 % default (clamping stored and imported values to it): that is the one change
whose benefit is measured on real swipes (SwiftKey-style word errors 588 -> 52, "by" 538 -> 15 of
828) and whose cost falls only on flicks longer than 104 dp, which no data shows anyone makes.
Everything that would actually fix "see" (a Max default near 90 %, or the release-angle rule)
waits for about ten minutes of recorded flicks per phone.

## E. Reproducing

```bash
# real code, first 15,000 rows (about 2 minutes once compiled; queues on gradle-guard's lock)
GRADLE_GUARD_XMX=1536m GRADLE_GUARD_METASPACE=384m scripts/gradle-guard.sh runMockTests \
  -PtestClass=ShortWordSubkeyRouteTest
python3 scripts/swipe_settings_sweep.py kotlin       # model at the current tree against it

python3 scripts/swipe_settings_sweep.py selfcheck    # route_fast == route, 638,976 comparisons
python3 scripts/swipe_settings_sweep.py f2 all       # every geometry and 'native': build/f2/*.json
#   one geometry: ... f2 '1080x2340 27%'   (3 to 5 minutes each on this box; nine in all)
python3 scripts/swipe_settings_sweep.py f2report > docs/plans/assets/2026-12-12-f2/f2-benchmark-tables.md
python3 scripts/swipe_settings_sweep.py f2svg        # the eight figures
```

The corpus is local only (`~/.cache/cleverkeys-test/futo_train100k.jsonl.gz`); `build/f2` is not
committed. The older modes of both scripts (`0`, `hold`, `options`, `containment`, and the
route model's own tables) keep their pre-fix defaults and print what the audits recorded.

## F. Not measured, and why

- **Real deliberate flicks, taps and holds**: none recorded. Every flick, tap and hold number
  is synthetic; the flick lengths, the 8 degree aim noise and the drift ranges are assumptions.
- **Real "hi" and "aw"**: 1 and 0 traces in the corpus; synthetic only. "see" has 43.
- **Per-writer splits**: the corpus has no writer or device id. The split is by recording
  canvas size.
- **Keyboard heights, phone widths and landscape on real hands**: the traces were recorded on
  one keyboard and are stretched to each grid. Only the "native" row avoids that, and it spans
  key aspect ratios of 1.10 to 1.79 only.
- **The real code beyond 15,000 rows and beyond the default settings**: the per-setting numbers
  are the model's. The model equals the real code on every letter-start row of that run.
- **Starts on Shift or Backspace** (201 rows) and Backspace flicks under the new metrics: the
  fast path routes letter starts only. The audit's section 12 has the Backspace containment
  numbers.
- **A width-based or dp-based unit**: reasoned about, not run.
- **Key gaps, the SwiftKey-style look's margins, a number row, a narrowed keyboard**: the model
  uses full cells of a three-row letter grid.
- **The long-press timer** is modelled as "within 8 dp for 600 ms"; the popover's own selection
  and the 200-1000 ms slider were not swept here (the audit's section 7 has the timer sweep).
- **Second fingers, the continuous-swipe session, TalkBack**: not modelled.
- **Anything on a phone**: by instruction. The recording protocol's log lines were read from
  the source, not captured.
- **The migration in D.3**: designed from the existing v7 pattern, not implemented or tested.
