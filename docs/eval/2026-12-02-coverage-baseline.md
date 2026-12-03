# JVM test coverage baseline, 2026-12-02

First measurement of what the pure and mock JVM tiers execute in `src/main` (repo-health audit
H11, pre-tag coverage push lane A). Measured 2026-12-03 01:42–02:20 on the Termux dev box at
`b11dfd821` plus the tooling commits (no `src/main` change).

## Result

Total: 35057 of 70358 lines covered (49.8%), 23139 of 48013 branches (48.2%), 528 source files, 85 with no covered line.

- Tests behind the number: 7,621 run, 0 failed, 16 skipped (pure 4,507 in 3 JVMs; mock 3,114 in
  9 JVMs of 30 classes).
- Not measured: the instrumented tier (1,733 tests on a phone). Activities, Compose settings
  sections, `CleverKeysService`, `ClipboardDatabase` (SQLite) and the views are exercised there,
  so their 0–20 % here means "no JVM test reaches them", not "untested".
- The 201 source-scan test files (repo-health audit §3) contribute nothing to these numbers: a
  test that reads a `.kt` file executes none of it. That is the point of measuring.

## Method

- JaCoCo 0.8.12 agent on the forked test JVMs of `runPureTests` and `runMockTests`, attached only
  when Gradle gets `-Pcoverage` (`gradle/coverage.gradle`; a normal build resolves no JaCoCo
  artifact). The `jacoco` Gradle plugin is not used: it attaches to `Test` tasks, and both tiers
  are `JavaExec` tasks because `testDebugUnitTest` cannot run on ARM64.
- Instrumentation is limited to `tribixbite.cleverkeys.*` minus `*Test` / `*Eval` classes. The
  report reads the class files in `build/tmp/kotlin-classes/debug` (generated `R` / `BuildConfig`
  are not in it) and the sources in `src/main/kotlin`.
- `scripts/coverage-report.sh` runs one Gradle call per shard through `gradle-guard.sh` (pure: 140
  classes per JVM, mock: 30), so the build lock is released between shards, then merges every
  `build/coverage/exec/*.exec` with the JaCoCo CLI (`coverageReport`).
- `scripts/coverage-gaps.py` turns `jacoco.xml` into per-source-file rows. Rows are per FILE, not
  per JVM class: one Kotlin file compiles to its class plus one class per lambda, companion and
  nested type. Report entries with no source under `src/main` are left out (22 entries, 315
  lines: the debug source set's three test activities, the generated `SettingsSearchIndex.kt`,
  and library code inlined under its own file name such as Compose's `LazyDsl.kt`).
- Risk order in `gaps.tsv`: files touched by a commit since `baa75be8` (2026-11-25, the last
  full review) first, then by missed lines.

Limits of the numbers:

- A covered line was executed, not asserted on. Coverage finds code no test reaches; it does not
  show that reached code is checked. New tests are mutation-checked for that reason.
- Kotlin `inline` functions are counted at the call site's file, and a `when` over an enum or a
  null-safe chain adds compiler-generated branches, so branch percentages read low.
- The agent slows dictionary-heavy tests: mock shard 4 (the `CorrectionLanguageDrift` scans) took
  17 of the run's 38 minutes. No test failed under the agent.
- Thirteen tests that need opt-in data skipped (below), so `stt/` is under-counted on this box.

## Skipped tests in this run (audit H10)

Both runners now print `Skipped tests: N` and one `SKIPPED [...] Class#method: reason` line per
skip (`testsupport.SkipReportingRunner`); `-PmaxSkips=<n>` fails a run that skips more. This run:

| Tests | Class | Reason |
|---:|---|---|
| 10 | `stt.moonshine.MoonshineV2StreamingEngineTest` (pure) | voice pack not built (`build/voicepacks/voicepack-moonshine-v2-{tiny,small}-en.zip`) |
| 3 | `swipe.geometric.CtcVsGeoLocalCorpusTest` (pure) | opt-in measurement, `-PgeoFull=true` |
| 3 | `LanguageDetectionEvalTest` (mock) | opt-in measurement, `-PgeoFull=true` |

The ten Moonshine tests are the whole streaming-engine suite: on a box (or CI runner) without the
built voice pack, the engine's only JVM tests report `OK`. Building the pack before the pure
tier, or running the tier with `-PmaxSkips=6` (the six opt-in measurements), makes that a failure.

## Coverage by package

Top-level package under `tribixbite.cleverkeys`; `(root)` includes the `activities/`,
`clipboard/` and `emoji/` directories whose files declare the root package.

| Package | Files | Lines | Missed lines | Line % | Branches | Missed branches | Branch % |
|---|---:|---:|---:|---:|---:|---:|---:|
| `(root)` | 205 | 38809 | 20770 | 46.5 | 28436 | 15762 | 44.6 |
| `ui` | 50 | 7083 | 6700 | 5.4 | 2721 | 2529 | 7.1 |
| `customization` | 25 | 3358 | 1798 | 46.5 | 2151 | 1551 | 27.9 |
| `theme` | 39 | 5854 | 1604 | 72.6 | 3289 | 1287 | 60.9 |
| `swipe` | 69 | 3986 | 932 | 76.6 | 3072 | 1007 | 67.2 |
| `gif` | 9 | 958 | 789 | 17.6 | 472 | 349 | 26.1 |
| `stt` | 17 | 1489 | 692 | 53.5 | 1009 | 463 | 54.1 |
| `popover` | 5 | 521 | 398 | 23.6 | 438 | 339 | 22.6 |
| `prefs` | 8 | 912 | 362 | 60.3 | 452 | 200 | 55.8 |
| `ml` | 4 | 557 | 235 | 57.8 | 220 | 74 | 66.4 |
| `clipboard` | 27 | 1252 | 218 | 82.6 | 1466 | 384 | 73.8 |
| `personalization` | 3 | 424 | 141 | 66.7 | 130 | 31 | 76.2 |
| `backup` | 26 | 1816 | 127 | 93.0 | 1434 | 345 | 75.9 |
| `minimize` | 2 | 148 | 119 | 19.6 | 77 | 51 | 33.8 |
| `autofill` | 1 | 116 | 116 | 0.0 | 14 | 14 | 0.0 |
| `onnx` | 1 | 122 | 110 | 9.8 | 44 | 33 | 25.0 |
| `a11y` | 4 | 325 | 94 | 71.1 | 337 | 109 | 67.7 |
| `autocorrect` | 15 | 781 | 42 | 94.6 | 807 | 75 | 90.7 |
| `contextaware` | 6 | 1133 | 28 | 97.5 | 782 | 161 | 79.4 |
| `langpack` | 7 | 423 | 18 | 95.7 | 358 | 57 | 84.1 |
| `persist` | 3 | 60 | 7 | 88.3 | 18 | 2 | 88.9 |
| `gesture` | 1 | 163 | 1 | 99.4 | 256 | 50 | 80.5 |
| `legal` | 1 | 68 | 0 | 100.0 | 30 | 1 | 96.7 |

## Top 25 files by missed lines

| # | File | Missed lines | Lines | Line % | Missed branches | Branch % | Commits since `baa75be8` |
|---:|---|---:|---:|---:|---:|---:|---:|
| 1 | `tribixbite.cleverkeys.Emoji` | 1194 | 1194 | 0.0 | 760 | 0.0 | 0 |
| 2 | `tribixbite.cleverkeys.ClipboardDatabase` | 1156 | 1286 | 10.1 | 629 | 7.8 | 6 |
| 3 | `tribixbite.cleverkeys.Keyboard2View` | 1136 | 1420 | 20.0 | 1025 | 19.0 | 6 |
| 4 | `tribixbite.cleverkeys.ThemeSettingsActivity` | 982 | 1025 | 4.2 | 609 | 0.0 | 0 |
| 5 | `tribixbite.cleverkeys.CleverKeysService` | 850 | 857 | 0.8 | 608 | 0.3 | 38 |
| 6 | `tribixbite.cleverkeys.LayoutManagerActivity` | 847 | 885 | 4.3 | 632 | 5.1 | 0 |
| 7 | `tribixbite.cleverkeys.customization.CommandPaletteDialog` | 845 | 845 | 0.0 | 699 | 0.0 | 0 |
| 8 | `tribixbite.cleverkeys.SuggestionBar` | 813 | 826 | 1.6 | 523 | 1.3 | 2 |
| 9 | `tribixbite.cleverkeys.LauncherActivity` | 763 | 763 | 0.0 | 276 | 0.0 | 0 |
| 10 | `tribixbite.cleverkeys.theme.BackdropDrawable` | 739 | 759 | 2.6 | 570 | 1.4 | 0 |
| 11 | `tribixbite.cleverkeys.ClipboardHistoryView` | 698 | 1639 | 57.4 | 866 | 43.2 | 16 |
| 12 | `tribixbite.cleverkeys.ClipboardManager` | 671 | 1084 | 38.1 | 832 | 25.1 | 13 |
| 13 | `tribixbite.cleverkeys.SettingsActivity` | 640 | 640 | 0.0 | 125 | 0.0 | 12 |
| 14 | `tribixbite.cleverkeys.ShortSwipeCustomizationActivity` | 560 | 566 | 1.1 | 390 | 1.0 | 0 |
| 15 | `tribixbite.cleverkeys.BackupRestorePreviewDialogs` | 509 | 637 | 20.1 | 529 | 17.3 | 1 |
| 16 | `tribixbite.cleverkeys.Config` | 455 | 922 | 50.7 | 78 | 75.4 | 13 |
| 17 | `tribixbite.cleverkeys.ui.settings.sections.MultiLanguageSection` | 453 | 461 | 1.7 | 235 | 2.9 | 7 |
| 18 | `tribixbite.cleverkeys.ShortSwipeCalibrationActivity` | 447 | 447 | 0.0 | 213 | 0.0 | 0 |
| 19 | `tribixbite.cleverkeys.WordPredictor` | 445 | 1886 | 76.4 | 564 | 69.4 | 45 |
| 20 | `tribixbite.cleverkeys.ui.settings.sections.AutoCorrectionSection` | 425 | 425 | 0.0 | 74 | 0.0 | 1 |
| 21 | `tribixbite.cleverkeys.swipe.CtcEngineAdapter` | 399 | 416 | 4.1 | 203 | 2.9 | 8 |
| 22 | `tribixbite.cleverkeys.ui.settings.SettingsPersistence` | 385 | 385 | 0.0 | 196 | 0.0 | 5 |
| 23 | `tribixbite.cleverkeys.KeyboardReceiver` | 381 | 598 | 36.3 | 282 | 26.9 | 13 |
| 24 | `tribixbite.cleverkeys.ui.settings.sections.InputBehaviorSection` | 371 | 371 | 0.0 | 87 | 0.0 | 1 |
| 25 | `tribixbite.cleverkeys.ui.settings.sections.AppearanceSection` | 363 | 365 | 0.5 | 16 | 0.0 | 1 |

`Emoji.kt` is the emoji name table (data, read on a device); the activities, `SuggestionBar`,
`Keyboard2View`, `BackdropDrawable` and the settings sections are view code.

## Top 25 files by missed lines, changed since `baa75be8`

The regression-risk list: code that changed in the release window and that no JVM test executes.

| # | File | Missed lines | Lines | Line % | Missed branches | Branch % | Commits since `baa75be8` |
|---:|---|---:|---:|---:|---:|---:|---:|
| 1 | `tribixbite.cleverkeys.ClipboardDatabase` | 1156 | 1286 | 10.1 | 629 | 7.8 | 6 |
| 2 | `tribixbite.cleverkeys.Keyboard2View` | 1136 | 1420 | 20.0 | 1025 | 19.0 | 6 |
| 3 | `tribixbite.cleverkeys.CleverKeysService` | 850 | 857 | 0.8 | 608 | 0.3 | 38 |
| 4 | `tribixbite.cleverkeys.SuggestionBar` | 813 | 826 | 1.6 | 523 | 1.3 | 2 |
| 5 | `tribixbite.cleverkeys.ClipboardHistoryView` | 698 | 1639 | 57.4 | 866 | 43.2 | 16 |
| 6 | `tribixbite.cleverkeys.ClipboardManager` | 671 | 1084 | 38.1 | 832 | 25.1 | 13 |
| 7 | `tribixbite.cleverkeys.SettingsActivity` | 640 | 640 | 0.0 | 125 | 0.0 | 12 |
| 8 | `tribixbite.cleverkeys.BackupRestorePreviewDialogs` | 509 | 637 | 20.1 | 529 | 17.3 | 1 |
| 9 | `tribixbite.cleverkeys.Config` | 455 | 922 | 50.7 | 78 | 75.4 | 13 |
| 10 | `tribixbite.cleverkeys.ui.settings.sections.MultiLanguageSection` | 453 | 461 | 1.7 | 235 | 2.9 | 7 |
| 11 | `tribixbite.cleverkeys.WordPredictor` | 445 | 1886 | 76.4 | 564 | 69.4 | 45 |
| 12 | `tribixbite.cleverkeys.ui.settings.sections.AutoCorrectionSection` | 425 | 425 | 0.0 | 74 | 0.0 | 1 |
| 13 | `tribixbite.cleverkeys.swipe.CtcEngineAdapter` | 399 | 416 | 4.1 | 203 | 2.9 | 8 |
| 14 | `tribixbite.cleverkeys.ui.settings.SettingsPersistence` | 385 | 385 | 0.0 | 196 | 0.0 | 5 |
| 15 | `tribixbite.cleverkeys.KeyboardReceiver` | 381 | 598 | 36.3 | 282 | 26.9 | 13 |
| 16 | `tribixbite.cleverkeys.ui.settings.sections.InputBehaviorSection` | 371 | 371 | 0.0 | 87 | 0.0 | 1 |
| 17 | `tribixbite.cleverkeys.ui.settings.sections.AppearanceSection` | 363 | 365 | 0.5 | 16 | 0.0 | 1 |
| 18 | `tribixbite.cleverkeys.gif.GifDatabase` | 320 | 327 | 2.1 | 109 | 5.2 | 1 |
| 19 | `tribixbite.cleverkeys.ui.settings.sections.PrivacySection` | 317 | 317 | 0.0 | 138 | 0.0 | 3 |
| 20 | `tribixbite.cleverkeys.SuggestionHandler` | 314 | 2139 | 85.3 | 797 | 68.5 | 55 |
| 21 | `tribixbite.cleverkeys.ui.settings.sections.LearningDataSection` | 311 | 311 | 0.0 | 210 | 0.0 | 1 |
| 22 | `tribixbite.cleverkeys.BackupRestoreManager` | 308 | 1369 | 77.5 | 227 | 58.4 | 7 |
| 23 | `tribixbite.cleverkeys.ui.settings.sections.GestureTuningSection` | 301 | 301 | 0.0 | 28 | 0.0 | 1 |
| 24 | `tribixbite.cleverkeys.BackupRestoreActivity` | 277 | 277 | 0.0 | 153 | 0.0 | 2 |
| 25 | `tribixbite.cleverkeys.ui.settings.sections.ClipboardSection` | 273 | 281 | 2.8 | 56 | 20.0 | 2 |

Reachable on the JVM, changed in the window, and still thin after this push (candidates for the
next tests, in the order of the list above): `ClipboardManager` (671 missed lines, 13 commits),
`Config` (455, mostly the preference-loading constructor), `CtcEngineAdapter` (399; ONNX runs in
the pure tier through the AAR natives), `KeyboardReceiver` (381; GIF insert and inline-field
paths), `GeometricEngineAdapter` (234; `buildGeometry` and `dictionaryFor`),
`customization.CustomShortSwipeExecutor` (165; the intent paths toast through
`Handler(Looper)`, which the android.jar stubs cannot construct), `DictionaryDataSource` (183;
the user-dictionary provider paths), `BigramModel` (124; static LM loading and
`contextualProbability`), `personalization.PersonalizationEngine` (112).

## Gaps closed in this push

Three files from the changed list whose user-visible logic no JVM test executed; each new test is
behavioural and mutation-checked (table in the lane report):

| File | Was (missed / lines) | Test (mock tier) |
|---|---|---|
| `ContractionCollisionScanner` | 101 / 108 | `ContractionCollisionScanTest` |
| `ClipboardEntry` (`RelativeTime`) | 69 / 117 | `ClipboardRelativeTimeTest` |
| `EditorInfoHelper` | 39 / 50 | `EditorInfoActionInfoTest` |

## Re-run

```bash
scripts/coverage-report.sh --fresh          # both tiers, about 40 minutes on the dev box
scripts/coverage-report.sh --tier pure      # one tier (merges with whatever exec data exists)
scripts/coverage-report.sh --report-only    # rebuild the report from existing exec data
scripts/coverage-gaps.py --since <commit>   # re-rank with another base commit
```

Output is in `build/coverage/report/`: `html/index.html` (per line), `jacoco.xml`, `jacoco.csv`,
`gaps.tsv` (columns: class, missed_lines, missed_branches, covered_pct, branch_covered_pct,
lines, branches, commits_since_<base>, source) and `summary.md` (the tables above). Shard logs
are in `build/coverage/logs/`, skipped tests in `build/coverage/skips/`. A finished shard is not
repeated unless `--fresh` is given; use `--fresh` after any source change. One class with
coverage: `scripts/gradle-guard.sh runMockTests -Pcoverage -PtestClass=<Class> -PcoverageLabel=<name>`
then `scripts/gradle-guard.sh coverageReport -Pcoverage`.

A coverage percentage is not a release gate here; the gate stays "0 failed". Use the changed-file
list before a tag to see which changed code has no JVM test.
