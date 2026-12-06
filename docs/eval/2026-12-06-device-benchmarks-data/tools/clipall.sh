#!/data/data/com.termux/files/usr/bin/bash
# clipall.sh PHONE BUILD [FIRST] : clip.sh for 500k then 5m, reps FIRST..5 (private copy of clip.sh)
PHONE=$1; B=$2; F=${3:-1}
D="$(cd "$(dirname "$0")" && pwd)"; SNAP="$D/clip-run-$PHONE-$$.sh"; cp "$D/clip.sh" "$SNAP"
for size in 500k 5m; do for r in $(seq "$F" 5); do
  "$SNAP" "$PHONE" "$B" $size $r > "$D/../$PHONE/$B-clip-$size-r$r.log" 2>&1
  echo "$PHONE $B clip $size r$r exit $?" >> "$D/../$PHONE/reps.log"
done; done
rm -f "$SNAP"; echo "$PHONE $B clip DONE" >> "$D/../$PHONE/reps.log"
