#!/data/data/com.termux/files/usr/bin/bash
# backup.sh PHONE : Settings → search "full backup" → Export Full Backup → SAVE in Downloads → pull.
PHONE=$1; . "$(dirname "$0")/lib.sh"
set -u
if ! uifind 'in Backup & Restore' >/dev/null; then
s am start -W -f 0x10008000 -n $PKG/.SettingsActivity >/dev/null; sleep 2
uitap 'Search settings…' SettingsActivity || exit 1; sleep 1
guard SettingsActivity && s input text 'full%sbackup'; sleep 2
fi
for i in 1 2 3; do
  uitap 'Full Backup' SettingsActivity; sleep 3
  uitap 'Export Full Backup' SettingsActivity && break
done
sleep 3
name=$(python3 -I "$BENCH/tools/uifind.py" "$(uidump)" --list | awk -F"'" '/full_backup.*zip/ {print $2; exit}')
echo "file name in picker: $name"
uitap 'SAVE|Save' documentsui || exit 1; sleep 6
python3 -I "$BENCH/tools/uifind.py" "$(uidump)" --list | awk '/Full backup saved|Successful|Error|failed/'
uitap 'OK' SettingsActivity
T=180 a pull "/sdcard/Download/$name" "$BENCH/$PHONE/backup-$PHONE-$(date +%F).zip"
unzip -l "$BENCH/$PHONE/backup-$PHONE-$(date +%F).zip" | tail -1
