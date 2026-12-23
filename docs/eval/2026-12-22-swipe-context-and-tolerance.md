# Sentence context, sloppy endpoints and modern words for swipes (2026-12-22)

The maintainer asked for three things after the keyboard bench
([2026-12-21](2026-12-21-keyboard-bench.md)): add the missing words, tolerate sloppy swipes, use the
sentence. This is what was measured, what ships and what does not.

| Part | Outcome |
|---|---|
| Dictionary | **Ships.** 269 modern words, none removed, no existing score changed |
| Sentence context (English) | **Ships.** Held-out swipes correct 92.05 % → 93.07 %, 45 fixed / 15 broken |
| Tolerance for a first/last letter on a neighbour key | **Rejected.** No setting gave a gain worth shipping |
| Geometric engine as a second opinion | **Positive, not wired.** 26 / 11 → 35 / 10 on top of context |

## Data and protocol

- Swipes: the FUTO val and test pools (12,318 human traces), minus the 198 traces the bench
  replays. They are token-weighted ("the" is the commonest target), as typing is. The 2026-09-26
  replay that failed the static LM weighted every distinct word equally.
- Contexts: up to three per trace, sampled from UD English-EWT train/test and the language model's
  held-out split. A trace's contexts are averaged, so the trace is the unit.
- Constants are picked on the tune half (hash of the trace id) and read once on the confirm half.
  The bench's own sentences are reported, never tuned on.
- Tool: `SwipeSentenceContextEval` (opt-in) writes the slates, `scripts/swipe_context_sweep.py`
  scores them. The first run was stopped at 6,091 traces once the tolerance answer was clear
  (5,943 with a dictionary word and a context); the second decoded 5,000 (4,733).

## Sentence context

`final + W · ln(P(w | prev) / P(w))`, with the row's backoff for an unlisted word.

| Model (confirm half, 2,929 traces) | Best W on tune | Correct | Fixed / broken |
|---|---:|---:|---:|
| none (as shipped before) | – | 92.05 % | – |
| `lm/en.cklm`, the tap model | 0.15 | 92.41 % | 13 / 3 |
| `lm_swipe/en.cklm` | 0.20 | **93.07 %** | **45 / 15** |

- The tap model keeps 20 continuations per previous word. After `the` or `to` nearly every word is
  then "unlisted" and looks alike. Lifting only that cap gives most of the gain.
- Text independence: on UD EWT contexts only, a raw-count model with the cap lifted (count ≥ 3) made
  25 fixes / 6 breaks on confirm, against 9 / 3 with a top-20 cap. On contexts from the training
  corpora's own held-out split it was 29 / 7, so some of that part is similarity of source.
- Two previous words (trigram) was not better: 39 / 15 against 35 / 11 for the full bigram on UD EWT.
- W is a real optimum: at 0.4 the tune half is at 48 fixed / 40 broken.
- The bar's top 8 words with rounded scores lose nothing on confirm against the raw top 20 (45 / 15
  both), so the step runs at commit, where the text before the cursor is current.
- Why the earlier verdicts differ: 2026-08-22 tested learned pairs, 2026-09-26 the capped model with
  distinct words weighted equally.

## Rare words and the joint weights (second round)

The context step as first shipped hurts rare words. About 74,000 of the 98,367 dictionary words are
not named by the model; each got the previous word's backoff, a penalty, while a listed rival got a
boost. On 1,286 synthetic swipes of rare words in held-out sentences it was right 86.47 % of the
time against 87.71 % without context.

Fix: `r = (seen + A) / (expected + A)` (`StaticContextLm.evidenceRatio`), where `expected` is how
often the pair would occur by chance. A word the corpus had no chance to show is neutral.

Tuning set (4,859 human swipes; 1,286 rare, 115 modern synthetic ones, words split by hash):

| Setting | Human | Rare | Modern |
|---|---:|---:|---:|
| Shipped (A 0, W 0.2) | 92.43 % | 86.47 % | 80.00 % |
| No context | 91.77 % | 87.71 % | 80.00 % |
| Rare-aware: A 0.1, W 0.2 | 92.48 % | 88.10 % | 80.00 % |
| Joint: gamma 0.7, beta 0.5, lambda 5.5, W 0.4, A 1 | 92.67 % | 88.65 % | 80.87 % |

A model that keeps the words the artefact filter drops (`docker`, `json`) scored the same (92.47 %,
88.10 % with the rare-aware setting) and was not adopted.

**Rule, written before the other held-out swipes were read.** They are read once, for these two
candidates only (`swipe_ranking_tune.py --fresh`):
- rare-aware ships if rare words improve and the 95 % interval of the human change is not entirely
  below zero;
- the joint weights ship instead only if they beat rare-aware on human swipes with an interval
  entirely above zero, and are not worse on rare words.

**Final read** (6,947 human swipes; 1,214 rare, 79 modern synthetic ones, words not in the tuning
half). Fixed / broken and the 95 % interval are against the shipped setting:

| Setting | Human | Rare | Modern |
|---|---:|---:|---:|
| Shipped | 92.35 % | 76.52 % | 70.89 % |
| Rare-aware | 92.36 % (19 / 19; −0.12..+0.14) | 78.09 % (20 / 1; +0.91..+2.31) | 75.95 % (4 / 0) |
| Joint | 92.46 % (38 / 30; −0.07..+0.29) | 78.25 % (24 / 3; +0.91..+2.55) | 75.95 % (4 / 0) |

Joint against rare-aware on human swipes: 32 / 25, −0.06..+0.26. So **rare-aware ships**
(`SwipeSentenceContext.PRIOR` 0.1, `WEIGHT` 0.2) and the joint weights do not. These swipes are now
read: a later tuning round needs new held-out data. The rare and modern swipes are synthetic, so
their levels say nothing about people; only the change between settings does.

## Sloppy endpoints: rejected

The first (or last) letter could be read off the key the finger landed on, at
`base + slope · extra distance`. Five cost settings for each end, top-1 changes on tune (confirm):

| Setting (base/slope/reach) | Start: fixed / broken | End: fixed / broken |
|---|---:|---:|
| 0.0/1.0/1.2 | 6 / 60 (4 / 58) | 3 / 51 (8 / 63) |
| 0.0/3.0/1.2 | 1 / 11 (2 / 16) | 1 / 16 (4 / 14) |
| 0.5/1.0/1.2 | 2 / 30 (3 / 40) | 2 / 33 (4 / 34) |
| 1.0/3.0/1.2 | 0 / 4 (0 / 10) | 1 / 4 (3 / 5) |
| 0.0/1.0/0.5 | 4 / 14 (2 / 11) | 1 / 12 (5 / 12) |

Requiring the tolerant reading to win by a margin (0.25 to 3 nats) removed the breaks and the fixes
together. The reason is the word prior: once the first letter is negotiable, a frequent word one key
away beats the word that was drawn. The code was removed from the app.

## The geometric engine as a second opinion: measured, not wired

Adding `0.05 · ln(geometric score)` on top of context gave 35 fixed / 10 broken against 26 / 11 on
the confirm half (2,358 traces; 93.14 % → 93.55 %). It decodes in about 2 ms on the dev phone, but
every swipe would run both engines and keep the second one's index and word list in memory.
It does not fix `food → did`. Open: maintainer's decision.

## Beam width and prune key: measured, not changed

`SwipeSentenceContextEval.beamSearch` (`SWIPE_BEAM=1`) scores the target alone and repeats the search
under 24 settings; `scripts/swipe_beam_report.py` prints the table. 5,000 traces, 4,859 with the
target in the dictionary. Of 400 misses, 103 lack the target in the top 20 and **15 are search
errors** (the target alone outscores the winner, e.g. `premium` / `permit`, `google` / `hoddle`).

| Width | Confirm top-1 | Fixed / broken (tune, confirm) | With context (confirm) | Top 20 | Median search, dev phone, 1 thread |
|---|---:|---:|---:|---:|---:|
| 100 (shipped) | 91.78 % | – | 93.13 % | 97.73 % | 46.9 ms |
| 200 | 91.86 % | 4 / 0, 2 / 0 | 93.24 % | 98.22 % | 89.0 ms |
| 300 | 91.90 % | 6 / 0, 3 / 0 | 93.29 % | 98.31 % | 122.2 ms |
| 600 | 91.94 % | 7 / 0, 4 / 0 | 93.33 % | 98.35 % | 239.9 ms |

Twenty prune keys at width 100 (γ 0–0.9 × β 0.5–2.0): none beat the shipped 0.25 / 0.9882 on confirm;
large γ with large β collapses. A wider beam never broke a word, but it is worth its time only after
the search itself is faster (study row 2). The remaining misses are the model's or the ranking's.

## Dictionary

`scripts/dictionaries/en/en_supplement.tsv`: words newer than wordfreq's data (which ends in 2021 and
scores `chatgpt` 0), each with an estimated zipf in four steps. The estimates are judgements. Word
count 98,098 → 98,367.

The list was prompted by the bench's jargon set, which names 8 of the words. That set is therefore no
longer a blind test; `fixtures/jargon2.txt` was written afterwards and used as first written (it
turned out to miss `venmoed` and `venusaur`).

## The bench's replayed sentences, decoded on the JVM (report only)

18 of 30 before, 22 with context. Fixed: `off of`, `report reporter`, `eight right`, `noon non`.
Changed but still wrong: `everything`. Still missed: address, know, if, try, near, us, food (twice).
