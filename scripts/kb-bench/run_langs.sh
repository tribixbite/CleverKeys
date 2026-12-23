#!/data/data/com.termux/files/usr/bin/bash
# run_langs.sh PHONE LAYOUT [KEYBOARDS...]   every set of one layout on one phone (langbench.py cell).
# The language and layout must already be set, alone, in each keyboard's own settings. Check the
# phone out in /sdcard/agent-sharing.md and take a `kbbench.py snapshot` first; restore after.
set -uo pipefail
PHONE=$1 LAY=$2; shift 2
KBS=("$@"); [ ${#KBS[@]} -gt 0 ] || KBS=(cleverkeys gboard swiftkey futo heliboard)
D="$(cd "$(dirname "$0")" && pwd)"
O="$D/../../docs/eval/2026-12-22-keyboard-bench-languages-data/$LAY/$PHONE"; mkdir -p "$O"
for k in "${KBS[@]}"; do
  echo "$(date '+%F %T') == $LAY $PHONE $k"
  python3 -u "$D/langbench.py" --phone "$PHONE" --layout "$LAY" cell "$k"; echo "rc $?"
done 2>&1 | tee -a "$O/run.log"
