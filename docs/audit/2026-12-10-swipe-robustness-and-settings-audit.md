# Swipe robustness and settings adherence: audit (2026-12-10)

Follow-up to `docs/audit/2026-12-10-short-swipe-subkey-audit.md` (its section 11 fixes A, B, C,
D and the custom-mapping change are in the audited tree). Audited at `e2a233a6d` on branch
`agent/audit-swipe-settings` (from `origin/develop`). **No production code was changed** by the
audit itself. Added: an opt-in reproduction class, a sweep script, two parameters on the route
model, this document. **Status (2026-12-10, later): fixed on branch `agent/fix-swipe-settings`,
section 11; F2 measured and left open, section 12.**

Two questions:

1. After those fixes, where can a gesture still land in the wrong class (word, short flick,
   tap, hold), on any route and under any setting, layout or key size?
2. Does every user setting that should affect gesture classification or swipe typing do what
   its label says, on every code path?

## Findings in brief

Ranked by user-visible cost. "Run" = reproduced on the real `Pointers` code
(`SwipeRobustnessRepro`, section 3) and, where a rate is given, measured with the route model
on 98,695 real word swipes (section 7). "Read" = derived from the source only.

| # | Severity | Finding | Evidence |
|---|---|---|---|
| F1 | **High** | With **Enable Short Gestures off**, a short word that stays inside the short/long boundary types its first letter: 2.83 % of real word swipes (default boundary), 7.64 % with the boundary at 200 %. "we" 45 of 46, "see" 38 of 43. The Max Distance slider that sets the boundary is hidden while the switch is off. | Run |
| F10 | **High** | In a **password field** with "Swipe on Password Fields" off (the default), a gesture the touch layer classes as a word types **nothing**: no word, no first letter, no notice. The touch layer does not know about the field; the result is dropped after decoding. A tap that slides across two keys loses its character in a masked field. | Read |
| F2 | Medium | On the shipped **SwiftKey-style layout** (a north subkey on every letter) a straight two-letter stroke one row up is inside the North sector: 22 of 43 real "see" swipes type `#` (31 of 43 at 35 % height), "by" types `:` 14 times. Four other shipped layouts have cardinal subkeys on some letters. | Run |
| F11 | Medium | **Two quick swipes, slow decode: the first word is dropped.** Each new swipe cancels the previous swipe's decode (last-swipe-wins) and every engine callback drops a superseded result. Nothing is committed for the first swipe. Likely only when a decode is slow (cold model, trie rebuild, loaded phone). | Read |
| F7 | Medium | **The long-press timer does not know the finger is swiping.** (b) A slow return-trip word whose finger is back within 15 px of its start when the timer fires opens the subkey popover: the word is lost (68 of 98,896 real swipes at the default 600 ms; 744 at a 200 ms timeout). (c) With key repeat for all keys, the same gesture types the letter and then the word. (a) With swipe typing off and key repeat for all keys, a slow corner flick repeats the starting letter while the finger travels. | Run |
| F3 | Medium | **`swipe_min_distance` is raw px** (72), the only word threshold that does not scale with the key. On 72 px keys a neighbour hop is not a candidate ("as" types `a`, a tilted "we" types `2`); on 144 px keys a half-key tap slide is a "word". On real traces the cost is small at the default (tap rate 0.13 % to 0.20 % on a 720 px phone) and grows with the slider: 0.52 % at 150 px, 1.80 % at 300 px (reachable by import only). | Run |
| F5 | Medium | **Min Distance is capped by Swipe Distance Threshold x 0.8** on every key, not only wide ones. At the defaults every slider position above 41 % gives the same 79 px. With Swipe Distance Threshold at its minimum (5) the short-swipe minimum is 17 px on every key: a tap that slides 20 px types a subkey. | Run |
| F6 | Low | **Max Distance also caps short swipes on keys that can never start a word.** At 50 % a 150 px delete-word flick on Backspace types a plain Backspace. The description mentions words only. | Run |
| F4 | Low | **Tap Duration Threshold only gates the return-trip rescue.** In the classifier it can never decide (section 5). At 500 ms a 300 ms "pop" types `p`; real-trace tap rate 0.13 % to 0.24 %. At the default a "pop" faster than 150 ms types `p`. | Run |
| F9 | Low | **`HOLD_STILLNESS_PX` is 15 raw px** and the timer is not restarted. On a 1440 px phone that is 4.3 dp, half the platform touch slop: a held finger that settled 20 px away gets no popover and no repeat, and the release types the plain letter. | Run |
| F8 | Low | The recognizer reads its five thresholds from the **live** config on every sample, not from the snapshot the gesture captured; `InputCoordinator` reads live `swipe_typing_enabled` at the swipe's end. A settings write mid-swipe changes or drops the swipe in flight. | Run / Read |
| F12 | Low | **An engine that returns no candidates commits nothing and says nothing.** The deferred first letter is not typed either. Verbose builds log it. | Read |
| F13 | Low | `MotionEvent` history is not read, so the path is sampled at the display's dispatch rate, and samples that arrive during a main-thread stall are lost, not delayed. | Read |
| S1-S9 | Settings | Label or description contradicts the code for 6 settings; 1 setting is dead (`circle_sensitivity`); 9 float settings are imported unchecked and read unclamped; min above max is not prevented. Section 8. | Read |

What held up: at the default settings on the default layout the fixed router is stable across
every geometry tried. Word rate 99.78 % to 99.86 % and subkey rate 0.01 % to 0.03 % for keyboard
heights 20 % to 45 %, 720 to 1440 px wide phones, a 70 % wide keyboard, landscape and a number
row; 99.66 % to 99.86 % for the same paths played in 0.35x to 3x their recorded time. The bend 0.30 /
overshoot 0.60 thresholds sit on a plateau (section 5).

## 0. What was run and what was read

| Tier | Meaning |
|---|---|
| **Run (real code)** | `src/test/kotlin/tribixbite/cleverkeys/gesture/SwipeRobustnessRepro.kt` drives the real `Pointers.onTouchDown/Move/Up` and `handleMessage` (the long-press timer), `ImprovedSwipeGestureRecognizer`, `GestureClassifier`, `ConfigSnapshot`, `KeyModifier.modify` and `KeyboardGeometry.keyAt` on the JVM. It is `ShortWordSubkeyRouteTest`'s harness with the settings snapshot, key size, layout and long-press timer made configurable. `Keyboard2View` and the layouts are modelled. |
| **Run (model)** | `scripts/swipe_settings_sweep.py` drives `scripts/short_swipe_route_model.py` (rule `shape2` + dwell `entry` = the tree after the 2026-12-10 fixes; the previous audit matched it to the real code on 14,980 of 15,000 rows) over `~/.cache/cleverkeys-test/futo_train100k.jsonl.gz` with one setting changed at a time. The model gained two parameters for this audit: `short_gestures` and `sub` (another layout's subkey table). |
| **Read** | Derived from the source only. Marked "read". The per-setting facts of section 8 were collected by a read-only pass over the settings UI, `Config.kt`, the import validation and the tests, and spot-checked. |

Not run: anything on a phone (the parent session owns the devices); the engines themselves
(F11, F12 are read); password fields (F10 is downstream of the harness); `Keyboard2View`'s
continuous-swipe session; real deliberate flicks (none are recorded; flick numbers are
synthetic, as in the previous audit).

The model has no long-press timer and no second finger. The corpus is FUTO's writers on FUTO's
keyboard, stretched to each key grid; "the writer scales the gesture with the keys" is an
assumption in every geometry row.

## 1. The decision surface

All references are `src/main/kotlin/tribixbite/cleverkeys/Pointers.kt` unless a file is named.

### Routes from touch-down to commit

| Route | Entered when | Decided by | Settings that gate it |
|---|---|---|---|
| **Tap** | release with no route below taken (882-885), then the latch/tap tail (893-953) | default | none |
| **Short flick, subkey** | release, classifier TAP, displacement in [min, max], sector lookup (679-816) | `short_gestures_enabled`; min = `min(short_gesture_min_distance % of diagonal, swipe_dist_px x 0.8)`; max = `short_gesture_max_distance`; letter keys also need `!hasLeftStartingKey` | short gestures, min, max, `swipe_dist`, custom mappings |
| **Custom mapping** | same branch, before the layout subkey (764-772), after the shape test for word candidates | mapping file | short gestures |
| **Word, Path A (latch mid-move)** | a MOVE with candidacy (2 letter keys, path > `swipe_min_distance`) and `hasLeftStartingKey` and a letter start (1502-1507); release commits (429-435) | displacement from the touch-down point > max | swipe typing, short swipes only, max, the five recognizer thresholds |
| **Word, Path B (touch-up classifier)** | release, `hasLeftStartingKey` (possibly set by the UP itself), candidacy (603-644) | same boundary | as Path A, `tap_duration_threshold` (never decisive, section 5) |
| **Word, shape** | release inside the short zone, candidate, bend >= 0.30 or overshoot >= 0.60 (741-758) | `ShortSwipeShape` constants | **short gestures** (the branch lives inside the short-swipe block) |
| **Word, empty-sector fallback** | same, straight candidate, nothing in the release sector (829-836) | layout and custom mappings | **short gestures** |
| **Word, return-trip rescue** | release, candidate, duration > `tap_duration_threshold`, displacement < half the path (868-878) | | swipe typing, tap duration |
| **Sloppy non-letter start promoted to a word** | a character key that is not a letter, left by more than max, 2 letters registered (999-1003) | the START key's own diagonal: 703 px on a 4.4-wide space bar, so in practice digits and punctuation only | swipe typing, max |
| **Slider** | a MOVE past `swipe_dist_px` (Manhattan distance) toward a Slider subkey, +/-1 bin (1407-1424) | | `swipe_dist`, `slider_sensitivity`, slider speed |
| **Event subkey mid-move** | same, Event subkey, only when the gesture cannot become a word (1430-1441) | | `swipe_dist`, swipe typing, short swipes only |
| **Nav key / Backspace** | deferred key-down when key repeat is on (1080-1087); tap under the minimum (468-530); short swipe above it | | key repeat, min |
| **TrackPoint / selection-delete** | long-press timer on a nav-subkey key or a moved Backspace (2028-2072) | | key repeat, long-press timeout, selection-delete settings |
| **Long press** | timer fires with the finger within 15 px of the touch-down point: subkey popover (2090), modifier lock (2095), `modify_long_press`, key repeat (2129-2141) | `HOLD_STILLNESS_PX` | long-press timeout and interval, key repeat, backspace-only, popover |
| **Short swipes only** | every gesture past the minimum is a short swipe; an empty direction types nothing (842-848) | | short gestures + short swipes only |

Three structural facts the findings below come back to:

- **The short/long boundary is `short_gesture_max_distance` on every route**, including when
  short gestures are off, for keys that cannot start a word, and for the hold/flick split.
- **Two word routes live inside `if (snap.short_gestures_enabled ...)`** (679): the shape test
  and the empty-sector fallback. They are word routes, not short-gesture routes.
- **One timer serves every hold behaviour** and is started once at touch-down (1092-1094). It
  is stopped when a swipe latches (1506) and when a slide starts, and otherwise fires whatever
  the finger has done since; `handleLongPress` looks only at the distance from the touch-down
  point at that instant.

### Wrong-class matrix after the fixes

| Intended | Typed as | Where | Finding |
|---|---|---|---|
| word | first letter | short gestures off; key repeat hold; small keys; `swipe_min_distance` raised; quick return-trip | F1, F7, F3, F4 |
| word | subkey | cardinal subkeys on letters; straight two-letter stroke toward an occupied corner (known residual: "lo", "li", "it" `8`) | F2 |
| word | nothing | password field; superseded decode; empty slate; popover opened mid-swipe | F10, F11, F12, F7b |
| word | letter + word (two commits) | key repeat for all keys on a slow return-trip word | F7c |
| tap | word | large keys: half-key slide across a boundary | F3 |
| tap | subkey | `swipe_dist` lowered: 17 px minimum | F5 |
| flick | tap | Max Distance low, on Backspace and other non-letter keys | F6 |
| flick | letter repeat + subkey | swipe typing off, key repeat for all keys, slow flick | F7a |
| hold | tap | finger settled more than 15 raw px from the touch-down point | F9 |

No double commit of a WORD was found: every word route returns immediately after
`endWordSwipe()` and removes the pointer, and a second finger can neither read nor reset the
owner's path (fix B). The one double commit found is F7c (letter, then word).

## 2. Edge cases checked

| Case | Result | How |
|---|---|---|
| Very short words, repeated letters ("too", "all", "pool", "see") | "too" and "all" cross the boundary and latch. "pool" and "see" are decided at touch-up; a repeated letter never registers twice (registrar gate 1), which the decoders handle. Sound on the default layout; "see" is F2 on the SwiftKey-style layout and F1 with short gestures off. | Run (model + real code) |
| Return-trip words ("pop", "did") | Rescued when slower than `tap_duration_threshold`; a release 54 px or more from the start goes through the shape test (overshoot) instead. Quick ones are F4. | Run |
| Very fast swipes (paths at 0.35x and 0.5x time) | Tap rate 0.32 % and 0.16 % (0.13 % at 1x): the dwell/velocity gate drops keys the finger crossed in under 7 ms. | Run (model) |
| Very slow swipes (2x, 3x time) | Unchanged in the model. The model has no long-press timer: see F7. | Run (model) |
| Pauses | A gap over 500 ms drops one sample and re-anchors (`ImprovedSwipeGestureRecognizer.addPoint`); the path continues. A pause at the very start is a hold by design. | Read |
| Curvy paths | Bend only helps the word. A deliberate flick with a bow of 30 % of its length or a hook of about 38 % of its length is read as a word when it also registered a second letter (previous audit: 3.8 % of synthetic 33 %-hook flicks). | Run (previous audit) |
| Edge keys and rows | The gap left of `a` and right of `l` belongs to those keys (`KeyboardGeometry.keyAt`); a touch outside every row starts nothing. `y == 0` is treated as 400 px above the view for the slider/Event check only (1401-1402). The system back gesture is excluded over the key area (`Keyboard2View.kt:2006-2016`); whether Android's 200 dp per-edge limit on exclusion leaves the top row's edge keys exposed on tall keyboards needs a phone. | Read |
| Keyboard heights 20 %, 35 %, 45 % | Word 99.86 %, 99.86 %, 99.83 %; subkey 0.01 %, 0.02 %, 0.03 %. Taller keys keep more words inside the boundary (latched mid-move 92.6 % down to 83.1 %), where they depend on the touch-up routes. | Run (model) |
| 720, 1080, 1440 px wide phones | Tap 0.20 %, 0.13 %, 0.12 % (F3). | Run (model) |
| One-handed / narrow keyboard | There is no one-handed or split setting; the horizontal margins (0 to 45 %) narrow the keys. At 70 % width: word 99.80 %, tap 0.18 %. `swipe_dist_px` follows the SCREEN's short side, not the key, so the eager slider threshold and the min-distance cap do not shrink with the keys. | Run (model), read |
| Landscape | Keys 234 x 137 px: boundary 1.6 key widths, word 99.86 %, latched 93.6 %. A row-up neighbour is 40 degrees off vertical there, so the "see" stroke of F2 is in the North-East sector, which the SwiftKey-style layout leaves empty on the second row. | Run (model), read |
| Number row | Rows 128 px tall: word 99.86 %. Digits are character keys: deferred key-down, own short swipes, and a swipe that leaves a digit by more than max and crosses two letters is a word (the sloppy-start rule). | Run (model), read |
| Non-QWERTY and other scripts | Letter tests are script-agnostic (`KeyLetter.centreLetterOf`). The sector logic is layout-agnostic, so any layout with subkeys on the cardinal directions of letters has F2's exposure: `latn_qwerty_us_swiftkey_style` (26 letters), `latn_qwerty_us_julow` (8, word shortcuts by design), `latn_bone` (5), `latn_qwerty_bqn` (5), `latn_qwerty_apl` (3). | Read (layout files scanned) |
| Multi-touch | Fix B holds on every route read: a non-owner's release takes the tap path with no path and resets nothing. A second finger landing inside the first 54 px of a swipe takes the path (the owner still looks idle) and the first finger's word becomes a tap; before fix B any second finger did that. A word swipe while holding Shift still has no path (documented in the previous audit). While a slider is active every new touch-down is ignored (1019). | Read |
| Slider | Letters have no slider subkeys on any shipped layout checked, so the eager slider cannot take a word. It uses Manhattan distance, so a diagonal move reaches `swipe_dist_px` at 71 % of the straight-line distance. | Read |
| Stale pointers, cancel | `ACTION_CANCEL` and a lost release clear the pointers and reset the recognizer; nothing is typed, including the deferred key. | Read |

## 3. Reproductions

`src/test/kotlin/tribixbite/cleverkeys/gesture/SwipeRobustnessRepro.kt`. Each test asserts what a
user would expect; "red" tests fail on the audited tree and the failure message is the
evidence. Geometry: 108 x 160 px keys unless stated.

| Test | Settings / geometry | Input | Status | Outcome |
|---|---|---|---|---|
| `control_defaults_wordsAndFlicks` | defaults | "we", "see", "pool", "pop" (300 ms) centre to centre; a 110 px north-west flick on `t`; a 7 px tap | green | words; `%`; `t` |
| `f1_shortGesturesOff_shortWordsAreStillWords` | short gestures off | "we", "see", "as", "pool" centre to centre | **red** | `w`, `s`, `a`, `p` |
| `f1_shortGesturesOff_hiddenMaxDistanceStillGatesWords` | short gestures off, max 200 % | "it" (324 px) | **red** | `i` |
| `f2_swiftKeyStyleLayout_seeIsAWord` | SwiftKey-style letter rows | "see", "de", "aw", "lo" centre to centre | **red** | `#`, `&`, `@`, `)` |
| `f2_control_swiftKeyStyleLayout_northFlickTypesTheSubkey` | same | a 70 px flick straight up on `s` | green | `#` |
| `f3_smallKeys_neighbourHopIsAWord` | 72 x 87.5 px keys | "as" centre to centre (72 px) | **red** | `a` |
| `f3_smallKeys_shortTiltedNeighbourHopIsAWord` | same | "we", 62 px, tilted 5 degrees up | **red** | `2` |
| `f3_largeKeys_halfKeySlideIsATap` | 144 x 213 px keys | a tap that slides 80 px across the q/w boundary in 90 ms | **red** | word (`qw` to the decoder) |
| `f4_tapDuration500_returnTripWordIsAWord` | tap duration 500 ms | "pop" in 300 ms | **red** | `p` |
| `f4_defaultTapDuration_quickReturnTripWordIsAWord` | defaults | "pop" in 140 ms | **red** | `p` |
| `f5_minDistanceSlider_changesTheThresholdOverItsWholeRange` | min 41 % against 60 % | `ConfigSnapshot.shortGestureMinDistancePx(193 px)` | **red** | 79.1 px and 79.5 px |
| `f5_swipeDist5_aTapThatSlides20pxIsATap` | `swipe_dist` 5 | a 20 px slide toward the top right of `t` in 60 ms | **red** | `5` |
| `f6_maxDistance50_backspaceDeleteWordFlick` | max 50 % | a 150 px north-west flick on Backspace | **red** | Backspace |
| `f6_control_defaultMaxDistance_backspaceDeleteWordFlick` | defaults | the same flick | green | delete last word |
| `f7a_swipeTypingOff_slowFlickDoesNotRepeatTheLetter` | swipe typing off, repeat for all keys, popover off | a 110 px north-west flick on `t` over 700 ms | **red** | `t` repeated 4 times, then `%` |
| `f7b_slowReturnTripWord_restingOnItsStartAtTheLongPressTimeout_isAWord` | defaults | "pop" in 560 ms, finger resting on `p` until 640 ms | **red** | popover shown, nothing typed |
| `f7c_slowReturnTripWord_withKeyRepeatForAllKeys_commitsOnce` | repeat for all keys, popover off | the same gesture | **red** | `p` down, 2 repeats, then the word |
| `f8_recognizerThresholds_areFixedForTheGestureInFlight` | defaults; `swipe_min_distance` written to 300 after the third sample | "we" | **red** | `w` |
| `f9_holdWithA20pxDriftOnA1440Phone_opensThePopover` | 144 x 213 px keys | a 700 ms hold on `e` that settles 20 px from the touch-down point | **red** | no popover, `e` typed at release |
| `f9_control_stillHold_opensThePopover` | same | a still 700 ms hold | green | popover |

Run: 20 tests, 16 red by design, 4 green controls (`runMockTests -PtestClass=SwipeRobustnessRepro`); `TestRunnerListDriftTest` green with the class registered as an opt-in tool. One earlier case was corrected by its own run: "we" centre to centre tilted 5 degrees
on 72 px keys has 72.3 px of path and IS a word; the 62 px version above is the case that fails.

## 4. Findings

### F1. Short gestures off: short words type their first letter (High)

**Effect.** A user who turns "Enable Short Gestures" off to stop accidental symbols keeps swipe
typing on. From then on a word swipe that does not travel 141 % of the key diagonal (272 px,
2.5 key widths on a 1080 px phone) from its touch-down point types the first letter, unless the
path doubles back on itself.

**Cause.** `hasLeftStartingKey` uses `short_gesture_max_distance` whatever the switch says
(`noteDistanceFromStart`, 1336-1342). Inside the boundary the only word routes are the shape
test and the empty-sector fallback, both inside `if (snap.short_gestures_enabled && ...)`
(679-682), and the return-trip rescue (868), which needs displacement under half the path.

**Rates** (model, 98,695 real word swipes):

| Setting | Word | First letter | "we" (46) | "see" (43) | "it" (1,070) | "the" (9,015) |
|---|---|---|---|---|---|---|
| defaults | 99.86 % | 0.13 % | 0 | 0 | 5 | 2 |
| short gestures off | 97.17 % | **2.83 %** | 45 | 38 | 25 | 109 |
| off, stored max distance 50 % | 99.81 % | 0.19 % | 0 | 0 | 8 | 5 |
| off, stored max distance 100 % | 98.53 % | 1.47 % | 36 | 8 | 8 | 14 |
| off, stored max distance 200 % | 92.36 % | **7.64 %** | 46 | 41 | 764 | 235 |

The Max Distance slider is inside `if (shortGesturesEnabled)` in
`GestureTuningSection.kt` (80-111): a user who raised it and then turned short gestures off has
no control left on screen that explains the lost words.

**Reproduction.** `f1_shortGesturesOff_shortWordsAreStillWords`,
`f1_shortGesturesOff_hiddenMaxDistanceStillGatesWords`.

**Proposed fix.** With short gestures off there is no short zone, so the boundary is the
short-swipe MINIMUM: in `noteDistanceFromStart` use `shortGestureMinDistancePx` when
`!snap.short_gestures_enabled`. Path A then latches as soon as the gesture is a candidate and
has moved past the minimum, and Path B takes the rest. Also move the two word routes out of the
`short_gestures_enabled` condition so a candidate that never passes the minimum but is
word-shaped is still a word. Trade-off: with short gestures off a tap that slides across a key
boundary by more than 54 px and 72 px of path becomes a two-letter word; that is what the user
asked for by turning the short zone off, and `swipe_min_distance` is the control for it.

**Guard.** The two F1 cases green in `ShortWordSubkeyRouteTest`; a model row in the corpus guard:
first-letter outcomes with short gestures off <= the default rate + 0.1 %; a UI test that the
Max Distance slider is either shown or has no effect while the switch is off.

### F10. Password field: a word-classed gesture types nothing (High, read)

**Effect.** With "Swipe on Password Fields" off (default), swipe typing is still on in the touch
layer. Any gesture that takes a word route in a password field has its deferred key-down
withheld, is decoded, and is then dropped by `SuggestionHandler.handleSwipePredictionResults`
(`SuggestionHandler.kt:1303-1309`): `clearSuggestions()` and return. No letter is typed. The
field is masked, so the user sees one bullet too few at best. A gesture reaches a word route
with two registered letters and 72 px of path: a tap that slides across a key boundary, or a
deliberate swipe by a user who does not know the option exists.

**Cause.** `swipe_on_password_fields` is not folded into the configuration the touch layer
reads; nothing overrides `swipe_typing_enabled` for the field (only `short_swipes_only` does,
`Config.kt:1817-1819`). `CleverKeysService.kt:1128-1139` tells the bar and the handler about the
field, not `Pointers`.

**Pinned as intended today by** `PipelineCharacterizationTest.oracle_swipe_passwordField_suppressedWhenNotOptedIn`
and `GeometricSwipeOracleTest.oracle_geo_passwordField_suppressed` (they assert the
suppression, not what the user gets instead).

**Proposed fix.** Make the snapshot's `swipe_typing_enabled` false while the focused field is a
password field and the opt-in is off (the service already knows at `onStartInputView`; publish
a snapshot with the override, as `short_swipes_only` does). The gesture then takes the tap and
short-swipe routes, the key-down is not deferred, and nothing reaches the decoder. Keep the
handler's guard as the second line.

**Guard.** A `Pointers`-level test: in a password field without the opt-in, a two-key slide
types its starting key; an instrumented test that a swipe across "the" in a password field
commits `t`, not nothing. Not run here: needs the service.

### F2. Cardinal subkeys on letters: "see" types `#` (Medium)

**Effect.** `latn_qwerty_us_swiftkey_style.xml` puts a subkey NORTH of every letter. Two
letters one row apart are 18.6 degrees off vertical on a 108 x 160 px grid, inside the 45 degree
North sector, and a two-letter stroke is straight, so the shape test sees no word and the
exact-sector subkey wins.

**Rates** (model, real traces on the SwiftKey-style subkey table): subkey outcomes 0.05 % of
all words (0.02 % on the default layout), but concentrated: **"see" 22 of 43**, 31 of 43 at 35 %
keyboard height; "by" `:` 14; also "as" `@`, "de" `&`, "are" `@`/`#` when the shape test is
off. The shape thresholds do not matter here (section 5).

**Reproduction.** `f2_swiftKeyStyleLayout_seeIsAWord` (centre to centre: "see" `#`, "de" `&`,
"aw" `@`, "lo" `)`); control `f2_control_swiftKeyStyleLayout_northFlickTypesTheSubkey`.

**Proposed fix.** This is the previous audit's residual ("the same stroke as an overshooting
flick") made common by a layout. Two rules were measured on word swipes and on synthetic
deliberate flicks (aim noise 8 degrees, start anywhere in the middle 60 % of the key):

| Rule for a straight word candidate | Candidate subkeys rescued (SwiftKey-style, 41) | Default layout (7) | Synthetic flicks lost, 60-110 / 110-170 / 170-260 px |
|---|---|---|---|
| B: the release lies in the middle 60 % box of another letter key: word | 25 | 4 | north: 7.4 / 26.5 / 17.4 %; corners: 8.3 / 9.4 / 9.6 % |
| C: the release vector is more than 11.25 degrees off the sector's axis: word | 29 | 4 | north: 3.8 / 8.5 / 8.8 %; corners: 6.6 / 10.9 / 11.0 % |
| B or C | 33 | 6 | not measured |

Neither is free. Rule C is the cheaper one for north subkeys because the row stagger separates
a true north flick (0 degrees) from a letter-to-letter stroke (18.6 degrees). Both numbers rest
on synthetic flicks; **recording a few dozen real flicks (the calibration screen can) should
come before choosing.** Rule B contradicts nothing pinned today
(`deliberateFlick_northEastOnT_overshootingIntoY_typesFive` ends outside `y`'s middle box).
A cheaper, layout-level alternative: move the SwiftKey-style second-row symbols from `n` to
`ne`, where the top row already has its second symbol; the "see" stroke then finds an empty
North sector.

**Guard.** The F2 case green; a corpus guard row on the SwiftKey-style subkey table ("see" as a
subkey <= 2 of 43); the existing flick controls plus a north flick control.

### F11. A second swipe before the first decode finishes drops the first word (Medium, read)

`CtcEngineAdapter.decodeAsync` submits in the foreground slot: "a new swipe cancels the previous
swipe's decode (last-swipe-wins)" (class KDoc), and `InputCoordinator` drops any engine
callback whose `swipeSequence` is no longer the newest (`InputCoordinator.kt:791, 959, 976`,
review 2026-11-14 M16, which was about ORDER: a word must not commit after a newer one). The
sequence is claimed when a swipe ENDS, so the window is "decode time of swipe 1 > time to draw
swipe 2". Warm decodes are far shorter than a swipe; cold ones (first swipe after the process
or the model starts, a trie rebuild after a dictionary change, a loaded phone) are not:
`docs/specs/testing-procedure.md` records cold decodes of 1.0 to 4.6 s on emulators.

**Effect.** The first of two quick words vanishes, with no bar message.

**Proposed fix.** Order is the requirement, not loss: queue decodes per swipe and commit in
swipe order (the continuous-swipe session already has such a queue,
`gesture/ContinuousSwipeQueue`), or let a superseded decode still commit when the newer swipe
has not committed yet. Trade-off: the later word waits for the earlier decode.

**Guard.** An `InputCoordinator` JVM test with two swipes and a decode latch: both words are
committed, in order. Not run here.

### F7. The long-press timer under a moving finger (Medium)

One timer, started at touch-down, decides by the distance from the touch-down point at the
instant it fires (2014-2016, 2075, 2090).

- **F7b (defaults).** A return-trip word that takes longer than the timeout and is back on its
  first letter when the timer fires: the finger is within 15 px of the touch-down point, the
  pointer is still deferred, so `tryOpenSubkeyPopover` runs, the path is reset (2244) and the
  release resolves a popover slot or nothing. Real traces: 29 of 98,896 word swipes are back
  within 15 px of their start at 600 ms without having latched, and 39 more had not moved 15 px
  yet (a late start, which is a hold by design). At a 200 ms timeout (the slider's minimum):
  24 and 720, **0.75 % of word swipes**. `f7b_...isAWord`.
- **F7c (key repeat for all keys, popover off).** The same gesture: the hold emits the
  deferred letter and starts repeating it, the path keeps collecting, and the release commits
  the word as well. `f7c_...commitsOnce`.
- **F7a (swipe typing off, key repeat for all keys).** A letter is not deferred, so the
  moved-finger check at 2075 is skipped: a 700 ms corner flick repeats the starting letter from
  600 ms, then types the subkey. "Short swipes only" has an explicit guard for this (2085);
  plain swipe-typing-off does not. `f7a_...doesNotRepeatTheLetter`.

**Proposed fix.** Give the hold one definition: the finger has stayed within the stillness
radius of the touch-down point for the WHOLE timeout. Track the farthest distance from the
touch-down point on the pointer (it already tracks `hasLeftStartingKey` the same way); in
`handleLongPress` return when it exceeds the radius, for deferred and non-deferred keys alike
(Backspace's swipe-then-hold selection mode and the nav key's TrackPoint keep their own rules,
which are about movement). Trade-off: a user who wiggles and then holds gets no popover; today
they get one only if they happen to be back near the start when the timer fires.

**Guard.** The three F7 cases green; `PointersSubkeyPopoverTest` and `KeyRepeatLogicTest`
unchanged; a case that a still hold after a 10 px settle still opens the popover.

### F3. `swipe_min_distance` is raw pixels (Medium)

**Effect.** 72 px is 0.67 key widths on a 1080 px phone, 1.0 on a 720 px phone or a 67 % wide
keyboard, 0.5 on a 1440 px phone. The comparison is strict (`_totalDistance > MIN_SWIPE_DISTANCE`),
so on 72 px keys a centre-to-centre neighbour hop is never a candidate: it types the first
letter, or with a few degrees of tilt the +/-1-bin fuzz reaches a corner subkey. On 144 px keys
a tap that slides 80 px across a key boundary is a candidate and the empty East sector sends it
to the decoder.

**Rates** (model): first-letter outcomes 0.13 % at 1080 px, 0.20 % at 720 px, 0.18 % at 70 %
width; real swipes overshoot enough that the centre-to-centre case is uncommon. By slider value
on 1080 px: 20 px 0.12 %, 72 px 0.13 %, 100 px (slider maximum) 0.18 %, 150 px 0.52 % with
"we" 21 of 46 lost, 300 px 1.80 %. Values above 100 arrive only by import, which does not
check this key (S6).

**Reproduction.** `f3_smallKeys_neighbourHopIsAWord`, `f3_smallKeys_shortTiltedNeighbourHopIsAWord`,
`f3_largeKeys_halfKeySlideIsATap`.

**Proposed fix.** Store and show the setting as a percentage of the key width (default 67 %,
which is 72 px at 108), converted per gesture like the two short-gesture distances; migrate
stored px values once through the default key width. `swipe_min_key_distance` (15 px) and
`swipe_noise_threshold` (1.26 px) have the same unit problem with smaller effect; the noise
threshold belongs in dp. Trade-off: a settings migration and an import rule for old backups.

**Guard.** The three F3 cases green; `SettingsRangeDriftTest` rows for the new range; a
`ConfigSnapshot` pure test of the conversion.

### F5. Min Distance is capped by Swipe Distance Threshold on every key (Medium)

`ConfigSnapshot.shortGestureMinDistancePx` returns `min(percent of diagonal, swipe_dist_px x 0.8)`.
The cap was written for wide keys ("so wide keys don't demand uncomfortably long swipes") and
the `swipe_dist` description says "Also caps the short-swipe minimum on wide keys like
backspace". On a 108 x 160 px letter key the diagonal is 193 px and the default cap is 79 px:

- Min Distance 10 to 41 % works; **42 to 60 % all give 79 px**. The slider shows the percentage.
- `swipe_dist` 5 (its minimum): cap 17 px. Every key's short-swipe minimum is 17 px whatever
  Min Distance says; a tap that slides 20 px types a subkey.
- `swipe_dist` 30 with Min Distance 60 and Max Distance 50: the minimum (104 px) is above the
  maximum (96 px) and no short swipe can ever match on a letter key (S5).

**Reproduction.** `f5_minDistanceSlider_changesTheThresholdOverItsWholeRange`,
`f5_swipeDist5_aTapThatSlides20pxIsATap`.

**Proposed fix.** Apply the cap only where it was meant: keys wider than one unit (or cap at
`swipe_dist_px x 0.8` only when the percentage of the key's diagonal exceeds the percentage of a
one-unit key's diagonal). Trade-off: none for letter keys at the defaults (54 px either way).

**Guard.** The two F5 cases green; the existing `ConfigSnapshotBehaviorTest` cap cases restated
for a wide key.

### F6. Max Distance on keys that cannot start a word (Low)

`distance <= maxDistance` (706) applies to every key. For Backspace, Shift, Enter and the
bottom-row keys nothing lies beyond the boundary except the key's own tap, so a longer flick
types the key: at Max Distance 50 % a 150 px delete-word flick types Backspace (114 px cap on a
1.5-wide key); at the default the cap is 321 px. The description speaks of words only.
`f6_maxDistance50_backspaceDeleteWordFlick`.

**Proposed fix.** Skip the upper bound when the gesture cannot be a word (`!canSwipeType`), as
"short swipes only" already does (`shortSwipesOnly || distance <= maxDistance`). Trade-off: a
long drag off Backspace then deletes a word instead of a character; a drag off Enter runs its
subkey instead of sending. Both are closer to what the direction says.

**Guard.** The F6 case green; `backspaceFlick_*` controls unchanged.

### F4. Tap Duration Threshold (Low)

Read with section 5: in `GestureClassifier` the threshold cannot change a result. Its one live
use is the return-trip rescue (869). Consequences: the description ("Maximum duration for a tap
gesture. Higher = easier taps but may interfere with swipes") describes something the code does
not do; raising it only makes return-trip words fail (tap rate 0.13 % at 150 ms, 0.15 % at 300,
0.24 % at 500; "pop" 4 of 7 lost at 500); and at the default a return-trip word drawn in under
150 ms types its first letter. `f4_tapDuration500_returnTripWordIsAWord`,
`f4_defaultTapDuration_quickReturnTripWordIsAWord`.

**Proposed fix.** Replace the duration test in the rescue with a path test that a tap cannot
pass: at least two registered letters and a path of at least one key width (a tap's path is a
few px). Then either retire the setting or give it a real job. Trade-off: none found on the
corpus; needs the sloppy-tap cases of `PointersGestureRoutingTest` to stay green.

### F9. The hold radius is 15 raw px (Low)

`HOLD_STILLNESS_PX = 15f` (2934) and `TRACKPOINT_DEAD_ZONE = 15f` (2988) are raw px: 5.7 dp on a
1080 px phone at 420 dpi, 4.3 dp at 560 dpi, against a platform touch slop of 8 dp. The timer
fires once; a finger outside the radius at that instant gets nothing, for the rest of the press.
`f9_holdWithA20pxDriftOnA1440Phone_opensThePopover` (control: `f9_control_stillHold_opensThePopover`).
**Proposed fix:** express both in dp (8 dp, the platform slop) through the snapshot, with F7's
"farthest distance so far" as the measure. **Guard:** the F9 case; a density-parameterised pure
test.

### F8. Live configuration inside a gesture (Low)

ARC-072 gives every pointer one snapshot. Three readers are outside it:
`ImprovedSwipeGestureRecognizer` reads `swipe_min_distance`, `swipe_min_key_distance`,
`swipe_min_dwell_time`, `swipe_noise_threshold`, `swipe_high_velocity_threshold` and
`swipe_smoothing_window` through `Config.globalConfig()` on every sample;
`InputCoordinator.handleSwipeTyping` returns silently when the LIVE `swipe_typing_enabled` is
false (`InputCoordinator.kt:606`), so a swipe latched under the old snapshot types nothing if
the setting flips before the lift (turning on "short swipes only" does that).
`f8_recognizerThresholds_areFixedForTheGestureInFlight`. **Proposed fix:** add the six values to
`ConfigSnapshot` and hand the recognizer the owner's snapshot in `startSwipe`; have the
coordinator trust the gesture's verdict. **Guard:** the F8 case; `ConfigSnapshotRatchetTest`
extended to the recognizer file.

### F12. An empty slate (Low, read)

`Keyboard2View.onSwipeEnd` (1085-1114) calls the engine only when the recognizer is swipe typing
with keys; the touch layer already demotes non-candidates to a tap (622-628), so that side is
closed except for a latched pointer (429-435), which is a candidate by construction. Downstream,
`SuggestionHandler.kt:1311-1315` handles `predictions.isNullOrEmpty()` by clearing the bar. The
routing itself never dead-ends (CTC falls back to geometric for an unsupported language, a
missing model or lexicon, an incomplete layout and a failed decode: `InputCoordinator.kt:876-971`,
`SwipeEngineRouterTest`), so an empty slate means both engines found no word for the path. The
user gets nothing: not the first letter (its key-down was deferred and is never sent), not the
raw keys, no message. Also silent: the early returns at `InputCoordinator.kt:592, 606, 770-775,
891-896` (closed coordinator, no keyboard or geometry, an empty path). How often the engines
return nothing was not measured here; `docs/eval/2026-11-24-swipe-preprocessing-settings.md`
is the place such a count belongs.

**Proposed fix.** On an empty slate show the bar's temporary message ("No word found") and
offer the traced letters as the only suggestion, or type the starting letter as the tap route
would. The maintainer chooses; silence is the one wrong answer. **Guard:** a handler JVM test
for the empty slate (none exists).

### F13. `MotionEvent` history is not read (Low, read)

`Keyboard2View.onTouch` handles `ACTION_MOVE` with `getX/getY` only (1714-1717). Android batches
touch samples to the display frame, so a 240 Hz digitizer on a 120 Hz display delivers half its
samples as history, and after a main-thread stall the missed samples arrive as history of one
event. They are dropped: the path cuts corners, a key crossed during the stall never registers,
and bend is under-measured. The recognizer also drops a sample handled in the same millisecond
as the previous one (`timeSinceLastPoint <= 0`). **Proposed fix:** feed
`getHistoricalX/Y/EventTime` to `onSwipeMove` for the owner pointer (path collection only), and
key the duplicate test on event time. **Guard:** an instrumented test that injects a batched
`MotionEvent`; not runnable on the JVM harness.

## 5. The new thresholds (bend 0.30, overshoot 0.60)

Model, real traces, shape thresholds varied (subkey outcomes of 98,695 words):

| bend / overshoot | Default layout | "the" as a subkey | SwiftKey-style |
|---|---|---|---|
| 0.20 / 0.40 | 0.01 % | 3 | 0.05 % |
| **0.30 / 0.60 (shipped)** | 0.02 % | 5 | 0.05 % |
| 0.40 / 0.80 | 0.03 % | 12 | 0.05 % |
| off | 0.17 % | 61 | 0.19 % |

- The shipped values sit on a plateau: halving or raising them by a third moves 0.01 points.
- They do nothing for F2: a two-letter stroke has no bend at any threshold.
- Interactions found:
  - **Short gestures off** removes the shape route with the rest of the block (F1).
  - **Small chords.** The ratios divide by the chord, and the short-swipe minimum is the
    smallest chord that reaches the test. With `swipe_dist` at 5 the minimum is 17 px (F5), so a
    two-key gesture released 20 px from its start is "word-shaped" at 6 px of sideways
    movement. With the default minimum (54 px) the bend needed is 16 px.
  - **A hook is measured against the chord, not the stroke.** A flick that goes out 100 px and
    comes back 38 px has overshoot 0.61 and is a word if it registered a second letter. The
    previous audit's "33 % hook, 3.8 % lost" is the same effect.
  - **The UP position** (fix D) is the chord's end, but `pathShape` reads the recognizer's raw
    path, which has no UP sample: a lift far from the last MOVE shortens or lengthens the chord
    without adding a path point. No wrong outcome was constructed from this.
- `GestureClassifier`: SWIPE needs `hasLeftStartingKey` and (path >= half a key width or
  duration > tap threshold). `hasLeftStartingKey` means a displacement over 50 % of the key
  diagonal at the least (96 px), so the path is always over half a key width (54 px) and the
  duration term never decides. A non-owner pointer has no path and could reach the duration
  term, but it is demoted to TAP regardless (623). The classifier reduces to
  `hasLeftStartingKey`.

## 6. Engines returning nothing

See F12 (empty slate), F11 (superseded decode), F10 (password field) and F8 (live
`swipe_typing_enabled`). In all four the user gets no text and no message. Dictation running
is a fifth, deliberate case (`SuggestionHandler.kt:1295-1299`: "SWIPE dropped: dictation is
running").

## 7. Sweep results

`python3 scripts/swipe_settings_sweep.py 0` (all rows; about 15 minutes on this box under
load), `... hold`, `... options`. 98,695 real word swipes of two or more letters that start on
a letter; 1080 px wide, 27 % height (keys 108 x 160 px) unless the row says otherwise. Word =
any word route; tap = first letter typed; the rest to 100 % is subkeys.

| Setting | Value | Word | Latched mid-move | Tap | Subkey |
|---|---|---|---|---|---|
| defaults | | 99.86 % | 89.33 % | 0.13 % | 0.02 % |
| `short_gestures_enabled` | off | 97.17 % | 89.33 % | 2.83 % | 0 |
| | off, max 50 / 100 / 200 % | 99.81 / 98.53 / 92.36 % | 99.80 / 97.91 / 74.82 % | 0.19 / 1.47 / 7.64 % | 0 |
| `short_gesture_max_distance` | 50 / 75 / 100 % | 99.87 / 99.86 / 99.86 % | 99.80 / 99.39 / 97.91 % | 0.13 % | 0.00 / 0.00 / 0.01 % |
| | 120 / 141 / 170 / 200 % | 99.86 / 99.86 / 99.85 / 99.85 % | 94.57 / 89.33 / 83.18 / 74.82 % | 0.13 / 0.13 / 0.12 / 0.12 % | 0.01 / 0.02 / 0.02 / 0.03 % |
| `short_gesture_min_distance` | 10 / 28 / 41 / 60 / 95 % | 99.86 / 99.86 / 99.85 / 99.84 / 99.84 % | 89.33 % | 0.12 / 0.13 / 0.14 / 0.14 / 0.14 % | 0.02 % |
| `swipe_dist` | 5 / 10 / 15 / 23 / 35 / 50 | 99.86 % | 89.33 % | 0.12-0.13 % | 0.02 % |
| `swipe_min_distance` (px) | 20 / 30 / 72 / 80 / 100 | 99.86 / 99.86 / 99.86 / 99.85 / 99.81 % | 89.33 % | 0.12 / 0.12 / 0.13 / 0.14 / 0.18 % | 0.02 % |
| | 150 / 300 (import only) | 99.45 / 98.11 % | 89.33 / 89.14 % | 0.52 / 1.80 % | 0.03 / 0.09 % |
| `swipe_min_key_distance` (px) | 15 / 40 / 60 / 80 | 99.86 / 99.86 / 99.86 / 99.84 % | 89.33 % | 0.13 / 0.13 / 0.13 / 0.14 % | 0.02 % |
| `tap_duration_threshold` (ms) | 50 / 150 / 300 / 500 | 99.86 / 99.86 / 99.83 / 99.75 % | 89.33 % | 0.13 / 0.13 / 0.15 / 0.24 % | 0.02 % |
| `swipe_noise_threshold` (px) | 0.5 / 1.26 / 5 / 10 | 99.86 / 99.86 / 99.85 / 99.85 % | 89.33 % | 0.12 / 0.13 / 0.13 / 0.13 % | 0.02 % |
| Sensitivity preset | Low (80 px, 60 px) / High (30 px, 15 px); dwell not modelled | 99.85 / 99.86 % | 89.33 % | 0.14 / 0.12 % | 0.02 % |
| Geometry | 720 px phone (72 x 107) | 99.78 % | 89.30 % | 0.20 % | 0.02 % |
| | height 20 % / 35 % / 45 % | 99.86 / 99.86 / 99.83 % | 92.61 / 86.98 / 83.10 % | 0.13 / 0.13 / 0.14 % | 0.01 / 0.02 / 0.03 % |
| | 1440 px phone (144 x 213) | 99.86 % | 89.35 % | 0.12 % | 0.02 % |
| | 70 % wide keyboard (76 x 160) | 99.80 % | 85.75 % | 0.18 % | 0.02 % |
| | landscape (234 x 137) | 99.86 % | 93.56 % | 0.12 % | 0.02 % |
| | number row (108 x 128) | 99.86 % | 91.76 % | 0.13 % | 0.01 % |
| Speed | time x 0.35 / 0.5 / 1 / 2 / 3 | 99.66 / 99.83 / 99.86 / 99.86 / 99.85 % | 89.14-89.33 % | 0.32 / 0.16 / 0.13 / 0.13 / 0.13 % | 0.02 % |
| Layout | SwiftKey-style, 27 % / 35 % | 99.82 / 99.82 % | 89.33 / 86.98 % | 0.12 / 0.13 % | 0.05 / 0.05 % ("see" 22 / 31 of 43) |

Long-press timer against the same swipes (`hold`; popover on hold is on by default):

| `longpress_timeout` | Finger had not moved 15 px yet | Finger back within 15 px of the start, not latched |
|---|---|---|
| 200 ms (slider minimum) | 720 (0.728 %) | 24 |
| 400 ms | 110 (0.111 %) | 40 |
| 600 ms (default) | 39 (0.039 %) | 29 |
| 1000 ms | 9 | 6 |

Reading the sweep: word swipes are insensitive to every setting except three, **short gestures
off, `swipe_min_distance` far above its slider, and a short long-press timeout**. The other
settings act on taps and deliberate flicks, for which no recorded corpus exists; their cases
are in section 3.

## 8. Settings adherence

"Live" = takes effect at the next touch-down with no restart: a preference write reaches
`ConfigurationManager.onSharedPreferenceChanged` (`ConfigurationManager.kt:130`, registered at
`CleverKeysService.kt:537`), which calls `Config.refresh` and publishes a new `ConfigSnapshot`
(`Config.kt:1916`); `Pointers` captures the snapshot per pointer at `onTouchDown` (1035). Every
key below is exported by the backup (`BackupRestoreManager.kt:860-899`; none is in
`INTERNAL_KEYS`) and imported through `SettingsValidation.validate`, which SKIPS an out-of-range
value and never clamps. Every UI default, field initialiser and read fallback uses the same
`Defaults` constant (`DefaultsSingleDefinitionDriftTest`, `ConfigDefaultsTest`).

Reader lines are `Pointers.kt` unless a file is named.

| Setting (key) | Reader(s) | Honoured on every path? | Test that pins it | Gap |
|---|---|---|---|---|
| `swipe_typing_enabled` | snapshot: 429, 551, 557, 997, 1045, 1075, 1092, 1462; `Keyboard2View.kt:953`; live: `InputCoordinator.kt:606` | Yes in the touch layer. Overridden to false by short swipes only (`Config.kt:1819`), nothing else | `PointersShortSwipesOnlyTest`, `PointersGestureRoutingTest.longGesture_swipeTypingDisabled_fallsBackToTap`, `ReleaseClaimGestureModesTest` | Live read at the swipe's end (F8). No override in password fields (F10) |
| `swipe_on_password_fields` | live: `SuggestionHandler.kt:1304`; `CleverKeysService.kt:1139` (bar, at field start only) | **No**: the touch layer never sees it | `PipelineCharacterizationTest.oracle_swipe_passwordField_suppressedWhenNotOptedIn`, `GeometricSwipeOracleTest.oracle_geo_passwordField_suppressed` | F10. Continuous swipe is blocked in password fields even with the opt-in (`Keyboard2View.kt:962`) |
| `short_gestures_enabled` | snapshot: 553, 679, 1045, 1277, 1304, 1464 | **No**: off also removes two word routes, and the boundary still applies | `ShortSwipeGestureTest.testShortGesturesEnabledSetting`, `ReleaseClaimGestureModesTest` | F1. **Description is wrong** (S1): "Recognize short swipes for quick words (it, is, at, etc.)"; the switch enables subkey and custom-mapping swipes |
| `short_swipes_only` | `Config.kt:1817-1819`; snapshot: 551, 678, 706, 842, 997, 1502, 2085 | Yes | `PointersShortSwipesOnlyTest` (10), `PointersEventSubkeyWordSwipeTest` | None found |
| `short_gesture_min_distance` (% of key diagonal, 10-60, default 28) | `Config.kt:1812` unclamped; `ConfigSnapshot.shortGestureMinDistancePx`; 477, 518, 689, 1578, 2048, 2085 | **No**: capped by `swipe_dist_px x 0.8` on every key | `ConfigSnapshotBehaviorTest` (cap cases), `PointersShortSwipesOnlyTest`, `ShortSwipeGestureTest` | F5. Import accepts 10-95, slider shows 10-60, read is unclamped. Hidden while short gestures are off but still used as the nav/Backspace tap threshold (477, 518) |
| `short_gesture_max_distance` (% of key diagonal, 50-200, default 141) | `Config.kt:1813` unclamped; 695, 1338 | Yes, and on more paths than the label says | `ConfigSnapshotBehaviorTest`, `PointersGestureRoutingTest` (overshoot, long swipe), `ShortSwipeGestureTest` | Governs words while hidden (F1); caps non-letter keys (F6); measured from the touch-down point, not the key ("leaving the key" in the specs). Min above max not prevented (S5) |
| `swipe_dist` (string 5-30, default 23) | `Config.kt:1605-1606`: value / 25 x (screen short side / 10) x dpi ratio, unclamped; snapshot `swipe_dist_px`: 1407; `ConfigSnapshot` cap | Yes for the eager slider/Event threshold | `ConfigDefaultsTest`, `ConfigSnapshotBehaviorTest`, `PointersEventSubkeyWordSwipeTest` | F5 (caps every key, description says wide keys). Scales with the SCREEN, not the keyboard width. Manhattan distance. Import: any decimal string, no range. No test of the formula |
| `slider_sensitivity` (1-100 %) | `Config.kt:1610-1615` clamped; snapshot `slide_step_px`: 2642, 2647 | Yes | `PointersSliderTest`, `SettingsRangeDriftTest.sliderSensitivityFloor_isAboveZero` | Higher = larger step = slower cursor: "sensitivity" runs backwards (S2). Import regex only |
| `slider_speed_smoothing`, `slider_speed_max` | `Config.kt:1857-1858` unclamped; snapshot: 2677-2678 | Yes | `PointersSliderTest` | **Description contradicts the code** (S2): higher smoothing value = LESS smoothing (`speed += (instant - speed) x value`). Unchecked on import (S6) |
| `tap_duration_threshold` (50-500 ms) | `Config.kt:1839` clamped; snapshot: `GestureClassifier.kt` (dead), 869 | Read everywhere it is named, decides nowhere it claims | `ConfigSnapshotBehaviorTest`, `GestureClassifierTest` (14), `IntegerSettingRangeClampTest` | F4, **description is wrong** (S1) |
| `longpress_timeout` (200-1000 ms, default 600) | `Config.kt:1627` **unclamped**; snapshot: 1715 | Yes | `ConfigDefaultsTest` (default only) | Slider 200-1000, import 50-2000, read unclamped. A short timeout turns slow-starting word swipes into holds (section 7). No behaviour test |
| `longpress_interval` (25-200 ms) | `Config.kt:1628-1629` clamped; snapshot: 2140 | Key repeat only | `SettingsRangeDriftTest`, `ConfigDefaultsTest` | TrackPoint and selection-delete repeats use hard-coded 30-200 ms |
| `keyrepeat_enabled`, `keyrepeat_backspace_only` | snapshot: 1080, 1083, 2028, 2046, 2130 | Yes | `KeyRepeatLogicTest` (20), `ReleaseClaimGestureModesTest` | Key repeat off also turns off TrackPoint, Backspace selection-delete and the deferred key-down of nav keys and Backspace; the description does not say so (S3). F7a, F7c with backspace-only off |
| `lock_double_tap` | snapshot: 2165, 2417 | Yes | `ModifierLongPressLockTest`, `HeldModifierCarryTest` | The 400 ms window is hard-coded |
| `circle_sensitivity` (1-5) | `Config.kt:1701`; snapshot; `gesture/Gesture.kt:75` | **Dead**: `changed_direction` has no caller in `src/main` | `ConfigSnapshotBehaviorTest`, `GestureTest` (they call the dead function) | The slider changes nothing (S4). Remove the control or the code |
| `swipe_min_distance` (px, 20-100, default 72) | `Config.kt:1853` unclamped; **live** in the recognizer | Yes | `ConfigDefaultsTest`, `SwipeSensitivityPresetsTest` | F3 (raw px), F8 (live), unchecked on import (S6) |
| `swipe_min_key_distance` (px, 15-80) | `Config.kt:1854` unclamped; live; `SwipeKeyRegistrar` gate 4 | Yes | `SwipeKeyRegistrarTest` | Raw px; live; unchecked on import. It is travel from the last registration point, not "distance between keys" |
| `swipe_min_dwell_time` (0-50 ms) | `Config.kt:1849` clamped; live; gate 2 | Yes | `SwipeKeyRegistrarTest`, `IntegerSettingRangeClampTest` | Applies only above the velocity threshold; live |
| `swipe_noise_threshold` (px, 0.5-10) | `Config.kt:1851` unclamped; live; `addPoint` | Yes | `SliderStepsTest.theNoiseSliderOffersItsDefault` | Raw px; live; unchecked on import |
| `swipe_high_velocity_threshold` (px/s, 200-2000) | `Config.kt:1852` unclamped; live; gate 2 | Yes | `SwipeKeyRegistrarTest` | Raw px/s; live; unchecked on import |
| `swipe_smoothing_window` (1-7) | `Config.kt:1891` clamped; live in the recognizer | Geometric engine and the trail only | `SettingsRangeDriftTest`, `SwipeCtcRawTraceTest` | "Applies to both swipe engines" is wrong: CTC decodes the unsmoothed trace (S1) |
| Sensitivity preset | writes the three keys above (`SettingsResetPresets.kt:48-76`) | Yes | `SwipeSensitivityPresetsTest` | Low sets a 60 px key distance and a 30 ms dwell in raw px |
| `finger_occlusion_offset` (-25..25 % of a row) | `Config.kt:1808` clamped; engines only | Yes (decoding, not classification) | `FingerOcclusionTest` | None found |
| `swipe_engine_mode` (ctc / geometric) | live: `InputCoordinator.kt:625`; snapshot: `Keyboard2View.kt:968` | Yes; any unknown value is CTC; CTC falls back to geometric silently | `SwipeEngineRouterTest` (11), `InputCoordinatorEngineInputTest` | The fallback is shown in Settings only. Import: any non-empty string |
| `continuous_swipe_enabled` | snapshot: `Keyboard2View.kt:953, 981` | Yes | `Keyboard2ViewContinuousLifecycleTest` (11) | 280 ms dwell hard-coded; a second finger cancels the session |
| `subkey_popover_enabled`, neutral width / height (20-150 %) | `Config.kt:1821-1825` clamped; snapshot: 2090, 2235 | Yes | `PointersSubkeyPopoverTest`, `IntegerSettingRangeClampTest` | F7b, F9 (the 15 px radius) |
| `selection_delete_mode`, `_step_dp`, `_vertical_threshold`, `_vertical_speed` | `Config.kt:1828-1836`; snapshot: 1389, 1776, 1835, 1844, 1879, 1881 | Yes | `PointersFollowFingerSelectionTest` (8), `ReleaseClaimGestureModesTest` | `vertical_speed` is an unclamped divisor, unchecked on import: a 0 from a backup makes the vertical repeat delay infinite (read, not run). "Key height" is diagonal x 0.7 |
| `swipe_trail_*` | snapshot: `Keyboard2View.kt` draw | Visual only; no effect on classification | `SwipeTrailDrawOpsTest` | Width, glow and effect unchecked on import; glow is drawn at half the labelled dp |
| `keyboard_height*` (20-60 %) | `KeyboardHeightPrefs.percent` clamped | Yes; changes the diagonal behind every %-of-key threshold | `KeyboardHeightPrefsTest`, `KeyboardHeightOrientationDriftTest` | Raw-px thresholds do not follow it (F3, F9) |
| Margins, key gaps, `number_row` | `Config.kt:1599-1659`, clamped | Yes | `MarginPercentPolicyTest` | `swipe_dist_px` does not follow a narrowed keyboard |
| Custom short-swipe mappings | file `short_swipe_customizations.json`; 766, 796, 1205 | Yes; after the shape test for word candidates | `PointersShortSwipeCustomOverrideTest`, `ShortSwipeImportSemanticsTest`, `ShortWordSubkeyRouteTest` (custom cases) | A cardinal mapping on a letter has F2's exposure for straight two-letter words (by decision, 2026-12-10) |
| `ctc_beam_width`, `geo_*`, `swipe_final_autocorrect_enabled`, `swipe_context_rescoring` | engines and `SuggestionHandler` | Decoding only | `SettingsRangeDriftTest`, `FingerOcclusionTest`, pipeline tests | `geo_settings_intro` still says "in Hybrid mode"; two `geo_*` floats unchecked on import (clamped at use) |

### Settings findings

- **S1. Descriptions that say something the code does not do.** `gesture_enable_short_desc`
  (quick words), `gesture_tap_duration_desc` (F4), `gesture_touch_smoothing_desc` ("both swipe
  engines"), `gesture_max_distance_desc` (says nothing of non-letter keys or of applying while
  hidden), `input_swipe_distance_threshold_desc` ("wide keys"), `gesture_min_key_distance_desc`.
- **S2. Descriptions that run backwards.** `gesture_speed_smoothing_desc`: "Higher is smoother
  but less responsive"; the code is the opposite. `slider_sensitivity`: higher is slower.
- **S3. Key Repeat off silently disables** TrackPoint, Backspace selection-delete and the
  deferred key-down of nav keys and Backspace.
- **S4. `circle_sensitivity` is dead.**
- **S5. Min above max.** Min Distance up to 60 % and Max Distance down to 50 % are independent
  sliders (only the calibration screen couples them). On a letter key the cap usually hides it
  (79 px against 96 px); with `swipe_dist` 30 it does not, and on any key whose capped minimum
  exceeds the maximum no short swipe can match. Nothing tells the user.
- **S6. Unchecked imports, unclamped reads.** `validateFloat` ends in `else -> true`
  (`backup/SettingsValidation.kt:531`): `swipe_min_distance`, `swipe_min_key_distance`,
  `swipe_noise_threshold`, `swipe_high_velocity_threshold`, `slider_speed_smoothing`,
  `slider_speed_max`, `selection_delete_vertical_speed`, `swipe_trail_width`,
  `swipe_trail_glow_radius` are imported at any value and read with no clamp. `swipe_dist`
  accepts any decimal string; 0 fires the eager slider/Event check on the first move.
  `longpress_timeout` is read unclamped. A negative `swipe_min_distance` makes every two-key
  touch a word candidate; 300 costs 1.8 % of word swipes (section 7).
- **S7. Raw-px settings and constants** (F3, F9): the four recognizer thresholds, the two 15 px
  constants, the 15 px path-simplification epsilon in the recognizer.
- **S8. Screen-scaled, not key-scaled:** `swipe_dist_px` and `slide_step_px`.
- **S9. No test pins** the `swipe_dist` formula, `longpress_timeout` behaviour, min above max,
  non-default `selection_delete_vertical_speed`, the empty slate, or any setting's effect on
  the word routes other than the defaults (`ShortWordSubkeyRouteTest` runs the defaults only).

### Hard-coded gesture constants

| Constant | Value | Unit | Where | Should follow |
|---|---|---|---|---|
| `HOLD_STILLNESS_PX` | 15 | raw px | `Pointers.kt:2934` | dp (F9) |
| `TRACKPOINT_DEAD_ZONE`, `TRACKPOINT_MOVEMENT_THRESHOLD` | 15 | raw px | `Pointers.kt:2985-2988` | dp |
| TrackPoint delays | 50 / 30 / 200 ms | ms | `Pointers.kt:2991-2997` | fine as constants; documented as not `longpress_interval` |
| `DOUBLE_TAP_LOCK_MS` | 400 | ms | `Pointers.kt:2969` | constant |
| Short-swipe minimum cap | x 0.8 of `swipe_dist_px` | ratio | `ConfigSnapshot.shortGestureMinDistancePx` | wide keys only (F5) |
| Classifier distance | key width / 2 | % of key | `gesture/GestureClassifier.kt` | dead (section 5) |
| Return-trip rescue | displacement < path / 2 | ratio | `Pointers.kt:870` | constant |
| `WORD_BEND_RATIO`, `WORD_OVERSHOOT_RATIO` | 0.30, 0.60 | of chord | `gesture/ShortSwipeShape.kt` | constant (section 5) |
| `MAX_POINT_INTERVAL_MS` | 500 | ms | recognizer | constant |
| Duplicate window | 5 keys | keys | `gesture/SwipeKeyRegistrar.kt` | constant |
| Path simplification epsilon | 15 | raw px | recognizer `endSwipe` | % of key |
| Eager subkey metric | `abs(dx) + abs(dy)` | Manhattan | `Pointers.kt:1405` | Euclidean, as every other threshold |
| Edge adjust | -400 when `y == 0` | raw px | `Pointers.kt:1402` | constant |
| Continuous swipe dwell | 280 | ms | `gesture/ContinuousSwipe.kt` | constant |

## 9. Reproducing

```bash
# real code: 20 cases, the red ones are the findings (opt-in; no runner list)
GRADLE_GUARD_XMX=1536m GRADLE_GUARD_METASPACE=384m scripts/gradle-guard.sh runMockTests \
  -PtestClass=SwipeRobustnessRepro

# model tables of section 7 (all rows; `30000` for the first 30,000)
python3 scripts/swipe_settings_sweep.py 0
python3 scripts/swipe_settings_sweep.py hold      # long-press timer against real swipes
python3 scripts/swipe_settings_sweep.py options   # F2's two candidate rules, words and synthetic flicks
```

Files: `src/test/kotlin/tribixbite/cleverkeys/gesture/SwipeRobustnessRepro.kt` (registered in
`TestRunnerListDriftTest.optInTools`), `scripts/swipe_settings_sweep.py`,
`scripts/short_swipe_route_model.py` (two new parameters, defaults unchanged), this document.

## 10. Limits and open questions

- No phone was used. F10, F11, F12 and F13 are read from the source and have no run behind
  them; F10 and F11 are the first two to confirm on a device.
- Every flick number is synthetic. The F2 rules and the F6 and F9 proposals change what a
  deliberate flick or hold does; a few dozen recorded real flicks and holds should come first.
- The model has no long-press timer, second finger, dwell preset or engine. The sweep's speed
  rows scale time only; a real fast swiper also cuts corners.
- The FUTO corpus has 43 "see", 46 "we" and 1 "pool"; per-word rates for rare words are
  indicative.
- How often the engines return an empty slate (F12) and how long cold decodes take on the test
  phones (F11) were not measured.
- Settings rows marked from the read-only pass were spot-checked, not each re-derived; the line
  numbers are for `e2a233a6d`.
- Not examined: the continuous-swipe session beyond its start conditions, TalkBack routes,
  and the emoji / clipboard / GIF panes' own touch handling.

## 11. Fixes landed (2026-12-10)

Branch `agent/fix-swipe-settings` from `9a2ec06e2`, one commit per fix. The opt-in
`SwipeRobustnessRepro` became the registered mock-tier guard `SwipeRobustnessTest`; each
finding's case moved in with its fix, plus deliberate-flick controls (short, straight, bowed,
hooked, overshooting, Backspace, SwiftKey-style north). Fail-first: the repro's 16 red cases on
the unfixed tree (baseline run) and, for F10/F11/F12, the new coordinator and handler tests run
in a worktree at the base (6 of 8 red, 2 controls green); messages are in each commit body.

| # | Status | Commit | Change | Guard |
|---|---|---|---|---|
| F1 | fixed | `afabd6b96` | short gestures off: the short/long boundary is the short-swipe minimum; Min Distance shown in both states | `f1_*` (3) |
| F2 | **open** | `461cbb515` | containment measured, not routed on (section 12); measure logged in debug builds | `f2_*`, `ShortSwipeContainmentTest` |
| F3 | fixed | `e4e6fee85` | `swipe_min_distance_percent` (% of a one-unit key's width, default 67); Config v7 migration and import conversion through the 108 px reference key | `f3_*` (3), `SwipeMinDistanceTest`, import case |
| F4 | fixed | `1a0820e24` | return-trip rescue by path (two letters, a key width of path, ends near its start); Tap Duration retitled to what it still does | `f4_*` (2) |
| F5 | fixed | `ec0eb27a9` (+ `cd3b0543e`) | the `swipe_dist_px` x 0.8 cap only on keys wider than one unit, never below a one-unit key's minimum | `f5_*` (3), `ConfigSnapshotBehaviorTest` |
| F6 | fixed, refined | `9f09ff0b3`, `98878a6e6` | non-character keys use the DEFAULT 141 % boundary whatever the slider says (not "no bound": real word traces starting on Backspace would delete a word, and letters with swipe typing off keep the #83 pin) | `f6_*` (3) |
| F7 | fixed | `e29a461eb` | a hold = within the stillness radius for the whole timeout (`Pointer.farthestFromDown`), every key; Backspace and TrackPoint keep their rules | `f7*` (5) |
| F8 | fixed | `f515dc89d`, `e29325242` | `RecognizerThresholds` fixed per gesture from the owner's snapshot; coordinator trusts the gesture | `f8_*` (2), coordinator case |
| F9 | fixed | `d0b8f2082` | hold radius 8 dp (`Config.HOLD_STILLNESS_DP`) via the snapshot; TrackPoint dead zone left in raw px | `f9_*` (2) |
| F10 | fixed | `554ebcebf` | snapshot swipe typing off in a password field without the opt-in; coordinator and handler type the first letter; the two oracles assert the new intent | `f10_*`, `InputCoordinatorSwipeOrderTest`, `SwipeResultFeedbackTest` |
| F11 | fixed | `c10779633` (+ `576850137`) | decodes queue, `SwipeCommitOrder` commits in swipe order, nothing dropped for being late (10 s stale limit) | `InputCoordinatorSwipeOrderTest`, `SwipeCommitOrderTest`, restated M16 tests |
| F12 | fixed | `bbf88d2ec` | empty slate: bar message "No word found for that swipe" (not the first letter: the gesture was a word attempt, and in blind fields a letter goes straight to the other side) | `SwipeResultFeedbackTest` |
| F13 | fixed | `52f8766c4` | MotionEvent history feeds the owner's path with per-sample times on the path clock | `f13_*` (2); `Keyboard2View` unpacking untested |
| S1-S3 | fixed | `bcf27c46e` (+ F1, F3, F4, F6 commits) | descriptions rewritten in English; TODO for translators in `values/strings.xml` | none (text) |
| S4 | fixed | `d6efe12f9` | `circle_sensitivity` removed (slider, pref, snapshot field, dead `changed_direction`); old backups drop it as deprecated | import case |
| S5 | fixed | `9aed9c54d` | min <= max on read and in the sliders | `GestureSettingsImportRangesTest` |
| S6 | fixed | `9aed9c54d` | eight float ranges (slider = import = read clamp), `swipe_dist` 1..50, `longpress_timeout` read clamp | `GestureSettingsImportRangesTest` |
| S7/S8 | left | | `swipe_min_key_distance`, the noise threshold, the TrackPoint constants and the path-simplification epsilon stay raw px; `swipe_dist_px`/`slide_step_px` stay screen-scaled | |

Behaviour changes worth knowing: with short gestures off, a tap that slides past the
short-swipe minimum across two letters is a word (F1, as proposed); a finger that wiggles and
then holds gets no popover or repeat (F7); the later of two quick words waits for the earlier
decode (F11); Space Bar Slider "Sensitivity" is now "Step" (S2, the value's meaning unchanged).

## 12. F2 follow-up: the maintainer's premise and the path-containment rule (2026-12-10)

Maintainer, on F2: "this shouldn't be possible the maximum short swipe config setting is 200%
which would be middle of b to middle of y but default max is about 140% … NE sure move them
but wouldn't it cause the same problems for 'hi' 'no' 'aw' 'see' etc? maybe we need a mechanism
that restricts short swipes to swipes where >50% of the path must be within the subkey parent?"
Moving the SwiftKey-style symbols to NE was not done (it moves the problem to other words).

### What Max Distance measures

`short_gesture_max_distance` is a percentage of the starting key's DIAGONAL
(`Keyboard2View.getKeyHypotenuse`), measured from the touch-down point, not from the key's
edge. Centre-to-centre distances, as a percentage of that diagonal:

| Phone | Key w x h | Diagonal | 141 % (default) | 200 % (slider top) | "see" (s to e) | "by" (b to y) | "we" (w to e) |
|---|---|---|---|---|---|---|---|
| 1080 x 2340, height 27 % (the model) | 108 x 160 | 193 | 272 px = 2.5 key widths = 1.7 rows | 386 px = 3.6 widths = 2.4 rows | 168 px (87 %) | 324 px (168 %) | 108 px (55 %) |
| Pixel 8 Pro as measured | 99 x 154 | 183 | 258 px = 2.6 widths = 1.7 rows | 366 px = 3.7 widths = 2.4 rows | 161 px (88 %) | 311 px (170 %) | 99 px (54 %) |
| 1440 x 3120, 27 % | 144 x 213 | 257 | 362 px = 2.5 widths = 1.7 rows | 514 px = 3.6 widths = 2.4 rows | 224 px (87 %) | 432 px (168 %) | 144 px (56 %) |
| 720 x 1600, 27 % | 72 x 107 | 128 | 181 px = 2.5 widths = 1.7 rows | 257 px = 3.6 widths = 2.4 rows | 112 px (87 %) | 217 px (168 %) | 72 px (55 %) |
| 1080 x 2340, height 35 % | 108 x 207 | 233 | 329 px = 3.0 widths = 1.6 rows | 466 px = 4.3 widths = 2.3 rows | 213 px (91 %) | 417 px (178 %) | 108 px (46 %) |
| landscape 2340 x 1080 | 234 x 137 | 271 | 382 px = 1.6 widths = 2.8 rows | 542 px = 2.3 widths = 4.0 rows | 180 px (66 %) | 297 px (109 %) | 234 px (86 %) |

So the premise is right for "by" centre to centre (168 %, beyond the 141 % default) and wrong
for "see": a neighbour one row up is 87 % of the diagonal, a same-row neighbour 55 %. Every
two-letter neighbour word fits under the default; "see" would still fit at a Max Distance of
90 %. Real "by" swipes are shorter than centre to centre: the 15 that typed `:` had chords of
151 to 272 px (start high on `b`, end low on `y`). The 22 "see" swipes that typed `#` had chords
of 136 to 264 px, 9 to 22 degrees off North, all straight.

### The containment rule, measured

Implemented in the route model (`route(..., contain=…, contain_margin=…, probe=True)`,
`contained_share`) and the sweep (`python3 scripts/swipe_settings_sweep.py containment`).
Choices made:

- **By path length, not sample count.** Every segment of the path (touch-down point, accepted
  samples, release) is clipped to the key box (Liang-Barsky); share = inside length / path
  length. Length does not depend on the panel's sampling rate or on where the finger slowed
  down. By samples was also run; it is within one or two counts of length on words and a
  little kinder to flicks, never enough to change the conclusion.
- **Margins** of 0 to 0.5 key widths around the key were measured (a deliberate corner flick
  ends past the key edge). Where flicks lie, with no margin: 60-110 px corner flicks have a
  median of 74 % of their path inside the key (5th percentile 33 %); 110-170 px 43 % (21 %);
  170-260 px 28 % (13 %). North flicks on the SwiftKey-style layout: 91 %, 51 %, 33 %. Real word
  candidates that reach a subkey: median 16 % (default layout) and 18 % (SwiftKey-style), 95th
  percentile 37 % and 53 %.
- **Scope: word candidates only.** A gesture that registered one letter cannot become a word;
  the rule could only turn its subkey into a tap of its key. Applied to every gesture it would
  type Backspace for 569 of 1,440 Backspace flicks at 50 % (288 with a 0.2-key margin).

Real word swipes (98,695) ending as a subkey, and synthetic deliberate flicks keeping their
subkey (straight / bowed 15 % / hooked back 20 %; worst family of corner, SwiftKey north,
SwiftKey north-east and julow cardinal shortcuts), by policy:

| Policy (word candidates) | Default | SwiftKey-style ("see", "by") | julow | Flicks 60-170 px kept | Flicks 170-260 px kept |
|---|---|---|---|---|---|
| shape test only (shipped) | 16 | 52 (22, 15) | 943 | 99.3-99.9 % | 98.8-99.6 % |
| containment alone, 50 %, no margin | 10 | 21 | 289 | corner 62.1 %, north 75.4 % (110-170 px) | corner 35.5 %, north 51.0 % |
| shape + containment, 50 %, no margin | 9 | 19 (6, 1) | 282 | corner 61.3-89.9 %, north 74.7-92.2 % | corner 35.5 %, north 49.0-51.0 % |
| shape + containment, 50 %, 0.2-key margin | 14 | 28 (11, 3) | 575 | corner 87.7-99.9 %, north 88.8-99.6 % | 53.6-55.1 %, 65.1-65.3 % |
| shape + containment, 35 %, 0.3-key margin | 16 | 46 (21, 10) | 878 | 99.4-99.9 % (julow 98.3-98.5 %) | corner 92.1-95.2 %, north 91.7-91.9 %, julow 81.0-81.2 % |
| best setting losing at most 1 point of flicks up to 170 px AND up to 260 px (e.g. 25 %, 0.5-key margin) | 16 | 52 (22, 15) | 937 | unchanged | unchanged |

(full grid: `build/` output of the sweep's `containment` mode; tables of section 7 unchanged.)

Containment alone does not subsume the shape test: at the shares that keep flicks it leaves
26 to 51 of the 151 shape-rescued words as subkeys; to subsume it (40-50 %) it loses a quarter
or more of the 110-170 px flicks. Combined with the shape test the picture is the same, because
the flick cost is containment's.

**Decision: not wired as a routing rule.** A straight two-letter stroke and an overshooting
flick of the same length are the same stroke; containment separates them only by length, and
the "see"/"by" strokes that type a subkey are as long as the flicks they would have to be told
from (and as fast: "by" took 93 to 284 ms). At every setting that keeps deliberate flicks, it
rescues none of the 22 "see" and at most 3 of the 15 "by"; at the maintainer's 50 % it rescues 16
and 14 and loses a quarter to two thirds of flicks longer than one key. `ShortSwipeShape` stays
the only word rule in the short zone. The measure itself is in the app
(`ShortSwipeContainment.shareInside`) and debug builds log it with the shape measures on every
short swipe (`SHORT_SWIPE_SHAPE … inside=… inside+0.2key=…`), so a few dozen real flicks recorded
on a phone can set a threshold if their lengths turn out shorter than the synthetic ones; the
sweep's `containment` mode recomputes the tables from the same code. Duration does not
separate them either. F2 stays open for that recording; the guard pins the flicks a containment
threshold would have cost (`deliberateFlicks_swiftKeyStyle_*`, the overshooting corner flick).
