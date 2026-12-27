#!/data/data/com.termux/files/usr/bin/bash
#
# device-suite.sh — the instrumented suite (or chosen classes) on ONE LAN test phone, the way the
# T-runs that pass it were made (T2, Saga, 2026-12-03), and leaving the phone as it was found.
# Procedure and when to use it: docs/specs/testing-procedure.md §4 and §6.
#
#   scripts/device-suite.sh <ip>[:<port>] [--class A,B#m] [--apk-dir DIR] [--out DIR] [--with-chrome]
#                           [--nested] [--no-install] [--keep-data] [--arg KEY=VALUE]...
#
# Run one per phone; the three targets run in parallel (each takes the phone, not this box):
#   for ip in 192.168.0.216 192.168.0.83 192.168.0.55; do scripts/device-suite.sh $ip & done; wait
#
# What it does, in order (any failure before the run aborts with the phone untouched):
#  1. Refuses this host (same boot_id as the box), a phone on its lock screen (never unlock it:
#     ask the user), and a phone another agent has checked out (/sdcard/agent-sharing.md ends
#     in an OUT row).
#  2. Appends an OUT row to /sdcard/agent-sharing.md and records what it will change: default
#     and enabled IMEs, rotation, stay-awake, Play Protect's adb-install check, which of the
#     four test packages were already installed, and the app in front.
#  3. Installs the DEBUG app + androidTest APKs (built here: scripts/gradle-guard.sh
#     assembleDebug assembleDebugAndroidTest) and the pinned orchestrator/test-services, with
#     Play Protect's adb check off for the install only (maintainer-approved for runs).
#  4. Locks portrait, keeps the screen on, and runs the orchestrator with clearPackageData
#     (clears the .debug package only; the user's release app and its data are never touched).
#     The default IME stays whatever it was (the tests need it to be another IME: the release
#     CleverKeys counts as another), so the tests' own IME switches start a real binding.
#  5. On ANY exit (trap): restores every recorded setting, uninstalls the test packages it
#     added, brings the starting app back, and appends an IN row with the result.
#
# Excluded by default: CtcOnnxLatencyBenchmarkTest (a benchmark; needs -PtestModels), and
# LayoutThemeSuggestionBarInstrumentedTest#chromeTextareaDeviceSequence, which types into the
# phone's Chrome (other agents' tabs live there; the device rounds cover it): --with-chrome runs it.
# Output: build/device-runs/<model>-<ip>-<time>/{instrumentation.log,logcat.txt,summary.txt}.
#
# For a caller that has already checked the phone out (scripts/memory-suite.sh):
#   --nested      skip the agent-sharing.md OUT check and rows (the caller holds the phone and
#                 writes them); every other precondition and the restore still run
#   --no-install  use the debug app, androidTest and test runner already installed (the caller
#                 installed them, and removes them); fails if one is missing
#   --keep-data   run the orchestrator without clearPackageData (the debug app's data is kept)
#
# Opt-in tests (they skip unless asked): --arg KEY=VALUE, repeatable, adds `-e KEY VALUE` to the
# instrumentation, e.g. --arg voiceBench=1 --arg lookBarShowcase=1 --arg chromeDiag=1 (the
# Chrome diagnostic also needs --with-chrome or an explicit --class). KEY and VALUE take
# [A-Za-z0-9_.,#-] only: they go through the phone's shell.

set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(dirname "$SCRIPT_DIR")"
. "$REPO_DIR/.github/scripts/test-runner-apks.sh"

PKG=tribixbite.cleverkeys.debug
TEST_PKG=tribixbite.cleverkeys.debug.test
ORCH_PKG=androidx.test.orchestrator
SVC_PKG=androidx.test.services
ADB_PORT="${ADB_PORT:-5038}"   # the second adb server (memory/todo.md "Test phones")
EXCLUDE_DEFAULT="tribixbite.cleverkeys.swipe.ctc.CtcOnnxLatencyBenchmarkTest"
CHROME_TEST="tribixbite.cleverkeys.LayoutThemeSuggestionBarInstrumentedTest#chromeTextareaDeviceSequence"

ip=
classes=
apk_dir="$REPO_DIR/build/outputs/apk"
out=
with_chrome=0
nested=0
no_install=0
keep_data=0
extra_args=
while [ $# -gt 0 ]; do
    case "$1" in
        --class) classes="$2"; shift 2 ;;
        --apk-dir) apk_dir="$2"; shift 2 ;;
        --out) out="$2"; shift 2 ;;
        --with-chrome) with_chrome=1; shift ;;
        --nested) nested=1; shift ;;
        --no-install) no_install=1; shift ;;
        --keep-data) keep_data=1; shift ;;
        --arg)
            [[ "${2:-}" =~ ^[A-Za-z0-9_.]+=[A-Za-z0-9_.,#-]+$ ]] || { echo "device-suite: --arg takes KEY=VALUE ([A-Za-z0-9_.,#-]), got '${2:-}'" >&2; exit 2; }
            extra_args="$extra_args -e ${2%%=*} ${2#*=}"; shift 2 ;;
        -h|--help) awk 'NR>2 && /^#/ {sub(/^# ?/, ""); print; next} NR>2 {exit}' "$0"; exit 0 ;;
        -*) echo "device-suite: unknown option $1" >&2; exit 2 ;;
        *) ip="$1"; shift ;;
    esac
done
[ -n "$ip" ] || { echo "usage: device-suite.sh <ip>[:<port>] [--class A,B#m] [--apk-dir DIR] [--out DIR] [--with-chrome]" >&2; exit 2; }
# <ip> or <ip>:<port>: a phone with only its wireless-debugging port open (rotating, no
# `adb tcpip 5555`, e.g. the Pixel 11 Pro) is reached on that port.
case "$ip" in *:*) SERIAL="$ip"; ip="${ip%%:*}" ;; *) SERIAL="$ip:5555" ;; esac
adb_() { adb -P "$ADB_PORT" -s "$SERIAL" "$@"; }
sh_() { adb_ shell "$@" | tr -d '\r'; }
log() { echo "device-suite[$ip]: $*"; }
# `grep` is a wrapped shell function on this box (CLAUDE.md): rg, and no early-closing pipes
# under pipefail (a `| rg -q` match SIGPIPEs adb and reads as "no match").
has() { [[ "$1" == *"$2"* ]]; }
put() { # $1 namespace, $2 key, $3 original value ("null" = it was unset)
    # Single-quoted for the PHONE's shell: enabled_input_methods holds `;` (subtype ids), and
    # unquoted the phone ran the rest as commands and kept only the first IME (Note10+,
    # 2026-12-03). No setting value we restore contains a single quote; refuse one that does.
    # An empty value is refused, never read as "unset" (valid_setting() keeps one from being
    # recorded; `settings get` prints `null` for an unset key).
    case "$3" in
        "") echo "device-suite[$ip]: cannot restore $2: no recorded value" >&2; return 1 ;;
        *"'"*) echo "device-suite[$ip]: cannot restore $2 safely: $3" >&2; return 1 ;;
    esac
    if [ "$3" = null ]; then sh_ settings delete "$1" "$2" >/dev/null
    else sh_ "settings put $1 $2 '$3'"; fi
}
# Whether $2 is a plausible `settings get` answer for the kind $1 (audit 2026-12-18 finding 8): a
# failed read (empty stdout, or an error line) must stop the run before anything changes, not be
# written back to the phone on exit. Kinds: component (null or pkg/cls), imes (`:`-separated
# pkg/cls[;subtype] ids, at least one `/`), number (null or an integer). Same rule as
# memory-suite.sh's valid_setting(); keep the two in step. Patterns in variables: unquoted in
# [[ =~ ]], `;` and `$` would need escapes that also put a backslash into the bracket expression.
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
# Compares a setting with its recorded value; prints the difference, if any.
check() { # $1 namespace, $2 key, $3 recorded value
    local cur; cur="$(sh_ settings get "$1" "$2" </dev/null)"
    [ "$cur" = "$3" ] || echo "$2 was '$3' now '$cur'"
}
die() { echo "device-suite[$ip]: $*" >&2; exit 1; }

# ── 1. Preconditions: nothing on the phone changes before these pass ─────────────────────────
adb -P "$ADB_PORT" connect "$SERIAL" >/dev/null 2>&1 || true
[ "$(sh_ echo ok 2>/dev/null)" = ok ] || die "no adb connection to $SERIAL on server port $ADB_PORT"
[ "$(sh_ cat /proc/sys/kernel/random/boot_id)" != "$(cat /proc/sys/kernel/random/boot_id)" ] \
    || die "$SERIAL is THIS host phone: never UI-test it"
has "$(sh_ dumpsys window)" 'isKeyguardShowing=true' \
    && die "the phone is on its lock screen: ask the user to unlock it (never enter a PIN)"
if [ "$nested" -eq 0 ]; then
    last_row="$(sh_ tail -1 /sdcard/agent-sharing.md 2>/dev/null)"
    case "$last_row" in "| OUT |"*) die "checked out by another agent: $last_row" ;; esac
fi

app_apk="$(ls -t "$apk_dir"/debug/*arm64-v8a*.apk 2>/dev/null | head -1)"
test_apk="$(ls -t "$apk_dir"/androidTest/debug/*.apk 2>/dev/null | head -1)"
[ -n "$app_apk" ] && [ -n "$test_apk" ] \
    || die "no debug arm64 + androidTest APKs under $apk_dir: scripts/gradle-guard.sh assembleDebug assembleDebugAndroidTest"
# The voice tests (VoiceInputInstrumentedTest, VoiceEngineReleaseInstrumentedTest) need the tiny
# voice pack inside the androidTest APK; without it they log SKIPPED and pass. Build with
# `bash scripts/fetch-test-voice-pack.sh && scripts/gradle-guard.sh assembleDebug
# assembleDebugAndroidTest -PtestVoicePack` (testing-procedure.md §6.1). Reported, not required:
# a run of other classes does not need it.
VOICE_PACK=voicepack-moonshine-v2-tiny-en.zip
# Captured first, then matched with `has`: `unzip -l | rg -q` would SIGPIPE unzip under pipefail.
apk_listing="$(unzip -l "$test_apk" 2>/dev/null)"
if has "$apk_listing" "assets/voicepack/$VOICE_PACK"; then
    voice_pack="yes ($VOICE_PACK)"
else
    voice_pack="NO: the voice tests will skip (build with -PtestVoicePack)"
fi
cache="$HOME/.cache/cleverkeys-test/test-runner-apks"
mkdir -p "$cache"
for pair in "$ORCH_URL $ORCH_SHA" "$SVC_URL $SVC_SHA"; do
    set -- $pair
    f="$cache/$(basename "$1")"
    [ -f "$f" ] && echo "$2  $f" | sha256sum -c - >/dev/null 2>&1 \
        || { curl -fsSL -o "$f" "$1" && echo "$2  $f" | sha256sum -c - >/dev/null; } \
        || die "could not fetch $(basename "$1") with the pinned sha256"
done
orch_apk="$cache/$(basename "$ORCH_URL")"
svc_apk="$cache/$(basename "$SVC_URL")"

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
    out="$(new_run_dir "$REPO_DIR/build/device-runs" "${model}-${ip}-$(date +%Y%m%d-%H%M)")" || exit 1
fi
commit="$(git -C "$REPO_DIR" rev-parse --short HEAD)"
log "$model (API $sdk), APKs $(basename "$app_apk") at $commit, output $out"
log "voice pack in the androidTest APK: $voice_pack"

# ── 2. Check out the phone and record what this run changes ──────────────────────────────────
sharing_row() { # $1 row text; appended through a pushed file so no quoting reaches the shell
    [ "$nested" -eq 0 ] || return 0   # the caller writes its own rows
    local tmp="$out/.row"; printf '%s\n' "$1" > "$tmp"
    adb_ push "$tmp" /data/local/tmp/ck-sharing-row >/dev/null \
        && sh_ 'cat /data/local/tmp/ck-sharing-row >> /sdcard/agent-sharing.md; rm /data/local/tmp/ck-sharing-row'
    rm -f "$tmp"
}
now() { date '+%Y-%m-%d %H:%M %Z'; }
scope="CleverKeys (agent, scripts/device-suite.sh): instrumented run ${classes:-full suite} at $commit; installs the DEBUG app + androidTest + test runner (removed after unless already present), clearPackageData on the .debug package only, portrait lock + screen on during the run; release app, its data and the default IME untouched; every setting restored"
orig_ime="$(sh_ settings get secure default_input_method)"
orig_enabled="$(sh_ settings get secure enabled_input_methods)"
orig_accel="$(sh_ settings get system accelerometer_rotation)"
orig_user_rot="$(sh_ settings get system user_rotation)"
orig_stay="$(sh_ settings get global stay_on_while_plugged_in)"
orig_verifier="$(sh_ settings get global verifier_verify_adb_installs)"
orig_front="$(sh_ dumpsys window | sed -n 's/.*mCurrentFocus=Window{[^ ]* [^ ]* \([^/}]*\).*/\1/p' | head -1)"
# Nothing on the phone has changed yet (the OUT row below is the first write): a bad read stops here.
need_setting() { # $1 kind, $2 namespace, $3 key, $4 recorded value
    valid_setting "$1" "$4" || die "unreadable or unexpected setting $2 $3: '$4'; nothing was changed"
}
need_setting component secure default_input_method "$orig_ime"
need_setting imes secure enabled_input_methods "$orig_enabled"
need_setting number system accelerometer_rotation "$orig_accel"
need_setting number system user_rotation "$orig_user_rot"
need_setting number global stay_on_while_plugged_in "$orig_stay"
need_setting number global verifier_verify_adb_installs "$orig_verifier"
[ "$orig_ime" != "$PKG/tribixbite.cleverkeys.CleverKeysService" ] \
    || die "the DEBUG CleverKeys is the default IME: the tests need another default (set it back by hand first)"
preinstalled=()
for p in "$PKG" "$TEST_PKG" "$ORCH_PKG" "$SVC_PKG"; do
    has "$(sh_ pm path "$p" 2>/dev/null)" 'package:' && preinstalled+=("$p")
done
printf 'ime=%s\nenabled=%s\naccel=%s\nuser_rotation=%s\nstay_on=%s\nverifier=%s\nfront=%s\npreinstalled=%s\n' \
    "$orig_ime" "$orig_enabled" "$orig_accel" "$orig_user_rot" "$orig_stay" "$orig_verifier" "$orig_front" "${preinstalled[*]:-}" \
    > "$out/state-before.txt"
sharing_row "| OUT | $scope | $(now) | default IME $orig_ime; rotation accel $orig_accel / user $orig_user_rot; $orig_front in front |"

result="not run"
restore() {
    set +e
    [ -n "${LOGCAT_PID:-}" ] && kill -KILL "$LOGCAT_PID" 2>/dev/null
    for p in "$TEST_PKG" "$PKG" "$ORCH_PKG" "$SVC_PKG"; do
        case " ${preinstalled[*]:-} " in *" $p "*) ;; *) sh_ pm uninstall "$p" >/dev/null 2>&1 ;; esac
    done
    put secure enabled_input_methods "$orig_enabled"
    [ -n "$orig_ime" ] && [ "$orig_ime" != null ] && sh_ ime set "$orig_ime" >/dev/null
    put system accelerometer_rotation "$orig_accel"
    put system user_rotation "$orig_user_rot"
    put global stay_on_while_plugged_in "$orig_stay"
    put global verifier_verify_adb_installs "$orig_verifier"
    sh_ input keyevent KEYCODE_HOME
    if [ -n "$orig_front" ] && [ "$orig_front" != NotificationShade ]; then
        # `am start` on the resolved launcher activity, never `monkey -p … 1`: monkey changes the
        # rotation lock itself (auto-rotate 0 → 1 on the Pixel 8 Pro, Android 17, 2026-12-08;
        # 1 → 0 on the Note10+ 2026-12-07), undoing the rotation restore just above it.
        launcher="$(sh_ cmd package resolve-activity --brief -c android.intent.category.LAUNCHER "$orig_front" | tail -1)"
        case "$launcher" in
            */*) sh_ am start -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n "$launcher" >/dev/null 2>&1 ;;
        esac
    fi
    # Verify, don't assume: every recorded setting read back and compared.
    diffs="$(check secure default_input_method "$orig_ime"; check secure enabled_input_methods "$orig_enabled"
             check system accelerometer_rotation "$orig_accel"; check system user_rotation "$orig_user_rot"
             check global stay_on_while_plugged_in "$orig_stay"; check global verifier_verify_adb_installs "$orig_verifier")"
    if [ -z "$diffs" ]; then
        after="every recorded setting read back identical (default IME $orig_ime, enabled IMEs, rotation, stay-awake, Play Protect adb check)"
    else
        after="NOT RESTORED, fix by hand: $(echo "$diffs" | tr '\n' ';')"
        echo "device-suite[$ip]: $after (recorded values: $out/state-before.txt)" >&2
    fi
    echo "${diffs:-identical}" > "$out/state-after.txt"
    sharing_row "| IN | CleverKeys (agent, scripts/device-suite.sh) | $(now) | $result. $after; test packages added by the run uninstalled (kept: ${preinstalled[*]:-none}); $orig_front brought back. Log: build/device-runs/$(basename "$out") on the host. |"
    log "restore: $after"
    [ -z "$diffs" ] || exit 3
}
trap restore EXIT

# ── 3. Install ───────────────────────────────────────────────────────────────────────────────
if [ "$no_install" -eq 0 ]; then
    sh_ settings put global verifier_verify_adb_installs 0
    # Package visibility (and the flag) exist from API 30; an older pm refuses the unknown option.
    queryable=(); [ "$sdk" -ge 30 ] && queryable=(--force-queryable)
    adb_ install -r "${queryable[@]}" "$orch_apk" >/dev/null || die "orchestrator install failed"
    adb_ install -r "${queryable[@]}" "$svc_apk" >/dev/null || die "test-services install failed"
    adb_ install -r "$app_apk" >/dev/null || die "debug app install failed"
    adb_ install -r "$test_apk" >/dev/null || die "androidTest install failed"
    put global verifier_verify_adb_installs "$orig_verifier"
else
    for p in "$PKG" "$TEST_PKG" "$ORCH_PKG" "$SVC_PKG"; do
        case " ${preinstalled[*]:-} " in *" $p "*) ;; *) die "--no-install: $p is not installed" ;; esac
    done
fi
runner="$(sh_ pm list instrumentation | sed -n "s#^instrumentation:\([^ ]*\) (target=$PKG)\$#\1#p" | head -1)"
[ -n "$runner" ] || die "no instrumentation registered for $PKG"

# ── 4. Run ───────────────────────────────────────────────────────────────────────────────────
sh_ settings put system accelerometer_rotation 0
sh_ settings put system user_rotation 0
sh_ svc power stayon true
sh_ input keyevent KEYCODE_WAKEUP
if [ -n "$classes" ]; then
    filter="-e class $classes"
else
    excl="$EXCLUDE_DEFAULT"; [ "$with_chrome" -eq 1 ] || excl="$excl,$CHROME_TEST"
    filter="-e notClass $excl"
fi
# adb itself, not the adb_ function: `fn &` forks a subshell, so $! would be the subshell and
# killing it leaves adb streaming forever (8 leaked streamers found 2026-12-12).
adb -P "$ADB_PORT" -s "$SERIAL" logcat -T 1 -v threadtime > "$out/logcat.txt" 2>&1 &
LOGCAT_PID=$!
started=$(date +%s)
log "running ($filter$extra_args) — a full run takes ~75 min"
clear_data="-e clearPackageData true"
[ "$keep_data" -eq 0 ] || clear_data=""
adb_ shell "CLASSPATH=\$(pm path $SVC_PKG) app_process / \
  androidx.test.services.shellexecutor.ShellMain am instrument -w \
  -e targetInstrumentation $runner $clear_data $filter$extra_args -e disableAnalytics true \
  $ORCH_PKG/.AndroidTestOrchestrator" 2>&1 | tr -d '\r' > "$out/instrumentation.log"
mins=$(( ($(date +%s) - started) / 60 ))

ok_line="$(rg '^OK \(' "$out/instrumentation.log" | tail -1)"
fail_line="$(rg 'Tests run: [0-9]+, +Failures' "$out/instrumentation.log" | tail -1)"
{
    echo "$model API $sdk at $commit, $mins min, filter: $filter"
    echo "voice pack in the androidTest APK: $voice_pack"
    echo "${ok_line:-${fail_line:-no result line: see instrumentation.log}}"
    rg '^[0-9]+\) ' "$out/instrumentation.log"
    echo "--- skipped (logcat SKIPPED:) ---"
    rg 'SKIPPED:' "$out/logcat.txt" | sed -E 's/^.*SKIPPED:/SKIPPED:/' | sort | uniq -c
    # The counterpart (androidTest TestMarkers.kt): the voice and memory tests that got past
    # their assumptions, and their measurement lines.
    echo "--- ran past their assumptions (logcat RAN:) ---"
    rg ' RAN: ' "$out/logcat.txt" | sed -E 's/^.* RAN: /RAN: /' | sort | uniq -c
    echo "--- memory and voice measurements (logcat) ---"
    rg ' (MEM[A-Z_]*|VOICE_[A-Z_]+|CTC_RELEASE) ' "$out/logcat.txt" | sed -E 's/^[0-9-]+ [0-9:.]+ +[0-9]+ +[0-9]+ [A-Z] //'
} > "$out/summary.txt"
cat "$out/summary.txt"
result="${ok_line:-${fail_line:-no result line}} in $mins min"
[ -n "$ok_line" ] && ! rg -q 'FAILURES!!!|Process crashed|INSTRUMENTATION_ABORTED|INSTRUMENTATION_FAILED' "$out/instrumentation.log"
