#!/data/data/com.termux/files/usr/bin/bash
#
# coverage-report.sh — line and branch coverage of src/main from the pure and mock JVM tiers.
#
# Runs both tiers with the JaCoCo agent attached (gradle/coverage.gradle, enabled by -Pcoverage),
# one Gradle call per shard, then merges every shard's execution data into one report:
#
#   build/coverage/report/html/index.html   browsable, per line
#   build/coverage/report/jacoco.xml|csv    machine-readable
#   build/coverage/report/gaps.tsv          source files ranked by risk (scripts/coverage-gaps.py)
#   build/coverage/report/summary.md        package table and top lists
#   build/coverage/logs/<tier>-shardNN.log  each shard's test output
#   build/coverage/skips/<tier>-shardNN.tsv each shard's skipped tests
#
# Why shards: the whole mock tier in one JVM runs out of heap after 2.5 h (memory/todo.md 2.1
# item 15). One Gradle call per shard also releases gradle-guard's device-wide lock between
# shards, so another session's build is never queued behind the whole measurement.
#
# A failing shard does not stop the run: its coverage data is still written at JVM exit, the
# failure is listed in the summary, and the script exits 1 at the end. A finished shard is not
# run again (state in build/coverage/state/), so an interrupted measurement resumes; pass --fresh
# to start over. Source edits between shards make the report inconsistent: use --fresh after one.
#
# Shard sizes differ per tier: the mock tier must stay at 30 classes per JVM or fewer; the pure
# tier runs whole in one JVM in a normal build, so its shards are larger (fewer Gradle start-ups
# and fewer waits on the build lock). Changing a size invalidates finished shards: use --fresh.
#
# Instrumented coverage (opt-in, once per release, testing-procedure.md §4): build the debug and
# androidTest APKs with -PandroidTestCoverage, run them with `ew-cli --with-coverage --outputs-dir
# <dir>`, then pass --instrumented <dir>: every .ec file there is merged into
# build/coverage/exec/instrumented.exec and the report covers all three tiers. Do not rebuild
# between the APK build and the report: JaCoCo matches data to the class files by class id.
#
# Usage: scripts/coverage-report.sh [--tier pure|mock|all] [--mock-shard-size N]
#                                   [--pure-shard-size N] [--since COMMIT] [--fresh] [--report-only]
#                                   [--instrumented DIR]
# Env:   GRADLE_GUARD_XMX / GRADLE_GUARD_METASPACE are passed through to gradle-guard.sh
#        (1536m / 384m are used here unless set: the report task parses every class file).

set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_DIR="$(dirname "$SCRIPT_DIR")"
GUARD="$SCRIPT_DIR/gradle-guard.sh"
COV="$REPO_DIR/build/coverage"

export GRADLE_GUARD_XMX="${GRADLE_GUARD_XMX:-1536m}"
export GRADLE_GUARD_METASPACE="${GRADLE_GUARD_METASPACE:-384m}"

tier=all
mock_shard_size=30
pure_shard_size=140
since=baa75be8
fresh=0
report_only=0
instrumented_dir=
while [ $# -gt 0 ]; do
    case "$1" in
        --tier) tier="$2"; shift 2 ;;
        --mock-shard-size) mock_shard_size="$2"; shift 2 ;;
        --pure-shard-size) pure_shard_size="$2"; shift 2 ;;
        --since) since="$2"; shift 2 ;;
        --fresh) fresh=1; shift ;;
        --report-only) report_only=1; shift ;;
        --instrumented) instrumented_dir="$2"; shift 2 ;;
        -h|--help) awk 'NR>2 && /^#/ {sub(/^# ?/, ""); print; next} NR>2 {exit}' "$0"; exit 0 ;;
        *) echo "coverage-report: unknown argument '$1' (see --help)" >&2; exit 2 ;;
    esac
done
case "$tier" in pure|mock|all) ;; *) echo "coverage-report: --tier must be pure, mock or all" >&2; exit 2 ;; esac

cd "$REPO_DIR" || exit 1
if [ "$fresh" -eq 1 ] && [ "$report_only" -eq 0 ]; then
    rm -rf "$COV/exec" "$COV/logs" "$COV/skips" "$COV/state" "$COV/report"
fi
mkdir -p "$COV/logs" "$COV/state"

failed_shards=()

# One shard = one Gradle call. $1 tier (pure|mock), $2 Gradle task, $3 shard index, $4 size.
run_shard() {
    local t="$1" task="$2" k="$3" shard_size="$4" label log state rc
    label="$(printf '%s-shard%02d' "$t" "$k")"
    log="$COV/logs/$label.log"
    state="$COV/state/$label.rc"
    if [ -f "$state" ]; then
        rc="$(cat "$state")"
        echo "coverage-report: $label already ran (exit $rc), keeping its data"
    else
        echo "coverage-report: $label starting $(date '+%H:%M:%S')"
        "$GUARD" "$task" -Pcoverage -PcoverageShard="$k" -PcoverageShardSize="$shard_size" > "$log" 2>&1
        rc=$?
        # 75 = lock timeout, 76 = low memory: the shard never ran, so leave it to be retried.
        if [ "$rc" -eq 75 ] || [ "$rc" -eq 76 ]; then
            echo "coverage-report: $label did not run (gradle-guard exit $rc); rerun the script to retry it" >&2
            failed_shards+=("$label(not run, exit $rc)")
            return
        fi
        echo "$rc" > "$state"
    fi
    [ "$rc" -eq 0 ] || failed_shards+=("$label(exit $rc)")
    # The runner's own lines: JUnit's result and the skip count.
    awk '/^OK \(|^Tests run:|^Skipped tests:/ {print "    " $0}' "$log"
}

if [ "$report_only" -eq 0 ]; then
    plan="$COV/state/shards.txt"
    # The class lists live in build.gradle; ask Gradle for their sizes instead of parsing it.
    "$GUARD" coverageShards -q -Pcoverage > "$COV/logs/plan.log" 2>&1 \
        || { echo "coverage-report: could not read the shard plan, see $COV/logs/plan.log" >&2; exit 1; }
    awk '$1 == "coverage-shards" {print $2, $3}' "$COV/logs/plan.log" > "$plan"
    [ -s "$plan" ] || { echo "coverage-report: empty shard plan, see $COV/logs/plan.log" >&2; exit 1; }
    while read -r t classes; do
        [ "$tier" = all ] || [ "$tier" = "$t" ] || continue
        case "$t" in
            pure) task=runPureTests; size="$pure_shard_size" ;;
            mock) task=runMockTests; size="$mock_shard_size" ;;
            *) continue ;;
        esac
        shards=$(( (classes + size - 1) / size ))
        echo "coverage-report: $t tier: $classes classes in $shards shards of $size"
        for ((k = 0; k < shards; k++)); do
            run_shard "$t" "$task" "$k" "$size"
        done
    done < "$plan"
fi

if [ -n "$instrumented_dir" ]; then
    echo "coverage-report: merging instrumented .ec files from $instrumented_dir"
    "$GUARD" coverageMergeInstrumented -Pcoverage -PinstrumentedDir="$(cd "$instrumented_dir" && pwd)" \
        > "$COV/logs/instrumented-merge.log" 2>&1 \
        || { echo "coverage-report: instrumented merge failed, see $COV/logs/instrumented-merge.log" >&2; exit 1; }
    awk '/coverageMergeInstrumented:/ {print "    " $0}' "$COV/logs/instrumented-merge.log"
fi

echo "coverage-report: merging execution data"
"$GUARD" coverageReport -Pcoverage > "$COV/logs/report.log" 2>&1 \
    || { echo "coverage-report: report failed, see $COV/logs/report.log" >&2; exit 1; }
python3 "$SCRIPT_DIR/coverage-gaps.py" --xml "$COV/report/jacoco.xml" --since "$since" \
    --out "$COV/report/gaps.tsv" --markdown "$COV/report/summary.md" || exit 1

# Test and skip totals over every shard log present (JUnit prints one result line per JVM).
awk '
    /^OK \(/                { gsub(/[^0-9]/, "", $2); run += $2 }
    /^Tests run:/           { gsub(/,/, ""); run += $3; failures += $5 }
    /^Skipped tests:/       { skipped += $3 }
    END { printf "coverage-report: %d tests run, %d failed, %d skipped (names: build/coverage/skips/*.tsv)\n", run, failures, skipped }
' "$COV"/logs/pure-shard*.log "$COV"/logs/mock-shard*.log 2>/dev/null
echo "coverage-report: report in $COV/report (html/index.html, gaps.tsv, summary.md)"

if [ "${#failed_shards[@]}" -gt 0 ]; then
    echo "coverage-report: shards with failures: ${failed_shards[*]} (logs in $COV/logs)" >&2
    exit 1
fi
