# Dictionary Pipeline Skill

Use this skill when building, modifying, or quality-checking dictionaries and contractions for CleverKeys.

## Quick Reference

### Spec & Architecture
- **Full spec**: `docs/specs/english-dictionary-pipeline.md`
- **Language system spec**: `docs/specs/dictionary-and-language-system.md`
- **Per-language storage**: `docs/specs/language-specific-dictionary-manager.md`

### Key Directories
- **Assets (shipped)**: `src/main/assets/dictionaries/`
- **Build scripts**: `scripts/`
- **Curated sources**: `scripts/dictionaries/{lang}/`
- **Contraction sources**: `src/main/assets/dictionaries/contractions_*.json`

## Dictionary Files

### What the App Loads at Runtime
(`OptimizedVocabulary` was DELETED with the neural engine, 2026-08-18/ADR-011 — do not cite it.)
| File | Loaded By | Purpose |
|------|-----------|---------|
| `{lang}_enhanced.bin` | `WordPredictor` + `DictionaryDataSource`, both via `BinaryDictionaryLoader` (langpack `files/langpacks/{code}/dictionary.bin` first, bundled asset second); the swipe engines parse CKDT via `swipe/geometric/CkdtDictionaryReader` (`CtcCkdtLexicon`, geometric adapter, installed-pack measurement) | Main vocabulary (CKDT V2 binary) |
| `{lang}_enhanced.json` | `WordPredictor` / `DictionaryDataSource` JSON fallback (then `.txt` as last resort) | Fallback if binary fails; also the CTC en lexicon (`EN_JSON` source) |
| `contractions.bin` | `ContractionManager.loadMappings()` | Fast contraction lookup |
| `contractions_non_paired.json` | `ContractionManager` (JSON fallback) | `dont→don't` mappings |
| `contraction_pairings.json` | `ContractionManager` (JSON fallback) | Possessive + contraction variants |
| `contractions_{lang}.json` | `ContractionManager.loadLanguageContractions()` | Per-language contractions |

### What the App Does NOT Load
| File | Status | Notes |
|------|--------|-------|
| `en_enhanced.txt` | Deleted | V1 word list. DELETED 2026-07-03 (was never loaded at runtime). |
| ~~`contraction_pairings_cleaned.json`~~ | Deleted | Cleaned subset, never referenced in code. DELETED (`030265ee`); absence re-confirmed 2026-09-01. |

`contractions_en.json` IS loaded (`ContractionManager.loadLanguageContractions("en")`, the tap
path's alias set) and is NOT a mirror of `contractions_non_paired.json`: 119 vs 120 keys at HEAD
(2026-10-23). `lets` is only in `contractions_en.json` (tap alias `lets` + space → `let's`; PAIRED
for swipe since 2026-10-07), `etoo` and `high-falutin` only in `non_paired`. See
`contraction-system.md` §6c.7 before touching either.

## Build Commands

### All languages — one-pass evidence classifier (`build_wordlist.py`, 2026-07-20)
`scripts/build_en_wordlist.py` was RENAMED + generalized to
`scripts/build_wordlist.py` (`--lang <code>`, default en; `--lang en` is
bit-identical to the old script). Per-language knobs live in its `LANG_CONFIG`
table: script gate (latin/greek/cyrillic/hebrew — hebrew added by ARC-056,
`538a1633`), ed1 alphabet, oracle set, case policy (`en` / `de_nouns` /
`plain`), band boundaries, `--limit` size cap, carryover basis, MUST_INCLUDE
guards.
```bash
# Report mode (no files touched): classification counts + review artifacts
python3 scripts/build_wordlist.py --lang fr
# Regenerate <lang>_words.txt + <lang>_enhanced.bin (assets copy for bundled langs) + verify
python3 scripts/build_wordlist.py --lang fr --write
# EN extras: --eval / --eval-blind (held-out user-export coverage; EN-only data)
python3 scripts/build_wordlist.py --eval-blind
# First build of a NEVER-SHIPPED language: --bootstrap permits a missing
# carryover basis (normally a hard failure — a lost basis is a regression,
# not a bootstrap). Used for the ARC-056 uk/bg/mk/he first builds.
python3 scripts/build_wordlist.py --lang uk --write --bootstrap
# Full per-language pipeline (classifier → unigrams → langpack; the prefix-boost
# step is disabled for every language — see Pitfalls):
python3 scripts/build_all_languages.py --lang fr,de
```
Oracle tiers (configured-but-missing oracle = hard build failure):
- **Tier A** (spellcheckers + AOSP): en (hunspell en_US ×3 case forms + aspell
  en_GB + NLTK + pyspell), fr (hunspell fr_FR + aspell fr + pyspell), de
  (aspell de + pyspell, `case_policy=de_nouns` — cap-acceptance IS
  spell-validity), es (aspell es + pyspell), nl (hunspell nl_NL + pyspell),
  ru (hunspell ru_RU + pyspell)
- **Tier B** (pyspellchecker + AOSP): it, pt
- **Tier C** (AOSP-only band-2 oracle): sv, el, tr, he (sole oracle: AOSP
  LatinIME `iw` snapshot; no hunspell/aspell/pyspell he data exists here)
- **Tier D** (no oracles, band == top, negatives-only): id, ms, tl, plus
  uk/bg/mk — Tier D by circumstance, not design (probed 2026-09-01: no AOSP
  dict upstream, no packaged hunspell/aspell, no pyspellchecker data; the
  cross-Cyrillic foreign-dominance filter is the load-bearing negative)
- **sw**: NOT ported (no wordfreq data) — corpus-file pipeline via
  `scripts/sw_words.txt`, orchestrated by `build_all_languages.py`.
EN-only elements (documented omissions elsewhere): BRITISH_RULES, NLTK,
VALID_SEED_KEEP, held-out eval, flat-JSON asset fallback.
Case forms: UPPER−Cap−lower = true initialisms (raw UPPER acceptance leaks
every proper noun); `plain` languages use Cap−lower as name-rescue evidence.
One-letter words survive only by carryover (`len(w)==1` keeps a word only if already shipped), so no non-en dictionary has any (it `è`, fr `à`, es `y`); adding them is a maintainer decision (it attempt failed the tap gate, `docs/eval/2026-11-19-italian-accent-spellings.md`). Curation files accept accented Latin since 2026-11-19 and refuse a malformed line (they used to skip it silently).
Curation: `scripts/dictionaries/<lang>/<lang>_allowlist.txt` (force-keep,
delete-to-exclude), `<lang>_junk_blocklist.txt` (force-drop of reviewed non-words that are not
accent spellings, `word  # reason`; § Foreign leaks) and `<lang>_blocklist.txt` (force-drop; en's includes the
AutocorrectTest inputs tge/broight/questin/… which must NEVER become dict
words). Bands: rank<band conservative, band..top requires a positive oracle.
Guards hard-fail the build. Held-out eval: `en_user_export_eval.txt`
(gitignored — personal vocabulary).
Gotchas discovered 2026-07-20 (encoded in the script):
- wordfreq CASEFOLDS: German ß→ss. Since 2026-11-25 `build_wordlist.py` respells the de stream
  with `scripts/sharp_s.py` (`LangConfig.sharp_s` = the de_DE_frami oracle, pinned in
  `corpus_blend.FILE_HUNSPELL`, plus the de LM's Leipzig counts; split pairs carry a frequency
  column in `de_words.txt`); review artifact `cleverkeys-dictgen-de-sharp-s.txt`. The tap eval's
  population grows with a lexicon change: compare pairs with `STATIC_LM_EVAL_TARGETS_IN`. And Greek final
  sigma ς→σ (whole el stream + shipped pack are σ-final; the AOSP el oracle is
  remapped to match — see `load_aosp`).
- fr/it contraction maps are ~22–26k elision-expansion tables → demoted to
  positive-evidence-only (`FUNC_FORCEKEEP_MAX`); small maps (en/nl/de) still
  force-keep.
- `build_dictionary.py`'s junk blocklist is ENGLISH-ONLY ("hav" is Swedish
  'sea', "teh" is Indonesian 'tea') — gated on `--lang en`.

### Rebuild Contractions
```bash
python3 generate_binary_contractions.py \
  ../src/main/assets/dictionaries/contractions_non_paired.json \
  ../src/main/assets/dictionaries/contraction_pairings.json \
  ../src/main/assets/dictionaries/contractions.bin
```

### Build Language Pack
```bash
# Two-step build from wordfreq
python3 get_wordlist.py --lang sv --output sv_words.txt --count 50000
python3 build_langpack.py --lang sv --name "Swedish" --input sv_words.txt --use-wordfreq --output langpack-sv.zip

# From pre-built binary
python3 build_langpack.py --lang sv --name "Swedish" --dict ../src/main/assets/dictionaries/sv_enhanced.bin --output langpack-sv.zip
```

### Inspect a Binary Dictionary
```python
import struct
with open('en_enhanced.bin', 'rb') as f:
    magic = struct.unpack('<I', f.read(4))[0]    # 0x54444B43 = "CKDT"
    version = struct.unpack('<I', f.read(4))[0]   # 2
    lang = f.read(4).decode().rstrip('\x00')       # "en"
    word_count = struct.unpack('<I', f.read(4))[0] # 98140
    canonical_offset = struct.unpack('<I', f.read(4))[0]
    f.seek(canonical_offset)
    for i in range(word_count):
        wlen = struct.unpack('<H', f.read(2))[0]
        word = f.read(wlen).decode('utf-8')
        rank = struct.unpack('<B', f.read(1))[0]
        # rank 0 = most common, 255 = least common
```

## Contraction System

### How It Works
1. **Load**: `ContractionManager.loadMappings()` loads `contractions.bin` (or JSON fallback)
2. **Decode**: CTC and geometric decode letter-only surfaces, then apply their canonical display overlays.
3. **Present**: `SuggestionHandler` preserves paired collisions and confidence-sensitive possessive ordering; there is no unconditional +1000 swipe contraction boost. See `contraction-system.md` before modifying these rules.
4. **Per-language**: `loadLanguageContractions(langCode)` adds language-specific mappings (fr, it, etc.)

### Contraction Files Explained
- **`contractions_non_paired.json`** (119 entries): Direct mappings where the apostrophe-free form is NOT a real word. `dont→don't`, `cant→can't`, `im→i'm`
- **`contraction_pairings.json`** (10,637 lines): Mappings where the base IS a real word. `well→we'll`, `shell→she'll`. Includes every possessive (`aaron→aaron's`).
- ~~**`contraction_pairings_cleaned.json`**~~: real contractions only, no possessives. Never loaded; DELETED (`030265ee`).

### Adding a Contraction
1. Add to `contractions_non_paired.json` (swipe REPLACE set). Add it to `contractions_en.json`
   too only when the tap path should alias it; the two files differ by design (Pitfall 3)
2. Rebuild binary: `python3 generate_binary_contractions.py ...`
3. Copy `contractions.bin` to assets

## Modifying the English Dictionary

### Adding Words
1. Add to `scripts/dictionaries/en/en_words.txt` (sorted alphabetically)
2. Rebuild: `python3 build_dictionary.py --lang en --input dictionaries/en/en_words.txt --output ../src/main/assets/dictionaries/en_enhanced.bin --use-wordfreq`
3. Verify word count matches

### Removing Words (Misspellings, Offensive)
1. Remove from `scripts/dictionaries/en/en_words.txt`
2. Rebuild binary (same command as above)
3. Document removals in commit message and spec

### Run Misspelling Detection
```bash
cd scripts/
python3 detect_misspellings.py                    # default: 4+ char, gap >= 1.5
python3 detect_misspellings.py --min-gap 2.0      # stricter (fewer results)
python3 detect_misspellings.py --min-len 3        # include 3-char words
# Output: scripts/misspelling_review.txt
```
Dependencies: `pip install wordfreq pyspellchecker nltk metaphone`
Pipeline: whitelist(NLTK+pyspell+hunspell+British+contractions+possessives) → edit-distance-1 → zipf gap → foreign-language filter.
See `docs/specs/english-dictionary-pipeline.md` "Misspelling Detection Pipeline" section.

## Source Corpora

| Source | File | Words | Format | Quality |
|--------|------|-------|--------|---------|
| Norvig Web Corpus | `en_norvig_50k.txt` | 50k | `word\tfreq` | Contains internet misspellings |
| OpenSubtitles | `en_opensubtitles_50k.txt` | 50k | `word freq` | Contains slang/informal |
| wordfreq library | `en_wordfreq_words.txt` | 25k | `word` per line | Aggregated, most reliable |

## Supported Languages

### Bundled in App
en (98,098 since 2026-12-01; 98,099 since 2026-11-29; was 98,140), es (50k), fr/de/it/pt/sv (40k each) — dictionaries only (prefix
boosts are dead; see Pitfalls). Note: 98,140 is the dictionary record count
(all distinct, verified); the CTC a–z trie holds 98,122 distinct SURFACES
after the strip-policy dedupe (`CtcBundledLexiconEmitBudgetTest`) — different
numbers measuring different things, both correct.

### Langpacks via `build_all_languages.py` (scripts/dictionaries/langpack-*.zip)
es fr de it pt sv (40–50k) · nl tr (40k) · ru (50k) · el (~39.9k survivors)
· id/ms/tl (~26–29k survivors) · sw (20k, corpus list)
· ARC-056 (2026-09-01): uk (50k) · bg (~35.0k survivors) · mk (50k) · he (50k)

### Available via wordfreq (user-buildable, add a LANG_CONFIG entry)
50+ languages including ar, bn, cs, da, fi, hi, hu, ja, ko, pl, ro, vi, zh
(bg/he/uk graduated to configured languages with ARC-056)

## Runtime user-dictionary policies (pointers, October 2026)

The built dictionaries are half the story; the per-user layer has its own rules, each with a
pure test. Read these before touching custom-word frequency, swipe ranking of user words or the
add-to-dictionary offers:

- **Swipe priority** (Normal / High / Highest per custom word, `b2031f90`): a fixed CTC and
  geometric bonus for words the swipe already passed close to; tap prediction untouched. Costs
  per level in `docs/eval/2026-10-08-user-swipe-priority.md`; user docs
  `docs/wiki/typing/user-dictionary.md`.
- **Legacy frequency 100** (`051dca51`, `8f4bdf2b`): every pre-2.0 writer stored custom words at
  100 (the default is 255 since `4525eb9c`). `LegacyCustomWordFrequency` (pure) drives the
  Custom-tab offer, `CustomDictionarySource.raiseLegacyFrequencies` raises only words still at
  100, the dismissal is the internal per-language pref `legacy_custom_freq_offer_dismissed`
  (never exported), and `UserWordFrequency.liftedForPriority` / `restoredAfterLift` handle the
  add/edit dialog's lift to 255 on High/Highest and its restore on Normal.
  `DictImportPlanBuilder` still gives 100 to a backup entry that carries no frequency, which is
  why the offer can return after an import.
- **No dictionary offers in terminal or blind fields** (`fd3eec40`): the exact-add chip and the
  "Add to dictionary?" prompt are suppressed wherever the tracked word cannot be verified
  (`TerminalUtils.editorKind` ≠ TEXT). Termux offered `+foocbar` after a toolbar Ctrl+C.
- **Two frequency scales** (`ee32d912`; CLAUDE.md "tap predictor and swipe lexicon use different
  frequency scales"): the tap predictor loads `en_enhanced.bin` (rank byte, 0 = most common);
  `en_enhanced.json` is the CTC swipe lexicon on a compressed 134..255 scale, and 98,139 of
  98,140 words differ between them (`help`/`hello` are 39 ranks apart, not 20). Any JVM tap
  harness must load the `.bin` through `ShippedTapDictionary`; `ShippedTapDictionaryDriftTest`
  pins fixture == production load and forbids a tap harness built from the JSON. The autocorrect
  constant `DROPPED_DOUBLE_MARGIN_STEPS = 64` (DD-M) was tuned on the `.bin` scale — an M
  measured on the JSON (the first M=32) kept `helo` → `help` on phones.
- **Stored casing of a keyboard-added word** (2026-11-25): every IME add path (prompt, "+word",
  autocorrect undo, Prefer offer) stores `SuggestionHandler.userWordStorageForm(word)`, which is
  `UserWordCasing.storageForm`: a word whose only capital is its first letter, sitting where
  auto-capitalisation capitalises (a port of `TextUtils.getCapsMode` over the editor text read
  after the commit; setting on and a CAP_SENTENCES / CAP_WORDS field), is stored lowercase. The
  stored casing is restored on every prediction (`WordPredictor.applyUserWordCase`, #72), which
  is why `Parcero` typed at a field start came out capitalised mid-sentence. A sentence-start
  name or German noun is stored lowercase too (Shift cannot be attributed there); the bar's
  `shouldCapitalize` and the swipe commit's auto-cap still capitalise it at a sentence start.
  The confirmation and its undo use the stored form. Pinned by `DictionaryAddUndoTest`.

## Common Pitfalls

1. **`en_enhanced.txt` is NOT the source of truth** — it's vestigial V1. The real source is `scripts/dictionaries/en/en_words.txt` and the `.bin` is what ships.
2. **`build_langpack.py` requires `--input` or `--dict`** — it cannot generate words from nothing.
3. **`contractions_en.json` and `contractions_non_paired.json` are NOT mirrors** (119 vs 120 keys, 2026-10-23). `en.json` keeps the tap alias `lets` on purpose (`contraction-system.md` §6c.7); `non_paired` carries `etoo` and `high-falutin`. Both load; "sync them" would re-break `lets`.
4. **Prefix boosts are DEAD — do not regenerate them.** Their only consumer (the neural beam search) was deleted with the neural engine on 2026-08-18 (ADR-011); `src/main/assets/prefix_boosts/` no longer exists, and every `boost` flag in `build_all_languages.py` is `False` (2026-09-03) so a bulk rebuild cannot resurrect the tree. `LanguagePackManager` still ACCEPTS a pack-side `prefix_boost.bin` and copies it on import (so old packs install cleanly) but nothing reads it back.
5. **`build_all_languages.py` refuses to regenerate en in bulk runs** — the English dict is frozen at 98,098 words; rebuild it only deliberately via `build_wordlist.py --lang en --write`.
6. **Removing an English word = `en_blocklist.txt` + `build_wordlist.py --lang en --write`** (2026-11-29: `youl`, then a
   41-word junk pass; method, removed list and the borderline words KEPT: `docs/audit/2026-11-29-english-junk-words.md`).
   The build reproduces HEAD exactly except that it re-adds `etoo` (a contraction key, force-kept as `func`),
   which is an injected-only alias by design, so `etoo` is blocklisted too. Diff the json (one line) and the
   CKDT canonical list before committing; copy `en_enhanced.json` to `web_demo/` (byte copy).
   Pinned by `EnglishJunkWordDriftTest` (every blocklisted word absent from bin + json).

## Foreign leaks, the ghost rule and the junk queue (2026-12-01)

Review and numbers: `docs/eval/2026-12-01-foreign-leaks.md`. Pinned by `ForeignLeakDriftTest`.

- **What leaked.** Web text in every language holds English, and wordfreq counts `I'm` typed without
  its apostrophe as `im`, the split-off tail of `don't` as `nt`. Band 1 kept them: fr/es/it/pt/sv
  listed `im` (rank 140-151), six lists `nt`, fr `ive`, en French `cest`. The collision guard is
  membership-only (`ContractionCollisionDemotion`, `build_contraction_collisions.py`), so en + fr
  kept a typed `im` instead of writing `I'm`.
- **Reviewed drops** live in `<lang>_junk_blocklist.txt` (en: `en_blocklist.txt`), NOT in
  `<lang>_blocklist.txt`: every entry of that file names an accented twin and
  `AccentSpellingDriftTest` holds it to that. The builder reads both.
- **Ghost rule** (`build_wordlist.py`, `GHOST_*`, `english_replace_keys`): a candidate that is an
  English REPLACE key (non-paired tables minus pairing bases) is dropped (`ghost:en:i'm` in the
  review artifacts) when the contraction is common in English (zipf ≥ 3.5), at least 1.0 zipf rarer
  in the target language, and the target has NO STRICT attestation of the key: the case-probing
  spellchecker's lowercase/Capitalised acceptance (fr hunspell, de/es aspell), else the UNFLAGGED
  AOSP headwords (it/pt/sv; AOSP flags `im` and `NT` as abbreviations). It also stops new ones
  entering at the size cap (`dont`, `cant`, `thats`, `whats` sat just below it in five lists).
  Exempt: the language's own contraction keys and its allowlist. Guards (`must_include`): de `im`,
  fr `dont`, sv `hed`, en `lamour`.
- **Check native use before dropping a short token.** Kept on review: sv `nt` (chat Swedish for
  `inte`: 27 of 29 corpus tokens; sv_allowlist), pt `whats` (WhatsApp; pt_allowlist), en `jai` (the
  name, jai alai; AOSP) and `ques` (hunspell accepts it). The check: sample the Leipzig
  corpus of the LM (`~/.cache/cleverkeys-corpora/leipzig/`) and look at the case forms: an
  all-capitals token (`NT`, `IM`, `IVe`, `CEST`) is an abbreviation people type with Shift, not a
  lowercase list word.
- **Elision clitics are list words on purpose** (2026-12-02): it `dell dall sull nell quell quest`,
  fr `jusqu lorsqu qu` look like junk in the queue (hunspell and kaikki reject them) but a swipe or
  bar tap of the clitic before the apostrophe key needs them; typed elisions do not
  (`ElisionRule`, the tables). Keep all or none (`ForeignLeakDriftTest.QUEUE_KEPT`). it `piú` is
  the acute house style, not junk. de `ber` was junk (broken `über`, `Novem- ber`, `ber.`).
- **Paired bases are out of scope.** `well`, `hell`, `shell`, `were` in the de/fr/it/pt/sv lists
  are English words, not ghosts; dropping English words from other lists is the separate,
  unapproved "R2".
- **Junk queue.** `python3 scripts/list_audit.py --lang <l> --out <tsv>` lists the words that
  hunspell rejects (lowercase and Capitalised) AND the kaikki.org Wiktionary extract lacks for
  that language, most frequent first. It decides nothing: about half of the frequent rows are
  junk, the rest abbreviations, brands and slang. First queues (the 5,000 most frequent words of
  each list): `docs/eval/2026-12-01-list-audit/`. Oracles are cached in
  `~/.cache/cleverkeys-corpora/hunspell/`, the Wiktionary word sets in `…/kaikki/`.
- **After any drop**: rebuild in a scratch copy (below), `build_contraction_collisions.py`, the
  language packs, the model only if it names a dropped word (fr.cklm named `nt` and `ive`), and
  replay real swipe traces on both lexicons (the eval note has the harness and its numbers).
- **One-letter words** are in the English list only (a–z and 17 accented letters, by carryover),
  and nothing in either swipe engine filters them out (`CtcBeamDecoder` accepts depth 1,
  `TemplateGenerator` builds a loop template). A filter dropping one-key words from every swipe
  slate (`f7b78bc88`, 2026-12-01) was reverted before the 2.0 tag (maintainer, 2026-12-02): the
  measured gain was one FUTO trace in 6,277 (en top-1 93.58 → 93.60), and it removed `a` and `I`
  for a finger that slips onto a neighbouring key while aiming for them, and for a continuous-swipe
  segment that dwells on `i` or `a` (r49 device test `SmartAutoSpaceTest`
  `oneLetterContinuousRoute…`). Revisit only with real-user evidence that one-letter words
  displace the intended word, and keep continuous swipe's one-key segments out of any filter.

## Accent misspellings: audit every accented Latin lexicon after a rebuild (2026-11-19/20)

wordfreq counts unaccented web typing (`francais`, `tambien`, `nao`, `perche`) as words, and the
classifier can keep them beside the accented form. Since the CTC collision alternates (2026-11-18)
a swipe offers every form of a surface, so such a spelling shows up in the slate. it, fr, es, pt and
de were cleaned (`docs/eval/2026-11-19-italian-accent-spellings.md`,
`docs/eval/2026-11-20-accent-spellings.md`), sv on 2026-11-22
(`docs/eval/2026-11-22-swedish-accent-spellings.md`: 89 candidates, 33 dropped).

- Find candidates: `python3 scripts/accent_twin_audit.py --words scripts/dictionaries/<l>/<l>_words.txt
  --oracle <hunspell dict path> [--oracle ...] --out <tsv>`. Rejected lowercase AND Capitalised
  while a group twin is accepted (keeps names and German nouns out). Review by hand; the reviewed
  drops go to `<l>_blocklist.txt` as `word  # twin[/twin]`; pinned by `AccentSpellingDriftTest`.
- Oracles that worked: fr = Grammalecte **"toutes variantes"** (Debian `hunspell-fr-comprehensive`;
  Termux's `fr_FR` is "classique" and rejects the 1990 reform `apparaitre`/`aout`); es = es_ES +
  es_MX + **es_AR** (voseo); pt = pt_BR + pt_PT; de = de_DE_frami (LibreOffice
  `raw.githubusercontent.com/LibreOffice/dictionaries/master/<dir>/…`; sv under `sv_SE/dictionaries/`).
  The script exits non-zero when hunspell accepts nothing (a 404 page saved as `.dic`).
- Kept on review, every language: real colliding words (the oracle accepts them), English words the
  text uses as they are, abbreviations, compound fragments, names spelled their owner's way, and
  spellings that were standard before a reform (fr 1990, es pre-2010 `guión`, pt pre-2009 `idéia`).
- When a candidate is also an English word, measure instead of guessing (sv 2026-11-22): with
  wordfreq, estimate the share of its frequency that is the twin typed in ASCII (twin zipf minus the
  language's median gap for plain misspellings, sv −2.55) and the share that is English (en zipf
  minus the median en→target gap, sv −2.33 for function words, −1.26 for content words). Drop at
  ≥ 10% ASCII share (sv `over` 35%), keep when English dominates and the ASCII share is ~0
  (`are`, `lost`). Look up colloquial forms before keeping them (sv `äre`, `pöjk`, `gö`), and
  remember agency names and acronyms (sv `Brå` explains a zipf-4 `brå`).
- Build in a scratch copy (`git archive HEAD scripts src/main/assets/dictionaries src/main/assets/lm`),
  never the shared tree. `build_wordlist.py` needs the AOSP snapshot, removed from the tree for
  F-Droid: fetch `…/LatinIME/+/refs/heads/main/dictionaries/<code>_wordlist.combined.gz?format=TEXT`,
  base64 → gunzip → `word\tflags` rows SORTED, `gzip.compress(body, 9, mtime=0)`; it must match
  PROVENANCE.md's sha256. Traps: fr marks entries `not_a_word=true` (no `flags=`) → flag `nonword`;
  pt = pt_BR ∪ pt_PT with **BR flags winning**. Reproduce the shipped bin from HEAD inputs first; a
  difference is input drift (fr: contraction keys added after the last build) to explain, not ignore.
- Then re-run the audit on the rebuilt list (the size cap admits new words), regenerate elisions
  (`extract_apostrophe_words.py --lang`) and `build_contraction_collisions.py`, rebuild
  `langpack-<l>.zip` (`build_all_languages.py --lang <l>`), and rebuild `<l>.cklm` only if it names a
  dropped spelling, under a gate pre-registered in its `LangConfig` (the Italian G1–G6). Lexicon
  shapes are pinned in `CtcCkdtLexiconTest` and `CtcMultiLanguageInstrumentedTest.SHAPES`.
- G4a (`STATIC_LM_MODEL_DIR=<dir> STATIC_LM_EVAL_LANGS=<l> … StaticLmTapEvalTest -PgeoFull=true`):
  the dir needs the shipped `<l>.json` sidecar beside `<l>.cklm` (`git show HEAD:src/main/assets/lm/<l>.json`),
  or the test dies with FileNotFoundException in `StaticLmLanguageData.sidecar`.

## German ß and Swiss spelling (2026-11-25)

- The assets spell Germany's way (`straße`, `groß`; `scripts/sharp_s.py`). Do NOT build a second
  German list for Switzerland: `pref_german_swiss_spelling` respells every German lexicon at LOAD
  (`SwissSpelling`: tap map + prefix index, secondary index, CTC base pairs, geometric word array;
  next-word through lookup aliases). Spec: `docs/specs/dictionary-and-language-system.md`
  § Swiss German spelling.
- A new loader of a German word list must apply the fold too, BEFORE it merges the user's words,
  and a memoised one must key on `SwissSpelling.lexiconVariant` (`SwissSpellingWiringDriftTest`).
- After a German rebuild, `SwissSpellingFoldTest` re-reads `de_enhanced.bin` and `de.cklm` with the
  fold on: the a–z surfaces must not change, no display form may keep a ß.

## Arabic-script lookup fold and the Persian half-space (2026-10-23)

- `ArabicScriptFold` folds LOOKUP KEYS only (dictionary keys at load, the typed word at
  lookup; the user's text is never rewritten): `fa` ي ك ى → ی ک ی and ۀ ة ە → ه; `ckb` only
  ي ك → ی ک (ە is a Sorani letter); every other language nothing. Never آ or a hamza carrier.
  A pack builder for `fa` must apply the same table (`ArabicScriptFold.PERSIAN`).
- Dictionary words may contain U+200C between Arabic letters (`می‌شود`): they are single words.
  Autocorrect never adds, removes or moves a half-space; the other spelling is offered in the
  bar instead (`HalfSpaceVariants`). Details: `docs/specs/dictionary-and-language-system.md`.


## Indic spelling marks, Bengali ZWJ and the danda (2026-11-04 / 2026-11-06)

- An Indic vowel sign or virama on a letter of its script is a WORD CHARACTER (`WordChars`:
  Bengali, Devanagari, Gujarati, Kannada, Tamil, Sinhala — every script with a shipped layout).
  Dictionary keys for these scripts keep their marks (`build_dictionary.py --keep-script-marks`).
  A ZWJ inside a Bengali, Sinhala, Kannada or Devanagari word (`র‍্যাব`, `ශ්‍රී`, `दर्‍या`) is a word character too.
- `WordChars.isSentenceEnd` (`. ? ! । ॥`) is the one sentence-end set for next-word context and
  learning; `WordChars.isSpelledWithLetters` is the fuzzy-search / dropped-double "all letters"
  gate (identical to `all { isLetter() }` outside Indic marks and Bengali ZWJ).
  Details: `docs/specs/dictionary-and-language-system.md` § Indic spelling marks.

<!-- moved verbatim from CLAUDE.md on 2026-11-14 -->
## Tap predictor vs swipe lexicon frequency scales

The tap predictor (autocorrect, suggestion bar) loads `en_enhanced.bin` (rank 0..255, full
spread); the CTC swipe lexicon uses `en_enhanced.json` (compressed 134..255). They are NOT
`byte = 255 − rank`: 98,139/98,140 words differ (help 180 vs 218). Autocorrect harnesses that
read the JSON measured the wrong dictionary; DD-M's M=32 failed on the Pixel (2026-10-12).

## Secondary language: accents and learned pairs (r35, 2026-11-30)

- **Accent-free secondary words autocorrect like the primary's.** The primary's sweep reads an accent
  variant as its cheapest edit (`FuzzyPrefixMatcher.ACCENT_VARIANT_COST`, KeyAdjacency puts é on e),
  so es primary corrects `tambien` → `también`; the secondary lexicon reached only step 1's
  exact-spelling bypass, so en+es `tambien` became `ambien` and en+fr `tres` became `trees`.
  `WordPredictor.autoCorrect` step 1.1 (`secondaryAccentTwin`): when the typed word is not a primary
  word and the secondary index files a different spelling under its accent-free key, that spelling
  (the group's most common, not disabled) is the correction. Same length gate as the sweep.
  **Bounded since audit A.2 (2026-11-30):** the twin yields to the primary-only correction (the
  sweep run with `secondaryBypassMargin = Int.MIN_VALUE`) when that is ONE edit from the typed
  word (substitution, insertion, deletion, adjacent swap: `WordPredictor.isOneEditApart`) and MORE
  common (`SECONDARY_ACCENT_TWIN_MARGIN_STEPS` = 0, `secondaryWordYields`; at 64 en+fr `spe` still
  became `spé`, rank 173, over `sep`, en rank 143), or further away and more common by more than
  `SECONDARY_ACCENT_TWIN_FAR_MARGIN_STEPS` = 64 (en+fr `fenetre`'s sweep pick `centre`, en 105,
  two edits, must not beat `fenêtre`, fr 120). The r35 twins lead widely:
  `très` fr 59 vs `trees` en 115, `también` es 60 vs `ambien` en 189. Unbounded (first version, `90fe2306d`), any accent-free spelling of a
  rare secondary word was rewritten: en+fr `thes` → `thés`, `spe` → `spé`, `ote` → `ôte`, en+de
  `hor` → `hör`, `ubt` → `übt`, en+it `ando` → `andò` (7,845 such keys for en+fr, 280 one edit from
  an English word of rank ≤ 110). Kept: `tambien` → `también`, `tres` → `très`, `fenetre` →
  `fenêtre`. Step 1.1 has its own constant: `SecondaryBypassEval` measures step 1 only (its inputs
  are exact secondary words, which step 1 returns before 1.1), so its numbers do not move.
  Pinned over the shipped en/es/fr/de/it `.bin` by `autocorrect/SecondaryAccentAutocorrectTest` (mock).
  Still open (2.1): the reverse gap D13 — a third of common French accent words are not corrected
  for en+fr because the English list holds the bare form (`meme`, `deja`, `apres`), and step 1
  returns first.
- **Learned n-grams are filed by the dictionary that holds their words**
  (`ContextModel.languageFor`, set as `ContextModel.ngramLanguage` = `WordPredictor.ngramLanguageOf`):
  a pair with a secondary-only word and no primary-only word goes to the secondary store (`c'est →
  merci` was `en`), the mirror case to the primary (also fixes pairs typed during Auto-Detect's lag),
  anything else (all words in both or neither, a MIXED pair such as `the → château`) to the active
  next-word language as before. **Membership is rank-aware since audit A.3 (2026-11-30)**
  (`ContextModel.rankedMembership`, `WordPredictor.PAIR_LANGUAGE_MARGIN_STEPS` = 64): a word both
  lists hold belongs only to the one ranking it 64+ byte steps more common, else to neither; an
  apostrophe form is looked up through its apostrophe-free key (`c'est` → `cest`, en 199 vs fr 135),
  `’` read as `'`. So `c'est → très` is French and `merci → beaucoup` too (both were undecided:
  the English list holds `très`, `merci`, `beaucoup`), and `the → fenêtre` is mixed, i.e. the active
  language (`the`: fr rank 88). Pinned by `PairLanguageMembershipTest` (mock). Reads use the same rule over the context words (next-word
  candidates, context boosts, evidence), so French pairs are offered after a French word while
  English is active; rollbacks undo the store the record chose. Tests:
  `ContextModelLanguageTest` (pure), `WordPredictorSecondaryLexiconTest.learnedNgramsAreFiled…`.

## Correction origins: no correction into an inactive language (2026-12-02)

r48: with only fr/es/it/pt active, `TEH` + space committed `THE` (the lists hold `the`, rank 64-89).
R2 (dropping the English words) stays rejected; the lists, ranks, swipe lexicons and completions
are unchanged. What changed is only what space may CORRECT TO.

- **Data.** `src/main/assets/dictionaries/word_origins_<lang>.tsv` (`word<TAB>origin`, `#` comments;
  a word not listed is native; no file = all native, e.g. every imported pack). Built by
  `python3 scripts/build_correction_origins.py` (`--check` verifies; `--dump-review x.json` writes the
  review sets). Rule v2 (2026-12-02, audit D1): a candidate is any list word that is an English
  word of English's top 5,000 positions (≥ 2 letters, ≥ 20 lowercase uses in English Tatoeba, ≥ 40 %
  of mid-sentence uses lowercase, so names like `paul`/`europe` are no candidates) OR ranks ≥ 64
  byte steps better in English (`england`, `march`); its rank in the list does not matter. Native
  evidence is CLEAN text only: lowercase use in the language's Tatoeba sentences (≥ 3 and ≥ 0.5 %
  of the English rate), UD treebanks (≥ 3, ≥ 2 %), Leipzig news for sv/pt/de (≥ 5, ≥ 5 %), German
  nouns (hunspell Capitalised + Tatoeba Capitalised mid-sentence not before another Capitalised
  word: `New York` is no evidence for `new`), elisions whose written form occurs (`ten` → `t'en`),
  and `scripts/dictionaries/<lang>/<lang>_origin_native.txt` (reader-written, Gemini-reviewed
  allowlist with glosses). hunspell and kaikki are shown in the TSV's `dictionaries` column and
  decide nothing: both accept English headwords (sv `the and is like`, fr `love man people`).
  Hyphenated compounds count whole (`part-time` is no evidence for `time`). Corpus counts are cached
  in `~/.cache/cleverkeys-corpora/origin-evidence/` (3 min to rebuild). Overrides:
  `FOREIGN_DESPITE_EVIDENCE` (it/sv `the`, plus the review's list-C words: corpus hits that are
  English phrases or elisions, it `all` from `all'`). Review of every disagreement:
  `scripts/data/correction-origins-review-2026-12-02.tsv`; adjudication rule: a native reading that
  is rare, regional or fixed-phrase only (fr `if` yew, `are` unit; sv `and` duck) stays tagged when the
  spelling is a frequent English word. Counts: de 856, es 505, fr 655, it 771, pt 1,098, sv 903 tagged
  (v1: 122-194). Review table: `docs/eval/2026-12-02-correction-origins.tsv`.
- **Choke point.** `autocorrect/CorrectionTargets.kt`: `WordPredictor.autoCorrect` builds one
  `CorrectionTargets` per call (`correctionTargets()`) and reads EVERY target through it: the sweep
  (`gatedCandidates` walks `sweepEntries()` and asks `admits` after its length and prefix gates,
  so the lookup runs only for the words that survive them), the `ss`→`ß` reading, the elongation collapse, the
  dropped double, the channel winner and rule C7's committed completion. A word is admitted when it
  is the user's own word, native, or of an active origin (primary or secondary,
  `correctionLanguages()`). Keep-decisions (step 1's typed-word check, the inflection stem, the
  possessive base, rule ρ, guard G's stem) read the whole list (`isListWord`, `listFrequency`), so
  typing `the` in French keeps `the`. `CorrectionSource` (Lexicon / Alias / UserData) is on each
  candidate; `correctionSourceOf` answers it for a committed word.
- **Cost.** No per-keystroke work beyond HashSet lookups: the blocked set is a `CorrectionGate` built
  once per dictionary load / secondary load or unload (`WordPredictor.refreshCorrectionGate`), the
  view is reused while the serving map, gate and user-word set are the same instances, and
  `correctionLanguages()` returns the gate's precomputed set (also the memo key). The table is read
  on the async dictionary-load thread; until it is published the gate is `CorrectionGate.OPEN`
  (every word native). Memory: ~100-160 KB per loaded language (≤ 1,098 tags: origin map + blocked set, strings shared).
  Measurements: `docs/RELEASE_RECORD.md` "Additions 2026-12-02 (2)".
- **Known gap.** English words below position 5,000 that the foreign list ranks close to English stay
  native (90-300 more tags per language per 2,000 positions); web words rare in Tatoeba English (< 20
  lowercase uses) are no candidates.
- **English-only rules.** The I-word capital (`autocorrect/IWordCapital.kt`) needs English active
  (Italian `i` is an article). The space memo's key includes the active languages.
- **Tests.** `CorrectionLanguageDriftTest` (mock): (a) every tag names another bundled language
  whose list ranks the word better; (b) every bundled language alone and beside English, typos of
  the top 40 words of each inactive list, every committed correction from an active language or
  the user; (c) a source scan: no raw dictionary read for a target inside `autoCorrect` and its
  helpers; (d) one foreign language alone, typos of every tag and of the audit's words never commit
  English; (e) typos of allowlisted natives and each list's top 500 reach them at least as often as
  with no table (`TOP_ENGLISH` pins the tagged top-500 words; a new one needs a reader). `InactiveLanguageCorrectionTest` (mock): the device round's words; `CorrectionTargetsTest` (pure).
- **Add or change a tag:** after a list rebuild, rerun the script and commit the assets and the
  review TSV; to keep a word native add it with its gloss to `<lang>_origin_native.txt`;
  to tag despite evidence, `FOREIGN_DESPITE_EVIDENCE`. Tags gate correction targets only, so the
  swipe replay cannot move (no swipe code reads them).

## Cross-language overlap of the bundled lists (measured 2026-11-30, r37; no data changed)

The Latin lists hold each other's function words: fr ranks `the` 88, `of` 95, `and` 102, `you` 114
(0 = most common … 255); es ranks them 89–119; en ranks `cest` 199, `jai` 165, `très` 204, `bien`
175, `que` 147, `para` 146, `mañana` 209 (`cest` left the English list on 2026-12-01, § Foreign leaks). Of en's 100 most frequent words 75 are in the fr list and
77 in the es list (2 of them in the other list's common band, rank ≤ 64); of fr's top 100, 64 are
in en. Shared words with a rank gap ≥ 64 steps: en/fr 249 clearly English (`the to and of in is
that for you it with this`) and 837 clearly French (`de la le et les est en des un que pas il`);
en/es 212 / 518; en/de 192 / 504; fr/es 110 / 111. Computed by reading the shipped CKDT bins
(format: § Inspect a Binary Dictionary), lowercased, best rank per surface.

Where they come from: `build_wordlist.py` keeps band 1 (rank < `--band`) unless a NEGATIVE fires,
and the foreign-dominance negative only looks at `at_risk` words: length ≥ 3, the TARGET language's
wordfreq zipf < 3.5 and no positive oracle. Web/subtitle text code-switches, so `the`, `and`, `you`
have zipf ≥ 3.5 in French and are never tested; two-letter words (`of`, `to`, `is`) are exempt by
length. Elision keys enter en through English web text (`cest`, `jai`).

Where it bit (option (a) below APPLIED 2026-11-30, audit A.3, see § Secondary language): `ContextModel.languageFor` (e86bf25cb) treated ANY presence as membership, so `the`
counts as French and `the → fenêtre` is filed `fr`, `también → the` `es`. Options, none applied
(maintainer's call): (a) rank-aware membership at filing time: a word belongs to the language that
ranks it ≥ N steps better (N = 64 sorts the lists above as a reader would), no data change;
(b) extend the build's foreign filter to high-zipf foreign function words (compare zipf in the
foreign language against the target's, without the `zc < 3.5` gate, length ≥ 2) and regenerate fr/es/
de/it/pt with an eval (the tap/swipe gates and next-word); (c) both. (a) is local and reversible;
(b) also helps the slates (a French user never needs `the` offered as French) but is a full
dictionary regeneration with eval cost.

## From CLAUDE.md (moved 2026-12-02)

## Swipe-engine changes surface dictionary data (2026-11-20)

The CTC collision alternates (`ebef6234`, verified by pure tests and a FUTO replay) offer every form of a
surface, so the dictionaries' unaccented web spellings (`francais`) reached the slate; only the full
instrumented run (`CtcMultiLanguageInstrumentedTest`, real assets) caught it, two days later. After an
engine change that widens what a swipe offers, run that class and audit the data it newly exposes
(`scripts/accent_twin_audit.py`, `.claude/skills/dictionary-pipeline.md`).

## Dictionary import allocations (2026-10-03)
- Streaming ZIP extraction does not bound later trie/word-array allocations. GH #184 shares 100,000 canonical entries / 16 MiB CKDT limits through `CkdtDictionaryReader`; validate actual header counts at import and load, never manifest metadata. Archive caps/refusal/rollback are in `docs/specs/dictionary-and-language-system.md`.
