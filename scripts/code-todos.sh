#!/data/data/com.termux/files/usr/bin/bash
# code-todos.sh — list every TODO comment in production code, scripts and build.gradle
# (repo health audit H14, 2026-12-02).
#
# Code TODOs are this project's record of known, deliberately deferred work; memory/todo.md
# points here instead of copying them. The clipboard to-do feature's identifiers (TODOS,
# TODO_*, todo_*) are not comments and are excluded.
#
# Usage: scripts/code-todos.sh            grouped by tag, e.g. TODO(2.1), TODO(i18n), untagged
#        scripts/code-todos.sh --count    one line: total and untagged counts
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

# A TODO comment: `//`, `*` (KDoc) or `#` (Python/shell) followed by TODO as a word.
rows="$(rg --no-heading -n '(//|\*|#) *TODO\b' src/main scripts build.gradle \
          --glob '!*.json' --glob '!*.tsv' --glob '!scripts/code-todos.sh' |
        rg -v 'TODOS|TODO_|todo_' || true)"

# Group by the tag inside TODO(...): up to `)`, `;` or the line end (a long tag can wrap
# onto the next comment line). "untagged" for a bare TODO.
printf '%s\n' "$rows" | awk -v count="${1:-}" '
  NF {
    tag = "untagged"
    if (match($0, /TODO\([^);]*/)) tag = substr($0, RSTART + 5, RLENGTH - 5)
    sub(/^src\/main\/kotlin\/tribixbite\/cleverkeys\//, "")
    groups[tag] = groups[tag] "  " $0 "\n"; n[tag]++; total++
  }
  END {
    if (count == "--count") { printf "code TODOs: %d (untagged: %d)\n", total, n["untagged"]; exit }
    for (t in groups) printf "## %s (%d)\n%s\n", t, n[t], groups[t]
  }'
