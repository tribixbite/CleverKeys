#!/data/data/com.termux/files/usr/bin/bash
# clip.sh PHONE BUILD SIZE REP   (SIZE = 500k | 5m)
# One clipboard-import repetition from a clean app: `pm clear` of the app under test (same state as
# the approved fresh install; the default IME is selected again), Settings → Backup & Restore →
# Import Clip → pick /sdcard/Download/bench-clip-SIZE.json in the system picker. Import time =
# picker tap -> the result dialog's window (dumpsys window polling, ~0.3 s steps), confirmed by its
# text (uiautomator). Then, in a fresh bench tab: meminfo with the keyboard shown, open the
# clipboard pane (short swipe down-left on Ctrl), gfxinfo framestats after the gesture, meminfo
# with the pane open, a screenshot of the pane. Output: $BENCH/PHONE/BUILD/clip/SIZE-rREP/
PHONE=$1; BUILD=$2; SIZE=$3; REP=$4; . "$(dirname "$0")/lib.sh"
set -u
TOOLS="$BENCH/tools"; UI="$TOOLS/ui.sh"; F="$TOOLS/uifind.py"
O="$BENCH/$PHONE/$BUILD/clip/$SIZE-r$REP"; mkdir -p "$O"
GEOM="$(cat "$BENCH/$PHONE/geom-$BUILD.txt")"; read -r W R1 R2 R3 R4 <<<"$GEOM"
H=$(s wm size | awk -F'x' 'END {print $2+0}')
cdp() { node "$TOOLS/cdp.mjs" "$CDPPORT" "$@"; }
log() { echo "[$PHONE $BUILD clip $SIZE r$REP $(date +%T)] $*" | tee -a "$O/clip.log"; }
nowns() { s 'date +%s%N'; }
reveal() {
  for i in 1 2 3 4 5 6 7 8 9 10; do
    local xy; xy=$(python3 -I "$F" "$(uidump)" "$@" 2>/dev/null)
    if [ -n "$xy" ] && [ "${xy#* }" -lt $((H * 85 / 100)) ] && [ "${xy#* }" -gt $((H * 8 / 100)) ]; then echo "$xy"; return 0; fi
    "$UI" "$PHONE" scroll >/dev/null; sleep 1.2
  done
  # past it (RC1's longer page ends with the target below 85 %): come back up in small steps
  for i in 1 2 3 4 5 6; do
    "$UI" "$PHONE" scrollup >/dev/null; sleep 1.2
    local xy; xy=$(python3 -I "$F" "$(uidump)" "$@" 2>/dev/null)
    if [ -n "$xy" ] && [ "${xy#* }" -lt $((H * 85 / 100)) ] && [ "${xy#* }" -gt $((H * 8 / 100)) ]; then echo "$xy"; return 0; fi
  done
  return 1
}
tapxy() { sleep 1; guard "$2" && s input tap $1; }

# ── clean app ──
s pm clear $PKG >/dev/null
s ime enable $CKIME >/dev/null; s ime set $CKIME >/dev/null
# ── import through Settings ──
for i in 1 2 3; do  # right after Dictionary Manager runs, the first launch can leave Chrome in front
  "$UI" "$PHONE" settings >/dev/null; sleep 1
  [[ "$(focus)" == *SettingsActivity* ]] && break
  s input keyevent KEYCODE_HOME; sleep 2
done
if ! xy=$(reveal 'Import Clip'); then
  xy=$(reveal '💾 Backup & Restore') && tapxy "$xy" SettingsActivity; sleep 2
  xy=$(reveal 'Import Clip') || { log "no Import Clip button"; exit 1; }
fi
tapxy "$xy" SettingsActivity; sleep 3
guard documentsui || { log "picker not shown"; exit 1; }
if ! xy=$(python3 -I "$F" "$(uidump)" "bench-clip-$SIZE.json"); then
  # a long Downloads folder (Note10+): use the picker's own search
  uitap 'Search' documentsui; sleep 1.5
  guard documentsui && s input text "bench-clip-$SIZE"; sleep 0.5; s input keyevent KEYCODE_ENTER; sleep 3
  xy=$(python3 -I "$F" "$(uidump)" "bench-clip-$SIZE.json") || { log "file not listed in picker"; exit 1; }
fi
sleep 1; guard documentsui || exit 1
t0=$(nowns); s input tap $xy
t_win=NA
for i in $(seq 1 200); do
  n=$(s 'dumpsys window windows' | rg -o 'Window\{[0-9a-f]+ u0 tribixbite.cleverkeys/[^}]*\}' | sort -u | wc -l)
  if [ "$n" -ge 2 ]; then t_win=$(( ($(nowns) - t0) / 1000000 )); break; fi
done
t_ui=NA; text=""
for i in $(seq 1 60); do
  text=$(python3 -I "$F" "$(uidump)" --list | rg -i "import (successful|complete)|imported|failed|error" | tr '\n' ' ')
  if [[ "$text" == *Imported* || "$text" == *mported:* || "$text" == *ailed* ]]; then t_ui=$(( ($(nowns) - t0) / 1000000 )); break; fi
done
log "import: window ${t_win} ms, text seen ${t_ui} ms: $(echo "$text" | cut -c1-300)"
echo "$t_win,$t_ui,\"$(echo "$text" | tr -d '"' | cut -c1-400)\"" > "$O/import.csv"
s "logcat -d -v epoch -t 2000" | rg -i 'Imported clipboard|Import complete|truncat' > "$O/import-logcat.txt"
echo "t0_ns=$t0" >> "$O/import-logcat.txt"
xy=$(python3 -I "$F" "$(uidump)" 'OK') && tapxy "$xy" SettingsActivity
# ── pane open ──
a forward tcp:$CDPPORT localabstract:chrome_devtools_remote >/dev/null
a push "$TOOLS/inj.dex" /data/local/tmp/ck-inj.dex >/dev/null
s am start -n com.android.chrome/com.google.android.apps.chrome.Main >/dev/null 2>&1; sleep 1.5
[ -f "$BENCH/$PHONE/tab.txt" ] && cdp close "$(cat "$BENCH/$PHONE/tab.txt")" >/dev/null 2>&1
TID=$(cdp create "$(node "$TOOLS/page.mjs")"); echo "$TID" > "$BENCH/$PHONE/tab.txt"; sleep 2.5
guard com.android.chrome || exit 1
s input tap $((W/2)) $((H*18/100)); sleep 3
s dumpsys meminfo $PKG > "$O/mem-before-pane.txt"
CX=$(( W * 92 / 1000 )); CY=${R4%.*}
printf 'swipe pane 10 %s %s %s %s\n' "$CX" "$((CY - 14))" "$((CX - 53))" "$((CY + 46))" > "$O/pane.txt"
a push "$O/pane.txt" /data/local/tmp/ck-$PHONE-pane.txt >/dev/null
s dumpsys gfxinfo $PKG reset >/dev/null
guard com.android.chrome || exit 1
s "CLASSPATH=/data/local/tmp/ck-inj.dex app_process / Inj /data/local/tmp/ck-$PHONE-pane.txt" > "$O/pane.out"
sleep 3
s dumpsys gfxinfo $PKG framestats > "$O/pane-framestats.txt"
up=$(awk '/^UP/ {print $4}' "$O/pane.out")
echo "$(python3 -I "$TOOLS/framesafter.py" "$O/pane-framestats.txt" "$up")" > "$O/pane-frames.txt"
s dumpsys meminfo $PKG > "$O/mem-pane-open.txt"
shot "clip-$BUILD-$SIZE-r$REP" >/dev/null; cp "$BENCH/$PHONE/shots/clip-$BUILD-$SIZE-r$REP-s.jpg" "$O/pane.jpg"
log "pane frames (n first settle maxframe): $(cat "$O/pane-frames.txt"); pss $(awk '/TOTAL PSS/ {print $3}' "$O/mem-pane-open.txt")"
# close the pane again (same gesture toggles it) and hide the keyboard
guard com.android.chrome && s "CLASSPATH=/data/local/tmp/ck-inj.dex app_process / Inj /data/local/tmp/ck-$PHONE-pane.txt" >/dev/null
cdp eval "$TID" 't.blur();1' >/dev/null
