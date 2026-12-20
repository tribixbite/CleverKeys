#!/data/data/com.termux/files/usr/bin/bash
# scenario.sh <name> <seconds> [monkey-script|-] [expect-ime-shown 1|0]
# One measured run on the Pixel 11 Pro (adapted from the 2026-12-09 Pixel 8 Pro bench):
# Perfetto android.power rails for <seconds>, an optional monkey script replayed until the
# window ends (focus checked before every pass), then CK PSS, CPU ticks, frame stats.
set -u
NAME="$1"; SECS="$2"; SCRIPT="${3:--}"; SHOWN="${4:-1}"; FOCUS="${FOCUS:-com.android.chrome}"
P="adb -P 5038 -s 192.168.0.168:5555"
D="$(cd "$(dirname "$0")" && pwd)"; OUT="$D/runs/$NAME"; mkdir -p "$OUT"
PKG=${BENCH_PKG:-tribixbite.cleverkeys}
focus_ok() { case "$($P shell dumpsys window | awk '/mCurrentFocus/')" in *"$FOCUS"*) return 0;; *) return 1;; esac; }
shown() { $P shell dumpsys input_method | awk -F'mInputShown=' '/mInputShown=/{split($2,a," "); print a[1]; exit}'; }
focus_ok || { echo "ABORT focus: $($P shell dumpsys window | awk '/mCurrentFocus/')"; exit 2; }
s=$(shown); [ "$SHOWN" = 1 ] && [ "$s" != true ] && { echo "ABORT ime not shown ($s)"; exit 3; }
[ "$SHOWN" = 0 ] && [ "$s" != false ] && { echo "ABORT ime shown ($s)"; exit 3; }
[ "$($P shell settings get secure default_input_method)" = "$PKG/.CleverKeysService" ] || { echo "ABORT default IME changed"; exit 4; }
PID=$($P shell pidof $PKG)
stat_ticks() { $P shell cat /proc/$PID/stat 2>/dev/null | awk '{print $14+$15}'; }
# pre-run conditions
{ echo "uptime: $($P shell uptime)"; echo "host-uptime: $(uptime)"
  $P shell dumpsys battery | awk '/level|temperature|AC powered|USB powered|Wireless powered|status:/'
  $P shell dumpsys thermalservice | awk '/Thermal Status|IsStatusOverride/'
  $P shell dumpsys thermalservice | awk '/Current temperatures from HAL/{f=1;next} f&&/Temperature\{/{print} /Current cooling devices/{exit}' | awk '/SKIN|BATTERY|soc|VIRTUAL-SKIN|cpu/' | head -8
  echo "brightness: $($P shell settings get system screen_brightness_mode) $($P shell settings get system screen_brightness)"
} > "$OUT/pre.txt" 2>&1
c0=$(stat_ticks)
$P shell dumpsys gfxinfo $PKG reset >/dev/null
sed "s/duration_ms: .*/duration_ms: $((SECS*1000))/" "$D/rails.cfg" > "$OUT/rails.cfg"
$P push "$OUT/rails.cfg" /data/local/tmp/ck-rails.cfg >/dev/null
$P shell "rm -f /data/misc/perfetto-traces/ck-$NAME.pftrace; cat /data/local/tmp/ck-rails.cfg | perfetto --txt -c - --background -o /data/misc/perfetto-traces/ck-$NAME.pftrace" >/dev/null 2>&1
end=$((SECONDS + SECS)); passes=0
if [ "$SCRIPT" != "-" ]; then
  $P push "$SCRIPT" /data/local/tmp/ck-bench.txt >/dev/null
  while [ $SECONDS -lt $((end - 3)) ]; do
    focus_ok || { echo "focus lost: $($P shell dumpsys window | awk '/mCurrentFocus/')"; break; }
    $P shell monkey -f /data/local/tmp/ck-bench.txt 1 >/dev/null 2>&1; passes=$((passes+1))
  done
fi
while [ $SECONDS -lt $((end + 3)) ]; do sleep 1; done
c1=$(stat_ticks); PID1=$($P shell pidof $PKG)
$P shell settings put system accelerometer_rotation 0
$P pull /data/misc/perfetto-traces/ck-$NAME.pftrace "$OUT/$NAME.pftrace" >/dev/null 2>&1
$P shell rm -f /data/misc/perfetto-traces/ck-$NAME.pftrace
python3 -I "$D/rails.py" "$OUT/$NAME.pftrace" --json > "$OUT/rails.json"
$P shell dumpsys meminfo $PKG > "$OUT/meminfo.txt"
$P shell dumpsys gfxinfo $PKG > "$OUT/gfxinfo.txt"
echo "{\"name\":\"$NAME\",\"secs\":$SECS,\"cpu_ticks\":$((c1-c0)),\"pid\":$PID,\"pid_end\":$PID1,\"passes\":$passes,\"ime_shown_end\":\"$(shown)\"}" > "$OUT/meta.json"
python3 -I "$D/summarize.py" "$OUT"
