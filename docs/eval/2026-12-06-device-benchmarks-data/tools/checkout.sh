#!/data/data/com.termux/files/usr/bin/bash
# checkout.sh PHONE : refuse a locked/checked-out phone, record what the benchmark changes,
# append an OUT row to /sdcard/agent-sharing.md. State lands in $BENCH/$PHONE/state-before.txt.
PHONE=$1; . "$(dirname "$0")/lib.sh"
set -u
mkdir -p "$BENCH/$PHONE"
[ "$(s echo ok)" = ok ] || { echo "$PHONE: no adb"; exit 1; }
[ "$(s cat /proc/sys/kernel/random/boot_id)" != "$HOSTBOOT" ] || { echo "$PHONE is the host"; exit 1; }
[[ "$(s dumpsys window)" == *isKeyguardShowing=true* ]] && { echo "$PHONE locked: skip"; exit 1; }
last="$(s tail -1 /sdcard/agent-sharing.md)"
case "$last" in "| OUT |"*) echo "$PHONE checked out by someone: $last"; exit 1 ;; esac
{
  echo "ime=$(s settings get secure default_input_method)"
  echo "enabled=$(s settings get secure enabled_input_methods)"
  echo "accel=$(s settings get system accelerometer_rotation)"
  echo "user_rotation=$(s settings get system user_rotation)"
  echo "stay_on=$(s settings get global stay_on_while_plugged_in)"
  echo "verifier=$(s settings get global verifier_verify_adb_installs)"
  echo "front=$(focus)"
  echo "ck_version=$(s dumpsys package $PKG | awk -F= '/versionName/ {print $2; exit}')"
  echo "ck_packages=$(s pm list packages | awk '/cleverkeys/' | tr '\n' ' ')"
  echo "screen_off_timeout=$(s settings get system screen_off_timeout)"
} > "$BENCH/$PHONE/state-before.txt"
cat "$BENCH/$PHONE/state-before.txt"
v=$(awk -F= '/^ck_version/ {print $2}' "$BENCH/$PHONE/state-before.txt")
row="| OUT | CleverKeys (agent, Opus 5.5, bench): device benchmarks v1.5.0 / pre-memory / RC1 of the RELEASE app tribixbite.cleverkeys: full backup exported via Settings first, then UNINSTALL + fresh install of each build (maintainer-approved), default IME switched to it, Multi-Language set per run, fake clipboard imports, Chrome tabs I open via CDP only (closed after); at the end RC1 installed and the backup restored; IMEs/rotation/stay-awake/Play Protect check restored | $(date '+%Y-%m-%d %H:%M %Z') | was CleverKeys $v; $(awk -F= '/^ime=/{print "default IME "$2}' "$BENCH/$PHONE/state-before.txt"); rotation accel $(awk -F= '/^accel/{print $2}' "$BENCH/$PHONE/state-before.txt") / user $(awk -F= '/^user_rotation/{print $2}' "$BENCH/$PHONE/state-before.txt"); stay_on $(awk -F= '/^stay_on/{print $2}' "$BENCH/$PHONE/state-before.txt") |"
printf '%s\n' "$row" > "$BENCH/$PHONE/.row"
a push "$BENCH/$PHONE/.row" /data/local/tmp/ck-row >/dev/null && s 'cat /data/local/tmp/ck-row >> /sdcard/agent-sharing.md; rm /data/local/tmp/ck-row'
s tail -1 /sdcard/agent-sharing.md
