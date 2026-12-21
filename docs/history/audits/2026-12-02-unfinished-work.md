# Unfinished work at the v2.0.0 tag candidate (2026-12-02 night / 12-03)

> **CLOSED 2026-12-03, archived.** Every open row of §3 is carried by `memory/todo.md` "Open now"
> (M5, M6, A3–A9, H, the numbered items, 2.1 roadmap 14–17); §4's emulator-only failures were
> traced and fixed the same day (`.claude/skills/ew-cli-testing/SKILL.md` "Keyboard tests on CI
> emulators"; `docs/audit/2026-12-03-final-pre-tag-checklist.md` §4). Paths below are as written.

Maintainer 2026-12-02: "finish any partially implemented or unfinished work" before the tag. This
is the inventory: every partially implemented feature, `TODO`-flagged item and open audit item
found, with its status and whether it blocks the tag. Written by lane D of the pre-tag coverage
push on branch `agent/finish` (from `b11dfd821`).

Sources read: `memory/todo.md` "Open now" (whole section and the 2.1 roadmap),
`docs/audit/2026-12-02-pre-tag-audit.md`, `docs/audit/2026-12-02-repo-health-audit.md` (work
queue), `scripts/code-todos.sh` (53 TODO comments, 23 tags, in `src/main`, `scripts`,
`build.gradle`), `rg` for `TODO|FIXME`, `@Ignore`, `NotImplementedError`, and
`gh run list` / `gh run view` for the last 40 workflow runs (read only).

**Blocks the tag** means: the tag workflow would fail, or a user-visible regression ships. Nothing
below is a stub or placeholder in shipped code: `rg 'NotImplementedError|TODO\(\)' src/main`
finds nothing.

## 1. Blocks the tag

| Item | Status | Evidence |
|---|---|---|
| `release.yml` gates on `runMockTests`; `DebugLoggingManagerTest."getLogFilePath returns correct path"` asserted `startsWith("/data/")` on a path built from `java.io.tmpdir` | FIXED on `agent/finish`, `6d27a602f` (test only: asserts `File(context.filesDir, "swipe_log.txt")`). Blocks until that commit is on `main` | The only failing test in six of six mock-tier CI runs, §4 |
| M1 soak sign-off, M2 string-review decision, M4 tag sequence | OPEN, maintainer | `memory/todo.md` "Release gates" |

No other item in this document blocks the tag.

## 2. Finished in this pass

| Item | What was unfinished | Now |
|---|---|---|
| ime F3 (pre-tag audit §2) | Listed open; in fact fixed with I1 in `1e051eb53` but pinned for two of five fields only | Tag, emoji and GIF fields added to `Keyboard2ViewCustomSwipeDispatchTest` (`6d5be99b1`); audit line marked DONE |
| ime F7 (pre-tag audit §2) | A modifier's DOWN/UP pair reached the app behind an open inline field | `6194b4b57`: `KeyEventHandler.appMetaState`; six cases in `ModifierKeyEventMetaStateTest`, each seen red under its mutation. Not run on a phone or against a Flutter app (§3) |
| Health audit H9 | `TestRunnerListDriftTest` saw only `*Test` names; held in `build/health-audit-held/h9-h12-h13.patch` | `6b6800c82`: the H9 hunk applied from the held patch; H12 and H13 stay held |
| Health audit H8 triage | First `instrumented-full.yml` run's 24 failures not triaged | §4 |

## 3. Open, does not block the tag

### Device or maintainer checks never run

| Item | Owner | Status |
|---|---|---|
| ime F7 on a phone: Shift/Ctrl in the clipboard search with Chrome's key log, and a Flutter app (RustDesk) with Ctrl locked across a pane open | device | NOT RUN (this pass is JVM only) |
| A3 rotation guard's end-of-guard word drop (`b33f94c16`) | device | never produced on a phone; `RotationShowGuardTest` only |
| A6 r46 caret/handle checks on Android 14+ | device | not run (Pixel locked in r49) |
| `release.yml` `setup-android` with `packages: platform-tools` (`1d6d46c1e`) | maintainer | untested until a tag runs; the same setting is green in `ci.yml` |
| H19 `release` environment: required reviewer, four signing secrets moved into it | maintainer | OPEN |
| H21 remove `RELEASE_KEYSTORE*` from the Termux profile | maintainer | OPEN |
| H22 prune 7 stale worktrees and untracked clutter | maintainer | OPEN |
| D2 456-row junk queue (`docs/eval/2026-12-01-list-audit/`); correction-origin TSV and `TODO(maintainer review)` at `scripts/build_correction_origins.py:245` | maintainer | OPEN |
| Numbered items 2, 3, 4, 6, 7, 9, 22, 24, 30, 31, 32, 34, 35, 36, 37 | device / maintainer | each has a "Left:" list in `memory/todo.md`; all are checks or reviews, none is missing code |
| Item 10 native-speaker string review, 21 locales (= M2) | maintainer | OPEN; 45 questions |
| Item 14 48 GitHub draft comments | maintainer | held until the tag |

### Agent work open

| Item | Status | Note |
|---|---|---|
| A4 coverage gaps (`f9e3473d6` source-text pin, `c79e3520f` never red, `scrollTo` on a mock) | OPEN | lane B of this push |
| H10 skipped-test count, H11 coverage tool | OPEN | lane A of this push |
| H15 tests for untested data-integrity files | OPEN | lane C of this push |
| H12 dead code + 16 unused strings; H13 dedupes (`Sha256`, bar height done in the patch; DAO, `vlog`, `preserveCapitalization`, `dpToPx` not started) | HELD | in the held patch until after the tag; H12's mock suite never ran |
| H16 test-class lists out of `build.gradle`; H18 split `SuggestionHandler` / `WordPredictor` | BLOCKED | while other sessions edit those files |
| H17 coroutines / AGP 8.13.2 / Kotlin bumps; H24 targetSdk 36 (D4), Compose BOM, onnxruntime | OPEN / after the tag | release freeze |
| H25 `SettingsActivity`'s ~150 `mutableStateOf` vars into a `SettingsUiState` | OPEN | 2.1 |
| H8 instrumented suite on GitHub emulators | DOING | workflow works; 22 emulator-only failures without a traced cause (§4), so it cannot gate anything yet |
| Item 13c code-quality audit | nothing left | can be closed in `memory/todo.md` |
| Item 21 `lintAnalyze…AndroidTest` / `UnitTest` OOM on Termux | OPEN | CI's `lintDebug` covers test sources |
| Items 25, 27 looks and layout themes | OPEN, structural | 2.1 (toolbar row, clipped chip rows) |
| 2.1 roadmap item 15: `runMockTests` in one JVM ran out of heap on this box after 2.5 h | OPEN | CI runs the same single JVM in about 20 min (3,124 tests, §4), so the release gate is not affected; local runs use shards of 30 |
| Pre-tag audit §2 (2.1): predict F3 latency, F4 learned-pair store mismatch, F6 `win10` learns `win`, F7 / data F3 origin tables for English and imported packs, data F2 loanword tags, ime F4 custom swipe brackets a locked Ctrl/Alt, ime P2 blocking `getTextBeforeCursor` probe, clipui F5 / F6 | OPEN | none is a regression from 1.x |
| 11-25 review §4 minors, about 45 | OPEN | 2.1 roadmap item 14 |

### Stale entries found (the work is done, the list still says open)

- `memory/todo.md` D7 "Open: custom short-swipe `home`/`end` still reach the app behind the
  editor": done in `c5331c15f` (`CommandRouting.keyEventValue`, pressed through `key_up`). RTL is
  still untested.
- `docs/audit/2026-12-02-pre-tag-audit.md` ime F3: done in `1e051eb53` (corrected in this pass).
- `docs/audit/2026-12-02-repo-health-audit.md` H26 "verify the next CI run is green": the Maven
  429s are gone since `c6593ad8c` (no 429 in the five runs after it); the runs are red only for
  the test in §1.

## 4. H8: recent CI failures, causes (read 2026-12-03, runs 46951957509 … 47021605161)

`Build CleverKeys APK` is green on every commit. `CI` has been red on every push since
`72435d5c2` (2026-12-02 19:26 UTC), for four different reasons in sequence:

| Runs (head) | Failing step | Cause | State |
|---|---|---|---|
| 46951957509 (`72435d5c2`), 46954300397 (`1d6d46c1e`) | Build with Gradle | Maven Central HTTP 429 on `coil-2.6.0.aar` / `coil-base` (no dependency cache) | fixed by `c6593ad8c` (`setup-gradle` cache); not seen since |
| 46952677685 (`5c7ebdc41`), 46953099081 (`5c366f2fd`) | Setup Android SDK | `setup-android` v3 default package `tools` no longer exists (`sdkmanager tools` → "Failed to find package") | fixed by `1d6d46c1e` (`packages: platform-tools`) |
| 46955048915, 46955237350, 47017155274, 47018676384, 47021605161 (`2daedef18` … `b11dfd821`) | Run MockK tests | 1 of 3,124 (3,114 at the last head): `DebugLoggingManagerTest.getLogFilePath returns correct path`, "expected to start with: /data/ but was: /tmp/dlm-test/swipe_log.txt". Pure tier green (4,501–4,509) | fixed on `agent/finish`, `6d27a602f` (§1) |
| 47005759022 Nightly (`c6593ad8c`) | Run pure JVM and MockK tests | the same one test; the nightly did not publish | same fix |

Not failures, but they show as red annotations on every run: `##[error]Exception in thread
"DefaultDispatcher-worker-N" java.lang.StackOverflowError: simulated`. These are stderr lines of
tests that throw on purpose (`ImportTrackerTest.anErrorEscapingTheWorkStillReleasesTheButtons` and
its siblings); the tests pass. Left as is (changing how those tests throw is not release work).

`Instrumented (full suite)` run 46955062476 (`2daedef18`, API 34 `google_apis` x86_64, 4 shards):

| Shard | Result | Failures |
|---|---|---|
| 0 | 454 run, 11 failed | see below |
| 1 | did not start | `sdkmanager` "Premature EOF" downloading the system image; the emulator never booted (network) |
| 2 | 407 run, 1 failed | `DialogTruthComposeTest.colorPicker_apply_doesNotImplicitlyDismiss` |
| 3 | 439 run, 12 failed | see below |

Causes, 24 failures:

- **Product, already handled (2):** `SmartAutoSpaceTest.oneLetterContinuousRouteUsesSharedCommitAndRespectsIPreference`
  (`expected:<i> but was:<null>`: the one-key swipe filter, reverted in `4190f7cb9`) and
  `ContractionManagerTest.loadTypingMappingsActuallyAppliesTheDemotion…` (stale test, corrected in
  `4190f7cb9`). The same two that the phone run T1 found; the run predates that commit.
- **Keyboard never shown or never connected on the emulator (16):** "timed out waiting for the
  keyboard (shown=null view=false …)", "IME did not reach shown=true", "timed out waiting for the
  keyboard (shown=false … text='<no connection>')" or "CleverKeys is connected to the foreign
  editor" in `ModifierStateAcrossResetsInstrumentedTest` (8 across shards 0 and 3),
  `EditedClipPasteInstrumentedTest` (2), `LayoutThemeSuggestionBarInstrumentedTest` (2),
  `LearningThroughTheServiceInstrumentedTest` (2, rotation cases),
  `LayoutXmlThemeKeyboardInstrumentedTest`, `ProcessTextResultInstrumentedTest`. These classes pass
  on Saga .144 (T1: the keyboard-show timeouts passed alone). Cause on the emulator not traced:
  whether the IME is enabled and selected late in a fresh shard, or the show times out under
  software rendering, is not known.
- **Emulator-only, cause not traced (6):** `DialogTruthComposeTest` ×2 (colour picker Apply /
  Cancel callbacks), `DictionaryDataSourceTest.customSourceUpdateModifiesWord` (`IOException: The
  stored custom words (custom_words_en) are unreadable; not overwriting them`: plausibly a value
  another class in the same shard left in the preferences, since the shards do not clear package
  data between classes; not checked), `DictionaryManagerTest.testSetLanguageScopesUserWords` ("Word
  should be present in its own language", possibly the same leftover),
  `LookSuggestionBarInstrumentedTest.longWordsShrinkAndKeepTheirEndings` ("a long word is drawn
  smaller: [16.0, 16.0, 16.0]") and
  `WebViewLearnWindowInstrumentedTest.switchingTextareasFormsNoCrossPair` ("timed out waiting for
  red → fix learned", keyboard shown). None of these classes is among T1's two real failures on
  Saga .144 at `3987b4e1b`.

H8 stays DOING: the workflow, sharding and orchestrator output parsing work; before it can gate
or replace the phone run, the 22 emulator-only failures need one traced cause each, and the
system-image download needs a retry.

## 5. Code TODOs (53, `scripts/code-todos.sh`)

All 53 are deliberate deferrals with a reason in the comment; none marks a half-written feature
on a path a user reaches. By area, with the ones worth knowing at the tag:

| Area | Count | Notable |
|---|---|---|
| Prediction / autocorrect (`WordPredictor` 7, `SuggestionHandler` 5, `LanguageDetector` 2, `autocorrect/` 2, `PredictionCoordinator`, `ContextModel`, `Config`) | 19 | Auto-Detect detection lag files pairs in the old language (2.1 item 4); forward Delete learning (audit A6); two `TODO(2.1)` rules in `LanguageDetector` are unused by production; Persian half-space completions for a joined prefix (item 2); Bangla `ক্ক` conjunct (item 19) |
| IME service and keys (`Keyboard2View` 3, `CleverKeysService` 3, `KeyEventHandler`, `Pointers`, `KeyModifier`, `EditorTextNavigation`) | 10 | hardware-keyboard typing learns nothing; swipe undo across a restart; `KeyModifier.kt:478` dead since curved gestures were removed (H12 scope) |
| Swipe (`GeometricEngineAdapter` 2, `SwipeContractionPolicy`, `ContinuousSwipe`) | 4 | geometric engine drops a disabled paired key with its contraction (CTC fixed, 2.1 item 6) |
| Clipboard and backup (`SettingsClipboardHandlers` 2, `ClipboardHistoryView`, `ClipboardEditCaret`, `BackupRestoreManager`) | 5 | Share on a private entry skips the confirmation (#156, clipui F5); clipboard export built in memory (2.1 item 7); two English parser detail messages (`TODO(i18n)`) |
| Language packs and layouts (`SettingsLanguagePackHandlers`, `PrimaryPackStamp`, `LayoutLanguageBinding`) | 3 | removing the primary's pack leaves it selected with no dictionary (2.1 item 3) |
| Settings, themes, extra keys (`SettingsSearchMatch` 2, `KeyboardLook`, `ExtraKeysPreference`, `ActionType`) | 5 | two more `TODO(i18n)` (combining-mark names, action descriptions) |
| Build and scripts (`build.gradle` 3, four scripts) | 7 | `TODO(targetSdk 35)` `values-in` → `values-id` (item 12); delete the fdroiddata compatibility files after the recipe changes; `TODO(maintainer review)` in `build_correction_origins.py` |

`@Ignore`: one, in `ComposeKeySequenceInstrumentedTest` (instrumented). `assumeTrue` skips: 32
unit-test files use them (H10, lane A, makes them visible).

## 6. What this pass did not do

- No phone, emulator or Flutter-app run of the F7 change; no full pure or mock suite (the lead runs
  those at merge). Run on `agent/finish`: 40 mock classes that touch `KeyEventHandler` plus
  `DebugLoggingManagerTest` (696 tests) and 9 pure classes (220 tests), green.
- No CHANGELOG line for F7 (the I1 fix it completes has none either); the release-record row is
  under "Additions 2026-12-02 (4)".
- `memory/todo.md` was not edited (the lead owns it during the push); the stale lines are listed
  in §3 for the merge.
- The 22 emulator-only instrumented failures were read from the logs, not reproduced.
