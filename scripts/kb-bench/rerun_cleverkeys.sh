#!/data/data/com.termux/files/usr/bin/bash
# rerun_cleverkeys.sh PHONE before|after APK DATA_DIR
# Re-measure CleverKeys alone on one phone, for a before/after comparison of two builds.
#   before  swipes the second jargon set on the build already installed. No taps: typing an
#           unknown word can teach it to the keyboard and flatter the later build.
#   after   installs APK over it (data kept), then runs every set and the sentence speed variants.
# Results go to DATA_DIR/<phase>/<phone>. Checks the phone out and in (/sdcard/agent-sharing.md),
# restores and reads back its settings, removes the host app. Key positions come from the
# 2026-12-21 bench and are verified (a-z must type exactly) before anything is measured.
set -uo pipefail
PHONE=$1 PHASE=$2 APK=$3 DATA=$4
D="$(cd "$(dirname "$0")" && pwd)"
OUT="$DATA/$PHASE"; P="$OUT/$PHONE"; mkdir -p "$P"
LOG="$P/run.log"
OLD="$D/../../docs/eval/2026-12-21-keyboard-bench-data/$PHONE"
K=(python3 -I "$D/kbbench.py" --phone "$PHONE" --out "$OUT")
case $PHONE in
  pixel) IP=192.168.0.210;; note) IP=192.168.0.111;; saga) IP=192.168.0.202;; p11) IP=192.168.0.168;;
  *) echo "unknown phone" >&2; exit 2;;
esac
A=(adb -P 5038 -s "$IP:5555")
SHARE=/sdcard/agent-sharing.md
say() { echo "$(date '+%F %T') $*" | tee -a "$LOG"; }

share() {  # OUT|IN note   (each phone keeps its own log format)
  local line now; now=$(date -u +%FT%TZ)
  case $PHONE in
    pixel|p11) line="- $now $1 cleverkeys-opus (kb-bench): $2"
      local st=FREE; [ "$1" = OUT ] && st="OUT cleverkeys-opus (kb-bench) since $now"
      "${A[@]}" shell "sed -i 's/^STATUS: .*/STATUS: $st/' $SHARE" ;;
    *) line="| $1 | CleverKeys (agent, kb-bench) | $(date '+%F %H:%M') EST | $2 |" ;;
  esac
  "${A[@]}" shell "echo '$line' >> $SHARE"
}

# The Saga's car-inventory poller opens Chrome at about :x2:05 every 10 minutes and takes focus:
# start a set only if it ends before the next launch.
estimate() {  # mode set -> seconds, from the 2026-12-21 batches, rounded up
  case "$1 $2" in
    *slow2\ sentences) echo 520;; *slow15\ sentences) echo 440;;
    tap\ *) echo 380;; *\ sentences|*\ jargon*) echo 370;; *) echo 240;;
  esac
}
wait_slot() {
  [ "$PHONE" = saga ] || return 0
  local s into left
  while :; do
    s=$(( 10#$(date +%M) % 10 * 60 + 10#$(date +%S) ))
    into=$(( (s - 125 + 600) % 600 )); left=$(( 600 - into ))   # since / until :x2:05
    [ "$into" -ge 25 ] && [ "$left" -ge "$1" ] && return 0
    sleep 5
  done
}

if [ "$PHASE" = before ]; then
  SETS=("synth jargon2" "synthflat jargon2")
else
  SETS=("replay sentences" "synth sentences" "synthflat sentences"
        "synth jargon2" "synthflat jargon2" "synth jargon" "synthflat jargon"
        "replay contractions" "replay long" "replay short"
        "synth contractions" "synth long" "synth short"
        "synthflat contractions" "synthflat long" "synthflat short"
        "replayfast15 sentences" "replayfast2 sentences" "replayslow15 sentences" "replayslow2 sentences"
        "synthfast15 sentences" "synthfast2 sentences" "synthslow15 sentences" "synthslow2 sentences"
        "tap sentences" "tap typos" "tap contractions" "tap long" "tap short" "tap jargon" "tap jargon2")
fi

"${K[@]}" wait-idle >>"$LOG" 2>&1 || { say "phone not usable"; exit 1; }
# (*.json is gitignored: a fresh checkout has to copy the geometry file in first)
[ -f "$P/geometry-cleverkeys.json" ] || cp "$OLD/geometry-cleverkeys.json" "$P/" || exit 1
snap=$("${K[@]}" snapshot) || exit 1
share OUT "typing only, no audio: CleverKeys $PHASE run. Host app installed, rotation locked to portrait, default IME = CleverKeys release; restored after"
finish() {
  "${K[@]}" restore "$snap" 2>&1 | tee -a "$LOG"
  "${A[@]}" uninstall org.kbbench.host >>"$LOG" 2>&1
  "${A[@]}" shell 'rm -f /data/local/tmp/kbb-*' >>"$LOG" 2>&1
  local front; front=$(python3 -I -c 'import json,sys; print(json.load(open(sys.argv[1]))["front_pkg"])' "$snap")
  case $front in
    com.android.settings) "${A[@]}" shell am start -a android.settings.SETTINGS >>"$LOG" 2>&1 ;;
    *) "${A[@]}" shell am start -a android.intent.action.MAIN -c android.intent.category.HOME >>"$LOG" 2>&1 ;;
  esac
  share IN "CleverKeys $PHASE run ended; settings restored and read back, host app uninstalled$([ "$PHASE" = after ] && echo ', CleverKeys release develop fb04cfda1 left installed over the previous one, data kept')"
  say "checked in"
}
trap finish EXIT
if [ "$PHASE" = after ]; then
  "${A[@]}" install -r "$APK" >>"$LOG" 2>&1 || { say "app install failed"; exit 1; }
fi
"${A[@]}" install -r "$D/out/kbbench-host.apk" >>"$LOG" 2>&1 || { say "host install failed"; exit 1; }
"${A[@]}" shell 'settings put system accelerometer_rotation 0; settings put system user_rotation 0; settings put system screen_off_timeout 600000'
"${K[@]}" builds >>"$LOG" 2>&1

wait_slot 120
"${K[@]}" setup cleverkeys >>"$LOG" 2>&1
"${K[@]}" verify cleverkeys 2>&1 | tee -a "$LOG" | rg -q ': OK ' || { say "verify failed"; exit 1; }
one() {  # mode set
  wait_slot "$(estimate "$1" "$2")"
  "${K[@]}" setup cleverkeys >>"$LOG" 2>&1
  "${K[@]}" run cleverkeys "$1" "$2" >"$P/last.txt" 2>&1; local rc=$?
  cat "$P/last.txt" >>"$LOG"; say "$1 $2: rc $rc $(tail -1 "$P/last.txt")"
  return $rc
}
failed=()
# shellcheck disable=SC2086
for ms in "${SETS[@]}"; do one $ms || failed+=("$ms"); done
# A set that lost focus or its keyboard writes no rows: run it once more, whole.
for ms in ${failed[@]+"${failed[@]}"}; do say "retry $ms"; one $ms || say "STILL FAILED $ms"; done
say "sets done"
