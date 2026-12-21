# emulator.wtf full-suite results, October 2026

Moved verbatim from `.claude/skills/ew-cli-testing/SKILL.md` on 2026-12-03 (dated results, not
procedure). The lessons are kept in the skill's "Instrumented tests on API 36+" section.

## October 6 complete feature gate

The three-feature suite passes all 1,588 distinct methods (all prior 1,491 plus 97),
zero failures/errors/skips/flakes, run `29e624bf-7d30-4c38-b87d-a8a5671b319a`.
Exact app/test/release hashes and earlier failed-fixture evidence are recorded in
`docs/specs/testing-strategy.md`; do not confuse that cloud result with pending Seeker
manual checks. Combined assemble+lint needs the generated language-pack copy producer
wired to asset merge, AndroidTest lint model generation AND AndroidTest lint analysis.


## API 35–37 coverage (2026-10-17)

Android 17 is rolling out; the app stays compileSdk/targetSdk 34. Same app APK
(sha256 `189e6a55…2e3b7`) on every run, so no production code changed. Unfiltered
3-shard orchestrated runs with the four genuine `ctc_bench` encoders:

| API | First run | Final |
|-----|-----------|-------|
| 37 | 1492/1605 (113 failed) | **1606/1606** (run `9ecf3c72`) |
| 36 | 1492/1605 (113 failed) | 1605/1606, last failure fixed → class 3/3 (`ccd85f35`) |
| 35 | 1596/1605 (9 failed) | **1606/1606** (`90510405`) |

No failure was an app bug on newer Android. Root causes:

1. **Espresso < 3.7.0 is dead on API 36+** (100 tests on 36/37): every Espresso and Compose
   rule interaction threw `NoSuchMethodException: android.hardware.input.InputManager.getInstance`
   — a hidden API Android 16 removed. Fixed by espresso-core 3.7.0 + runner/rules/core 1.7.0 +
   ext:junit 1.3.0 (`gradle.lockfile` regenerated; re-check the hand-kept
   `kotlin-stdlib-common … debugAndroidTestRuntimeClasspath` line after any regeneration).
2. **The 36/37 images ship `show_ime_with_hard_keyboard=0` with `keyboard=qwerty`** (35 ships 1).
   AOSP `onEvaluateInputViewShown()` then refuses every show — ImeTracker logs
   `onFailed at PHASE_IME_ON_SHOW_SOFT_INPUT_TRUE`, and `isInputViewShown` never turns true
   (3 tests + the process-text bar message). Platform-standard; a phone without a physical
   keyboard is unaffected. Any test that needs the input view ON SCREEN must use
   `ShowImeWithHardKeyboardRule` (sets 1, logs and restores the prior value).
3. **SystemUI clipboard overlay on 36/37** has no "Dismiss copied text" node and ignores the
   `clipboard_overlay_enabled` device_config flag; it sat over the chooser's first target and
   ate all taps. `ProcessTextResultInstrumentedTest` now swipes `clipboard_ui` away.
4. **Stale on every API, not version-specific** (9 tests): since `68d91874` a `TYPE_NULL` editor
   is a blind REMOTE field, and a bare `EditorInfo()` IS `TYPE_NULL` — fixtures must set
   `inputType = TYPE_CLASS_TEXT` (TerminalUtils, SuggestionStateMachine).

Android 17 all-apps changes checked against the code: implicit URI grants for ACTION_SEND
(Android 18 enforcement) — both share paths already grant explicitly or send text only;
"IME visibility not restored after unhandled rotation" concerns host apps, not the IME.
