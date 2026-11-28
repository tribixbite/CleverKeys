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

(appended after the run)
