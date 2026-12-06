# Device benchmarks: v1.5.0 vs pre-memory vs RC1 (2026-12-05/06)

Status: measured. Three LAN test phones, three release builds, two language configurations,
5 repetitions per cell. Raw data, the scripts that produced it and the analysis are in
[`2026-12-06-device-benchmarks-data/`](2026-12-06-device-benchmarks-data/).

## Builds

| Label | What | Signing | arm64 APK sha256 (first 16) |
|---|---|---|---|
| v1.5.0 | GitHub release asset `CleverKeys-v1.5.0-arm64-v8a.apk` (versionCode 105002) | release | `cd826750ba58dacb` |
| pre-memory | `release-unsigned` artifact of the `release.yml` dry run 47443648685 on main at **`220a5c0d1`** (2026-12-04), zipalign-checked and signed with the debug key | debug | `332d0c931223173b` |
| RC1 | GitHub pre-release `v2.0.0-rc.1` at `00d738c41` | release | `68bcc6c9f3aa6efa` |

The planned pre-memory build (dry run 47575204797 on `bench/pre-memory` = `36e6973a2`) failed its
`runPureTests` gate (the Italian register drift test, fixed later in `817b8a9fd`) and produced no
artifact. The 2026-12-04 dry run of main at `220a5c0d1` was used instead: it is also before every
2026-12-05 memory change (trie child storage, emoji index arrays, `LexiconMemo`, `onTrimMemory`
policy). Its 58 extra commits up to `36e6973a2` touch no memory or decoder code (launcher labels,
clipboard edge cases, settings import progress, Support card, voice end-of-speech). All three are
minified release builds without verbose logging; only the signing key differs.

## Phones

| Phone | Android | Screen | Notes |
|---|---|---|---|
| Pixel 8 Pro `192.168.0.216` | 17 (API 37) | 1008x2244 | ImeTracker logs `onShown`; Graphics PSS includes GPU memory (~250 MiB for every build) |
| Saga `192.168.0.224` | 13 (API 33) | 1080x2400 | |
| Note10+ `192.168.0.55` | 12 (API 31) | 1080x2280 (override) | the keyboard moves up ~125 px when v1.5.0's suggestion bar first appears; `gfxinfo framestats` lists almost no IME frames |

## Method

Per phone and build: uninstall `tribixbite.cleverkeys`, fresh install (Play Protect's adb check off
for the install only), enable and select the IME, measure key-row centres from a screenshot (before
and after the suggestion bar first shows), then 5 sessions in configuration **A** (English only,
defaults), configuration **B** set through Settings → Multi-Language (Multi-Language on, primary
English, secondary Spanish, alternate primary French, alternate secondary German; every dictionary
ships in all three builds; the alternates are quick-toggle targets, so B serves en + es), 5 more
sessions, then the dictionary add (in B) and the clipboard imports. 270 sessions and imports in all.

**Text field**: a Chrome `data:` page opened through CDP (one fresh tab per session, closed after)
with a textarea whose `input` events are logged with `performance.timeOrigin + performance.now()`.
**Input**: a small on-phone injector (`tools/Inj.java`, run with `app_process` as the shell user)
injects whole touch sequences through `InputManager(Global).injectInputEvent` in one process and
prints the wall-clock (and CLOCK_MONOTONIC) time right after each touch-up was dispatched. Both
clocks are the phone's own, so a latency is page event time minus injector touch-up time,
sub-millisecond resolution, no host clock involved. Swipes run through the key centres in straight
segments, one step per ~12 px every 8 ms; taps hold 50 ms.

Each session:

1. **Cold start.** Blur the field, `am force-stop` twice (the first makes Android fall back to the
   stock keyboard and restart the bound process once; the second leaves it dead), focus the field
   (the stock keyboard shows), then the injector runs `ime set CleverKeys`: Android binds, starts
   the process and shows CleverKeys in the focused field. Measured from logcat `ActivityManager:
   Start proc` to (a) the first frame the keyboard process completed (`gfxinfo framestats`,
   monotonic, mapped to wall time through the injector's clock pair), (b) ImeTracker `onShown`
   (Android 14+ only), (c) the first swiped word in the field. The injector swipes "the" 100 ms
   after `onShown` (Pixel) or 600 ms after the CleverKeys-owned IME window reports `isVisible`
   (Saga, Note10+), so (c) is an upper bound on "predictions available"; the latency of that first
   swipe, compared with the warm one, shows whether the engine was still loading.
2. `dumpsys meminfo` with the keyboard shown (fresh), `gfxinfo reset`.
3. **Swipe**: 20 words (the, and, that, have, with, this, from, they, know, would, there, their,
   what, about, which, when, make, like, time, just), 1.5 s apart. Latency = touch-up → first change
   of the field; "decoded" = that change ends in the target word.
4. **Autocorrect**: 10 misspellings typed by taps, then space (teh, adn, taht, recieve, becuase, wiht,
   thier, definately, seperate, freind). Latency = space touch-up → first field state whose last
   word is the correction (every build first commits the typed word plus the space, then rewrites it).
5. `meminfo` after the script, `gfxinfo` (jank over the whole script), blur (keyboard hidden),
   30 s idle, `meminfo` hidden.

`dumpsys meminfo` forces a GC, so "Java heap live" (the Dalvik Heap Alloc column) is the live set;
PSS columns are from App Summary.

**Dictionary add** (config B, 5 made-up words: blorptank, quixvane, zembrook, flintrask, gravnolt):
swipe the word once (baseline), Settings → Dictionary Manager → Custom → "+ Add New Word" → ADD; the
time until the word is listed is polled with `uiautomator dump` (resolution ~2.7 s: every value is
the first poll); then back in a fresh tab the word is swiped three times.

**Clipboard**: each build's own export was checked first (v1.5.0 writes `export_version` 4 with
`active_entries`; both 2.0 builds import the same file). Two generated histories:
`bench-clip-500k.json` (661 entries, 503 KB) and `bench-clip-5m.json` (5,850 entries, 5.0 MB),
deterministic English-like text, 60 % 20–120 chars, 30 % 120–1,200, 10 % 1,200–8,000. Each rep:
`pm clear` of the app under test (the same state as the approved fresh install; the IME is selected
again), Settings → Backup & Restore → Import Clip → the file in the system picker. Import time =
picker tap → the result dialog's window (dumpsys window polling, ~0.3 s steps; checked against
v1.5.0's own "Imported clipboard history" log line, which the window follows by ~0.3 s), dialog
text confirmed with uiautomator. Then in a fresh tab: `meminfo`, open the clipboard pane (short
swipe down-left on Ctrl), `gfxinfo framestats` (gesture DOWN → last frame of the burst, and the
longest frame), `meminfo` with the pane open.

## Headlines

Medians; cells below are median / p90.

- **Java heap live**, English: 64 → 51 → 45 MiB on all three phones (−30 % v1.5.0 → RC1; RC1 vs
  pre-memory −6.1 to −6.2 MiB, matching the Saga audit's 51.5 → 45.8). Four languages: 93–94 →
  79 → 70–71 MiB (−25 %; RC1 vs pre-memory −8.0 to −8.8 MiB).
- **Total PSS, keyboard hidden + 30 s**, English: Pixel 189 → 138 → 136, Saga 229 → 176 → 175,
  Note10+ 252 → 203 → 203 MiB. Four languages: 227 → 166 → 162, 295 → 206 → 201, 296 → 232 →
  229 MiB. Almost all of v1.5.0 → 2.0 is native heap (−27 to −65 MiB; the neural engine and its ONNX
  sessions are gone); RC1 vs pre-memory moves total PSS by 0 to −5 MiB because ART keeps the heap
  pages until it trims.
- **Cold start to first keyboard frame**: English Pixel 639 → 486 → 264 ms, Saga 567 → 299 → 239,
  Note10+ 905 → 561 → 361. Four languages: v1.5.0 1,479 / 1,242 / 2,404 ms, RC1 299 / 237 / 321 ms
  (4.9x / 5.2x / 7.5x faster): v1.5.0 loads the secondary dictionary before it draws; 2.0 no longer
  pays for the second language at startup.
- **Swipe latency** (touch-up → word, 100 swipes): Pixel 136 → 51 → 59 ms, Saga 118 → 25 → 25,
  Note10+ 243 → 40 → 40 (English); in 2.0 four languages add 8–16 ms on the Saga and Note10+
  (RC1: 33 and 55 ms; the Pixel is within noise) and nothing in v1.5.0. RC1 = pre-memory within noise.
- **Autocorrect latency** (space → correction): Pixel 42 → 29 → 33 ms, Saga 56 → 18 → 17,
  Note10+ 63 → 28 → 21 (English).
- **Clipboard**: every build imports all 661 / 5,850 entries in well under a second of app time
  (5 MB: 0.36–0.78 s by the app log, result window 0.63–1.1 s); no build is meaningfully slower.
  With the pane open on the 5 MB history the Java heap is 77–79 → 66–69 → 60–63 MiB and total PSS
  235–253 → 176–204 → 177–199 MiB. Pane open (Pixel, Saga) 0.40–0.50 s to the last frame for every
  build; the longest frame drops from 221–229 ms (v1.5.0, 5 MB) to 183–210 ms.
- **Dictionary add**: a new custom word decodes on the first swipe after adding it in both 2.0 builds
  on every phone (15/15 each); v1.5.0 decodes 2/5 (blorptank, flintrask) and keeps returning a real
  word for the rest (quechua, zenger, grans). Swipe latency for the new word: 24–40 ms (2.0) vs
  143–306 ms (v1.5.0).

## Results

Configs: A = English only, B = en + es (fr, de as alternates). Rows labelled by phone and Android version.

#### Total PSS, keyboard shown, fresh after cold start (MiB)

| Phone | Config | v1.5.0 | pre-memory | RC1 |
|---|---|---|---|---|
| Pixel 8 Pro (A17) | A | 151.3 / 179.0 | 126.7 / 137.9 | 141.1 / 144.8 |
| Pixel 8 Pro (A17) | B | 262.3 / 265.6 | 203.4 / 205.2 | 197.2 / 198.3 |
| Saga (A13) | A | 240.3 / 322.3 | 175.4 / 298.1 | 133.5 / 240.5 |
| Saga (A13) | B | 290.1 / 291.0 | 186.7 / 187.7 | 182.9 / 183.2 |
| Note10+ (A12) | A | 187.4 / 191.2 | 178.5 / 180.2 | 164.3 / 165.4 |
| Note10+ (A12) | B | 232.6 / 233.6 | 181.6 / 182.0 | 179.0 / 181.5 |

Not comparable run to run: right after the cold start ART has not trimmed the heap grown by the
dictionary build. On the Saga the fresh Java Heap PSS ranged 32–263 MiB at a constant 45.5 MiB live
(RC1), 51–264 at 51.9 (pre-memory). Use the hidden-state and live rows.

#### Total PSS, keyboard shown, after the typing script (MiB)

| Phone | Config | v1.5.0 | pre-memory | RC1 |
|---|---|---|---|---|
| Pixel 8 Pro (A17) | A | 448.3 / 455.7 | 401.9 / 406.8 | 393.3 / 406.8 |
| Pixel 8 Pro (A17) | B | 495.9 / 498.2 | 445.5 / 455.8 | 411.0 / 417.1 |
| Saga (A13) | A | 246.0 / 249.7 | 215.9 / 221.6 | 220.0 / 225.0 |
| Saga (A13) | B | 339.6 / 344.0 | 221.8 / 267.7 | 238.2 / 271.3 |
| Note10+ (A12) | A | 295.8 / 298.6 | 228.1 / 244.1 | 229.9 / 233.1 |
| Note10+ (A12) | B | 330.0 / 346.0 | 262.1 / 267.9 | 260.7 / 261.6 |

The Pixel's figure includes ~250 MiB of Graphics (GPU memory attributed to the process on Android 17,
the same for all builds; see the Graphics table).

#### Total PSS, keyboard hidden + 30 s idle (MiB)

| Phone | Config | v1.5.0 | pre-memory | RC1 |
|---|---|---|---|---|
| Pixel 8 Pro (A17) | A | 189.0 / 189.9 | 137.7 / 138.8 | 135.9 / 137.4 |
| Pixel 8 Pro (A17) | B | 227.1 / 227.9 | 165.6 / 166.4 | 161.6 / 163.7 |
| Saga (A13) | A | 228.9 / 230.1 | 176.2 / 179.2 | 175.4 / 179.4 |
| Saga (A13) | B | 295.0 / 298.4 | 206.3 / 207.3 | 201.4 / 202.5 |
| Note10+ (A12) | A | 251.6 / 254.5 | 202.9 / 206.6 | 203.2 / 204.6 |
| Note10+ (A12) | B | 296.2 / 308.1 | 231.9 / 232.5 | 228.5 / 229.8 |

#### Java heap live (Dalvik Heap Alloc), after the script (MiB)

| Phone | Config | v1.5.0 | pre-memory | RC1 |
|---|---|---|---|---|
| Pixel 8 Pro (A17) | A | 63.9 / 63.9 | 50.6 / 50.7 | 44.5 / 44.6 |
| Pixel 8 Pro (A17) | B | 93.4 / 93.4 | 78.9 / 78.9 | 70.3 / 70.3 |
| Saga (A13) | A | 63.8 / 63.8 | 50.8 / 50.8 | 44.6 / 44.6 |
| Saga (A13) | B | 93.4 / 93.4 | 79.1 / 79.1 | 70.3 / 70.3 |
| Note10+ (A12) | A | 64.7 / 64.7 | 51.4 / 51.4 | 45.2 / 45.2 |
| Note10+ (A12) | B | 94.3 / 94.4 | 79.0 / 79.0 | 71.0 / 71.0 |

Hidden + 30 s idle: identical to within 0.1 MiB on every row (no build released anything at
UI_HIDDEN that was loaded here; RC1's emoji-index release has nothing to release, no emoji pane was
opened, and a 30 s hide is not the BACKGROUND trim level that retires the swipe engines).

#### Java Heap PSS (App Summary), after the script (MiB)

| Phone | Config | v1.5.0 | pre-memory | RC1 |
|---|---|---|---|---|
| Pixel 8 Pro (A17) | A | 63.3 / 72.8 | 65.3 / 70.6 | 43.8 / 64.3 |
| Pixel 8 Pro (A17) | B | 103.1 / 106.3 | 104.3 / 117.0 | 69.6 / 74.7 |
| Saga (A13) | A | 74.9 / 81.3 | 90.0 / 92.7 | 89.8 / 95.4 |
| Saga (A13) | B | 130.1 / 130.2 | 94.0 / 141.2 | 107.4 / 140.2 |
| Note10+ (A12) | A | 81.8 / 85.8 | 57.6 / 71.3 | 55.9 / 59.1 |
| Note10+ (A12) | B | 105.0 / 108.1 | 94.0 / 99.9 | 86.9 / 88.3 |

#### Native Heap PSS (App Summary), after the script / hidden (MiB)

| Phone | Config | v1.5.0 | pre-memory | RC1 |
|---|---|---|---|---|
| Pixel 8 Pro (A17) | A | 95.8 / 77.1 | 66.4 / 50.6 | 66.5 / 50.4 |
| Pixel 8 Pro (A17) | B | 105.0 / 85.6 | 66.7 / 49.4 | 66.1 / 49.9 |
| Saga (A13) | A | 120.3 / 117.5 | 88.1 / 87.6 | 88.0 / 87.9 |
| Saga (A13) | B | 159.4 / 152.9 | 88.3 / 88.5 | 88.2 / 88.2 |
| Note10+ (A12) | A | 136.5 / 134.2 | 107.1 / 107.6 | 107.2 / 107.7 |
| Note10+ (A12) | B | 151.5 / 147.9 | 106.5 / 106.6 | 106.1 / 106.6 |

(Medians; here the two numbers are the after-script and the hidden state, not median / p90.) In
2.0 the native heap no longer depends on the number of languages.

#### Graphics PSS (App Summary), after the script (MiB)

| Phone | Config | v1.5.0 | pre-memory | RC1 |
|---|---|---|---|---|
| Pixel 8 Pro (A17) | A | 252.0 / 253.4 | 246.3 / 250.7 | 248.6 / 251.9 |
| Pixel 8 Pro (A17) | B | 251.4 / 253.7 | 248.2 / 252.9 | 245.5 / 246.8 |
| Saga (A13) | A | 7.0 / 7.1 | 6.8 / 6.8 | 6.8 / 6.8 |
| Saga (A13) | B | 7.1 / 7.1 | 6.8 / 6.9 | 6.8 / 6.8 |
| Note10+ (A12) | A | 37.5 / 37.6 | 36.4 / 36.8 | 35.9 / 36.2 |
| Note10+ (A12) | B | 37.4 / 37.8 | 35.8 / 36.0 | 35.8 / 36.2 |

#### Cold start: process start → first frame drawn by the keyboard (ms)

| Phone | Config | v1.5.0 | pre-memory | RC1 |
|---|---|---|---|---|
| Pixel 8 Pro (A17) | A | 639 / 654 | 486 / 514 | 264 / 290 |
| Pixel 8 Pro (A17) | B | 1479 / 1520 | 443 / 510 | 299 / 316 |
| Saga (A13) | A | 567 / 576 | 299 / 309 | 239 / 254 |
| Saga (A13) | B | 1242 / 1252 | 299 / 322 | 237 / 249 |
| Note10+ (A12) | A | 905 / 967 | 561 / 599 | 361 / 370 |
| Note10+ (A12) | B | 2404 / 2438 | 332 / 375 | 321 / 332 |

#### Cold start: process start → ImeTracker onShown (ms; Android 14+ only, so Pixel only)

| Phone | Config | v1.5.0 | pre-memory | RC1 |
|---|---|---|---|---|
| Pixel 8 Pro (A17) | A | 964 / 984 | 809 / 838 | 590 / 613 |
| Pixel 8 Pro (A17) | B | 1831 / 1854 | 766 / 835 | 623 / 641 |

#### Cold start: process start → first swiped word in the field (ms; upper bound, see Method)

| Phone | Config | v1.5.0 | pre-memory | RC1 |
|---|---|---|---|---|
| Pixel 8 Pro (A17) | A | 1760 / 1790 | 1513 / 1538 | 1252 / 1296 |
| Pixel 8 Pro (A17) | B | 2626 / 2649 | 1446 / 1521 | 1311 / 1332 |
| Saga (A13) | A | 1826 / 1843 | 1492 / 1522 | 1440 / 1463 |
| Saga (A13) | B | 2490 / 2500 | 1497 / 1507 | 1437 / 1464 |
| Note10+ (A12) | A | 2368 / 2429 | 1879 / 1934 | 1671 / 1689 |
| Note10+ (A12) | B | 3845 / 3895 | 1596 / 1656 | 1597 / 1633 |

#### First swipe after the cold start: touch-up → word (ms)

| Phone | Config | v1.5.0 | pre-memory | RC1 |
|---|---|---|---|---|
| Pixel 8 Pro (A17) | A | 168 / 185 | 66 / 102 | 62 / 83 |
| Pixel 8 Pro (A17) | B | 170 / 184 | 73 / 101 | 74 / 98 |
| Saga (A13) | A | 118 / 119 | 46 / 46 | 42 / 43 |
| Saga (A13) | B | 118 / 121 | 56 / 59 | 57 / 58 |
| Note10+ (A12) | A | 263 / 272 | 90 / 96 | 88 / 90 |
| Note10+ (A12) | B | 234 / 239 | 81 / 84 | 68 / 79 |

Close to the warm latency in every build, so the engine was ready by the time the keyboard could
take the swipe; the first-word time above is gesture plus scheduling, not dictionary loading.

#### Swipe latency: touch-up → word in field, all 100 swipes per cell (ms)

| Phone | Config | v1.5.0 | pre-memory | RC1 |
|---|---|---|---|---|
| Pixel 8 Pro (A17) | A | 135.7 / 166.9 | 50.5 / 72.2 | 58.9 / 74.8 |
| Pixel 8 Pro (A17) | B | 136.9 / 171.9 | 64.2 / 84.3 | 56.0 / 84.7 |
| Saga (A13) | A | 117.8 / 138.0 | 25.0 / 29.2 | 24.5 / 29.2 |
| Saga (A13) | B | 116.2 / 137.1 | 33.0 / 38.0 | 32.5 / 40.1 |
| Note10+ (A12) | A | 242.8 / 282.6 | 40.2 / 48.1 | 39.6 / 47.7 |
| Note10+ (A12) | B | 238.5 / 276.0 | 55.9 / 65.4 | 55.0 / 67.3 |

#### Swipe decode: fraction of the 100 swipes whose first output was the target

| Phone | Config | v1.5.0 | pre-memory | RC1 |
|---|---|---|---|---|
| Pixel 8 Pro (A17) | A | 1.00 | 0.97 | 0.97 |
| Pixel 8 Pro (A17) | B | 1.00 | 1.00 | 0.96 |
| Saga (A13) | A | 0.99 | 0.95 | 0.95 |
| Saga (A13) | B | 0.98 | 0.96 | 0.95 |
| Note10+ (A12) | A | 0.95 | 0.95 | 0.96 |
| Note10+ (A12) | B | 0.95 | 0.95 | 0.95 |

Misses: "there" → "the" (v1.5.0 10 of 300, pre-memory 22, RC1 25; the synthetic path reverses along
the same segment e-r-e), "which" → "with" (v1.5.0, 3), "would" → "wolf" (RC1, 1). A synthetic
straight-line path, not a typing-accuracy measure.

#### Autocorrect latency: space touch-up → corrected word, all corrected words (ms)

| Phone | Config | v1.5.0 | pre-memory | RC1 |
|---|---|---|---|---|
| Pixel 8 Pro (A17) | A | 41.9 / 52.2 | 28.9 / 48.0 | 33.4 / 45.5 |
| Pixel 8 Pro (A17) | B | 42.4 / 52.6 | 32.4 / 44.1 | 34.3 / 49.8 |
| Saga (A13) | A | 55.6 / 66.6 | 17.9 / 29.4 | 17.4 / 34.4 |
| Saga (A13) | B | 59.6 / 66.4 | 16.7 / 44.1 | 17.9 / 54.7 |
| Note10+ (A12) | A | 62.9 / 75.1 | 28.3 / 66.2 | 21.2 / 69.8 |
| Note10+ (A12) | B | 59.0 / 80.5 | 51.5 / 78.8 | 49.9 / 77.8 |

Corrected: 50/50 in A for every build. In B both 2.0 builds leave `adn` as typed (45/50; `adn` is
Spanish "ADN", in the secondary dictionary); v1.5.0 corrects it to "and".

#### Jank while typing (gfxinfo janky frames %, over the whole script)

| Phone | Config | v1.5.0 | pre-memory | RC1 |
|---|---|---|---|---|
| Pixel 8 Pro (A17) | A | 0.60 / 0.70 | 1.40 / 1.60 | 1.50 / 1.50 |
| Pixel 8 Pro (A17) | B | 0.80 / 0.90 | 1.40 / 1.60 | 1.40 / 1.60 |
| Saga (A13) | A | 4.40 / 4.70 | 4.60 / 4.70 | 4.50 / 4.60 |
| Saga (A13) | B | 4.50 / 4.60 | 4.50 / 5.50 | 4.30 / 4.80 |
| Note10+ (A12) | A | 2.20 / 2.60 | 2.00 / 3.30 | 2.00 / 3.20 |
| Note10+ (A12) | B | 1.90 / 2.40 | 2.20 / 2.70 | 2.40 / 2.50 |

Frame time p90: 10–11 ms (Pixel, Saga) and 16–19 ms (Note10+) for every build.

#### Clipboard import: picker tap → result dialog window (ms)

| Phone | History | v1.5.0 | pre-memory | RC1 |
|---|---|---|---|---|
| Pixel 8 Pro (A17) | 500k | 575 / 690 | 548 / 556 | 689 / 770 |
| Pixel 8 Pro (A17) | 5m | 818 / 846 | 774 / 783 | 875 / 915 |
| Saga (A13) | 500k | 481 / 552 | 495 / 531 | 575 / 617 |
| Saga (A13) | 5m | 638 / 695 | 630 / 722 | 634 / 706 |
| Note10+ (A12) | 500k | 606 / 679 | 621 / 696 | 558 / 586 |
| Note10+ (A12) | 5m | 1099 / 1133 | 1033 / 1082 | 1036 / 1109 |

All 661 / 5,850 entries were imported in every run of every build (no truncation by the 2.0 cap).
v1.5.0's own log line puts the import itself at 218–335 ms (500k) and 364–766 ms (5m); the 2.0
builds do not log it.

#### Clipboard pane open: gesture DOWN → last frame of the burst / longest frame (ms)

| Phone | History | v1.5.0 | pre-memory | RC1 |
|---|---|---|---|---|
| Pixel 8 Pro (A17) | 500k | 431 / 215 | 445 / 196 | 445 / 199 |
| Pixel 8 Pro (A17) | 5m | 479 / 229 | 503 / 210 | 483 / 207 |
| Saga (A13) | 500k | 397 / 197 | 395 / 183 | 394 / 180 |
| Saga (A13) | 5m | 462 / 221 | 458 / 185 | 448 / 183 |

(Medians of settle time / longest frame.) Note10+: N/A, its `framestats` listed 2 of the
IME's frames per run.

#### With the pane open on the imported history: total PSS / Java heap live (MiB)

| Phone | History | v1.5.0 | pre-memory | RC1 |
|---|---|---|---|---|
| Pixel 8 Pro (A17) | 500k | 255.7 / 89.9 | 197.1 / 61.2 | 194.9 / 55.4 |
| Pixel 8 Pro (A17) | 5m | 253.3 / 76.6 | 203.6 / 65.7 | 199.1 / 59.8 |
| Saga (A13) | 500k | 230.9 / 72.1 | 169.9 / 61.0 | 168.7 / 55.0 |
| Saga (A13) | 5m | 235.4 / 76.5 | 176.0 / 65.5 | 176.9 / 59.5 |
| Note10+ (A12) | 500k | 234.8 / 74.2 | 176.3 / 64.0 | 176.1 / 58.8 |
| Note10+ (A12) | 5m | 244.3 / 78.5 | 189.5 / 68.6 | 188.9 / 63.4 |

(Medians, config A after `pm clear`.) The 5 MB history costs ~4.5 MiB of Java heap over the 500 KB
one in every build.

#### Dictionary add (config B)

| Phone | Build | Listed after ADD (ms) | Decoded before add | Decoded on 1st swipe after | 1st-swipe latency (ms) |
|---|---|---|---|---|---|
| Pixel 8 Pro | v1.5.0 | 3111 | 0/5 | 2/5 | 166 |
| Pixel 8 Pro | pre-memory | 2982 | 0/5 | 5/5 | 37 |
| Pixel 8 Pro | RC1 | 3174 | 0/5 | 5/5 | 36 |
| Saga | v1.5.0 | 2783 | 0/5 | 2/5 | 143 |
| Saga | pre-memory | 2685 | 0/5 | 5/5 | 24 |
| Saga | RC1 | 2699 | 0/5 | 5/5 | 26 |
| Note10+ | v1.5.0 | 2757 | 0/5 | 2/5 | 306 |
| Note10+ | pre-memory | 2960 | 0/5 | 5/5 | 37 |
| Note10+ | RC1 | 2915 | 0/5 | 5/5 | 40 |

"Listed after" is the first `uiautomator dump` poll every time: the add itself finished within one
poll. Per-word results: `dictadd.csv`.

## Caveats

- Synthetic straight-line swipes at a fixed speed; decode rates are not typing accuracy and the
  latency excludes the human part of a gesture. The same paths and timing ran on every build.
- Latency is to the field's `input` event in Chrome, so it includes the InputConnection hop and
  Chrome's handling, the same for every build.
- Pre-memory is debug-signed and built at `220a5c0d1`, not `36e6973a2` (see Builds).
- Cold start is an IME switch with a focused field, the only way to get a dead process with
  CleverKeys selected without root (Android binds the selected IME at once). It does not include a
  Zygote-cold app (the device had run each build before).
- Total PSS after the script and fresh after cold start depend on when ART trims the heap; use the
  live Java heap and the hidden-state PSS for build comparisons.
- Hidden + idle is 30 s with the field blurred in Chrome (UI_HIDDEN); it does not exercise RC1's
  BACKGROUND trim (swipe engines released), which needs the process to go to the background.
- Phones were in normal use (other apps, Wi-Fi, charging) but each ran one session at a time; p90s
  are close to medians, except where noted.

## Not measured (N/A) and why

- ImeTracker `onShown` on the Saga and Note10+ (Android 13/12 have no ImeTracker): first-frame time
  is the cross-version metric.
- Clipboard pane frame timing on the Note10+ (framestats incomplete on Android 12).
- The Performance Metrics export (Privacy settings) and `dumpsys gfxinfo` per-frame histograms were
  not collected; jank % and frame p90 are.
- Alternate languages are quick-toggle targets in all builds; config B therefore loads en + es, and
  fr/de are configured only.
- Language packs, voice packs, GIF packs or custom themes stored outside the full backup: none were
  measured, and the uninstall removed any such pack from the phones (see Restore).

## Restore

Before the first uninstall a Full Backup was exported on each phone through Settings → Backup &
Restore → Export Full Backup (into `/sdcard/Download/`, pulled to the host). At the end each phone
got an uninstall + fresh RC1 install, the backup was imported through Import Full Backup, a new
export was compared with the original key by key, and the re-export was deleted again (the
original backup file is back in Download under its own name, sha256 unchanged).

- **Pixel 8 Pro**: restored 21 settings, 802 custom words, 18 disabled words, 1 swipe priority,
  5,796 clipboard entries, 24 media files. Re-export: 201 of 202 preferences equal
  (`look_aurora_motion` is dropped on import on purpose, a deprecated key in `SettingsValidation`);
  2 clipboard limit keys come back as String instead of Int (accepted and repaired by Config);
  short swipes, custom/disabled words, swipe priorities, user vocabulary (4,794), all learned
  bigrams/trigrams with equal frequencies, 5,683 history + 65 pinned + 48 todo entries and the 24
  media files identical. 2,952 English bigram and 386 trigram `probability` values differ (derived
  values recomputed on import; the frequencies match). The learned n-grams include fa/he, so this
  phone may have had language packs installed; packs are not in a full backup and are gone.
- **Saga**: 5 settings applied (the rest equal defaults), 63 clipboard entries; re-export: 197/197
  preferences, short swipes, dictionaries and the 63 entries identical.
- **Note10+**: 7 settings, 33 entries + 1 duplicate (the current OS clip, captured first by the fresh
  app); re-export: 200/200 preferences equal in value (3 clipboard limit keys String instead of Int),
  short swipes, dictionaries and the 34 entries identical.

Every phone: default IME, enabled IMEs, auto-rotate / user rotation, stay-awake and Play Protect's
adb check read back identical to the values recorded at checkout; only the tabs I opened in Chrome
were closed (tab lists identical); the fake clipboard files and `/data/local/tmp` files removed; an
IN row closes each OUT row in `/sdcard/agent-sharing.md`.
