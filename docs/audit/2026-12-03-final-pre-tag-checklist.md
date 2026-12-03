# v2.0.0 final pre-tag checklist (2026-12-03)

Maintainer, 2026-12-02: "keep docs updated and final checklist before i approve tagging release".
One page: what was verified at the candidate, what only the maintainer can do, the tag steps, and
what is knowingly left for after the tag. Candidate: `643db878b` on `main` (app code as of
`1c5a84926`; later commits: `CLAUDE.md` notes and the CI ONNX test fix). Nothing is tagged, bumped or published.

## 1. Verified at the candidate

| Check | Result | Evidence |
|---|---|---|
| Pure JVM suite (CI) | OK, 4,532 run, 18 skipped (voice pack 10, opt-in 3, CI latency 2, local trace pool 2, git tags 1) | CI run 47115814201 (`643db878b`) |
| Mock JVM suite (CI, one JVM) | OK, 3,167 run, 3 skipped (opt-in) | same run |
| ONNX swipe replay tests | run on CI since `643db878b` (were all skipped: 57 → 18 pure skips); also OK here, 53 run | same run; local `runPureTests` 2026-12-03 |
| Release mock gate (`DebugLoggingManagerTest` on Linux) | fixed `6d27a602f`, green on CI 3 times | the blocker of the pre-tag audit |
| Instrumented suite, Saga .144 (T2) | OK (1,733 run): 1,731 pass, 0 fail, 2 expected skips (§6) | `build/dec03-t2-saga144/` |
| Instrumented suite, CI emulators API 34–36 | 38 fail, none an app bug: keyboard-binding stall, app data leaking between tests, the debug IME left as default, a 320×640 AVD (§4); being fixed 2026-12-03 | CI runs 47101442454, 47194745260 |
| ime F7 fix on a phone (Saga .130, Android 14) | PASS: clipboard and emoji search send the app no modifier events; Ctrl locked across a pane opening/closing never sticks, in Chrome and in RustDesk (Flutter) | `build/dec03-r50-saga130/` |
| r49 device round (three phones) | PASS | `docs/history/todo-status-2026-12-01-to-12-02.md` |
| Release APK, user's copy | built at `0c6d871f5`, installed on the dev phone (sha256 `bbd1a10f…471c`) | session scratch `r50/` |

Coverage push 2026-12-02/03 (four lanes, all merged): lane A JaCoCo baseline 49.8 % lines /
48.2 % branches of `src/main` on the JVM tiers (`docs/eval/2026-12-02-coverage-baseline.md`) and
a skip report on every run (audit H10); lane B behavioural pins for 18 of 21 pre-tag fixes, each
seen red on a revert (`docs/eval/2026-12-02-fix-test-map.md`); lane C 32 data-integrity tests
over the shipped dictionaries, origin tables, packs, emoji table, contraction binary and backup
defaults (H15); lane D the release-gate test, H9, ime F7, H8 CI triage
(`docs/audit/2026-12-02-unfinished-work.md`). Every new test was seen red under a mutation.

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
4. Watch `release.yml` (`gh run view <id> --json status,conclusion`). First tag run of the
   `setup-android` change in `release.yml`: untested until then.
5. Publish only the APKs `release.yml` signs. A `build-on-termux.sh` APK has `LOCAL_BUILD=true`
   (verbose logging of typed text): never attach or hand one out, including the dev-phone copy.
6. F-Droid check after 24–48 h (`.claude/skills/release-process.md`).

## 4. Known gaps, accepted for 2.0.0

- **Instrumented on CI is not a gate yet** (being fixed 2026-12-03). The 38 emulator failures
  of run 47101442454 were not all "keyboard never shown" as first written here. Causes: the
  debug CleverKeys left as the default IME, so a test's `ime set` changed nothing after the
  orchestrator killed the process ("requires a distinct original IME", `<no connection>`); app
  data leaking between tests without `clearPackageData`; a 320×640 default AVD (landscape lists,
  dialog buttons, text sizes); rotation unlocked. `18885de43` prepares the emulator like the phone
  run; a targeted rerun (47194745260) fixed the data and screen failures, and the keyboard stall
  remains intermittent (9 of 14 modifier tests pass). Test-side fix and the suite audit:
  `docs/audit/2026-12-03-instrumented-test-audit-part0.md` and `-part1.md`.
- **Two swipe smoke tests need the local trace pool** (`~/.cache/cleverkeys-test/`, never
  committed) and skip on CI; they run on this box. (The ONNX replay gap itself is closed,
  `643db878b`, guarded by `swipe.OrtLoadsOnCiTest`.)
- **Pixel not run in r49** (locked); A6 caret/handle checks on Android 14+ run on Saga .130 only
  for the correction-origin part.
- **Coverage gaps left**: three fixes have no JVM pin (`9c061c11e`, `e500fe58a`, `4804f299e`;
  service or inline framework views), three keep a service-side half on a source scan or device
  (`0766b3b12`, `4c719e707`, `bf5d090b4`); JVM line coverage is lowest in `ClipboardDatabase`,
  `Keyboard2View`, `CleverKeysService`, `SuggestionBar` (exercised by the instrumented tier).
- **Eleven integer settings have no backup import range** and are read unclamped
  (`tap_duration_threshold` …, lane C finding 1; pinned as a ratchet with a TODO). Reachable only
  through a hand-edited backup. Fix after the tag.
- **Two `Control` keydowns per Ctrl tap in Chrome** (r50 F7c): the keyboard sends one DOWN (pinned
  by `ModifierKeyEventMetaStateTest`); not traced in Chrome. Shift shows the same with no pane.
- **Held for after the tag**: repo-health H12 (dead code) and H13 (dedupes),
  `build/health-audit-held/h9-h12-h13.patch` (its H9 part is merged).
- **Mock tier in one JVM runs out of heap on this box** (2.1 item 15); CI runs it whole.
- **Latency** re-measurement on a quiet box (predict F3) still open.
- 2.1 list: pre-tag audit §2 and `docs/audit/2026-12-02-unfinished-work.md` §3; none is a
  regression from 1.x.

## 5. Test totals for the release notes

Pure 4,532 / mock 3,167 (CI, `643db878b`); instrumented 1,733 on Saga .144 (`0c6d871f5`).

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
