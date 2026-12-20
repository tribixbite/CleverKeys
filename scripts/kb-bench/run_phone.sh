#!/data/data/com.termux/files/usr/bin/bash
# run_phone.sh PHONE [LIMIT] [REPS] [KEYBOARDS...]
# The whole accuracy + load matrix for one phone, every keyboard in the same order.
#   LIMIT  items per set (0 = all; the pilot used a small number)
#   REPS   cold/warm load repetitions per keyboard
# Calibrates a keyboard first if it has no geometry file yet, and always re-verifies it (a-z
# must type exactly) before measuring. Take the phone in /sdcard/agent-sharing.md and run
# `kbbench.py --phone PHONE snapshot` before, `restore` after (this script does neither).
set -uo pipefail
PHONE=$1; LIMIT=${2:-0}; REPS=${3:-5}; shift 3 2>/dev/null || shift $#
KBS=("$@"); [ ${#KBS[@]} -gt 0 ] || KBS=(cleverkeys gboard swiftkey futo heliboard)
D="$(cd "$(dirname "$0")" && pwd)"
OUT="$D/../../docs/eval/2026-12-2x-keyboard-bench-data/$PHONE"
K=(python3 -I "$D/kbbench.py" --phone "$PHONE")
mkdir -p "$OUT"; LOG="$OUT/run.log"
say() { echo "$(date '+%F %T') $*" | tee -a "$LOG"; }
lim=(); [ "$LIMIT" -gt 0 ] && lim=(--limit "$LIMIT")
"${K[@]}" builds >>"$LOG" 2>&1
for kb in "${KBS[@]}"; do
  say "== $kb"
  "${K[@]}" setup "$kb" >>"$LOG" 2>&1 || { say "$kb: setup failed"; continue; }
  if [ ! -f "$OUT/geometry-$kb.json" ]; then
    "${K[@]}" calibrate "$kb" >>"$LOG" 2>&1 || { say "$kb: calibrate failed"; continue; }
  fi
  "${K[@]}" verify "$kb" 2>&1 | tee -a "$LOG" | rg -q ': OK ' || { say "$kb: verify failed"; continue; }
  "${K[@]}" load "$kb" --reps "$REPS" >>"$LOG" 2>&1 || say "$kb: load failed"
  "${K[@]}" setup "$kb" >>"$LOG" 2>&1
  for ms in "tap typos" "tap contractions" "tap long" "tap short" "tap sentences" \
            "synth contractions" "synth long" "synth short" "synth sentences" \
            "synthflat contractions" "synthflat long" "synthflat short" "synthflat sentences" \
            "replay contractions" "replay long" "replay short" "replay sentences"; do
    # shellcheck disable=SC2086
    "${K[@]}" run "$kb" $ms "${lim[@]}" 2>&1 | tee -a "$LOG" | tail -1 || say "$kb $ms failed"
  done
done
python3 -I "$D/kbbench.py" score >>"$LOG" 2>&1
say "done"
