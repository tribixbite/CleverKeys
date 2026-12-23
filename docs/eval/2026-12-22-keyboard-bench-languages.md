# Keyboard bench: German QWERTZ, French AZERTY, English Colemak (2026-12-22/23)

A short extension of the [English bench](2026-12-21-keyboard-bench.md): the same host app, injector and
guards, five keyboards, two phones, three new layouts. It is sized to find large differences and
CleverKeys' faults, not to rank apps that are close.

## Short answer

- **Tapping**: CleverKeys keeps up in German and in English on Colemak. In French it is behind all four apps,
  because it gets some accented words wrong (`idée → ide`, `musée → muse`, `clé → le`). The first two are a
  CleverKeys bug with a known cause.
- **Swiping**: CleverKeys is behind Gboard on whole sentences in German and French, and clearly behind all four
  on Colemak (83 % of words against 96 to 100 %). Part of the Colemak gap comes from the bench's artificial strokes.
- **German nouns**: CleverKeys never capitalised one; the other four did for 93 to 100 %.
- **Misspelled words**: CleverKeys is level with the others in German and French, and ahead of Gboard on
  Colemak (34 of 40 against 22 of 40).
- Most other differences are too small for 15 sentences and 20 words to settle.

## What was measured

| | |
|---|---|
| Phones | Pixel 8 Pro (Android 17), Saga (192.168.0.202) |
| Layouts | German QWERTZ with ü ö ä keys; French AZERTY; English Colemak (all five apps offer it; Dvorak not run) |
| CleverKeys | 2.0.0 (200002), release build of develop `fb04cfda1`, arm64 sha256 `8e3faae3def18f3ef1758e2800264845ac3805ad7822398928d775aba88ecc5f`, same file on both phones |
| Gboard | 18.8.4.1022711984-beta (176125102) |
| SwiftKey | 9.13.21.4 (1236598848) |
| FUTO Keyboard | 0.1.30 (11751) |
| HeliBoard | 4.2 (4201) |

Per phone and app: 20 misspelled words, 15 sentences tapped, the same 15 swiped with synthetic strokes,
and for German and French 30 words swiped with recorded human traces. German on the Pixel also has 8
sentences with the umlauts typed as plain a, o, u.

- **Every app had only the tested language on.** FUTO has no language model for German or French
  ("Transformer Model (None)") and used its layout-agnostic swipe model there; for English it used "English v1".
- **Keys were calibrated per phone, app and layout** by probe taps, and each keyboard had to type a to z
  correctly before a cell counted. Every cell has a screenshot of the right layout (`*/shots/`).
- **Sentences and misspellings** (`scripts/kb-bench/fixtures/`) were written for this bench; the English
  ones are the first 15 and 20 of the English bench. **Human traces** are from FUTO's swipe-5 corpus
  (MIT), 30 per language drawn once with a fixed seed from its second half.

### How accents and apostrophes were typed

The same rule for every app:

1. A letter with its own key on all five keyboards is typed or swiped on that key: German ü, ö, ä.
2. Every other accented letter is typed as its base letter (é → e, ç → c, ß → ss).
3. The apostrophe is left out (`jaime`, `cest`); the keyboard has to add it.

"Exact" needs the right accents and apostrophes and ignores upper and lower case. "Accents ignored" is given
separately, and so are the capitals of German nouns.

### Reading the numbers

- The bracket is a 95 % interval from resampling whole sentences or words. At 0 % or 100 % it is a Wilson
  interval on the number of different items.
- **The second phone adds little independent evidence**: it repeats the same items, and most apps gave the
  same answers. A pooled "210 words" is 15 different sentences. The intervals allow for that.
- Taps ran before swipes of the same sentences, so an app that learns could gain (or suffer) from it. The
  order was the same for every app.
- The human traces are not blind for CleverKeys (its French contractions and umlaut handling were checked on
  this corpus), and FUTO publishes the corpus and may have trained on it.

## Results

Both phones pooled. Per-phone tables and every paired difference are in
[summary.md](2026-12-22-keyboard-bench-languages-data/summary.md).

### German, QWERTZ

| Test | CleverKeys | Gboard | SwiftKey | FUTO | HeliBoard |
|---|---|---|---|---|---|
| Misspelled word corrected | 34/40 85 % [70-100] | 33/40 82 % [65-98] | 34/40 85 % [70-100] | 36/40 90 % [75-100] | 36/40 90 % [75-100] |
| Tapped words, exact | 218/218 100 % [80-100] | 218/218 100 % [80-100] | 216/218 99 % [97-100] | 214/218 98 % [95-100] | 214/218 98 % [95-100] |
| Tapped words, accents ignored | 218/218 100 % [80-100] | 218/218 100 % [80-100] | 218/218 100 % [80-100] | 216/218 99 % [97-100] | 216/218 99 % [97-100] |
| Tapped nouns capitalised | **0/56 0 % [0-20]** | 56/56 100 % [80-100] | 56/56 100 % [80-100] | 52/56 93 % [81-100] | 52/56 93 % [81-100] |
| Swiped words, exact | 203/218 93 % [89-97] | 210/218 96 % [92-100] | 213/218 98 % [95-100] | 190/218 87 % [81-93] | 212/218 97 % [94-100] |
| Swiped words, accents ignored | 203/218 93 % [89-97] | 210/218 96 % [92-100] | 215/218 99 % [96-100] | 190/218 87 % [81-93] | 214/218 98 % [96-100] |
| Swiped nouns capitalised | **0/51 0 % [0-20]** | 56/56 100 % [80-100] | 56/56 100 % [80-100] | 50/54 93 % [81-100] | 51/55 93 % [81-100] |
| Swiped sentences, exact | 17/30 57 % [33-80] | 26/30 87 % [70-100] | 25/30 83 % [63-100] | 11/30 37 % [13-60] | 24/30 80 % [60-97] |
| Human traces, words exact | 38/60 63 % [47-80] | 50/60 83 % [70-97] | 47/60 78 % [63-92] | 44/60 73 % [57-87] | 47/60 78 % [63-92] |
| Umlaut tapped as a/o/u (Pixel) | 8/9 89 % [62-100] | 9/9 100 % [68-100] | 1/9 11 % [0-38] | 8/9 89 % [62-100] | 8/9 89 % [62-100] |
| Umlaut swiped as a/o/u (Pixel) | 9/9 100 % [68-100] | 6/9 67 % [38-89] | 0/9 0 % [0-32] | 1/9 11 % [0-38] | 8/9 89 % [62-100] |

What the paired differences support: CleverKeys gets fewer whole swiped sentences right than Gboard
(-30 points [-50, -13]). On swiped words exact, and on misspellings, no difference from any app is
established. On human traces CleverKeys is last, but each interval reaches zero (Gboard -20 [-40, +0]).
Plain-vowel umlaut swipes are a CleverKeys strength against Gboard (+33 [+11, +62]) and FUTO (+89 [+62, +100]).
SwiftKey's 0/9 is inflated against it: it kept `fruh` and `schlussel` as typed in the tap set just before and
may have learned them.

The 30 human traces are a hard draw for CleverKeys: a Python copy of its decoder, which agreed with the phone
on 29 of these 30, gets 83.2 % of the 1,122 German traces of the corpus' second half (French 86.2 % of 1,034).

FUTO and HeliBoard tie on German taps because they made the same mistakes (`Komemn`, `offenen`, `grossen`):
both build on the same LatinIME code and dictionary.

### French, AZERTY

| Test | CleverKeys | Gboard | SwiftKey | FUTO | HeliBoard |
|---|---|---|---|---|---|
| Misspelled word corrected | 40/40 100 % [84-100] | 35/40 88 % [72-100] | 40/40 100 % [84-100] | 40/40 100 % [84-100] | 40/40 100 % [84-100] |
| Tapped words, exact | 200/210 95 % [92-98] | 210/210 100 % [80-100] | 210/210 100 % [80-100] | 208/210 99 % [97-100] | 208/210 99 % [97-100] |
| Tapped words, accents ignored | 204/210 97 % [94-100] | 210/210 100 % [80-100] | 210/210 100 % [80-100] | 210/210 100 % [80-100] | 210/210 100 % [80-100] |
| Tapped accented words, exact | **24/32 75 % [57-93]** | 32/32 100 % [74-100] | 32/32 100 % [74-100] | 32/32 100 % [74-100] | 32/32 100 % [74-100] |
| Swiped words, exact | 202/210 96 % [93-99] | 210/210 100 % [80-100] | 202/210 96 % [92-100] | 200/210 95 % [91-99] | 208/210 99 % [97-100] |
| Swiped words, accents ignored | 204/210 97 % [94-100] | 210/210 100 % [80-100] | 202/210 96 % [92-100] | 200/210 95 % [91-99] | 210/210 100 % [80-100] |
| Swiped sentences, exact | 22/30 73 % [53-93] | 30/30 100 % [80-100] | 24/30 80 % [60-100] | 22/30 73 % [53-93] | 28/30 93 % [80-100] |
| Swiped sentences, accents ignored | 24/30 80 % [60-100] | 30/30 100 % [80-100] | 24/30 80 % [60-100] | 22/30 73 % [53-93] | 30/30 100 % [80-100] |
| Human traces, words exact | 39/60 65 % [47-82] | 41/60 68 % [52-83] | 40/60 67 % [50-83] | 45/60 75 % [60-90] | 50/60 83 % [70-97] |
| Human traces, accents ignored | 41/60 68 % [52-83] | 41/60 68 % [52-83] | 40/60 67 % [50-83] | 47/60 78 % [63-92] | 50/60 83 % [70-97] |

What the paired differences support: CleverKeys is behind all four on tapped words (-4 to -5 points, none of
the intervals reaching zero) and on tapped accented words (-25 [-43, -7]). On swipes it is behind Gboard for
words exact (-4 [-7, -1]) and whole sentences (-27 [-47, -7]), and behind HeliBoard on human traces
(-18 [-33, -7]). Level with SwiftKey and FUTO on swipes as far as this sample shows.

### English, Colemak

| Test | CleverKeys | Gboard | SwiftKey | FUTO | HeliBoard |
|---|---|---|---|---|---|
| Misspelled word corrected | 34/40 85 % [70-100] | 22/40 55 % [35-75] | 26/40 65 % [45-82] | 32/40 80 % [60-95] | 32/40 80 % [60-95] |
| Tapped words, exact | 202/202 100 % [80-100] | 202/202 100 % [80-100] | 202/202 100 % [80-100] | 202/202 100 % [80-100] | 202/202 100 % [80-100] |
| Swiped words, exact | **167/202 83 % [74-90]** | 202/202 100 % [80-100] | 198/202 98 % [95-100] | 194/202 96 % [91-100] | 201/202 100 % [98-100] |
| Swiped sentences, exact | **7/30 23 % [7-47]** | 30/30 100 % [80-100] | 27/30 90 % [73-100] | 24/30 80 % [60-97] | 29/30 97 % [90-100] |

The same 15 sentences and 20 misspellings on QWERTY, from the English bench on the same two phones (CleverKeys:
its [rerun](2026-12-22-ck-rerun.md) with the newer build):

| Test | CleverKeys | Gboard | SwiftKey | FUTO | HeliBoard |
|---|---|---|---|---|---|
| Misspelled word corrected | 34/40 85 % [70-100] | 22/40 55 % [35-75] | 22/40 55 % [35-75] | 18/40 45 % [25-65] | 30/40 75 % [55-90] |
| Tapped words, exact | 202/202 100 % [80-100] | 202/202 100 % [80-100] | 202/202 100 % [80-100] | 202/202 100 % [80-100] | 202/202 100 % [80-100] |
| Swiped words, exact | 202/202 100 % [80-100] | 202/202 100 % [80-100] | 202/202 100 % [80-100] | 202/202 100 % [80-100] | 202/202 100 % [80-100] |

These 15 sentences are easy: every app was perfect on QWERTY, so a miss on Colemak comes from the layout.

What the paired differences support: CleverKeys is behind all four on swiped words (-13 to -17 points, no
interval reaching zero) and swiped sentences (-57 to -77). It corrects more misspellings than Gboard
(+30 [+12, +48]); against the other three no difference is established.

## Where CleverKeys lost

Target, then what it typed; the same on both phones unless noted.

- **German nouns are never capitalised**: `Milch` becomes `milch` everywhere. The other four write the capital.
- **German swipes that end in an English or neighbouring word**: `habe → have`, `ans → and`, `am → an`,
  `Milch → mich`, `arbeitet → arbeiter`, `Tee → te`, `Zug → tg` (Saga). Human traces: `zwei → two`,
  `sind → some`, `dann → dan`, `wurde → wie`, `auch → sich`. Dropping English words from the German
  dictionary is not a remedy: in the decoder copy it fixed 9 of the 1,122 traces and broke 10.
- **German misspellings**: `arbeiten → arbeit`, `zwischen → zeichen`, `fertig → fertigt`.
- **French accented words typed without the accent**: `idée → ide`, `musée → muse`, `clé → le`, `près → pres`.
- **French apostrophe**: `j'aime → jaime`, tapped and swiped (FUTO and HeliBoard do the same on taps).
- **French swipes**: `vingt → vont`, `pain → patron`, `il → \`. Human traces: `chance → change`,
  `mangane → l'année`, and wrong endings such as `fleurira → fleurir`, `certaines → certains`.
- **Colemak swipes**: `the → tn`, `she → sn`, `was → war`, `food → for`, `send → seen`, `be → )`.

## CleverKeys faults found

Fixed on 2026-12-23, after this run: 1 ([doc](2026-12-23-accentless-typing.md)) and 5. The rest are open.

1. **Accented words with a doubled letter lose the accent and a letter.** Typing `idee` or `musee` gives `ide` and `muse`. Cause:
   the "doubled-letter elongation collapse" in `WordPredictor.kt` (step 1.4) treats `ee` as a held key and
   runs before the accented word is looked up. By a count over the French dictionary, 743 accented words are
   exposed, among them `année`, `données`, `entrée`, `arrivée`, `durée` and `pensée`; German has 9
   when typed without the umlaut (`musse → muse`). Only `idée` and `musée` were seen on a phone.
2. **German nouns stay in lower case**, tapped and swiped.
3. **A short swipe between neighbouring keys can type a corner symbol**: `il` on AZERTY gave `\`, `be` on
   Colemak gave `)`. Seen with synthetic strokes only.
4. **The letter sequence `the` is weak on layouts with t, h and e in one row** (next section).
5. The German dictionary contains the misspelling `warscheinlich`.

## Is the Colemak swipe result real?

Partly. The synthetic stroke passes straight over h on its way from t to e, with only a slow-down to mark it.
CleverKeys' decoder relies on more than that. `scripts/kb-bench/stroke_check.py` runs a copy of the decoder
without a phone:

| | Words right |
|---|---|
| Bench strokes, QWERTY | 98/101 |
| Bench strokes, AZERTY keys, English words | 99/101 |
| Bench strokes, Colemak | 76/101 |
| 44 bench words on Dvorak, human traces | 96.8 % (mean over words) |
| The same 44 words on Dvorak, bench strokes | 83.3 % (mean over words) |

On Dvorak, people's `are` is read correctly 13 times in 13 and the bench stroke 1 time in 20. So the bench
understates CleverKeys on layouts with the vowels in the home row. It is not all the bench: people's own `the`
is right only 70 times in 103 on Dvorak and `this` 10 in 21, and the other four keyboards read the same
Colemak strokes well. No human Colemak traces exist to settle the size.

## Swipes that typed nothing

On the Saga some swipes were delivered but the keyboard typed nothing at all: Gboard lost four words in a row in
one German sentence and one more later, SwiftKey two on Colemak, and HeliBoard one (`very`, Colemak). The same strokes worked on the Pixel, so a
stall on the phone is likelier than a recognition error. They are counted as misses. Counted as right, Gboard's
German swipes would be 215/218 SwiftKey's Colemak swipes 200/202 and
HeliBoard's 202/202. No CleverKeys word was lost this way.

## Not measured

- Swipe replay on Colemak: no human traces for it.
- Dvorak on the phones, the Note10+ and the Pixel 11 Pro.
- Longer texts, other languages, and speed.
- No app or layout cell had to be skipped as unsupported: all five offer all three layouts with swipe.

## Reproduce

```bash
scripts/kb-bench/run_langs.sh pixel de            # phone, layout [keyboards]; the app must already show the layout
python3 scripts/kb-bench/langbench.py check       # fixtures against the dictionaries
python3 scripts/kb-bench/langbench.py score       # writes summary.md
python3 scripts/kb-bench/langbench.py qwerty      # Colemak beside the same items on QWERTY
python3 scripts/kb-bench/langbench.py misses cleverkeys
python3 scripts/kb-bench/stroke_check.py
```

Languages and layouts are set by hand in each app first. `kbbench.py` and the English results are unchanged.
