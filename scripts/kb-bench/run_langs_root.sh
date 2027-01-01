#!/data/data/com.termux/files/usr/bin/bash
# run_langs_root.sh PHONE DATA_DIR [LAYOUTS...]   CleverKeys alone, every language cell, on a ROOTED phone.
# Writes the layout and language straight into CleverKeys' settings file. Needs a backup of the
# app's data taken beforehand; the settings file as it was is put back at the end.
set -uo pipefail
PHONE=$1 DATA=$2; shift 2
LAYS=("$@"); [ ${#LAYS[@]} -gt 0 ] || LAYS=(de fr colemak)
D="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$DATA"; DATA=$(cd "$DATA" && pwd); W="$DATA/work"; mkdir -p "$W/$PHONE"
SERIAL=$(sed -nE "s/^    \"$PHONE\": \"([0-9.:]+)\".*/\1/p" "$D/kbbench.py" | head -1)
A=(adb -P 5038 -s "$SERIAL")
K=(python3 -I "$D/kbbench.py" --phone "$PHONE" --out "$W")
PK=tribixbite.cleverkeys
F=/data/user_de/0/$PK/shared_prefs/${PK}_preferences.xml
root() { "${A[@]}" shell "su -c '$1'" </dev/null; }
say() { echo "$(date '+%F %T') $*"; }
"${K[@]}" wait-idle || exit 1
root "am force-stop $PK; sleep 1; cat $F" >"$W/prefs-orig.xml"
rg -q '</map>' "$W/prefs-orig.xml" || { say "settings file not readable"; exit 1; }
put() {  # host file -> the app's settings file, keeping its owner and label
  "${A[@]}" push "$1" /data/local/tmp/kbb-prefs.xml >/dev/null </dev/null
  root "am force-stop $PK; sleep 1; cat /data/local/tmp/kbb-prefs.xml > $F; rm /data/local/tmp/kbb-prefs.xml"
  root "cat $F" | cmp - "$1" && say "settings written"
}
snap=$("${K[@]}" snapshot | tail -1); [ -s "$snap" ] || exit 1
finish() {
  put "$W/prefs-orig.xml"
  "${K[@]}" restore "$snap"
  "${A[@]}" uninstall org.kbbench.host </dev/null
  "${A[@]}" shell 'rm -f /data/local/tmp/kbb-*; am start -a android.settings.SETTINGS' </dev/null
  say "finished"
}
trap finish EXIT
"${A[@]}" install -r "$D/out/kbbench-host.apk" </dev/null || exit 1
"${A[@]}" shell 'settings put system accelerometer_rotation 0; settings put system user_rotation 0; settings put system screen_off_timeout 600000' </dev/null
for l in "${LAYS[@]}"; do
  case $l in de) n=latn_qwertz_de g=de;; fr) n=latn_azerty_fr g=fr;; colemak) n=latn_colemak g=en;; *) exit 2;; esac
  python3 -I - "$W/prefs-orig.xml" "$W/prefs-$l.xml" "$n" "$g" <<'P'
import sys, xml.etree.ElementTree as E
src, dst, layout, lang = sys.argv[1:]
t = E.parse(src); m = t.getroot()
want = {"layouts": '[{"kind":"named","name":"%s"}]' % layout,
        "pref_primary_language": lang, "pref_secondary_language": "none"}
for e in list(m):
    if e.get("name") in want: m.remove(e)
for k, v in want.items(): E.SubElement(m, "string", name=k).text = v
t.write(dst, encoding="utf-8", xml_declaration=True)
P
  say "== $l"; put "$W/prefs-$l.xml"
  python3 -u "$D/langbench.py" --phone "$PHONE" --layout "$l" --out "$DATA" cell cleverkeys; say "$l rc $?"
done
