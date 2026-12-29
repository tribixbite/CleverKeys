#!/data/data/com.termux/files/usr/bin/bash
# build.sh: build the microphone re-recording APK without Gradle, the way scripts/kb-bench/build.sh
# builds its host app (aapt2 + javac + d8 + apksigner from ~/android-sdk).
# Output: scripts/research/stt/micrec/out/micrec.apk (debug key, debuggable; gitignored).
set -euo pipefail
D="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/android-sdk}"
# the d8 launcher has a /bin/bash shebang, which Termux lacks: run it through bash
D8="bash $SDK/build-tools/35.0.0/d8"
JAR="$SDK/platforms/android-35/android.jar"
OUT="$D/out"; W="$OUT/work"
rm -rf "$W"; mkdir -p "$W/classes"
javac -Xlint:-options -source 8 -target 8 -encoding UTF-8 -classpath "$JAR" -d "$W/classes" \
  $(rg --files "$D/src" -g '*.java') 2>&1 | rg -v 'bootstrap class path|^1 warning' || true
$D8 --lib "$JAR" --min-api 30 --output "$W" $(rg --files "$W/classes" -g '*.class')
aapt2 link --manifest "$D/AndroidManifest.xml" -I "$JAR" -o "$W/unsigned.apk"
(cd "$W" && zip -q -j unsigned.apk classes.dex)
zipalign -f -p 4 "$W/unsigned.apk" "$W/aligned.apk"
apksigner sign --ks "$HOME/.android/debug.keystore" --ks-pass pass:android \
  --ks-key-alias androiddebugkey --key-pass pass:android --out "$OUT/micrec.apk" "$W/aligned.apk"
echo "micrec: $OUT/micrec.apk ($(stat -c %s "$OUT/micrec.apk") B)"
rm -rf "$W"
