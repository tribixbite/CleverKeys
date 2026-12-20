#!/data/data/com.termux/files/usr/bin/bash
# build.sh: build the keyboard-bench host APK and the on-phone touch injector dex, without
# Gradle (aapt2 + javac + d8 + apksigner from ~/android-sdk). Output: scripts/kb-bench/out/.
#   out/kbbench-host.apk  debug-key-signed host app (one EditText, logs under tag KBB)
#   out/inj.dex           Inj (app_process touch injector)
# The host APK bundles the 18 LibriSpeech clips of CleverKeys' voice benchmark as assets
# (voice/<name>.wav); they are not tracked in git (see .gitignore), so they are copied from
# src/androidTestModels/assets/voicepack/bench of this checkout or of the main checkout.
set -euo pipefail
D="$(cd "$(dirname "$0")" && pwd)"
SDK="${ANDROID_HOME:-$HOME/android-sdk}"
# the d8 launcher has a /bin/bash shebang, which Termux lacks: run it through bash
D8="bash $SDK/build-tools/35.0.0/d8"
JAR="$SDK/platforms/android-35/android.jar"
OUT="$D/out"; W="$OUT/work"
rm -rf "$W"; mkdir -p "$W/classes" "$W/assets/voice" "$W/inj"

# voice clips (18: ten "long" 00..09 and eight "short" s-*)
CLIPS=""
for c in "$D/../../src/androidTestModels/assets/voicepack/bench" \
         "$HOME/git/swype/cleverkeys/src/androidTestModels/assets/voicepack/bench"; do
  [ -d "$c" ] && { CLIPS="$c"; break; }
done
[ -n "$CLIPS" ] || { echo "no voice bench clips found" >&2; exit 1; }
cp "$CLIPS"/*.wav "$W/assets/voice/"
echo "clips: $(ls "$W/assets/voice" | wc -l) from $CLIPS"

# host app
javac -Xlint:-options -source 8 -target 8 -encoding UTF-8 -classpath "$JAR" -d "$W/classes" \
  $(rg --files "$D/hostapp/src" -g '*.java') 2>&1 | rg -v 'bootstrap class path|^1 warning' || true
$D8 --lib "$JAR" --min-api 30 --output "$W" $(rg --files "$W/classes" -g '*.class')
aapt2 link --manifest "$D/hostapp/AndroidManifest.xml" -I "$JAR" -A "$W/assets" \
  -o "$W/unsigned.apk" --no-compress-regex '\.wav$'
(cd "$W" && zip -q -j unsigned.apk classes.dex)
zipalign -f -p 4 "$W/unsigned.apk" "$W/aligned.apk"
apksigner sign --ks "$HOME/.android/debug.keystore" --ks-pass pass:android \
  --ks-key-alias androiddebugkey --key-pass pass:android --out "$OUT/kbbench-host.apk" "$W/aligned.apk"
echo "host: $OUT/kbbench-host.apk ($(stat -c %s "$OUT/kbbench-host.apk") B)"

# injector
javac -Xlint:-options -source 8 -target 8 -classpath "$JAR" -d "$W/inj" "$D/injector/Inj.java" 2>&1 \
  | rg -v 'bootstrap class path|^1 warning' || true
$D8 --lib "$JAR" --min-api 30 --output "$W/inj" $(rg --files "$W/inj" -g '*.class')
cp "$W/inj/classes.dex" "$OUT/inj.dex"
echo "injector: $OUT/inj.dex"
rm -rf "$W"
