#!/usr/bin/env bash
#
# fetch-test-voice-pack.sh — the tiny English voice pack the voice tests use, downloaded from the
# repository's `langpacks` release and checked against its pinned sha256.
#
#   bash scripts/fetch-test-voice-pack.sh [DEST_DIR]
#
# DEST_DIR defaults to src/androidTestModels/assets/voicepack (git-ignored), where
# `-PtestVoicePack` (only this pack + the tracked sample clip) and `-PtestModels` (everything)
# pick it up for the androidTest APK. CI's JVM job passes build/voicepacks.
#
# This file is the ONE place the pin lives: .github/workflows/ci.yml and instrumented-full.yml
# call it rather than repeating the hash. A pack already at DEST_DIR with the pinned hash is kept
# (no download); one with another hash is replaced. Needs `gh` (authenticated, or GH_TOKEN on CI)
# and sha256sum. Runs the same on CI's ubuntu runner and on Termux (`bash scripts/...`).
set -euo pipefail

VOICE_PACK=voicepack-moonshine-v2-tiny-en.zip
VOICE_PACK_SHA256=33ec8c87105f7adf40e6f284e21f3943b6497ba258dfeb6fc171855f49f61e19

repo_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
dest="${1:-$repo_dir/src/androidTestModels/assets/voicepack}"

# True when $1 is the pinned pack.
pinned() { echo "$VOICE_PACK_SHA256  $1" | sha256sum -c --status - 2>/dev/null; }

if [ -f "$dest/$VOICE_PACK" ] && pinned "$dest/$VOICE_PACK"; then
    echo "fetch-test-voice-pack: $dest/$VOICE_PACK present with the pinned sha256"
    exit 0
fi

# GITHUB_REPOSITORY on CI; otherwise the checkout's own GitHub remote.
repo="${GITHUB_REPOSITORY:-$(cd "$repo_dir" && gh repo view --json nameWithOwner -q .nameWithOwner)}"
mkdir -p "$dest"
# Downloaded beside the destination and renamed into place only once verified, so an
# interrupted or tampered download never sits where the build reads it.
staging="$(mktemp -d "$dest/.fetch.XXXXXX")"
trap 'rm -rf "$staging"' EXIT
gh release download langpacks -R "$repo" -p "$VOICE_PACK" -D "$staging" --clobber
if ! pinned "$staging/$VOICE_PACK"; then
    echo "fetch-test-voice-pack: $VOICE_PACK from $repo does not match the pinned sha256 $VOICE_PACK_SHA256" >&2
    sha256sum "$staging/$VOICE_PACK" >&2
    exit 1
fi
mv -f "$staging/$VOICE_PACK" "$dest/$VOICE_PACK"
echo "fetch-test-voice-pack: $dest/$VOICE_PACK fetched from $repo, sha256 verified"
