# Bench pilot: why CleverKeys lost swipe items the other keyboards got (2026-12-20)

Scope: the CleverKeys swipe misses of the cross-keyboard bench pilot
([`2026-12-2x-keyboard-bench.md`](2026-12-2x-keyboard-bench.md), Note10+, CleverKeys 2.0.0
versionCode 200002 = the rc.2 release, 6 items per set). Every injected gesture was replayed through
the shipped decoders on the JVM: `KbBenchPilotReplayTest` (pure tier, real ONNX encoder + trie beam
via `CtcReplayEngine`, geometric engine via `GeometricSwipeEngine`), reading the committed injector
scripts `2026-12-2x-keyboard-bench-data/note/raw/cleverkeys-{synth,replay}-*.inj`.

JVM totals on the pilot's gestures (CTC top 1 = target): synthetic 52/58 words, replayed 52/57.
`KbBenchPilotReplayTest` (registered in `pureTestClasses`, runs on CI from the committed data)
asserts floors one below these and the empty-commit fact below.

## Coordinate mapping (screen px → the decoder's frame)

From the bench screenshot `note/shots/kb-cleverkeys-s.jpg` (key edges) and the shipped dimensions,
not from the calibration file (see "Harness" below for why):

| Quantity | Value | Source |
|---|---|---|
| IME top | 1427 | host app's IME inset (`geometry-cleverkeys.json` `kb_top`) |
| suggestion bar | 105 px (40 dp × 2.625) | `PredictionViewSetup` |
| keyboard view top | 1532 | 1427 + 105 |
| `margin_top` | 7.875 px (3 dp) | `res/values/values.xml` |
| row height | 156 px | key tops 1545 / 1701 / 1856 / 2013 in the screenshot |
| letter cells x | 11.5 .. 1068.5 (key 105.7 px) | key edges 16..112 (q) .. 968..1064 (p), symmetric margins |

The CTC input is the letter-cell box normalised to [0,1], which on this board is exactly the golden
layout's frame (q at 0.05, a at 0.10, z at 0.20; rows at 1/6, 1/2, 5/6). The recognizer's sample
filter is applied as `ImprovedSwipeGestureRecognizer` does (1.26 px noise threshold, 500 ms gap
rule, the UP as the lift sample).

## Result per miss

JVM column = CTC top 1 (scores out of 1000) on the same gesture. "Reproduced" = the device's commit
is the JVM top 1.

| Item | Device | JVM CTC top (score) | Reproduced | Cause |
|---|---|---|---|---|
| synth `noon` | non | non 472, noon 141 | yes | decoder/lexicon: `non` 209 > `noon` 187 in `en_enhanced.json`, no double-letter cue |
| synth `food` | god | food 311, good 221, god 143 | no (near tie) | synthetic path (no slow-down at keys); device timing differs, see below |
| synth `very` | bet | by 230, vet 148, bet 141 | miss reproduced, word differs | synthetic path: fixed by a 20 ms hold per key |
| synth `good` | god | god 362, good 203 | yes | synthetic path: fixed by a 20 ms hold per key (40 ms at the doubled `o`) |
| synth `call` | cal | call 330, cal 327 | tie (3 points) | synthetic path: the doubled `l` has no cue; device timing tips it |
| synth `there` | the | the 390, there 159 | yes | synthetic path: fixed by a 20 ms hold per key |
| synth `you're` | Your | your 427, youre 164 | yes | decoder weakness (trailing letter after a frequent prefix word); needs an 80 ms hold |
| synth `I've` | I've (correct) | one 392, ive 239 | no | near tie on the device; 40 ms hold gives ive |
| replay `noon` | non | non 447, noon 261 | yes | lexicon (as above); FUTO, Gboard, HeliBoard: noon |
| replay `address` | area | area 540 | yes | human trace a→s→d→r→e→w→s→a (ends back on `a`); FUTO also typed `area` |
| replay `food` | did | did 390, dod 225, food 142 | yes | human trace starts on `d` (x 371, d/f boundary 386); FUTO also typed `did` |
| replay `you're` | Your | your 359, yow 187, youre 127 | yes | decoder weakness: the human trace runs y→o→u→r→e and on to `w`, still `your` |
| replay `I've` | (nothing) | one 507, ive 236 | — | **touch-layer bug**: the DOWN landed in the keyboard view's 3 dp top margin, no key, gesture dropped (fixed, below) |

Geometric engine on the same input (for reference; it is not the English engine): it gets
`noon`/`food`/`very`/`good`/`there`/`youre`/`ive` right on the synthetic paths and `noon`/`food`
on the human ones, but loses many human traces CTC gets (`you`→`yossi`, `to`→`rko`,
`said`→`saros`, `department`→`diameter`). No routing change is indicated.

### The empty commit (`I've`, replay) — real bug, fixed

The FUTO trace starts at FUTO y 0.004, the very top edge of the q-row. Mapped onto the Note it is
screen (878, 1536.7) = view y 4.7, inside the 7.875 px `margin_top` band above the first row.
`KeyboardGeometry.rowAt` returned null for `ty < marginTop`, so `Keyboard2View`'s ACTION_DOWN found
no key and never called `Pointers.onTouchDown`: the whole gesture was ignored. Any tap or swipe
starting in that 3 dp strip between the suggestion bar and the q-row did nothing. Fix: the band
belongs to the first row (`rowAt`: `0 ≤ ty < marginTop` → first row; TalkBack rects of the first row
start at 0 so they still equal the tappable area). `computeKeyRects` (the CTC/geometric layout frame)
is unchanged. Pins: `KeyboardGeometryTest.topMarginBandBelongsToTheFirstRow`,
`benchPilotIveDownInTheTopMarginStartsOnItsKey` (the bench DOWN, Note geometry; red before the fix).
With the fix the trace reaches the decoder, which reads `one` (JVM), so the item stays a miss, a
word instead of nothing.

The same class of dead strip exists at the left edge of rows without an `a` key
(`tx < marginLeft` → null; 11.5 px on the Note for the q- and z-rows). Not hit by the bench; left as
an open item.

### Synthetic paths: constant speed is unlike a finger

The bench's synthetic generator draws through jittered key centres at a speed that ramps up once
and stays at 2 key widths/100 ms until the last key: no slow-down at interior keys, and a doubled
letter is drawn exactly like a single one (`synth_trace` drops consecutive repeats). FUTO's
held-out traces (the 198 in `fixtures/replay_traces.jsonl`) slow to a median ~10 % of the trace's
median speed near interior keys and ~5 % near doubled-letter keys. CleverKeys' encoder is trained on
such human traces and reads letters from those slow-downs.

`KbBenchPilotReplayTest.syntheticHoldsDiagnostic` re-times the same synthetic gestures with a short
hold at every interior key (twice as long at a doubled letter):

| Hold per interior key | 0 ms | 20 ms | 40 ms | 80 ms |
|---|---|---|---|---|
| synth misses (of 58 words) | 6 (noon, very, good, there, ive, youre) | 3 (noon, ive, youre) | 2 (noon, youre) | 1 (noon) |
| words broken by the hold | — | 0 | 0 | 0 |

Even 20 ms is far faster than people move through keys. So `very`, `good`, `there` (and `call`,
`food` at the device's knife edge) are harness artefacts in the sense that a finger-like path does
not fail; they also show that CleverKeys depends on those cues more than Gboard, SwiftKey and
HeliBoard, which typed all of them on the cue-free paths (their decoders lean on a language model
and template matching, not on emissions learned from human timing).

### Real decoder / lexicon weaknesses (not fixed here)

1. **`noon` → `non`** on both the synthetic and the human trace: `en_enhanced.json` ranks `non`
   (209) above `noon` (187); `non` is mostly the tokenised prefix of `non-profit` etc. The human
   trace has its hold on `o` and still loses. Any change is a lexicon-frequency/ranking change and
   needs a pre-registered held-out gate (`.claude/skills/language-model-and-swipe-evals/SKILL.md`).
2. **`you're` → `your`** on both traces: `youre` enters the trie at 220 (contraction table) vs
   `your` 233, and the encoder's emission for the trailing `e` after `r` does not outweigh that
   (the human trace even continues to `w`). Same family as the final-letter drops in
   `2026-10-07-final-letter-drops.md` and `there` → `the`. Gboard, FUTO, HeliBoard and SwiftKey all
   typed `you're`.
3. **`I've` → `one`** (JVM, both traces): `one` 232 vs `ive` 217; the path i→v→e vs o→n→e differs
   only by one key column at the start and middle.

### Device vs JVM differences

`food` (synth: device `god`, JVM `food`), `very` (device `bet`, JVM `by`), `call` (tie) and synth
`I've` (device correct, JVM `one`) differ. All are near ties, and the release on the phone (rc.2)
predates `86f4adc6c` (2026-12-18): it stamped each MotionEvent's current sample with its handling
time and historical samples with "handling time minus age", which shifts sample times by up to a
frame and dropped samples after a late event. The JVM replays the injected schedule exactly (what
develop now does with event times). Swipes on develop should match the JVM more closely.

## Harness recommendations (for `scripts/kb-bench`, owned by the bench agent; no code sent)

1. **Synthetic timing**: slow down at every interior key (e.g. speed × 0.2 within 0.3 key of each
   anchor, or the two-thirds power law on curvature) and hold ~2× longer at a doubled letter
   instead of dropping the repeat. Fit the profile to the held-out FUTO traces (median min-speed
   near interior keys ~0.10 of the trace median, ~0.05 at doubled letters). Report double-letter
   words as a separate group either way.
2. **Replay start/end at the key-area edge**: a FUTO point at y ≈ 0 (top edge of the q-row) maps to
   the keyboard's top edge, where keyboards differ in what lies above (CleverKeys: 3 dp margin then
   the suggestion bar). Clamp replayed y to the letter rows' measured span inset by ~10 % of a row
   (`rows_y[0] − 0.4 row` .. `rows_y[2] + 0.4 row`) so every keyboard gets the touch on a key, or
   record such items as "edge starts". Currently `replay_trace` clamps only to `kb_top + 2`, which
   for CleverKeys is inside the suggestion bar.
3. **Calibration of the lower rows**: the fitted pitch of CleverKeys' a- and z-rows (108.2 / 109.5
   px) is wider than the real keys (105.7 px, from the screenshot), because probe medians are
   quantised to W/72 = 15 px and the gap left of each key belongs to that key. The synthetic anchors
   for `a`/`l`/`z`/`m` were ~9–11 px off centre. Fitting each row with the q-row's pitch (all
   QWERTY letter keys share one width on these keyboards) or locating key edges by transitions
   would remove that.
4. **Keyboard version**: record the exact build (rc.2 vs later) since the touch-timing fix of
   2026-12-18 changes near-tie swipes.
