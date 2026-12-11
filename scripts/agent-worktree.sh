#!/data/data/com.termux/files/usr/bin/bash
# agent-worktree.sh — one git worktree per agent session (repo health audit H23, 2026-12-02).
#
# Why: concurrent sessions in the ONE shared checkout clobbered each other's uncommitted
# edits and needed the private-index commit protocol (CLAUDE.md "Shared git INDEX"). A
# session that works in its own worktree has its own index and working tree; only the
# commit graph is shared. Builds stay serialised by scripts/gradle-guard.sh's device-wide
# lock, and gradle-guard builds the worktree it is run from (it cd's to its own repo dir).
#
# Usage:
#   scripts/agent-worktree.sh add <name> [<base>]   create ../cleverkeys-wt/<name> on a new
#                                                   branch agent/<name> from <base> (default
#                                                   origin/$CK_INTEGRATION_BRANCH after a fetch)
#   scripts/agent-worktree.sh list                  worktrees with branch, age and dirty state
#   scripts/agent-worktree.sh remove <name>         remove it (refuses while it has uncommitted
#                                                   changes or commits not on the integration
#                                                   branch)
#
# A new worktree gets the git-ignored files a build needs: local.properties and
# src/main/assets/compose_data.bin (generated; the build regenerates it if missing), and,
# when present, the androidTest ctc_bench and voicepack assets that an unfiltered
# instrumented run needs. Land work with: commit on agent/<name>, then from the worktree
# `git fetch && git rebase origin/develop && git push origin HEAD:develop`.
#
# Integration branch (2026-12-06): new work lands on `develop`; `main` is the release branch
# (frozen at the release candidate, blocker fixes only, see CLAUDE.md "Branches"). Override
# with CK_INTEGRATION_BRANCH=main for a blocker fix. Tags and releases need the maintainer.
set -euo pipefail

MAIN_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WT_ROOT="$(dirname "$MAIN_DIR")/cleverkeys-wt"
# Branch new work starts from and lands on (see the header).
INT="${CK_INTEGRATION_BRANCH:-develop}"

die() { echo "agent-worktree: $*" >&2; exit 1; }

# Only [A-Za-z0-9._-]: the name becomes a directory and a branch name.
check_name() {
  [[ "${1:-}" =~ ^[A-Za-z0-9._-]+$ ]] || die "name must match [A-Za-z0-9._-]+ (got '${1:-}')"
}

# Copy a git-ignored path from the main checkout if it exists there.
copy_ignored() {
  local rel="$1" dest="$2"
  if [[ -e "$MAIN_DIR/$rel" ]]; then
    mkdir -p "$(dirname "$dest/$rel")"
    if [[ -d "$MAIN_DIR/$rel" ]]; then
      # Hard links: the asset dirs are read-only test data (voicepack is ~180 MB), so
      # linking costs no space; fall back to a copy across filesystems.
      # Only the git-IGNORED files: the directory also holds tracked files (voicepack/README.md,
      # sample.wav), and copying those showed the SOURCE checkout's version (e.g. main's older
      # README) as a modification in every new worktree (2026-12-11). On Termux the link fails
      # (Android refuses hard links in app storage) and the copy fallback runs.
      local f
      while IFS= read -r f; do
        [[ -n "$f" ]] || continue
        mkdir -p "$(dirname "$dest/$f")"
        ln -f "$MAIN_DIR/$f" "$dest/$f" 2>/dev/null || cp -a "$MAIN_DIR/$f" "$dest/$f"
      done < <(git -C "$MAIN_DIR" ls-files --others --ignored --exclude-standard -- "$rel")
    else
      cp -a "$MAIN_DIR/$rel" "$dest/$rel"
    fi
    echo "  copied $rel"
  fi
}

cmd_add() {
  local name="${1:-}" base="${2:-}"
  check_name "$name"
  local dir="$WT_ROOT/$name" branch="agent/$name"
  [[ -e "$dir" ]] && die "$dir already exists"
  git -C "$MAIN_DIR" show-ref --quiet "refs/heads/$branch" && die "branch $branch already exists"
  if [[ -z "$base" ]]; then
    git -C "$MAIN_DIR" fetch --quiet origin
    base="origin/$INT"
  fi
  mkdir -p "$WT_ROOT"
  git -C "$MAIN_DIR" worktree add --quiet -b "$branch" "$dir" "$base"
  echo "created $dir on $branch from $(git -C "$dir" rev-parse --short HEAD)"
  copy_ignored local.properties "$dir"
  copy_ignored src/main/assets/compose_data.bin "$dir"
  # Local-only test models, packed into the test APK only with -PtestModels (build.gradle).
  copy_ignored src/androidTestModels/assets/ctc_bench "$dir"
  copy_ignored src/androidTestModels/assets/voicepack "$dir"
  echo "build there with: $dir/scripts/gradle-guard.sh <tasks>"
}

cmd_list() {
  git -C "$MAIN_DIR" worktree list --porcelain | awk '
    /^worktree /{wt=$2} /^branch /{br=$2} /^detached/{br="(detached)"}
    /^$/{if (wt!="") print wt "\t" br; wt=""; br=""}
    END{if (wt!="") print wt "\t" br}' |
  while IFS=$'\t' read -r wt br; do
    local dirty="clean" age="?"
    if [[ -d "$wt" ]]; then
      [[ -n "$(git -C "$wt" status --porcelain 2>/dev/null | head -1)" ]] && dirty="DIRTY"
      age="$(git -C "$wt" log -1 --format=%cr 2>/dev/null || echo '?')"
    else
      dirty="MISSING (git worktree prune)"
    fi
    printf '%-8s %-28s %-16s %s\n' "$dirty" "${br#refs/heads/}" "$age" "$wt"
  done
}

cmd_remove() {
  local name="${1:-}"
  check_name "$name"
  local dir="$WT_ROOT/$name" branch="agent/$name"
  [[ -d "$dir" ]] || die "$dir does not exist"
  [[ -z "$(git -C "$dir" status --porcelain)" ]] || die "$dir has uncommitted changes; commit or discard them first"
  git -C "$MAIN_DIR" fetch --quiet origin
  local unmerged
  # `git cherry` compares patches, so a commit landed by cherry-pick (the usual route: a
  # temporary worktree on origin/$INT) counts as landed; `log origin/$INT..branch` did not.
  unmerged="$(git -C "$MAIN_DIR" cherry "origin/$INT" "$branch" 2>/dev/null | awk '/^\+/ {n++} END {print n+0}')"
  [[ "$unmerged" -eq 0 ]] || die "$branch has $unmerged commit(s) not on origin/$INT; land them first"
  git -C "$MAIN_DIR" worktree remove "$dir"
  # -D: the unmerged check above already proved origin/$INT contains every commit's patch.
  git -C "$MAIN_DIR" branch -D "$branch" >/dev/null
  echo "removed $dir and $branch"
}

case "${1:-}" in
  add) shift; cmd_add "$@" ;;
  list) cmd_list ;;
  remove) shift; cmd_remove "$@" ;;
  *) sed -n '2,25p' "${BASH_SOURCE[0]}"; exit 2 ;;
esac
