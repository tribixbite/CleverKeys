#!/usr/bin/env bash
#
# memory-limiter-probe.sh — ask ONE phone what the Android 17 memory limiter sees of CleverKeys.
# Read-only: it changes no setting, starts nothing and kills nothing.
#
#   scripts/memory-limiter-probe.sh <adb-serial> [--pkg PACKAGE] [--out FILE]
#
#   <adb-serial>   as `adb -s` takes it, e.g. 192.168.0.23:5555. ADB_PORT=5038 selects the second
#                  adb server (memory/todo.md "Test phones").
#   --pkg          the package to inspect (default tribixbite.cleverkeys, the release app; the
#                  instrumented runs use tribixbite.cleverkeys.debug)
#   --out          also write the whole report to FILE
#
# Plan: docs/plans/2026-12-09-android17-memory-limits-test-plan.md, top-10 item 1 ("ask the
# phone") and §1.6 items 1 and 3. What it reads, each step tolerating a missing command, a missing
# file or a permission refusal (older Android, a phone without the limiter, a kernel without the
# cgroup v2 memory controller):
#  1. `am memory-limiter status` and `am memory-limiter status version` (Android 17+; version 2 is
#     the two-threshold limiter of 17 QPR2, 0 = disabled).
#  2. The package's UID and process, and its process state (`dumpsys activity processes`), which
#     decides the visible or not-visible limit.
#  3. The cgroup v2 files of the package's UID cgroup (and of the process's own cgroup when it
#     runs): memory.current, .peak, .high, .max, .swap.current, .swap.max, the anon/file/shmem
#     rows of memory.stat and memory.events. The path comes from /proc/<pid>/cgroup when the
#     process runs, else /sys/fs/cgroup/apps/uid_<uid> or /sys/fs/cgroup/uid_<uid>.
#  4. `dumpsys meminfo <pkg>`: the App Summary rows.
#  5. `dumpsys activity exit-info <pkg>`: the three newest exit records.
# Then one summary block. "Counted" in the summary is anon + shmem + swap: the part reclaim cannot
# free, which Android 17.0's kill rule measures (plan §1.2); memory.current also holds page cache.
#
# Exit status: 0 when the phone answered (whatever it said), 2 on usage errors, 1 when adb cannot
# reach the phone.
set -u

usage() { echo "usage: memory-limiter-probe.sh <adb-serial> [--pkg PACKAGE] [--out FILE]" >&2; exit 2; }

serial=
pkg=tribixbite.cleverkeys
out=
while [ $# -gt 0 ]; do
    case "$1" in
        --pkg) [ $# -ge 2 ] || usage; pkg="$2"; shift 2 ;;
        --out) [ $# -ge 2 ] || usage; out="$2"; shift 2 ;;
        -h|--help) awk 'NR>2 && /^#/ {sub(/^# ?/, ""); print; next} NR>2 {exit}' "$0"; exit 0 ;;
        -*) echo "memory-limiter-probe: unknown option $1" >&2; usage ;;
        *) [ -z "$serial" ] || usage; serial="$1"; shift ;;
    esac
done
[ -n "$serial" ] || usage

adb_() { adb ${ADB_PORT:+-P "$ADB_PORT"} -s "$serial" "$@"; }
# One shell command on the phone, CRs stripped, stderr folded in (a refusal is information here).
sh_() { adb_ shell "$@" 2>&1 | tr -d '\r'; }

# Everything printed goes to stdout and, with --out, to the file too.
if [ -n "$out" ]; then
    mkdir -p "$(dirname "$out")"
    exec > >(tee "$out") 2>&1
fi

[ "$(sh_ echo ok)" = ok ] || { echo "memory-limiter-probe: no adb connection to $serial${ADB_PORT:+ (server port $ADB_PORT)}" >&2; exit 1; }

# Bytes (or "max") to a short MiB figure; anything else is passed through as it is.
mib() {
    case "$1" in
        max) echo max ;;
        ''|*[!0-9]*) echo "${1:-n/a}" ;;
        *) awk -v b="$1" 'BEGIN { printf "%.1f MiB", b / 1048576 }' ;;
    esac
}
# The value of key $2 in "key value" lines ($1), or empty.
kv() { awk -v k="$2" '$1 == k { print $2; exit }' <<<"$1"; }
orna() { echo "${1:-n/a}"; }
section() { printf '\n--- %s ---\n' "$*"; }
indent() { sed 's/^/    /'; }

model="$(sh_ getprop ro.product.model)"
sdk="$(sh_ getprop ro.build.version.sdk)"
release="$(sh_ getprop ro.build.version.release)"
mem_total_kb="$(sh_ cat /proc/meminfo | awk '/^MemTotal:/ { print $2; exit }')"
mem_total_mib=$(( ${mem_total_kb:-0} / 1024 ))
echo "memory-limiter-probe: $model, Android $release (API $sdk), MemTotal $mem_total_mib MiB, package $pkg, $(date '+%Y-%m-%d %H:%M %Z')"

# ── 1. The limiter itself ───────────────────────────────────────────────────────────────────
section "am memory-limiter status"
status="$(sh_ am memory-limiter status)"
version="$(sh_ am memory-limiter status version)"
limiter=available
# Before Android 17 `am` answers an unknown command with "Unknown command" (or an Exception);
# both mean: no limiter on this build.
if [ -z "$status" ] || [[ "$status" =~ [Uu]nknown|Exception|[Ee]rror:|not\ found ]]; then
    limiter=absent
    echo "    no memory limiter on this build: ${status:-<empty answer>}" | head -3
else
    indent <<<"$status"
fi
section "am memory-limiter status version"
if [ "$limiter" = absent ] || ! [[ "$version" =~ ^[0-9]+$ ]]; then
    echo "    ${version:-<empty answer>}" | head -3
    version="n/a"
else
    echo "    $version (2 = the two-threshold limiter of 17 QPR2, 0 = disabled)"
fi

# ── 2. Package, process and process state ───────────────────────────────────────────────────
section "package and process"
uid="$(sh_ cmd package list packages -U "$pkg" | awk -v p="package:$pkg" '$1 == p { sub(/^uid:/, "", $2); print $2; exit }')"
if [ -z "$uid" ]; then
    # Older builds without `list packages -U`: the userId line of dumpsys package.
    uid="$(sh_ dumpsys package "$pkg" | awk -F'[= ]+' '/userId=/ { for (i = 1; i <= NF; i++) if ($i == "userId") { print $(i + 1); exit } }')"
fi
pid="$(sh_ pidof "$pkg" | awk '{ print $1 }')"
case "$pid" in ''|*[!0-9]*) pid= ;; esac
echo "    uid=${uid:-<package not installed>} pid=${pid:-<not running>}"
proc_state=
if [ -n "$pid" ]; then
    procs="$(sh_ dumpsys activity processes "$pkg")"
    # The process record's state lines: "procState=…", "curProcState=…", "mCurProcState…" and
    # the oom adj; which ones exist varies by release, so show what matches.
    state_lines="$(rg -o '(cur|set|rep)?[Pp]rocState=[^ ]+|curAdj=[^ ]+|setAdj=[^ ]+|curSchedGroup=[^ ]+' <<<"$procs" | sort -u | tr '\n' ' ')"
    proc_state="$(rg -o -m1 'curProcState=[0-9]+|procState=[0-9]+' <<<"$procs" | head -1)"
    echo "    ${state_lines:-<no process-state fields in dumpsys activity processes>}"
fi

# ── 3. The cgroup files ─────────────────────────────────────────────────────────────────────
section "cgroup v2 memory files"
pid_cg=
uid_cg=
if [ -n "$pid" ]; then
    cg_line="$(sh_ cat "/proc/$pid/cgroup" | awk -F: '$1 == "0" && $2 == "" { print $3; exit }')"
    if [ -n "$cg_line" ]; then
        pid_cg="/sys/fs/cgroup$cg_line"
        case "$(basename "$pid_cg")" in pid_*) uid_cg="$(dirname "$pid_cg")" ;; *) uid_cg="$pid_cg"; pid_cg= ;; esac
        echo "    /proc/$pid/cgroup: $cg_line"
    else
        echo "    /proc/$pid/cgroup has no cgroup v2 line (or is unreadable)"
    fi
fi
if [ -z "$uid_cg" ] && [ -n "$uid" ]; then
    for candidate in "/sys/fs/cgroup/apps/uid_$uid" "/sys/fs/cgroup/uid_$uid"; do
        if [ "$(sh_ "[ -d $candidate ] && echo yes")" = yes ]; then uid_cg="$candidate"; break; fi
    done
fi

# Reads the memory files of cgroup dir $1 in ONE adb call; prints "name<TAB>value" lines with
# <absent> / <denied> for files that are missing or refused.
read_cgroup() {
    sh_ "for f in memory.current memory.peak memory.high memory.max memory.swap.current memory.swap.max; do
           if [ ! -e $1/\$f ]; then echo \"\$f	<absent>\";
           elif v=\$(cat $1/\$f 2>/dev/null); then echo \"\$f	\$v\";
           else echo \"\$f	<denied>\"; fi
         done
         if s=\$(cat $1/memory.stat 2>/dev/null); then echo \"\$s\" | while read k v; do case \$k in anon|file|shmem|file_mapped|kernel|sock) echo \"stat.\$k	\$v\";; esac; done; else echo \"stat	<absent or denied>\"; fi
         if e=\$(cat $1/memory.events 2>/dev/null); then echo \"\$e\" | while read k v; do echo \"events.\$k	\$v\"; done; else echo \"events	<absent or denied>\"; fi"
}
uid_vals=
if [ -n "$uid_cg" ]; then
    uid_vals="$(read_cgroup "$uid_cg")"
    echo "    UID cgroup $uid_cg:"
    awk -F'\t' '{ printf "        %-22s %s\n", $1, $2 }' <<<"$uid_vals"
    if [ -n "$pid_cg" ]; then
        echo "    process cgroup $pid_cg:"
        read_cgroup "$pid_cg" | awk -F'\t' '{ printf "        %-22s %s\n", $1, $2 }'
    fi
else
    echo "    no cgroup v2 directory found for uid ${uid:-?} (kernel without the cgroup v2 memory controller, or a layout this script does not know)"
fi
# A value of the UID cgroup by name, or empty when it was absent or refused.
cgv() { local v; v="$(awk -F'\t' -v k="$1" '$1 == k { print $2; exit }' <<<"$uid_vals")"; case "$v" in '<'*) echo "" ;; *) echo "$v" ;; esac; }
# What the summary says about the cgroup: its path, and why its figures are missing if they are.
cg_note="${uid_cg:-none found}"
case "$(awk -F'\t' '$1 == "memory.current" { print $2 }' <<<"$uid_vals")" in
    '<absent>') cg_note="$cg_note (no memory.* files: the cgroup v2 memory controller is not on here)" ;;
    '<denied>') cg_note="$cg_note (memory.* refused to the shell: read them in-process, MemcgProbe)" ;;
esac

# ── 4. meminfo ──────────────────────────────────────────────────────────────────────────────
section "dumpsys meminfo $pkg (App Summary)"
meminfo="$(sh_ dumpsys meminfo "$pkg")"
total_pss_kb="$(awk '/TOTAL PSS:/ { for (i = 1; i <= NF; i++) if ($i == "PSS:") { print $(i + 1); exit } }' <<<"$meminfo")"
if [ -z "$total_pss_kb" ]; then
    # Older layouts print "TOTAL  <pss> ..." in the table instead of the App Summary line.
    total_pss_kb="$(awk '$1 == "TOTAL" && $2 ~ /^[0-9]+$/ { print $2; exit }' <<<"$meminfo")"
fi
summary_rows="$(awk '/App Summary/ { on = 1; next } on && /^ *(Java Heap|Native Heap|Code|Stack|Graphics|Private Other|System|Unknown|TOTAL PSS|TOTAL):/ { print } on && /Objects/ { exit }' <<<"$meminfo")"
if [ -n "$summary_rows" ]; then
    indent <<<"$summary_rows"
else
    echo "    ${meminfo:0:200}" | head -3
fi
graphics_kb="$(awk '/App Summary/ { on = 1 } on && $1 == "Graphics:" { print $2; exit }' <<<"$meminfo")"

# ── 5. exit-info ────────────────────────────────────────────────────────────────────────────
section "dumpsys activity exit-info $pkg (newest three)"
exits="$(sh_ dumpsys activity exit-info "$pkg")"
# One line per record: the "ApplicationExitInfo #N:" header joined with its indented lines.
records="$(awk '/ApplicationExitInfo #[0-9]+:/ { if (r != "") print r; n++; if (n > 3) { r = ""; exit } r = $0; next }
               r != "" && /^ +[a-z]/ { gsub(/^ +/, " "); r = r $0; next }
               END { if (r != "") print r }' <<<"$exits" | sed 's/^ *//')"
if [ -n "$records" ]; then
    indent <<<"$records"
else
    echo "    no exit records (${exits:0:120})" | head -2
fi
last_reason="$(rg -o ' reason=[0-9]+ \([A-Z_]+\)' <<<"$records" | head -1 | sed 's/^ //')"
last_time="$(rg -o -m1 'timestamp=[0-9-]+ [0-9:.]+' <<<"$records" | head -1)"
last_desc="$(rg -o -m1 'description=[^ ]+( [^=]+)?' <<<"$records" | head -1 | sed -E 's/ [a-zA-Z]+$//')"

# ── Summary ─────────────────────────────────────────────────────────────────────────────────
anon="$(cgv stat.anon)"; shmem="$(cgv stat.shmem)"; swap="$(cgv memory.swap.current)"
high="$(cgv memory.high)"; current="$(cgv memory.current)"
counted=
if [ -n "$anon" ]; then counted=$(( anon + ${shmem:-0} + ${swap:-0} )); fi
share=
if [ -n "$counted" ] && [[ "$high" =~ ^[0-9]+$ ]] && [ "$high" -gt 0 ]; then
    share="$(awk -v c="$counted" -v h="$high" 'BEGIN { printf "%.1f %% of memory.high", 100 * c / h }')"
fi
section "SUMMARY"
cat <<EOF
phone:      $model, Android $release (API $sdk), MemTotal $mem_total_mib MiB
limiter:    $limiter; status version $version$( [ "$limiter" = available ] && printf '\n            %s' "$(rg -m3 -o 'enabled.*|(not-)?visible:.*' <<<"$status" | tr '\n' ';')" )
package:    $pkg uid ${uid:-?} pid ${pid:-not running} ${proc_state}
cgroup:     $cg_note
  current   $(mib "$current")   peak $(mib "$(cgv memory.peak)")   high $(mib "$high")   max $(mib "$(cgv memory.max)")
  anon      $(mib "$anon")   file $(mib "$(cgv stat.file)")   shmem $(mib "$shmem")   swap $(mib "$swap")
  counted   $(mib "$counted") (anon + shmem + swap)${share:+, $share}
  events    high=$(orna "$(cgv events.high)") max=$(orna "$(cgv events.max)") oom=$(orna "$(cgv events.oom)") oom_kill=$(orna "$(cgv events.oom_kill)")
meminfo:    TOTAL PSS $( [ -n "$total_pss_kb" ] && mib $(( total_pss_kb * 1024 )) || echo "n/a (not running?)" ), Graphics $( [ -n "$graphics_kb" ] && mib $(( graphics_kb * 1024 )) || echo n/a )
last exit:  ${last_time:-none recorded} ${last_reason:-} ${last_desc:-}
EOF
exit 0
