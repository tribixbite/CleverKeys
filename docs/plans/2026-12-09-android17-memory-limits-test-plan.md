# Android 17 app memory limits: review and CleverKeys memory test plan (2026-12-09)

Status: research and planning; implemented in part (§6.1, §6.1b). Nothing was built, run or measured for this plan; no repo
file was edited. Code references are to the `develop` worktree at `039de9a01`
(`/data/data/com.termux/files/home/git/swype/cleverkeys-wt/develop`); `P/` =
`src/main/kotlin/tribixbite/cleverkeys/`.

Source tiers used below:

- **[read]**: I fetched the page and the quote is copied from it (the behaviour-changes page, the
  AOSP Memory Limiter page, the "Set app memory budgets" page).
- **[sub]**: fetched by a research subagent and quoted in its report; I did not re-fetch the page.
  Treat the wording as very likely right and re-check before citing it in a published doc.
- **[infer]**: my inference. Not stated by any page.

Headline: the published platform limits are far above anything CleverKeys has been measured at.
The tightest tier is 1,024 MiB for a not-visible package on a 4 GB phone; the Pixel 8 Pro's tier is
4,096 MiB. CleverKeys' largest measured figure is 567 MB PSS, of which ~290 MB was GPU memory that
the limiter does not count. The limiter is a backstop against leaks, so the suite below is built
around leak slopes, a margin check in the OS's own accounting, and recovery after a kill, not
around squeezing the steady state.


## 0. Measured after the plan was written (Pixel 8 Pro, GrapheneOS, API 37, 2026-12-09)

Read with adb as the shell user, nothing changed:

- `am memory-limiter status`: `enabled limits=true killing=true ignored=none`;
  `visible: mem=8192MB`, `not-visible: mem=4096MB` (swap 4096 MB each). **GrapheneOS enforces the
  limiter**, with the 12 GB tier the docs give. The open question in §1.6 / top-10 item 1 is settled
  for this phone.
- The keyboard's UID cgroup is `/sys/fs/cgroup/apps/uid_10200/` and is readable from `adb shell`:
  `memory.high` = 4,294,967,296 (the not-visible 4,096 MiB; the keyboard was hidden, procState 7,
  oom adj 201), `memory.max` = max.
- `memory.current` = 708,976,640 B (676 MiB): **anon 94 MiB, file 582 MiB** (inactive_file
  537 MiB), shmem 4 KiB, swap 0. `memory.peak` = 1,004,687,360 B (**958 MiB**).

What that changes in §2: the counted figure is not PSS minus Graphics. The cgroup is charged for
page cache the UID read or wrote, and this process had imported six ~100 MB Discord GIF packs and a
45 MB voice pack earlier in the day. That cache is reclaimable (reclaim comes before a kill), so it
is not a kill risk on this phone, but the 958 MiB peak would sit at 94 % of the 4 GB tier's
1,024 MiB limit, past its 90 % reclaim threshold. Consequences for the suite below:
- Steady-state and leak tests should read `memory.stat` `anon` (and `memory.swap.current`), the
  part that can only be freed by killing, alongside `memory.current`.
- Add a pack-import peak test: import the largest pack with `memory.peak` reset (or sampled), on a
  manual 1 GB limit (`am memory-limiter manual -u <uid> 1GB`, restored with `none`), and assert the
  import completes and the process survives. Candidate production change: avoid reading the zip
  twice (extract-then-validate); whether page-cache dropping (`posix_fadvise(DONTNEED)`) is
  reachable from the app was not checked.
- `memory.peak` is the cheapest "high water since process start" signal for a device script.

---

## 1. What Android 17 changes

### 1.1 The behaviour change itself

https://developer.android.com/about/versions/17/behavior-changes-all#app-memory-limits **[read]**

- Applies to all apps on Android 17 regardless of `targetSdkVersion` (page preamble: "apply to
  *all apps* when they run on Android 17, regardless of `targetSdkVersion`").
- "Android 17 introduces app memory limits based on the device's total RAM to create a more stable
  and deterministic environment for your apps and Android users. These limits focus on memory
  leaks and other outliers before they trigger system-wide instability resulting in UI stuttering,
  higher battery drain, and apps being killed. While we anticipate minimal impact on the vast
  majority of app sessions, we recommend the following memory best practices, including
  establishing a baseline for memory."
- Exit reporting: "Starting in Android 17 QPR2 (API level 37.2), call `getReason()` and match
  `REASON_MEMORY_LIMITER` (`17`) directly without requiring `"MemoryLimiter:AnonSwap"` in
  `getDescription()`. On Android 17.0 (API level 37.0) and Android 17 QPR1 (API level 37.1),
  `getReason()` returns `REASON_OTHER` and `getDescription()` contains `"MemoryLimiter:AnonSwap"`
  along with other information."
- "You can also use trigger-based profiling with `TRIGGER_TYPE_ANOMALY` to get heap dumps that are
  collected when the memory limit is hit."
- Testing: "You can use Android Debug Bridge (`adb`) to adjust or disable the memory limits on any
  device that imposes them. ... (These commands have no effect on a device which does not impose
  memory limits.)"
  - `am memory-limiter ignore <uid>|none|all`
  - `am memory-limiter manual <pid> <limit>|max|none`
  - `am memory-limiter status`: "The status includes the memory limits imposed on visible and
    non-visible processes."
  - `manual`: "The memory constraint is specified as an integer number of MB; for example, passing
    `30` specifies that the process is limited to 30 MB of memory."

The page gives no numbers, no statement of what memory counts, and nothing about services or
input methods. Those come from the pages below.

### 1.2 How the limit is computed and enforced

https://source.android.com/docs/core/perf/memory-limiter (last updated 2026-12-02) **[read]**

- Mechanism: "a system service that monitors and limits the memory usage of application processes
  using Linux cgroup v2."
  - "`memory.high`: A soft reclaim threshold applied to the package UID cgroup, or to a process PID
    cgroup when a per-process memory budget is active. Defaults to 90% of the platform memory
    limit unless tightened by a memory budget. When exceeded, the kernel throttles allocations and
    reclaims pages from that cgroup."
  - "`memory.max`: A hard memory ceiling applied to the package UID cgroup at 100% of the platform
    memory limit. If reclaim can't keep memory usage under `memory.max`, the kernel terminates the
    out-of-memory process."
  - "`memory.swap.max`: Limits the maximum swap space, such as ZRAM, that each process PID cgroup
    can use."
  - So: the memory limit is **per package UID** (all processes of the app together); the swap limit
    is per process.
- Scaling with RAM (`/system/etc/memory-limiter-config.xml`; `MemTotal` from `/proc/meminfo`, MiB):

  | Target RAM | MemTotal range | Visible `memory.max` | Not-visible `memory.max` | Swap (both) |
  |---|---|---|---|---|
  | 16 GB | [14336, 18432) | 10,240 | 5,120 | 5,120 |
  | 12 GB | [9216, 14336) | 8,192 | 4,096 | 4,096 |
  | 8 GB | [6800, 9216) | 5,120 | 3,072 | 3,072 |
  | 6 GB | [4800, 6800) | 4,096 | 2,048 | 2,048 |
  | 4 GB | [3200, 4800) | 2,048 | 1,024 | 1,024 |

  "For devices with `MemTotal` less than 3,200 MiB or at least 18,432 MiB, the Memory Limiter
  doesn't apply default platform limits". `memory.high` is 90 % of each figure (the page's 8 GB
  example: `visible: memHigh=4608MB memMax=5120MB`, `not-visible: memHigh=2765MB memMax=3072MB`).
- Visible vs not-visible: "`TOP`, `BOUND_TOP`, `IMPORTANT_FOREGROUND`, `TOP_SLEEPING`" are
  `visible`; `FOREGROUND_SERVICE`, `BOUND_FOREGROUND_SERVICE`, `IMPORTANT_BACKGROUND`,
  `TRANSIENT_BACKGROUND`, `BACKUP`, `SERVICE`, `RECEIVER`, `HEAVY_WEIGHT`, `HOME`, `LAST_ACTIVITY`
  and every `CACHED_*` state are `not-visible`; `PERSISTENT`/`PERSISTENT_UI` are "Unrestricted".
- At the limit: "When an app crosses its `memory.high` limit, the kernel evicts the app's clean
  file-backed memory and swaps out its inactive anonymous memory to keep the app within the limit.
  As a result of this page eviction and swap activity, the app might experience temporary
  execution throttling, but it continues to run. In extreme situations, such as an uncontrolled
  memory leak where the app continues allocating memory past `memory.max` or after swap space is
  exhausted, the app fails to allocate memory and is terminated."
- Who is covered: "applies the platform limits on this page to app processes (UID >= 10000)";
  "including preinstalled system and OEM apps"; "Production builds must not ship allowlists,
  per-app overrides, or global switches that disable platform memory limits or app memory budgets."
- Requirements: "the device kernel must enable cgroup v2 and the `memory` controller".
- Shell: "Running `adb shell am memory-limiter status version` prints `2` when the two-threshold
  Memory Limiter is enabled, or `0` when disabled." `manual`: "overrides the calculated
  `memory.high`, `memory.max`, and `memory.swap.max` limits with a custom integer ceiling up to
  the target's configured limits. Pass a PID, with or without `-p`, to target a single process, or
  pass `-u <UID>` to target all processes in a package UID. Specify the size in bytes, append `MB`
  for MiB or `GB` for GiB, or pass `none` to clear an override. For backward compatibility, bare
  integers under 20 without a suffix are interpreted as MiB". "Manual process overrides apply only
  for the lifetime of that specific process instance." "A manual override can't exceed physical
  system limits."

The first Android 17 release differs from that page. From the `android-17.0.0_r1` source
(`services/core/.../am/MemoryLimiter.java`, `MemoryLimiter.md`,
https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-17.0.0_r1/services/core/)
**[sub]**:

- Per process, soft limits only (`memory.high` + `memory.swap.max`, no `memory.max`).
- Kill rule: "If the sum of a process's anon memory and swap exceed the sum of `memory.high` and
  `memory.swap.max` then MemoryLimiter will generate a third atom. The process will be notified via
  the ProfilingManager service and 30s later the process will be killed." The metric is
  `anon + shmem` from `memory.stat` plus `memory.swap.current`; this is the "AnonSwap" in the exit
  description. system_server does the kill (`killPids`, reason `"MemoryLimiter:AnonSwap"`).
- Config was `/vendor/etc/memory-limiter-config.xml` and "if it does not exist, MemoryLimiter is
  disabled", which is why it started on Pixels. The sample config in the source gives
  8192/4096 MiB for MemTotal ≥ 14336 and 6144/3072 for ≥ 10240; the values Pixels shipped were
  not found.
- `manual` took a percentage in r1 ("Set a 10% limit for PID 1234"), not MB.
- Knobs in r1: aconfig flags `memoryLimiterEnable`, `memoryLimiterTrigger`, `memoryLimiterSwap`;
  DeviceConfig namespace `activity_manager`, keys `memory_limiter_disable_limits` and
  `memory_limiter_disable_kill`.

Rollout **[sub]**
(https://android-developers.googleblog.com/2026/08/app-broader-memory-limits.html): "In Android
17, we introduced per-app memory limits, starting with Pixel devices… Over the coming year, an
increasing number of manufacturers will leverage the Android per-app memory limits across their
portfolio of device RAM configurations from 4GB to 16GB+ devices."

### 1.3 Which memory counts

- **[sub]** `MemoryBudgetManager` reference
  (https://developer.android.com/reference/android/app/MemoryBudgetManager): "Anonymous
  allocations, most commonly the Java heap and native heap. File-backed pages (such as files
  mapped into memory or cached by the process)… shared memory segments… charged to the first
  process that maps or allocates it. The tracked memory usage does *not* include native graphics
  buffers or DMA-BUFs."
- **[sub]** https://developer.android.com/topic/performance/memory/guide/concepts: "It's what the
  system limits. The memory limits and memory budgets that Android applies to apps act on memcg
  charge." "Each page is charged exactly once, to the memcg of the process that first brought it
  into memory… Pages that Zygote preloads are charged to Zygote, not to your app."
  "`memory.current` counts file pages that your app reads without mapping them". "Graphics memory,
  such as the buffers behind hardware bitmaps, generally isn't charged to your app's memcg."
- **[read]** budgets page: "All megabyte (MB) attributes use binary units (1 MB = 1,048,576 bytes)
  and map to the Linux cgroup `memory.current` charge (which excludes shared memory from the
  Zygote)." Reclaim order when over: "Clean file-backed pages (such as inactive code and mapped
  assets) are evicted first… Dirty file-backed pages are written back to storage and evicted…
  Anonymous memory pages (such as heap allocations) are compressed and swapped to zRAM."
- **[sub]** same budgets page: "Software bitmaps count toward `Native Heap` and your budget, while
  hardware bitmaps and `Graphics` don't."

For CleverKeys **[infer]**:

| Memory | Counted? | Why |
|---|---|---|
| Java heap (dictionaries, tries, static LM) | yes | anonymous |
| Native heap (ORT sessions and arenas, software `Bitmap` pixels, SQLite) | yes | anonymous |
| ONNX model bytes | yes, as heap | `ModelLoader` reads the model into a `ByteArray` (`P/onnx/ModelLoader.kt:39`, `:193`) and ORT copies it; the voice engine opens by path (`MoonshineV2StreamingEngine.kt:551`) and ORT reads it into its own heap. Neither is an mmap of the file |
| File pages first read by the app (GIF pack zips during import, `pack.db`, WebP thumbnails, dictionary and model files, APK code) | yes, but evicted first | page cache charged to the reader |
| ashmem / memfd / shmem | yes | 17.0's kill metric is `anon + shmem` |
| GPU memory (`GL mtrack`, `EGL mtrack`), hardware bitmaps, `SurfaceControl` buffers (`SceneOverlay`), dmabuf | no | "does not include native graphics buffers or DMA-BUFs" |

So `dumpsys meminfo` total PSS overstates the limiter's view by the Graphics row, and understates
it where the app is the first reader of a large file.

### 1.4 Does it apply to an IME?

- Yes, as a normal app UID (≥ 10000). No exemption for input methods is documented.
- Which class: no page states the platform class of an IME. The budgets page names it once
  **[read]**: "**Perceptible**: The process is perceptible to the user but doesn't host a visible
  window (for example, hosting a media playback foreground service, an active background download,
  turn-by-turn navigation, or an active input method)." That is the app-declared budget bucket,
  not the platform limit class.
- **[infer]** The system binds the current IME with a foreground-service-class binding, so its
  process state while shown is expected to be `BOUND_FOREGROUND_SERVICE` (or
  `IMPORTANT_FOREGROUND`/`IMPORTANT_BACKGROUND` depending on the binding flags in use). Of those
  only `IMPORTANT_FOREGROUND` maps to `visible`. Plan for the **not-visible** limit. CleverKeys'
  Settings activities run in the same process and UID (`AndroidManifest.xml` declares no
  `android:process`), so with Settings in front the package is `TOP` and gets the visible limit.
  Confirm on the Pixel: `dumpsys activity processes tribixbite.cleverkeys | rg 'curProcState|state:'`
  with the keyboard shown, hidden, and with Settings open.
- **[sub]** manage-app-memory page: "`IMPORTANCE_CACHED`… In this state, the OS `MemoryLimiter`
  won't terminate the app for exceeding its app-specific memory threshold." (The AOSP page says
  cached processes "retain the `not-visible` platform limit". The two statements are about
  different limits; unresolved.)

### 1.5 `onTrimMemory`, exit info and the related APIs

- **[sub]** https://developer.android.com/topic/performance/memory/manage-app-memory: "focus
  exclusively on the `TRIM_MEMORY_UI_HIDDEN` and `TRIM_MEMORY_BACKGROUND` events. (Beginning with
  Android 14, the system no longer delivers notifications for the other, legacy constants. Those
  constants were formally deprecated in Android 15.)"
- **[sub]** https://developer.android.com/reference/android/content/ComponentCallbacks2:
  `TRIM_MEMORY_RUNNING_LOW`/`RUNNING_CRITICAL`/`RUNNING_MODERATE`/`MODERATE`/`COMPLETE`: "Apps are
  not notified of this level since API level 34". Android 17 changes nothing here: there is still
  no callback while the keyboard is on screen.
- **[sub]** https://developer.android.com/reference/android/app/ApplicationExitInfo:
  `REASON_MEMORY_LIMITER` (17): "Application process was killed because it exceeded the system
  memory limits." `REASON_LOW_MEMORY` (3): "…killed by the system low memory killer, meaning the
  system was under memory pressure at the time of kill." `getDescription()`: "only intended to be
  human-readable and the system provides no guarantees that the format is stable across devices or
  Android releases." `getPss()`/`getRss()`: "the value from last sampling on the process, it's NOT
  the exact memory information prior to its death".
- **[sub]** https://developer.android.com/about/versions/17/features: "When an app breaches
  OS-defined memory limits, the anomaly trigger allows developers to receive app-specific heap
  dumps… This API callback occurs prior to any system imposed enforcements."
  `ProfilingTrigger.TRIGGER_TYPE_ANOMALY` (value 8), registered with
  `ProfilingManager.addProfilingTriggers` + `registerForAllProfilingResults`; default cooldown 12 h.
  Local testing (https://developer.android.com/topic/performance/tracing/profiling-manager/debug-mode):
  `adb shell device_config put profiling_testing system_triggered_profiling.testing_package_name <pkg>`,
  `adb shell cmd profiling_service trigger <trigger_type> <pkg>`, `adb shell dumpsys profiling_service`.
- New in API 37.2:
  - **[read]** manifest `<memory-budget android:maxMb android:state="foreground|perceptible|background">`:
    "`<memory-budget>` declarations take effect on devices running Android 17 QPR2 (API level
    37.2) and higher. On lower Android versions, the platform manifest parser ignores unrecognized
    XML elements". "When your app goes over its budget, the system doesn't terminate it. Instead,
    it reclaims memory that your app hasn't used recently". A budget "sets `memory.high` and can't
    exceed the platform limit for the same process state" (AOSP page).
  - **[sub]** `android.app.MemoryBudgetManager`: `getPackageBudgetBytes()` (the limit, or
    `LIMIT_IS_DISABLED`), `getPackageCurrentUsageBytes()`, `getProcessCurrentUsageBytes()`,
    `set/clearProcessBudget`, and an over-budget listener debounced to once per second. **[read]**
    "Apps can register a listener to be notified when memory usage exceeds the budget threshold.
    The listener lets the app perform proactive cleanup, such as clearing in-memory bitmap caches".
    This is the only on-screen memory signal an app can get on Android 17, and only against a
    budget the app set itself.
  - **[read]** cgroup files "`memory.current`, `memory.events`, `memory.events.local`,
    `memory.stat`, and `memory.high`… must be readable by the owning app UID", and "reading an
    app's cgroup directory from the shell can require `adb root`". An instrumented test runs in
    the app's UID, so it can read `/sys/fs/cgroup/apps/uid_<uid>/memory.current` itself.
- `ActivityManager` gained no limiter API **[sub]**; `getHistoricalProcessExitReasons`,
  `getMyMemoryState`, `getMemoryInfo`, `getMemoryClass` are unchanged.

### 1.6 Unknown or unclear

1. Which limiter generation the GrapheneOS Pixel 8 Pro runs (37.0/37.1 anon+swap with a 30 s
   delayed kill, or the 37.2 two-threshold design), and whether GrapheneOS ships a limiter config
   at all. First command of any device work: `am memory-limiter status` and
   `am memory-limiter status version`.
2. The values Pixels shipped on 17.0/17.1 (not found).
3. The process state, and so the limit class, of a shown and of a hidden IME (§1.4).
4. Whether `manual <limit>` sets `memory.high` and `memory.max` to the same value (the text says
   it overrides all three "with a custom integer ceiling"). Read the cgroup files after setting it.
5. Whether `REASON_MEMORY_LIMITER` on 37.2+ is produced by the kernel memcg OOM kill, by the older
   delayed kill, or both **[sub: not found]**.
6. Whether the anomaly heap dump is Java-only (the blog implies Java; no page says native).
7. Whether an IME process receives `TRIM_MEMORY_UI_HIDDEN` when its window hides. CleverKeys logs
   every level (`P/CleverKeysService.kt:654`), so one hide on a phone answers it. **Answered 2026-12-10: yes** (Pixel 8 Pro, API 37: `onTrimMemory level=20` on
   each hide during the memory suite, releasing BACKDROP_CACHE, EMOJI_KEYWORDS, VOICE_ENGINE).
8. The API 37 diff page and source newer than `android-17.0.0_r1` were not read.

---

## 2. Exposure

### 2.1 Measured footprint against the limit

Pixel 8 Pro, Android 17, release builds, `dumpsys meminfo` PSS
(`docs/eval/2026-12-09-graphene-pixel-latency-power-ram.md`,
`docs/eval/2026-12-06-device-benchmarks-v150-premem-rc1.md`). "Counted" is PSS minus Graphics: an
upper estimate of the anonymous part, **not** a measurement of `memory.current`, which nobody has
read yet for this app.

| Scenario | PSS MB | Graphics MB | Counted (est.) | Share of 4,096 (Pixel, not-visible) | Share of 1,024 (4 GB tier) |
|---|---|---|---|---|---|
| Keyboard hidden + 30 s, en / four languages (RC1) | 136 / 162 | small | ~135 / ~160 | 3–4 % | 13–16 % |
| Shown idle, en (before trail fix) | 334 | 152 | ~180 | 4 % | 18 % |
| Typing, en (before trail fix) | 494–567 | 283–294 | ~210–275 | 5–7 % | 21–27 % |
| Typing, en + de, Aurora, **fixed** | 307 | 100 | ~207 | 5 % | 20 % |
| GIF panel paging, 6 packs | 345 | 134 | ~211 | 5 % | 21 % |
| Voice listening, tiny pack | 445 (419 after) | not recorded | ≤ 445 | ≤ 11 % | ≤ 43 % |
| Clipboard pane on a 5 MB history (RC1) | 177–199 | n/a | ≤ 199 | 5 % | 19 % |

Per-consumer sizes from the code and earlier audits:

| Consumer | Size | Bound and release | Evidence |
|---|---|---|---|
| Tap dictionary, primary | en 18 MiB Java (11-26 audit; less after the 12-05 work: en live 45 MiB total) | dropped on service shutdown | `P/WordPredictor.kt`, `RetiredPredictorReleaseTest` |
| Secondary dictionary | de 11.8 MiB | loaded after first frame; unloaded on disable | `P/PredictionCoordinator.kt:172` |
| CTC lexicon tries | en 28 MiB, de 14.8 MiB (11-26; smaller since 12-05) | primary + secondary only (`CtcEngineAdapter.kt:603`); released at `TRIM_MEMORY_BACKGROUND` | `P/InputCoordinator.kt:430-443` |
| CTC ONNX encoders | "~3 MB of native memory" each | at most 2 live, eviction closes (`CtcEngineAdapter.kt:243`, `:276-283`); XNNPACK-first (`P/onnx/ModelLoader.kt:355-363`) | |
| Lexicon rebuild peak | +50 MiB (language toggle), +67 MiB (one custom word) on the 11-26 build | transient | `docs/audit/2026-11-26-memory-analysis.md` |
| Static context LM | 0.69 MiB with the bigram model | flat arrays | `P/StaticContextLm.kt:65-93` |
| Voice engine (Moonshine, ORT arena on) | "~130 (tiny) / ~220 MB (small) higher" RSS while loaded | freed 60 s after the last dictation (`VoiceInputController.kt:412`, `:448`) or on service destroy (`:179`); **not** on trim | `MoonshineV2StreamingEngine.kt:536-547` |
| GIF thumbnails | 32 MB Coil cache per `GifGridManager` (`P/gif/GifGridView.kt:62-71`), 200 px decodes (`:319`) | `destroy()` exists (`:237-240`) and has no caller | `P/KeyboardReceiver.kt:571` is the only reference |
| Clipboard media | 10 MB per item on disk (`ClipboardMediaManager.kt:607`), 80 px thumbnails (`:603`) | decode by `inSampleSize` | |
| Scene backdrops | 24 MB LRU of paintings (`P/theme/BackdropDrawable.kt:1217`) + `SceneOverlay` hardware buffers (not counted) | trimmed to one painting on trim (`:1253-1259`) | |
| Emoji keyword index | 7.7 MiB before the array rewrite | lazy; released at `UI_HIDDEN` | `P/emoji/EmojiKeywordIndex.kt:260` |
| HWUI / GPU | 85–100 MB after the trail fix, ~250 before | HWUI's own budget (193 MB on this screen) | not counted by the limiter |

### 2.2 Combinations

Worst plausible stack in one process **[infer, summed from the rows above]**: bilingual typing
(~210) + a lexicon rebuild in flight (+67) + the small voice pack still loaded (+220) + two Coil
caches because the previous `GifGridManager` was never destroyed (+64) + backdrop cache (+24)
≈ **590 MiB counted**, plus the page cache of whatever was just imported (each Discord GIF pack is
a 100 MB zip that is read and extracted; those pages are clean or written back and go first).

- Pixel 8 Pro (not-visible 4,096, `memory.high` 3,686): ~16 %. No exposure.
- 8 GB / 6 GB tiers (3,072 / 2,048): 19 % / 29 %. No exposure.
- 4 GB tier (1,024, `memory.high` 921): ~64 % before file cache. A 100 MB pack import on top
  reaches ~75 %; six in a row could touch `memory.high`, where the cost is reclaim throttling in
  the keyboard process (jank), not a kill. Under 3,200 MiB `MemTotal` there is no platform limit.
- On 17.0/17.1 (anon + shmem + swap against `memory.high + swap.max`) the threshold on a
  12 GB Pixel is of the order of 8 GB by the sample config; file cache does not count there at all.

What would have to go wrong to be killed: a leak of several hundred MiB of **anonymous** memory.
The candidates in this codebase, in order of how much they could hold:

1. An ORT arena that is never freed. The voice skill records 274–540 MB left behind by XNNPACK's
   process-wide allocator; the voice engine avoids XNNPACK, but the CTC encoder still asks for it
   first (`ModelLoader.kt:355-363`), and every `TRIM_MEMORY_BACKGROUND` now closes and later
   re-creates that session (`InputCoordinator.releaseSwipeEngines`). Whether repeated
   close/create grows the arena has not been measured.
2. A retired service retaining its dictionaries (seen twice: 2026-09-10 and 2026-11-26, 18 MiB per
   retained service).
3. `GifGridManager` instances that are never destroyed (32 MB each until collected).
4. The unexplained +19 MiB native after two very long swipes (11-26 audit, candidate 10).

The swipe-trail GPU cache (the 12-09 finding) is the largest thing CleverKeys ever leaked, and the
limiter would not have seen it: it is Graphics. It still matters for lmkd, which looks at the
whole device. That is why the suite keeps a GPU guard that is separate from the limiter checks.

### 2.3 What a kill costs mid-typing

- The keyboard window disappears and the system rebinds the IME. Cold start to first frame was
  264 ms (en) / 299 ms (four languages) on the Pixel, 361 ms on the Note10+; the en dictionary
  (115 ms), CTC trie (235 ms) and encoder load follow, so the first swipe after a restart is slow
  or falls back.
- In-memory state that is gone: the composing word's candidates and autocorrect undo state, the
  latched modifiers, the open pane and its search text, a dictation in progress (the pending
  hypothesis is never committed), and a clipboard row's pending-deletion undo window
  (`P/clipboard/ClipboardPendingDeletion.kt`).
- Learned data not yet written: the bigram, trigram and adaptation stores persist through
  `DebouncedPersister` with a 5 s debounce and a 30 s cap (`P/persist/DebouncedPersister.kt:35`,
  `:38`); the checkpoint is at `onFinishInputView` (`P/CleverKeysService.kt:2089`). A kill
  mid-typing loses at most the last 30 s of learning **[infer from the constants]**.
- Clipboard history capture runs in the same process (`ClipboardHistoryService`), so copies made
  while the process is down are not recorded **[infer]**.
- Text already in the editor belongs to the app and stays **[infer]**; no test proves what happens
  to an uncommitted composing region.
- Nothing tells the user or a bug report why it happened: there is no
  `getHistoricalProcessExitReasons` call anywhere in `src/main` (searched `ExitInfo`).

---

## 3. Proposed dedicated memory suite

Conventions:

- **Counted memory** = the UID cgroup's `memory.current`, with `memory.stat` (`anon`, `file`,
  `shmem`), `memory.swap.current` and `memory.events` (`high`, `max`, `oom`, `oom_kill`). Read
  in-process by a new androidTest helper `MemcgProbe` (path
  `/sys/fs/cgroup/apps/uid_<uid>/[pid_<pid>/]`), falling back to `RssAnon + VmSwap` from
  `/proc/self/status` where the cgroup files are absent. When neither is readable the test logs
  `SKIPPED:` (the audit's "Quality traps" rule: an unlogged assumption is invisible on CI).
- **Java live** = `Runtime` used after two GC passes; **native live** =
  `Debug.getNativeHeapAllocatedSize()` (the voice skill: "not RSS (RSS swings ±50 MB with freed
  pages)"); **graphics** = `Debug.MemoryInfo.getMemoryStat("summary.graphics")` plus the
  `Scratch:` line of `dumpsys gfxinfo`.
- Heap-probe rule from `.claude/skills/device-testing/SKILL.md`: never hold a service object or a
  `WeakReference.get()` result in a long-lived test frame; read on `runOnMainSync` and return
  primitives.
- Thresholds marked *provisional* are ceilings derived from existing PSS figures. Each is replaced
  by 1.25 × the median of the first three runs in the metric named, and that number goes into one
  checked-in table (`src/androidTest/assets/memory-budgets.tsv`) that the tests and the device
  script both read.
- T4 = the 4 GB tier: `memory.max` 1,024 MiB, `memory.high` 921 MiB. It is the reference because
  it is the tightest published limit.

### 3.1 Steady-state budgets

| # | Test | Tier | Measures / asserts (production code) | Threshold and derivation | Fail-first | Cost |
|---|---|---|---|---|---|---|
| A1 | `MemoryBudgetInstrumentedTest#hiddenEnglish` | instrumented (CI API 34–36, phones) | counted + Java live 30 s after hide, en only (`CleverKeysService`, `WordPredictor`, `CtcEngineAdapter`) | Java live ≤ 56 MiB (RC1 44.5–45.2 on three phones × 1.25); counted ≤ 180 MiB *provisional* (hidden PSS 136–203) | load the dictionary twice into a test-held list | 1 min |
| A2 | `#typingEnglish`, `#typingBilingualWithScene` | instrumented | after 30 synthetic swipes + 100 taps: counted, Java live, native live (`InputCoordinator`, `CtcEngineAdapter.decodeAsync`, `SuggestionHandler`, `BackdropDrawable`) | counted ≤ 260 MiB *provisional* (fixed run 307 − 100 graphics = 207, × 1.25); Java live ≤ 88 MiB for four languages (70–71 × 1.25) | set `MAX_LIVE_SESSIONS`/trie memo bound to 8 and rotate languages | 3 min |
| A3 | `#gifPanelPaging` | instrumented, synthetic pack of 300 WebPs | counted and Coil cache size after 20 page turns (`GifGridManager`, `GifDatabase`) | Coil `memoryCache.size` ≤ 32 MiB (the configured cap, `GifGridView.kt:65`); counted growth over the idle keyboard ≤ 80 MiB *provisional* | remove `.maxSizeBytes(...)` | 3 min |
| A4 | `#voiceListeningTiny` | instrumented, `-PtestModels` | native live while a clip is transcribed (`VoiceInputController`, `MoonshineV2StreamingEngine`) | growth over baseline ≤ 165 MiB (the code's own "~130" × 1.25) | `HINT_ARENA`/`HINT_EP` set to XNNPACK through `engineHints` | 2 min |
| A5 | `scripts/memory-suite.sh <ip> budgets` | device script, **release** APK | the eight rows of §2.1 on a phone, three runs each: meminfo App Summary, `GL mtrack`, `/proc/<pid>/status`, `gfxinfo`, and (debug build or root) the cgroup files; writes a TSV and diffs it against the budget table | per-row budget from the table; hard gate: worst stack (A6) | n/a (measurement) | 25 min per phone |
| A6 | `memory-suite.sh <ip> tier4` | device script, Pixel API 37 only | `am memory-limiter manual -u <uid> 1024MB`, then the worst stack of §2.2 (en + de typing, add a custom word, dictate with the small pack, open the GIF panel, import one pack, scene on). Reads `memory.events` before and after; clears the override on exit (`manual -u <uid> none`) | process not killed (same pid), `memory.events` `max` and `oom_kill` unchanged, peak counted ≤ 690 MiB (75 % of T4's `memory.high`; the §2.2 estimate is 590) | allocate and hold 500 MiB of `ByteArray` from a debug-only broadcast: the run must then show `high` events and a kill | 10 min |
| A7 | `SteadyStateHeapBudgetTest` | pure JVM | bytes allocated and retained building the en tap dictionary, the en CTC trie and the static LM from the shipped assets, by `ThreadMXBean.getThreadAllocatedBytes` as `CtcTrieMemoryTest` does (`CtcLexiconTrie`, `LexiconMemo`, `StaticContextLm.parse`) | retained ≤ 1.25 × first measurement; rebuild peak ≤ 1.25 × the figure `CtcLexiconRebuildPeakReportTest` prints today | switch the trie's child storage back to a map per node | 1 min, every push |

### 3.2 Leak tests (each: 5 warm-up cycles, then N measured; growth is first-measured to last)

Shared thresholds unless a row says otherwise: Java live ≤ 1 MiB, native live ≤ 4 MiB, counted
≤ 8 MiB, graphics ≤ 8 MiB, and exactly one live `Keyboard2View`. Derivation: the 11-26 audit saw
−0.1 MiB Java after 11 hide/show cycles and a rotation, with one service and one view in the dump;
the native bound allows allocator noise (native moved 46.7 → 52.8 MiB across that whole session).

| # | Test (`ImeMemoryLeakInstrumentedTest#…`) | N | Exercises | Fail-first | Cost |
|---|---|---|---|---|---|
| B1 | `showHide` | 30 | `onStartInputView` / `onFinishInputView` / `onWindowHidden` (`CleverKeysService.kt:989`, `:2044`, `:1774`) | add each new `Keyboard2View` to a static list | 2 min |
| B2 | `fieldSwitches` (text → password → URL → number) | 30 | `SuggestionHandler`, `_contextTracker.clearAll()`, password mode | keep the `EditorInfo` of every field in a companion list | 2 min |
| B3 | `languageSwitches` (en → de → fr → en, with one decode each) | 10 rounds | `CtcEngineAdapter` trie memo and `emissionModels` LRU, `WordPredictor` secondary index, `PredictionCoordinator.reloadWordPredictorDictionary` | raise the memo and session bounds | 4 min |
| B4 | `gifPaneOpenClose` | 20 | `KeyboardReceiver` `SWITCH_GIF` / `SWITCH_BACK_GIF`, `GifGridManager` | expected **red today**: `destroy()` is never called (§5 P3). Assert also that at most one Coil `ImageLoader` is alive | 3 min |
| B5 | `emojiAndClipboardPanes` | 20 each | `EmojiKeywordIndex`, `ClipboardHistoryView` | retain each pane view | 3 min |
| B6 | `voiceStartStop` (`-PtestModels`) | 10 | `VoiceInputController` load / `releaseEngine` with the idle delay shortened through its existing test seam (`VoiceInputControllerTest.kt:251` swaps `releaseIdleEngine`) | skip `engine.close()`; native live must then grow ~130 MiB per cycle | 4 min |
| B7 | `sceneOnOff` and `themeSwitches` | 10 | `BackdropDrawable` cache, `SceneOverlay.release` (`:433-477`), `KeyboardViewThemeTracker` | skip `b.recycle()` in `SceneOverlay` (`:477`) | 3 min |
| B8 | `rotation` | 10 | `onConfigurationChanged` (`:1874`), `RotationShowGuard`, both paintings in the backdrop cache | hold the old view in the rotation guard | 3 min |
| B9 | `serviceRecreation` (switch IME away and back) | 5 | the retired-service path that leaked twice; extends `CtcImportedPackInstrumentedTest#keyboardLifecycleAndLongSwipeRetainedHeap` | re-add a strong `owner` in `AutocorrectMemo.Entry`. Threshold: Java live after recreation ≤ fresh-service live + 2 MiB (11-26: 106.2 vs 88.2 when broken) | 4 min |
| B10 | `longSwipes` | 20 swipes of 2,000 points | `CtcFeaturizer.RESAMPLE_LENGTH` path, trail buffers in `Keyboard2View` | native live ≤ 8 MiB and no growth between swipe 10 and 20 (the open +19 MiB of the 11-26 audit) | 2 min |
| B11 | `memory-suite.sh <ip> soak` | 30 min of the eval's monkey script | sample counted/PSS/graphics every 30 s; slope after minute 5 ≤ 1 MiB/min on each of Java, native, graphics | re-introduce the trail blur (graphics slope) | 35 min, pre-tag |

### 3.3 `onTrimMemory`

| # | Test | Tier | Asserts | Threshold | Fail-first | Cost |
|---|---|---|---|---|---|---|
| C1 | `MemoryTrimTest` additions | mock | policy rows for the new releases (voice engine, GIF cache: §5); and, by behaviour, that a prewarm after `releaseSwipeEngines()` builds **new** adapters (the audit's trap: the message at `MemoryTrimTest.kt:102` claims it, the body checks only null fields) | exact sets | drop the release from the policy | seconds |
| C2 | `TrimMemoryInstrumentedTest#backgroundReleasesAndTheNextSwipeStillDecodes` | instrumented | call `onTrimMemory(BACKGROUND)` on the main thread with the keyboard hidden: `trieLanguagesForTest()` empty, `liveModelAssetsForTest()` empty, Java live falls; then show, swipe "hello": the word is committed | Java live drop ≥ 15 MiB for en (the trie memo was 28 MiB, 23.1 live after `send-trim-memory BACKGROUND` in the 11-26 audit); first swipe after rebuild within `CtcLatencyGateTest`'s cold budget | make `releaseSwipeEngines` a no-op | 2 min |
| C3 | `#uiHiddenReleasesEmojiAndExtraBackdrops` | instrumented | after opening the emoji pane and rotating once: `EmojiKeywordIndex.isReady()` false, backdrop cache holds one painting; reopening the pane searches again | exact | skip `EmojiKeywordIndex.release()` | 2 min |
| C4 | `#everyReleaseIsSafeWhileADecodeOrDictationIsRunning` | instrumented | trim at each level during a decode and during listening: no crash, the decode delivers or falls back, a dictation in progress is not cut off | no exception; text committed | close the ORT session without the read/write lock | 3 min |
| C5 | `memory-suite.sh <ip> trim` | device script | `am send-trim-memory <pid> HIDDEN`, then `BACKGROUND`, with meminfo before and after; and one natural hide to learn whether the system sends `UI_HIDDEN` to an IME (§1.6 item 7), from the `CleverKeys/Memory` log line | report; gate only on "no crash and the keyboard shows again" | n/a | 5 min |

### 3.4 Process death and recovery

| # | Test | Tier | Asserts | Threshold | Fail-first | Cost |
|---|---|---|---|---|---|---|
| D1 | `ExitReasonClassifierTest` | pure | a new pure classifier (§5 P1): reason 17 → limiter; `REASON_OTHER` with a description containing `MemoryLimiter` → limiter (37.0/37.1); `REASON_LOW_MEMORY` and `REASON_SIGNALED`+SIGKILL without low-memory-report support → low memory; everything else → not memory; a null description is handled | exact mapping, quoted from §1.1 | match the description only | seconds |
| D2 | `LastExitReasonInstrumentedTest` | instrumented, API 30+ | after `Process.killProcess` of the IME process from a helper, the next start records the exit and the diagnostics surface shows it | one record, classified "signaled" | do not read the history | 2 min |
| D3 | `memory-suite.sh <ip> kill` | device script, Pixel API 37 | type a known sentence, leave "hel" composing, wait 35 s after an earlier learned word, then `am memory-limiter manual <pid> 30` (the docs' own example) and keep typing until the pid changes. Then: `dumpsys activity exit-info <pkg>` shows reason 17, or `OTHER` with `MemoryLimiter:AnonSwap` on 37.0/37.1; the keyboard is shown again or shows on the next tap; the field's text is as the editor had it; the learned word from > 30 s before is still offered; clipboard history rows are intact; the app's own log line names the limiter | keyboard back within 3 s of the tap (cold start 264–361 ms plus binding); zero lost clipboard rows; learning older than 30 s kept (`DebouncedPersister` cap) | n/a: this is the fail-first for the whole recovery path | 10 min |
| D4 | `LearningSurvivesAbruptDeathTest` | mock | with the real `DebouncedPersister` and a fake clock: a write followed by no flush is on disk after 30 s at the latest; a write 4 s old may be lost and nothing is corrupted (the stores load) | 30 s cap | raise `DEFAULT_MAX_DELAY_MS` | seconds |
| D5 | anomaly heap dump (optional) | device script | register `TRIGGER_TYPE_ANOMALY` in a debug build, `cmd profiling_service trigger`, confirm a result arrives | report only | n/a | 10 min |

### 3.5 Native and ONNX session release

| # | Test | Tier | Asserts | Threshold | Fail-first | Cost |
|---|---|---|---|---|---|---|
| E1 | `CtcSessionReleaseInstrumentedTest` | instrumented | 10 × (decode, `releaseSwipeEngines()`, decode): native live after each release (`OnnxCtcEmissionModel.close`, `CtcEngineAdapter.shutdown` `:1413-1424`, `ModelLoader`) | growth from cycle 2 to cycle 10 ≤ 4 MiB (a session is "~3 MB"; ten leaked sessions would be 30) | never close the session. This test also answers the open XNNPACK question (§2.2 item 1) | 3 min |
| E2 | `CtcEngineAdapter` shutdown under a slow decode | mock | when the decode thread outlives `SHUTDOWN_AWAIT_MS` (250 ms) the sessions are closed once it returns, not leaked for the process lifetime (`:1417-1422` leaks them today, by design; the test pins whichever behaviour is chosen) | exact | n/a | seconds |
| E3 | `VoiceEngineReleaseInstrumentedTest` (`-PtestModels`) | instrumented | load → transcribe one clip → `close()`, × 5: native live returns to baseline. `VoiceEngineDeviceBenchmark.kt:121` logs this figure and asserts nothing | within 10 MiB of the pre-load baseline; no growth from cycle 2 to 5 | XNNPACK hint (the skill measured 274–540 MB left) | 4 min |
| E4 | `MoonshineV2StreamingEngineTest` addition | pure (runs on CI with the tiny pack since `039de9a01`) | `close()` during a pass waits for it; a second `close()` is a no-op; a pass after close throws the engine's exception, not a native crash (`MoonshineV2StreamingEngine.kt:97-104`) | exact | drop the write lock | seconds |
| E5 | `CtcAttestedFrequencyNativeMemoryTest` pattern extended to `StaticContextLm.parse` and `ContractionJsonReader` | instrumented | parsing does not grow the native heap (the `Regex` native-memory lesson) | ≤ 2 MiB | parse with a per-line `Regex` | 1 min |

### 3.6 GPU cache bounds (regression guard for the swipe-trail finding)

| # | Test | Tier | Asserts | Threshold | Fail-first | Cost |
|---|---|---|---|---|---|---|
| F1 | `SwipeTrailDrawOpsTest` | mock (recording `Canvas`) | one trail frame from `Keyboard2View`'s trail draw (`:2362-2400`): no `drawPath`, no paint carrying a `MaskFilter`, exactly one `saveLayer` of the full view size, particles drawn as bitmap blits. This is the only tier that can run on every push | exact op list | put the `BlurMaskFilter` back on the trail paint, or draw the trail as one `Path` (causes 1–3 in the eval) | seconds |
| F2 | `PerFrameBlurDriftTest` | pure source scan | `BlurMaskFilter(` appears only in `SparkleParticles.kt:104` (the sprite, built once). Named as a scan, per the audit's trap | allow-list of one | add a second use | seconds |
| F3 | `SwipeTrailGpuCacheInstrumentedTest` | instrumented; absolute numbers on phones, growth-only on emulators | 30 swipes with the default Sparkle trail; parse `dumpsys gfxinfo <pkg>` through `UiAutomation.executeShellCommand` for `Scratch: Surface … (N entries)`, and read `summary.graphics` | entries after swipe 30 == entries after swipe 15, and ≤ 150 (measured: 55 fixed, 218 Solid before, 6,754 Sparkle before); on the Pixel `GL mtrack` ≤ 120 MB (85 measured, 100 in the typing run) | as F1 | 3 min |
| F4 | `memory-suite.sh <ip> gpu` | device script, Pixel | the eval's table again for None / Solid / Sparkle on the release APK | as F3 | n/a | 10 min |

### 3.7 Large-input edge cases

| # | Test | Tier | Asserts (production code) | Threshold | Fail-first | Cost |
|---|---|---|---|---|---|---|
| G1 | `ClipboardMediaThumbnailMemoryTest` | instrumented | a 10 MB, 8,000 × 6,000 JPEG through `ClipboardMediaManager.generateThumbnail` | native live peak ≤ 16 MiB (a full decode would be 183 MiB) | decode without `inSampleSize` | 1 min |
| G2 | `ClipboardLargeHistoryMemoryTest` | instrumented | 5,850 entries / 5 MB, open the pane, scroll to the end (`ClipboardDatabase`, `ClipboardHistoryView`) | Java live ≤ 79 MiB (RC1 60–63 × 1.25) | load every row's full text into the adapter | 3 min |
| G3 | `DictionaryDataSourceMemoryRetryTest` | mock | `loadWithMemoryRetry` (`P/DictionaryDataSource.kt:335-347`): one `OutOfMemoryError` is retried, a second becomes `DictionaryLoadException`, nothing is cached by a failed attempt (audit row 26, 0 tests today) | exact | remove the retry | seconds |
| G4 | `AsyncDictionaryLoaderErrorTest` | mock | an `OutOfMemoryError` inside the load reaches a callback or a logged terminal state; today `catch (e: Exception)` at `P/AsyncDictionaryLoader.kt:300` lets an `Error` past both callbacks (audit row 12) | a callback fires | n/a: red today if the audit's reading is right | seconds |
| G5 | `UserDictionaryBulkImportPeakTest` | pure | importing 100,000 custom words rebuilds the CTC lexicon once, not per word (`CtcEngineAdapter` rebuild, `UserDictionarySnapshot`) | allocated bytes ≤ 2 × one rebuild | rebuild per word | 1 min |
| G6 | `GifPackImportMemoryTest` | instrumented | a 100 MB synthetic pack through `GifPackManager.importPackFromUri` (also closes audit row 5): Java live and native live peaks | ≤ 32 MiB over baseline (streamed extraction) | read the zip into a `ByteArray` | 3 min |
| G7 | `VoiceSessionLimitMemoryTest` | pure | 300 s of audio (`MAX_SESSION_SECONDS`, `VoiceSessionMachine.kt:158`) through `SegmentedRecognizer` with a fake engine and a stalled consumer: the PCM queue is bounded | queued samples ≤ segment limit + slack | unbounded queue | seconds |
| G8 | `BackupExportCompletenessTest` / `BackupRestoreArchiveLimitsTest` | existing | keep; add a 50 MB clipboard-media archive case | no `ByteArray` larger than one entry | n/a | seconds |

### 3.8 Where each part runs

| Venue | Runs | Notes |
|---|---|---|
| Every push, GitHub `ci.yml` (pure + mock) | A7, C1, D1, D4, E2, E4, F1, F2, G3, G4, G5, G7 | no device; the only memory checks that gate a push |
| GitHub emulators, API 34–36 (`instrumented-full.yml`) | A1–A3, B1–B5, B7–B10, C2–C4, D2, E1, E5, F3 (growth only), G1, G2, G6 | no limiter on these images ("no effect on a device which does not impose memory limits"); Java and native figures are valid, graphics is the emulator's renderer and absolute GPU numbers mean nothing; x86_64 changes native sizes, so native thresholds are growth-only there. Mark the class with one annotation so it can be dispatched alone: `-f test-class=tribixbite.cleverkeys.memory.…` |
| Voice rows (A4, B6, E3) | CI with `-PtestModels` (the tiny pack is already fetched) | small-pack figures only on a phone |
| emulator.wtf | only if it offers an API 37 image with the limiter on; check `am memory-limiter status` in one probe run before planning on it (testing-procedure §3: "a device or API that GitHub's images lack") | unknown today |
| Pixel 8 Pro, API 37 (GrapheneOS) | A5, A6, B11, C5, D3, D5, F4 | the only venue for enforcement. Caveats: (1) the debug APK runs interpreted there, so budgets are measured on the release APK and the instrumented classes are used for growth only; (2) hardened_malloc shows native as "Unknown" and "Native Heap" 0 in meminfo: use `RssAnon`, `memory.stat anon` and the "Unknown" row, and verify once that `Debug.getNativeHeapAllocatedSize()` is non-zero before trusting any native-live assertion there, logging `SKIPPED:` if it is not; (3) GrapheneOS may ship no limiter config (§1.6 item 1); (4) shell access to the cgroup files may need root, which this phone lacks: read them in-process from the debug build, or use `run-as` |
| Pixel 11 Pro `192.168.0.168` (not yet paired) | a second API 37 venue on stock Android once paired | stock Pixel is where the limiter is known to be on |
| Saga `.83` (rooted, API 33/34) | native attribution with heapprofd for E1/B10 failures; Scudo, so native figures are real | its driver reports no GL mtrack: no graphics checks |
| Note10+ (API 31) | A5 budgets only | oldest real phone |
| Never | the Termux host phone | project rule |

`memory-suite.sh` should reuse `device-suite.sh`'s check-out/restore frame (refuse the host and a
locked phone, OUT/IN rows, restore IME and rotation, reset `accelerometer_rotation` after monkey)
and add: clear every `am memory-limiter` override in its exit trap.

---

## 4. Key additions to existing suites

| Existing class / script | Add | Why |
|---|---|---|
| `MemoryTrimTest` (mock) | C1: new policy rows; a behavioural "the next prewarm builds new adapters"; a test that drives `CleverKeysService.onTrimMemory` itself for one level instead of only the policy and the coordinator | the audit lists `:102` as a name-claims-more trap; the service method (`CleverKeysService.kt:651-661`) has no test that calls it |
| `VoiceInputControllerTest` (mock) | trim while idle releases the engine at once and cancels the 60 s timer; trim while listening does not | §5 P2; the idle timer seam already exists at `:251` |
| `VoiceSessionMachineTest` | replace the source-scan `theServiceReleasesOnANewFieldInsteadOfCancelling` (`:66-71`) with a controller-level test | audit trap |
| `RetiredPredictorReleaseTest` (mock) | reachability of the CTC `LexiconMemo` entries and the geometric index after `InputCoordinator.shutdown()` and after `releaseSwipeEngines()` | the same `WeakReference` technique, applied to the 28 MiB owner it does not cover |
| `LexiconMemoTest` | bound holds under primary/secondary churn across 5 languages | backs B3 at the JVM tier |
| `CtcLexiconRebuildPeakReportTest` | turn the printed peak into an asserted ceiling (A7) | a report cannot regress |
| `CtcImportedPackInstrumentedTest` | `russianPrimaryThreeLanguageRotationKeepsMemoryAndMemosBounded` uses `Debug.getPss()` (`:257-262`): add Java live and native live, which do not swing with page trimming; `keyboardLifecycleAndLongSwipeRetainedHeap` gains the B10 repeat | PSS deltas are noisy (the skill's ±50 MB) |
| `VoiceEngineDeviceBenchmark` | leave as a benchmark; move its `nativeLive` after-close reading into E3 with an assertion | it is excluded from every run by default |
| `SceneRenderMemoryTest` (pure) | the paint cache never exceeds `CACHE_BYTES` after 10 distinct keys and `trimCache()` leaves exactly the newest (no test references either name today) | `BackdropDrawable.kt:1217-1259` |
| `SceneWiringDriftTest` | B7 replaces its two scans as the proof that `SceneOverlay.release` frees buffers | audit trap: the only tests naming `SceneOverlay.kt` |
| `PredictionCoordinatorLifecycleTest` | disabling the secondary language leaves its index collectable (audit row 23) | multi-language memory after a switch |
| `GifDatabaseScaleInstrumentedTest` | a page query over 5,232 rows allocates one page (100 rows), not the table | the eval's heaviest non-typing state |
| `CtcLatencyGateTest` | a "first swipe after `releaseSwipeEngines`" budget | the trim policy trades memory for exactly this latency |
| `CoreImeHygieneDriftTest` | nothing new; do not add memory behaviour here as scans | audit trap |
| `scripts/device-suite.sh` | at the end of every T-run, `dumpsys activity exit-info <debug pkg>`: fail the run on any `LOW_MEMORY`, limiter or `OTHER`+`MemoryLimiter` record created during it, and save meminfo of the app process | a kill mid-suite today shows up only as unrelated test failures |
| `.github/scripts/emulator-ci.sh` | the same exit-info check and a meminfo artifact per shard | free signal on every nightly |
| `docs/specs/testing-procedure.md` | a "memory" row in §1 and §2 ("change to a cache, a session, a draw path or `onTrimMemory`: run the memory class on CI; pre-tag: `memory-suite.sh` on the Pixel") and step 4 of §4 | so the suite is run, not just present |
| `docs/plans/v2.0.0-manual-test-checklist.md` | D3 (forced kill and recovery) as a device-round item | agents may edit and run it |

---

## 5. Production changes the limit may require

None of these is needed to stay under the published limits on the evidence so far. They are
ordered by value; each should land with the test named.

| # | Change | Evidence | Test |
|---|---|---|---|
| P1 | Record why the process last died. On service create (API 30+), read `ActivityManager.getHistoricalProcessExitReasons(null, 0, n)`, classify with a pure function, log one line under the existing `CleverKeys/Memory` tag and show it in the diagnostics view. No typed text is involved | no `ExitInfo` reference in `src/main`; `onCreate` at `P/CleverKeysService.kt:468`; the tag at `:654`; LOW_MEMORY kills of this process were already seen in the field (`docs/specs/clipboard-system.md:862`) | D1, D2, D3 |
| P2 | Release the idle voice engine on trim. Add `TrimRelease.VOICE_ENGINE` at `UI_HIDDEN` and above, acted on only when the session machine is idle, and consider releasing at `onWindowHidden` after a short delay instead of 60 s | `onTrimMemory` (`P/CleverKeysService.kt:651-661`) never touches `_voiceInput`; the engine is held for `ENGINE_IDLE_MILLIS = 60_000L` (`P/stt/VoiceInputController.kt:448`, timer at `:412`), 130–220 MB (`MoonshineV2StreamingEngine.kt:536-542`); the eval saw 419 MB PSS after dictation. Note: the 60 s release does exist, so "stays loaded" in the eval means "for up to a minute" | C1, `VoiceInputControllerTest`, B6, E3 |
| P3 | Destroy the GIF grid when its pane closes, and clear its cache on trim | `GifGridManager.destroy()` (`P/gif/GifGridView.kt:237-240`, cancels the scope and shuts the loader down) has no caller; a new manager with its own 32 MB cache is built at every `SWITCH_GIF` (`P/KeyboardReceiver.kt:571`). Read from the code, not measured: an old manager may be collected on its own once the pane view is unreachable | B4 (expected red first), A3 |
| P4 | Decide the CTC encoder's execution provider with a measurement | `ModelLoader` asks for XNNPACK first (`P/onnx/ModelLoader.kt:355-363`), used by `CtcEngineAdapter.kt:387-398`; the voice skill: ORT 1.21's XNNPACK allocator "is ONE process-wide BFC arena… never freed"; `releaseSwipeEngines` (`P/InputCoordinator.kt:430-443`) now closes and re-creates that session on every background trim | E1 first; change only if it is red |
| P5 | An on-screen pressure signal for API 37.2+: set a runtime budget through `MemoryBudgetManager` and register the over-budget listener on a background looper to run the `ON_SCREEN_SAFE` releases. Do **not** ship a tight manifest `<memory-budget>`: the docs warn it cannot be loosened without an app update | `MemoryTrimPolicy.kt:26-29`: `RUNNING_*` are "delivered before Android 14 only", so nothing is released while the keyboard is shown on API 34+; needs compileSdk 37.2 (check `build.gradle`) and so is post-2.0 work | a mock test of the listener's releases; A6 with the budget set |
| P6 | Close ORT sessions that a slow decode forced `shutdown()` to leak | `CtcEngineAdapter.kt:1417-1422`: after 250 ms the sessions are left open for the life of the process | E2 |
| P7 | Catch `Error` in the dictionary loader | `P/AsyncDictionaryLoader.kt:300` catches `Exception` only (audit row 12) | G4 |
| P8 | Secondary-language cost: already lazy at start-up ("2.0 no longer pays for the second language at startup", 12-06 eval). Candidate: release only the **secondary** CTC trie at `UI_HIDDEN` (de: 149 ms to rebuild on the Pixel, 14.8 MiB on the 11-26 build). Measure before deciding; the policy's KDoc cites a 1–3 s rebuild from older builds (`MemoryTrimPolicy.kt:26-28`) | `CtcEngineAdapter.kt:603`, `:243`; cold-start figures in the 12-09 eval | C2, the new `CtcLatencyGateTest` row |
| P9 | GIF decode cache: already capped (32 MB, 200 px). No change beyond P3 | `GifGridView.kt:62-71`, `:319` | A3 |
| P10 | Route a shared zip by its manifest kind before extracting it: today any zip goes to the GIF importer, which extracts the whole archive into cache first | the eval's "Smaller findings" (`SettingsGifHandlers.kt` `handleGifPackShareIntent`) | G6 with a voice pack as input |
| P11 | Update the `MemoryTrimPolicy` KDoc once §1.6 item 7 is known (whether an IME receives `UI_HIDDEN`) | `MemoryTrimPolicy.kt:21-34` | C5 |

---

## 6. Top 10, in order

1. **Ask the phone.** On the Pixel 8 Pro: `am memory-limiter status`, `status version`,
   `dumpsys activity processes` for the IME's process state shown/hidden, and one hide to see
   whether `UI_HIDDEN` arrives. Ten minutes; it settles §1.6 items 1, 3 and 7 and decides whether
   this phone can enforce anything. Pair the stock Pixel 11 Pro if GrapheneOS has no limiter.
2. **D1 + P1**: the exit-reason classifier and the one-line record. Small, pure-testable, and the
   only way a field kill (limiter or lmkd) ever becomes visible.
3. **F1 + F2**: the trail draw-op guard on every push. The one real memory regression found this
   month has no test that can see it.
4. **B4 + P3**: GIF pane open/close leak test, expected red, then call `destroy()`.
5. **E1**: CTC session release cycles. Answers the XNNPACK question that two audits left open and
   that `releaseSwipeEngines` made live.
6. **`MemcgProbe` + A1/A2**: steady-state budgets in counted memory on CI, with the budget table.
7. **B1, B3, B8, B9**: the show/hide, language, rotation and service-recreation leak loops (the
   recreation leak has regressed once already).
8. **C1 + C2 + P2**: voice engine on trim, and trim verified by behaviour (the next swipe decodes).
9. **`memory-suite.sh` with A6 and D3**: the 4 GB tier emulated with `manual -u <uid> 1024MB`, and
   the forced kill with recovery checks, on an API 37 phone before the tag.
10. **G3, G4, E3**: the two untested out-of-memory paths in dictionary loading, and an asserted
    voice-engine release.

### 6.1 Done (branch `agent/mem-top`, 2026-12-10)

Each fix was shown red against the unfixed (mutated) code first; the failure messages are in the
commit bodies. JVM tiers run locally: 123 tests across the touched classes, green.

| Item | Commit | What landed | Tests |
|---|---|---|---|
| #2 D1 + P1 | `30d961289` | `ProcessExitClassifier` (pure: 17 → limiter, OTHER + `MemoryLimiter` → limiter, LOW_MEMORY, SIGNALED + SIGKILL without lmk reporting → inferred low memory, the rest by reason) and `ProcessExitRecorder` (API 30+, background thread at service create, one `CleverKeys/Memory` line per new exit, never the description; device-protected `process_exit_record` prefs: last seen, last exit, last memory kill) | `ProcessExitClassifierTest` (pure), `ProcessExitRecorderTest` (mock) |
| #4 B4 + P3 | `2f51e747d` | `KeyboardReceiver` owns the open `GifGridManager` and destroys it on every pane close (`closeCurrentPaneRoutingState`); `destroy()` also clears the Coil memory cache and detaches the adapter | `GifPaneGridReleaseTest` (mock; the plan's instrumented B4 became a mock test through a `gifGridFactory` seam) |
| #8 C1 + P2 | `3e7beb9b5` | `TrimRelease.VOICE_ENGINE` at `UI_HIDDEN`+; `VoiceInputController.releaseEngineIfIdle()` (not during a period) | `VoiceInputControllerTest` (trim while idle frees at once, next press loads a new engine; trim while listening keeps it), `MemoryTrimTest` rows |
| #10 G3, G4, E3 | `e824467a4` | G3 and G4 were already covered on develop (`MainDictionarySourceMemoryRetryTest`, `c02f51553`; `AsyncDictionaryLoadFailureTest` + the `OutOfMemoryError` catch, `3956b5281`). E3: `VoiceEngineReleaseInstrumentedTest` | instrumented, `-PtestModels`; compiled, **not run** (no device here) |
| #3 F1 + F2 | `f6ec7bdd3` | guards only, no production change | `SwipeTrailDrawOpsTest` (mock, recording `Canvas`), `PerFrameBlurDriftTest` (pure scan) |

### 6.1b Done (branch `agent/mem-rest`, 2026-12-10)

Instrumented classes and device scripts written here were compiled and, for the scripts, run
against a fake phone (`scripts/testing/stub-adb`); none ran on an emulator or a phone yet: their
first runs are CI's `instrumented-full` and `scripts/memory-suite.sh` on the Pixel.

| Item | Commit | What landed | Tests / how to run |
|---|---|---|---|
| Voice pack on instrumented CI | `3b5c5942e` | `scripts/fetch-test-voice-pack.sh` (the one sha256 pin, called by `ci.yml` and `instrumented-full.yml`); `-PtestVoicePack` stages only the tiny pack + sample (~45 MB) and fails the build without it; CI builds with it and checks the APK; `RAN:` markers (androidTest `TestMarkers.kt`) printed per shard by `emulator-ci.sh` and in `device-suite.sh`'s summary. CI run 48625820529 had already run `VoiceEngineReleaseInstrumentedTest` (cycle afterClose 11 MiB vs 4 MiB baseline, loaded 200 MiB, flat over 5 cycles) | testing-procedure §6.1 |
| #1 ask the phone | `65f026353` | `scripts/memory-limiter-probe.sh <serial>`: read-only; limiter status/version, uid/pid/process state, UID cgroup files, meminfo, exit records, one summary | `bash scripts/testing/memory-scripts-test.sh` (fake phone); on a phone: run it |
| #6 MemcgProbe + A1/A2 | `5a6fcc3c8` | `MemcgReader` + `MemoryBudgetTable` (pure, `src/main`, no production caller yet); `src/androidTest/assets/memory-budgets.tsv`; androidTest `memory/MemcgProbe`, `MemoryBudgets`, `ImeMemoryHarness`; `MemoryBudgetInstrumentedTest` (A1 `hiddenEnglish`, A2 `typingEnglish`, `typingBilingualWithScene`) | `MemcgReaderTest`, `MemoryBudgetTableTest` (pure); the instrumented class |
| #5 E1 | `513445489` | `CtcSessionReleaseInstrumentedTest` (adapter decode + shutdown ×10; encoder session create + close ×20 with the execution provider logged); `swipe/CtcDecodeFixture` extracted from `CtcImportedPackInstrumentedTest` | instrumented |
| #7 B1/B3/B8/B9 | `dd44d3374` | `ImeMemoryLeakInstrumentedTest` (`showHide`, `languageSwitches`, `rotation`, `serviceRecreation`; 5 warm-ups, then 30/10/10/5 measured cycles; keyboard views and retired services counted through weak references) | instrumented |
| #9 memory-suite.sh with A6/D3 | `f053fb7aa` | `scripts/memory-suite.sh <ip>`: probe, the classes, A6 (`manual -u <uid> 1024MB`), D3 (`manual <pid> 30MB`), restore + read-back in the exit trap; `device-suite.sh --nested --no-install --keep-data` | `memory-scripts-test.sh` (64 checks on the fake phone, incl. a sticky override → exit 3; device-suite.sh's new flags are not exercised by it); on the Pixel: run it |

### 6.1c First phone run (2026-12-10, Pixel 8 Pro GrapheneOS API 37, develop `9a2ec06e2`)

`scripts/memory-suite.sh 192.168.0.23:5555`, debug build with `-PtestVoicePack`, 10 memory tests:
9 pass, every one logged `RAN:` (the voice release test with the tiny pack). Results:
- **Leak loops flat:** B1 show/hide Java -9.8 / native +0.1 / counted -8.9 MiB over 30 cycles; B3
  language -1.3 / 0.0 / -2.1; B8 rotation -1.0 / 0.0 / -1.3; B9 service recreation +0.1 / -0.1 /
  0.0 with `retiredAlive=0 total=10` (CI's emulator showed 5 of 5 retained: an emulator or
  system_server difference, not seen on the phone). One keyboard view alive in B1 and B8.
- **E1 answered:** the first CTC load leaves ~24.7 MiB native (baseline 3.1, loaded 28.6, released
  27.8 MiB) that stays flat across 10 adapter cycles and 12 session create/close cycles (XNNPACK,
  2 threads): a one-time arena per process, not a per-cycle leak.
- **A2 within budget:** typing English counted 229.3 MiB (≤ 260), bilingual with scene 248.0 (≤ 300).
- **A1 red: hidden English counted 224.6 MiB > 180 (provisional).** Java 45.0, native 38.9,
  graphics 58.2, PSS 300.7 MiB. The 180 came from release-build PSS; this is a debug build, which
  GrapheneOS runs interpreted. The row is re-based to 1.25 × this one run (280 MiB, marked one
  run, debug build); replace it after three runs. Note the hidden keyboard holds 98 % of the typing
  figure: UI_HIDDEN releases the backdrop, emoji keywords and the voice engine but not the CTC
  session (~25 MiB) or HWUI graphics (58 MiB). TODO: measure what releasing those on a long hide costs
  in first-swipe latency before changing it.
- **tier4 (A6) and kill (D3) skipped:** this Pixel's limiter reports `status version 1`, and the
  script needs version 2 (17 QPR2's MB form of `manual`). The debug app's UID cgroup was not
  readable from the shell before the run (it reads after the process exists: `current 0.3 MiB peak
  434.3 MiB high 4096 MiB` in the probe after). TODO: a version-1 path for `manual` (its units on
  17.0/17.1) so A6/D3 can run on this phone.
- Restore read back identical (limiter overrides, memory.high/max, IMEs, Play Protect's adb check).

### 6.1d CI-only leak-loop growth (branch `agent/mem-ci-growth`, 2026-12-11)

CI run 48715514126 (API 34 emulator, develop `b07c5ec53`) failed B1 (Java +20.7 MiB), B8 (+13.9) and
B9 (+18.5, `retiredAlive=10/10`) by `last − first`; the Pixel 8 Pro and the Note10+ did not grow
(the Note10+ failed B1/B8 on a one-time native step instead). What the logs and dumps show:
- **B1/B8 noise was the CTC prewarm restarting.** Every `onStartInputView` prewarms the engine, and
  `PredictionTaskRunner.submitBackground` cancelled the warm-up already in flight. With a show every
  ~0.6 s and an en trie build of 0.5-0.7 s on the emulator, the build restarted on each show: 29
  builds, 6 finished, each holding 20-30 MiB of build garbage when the sample was taken (B3, which
  never hides the keyboard, read 67.4 MiB in all 11 samples). Production fix: a show no longer
  supersedes a warm-up for the same languages (`submitBackgroundUnlessRunning`); a re-warm after a
  lexicon or settings change still does (`prewarmGeometricEngine(rewarm = true)`).
- **The Note10+ step** (native 17.5 → 34.7 MiB at the second measured cycle, Java −25 MiB at the
  same sample) was that same engine built lazily after the warm-up. The loops now swipe once before
  warming up (`primeSwipeEngine`).
- **Sampling and estimator:** GC passes repeat until two agree within 256 KiB (at most 6; the floor
  is recorded, with the pass count and an `unstable` flag) after `waitForIdleSync`. Growth is the
  floor of the last third minus the floor of the middle third (`MemoryGrowthEstimator`, pinned by
  `MemoryGrowthEstimatorTest` with the CI and Note10+ series): one-sided noise cannot raise a floor,
  a step that settles in the first third is not counted, a 0.5 MiB/cycle retention still shows
  ~6 MiB over 30 cycles. Theil–Sen, the settling step and `last − first` are logged (`MEM_GROWTH`).
  Warm-ups: B1 12, B8 10, B3 5, B9 3 (+ 6 measured).
- **Retired services (B9):** the root is the framework's, as the 2026-09-10 audit found: a JNI global
  on `WindowOnBackInvokedDispatcher$OnBackInvokedCallbackWrapper` → `CallbackRef.mStrongRef` → the
  IME back-callback lambda → the service; system_server drops it when it collects its proxy, which
  on an idle emulator it rarely does (phones: 0 of 10 alive). `tools/hprof_retention.py` on the
  2026-09-10 emulator dump: 0.56 MiB per retired service, 0.50 of it the `ContractionManager` maps,
  the rest views. `onDestroy` now empties the contraction maps (`ContractionManager.release`) and
  takes the input views apart (`releaseRetiredViews`, `RetiredViews`); view-touching callbacks
  return early once `_destroyed` is set (`RetiredServiceReleaseTest`, `RetiredServiceReleaseDriftTest`).
- **Heap dumps:** a failed leak loop (or every loop with `-e memHeapDump 1`, workflow input
  `mem-heap-dump`) writes `<loop>.hprof.gz` to the test services' output storage, which
  `clearPackageData` does not wipe; `emulator-ci.sh` pulls it and `instrumented-full.yml` uploads
  `memory-heapdumps-api<N>-shard<i>`. `python3 tools/hprof_retention.py <dump>` prints each
  service's root path, what the retired ones retain (classes and a dominator tree by field) and the
  app-heap census; pure stdlib, `--self-test` checks it on a synthetic dump, and on the 2026-09-10
  dump it reproduces that audit's root and its 1.11 MiB (1,107,881 B) total.
- **Budgets** (`memory-budgets.tsv`): phone rows strict (B1/B8 Java 2, B9 Java 2 = the plan's
  fresh + 2 MiB), emulator rows from the floor growth of run 48715514126 (B1/B8 Java 4, counted 10;
  B9 Java 8, counted 16), each with its basis.

### 6.2 Still open

- **First runs.** Every instrumented class from §6.1 and §6.1b is compiled, none has run on an
  emulator or a phone. Their first run is CI's `instrumented-full` (they are in every run; a
  targeted dispatch is in testing-procedure §6.2) and `scripts/memory-suite.sh` on the Pixel. Most
  rows of `memory-budgets.tsv` are *provisional*; replace each with 1.25 × the median of its first
  three runs. A row that goes red on its first CI run is a budget to re-derive before it is a leak:
  read the run's `MEM` lines first.
- **#1** is written (`memory-limiter-probe.sh`); running it on the Pixel (and on the stock Pixel 11
  Pro once paired) is device work: `scripts/memory-limiter-probe.sh <ip>:5555 --pkg tribixbite.cleverkeys`.
  §1.6 item 7 (does an IME get `UI_HIDDEN`) still needs one natural hide with logcat open (C5).
- **B9 / CI-only growth (§6.1d).** Not yet run with the 2026-12-11 changes. Owed: one targeted CI
  dispatch of the memory classes with `mem-heap-dump` on, then `tools/hprof_retention.py` on the B9
  dump: what a retired service still retains after the contraction and view release (the
  `TODO(memory plan B9)` in `CleverKeysService.releaseRetiredViews`), and B1/B8 without the restarted
  prewarm. The emulator rows of `memory-budgets.tsv` come from one run of the OLD code; re-derive
  them (1.25 × the median of three runs) from runs with these changes. The framework root itself
  cannot be released by the app; whether API 35/36 images still pin retired services is unmeasured.
- **A6** runs the memory classes under the 1,024 MiB override, not the full §2.2 stack (pack
  import, the small voice pack, a custom word); `memory.peak` cannot be reset and counts page cache,
  so the 690 MiB check is a warning. TODO: a G6-style pack import under the override.
- **D3** checks the kill, the exit record, the process coming back, the app's own record and the
  clipboard database files; typing, the composing word, learning older than 30 s and clipboard row
  counts stay in the manual device round.
- **#8 remainder** (C1's behavioural prewarm check, a test that drives
  `CleverKeysService.onTrimMemory`, C2), **P1 remainder** (no diagnostics surface; D2), **P8**: as
  before. `MemcgReader` could feed P1's record once a surface exists.
- Lint (`NewApi`) runs on CI, not here.

Not proposed: shrinking the steady state for the limiter's sake. At ~5 % of the Pixel's limit and
an estimated ~64 % of the 4 GB tier's in the worst stack, the published limits do not ask for it;
lmkd on small phones is the better reason, and the 11-26 audit's candidates 3, 4 and 6 already
cover that.
