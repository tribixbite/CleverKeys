---
name: android-platform-lessons
description: "Use before CleverKeys work that touches Compose dialogs, sliders or produceState, Kotlin init order or comment nesting, Regex native memory on ART, CI lint (NewApi, ProduceState), self-defined permissions, or pure helpers beside Views."
---

# Android, Kotlin and Compose platform traps

Scope: Compose dialogs/sliders/produceState, Kotlin init order and comment nesting, Regex native memory on ART, CI lint (NewApi, ProduceState), self-defined permissions, pure helpers beside Views.

Sections moved verbatim from the repo `CLAUDE.md` on 2026-12-02 (repo health audit H2,
`docs/audit/2026-12-02-repo-health-audit.md`). Read before matching work.

## Kotlin view initialization order

Fields used by `reset()`/`setKeyboard()` must precede the constructor `init` block.
Later property initializers run afterward; new continuous-swipe cancellation state
caused a real null-list constructor crash caught by native view tests (2026-10-06).

## Compose dialog stacking order

Compose `Dialog` windows stack in the order they are FIRST composed. A sub-dialog composed
before its parent in the same frame (e.g. an edit mode that opens the label step at once)
ends up hidden UNDER the parent and taps look like no-ops. Compose sub-dialogs after the
parent `Dialog` (CommandPaletteDialog, Saga 2026-10-07).

## Compose produceState and CI lint (2026-11-12)

CI's `lintDebug` fails `ProduceStateDoesNotAssignValue` on a `produceState` producer that
returns early, and still did after it assigned `value` in one expression on every path (two red
runs). Use `remember(key) { mutableStateOf(cached) }` + `LaunchedEffect(key)` instead; lint is
too slow to run here (~45 min), so this check only shows up in CI.

## SDK test seams and CI lint (2026-11-18)

A `sdk: Int = SDK_INT` parameter guarding an API 30 call hides the guard from lint's NewApi
check, and CI's lint went red on every commit after `7add2860`. Adding a real `SDK_INT` check
breaks the seam (the mock tier folds SDK_INT to 0). Put the call in a `@RequiresApi` helper and
give the guarded caller a targeted `@SuppressLint("NewApi")` with the reason (`d572b508`).

## Kotlin Regex and native memory on ART (2026-11-28)

On Android a `java.util.regex.Matcher` is ICU4C with its own native copy of the input, freed only
when the GC runs its cleaner, and Kotlin's `Regex.findAll` makes a new Matcher per match (so does
`String.toDoubleOrNull`, which screens with a Regex). One `findAll` over the 104 KB French
attested table left the native heap at ~584 MB (Note10+); HotSpot tests cannot see it. Parse data
files with Gson's `JsonReader`; check with `Debug.getNativeHeapSize()` (`CtcAttestedFrequencyNativeMemoryTest`).

## Compose "Recording currently in progress" crashes

A throw inside an AndroidView's draw leaves Compose's RenderNodeLayer recording open;
the NEXT frame dies with this message and no app frames, and Espresso swallows the real
throw. Draw the view into `RenderNode.beginRecording()` in a test to surface it (2026-10-08).

## Compose slider steps (2026-10-20)

`Slider(steps = n)` means n stops BETWEEN the ends, so a 0..100 slider in 1s needs 99. About 40
settings sliders passed the interval count and every stop fell between two values. Settings
sliders take `increment` (`SettingsSlider`); raw `Slider`s must use `sliderSteps(range, inc)`.

## Self-defined permissions and authorities (2026-10-26)

Write every `<permission>` and provider authority as `${applicationId}.…` (Kotlin:
`BuildConfig.APPLICATION_ID`). A fixed name blocks a differently signed package from installing
(INSTALL_FAILED_DUPLICATE_PERMISSION): the debug and release builds could not coexist.

## Pure helpers beside Android views (2026-10-03)
- An Android View companion can still class-load Android-only outer types under pure JVM tests. Keep Android-free policies in a separate object in the existing source file (as `EmojiGlyphSupport`), rather than the View companion.
