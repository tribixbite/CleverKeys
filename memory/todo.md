# Current work queue

Updated: 2026-12-28. Push state: read `git status -sb` (a hash written here went stale twice).
Pushes to origin/main are authorized (2026-10-07) and in use; tag, version
bump, release, publish and GitHub posts still need explicit authorization. Reference state and
rules: [HANDOFF.md](HANDOFF.md). Release readiness, item by item:
[`docs/audit/2026-10-31-v2.0-release-readiness.md`](../docs/audit/2026-10-31-v2.0-release-readiness.md)
(§5 "Before tagging" and its "Resolved" section).
Campaign plan: [`docs/plans/2026-08-30-full-backlog-campaign.md`](../docs/plans/2026-08-30-full-backlog-campaign.md).
Issue tracker: [`docs/audit/gh-issue-resolution.md`](../docs/audit/gh-issue-resolution.md).

This file is the only authoritative task list, and it holds open items only: one to three lines
each, with an owner, a status and a link to the full dated text. Evidence and narrative live in
`docs/history/`:

| What | Where |
|---|---|
| "Open now" full text before the 2026-12-03 prune (status paragraph, decisions D1–D7, items 8/10/12/13c/20/33, 2.1 rows 2/8/9) | [`todo-open-now-2026-12-03.md`](../docs/history/todo-open-now-2026-12-03.md) |
| Status blocks 2026-12-01 → 12-02 (r45–r49, T1, decisions D1–D7 full text) | [`todo-status-2026-12-01-to-12-02.md`](../docs/history/todo-status-2026-12-01-to-12-02.md) |
| Status blocks 2026-10-31 → 12-01 (device rounds through r44, audits, decisions) | [`todo-status-2026-10-31-to-12-01.md`](../docs/history/todo-status-2026-10-31-to-12-01.md) |
| Items 1–42, full text as of 2026-12-01 | [`todo-open-now-items-2026-12-01.md`](../docs/history/todo-open-now-items-2026-12-01.md) |
| Items, full text as of 2026-11-14; item 34's round logs | [`todo-open-now-items-2026-11-14.md`](../docs/history/todo-open-now-items-2026-11-14.md), [`todo-item-34-scene-rounds.md`](../docs/history/todo-item-34-scene-rounds.md) |
| Dated sections 2026-09-27 → 10-17 | [`todo-archive-2026-09-to-10.md`](../docs/history/todo-archive-2026-09-to-10.md) |

Split 2026-12-01 (nothing deleted; the 2026-11-14 split worked the same way). A reference
elsewhere to `memory/todo.md` "Status <date>" now means the block of that name in the first file;
"Open now N" and "item N" still mean the numbered items below. When a round ends, add its dated
block to a history file and change only the affected lines here.

Owners: **device** = needs a test phone · **maintainer** = the maintainer's hands or decision ·
**agent** = doable from this box · **RTX** = needs the ML training box.

## Open now

**Done 2026-12-28: 45 GitHub issues solved by v2.0.0 closed** with comments the maintainer approved word for
word; 34 stay open. List and reasons: [`gh-issue-resolution.md`](../docs/audit/gh-issue-resolution.md), first section.
Waiting for the maintainer: close or keep #31 #209 #152 #184 #194 #199 #70. Any further comment or close needs
its exact words approved first (very short, in the maintainer's style). Agent, left over: rebuild the GIF packs
(#149; uploading needs a yes), Urik in the README comparison (#111).

**2.0.0 regression, fixed on `develop`, waits for the maintainer's yes to a 2.0.1:** GIF packs over 20,000 files
are refused (10 of the 21 published, #152). Limit now 200,000; checked with the real 130k pack on the Saga.
**2.0.1 on hold (maintainer, 2026-12-28); ask before ANY push.** Instead: 14 packs of at most 20,000 files, cut by
`tools/gif_pipeline/split_thumb_packs.py`, all imported into the published 2.0.0 on the Saga (4 s for the largest,
130,010 GIFs in all, shared GIFs survive removing one pack). Uploaded with the maintainer's yes 2026-12-28; the nine
oversized files are deleted and the page text updated. `thumbs-all-130k` stays, marked as not for 2.0.0. If a 2.0.1 comes, its page repeats the full v2 notes.
2026-12-28: replies posted on #31 #70 #184 #209 (closed) and #194 (open: expand while selecting); 30 issues open.
The maintainer sets the repo description themself. The three throwaway branches are deleted (2026-12-28).
**GIF import and search, on `develop` 2026-12-28 (not pushed until the maintainer says so):** several packs at
once, a question before a preview-only pack, sendable GIFs first in search, no more "0 GIFs". Checked on the Saga
(four files at once, cancel, agree, already installed, panel search). The new string was not read by native speakers.
**GIF packs move to [CleverKeys-Aux](https://github.com/tribixbite/CleverKeys-Aux)** (maintainer, 2026-12-29): all 27 files as
pre-release `gif-packs`, copied byte for byte. The app link on `develop` points there. Next, each with its own yes: replace
the text of the old `CleverKeys-GIF` page with a pointer and delete its files. Keep that page and tag: 2.0.0 and older open it.
Not before the next release (maintainer, 2026-12-29). The maintainer connected the SSD with the original GIF files that day, to
rebuild the packs with proper metadata. **Rebuilt 2026-12-30** from a USB drive with the pipeline's own records: all 26 packs, pictures
byte for byte the same, by `tools/gif_pipeline/repair_packs.py`. Real sizes (all were 200x200), durations for the Discord packs, search
words without the dead IDs, categories by whole words (no match = no category; most were "Funny" by default), and the original-case Giphy
ID of all 130,010 thumbnails, so they can be sent as links (#149). Manifest version 2, same pack ids: an installed pack is updated by
importing it again and choosing to replace it. NOT uploaded: that needs a yes. Sources and records: `~/.cache/cleverkeys-gifsrc/` (never commit).
`gifs_v2.db.gz` was not rebuilt.
**Swipe fails when the layout's language is only the SECONDARY one** (#31 and discussion #9, 2026-12-30). Published 2.0.0, Saga
.83, Russian pack imported, ЙЦУКЕН layout set to "Follow Multi-Language settings": with Russian as secondary, typing predicts Russian but
every swipe says "No word found for that swipe"; with Russian as primary, or the layout's own language set to Russian, 6 of 6
words were right. Swipe reads only the dictionary's current (primary) language. Importing a pack changes no language setting
either. Fixed on `develop` (2026-12-30, `SwipeLanguageChoice`): on a layout the primary is not written in, swipes decode in the secondary.
Not on a phone yet. Left: a swiped word's correction offer and dictionary add are filed under the primary, as for tapped secondary words.
**Decision for the maintainer: the hosted GIF packs.** No licence was found for the GIFs in them:
[`2026-12-28-gif-sources.md`](../docs/research/2026-12-28-gif-sources.md). Proposed: a Noto animated emoji pack and
importing one's own GIFs next, then take the current packs down; limit `make_pack.py` to local files. The original
collection is on the maintainer's USB drive (62 GB Giphy originals for 37,913 of the GIFs, 12 GB Discord originals).
F-Droid 2026-12-28 14:39 UTC: still 1.5.0, its metadata not updated yet (last touched 12-11).

**Status 2026-12-27: v2.0.0 PUBLISHED** (tag on `80238f967`, release run 52209454020, approved by the maintainer).
Checked: three APKs carry the release certificate and versionCodes 200001-200003, their contents equal the dry run's,
the page holds the full notes. From here `main` = release branch, `develop` = work. Open, agent: after 24-48 h check
that F-Droid built 2.0.0 (suggested code was 105003 on 12-27), then re-sync `metadata/fdroid/`.

**Status 2026-12-25: audit remediation, then rc.4** (maintainer: "finish everything, all 126 items,
then prep rc.4"). Work list: [plan](../docs/plans/2026-12-24-v2.0-audit-remediation-plan.md) (ticked =
done, with commit), from the [audit](../docs/audit/2026-12-24-v2.0-full-audit.md). The 41 pre-tag items
(Phase A) are on `main`, with the third translation read and the nightly API 37.2 run. **rc.4 takes all
of `develop`** (maintainer, 2026-12-24): the other 85 items, English and German swipes ranked by the
previous word, the same for English autocorrect, and 269 newer English words. State before rc.4:
- **done, device** (2026-12-25, signed build of `e4ab145a9`; Saga, Pixel 8 Pro, and dictation on the Pixel 11 Pro): no
  app failure, no crash. Passed: smoke, keyboard above the navigation bar on the first show after an install and after
  hidden rotations (the Saga's window again started 126 px short and was laid out again by itself), landscape emoji
  pane, first emoji search, the bar for a message with predictions and swipe typing off, M-22, L-5, M-3 (gesture
  navigation), swipe ranking by the previous word. Dictation: permission prompt, stop and cancel (never two recorders),
  field, password field and pane changes type nothing in the new place (H-24, H-25), music in Chrome pauses and resumes (L-15).
- **device, NOT checked**: the minimized button beside a 3-button side bar (M-3), the message over autofill chips,
  motion of animated scenes (L-23, previews draw), a fresh import of the voice packs and the tiny pack (M-23; the
  installed small pack loads), the app's own "Microphone access is blocked" dialog (H-26), Spotify and a phone call
  (L-15), pinned paste with a secure lock (M-52), GIF tiles on the phones.
- **open, minor**: a GIF tile (80 dp) still does not fit whole in the lowest landscape pane: about
  51 dp of it shows, 23 dp with the page bar.
- **done**: before the first unlock (H-6), 2026-12-24, API 34 emulator restarted with a PIN set (runs
  51721639752, 51722369611): rc.3 crashes opening Settings, the new build's screens cannot be opened until
  the unlock and open after it; CleverKeys stays the default keyboard and comes back. Not covered: typing
  a password on the lock screen before the first unlock.
- **done, agent** (2026-12-25): every gap of the [verification report](../docs/audit/2026-12-25-v2.0-remediation-verification.md)
  (its "Resolution" table names the commits), the Termux presets removed (H-29), GIF category names translated (H-28), and
  imports ask before adding keys that start other apps (H-2, maintainer's decision), headless imports included.
- **rc.4**: published 2026-12-26 from `e67523cd7` (run 51880181641; pre-release, v1.5.0 stays latest; arm64 APK checksum and
  signer checked). **Done, device** (2026-12-26, published APK; Saga, Note10+, Pixel 8 Pro, Pixel 11 Pro): no app crash or
  ANR; languages, contractions, clipboard, backup and restore with and without a password, the question about keys that
  start other apps, emoji, GIF (Saga), rotations, themes, fields. Dictation (Pixel 11 Pro): permission
  prompt, stop, cancel, field, password and pane changes, letter while listening, Chrome audio pauses and resumes; the log line
  "callback not registered" is gone. Not checked: Spotify, a phone call, the app's own "access is blocked" dialog.
- **Open for 2.0.1, from the pre-tag audit** ([report](../docs/audit/2026-12-27-v2.0-pre-tag-audit.md) §2, §3, §6; all shipped in v2.0.0, none fixed; owner agent, each needs a failing test first):
  **FIXED on `develop` 2026-12-29 (local, push needs a yes): 2.1-2.6, 3.1-3.8, 3.10 and four §6 items** (unused dependencies with
  the lock file, Bun 1.5.0 pinned, `AGENTS.md`); the #152 fix `dc526771c` is pushed, both CI runs green.
  **Left as they are:** 3.9 (1.5.0 stored word pairs without a language; giving them to whichever language loads first is the bug
  L10 fixed, so they stay with English); 3.11 (2.0.0 shipped the new Greek entry: changing it back unticks it for whoever ticked it since).
  Known limit of 3.4: a pack that brings an animation another pack's GIF lacks still adds it, since the published thumbnail and
  full packs work together that way; a foreign pack with the same number could so attach its animation to another pack's picture.
  re-read in the `v2.0.0` tag on 2026-12-29: 3.1 Backspace after a swipe deletes the swiped word instead of a selection (`handleBackspaceUndoSwipe`, also in 1.5.0);
  3.2 a failed JSON parse of a clipboard import logs the exception, whose message quotes the input (`BackupRestoreManager.kt:1822, 1884`);
  3.4 a new GIF pack overwrites another pack's image files (copy by numeric id, `GifAssetManager.kt:181`); 3.6 the password's length is logged (`SuggestionBar.kt:1933`).
  Not re-read in the tag (carried from the report as written): 2.1 timestamp key prints nothing when java.time accepts a pattern it cannot print; 2.2 undo offer dropped when the editor answers `""`;
  2.3 the bar keeps `teh | the` after Backspace with a tap that does nothing; 2.4 the pack prompt's delay is not restarted on resume; 2.5 the import question shows 30 intents and no target type;
  3.3 a shared language pack with a bundled code gets no "replaces" warning; 3.5 emoji use counts recorded in password and incognito fields and included in Auto Backup;
  3.7 importers inflate skipped ZIP entries uncounted; 3.8-3.11 the small 1.5.0 upgrade items. Repo health (§6): unused dependencies, `bun-version: latest`, `AGENTS.md:55`.
  The audit missed the 20,000-file GIF pack limit (#152): it read code against code, not against the published packs.
- **Pre-tag audit 2026-12-27** of `main` `3714ec9b8`: [report](../docs/audit/2026-12-27-v2.0-pre-tag-audit.md). No blocker.
  **Its items 1.1-1.4 are FIXED (2026-12-27, maintainer's yes): emoji key, Greek/Math, space-bar switches, store text; the GitHub body is now `docs/release-notes/v2.0.0.md`. F-Droid lint, source and APK scans clean and two rehearsals byte-identical at `6aa69dda0`; rehearsal on `113ba4924` (final notes, audited docs) green: dry run 52141816186.**
  **README, store text, banners and site landing refocused (2026-12-27, maintainer's request):** swipe is one optional part, not the headline; feature table
  rechecked against each project's sources; eight 2.0 store screenshots (raw captures: rooted Saga, debug app, made-up text); release notes and the in-app changelog
  lead with typing, clipboard and keys. v1.5.0's published APK did log typed words (11 ungated strings in its dex, none in the 2.0 dry-run APK).
  Open for the maintainer: the GitHub repository description still leads with other features (proposed text in the chat); the tag.
- **Docs audit 2026-12-27 (README, wiki, specs, site against the 2.0 code): corrected, `6484c1cfd`.** Left for after 2.0, no behaviour bug among them:
  - browsers are in `Defaults.PASSWORD_MANAGER_PACKAGES`: harmless today (the foreground app is rarely visible without usage access), but where it is visible every copy from Chrome, Edge or Firefox is skipped; decide whether they belong there;
  - `advanced_swipe_debug_log_desc` still says "requires logcat" (string + translations); Character Match Threshold: slider 0.5-0.9, validation to 1.0;
  - stale comments: `CtcScriptSupport.kt:322` (Ukrainian), `CustomThemePrefPolicy.kt:31`, `ShortSwipeMapping.kt:42` ("143+"), manifest "minSdk 21", `LanguagePackManager.kt:28`; dead: `Pointers.TRACKPOINT_MOVEMENT_THRESHOLD`, layout attribute `anticircle`, unused old copy `srcs/layouts/`;
  - ADR-004 (coroutines) does not describe the prediction path, which uses executors: mark superseded?
  - not checked: figures from CleverKeys-ML, dated benchmark tables, silent-mode and touch-feedback statements in the haptics pages, Android settings paths in troubleshooting; the long specs were checked by identifier, limit and label, not sentence by sentence.
  Original list, before the tag (its section 1): the emoji key puts a password's last word into the emoji search box in clear
  (old, also in 1.5.0); the Greek/Math key leaves the ?123 pane on upgrade and its tick is dropped from backups; space-bar layout
  switching is lost where 1.5.0 stored `false`; store text says "100+" layouts and "Sub-100ms" against 92 files and the README;
  which `develop` fixes go into 2.0.0 (none fixes a 1.5.0 regression). **agent**, after the decision: its sections 2 and 3
  (Backspace after a swipe ignores a selection, JSON parse failures log the input, the timestamp fallback, pack prompt and GIF
  file overwrite). Not run: the `-PgeoFull=true` replay measurements.
- **No rc.5; the v2.0.0 tag waits for the maintainer's own test and explicit word** (2026-12-26). Four fixes found on
  published rc.4 are on `main` (`f000fe3e4`; CI, instrumented and dry run 51948981877 green). Full round of that build on
  the four phones: no crash; it found five more, fixed on `develop` (`4787415ab`, `ddf4eccc3`): undo pair and next words
  kept in a new field, a letter within 0.1 s of a deleted selection, fast typing over a selection damaging text, the
  minimized bar dead after a rotation, a headless export without the app's folder. Recheck of `43b1a71d6` on the four phones
  (CI, API 34 and 51969024850 for 35/36/37.2 green): all held except the bar on the Note10+; it also found that the undo tap
  deletes other text when something is selected. Fixed in `390bebc6b`; its recheck: the bar is right 10 of 10, the undo tap still
  replaced the word after a moved caret, fixed in `211b7e8f0` (the offer now leaves the bar) and, for a tap within ~50 ms, `d07ce8630`. Build sent.
  Approved for `main` and fast-forwarded there 2026-12-26 (`3714ec9b8`, app code last changed in `bb2bc65d2`): CI 52031386802, API 34
  52031386742, dry run 52031385416 green; API 35/36/37.2 52031423519 green on the second attempt (two test races, next item).
  **maintainer:** test the build, then say when to tag.
- Two test races from that run, fixed on `develop` only (tests, no app change). `ClipboardLongEntryEditTest.aSuspendedEditResumes…`: a very
  fast read of the empty test table lands inside `setTab`, before the test can cancel it, and ends the draft (the app's read holds the row);
  forced: old fails, new passes on API 35 and 37.2. `MultiLanguageSectionComposeTest.aPackCardShows…`: `Espresso.pressBack` before the top
  dialog has focus picks the activity and waits 10 s on it; API 37.2 old 4 of 20 failed, new 0 of 20 (API 35: 0 of 20 both). Proof 52037566819,
  throwaway branch `agent/flaky-proof`.
- **Tablet and Android 9 round of `bb2bc65d2`** (2026-12-26/27, no crash or ANR): Tab S11 (SM-X730, API 37) hand round, upgrade from the
  2026-11-15 build with settings kept, full suite at `b89eb2116` OK (1840 tests, 6 skipped themselves, 22 memory budgets ok); Galaxy S8+
  (SM-G955U, API 28) hand round; Tab S6 Lite (SM-P613, API 34) hand round, both orientations. Voice engine with the recorded clip, tiny English pack: OK (6) on both, 1 word error
  in 31; 11.1 s of speech took 1.4 s on the S11 and 8.0 s on the S8+. **device:** spoken dictation on these three, daytime.
- **Fixed on `develop`, checked by hand 2026-12-27** (app code `0a9f12f57`, signed test build sha256 `aebc6741…b6d7`; S11, S6 Lite, S8+ all pass, no crash or ANR):
  bar words whole at large fonts `082c5626f`; emoji cells after a search `0a9f12f57` (the first try `b7fb831cb` emptied most cells on every version: never hand
  out a build between the two); left screen margin `1547914cc`; minimized bar and button after a split-screen turn `e0a70e730` (S6 Lite 46 of 46);
  dialogs whole on Android 9 `6f2429a6b`; Extra Keys results above the keyboard `b04ddc8ae`.
- **S8+ speed, `bb2bc65d2` then `0a9f12f57`** (median ms): tap to screen 84 / 81, tap to field 30 / 27, swipe to field 99 / 96, warm show first pixels
  229 / 219.5, cold show 702 / 644 (n=10 / 5), first swipe right after a cold start 1426 / 1434. No change beyond run-to-run spread.
- **open, for 2.0.1** (that round): first swipe after a cold start waits about 1.4 s on the S8+ (engine still loading); about 30 fps while swiping there;
  "copy to system clipboard?" and private-share dialogs are light (`ClipboardHistoryView`, bare context); wide kaomoji cut at the cell edge (13 of 119 on the
  S6 Lite); emoji grid can rest 17-19 px low after a fling to the top; Backspace in the emoji pane with an empty search does nothing; the number pad returns
  to letters on a turn; Extra Keys in landscape needs one scroll to the results; the left margin counts for the first key at any width; full keyboard with
  equal heights in split screen on Android 14 not retested; filter dialog 47 px above the keyboard window after some turns on Android 9 (title whole);
  keyboard one navigation bar too tall in portrait split screen on Android 9 (`Keyboard2View.onMeasure`); German swipe `wasser` gives "War", English+German
  `mädchen` "Maven"; the bar is empty after a turn while it shows an undo pair or swipe alternatives; white navigation icons on a white bar with the
  floating button (Android 9).
- Full run 52086903013 (`68e7f33a8`, API 35/36/37.2): 5 failures in 4 of 12 shards, API 34 green. Two were tests, fixed in `82d5c56a4`: the clipboard selection test
  selected while the list was reloading (selecting does nothing then), the extra-keys test looked for a row while the window was shrinking for the
  keyboard (new with `adjustResize`). **watch:** `ProcessTextResultInstrumentedTest` on 37.2, 2 tests: the system chooser started the Google app as the only
  target, our test target was not offered; `SettingsThemeInsets…` "a status bar to keep clear of" on 37.2 (second time, see below).
- Nightly API 35/36 failures were a test that left the screen locked in landscape (`user_rotation` restored with the launcher
  in front); fixed in `8ee8c2183`, run 51959996011 green on both.
- Label dialog test on API 35 (`CommandPaletteStateRestorationTest.aCommandWithAnIconKeepsItWhenTheLabelStepIsConfirmedUntouched`,
  "pending measure/layout" at Confirm): explained, test fixed. The dialog's Compose root can keep that flag until the next touch while
  the dialog is drawn, focused and answers taps; only the test rule waits for it. Probe, 40 runs each: `43b1a71d6` 10 stuck (52014186915),
  `bb2bc65d2` 12 stuck (52014194048), a real tap confirmed in all 22, so not from the undo/bar fixes. The test now taps the screen:
  46 of 46 (run of `6278a32e6`, 20 with a forced switch to our keyboard, which came up before the end in 11). An earlier version had 1 unanswered tap in 42 (52017963485,
  our keyboard starting for the first time as the dialog opened); a moved dialog is likely, not proven, and it did not recur. **watch.**
- API 35 `SettingsThemeInsetsInstrumentedTest.settingsStayClearOfTheBarsAndTheKeyboard` failed once ("a status bar to keep clear of",
  51998914932), passed on the rerun. **watch.**
- **open, minor** (this round, not fixed): Note10+: a bar minimized in portrait shows an empty 126 px strip under it in landscape; a letter within ~60 ms of a deletion misses its automatic capital; with Shift locked Ctrl+A goes out as Ctrl+Shift+A; the bar is empty after a hide and
  show until the next key; the language key and a swipe without a word use up the automatic capital in an empty field; timestamp dialog button and
  names cut or broken; wide kaomoji cut in emoji search; the headless actions refuse `content://` and typed file URIs.
- **open, minor** (same test): a machine-drawn swipe of `hello` at a sentence start gives "Help" on the Note10+ and Pixel 11 Pro
  ("Hello" second; right on the Pixel 8 Pro), not compared with rc.3; with two languages on, swipes of the second one mostly
  come second (documented ranking); Undo drops a locked Shift in the app's own test field (web fields keep it); in landscape
  the start screen's test field is under the keyboard; the Short Swipe screen breaks words at large font sizes. Not checked:
  GIF on the other phones, swipes with a non-Latin language pack.
- **Hand test 2026-12-27** (agent, by hand; `0a9f12f57`): dictation with the tiny pack on Tab S11 (Android 17), Tab S6 Lite (14) and
  S8+ (9), first run on the Tab S11, languages, layouts, copy/paste, panes and rotation on the Pixel 11 Pro (17): no crash. Fixed in
  `4ddd56ff0`: suggestion scores came with "Swipe Debug Log" (maintainer report); checked on the Pixel with the debug log on.
  On `main` since `6aa69dda0` (maintainer's yes, 2026-12-27; build under test: final7, sha256 `16da6755…c036`).
- **open for 2.0.1** (hand test): German on Neo 2 / Bone: `schön` swiped over its own ö key gives "Schon" (second: "Schön"), every time,
  because the ö column is folded into o and the more frequent spelling leads; a stroke that reached the ö key should prefer it. Bone: `wie` -> "We",
  `grüße` -> "Gast", 3 of 3 (24/25 words right on Neo 2, 22/25 on Bone, 10/10 on QWERTY). Swiped or typed German nouns stay lower case.
  Typed `gruesse` -> "fresse", `schoen` -> "schon"; `moechte`, `fuer` stay (ae/oe/ue spellings are not known).
  English + Spanish: a swiped Spanish word is always second (`hola` -> "Holds", `gracias` -> "Gravitas"), since the rank merge puts the
  main language's best word first whatever its score (`CtcRankMerger`); consider comparing scores. With English second, typed
  `manana`, `deja`, `jai` are not corrected (right without a second language).
  Dictating in front of existing text adds no space ("effect.by"). Emoji search `rocket` lists three astronauts before the rocket.
  The bar keeps the old word's suggestions while another word is selected. Straight machine strokes for `good`/`hello` give "God"/"Help";
  strokes with a small loop on the double letter give the right word (5 of 6, 4 of 4): draw test swipes that way.
- **maintainer**, not blocking: digits in timestamp short swipes for Arabic, Persian, Bangla and similar languages (now 0-9 as
  in timestamp keys; they were native); a rebuilt Greek pack (H-16; the app already corrects the published one); Termux's
  RUN_COMMAND permission, if the presets should come back (`IntentDefinition.TERMUX_PRESETS`).
- **open, minor**: the strings added 2026-12-25 (GIF categories, import question, Termux refusal; 21 languages) were not read by a
  native speaker; a first CTC swipe still cancels and restarts its own warm-up; not seen on a phone yet: the import question, the
  per-key dialog's letters around the key, the Settings header fix, "callback not registered" gone from the log.
- **maintainer** (develop, M-62): limit GitHub's `release` environment to `main` and `v*` tags.

**Status 2026-12-06.** v2.0.0 is code-complete and NOT tagged (versionCode 20000). What was
verified at the candidate, the tag steps and the accepted gaps are one page:
[`docs/audit/2026-12-03-final-pre-tag-checklist.md`](../docs/audit/2026-12-03-final-pre-tag-checklist.md)
(test totals in its §5; quote them from there or from the CI run, never from memory). The
release freeze of 2026-12-02 ([audit](../docs/audit/2026-12-02-repo-health-audit.md#release-freeze-maintainer-2026-12-02))
was lifted by the maintainer on 2026-12-04 ("we can unfreeze"): fixes land on main again with a
fail-first test and green CI. Agreed plan (2026-12-04): refreeze at the RC1 commit. Before it:
the rolling `dev` release (`7e36c3aa2`, done) and per-app language (`63dec0e60`, done); then the
full sequence, RC1 (`gh workflow run release.yml --ref main -f mode=release-candidate -f rc=1`,
a publish: needs the maintainer's go), M1 soak on it, blocker fixes only, tag from the soaked RC.
**RC1 published 2026-12-05** (maintainer's go): GitHub pre-release `v2.0.0-rc.1` at `00d738c41`
(release run 47578415267: test, security, emulator gate, build, sign, publish all green; versionName
2.0.0-rc.1, versionCode 200002, same signing cert as v1.5.0 (SHA-256 3c70de88…); `/releases/latest`
is still v1.5.0, so F-Droid ignores it; the notes carry the Obtainium RC link). **Main is frozen
again at the RC1 commit**: blocker fixes only (each with a fail-first test and green CI), then M1 on
RC1 (or an RC2 holding only blocker fixes), tag from the soaked RC.

**2026-12-14 maintainer:** merge develop into main BEFORE the tag (RC1 had no soak or feedback);
main fast-forwarded to develop `bdddb65c9`; next RC2 from main, then tag from it. CHANGELOG and
RELEASE_RECORD fold in the develop work (`00d738c41..bdddb65c9`). After the tag: main = release
branch, develop = work again.

**RC2 published 2026-12-14** (maintainer's go): pre-release `v2.0.0-rc.2` at `10384ec9a` (release run
49368235357, all jobs green after the whitespace fix `10384ec9a`; the first dispatch failed the
`git diff --check v1.5.0..HEAD` preflight). arm64 APK sha256 `0666e5b1…`, signer 3c70de88… (checked);
installed over RC1 on the maintainer's phone (data kept, IME read back). M1 soak now runs on RC2.
- Release workflows split (`a5c4838ae`, maintainer asked): `release.yml` = tag push only (plus
  `workflow_call`), `release-candidate.yml` (`gh workflow run release-candidate.yml --ref main -f rc=N`),
  `release-dry-run.yml`. First dry run through the new path green (run 49438700238 at `a5c4838ae`).
- The 3 red "simulated" annotations on passing test jobs were two tests' deliberate escaped Error
  printed by the JVM default handler (GitHub's Java matcher); `testsupport.UncaughtErrorRecorder`
  (`e63bc4bcc`). Left: Node 20 / setup-java v4 deprecation warnings = 9 action major bumps
  across ~17 workflows, after the tag (with H17).
- Tab S11 full suite (API 37, develop app code `bdddb65c9`, run `SM-X730-192.168.0.68-20261214-1339`):
  1782/1783 in 50 min, memory budgets ok, 9 rotation tests skipped (landscape start). One flake:
  `BackupPasswordUiStateTest` "component is not displayed" after `performScrollTo()` in landscape;
  rerun 1 fail (another method) then 3/3 OK. Fixed on develop 2026-12-16 (`10c5c85b3`): the test
  waits for the IME inset to hide, then retries scroll-and-assert. Rerun on the tablet 2026-12-20
  (APKs at `aa5c83e18`): 5 consecutive runs, 3/3 OK each (15/15), every setting read back identical.
  Same-minute runs sharing one run dir: fixed (`353a0a848`, `new_run_dir` takes `-2`, `-3`).
- Flick sessions: Note10+ done (`docs/eval/2026-12-14-flick-recording-note10plus.md`, no N block on
  QWERTY US). An N-block session needs the QWERTY (SwiftKey-style) LAYOUT active when the session
  starts (Layouts → Add → Predefined: unsorted, ~row 77, after "Julow QWERTY (US)" and "QWERTY
  (Samsung-style)"; `latn_qwerty_us_swiftkey_style`; the SwiftKey look alone adds no subkeys; its corner hints show only with Appearance →
  "Show gesture hints on familiar looks").
- FAQ clipboard string: corrected on develop 2026-12-16 (`3ad3947c5`, 22 locales, see below);
  RC2/main still has the false text.

**2026-12-16 (agent, develop `3ad3947c5`, CI 49757433580 + instrumented 49757433624 green):**
- #156 Share gap: the text toolbar's Share on a PRIVATE entry being edited now asks first
  ("Share private text?"), like Cut and Copy; ordinary entries keep the platform's Share.
  `ClipboardEditCutFollowTest` (8). 3 new strings in 22 locales: the 21 translations are machine
  (Opus), not native-reviewed (M2).
- Not on main: RC2 lacks this fix and the FAQ string. RC3, or carry them into the tag with the
  develop → main merge: maintainer.
- December-build full suites at develop `8e3c50461`, API 37, both OK (1783 tests), only the 2 opt-in
  skips, memory budgets ok, settings read back identical, IN rows written:
  Pixel 11 Pro (`Pixel_11_Pro-192.168.0.168-20261216-0350`, 46 min; 0 "Unable to stat ashmem",
  so the boot_id/ashmem fault is gone after its reboot, the 8 large-row clipboard tests pass) and
  Pixel 8 Pro GrapheneOS (`Pixel_8_Pro-192.168.0.196-20261216-0318`, 150 min).
- Pixel 11 Pro after its system update (CP4A.261205.008.B2, API 37), develop `0dd9361a6` (Minecraft
  resize fix + GH #211): full device suite OK (1783 tests), 64 min, only the opt-in and voice-pack
  skips, memory budgets ok, settings read back identical, IN row written
  (`Pixel_11_Pro-192.168.0.168-20261219-1512`). CI and instrumented CI on `0dd9361a6`: success.

**2026-12-18 (agent):** dead `GESTURE` modifier removed (`d5af9a56d`). Two Fable audits:
- `docs/audit/2026-12-18-develop-change-audit.md` (range `e2a233a6d..d5af9a56d`): no high, three
  medium. Fixed on develop (`ee6ccd7ea..7ecae80cd`): key repeat survives a small drift and stops
  on a deliberate slide (1); memory-suite exits non-zero on abort (2); script test green and run
  by CI's new "Device script tests" job (3); bar messages end on typing (5); one touch clock (6);
  queued swipes keep their own trace (7); bad setting reads refused before any write, both
  suites (8); stale swipes acknowledge (9); infinite budgets rejected; release comment corrected.
  Open: (4) the `release` environment's deployment branch/tag policy (`main`, `v*`) is a
  maintainer setting; (10) the release-candidate and tag paths have not run since the split.
  Device check owed for (1) and (5) on a phone. CI green at `87c93c83a` (all jobs incl. the new
  "Device script tests"); instrumented green at `7ecae80cd`. Also 2026-12-19: site/bun.lock vite
  CVE-2026-140097 (CRITICAL) fixed on develop (`87c93c83a`); main/RC2 still carries vite 7.3.7, so
  main's security gate (CI, release dry run) fails until the fix is merged there (maintainer). #156: text-classifier actions,
  PROCESS_TEXT items and drag-out of a private entry's selection now guarded (`7f93675ba`,
  `ClipboardEditField.guardsPrivateText`; mock tests 17/17, 5 red without the fix; instrumented
  `ClipboardPrivateTextGuardFieldTest` OK on Pixel 11 Pro and Note10+). Still a HUMAN check owed on
  a phone: the toolbar + overflow on a private entry show no Translate/search/Call/Open, a long
  press inside the selection starts no drag; an ordinary entry keeps them. Not covered:
  accessibility services' process-text actions.
- `docs/audit/2026-12-18-pinyin-pr183-integration-audit.md` (#177/#183, maintainer decision):
  recommends in-house with reuse (keep the PR's pack schema, seams and tests; rewrite the
  controller, CKPY format and candidate engine), develop-only, not 2.0. Trial merge on
  `agent/pinyin-audit` (`681d53b2c`): 11 files conflict, compiles after ports. P0s: candidate bar
  cleared by the cursor-sync echo (mock repro), committed-text fallback can never fire (IC results
  are IPC success), composing region in blind/terminal fields. No pack data yet.

**2026-12-20 (agent, develop `aa5c83e18`):**
- Opt-in and skipped tests run on Pixel 11 Pro (API 37, test APK with -PtestModels): OK (20) —
  voice input/release/benchmark (tiny en: 14/353 word errors, median 139 ms, load 166 ms), the
  look showcase, `CtcOnnxLatencyBenchmarkTest` (ch128 XNNPACK p50 1.17 ms; decode path TOTAL p50
  29 ms), the Chrome diagnostic (flags and debug-app cleared after). `device-suite.sh --arg K=V`
  passes the opt-in `-e` flags (`ddaa056bd`).
- 12-18 audit gaps closed (`f2852c3e7..0210fd69b`): gesture-trace fence and F10 wiring pinned
  (`GestureTraceFenceTest`, `PasswordFieldSwipeWiringTest`), B3/A2 memory workloads require half
  their swipes to commit (Pixel 11 Pro: 60/60, 30/30), Swipe Debug late decodes / trace cap 4000
  / empty session, v7a size gate 39 MiB, version-card TalkBack long-press label (21 locales,
  machine). Residual: a timed-out swipe that never decodes drops the next decode within 10 s.
- 12-18 audit device check (1) DONE 2026-12-20 on Saga .83, debug app develop `a081a63fc` (has the
  fix `86f4adc6c`), portrait: a running key repeat survives a drift past the 8 dp hold radius.
  Custom layout (prefs `layouts` = QWERTY plus a row of two width-5 `left`/`right` keys, no subkeys),
  LauncherActivity test field with 300 chars; `input motionevent` DOWN / sleep / UP in one phone
  shell script (78 ms per call), drift = 4 MOVE steps at 1.0-1.3 s, UP at ~2.65 s; cursor moves read
  by typing a marker X and its index in `uiautomator dump`. Left arrow, 3 runs each: held still
  76/77/77, drift 39 px (15 dp) 78/78/76, 52 px (20 dp) 77/78/77, 66 px (25 dp) 78/78/77; control
  slide 200 px (76 dp, past the short-swipe stop) 21/22/21, so a stop at the drift would show.
  Letter `k` with key repeat for all keys and the subkey popover off (with it on, a held letter
  opens the popover, no repeat): still 64/68/69, drift 34 px (13 dp) 71/72/73 chars. Prefs, IMEs
  and rotation restored and read back. Trap: `am force-stop` of the SELECTED debug IME makes
  Android fall back to Gboard (default_input_method changed): re-`ime set` after a force-stop.
- 12-18 audit device check (5), Saga .202: NOT reachable over adb; the no-word message needs both
  engines to return nothing, which adb swipes never produced. The unit test stands.
- Tab S11 (192.168.0.68, wireless port 46649): unlocked by the user; `BackupPasswordUiStateTest`
  5 runs, 15/15 OK (fix `10c5c85b3` holds on the device). CI instrumented on `aa5c83e18`: 1790 OK
  over 4 API 34 shards, incl. A14 (7) and `ClipboardCaptureGateInstrumentedTest` (4, sensitive case ran).
- Saga .202 debug app updated to `ddaa056bd`: Play Protect BLOCKED the plain `adb install`
  ("Harmful app blocked"); installs need `verifier_verify_adb_installs 0` for the install only,
  as `device-suite.sh` does. Note10+ debug app updated to `0210fd69b` (data kept; still default).
- Pixel 11 Pro power A/B DONE (`docs/eval/2026-12-20-pixel11-power-rc3.md`): v2.0.0-rc.3 vs 2.0.0,
  3 × 90 s per case after a reboot.
  - Typing: B−A +5 mW total (noise ±29), CK CPU 29.3 s both, frames equal; idle shown and hidden
    also within noise.
  - The reboot moved the display rail −65 mW, so morning-A is kept separate.
  - rc.3 now installed on the phone (speed-profile compiled).

**Done 2026-12-05/06** (lanes landed on main, docs/scripts/tests only):
- Device benchmarks v1.5.0 → pre-memory (220a5c0d1; the 36e6973a2 dry run failed the Italian
  register test) → RC1 on Pixel/Saga/Note10+, English and en+es(+fr/de alternates):
  `docs/eval/2026-12-06-device-benchmarks-v150-premem-rc1.md`. Live Java English 64 → 51 → 45 MiB,
  4-lang 93 → 79 → 70 MiB; hidden PSS −50..−65 MiB vs 1.5; cold start to first keyboard frame
  English 0.57–0.91 s → 0.24–0.36 s; swipe 118–243 → 25–59 ms. To look at: "adn" not corrected
  with Spanish secondary ("ADN" is Spanish); Pixel janky frames 0.7 % → 1.5 % (p90 flat); the
  Pixel's language packs (fa/he) were lost with the uninstall (backups do not carry packs).
  Every phone is on fresh RC1 with its backup restored and verified.
- Arabic pack (GH #195/#88/PR #182): `scripts/dictionaries/langpack-ar.zip` (sha256 04c14b66…),
  `docs/eval/2026-12-06-arabic-langpack.md`, `ArabicLangpackTest`. PUBLISHED 2026-12-06 on the
  `langpacks` pre-release (maintainer's go; downloaded hash verified; table row marked experimental,
  Arabic PC layouts recommended; provenance lists wordfreq + the Ayaspell build-time oracle).
  Nobody has told #195 / PR #182 yet (GitHub comments are the maintainer's).
  After the tag: root NOTICE row + Ayaspell credit; the Arabic Alt layout has no آ/إ (1,699 words
  untypeable on it); hamza-tolerant matching.
- GitHub Sponsors row of the Support card waits for a Sponsors profile (hasSponsorsListing false).

**2026-12-06 decisions and state** (maintainer):
- **Branches**: main stays the frozen release branch (blocker fixes + release docs only); all other
  work lands on `develop` (created 2026-12-06 from `2ee57d11d`; its instrumented-full.yml also
  triggers on develop pushes, main's copy unchanged). Merge main → develop after each main commit;
  develop → main after the v2.0.0 tag (superseded 2026-12-14: merged before the tag, see above).
  `scripts/agent-worktree.sh` now starts from origin/develop.
- Recommended path: M1 soak on RC1 (the 15 unchecked rows: real voice, TalkBack, RustDesk); M2 ship
  the AI-reviewed strings (native review → 2.0.x); tag main's head (APK inputs identical to RC1)
  unless the soak finds a blocker (then RC2 with it + the false FAQ clipboard string); PR #206 after
  the tag. Maintainer has not yet confirmed M1/M2/tag commit.
- `release` environment: required reviewer = tribixbite ADDED 2026-12-06 (publish job waits for
  approval). Still repo-level: SIGNING_KEY, KEY_STORE_PASSWORD, KEY_PASSWORD, ALIAS — the maintainer
  moves them into the environment (values never handled by agents). Maintainer is considering
  removing the key from GitHub: a workflow_dispatch input is NOT a safe way to pass the password
  (inputs are visible in the run on a public repo) and a tag push carries no input. Workable
  alternative: CI builds unsigned (as the dry run does), the maintainer signs locally with apksigner
  and uploads; F-Droid's `binary:` reproducible check only needs the release APK signed by the
  AllowedAPKSigningKeys cert, whoever signs it (it compares content minus signature). Not built.
- Six stale packs (de es fr it pt sv): RE-UPLOADED to `langpacks` 2026-12-06 (maintainer's go) from
  `scripts/dictionaries/langpack-<lang>.zip`; GitHub's asset digests equal the repo files' sha256.
  Their release-body rows were also stale (KB sizes and sha256 from an older build, matching neither
  the 11-25 nor the new uploads): rewritten to the live byte sizes and digests. Other rows' sha256
  already matched their assets (sizes still in KB). Repo packs equal RC1's bundled
  `<lang>_enhanced.bin` word sets.
- Release env vs F-Droid / Obtainium (checked 2026-12-06): only release.yml's `publish` job uses
  `environment: release` and is the only reader of the four signing secrets (build-apk.yml reads
  only DEBUG_KEYSTORE), so the gate and moving the secrets touch nothing else; dev builds and dry
  runs never wait. A tag push now creates the tag at once but the GitHub release only after approval
  (pending deployments time out after 30 days); F-Droid (HTTP check of /releases/latest) and
  Obtainium see v2.0.0 only once it is approved and published. Release candidates wait too.
- Obtainium RC link tested on Saga .224 (2026-12-06, Obtainium 1.7.5 from its GitHub release,
  removed afterwards): the deeplink opens "Import app"; after a refresh CleverKeys resolves to
  v2.0.0-rc.1 (not a dev build), "Installed / Latest", asset `CleverKeys-v2.0.0-rc.1-arm64-v8a.apk`,
  certificate hash 3C:70:DE:88… (release key); "Download release asset" fetched a file identical
  to the release asset's digest. Not tested: a fresh install through Obtainium (would mean
  uninstalling RC1 and its data on the Saga).
- Arabic pack on Saga .224 (RC1 release build, 2026-12-06; all restored afterwards): import via
  Settings → Language Packs → "Imported: Arabic (50000 words)"; Arabic PC layout with layout language
  ar. Taps: مرح → مرحلة/مرحبا/مرحب; typo كتاي → كتاب on space (undo offered); انا offers أنا/آنا/إنا.
  Swipe (geometric): مرحبا right; كتاب → كتب first, كتاب second (collinear path, ambiguous);
  ف→ا→ر → فأر (hamza matched). No English next-word leak after Arabic words, although logcat says
  `BigramModel: Language not supported: ar, falling back to English`. Note: the Language Packs
  search result lands on the Multi-Language toggle while it is off (designed gate).
- Device suites 2026-12-07 at `d173b2ca2` (debug APKs built here, `scripts/device-suite.sh`):
  Note10+ (API 31) 1746/1747 in 113 min, the one failure the known Samsung start-handle offset
  (`ClipboardSoftWrapEditTest#theStartHandleDroppedAtTheNextLinesStart…`, 24 vs 23, now 3/3 runs);
  every recorded setting read back identical. Tab S11 (SM-X730, API 36, `192.168.0.68`, pinned to
  :5555 via `adb tcpip` from its rotated port): HUNG 9 h in the first keyboard test's setUp
  (`BarMessageServiceTeardownInstrumentedTest`, ~8 min in): `am wait-for-broadcast-idle` in
  `ImeTestSupport.selectCleverKeys` never returns there (queue never idle). Test-helper defect,
  not the app: bounded to 10 s on develop `b6fc34616`. Rerun the Tab S11 full suite from develop
  (app code identical to main) when the tablet is back online (it dropped off Wi-Fi 2026-12-07).
  Note: `device-suite.sh` leaves its logcat streamer running after a finished run (killed by hand). Note10+ navigation: the phone's
  own setting is Swipe gestures + hint off (unchanged by any agent: no transcript on this box ever
  wrote a nav setting there); Samsung first-show check passed in both modes (checklist "Keyboard
  window"). After the landscape trial auto-rotate read 0 again some time after being restored to 1
  (cause unknown, like the Saga .1.130 flip); set back to 1 and stable over 30 s.
- Device suite 2026-12-08, Pixel 8 Pro now on GrapheneOS (`192.168.0.149`, Android 17 / API 37,
  sandboxed Play), develop `160f865c9`: 1742/1747 in 136 min. All 5 failures come from the venue:
  GrapheneOS runs no JIT and never AOT-compiles a debuggable app, so the debug app runs interpreted
  (en dictionary load median 2815 ms vs 572 ms stock on the same phone). 2 fixed-sleep waits in
  `ContractionFlickerIntegrationTest` and 3 latency budgets (geo p95, CTC gate single + dual);
  fixed on develop `c8f60830d` (poll the bar; `InterpretedRuntime` skips budgets only there), the
  three classes then OK (20). The published RC1 there is AOT `speed`: en dictionary 144 ms, taps and
  a W-O-R-L-D swipe give "Hello world", no native errors under hardened_malloc. `device-suite.sh`
  restore bug found and fixed in the same commit: relaunching the front app with `monkey` turned
  auto-rotate on (also explains the Note10+ flip above); it uses `am start` now.
- Benchmarks 2026-12-09, GrapheneOS Pixel 8 Pro, local release builds of develop
  (`docs/eval/2026-12-09-graphene-pixel-latency-power-ram.md`). en swipe finger-up → commit p50/p95
  31–36/57–61 ms, en + de 40/79; tap → predictions 3–5/22–37 ms. Aurora motion +297 mW. 6 Discord GIF
  packs (5232 GIFs) import ~0.9 s each. Voice: engine load ~0.2 s, 2–3 word errors in 31 through the
  phone's speaker. Verbose logging costs nothing measurable. **Found and fixed on develop
  `033ece9ac`:** the swipe trail filled HWUI's GPU cache (~250 MB after 15 swipes: blurred
  particles, blurred and stroked Path masks), now 85 MB flat; typing run PSS 523 → 307 MB.
  Fixed on develop the same day (`630e5d243`, checked on the Pixel): zip VIEW/SEND routed by
  manifest (voice and language packs no longer go to the GIF importer); GIF tabs no longer AppCompat;
  one prediction per typed letter (was 1.27×). Still open: typing CPU is 45 % RenderThread. Test-coverage gap audit (Fable):
  `docs/audit/2026-12-09-test-coverage-gaps.md` (35 rows; top: private copy vs OS clip rewrite,
  mic closed on hide, clipboard DB v1→v4 migrations, GIF `commitContent`, GIF pack import). All
  rows but 11 (release-build smoke) and 24 (design question) closed on develop `630e5d243`, with
  five production fixes; status table and new findings in the audit's "Status after the follow-up".
  Android 17 memory limiter plan: `docs/plans/2026-12-09-android17-memory-limits-test-plan.md`
  (limiter enforced on the GrapheneOS Pixel; the keyboard's UID cgroup held 676 MiB, 582 of it
  pack-import page cache, peak 958 MiB; top 10 there).
  2026-12-10 on develop (`d4e84701e`, CI + instrumented green): short swipes that typed a subkey
  ("the" → `%`, "pool" → a custom SW subkey on p) now commit the word: path-shape test, release
  at UP, dwell by event time, one owner pointer per swipe (Fable audit
  `docs/audit/2026-12-10-short-swipe-subkey-audit.md`; checked on the Pixel: the `%` gesture types
  "the", corner flicks still type `%`/`5`). Word-shaped swipes now also beat CUSTOM mappings
  (maintainer, 2026-12-10); straight flicks still run them. Also fixed: Auto Backup theme stores,
  mic Back dismissal read as "blocked", caret-move prediction context, slider first-step speed.
  Memory plan items 2/3/4/8/10 landed (exit-reason record, GIF grid release, voice engine on trim,
  trail guards); #1/5/6/7/9 need a device. Coverage rows 7/28/34 closed (CI fail-first shown).
  Open: two-finger fix has no device check; flick thresholds rest on synthetic flicks.
  CleverKeys left installed and default on the Pixel (quiet build of develop `d4e84701e`), its settings at
  defaults, mic revoked; the 6 GIF packs and the tiny voice pack stay imported in its storage.
  2026-12-11 on develop: swipe-settings audit fixes F1/F3-F13 + S1-S6 (`672039df5`; F2, the
  north-subkey containment rule, measured but NOT routed: it does not separate words from flicks,
  needs real flick recordings); memory CI growth fixes (`6678c07f1`: a keyboard show no longer
  cancels the CTC prewarm; retired services drop contractions/views; robust growth estimator);
  CI test follow-ups `5ebecc5bd`, `9d7431f63` (heap dumps now leave the emulator: test services get
  MANAGE_EXTERNAL_STORAGE); suites take `<ip>:<port>` (`ad118e8b1`). Heap-dump run 48850624394:
  B1/B3/B8/B9/E1 all in budget on the API 34 emulator (B9 retiredAlive 4/9, the emulator's pin).
  Quiet release of `672039df5` checked on Pixel 8 Pro and Pixel 11 Pro: "the" (both endings),
  `t` corner flicks `%`/`5`, "pool", "hi", "no", "see", "aw" all right. Installed (default IME)
  on Pixel 8 Pro, Pixel 11 Pro (over RC1, same key, data kept) and Note10+.
  Open: hold on a key without subkeys (h, 0.9 s) types nothing (old builds too; decide if it
  should type the letter); `LearningDataSectionComposeTest.forgetWordsDelete…` flaked on the
  main nightly 48863513927 (Compose frame on a Dispatchers worker: CalledFromWrongThread);
  translations of the rewritten gesture strings (TODO); emulator budgets need 3 runs; the
  memory-suite tier4/kill phases need limiter status v2 (the Pixel reports v1).
  Pixel 11 Pro (Android 17 stock, 2026-12-11, develop `9d7431f63`+): full device suite 1,771/1,783
  (voice WER 1/31, all memory budgets met). Of the 12 failures, 4 were the tests' own (chooser
  scroll swiped in the nav-gesture zone; a rotation left landscape for later tests), fixed in
  `1176aca35` and verified (OK 14). The other 8 (clipboard rows over ~16 KB not read back) are
  THE PHONE'S: its `/proc/sys/kernel/random/boot_id` (`70cf6702-80ff-ffff-…`) no longer matches
  the `/dev/ashmem<boot_id>` node init made at boot (`c70f6f8d-27f0-…`; no reboot since 12-08), so
  libcutils cannot open ashmem and CursorWindow cannot grow for ANY app there (Google Tips too).
  Likely the root setup another agent installed 12-10 (ReSukiSU/KernelSU + boot scripts). Same
  classes on the Pixel 8 Pro: OK (192). Memory suite on it: OK (10), tier4/kill skipped (limiter
  status version none). CI follow-ups `b35766b8b` (heap lifecycle test measured before the CTC
  prewarm finished; autocap scan). Open: tell the Pixel 11 Pro's owner about boot_id/ashmem.
  2026-12-12 on develop (`16de878fd`): CI green at `3acad5db6` and the final `560a2657e` (CI
  49026628175, instrumented API 34 49026628100); main nightly 49011592064 green on all 12 shards.
  Heap dumps verified end to end (dispatch 49020183006, `mem-heap-dump`: B1/B3/B8/B9 `.hprof.gz`
  uploaded and parsed by `tools/hprof_retention.py`). Saga `.202` (Android 14, debug, voice pack):
  full suite 1,781/1,783 at `3acad5db6` (2 soft-wrap handle injections refused after a stale
  injected pointer; passed alone 16/16; fixed `560a2657e`), then OK 1,783/1,783 at `560a2657e`
  (one logged RETRY). Voice tests ran on the pack; all memory budgets met. B9 retiredAlive is 9/9
  on API 34 only (Saga, CI emulator; 0 on API 31/37): the platform's back-callback lambda held by
  a JNI global (`WindowOnBackInvokedDispatcher`), about 0.2 MiB each, growth in budget.
  memory-suite on the version-1 limiter (`cbd4bf1db`, Pixel 8 Pro): kill VERIFIED (PID override
  sets memory.high 30 MiB, reason 17, app records MEMORY_LIMITER, clipboard DB intact); tier4
  UNVERIFIED there (`manual -u` accepted but memory.high stayed >= 4096 MiB) and now says so.
  2026-12-23, same phone (now 37.2), release build `fb04cfda1`, per-PID limits instead
  (`manual <pid>`): the same 15 synthetic swipe sentences at none / 1024 / 160 / 96 MB / none were
  15/15 exact each time, one pid throughout, no new exit record. The limiter raises memory.high
  by about 100 MiB once it is hit (160 -> 260, 96 -> 196), so the low limits squeeze only for a
  while (49 MiB swapped out at 96); swipe latency not measured. Rotation in the Google app the same
  evening: keyboard kept 12/12. TODO: tier4 in memory-suite.sh should use the per-PID form.
  A1 phone budget rebased on three Pixel 8 Pro runs (224.6/224.7/224.6) -> 281 MiB. Note10+
  show/hide + rotation + heap lifecycle OK (3), growth 0. Gesture-setting translations done in
  21 locales (`ebd717896`, machine-reviewed only). F2 plan with benchmark and figures:
  `docs/plans/2026-12-12-f2-north-subkey-plan.md` (`9119e1d90`). Script leak fixed: suites left
  an `adb logcat` per run (`16de878fd`).
  2026-12-13 maintainer decisions: Max Distance capped AND defaulted at 140 % (stored/imported
  141-200 -> 140; diagonal units, north subkeys, Min Distance unchanged; containment off) — on
  develop `1cb2023ff` (CONFIG_VERSION 8). Flick data: HUMAN recordings via the new Swipe Debug
  "Short/long swipe collisions" session (`914f57b57`, spec `docs/specs/swipe-playground.md`);
  debug build `020a250ea` installed 12-13 on Pixel 8 Pro, Pixel 11 Pro, Note10+, Sagas .202/.83
  (Sagas .224/1.130 and Seeker unreachable); session checked end to end on the Pixel 8 Pro.
  Waiting on: maintainer's exports; then decide a lower Max default / release-angle rule.
  Compose ui-test upgrade deferred until after the tag. No-subkey long-hold: keep as is.
  Pixel 11 Pro: the 8 large-row clipboard tests rerun 12-13 with fresh processes FAIL 8/8, same
  cause (libcutils stats `/dev/ashmem70cf6702-80ff-ffff-b41a-1cb26e398b7f` = current boot_id:
  ENOENT; only `/dev/ashmemc70f6f8d-27f0-4d5f-b41a-1cb26e398b7f` exists) -> phone's owner.
  12-14 (UTC): with the phone agent's temporary hard link `/dev/ashmem<current boot_id>` -> the
  existing node (inode 670), the same 8 pass 8/8 in 9 fresh processes, 0 ashmem/CursorWindow lines
  (run `...-20261213-2302`); link then removed. Full clipboard group (18 `Clipboard*` classes, 397
  tests) without the link: 389 pass, the same 8 fail, 263 `Unable to stat ashmem` lines (run
  `...-20261213-2303`). So the fault is the device's ashmem node alone, no app bug. Persistent
  fix (link in `ksu_boot_setup.sh`, commit `fb6cb5d` in the phone agent's repo) awaits the owner.
  Previously open: `LearningDataSectionComposeTest` flake = Compose ui-test 1.6.8's UnconfinedTestDispatcher resumes
  the LaunchedEffect after `withContext(IO)` on the worker, which then runs the frame (test
  harness only; production uses Main); fix = ui-test v2 APIs (StandardTestDispatcher) on a
  Compose upgrade. API 36 shard failure of 48863513927 = `sdkmanager --install emulator`
  "Premature EOF" in the runner's setup (network), not reproduced. tier4 needs a v2 limiter.
- Native review of the accent drops (item 37): shareable sheet
  `docs/i18n/review/2026-12-accent-misspelling-review.md` (1,256 removed words, per language, with
  the kept spelling, the kept-on-purpose rules and a verdict column).

### Release gates (maintainer)

- **M1** maintainer: soak sign-off on a minified release build: the manual checklist
  (`docs/plans/v2.0.0-manual-test-checklist.md`, incl. "Modifiers", the phone pad, Shift/Ctrl
  locks while the clipboard or emoji search is open), real voice, TalkBack, RustDesk (items 9,
  30). Not signed off. ARC-063 done (`220a5c0d1`): release dex 13.44 → 6.97 MB, arm64 APK
  26.45 → 24.29 MB; the soak must run on a build that includes it (RC1).
- **M2** maintainer: ship with AI-reviewed strings or wait for ONE native-speaker review of every
  string added since 2026-09-29, 21 locales. Sheets `docs/i18n/review/2026-11/<locale>/`; three AI
  reviews imported (`docs/audit/2026-11-23-translation-*.md`), 45 native-speaker questions open;
  strings added after the 2026-11-22 export are not in the sheets
  ([lists](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-11-28-evening)). Minor
  carried style items: quote style, KB/MB spelling. Not decided.
  2026-12-20 machine review of all 21 locales
  ([record](../docs/audit/2026-12-20-llm-translation-review.md)): 424 fixes on `develop` in two
  passes; every string in all 21 locales was read blind by two models of different families,
  and `settings_version_long_click_label` was checked against TalkBack's own template (de, ja,
  ro, tr changed; cs, in, nl open). Open leads and glossary questions: its §6, §8, §11. Still not
  a native review; M2 stays not decided.
  2026-12-23: the second pass's 236 corrections are on `main` too (`50bc21c0d`, maintainer: yes).
  2026-12-23 third round (record §12): no newer model is measurably better at our languages, but
  mixing vendors helps, so cs de hu pl zh-rCN got the Gemini 4 Neon read the other 16 had: 91 fixes
  plus 6 matching strings; on `main` too since 2026-12-24 (maintainer: yes).
- **M4** maintainer + agent: the tag sequence, checklist §3. The RC1 run (47578415267) exercised
  every job of `release.yml`, `setup-android` (`1d6d46c1e`) and the `runMockTests` gate included;
  only the tag-only branches are unexercised (tag-vs-`build.gradle` check, the `FROM=HEAD^`
  previous-tag lookup, `prerelease: false` / `make_latest: true`, the changelog path under a real
  tag). Waits on M1, M2.
- **M5** maintainer, GitHub settings (no code waits): H19 a required reviewer on the `release`
  environment and the four signing secrets moved into it; H21 remove `RELEASE_KEYSTORE*` from the
  Termux profile; H22 approve pruning the stale worktrees and untracked clutter.
  [audit](../docs/audit/2026-12-02-repo-health-audit.md#work-queue)
- **M6** maintainer, review queues (no code waits): the 456-row list-audit queue
  `docs/eval/2026-12-01-list-audit/` (leak-filter R2 not approved); the correction-origins TSV
  `docs/eval/2026-12-02-correction-origins.tsv` and `TODO(maintainer review)` in
  `scripts/build_correction_origins.py`; held-back blocklist words en `jai`, sv `nt`; fr `T'EN`,
  it `piú`, de `br` ([history](../docs/history/todo-status-2026-12-01-to-12-02.md)).
- **M7** maintainer, from the rc.3 release-flow audit (2026-12-20, develop `f42d6eb3d`; dry run
  50617454781 green; local arm64 build byte-identical to CI's unsigned APK, details in
  `.claude/skills/release-process/SKILL.md` "Local reproducibility check"): (a) the four signing secrets
  are still REPOSITORY secrets (the `release` environment has the reviewer, no secret and no
  branch policy: M5/H19 half done); (b) reproducibility depends on CI and F-Droid both lacking NDK
  27.0.12077973 (with it AGP strips the two onnxruntime libs): decide on
  `packaging.jniLibs.keepDebugSymbols`; (c) CHANGELOG 2.0.0 and `docs/RELEASE_RECORD.md` were last
  touched before rc.2: fold in the fixes since (#211 capture gate, #156 private selection guard,
  Minecraft landscape resize, key repeat drift, "No word found", A14) before the final tag;
  (d) `release.yml` jobs all get `contents: write` (only `publish` needs it) and its sign step
  comments still name `inplace-fix.py`; (e) `release-candidate.yml` has never run (rc.1/rc.2 used
  the old `release.yml` dispatch): rc.3 is the first run of the `workflow_call` publish path.

### Agent and device work open now

- **Play/pause swipe "does nothing" (2026-12-22): not a CleverKeys defect, no code change.** Android 17 sent
  the key to UniFi Protect because Spotify had played as an alarm sound; evidence and checks in
  `.claude/skills/ime-key-routing/SKILL.md` "Media keys". Owed, maintainer: start a song normally in
  Spotify, press the swipe, confirm it toggles. Optional, maintainer's decision: dispatch media keys
  straight to the system (helps only where the focused app swallows them).
- **Context, round 2 (2026-12-22, agent): on develop.** Rare swiped words are neutral after the previous
  word; English space-bar autocorrect reads the previous word; the joint re-tune was not adopted.
  [Swipes](../docs/eval/2026-12-22-swipe-context-and-tolerance.md),
  [autocorrect](../docs/eval/2026-12-22-context-autocorrect.md). Checked on the Pixel 11 (debug,
  2026-12-23): `we ony` → only, `it migh` → might, `nobel leace` → peace; `ony` at a start stays → on.
- **Swipe engine, next steps (2026-12-22):** sentence context + 269 words are on develop, CI green, phone
  bench rerun done ([`2026-12-22-ck-rerun.md`](../docs/eval/2026-12-22-ck-rerun.md): replayed sentences
  58.9 % → 77.8 %). Sloppy-endpoint tolerance and other prune keys measured and rejected.
  **maintainer picks** from the [engine study](../docs/research/2026-12-22-swipe-engine-study.md):
  (a)–(c) are done, see round 2 above; (d) port FUTO's GPLv3 beam
  for speed, then width 300 (+0.16 pt, 0 broken); (e) measure FUTO's 10-word context model before
  training one; (f) geometric engine as a second opinion (+0.4 pt, a second engine per swipe).
- **IndicSwipe-v2 review (2026-12-25, agent; maintainer picks):** the paper's FP16 9x did not reproduce
  on the dev phone and its model is 9.0 M parameters against our 1.5 M; of a digest's three proposed
  experiments none outranks the picks above ([review](../docs/research/2026-12-25-indicswipe-v2-and-digest-review.md)).
  Candidates from it: (A) a romanised-Hindi pack, no app code, licence of the word list to check;
  (B) native-script output through the accent display map; (C) CPU provider against XNNPACK for the CTC
  encoder on a test phone (XNNPACK read 2 to 5 times slower on the loaded dev phone); (D) beam widths
  16 / 32 / 50 on `SwipeSentenceContextEval`.
- **Language bench findings (2026-12-23, agent, OPEN; 1 and 6 fixed 2026-12-23):** German QWERTZ, French AZERTY and
  English Colemak on the Pixel 8 Pro and a Saga, five keyboards
  ([doc](../docs/eval/2026-12-22-keyboard-bench-languages.md)). In priority order:
  (1) FIXED on develop and `main` (`904e44b42`, approved 2026-12-23, ships in 2.0.0): French `idee → ide`, `musee → muse` (a regression: step 1.4 plus the 2026-11-21 list
  clean-up). `WordPredictor` step 6 restores the accented word; French forms right 4,975 → 5,978 of 6,000
  ([doc](../docs/eval/2026-12-23-accentless-typing.md)). (2) German nouns are never capitalised, tapped or swiped (0 of 56; the others 93 to 100 %).
  (3) Swipes on Colemak: 83 % of words, others 96 to 100 % (`the → tn`, `she → sn`, `was → war`); partly the bench's
  strokes, but people's own Dvorak `the` is right only 70 times in 103 (`scripts/kb-bench/stroke_check.py`).
  (4) A short swipe between neighbouring keys types a corner symbol (`il` on AZERTY gives `\`, `be` on Colemak
  `)`); check with a finger. (5) French `clé → le`, `près → pres`, `jaime` not turned into `j'aime`.
  (6) FIXED on develop: `warscheinlich` removed from the German dictionary.
  (7) IMPROVED on develop: German swipes use the previous word, 84.21 → 85.61 % of 3,432 human swipes, 72 fixed /
  24 broken ([doc](../docs/eval/2026-12-23-german-swipe-context.md)). Of the 68 misses won by an English word, 55 remain (`ich habe` is a coin flip on the phone);
  a penalty on them (11 / 4) just missed its bar and needs new German swipes. French has the same data and a
  candidate model could be tested the same way (not approved, not started).
- **No choice between installed voice packs (2026-12-21, agent, found by the keyboard bench):**
  `VoicePackManager.activePack` returns the first installed pack for the language in manifest-name
  order, so with `tiny` and `small` English both installed, `small` wins only because "small" sorts
  before "tiny"; the user cannot pick either, and a later or smaller pack is silently ignored. The
  bench had to remove `small` to measure `tiny`. OPEN: an explicit per-language active-pack setting
  in Voice settings (default: the most recently imported, or the only one), covered by a pure test
  of the selection rule; ties into roadmap item 1's "several dictionary/voice packs per language".

- **Bench pilot swipe misses (2026-12-20, agent):** every CleverKeys miss of the Note10+ pilot
  replayed on the JVM ([doc](../docs/eval/2026-12-20-bench-pilot-swipe-misses.md),
  `KbBenchPilotReplayTest`). FIXED: replayed `I've` committed nothing because its DOWN fell in the
  3 dp `margin_top` band, which had no key (`KeyboardGeometry` now gives it to the first row).
  Synthetic `very`/`good`/`there` (and the `call`/`food` near ties) are the harness's constant-speed
  paths: a 20 ms hold per key fixes them; recommendations sent to the bench owner in the doc. OPEN
  (agent, needs a pre-registered held-out gate before any ranking change): `noon`→`non` (`non` 209 >
  `noon` 187 in `en_enhanced.json`), `you're`→`your` and `I've`→`one` on human traces too; the same
  dead strip left of rows without `a` (`tx < marginLeft` → no key).

- **Minecraft landscape resize (2026-12-19, FIXED `18861deb3`, verified on `.83`):** the
  maintainer's video of the rooted Saga (Android 13, landscape, 118 px camera cutout on the right).
  Root cause from `CkResize` logging (throwaway branch `agent/resize-diag`, never merged): Minecraft
  re-shows the keyboard after every character; each `onWindowShown` ran
  `setWindowHeightBeforeShow`, which measured the input column at `displayMetrics.widthPixels`
  (2282 px, cutout left out) although the IME window is 2400 px. `Keyboard2View` keeps the key
  width of its last measure and no layout followed, so the keys sat at 204.2 px (118 px short of
  the window) at rest and at the correct 216.0 px for ~5 frames after each restart's real layout:
  the blink. Fix: that measure only after a configuration change made while hidden (its only use,
  `WindowHeightRefit.wantsHeightBeforeShow`), followed by a `requestLayout`. A/B on `.83` with the
  fixed diagnostic build: 1264 frames, one key-row state, every measure 2400, every draw 216.0
  (before: blink after every character in 1257/1263/1268/1267-frame runs). Earlier attempts
  `201c2dccf` (removed again) and `a97765e1f` (kept: `setKeyboard` uses the laid-out width) did
  not fix it. The Pixel 8 Pro never showed it (its view and display widths agree).
  Craftmatic agent (2026-12-19): types chat with one `input text '<c>'` per character, 150 ms
  apart, because bulk `input text` "dropped and reordered characters on the Saga". UNCONFIRMED for
  CleverKeys: recorded once, 2026-10-05 (craftmatic `a116cdf6`, `354cb7b2`), Saga unknown (likely
  O1N1XT412200373 on the old network), IME never read back (notes say Gboard), no log. The same
  note: typing within ~5 s of a 512-key DEL burst lost its first characters ("function" -> "on"),
  which looks like a key-queue backlog. To settle: one whole-string `input text` in Minecraft
  chat with CleverKeys selected, after an idle field.
  Saga slip: world 925 (claude-453fb325's) was opened once by mistake (list reorders by last
  played); two in-game taps, Save & Quit; logged in `/sdcard/agent-sharing.md`.
- **GH #211 clipboard History on HyperOS (2026-12-19, fix pushed, needs the reporter's device):**
  POCO HyperOS 3 / SDK 37 returns LatinIME for the app's `DEFAULT_INPUT_METHOD` read while
  CleverKeys is selected, so the listener gate never passed. Fix `774308e69`:
  `IMEStatusHelper.isDefaultIME` also accepts `InputMethodManager.getCurrentInputMethodInfo()`
  (API 34+) and our running IME service; used by the clipboard gate, the reminder toast, the QS
  tile and the launcher card. Host tests: `ImeDefaultDetectionTest` (+6), `ClipboardCatchUpTest`
  (+4: masked setting registers and records; another keyboard registers and reads nothing; debug
  build's selection refused). Stock-phone check DONE 2026-12-20 as an instrumented test,
  `ClipboardCaptureGateInstrumentedTest` (`ddaa056bd`; copies with no app activity in front, so
  only the default-IME path delivers): one row per copy and none added by a keyboard show; nothing
  with History off, IS_SENSITIVE (API 33+) or another keyboard selected; each negative has an
  ordinary control after it. Pixel 11 Pro OK (4), Note10+ (API 31) OK. Still owed: a build on the
  reporter's POCO (they offered; a GitHub reply is the maintainer's call).
- **A3** device: the rotation guard's end-of-guard word drop (`b33f94c16`) never ran on a phone
  (0 Chrome blurs in 35 r44 trials); `RotationShowGuardTest` only. Check it at the next blur a
  round produces. [r44](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-12-01-r44)
- **A4** mostly closed 2026-12-05 (lane cov-pins): every fix below now has a behavioural pin seen
  red with the fix reverted: `9c061c11e` (`PendingConfigRestartTest`, pure; logic extracted to
  `PendingConfigRestart`), `bf5d090b4` service half (`BarMessageServiceTeardownInstrumentedTest`),
  `e500fe58a` and `4c719e707` receiver (`KeyboardLanguageAvailabilityInstrumentedTest`), `4804f299e`
  (`ClipboardTagPanelErrorTest`, first red); red runs 47567624905/47568486644, green 47569244589.
  `f9e3473d6`, `0b99cc3a6`/`b152d36bd`, `c79e3520f` were already pinned 2026-12-02 (`823278dfa`,
  `1730c5e44`). Left: `0766b3b12`'s service half (a speed-only cache use, source scan; the cache is
  `ScreenHeightCacheTest`); Settings' language-packs broadcast is still a source scan; each half of
  `bf5d090b4` was red only under the joint revert. [map](../docs/eval/2026-12-02-fix-test-map.md)
- **A6** device, 2026-12-04 Saga .130 (Android 14), release 021e34159: tap/typing, caret drag, caret
  handle, Shift+arrow PASS. End handle past a line end that splits a word mid-wrap
  (`ClipboardEditField` | `.kt?…`) lands after `.kt` on the next line: Android's own handle word-snap
  (`Editor$SelectionHandleView.updatePosition`), same 3/3 in a stock EditText; platform, not fixed.
  Pixel (API 37) still not run (see A12).
- **A7** agent: left from the 2026-12-03 instrumented-test audit: the `CtcLatencyGate` emulator
  budgets are a policy question. Done 2026-12-05 (branch `agent/cov-mutation`; its fix
  `1091cc88a` is on main as `6d85da7f1`, cherry-picked): every lane W0 test seen red under its own
  mutation (runs 47404778764, 47564444758; fixed-code run 47565041843 green), and the render
  fixture writes the live margin keys.
  [checklist §4](../docs/audit/2026-12-03-final-pre-tag-checklist.md#4-known-gaps-accepted-for-200),
  [part 0](../docs/audit/2026-12-03-instrumented-test-audit-part0.md),
  [part 1](../docs/audit/2026-12-03-instrumented-test-audit-part1.md)
- **A8** closed 2026-12-04: process-text "copied" notice and media long-press copy PASS on Saga .130
  and Note10+ (on the Note10+ the notice shows ~2 s late, via the fallback timer). The double
  `Control` keydown was ours (`Pointers.clearLatched` notified before the key acted), fixed with
  `LatchedModifierChordEventOrderTest`. Found and fixed: deleting or editing a row hit same-text
  rows of the other kind (`ec7bd6a7a`, `59144f99b`).
- **A11** closed 2026-12-05: CI "Test instrumentation process crashed" in clipboard classes was
  Android 14's delayed remove-task kill (1 s after the orchestrator's `pm clear`, by package)
  landing on the next test's fresh process; not an app bug. Fixed by `CleverKeysTestRunner`
  (`e27b09416`); `emulator-ci.sh` fails a shard if an app task is left again (`581f5a73c`).
- **A14** agent: `LearningDataSectionComposeTest#wordBrowserSearchesAndDeletesOneWord` failed once
  on CI (run 47475749620 shard 2) with `CalledFromWrongThreadException`: Compose recomposed on a
  `DefaultDispatcher` worker through `TestMonotonicFrameClock.performFrame`. The app code
  (`LearnedBrowseDialog`: `withContext(Dispatchers.Default)` in a `LaunchedEffect`, a
  `scope.launch(Dispatchers.IO)` delete) is correct on the main dispatcher; the v1 ui-test API of
  Compose 1.6 (BOM 2024.06.00) resumes effects unconfined. Third red 2026-12-20 (run
  50582930760, `forgetWordsDelete…`): FIXED `aa5c83e18`, the four state-writing effects return to
  `Dispatchers.Main.immediate` (`offMainThenMain`, a no-op in the app). Pixel 11 Pro OK (7) x3. A
  test-side `effectContext = StandardTestDispatcher()` left the activity's first composition
  unadvanced (7/7 red). Red again = the fix did not hold.
- **A15** agent, local only: `ForcedSdkInt.set(34)` once read back 0 on this box
  (`ClipboardCatchUpTest#differentTextInsideTheWindow_andSameTextAfterIt_areEachCaptured`, run
  with WindowLayoutUtilsTest and KeyboardReceiverEventRoutingTest); green on CI. Watch.
- **A12** device: Pixel DONE 2026-12-05: `OK (1718 tests)` in 84 min at `bcbec9ff7` (API 37,
  `build/device-runs/Pixel_8_Pro-192.168.0.216-20261205-0212`), settings read back identical. The
  cut-short 2026-12-04 run had left the debug IME enabled, auto-rotate off and the test packages
  installed (its trap lost the phone with the Wi-Fi); restored by hand from its `state-before.txt`
  first, IN row written. Note10+ (back 2026-12-05 on 192.168.0.55, wireless-debugging port; moved to 5555 with
  `adb tcpip 5555` until its next reboot): its cut-short 12-04 run was restored by hand the same way
  (IN row). Rerun of `ClipboardSoftWrapEditTest` at `20f8ab97d`: 15/16 pass; the method below
  failed AGAIN, the same way (2/2, deterministic, not a flake): the start handle dropped at line 1's
  start lands one character later (24, expected 23). `ClipboardEditField` never moves the start,
  so this is Samsung API 31's handle placement, like A6's word snap on the Saga; accepted for 2.0.0
  unless the maintainer says otherwise; the test could take a per-OEM tolerance after the tag.
- **A16** closed 2026-12-05: the maintainer's report that the installed release (local build
  ~`7bfb43308`, 12-03) crashes and lags on load. Host exit-info: no app/native crash or ANR, only
  LOW_MEMORY kills (some while visible, as far back as 11-30) and a reboot; warm shows median 3 ms,
  max 95 ms; 1.5 % janky frames; Java heap ~104 MB steady; host at ~7 GB swap, load ~11. A Fable
  audit of `e365bb6cd..HEAD` found no crash, cold-start or memory regression in that range; its
  probes (memprobe settle prop, scene layers, window refit) were clean on the phone. It found one
  release-only bug from ARC-063, fixed in `1c26302b4` (Gson exceptions matched by name, renamed by
  R8). Working reading: kills from host memory pressure, then a cold start. Not measured: a cold
  start's duration (needs `CKMemProbe` lines from one; logcat from before the reboot is gone).
  Memory pass 2026-12-05 (Saga, debug, English only; `docs/audit/2026-11-26-memory-analysis.md`
  §2026-12-05): live Java 51.5 → 45.8 MB, 23.1 MB after a BACKGROUND trim. CTC trie one child slot
  per node (17.4 → 10.5 MB), emoji keyword index in flat arrays (9.2 → <2.5 MB) and released on
  UI_HIDDEN, `MemoryTrimPolicy`: BACKGROUND (the only cached-state level Android 14+ delivers) also
  releases both swipe engines, rebuilt by the next show's prewarm. Skipped for the RC: the tap
  predictor's prefix index as arrays (~8 MB; its order feeds ranking ties), word ranks on trie nodes
  (4.4 MB), shared word strings, native attribution, voice-pack native memory.
- **A17** agent, watch (2026-12-05, one-time each, CI API 34): `ProcessTextResultInstrumentedTest#replaceText_fieldChangedWhileAway_resultGoesToClipboardWithBarMessage`
  (run 47519375340 at `2d6778fd4`: result reached the clipboard, input view shown, the 1.5 s
  "copied" bar notice never seen in 3 s of polling; the same notice A8 saw ~2 s late on the Note10+
  via `DeferredBarNotice`'s fallback) and `SettingsActivityComposeTest#customTerminalPackagesInvalidDraftCannotSaveAndSurvivesRotation`
  (run 47554871461 at `979d687aa`: after the search result tap, the dialog's text field was never
  found; first failure in 40 runs). Either red again = a finding (`docs/specs/testing-procedure.md` §4).
- **A13** closed 2026-12-05: not a lost dump. AGP 8.8 skips coverage instrumentation for any class
  matching its R/Manifest patterns (`.+?R\$?.*?\.class$`), i.e. any class with a capital R after its
  first letter: 482 classes in 180 files (`BackupRestoreActivity`, `KeyboardReceiver`,
  `RotationShowGuard`, ...). The `-PandroidTestCoverage` build now instruments them with jacoco core
  0.8.12 (`4d1bdc38c`); `BackupRestoreActivity` read 79.2 % on the rerun. The three-tier report's
  figures for those classes stay understated until the next full coverage run.
- **A10** closed 2026-12-05: `WebViewLearnWindowInstrumentedTest#aTextareaClearedFromJavaScriptClosesTheLearnWindow`
  timed out 3 times (runs 47266058717, 47456408200, 47478700494). Test, not app: opened outside
  touch mode, the WebView focuses the first textarea itself (`AwContents.requestFocus` →
  `focusFirstNode`), so the tap restarts no input and the wait for a new EditorInfo never ended.
  Reproduced on purpose (run 47483808161, 2/7 red). Fixed on main `7c13a62f6`: page opened in
  touch mode, `tapInto` accepts the already-focused textarea's EditorInfo; full API 34 suite green
  twice (47486829011, 47489597863). Not fixed: `gms.persistent` dying ~30-45 s after emulator
  boot kills the page's process in single-class runs (a CI environment issue; the full suite
  reaches this class ~25 min in). The `ClipboardFeatureTest` half was A11.
- **Coverage pass 2026-12-06** (tests only, merged `833d617d2`, `50b283167`; CI 47622004612 green):
  `BackupRestorePreviewValueRenderTest` (pure, 13), `MultiLanguageSectionComposeTest` (8),
  `BackupRestorePreviewSectionsComposeTest` (8), `CommandPaletteTimestampComposeTest` (3),
  `gif.GifDatabasePackLifecycleInstrumentedTest` (6, counts as deltas). Mutation-verified
  2026-12-06 on a throwaway branch (never merged, deleted): one realistic mutant per method, 38/38
  red, no survivors (pure 13 locally; instrumented 25/25 failed in CI 47726269069). Estimated +650-800 lines across MultiLanguageSection,
  BackupRestorePreviewDialogs, CommandPaletteDialog, GifDatabase; the next coverage run (with the
  A13 jacoco fix) gives real figures. Dead code found, delete after the tag (H12 queue):
  `Emoji.mapOldNameToValue` (~700-line `when`, no caller), `SlideBarPreference`,
  `IntSlideBarPreference`, `ListGroupPreference`'s `Item`/`AddButton` widgets,
  `CommandPaletteDialog.QuickCommandPicker`.
- **H** agent, after the tag: repo health queue. Held: H12 dead code + 16 unused strings and H13
  dedupes (`build/health-audit-held/h9-h12-h13.patch` in the main checkout, git-ignored; H12's
  mock suite never ran). Blocked while others edit the files: H16, H18. Open: H17 dependency
  bumps, H25 `SettingsUiState`. [queue](../docs/audit/2026-12-02-repo-health-audit.md#work-queue)
- **Stale packs on `langpacks`** maintainer (publish): de es fr it pt sv were uploaded 2026-11-25;
  the repo copies were rebuilt since (`f3b74626f` dropped `im`/`nt`/`ive` from six lists,
  `b2a181bd6` German `ber`, Italian clitics) and their sha256 differ from the release assets.
  Re-uploading them is a publish (checklist §3).
- **In-app FAQ clipboard answer** maintainer: corrected on develop `3ad3947c5` (a duplicate moves
  to the top, #108; pinning is a copy, schema V5; 22 locales, 21 machine-translated). Still false
  on main/RC2 until the develop → main merge or an RC3.
- **PR #206** maintainer: Italian 300k-word vocabulary and elision-safe contractions (opened
  2026-12-03, not reviewed). Needs a call: pack size against the 100,000-word import cap (#184)
  and the contraction changes. [tracker](../docs/audit/gh-issue-resolution.md)
- **Benchmark "to look at" notes** (Done 2026-12-05/06 above: "adn" not corrected with a Spanish
  secondary, Pixel janky frames 0.7 % → 1.5 %, packs lost on uninstall): no owner yet; the
  maintainer assigns or drops each.
- **Code TODOs** (56 on 2026-12-16; #156 Share removed one): `scripts/code-todos.sh` lists them by tag. They are the
  record of deliberately deferred code work; this file does not copy them.

### Numbered items (1–42)

Full text of each as of 2026-12-01:
[`todo-open-now-items-2026-12-01.md`](../docs/history/todo-open-now-items-2026-12-01.md) (`#item-N`).
Closed: 1, 5, 11, 13, 13c, 16, 18, 23, 26, 28, 29, 38, 39, 40, 41, 42. Merged: 8 → M1, 10 → M2,
12 → 2.1 roadmap 16, 20 and 33 → 2.1 roadmap 1.

2. [ ] maintainer: Persian (#186/#61), built and Pixel PASS 2026-10-23. Left: native review of
   the fa pack and 4 possibly over-dropped words; swipe quality unvalidated; half-space
   completions for a joined prefix (TODO); أ ؤ إ gestures not device-checked; the two Central
   Kurdish boards declare no language.
3. [ ] device + maintainer: clipboard Select/⋮ with TalkBack (not drivable over adb); #175
   swipe-to-delete's TalkBack "Delete" action. (#181 on a GMS-free phone: PASS 2026-12-08, GrapheneOS
   Pixel 8 Pro with sandboxed Play disabled for the run: no font provider, 4282 shown / 0 hidden,
   so Android 17's system font draws every entry and the hide path had nothing to drop.)
4. [ ] device: leftovers of the plan's device checks. Not run: continuous swipe with auto-space
   off and interrupted phrases, media-only clip, font-scale entries, fa/hu pane page arrows.
6. [ ] device + maintainer: RustDesk / blind fields. Maintainer PASS 2026-10-26. Left: the
   swipe-correction tap fix `691aa8cf` in a RustDesk session, a RustDesk remote terminal, AVNC.
7. [ ] device: one real app that RETURNS process-text on a phone (proven on emulators only).
9. [ ] agent + maintainer: pre-tag checks. Full checklist 2026-11-09: 43 pass / 5 fail / 3 partial /
   12 not run (per-row state in the item's text). Left: a human `d'être` swipe (item 35), the spoken TalkBack
   pass, voice, a GIF tap into an editor that accepts content, autofill inline (needs a test
   autofill service); maintainer: suffix/template/continuous feel.
13b. [ ] agent → device: noisy-channel autocorrect ranking (default since 2026-10-19, device
    PASS). Left: Arabic prefixes, pending an Arabic eval (TODO).
14. [ ] maintainer: GitHub close comments and PR reviews, 48 drafts in
    `docs/audit/2026-10-25-github-drafts.md`. Held until v2.0.0 is tagged; re-check each against
    the tag, maintainer approves per item, nothing is posted by an agent. Dead drafts: #162 and
    PR #189 are already closed on GitHub (2026-11-05, 2026-11-04); PR #182's draft is superseded
    by the published Arabic pack. Close-at-tag candidates with no draft yet: #192, #194, #197,
    #201, #195/#88 (Arabic pack out).
15. [ ] maintainer: summon-after-hide wording (`docs/specs/keyboard-minimize.md`).
17. [ ] RTX: short-word CTC fine-tune (`ad`/`wet`, `yo` → `to`). Kit
    `ml/rtx-kits/17-short-word-ctc/`, prep checks PASS 2026-11-05. Next: run it on the RTX box.
19. [ ] RTX: Bangla dictionary + mark/conjunct geometry, then a model/pack; ARC-061 fixture. Kit
    `ml/rtx-kits/19-bangla-pack/`. Blocked on a layout decision; open TODO the `ক্ক` conjunct.
21. [ ] agent: final QA. Left: `lintAnalyze…AndroidTest`/`UnitTest` OOM on Termux (CI's lintDebug
    covers test sources); the long Pinned-entry editor not run on the Pixel.
22. [ ] device: backup round trip PASS, findings fixed. Left: the paged editor's conflict message
    and its TalkBack labels on a device.
24. [ ] device: Pinned/To-dos reorder, device PASS. Left: TalkBack moves (adb cannot run custom
    actions).
25. [ ] agent: keyboard looks, rounds 1–9 done. Structural, left: no toolbar row (2.1), system
    font, SwiftKey's low-set comma/period glyph, no Creator control for legends, Samsung light
    palette and action icons unchecked, a look shows only 3 bar entries.
27. [ ] agent: layout themes and per-key styling, device PASS. Left: hint/preview chip rows start
    clipped and scroll sideways (fa, English at 1080 px); one unreproduced 126 px-short IME after
    a night-mode switch (possibly the rotate-while-hidden bug fixed in `c79e3520f`; unconfirmed).
30. [ ] maintainer + device: voice input, ships in 2.0. Agent checks PASS. Not verified
    (maintainer, part of M1): TalkBack announcements, RustDesk / blind field, a real voice and
    pauses, noisy rooms.
31. [ ] device + maintainer: per-key subkey sources, device PASS. Left: TalkBack reading of the
    rows; native review of its 24 strings (M2).
32. [ ] device + maintainer: voice engine follow-ups. Left: a low-RAM phone (843 MB RSS with the
    small pack on a Saga), optional JNI purge of ~90 MB; a person's voice and a noisy room for
    small.
34. [ ] device + maintainer: default look, Aurora, animated scenes. Left: the maintainer's verdict
    on look/aurora/scenes/motion; fresh install, upgrade-keeps-theme, custom-theme delete,
    per-layout gap, picker, key-press preview, theme commands, layers after rotation.
35. [ ] device + maintainer: French/Italian elisions. Left: a human `d'être` swipe; no table
    offers `po'`; the it/fr/es/pt/sv lexicons have no one-letter word (adding `e è a o i` failed
    its pre-registered gate; parked patch in the eval doc).
36. [ ] device: "Space before opening punctuation". Left: a human run; translations (M2).
37. [ ] maintainer: accent misspellings dropped from fr/es/pt/de/sv/it. Left: a native review of
    the keep/drop calls (sv colloquial keeps `assa`, `sä`, `ör`, `na`, `ma`, `ra`, `at`); not
    device-checked.
43. [ ] device: editor Home/End = the visual line (D7, `fb5e29b72`, `c5331c15f`) is untested in
    an RTL entry.

### 2.1 roadmap

Consolidated 2026-11-29 ([text](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-11-29));
the numbers are that list's and stay stable (2, 8 and 9 are closed: duplicates of items 17/19,
done in `643db878b`, and a standing decision now in HANDOFF). 12 collects lines the consolidation
did not carry; they were NOT re-checked, so read the linked block before starting one.

1. Features: toolbar row above the keys and card-grid clipboard
   (`docs/plans/2026-10-05-recommended-features-and-gaps.md` §4.4, §4.5; #175(3)/#80(3)); pack
   library, several dictionary/voice packs per language (§3.2, item 33); item 20 (at-rest
   clipboard encryption, dwell picker after measuring, spline trail after a benchmark, opt-in
   floating quick-action button); CHANGELOG `[Unreleased]` (50k dictionaries for 20 languages,
   model quantization, Spanish `es.cklm`).
3. Known issues of 2.0: the Samsung no-hint gesture-nav padding fix `4cedf342e` has no device
   check yet. (The confirmation for a shared ZIP is in 2.0.)
4. Auto-Detect: a better scorer for close pairs (Spanish rarely reaches 0.6 without function
   words); set the mixed-text cap from a measured cost, then confirm the comparative rule on new
   text (`docs/eval/2026-11-28-auto-detect-comparative-english.md`); pairs typed during the
   detection lag are filed in the old language.
5. Learning: a forward Delete of part of a word; a rollback's evicted entries; fixing an older
   word (two commits back) keeps its pairs; sentence un-learning (D6); swipe undo across a restart
   that finishes the input view (TODO `onFinishInputView`); hardware-keyboard typing learns
   nothing (TODO `CleverKeysService.onKeyDown`); a deleted custom word gets no "+word" chip again.
6. Swipe: the geometric engine drops a disabled paired key with its contraction (TODO); a swipe
   started within ~0.3 s of an app switch loses its first points (Pixel, Saga).
7. Clipboard: a size message for an oversized media clip; stream the clipboard export (TODO
   `clipboardJsonInMemory`).
10. Word identity (multilingual lookup audit §4.B, 8–12 days): one `WordIdentity`/`Lexicon`
    service and one `TokenKey` replacing the ~31 normalising functions; one consumer per commit
    with `WordIdentityMatrixTest` as the safety net. Scope list in the 11-29 block.
11. Autocorrect at punctuation (audit §6): phase 1 at `,` `;` `!` `?` `)` `”` (~2–3 days), phase
    2 `.` and `:` decided at the next character (~2 days). The wiki says space only until then.
12. Not in the consolidation (unverified, see the linked block):
    - rotation: commits held through an app relaunch until the fresh input start (Settings search
      loses first letters typed 0.1 s after a rotation); detecting a blurred Chrome page before
      the guard's re-show (`# TODO(N1 residual)`); pane carry to the user's tap
      ([r42](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-12-01-r42),
      [r41](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-11-30-r41));
    - learned data: a triple whose final pair was learned in the other language cannot be deleted
      from Browse ([r39](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-11-30-r39));
    - contractions data: fr alone `love` → `l'ove`, `day` → `d'ay`, `deja` → `dea`; en alone
      `s'y` → `sy`; en+it reads `c'est` as Italian
      ([audit](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-11-30-multilingual-audit));
    - space-bar caret slider: investigation only, any change must keep today's feel
      ([11-29](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-11-29));
    - memory and storage: compact prefix tables / flat trie, a custom-word add rebuilds the whole
      CTC trie, the Views count grows per service recreation, the English contraction list loads
      6× on a primary change ([11-26](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-11-26),
      [11-26 morning](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-11-26-morning));
    - stale Config outside the keyboard (clip captures, `applyHistoryLimits`), a second import mid-import refused with a log line only, a
      full-backup restore not counting 1.x words
      ([11-25 late night](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-11-25-late-night));
    - Swiss German spelling: not run on a phone; Dictionary Manager still lists `straße` with the
      switch on ([D2](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-11-25-d2));
    - to-do status on restore: "backup wins" needs a per-row modified time or a decision
      ([11-24 later](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-11-24-later));
    - Alt, Fn and Meta keep the locking hold (only Shift and Ctrl were asked for)
      ([11-23 afternoon](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-11-23-afternoon)).
13. Build: `android.r8.optimizedResourceShrinking=true` together with the AGP 8.13 / Gradle 8.13
    bump (maintainer 2026-12-02: deferred from 2.0). Measured at `fcb4c7eb7`: no-op on AGP 8.8.2;
    on 8.13.2 the arm64 APK drops 388 KB (−1.47%, 1,046 mostly AndroidX/Material resources),
    reproducible across two clone paths (`apksigcopier compare` 0), `tools:keep` symbol panes and
    all 93 raw layouts kept. After the bump: full ew-cli run plus a release device round over
    settings, symbol panes, Extra Keys, clipboard dialogs and the command palette.
14. Audit leftovers, none a regression from 1.x:
    [pre-tag audit §2](../docs/audit/2026-12-02-pre-tag-audit.md#2-21-owner-agent-unless-noted)
    (predict F3 space before the worker finished sweeps on the main thread, latency to re-measure
    on a quiet box; F4 learned-pair store mismatch; F6 `win10` learns `win`; F7 / data F3 origin
    tables for English and imported packs; data F2 loanword tags; ime F4 custom swipe brackets a
    locked Ctrl/Alt; ime P2 blocking `getTextBeforeCursor` probe; clipui F5 Share on a private
    entry, F6 silent refused file operation; release-record rows resting on skipping tests) and
    the [11-25 review §4](../docs/audit/2026-11-25-pre-tag-review.md) minors (about 45: GIF paging
    without `ORDER BY`, clipboard Toasts, `de_DE_frami` from `master` …).
15. Test runner: `runMockTests` in one JVM ran out of heap on this box after 2.5 h (2026-12-02);
    CI runs it whole in about 20 min, local runs use shards of 30 classes. Shard the task or find
    the class whose statics hold the heap; `ClipboardCatchUpTest`'s "SDK_INT did not take 34"
    setup failure is order-dependent in the single JVM.
16. targetSdk 36 right after the 2.0 tag (D4, H24; was item 12): edge-to-edge insets in 13 of
    15 activities and `values-id` (35), predictive-back pass (36), no large-screen orientation
    opt-out (37); with it Compose BOM + reorderable, AndroidX bumps, onnxruntime 1.32 A/B.
17. From the 2026-12-03 test audit: the #94 version card has no `onLongClickLabel` (TalkBack);
    `LanguageDetector.detectLanguage` returns a language only for text dense in common words
    (Auto-Detect uses the candidate-scoped call, so typing is unaffected).
18. Voice, maintainer decision: TinyASR (Telegram; GPL-3.0-or-later Rust runtime, 75 languages in
    ~35 MB packs) as a second voice engine for non-English packs. Measured on the dev box
    2026-12-29 (`docs/research/2026-12-29-tinyasr-benchmark.md`): level with Moonshine tiny on
    short English clips, 58 vs 83 errors on long dictation, 53 MB resident, but about twice the
    live CPU, a first project-owned native build, and the default beam dropped an 11-word clause
    on one clip. Not started; the next step would be the phone spike in that note's §7.
    Follow-up the same day (`docs/research/2026-12-29-tinyasr-ecosystem-and-new-models.md`):
    TinyASR has ONNX exports now (offline, greedy), and Peel Listen 1 (Apache-2.0, English, ONNX,
    46/71 MB, published 2026-12-28) made 7–8 / 3–4 / 29–33 errors on the same sets. Cheaper first
    step than the Rust spike: run both under the app's ONNX Runtime on a phone, on microphone
    speech (that note's §6). Second round (that note's §9): Peel's published beam of 4 changed
    nothing, INT8 is the TinyASR precision to use under ONNX Runtime, and on a quiet Pixel 8 Pro
    the Rust runtime was 1.6–2.3× faster than Peel at a third of the memory. Third round (§10):
    on podcasts, YouTube, meetings and earnings calls Peel made 366–375 errors, TinyASR 502–557,
    shipped Moonshine 641 (3,869 words); through the Pixel's loudspeaker and microphone 385–399,
    554–614 and 826. Peel's and the TinyASR INT8 export's graphs load and run under the app's ONNX Runtime 1.21.1.
    Live-text spike (§11): Peel re-decoded every second made 429 live errors against 880 for
    Moonshine streaming on the same recordings, at 2.2–2.6× Moonshine's compute; a pass costs
    55–75 ms per second of open sentence on the Pixel's fastest core, so an engine needs a cap of
    about 10 s on the open sentence. Still owed: a person speaking; then the engine itself
    (`stt/peel/`: Kaldi filterbank features, greedy transducer loop, inline marks, pack).
    Other languages (§12, survey only, nothing run): Moonshine publishes MIT streaming tiny models
    for ar, de, es, ja, tl, vi, zh (32 MB, the shipped pack's file layout; non-Latin scripts need a
    per-pack token cap, the app's is a constant 6.5/s); TinyASR INT8 exports cover 16 languages.
    Spanish and German measured direct on 2026-12-30 (§13): Moonshine's packs for them are a newer
    export (cached encoder, three-output decoder) that the shipped engine cannot load without a
    change; on Common Voice Moonshine tiny made 94 (de) and 49 (es) errors against TinyASR's 51–54
    and 33–36, on audiobooks 155 and 80 against 139–142 and 102–110; Moonshine small is level with
    TinyASR. Through the Pixel 8 Pro's loudspeaker and microphone (§13.6): Moonshine tiny 652 errors
    over the four sets (378 direct), Moonshine small 462 (278), TinyASR 373–377 (328–339); live
    Moonshine tiny committed an invented opening ("Vielen Dank", "El nombre es") in 37 of 160
    recordings. Owed: timings on a quiet phone, ja/zh, a person speaking.
    Transducer engine (for Peel; `stt/transducer/`), started 2026-12-30: Kaldi filterbank features
    with a parity test against kaldi-native-fbank, token table and inline marks, greedy search.
    `OfflineTransducerEngine` (ONNX Runtime, one pass over the open segment per second of new
    audio, paced by what the last pass cost) gives sherpa-onnx's greedy text on nine LibriSpeech
    clips with Peel 46 MB; test pack directory `~/.cache/cleverkeys-test/transducer-pack/`.
    Registered on the research branch and run on the Pixel 8 Pro 2026-12-30 (§14): 8 errors of 353
    against Moonshine tiny's 14, peak memory 458 against 624 MB, but a pass costs a median 0.6 s
    (twice the simulation; 1 in 4 over a second) and a forced cut at the 10 s cap writes a full
    stop and a capital in mid-sentence. Same day (§14.5): feature frames are reused, the encoder
    is 84 % of a pass, and with two threads and the arena on (the default since §14.6) a pass is 308 ms median with
    none over a second (peak 541 MB); a forced cut in mid-speech no longer ends a sentence
    (`withoutClosingSentenceMark`, both engines; costs a full stop when the cut is a real
    sentence end with no pause after it). Native heap 8 MB after every close with the arena on
    (§14.6), so two threads with the arena on is now the engine's default; one thread for the
    decoder and joiner saves 23 % CPU and is the default too, spinning off and a 15/20 s
    segment limit were measured and not adopted (§14.7). Spec section written. Saga `.202`
    (§14.8): same text, Peel pass 126–138 ms, peak 430 MB, native heap flat; Moonshine tiny is
    faster per pass there. Galaxy S8+ `.152` (§14.9, Snapdragon 835): both engines run at about
    one core per second of audio, peak 380 MB, Peel pass 471–649 ms and segment close 1.5–2.0 s
    against Moonshine tiny's 539–578 ms and 4.0–4.2 s; the same without the debuggable flag
    (§14.10). Peel and its base model are Apache-2.0 (§14.10), so a pack may ship. Next: a
    person speaking. The pack builds (2027-01-01: `build_voice_pack.py --variant peel-listen-1`,
    pinned, reproducible, Apache LICENSE + change notice; not published); then publishing it,
    licence list entries for the three ports,
    `RELEASE_RECORD.md` row 787 (says only `stt/moonshine/` names an engine) and the
    spec `docs/specs/voice-input.md`. A deeply nested `streaming_config.json` can overflow
    Android's org.json in the Moonshine factory too (review 2026-12-30, not fixed there).
    TinyASR in the same engine (2027-01-01, §16): a second search loop (`TinyAsrGreedySearch`,
    engine version 2) and `build_voice_pack.py --variant tinyasr-<language>` for en es it pt de fr
    ko lt lv kk ky, since 2027-01-02 also ja zh-hans zh-hant th lo (ids `<language>-tinyasr`, declared GPL-3.0, both licence texts inside); each is
    within two words of the reference text on its export's test clip on the JVM (the INT8 exports are
    unstable to tiny input changes). The exports' model cards say Apache-2.0, their LICENSE files
    GPL-3.0: maintainer may want to choose. Pixel 8 Pro, files fed in (§16): live text 33 of 432 errors
    (es) and 54 of 431 (de) on Common Voice, as the reference; median pass 299 and 222 ms, none over
    1 s; load 6.6–6.8 s, mostly ORT's memory planner (quadratic buffer search in sequential mode); the
    encoder session is now created in parallel mode, which skips it; peak memory
    697–732 MB from 307 MB before the load, above Peel and Moonshine tiny.
    **Open decision, maintainer: load time or CPU (§16, Pixel 8 Pro, 2027-01-02).** Parallel mode (the
    default now) loads the Spanish pack in 5.3–8.2 s instead of 9.6–14.4 s and uses 27–37 % more CPU while
    dictating, same errors and pass time; `plan=reuse` is the other side. Having both needs ORT's
    `enable_mem_reuse`, which its Java API does not offer.
    Owed: a CI test of the recurrent decoder (de, fr), a person speaking, accuracy for
    anything but en/es/de, lo and zh-hant on a phone (ja, zh-hans and th ran there with one clip each),
    all five read by someone who knows the
    language (live text there commits character by character, `SpeechUnits`, 2027-01-02), German nouns lowered at a segment start in
    mid-sentence (`VoiceTextPlanner.caseFirstWord`), publishing.

### Test phones

Addresses verified 2026-12-03 (`adb -P 5038 devices`: all five attached; DHCP leases; rediscover with `nmap -sn` and `getprop ro.product.model`).
Pixel 8 Pro on 2026-12-29: `192.168.0.31:37767` (wireless-debugging port, nothing on `:5555`; found with `nmap -p 30000-49999`); from 14:45 EST the same day it also answered on `192.168.0.31:5555`. New lease on 2026-12-30 about 04:00 EST: `192.168.0.252:5555` (maintainer).
Addresses on 2026-12-24 (all on `:5555`, `adb -P 5038 connect`): Note10+ `192.168.0.111`, Pixel 11 Pro `.168`, Pixel 8 Pro
`.210`, Sagas `.83` (rooted) and `.202` (opens Chrome about every 10 min for a car inventory poll: do not disturb it). Older ones:

EVERY phone answers on `:5555`: Pixel 8 Pro `192.168.0.196` (2026-12-16; GrapheneOS since 2026-12-08, Android 17,
sandboxed Play; `.105`, `.188` and `.149` earlier, `.216` its stock-Android lease; on the default adb server too), Pixel 11 Pro `192.168.0.168` (new 2026-12-08;
paired with this box, NO :5555: wireless-debugging port only, `37595` on 2026-12-11, `38423` on 2026-12-16, rotates; `adb -P 5038 connect`), Galaxy Note10+ `192.168.0.55`, Sagas
`192.168.0.83` (ROOTED, `persist.adb.tcp.port=5555`), `192.168.0.224` (was `.144` until 2026-12-04; same phone, its agent-sharing log continues) and `192.168.1.130`. From
this box use the second adb server: `adb -P 5038 -s <ip>:5555`. Unrooted phones keep 5555 until a
reboot; the host cron `~/git/termux-tools/tools/adb-pin-5555.sh` (list
`~/.config/adb-pin-5555.list`) re-pins them through the rotated wireless port after one, and with `serial=` on a list line follows a
phone to a new DHCP address (2026-12-09). **Check a
phone OUT/IN in `/sdcard/agent-sharing.md` on the phone** (append a row; other projects' agents use
the Pixel). `192.168.0.81` and `127.0.0.1:5555` are THIS HOST: never UI-test it. Never
`stop`/`start` a Saga; never reboot or clear app data; leave no trace; restore any setting you
change; keep the debug IME as the default during instrumented runs and never delete History rows
by timestamp. Play Protect blocks a DEBUG APK on the Pixel, the Note10+ and `.1.130` unless
`settings put global verifier_verify_adb_installs 0` (maintainer approved for runs; restore it).
Recipes (exact text checks over CDP, synthetic swipes with `input motionevent`, per-phone
coordinates, older leases):
[test phones as of the move](../docs/history/todo-open-now-items-2026-12-01.md#owners-and-test-phones-as-of-the-move)
and the `test-devices` memory file.
