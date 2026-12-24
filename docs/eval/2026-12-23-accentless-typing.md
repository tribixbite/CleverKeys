# Accented words typed without their accents (2026-12-23)

**Question.** The [language bench](2026-12-22-keyboard-bench-languages.md) typed French `idee` and `musee`
and got `ide` and `muse`. How many words does this hit, why did no test see it, and what fixes it?

## How it broke

1. 2026-07-13 (`1edeba1cf`, first released in v1.5.0): step 1.4 of `WordPredictor.autoCorrect` reads a
   doubled letter as a stuck key (`gamees` → `games`) and wins before the ranking runs. Its tests were
   English. French `musee` has been `muse` since.
2. 2026-11-21 (`a0f3958dd`): the accent cleanup dropped `idee`, `annee` and 311 other misspellings from the
   French list. As list words they had been kept as typed; now they reached step 1.4. The change was
   gated on swipe slates and on tap predictions, not on what autocorrect makes of the dropped words.
3. The accent tests (`SecondaryAccentAutocorrectTest`) used `tambien`, `fenetre`, `tres`: no doubled letter.

French words exposed to step 1.4, counted on the shipped lists: 430 in v1.5.0, 752 now.

## Measurement

`AccentlessTypingEval` (opt-in, `CK_ACCENTLESS_EVAL=1`): the most frequent 6,000 typed forms per bundled
language (all, where fewer) that are an accented word without its accents and not themselves in the list.
Production `autoCorrect`, shipped dictionaries, one active language, no previous word.

| Language | Forms | Right before | Before, step 1.4 off | Right after |
|---|---|---|---|---|
| fr | 6000 | 4975 (82.9 %) | 5062 | 5978 (99.6 %) |
| de | 5132 | 4926 (96.0 %) | 4927 | 5101 (99.4 %) |
| es | 6000 | 5868 (97.8 %) | 5871 | 5969 (99.5 %) |
| it | 733 | 697 (95.1 %) | 701 | 724 (98.8 %) |
| pt | 6000 | 5811 (96.8 %) | 5811 | 5955 (99.2 %) |
| sv | 6000 | 5701 (95.0 %) | 5732 | 5949 (99.2 %) |

Every form still wrong becomes a more common word one edit away (`ane` → ans, `lio` → lo); none is kept
as typed. The sweep has no typos of commoner words in it, so it cannot show what the rule costs; the
margin model below estimates that.

Turning step 1.4 off for these words is not enough: the ranking prices a missing accent like a wrong
key, so `ete` → et, `deja` → dea, `verite` → verte, and the inflection guard keeps `donnees`.

## The rule (step 6, `primaryAccentReading`)

Letters that spell a list word exactly but for its accents are that word, unless the correction found
by steps 0–5 is one edit away and more common by more than 80 byte-rank steps.

The margin weighs two explanations: an accent left out, or one slip in a commoner word. Model: word
frequencies from wordfreq; a word carries a slip 3 % of the time, spread over 8 results per letter
(both assumed); an accent is left out 50 % or 5 % of the time. Net gain, words per million:

| Margin | fr 50 % / 5 % | es | it | pt | de | sv |
|---|---|---|---|---|---|---|
| 40 | 3584 / 352 | 355 / 35 | 376 / 37 | 379 / 38 | 450 / 45 | 2298 / 229 |
| 60 | 4574 / 411 | 376 / 37 | 383 / 38 | 432 / 41 | 486 / 48 | 2660 / 250 |
| **80** | 4631 / 412 | 397 / 36 | 398 / 38 | 546 / 42 | 500 / 48 | 2763 / 249 |
| 100 | 4647 / 401 | 403 / 32 | 401 / 36 | 572 / −71 | 515 / 43 | 2784 / 241 |
| none | 4459 / 162 | 265 / −125 | 388 / 18 | 310 / −374 | 504 / 15 | 2493 / −164 |

The margin was chosen on this same table; there is no human typing data for these languages here.

## Limits

- Short words one letter from a very common one still lose: `cle` → le, `nee` → ne, `ble` → le.
- `pres`, `jaime`: list words, kept as typed. `oeuvre` for `œuvre`: other length, unchanged.
- The sweep covers only bundled languages. Downloadable packs get the same rule, unmeasured.
- English lists 29 accented words without their plain spelling, all rare; the margin protects typos.

## Tests

`AccentlessTypingAutocorrectTest` runs over the shipped dictionaries of all six languages, so a list
rebuild that exposes a word fails there. Before the fix: 752 of 752 French words failed.

## On a phone

Pixel 11 Pro, debug build of `6190d9709`, the language bench's French sentences typed without accents: `idée`
and `musée` are now right, 102 of 105 words against 100 in the bench's Pixel 8 Pro run. `près`, `clé` and
`j'aime` stay wrong. Misspellings 20 of 20, as before.

## 2026-12-24: distinct Cyrillic letters, and the lookup

Step 6 took a typed `и` for a `й` without its breve, so a slip onto `и` became the `й` word (`неи` →
`ней`, not `нет`). `AccentNormalizer.baseLetter` now keeps й, ї, ў, ѓ and ќ as letters of their own;
`ё` typed `е` is still restored. `AccentlessTypingEval.measurePacks` types each neighbour-key slip onto
`и`, `і` or `у` in the most frequent pack words, on the shipped boards:

| Pack, words | Slips | Right before | Accent twin instead, before | Right after | Twin instead, after |
|---|---|---|---|---|---|
| ru, top 200 | 348 | 330 | 7 | 335 | 0 |
| uk, top 200 | 427 | 408 | 5 | 411 | 0 |
| ru, top 5,000 | 14,849 | 14,493 | 86 | not run | not run |
| uk, top 5,000 | 20,495 | 19,835 | 129 | not run | not run |

`measure()` over the 200 most frequent accentless forms of fr, de, es, it, pt and sv: every output is
byte-identical before and after. The full lists were not run again after the change (hours on the
phone; set `CK_ACCENTLESS_LIMIT`). The per-word times in `packs.tsv` were taken on a loaded machine and
are not comparable; that the step no longer walks the list is pinned by counting passes
(`theAccentStepMakesNoPassOverTheListPerWord`).
