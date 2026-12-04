# Test suites: what runs where, and when (2026-12-03)

The procedure every session follows for CleverKeys tests. It replaces ad-hoc choices between the
local box, GitHub CI, emulator.wtf and the LAN phones. The test-writing rules (what a test must
assert) stay in `docs/specs/testing-strategy.md`. The ew-cli flags and traps are in
`.claude/skills/ew-cli-testing.md`, and the phone recipes in `.claude/skills/device-testing.md`.

Aims, in order: catch regressions before the user does, never wait idle on a run that could run
elsewhere, and spend emulator.wtf minutes (an open-source grant since 2026-12-03, not unlimited)
only where nothing free answers the question.

## 1. The suites

Wall times were measured 2026-12-03.

| Suite | Where | What it runs | Size | Wall time | Trigger |
|---|---|---|---|---|---|
| **Touched classes** | this box, `scripts/gradle-guard.sh runPureTests/runMockTests -PtestClass=…` | the classes you changed or that cover what you changed | a few classes | 2–10 min (mostly compile) | you, before every push |
| **CI** (`ci.yml`) | GitHub, every push to `main`/PR | assembleDebug, all pure tests, all mock tests (3 parallel shards since 2026-12-03), debug lint, release lint, dependency and security scans | pure 4,537 / mock 3,170 | 15 min since the 3-shard split (first run 47247899146; was ~25 with the mock tier in one job) | push |
| **Nightly** (`nightly.yml`) | GitHub, 02:30 UTC | pure + mock, then publishes the `nightly` prerelease | as CI | ~25 min | schedule |
| **Instrumented full** (`instrumented-full.yml`) | GitHub emulators, API 34 / 35 / 36 × 4 orchestrated shards, data cleared per test | every androidTest except `CtcOnnxLatencyBenchmarkTest` | ~1,650 per API | ~27 min | 03:30 UTC nightly; `gh workflow run` on demand |
| **Instrumented targeted** | same workflow with `-f test-class=A,B` (and `-f api-levels='[34]'`) | the named classes/methods | any | ~12–15 min | you, on demand |
| **Low-API gate** (`ui-testing.yml`) | GitHub emulators API 24 / 29 / 34 | the curated six-class gate (`CuratedInstrumentationListTest` pins the list) | 6 classes | ~15 min | PR, 06:00 UTC daily, dispatch. The only CI coverage of minSdk 24 and API 29. |
| **Release gate** (`release.yml`) | GitHub, tag push | pure, mock, lint, androidTest compile, the six-class gate on an emulator, then signing | | | tag |
| **emulator.wtf** (ew-cli from this box) | emulator.wtf, Pixel 7 API 34 by default (other APIs/models on request) | named classes, or the full suite | any | targeted 3–8 min; full ~25 min in 3 shards | you, by the rules in §3 |
| **Phones** | LAN Saga / Pixel / Seeker (`memory/todo.md` "Test phones") | the full suite under the orchestrator (T-runs), and device rounds by hand over adb | ~1,700 | T-run ~75 min | before a tag; for real-IME behaviour no emulator shows |
| **Local trace-pool replay** | this box | swipe smoke and replay tests that read `~/.cache/cleverkeys-test/` (never committed; they skip on CI) | 2 classes | minutes | after any swipe/CTC change |
| **Coverage** | this box, `scripts/coverage-report.sh` | JaCoCo over the pure and mock tiers | | 40+ min | before a tag, or after a large test push |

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
| androidTest code, or app code only an instrumented test covers (IME window, views, services) | compile: `assembleDebug assembleDebugAndroidTest` | a targeted CI dispatch of those classes on `[34]`; use ew-cli instead only by §3 |
| CI workflow or `emulator-ci.sh` | `bash -n`, a YAML parse | dispatch the workflow (targeted first) and read it |
| Behaviour that needs a real keyboard on a real phone (touch feel, RustDesk, TalkBack, Chrome) | the relevant tests | a device check over adb on a LAN phone (`device-testing.md`); never the Termux host |
| Before a tag | everything in §4 | |

Mock-tier memory: the whole mock tier in one JVM overflows the heap here. Run one shard,
`-PmockShard=<i>/3`, or the touched classes; CI runs all three shards.

## 3. emulator.wtf: when, and how frugally

Use it when one of these holds:
- a result is needed in under ~10 min to keep working (GitHub's targeted run takes 12–15);
- a device or API that GitHub's images lack (API 37, another model, a locale);
- the pre-tag full run (§4);
- a GitHub-emulator result is suspect and needs a second, independent emulator.

Otherwise the targeted GitHub dispatch (free) answers the same question.

Every run follows these rules:
- **One batched run per iteration:** all changed classes in one `--test-targets "class A,B,…"`. Never one class per run.
- **Default flags:** `--use-orchestrator --clear-package-data --no-record-video`. Video costs upload and processing for nothing we read.
- **No flaky retries:** no `--num-flaky-test-attempts`. A flake must be seen, not silently retried.
- **Shards:** `--num-balanced-shards 2–3` only for runs over ~400 tests; each shard pays an emulator boot.
- **Keep the caches on:** `--test-cache` and `--file-cache`, the defaults, skip an identical run and an unchanged APK upload.
- **Small test APK:** build it without `-PtestModels`, about 10 MB (it was 185 MB, 130 s per upload). Add `-PtestModels` only for `VoiceInputInstrumentedTest`, the voice benchmark or `CtcOnnxLatencyBenchmarkTest`.
- **Delete the old APK before rebuilding it** if assets were removed. AGP's incremental packager keeps the dead space; the 185 → 10 MB drop needed a fresh package.
- **Benchmarks are excluded by default:** `CtcOnnxLatencyBenchmarkTest` and `VoiceEngineDeviceBenchmark` measure speed and catch no regression. Run them only on purpose.
- **After an infrastructure error, rerun only what is missing:** on a shard error such as `PROC_FAILED_TO_ATTACH`, compare `results.xml` with the source's test list and rerun only the missing methods, `--test-targets "class A#m1,A#m2,…"`. Never rerun the whole suite.
- **Mutation evidence in one run:** apply all the deliberate breaks of a work item at once, run once, and revert.

## 4. Before a tag

All on the candidate commit:
1. CI green: pure, mock and lint.
2. Instrumented full on GitHub green on API 34 / 35 / 36. Re-dispatch a single red test with a
   targeted run once; a test that fails twice is a finding.
3. emulator.wtf full suite on Pixel 7 API 34 once, with the rules of §3. It is the independent
   second emulator.
4. A phone T-run of the full suite (Saga, orchestrator, `clearPackageData`, rotation locked) and the
   device round of the release checklist.
5. `ReleaseRecordDriftTest` green: its anchors pin the test METHOD names of published sections, so a
   renamed test needs its old name kept or a superseding row.
6. Coverage report refreshed if the test push since the last baseline was large.

## 5. Changes made with this procedure (2026-12-03)

| Change | Why |
|---|---|
| CI emulator preparation (`emulator-ci.sh full`): stock IME default, `clearPackageData`, show IME with hardware keyboard, rotation lock, screen on, pixel_7 AVD, a focus probe, logcat upload | 38 environment failures down to 0 (lane K; `ew-cli-testing.md`) |
| `ImeTestSupport` select/await helpers with one logged re-request and full state in timeout messages | the keyboard-binding stall; a red run now names its cause |
| Mock tier in 3 parallel CI jobs (`-PmockShard`) | it was 14 of 25 minutes on the critical path of every push |
| `-PtestModels` opt-in for the voice pack and ctc_bench encoders | test APK 185 → 10 MB: emulator.wtf uploads and phone installs |
| `CtcLatencyGateTest` cold budget 4,500 → 9,000 ms with the observed emulator spread recorded | seven runs of the same code spread 1,018–4,569 ms; the gate exists for 10× regressions |
| ~280 weak instrumented tests made real or deleted; strengthened tests seen red | `docs/audit/2026-12-03-instrumented-test-audit-part0.md` / `-part1.md` |

Watch item: the first sharded run lost shard 1 to a JVM error while printing a test failure
(`NoClassDefFoundError: … StackTraceElement$HashedModules`, i.e. a StackOverflowError underneath)
in `SwipeContractionChoiceTest.aNonEnglishDictionaryLanguageChangesNothing`. It passed alone,
in the same position locally (867 tests) and in the rerun, so it is a one-off, probably MockK's
inline static mocking. If it recurs, give the mock JVM a larger thread stack (`-Xss`) before
suspecting the test.

Proposed, not done:
- **(a)** Instrumented coverage. ew-cli has `--with-coverage`, but the debug build does not enable androidTest coverage. Enable it, merge the result into `scripts/coverage-report.sh` and run it once per release. The JVM baseline (49.8 % lines) understates `ClipboardDatabase`, `Keyboard2View`, `CleverKeysService` and `SuggestionBar`, which only the instrumented tier exercises.
- **(b)** Skip the 03:30 instrumented run when `main` has not moved since the last green one. It saves runner time, not developer time.
- **(c)** Make the instrumented workflow a push gate once it has been green for a week of nightlies. Until then a nightly red is triaged the next morning.
- **(d)** Fetch the small voice pack in CI, so `VoiceInputInstrumentedTest` stops skipping there.
