#!/data/data/com.termux/files/usr/bin/bash
# buildrun.sh PHONE BUILD APK : the whole sequence for one build on one phone:
# fresh install, geometry calibration (rows before and after the suggestion bar first shows),
# config A x5, config B (Settings UI) x5, dictionary add, clipboard imports. Uses private copies.
PHONE=$1; B=$2; APK=$3
D="$(cd "$(dirname "$0")" && pwd)"; L="$D/../$PHONE/reps.log"
echo "$PHONE $B start $(date +%T)" >> "$L"
"$D/install.sh" "$PHONE" "$APK" > "$D/../$PHONE/$B-install.log" 2>&1
W=$(awk '{print $1}' "$D/../$PHONE/geom-v150.txt")
out=$("$D/calib.sh" "$PHONE" "$B" "$(cut -d' ' -f2- "$D/../$PHONE/geom-v150-cold.txt" 2>/dev/null || cut -d' ' -f2- "$D/../$PHONE/geom-v150.txt")" 2>&1)
echo "$out" > "$D/../$PHONE/$B-calib.log"
# the last 4 bands of each rows.py block (first block: before input, second: after one letter)
pre=$(echo "$out" | awk '/^bg/ {b++} b==1 && /^[0-9]+ [0-9]+ [0-9]+ [0-9]+$/ {print $3}' | tail -4 | tr '\n' ' ')
post=$(echo "$out" | awk '/^bg/ {b++} b==2 && /^[0-9]+ [0-9]+ [0-9]+ [0-9]+$/ {print $3}' | tail -4 | tr '\n' ' ')
echo "$W $pre" | sed 's/ *$//' > "$D/../$PHONE/geom-$B-cold.txt"
echo "$W $post" | sed 's/ *$//' > "$D/../$PHONE/geom-$B.txt"
echo "$PHONE $B geom cold [$(cat "$D/../$PHONE/geom-$B-cold.txt")] after-bar [$(cat "$D/../$PHONE/geom-$B.txt")]" >> "$L"
"$D/reps.sh" "$PHONE" "$B" A 1 5
"$D/langB.sh" "$PHONE" > "$D/../$PHONE/$B-langB.log" 2>&1
echo "$PHONE $B langB: $(rg -c 'Toggle between' "$D/../$PHONE/$B-langB.log") toggles; $(rg -o "Toggle between [^']*" "$D/../$PHONE/$B-langB.log" | tr '\n' ';')" >> "$L"
"$D/reps.sh" "$PHONE" "$B" B 1 5
"$D/dictadd.sh" "$PHONE" "$B" B > "$D/../$PHONE/dictadd-$B.log" 2>&1
"$D/clipall.sh" "$PHONE" "$B"
echo "$PHONE $B ALLDONE $(date +%T)" >> "$L"
