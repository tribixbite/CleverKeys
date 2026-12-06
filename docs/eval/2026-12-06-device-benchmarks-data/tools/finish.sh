#!/data/data/com.termux/files/usr/bin/bash
# finish.sh PHONE "RESTORE SUMMARY" : after the backup was restored into a fresh RC1 install,
# remove what the benchmark left (my Chrome tab, the fake clipboard files, the re-export, tmp
# files), put every recorded setting back, read them back, go HOME, append the IN row.
PHONE=$1; SUMMARY=$2; . "$(dirname "$0")/lib.sh"
set -u
TOOLS="$BENCH/tools"; ST="$BENCH/$PHONE/state-before.txt"
val() { awk -F= -v k="$1" '$1==k {sub(/^[^=]*=/, ""); print; exit}' "$ST"; }
put() { # namespace key value ("null" = unset)
  case "$3" in *"'"*) echo "cannot restore $2 safely"; return 1 ;; esac
  if [ "$3" = null ] || [ -z "$3" ]; then s settings delete "$1" "$2" >/dev/null; else s "settings put $1 $2 '$3'"; fi
}
# Chrome: close the bench tab, list what is left
a forward tcp:$CDPPORT localabstract:chrome_devtools_remote >/dev/null
[ -f "$BENCH/$PHONE/tab.txt" ] && node "$TOOLS/cdp.mjs" "$CDPPORT" close "$(cat "$BENCH/$PHONE/tab.txt")" >/dev/null 2>&1
node "$TOOLS/cdp.mjs" "$CDPPORT" list > "$BENCH/$PHONE/tabs-after.txt" 2>&1
a forward --remove tcp:$CDPPORT
# files
s 'rm -f /sdcard/Download/bench-clip-500k.json /sdcard/Download/bench-clip-5m.json /data/local/tmp/ck-*'
# settings
put secure enabled_input_methods "$(val enabled)"
s ime set "$(val ime)" >/dev/null
put system accelerometer_rotation "$(val accel)"
put system user_rotation "$(val user_rotation)"
put global stay_on_while_plugged_in "$(val stay_on)"
put global verifier_verify_adb_installs "$(val verifier)"
diffs=""
for kv in "secure default_input_method ime" "secure enabled_input_methods enabled" "system accelerometer_rotation accel" \
          "system user_rotation user_rotation" "global stay_on_while_plugged_in stay_on" "global verifier_verify_adb_installs verifier"; do
  set -- $kv; cur=$(s settings get "$1" "$2"); want=$(val "$3")
  [ "$cur" = "$want" ] || diffs="$diffs $2 was '$want' now '$cur';"
done
s input keyevent KEYCODE_HOME
echo "tabs before:"; cat "$BENCH/$PHONE/tabs-before.txt"; echo "tabs after:"; cat "$BENCH/$PHONE/tabs-after.txt"
echo "settings diffs: ${diffs:-none}"
readback="${diffs:-every recorded setting read back identical (default IME, enabled IMEs, rotation accel/user, stay-awake, Play Protect adb check)}"
row="| IN | CleverKeys (agent, Opus 5.5, bench) | $(date '+%Y-%m-%d %H:%M %Z') | benchmarks done (v1.5.0, pre-memory 220a5c0d1, RC1). tribixbite.cleverkeys is now a FRESH RC1 install (v2.0.0-rc.1, release-signed) with the 17:1x full backup restored through Settings: $SUMMARY. $readback. My Chrome bench tab closed (other tabs untouched), fake clipboard files and tmp files removed, launcher in front. |"
printf '%s\n' "$row" > "$BENCH/$PHONE/.row"
a push "$BENCH/$PHONE/.row" /data/local/tmp/ck-row >/dev/null && s 'cat /data/local/tmp/ck-row >> /sdcard/agent-sharing.md; rm /data/local/tmp/ck-row'
s tail -n 1 /sdcard/agent-sharing.md
