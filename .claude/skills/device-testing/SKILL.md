---
name: device-testing
description: "Use when testing CleverKeys on phones or emulators: ADB rules for the Seeker/Saga/Pixel test phones, UIAutomator and IME pitfalls, ew-cli/emulator.wtf, heap probes, test renames against RELEASE_RECORD, APK layout and alignment checks."
---

# Device and instrumented testing

Scope: ADB on the test phones (Seeker/Saga/Pixel rules), UIAutomator/IME pitfalls, ew-cli/emulator.wtf status, heap probes, test renames vs RELEASE_RECORD, APK layout and alignment checks.

Sections moved verbatim from the repo `CLAUDE.md` on 2026-12-02 (repo health audit H2,
`docs/audit/2026-12-02-repo-health-audit.md`). Read before matching work.

## Testing-policy details (from CLAUDE.md "TESTING POLICY")

- Clipboard panes appear ABOVE the unchanged keyboard; a bottom-only screenshot cannot
  confirm opening/closing. UIAutomator may omit IME nodes, and pane coordinates move with
  host scroll/focus. Crop the header first and verify the synthetic query/count before
  capturing entry content or deleting (Seeker, 2026-10-06).
- Seeker streamed APK install stalled uncommitted near 99% after Wi-Fi trouble;
  `adb install --no-streaming -r <apk>` succeeded. Verify installed SHA before UI checks.
- Default landscape content panes are only ~120dp tall: separate 40dp search,
  48dp result and 32dp pagination rows leave no entries. Even 31dp clips entry text;
  require a full 48dp entry viewport and share search/results horizontally on wide panes.
- `am start` can launch behind expanded Quick Settings on Seeker; collapse it with
  `cmd statusbar collapse` before UI tests, then restore the original shade afterward.
- Extra-key filtering reused a row’s unkeyed `remember` labels, showing Greek/Math
  for `clear_clipboard` on Seeker. Use stable lazy-item keys, derive labels from the
  current key/resources, and include displayed titles in search (2026-10-06).
- Terminal paste reads the OS clip and commits its text directly; old termux spec/Ctrl+V
  comments were stale. Keep shared package routing independent of automatic-space policy.
- Custom terminal additions must use exact validated IDs and immutable Config snapshots;
  backup imports and settings Save share the parser, with no installed-app enumeration.
- ADB Compose dumps can mark a disabled button’s TextView `enabled=true`; check its
  clickable parent node for the actual button state (Seeker, 2026-10-06).
- Extra Keys search/info/reset must share the rows' lazy viewport; fixed headers
  starved landscape rows on Seeker. Keep search saveable across recreation.
- Adding an extra key requires both `ExtraKeysPreference.EXTRA_KEYS` and the
  shared `ExtraKeysPreference.categorizedKeys` catalog; an unclassified key is counted and
  searchable in the data but silently absent from the UI (caught on Seeker, 2026-10-06).
- `clear_clipboard` clears only Android’s current clip via the shared platform operation;
  never route it to field CLEAR, history deletion or an InputConnection. API 21–27 keep
  an empty item; saved history/pinned/todo entries stay.
- Freeze source edits before Gradle validation: edits during a running incremental
  compile left an older unit-test class in use (2026-10-06). Force that task with
  `compileDebugUnitTestKotlin --rerun` and rerun tests after final source changes.
- Host tests can leave `Build.VERSION.SDK_INT` nonzero after another class; do not
  assume android.jar’s initial zero in routing assertions. Test both injected platform
  branches explicitly and assert the actual SDK branch for end-to-end routing.
- Forcing `SDK_INT` with Unsafe is unreliable late in the full mock run: once the JIT compiled
  the code under test it folds the static final and ignores the write (passes alone, fails in
  the suite). Give the code a platform-level seam instead (`EditorSelectionReader.platformSdk`).
- `uiautomator dump` lists app nodes that the IME window covers (Short Swipe's Undo snackbar sat
  under the real keyboard yet "was there"): confirm visibility with a screenshot. Guard scripted
  tap chains on the ACTIVITY, not the package — one Back too many lands later taps on Settings
  home (Saga, 2026-11-15).
- Host `-PtestClass` is relative to `tribixbite.cleverkeys` (the runner always prepends it):
  use `-PtestClass=clipboard.ClipboardHistoryViewStateGuardsTest`, not a fully qualified name.

---

## Orchestrator preference cleanup

Native test processes can exit before `SharedPreferences.apply()` reaches disk.
Snapshot and synchronously `commit()` exact prior preference state in teardown;
a leaked disabled `because` broke an unrelated autocorrect test in the full suite.

## Generated Android-test assets and lint

Asset merge, `generate*AndroidTestLintModel` and `lintAnalyze*AndroidTest` all read
generated language packs; make each depend on `copyScriptLatencyPacks`. Analysis
reads them directly too; separate invocations hid these dependencies (2026-10-06).

## Native APK alignment check

The installed Termux `zipalign` accepts `-c -p 4`, but lacks the newer `-P 16`
option. Record the check actually run; its success alone is not evidence of 16 KiB
page compatibility (2026-10-06).

## Heap-probe Java-local roots (2026-09-10)
- Do not read service objects or WeakReference.get() in a long-lived instrumented memory-test frame: ART can retain those Java locals across GCs. Shark found a 41 MB destroyed IME rooted in the test thread. Read/count on runOnMainSync and return primitives; verify suspicious retention with a heap graph before attributing it to production.

## Emulator.wtf authorization (2026-09-10)
- The maintainer explicitly grants permanent ongoing approval to upload app/test APKs to emulator.wtf for this project's testing, including rebuilt diagnostics and synthetic emulator heap artifacts. Do not re-request this approval for routine test iterations. This does not authorize publishing releases or uploading the phone's personal data.
- **Status 2026-12-03:** emulator.wtf access is restored under an open-source grant (out of
  credits 2026-11-25 to 12-02). Which instrumented runs go to emulator.wtf, GitHub's emulators
  or the phones: `docs/specs/testing-procedure.md`.

## Test-rename and mock-test traps (2026-09-30)
- `docs/RELEASE_RECORD.md` anchors TEST METHOD NAMES (`File.kt#method`) and released sections are hash-pinned (`ReleaseRecordDriftTest.historyIsImmutable`): renaming an anchored test breaks the anchor, and editing the old row breaks the hash. Keep the old method name (note why in its KDoc) or add a superseding row in the current release. `rg -n '<method>' docs/RELEASE_RECORD.md` before renaming any test. Never `sed` a pattern across the whole file: the same anchor recurs in released sections (an `EmojiGridView.kt#EmojiGridView` edit hit two pinned v1.2 rows, 2026-11-20); edit only the current section's lines and check `git diff` shows additions only.
- Adding `android.util.Log` to a handler path breaks `runMockTests` classes that drive it (`RuntimeException: Stub!`): mock it next to Toast (`mockkStatic(android.util.Log::class)`).

## Release APK raw-layout verification (2026-10-02)
- Minified release APKs shorten raw XML paths (e.g. res/-0.xml), so looking for res/raw/numeric.xml falsely suggests the layout is absent. Verify packaged layouts by matching source-byte SHA-256 against archive entries; do not rely on resource filenames.

## Native editor and dialog test lessons (2026-10-06)

- Editor fixtures must report both real selection endpoints. Cursor-start equality
  alone does not permit removing a prior automatic space when replacing a range;
  InputConnection offsets are UTF-16, and a batch edit is not an atomic transaction.
- Nonfocusable IME dialogs need UIAutomator interactions, rather than Espresso's
  focused-window assumption. Wait for AlertDialog dismissal before reopening.
  Remeasure detached views after changing RTL; integer bounds can round by one pixel.

- An unfiltered ew-cli run needs the four ignored experimental `ctc_bench` encoders
  from the local CleverKeys-ML artifacts in the test APK. Preflight their presence and
  hashes; absent assets fail two real benchmarks. Never substitute production weights.

## Restoring a setting over adb: quote it for the PHONE's shell (2026-12-03)

`adb shell settings put secure enabled_input_methods <value>` passes the value through the
phone's `sh`. That value holds `;` (IME subtype ids, e.g. `…HoneyBoardService;65537:…`), so the
phone ran the rest as commands and kept only the first IME (Note10+, first `device-suite.sh`
run). Quote it: `adb shell "settings put secure enabled_input_methods '$v'"`, then read it back
and compare. `scripts/device-suite.sh` does both. Also: a `while read` loop on the host that
calls `adb shell` inside needs `</dev/null` on the adb call, or adb eats the loop's input.

## Force-stopping the selected IME switches the default IME (2026-12-20)

`am force-stop` of the package whose IME is selected (e.g. to edit its prefs file as root) makes
Android fall back to another enabled IME (Saga: Gboard), and later `input` gestures land on that
keyboard. Re-run `ime set` after any force-stop and check `default_input_method` before each
gesture. Dedicated repeating keys for a hold test: a custom layout row with `left`/`right` keys
(no subkeys); a held letter repeats only with "key repeat for all keys" AND the subkey popover off.

## Cross-keyboard bench lessons (2026-12-20/21, `scripts/kb-bench/`)

- **Batch injection needs an on-phone focus guard, not only a host check.** A probe tap at the
  screen's bottom edge hit the Saga's 3-button nav (Home) and the rest of the batch typed into the
  Google app. Keep taps above the nav bar (the host app logs its inset) and start every batch with
  the injector's `guard LABEL PKG`.
- **Phones side by side hear each other's speaker.** Two voice runs at once gave CleverKeys
  186/353 word errors; alone 18/353. Play audio on one phone at a time (`kbbench.py` holds a
  host-wide lock per clip) and never before 04:00 EST (quiet hours).
- **Gboard and SwiftKey reopen an open voice session when the keyboard is shown again**, so a
  second mic tap turns dictation off. Start every clip from a fresh keyboard process
  (force-stop + `ime set`) and give cloud recognisers a 3 s lead-in.
- **The Note10+ lies in landscape with auto-rotate on**: Settings opens rotated and scripted
  picker flows lose their place. Lock rotation for UI flows (record and restore both settings).
- **`logcat -d` after a long batch can miss its start**: a 256 KiB `main` buffer (Pixel 11 Pro,
  Saga) overran during 10 Gboard sentences and the first items read back empty, scored as
  misses. Stream `adb logcat -T <start> -s TAG` to the host for the batch, and check every item's
  start marker is in what you read; never change the phone's buffer size.
- **Audio from other devices in the house reaches voice tests.** After a voice set, read every
  device's `dumpsys audio` once (players started/stopped, focus request/abandon, call focus) and
  compare with each clip's lock times (`kbbench.py overlaps`). A SIM phone takes calls mid-clip;
  a recogniser keeps audio focus 2–3 s past the clip, so hold the cross-phone lock until the
  keyboard is hidden + a few seconds.
- **SwiftKey voice needs a system recogniser** (`voice_recognition_service`): GrapheneOS has none
  and the Google app disables its own on API 33+; `com.google.android.tts` provides one but needs
  its own `RECORD_AUDIO` (denied mic shows as "Language not supported") and downloads its en-US
  on-device pack by itself after first use.
- **Focus is not proof that nobody is using a shared phone.** A Pixel voice run waited for the
  launcher to have focus, then played clips while someone else was using the phone. Before any
  input require 120 s without user activity that is not yours: `dumpsys power` prints
  `lastUserActivityTime=… (N ms ago)`; injected input counts too, so record when your own input
  ended and ignore activity at or before it (`kbbench.py` `Phone.wait_user_idle`).
- `am force-stop` of the selected keyboard makes Android fall back to another one and `ime set`
  restarts its process at once: a "no process" cold start does not exist without root.

## Android 17 ignores `cmd media_session volume --set` (2026-12-29)

On the Pixel 8 Pro (Android 17) `cmd media_session volume --stream 3 --set N` prints its usual
lines, exits 0 and changes nothing; `--get` still works. Use `cmd audio set-volume 3 N` and read
it back (`cmd audio get-stream-volume 3`). `scripts/kb-bench/voice_serial.sh` still uses the old
command for the Pixel; `scripts/research/stt/mic_rerecord.py` falls back to the new one. Raw
microphone audio for an engine that is not in the app: `scripts/research/stt/micrec` (plays a
clip and records it with the app's recorder settings, files moved with `run-as`).
