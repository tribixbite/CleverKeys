#!/data/data/com.termux/files/usr/bin/bash
# reps.sh PHONE BUILD CONFIG FIRST LAST : run session.sh for reps FIRST..LAST, log to $BENCH/PHONE/reps.log.
# Runs a private COPY of session.sh, so editing session.sh during a run cannot corrupt it.
PHONE=$1; B=$2; C=$3; F=$4; L=$5
D="$(cd "$(dirname "$0")" && pwd)"
SNAP="$D/session-run-$PHONE-$$.sh"; cp "$D/session.sh" "$SNAP"
for r in $(seq "$F" "$L"); do "$SNAP" "$PHONE" "$B" "$C" "$r" > "$D/../$PHONE/$B-$C-r$r.log" 2>&1; echo "$PHONE $B $C r$r exit $?" >> "$D/../$PHONE/reps.log"; done
rm -f "$SNAP"
echo "$PHONE $B $C DONE" >> "$D/../$PHONE/reps.log"
