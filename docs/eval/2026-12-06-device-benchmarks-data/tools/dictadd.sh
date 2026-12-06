#!/data/data/com.termux/files/usr/bin/bash
# dictadd.sh PHONE BUILD CONFIG : for each of 5 made-up words: swipe it once in the bench tab
# (baseline), add it through Dictionary Manager → Custom → "+ Add New Word" → ADD, time ADD -> the
# word listed in the Custom tab (uiautomator polling, ~1-2 s resolution), then return to the tab
# and swipe it up to 3 times: record each decode, its UP->field latency, and ADD -> first correct
# decode. Output: $BENCH/PHONE/BUILD/CONFIG/dictadd/
PHONE=$1; BUILD=$2; CONFIG=$3; . "$(dirname "$0")/lib.sh"
set -u
TOOLS="$BENCH/tools"; UI="$TOOLS/ui.sh"; F="$TOOLS/uifind.py"
O="$BENCH/$PHONE/$BUILD/$CONFIG/dictadd"; mkdir -p "$O"
GEOM="$(cat "$BENCH/$PHONE/geom-$BUILD.txt")"; read -r W R1 R2 R3 R4 <<<"$GEOM"
H=$(s wm size | awk -F'x' 'END {print $2+0}')
cdp() { node "$TOOLS/cdp.mjs" "$CDPPORT" "$@"; }
a forward tcp:$CDPPORT localabstract:chrome_devtools_remote >/dev/null
a push "$TOOLS/inj.dex" /data/local/tmp/ck-inj.dex >/dev/null
now() { s 'date +%s%N' | cut -c1-13; }
tab() { # bring the bench tab to the front with the keyboard shown
  s am start -n com.android.chrome/com.google.android.apps.chrome.Main >/dev/null 2>&1; sleep 1.5
  # a fresh tab each time: an empty field, so the tap puts the cursor at the end
  [ -f "$BENCH/$PHONE/tab.txt" ] && cdp close "$(cat "$BENCH/$PHONE/tab.txt")" >/dev/null 2>&1
  TID=$(cdp create "$(node "$TOOLS/page.mjs")"); echo "$TID" > "$BENCH/$PHONE/tab.txt"
  sleep 2; guard com.android.chrome || return 1
  s input tap $((W/2)) $((H*18/100)); sleep 2
}
swipe() { # swipe WORD TAG -> prints "latency_ms result"
  python3 -I "$TOOLS/gen.py" "$GEOM" swipe "$2" "$1" > "$O/sw.txt"
  a push "$O/sw.txt" /data/local/tmp/ck-$PHONE-dsw.txt >/dev/null
  cdp eval "$TID" 'L=[];1' >/dev/null
  guard com.android.chrome || return 1
  local up; up=$(s "CLASSPATH=/data/local/tmp/ck-inj.dex app_process / Inj /data/local/tmp/ck-$PHONE-dsw.txt" | awk '/^UP/ {print $3}')
  sleep 1.5
  cdp eval "$TID" "JSON.stringify(L)" | python3 -I -c "
import json,sys
L=json.loads(sys.stdin.read() or '[]'); up=float(sys.argv[1])
e=[x for x in L if x[1]=='i' and x[0]>up]
print('%.1f %s' % (e[0][0]-up, (e[0][2].split() or ['-'])[-1]) if e else 'NA -')" "$up"
}
echo "word,baseline,add_tap_ms,listed_after_ms,try1_latency,try1_result,try2_latency,try2_result,try3_latency,try3_result,add_to_first_correct_ms" > "$O/dictadd.csv"
for w in blorptank quixvane zembrook flintrask gravnolt; do
  tab || exit 1
  base=$(swipe $w base)
  "$UI" "$PHONE" settings >/dev/null
  "$UI" "$PHONE" tap 'Dictionary Manager' >/dev/null; sleep 3
  "$UI" "$PHONE" tap '(?i)custom.*' DictionaryManager; sleep 2
  "$UI" "$PHONE" tap '\+ Add New Word' DictionaryManager; sleep 2
  "$UI" "$PHONE" tap 'Enter word' DictionaryManager; sleep 1
  guard DictionaryManager && s input text "$w"; sleep 1
  "$UI" "$PHONE" hideime
  xy=$(python3 -I "$F" "$(uidump)" 'ADD|Add'); sleep 1
  guard DictionaryManager || exit 1
  t_add=$(now); s input tap $xy
  listed=NA
  for i in $(seq 1 15); do
    if python3 -I "$F" "$(uidump)" "$w" >/dev/null; then listed=$(( $(now) - t_add )); break; fi
  done
  row="$w,$(echo "$base" | tr ' ' '/'),$t_add,$listed"; first=NA
  tab || exit 1
  for k in 1 2 3; do
    r=$(swipe $w t$k); t_done=$(now)
    row="$row,${r% *},${r#* }"
    if [ "$first" = NA ] && [ "${r#* }" = "$w" ]; then first=$(( t_done - t_add )); fi
  done
  echo "$row,$first" | tee -a "$O/dictadd.csv"
done
