#!/data/data/com.termux/files/usr/bin/bash
#
# memory-suite.sh — the Android 17 memory suite on ONE LAN test phone: the limiter probe, the
# instrumented memory classes, the 4 GB tier emulated with the memory limiter (A6) and a forced
# limiter kill with recovery checks (D3). Plan: docs/plans/2026-12-09-android17-memory-limits-test-plan.md
# §3.1 A6, §3.4 D3, §3.8, top-10 item 9. Procedure: docs/specs/testing-procedure.md §6.2.
#
#   scripts/memory-suite.sh <serial> [--phases probe,instrumented,tier4,kill] [--apk-dir DIR] [--out DIR]
#
#   <serial>   the phone, `ip` or `ip:port` (port 5555 when omitted); ADB_PORT (default 5038, the
#              second adb server of memory/todo.md "Test phones") selects the adb server
#   --phases   a comma list, run in this order whatever order it is given in (default: all four):
#      probe         scripts/memory-limiter-probe.sh before and after (read-only)
#      instrumented  the memory classes through scripts/device-suite.sh, limiter untouched
#      tier4         A6: `am memory-limiter manual -u <uid> 1024MB` on the debug app's UID (the
#                    4 GB tier's not-visible limit), then the memory classes again; passes when no
#                    test failed, the UID cgroup's memory.events `max` and `oom_kill` did not rise,
#                    and no new limiter or low-memory exit record appeared. Reports memory.peak
#                    against the A6.tier4 row of memory-budgets.tsv (a warning: memory.peak cannot
#                    be reset and counts page cache)
#      kill          D3: the debug CleverKeys made the keyboard, its process limited with
#                    `am memory-limiter manual <pid> 30MB` (the docs' own example) until it dies;
#                    then: the exit record says MEMORY_LIMITER (or OTHER + MemoryLimiter on 17.0/17.1),
#                    the keyboard process comes back, the app's own `CleverKeys/Memory` line names the
#                    limiter, and the clipboard database is still there
#   Builds it needs: the debug + androidTest APKs with the voice pack,
#     bash scripts/fetch-test-voice-pack.sh &&
#     scripts/gradle-guard.sh assembleDebug assembleDebugAndroidTest -PtestVoicePack
#
# What it never does: reboot, clear any app's data (the instrumented runs keep data: device-suite
# --keep-data), touch the release app, or leave a limiter override behind. tier4 and kill need an
# enabled limiter whose `manual` takes a size in MB: status version 2 (17 QPR2), or version 1 when
# the phone's own `am help` documents the MB/GB suffix (the Pixel 8 Pro's 17.0 build does; the
# android-17.0.0_r1 source took a percentage instead). Version 1 sets soft limits only
# (memory.high + memory.swap.max, no memory.max) and kills ~30 s after the AnonSwap notice, so its
# kill phase waits longer. On any other phone the phases are skipped and say why.
#
# Safety frame (as device-suite.sh): refuses this host, a phone on its lock screen and a phone
# another agent has checked out; writes OUT/IN rows to /sdcard/agent-sharing.md; installs the
# debug app, androidTest and the pinned test runner only if absent and removes what it added; on
# ANY exit (trap) clears every limiter override it set (`manual -u <uid> none`, `manual <pid>
# none`), restores the default and enabled IMEs and Play Protect's adb check, and READS BACK the
# limiter status, the UID cgroup's memory.high/max and the settings: a difference is printed and
# the exit status is 3.
#
# Output: build/memory-runs/<model>-<ip>-<time>/ (probe-*.txt, instrumented/, tier4/, kill.txt,
# summary.txt). Exit status: 0 all phases passed or skipped, 1 a phase failed or the run aborted
# (a refused precondition, an unreadable setting, a failed install, SIGINT/SIGTERM/SIGHUP), 2 usage,
# 3 not restored (wins over 1: the phone needs a hand fix).
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(dirname "$SCRIPT_DIR")"
. "$REPO_DIR/.github/scripts/test-runner-apks.sh"

PKG=tribixbite.cleverkeys.debug
TEST_PKG=tribixbite.cleverkeys.debug.test
ORCH_PKG=androidx.test.orchestrator
SVC_PKG=androidx.test.services
IME_COMPONENT="$PKG/tribixbite.cleverkeys.CleverKeysService"
export ADB_PORT="${ADB_PORT:-5038}"
MEMORY_CLASSES="tribixbite.cleverkeys.memory.MemoryBudgetInstrumentedTest,tribixbite.cleverkeys.memory.ImeMemoryLeakInstrumentedTest,tribixbite.cleverkeys.memory.CtcSessionReleaseInstrumentedTest,tribixbite.cleverkeys.stt.VoiceEngineReleaseInstrumentedTest"
TIER4_LIMIT=1024MB
KILL_LIMIT=30MB
BUDGETS="$REPO_DIR/src/androidTest/assets/memory-budgets.tsv"
# Overridable for scripts/testing/memory-scripts-test.sh, which runs this against a fake phone.
DEVICE_SUITE="${DEVICE_SUITE:-$SCRIPT_DIR/device-suite.sh}"

usage() { echo "usage: memory-suite.sh <serial> [--phases probe,instrumented,tier4,kill] [--apk-dir DIR] [--out DIR]" >&2; exit 2; }
serial=
phases="probe,instrumented,tier4,kill"
apk_dir="$REPO_DIR/build/outputs/apk"
out=
while [ $# -gt 0 ]; do
    case "$1" in
        --phases) [ $# -ge 2 ] || usage; phases="$2"; shift 2 ;;
        --apk-dir) [ $# -ge 2 ] || usage; apk_dir="$2"; shift 2 ;;
        --out) [ $# -ge 2 ] || usage; out="$2"; shift 2 ;;
        -h|--help) awk 'NR>2 && /^#/ {sub(/^# ?/, ""); print; next} NR>2 {exit}' "$0"; exit 0 ;;
        -*) echo "memory-suite: unknown option $1" >&2; usage ;;
        *) [ -z "$serial" ] || usage; serial="$1"; shift ;;
    esac
done
[ -n "$serial" ] || usage
case "$serial" in *:*) ;; *) serial="$serial:5555" ;; esac
ip="${serial%%:*}"
want() { [[ ",$phases," == *",$1,"* ]]; }
for p in ${phases//,/ }; do case "$p" in probe|instrumented|tier4|kill) ;; *) echo "memory-suite: unknown phase $p" >&2; usage ;; esac; done

adb_() { adb -P "$ADB_PORT" -s "$serial" "$@"; }
sh_() { adb_ shell "$@" 2>&1 | tr -d '\r'; }
log() { echo "memory-suite[$ip]: $*"; }
# Aborts with exit 1. Sets `failed` and `result` too, so the EXIT trap's restore() reports the abort
# in its IN row and exits non-zero even if the exit status were lost on the way (audit 2026-12-18
# finding 2: restore() ended with `exit "$failed"`, and every abort after the trap exited 0).
failed=0
result="not run"
die() { failed=1; result="ABORTED: $*"; echo "memory-suite[$ip]: $*" >&2; exit 1; }
# A signal ends the run through die: exit 1, and once the phone is checked out the EXIT trap
# restores. Without these traps restore() saw $? = 0 after SIGTERM and SIGHUP (bash 5.3, checked
# 2026-12-18) and its own `exit` decided the status.
for sig in INT TERM HUP; do trap "die 'interrupted (SIG$sig)'" "$sig"; done
# `grep` is a wrapped shell function on this box: rg, and no early-closing pipes under pipefail.
has() { [[ "$1" == *"$2"* ]]; }
now() { date '+%Y-%m-%d %H:%M %Z'; }
# Restores setting $2 of namespace $1 to $3 ("null" = it was unset). Single-quoted for the
# PHONE's shell: enabled_input_methods holds `;` (device-suite.sh's put(), Note10+ 2026-12-03).
# An empty $3 is refused, never read as "unset": valid_setting() keeps one from being recorded.
put() {
    case "$3" in
        "") echo "memory-suite[$ip]: cannot restore $2: no recorded value" >&2; return 1 ;;
        *"'"*) echo "memory-suite[$ip]: cannot restore $2 safely: $3" >&2; return 1 ;;
    esac
    if [ "$3" = null ]; then sh_ settings delete "$1" "$2" >/dev/null
    else sh_ "settings put $1 $2 '$3'" >/dev/null; fi
}
# Whether $2 is a plausible `settings get` answer for the kind $1 (audit 2026-12-18 finding 8).
# sh_ merges stderr, so a failed read records adb's error text ("error: closed"), and an empty read
# would be restored as "delete the key": either would then be written back to the phone on exit.
# `settings get` prints `null` for an unset key, so null passes; empty never does.
#   component  default_input_method: null or pkg/cls
#   imes       enabled_input_methods: `:`-separated pkg/cls[;subtype] ids, at least one `/`
#   number     null or an integer
# Same rule as device-suite.sh's valid_setting(); keep the two in step.
# The patterns live in variables: unquoted in [[ =~ ]], `;` and `$` would need escapes that also
# put a backslash into the bracket expression.
RE_COMPONENT='^[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+$'
RE_IMES='^[A-Za-z0-9_.$/:;-]+$'
RE_NUMBER='^(null|-?[0-9]+)$'
valid_setting() {
    case "$1" in
        component) [[ "$2" == null || "$2" =~ $RE_COMPONENT ]] ;;
        imes) [[ "$2" == */* && "$2" =~ $RE_IMES ]] ;;
        number) [[ "$2" =~ $RE_NUMBER ]] ;;
        *) return 1 ;;
    esac
}

# ── Preconditions: nothing on the phone changes before these pass ───────────────────────────
adb -P "$ADB_PORT" connect "$serial" >/dev/null 2>&1 || true
[ "$(sh_ echo ok)" = ok ] || die "no adb connection to $serial on server port $ADB_PORT"
[ "$(sh_ cat /proc/sys/kernel/random/boot_id)" != "$(cat /proc/sys/kernel/random/boot_id 2>/dev/null)" ] \
    || die "$serial is THIS host phone: never test on it"
needs_phone_ui=0
want instrumented || want tier4 || want kill && needs_phone_ui=1
if [ "$needs_phone_ui" -eq 1 ]; then
    has "$(sh_ dumpsys window)" 'isKeyguardShowing=true' \
        && die "the phone is on its lock screen: ask the user to unlock it (never enter a PIN)"
fi
last_row="$(sh_ tail -1 /sdcard/agent-sharing.md 2>/dev/null)"
case "$last_row" in "| OUT |"*) die "checked out by another agent: $last_row" ;; esac

model="$(sh_ getprop ro.product.model | tr ' ' '_')"
sdk="$(sh_ getprop ro.build.version.sdk)"
# A fresh run directory under $1 named $2: plain `mkdir` (no -p) is atomic, so two runs started
# in the same minute (or at once, e.g. two phones from one loop) get "<name>", "<name>-2", ...
# instead of sharing one directory and overwriting each other's logs (Tab S11, 2026-12-14).
new_run_dir() {
    local parent="$1" name="$2" dir n=1
    mkdir -p "$parent"
    dir="$parent/$name"
    until mkdir "$dir" 2>/dev/null; do
        n=$((n + 1)); dir="$parent/$name-$n"
        [ "$n" -le 99 ] || { echo "new_run_dir: no free name for $parent/$name" >&2; return 1; }
    done
    printf '%s\n' "$dir"
}
if [ -n "$out" ]; then
    mkdir -p "$out"
else
    out="$(new_run_dir "$REPO_DIR/build/memory-runs" "${model}-${ip}-$(date +%Y%m%d-%H%M)")" || exit 1
fi
commit="$(git -C "$REPO_DIR" rev-parse --short HEAD 2>/dev/null || echo unknown)"
summary="$out/summary.txt"
: > "$summary"
note() { echo "$*" | tee -a "$summary"; }
note "memory-suite: $model (API $sdk) $serial at $commit, phases $phases, output $out"

limiter_version="$(sh_ am memory-limiter status version)"
[[ "$limiter_version" =~ ^[0-9]+$ ]] || limiter_version=none
# Whether tier4/kill can run, and why not. Version 1 qualifies only when the phone documents the
# MB form of `manual` (r1 took a percentage: "Set a 10% limit for PID 1234"); a 30MB/1024MB
# argument to a percentage parser would set the wrong limit, so the help text is the gate.
limiter_ok=0
limiter_why=""
limiter_manual_help="$(sh_ am help 2>/dev/null | awk '/memory-limiter <SUBCOMMAND>/ { on = 1 } on && /^  [a-z]/ && !/memory-limiter/ { on = 0 } on')"
limiter_enabled_line="$(sh_ am memory-limiter status 2>/dev/null | rg -m1 '^\s*enabled\s')"
case "$limiter_version" in
    2) limiter_ok=1 ;;
    1)
        if ! has "$limiter_enabled_line" 'limits=true'; then
            limiter_why="status version 1 but limits are off (${limiter_enabled_line:-no 'enabled' line})"
        elif has "$limiter_manual_help" 'suffixed with MB'; then
            limiter_ok=1
        else
            limiter_why="status version 1 and \`am help\` does not document the MB form of manual (r1 semantics: a percentage)"
        fi ;;
    0) limiter_why="status version 0: the limiter is disabled" ;;
    *) limiter_why="no memory limiter (status version $limiter_version; needs Android 17)" ;;
esac
# Version 1 kills ~30 s after its AnonSwap notice; version 2 enforces memory.max at once.
KILL_WAIT_S="${KILL_WAIT_S:-$([ "$limiter_version" = 1 ] && echo 120 || echo 60)}"

fail() { failed=1; note "FAIL: $*"; }
unverified=""   # phases that ran but could not show they tested what they claim


# ── probe (read-only) ───────────────────────────────────────────────────────────────────────
run_probe() { # $1 label
    bash "$SCRIPT_DIR/memory-limiter-probe.sh" "$serial" --pkg "$PKG" --out "$out/probe-$1.txt" >/dev/null 2>&1
    note "probe $1: $(sed -n '/--- SUMMARY ---/,$p' "$out/probe-$1.txt" | rg '^(limiter:|  current |  counted |  events |last exit:)' | tr -s ' ' | tr '\n' '|')"
}

# Nothing below needs the phone checked out when only the read-only probe runs.
if [ "$needs_phone_ui" -eq 0 ]; then
    run_probe only
    exit 0
fi

# ── Check out the phone and record what will be restored ───────────────────────────────────
sharing_row() { # $1 row text; pushed as a file so no quoting reaches the phone's shell
    local tmp="$out/.row"; printf '%s\n' "$1" > "$tmp"
    adb_ push "$tmp" /data/local/tmp/ck-sharing-row >/dev/null \
        && sh_ 'cat /data/local/tmp/ck-sharing-row >> /sdcard/agent-sharing.md; rm /data/local/tmp/ck-sharing-row' >/dev/null
    rm -f "$tmp"
}
orig_ime="$(sh_ settings get secure default_input_method)"
orig_enabled="$(sh_ settings get secure enabled_input_methods)"
orig_verifier="$(sh_ settings get global verifier_verify_adb_installs)"
orig_status="$(sh_ am memory-limiter status)"
# Nothing on the phone has changed yet (the OUT row below is the first write): a bad read stops here.
valid_setting component "$orig_ime" || die "unreadable or unexpected setting secure default_input_method: '$orig_ime'; nothing was changed"
valid_setting imes "$orig_enabled" || die "unreadable or unexpected setting secure enabled_input_methods: '$orig_enabled'; nothing was changed"
valid_setting number "$orig_verifier" || die "unreadable or unexpected setting global verifier_verify_adb_installs: '$orig_verifier'; nothing was changed"
[ "$orig_ime" != "$IME_COMPONENT" ] || die "the DEBUG CleverKeys is the default IME: set the phone's own keyboard back by hand first"
preinstalled=()
for p in "$PKG" "$TEST_PKG" "$ORCH_PKG" "$SVC_PKG"; do
    has "$(sh_ pm path "$p")" 'package:' && preinstalled+=("$p")
done
printf 'ime=%s\nenabled=%s\nverifier=%s\npreinstalled=%s\nlimiter_version=%s\n--- am memory-limiter status ---\n%s\n' \
    "$orig_ime" "$orig_enabled" "$orig_verifier" "${preinstalled[*]:-}" "$limiter_version" "$orig_status" > "$out/state-before.txt"
sharing_row "| OUT | CleverKeys (agent, scripts/memory-suite.sh): memory suite ($phases) at $commit; installs the DEBUG app + androidTest + test runner (removed after unless already present), may set a memory-limiter override on the debug app only (cleared on exit), may make the debug CleverKeys the keyboard for the kill phase (restored); never reboots or clears data | $(now) | default IME $orig_ime |"

uid=
uid_cg=
cg_high_before=
cg_max_before=
overridden_pids=()
uid_override=0

# The UID cgroup's single-value file $1, or empty when it cannot be read.
cg_read() { [ -n "$uid_cg" ] || return 0; local v; v="$(sh_ cat "$uid_cg/$1")"; [[ "$v" =~ ^([0-9]+|max)$ ]] && echo "$v"; }
# A memory.events counter of the UID cgroup, or empty.
cg_event() { [ -n "$uid_cg" ] || return 0; sh_ cat "$uid_cg/memory.events" | awk -v k="$1" '$1 == k { print $2 }'; }
# The newest exit record's timestamp line of the debug app (empty when none).
newest_exit() { sh_ dumpsys activity exit-info "$PKG" | rg -o -m1 'timestamp=[0-9-]+ [0-9:.]+' | head -1; }
# Exit records newer than the timestamp $1 (all when $1 is empty), one per line.
exits_since() {
    sh_ dumpsys activity exit-info "$PKG" | awk -v since="$1" '
        /ApplicationExitInfo #[0-9]+:/ { if (r != "") print r; r = ""; inrec = 1; next }
        !inrec { next }
        /timestamp=/ { t = $0; sub(/^.*timestamp=/, "", t); t = substr(t, 1, 23); if (since != "" && t <= since) { stop = 1 } }
        stop { exit }
        /^ +[a-z]/ { gsub(/^ +/, " "); r = r $0 }
        END { if (r != "" && !stop) print r }'
}

restore() {
    # First line: the status the script is exiting with (die's 1, a signal trap's 1, or the end of
    # the script's `exit "$failed"`); restore must not replace a failure with 0.
    local rc=$?
    set +e
    # Restoring is what protects the phone: a second Ctrl-C must not cut it short. Ignored
    # dispositions are inherited by the adb children too.
    trap '' INT TERM HUP
    local diffs=""
    [ -n "${LOGCAT_PID:-}" ] && kill -KILL "$LOGCAT_PID" 2>/dev/null
    [ -n "${HIGH_SAMPLER_PID:-}" ] && kill -KILL "$HIGH_SAMPLER_PID" 2>/dev/null
    # 1. Every limiter override this run set, then read the limiter back.
    if [ "$uid_override" -eq 1 ] && [ -n "$uid" ]; then sh_ am memory-limiter manual -u "$uid" none >/dev/null; fi
    for p in "${overridden_pids[@]:-}"; do [ -n "$p" ] && sh_ am memory-limiter manual "$p" none >/dev/null; done
    if [ "$limiter_version" != none ]; then
        local after_status; after_status="$(sh_ am memory-limiter status)"
        printf '%s\n' "$after_status" > "$out/limiter-status-after.txt"
        if [ "$after_status" != "$orig_status" ]; then
            # Usage figures may change between two reads; an override is a line naming our uid or pids.
            local leftover=""
            for id in "$uid" "${overridden_pids[@]:-}"; do
                [ -n "$id" ] && has "$after_status" "$id" && ! has "$orig_status" "$id" && leftover="$leftover $id"
            done
            [ -z "$leftover" ] || diffs="$diffs limiter status still names$leftover;"
        fi
        if [ -n "$uid_cg" ]; then
            local h m; h="$(cg_read memory.high)"; m="$(cg_read memory.max)"
            [ -z "$cg_high_before" ] || [ "$h" = "$cg_high_before" ] || diffs="$diffs memory.high $cg_high_before -> $h;"
            [ -z "$cg_max_before" ] || [ "$m" = "$cg_max_before" ] || diffs="$diffs memory.max $cg_max_before -> $m;"
        fi
    fi
    # 2. IMEs and the install check, read back.
    put secure enabled_input_methods "$orig_enabled"
    [ -n "$orig_ime" ] && [ "$orig_ime" != null ] && sh_ ime set "$orig_ime" >/dev/null
    put global verifier_verify_adb_installs "$orig_verifier"
    [ "$(sh_ settings get secure default_input_method)" = "$orig_ime" ] || diffs="$diffs default IME not $orig_ime;"
    [ "$(sh_ settings get secure enabled_input_methods)" = "$orig_enabled" ] || diffs="$diffs enabled IMEs differ;"
    [ "$(sh_ settings get global verifier_verify_adb_installs)" = "$orig_verifier" ] || diffs="$diffs verifier_verify_adb_installs differs;"
    # 3. Packages this run added.
    for p in "$TEST_PKG" "$PKG" "$ORCH_PKG" "$SVC_PKG"; do
        case " ${preinstalled[*]:-} " in *" $p "*) ;; *) sh_ pm uninstall "$p" >/dev/null ;; esac
    done
    sh_ input keyevent KEYCODE_HOME >/dev/null
    local after
    if [ -z "$diffs" ]; then
        after="limiter overrides cleared and read back (status, memory.high/max), IMEs and Play Protect's adb check read back identical"
    else
        after="NOT RESTORED, fix by hand:$diffs"
        echo "memory-suite[$ip]: $after (recorded: $out/state-before.txt)" >&2
    fi
    note "restore: $after"
    sharing_row "| IN | CleverKeys (agent, scripts/memory-suite.sh) | $(now) | $result. $after; packages added by the run uninstalled (kept: ${preinstalled[*]:-none}). Log: build/memory-runs/$(basename "$out") on the host. |"
    [ -z "$diffs" ] || exit 3
    [ "$rc" -eq 0 ] && [ "$failed" -eq 0 ] && exit 0
    exit 1
}
trap restore EXIT

# ── Install once for every phase ────────────────────────────────────────────────────────────
app_apk="$(ls -t "$apk_dir"/debug/*arm64-v8a*.apk 2>/dev/null | head -1)"
test_apk="$(ls -t "$apk_dir"/androidTest/debug/*.apk 2>/dev/null | head -1)"
[ -n "$app_apk" ] && [ -n "$test_apk" ] \
    || die "no debug arm64 + androidTest APKs under $apk_dir (see the header for the build command)"
cache="$HOME/.cache/cleverkeys-test/test-runner-apks"
mkdir -p "$cache"
for pair in "$ORCH_URL $ORCH_SHA" "$SVC_URL $SVC_SHA"; do
    set -- $pair
    f="$cache/$(basename "$1")"
    [ -f "$f" ] && echo "$2  $f" | sha256sum -c - >/dev/null 2>&1 \
        || { curl -fsSL -o "$f" "$1" && echo "$2  $f" | sha256sum -c - >/dev/null; } \
        || die "could not fetch $(basename "$1") with the pinned sha256"
done
sh_ settings put global verifier_verify_adb_installs 0 >/dev/null
for apk in "$cache/$(basename "$ORCH_URL")" "$cache/$(basename "$SVC_URL")"; do
    adb_ install -r --force-queryable "$apk" >/dev/null || die "install of $(basename "$apk") failed"
done
adb_ install -r "$app_apk" >/dev/null || die "debug app install failed"
adb_ install -r "$test_apk" >/dev/null || die "androidTest install failed"
put global verifier_verify_adb_installs "$orig_verifier"

uid="$(sh_ cmd package list packages -U "$PKG" | awk -v p="package:$PKG" '$1 == p { sub(/^uid:/, "", $2); print $2; exit }')"
[ -n "$uid" ] || die "no uid for $PKG after the install"
# The UID cgroup exists only while the app has a process, so this runs again before each phase.
find_uid_cg() {
    [ -n "$uid_cg" ] && return 0
    for candidate in "/sys/fs/cgroup/apps/uid_$uid" "/sys/fs/cgroup/uid_$uid"; do
        if [[ "$(sh_ cat "$candidate/memory.current")" =~ ^[0-9]+$ ]]; then uid_cg="$candidate"; break; fi
    done
}
find_uid_cg
cg_high_before="$(cg_read memory.high)"
cg_max_before="$(cg_read memory.max)"
note "debug app uid $uid, UID cgroup ${uid_cg:-not readable from the shell}, memory.high ${cg_high_before:-n/a}, memory.max ${cg_max_before:-n/a}, limiter status version $limiter_version (tier4/kill: $([ "$limiter_ok" -eq 1 ] && echo runnable || echo "$limiter_why"))"

# The memory classes through device-suite.sh, inside this run's checkout (--nested), on the
# packages installed above (--no-install), without clearing the app's data (--keep-data).
run_classes() { # $1 label
    local dir="$out/$1"
    ADB_PORT="$ADB_PORT" bash "$DEVICE_SUITE" "$serial" --nested --no-install --keep-data \
        --class "$MEMORY_CLASSES" --apk-dir "$apk_dir" --out "$dir" > "$out/$1.log" 2>&1
    local rc=$?
    note "$1: $(rg -m1 '^OK \(|Tests run:' "$dir/summary.txt" 2>/dev/null || echo "no result line (exit $rc): see $1.log")"
    # The tests that measured (RAN:), their budget checks and any skips, from device-suite's summary.
    [ -f "$dir/summary.txt" ] && rg '^ *[0-9]+ (RAN|SKIPPED):|MEM_BUDGET|MEM_RETIRED|MEM_VIEWS|CTC_RELEASE' "$dir/summary.txt" | sed 's/^ */    /' >> "$summary"
    return $rc
}

# ── probe before ────────────────────────────────────────────────────────────────────────────
want probe && run_probe before

# ── instrumented ────────────────────────────────────────────────────────────────────────────
if want instrumented; then
    run_classes instrumented || fail "instrumented memory classes (see $out/instrumented/summary.txt)"
fi

# ── tier4 (A6) ──────────────────────────────────────────────────────────────────────────────
if want tier4; then
    if [ "$limiter_ok" -ne 1 ]; then
        note "tier4: SKIPPED: $limiter_why"
    else
        events_max_before="$(cg_event max)"; events_oom_before="$(cg_event oom_kill)"
        exit_before="$(newest_exit)"; exit_before="${exit_before#timestamp=}"
        uid_override=1
        note "tier4: $(sh_ am memory-limiter manual -u "$uid" "$TIER4_LIMIT" | head -2 | tr '\n' ' ')"
        note "tier4: UID cgroup under the override: memory.high $(cg_read memory.high) memory.max $(cg_read memory.max)"
        # Lowest memory.high of the UID cgroup while the classes run (sampled every 5 s).
        high_log="$out/tier4-memory-high.txt"; : > "$high_log"
        ( while :; do
              find_uid_cg; h="$(cg_read memory.high)"; [ -n "$h" ] && echo "$h" >> "$high_log"; sleep 5
          done ) &
        HIGH_SAMPLER_PID=$!
        run_classes tier4 || fail "tier4: a memory class failed under the $TIER4_LIMIT limit"
        kill -KILL "$HIGH_SAMPLER_PID" 2>/dev/null; HIGH_SAMPLER_PID=
        find_uid_cg
        min_high="$(awk '$1 ~ /^[0-9]+$/ { if (m == "" || $1 < m) m = $1 } END { print m }' "$high_log")"
        limit_bytes=$(( ${TIER4_LIMIT%MB} * 1048576 ))
        if [ -z "$min_high" ]; then
            unverified="$unverified tier4"
            note "tier4: UNVERIFIED: the UID cgroup's memory.high could not be read during the run, so the override is not shown to have applied"
        elif [ "$min_high" -gt "$limit_bytes" ]; then
            unverified="$unverified tier4"
            note "tier4: UNVERIFIED: \`manual -u $uid $TIER4_LIMIT\` was accepted but the UID cgroup's memory.high never went below $(( min_high / 1048576 )) MiB ($(wc -l < "$high_log") samples): the classes ran WITHOUT the 4 GB-tier limit"
        else
            note "tier4: override applied: UID memory.high as low as $(( min_high / 1048576 )) MiB during the run"
        fi
        events_max_after="$(cg_event max)"; events_oom_after="$(cg_event oom_kill)"
        peak="$(cg_read memory.peak)"
        sh_ am memory-limiter manual -u "$uid" none >/dev/null && uid_override=0
        note "tier4: memory.events max ${events_max_before:-n/a} -> ${events_max_after:-n/a}, oom_kill ${events_oom_before:-n/a} -> ${events_oom_after:-n/a}, memory.peak ${peak:-n/a}"
        [ -n "$events_max_before" ] && [ "${events_max_after:-0}" -gt "$events_max_before" ] && fail "tier4: memory.events max rose: the UID hit its memory.max"
        [ -n "$events_oom_before" ] && [ "${events_oom_after:-0}" -gt "$events_oom_before" ] && fail "tier4: memory.events oom_kill rose: a process was killed at the limit"
        new_exits="$(exits_since "$exit_before")"
        if [ -n "$new_exits" ]; then
            printf '%s\n' "$new_exits" > "$out/tier4-exits.txt"
            if rg -q 'MEMORY_LIMITER|MemoryLimiter|LOW_MEMORY' <<<"$new_exits"; then
                fail "tier4: a limiter or low-memory exit during the run: $(rg -o ' reason=[0-9]+ \([A-Z_ ]+\)' <<<"$new_exits" | head -1)"
            fi
        fi
        if [[ "$peak" =~ ^[0-9]+$ ]]; then
            peak_budget="$(awk -F'\t' '$1 == "A6.tier4" && $2 == "uid_peak" { print $4 }' "$BUDGETS")"
            awk -v p="$peak" -v b="$peak_budget" 'BEGIN { exit !(b != "" && p / 1048576 > b) }' \
                && note "tier4: WARNING memory.peak $(( peak / 1048576 )) MiB > A6.tier4 budget $peak_budget MiB (peak counts page cache and is never reset)"
        fi
    fi
fi

# ── kill (D3) ───────────────────────────────────────────────────────────────────────────────
if want kill; then
    if [ "$limiter_ok" -ne 1 ]; then
        note "kill: SKIPPED: $limiter_why"
    else
        klog() { echo "$*" | tee -a "$out/kill.txt"; }
        : > "$out/kill.txt"
        klog "D3 forced limiter kill on $model, $(now)"
        sh_ ime enable "$IME_COMPONENT" >/dev/null
        sh_ ime set "$IME_COMPONENT" >/dev/null
        # The input method manager binds the selected IME at once; wait for its process.
        pid1=
        for _ in $(seq 1 20); do
            pid1="$(sh_ pidof "$PKG" | awk '{ print $1 }')"
            [[ "$pid1" =~ ^[0-9]+$ ]] && break
            pid1=; sleep 1
        done
        klog "keyboard process before: ${pid1:-none}"
        # The clipboard database files (debug build: run-as works); name and size.
        clipboard_dbs() { sh_ run-as "$PKG" ls -l databases | awk '/clipboard/ { print $NF, $5 }' | tr '\n' ' '; }
        db_before="$(clipboard_dbs)"
        klog "clipboard databases before: ${db_before:-none}"
        exit_before="$(newest_exit)"; exit_before="${exit_before#timestamp=}"
        # From now on, for the new process's own record of the kill (never `logcat -c`).
        # adb itself, not the adb_ function: `fn &` forks a subshell, so $! would be the subshell and
        # killing it leaves adb streaming forever (8 leaked streamers found 2026-12-12).
        adb -P "$ADB_PORT" -s "$serial" logcat -T 1 -v threadtime > "$out/kill-logcat.txt" 2>&1 &
        LOGCAT_PID=$!
        if [ -z "$pid1" ]; then
            fail "kill: the debug keyboard's process never started after ime set"
        else
            overridden_pids+=("$pid1")
            klog "override: $(sh_ am memory-limiter manual "$pid1" "$KILL_LIMIT" | head -2 | tr '\n' ' ')"
            find_uid_cg
            [ -n "$uid_cg" ] && klog "process cgroup after the override: memory.high $(sh_ cat "$uid_cg/pid_$pid1/memory.high" 2>/dev/null) memory.max $(sh_ cat "$uid_cg/pid_$pid1/memory.max" 2>/dev/null)"
            gone=0
            for _ in $(seq 1 "$KILL_WAIT_S"); do
                [[ " $(sh_ pidof "$PKG") " == *" $pid1 "* ]] || { gone=1; break; }
                sleep 1
            done
            pid2=
            if [ "$gone" -eq 1 ]; then
                for _ in $(seq 1 15); do
                    pid2="$(sh_ pidof "$PKG" | awk '{ print $1 }')"
                    [[ "$pid2" =~ ^[0-9]+$ ]] && break
                    pid2=; sleep 1
                done
            fi
            # The new process records the exit on a background thread at service create.
            sleep "${KILL_RECORD_WAIT_S:-3}"
            new_exits="$(exits_since "$exit_before")"
            recorder="$(rg 'CleverKeys/Memory.*process exit:' "$out/kill-logcat.txt" | tail -3)"
            db_after="$(clipboard_dbs)"
            klog "process $pid1 gone: $([ "$gone" -eq 1 ] && echo yes || echo "NO, after $KILL_WAIT_S s")"
            klog "keyboard process after: ${pid2:-none}"
            klog "exit records since: ${new_exits:-none}"
            klog "app's own record: ${recorder:-none}"
            klog "clipboard databases after: ${db_after:-none}"
            [ "$gone" -eq 1 ] || fail "kill: the process outlived a $KILL_LIMIT limit for $KILL_WAIT_S s"
            [ -n "$pid2" ] || fail "kill: the keyboard process did not come back within 15 s"
            rg -q 'reason=17|MEMORY_LIMITER|MemoryLimiter' <<<"$new_exits" \
                || fail "kill: no MEMORY_LIMITER (or OTHER + MemoryLimiter) exit record: ${new_exits:-none}"
            rg -qi 'limiter' <<<"$recorder" || fail "kill: the app's CleverKeys/Memory line does not name the limiter: ${recorder:-none}"
            # Sizes may move (a WAL checkpoint at start-up); a file that went away is the failure.
            for db in $(awk '{ for (i = 1; i <= NF; i += 2) print $i }' <<<"$db_before"); do
                has " $db_after" " $db " || fail "kill: clipboard database $db is gone after the kill ('$db_after')"
            done
            note "kill: process $pid1 -> ${pid2:-none} ($([ "$gone" -eq 1 ] && echo killed || echo survived)); exit record: $(rg -o ' reason=[0-9]+ \([A-Z_ ]+\)' <<<"$new_exits" | head -1 | sed 's/^ //' || true); app's record: $([ -n "$recorder" ] && echo present || echo none); details in kill.txt"
            # TODO(memory plan D3): typing a sentence, the composing word, learning older than 30 s
            #  and the clipboard ROW count need the keyboard driven in a field; they stay a manual
            #  device-round item (docs/plans/v2.0.0-manual-test-checklist.md).
        fi
        kill -KILL "$LOGCAT_PID" 2>/dev/null; LOGCAT_PID=
        [ "$orig_ime" != null ] && sh_ ime set "$orig_ime" >/dev/null
    fi
fi

# ── probe after ─────────────────────────────────────────────────────────────────────────────
want probe && run_probe after

result="$([ "$failed" -eq 0 ] && echo "all phases passed or skipped" || echo "a phase FAILED: see summary.txt")"
[ -n "$unverified" ] && result="$result; UNVERIFIED:$unverified (see summary.txt)"
note "memory-suite: $result"
exit "$failed"
