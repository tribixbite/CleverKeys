#!/data/data/com.termux/files/usr/bin/bash
# fill.sh PHONE BUILD : re-run every clipboard rep of BUILD whose import was not measured or
# whose pane was not measured (failed runs are moved aside to x-<name>, never deleted).
PHONE=$1; B=$2
D="$(cd "$(dirname "$0")" && pwd)"; SNAP="$D/clip-fill-$PHONE-$$.sh"; cp "$D/clip.sh" "$SNAP"
for size in 500k 5m; do for r in 1 2 3 4 5; do
  o="$D/../$PHONE/$B/clip/$size-r$r"
  if [ ! -s "$o/import.csv" ] || [ ! -s "$o/pane-frames.txt" ] || rg -q '^NA' "$o/import.csv" 2>/dev/null; then
    [ -d "$o" ] && mv "$o" "$D/../$PHONE/$B/clip/x-$size-r$r-$(date +%H%M%S)"
    "$SNAP" "$PHONE" "$B" $size $r > "$D/../$PHONE/$B-clip-$size-r$r-fill.log" 2>&1
    echo "$PHONE $B clip $size r$r refill exit $?" >> "$D/../$PHONE/reps.log"
  fi
done; done
rm -f "$SNAP"
