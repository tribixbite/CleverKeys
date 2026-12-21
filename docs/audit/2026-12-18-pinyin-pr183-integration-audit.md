# PR #183 (Pinyin composing IME, gh #177): integration audit and decision report

Date 2026-12-18. Scope: contributor PR #183 (`feature/pinyin-ime`, Macho0x, opened 2026-09-11,
head `9d7f79c3c`, +2934/−12, 24 files, base `main` at `263bd0abc`), audited against `develop` at
`d5af9a56d` (1,550 commits after the PR's merge base). Question asked: difficulty, risk and exact
plan for (A) integrating and finishing the PR versus (B) doing the work in house, possibly
reusing parts of it.

Work was done in the worktree `../cleverkeys-wt/pinyin-audit` on branch `agent/pinyin-audit`.
Nothing was pushed and nothing was posted on GitHub. No phone was used. One side effect outside
the worktree: the repository has `rerere` enabled, so the 11 conflict resolutions were recorded in
the shared `.git/rr-cache`; a later merge of `pr-183` will replay them (the four hand ports in
section 3 are not part of that).

## 0. Verdict

**Recommended: B with reuse.** Bring the PR's commits onto a feature branch off `develop` (the
merge is mechanical, section 3, and keeps the contributor's authorship in history), keep its pack
schema, its wiring seams and their tests, and rewrite in house the three parts that do not hold:
the composing controller, the phrase-table format and reader, and the candidate engine. Then build
the data pipeline and run the device matrix. Not for 2.0.0 (`main` is frozen); `develop` only.

Why not A as a plain "review, request changes, merge": the open work is not review polish. Of the
PR's four new source files, three need a redesign (sections 2 and 4), the PR was never run on a
device and its own description says so, and one of the defects found here (P0-1) means the
candidate bar is emptied about 100 ms after every keystroke on a real phone. The contributor
states they have no access to test phones and no data source. Sending that back through review
rounds on a branch 1,550 commits behind costs more than finishing it here.

What the PR is good for: the `inputMethod` manifest contract and its import couplings, the three
hook seams (key handler, suggestion tap, swipe result), the normalisation rules, the Python
builder skeleton, the spec skeleton, and the tests of those parts (the PR has 49 tests: 14
format, 15 session, 10 controller, 4 swipe hook, 6 import). By my estimate that is about a third
of the added lines, and it includes every decision that touches existing files.

## 1. Evidence base

| What | Result |
|---|---|
| Trial merge of `pr-183` onto `develop` | 11 files conflict (25 hunks), all resolved; 4 further API drifts fixed by hand (section 3). Commit `681d53b2c` (parents `d5af9a56d` + `9d7f79c3c`), trial test `4dc22c018` |
| `compileDebugKotlin` after resolution | green on the second attempt (the first failed on a KDoc opener lost in the `LanguagePackManifest` merge) |
| PR pure tests (`pinyin.CkpyPhraseTableTest`, `pinyin.PinyinSessionTest`) | pass |
| Existing pure classes touched by the merge (`SuggestionOriginA11yTest`, `SuggestionProvenanceTest`, `CoreImeHygieneDriftTest`, `TranslationFormatParityTest`, `HardcodedUiStringTest`) | 2 failures, one cause: `provenance_origin_pinyin` is missing from 21 locale files (`SuggestionProvenanceTest`, `TranslationFormatParityTest`). Pure run total: 101 tests, 2 failed, 0 skipped |
| PR mock tests (`pinyin.PinyinControllerTest`, `SuggestionPinyinHookTest`) and touched mock classes (`langpack.LanguagePackImportTest`, `KeyEventReceiverBridgeDelegationTest`) | pass. Mock run total with the trial test below: 86 tests, 1 failed, 0 skipped |
| Fail-first trial test for P0-1 (`CursorSyncEchoSkipTest.pinyinComposingEchoLeavesTheHanziCandidatesInTheBar`, added on this branch only) | **fails as predicted**: expected `[你好, 拟好]`, bar was `[]` after the 100 ms cursor sync |
| Heap and latency of the PR's reader on synthetic tables (JVM, `build/audit/mem/Driver.java`, not committed) | retained heap is 8.3× the file: 12 MB for a 1.55 MB table (8,105 characters + 65k words), 70 MB for an 8.9 MB table (+ 400k words). Lookups stay under 1.2 ms |
| Upstream data licences | SPDX ids read from the GitHub API today (section 6); individual data files were not opened |

All Gradle runs went through `scripts/gradle-guard.sh` with `GRADLE_GUARD_XMX=1536m`, one runner
per invocation, PR classes and directly affected classes only. The full suite was not run.

Severity used below: **P0** the feature does not work, or loses text, on the common path;
**P1** wrong behaviour in a scenario the app supports today; **P2** robustness, performance,
maintainability; **P3** nit.

## 2. Findings in brief (ranked)

1. **P0-1 The candidate bar is cleared about 100 ms after every composing update.**
   `setComposingText` moves the caret, the editor reports it, and the existing cursor-sync path
   finds no tracked word (pinyin keys never reach the tracker) and clears the bar. The chain
   existed at the PR's own base. Reproduced at the mock tier with the real `InputCoordinator` and `SuggestionHandler` (section 1); not yet seen on a phone.
2. **P0-2 The "committed-text fallback" cannot trigger on a device.** It keys on
   `setComposingText` returning false. The IME-side connection returns the IPC result, never the
   editor's answer (`.claude/skills/ime-key-routing/SKILL.md` "IME-side InputConnection results",
   2026-10-21). The spec's open question Q1 is therefore not resolved, and the test that covers
   the fallback models nothing real.
3. **P0-3 Blind and terminal fields get a composing region.** The controller only knows
   "password or not". RustDesk forwards a length-only diff of a hidden field; composing updates
   and the replacing commit corrupt what reaches the remote side. The app's rule for
   `EditorKind.TERMINAL`/`REMOTE` is append-only, and voice input already encodes it.
4. **P1-4 The session and the editor's composing span drift apart, and text is lost.** No
   `onUpdateSelection` reconciliation exists. Caret moves, language switches, commits from other
   paths (emoji, clipboard paste, templates, voice) and the many `finishComposingText` calls in
   develop's verified-edit code all leave the session and the span disagreeing.
5. **P1-8 The CKPY v1 format carries no weight comparable across keys.** Rank is the position
   inside one key. Completions come out in alphabetical key order and segmentation paths cannot
   be scored. The format has to change before a data pipeline is built on it.
6. **P1-7 No candidates while the last syllable is incomplete.** Greedy segmentation returns
   nothing unless every piece is a whole key, so the bar flickers empty between syllables for any
   input that is not itself a phrase key. Confirmed with the PR's own session on a generated table (`shizhang` → candidates, `shizhangx` → none).
7. **P1-9 Swipe feeds only the top-1 spelling, ignores scores and the commit guard.** Pinyin
   spellings are short and dense on QWERTY; one spelling is not enough.
8. **P2-11 The reader materialises the whole table as objects.** Measured: retained heap is 8.3× the file size (70 MB for an 8.9 MB table of 400k words); the 16 MiB a pack may carry would cost about 130 MB. The reader's
   64 MiB cap also contradicts the importer's 16 MiB member cap.
9. **P1-5, P1-6, P1-10** password-field visits drop the table; leaving a field deletes the typed
   pinyin (and repeats a field-change hazard documented from voice input); Enter and the IME
   action key disagree about what happens to the buffer.
10. **Integration drift is small.** 11 conflicting files, all mechanical; the only semantic ports
    are typed import failures, the refactored `stageAndSwap`, `installPredictionViews`, and the
    exhaustive origin label/palette tables.
11. **No pack exists.** No data source was chosen, nothing was built, so no part of the feature
    has been exercised end to end by anyone. Section 6 gives a licence-clean plan.

## 3. Conflict and drift table

`git merge pr-183` on `develop`: 11 files with content conflicts, 13 clean (10 new files, plus
`KeyEventReceiverBridge.kt`, `SuggestionBridge.kt` and `LanguagePackImportTest.kt`; the hook in
`handleSwipePredictionResults` also merged by itself, after the inline-field and dictation guards).

| File | Hunks | Nature | Resolution used in the trial merge |
|---|---|---|---|
| `build.gradle` | 2 | test lists grew on both sides | keep both |
| `docs/TABLE_OF_CONTENTS.md`, `docs/specs/README.md` | 1 + 1 | adjacent rows | keep both |
| `res/values/strings.xml` | 1 | adjacent string (`provenance_origin_typo_correction`) | keep both. 21 locale files carry the sibling string; the new one exists in English only |
| `scripts/build_langpack.py` | 7 | develop added licence attribution (`attr`, `--repack`, NOTICE); the PR added `input_method`/`phrases_file` at the same parameter positions | both parameters; manifest is written by develop's `serialize_manifest`, the PR's own `json.dump` block dropped |
| `CleverKeysService.kt` | 3 | imports; `onStartInputView` body moved into `installPredictionViews`; `onFinishInputView` grew | imports both; take develop's body and re-add `_pinyinController?.onStartInputView(isPasswordField)` at `:1233` after the password classification; keep both in finish |
| `KeyEventHandler.kt` | 2 | `Kind.String` gained the layout-intent branch; the DEL chain gained inline-field, suffix-undo and shortcut branches | wrap both `sendText` calls (`:157`, `:164`); insert the two pinyin branches after every inline-field branch and before `undoSuffix` (`:248-251`) |
| `SuggestionBar.kt` | 1 | marker colours moved to `OriginMarkerPalette` | take develop; add `PINYIN` to the palette |
| `SuggestionProvenance.kt` | 1 | `TYPO_CORRECTION` added at the enum tail | both, `PINYIN` last |
| `SuggestionHandler.kt` | 3 | imports; a field at the same spot; `originLabels` now built from `SuggestionOrigin.entries` | both; both; develop |
| `LanguagePackManager.kt` | 3 | staging and swap moved into `stageAndSwap` + `LanguagePackSwap`; manifest gained `license`/`attribution`/`source` | develop's call; copy `phrases.bin` inside `stageAndSwap` (`:409`); both field sets |

API drift that compiles only after a manual port:

| PR code | develop today | Port |
|---|---|---|
| `ImportResult.Error("…")` with four English strings | `ImportResult.Error(PackImportFailure)`, typed and localised | trial merge maps them to `MissingMember`/`InvalidMember` (marked `TODO`); a real port adds failure types and strings in 22 locales |
| `when (origin)` in `SuggestionBar.originMarkerColor`, `mapOf` of origin labels | `OriginMarkerPalette.argb` and `SuggestionOrigin.labelRes()`, both exhaustive | one line each |
| Explicit five-pane check in `KeyEventReceiverBridge.pinyinHandleText` (`:123-128`) | one predicate (`canUseEditorActions`, `KeyEventHandler.kt:1712`) and `InlineField` | works as is; should use the predicate |
| `LanguagePackImportTest` asserts on error strings | asserts on `PackImportFailure` values | five assertions ported |
| Spec: "zh is not in `CtcLanguageSupport.SUPPORTED`, so swipes go to geometric" | imported packs whose words are a–z are measured and served by CTC (`CtcImportedPackSupport`), keyed by the code cut at the first `-` (`CtcLanguageSupport.normalize`, `:263-268`) | design input, section 5.5 |
| Phrase table size: reader allows 64 MiB | importer caps every unnamed member at `CkdtDictionaryReader.MAX_DICTIONARY_BYTES` = 16 MiB (`LanguagePackManager.kt:283`), the ZIP at 64 MiB, the dictionary at 100,000 words | one shared constant |

Not conflicting but changed underneath the PR: `handleSwipePredictionResults` now takes an
`EditorCommitGuard` and handles inline fields and dictation before the hook (`SuggestionHandler.kt:1290-1320`);
`onUpdateSelection` has an owned/unowned gate that a second writer must join; `InlineFieldKeyPolicy` swallows keys behind panes.

## 4. Bug list

File and line refer to the trial-merge tree (new `pinyin/` files are byte-identical to the PR head).
`PC` = `src/main/kotlin/tribixbite/cleverkeys/pinyin/PinyinController.kt`, `PS` = `…/pinyin/PinyinSession.kt`,
`CK` = `…/pinyin/CkpyPhraseTable.kt`.

| ID | Sev | Where | Defect | Fix direction |
|---|---|---|---|---|
| P0-1 | P0 | `PC:327-340` + `CleverKeysService.kt:2122-2158` + `InputCoordinator.kt:373-436` + `PredictionContextTracker.kt:767` + `SuggestionHandler.kt:3221-3242` | Each `setComposingText` produces an `onUpdateSelection`; the service treats it as an unowned caret move and schedules the 100 ms cursor sync. For `zh*` the sync returns early with the tracker word empty, so `handleCursorParkPrediction` runs `suggestionBar.clearSuggestions()` and may then paint next-word predictions. For a pack code that does not start with `zh`/`ja`/`ko`/`th` the sync instead reads the composing letters as the current word and the word pipeline predicts on them. Reproduced by the trial test (bar `[]` after the sync) | The composing owner must see `onUpdateSelection` first and mark its own updates as owned, the way suffix edits are |
| P0-2 | P0 | `PC:180`, `PC:240-243`, `PC:329-336`; test `PinyinControllerTest.anEditorThatRefusesComposingGetsTheCommittedTextFallback` | Fallback is entered only when `setComposingText` returns false. On a device that value is the binder call's success. Editors that mishandle composing text return true and get no fallback | Choose the mode from what is known before typing (editor kind, input type), not from a return value |
| P0-3 | P0 | `PC:109-114`, `PC:259-266`; no `TerminalUtils`/`EditorKind` reference in `pinyin/` | Composing is attempted in `EditorKind.TERMINAL` and `REMOTE` fields. Contract: `TerminalUtils.kt:126-130` (no in-place rewrites), precedent `VoiceInputBridge.kt:78-86` ("a blind field never gets a composing span") | Preedit kept inside the keyboard (bar) for blind fields; only the chosen text is committed |
| P1-4a | P1 | `PC:318-325` | On a mismatch (caret moved) the session is cleared but the editor's composing span is not finished. The next key's `setComposingText` replaces that span: the earlier pinyin disappears and the caret jumps back to it | Finish the span before forgetting it; reconcile in `onUpdateSelection` |
| P1-4b | P1 | `PC:268-275` | Switching language mid-run drops the session without finishing the span. The next ordinary `commitText` replaces the span (typed pinyin lost) | same |
| P1-4c | P1 | no hook; e.g. emoji, clipboard paste, timestamp/template keys, voice start | Any other commit path replaces the live span while the session keeps its buffer | same |
| P1-4d | P1 | `EditorReadback.kt:41-44`, `KeyEventHandler.kt:1442,1533,1642`, `UrlQueryDelete.kt:166`, `VerifiedSuffixEdit.kt:82`, `customization/DynamicTemplate.kt:87` | These call `finishComposingText()` as part of verified edits. After one of them the letters are committed text, `preeditMatchesEditor` still passes (the text is there), and the next key inserts the whole buffer again (`nihao` + `nihaow`) | same; the session must learn the span ended (`candidatesStart == -1`) |
| P1-5 | P1 | `PC:265-275`, `PC:136-140` | A password field sets `modeWanted = false`, which drops the parsed table. The next field reparses asynchronously and every key typed before the parse ends is committed as a Latin letter. A table that fails to parse is re-read on every field | Keep the table per pack fingerprint; password only disables the session |
| P1-6 | P1 | `PC:120-130` (`:125`) | Leaving a field or hiding the keyboard sends `setComposingText("", 1)`: the user's uncommitted pinyin is deleted. The repo's own device lesson says a clear sent at a field change can land in the new field and replace its selection (`stt/VoiceSessionMachine.kt:76-80`, Saga 2026-10-29) | No text operation at field change; forget the session only |
| P1-7 | P1 | `PS:165-171`, `PS:196-203`; `PC:390-393` | `segmentationCandidates` returns empty when any piece is not a whole key, so an unfinished last syllable yields no candidates and the bar is cleared. Confirmed on a generated table: `shizhang` gives candidates, `shizhangx` gives none | Syllable-aware lattice with a prefix-matched tail |
| P1-8 | P1 | `scripts/build_phrase_table.py:119-127`; `PS:137-145`, `PS:210-220`; `PS:43` | Rank is per key. Completion candidates are emitted in alphabetical key order (`n` offers the first candidate of `na`, `nai`, `nan`, …); `variantScore` compares ranks of different keys, which are not comparable; every key's first candidate scores 1000 | Store a global weight per candidate |
| P1-9 | P1 | `PC:230-250` (`:237`); `SuggestionHandler.kt:1319-1321` | Only `predictions.first()` is used and `scores` are ignored. The hook returns before `commitGuard` is consulted and writes to the live connection, so a decode that finishes after a field switch lands in the new field. `inputCoordinator.resetSwipeData()` is not called | Merge candidates over the N best spellings; check the guard; reset swipe data |
| P1-10 | P1 | `PC:195-212`; `KeyEventHandler.kt:167-184` | Enter commits the top candidate and then the newline or send goes out. The IME action key is `KeyValue.Event.ACTION`, which never reaches the controller, so Send/Go submits the raw letters. Two rules for one user intent | One rule for both (common practice: Enter commits the raw letters and is consumed) |
| P2-11 | P2 | `CK:125-133`, `CK:166-205`, `CK:214-228`, `CK:108-121`, `CK:95-101` | Whole table parsed into `Entry`/`Candidate`/`String` objects; `read(File)` goes through a growing `ByteArrayOutputStream` (file bytes held about three times at the peak); `withPrefix` builds the full match list before the session applies its scan limit; a `Regex` match per `lookup`, up to 48×48 lookups per segmentation. Measured retained heap 8.3× file size (12 MB / 70 MB for 1.55 MB / 8.9 MB tables); a one-letter prefix builds a list of up to 29,370 entries per keystroke. Latency itself is acceptable (≤ 1.2 ms per `candidates()` on this loaded box) | Index over the bytes, no materialisation |
| P2-12 | P2 | `LanguagePackManager.kt:590` (`validatePhraseTable`); `PC:288-302` | Import checks only magic and version. A structurally broken table installs, then the keyboard silently types Latin; the only trace is a log line under the verbose flag. Spec FR-11 ("settings reports the pack as broken") is not implemented | Full parse at import (already off the main thread); a visible pack state |
| P2-13 | P2 | `LanguagePackManager.kt:318-334`; `res/values/strings.xml` | Typed, localised failures and 22-locale strings missing (section 3) | add types and strings |
| P2-14 | P2 | `PC:67-79`; `CleverKeysService.kt:708` | The controller's coroutine scope is never cancelled; nothing in `onDestroy` | cancel with the service |
| P2-15 | P2 | `PC:259-266`; `LanguagePackManager.getInstalledPack` | Every `onStartInputView` reads and parses the active language's manifest on the main thread | cache with the pack fingerprint |
| P2-16 | P2 | `PS:31`, `PS:125-155`; `PC:218-227` | At most 8 candidates, no way to reach more; a candidate always consumes the whole buffer, so the user cannot pick the first word and keep composing the rest | more candidates in the scrolling bar; partial commit |
| P2-17 | P2 | `PC:157-160`, `PC:355-360` | Punctuation ends the run as raw Latin letters and commits the ASCII mark. No full-width punctuation. Double-space-to-period can insert `. ` after Hanzi | decide a punctuation rule; skip the period rule while pinyin is active |
| P2-18 | P2 | `LanguagePackSwap.kt:109`; `CtcLanguageSupport.kt:263-268,325-331` | The import regex is lowercase, so the issue's `zh-Hans` is refused; `zh-hans` installs but CTC looks under `langpacks/zh/`, so that pack would be decoded by geometric while a pack coded `zh` is CTC-eligible | fix the pack codes in the data plan; test both |
| P3-19 | P3 | `KeyEventReceiverBridge.kt:123-128`; `CK:137-139` (message says "too short" for an oversized array); `CK:197` (rank byte read without a remaining check: `BufferUnderflowException` instead of the format error); spec FR-9 names number fields, only password is checked; URL and e-mail fields compose | — | tidy |

Not defects, checked and fine: keys in password fields never reach a session; keys behind the
five inline panes are not buffered; the hook in `handleSwipePredictionResults` sits after the
inline-field and dictation guards; every length in the CKPY reader is bounded before use
(a malformed table throws, it does not over-read); `phrases.bin` goes through the importer's
path-safety, entry-count and size caps like any other member.

## 5. Design audit against CleverKeys today

### 5.1 Composing text

The app commits text directly; the only user of a composing span is voice input, which gates it
on `VoiceFieldKind.TEXT` and never sends a text operation at a field change. The word pipeline
(tracker, cursor sync, receipts, verified edits) assumes it is the only writer and calls
`finishComposingText()` freely. A second composing writer therefore needs three things the PR
lacks: (1) ownership of `onUpdateSelection` for its own updates (P0-1), (2) reconciliation with
the span the editor reports (`candidatesStart`/`candidatesEnd`) so foreign edits end the session
cleanly (P1-4), (3) a mode decided per field before typing (P0-2, P0-3):

| Field | Mode |
|---|---|
| `EditorKind.TEXT`, not a password | composing span in the editor |
| `EditorKind.TERMINAL` / `REMOTE` | preedit shown in the keyboard only; the chosen text is committed, nothing is rewritten |
| password, PIN | off (letters commit directly); also number, phone, date classes |
| the keyboard's own inline fields | off (as the PR does) |
| URL / e-mail variations | maintainer decision; most pinyin keyboards stay on |

### 5.2 Password, incognito, learning

Password handling is correct as far as it goes. Nothing is learned, so the incognito flag has
nothing to gate. The consumed keys bypass `sendText`, so autocapitalisation, smart auto-space and
the trailing-space repair never see them; that isolation is what is wanted.

### 5.3 Key routing

The hook positions are right after the port: text hook before `sendText`, Backspace after all
inline-field branches, candidate tap at the top of `SuggestionBridge.onSuggestionSelected`. Gaps:
the IME action key (P1-10), delete-last-word and the cursor keys (they reach the editor while a
span is live; reconciliation covers them).

### 5.4 Suggestion bar

Reused through `setSuggestionsWithScores` with `SuggestionOrigin.PINYIN`. The bar scrolls
horizontally, so more than 8 candidates fit. The bar refuses updates in password mode, during
dictation and while a temporary message shows; the controller does not know when its update was
refused, so a candidate list can be stale or missing while the session is live. The preedit has
no place in the bar yet, which the blind-field mode needs.

### 5.5 Swipe

A pinyin pack's `dictionary.bin` holds a–z spellings, so `CtcImportedPackSupport` will measure
it eligible and CTC, not geometric, decodes it when the pack code normalises to an installed
directory (P2-18). That is workable in principle: the encoder emits letters and the beam is
constrained by a trie of the pack's spellings, the same arrangement as the provisional Latin
languages. What is unknown is quality: pinyin spellings are few (about 410 syllables), short and
close together on the keyboard, and no pinyin swipe corpus exists. Two consequences for the
design: use the N-best spellings with their scores (P1-9), and measure before promising swipe
(synthetic traces over the pack's spellings through both engines, top-1 and top-5 of the
intended spelling and of the intended Hanzi). Two-letter syllables (`wo`, `ni`, `ta`) may fall
under the short-gesture distance and never be decoded as a swipe; that needs a device check.
The dictionary is capped at 100,000 words, which bounds the spelling lexicon.

### 5.6 Pack import, trust, size, sha256

`phrases.bin` is user-sideloaded data, the same trust level as `dictionary.bin`: no sha256 pin is
needed (the pin exists for `model.onnx` because a graph is executed). What it does need: its own
entry in the importer's member-cap `when` with a constant shared with the reader; a full
structural parse at import; typed failures. The manifest coupling rules (unknown `inputMethod`
refused, orphan `phrases.bin` refused) are sound and tested.

### 5.7 CKPY parser safety

Bounds are complete: every length is checked against the remaining bytes and a cap, counts are
capped, keys must be strictly ascending and match `^[a-z']+$`, trailing bytes are refused. The
weak points are resource use (P2-11) and that the importer does not call it (P2-12).

### 5.8 Memory

Measured on this box's JVM (SerialGC, heap after forced GC, synthetic tables in the PR's layout,
box under load from other builds):

| Table | File | Keys | Parse | Retained heap | `candidates()` worst probe |
|---|---|---|---|---|---|
| 8,105 chars + 65,000 words | 1.55 MB | 64,221 | 0.44 s | 12.2 MB (8.3×) | 0.38 ms (`s`, 5,339 prefix keys) |
| 8,105 chars + 400,000 words | 8.86 MB | 353,298 | 1.09 s | 70.5 MB (8.3×) | 1.19 ms (`s`, 29,370 prefix keys) |

Extrapolated at the same ratio: the importer's 16 MiB member cap allows about 130 MB of heap, the
reader's own 64 MiB cap about 530 MB. A table the size of the first pack (65k words) is
affordable as it is; a rime-ice-sized one is not, in a process that also holds the CTC encoder,
tries and dictionaries. The spec's NFR-1 (≤ 5 ms lookup at 500k keys) is met with margin; the
problem is heap, not time. ART object sizes differ somewhat from HotSpot's; the ratio should be
re-read with `dumpsys meminfo` once a pack exists.

### 5.9 Multi-language switching

Mode follows `Config.primary_language`, which already follows layout bindings, so a QWERTY layout
bound to `zh` and another bound to `en` gives a working language toggle without new settings.
The switch itself must end a live session (P1-4b). The controller polls the language on every
key; `ActiveLanguageSync` is where the other components are told about a language change. Secondary-language merging does not
apply while pinyin consumes the letters.

### 5.10 Settings and backup

The PR adds no preference, so backup/restore and the settings registries are untouched. I found no
pack data in the settings backup code (not checked exhaustively), so a restored configuration
that names `zh` without the pack installed would fall back to Latin typing; the language picker
should say why.
Any preference added later (fuzzy pinyin, space behaviour, punctuation width) needs the usual
`Config`/`Defaults`/backup-registry/drift-test set.

### 5.11 Translations

One new string in the PR (`provenance_origin_pinyin`), English only. The port adds two or three
import-failure strings and a pack-state string. All need the 22 locale files (`.claude/skills/translations/SKILL.md`).

### 5.12 Tests

Present: format round-trip and malformed inputs (14), session rules (15), controller against a
mock editor (10), swipe hook (4), import couplings (6). Missing: anything with a real editor or
the real service glue (which is where P0-1 and P1-4 live), blind fields, language switch,
foreign commits, a real pack, the Python writer against the Kotlin reader in CI (the PR ran it
by hand), instrumented tests, swipe quality.

## 6. Pack data plan

### 6.1 What is needed

| Artifact | Content | Notes |
|---|---|---|
| `phrases.bin` | pinyin key → candidates with a global weight | single characters for all valid syllables plus words/phrases |
| `dictionary.bin` (CKDT) | pinyin spellings with frequency, for swipe | ≤ 100,000 entries (`CkdtDictionaryReader.MAX_WORD_COUNT`): take the most frequent keys |
| `NOTICE.txt` + manifest `license`/`attribution`/`source` | per develop's pack attribution rules | `scripts/build_langpack.py` `DATA_SOURCES` / `PACK_SOURCES` rows |

### 6.2 Sources (SPDX id as reported by the GitHub API on 2026-12-18)

| Source | Licence | What it gives | Use |
|---|---|---|---|
| `rime/rime-pinyin-simp` (`pinyin_simp.dict.yaml`, 1.27 MB; as I recall its header, generated from the Android Open Source Project pinyin IME's word list) | Apache-2.0 | about 65k Simplified words with pinyin and frequency | **first Simplified pack**: permissive, small, one file. Vocabulary dates from about 2009 |
| `iDvel/rime-ice` (`cn_dicts/8105.dict.yaml` 116 kB, `base.dict.yaml` 16.6 MB, `ext` 11.9 MB, `tencent` 17.3 MB) | GPL-3.0 | 8,105 standard characters with weights; a large maintained modern word list | **second step** for Simplified quality: `8105` + a frequency-cut of `base`. GPL-3.0 fits a GPL-3.0 pack. Leave `tencent` out until its upstream terms are read |
| `rime/rime-essay` (`essay.txt` 5.9 MB) + `rime/rime-luna-pinyin` | LGPL-3.0 | Traditional-first word frequencies and readings | **Traditional pack** |
| `BYVoid/OpenCC` | Apache-2.0 | Simplified ↔ Traditional phrase conversion tables | build-time conversion and cross-check for the Traditional pack |
| `mozillazg/pinyin-data`, `mozillazg/phrase-pinyin-data` | MIT | character and phrase readings (from Unihan and others) | fill missing readings, heteronym checks |
| CC-CEDICT | CC BY-SA 4.0 | words with readings, both scripts, no frequencies | supplementary only; the repo already handles CC BY-SA attribution for other packs |
| `rspeer/wordfreq` (already a CleverKeys data source, see `DATA_SOURCES` in `build_langpack.py`) | API reports no single id; its data is credited under CC BY-SA 4.0 in the existing packs | Chinese word frequencies without readings | optional re-weighting |
| `libpinyin/libpinyin` data | GPL-3.0 | n-gram model data | not needed for the first cut |

Not usable: vendor cell dictionaries (Sogou, Baidu: proprietary) and, as I recall its terms,
moedict (no derivatives). `gaboolic/rime-frost` (GPL-3.0) and `amzxyz/rime_wanxiang` (CC-BY-4.0) are alternatives
to rime-ice and were not examined.

### 6.3 Size

Synthetic tables in the PR's v1 layout: 8,105 characters + 65,000 words = 1.5 MB; + 400,000
words = 8.0 MB. A v2 layout with an offset index and a weight byte adds about 4 bytes per key.
Both are under the importer's 16 MiB member cap; the whole of rime-ice `base` + `ext` would not be.
The spelling dictionary at 100,000 words is under 2 MB.

### 6.4 Simplified and Traditional

Two packs with the same pinyin keys and different candidate text. Codes must be lowercase and
must not collide after `CtcLanguageSupport.normalize`: with today's code `zh` and `zh-hant` would
both map to `zh` for CTC. Either give CTC the full code for imported packs, or accept that only
the pack installed as `zh` is CTC-served. Decide before building packs; `PublishedPackDataIntegrityTest`
gains a row per pack.

### 6.5 Build pipeline

`scripts/build_pinyin_pack.py` (new): read the chosen sources → normalise readings (the PR's
rules: lowercase, `ü`→`v`, tones dropped, apostrophes kept) → merge weights onto one log scale →
write `phrases.bin` (v2) and the spelling list → call `build_langpack.py` with
`--input-method pinyin --phrases` and the attribution rows. Deterministic output (sorted keys,
fixed manifest key order) as for other packs. The PR's `build_phrase_table.py` is the starting
point for the writer.

## 7. A versus B

Work items, whichever option is taken (✔ = taken from the PR as is, ✎ = PR part reworked,
✚ = new):

| # | Item | From the PR |
|---|---|---|
| 1 | Merge/rebase onto develop, port API drift | ✔ done in the trial merge |
| 2 | Manifest `inputMethod`, import couplings, accessors | ✔ (+ typed failures, strings ×22, member cap, full parse at import) |
| 3 | Phrase table format v2 (global weight, offset index) + Python writer | ✎ writer skeleton and normalisation reused; layout new |
| 4 | Reader over the bytes, no materialisation | ✚ (the 14 format tests' malformed-input cases carry over in shape) |
| 5 | Candidate engine: syllable table, lattice, partial commit, completions by weight | ✎ normalisation and buffer rules reused; assembly new |
| 6 | Composing owner: per-field mode, `onUpdateSelection` ownership and reconciliation, blind-field preedit, field-change rule | ✚ (replaces `PinyinController`) |
| 7 | Key, tap and swipe seams | ✔ seams; ✎ Enter/action rule, N-best swipe, commit guard |
| 8 | Data pipeline and two packs with attribution | ✚ |
| 9 | Pack state in settings (pinyin badge, broken table) | ✚ |
| 10 | Tests: pure, mock with the service glue, instrumented, swipe measurement | ✎ the PR's 49 tests kept where the unit survives; new tiers ✚ |
| 11 | Device matrix (section 9) | ✚ |
| 12 | Spec rewritten as built, wiki language page, issue ledger | ✎ |

| | A: integrate and finish the PR as the contributor's work | B: in-house, reusing the PR's commits |
|---|---|---|
| Difficulty | same 12 items, plus review round-trips for items 3–6 with a contributor who cannot test on a device | same 12 items |
| Who can do items 8 and 11 | maintainer side only (the PR says so) | maintainer side |
| Risk to existing code paths | identical end state. Intermediate risk is higher if the PR is merged before items 4–6: P1-4 loses text for anyone who installs a pinyin pack | the feature stays on a branch until items 3–7 are in |
| Risk to users without a pinyin pack (both) | three call sites run per key/tap/swipe and return false; one manifest stat per field start; one new branch in `onUpdateSelection` (item 6) — that last one is the only change on a hot shared path and needs its own tests | same |
| Maintenance | the format, reader and controller as they are would be maintained and then replaced | one design, documented once |
| Reusable from the PR | — | items 1, 2, 7 nearly whole; skeletons of 3, 5, 10, 12 |
| Contributor relations | merge keeps authorship; but requesting a rewrite of three of four files after three months is a poor experience | their commits stay in history as the base of the branch; follow-up commits state what they build on. If any file is rewritten from scratch but keeps their design (the schema, the seams), a `Co-authored-by` line or a changelog credit is the usual form — maintainer's call, as is anything said on the PR or the issue |
| Calendar | blocked on the contributor's availability | not blocked |

Both options end with the same code. The difference is who drives items 3–6 and whether the PR
is merged before or after them. B is recommended because those items decide whether the feature
works at all, they need the phones and the data that only this side has, and the reusable parts
survive either way.

## 8. Implementation plan (option B)

Branch `feature/pinyin` from `origin/develop`. Each step ends green on its own classes.

**Step 0. Base.** Merge `pr-183` (resolutions as in section 3; the trial commit on
`agent/pinyin-audit` can be reused or redone). Remove the trial-only test from
`CursorSyncEchoSkipTest` or keep it as the failing-first pin for step 4.

**Step 1. Decisions (maintainer, before code).** Pack codes (6.4). Enter rule (P1-10). Space:
commit the top candidate without a trailing space (as the PR). Punctuation: ASCII or full-width
after Hanzi (P2-17). URL/e-mail fields on or off (5.1). First data source (6.2).

**Step 2. Format v2 and reader (pure).**
- `scripts/build_phrase_table.py`: header v2; sorted key index of `u32` offsets; per candidate
  `u16` length, text, `u8` weight on one global log scale; per key the best weight, so a prefix
  run can be ranked without reading candidates.
- `pinyin/PhraseTable.kt` (replaces `CkpyPhraseTable`): validates once (same bounds as today),
  then answers `find(key)`, `prefixRange(prefix)`, `candidates(keyIndex, limit)` from a read-only
  `ByteBuffer`; no per-entry objects; no `Regex` on the lookup path.
- One constant for the size cap, used by the reader, the importer's member-cap `when`
  (`LanguagePackManager.importFromStream`) and `build_langpack.py`.
- Tests: `pinyin.PhraseTableTest` (layout pins, malformed inputs ported from
  `CkpyPhraseTableTest`, a heap bound on a generated 400k table); a Python-writes/Kotlin-reads
  fixture checked in under `src/test/resources`.

**Step 3. Engine (pure).**
- `pinyin/PinyinSyllables.kt`: the valid toneless syllables; `splitPoints(buffer)` honouring `'`.
- `pinyin/PinyinSession.kt`: keep the buffer and normalisation; replace assembly with
  (1) whole-buffer key, (2) best path through the syllable lattice with a prefix-matched last
  piece, (3) leading phrases and leading characters, each candidate carrying how many buffer
  characters it consumes; completions ranked by the key's best weight; limit raised (24).
- `commit(candidate)` returns the remaining buffer (partial commit).
- Tests: `PinyinSessionTest` extended; a golden file of inputs → expected first candidate built
  from the real pack.

**Step 4. Composing owner (mock tier first).**
- `pinyin/PinyinController.kt` rewritten around an explicit mode per field
  (`EDITOR_SPAN`, `KEYBOARD_PREEDIT`, `OFF`) chosen in `onStartInputView` from
  `SuggestionBar.isPasswordField`, the input class and `TerminalUtils.editorKind`.
- `CleverKeysService.onUpdateSelection`: call `controller.onUpdateSelection(...)` first. When
  the update matches the span the controller just wrote, it is owned: skip
  `_inputCoordinator.onCursorMoved` and `onUnownedSelectionUpdate`. When the editor reports no
  composing span, or the caret left it, the controller ends the session without a text operation
  (after `finishComposingText` if a span is still reported) and the update proceeds as today.
- Remove the return-value fallback (P0-2). `onFinishInputView`: forget the session, send nothing
  (P1-6). Language change: end the session through the same path (P1-4b).
- Table cache keyed by pack fingerprint, independent of the field (P1-5, P2-15); scope cancelled
  in `onDestroy` (P2-14).
- `SuggestionBar`: a preedit slot for `KEYBOARD_PREEDIT` (the pinyin shown as the first,
  non-committing entry).
- Tests (mock): the trial test from this audit turned into the pin; a mirror of the service
  glue as in `CursorSyncEchoSkipTest`; caret move, language switch, foreign `commitText`,
  foreign `finishComposingText`, field change, password visit, blind field (assert no
  `setComposingText`, no `deleteSurroundingText`), bar refusal.

**Step 5. Seams.**
- `KeyEventHandler`: keep the three hooks; route `KeyValue.Event.ACTION` through the same rule
  as Enter; skip double-space-to-period while a pinyin language is active.
- `KeyEventReceiverBridge.pinyinHandleText`: use the inline-field predicate.
- `SuggestionHandler.handleSwipePredictionResults`: pass predictions, scores and the commit
  guard; the controller merges candidates over the N best spellings and calls
  `inputCoordinator.resetSwipeData()`.
- Tests: `SuggestionPinyinHookTest` extended; `KeyEventReceiverBridgeDelegationTest` unchanged.

**Step 6. Import and settings.**
- `PackImportFailure`: `UnsupportedInputMethod(value)`, `PhraseTableInvalid`, `PhraseTableOrphan`;
  strings in 22 locales; full parse at import.
- Language list: mark a pinyin pack; show a broken or missing table.
- Tests: `LanguagePackImportTest` (the PR's six, on typed failures), `TranslationFormatParityTest`.

**Step 7. Data.** `scripts/build_pinyin_pack.py`; `DATA_SOURCES`/`PACK_SOURCES` rows; build the
Simplified pack from the chosen source; `PublishedPackDataIntegrityTest` row; then Traditional.

**Step 8. Swipe measurement (this box, no phone).** Synthetic traces for the 5,000 most frequent
spellings through CTC and geometric; record top-1/top-5 of spelling and of Hanzi in
`docs/eval/`. Decide from the numbers whether swipe ships in the first release of the feature or
stays off for pinyin packs.

**Step 9. Instrumented and device.** An instrumented class using the debug IME and a small test
pack (type, pick, Backspace, caret move, field switch); then section 9 on the phones.

**Step 10. Docs.** `docs/specs/pinyin-ime.md` as built; wiki language page (the page currently
says a wordfreq list does not make Chinese typeable); `docs/audit/gh-issue-resolution.md` rows
#177/#183; `memory/todo.md`.

Order: 0 → 1 → 2 → 3 → 4 → 5 → 6 can proceed without data using generated tables; 7 and 8 need
step 2; 9 needs 4–7.

## 9. Device validation matrix

On the release-signed build with the real pack, each on at least two phones (one Pixel, one Saga):

| Area | Cases |
|---|---|
| Ordinary editors | a notes app, an SMS/chat composer, a single-line search field with an action key |
| Browser | Chrome page `<input>`, `<textarea>`, `contenteditable`; the address bar (inline autocomplete interacts with composing text); a WebView app (WebView 124 on API 35 is already a known odd one) |
| Toolkits | a Flutter app text field; a Jetpack Compose text field; one editor with rich spans |
| Blind fields | Termux; RustDesk remote desktop and its terminal; a `TYPE_NULL` field |
| Off fields | password, PIN, number, phone; incognito-flag field (composes, learns nothing) |
| The keyboard's own fields | clipboard search/edit/tag, emoji search, GIF search with pinyin active |
| Mid-run events | caret tap elsewhere; selection then type; Backspace repeat; delete-word gesture; emoji insert; clipboard paste; timestamp/template key; voice start; language/layout switch; rotation; minimise and restore; app switch; split screen |
| Commit rules | space, Enter, action key, punctuation, digits, candidate tap, partial commit |
| Swipe | two-letter syllables, phrases, a swipe followed by taps, a decode that ends after a field switch |
| Resources | first-use table load time; heap with the pack loaded (`dumpsys meminfo`) against the same build with English |

## 10. Not verified

- Nothing was run on a phone. P0-1 is shown at the mock tier with the real `InputCoordinator`
  and `SuggestionHandler` and a mirror of the service glue, not on a device. P0-3 (RustDesk,
  Termux) and P1-4 follow from the platform contract and the code; they were not reproduced.
- CTC and geometric decode quality on pinyin spellings: not measured.
- Whether two-letter syllables are decoded as swipes at all.
- Licences: repository-level SPDX ids only; individual data files, the provenance of
  rime-ice's `tencent` list, and the 2009 AOSP list's exact file were not opened.
- Heap numbers are from the JVM on this box, not ART.
- The full pure, mock and instrumented suites were not run on the trial merge; only the classes
  in section 1.
- Whether the contributor has further unpushed work.
