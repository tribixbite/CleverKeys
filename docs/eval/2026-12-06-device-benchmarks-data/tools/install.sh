#!/data/data/com.termux/files/usr/bin/bash
# install.sh PHONE APK : uninstall tribixbite.cleverkeys, fresh-install APK with Play Protect's
# adb check off for the install only, enable + select its IME. Prints version and install time.
PHONE=$1; APK=$2; . "$(dirname "$0")/lib.sh"
set -u
orig_ver=$(awk -F= '/^verifier=/ {print $2}' "$BENCH/$PHONE/state-before.txt")
s pm uninstall $PKG
s settings put global verifier_verify_adb_installs 0
t0=$(date +%s.%N)
T=300 a install "$APK" || { echo "INSTALL FAILED"; }
t1=$(date +%s.%N)
if [ "$orig_ver" = null ]; then s settings delete global verifier_verify_adb_installs >/dev/null; else s settings put global verifier_verify_adb_installs "$orig_ver"; fi
echo "verifier now: $(s settings get global verifier_verify_adb_installs) (recorded $orig_ver)"
s dumpsys package $PKG | awk '/versionName|versionCode|lastUpdateTime/' | head -3
printf 'install wall %.1f s\n' "$(echo "$t1 - $t0" | bc)"
for i in 1 2 3 4 5 6; do  # the IME registers a few seconds after the install on the Note10+
  s ime enable $CKIME | rg -q 'now enabled|already enabled' && break; sleep 2; done
s ime set $CKIME
s settings get secure default_input_method
