#!/data/data/com.termux/files/usr/bin/bash
# Shared helpers for the 2026-12-06 device benchmarks. Source with PHONE=pixel|saga|note set.
# Every adb call is wrapped in `timeout -s KILL` (plain TERM is ignored by Bash-tool children).
BENCH=/data/data/com.termux/files/home/claudetmp/claude-10364/-data-data-com-termux-files-home-git-swype-cleverkeys/570ce074-be82-40ec-8d41-e026f66f39c5/scratchpad/bench
case "$PHONE" in
  pixel) ADBA=(-s 192.168.0.216:5555); CDPPORT=9301 ;;
  saga)  ADBA=(-P 5038 -s 192.168.0.224:5555); CDPPORT=9302 ;;
  note)  ADBA=(-P 5038 -s 192.168.0.55:5555); CDPPORT=9303 ;;
  *) echo "PHONE must be pixel|saga|note" >&2; return 1 2>/dev/null || exit 1 ;;
esac
PKG=tribixbite.cleverkeys
CKIME=tribixbite.cleverkeys/.CleverKeysService
HOSTBOOT=$(cat /proc/sys/kernel/random/boot_id)

a() { timeout -s KILL "${T:-60}" adb "${ADBA[@]}" "$@" </dev/null; }
s() { a shell "$@" | tr -d '\r'; }
focus() { s dumpsys window | awk '/mCurrentFocus/ && !d {print; d=1}'; }
# Refuse to inject unless the focused window belongs to $1 (a package or activity substring).
guard() {
  local f; f="$(focus)"
  [[ "$f" == *"$1"* ]] || { echo "GUARD FAIL: wanted $1, focus is: $f" >&2; return 1; }
  [ "$(s cat /proc/sys/kernel/random/boot_id)" != "$HOSTBOOT" ] || { echo "GUARD: host phone" >&2; return 1; }
}
# uiautomator dump of the current screen into $BENCH/$PHONE/ui.xml; prints the path
uidump() {
  mkdir -p "$BENCH/$PHONE"
  s uiautomator dump /data/local/tmp/ck-ui.xml >/dev/null 2>&1
  a pull /data/local/tmp/ck-ui.xml "$BENCH/$PHONE/ui.xml" >/dev/null 2>&1
  echo "$BENCH/$PHONE/ui.xml"
}
# centre "x y" of the first node whose text or content-desc matches regex $1 (python, -I)
uifind() {
  local f; f="$(uidump)"
  python3 -I "$BENCH/tools/uifind.py" "$f" "$1" "${2:-0}"
}
# tap the node matching $1 after checking focus contains $2
uitap() {
  local xy; xy="$(uifind "$1" "${3:-0}")" || { echo "uitap: no node /$1/" >&2; return 1; }
  [ -n "$xy" ] || { echo "uitap: no node /$1/" >&2; return 1; }
  sleep 1   # a tap right after `uiautomator dump` is dropped (Saga/Pixel, 2026-12-05)
  guard "$2" || return 1
  s input tap $xy
}
shot() { # shot NAME : screenshot, downscaled to < 2000 px, in $BENCH/$PHONE/shots
  mkdir -p "$BENCH/$PHONE/shots"
  a exec-out screencap -p > "$BENCH/$PHONE/shots/$1.png"
  python3 -I -c "
from PIL import Image; import sys
p=sys.argv[1]; im=Image.open(p); w,h=im.size; sc=min(1.0,1000/max(w,h))
im.convert('RGB').resize((int(w*sc),int(h*sc))).save(p.replace('.png','-s.jpg'),quality=80)
print(p.replace('.png','-s.jpg'), w, h, sc)" "$BENCH/$PHONE/shots/$1.png"
}
