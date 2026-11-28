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

(appended after the run)
