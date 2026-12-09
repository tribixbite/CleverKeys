# Latency, power and RAM on the GrapheneOS Pixel 8 Pro (2026-12-09)

Status: measured, one phone, one run per cell unless stated. Found and fixed on `develop`: the
swipe trail filled HWUI's GPU cache (~200 MB of PSS after a few swipes).

## Setup

- **Phone:** Pixel 8 Pro, GrapheneOS, Android 17 (API 37), 1008x2244 at density 360, on AC.
  Brightness pinned manual 100 for the runs (restored to auto afterwards).
- **Builds:** locally built minified release builds of `develop`. They're AOT-compiled
  (`status=speed`), unlike the debug test APK, which runs interpreted on GrapheneOS.
  - **verbose:** `LOCAL_BUILD=true`, which logs typed text. This is the build whose logcat gives
    the latency numbers.
  - **quiet:** the same code without verbose logging.
  - **fixed:** verbose, with the trail fix below.
- **Field:** a `data:` page in Vanadium holding one textarea. The IME is never measured with its
  own Settings in front.
- **Input:** one `monkey -f` script of taps and continuous swipe paths through the key centres
  (`DispatchPointer` moves every 18 px / 8 ms). Each 90 s run replays the script, which has
  126 taps and 36 swipes per pass, at monkey's pace. `monkey` turns `accelerometer_rotation` on;
  it was reset after every run.
- **Power:** Perfetto `android.power` rails, with no root needed. The rail groups are:
  - display: `VSYS_PWR_DISPLAY` + `L22M_DISP` + `S6M_LLDO1`;
  - CPU: CPUCL\*;
  - mem: MIF + DDR.

  Totals are the whole phone, Vanadium and the radios included.
- **CPU:** CleverKeys' utime + stime from `/proc/<pid>/stat`, in seconds over the window.
- **Memory:** `dumpsys meminfo` at the end of the window.
  - On GrapheneOS, hardened_malloc's native heap shows as **Unknown**, and "Native Heap" reads 0.
  - Graphics is `GL mtrack` + `EGL mtrack`, i.e. GPU memory.
- **Latency** is read from the verbose log, so it's only available on verbose builds:
  - **swipe:** finger up (`Path: SWIPE_TYPING completion`) to the word's commit
    (`SuggestionHandler … isSwipe=true`);
  - **tap:** key up (`onTouchUp START`) to `WordPredictor: Final predictions`.

## Results

| Run | s | Total mW | Display | CPU rails | GPU | Mem | CK CPU s | PSS MB | Graphics MB | Frames (janky) | Swipe p50/p95 ms | Tap→predictions p50/p95 ms |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| keyboard shown, idle, en | 60 | 818 | 426 | 75 | 4 | 44 | 0.02 | 334 | 152 | 0 | - | - |
| typing, en | 90 | 2242 | 1061 | 603 | 31 | 166 | 51.1 | 567 | 294 | 4976 (123) | 31/57 | 4/26 |
| typing, en, repeat | 90 | 2119 | 1037 | 581 | 32 | 160 | 51.7 | 494 | 283 | 4977 (128) | 36/61 | 3/22 |
| AOSP LatinIME, same script (no gesture typing) | 90 | 1876 | 1035 | 355 | 35 | 130 | 32.6 | 184 | 84 | 6190 (107) | - | - |
| typing, en + de (Multi-Language) | 90 | 2217 | 1078 | 621 | 33 | 169 | 57.1 | 535 | 281 | 5424 (104) | 40/79 | 7/37 |
| Aurora scene, untouched, motion already idle | 60 | 878 | 496 | 85 | 4 | 49 | 0.28 | 236 | 41 | 7 | - | - |
| Aurora scene, untouched, moving ("Keep Moving For" 600 s) | 60 | 1175 | 679 | 143 | 12 | 67 | 3.3 | 231 | 39 | 320 (14) | - | - |
| typing, en + de, Aurora | 90 | 2369 | 1100 | 740 | 41 | 191 | 54.8 | 523 | 292 | 4994 (126) | 38/71 | 5/33 |
| same, **quiet** build | 90 | 2409 | 1098 | 743 | 42 | 194 | 54.9 | 504 | 287 | 4995 (135) | - | - |
| same, **fixed** build | 90 | 2201 | 1093 | 609 | 37 | 171 | 53.6 | **307** | **100** | 5000 (145) | 35/75 | 5/31 |
| GIF panel, 6 Discord packs (5232 GIFs), paging every 1.4 s | 60 | 1914 | 1168 | 271 | 27 | 113 | 23.4 | 345 | 134 | 4259 (25) | - | - |
| voice dictation, ~22 s of speech in a 30 s window (Moonshine v2 tiny) | 30 | 1633 | 937 | 300 | - | 114 | 5.2 | 445 (419 after) | - | - | - | - |

What the table shows:

- **Verbose logging costs nothing measurable.** The quiet and verbose builds of the same code
  agree within noise on CPU (54.9 vs 54.8 s), power and memory.
- **A second language costs 10–20 ms per swipe.** Multi-Language (en + de) moves swipe p50/p95
  from 31–36/57–61 to 40/79 ms, and tap → predictions from 3–4/22–26 to 7/37 ms. It also adds
  ~6 s of CPU per 90 s.
- **Scene motion is the step this hardware is known for.** Aurora moving costs +297 mW over the
  same scene still: display +182, CPU +58, mem +18, GPU +8. That's within the 180–360 mW of the
  November rounds (`docs/specs/scene-backdrops-and-power.md`). Untouched with motion idle, the
  scene costs +60 mW over a still keyboard, mostly display.
- **Cold start, en + de:** contraction tables 1 ms, en dictionary 115 ms (98,098 words), de 55 ms,
  CTC trie en 235 ms, de 149 ms, static context LM 9 ms.
- **GIF import:** each 100 MB Discord pack takes ~0.9 s from "Importing" to "imported" (753–981
  GIFs each), 1.7–1.9 s wall from the VIEW intent. Paging the panel is the heaviest non-typing
  state: ~39 % of a core decoding animated WebP.
- **Voice:**
  - The engine loads in 203–246 ms (45 MB model, CPU EP, 2 threads).
  - Dictation through the phone's own speaker at media volume 17/25 transcribed the 31-word
    LibriSpeech pair (6930-76324-0005 + 0012) with 3, then 2, word errors. The errors were
    the→"But", "we'll" dropped or →"or", and a→"her" once. Punctuation and capitals were added.
  - At volume 8 the microphone heard too little and nothing was committed.
  - Listening adds ~220 mW on the CPU rails. PSS was 445 MB while listening and 419 MB after; the
    engine stays loaded.
- **Where typing CPU goes.** Per-thread ticks over one pass of the script: RenderThread 45 %, main
  thread 34 %, predictor pool 6 %, Mali driver 4 %. Rendering, not prediction, dominates. Not
  followed up here.
- **Every tap predicts 1.27 times on average.** The second run comes from `synchronizeWithCursor`
  about 120 ms later, with the same prefix and the same result.

## Finding: the swipe trail filled the GPU cache (fixed on `develop`)

Graphics memory grew from 14 MB to ~250 MB within 15 swipes and stayed there. That's where the
2026-12-06 benchmark's "Graphics PSS includes GPU memory (~250 MiB for every build)" on this phone
came from. `dumpsys gfxinfo` put it in Skia's scratch cache: `Scratch: Surface 198.6 MB (6754
entries)`, capped only by HWUI's budget (193 MB on this screen).

GPU memory after 15 swipes from a fresh process (`GL mtrack`), and scratch surfaces:

| Build / trail effect | GL mtrack | Scratch surfaces |
|---|---|---|
| None | 14 MB | 19 |
| Solid (one stroked Path) | 61 MB | 218 |
| Sparkle (default), before | 251 MB | 6754 |
| Sparkle, particles as a sprite | 237 MB | 1600 |
| Sparkle, sprite + halo as stacked Path strokes | 205 MB | 925 |
| **Sparkle, fixed: sprite + segments in one layer** | **85 MB** | **55**, unchanged after 30 swipes |

There were three causes, each confirmed by the row it removed:

1. **Blurred particles.** The sparkle particles were drawn with the trail paint, which carries the
   glow's `BlurMaskFilter`. That made each particle a blurred circle with its own GPU mask, three
   per path point, every frame. The pulse changes their size, so no mask is reused.
   Fix: one pre-blurred sprite drawn scaled (`SparkleParticles`, `SparkleSprite`).
2. **Blurred trail line.** The trail line's `BlurMaskFilter` rendered through a mask the size of
   the path's bounds, which grow every frame.
3. **The Path itself.** A long anti-aliased stroked `Path` is rasterised through a software mask
   of its bounds even without a blur. Five strokes per frame gave 925 entries.
   Fix for 2 and 3: the halo is `TrailGlow.PASSES` wider, fainter rings. Every stroke is drawn
   as round-cap line segments, which are convex and anti-aliased analytically, into one
   full-view layer. The layer is the same size every frame, so its target is reused. Inside it,
   SRC blending stops a segment's overlap with its neighbour from darkening the joint.

With the fix, the bilingual Aurora typing run used 307 MB PSS instead of 523, 100 MB Graphics
instead of 292, and 168 mW less in total (CPU rails −131, mem −20). Swipe latency was unchanged
within noise. Janky frames were 145 against 126 and p99 24 ms against 21. That may be the
full-view layer's fill or noise; one run each.

The look was compared mid-swipe from screenshots: the same core, particles and halo, with the halo
slightly wider and more even.

Tests: `SparkleParticlesTest` pins the particle placement, size and alpha to the old loop's
formula over 300 points × 3 particles × 3 times. `TrailGlowTest` pins the ring widths and alphas.
Neither can see a GPU mask; the device numbers above are the evidence for that.

## Smaller findings

- **The share/VIEW intent for any zip goes to the GIF importer** (`SettingsGifHandlers.kt`
  `handleGifPackShareIntent`). Opening a voice pack (or language pack) from a file manager
  extracts the whole archive into cache, then fails with "invalid manifest.json"
  (`JSONException: No value for pack_id`). No crash, but the user is told the wrong thing.
  Candidate: read the manifest's kind first and route it to the matching importer.
- **AppCompat warnings when the GIF panel opens.** Every open logs a burst of
  `E ThemeUtils: GifGroupButtonsBar$a is an AppCompat widget that can only be used with a
  Theme.AppCompat theme`: an AppCompat button inflated in the IME's non-AppCompat context.
  Its tint and styling may not be what the code expects.
- **The one-time microphone grant doesn't fit an IME.** With "Only this time", Android killed
  the keyboard process once Settings went to the background. The voice key then opened
  `MicPermissionActivity` to ask again.
- **Vanadium blocks plain-http LAN pages** behind a "Continue to site" interstitial and a
  local-network permission. `data:` URLs need neither, so test pages are delivered that way.

## Limits

One phone and one run per cell. Display power swings by hundreds of mW with on-screen content, so
compare the CPU, GPU and mem groups between runs, not the totals. The latency numbers are what the
verbose log can time: the finger-down to finger-up part of a swipe is not in them, nor is drawing
the committed text. The synthetic swipes are straight lines through key centres ("typing" decoded
as "topping"), so they say nothing about accuracy.
