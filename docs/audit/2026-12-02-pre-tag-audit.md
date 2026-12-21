# Pre-tag audit 2026-12-02: everything since the 2026-11-25 review, and test coverage

Maintainer 2026-12-02: "full fable audit incl test coverage", before the final pre-tag checklist.

Scope: the 332 commits `baa75be8..86e0a19f1` (the 2026-11-25 review, `2026-11-25-pre-tag-review.md`,
ended at `baa75be8`): 268 files under `src/main`, about 16k added and 9k removed lines, plus the
dictionary data pipeline. Five read-only Fable auditors on a detached worktree at `86e0a19f1`, one
per area (prediction and autocorrect; IME service, input and window; clipboard, settings UI and
activities; swipe, backup and dictionary data; test coverage and remediation). Nothing was built or
run by them. Evidence tiers as in the 11-25 review: **traced** (every link read, lines cited),
**plausible** (depends on framework or device behaviour nobody observed). The lead re-read the
cited code for every should-fix item before assigning it.

**Result: no blocker.** Ten should-fix items (below); nine fixed the same day, T1 is the full
instrumented run at the release build. Also done with the fixes: ime P1 (`9c061c11e`), clipui F3
(`240668938`), and three coverage tests (`2d80b4d0d`, `78469b0e5`, the clipboard tests).

## 1. Should fix before the tag

| id | area | finding | tier | owner / status |
|---|---|---|---|---|
| P1 | predict | Completion scoring recomputes each candidate's language (`ContextModel.getContextBoost` → `WordPredictor.ngramLanguageOf`, about 15 allocations and NFD per candidate, up to twice) whenever a secondary is loaded and a previous word exists; `isInCombinedDictionary` and `learnedContextOf` also run per candidate with a constant context. Estimated tens of ms on a first letter (prediction worker). | traced, cost estimated | DONE `e29eded37` (equivalence test; en+fr 41 → 14 ms) |
| P2 | predict | `RomanNumeralWord.matches` accepts one capital + an ordinal suffix: sentence-start typos `Mst`, `Lrd`, `Ver`, `Ith` are never corrected (from `d2668e051`). | traced | DONE `7fa765ee2` |
| P5 | predict | The `AutocorrectMemo` fingerprint holds the languages as an unordered set: swapping primary and secondary with no letter typed can commit the old primary's correction. | plausible | DONE `543a8fda7` |
| D1 | data | Word-origin tables leave common English words untagged in all six lists: the 64-step rank gap excludes `new`, `world`, `love`, `time`, `all` …, and the hunspell/kaikki "native" evidence holds English headwords (fr `to`, `is`, `have`; de `that`, `on`, `are`; es `to`, `is`, `was`). French-only `hvae` + space can still reach English. | data traced, correction plausible | DONE `e9a2d3765` (allowlists + Gemini cross-check; 0 English corrections in 12,814 typos; native reach unchanged) |
| D4 | data | A 1.2.x/1.3.0 backup with clipboard item size 1100–5000 KB now drops the setting silently (`INT_RANGES` 64..1024 since `fda0160ae`); it should clamp. | traced | DONE `e16ecb639` |
| D5 | data | Every 2.0 export writes `pref_german_swiss_spelling=false`, which defeats the de-CH `ss` seeding on restore. | traced | DONE `fa45bd3e0` |
| I1 | ime | With an inline field open (clipboard search, emoji/GIF search, tag entry, the entry editor) the action key, forward Delete (default layout's Backspace swipe), Enter, Tab, Esc, Page keys, and in non-edit modes the arrows, Home/End and space-bar slider reach the app behind the pane. | traced | DONE `1e051eb53` (also macro swipes) |
| I2 | ime | Every IME-window layout pass reads `maximumWindowMetrics.windowInsets` (system_server binder call on API 30+) before the pane-cap early-out (since 2026-11-30). | app side traced, IPC plausible | DONE `0766b3b12` |
| C1 | clipui | Turning History back on no longer records the current clip; with History off every copy is still fetched over Binder (regression from `aae329923`). | traced | DONE `f74527255` |
| C2 | clipui | The on-disk edit draft outlives its row (`clearHistory`, expiry, History off); a sleeping draft whose row is pruned is dropped with no message. | traced | DONE `240668938` (row exempt from count/size limits; expiry and clear delete the draft) |
| T1 | coverage | No full instrumented run covers the tag candidate (last: 1,714 tests at `3bc1f5856`, 19 `src/main` commits since, including the one-key swipe filter and the correction gate). Required by M4 anyway. | traced | DONE 2026-12-02 at `3987b4e1b`: 1,733 run; 2 real failures (stale `ContractionManagerTest`; one-key swipe filter `f7b78bc88` dropped continuous-swipe `I`/`a`, reverted), 13 environmental (landscape phone, timeouts; pass alone) |

## 2. 2.1 (owner: agent unless noted)

Open rows are carried by `memory/todo.md` "2.1 roadmap" 14 (status re-checked 2026-12-03).

- **predict F3, latency:** a space pressed before the worker finished the last letter misses the
  memo and runs the full autocorrect sweep on the main thread (about 25 ms idle, 125–180 ms under
  load, figures from `docs/eval/2026-10-12…`); `AutocorrectMemo` does not de-duplicate in-flight work;
  the comment at `WordPredictor.kt:4660` ("a few thousand words") is wrong at prefix length 0.
- **predict F4:** learned pairs are written under the n-gram's store and read under the context's
  (en+fr `que → voulez` never offered until Auto-Detect switches).
- **predict F6:** a digit ends the word and learns the letters before it (`win10` teaches `win`).
- **predict F7 / data F3:** English and imported packs have no origin table; region-coded packs
  (`pt_BR`) look for `word_origins_pt_BR.tsv`.
- **data F2:** borderline loanwords tagged English (it `planning`, `website`; de `goal`; fr `winner`).
- **ime F3:** multi-character TEXT macros and TIMESTAMP short swipes type into the app behind an
  inline field. DONE with I1 in `1e051eb53` (`IKeyEventHandler.insert_inline_text`); verified
  2026-12-03: `Keyboard2ViewCustomSwipeDispatchTest` covers all five fields (tag, emoji and GIF
  rows added) and goes red when `insert_inline_text` declines.
- **ime F4:** a custom key swipe brackets a locked Ctrl/Alt with UP/DOWN (Flutter unchecked).
- **ime F7 (r49, Saga .130):** with an inline field open, a modifier's own DOWN/UP pair
  (`KeyEventHandler.sendMetaKey`) still reaches the app behind (Chrome saw `Shift` keydown).
  Always a complete pair, so harmless in Chrome; a fix must remember which modifiers the app saw
  go down and still send their UP after the field opens, or the 11-23 Flutter stuck-modifier bug
  returns. DONE 2026-12-03 (`KeyEventHandler.appMetaState`: the app gets a modifier's UP exactly
  when it got its DOWN; a modifier still held when the field closes goes down before the next key;
  `ModifierKeyEventMetaStateTest`, six new cases; `.claude/skills/ime-key-routing/SKILL.md` "Modifiers
  behind an inline field"). Phone PASS 2026-12-03 on Saga .130 in Chrome and RustDesk (r50,
  final pre-tag checklist §1).
- **ime P1:** overlapping posted rotation restarts: DONE `9c061c11e`. **P2:** blocking
  `getTextBeforeCursor` probe on the main thread at hide and rotation.
- **clipui F3:** the editor's trash button deletes by list position: DONE `240668938`. **F5:** Share / process-text on a private entry's selection skip the confirmation;
  **F6:** a refused clipboard file operation is silent and still changes the export policy.
- **coverage:** fixes pinned only by source text (`4c719e707`, `e500fe58a`, the rotation-surviving
  import handlers), one not pinned (`c189b4846`), three pinned only on a device (`bf5d090b4`,
  `82bfb8a40`, `4804f299e`); three GUARDED release-record rows rest only on silently skipping tests
  (lines 534, 848, 1308 at `86e0a19f1`); swipe-data exports still in `lifecycleScope`. Three of the five
  suggested tests are assigned with the fixes (`LanguagePacksChangedTest`, a suggestion-bar teardown
  mock test, a `WordPredictor` secondary-publish race test).
- **11-25 review §4 minors:** about 45 items that `memory/todo.md` did not carry; three sampled are
  still open (GIF paging without `ORDER BY`, two clipboard Toasts, `de_DE_frami` fetched from
  LibreOffice `master`). Owner: 2.1 roadmap item 14 points at that section.

## 3. Coverage numbers (coverage auditor)

- 201 fix/feat commits in the range: 176 pinned by a behavioural pure/mock test, 9 by a source scan
  only, 3 by asset-data tests, 3 instrumented only, 1 not pinned, 9 not applicable. Table:
  session scratch `audit-coverage/fix-test-map.tsv` (not committed).
- Release record 2.0 sections: 465 rows (456 GUARDED); every anchor exists and is in a run list; 372
  behavioural pure/mock, 22 instrumented-only, 62 scan or asset only.
- Tiers: 416 pure and 261 mock classes, no duplicates; five opt-in evals in neither list.
- 11-25 remediation: B1, B2, S1, S3, S7, S8 verified in code; S2 holds except the swipe-data exports.

## 4. Suspicions that turned out fine (one line each)

- Password, REMOTE, terminal, URI and e-mail fields: every learning sink gates on them.
- Stale correction gate after an async load: origins are published before `setLanguage`.
- No native word tagged English in the six origin tables (all 908 tags read).
- Shipped dictionary assets match their scripts (`--check` modes, bin ↔ txt ↔ pack equality).
- Raw preference reads in `Config.migrate`: internal keys, never imported.
- D5: no History delete touches Android's clipboard; a deleted clip is not re-added.
- Edit saved to the wrong row: Save is keyed on the opened text and tab; ids are AUTOINCREMENT.
- Private drafts never reach disk; release logs carry no typed or clip text.
- CI lint traps (NewApi seams, `produceState`, slider steps): none in new code.
