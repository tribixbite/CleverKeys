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

The host app is debug-key signed and is removed from a phone after its session when that was
promised in the phone's log (Note10+); it stays on the Saga and the Pixel for phase 2.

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
3. A horizontal probe every W/96 (~11 px) across each row's centre line; the field is cleared
   every 4 taps so an adaptive touch model (Gboard) sees only short prefixes. The boundary
   between two neighbouring letters is the midpoint between the last probe that typed the left
   one and the first that typed the right one; an interior key's centre is the middle of its
   two boundaries. All QWERTY letter keys share one width on these keyboards, so one pitch is
   fitted jointly over the three rows with a per-row offset. (The pilot fitted each row through
   per-letter probe medians at W/72; on the Note10+ that put CleverKeys' a/l/z/m 9–11 px off
   centre, pitch 108–109.5 px for 105.7 px keys. The edge fit gives pitch 106.3 px, q/a/z at
   62/115/221 px vs 64/117/223 px measured from the screenshot.)
4. `verify` taps a–z once at the computed centres; the field must read exactly
   `qwertyuiopasdfghjklzxcvbnm`.

A keyboard whose suggestion bar appears only with the first input (CleverKeys) is primed with
one tap before anything is measured. The geometry files are in the data directory.

**Replay start dwell.** FUTO's collection keyboard had no long-press popups, so some writers rest
on the first key for 300 ms or more before moving; on a keyboard with a long-press delay that is
an accent popup, not a swipe (pilot: Gboard typed `ẞ` for `please`). Since the pilot, the
initial stationary dwell of a replayed trace is capped at 150 ms (28 of the 198 traces are
affected; `kbbench.cap_start_dwell`). The pilot rows below were recorded before the cap.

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
- **synth** (synthetic swipe with timing cues): a Catmull-Rom path through the key centres,
  every anchor jittered by N(0, 0.18 key width) (start and end N(0, 0.12)), sampled every 8 ms,
  60 ms dwell at the start, ramping up from and down to 25 % of full speed over the first and
  last 1.2 keys. The finger slows near every interior key (quadratic dip over ±0.6 key down to
  20 % of full speed) and further at a doubled letter (4 %, so it stays about twice as long),
  instead of drawing a doubled letter like a single one. The four constants were fitted by grid
  search to the 198 held-out FUTO traces, measuring both the same way (`kbbench.py fit-timing`):

  | Statistic (same measurement on both) | FUTO held-out | synth | synthflat |
  |---|---|---|---|
  | median speed (key widths / 100 ms) | 1.35 | 1.34 | 2.20 |
  | min speed within 0.3 key of an interior key / trace median | 0.36 | 0.28 | 0.78 |
  | same at a doubled letter | 0.073 | 0.084 | 0.95 |
  | time within 0.3 key of an interior key (ms) | 142 | 112 | 24 |
  | same at a doubled letter (ms) | 251 | 304 | 16 |

  (The JVM analysis of the pilot misses, `2026-12-20-bench-pilot-swipe-misses.md`, measured
  ~0.10 and ~0.05 with a different window; the fit above uses one measurement for both sides.)
- **synthflat** (no timing cues, secondary row): the pilot's generator, constant 2.0 key widths
  per 100 ms between the ramps and a doubled letter drawn once. Same random draws as `synth`,
  so the paths are identical in space and differ only in timing. Gboard, SwiftKey and HeliBoard
  type these well; CleverKeys' encoder, trained on human traces, reads letters from the
  slow-downs (pilot: 2/6 sentences flat, 5/6 with cues).
- **replay**: real human traces from the FUTO swipe dataset (`swipe.futo.org`, MIT), **held-out
  splits only** (test first, else val; CleverKeys' CTC encoder was trained on the train split,
  so train traces would favour it). One trace per word, seeded choice. FUTO's coordinates are
  normalised over its three letter rows (checked: the median first point of 15,000 held-out
  traces sits on `en_qwerty.json`'s key centres, `fixtures/futo_frame_check.txt`); each point
  is mapped onto the measured geometry (y piecewise linear through the three row centres; x per
  row by the least-squares line from FUTO's key centres to the measured ones, blended between
  rows), so a touch 30 % of a key left of `g` lands 30 % of a key left of `g`. Original
  timestamps are kept. 27 of the 40 contractions have no held-out trace and are not replayed.
  Mapped y is kept within 0.4 row of the outer letter-row centres: a FUTO point at the very top
  edge of the q-row would otherwise land in whatever lies above a keyboard's q-row (CleverKeys:
  a 3 dp margin, then the suggestion bar; the pilot's replayed `I've` started there and was
  dropped).
- Swiped sentences are one gesture per word, 450 ms apart, with no space taps (every keyboard
  inserts the space between swiped words itself).

**Scoring.** After each item (1.1 s after the last input) the field text is compared with the
target after normalising: lower case, curly apostrophes straightened, other punctuation dropped,
spaces collapsed. Word items: exact match (commit-level top-1: what landed in the field).
Sentences: exact sentence match plus WER and CER. Voice: WER/CER per clip. Words with a doubled
letter (from the contraction, long and short sets) are also reported as their own group.
Every miss of CleverKeys is saved as a standalone injector script with its result
(`<phone>/misses/`, `kbbench.py misses`) so it can be replayed. Each phone's `builds.json`
records every keyboard's versionName, versionCode, install time and APK sha256.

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
plus 8 s (cloud recognisers commit their last words late: at + 4 s SwiftKey had not yet written
"future open for them" in the pilot), then reads the field. `RECORD_AUDIO` is granted with
`pm grant` to the keyboard under test for its run only and revoked afterwards.

Voice per keyboard:

| Keyboard | Voice | Where it runs |
|---|---|---|
| CleverKeys | Moonshine voice pack (opt-in, imported in Settings); mic is a corner gesture on the enter cluster | on device |
| Gboard | toolbar mic | Google speech services (no consent screen; whether on device or server is Google's choice) |
| SwiftKey | toolbar mic ("SwiftKey Voice Typing") | its consent screen says the audio is sent to Google Services |
| FUTO | mic at the right of the suggestion strip, built-in Whisper-family model | on device ("This app doesn't connect to the internet") |
| HeliBoard | none of its own (it does not request `RECORD_AUDIO`; its voice key only switches to another voice input method) | not tested |

## Onboarding and settings (done in phase 1 on all three phones)

All keyboards run in English (US) QWERTY (the phones' locale, every keyboard's default) with their
default settings. Gesture typing is on by default in Gboard ("Glide typing"), SwiftKey ("Flow"),
FUTO and CleverKeys; HeliBoard turns it on by itself once the library is loaded. No default was
changed.

- **Gboard**: no first-run screens. Its "Tap to enable contact suggestions" strip and the Translate
  consent (opened once by an early version of the calibration probe on the Note10+, then
  cancelled; the probe no longer reaches the toolbar) were declined.
- **SwiftKey** (Saga, Pixel: fresh installs): "Language(s) enabled: English (US)" → OK;
  installer "Let's set up SwiftKey" → "Try your keyboard"; notification permission → Don't
  allow; "Welcome to SwiftKey" / sign-in never opened. Settings → Privacy has no data-sharing
  switch, only policy links. Voice: "SwiftKey Voice Typing … your audio data will be sent to
  Google Services" → Continue on the Saga (needed for the voice test; the audio is public
  LibriSpeech). **The Note10+'s SwiftKey is the maintainer's own, signed in** (it shows "We need
  to refresh your Microsoft sign-in", left untouched) with a number row and an arrow-key row:
  its results there are of a personalised keyboard, not defaults.
- **FUTO**: "Updates Notice" → Dismiss. Nothing else is offered (no network permission).
- **HeliBoard**: setup wizard → Configure the keyboard; library loaded through Advanced →
  Load gesture typing library (system file picker, Downloads); "Gesture data gathering"
  invitation → Don't show again; the copy in Downloads deleted afterwards.
- **Gboard on the Note10+** was 11.2.10 (2022) from Play; it was updated in place (data kept) to
  the same 18.8.4 build as the other two phones, so all three run one Gboard version.

## Pilot (Note10+, 2026-12-20): a small sample to prove the harness

Data: `pilot-note/` (the pilot, CleverKeys 2.0.0 = the rc.2 release, which predates the
2026-12-18 touch-timing fix), `pilot-saga/` (voice), `pilot-check-note/` (a 6-item check of the
revised harness: timing cues, replay clamp, edge calibration). These are not part of the
phase 2 results.

Six items per set (the first six of each fixed list; for replayed contractions only those with a
held-out trace), three cold and three warm loads per keyboard, all five keyboards. CleverKeys =
the release app on the phone, 2.0.0 (versionCode 200002). Voice on the Saga (two clips) because the
Note10+ has the system Microphone access switch off (see Problems). **These numbers are too few
to rank keyboards**; they show that every part of the harness works on every keyboard.

| Test (Note10+) | CleverKeys | Gboard | SwiftKey (signed in) | FUTO | HeliBoard |
|---|---|---|---|---|---|
| tap typos → corrected | 6/6 | 5/6 | 3/6 | 2/6 | 5/6 |
| tap contractions (unambiguous) | 4/4 | 4/4 | 4/4 | 4/4 | 4/4 |
| tap long / short / sentences | 6/6 · 6/6 · 6/6 | 6/6 · 6/6 · 6/6 | 6/6 · 6/6 · 6/6 | 6/6 · 6/6 · 6/6 | 6/6 · 6/6 · 6/6 |
| synth contractions (unambiguous) | 3/4 | 4/4 | 4/4 | 4/4 | 4/4 |
| synth long / short | 6/6 · 6/6 | 6/6 · 6/6 | 6/6 · 6/6 | 5/6 · 6/6 | 6/6 · 6/6 |
| synth sentences (exact, WER) | 2/6, 14.6 % | 6/6, 0 % | 6/6, 0 % | 5/6, 2.4 % | 6/6, 0 % |
| replay contractions (unambiguous) | 2/4 | 4/4 | 4/4 | 3/4 | 4/4 |
| replay long / short | 6/6 · 6/6 | 6/6 · 6/6 | 6/6 · 6/6 | 6/6 · 6/6 | 6/6 · 5/6 |
| replay sentences (exact, WER) | 3/6, 7.3 % | 4/6, 7.3 % | 2/6, 22.0 % | 4/6, 4.9 % | 3/6, 12.2 % |
| show, cold (median of 3) | 138 ms | 401 ms | 263 ms | 190 ms | 183 ms |
| show, warm (median of 3) | 93 ms | 162 ms | 113 ms | 132 ms | 118 ms |
| voice, Saga, 2 clips (42 words) WER | not run | 26.2 % | 23.8 % | 9.5 % | — |

What the pilot already shows (to be confirmed at full size):

- CleverKeys lost 4 of 6 synthetic sentences where Gboard, SwiftKey and HeliBoard lost none:
  `food` → `god`, `very good` → `bet god`, `call` → `cal`, `there` → `the`, `noon` → `non`. Single
  synthetic words were 18/18. Sentences are one swipe per word 450 ms apart; the same gestures
  go to every keyboard. Worth a look before phase 2 (double letters and fast word-to-word swipes).
- Replayed `you're` gave `Your` on CleverKeys, and replayed `I've` committed nothing at all (empty
  field; the other four keyboards typed a word); synthetic `you're` also gave `Your`. `I'll`/`I'd` typed without the apostrophe
  stay `Ill`/`Id` on CleverKeys (the ambiguous group, not in the headline).
- Gboard's cold show (401 ms) is the slowest; CleverKeys is the fastest cold and warm.
- Voice: Gboard and SwiftKey dropped or garbled the end of the long clip (read 4.6 s and 4.2 s
  after the audio ended, so the wait is now 8 s); SwiftKey then appended its final text a second
  time after the read.
- Revised-harness check (`pilot-check-note/`, same rc.2 app): CleverKeys synth sentences 5/6
  with timing cues vs 2/6 without (the pilot's failures reproduce exactly on the flat paths);
  Gboard 6/6 both; replayed `I've` now reaches the keyboard and reads `One` (with the y clamp).
- Raw rows: `pilot-note/results-*.jsonl`, `load-*.jsonl`, `pilot-saga/voice-*.jsonl`, the injector scripts and logcat of every batch, packed in
  `raw.tar.xz` (paths `<phone>/raw/…`; `tar -xJf raw.tar.xz` restores them; the replayable
  misses stay unpacked under `*/misses/`);
  aggregate `summary.csv` / `summary.md`.

## Problems found in phase 1 and how they are handled

- **Cold start cannot be "no process"** (see Keyboard show latency): Android rebinds the selected
  keyboard at once after a force-stop. Cold = first show in a fresh process.
- **The first calibration probe reached Gboard's toolbar** and opened its Translate consent
  (cancelled). The vertical probe now stops where the q-row must end.
- **Gboard's adaptive touch model** blurs hit areas (a tap between `c` and the space bar types a
  space after a letter): row centres are medians, key centres a fitted line, the field is cleared
  every 4 probe taps; verified a–z on every keyboard.
- **Note10+: Microphone access is off system-wide** (Android 12 privacy toggle). FUTO's mic key
  raised the system "Turn on Microphone access?" prompt; it was cancelled and the toggle left
  off. Voice on the Note10+ needs the maintainer to turn that on (or skip the Note10+ for voice).
- **SwiftKey on the Note10+ is signed in and personalised** (see Onboarding): its Note10+ numbers
  are not default-settings numbers; the Saga and Pixel copies are fresh.
- **CleverKeys voice**: the release app needs the Moonshine voice pack imported (Settings →
  Voice) and its mic is a corner gesture, not a key. Not run in the pilot; phase 2 needs the
  maintainer's OK to import the pack into the RC3 app on each phone (and revoke the microphone
  after).
- **Pixel 8 Pro collision**: another session typed into the host app on the Pixel during setup
  (around 12:00Z). No measurement was taken on the Pixel in phase 1; the Pixel is set up only.
- **HeliBoard** has no voice input of its own.
- **Saga media volume** cannot be set with `cmd media_session volume --set` (known); it is raised
  to 17/25 with Volume Up key events while a clip plays and lowered the same way afterwards.

## Phase 2 plan and time

Per phone: `kbbench.py --phone P snapshot`, `run_phone.sh P 0 5` (all items, 5 cold + 5 warm loads,
all keyboards; calibrates any keyboard without a geometry file), voice (18 clips per keyboard that
has voice), `restore`. Per keyboard ≈ 463 items at ~6 s plus loads and verify ≈ 50 min, so
≈ 4.2 h per phone for the accuracy matrix, + ~25 min calibration on the Saga and Pixel, + ~25 min
voice. The three phones can run at the same time (one process each): about 5 h wall, ~15 h if run
one after another.

## Caveats

- CleverKeys' CTC encoder was trained on FUTO swipe data (train split). Replay uses only the test
  and val splits, but the writers and the collection keyboard are the same population, so replay
  is in-distribution for CleverKeys and for no other keyboard. Synthetic swipes are the neutral
  check.
- Taps at exact key centres measure correction, not touch tolerance.
- Keyboards that learn from what is typed (all of them) see the same items in the same order.
- Gboard on the Saga is the phone's own Play install (beta channel, 18.8.4), possibly with learned
  words; the same build was sideloaded on the other two phones.
- Voice through a loudspeaker into the phone's own microphone measures the acoustic path too;
  absolute WERs are not comparable with clean-audio benchmarks, only between keyboards on one
  phone at one volume.
