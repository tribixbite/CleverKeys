#!/data/data/com.termux/files/usr/bin/bash
# langB.sh PHONE : language configuration B through the Settings UI (Multi-Language section):
# Multi-Language on, primary English, secondary Spanish, alternate primary French, alternate
# secondary German. Works on the 1.5.0 and 2.0 settings screens (same titles, Compose dropdowns
# open a "Pop-Up Window"). Prints the section's final state.
PHONE=$1; . "$(dirname "$0")/lib.sh"
set -u
UI="$(dirname "$0")/ui.sh"
F="$BENCH/tools/uifind.py"
# scroll until REGEX (optionally --below TITLE) is on screen in the top 85 % (never under a keyboard)
reveal() {
  local H; H=$(s wm size | awk -F'x' 'END {print $2+0}')
  for i in 1 2 3 4 5 6 7 8; do
    local xy; xy=$(python3 -I "$F" "$(uidump)" "$@" 2>/dev/null)
    if [ -n "$xy" ] && [ "${xy#* }" -lt $((H * 85 / 100)) ] && [ "${xy#* }" -gt $((H * 8 / 100)) ]; then echo "$xy"; return 0; fi
    "$UI" "$PHONE" scroll; sleep 1.5
  done
  return 1
}
tapxy() { sleep 1; guard "$2" && s input tap $1; sleep 2; }
pick() { # pick TITLE OPTION_REGEX : open the dropdown below TITLE and choose the option
  local xy; xy=$(reveal --below "$1" '(None|English|[A-Z][a-z]+ \([^ ]+\))') || { echo "no dropdown below $1"; return 1; }
  tapxy "$xy" SettingsActivity
  local o; o=$(python3 -I "$F" "$(uidump)" "$2") || { echo "no option $2"; return 1; }
  tapxy "$o" 'Pop-Up'
}
"$UI" "$PHONE" settings >/dev/null
"$UI" "$PHONE" search 'Enable Multi'
"$UI" "$PHONE" tap 'Enable Multi-Language'; sleep 3
"$UI" "$PHONE" hideime
# the switch: on when the "Primary Language" row is shown
if ! python3 -I "$F" "$(uidump)" 'Primary Language' >/dev/null; then
  xy=$(reveal 'Enable Multi-Language') && tapxy "$xy" SettingsActivity
fi
pick 'Secondary Language' 'Spanish.*'
pick 'Alternate Primary' 'French.*'
pick 'Alternate Secondary' 'German.*'
python3 -I "$F" "$(uidump)" --list | rg 'Toggle between|Language|Spanish|French|German|English'
