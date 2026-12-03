# Fix → test map for the pre-tag fixes (2026-12-02)

Which JVM test fails when each pre-tag fix is taken out. Scope: the fifteen fix commits of
`docs/audit/2026-12-02-pre-tag-audit.md` §1 and the six commits its §2 "coverage" names as pinned
only by source text, only on a device, or not at all. Every row was checked by mutation, not by
reading: the fix's core line was broken, the pinning test run, and its failure read.

**Result.** 18 of the 21 commits have a behavioural pure/mock test that goes red when the fix is
reverted. Six of those pins did not exist before this pass (five new classes, one extended); they
are marked NEW. Three commits (`9c061c11e`, `e500fe58a`, `4804f299e`) stay pinned only by source
text or a device run, and three more keep a service-side half that is (`0766b3b12`, `4c719e707`,
`bf5d090b4`); the reasons are in "Not reachable on the JVM".

## Method

- One build of the worktree with every mutation compiled in behind a switch
  (`if (Mut.on("m07a")) …`, `Mut.on(id) = System.getenv("CK_MUT") == id`), then one JUnitCore JVM
  per mutation with `CK_MUT=<id>` over the classes named in the row. With `CK_MUT` unset the same
  build is the green run. The switch and the mutations were never committed.
- Data fixes (the origin tables) were mutated in the asset file, the tests rerun, the file restored.
- The JVMs ran one at a time under the device-wide build lock (`~/.cache/cleverkeys-build.lock`)
  with the classpaths of `runPureTests` / `runMockTests`.
- "red" below is the first line of the failure. A mutation is the smallest revert of the fix's
  behaviour, usually one condition.
- After the mutations were removed (`git status` clean of `src/main`), the new and changed classes
  were run once more through `scripts/gradle-guard.sh` on the committed tree ("Run lists").
- Three mutated builds were needed: a mutation that did not take (P1's switch is skipped by the
  Objenesis-built fixture and had to be placed at its three reads) and two follow-up rounds for
  the gaps the first round showed. 54 mutation runs in all, each red where the table says so.

## §1 fixes

| commit | behaviour | pinning test (tier) | mutation | red |
|---|---|---|---|---|
| `e29eded37` P1 | Completion scoring gives the same bar as the per-candidate path | `CompletionScoringEquivalenceTest#englishOnly`, `#englishWithFrench` (mock) | `ContextModel.contextBoostFor` returns no boost for a follower | `en 't' after [the]: words` |
| `e29eded37` P1 | …and decides the n-gram language only for the context's learned followers, not for every candidate of the bucket | NEW `CompletionScoringLanguageDecisionTest#language decisions are bounded by the context's learned followers, not the prefix bucket`, `#a context word with no learned follower costs no language decision` (mock) | every scoring takes the per-candidate path (the code before the fix) | `'t' after [the]: n-gram language decisions for one prediction (bucket of 4916 candidates)`; the equivalence test stays green under this mutation |
| `7fa765ee2` P2 | One capital + an ordinal tail is no Roman numeral (`Mst`, `Lrd`, `Ier` without French) | `RomanNumeralWordTest#oneCapitalPlusAnOrdinalTailIsNotANumeral`, `#oneCapitalFrenchOrdinalsNeedFrench`, `#spaceLeavesARomanOrdinalAsTyped` (pure); `SpaceCommitPreviewTest#aSentenceStartTypoIsNotARomanOrdinal` (mock) | `matches` accepts any ordinal suffix after one capital | `Mst`; `en Ier`; `expected:<SpaceCommit(kind=AUTOCORRECT, commit=Led)> but was:<SpaceCommit(kind=KEEP, commit=Lrd)>` |
| `7fa765ee2` P2 | The space path passes the ACTIVE languages to that rule (English alone: `Ier` is corrected) | NEW `SpaceCommitRomanOrdinalLanguagesTest#with English alone a one-capital ordinal shape is corrected at space` (mock) | (a) `SuggestionHandler.resolveSpaceCommit` passes no languages; (b) `SpaceCommitResolver.resolve` ignores them | `en: Ier` for both. Before this class both mutations were green in `RomanNumeralWordTest` and `SpaceCommitPreviewTest` |
| `543a8fda7` P5 | The space-commit memo misses after a primary/secondary swap and after a reload | `AutocorrectMemoLanguageSwapTest#swapping primary and secondary recomputes the correction`, `#a dictionary reload with the same languages recomputes the correction` (mock, stub predictor) | (a) the key holds the languages sorted; (b) the key holds no state token | `fr+en after the swap, no letter typed`; `the reload is a memo miss` |
| `543a8fda7` P5 | The real `WordPredictor` hands the memo a token that is stable between loads and new after every secondary publish | NEW `AutocorrectMemoPredictorStateTest` (mock, real predictor) | (a) the token is a constant; (b) a secondary publish does not rebuild the gate; (c) the token is derived per call | `sweeps after the secondary was published again`; `a published correction state`; `the same state object on every read`. All three were green in the stub-predictor test |
| `e9a2d3765` D1 | Typos of English top-band words are never corrected into English with one foreign language alone | `CorrectionLanguageDriftTest#typosOfEnglishTopBandWordsNeverCorrectIntoEnglishWithTheLanguageAlone`, `#everyTagNamesAnotherBundledLanguageThatRanksTheWordBetter` (mock, shipped assets) | `have`, `is`, `love`, `new`, `to`, `world` untagged in `word_origins_fr.tsv` | `corrections into English with one non-English language alone`; `fr: audit words not tagged English` |
| `e16ecb639` D4 | A 1.x clipboard item size of 1100–5000 KB imports clamped | `SettingsImportPlanBuilderTest#legacyClipboardItemSize_clampsIntoTheCurrentRange` (pure) | `coerceLegacyWiderRange` returns the value unchanged | `expected not to contain: clipboard_max_item_size_kb` |
| `fa45bd3e0` D5 | An export leaves an unseeded Swiss-spelling switch out | `BackupRestoreManagerEncryptionTest#export_omitsSeededWhenAbsentKeysUntilTheDeviceHoldsThem` (mock) | the defaults keep the seeded keys | `an absent seeded key must not be exported as its static default` |
| `1e051eb53` I1 | Behind an inline field: the IME action | `InlineFieldShortcutTest#nonTextKeysInTheClipboardEditorActOnTheEditorOrAreSwallowed`, `#nonTextKeysInTheSearchAndTagFieldsNeverReachTheApp`; `Keyboard2ViewCustomSwipeDispatchTest#actionMappingNeverSubmitsTheAppBehindAnInlineField` (mock) | the action branch ignores the inline field | `expected:<[dispatchKeyToClipboardEdit(66)]> but was:<[handle_non_text_input(), handle_event_key(ACTION)]>` |
| `1e051eb53` I1 | …Tab, Esc, Delete and the other non-text keys | the same two `InlineFieldShortcutTest` methods | (a) the key-event branch ignores the inline field; (b) Forward Delete replaces nothing | `expected:<[insertToClipboardEdit(<tab>)]> but was:<[app.keyDownUp(61), handle_non_text_input()]>`; `expected:<[replaceInInlineField(CLIPBOARD_EDIT,2,4,)]> but was:<[]>` |
| `1e051eb53` I1 | …the space-bar slider in the search and tag fields | `InlineFieldShortcutTest#cursorSlidersInTheSearchAndTagFieldsMoveNothing` | the slider guard removed | `java.lang.RuntimeException: Stub!` (red, but the message names no behaviour: the slider reaches an unstubbed framework call) |
| `1e051eb53` I1 | …multi-character macros, TIMESTAMP and the ACTION macro | `Keyboard2ViewCustomSwipeDispatchTest#multiCharacterMacroGoesToTheOpenInlineFieldNotTheApp`, `#timestampGoesToTheOpenClipboardEditorNotTheApp`, `#actionMappingNeverSubmitsTheAppBehindAnInlineField` (mock) | (a) the view commits the text itself; (b) the ACTION macro goes to the service | `expected:<Bowie []> but was:<Bowie ['s]>`; `triggerKeyboardEvent(eq(ACTION))) should not be called` |
| `0766b3b12` I2 | The usable screen height is read once per screen configuration | `ScreenHeightCacheTest#layoutPassesWithNothingChangedReadOnce`, `#aConfigurationChangeDropsTheCachedHeight` (pure) | (a) the cache never hits; (b) `invalidate` does nothing | `one window-metrics read for 50 layout passes expected:<1> but was:<50>`; `same key, read again after the change expected:<2100> but was:<2200>` |
| `0766b3b12` I2 | The service uses the cache and measures the two heights only while armed | source scan only (`RotationHeightClampWiringTest`, `WindowHeightRefitWiringTest`) | not mutated | see "Not reachable on the JVM" |
| `f74527255` C1 | With History off a copy is neither read nor marked seen | `ClipboardCatchUpTest#historyOff_listenerNeitherReadsNorMarks_soReEnableRecordsTheCurrentClip` (mock) | the History-off return removed | `ClipboardManager(#55).getPrimaryClip()) should not be called` |
| `240668938` C2 | The size budget keeps the edited row | `ClipboardSizeBudgetTest#theEditedRowStaysWhateverItsAgeAndItsBytesCount` (pure) | `idsOverSizeBudget` ignores the kept row | `missing (1)   : 4` |
| `240668938` C2 | The service passes the draft's row to both limits, also after a process restart with the draft on disk | `ClipboardStoredLimitsTest#aDraftsHistoryRowIsKeptByTheCountLimit`, `#aDraftsHistoryRowIsKeptByTheSizeLimit` (mock) | (a) count limit passes 0; (b) size limit passes 0; (c) the disk draft is not read | `applySizeLimit(eq(10), eq(42))) … arguments are not match`; `applySizeLimitBytes(eq(1), any(), eq(42)))`; four tests red for (c) |
| `240668938` C2 | Clearing History and expiring the row delete the draft | `ClipboardStoredLimitsTest#clearingHistoryDeletesAHistoryDraftButNotAPinnedOne`, `#expiringTheDraftsRowDeletesTheDraft` (mock) | each call removed | `expected to be false` (both) |
| `240668938` C2 | Opening the editor names its row to the service; ending the edit releases it | NEW `ClipboardHistoryViewStateGuardsTest#openingTheEditorNamesItsRowToTheService_andEndingTheEditReleasesIt` (mock) | (a) `edit_entry` does not call `setEditDraftRow`; (b) `cancelEdit` does not release | `setEditDraftRow(eq(HISTORY), eq(42))) was not called`; `setEditDraftRow(null(), eq(0)))` not matched. Before this method mutation (a) was green in all 58 tests of the two clipboard classes |
| `240668938` clipui F3 | The editor's trash button deletes the edited row, not the row at its old position | `ClipboardHistoryViewStateGuardsTest#deleteWhileEditing_deletesTheEditedRowEvenAfterTheListShifted` (mock) | delete goes by position in edit mode | `removeHistoryEntry(eq(edited entry))) … arguments are not match` |
| `9c061c11e` ime P1 | A later configuration change supersedes a posted rotation restart | source scan only (`RotationHeightClampWiringTest`) | not mutated | see "Not reachable on the JVM" |
| `2d8696494` | A word of an inactive origin language is no correction target | `CorrectionTargetsTest#aWordOfAnInactiveOriginIsNoTarget` (pure); `InactiveLanguageCorrectionTest#anEnglishCorrectionIsNeverCommittedWhenEnglishIsNotActive`, `#capitalTehBecomesTheLanguagesOwnWordNotTheEnglishOne` (mock) | `CorrectionTargets.admits` admits everything | `expected: null`; `English words committed as corrections with English inactive`; `fr only: TEH + space` |
| `2d8696494` | The capital `I` words need English active | `CorrectionTargetsTest#theIWordCapitalNeedsEnglish` (pure); `InactiveLanguageCorrectionTest#italianAloneLeavesTheArticleI`; `TypedContractionKeptTest#aForeignContractionTypedWithOneLanguageActiveIsLeftAsTyped` (mock) | `IWordCapital.apply` skips the language check | `value of: apply(...)`; `it only: i`; ``fr: `i'm` + space`` |
| `fcb4c7eb7` | The origin tables tag `the`, `and`, `you` … in the foreign lists | `InactiveLanguageCorrectionTest#theListsStillHoldTheEnglishWord`, `#anEnglishCorrectionIsNeverCommittedWhenEnglishIsNotActive`, `#capitalTehBecomesTheLanguagesOwnWordNotTheEnglishOne` (mock, shipped assets) | `the` untagged in `word_origins_fr.tsv` | ``fr list holds `the`, origin English``; `fr only: TEH + space` |
| `b017f9aba` | A typo of either active language's contraction is corrected | `ApostropheContractionRouteTest#theReportedTyposReachTheirContraction` (pure); `TypedContractionKeptTest#aTypoOfEitherActiveLanguagesContractionIsCorrected`, `WordIdentityMatrixTest#spaceCommitsAreTheDecidedOnes` (mock) | (a) the route finds nothing; (b) `autoCorrect` skips the route; (c) `ContractionManager` publishes no cross-language forms | `value of: find$default(...)`; `en+fr: dom't`; ``en+fr: `dom't` + space`` (b and c) |
| `c5331c15f` | Custom short-swipe Home, End, arrows and key-event commands act on the entry editor | `CommandRoutingTest#everyKeyEventCatalogueCommandRoutesToTheKeyHandler` (pure); `EditingCommandParityTest#caretMappingsActOnTheOpenClipboardEditorAndNeverOnTheApp`, `#rawKeyEventMappingsHaveTheLayoutKeysEffect`, `#everyKeyEventCommandHasTheSameEffectFromALayoutKeyAndAMapping`, `#legacyCursorCommandNamesHaveTheSameEffectAsTheirLayoutKey` (mock) | (a) `CommandRouting.keyEventValue(mapping)` is null; (b) the view does not press key-event values | `backspace`; `home expected:<[dispatchKeyToClipboardEdit(122)]> but was:<[]>` |

## §2 "coverage" commits

| commit | behaviour | pinning test (tier) | mutation | red |
|---|---|---|---|---|
| `4c719e707` | What a language-packs broadcast reloads | `LanguagePacksChangedTest#aStoredSecondaryWhosePackAppearsBecomesActiveAndIsLoadedByTheRefreshNotReloadedHere` (pure; from `2d80b4d0d`) | the plan reloads the secondary after a resolution change too | `a resolution change: ActiveLanguageSync loads it, not a second reload expected null, but was:<de>` |
| `4c719e707` | The service registers the receiver; Settings sends the broadcast after an import or a removal | source scan only (`LearningWiringDriftTest`) | not mutated | see "Not reachable on the JVM" |
| `e500fe58a` | The keyboard installs the language-availability check before its first Config | source scan only (`LearningWiringDriftTest`); the check itself is behavioural in `ConfigUnavailableSecondaryTest` (not mutated here) | not mutated | see "Not reachable on the JVM" |
| `c189b4846` | A secondary published during a disabled-words reload keeps its own list | `SecondaryDisabledReloadRaceTest#a secondary published during the reload keeps its own disabled list` (mock; from `78469b0e5`) | the reload writes without re-checking the published language | `German's disabled list, not French's read from before the publish` |
| `bf5d090b4` | A finished bar message leaves the bar | NEW `SuggestionBarMessageTeardownJvmTest` (mock): `#a new field drops a message shown over an empty bar`, `#a message that ends by setting the empty list the bar already held leaves the bar`, `#a message refuses a prediction while it shows and the bar is cleared once it is dismissed`, `#an identical empty list leaves children that are no message alone` | (a) the identical-content skip ignores the message flag; (b) `showMessage` does not set the flag; (c) the skip never applies | (a) and (b): `the bar's children after the field change (the message view must be gone)`; (c): `the autofill chips after an identical (empty) prediction post` |
| `bf5d090b4` | The service dismisses the message at a new field and at a hide | source scan (`CoreImeHygieneDriftTest`) and the instrumented `SuggestionBarMessageTeardownTest` | not mutated | see "Not reachable on the JVM" |
| `82bfb8a40` | The selection-toolbar Private copy enforces the STORED size cap | NEW `PrivateCopyToolbarCapTest` (mock), 3 methods; replaces the source scan `ClipboardStoredLimitsTest#thePrivateCopyToolbarCapIsTheStoredOne` | the activity reads the in-memory `Config` cap | `a 200 KB selection under the stored 1024 KB cap is stored privately`; `a 200 KB selection over the stored 64 KB cap is not stored`; `a selection just under the default cap is stored` |
| `4804f299e` | The tag panel's refusal clears at the next edit of its field | instrumented only (`ClipboardTagPanelErrorTest`) | not mutated | see "Not reachable on the JVM" |

## What this pass found

Pins that looked present and were not (each is closed by a NEW test above):

1. **P1's cost.** The equivalence test cannot fail when the fix is reverted: both paths give the
   same bar. Only a benchmark outside the run lists measured the cost.
2. **P2's language gate.** `RomanNumeralWord.matches(word, languages)` was tested directly, but
   neither the resolver's parameter nor the handler's argument: both could be dropped with every
   test green, which is the behaviour before the fix for an English-only user.
3. **P5's predictor half.** The memo test uses a stub predictor that supplies the token. The real
   `WordPredictor.correctionStateToken()` and the gate rebuild in `publishSecondary` had no test.
4. **C2's view half.** The service keeps "the edited row" out of pruning, but the two view calls
   that name the row could be removed with every JVM test green.
5. **bf5d090b4** and **82bfb8a40** had no behavioural JVM pin (device run and source scan).

No production bug was found: every mutation that stayed green was a missing test, not a wrong
behaviour, and no production file was changed.

## Not reachable on the JVM (kept as they are)

| commit | what stays unpinned by behaviour | why | what would make it testable |
|---|---|---|---|
| `9c061c11e` | `CleverKeysService.onConfigurationChanged` superseding a posted restart | the method runs inside `InputMethodService` (`super.onConfigurationChanged`, a `Handler`, the window); the service cannot be built in either JVM tier | move the "pending restart, superseded, clamp hold" bookkeeping into a pure holder the service calls (as `LanguagePacksChangedPlan` was for `4c719e707`). A production change, so not done under the release freeze |
| `0766b3b12` (service half) | the service asking `ScreenHeightCache` and measuring heights only while `_windowRefit.isArmed` | same: service code | none needed beyond the scan; the cache itself is behavioural |
| `4c719e707` (wiring) | receiver registration, `notifyLanguagePacksChanged` after import / removal | `Intent`, `IntentFilter` and `BroadcastReceiver` constructors are `Stub!` in android.jar; the callers are the service and a `SettingsActivity` extension | an instrumented test (send the broadcast, read the active secondary) |
| `e500fe58a` | `Config.ensureLanguageAvailability(this)` in `onCreate` before `initGlobalConfig` | `CleverKeysService.onCreate` | instrumented only |
| `bf5d090b4` (service half) | `dismissTemporaryMessage()` + `clearSuggestions()` in `onStartInputView` / the hide path | service code; the bar's side is now behavioural | covered on a device by `SuggestionBarMessageTeardownTest` |
| `4804f299e` | the tag panel's error line going away on a text change and on a chip change | `ClipboardTagPanel.populate` builds about twenty framework views inline (`TextView(context)`, `EditText`, a `TextWatcher` on a real `Editable`); none can be constructed on the JVM | instrumented (`ClipboardTagPanelErrorTest`), or split the panel's state from its views |

`SuggestionBarMessageTeardownJvmTest` uses one stand-in, stated in its class comment: android.jar's
`TextView` constructor is `Stub!`, so `showMessage` stops where it builds the message view, after
it has put the bar in its message state; the test adds that one view to the child list it keeps.
Everything asserted afterwards is the bar's own code. The instrumented test stays the real-view
proof.

## Environment note

`ClipboardCatchUpTest#differentTextInsideTheWindow_andSameTextAfterIt_areEachCaptured` failed in
every direct JUnitCore run of this pass, also with no mutation, with
`Build.VERSION.SDK_INT did not take 34 (reads 0)` (`ForcedSdkInt`, the Unsafe write the helper's
own comment calls unreliable). The other 22 tests of the class passed, the fix's own
(`historyOff_…`) among them. Through `scripts/gradle-guard.sh runMockTests` the whole class is
green (final run below), so the failure belongs to the direct runner (it ran without the
task's `-XX:+EnableDynamicAgentLoading`; whether that is the cause was not investigated).

## Run lists

Final run on the committed tree (`36f94fbe5` + this file): pure `OK (214 tests)`, mock
`OK (99 tests)`.

Pure (`scripts/gradle-guard.sh runPureTests -PtestClass=…`):

```
TestRunnerListDriftTest,SourceTextHygieneTest,ReleaseRecordDriftTest,autocorrect.RomanNumeralWordTest,backup.SettingsImportPlanBuilderTest,ScreenHeightCacheTest,ClipboardSizeBudgetTest,autocorrect.CorrectionTargetsTest,autocorrect.ApostropheContractionRouteTest,customization.CommandRoutingTest,LanguagePacksChangedTest,RotationHeightClampWiringTest,WindowHeightRefitWiringTest,LearningWiringDriftTest,CoreImeHygieneDriftTest
```

Mock, the new and changed classes (`scripts/gradle-guard.sh runMockTests -PtestClass=…`):

```
CompletionScoringLanguageDecisionTest,SpaceCommitRomanOrdinalLanguagesTest,AutocorrectMemoPredictorStateTest,PrivateCopyToolbarCapTest,SuggestionBarMessageTeardownJvmTest,clipboard.ClipboardHistoryViewStateGuardsTest,clipboard.ClipboardStoredLimitsTest,clipboard.ClipboardCatchUpTest
```

Mock, the existing pins of the table (run green with no mutation in this pass; the two
dictionary classes take about eleven minutes together on the dev box):

```
CompletionScoringEquivalenceTest,autocorrect.SpaceCommitPreviewTest,AutocorrectMemoLanguageSwapTest,SecondaryDisabledReloadRaceTest,BackupRestoreManagerEncryptionTest,InlineFieldShortcutTest,Keyboard2ViewCustomSwipeDispatchTest,TypedContractionKeptTest,WordIdentityMatrixTest,EditingCommandParityTest
autocorrect.InactiveLanguageCorrectionTest,autocorrect.CorrectionLanguageDriftTest
```

Keep the mock tier to small groups per JVM: the nineteen classes of this map in one 1.5 GB JVM
ran out of headroom after half an hour (MockK's recorded metadata), the same groups of two to six
classes each finished in seconds to minutes.
