# CLAUDE.md - CleverKeys Development Context

## ⚠️ CONCURRENT SESSIONS SHARE THIS WORKING TREE
Multiple Claude sessions may work this repo simultaneously in the SAME directory
(confirmed 2026-07-20: a geoswipe session clobbered another session's uncommitted
edit via checkout). Rules: commit small and IMMEDIATELY after verifying a fix;
check `git log` for foreign commits before assuming tree state; never assume an
uncommitted working-tree edit survives across long waits; before editing a file
another session may own (check recent commit authorship/subjects), prefer
committed coordination over working-tree edits.

## Shared git INDEX between sessions (2026-10-23)

**Preferred (2026-12-02): work in your own worktree** — `scripts/agent-worktree.sh add <name>`
(branch `agent/<name>` in `../cleverkeys-wt/<name>`, build files copied, test assets hard-linked;
`list`, `remove <name>`). Its own index and tree make the rules below unnecessary; builds still
queue on gradle-guard's lock. If you do work in this shared checkout:

Never `git add` to the shared `.git/index`: another session's `git commit` takes everything
staged (a Persian pack commit swept in a whole uncommitted feature). Commit from a private index
(`GIT_INDEX_FILE=<scratch> git read-tree HEAD`, add, commit) and re-read HEAD right before
committing — an index read before a foreign commit records that commit's files as deleted.
After such a commit the SHARED index still holds the old blobs (`git status` shows `MM`/`AD`/`D `
on your paths), so the next session's plain `git commit` would revert you: run
`git restore --staged <your paths>` right after committing (2026-11-04). Discarding work is the
same: restore only an explicit list of YOUR paths, never `git diff --name-only`, `.` or
`checkout -- .` (a whole-tree restore wiped another session's uncommitted line, 2026-12-02).

## Session startup

1. `memory/todo.md` "Open now": the only authoritative task list (open items, owners, links).
2. `memory/HANDOFF.md`: reference state, dated pointers and rules.
3. `docs/TABLE_OF_CONTENTS.md` and the spec in `docs/specs/` for the area (create one from
   `docs/specs/SPEC_TEMPLATE.md` if missing; implement and test to it; close the item in todo.md).
4. The matching skill below, before starting the work.

**Branches (maintainer, 2026-12-06):** `main` is the release branch: frozen at the release
candidate, it takes only blocker fixes (with approval) and release docs (CHANGELOG,
RELEASE_RECORD, tracking). All other work (features, refactors, tests, scripts, docs) lands
on **`develop`**: start from `origin/develop` (`scripts/agent-worktree.sh add` does) and push there.
CI runs the JVM suites and the instrumented suite on `develop` pushes. Merge `main` into `develop`
after each main commit. For 2.0.0 the maintainer merged `develop` into `main` BEFORE the tag
(2026-12-14: main fast-forwarded to `bdddb65c9`, RC2 and the tag come from it), so the two are level;
after the tag, resume main = release branch, develop = work. Verification may break code on
a throwaway branch (fail-first, mutation runs), never merged.
Pushes to origin/main and origin/develop are authorized (maintainer, 2026-10-07/10-21,
2026-12-06); a tag, version bump, release or GitHub post is not. Push state: `git status -sb` (hashes written in docs go stale).
Swipe = CTC (default) + geometric; the neural engine is removed (ADR-011). Closed audits and
ledgers live in `docs/history/` and `docs/audit/`; never treat them as an open queue.
`docs/plans/v2.0.0-manual-test-checklist.md`: agents MAY edit it and run its items (maintainer,
2026-10-25).

## 📚 **SKILL FILES (READ BEFORE TASK MATCHES)**

`.claude/skills/` contains task-specific reference docs. **ALWAYS read the relevant skill BEFORE starting work on a matching topic** — they encode hard-won lessons and exact procedures the main context doesn't reproduce.

| Trigger phrase | Skill file |
|---|---|
| "release", "tag", "publish", "version bump", "F-Droid", "fastlane", "changelog" | `.claude/skills/release-process/SKILL.md` |
| "adb", "test phone", "Seeker", "Saga", "uiautomator", "screencap", "instrumented on a phone", "heap probe", "RELEASE_RECORD anchor", test rename | `.claude/skills/device-testing/SKILL.md` |
| Compose `Dialog`/`Slider`/`produceState`, "lint NewApi", Kotlin init order, `Regex` native memory, `<permission>`/authority names | `.claude/skills/android-platform-lessons/SKILL.md` |
| "gradle-guard", "OOM", "Metaspace", "in-process Kotlin", `ENABLE_VERBOSE_LOGGING`, "WSL checkout" | `.claude/skills/build-and-tooling/SKILL.md` |
| "clipboard", "pinned", "todo", "tag" (clipboard) | `.claude/skills/clipboard-panel-architecture/SKILL.md`, `.claude/skills/clipboard-tag-system/SKILL.md`, `.claude/skills/clipboard-todo-system/SKILL.md` |
| "IME toast", "feedback", "pulse" | `.claude/skills/ime-visual-feedback/SKILL.md` |
| "key routing", "edit mode", "search mode" in IME | `.claude/skills/ime-key-routing/SKILL.md` |
| "ew-cli", "instrumented test", "emulator.wtf", "which tests to run", "CI" | `docs/specs/testing-procedure.md`, then `.claude/skills/ew-cli-testing/SKILL.md` |
| "dictionary", "VocabularyTrie", "predictor", "accent misspelling", "unaccented words", "blocklist", "build_wordlist" | `.claude/skills/dictionary-pipeline/SKILL.md` |
| "contraction", "apostrophe", "elision", "collision", `don't`/`c'est` display | `.claude/skills/contraction-system/SKILL.md` |
| "settings", "SharedPreferences" | `.claude/skills/settings-preferences/SKILL.md` |
| "wiki", "Astro", "site docs" | `.claude/skills/wiki-documentation/SKILL.md` |
| "emoji panel" | `.claude/skills/emoji-panel/SKILL.md` |
| "content pane layout", "GIF pane", "topPane" | `.claude/skills/content-pane-layout/SKILL.md` |
| "theme", "Monet", "Material You", "DIY theme", "Theme Manager", "per-layout theme", "magnifier colours" | `.claude/skills/theme-system/SKILL.md` |
| "Quick Settings tile", "minimize", "floating button", "FAB", "summon", "hide_keyboard", "overlay permission", "rotation hides the keyboard", "RotationShowGuard" | `.claude/skills/keyboard-tile-and-minimize/SKILL.md` |
| "autocorrect ranking", "channel ranking", "κ"/"kappa", "δ"/"delta", "Ranking & Tuning", "AutocorrectTuning" | `.claude/skills/settings-preferences/SKILL.md` § Autocorrect Knobs + `autocorrect/AutocorrectTuning.kt` + `docs/eval/2026-10-18-channel-autocorrect-ranking.md` |
| "editor commands", "RustDesk", "blind field", "terminal", "TYPE_NULL", "process-text", "inline field" | `.claude/skills/ime-key-routing/SKILL.md` |
| "swipe-to-delete", "Undo" (clipboard rows) | `.claude/skills/clipboard-panel-architecture/SKILL.md` § Swipe to delete a row |
| "Persian", "half-space", "ZWNJ", "U+200C", "ArabicScriptFold", "WordChars" | `.claude/skills/dictionary-pipeline/SKILL.md` § Arabic-script lookup fold, `.claude/skills/ime-key-routing/SKILL.md`, `.claude/skills/contraction-system/SKILL.md`; spec `docs/specs/dictionary-and-language-system.md` |
| "voice input", "speech", "dictation", "STT", "voice pack", "Moonshine", "microphone" | `docs/specs/voice-input.md` (engine-neutral `stt/`, only `stt/moonshine/` knows the engine — `SttArchitectureDriftTest`); research `docs/research/2026-10-28-stt-engine-deep-dive.md` |
| "translations", "strings audit", "locale", `formatted="false"`, escaped quotes | `.claude/skills/translations/SKILL.md` + `docs/audit/2026-10-22-translation-audit.md` (tool matrix) + `TranslationFormatParityTest` |
| "scene", "aurora", "animated backdrop", "Animated scenes", "frame cost", "gfxinfo", "power rails", "Perfetto", "SurfaceControl" | `.claude/skills/scene-backdrops-and-power/SKILL.md`; spec `docs/specs/scene-backdrops-and-power.md` |
| "ORT arena", "XNNPACK", "STT harness", `moonshine_stream_ort.py`, voice engine memory | `.claude/skills/voice-input-engine/SKILL.md` |
| "static LM", "cklm", `build_static_lm.py`, "FLOOR_ONE", "short-word CTC", `ad`/`wet`, swipe ranking experiment | `.claude/skills/language-model-and-swipe-evals/SKILL.md` |

**Release-specific reminder**: When user says any release-related word, READ `.claude/skills/release-process/SKILL.md` FIRST. It documents the fastlane changelog model (`fastlane/metadata/android/en-US/changelogs/{baseCode}{abi}.txt`), the F-Droid API queries for current state, and the version-code math. Do NOT confuse `metadata/fdroid/tribixbite.cleverkeys.yml` (build recipe) with the fastlane changelogs (release notes).

---

## 🎯 **PROJECT OVERVIEW**

CleverKeys is a Kotlin rewrite of `Julow/Unexpected-Keyboard` with on-device swipe prediction
(CTC: ONNX encoder + pure-JVM trie beam, and a geometric decoder; no cloud, no INTERNET
permission), a clipboard manager, language packs and voice input.

---

## 🚨 **CRITICAL DEVELOPMENT PRINCIPLES**

**IMPLEMENTATION STANDARDS:**
- **NEVER** use stubs, placeholders, or mock implementations.
- **NEVER** simplify functionality to make code compile.
- **ALWAYS** implement features properly and completely.
- **ALWAYS** do things the right way, not the expedient way.

**TESTING POLICY** (rewritten 2026-09-03; supersedes the old "never test via ADB" rule):
- **ADB testing IS allowed.** PREFER the dedicated test phones: Pixel 8 Pro, the two Sagas (the
  second one has Termux) and the Seeker. Their addresses are DHCP leases — the current ones are
  kept in `memory/todo.md` "Open now" (test-phones paragraph); rediscover with `nmap -sn` and
  `getprop ro.product.model`. The Pixel's wireless-debugging port also rotates (global CLAUDE.md).
- **NEVER** run UI tests against the Termux HOST phone itself — this device is the dev box.
- **Which suite runs where and when: `docs/specs/testing-procedure.md`** (2026-12-03). In short:
  pure/mock JVM tests first; instrumented tests on GitHub's emulators (nightly, or a targeted
  `gh workflow run instrumented-full.yml -f test-class=…`), on emulator.wtf only by that doc's §3
  (access restored 2026-12-03 under an open-source grant: batched, frugal), on the three LAN phones
  before a tag (`scripts/device-suite.sh <ip>`, that doc's §6); ADB for what none of them covers (visual checks, real-IME feel, device state).
  Phone recipes and dated lessons: `.claude/skills/device-testing/SKILL.md`.
- Saga hard rules stand: **never** framework restart (`stop`/`start` — bricks it), leave no
  trace (return focus, reinstall nothing extra), restore any settings you change (e.g. `ime set`).
- PAL: Gemini 3.8 (`gemini-3.8-flash`) only, never 3.1; if PAL fails, proceed locally with
  independent validation (maintainer, 2026-10-02).

## Architecture

Package `tribixbite.cleverkeys` under `src/main/kotlin/tribixbite/cleverkeys/`: a large flat
root (IME service, keyboard views, `Config`, predictors, `WordChars`) plus subpackages: `swipe/`
(engine routing; `ctc/` CTC beam; `geometric/` the layout-agnostic fallback, spec
`docs/specs/geometric-swipe-engine.md`), `ui/settings/` (`sections/`, `io/`), `clipboard/`
(+ `sanitize/`), `theme/`, `backup/`, `customization/`, `activities/`, `stt/` (voice; only
`stt/moonshine/` knows the engine), `autocorrect/`, `gif/`, `prefs/`, `langpack/`, `gesture/`,
`emoji/`, `contextaware/`, `popover/`, `wiring/`, `ml/`, `a11y/`, `personalization/`, `persist/`,
`minimize/`, `onnx/`, `legal/`, `autofill/`. Counts go stale: derive them from HEAD, never the
shared working tree:
`git ls-tree -r HEAD --name-only src/main/kotlin/tribixbite/cleverkeys | sed 's#.*/cleverkeys/##' | awk -F/ '{print (NF==1?"(root)":$1)}' | sort | uniq -c`

> **`activities/`, `clipboard/` and `emoji/` are DIRECTORY-ONLY groupings** (ARC-048 R4):
> the files inside them still declare `package tribixbite.cleverkeys`, because Kotlin
> does not couple directory to package. That is deliberate — it bought the tidier tree
> for zero import churn. Do not "fix" the package statements without also fixing every
> importer. Consequence to remember: a source-scanning drift test that addresses a file
> by repo path must use the new path (e.g. `activities/SettingsActivity.kt`), while
> anything addressing it by FQCN (AndroidManifest, `proguard-rules.pro` keeps,
> `pureTestClasses` in build.gradle) is unaffected.

## 🚀 **DEVELOPMENT COMMANDS**

### **BUILD:**

**🚨 ALL Gradle invocations MUST go through `scripts/gradle-guard.sh`** — never call
`gradlew`/`sh gradlew` directly, including from retry loops, background monitors, and
one-off "just check" builds. Written after the 2026-08-29 incident: ~21 concurrent
monitors stacked 8+ daemon JVMs, 12GB into swap, load average 40. The wrapper enforces:
a device-wide flock singleton (`$HOME/.cache/cleverkeys-build.lock`; queued builds wait,
exit 75 on timeout), `--no-daemon` + in-process Kotlin + leaked-JVM sweep on exit,
bounded memory (`-Xmx1024m`, SerialGC, 1 worker, exit 76 if MemAvailable < 1.5GB), and
retries capped at 3 with 60/300/900s backoff on *environmental* failures only. Env
knobs (`GRADLE_GUARD_XMX`, `GRADLE_GUARD_RETRIES`, …) are documented in its header.
Run at most ONE monitor loop per build and always kill it when the build ends.

```bash
# Test compilation
scripts/gradle-guard.sh compileDebugKotlin

# Release build (routes through gradle-guard). Without --no-install it installs on THIS
# phone, i.e. the user's own copy: only when updating that copy is the point.
./build-on-termux.sh release --no-install

# Run tests
scripts/gradle-guard.sh test
```

**Full test suite = GitHub CI, not this box (maintainer, 2026-12-03).** `ci.yml` runs every pure
and mock test on each push (mock in 3 parallel shards), and `instrumented-full.yml` the
instrumented suite on API 34 when app or test code changed; here the whole run takes over 40 min and
holds gradle-guard's lock against every other session. Locally run only the classes you touched
(`-PtestClass=<names relative to tribixbite.cleverkeys>`; a whole mock run here: one
`-PmockShard=<i>/3` at a time), push, keep working, then read the result:
`gh run list -w CI -L 3` and `gh run view <id> --log | rg 'OK \(|Skipped tests|FAILURES'` (poll with
`gh run view <id> --json status,conclusion`; `gh run watch | grep` breaks here). Replay tests that
need the local trace pool (`~/.cache/cleverkeys-test/`) skip on CI: after a swipe/CTC change run
them here. The test APK leaves out the 194 MB of local test models unless built with
`-PtestModels`. The full procedure, per change type: `docs/specs/testing-procedure.md` §2.
CI's `build-apk.yml` makes debug APKs only; the user's release copy is
`./build-on-termux.sh release --no-install`.

### Which APK
- Manual and device checks, and the user's copy: the RELEASE APK
  (`build/outputs/apk/release/CleverKeys-v*.apk`), never a debug one.
- Instrumented runs (orchestrator, emulator.wtf, CI): the DEBUG app + androidTest APKs (the
  `.debug` package; both debug-signed). Never sign a test build with the release key.
- A release APK built by `build-on-termux.sh` with your own `RELEASE_KEYSTORE` does not log
  verbosely (since 2026-12-25; clean build). The copy that logs is asked for:
  `LOCAL_BUILD=true ./build-on-termux.sh release --clean`. Signed with the throwaway key it logs by
  default. The script prints which kind it built. A `LOCAL_BUILD=true` APK
  (`BuildConfig.ENABLE_VERBOSE_LOGGING`) logs typed text: never hand one out or attach it to
  a release; publish only what `release.yml` signs.

### Debugging
```bash
scripts/gradle-guard.sh compileDebugKotlin --continue   # compilation errors
logcat -s "CleverKeys" "System.err" "AndroidRuntime"   # logs
```
Build traps (const-inlined verbose flag, memory caps, WSL environment): `.claude/skills/build-and-tooling/SKILL.md`.

A comment or doc citing `CLAUDE.md "<section>"` for a section not in this file: the section moved
verbatim to a skill, listed in `docs/history/claude-md-moved-sections.md`.
