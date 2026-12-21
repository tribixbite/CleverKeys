# Test coverage gaps, 2026-12-09

Branch `develop` at `b807dcb11`. Read-only audit: no source or test was edited, no Gradle task was
run, no phone was touched. Nothing here is fixed; each row is a candidate test to write.

## Method and limits

1. **Production-to-test map.** A script listed every class, object and top-level function declared
   in the 532 files under `src/main/kotlin` and looked for each name as a code token (comments and
   string literals stripped) in the 933 files under `src/test`, `src/androidTest` and
   `src/androidTestModels`. 60 files (12,636 of 168,325 lines) have no code-level reference. Most
   of those are Compose settings sections that `SettingsActivity` tests reach indirectly, so the
   list was read against `docs/eval/2026-12-04-coverage-three-tier.md` (JaCoCo, pure + mock +
   instrumented, 73.4 % lines) before anything was reported from it. That report's instrumented
   figures are understated for 482 classes (todo A13) and predate the 2026-12-06 coverage pass.
2. **Spec invariants.** The specs in `docs/specs/` and the matching skills were read in four
   slices (swipe/dictionary/autocorrect, clipboard/settings/backup, keyboard core/gestures,
   voice/GIF/scenes/theme/langpack) by four sub-audits. Their high and medium rows were re-run
   here before being copied in; rows marked *(sub-audit, not re-run)* were not.
3. **CI evidence.** Skip lists come from the logs of CI run 48231019566 (pure 4,569 tests, 18
   skipped; mock shards 993 + 1,252 + 1,074, 3 skipped) and instrumented run 48230749547 (API 34,
   1,748 tests in 4 shards), both on this commit.
4. **Limits.** A gap means "no test was found by the search in the last column". A search can miss
   a test that reaches the behaviour through a differently named seam; each row says what was
   searched so it can be rechecked. Not examined per invariant: `layout-system.md`,
   `short-swipe-customization.md`, `subkey-customization-current.md`, the
   `settings-preferences.md` and `clipboard-panel-architecture.md` skills, and
   `.claude/skills/scene-backdrops-and-power/SKILL.md`. Test bodies were opened for the rows below, not
   for all 9,131 test methods.

Searches are `rg -n '<pattern>' src/test src/androidTest src/androidTestModels` unless a row says
otherwise. `P/` is `src/main/kotlin/tribixbite/cleverkeys/`.

The pattern behind most rows: the pure policy or state machine is tested well, and the line in
`CleverKeysService`, `Keyboard2View`, `KeyboardReceiver` or an adapter that calls it is pinned by
a source-text scan or by nothing. 208 of the 775 files in `src/test` read production source as
text (1,726 test methods in those files).


## Status after the follow-up (2026-12-09, develop `630e5d243`)

Closed by four agents in their own worktrees, merged to `develop`; JVM tests run here, instrumented
classes compile-checked here and run by `instrumented-full.yml` on the push. Every new test was
shown to fail against a deliberate break of the line it guards (evidence in each merge's agent
report, summarised in the commit bodies).

| Rows | Outcome | Tests (tier) |
|---|---|---|
| 1, 20 | done | `clipboard.PrivateCopyOsClipboardTest`, `clipboard.ClipboardMediaCaptureGateTest` (mock); `PrivateCopyEditingKeyTest` now reads the OS clip (instrumented) |
| 3, 22 | done; no downgrade fix (a newer DB is refused and kept; an `onDowngrade` no-op would break the next upgrade). GIF `onUpgrade` dropping every pack is pinned, not changed | `ClipboardDatabaseMigrationChainTest`, `gif.GifDatabaseSchemaChangeInstrumentedTest` (instrumented, ran green on CI `d5ba71e04`) |
| 16 | done | `backup.AutoBackupAllowlistTest` (pure); the misnamed theme stores it found are fixed in `92b389cba` |
| 21 | done | `BackupFullRoundTripInstrumentedTest`; wrong password in `BackupRestoreArchiveLimitsTest` (mock) |
| 2, 8, 9, 10, 18, 27, 31, 35 (service items) | done | `ServiceFieldStartTest`, `ServiceFieldLeaveTest`, `ServiceTileAndMinimizeTest`, `VoiceInputBridgeTest`, `TimestampKeyTest` (mock, a real `CleverKeysService` via `testsupport.FrameworkStubBodies` + `ImeServiceHarness`) |
| 28 | done (2026-12-10: the per-app locale variant replaced by a SYSTEM locale change, `LocalePicker.updateLocales` with CHANGE_CONFIGURATION + WRITE_SETTINGS adopted from the shell, restored and read back in `@After`; the per-app one skipped on every CI API 34 run, an app-locale override never reaching the IME. Green on CI API 34 at `e241f0c22`; fail-first on throwaway CI run 48611112700 with `actionLabel` set only while null in `CleverKeysService.refresh_action_label`: "timed out waiting for German action label \"Suchen\" (… locale=de_DE … actionLabel=Search)", so the system locale does reach the service) | `LocaleAndFontScaleChangeInstrumentedTest` (`aFontSizeChange…`, `aSystemLocaleChangeRereadsTheActionLabelOfTheShownKeyboard`) |
| 6, 13 | done | `swipe.CtcEngineAdapterFailureTest`, `InputCoordinatorCtcFallthroughTest` (mock) |
| 12 | done + **bug fixed**: an `OutOfMemoryError` in the async load fired no callback (the keyboard stayed "loading") | `AsyncDictionaryLoadFailureTest` (mock) |
| 14, 15, 26, 29, 32 | done (15: no prior test pinned κ; `AutoCorrectEndToEndTest` stayed green with the check deleted) | `SwipeNextWordAppendTest`, `autocorrect.MaxCorrectionCostTest`, `MainDictionarySourceMemoryRetryTest`, `LanguagePreferenceKeysMigrationTest` (mock); `BinaryDictionaryHeaderTest` (pure) |
| 23 | done + **bug fixed**: a failed switch to another secondary language kept serving the old one | `SecondaryLanguagePredictionTest` (mock); the test-local multiplication in `SecondaryPredictionWeightTest` removed |
| 4 | done | `gif.GifInsertCommitContentTest` (mock), `GifMediaCommitInstrumentedTest` |
| 5 | done + **bug fixed**: a failed replacement deleted the installed pack first (now swapped in one transaction) | `gif.GifPackManagerImportTest` (mock), `GifPackManagerImportInstrumentedTest` |
| 7 | done (2026-12-10: the `onWindowVisibilityChanged → stopMotion` call too; red with the call removed) | `theme.BackdropMotionLoopTest` (pure), `theme.SystemMotionAllowanceTest`, `theme.KeyboardWindowHiddenStopsBackdropTest` (mock) |
| 25 | done | `PointersSliderTest` (mock); the 0 ms first step it found is fixed in `890c50000` |
| 30 | done | `SwipeEngineSettingsActivitiesLaunchTest` (instrumented) |
| 33 | done + **bug fixed**: Cyberpunk and Hot Pink special-key labels were invisible (1.00:1, 1.12:1); five themes stay under 3:1 on special keys | `theme.PredefinedThemesDataTest` (mock) |
| 34 | done (2026-12-10: paging and category switch on a real RecyclerView; green on CI API 34 at `e241f0c22`; fail-first on throwaway CI run 48611112700 with `currentPage = 0` deleted from `GifGridManager.setCategory`: "expected:<[910000103, 910000104]> but was:<[]>") | `gif.GifAssetManagerRemovalTest` (mock), `gif.GifGridPagingInstrumentedTest` (instrumented) |
| 17 | done: `ci.yml` fetches the pinned tiny voice pack; CI skips 4 of 13 instead of 10 | (CI change) |
| 11, 24 | open: release-build smoke test; primary-pack removal is a design question | |

Lint caught one regression from the round (`ValueAnimator.areAnimatorsEnabled` behind a test seam lint
could not see; fixed with `@ChecksSdkIntAtLeast`), and CI's real SQLite caught a pre-existing bug the
mock tier could not: attaching a pack whose `pack.db` is not a database made Android's default
corruption handler delete `gifs_v5.db`, losing every installed pack (now refused by header, and a
`DatabaseErrorHandler` keeps the database while a pack is attached). CI and the instrumented suite
green on `a2ab34f41` (API 34, 1,773 tests).

Production issues from `docs/eval/2026-12-09-graphene-pixel-latency-power-ram.md` fixed in the same
round and checked on the Pixel with a verbose release build of `630e5d243`: a voice-pack zip opened
through `VIEW` went to the voice importer and installed; the GIF panel opened with no
`ThemeUtils`/AppCompat error; 65 letter taps of real words gave 65 predictions (63 echo skips; was
1.27 per tap), and a tap into the middle of a word still re-predicted.

New findings on the way (all fixed 2026-12-10 on `agent/fix-findings`, each with a fail-first test):
- `backup_rules.xml` named `custom_theme_prefs.xml` and `material_theme_prefs.xml`; the theme stores
  are `custom_keyboard_themes` and `keyboard_theme` in device-protected storage, so Auto Backup
  carried only `emoji_last_use.xml`. **Fixed** `92b389cba`: both rule files include the two stores
  under `domain="device_sharedpref"`; `AutoBackupAllowlistTest` checks every name against the store
  the code opens and its storage.
- Dismissing Android's microphone prompt with Back after a voice-pack import made Settings report
  "Microphone access is blocked" (`MicPermissionGate.afterRequest` read granted=false + no
  rationale as a permanent block; Android records no denial). **Fixed** `849b4903f`: the rationale
  is read before and after the request; a block is a rationale that disappeared, or none either
  side with a block already remembered (`MicPermissionAnswerTest`).
- A tap into the middle of "brown" predicted with context `[a, book]` (the last words typed), not
  the words before the caret. **Fixed** `ab7fa34a7`: a non-echo cursor sync replaces the context
  with the editor's words before the caret word; terminal/REMOTE fields keep the keystroke context
  (`CursorSyncManualMoveTest`).
- The space-bar slider's first counted move measured 0 ms, so its second step ran near the speed
  cap. **Fixed** `890c50000`: timed from the slide start (`PointersSliderTest`).
- `BinaryDictionaryLoader.loadDictionary(context, filename)` had no callers. **Deleted**
  `960b28d6a`.

## Ranked gaps

| # | Sev | Area | Production | What is untested | Why it matters | Tier | Confirming search |
|---:|---|---|---|---|---|---|---|
| 1 | high | Clipboard privacy: private copy never writes the OS clipboard | `P/clipboard/ClipboardHistoryService.kt:449` (`rewriteOsClipboard = false`), `:520` | No private copy is tested with a URL the sanitizer changes while `clipboard_sanitize_system_clipboard` is on (the default). That is the only case where the OS-write branch can fire. The two "OS clipboard untouched" tests copy plain text; `PrivateCopyEditingKeyTest#privateCopy_runsTheSameUrlSanitizerAsNormalHistory` copies a tracked URL and asserts the stored row only. The KDoc at `:442` cites a `verify(exactly = 0) { setPrimaryClip(any()) }` in `PrivateCopyServiceTest` that is not in that file. | Passing `true` at `:449` would put a private copy on the system clipboard with every test green. Stated as the security invariant of #156. | instrumented | `rewriteOsClipboard\|systemClipboardRewrite` → `PrivateCopyServiceTest` (pure gate function), `SanitizationReloadInstrumentedTest:89`; `setPrimaryClip` in `PrivateCopy*` → comments and the test helper only |
| 2 | high | Voice: microphone closes when the keyboard hides | `P/CleverKeysService.kt:1776` (`onWindowHidden`), `:2046` (`onFinishInputView`), `:667` (`onDestroy` release) | No test fails if any of the three `_voiceInput?.cancel()` / `release()` calls is removed. The only test naming `_voiceInput` is a source scan of `onStartInputView`. | A regression leaves the microphone recording with the keyboard hidden (spec FR-8). | mock (Objenesis service, as `InlineAutofillResponseTest`) or instrumented | `_voiceInput` → `VoiceSessionMachineTest.kt:69-70` only |
| 3 | high | Clipboard DB migrations v1→v2, v2→v3, v3→v4 | `P/clipboard/ClipboardDatabase.kt:169-193`, `:208` (`migrateV2toV3`, create-copy-drop-rename), `:284` | Only v4→v5 runs against a real old-schema file (`ClipboardDatabaseV5MigrationTest`). No test builds a v1, v2 or v3 database with pinned/todo rows and checks rows, copies, positions and indexes after upgrade; no chained v1→v5 run. | A user upgrading from an older release takes this path once, with their clipboard history, pins and todos. | instrumented | `migrateV2toV3\|oldVersion\|onUpgrade` → `ClipboardDatabaseV5MigrationTest.kt` only |
| 4 | high | GIF insertion through `commitContent` | `P/KeyboardReceiver.kt:815-822`, `:841-865` | The media path (FileProvider URI, `InputConnectionCompat.commitContent`, URL text when the editor refuses) is never executed. `KeyboardReceiverPaneHostTest.kt:302-306` notes `SDK_INT` is 0 under the stubs, so only the below-API-25 outcomes run; no instrumented test names `commitContent`. The decision matrix (`GifInsertPolicyTest`, 12 tests) is covered. | The path every supported phone takes when a GIF is tapped. | instrumented (test editor declaring `image/webp`) | `commitContent\|InputContentInfo` → comments, `GifInsertPolicyTest` doc, one string list |
| 5 | high | GIF pack import through the file picker | `P/gif/GifPackManager.kt:46-180` | `importPackFromUri` is never called by a test: valid pack end to end, duplicate → `AlreadyInstalled`, the step-8b rollback, a corrupt `pack.db`. With `replaceExisting`, lines 103-107 remove the installed pack before `database.importPack` runs, so a failing replacement appears to lose the old pack (by reading, not run). Extraction limits and zip-slip are covered (`GifPackExtractTest`). | The only way GIFs enter the app (no INTERNET permission). | instrumented | `importPackFromUri` → one doc comment (`GifPackThumbnailValidationTest.kt:10`) |
| 6 | high | CTC model-load failure and fallback to geometric | `P/swipe/CtcEngineAdapter.kt:234`, `:337-415`; `P/InputCoordinator.kt:876`, `:907-921` | Bounded load retry (3 attempts), the per-asset latch, "a failing script model must not disable English", latch reset on pack re-import: pinned by `contains(...)` on source text only. In `InputCoordinatorEngineInputTest` only `supportsLayout == false` falls through to geometric; a dead model, an unserved language and a missing lexicon are stubbed `false`/`true` and never driven. | A missing or corrupt encoder should degrade swipe to geometric; a regression gives no swipe output at all. | mock | `isModelPermanentlyUnavailable\|deadModelAssets\|MAX_MODEL_LOAD_ATTEMPTS` → `CoreImeHygieneDriftTest.kt:664-670, 913-924` (text) and a stub at `InputCoordinatorEngineInputTest.kt:94` |
| 7 | high | Animated scenes stop drawing when hidden or disallowed | `P/theme/BackdropDrawable.kt:242-318` (`stopMotion` `:267`, `onTick` `:284`), `:1342` (`systemAllowsMotion`); `P/Keyboard2View.kt:629-654`, `:2045` | No test constructs a `BackdropDrawable` or drives its tick loop. Nothing fails if `onWindowVisibilityChanged` stops calling `stopMotion()`, if `onTick` ignores a denied gate, if the glue reading battery saver / animator scale / thermal state is inverted, or if `look_backdrop_motion` off still schedules frames. The pure rules are covered (`AuroraMotionTest`, `SceneOverlayPlanTest`). JaCoCo: `BackdropDrawable` 2.6 % of 759 lines. | The spec's power rules (§2, §2.1) exist to stop battery drain; a regression is invisible in use. | mock (fake scheduler callback) plus a device `gfxinfo` check | `stopMotion\|motionGate\|systemAllowsMotion\|BackdropDrawable\(` → 0 hits; `syncBackdropMotion\|look_backdrop_motion` → fixtures and backup-plan tests only *(second search: sub-audit, not re-run)* |
| 8 | high | Number / phone / date fields select the numeric layout | `P/LayoutManager.kt` (special layout), `P/CleverKeysService.kt:966` and its call in `onStartInputView` | Field `inputType` → PIN or numeric layout, and a text field clearing it. The layout XML is tested (`PinLayoutKeysTest`, `NumpadKeySizeTest`); the selection is not. | Every number and phone field depends on it. | mock | `refresh_special_layout\|setSpecialLayout\|clearSpecialLayout` → one stub (`LayoutSwitchAutocapTest.kt:50`) |
| 9 | high | Voice text reaching the editor by field kind | `P/VoiceInputBridge.kt:43-101` | Only `textBefore` is tested (2 tests). Untested: `fieldKind()` precedence (inline > password > terminal/remote = blind > text), the blind-field backstop that drops composing operations, `applyInline`, the password notice. The planner (`VoiceTextPolicyTest`) is covered. | Blind/REMOTE fields must never have unseen text rewritten; password fields must receive nothing. | mock | `rg -l VoiceInputBridge` → `VoiceInputBridgeTextBeforeTest.kt` only |
| 10 | medium | Password-field wiring | `P/CleverKeysService.kt:1122-1133` | `isPasswordField(info)` reaching both the bar and the suggestion handler for each field. Each side is tested alone with `setPasswordMode(true)` called by the test. | Dropping the handler line would let password fields predict and learn. `LearningFunnelBookkeepingTest#swipingIntoAPasswordFieldNeverLearns` covers the learn gate from the handler's side, which limits the exposure. | mock or instrumented | `isPasswordField\|setPasswordMode` in `src/test` → 0; in `src/androidTest` → `SuggestionBarVisibilityAndPasswordTest` calling the bar directly |
| 11 | medium | Release (R8-minified) build has no behavioural test | `build.gradle:494-497` (`minifyEnabled true`, `shrinkResources true`) | Every instrumented run (CI, release gate, emulator.wtf, phones) installs the debug APK. The release variant gets lint and static checks (`ReleasePackagingDriftTest`, e.g. `#onnxKeepRulesExistAndAreConsumedByTheReleaseBuild`) and the manual M1 soak in the pre-tag checklist. | Reflection, JNI (ONNX Runtime), resource shrinking and keep-rule mistakes show only in the build users install. | instrumented smoke against `assembleRelease` with a test-only signing key, or a scripted device smoke | `rg -n 'connected\|androidTest\|am instrument' .github/workflows/release.yml` → debug APK paths only (`:212-213`); `rg -i 'smoke\|minif'` in workflows and the checklist → web-demo smoke and the manual M1 line |
| 12 | medium | Primary dictionary load failure | `P/WordPredictor.kt:2583-2592`; `P/AsyncDictionaryLoader.kt:300-304` | `onLoadFailed` re-runs the synchronous `loadDictionary` (its only production caller). No test drives a failed async load through this chain; a header-valid pack with a damaged body reaches it. A thrown `Error` (out of memory) is not caught by the loader, so neither callback fires *(the `Error` path: sub-audit, not re-run)*. | Decides whether a corrupt pack leaves the keyboard with no words or with stale ones. | mock | `onLoadFailed` → source scans and comments only (`SwissSpellingWiringDriftTest.kt:43`, `LangpackStartupOffMainDriftTest.kt:22,70`) |
| 13 | medium | Swipe decode supersession inside the CTC adapter | `P/swipe/CtcEngineAdapter.kt:1212-1335`; `P/swipe/GeometricEngineAdapter.kt:357-417` | No JVM test shows a superseded decode's result withheld inside one adapter, or drives the real `decodeAsync` with a throwing emit / null lexicon / null model. Runner cancellation and cross-engine supersession are covered; geometric has one instrumented assert. | A stale word committed after a newer swipe. | mock | `decodeGeneration\|postIfNewest` → `CoreImeHygieneDriftTest` text checks (`:350-647`) |
| 14 | medium | Next-word candidates appended after a swipe | `P/SuggestionHandler.kt:1679-1713`, `NextWordPredictor.MAX_SWIPE_APPEND` | No behavioural test; the handler tests that swipe turn next-word off. | Visible on every swipe with next-word on: wrong count or stale post changes the bar. | mock | `appendNextWordToSwipeAlternates\|MAX_SWIPE_APPEND` → one comment (`LearningWiringDriftTest.kt:52`) |
| 15 | medium | Autocorrect cut-off κ | `P/WordPredictor.kt:5037` | No test names the rule "an edit cost above κ is left uncorrected"; only the slider/pref conversion is tested. Default-path tests may exercise it without naming it; that was not ruled out. | A wrong comparison turns far-off typos into confident corrections. | mock | `maxCorrectionCost\|MAX_CORRECTION` excluding `*Eval*` → `AutocorrectTuningSlidersTest.kt:99-101` |
| 16 | medium | Auto Backup allowlist | `res/xml/backup_rules.xml:31-34`, `res/xml/data_extraction_rules.xml`, `AndroidManifest.xml:34` | No test parses the two files. | An added `<include>` for the main preferences, databases or `clipboard_media/` would send clipboard data to cloud backup. | pure (XML parse) | `backup_rules\|data_extraction_rules\|allowBackup\|fullBackupContent` → 0 hits in tests |
| 17 | medium | Voice engine tests do not run on CI's JVM job | `P/stt/moonshine/MoonshineV2StreamingEngine.kt` (JaCoCo 7.0 % of 341 lines) | 10 of 13 `MoonshineV2StreamingEngineTest` methods skip on `ci.yml` ("voice pack not built"), including `closeWaitsForAnInFlightPassOnAnotherThread` and `cancelStopsASessionAndLaterAudioIsIgnored`. Two instrumented tests do run the engine on CI (`VoiceInputInstrumentedTest`, pack fetched with a pinned hash). | Engine thread-safety and cancel are checked only on a box that has built the pack. | fetch the pinned pack in the pure job, as `instrumented-full.yml` does | CI log 48231019566: 10 `SKIPPED [assumption] …MoonshineV2StreamingEngineTest#…` lines |
| 18 | medium | Minimized keyboard: service side | `P/CleverKeysService.kt:1828-1843` (`onComputeInsets`), `:2054` (`_minimizer.reset()`), `:1139`, `:1458`, `:1765` | The service applying the floating button's inset plan and touchable region, resetting on hide, expanding on a tile-requested show. `KeyboardMinimizerTest` and the view tests cover the parts. | A wrong inset makes the app under the floating button untappable. | instrumented | `_minimizer\|onComputeInsets\|TOUCHABLE_INSETS` → 0 hits |
| 19 | medium | Inline autofill | `P/autofill/InlineAutofillUtils.kt:61`, `:153`; `P/CleverKeysService.kt:2103-2141` | No test references `InlineAutofillUtils`: the request spec, `createView`, the non-empty response branch and its catch. Only the empty response is tested (`InlineAutofillResponseTest#anEmptyResponseClearsTheChipsAlreadyShown`). JaCoCo: 50.9 % lines, 14.3 % branches. | Password-manager chips in the bar (API 30+). | instrumented | `InlineAutofillUtils\|createInlineSuggestionsRequest` → 0 hits |
| 20 | medium | Clipboard media privacy gate | `P/Config.kt:720` (`capturesMedia`), `P/clipboard/ClipboardHistoryService.kt:1351` | Nothing drives a non-text clip with `clipboard_text_only` on or `clipboard_media_enabled` off and asserts nothing is saved. | Images copied while media capture is off must not be stored (FR-15). | mock | `capturesMedia` → 0 hits in tests |
| 21 | medium | Full backup round trip through the real clipboard database | `P/BackupRestoreManager.kt:1556`, `:1625`, `:1982`, `:2157` | Every JVM manager test mocks `ClipboardDatabase`; the one instrumented full-backup run asserts the reload broadcast and a dialog title. No test exports rows plus media bytes and reads them back after import. Encrypted ZIP with a wrong password is tested at the crypto and JSON seams, not for leftover `ck_decrypt_*` files or untouched state *(sub-audit, not re-run)*. | Backup is the user's only migration route between phones. | instrumented | `exportFullBackup\|importFullBackup\|importClipboardHistoryZip` in `src/androidTest` → `SettingsIoBroadcastInstrumentedTest.kt:80` *(sub-audit, not re-run)* |
| 22 | medium | Database downgrade and GIF schema upgrade | `P/clipboard/ClipboardDatabase.kt:144`; `P/gif/GifDatabase.kt:753-764` | Neither helper overrides `onDowngrade` (the framework default throws on open). GIF `onUpgrade` drops all eight tables; no test opens an older GIF database or checks the pack files left on disk. | Installing an older APK over newer data; any future GIF schema bump discards imported packs. | instrumented | `onDowngrade` → 0 in main and tests; `onUpgrade\|DATABASE_VERSION` under the two `gif` test directories → 0 |
| 23 | medium | Secondary language: weight, merge, unload | `P/WordPredictor.kt:2700-2764`, `:4149`; `P/PredictionCoordinator.kt:210-246` | No test varies `secondary_prediction_weight`, shows a word in both dictionaries kept once, feeds the secondary loader malformed bytes, or (JVM tier) shows unloading removes secondary words. `reloadWordPredictorDictionary` is pinned by two `contains(...)` checks. Instrumented coverage exists for rotation of three languages (`CtcImportedPackInstrumentedTest`). | Multi-language users' suggestions and memory after switching. | mock | `reloadWordPredictorDictionary\(` → `CoreImeHygieneDriftTest.kt:1413`, `LearningWiringDriftTest.kt:616` (text) |
| 24 | medium | Removing the pack of the primary language | `P/ui/settings/io/SettingsLanguagePackHandlers.kt:257` (`# TODO`) | Resets exist for the secondary and the quick-toggle secondary only; what the keyboard does with a stored primary whose pack is gone is not pinned. | Open behaviour question as much as a test gap. | mock | *(sub-audit, not re-run; the TODO was read here)* |
| 25 | medium | Space-bar cursor slider at pointer level | `P/Pointers.kt:2283`, `:2489-2570` | Step accumulation, speed smoothing, direction and release. The receiving end is tested (`KeyEventHandlerSliderTest`). | Cursor movement by sliding on space. | mock (Pointers harness) | `startSliding\|Sliding\(\|class Sliding` → 0 hits |
| 26 | medium | Dictionary Manager out-of-memory retry | `P/DictionaryDataSource.kt:335-347` | Retry once after an `OutOfMemoryError`, then `DictionaryLoadException` shown as the loading error. The same pattern is tested for scenes and backup export. | Added after a field OOM on 2026-11-18. | mock | `loadWithMemoryRetry\|DictionaryLoadException\|dict_error_out_of_memory` → 0 hits |
| 27 | medium | Quick Settings tile: service side | `P/CleverKeysService.kt:1556-1575`, `:1624-1700`, `:1810` | `hideFromTile`, `showFromTile`, the retry tick, Back marking a user hide. The decision table is covered (`KeyboardTileActionTest`); `KeyboardTileServiceTest#onClick…` are source regexes. | The spec already lists the shade flow as a device check owed. | instrumented or device | *(sub-audit, not re-run)* |
| 28 | medium | Configuration change: locale and font scale | `P/CleverKeysService.kt:1874-1975` | Rotation and night mode are driven through a real service (four instrumented classes); a locale or font-scale change through a shown keyboard is not. Fold/unfold triggering a refresh is a source-string check (`FoldStateTracker` cannot be mocked on the JVM classpath). | Same restart path, different inputs. | instrumented | `FoldStateTracker` → comments only *(locale/font scale: sub-audit, not re-run)* |
| 29 | medium | Binary dictionary header branches | `P/BinaryDictionaryLoader.kt:146-176`, `:357-415` | Bad magic, wrong version and bad count in the tap loaders; the V1 path. A truncated body is tested (`BinaryDictionaryCorruptBodyTest`), and pack import rejects a wrong magic (`LanguagePackImportTest`). | Corrupt file handling after import. | pure | `Invalid magic\|MAGIC_V1` → 0 hits |
| 30 | low | Two settings activities are never launched | `P/activities/CtcSettingsActivity.kt` (241 lines), `P/activities/GeometricSettingsActivity.kt` (296 lines) | No instrumented test starts either; references are source scans and range tables. `SwipeDebugActivity` is referenced only for its broadcast constants (JaCoCo 2.6 %). | A crash on open would be found by a user. | instrumented (launch + one slider write) | per-activity `rg -l '\b<Name>\b' src/androidTest` → 0 for both |
| 31 | low | Field-leave resets | `P/CleverKeysService.kt:2055-2084` | `_keyboardView.reset()`, `clearPasswordText()` and `cancelPendingCursorSync()` in `onFinishInputView` have no wiring test; `_contextTracker.clearAll()` (cross-app text leak guard) is a file-wide `contains`. | Each has a direct test of the callee. | instrumented | *(sub-audit, not re-run)* |
| 32 | low | Legacy custom-word migration | `P/LanguagePreferenceKeys.kt:77` | `custom_words` → `_en` copy, no-overwrite guard, version flag. Called from `DictionaryManager` and backup import. | Old installs' user dictionary. | pure | `migrateToLanguageSpecific` → 0 hits in tests |
| 33 | low | Decorative theme data | `P/theme/PredefinedThemes.kt:743-797` | The 18 themes are checked for suggestion-bar contrast (`SuggestionBarPaletteTest`) only: no unique-id check, no key label vs key fill contrast, no "every id resolves". | Data errors are visible but not harmful. | pure | *(sub-audit, not re-run)* |
| 34 | low | GIF grid, category bar, asset cleanup | `P/gif/GifGridView.kt`, `GifGroupButtonsBar.kt`, `GifAssetManager.kt:192-285` | No test reference for paging, category switch, `removeThumbnails`, `removeFullGifs`. JaCoCo: `gif` package 40.2 % lines. | Orphan files after pack removal. | mock / instrumented | `GifGridManager\|GifGroupButtonsBar` → 0 hits |
| 35 | low | Smaller items | timestamp key handler (`P/KeyEventHandler.kt:1718-1741`), clipboard tag Any/All and date filters, todo status cycle, clipboard tab pulse, emoji recents and tooltip, `onDestroy` receiver unregistration, `onEvaluateFullscreenMode`, DIY theme corrupt-entry tolerance | Each has no asserting test. | Low impact each. | mock | `handleTimestampKey` → 0; `onEvaluateFullscreenMode` → 0; `pulseTab` → 0; the rest *(sub-audit, not re-run)* |

Design questions that surfaced (no behaviour exists, so there is nothing to test yet): voice has
no audio-focus handling and `onTrimMemory` does not release the voice engine; a language pack's
manifest `version` is read and never compared.

## Quality traps

**Skipped by assumption on CI.** The pure tier reports skips (`SkipReportingRunner`); 18 on this
commit:
- 10 × `MoonshineV2StreamingEngineTest` (row 17).
- 2 × `CtcReplayEngineSmokeTest` (`slateShapeHasNotDrifted`,
  `theShippedModelDecodesGoldenCasesCorrectly`): need the local trace pool, never run on CI. The
  procedure doc says to run them here after a swipe change; nothing enforces it.
- 2 × `GeoBenchmarkTest` latency budgets (skipped on shared runners by design).
- 3 × `CtcVsGeoLocalCorpusTest` and 3 × `LanguageDetectionEvalTest` (mock tier): opt-in
  measurements.
- 1 × `SourceTextHygieneTest#noWhitespaceErrorsSinceThePreviousRelease` (no tag in the checkout).

**Instrumented skips are visible only when the test logs `SKIPPED:`.** The orchestrator prints no
skipped count; `emulator-ci.sh:258` greps logcat for that string. These assumptions do not log it:
- `Issue181NoFontProviderTest.kt:67`: skips whenever the image has a font provider. CI uses
  `google_apis` images, so this test has very likely never asserted on CI; it runs on a GMS-free
  phone.
- `AutocorrectTest.kt:619` (dictionary must contain a stem), `NightModeKeyboardHeightInstrumentedTest.kt:188`,
  `InterpretedRuntime.kt:37`, and the API-level assumptions in `EditorSelectionReaderInstrumentedTest`,
  `LocaleConfigTest`, `MonetSeedSchemeInstrumentedTest`, `EditedClipPasteInstrumentedTest`,
  `BackupPassphraseStoreInstrumentedTest` (these last are satisfied on API 34).

**Source scans with behavioural names.** The test passes while the string is present anywhere in
the scanned text, whatever the code around it does:
- `BackspaceUndoTest.kt:132-340`: 21 source-reading tests, e.g. `onFinishInputView clears context tracker`.
- `CoreImeHygieneDriftTest.kt`: model-load retry and latch (`:664-670`, `:913-952`), CTC gate order
  by `indexOf` (`:436-491`), rescoring privacy gates (`:1160-1180`), alias rank (`:812-825`).
- `RotationUserInputWiringTest` (6), `RotationHeightClampWiringTest` (9),
  `WindowHeightRefitWiringTest` (4): names such as `aHardwareKeyDisarmsTheShowGuardAndThePaneRestore`.
  The state machines behind them are tested properly.
- `KeyboardTileServiceTest.kt:125`, `:145` (`onClick…`): regex over the source, no tile is clicked.
- `VoiceSessionMachineTest.kt:66-71` `theServiceReleasesOnANewFieldInsteadOfCancelling`.
- `SceneWiringDriftTest.kt:18-39`: the only tests naming `SceneOverlay.kt` (667 lines) or
  `BackdropDrawable.kt` besides the pure plan and memory tests.
- `ServicePrefListenerLifecycleDriftTest.kt:26`, `ImeDialogDismissTest.kt:47`,
  `LearningWiringDriftTest.kt:35`, `:48`, `:276`, `GifAndRulesImportScopeDriftTest.kt:113-149`.

**Name or citation claims more than the body checks** (from the sub-audits; the first two were
re-read here):
- `PrivateCopyServiceTest`: cited by production KDoc and the privacy spec for a `setPrimaryClip`
  verify it does not contain (row 1).
- `PrivateCopyEditingKeyTest.kt:108-150`: sanitizer test never reads the OS clipboard.
- `BackupRestoreFullBackupTest.kt:553` `roundTrip_exportThenImport_preservesManifestContract`:
  empty mock prefs and a mock database; no value survives a round trip.
- `SettingsIoBroadcastInstrumentedTest.kt:74-92`: restores the device's own backup, so nothing can
  differ afterwards.
- `SwipeContractionLanguageIsolationTest.kt:630`, `:670`: rebuild the load order inside the test
  and never call production.
- `ContractionFlickerTest.kt:289-340` (`prefixGuard_pipeline…`): calls the policy function, not
  the pipeline.
- `SecondaryPredictionWeightTest.kt:69`, `:108`: multiplies a test-local number by the constant;
  the second is a `contains(...)`.
- `PipelineCharacterizationTest.kt:909` `oracle_cursorSync_debounceCollapsesRapidMoves`: would
  pass if both syncs ran. `CursorSyncManualMoveTest` and `LearningFunnelBookkeepingTest.kt:2869`
  model the debounce in a test-local mirror of `InputCoordinator.onCursorMoved`.
- `MemoryTrimTest.kt:102`: the message says the next input view builds new adapters; the test
  asserts the coordinator stays open and the fields are null.
- `InlineAutofillResponseTest`: one test, the empty response.
- `ConfigMigrationStepsTest.kt:47`: for layouts asserts only `containsKey("layouts")`.
- `BackupRestoreManagerTest.kt:211`, `:272` (`…DoesNotCrash`): shape checks against whatever the
  device holds.

**No assertion.** A scripted pass over 9,131 test methods found none that silently asserts nothing
apart from intended measurement printers registered as tests:
`CtcCustomWordCalibrationReplayTest#customWordCalibrationDiagnostic`,
`#unusualBaseWordDiagnostic`, `UserSwipePriorityReplayTest#prioritySweepDiagnostic`,
`GeoSloppyPruneRecallTest#measure_sloppyPruneRecall_decomposition`. They run on CI (ORT loads
there) and can only fail by throwing. `ClipboardSearchRegexTest` "valid patterns do not throw" is
an implicit no-throw check.

**Fixed sleeps.** 252 `Thread.sleep` / `SystemClock.sleep` calls in tests. Most separate
timestamps (10-50 ms in `ClipboardDatabaseTest`) or are blocking bodies for cancellation tests
(`PredictionTaskRunnerTest`). Sleeps that stand in for a wait before an assertion:
`SettingsSearchTest.kt:84-86` (500 + 1,000 ms) and `:160` (1,500 ms),
`ProcessTextResultInstrumentedTest.kt:376` (4 s settle; documented as deliberate, to let a second
delivery path run out), `KeyboardHeightAfterHiddenRotationInstrumentedTest` (`SETTLE_MS` after
each wait), `NightModeKeyboardHeightInstrumentedTest.kt:186` (1,500 ms). These fail slow rather
than pass falsely; the two in the todo watch list (A17) are of this family.

**`@Ignore`.** None in the suite (the hits are the skip-reporter's own fixture).

**Stale references found on the way.** `clipboard-system.md` FR-5 and the tag skill describe an
FTS4 table for History search; `rg -i 'fts|MATCH \?' P/clipboard/ClipboardDatabase.kt` finds
none *(sub-audit, not re-run)*. `ClipboardDatabase.kt:152` says a fresh install gets v4; the
version is 5. `dictionary-and-language-system.md` cites `WordPredictor.kt:~2630-2660` for
`secondaryRankToFrequency`, now at `:4149`.

## What is well covered

- **Test hygiene itself.** No `@Ignore`; every test class is registered in a runner list
  (`TestRunnerListDriftTest`); CI fails a filter that matches zero tests (`emulator-ci.sh:119-123`);
  pure and mock skips are printed with reasons.
- **Backup and restore failure handling.** Tampered and truncated containers
  (`BackupCryptoTamperTest`), rollback on a failing section (`BackupRestoreDbFailureTest`), hostile
  archives and limits (`BackupRestoreArchiveLimitsTest`), newer and legacy formats
  (`BackupRestoreFullBackupTest`), the import preview classification
  (`SettingsImportPlanBuilderTest`), out-of-memory on export (`BackupExportCompletenessTest`).
  JaCoCo: `backup` package 95.3 % lines.
- **Language and voice pack import.** Hash pins, traversal names, wrong magic, atomic swap with
  process death at every step, failed re-import keeping the old pack (`LanguagePackImportTest`, 54
  tests; `LanguagePackSwapTest`; `VoicePackManagerTest`; `CtcPackModelTest`).
- **Blind / REMOTE / terminal fields.** `BlindFieldPolicyTest`, `TerminalTypedWordTrackingTest`,
  `TerminalSuggestionPolicyTest`, `EditorTextCommandsTest`, `ProcessTextReturnTest`, and on a real
  service `TermuxDeletionInstrumentedTest`, `ProcessTextResultInstrumentedTest`.
- **Learning privacy.** Master switch, password and incognito fields, blind fields, dictionary
  gate, forget racing writes (`OnDeviceLearningPrivacyTest`, `LearningFunnelBookkeepingTest`,
  `LearnedStoreForgetRaceTest`).
- **Clipboard capture exclusions and limits.** Password-manager skip, `IS_SENSITIVE`, size caps,
  expiry, v4→v5 migration with sticky privacy (`ClipboardCaptureExclusionTest`,
  `ClipboardStoredLimitsTest`, `ClipboardDatabaseV5MigrationTest`). JaCoCo: `clipboard` 93.7 %.
- **Swipe decoding cores and concurrency primitives.** Router totality, geometric thread safety
  with real threads (`GeoDecoderCoreTest#engine_concurrency_…`), stale-task cancellation
  (`PredictionTaskRunnerTest`), dictionary load-request races
  (`PredictionCoordinatorLifecycleTest`), lexicon memo release (`LexiconMemoTest`). JaCoCo: `swipe`
  92.8 %, `autocorrect` 98.7 %, `contextaware` 97.6 %.
- **Voice controller.** Permission states, missing or unreadable pack, engine errors, field change
  mid-dictation, cancel, stale load threads, 60 s idle release (`VoiceInputControllerTest`, mock
  tier, runs on CI).
- **Rotation, night mode and modifiers through a real service.**
  `ModifierStateAcrossResetsInstrumentedTest`, `NightModeKeyboardHeightInstrumentedTest`,
  `KeyboardHeightAfterHiddenRotationInstrumentedTest`, `RotationClampInstrumentedTest`, plus the
  pure `RotationShowGuardTest` (24 tests).
- **Accessibility.** Virtual-view tree, activation, touch exploration, custom actions
  (`KeyboardAccessibilityInstrumentedTest`, `PointersAccessibilityShortSwipeTest`,
  `ShortSwipeAccessibilityActionsTest`). JaCoCo: `a11y` 86.5 %.
- **Contraction system.** All 27 test classes named in the skill's invariant table exist and the
  JVM ones are registered; the data ratchets are pinned (`BundledContractionDataTest`).
- **Settings migration steps and stored-type recovery.** `ConfigMigrationStepsTest`,
  `LearningMigrationTest`, `SafePrefReadersTest`, `SettingsDefaultsImportIdentityTest`.
- **Memory pressure policy and out-of-memory recovery in scenes.** `MemoryTrimTest`,
  `SceneRenderMemoryTest`.
