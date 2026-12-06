#!/data/data/com.termux/files/usr/bin/bash
# calib.sh PHONE BUILD : open a bench tab, show the keyboard, screenshot, print row bands.
PHONE=$1; BUILD=$2; . "$(dirname "$0")/lib.sh"
TOOLS="$BENCH/tools"; cdp() { node "$TOOLS/cdp.mjs" "$CDPPORT" "$@"; }
a forward tcp:$CDPPORT localabstract:chrome_devtools_remote >/dev/null
[ -f "$BENCH/$PHONE/tabs-before.txt" ] || cdp list > "$BENCH/$PHONE/tabs-before.txt"
[ -f "$BENCH/$PHONE/tab.txt" ] && cdp close "$(cat "$BENCH/$PHONE/tab.txt")" >/dev/null 2>&1
s am start -n com.android.chrome/com.google.android.apps.chrome.Main >/dev/null 2>&1; sleep 1.5
TID=$(cdp create "$(node "$TOOLS/page.mjs")"); echo "$TID" > "$BENCH/$PHONE/tab.txt"; sleep 2.5
H=$(s wm size | awk -F'x' 'END {print $2+0}'); W=$(s wm size | awk -F'[ x]' 'END {print $(NF-1)+0}')
guard com.android.chrome || exit 1
s input tap $((W/2)) $((H*18/100)); sleep 2.5
shot "cal-$BUILD"
python3 -I "$TOOLS/rows.py" "$BENCH/$PHONE/shots/cal-$BUILD.png" $((H/2))
echo "W=$W H=$H"
# second shot after one tapped letter (the suggestion bar appears with the first input and can
# move the keyboard): pass the pre-bar rows as $3 = "r1 r2 r3 r4" to tap "t" with them
if [ -n "${3:-}" ]; then
  python3 -I "$TOOLS/gen.py" "$W $3" tapw t > "$BENCH/$PHONE/cal-t.txt"
  a push "$TOOLS/inj.dex" /data/local/tmp/ck-inj.dex >/dev/null
  a push "$BENCH/$PHONE/cal-t.txt" /data/local/tmp/ck-cal.txt >/dev/null
  guard com.android.chrome && s 'CLASSPATH=/data/local/tmp/ck-inj.dex app_process / Inj /data/local/tmp/ck-cal.txt'
  sleep 1.5; shot "cal-$BUILD-bar"
  python3 -I "$TOOLS/rows.py" "$BENCH/$PHONE/shots/cal-$BUILD-bar.png" $((H/2))
fi
