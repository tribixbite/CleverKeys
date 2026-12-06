#!/data/data/com.termux/files/usr/bin/bash
# ui.sh PHONE CMD ARGS : small UI driver for CleverKeys Settings
#   settings              open Settings fresh (clear task)
#   search TEXT           type TEXT in "Search settings…"
#   tap REGEX [FOCUS] [N] tap the N-th node matching REGEX, guarded on FOCUS (default SettingsActivity)
#   list                  list the current screen's nodes
#   scroll                swipe the page up by ~half a screen (at x = 64% width)
#   hideime               BACK only if a keyboard is shown (a tap must never land on it)
#   back                  KEYCODE_BACK (guarded on CleverKeys focus)
PHONE=$1; CMD=$2; shift 2; . "$(dirname "$0")/lib.sh"
case "$CMD" in
  settings) s am start -W -f 0x10008000 -n $PKG/.SettingsActivity >/dev/null; sleep 2; focus ;;
  search) uitap 'Search settings(…|\.\.\.)' SettingsActivity && sleep 1 && guard SettingsActivity && s input text "$(echo "$1" | sed 's/ /%s/g')"; sleep 2 ;;
  tap) uitap "$1" "${2:-SettingsActivity}" "${3:-0}" ;;
  list) python3 -I "$BENCH/tools/uifind.py" "$(uidump)" --list ;;
  scroll) H=$(s wm size | awk -F'x' 'END {print $2+0}'); W=$(s wm size | awk -F'[ x]' 'END {print $(NF-1)+0}')
          guard tribixbite.cleverkeys && s input swipe $((W*64/100)) $((H*70/100)) $((W*64/100)) $((H*30/100)) 400 ;;
  scrollup) H=$(s wm size | awk -F'x' 'END {print $2+0}'); W=$(s wm size | awk -F'[ x]' 'END {print $(NF-1)+0}')
          guard tribixbite.cleverkeys && s input swipe $((W*64/100)) $((H*45/100)) $((W*64/100)) $((H*75/100)) 400 ;;
  hideime) if s dumpsys input_method | rg -q 'mInputShown=true'; then guard tribixbite.cleverkeys && s input keyevent KEYCODE_BACK; sleep 1; fi ;;
  back) guard tribixbite.cleverkeys && s input keyevent KEYCODE_BACK ;;
esac
