#!/data/data/com.termux/files/usr/bin/bash
# voice_serial.sh : the whole voice benchmark, ONE PHONE AT A TIME (the phones sit side by side
# and hear each other's loudspeaker; kbbench.py also holds a host-wide lock per clip), and only
# from QUIET_END (no audible tests at night: maintainer, 2026-12-20). Per phone:
#   media volume to the playback level (only now), the Note10+'s Microphone access switch on,
#   CleverKeys with the tiny pack alone, FUTO, Gboard, SwiftKey, then the small pack imported
#   (CleverKeys then uses it) and CleverKeys again; then the original media volume and switch
#   are put back and read back. RECORD_AUDIO is granted per keyboard only for its clips and
#   revoked after (every keyboard's recorded original is "not granted": <phone>/record_audio-
#   before.txt).
# Mic positions were read from each phone's keyboard screenshots (<phone>/shots/kb-*.png).
set -uo pipefail
QUIET_END=${QUIET_END:-04:00}
D="$(cd "$(dirname "$0")" && pwd)"
DATA="$D/../../docs/eval/2026-12-21-keyboard-bench-data"
PACKS=${PACKS:-$HOME/claudetmp/kb-bench/dl-voicepacks}
V="$D/voice_phone.sh"
declare -A SER=([note]=192.168.0.111:5555 [saga]=192.168.0.202:5555 [pixel]=192.168.0.210:5555 [p11]=192.168.0.168:5555)
# playback volume (about two thirds of the range on each) and the pre-bench original
declare -A PLAY=([note]=10 [saga]=17 [pixel]=17)
declare -A ORIG=([note]=8 [saga]=9 [pixel]=9)

log() { echo "$(date '+%F %T') $*" | tee -a "$DATA/$1/voice.log"; }

# media volume: `cmd media_session volume --set` works on the Note10+ and the Pixel; the Saga
# ignores it, so there it is stepped with volume keys (silent: nothing is playing)
set_volume() {
  local ph=$1 want=$2 a=(adb -P 5038 -s "${SER[$1]}")
  "${a[@]}" shell cmd media_session volume --stream 3 --set "$want" </dev/null >/dev/null 2>&1
  local cur; cur=$("${a[@]}" shell cmd media_session volume --stream 3 --get </dev/null | tail -1 | awk '{print $4}')
  local n=0
  while [ "$cur" != "$want" ] && [ $n -lt 40 ]; do
    if [ "$cur" -lt "$want" ]; then "${a[@]}" shell input keyevent VOLUME_UP </dev/null
    else "${a[@]}" shell input keyevent VOLUME_DOWN </dev/null; fi
    cur=$("${a[@]}" shell cmd media_session volume --stream 3 --get </dev/null | tail -1 | awk '{print $4}')
    n=$((n + 1))
  done
  log "$ph" "media volume now $cur (wanted $want)"
}

# wait for the next QUIET_END (today's if still ahead, else tomorrow's), local time
target=$(date -d "today $QUIET_END" +%s)
[ "$(date +%s)" -lt "$target" ] || [ -n "${NO_WAIT:-}" ] || target=$(date -d "tomorrow $QUIET_END" +%s)
[ -n "${NO_WAIT:-}" ] && target=0
echo "$(date '+%F %T') waiting until $(date -d "@$target" '+%F %T')" >> "$DATA/voice-serial.log"
while [ "$(date +%s)" -lt "$target" ]; do sleep 60; done

for ph in ${PHONES:-note saga pixel}; do
  a=(adb -P 5038 -s "${SER[$ph]}")
  log "$ph" "serial voice run start"
  set_volume "$ph" "${PLAY[$ph]}"
  [ "$ph" = note ] && "${a[@]}" shell cmd sensor_privacy disable 0 microphone </dev/null
  case $ph in
    note)  $V note cleverkeys 980,2083 908,2030 tiny
           $V note futo 1018,1456
           $V note gboard 1020,1454
           $V note swiftkey 269,1993 "" "" 800 ;;
    saga)  $V saga cleverkeys 980,2200 915,2142 tiny
           $V saga futo 1017,1575
           $V saga gboard 1017,1575
           $V saga swiftkey 691,1572 ;;
    pixel) $V pixel cleverkeys 914,2060 848,2012 tiny
           $V pixel futo 956,1488
           $V pixel gboard 954,1486 ;;
           # SwiftKey on the Pixel: its voice needs the Google Voice Search app (absent on
           # GrapheneOS without an account): not testable, see the bench doc
  esac
  python3 -I "$D/kbbench.py" --phone "$ph" import-voicepack "$PACKS/voicepack-moonshine-v2-small-en.zip" \
    >>"$DATA/$ph/voice.log" 2>&1 && log "$ph" "small pack imported"
  "${a[@]}" shell pm revoke tribixbite.cleverkeys android.permission.RECORD_AUDIO </dev/null
  case $ph in
    note)  $V note cleverkeys 980,2083 908,2030 small ;;
    saga)  $V saga cleverkeys 980,2200 915,2142 small ;;
    pixel) $V pixel cleverkeys 914,2060 848,2012 small ;;
  esac
  "${a[@]}" shell am broadcast -p org.kbbench.host -a org.kbbench.HIDE </dev/null >/dev/null
  set_volume "$ph" "${ORIG[$ph]}"
  if [ "$ph" = note ]; then
    "${a[@]}" shell cmd sensor_privacy enable 0 microphone </dev/null
    log "$ph" "Microphone access switch: $("${a[@]}" shell "dumpsys sensor_privacy | grep -A1 'sensor=1' | tail -1" </dev/null | tr -d ' ')"
  fi
  for p in tribixbite.cleverkeys com.google.android.inputmethod.latin com.touchtype.swiftkey org.futo.inputmethod.latin; do
    log "$ph" "$p $("${a[@]}" shell "dumpsys package $p | grep -m1 'RECORD_AUDIO: granted'" </dev/null | tr -d ' ')"
  done
  log "$ph" "serial voice run done"
done
echo VOICE-SERIAL-DONE >> "$DATA/voice-serial.log"
