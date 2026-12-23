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
