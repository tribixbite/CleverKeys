# Instrumented test audit, part 01 (74 files, 655 `@Test`)

HEAD `77436804f`, read-only. Paths are under `src/androidTest/kotlin/tribixbite/cleverkeys/` unless
they start with `src/`. Nothing was built or run. CI evidence is the instrumentation logs of run
47101442454 (2026-12-03, API 34 and 36, all four shards), fetched with `gh api`; copies are in
`scratchpad/cilogs/`.

Every row was checked against the test source. Rows that also depend on main code name the main
file and line. The one inference that is not verified by code in this repo (the platform's
3-second reconnect window, section 3.1) is marked as such.

Summary of counts: 1. appearance-only 34 rows covering 61 tests; 2. stale 9 rows; 3. CI fragility
10 files traced for the keyboard stall (3.2) plus 21 other rows (3.3); 4. app bugs 0 confirmed,
2 unconfirmed observations.

---

## 3.1 Why the keyboard never appears on the GitHub emulators (read this first)

All "timed out waiting for the keyboard" failures share one state: **`CleverKeysService.getInstance()`
is null for the whole 15 s wait**. The service was never created in the test process; nothing about
screen size, hardware keyboard or the input view is involved.

Evidence from the logs:

| Observation | Where |
|---|---|
| `shown=null view=false height=null … orientation=0` (every field that reads `service()` is null; orientation 0 is the helper's "no service" value) | ModifierState, all 12 failures, API 34 and 36 |
| `shown=false orientation=0 text='<no connection>'` (same: `service()?.currentInputConnection` is null because the service is) | LearningThroughTheService, all 3 |
| `window=null lp=null` | RotationClamp |
| `test requires a distinct original IME` at `CtcImportedPackInstrumentedTest.kt:668` | so `default_input_method` is already the debug CleverKeys when a test starts: every test's `ime set` is a no-op, and every tearDown `ime set $originalIme` restores nothing |
| The first IME test after tests that open no activity passes, the following ones fail | shard 0: `LookSuggestionBarInstrumentedTest` (no activity) → `ModifierState…:.` one pass, then 3 failures. Shard 3: ModifierState follows `LearningThroughTheService` (activity) → 5 of 5 fail |
| Each failing test lasts about 17.5 s = 15 s wait + 2.5 s | so the field takes focus under 3 s after the process starts |
| In this part the rule "fails when the previous test opened an activity, passes when it did not" holds for every sequence checked | LearningThrough after `LayoutManagerActivityComposeTest` fails; NightMode after ModifierState fails; RotationClamp after `RenderingTruth` (no activity) passes in shard 0 and after `ProcessTextResult` fails in shard 1; LayoutThemeSuggestionBar after `LayoutSubkeyCopy` fails. One sequence outside this part does not fit and I did not read that file: `EditedClipPaste.aFragmentCut…` fails right after `DynamicTemplateTest` (API 34 shard 1) |
| Tests that reach the field later, or tap it, get a keyboard | `WebViewLearnWindow` (`shown=true orientation=1`, after a page load and a UiAutomator tap), `SettingsSearchResultHidesKeyboardTest` (tap; passes), `CtcImportedPack` lifecycle test (slow setUp; got through 20 show/hide cycles), `KeyboardHeightAfterHiddenRotation` (passes) |

Mechanism (inferred, from AOSP `InputMethodManagerService`/`InputMethodBindingController`, not
reproduced here): under the orchestrator every test is its own `am instrument`, which force-stops
the target package. The debug CleverKeys is the *selected* IME on CI (`emulator-ci.sh:61`), so the
system holds a connection to a service whose process was just killed. When the previous test's
activity dies, focus returns to the launcher, the system rebinds the IME and stamps a new bind
time; the force-stop then removes that binding before it connects. The test's field takes focus
within 3 s of that stamp, `startInput` answers "waiting for connection" (`TIME_TO_RECONNECT` =
3 s) and nothing asks again, because nothing changes focus afterwards. On the phones the selected
IME is the *release* package, so `ime set <debug>` is a real switch: the stale binding is dropped
and the next focus binds at once.

Proposed fix, two halves (either one alone should clear it; both make it robust):

1. `.github/scripts/emulator-ci.sh` `full)` mode: do not leave CleverKeys selected. Keep
   `ime enable "$IME_COMPONENT"` (line 60), move `ime set` (line 61) and the `dumpsys` assertion
   out of the `full` path (or follow them with `adb shell ime set "$(adb shell ime list -s | grep -v "^$IME_COMPONENT$" | head -1)"`).
   Each test then switches for real, as on a phone, and `CtcImportedPack:668` holds.
2. One shared helper for the 11 files that repeat `ime enable` + `ime set` (list in 3.2), so a test
   that died before its tearDown cannot poison the rest of the shard:

```kotlin
/** Selects the debug IME with a fresh binding; returns what to restore. */
fun selectCleverKeys(shell: (String) -> String, component: String): String {
    val original = shell("settings get secure default_input_method")
    shell("ime enable $component")
    if (original == component) {
        // Already selected: the system may hold a binding to a killed process. Switch away first.
        val other = shell("ime list -s").lines().firstOrNull { it.isNotBlank() && it != component }
        if (other != null) shell("ime set $other")
    }
    val out = shell("ime set $component")
    check("selected" in out) { "ime set failed: $out" }   // today every output is discarded
    return original
}
```

   and, in each wait helper, one retry before giving up: after 3.5 s without a service, call
   `InputMethodManager.restartInput(field)` (or `showSoftInput` again) on the main thread. Add
   `shell("dumpsys input_method | grep -E 'mCurId|mCurClient|mHasMainConnection|mLastBindTime'")`
   and `dumpsys window | grep mCurrentFocus` to the timeout message so the next red run says which
   state it was in.

## 3.2 What each failing file of this part depends on to get the keyboard

All use `ShowImeWithHardKeyboardRule` (sets `show_ime_with_hard_keyboard=1`, restores it). All
discard the output of `ime enable` / `ime set`. None retries.

| File:line | How the IME is selected | Field and show request | Waits on (15 s) |
|---|---|---|---|
| ModifierStateAcrossResetsInstrumentedTest.kt:112-118, 129-131, 158, 185, 306 | `@Before`: `settings get secure default_input_method`, `ime enable`, `ime set ${packageName}/tribixbite.cleverkeys.CleverKeysService` | `ActivityScenario.launch(ImeFieldTestActivity / ImeFieldKeepWindowTestActivity)`, in the app's own process; `src/debug/.../ImeFieldTestActivity.kt:30-31` does `requestFocus()` + `SOFT_INPUT_STATE_ALWAYS_VISIBLE`. No `showSoftInput` | main-thread poll every 50 ms of `service.isInputViewShown && Keyboard2View.height > 0 && layout has 'q'` (plus Shift latched for the sentence-start cases) |
| RealServiceLearning.kt:91-103 → LearningThroughTheServiceInstrumentedTest.kt:57, 87 | `setUp()`: same three commands, then three learning prefs | same two activities | `service()?.isInputViewShown == true` only |
| NightModeKeyboardHeightInstrumentedTest.kt:150-171 | inside the test: `cmd uimode night no`, `ime enable`, `ime set`, then writes pref `theme` | `ClipboardEditTestActivity`, new `EditText`, `requestFocus`, `ALWAYS_VISIBLE`, one `showSoftInput(SHOW_IMPLICIT)` | `isInputViewShown && keyboard.height > 0`, 100 ms poll |
| RotationClampInstrumentedTest.kt:117-126, 145 | `@Before`: same three commands; pref `clipboard_pane_height_percent=70` | `ImeFieldKeepWindowTestActivity` | `isInputViewShown && Keyboard2View.height > 0` |
| LayoutXmlThemeKeyboardInstrumentedTest.kt:119-135 | inside the test | as NightMode | `isInputViewShown` only |
| LayoutThemeSuggestionBarInstrumentedTest.kt:243-259 (`bound…`) | inside the test | as NightMode; `show()` repeats `requestFocus` + `showSoftInput` once | `isInputViewShown == true` |
| LayoutThemeSuggestionBarInstrumentedTest.kt:167-175 (`chrome…`) | inside the test | Chrome on a `data:` textarea, `Thread.sleep(6000)`, `input tap 540 500` | `isInputViewShown == true`. The tap is outside a 320 px wide screen (see 3.3) |
| ProcessTextResultInstrumentedTest.kt:81-92, 130-148 | `@Before`: same three commands, clipboard overlay flag off | `ProcessTextHostActivity` in the TEST APK's process, manifest `stateAlwaysVisible` | host text published, then `service != null && currentInputEditorInfo.packageName == testPackage && getSelectedText == selection` |
| WebViewLearnWindowInstrumentedTest.kt:83-119 | `RealServiceLearning.setUp()` | `WebViewTextareaTestActivity` in `:webviewtest`; UiAutomator `click()` on the textarea | node focused, `isInputViewShown`, a new `EditorInfo`, connection text equals node text. This one got the keyboard; it failed later (3.3) |
| ThemeSettingsActivityComposeTest.kt:122-131 | no IME | n/a | n/a: Cancel/Apply are below the fold (3.3) |

Other files of this part that select the IME the same way and will hit the same stall when they
follow an activity test: `SettingsSearchResultHidesKeyboardTest.kt:61-67` (survives because it taps
the field), `swipe/CtcImportedPackInstrumentedTest.kt:626-631`.

## 3.3 CI-emulator fragility (other than the binding stall)

| File:line | Test | Finding | Proposed fix |
|---|---|---|---|
| swipe/CtcImportedPackInstrumentedTest.kt:668 | keyboardLifecycleAndLongSwipeRetainedHeap | Asserts `originalIme != component`. On CI the debug CleverKeys is the default, so it fails by construction (API 34 and 36, shard 1) | Pick the IME to switch to instead of requiring one: `val other = shell("ime list -s").lines().first { it.isNotBlank() && it != component }` and use `other` in `setImeAndSettle`; or fix 1 of 3.1 |
| swipe/CtcImportedPackInstrumentedTest.kt:703-707 | same | Writes `retired-services.hprof` (a full heap dump) to the app's external files dir on every run and never deletes it | Dump only with an instrumentation argument (`-e ctcHeapDump 1`), or `dump.delete()` in the `finally` |
| ThemeSettingsActivityComposeTest.kt:124, 130 (also 78, 84, 90, 99, 118) | colorPicker_hasCancelButton / hasApplyButton | `assertIsDisplayed()` on nodes inside `ColorPickerDialog`'s `verticalScroll` column (`activities/ThemeSettingsActivity.kt:1349`). On a short screen the buttons are scrolled off: "The component is not displayed!" (API 36 shards 1 and 3). `performScrollTo` is imported and unused | `composeTestRule.onNodeWithText("Apply", substring = true).performScrollTo().assertIsDisplayed()`; same for Cancel, Quick Colors, the four sliders |
| LookSuggestionBarInstrumentedTest.kt:141-148 | longWordsShrinkAndKeepTheirEndings | Bar laid out at a fixed 1008 **px**. At density 1 a 16 sp word fits a 336 px slot, so nothing shrinks: `a long word is drawn smaller: [16.0, 16.0, 16.0]` (API 34 and 36 shard 0). On a 3x phone 16 sp is 48 px and it shrinks | `val width = dp(336); barIn(theme, width); layout(scroll, width, dp(40))` so each slot is 112 dp on every density |
| LookSuggestionBarInstrumentedTest.kt:98-106, 117, 162, 178, 202, 225; LookKeyMarksShowcaseTest.kt:252; LookHintOverlapRenderTest.kt:136-143; a11y/KeyboardAccessibilityInstrumentedTest.kt:100, 351; SuggestionBarVisibilityAndPasswordTest.kt:102, 293, 337, 368 | several | Same pattern: widths in raw px (1080, 720) with heights and text in dp/sp. Passing on CI today; the aspect ratio under test changes with density (1080 px is 1080 dp wide on the default AVD) | Derive from dp: `val width = dp(360)` |
| LayoutManagerLandscapeAddLayoutTest.kt:57-58 | predefinedListShows…InLandscape | Requires 4 of the first 6 predefined layouts on screen in landscape; the API 36 AVD shows 3 ("saw 3"), API 34 shows 4 | Assert what the fix was about, independent of height: `onScreen >= 2` and the scroll-to-last half (already there), or compute the bound from `compose.activity.resources.configuration.screenHeightDp` |
| LayoutThemeSuggestionBarInstrumentedTest.kt:160-216 | chromeTextareaDeviceSequence | Declared "diagnostic only". Hard-coded `input tap 540 500` (off-screen on a 320 px AVD), needs Chrome, 20 s of fixed sleeps, `am set-debug-app --persistent com.android.chrome` and a file in `/data/local/tmp`; `ime disable` is not restored (the sibling test does, line 348) | Move behind an instrumentation argument (`assumeTrue(args.getString("chromeDiag") == "1")`); tap the centre: `"input tap ${device.displayWidth / 2} ${device.displayHeight / 3}"` |
| WebViewLearnWindowInstrumentedTest.kt:132-134 | switchingTextareasFormsNoCrossPair | API 34 shard 0: `timed out waiting for red → fix learned in a (baseline 0) (shown=true orientation=1 text='red fix ')`; the same test passes on API 36. The wait is `== baseline + 1` within 5 s and the message does not say what the count was, so "not learned" and "learned twice" look the same | Put the value in the message: `live.waitFor("red → fix learned (baseline $b, now ${live.bigram("red","fix")})")`; widen to 15 s. See section 4 |
| ProcessTextResultInstrumentedTest.kt:366-382 | replaceText_fieldChangedWhileAway… | The bar message lives 1.5 s (`KeyEventHandler.kt:1655` → `showFeedback`) and is caught by a poll that also does a shell-identity clipboard read each turn. Failed on API 34 and 36 shard 3 with everything else correct (clip and field asserted before it) | Poll the bar alone in a tight loop on a second thread started before `press(BUTTON_EDIT_THEN_RETURN)`, or read the message from a logged/recorded source instead of the transient view |
| ShortSwipeGestureTest.kt:33-39 vs 223-224 | testGetMappingsForKey | Sets mappings `a:N` and `a:NE` in the real `ShortSwipeCustomizationManager`; cleanup removes `a:N` only. `a:NE → "@"` stays in app data for every later test of the shard (no clearPackageData on CI) | Add `manager.removeMapping("a", SwipeDirection.NE)` to `cleanup()`; better, save and restore the originals as `SubkeyAssignScreenSourcesComposeTest` does |
| SuggestionStateMachineIntegrationTest.kt:310-338 | selectExactAddPrefix_addsToUserDictionary | Adds a fresh `qwzqwz####` word to the real user dictionary on each run and never removes it | Remove it in a `finally` through the same source the handler writes to |
| TypingSimulationTest.kt:98-119, 655-669 | customWordOverridesDisabledWord, disabledWordWithoutCustomStaysDisabled, scenarioTypingWithUserWordCase | Writes custom and disabled words into the real preferences and undoes it with `apply()`. The orchestrator kills the process when the test ends, so the restore can be lost (the reason `PrivateCopyEditingKeyTest.kt:123-124` uses `commit()`). Leaks `Boston`/`Xyztest` and two disabled words | `commit()` in `cleanup()`, `addCustomWord` and `disableWord` |
| TypingSimulationTest.kt:383-404 | dictionaryToggleSearchAlsoReflectsChange | Disables a real dictionary word in the real prefs; the restore at 403 is not in a `finally` | `try { … } finally { mainSource.toggleWord(targetWord.word, true) }` |
| PastePinnedCommandTest.kt:57-59, 64-66; PostReviewFixesInstrumentedTest.kt:162, 186, 206, 231, 254; PrivateCopy*Test `clearAll()`; SwipeMLDataStoreTest.kt:36, 42; PostReviewFixes:82 `clearAll()` | setup/teardown | Delete every row of the app's real clipboard, pinned, todo and swipe-data stores (and all clipboard media). Fine on CI, destructive on a phone that is used | Note in the class KDoc, as `RealServiceLearning` does, or point the test at a scratch database |
| SwipeMLDataStoreTest.kt:27-43 and every store test | all 34 | Fixed `Thread.sleep(1000)` before and after each test and after each write: about 2-3 s per test, and 1 s is a guess for the executor on a loaded emulator | Poll: `waitUntil(5_000) { store.loadAllData().size == expected }` |
| PipelineCharacterizationTest.kt:599, 613, 630, 689, 796, 820, 849, 879, 903, 939-963; SuggestionStateMachineIntegrationTest.kt:163, 187, 193, 214, 322 | async prediction cases | Fixed sleeps (300-1200 ms) before reading the bar. Passing; a slow emulator turns them into false reds | Poll the bar for the expected entry with a deadline |
| swipe/CtcLatencyGateTest.kt:71-72, 101, 112 | all 3 | Wall-clock budgets (median 150 ms, p90 250 ms, cold 4.5 s) on a shared x86_64 emulator. Passed on API 36 shard 1 this run; this is the class most exposed to a noisy runner | Keep the budgets for phones; on an emulator (`Build.HARDWARE` contains `ranchu`/`goldfish`) log the numbers and assert only the memo-reuse identities |
| stt/VoiceInputInstrumentedTest.kt:73, 119; stt/VoiceEngineDeviceBenchmark.kt:50, 59 | theImportedPackTranscribes…, aPauseSplits…, timeEveryStreamingPass… | `src/androidTest/assets/voicepack/` is git-ignored (`.gitignore:256`), so on CI the two device tests always assume-skip; the benchmark is opt-in and always skips. The orchestrator summary prints `Tests found: N, Tests run: N, Failures: F` with no skipped count, so the skips are invisible | Log `Log.e(TAG, "SKIPPED: …")` before each `assumeTrue` (as `UserRotation` does) and grep it in `emulator-ci.sh`; or fetch the tiny pack in the workflow |
| a11y/KeyboardAccessibilityInstrumentedTest.kt:250-253 | touchExplorationOnConsumesHover… | `assumeTrue(manager.isTouchExplorationEnabled)`: skips where the image rejects UiAutomation touch exploration; no evidence in the log either way (same invisible-skip problem) | Same `Log.e("SKIPPED …")` line |
| SettingsSearchTest.kt:76-85; SettingsSearchResultHidesKeyboardTest.kt:84-85 | all | Look for the literal `"Search settings..."`; `SettingsActivityComposeTest.kt:46-49` says the hint is now a resource with `…`. Each test waits out the 3-5 s first lookup and falls back to `textContains("Search")` | `By.text(context.getString(R.string.settings_search_hint))` |
| TestConfigHelper.kt:23-34 → SettingsActivityComposeTest, others | n/a | Several classes replace the global `Config` with one built on a private prefs file (`TerminalUtilsInstrumentedTest:46, 67`, `SanitizationReloadInstrumentedTest:61, 94`, the Look tests, a11y, ThemeKeyboardPreview). Only `SanitizationReload` puts it back. Safe only because the orchestrator gives each test a process; `ui-testing.yml`'s `gate` mode runs classes in ONE process (`emulator-ci.sh:83`), and `KeyboardAccessibilityInstrumentedTest` is in that list | Restore in `@After` (`Config.initGlobalConfig(DirectBootAwarePreferences.get_shared_preferences(context), …)`) in the a11y class |

---

## 1. Appearance-only tests

| File:line | Test | Why it cannot fail on a regression | What would make it real |
|---|---|---|---|
| SettingsToggleTest.kt:38, 90, 126, 200, 230 | testAutoSpaceAfterSuggestion_ConfigToggle, testKeyRepeatBackspaceOnly_ConfigToggle, testClipboardRespectSensitiveFlag_ConfigToggle, testAutocapitalization_ConfigToggle, testCapitalizeIWords_ConfigToggle | The class never initialises `Config`. `Config.globalConfig()` throws `NullPointerException` when uninitialised (`Config.kt:2258-2263`), the test catches exactly that and passes with zero assertions. Under the orchestrator this is every run. If it did run, it writes a field and reads the same field back | Delete, or test the behaviour: `assertTrue(TestConfigHelper.ensureConfigInitialized(context))`, write the PREF (`prefs.edit().putBoolean("auto_space_after_suggestion", false).commit(); config.refresh(res, null)`) and `assertFalse(config.auto_space_after_suggestion)`, no `catch` |
| SettingsToggleTest.kt:63 | testAutoSpaceAfterSuggestion_PrefsKey | Writes a boolean to a prefs file named `music_typewriter_prefs` and reads it back: tests SharedPreferences, not the app | Delete (covered by the row above once fixed) |
| TerminalUtilsInstrumentedTest.kt:263, 279 | backspaceUndoSwipe_configToggle, backspaceUndoSwipe_prefsKey | Field write/read-back; and a private prefs file write/read-back | As above: pref → `refresh` → field |
| SettingsViewModelRotationTest.kt:40 | searchQuery_defaultsToEmpty_onFirstCreate | The class KDoc (lines 9-26) describes three transient values mutated, `recreate()`, and assertions after. The file has one test that reads a default and never recreates; `extractSettingsViewModel` is unused. Rotation survival is not tested at all | `scenario.onActivity { it.settingsSearchQuery = "beam" }; scenario.recreate(); scenario.onActivity { assertEquals("beam", it.settingsSearchQuery) }` |
| SettingsActivityComposeTest.kt:150, 157 | searchField_acceptsQuery, searchField_clearButton_reachable | Type into the field, `waitForIdle()`, end. No assertion (the second has only a comment about a clear button) | `onNodeWithText("beam").assertExists()` and a result row; `onNodeWithContentDescription("Clear search").performClick()` then `onNodeWithText(searchHint).assertExists()` |
| ThemeSettingsActivityComposeTest.kt:109 | colorPicker_hexInputAcceptsRRGGBB_93 | `performTextReplacement("#FF0000")` and nothing else; passes if hex parsing is removed | `field.assertTextContains("#FF0000")`, then Apply and assert the edited row's colour |
| ThemeSettingsActivityComposeTest.kt:134 | colorPicker_cancelButtonDismisses | Clicks Cancel; the "should no longer exist" check is a comment | `composeTestRule.onNodeWithContentDescription("Hex color input").assertDoesNotExist()` |
| PostReviewFixesInstrumentedTest.kt:71, 79, 86 | …DeleteMedia…, …ClearAll…, …CleanupOrphans…OnUnlockedDevice | Call and return; no assertion. `clearAll()` also wipes real media | Create a file under `clipboard_media/`, call, assert it is gone (`deleteMedia`, `clearAll`) or kept when listed and removed when not (`cleanupOrphans`) |
| PostReviewFixesInstrumentedTest.kt:93 | …StorageStats… | `fileCount >= 0 && totalSize >= 0` is always true | Write a 10 KB file, assert count +1 and size +10240 |
| PostReviewFixesInstrumentedTest.kt:46, 106, 130, 144 | testDeviceIsUnlockedDuringTest, testContentObserverRegistrationDoesNotThrow, testSettingsSecureUriResolution, testEnabledInputMethodsViaIMM | Exercise the platform only (`UserManager`, `ContentResolver`, `Settings.Secure.getUriFor`, `InputMethodManager`); no app code is called. The observer's latch is never awaited | Delete, or drive the app's own observer (LauncherActivity) and assert its state after `ime enable/disable` |
| PostReviewFixesInstrumentedTest.kt:250 | testApplySizeLimitBytesWithActualMediaFileOnDisk | Says it verifies the file on disk is counted; asserts only that a 105 KB entry is not removed under a 1 MB limit, true whether or not `filesDir` is read | Write 1.2 MB and `assertEquals(1, removed)`; keep the under-limit case as the control |
| PostReviewFixesInstrumentedTest.kt:183 | testClipboardEntryTimestampStableAcrossReads | Two reads of one row return the same column | Fold into `testTimestampSurvivesContentEdit` (which is real) |
| PastePinnedCommandTest.kt:245 | pastePinnedDoesNotCrashForAllIndices | Catches every exception into `threw` and asserts only that; with no pins any command name, including an unknown one, returns without throwing | Pin 5 entries and assert `paste_pinned_$i` inserts entry `i` for all five (one loop replaces this and line 303) |
| PastePinnedCommandTest.kt:194, 341 | pastePinnedReturnsFlaseWhenNoPinnedEntries, pastePinnedNullInputConnectionReturnsFalse | `false` is also what an unregistered command returns, so both pass if `paste_pinned_*` is deleted (the positive cases at 275 and 303 are what protect the feature) | Add a control in the same test: pin one entry, assert `true`, unpin, assert `false` |
| PipelineCharacterizationTest.kt:978; RenderingTruthInstrumentedTest.kt:123 | oracle_bar_dedupIdenticalRepost, suggestionBar_dedupesIdenticalUpdates | Claim to pin the dedup guard ("skips the re-render"); assert that the same list in gives the same list out, which holds with the guard removed | Assert no rebuild: capture `(0 until bar.childCount).map(bar::getChildAt)` and a text-change counter (`TextWatcher`, or `System.identityHashCode` of each child's `text`) before and after the identical repost |
| SuggestionStateMachineIntegrationTest.kt:345 | manualSelection_doesNotMutateWord | Selects `hello`, a dictionary word autocorrect would never change, and checks the context case-insensitively. Passes if `isManualSelection` is ignored | Use a word autocorrect does change, with final autocorrect on: `config.swipe_final_autocorrect_enabled = true`; select `"teh"` with `isManualSelection = true` and assert the IC text is `teh `; then without it and assert `the ` |
| TypingSimulationTest.kt:424 | iContractionId | `result == "I'd" \|\| result == "id"`: accepts both outcomes | Decide and pin one |
| TypingSimulationTest.kt:383 | dictionaryToggleSearchAlsoReflectsChange | `if (found != null) assertFalse(found.enabled)`: silent when the search does not return the word | `assertNotNull(found)` first |
| TypingSimulationTest.kt:310 | customWordOverridesDisabledWord | Computes `result` (predictions) and never looks at it; only `isInDictionary` | `assertTrue(result.words.any { it.equals("Xyztest", true) })` |
| WordPredictorTest.kt:419 | testSpecialCharacters | `predictions.forEach { assert… }` over a list that the comment says is empty | `assertTrue(predictions.isEmpty())`, or seed `don't` and assert it |
| WordPredictorTest.kt:126, 136, 113, 375, 381 | testGetCurrentLanguage, testIsLanguageSupportedDoesNotCrash, testSetContext, testIsLoading, testIsReady | "Same value on two reads", "ready after injection": hold for any implementation | `assertEquals("en", …)`; for `isLanguageSupported`, load the bigram data and assert `true` for `en` |
| WordPredictorTest.kt:244-277 | autocorrect group | The class forces the autocorrect gate on (setup comment: without it "every assertion passes vacuously") but all four cases expect NO change (`teh` kept, empty, `the`, "input or a dictionary word"). None would fail if `autoCorrect` returned its input unconditionally | Add one positive case on the injected dictionary: `assertEquals("hello", predictor.autoCorrect("helo"))` (or whichever the adjacency constants give; pin it) |
| WordPredictorTest.kt:78-93 | (fixture) | Reflection failure falls back to loading the full dictionary silently; only `testPredictorInitialization` and `testDictionarySizePositive` would notice | Let the reflection throw (`assertNull` on the caught exception) |
| UserAdaptationManagerTest.kt:29-33, 233-237 | dataPersistsAcrossInstances (and setup) | The singleton reset by reflection is wrapped in `catch (_: Exception) {}`. If the field `instance` (`UserAdaptationManager.kt:311`) is renamed the reset silently does nothing, `m2 === m1`, and the persistence test passes on the in-memory state | Remove the `try/catch`; add `assertNotSame(m1, m2)` |
| SwipeMLDataStoreTest.kt:98, 156, 351, 425, 455, 469 | testCountSearchResultsEmptyQueryOnEmptyDB, testStoreInvalidDataIgnored, testSwipeMLDataIsInvalidWithNoPoints, testSwipeMLDataCalculateStatisticsInsufficient, testSwipeMLDataAddRegisteredKeyDeduplicates, testSwipeMLDataTargetWordNormalized | `catch (e: OutOfMemoryError) { /* Skip */ }` around the assertions: an OOM is a pass. Written for the single-process 200 MB run; each test has its own process now | Delete the `try/catch` |
| SwipeMLDataStoreTest.kt:215 | testLoadRecentDataReturnsMostRecent | Asserts only `size == 2` | `assertEquals(listOf("word3", "word2"), recent.map { it.targetWord })` |
| SwipeMLDataStoreTest.kt:310, 322 | testStatisticsAfterStoring, testStatisticsToString | The first stores 2 calibration + 1 user rows and checks only total and unique; the second checks that `toString()` contains "Total:" | `assertEquals(2, stats.calibrationCount); assertEquals(1, stats.userSelectionCount)`; drop the second |
| SettingsSearchTest.kt:121, 145, 232 | searchAndTapResult_keyRepeat_doesNotCrash, …_gatedSetting_doesNotCrash, search_autoIndexed…DoesNotCrash | After the tap, assert `device.currentPackageName.startsWith("tribixbite.cleverkeys")`. The app under test is also the process running the test (a crash ends the run regardless) and the IME, so this cannot be false. The landing is not checked | As line 113-117 does for the first case: `assertNotNull(device.wait(Until.findObject(By.textContains("Key Repeat")), UI_TIMEOUT))` on the landing row's description |
| LookKeyMarksShowcaseTest.kt:203 | samsungStyleFunctionKeyText | Renders four PNGs and saves them; no assertion on the function-key text | As the SwiftKey case: record drawn text with the `BoundsCanvas` of `LookHintOverlapRenderTest` and assert the function keys' labels and their size against `theme` |
| LookSuggestionBarInstrumentedTest.kt:217 | rendersTheShowcase | Eight PNGs written, never compared; asserts three slots and a non-null layout (already covered by the cases above it) | Leave as an artifact generator behind an argument, out of the pass count |
| ThemeCreatorBarArrangementComposeTest.kt:53 (75-81) | theCreatorEditsTheBarArrangement | Clicks "Dim side words" and "Hide", takes two screenshots that are never compared, and never checks that anything was edited or saved. The label assertions before it are real | After the clicks: Save, then `assertEquals(BarEmphasis.…, manager.customThemes.value.single { it.id == theme.id }.extension.bar.emphasis)` |
| swipe/CtcImportedPackInstrumentedTest.kt:733-746 | keyboardLifecycleAndLongSwipeRetainedHeap (second half) | The 15 s held swipe that gives the test half its name ends in `measure("held15Seconds")` / `measure("releasedSwipe")`: logged, not asserted | `assertTrue(measure("releasedSwipe") - baseline < 16L * 1024 * 1024)` |
| ShortSwipeGestureTest.kt:131, 141, 317, 328, 339 | testAllDirectionsExist, testDirectionAngles, testShortGesturesEnabledSetting, …MinDistance…, …MaxDistance… | Enum has its eight names; angle in 0..360; snapshot equals live with nothing changed between | For the snapshot cases: `config.edit { short_gestures_enabled = !before }` then compare (the pattern `PointersGestureRoutingTest:416-419` uses) |
| UrlSanitizationSettingsComposeTest.kt:73 | threeSwitches_allDefaultOff | Name says three switches default off; only "Use custom rules" is checked, indirectly | `onNode(hasText("Sanitize tracking parameters") …).assertIsOff()` for each |

Not flagged, deliberately: `SettingsToggleTest` and `TerminalUtils` `Defaults.*` pins, `PastePinned.maxActionLengthIs4096`, `TermuxDeletion.termuxPackageConstantIsTheRealPackageName` (constants pinned on purpose), `SubkeyTest` and the `ShortSwipeMapping` data tests (real, though they need no device).

## 2. Stale against 2.0

| File:line | Test | Finding | Proposed fix |
|---|---|---|---|
| SettingsViewModelRotationTest.kt:9-26 | (class KDoc) | Describes `SettingsActivity.beamWidth` and a recreate flow; the beam sliders are gone (`SettingsSearchTest.kt:146-148` says so) and the test body does none of it | Rewrite with the row in section 1 |
| LookSuggestionBarInstrumentedTest.kt:56; LookHintOverlapRenderTest.kt:83; LookKeyMarksShowcaseTest.kt:65; a11y/KeyboardAccessibilityInstrumentedTest.kt:81; theme/ThemeKeyboardPreviewViewTest.kt:62; TestConfigHelper.kt:68 | fixtures | Write pref `haptic_enabled`. `Config` reads the master switch from `vibration_enabled` (`Config.kt:1574`); nothing reads `haptic_enabled`. The fixtures that mean "haptics off" run with the default | `putBoolean("vibration_enabled", false)` |
| LookSuggestionBarInstrumentedTest.kt:57-58; LookHintOverlapRenderTest.kt:84-85; LookKeyMarksShowcaseTest.kt:66-67; a11y/…:85-88; TestConfigHelper.kt:92-95 | fixtures | Write `margin_left/right/top/bottom`; no reader in `src/main` (the live keys are `margin_*_portrait/_landscape` with `margin_prefs_version`, as `ThemeKeyboardPreviewViewTest.kt:59-61` uses). The "deterministic zero margins" are whatever the defaults give | `putInt("margin_prefs_version", 1).putInt("margin_left_portrait", 0)…` |
| TestConfigHelper.kt:91, 98, 99, 102, 75 | every class using it | `keyboard_height_percent`, `primary_language`, `auto_detect_language` are in `SettingsValidation.DEPRECATED_KEYS` ("never read", `backup/SettingsValidation.kt:107-116`). `theme` is written as Int 0 (read as a String, `Config.kt:1646`), `swipe_min_distance` as Int (read as Float, `Config.kt:1799`). The helper's "known defaults" pin less than it says; the primary language in particular follows the device | Write the keys Config reads, with their types; assert `Config.globalConfig().primary_language == "en"` once in the helper |
| SwipeMLDataStoreTest.kt:50, 374 | all store tests | Default fixture engine is `SwipeMLData.ENGINE_NEURAL`, kept in main only for reading legacy rows (`ml/SwipeMLData.kt:29-31`). Nothing writes it any more | Default to `ENGINE_CTC`; keep one legacy-row case with `ENGINE_NEURAL` |
| PastePinnedCommandTest.kt:56, 304 | setup, pastePinnedInsertCorrectEntryByIndex | Comments say "v3 uses independent pinned/todo tables" and "timestamp ASC"; schema is v5 with a REAL `position` column. The assertions still pass on the phones, so the order holds; the comments mislead | Update the comments; pin the order through `position` |
| PostReviewFixesInstrumentedTest.kt:296 | testClipboardEntryIsMediaProperty | "v4 schema support" | Comment only |
| SwipeMLDataStoreTest.kt:103, 168, 356, 431, 464, 474; TypingSimulationTest.kt:52-53, 88; WordPredictorTest.kt:50-51 | comments and guards | "200MB heap emulator" / shared-process OOM reasoning predates the orchestrator | Remove with the `catch` blocks (section 1) |
| PipelineCharacterizationTest.kt:429 | oracle_swipe_replacingPreviousSwipe_deletesOldWordAndSpace | Name says the second swipe replaces the first; the body asserts it appends (`"hello world "`), and the comment explains why | Rename to `…consecutiveSwipesAppend` |

Checked and found current: no bare `EditorInfo()` reaches a text path in this part
(`PipelineCharacterization:339-357`, `SmartAutoSpace:151`, `SuggestionStateMachine:54-57`,
`TermuxDeletion:99-106`, `TerminalUtils:27-30` all set `inputType`; `PastePinned:292, 332` pass the
`EditorInfo` through `EditText.onCreateInputConnection`, which fills it; `TerminalUtils:34` uses the
bare one on purpose to pin REMOTE). No test references the neural engine as live. Private-copy tests
match schema v5 (`isPrivate`, `sourcePackage`).

## 4. App bugs

None confirmed by reading the code these tests exercise. Two observations that need a device:

| Evidence | Observation | Next step |
|---|---|---|
| CI log, API 34 shard 0, `WebViewLearnWindowInstrumentedTest.kt:132` | In a WebView textarea, `red fix ` typed through the real service did not bring `red → fix` to `baseline + 1` within 5 s; API 36 passed the same test. Either the pair was not learned in that field, or it was counted twice. The second would be a learning bug | Rerun on an API 34 phone with the count in the message (3.3). Not verified in code |
| CI log, API 34 and 36 shard 3, `ProcessTextResultInstrumentedTest.kt:382` | The result went to the clipboard and the field was untouched, as designed, but the bar message `process_text_result_copied` was never observed. If the bar is not on screen when the result returns (input view not yet shown again), a user gets a silent clipboard write | Log `isInputViewShown` and the bar's attach state at the moment `KeyEventHandler.kt:1655` runs |

Outside this part, found while tracing a leftover-data failure: `BackupRestoreManagerTest.kt:199, 214`
writes `custom_words_en = ["testword1","testword2"]` (an array; the store is a map,
`DictionaryDataSource.kt:871-881`) and removes it with `apply()`. When the removal is lost, the next
tests fail with "The stored custom words (custom_words_en) are unreadable" (`DictionaryDataSourceTest`,
`DictionaryManagerTest`, API 34 and 36 shard 0).

---

Tests reviewed: **655** `@Test` in 65 test classes (9 of the 74 files are helpers with no tests:
`PrivateCopyClipboardTestHelper`, `RealServiceLearning`, `RequestedOrientationRestore`,
`ShowImeWithHardKeyboardRule`, `TestConfigHelper`, `TestDictionaryHelper`, `UserRotation`,
`stt/VoiceTestAudio`, `swipe/ctc/CtcBenchFixture`). `stt/VoiceEngineDeviceBenchmark` has one opt-in test.
