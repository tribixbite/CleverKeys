# The previous word in tap autocorrect (2026-12-22)

Question: does the word before the typed one help space-bar autocorrect choose between corrections?

## Data

`scripts/tap_context_pairs.py`, split into DEV and TEST:
- **gtc**: real typos of the GitHub Typo Corpus with the previous word of their own line. Technical
  text, written by people. Split by commit.
- **slip**: one synthetic key slip (neighbour key, swapped or dropped letter) in a word of held-out
  conversational and web text. Split by word.

Only typos whose target the dictionary holds, and which are not words themselves, count.
`ContextAutocorrectEval` runs the production `autoCorrect` on the shipped dictionary.

## Method

`cost − W · ln((seen + A) / (expected + A))`, for the choice between candidates only; whether to
correct at all is still judged on the winner's own cost. Two models: the tap model (`lm/en.cklm`,
20 followers per word) and the swipe model (`lm_swipe/en.cklm`, all of them).

## DEV: 9,725 typos (5,000 gtc, 4,725 slip)

Right without context: 4,089 and 4,246. Fixed / broken with it:

| Model, A | W | gtc | slip |
|---|---:|---:|---:|
| tap, 1 | 0.06 | 14 / 4 | 59 / 7 |
| tap, 1 | 0.1 | 16 / 4 | 69 / 15 |
| tap, 1 | 0.2 | 20 / 15 | 76 / 29 |
| swipe, 0 | 0.1 | 76 / 27 | 149 / 24 |
| swipe, 1 | 0.03 | 29 / 2 | 79 / 1 |
| swipe, 1 | 0.06 | 54 / 4 | 115 / 4 |
| **swipe, 1** | **0.1** | **65 / 9** | **141 / 14** |
| swipe, 1 | 0.15 | 76 / 16 | 161 / 30 |
| swipe, 1 | 0.2 | 88 / 26 | 170 / 46 |
| swipe, 1 | 0.3 | 100 / 42 | 177 / 79 |

Chosen: the swipe model, A 1, W 0.1. The next step up fixes 31 more and breaks 23 more, and a broken
correction costs the user more than a missed one. The model exists for English only, so the feature
does too. The other five languages ship only the smaller kind of model, which did little in English;
they were not measured.

## TEST, read once for the chosen setting

24,571 typos. Right without context, fixed / broken with it, right with it:

| Set | Typos | Without | Fixed / broken | With |
|---|---:|---:|---:|---:|
| gtc | 20,000 | 16,167 (80.8 %) | 234 / 48 | 16,353 (81.8 %) |
| slip | 4,571 | 4,132 (90.4 %) | 143 / 23 | 4,252 (93.0 %) |

Shipped. TEST is now read; a later change of the constants needs new pairs.

Phone check (Pixel 11 Pro, debug build of `e5728b4fa`, injected taps): `we ony have one` → "We only
have one", `it migh rain today` → "It might rain today", `nobel leace prize` → "Nobel peace prize";
`ony one left`, with no previous word, → "On one left".
