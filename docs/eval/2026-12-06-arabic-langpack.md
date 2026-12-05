# Arabic (`ar`) language pack: sources, filtering and evaluation (2026-12-06)

Requests: GH #88 and #195 (Arabic). Built on branch `agent/ar-pack`; app code is unchanged (main is
frozen at v2.0.0-rc.1), so this is a data pack plus scripts, a test and this note.

Result: `scripts/dictionaries/langpack-ar.zip`, **490,407 bytes, sha256
`04c14b661262e8e3c2bed079b9ff733465324824139aa2761ba8cbb1461fb56e`**, manifest version 2,
**50,000 words**, no CTC model. Members: `dictionary.bin` (CKDT v2, 1,586,906 bytes),
`unigrams.txt` (5,000 words), `manifest.json` (with `license`, `attribution`, `source`) and
`NOTICE.txt`.

## Reproduce

```bash
# First build (no published pack yet, so no carryover basis): --bootstrap.
python3 scripts/build_wordlist.py --lang ar --bootstrap --write
python3 scripts/generate_unigrams.py --lang ar --output scripts/dictionaries/ar/unigrams.txt \
        --top-n 5000 --only-in-words scripts/dictionaries/ar/ar_words.txt
python3 scripts/build_langpack.py --lang ar --name Arabic --dict scripts/dictionaries/ar/ar_enhanced.bin \
        --unigrams scripts/dictionaries/ar/unigrams.txt --version 2 --output scripts/dictionaries/langpack-ar.zip
# Every later rebuild (carryover basis = the published zip):
python3 scripts/build_all_languages.py --lang ar
```

Inputs: wordfreq 3.1.1 (`ar`), hunspell 1.7.3, the Ayaspell files pinned by sha256 in
`scripts/corpus_blend.py` `FILE_HUNSPELL["ar_ayaspell"]` (fetched into
`~/.cache/cleverkeys-corpora/hunspell/`, never the repo). The `build_all_languages.py` rebuild,
run after the first build, produced a byte-identical zip (same sha256).

## 1. Sources and licences

| Source | Role | Licence |
|---|---|---|
| wordfreq `ar` (Robyn Speer et al.) | candidates and frequencies | CC BY-SA 4.0 |
| Ayaspell / hunspell-ar (Mohamed Kebdani; LibreOffice packaging by Ahmad Farghal), `LibreOffice/dictionaries` @ `951bb429` `ar/ar.{dic,aff}` | band-2 inclusion oracle, evidence only | GPL-2.0+ / LGPL-2.1+ / MPL-1.1 |
| LDNOOBW `ar` @ `5faf2ba4` | blocklist review input | CC BY 4.0 |

The pack is GPL-3.0-only like the other packs (CC BY-SA 4.0 adapts one-way into GPLv3).
`PACK_SOURCES["ar"] = ("wordfreq", "ayaspell")` in `scripts/build_langpack.py`, so the manifest
attribution and `NOTICE.txt` credit wordfreq (with its sub-sources) and Ayaspell, the way the
`fa` pack credits its Lilak oracle. No Ayaspell file ships in the pack.

Oracles considered:

- **AOSP LatinIME**: no Arabic dictionary upstream
  (`dictionaries/ar_wordlist.combined.gz` returns 404, 2026-12-06).
- **Ayaspell** (used): accepts 97.5 % of wordfreq's top 5,000 Arabic-letter tokens, 93.9 % of
  ranks 5k–20k, 90.2 % of 20k–40k, 85.9 % of 40k–60k, 83.1 % of 60k–80k. It is strict Modern
  Standard Arabic: it rejects the hamza-less and ى-final spellings people type every day
  (`الى`, `انا`, `فى`, `الذى`, `او`), so it is not used to drop words from band 1.

## 2. Filters, in build order (`build_wordlist.py --lang ar`)

`LANG_CONFIG["ar"]`: `script="arabic"`, `top=80_000`, `band=40_000`, `limit=50_000`,
hunspell oracle `provider:ar_ayaspell`, no foreign filter.

1. **Script gate** (`ARABIC_LETTERS`): U+0621–U+063A and U+0641–U+064A only, i.e. the 28
   letters, ء and its carriers آ أ ؤ إ ئ, ة and ى. Rejected tokens among wordfreq's first 60,000:
   997 with Latin letters (`the`, `a`, `http`, `of`), 122 with digits, 5 with Persian ی U+06CC
   (`علی`, `فی`, `إلی`, `الی`, `حتی`), 4 with a full stop (`ق.م`, `د.محمد`), 3 with `_`, and
   symbols. Also outside the gate: tatweel U+0640 (a stretching mark), the harakat U+064B–U+0652
   (wordfreq strips them anyway), U+063B–U+063F (letters of other languages), alef wasla ٱ U+0671
   (Quranic orthography; no Arabic layout has it) and every Persian/Urdu letter (ی ک گ پ چ ژ ڤ).
2. **Bands**: ranks below 40,000 are kept unless a negative fires; ranks 40,000–80,000 need
   Ayaspell's acceptance (6,147 rejected). Two-letter tokens: kept with Ayaspell's acceptance or
   zipf ≥ 3.0 (the bootstrap rule); 26 rarer ones dropped.
3. **Typo filter** (edit distance 1 to a much more frequent word, the shared classifier rule): 52
   fired; 44 dropped (ة/ه and ى/ي variants such as `المملكه`, `الوطنى`, hamza errors such as
   `الأتحاد`, `بالأضافة`, fragments), 8 rescued by the allowlist.
4. **Curation** (`scripts/dictionaries/ar/`):
   - `ar_allowlist.txt` (9): `و` (see below); `الحوكمة`, `الايمن`, `الآب` (real words the typo
     filter took for misspellings of `الحكومة`, `اليمن`, `الآن`); `لسا`, `ومين`, `دلوقت`,
     `هيكون`, `التانية` (everyday Egyptian/Levantine words).
   - `ar_blocklist.txt` (12): LDNOOBW's single words that are vulgar or a slur in every sense
     (`نيك`, `كس`, `طيز`, `زب`, `بز`, `متناك`, `متناكة`, `شرموطة`, `عرص`, `قحبة`, `خول`, `لوطي`).
     Kept out on purpose, as for `fa`: words whose main sense is ordinary, medical, legal or news
     vocabulary or a name (`فرج`, `قضيب`, `شاذ`, `اغتصاب`, `عاهرة`, `ثدي`, …) and the loanword
     `سكس` (fa keeps `سکس` for the same reason; it is rank ~1,000 in wordfreq ar because of web
     spam, so a maintainer may prefer to block it).
   - `ar_junk_blocklist.txt` (8): two-letter non-words the bootstrap rule kept: `ال` (the article
     alone), `لل`, `هذ` (truncated `هذا`), `يي`, `وو`, and `لة`/`بة`/`دة` (ة written for ه).
5. **Size cap** 50,000: the best-ranked survivors; 23,768 lower-ranked survivors cut.

Final classes: band 1 39,641; band 2 with Ayaspell 10,014; two-letter 336; allowlist 9.

Decisions:

- **Standalone `و`**: kept (the only one-letter word). Edited Arabic joins و to the next word
  (`وقال`), but informal typing detaches it (`و الله`): wordfreq ranks the bare token 6th
  (zipf 6.87). As a dictionary word it is never "corrected" and completions after it are
  unaffected. `ب ل ك ف` are proclitics and stay out.
- **Hamza forms**: never folded. `أن`/`ان`, `إلى`/`الى`, `أنا`/`انا` are separate entries, and
  both members of 1,771 such pairs are in the pack (4,526 hamza words have no hamza-less twin).
  This matches `ArabicScriptFold` (no table for `ar`) and Ayaspell's view that they are different
  spellings.
- **Hamza-less and ى-final spellings kept**: the app has no hamza-tolerant matching yet, so a
  user who types without hamza would otherwise get corrections on every common word.
- **No foreign filter**: tried against wordfreq `fa` and `ur` (with ي/ك/ى mapped to ی/ک); it
  dropped 56 words and nearly all were Arabic written without hamza or with final ى (`اعدام`,
  `احكام`, `اسرائيلي`, `اواخر`, `طبيعى`), which Persian and Urdu borrowed and spell that way.
- **Size 50,000**: the same as PR #182 and the other non-Latin packs (fa, he, uk, mk). wordfreq's
  Arabic list stays mostly real words well past rank 50k, but Ayaspell's acceptance falls to
  ~85 % there and the tail is dominated by names and spelling variants.
- **Unigrams**: wordfreq order, restricted to words of the built list (new
  `generate_unigrams.py --only-in-words`). Plain wordfreq `ar` would have put `the`, `of`, `http`
  in the Arabic language-detection list.

Pack statistics: word lengths 1 (1), 2 (336), 3 (2,940), 4 (10,172), 5 (12,829), 6 (10,846),
7 (7,313), 8 (3,519), 9 (1,403), 10+ (641). 11,234 words start with `ال`, 5,916 with `و`.
Letters: أ in 4,601 words, إ 1,425, آ 274, ؤ 358, ئ 1,274, ء 1,013, ة 8,053, ى 864.

## 3. Comparison with PR #182

PR #182 (Fouez Mahrouk, 2026-09-10, `scripts/dictionaries/langpack-ar.zip`, commit `5b742a1f`)
asked for the same thing and supplied a 50,000-word list. Decoded, it is wordfreq's `ar` top
50,000 (99.6 % overlap with wordfreq, same order), clean MSA with no duplicates or harakat; its
manifest has no `license`/`attribution`/`source` and the zip has no `NOTICE.txt`, which the
CC BY-SA data requires. Thanks to the contributor for the request and the list; this pack is built
from the same upstream through the project's pipeline so that it carries its attribution and
filters.

| | PR #182 | this pack |
|---|---|---|
| words | 50,000 | 50,000 |
| in both | 47,994 | 47,994 |
| only in this one | 2,006 | 2,006 |
| Latin-letter entries | 694 | 0 |
| Persian/Urdu-letter entries | 5 (`علی فی إلی الی ڤي`) | 0 |
| one-letter words | 0 | 1 (`و`) |
| licence metadata / NOTICE | none | GPL-3.0-only, wordfreq + Ayaspell credit, NOTICE.txt |

The 2,006 PR-only words: 694 Latin, 5 Persian-letter, and 1,307 Arabic-letter, of which 1,251
are ranks 40k–50k that Ayaspell rejects (names such as `بابتيست`, `باكستر`, `شيبارد`; ة→ه and
missing-hamza variants such as `الماده`, `اداره`, `اعاده`; hamza errors such as `الإشتراكي`,
`شيئآ`), 44 typo-filter drops and 12 blocklist entries. In their place come Ayaspell-accepted words
from ranks 50k–58k (`والأعراض`, `للمناسبات`, `مجموعتي`, `للتوزيع`, …) and `و`. For the 47,994
shared words the frequency rank byte is the same (median difference 0).

## 4. Tests

`src/test/kotlin/tribixbite/cleverkeys/langpack/ArabicLangpackTest.kt` (mock tier, registered in
`build.gradle`), through the app's real readers:

- manifest code/word count/no model, `GPL-3.0-only`, attribution naming wordfreq, CC BY-SA 4.0
  and Ayaspell, `NOTICE.txt` present;
- `CkdtDictionaryReader` import caps, 50,000 entries;
- every word in `ARABIC_LETTERS`; no Latin/Persian/tatweel/alef wasla; `و` the only one-letter word;
- profanity and the reviewed fragments absent, ordinary vocabulary from the same source present;
- core words in the top 40; the loader's prefix index and a `WordPredictor` (language `ar`) over
  the loaded pack offer `التي`/`الذي` for `ال`, `في` for `ف`, `من` for `م`, `على` for `عل`,
  `الذي` for `الذ`, `إلى` for `إل`;
- `WordChars`: every pack word is spelled with letters; in `قال إن الكتاب، في المكتبة؟` exactly
  the Arabic letters are word characters (not `،`, `؟`, space);
- no fold: `ArabicScriptFold` leaves every word unchanged (same instance) for `ar`; hamza and
  hamza-less forms are both words; `واضاف` is not matched to `وأضاف`; Persian `فی` is not a word;
- swipe: no CTC row for `ar`, an imported ar pack is not CTC-eligible, and the geometric engine
  templates all 50,000 words on `arab_pc` and `arab_pc_hindu`; on `arab_alt` exactly the 1,699
  words with آ or إ cannot be templated (pinned, see §5).

Results (`scripts/gradle-guard.sh runMockTests`, 2026-12-06):

- **Red** (fail-first): the same classes run with PR #182's zip in place of the pack: 16 tests,
  6 failures — `manifestMatchesTheDictionaryAndCarriesTheAttribution` (license was an empty
  string), `everyWordIsSpelledWithArabicLettersOnly` (`information`), `profanityAndReviewed…`
  (`نيك`), `noLookupFold…` (`فی` was a pack word), the swipe test (`the`, `http`, `of` cannot be
  templated on `arab_pc`), and `PublishedPackDataIntegrityTest` (no `NOTICE.txt`).
- **Green** with this pack: `ArabicLangpackTest`, `PublishedPackDataIntegrityTest`,
  `PersianLangpackTest`, `WordPredictorHalfSpaceTest`: **OK (37 tests)**, 0 skipped. The first
  green run found the Arabic Alt gap of §5 (the test then pinned it).

## 5. Layout coverage

The Arabic layouts (`arab_pc.xml`, `arab_pc_hindu.xml`, `arab_alt.xml`) declare no language,
so the pack binds through Multi-Language settings.

- **Arabic PC** and **Arabic PC (Hindu numerals)**: all 36 letters of the pack's alphabet, 33 as
  main keys and أ / إ / آ as symbols (أ on ا, إ on غ, آ on ى; the lam-alef key types `لا`). Every
  pack word projects onto both layouts.
- **Arabic Alt**: **no آ and no إ** anywhere on the layout (أ is on ا, ئ on ى). The 1,699 pack
  words spelled with one of them (274 with آ, 1,425 with إ, including `إلى`, `إن`, `الآن`,
  `آخر`, `الإسلام`) can be neither typed nor swiped there. The test pins that exact set; adding
  the two letters to `arab_alt.xml` is a layout change for after the tag. `arab_hamvaj_tly.xml` is a Persian-script Talysh layout (no ؤ ة ك ى ي), not an
Arabic one.

## 6. Known limits

- **Swipe is geometric only.** There is no Arabic CTC encoder (`CtcLanguageSupport` has no `ar`
  row and an imported pack is not eligible for the a–z encoder), so Arabic swipes use the
  geometric engine and tap typing; same as `fa`.
- **No hamza-tolerant matching.** A word typed without its hamza matches only when the
  hamza-less spelling is itself in the pack (1,771 common words are; `واضاف` → `وأضاف` is left
  to ordinary one-edit autocorrect). An `ar` lookup fold or a hamza-aware edit cost is an app
  change, for after the tag.
- **Clitics.** Arabic attaches و ف ب ل ك and ال to words; the pack lists the attached forms that
  wordfreq saw (11,234 `ال…` words) rather than composing them, so rarer prefixed forms are
  absent. The noisy-channel ranking item for Arabic prefixes (`memory/todo.md` 13b) still needs
  an eval with this pack.
- **Dialect coverage** follows wordfreq's web/subtitle mix: Egyptian and Gulf forms in the top
  ranks are in; rarer dialect words are not. Five reviewed ones were rescued from the typo filter.
- **Root `NOTICE` not updated.** Its word-frequency overview lists every published pack and is
  packaged into the APK (`assets/licenses/NOTICE.txt`), so adding the `langpack-ar.zip` row and
  the Ayaspell credit is an APK change, left for the merge after the tag. The pack's own
  `NOTICE.txt` and manifest already carry the full attribution.
- Not checked on a phone (the test phones were in use): import, the bar, and swipe feel on a
  device remain a device item.

## 7. Publishing

The pack is not uploaded anywhere. To publish it with the other packs (maintainer):

```bash
gh release upload langpacks scripts/dictionaries/langpack-ar.zip --repo tribixbite/CleverKeys
```
