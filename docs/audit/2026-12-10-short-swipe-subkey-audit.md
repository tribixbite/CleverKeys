# Short word swipes that end as a subkey: audit (2026-12-10)

Report: swiping "the" often types `%`, and swiping "pool" types the south-west subkey of `p`.
Audited at `5faf26e4d` (branch `agent/audit-shortswipe`, from `origin/develop`). No production
code was changed. The gesture code is identical in the Pixel build the device runs used
(`630e5d243` is an ancestor, and nothing under `src/main` between the two touches gestures).

**Status (2026-12-10, later): fixes A, B, C and D are implemented** on branch
`agent/fix-shortswipe` (`c6637b402` A, `7adbf4aa1` D, `71ed9defa` C, `52f54c77b` B, and
`3cb29054e`: the shape test also overrides custom mappings); see section 11. Route 1 was confirmed on the Pixel 8 Pro the same day (section 5's script typed `%`).
The sections below describe the code as audited. The follow-up robustness audit
(`2026-12-10-swipe-robustness-and-settings-audit.md`) and its fixes (its section 11) changed
the routes around this one: the short-swipe minimum cap (F5), the hold (F7, F9), Max Distance on
non-character keys (F6), the return-trip rescue (F4) and short gestures off (F1). Route 2d
(`swipe_min_distance` in raw px, section 3) is fixed there as F3; the residual straight
two-letter strokes toward an occupied corner (section 11 "Left open") were measured against a
path-containment rule and stay open (its section 12).

## Findings in brief

1. **The 2026-06-10 guard is intact, and it does not do what its name says.** A word candidate
   accepts only the "exact-direction" subkey, but an exact direction is a whole 45° sector and
   the eight sectors cover the full circle. A "the" whose release is more than 22.5° above due
   West of the touch-down is in the North-West sector and types `%`, whatever the path did in
   between (route 1). Run on the real code: red.
2. **"the" is decided by the short-swipe branch most of the time, not by the word latch.** The
   short/long boundary is 141 % of the key diagonal, which is 272 px, or 2.5 key widths, on a
   1080 px phone. 63 % of 9,025 real "the" traces never cross it. For those, the word depends
   on West of `t` being empty.
3. **On real finger paths route 1 is uncommon at default settings: 61 of 9,025 "the" traces
   (0.7 %) type a subkey**, 167 of 98,896 word swipes overall. It grows with keyboard height
   (1.8 % of "the" at 35 %, 4.2 % at 45 %) and with a writer who lifts high on `e`. This rate
   alone does not explain "often".
4. **A swipe that loses word candidacy types `%` for a quarter of real "the" paths** (2,289 of
   9,025; another 73 % type the single letter `t`). Candidacy is lost when a second finger is
   on the keyboard at the start of the swipe or taps during it (route 2a/2b), and when touch
   samples arrive less than 7 ms apart (route 2c). Run on the real code: all three red. This is
   the only route found that turns "the" into `%` often, and it is the first thing to confirm
   on the maintainer's phone (section 5).
5. **"pool" cannot type a south-west subkey on the default layout**: `p` has only `0`
   (north-east) and `|` (south-east), and the `f12_placeholder` the default extra keys put
   south-west of `p` resolves to nothing without Fn (run: 2,401 of 2,401 start/release
   combinations give the word). On any layout or custom mapping with a visible south-west
   subkey on `p` the same gesture types it for 37 % of those combinations, because p to l is
   18.6° off South and the South-West sector starts at 22.5° (run: red). The maintainer's
   layout or mappings on `p` need to be read off the phone.
6. **Proposed fix for route 1**: before a word candidate takes a subkey, test the shape of its
   path. A path that bends away from the down-to-release line by 30 % of that line's length, or
   that travels 60 % of it beyond the release point, is a word. On the 98,896 real swipes this
   removes 151 of the 158 candidate subkey outcomes; on synthetic flicks it costs nothing
   until the flick hooks back by a third of its length. Routes 2a to 2c need their own fixes
   (section 6).

## 0. What was run and what was read

| Tier | Meaning |
|---|---|
| **Run (real code)** | `ShortWordSubkeyRouteRepro` drives the real `Pointers.onTouchDown/Move/Up`, `ImprovedSwipeGestureRecognizer`, `GestureClassifier`, `KeyModifier.modify` and `KeyboardGeometry.keyAt` on the JVM. `Keyboard2View` and the layout are modelled (see the class KDoc). |
| **Run (model)** | `scripts/short_swipe_route_model.py`, a Python transcription of the same routing, used for the 100,000-trace tables and for rule variants. Its per-trace outcomes match the real code on the first 15,000 corpus rows (section 4). |
| **Read** | Derived from the source only. Marked "read, not run". |

Not run: anything on a phone (the parent session owns the devices), `LayoutModifier` (the
effective default layout is derived by reading it), and any real recording of deliberate
corner flicks (none exists; the flick numbers are synthetic).

## 1. Geometry and layout

Key size (`Theme.kt:629-632`, `Keyboard2View.kt:598`): width = screen width / 10, row height =
screen height x 27 % / 3.95.

| Phone | Key (px) | Diagonal | Short minimum (28 %) | Short/long boundary (141 %) |
|---|---|---|---|---|
| 1080 x 2340 (the maintainer's, and this audit's model) | 108 x 160 | 193 | 54 | 272 |
| Pixel 8 Pro as measured, 1008 x 2244 | 99 x 154 | 183 | 51 | 258 |
| 1440 x 3120 | 144 x 213 | 257 | 72 | 363 |

The minimum is `min(28 % of the diagonal, swipe_dist_px x 0.8)` (`ConfigSnapshot.kt:167`); on a
letter key the percentage wins.

Centre-to-centre vectors on the 108 x 160 px grid:

| Gesture | Farthest point from the start | Release vector | Sector | Subkey there (default) |
|---|---|---|---|---|
| the (t, h, e) | t to h: 228 px | (-216, 0) | W | none |
| pool (p, o, l) | p to l: 169 px | (-54, +160), 18.6° off South | S | none |
| were (w, e, r, e) | w to r: 216 px | (+108, 0) | E | none |
| they (t, h, e, y) | t to h: 228 px | (+108, 0) | E | none |

None of the four reaches the 272 px boundary, so none can latch as a word mid-move.

Default subkeys (`src/main/layouts/latn_qwerty_us.xml:41-73`; extra keys by reading
`ExtraKeysPreference.kt:214-220, 521-537` and `KeyboardData.kt:99-176`):

| Key | nw | ne | sw | se |
|---|---|---|---|---|
| t | `%` | `5` | | |
| h | | | | |
| e | `#` | `3` | | (`€`, off by default) |
| p | | `0` | `f12_placeholder` (inert without Fn) | `\|` |
| o | `-` | `9` | `f11_placeholder` (inert without Fn) | `_` |
| l | `(` | `)` | `/` | `\` |

No letter key has a subkey on n, s, e or w. The Pixel run lists the same visible subkeys.

## 2. As-built decision tree

All references are `src/main/kotlin/tribixbite/cleverkeys/Pointers.kt` unless a file is named.

**Touch-down** (`onTouchDown`, 962):
- The recognizer is started only when no other pointer is active (987-996). A second finger
  gets no path.
- A letter's key-down is deferred only when it is the single active pointer (1016-1028).

**Every move** (`onTouchMove`, 1269):
1. `hasLeftStartingKey` becomes true once the distance from the touch-down point exceeds
   141 % of the key diagonal (1322-1334). It never goes back to false.
2. Eager subkey: past `swipe_dist_px`, a Slider subkey in the direction (+/-1 bin) starts
   sliding; an Event subkey fires unless the gesture may be a word swipe (1346-1386). Letter
   keys have no slider, so this does not touch words.
3. The sample goes to the recognizer only while exactly one pointer is active (1399-1419).
   `Keyboard2View.onSwipeMove` (`Keyboard2View.kt:1068`) passes the key under the finger;
   `MotionEvent` history is not read (`Keyboard2View.kt:1703-1706`).
4. Recognizer (`gesture/ImprovedSwipeGestureRecognizer.kt:126-184`): the sample is dropped when
   the wall clock has not advanced, when the gap exceeds 500 ms, or when it moved less than
   1.26 px. Candidacy (`_isSwipeTyping`) is set when the path exceeds `swipe_min_distance`
   (72 px) and two letter keys are registered (176-178). Key registration
   (`gesture/SwipeKeyRegistrar.kt:80-112`) refuses the same key, a sample that came less than
   7 ms after the last one while moving faster than 1000 px/s, a key among the last five
   registered, and a key less than 15 px from the last registration point.
5. **Path A, the latch**: candidacy and `hasLeftStartingKey` and a letter start set
   `FLAG_P_SWIPE_TYPING` (1439-1444). The release then commits the word (411-417).

**Touch-up without the latch** (`onTouchUp`, 392):
6. `GestureClassifier.classify` (`gesture/GestureClassifier.kt:47-61`): SWIPE when
   `hasLeftStartingKey` and (path >= half a key width or time > 150 ms). SWIPE with candidacy
   (`promoteWordCandidacy`) commits the word (604-626); SWIPE without it is demoted to TAP.
7. TAP, the short-swipe branch (660-663): entered when the finger never left (or the key is not
   a character key, or "short swipes only"). `dx, dy` = last MOVE position minus the touch-down
   position (650-651). The UP position is not used.
8. If the displacement is between the minimum and the boundary (670-687):
   - direction = one of 16 bins of 22.5° (689-692), mapped in pairs to the eight subkey slots
     (`DIRECTION_TO_INDEX`, 2915-2919). Each slot owns a 45° sector centred on its axis.
   - a custom mapping in that sector runs first (710-718).
   - **word candidate**: the subkey of that sector, if any, is typed (732-734, 760-762). If the
     sector is empty the word is committed (775-782).
   - **not a candidate**: the sector, then the bin on each side, are searched
     (`resolveNearestShortSwipe`, 1136-1163), a 90° cone in all. A hit is typed; a miss falls
     through.
9. Return-trip rescue (814-824): candidate, longer than 150 ms, displacement under half the
   path: word.
10. Otherwise the starting key is typed (826-831).

Consequences for a word-shaped gesture that stays inside the boundary:

| Candidate | Release sector | Result |
|---|---|---|
| yes | empty | word |
| yes | holds a subkey or custom mapping | **subkey** (route 1) |
| no | subkey within the 90° cone | **subkey** (route 2) |
| no | nothing within the cone | first letter |

## 3. Routes to a subkey

Tests are methods of
`src/test/kotlin/tribixbite/cleverkeys/gesture/ShortWordSubkeyRouteRepro.kt`. "Red" means the
test asserts a word and fails at `5faf26e4d`; the outcome it reports is in the last column.

### Route 1: a word candidate whose release falls in an occupied sector

The guard from `2701647ab` ("word candidates only accept exact-direction subkeys") removed the
+/-1-bin fuzz. Nothing looks at the path. The sector test uses two points only.

| Test | Input (108 x 160 px keys, 120 Hz) | Status | Outcome |
|---|---|---|---|
| `the_centreToCentre_isAWord` | t, h, e centres, 320 ms | green | word |
| `the_releasedHighOnE_isAWord` | down 45 px below t's centre, through h, up 65 px above e's centre: release 27° above West | **red** | `%` |
| `the_releasedHighOnE_fourSparseSamples_isAWord` | the same in four samples 150 ms apart | **red** | `%` |
| `the_overEveryStartAndReleasePoint_isAlwaysAWord` | 7 x 7 start points x 7 x 7 release points over the middle 60 % of t and e | **red** | `%` for 57 of 2,401 |
| `were_releasedHighOnE_isAWord` | w, e, r, back to e, release 27° above East | **red** | `2` |
| `pool_centreToCentre_isAWord` | p, o, l centres | green | word |
| `pool_releasedSlightlyLeftOnL_defaultLayout_isAWord` | release 20 px left of l's centre (24.9° off South) | green | word: the placeholder is inert |
| `pool_overEveryStartAndReleasePoint_defaultLayout_isAlwaysAWord` | the 2,401-point sweep | green | word for all 2,401 |
| `pool_releasedSlightlyLeftOnL_withASouthWestSubkeyOnP_isAWord` | the same gesture, `p` given `sw=")"` as `latn_qwerty_mt.xml` has | **red** | `)` |
| `pool_overEveryStartAndReleasePoint_withASouthWestSubkeyOnP_isAlwaysAWord` | the sweep on that layout | **red** | `)` for 896 of 2,401 |

Sample density does not matter for this route: the 120 Hz and the four-sample versions give the
same result.

The custom-mapping check (710-718) sits in front of the candidate logic, so a user mapping on a
letter's corner takes every word-shaped gesture released in its sector too (read, not run; the
existing `customMapping_beatsWordCandidate` test pins that order on purpose).

### Route 2: the swipe is not a word candidate, so the direction fuzz applies

Without candidacy a release 0° to 22.5° above due West on `t` (bin 12) finds nothing at W and
then North-West in the neighbouring bin: `%`. A release just below West finds nothing and types
`t`. The word is lost either way.

| Cause | Test | Status | Outcome |
|---|---|---|---|
| 2a. Another finger is still down when the swipe starts (a Space or punctuation thumb that has not lifted). The recognizer is never started for the second pointer (987-996), and once the first lifts `addPoint` returns on an empty path (`ImprovedSwipeGestureRecognizer.kt:127`). | `the_startedBeforeTheSpaceThumbLifts_isAWord` (release 12 px above e's centre) | **red** | `%` |
| | `the_startedBeforeTheSpaceThumbLifts_releasedBelowWest_isAWord` (12 px below) | **red** | `t` |
| 2b. A second finger taps another key during the swipe. Its down stops path collection (`activePointers == 1`, 1399-1404); its up runs the TAP path, which resets the shared recognizer (831). | `the_withASecondFingerTappingMidSwipe_isAWord` | **red** | `%` |
| 2c. Samples less than 7 ms apart while the finger moves faster than 1000 px/s: `SwipeKeyRegistrar` gate 2 refuses every key, so fewer than two are registered. | `the_sampledEverySixMilliseconds_isAWord` (6 ms spacing, 2,100 px/s) | **red** | `%` |
| 2d. Path shorter than `swipe_min_distance`, an absolute 72 px that does not scale with the key (0.67 key widths at 1080 px, 0.5 at 1440 px). Affects lazy two-letter hops such as "we". | read, not run | | |

How large route 2 is on real paths (model, 98,896 traces with the path withheld, as 2a/2b do):
"the" types `%` for 2,289 of 9,025 (25.4 %), `^` or `$` for 123 (a start one key off), and `t`
for 6,600. Other words: "were" `2` 172, "they" `5` 82, "there" `%` 56, "we" `2` 30.

2c on a real phone is not established. The recognizer's clock is the wall clock when the event
is handled (`System.currentTimeMillis`, `ImprovedSwipeGestureRecognizer.kt:27`), not the event
time. A 120 Hz stream is 8 or 9 ms apart, so the gate should fire only for single late-then-
early frames; a 144 or 165 Hz stream (6.9 or 6.1 ms) would trip it on most fast samples. The
default `swipe_min_dwell_time` of 7 ms sits exactly between the two.

### Routes checked and closed

- Path A does not fire early: it requires `hasLeftStartingKey` (1439-1441).
- The eager Event subkey no longer fires for a letter start (1369; `PointersEventSubkeyWordSwipeTest`).
- `minDistance = min(percent, swipe_dist_px x 0.8)`: on a letter key the percentage (54 px) is
  below the cap (79 px), so the cap is not involved.
- A candidate whose engine returns nothing does not fall back to a subkey: once `endWordSwipe`
  is called the pointer is removed (777-781). `Keyboard2View.onSwipeEnd` types nothing in that
  case (`Keyboard2View.kt:1086-1102`).
- `git log` since 2026-06 for `Pointers.kt`, the recognizer and the classifier: no commit
  loosened the candidate guard. `9c3fb179f` (letter start), `657484797` (Event subkeys) and
  `c93be97b7` (short swipes only) all narrow the word routes or leave them alone.

## 4. Real traces

Corpus: `~/.cache/cleverkeys-test/futo_train100k.jsonl.gz` (FUTO `swipe-1`, 100,000 swipes,
coordinates normalised over the three letter rows), scaled to 1080 x 480 px. 98,896 are words
of two or more letters.

**Real code, first 15,000 rows** (`realTraces_report`): 14,770 word, 188 first-letter tap,
31 subkey, 11 nothing (start on Shift or Backspace). For "the": 1,336 word, 9 `%`, 1 `^`,
1 `$`.

**Model against the real code on those 15,000 rows**: identical for 14,980. The 20 differences
are 16 rows that start on Shift or Backspace (the model reports "nothing", the real code a
tap), 3 spelling differences of the same Esc key, and 1 row from before the placeholder
correction. The model is used below on that basis.

**Model, all 98,896 words, as built:**

| Outcome | Count |
|---|---|
| word by the mid-move latch | 88,163 |
| word by the empty-sector fallback | 10,029 |
| word by the return-trip rescue | 204 |
| word by touch-up classification | 8 |
| first letter typed | 124 |
| **subkey** | **167** (158 candidates, 9 not) |
| start not on a letter | 201 |

Most frequent subkey outcomes: "the" `%` 57, "were" `2` 38, "they" `5` 18, "was" Esc 7 (a start
on `q`), "jim" `=` 5. By word: "were" 7.4 % of 540, "john" 6.7 % of 45, "they" 6.2 % of 337,
"the" 0.7 % of 9,025.

"the", as built: 3,304 latched, 5,641 word by fallback, 61 subkey, 7 return-trip, 2 tap. The
release angle of those that start on `t` and stay inside the boundary has mean 1.9° below West
and standard deviation 9.8°; the North-West sector starts 2.5 standard deviations above the
mean.

Sensitivity of "the" (model):

| Setting | Inside the boundary | Ends as a subkey |
|---|---|---|
| height 27 %, boundary 100 % | 2.8 % | 0.13 % |
| height 27 %, boundary 141 % (default) | 63.3 % | 0.68 % |
| height 27 %, boundary 200 % | 99.2 % | 0.98 % |
| height 35 %, boundary 141 % | 74.7 % | 1.82 % |
| height 45 %, boundary 141 % | 79.3 % | 4.19 % |

`swipe_min_distance` up to 300 px and `short_gesture_min_distance` from 10 to 60 change the
subkey count by one at most. At `swipe_min_distance` 500 it rises to 159 of 9,025.

The taller-keyboard rows assume a writer scales the gesture with the keys.

## 5. Reconciling with the Pixel 8 Pro runs

The Pixel runs produced the word every time, including one "the" reported as ending 27° above
West. On the real code that input types `%`
(`the_releasedHighOnE_fourSparseSamples_isAWord`), so the vector the phone computed was not the
one intended. Three things to check, most likely first:

1. **The sector is measured to the last MOVE, not to the UP.** If the script sent the final
   coordinates only with `UP`, the release vector ended at the previous `MOVE`.
   `the_upPositionHighOnE_butLastMoveLevel_isAWord` shows that case giving the word.
2. **The vector starts at the DOWN point.** From t's centre (454, 1610) with the release 198 px
   to the left, North-West needs the last MOVE at y <= 1528. The top row's upper edge is at
   about 1533, so a path drawn between points inside the keys cannot reach the sector unless
   the DOWN is low on `t`.
3. A debug build logs the vector it used: `SHORT_SWIPE: key=… dx=… dy=… angle=… dir=…` and
   `SHORT_SWIPE_RESULT: dir=… found=… wordCandidate=…` (700-706, 752-758). One line settles it.

A script that reproduces route 1 on that Pixel (99 x 154 px keys): `DOWN 454 1650`,
`MOVE 603 1763`, `MOVE 256 1545`, `UP 256 1545`. Release vector (-198, -105), 27.9° above West,
224 px, inside the 258 px boundary. Expected: `%`.

The other Pixel results agree with the tree: a straight t to West swipe and p to l both release
into empty sectors (W, S) and give "the"/"te" and "pl".

Timing and sample density were the suspects left open by those runs. On the real code, density
does not change route 1, and timing matters only through route 2c (spacing under 7 ms).

**What to look for on the maintainer's phone** (1080 x 2340, the geometry modelled here):
- `wordCandidate=false` in the `SHORT_SWIPE_RESULT` line of a failed "the" means route 2; `true`
  means route 1. Only a build with verbose logging prints it; RC1 from `release.yml` does not.
- Whether the failures come while typing with two thumbs (2a), and the phone's touch spacing (2c).
- The subkeys and custom short-swipe mappings on `t` and `p`, the keyboard height, and
  `short_gesture_max_distance`.

`adb shell input` cannot inject a second pointer, so 2a and 2b have no device check yet.

## 6. Proposed fixes

### Fix A (route 1): test the path's shape before a candidate takes a subkey

A corner flick is a straight stroke. A word is not, unless it is two letters in a line. Measured
on the recognizer's raw path, against the chord from the touch-down point to the release:

- **bend** = largest perpendicular distance of any sample from the chord / chord length
- **overshoot** = farthest travel along the chord beyond the release point, or behind the
  start / chord length

A word candidate with bend >= 0.30 or overshoot >= 0.60 commits the word and never looks up a
subkey. Centre-to-centre values: "the" bend 0.74; "pool" bend 0.60; "were" overshoot 1.0;
"they" bend 1.48, overshoot 2.0.

Where: in the short-swipe branch, after `isWordCandidate` is computed (732) and before the
subkey lookup. Whether it also goes ahead of the custom-mapping check (710-718) is the
maintainer's call: the shape says "word" just as clearly there, but a pinned test says custom
mappings win.

Effect on the 98,896 real swipes (model): subkey outcomes 167 to 16. Of the 158 candidate
cases, 151 become words; "the" goes from 61 to 5. The 7 candidates left are straight strokes
("lo", "li", "loo", "we", "on" from `k`, two "the" cut short); the other 9 never registered a
second key.

Why two measures and not path length / displacement: that ratio also rescues 151 cases at 1.3,
but a flick that hooks back 20 % before the lift already has ratio 1.5 and would be read as a
word. Bend ignores travel along the chord, so a hook costs nothing until it is large.

Effect on deliberate flicks (model, synthetic: every corner subkey of the default layout, start
anywhere in the middle 60 % of the key, aim +/-8°, 60 to 180 ms, 120 Hz, 60 per subkey and row):

| Flick shape | Length | Intended subkey, as built | Intended subkey, with fix A | Read as a word |
|---|---|---|---|---|
| near-straight (bow <= 6 %) | 60-260 px | 99.6-99.9 % | same | 0 % |
| bowed <= 15 % | 60-260 px | 99.6-99.9 % | same | 0 % |
| bow <= 10 %, hooks back 20 % | 110-260 px | 99.4-99.5 % | same | 0 % |
| bow <= 10 %, hooks back 33 % | 110-260 px | 97.8-97.9 % | 94.4-94.6 % | 3.8-3.9 % |

(Short flicks that hook back fall under the 54 px minimum today and are taps with or without
the fix: 86.6 % and 60.5 % in the first length band.) Single-key flicks are never candidates, so
they are untouched; the cost falls only on flicks long enough to register a second letter.

Separators considered, with what the data says:

| Measure | Words (real) | Flicks | Verdict |
|---|---|---|---|
| displacement | candidates inside the boundary: 103 to 257 px (5th to 95th percentile), median 196 | a corner flick of 60 to 170 px is assumed | overlaps; lowering the boundary to 100 % moves "the" from 63 % to 2.8 % inside it, but then a 200 px flick is a word |
| path / displacement | median 2.87 for candidates inside the boundary; 10 % are under 1.1 (two letters in a line); 151 of 158 rescued at 1.3 | 1.0 to 1.1; 1.5 with a 20 % hook | works at 1.3 except for hooks |
| bend, overshoot | 151 of 158 rescued | 0 % lost to a 20 % hook, 4 % to a 33 % hook | **proposed** |
| keys registered >= 3 | 155 of 158 rescued | 2 % of 60-110 px flicks, 12 % of 110-170 px and 24 % of 170-260 px cross three keys | rejected alone |
| duration | candidates inside the boundary: 173 to 901 ms (5th to 95th percentile), median 378 | 60 to 180 ms assumed, no recording | overlaps at the fast end; a possible second signal once real flick timings exist |

Not addressed by fix A: two letters in a straight line toward an occupied corner ("lo" toward
`(`, "ok" toward a south-west subkey on `o`). That gesture and an overshooting flick are the
same stroke. The existing rule (the subkey wins) stays for it.

### Fix B (routes 2a, 2b): one finger's swipe must not depend on the other fingers

- Give the recognizer an owner pointer. Start it at touch-down for a letter pointer whenever no
  other pointer owns a path in progress, instead of only when no other pointer is active
  (987-996); defer that pointer's key-down the same way (1016-1028).
- Collect the path for the owner (1399-1404) instead of for "the only active pointer".
- A non-owner's touch-up must not read or reset the recognizer (558-570, 605, 732, 814, 831).

Trade-off: a held modifier plus a letter (Shift held, tap `a`) must stay a tap. It does, because
a tap never becomes a candidate; the chord tests (`joinHeldModifiersToChord`, 1532) guard it. A
second moving finger must not feed the owner's path; ownership gives that. This is the larger
change of the three and touches the multi-touch paths `PointersSubkeyPopoverTest` and the
modifier tests cover.

### Fix C (route 2c): the dwell gate must not depend on sample spacing

Gate 2 compares the gap between two samples with a dwell time. Replace it with the time the
finger has spent on the key (entry to now), and take sample times from the `MotionEvent`
(`getEventTime`) instead of the wall clock at handling time. A key the finger stops on, and the
key under the release, always register. Trade-off: a slow graze of a key corner registers that
key where a fast one did not; the decoders already tolerate pass-through letters.

### Fix D (small): measure the release to the UP position

`onTouchUp` receives the UP coordinates (392) and uses them only for the CTC lift sample. Use
them for `dx, dy` (650-651) as well, so the sector is decided by where the finger left the
glass. Trade-off: none found; an accessibility tap passes NaN and keeps the last MOVE.

### Not proposed

Changing the 141 % default. It is what makes "the" depend on the fallback, but it is a setting
users have tuned, and fix A removes the dependence on the release sector without moving it.

## 7. Tests that should guard each fix

| Fix | Test | Kind |
|---|---|---|
| A | The red route-1 cases of `ShortWordSubkeyRouteRepro` turned green, moved into a `PointersShortWordShapeTest` in the mock list, with the three flick controls and a 20 %-hook flick that must stay a subkey | JVM, real `Pointers` |
| A | A pure test of the shape function: the/pool/were/they are word-shaped; a straight stroke, a 15 % bow and a 20 % hook are not; chord length 0 is handled | pure |
| A | Corpus guard on `futo_train100k` (local pool, skips on CI, like `GeoRealCorpusReplayTest`): subkey outcomes <= 20 of 98,896 and "the" <= 6 of 9,025 (as built: 167 and 61) | local replay |
| A | `PointersGestureRoutingTest` (androidTest): a bent three-key path released in an occupied sector commits a word | instrumented |
| A | Decision recorded for custom mappings: either `customMapping_beatsWordCandidate` gains a bent-path case, or a new test pins that a bent path beats the mapping | JVM |
| B | `the_startedBeforeTheSpaceThumbLifts_*` and `the_withASecondFingerTappingMidSwipe_isAWord` green; Shift held + letter tap still types the capital; a tap by a second finger during a swipe still types its own key | JVM |
| C | `SwipeKeyRegistrar` pure test: three keys crossed at 6 ms spacing and 2,000 px/s register three keys; a 4 px seam oscillation still registers one | pure |
| C | `the_sampledEverySixMilliseconds_isAWord` green | JVM |
| D | `the_upPositionHighOnE_butLastMoveLevel_isAWord` inverted on purpose: the UP position decides | JVM |

`ShortWordSubkeyRouteRepro` is not in a runner list (its name does not end in `Test`) because
it is red by design. Whoever lands a fix moves the cases.

## 8. Other things seen

1. **A non-candidate word swipe types its first letter** (124 of 98,896 as built; 95,698 when
   the path is withheld). The TODO at 601-603 already names it. Fix B removes the common cause.
2. **Another finger's release can commit this finger's swipe** (read, not run). A second
   pointer's touch-up reads the shared recognizer: `promoteWordCandidacy()` at 814 is the first
   finger's candidacy, so a second finger that rests on a letter longer than 150 ms satisfies
   the return-trip rescue and commits the first finger's half-drawn word. Fix B covers it.
3. **Esc from a word swipe.** 7 real "was" traces that start on `q` release toward its
   south-east corner, where `loc esc` is on by default. Esc in a dialog is not harmless. Fix A
   turns all 7 into words.
4. **The comment at 1326-1327** calls the touch-down point "roughly key center". The boundary is
   a 272 px circle around wherever the finger landed; the specs describe it as leaving the key.
   `docs/specs/gesture-system.md` should say that 63 % of "the" swipes are decided at touch-up.
5. **`swipe_min_distance` is an absolute 72 px** while every other gesture threshold scales with
   the key. It is the word-candidacy floor (route 2d).
6. **The code comment at 720-731** says a deliberate corner flick "computes the corner's own
   direction and still hits exactly". True, and so does any other gesture released in that 45°.
   The comment reads as if the guard were narrower than it is; project memory repeats it.
7. My first reading had the `f12_placeholder` typing nothing in place of "pool". The run showed
   `KeyModifier.computeModify` returns null for an empty-string key (`KeyModifier.kt:121-122`),
   so the slot is empty for swipes as it is for the popover (`SubkeyPopoverSlots.kt:67-71`).

## 9. Reproducing

```bash
# real code (queues on gradle-guard's lock; about 10 minutes on this box). At the audit this
# was the opt-in ShortWordSubkeyRouteRepro (19 tests, 10 red by design); since the fixes its
# cases live in the registered guard ShortWordSubkeyRouteTest (section 11).
GRADLE_GUARD_XMX=1536m GRADLE_GUARD_METASPACE=384m scripts/gradle-guard.sh runMockTests \
  -PtestClass=ShortWordSubkeyRouteTest
# per-row corpus outcomes: build/shortswipe/kotlin_outcomes.tsv; counts:
# build/shortswipe/kotlin_report.txt. CK_SHORTSWIPE_LIMIT=<rows> changes the 15,000-row cap.

# model tables (as built, path withheld, fix A, synthetic flicks)
python3 scripts/short_swipe_route_model.py
```

Files: `src/test/kotlin/tribixbite/cleverkeys/gesture/ShortWordSubkeyRouteTest.kt` (was
`ShortWordSubkeyRouteRepro.kt`), `scripts/short_swipe_route_model.py`, this document.

## 10. Limits and open questions

- No phone was used. Which route the maintainer is hitting is not established; section 5 lists
  the checks. The corpus rate of route 1 (0.7 % of "the") does not amount to "often" at default
  settings, so either route 2 or the maintainer's own settings and style are involved.
- The corpus is FUTO's writers on FUTO's keyboard, stretched to this key grid. It has one
  "pool".
- The flick numbers are synthetic. No recording of real corner flicks exists; the fix A
  thresholds should be checked against a few dozen real flicks (the calibration screen could
  record them) before they ship.
- Fix A was evaluated in the model only at the time of the audit; it is now implemented
  (section 11).
- `LayoutModifier` was read, not run: the placement of the default extra keys in section 1
  rests on reading `KeyboardData.addExtraKeys`.
- The view is modelled. `Keyboard2View`'s continuous-swipe session (`onSwipeStart`, off unless
  `continuous_swipe_enabled`) was not exercised.

## 11. Fixes landed (2026-12-10)

Branch `agent/fix-shortswipe` from `e241f0c22`, one commit per fix. Guard:
`ShortWordSubkeyRouteTest` (mock list; 34 tests), `ShortSwipeShapeTest` (pure), and new
`SwipeKeyRegistrarTest` cases. Fail-first: the guard on the unfixed tree had 14 of its first 31
cases red, and the three custom-mapping word cases were red at `52f54c77b` (the failure
messages are in each commit body). The guard is green at every commit (A 22, D 24, C 26, B 31,
custom 34 cases), with the 24 other gesture/pointer mock suites (367 tests) and the pure suites
(97) green at the head.

| Fix | Commit | Change | Guard cases (red before) |
|---|---|---|---|
| A | `c6637b402` | `ShortSwipeShape`: a word candidate with bend >= 0.30 or overshoot >= 0.60 against the down-to-release chord commits the word before any subkey lookup | `the_releasedHighOnE_*`, `the_overEveryStartAndReleasePoint_*` (57 -> 0), `were_releasedHighOnE_isAWord`, the two `pool_*withASouthWestSubkeyOnP*` (896 -> 0), `the_pixel8ProGestureThatTypedPercent_isAWord`, the corpus guard |
| D | `7adbf4aa1` | the release is the ACTION_UP position (minimum, boundary, sector, shape chord, the nav/backspace pre-checks); a lift past the boundary sets `hasLeftStartingKey` | `flick_liftedPastTheMinimumAfterTheLastMove_typesTheSubkey`; the audit's UP-only control, inverted, is `the_upPositionHighOnE_isAWord` (a word through fix A) |
| C | `71ed9defa` | `SwipeKeyRegistrar` gate 2 measures the time on the key from the last sample not on it, with `MotionEvent.getEventTime` from `Keyboard2View` | `the_sampledEverySixMilliseconds_isAWord`, `the_sampledEveryFourMilliseconds_isAWord` |
| B | `52f54c77b` | `Pointers._swipeOwner`: one owner pointer feeds, reads and resets the recognizer; a letter landing while the owner is an idle character key takes it | `the_startedBeforeTheSpaceThumbLifts_*` (2), `the_withASecondFingerTappingMidSwipe_isAWord_andTheTapIsTyped`, `aSecondFingersRelease_doesNotCommitTheFirstFingersSwipe` (section 8.2) |
| custom | `3cb29054e` | the shape test runs before the custom-mapping check (word candidates only) | `customMapping_onTheReleaseSector_doesNotTakeAWordShapedSwipe`, `pool_withACustomSouthWestSubkeyOnP_isAWord`, `pool_withACustomSouthWestSubkeyOnP_liftedIntoSouthWest_isAWord` |

Kept, and pinned (green before and after): deliberate corner flicks (single-key, 60 px short,
two-key, 15 % bowed, 20 % hooked), Backspace `nw` delete_last_word and `ne` delete on the
1.5-wide key, Shift held + letter tap typing the capital, and straight flicks toward a custom
mapping typing it (`customMapping_straightFlicks_typeTheMapping`).

**Behaviour change for custom mappings** (`3cb29054e`; maintainer, 2026-12-10:
their layout or a custom mapping puts a subkey in `p`'s south-west corner and swiping "pool"
typed it). The shape test now runs before the custom-mapping check, for word candidates only:
a word-shaped swipe released in a mapped sector commits the word; a straight flick, or a
straight two-key word candidate, toward the mapping still runs it. Section 3's note and the
old `customMapping_beatsWordCandidate` (instrumented) are superseded: that test is now
`customMapping_beatsAStraightWordCandidate_notAWordShapedOne` and asserts the split. Guard:
`customMapping_onTheReleaseSector_doesNotTakeAWordShapedSwipe`, and the maintainer's "pool" on
the Pixel's geometry (`p` 948,1610, `o` 849,1610, `l` 898,1763): centre to centre the release
is 18.1° off South (South sector, a word already); lifted 20 px further left it is 24.6° off
South, in the South-West sector, and typed the mapping (`pool_withACustomSouthWestSubkeyOnP_isAWord`);
with only the UP in South-West, fix D puts the release there and fix A keeps the word
(`pool_withACustomSouthWestSubkeyOnP_liftedIntoSouthWest_isAWord`).

Measured effect:

| Measure | As built | With the fixes |
|---|---|---|
| Real code, first 15,000 FUTO rows: words ending as a subkey | 33 ("the": 11) | 4 ("the": 0 of 1,347) |
| Model, 98,896 rows: subkey outcomes | 167 ("the" 61) | 16 ("the" 5) |
| Model, 98,896 rows resampled every 6 ms: subkey / first-letter tap | 194 / 3,582 | 16 / 128 |
| Model, rows with the path withheld (route 2a/2b, a second finger) | 2,997 subkeys ("the" `%` 2,289) | 16: fix B keeps the path, so the row "98,896 rows" applies |
| Synthetic flicks, intended subkey (straight, bowed, 20 % hook) | 86.6-99.9 % | unchanged |
| Synthetic flicks, 33 % hook back, 110-260 px | 97.8-97.9 % | 94.4-94.6 % (3.8-3.9 % read as words) |

(`python3 scripts/short_swipe_route_model.py`: tables A-F; the model gained `dwell='entry'`
for fix C and a 6 ms resampling.) Fix D has no effect on the corpus, whose UP is its last sample.

Left open:
- The 16 residual model subkeys are straight two-letter strokes toward an occupied corner
  ("lo", "li", "we") and starts that never registered a second key ("it" `8`). Not addressed,
  as section 6 says: the same stroke as an overshooting flick.
- The thresholds still rest on synthetic flicks; a few dozen recorded real corner flicks
  should confirm them.
- Fix B: a second finger landing still cancels a continuous phrase session
  (`onSwipeCancel` at touch-down), as before. The owner may be taken only by a letter from an
  idle character-key owner; a Shift/Ctrl owner keeps it, so a word swipe while holding Shift
  still has no path (unchanged behaviour). `adb shell input` cannot inject two pointers, so B
  has no device check; `PointersGestureRoutingTest` (instrumented) drives one pointer only.
- Fix C: the recognizer still drops a sample whose handling-time clock did not advance
  (`addPoint`, `timeSinceLastPoint <= 0`); the path timestamps stay on that clock because the
  CTC trace, lift sample and continuous segmenter share it.
- Route 2d (`swipe_min_distance` is an absolute 72 px): fixed by the robustness audit's F3
  (`swipe_min_distance_percent`, % of the key width).
- `PointersGestureRoutingTest.customMapping_beatsAStraightWordCandidate_notAWordShapedOne`
  (instrumented) compiles here but was not run: it runs in CI's instrumented suite.
- No phone run of the fixed build: the Pixel `%` script is covered on the JVM only
  (`the_pixel8ProGestureThatTypedPercent_isAWord`).

