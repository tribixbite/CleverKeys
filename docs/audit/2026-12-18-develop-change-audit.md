# Change audit of `develop` since the 2026-12-10 audit (2026-12-18)

## Scope

- Range: `e2a233a6d..d5af9a56d` (`origin/develop` on 2026-12-18), 83 commits. `e2a233a6d` is the
  tree the last audit read (`docs/audit/2026-12-10-swipe-robustness-and-settings-audit.md`).
- 190 files changed in all; about 137 under `src/`, `scripts/`, `res/`, `.github/` and
  `build.gradle`.
- Read: every production diff under `src/main` in the range, the workflows, the device and
  memory scripts, the string resources of all locales, and the tests named below. Not read line
  by line: `scripts/swipe_settings_sweep.py`, `scripts/short_swipe_route_model.py` (offline
  analysis, not shipped), and six pure test classes of the memory and Swipe Debug work
  (section "Not verified").
- Run: `SwipeRobustnessTest` with two added reproductions (`runMockTests`, through
  `scripts/gradle-guard.sh`), `scripts/testing/memory-scripts-test.sh` and `memory-suite.sh`
  against `scripts/testing/stub-adb` in a scratch copy, a script over the string resources of
  both revisions, read-only `gh` queries. No phone, no emulator.
- Evidence labels: **Run** = reproduced by a test or script; **Read** = reasoning from the code.

No high-severity defect was found. Three findings are medium.

## Findings in brief

| # | Severity | Finding | Evidence |
|---|---|---|---|
| 1 | **Medium** | **Key repeat stops for good when the finger drifts 8 dp.** The F7 stillness test runs on every fire of the long-press timer, and a repeat re-enters `handleLongPress` each time. A repeat already running ends the first time the finger has been more than 8 dp (1.3 mm) from its touch-down point. Before `e29a461eb` a started repeat ran until release. Affects dedicated arrow keys at the defaults, every key with "key repeat for all keys". | Run |
| 2 | **Medium** | **`scripts/memory-suite.sh` exits 0 when it aborts.** The exit trap ends with `exit "$failed"` and `die` does not set `failed`: missing APKs, a failed install or an interrupt report success for a run that tested nothing. | Run |
| 3 | **Medium** (test) | **`scripts/testing/memory-scripts-test.sh` is red at HEAD (63 passed, 1 failed) and no workflow runs it.** One expectation predates a message rewording. | Run |
| 4 | Low to medium | **The `release` environment has no deployment branch policy.** "Release candidate" can be dispatched from any ref and runs that ref's `release.yml` with `secrets: inherit`; the reviewer's approval is the only barrier, and the comment at `release.yml:626-632` says more than that. | Read + `gh api` |
| 5 | Low | **After "No word found for that swipe" the bar ignores tap predictions for 2 s, then clears.** The message F12 added is a temporary bar message; `setSuggestionsWithScores` refuses writes while one shows and only a swipe dismisses it. A user who taps the word instead gets no suggestions for 2 s, and the bar is emptied mid-word when the message expires. | Read |
| 6 | Low | **History samples (F13) are dropped in the frames after a late event.** A historical sample is stamped "handling time minus its age", the current sample with the handling time. After an event handled late, the next event's history lands before the previous sample on the path clock and `addPoint` drops it as a backward timestamp. No worse than before F13; the fix is partly ineffective in the stall case it names. | Run |
| 7 | Low | **Two queued swipes (F11): the first word is stored with the second swipe's trace.** `beginSwipeCapture` overwrites `currentSwipeData` when swipe 2 is dispatched; swipe 1's commit then reads it. The ML capture and the playground row pair word 1 with trace 2 and a wrong latency. | Read |
| 8 | Low | `memory-suite.sh` records a failed `adb` read as a setting's original value (stderr is merged), and an empty read as "was unset"; restore then writes the error text or deletes the key. For `enabled_input_methods` that drops the user's enabled keyboards. Narrow window. | Read |
| 9 | Low | A swipe abandoned by `SwipeCommitOrder`'s stale limit whose decode answers later never calls `control.complete`: `deliver` drops the action that holds it. A continuous phrase waiting on that swipe would stall. Needs a decode longer than 10 s. | Read |
| 10 | Low | The "Release candidate" entry point and the tag-push path have not run since the split (`a5c4838ae`); only "Release dry run" has, once. Tag day would be the first run of the publish half. | `gh run list` |
| 11 | Low (tests) | Six behaviours in the range have no test that fails without them (section "Test gaps"). | Read |
| 12 | Nit | Nine small items (section "Nits"). | Read |

## Findings

### 1. A running key repeat stops when the finger drifts past the hold radius (Medium, run)

`Pointers.kt:2345` (in `handleLongPress`):

```kotlin
if (!isBackspace && maxOf(ptr.farthestFromDown, movementDist) > snap.hold_stillness_px) return
```

`handleLongPress` is the handler of the first long-press timeout and of every repeat
(`Pointers.kt:2405-2408` re-posts `ptr.timeoutWhat` each interval). `farthestFromDown` is a
running maximum, so once the finger has been 8 dp from where it landed, every later fire returns
before `onPointerHold` and before the re-post: the repeat is over until the key is pressed again.

Before `e29a461eb` the movement test was inside `if (ptr.hasFlagsAny(FLAG_P_DEFERRED_DOWN))`,
compared the current position only, and the first repeat cleared `FLAG_P_DEFERRED_DOWN`; a key
that is not deferred (an arrow key) had no movement test at all. A repeat, once started, ran
until the release.

- Who meets it. At the defaults (`keyrepeat_backspace_only` on) the keys that repeat are
  Backspace (exempt from the test) and keys whose own value is an arrow
  (`isNavigationKey`, `Pointers.kt:2698`): the arrow keys of layouts that have them. With "key
  repeat for all keys", every key. Holding an arrow to walk the cursor takes seconds; 8 dp is
  1.3 mm, and one sample past it is enough.
- Not affected: Backspace, TrackPoint (keys with arrow subkeys), the popover.
- Reproduced: `SwipeRobustnessTest#audit1218_aRepeatAlreadyRunning_survivesAFingerThatDriftsPastTheHoldRadius`
  (red). `t` with key repeat for all keys, held still 800 ms, rolled 40 px (15 dp) by 900 ms,
  held to 1500 ms: 9 repeats against 29 for the same hold kept still (the harness fires the timer
  once per 8 ms sample).
- Fix: apply the stillness test to the DECISION that a press is a hold, not to a hold already
  decided. For example mark the pointer when its first hold action runs (repeat started,
  modifier locked) and skip the test for later fires; or widen the radius once repeating.
  `f7_stillHold_withKeyRepeatForAllKeys_repeats` covers only the still case.

### 2. `memory-suite.sh` reports success when it aborts (Medium, run)

`scripts/memory-suite.sh:277-279`: the `EXIT` trap's `restore()` ends with `exit "$failed"`, and
`die` leaves `failed` at 0. Every `die` after the trap is set (no APKs, test-runner fetch failure,
any of four install failures, "no uid") exits 0, and so should an interrupt. The header promises
"0 all phases passed or skipped, 1 a phase failed".

- Reproduced against `scripts/testing/stub-adb` in a scratch copy:
  `--phases instrumented --apk-dir <empty dir>` printed the "no debug arm64 + androidTest APKs"
  message, the restore line, and exit status 0.
- Fix: `die` sets `failed=1`, or `restore` captures `$?` first and exits the larger of the two.
  Add the case to `memory-scripts-test.sh`.

### 3. The script test is red and nothing runs it (Medium, run)

`scripts/testing/memory-scripts-test.sh:148` expects
`tier4: SKIPPED: limiter status version is none`; the script prints
`tier4: SKIPPED: no memory limiter (status version none; needs Android 17)`. Result at HEAD:
63 passed, 1 failed. The expectation is from `f053fb7aa`; the wording changed later (probably
`cbd4bf1db`, not bisected). No workflow invokes the test; `docs/specs/testing-procedure.md` lists
it as a manual step. Fix: correct the expectation and run it in `ci.yml` (bash, `rg`, awk; a few
seconds).

### 4. The signing environment accepts any ref (Low to medium, read + `gh api`)

`.github/workflows/release.yml:626-632` says that with the secrets in the `release` environment
"no workflow on another branch can read them". `gh api repos/.../environments/release` returns
one `required_reviewers` rule and `deployment_branch_policy: null`. `release-candidate.yml` is
`workflow_dispatch` from any ref and calls that ref's copy of `release.yml` with
`secrets: inherit` (`release-candidate.yml:31`). A branch whose `release.yml` drops the "Require
the commit on main" step (`:60-70`) reaches `publish`; the approval prompt does not show that the
pipeline was edited. Only people with write access can do this, and a reviewer must still click.
Fix: a deployment branch and tag policy on the environment (`main`, `v*`), then correct the
comment.

Checked and clean in the same files: `inputs.rc` reaches scripts only through `env`, is
`type: number` and validated by `case`; no `pull_request_target`; no new unpinned action; the dry
run passes no secrets and cannot tag or release; keystore handling unchanged (runner temp,
umask 077, removal trap, certificate pin check).

### 5. The empty-slate message blocks tap predictions (Low, read)

`SuggestionHandler.kt:1331` shows `swipe_no_word_found` through
`SuggestionBar.showTemporaryMessage(…, 2000, clearAfter = true)`. While a temporary message shows,
`setSuggestionsWithScores` and `clearSuggestions` return early (`SuggestionBar.kt:805`, `:906`).
`dismissTemporaryMessage` has three callers: a new field, the keyboard hiding, and a swipe result
(`SuggestionHandler.kt:1282`). Typing does not dismiss it (`dismissUndoableMessage` is a no-op for
a plain message). So the natural reaction to the message, tapping the word, shows no predictions
for up to 2 s, and at 2 s `restoreRunnable` sets the bar to the (empty) saved list while a word is
half typed; the next key press brings predictions back. The other temporary messages behave the
same; F12 added one that is followed by typing by design.
Fix: dismiss a plain temporary message on the next key press, as a swipe already does.

### 6. History samples after a late event are dropped (Low, run)

`Keyboard2View.kt:1778` gives a historical sample the path time
`handledAtWall - (latest - t)`; the event's current sample gets `clock()` at handling
(`ImprovedSwipeGestureRecognizer.addPoint`). `addPoint` skips a sample whose time is not after the
last accepted one (`ImprovedSwipeGestureRecognizer.kt:172`). If event 1 is handled 24 ms late and
event 2 within 9 ms, event 2's history (8 ms older than its current sample) is stamped 7 ms
before event 1's sample and dropped. That is the pattern after a main-thread stall, and to a
smaller degree whenever handling latency falls by more than the sample spacing (4 ms on a 240 Hz
panel).

- Reproduced: `SwipeRobustnessTest#audit1218_historyOfTheEventAfterALateOne_isKeptOnThePath`
  (red): the path holds 3 points (x offsets 0, 20, 60) where 4 were fed; the history sample at
  40 is missing.
- Cost: the path loses samples it also lost before F13, so this is not a regression; the CTC
  trace's timestamps also stay on a jittery clock.
- Fix: put every sample on one clock: path time = sample event time + an offset fixed at
  touch-down (wall minus uptime), for current and historical samples alike.

### 7. Queued swipes share one ML capture (Low, read)

`InputCoordinator.beginSwipeCapture` (`InputCoordinator.kt:776`) replaces `currentSwipeData` when
a swipe is dispatched. Since F11 a second swipe can be dispatched before the first commits. The
first commit reads `inputCoordinator.getCurrentSwipeData()` (`SuggestionHandler.kt:1500`), now
swipe 2's trace: the stored row (consented ML collection, the playground) pairs word 1 with trace
2, with a decode latency measured from swipe 2's end. Before F11 the first swipe was dropped, so
the pair was always consistent. Only when two decodes overlap.
Fix: carry the capture with the swipe (in the closure given to `deliverSlate`) instead of a field.

### 8. `memory-suite.sh` trusts whatever the settings read returned (Low, read)

`scripts/memory-suite.sh:89,99,192-194`: `sh_` merges stderr, so a transient adb error while
recording `orig_ime`, `orig_enabled` or `orig_verifier` stores the error text, and `restore` runs
`settings put … '<error text>'` or `ime set <error text>`. An empty read is treated as "was
unset" and the key is deleted. The read-back then reports "identical" against the same bad
recording. `device-suite.sh:93` has the empty-means-delete rule too (older than this range).
Fix: validate each recorded value (`enabled_input_methods` contains `/`; the others match
`null|[0-9]+`) and `die` otherwise.

### 9. A stale-abandoned swipe never completes its control (Low, read)

`SwipeCommitOrder.resolve` (`SwipeCommitOrder.kt:62`) drops a delivery for a sequence already
passed. `InputCoordinator.deliverSlate` (`:719`) puts `control?.complete(…)` inside the delivered
action, so for a swipe the 10 s stale limit abandoned, the late decode's `complete` is never
called. The CTC fallback path checks `isPending` and completes; the two result paths do not. A
continuous phrase waits for that acknowledgement. Needs a decode slower than 10 s with another
swipe claimed or delivered meanwhile.
Fix: in `deliverSlate`, `if (!commitOrder().isPending(sequence)) { control?.complete(null); return }`.

### 10. The release-candidate and tag paths are unexercised since the split (Low)

`gh run list -w "Release candidate"` is empty; v2.0.0-rc.2 was published before `a5c4838ae`.
"Release dry run" has one successful run on `main`. Not yet executed: the `type: number` rc
through `workflow_call`, `secrets: inherit` with environment secrets, caller-granted
`contents: write`, `prerelease` / `make_latest` under `workflow_call`. By reading they are
correct (`github.event_name` is the caller's, so a candidate is `prerelease: true`,
`make_latest: 'false'`).

## Test gaps

Behaviour in the range that no test would catch if it were reverted:

- **Finding 1's case**: a repeat that keeps running. Only the still hold is tested.
- **Gesture-trace privacy fence.** `CleverKeysService.isGestureTraceRecording` (`:832`: debug
  mode and the bound editor is this app's own), its use at touch-down (`Pointers.kt:1237`) and
  the re-check at release (`Keyboard2View.kt:1301`) are referenced by no test;
  `PointersGestureTraceTest` sets `ptr.trace` directly. The code is correct as written. Wanted: a
  source-scan drift test on both conjuncts and a `Pointers` test that a handler answering
  `gestureTraceActive() = false` receives no `onGestureTraced`.
- **F10 wiring.** `Config.snapshotSwipeTyping` is tested as a pure function; that
  `onStartInputView` calls `setFocusedFieldPassword` and that the published snapshot follows is
  not. If the call were lost, the coordinator's fallback still types the first letter, so the
  cost is small.
- **Retired-service release (`17268dd46`).** B9's budget (8 MiB emulator, 2 MiB phone) is above
  the about 1.7 MiB the fix saves over the loop; only `RetiredServiceReleaseTest` (the maps are
  emptied) and a source scan cover it.
- **Memory workloads that did nothing.** `ImeMemoryHarness.swipe` returns false on no commit and
  callers only log it; `assertTyped` needs 50 characters, which the taps supply. A2 and B3 pass
  with lower figures if swipe decoding is broken.
- **Loose steady-state budgets.** `memory-budgets.tsv:22` allows 128 MiB native for a measured
  47 to 53; `:20` 320 against 191; rows 24 to 28 are sums of provisional rows. All are labelled
  provisional with a replacement rule; the growth rows (2 to 10 MiB) are meaningful.
- **`Keyboard2View`'s history unpacking** (already recorded as untested in the 2026-12-10 audit,
  F13 row): finding 6 lives in exactly that arithmetic.

## Nits

- `Config.kt:2349` cites `PasswordFieldSwipeTest`; no such class (the cases are in
  `SwipeRobustnessTest` and `InputCoordinatorSwipeOrderTest`).
- `GestureTraceJson.kt:11` links `[FlickSessionExport]`; the class is `GestureSessionExport`.
- `MemoryBudgetTable.parse` accepts `Infinity` as a limit (a budget that never fails).
- `GestureSession` with no prompts stays `IN_PROGRESS` with nothing to show but Abandon
  (`SwipeDebugActivity.kt:679`); needs a layout that yields no prompt of any kind.
- `SwipeDebugActivity.kt:149`: a word decode that lands after the 2.5 s timeout is counted
  into the next prompt (debug-tool data only).
- `GestureTrace.kt:74` grows without bound while the finger moves; a very long press can exceed
  the binder limit, and the trace is then dropped with a warning (debug screen only).
- `SwipeDebugActivity.heldSession` is a companion static never cleared after a saved session.
- `scripts/agent-worktree.sh`: the fix that copies only git-ignored assets is on `develop`; the
  documented command runs `main`'s copy, so a new worktree still starts with
  ` M src/androidTestModels/assets/voicepack/README.md` (this audit's did). Ends when `develop`
  merges to `main`.
- `ci.yml:302-304`: the armeabi-v7a debug size gate went from 35 to 40 MiB with the APK at
  35.99; 37 would keep the gate meaningful.

## Verdict by area

| Area | Verdict |
|---|---|
| Gesture fixes F1, F3 to F6, F8 to F10 (`Pointers`, `ConfigSnapshot`, `RecognizerThresholds`, `SwipeMinDistance`) | Clean by reading; each has a test that names the old behaviour. |
| F7 hold definition | Finding 1. The popover, modifier-lock and return-trip cases are correct. |
| F11 commit order (`SwipeCommitOrder`, `PredictionTaskRunner.submitQueued`, both adapters) | Order and threading correct (single worker, main-thread commits, field checked at commit time). Findings 7 and 9. By design a slow first decode followed by a repeated swipe now commits both words. |
| F12 empty slate | Finding 5. |
| F13 history | Finding 6; otherwise the split into `collectSwipePath` keeps `onTouchMove`'s order of checks. |
| F2 (140 % cap, containment measure) | Clean: range, default, v8 migration, import conversion and the non-word-key boundary agree. Containment is logged, never routed on. |
| Settings (S4 to S6, v7 and v8 migrations, import ranges) | Clean. Defaults lie in their ranges; legacy keys convert on import and on the device. |
| `GESTURE` modifier removal | Clean: the ordinal is in-memory only and the relative order of the rest is unchanged. |
| Clipboard #156 private Share | The Share path is correct and its test is red on the old code. Two other routes out of a private entry's edit field were not verified (below). |
| Retired-service release, CTC warm-up keep | Clean by reading. |
| Memory helpers in `src/main` (`MemcgReader`, `MemoryGrowthEstimator`, `MemoryBudgetTable`) | Clean: no production caller, stripped by R8 in release, no NaN or zero-division path. |
| Swipe Debug recording | Clean on privacy: tracing only in this app's own field while the screen is started, nothing persisted by the IME, export on an explicit tap, clipboard copy marked sensitive. Nits above. |
| Translations | Clean: 21 locale directories (not 22); 4 translatable strings added and 13 changed, all present and re-translated in all 21; 2 removed everywhere; format arguments match. The #156 strings and the FAQ answer are unreviewed machine translations, as their commit says. |
| Workflows | Findings 4 and 10; otherwise clean. |
| `device-suite.sh`, `memory-limiter-probe.sh`, `fetch-test-voice-pack.sh`, `emulator-ci.sh`, `build.gradle` | Clean: logcat streamer fix, per-run directories, `-s` on every adb call, limiter overrides cleared and read back. |
| `memory-suite.sh`, `memory-scripts-test.sh` | Findings 2, 3, 8. |
| Project rules | No stub or placeholder found in the range. Deferred work carries TODOs. Two stale KDoc references (nits). |

## Not verified

- Anything on a device: finding 1 with a real finger (how often an arrow-key hold drifts 8 dp),
  finding 5 on screen, actual retention after `onDestroy`, the trace capture in split screen.
- **#156, other routes out of a private entry's edit field.** The platform toolbar's text
  classifier actions (a link, a phone number or an address in the selection) and a drag of the
  selection into another app do not pass through `onTextContextMenuItem`, so the new Share gate
  does not see them. Whether either is offered in the IME window needs a phone. (`PROCESS_TEXT`
  items should be absent: as far as I recall the platform's `Editor` lists them only for contexts
  that can start an activity for a result; not checked against the AOSP source.) `memory/todo.md` records the #156 gap as closed.
- The release-candidate and tag-push paths end to end; whether the called workflow's
  `concurrency:` is honoured under `workflow_call`.
- Translation quality.
- Not read line by line: `MemcgReaderTest`, `MemoryGrowthEstimatorTest`, `GestureSessionTest`,
  `GestureTraceJsonTest`, `GestureSessionExportTest`, `LayoutDescriptionsTest`, the two Python
  analysis scripts, and the instrumented flake fixes (`10c5c85b3`, `1176aca35`, `560a2657e`).
- Finding 3 was not bisected to the commit that changed the wording.

## Reproducing

```bash
export GRADLE_GUARD_XMX=1536m
scripts/gradle-guard.sh runMockTests -PtestClass=SwipeRobustnessTest   # 2 red: audit1218_*
scripts/testing/memory-scripts-test.sh                                 # 63 passed, 1 failed
```

The two `audit1218_*` cases are on `agent/change-audit` only. They are red by design and must
not be merged before their fixes.
