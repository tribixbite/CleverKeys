#!/usr/bin/env bash
#
# Body for every `reactivecircus/android-emulator-runner` `script:` step in
# .github/workflows/ui-testing.yml.
#
# ## Why this is a file and not inline YAML
#
# The runner splits the `script:` input into LINES and executes each one as a separate
# `sh -c` child. On ubuntu-latest `sh` is dash, which has no `pipefail`, so an inline script
# beginning `set -euo pipefail` dies immediately:
#
#     [command]/usr/bin/sh -c set -euo pipefail
#     /usr/bin/sh: 1: set: Illegal option -o pipefail
#     ##[error]The process '/usr/bin/sh' failed with exit code 2
#
# ...four seconds after the emulator finished booting. That is what kept every emulator job
# in this workflow red from 2026-07-19 to 2026-08-20 — ~32 consecutive failures, every one
# reported as `adb: device offline`, which was a RED HERRING: those lines come from the
# action's own `getprop sys.boot_completed` poll loop *before* boot completes and appear on
# every healthy cold boot too.
#
# Removing the `pipefail` line alone would NOT have fixed it. Under per-line `sh -c`, `PKG=…`
# does not survive to the next line, an `if …; then` on its own line is a syntax error,
# `set +e`/`set -e` are per-line no-ops, and backslash continuations are split apart. The
# whole multi-line style is incompatible with that runner.
#
# **Keep every `script:` in the workflow a SINGLE line invoking this file.**
#
# Env: APK_FILE and TEST_APK_FILE come from GITHUB_ENV; the action spreads process.env into
# each child, along with ANDROID_SERIAL, so bare `adb` targets the right device.
set -euo pipefail

MODE="${1:?usage: emulator-ci.sh gate|capture|a11y|full}"

# The debug build applies applicationIdSuffix '.debug'; component classes keep their
# original (non-suffixed) fully-qualified names.
PKG=tribixbite.cleverkeys.debug
IME_COMPONENT="$PKG/tribixbite.cleverkeys.CleverKeysService"

echo "Installing APK: ${APK_FILE:?APK_FILE not set}"
adb install "$APK_FILE"

# PackageManager indexes a newly installed IME asynchronously, so `ime enable` immediately
# after `adb install` races it and fails with:
#     Unknown input method <component> cannot be enabled for user #0
# ...which is what this job did on its first real run. Wait for the component to appear in
# the IME list rather than sleeping a guessed interval.
echo "Waiting for the IME to be indexed..."
for _ in $(seq 1 30); do
  if adb shell ime list -a -s 2>/dev/null | grep -q "^$IME_COMPONENT$"; then
    echo "IME indexed."
    break
  fi
  sleep 1
done

echo "Available input methods:"
adb shell ime list -a -s

adb shell ime enable "$IME_COMPONENT"
adb shell ime set "$IME_COMPONENT"

# Hard-assert the IME registered — a silent no-op used to pass here.
adb shell dumpsys input_method | grep -q "$PKG" \
  || { echo "::error::CleverKeys IME not registered"; exit 1; }

# The focused window and app, and the input method manager's binding: printed around the full
# run so a red shard says whether windows took focus and which IME was bound.
focus_state() {
  echo "--- focus state ($1) ---"
  adb shell dumpsys window | tr -d '\r' | grep -E 'mCurrentFocus|mFocusedApp' | head -4 || true
  adb shell dumpsys input_method | tr -d '\r' \
    | grep -E 'mCurMethodId|mCurClient=|mCurFocusedWindow=|mHasMainConnection|mLastBindTime|mInputShown' | head -8 || true
}

# Launches an exported activity of the app and waits until the window manager gives it focus.
# On one API 34 shard of run 47194745260 no test window ever took focus: every IME test timed out
# with the service never created and every injected tap was lost (the field's caret never moved),
# while the other shards of the same image passed. The cause, seen by this probe in run
# 47205378791: a freshly booted image showing "Application Not Responding: …nexuslauncher", a
# system dialog that holds focus and swallows touches over every test window. That state is the
# emulator's, not a test's, so it is checked and cleared here, once, before any test runs.
probe_focus() {
  adb shell am start -W -n "$PKG/tribixbite.cleverkeys.SettingsActivity" >/dev/null 2>&1 || true
  for _ in $(seq 1 30); do
    if adb shell dumpsys window | tr -d '\r' | grep -E 'mCurrentFocus=' | grep -q "SettingsActivity"; then
      adb shell input keyevent KEYCODE_HOME
      adb shell am force-stop "$PKG"
      return 0
    fi
    sleep 1
  done
  return 1
}

# `adb shell` on API 21 predates exit-code propagation and has no `pidof`, so this check is
# vacuous there and real on 29/34. The instrumented verdict below is parsed host-side from
# the output stream, so it is accurate on every API level.
assert_alive() {
  adb shell pidof "$PKG" || { echo "::error::App process died"; exit 1; }
}

run_instrumentation() {
  local classes="$1"
  echo "Installing androidTest APK: ${TEST_APK_FILE:?TEST_APK_FILE not set}"
  adb install -r "$TEST_APK_FILE"
  local runner
  runner=$(adb shell pm list instrumentation | tr -d '\r' \
    | sed -n "s#^instrumentation:\([^ ]*\) (target=$PKG)\$#\1#p" | head -1)
  [ -n "$runner" ] || { echo "::error::no instrumentation registered for $PKG"; exit 1; }
  set +e
  adb shell am instrument -w -e class "$classes" -e disableAnalytics true "$runner" 2>&1 \
    | tee instrumentation.log
  set -e
  if grep -qE "FAILURES!!!|Process crashed|INSTRUMENTATION_ABORTED" instrumentation.log; then
    echo "::error::Instrumented tests failed"
    exit 1
  fi
  # `[1-9][0-9]*`, not `[0-9]+`: `OK (0 tests)` is what the runner prints when the `-e class`
  # filter matches NOTHING (renamed/moved/emptied class), and the old regex accepted it — a
  # false-green release gate (CK-150-028). A real run always reports at least one test.
  grep -qE "^OK \([1-9][0-9]* tests?\)" instrumentation.log \
    || { echo "::error::No OK line with a non-zero test count — the runner ran nothing or did not complete"; exit 1; }
}

case "$MODE" in
  a11y)
    adb shell settings put secure accessibility_enabled 1
    run_instrumentation "tribixbite.cleverkeys.a11y.KeyboardAccessibilityInstrumentedTest"
    echo "Accessibility node, action, hover-off, and touch-path assertions passed"
    ;;

  capture)
    mkdir -p screenshots
    adb shell am start -W -n "$PKG/tribixbite.cleverkeys.SettingsActivity"
    sleep 2
    assert_alive
    adb exec-out screencap -p > screenshots/settings-screen.png || true
    echo "Screenshot capture completed (artifact only; no baseline comparison claimed)"
    ;;

  gate)
    adb shell am start -W -n "$PKG/tribixbite.cleverkeys.SettingsActivity"
    sleep 2
    assert_alive
    # Best-effort screenshot — not a gate.
    adb exec-out screencap -p > settings-screenshot.png || true
    echo "Smoke test completed"

    # ── The instrumented gate ────────────────────────────────────────────────────────
    # A CURATED set, not the whole suite: the full 1,395-test run takes ~30 min on
    # emulator.wtf and would be slower and flakier here, and a gate that times out teaches
    # people to ignore it. These six pin invariants no pure test can reach — real assets
    # parsed on-device, a real ONNX session, real keyboard geometry. Full-suite runs stay a
    # deliberate ew-cli action.
    #
    # This list is PINNED by the pure test `CuratedInstrumentationListTest`: it parses the
    # assignment below and fails if the set drifts from its checked-in expectation or names a
    # class that no longer exists with a @Test. Changing the gate is therefore a deliberate
    # two-file edit (CK-150-028). Keep the value a single-line double-quoted literal.
    CLASSES="tribixbite.cleverkeys.swipe.CtcMultiLanguageInstrumentedTest,tribixbite.cleverkeys.GeometricSwipeOracleTest,tribixbite.cleverkeys.CrashGuardInstrumentedTest,tribixbite.cleverkeys.a11y.KeyboardAccessibilityInstrumentedTest,tribixbite.cleverkeys.backup.crypto.BackupPassphraseStoreInstrumentedTest,tribixbite.cleverkeys.swipe.CtcEmissionModelParityTest"
    run_instrumentation "$CLASSES"
    ;;

  full)
    # ── The full instrumented suite, one shard (repo health audit H8, 2026-12-02) ──────────
    # Replaces the emulator.wtf full runs (out of credits since 2026-11-25). Runs under the
    # AndroidX Test Orchestrator, as ew-cli's --use-orchestrator did: each test in its own
    # instrumentation process, so one crash or OOM cannot take the rest of the shard with it.
    #
    # The device is prepared the way the phone run that passes all of it is (T2, Saga,
    # 2026-12-03; docs/audit/2026-12-03-final-pre-tag-checklist.md §6). The first CI runs
    # (2026-12-02/03) skipped that and failed 38 tests, none of them an app bug:
    #  - The debug CleverKeys was left as the DEFAULT IME (the `ime set` above). The keyboard
    #    tests select it themselves and wait for it to bind; the orchestrator starts each test
    #    by killing the app process, which is the IME's process too, and `ime set` to the IME
    #    that is already the default changes nothing, so no new input connection was started:
    #    "timed out waiting for the keyboard (view=false … '<no connection>')". On the phone the
    #    default is another IME and the switch binds. CtcImportedPackInstrumentedTest says so
    #    directly: "test requires a distinct original IME". So the stock IME goes back here.
    #  - No clearPackageData: one test's stored custom words were read by the next
    #    (DictionaryDataSourceTest "stored custom words are unreadable"). The phone run clears
    #    the app's data before every test; with the stock IME as the default, clearing the
    #    CleverKeys data no longer resets the default IME.
    #  - Rotation not locked, the screen allowed to sleep and lock during a 30-minute shard, and
    #    the emulator's hardware keyboard hiding soft keyboards (show_ime_with_hard_keyboard).
    # Env: SHARD_COUNT / SHARD_INDEX (AndroidJUnitRunner numShards / shardIndex); optional
    # TEST_CLASS (a `-e class` filter, for a quick targeted dispatch).
    : "${SHARD_COUNT:?SHARD_COUNT not set}" "${SHARD_INDEX:?SHARD_INDEX not set}"
    STOCK_IME=$(adb shell ime list -a -s | tr -d '\r' | grep -v "^$PKG/" | head -1)
    [ -n "$STOCK_IME" ] || { echo "::error::no IME other than CleverKeys on this image"; exit 1; }
    echo "Default IME for the run: $STOCK_IME (CleverKeys stays enabled; tests select it)"
    adb shell ime set "$STOCK_IME"
    adb shell settings put secure show_ime_with_hard_keyboard 1
    adb shell settings put system accelerometer_rotation 0
    adb shell settings put system user_rotation 0
    adb shell settings put system screen_off_timeout 2147483647
    adb shell svc power stayon true
    adb shell locksettings set-disabled true || true
    adb shell input keyevent KEYCODE_WAKEUP
    adb shell wm dismiss-keyguard || true
    # Let the boot's broadcast storm (BOOT_COMPLETED to every package; GMS was still handling it
    # five seconds into the first test of run 47194745260) drain before the first test.
    timeout 180 adb shell am wait-for-broadcast-idle || echo "wait-for-broadcast-idle did not finish (continuing)"
    focus_state "before the focus probe"
    if ! probe_focus; then
      echo "::warning::no window took focus on the first try (a launcher ANR dialog on a fresh boot is the known case); dismissing, waking, unlocking and collapsing the shade"
      focus_state "focus probe failed"
      # An ANR dialog closes on Back ("Wait" is its default); a later HOME leaves the launcher.
      adb shell input keyevent KEYCODE_BACK
      adb shell input keyevent KEYCODE_WAKEUP
      adb shell wm dismiss-keyguard || true
      adb shell input keyevent KEYCODE_MENU
      adb shell cmd statusbar collapse || true
      adb shell input keyevent KEYCODE_HOME
      sleep 5
      probe_focus || { focus_state "focus probe failed twice"; echo "::error::this emulator gives no window focus; its test results would be meaningless"; exit 1; }
    fi
    focus_state "after the focus probe"
    # The whole shard's logcat, for diagnosing a failure after the emulator is gone.
    adb logcat -c || true
    adb logcat -v threadtime > logcat.txt 2>&1 &
    LOGCAT_PID=$!
    trap 'kill "$LOGCAT_PID" 2>/dev/null || true' EXIT
    # ORCH_URL/ORCH_SHA/SVC_URL/SVC_SHA: pinned, shared with scripts/device-suite.sh.
    . "$(dirname "$0")/test-runner-apks.sh"
    curl -fsSL -o orchestrator.apk "$ORCH_URL"
    curl -fsSL -o test-services.apk "$SVC_URL"
    echo "$ORCH_SHA  orchestrator.apk" | sha256sum -c -
    echo "$SVC_SHA  test-services.apk" | sha256sum -c -
    # --force-queryable as AGP installs them: without it package visibility hides the
    # orchestrator from the app process ("Cannot connect to OrchestratorService", OK (0 tests)).
    adb install --force-queryable orchestrator.apk
    adb install --force-queryable test-services.apk
    echo "Installing androidTest APK: ${TEST_APK_FILE:?TEST_APK_FILE not set}"
    adb install -r "$TEST_APK_FILE"
    TARGET_RUNNER=$(adb shell pm list instrumentation | tr -d '\r' \
      | sed -n "s#^instrumentation:\([^ ]*\) (target=$PKG)\$#\1#p" | head -1)
    [ -n "$TARGET_RUNNER" ] || { echo "::error::no instrumentation registered for $PKG"; exit 1; }
    # CtcOnnxLatencyBenchmarkTest needs the git-ignored ctc_bench encoders, which CI does not
    # have. VoiceInputInstrumentedTest runs: instrumented-full.yml fetches the tiny voice pack;
    # VoiceEngineDeviceBenchmark assume-skips unless `-e voiceBench 1`.
    NOT_CLASSES="tribixbite.cleverkeys.swipe.ctc.CtcOnnxLatencyBenchmarkTest"
    FILTER="-e notClass $NOT_CLASSES"
    [ -z "${TEST_CLASS:-}" ] || FILTER="-e class $TEST_CLASS"
    # MEM_HEAP_DUMP=1 (workflow input mem-heap-dump): the memory leak loops dump the heap at the end
    # of every loop, not only when one fails (ImeMemoryLeakInstrumentedTest, MemoryHeapDump).
    [ "${MEM_HEAP_DUMP:-0}" != "1" ] || FILTER="$FILTER -e memHeapDump 1"
    # Dumps go to the test services' output storage, which clearPackageData does not wipe; start
    # the shard with it empty so the artifact holds only this run's.
    adb shell rm -rf /sdcard/googletest/test_outputfiles/memory-heapdumps || true
    # The test services write that storage from their own process, which on API 30+ may not
    # create directories in shared storage without all-files access: run 48850624394 (API 34)
    # logged "Failed to create parent directory .../test_outputfiles/memory-heapdumps", and the
    # app-dir fallback is wiped by clearPackageData before the pull, so no dump was uploaded.
    # AGP grants this op when it installs the services; this script installs them itself.
    adb shell appops set androidx.test.services MANAGE_EXTERNAL_STORAGE allow || true
    adb shell mkdir -p /sdcard/googletest/test_outputfiles/memory-heapdumps || true
    set +e
    adb shell "CLASSPATH=\$(pm path androidx.test.services) app_process / \
      androidx.test.services.shellexecutor.ShellMain am instrument -w \
      -e targetInstrumentation $TARGET_RUNNER \
      -e clearPackageData true \
      -e numShards $SHARD_COUNT -e shardIndex $SHARD_INDEX \
      $FILTER -e disableAnalytics true \
      androidx.test.orchestrator/.AndroidTestOrchestrator" 2>&1 | tee instrumentation.log
    set -e
    focus_state "after the run"
    # Skips are invisible in the orchestrator's summary (it prints no skipped count); the tests
    # that can skip log "SKIPPED: <reason>", and the shared IME wait logs each re-request it made.
    echo "--- skipped tests (logcat) ---"
    grep -E 'SKIPPED:' logcat.txt | sed -E 's/^.*SKIPPED:/SKIPPED:/' | sort | uniq -c || true
    # The counterpart: tests that got past their assumptions log "RAN: <test> <input>"
    # (androidTest TestMarkers.kt). The voice tests (tiny pack from -PtestVoicePack) and the memory
    # tests (tribixbite.cleverkeys.memory.*) write one each, so this list says which of them did
    # their real work on this shard; their measurement lines follow ("MEM " / "VOICE_").
    echo "--- tests that ran past their assumptions (logcat RAN:) ---"
    grep -E ' RAN: ' logcat.txt | sed -E 's/^.* RAN: /RAN: /' | sort | uniq -c || true
    echo "--- memory and voice measurements (logcat) ---"
    grep -E ' (MEM[A-Z_]*|VOICE_[A-Z_]+|CTC_RELEASE) ' logcat.txt | sed -E 's/^[0-9-]+ [0-9:.]+ +[0-9]+ +[0-9]+ [A-Z] //' || true
    # Heap dumps of failed (or, with MEM_HEAP_DUMP=1, all) memory leak loops, gzipped on the device;
    # instrumented-full.yml uploads heapdumps/ as memory-heapdumps-api<N>-shard<i>. Analyse with
    # `python3 tools/hprof_retention.py heapdumps/<loop>.hprof.gz`.
    echo "--- memory heap dumps ---"
    mkdir -p heapdumps
    adb pull /sdcard/googletest/test_outputfiles/memory-heapdumps/. heapdumps/ >/dev/null 2>&1 || true
    ls -l heapdumps/ 2>/dev/null | tail -n +2 || true
    grep -E ' MEM_HEAPDUMP ' logcat.txt | sed -E 's/^.* MEM_HEAPDUMP /MEM_HEAPDUMP /' || true
    echo "--- keyboard re-requests (ImeTestSupport) ---"
    grep -cE 'ImeTestSupport.*re-requested once' logcat.txt || true
    # A test that ends with one of the app's tasks still holding an activity arms a delayed kill
    # that can take out the NEXT test's instrumentation process (2026-12-04; runs 47443644377,
    # 47454186502, 47460615620: "Test instrumentation process crashed" on clipboard tests, no
    # app exception anywhere). The orchestrator's clearPackageData removes the package's recent
    # tasks with killProcess=true; on API 34 a task that still has an activity record (the
    # finishing one, kept while its close transition runs) gets "Destroy timeout of remove-task"
    # one second later, and that kill looks processes up by package, not by the task's own pid.
    # The orchestrator starts the next test about a second after the clear, so when it is a few
    # ms early the fresh process dies before attaching ("Killing <pid> … : remove task", then
    # "failed to attach"). CleverKeysTestRunner removes the app's tasks before each instrumentation
    # ends, so none is left for the clear: this count must stay 0. The test APK's own tasks
    # (EmptyActivity, another uid) still time out harmlessly and are not counted.
    echo "--- app tasks left for clearPackageData (remove-task timeouts on $PKG) ---"
    LEFT_TASKS=$(grep -cE "Destroy timeout of remove-task, attempt to kill Task\{[^}]* A=[0-9]+:$PKG\}" logcat.txt || true)
    echo "$LEFT_TASKS"
    grep -E "Destroy timeout of remove-task, attempt to kill Task\{[^}]* A=[0-9]+:$PKG\}|: remove task$" logcat.txt || true
    if [ "${LEFT_TASKS:-0}" -gt 0 ]; then
      echo "::error::$LEFT_TASKS test(s) ended with an app task still open; the delayed remove-task kill can crash the next test's instrumentation process"
      exit 1
    fi
    if grep -qE "FAILURES!!!|Process crashed|INSTRUMENTATION_ABORTED|INSTRUMENTATION_FAILED" instrumentation.log; then
      echo "::error::Instrumented tests failed (shard $SHARD_INDEX of $SHARD_COUNT)"
      exit 1
    fi
    # Same non-zero rule as the gate: `OK (0 tests)` means the shard ran nothing. A targeted
    # dispatch (TEST_CLASS) of a few tests leaves some shards empty by design; it still needs
    # an OK line, i.e. a completed run.
    if [ -n "${TEST_CLASS:-}" ]; then
      grep -qE "^OK \([0-9]+ tests?\)" instrumentation.log \
        || { echo "::error::No OK line — the shard did not complete"; exit 1; }
    else
      grep -qE "^OK \([1-9][0-9]* tests?\)" instrumentation.log \
        || { echo "::error::No OK line with a non-zero test count — the shard ran nothing or did not complete"; exit 1; }
    fi
    ;;

  *)
    echo "::error::unknown mode '$MODE' (expected gate|capture|a11y|full)"
    exit 1
    ;;
esac
