# Repo health audit (2026-12-02)

Read-only forensic audit of `main` at `3987b4e1b` (2026-12-02), done by the lead session and four
parallel Fable reviewers (test coverage and process; god files, duplication and dead code;
dependencies and an emulator.wtf replacement; todo tracking and agent memory). Each finding
below was produced by a mechanical scan; two (mock tests missing from `ci.yml`, `PerformanceProfiler`
unreferenced) were re-checked by the lead. Counts are a snapshot: re-derive before quoting.

**Resume point.** The "Work queue" table at the end is this audit's task list, in execution
order, with status. `memory/todo.md` "Open now" carries one line pointing here (item **H**). A
session that resumes after compaction continues from the first row whose status is not DONE.
Another agent may be doing coding work in the same checkout: commit from a private index (repo
`CLAUDE.md` "Shared git INDEX"), and avoid the god-file splits while its commits touch those files.

## Grades

| Area | Grade | Basis |
|---|---|---|
| Test volume | A− | 165k unit + 43k instrumented test lines vs 168k production; 0 `@Ignore`; empty lint baseline |
| Where tests run | C | mock tier only at tag time; full instrumented suite has no automated gate; no coverage tool |
| Structure | C+ | 11 production files over 2,000 lines; `build.gradle` 2,389 lines |
| Duplication / dead code | B− | ~10 copy-paste clusters; 7 dead top-level declarations; 75 dead members; 16 unused strings |
| Dependencies | C | Kotlin 2.0.0, AGP 8.8.2, targetSdk 34, Compose BOM 2024.06, abandoned reorderable |
| Release / security | B | actions SHA-pinned, reproducible F-Droid builds; signing-key exposure (below) |
| Todo tracking / agent memory | D+ | ~34k tokens auto-loaded (+13k mandated reads), stale counts, competing task lists |
| **Overall** | **B−** | |

## 1. Signing and distribution (from the same session's signing review)

- The release keystore is decoded to disk in `release.yml:270`, before the Gradle build at
  `:279`, so any build-time code (plugin, dependency, build script) can read the file. Passwords
  are passed as `--ks-pass pass:…` on the `apksigner` command line (`:343`).
- `release.yml` has no `environment:`, so any workflow pushed to any branch by anyone with push
  access can read the signing secrets.
- The Termux shell on the dev box exports the real `RELEASE_KEYSTORE*` variables (global
  `CLAUDE.md`, Mill section), so any Termux process can read key and passwords together.
- F-Droid publishes the GitHub-signed APK (reproducible build, `AllowedAPKSigningKeys:
  3c70de88…`), so a leaked key signs updates every install accepts, from any channel.
- The signer fingerprint is not published in the README or on the site; Obtainium users have
  no reference for a first-install check.
- `minSdk` 24: v3 key rotation helps only Android 9+ devices.

## 2. Test coverage gaps

- `runMockTests` (264 classes) is absent from `ci.yml` (`:39` runs `runPureTests` only); its
  first run is `release.yml:95`, after the tag. The stated reason ("hangs on CI runners") does
  not hold: release.yml runs it on the same `ubuntu-latest`.
- The instrumented suite has no automated full run: `emulator-ci.sh:133` runs 6 of 141 classes;
  `ui-testing.yml` triggers on PR, cron and dispatch, not on push to main. emulator.wtf is out of
  credits (HTTP 402).
- No coverage measurement (no JaCoCo/Kover); also no detekt/ktlint.
- Six `@Test` classes are wired into no runner, and `TestRunnerListDriftTest.kt:73` cannot see
  them because it matches only `class \w+Test`: `CompletionScoringBenchmark`,
  `gesture/CtcRawTraceReplayExport`, `autocorrect/ChannelRankingEval`,
  `autocorrect/DroppedDoubleAutocorrectEval`, `autocorrect/DroppedDoubleMarginEval`,
  `autocorrect/SecondaryBypassEval`.
- The largest classes are covered around their edges: no unit test constructs `SuggestionHandler`,
  `Config`, `Keyboard2View`, `CleverKeysService` or `ClipboardHistoryView`, and 3–18 of each
  one's referencing test files are source-text scans.
- No dedicated test file: `ClipboardDatabase` (2 instrumented only), `ClipboardManager`,
  `ClipboardHistoryService`, `CtcEngineAdapter`, `PredictionContextTracker`, `ContractionManager`.
- Thin, with data-integrity logic: `BackupRestorePreviewDialogs` (3 unit / 0 instr),
  `VoiceInputController` (1/0), `GifDatabase` (2/1), `DictionaryDataSource` (2/2).
- No test reference at all (30 files, 4,234 lines), notably `autofill/InlineAutofillUtils.kt`,
  `ui/settings/io/SettingsPrivacyDataHandlers.kt` (data deletion), `VoiceImeSwitcher.kt`,
  `InlineFieldKeyPolicy.kt`, `customization/IntentEditorDialog.kt`, `gif/GifGridView.kt`.
- 137 `assumeTrue`/`Assume` calls in 48 files turn missing packs/corpora into green skips; no
  skip count is reported.

## 3. Process oversights

- Direct pushes to main; red CI is seen after the fact. No pre-push hook (only LFS hooks).
- 201 of 724 unit test files read `src/main/…` paths; 55 are `*Drift*`. They pin text shape, not
  behaviour, and inflate apparent coverage of the big classes.
- `ci.yml:42-50` uploads `build/reports/tests/`, which the JUnitCore `JavaExec` tasks never write.
- `ci.yml:226-228` APK-size check only warns.
- `nightly.yml:43` builds `assembleDebug` only, no tests.
- No flaky-test quarantine or retry mechanism.

## 4. emulator.wtf replacement

- **Primary:** GitHub Actions + `reactivecircus/android-emulator-runner` (free on public repos,
  4 vCPU / 16 GB runners). Reuse the `ime enable`/`ime set` steps in `emulator-ci.sh`; shard the
  full suite 4–6 ways per API (`numShards`/`shardIndex`); add `androidx.test:orchestrator`
  (ew-cli supplied it). Nightly + dispatch; keep the 6-class gate blocking.
- **Fallback:** emulator.wtf pay-as-you-go at $2 per emulator-hour, ~$6 for a 34–37 sign-off run.
- **Supplement:** LAN phones for arm64 ONNX and real rotation. Never as self-hosted runners on a
  public repo (fork PRs would run on them).
- Rejected: Gradle Managed Devices/ATD (no pre-test `ime set`), Firebase Test Lab Spark
  (60 min/day ≈ one API level), AWS Device Farm and BrowserStack/Sauce (cost or limited shell).

## 5. Dependencies (current → latest stable, 2026-12-02)

| Pri | Item | Current | Latest | Note |
|---|---|---|---|---|
| 1 | coroutines-test vs core | 1.7.3 vs 1.8.1 | 1.11.0 | real mismatch, align |
| 2 | AGP + Gradle | 8.8.2 + 8.10.2 | 8.13.2 + 8.13/8.14 | add configuration cache; re-prove F-Droid reproducibility; aapt2 override known to work with 8.13.1 |
| 3 | Kotlin + compose plugin | 2.0.0 | 2.3.21 / 2.4.21 (2.5.0 brand new) | K2 build speed, strong skipping |
| 4 | compileSdk/targetSdk | 34 | 36 | Play requirement since 2026-08-31; `build.gradle:201` Indonesian TODO; edge-to-edge; decision D4 = right after the 2.0 tag |
| 5 | Compose BOM + reorderable | 2024.06.00 + burnoutcrew 0.9.6 (abandoned 2022) | 2026.11.01 + `sh.calvin.reorderable` 3.1.0 | together |
| 6 | onnxruntime | 1.21.1 | 1.32.0 | own measured change: parity fixtures + latency A/B (`build.gradle:76-97` pin) |
| 7 | lifecycle/activity/core/appcompat/material | 2.6.2/1.9.0/1.13.1/1.6.1/1.11.0 | 2.11.1/1.13.0/1.19.1/1.8.0/1.14.0 | after targetSdk |
| 8 | robolectric/mockk/mockito/truth/uiautomator | 4.11.1/1.13.8/5.5.0/1.1.5/2.2.0 | 4.18.1/1.14.13/5.25.0/1.4.5/2.4.1 | mockk static mocks underpin the mock tier |
| 9 | gson/coil/org.json | 2.10.1/2.6.0/20231013 | 2.15.0/2.7.0/20260814 | maintenance |
| 10 | GitHub Actions | checkout/setup-java/setup-gradle/upload-artifact/cache v4 | v7/v6/v6/v7/v6 | Node runtime deprecations; keep SHA pins |
| later | AGP 9 / Gradle 9, R8 full mode | | | after 2.0 |

## 6. God files and splits

| File | Lines | Comment % | Proposed split |
|---|---|---|---|
| `SuggestionHandler.kt` | 5812 | 44 | `SuggestionTextPolicy`, `PasswordModeController`, `SwipeResultCommitter`, `EditorLearnLedger`, `DictionaryOfferController`, `TapTypingHandler` (`onSuggestionSelected` ~700 lines) |
| `WordPredictor.kt` | 5295 | 41 | `PrimaryLexiconLoader`, `SecondaryLexicon`, `LearningCommitLedger`, `NextWordLanguageDetector`, `CompletionScorer`, `AutocorrectEngine` |
| `clipboard/ClipboardHistoryView.kt` | 3432 | 28 | selection controller, filter state, inline editor, row swipe/reorder touch, row binder |
| `Keyboard2View.kt` | 3187 | 29 | renderer, continuous-swipe session, short-swipe dispatcher, a11y delegate; move `TextActionPolicy`, `NavBarAppearance`, `FrameRateVote` out |
| `Pointers.kt` | 2960 | 32 | `WordSwipeFinisher` (`endWordSwipe` ~500 lines), `ShortSwipeResolver`, `RepeatTimers`, `SubkeyPopoverController`, `ModifierLatchState`, `Modifiers.kt` |
| `BackupRestoreManager.kt` | 2893 | 30 | crypto, storage I/O, settings, dictionary, clipboard, full-backup orchestrator, media staging |
| `Config.kt` | 2713 | 38 | `Defaults.kt`, `SettingsRanges.kt`, `PrefMigrations.kt`, `SafePrefs.kt`; split `refresh` (~365 lines) per domain |
| `clipboard/ClipboardDatabase.kt` | 2485 | 22 | edit policy, migrations, one `PositionedTableDao(table)` for pinned+todo, JSON codec |

Interfaces: `KeyEventHandler.IReceiver` ~80 methods; `Pointers.IPointerEventHandler` ~22.
`build.gradle`: 64% is the two hand-kept test-class lists (419 pure, 264 mock) → text files or
annotation scanning; generators, versioning, reproducibility and Termux workarounds → separate
`gradle/*.gradle` scripts.

## 7. Repeated code (ranked)

1. Pinned/to-do twin functions in `ClipboardDatabase.kt` (867/1271, 904/1309, 945/1351,
   1751/1766, 1781/1796, 2158/2242): differ only by table.
2. `if (BuildConfig.ENABLE_VERBOSE_LOGGING)` ×255 in 30 files; three private `vlog` copies
   (`SuggestionHandler.kt:948`, `Pointers.kt:120`, `Autocapitalisation.kt:27`).
3. `preserveCapitalization` twice (`WordPredictor.kt:5213`, `autocorrect/SpaceCommitPreview.kt:124`).
4. Suggestion-bar 40 dp height ×4 (`PredictionViewSetup.kt:131/174/295`, `wiring/KeyboardComponentGraph.kt:486`).
5. `dpToPx` ×3 private + 28 raw `displayMetrics.density` uses.
6. SHA-256 helpers ×6 (`langpack/PackFiles.kt:37` and `clipboard/ClipboardMediaManager.kt:490` identical).
7. ZIP import loops ×5 with separate bounding logic.
8. NFD accent stripping outside `AccentNormalizer.kt` ×5; three word-char predicates.
9. 76 `Toast.makeText` in 28 files; 18 `AlertDialog.Builder` in 12.
10. 60 `DirectBootAwarePreferences.get_shared_preferences` + 23 raw `getSharedPreferences`; 445 `catch (e: Exception)`.

## 8. Unused code

- Dead top-level: `PerformanceProfiler.kt` (whole file), `customization/CommandPaletteDialog.kt:1051`
  `QuickCommandPicker`, `theme/KeyboardShapes.kt:46` `KeyShapes` + `:109` `getKeyShape`,
  `theme/KeyboardTypography.kt:167` `KeyboardTextStyles`, `theme/MaterialThemeManager.kt:382`
  `ThemeSelection`, `theme/PredefinedThemes.kt:795` `getThemesByCategory`,
  `ui/settings/SettingsControls.kt:158` `SettingsSection`.
- Test-only: `backup/SettingsExporter.kt`, `swipe/ctc/CtcSwipeDecoder.kt`.
- 75 dead members (whole-token scan, lower bound), e.g. `SuggestionHandler.kt:544,1160`,
  `SuggestionBar.kt:1097,1381,1531,1540,1549`, `BigramModel.kt:653,768,837,887`,
  `clipboard/ClipboardHistoryService.kt:1795–1807`, `gif/GifAssetManager.kt:48–109,268,276`,
  `theme/MaterialThemeManager.kt:134–218`. Re-scan before deleting each.
- 16 unused strings: `clipboard_remove_confirm`, `clipboard_remove_confirmed`,
  `subkey_edit_current`, `command_palette_custom_text_desc`, `command_palette_send_intent_desc`,
  `command_palette_timestamp_desc`, and `autocorrect_{settings_title, activity_enable_desc,
  about_title, about_body, params_title, activity_min_length_desc, activity_match_threshold_desc,
  activity_min_freq_title, activity_min_freq_desc, reset}`.
- Repo clutter: untracked `build.gradle.part1/.part2`, ~300 `build-*.log`, 7 stale worktrees.

## 9. Todo tracking and agent memory

- Auto-loaded context ≈ 34k tokens (global `CLAUDE.md` 87 KB ≈ 22k, repo `CLAUDE.md` 40 KB ≈ 10k,
  `MEMORY.md` ≈ 2k), plus ≈ 13k of mandated reads (`memory/todo.md`, `memory/HANDOFF.md`). About
  60% of repo `CLAUDE.md` is dated incident history; the 2026-11-14 move into skills stopped halfway.
- Stale always-loaded claims: 410 `.kt` / 138 flat (actual 529 / 159); test totals given three
  ways; command count 245 vs README 246; ew-cli "first choice" with no mention of HTTP 402;
  `ClipboardDatabase.kt:1828` (now 2330); "CURRENT STATUS (2026-08-18)".
- `memory/todo.md` "Open now" contradicts itself (A1/A2 "not run" vs r45/r46 PASS above them),
  carries ~60 lines of narrative against its own one-to-three-line rule, and says "Updated
  2026-12-01" over 12-02 entries.
- Competing task lists: `docs/memory/todo.md` (2025-12), `memory/language-support-todo.md`,
  `memory/issue-action-plan.md`, `memory/issue-triage-2026-01-22.md`, `memory/bug-reports-triage.md`,
  `docs/settings-fix-roadmap.md`, `docs/todo/`; 665 unchecked boxes across `docs/`. Second and third
  instruction files: `memory/claude.md`, `memory/REPO_INSTRUCTIONS.md`.
- Code TODOs untracked: 46 real `TODO` comments, one referenced from `todo.md`.
- Churn: 171 of 564 commits in 30 days touch `memory/todo.md`; one round is written up in five places.
- Three contradicting commit protocols (repo `CLAUDE.md` private index; auto-memory
  `multi-agent-shared-tree-protocol` shared-index staging; global `git commit -- <paths>`).
- `./gradlew` examples (`CLAUDE.md` DEBUGGING, auto-memory `test-suite-and-ew-cli`) contradict
  "all Gradle through gradle-guard".

## Work queue

Owners: **agent** = this box; **maintainer** = decision or hands; **device** = test phone.
Status: OPEN / DOING / DONE (commit) / BLOCKED (reason).

| ID | Owner | Task | Status |
|---|---|---|---|
| H1 | agent | `memory/todo.md`: close A1/A2/A5 per r45/r46 evidence, move the "Open now" narrative to `docs/history/`, add the H pointer | DONE `4a5bde7c7` |
| H2 | agent | Repo `CLAUDE.md`: move dated lessons into skills (new `device-testing.md`, `android-platform-lessons.md`), drop stale counts/status, fix `./gradlew` examples, emulator.wtf 402 | DONE `fb96987f5` |
| H3 | agent | Auto-memory: fix stale facts (counts, ew-cli, line refs, gradlew), drop duplicates of `CLAUDE.md`, reconcile the commit protocol | DONE (auto-memory lives outside git; backup in the session scratchpad) |
| H4 | agent | Competing task lists and instruction files → `docs/history/` with a CLOSED banner; fold `memory/REPO_INSTRUCTIONS.md` and `memory/claude.md`; fix `docs/TABLE_OF_CONTENTS.md` | DONE (this commit; `REPO_INSTRUCTIONS.md` was stale: two key files gone, settings search now generated, so archived, not folded) |
| H5 | agent | Global `~/.claude/CLAUDE.md`: move domain sections (Railway, Bazel/Mill, Shizuku, CFC, mypy, battery, sale-day…) into `~/.claude/skills/` with a trigger table | DONE (outside git: 87.5 KB → 23.4 KB; lessons in `~/.claude/lessons/*.md`, line-for-line check: nothing lost) |
| H6 | agent | `ci.yml`: run `runMockTests`; upload runner output; APK size check fails | DONE (this commit; first CI run on push verifies the mock tier there) |
| H7 | agent | `nightly.yml`: run the pure+mock suites | DONE (this commit) |
| H8 | agent | Full instrumented suite on `android-emulator-runner`, sharded, nightly + dispatch, with orchestrator | DOING: `instrumented-full.yml` + `emulator-ci.sh full` committed; the first dispatched run (API 34, 46955062476) is triaged in `2026-12-02-unfinished-work.md` §4: 2 product failures already handled (`4190f7cb9`), 22 emulator-only without a traced cause, shard 1 lost to a system-image download |
| H9 | agent | `TestRunnerListDriftTest`: match any class with `@Test`, explicit opt-in eval allowlist | DONE on `agent/finish` (2026-12-03, pre-tag coverage push): the H9 hunk of the held patch, test-only; H12/H13 stay in the patch |
| H10 | agent | Skipped-test count reported and capped | OPEN |
| H11 | agent | JaCoCo agent on `runPureTests`/`runMockTests`, report only | OPEN |
| H12 | agent | Delete dead code (top-level list, then re-verified members) and the 16 unused strings | HELD for the release: in the held patch (compiled; full pure suite green except one docs whitespace failure, fixed `2e969f43e`; mock suite not run) |
| H13 | agent | Dedupe: pinned/to-do DAO, shared `vlog`, `preserveCapitalization`, bar height, `dpToPx`, SHA-256 | HELD for the release: `Sha256` + bar height in the held patch; the rest not started |
| H14 | agent | Code TODOs visible from the task list | DONE (this commit), changed from the plan: tagging all 53 with a `todo.md` id would add 53 entries to a list meant for open one-liners, so `scripts/code-todos.sh` lists them by tag and `todo.md` points at it. No drift test: nothing to keep in step |
| H15 | agent | Tests for the untested data-integrity files (§2) | OPEN |
| H16 | agent | Move test-class lists out of `build.gradle` | BLOCKED while another session edits build.gradle (8 commits on 2026-12-02); do it in an agent worktree when it is idle |
| H17 | agent | coroutines align; AGP 8.13.2 + Gradle 8.13 + configuration cache; Kotlin 2.3/2.4; test libs | OPEN |
| H18 | agent | Split `SuggestionHandler` then `WordPredictor` (only while no other session is editing them) | BLOCKED while another session edits SuggestionHandler/WordPredictor (2026-12-02) |
| H19 | agent + maintainer | Release workflow hardening: `environment: release`, keystore decoded in the sign step into `RUNNER_TEMP` and deleted on exit, `--ks-pass env:` | DONE in the workflow (this commit; `env:` signing tested locally). Maintainer: add a required reviewer to the `release` environment and move the four signing secrets into it (repo Settings → Environments) |
| H20 | agent | Publish the signer fingerprint + AppVerifier note in README and site | DONE (this commit; site build 83 pages OK; also corrected the site's "no permissions" claim: RECORD_AUDIO is declared for voice input) |
| H21 | maintainer | Remove `RELEASE_KEYSTORE*` from the Termux shell profile; consider offline signing | OPEN |
| H22 | maintainer | Approve pruning the 7 stale worktrees and the untracked clutter | OPEN |
| H23 | agent | One worktree per session (`scripts/agent-worktree.sh`), replacing the shared-index protocol | DONE (this commit; self-tested add → clean status → remove; the private-index rules stay for the shared checkout) |
| H24 | agent, after 2.0 tag | targetSdk 36 (D4), Compose BOM + reorderable, AndroidX bumps, onnxruntime 1.32 A/B | BLOCKED (D4: after the tag) |
| H25 | agent | Settings: move the ~150 `mutableStateOf` vars out of `SettingsActivity` into a `SettingsUiState` (open steps 1–5 of the archived `docs/history/task-lists/2026-08-settings-fix-roadmap.md`) | OPEN |
| H26 | agent | `ci.yml` Maven Central 429s: cache via `setup-gradle` | DONE `c6593ad8c` (verify the next CI run is green) |

## Found while fixing (2026-12-02)

- `setup-android` v3's default packages include `tools`, which now fails on ubuntu-latest
  (observed in ci run 46952677685, a step H6 had just ADDED to ci.yml; ci and nightly did not use
  setup-android before H6). `release.yml` has used it since before v1.5.0 but has not run since
  its last (green) tag run on 2026-07-15, so its failure is inferred, never observed. `1d6d46c1e`
  sets `packages: platform-tools` in all three; the release.yml copy is untested until a tag.
- **Pre-tag blocker (2026-12-03):** `release.yml` has gated the tag on `runMockTests` since
  `21616bbb1` (2026-07-17), after the last tag, so that gate has never run on a tag. The first CI
  run of the mock tier (H6, run 46955237350) fails 1 of 3,124:
  `DebugLoggingManagerTest.getLogFilePath returns correct path` asserts `startsWith("/data/")`
  on a path built from `java.io.tmpdir` (`/data/.../usr/tmp` on Termux, `/tmp` on a runner). The
  release job would fail at that step. Since H6/H7, every ci run and the 2026-12-03 nightly are
  red for the same test (nightly no longer publishes). FIXED on `agent/finish` (2026-12-03,
  test-only: the path must equal `File(context.filesDir, "swipe_log.txt")` on any host); all
  recent CI failures and their causes: `2026-12-02-unfinished-work.md` §4.
- The site said "no permissions beyond the IME contract" while voice input declares
  RECORD_AUDIO; corrected with H20.
- `wiring/`, `gesture/` (tests) and others are directory-only groupings like `activities/`: a
  file there can declare the root package (an import of `tribixbite.cleverkeys.wiring.X` fails;
  the drift test's allowlist needed the root FQCN for `CtcRawTraceReplayExport`).

## Release freeze (maintainer, 2026-12-02)

Nothing that can affect the imminent v2.0.0 release: no build-target, dependency, app-code or
CI/CD changes until the tag is out. The CI changes already pushed (H6, H7, H8, H19, H26 and the
setup-android fix) were reviewed with the maintainer and stay. Code work is held as a patch:
`build/health-audit-held/h9-h12-h13.patch` (git-ignored; re-applies cleanly on `2e969f43e`;
`Sha256.kt` and `Sha256Test.kt` are new files inside it). After the tag: `git apply` it in an
agent worktree, run the full pure + mock suites, commit H9, H12, H13 separately.
Allowed meanwhile: docs and agent-memory work only.

## Resume state (2026-12-02 evening; update or delete when stale)

- Helper: session scratchpad `pcommit.sh "<msg>" <paths>` commits only those paths from a
  private index on the current HEAD (re-create it from CLAUDE.md "Shared git INDEX" if the
  scratchpad is gone).
- Shared tree restored to HEAD on 2026-12-02 (release freeze); the H9/H12/H13 work is only in
  the held patch above.
- CI on `c6593ad8c`: build and pure tier green (4,509), mock tier red on the one test above.
- `instrumented-full.yml` API 34 trial (run 46955062476): the orchestrator path works; shards
  0/2/3 ran 454 + 407 + 439 tests with 11 + 1 + 12 failures (e.g. `WebViewLearnWindow*`,
  `ProcessTextResult*`, `DialogTruthComposeTest`), not yet triaged as product bug vs emulator
  difference; shard 1 failed downloading the system image (network). H8 stays DOING.
- Incident: the freeze restore ran `git restore --source=HEAD` on every file in `git diff`,
  not only this session's, and discarded session 570ce074's uncommitted `ime F7` line in
  `docs/audit/2026-12-02-pre-tag-audit.md` (written 39 s earlier). Restored verbatim from that
  session's record in `5a04bd940`. That session wrote nothing else uncommitted in the window.
