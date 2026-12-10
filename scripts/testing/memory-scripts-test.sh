#!/usr/bin/env bash
#
# memory-scripts-test.sh — runs scripts/memory-limiter-probe.sh against scripts/testing/stub-adb
# (a fake phone) in each of its modes and checks the summary, so the probe's tolerance of a missing
# limiter, missing or refused cgroup files and an unreachable phone is shown without a device.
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

echo "memory-scripts-test: $passed passed, $failed failed"
[ "$failed" -eq 0 ]
