#!/usr/bin/env bash
#
# memory-scripts-test.sh — runs scripts/memory-limiter-probe.sh and scripts/memory-suite.sh against
# scripts/testing/stub-adb (a fake phone) and checks what they print and what they leave behind:
# the probe's tolerance of a missing limiter, missing or refused cgroup files and an unreachable
# phone; memory-suite's limiter override in force during tier 4 and cleared and read back after
# every run, the kill phase's checks, its refusals, exit 3 when an override does not go away, exit 1
# when a run aborts or is interrupted, and both scripts (memory-suite.sh and device-suite.sh)
# stopping before any write when a setting they will restore reads back empty or as an error.
# Runs on CI (ci.yml "Device script tests"); needs bash, rg, awk, curl and sha256sum (the pinned
# test-runner APKs are fetched into ~/.cache/cleverkeys-test/test-runner-apks once).
#
#   bash scripts/testing/memory-scripts-test.sh
#
# Work files go to build/memory-scripts-test/. Exit status: 0 when every case passed.
set -u

repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
work="$repo/build/memory-scripts-test"
rm -rf "$work"
mkdir -p "$work/bin"
# `adb` on PATH = the stub, run by this bash (an env shebang does not resolve on every host).
printf '#!%s\nexec %q %q "$@"\n' "$BASH" "$BASH" "$repo/scripts/testing/stub-adb" > "$work/bin/adb"
chmod +x "$work/bin/adb"

# A fake /sys/fs/cgroup with the Pixel's UID cgroup (figures from plan §0, 2026-12-09).
make_fs() {
    local d="$work/fs/sys/fs/cgroup/apps/uid_10200"
    rm -rf "$work/fs"
    mkdir -p "$d/pid_4321"
    printf '708976640\n' > "$d/memory.current"
    printf '1004687360\n' > "$d/memory.peak"
    printf '4294967296\n' > "$d/memory.high"
    printf 'max\n' > "$d/memory.max"
    printf '0\n' > "$d/memory.swap.current"
    printf 'max\n' > "$d/memory.swap.max"
    printf 'anon 98566144\nfile 610271232\nkernel 12000000\nshmem 4096\nfile_mapped 1000\nsock 0\n' > "$d/memory.stat"
    printf 'low 0\nhigh 0\nmax 0\noom 0\noom_kill 0\noom_group_kill 0\n' > "$d/memory.events"
    printf '600000000\n' > "$d/pid_4321/memory.current"
}

passed=0
failed=0
# check <case> <output> <expected substring>...
check() {
    local name="$1" output="$2"; shift 2
    local want
    for want in "$@"; do
        if [[ "$output" == *"$want"* ]]; then
            passed=$((passed + 1))
        else
            failed=$((failed + 1))
            echo "FAIL [$name]: expected '$want' in:"
            sed 's/^/    | /' <<<"$output" | tail -15
        fi
    done
}
probe() { PATH="$work/bin:$PATH" STUB_FS="$work/fs" STUB_LOG="$work/adb.log" bash "$repo/scripts/memory-limiter-probe.sh" "$@" 2>&1; }

make_fs
out="$(STUB_MODE=pixel probe 10.0.0.1:5555)"; rc=$?
check pixel "$out" "limiter:    available; status version 2" "not-visible: mem=4096MB" \
    "uid 10200 pid 4321 curProcState=7" "current   676.1 MiB   peak 958.1 MiB   high 4096.0 MiB   max max" \
    "counted   94.0 MiB (anon + shmem + swap), 2.3 % of memory.high" "events    high=0 max=0 oom=0 oom_kill=0" \
    "TOTAL PSS 200.8 MiB, Graphics 92.8 MiB" "reason=17 (MEMORY_LIMITER) description=MemoryLimiter:AnonSwap"
check pixel-exit "rc=$rc" "rc=0"
# Read-only: no command that changes anything reached the phone.
check pixel-read-only "$(rg -c 'memory-limiter manual|settings put|am force-stop|pm clear|reboot|kill' "$work/adb.log" || echo 0)" "0"

out="$(STUB_MODE=old probe 10.0.0.2:5555 --pkg tribixbite.cleverkeys.debug --out "$work/old.txt")"; rc=$?
check old "$out" "limiter:    absent; status version n/a" "package:    tribixbite.cleverkeys.debug" \
    "(no memory.* files: the cgroup v2 memory controller is not on here)" "counted   n/a" "last exit:  none recorded"
check old-exit "rc=$rc" "rc=0"
check old-out-file "$(cat "$work/old.txt" 2>/dev/null)" "--- SUMMARY ---"

# Files present but refused (chmod 000) read as n/a, not as an error. Root ignores the mode bits.
make_fs
chmod 000 "$work/fs/sys/fs/cgroup/apps/uid_10200/memory.stat" "$work/fs/sys/fs/cgroup/apps/uid_10200/memory.peak"
if [ -r "$work/fs/sys/fs/cgroup/apps/uid_10200/memory.stat" ]; then
    echo "SKIP [denied]: running as root, chmod 000 does not refuse reads"
else
    out="$(STUB_MODE=pixel probe 10.0.0.1:5555)"
    check denied "$out" "memory.peak            <denied>" "peak n/a" "anon      n/a" "counted   n/a"
fi
chmod 644 "$work/fs/sys/fs/cgroup/apps/uid_10200/memory.stat" "$work/fs/sys/fs/cgroup/apps/uid_10200/memory.peak"

out="$(STUB_MODE=offline probe 10.0.0.3:5555)"; rc=$?
check offline "$out rc=$rc" "no adb connection to 10.0.0.3:5555" "rc=1"

out="$(probe)"; rc=$?
check usage "$out rc=$rc" "usage: memory-limiter-probe.sh" "rc=2"

# ── memory-suite.sh against the stateful fake phone ─────────────────────────────────────────
# A fake device-suite.sh: records its arguments and the UID cgroup's memory.high while it "runs"
# (so the test sees whether the tier-4 override was in force), writes a summary like the real one.
cat > "$work/fake-device-suite.sh" <<'FAKE'
out=
args="$*"
while [ $# -gt 0 ]; do case "$1" in --out) out="$2"; shift 2 ;; *) shift ;; esac; done
mkdir -p "$out"
echo "$args" >> "$STUB_STATE/device-suite-calls"
cat "$STUB_FS/sys/fs/cgroup/apps/uid_10200/memory.high" >> "$STUB_STATE/device-suite-high"
printf 'Pixel_8_Pro API 37\nOK (14 tests)\n--- ran past their assumptions (logcat RAN:) ---\n      1 RAN: MemoryBudgetInstrumentedTest#hiddenEnglish venue=phone\n' > "$out/summary.txt"
# FAKE_SUITE_SIGNAL=TERM: interrupt memory-suite.sh (the parent) while the classes "run".
[ -n "${FAKE_SUITE_SIGNAL:-}" ] && kill -"$FAKE_SUITE_SIGNAL" "$PPID"
exit "${FAKE_SUITE_RC:-0}"
FAKE
mkdir -p "$work/apk/debug" "$work/apk/androidTest/debug"
: > "$work/apk/debug/CleverKeys-debug-arm64-v8a.apk"
: > "$work/apk/androidTest/debug/CleverKeys-debug-androidTest.apk"

# A fresh phone state: the stock keyboard is the default, nothing of ours installed.
new_state() {
    rm -rf "$work/state"
    mkdir -p "$work/state/settings"
    printf 'com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME' > "$work/state/settings/secure.default_input_method"
    printf 'com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME:tribixbite.cleverkeys/.CleverKeysService;123' > "$work/state/settings/secure.enabled_input_methods"
    make_fs
}
suite() {
    PATH="$work/bin:$PATH" STUB_FS="$work/fs" STUB_STATE="$work/state" STUB_LOG="$work/adb.log" \
        DEVICE_SUITE="$work/fake-device-suite.sh" KILL_RECORD_WAIT_S=1 ADB_PORT=5038 \
        bash "$repo/scripts/memory-suite.sh" --apk-dir "$work/apk" "$@" 2>&1
}
high_file="$work/fs/sys/fs/cgroup/apps/uid_10200/memory.high"

new_state
out="$(STUB_MODE=pixel suite 10.0.0.1 --out "$work/run-pixel")"; rc=$?
check suite-pixel "$out rc=$rc" "rc=0" "limiter status version 2" "instrumented: OK (14 tests)" "tier4: OK (14 tests)" \
    "tier4: memory.events max 0 -> 0, oom_kill 0 -> 0" "restore: limiter overrides cleared and read back" "all phases passed or skipped"
check suite-pixel-nested "$(cat "$work/state/device-suite-calls")" "--nested --no-install --keep-data"
check suite-pixel-override-in-force "$(tr '\n' ' ' < "$work/state/device-suite-high")" "4294967296 966367641"
check suite-pixel-kill "$(cat "$work/run-pixel/kill.txt")" "keyboard process before: 4321" "process 4321 gone: yes" \
    "keyboard process after: 4400" "reason=17 (MEMORY_LIMITER)" "app's own record:" "memory limiter (reason 17)"
check suite-pixel-restored "$(cat "$high_file") overrides=$(ls "$work/state/overrides" 2>/dev/null | wc -l) installed=$(ls "$work/state/installed" 2>/dev/null | wc -l)" \
    "4294967296 overrides=0 installed=0"
check suite-pixel-ime "$(cat "$work/state/settings/secure.default_input_method")" "com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME"
check suite-pixel-rows "$(cat "$work/state/sharing.md")" "| OUT | CleverKeys (agent, scripts/memory-suite.sh)" "| IN | CleverKeys (agent, scripts/memory-suite.sh)"
check suite-pixel-never "$(rg -c 'reboot|pm clear|clearPackageData|stop; start' "$work/adb.log" || echo 0)" "0"

# An override the phone does not drop: the run must say so and exit 3.
new_state
out="$(STUB_MODE=pixel STUB_STICKY_OVERRIDE=1 suite 10.0.0.1 --phases tier4 --out "$work/run-sticky")"; rc=$?
check suite-sticky "$out rc=$rc" "NOT RESTORED" "limiter status still names" "memory.high 4294967296 -> 966367641" "rc=3"

# A failing memory class fails the run (exit 1) and still restores.
new_state
out="$(STUB_MODE=pixel FAKE_SUITE_RC=1 suite 10.0.0.1 --phases instrumented --out "$work/run-red")"; rc=$?
check suite-red "$out rc=$rc" "FAIL: instrumented memory classes" "restore: limiter overrides cleared" "rc=1"

# No limiter: tier4 and kill are skipped, not failed.
new_state
out="$(STUB_MODE=old suite 10.0.0.2 --phases tier4,kill --out "$work/run-old")"; rc=$?
check suite-old "$out rc=$rc" "tier4: SKIPPED: no memory limiter (status version none; needs Android 17)" \
    "kill: SKIPPED: no memory limiter" "rc=0"

# An abort after the phone is checked out (here: no APKs) restores, says so in the IN row, and
# exits 1 (audit 2026-12-18 finding 2: it exited 0). A later --apk-dir overrides suite()'s.
new_state
mkdir -p "$work/no-apk"
out="$(STUB_MODE=pixel suite 10.0.0.1 --phases instrumented --apk-dir "$work/no-apk" --out "$work/run-abort")"; rc=$?
check suite-abort "$out rc=$rc" "no debug arm64 + androidTest APKs" "restore: limiter overrides cleared" "rc=1"
check suite-abort-row "$(tail -1 "$work/state/sharing.md")" "| IN | CleverKeys (agent, scripts/memory-suite.sh)" "ABORTED: no debug arm64"

# An interrupt while the classes run: exit 1 and restored. Needs signals delivered to this shell's
# children; a Claude Code Bash tool child has nearly all of them blocked, so there it is skipped.
if ( trap 'exit 7' USR1; kill -USR1 "$BASHPID"; sleep 0.2; exit 0 ); [ $? -eq 7 ]; then
    new_state
    out="$(STUB_MODE=pixel FAKE_SUITE_SIGNAL=TERM suite 10.0.0.1 --phases instrumented --out "$work/run-term")"; rc=$?
    check suite-interrupt "$out rc=$rc" "interrupted (SIGTERM)" "restore: limiter overrides cleared" "rc=1"
    check suite-interrupt-restored "installed=$(ls "$work/state/installed" 2>/dev/null | wc -l)" "installed=0"
else
    echo "SKIP [suite-interrupt]: signals are blocked in this process (run outside a sandboxed tool shell)"
fi

# A setting read that failed (adb error text) or came back empty stops the run before anything on
# the phone changes: no OUT row, no install, no settings write (audit 2026-12-18 finding 8).
# writes <adb log>: the calls that would change the phone.
writes() { rg -c 'settings put|settings delete|ime set|ime enable| install | push |memory-limiter manual' "$1" || echo 0; }
# Each case: the stub's fault switch | its key | the message expected.
for bad in "BAD_READ|secure.enabled_input_methods|secure enabled_input_methods: 'error: closed'" \
           "BAD_READ|secure.default_input_method|secure default_input_method: 'error: closed'" \
           "EMPTY_READ|global.verifier_verify_adb_installs|global verifier_verify_adb_installs: ''"; do
    IFS='|' read -r kind key want <<<"$bad"
    new_state
    : > "$work/adb.log"
    out="$(export "STUB_$kind=$key"; STUB_MODE=pixel suite 10.0.0.1 --phases instrumented --out "$work/run-badread")"; rc=$?
    check "suite-$kind-$key" "$out rc=$rc writes=$(writes "$work/adb.log") sharing=$( [ -f "$work/state/sharing.md" ] && echo yes || echo none)" \
        "unreadable or unexpected setting $want" "rc=1" "writes=0" "sharing=none"
done

# device-suite.sh: the same rule for its six recorded settings (it reads them without stderr, so a
# failed read is empty there).
new_state
: > "$work/adb.log"
out="$(PATH="$work/bin:$PATH" STUB_MODE=pixel STUB_EMPTY_READ=system.user_rotation STUB_STATE="$work/state" \
    STUB_FS="$work/fs" STUB_LOG="$work/adb.log" ADB_PORT=5038 \
    bash "$repo/scripts/device-suite.sh" 10.0.0.1 --apk-dir "$work/apk" --out "$work/ds-badread" 2>&1)"; rc=$?
check device-suite-empty-read "$out rc=$rc writes=$(writes "$work/adb.log") sharing=$( [ -f "$work/state/sharing.md" ] && echo yes || echo none)" \
    "unreadable or unexpected setting system user_rotation: ''" "rc=1" "writes=0" "sharing=none"

# Refusals leave the phone untouched (no OUT row).
new_state
out="$(STUB_MODE=pixel STUB_LOCKED=1 suite 10.0.0.1 --phases tier4 --out "$work/run-locked")"; rc=$?
check suite-locked "$out rc=$rc sharing=$( [ -f "$work/state/sharing.md" ] && echo yes || echo none)" "lock screen" "rc=1" "sharing=none"
new_state
printf '| OUT | another agent | 2026-12-10 |\n' > "$work/state/sharing.md"
out="$(STUB_MODE=pixel suite 10.0.0.1 --phases kill --out "$work/run-busy")"; rc=$?
check suite-busy "$out rc=$rc rows=$(wc -l < "$work/state/sharing.md")" "checked out by another agent" "rc=1" "rows=1"

# The read-only probe phase alone checks nothing out.
new_state
out="$(STUB_MODE=pixel suite 10.0.0.1 --phases probe --out "$work/run-probe")"; rc=$?
check suite-probe-only "$out rc=$rc sharing=$( [ -f "$work/state/sharing.md" ] && echo yes || echo none)" "probe only:" "rc=0" "sharing=none"

echo "memory-scripts-test: $passed passed, $failed failed"
[ "$failed" -eq 0 ]
