# English dictionary junk-word pass (2026-11-29)

The maintainer asked for `youl` to be removed from the English dictionary, then for `wel`, `hel`,
`shel` and `wer`, and then for a deeper pass over typo and dropped-letter "words". This note records
the method, every word removed, and the borderline words that were kept.

## Mechanism

Every removal goes into `scripts/dictionaries/en/en_blocklist.txt`, and then the assets are
regenerated with `python3 scripts/build_wordlist.py --lang en --write`. Nothing is edited by hand.

- **Reproducibility.** Rebuilding from the HEAD inputs gave 98,141 words, one more than shipped. The
  extra word was `etoo`, a contraction key that the build always keeps (`func`). It is meant to be
  an injected-only alias, and `BundledContractionDataTest` pins that it is not a lexicon word, so
  `etoo` is blocklisted too. With that, the rebuild matches what ships.
- **Counts.** 98,140 → 98,139 (`youl`, commit `d31112085`) → 98,099 (the 40 words below).
- **What changed in the assets.** `en_enhanced.json` changes only by the removed lines. The CKDT
  canonical list in `en_enhanced.bin` is unchanged for every other word (same words, same ranks).
  `web_demo/en_enhanced.json` is a byte copy of the asset.
- **What did not change.** None of the removed words is in `en.cklm`, so the next-word model was not
  rebuilt. The collision sidecars, the pairing frequencies and the alias frequencies all pass
  `--check`.
- **Test.** `swipe.ctc.EnglishJunkWordDriftTest` pins the removed set. It checks that the words are
  in the blocklist and absent from the `.bin`, the `.json`, the CTC trie and the model, that they
  are not contraction keys, and that the corrections and alias keys stay.

## Candidate search

The search script is session-local and not committed. It found 2,973 candidates, and 1,455 of them
were rejected by every oracle. A word counts as "rejected by every oracle" only when hunspell en_US
and aspell en_US, en_GB, en_CA and en_AU all reject its lowercase, Capitalised and UPPER forms.

- **(a) Contraction artifacts.** For every contraction display form (REPLACE values, plus pairing
  variants that are not possessives), the script dropped each letter of the apostrophe-free key and
  truncated the clitic (`x'll` → `xl`). Keys that the contraction tables use are excluded. This gave
  38 rejected candidates.
- **(b) Corpus misspellings.** The script took the misspellings in the Birkbeck corpora
  (`wikipedia.dat`, `aspell.dat`, `missp.dat`, `holbrook-missp.dat`) and the GitHub Typo Corpus
  (`gtc-pairs.tsv`) whose correction is at least 1.5 zipf more frequent. This gave 978.
- **(c) Edit-distance-1 variants of frequent words.** For words with zipf ≥ 4.5, the script tried a
  deleted, doubled or transposed letter, at least 2 zipf rarer than the source word. This gave 439.

Each removal was then chosen by hand. A word is removed only when it is clearly not English.
Allowlisted words were never removed (`buidl` was a candidate and is allowlisted). The default was
to keep a word whenever any of these applied: a name, an abbreviation, a variant or archaic
spelling, a dialect or casual form, a loanword, or a real word that the oracles lack.

## Removed (41)

| Class | Words |
|---|---|
| contraction artifacts | `youl` (you'll), `hel` (he'll), `shel` (she'll), `wel` (we'll), `wer` (we're), `havnt` (haven't) |
| misspellings | accomodate, accomodation, adminstration, anser, ballance, belive, carful, definetly, embarassed, embarassing, equiped, fransisco, inadvertantly, incidently, occured, occuring, orignal, pallette, pannel, prefered, slighty, sory, stoping, tommorow, transfered, tripple, ukranian, untill, wierd |
| fragments | coul (could), fcat (fact), mazing (amazing), nable (unable/enable), stong (strong), wno (won) |

## Kept on review (borderline)

These words were rejected by every oracle but kept. Any of them can be removed later by adding it to
the blocklist.

- **Names that are also misspellings:**
  - `grammer` (Kelsey Grammer)
  - `faithfull` (Marianne Faithfull)
  - `frist` (Bill Frist)
  - `holliday` (Doc Holliday)
  - `propper`
  - `collison`
  - `durning`
  - `cristal` (the champagne)
  - `ghandi`
  - `haskel`
  - `jenkin`
  - `christan`
  - `tylor`
  - `mistry`
  - `sherif`
  - `agust`
  - `evey`
  - `buble`
  - `michal`
  - `ricard`
  - `herat` (the city)
  - `radom` (the city)
  - `menton` (the town)
  - `goole` (the town)
- **Archaic, variant or dialect spellings:**
  - `simular`
  - `generall`
  - `conquerer`
  - `tieing`
  - `undoubtably`
  - `irregardless`
  - `alway`
  - `compleat`
  - `surprize`
  - `goodby`
  - `milage`
  - `programing`
  - `propellor`
  - `publically`
  - `merchandize`
  - `dependance`
  - `connexion`
  - `licenced`/`licencing`
  - `focussed`
  - `mysel`
  - `ither`
  - `doest`
  - `hight`
  - `heigh`
  - `happed`
  - `alow`
  - `owd`
  - `dere`
- **Real words that the oracles lack:**
  - `ait`
  - `oud`
  - `thill`
  - `whare`
  - `yod`
  - `calender`
  - `carless`
  - `pervious`
  - `intension`
  - `retuned`
  - `recoding`
  - `repot`
  - `resect`
  - `donee`
  - `worts`
  - `umbers`
  - `laet`
  - `tody`
  - `fucus`
  - `stollen`
  - `heathy`
  - `scarry`
  - `spirt`
  - `eery`
- **Abbreviations and tech words:**
  - `cnt`
  - `lts`
  - `ist`
  - `rcd`
  - `ecd`
  - `cond`
  - `inl`
  - `hmi`
  - `iea`
  - `hsa`
  - `params`
  - `coords`
  - `distro`
  - `stdout`
  - `gitlab`
  - `golang`
- **Casual-register spellings, kept on purpose:**
  - `-in'` forms (`doin`, `lookin`, `gettin`, `somethin`)
  - `nite`
  - `skool`
  - `tuff`
  - `altho`
  - `nuff`
  - `smth`
  - `wyd` (allowlisted)
- **Non-standard plurals that are in use:**
  - `advices`
  - `aircrafts`
  - `feedbacks`
  - `softwares`
  - `offsprings`
  - `arithmetics`

The rest of the 1,455 rejected candidates were left alone because each is a name, an abbreviation,
a foreign word, or too short to judge (most two- and three-letter forms). The judgement favoured
keeping a word. Removing one is a blocklist line plus a rebuild, while a real word removed by
mistake costs the people who type it.

## Geometric accuracy tests and the frozen samples

After the first rebuild, four geometric-swipe accuracy tests failed their floors. The QWERTY and
Dvorak CLEAN top-3 scores were 0.9667 against a floor of 0.97, the Dvorak TYPICAL top-3 score was
0.908 against 0.92, and the short-word fade check was 0.8227 against 0.8252.

**Cause.** `GeoAccuracyHarness.stratifiedSample` re-derived its words from the dictionary by
shuffling each bucket, so deleting tail words reshuffled the sample. Run on one fixed sample, the
old and new dictionaries gave bit-identical accuracy for QWERTY and Dvorak, in CLEAN and in
TYPICAL.

**Fix.** The samples are now frozen in `src/test/resources/geo/samples/` (12 fixtures written from
the HEAD dictionary with `-PgeoFreezeSamples=true`). A sampled word that leaves the dictionary is
dropped by name and logged; the sample is never reshuffled.

**Result on the new dictionary.** All 32 printed accuracy, recall, canary, ceiling and short-word
lines equal HEAD's. The `GeoShortWordTest` short-word top-1 is withFade=80.0% and noFade=80.0% on
both dictionaries. None of the 40 removed words was in any sample. The one line that moved is the
frequency-prior ablation: TYPICAL top-1 *without* the prior rose from 81.50% to 81.83%, because the
removed junk words had been winning there as competitors. The floors were not changed.
