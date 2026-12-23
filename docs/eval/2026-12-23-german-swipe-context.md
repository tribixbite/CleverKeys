# German swipes: sentence context (2026-12-23)

The language bench ([doc](2026-12-22-keyboard-bench-languages.md)) found German swipes that end in an
English or neighbouring word: `habe → have`, `zwei → two`, `sind → some`. Dropping the English words from
the German list fixed 9 of 1,122 human traces and broke 10, so it is no remedy. English swipes already use
the word before the cursor ([doc](2026-12-22-swipe-context-and-tolerance.md)); this tests the same for German.

## Rule, written before any German trace was decoded for this test

- Model: `build_static_lm.py --lang de --profile swipe`, the English profile unchanged.
- Constants: the English ones, unchanged (`WEIGHT` 0.2, `PRIOR` 0.1). Nothing is tuned on German.
- Data: every human trace of FUTO swipe-5 `german` and `qwertz` whose word is in the German list. The rows
  are in sentence order, so the word before a trace is the row before it. Sentence ends are not marked: the
  first word of a sentence gets a wrong previous word, which can only hurt the result.
- **Ships if** the 95 % interval of the change in correct words, both layouts together (bootstrap over runs
  of 20 rows), lies entirely above zero, and neither layout alone loses words.
- Second question, reported apart: a penalty `D` on words tagged as English in `word_origins_de.tsv`,
  chosen from 0.25, 0.5, 1, 2 on the first half of each file and read once on the second. It ships only if
  the second half's interval, on top of context, lies above zero.

## Result: context ships, the penalty does not

3,432 of the 3,859 traces have a word in the list. Python copy of the shipped decoder (it matched the
phone on 29 of the bench's 30 German traces), top 8, `scripts/swipe_context_lang_eval.py`.

| | Traces | Correct before → after | Fixed / broken | 95 % interval |
|---|---:|---|---:|---|
| **Context, both layouts** | 3,432 | 84.21 % → 85.61 % | 72 / 24 | +0.85 to +1.94 |
| `german` | 2,228 | 83.75 % → 84.96 % | 44 / 17 | +0.58 to +1.85 |
| `qwertz` | 1,204 | 85.05 % → 86.79 % | 28 / 7 | +0.76 to +2.76 |
| English penalty 1.0 on top of context, second half | 1,728 | 86.05 % → 86.46 % | 11 / 4 | 0.00 to +0.86 |

- The penalty's interval touches zero, so by the rule above it stays out. It is the better-looking of the
  open ideas; it needs new German swipes to be judged again.
- English words win only 68 of the 542 misses. Context fixes 13 of them.
- Fixed: `einen → einem`, `some → sind`, `for → die`, `worte → wurde`, `zeit → zwei`. Broken: `die → dir`,
  `am → an`, `fur → for`, `wird → with`.
- It helps only after a telling word. `ich habe` is 48 times as common as chance and `um zwei` 4 times, but
  `die zwei` is rarer than chance (0.65), so after `die` a swipe read as `two` stays `two`.
- Leakage: at most 87 of the 3,859 rows share a run of five words with the model's training text.

## In the app

`assets/lm_swipe/de.cklm` (815 KB), read by `SuggestionHandler.rankBySentence` as for English. The test
compared letter shapes only, so the order of two accent spellings (`musste` / `müsste`) never changes.
Space-bar correction still uses sentence context in English only; German was not measured.
The first word of a sentence, two-language slates and the geometric engine get no context.

## On a phone

Pixel 11 Pro, debug build of `6190d9709`, the bench's German sets; "before" is the bench's Pixel 8 Pro run,
so the phone differs too.

| | Before | Now |
|---|---:|---:|
| Swiped sentences, words right | 102/109 | 106/109 |
| Human traces, one word per field (no previous word, so no context) | 19/30 | 19/30 |

Now right: `milch`, `arbeitet`, `tee`, and `am` after `früh`. Still wrong: `Am → An` at a sentence start,
`ans → and`, and `habe → have`. `habe` is a coin flip: over 20 synthetic strokes the decoder prefers `have` by a
median 0.79, and `ich` is worth 0.79 to `habe`. `ans` trails `and` by a median 2.50, out of reach for context.
