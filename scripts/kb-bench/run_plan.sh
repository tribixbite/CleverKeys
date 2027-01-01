#!/data/data/com.termux/files/usr/bin/bash
# run_plan.sh PHONE DATA_DIR PLAN [NOTE]
# Runs the lines of PLAN on one phone, silent (typing only). Lines: "KB MODE SET" or "KB load REPS".
# Lines of one keyboard belong together: the key positions are verified (a-z must type exactly)
# when the keyboard changes, and calibrated first if DATA_DIR/PHONE has no geometry file for it.
# A line whose results file already exists is skipped, so a stopped run continues where it ended.
# A phone that drops off the network is waited for, and the line that was running is run again.
# DATA_DIR/PHONE/unrestored names the snapshot while the phone still has the bench's settings: a
# run that finds it goes back to THAT snapshot, never to a new one taken of the bench's own state.
# Checks the phone out and in (/sdcard/agent-sharing.md), restores and reads back its settings,
# and removes the host app.
set -uo pipefail
PHONE=$1 DATA=$2 PLAN=$3 NOTE=${4:-typing only, no audio}
D="$(cd "$(dirname "$0")" && pwd)"
P="$DATA/$PHONE"; mkdir -p "$P"; LOG="$P/run.log"
K=(python3 -I "$D/kbbench.py" --phone "$PHONE" --out "$DATA")
SERIAL=$(sed -nE "s/^    \"$PHONE\": \"([0-9.:]+)\".*/\1/p" "$D/kbbench.py" | head -1)
[ -n "$SERIAL" ] || { echo "unknown phone $PHONE" >&2; exit 2; }
A=(adb -P 5038 -s "$SERIAL")
SHARE=/sdcard/agent-sharing.md
say() { echo "$(date '+%F %T') $*" | tee -a "$LOG"; }
is_online() { [ "$(timeout 10 "${A[@]}" get-state 2>/dev/null </dev/null)" = device ]; }
online() {  # wait until the phone answers adb
  is_online && return 0
  say "offline, waiting for $SERIAL"
  until is_online; do
    timeout 10 adb -P 5038 disconnect "$SERIAL" </dev/null >/dev/null 2>&1
    timeout 20 adb -P 5038 connect "$SERIAL" </dev/null >/dev/null 2>&1
    sleep 20
  done
  say "online again"
}
share() {  # OUT|IN text
  local st=FREE; [ "$1" = OUT ] && st="OUT cleverkeys-opus (kb-bench)"
  "${A[@]}" shell "sed -i 's/^STATUS: .*/STATUS: $st/' $SHARE; echo '- $(date -u +%FT%TZ) $1 cleverkeys-opus (kb-bench): $2' >> $SHARE" </dev/null
}
# The Saga .202's car-inventory job opens Chrome at about :x2:05 every 10 minutes and takes focus:
# start a line only if it ends before the next launch.
estimate() {
  case "$1 $2" in
    load\ *) echo 200;; *slow2\ sentences) echo 520;; *slow15\ sentences) echo 440;;
    tap\ *) echo 380;; *\ sentences|*\ jargon*) echo 370;; *) echo 240;;
  esac
}
wait_slot() {
  [ "$PHONE" = saga ] || return 0
  local into
  while :; do
    into=$(( (10#$(date +%M) % 10 * 60 + 10#$(date +%S) - 125 + 600) % 600 ))
    [ "$into" -ge 25 ] && [ $((600 - into)) -ge "$1" ] && return 0
    sleep 5
  done
}
online
"${K[@]}" wait-idle >>"$LOG" 2>&1 || { say "phone not usable"; exit 1; }
MARK="$P/unrestored"  # line 1: snapshot file, line 2: activity that was in front
if [ -s "$MARK" ]; then
  { read -r snap; read -r FRONT; } <"$MARK"
  [ -s "$snap" ] || { say "$MARK names a missing snapshot: $snap"; exit 1; }
  say "continuing with the settings of $(basename "$snap")"
else
  snap=$("${K[@]}" snapshot | tail -1); [ -s "$snap" ] || { say "snapshot failed"; exit 1; }
  FRONT=$("${A[@]}" shell "dumpsys window | grep mCurrentFocus | head -1" </dev/null | sed -nE 's/.* u0 ([^ }]+).*/\1/p')
  printf '%s\n%s\n' "$snap" "$FRONT" >"$MARK"
fi
share OUT "$NOTE. Host app installed, portrait, default IME switched; restored after"
finish() {
  online
  "${K[@]}" restore "$snap" 2>&1 | tee -a "$LOG" | tee "$P/restore.txt"
  if ! rg -q 'read-back: all identical' "$P/restore.txt"; then
    say "RESTORE FAILED, $MARK kept, phone not checked in"; return
  fi
  rm -f "$MARK"
  "${A[@]}" uninstall org.kbbench.host </dev/null >>"$LOG" 2>&1
  "${A[@]}" shell 'rm -f /data/local/tmp/kbb-*' </dev/null
  "${A[@]}" shell am start -n "$FRONT" </dev/null >>"$LOG" 2>&1
  case $("${A[@]}" shell "dumpsys window | grep -m1 mCurrentFocus" </dev/null) in
    *"${FRONT%%/*}"*) ;; *) "${A[@]}" shell am start -a android.intent.action.MAIN -c android.intent.category.HOME </dev/null >>"$LOG" 2>&1;;
  esac
  share IN "bench part ended; settings restored and read back, host app removed"
  say "checked in"
}
trap finish EXIT
trap 'exit 130' INT TERM
"${A[@]}" install -r "$D/out/kbbench-host.apk" </dev/null >>"$LOG" 2>&1 || { say "host install failed"; exit 1; }
"${A[@]}" shell 'settings put system accelerometer_rotation 0; settings put system user_rotation 0; settings put system screen_off_timeout 600000' </dev/null
"${K[@]}" builds >>"$LOG" 2>&1
one() {  # kb mode set; again from the start if the network dropped during it
  local rc
  while :; do
    online; attempt "$@"; rc=$?
    [ $rc -ne 0 ] && ! is_online && continue
    return $rc
  done
}
attempt() {
  wait_slot "$(estimate "$2" "$3")"
  "${K[@]}" setup "$1" >>"$LOG" 2>&1 || { say "$1 $2 $3: setup failed"; return 1; }
  if [ "$2" = load ]; then "${K[@]}" load "$1" --reps "$3" >"$P/last.txt" 2>&1
  else "${K[@]}" run "$1" "$2" "$3" >"$P/last.txt" 2>&1; fi
  local rc=$?; cat "$P/last.txt" >>"$LOG"; say "$1 $2 $3: rc $rc $(tail -1 "$P/last.txt")"
  return $rc
}
cur="" ok=1; failed=()
while read -r kb mode set_ <&3; do
  [ -n "$kb" ] && [ "${kb#\#}" = "$kb" ] || continue
  f="$P/results-$kb-$mode-$set_.jsonl"; [ "$mode" = load ] && f="$P/load-$kb.jsonl"
  [ -s "$f" ] && continue
  if [ "$kb" != "$cur" ]; then
    cur=$kb ok=0; online; wait_slot 150
    if "${K[@]}" setup "$kb" >>"$LOG" 2>&1; then
      [ -f "$P/geometry-$kb.json" ] || "${K[@]}" calibrate "$kb" >>"$LOG" 2>&1
      "${K[@]}" verify "$kb" 2>&1 | tee -a "$LOG" | rg -q ': OK ' && ok=1
    fi
    if [ $ok = 0 ] && ! is_online; then online; wait_slot 150
      "${K[@]}" setup "$kb" >>"$LOG" 2>&1 && "${K[@]}" verify "$kb" 2>&1 | tee -a "$LOG" | rg -q ': OK ' && ok=1
    fi
    [ $ok = 1 ] && say "== $kb verified" || say "== $kb: setup or verify FAILED, its lines are skipped"
  fi
  [ $ok = 1 ] || continue
  one "$kb" "$mode" "$set_" || failed+=("$kb $mode $set_")
done 3<"$PLAN"
# A set that lost focus or its keyboard writes no rows: run it once more, whole.
# shellcheck disable=SC2086
for l in ${failed[@]+"${failed[@]}"}; do say "retry $l"; one $l || say "STILL FAILED $l"; done
say "plan done"
