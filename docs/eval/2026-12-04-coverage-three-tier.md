# Coverage, three tiers (pure + mock + instrumented), 2026-12-04

Candidate commit `220a5c0d1`. Pure and mock tiers from `scripts/coverage-report.sh` (7732 tests,
0 failed, 17 skipped); instrumented tier from one emulator.wtf full run on Pixel 7 API 34
(`--with-coverage`, APKs built with `-PandroidTestCoverage`, no rebuild before the report): 1682
tests, 0 failed, 6 skipped by assumption, 1682 `.ec` files merged. Run
https://emulator.wtf/o/8c0c67fa-f27d-470c-b64b-54f8d9a3157a/r/69bf1706-49b1-4c45-b20c-719fb33cb9bf.
JVM-only baseline: `docs/eval/2026-12-02-coverage-baseline.md` (49.8 % lines, 48.2 % branches).

> **Correction (2026-12-05, todo A13): the instrumented tier below misses 482 class files.**
> AGP 8.8's `JacocoTask` copies a class UNinstrumented when its path matches
> `.+?R\$?.*?\.class$` or `.+?Manifest\$?.*?\.class$`, patterns meant for `R` and `Manifest`
> classes that match any class with a capital R (or "Manifest") after its first character. The
> instrumented .ec files therefore held no data for those classes, and the figures below are
> JVM-tier only for them. Whole classes affected include `BackupRestoreActivity` (0 % above),
> `BackupRestoreManager`, `BackupRestorePreviewDialogs`, `BackupRestoreSection`,
> `KeyboardReceiver`, `RotationShowGuard`, `RelativeTime`, `SettingsResetPolicy`,
> `VoicePackManifest`, `LanguagePackManifest`; for others (`CleverKeysService`,
> `SuggestionHandler`, `ClipboardHistoryView`, `KeyEventHandler`, `WordPredictor`, …) only their
> nested classes and lambdas whose names hold an R were missed. 180 source files in all.
>
> Shown on emulator.wtf (run `7f693b52`, Pixel 7 API 34): the per-test .ec files of the two
> `BackupRestoreActivityHeadless*` classes, which launch the activity and pass, list
> `DirectBootAwarePreferences` and `BackupPassphraseStore` but no `BackupRestoreActivity` or
> `BackupRestoreManager`; in `build/intermediates/classes/debug/jacocoDebug` both class files
> were byte-identical to the uninstrumented Kotlin output.
>
> Fixed in `build.gradle` (`-PandroidTestCoverage` block, branch `agent/cov-pins`): after
> `jacocoDebug`, the app's classes AGP skipped are instrumented with the same JaCoCo version
> (`org.jacoco.core` 0.8.12, offline mode); real `R`, `Manifest` and `BuildConfig` classes stay
> skipped. The build log reports `jacocoDebug: instrumented 482 app classes AGP's R/Manifest
> patterns had skipped`. Rerun of those tests with coverage (run `c63d34eb`, 22 tests): merged
> and reported against the same build's class files, `BackupRestoreActivity` 232 of 293 lines
> (79.2 %), `BackupRestoreManager` 330 of 1375 from these tests alone. The numbers below stand
> until the next pre-tag full run with this build; expect them to rise for the classes listed.

The text below is `build/coverage/report/summary.md` verbatim.

Total: 51737 of 70485 lines covered (73.4%), 29836 of 48060 branches (62.1%), 529 source files, 30 with no covered line.

| Package | Files | Lines | Missed lines | Line % | Branches | Missed branches | Branch % |
|---|---:|---:|---:|---:|---:|---:|---:|
| `(root)` | 206 | 38915 | 9619 | 75.3 | 28475 | 10966 | 61.5 |
| `ui` | 50 | 7092 | 4123 | 41.9 | 2721 | 1908 | 29.9 |
| `theme` | 39 | 5854 | 1257 | 78.5 | 3289 | 1127 | 65.7 |
| `customization` | 25 | 3358 | 930 | 72.3 | 2151 | 1121 | 47.9 |
| `stt` | 17 | 1489 | 675 | 54.7 | 1009 | 458 | 54.6 |
| `gif` | 9 | 958 | 573 | 40.2 | 472 | 298 | 36.9 |
| `prefs` | 8 | 912 | 354 | 61.2 | 452 | 196 | 56.6 |
| `swipe` | 69 | 3986 | 288 | 92.8 | 3072 | 764 | 75.1 |
| `popover` | 5 | 521 | 251 | 51.8 | 438 | 241 | 45.0 |
| `personalization` | 3 | 425 | 139 | 67.3 | 130 | 30 | 76.9 |
| `ml` | 4 | 557 | 118 | 78.8 | 220 | 45 | 79.5 |
| `backup` | 26 | 1826 | 86 | 95.3 | 1434 | 330 | 77.0 |
| `clipboard` | 27 | 1253 | 79 | 93.7 | 1474 | 257 | 82.6 |
| `onnx` | 1 | 122 | 67 | 45.1 | 44 | 26 | 40.9 |
| `autofill` | 1 | 116 | 57 | 50.9 | 14 | 12 | 14.3 |
| `a11y` | 4 | 325 | 44 | 86.5 | 337 | 83 | 75.4 |
| `minimize` | 2 | 148 | 30 | 79.7 | 77 | 25 | 67.5 |
| `contextaware` | 6 | 1133 | 27 | 97.6 | 782 | 159 | 79.7 |
| `langpack` | 7 | 423 | 17 | 96.0 | 358 | 53 | 85.2 |
| `autocorrect` | 15 | 781 | 10 | 98.7 | 807 | 72 | 91.1 |
| `persist` | 3 | 60 | 3 | 95.0 | 18 | 2 | 88.9 |
| `gesture` | 1 | 163 | 1 | 99.4 | 256 | 50 | 80.5 |
| `legal` | 1 | 68 | 0 | 100.0 | 30 | 1 | 96.7 |

Top 25 by missed lines (all files):

| # | File | Missed lines | Lines | Line % | Missed branches | Branch % | Commits since `baa75be8` |
|---:|---|---:|---:|---:|---:|---:|---:|
| 1 | `tribixbite.cleverkeys.theme.BackdropDrawable` | 739 | 759 | 2.6 | 570 | 1.4 | 0 |
| 2 | `tribixbite.cleverkeys.Emoji` | 711 | 1194 | 40.5 | 712 | 6.3 | 0 |
| 3 | `tribixbite.cleverkeys.BackupRestorePreviewDialogs` | 507 | 637 | 20.4 | 529 | 17.3 | 1 |
| 4 | `tribixbite.cleverkeys.ui.settings.sections.MultiLanguageSection` | 411 | 461 | 10.8 | 220 | 9.1 | 7 |
| 5 | `tribixbite.cleverkeys.KeyboardReceiver` | 383 | 600 | 36.2 | 282 | 26.9 | 14 |
| 6 | `tribixbite.cleverkeys.ClipboardHistoryView` | 350 | 1650 | 78.8 | 589 | 61.6 | 19 |
| 7 | `tribixbite.cleverkeys.LayoutManagerActivity` | 340 | 885 | 61.6 | 426 | 36.0 | 0 |
| 8 | `tribixbite.cleverkeys.customization.CommandPaletteDialog` | 317 | 845 | 62.5 | 426 | 39.1 | 0 |
| 9 | `tribixbite.cleverkeys.stt.moonshine.MoonshineV2StreamingEngine` | 317 | 341 | 7.0 | 201 | 3.4 | 0 |
| 10 | `tribixbite.cleverkeys.ui.settings.sections.LearningDataSection` | 311 | 311 | 0.0 | 210 | 0.0 | 2 |
| 11 | `tribixbite.cleverkeys.ui.settings.sections.PrivacySection` | 310 | 317 | 2.2 | 137 | 0.7 | 3 |
| 12 | `tribixbite.cleverkeys.BackupRestoreManager` | 308 | 1369 | 77.5 | 227 | 58.4 | 7 |
| 13 | `tribixbite.cleverkeys.ui.settings.sections.GestureTuningSection` | 294 | 301 | 2.3 | 27 | 3.6 | 2 |
| 14 | `tribixbite.cleverkeys.Keyboard2View` | 289 | 1420 | 79.6 | 487 | 61.5 | 6 |
| 15 | `tribixbite.cleverkeys.BackupRestoreActivity` | 277 | 277 | 0.0 | 153 | 0.0 | 2 |
| 16 | `tribixbite.cleverkeys.CleverKeysService` | 268 | 867 | 69.1 | 339 | 44.4 | 39 |
| 17 | `tribixbite.cleverkeys.customization.IntentEditorDialog` | 242 | 242 | 0.0 | 230 | 0.0 | 0 |
| 18 | `tribixbite.cleverkeys.WordListFragment` | 241 | 357 | 32.5 | 98 | 36.4 | 0 |
| 19 | `tribixbite.cleverkeys.LauncherActivity` | 232 | 763 | 69.6 | 116 | 58.0 | 1 |
| 20 | `tribixbite.cleverkeys.SwipeDebugActivity` | 229 | 235 | 2.6 | 26 | 13.3 | 0 |
| 21 | `tribixbite.cleverkeys.SuggestionHandler` | 219 | 2139 | 89.8 | 677 | 73.2 | 55 |
| 22 | `tribixbite.cleverkeys.SuggestionBar` | 218 | 826 | 73.6 | 223 | 57.9 | 2 |
| 23 | `tribixbite.cleverkeys.stt.VoiceInputController` | 212 | 212 | 0.0 | 116 | 0.0 | 0 |
| 24 | `tribixbite.cleverkeys.WordPredictor` | 210 | 1886 | 88.9 | 468 | 74.6 | 45 |
| 25 | `tribixbite.cleverkeys.ui.settings.SettingsDialogs` | 206 | 206 | 0.0 | 88 | 0.0 | 0 |

Top 25 by missed lines among files changed since `baa75be8`:

| # | File | Missed lines | Lines | Line % | Missed branches | Branch % | Commits since `baa75be8` |
|---:|---|---:|---:|---:|---:|---:|---:|
| 1 | `tribixbite.cleverkeys.BackupRestorePreviewDialogs` | 507 | 637 | 20.4 | 529 | 17.3 | 1 |
| 2 | `tribixbite.cleverkeys.ui.settings.sections.MultiLanguageSection` | 411 | 461 | 10.8 | 220 | 9.1 | 7 |
| 3 | `tribixbite.cleverkeys.KeyboardReceiver` | 383 | 600 | 36.2 | 282 | 26.9 | 14 |
| 4 | `tribixbite.cleverkeys.ClipboardHistoryView` | 350 | 1650 | 78.8 | 589 | 61.6 | 19 |
| 5 | `tribixbite.cleverkeys.ui.settings.sections.LearningDataSection` | 311 | 311 | 0.0 | 210 | 0.0 | 2 |
| 6 | `tribixbite.cleverkeys.ui.settings.sections.PrivacySection` | 310 | 317 | 2.2 | 137 | 0.7 | 3 |
| 7 | `tribixbite.cleverkeys.BackupRestoreManager` | 308 | 1369 | 77.5 | 227 | 58.4 | 7 |
| 8 | `tribixbite.cleverkeys.ui.settings.sections.GestureTuningSection` | 294 | 301 | 2.3 | 27 | 3.6 | 2 |
| 9 | `tribixbite.cleverkeys.Keyboard2View` | 289 | 1420 | 79.6 | 487 | 61.5 | 6 |
| 10 | `tribixbite.cleverkeys.BackupRestoreActivity` | 277 | 277 | 0.0 | 153 | 0.0 | 2 |
| 11 | `tribixbite.cleverkeys.CleverKeysService` | 268 | 867 | 69.1 | 339 | 44.4 | 39 |
| 12 | `tribixbite.cleverkeys.LauncherActivity` | 232 | 763 | 69.6 | 116 | 58.0 | 1 |
| 13 | `tribixbite.cleverkeys.SuggestionHandler` | 219 | 2139 | 89.8 | 677 | 73.2 | 55 |
| 14 | `tribixbite.cleverkeys.SuggestionBar` | 218 | 826 | 73.6 | 223 | 57.9 | 2 |
| 15 | `tribixbite.cleverkeys.WordPredictor` | 210 | 1886 | 88.9 | 468 | 74.6 | 45 |
| 16 | `tribixbite.cleverkeys.ui.settings.sections.InputBehaviorSection` | 199 | 371 | 46.4 | 68 | 21.8 | 1 |
| 17 | `tribixbite.cleverkeys.ClipboardManager` | 196 | 1084 | 81.9 | 519 | 53.3 | 14 |
| 18 | `tribixbite.cleverkeys.ClipboardMediaManager` | 193 | 302 | 36.1 | 131 | 28.8 | 1 |
| 19 | `tribixbite.cleverkeys.KeyEventHandler` | 192 | 972 | 80.2 | 255 | 77.0 | 19 |
| 20 | `tribixbite.cleverkeys.ui.settings.io.SettingsBackupHandlers` | 186 | 232 | 19.8 | 49 | 7.5 | 3 |
| 21 | `tribixbite.cleverkeys.ClipboardDatabase` | 179 | 1303 | 86.3 | 149 | 78.1 | 9 |
| 22 | `tribixbite.cleverkeys.ui.settings.io.SettingsClipboardHandlers` | 176 | 185 | 4.9 | 34 | 5.6 | 3 |
| 23 | `tribixbite.cleverkeys.ui.settings.sections.BackupRestoreSection` | 175 | 175 | 0.0 | 80 | 0.0 | 1 |
| 24 | `tribixbite.cleverkeys.ui.settings.sections.AutoCorrectionSection` | 170 | 425 | 60.0 | 49 | 33.8 | 2 |
| 25 | `tribixbite.cleverkeys.ClipboardHistoryService` | 163 | 726 | 77.5 | 168 | 68.6 | 25 |
