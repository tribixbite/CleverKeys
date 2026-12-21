# v2.0.0 final pre-tag checklist (2026-12-03)

Maintainer, 2026-12-02: "keep docs updated and final checklist before i approve tagging release".
One page: what was verified at the candidate, what only the maintainer can do, the tag steps, and
what is knowingly left for after the tag. Candidate: the release candidate **v2.0.0-rc.1 = `00d738c41`**
(published 2026-12-05 as a GitHub pre-release by release run 47578415267; versionCode 200002; `main`
frozen at it for blocker fixes only). Nothing is tagged v2.0.0 or bumped.

> Head note 2026-12-06: §1 rows dated before RC1 describe the earlier candidate `7bfb43308`
> (2026-12-03 evening: the instrumented-test audit, its five app fixes and the CI emulator fixes on
> top of `643db878b`); the first two rows and §5 carry the RC1 totals.

## 1. Verified at the candidate

| Check | Result | Evidence |
|---|---|---|
| Pure JVM suite (CI) | OK (4,556 tests): 4,538 ran, 18 skipped by assumption | CI run 47582569650 (`d4b3e089e`, docs-only after RC1); the release run's own gate: OK 4,556, 17 skipped |
| Mock JVM suite | OK (3,309 tests), 3 skipped (opt-in) | release run 47578415267 (`00d738c41`) |
| Instrumented, CI emulator API 34 at RC1 | OK, 1,723 tests over 4 shards (400 + 426 + 450 + 447) | run 47575583288 (`00d738c41`) |
| Instrumented, Pixel 8 Pro (API 37) | OK (1,718 tests) in 84 min | 2026-12-05 at `bcbec9ff7` (todo A12) |
| ONNX swipe replay tests | run on CI since `643db878b` (were all skipped: 57 → 18 pure skips); also OK here, 53 run | same run; local `runPureTests` 2026-12-03 |
| Release mock gate (`DebugLoggingManagerTest` on Linux) | fixed `6d27a602f`, green on CI 3 times | the blocker of the pre-tag audit |
| Instrumented suite, Saga .144 (T2) | OK (1,733 run): 1,731 pass, 0 fail, 2 expected skips (§6) | `build/dec03-t2-saga144/` |
| Instrumented suite, CI emulators API 34–36 (GitHub) | API 36 OK 1,682; API 34 OK after one orchestrator-lost result was rerun green; API 35 green but for `WebViewLearnWindowInstrumentedTest` (WebView 124 hides the textareas' ids; fixed `7bfb43308`, green on 34/35/36 in run 47240638226). Was 38 failures, none an app bug (§4) | CI runs 47227810960 (`05f984269`), 47233425975, 47240638226 |
| Instrumented suite, emulator.wtf Pixel 7 API 34 | OK 1,652 run, 0 failed, 4 skipped (voice pack 2, Issue181 needs a GMS-free image, Chrome diagnostic opt-in); one shard hit emulator.wtf's own `PROC_FAILED_TO_ATTACH` and its 531 tests were rerun green | runs `afde29ff`, `09869de1` (`05f984269` APKs) |
| Instrumented-suite audit 2026-12-03 | 152 files, 1,734 tests read for tests that cannot fail, stale against 2.0, CI fragility; fixed by lanes K/W0/W1: ~280 weak tests made real or deleted, strengthened tests seen red under mutation (one batched mutation run per lane) | `docs/audit/2026-12-03-instrumented-test-audit-part0.md`, `-part1.md` |
| App bugs found by the audit, fixed with failing-first tests | default-IME prefix match (`397777825`); media long-press copied the file name (`09712a433`); process-text "copied" notice cleared at once (`c95a79424`); private marker failed open (`aa9722d6d`); English `i` never matched in LanguageDetector (`05f984269`) | CHANGELOG 2.0.0 Fixed; `docs/RELEASE_RECORD.md` additions 2026-12-03 |
| ime F7 fix on a phone (Saga .130, Android 14) | PASS: clipboard and emoji search send the app no modifier events; Ctrl locked across a pane opening/closing never sticks, in Chrome and in RustDesk (Flutter) | `build/dec03-r50-saga130/` |
| r49 device round (three phones) | PASS | `docs/history/todo-status-2026-12-01-to-12-02.md` |
| Release APK, user's copy | built at `7bfb43308` (all of today's app fixes), installed on the dev phone 2026-12-03 20:17 (arm64 sha256 `5a83d807…5ca3`); default IME unchanged | session scratch |

Coverage push 2026-12-02/03 (four lanes, all merged): lane A JaCoCo baseline 49.8 % lines /
48.2 % branches of `src/main` on the JVM tiers (`docs/eval/2026-12-02-coverage-baseline.md`) and
a skip report on every run (audit H10); lane B behavioural pins for 18 of 21 pre-tag fixes, each
seen red on a revert (`docs/eval/2026-12-02-fix-test-map.md`); lane C 32 data-integrity tests
over the shipped dictionaries, origin tables, packs, emoji table, contraction binary and backup
defaults (H15); lane D the release-gate test, H9, ime F7, H8 CI triage
(`docs/history/audits/2026-12-02-unfinished-work.md`). Every new test was seen red under a mutation.

## 2. Maintainer only (the tag waits on these)

- [ ] **M1 soak** on a minified release build: `docs/plans/v2.0.0-manual-test-checklist.md`, plus
  real voice, TalkBack, RustDesk (todo items 8, 9, 30). Add to it: Shift/Ctrl locks while the
  clipboard or emoji search is open (F7 changed this path).
- [ ] **M2 strings**: ship the agent-translated strings added since 2026-09-29 (21 locales) or wait
  for a native review. Minor style items carried from the translation review: quote style and
  KB/MB spelling.
- [ ] **Review queues** (no code waits on them): the 456-row list-audit queue
  `docs/eval/2026-12-01-list-audit/`; the correction-origins TSV
  `docs/eval/2026-12-02-correction-origins.tsv` and `TODO(maintainer review)` at
  `scripts/build_correction_origins.py:245`; held-back blocklist words en `jai`, sv `nt`; fr
  `T'EN`, it `piú`, de `br` decisions recorded in the 12-01/12-02 history blocks.
- [ ] **H19**: GitHub release environment with a required reviewer, and the signing secrets
  scoped to it (repo-health audit). H21/H22 likewise maintainer settings.
- [ ] Approve the tag.

## 3. Tag sequence (M4; full text `docs/audit/2026-10-31-v2.0-release-readiness.md` M4)

1. `git fetch && git status`: HEAD = `origin/main`, clean.
2. `ReleaseRecordDriftTest`: drop `v2.0.0` from `PENDING_RELEASES`, date the record header, paste
   the printed `versionBlockSha256`; commit.
3. `git tag -a v2.0.0 -m "v2.0.0 - Swipe Engines"`, push main, push the tag.
4. Watch `release.yml` (`gh run view <id> --json status,conclusion`). The RC1 run (47578415267)
   exercised every job, `setup-android` and the `runMockTests` gate included; only the tag-only
   branches remain unexercised: the tag-vs-`build.gradle` check, the `FROM=HEAD^` previous-tag
   lookup, `prerelease: false` / `make_latest: true`, and the changelog path under a real tag.
5. Publish only the APKs `release.yml` signs. A `build-on-termux.sh` APK has `LOCAL_BUILD=true`
   (verbose logging of typed text): never attach or hand one out, including the dev-phone copy.
6. F-Droid check after 24–48 h (`.claude/skills/release-process/SKILL.md`).

Before step 2, on the commit to be tagged: `CHANGELOG.md` and `docs/RELEASE_RECORD.md` complete
for every change since RC1 (RC1 itself is folded in, additions 2026-12-06); a `release.yml`
dry run (`release-dry-run.yml`; before 2026-12-14 `release.yml -f mode=dry-run`) on that commit. If the maintainer approves: re-upload the six stale
packs on `langpacks` (de es fr it pt sv, uploaded 2026-11-25; the repo copies were rebuilt by
`f3b74626f` / `b2a181bd6` and their sha256 differ).

## 4. Known gaps, accepted for 2.0.0

- **Instrumented on CI** runs on every relevant push (API 34) since 2026-12-03, nightly on API
  34/35/36 when `main` moved, and on demand (`docs/specs/testing-procedure.md` §1). It is a
  post-push check, not a blocking gate. Its 38 failures of 2026-12-02/03 were five environment causes, none an app bug: the debug IME
  left as default, app data leaking between tests, a 320×640 AVD, the IME selection undone by the
  data clear, a launcher ANR dialog on a fresh emulator, typing before the dictionary loaded, and
  a stale key-position report (lane K, `d3e475cc2`; `.claude/skills/ew-cli-testing/SKILL.md`). A
  keyboard test re-requests the keyboard at most once and logs it; its final assertion is kept.
- **Left from the 2026-12-03 test audit**: the #94 version card has no `onLongClickLabel`
  (TalkBack); `LanguageDetector.detectLanguage` returns a language only for text dense in common
  words (Auto-Detect uses the candidate-scoped call, so typing is unaffected); the CtcLatencyGate
  emulator budgets are a policy question. (The lane W0 tests were all seen red under a mutation
  and the render fixture's dead `margin_*` keys replaced, 2026-12-05: part 0 "Follow-up".) The
  process-text notice and media long-press fixes passed on phones too (todo A8: Saga .130 and
  Note10+, 2026-12-04; the Note10+ shows the notice ~2 s late, via the fallback timer).
- **Two swipe smoke tests need the local trace pool** (`~/.cache/cleverkeys-test/`, never
  committed) and skip on CI; they run on this box. (The ONNX replay gap itself is closed,
  `643db878b`, guarded by `swipe.OrtLoadsOnCiTest`.)
- **Pixel**: not run in r49 (locked); the full instrumented suite ran on it 2026-12-05 (todo A12,
  `OK (1718 tests)` at `bcbec9ff7`). A6 caret/handle checks on Android 14+ ran on Saga .130 only.
- **Coverage gaps left**: the three fixes that had no pin (`9c061c11e`, `e500fe58a`, `4804f299e`)
  are pinned, each seen red with its fix reverted (todo A4, 2026-12-05), as are the service
  halves of `4c719e707` and `bf5d090b4`; `0766b3b12`'s service half stays a source scan; JVM line coverage is lowest in `ClipboardDatabase`,
  `Keyboard2View`, `CleverKeysService`, `SuggestionBar` (exercised by the instrumented tier).
- ~~**Eleven integer settings have no backup import range** and are read unclamped~~ Fixed before
  the tag (A9, 2026-12-04, maintainer's call): the ten bounded ones import only their slider's range
  (`double_space_threshold` its 0–1000 ms envelope) and every reader clamps; `swipe_trail_color`
  (ARGB) stays unbounded by nature. Pinned by `IntegerSettingRangeClampTest`,
  `IntegerSettingStoredClampTest` and `SettingsDefaultsImportIdentityTest`.
- ~~**Two `Control` keydowns per Ctrl tap in Chrome** (r50 F7c)~~ Fixed 2026-12-04 (`583f3579a`,
  memory/todo.md A8): the second keydown came with the NEXT key, not the tap. `clearLatched`
  announced the spent modifiers before the key acted, so Ctrl then `a` sent Ctrl down, UP, DOWN,
  `a`, Ctrl up; a latched Shift did the same around a letter. Pinned by
  `LatchedModifierChordEventOrderTest`. Pixel 8 Pro, Chrome 158 key log, 2026-12-05: release r47
  (before the fix) shows the flicker for Ctrl+`a` and Shift+`a`; a debug build of main 52024a593
  sends one `Control` keydown for latched Ctrl+`a`, one for locked Ctrl across `a a`, and one
  `Shift` keydown for Shift+`a`.
- **Held for after the tag**: repo-health H12 (dead code) and H13 (dedupes),
  `build/health-audit-held/h9-h12-h13.patch` (its H9 part is merged).
- **Mock tier in one JVM runs out of heap on this box** (2.1 item 15); CI runs it in 3 parallel
  shards (`-PmockShard`), and so can this box, one shard at a time.
- **Latency** re-measurement on a quiet box (predict F3) still open.
- 2.1 list: `memory/todo.md` "2.1 roadmap" 14–17 (pre-tag audit §2; the unfinished-work
  inventory, archived as `docs/history/audits/2026-12-02-unfinished-work.md`, is folded in); none is a
  regression from 1.x.

## 5. Test totals for the release notes

At RC1 (`00d738c41`): pure 4,556 (4,538 ran, 18 skipped; CI run 47582569650), mock 3,309 (release
run 47578415267), instrumented 1,723 on GitHub API 34 (run 47575583288); 1,718 on the Pixel 8 Pro
at `bcbec9ff7` (2026-12-05). Earlier (`05f984269`): pure 4,537 / mock 3,170; instrumented 1,652 on
emulator.wtf API 34 and 1,682 on GitHub API 36; 1,733 on Saga .144 (`0c6d871f5`, before the
audit's deletions).

## 6. Instrumented run T2 (Saga .144, `0c6d871f5`)

2026-12-03 07:40–08:56 EST, whole suite in one orchestrator run (`clearPackageData`), rotation
locked to portrait and restored to auto afterwards; the release app and the IME untouched.
`OK (1733 tests)`: 1,731 pass, 0 fail. Skipped by assumption: `Issue181NoFontProviderTest`
(needs a GMS-free phone) and `stt.VoiceEngineDeviceBenchmark` (opt-in). Excluded as in T1:
`LayoutThemeSuggestionBarInstrumentedTest#chromeTextareaDeviceSequence` (drives Chrome; covered
by the device rounds). The 38 tests that fail on the CI emulators all pass here, including the
whole `ModifierStateAcrossResetsInstrumentedTest` (the F7 path). Against T1 (`3987b4e1b`, 2 real
and 13 environmental failures): both real failures fixed, the environmental ones gone with the
rotation lock.
