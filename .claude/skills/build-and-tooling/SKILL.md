---
name: build-and-tooling
description: "Use when building CleverKeys on Termux or WSL: gradle-guard memory caps, the in-process Kotlin compiler, the ENABLE_VERBOSE_LOGGING inlining trap, or WSL checkout setup."
---

# Build and tooling on Termux and WSL

Scope: gradle-guard memory caps, in-process Kotlin compiler, ENABLE_VERBOSE_LOGGING inlining trap, WSL checkout environment.

Sections moved verbatim from the repo `CLAUDE.md` on 2026-12-02 (repo health audit H2,
`docs/audit/2026-12-02-repo-health-audit.md`). Read before matching work.

## Kotlin compiler execution on Termux

Use `-Pkotlin.compiler.execution.strategy=in-process` (Gradle property), not the old
`-D` system property. Kotlin 2.0 ignored the latter and spawned a separate 1 GiB daemon;
a full compile spent most CPU in parallel GC. `gradle-guard.sh` now uses `-P` (2026-10-06).

## Gradle-guard memory caps (2026-10-17)

With the current source size, `compileDebugKotlin` can OOM the heap at the 1 GiB default and
`compileDebugUnitTestKotlin` can hit `AssertionError: Metaspace` at 256 MiB. Use
`GRADLE_GUARD_XMX=1536m GRADLE_GUARD_METASPACE=384m` for test runs; check the log for the
real error before blaming code (a red build may never have reached the tests).

- **Tap predictor vs swipe lexicon frequency scales** → `.claude/skills/dictionary-pipeline/SKILL.md` (moved 2026-11-14).

## WSL/Linux checkout

**On the WSL/Linux checkout** (not Termux) Gradle needs both of these exported first,
or it fails with "requires Java 17 ... currently using Java 11" then "SDK location not found"
(sdkman's `current` JDK is 11 and there is no `local.properties`):
```bash
export JAVA_HOME=/home/will/.sdkman/candidates/java/17.0.13-tem
export PATH=$JAVA_HOME/bin:$PATH
export ANDROID_HOME=/home/will/Android/Sdk ANDROID_SDK_ROOT=$ANDROID_HOME
```
`~/Android/Sdk` is the complete one (platforms 19/34/36, build-tools 34/35); `~/android-sdk`
is the older Termux-style tree. `ew-cli` is NOT installed here and `EW_API_TOKEN` is NOT in
this environment — instrumented runs happen on the Termux device.

## `ENABLE_VERBOSE_LOGGING` const-inlining trap

**`ENABLE_VERBOSE_LOGGING` const-inlining trap (2026-08-17).** `BuildConfig.ENABLE_VERBOSE_LOGGING`
is `System.env.LOCAL_BUILD == "true"`, and Kotlin inlines it at every call site. Running
`gradlew compileReleaseKotlin` *without* `LOCAL_BUILD` bakes `false` into the consuming class,
and **incremental compilation keeps the stale constant** even after a later `LOCAL_BUILD=true`
build regenerates the flag as `true` — so debug-gated code silently no-ops with no error.
The other direction is worse: `false` after a verbose build keeps logging typed text, so
a `LOCAL_BUILD=false` run of `build-on-termux.sh` always builds clean. That is the default for a
release build signed with your own `RELEASE_KEYSTORE` (since 2026-12-25); every other build of the
script defaults to `true`, and a value you set wins. For your own key with the logging, add
`--clean` so the inlined `false` goes: `LOCAL_BUILD=true ./build-on-termux.sh release --clean`.
Fix: `rm -rf build/tmp/kotlin-classes/release`. Bit the `MemoryProbe` work; costs a whole
measurement run if unnoticed, because the symptom is *absence of log output*, not a failure.
