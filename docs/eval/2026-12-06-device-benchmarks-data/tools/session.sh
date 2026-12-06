#!/data/data/com.termux/files/usr/bin/bash
# session.sh PHONE BUILD CONFIG REP
# One benchmark repetition on one phone, from a dead keyboard process:
#  1. fresh Chrome tab (opened via CDP; the previous session's tab is closed);
#  2. cold start: textarea blurred, `am force-stop` twice (the first one makes Android fall back
#     to another IME and the system restarts the bound process once; the second leaves it dead),
#     tap the textarea (fallback IME shows), then on the phone `ime set` CleverKeys with the
#     field focused, wait for onShown, swipe "the" -> logcat (Start proc, onShown) + page clock;
#  3. meminfo with the keyboard shown (fresh), gfxinfo reset;
#  4. 20 swipe words, then 10 misspellings typed by taps + space (page event clock);
#  5. meminfo after the script, gfxinfo; blur (keyboard hidden), 30 s idle, meminfo hidden.
# Output: $BENCH/$PHONE/$BUILD/$CONFIG/r$REP/
PHONE=$1; BUILD=$2; CONFIG=$3; REP=$4; . "$(dirname "$0")/lib.sh"
set -u
TOOLS="$BENCH/tools"
O="$BENCH/$PHONE/$BUILD/$CONFIG/r$REP"; mkdir -p "$O"
GEOM="$(cat "$BENCH/$PHONE/geom-$BUILD.txt")"
# The keyboard can move once the suggestion bar first appears (Note10+: ~125 px up): the cold
# swipe uses geom-$BUILD-cold.txt when present (layout before any input), the rest geom-$BUILD.
GEOM_COLD="$GEOM"; [ -f "$BENCH/$PHONE/geom-$BUILD-cold.txt" ] && GEOM_COLD="$(cat "$BENCH/$PHONE/geom-$BUILD-cold.txt")"
read -r W R1 R2 R3 R4 <<<"$GEOM"
H=$(s wm size | awk -F'x' 'END {print $2+0}')   # the Override line when there is one
TAX=$(( ${W%.*} / 2 )); TAY=$(( H * 18 / 100 ))
SWIPEWORDS="the and that have with this from they know would there their what about which when make like time just"
TYPOS="teh adn taht recieve becuase wiht thier definately seperate freind"
log() { echo "[$PHONE $BUILD $CONFIG r$REP $(date +%T)] $*" | tee -a "$O/session.log"; }
cdp() { node "$TOOLS/cdp.mjs" "$CDPPORT" "$@"; }
inj() { # inj NAME : push $O/NAME.txt and run it with the injector, output to $O/NAME.out
  a push "$O/$1.txt" /data/local/tmp/ck-$PHONE-$1.txt >/dev/null
  guard com.android.chrome || return 1
  s "CLASSPATH=/data/local/tmp/ck-inj.dex app_process / Inj /data/local/tmp/ck-$PHONE-$1.txt" > "$O/$1.out"
}

a forward tcp:$CDPPORT localabstract:chrome_devtools_remote >/dev/null
a push "$TOOLS/inj.dex" /data/local/tmp/ck-inj.dex >/dev/null
# ── 1. fresh tab ──
[ -f "$BENCH/$PHONE/tab.txt" ] && cdp close "$(cat "$BENCH/$PHONE/tab.txt")" >/dev/null 2>&1
s am start -n com.android.chrome/com.google.android.apps.chrome.Main >/dev/null 2>&1; sleep 1.5
TID=$(cdp create "$(node "$TOOLS/page.mjs")"); echo "$TID" > "$BENCH/$PHONE/tab.txt"; sleep 2.5
guard com.android.chrome || { log "Chrome not in front"; exit 1; }
# ── 2. cold start ──
cdp eval "$TID" 't.blur();1' >/dev/null; sleep 1
s am force-stop $PKG; sleep 2; s am force-stop $PKG; sleep 2
pid=$(s pidof $PKG); [ -z "$pid" ] || { log "process still alive ($pid) after two force-stops"; }
# The field is focused first (the fallback IME shows), then the injector streams logcat, runs
# `ime set` (Android binds -> starts the process -> shows CleverKeys in the focused field) and
# waits for ImeTracker's onShown; 100 ms later it swipes "the". Process start is the bind, so this
# needs no tap timing: Start proc -> onShown is the keyboard's own cold start.
guard com.android.chrome || exit 1
s input tap "$TAX" "$TAY"; sleep 2.5
T_SINCE=$(s 'date +%s.%N' | cut -c1-14)
SDK=$(s getprop ro.build.version.sdk)
# Android 14+ logs ImeTracker onShown; older phones: poll the IME window's isVisible, then 600 ms
# (the Pixel's isVisible came ~340 ms before onShown). The first frame the keyboard drew
# (gfxinfo framestats, read right after) is the cross-version "shown" time.
{ if [ "$SDK" -ge 34 ]; then printf 'execshown cold %s ime set %s\nsleep 100\n' "$T_SINCE" "$CKIME"
  else printf 'execvis cold 600 ime set %s\n' "$CKIME"; fi
  python3 -I "$TOOLS/gen.py" "$GEOM_COLD" swipe cold the; } > "$O/cold.txt"
a push "$O/cold.txt" /data/local/tmp/ck-$PHONE-cold.txt >/dev/null
cdp eval "$TID" 'L=[];1' >/dev/null
guard com.android.chrome || exit 1
s "echo T_IME \$(date +%s.%N); CLASSPATH=/data/local/tmp/ck-inj.dex app_process / Inj /data/local/tmp/ck-$PHONE-cold.txt" > "$O/cold.out" 2>&1
sleep 4
cdp eval "$TID" 'JSON.stringify(L)' > "$O/cold-L.json"
t_ime=$(awk '/T_IME/ {print int($2) - 2}' "$O/cold.out")
s "logcat -d -v epoch -T $t_ime.000" | rg 'Start proc [0-9]+:tribixbite.cleverkeys/|ImeTracker|tribixbite|CleverKeys|Force stopping' > "$O/cold-logcat.txt"
s dumpsys gfxinfo $PKG framestats > "$O/cold-framestats.txt"
log "cold: $(tr '\n' ' ' < "$O/cold.out" | cut -c1-200)"
# ── 3. memory, shown, fresh ──
s dumpsys meminfo $PKG > "$O/mem-shown-fresh.txt"
s dumpsys gfxinfo $PKG reset > /dev/null
# ── 4. swipe + autocorrect scripts ──
python3 -I "$TOOLS/gen.py" "$GEOM" swipe "$REP" $SWIPEWORDS > "$O/swipe.txt"
cdp eval "$TID" 'L=[];1' >/dev/null
inj swipe || log "swipe injection refused"
sleep 2; cdp eval "$TID" 'JSON.stringify(L)' > "$O/swipe-L.json"
python3 -I "$TOOLS/gen.py" "$GEOM" type "$REP" $TYPOS > "$O/typo.txt"
cdp eval "$TID" 'L=[];1' >/dev/null
inj typo || log "typo injection refused"
sleep 2; cdp eval "$TID" 'JSON.stringify(L)' > "$O/typo-L.json"
cdp eval "$TID" 't.value' > "$O/final-text.txt"
# ── 5. memory after script, hidden ──
s dumpsys meminfo $PKG > "$O/mem-shown-after.txt"
s dumpsys gfxinfo $PKG > "$O/gfxinfo.txt"
cdp eval "$TID" 't.blur();1' >/dev/null
sleep 30
s dumpsys meminfo $PKG > "$O/mem-hidden.txt"
log "done: $(awk '/TOTAL PSS|TOTAL:/ {print; exit}' "$O/mem-hidden.txt")"
