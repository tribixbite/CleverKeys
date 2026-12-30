# Feature Specification: CTC Swipe Engine (`ctc` mode — the DEFAULT swipe engine)

**Status (2026-08-19):** the **DEFAULT** swipe engine. `Defaults.SWIPE_ENGINE_MODE = "ctc"`
(`Config.kt:519`) since 2026-08-18, when the neural engine was deleted; the only other mode
is `geometric`. The CleverKeys-trained CTC encoder ships as `models/ctc_swipe_encoder.onnx`
(CleverKeys-ML `phaseM_kd_fresh_w1_s1234_fp16w`, 2.91 MB — TEST-VALIDATED on the shipping
configuration: en_enhanced STRIP trie at preset 0.9/4.0/0.25/0.25/0.9882 → test-2400
seed-mean 89.31/93.79/94.50 t1/3/5, beating FUTO's ceiling and the removed neural engine on
every stratum; UNSEALING_4). Integration per `CleverKeys-ML/ctc/APP_INTEGRATION_PLAN.md`
(commits 3b9dd666..d99dd41f, seam-audit fixes fb77b422): `OnnxCtcEmissionModel` +
`CtcEngineAdapter` + `SwipeEngineRouter.Mode.CTC` (any layout whose script has a complete
wiring, and which exposes the active language's alphabet → CTC; everything else → geometric).
**Languages: en, fr, de, es, it, pt, sv, ru, el, uk, bg, mk, he** in the static table — thirteen as of
2026-09-03 (`CtcLanguageSupport.SUPPORTED`), where `it`/`pt`/`sv`/`el`/`uk`/`bg`/`mk`/`he` are
`PROVISIONAL` and `ru` is `VAL_ONLY` (see "Per-language enablement") — **plus, since
2026-08-29, any imported LATIN language pack the device has measured as a–z-typeable**
(`nl`, `id`, `ms`, … — `PROVISIONAL` by construction; see "Imported language packs"). Russian,
added the same day, is the first non-Latin script and also reads its lexicon from an IMPORTED
pack, so it too is served only while that pack is installed. Any other language, and every layout
whose script has no complete wiring, is served by the GEOMETRIC engine, so selecting CTC never
yields less coverage than geometric. The two-model ensemble, the rescorer, and contract-v2 remain
future options recorded in `CleverKeys-ML/ctc/APP_INTEGRATION_PLAN.md`.
**Package:** `tribixbite.cleverkeys.swipe.ctc` (`src/main/kotlin/.../swipe/ctc/`), with the
Android-side adapter at `swipe/CtcEngineAdapter.kt` + `swipe/OnnxCtcEmissionModel.kt`.
**Origin:** Track (ii) of `docs/history/audits/2026-08-06-futo-upgrade-plan.md`; algorithm ground
truth is the integration study `docs/history/audits/2026-08-06-futo-decoder-integration-study.md`
(cited "study §N"; "plan §N" cites `CleverKeys-ML/ctc/APP_INTEGRATION_PLAN.md`, which is not in this repo) + the Python port `scripts/futo_decoder_{eval,ceiling}.py` and FUTO C++
`~/.cache/cleverkeys-test/swipe-library-src` (`resampler.cpp`, `beam_search.cpp`).

> **Architecture reference.** `docs/specs/ctc-architecture-and-multiscript-guide.md` is the
> definitive statement of the graph contract, the routing rule, the layout census and the
> multi-script recipe. Where it and this spec disagree on a technical fact, **the guide
> wins**; this file is the feature spec (behaviour, settings, tests, history).

> **Reading guide.** The "As-Built" section below is the current-behavior reference.
> Later sections marked **SUPERSEDED (design-era)** describe the pre-wiring plan and are
> kept for history/rationale — where they conflict with As-Built, As-Built wins.

---

## As-Built (default since 2026-08-18; wired 2026-08-08, commits 3b9dd666..743b58fa; layout gate widened 2026-08-15; languages fr/de/es added 2026-08-16; it/pt/sv added provisionally 2026-08-18; ru + the script wiring 2026-08-29; imported Latin packs 2026-08-29)

### Routing: mode × layout × language → engine

`swipe_engine_mode` (Settings → Swipe Typing → "Prediction Engine") selects a
`SwipeEngineRouter.Mode`; the router itself is **layout-only** (`SwipeEngineRouter.route`,
script gate = `CtcScriptSupport.isRoutableScript(script)`: Latin plus every script with a
`ROUTED` row — Cyrillic, Greek and Hebrew at HEAD; "Latin" in the table below stands for that set). Language is runtime state
the router deliberately doesn't see — the `ctc` mode's language dimension is handled one
level up, in `InputCoordinator.performCtcSwipeTyping` (audit M1).

| `swipe_engine_mode` | Latin layout + served language | Latin layout + other language | Non-Latin layout |
|---|---|---|---|
| **`ctc` (DEFAULT)** | **CTC** if the layout exposes all 26 a–z as centre key values; GEOMETRIC otherwise | GEOMETRIC | GEOMETRIC |
| `geometric` | GEOMETRIC | GEOMETRIC | GEOMETRIC |

Stated as the three gates in dispatch order, each individually sufficient to send the swipe
to geometric:

1. **Script** — `SwipeEngineRouter.route` returns `Engine.CTC` iff the layout's `script`
   attribute is routable (`CtcScriptSupport.isRoutableScript`). `script == null` is false, so an
   undeclared layout goes geometric.
2. **Language** — `InputCoordinator.performCtcSwipeTyping` reads the live language
   (`DictionaryManager.getCurrentLanguage()`, falling back to `config.primary_language`)
   BEFORE dispatch; `CtcEngineAdapter.decodeAsync`/`warmUpAsync` re-check as defense in
   depth.
3. **Alphabet completeness + lexicon presence + model availability** —
   `CtcEngineAdapter.supportsLayout(…, language)` returns false on the first missing letter of
   THAT LANGUAGE'S alphabet (no `CtcLayout` can be built); `hasLexiconSource(language)` returns
   false when a langpack-sourced language's pack is not installed; and
   `isModelPermanentlyUnavailable(language)` returns true once the bounded ONNX-load retry
   budget for that language's encoder is spent. Any one of the three hands the swipe to
   geometric *before any CTC work starts*. All three are per-language since the multi-script
   wiring (2026-08-29): the alphabet, the lexicon and the ONNX asset all vary by language.

"Served language" = whatever `swipe/ctc/CtcLanguageSupport.sourceFor` resolves — the STATIC table
`SUPPORTED` = **en, fr, de, es, it, pt, sv, ru, el, uk, bg, mk, he** (13 as of 2026-09-03; evidence
and tiers in "Per-language enablement" below; the six script languages are `CKDT_LANGPACK`, so each
is served only while its pack is installed, and their encoders travel IN the pack since
2026-09-10 — the APK's only ONNX is the English `ctc_swipe_encoder.onnx`), **plus any imported LATIN language pack this device has measured as
a–z-typeable** (2026-08-29, `CtcImportedPackSupport` — see "Imported language packs" below). The
table is therefore a lower bound on coverage and `SUPPORTED.keys` may not be quoted as the served
set; ask `isSupported`. Net `ctc` semantics:
CTC(served language on a layout exposing that language's alphabet, with a live model and a
present lexicon) / geometric(everything else) —
**the router is TOTAL and no cell is left without an engine**. Unknown/legacy pref values —
including the removed `"neural"` and `"hybrid"` — parse to `Mode.CTC` (`Mode.fromPref`), so a
pre-v1.6.0 backup imports without error; the pref is case-canonicalized at read (`Config.kt`
refresh, audit L1), so an imported `"CTC"` behaves exactly like `"ctc"` in the router,
provenance tagging, and the settings UI.

### The seam fixes (fb77b422 — audit H1/M1/M2)

- **H1 — contraction display.** The bundled `en_enhanced.json` has ZERO apostrophe words:
  contractions exist only as a–z aliases (`dont`, `im`, `theyd`), so a raw decode would
  present/commit "dont". `CtcEngineAdapter.applyContractionDisplay` overlays decoded alias
  surfaces with their apostrophe forms via the shared pure `swipe/ContractionOverlay`
  (paired-first keep+variant, real-word ordinal guard, junk-alias replace) using the ACTIVE
  LANGUAGE's `ContractionManager` mappings + the merged-lexicon frequency ordinals
  (`CtcLexiconMerge.ordinals`) — exact parity with `GeometricEngineAdapter`'s duty. This
  happens IN the adapter, before the shared pipeline (the pipeline does not map aliases).
- **M1 — unsupported-language fallback.** See the routing table above: `ctc` mode with an
  unserved active language dispatches the GEOMETRIC flow instead of showing an empty bar.
  Before 2026-08-18 the QWERTY-Latin family fell through to the neural transformer here;
  with that engine deleted the fallthrough is unconditional.
- **M2 — engine-true provenance.** Suggestion origin markers/long-press sheets tag the
  ROUTED engine, not the configured mode: `SuggestionProvenance.forRoutedEngine(engine)`
  is threaded from `InputCoordinator` through `handleSwipePredictionResults`. A non-Latin
  swipe under `ctc` mode is tagged GEOMETRIC (it was decoded geometrically); a served-language
  Latin swipe is tagged `SuggestionOrigin.CTC` ("CTC swipe (trie beam)", indigo marker
  `SuggestionBar.kt`). The old mode-keyed derivation (`forSwipeEngineMode`) remains only
  as the null-default for callers that don't thread an origin.

### Fixed 2026-08-16: contractions are scoped to the ACTIVE decode language

**Found:** `CtcMultiLanguageInstrumentedTest` on device — a `fr` decode of the real French
word `franco` also offered the English possessive `franco's`, whose base `francos` is
(correctly) absent from the 37,949-word French trie, so no beam could have produced it.

**Cause:** `CtcEngineAdapter.contractionsFor` and `GeometricEngineAdapter.contractionsFor`
both loaded the bundled ENGLISH base (`contractions.bin` — 120 non-paired aliases + 1,183
paired display forms, 1,116 of them possessives — plus `contraction_pairings.json`'s 1,744
bases) for EVERY language before the active language's file. Loading is EARLIER-WINS, so
English also SHADOWED same-key mappings from the active language. The real-word ordinal
guard did **not** contain it, contrary to an earlier note here: `ContractionOverlay`'s
PAIRED rule fires before the guard is consulted, so the possessive was injected even though
`franco` ranks 2,937 in French (far past `REAL_WORD_ORDINAL_MAX` = 1200).

**Product decision (maintainer, 2026-08-16): code-switching is a BUG, not a feature.**
English words may only come out of a swipe when the user has selected English, and English
morphology must never bleed into a sentence being typed in another language.

**Fix:** the gate is the ACTIVE DECODE LANGUAGE, not "en is somewhere in the configured
set". `getCurrentLanguage()` can only ever return a CONFIGURED language (manual switch and
auto-detect both select from `DictionaryManager.getConfiguredLanguages()`), so an
active-language gate already satisfies the rule — and it additionally fixes the fr+en
bilingual case, where an "en ∈ configured" gate would still leak English forms into French
sentences. Implementation:

- `swipe/SwipeContractionPolicy` (pure) — `usesEnglishBase(language)`: English (incl.
  `en-GB`/`en_US`, and a blank "not known yet" code) keeps the bundled base; every other
  code does not.
- `ContractionManager.loadSwipeDisplayMappings(langCode)` — the ONE loader both adapters
  call. English: `loadMappings()` + `contractions_en.json`, byte-for-byte the previous
  behavior. Otherwise: CLEAR the non-paired/paired/known maps, then load only
  `contractions_<lang>.json`. The clear is required because `loadLanguageContractions` never
  clears and the adapters reuse one manager instance across language switches.

This aligns geo + CTC with what the removed NEURAL engine already did in v1.1.88
(`OptimizedVocabulary`: clear the English contractions before loading the target language's)
and with the shared pipeline's English-gated possessive augmentation
(`SuggestionHandler.shouldAugmentPossessives`).

**This changes GEOMETRIC behavior too, not just CTC** — the geometric engine serves every
language CTC does not (nl, ru, …), so the leak was broader there.

**User-visible consequence (intended):** a fr+en bilingual typing French no longer sees
English contractions or possessives in the swipe bar. Languages that ship no contraction
data (`contractions_{es,pt,sv,id,ms,tl,sw}.json` are literally `{}`) get NO contraction
overlay instead of the English one. English is untouched, including its possessive
augmentation.

#### Per-language contraction DATA (2026-08-16)

Dropping the English base exposed which languages had nothing of their own. The verdict per
bundled language, and what was done:

| lang | verdict |
|---|---|
| `de` | **Real gap, filled.** German's one genuine apostrophe contraction is the elided `e` of the clitic `es` (Duden D 16: `geht's`, `gibt's`, `hab's`). `contractions_de.json` held only four French-origin proper-noun elisions (`d'Estaing`, `d'Italia`, `d'Ivoire`, `d'or`) because its generator's only source — the ASK German wordlist — has 18 apostrophe words, all proper nouns, and the extractor drops every `'s` token as a possessive. 17 curated clitic mappings added, each with its key verified present in `de_enhanced.bin`. The solid preposition+article fusions (`ins`, `zum`, `vom`, `aufs`, `fürs`, `durchs`, `ums`) are ordinary words and must never be given an apostrophe. |
| `es` | **Correctly empty.** `al` (a + el) and `del` (de + el) are the only standard contractions and both are written solid; RAE never inserts an apostrophe. |
| `pt` | **Correctly empty.** `do`/`da`/`no`/`na`/`pelo` are solid. The genuine `d'`-forms (`d'água`, `d'alho`, `d'olho`, `d'angola`) are absent from `pt_enhanced.bin`, so a mapping could never fire; the two swipeable near-candidates (`douro`, `dalva`) are the apostrophe-FREE canonical spellings and mapping them would be a regression. |
| `sv` | **Correctly empty.** No apostrophe genitive, and the reduced forms are written solid in modern Swedish (`stan`, not `sta'n`). |
| `fr`, `it` | **Substantial but polluted.** Both were bulk-extracted from the ASK wordlists without checking the key against CleverKeys' own dictionary: of 27,494 fr entries only 206 have a key the beam can emit *from the dictionary alone* (17,875 dead a–z keys + 9,413 non-a–z keys); it is 116 live out of 22,474. Part of the live remainder is actively harmful — the key is a common word of the same language ranked past `REAL_WORD_ORDINAL_MAX`, so the overlay REPLACES it (`lune`→`l'une`, `larme`→`l'arme`, `davantage`→`d'avantage`, `lago`→`l'ago`, `luna`→`l'una`). Curating that list is an open product decision; the counts are pinned in `BundledContractionDataTest` so they stay visible and cannot grow. **The "dead a–z key" half is no longer inert under CTC** — see `CtcContractionKeys` below. |

`scripts/extract_apostrophe_words.py` carries a `CURATED_CONTRACTIONS` overlay merged on top
of the extraction, so re-running the generator cannot wipe the hand-curated German data.

**Guarded by:** `SwipeContractionLanguageIsolationTest` (pure — both policies over the real
assets: the `franco` leak, in-language survival for fr/it/de including the German clitics,
the still-load-bearing real-word guard for fr `la`/`les`/`ma` and it `del`, English parity),
`BundledContractionDataTest` (pure — the dead-data guard, the apostrophes-and-hyphens-only
value invariant, and the linguistic-correctness pins for the empty es/pt/sv files),
`CoreImeHygieneDriftTest.swipeAdaptersScopeContractionsToTheActiveLanguage` (neither adapter
may hand-roll a load order again), `ContractionManagerTest` (instrumented loader over real
assets) and `CtcMultiLanguageInstrumentedTest` (the on-device slate; its
`assertSlateIsCanonical` is once again a strict `slate ⊆ lexicon` for non-English languages
— English keeps a narrow exemption because its possessive pairings deliberately project
outside the lexicon: "africa" → "africa's" → `africas`).

#### Alias-key injection (`CtcContractionKeys`)

`ContractionOverlay` can only rewrite a surface the beam ALREADY produced, and the beam can
only produce paths that exist in the trie — so a mapping whose key is not a dictionary word
is inert. French `dabaissement` → `d'abaissement` never fired, because `dabaissement` is not
a French word and never will be; it is the *productive elision* of `abaissement`, which is
exactly what French speakers type constantly.

`CtcContractionKeys` injects the alias keys as their own trie paths, at a FLOOR:
`CtcContractionKeys.derivedFloor`, one below the merged lexicon's rarest real word (fr 69 → 68,
de 12 → 11), never below `INJECTED_FREQUENCY = CtcLexiconMerge.MIN_FREQ`, the bottom of the
AOSP-like 1..255 scale. It is deliberately a floor and not the boost the deleted
`OptimizedVocabulary` used (`WordInfo(0.88f, tier 2)`): the beam adds `lambda * ln(freq)` to
every candidate, so a boosted pseudo-word would outrank most of the real vocabulary.

The actual ranking rule (corrected 2026-11-25; this section said every real word outranks every
pseudo-word): a key **without** an entry in its language's attested-frequency table
(`contraction_frequencies_<lang>.json`, below) enters at the floor, so every real word strictly
outranks it on frequency and it wins a slate slot only when the emission evidence favours it —
the "the user really did swipe that path" case. A key **with** a table entry (a key with at least
3 corpus hits, `build_elision_frequencies.py` `MIN_COUNT`) enters at `max(floor, table value)` and
MAY outrank rare real words: the French table puts 973 keys at 76 and 2,670 at ≤ 80, above the
7,098 real French words at 68–74. That is intended (an elision written that often is likelier
than a rare word) and was gated on human traces (see "Contraction frequency tables"). Keys already
in the trie are never re-inserted at the floor, so a real word that is also an alias key (fr `la` →
`l'a`) keeps its real frequency and its real-word ordinal guard; a table value can only raise it. Only keys spelled entirely from the trie's
alphabet are injectable; a key carrying a hyphen or an accent has no a–z path and stays
unreachable. Pure JVM, pinned by `CtcContractionKeysTest`.

### `CtcEngineAdapter` — the impurity boundary

#### Input contract — the touch trace (2026-10-07)

The encoder was trained on RAW touch samples, so the CTC engine does NOT featurize
`SwipeResult.path` (the recognizer's trailing 3-point moving average, which the geometric engine
and the ML capture keep). It featurizes `SwipeResult.rawTrace` (`RawSwipeTrace`, built by
`ImprovedSwipeGestureRecognizer.ctcTrace()`):

- the recognizer's accepted samples WITHOUT smoothing, with their timestamps (same clock and
  same acceptance rules as the smoothed path: the `swipe_noise_threshold` drop, the
  non-advancing-time drop and the 500 ms pause rule still apply);
- plus at most ONE sample at finger lift — the ACTION_UP position and time, recorded by
  `Pointers.onTouchUp` right before it ends a word swipe — appended only when finite and
  strictly later than the last sample. It restores a final stop's duration, which the noise drop
  erases (stationary samples are discarded). Its time is clamped to at most 500 ms after the
  last sample (`ContinuousSwipe.MAX_LIFT_GAP_MS` = the recognizer's `MAX_POINT_INTERVAL_MS`,
  `ContinuousSwipe.clampLift`; typing audit 2026-10-08): unclamped, a 1–2 s hold on the last
  key before lift filled most of the 64 time-resampled columns with one stationary point. The
  evaluated stops (the `ad` case, 200 ms) are below the clamp and unchanged.

Continuous-swipe segments were already unsmoothed (both engines receive them unchanged); the
final segment's CTC copy also gets the lift sample when the finger lifted on letters (never on
the spacebar), with the same clamp. `InputCoordinator` falls back to `path` when a caller
supplies no `rawTrace`. The ML capture (`SwipeMLData`) keeps the smoothed path in
`trace_points` and, since 2026-10-08, stores the raw trace beside it in the optional
`raw_trace_points` (same normalized/delta format; absent on older rows), for either engine.
Every geometric hand-off from the CTC path (unserved language, layout/model/lexicon gates,
`onDecodeFailure`) keeps the smoothed path. Measured: held-out top-1 91.83 → 92.12 (34 gains /
22 losses, p = 0.070), with the shipped Kotlin path reproducing the evaluated "proposed"
pre-processing trace for trace; a deliberate stop now separates `ad` from `as`
(`docs/eval/2026-10-07-short-word-ctc.md` §5.1). Pinned by `SwipeCtcRawTraceTest` (incl. the
2 s hold), `ContinuousSwipePureTest`, `Keyboard2ViewContinuousLifecycleTest` and the behavioural
`InputCoordinatorEngineInputTest` (fake adapters: CTC gets the raw trace or falls back to the
path, geometric always gets the smoothed path, the ML capture records both).

`swipe/CtcEngineAdapter.kt` mirrors `GeometricEngineAdapter`'s duties for the `ctc` mode:

1. **Letter-box coordinate normalization.** `KeyboardData` → `CtcLayout` via
   `KeyboardGeometry.computeKeyRects`: the 26 a–z letter-key centers, normalized over the
   **letter-key bounding box** (the model's [0,1] frame — the shipped encoder was trained
   on paths normalized over the letter area with centers passed as `layout_keys`, NOT on
   FUTO's 4/3-aspect device frame; `CtcFeaturizer.normalizeRawY` is deliberately not used
   here). The raw `PointF` trace is normalized under the SAME letter-box affine. Layouts
   missing any a–z letter build no `CtcLayout` → `supportsLayout` is false → the dispatcher
   hands the swipe to geometric before any CTC work starts.
   **Split keyboard (2026-12-30, `swipe/SplitGap.kt`).** The encoder learned from keyboards whose
   letters are one key apart, so a split keyboard is mapped closed: its right half and the trace
   move back by the gap, which gives the layout and frame of the whole keyboard
   ([split-keyboard.md](./split-keyboard.md)).
   **Accented centre keys (2026-10-25, `swipe/CtcMappedLayoutBuilder.kt`).** A single-letter
   centre key outside the alphabet whose a–z projection is ONE letter (bépo `é`, QWERTZ
   `ü ö ä`, Swedish `å`, Spanish `ñ`, Swiss-French `è é à ê`) is an ALIAS slot after the 26:
   at its own centre, its emission column log-sum-exp-folded into the base letter
   (`CtcEmissions.sliceFromHead`), its rect part of the frame box. Before this a path over
   bépo's `é` read as `b`/`p`/`u` (`été` → `tp`) and a path over QWERTZ `ü` was clipped to the
   a–z box edge. Real FUTO German traces: top-1 81.46 → 83.75 %, umlaut words 53.6 → 77.0 %
   (`docs/eval/2026-10-25-ctc-accent-keys.md`). Latin family only; a board without such keys
   builds the identical a–z layout and frame.
   **Two-letter keys (2026-11-18).** A centre key the lexicon spells with two letters is an alias
   too: `ß` (`ss`; Neo 2, Bone) folds into `s` alone — the beam's advance move takes the second
   `s` from a later frame of the same column — and `æ` (`ae`; Danish, Icelandic) / `œ` (`oe`)
   fold into BOTH letters (`CtcLayout.aliasSecondTargets`, a second log-sum-exp fold in
   `sliceFromHead`; such a row sums above 1, but a path scores one column per frame). Before,
   these keys had no slot and a path over them read the nearest a–z keys (Neo 2 `straße` →
   `strafe`). No real corpus exists for these boards; the evidence is synthetic pins in
   `CtcAccentKeyLayoutReplayTest` (Danish/Icelandic decode against the Swedish lexicon plus five
   Danish words, since no Danish dictionary ships). A key with more than two distinct letters,
   or none (`ı`, `þ`), stays slotless. Device check 2026-11-25 (Saga, release r8): Neo 2 bound to
   German, a swipe over `ß` decodes the `ss` path (`straße` → `Strasse`, the German list's own
   spelling: it has no ß word); Danish bound to Swedish with `være` as a Swedish custom word, three
   swipes over `æ` put `være` on the bar each time (rank 1 at a sentence start, else 3rd behind
   `var`/`vår`). Bound to English the `æ` key has no alias: the en lexicon is a–z stripped.
2. **Lexicon, per language** (`CtcLanguageSupport` is the table; see "Per-language
   enablement" for the λ/source matrix). **en** reads the bundled
   `dictionaries/en_enhanced.json` ({word: freq}, frequencies already on the AOSP-like
   134..255 log scale the tuned λ=4.0 was fitted against — NFR-4), a–z-STRIPPED
   (`don't`→`dont`) with NO accent folding — byte-for-byte the vocabulary test-2400
   validated. **fr/de/es/it/pt/sv** read the bundled CKDT `dictionaries/<lang>_enhanced.bin`
   — the SAME asset the geometric engine uses, through the SAME `CkdtDictionaryReader`
   (extended with `readEntries`, which exposes the uint8 rank byte; `read` is now a
   projection of it) — at `freq = max(1, 255 − rank)` (`CtcCkdtLexicon`), then projected
   onto a–z (`CtcAzProjection`). Both merge the ACTIVE LANGUAGE's user custom words (freq
   clamped 1..255; custom overrides disabled) minus its disabled words
   (`CtcLexiconMerge.merge`, unit-tested), read from the per-language pref keys.
   **An imported LATIN pack** (2026-08-29) reads `langpacks/<lang>/dictionary.bin` through the
   same reader, the same `255 − rank` scale and the same `CtcAzProjection` — the only difference
   is that its membership is decided by MEASUREMENT rather than a table row (see "Imported
   language packs").
   **Langpack swap is deliberately unsupported for a BUNDLED language** (audit L2): an installed
   en langpack's CKDT `dictionary.bin` stores the INVERTED 255−rank scale the en λ was NOT fitted
   for — swapping THAT source requires its own λ validation round (`APP_INTEGRATION_PLAN.md` §7.1) — and the same
   lookup order keeps fr/de/es/it/pt/sv on their bundled binaries. Known limitation: the CTC en
   vocabulary can diverge from the en dictionary source the other engines see.
3. **Per-decode trie freshness.** The trie memo is keyed by (LANGUAGE, SHA-256
   content-hash over source id + custom-words JSON + disabled-words set + platform
   user-dictionary fingerprint + the `swipe_priority_<lang>` JSON when non-empty), recomputed per
   `lexiconFor(language)` call — any user dictionary mutation rebuilds the trie on the next
   decode with no ContentObserver plumbing, and a language switch can never reuse the
   previous language's trie. The decoder memo carries the language too, because the preset
   (λ) is language-dependent; both are pinned by `CoreImeHygieneDriftTest`.
   A miss releases the stale trie BEFORE the replacement is built (`LexiconMemo.current`,
   2026-11-26), so a custom-word add no longer holds the old and the new English trie at once;
   the geometric dictionary memo shares the helper. The en JSON is streamed
   (`CtcEnLexiconJson`, Gson `JsonReader`) instead of `readBytes()` + `JSONObject`; same pairs,
   same order (`CtcEnLexiconJsonTest`, `LexiconMemoTest`).
4. **ONNX session.** Loaded lazily on the decode thread via the existing `ModelLoader`
   (XNNPACK-first, `onnx_xnnpack_threads` pref coerced 1..8). **Bounded model-load retry**
   (audit L5): up to 3 failed attempts (cold-boot transients must not permanently disable
   ctc), then the failure latches for the IME session (no per-swipe retry storm) and
   `isModelPermanentlyUnavailable()` reports it so the dispatcher falls through to geometric
   rather than rendering an empty bar. Shutdown cancels the worker and waits up to 250 ms;
   sessions close only after worker termination, never underneath `session.run`. The existing
   timeout path leaves native sessions open rather than risking concurrent native access.
   Trie construction and CKDT parsing observe thread interruption and abort without
   publishing partial dictionaries; repeated shows reuse the versioned two-language memo.
   The owning InputCoordinator detaches its adapters at shutdown and rejects late warm-up,
   fallback, result and cursor callbacks. A running worker retains its own adapter until it
   returns; an idle adapter and its Java trie caches can be collected even if Android's
   back-navigation callback retains the destroyed IME. Keyboard2View does not retain the
   predictor. This bounds the heavy state held by retired services without clearing mutable
   trie caches concurrently with decoding (2026-09-10 heap-verified retention investigation).
5. **Decoder memo** keyed by (mapped layout, trie, beam width) — a beam-width change from
   settings swaps the memoized decoder on the next swipe, no engine rebuild or re-warm
   hook needed.
6. **Warm-up.** `warmUpAsync` front-loads session + trie + layout;
   `InputCoordinator.prewarmGeometricEngine()` (shared prewarm entry, called from
   `CleverKeysService.onStartInputView` — layout switches / rotation) routes to it when
   the router would pick CTC, so the first swipe decodes in warm-path time.

**Concurrency contract** (mirrors the geometric WP9-audit-M-2 shape, pinned by
`CoreImeHygieneDriftTest`): all engine-side state (session, layout/trie/decoder memos,
`ContractionManager`) is confined to the single background thread of a
`PredictionTaskRunner`. `decodeAsync` submits in the FOREGROUND slot (a new swipe cancels
the previous decode — last-swipe-wins — and any in-flight prewarm); `warmUpAsync` submits
in the BACKGROUND slot (supersedes an older prewarm, NEVER cancels a decode). Result
delivery is guarded by a monotonic decode generation (only the newest decode may post to
the main thread; re-checked on the main thread), and `performCtcSwipeTyping`'s callback
additionally applies the `isReplayInputStillCurrent` staleness guard so a late decode
cannot commit into a changed input field (audit M-2 parity).

**Output contract:** top-8 slate (`TOP_K = 8`; the bar renders ~5 and the pipeline
augments possessives), scores engine-relative softmax×1000 — never compared across
engines. Results feed the SAME single seam as the geometric engine:
`InputCoordinator.handlePredictionResults` → `SuggestionHandler.handleSwipePredictionResults`,
inheriting the password guard, possessive augmentation, shift/caps transform, and THE
commit engine. ML trace capture is tagged `SwipeMLData.ENGINE_CTC` + layout name so
exports stay separable per decoder (audit n-2 conventions).

### User swipe priority (2026-10-08)

Personal-dictionary words carry an optional per-word **swipe priority** (Normal / High /
Highest; `SwipePriority`, stored as `swipe_priority_<lang>` = `{word: 1|2}`, raised words only).
The engine turns it into a final-score bonus, separate from the 1..255 frequency, because a
user word already enters the lexicon at the cap (`CtcLexiconMerge`: stored 255 → 255).

- **Table.** `lexiconFor` builds `TrieMemo.priority`, a `CtcPriorityBonus` mapping decoded
  surface → bonus (`UserSwipePriorityBonus.ctcBySurface`). Surfaces are keyed the way the trie
  files the word: the a–z strip for EN_JSON, the projection for CKDT and script sources. Only
  current personal-dictionary words count (`SwipePriority.forUserWords`). On a surface
  collision the larger bonus wins.
- **Seam.** `CtcBeamDecoder.decode(…, priority)` adds the bonus to the FINAL score of complete
  words only, the same seam as `CtcLearnedPrior`. The prune key carries none, so the surviving
  beam is unchanged and a word the trace did not keep alive can never be pulled in.
  `CtcCandidate.priorityBonus` records the addition.
- **Levels.** High = `UserSwipePriorityBonus.CTC_HIGH` = 2.0 nats; Highest = `CTC_HIGHEST` =
  4.0 = `CtcPriorityBonus.MAX_BONUS` (clamp). Measured on the shipped stack: High makes `ad`/`wet`
  win every synthetic shape (deficits ≤ 1.62); only Highest covers `adb` (deficit up to 3.62).
  Collateral per level and per rival is in `docs/eval/2026-10-08-user-swipe-priority.md` §3.
- **Invariants kept.** Merged frequencies, `CtcLexiconMerge.ordinals` (the contraction real-word
  guard) and `PairingBaseFrequencies` are byte-identical with or without priorities. With
  nothing raised the table is `CtcPriorityBonus.NONE`, the decoder skips every lookup, and the
  memo version is the pre-feature one (`LexiconContentVersion` hashes the priority JSON only
  when non-empty).
- **Not applied** to tap prediction (eval note §5).
- **Frequency still counts.** The bonus is added on top of the calibrated frequency prior, so a
  word stored below 255 pays λ·ln of the ratio first: −1.37 nats at the legacy default 100
  (eval note §9). On the Seeker (2026-10-10), `adb` at 100 lost to `an` at Highest and ranked
  first once raised to 255. The Add/Edit dialog therefore lifts the frequency field to 255 when
  High/Highest is selected, and the Custom tab offers to raise words still at exactly 100
  (`UserWordFrequency.liftedForPriority`, `LegacyCustomWordFrequency`).
- **Freshness.** `UserLexiconInputs.read` reads the raw `custom_words_<lang>`,
  `disabled_words_<lang>` and `swipe_priority_<lang>` values that `LexiconContentVersion` hashes,
  so a frequency-only edit changes the memo version and the next decode rebuilds
  (`CustomWordEditLexiconInputTest`).

### Slate assembly: disabled words and secondary-list user words (2026-11-26)

Every decoded slate reaches the pipeline through `swipe/ctc/CtcSlateAssembly` (pure JVM). Each
trie build also builds `CtcUserWords` from the same inputs the merge consumed
(`CtcUserWords.of(userWordPairs, disabled, CtcLexiconMerge.baseFloor(basePairs))`): the excluded
set (disabled minus the user's own words, lowercased, Swiss-spelling folded), every user word's
stored 1..255 frequency, and the base floor a stored frequency is calibrated onto.

- **Disabled words (Note10+ r20, F3).** The merge drops a disabled word, but alias-key injection
  (`CtcContractionKeys.inject`) inserts every contraction key the trie lacks, so a disabled
  PAIRING key came back at the floor: `world` (→ `world's`) and `you` (→ `you're`, …) were still
  swipe alternates after being disabled. The finished display slate (after the canonical forms,
  the rescue and the contraction overlay) drops every word in the lexicon's excluded set. A
  secondary slate also drops the primary's excluded words, the tap rule
  (`WordPredictor.isSecondaryWordDisabled`); a primary slate ignores the secondary's. The
  possessive `world's` is a separate pairing entry and stays, as on tap.
- **A disabled base keeps its contraction (Saga r21, case 10).** The injection puts a disabled
  key back only at the FLOOR, so a disabled `well` fell out of the slate and took `we'll` with
  it (`ell | wl | el | will | …`). `swipe/DisabledPairedSurfaces` keeps a disabled paired key
  whose contraction is spelled on the same path (a non-possessive projection: `well`→`we'll`,
  `were`→`we're`, `ill`→`i'll`) in the trie at its own frequency, inserted before the injection;
  the filter removes the word and the variant keeps its slot (`we'll | wells | …`). A key whose
  only projection is a possessive (`teams`→`team's`) or whose contractions are other paths
  (`you`→`you're`, `world`→`world's` on `worlds`) stays at the floor, and `ContractionOverlay`'s
  `isExcludedBase` never splices a possessive beside a disabled base, so `team's` cannot
  inherit its rank one.
  Disabling `we'll` removes only `we'll`. Pinned by `DisabledPairedSurfacesTest`,
  `ContractionOverlayTest` and the real-encoder `CtcDisabledWordReplayTest`. The geometric
  engine still drops a disabled paired key with its contraction (TODO in
  `GeometricEngineAdapter.dictionaryFor`). The set is read per decode from
  `disabled_words_<lang>` (`UserLexiconInputs.read`, the key the tap path reads) and lives in the
  trie memo whose key hashes it, so nothing caches it past a change.
- **Secondary-list user words (Note10+ r20, F1).** `CtcRankMerger` gives primary rank N
  `1000/(N+1)` and secondary rank N `920/(N+1)`, so a user word in the SECONDARY list could never
  take rank one: `parcero` (added to the Spanish list under an English primary) lost every swipe
  to `parcel`, while a primary-list word won. A secondary display word that is a user word of its
  list now gets the score the primary list itself would give it —
  `ctc/len^γ + β·len + λ·ln f` with the PRIMARY preset, the stored frequency calibrated onto the
  primary scale (`UserWordFrequency.scaleOnto`) and its own swipe-priority bonus
  (`CtcSlateAssembly.primaryEquivalentScore`); both decodes read one emission matrix, so only the
  frequency term changes, as for `CtcSurfaceForms` alternates. That score is ranked against the
  primary slate: a primary beam word by its exact final score (not its rounded bar score, which
  shows 0 below 0.5 permille and once let a near-zero custom word jump every such alternate), a
  contraction variant or rescue fill by its bar score on the unrounded scale; the earned rank r
  gives `1000/(r+1)` and goes ahead of
  the primary word at rank r, never below the word's plain secondary slot. A joiner user word
  (`l'une`, `O'Brien`) has no beam candidate of its own spelling: it is placed from the decoded
  word the overlay shows it for (`CtcUserWords.joinerSurfaces`, the `UserJoinerPreference` table
  read backwards). A secondary user word that is also in the primary slate (in both custom lists)
  becomes one entry with the primary's spelling and language, at the better of its two positions,
  so the English possessive augment still applies; an ordinary word in both slates keeps the old
  rule (audit C, 2026-11-26). Ordinary secondary words keep the rank merge exactly. Pinned by
  `CtcSlateAssemblyTest` and, through the real
  encoder, `CtcSecondaryListReplayTest` (the placement equals the English list's own final score
  within 1e-6; `parcel`/`parade`/`pardon` traces still give the English list's top word).

### Per-language enablement

The shipped encoder is layout- and language-agnostic (it emits a–z posteriors from
geometry alone — the graph has no alphabet at all, see the architecture guide §1), so
enabling a language is a LEXICON + PRESET question, not a model one. The table
(`CtcLanguageSupport.SUPPORTED`) is the single source of truth; `presetFor` keys its λ off
the `LexiconSource` column.

| Language | Model evidence (alt-layout top-1, CleverKeys-ML `ctc/`) | λ evidence | Lexicon source | λ | tier |
|---|---|---|---|---|---|
| `en` | test-2400 89.31 (QWERTY family); dvorak 91.82 / dvorak-app 91.10 | fitted + test-validated | `dictionaries/en_enhanced.json` (134–255 byte scores) | **4.0** | test-validated |
| `fr` | azerty **84.53** | sweep tune-half winner, confirm 86.25 | `dictionaries/fr_enhanced.bin` (CKDT, `255 − rank`) | **2.0** | test-validated model, val-tier λ |
| `de` | qwertz **83.97** / german **81.30** | sweep tune-half winner, confirm 87.85 / **81.66** | `dictionaries/de_enhanced.bin` | **2.0** | test-validated model, val-tier λ |
| `es` | spanish **89.53** | sweep tune-half winner, confirm 89.33 | `dictionaries/es_enhanced.bin` | **2.0** | test-validated model, val-tier λ |
| `it`, `pt`, `sv` | **none — and none is possible today** | **scale-transferred, not swept** | `dictionaries/<lang>_enhanced.bin` | **2.0** | **`PROVISIONAL`** |
| any imported LATIN pack (`nl`, `id`, …) | **none, and none is possible in principle** | **scale-transferred, not swept** | `langpacks/<lang>/dictionary.bin` (CKDT, `255 − rank`), admitted by measurement — see below | **2.0** | **`PROVISIONAL` by construction** |

#### Why it/pt/sv are enabled without a bar (2026-08-18)

The honest position: **no swipe corpus exists for it/pt/sv**, so no per-language accuracy
bar can be produced and none is claimed. HuggingFace `futo-org/swipe.futo.org` config
`swipe-5` returns `num_rows_total = 0` for all three (and for `nl`), against en 47,364 /
fr 3,124 — verified 2026-08-16 via datasets-server `/filter`. Do not re-attempt that sweep
expecting to find data. Re-checked 2026-11-25 for Italian: `swipe-5` holds en 47,364 / de 5,207 /
fr 3,124 / es 2,029 / pl 1,019 / lt 52 rows and still no `it`; swipe-1–4 are English sentences;
no other Hugging Face dataset matches "swipe"/"swype"/"gesture typing" with Italian; the How We
Swipe corpus (OSF `sj67f`) is English only.

What DOES transfer is the **preset**, by the project's own stated principle: λ is calibrated
against the LEXICON'S FREQUENCY SCALE, not against the language. These three read the same
CKDT `.bin` scale as fr/de/es, where λ 2.0 won the tune half in 3 of 4 corpora and was
independently confirmed by a Cyrillic sweep around a different base preset. The encoder
itself never sees a language.

The alternative was **not** "wait for evidence" — it was geometric, which has no
per-language bar either and which CTC beat by 15–22 points on every language where both
were measured (test-2400: CTC 89.31 vs geometric 67.50). Declining to enable would have kept
these users on the measurably worse engine in the name of an evidence standard the fallback
does not meet. Enabling also fixed a real defect: geometric has no contraction-alias
injection, so after the neural engine's removal only 18 of 21,214 Italian alias keys were
reachable — `dell'acqua`, `un'altra` and `l'ago` could not be swiped at all.

**Consequence to respect:** anything measured on `it`/`pt`/`sv` is val-tier at best and
**may never be quoted beside en/fr/de/es's test-validated numbers**. Promote a language out
of `PROVISIONAL` only by adding its own bar, never by familiarity.
`CtcLanguageSupport.NEEDS_VALIDATION` is now empty, and is kept as a named concept because
the distinction it encodes — a bundled dictionary alone is not sufficient — is still the one
that matters when a NEW language is added.

> **Two corrections landed 2026-08-18, both from the CleverKeys-ML `MODELS_TABLE.md` audit.**
> (1) The alt-layout column previously carried **`sw2345`**'s figures (`MODELS_TABLE.md:139`):
> `sw2345` azerty 83.81 / qwertz 83.01 / german 80.64 / spanish 88.45, `sw2345` dvorak 89.87
> and dvorak-app 88.98. `sw2345` is a superseded Phase-J model that was *never decoded on
> test*, so none of those may stand for
> the shipped `phaseM_kd_fresh_w1_s1234_fp16w` (`MODELS_TABLE.md:113`). The error was
> conservative: every corrected value is higher. The campaign **bars** these clear are a
> third set again — azerty 83.60 / qwertz 82.50 / german 79.64 / spanish 88.28. Those six
> `sw2345` values are now banned from `src/main` and `src/test` by
> `CoreImeHygieneDriftTest`; in prose, cite them only while naming `sw2345` alongside.
> (2) German confirm-half read 81.57, which is the **λ 3.0** cell of
> `docs/eval/2026-08-15-ctc-per-language-lambda.md:43`; the shipped λ 2.0 value is **81.66**.
> Note that λ 3.0 beats λ 2.0 on the *confirm* half for de-qwertz and es-spanish. λ 2.0 is
> still correct: selection is made on the **tune** half (the ✔ marks) and confirm is reported,
> never selected on.
>
> All alt-layout numbers are the **`az26`** arm — 26 slots, what
> `CtcEngineAdapter.buildMappedLayout` built until 2026-10-25. The `full` arm (27 slots for dvorak/azerty/
> spanish, 29 for german) was measured and buys nothing: +0.05 / +0.10 / 0.00 / −0.23
> (`ctc/ALT_LAYOUT_EVAL.md:303-311`) — but that arm DISCARDED the extra columns. Since
> 2026-10-25 the app adds accented letter keys as alias slots and FOLDS their columns into the
> base letter, which does help on the german corpus (`docs/eval/2026-10-25-ctc-accent-keys.md`).

**Honest tier note on layouts, not languages.** Colemak specifically, and arbitrary user
XML generally, were **never benchmarked**. They are covered *by design* (key geometry is a
model input, plus the arbitrary-arrangement training augmentation) and the worst *measured*
layout is german at 81.30 against geometric's ~77 % top-1, so the expected-value case for
routing them to CTC is strong — but "Colemak ≥ geometric" is an inference, not a
measurement. Say it that way.

λ is selected by the lexicon's frequency SCALE, not by the language: `en_enhanced.json`'s
compressed 134–255 byte scores give `ln f ∈ [4.9, 5.54]`, while a CKDT `.bin` read at
`freq = max(1, 255 − rank)` spans `ln f ∈ [0, 5.54]` (~8× the log spread), so the same λ
weights frequency very differently. Measured in
`docs/eval/2026-08-15-ctc-per-language-lambda.md` (tune/confirm split over real FUTO human
traces on the app's own dictionaries): the English control is monotone increasing to λ 4.0
on both halves, while λ 4.0 is never a tune-half winner for a CKDT-scale corpus and costs
−1.5 to −3.2 pt on the confirm half. λ 2.0 also independently matches the earlier Cyrillic
sweep (CleverKeys-ML `PHASE_J.md` §6.9). **Everything else in `tunedV2` (γ 0.9, β 0.25,
α 0.0, γ_prune 0.25, β_prune 0.9882, beam 100) is language-invariant** —
`CtcScoringParams.presetFor(language, …)` varies λ and nothing else.

#### Contraction frequency tables (2026-11-25)

An alias key (`youre`, `detre`) enters the swipe trie at the injection floor, or, for a key the
lexicon already holds, at the lexicon's frequency of the apostrophe-free TOKEN. Both understate
how often the contraction is written. `dictionaries/contraction_frequencies_<lang>.json` gives a
key its own frequency on the lexicon scale; `CtcContractionKeys.inject` applies it (new key:
`max(floor, table)`; lexicon key: raised, never lowered). Only languages that passed a human-corpus
gate ship one:

| lang | keys | source | human-trace result (shipped decode) |
|---|---|---|---|
| `en` | 81 aliases (93 before the paired / one-hit drop, `29e8f45c`) | wordfreq zipf of the contraction through the lexicon's isotonic zipf→byte fit (`extract_apostrophe_words.py --en-alias-frequencies`) | FUTO swipe-1/2/3, 1,202 traces: they're 4 → 22 / 39, you're 17 → 23 / 66, I've 36 → 46 / 61, don't 179 → 186 / 200; your/there/were and the 4,000-trace sample unchanged (91.83) |
| `fr` | 5,406 elisions (11,148 before the two-token / paired / one-hit drop, `29e8f45c`) | Leipzig `fra-fr_web_2013_300K` counts, median-window calibrated (`build_elision_frequencies.py`) | FUTO azerty, 2,291 traces: top-1 84.17 → 85.55, top-3 95.32 → 95.73, 2 regressions / 22 improvements |
| `it` | none | — | gate failed (an in-band table changed nothing; the full mapping needs human Italian traces, which no corpus has) |

`en_enhanced.json` itself is NOT raised: `ContractionOverlay`'s real-word guard reads an alias key's
frequency ordinal there. Evidence: `docs/eval/2026-11-25-english-contraction-frequencies.md`,
`docs/eval/2026-11-25-elision-own-frequency.md`.

#### Imported language packs (2026-08-29) — the dynamic half of the table

Until this date `SUPPORTED` was the whole membership, so a user who imported `langpack-nl.zip`
got the geometric engine for a language CTC decodes perfectly well — not because anything was
measured, but because the table had no row. `CtcLanguageSupport.sourceFor` now consults the static
table FIRST and, on a miss, the installed packs: a pack whose vocabulary is a–z-typeable resolves
to `LexiconSource.CKDT_LANGPACK` like `ru` does, and everything downstream follows with no new
branch — the dispatcher, the prewarm, `presetFor`'s λ, `hasLexiconSource` and the settings card all
already resolve through `sourceFor`.

**The precedent is it/pt/sv above, unchanged.** The encoder never sees a language, and λ is
calibrated against the lexicon's frequency SCALE — an imported pack is the same CKDT v2 container
on the same `freq = max(1, 255 − rank)` scale as the bundled six, read by the same
`CkdtDictionaryReader`, so λ = 2.0 transfers for exactly the reason it transferred to Italian.
`CtcImportedPackSupportTest` asserts that equality rather than restating it.

**Order is load-bearing: the static row wins.** An imported `fr` pack must not displace the
bundled `fr_enhanced.bin` the tuned decode was validated on (the geometric engine does prefer the
pack; CTC deliberately does not). `en` is excluded outright — an en pack stores the inverted
`255 − rank` scale while en's λ = 4.0 was fitted on the JSON asset's compressed byte scores — and
so is every language with a `CtcScriptSupport` row, which needs its own encoder, trie and fixture
(HANDOFF rule 4). `ru` is unaffected: it reaches `CKDT_LANGPACK` through the static table.

**The gate is measured a–z projectability, not a manifest field.** `LanguagePackManifest` carries
no script (`code`, `name`, `version`, `author`, `wordCount`, `hasPrefixBoost`, plus the optional
model and attribution fields),
and it does not need to: the beam walks a trie over the 26 emission columns, so a word with no a–z
spelling is absent from the trie and **unswipeable**, which makes one measurement answer both "is
this Latin" and "can this be decoded". Applying `CtcAzProjection.project` to every
`scripts/dictionaries/langpack-*.zip` (2026-08-29, pinned by
`CtcImportedPackSupportTest.realLangpacksSplitCleanlyAcrossTheThreshold`):

| pack | words | a–z-projectable | top-1,000 by rank | verdict |
|---|---:|---:|---:|---|
| `nl` | 40,000 | **100.00 %** | 100.0 % | eligible |
| `id` | 28,637 | **100.00 %** | 100.0 % | eligible |
| `ms` | 25,861 | **100.00 %** | 100.0 % | eligible |
| `sw` | 20,000 | **100.00 %** | 100.0 % | eligible |
| `tl` | 27,922 | **100.00 %** | 100.0 % | eligible |
| `tr` | 40,000 | 73.34 % | 81.7 % | **rejected** |
| `ru` | 50,000 | 0.00 % | 0.0 % | rejected here (served by the SCRIPT path instead) |
| `el` | 39,860 | 0.00 % | 0.0 % | rejected here (served by the SCRIPT path instead) |

Turkish is why the check is load-bearing rather than ceremonial: **ı (U+0131) has no NFD
decomposition**, so a quarter of the vocabulary — and a sixth of the thousand most frequent words
(`nasıl`, `artık`, `mı`, `aynı`) — cannot be spelled on an a–z board at all. Those words ARE
typeable on the geometric engine, so routing Turkish to CTC would be a **regression on the most
common words in the language**, not a gap. Polish `ł`, Vietnamese `đ` and Icelandic `þ`/`ð` fail
the same way; the check does not need to know their names.

Thresholds: **0.98 of the whole lexicon and 0.99 of the top 1,000 by rank**, with a 1,000-word
floor. The two real outcomes sit at 1.00 and 0.73, so the thresholds live in a 25-point empty band
and are not fitted to the sample; the 2 % slack tolerates the stray homoglyph entry real word lists
carry (`langpack-en-opensubtitles-50k` holds 49 words spelled with a Greek omicron). The head check
is separate because a gap CONCENTRATED in common words is invisible to the overall ratio on a large
pack. The word floor is a POWER floor on the ratio — 20 words at 100 % is not evidence — and sits
20× below the smallest real pack.

**Where the work happens.** `swipe/ctc/CtcImportedPackSupport` is the pure policy plus a resolver
seam; `swipe/CtcInstalledPacks` is its impurity boundary — it finds the pack through
`LanguagePackManager`, measures it OFF the main thread, and caches the verdict in the single
preference `ctc_langpack_verdicts` keyed by the file's length+mtime (an `INTERNAL_KEYS` entry: a
per-device derived cache must never ride in a settings backup). An unmeasured pack answers **false**
and schedules the read, so the first swipe after an import may go to geometric and every later one
to CTC — the same fall-through contract the dead-session and missing-lexicon gates keep, never a
blocking dictionary parse on the swipe path. Measurement is also triggered at import time and at
language selection (the settings card), which is where a refusal can be explained to the user.

**Word LENGTH is deliberately not part of eligibility, because it was measured and is a
non-issue.** A word needing more than the 32 emission frames is silently unemittable — the second,
independent way a pack's vocabulary can be unreachable, and the one `memory/HANDOFF.md` lists as
never checked against a real pack lexicon. It is checked now: **zero** words over budget across all
five serveable packs, worst case Dutch `gemeenteraadsverkiezingen` at 27 of 32 frames. A threshold
on a quantity no real word list approaches would be machinery pretending to be a check;
`CtcImportedPackSupportTest` holds the measurement, and a red there is the evidence that the length
dimension needs its own gate.

**Reimport invalidates everything through one fingerprint.** `CtcImportedPackSupport.packFingerprint`
(length + mtime) keys both the eligibility verdict and `CtcEngineAdapter`'s trie content-hash, so a
replaced pack can neither be served by the previous file's trie nor admitted by its measurement.

**Evidence tier, stated exactly.** An imported-pack language is `PROVISIONAL` **by construction and
permanently** — the lexicon is a file the user brought, so there is no corpus, no bar, and no fixed
vocabulary to measure one against. **No accuracy number may ever be quoted for one.** What is
claimed is narrower and checkable: it decodes at the preset its lexicon's scale was fitted for, and
its vocabulary is a–z-typeable on the board being swiped. `CtcLanguageSupport.isProvisional` is the
API for this; testing `in PROVISIONAL` would silently report a dynamic language as validated.

#### Accent display (the CKDT duty)

The beam emits a–z surfaces and `CtcLexiconTrie` reconstructs a word from the root→node
path, so a CKDT lexicon has to be projected before it can be a trie, and the canonical
form has to survive somewhere. `CtcAzProjection`:

- **Projection** (`project`): NFD → drop combining marks → drop `'`/`’`/`-` → expand common
  fixed-head Latin letters (`ß→ss`, `œ→oe`, `æ→ae`, `ø→o`) → require a–z; otherwise
  the word is UNTYPEABLE and is DROPPED. The canonical form is retained for display. This
  expansion changed the evaluated vocabulary in the 1.6 remediation and requires a refreshed
  language evaluation before release; the earlier λ sweep used the pre-expansion vocabulary.
- **Display map**: stripped surface → canonical form, stored ONLY where they differ.
  `CtcEngineAdapter.applyCanonicalDisplay` rewrites the slate through it before the shared
  pipeline (`display[word] ?: word`), the same overlay shape as the contraction mapping and
  the same accent-recovery model the geometric engine uses (it returns CKDT canonical
  forms directly). Composition order is **accents first, contractions second** — contraction
  keys are a–z aliases, so they must see the a–z surface of anything the accent map did not
  rewrite.
- **Collisions**: several canonical words can share one a–z surface (`côte`/`cote`/`coté`).
  The HIGHEST-frequency canonical wins both the trie frequency and the display slot; ties keep
  insertion order (custom words first, then rank ascending). Every other form is kept in
  `Projected.alternates` (surface → forms, most frequent first; one entry per collision — 1,746
  fr, 412 de, 1,395 es; fr and es since the 2026-11-20 accent-misspelling drops, de since the
  2026-11-25 ß rebuild (402 between the two); 2,042 / 406 / 2,045 before 2026-11-20),
  and since 2026-11-18 `CtcSurfaceForms.expand` offers them: each
  alternate of a decoded surface is a candidate scored `final − λ·(node logFreq − its logFreq)`,
  i.e. as if it were its own trie word on the same path; the slate is re-sorted and cut to 8. The
  winner keeps its score and place, so top-1 never changes. Until then only the winner was
  reachable (`schön` under `schon`, `à` under `a`). The expansion runs on the beam's candidates
  inside `applyCanonicalDisplay`, BEFORE the softmax and the fuzzy rescue (the rescue now
  excludes beam surfaces and shows its matches through the display map), because a bare-surface
  alternate (`ware` under `wäre`) is indistinguishable from the winner's surface afterwards.
  The en JSON source has no projection and so no alternates. Joiner user words stay out of the
  alternates (the `UserJoinerPreference` overlay shows them). Replay on real FUTO swipe-5 traces
  (shipped encoder + CKDT preset, display-form targets; `scripts/ctc_collision_alternates_eval.py`):

  | corpus | rows | t1 before → after | t3 before → after | t8 before → after | targets that were unreachable losers: t3 after |
  |---|---:|---|---|---|---|
  | german (de) | 2,199 | 83.72 → 83.72 | 93.68 → 93.86 | 96.18 → 96.41 | 6 of 8 |
  | qwertz (de) | 1,187 | 84.92 → 84.92 | 94.10 → 94.19 | 96.97 → 97.05 | 2 of 2 |
  | spanish (es) | 1,757 | 89.19 → 89.19 | 94.99 → 95.96 | 96.70 → 97.84 | 21 of 22 |
  | azerty (fr) | 2,053 | 84.36 → 84.36 | 94.06 → 95.32 | 96.44 → 98.20 | 33 of 39 |

  Top-3 traces fixed/broken: de 6/2, qwertz 2/1, es 21/4, fr 33/7. The broken ones are winners
  pushed from slot 3 to 4 by an alternate of a higher candidate (`altar` behind `älter`). One
  pass, no held-out split, nothing tuned.
  Heap: the alternates map retains ~363 KiB for fr, ~74 KiB for de, ~369 KiB for es (HotSpot,
  used-heap delta after GC with the map dropped; the trie itself is ~19 MB).
  The alternates surfaced the dictionaries' unaccented web spellings: a swipe offered `francais`
  beside `français` (caught by the full instrumented run of 2026-11-20). Those spellings left the
  fr/es/pt/de dictionaries the same day (Italian on 2026-11-19);
  `docs/eval/2026-11-20-accent-spellings.md`, `AccentSpellingDriftTest`.
- Measured on the shipped dictionaries (pinned by `CtcCkdtLexiconTest`, matching the sweep
  harness's numbers). The pinned rows are the three that had a sweep; `it`/`pt`/`sv` read
  the same projection through the same code path but have no pinned counts:

| Language | records | untypeable | trie words | accent-strip collisions |
|---|---:|---:|---:|---:|
| `fr` | 40,000 | 0 | 38,254 | 1,746 |
| `de` | 40,000 | 0 | 39,588 | 412 |
| `es` | 50,000 | 0 | 48,605 | 1,395 |

(fr and es: 2026-11-20, after the accent-misspelling drops; before: fr 37,958 / 2,042, de 39,594 / 406,
es 47,955 / 2,045. de: 2026-11-25, after the German dictionary was rebuilt with ß (`159be829`),
which made real pairs share a surface (`maße`/`masse`, `große`/`größe`); 39,598 / 402 between
the two. Pinned by `CtcCkdtLexiconTest` and `CtcMultiLanguageInstrumentedTest.SHAPES`.)

Contractions: the CKDT dictionaries contain ZERO apostrophe words (fr "jai"/"cest", de
"dor"), exactly like `en_enhanced.json`, so `ContractionOverlay` runs for the active
language with ONLY `contractions_<lang>.json` loaded — the same
`ContractionManager.loadSwipeDisplayMappings` call `GeometricEngineAdapter` makes, so both
engines display identically. The bundled ENGLISH base is loaded for English only (see
"Fixed 2026-08-16: contractions are scoped to the ACTIVE decode language").

### Shipped model + preset

- Asset `src/main/assets/models/ctc_swipe_encoder.onnx` — 2.91 MB (3,052,318 B, sha256
  `84718e6ebc8020176f27b9668e50922a765c96838307b640a8db9ab0549e88e5`) fp16-weight CTC
  emission encoder, trained from scratch by the CleverKeys project (CleverKeys-ML `ctc/`,
  Phases E→M, `phaseM_kd_fresh_w1_s1234_fp16w`) on MIT-licensed corpora (FUTO
  swipe.futo.org + How-We-Swipe; no FUTO weights or model outputs — see repo `NOTICE`).
  Run via `OnnxCtcEmissionModel` (emission slice per `CtcEmissions.sliceFromHead`).
  **It is the only ONNX in the APK** — true again since 2026-09-10, see below.
- **Script encoders ship in their language packs, not the APK** (2026-09-10). The six
  589,406-byte generation-4 graphs left `src/main/assets/models/` and travel as the
  `model.onnx` member of `langpack-{ru,el,uk,bg,mk,he}.zip`. Every one of those languages
  is `CKDT_LANGPACK`-sourced, so it cannot build a trie — and therefore cannot decode —
  without its pack; shipping the graph in the APK put **3,139,138 B (2.99 MiB) deflated**
  into every split for users who could never reach it.

  The bytes are user-supplied once they arrive in a pack, so the load path pins them:
  `CtcScriptSupport.ScriptWiring.modelSha256` records each artifact's sha256, and
  `CtcPackModel.verifiedPackModel` hands ORT the pack's bytes **only** on byte-identity
  with that pin. ORT therefore parses exactly what it parsed before the move — the change
  adds no attack surface. Anything else (no pin, no pack, wrong hash, over the 8 MiB cap)
  reports model-ABSENT, which the existing dispatch gates answer by falling through to the
  geometric engine. The importer separately checks the pack against its own manifest
  (`"model": {"file", "sha256"}`), which is an integrity check on the download and nothing
  more — a pack's manifest is written by whoever wrote the pack.

  Consequence worth stating: a NEW script model is an app change (a new pin) as well as a
  pack change. That is deliberate. This is byte-identity with a reviewed artifact, not a
  signature scheme, and it cannot bless a model the app has never seen.
- Ship preset `CtcScoringParams.tunedV2`: γ=0.9, λ=4.0, β=0.25, α=0.0, γ_prune=0.25,
  β_prune=0.9882; beam width default 100 (`Defaults.CTC_BEAM_WIDTH`), adapter topK=8.
  Fitted offline on the app-trie footing; the published-preset control measured −2.3 pt
  top-1, which is why the scoring constants are not user-exposed. The adapter builds its
  decoder through `CtcScoringParams.presetFor(language, …)`, which is `tunedV2` with λ
  swapped for the language's lexicon scale (λ=2.0 for the CKDT-scale six).
- Validation (test-2400, seed-mean, **English**): **89.31 / 93.79 / 94.50** top-1/3/5
  (≤3-char 93.70, 4+ 87.05) — above FUTO's own decoder ceiling (84.83) and the removed
  neural engine (74.62) on every stratum; equal-footing McNemar 3/3 seeds p<5e-4. Evidence:
  `CleverKeys-ML/ctc/UNSEALING_4.md`; app-side cross-reference
  `docs/eval/2026-07-24-test2400-head2head.md` (addendum). **Do not quote these numbers
  without the footings and the two limitations that travel with them** — both are spelled
  out in "Evidence tier of the shipped model" immediately below — and never as a figure for
  a `PROVISIONAL` language.

### Evidence tier of the shipped model — quote it with its limitations

The fourth and **final** unsealing of the sealed `test-2400` split
(`CleverKeys-ML/ctc/UNSEALING_4.md`, pre-registered and pushed at `b91f179` *before* any
decode; six decodes, one per (config, seed), no retries; ledger 3 → 4, **there is no
fifth**) put this model on both footings:

| footing | seed-mean t1/t3/t5/≤3/4+ | bar | Δ |
|---|---|---|---|
| **A** — AOSP STRIP 146,964 at benchmark preset E1 | 88.931 / 92.681 / 93.361 / 92.597 / 87.045 | FUTO published `84.83/91.04/92.08/89.57/82.40` | +4.10 / +1.64 / +1.28 / +3.03 / +4.64 |
| **B** — the SHIPPING footing: `en_enhanced` STRIP trie 98,081 at the app preset `0.9/4.0/0.25/0.25/0.9882` | **89.306 / 93.792 / 94.500 / 93.701 / 87.045** | trie-matched `84.92/91.54/92.96/89.57/82.52` | +4.39 / +2.25 / +1.54 / +4.13 / +4.53 |
| **equal footing** (both engines val-tuned, same rows/trie/beam/OOV rule) | same as A | `87.12/92.29/92.96/89.94/85.68` | +1.81 / +0.39 / +0.40 / +2.66 / +1.36 |

All five clear on the seed-mean **and on every individual seed** on all three, worst-seed
top-5 margin **+1.50** on the shipping footing. Exact paired two-sided McNemar on top-1
against FUTO's val-tuned per-row output resolved **3 of 3 seeds at p < 5e-4** (+45/+46/+39
rows) → the model is **TEST-VALIDATED** and holds a **qualified equal-footing win** — the
registered ceiling on that claim, *not* a general superiority claim.

**Two limitations travel with those numbers and must not be dropped when quoting them:**

1. **The equal-footing lead is bought entirely on the HWS corpus half.** Per-source top-1:
   FUTO's val-tuned engine **beats us by +0.38 on its own corpus half** (95.89 vs 95.51);
   our +1.81 aggregate comes from the HWS half (+4.05). What is demonstrated is better
   *coverage across two corpora*, not better decoding per se (`UNSEALING_4.md` §8.4).
2. **ch 192 keeps top-5 by 0.14** (93.50 vs our 93.361 on config A) — it is the one metric,
   of the five, on which an earlier model stays ahead, at 6.14 MB against our 2.91 MB.

Further caveats that travel with every test-2400 number: T3 contributor contamination, the
dedup defect, the ~12–14 pt FUTO/HWS internal spread, and the preset asymmetry on
published-bar comparisons (ours tuned, FUTO's published). The fp16w artifact that actually
ships was **not itself decoded** — fp32 was; fp16w ≡ fp32 to 0.00 on all five metrics at the
app footing on val (§2.2 of `UNSEALING_4.md`), so the numbers carry by measurement, not
assumption.

**Preset provenance (a disclosed gap, not a fitted result):** `0.9/4.0/0.25/0.25/0.9882`
was fitted on `resbn80g` and has **never been swept for this model family** on the app
trie. Config B validates it on the sealed split at that preset; it is not this model's own
optimum, which was never sought. The λ term is the one constant since re-fitted per lexicon
scale — see "Per-language enablement" above and `CtcScoringParams.presetFor`.

### The fixture-and-preset rule (why three things move together)

`MODEL_COMPARISON.md` §5.1: the shipped ONNX, the runtime preset, and the golden fixture
**always move together**. The fixture records its own `source_onnx_sha256` and `preset`;
shipping the model at one preset and the fixture at another makes the parity gate assert
against a configuration nothing runs. Current triple:

**There are two triples since 2026-08-29** — one per shipped encoder — and each is a ROW in the
same test, never a second mechanism.

| corner | Latin (en/fr/de/es/it/pt/sv) | ru |
|---|---|---|
| model | APK asset `models/ctc_swipe_encoder.onnx`, sha256 `84718e6ebc8020176f27b9668e50922a765c96838307b640a8db9ab0549e88e5` | `langpack-ru.zip!model.onnx` = `ru_synth_v3_ch80_fp16w.onnx`, sha256 `8fffa75c722eb61e9e8c80d919fbca3e73eb698ebe3e3909cb766b3b8489962c` (589,406 B), pinned in `CtcScriptSupport` |
| fixture (both copies) | `ctc/ctc_golden.json`, byte-identical, sha256 `2a449c4f2de19505131b396655ae01d3e3c325e40249446ff6e7a40c2b27559c` (= ML `artifacts/phaseM_kd_fresh_w1_fp16w_golden.json`, regenerated 2026-08-14 at the **ship** preset — the first cut was generated at E1 and is superseded, `PHASE_M.md` §11.1) | `ctc/ru_synth_v3_ch80_fp16w_golden.json`, byte-identical, sha256 `8951d7a3f725e54df735804ae981ba96038f8f6a5609edf52a56f699914982d3` (159,778 B, ARC-060 geometry, ML `8778fef`) |
| runtime preset | `CtcScoringParams.tunedV2()` = `0.9 / 4.0 / 0.25 / 0.25 / 0.9882`, beam 100, top-4 — the en-scale λ, which is what the fixture's `en_enhanced` trie is on | `CtcScoringParams.tunedRuCkdt()` = `1.05 / 2.0 / 0.2 / 0.3734 / 0.9882`, beam 100, top-4 — the CKDT-scale λ on the E1 footing |

All corners of every row are pinned by
`CtcParityTest.fixture_model_and_shipPreset_travelTogether` (pure JVM, no device: hashes each
asset, compares each fixture's preset term-by-term against what **`presetFor` returns for that
language** — not against a named constant, so the check is "the fixture matches what the
DISPATCHER will select" — asserts every beam case decodes at that preset, and pins each
fixture's two copies byte-identical). `everyRoutedScriptHasAParityRow` ties the script table to
this gate, so a script cannot reach `ROUTED` without appearing here. Since 2026-09-10 a script
row hashes its encoder out of `scripts/dictionaries/langpack-<code>.zip` rather than out of
`src/main/assets/` — the assertion is unchanged, only its source moved — and additionally
checks that `CtcScriptSupport`'s pin names those same bytes, since a pin naming anything else
would make the pack unloadable. The device half — "the artifact actually *produces* those
emissions through ORT" — is `CtcEmissionModelParityTest`, likewise row-driven; it now stages the
REAL pack into the test APK, runs the shipping importer over it, and takes the bytes back
through `CtcPackModel.verifiedPackModel`, so the importer, the manifest check and the pinned-sha
gate are all exercised on the way to running the graph. All six script graphs are 589,406 B and
byte-size-identical to each other, so nothing but a hash can tell a Russian encoder from a Greek
one.

**Former gap (audit HIGH-4), closed:** when this was written no workflow ran the instrumented
suite. `.github/workflows/instrumented-full.yml` now runs `src/androidTest` on GitHub-hosted
emulators, so the behavioural half is no longer device-only.
The artifact-path half of that gap is closed — each row derives its source from the app's own
tables (`CtcEngineAdapter.modelAssetFor` for the Latin asset, the language pack for a script
row), so a rename breaks the test rather than slipping past it — and the ship `beamWidth` is
pinned against `Defaults.CTC_BEAM_WIDTH`. The fixtures'
own beam width (32 over a 7-word lexicon) is still not compared to the ship width, deliberately:
the fixtures are narrow so they are cheap to generate.

The decoy this guards against is real: the superseded `resbn192i_s1234_fp16w` is
**byte-size-identical** to the ship artifact at 3,052,318 B but hashes `d55624cc…`, so a
wrong-artifact swap survives every eyeball check and only a hash catches it.

### Settings surface

| Control | Key | Default | Range | Where |
|---|---|---|---|---|
| Prediction Engine dropdown (CTC / Geometric) | `swipe_engine_mode` | **`"ctc"`** | 2 values, case-canonicalized at read; any unrecognised stored value (incl. the removed `"neural"`/`"hybrid"`) resolves to `ctc` | `ui/settings/sections/SwipeTypingSection.kt` |
| CTC Beam Width slider | `ctc_beam_width` | 100 | 10–300 (clamped at load AND per decode) | `CtcSettingsActivity.kt` |

- `CtcSettingsActivity` ("Full CTC Settings" button, hidden only under `geometric` mode)
  exposes exactly ONE knob — commit-phase beam width — plus "Reset to Validated Default".
  The adapter re-reads `Config.globalConfig().ctc_beam_width` per decode, so changes apply
  on the next swipe.
- "Full Geometric Settings" is always visible: geometric mode uses it everywhere, and `ctc`
  mode uses it for every language and layout CTC does not serve.
- **The fallback card** (`swipe_engine_fallback_title/desc`) appears under the dropdown when
  `ctc` is selected but the primary language is not served. Since 2026-08-29 it lists
  `SUPPORTED.keys` **plus the imported packs this device actually serves** — listing the table
  alone would tell a Dutch user with an eligible pack that CTC does not serve Dutch while CTC is
  serving it — and, when the user's OWN imported pack was refused, it adds the measured reason
  (`swipe_engine_pack_not_typeable`, with the percentage) instead of the useless "CTC has no
  dictionary for TR" while a Turkish pack sits installed. The measurement runs there, on
  `Dispatchers.IO`, keyed on the primary language: selection time is where the user made the
  choice and the only place a refusal can be explained. The three strings (`swipe_engine_pack_not_typeable`,
  `swipe_engine_pack_head_not_typeable`, `swipe_engine_pack_unusable`) are translated in every
  shipped locale.
- **Bound layouts** (Saga r32, 2026-11-29): the card judges each configured layout in the
  language it is typed in — its Layout Manager binding, else the primary — exactly as the swipe
  path does (`InputCoordinator.performCtcSwipeTyping` reads the dictionary's current language,
  which a binding sets). `SwipeEngineFallback.diagnoseBoards` takes the layouts with their
  bindings read from the STORED preference (`LayoutsPreference.loadLayoutsWithBindings`, re-read
  when the bindings change on resume). It used to measure every board against the primary's
  alphabet, so a ЙЦУКЕН board bound to Russian under an English primary read "CTC needs primary
  keys for a, b, c …" while CTC served it. A layout bound to a language CTC does not serve gets
  the language line for that language; the primary's line shows only while some layout follows
  the primary. Pinned by `SwipeEngineFallbackBoundLayoutTest` (mock tier, shipped boards).
- Settings search: "CTC Settings" entry (keywords ctc/futo/swipe engine/beam/trie) is
  deliberately UNGATED by the current engine mode — gating made "ctc" unfindable exactly
  when the user is setting swipe up (`activities/SettingsActivity.kt`).
- Backup & restore: `ctc_beam_width` is in `SETTINGS_DEFAULTS`
  (`backup/SettingsDefaults.kt`); `swipe_engine_mode` diffs case-insensitively at import
  (`SettingsImportPlanBuilder`, audit L1). Reset presets restore `ctc_beam_width` but
  deliberately leave `swipe_engine_mode` alone (engine choice, like the geo knobs'
  precedent, is not a "tuning" preset member — `SettingsResetPresets.kt`).
- Import validation (audit MEDIUM-6, fixed `716f7be9`): validation was pointed at the
  DELETED engine's `neural_beam_width` while `ctc_beam_width` and `swipe_engine_mode` fell
  through to `else -> true`. Now `ctc_beam_width` is bounds-checked 10..300 (mirroring the
  adapter's own `coerceIn`, so a hand-edited backup is rejected visibly rather than
  silently clamped) and `swipe_engine_mode` is checked non-empty only — deliberately
  lenient, because `fromPref` maps any legacy value onto `ctc` and a strict check would
  block importing an otherwise-valid v1.5.x backup. The `neural_*` keys now live in
  `DEPRECATED_KEYS`.

### Test inventory (as wired)

Pure JVM (`runPureTests`; registered + drift-checked by `TestRunnerListDriftTest`). Case
counts are `@Test` counts at 2026-08-19 and move with the suites:

| Suite | Cases | What it pins |
|---|---|---|
| `swipe/ctc/CtcParityTest` | 4 | Golden parity vs the Python port, **once per shipped encoder** (en + ru): featurizer tensor bit-identical; beam top-k words identical, scores within 1e-4. Plus `fixture_model_and_shipPreset_travelTogether` — the device-free half of the fixture-and-preset rule above (asset sha256 vs the fixture's `source_onnx_sha256`, fixture preset vs `presetFor(language)` term-by-term, every beam case at that preset, both fixture copies byte-identical) — and `everyRoutedScriptHasAParityRow` |
| `swipe/ctc/CtcModuleTest` | 14 | Emissions slice, trie loaders, preset constants, featurizer branches, beam behavior, facade seam |
| `swipe/ctc/CtcLexiconMergeTest` | 10 | Merge policy: custom-first, 1..255 clamp, custom-overrides-disabled, case-folded dedupe, ordinals |
| `swipe/ctc/CtcPriorityBonusTest` | 4 | User swipe priority seam: empty priority is byte-identical, exact final-score addition, never pulls in a pruned word, clamp |
| `swipe/UserSwipePriorityBonusTest` | 9 | Level table, surface keying (strip / joiner / CKDT projection), geometric table, memo version, adapter wiring, tap untouched |
| `swipe/UserSwipePriorityReplayTest` | 3 | Shipped-stack level sweep + pins: `ad`/`wet` win at High, `adb` at Highest, `somethings` at Normal; zero bonus is identical |
| `swipe/CustomWordEditLexiconInputTest` | 3 | Dictionary Manager Edit/raise writers → CTC lexicon inputs: a frequency-only edit changes the memo version and the next build carries 255 with the priority unchanged |
| `swipe/ctc/CtcSlateAssemblyTest` | 17 | Slate assembly (2026-11-26): a secondary-list user word placed at the primary list's own score (stored frequency calibrated, priority carried, never demoted, never above alternates whose bar score rounds to 0, joiner words through the overlay's table, a word in both lists keeps the primary label), ordinary secondary words byte-identical to the rank merge, disabled words dropped per language with the tap path's primary-over-secondary rule, the shared softmax scale |
| `swipe/CtcSecondaryListReplayTest` | 4 | The same through the real encoder and the shipped en/es lexicons: `parcero` (Spanish list) wins its own trace under an English primary, its placement equals the English list's final score, English traces keep the English list's top word; a disabled `world` (re-injected as a pairing key) is offered by no slate while `world's` stays |
| `swipe/CtcSlateAssemblyWiringTest` | 3 | Source scan: the adapter builds `CtcUserWords` from the merge's own inputs, routes both slates through the assembly and shares its softmax |
| `swipe/ctc/CtcContractionDisplayTest` | 7 | Alias→apostrophe display over the real merged-lexicon ordinals (H1) |
| `swipe/ctc/CtcContractionKeysTest` | 7 | Alias-key injection: injectability over the trie alphabet, the MIN_FREQ floor, native-key skip |
| `swipe/ctc/CtcLanguagePresetTest` | 23 | `presetFor` λ-by-lexicon-scale (en 4.0 / the CKDT six 2.0 / unknown→en) and the SCRIPT footing (`tunedRuCkdt` verbatim for every `CtcScriptSupport` row), language-invariance of every other Latin constant, the `CtcLanguageSupport` table (the eight-language supported set, the `PROVISIONAL` three, the `VAL_ONLY` one, the empty `NEEDS_VALIDATION`, asset **and langpack** paths — exactly one resolution per language — and normalization) |
| `swipe/ctc/CtcScriptSupportTest` | 13 | The per-script table: codepoint-sorted alphabets pinned against each shipped fixture's `layout.letters` character for character (a permutation is silent), rule 4's all-three check for ROUTED rows, a stated gap for every unrouted one, the two-table agreement with `CtcLanguageSupport`, the routable-script set, layout existence, and the 32-frame budget constants |
| `swipe/ctc/CtcScriptProjectionTest` | 15 | PHASE_O §3.4 one rule at a time: ru/bg/mk folds with NO NFD (asserted via the premise that `й` really does decompose), el mark-strip + word-final sigma in that order with medial `σσ` preserved, uk's ї/ґ rejection, he niqqud with final forms kept, shared joiners/case/collision rules, and that the Latin projection is unchanged by the shared loop |
| `swipe/ctc/CtcImportedPackSupportTest` | 24 | The DYNAMIC half of membership: lookup order (an imported `fr`/`en` pack never displaces a bundled source), the scripted-language refusal, the λ-by-scale precedent asserted as an equality against `fr`, the projectability thresholds on synthetic boundaries AND on every real `scripts/dictionaries/langpack-*.zip` (nl/id/ms/sw/tl 100 %, tr 73 %, ru/el 0 %), verdict-cache round-trip and malformed-line tolerance, the reimport fingerprint, and the two gates composing (same board → CTC with the pack, geometric without) |
| `swipe/ctc/CtcCkdtLexiconTest` | 19 | The a–z projection policy (folding, fixed-head expansions, joiners) + the REAL bundled fr/de/es dictionaries: record/untypeable/word/collision counts, the `255 − rank` scale, canonical display, deterministic collisions, and trie totality |
| `swipe/ContractionOverlayTest` | 12 | The shared pure overlay decision matrix (geometric + ctc twin duty) |
| `swipe/SwipeEngineRouterTest` | 10 | Routing table incl. `Mode.CTC` rows + `fromPref` canonicalization |
| `SuggestionProvenanceTest` | 12 | `forRoutedEngine` totality + origin labels (M2) |
| `ml/SwipeMLDataProvenanceTest` | 5 | `ENGINE_CTC`/layout tagging of ML captures (n-2) |
| `CoreImeHygieneDriftTest` | 19 (class total) | Source-scan pins incl. the CTC twins of the geometric pins: prewarm stays BACKGROUND slot, decode stays FOREGROUND, staleness guard present, M1 fallthrough present (via `supportsLanguage`, same predicate in dispatch and prewarm), trie+decoder memos keyed by language, both display overlays applied in order, and the `sw2345` number ban |
| `backup/SettingsImportPlanBuilderTest` | 34 | Incl. `swipe_engine_mode` case-insensitive diff cases |

Instrumented (ew-cli, Pixel7/API34 — all green on-device 2026-08-08; the full sweep at
2026-08-18 was 1395 tests / 0 failures):

| Suite | Cases | What it gates |
|---|---|---|
| `swipe/CtcEmissionModelParityTest` | 3 | EVERY shipped ONNX asset's on-device emissions/decodes match its own golden fixture (en + ru rows), plus a sha256 check on the PACKAGED asset — the only gate that actually executes the graphs, so a fixture with a fresh header and stale emission matrices is caught here and nowhere else |
| `swipe/CtcLatencyGateTest` | 1 | Production-path decode budget: median < 150 ms / p90 < 250 ms (ModelLoader+XNNPACK, real `trieFor("en")` merge path — en is the largest bundled lexicon at 98k words vs fr/de 40k and es 50k — `presetFor("en")` beam 100 topK 8, worst-case golden trace) |
| `swipe/ctc/CtcOnnxLatencyBenchmarkTest` | 2 | Loose-bound measurement harness (informational, not the gate) |
| `swipe/CtcImportedPackInstrumentedTest` | 4 | The imported-pack path end to end on a device: build a real CKDT v2 pack for the unassigned code `zz`, import it through the shipping `LanguagePackManager`, and check the file lands where the pure table says, that `CtcInstalledPacks` measures it out of the real `filesDir`, that the verdict reaches the STATIC `CtcEngineAdapter.supportsLanguage` gate the dispatcher consults, that the production merge path really builds a trie from it, and that deleting the pack unserves the language in the same process. Also the reimport case (an eligible pack replaced by an unswipeable one must be re-measured) and — new coverage, not a CTC concern — `ContractionCollisionScanner`'s PACK branch, whose precondition had never been reachable on an emulator because no emulator has ever had a pack installed |

> **Latency measurements are trustworthy again as of `716f7be9`** (audit MEDIUM-2). Three
> `settle = true` `MemoryProbe` marks used to sit on the CTC decode thread and added
> ~720 ms to the first decode of any `LOCAL_BUILD=true` build — i.e. every instrumented
> latency measurement taken before that commit is inflated and must not be quoted. The
> marks are now unsettled (`CtcEngineAdapter.kt`, `lexiconFor`/`trieFor`): a settled mark
> costs two forced GCs plus 2×120 ms, which is not a price a decode-path probe may charge.

Remaining manual QA (`APP_INTEGRATION_PLAN.md` §4.5, none of it automatable): first-swipe warm-up feel, long-word
feel, the non-Latin geometric hedge, the unsupported-language geometric fallthrough,
don't/I'm display, the provenance label, thermals — plus, per language, an accented commit
(fr "café", de "über", es "niño"), a language SWITCH mid-session (the next swipe must decode
against the new language's trie/λ, not the previous one's), a first-swipe warm-up on a
non-en layout, and an **Italian** swipe (it moved neural→geometric→CTC inside one day and
nobody has swiped it since). Tag only on explicit user go. See `memory/todo.md`.

---

## Feature Overview

### Summary
A swipe-decode engine in the pattern of `swipe/geometric/`: a **non-autoregressive
CTC trie-beam decoder** that consumes per-frame log-emissions from a CTC-emission encoder
and returns a scored candidate slate. The decode strategy (featurizer + trie + Viterbi CTC
beam) is pure JVM and fully implemented + tested here; the emissions come from the
CleverKeys-trained ONNX encoder above (the model was the last-landed piece — it was the
sole blocker during the design phase).

### Motivation
The measured levers (study §5a, plan "Framing"):
- FUTO's decisive **structural** advantage is CTC's one-NN-call decode: the beam is pure
  CPU, so FUTO affords beam 300 vs the removed neural engine's autoregressive beam 6
  (study §6 item 1). This was the source of its long-word advantage (4+ chars: 77.6% vs
  our 69.3%, study §5b).
- The single measured **accuracy** lever is the per-layout refinement head (`magic_macaw`):
  **+5.88 pt top-1** (study §5a). The beam algorithm itself was ≈neutral. (Outcome: the
  CleverKeys-trained encoder beat all bars WITHOUT a refinement head — it ships alone.)
- Head-to-head against FUTO's engines was **stratified, not dominated**, so the product
  posture shipped as a *complement behind a router* rather than an assumed replacement
  (plan Key open decision 3, O7). (Outcome: the trained encoder led every stratum, the
  router posture shipped anyway, and on 2026-08-18 the router's default moved to `ctc` when
  the neural engine was deleted. The router itself — and the geometric hedge behind it —
  remains, because it is what serves every script that is not wired — which since 2026-09-03
  means everything beyond the six routed table scripts: the kk/sr/hy/ka long tail, Turkish
  (decided permanent tap+geometric), and any user layout whose script has no model.)

---

## Requirements

### Functional Requirements
- **FR-1** Decode a `[frames][K+1]` log-emission matrix + a lexicon trie into a top-k word
  slate via FUTO's single-stream Viterbi trie CTC beam (3 transitions/frame:
  blank / advance-to-child / repeat-char; MAX-merge dedup; length-aware pruning; final
  `ctc/L^gamma + beta*L + lambda*logFreq`). — **DONE** (`CtcBeamDecoder`).
- **FR-2** Featurize a normalized touch path into the encoder's `[2,64]` tensor via FUTO's
  two-stage resample (60 Hz linspace `round(dur/16.667)+1` → fixed-64, index-uniform,
  clamp [0,1]) + build the layout key-center/mask tensors, honoring the 4/3 vertical aspect
  contract. — **DONE** (`CtcFeaturizer`). Note: the shipped model's runtime frame is the
  letter-box normalization done in `CtcEngineAdapter` (As-Built §1), not the 4/3 helper.
- **FR-3** Provide a lexicon trie over the active alphabet with per-word AOSP-scale
  (1..255) log-frequency and the `ITrie` accessors the beam needs, plus loaders that either
  skip or a-z-strip out-of-alphabet words. — **DONE** (`CtcLexiconTrie`).
- **FR-4** Expose a facade (`CtcSwipeDecoder`) that wires featurizer → emission model →
  beam in the one call shape the `ctc` engine mode invokes. — **DONE**.
- **FR-5** Obtain per-frame emissions from a CTC-emission encoder (+ optional refinement
  head). — **DONE (2026-08-08)**: `OnnxCtcEmissionModel` over the shipped
  `models/ctc_swipe_encoder.onnx` (refinement head not needed — the trained encoder beats
  all bars without it).
- **FR-6** Slot a `ctc` value into `swipe_engine_mode` so the selector routes qualifying
  swipes to this engine. — **DONE (2026-08-08)**: `Mode.CTC`/`Engine.CTC` wired end-to-end
  (router → `CtcEngineAdapter` → the unified suggestion pipeline). Shipped opt-in;
  **promoted to the DEFAULT on 2026-08-18** when the neural engine was deleted.

### Non-Functional Requirements
- **NFR-1 (purity)** The core never touches Android or SharedPreferences — pure JVM,
  testable via `runPureTests` (matches `swipe/geometric/` NFR-3).
- **NFR-2 (parity)** Beam math runs in `Double`; emission values are read as `Float`
  (float32) then widened — mirroring the Python port so golden top-k words match exactly
  and scores match within libm tolerance.
- **NFR-3 (determinism)** Insertion-ordered dedup + stable descending prune sort reproduce
  the port's tie handling; decode is deterministic for a given input.
- **NFR-4 (frequency scale)** Log-frequency stays on the AOSP 1..255 log scale end-to-end
  (study H5); normalized `[0,1]` frequency would make `lambda` ~2 orders of magnitude too
  weak. This is also why the runtime en lexicon is pinned to the bundled `en_enhanced.json`
  (langpack CKDT stores an inverted scale — As-Built "Lexicon").

---

## Technical Design

### Architecture / Module skeleton
```
src/main/kotlin/tribixbite/cleverkeys/swipe/ctc/
├── CtcScoringParams.kt   # scoring presets (tunedV2 SHIP preset + presetFor + design-era presets)
├── CtcLanguageSupport.kt # THE served-language table: code → lexicon source, PROVISIONAL set
├── CtcEmissions.kt       # [frames][K+1] log-emission value type + sliceFromHead()
├── CtcLayout.kt          # alphabet (emission-column order) + key centers
├── CtcLexiconTrie.kt     # trie + ITrie-style nodes + freq-map loaders
├── CtcLexiconMerge.kt    # bundled+custom−disabled merge policy + ordinals (H1 guard)
├── CtcCkdtLexicon.kt     # CKDT .bin → (word, 255−rank) frequency pairs
├── CtcAzProjection.kt    # accent/joiner projection onto a–z + canonical display map
├── CtcContractionKeys.kt # alias-key injection at the MIN_FREQ floor
├── CtcGreekOrthography.kt# final-sigma repair, applied by the CKDT readers for `el` files
├── CtcFeaturizer.kt      # resampler.cpp port: 60Hz→fixed64, layout tensors, 4/3 aspect
├── CtcBeamDecoder.kt     # greedy CTC + single-stream Viterbi trie beam  (the core)
└── CtcSwipeDecoder.kt    # facade: featurizer → CtcEmissionModel → beam

src/main/kotlin/tribixbite/cleverkeys/swipe/
├── OnnxCtcEmissionModel.kt  # the production CtcEmissionModel (ONNX session)
├── CtcEngineAdapter.kt      # Android boundary (As-Built section above)
└── SwipeEngineRouter.kt     # Mode.CTC / Engine.CTC routing
```
Tests: see the As-Built test inventory. Golden fixture
`src/test/resources/ctc/ctc_golden.json` (140 KB, tracked in git — regeneration caveat in
the Testing Strategy section below: the original generator was a throwaway scratchpad
script that no longer exists).

### Algorithm (port of `beam_search.cpp` / `futo_viterbi_beam`, study §3)
Per output frame, each hypothesis `(score, trieNode, blankEnded)` expands into three CTC
moves against that frame's log-probs, deduped by `(nodeId shl 1) or blankEnded` with a
**MAX** merge (Viterbi, not log-sum):
- **A. blank** — stay on node, set `blankEnded`; key `(id shl 1) or 1`, `+= p[blank]`.
- **B. advance** — for each trie child, move to it; key `childId shl 1`, `+= p[childChar]`.
- **C. repeat** — re-emit the node's own char, stay (only if `!blankEnded` and node ≠ root);
  key `id shl 1`, `+= p[nodeChar]`. Unlike textbook CTC there is no required blank between
  distinct chars (`beam_search.cpp:241-242`).

Pruning to `beamWidth` uses the **length-aware** key
`score / max(depth,1)^gammaPrune + betaPrune*depth`, distinct from the final length norm.
Complete-word nodes score `ctc/max(len,1)^gamma + beta*len + lambda*logFreq`, dedup by
surface form (max), truncate to `topK`.

### Data structures / API
- `CtcEmissions(values: FloatArray, frames, numClasses)` — row-major `[frames][K+1]`, blank
  last. `sliceFromHead(fullHead, frames, maxKeys, numLetters)` reproduces
  `engine.cpp::predict_segment`'s slice (blank relocated from column `maxKeys` → `numLetters`).
  The exported graph's head is a fixed **65 wide — 64 geometry-conditioned key slots plus
  blank** — and carries no letters at all; `numLetters` is a parameter, never a constant 26.
- `CtcLexiconTrie(alphabet: CharArray)` — `insert(word, freq)`, `contains`, `charIndexOf`;
  `CtcTrieNode` exposes `id / charIdx / depth / isWord / logFreq / children / word()`.
  The constructor bound is `alphabet.size <= CtcFeaturizer.MAX_KEYS` (64 — the emission head
  width), and the per-node `MAX_CHILDREN = 26` clamp was **deliberately removed** so a
  larger alphabet cannot throw on its 27th distinct child. Do not add a per-node cap back.
  Loaders `loadFromFrequencyMap` (skip non-alphabet) / `loadStrippingNonAlphabet` (a-z-strip
  apostrophes: `don't`→`dont` — the SHIPPING loader).
- `CtcFeaturizer.featurize(px,py,pt): FloatArray` (`[x0..x63,y0..y63]`),
  `buildPaddedLayout(layout)`, `normalizeRawX/Y` (4/3 aspect + affine — **production-dead**:
  the adapter deliberately uses letter-box normalization instead, audit LOW-3).
- `CtcBeamDecoder.decode(emissions, trie, params): List<CtcCandidate>`, `greedy(...)`.
- `CtcSwipeDecoder(model, layout, trie, params).decode(px,py,pt)` — the end-to-end call, but
  **production-dead** (ARC-059): `CtcEngineAdapter.decodeAsync` inlines featurize → `emit` →
  `CtcBeamDecoder` itself, because a real swipe runs the encoder once and beams one lexicon
  PER ACTIVE LANGUAGE, which this single-lexicon facade cannot express. Release R8 strips it.
  Its live callers are the pure-JVM harnesses (`CtcReplayEngine`, `CtcModuleTest`); do not
  benchmark it as a stand-in for swipe latency.

---

## Design-era sections (kept for history)

> **SUPERSEDED (design-era).** Everything below this banner was written while the module
> was a dead-code prototype blocked on a model export. The model has since been trained
> and shipped, and the mode is not merely wired but the DEFAULT (see As-Built). Statuses
> like "BLOCKED", "not wired", "no production implementation" in these sections are
> historical and were removed from the source KDoc on 2026-08-19 for exactly that reason.

### The retrain/re-export boundary (as of 2026-08-06 — since resolved)

| Piece | Status then | Outcome |
|---|---|---|
| CTC Viterbi trie beam (3 transitions, MAX-merge, length-aware prune, final score) | DONE, tested | shipped (`CtcBeamDecoder`) |
| Featurizer (60 Hz linspace → fixed-64, [0,1], 4/3 aspect, key-centers tensor) | DONE, tested | shipped (`CtcFeaturizer`) |
| Lexicon trie (a-z, per-word 1..255 log-freq, ITrie accessors, loaders) | DONE, tested | shipped (`CtcLexiconTrie`) |
| `scoring.json` presets (encoder-only / encoder+decoder / fallback) | DONE, tested | superseded by the fitted `tunedV2` SHIP preset |
| Facade wiring featurizer → emissions → beam | DONE (seam) | shipped (`CtcSwipeDecoder`) |
| **Per-frame CTC emission encoder** | BLOCKED — retrain/re-export | **RESOLVED**: CleverKeys-trained encoder → `OnnxCtcEmissionModel` |
| Per-layout refinement head (`magic_macaw`, the +5.88 pt lever) | BLOCKED — retrain (paired) | **NOT NEEDED** — encoder alone beat all bars |
| Context-LM rerank (`hungry_jellyfish`, `alpha·lm`) | BLOCKED — retrain (add-on) | future option (plan) |
| ONNX-vs-ExecuTorch runtime decision (A3 spike) | OPEN decision | **DECIDED: ONNX** (existing runtime, no second engine) |

### Engine-selector integration (the design that was applied)

The design called for: (1) a `"ctc"` pref value, (2) `Mode.CTC`/`Engine.CTC` in the
router, (3) engine construction beside the geometric engine, (4) output into the single
`SuggestionHandler.handleSwipePredictionResults` seam, (5) two-phase decode (preview
beam 32 / commit beam 300). Items 1–4 shipped essentially as designed (see As-Built for
the deltas: a dropdown instead of a hidden pref; commit beam default 100, not 300;
`tunedV2` instead of `encoderDecoder` params; the language fallthrough added). Item 5
(during-gesture preview decode) was NOT implemented — v1 decodes at gesture end only.

The design note that "a mature model can serve ALL layouts" (the encoder is
layout-parameterized, study D2) has largely landed: the layout gate was widened to any
a–z-complete Latin layout (2026-08-15) and the language gate to en/fr/de/es (2026-08-16),
then to seven with the provisional it/pt/sv (2026-08-18), and finally off Latin altogether on
2026-08-29 — the layout gate is now per-language and the router consults a per-script table.
A non-Latin script still needs its own alphabet, model, trie and fixture; since 2026-09-03 all
six table scripts have all four and are ROUTED (ru `da012ded`, el `5fb58037`, uk/bg/mk/he
`1b17c318`). The recipe is in the architecture guide §3–§4.

### Implementation plan (historical)

- **Phase A** (plumbing, no retrain): A1 beam ✅, A2 featurizer ✅, A4 trie ✅, A5 selector
  design ✅; A3 runtime spike → resolved as ONNX; A6 runtime-hygiene backlog (mmap,
  pre-alloc, big-core pinning) → superseded by the shipped adapter's memo/warm-up design +
  the instrumented latency gate.
- **Phase B** (the hard fork): B1 CTC-emission encoder → DONE (CleverKeys-ML, Phases E→M);
  B2 refinement head → not needed; B3 context-LM rerank → future option; B4
  router/complement integration → shipped, and now the default.

### Open questions (historical — all resolved)

1. **Licensing** — resolved by training from scratch on MIT-licensed corpora (FUTO corpus
   + How-We-Swipe); no FUTO weights/outputs used. See `NOTICE`.
2. **Runtime** — ONNX (no second inference runtime).
3. **Product posture** — shipped as a complement behind the router, opt-in; the neural
   engine's removal on 2026-08-18 made `ctc` the default and geometric the only hedge.
4. **Beam language** — Kotlin; the instrumented latency gate (median <150 ms at beam 100)
   confirms no JNI drop needed.

### Non-goals (v1, still true)

- No two-finger / multi-stream beam (FUTO's `recognize_multi`) — single-stream only.
- No context-LM in the decode module. English and German slates are re-ranked by the
  previous word after decoding, at commit (`SwipeSentenceContext`;
  `context-learning-and-next-word.md` "Sentence context for swipes").
- No tolerance for a swipe that starts or ends on a neighbour key: ten cost settings were
  measured on 6,091 human swipes and none gave a gain worth shipping
  (`docs/eval/2026-12-22-swipe-context-and-tolerance.md`).
- No during-gesture preview decode (commit-phase only).
- No langpack-backed en lexicon (λ-scale constraint, As-Built "Lexicon").
- Short words whose trace ends on a rare word's key read as an overshooting frequent word
  (`ad`→`as`, `wet`→`we`): an encoder end-of-trace word prior, not a decoder constant, and
  collinear pass-through letters get no frame. Evidence and the fine-tune recipe:
  `docs/eval/2026-10-07-short-word-ctc.md`. (The app-side half — the engine featurized the
  smoothed, stop-stripped path — is fixed; see "Input contract" under `CtcEngineAdapter`.)

---

## Recorded, not wired — options the app deliberately did not take

Written down so each choice stays visible instead of being rediscovered. Everything in this
section is unreachable from the decoder **except** the Cyrillic preset immediately below, which
was wired on 2026-08-29 and is kept in place until the next spec pass relocates it — moving it
would have obscured the diff that made it reachable.

### The Cyrillic λ datapoint (`CtcScoringParams.tunedRuCkdt`) — WIRED 2026-08-29

**This subsection is no longer "recorded, not wired" and is kept here only until the next spec
pass moves it.** `presetFor` returns `tunedRuCkdt` for every language with a
`CtcScriptSupport` row, and `ru` is in `CtcLanguageSupport.SUPPORTED` (`1561dbaf`, `da012ded`).

The preset is the independent corroboration behind `LAMBDA_CKDT_SCALE`: a Cyrillic λ sweep
(CleverKeys-ML `ctc/PHASE_J.md` §6.9 — tuned on ru val rows `0:4708`, confirmed on `4708:9416`,
over both ru models, worth ≈ +1.2 in-dict top-1) landed on **λ 2.0** for the CKDT `255 − rank`
scale, the same value the Latin sweep (`docs/eval/2026-08-15-ctc-per-language-lambda.md`)
reached for fr/de/es.

**The two sweeps agree on λ and nothing else**, because they were run around different base
presets — E1 (benchmark footing) for ru, `tunedV2` (app footing) for the Latin axis — so they
differ on γ, β and γ_prune. A Cyrillic path therefore started with a **footing decision**, not a
λ lookup, and the ML side made it: all six script lexicons decode at `tunedRuCkdt` verbatim
(`APP_WIRING_CHECKLIST.md` §2.2), which is also the preset every script golden fixture was
generated at. `CtcParityTest` asserts each fixture's preset equals what `presetFor` returns for
that language, so the two can never drift apart.

Evidence tier: **val-only, permanently** — no Cyrillic model was decoded on test-2400 and the
seal is spent, so no Russian number may ever be called "test-validated". The λ still needs
re-confirming with user-dictionary entries present (λ multiplies the frequency term, so a larger
λ amplifies top-of-scale injected competitors); that was true before ru shipped and is still
true. λ = 2.0 additionally carries a **measured, unconfirmed −0.63 t1 shortfall** — it was fitted
against a greedy-37 model while the generation-4 decoder reads greedy 66, and the Phase-Q re-sweep
was monotone decreasing with the optimum off-grid low, so the pre-registered interior-optimum
rule refused adoption. Changing it is an ML-side phase and would move ru's fixture too.

**What shipped**: `ru_synth_v3_ch80_fp16w.onnx` (an APK asset then; since 2026-09-10 the
`model.onnx` member of `langpack-ru.zip`; 589,406 B, sha
`8fffa75c…`, learned-generator synthesis, in-dict top-1 **85.07** on eval-only Yandex rows; the
earlier `ru_synth_ch80_fp16w.onnx` at 77.41 is two generations superseded), its golden fixture in
both copies, the 31-letter alphabet, and the langpack-sourced trie. Greek followed on 2026-09-01
(`5fb58037`: `el_synth_v3_ch80_fp16w.onnx` sha `7083794c…` + fixture, `PROVISIONAL`,
langpack-sourced — no real-swipe probe exists at any tier, so its synthesis-holdout level may
never be quoted as accuracy). uk/bg/mk/he followed on 2026-09-03 (`1b17c318`, unblocked by
ARC-056's langpacks) — all six `CtcScriptSupport` rows are now `ROUTED`, each satisfying the
four rules of the architecture guide §3–§4 and §7.

### "Max accuracy" pair mode — FUTURE-OPTIONAL, **not implemented**

`CleverKeys-ML/ctc/MODEL_COMPARISON.md` and `PHASE_M.md` §11.2 record a second ship option
(**option A**) the app did not take.

**What it is.** `v2pair-s1234`: the **two members of one coupled training run**, run as two
ONNX sessions, with their per-frame emission probabilities **averaged before the beam**
(probability space, one averaged log-emission matrix into the existing `CtcBeamDecoder` —
*not* a fusion of two candidate lists). Members ship at different numeric formats because
that was measured free:

| member | artifact | bytes |
|---|---|---|
| A | `phaseL_v2pair_s1234_a_int8w.onnx` | 1,554,355 |
| B | `phaseL_v2pair_s1234_b_fp16w.onnx` | 3,052,318 |
| | **total** | **4,606,673 (4.39 MB)** |

Against the shipped single model that is **+1,554,355 B ≈ +1.5 MB per ABI** and a second
ORT session (encoder 1.79 ms vs the single model's 0.83 ms class).

**Why the recipe is trustworthy.** Pair compatibility is **trained in, not gated for**: the
members are trained together with a KL coupling term (`--pair-weight`, coupling weight
**0.3**, confirmed interior-optimal on a four-point sweep). Six of six coupled pairs passed
the label-free ≥ 95 % per-frame agreement gate at **98.05–98.33 %**; the identical
`--pair-weight 0` control finished at 92.09 % and its averaged mix **collapsed to greedy
29.10** (individual members 72.6 / 71.8). That is the distinction from the older
`mix2-i8f16` "card", which hit similar numbers as a one-off draw whose recipe demonstrably
**did not** reproduce. The pair reproduces by construction — and it is also the **teacher**
the shipped model was distilled from, so shipping it is not a different bet, it is the
undistilled version of the same one.

**Its evidence tier — val-only, permanently.**

| claim | tier |
|---|---|
| 11 of 11 campaign bars on **all five seeds** (five-seed mean margins +0.12 … +2.76) — the only configuration in the campaign to do so | **val + alt-layout only** |
| val 88.86 / 92.82 / 93.59 / **91.56** / 87.46; dvorak 92.88, dvorak-app 92.59, azerty 84.11, qwertz 84.41, german 82.26, spanish 89.76 | **val + alt-layout only** |
| anything on test-2400 | **none — it was never decoded and never will be** |

The seal is spent: four unsealings, no fifth, by pre-registration. The pair was
*deliberately* not decoded (`UNSEALING_4.md` §1) because only one model ships. So the pair
is more accurate **on val** (s1234 t1 88.90 vs 88.62) with **deeper seed evidence** (5 vs 3),
while the shipped single model is the one with **sealed-split evidence**. Choosing the pair
trades an evidence tier for a few tenths — an accuracy-first call, and the ML campaign's own
recommendation was **B, the single model**.

**What implementing it would touch.**

1. `CtcEngineAdapter` — a second `MODEL_ASSET` + a second `OnnxCtcEmissionModel`, both under
   the existing bounded-retry/latch logic; warm-up and teardown cover both.
2. A new averaging decorator at the `CtcEmissionModel` seam (the `CtcSwipeDecoder`
   constructor arg): run both sessions, exponentiate, mean, re-log, hand one `CtcEmissions`
   to the beam. The beam, featurizer, trie and preset are untouched.
3. **A regenerated golden fixture** from the pair configuration at whatever preset ships —
   the fixture-and-preset rule is not optional. The fixture already stores
   `source_onnx_sha256` as an **array**, so a two-member fixture fits without a schema
   change; `CtcParityTest.fixture_model_and_shipPreset_travelTogether` would extend to hash
   both assets.
4. The app-trie preset would need its own answer: `tunedV2` was fitted on `resbn80g` and
   validated on the *single* model; nothing validates it on averaged emissions.
5. Re-run both device gates — `CtcEmissionModelParityTest` and the latency gate (budget
   roughly doubles on the encoder leg; the beam, which dominates, is unchanged).
6. APK **+~1.5 MB per ABI**, plus a second resident session's memory and a longer cold warm-up.

**Verdict recorded here: not now.** Revisit only if field feedback says the last few tenths
matter more than the sealed-split evidence tier and the size, and never without regenerating
the fixture in the same change.

Also recorded and not scheduled: the 21.8 KB rescorer, contract-v2 T′=64, a two-phase
preview decode, and user-dictionary alpha-boost with a cap (`APP_INTEGRATION_PLAN.md` §7.3).

---

## Testing Strategy

### Golden-trace parity (`CtcParityTest`) — the core validation
`src/test/resources/ctc/ctc_golden.json` is frozen from the SAME Python port this module
ports (`scripts/futo_decoder_{eval,ceiling}.py`).

> **Regeneration caveat (2026-08-21)**: the fixture was emitted by
> `scratchpad/gen_ctc_golden.py`, a throwaway driver in a session-ephemeral scratchpad —
> that path can never resolve and the script is gone. The fixture itself is committed, so
> regeneration is only needed if the golden CASES change. To regenerate: write a new
> driver that imports the still-present ports `scripts/futo_decoder_eval.py` /
> `scripts/futo_decoder_ceiling.py`, runs the case list below through their featurizer and
> beam, and dumps the same JSON schema the test parses (`CtcParityTest.kt` is the schema
> authority). <!-- The exact original case-construction inputs (random seeds for the
> pruning-stress fields) were not recovered; a new driver would freeze NEW cases. -->

Cases:
- **Featurizer** (6 cases, exercising every resampler branch incl. single-point,
  zero-duration, non-uniform timestamps, long two-point): asserts the `[2,64]` tensor is
  **bit-identical** float32 to the port.
- **Beam** (6 cases: clear `cat`/`the`, an ambiguous `car/cat/cart/care` ranking under
  encoder+decoder params, two pruning-stress fields under narrow/wide beams, a random
  encoder-params field): asserts **identical greedy-CTC string, identical top-k words**
  (the ranking parity), and top-k final **scores within `1e-4`** (`Math.pow`/`ln` differ
  from the port's C-libm by ≤ ~1 ULP, so word order is the exact assertion, scores are a
  tolerance sanity).

### Unit + instrumented coverage
See the As-Built test inventory for the full wired-mode suite (module/merge/contraction/
router/provenance/hygiene pure tests; on-device model parity + latency gate). The
instrumented half runs on GitHub-hosted emulators (`.github/workflows/instrumented-full.yml`).

### Verification
`scripts/gradle-guard.sh runPureTests -PtestClass=swipe.ctc.CtcParityTest` → OK. Full `runPureTests` was
**1673** green at 2026-08-19. Instrumented: full ew-cli sweep green on-device 2026-08-18
(1395 tests / 0 failures). Rebuild BOTH APKs before an ew-cli run —
`assembleDebugAndroidTest` alone leaves a stale app APK and you get `NoSuchMethodError` for
code you just wrote.

## Continuous gesture segments (October 6 development)

Opt-in continuous swipe serializes bounded immutable letter-path segments through the
existing routed engine. A deliberate 280 ms dwell inside the physical spacebar's inner
80% emits the preceding segment, excluding the space excursion. The next starts at
its first letter; final lift emits it without an empty word. Without a deliberate boundary,
the original full gesture remains the ordinary single-word request.

Only one decode is in flight. Before committing, request guards verify gesture, layout,
configuration, language, engine and editor identity, plus expected collapsed readback.
After the editor accepts a word, context/learning advance before the next decode. An
explicit boundary adds exactly one separator even when automatic trailing space is off.
First-word shift and gesture-start Caps Lock are carried independently of the reset
recognizer. A single observed English A/I segment is handled as that literal word;
failed decodes do not receive guessed fallbacks. This does not fix `ad`/`wet` ranking.

A segment does not include the finger's transits (Saga 2026-11-29: `go to the park` →
`Gon bron vtec bark`, the transits' bottom-row keys read as letters). After a boundary the word
starts at the first corner of its path and before one (dwell, or a lift on the spacebar) it ends
at the last corner: the vertices of a Ramer–Douglas–Peucker simplification at 0.3 key widths
(`SpacebarTransit`, scaled by the view's key width). A one-key word keeps the samples within half
a key of its corner, and its keys are rebuilt from the kept samples (so `a`/`I` reach the literal
path). A transit is trimmed only when sampled (step at most one key width); a straight first or
last stroke collinear with the transit is indistinguishable from it and is trimmed (`bye` from
straight below loses `b`). Both engines receive the trimmed samples; nothing outside continuous
mode changed. `ContinuousSwipeTransitReplayTest` replays phrases with transits through the real
segmenter, the CTC encoder + beam and the geometric engine.

Each segment permits at most 2,048 samples; each gesture at most 32 segments. Overflow,
rejected edits, selection/manual changes, new gestures, multitouch, cancellation, layout
changes and input-session end cancel pending work. After a boundary was crossed,
cancellation must not fall back to decoding the original whole phrase on lift; before
any boundary the gesture is an ordinary swipe and still commits its single word.
Superseding a phrase whose segment is still waiting or decoding (for example the final
word, by a touch-down or typed key right after lift) shows the "continuous swipe stopped"
feedback instead of dropping the word silently. Per-segment ML capture is reset.

Selection callbacks reach the IME after the commit code returned. `ContinuousSelectionGate`
keeps the carets of the last accepted commit (before/after its separator and word) owned
until the next commit completes, at most eight late callbacks per commit; a callback of
commit N recorded while N+1 is written is accepted too. Safety does not rest on these
coordinates: every dispatch first re-reads the whole editor state. A foreign selection
change with phrase work pending aborts with feedback (review 2026-10-07, findings 1/5/6).

Touch-down performs no InputConnection read: the editor baseline is captured at the
first deliberate boundary, and space-key bounds are cached per layout identity and
geometry. An unreadable or selected editor at that point keeps the gesture an ordinary
swipe. Host tests (`ContinuousSwipePureTest`, `Keyboard2ViewContinuousLifecycleTest`)
and native mechanics tests do not certify human accuracy, latency or every editor's
callback ordering.
