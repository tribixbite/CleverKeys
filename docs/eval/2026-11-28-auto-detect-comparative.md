# Auto-Detect Language: a comparative switch rule (pre-registration, 2026-11-28)

Written and committed before any run of a candidate rule on either half described below. Nothing
above "Result" is edited after the first run; results are appended under "Result".

## Why

`docs/eval/2026-11-26-auto-detect-threshold.md` found that no absolute threshold works: a
language's score (`LanguageDetector.calculateLanguageScore`: 0.6 × letter-frequency fit + 0.4 × the
share of its 20 common words present) is absolute and grows with the number of words, so at the
default sensitivity 0.6 most 40-word runs of the second language never switch. On the Note10+
(r23, 2026-11-27) a fresh field with `el perro de la casa es muy` stayed English: the TODO at the
threshold check in `WordPredictor.tryAutoLanguageDetection` (`d299d4a56`) records it. This document
tests a rule that compares the two chosen languages' scores instead.

## What was seen before this document (disclosure)

- The 2026-11-26 sweep of ABSOLUTE thresholds on the dev half (its table), with a simulation that
  had no weak return to the primary. Its confirm half was never run.
- Three windows scored on a device / in a throwaway test, en+es: `el perro de la casa es muy`
  es 0.31 / en 0.13; 18 Spanish words 0.48 / 0.27; 13 words of `la casa de mi madre…` 0.61 / 0.34.
  They shaped the grid below (a lead of about 0.2, a ratio of about 2 on clearly Spanish text).
- No comparative rule and no version of the production state machine with the weak return has
  been run on any corpus text. The baseline's cells below are not known either.

## Rules

Both rules run in the same state machine, a copy of `WordPredictor.addWordToContext` /
`tryAutoLanguageDetection` at `20760eb7d`: the window is the field's last 20 words; detection runs
after every word once the window holds 5; the detector scores the chosen pair only and names the
higher score's language (`top`, its score `a`; the other chosen language's score `b`); a switch
clears the window and the weak-return counters; each run below starts as a new field (empty window,
counters at zero). With `confident` defined per rule:

- on the secondary, `top` = primary and not `confident`: a weak run, counted when it is the first
  or when 5 new words came since the last counted one; any other detection resets the count;
- when `confident`, or at 2 counted weak runs: next-word moves to `top` if it is not there already.

**Baseline B** (production): `confident = a ≥ s`, `s` the user's sensitivity (default 0.6).

**Candidate C(D0, R0, N)**: `confident = a ≥ s  OR  (n ≥ N  AND  a − b ≥ D(s)  AND  a ≥ R(s) · b)`,
with `n` the words in the window, `D(s) = D0 · s / 0.6` and `R(s) = 1 + (R0 − 1) · s / 0.6`.
The rule is the same in both directions (as `confident` is today). A higher `s` raises all three
bounds, so for one window and state, a switch at `s` implies a switch at every lower `s`: the
slider keeps its direction (a higher value switches no more easily; its range stays 0.40–0.90 and
its default 0.6). Everything else is untouched: the chosen pair only, the weak return and its
5-new-word spacing, the fresh-verdict rule for bar adds, the per-field reset.

Grid: `D0 ∈ {0.04, 0.06, 0.08, 0.10, 0.12, 0.15, 0.20}`, `R0 ∈ {1.0, 1.25, 1.5, 2.0}` (1.0 = no
ratio condition), `N ∈ {5, 6, 7}`: 84 candidates, all at `s = 0.6`.

## Data and split

`~/.cache/cleverkeys-corpora/static-lm-eval/heldout_<lang>.txt` for en, de, fr, es, pt, sv (local
only), as in the 2026-11-26 document: a sentence is a line, its id the 0-based line index;
**DEV = even ids** (the half the 2026-11-26 sweep saw), **TEST = odd ids** (its unused confirm
half). Tokens `[\p{L}']+`, lowercased, in file order within the half. Limits: sentences of one
source document fall into both halves; the text is edited prose, not typed messages; the detector
has profiles for en, es, fr, pt, de and sv only, so **no non-Latin pair can be tested** (Auto-Detect
is not offered for such a pair, `LanguageDetector.canChooseBetween`).

Pairs (P + S): en+es, en+de, en+fr, en+pt, en+sv, de+fr, fr+es, es+pt, de+sv.

## Cells (per pair, rule and half)

- **FS / away**: the first 20,000 tokens of P in one stream from P: switches P → S per 1,000
  words, and the share of words after which next-word is on S.
- **median / never**: up to 300 consecutive 40-word runs of S (from the first 12,000 tokens), each
  a new field starting in P: the median words until the switch to S over ALL runs (a run that
  never switches counts as 41), and the share that never switch.
- **back20 / back median**: up to 300 consecutive 40-word runs of P, each a new field with
  next-word on S (the state right after a switch): the share back on P within 20 words, and the
  median words until the return (never = 41).
- **S-flap**: the first 12,000 tokens of S in one stream starting on S: switches S → P per 1,000
  words.
- **mix-wrong**: 200 segments of 30 words, alternating P and S (P first), each language's
  segments consecutive from the start of its half; one stream from P. A switch is wrong when it
  moves next-word to the language that is NOT the language of the segment the just-typed word
  belongs to. Wrong switches per 1,000 words. (Reported too: the share of words typed under
  their segment's language.)

## Named sentences (hard, part of selection and of the gate)

Each in a new field, sensitivity 0.6:

- N1 en+es `el perro de la casa es muy`: next-word is Spanish after `muy` (the 7th word).
- N2 en+es, en+de and en+fr, each sentence alone: next-word never leaves English —
  `i am going to the store to get some milk`, `see you at the party on saturday night`,
  `thanks for the help with the report today`, `what time do you want to meet for dinner`,
  `the weather is really nice here this week`.
- N3 en+es: after N1's seven words, `see you at the party on saturday night thanks for the help`
  (12 words): next-word is back on English at or before the 12th.

## Selection (DEV only, s = 0.6)

Every grid candidate and the baseline are run on DEV. Eligible: a candidate that passes G1–G4 and
N1–N3 below with DEV numbers (G3's reference is the baseline on DEV). Chosen: the eligible
candidate with the lowest sum of FS over the nine pairs; ties go to the lower en+es median, then
the larger N, then the larger D0, then the larger R0. No eligible candidate → the rule fails,
TEST is not run and production stays.

## Gate (TEST, the chosen candidate only, run once)

- **G1 false switches.** FS ≤ 2.0 per 1,000 words and away ≤ 2.0% in the five English pairs;
  FS ≤ 3.0 in the other four. Why a cap and not "no higher than the baseline": the baseline almost
  never switches at all (2026-11-26: 0.00–0.20 per 1,000, with 63–82% of second-language runs never
  switching), so only a rule as unresponsive could match it. 3.0 is the cap the 2026-11-26
  registration set; it is tightened to 2.0 where English is the primary (about one false switch
  in 500 words, with at most one word in 50 predicted from the other language). A detected switch
  moves the next-word language and where a bar add is filed only; the primary dictionary,
  autocorrect and the suggestions for the word being typed stay.
- **G2 switch latency.** en+es: median ≤ 7 words and never ≤ 5%. Every other pair: median ≤ 10 and
  never ≤ 10%. In every pair the median is below the baseline's.
- **G3 return to the primary.** In every pair: back20 ≥ the baseline's back20 − 2 points, and the
  back median ≤ the baseline's.
- **G4 flapping.** In every pair: mix-wrong ≤ max(baseline's, 3.0) per 1,000 words and
  S-flap ≤ max(baseline's, 3.0) per 1,000 words (the baseline's own count is that of a rule that
  rarely leaves the primary, hence the same 3.0 cap).
- **G5 slider direction.** For the chosen candidate, at every detection of the FS and the
  median/never streams of en+es, en+de and en+fr on TEST (states of the s = 0.6 run): for the
  slider steps 0.40, 0.45, …, 0.90, `confident` at a step implies `confident` at every lower step.
  Zero violations. (Reported too: FS and median per pair at 0.40, 0.50, 0.60, 0.70, 0.80, 0.90.)
- **N1–N3** hold.

All pass in all nine pairs → the candidate replaces the baseline in production (default
sensitivity unchanged). Any failure → production stays, recorded here. No second candidate is
tried on TEST.

## Code

`LanguageDetectionEvalTest.comparativeRule` (mock tier, opt-in):

```
AUTO_DETECT_EVAL_HALF=dev GRADLE_GUARD_XMX=1536m GRADLE_GUARD_METASPACE=384m \
    scripts/gradle-guard.sh runMockTests -PtestClass=LanguageDetectionEvalTest -PgeoFull=true
AUTO_DETECT_EVAL_HALF=test AUTO_DETECT_EVAL_CANDIDATE=<D0>,<R0>,<N> …same…
```

## Result

(appended after the runs)
