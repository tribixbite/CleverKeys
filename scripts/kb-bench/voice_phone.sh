#!/data/data/com.termux/files/usr/bin/bash
# voice_phone.sh PHONE KB MICX,MICY [MIC_TO_X,MIC_TO_Y] [VARIANT] [HOLD_MS]
# All 18 clips for one keyboard on one phone: RECORD_AUDIO is granted to the keyboard only for
# this run and revoked afterwards (read back; every keyboard's recorded original is "not
# granted", <phone>/record_audio-before.txt). Clips never overlap across phones: kbbench.py
# holds a host-wide lock (~/.cache/kb-bench-voice.lock) while a clip plays. The media volume and (Note10+) the system
# Microphone access switch are handled by the caller, before and after.
set -uo pipefail
PHONE=$1; KB=$2; MIC=$3; TO=${4:-}; VAR=${5:-}; HOLD=${6:-}
D="$(cd "$(dirname "$0")" && pwd)"
declare -A SER=([note]=192.168.0.111:5555 [saga]=192.168.0.202:5555 [pixel]=192.168.0.210:5555 [p11]=192.168.0.168:5555)
declare -A PKG=([cleverkeys]=tribixbite.cleverkeys [gboard]=com.google.android.inputmethod.latin
                [swiftkey]=com.touchtype.swiftkey [futo]=org.futo.inputmethod.latin)
A=(adb -P 5038 -s "${SER[$PHONE]}")
K=(python3 -I "$D/kbbench.py" --phone "$PHONE")
OUT="$D/../../docs/eval/2026-12-21-keyboard-bench-data/$PHONE"; LOG="$OUT/voice.log"
"${A[@]}" shell pm grant "${PKG[$KB]}" android.permission.RECORD_AUDIO </dev/null
"${K[@]}" setup "$KB" >>"$LOG" 2>&1
args=(voice "$KB" --mic "$MIC")
[ -n "$TO" ] && args+=(--mic-to "$TO")
[ -n "$VAR" ] && args+=(--variant "$VAR")
[ -n "$HOLD" ] && args+=(--hold-ms "$HOLD")
echo "$(date '+%F %T') voice $KB $VAR" >>"$LOG"
"${K[@]}" "${args[@]}" >>"$LOG" 2>&1 || echo "voice $KB failed" >>"$LOG"
"${A[@]}" shell am broadcast -p org.kbbench.host -a org.kbbench.HIDE </dev/null >/dev/null
"${A[@]}" shell pm revoke "${PKG[$KB]}" android.permission.RECORD_AUDIO </dev/null
echo "$(date '+%F %T') $KB RECORD_AUDIO now: $("${A[@]}" shell "dumpsys package ${PKG[$KB]} | grep -m1 'RECORD_AUDIO: granted'" </dev/null | tr -d ' ')" >>"$LOG"
