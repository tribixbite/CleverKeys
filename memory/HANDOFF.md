# HANDOFF — reference state and rules (trimmed 2026-12-03)

This file holds only what does not change from round to round: rules, standing decisions and
verification still owed. **Completed work is DELETED from this file, not struck through**; git
history is the record of what was done.

Where the rest lives:

| What | Where |
|---|---|
| Task list, release gates, 2.1 roadmap, test-phone addresses | [`todo.md`](todo.md) "Open now" |
| What was verified at the tag candidate, the tag steps | `docs/audit/2026-12-03-final-pre-tag-checklist.md` |
| Release gate detail (M4 full text, "Resolved") | `docs/audit/2026-10-31-v2.0-release-readiness.md` |
| ARC ledger; per-issue status | `docs/audit/2026-08-28-archive-verification.md`; `docs/audit/gh-issue-resolution.md` |
| Swipe engines as built (routing, scripts, imported packs, evidence tiers, shas) | `docs/specs/ctc-swipe-engine.md`, `docs/specs/ctc-architecture-and-multiscript-guide.md`, `docs/specs/geometric-swipe-engine.md`; the live per-script table is `src/main/kotlin/tribixbite/cleverkeys/swipe/ctc/CtcScriptSupport.kt` |
| Release procedure, F-Droid recipe (`metadata/fdroid/tribixbite.cleverkeys.yml` is a verbatim upstream copy: never add version blocks by hand) | `.claude/skills/release-process/SKILL.md` |
| This file before the 2026-12-03 prune ("HANDOFF §1" contraction follow-ups, "§2", "Verification owed" items cited by code comments); the 2026-08 → 11 sections ("HANDOFF §0", "§-1", "round N") | [`docs/history/handoff-as-of-2026-12-03.md`](../docs/history/handoff-as-of-2026-12-03.md); [`docs/history/handoff-2026-08-to-11.md`](../docs/history/handoff-2026-08-to-11.md) |

## Before you trust an entry below

Three claims inherited by the 2026-08-20 session were investigated and all three were false
(`SwipeResampler` "consumer-less", `CoroutineScopeLifecycleTest` "flakes in combined runs",
`ctc_bench` "never packaged"). Inherited claims decay; the cheap experiment beats the plausible
story. **Read the `N) <test>(<class>)` failure header, never the noisiest stack trace:**
`CoroutineScopeLifecycleTest` throws "boom" on purpose and was blamed for a year of flakes it
never caused. The header does not always start a line (stdout and stderr interleave), so search
for `[0-9]+\)` rather than `^[0-9]+\)`.

## Standing decisions (do not reopen or ask again)

- **ARC ledger:** ARC-063 (narrow the blanket R8 keeps) is done (`220a5c0d1`, in RC1 `00d738c41`;
  its one release-only bug fixed by `1c26302b4`). Do not
  reopen as pending: ARC-055 wiring, ARC-059, ARC-062, ARC-065, ARC-066, ARC-074, ARC-075,
  ARC-076, ARC-086–096, ARC-099–102, ARC-103, ARC-027/028/029 (tried and declined on replay
  evidence), ARC-071 and ARC-046; the ledger has each one's commit.
- **`finger_occlusion_offset` stays 0** (maintainer, closed 2026-11-18).
- **`swipe_context_rescoring` stays default-OFF permanently; no shadow mode** (maintainer,
  2026-08-26). The learned-context data's consumer is next-word prediction (tap to accept,
  opt-in). Do not re-derive: the eval and its retraction ledger are
  `docs/eval/2026-08-22-context-rescoring-first-replay.md`; `CtcReplayEngineSmokeTest.slateShapeHasNotDrifted`
  going red means re-baseline the eval, not "decoder broken"; harness `ContextRescoringReplayTest`
  (`-PreplayCorpus={device|ubuntu} -PreplayDecoys -PreplayMaxCtx`), corpora in
  `~/.cache/cleverkeys-corpora/`, never committed. Spec: `docs/specs/ctc-context-rescoring-and-tunables.md`.
- **Turkish stays tap + geometric** (dotless ı: 73.34 % a–z-projectable). Geometric cannot be
  removed first: it is the only swipe for scripts with no model or lexicon (kk/sr/hy/ka) and for
  a–z-incomplete layouts.
- **Maintainer decisions 2026-12-01** (full text
  [history](../docs/history/todo-status-2026-12-01-to-12-02.md#maintainer-decisions-d1-d7-and-rounds-r47r48-full-text)):
  D3 keep a typed space before `.`; D4 targetSdk right after the 2.0 tag (stays 34 for 2.0);
  D5 a clip delete never empties Android's clipboard; D6 sentence un-learning is correct as is;
  D7 editor Home/End = the visual line.
- **Also decided:** the To-dos default "Active only" filter keeps the tinted icon (2026-12-01);
  the space-bar caret slider is not changed for 2.0 (2026-11-29); the Pixel's risen word counts
  stay as they are (2026-11-28); Auto-Detect's comparative rule is closed for 2.0 after three
  failed registrations (2026-11-28); a name typed as the first word of a message is stored
  lowercase by design; configs from builds before v1.0.0 need no import fixes (2026-11-24).

## Rules that must not be broken

Code comments cite rules 1–5 by number ("HANDOFF rule 4"): never renumber them.

1. **No Yandex data** in any training run or shipped artifact: eval-only by licence. `ru-real`
   at 89.64 is better than everything else and permanently unusable.
2. **No FUTO weights or outputs** in anything we train or ship. Corpus and decode-algorithm
   lineage are the permitted inheritance; `NOTICE` states it correctly, do not "improve" it.
3. **Respect evidence tiers in prose.** "test-validated" = decoded on a sealed split whose read
   was spent from the ledger; everything else is val-only. Russian is val-only permanently (85.07
   in-dict top-1 on the eval-only Yandex valid-10k); it/pt/sv, el/uk/bg/mk/he and every imported
   pack are `PROVISIONAL`. Greek's 92.12 is a synthesis-holdout level and no number may ever be
   quoted for an imported pack. Quoting a val-only finalist's number as the ship model's is how
   the `sw2345` misattribution happened, twice.
4. **Never route a non-Latin script to CTC** without all three of: a per-script model, a
   per-script trie at the app's own frequency scale, and a golden fixture
   (`CtcScriptSupport`'s `init` enforces the last two for a ROUTED row).
5. **Do not touch λ, γ, β, γ_prune, β_prune.** Corpus-fitted; the published-preset control
   measured −2.3 pt top-1. λ is per lexicon SCALE (4.0 en-JSON / 2.0 CKDT), so a raw user knob
   would be wrong by 2× on the wrong asset; expose only a bounded offset if ever.
6. **CI emulator steps**: `reactivecircus/android-emulator-runner` runs each `script:` LINE as a
   separate `sh -c` (dash, no `pipefail`). Keep every `script:` a ONE-LINE call into
   `.github/scripts/emulator-ci.sh`; inline multi-line bash dies on line 1 and reports a
   misleading `adb: device offline` (about 32 consecutive red runs).
7. **Rebuild BOTH APKs before an instrumented run**: a stale app APK gives `NoSuchMethodError`
   for code you just wrote. Build, testing and device rules: `CLAUDE.md` and
   `.claude/skills/{build-and-tooling,ew-cli-testing,device-testing}.md`.
8. **Consult Fable** when stuck, unsure of the optimal approach, on complex tasks, and to audit
   new architectures or risky changes. It has caught: the `sw2345` misattribution, the layout
   census, `finger_occlusion_offset` classified by filename rather than behaviour, and a bulk
   hyphen extraction that would have destroyed 73 native French words.

## Verification owed

- **Tests never written** (from waves R1+R2, 2026-08-29): an instrumented pass through the
  injectable `userDictionarySource` seam (the ARC-081 adapter wiring is source-scan pinned only);
  an end-to-end typing test for the case-total user-word guard.
- **Russian CTC with `langpack-ru.zip` imported on a phone**: emulator and staged-pack runs are
  green (parity, routing, latency `CtcScriptLatencyMeasurementTest` 2026-09-03); a decode after a
  real pack import on the maintainer's device is not recorded.
- **The contraction collision-warning dialog has never been SEEN.** Its precondition is pinned
  (`CtcImportedPackInstrumentedTest.theCollisionScanSeesAnImportedPacksContractions`); the Compose
  dialog after a language re-selection with a real pack (nl) beside a bundled language is owed on
  the maintainer's device.
- **Manual, on the maintainer's device**: Settings → Input → Advanced Prediction Settings
  (Next-Word stays enabled when Context-Aware is off; Personalized Learning off dims the
  strength slider and the aggression dropdown, which must not open); Italian swipe; first-swipe
  warm-up; a pre-v1.6.0 backup import (no `neural_*` rows written); a pre-v1.1.86 upgrade
  (`migrateToLanguageSpecific` in `DictionaryManager.init`, ordering test-pinned, migration
  untested end to end).
- **Colemak and arbitrary user XML were never benchmarked** on CTC. Covered by design; the worst
  measured layout is German at 81.30 against geometric's ~77, so "Colemak ≥ geometric" is an
  inference, not a measurement. Say it that way.
- **`docs/ARCHITECTURE_MASTER.md` §1/§4/§5** and the data-flow diagram were rewritten from code
  by an agent whose bulk find/replace corrupted six settings docs mid-run (caught and redone by
  hand). Worth a read.
