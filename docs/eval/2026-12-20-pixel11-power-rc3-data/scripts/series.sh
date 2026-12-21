#!/data/data/com.termux/files/usr/bin/bash
# series.sh <build-tag> <rounds> [first-round] — per round: keyboard-shown idle, typing, keyboard-hidden idle,
# 90 s each, 45 s settle before each run.
D="$(cd "$(dirname "$0")" && pwd)"; TAG=$1; N=$2; R0=${3:-1}
settle() { local e=$((SECONDS+45)); while [ $SECONDS -lt $e ]; do sleep 1; done; }
for r in $(seq $R0 $((R0 + N - 1))); do
  "$D/prep.sh" shown || exit 2; settle; "$D/scenario.sh" "$TAG-idle-shown-$r" 90 - 1 | tail -c 400; echo
  "$D/prep.sh" shown || exit 2; settle; "$D/scenario.sh" "$TAG-typing-$r" 90 "$D/typing11.txt" 1 | tail -c 400; echo
  "$D/prep.sh" hidden || exit 2; settle; "$D/scenario.sh" "$TAG-hidden-$r" 90 - 0 | tail -c 400; echo
done
"$D/prep.sh" shown
