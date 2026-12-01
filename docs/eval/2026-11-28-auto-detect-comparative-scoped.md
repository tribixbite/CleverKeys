# Auto-Detect Language: the comparative rule for a fixed pair scope (pre-registration, 2026-11-28)

Written and committed before any run on the TEST half. Nothing above "Result" is edited after the
first run; results are appended under "Result". This is the second registration of the rule;
the first, `docs/eval/2026-11-28-auto-detect-comparative.md`, failed on DEV and is unchanged.

## Why a second registration

The first registration required all nine pairs. On DEV no candidate was eligible: the best region
(R0 = 1.25, D0 ≤ 0.08) met every cell in seven pairs and failed in two, es+pt (the two profiles are
too alike: median 29 words, 38% of runs never switch, S-flap 4.08 per 1,000) and en+sv (4.3–4.7
wrong-way switches per 1,000 words of mixed text against a cap of 3.0). The maintainer asked for
the rule where it works.

## What was seen before this document (disclosure)

Everything in the first document's "Result": the baseline and all 84 candidates on the **DEV**
half, per pair. **Both choices below, the pair scope and the one candidate, were made after seeing
those DEV numbers.** They are therefore hypotheses fitted to DEV, and DEV cannot confirm them.

Why TEST still can: the TEST half (odd line ids) has not been read by any run of any rule — the
2026-11-26 sweep stopped before its confirm half, and the first registration stopped at DEV. No
number from it has influenced the scope, the candidate or the gates. Limits, as before: sentences
of one source document fall into both halves, so TEST is held-out sentences, not held-out
documents; the text is edited prose, not typed messages.

## The rule under test (fixed; nothing is selected on TEST)

Definitions (state machine, `a`, `b`, `n`, `s`, cells, named sentences N1–N3, gates G1–G5) are
those of the first document, unchanged.

- **Scope.** The comparative rule applies to every chosen pair the detector can score EXCEPT
  Spanish + Portuguese and English + Swedish (either order). Those two pairs keep the baseline
  (`confident = a ≥ s`). Of the nine eval pairs, in scope: en+es, en+de, en+fr, en+pt, de+fr,
  fr+es, de+sv; excluded: es+pt, en+sv. (The detector's other pairs, e.g. es+fr the other way
  round or pt+de, get the rule without having been measured as such; they are in the list of
  limits in the result.)
- **Candidate.** One: **C(D0 = 0.06, R0 = 1.25, N = 6)**, i.e. at the default sensitivity the
  window holds at least 6 words, the top language leads by at least 0.06 and scores at least
  1.25 times the other.
  Why this one among the DEV region that passes in scope (D0 ∈ {0.04, 0.06, 0.08} at N = 6,
  D0 ∈ {0.04, 0.06} at N = 7, C(0.08, 1.25, 5)): it is the middle of the region, so both D0
  neighbours at N = 6 and its N = 7 neighbour pass too, and its en+es median (6) leaves a word of
  headroom under G2's 7, where C(0.08, 1.25, 6) sits at 7. The first document's tie-break (lowest
  FS summed over nine pairs) would name C(0.08, 1.25, 6), at 1.10 against 1.15 per 1,000 summed,
  a difference of one switch in 20,000 words in one pair; that rule was written for nine pairs and
  is not used here.

## Gate (TEST, run once)

- **G1–G5 and N1–N3** exactly as in the first document, for the seven in-scope pairs (G3 and G4
  refer to the baseline on TEST; G5 over en+es, en+de and en+fr).
- **E1 excluded pairs.** For es+pt and en+sv, every cell of the scoped rule on TEST equals the
  baseline's (FS, away, median, never, back20, back median, S-flap, mix-wrong and the right-language
  share), at 0.6 and at each slider value reported for G5. In production the same is pinned by a
  test: an es+pt window that the comparative condition would switch does not switch.

All pass → the scoped rule replaces the baseline in production (default sensitivity unchanged,
no new setting or string). Any failure → production stays, recorded here. Nothing else is tried
on TEST.

## Code

```
AUTO_DETECT_EVAL_HALF=test AUTO_DETECT_EVAL_CANDIDATE=0.06,1.25,6 AUTO_DETECT_EVAL_SCOPED=1 \
GRADLE_GUARD_XMX=1536m GRADLE_GUARD_METASPACE=384m \
    scripts/gradle-guard.sh runMockTests -PtestClass=LanguageDetectionEvalTest -PgeoFull=true
```

`AUTO_DETECT_EVAL_SCOPED=1` applies the candidate through `LanguageDetector.comparativeApplies(pair)`
(the scope above) and checks E1.

## Result

### TEST (2026-11-28, `8c2ffcbf8` plus the scope hook; run once)

**The scoped rule fails its gate: G4 in en+pt and G2 in fr+es. Production keeps the absolute
rule.** Log in the session scratchpad (`test.txt`); reproducible with the command above.

| pair | rule | FS /1,000 | away | median | never | back20 | back median | S-flap | mix-wrong | verdict |
|---|---|---|---|---|---|---|---|---|---|---|
| en+es | baseline | 0.00 | 0.00% | > 40 | 71.7% | 93.0% | 10 | 0.17 | 1.33 | |
| en+es | C | 0.05 | 0.05% | 7 | 0.7% | 93.7% | 8 | 0.17 | 2.67 | pass |
| en+de | baseline | 0.00 | 0.00% | > 40 | 73.7% | 97.3% | 10 | 0.33 | 0.50 | |
| en+de | C | 0.10 | 0.18% | 7 | 0.3% | 97.7% | 7 | 0.33 | 1.33 | pass |
| en+fr | baseline | 0.00 | 0.00% | > 40 | 77.0% | 96.0% | 10 | 0.25 | 0.67 | |
| en+fr | C | 0.05 | 0.05% | 9 | 1.7% | 96.0% | 8 | 0.25 | 1.33 | pass |
| en+pt | baseline | 0.00 | 0.00% | > 40 | 64.7% | 95.0% | 10 | 0.25 | 0.17 | |
| en+pt | C | 0.20 | 0.16% | 7 | 0.0% | 96.0% | 7 | 0.25 | **3.17** | **G4 fails** (cap 3.0) |
| de+fr | baseline | 0.00 | 0.00% | > 40 | 77.0% | 95.0% | 10 | 0.25 | 0.50 | |
| de+fr | C | 0.05 | 0.10% | 7 | 0.0% | 95.3% | 10 | 0.25 | 1.33 | pass |
| fr+es | baseline | 0.15 | 0.15% | > 40 | 71.7% | 86.0% | 11 | 1.75 | 1.33 | |
| fr+es | C | 0.55 | 0.65% | **12** | 8.0% | 86.0% | 10 | 2.08 | 1.67 | **G2 fails** (median ≤ 10) |
| de+sv | baseline | 0.00 | 0.00% | > 40 | 79.0% | 95.3% | 10 | 0.08 | 0.33 | |
| de+sv | C | 0.00 | 0.00% | 6 | 0.0% | 96.3% | 8 | 0.08 | 1.00 | pass |
| es+pt | both | 0.10 | 0.23% | > 40 | 64.7% | 91.3% | 11 | 3.58 | 1.17 | E1 pass (identical) |
| en+sv | both | 0.00 | 0.00% | > 40 | 79.0% | 96.7% | 10 | 0.58 | 0.83 | E1 pass (identical) |

- G5: 0 violations in 66,034 detections. Slider, TEST (FS per 1,000 / median) at 0.40, 0.50,
  0.60, 0.70, 0.80, 0.90: en+es 8.65 / 6, 1.95 / 6, 0.05 / 7, 0.00 / 7, 0.00 / 8, 0.00 / 9; en+de
  4.60 / 6, 0.60 / 7, 0.10 / 7, 0.10 / 8, 0.05 / 10, 0.05 / 12; en+fr 2.85 / 6, 0.45 / 7, 0.05 / 9,
  0.00 / 10, 0.00 / 13, 0.00 / 18.
- N1–N3 hold for the candidate (the baseline fails N1 and N3, as on the device).
- E1: both excluded pairs equal the baseline in every cell, at 0.6 and at each slider value.

### What this means

- Five of the seven in-scope pairs pass every gate on text the rule had never seen, including the
  three the maintainer named: en+es (median 7 words against 72% of runs never switching, 0.05
  false switches per 1,000 words), en+de (7 words, 0.10) and en+fr (9 words, 0.05).
- The two failures are narrow and are in pairs that passed on DEV: en+pt has 3.17 wrong-way
  switches per 1,000 words of mixed text against a cap of 3.0 (19 switches in 6,000 words, where
  18 would pass; 1.50 on DEV), and fr+es takes a median of 12 words against a limit of 10 (10 on
  DEV). Both are what a fit to DEV looks like on new text: the scope was drawn around the pairs
  that failed DEV, and two borderline pairs moved across their lines.
- The gate was all-or-nothing by registration, so nothing ships. The TEST half is now used up for
  this rule and scope: a third scope (say, without en+pt and fr+es) would be chosen after seeing
  TEST and could not be confirmed by it.

### Disclosure found during the run

`LanguageDetectionEvalTest.measureAutoDetect` (the baseline's absolute rule at 0.6, first 20,000
tokens of each file, both halves together) runs with every `-PgeoFull=true` run of the class, so
it ran beside the DEV run and this one, and on 2026-11-26. "No run has read TEST" above is
therefore true of every candidate, scope and gate cell, but not of that baseline measurement; its
output was not read before the registrations and names no candidate.

### What a next attempt needs

- New held-out text (the `ood_test_<lang>.txt` files beside the held-out ones have not been used
  for Auto-Detect), or typed messages rather than edited prose.
- A decision the data cannot make: whether the mixed-text cap of 3.0 per 1,000 words (set by
  analogy with the false-switch cap, not from a measured cost) and the median ≤ 10 limit for
  non-English pairs are the right bars. With the maintainer's minimum scope (en+es, en+de, en+fr
  only) both halves pass every gate; that scope would have to be registered against new text.
- Or a better score, which would help the close pairs (es+pt, fr+es) that a lead cannot.

Kept in the code, unused by production: `LanguageDetector.comparativeApplies`, `leadsClearly`,
`DetectionResult.otherConfidence`, and the harness's `AUTO_DETECT_EVAL_SCOPED` mode.
