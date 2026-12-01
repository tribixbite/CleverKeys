# Auto-Detect Language: the comparative rule for English + Spanish, German or French (pre-registration, 2026-11-28)

Written and committed before any run on the text named below. Nothing above "Result" is edited
after the run; the result is appended under "Result". Third and last registration of this rule
for 2.0 (maintainer: no fourth try). The first two are unchanged:
`2026-11-28-auto-detect-comparative.md` (nine pairs, failed on DEV) and
`2026-11-28-auto-detect-comparative-scoped.md` (seven pairs, failed on TEST: en+pt mix-wrong 3.17
against 3.0, fr+es median 12 against 10).

## What was seen before this document (disclosure)

Everything in the two earlier results, i.e. the baseline and the candidate on BOTH halves of
`heldout_<lang>.txt`. **The scope and the candidate below were chosen after seeing those numbers**:
en+es, en+de and en+fr are the pairs the maintainer named at the start, and they passed every gate
on both halves; C(0.06, 1.25, 6) is the candidate of the second registration. The held-out files
can therefore confirm nothing more.

The confirmation text here is `~/.cache/cleverkeys-corpora/static-lm-eval/ood_test_<lang>.txt`
(Universal Dependencies test sets, surface text, one sentence per line: en EWT, es GSD, de GSD,
fr GSD, pt Bosque, sv Talbanken; `scripts/data/PROVENANCE.md`). **No Auto-Detect rule, candidate
or baseline has been run on these files.** Checked before writing this: `rg ood_test` over the
repository finds them in the static-LM builder and its eval documents, the apostrophe-context
kit and one sentence of the second document's result naming them as unused;
`LanguageDetectionEvalTest` reads `heldout_<lang>.txt` only (its three tests, including
`measureAutoDetect`). Seen of them for this document: their line and word counts only (`wc`: en
18,158 words, es 5,517, de 12,157, fr 5,999, pt 14,738, sv 16,031). They are a different source
from the held-out files (other documents, other genres), which the two halves were not.

## The rule under test (fixed; nothing is selected on this text)

State machine, `a`, `b`, `n`, `s`, cells, named sentences N1–N3 and gates G1–G5 as defined in the
first document, unchanged except for the sizes below.

- **Scope.** The comparative rule applies ONLY when the chosen pair is English plus one of
  Spanish, German or French, whichever of the two is the primary. Every other pair keeps the
  baseline (`confident = a ≥ s`).
- **Candidate.** C(D0 = 0.06, R0 = 1.25, N = 6).

## Text, sizes and minimums

Every line of `ood_test_<lang>.txt`, tokens `[\p{L}']+` lowercased, in file order. The files are
smaller than the held-out halves, so each cell takes what there is up to its old limit, and has a
minimum below which it does not count:

| cell | text | minimum |
|---|---|---|
| FS / away | all of P's tokens, up to 20,000 | 10,000 tokens |
| median / never | consecutive 40-word runs of S, up to 300, from up to 12,000 tokens | 100 runs |
| back20 / back median | consecutive 40-word runs of P, up to 300, from up to 12,000 tokens | 100 runs |
| S-flap | all of S's tokens, up to 12,000 | 4,000 tokens |
| mix-wrong | 200 alternating 30-word segments (3,000 tokens of each language) | all 200 segments |

**A gated cell under its minimum counts as a failure of its gate** (the rule is not confirmed, so
it does not ship); a shortfall is not made up from other text.

## Gate (run once)

- **G1–G5** for en+es, en+de and en+fr (English primary), with the limits of the first document:
  G1 FS ≤ 2.0 per 1,000 and away ≤ 2.0%; G2 median ≤ 7 and never ≤ 5% in en+es, median ≤ 10 and
  never ≤ 10% in en+de and en+fr, each median below the baseline's; G3 back20 ≥ baseline − 2
  points and back median ≤ baseline's; G4 mix-wrong and S-flap each ≤ max(baseline's, 3.0) per
  1,000; G5 zero violations of the slider's direction. The baseline is run on the same text.
- **N1–N3** hold.
- **R1 the other primary.** The scope also covers es+en, de+en and fr+en, which no earlier run
  measured. For each: FS (typing the primary only) ≤ 3.0 per 1,000 words, the first document's
  cap for a non-English primary, on all of P's tokens up to 20,000 — required where P has at least
  4,000 tokens, reported otherwise. Their other cells are reported, not gated: a limit of this
  confirmation, stated in the result.
- **E1 every other pair.** en+pt, en+sv, de+fr, fr+es, es+pt and de+sv: every cell equals the
  baseline's, at 0.6 and at each slider value reported (no minimum; identity, not a rate).

All pass → the scoped rule goes into production (default sensitivity unchanged, no new setting
or string). Any failure → production stays, recorded here, and the rule is not tried again for
2.0.

## Code

```
AUTO_DETECT_EVAL_HALF=ood AUTO_DETECT_EVAL_CANDIDATE=0.06,1.25,6 AUTO_DETECT_EVAL_SCOPED=1 \
GRADLE_GUARD_XMX=1536m GRADLE_GUARD_METASPACE=384m \
    scripts/gradle-guard.sh runMockTests -PtestClass=LanguageDetectionEvalTest -PgeoFull=true
```

The scope is `LanguageDetector.comparativeApplies(pair)`, changed to the scope above before the
run (it is not called by production).

## Result

### OOD text (2026-11-28, `c05826f17` plus the scope and the `ood` mode; run once)

**The rule fails its gate on one cell: G4 in en+de, 3.33 wrong-way switches per 1,000 words of
mixed text against the cap of 3.0 (20 switches in 6,000 words; 18 would pass). Production keeps
the absolute rule, and by the maintainer's instruction the rule is not tried again for 2.0.**
Log in the session scratchpad (`ood.txt`); reproducible with the command above. Every gated cell
met its minimum size (P 18,078 tokens; S 5,365 es / 12,000 de / 5,863 fr; 134 / 300 / 146
reaction runs; 300 return runs; 200 mixed segments).

| pair | rule | FS /1,000 | away | median | never | back20 | back median | S-flap | mix-wrong | verdict |
|---|---|---|---|---|---|---|---|---|---|---|
| en+es | baseline | 0.00 | 0.00% | > 40 | 54.5% | 89.7% | 10 | 0.37 | 1.50 | |
| en+es | C | 0.39 | 0.85% | 7 | 0.0% | 91.0% | 8 | 0.37 | 1.17 | pass |
| en+de | baseline | 0.00 | 0.00% | > 40 | 70.0% | 94.3% | 10 | 0.75 | 0.67 | |
| en+de | C | 0.33 | 0.37% | 9 | 1.3% | 95.3% | 7 | 0.67 | **3.33** | **G4 fails** (cap 3.0) |
| en+fr | baseline | 0.00 | 0.00% | > 40 | 67.1% | 96.7% | 10 | 0.34 | 0.33 | |
| en+fr | C | 0.00 | 0.00% | 8 | 2.1% | 96.7% | 9 | 0.34 | 1.67 | pass |

R1, the other primary (FS gated where P has ≥ 4,000 tokens; the rest reported):

| pair | P tokens | FS /1,000 | median | never | back20 | back median | S-flap (base → C) | mix-wrong (base → C) | R1 |
|---|---|---|---|---|---|---|---|---|---|
| es+en | 5,365 | 0.00 | 8 | 3.0% | 98.5% | 7 | 1.58 → 2.33 | 0.50 → 1.67 | pass |
| de+en | 12,039 | 0.17 | 7 | 3.0% | 95.7% | 9 | 1.42 → 1.67 | 1.17 → 3.33 | pass |
| fr+en | 5,863 | 0.00 | 9 | 1.0% | 95.9% | 8 | 0.67 → 0.75 | 0.33 → 1.00 | pass |

- E1: en+pt, en+sv, de+fr, fr+es, es+pt and de+sv equal the baseline in every cell, at 0.6 and at
  each slider value: pass.
- G5: 0 violations in 58,311 detections. Slider (FS per 1,000 / median) at 0.40, 0.50, 0.60, 0.70,
  0.80, 0.90: en+es 8.19 / 6, 2.16 / 6, 0.39 / 7, 0.28 / 8, 0.06 / 8, 0.00 / 9; en+de 5.92 / 6,
  1.38 / 8, 0.33 / 9, 0.11 / 10, 0.11 / 12, 0.06 / 13; en+fr 4.26 / 6, 0.50 / 7, 0.00 / 8,
  0.00 / 10, 0.00 / 12, 0.00 / 19.
- N1–N3 hold for the candidate (the baseline fails N1 and N3).

### What this means

- On text from another source, the rule again does what it is for: the switch comes at a median of
  7–9 words where the baseline leaves 55–70% of second-language runs unswitched, false switches
  on English stay at 0.00–0.39 per 1,000 words (cap 2.0), the return is as fast or faster, and the
  other primary behaves the same way. Of the gated cells, one misses.
- The miss is the mixed-text cell, by two switches in 6,000 words, in a pair (en+de) that had
  2.00 on DEV and 1.33 on TEST. The same cell is what failed in en+sv (first registration) and
  en+pt (second). Across three texts the candidate's mix-wrong in a pair of unlike languages
  ranges from about 0.8 to 4.5 per 1,000, so a cap of 3.0 sits inside the rule's ordinary spread,
  and which pair crosses it changes from text to text. That is a finding about the rule and the
  cap together, not noise to be argued away: with this cap the rule cannot be expected to pass
  reliably for any fixed scope.
- What the cell counts: a switch at a word whose 30-word segment is in the other language. That
  includes a late correct switch that lands a word or two after the writer changed language
  again, as well as a real flip inside a segment; the harness does not separate the two. Under
  the candidate the share of mixed-text words predicted in their own language rose in all three
  pairs (47–49% → 52–54%). The 3.0 was set in the first registration by analogy with the
  false-switch cap, not from a measured cost of a wrong-way switch.

### Closed for 2.0

No fourth registration (maintainer). For 2.1, the open questions are the ones above: what a
wrong-way switch on mixed text costs a user (to set that cap from something), a mixed-text cell
that separates late switches from flips, and a better score for close pairs. All held-out and
OOD-test text has now been read by this rule; a later confirmation needs new text
(`ood_dev_<lang>.txt` is unused for Auto-Detect, as are typed messages).

Kept in the code, unused by production: `LanguageDetector.comparativeApplies` (this scope),
`leadsClearly`, `DetectionResult.otherConfidence`, and `LanguageDetectionEvalTest.comparativeRule`
with its `ood` mode. Note: `comparativeApplies` now holds this document's scope, so the second
document's command no longer reproduces its seven-pair run.
