# Contraction System Skill

Read this BEFORE touching anything named `contraction*`, `apostrophe`, `elision`, `collision`,
`ContractionManager`, `ContractionOverlay`, or the display of `don't` / `c'est` / `qu'est-ce`.

The system has been broken and repaired several times in the same way, so the invariants below
are not style preferences: each one is a shipped regression that reached users. The chronologies
behind them are in `docs/history/skills-archive-2026-12-03.md` § contraction-system. Section
numbers are cited from code comments and docs; do not renumber.

---

## 1. The core idea

Apostrophe is not a swipe key and rarely a comfortable tap key, so **every dictionary stores
contractions apostrophe-free** (`dont`, `cest`, `questce`). A contraction file is a **display
overlay**: key = the apostrophe-free surface an engine can produce, value = what the user sees.

The overlay is NOT a dictionary. Nothing in it affects decoding, only presentation, except the
CTC trie injection in §6, which is a separate mechanism that exists to make the keys *reachable*.

---

## 2. The three buckets, and why the split IS the data model

| File | Mode | Meaning | Behaviour |
|---|---|---|---|
| `contractions_<lang>.json` | **REPLACE** | key has no reading of its own (`cest`, `jai`, `gehts`) | display form **takes the slot** |
| `contraction_pairs_<lang>.json` | **PAIRED / APPEND** | key **IS** a word of the language (`lune`, `danse`, `lago`) | word **kept**, elision offered alongside |
| `contraction_collisions_<lang>.json` | **demotion data** | key → other languages whose lexicon holds it | REPLACE → PAIRED when such a language is active |

**Why this is not a runtime rank test.** Before 2026-08-17 the bucket was inferred at runtime from
frequency rank (`ContractionOverlay.REAL_WORD_ORDINAL_MAX` = 1200). Rank works for English *by
luck* (its aliases `dont`/`im`/`cant` genuinely are not words) and destroyed common French and
Italian words that rank past the threshold: `lune` (2,054th) → `l'une`, `danse` → `d'anse`,
`lion` → `l'ion`, `signora` → `s'ignora`, `duomo` → `d'uomo`. The discriminator is **corpus
attestation of the bare form, never rank**, resolved at generation time and shipped as *which
file an entry lives in*.

The rank guard still exists as defence in depth for **imported language packs**, which ship only
an uncurated `contractions.json`.

### Shipped inventory (key counts read from the assets at HEAD, 2026-12-03)

```
contractions_fr.json     25,578   contraction_pairs_fr.json   471   collisions_fr   283
contractions_it.json     22,238   contraction_pairs_it.json   154   collisions_it   102
contractions_de.json         21   (no pairs file)                   collisions_de     7
contractions_en.json        119   contraction_pairings.json 1,753   collisions_en     7
contractions_nl.json        118   (import-only pack language)
es / pt / sv / id / ms / sw / tl = 0 entries, EMPTY ON PURPOSE, see §7
```

**French verb inversions (2026-09-01, commit `bd8984fe`)**: the fr pairs file carries 272
subject-pronoun inversions (`est-elle`, `a-t-on`, `va-t-il` …) on top of the elisions.
They are PAIRED-ONLY BY DESIGN: an inversion key can be a native word (`estelle` @16343,
ASK-attested `aton`), so REPLACE is forbidden for the whole family. Generated from the
person-keyed `FRENCH_INVERSION_VERBS` table in `extract_apostrophe_words.py` (closed pronoun
set, Grevisse `-t-` epenthesis for vowel-final 3sg, lexicon attestation per form) and passed
to `classify_mappings` as forced-append so a regeneration can never reclassify them.
`BundledContractionDataTest` pins the exact samples, the closed-family shape over every
hyphenated PAIRED value (`rendez-vous` noun exempted: it is REPLACE + sidecar), and the
agreement negatives (`fauton`, `pleutelle`, `peuxje`). 271/272 keys are non-words reachable
only via trie injection; `estelle` rides its own lexicon frequency.

---

## 3. English is the special case — model it, never read it raw

English does not use `contractions_en.json` as its source of truth. `loadEnglishBase()`:

1. loads `contractions.bin` (fast binary path) or `contractions_non_paired.json` (115 keys),
2. loads `contraction_pairings.json` (1,753 paired bases),
3. **reclassifies**: removes every pairing base from the non-paired map.

Without step 3, typing `well` produced `we'll` and the word "well" was destroyed in its own slot.

**The effective English REPLACE set is `(base ∪ contractions_en) − pairings` = 101 keys.**
Anything that models English (the sidecar generator, the runtime scanner, a data test) must
subtract the pairings. Two of the three once disagreed, and that disagreement is exactly how a
live bug was found (§5).

`contractions_en.json` and `contractions_non_paired.json` are NOT mirrors and must not be
"synced": `en.json` alone holds `lets` and `dart`/`sharia`/`shias`/`shiism`/`secy` (tap-alias
rows, §6c rules 7–8); `non_paired` alone holds `etoo` and `high-falutin`.

---

## 4. Two load paths. Only ONE merges languages.

| Entry point | Scope | Used by |
|---|---|---|
| `loadTypingMappings(primary, secondary)` | **merges** primary → secondary → English base | tap typing (bar, space commit, prompt) |
| `loadSwipeDisplayMappings(lang)` | **exactly one** language, per adapter instance | swipe (CTC + geometric) |
| `WordPredictor.loadPrimaryContractionKeys` / `loadContractionKeysIntoMaps` | the primary's `contractions_<lang>.json` only | the tap autocorrect's alias map (step 0, the sweep's re-route, the alias bonus) |

**One contraction authority on the tap path (audit A.1, 2026-11-30).** The third loader still reads
the primary file raw (it also feeds the prefix index and the dictionary frequencies of the keys),
but every rewrite it drives asks `WordPredictor.replaceAliasFor(key)`, which drops a key the
typing mappings DEMOTED for the active pair (`ContractionManager.isDemoted`, the keys
`ContractionCollisionDemotion.demote` moved, published per load; interface `ContractionDemotions`,
wired `KeyboardComponentGraph` → `PredictionCoordinator.setContractionDemotions` → each predictor).
Without it the sidecars guard the bar only: fr + en typed `my`/`love`/`day`/`men` committed
`m'y`/`l'ove`/`d'ay`/`m'en` (180 fr REPLACE keys are English list words), en + de `im` → `I'm`,
en + fr `dont` → `don't`.

A key is demoted whenever the OTHER list holds it, junk or not (the criterion is membership), so
the lists themselves are kept clean (`ForeignLeakDriftTest`, `docs/eval/2026-12-01-foreign-leaks.md`,
`dictionary-pipeline.md` § Foreign leaks): `im` is in the German list only and `cest` is not in
the English one, so en + fr `im` → `I'm` and fr + en `cest` → `c'est`. fr + en `jai` is still
demoted (the English list keeps `jai`, a name), so it is kept as typed with `j'ai` on the bar; fr
alone rewrites it. A pack's `contractions.json` has no sidecar, so its keys are only demoted by
the selection-time scan (§8). Pinned by `CrossLanguageContractionAliasTest`.

**Cross-language collisions can only exist on the typing path.** The swipe adapters each own a
`ContractionManager` holding one language, and the decode lexicon is per-language, so there is no
merge to guard. Do not add collision demotion to the swipe loader. Two managers, two lifetimes:
a change to the service's typing-path manager does not affect the adapters' and vice versa.

Precedence within `loadTypingMappings` is **first-wins**, and `loadContractionsFromStream` skips a
key that is already in `nonPairedContractions` **or** in `pairedContractions`. Both halves matter
(§5).

An installed **language pack's** contraction file wins **outright** over the bundled file for that
language (`loadLanguageContractions`); the bundled one is skipped entirely, not merged.

---

## 5. The guards, in the order a word meets them

1. **Generation time**: `scripts/extract_apostrophe_words.py` classifies REPLACE vs PAIRED from
   hunspell + ASK wordlist + wordfreq agreement. Curated entries live in `CURATED_CONTRACTIONS`.
2. **Load time, cross-language**: `ContractionCollisionDemotion.demote()` moves a REPLACE key
   that is a real word of another **active** language into the PAIRED bucket.
3. **Selection time, imported packs**: `ContractionCollisionScanner.scan()` (§8).
4. **Per lookup, user words**: `SuggestionHandler.replaceModeContractionFor()` refuses to REPLACE
   a word in the personal dictionary. Case-TOTAL: it asks
   `DictionaryManager.isUserWordIgnoringCase`, a `Locale.ROOT` fold derived from the word set and
   invalidated on every mutation of it. The fold is READ-SIDE only: `userWords` still stores,
   dedups and removes case-sensitively, so `Foo` and `foo` remain two user-owned entries.
5. **Load time, imported packs (2026-12, fork)** — a pack ships only `contractions.json`, which is
   never classified against its own dictionary, so a real word can be filed as REPLACE. Both
   predictor loaders (`loadContractionKeysIntoMaps`, `loadPrimaryContractionKeys`) keep a
   non-English pack key that is a word of the ACTIVE dictionary (`realWordContractionKeys`), and
   `ContractionManager.packLanguageOf` plus `WordPredictor.isCommonRealWord` let the bar
   (`packMappedRealWordVariantFor`) and `ContractionOverlay`'s `realWord` predicate append the
   elision as a variant instead of replacing the word (it `luna` → `l'una`). English is exempt:
   its list legitimately holds `dont`/`cest` spellings. Pinned by
   `ContractionUserWordGuardTest`, `AutoCorrectEndToEndTest.packMappedRealWord_isNotRewrittenOnCommit`
   and `ContractionOverlayTest`.

### The measured casualties each guard prevents

| User's languages | Typed | Was produced | Source of the mapping |
|---|---|---|---|
| fr + en | French `dont` (relative pronoun) | `don't` | English REPLACE key |
| de + en | German `im` (in dem) | `I'm` | English REPLACE key |
| de + en | English `hats` | `hat's` | German curated clitic table |
| en only | English `well`, `shell`, `hell`, `were`, `girls`, `states` (+8) | `we'll`, `she'll`, … | the re-add bug below |

`collisions_en` lists `im` → `de` alone (only the German list holds `im`, §4).

### The re-add bug — the trap most likely to recur

`loadEnglishBase` reclassifies the pairing bases OUT of the non-paired map. `loadTypingMappings`
then calls `loadLanguageContractions("en")`, and `contractions_en.json` **repeats** some of them.
When `loadContractionsFromStream` tested only "already non-paired?", it found them absent (they
had just been removed) and put them straight back as REPLACE, silently undoing §3 step 3 on the
typing path.

**The paired map is authoritative.** A later REPLACE-mode file may never override a key that is
already a paired base, whichever language supplied it.

---

## 6. CTC trie injection — separate mechanism, easily confused with the overlay

`CtcContractionKeys.inject()` adds alias keys to the CTC lexicon trie so the beam can *decode*
them at all. Without it the overlay has nothing to rewrite: `dabaissement` is not a French
dictionary word, so the beam would never return it.

The scoring formula is `ctc/len^0.9 + β·len + λ·ln(freq)`: emission evidence is **divided** by
`len^0.9`, the frequency bonus is **not**. That asymmetry means injecting at the bottom of the
scale (1.0) left ~49% of the French alias table unreachable: the gap to fr's rarest real word
demanded ~75 nats of emission evidence against the 7–10 the model produces.

`CtcContractionKeys.derivedFloor(freqs)` = `max(1.0, minRealFrequency − 1.0)`, per lexicon. The
invariant (every real word strictly outranks every pseudo-word on frequency) holds **by
construction**, but the margin becomes ~0.03–2.5 nats instead of ~8.5, which emission evidence can
actually decide. German stays mostly inert: de's rarest real word is freq 12, so its floor is 11.
Scale-specific, not a bug.

Per-key raises above the floor: § Contraction frequency tables.

---

## 6b. The TAP path has its own injection floor — and the data being present proves nothing

`ContractionManager` decides *what a key maps to*. `ContractionInjectionPolicy` decides *whether
the tap path offers it at all*, and the two disagree on purpose:

- **`length >= 3`** for PAIRED bases (`MIN_BASE_LENGTH`). Most of `contraction_pairings.json` is
  possessives (1,178 of 1,744 bases when measured, 2026-08-28), and a possessive's
  apostrophe-free key is often one or two letters (`t → t's`, `as → a's`, `cd → cd's`). Injected
  at `top score + 500` those outrank `the`.
- The floor also blocks the two-letter PRONOUN bases (`it`, `we`, `he`, `do`), on purpose: those
  literals are far more likely than their contractions, and three or four injected variants
  would bury them. Unblocking them is a ranking decision that needs a measurement.
- **One exception**: a first-person contraction at two characters. The I-contractions are a closed
  set (`i'm`, `i'll`, `i've`, `i'd`); three have three-letter bases, `id` is the only two-letter
  one. The predicate excludes `i's` specifically, or typing `is` would surface the plural of the
  letter I.

**The trap this closes**: `id → i'd` was in the shipped data while the floor hid it from the
bar. A grep of the data files "proves" a mapping exists while the user never sees it, because
reachability is decided two layers away: in the CTC trie (§6) for swipe, and here for tap. When
a mapping is reported missing, check the injection layer BEFORE touching data; a data change
that was never needed costs a regeneration plus a collision-sidecar rebuild (§10) for nothing.

**Second trap, same area**: `loadPairedContractions` (English) and `loadLanguagePairedContractions`
(per-language) merge into the SAME map. English loads `contraction_pairings.json` on top of the
pairs `loadBinaryContractions` already derived from `contractions.bin`, and the two overlap on
hundreds of bases, so without a membership check `getPairedContractions("ill")` returned
`["i'll", "i'll"]` and the bar showed `I'll` twice. Both loaders are earlier-wins with a
membership check. The swipe path never showed it: `ContractionOverlay.apply` dedups on emit.

## 6c. Swipe placement of PAIRED variants (2026-09-26) — where a variant lands on the slate

`ContractionOverlay` decides WHERE a paired variant goes; getting it wrong hides a correct
mapping exactly like §6b, because slots 5+ are off-screen and auto-insert commits rank 0. Both
earlier placements failed: splicing **every** variant after its base pushed `world` from #2 to
#4 behind `would`'s two variants; moving **all** variants to the tail made swiping `she'd`
auto-insert `shed` for the whole paired pronoun set (`shed/id/ill/wed/shell/well/hell`).

The rule now:

1. **Projection variant** = its apostrophe-free form IS the decoded surface (`shed`→`she'd`).
   At most **one** per base is **spliced** beside it: the NON-possessive projection with the
   highest known pairing frequency, at whatever rank the base sits.
2. **Possessive projection** (`teams`→`team's`) is spliced beside its base **only when the base
   is the decoder's confident pick**: input **rank 0** AND runner-up score **< top / 2**
   (`ContractionOverlay.isConfidentTop`, `POSSESSIVE_SPLICE_RUNNER_UP_DIVISOR = 2`). Why the
   margin, not rank 0 alone: both engines score a within-slate softmax × 1000, so the ratio IS
   confidence; with the runner-up within 2x (`teams` 900 / `trams` 600) the trace is unsettled
   and the possessive would push a live competitor down. Half is the pipeline's existing
   "contestable rank 0" line (`SwipeContextRescorer.R_MIN = 0.5`; `CtcFuzzyRescue` caps rescued
   words strictly below it), kept as a separate constant so a rescorer retune cannot move
   placement. Measured CTC runner-up/top median 0.254 (CK-150-025), so splicing is the common
   case. The possessive's frequency may be **unknown** (the bin-derived ones,
   `alzheimers`→`alzheimer's`); it only picks among the base's own possessives (known beats
   unknown, then higher, then list order). The swipe shape of `team's` IS `teams`, so confidence
   says nothing about the reading: **never ahead** (rule 4). Engine-agnostic (no base frequency
   involved), so CTC and geometric behave identically.
3. Everything else stays at the **tail**: non-projection variants (`would`→`wouldn't`,
   `she`→`she'd`, a different trace), a non-possessive variant with **no known frequency**,
   and the possessive of a **lower-ranked or contested** base. That is why would/world cannot
   regress, and why **fr/it are unchanged**: their pairs files carry no frequency and no
   possessive-shaped value, so no elision (`l'une`) can climb over a real word (`lune`, §2).
   **D1 interplay**: `SuggestionHandler`'s possessive augment (`possessiveAdditions`: top-3
   window, English-gated by `shouldAugmentPossessives`) runs on the overlaid slate and only
   APPENDS forms absent from it (case-insensitive): `[teams, team's, team]` gains `teams'`
   but never a second `team's`, and the spliced copy cannot be moved back to the tail.
4. Spliced variant goes **ahead** of its base only when its pairing frequency beats the base's
   lexicon frequency by at least `ContractionOverlay.PROMOTION_MARGIN` = **6 bytes** (≈0.3 zipf,
   ≈2x): `i'd` 211 vs `id` 196, `i'll` 212 vs `ill` 198, `we'd` 193 vs `wed` 178, `he's`/`she's`
   over `hes`/`shes`, `c'mon` over `cmon`. Base stays first for `well` (223 vs 202), `hell`,
   `were`, `shell` (192 vs 188), `whore` (182 vs 163), `shed` (189 vs 188, near tie) and
   **`its` (225 vs `it's` 229)**: a real lead of 1.55x, but inside the margin. It is the classic
   grammatical confusable only syntax resolves, so the traced literal keeps the auto-insert and
   `it's` sits at slot 1. Smallest real promotion gap is 13 (`c'mon`), so the margin decides
   exactly one pair today; `ContractionOverlayTest` pins its boundary.
   - **Possessives never go ahead** (`isPossessive`; pronoun `'s` clitics `she's`/`he's` are
     not possessives). Measured: 24 of the 69 raw-frequency promotions disagree with wordfreq,
     e.g. `teams`→`team's`, `ones`→`one's`, `sons`→`son's`.
   - **Both English engines compare, on one scale.**
     `ContractionManager.getPairedVariantFrequency` is on the `en_enhanced.json` 0..255 byte
     scale (pairings 128..255, lexicon 134..255), so a base frequency is only comparable when read
     FROM `en_enhanced.json` and merged with user words by `CtcLexiconMerge.merge` (custom-word
     calibration). `PairingBaseFrequencies` is the one derivation: CTC calls `select(merged,
     bases)` on its own lexicon; the geometric adapter, which decodes against the CKDT, reads the
     SAME asset (`CtcLanguageSupport.assetFor("en")`) and calls `fromEnLexiconJson(json,
     userWords, disabled, bases)` once per dictionary-memo version (bundled `en` only, not an en
     language pack). The CKDT rank could NOT serve: it is a monotone but data-dependent step
     function of the JSON byte, and inverting it means shipping a second copy of the JSON's data.
     CKDT sources (fr/it/…) and packs pass none: splice, never promote. Any read failure
     degrades to that too.
5. Scores stay non-increasing: a spliced pair shares the base's score; tail variants are clamped
   to the last emitted score.
6. **Letter plurals are never offered (2026-10-07).** A possessive projection of a base shorter
   than `ContractionOverlay.SHORT_BASE_LENGTH_FLOOR` (= the tap path's
   `ContractionInjectionPolicy.MIN_BASE_LENGTH`, 3) is dropped: not spliced, not tailed. The
   two-letter pairing bases plus bin-derived `zs` (`is`→`i's`, `as`→`a's`, `vs`→`v's`, `ms`→`m's` …)
   are letter plurals. The data stays (the tap path already ignored it); the rule covers any
   future short entry. The D1 augment has the matching guard:
   `ContractionManager.canTakePossessive` excludes the English closed classes, so no
   `the's`/`as'`/`this'`/`his'` is appended.
7. **`lets` is PAIRED (2026-10-07).** The bare verb is a real word (51 written vs 927 `let's` in
   the LM held-out text), so it moved out of REPLACE: `EXTRA_EN_PAIRINGS` + `--en-pairing-frequencies`
   (`let's` 207 vs lexicon `lets` 195 → let's rank 0, `lets` slot 1), removed from
   `contractions_non_paired.json`, bin rebuilt. `contractions_en.json` KEEPS `lets` on purpose:
   it is the tap path's autocorrect alias (typed `lets` + space → `let's`; `lets` is not in
   `WordPredictor.REAL_WORD_CONTRACTION_BASES`). Evidence: eval doc 2026-10-07 §6.2.
8. **Real-word REPLACE keys are PAIRED (2026-11-25; `dart` + space had committed `d'art`).** Rule
   over the English keys whose bare form is a real word: REPLACE stays only where the apostrophe
   form is ONE wordfreq token and leads the bare form by ≥ 1 zipf (`cant` +1.45, `whats` +1.32,
   `wont` +1.25, `hows` +1.19 stay). `dart` (wordfreq splits `d'art` into `d` + `art`, so its
   5.06 is a phrase estimate), `sharia` (3.49 vs 2.22), `shias`, `shiism` (a tie) and `secy`
   moved: `EXTRA_EN_PAIRINGS` + `--en-pairing-frequencies`, removed from
   `contractions_non_paired.json`, bin rebuilt, and (unlike `lets`) added to
   `WordPredictor.REAL_WORD_CONTRACTION_BASES`, because `contractions_en.json` (generated, keeps
   the rows) otherwise feeds the tap autocorrect alias that committed `d'art`. A multi-token
   variant takes its BASE's zipf (`frequency_zipf`): a tie, so `d'art` is spliced at slot 1 and
   never promoted. Each base outranks its variant: swipe shows `[dart, d'art, …]`.

**The frequency is BASE-scoped in storage** (`base → variant → freq`), which is the runtime
contract, but every non-possessive variant carries **one value file-wide**, because a variant's
corpus frequency does not depend on which trace reached it. Only the copy under a *projection*
base is read; the `she → she'd` copy is a completion of a different trace.

**Where the numbers come from.** `contraction_pairings.json` was imported from
Unexpected-Keyboard (`f7f77d85`) with frequencies that were not on today's lexicon scale. Now
`extract_apostrophe_words.py --en-pairing-frequencies` (commands in §10) fits an **isotonic
zipf→byte map on `en_enhanced.json` itself** (the lexicon IS a monotone function of wordfreq 3.1
zipf, residual 0, ~19 bytes per zipf unit over 4–6.5) and writes each non-possessive variant's
own zipf (apostrophe form, `en`) through it. **Possessives keep the upstream values** (never
promoted, so the value only orders several projections of one base; 10 of their 42 above-margin
leads disagree with wordfreq, `ones/one's`, `kings/king's`, which is why the possessive rule
stays). `EXTRA_EN_PAIRINGS` adds pairs that otherwise live only in `contractions.bin` (no
frequency → tail, off-screen), e.g. `its → it's`. `contractions.bin` does not carry frequencies
and regenerates byte-identical; collision sidecars are unaffected.

**The bin-only gap.** `loadBinaryContractions` DERIVES a paired base for every paired display
form in the binary (`base = form minus apostrophes`), so a pair can exist at runtime with no
frequency whenever the pairing file lists the variant only under a *different* base. For
possessives that is fine (never promoted; rule 2 needs no frequency). Every non-possessive
derived pair must have a frequency, pinned by `BundledContractionDataTest`; the sweep added
`whys → why's` (166 vs 157: `why's` rank 0) and `natl → nat'l` (159 vs 158: `natl` keeps rank 0).
`etoo → eto'o` could not be a pair: `etoo` is not an `en_enhanced.json` word, only an injected
pseudo-word, so it has no base frequency and a pairing could only splice `eto'o` BEHIND the raw
`etoo`. It is a REPLACE mapping: hand-curated `"etoo": "eto'o"` in
`contractions_non_paired.json` (no script generates that file), bin rebuilt (§10). `eto → eto'o`
stays a non-projection completion.

### 6d. User preference for a joiner word (2026-09-29) — rule 0 of the overlay

Everything in §6c decides from SHIPPED data for everyone. A personal-dictionary word spelled
with an apostrophe or hyphen (`she'd`, `l'une`, `co-op`) is a per-user claim, and it is read as
a **display preference, not a frequency lift** (`swipe/UserJoinerPreference.kt`). The Persian
half-space (U+200C) is a joiner too, but only between two Arabic-script letters
(`WordChars.isJoiningZwnjAt`; `می‌شود` → surface `میشود`); a Latin or Sinhala ZWNJ is not.
`CtcScriptProjection` strips it under the same rule (the `WordChars` rule itself:
`ime-key-routing.md` § Word characters).

- No engine can spell a joiner, so the entry only ever decodes as its joiner-free SURFACE
  (`shed`, `lune`, `coop`). `ContractionOverlay.apply(userPreferredForm = …)` runs **before
  every other rule**: the user's form takes the surface's rank and score (rank 0 → it is the
  auto-insert), the surface stays right behind it when it is a real word, and is dropped when it
  exists only through the user word (`xray` for `x-ray`, `replacesSurface`). The surface's other
  mapped forms then follow the normal rules (deduped), or go to the tail when it was replaced.
- **Why not the frequency.** EN CTC files `she'd` under `shed` in the trie (max-per-surface,
  lifting `shed`) while placement compares `she'd`'s PAIRING frequency with `shed`'s LEXICON
  frequency, neither touched by the user word, so a lift alone left `shed` the auto-insert. The
  trie lift is KEPT: it makes the trace the user keeps swiping decode to that surface more
  readily.
- **No preference when the surface is itself a letters-only user word** (both `shed` and
  `she'd` claimed): the traced literal keeps its slot, preserving the older reverse contract
  (`ContractionPromotionUserWordTest`: a user `id` beats a promoted `i'd`). The swipe offer is
  suppressed for a joiner word in that state (`SwipeCorrectionPolicy.joinerSurface`). Two joiner
  words on one surface: higher user frequency, then merge order.
- **fr/it cannot regress for anyone without such a word**: the map is empty, rule 0 never
  fires. WITH a user `l'une`, `lune` is kept at #1, never destroyed. On the CKDT branch joiner
  user words are projected separately (`projectWithoutJoinerDisplay`): they raise the surface
  frequency (max) but own no display entry. (`CtcAzProjection.projectLexicon` gives the
  surface's accent-display slot to the highest-frequency form, which would be the user word at
  255, REPLACING every decoded `lune`.)
- **Surface key per engine** (it must equal what the overlay sees): CTC en = a–z strip
  (`stripToAlphabet`, same as `loadStrippingNonAlphabet`); CTC CKDT = the projection resolved
  through the accent-display map; geometric = `joinerFree` (lowercase, accents kept, since its
  words are canonical). "Is a real word" = the engine's own ordinals.
- **Geometric residue.** Its templates skip joiner forms and nothing adds the stripped surface,
  so a surface that exists ONLY through the user word (`xray`) is undecodable there; the
  preference serves real-word surfaces (`shed`, `lune`, `coop`) identically to CTC.
- **Hyphens** needed no dictionary data (the lexicons hold 0 hyphenated EN entries): the trie
  already files `co-op` under `coop`; rule 0 supplies the display. So hyphen words are offered too.
- Lifetime = the dictionary entry. Undo of "Added …" / Dictionary Manager removal changes
  `custom_words_<lang>`, the lexicon memo key, so the next build has no preference.
- **Signal breadth, accepted**: platform `UserDictionary.Words` rows are user words too
  (ARC-081), so a `we'll` row synced from another keyboard shows `we'll` ahead of `well` for
  that user. An explicit user-dictionary entry is treated as the user's act everywhere else.

## 7. Empty files are CORRECT, not unfinished

`es`, `pt`, `sv` ship zero contractions, and the tests assert the positive linguistic evidence:

- **Spanish**: `al` (a+el) and `del` (de+el) are the only contractions, both written **solid**;
  RAE never inserts an apostrophe.
- **Portuguese**: genuine apostrophe forms are a handful of frozen "de + vowel" expressions; the
  swipeable spellings are apostrophe-free (`Douro`, `Dalva`).
- **Swedish**: the genitive takes a bare `-s`, never `'s`.

Do not "fix" these by generating entries.

---

## 8. Selection-time scan (imported packs)

A pack **cannot** have a shipped sidecar: its contraction file and dictionary arrive long after
the build. Three placements were considered; only one works:

- **At import**: wrong moment. A pack collides with whatever is active *now*, and people import
  packs they do not immediately enable, so the answer goes stale at the next language change.
- **At every keystroke**: wrong cost, and impossible: `DictionaryManager` holds one predictor for
  the current language, so the other language's lexicon is not resident while typing.
- **At language selection**: correct. It is the event that decides which languages are active, it
  happens in Settings where reading a lexicon is affordable, and it is the one moment the user is
  present to be warned.

**All four selectors must rescan**: primary, secondary, and both quick-toggle alternates. A
toggle key swaps the active language at runtime with no trip through Settings, so a combination
only reached by toggling would otherwise never be scanned. `CoreImeHygieneDriftTest` pins this.

**The cache is scoped to the language set it was computed for.** If languages change by a route
that does not rescan (restored backup, imported settings), the cached table describes a different
combination and is **ignored**. Worst case is then the old missing protection, never a new wrong
demotion suppressing correct contractions.

The warning dialog fires **only** for imported-pack collisions. Bundled ones are already handled
by the sidecars, and a dialog that usually says nothing actionable is one people dismiss unread.

---

## 9. Landmine lists — two of them, and they are NOT interchangeable

`BundledContractionDataTest` keeps two, and merging them would be a mistake:

- **Unconditionally wrong** (`minuit`←`mi-nuit`, `parla`←`par-là`, `nonne`←`non-né`, `weekend`,
  `email`, `entretemps`, `haha`, `dodo`, `tata`, `amies`, `estelle`, `aton`): wrong for *every*
  user. These must never be REPLACE keys. A bulk hyphen extraction yields 16,687 keys of which
  **73** are native French words with no rank protection, which is why the extraction is curated.
- **Conditionally wrong** (`rendezvous`): correct French, wrong only alongside English. Belongs in
  the **collision sidecar**, not a landmine list.

---

## 10. Regeneration

```sh
# REPLACE/PAIRED files. Needs the ASK checkout, wordfreq, hunspell dicts.
python3 scripts/extract_apostrophe_words.py --lang fr

# English pairing frequencies (§6c) and alias frequencies (§ Contraction frequency tables).
python3 scripts/extract_apostrophe_words.py --en-pairing-frequencies           # rewrite
python3 scripts/extract_apostrophe_words.py --en-pairing-frequencies --check   # exit 1 on drift
python3 scripts/extract_apostrophe_words.py --en-alias-frequencies

# contractions.bin, after any change to the two English JSON inputs. Byte-identical on
# unchanged inputs: verify with `cmp` before trusting a diff.
D=src/main/assets/dictionaries
python3 scripts/generate_binary_contractions.py $D/contractions_non_paired.json \
    $D/contraction_pairings.json $D/contractions.bin

# Collision sidecars. MUST be re-run after ANY change to a contraction file or a lexicon.
python3 scripts/build_contraction_collisions.py
python3 scripts/build_contraction_collisions.py --check   # verify, exit 1 on drift
```

`ContractionCollisionDataTest` **recomputes** every sidecar from the shipped lexicons and asserts
equality, so forgetting the last command fails the suite rather than silently narrowing the
guard.

Adding an English contraction: `contractions_non_paired.json` (hand-curated, the swipe REPLACE
set) when the bare form is not a word, a pairing (`EXTRA_EN_PAIRINGS`) when it is; add it to
`contractions_en.json` only when the tap path should alias it (§3); then the bin and the sidecars.

---

## 11. Invariants and the test that pins each

| Invariant | Pinned by |
|---|---|
| every shipped key is reachable (lexicon **or** trie injection) | `BundledContractionDataTest` |
| the two files are disjoint; REPLACE holds no common word | `BundledContractionDataTest` |
| value differs from key by apostrophes, hyphens and **accents** only, never a letter | `BundledContractionDataTest` |
| curated table pinned to exact values + landmines absent | `BundledContractionDataTest` |
| verb inversions PAIRED-only, closed pronoun family, agreement negatives | `BundledContractionDataTest` |
| entry-count ratchets (fr 25,578, it 22,238) | `BundledContractionDataTest` |
| sidecars equal a full recomputation from the lexicons | `ContractionCollisionDataTest` |
| demotion rule: intersect collisions against ACTIVE languages | `ContractionCollisionDemotionTest` |
| demotion is actually wired into `loadTypingMappings` | `ContractionManagerTest` (instrumented) |
| paired bases stay out of the REPLACE map after the full load | `ContractionManagerTest` (instrumented) |
| a monolingual user is unaffected | `ContractionManagerTest` (instrumented) |
| cache scope rejects a different language set | `ContractionCollisionScannerTest` (instrumented) |
| every language selector rescans | `CoreImeHygieneDriftTest` |
| no REPLACE lookup bypasses the user-word guard, and the guard reads the FOLDED accessor | `CoreImeHygieneDriftTest` |
| the guard is case-total; the stored user-word set is still case-sensitive | `ContractionUserWordGuardTest` (mock) |
| tap-path paired injection: floor + the one first-person exception, and the merged variant list holds no repeat | `ContractionInjectionPolicyTest` (pure) + `ContractionFlickerTest` (instrumented) |
| `i'd` reaches the bar for typed `id`, `id` survives beside it, no duplicate surface for `ill` | `ContractionSentenceStartMeasureTest` (instrumented) |
| injected key surfaces but never outranks a real word | `CtcContractionRankingTest` |
| paired placement: splice ≤1 projection variant, ahead only on higher known freq, possessives never ahead, tail otherwise, monotone scores | `ContractionOverlayTest` (pure) |
| possessive splice only beside a CONFIDENT rank-0 base (runner-up < top/2, boundary pinned), one per base, unknown frequency allowed, lower-ranked/contested → tail, would/world holds | `ContractionOverlayTest` (pure) |
| shipped possessives: `teams`→[teams, team's, …] when confident; contested/lower-ranked → tail; every possessive-projection base of ≥ 3 letters keeps rank 0 with the possessive at slot 1, and the two-letter ones show none | `CtcContractionDisplayTest` (pure) |
| letter plurals (`i's`/`a's` for `is`/`as`) never offered, spliced or tailed; `i'd`/`isn't`/`cd's` untouched; floor equals the tap path's | `ContractionOverlayTest` (pure) |
| D1 augment: closed-class words never take `'s`/`'` | `PipelineOracleJvmTest#oracle_jvm_closedClassWordsNeverTakeAPossessive` (pure) |
| `lets` is PAIRED (pairings + frequency, not in the REPLACE json or bin, kept in `contractions_en.json`); swipe shows [let's, lets] | `BundledContractionDataTest` + `CtcContractionDisplayTest` (pure) |
| `dart`/`sharia`/`shias`/`shiism`/`secy` PAIRED (pairings, not in the REPLACE json or bin, in `REAL_WORD_CONTRACTION_BASES`); `cant`/`wont`/`hows`/`whats` stay REPLACE; swipe shows [dart, d'art]; typing `dart` commits `dart` and the bar injects `d'art` | `BundledContractionDataTest` + `CtcContractionDisplayTest` (pure), `ContractionEnglishBaseMergeTest` + `AutoCorrectEndToEndTest` (mock) |
| D1 augment (`SuggestionHandler.possessiveAdditions`) adds no second copy of a spliced possessive (case-insensitive) and only appends | `ContractionOverlayTest` (pure) |
| shipped pronoun set over MEASURED data: I'd/I'll/we'd/he's/she's rank 0; shed/shell/whore/well/hell/were/its/natl keep rank 0 with the variant at #1; why's rank 0 over whys; its/it's inside PROMOTION_MARGIN; would/world keeps world at #2; REPLACE six keep their slot | `CtcContractionDisplayTest` (pure) |
| promotion needs lead ≥ PROMOTION_MARGIN (boundary), possessive never ahead even above the margin | `ContractionOverlayTest` (pure) |
| geometric ↔ CTC promotion parity: identical base frequencies for every base (user words incl.), identical placement for every shipped pair, both adapters wired through `PairingBaseFrequencies` (source pin) | `PairingBaseFrequenciesTest` (pure) |
| pairing `frequency` survives parsing, base-scoped; the projection values pinned (incl. `lets`); one value per non-possessive variant; no flat 200 on a promotable pair | `BundledContractionDataTest` (pure) |
| every non-possessive pair DERIVED from `contractions.bin` has a pairing frequency | `BundledContractionDataTest` (pure) |
| `etoo → eto'o` is REPLACE in the JSON and the binary, not a pairing base, and `etoo` is no lexicon word | `BundledContractionDataTest` (pure) |
| rule 0 (user joiner word): preferred form at the surface's rank + score, real surface kept behind, non-word surface replaced (mapped forms → tail), junk alias yields one entry, empty map = byte-identical output | `ContractionOverlayTest` (pure) |
| prefer `she'd` → next `shed` swipe has `she'd` at rank 0; any rank; user `id` still beats promoted `i'd`; both claimed → base keeps slot; undo restores; `co-op` ahead of `coop`; `x-ray` replaces `xray`; fr `lune` unchanged without a user word and kept at #1 behind a user `l'une`; CKDT display slot never taken by a joiner user word; adapters wired (source pin) | `SwipePreferJoinerWordTest` (pure) |
| shipped pronoun near-ties (`shed`/`shell`/`well`/`hell`): preferred variant rank 0, base #1; unchanged without the user word | `CtcContractionDisplayTest` (pure) |
| joiner words pass the offer's plausibility rule on their letters; contraction table counts as a real word; surface-claimed joiner words are not offered; accept/undo add and remove exactly the joiner word | `SwipeCorrectionPolicyTest` (pure) + `SwipeCorrectionOfferTest` (mock) |
| language isolation (no code-switched output) | `SwipeContractionLanguageIsolationTest` |
| tap autocorrect obeys the typing mappings' cross-language demotion (fr + en `my`, en + de `im`, en + fr `dont` kept; monolingual rewrites unchanged); the component graph wires it | `CrossLanguageContractionAliasTest` (mock) |
| an elision is known by rule (closed clitic set + a word of that language), accent-less elision corrected to its accented form, typed apostrophe and case kept | `ElisionRuleTest` (pure) + `TypedElisionTest`, `TypedContractionKeptTest` (mock) |
| word-identity matrix: commit / dictionary / gate / known / prompt / chip / pair language per setup; gate-known never prompted; kept-and-gate-known never offered as unknown; key and display form commit alike (documented exceptions); language order never decides an elision | `WordIdentityMatrixTest` (mock) |
| a typed apostrophe word keeps its apostrophe: left as typed unless the correction is a known contraction/elision of an active language or (English) its possessive with the base corrected | `TypedApostropheGuardTest` (pure) + `TypedContractionKeptTest`, `WordIdentityMatrixTest` invariant 5 (mock) |

---

## 12. Hard-won rules

1. **The accent fold traded strictness for Phase B.** The projection invariant folds accents so
   `peutetre` → `peut-être` can ship. That is exactly what used to refuse `nonne` → `non-né`, so
   it is **paid for** by an exact-value pin plus an explicit absent-landmines pin. All three move
   together; deleting one thinking another covers it reopens the hole.
2. **Score by correctness, never by shape.** The first version of `scripts/ctc_injection_ab.py`
   flagged `laurait` as a regression because the top-1 changed shape: the user had swiped the
   elision `l'aurait` and the new floor had *fixed* it.
3. **`es`/`pt`/`sv` emptiness is a linguistic claim with evidence.** Read §7 before generating.
4. **Two managers, two lifetimes** (§4).
5. **A key must be what the decoder SPELLS, accents folded (2026-11-07).** The CTC beam emits
   a–z, so an accented key (`dêtre`) is not injectable and the reachability filter drops it as
   "dead". `rekey_unreachable` re-keys an unreachable key to `project_az(key)` (Python port of
   `CtcAzProjection`, ß/œ/æ/ø expansions included), or to a word's DISPLAYED form when that
   projection is already a lexicon surface (`dame` → `d'âme`, paired by the ordinal guard).
   - Reachable keys (a curated accented display form like `légal`) are never touched, and
     hyphenated values are never re-keyed (hyphen compounds are curated).
   - The generator reads the SHIPPED files back as input, so a bad run's additions persist until
     removed by hand. A big "dead" count in a regeneration is a bug signal, not cleanup.
   - Reachable is not competitive: at the floor `d'être` still loses its own d-e-t-r-e trace to
     `d'été`/`d'ère`/`dette`. Raising elisions to `freq(base) − margin` was measured and NOT
     shipped: every margin cost real words (15: 6 lost, 50: 1) and
     `CoreImeHygieneDriftTest` pins one injection frequency per lexicon; the patch and numbers
     are in `docs/eval/2026-11-09-elision-base-frequency.md`.
   - **Clear a ranking change on the WHOLE corpus**: 400 azerty traces showed 0 regressions
     where all 2,291 (2,179 decoded) showed 6.
   - **"Emitted" is not "swipeable" (2026-11-09).** `emitted_forms` counts what ANY engine emits,
     so an accented lexicon word whose projection a real word wins (it `cè` → `ce`, 173 vs 85)
     looks reachable but the CTC beam never produces it. Fix by a curated row keyed by the
     winning word (it `ce`/`se`/`ne` → PAIRED). Re-check with: every key either a–z or equal to
     `display_forms(lexicon)[project_az(key)]`.
   - ASK carries unaccented duplicates (`l'etoile`, `l'ame`) that take the projection key first:
     `rekey_unreachable` respells a held value when hunspell rejects its elided word, EXCEPT a
     1990-reform spelling (`reform_fold`: `l'ile`, `d'oeil`, `entrainement`, `s'avèrera`;
     hunspell rejects them, but they are valid and the static LM names them, so
     `StaticLmAssetDriftTest` fails if they go) and `RESPELL_KEEP` (fr `email`).
   - Misspelled DISPLAY forms the ASK lists carry (it `qual'è`, `qual'era`, masculine
     `un'altrettanto`, `un'appassionato`, typo bases `un'importate`/`un'insegnate`) are dropped
     by `MISSPELLED_DISPLAY` before reachability, from the extraction AND the shipped files read
     back; deleting them from the JSON alone would not survive a regeneration.
     `ItalianAccentSpellingDriftTest` pins it.
6. **Verify a source pin by breaking it.** Both `CoreImeHygieneDriftTest` contraction pins were
   validated by injecting a violation and confirming the failure message, then reverting. A source
   guard that cannot fail reads as coverage while providing none.

---

## 13. Known dead data — RESOLVED

`contraction_pairings_cleaned.json` had zero code references and was deleted (`030265ee`). No
known dead data remains in `assets/dictionaries/`.

## Explicit suffix commands (October 6 development)

`append_possessive` means exactly ASCII `'s`; `append_apostrophe` means exactly `'`.
Do not infer singular/plural morphology or change ContractionOverlay ranking. Both
route through guarded KeyEventHandler → SuggestionHandler verified-word operations.
A receipt owns accepted spelling/editor/session, automatic separator and opaque
learning identity. Finish composition, revalidate, then write once; immediate Backspace
undoes only the suffix. Only a restored original swipe regains whole-word swipe undo.
Learning replaces exact owned increments through `Predictor.replaceLearningCommit`;
never use word-only rollback or cast to WordPredictor for suffix transactions.
Selection callbacks require the bounded original/selected/final operation ledger;
coordinate equality alone is insufficient. See the paired per-key-actions spec; routing and
refusals: `ime-key-routing.md` § Explicit templates and suffixes.

## Contraction frequency tables (2026-11-25)

`dictionaries/contraction_frequencies_<lang>.json` (alias key → frequency, lexicon scale) is applied by
`CtcContractionKeys.inject`: a new key enters at `max(floor, table)`, a key the lexicon already holds is
RAISED to the table value, never lowered. Shipped: `en` (81 aliases, `extract_apostrophe_words.py
--en-alias-frequencies`) and `fr` (5,406 elisions, `scripts/build_elision_frequencies.py`). Never put
these raises in `en_enhanced.json`: `ContractionOverlay`'s real-word guard reads an alias key's ORDINAL
there (junk alias ≥ 1200 → shown as its contraction); raising `dont` to rank 67 made the bar show `dont`,
and the isotonic fit moved `we'd` behind `wed` (8 red display tests). A swipe replay scores the decoded
spelling and cannot see the display layer: run `CtcContractionDisplayTest` and
`PairingBaseFrequenciesTest` too. Name a new asset `contraction_*`: `generateBinaryDictionaries` turns
every other dictionaries/*.json into a stray `.bin`.

## A contraction typed in full, apostrophe and all (2026-11-30, r37)

Typing `c'est`, `j'ai`, `qu'il`, `l'acqua`, `geht's`, `don't` letter by letter (the apostrophe
key included) is a word of the user's language, not a typo. Three tap-path decisions read it, and
all three ask `SuggestionHandler.isTypedKnownContraction` (`ContractionManager.isKnownContraction`
over the TYPING mappings, which hold primary + secondary + English base; `’` read as `'`):

| Decision | Where | Rule |
|---|---|---|
| space commit (and the bar highlight, the same call) | `SpaceCommitResolver.resolve(isKnownContraction = …)` | kept, never handed to `WordPredictor.autoCorrect`; the I-words still get their capital first |
| bar | `updatePredictionsForCurrentWord` injection block | the typed form is listed first, so the highlight is on it and no `exact_add` chip appears |
| add-to-dictionary prompt after the space | `shouldOfferAddToDictionary(isKnownWord = …)` | known, no prompt |

Why the predicate is needed: `WordPredictor.autoCorrect` and `isInDictionary` check the typed
word against the dictionaries, which store the elision apostrophe-free, so without it `c'est`
goes to the sweep (and came back as another list word when French was only the secondary: the
secondary has no alias map, its keys only, `addSecondaryContractionKey`) and the add prompt
fires. The swipe/selection commit path has skipped autocorrect for a known contraction since
v1.1.87 (`KNOWN CONTRACTION` in `onSuggestionSelected`). `LearnableWordPolicy` counts `c'est`
through its key, so the word is learned as `c'est`. Languages with no contraction file (§7) are
unaffected. Pinned by `TypedContractionKeptTest` (mock, real typing mappings and dictionaries,
cursor-sync harness: the device re-reads `c'est` as one word after the apostrophe,
`synchronizeWithCursor`).

### A typed apostrophe word that is NOT known keeps its apostrophe (2026-12-01)

A typed form that is not a shipped contraction (`c'esst`, `d'ont`, or a contraction of a
language that is not active) must not come back from the sweep as a different, apostrophe-free
word (French only: `can't` → `tant`; English only: `c'est` → `best`).
`SpaceCommitResolver.resolve` asks `autocorrect/TypedApostropheGuard.allows` about the RESULT:
for a typed word with `'`/`’` that is not known, a correction stands only when it is itself a
known contraction/elision of an active language (`dom't` → `don't`, `c'esst` → `c'est` with
French primary, `l'ecole` → `l'école`), or, with English as the typing language
(`shouldAugmentPossessives`, the same gate as the possessive suggestions), the same possessive
with its base corrected (`embeer's` → `ember's`, autocorrect step 1.6). Otherwise the word is
left as typed. Things to know before touching it:

- The guard is on the resolver, not in `WordPredictor.autoCorrect`: it needs the typing
  mappings' predicate, which the predictor does not have. A caller that asks `autoCorrect`
  directly for a TYPED word bypasses it; there is none today (the swipe commit's final
  autocorrect handles decoder output, which never carries an unknown apostrophe word).
- Apostrophe-free input is not guarded: `dont` → `don't`, `cest` → `c'est`, and French-only
  `im` → `il` (an ordinary two-letter typo since `im` left the French list).
- The I-word capital runs before autocorrect in every language, so French-only `i'm` commits
  `I'm` on a device with "Capitalize I" on; `WordIdentityMatrixTest` models the resolver with an
  identity I-step and shows `i'm`.
- The apostrophe route (2026-12-02, `autocorrect/ApostropheContractionRoute.kt`): when the typed
  word has one apostrophe and the pipeline left it as typed or returned an apostrophe-free form
  (refused), `WordPredictor.autoCorrect` looks it up in `ContractionDemotions.apostropheForms()`:
  the REPLACE table of EVERY active language, snapshotted in `loadTypingMappings` BEFORE the
  demotion (so `dont` → `don't` survives en + fr), restricted to keys attested by
  `contraction_frequencies_<lang>.json` (none for it/de, so they get no route: unfiltered,
  en + it French `l'homme` became Italian junk `l'home`), empty with one language active. Exact
  apostrophe-free key first (`do'nt`), then one edit on one side with the other side intact
  (`dom't`, `c'esst`); an ambiguous edit class gives nothing. Lookups only (~300 for a 6-letter
  side), measured in `ApostropheContractionRouteTest`. So en + fr and fr + en `dom't`, `do'nt` →
  `don't`, `c'esst` → `c'est`; French-only `dom't` and English-only `c'esst` stay as typed.
- Cost, accepted: English-only `geht's` is still `get's` (it reads as a typo'd possessive).
- Pinned by `autocorrect.TypedApostropheGuardTest` (pure), `TypedContractionKeptTest` and
  `WordIdentityMatrixTest` invariant 5 (mock). The before/after matrix is in
  `docs/eval/2026-12-01-foreign-leaks.md`.

## Elisions are a rule, not only a table (audit A.4, 2026-11-30)

The tables cannot hold every elision of every word and spell some forms one way only (`l'oeil`, not
`l'œil`; the pairs file has `qu'a`, not `qu'à`), and 7,633 fr / 1,040 it display forms carry an
accent whose unaccented spelling ships nowhere. So `ElisionRule.split(word, lang)` parses a typed
`clitic'word`: exactly one apostrophe (`'` or `’`, kept as typed), a clitic of the closed set
(fr `l d j n m t s c qu jusqu lorsqu puisqu quoiqu`; it `l un dell all nell sull dall quell quest c d`)
and a letters-only remainder starting with a vowel, `y` or `h` once accents are removed.
`WordPredictor.elisionReading` decides, primary language first, then secondary:

| Remainder | Result | Example |
|---|---|---|
| a word of the clitic's language (primary: map + user words, not an alias key, not disabled; secondary: an exact spelling) | the typed word: KNOWN | `qu'à`, `l'œil`, `s'y`, `dell'anno` |
| only the accent-free spelling of one (primary: the table's display for the whole key, same clitic; secondary: `secondaryAccentTwin`) | the accented form on the typed prefix, case kept | `l'ecole` → `l'école`, `L’ecole` → `L’école` |
| neither, or the clitic is of no active language | null: the normal path | `dell'ecole` with French active |

Hooked into the ONE typed-contraction predicate (`SuggestionHandler.typedFormIsKnownContraction`:
table form OR `Predictor.isKnownElision`), so the space commit, the bar injection and the add prompt
agree, and into autocorrect as step 0.5 (before the dictionary check): a known elision returns as
typed, an accent-less one is corrected. A language with no rule (en, es, de) is untouched. Not done:
the swipe commit's `isKnownContraction` (P4, no curly fold), `y'know`/`rock'n'roll`, de `so'n`.
Pinned by `ElisionRuleTest` (pure), `TypedElisionTest`, `TypedContractionKeptTest` and
`WordIdentityMatrixTest` (mock).

## Custom apostrophe routing (2026-10-05)

Single ASCII/curly apostrophe TEXT flicks must use `KeyEventHandler` to preserve owned
auto-space, inline search and bookkeeping; literal multi-character macros do not acquire suffix
semantics. Possessive commands need an explicit verified-word transaction and suffix-only undo
(roadmap §2.1).
