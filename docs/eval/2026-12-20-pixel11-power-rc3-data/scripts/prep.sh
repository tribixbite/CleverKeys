#!/data/data/com.termux/files/usr/bin/bash
# prep.sh shown|hidden — clear the test textarea (its "clear" button, which also blurs it), then
# focus it again for "shown". Every tap is guarded on Chrome having focus.
P="adb -P 5038 -s 192.168.0.168:5555"
g() { $P shell dumpsys window | awk '/mCurrentFocus/' | rg -q 'com.android.chrome/' || { echo "PREP ABORT focus"; exit 2; }; }
g; $P shell input tap 104 378; sleep 1.5
if [ "$1" = shown ]; then g; $P shell input tap 540 700; sleep 2; fi
s=$($P shell dumpsys input_method | rg -o 'mInputShown=\w+' | head -1); echo "prep $1: $s"
