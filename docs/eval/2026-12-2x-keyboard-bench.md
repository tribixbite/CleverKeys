# Cross-keyboard benchmark: CleverKeys vs Gboard, SwiftKey, FUTO Keyboard and HeliBoard

Status: **DRAFT (phase 1: method, harness, pilot).** The full run (phase 2) on the three test
phones with CleverKeys v2.0.0-rc.3 has not been done; every number below is from the pilot on
the Note10+ and labelled as such. Harness: [`scripts/kb-bench/`](../../scripts/kb-bench/); raw
data: [`2026-12-2x-keyboard-bench-data/`](2026-12-2x-keyboard-bench-data/).

## What is compared

| Keyboard | Package | Why it is in |
|---|---|---|
| CleverKeys | `tribixbite.cleverkeys` | this project |
| Gboard | `com.google.android.inputmethod.latin` | the most used Android keyboard |
| Microsoft SwiftKey | `com.touchtype.swiftkey` | the second big proprietary keyboard |
| FUTO Keyboard | `org.futo.inputmethod.latin` | source-available, on-device swipe and voice; its swipe dataset is our replay corpus |
| HeliBoard | `helium314.keyboard` | the most downloaded open-source keyboard (see below) |

**HeliBoard or FlorisBoard** (checked 2026-12-20): FlorisBoard has more GitHub stars (8,860 vs
6,861), HeliBoard more downloads of its GitHub release APKs (516,899 vs 307,565 over all
releases) and more recent releases (v4.2, 2026-10-12; FlorisBoard's latest v0.5.2 is from
2025-11-28). F-Droid publishes no per-app download counts. HeliBoard was chosen: more installs
by the only download measure available, actively released, and it has the AOSP gesture engine
(with Google's closed `libjni_latinimegoogle.so`), so it can take part in the swipe tests;
FlorisBoard's glide typing is its own experimental implementation.

**HeliBoard's gesture library.** HeliBoard ships without gesture typing; its Settings → Advanced
→ "Load gesture typing library" takes a `libjni_latinimegoogle.so` file and accepts it only if
its SHA-256 matches the one HeliBoard expects for the ABI (`JniUtils.CHECKSUM_ARM64` =
`b1049983…754f`). Gboard's APK does not contain that library (checked: its `lib/arm64-v8a/` has
`libintegrated_shared_object.so` and others, no `libjni_latinimegoogle.so`). The file used is the
one HeliBoard's README links to (erkserkserks/openboard at `46fdf2b5`,
`app/src/main/jniLibs/arm64-v8a/libjni_latinimegoogle.so`), SHA-256 `b1049983…754f`, i.e. the
exact file HeliBoard checks for. Gesture typing was then switched on in HeliBoard's settings.

## Versions and sources

| Keyboard | Version | Source | Signing certificate check |
|---|---|---|---|
| CleverKeys (pilot) | 2.0.0 (200002), the release app already on the phone | GitHub release | — |
| Gboard | 18.8.4.1022711984-beta-arm64-v8a (176125102) | APKMirror, single nodpi APK (Android 8.0+), same versionCode as the Play install on the Saga | SHA-256 `7ce83c1b…2905053` (rotated) / `f0fd6c5b…2d60db83` (legacy), identical to the Play-installed Gboard pulled from the Saga |
| SwiftKey | 9.13.21.4 (1236598848) | pulled from the Play install on the Note10+ (base + 5 splits) | CN=TouchType Limited, SHA-256 `0ad0088d…3c99b76f`, plus Google Play source stamp |
| FUTO Keyboard | 0.1.30 (11751) | GitHub release `futo-org/android-keyboard` (keyboard.futo.tech links there) | CN=wert, SHA-256 `743fad58…6374f995`, same as the 0.1.29 GitHub release; asset digest matches GitHub's |
| HeliBoard | 4.2 (4201), `-release` flavour (user library allowed) | GitHub release `HeliBorg/HeliBoard` | SHA-256 `5ec0a531…d60b86ce` = F-Droid's `AllowedAPKSigningKeys` for `helium314.keyboard`; asset digest matches GitHub's |

## Phones

| Phone | Android | Display (logical) | Notes |
|---|---|---|---|
| Note10+ SM-N975U1 | 12 (API 31) | 1080x2280 (override of 1440x3040), 420 dpi | pilot phone |
| Saga | 14 (API 34) | 1080x2400, 420 dpi | phase 2 |
| Pixel 8 Pro, GrapheneOS | 17 (API 37) | 1008x2244, 360 dpi | phase 2; sandboxed Play, no Google account |

## Method

### One host app, one field

Every keyboard types into the same app, `org.kbbench.host` (`scripts/kb-bench/hostapp/`, built
without Gradle by `scripts/kb-bench/build.sh`): one `EditText` with
`text | autoCorrect | capSentences | multiLine` (a messaging field), nothing else. Browsers were
ruled out: Chrome's address bar has its own suggestion dropdown, and a page textarea would be
Chrome on two phones and Vanadium on the GrapheneOS Pixel. The app logs, under logcat tag
`KBB`, every text change (with the composing span), every IME-insets dispatch and inset
animation, and touches on the field, each with `System.nanoTime()` (CLOCK_MONOTONIC). Results
are read from that log, not from `uiautomator dump` (which needs a round trip per read and does
not timestamp anything).

Control broadcasts reset state between items: `CLEAR` sets the text to "" (TextView restarts the
IME's input, so every keyboard starts each item from the same clean state, capitalisation on);
`HIDE` blurs the field; `PLAY` plays a bundled LibriSpeech clip through the loudspeaker.

### Input injection

`scripts/kb-bench/injector/Inj.java` (the 2026-12-06 benchmark's injector plus a timed `trace`
command and `exec`) runs on the phone through `app_process` as the shell user and injects a
whole batch (ten items) through `InputManager.injectInputEvent`. Each point of a gesture is
injected at its own time on an absolute schedule, so the timing of a swipe does not depend on adb
or on process starts (each `adb shell input motionevent` costs ~70 ms of process start, which
would distort a 16 ms-per-point swipe; `sendevent` is not usable without root and the Saga has
none). The injector prints CLOCK_MONOTONIC for every UP, so tap → text and tap → keyboard-drawn
times are differences of one clock.

### Key geometry, measured per keyboard and phone

No screenshot guesswork: `kbbench.py calibrate` probes each keyboard's hit areas by tapping and
reading what each tap typed.

1. The host app's IME inset gives the keyboard's top edge.
2. A vertical probe at x = 0.43 W from the bottom up (first the lower two thirds of the
   keyboard, then only as high as the q-row can be: the suggestion strip and toolbar are never
   tapped) finds the space bar and the three letter rows; a row's centre is the median y of
   the taps that typed one of its letters.
3. A horizontal probe every W/72 across each row's centre line; the field is cleared every 4
   taps so an adaptive touch model (Gboard) sees only short prefixes. Letter keys are equally
   spaced within a QWERTY row, so the centres are a least-squares line through the median hit
   x of every letter except the row's two end letters.
4. `verify` taps a–z once at the computed centres; the field must read exactly
   `qwertyuiopasdfghjklzxcvbnm`.

A keyboard whose suggestion bar appears only with the first input (CleverKeys) is primed with
one tap before anything is measured. The geometry files are in the data directory.

### Word sets (fixed; `scripts/kb-bench/fixtures/`)

| Set | Size | What |
|---|---|---|
| contractions | 40 | `don't`, `I'm`, `we'll`, … typed/swiped as their letters without the apostrophe. 10 are also common words (`its`, `were`, `well`, `ill`, `id`, `cant`, `wont`, `shes`, `heres`, `lets`) and are reported apart (`ambiguous`); the headline is the other 30 |
| long | 40 | 10–15 letters, each with a held-out FUTO trace |
| short | 40 | 20 two-letter + 20 three-letter words |
| sentences | 30 | everyday, lower case, no punctuation or contractions; every word of 2+ letters has a held-out FUTO trace; `a` and `i` are tapped in every mode |
| typos | 40 | 20 common misspellings (Wikipedia's list) + 20 keyboard slips (GitHub Typo Corpus), seed 20261220: the typo is not a word (25k frequency list + `words_alpha.txt`), its target is among the 10k most frequent words and is the typo's unique nearest common word (`build_fixtures.py`) |

### Modes

- **tap**: each letter tapped at its key centre (exact, no noise: this isolates the keyboard's
  correction from touch error), 140 ms apart, then space. For `typos` the letters are the typo,
  so the score is "did autocorrect produce the intended word". For `long`, `short`,
  `contractions` and `sentences` the letters are correct (contractions without the apostrophe),
  so the score is "did the keyboard leave correct words alone / add the apostrophe".
- **synth** (synthetic swipe): a centripetal Catmull-Rom path through the key centres, every
  anchor jittered by N(0, 0.18 key width) (start and end N(0, 0.12)), sampled every 8 ms at a
  speed that ramps up to 2.0 key widths per 100 ms (mean ~1.4, the median of the held-out FUTO
  traces), 60 ms dwell at the start. The random stream is seeded per set and mode, so every
  keyboard gets the identical gestures (in its own geometry).
- **replay**: real human traces from the FUTO swipe dataset (`swipe.futo.org`, MIT), **held-out
  splits only** (test first, else val; CleverKeys' CTC encoder was trained on the train split,
  so train traces would favour it). One trace per word, seeded choice. FUTO's coordinates are
  normalised over its three letter rows (checked: the median first point of 15,000 held-out
  traces sits on `en_qwerty.json`'s key centres, `fixtures/futo_frame_check.txt`); each point
  is mapped onto the measured geometry (y piecewise linear through the three row centres; x per
  row by the least-squares line from FUTO's key centres to the measured ones, blended between
  rows), so a touch 30 % of a key left of `g` lands 30 % of a key left of `g`. Original
  timestamps are kept. 27 of the 40 contractions have no held-out trace and are not replayed.
- Swiped sentences are one gesture per word, 450 ms apart, with no space taps (every keyboard
  inserts the space between swiped words itself).

**Scoring.** After each item (1.1 s after the last input) the field text is compared with the
target after normalising: lower case, curly apostrophes straightened, other punctuation dropped,
spaces collapsed. Word items: exact match (commit-level top-1: what landed in the field).
Sentences: exact sentence match plus WER and CER. Voice: WER/CER per clip.

### Keyboard show latency

- **warm**: keyboard hidden 1.5 s (the host app blurs the field), then a tap on the field.
- **cold**: Android keeps the selected keyboard bound at all times: `am force-stop` of the current
  keyboard makes the system fall back to another keyboard (Samsung Keyboard on the Note10+), and
  `ime set` back starts the keyboard's process immediately, with or without a focused field
  (checked on the Note10+). A tap on a field with no keyboard process cannot be produced without
  root, and users do not meet it either (a killed keyboard is rebound at once). So cold = host
  app in the background, force-stop, `ime set`, 3 s, host app to the front, tap: the keyboard's
  first show in a fresh process.
- Measured from the tap's UP to (a) the first IME-insets-visible dispatch in the host app (the
  window manager reports the IME window drawn) and (b) the end of the IME insets animation (the
  keyboard fully in place). The animation's length is the system's and the keyboard's, so (a)
  is the headline.

### Voice

The 18 LibriSpeech test-clean clips of CleverKeys' voice benchmark (10 long, 8 short; 3.7 MB,
bundled into the host APK, not tracked in git) are played by the host app through the phone's
loudspeaker while the keyboard dictates into the field (acoustic path speaker → microphone, as in
the earlier CleverKeys voice device tests). The harness taps the keyboard's own microphone key
(position read from a screenshot per keyboard), waits 1.5 s, plays the clip, waits for the clip
plus 4 s, then reads the field.

## Onboarding and settings

To be completed per phone in phase 2; pilot notes below.

## Pilot (Note10+, 2026-12-20): numbers are a small sample to prove the harness

(filled in below)

## Caveats

- CleverKeys' CTC encoder was trained on FUTO swipe data (train split). Replay uses only the test
  and val splits, but the writers and the collection keyboard are the same population, so replay
  is in-distribution for CleverKeys and for no other keyboard. Synthetic swipes are the neutral
  check.
- Taps at exact key centres measure correction, not touch tolerance.
- Keyboards that learn from what is typed (all of them) see the same items in the same order.
