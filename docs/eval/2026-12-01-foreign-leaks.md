# Other languages' contraction keys in the bundled dictionaries (2026-12-01)

Maintainer decisions D1 and D2 of 2026-12-01 (`memory/todo.md`): blocklist the leaked contraction
keys, add the builder rule "R1" with a drift test, and build a junk review queue. Conditions set
with the decision: swipe accuracy must not drop for any language (measure it), no word people
may want to swipe is removed, one- and two-letter entries are audited. This note records what
was dropped, what was reviewed and kept, the measurements, and what was found and not changed.

## What was wrong

Web text in every language holds English, and wordfreq counts `I'm` typed without its apostrophe
as the token `im`, and the split-off tail of `don't` as `nt`. `scripts/build_wordlist.py` keeps
band 1 of the stream unless a negative fires, and its foreign-dominance negative only looks at
words of three letters or more with a target-language zipf under 3.5 (dictionary-pipeline skill,
"Cross-language overlap"). So the French, Spanish, Italian, Portuguese and Swedish lists all held
`im`, six lists held `nt`, French held `ive`, and English held French `cest` and `jai`.

These lists feed the swipe lexicon (CTC and geometric), tap prediction, autocorrect, language
detection and the cross-language contraction guard. The guard is membership-only
(`ContractionCollisionDemotion`, `scripts/build_contraction_collisions.py`): with English and
French active, a typed `im` was kept because "`im` is a French word", and with French and English
active a typed `cest` was kept because "`cest` is an English word".

## Dropped

Rank is the dictionary byte (0 = most common … 255); zipf is wordfreq's. Corpus = the 300K-sentence
Leipzig web sample each language's next-word model is built from; counts are tokens, with the
case forms seen.

| list | word | rank | zipf (list) | zipf (en) | corpus tokens | judgement |
|---|---|---:|---:|---:|---|---|
| en | `cest` | 199 | 2.44 | 2.44 | 1 (`CEST`) | French `c'est` without its apostrophe; English has it only as the time zone CEST, typed in capitals. NLTK's 1934 word list has an obsolete `cest` (girdle). Dropped. |
| fr | `im` | 148 | 3.79 | 4.69 | 12 (`im` 5, `IM` 4, `Im` 3) | the Korean name Im, German `im` in place names, `IM3` codes. No French use. Dropped. |
| fr | `nt` | 169 | 3.25 | 3.75 | 36 (`NT` 29) | Windows NT and a broken `souria nt`. No lowercase French word. Dropped. |
| fr | `ive` | 166 | 3.32 | 4.02 | 19 (`IVe` 16) | the ordinal `IVe` (IVe siècle, IVe République), typed with capitals, plus English `I've`. Hunspell and Wiktionary know `ive` as a plant name (bugle); it has no corpus token. Dropped by decision; see "Kept or flagged". |
| es | `im` | 150 | 3.80 | 4.69 | 13 (`im` 7, `IM` 5) | broken `im posible`, `EX/IM`. Dropped. |
| es | `nt` | 170 | 3.25 | 3.75 | 13 (all `NT`) | Windows NT. Dropped. |
| it | `im` | 140 | 3.97 | 4.69 | 28 (`im` 20, `IM` 6) | German `im` in names, the province code IM (Imperia), broken `Im-macolata`. Dropped. |
| it | `nt` | 164 | 3.33 | 3.75 | 25 (`NT` 23) | Nuovo Testamento and Windows NT, in capitals. Dropped. |
| pt | `im` | 151 | 3.71 | 4.69 | 34 (`IM` 25) | Instituto de Meteorologia and Sonae IM, in capitals. Dropped. |
| pt | `nt` | 171 | 3.19 | 3.75 | 9 (all `NT`) | Novo Testamento, a conservation status code. Dropped. |
| sv | `im` | 141 | 3.89 | 4.69 | 28 (`im` 15, `Im` 9) | German place names (`Reichenbach im Kandertal`), Polish `im.`, English `Im happy`. Dropped. |
| de | `nt` | 156 | 3.50 | 3.75 | 0 | no token at all. Dropped. |

The drops are in `scripts/dictionaries/<lang>/<lang>_junk_blocklist.txt` (a new file: every entry
of `<lang>_blocklist.txt` names an accented twin and `AccentSpellingDriftTest` holds it to that)
and, for English, in `en_blocklist.txt`.

## Kept or flagged on review

| list | word | rank | zipf | why it stays |
|---|---|---:|---:|---|
| en | `jai` | 165 | 3.37 | D1 named it with `cest`. It is the given name Jai and the first word of *jai alai*; the AOSP English keyboard list has it (unflagged); 3.37 is the frequency of an ordinary word. A person may well swipe it, so it was NOT dropped. Cost: French + English still keeps a typed `jai` instead of writing `j'ai` (pinned in `CrossLanguageContractionAliasTest`). Maintainer's call. |
| sv | `nt` | 152 | 3.62 | D1 listed sv. Swedish chat writes `nt` for `inte`: 27 of its 29 corpus tokens are that lowercase use ("kunde nt skriva", "oroa dig nt för linus"), and Wiktionary lists it. Kept, and allowlisted so the ghost rule keeps it. |
| en | `ques` | 192 | 2.64 | web check (below): informal short form of `questions`, and hunspell en_US accepts it. Kept. |
| pt | `whats` | 179 | 2.97 | web check (below): everyday Brazilian Portuguese for WhatsApp. Kept, and allowlisted. |
| de | `im` | 24 | 6.86 | *in dem*; 41,496 corpus tokens. Guarded (`must_include`). |
| fr | `dont` | 69 | 5.86 | *whose*. Guarded. |
| sv | `hed` | 180 | 2.91 | *heath* (`Malma hed`); AOSP lists it. Guarded. |

Flagged, not changed: fr `ive`, es/it/pt `nt` and it/pt `im` are also capital-letter abbreviations
(`IVe`, `NT`, `IM`). They were list words only in lowercase, which a swipe cannot turn into the
capitals the abbreviation needs, so nothing swipeable is lost; whether a tapped `NT` or `IVe` is
still left alone at the space is a device check (below).

### Web checks

- English `ques`: "Ques is usually an informal abbreviation for questions" and an alternative form
  of `cue` (https://onelook.com/thesaurus/?s=ques; https://wordssense.com/ques-or-cues/;
  https://guideffy.com/ques-or-cues-2965/). Not junk.
- Portuguese `whats`: "me chama no Whats" in a list of São Paulo slang
  (https://www.guiadasemana.com.br/comportamento/noticia/conheca-as-principais-girias-paulistanas)
  and as the commonest tweet in a Brazilian tweet corpus, "me chama no whats quero conversar",
  count 3,243 (https://github.com/AlertaDengue/tweet_classifier/blob/master/outputs/tweets_anvil_input.json).
  Not junk.

## What entered at the size cap

Each drop under a 40k/50k cap admits the next word of the band. All eleven are ordinary words:

| list | in (rank, zipf) |
|---|---|
| fr | `incruste`, `indomptable`, `inespérée` (187, 2.77) |
| es | `pudrirse`, `pujanza` (193, 2.63) |
| it | `pube`, `puliscono` (182, 2.87) |
| pt | `gorjeta`, `guarabira` (185, 2.81) |
| sv | `klimatförändring` (185, 2.76) |
| de | `verabreichung` (177, 2.97) |

English has no cap: 98,099 → 98,098 words. No kept word's rank byte changed in any list.

## The builder rule (R1, "ghost")

`build_wordlist.py` now drops a candidate, with the reason `ghost:en:<form>` in the review
artifacts, when all of these hold:

1. it is an English REPLACE key: an apostrophe-free key of `contractions_non_paired.json` or
   `contractions_en.json` that is not a pairing base (the set the app itself replaces,
   `ContractionManager.loadEnglishBase`), and not a contraction key or allowlist word of the target;
2. the contraction is common in English and rarer here: zipf_en(form) ≥ 3.5 and ≥ zipf_target(form) + 1.0;
3. the target language has no strict attestation of the key: the spellchecker's lowercase or
   Capitalised acceptance (fr hunspell, de/es aspell), else the UNFLAGGED AOSP headwords (it, pt,
   sv: AOSP flags `im` and `NT` as abbreviations).

Run on the shipped inputs the rule by itself drops exactly the blocklisted `im` and `nt` (fr, es,
it, pt; `im` in sv; `nt` in de), not fr `ive` (attested, so it needs its blocklist line), and it
would drop sv `nt` and pt `whats` without their allowlist lines, which is why native use has to be
checked by hand. It also turns away keys that sat just below the size cap and would have entered
at a later rebuild: `cant` (fr, es, it, pt, sv, de), `dont` (es, it, pt, sv, de), `ive` (es, it,
pt), `whats` (es, sv, de), `thats` (sv, de), `heres` (es), `aint`, `whos` (sv), `theres` (de).

**Narrower than the reviewed proposal, on purpose.** The proposal's key set also held the pairing
bases `hell`, `well`, `were`, `shell` (and sv `hes`), which gave its "3–9 drops per list". Those
are English words in their own right (the app keeps them and offers `he'll` beside `hell`), and
their presence in another list is English text, not a typed contraction: dropping them is the
"R2" question (English words in other languages' lists), which is not approved. `shell` is also a
brand people type in every language. They stay, pinned in `ForeignLeakDriftTest`:

| list | paired bases present (rank, zipf) |
|---|---|
| fr | `hell` 166 / 3.32, `shell` 163 / 3.40 |
| de | `hell` 125 / 4.30 (also German *bright*), `shell` 154 / 3.54, `well` 142 / 3.86, `were` 149 / 3.67 |
| es | `shell` 161 / 3.49 |
| it | `shell` 155 / 3.56, `well` 158 / 3.50 |
| pt | `hell` 154 / 3.63, `shell` 161 / 3.45, `well` 154 / 3.63, `were` 154 / 3.63 |
| sv | `hell` 142 / 3.88, `shell` 162 / 3.36, `well` 132 / 4.12, `were` 151 / 3.64, `hes` 170 / 3.17 |

## Swipe accuracy before and after

**Method.** A replay of real human swipes (FUTO `swipe.futo.org`, the cached samples of
`scripts/ctc_lang_lambda_sweep.py`) through the shipped CTC encoder and the Python port of the
beam the per-language λ sweep used (CleverKeys-ML `ctc/`), with the app's trie for each arm: the
bundled lexicon, alias keys injected one below the rarest word and raised to their attested
frequency, λ 4.0 for English and 2.0 for the CKDT languages, beam 100. The encoder runs once per
trace and the beam once per lexicon, so the two arms differ only by the list. Targets are words of
two letters or more that the OLD lexicon holds. Not modelled: the geometric engine, the display
overlay, user words, and the German ß expansion (ß words are left out of both arms). Harness:
session scratch `fable-dict/swipe_ab.py` (not committed; it needs the CleverKeys-ML checkout).

Italian, Portuguese and Swedish have no trace corpus. For them every corpus (English, French,
German, Spanish writers) was replayed against the language's lexicon and the rows whose target it
holds were scored: a human trace of a letter sequence does not depend on which list competes.

| list | traces (distinct targets) | top-1 before → after | top-3 before → after | top-1 lost | top-1 gained |
|---|---|---|---|---:|---:|
| en (own corpora) | 6,277 (2,574) | 93.58 → 93.58 | 98.09 → 98.09 | 0 | 0 |
| fr (own) | 2,701 (1,333) | 86.08 → 86.08 | 95.67 → 95.67 | 0 | 0 |
| es (own) | 1,760 (933) | 90.11 → 90.11 | 96.25 → 96.25 | 0 | 0 |
| de (own) | 3,386 (1,518) | 83.55 → 83.55 | 93.33 → 93.33 | 0 | 0 |
| it (borrowed), targets in both lists | 6,873 | 82.60 → 82.60 | 94.62 → 94.62 | 0 | 0 |
| pt (borrowed), targets in both lists | 7,552 | 82.79 → 82.81 | 94.74 → 94.74 | 0 | 2 (1 target) |
| sv (borrowed), targets in both lists | 7,259 | 78.00 → 78.15 | 93.62 → 93.64 | 0 | 11 (1 target) |

No trace whose target is still a list word lost its top-1 in any language. The gains are one
target, French `il` drawn on AZERTY, which the Portuguese and Swedish `im` was taking: thirteen
traces, one word, so it is one case and not thirteen.

**The borrowed rows also hold 32 traces whose target is the dropped word itself**: German
writers swiping German `im`. Counted in, the three lists read it 82.39 → 82.22 (94.60 → 94.18
top-3), pt 82.63 → 82.46 (94.74 → 94.34), sv 77.88 → 77.81 (93.61 → 93.22): the old lists
decoded 12, 15 and 16 of those 32 as `im` and the new ones cannot. That is the removal working
as decided (an Italian, Portuguese or Swedish user who swipes i-m no longer gets `im`), not a
side effect on other words, but it is the one place a number goes down, so it is stated here
rather than netted out. No such trace exists in the French or Spanish corpora (their writers
never swiped `im`, `nt` or `ive`), and German keeps `im`.

`CtcMultiLanguageInstrumentedTest` on emulator.wtf (Pixel7, API 34) with the rebuilt assets: 9 of
9 pass, including the lexicon shapes (French is now 38,254 surfaces / 1,746 collisions).

### What the replay says about removing English words (R2, not approved, not applied)

Two experiments on the own-corpus languages, the rebuilt list against itself minus a word set:

| experiment | list | words removed | top-1 | top-3 | traces of removed words (were top-1) | top-1 gained on kept words |
|---|---|---:|---|---|---:|---:|
| paired bases (`hell`, `shell`, `well`, `were`) | fr | 2 | 86.08 → 86.08 | 95.67 → 95.67 | 0 | 0 |
| | de | 4 | 83.55 → 83.55 | 93.33 → 93.30 | 1 (0) | 0 |
| | es | 1 | 90.11 → 90.11 | 96.25 → 96.25 | 0 | 0 |
| R2 candidates of the 2026-12-01 dry run (English and other foreign words without native evidence) | fr | 93 | 86.08 → 86.08 | 95.67 → 95.63 | 2 (1) | 1 |
| | de | 252 | 83.55 → 83.73 | 93.33 → 93.24 | 6 (6) | 12 (10 targets) |
| | es | 145 | 90.11 → 89.94 | 96.25 → 96.02 | 4 (4) | 1 |

- Removing the paired bases changes nothing a swipe can see, and German `hell` (bright) is one of
  them: no reason to drop them.
- English words do take German swipes: with them gone `einen` stops losing to `women`, `sind` to
  `some`, `zu` to `to`, `in` and `im` to `on`, `ihres` to `its`, `theorie` to `their` (twelve
  traces, ten words). But German and Spanish writers also swipe the English words themselves
  (`here`, `price`, `state`, `of`, `the`, `mind`), and removal loses every one of those. Net:
  German +0.18 top-1 and −0.09 top-3, Spanish −0.17 and −0.23, French no change.
- So the replay does not support removing English words outright. It suggests the lever is their
  RANK inside another language's list (wordfreq ranks `to`, `on`, `some` by their English-text
  share of that language's web corpus), which would keep them swipeable and stop them outranking
  native words. That is a different change, with its own eval; nothing here does it.


## One- and two-letter entries

**One-letter words.** No non-English list has any (the builder keeps one only by carryover).
The English list has 43: `a`–`z`, sixteen accented letters (`à á â ã ä å æ è é í ð ó ö ø ü þ`)
and `ʖ`.

**Could a one-letter word be a swipe result? Yes, in both engines; nothing filtered it (fixed below).**

- A gesture is decoded as a swipe only after two distinct keys
  (`ImprovedSwipeGestureRecognizer.kt:382`, `if (_touchedKeys.size < 2) return false`), but that
  limits the gesture, not the decoded word: a short a→s swipe can decode `a`.
- CTC: the lexicon keeps every non-empty word (`CtcLexiconMerge.kt:68` drops blanks only;
  `CtcLexiconTrie.kt:312` and `:336` drop only empty strings, so `a`–`z` enter and the accented
  letters, which strip to nothing, do not), and the decoder accepts depth 1
  (`CtcBeamDecoder.kt:178`, `if (!node.isWord || node.depth == 0) continue`; line 180 handles
  length 1 explicitly). The only length floor is the fuzzy rescue's (`CtcFuzzyRescue.kt:63`,
  `MIN_WORD_LENGTH = 3`).
- Geometric: no length filter in `CkdtDictionaryReader`, `GeometricUserWordMerge.kt:50` or
  `LayoutProjection.kt:58`; `TemplateGenerator.kt:69` (`if (collapsed.size == 1)`) builds a loop
  template for a single-key word.
- Downstream: `SuggestionHandler.handleSwipePredictionResults` had no length filter.
- No test pinned the behaviour either way. (Code read, not a device run; the replay figures
  below are the CTC beam only.)

**Fixed 2026-12-01 (maintainer: "one letter words shouldnt be swipe targets"): a swipe never
offers or commits a one-key word.** `swipe/SwipeOneKeyWordFilter` drops such words, with their
scores and per-word languages, at the top of `SuggestionHandler.handleSwipePredictionResults`,
the one seam every engine's slate passes: before the inline-field branch, the bar, the context
rescorer and the auto-insert. A slate of nothing else is an empty slate (bar cleared, nothing
committed). `a` and `I` are taps and nothing on the typing path calls the filter.

*What "one key" means.* The slate does not carry the key sequence, so the test is on the word:
exactly one code point after NFC, a letter. That is one key press in every alphabet the engines
serve (Latin with accents, Cyrillic `я`/`в`, Greek, Hebrew, Arabic, kana, the Indic independent
letters), and a gesture is only a swipe after two distinct keys, so such a word is never what
was drawn. It is deliberately not "one user-perceived character": Bengali `কি` (what) and Hindi
`की` are one grapheme typed with two keys and stay; a precomposed Hangul syllable (`나`, two jamo
keys) and an ideograph stay; digits and symbols are not this rule's business.

*Why the handler and not the decoders.* Both were measured on the replay above (same traces,
same beam, shipped lexicon): arm "handler" drops one-letter words from the returned slate (top
8, as `CtcEngineAdapter.TOP_K`), arm "decoder" removes them from the trie so the beam cannot end
on one.

| list | traces (targets) | top-1 base → handler / decoder | top-3 base → handler / decoder | top-5 | slates whose top 3 differ between the two arms |
|---|---|---|---|---|---:|
| en (own corpora) | 6,277 (2,574) | 93.58 → 93.60 / 93.60 | 98.09 → 98.10 / 98.10 | 98.79 → 98.79 / 98.79 | 0 |
| fr, de, es, it, pt, sv | — | unchanged | unchanged | unchanged | — |

The two arms give the same top three for every one of the 6,277 traces: the beam (width 100)
and the returned slate are much wider than the bar, so a one-letter word never used a slot a
longer word needed, and filtering in the decoder buys nothing. The handler filter also covers
the geometric engine, the dual-language slate, user words and language packs with one line, so
that is where it is. Gains: the two `a`-on-top traces, both the slate `[a, as, aa, at, an]`,
once for a swiped `as` (top-1 gained) and once for `at` (now third: top-3 gained). No trace
lost its top-1 or top-3. In the base arm a one-letter word was top-1 in 2 traces, in the top
three in 14 and in the returned eight in 28. The six CKDT lexicons hold no one-letter word (the
replay builds the same trie the adapter does, alias keys included), so for them the filter
cannot change a CTC slate; it still guards a one-letter user word or pack word. Not measured:
the geometric engine (no replay harness for it here) and a device run.

Harness: session scratch `fable-apos/replay/oneletter_ab.py` (on top of `fable-dict/swipe_ab.py`;
not committed, it needs the CleverKeys-ML checkout). Tests: `swipe.SwipeOneKeyWordFilterTest`
(pure: the rule per script), `SwipeOneKeyWordResultTest` (mock: the real swipe-results entry
point, app path and inline field, fail-first).

**Two-letter words.** 407–547 per list. `scripts/list_audit.py` (below) queues those that the
language's hunspell rejects in lowercase and Capitalised and its Wiktionary lacks:

| list | two-letter words | queued | of them accepted in CAPITALS |
|---|---:|---:|---:|
| en | 547 | 3 (`qq`, `ym`, `đã`) | 0 |
| fr | 448 | 184 | 39 |
| de | 482 | 231 | 19 |
| es | 414 | 193 | 1 |
| it | 407 | 241 | 5 |
| pt | 488 | 196 | 53 |
| sv | 451 | 208 | 48 |

(Counted on the rebuilt lists, i.e. after `im` and `nt` left.)

Nearly all are initialisms and codes people do type (`fb`, `hd`, `ip`, `uk`, `dj`, `jr`, `xd`,
`gb`), so none was dropped beyond `nt`. Listed for a decision, most likely junk first:

- **tails of English contractions and ordinals**, the family `nt` belongs to: `ll` (fr 134 / 4.15,
  es 159 / 3.56, it 139 / 3.99, pt 172 / 3.17, sv 166 / 3.26), `ve` where it is not a word (fr
  142 / 3.94, de 153 / 3.58, sv 155 / 3.53; a real word in es and it), `th`, `nd`, `rd` (every
  list, zipf 3.1–4.3), `re` (a word or a musical note in several). Not applied because the corpus
  shows other uses: fr `ll` is `LL` codes and an OCR `ll` for `Il`; it `LL` is the bureaucratic
  plural (`SS.LL.`, `CC.NN.LL.`), which AOSP lists as an abbreviation;
- **English function words** (`of`, `to`, `it`, `is`, `by`, `up`, `we`, `my`, `if`, `on`, `or`):
  the top of every two-letter queue. This is R2, not approved;
- **letter pairs with no reading found**: fr `qd`, `qs`, `zx`, `xo`; it `sx`, `lj`, `uu`; pt `qe`,
  `xb`, `xu`; sv `åå`, `yh`; de `oö`, `zf`, `zr`, `zt`; es `uu`, `ee` (the Spanish plural
  abbreviation EE. UU. explains both). A native reader should confirm before any is dropped.

The full rows are in the per-language queues.

## The junk review queue

`scripts/list_audit.py --lang <l> --out <tsv>` lists the list words that hunspell rejects
(lowercase and Capitalised) AND that the kaikki.org extract of Wiktionary lacks for the language,
most frequent first, with hints (`UPPER`, `en>`, `en-key:<form>`, `2char`, `allow`, `key`). It
decides nothing.

| list | words | rejected by hunspell | also absent from Wiktionary | among the 5,000 most frequent |
|---|---:|---:|---:|---:|
| en | 98,098 | 31,709 | 3,552 | 0 |
| fr | 40,000 | 3,954 | 3,107 | 33 |
| de | 40,000 | 4,387 | 3,134 | 80 |
| es | 50,000 | 5,546 | 3,175 | 68 |
| it | 40,000 | 4,757 | 3,826 | 112 |
| pt | 40,000 | 5,491 | 4,339 | 96 |
| sv | 40,000 | 2,802 | 2,478 | 67 |

The queues of each list's 5,000 most frequent words are committed in
`docs/eval/2026-12-01-list-audit/<lang>.tsv` (456 rows in all); the whole-list queues are
regenerated with the command above (they were written to `build/eval/list-audit/` on the dev
box). Nothing from them was applied. The English numbers use hunspell en_US only (no en_GB
dictionary on the dev box), so British spellings inflate its "rejected" column; Wiktionary
removes them again.

## Derived files

- `contraction_collisions_en.json`: `im` lists only `de` (was de, es, fr, it, pt, sv), `nt` only
  `sv`, `ive` is gone. `contraction_collisions_fr.json`: `cest` is gone (`jai` still lists `en`).
  The de and it sidecars are byte-identical.
- The fr/es/it/pt/de elision tables regenerate byte-identical.
- `langpack-{fr,es,it,pt,sv,de}.zip` rebuilt; each `dictionary.bin` is byte-identical to the
  bundled dictionary.
- `web_demo/en_enhanced.json` is a byte copy of the asset.
- Reproduction first: with HEAD inputs and the AOSP snapshots re-fetched to their PROVENANCE
  sha256, all seven lists rebuilt byte-for-byte (French too, this time).

### French next-word model (gate pre-registered in `scripts/build_static_lm.py`)

fr.cklm named `nt` and `ive`; no other model named a dropped word.

| gate | result |
|---|---|
| shipped reproduced first | HEAD inputs → sha256 85b16d28…, 470,952 B, OOD-test next-word 11.85 / 19.75 |
| G1 names none of `im`, `nt`, `ive`; any other word it stops naming is listed | vocabulary 17,417 → 17,415: exactly `nt` and `ive` leave |
| G2 size ≤ 1.10 × shipped | 470,952 → 470,928 B |
| G3 OOD-test next-word ≥ 11.75 / 19.65 | 11.85 / 19.75 |
| G4 StaticLmTapEvalTest end to end, every lm_static cell ≥ −0.10 pt | worst +0.00, best +0.03 (OOD prefix-2 top-1 and top-3: a two-letter prefix no longer spends a slot on a dropped word) |
| G4a same cells, new vs shipped model under the new lexicon | every cell +0.00 |
| G5 other models byte-identical | yes |

## A foreign contraction typed with ONE language active (found here, fixed 2026-12-01)

The junk entries had a side effect that went with them. With only French active, a typed `im`
used to be "a French word" and was kept; now it is an unknown word and autocorrect treats it as
a typo: `im` → `il`, and `i'm` → `ibm`. With only English active, `cest` and `c'est` → `best`
(`cest` used to be kept, and `c'est` became `cest`). Read from `WordIdentityMatrixTest`'s table
(`build/eval/word-identity-matrix.tsv`, mock tier over the shipped files), not from a device.

This was the behaviour for every other foreign contraction (French only: `can't` → `tant`,
`don't` → `dont`; English only: `qu'il` → `quill`, `j'ai` → `jai`, `l'homme` → `homme`); `im`
and `cest` were exceptions only because of the junk. The cause is in autocorrect, not the lists:
a contraction of a language that is not active is in no table, every list stores contractions
apostrophe-free, so the sweep's candidates for `c'est` are apostrophe-free words and the result
is the word minus its apostrophe or a neighbour of that.

**Fix: a word typed with an apostrophe keeps it** (`autocorrect/TypedApostropheGuard`, asked by
`SpaceCommitResolver.resolve`, the one decision behind the space commit and the bar highlight).
When the typed word carries `'` or `’` and is no contraction or elision of an active language,
autocorrect's answer is accepted only if

1. it is itself a contraction or elision of an active language (a typo around the apostrophe:
   `dom't` → `don't`, `c'esst` → `c'est`, `l'universita` → `l'università`), or
2. the typing language is English and it is the same possessive with the base corrected and
   the suffix kept (`embeer's` → `ember's`, autocorrect's step 1.6).

Otherwise the word is left exactly as typed. Nothing changes for a word typed without an
apostrophe (`dont` → `don't`, `cest` → `c'est`, `teh` → `the`), for a contraction of an active
language (kept before autocorrect is asked, r37), or for the I-words (`i'm` → `I'm` is the
handler's own step and comes first in every language, so on a device French-only `i'm` commits
`I'm` while "Capitalize I" is on; the matrix does not model that step).

**The apostrophe-free `im` typed French-only still becomes `il`.** Left alone on purpose: without
an apostrophe it is a two-letter non-word one key from a very common word, and the keyboard cannot
tell it from a slip. A person who writes English `im` in French text with only French active can
undo the correction (backspace) or add English.

### The matrix, before and after

`WordIdentityMatrixTest` gained eight rows (typos around an apostrophe, a typo'd possessive,
English `'s` forms) and invariant 5 ("a typed apostrophe word keeps its apostrophe"). Of the
497 cells (71 inputs × 7 setups), 72 changed, all in the commit column of an input typed WITH an
apostrophe (the "before" table is the same test with the guard switched off, so it has the new
rows too); `dict`, `gate`, `known`, `chip` and `pair` are identical in every cell, and `prompt`
only gains a value where a word is now kept (it is computed for kept words only). A kept word
the learning gate does not know is offered for the dictionary like any other unknown word
(French only: "Add can't to dictionary?"), which is the existing rule for unknown words.

| typed | setups | before → after | why |
|---|---|---|---|
| `i'm` | fr | `ibm` → `i'm` | English contraction, English not active (a device also capitalises it) |
| `can't` | fr | `tant` → `can't` | same |
| `don't` | fr | `dont` → `don't` | same; it lost its apostrophe to French `dont` |
| `c'est`, `c’est` | en, en+es, en+de | `best` → as typed | French elision, French not active |
| `j'ai` | en, en+es, en+de, en+it | `jai` → `j'ai` | same; the English list holds `jai` (a name) |
| `qu'il` | same four | `quill` → `qu'il` | same |
| `l'homme` | same four | `homme` → `l'homme` | same |
| `t'es` | same four | `yes` → `t'es` | same |
| `m'a`, `s'y`, `n'y` | same four | `ma`, `sy`, `ny` → as typed | same; the apostrophe was dropped |
| `l'une` | en, en+es, en+de | `lune` → `l'une` | same (en+it already kept it: `une` is in the Italian list) |
| `qu'elle` | same four | `quells` → `qu'elle` | same |
| `qu'à` | same four | `qua` → `qu'à` | same |
| `d'accord` | same four | `accord` → `d'accord` | same |
| `l'ecole` | en, en+es, en+de, en+it | `ecole` → `l'ecole` | French not active, so no accent is put back either; with French active it is still `l'école` |
| `geht's` | fr, fr+en | `gent's` → `geht's` | a final `'s` is a possessive in English only (rule 2) |
| `she's` | fr | `se's` → `she's` | same (new row) |
| `embeer's` | fr, fr+en | `amber's` → `embeer's` | same (new row); English primary still gives `ember's` |
| `dom't`, `do'nt` | fr, en+fr, fr+en | `dont` → as typed | new rows. Autocorrect answers French `dont` (*whose*), which is not the typed contraction: refused. en, en+es, en+de, en+it still give `don't` |
| `c'esst` | en, en+fr, en+es, en+de, en+it | `cess` → `c'esst` | new row. fr and fr+en still give `c'est` |

Two costs, both stated in the guard's doc: en + fr `dom't` is no longer turned into a word at
all (it was the wrong word, `dont`; the right one, `don't`, is not what autocorrect proposes
there because `dont` is demoted to a French word for that pair), and en + fr `c'esst` is left as
typed where French as the primary repairs it (the secondary has no alias map, audit D3). Both
closed 2026-12-02: `autocorrect/ApostropheContractionRoute.kt` reaches the contraction of either
active language for a word typed with its apostrophe (en + fr and fr + en `dom't` → `don't`,
`c'esst` → `c'est`, `do'nt` → `don't`), over the contractions an active language attests
(`contraction_frequencies_<lang>.json`: English and French only; the unfiltered Italian table
turned en + it `l'homme` into its junk entry `l'home`). One residue: English only, `geht's` → `get's` (rule 2 reads it as a typo'd possessive).

The matching handler test is `TypedContractionKeptTest` (mock, real lists, the cursor-sync
harness): French only `can't`, `don't`, `that's`, `she's`, `geht's` and English only `c'est`,
`j'ai`, `qu'il`, `l'homme`, `d'accord`, `qu'elle`, `c’est` are left as typed; `dom't`,
`embeer's`, `dont`, `teh`, fr `cest`, `l'ecole` and `im` are corrected as before. The guard's
own cases are `autocorrect.TypedApostropheGuardTest` (pure).

## List-audit follow-up (2026-12-02)

A Gemini read of `docs/eval/2026-12-01-list-audit/it.tsv` named three Italian rows as junk; the
German queue held `ber`. Reviewed here:

| list | word | rank / zipf | judgement |
|---|---|---|---|
| it | `dall`, `sull` | 2,257 / 4.60; 4,907 / 4.23 | **Kept.** The clitics of `dall'`/`sull'` (`ElisionRule`: it `l un dell all nell sull dall quell quest c d`). Typed elisions do not need them (the rule parses `dall'altro` and the 22,238-entry table holds `dallaltro` → `dall'altro`), but the clitic as a list word is how a swipe or a bar tap produces `dall` before the apostrophe key, and `dell` (queue row 4), `nell`, `quell`, `quest`, French `jusqu`, `lorsqu`, `qu` are kept the same way. Dropping two of the eleven clitics would make `dell'` swipeable and `dall'` not. Pinned in `ForeignLeakDriftTest.QUEUE_KEPT`. |
| it | `piú` | 2,864 / 4.49 | **Kept.** Not a misspelling: the acute on i/u (`piú`, `cosí`) is a typographic convention some publishers keep (Einaudi house style; terminologiaetc.it 2009-02-28, italian.stackexchange.com q. 2343), and the 2026-11-19 review kept it for that reason (`ItalianAccentSpellingDriftTest.KEPT`). `piu` is blocklisted and finds `più` (that test's `forms("piu")`); `più` ranks 6.63 against 4.49, so it leads. |
| de | `ber` | 4,614 / 4.18 (en 2.85) | **Dropped** (`de_junk_blocklist.txt`). Leipzig deu-de_web_2021_300K: 18 tokens, every one broken text: `ber&uumlcksichtigt` (an entity-mangled `berücksichtigt`), `einen ber die` (`über` without its ü), `Novem- ber` and `Webseitenbetrei ber` (hyphenation), `S. 135 ber. S. 431` (the legal abbreviation *berichtigt*, typed with its period), the name `Joseph Ber Soloveitchik`. Hunspell de_DE_frami rejects it and kaikki has no German `ber`. de.cklm does not name it. |

Rebuild: scratch copy, AOSP de snapshot at its PROVENANCE sha256; HEAD inputs reproduce
`de_words.txt` and `de_enhanced.bin` byte for byte first. With `ber` blocked the list loses `ber`
and the size cap admits `veranschaulichung`; `build_contraction_collisions.py` leaves every
sidecar byte-identical; `langpack-de.zip` changes only its `dictionary.bin`, identical to the
bundled one. Swipe replay (the harness above, de's own corpora): 3,386 traces (1,518 targets),
top-1 83.55 → 83.55, top-3 93.33 → 93.33, 0 regressions, 0 slate changes (no trace's target was
`ber`). The Italian list is unchanged, so no Italian replay was needed.

## Device checks for the lead

1. English + French: type `im` + space → `I'm`; `dont` + space stays `dont` (French *whose*).
2. French + English: type `cest` + space → `c'est`; `jai` + space stays `jai` (kept on review).
3. English + German: `im` + space stays `im`.
4. French, Spanish, Italian, Portuguese: tap `NT` in capitals + space, and in French `IVe` +
   space: the capitals must survive (the lowercase entries are gone, so this is the one place a
   user could notice).
5. Swedish: type and swipe `nt` (chat `inte`): still offered.
6. Portuguese: type `whats` + space: kept.
7. French only: type `i'm`, `can't`, `don't`, `she's` + space, and English only: `c'est`,
   `j'ai`, `qu'il`, `l'homme` + space: each stays as typed (`i'm` as `I'm` with "Capitalize I"
   on), the bar highlights no other word for it, and backspace does not offer an autocorrect
   undo. Before the fix: `ibm`, `tant`, `dont`, `se's`, `best`, `jai`, `quill`, `homme`.
8. Swipe i-m in Italian or Swedish: `im` is no longer offered (`in`, `il`, `um` are).
9. English, CTC and geometric: short swipes a→s, a→t, u→p, i→n, i→t, twenty each: the bar
   never shows a one-letter word and none is committed; tap `a` and `i`: still typed (`I`).
   Same in an inline field (clipboard search). Russian or Greek layout (geometric): a two-key
   swipe never commits a one-letter word (`я`, `в`); Bengali: swiping `কি` still works.
   *Withdrawn 2026-12-02: the one-key filter (`f7b78bc88`) was reverted before the tag (maintainer;
   reasons in `.claude/skills/dictionary-pipeline/SKILL.md` "One-letter words").*
10. English: `dom't` + space → `don't`, `embeer's` → `ember's`, `dont` → `don't` (unchanged).
11. English + French and French + English: `dom't` + space → `don't`, `c'esst` + space →
    `c'est`, `do'nt` → `don't`; `dont` + space stays `dont`. French only `dom't`, English only
    `c'esst` stay as typed.
12. German: `ber` is no longer offered when typing or swiping b-e-r (`bei`, `der`, `über` are).

**Addendum 2026-12-23:** `warscheinlich` (wahrscheinlich without its first h; hunspell rejects it)
joined the German junk blocklist, found by the language bench. The rebuild from HEAD inputs was
byte-identical first; the drop admits `verantwortungsbewusstsein` at the size cap, the collision
sidecars are unchanged, `de.cklm` does not name it, and the pack changes only its `dictionary.bin`.
