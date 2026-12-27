# Test suites: what runs where, and when (2026-12-03)

The procedure every session follows for CleverKeys tests. It replaces ad-hoc choices between the
local box, GitHub CI, emulator.wtf and the LAN phones. The test-writing rules (what a test must
assert) stay in `docs/specs/testing-strategy.md`. The ew-cli flags and traps are in
`.claude/skills/ew-cli-testing/SKILL.md`, and the phone recipes in `.claude/skills/device-testing/SKILL.md`.

Aims, in order: catch regressions before the user does, never wait idle on a run that could run
elsewhere, and spend emulator.wtf minutes (an open-source grant since 2026-12-03, not unlimited)
only where nothing free answers the question.

## 1. The suites

Sizes and wall times were measured 2026-12-03. The 2.0.0 candidate's totals (4,862 JVM, 4,070 mock, 1,844 instrumented) are in `docs/release-notes/v2.0.0.md`.

| Suite | Where | What it runs | Size | Wall time | Trigger |
|---|---|---|---|---|---|
| **Touched classes** | this box, `scripts/gradle-guard.sh runPureTests/runMockTests -PtestClass=…` | the classes you changed or that cover what you changed | a few classes | 2–10 min (mostly compile) | you, before every push |
| **CI** (`ci.yml`) | GitHub, every push to `main`, `develop` or `verify/**`, and PRs to `main`/`develop` | assembleDebug, all pure tests, all mock tests (3 parallel shards since 2026-12-03), debug lint, release lint, dependency and security scans, the device script tests (`memory-scripts-test.sh` against a fake phone, since 2026-12-18) | pure 4,537 / mock 3,170 | 15 min since the 3-shard split (first run 47247899146; was ~25 with the mock tier in one job) | push |
| **Nightly** (`nightly.yml`) | GitHub, 02:30 UTC | pure + mock, then publishes the `nightly` prerelease | as CI | ~25 min | schedule |
| **Instrumented on push** (`instrumented-full.yml`) | GitHub emulators, API 34 × 4 orchestrated shards | as the nightly | ~1,650 | ~27 min | every push to `main` or `develop` (since 2026-12-06) touching the app's packaged sources (`src/main`, `res`, `assets`, the manifest), `src/androidTest*`, the Gradle files or `.github/scripts/emulator-ci.sh` (since 2026-12-03). A post-push check: a newer push cancels it; a red run is the next task |
| **Instrumented full** (`instrumented-full.yml`) | GitHub emulators, API 34 / 35 / 36 / 37.2 × 4 orchestrated shards, data cleared per test | every androidTest except `CtcOnnxLatencyBenchmarkTest`; the test APK is built with `-PtestVoicePack` (the tiny voice pack and its sample only), so `VoiceInputInstrumentedTest` and `VoiceEngineReleaseInstrumentedTest` run (§6.1) | ~1,650 per API | ~27 min | 03:30 UTC nightly, skipped when `main` has not moved since the last green nightly; `gh workflow run` on demand |
| **Instrumented targeted** | same workflow with `-f test-class=A,B` (and `-f api-levels='[34]'`); names must be fully qualified (`tribixbite.cleverkeys.X#m`): a bare class name runs 0 tests and the run still succeeds. One dispatch at a time per branch: the workflow's concurrency group cancels the older run | the named classes/methods | any | ~12–15 min | you, on demand |
| **Low-API gate** (`ui-testing.yml`) | GitHub emulators API 24 / 29 / 34 | the curated six-class gate (`CuratedInstrumentationListTest` pins the list) | 6 classes | ~15 min | PR, 06:00 UTC daily, dispatch. The only CI coverage of minSdk 24 and API 29. |
| **Release gate** (`release.yml`) | GitHub, tag push | pure, mock, lint, androidTest compile, the six-class gate on an emulator, then signing | | | tag |
| **emulator.wtf** (ew-cli from this box) | emulator.wtf, Pixel 7 API 34 by default (other APIs/models on request) | named classes, or the full suite | any | targeted 3–8 min; full ~25 min in 3 shards | you, by the rules in §3 |
| **Phones** | the three LAN targets, Pixel 8 Pro (API 37), Saga (API 33), Galaxy Note10+ (API 31), with `scripts/device-suite.sh` (§6) | the full suite under the orchestrator (T-runs), or named classes; device rounds by hand over adb | ~1,700 | T-run ~75 min, the three in parallel | before a tag; after a change to the IME window, views or services that needs a real phone; for real-IME behaviour no emulator shows |
| **Memory suite** (Android 17 limits) | CI (the `tribixbite.cleverkeys.memory.*` classes run in every instrumented run) and an API 37 phone (`scripts/memory-suite.sh <ip>`, §6.2) | steady-state budgets (A1/A2), leak loops (B1/B3/B8/B9), CTC and voice session release (E1/E3); on the phone also the 4 GB tier emulated with the limiter (A6) and a forced limiter kill (D3) | 4 classes + 2 scripts | CI: part of the shards; phone ~35 min (the classes run twice) | before a tag (the phone half); after a change to a cache, an ONNX session, a draw path, `onTrimMemory` or the service lifecycle (the CI half, targeted) |
| **Local trace-pool replay** | this box | swipe smoke and replay tests that read `~/.cache/cleverkeys-test/` (never committed; they skip on CI) | 2 classes | minutes | after any swipe/CTC change |
| **Coverage** | this box, `scripts/coverage-report.sh` (`--instrumented <ew-cli outputs>` adds the instrumented tier) | JaCoCo over the pure and mock tiers, plus the instrumented tier from the pre-tag emulator.wtf run | | 40+ min | before a tag, or after a large test push |

## 2. What to run for a change

Run the first matching row, then push. CI runs everything else on its own, and you keep working
while it runs. Check it at the next natural pause with
`gh run list -w CI -L 3` and `gh run view <id> --log | rg 'OK \(|Skipped tests|FAILURES'`.
A red CI result is the next task. It never waits until the end of the session.

| Change | Before pushing | After pushing |
|---|---|---|
| Docs only | nothing | nothing |
| App code covered by JVM tests | the touched classes (pure or mock tier, whichever holds them) | read CI |
| A test you wrote or strengthened (any tier) | see it red once against a deliberate break of the code it covers, then green. Batch all such breaks into ONE run. | read CI |
| Swipe / CTC / dictionary path | the touched classes + the local trace-pool replay classes | read CI and the `Skipped tests:` line |
| androidTest code, or app code only an instrumented test covers (IME window, views, services) | compile: `assembleDebug assembleDebugAndroidTest` | the push run (API 34) covers it; for an answer sooner, a targeted CI dispatch of those classes on `[34]`, or `scripts/device-suite.sh <ip> --class …` on an unlocked phone; ew-cli only by §3 |
| CI workflow or `.github/scripts/emulator-ci.sh` | `bash -n`, a YAML parse | dispatch the workflow (targeted first) and read it |
| A cache, an ONNX session, a draw path, `onTrimMemory` or the service lifecycle | `MemcgReaderTest`/`MemoryBudgetTableTest` if the budget table changed; compile the androidTest | a targeted dispatch of the memory classes (§6.2) and read their `MEM_BUDGET` lines |
| `scripts/memory-suite.sh`, `memory-limiter-probe.sh`, `device-suite.sh` or `stub-adb` | `bash scripts/testing/memory-scripts-test.sh` (a fake phone, no device; skips its interrupt case inside a Claude Code Bash tool, where signals are blocked) | CI's "Device script tests" job runs it on every push; a probe run on a phone when convenient |
| Behaviour that needs a real keyboard on a real phone (touch feel, RustDesk, TalkBack, Chrome) | the relevant tests | a device check over adb on a LAN phone (`.claude/skills/device-testing/SKILL.md`); never the Termux host |
| Before a tag | everything in §4 | |

Mock-tier memory: the whole mock tier in one JVM overflows the heap here. Run one shard,
`-PmockShard=<i>/3`, or the touched classes; CI runs all three shards.

Several agents at once (2026-12-24): the build lock here serves one build at a time, and six groups
queueing on it cost hours. Commit on your `agent/<name>` branch, push that commit to a throwaway
`verify/<name>` branch (`git push origin HEAD:refs/heads/verify/<name>`), and `ci.yml` runs the full
JVM suites, lint and scans on it. A red run works the same way: push the commit with only the tests
first. Instrumented classes: `gh workflow run instrumented-full.yml --ref verify/<name> -f
test-class=… -f api-levels='[34]'`. Delete the remote `verify/` branch when the work has landed.

## 3. emulator.wtf: when, and how frugally

Use it when one of these holds:
- a result is needed in under ~10 min to keep working (GitHub's targeted run takes 12–15);
- a device or API that GitHub's images lack (Android 18's stable release, another model, a locale);
- the pre-tag full run (§4);
- a GitHub-emulator result is suspect and needs a second, independent emulator.

Otherwise the targeted GitHub dispatch (free) answers the same question.

Every run follows these rules:
- **One batched run per iteration:** all changed classes in one `--test-targets "class A,B,…"`. Never one class per run.
- **Default flags:** `--use-orchestrator --clear-package-data --no-record-video`. Video costs upload and processing for nothing we read.
- **No flaky retries:** no `--num-flaky-test-attempts`. A flake must be seen, not silently retried.
- **Shards:** always `--shard-target-runtime 2m`, never a fixed shard count: ew-cli sizes the shards from past test times, so the count follows the suite as it grows or shrinks. Billing rounds each shard up to a minute, which the open-source grant makes moot (emulator.wtf's advice, 2026-12-05; replaced `--num-balanced-shards 2–3`).
- **Keep the caches on:** `--test-cache` and `--file-cache`, the defaults, skip an identical run and an unchanged APK upload.
- **Small test APK:** build it without `-PtestModels`, about 10 MB (it was 185 MB, 130 s per upload). Add `-PtestVoicePack` (~55 MB) for the voice tests (`VoiceInputInstrumentedTest`, `VoiceEngineReleaseInstrumentedTest`), and `-PtestModels` only for the voice benchmark's small pack or `CtcOnnxLatencyBenchmarkTest`.
- **Delete the old APK before rebuilding it** if assets were removed. AGP's incremental packager keeps the dead space; the 185 → 10 MB drop needed a fresh package.
- **Benchmarks are excluded by default:** `CtcOnnxLatencyBenchmarkTest` and `VoiceEngineDeviceBenchmark` measure speed and catch no regression. Run them only on purpose.
- **After an infrastructure error, rerun only what is missing:** on a shard error such as `PROC_FAILED_TO_ATTACH`, compare `results.xml` with the source's test list and rerun only the missing methods, `--test-targets "class A#m1,A#m2,…"`. Never rerun the whole suite.
- **Mutation evidence in one run:** apply all the deliberate breaks of a work item at once, run once, and revert.

## 4. Before a tag

All on the candidate commit:
1. CI green: pure, mock and lint.
2. Instrumented full on GitHub green on API 34 / 35 / 36 / 37.2. Re-dispatch a single red test with a
   targeted run once; a test that fails twice is a finding.
3. emulator.wtf full suite on Pixel 7 API 34 once, with the rules of §3, on APKs built with
   `-PandroidTestCoverage` and run with `--with-coverage`: the independent second emulator and the
   instrumented coverage in one run (step 6).
4. A T-run of the full suite on each of the three phones (§6), in parallel, and the device round
   of the release checklist; and `scripts/memory-suite.sh` on the API 37 Pixel (§6.2).
5. `ReleaseRecordDriftTest` green: its anchors pin the test METHOD names of published sections, so a
   renamed test needs its old name kept or a superseding row.
6. Coverage report refreshed: `scripts/coverage-report.sh --instrumented <ew-cli outputs dir>`
   right after step 3, without rebuilding in between (JaCoCo matches data to class files by id).

## 5. Changes made with this procedure (2026-12-03)

| Change | Why |
|---|---|
| CI emulator preparation (`emulator-ci.sh full`): stock IME default, `clearPackageData`, show IME with hardware keyboard, rotation lock, screen on, pixel_7 AVD, a focus probe, logcat upload | 38 environment failures down to 0 (lane K; `.claude/skills/ew-cli-testing/SKILL.md`) |
| `ImeTestSupport` select/await helpers with one logged re-request and full state in timeout messages | the keyboard-binding stall; a red run now names its cause |
| Mock tier in 3 parallel CI jobs (`-PmockShard`) | it was 14 of 25 minutes on the critical path of every push |
| `-PtestModels` opt-in for the voice pack and ctc_bench encoders | test APK 185 → 10 MB: emulator.wtf uploads and phone installs |
| `CtcLatencyGateTest` cold budget 4,500 → 9,000 ms with the observed emulator spread recorded | seven runs of the same code spread 1,018–4,569 ms; the gate exists for 10× regressions |
| ~280 weak instrumented tests made real or deleted; strengthened tests seen red | `docs/audit/2026-12-03-instrumented-test-audit-part0.md` / `-part1.md` |

Mock shard 1 on CI (2026-12-03, two of the first three sharded runs, never on this box): the
first stack trace formatted in the JVM was formatted deep in a test, on CI's 1 MB x86_64 thread
stack; the JDK's `StackTraceElement$HashedModules` initialiser ran out of stack, and a class whose
initialiser failed stays unusable, so every later stack trace threw `NoClassDefFoundError` (34
errors, MockK records call sites with stack traces) and JUnit died printing the first one,
`SwipeContractionChoiceTest.aNonEnglishDictionaryLanguageChangesNothing`. Called a one-off at
first; it was not. Fixed: the runner formats one trace at start
(`SkipReportingRunner.warmStackTraceFormatting`) and the mock JVM gets `-Xss2m`, the ARM64 default
the tier passes with. A crash that names a JDK class as "Could not initialize" points at the
first failure in the JVM, not at the test it names.

Done 2026-12-03 (the four proposals of the first version of this procedure):
- **(a) Instrumented coverage.** `-PandroidTestCoverage` turns on AGP's offline JaCoCo for the
  debug build (its debug runtime classpaths are left unlocked, so the agent never enters
  `gradle.lockfile`); `ew-cli --with-coverage` pulls one `.ec` per test;
  `scripts/coverage-report.sh --instrumented <dir>` merges them (`coverageMergeInstrumented`)
  with the JVM tiers. It rides on the pre-tag emulator.wtf run, so it costs no extra minutes. The
  JVM baseline (49.8 % lines) understated `ClipboardDatabase`, `Keyboard2View`,
  `CleverKeysService` and `SuggestionBar`, which only the instrumented tier exercises.
- **(b)** The 03:30 run is skipped when `main` has not moved since the last green nightly.
- **(c)** The instrumented suite runs on every relevant push (API 34). Not a blocking gate:
  pushes go straight to `main`, so it is a check whose red is the next task. The proposal waited
  for a green week; it was turned on early because the push run is free runner time and catches
  in ~27 min what the nightly caught the next morning.
- **(d)** CI fetches the tiny voice pack from the `langpacks` release (sha256 pinned in the
  workflow) and builds with `-PtestModels`; the LibriSpeech sample clip is tracked
  (`src/androidTestModels/assets/voicepack/README.md`), so `VoiceInputInstrumentedTest` runs.

## 6. Agent-driven runs on the three test phones

The phones cover what no emulator does: Android 17 on real hardware (Pixel 8 Pro, API 37,
with its memory limiter), a Samsung One UI build (Note10+ SM-N975U1, API 31), the Saga (API 33), real touch and real
OEM IMEs. Addresses: `memory/todo.md` "Test phones" (DHCP; second adb server `-P 5038`).

| Phone | API | Use it for |
|---|---|---|
| Pixel 8 Pro | 37 | the newest Android: anything touching insets, the IME window, permissions, predictive back. Often on its lock screen: needs the user to unlock it (agents never enter the PIN) |
| Saga (`.83` rooted, `.144`, `.1.130`) | 33 / 34 | the reference T-run phone (T2: 1,733 run, 0 failed); root on `.83` for heap probes |
| Galaxy Note10+ | 31 | Samsung's framework and keyboard (Honeyboard), the oldest API on a real phone |

`scripts/device-suite.sh <ip> [--class A,B#m]` does a whole run and leaves the phone as found:
it refuses the host phone, a locked phone and a phone another agent has checked out; writes the
OUT/IN rows in `/sdcard/agent-sharing.md`; installs the debug app, androidTest and the pinned test
runner (removing what it added afterwards); locks portrait; runs the orchestrator with
`clearPackageData` (the `.debug` package only); restores every setting it touched; and writes
`build/device-runs/<model>-<ip>-<time>/`. The three run in parallel from this box:
`for ip in <pixel> <saga> <note10>; do scripts/device-suite.sh $ip & done; wait`.

### 6.1 The voice pack in instrumented runs (2026-12-10)

The voice tests read the tiny English pack (`voicepack-moonshine-v2-tiny-en.zip`, 45 MB) and the
tracked LibriSpeech sample from the androidTest APK's `assets/voicepack/`. The pack is git-ignored;
`scripts/fetch-test-voice-pack.sh` downloads it from the `langpacks` release and checks its sha256,
and is the only place the pin lives (`ci.yml` and `instrumented-full.yml` call it).

| Build flag | Test APK | Carries |
|---|---|---|
| none | ~10 MB | no voice pack: the voice tests log `SKIPPED: voice pack asset … absent` |
| `-PtestVoicePack` | ~55 MB | the tiny pack, `sample.wav`, `sample.txt`; the build fails if the pack is missing |
| `-PtestModels` | up to ~194 MB | everything under `src/androidTestModels/assets` (also the 142 MB small pack and the ctc_bench encoders when present); wins over `-PtestVoicePack` |

Why the pack goes into the APK rather than being pushed to the phone and imported: the tests run in
the app's UID, which cannot read a file `adb push` leaves in `/data/local/tmp`, and the asset path is
what CI already proved; `-PtestVoicePack` keeps the cost to one 45 MB asset (one install per run,
the voice tests ~15 s each on the emulator) instead of the 194 MB of every test model.

- **CI**: `instrumented-full.yml` fetches the pack, builds with `-PtestVoicePack`, and fails the build
  if the APK lacks it. Each shard prints the `RAN:` markers (androidTest `TestMarkers.kt`) and the
  `MEM` / `VOICE_*` / `CTC_RELEASE` measurement lines from its logcat, so the log says whether
  `VoiceEngineReleaseInstrumentedTest#closingTheEngineReturnsItsNativeMemoryEveryCycle` ran:
  `RAN: VoiceEngineReleaseInstrumentedTest#… voicepack-moonshine-v2-tiny-en.zip`.
- **A LAN phone**: build the APKs with the pack, then run as usual:
  `bash scripts/fetch-test-voice-pack.sh && scripts/gradle-guard.sh assembleDebug assembleDebugAndroidTest -PtestVoicePack`,
  then `scripts/device-suite.sh <ip> [--class …]`. The script reports
  `voice pack in the androidTest APK: yes/NO` at the start and in `summary.txt`, with the `RAN:`
  and measurement lines.

When:
- before a tag: the full suite on all three (§4 step 4);
- after a change only a real phone shows (IME window, rotation, OEM keyboard interplay): the
  changed classes with `--class` on the phone that matters, usually the Pixel and one Saga;
- never as a substitute for CI: a phone run holds a shared device that other projects' agents use.

Device rounds (typing in Chrome over CDP, screenshots, TalkBack) stay manual agent work under
`.claude/skills/device-testing/SKILL.md` and the release checklist; the script does not drive Chrome.

### 6.2 The memory suite (Android 17 memory limits, 2026-12-10)

Plan and thresholds: `docs/plans/2026-12-09-android17-memory-limits-test-plan.md` §3. Budgets live in
one table, `src/androidTest/assets/memory-budgets.tsv`, read by the instrumented tests (from their
APK) and by `memory-suite.sh`; `MemoryBudgetTableTest` (pure, every push) checks that it parses and
has a row at both venues for every check. Rows marked *provisional* are ceilings derived from
earlier figures: replace each with 1.25 × the median of its first three runs and say so in its basis.

| Piece | Where | What |
|---|---|---|
| `MemcgReaderTest`, `MemoryBudgetTableTest` | pure tier, every push | the cgroup v2 / `/proc/self/status` readers and the budget table |
| `tribixbite.cleverkeys.memory.MemoryBudgetInstrumentedTest` | instrumented | A1 hidden English, A2 typing English, A2 typing en + de with the Aurora scene: Java live, native live, counted |
| `tribixbite.cleverkeys.memory.ImeMemoryLeakInstrumentedTest` | instrumented | B1 show/hide ×30, B3 language switches ×10 rounds, B8 rotation ×10, B9 service recreation ×5, each after 5 warm-ups: growth |
| `tribixbite.cleverkeys.memory.CtcSessionReleaseInstrumentedTest` | instrumented | E1: CTC adapter decode + shutdown ×10, encoder session create + close ×20 (logs the execution provider) |
| `tribixbite.cleverkeys.stt.VoiceEngineReleaseInstrumentedTest` | instrumented, voice pack (§6.1) | E3 |
| `scripts/memory-limiter-probe.sh <serial> [--pkg P]` | any phone, read-only | the limiter status, the UID cgroup, meminfo and exit records in one summary |
| `scripts/memory-suite.sh <ip> [--phases …]` | a phone with the limiter (API 37, status version 2) | probe, the four classes, A6 (`am memory-limiter manual -u <uid> 1024MB`, the classes again), D3 (`manual <pid> 30MB` on the keyboard's process, recovery checks); restores and reads back every override |
| `bash scripts/testing/memory-scripts-test.sh` | this box, and CI (`ci.yml` "Device script tests", every push) | the probe, memory-suite.sh and device-suite.sh's setting checks against `scripts/testing/stub-adb`, a fake phone |

"Counted" is anon + shmem + swap: of the package UID's cgroup where the test can read it (API 37
phones), else RssAnon + RssShmem + VmSwap of `/proc/self/status` (the CI images), else PSS minus
graphics. Each `MEM` line names its source; the emulator and phone rows of the table differ because
the sources do.

The CI half, targeted (one dispatch at a time per branch):

```
gh workflow run instrumented-full.yml --ref develop -f api-levels='[34]' \
  -f test-class=tribixbite.cleverkeys.memory.MemoryBudgetInstrumentedTest,tribixbite.cleverkeys.memory.ImeMemoryLeakInstrumentedTest,tribixbite.cleverkeys.memory.CtcSessionReleaseInstrumentedTest,tribixbite.cleverkeys.stt.VoiceEngineReleaseInstrumentedTest
```

Each shard's log lists `RAN:` per test that measured, then the `MEM …`, `MEM_BUDGET … ok|OVER`,
`MEM_VIEWS`, `MEM_RETIRED`, `CTC_RELEASE` and `VOICE_RELEASE` lines.

The phone half, before a tag, on the API 37 Pixel (unlocked by the user; agents never enter the PIN):

```
bash scripts/fetch-test-voice-pack.sh
scripts/gradle-guard.sh assembleDebug assembleDebugAndroidTest -PtestVoicePack
scripts/memory-limiter-probe.sh <ip>:5555          # read-only, any time
scripts/memory-suite.sh <ip>                       # ~35 min; build/memory-runs/<model>-<ip>-<time>/summary.txt
```

`memory-suite.sh` never reboots, never clears data (it runs the classes through `device-suite.sh
--nested --no-install --keep-data`), and on any exit clears its limiter overrides and reads back the
limiter status, the UID cgroup's `memory.high`/`memory.max`, the IMEs and the install check; a
difference is printed and the exit status is 3. An abort after the phone is checked out (a failed install, an
interrupt) restores too and exits 1; a refusal before that changes nothing and exits 1. Before it changes anything it checks the settings it will restore
read back as real values (a failed or empty `settings get` stops the run; `device-suite.sh` does the
same). Without the limiter (status version other than 2)
the A6 and D3 phases say SKIPPED and the rest runs. What D3 does not cover (typing, the composing
word, learning older than 30 s, clipboard row counts) stays in the manual device round.
