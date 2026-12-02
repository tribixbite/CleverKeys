# Current work queue

Updated: 2026-12-01. Push state: read `git status -sb` (a hash written here went stale twice).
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

**Status 2026-12-01 (afternoon).** v2.0.0 is code-complete and NOT tagged (versionCode 20000); the
tag waits on the maintainer only (gates below). Last full results: pure 4,421 / mock 3,057 at the
r43 fixes; instrumented 1,714 run, 0 failed, 2 skipped on Saga .144 at `3bc1f5856`; r44 device
round all PASS on the Pixel, Note10+ and Saga .83 at `26c02ec67`
([r44](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-12-01-r44)).
Fable agents, 2026-12-01 afternoon (results):
1. **Leak filter (D1/D2):** blocklist first; then R1 (reject other languages' apostrophe-free
   contraction keys, English source only: 3–9 words per list) + a `ForeignLeakDriftTest` (~1 day);
   then R2 (English function words with no native evidence: 40–83 per list, needs review; loans
   such as `love`/`best` caught) one language first with the eval (2–3 days). All-source rules
   drop real words (sv `den`/`ny`, en `de`/`von` name parts), so English-source only. Junk sources:
   a `scripts/list_audit.py` review queue = rejected by Hunspell (lower and Cap) AND absent from
   kaikki.org Wiktionary for the language (top 5k: 1–4% flagged, about half real junk). Dry-run
   files: session scratchpad `fable-filter/run/`.
2. **Coverage audit (47 fix/feat commits since 11-29):** ~30 solid. Gaps, riskiest first:
   `31476ed8f` handle glue untested on a device; `4804f299e` instrumented only (chip half added,
   `ecf216b87`); the Chrome rotation chain (`af034b5fd`, `18cd9b577`, `4cb3fb9ad`, `b33f94c16`)
   pinned by source text only (add `RotationClampInstrumentedTest`, two methods); `f9e3473d6`
   source pin only; `c79e3520f` never seen red; `0b99cc3a6`/`b152d36bd` verify `scrollTo` on a
   mock; `07f5606bb` no instrumented launch with `EXTRA_FOCUS_KEY`. → agent, open.
3. **Samsung no-hint gesture nav: FIXED `4cedf342e`.** Cause: the first show after the keyboard
   process starts sizes the window before the 126 px bar inset arrives; an inset change now arms
   `WindowHeightRefit`. Pure tests fail with the fix neutralised. Device check pending (r45 S,
   checklist "Keyboard window").
4. **Start handle: no change** (`6def213d0`, tests pin it): dropping it at the next line's start
   already begins after the wrapped line's last character; mirroring the end-handle correction
   would remove the only way to start a selection WITH that character. Review of `31476ed8f`:
   suspected defect — after the end handle is corrected to the line end, a leftward move without
   lifting may stick, then jump to a word start or forward to a token's end (r45 W2 checks it).
5. **Docs:** scanner docs corrected (`9e68c4229`), this file split (`43f24b700`), CHANGELOG +
   release body + RELEASE_RECORD 2026-12-01 (1)–(5) (`2237ead46`, `98395c5b5`), stale refs
   (`99c175592`).

**r45** (`6def213d0`, evidence `build/dec01-r45-{note10,saga83,saga144}/`; Pixel not run: locked
behind its PIN): Samsung first show PASS 6/6 on the Note10+ (one refit line per show, keys above
the bar at 1 s); Saga .83 control 11/12 (one unexplained first show after install left the keys
under the pill for 3 s+, not reproduced in 11 tries). Tag refusal PASS on both phones; instrumented
on Saga .144: `ClipboardTagPanelErrorTest` 3/3, `NightModeKeyboardHeight…` 1/1,
`ClipboardLongEntryEditTest` 7/7; `ClipboardSoftWrapEditTest` 3 failed → the drag and handle parts
of `31476ed8f` did not hold on a device, Shift + arrow never selected in the entry editor (r44 too).
**Fixed `62567fdcc`** (correction on every drag move, caret handle corrected from the selection
change, the end handle told the clamp it chose, Shift+arrow routed to `extendEditSelection`);
Saga .144 `ClipboardSoftWrapEditTest` 12/12.
**r46** (`62567fdcc`, sha256 `3169541f…`, evidence `build/dec01-r46-{note10,saga83}/`): caret drag,
caret handle, end handle (to the line end and back without lifting), Shift + arrow, tap and typing
ALL PASS on the Note10+ (Android 12) and Saga .83 (Android 13). Not run on Android 14+, where the
caret handle forwards its touches to the field (the Pixel, API 37, once unlocked).
Platform behaviour, not ours: smart selection grows a long press to the whole URL; handles snap by
word at word-boundary wraps. Open (maintainer): Home/End in the entry editor go to the whole text's
start/end, not the visual line's (Android fields use the line); the nav key's `doc_home`/`doc_end`
corners do nothing there; a single Shift latch extends only the first arrow (same in Chrome).

A Fable review of the `im`/`cest` blocklist (decision D1) found:
- the rank gate cannot separate junk from genuine words (`gabs` 74 vs `cest` 64);
- `im` must also leave pt (151) and sv (141), not only fr/es/it;
- `nt`, `ive`, `ques` and `whats` are the maintainer's call;
- `AccentSpellingDriftTest` must be restructured, and fr/pt `.cklm` may need gated rebuilds;
- estimate about a full day; split: en first, then `im`.

### Release gates (maintainer)

Agent-side release documents are done; the F-Droid scanner problem is resolved in the repo
(`a9e4a6c14`, placeholders, no fdroiddata MR; recheck recipe in `.claude/skills/release-process.md`).
Before the tag: only these three.

- **M1** maintainer: soak sign-off on a minified release build. Covers items 8, 9 and 30 (real
  voice, TalkBack, RustDesk) and the manual checklist
  (`docs/plans/v2.0.0-manual-test-checklist.md`, incl. "Modifiers", Shift/Ctrl locks, the phone
  pad). Status: not signed off. [audit §5](../docs/audit/2026-10-31-v2.0-release-readiness.md)
- **M2** maintainer: string-review decision (item 10): ship with AI-reviewed strings or wait for
  a native review. Every string added since 2026-09-29 in 21 locales is agent-translated, including
  the late ones (`ctrl_lock` ×3, backup/clipboard size ×9, `multilang_pack_busy`, `gif_pack_busy`,
  `gif_key_panel_off`, Swiss spelling ×2). Status: not decided.
  [lists](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-11-28-evening)
- **M4** maintainer + agent: the tag sequence, with the full pure/mock suites and an instrumented
  run (A2) at the tag commit. emulator.wtf is out of credits (HTTP 402, billing is the
  maintainer's); since 2026-11-25 A2 runs on the phones instead. Status: waits on M1 and M2.
  [audit M4](../docs/audit/2026-10-31-v2.0-release-readiness.md)

### Agent and device work open now

- **A1** device: r45 checks of the two fixes after r44 (`4804f299e`, `31476ed8f`), not built or
  seen on a phone yet: long press a word on a wrapped URL's first line and swipe the end handle
  past the line end (selection ends after the last character, no repeated buzz); Shift+arrow
  selection unchanged; the tag panel's refusal line clears when typing.
  [after r44](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-12-01-after-r44)
- **A2** device: instrumented tests written but not run: `ClipboardSoftWrapEditTest` (end-handle
  swipe, caret drag) and `ClipboardTagPanelErrorTest`. Everything older ran in the Saga .144 full
  run at `3bc1f5856`. [after r44](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-12-01-after-r44)
- **A3** device: the rotation guard's end-of-guard word drop (`b33f94c16`) never ran on a phone
  (0 Chrome blurs in 35 r44 trials); covered by `RotationShowGuardTest` only. Check it at the next
  blur a round produces. [r44](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-12-01-r44)
- **A4** agent (lead): fold in the five pending Fable agents' results (status above).
- **A5** lead: CHANGELOG has no entry for `4804f299e` and `31476ed8f`, and
  `docs/RELEASE_RECORD.md` has no row for anything after "Additions 2026-11-29 (2)"; list in the
  2026-12-01 docs-pass report.
- **H** agent: repo health audit, work queue H1–H24 (todo/memory cleanup first, then CI, dead
  code, dedupes, dependency bumps, god-file splits). Resume at the first row not DONE.
  [audit](../docs/audit/2026-12-02-repo-health-audit.md#work-queue)

### Maintainer decisions (answered 2026-12-01 evening; work in progress)

- **D1 blocklist: GO, English first, then `im`.** Also drop `nt` (de/es/fr/it/pt/sv) and fr `ive`;
  `ques` (en) and `whats` (pt) only after a web check. Maintainer conditions: no word people may
  actually want to swipe is removed; swipe accuracy must not drop for any language (measure it);
  removing English words from other languages may help swiping; audit 1- and 2-letter junk and
  confirm one-letter words are never swipe targets. DONE `457e9b874`, `f3b74626f`: en `cest`;
  `im` fr/es/it/pt/sv; `nt` de/es/fr/it/pt; fr `ive`. Replay: no top-1/top-3 drop except the `im`
  traces themselves. Held back (maintainer may overrule): en `jai` (name, jai alai; AOSP lists it),
  sv `nt` (chat `inte`, 27/29 tokens). Kept after web check: `ques`, pt `whats`. One-letter words
  WERE swipe results (`a` top-1 2/6,277): fixed `f7b78bc88`. The typed-apostrophe side effect
  (French-only `i'm` → `ibm`, English-only `c'est` → `best`): fixed `53cd22514`. Its cost (en+fr
  `dom't` / `c'esst` left as typed) DONE 2026-12-02: `ApostropheContractionRoute` (en+fr and fr+en
  `dom't`, `do'nt` → `don't`, `c'esst` → `c'est`). List-audit follow-up 2026-12-02: de `ber`
  dropped; it `dall`/`sull` (elision clitics, like `dell`/`nell`) and `piú` (acute house style)
  kept on review (foreign-leaks note, "List-audit follow-up"). Device checks 1–12: `docs/eval/2026-12-01-foreign-leaks.md` "Device checks for the lead" (r47).
- **D2 leak filter: R1 (other languages' apostrophe-free contraction keys, English source) +
  `ForeignLeakDriftTest`**, with the frequency of every dropped word reviewed and sanity-tested by
  the agent. R2 not approved. **Junk queue `scripts/list_audit.py`: build now** (Hunspell AND
  kaikki.org Wiktionary). DONE `d63e85b8e` (R1 +
  `ForeignLeakDriftTest`), `513635212` (`scripts/list_audit.py`; 456-row queue in
  `docs/eval/2026-12-01-list-audit/`, nothing applied: maintainer review). R2 replay: no gain.
- **D3 keep** a typed space before `.` (never swallow what the user typed).
- **D4 targetSdk:** raise it right after the 2.0 tag (first thing in 2.1, full instrumented run).
- **D5 clip delete:** NEITHER a single-row delete nor a bulk delete empties Android's clipboard
  (the Clear Clipboard key does that). DONE `4d9868da6` (mock test, fail-first); device check in r47.
- **D6 sentence un-learning:** correct as is.
- **D7 Home/End in the clipboard entry editor:** the visual line, like Android fields (Shift
  selects to it); the nav key's Document Start/End corners (`doc_home`/`doc_end`, Ctrl+Home/End)
  go to the whole entry's start/end there and select with Shift. DONE `fb5e29b72` (pure 9, mock,
  instrumented 16/16 at API 34/37); device check in r47. Open: custom short-swipe commands
  `home`/`end` still go to the app behind the editor (`CustomShortSwipeExecutor`); RTL untested.
- **r47 device round (2026-12-01 night, APK `0fff077c`, HEAD `38522631b`):** Note10+ E (editor
  Home/End/doc keys, 3/3 each) and C (clip delete, 4 paths) PASS; Saga .83 E PASS 9/9 and D PASS
  except item 4; Pixel C PASS 3/3 and D PASS except `IVe`. Found and fixed: Shift + Document
  Start/End in an app only moved (`ed8a732ec`); French-only `IVe` → `Vie` (`d2668e051`); `NT` →
  `NE`/`MT`/`NY` (fr/it/pt/es) and `N'T` (en) (two-letter acronym rule, this round). Evidence
  `build/dec01-r47-{note10,saga83,pixel}/`. Not run: item 9 on Russian/Greek/Bengali layouts.
- **r48 (APK `f4317673`, HEAD `f2c4bf5a7`):** Note10+ and Saga .83 K1–K4 all PASS: Shift + Document
  Start/End selects in Chrome (3/3 each), Roman numerals/ordinals kept (fr `IVe` `XIXe` `Ier` `XIX`,
  en `XIX` `IVth`), `NT` kept in fr/it/pt/es/en, `TV`/`UK` kept, `TEH` → `THE`, English regressions
  pass. The `TEH` → `THE` seen with only fr/it/pt/es active (evidence `build/dec01-r48-*/`): DONE
  2026-12-02 (agent; commits in `docs/RELEASE_RECORD.md` "Additions 2026-12-02 (2)"): the lists hold
  `the`; `word_origins_<lang>.tsv` + one correction-target view (`autocorrect/CorrectionTargets.kt`)
  stop corrections into an inactive language, the I capital needs English. Device check pending
  (alone: `TEH` → fr `T'EN`, es/it `TE`, pt `TEM`, never `THE`; Italian `i` kept; fr+en `teh` →
  `the`). Open for the maintainer: review `docs/eval/2026-12-02-correction-origins.tsv`; the
  English list is not tagged yet (TODO in `scripts/build_correction_origins.py`); English words
  under the 64-step gap stay targets (es/it/pt `wiht` → `white`).

Decided, listed so they are not asked again: the To-dos default "Active only" filter keeps the
tinted icon (2026-12-01); the space-bar caret slider is not changed for 2.0 (2026-11-29); the
Pixel's risen word counts stay as they are (2026-11-28); Auto-Detect's comparative rule is closed
for 2.0 after three failed registrations (2026-11-28); a name typed as the first word of a message
is stored lowercase by design (carried question, 2.1 roadmap 9).

### Numbered items (1–42)

Full text of each as of 2026-12-01:
[`todo-open-now-items-2026-12-01.md`](../docs/history/todo-open-now-items-2026-12-01.md) (`#item-N`).
Closed: 1, 5, 11, 13, 16, 18, 23, 26, 28, 29, 38, 39, 40, 41 (superseded by `68d977a14`), 42.

2. [ ] maintainer: Persian (#186/#61), built and Pixel PASS 2026-10-23. Left: native review of
   the fa pack and 4 possibly over-dropped words; swipe quality unvalidated; half-space
   completions for a joined prefix (TODO); أ ؤ إ gestures not device-checked; the two Central
   Kurdish boards declare no language.
3. [ ] device + maintainer: clipboard Select/⋮ with TalkBack (not drivable over adb); #181 glyph
   filter on a GMS-free phone (`Issue181NoFontProviderTest`; no such phone or image available).
4. [ ] device: leftovers of the plan's device checks. Not run: continuous swipe with auto-space
   off and interrupted phrases, media-only clip, font-scale entries, fa/hu pane page arrows.
6. [ ] device + maintainer: RustDesk / blind fields. Maintainer PASS 2026-10-26. Left: the
   swipe-correction tap fix `691aa8cf` in a RustDesk session, a RustDesk remote terminal, AVNC.
7. [ ] device: one real app that RETURNS process-text on a phone (proven on emulators only).
8. [ ] maintainer: the soak (M1) → ARC-063 narrow the blanket R8 keeps → tag decision. `yo` → `to`
   belongs to item 17.
9. [ ] agent + maintainer: pre-tag checks. Full checklist 2026-11-09: 43 pass / 5 fail / 3 partial /
   12 not run (per-row state in the item's text). Left: a human `d'être` swipe (item 35), the spoken TalkBack
   pass, voice, a GIF tap into an editor that accepts content, autofill inline (needs a test
   autofill service); maintainer: suffix/template/continuous feel.
10. [ ] maintainer: ONE native-speaker review of every string added since 2026-09-29, 21 locales
    (= M2). Sheets `docs/i18n/review/2026-11/<locale>/`; three AI reviews done and imported
    (`docs/audit/2026-11-23-translation-*.md`), 45 native-speaker questions open. Strings added
    after the 2026-11-22 export are not in the sheets (listed under M2).
12. [ ] maintainer: targetSdk stays 34 for 2.0 (decided); bump later (= D4). Prerequisites:
    edge-to-edge insets in 13 of 15 activities and `values-id` (35), predictive-back pass (36),
    no large-screen orientation opt-out (37).
13b. [ ] agent → device: noisy-channel autocorrect ranking (default since 2026-10-19, device
    PASS). Left: Arabic prefixes, pending an Arabic eval (TODO).
13c. [ ] agent: code-quality audit 2026-10-20, every row fixed or moot; its late device checks PASS
    2026-11-20 and the Monet seed is fixed. Nothing listed as left; can be closed.
14. [ ] maintainer: GitHub close comments and PR reviews, 48 drafts in
    `docs/audit/2026-10-25-github-drafts.md`. Held until v2.0.0 is tagged; re-check each against
    the tag, maintainer approves per item, nothing is posted by an agent.
15. [ ] maintainer: deferred review items: summon-after-hide wording
    (`docs/specs/keyboard-minimize.md`), #175 swipe-to-delete's TalkBack "Delete" action (item 3).
17. [ ] RTX: short-word CTC fine-tune (`ad`/`wet`, `yo` → `to`). Kit
    `ml/rtx-kits/17-short-word-ctc/`, prep checks PASS 2026-11-05. Next: run it on the RTX box.
19. [ ] RTX: Bangla dictionary + mark/conjunct geometry, then a model/pack; ARC-061 fixture. Kit
    `ml/rtx-kits/19-bangla-pack/`. Blocked on a layout decision; open TODO the `ক্ক` conjunct.
20. [ ] unowned roadmap → 2.1 roadmap 1.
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
    rows; native review of its 24 strings (item 10).
32. [ ] device + maintainer: voice engine follow-ups. Left: a low-RAM phone (843 MB RSS with the
    small pack on a Saga), optional JNI purge of ~90 MB; a person's voice and a noisy room for
    small.
33. [ ] agent (2.1): pack library → 2.1 roadmap 1.
34. [ ] device + maintainer: default look, Aurora, animated scenes. Left: the maintainer's verdict
    on look/aurora/scenes/motion; fresh install, upgrade-keeps-theme, custom-theme delete,
    per-layout gap, picker, key-press preview, theme commands, layers after rotation.
35. [ ] device + maintainer: French/Italian elisions. Left: a human `d'être` swipe; no table
    offers `po'`; the it/fr/es/pt/sv lexicons have no one-letter word (adding `e è a o i` failed
    its pre-registered gate; parked patch in the eval doc).
36. [ ] device: "Space before opening punctuation". Left: a human run; translations (item 10).
37. [ ] maintainer: accent misspellings dropped from fr/es/pt/de/sv/it. Left: a native review of
    the keep/drop calls (sv colloquial keeps `assa`, `sä`, `ör`, `na`, `ma`, `ra`, `at`); not
    device-checked. D1 would change `AccentSpellingDriftTest` and maybe fr/pt `.cklm`.

### 2.1 roadmap

Consolidated 2026-11-29 ([text](../docs/history/todo-status-2026-10-31-to-12-01.md#status-2026-11-29));
numbers 1–11 are that list's (its 9 moved to the end there too). 12 collects lines added in other
blocks that the consolidation did not carry; they were NOT re-checked on 2026-12-01, so read the
linked block before starting one.

1. Features: toolbar row above the keys and card-grid clipboard
   (`docs/plans/2026-10-05-recommended-features-and-gaps.md` §4.4, §4.5; #175(3)/#80(3)); pack
   library, several dictionary/voice packs per language (§3.2, item 33); item 20 (at-rest
   clipboard encryption, dwell picker after measuring, spline trail after a benchmark, opt-in
   floating quick-action button); CHANGELOG `[Unreleased]` (50k dictionaries for 20 languages,
   model quantization, Spanish `es.cklm`).
2. RTX: items 17 and 19.
3. Known issues of 2.0: (Samsung no-hint gesture-nav padding fixed `4cedf342e`, device check
   pending); a confirmation before a shared or opened ZIP imports as a GIF pack; removing the
   primary language's pack leaves it selected with no dictionary.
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
8. CI: the CTC replay tests skip on x86 CI.
9. Maintainer questions carried: a first-word name is stored lowercase (by design, bites German
   nouns) — D4 and D5 answered, see the decisions block.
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
    - stale Config outside the keyboard (clip captures, `applyHistoryLimits`), the GIF "replace
      pack?" dialog lost on rotation, a second import mid-import refused with a log line only, a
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
14. Audit leftovers: the 2.1 list of `docs/audit/2026-12-02-pre-tag-audit.md` §2 (space before the
    worker finished sweeps on the main thread, learned-pair store mismatch, `win10` learns `win`,
    origin tables for English and imported packs, source-scan-only fixes, skipping release-record
    anchors) and the 11-25 review's §4 minors (`docs/audit/2026-11-25-pre-tag-review.md` §4, about
    45 items: GIF paging without `ORDER BY`, clipboard Toasts, `de_DE_frami` from `master` …).

### Test phones

Addresses on 2026-12-01 (DHCP leases; rediscover with `nmap -sn` and `getprop ro.product.model`).
EVERY phone answers on `:5555`: Pixel 8 Pro `192.168.0.216`, Galaxy Note10+ `192.168.0.55`, Sagas
`192.168.0.83` (ROOTED, `persist.adb.tcp.port=5555`), `192.168.0.144` and `192.168.1.130`. From
this box use the second adb server: `adb -P 5038 -s <ip>:5555`. Unrooted phones keep 5555 until a
reboot; the host cron `~/git/termux-tools/tools/adb-pin-5555.sh` (list
`~/.config/adb-pin-5555.list`) re-pins them through the rotated wireless port after one. **Check a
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
