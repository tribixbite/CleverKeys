# CleverKeys TODO

## ✅ DONE — neural swipe engine REMOVED (2026-08-18, ADR-011)

Executed `docs/plans/2026-08-18-neural-engine-removal.md` in 6 commits (routing flip →
re-home survivors → engine+asset deletion → settings/prefs → renames → docs). The ONNX
transformer, its vocabulary stack, its settings screen, `SwipeCalibrationActivity` and
~26 MB of bundled models/prefix-boosts are gone. `swipe_engine_mode` is now `{ctc,
geometric}`, default `ctc`; `neural`/`hybrid` resolve to `ctc`.

Release APK arm64-v8a: 59,565,467 → ~33.2 MB. Gates at each step: compileDebugKotlin,
compileDebugAndroidTestKotlin, runPureTests (1998 → 1661 as neural tests were deleted),
runMockTests (299 → 286), lintDebug 0 errors, assembleRelease.

Resolved from the list below: the P0 `SWIPE_ENGINE_MODE` flip; the `hybrid` provenance tag
(`NEURAL_BEAM` deleted, `PredictionSource.NEURAL_SWIPE` → `SWIPE`); the French-neural-trie
P3 (the trie is gone); issue #9 (no layout is swipe-disabled any more).

**Still open and now unblocked / re-scoped:**
- [ ] **P1 — port the main-dictionary fuzzy rescue to CTC.** This was the "hard blocker on
      deleting neural"; the engine went first, deliberately and on the record (plan §F). The
      algorithm is model-independent and belongs as a post-beam rescue inside
      `CtcEngineAdapter`, which holds the merged lexicon and the raw beam. Until it lands, a
      very sloppy swipe can return nothing where the transformer would have rescued it.
- [ ] **P1 — secondary-language blending on the swipe path** is still absent (unchanged by
      the removal; it was already absent in ctc mode). Option: dual-trie CTC decode.
- [x] ~~**P2 — measure it/pt/sv on geometric.** They moved neural → geometric on QWERTY; the
      per-language delta is UNMEASURED.~~ **Moot since `9a6ffdd2` (2026-08-18):** it/pt/sv
      are in `CtcLanguageSupport.SUPPORTED` (as `PROVISIONAL`) and are served by CTC, not
      geometric, so there is no geometric-on-it/pt/sv configuration left to measure. The
      per-language delta remains UNMEASURED for a different and permanent reason: no swipe
      corpus exists for those three. English proxy on the same corpus was 74.62 neural vs
      67.50 geometric vs 89.31 CTC.
- [ ] **P2 — six orphaned prefs the removal plan did not list**: `swipe_prediction_source`,
      `swipe_common_words_boost`, `swipe_top5000_boost`, `swipe_rare_words_penalty`,
      `swipe_fuzzy_match_mode`, `autocorrect_max_beam_candidates`. Their only consumer was
      `OptimizedVocabulary`; four still render as live sliders in Auto-Correction that now do
      nothing. Left in place with a TODO at the read site (`Config.refresh`) because
      deprecating them removes user-visible settings — a maintainer call, not a cleanup.
- [ ] **P2 — instrumented + manual verification of the removal** (see §7 of the plan): the
      backspace-undo and oracle-pin guards only run instrumented, and the Italian-on-QWERTY
      geometric fallthrough has not been exercised on a device.


## ✅ DONE — WP9 geo-wiring audit remediation (2026-08-11, `fb86a641`)

Closed the open findings of the steps 6-9 implementation audit
(`docs/history/audits/remediation/3-core-ime.md` → "Review findings (2026-08-11)"; the status table
now carries per-row FIXED/PARTIAL entries and a "Remediation LANDED" section with the design
detail).

- [x] **M-2** prewarm/decode race — `PredictionTaskRunner` gained a BACKGROUND slot (prewarm
      can no longer cancel an in-flight decode; a decode still supersedes both), stale-interrupt
      clear on every task, monotonic decode-generation delivery gate, and the geo decode
      callback now applies `isReplayInputStillCurrent` before committing
- [x] **n-2** ML-trace provenance — `SwipeMLData.layoutName` + `.engine` (legacy rows read
      `unknown`; no DB migration; both export paths inherit the fields)
- [x] **m-2** adapter clamps unified with the slider ranges via `GeoKnobRanges`
- [x] **m-3** background re-warm on knob change implemented (debounced
      `CleverKeysService.requestGeometricRewarm()`), spec §292 + activity header restated
- [x] **m-4** contraction load-order comment corrected (English base shadows, earlier-wins)
- [x] **m-5 / m-1 / n-1** oracle `assumeTrue` → hard asserts; deliberately-wrong marker on the
      NEURAL_SWIPE commit-source pin; possessive en-gate pinned on both sides
- [x] **Instrumented gate PAID (2026-08-11)**: ew-cli run `78ff4561-8285-4c7d-b976-de7caf86cb86`
      on Pixel7 API 34 — `GeometricSwipeOracleTest` **10/10** (incl. the 2 NEW M-2 race pins +
      3 hardened parity tests + the m-1 marker) and `SwipeMLDataStoreTest` **38/38** (incl. the
      NEW legacy-row test + 2 augmented JSON tests) = **48/48, 0 failed, 0 ignored**, and zero
      `AssumptionViolated` lines (proves the `assumeTrue`→assert hardening really asserts).
- [ ] m-1 remains PARTIAL by design — geo commits are still tracked as `PredictionSource.NEURAL_SWIPE`
      (the provenance refactor is the separate hybrid-origin item below)

Gates: `compileDebugKotlin` + `compileDebugAndroidTestKotlin` clean, `runPureTests` 1876/1876,
`runMockTests` 299/299.

## ✅ DONE — CTC on-device latency measurement (G3) (2026-08-11)

`src/androidTest/kotlin/tribixbite/cleverkeys/swipe/ctc/CtcOnnxLatencyBenchmarkTest.kt` +
`src/androidTest/assets/ctc_bench/*.onnx` (4 models, 11 MB, **androidTest APK only** —
verified absent from the app APK). Measures the four Phase-E/F candidate encoders under two
session configs (production `ModelLoader` mirror w/ XNNPACK@2, and the `bench_latency.py`
`intra_op=inter_op=1` CPU protocol) plus the full featurize→NN→slice→beam@100 path over the
real bundled 98k `en_enhanced.json` trie at the tunedV2/E1 preset.

- [x] Test + frozen fixture (`CtcBenchFixture.kt`: golden `en_qwerty` layout + the 85-sample
      "keyboard" trace) written; `compileDebugKotlin` + `compileDebugAndroidTestKotlin` green
- [x] Debug + androidTest APKs built; assets confirmed packaged in the test APK only
- [x] **Desktop cross-check** (temporary JVM probe against the same ORT Java API, deleted after
      use, WSL x86_64 `intra_op=inter_op=1`): ch128 **0.554 ms** / ch192 **1.001** /
      resbn80 **0.257** / resbn72 **0.211** (PHASE_F laptop: 0.455 / 0.877 / 0.215 / 0.186 —
      this box reads 14–22 % high, ratios preserved). Trie build **90 ms**, beam@100 mean
      **7.3 ms** (p90 12.6), NN+beam total mean **9.6 ms**, greedy + beam top-1 both `keyboard`.
      ⇒ well inside the 100–300 ms neural budget on desktop; on-device number still needed.
- [x] **RAN on emulator.wtf** — Pixel7/API 34, ew-cli 1.3.4, orchestrator, 2026-08-11,
      run `66333372-bdaa-4981-9f98-49a3fb21e71c` (`--outputs logcat` is REQUIRED, otherwise
      only `results.xml` is pulled and the numbers are lost). **2/2 tests PASSED.**
      One test-only fix was needed first: the optimized-graph cache must go to
      `getInstrumentation().targetContext.cacheDir`, not `.context.cacheDir` — instrumentation
      runs inside the app-under-test's process/uid, so writing to the *test* package's data dir
      fails and ORT aborts session creation with
      `ORT_FAIL … SaveToOrtFormat Failed to save ORT format model to file`.

      **Encoder, `session.run` + read of `log_emissions`, n=300 each (ms):**

      | model | production (XNNPACK@2) mean / p50 / p90 / p99 | cpu-1thread mean / p50 / p90 / p99 | desktop cpu-1thread | load ms |
      |---|---|---|---|---|
      | `ch128_s1234`        | **0.555** / 0.551 / 0.570 / 0.611 | **0.774** / 0.772 / 0.784 / 0.802 | 0.554 | 17.4 |
      | `ch192_s1234`        | **0.919** / 0.914 / 0.930 / 0.973 | **1.435** / 1.432 / 1.448 / 1.484 | 1.001 | 20.5 |
      | `fast_resbn80_s1234` | **0.303** / 0.301 / 0.309 / 0.322 | **0.388** / 0.386 / 0.395 / 0.435 | 0.257 | 10.1 |
      | `fast_resbn72_s1234` | **0.265** / 0.263 / 0.271 / 0.281 | **0.347** / 0.343 / 0.355 / 0.395 | 0.211 | 8.7 |

      XNNPACK@2 was really acquired for all four (no `XNNPACK unavailable` fallback in logcat);
      it beats the 1-thread CPU protocol by 1.3–1.6×. On the comparable 1-thread column the
      emulator reads 1.4–1.6× the WSL desktop and 1.6–1.9× the PHASE_F laptop — ratios between
      models are preserved everywhere.

      **Full path (ch128 + XNNPACK, featurize→NN→slice→beam@100 over the real 98,081-word
      `en_enhanced.json` trie, tunedV2/E1 preset, n=30, ms):**

      | stage | mean | p50 | p90 | p99 |
      |---|---|---|---|---|
      | featurize | 0.121 | 0.122 | 0.124 | 0.126 |
      | NN | 1.017 | 1.023 | 1.039 | 1.057 |
      | slice | 0.006 | 0.006 | 0.006 | 0.008 |
      | beam@100 | 23.131 | 18.873 | 40.852 | 45.958 |
      | **TOTAL** | **24.276** | 20.038 | **41.954** | 47.138 |

      Top-1 `keyboard` (7.030), slate `keyboard, keyboards, keyword, keyboardist, keynotes,
      keyboarding, keywords, keyholes` — same top-1 as desktop. ⇒ **G3 answered: the whole
      post-gesture path costs ~24 ms mean / ~42 ms p90 on an x86_64 emulator, comfortably
      inside the 100–300 ms neural budget.**

      **D1 (ch128) CONFIRMED, with a caveat about the axis it was argued on:** the encoder is
      only ~4 % of the path; the beam is ~95 %. The entire spread between the four candidates
      (0.265→0.919 ms) is smaller than one p50→p90 swing of the beam, so encoder latency is
      *not* a real differentiator on-device — ch128 stands on accuracy, and even ch192 would
      have been affordable. If the path ever needs to get cheaper, cut beam width, not the encoder.

      **Anomaly worth an integration follow-up:** the trie build (read + `org.json` parse of the
      1.8 MB `en_enhanced.json`, then `loadStrippingNonAlphabet`) took **2001 ms** on-device vs
      90 ms on desktop — a 22× blow-up, one-off per process but far too slow to sit on a
      keyboard's startup path. The adapter must build it lazily/off-thread, or ship a
      precompiled trie blob (the web demo's front-coded format is the obvious precedent).

## ✅ DONE — web demo CTC engine switcher (2026-08-08)

`web_demo/demo/` now has an engine `<select>` (shipped transformer / CTC accurate ch128 /
CTC fast resbn80) with the full 146,964-word FUTO vocab on the CTC path, a JS port of the
`CleverKeys-ML/ctc` featurizer + FUTO Viterbi trie beam, no CDN deps, and an in-browser test
harness. Full write-up + results tables: `web_demo/README.md`.

- [x] `tools/build_ctc_vocab.py` — 165,644 AOSP entries → 146,964-word front-coded blob,
      918,638 B (409 KB gz); `--verify` matches the Python loader with 0.000e+00 log_freq deviation
- [x] Vendored `onnxruntime-web` 1.18.0 in `demo/vendor/ort/` — jsdelivr CDN removed
- [x] CTC ONNX + `en_qwerty.json` in `demo/models/` with sha256s in `PROVENANCE.md`
- [x] `demo/ctc-engine.js` — featurize (60 Hz → fixed-64), CSR trie (330,762 nodes, ~21 ms build),
      `futoViterbiBeam`, `greedyCtc`
- [x] Engine dropdown + latency breakdown (featurize/nn/beam) + CTC top-8 with scores;
      `loadModels` split so one engine's models failing only disables that dropdown entry
- [x] `web_demo/serve.py` — local server mirroring the CI deploy flatten
- [x] Parity: featurizer **bit-identical** (max abs deviation 0), beam **top-8 ordering** exact
      on 3 paths × 2 engines; residual ~1.9e-6 on scores is WASM-vs-native encoder float drift
- [x] Browser sweep (headless Chrome + puppeteer MCP): CTC 8/9 both engines (matching Python
      exactly, same single `four`→`for` miss), transformer 5/9 on these synthetic constant-speed
      paths (out-of-distribution for its velocity features — NOT a model-quality comparison).
      Latency: transformer 356.1 ms · ch128 3.13 ms · resbn80 2.32 ms
- [x] `web_demo/README.md` — run instructions, format rationale, full results tables
- [x] **Deployed + verified LIVE at https://cleverkeys.app/demo/** (2026-08-08). No workflow
      change was needed: `deploy-web-demo.yml` already recurses `web_demo/demo/` into
      `site/dist/demo/`, so `models/` + `vendor/ort/` rode along (dist 36 MB, run 31290929882).
      Live browser check with real mouse-path swipes (curved, eased, dwell-at-key; key centres
      read from the live DOM) on 4 words × 3 engines: ch128 4/4 (6.1–11.3 ms), resbn80 4/4
      (3.9–4.7 ms), transformer 3/4 (`hello`→`herpetological`; 327–472 ms). All model/vocab/
      wasm requests 200, `ort-wasm-simd.wasm` served as `application/wasm`; only console error
      is a site-wide `/favicon.ico` 404. Astro docs routes (`/`, `/wiki/`, `/specs/`) unaffected.

Follow-ups (not blocking):
- [ ] `/favicon.ico` 404s site-wide — add one to `site/public/`.
- [ ] The demo styles itself from `cdn.tailwindcss.com` at runtime (Tailwind logs its
      "not for production" warning). Works on Pages, but it is the demo's last CDN dependency.
- [ ] Replay real human traces (not synthetic splines) through the demo so the transformer
      column is a fair comparison; the synthetic fixture only validates plumbing + parity.
- [x] ~~The CTC engines are demo-only — wiring `ctc` into `swipe_engine_mode` on-device is
      still item B below.~~ **Done 2026-08-08** (`3b9dd666..d99dd41f`): `ctc` is wired
      on-device, and since 2026-08-18 it is the DEFAULT `swipe_engine_mode`. The web demo is
      no longer the only place a CTC engine runs.

## 🔴 ACTIVE HANDOFF → `memory/HANDOFF.md`

**The live task list moved (2026-08-19).** Read `memory/HANDOFF.md` first; reference
detail is in `docs/specs/ctc-architecture-and-multiscript-guide.md`.

Everything below this line is HISTORY and contains claims that are now false — kept for the
record of how decisions were reached, not as instructions. Known-stale in particular:
anything describing it/pt/sv as unserved (false since `9a6ffdd2` — all seven bundled
dictionary languages run on CTC, the last three as `PROVISIONAL`), and any routing
description mentioning the neural engine (deleted 2026-08-18, `a7d03bc8`..`83220634`).

**Corrections applied 2026-08-19** rather than left for the reader to catch, because each was
a plain factual error rather than a dated decision: the "CTC engines are demo-only"
follow-up, the "measure it/pt/sv on geometric" task, the geo-removal item's layout census
and its it/pt/sv claim, and the "doc corrections" item that was already done on both halves.
Each is struck through in place with the correction beside it — the original wording is still
readable, which is the point of a history file.

---

## 🔴 HANDOFF — OUTSTANDING TASKS (read first; as of 2026-08-07, HEAD af9634f9)

**Session context:** completed the context-LM/privacy/next-word wave + a full FUTO-decoder
eval + the CTC-engine decision. Everything below is committed & green (runPureTests 1854,
runMockTests 299, androidTest compiles; full ew-cli on the *pipeline* tests green — 42
pre-existing Compose-UI flakes are NOT ours). Detailed DONE lists are in the two ✅ sections
just below. Outstanding, prioritized:

### 0. NEW (2026-08-17) — startup OOM fixed, contractions restored, CTC parity audited

**Landed:** `8230333b` (memory + restore) and `f8baa94b` (parity audit). Nine fatal startup
OOMs are gone (Dalvik alloc 184.1 → 114.0 MiB, headroom 26% → 55%, crash buffer empty); the
49.6k fr/it contraction mappings trimmed on 2026-08-17 are restored (fr 18,114 / it 21,362)
with the replace/append split intact and every engine entering alias keys at its scale's
floor. GIF subsystem refuted as the memory cause three ways. Neural NOT removed — it is the
audit-M1 fallthrough for languages CTC does not serve. Gates: lint 0 errors, runPureTests
**1996**, both compiles clean. Full findings: `docs/history/audits/2026-08-17-neural-vs-ctc-parity.md`.

Outstanding, in priority order:

- [x] **P0 — flip `Defaults.SWIPE_ENGINE_MODE` to `ctc`** — DONE 2026-08-18 with the engine removal.
      Out of the box a non-QWERTY layout gets **no swipe at all**. Largest coverage win
      available and it needs no new code. No migration concern: the pref shipped with the geo
      work (`96cb37e3`), which is not an ancestor of v1.5.0, so no stored values exist.
- [ ] **P0 — `CtcLexiconTrie.MAX_CHILDREN = 26` cannot grow** (`:115`; `minOf(chars.size * 2,
      MAX_CHILDREN)`). The 27th distinct child throws `ArrayIndexOutOfBounds`. Latent crash
      the moment any wider alphabet is passed — Cyrillic 33, Arabic 28, Georgian 33, Armenian 38.
- [ ] **P1 — German `ß`/`œ`/`æ`/`ø` are unswipeable under CTC today.** `CtcAzProjection` drops
      words with no a–z decomposition, so `groß`/`Straße`/`weiß` cannot be produced in a
      language CTC is *enabled* for. The drop is deliberate (ß is one key, not two `s`
      presses) but the consequence shipped. Needs a projection that maps ß to its own slot.
- [ ] **P1 — CTC has no main-dictionary fuzzy rescue** (neural: `OptimizedVocabulary:611-746`).
      A bad swipe yields whatever the trie beam found, possibly nothing. This is the single
      largest behavioural gap. NOTE: the engine was removed on 2026-08-18 anyway (ADR-011);
      this is now a straight port, tracked at the top of this file.
- [ ] **P1 — secondary-language blending is absent in `ctc` mode**, silently. CTC decodes one
      trie, so a fr-primary/en-secondary user gets no English from swipe — the code-switching
      rule failing in the permissive direction, against stated intent.
- [ ] **P2 — langpack languages get no CTC.** λ is NOT the blocker (λ 2.0 is already fitted
      for the CKDT `255−rank` scale and ships for fr/de/es); it is an unwritten ~20-line
      lexicon loader, plus the open question of what evidence tier an arbitrary user language
      can satisfy. CTC also ignores an imported *English* langpack entirely.
- [ ] **P2 — Russian is the one non-Latin script with a trained, swept, benchmarked CTC model
      — treat it separately from "non-Latin is blocked on data".** Two ru models exist and were
      λ-swept symmetrically (tune rows 0:4708, confirm on the untouched 4708:9416,
      `eval_cyrillic.py`, ML `PHASE_J.md` §6.9): λ 2.0 gives **76.91 tune / 77.92 confirm** for
      the **shippable** model `phaseIB-ru-synth`, worth ~+1.2 over the published λ 1.1 — so
      **≈ 77.4 is the honest ru figure**, not 76.21. (The second pair, 77.83/78.23, belongs to
      `phaseJ-joint`, the **rejected** joint en+ru model — do not read it as a shippable ru
      number. Its own headline was also retracted: a running 2,000-row 77.40 was wrong, the
      completed 9,416-row decode is 76.56, `MODELS_TABLE.md:503`.)
      `CtcScoringParams.tunedRuCkdt` carries the λ result and is deliberately unwired.
      Marginal cost is small — the ru model is the standard resbn80 graph at 1,142,727 B
      (~0.55 MiB fp16w), ~1.5 GPU-h for 3 seeds. NOTE the shippable model is trained on
      **100% synthetic** data (English motor residuals on ru polylines); the real-data twin
      `phaseIB-ru-real` scores 89.64 but is **corpus-licensed out of anything shippable**.
      What is actually missing: (a) a `"ru" to CKDT_BIN` row in `CtcLanguageSupport.SUPPORTED`
      — without it `presetFor("ru")` returns the ENGLISH λ 4.0, the wrong scale; (b) the a–z
      `ALPHABET` hardcode and `MAX_CHILDREN = 26` (Cyrillic needs 33); (c) a bundled ru
      dictionary — `dictionaries/` is Latin-only today; (d) a ru projection policy (lowercase,
      strip `-`/`'`, ё→е, ъ→ь, **no NFD**) as a sibling to the Latin-specific `CtcAzProjection`;
      (e) a **ru** ONNX. The *English* one ships here already
      (`src/main/assets/models/ctc_swipe_encoder.onnx`, 3,052,318 B), but no `.onnx` of any kind
      exists in CleverKeys-ML — exports land in the app repo, and the ru checkpoints are still
      on the GPU box, so this is an export step, not a training run; (f) a footing decision —
      `tunedRuCkdt` is E1-based while `presetFor` is tunedV2-based, and the two sweeps agree on
      λ and nothing else.
      **The real argument against is not capability, it is that geo may already be better here.**
      Geo's synthetic ru/JCUKEN TYPICAL t1 is **91.3** vs CTC's 77.4 on real Yandex val — not
      comparable. But geo's *own* en/QWERTY reads 83.4 on that same synthetic grid against 67.50
      on real test-2400, a ~15.9 pt inflation; discounting ru by the same amount gives ≈75.4,
      i.e. roughly at parity with CTC's 77.4. That is a one-point calibration across different
      corpora, not a validated mapping — it is enough to say the comparison is OPEN, not enough
      to decide it. Resolving it needs both engines on one ru dataset. Note also that all
      Cyrillic numbers are **val-tier permanently**, and the reason is stronger than "the seal
      is spent": `ctc/test2400_seal.json` holds only **two** sealed splits, `test-2400` and
      `futo-test-49970`, and **both are English**. No sealed Cyrillic split has ever existed,
      so no Cyrillic model could have been test-decoded regardless of ledger state. ru can
      never reach en/fr/de/es's evidence tier without a new seal being created first.
- [ ] **P2 — geo fallback CANNOT yet be removed under `ctc`.** **Corrected 2026-08-19:**
      it/pt/sv are no longer part of what geometric serves (they moved to CTC at `9a6ffdd2`),
      and the layout count was wrong. The measured census of `src/main/layouts/` (86 XML —
      the tree `copyLayoutDefinitions` ships; `srcs/layouts/` is read by no build task) is
      46 CTC-eligible / 40 geometric: 35 declared non-Latin across 15 scripts, 3
      Latin-declared but a–z-incomplete (`latn_qwerty_az`, `latn_qwerty_tly`, and the
      mis-declared `grek_qwerty`), 2 with no script attribute (`numeric`, `pin` — not letter
      layouts). What still dies with geometric: every langpack language outside the seven,
      those 40 layouts, and the two corner-letter Latin layouts. See
      `docs/specs/ctc-architecture-and-multiscript-guide.md` §2.1 and §3.
- [x] ~~**P2 — doc corrections.** `docs/specs/ctc-swipe-engine.md:235` quotes German confirm
      81.57, which is the λ 3.0 row (shipped λ 2.0 = 81.66). The azerty/qwertz/german/spanish
      alt-layout bars may have been decoded at 27–29 slots while the app always builds 26 —
      only dvorak has a published app-geometry counterpart; do not quote until re-checked.~~
      **Both halves done 2026-08-18.** German confirm reads 81.66. The slot question was
      re-checked and the suspected mismatch does not exist: all quoted alt-layout numbers are
      the `az26` arm (26 slots, exactly what `buildMappedLayout` builds), and the `full` arm
      (27 slots for dvorak/azerty/spanish, 29 for german) was measured and buys nothing —
      +0.05 / +0.10 / 0.00 / −0.23 (`ctc/ALT_LAYOUT_EVAL.md:303-311`).
- [ ] **P3 — measure CTC on LOCAL combined**, the real-user corpus and the one dataset where
      geo beat the transformer (55.2 vs 53.7). CTC has never been run on it, and no accuracy number
      exists for the shipped *Kotlin* engine at all (all figures are from the Python harness,
      tied in only by golden-fixture parity).
- [ ] **P3 — `MemoryProbe` settle passes** cost ~2.4 s of IME cold start in `LOCAL_BUILD=true`
      builds (2×GC + 2×120 ms sleep on the main thread). Debug-gated so releases are
      unaffected. Kept deliberately so the pending per-phase table can be captured — it lands
      in `logcat -s CKMemProbe` on the next keyboard open. Strip the settles once captured.
- [ ] **P3 — `DictionaryManager` holds up to 4 fully-loaded `WordPredictor`s (~40 MB) behind
      no prediction API**, and `en` is loaded twice. `LearningWiringDriftTest` (M2) encodes the
      intent that they exist, so removing them is a product decision, not a cleanup.
- [x] **P3 — the French neural trie is being built from English words** — moot 2026-08-18:
      `OptimizedVocabulary` and its trie are deleted.
- [ ] Non-English **tap** contraction bug still open (pre-existing, not swipe-related).

### A. Context-LM — small follow-ups (shipped features, verify/finish)
- [ ] **Manual on-device UX check** of next-word + learned-data manager + the "Learn From My
      Typing" master privacy toggle — these are opt-in and NOT device-validated yet. UX walkthrough:
      `docs/wiki/typing/next-word-prediction.md`.
- [x] **`ContextLearningInstrumentedTest`** (new, 9 tests) — **PASSED 9/9 on-device** (ew-cli
      Pixel7/API34, 2026-08-07): real-SharedPreferences persistence round-trips + master-gate-OFF
      and incognito-field write-suppression + next-word on a real bar. Privacy gate validated on
      real prefs. Re-run: `--test-targets "class tribixbite.cleverkeys.ContextLearningInstrumentedTest"`.
- [ ] Trigram **individual** browse/delete in `LearningDataSection` (bulk-clear only today).
- [x] `hybrid` swipe mode is provenance-tagged `NEURAL_BEAM` — moot 2026-08-18: both the mode
      and the origin are deleted.
- [ ] (by-design, documented) backup *restore* repopulates learned stores even with master OFF (L7).

### B. FUTO / CTC swipe engine — TRAINED + WIRED (en/fr/de/es); campaign REOPENED as Phase N

> **Status corrected 2026-08-18.** This section previously said "campaign CLOSED, ledger
> empty, no further training". That was true of Phases A→M but **Phase N opened 2026-08-15**
> (ML HEAD `da96bb3`) with the goal of winning FUTO's domain on FUTO's *official* test split.
> State: **N2d ch256 decoding now** (gate 98.1 PASS, committed before decode); N2a/N2b
> (source reweighting), N2e (minmargin preset) and N2e-b (pair emissions) all **refuted**;
> N2c never launched. Milestone budget: 3 reads of the sealed `futo-test-49970`, **1 spent
> (M0), 2 remain**.
>
> **Nothing we ship changes.** Phase N §15.3 pins the app preset and artifact as untouched by
> construction — its presets are fitted against FUTO's 146,964-word AOSP-scale trie
> (`ln f` spread 5.40), ours against the app trie's compressed byte scores (spread 0.64).
> Adopting a Phase-N preset in the app would be a **scale-mismatch regression**, which is also
> why its λ is 1.75 and ours is 4.0. The "adopted preset" headline
> 91.25/95.02/95.57/95.86/88.55 is a **different corpus, trie, preset and scoring convention**
> than our 89.306/… — Phase N itself forbids printing them side by side.
> The phase-n a–z normalization erratum was **sweep-tooling-only**: it depressed some
> Phase-N-internal levels (caught before any test read) but never mis-selected a preset, and
> touches neither our golden fixture, our preset selection, nor the per-language λ result.
>
> **Available to adopt (maintainer's call):** the M0 verdict is a strictly stronger,
> separately-footed claim than the "qualified equal-footing win" below — on FUTO's own
> official test (49,208 session-disjoint rows) at symmetric dev-tuned footing, our 2.91 MB
> model beats FUTO's engine on t1/t3/t5/≤3 **every seed**, McNemar **p < 1e-17**; 4+ is a
> statistical tie (−0.010). It also retires the §8.4 "FUTO +0.38 on its own half" limitation
> we currently carry, now measured at 40× power as a tie. Registered limits that must travel
> with it: **B1 is NOT met** (4 of 5, not 5 of 5); the split is unfiltered FUTO data and may
> not be quoted beside any test-2400 number; FUTO's bar is its dev-tuned preset, harder than
> its published one; the preset was fitted on s1234 and applied unchanged to the other seeds.

- [x] **CTC model trained** (user's GPU, CleverKeys-ML repo, Phases A→M — that campaign is
      closed; see the Phase N note above): ship model
      **`phaseM_kd_fresh_w1_s1234_fp16w`** (3,052,318 B / 2.91 MB, sha256 `84718e6e…`), the
      Phase-M distilled single model (a ch192 student distilled from the coupled pair).
      **TEST-VALIDATED on BOTH footings, every seed** — the fourth and FINAL unsealing of
      test-2400 (`ctc/UNSEALING_4.md`, pre-registered at `b91f179` before any decode; six
      decodes, no retries; ledger 3→4, **there is no fifth**):
      · config A (AOSP STRIP 146,964 @ E1) seed-mean 88.931/92.681/93.361/92.597/87.045 vs the
      published FUTO bar → +4.10/+1.64/+1.28/+3.03/+4.64;
      · config B = **the shipping config** (en_enhanced STRIP 98,081 @ preset
      0.9/4.0/0.25/0.25/0.9882) seed-mean **89.306/93.792/94.500/93.701/87.045** vs the
      trie-matched bar → +4.39/+2.25/+1.54/+4.13/+4.53, worst-seed t5 margin **+1.50**;
      · **equal footing** (both engines val-tuned) all five clear every seed, exact paired
      McNemar on t1 resolved **3/3 seeds at p < 5e-4** → a **qualified equal-footing win**
      (the registered ceiling on that claim — NOT a general superiority claim).
      **Two limitations that must travel with the numbers:** (1) the equal-footing lead is
      bought **entirely on the HWS corpus half** — FUTO's engine is **+0.38 ahead on its own
      corpus half** (95.89 vs 95.51); (2) **ch 192 keeps t5 by 0.14** (93.50 vs 93.361), the
      one metric where an older/2× larger model stays ahead. Also: the ship preset was fitted
      on `resbn80g` and has never been swept for this family (disclosed gap), and the fp16w
      artifact was not itself decoded (fp32 was; fp16w ≡ fp32 to 0.00 at the app footing).
      Plan of record: `CleverKeys-ML/ctc/{UNSEALING_4,PHASE_M,MODEL_COMPARISON,APP_INTEGRATION_PLAN}.md`.
- [x] **Wired into the app** (opt-in; default engine stays neural): asset+fixture 3b9dd666,
      OnnxCtcEmissionModel + tunedV2 SHIP preset 4efda6e5, CtcEngineAdapter + Mode.CTC router +
      IME wiring (race-guard + ML-provenance conventions) 617155a7, settings surface
      (dropdown 4th option + CtcSettingsActivity beam-width knob) 811eeb7d, instrumented
      parity + latency-gate tests d99dd41f. Refinement head NOT needed (encoder alone beats all bars).
- [x] **Instrumented gate evidence COMPLETE (2026-08-08)**: CTC parity + latency gates green
      on-device; FULL ew-cli sweep run — all CTC/pipeline/oracle classes passed; the sweep's only
      real catch (44 wholesale DictionaryManagerTest/WordPredictorTest failures) was the
      e0f757ca UserVocabulary cap lambda calling throwing globalConfig() — fixed 2b24b95c,
      confirmed on-device 44/44 + gates re-green. Seam audit (settings UI / backup / orientation /
      language+layout): 3 SOUND, Q4 bugs H1 (contractions committed as dont/im), M1 (non-en empty
      bar) , M2 (mode-keyed provenance) all FIXED fb77b422 (+27 tests, 1907 pure green).
- [x] **Ship-model + fixture pairing VERIFIED and gated (2026-08-15)**: the asset is the
      Phase-M ship artifact (sha `84718e6e…`, landed 3b9dd666 — NOT the superseded
      `resbn192i_s1234_fp16w`, which is byte-size-identical at 3,052,318 B but sha
      `d55624cc…`), and both fixture copies are the **ship-preset** regeneration
      `phaseM_kd_fresh_w1_fp16w_golden.json` sha `2a449c4f…` (the earlier 140,480-byte cut was
      generated at E1 and is superseded, PHASE_M §11.1). The fixture-and-preset rule is now a
      **pure-JVM gate**: `CtcParityTest.fixture_model_and_shipPreset_travelTogether` hashes the
      asset against `source_onnx_sha256`, compares the fixture `preset` term-by-term against
      `tunedV2`, checks every beam case decodes at that preset, and pins the two fixture copies
      byte-identical. Device half (`CtcEmissionModelParityTest`, `CtcLatencyGateTest`) still
      needs ew-cli on the Termux device — not runnable on the WSL checkout.
- [x] **Per-language decode preset axis (plan O10) — IMPLEMENTED, then SUPERSEDED by the
      scale-keyed form (2026-08-15 → 2026-08-16)**: `CtcScoringParams.presetFor(language, …)`
      + `language` in `CtcEngineAdapter`'s decoder memo key, so a language switch cannot
      silently reuse the previous λ. This axis was built twice, in parallel, on two
      checkouts — once language-keyed (`ru` → an E1-based preset, everything else →
      `tunedV2`) and once **scale-keyed** (λ chosen from the language's
      `CtcLanguageSupport.LexiconSource`). The scale-keyed one shipped: it generalises, so
      every CKDT-scale language gets λ 2.0 without being named, and it is what the fr/de/es
      enablement below rides on. No new pref, no SETTINGS_DEFAULTS change.
      `tunedRuCkdt()` survives as a **recorded, unwired** datapoint (E1 base with λ 1.1→2.0,
      ≈ +1.2 in-dict ru t1, PHASE_J §6.9 — **val-only, permanently**). It is deliberately
      NOT what `presetFor("ru")` returns: the two sweeps agree on λ and disagree on γ/β/
      γ_prune because they were run around different base presets, so a ru ship starts with
      a FOOTING decision, not a λ lookup (pinned by `CtcLanguagePresetTest`). λ = 2.0 still
      needs re-confirming with user-dictionary entries present before any ru ship.
- [x] **CTC for French, German and Spanish + a widened layout gate (2026-08-16)**: the
      en-only gate is GONE. `CtcLanguageSupport.SUPPORTED` now carries en (en_enhanced JSON
      scale, λ 4.0) + fr/de/es (CKDT `.bin` at `255 − rank`, λ 2.0), each read through
      `CtcCkdtLexicon` and projected onto the a–z decode alphabet by `CtcAzProjection` with
      the accented form retained for display (`cafe`→`café`, `nino`→`niño`). The English
      layout gate widened from QWERTY to any Latin layout, so Dvorak/Colemak get CTC.
      it/pt/sv were held back that day on DATA, not effort: HuggingFace
      `futo-org/swipe.futo.org`
      config `swipe-5` has **zero rows** for those languages, so they cannot be swept or
      model-validated — do not re-attempt expecting to find a corpus. **They were enabled
      anyway on 2026-08-18 (`9a6ffdd2`) as `CtcLanguageSupport.PROVISIONAL`**, on the
      scale-transferred λ and against a geometric fallback that has no bar either; the
      zero-corpus fact above is unchanged and is why their tier can never rise without new
      data. λ evidence:
      `docs/eval/2026-08-15-ctc-per-language-lambda.md`.
- [x] **SWIPE contractions scoped to the ACTIVE decode language (2026-08-16)** — swipe path
      ONLY, see the tap caveat below. English contractions no longer leak into non-English
      slates: `SwipeContractionPolicy` gates the overlay by base subtag and both the
      geometric and CTC adapters load through `ContractionManager.loadSwipeDisplayMappings`,
      which DROPS the previously-loaded set before loading the target language's. Real
      German contraction data landed; the fr/it bundled files are pinned by test at their
      current live-entry counts (fr 206 of 27,494; it 116 of 22,474) so the pollution is
      visible and cannot grow.
      ⚠️ **This did NOT close the section-C tap bug.** There are two `ContractionManager`
      instances with two different loaders: the adapters construct their own and call the
      language-scoped `loadSwipeDisplayMappings(language)`
      (`CtcEngineAdapter.kt:555`, `GeometricEngineAdapter.kt:203`), while
      `ManagerInitializer.kt:84-85` constructs the instance injected into
      `SuggestionHandler` and calls the UNGUARDED `loadMappings()` — the English-base
      loader, for every language. So the TAP path still leaks (German "im"→"I'm").
- [x] **Web demo runs the shipped CTC engine** (`ctc_app`) behind a golden-fixture parity
      gate, and the v1.6.0 release notes were rewritten for the true scope (three swipe
      engines, not one). Also fixed: the learning stores crashed on Android 5.0–6.0 —
      minSdk is 21 but the code used Java-8 `Map` default methods.
- [ ] Manual QA per plan §4.5 before any v1.6.0 tag (first-swipe warmup, long-word feel,
      non-Latin hedge, non-served-language fallback-to-geometric, don't/I'm contraction display, provenance
      label, thermals). Tag only on explicit user go.
- [ ] ~~**Neural+geo rank fusion**~~ — dead 2026-08-18: the neural engine is gone. A CTC+geo
      rank fusion is still theoretically available and would need its own oracle round.
- [ ] Future, recorded and NOT scheduled — all documented in `docs/specs/ctc-swipe-engine.md`:
      **"max accuracy" pair mode** (`v2pair-s1234`: a 2nd ONNX member + per-frame probability
      averaging before the beam, 4.39 MB total = **+1.5 MB per ABI**, two sessions, 1.79 ms vs
      0.83 ms; 11/11 campaign bars on **all five seeds** but **val-only PERMANENTLY** — it was
      deliberately never decoded and the seal is spent; recipe is trustworthy because pair
      compatibility is trained in via a KL coupling term at weight 0.3, 6/6 pairs at 98.05–98.33 %
      agreement vs the `--pair-weight 0` control's 92.09 % and collapsed mix — unlike
      `mix2-i8f16`, whose one-off recipe did not reproduce; it is also the teacher the shipped
      model was distilled from. Adopting it would touch: 2nd asset+session in the adapter, an
      averaging `CtcEmissionModel` decorator at the `CtcSwipeDecoder` seam, a regenerated
      two-member fixture (the `source_onnx_sha256` field is already an array), a preset answer
      for averaged emissions, and both device gates). Also: 21.8 KB rescorer, contract-v2 T′=64,
      two-phase preview decode, user-dictionary alpha-boost with cap (plan §7.3), relaxing the
      en-only gate (O5).
- Reference eval: `docs/eval/2026-07-24-test2400-head2head.md` (superseded as the best-engine
      record by the CTC test-validated numbers above) + `docs/eval/2026-08-06-offline-decoder-speedup.md`.

### C. Older still-open (from the log below — not touched this session)
- [ ] **P2 non-en tap contraction bug** (German "im"→"I'm" top, loses "im"): `SuggestionHandler`'s
      ContractionManager loads en contractions for every language, unguarded — mirror
      OptimizedVocabulary's per-language isolation. Details in the 2026-07-23 verification note below.
      **STILL OPEN after the 2026-08-16 swipe fix, and the machinery to close it now exists.**
      Root cause is narrower than it looks: `ManagerInitializer.kt:84-85` builds the
      `SuggestionHandler` instance and calls the unguarded `loadMappings()`, while the swipe
      adapters build their own and call `loadSwipeDisplayMappings(language)` — same class,
      two instances, two loaders. Fix is to route the tap instance through the
      language-scoped loader (and re-load it on language change, as
      `PreferenceUIUpdateHandler.kt:127` already does for the unguarded one), NOT to write
      a second policy. Guard rails already in place: `SwipeContractionPolicy.usesEnglishBase`
      and the per-language bundled data + counts pinned by `BundledContractionDataTest`.
- [ ] 42 pre-existing **Compose-UI test flakes** (activity-resolution, infinite-animation idle timeout,
      scroll-reach) — separate CI-stability tech debt, fail on `main` too, not caused by this session.
- [ ] Older gated items (unchanged): R8 release flip (device soak), git-history rewrite (gated on
      F-Droid v1.5.0 publish), JCUKEN real-corpus replay (off-Hub). See the ✅ log below.

---

## ✅ Context-LM wave COMPLETE (2026-08-06, commits 997d8f78 → 295edc43 → f6824477)
- [x] **Persistent context LM** — BigramStore/TrigramStore singletons, language-keyed
      (`bigrams_json_<lang>` / `trigrams_json_<lang>`), `persist/DebouncedPersister`
      (5s debounce / 30s max) write-back; legacy blob migration; UserVocabulary save-storm
      fixed; trigram→bigram backoff in `ContextModel.getNextWordCandidates`.
- [x] **MASTER privacy gate** — `on_device_learning_enabled` (default ON, opt-OUT) +
      `LearningGate` chokepoint: ALL learn paths write-gated (bigram/trigram, personalization
      vocab, selection adaptation, swipe-ML) AND read paths inert with master off;
      `IME_FLAG_NO_PERSONALIZED_LEARNING` honored per-field; forget-on-disable dialog;
      closed the ungated UserAdaptationManager gap.
- [x] **Opt-in next-word prediction** — `next_word_prediction_enabled` (default OFF),
      `NextWordPredictor` (floors freq≥2 / prob≥5%, dict/user-vocab filter), 4 call-sites
      (space-complete, tap-chain, swipe-append ≤2, cursor-park), bar-generation staleness
      guards, backspace dismissal, sentence-boundary context reset.
- [x] **Transparency** — `SuggestionProvenance` (SuggestionOrigin per bar entry,
      `UnifiedScore.combine` = single score implementation + breakdown), long-press
      provenance sheet, opt-in `suggestion_provenance_markers`; `context_source` +
      `personalization_weight` knobs.
- [x] **Learned-data manager** — `LearningDataSection`: per-language counts, browse/delete
      phrases + words, bulk forget; learned n-grams + vocab ride Backup & Restore.
- [x] All 20 independent-review findings resolved (f6824477): H2 swipe-alternates
      regression, H3 adaptation read gate, M3 window-replay inflation, M5 incognito,
      M6 generation guards, races (LearnedStoreForgetRaceTest), LearningWiringDriftTest.
- [x] Docs (2026-08-06): `docs/specs/context-learning-and-next-word.md` (canonical spec +
      UX walkthrough), wiki `typing/next-word-prediction.md` (+ paired spec), privacy /
      input-behavior / autocorrect wiki updates, ARCHITECTURE_MASTER §6.5-6.7,
      SETTINGS_MAPPING/COMPARISON, README.
- DEFERRED (documented, not scheduled): cursor-park reads session context only (L5 —
  no InputConnection editor scan); trigrams not individually browsable (bulk clear only);
  backup restore repopulates learned stores with master off (L7 out-of-scope by design);
  hybrid swipe mode provenance-tagged NEURAL_BEAM.

## ✅ FUTO decoder eval + CTC engine decision COMPLETE (2026-08-06)
- [x] Same-split head-to-head (2,400 test + 9,918 held-out val): neural/geo/FUTO floor +
      Viterbi-beam ceiling; contraction-lexicon fix (a-z normalize) measured; fusion GO
      on every stratum. `docs/eval/2026-07-24-test2400-head2head.md` + companions.
- [x] Offline decoder speedup: **adopt neither** — XNNPACK EP 0.80× (slower, partition
      copies), int8 no-op (decoder already int8-dynamic-quantized). Bit-identical outputs.
      `docs/eval/2026-08-06-offline-decoder-speedup.md`.
- [x] FUTO engine integration decision: .pte→ONNX infeasible; ExecuTorch-in-app costly;
      **retrain own CTC → ONNX recommended** (license-clean).
      `docs/history/audits/2026-08-06-futo-engine-integration-decision.md`.
- [x] `swipe/ctc/` design-only module landed (decode+featurize+trie, pure-JVM tested, NOT
      wired; blocked on CTC model export) — `docs/specs/ctc-swipe-engine.md`; training
      guide for GPU box: `docs/guides/train-ctc-swipe-model.md`.

## 🔜 NEXT — geo-engine queued implementation (state as of 2026-07-20 context-clear)
- [x] **Local-corpus replay (neural-vs-geo bridge) DONE 2026-07-21** —
      `GeoLocalCorpusReplayTest` (`-PgeoFull` + local-cache gated) replays ALL 8,607 REAL
      en/QWERTY swipes from `~/storage/shared/Download/combined_english_swipes_test.jsonl.txt`
      (the NEURAL model's held-out test set) through the shipped engine on the repo-authoritative
      `qwerty_english` grid (26 centroids from `tools/test_cli_predict.py`, 360×215px canvas
      reconciled from measured extents — NOT srcs XML). Converter `scripts/build_local_corpus_replay.mjs`
      → `~/.cache/cleverkeys-test/combined_english_swipes.jsonl.gz` (DATA local-only; 0 rows
      dropped — corpus already clean; apostrophe class 0 but sub-tallied). Geometry sanity:
      start-key 73.1% / end-key 66.4% (median start dist 14.3px < 36px pitch = adjacent-key
      noise, NOT bad grid) + 88.7% per-word letter coverage. **A/B over 8,521 in-dict traces
      (99.0% cov): A(shipped) 55.2/68.0/71.7 (t1/t3/t5) recall 82.8% vs B(pre-fix) 53.3/64.6/67.6
      recall 76.5% → Δ +2.0/+3.5/+4.1/+6.3, A≥B on EVERY metric & stratum** (biggest A/B deltas
      of all 3 corpora). This corpus is ~20pts HARDER than FUTO (75.2/85.4/87.9) — it's the
      neural set (ONNX ~53% top-1). Bridge headline: **zero-training geo (55.2%) ≈ trained neural
      (~53%) on identical inputs.** Neural side of the head-to-head deliberately NOT implemented
      (Phase-7/WP9). PROVISIONAL floors ~4pts below A + A≥B−1pt guard. Full suite 1654 green.
      Spec As-Built § "Real-corpus replay — LOCAL COMBINED CORPUS".
- [ ] JCUKEN real replay: still blocked on corpus (NOT on HF — verified; Yandex Cup 2023
      is off-Hub; proshian/neural-swipe-typing repo has acquisition pointers).
- [ ] OQ-8 (Dvorak direction-channel closer): DE-PRIORITIZED — real Dvorak top-3 79.9%
      clears the 0.78 floor; synthetic-only gap. Revisit only with real evidence.
- [x] **Neural half of the head-to-head DONE 2026-07-21** — SAME 8,521 in-dict traces decoded
      through the CURRENT production ONNX models (`tools/test_cli_predict.py` extended in place
      with `--corpus` mode; onnxruntime 1.27.0 under proot-distro Ubuntu; signatures verified,
      beam=8, position-only per corrupt-t handicap; 0 errors, 106 min). **Neural RAW
      47.9/57.4/60.9, DICT-FILTERED 56.7/62.2/62.9 vs geo A 55.2/68.0/71.7** — supersedes the
      "~53%" 100-sample anecdote. STRONGLY COMPLEMENTARY by length: neural wins 2-3
      (66.0 vs 42.1 top-1, +23.9), geo wins 7+ (59.4 vs 47.2 top-1, +12.2; +20.9 top-5) and all
      top-3/5 depth (neural candidate exhaustion: filt top-5≈top-3). Velocity probe (500, prod
      formula ms-scale clipped): 49.4 vs 49.0 pos-only — no signal, no catastrophe. WP9 router
      implication: length-aware routing (neural ≤6 / geo 7+) or rank-merge beats either alone.
      Spec § "Neural head-to-head (local corpus)". Per-trace results LOCAL-ONLY at
      `~/.cache/cleverkeys-test/neural_head2head_pos_beam8.jsonl`.
- [x] **Corrected head-to-head: PRODUCTION-equivalent neural decode DONE 2026-07-21** — the
      bare decode above was not apples-to-apples (geo ran its full pipeline, neural a partial
      one). `tools/test_cli_predict.py` extended in place with `--production`: faithful port of
      the on-device English path — trie-CONSTRAINED beam (width 6, α=1.4 length-norm,
      `BeamSearchEngine.kt`) + `OptimizedVocabulary.filterPredictions` rerank
      (0.80·conf + 0.114·freq, tier boosts 1.0, dict-fuzzy rescue, top-10). Audit findings:
      prefix boost is a NO-OP for en (`loadFromAssets("en")` unloads; no en.bin asset);
      strictStartChar off by default; swipe-stats gates inert (SwipeInput built with empty
      touchedKeys). Full 8,521-trace rerun (62.5 min, 0 errors; bare columns reproduced
      bit-identically): **PRODUCTION 53.7/63.2/66.7** vs bare-filt 56.7/62.2/62.9 vs geo A
      55.2/68.0/71.7 — top-1 −3.0 but top-3/5 +1.0/+3.8 (trie fixes candidate exhaustion:
      top-5>top-3 now). Verified faithful, not a port bug (probe demotions are NN-confidence
      driven, e.g. otello 0.70 vs own 0.19). **Router implication REVISED: geo now leads
      overall top-1 (+1.5) and all depth; neural keeps 2-3 (+21.6 top-1); 4-6 near-tie;
      split becomes neural ≤3 / geo 4+ (or rank-merge)** — old "neural ≤6" was a bare-decode
      artifact. Spec section rewritten (old neural column relabeled "bare decode
      (underrepresents production)"). Per-trace LOCAL-ONLY at
      `~/.cache/cleverkeys-test/neural_head2head_production.jsonl`.
- [ ] Phase 7 (optional, gated): neural characterization golden file (`GeoNeuralCharacterizationTest`
      consistency oracle) — the head-to-head above provides the evidence base; golden-file
      generation for a CI-checkable consistency assert remains open.
- [x] WP9 wiring COMPLETE: step 6 (single pipeline) + steps 7-9 (geo router/adapter/oracle)
      ALL LANDED 2026-07-21, plus same-day v1.1: `swipe_engine_mode` selector
      (neural|hybrid|geometric, default neural) with full Settings UI — section renamed
      "👆 Swipe Typing" (22 locales), Prediction Engine dropdown, neural sliders moved to
      Full Neural Settings only; + Full Geometric Settings screen (GeometricSettingsActivity:
      geo_max_results / geo_frequency_weight / geo_endpoint_inset_kw, adapter rebuilds engine
      on change). Remaining: phase-2 QWERTY-en rank-merge experiment.
- Hard-won this round (also in project memory `geo-engine-datasets` file): HF datasets-server
  `/filter?where="col"='val'` endpoint slices big datasets server-side (rare-slice fetch in
  ~30 reqs vs 592); FUTO swipe-5 = multi-layout run (layout/language/dual_finger cols +
  official layout JSONs at swipe-5/layouts/); corpus caches at
  `~/.cache/cleverkeys-test/futo_*.jsonl.gz` (regenerate via scripts/fetch_futo_*.mjs).

## ✅ Web-demo neural pipeline parity audit + fix (2026-07-21, web_demo/ only)
- Audited `web_demo/demo/index.html` + `swipe-vocabulary.js` against the production Kotlin
  (BeamSearchEngine/PrefixBoostTrie/OptimizedVocabulary/PredictionPostProcessor/
  SwipeTrajectoryProcessor) with shipped Config defaults. Headline gaps FIXED:
  (a) NO vocab-trie logit masking (beam was unconstrained) — ported applyTrieMasking incl.
  EOS-only-if-word + masked re-log-softmax (idempotent on the model's log_probs);
  (b) NO length normalization / real confidences — ported GNMT normFactor (alpha=1.4),
  convertToCandidate confidence + 0.01 threshold (UI previously FABRICATED confidences
  1.0−0.1·rank); (c) rerank formula was 0.6/0.4 log-freq — now (0.8·conf+0.2·0.57·freq)·boost
  with (raw−128)/127 byte-score normalization, rank tiers 100/3000, min-freq gate
  max(len-floor, 0.01); (d) nearest keys were DOM hit-tests (PAD in gaps) — now KeyboardGrid
  port per point; accel off-by-one (started i=2 not i=1) + accel-from-clipped-v fixed;
  zero-pad parity. Beam loop: token-seq dedupe, low-prob prune, adaptive width @12,
  score-gap 80 @12, finished≥beamWidth stop (was ≥3@10). Defaults beamWidth 6 / maxLength 20.
  Stale 52k dict → APK's 98,140-word en_enhanced.json. PREFIX BOOST = correctly N/A for en
  (production unloads trie for "en"; assets ship no en.bin) — documented no-op hook at the
  masking site. Verified: headless node VM smoke running the SHIPPED inline JS + real ONNX
  (onnxruntime-web wasm) — 7/7 synthetic swipes top-1 (the/hello/keyboard/dont/world/this/about).

## ✅ Multi-language dictionary regeneration — evidence classifier ported, DONE 2026-07-20
`build_en_wordlist.py` → `scripts/build_wordlist.py` (LANG_CONFIG, 14 langs; `--lang en`
bit-identical — keep 98,140 + identical reason-Counter). Regenerated: bundled es 50k,
fr/de/it/pt/sv 25k→40k; langpacks nl 40k, ru 50k (re-curated), el 39,860, tr 40k,
id 28,637, ms 25,861, tl 27,922 (Tier-D corpus ceilings), sw determinism-fixed. Oracle
tiers A–D per `.claude/skills/dictionary-pipeline/SKILL.md`; AOSP snapshots + sha256 in
`scripts/data/PROVENANCE.md`; As-Built in `docs/specs/typo-drop-rescue-pipeline.md`.
Validation: full suite OK (1653), geo synthetic fr/de/ru re-measured (ru improved all
tiers; fr/de SLOPPY dips root-caused as sample-composition — see GeoAccuracyThresholds),
real-corpus coverage azerty 87.0→89.6 / qwertz 84.0→87.5 / german 84.5→87.9, spanish
accuracy improved outright, en controls bit-identical; multi-layout floors re-set at
measured−4pt (GeoRealCorpusMultiLayoutTest comment carries before→after).
Open: non-EN allowlists seeded empty (curation via `cleverkeys-dictgen-<lang>-*` review
artifacts); el ships σ-final forms (wordfreq casefold, documented); BRITISH_RULES/NLTK/
held-out eval remain EN-only.

## ✅ Geometric swipe engine (standalone) — spec approved + IMPLEMENTED 2026-07-20
Spec: `docs/specs/geometric-swipe-engine.md` (SHARK2-style, layout-agnostic, zero-training,
pure-JVM `swipe.geometric` package; NOT wired into live pipeline — WP9 stays deferred).
- [x] Phase 1 — Geometry core + fixtures (6a7f08f10)
- [x] Phase 2 — Projection tiers, templates, CKDT/JSON/ru-zip dictionary loaders (4afb333d)
- [x] Phase 3 — TemplateIndex/TemplateCache/CandidatePruner (+memory assertion) (0985aea6)
- [x] Phase 4 — Preprocessor, PathScorer, CandidateRanker, engine facade (d41944d3)
- [x] Phase 5 — Synthetic trace generator + accuracy harness (d20d6c9a)
- [x] Phase 6 — Tuning, FINAL threshold ratchet, adversarial + perf benches, -PgeoFull (b260b8be)
- [ ] Phase 7 (optional, gated) — neural characterization golden file
- [x] Audit-remediation round 2026-07-20: TemplateIndex collapse-scratch overflow fixed
      (AIOOBE at 66+ collapsed keys / wrong lastKeyId at 65), decode() NaN/Inf trace guard,
      over-128-kw templates gracefully excluded (was a require() throw reachable from decode),
      ambiguity ceiling now measured + asserted (CLEAN top-1 ≥ ceiling−3pts), SLOPPY top-1 +
      SLOPPY prune-recall floors enforced under -PgeoFull, engine-level 4-thread
      decode/warmUp/evict stress test, resampler/corner-detector duplicate-copy pin tests,
      path-collision census (-PgeoFull), memo hit-rate measurement fixed (LRU-saturation
      miscount), dtwBand enforced 0 (reserved), LayoutGeometry aspect/kw validation,
      purity-scanner string-literal awareness + NUL byte fix, PROVISIONAL→FINAL label sweep,
      spec As-Built Notes appendix + Status flip. Deviations noted: SLOPPY top-5 0.82,
      whole-pruner recall floors (see spec § As-Built Notes).
- [x] RESOLVED 2026-07-20 — geoFull SLOPPY decision (was: en/weird 64.5% + en/Dvorak
      75.8% vs 0.78). Executed `docs/history/audits/2026-07-20-geo-sloppy-research.md`:
      **Step 0** (new `GeoSloppyPruneRecallTest`, -PgeoFull) measured the attribution —
      weird PRUNER-limited (recall 80.2% vs 93.3% QWERTY), Dvorak SCORER-limited
      (recall 92.9% healthy, short same-row reordering). **Fix = 3 levers, all
      regression-grid-validated**: `endpointInsetKw=0.30` (recall), `directionPenaltyWeight=0.30`
      (CLEAN-safe scorer signal — the location tunnel was REJECTED as a default because it
      regressed QWERTY CLEAN 98.1→95.6%), `maxCandidatesScored 800→1200` (restores TYPICAL
      cap-survival ≥99% after the inset union). QWERTY SLOPPY improved on every tier
      (top-5 84.2→85.7% clears the aspirational 0.85). **Outcomes**: en/weird → documented
      fixture floor `WEIRD_SLOPPY_TOP3=0.66` (measured 68.5%, top-5 ceiling 74.3% — 0.78
      intrinsically unreachable; adversarial fixture per research §3); en/Dvorak → floor
      NOT lowered (real layout), documented KNOWN PARTIAL at 75.8% (only the CLEAN-breaking
      tunnel reaches 78.2%, by a brittle 0.2 pt) — OQ-8 direction-channel-at-higher-weight
      is the tracked CLEAN-safe closer. Numbers/decision trail in the spec As-Built Notes
      addendum + `GeoAccuracyThresholds`.
- [x] Real-corpus REPLAY (non-circular check) DONE 2026-07-20 — `GeoRealCorpusReplayTest`
      (`-PgeoFull` + local-cache gated) replays 3912 REAL FUTO swipe-1/test human swipes
      (MIT) through the shipped engine on the OFFICIAL FUTO `qwerty.json` geometry (per-key
      rects, letter-area, no bottom row; committed at `src/test/resources/layouts/`).
      Sample fetched by `scripts/fetch_futo_replay_sample.mjs` to a local cache (data not
      committed). Coverage 97.8% vs the 98k en dict. **A/B result — this week's SLOPPY
      tuning is NOT circular**: A(shipped endpointInset=.30/dirPenalty=.30/cap=1200) 75.2/
      85.4/87.9 (t1/t3/t5) + prune-recall 93.0% vs B(pre-fix 0/0/800) 74.6/84.3/86.3 +
      90.6% → Δ +0.6/+1.1/+1.6/+2.4, A≥B on every metric & every length stratum (no
      CRITICAL A≤B). Real is ~8-12 pts under synthetic TYPICAL (harder, near-SLOPPY);
      −4.9 pt gap to the paper's ~80.05% SHARK2 QWERTY anchor. PROVISIONAL floors ~4pts
      below measured + A≥B−1pt guard. Numbers in spec As-Built § "Real-corpus replay".
- [x] Real-corpus REPLAY on NON-QWERTY layouts DONE 2026-07-20 — `GeoRealCorpusMultiLayoutTest`
      (`-PgeoFull` + per-layout local-cache gated) replays REAL FUTO **swipe-5/train** human
      swipes on the layouts the engine actually serves: dvorak/en, azerty/fr, qwertz+german/de,
      spanish/es (per-row `layout`/`language`/`dual_finger` cols; single-finger + lang-matched).
      Sample by `scripts/fetch_futo_multilayout_sample.mjs` (local cache, data not committed);
      OFFICIAL FUTO layout geometries committed at `src/test/resources/layouts/futo_<layout>.json`.
      **A/B over 10,429 in-dict real traces — A≥B on EVERY metric of EVERY layout (non-circular
      confirmed for the production regime):** dvorak 76.8/79.9/80.4, azerty 78.2/91.1/94.2,
      qwertz 77.3/88.7/91.3, german 71.8/82.5/85.2, spanish 73.4/86.1/88.5 (t1/t3/t5). Coverage
      dvorak 96% / spanish 93% / fr+de 84-87% (smaller 25k dicts → higher OOV, reported).
      **DVORAK VERDICT (OQ-8): real top-3 = 79.9% ≥ 78%** → synthetic SLOPPY (77.0%) OVERSTATES
      Dvorak difficulty; OQ-8 urgency DROPS (scorer gap is a synthetic-noise artifact, not a
      real-world defect) — OQ-8 stays tracked but de-prioritized. ß untypeable (no NFD, no key)
      → counted+reported (0 in sample); accents é/ä/ñ project via NFD/alias tiers. PROVISIONAL
      per-layout floors ~4pts below A + A≥B−1pt guard. Spec As-Built § "Real-corpus replay —
      MULTI-LAYOUT".
      JCUKEN (ru) replay: **CONFIRMED not on HuggingFace** (FUTO swipe-5 has no Cyrillic layout
      rows; Yandex Cup 2023 corpus is off-Hub) — still deferred (evaluation-only, Non-Goal 4).
- [x] Follow-ups DONE 2026-07-20 (fixed directly per user, no issue filed): README en row
      52k→98,140 (binary-verified all bundled counts); grek_qwerty `script="latin"`→`"greek"`
- [x] NOTE from lint session: LayoutProjection's UnicodeScript gate crashed API 21-23 (NewApi);
      rewritten as UnicodeBlock (purity-compliant, GeoProjection/Accuracy suites green) in e92c948e.

## ✅ Translation review + warning burn-down + WP9 oracle (2026-07-20 cont., 7a9bf03c..d54109d1+)
- **21-locale native review** (5 Sonnet agents): 96 corrections — fr paste-as-plain-text said
  "Copier", es PageUp/Down swapped, ZWNJ translated as its opposite in 4 locales, tr debug notes in
  TalkBack labels, lv/uk wrong-register action keys, clipboard_remove_confirm asked to delete the
  whole clipboard in 7 locales. Commit 7a9bf03c.
- **Warning burn-down** (3 Opus): 1544-entry baseline → 113 remaining. DefaultLocale 64 (ROOT vs
  getDefault per-site, JSON-export ROOT load-bearing), Autoboxing 104, UnusedAttribute 82 targetApi,
  DirectBoot @TargetApi rescope saved a latent API 21-23 crash, debug swipe-log moved off hardcoded
  Termux path (DebugLoggingManagerTest stubs filesDir now). Commit d54109d1. Wave-2 agent running
  for the final 113 (HardcodedText 58 triage + SetTextI18n 37 + tail).
- **WP9 oracle SHIPPED** (design 3a7a402e): PipelineCharacterizationTest 31 instrumented +
  PipelineOracleJvmTest 15 pure; 5 ORACLE-FLIP divergence pins (possessives/password/prompt-guard/
  shift-location/ML-split) tied to R-1 steps 3-5; pinned real quirk: augmentPredictionsWithPossessives
  yields "Book's's" (no ends-with-'s guard) — TODO post-unification. Suites: 1621 pure + 299 mock OK.
- **Parallel-session collision**: concurrent sessions share this working tree; an uncommitted fix
  was clobbered by a checkout. Lesson recorded in CLAUDE.md header: commit immediately.
- **LINT DEBT: ZERO (3c6d6916).** Wave-2 landed (48 new strings × 21 locales, tools:text
  placeholders, performClick overrides, DrawAllocation hoists, -v21 merge). lint-baseline.xml
  regenerated EMPTY — `lintDebug` → "No issues found." with abortOnError=true. From 1544
  baselined issues (656 errors + 888 warnings) to 0 masked, all real fixes.
- **ew-cli full run DONE**: 1441 tests, only 2 failures = my own oracle pins that the DEVICE
  disproved (static map wrong twice): dictionary carries possessive forms so "book's" surfaces on
  every path (D1 delta is augmentation-function-only, swipe-path pin stands); cursor-sync posts
  NOTHING for unknown words (exact-add neutralized by isInDictionary '?: true' + isNotEmpty guard)
  — a REAL missed divergence, now ORACLE-FLIP(step 5). Re-pinned; targeted rerun 31/31 green.
  **WP9 step 2 (characterization oracle) COMPLETE.**
- **R-1 STEP 3 DONE** (b8c24a9d): shift/caps transform on SuggestionHandler companion (static —
  IC constructs before SH), state rides the swipe request's PredictionCallback closure; IC fields
  kept only for onSuggestionSelected indicator-clear (delete at step 6). Oracle harness re-seamed
  same-commit, assertion values unchanged; targeted ew-cli 31/31 green (run b713a993).
  Next unification step: **step 4** — reroute swipe auto-insert to SH (possessives+password guard
  gain swipe; flips 2 oracle pins; feature-flag per plan).
- **R-1 STEP 4 DONE** (first behavior-changing step): swipe result path reroutes IC→SH behind
  debug pref `Config.unified_swipe_pipeline` (DEFAULT TRUE; `Defaults.UNIFIED_SWIPE_PIPELINE`,
  loaded from `"unified_swipe_pipeline"`, classified in `SETTINGS_DEFAULTS` — drift-test safe).
  New `SuggestionHandler.handleSwipePredictionResults` owns the BAR (case+shift transform,
  `augmentPredictionsWithPossessives` → D1, password-field guard → D2) and delegates the COMMIT
  back to extracted `InputCoordinator.autoInsertTopSuggestion` (byte-identical; `IC.onSuggestionSelected`
  untouched) — smallest change keeping commit-oracles 1/4/5/5b/9/11/12 byte-identical. **D5 (ML via
  MLDataCollector) DEFERRED to step 6** (kept IC commit holds the inline ML block; oracle skips D5's
  pin). Oracle flips: scenario 7 `passwordField_stillCommitsToday`→`passwordField_suppressedWhenNotOptedIn`
  (buffer ""); scenario 8 `possessivesAbsentFromBarToday`→`possessivesPresentInBar` ("book's" present).
  Added 2 legacy-path tests (flag FALSE → old behavior). Harness wires
  `setSwipeResultDelegate` + sets flag true. Wired in ManagerInitializer. NOT gradle-tested locally
  (orchestrator runs pure/mock + full ew-cli). ORACLE-FLIP(step 4) comments marked LANDED.
- **WP8 DONE** (717bbd19 + i18n commits): theme/CleverKeysTheme.kt single M3 source (KeyboardTheme
  now thin alias, zero call-site churn; ShortSwipe+ExtraKeys unified onto branded scheme —
  INTENDED visual change, worth an on-device glance; ThemeSettings keeps purple via override).
  70 Compose literals extracted, search index byte-identical (134 entries), 70×21 locales
  translated (93465c91 + follow-up). DEFERRED from WP8: ~130 index-sensitive section control
  title=/description= params (needs generator-aware batch), ~17 ColorAttributeRow labels,
  interpolated strings (need format-args), ~40 AppearanceSection slider descriptions.
- **R-1 STEP 4 LANDED + GATED** (7fe65a17): swipe results now flow through
  SuggestionHandler.handleSwipePredictionResults (bar presentation: case preservation, shift
  transform, +possessives D1, +password guard D2) with the commit engine kept byte-identical in
  IC.autoInsertTopSuggestion. Feature-flagged `unified_swipe_pipeline` (default TRUE, drift-test
  registered); legacy path pinned by 2 new oracle tests. D5 (ML capture via MLDataCollector)
  deferred to step 6 (would touch the kept commit path). FULL ew-cli gate: **1443/1443 green**
  (run 7082ad17). Also this round: full-tests + local release build both green pre-step-4
  (1650 pure/299 mock/1441 instrumented/BUILD SUCCESSFUL 3 ABIs), ew-cli timeout 30m→40m
  (suite outgrew it), SettingsActivityComposeTest search-hint resource fix.
- **R-1 STEP 5 LANDED (pending orchestrator gate)**: cursor-sync prediction rerouted from IC to SH
  under the SAME `unified_swipe_pipeline` flag. IC.onCursorMoved KEEPS bookkeeping
  (onCursorPositionChanged + 100ms debounce + synchronizeWithCursor(ic,language,editorInfo)); only the
  prediction+post phase (non-empty prefix) dispatches to new `SH.handleCursorSyncPrediction` →
  `updatePredictionsForCurrentWord` (the SAME pipeline typing uses, incl. the specialPromptActive
  guard) → R-7 resolved STRUCTURALLY (no new shared mutable state). Legacy `triggerPredictionsForPrefix`
  kept for flag-off/unwired. Deltas: exact-add now surfaces for unknown word w/ zero predictions
  (oracle 26 flipped: unknownWordPostsNothingToday → unknownWordShowsExactAdd); possessives = NO delta
  (dictionary-supplied on both paths, scenario 25 unchanged). Dual-apostrophe search restored in
  updatePredictionsForCurrentWord (no-op for letters-only typing path). New deterministic
  `oracle_cursorSync_doesNotClobberAutocorrectUndoPrompt` (scenario 18, was SKIPPED) + 2 legacy-path
  guards. Wired via ManagerInitializer.setCursorSyncDelegate. Files: SuggestionHandler.kt,
  InputCoordinator.kt, ManagerInitializer.kt, PipelineCharacterizationTest.kt, wp9 oracle doc,
  3-core-ime.md (R-7 marked RESOLVED). GATED: full ew-cli **1452/1452 green** (run 0a86ff66) incl. 4 new clipboard TDD tests. Committed 63ebf231.
- **Clipboard bug batch FIXED (TDD, 33c8bdcd)**: filter crash = wave-1 SwitchCompat under framework
  dialog theme (NPE at measure; reverted to framework Switch, documented); private-only filter was
  crash-masked, intact; private-copy PROCESS_TEXT chain verified + test-pinned (default-off by design;
  device: check selection-menu ⋮ overflow + restart target app after enabling); tab-icon tint = wave-1
  app:tint ignored by framework inflater (reverted to android:tint=?attr/colorLabel in clipboard/
  emoji/gif panes). ALSO: ew-cli 1.4.0 auto-update broke on-device (zstd JNI libpthread) — pin
  EW_VERSION=1.3.4 (skill updated, 5f482fce).
- **R-1 STEP 6 LANDED (2026-07-21)**: unification COMPLETE — IC's commit engine/cursor-sync
  pipeline/executor + dead CKS→bridge→SH legacy chain + `unified_swipe_pipeline` flag DELETED;
  swipe commit runs SH.onSuggestionSelected(isManualSelection=false); D5 ML via MLDataCollector;
  #82-for-swipe production semantic preserved in SmartAutoSpace (2 JVM pins flipped); oracle
  updated (4 legacy guards deleted, 5b rerouted, 16b deleted, 19 rewritten). Full JVM 1654 green;
  FULL ew-cli 1447/1447 green (949bdcf9 + gate).
  Details: wp9-pipeline-unification-oracle.md §"Step 6 — LANDED".
- **R-1 STEPS 7-9 LANDED (2026-07-21)**: SwipeEngineRouter (layout-routed v1) at the IC gate;
  GeometricEngineAdapter (KeyboardData→LayoutGeometry via a11y rect math, prod dictionaries +
  custom/disabled overlay w/ content-hash versioning, background warmup from onStartInputView);
  `geometric_swipe_engine` pref default OFF (no UI — debug-pref pattern). Oracle:
  SwipeEngineRouterTest (9 JVM) + GeometricSwipeOracleTest (6 instrumented incl. p95<150ms gate).
- **VERIFICATION 2026-07-23 (neural + tap contraction audit)**: NEURAL = defended (v1.1.88
  clears en contractions for non-en; freq>0.65 replace-vs-variant guard; paired guard at
  OptimizedVocabulary:463; minor: cached path clears en for non-en but non-cached keeps en
  fallback — guard covers both). TAP = two real bugs found:
  (a) FIXED: paired bases (well/were/hell/girls/states) polluted the non-paired map from BOTH
  sources → SH's transform REPLACED those real words in the bar (typing "wer" showed "we're",
  no "were"). ContractionManager.loadMappings now reclassifies paired bases out of nonPaired
  (contract-restoring); ContractionManagerTest pin flipped.
  (b) OPEN [P2]: non-en tap typing — PreferenceUIUpdateHandler ALWAYS loads en contractions
  for every language, and SH's updatePredictionsForCurrentWord injects/transforms via
  getNonPairedMapping UNGUARDED → German typing "im" (16th most common de word) shows "I'm"
  top + loses "im"; same for fr/it collisions NOT in the paired map. Geo path is already
  immune (ContractionOverlay ordinal guard). Design: mirror OptimizedVocabulary's isolation —
  SH's CM should load primary+secondary languages' contractions ONLY (en only when en is one
  of them), OR thread a WordPredictor frequency guard (scale 100-10000; neural 0.65 ≈ 6500)
  into the SH transform. Needs its own oracle round (hot typing path; multilang
  primary/secondary matrix; BackspaceUndoTest scans reference the injection patterns).
- **PROPOSED**: hybrid engine rank fusion (per-swipe RRF merge on QWERTY, wait-both timing,
  neural-timeout→geo fallback) — `docs/history/audits/remediation-plans/hybrid-engine-rank-fusion.md`;
  offline corpus-replay go/no-go gate BEFORE wiring; awaiting user sign-off.
- **NEXT (R-1)**: Termux-deletion DECISION (user-visible, separate) remains open.
- **WP8 FULLY COMPLETE** (bd8aafb3): the deferred index-sensitive batch — 285 control
  titles/descriptions/section headers/ColorAttributeRow labels/format-arg strings extracted
  (search index byte-identical, 134 entries), translated into all 21 locales (~5,985 entries,
  7 Sonnet agents + central hardening: 28 unescaped apostrophes, formatted=false for literal-%
  strings, en-dashes, SettingsSearchCoverageTest now stringResource-aware). lintDebug clean,
  empty baseline. Remaining WP8-adjacent (low priority): <plurals> for 2 count strings (TODO'd),
  conditional/dynamic description branches, non-control Text labels.
- **Parallel-session note**: geoswipe WIP GesturePreprocessor.kt carries 2 SuspiciousIndentation
  lint errors (uncommitted, their session) — likely semicolon-joined-statement false positives
  (same pattern defused in CleverKeysService); their next lintDebug will fail until addressed.
      + method.xml el subtype `script=greek` (pair-flip keeps ExtraKeys £/€ merge) +
      SwipeLayoutSupportTest Greek case now asserts isFalse (was codifying the bug).
      Note for geoswipe audit: LayoutProjection.kt:26 comment "grek_qwerty claims latin" is
      now stale (kept during impl to avoid conflicting with in-flight phase agents).

## ✅ Roadmap WP5+WP6 + R8 soak evidence (2026-07-20, commits 5b5d91dd..HEAD)
- **WP5 scope-cancel** (R-6): Pointers member scope + close() via onDetachedFromWindow;
  EmojiKeywordIndex.cancel() via CleanupHandler. **WP6-R2 render perf**: getMappingsForKey
  O(1) @Volatile immutable byKey index (was per-key-per-frame filter+associateBy),
  keyCodeLower cached at setKeyboard, hasCustomMappings early-out.
- **WP6-R3 SuggestionBar**: sealed Suggestion/SelectionRoute (dict_add:/exact_add: literals only
  in Suggestion.kt; wire format kept — List<String> hard-locked by RenderingTruth/ContractionFlicker/
  SuggestionStateMachine instrumented contracts), TextView recycling (index-stable pools, dedup
  preserved, 6 takeover modes clear pools), i18n suggestion_add_to_dictionary in all 21 locales.
- **Verified on-device**: FULL ew-cli suite **1410/1410 green** (baseline run 9e7d96dd).
- **R8 soak (gate evidence)**: shrink+optimize minified debug also **1410/1410 green**
  (run f1f1100a) with audited keeps. proguard audit closed a REAL gap (personalization pkg
  unkept while UserVocabulary Gson-deserializes List<UserWordUsage>). Tooling wall documented in
  proguard-soak-testkeep.pro: AGP doesn't applymapping the test APK + lib dedupe → obfuscated-app
  instrumented runs impossible ("No tests!"); soak uses -dontobfuscate. **Release R8 flip still
  gated on**: obfuscated manual smoke + F-Droid reproducible-DEX verification → USER DECISION.
- Remaining roadmap: WP8 i18n/theming unification, WP9 pipeline unification (DEFER, needs oracle
  + soak), WP10 strangler, git-history rewrite (gated on F-Droid v1.5.0 publish).

## ✅ Lint debt burn-down: 656 errors → 0 (2026-07-20, commits 29f790fb..2b13a2ff)
Full resolution of the baselined lint-error debt via 9 parallel Opus agents (4 fixers + 5 translators),
Fable orchestration + central verify. Baseline now warnings-only (511, was 1544 mixed).
- **Key insight**: all 292 unused strings were exactly the untranslated set — one deletion pass killed
  292 errors + 292 warnings. Remaining 126 strings translated into all 21 locales (~1900 entries).
- **Latent field bugs fixed** (were hidden in baseline): SlideBarPreference bare `min` resolving to
  ProgressBar#getMin (API-26 crash on 21-25 + wrong math), Character.UnicodeScript companion class-load
  crash on API<24 (PredictionContextTracker), 76 LongLogTag crashes (Log.isLoggable API<26), Keystore
  path un-annotated, backup rules structurally broken (42 Fatal — rewritten as strict allowlists:
  only theme/emoji aesthetic prefs back up; all sensitive data stays excluded).
- **Verified**: lintDebug 0 errors/0 warnings (511 baseline-filtered), compile green,
  runPureTests 1449 OK, runMockTests 299 OK. abortOnError=true stays on — new errors fail the build.
- **Remaining (phase 3, optional)**: 511 warning/info in baseline — top buckets UnusedAttribute 82,
  DefaultLocale 65, HardcodedText 58 (overlaps WP8 i18n extraction), TypographyDashes 39 (mostly
  hyphens in new translations), SetTextI18n 37, AutoboxingStateCreation 104 (info). 3 UnusedResources
  are false positives on generated raw/ resources (getIdentifier-loaded).

## ✅ Private-copy audit + remediation re-eval + grade-A push (2026-07-18)
Big multi-agent session (Fable audits/reviews/planning, Opus implementation). 16 commits.
- **#156 private-copy audit** (workflow code-review, 8 finder angles + verify): fixed a HIGH cut-leak
  (inline-edit CUT of a private entry bypassed the confirm gate, `ClipboardHistoryView.cutFromEditText`),
  rate-limiter backward-clock jam, `storeClip` cold-start NPE, silent over-cap feedback, DRY IME dispatch
  (`clipboard/PrivateCopyDispatch`), extra-keys binding — commit 1db22cd6b. Plus the design-vs-impl gap:
  `copy_private` was never wired into the command layer (624725d9b) and had no wiki docs (91ecf6d54).
- **Private-copy follow-ups**: 'Private only' filter across all tabs (2249dac0f); backup export
  private-data fixes — silent full-backup private loss, private media in plaintext ZIP, import component
  reconciliation, double passphrase resolution (dae96408b).
- **Fable remediation re-eval** (7/8 commits SOLID, crypto hand-verified): found + fixed F1 headless
  plaintext-import TOCTOU/fail-open (649441968), and F2/F3/F4 neural init-retry-backoff-never-engaged +
  post-shutdown session leak + stale-IC replay (2352989f1).
- **Grade-A batch** (roadmap docs/history/audits/2026-07-18-grade-a-roadmap.md): Turkish-i key mislocation,
  moveCursorSel guard, supportsRtl, PII log gating (de097df8a); ~4,120 LOC verified-dead-code deletion
  (de097df8a + 4c3d7ab72); Python dictionary-pipeline integrity — spell-oracle fail-loud, V2 truncation,
  reproducible langpack ZIPs (457a30d3b); eng-practices — lint gate abortOnError=true + baseline regen,
  versionCode overflow guard, AutoSpaceLogicTest→real seam, CI dedup (b7dfd5279).
- **TalkBack accessibility** (the audit's #1 grade lever, UI a11y 1/10): ExploreByTouchHelper virtual
  view tree, pure geometry + labeller (22 pure tests), ACTION_CLICK via Pointers for modifier latching,
  removed dead sticky_keys/voice_guidance toggles — commit 73315ece6. Plan: docs/history/audits/2026-07-18-accessibility-implementation-plan.md.
- **ew-cli full run**: first pass 1395/1405, 10 failures ALL pre-existing test-drift (V4→V5 asserts,
  a leaked backup passphrase making later exports encrypt, reflection signature drift, a >512KB payload
  over the Binder limit) — zero production regressions; fixed in 11988e519. Second full pass 1408/1410,
  only the 2 NEW a11y instrumented tests failing (test-env: dummy-node enumeration + ComposeKeyData not
  initialized) — fixed in 11f3e9eba; targeted re-run 5/5 green incl. realTouchSwipeStillReachesThe
  GesturePipeline (geometry extraction did NOT regress swipe). **FULL SUITE GREEN.**
- **DEFERRED to reach A** (honest ceiling this session ≈ B+): pipeline unification (needs instrumented
  oracle + soak), R8 re-enable (device soak + reflection-keep audit), git-history rewrite (18.4 GiB,
  gated on F-Droid publish of v1.5.0), architecture strangler (ConfigSnapshot, package reorg). Also
  smaller: WP5 scope-cancel, WP6 SuggestionBar perf, WP8 i18n/theming.
- **User rule recorded** (memory): Opus 4.8 subagents for code implementation, Fable for audits/reviews/planning.

## ✅ Encrypted backups SHIPPED (2026-07-17, commit 1114bb749) → docs/history/audits/remediation-plans/security-backup-encryption.md
Closes the exported-BackupRestoreActivity exfil/injection vector (audit #2) WITHOUT breaking
Termux `am start` automation — backups are AES-256-GCM encrypted so an attacker triggering an
export gets ciphertext and injection fails the GCM tag. Two-stage Fable-plan→Opus-code→verify:
**Stage A** pure crypto substrate `backup/crypto/` (Pbkdf2Sha256 RFC-2898 over Mac, CKENC1 AEAD
format, BackupCrypto AES-256-GCM + streaming; 35 pure tests, PBKDF2 checked vs JCE reference).
**Stage B** BackupPassphraseStore (Keystore-wrapped prefs), decrypt/encrypt seams in
BackupRestoreManager (encrypted import → byte-identical SettingsImportPlan, preview preserved),
BackupRestoreActivity fail-closed + plaintext-reject + default-off `--es passphrase` import
hatch + 2s rate-limit, SettingsValidation.INTERNAL_KEYS (4 new keys, drift-enforced), password
Set/Change/Remove UX + plaintext opt-out + decrypt-prompt, scripts/ckenc-decrypt.py, wiki.
Full suite green: **1440 pure / 261 MockK**; instrumented E2E **9/9 green on emulator.wtf**
(Pixel7/API34, verified real Keystore wrap + headless fail-closed/plaintext-reject).
REMAINING: optional Argon2id upgrade (kdf_id reserved); wire ew-cli into CI (EW_API_TOKEN).

## ✅ #156 Private copy/paste SHIPPED (2026-07-17, commits 520658ff5 + 168a2df9d) → docs/history/audits/remediation-plans/156-private-copy-paste.md
User picked private-copy/paste over at-rest DB encryption. Copy selection into CleverKeys' clipboard
WITHOUT it reaching the OS clipboard. Two entry points: in-IME COPY_PRIVATE key ("copy_private" 🔒⎘,
KeyEventHandler + Keyboard2View) and a PROCESS_TEXT toolbar activity (PrivateCopyProcessTextActivity,
exported+enabled=false opt-in, never setResult, rate-limited). Schema V5 (is_private+source_package,
sticky merge, COPY-propagated through pin/todo). Export option B (private excluded from plaintext,
in CKENC only). Panel 🔒 badge + confirm-before-OS-copy. SECURITY: never setPrimaryClip on the private
path — MockK verify(exactly=0) + non-vacuous instrumented adoptShellPermissionIdentity clipboard reads.
Verified: 30 pure + 7 MockK + **19/19 instrumented green on emulator.wtf** (Pixel7/API34). Full: 1470/268.
Also fixed a regression from d7377403c: globalConfig()→ISE broke TestConfigHelper + ~12 instrumented
NPE-catch sites → reverted to NPE-with-message (commit 520658ff5).
AT-REST DB encryption still DEFERRED (156-at-rest-clipboard-encryption.md: narrow anti-forensic gain,
large blind-index/V5-vs-V6 refactor). Clipboard DB has NO FTS (search is in-memory regex); content_hash
is 32-bit hashCode. Follow-ups for private-copy: private-only-tab UX, whether to exclude private from
history-monitoring entirely.

## ✅ Audit-remediation Tier 1–2 EXECUTED (2026-07-17) → docs/history/audits/2026-07-17-code-quality-audit.md
Fresh 7-agent code-quality audit (grade C+) then Fable-5-plan / Opus-4.8-code / central-verify
pipeline across 5 disjoint work-streams + a trimmed security stream. Verified compile-clean,
**1405 pure + 245 MockK tests green**, then committed as 6 conventional commits (bb5c1e8e0 neural,
68c7754a6 core-ime, d7377403c data/docs, dd831d5f9 ci/repo, b5033e67f docs/audit, 5c1dcdd6b security).
- **Neural:** per-swipe encoder tensor/Result leak closed (CloseOnceGuard + AutoCloseable
  EncoderResult); greedy EOS Result leak; predict/cleanup RW-lock; readBytes model load;
  retryable init. **Core-IME:** 5s main-thread busy-wait → EngineInitGate latch + non-blocking
  swipe replay; silent swipe-commit catch now logs+resets; PredictionTaskRunner executor shutdown
  wired via CleanupHandler; PII hot-path logs gated (vlog); Autocap coalesce. **Data/docs:** 12
  clipboard PII logs gated; v1→v2 migration rethrow; null-safe Config.globalConfig; CLAUDE.md/
  SECURITY.md/README doc-drift fixed. **CI/repo:** release.yml gated on runPureTests+runMockTests;
  ui-testing.yml de-theatered (real IME-smoke, correct .debug pkg); TestRunnerListDriftTest;
  ~119k dead LOC pruned (archive/, 2 obsolete *_character_quant.onnx APK-bundled models, stray
  artifacts); strip-repo-history.sh hardened (NOT run). **Security:** 10 internal activities
  de-exported; ClipboardMediaManager zip-slip guard confined to clipboard_media/ (tightened from
  filesDir after the on-device MockK test caught the looser guard); BackupRestoreManager bounded
  reads (32MB/entry) + MAX_IMPORT_ENTRIES.
- **Audit correction:** finding #4 (ew-cli) was overstated — the 1,371-test instrumented suite is
  real and run manually via ew-cli/emulator.wtf; the gap is CI-gating only (P1→P2).
- **DEFERRED (need decisions / larger):** backup-ENCRYPTION implementation
  (docs/history/audits/remediation-plans/security-backup-encryption.md — AES-256-GCM+PBKDF2, keeps `am start`
  automation; open Qs: mandatory-vs-opt-out plaintext, PBKDF2-vs-Argon2id, #156 at-rest sequencing);
  ew-cli CI job (needs EW_API_TOKEN secret); git-history rewrite EXECUTION (strip script gated on
  F-Droid publish of v1.5.0); R8 re-enable (needs soak); TalkBack a11y; UI i18n; pipeline
  unification; ConfigSnapshot; package reorg. Also: BackupRestoreActivity export stays open until
  encryption lands (per user: encrypt backups rather than lock down, to keep automation).

## ✅ Post-decomposition review EXECUTED (2026-07-13) → docs/todo/2026-07-13-post-decomposition-review.md
3-agent review of the July settings-decomposition + dictionary + autocorrect work. Real bugs found:
AC-1 (autocorrect min-freq default 500≠100 + slider 5000>SLIDER_MAX 2000), DICT-1 (gradle can
downgrade en bin V2→V1), DEC-1 (gif_enabled search gate incomplete), AC-2 (custom words blocked by
floor), + perf (weightedEditDistance no early-abandon/per-row alloc), dead state vars, docs. All P0/P1 + most P2 fixed across 9 commits (perf 8812a8cf0, AC-1 f179c50f3, DEC-1/2 935c6a117,
AC-2 a813969da, DICT-1 1c7c3c970, batches 3096ea17c + 343d61e30, T8 9a6504452, AC-3). Every bug
got a red-first test. Verified: 1288 pure green; batched ew gate 79/79 green incl. new
SettingsViewModelRotationTest. Perf: DP path ~145→58ms. REMAINING (P2 tail, see doc §Execution log):
DICT-4 blocklist unification, DEC-6 fallbackEncrypted move, AC-4 possessive-typo TODO, AC-5 KDoc note,
TEST-1 leftovers (gamees/Hadnr/slider-e2e), en.txt apostrophe review, ONNX .sh audit.

## ✅ SettingsActivity God-Object decomposition (2026-07-04, branch refactor/settings-decomposition)

Executed docs/settings-fix-roadmap.md Tasks 0–7 via subagent-driven-development (fresh
implementer + spec reviewer + quality reviewer per task, all against immutable git objects).
**SettingsActivity.kt: 6,806 → 815 lines**; 34 focused files under ui/settings/{,io,sections}/;
no production file ≥1000 lines (largest extracted: SettingsPersistence.kt 512). Pure
Extract-Function relocation via `internal fun SettingsActivity.x()` extensions — byte-verbatim
bodies (spec-reviewed function-by-function), zero behavior change.

Commits: 66f44b0f5 (widen visibility) → 2c71d19a1 (leaf UI) → e37e5f4e8 (search) → 8b9577227
(IO handlers ×7) → 6d2ead01d (persistence/presets/nav; incl. the 203-line onSharedPreferenceChanged
body → handlePreferenceChanged delegate, the plan's only behavior-bearing move) → 317b3537a
(sections 1–8) → 95653c802 (sections 9–17 + SettingsScreen.kt).

Verified: compile green; 1278 pure JVM tests green throughout; **full ew-cli instrumented suite
1309/1309 green** (Pixel7 API34, orchestrator). Search-index generator + SettingsSearchCoverageTest
extended to scan sections/; GesturePrefAccessDriftTest allowlist extended.

REGRESSION caught by the ew gate (NOT visible to compiler or pure tests): Task 4 moved
performConfigImport/Export to extension functions (→ static SettingsBackupHandlersKt methods),
breaking BackupRestoreActivityImportPreviewTest's `getDeclaredMethod` reflection with
NoSuchMethodException. Fixed by retargeting reflection to the Kt facade (commit after 95653c802).
This is exactly why the plan mandates the instrumented gate.

Task 8 (state hoisting into a ViewModel/holder) deliberately DEFERRED per the plan's own
recommendation — it's a data-flow rewrite, separate project.



## ✅ Dictionary expansion 52k→98,140 SHIPPED (2026-07-03; artifacts regenerated + verified)

Final production build (`build_en_wordlist.py --write`, defaults `--top 150000 --band 65000`):
- **98,140 words** (was 52,002). CKDT v2 verified; en_words.txt/json/bin word sets identical;
  post-gradle magic still CKDT (generateBinaryDictionaries doesn't clobber — bin newer than json).
- **Held-out eval** (483 words from user's 32 dictionary-export backups, gitignored at
  `scripts/dictionaries/en/en_user_export_eval.txt`): old dict covered **2%**; blind organic
  pipeline **31%** @100k / **37%** @150k; production (with merit restores) **50%**.
  Remainder = 57 brands/names deliberately per-user + own-typos correctly rejected +
  28 possessives (runtime-solved by possessive guard) + personal jargon beyond 150k.
- **Merit restores** (~60, documented in en_allowlist.txt §MERIT RESTORES): three systematic
  oracle-gap classes found by the eval — short acronyms (kyc/llm/npm/nbd), post-2015 tech
  vocabulary (autocomplete/dropdown/refactor/performant/janky), foreign-homograph tech
  (cuda=pl distro/tpu=id osm=cs). Brands (dremel/sketchup/tmobile/flir…) NOT restored.
- `--eval-blind` flag preserves the organic-measurement mode; default runs report-only.
- Asset growth: bin 1.26→2.49MB, json 0.94→1.83MB (APK ≈ +2.1MB).
- Guards green: AutocorrectTest inputs (broight/tge/questin/…) structurally blocklisted +
  verified absent from shipped json; freq ordering sane (the=255).

FOLLOW-UPS:
- [x] ew-cli FULL suite run (2026-07-03): 1305 tests, 5 failures → root-caused + fixed + targeted
  re-run 48/48 green. Failures were NOT dictionary regressions:
  * 2 (tge→age, tfe→tie): my disabled-word test disabled "the" and restored prefs with async
    apply() — orchestrator kills the process, restore write LOST, disabled={"the"} leaked into
    later tests. Fixed: commit() both writes + inert word (zebra/zebrq). Lesson recorded in
    .claude/skills/ew-cli-testing/SKILL.md.
  * 2 (teh tests): latent since 2026-06-17 junk removal — "teh" corrected to "ten" because
    transposition wasn't modeled ("the" can't pass the 50% exact gate at 1/3). Fixed PROPERLY:
    Damerau adjacent-transposition fast path in autoCorrect same-length scoring
    (TRANSPOSITION_PENALTY=0.25, score 1−0.25/len lands in the freq-tiebreak band). Sim 16/18:
    fixes teh/hte/becuase/freind classes, zero regressions on all calibrated cases.
  * 1 (UrlSanitization scopeNoteVisible): stale since 2026-06-14 — asserted the OLD scope note
    ("system clipboard is not modified") that the write-back feature reworded. Test updated.
- [x] deleted vestigial `assets/en_enhanced.txt` (−400KB APK; never loaded) + removed the dead
  reference in SwipeCalibrationActivity (calibration now en.txt-only — common words are better
  calibration material anyway). Deleted 0words.py (fully absorbed into en_allowlist.txt).
- [x] alias-bonus overtake FIXED (2026-07-04): replaced the +0.15 ALIAS_SCORE_BONUS score
  bump (which could beat candidates up to 0.15 STRONGER — thier→this'd) with rule-based
  tiebreaking on RAW scores: (1) raw-score dominance beyond ±0.10; in-band: (2) alias
  privilege only at equal-or-better raw score (donr→don't preserved via the exact
  dont/done 0.972 tie), (3) transposition beats 2-substitution regardless of frequency
  (thsi→this, not the more frequent that), (4) frequency. TRANSPOSITION_PENALTY 0.25→0.15
  so one swap ranks between 1-sub and 2-sub where it structurally belongs.
  AutocorrectCandidate now carries raw score + isAlias/isTransposition/isMultiSub flags.
  Sim 26/29 (misses: nad/clea legitimately in-dict; wnat→what is calibrated 1-sub+freq
  behavior). Fixes: thier→their, recieve→receive, thsi→this. No regressions across the
  full calibrated set (donr/hadnr/teh/hte/tge/tfe/broight/questin/wuestion/becuase/…).
  4 new instrumented regression tests.
- [x] docs: english-dictionary-pipeline.md updated to V4 (98,140; V4 history row; vestigial
  txt marked deleted; V3 misspellings section marked historical)
- [ ] perf watch: WordPredictor.autoCorrect linear sweep + OptimizedVocabulary trie now 98k
  (88% more words); consider prefix-index-assisted candidate enumeration if corrections lag

## ✅ (superseded stage) one-pass evidence classifier tooling (2026-07-02)

Rearchitected the 2026-06-25 hybrid filter + typo-drop-rescue spec into ONE pass:
`scripts/build_en_wordlist.py` (report mode default; `--write` regenerates
`scripts/dictionaries/en/en_words.txt` → `en_enhanced.{json,bin}` via build_dictionary.py).

- **Candidates**: wordfreq top-100k ∪ allowlist ∪ shipped-52k carryover.
- **Positive oracles**: hunspell en_US ×3 case-forms (UPPER−Cap−lower = true initialisms
  like ISP/NASA — raw UPPER acceptance would leak every proper noun), aspell en_GB,
  British-suffix rules, NLTK words+names, pyspellchecker (verified clean of
  teh/wich/recieve/alot), **AOSP LatinIME en wordlist** (165,544 headwords, Apache-2.0,
  snapshot `scripts/data/aosp_en_wordlist.txt.gz` + PROVENANCE.md + NOTICE attribution;
  `nonword`-flagged excluded), contraction keys, curated allowlist (928: user's 0words.py
  lists + session curation; `scripts/dictionaries/en/en_allowlist.txt`).
- **Negatives**: 7-rule ed1 typo detector (reused from detect_misspellings.py) with
  len-tiered zipf gaps (≥6:2.0 / 4-5:2.5 / 3:3.0); foreign-language DOMINANCE (15 langs,
  margin +1.0 — mere presence flagged sooo/ahhh/naruto wrongly); elongation exemption
  (run≥3 collapsing to valid word); blocklist (54: n't fragments, freq-protected
  misspellings alot/atleast/…, junk seeds, AutocorrectTest inputs tge/broight/questin/…).
- **Bands** (maintainer spec 2026-06-25): rank<65k conservative; 65-100k keep only with
  positive oracle (name-only insufficient); shipped carryover keep-unless-junk;
  len≤2 needs oracle ∨ (shipped ∧ zipf≥3.0).
- **Result (report mode)**: KEEP 79,944 (Δ+27,942), DROP 20,606. Shipped-lost 2,400 —
  all with reasons (foreign function words, typo fragments, bigram noise). Guards
  hard-fail the build: MUST_INCLUDE (the/gonna/yall/dont/im/theyre/immunizations/json/…),
  blocklist-in-keep, valid seeds.
- **Review artifacts** (~/git/swype/): cleverkeys-dictgen-{drops-review,shipped-lost,keep}.txt.
- `docs/specs/typo-drop-rescue-pipeline.md` marked SUPERSEDED (fold-in per its own
  Future-Enhancements §1; gazetteer/Wikidata/Wiktionary lanes deliberately not adopted).
- **NEXT (needs maintainer)**: review the three artifacts → run `--write` → compile +
  ew-cli AutocorrectTest (dict-content-sensitive: tge/tfe/questin/broight/thoight/rivers')
  → consider deleting vestigial assets/en_enhanced.txt (~400KB APK savings, not loaded)
  → watch: WordPredictor autoCorrect linear sweep + OptimizedVocabulary trie now over
  80k words (perf/memory), json+bin asset growth ≈ +0.9MB.

## ✅ Autocorrect possessive guard (2026-06-25, landed locally)

Reported: typing "ember's glow" produced "rivers glow". Root cause: possessive forms
("ember's", "dog's", "river's") are NEVER stored in the dictionary (only base nouns
are), so autocorrect treated them as typos and corrected to the nearest same-ish dict
word — reproduced: ember's→rivers, dog's→does, cat's→days, james'→games. Fix: new
"1.6 possessive guard" in `autoCorrect` — if the text before the last apostrophe is a
known word (dict or custom) and the suffix is "s" or empty (singular `'s` / plural
`'`), return the possessive unchanged. Handles straight + curly apostrophes; other
suffixes (`'t`, `'ll`…) still flow to the contraction-alias path. This also makes the
26 manually-added possessive custom words (person's, friend's…) unnecessary going
forward. 2 instrumented regression tests added; compile{Debug,DebugAndroidTest} green.

## TODO: expand bundled dict to ~100k + typo filter (in progress 2026-06-25)
Raise wordfreq cutoff 50k→100k; cut genuine typos/misspellings without losing
slang/abbreviations. aspell+hunspell are installed on-device → usable as reference
spell-validation. Keep wordfreq words that are (a) spell-valid OR (b) known
slang/abbrev; drop low-freq tokens that are ed1 of a high-freq real word and not in
reference. See autocorrect audit (this session).

## ✅ Autocorrect min-frequency floor: map slider onto dict scale (2026-06-17, landed locally)

Audit P0: the `autocorrect_confidence_min_frequency` slider (100..2000) was compared
raw against the runtime dict frequency, but that scale depends on the LOAD PATH —
`BinaryDictionaryLoader` V2 converts rank to `1_000_000 - rank*3900` (~5k..1M), while
the JSON fallback scales to 100..10k. Net: in the primary (.bin) path the floor was a
NO-OP (5000 ≫ 2000 → slider did nothing); on the JSON path it gated arbitrarily and a
high value could disable autocorrect entirely. (My first-pass "128..255" reading was
the *raw json*; the runtime scales it — corrected during impl.)

Fix: new `autocorrect/FrequencyFloor.kt` maps the slider onto a FRACTION of the loaded
dict's max frequency (`slider 100 → 0` no-op = prior default behaviour; `slider 2000 →
0.6*maxFreq`). `MAX_STRICTNESS=0.6 < 1` ⇒ the most common words always clear the floor,
so the slider can never fully disable autocorrect. Load-path-independent: same meaning
whether maxFreq is 1M (.bin) or 10k (.json). `WordPredictor` caches max via a
size-keyed `dictMaxFrequency()` (O(1) except on dict size change) and uses
`Defaults.AUTOCORRECT_MIN_FREQUENCY` (100) as the null-fallback (was a stray `?: 500`).
7 pure tests (`FrequencyFloorTest`, registered in runPureTests) green; compile green.

NOTE (out of scope): `OptimizedVocabulary` reads the SAME pref but divides by 10000 on
a 0..1 scale for SWIPE-prediction filtering — a different subsystem. Unifying the two
interpretations of one pref is a separate follow-up.

## ✅ Dictionary junk removal + build-time filter (2026-06-17, landed locally)

Removed 40 corpus-noise entries from the bundled English dictionary (all 3 artifacts:
`en_enhanced.{json,txt,bin}`), each verified safe via the contraction system, the
curated `en.txt`, and Unicode script inspection. **52042 → 52002.**

- **Rule 2 — apostrophe-split & typo fragments (18):** `doesn, didn, isn, wasn,
  couldn, wouldn, aren, shan, ain` (n't LEFT-fragments — NOT contraction keys; the
  real keys are the FULL forms `doesnt`/`isnt`, re-injected at runtime by
  `WordPredictor.loadContractionKeysIntoMaps`, so those are KEPT) + `teh, wich, hav,
  havin, abl, thr, thro, snd, ral` (typos).
- **Rule 1 — non-Latin-script / symbol noise (22):** `ª º α β γ δ ε θ λ μ μg μm π σ
  φ ω а в и на с ツ` (Greek/Cyrillic/symbol/katakana). Accented LATIN words KEPT
  (`café, résumé, naïve, pokémon, montréal` …).

Why they were there: the list was built from noisy web-text (wordfreq) corpora; these
non-words then served as autocorrect CORRECTION TARGETS (e.g. `teg → teh`).

**Filter** (so it stays clean) added to BOTH build paths, sharing one predicate:
`scripts/generate_binary_dict.py` (V1 json→bin, the gradle `generateBinaryDictionaries`
path) defines `ENGLISH_JUNK_BLOCKLIST` + `_is_latin_word` + `filter_junk`;
`scripts/build_dictionary.py` (V2 wordfreq path) imports + applies them. Rule 1 is
gated behind a >90%-ASCII check so it never fires on a Cyrillic/Greek language pack.

The `.bin` is V2 (`CKDT`, accent-folding) — edited via index-preserving surgery
(parse → drop 40 → remap accent-map indices → re-emit with the project's own
`write_v2_binary`), validated by a byte-identical remove-0 round-trip. Accent-folding
verified intact (`cafe → [cafe, café]`). json/bin word sets now identical.

## ✅ Autocorrect respects disabled words as correction targets (2026-06-17, landed locally)

Audit finding: `WordPredictor.autoCorrect()` never called `isWordDisabled()` — the
candidate sweep iterated the whole dictionary with no disabled filter. So a
user-disabled word stayed a valid correction TARGET (`bostom → boston` even after
disabling `boston`), and bundled corpus-noise the user disabled (`teh`, `wich`, `hav`…)
remained reachable. Fix: `if (disabledWords.isNotEmpty() && isWordDisabled(dictWord)) continue`
in the candidate loop (the `isNotEmpty` guard avoids 52k redundant lowercases per call
when no words are disabled). Regression test added (`reloadDisabledWords` + assert
disabled `the` is never produced for `tge`). compile{Debug,DebugAndroidTest}Kotlin green.

## ✅ Autocorrect: single-typo match must beat higher-freq lookalike (2026-06-17, landed locally)

Reported: `broight` autocorrected to **`thought`** instead of `brought`. Root-caused
by replaying `KeyAdjacency` scoring against the real 52k dict (`scripts`-side py harness):
- `brought` = 6/7 exact (single adjacent `i↔u` sub), score **0.9841**, freq 239.
- `thought` = 4/7 exact (THREE subs `b→t r→h i→u`), score **0.9059**, freq 247.
- `0.9841 − 0.9059 = 0.078 < SCORE_TIEBREAK_GAP (0.10)` → fell through to the
  frequency tiebreak, and `thought` (247) edged out `brought` (239).
- Deeper cause: `MIN_SAME_LENGTH_EXACT_RATIO = 0.50` admits ⌊L/2⌋ subs, so a
  7-letter word can differ by 3 keys and still qualify.

Fix (`WordPredictor.kt`): added `MAX_SAME_LENGTH_SUBSTITUTIONS = 2` — a same-length
candidate needing 3+ substituted positions is dropped at GATE 1 (before the
score/frequency tiebreak), so structurally-poor lookalikes can't win on frequency.
Binds only for length ≥ 6; short words still governed by the ratio gate. Python
harness verified ALL calibrated cases preserved (`tge→the`, `tfe→the`,
`questin→question`, `quuestion→question`, `donr→don't`, `thoight→thought`,
`wuestion→question`) and `broight→brought` restored. Two regression tests added to
`AutocorrectTest.kt` (needs ew-cli to execute on-device; compileDebugKotlin green).

NOTE: This addresses same-length substitution lookalikes. Transposition typos
(`becuase→because`, `hte→the`) remain mis-corrected — separate root cause (no
Damerau adjacent-transposition support). See autocorrect audit (this session).

## ✅ Sanitized URL → system clipboard (2026-06-14, landed locally)

Feature ask: "can the sanitized url be copied to system clipboard too?" Until now
the sanitizer only rewrote CleverKeys' OWN clipboard history (read path in
`ClipboardHistoryService.addClip` → `sanitizer().process`); the Android *system*
clipboard kept the original, so a normal long-press→Paste in another app still
leaked trackers. Now opt-in (default ON, gated by the new
`clipboard_sanitize_system_clipboard` pref) write-back:
- New pure helper `systemClipboardRewrite(original, processed, enabled): String?`
  in `clipboard/sanitize/UrlSanitizer.kt` — returns the text to push back, or null.
  Two guards: toggle on AND `processed != original` (the latter also terminates the
  re-entrant listener loop, since re-sanitizing a clean URL is idempotent → null).
- `addClip` calls it and, on non-null, posts `_cm.setPrimaryClip(...)` to the main
  thread via `rewriteSystemClipboard` (best-effort; swallows the Android 10+
  not-focused SecurityException like the read path).
- New "Also clean system clipboard" toggle under Settings → Clipboard → URL handling
  (default ON); note text updated; auto-indexed into search (136 entries now, was 135).
- Config field + `refresh()` + `reloadSanitizationSettings()` reads (default true);
  `SETTINGS_DEFAULTS` classifies the key (drift test green).
- Tests: 3 new pure `systemClipboardRewrite` cases in UrlSanitizerTest (18/18 green);
  new instrumented `systemClipboardRewrite_defaultsOn_andReloadsMidSession` (default+
  mid-session reload). Pure suite 1271 green; debug+androidTest compile clean; release
  APK built+installed. The actual cross-app paste write is best-effort and clipboard
  *reads* are restricted for unfocused test processes → needs a manual on-device check.

## ✅ Gesture routing audit fixes (2026-06-10, all landed locally)

Audit of the short-swipe vs word-swipe boundary work found and fixed (one
change per commit, TDD via `PointersGestureRoutingTest` on ew-cli Pixel7
API34; 13 routing tests green; pure suite 1267 green):
- `c8ee910a1` word candidates only accept exact-direction subkeys (±1 fuzz
  hijacked "the"→"%", tilted "we"→"2" on corner-dense layouts)
- `231cb041b` swipe_typing_enabled gates every word route (silent letter loss
  with swipe off + short gestures on)
- `8ff63d5fe` Max Distance slider = the boundary; false "200%=OFF" retired
- `7b9f29297` Minimum Swipe Distance description = word-candidacy role
- `ff6566c1c` return-trip word rescue ("pop"/"lol" ended as first-letter tap)
- `40f44d725` touch-up candidacy includes 2nd key registered on final sample
- `4a277fdfc` spec Threshold Logic corrected; swipe_dist_px wide-key cap KEPT
  (audit removal plan reversed — load-bearing for backspace/shift/space)
- `5a7948f25` + `f72e1f031` dead recognizers deleted (SwipeGestureRecognizer,
  ContinuousSwipeGestureRecognizer, LoopGestureDetector, SwipeDetector +
  18 dead tests)
- `0bc735743` Config initializers bound to Defaults consts

**Verification round (2026-06-11):** `374292763` calibration activity was
treating the % prefs as raw px (practice pad ~2× off, divergent slider
ranges) — fixed to engine units; `971ef126a` T12 guard: custom mappings beat
word candidacy (13/13 routing tests); `8ee1d0833` spec tables' fictional
`circle_gesture_enabled` replaced with real `circle_sensitivity`, swipe_dist
slider description now states its two live roles.

**Race fix (2026-06-11):** `3a947623f` — the full-suite run failed the new
custom-mapping guard test, exposing a REAL lost-update race in
ShortSwipeCustomizationManager: mutators updated mappingCache outside
fileMutex, so a mapping saved during the IME's init-time loadMappings could be
erased by its clear() and the loss persisted (importFromJson, the live
backup-restore path, had no locking at all; importFromMappings self-deadlocked
— dormant, zero callers). Fixed via saveMappingsLocked + mutex around every
mutation. Sentinel: customMapping_beatsWordCandidate under full-suite load.
Final verification: full instrumented suite 1299/1299, 0 failures/flakes.

**Unit-safety round (2026-06-11):** `23798a370` GesturePrefAccessDriftTest
(forbids raw gesture-pref reads outside canonical layers; caught calibration's
bypass) ; `d2f2f4a4d` fixed 3 latent px-vs-% comparisons (deferred nav-subkey,
deferred backspace, selection-delete entry — triggered at ~half intended
displacement) via shared `shortGestureMinDistancePx()` ; `3fd1cb249`
PercentOfKey value class (Units.kt) — px-vs-% now uncompilable, à la Compose Dp.

**Deliberate non-fixes:** MAX_POINT_INTERVAL_MS=500 still hardcoded (config
candidate); GestureClassifier's keyWidth/2-or-time terms are near-vestigial
(hasLeftStartingKey dominates for real gestures) — simplification candidate;
~30°-tilted 2-key words still hit exact-corner subkeys (irreducible — same
angle as a deliberate corner flick); T3's 8px boundary margin (theoretical
fragility only); selection-delete entry threshold change has no dedicated
behavioral test (type system + drift test are the guards). NOT PUSHED.

## 🔜 Backup/Restore — next steps (priority order)

Tracking what remains after the round-3-to-6 import-preview polish work.
The settings preview UI is feature-complete; remaining work is the
dictionary + clipboard import surfaces and any apply-path verification.

### A. Dictionary import end-to-end verification (instrumented)

The `DictionaryImportPreviewDialog` exists with per-word deselect, but
hasn't been screenshot-verified against a real backup the way settings
import was in rounds 3-6. Pure tests pass (`DictImportPlanBuilderTest`,
`DictImportPlanApplyTest`); instrumented `BackupRestoreManagerImportDictionariesEndToEndTest`
also passes. **Manual gap**: import a backup with diverse
`custom_words_<lang>` (en, fr, es) and `disabled_words_<lang>` keys.
Verify the preview shows per-language buckets correctly + per-word
deselect actually filters the apply step. Verify the dictionary-
imported broadcast reaches `DictionaryManagerActivity` and refreshes
the tab list.

### B. Clipboard import end-to-end verification (instrumented + manual)

Three surfaces to exercise:
  - **JSON v4 round-trip** — export from configured device → import to fresh
  - **ZIP full-backup round-trip** — media-bearing entries; verify
    thumbnail regeneration on import (lazy, not in export)
  - **Schema migration paths** — v2/v3 → v4 import. Older backups should
    still parse; `ClipboardDatabaseTest.testImportFromJSON` covers some
    of this but a real old backup is the gold-standard check.

Pinned + Todo tabs must survive both JSON and ZIP imports (separate
`pinned_entries` and `todo_entries` tables in V4 schema).

### C. Apply-path semantics under default flips (write check)

Round 3-6 changed several Defaults (kbd_height 30→27, keyrepeat
backspace_only false→true, etc.). The IMPORT-PREVIEW diff already
suppresses no-op rows where proposed == default. But what does the
APPLY path do when the user accepts that suppressed row? Per the
builder code, suppressed rows aren't in `plan.changes`, so the apply
step never writes them. That's correct semantics — but worth a
fixture test asserting "apply doesn't write keys not in changes" so
future regression here is caught.

### D. Compose UI test for the new diff sections (ew-cli)

  - `ShortSwipeDiffSummary` Composable — assert it renders given a
    non-empty diff (use a stub `SettingsImportPlan` with a populated
    `currentShortSwipeRawJson`).
  - Layouts deep-diff render — assert "+ azerty  − dvorak" copy
    appears in the dialog for a backup that swaps layouts.

These would live alongside `SettingsImportPreviewDialogComposeTest.kt`.

### E. Privacy toggle warning UI (deferred from round 4)

Round-4 issue #3 from the per-row screenshot review. `privacy_collect_*`
toggles flip silently during import — no visual distinction. Deferred
by user. Future: red icon or warning chip on privacy-sensitive rows so
a user importing a backup notices. Spec needed.

### F. Open polish items

  - `clipboard_max_item_size_kb` UX: now defaults to 512. If a user
    pastes something larger, do we surface that the limit was hit?
  - Wiki/FAQ: `docs/wiki/troubleshooting/backup-restore.md` updated
    in 2026-05-20 doc pass — when adding new fields, mirror updates
    there.

---

## ✅ JSON layouts deep-diff + short-swipe mapping diff + build script polish (2026-05-20, round 6)

Two import-preview enhancements (`0733ca6b8`) and one build-script
behavior tweak (`dd193ef06`):

**Layouts deep-diff**: when the `layouts` blob shows in the preview's
Modified section, the diff drills INTO shared-name layouts. Output:
  - `+ azerty  − dvorak  (1 unchanged)` — name set-diff
  - `~ qwerty: 50→52 keys  (1 unchanged)` — per-layout key-count delta
  - `1 layout with internal changes  (1 unchanged)` — same name +
    same key count, but other field differs (script tag, key glyphs)

`safeKeyCount()` guards against malformed `keys` field.

**Short-swipe mapping diff**: new `ShortSwipeDiff` data class + pure
`computeShortSwipeDiff(current, proposed)` helper +
`ShortSwipeDiffSummary` Composable rendered above the
Skip/Merge/Replace radio. Threaded `currentShortSwipeRawJson` through
`SettingsImportPlan` (default null for back-compat). `BackupRestoreManager`
snapshots via `ShortSwipeCustomizationManager.exportToJson()` (forces
`loadMappings()` first; failure-tolerant — null disables the diff
section). Output:

    +3 new  −1 removed  ~2 changed  (8 unchanged)
      + a:NE, b:SW, c:E
      − d:W
      ~ a:SE, b:N

**Build script**: `--suspend-tmx` flag introduced; tmx-session-suspend
no longer happens by default. Was killing user shells silently.

Pure: 1211 OK. Mock: 194 OK.

## ✅ Import preview polish + 5 more default flips (2026-05-15, round 5)

`7463c9f61`. Structured JSON-blob diff (single-side rendering for
ADDED rows: `[3 layouts: qwerty, dvorak, azerty]` / `{N keys}` /
`[N items]`; combined-string two-side rendering for MODIFIED rows).
Render helpers `internal` so pure-JVM tests can hit them.

5 more default tunings:
  - `KEY_ACTIVATED_OPACITY`           100  → 80
  - `AUTOCORRECT_PREFIX_LENGTH`         1  → 0
  - `AUTOCORRECT_CHAR_MATCH_THRESHOLD` 0.67 → 0.65
  - `AUTOCORRECT_MIN_WORD_LENGTH`       3  → 2
  - `CLIPBOARD_MAX_ITEM_SIZE_KB`      "256" → "512"

## ✅ Import preview polish + 6 default flips (2026-05-15, round 4)

`431d32c7f`. Six bug-fix + UX items + 6 default flips. The
`circle_sensitivity` validation type-mismatch was a high-severity
silent-data-loss bug — `isIntKey()` wrongly listed a Str pref.
Removed `circle_sensitivity` + `clipboard_history_limit` from
`isIntKey()`; both are stored as Str.

UX:
  - `Unset` → renders as `(none)` (was `(unset)`)
  - layouts placeholder → `[N layouts]` summary (was opaque "JSON change")

Default flips:
  - `KEYBOARD_HEIGHT_PORTRAIT`     30 → 27
  - `HAPTIC_SWIPE_COMPLETE`       false → true
  - `KEYREPEAT_BACKSPACE_ONLY`    false → true
  - `SWIPE_MIN_KEY_DISTANCE`       38f → 15f
  - `NEURAL_BEAM_ALPHA`           1.0f → 1.4f
  - `CLIPBOARD_HISTORY_LIMIT`     "50"/50 → "0"/0 (unlimited)

## ✅ Import preview: architectural consolidation + per-row analysis fix (2026-05-14, round 3)

User reviewed screenshots and listed 60+ visible rows. Root-cause analysis
uncovered an architectural mess underneath the surface-level "missing
defaults" complaint:

- **Two parallel defaults maps had silently drifted**:
  `BackupRestoreManager.getAllDefaultPreferences()` (used for export-seed)
  vs. `SettingsDefaults.SETTINGS_DEFAULTS` (used for import-preview diff).
  The legacy export-seed had 8 orphan entries the runtime never reads
  (`enable_multilang`, `primary_language`, `auto_detect_language`,
  `language_detection_sensitivity`, `double_tap_lock_shift`,
  `autocorrect_min_frequency`, `keyboard_height_percent`,
  `extra_key_switch_greekmath`) — they polluted every backup file.
- **Drift test missed 3 helper families** (`prefs.getSafe*` camelCase,
  `get_dip_pref`, `editor.put*`). The regex had a `(`-consumption bug
  that made the literal-default-coverage measurement look complete when
  it wasn't.
- **No facility for per-language pattern defaults** —
  `neural_prefix_boost_multiplier_fr` and friends fell through to Unset.
- **Per-language dictionary words leaked into the settings preview** —
  belonged in `DictImportPlan`'s own preview flow.
- **Stringly-typed numeric prefs had type-flip noise** — `"50"` vs
  `50` showed as a change row even when conceptually identical.

Four sequential commits (`645597c5e`, `c79746a6a`, `d819a2c39`,
`418cb5364`) fixed each layer:

1. Unified to one source: `getAllDefaultPreferences()` now derives from
   `SETTINGS_DEFAULTS` via `PrefValue.toExportableValue()`. Added 16
   legitimate missing defaults (margins, keyboard_height, key_*_margin,
   custom_border_line_width, privacy_collect_*, sticky_keys_*,
   voice_guidance, swipe_top5000_boost, debug_enabled).
   `SettingsValidation.DEPRECATED_KEYS` carries the 8 orphans;
   `isDeprecatedPreference()` filter drops them from old backups.
2. Drift test regex expanded to cover all 5 helper families + the
   `(`-consumption bug fixed. 4 additional missed keys classified.
3. `PATTERN_DEFAULTS` map + `lookupDefault()` for per-language keys.
   4 IME/runtime keys added to `INTERNAL_KEYS`.
4. `STRING_BUT_NUMERIC_KEYS` canonicalization + dictionary-key prefix
   filter routing them to the dedicated dictionary import flow.

### Hard-won lessons

- **Two parallel implementations of the same concept always drift.**
  Even when the second was written intentionally as a typed wrapper
  with awareness of the original — the convenience of "just hand-add a
  row" loses out to verification rigor. Single source of truth + a
  derivation transform is the only stable shape.
- **Regex drift tests need their own tests.** My initial regex had a
  consumption bug that made it match nothing in the put-pattern branch.
  Test was passing trivially. Lesson: when writing a scan-test, run it
  once against a known sample with known classifications to confirm the
  scan actually finds them. A passing scan-test with too-few matches is
  worse than a failing one — it looks like coverage.
- **Type-mismatched prefs (Str "50" vs Int 50) are a code smell pointing
  at duplicated write paths.** The fix at the diff layer (canonicalize
  both sides) is correct UX-wise, but the underlying duplication
  (`putString` from slider AND `putInt` from Config setter) is a
  separate technical-debt item worth cleaning up later.

### Coverage summary

Pure: 1183 OK (was 1178 + 5 new). Mock: 194 OK.
All 60+ rows from the screenshot analysis are now either:
- Suppressed (no-op against default),
- Displayed with the real default as `current` (real changes), or
- Filtered to the appropriate alternative flow (internal, deprecated,
  or dictionary preview).

## ✅ Import preview: 100% coverage + drift-detection test (2026-05-14, round 2)

Closed the remaining 17 unclassified pref-read keys. Established a
three-bucket classification contract (`SETTINGS_DEFAULTS` /
`NON_DEFAULTED_KEYS` / `INTERNAL_KEYS`) and a pure-JVM drift test that
walks `src/main/kotlin` at test time, regex-extracts every pref-read
site, and asserts each key is classified.

Bucket totals: 146 read keys = 138 defaults + 4 null-defaulted + 4
internal. Zero unclassified. Drift test catches the silent-drift class
of bug at PR-time instead of at the next user-visible noisy preview.

### Architectural decisions (this round)

- **Stay hand-maintained, don't codegen** — codegen would need AST
  parsing to handle the `safeGet*` family + literal-default reads in
  `SettingsActivity.kt`. Marginal value over the scan-test approach,
  which is ~30 LOC + zero production-code change.
- **Three buckets, not two** — `NON_DEFAULTED_KEYS` exists because some
  reads (`clipboard_custom_rules_uri`, the three optional language-alt
  slots) pass literal `null` as default. Cannot be expressed as a
  `PrefValue` variant other than `Unset`; intentional fall-through to
  the "(unset)" preview rendering is correct here.
- **`SettingsValidation.INTERNAL_KEYS` is the unified source of truth**
  for both export-filter and import-filter. `BackupRestoreManager.
  isInternalPreference` was already delegating; the stale "synced with
  BackupRestoreManager" comment is now removed.
- **Disjoint-bucket invariant** — the drift test also asserts no key
  appears in two buckets (catches copy-paste errors that would render
  ambiguous behavior).

### Hard-won lessons

- Silent-drift bugs in preview-style features feel cheap to ignore
  ("just hand-add a row when noise reappears") but accumulate quickly.
  A 30-LOC scan-test is a 100x ROI vs. waiting for the next user
  complaint.
- For preview UIs that ask the user to accept/reject changes, the test
  invariant should be "every code-side input is classified into a
  documented bucket". Coverage is verifiable without running the UI.

## ✅ Import preview: suppress no-op rows on fresh install (2026-05-14)

Importing a config into a fresh install previously showed every key in
the backup file as an "ADDED" change row, including keys whose proposed
value equaled the compile-time default the user already experiences. A
150-key backup produced 150 preview rows that the user couldn't act on
meaningfully ("(unset) → value" is not informative).

Fix: `SettingsImportPlanBuilder.fromJson` now accepts a
`defaultSnapshot: Map<String, PrefValue>` mirroring `Config.kt`'s
`prefs.get*(key, Defaults.X)` reads. The diff treats
`current=Unset && proposed=defaults[key]` as no-op (skipped). Rows that
DO change show the effective default as `current` so the dialog
displays a real before/after.

`backup/SettingsDefaults.kt` carries the hand-maintained map (~120
entries, organized by domain). Keys absent fall through to pre-fix
behavior (backward compatible).

### Hard-won lessons

- For preview-diffing systems comparing imported state vs. installed
  state, the user's mental model of "current" is the **effective value
  they perceive**, not the **stored prefs value**. On fresh installs
  these diverge: stored=absent, perceived=default. The diff must
  account for this or it generates noise.
- The defaults map is hand-maintained. Audit comment in
  `SettingsDefaults.kt` gives the exact grep command for catching new
  reads added to Config.kt — if a future pref shows up as a noisy
  "(unset) → default" row in fresh-install preview, that's the audit
  to run.

### Follow-ups

- ~30 keys read via specialized paths (keyboard_height_*, margin_*,
  current_layout_*) aren't in the map yet. They'll continue to appear
  as "(unset) → value" on fresh install. Adding them is mechanical
  but requires understanding the legacy-margin migration logic.

## ✅ Backup & Restore: unify dedicated activity + inline section (2026-05-07)

Eliminated the duplicate import/export surfaces. The inline "💾 Backup &
Restore" section in `SettingsActivity` now hosts the full preview/approval
flow + Clipboard ZIP (which were previously only in the dedicated
`BackupRestoreActivity` Compose screen). The dedicated activity remains as
a headless Intent target for Termux automation (`am start` with
ACTION_*_SETTINGS / DICTIONARIES / CLIPBOARD) — all six action handlers
preserved verbatim. When opened without a known action, it redirects to
`SettingsActivity` with `scroll_to=backup_restore` extra, expanding +
scrolling to the inline section.

Net: the user sees ONE set of buttons (inline), with full feature parity
including the preview/approval system they specifically called out, plus
Clipboard ZIP for full media backup which the inline section previously
lacked. BackupRestoreActivity shrank 1064 → 240 lines.

### Hard-won lessons

- `CollapsibleSettingsSection` gained optional `sectionId` parameter
  recording position via `onGloballyPositioned`, so the SearchableSetting
  search-tap + the Intent's `scroll_to=` extra can scroll-to + highlight
  the section header. Useful pattern for future deep-link surface.
- `viewModels()` delegate is needed (not just `mutableStateOf`) because the
  preview plans aren't trivially `Parcelable` — ViewModel survives rotation
  without requiring `rememberSaveable` machinery. Same pattern as the
  retired BackupRestoreActivity, just hosted on SettingsActivity now.
- The `testBackupRestoreManagerOverride` companion field mirrors the prior
  `BackupRestoreActivity.testManagerOverride`. Instrumented tests inject
  fakes via the field initializer / `init` block — JUnit constructs the
  test instance BEFORE the `@get:Rule` fires onCreate, so this is the
  earliest possible seam without exposing internals.
- `BasicInstrumentedTest.testPackageName` and two
  `SettingsSearchTest.searchAndTapResult_*` cases hardcoded
  `"tribixbite.cleverkeys"` against `context.packageName` /
  `device.currentPackageName`. Debug builds use `.debug` suffix per
  `applicationIdSuffix '.debug'` in build.gradle. `startsWith` matchers
  fix it for both flavors.

### Verification

Full ew-cli run on Pixel7 API 34 (UUID
`5db03983-8e40-495d-85db-a5172bf5d951`) with `--timeout 25m`: **1270
tests, 0 failures, 0 errors, 0 flakes, 0 skipped** (1302s = 21m 42s).
The previously-missed alphabetical tail (Sho…Z, including
`UrlSanitizationSettingsComposeTest`) all passed. `--timeout 25m` is the
new floor for full-suite runs; `--timeout 15m` is no longer enough.

## ✅ build-on-termux.sh: decode install failures with data-safety reassurance (2026-05-07)

`adb install -r` cannot wipe data (Android either accepts the replace with
data preserved, or rejects it). The script now decodes the common rejection
codes (UPDATE_INCOMPATIBLE / VERSION_DOWNGRADE / INSUFFICIENT_STORAGE) into
actionable messages with explicit "your data is SAFE" reassurance. Plus
keystore-scenario hints for the UPDATE_INCOMPATIBLE case (release with
mismatched env keystore vs missing env vars vs side-by-side debug option).

## ✅ URL sanitizer: rule-as-regex fix (2026-05-06)

Bundled ClearURLs `rules` entries are regex source strings (e.g.
`(?:%3F)?spm`, `utm(?:_[a-z_]*)?`, `scm[_a-z-]*`), not literal param keys.
The original `stripQueryParams` did string-equality set membership against
the lowercased param key, so virtually every common tracking parameter
(spm, utm_*, fbclid, gclid, srsltid, scm*) bypassed the strip — only
literal-rule providers (sid, btsid) actually fired. Reported by user
testing the same AliExpress URL we'd validated during design (the design
test had used literal-string rules, hiding the bug).

**Fix**: pre-compile each provider's `rules` as anchored case-insensitive
regex (`^(?:rule)$`) at sanitizer construction; match param keys via
`Regex.matches()`. Malformed patterns drop per-rule via `mapNotNull` so a
single bad entry never disables a provider. Pure JVM regression tests
exercise the four common bundled-rule shapes.

### Hard-won lesson
- When testing rule engines that consume an external rule format, write
  at least one fixture that uses **the actual upstream regex syntax**, not
  simplified literal strings. The pre-existing 8-test UrlSanitizerTest
  used only literal rules and was therefore unable to detect this bug.

## ✅ Clipboard URL sanitization (2026-05-05)

Three independent toggles in Clipboard settings → URL handling:
1. Sanitize tracking parameters — bundled ClearURLs ruleset (~700 providers, 60KB)
2. Enrich embeds for sharing — 8 hand-curated providers (x→fxtwitter, reddit→rxddit, etc.)
3. Use custom rules — user-supplied ClearURLs-format JSON via SAF picker

All three use ClearURLs format. Per-provider field-level merge means custom rules can
surgically disable bundled rules via `exceptions: [".*"]` — no all-or-nothing toggle pain.

**Scope**: Hooks `ClipboardHistoryService.addClip` (text/plain). Sanitizes EVERY clipboard
event CleverKeys observes via `OnPrimaryClipChangedListener` (own copies + system-clipboard
changes from other apps + `am` Intents). The Android system clipboard is NOT modified —
other apps still read original URLs. Only CleverKeys' history table + paste via CleverKeys'
panel delivers the sanitized variant.

### Hard-won lessons

- ClearURLs format is the right format for any URL-rule modular system — covers
  param-strip, host rewrite, regex strip, exceptions, complete-disable.
- `RedirectionRule` extended with optional `replacement` template so the same data class
  represents upstream chained-redirect-bypass (group 1 = target URL) AND embed-enrichment
  host rewrites ($1 substitution).
- Per-provider field-level merge (not full replacement, not flat append) is what enables
  surgical user override of bundled rules via the `exceptions` field.
- Bundle the ClearURLs minified snapshot as an asset (~60KB); CleverKeys explicitly bans
  INTERNET so live refresh is impossible. Pin upstream commit SHA in
  `src/main/assets/url_rules/clearurls.version` for periodic refresh tracking.
- Hook URL sanitization at CleverKeys' own `ClipboardHistoryService.addClip` (immediately
  before `_database.addClipboardEntry`), NOT Android system clipboard (would need
  `READ_CLIPBOARD` permission).
- For pure JVM tests of URL-scanning logic, hand-roll a regex (`Regex("https?://...")`)
  rather than depending on `android.util.Patterns.WEB_URL` (not available outside
  Android runtime). Keeps test tier consistent.
- Cache invalidation via LocalBroadcastManager: SettingsActivity sends
  `ACTION_SANITIZATION_RULES_CHANGED` from every toggle's `onCheckedChange` AND from
  the SAF picker's success path. ClipboardHistoryService listens and calls
  `SanitizationConfig.rebuild()` — the toggles take effect immediately, no reboot.
- SAF custom-rules import: `customFile.parentFile?.mkdirs()` BEFORE `writeText()` — the
  `url_rules/` subdir of `filesDir` doesn't exist by default, so writeText would throw.
- Compose UI test isolation: emulator.wtf runs tests alphabetically and SharedPreferences
  state survives across tests in the same suite. `@Before` must clear the toggles AND
  call `activity.recreate()` on the main thread so onCreate re-reads fresh prefs.

### Follow-ups

- ClearURLs ruleset is a frozen snapshot. Refresh by re-pulling
  `gitlab.com/ClearURLs/Rules/data.minify.json` and updating `clearurls.version`.
- YouTube intentionally omitted from embed enrichment list (it embeds well natively).
  Users can add via custom rules if desired.
- `ClipboardSettingsActivity` orphan (700+ lines, never declared in AndroidManifest)
  flagged in earlier session — out of scope for this feature, tracked separately.

## ✅ BackupRestore import preview + export counts (2026-04-30)

Two-phase build/apply split inside BackupRestoreManager. Settings + dictionary
imports now show a preview dialog with deltas-only listings + per-key /
per-word deselect. Export dialogs show real counts.

- SettingsImportApplier + DictImportApplier: stateless, single editor.commit()
  per import (replaces 4 separate apply()s in legacy dict path)
- SettingsValidation.kt: single source of truth shared by IO + pure paths
- ViewModel rotation: BackupRestoreViewModel hoists plan state through
  config changes; user toggle state survives device rotation
- 2-state-with-badge language header (NOT TriStateCheckbox) — tap on
  partial-selection deselect-all destroys cherry-picked work
- ShortSwipeImportMode 3-radio: SKIP / MERGE (default in SAF flow) / REPLACE
- Headless Termux path preserved: importConfig keeps legacy merge=false
  destructive default for ACTION_IMPORT_SETTINGS Intent callers

### Hard-won lessons

- BaseInputConnection-style fire-and-forget: `editor.apply()` is async; for
  honest post-write counts use `editor.commit()` (synchronous).
- `migrateLegacyMargins` synthesizes new keys but never calls
  `editor.remove(oldKey)` — old margin keys orphan in SharedPreferences
  forever. The new build path queues an explicit `internalRemoves` list.
- `importDictionaries` accepts THREE concurrent formats (v2 + 2 legacy)
  with first-writer-wins via `!containsKey` — when refactoring, preserve
  ordering via `LinkedHashMap.putIfAbsent` (NOT `Map.plus` which is
  last-writer-wins).
- Material `TriStateCheckbox` cycles On→Off→Indeterminate→On; in a
  selection list with cherry-picked deselects, that destroys user work.
  Use a 2-state checkbox + count-badge instead (Gmail/GitHub pattern).
- **Compose `Modifier.toggleable` vs `Modifier.selectable`** — toggleable models on/off
  state; selectable models single-choice from a group. Radio rows MUST use selectable
  (with `Role.RadioButton`) for correct accessibility semantics. Compose Test
  `onNodeWithText().performClick()` works with either, but the role + click semantics
  matter for screen readers. We use both in the same dialog (checkbox rows = toggleable,
  radio rows = selectable).

### Follow-ups

- **`backup/SettingsExporter` not yet canonical for export.** `BackupRestoreManager.exportConfig`
  preserves the legacy body (defaults via `getAllDefaultPreferences()`, JSON-string preserve via
  `isJsonStringPreference()`) and computes count locally via `preferences.size()`.
  `SettingsExporter.buildPreferencesJson` exists with 3 unit tests but isn't called outside the
  test class. Migrate by extending `SettingsExporter` to handle defaults + JSON-string preserve,
  then have `exportConfig` delegate to it. Until then the helper rot-risks if the legacy body
  drifts.
- **`Thread.sleep(500)` in `BackupRestoreActivityImportPreviewTest`** waits for the IO coroutine.
  Replace with `composeRule.registerIdlingResource(...)` once the project has a coroutine idling
  resource pattern.
- **Reflection in same test class.** Tests call `getDeclaredMethod("performImport", Uri::class.java)`
  to invoke private methods. If those methods get renamed, the test fails at runtime, not compile
  time. Migrate to `@VisibleForTesting internal` once more activity-level tests appear.
- **`BackupRestoreActivity.kt` at 1104 LOC** with 8 near-identical `perform*` handlers all doing
  the same `lifecycleScope.launch + try + isProcessing` boilerplate. Worth extracting a
  `runOperation(label, body)` helper if any future change adds another handler.

## ✅ High-signal test expansion (2026-04-28)

After reviewing whether to mechanically expand to ~400 mostly-display
Compose tests (Gemini's enterprise list T1-T80 was the seed), pivoted
to three high-signal flavors that catch bug classes mechanical
display tests miss. 30 new tests, 30/30 green via ew-cli.

- **Suggestion state-machine integration** (12 tests,
  `SuggestionStateMachineIntegrationTest`) — wires real
  `SuggestionHandler` + `BaseInputConnection` + `WordPredictor` and
  exercises end-state of typing → backspace, suggestion selection,
  capitalize-I commit, raw:/exact_add: prefix handling, manual
  selection (#63), context window FIFO eviction at MAX_CONTEXT_WORDS=2.
  Mirrors the `ContractionFlickerIntegrationTest` setup pattern for
  OOM-resilient shared `WordPredictor` cache.
- **Dialog-truth Compose** (10 tests, `DialogTruthComposeTest`) —
  isolates `ColorPickerDialog` and `CustomThemeDialog` via
  `createComposeRule().setContent`, captures callbacks with mock
  lambdas, asserts that Cancel does NOT fire the commit callback and
  Apply/Create DOES (with the right value). Locks contracts that
  display-only tests cannot enforce. Includes the
  "Apply does NOT auto-dismiss" invariant that keeps callers in
  control of the close cycle.
- **Rendering-truth instrumented** (8 tests,
  `RenderingTruthInstrumentedTest`) — instantiates real `EmojiView`
  and `SuggestionBar`, asserts post-set-data structural state:
  `EmojiView.ellipsize == null` for real emojis (#118 runtime
  guard), `TruncateAt.END` for emoticons, single-line invariant,
  SuggestionBar dedup + clear semantics. Replacement for Roborazzi
  goldens — Termux ARM64 doesn't reliably ship Robolectric's
  nativeruntime, so pixel diffs would be brittle, but the
  structural-state assertions catch the same regression class.

### Hard-won Compose/IC test lessons

- **`BaseInputConnection.commitText` writes to the IC's own internal
  Editable, NOT to `targetView.getEditableText()`.** The
  `EditText.text` you pass to `BaseInputConnection(view, true)` stays
  empty after commitText. Read back via `inputConnection.editable`
  for ground truth. Burned ~2 ew-cli iterations on this; documenting
  here because the AOSP behavior surprised both our prior
  `ContractionFlickerIntegrationTest` and Gemini's test plan.
- **`PredictionContextTracker.commitWord(word)` lowercases unconditionally**
  before adding to the context window. So capitalize-I
  (`autocapitalize_i_words`) appears at the IC commit boundary,
  never in `getContextWords()`. Tests asserting capitalization MUST
  read back via the IC's editable.
- **`MAX_CONTEXT_WORDS = 2`** in PredictionContextTracker — third
  selection evicts the oldest. Tests expecting 3+ words in context
  are wrong about the prod design.
- **`PredictionCoordinator` lazy-inits `dictionaryManager` only after
  `initializeWordPredictor()` runs.** Reflection-injecting just
  `wordPredictor` leaves `dictionaryManager` null; `addUserWord`,
  `refreshCustomWords`, etc. silently no-op. Inject both fields.
- **`onNodeWithText("My Theme")` does NOT find the
  `OutlinedTextField` itself** — only the placeholder Text node,
  which has no `SetText` semantic action. Use
  `composeTestRule.onNode(hasSetTextAction()).performTextInput(...)`
  to drive Compose text fields where there's no `Modifier.testTag`.

## ✅ Demo UX + perf overhaul (2026-04-19)

Closed out the "gorgeous demo" polish pass:

- **Default dictionary switched to the APK's `en_enhanced.json` (52k
  curated words)** — same file the Android keyboard ships. The
  broader 150k `swipe_vocabulary.json` is retained as the "Full"
  option in a new settings panel. Added
  `SwipeVocabulary.loadFromFlatFreq` so the flat `{word: freq}` dict
  synthesises the common_words / top5000 / wordsByLength structure
  the filter pipeline expects.
- **Auto-insert on swipe**: after `processSwipe` produces filtered
  predictions, the top candidate is appended with a trailing space
  automatically. Multiple swipes chain into a sentence.
  `selectWord()` now REPLACES the last auto-inserted word when a
  different chip is tapped (override UX).
- **Non-words hidden by default**: old pipeline padded results to 5
  by dumping raw beam output into the chip row. Now the raw chips
  appear only when the "Show raw beam output" toggle is on, styled
  distinct (dashed border, muted) with a "raw" label separator.
- **Batched beam-search decoder** (`stepBatched` in `decodeLogits`)
  feeds `target_tokens` at `[num_beams, 20]` with broadcast `memory`,
  running one decoder session per step instead of N. Fallback to
  per-beam on shape errors. ~6–8× decoder speedup.
- **WASM SIMD + threads** enabled via `ort.env.wasm`. Threads silently
  fall back to 1 when GH Pages doesn't serve COOP/COEP headers;
  SIMD is always a win.
- **Settings panel** (gear button next to Dictionary) exposes:
  dictionary, beam width (4/6/8/12), max decode length (15/20/25/35),
  auto-insert, show-raw, batch-beams, WASM SIMD, WASM threads.
  Persisted to `localStorage['cleverkeys.demo.config.v2']`. Changing
  dict or WASM flags reloads the page; everything else applies live.
- **Timing log**: every swipe now logs
  `⏱ swipe → prediction took XXXms (beam=N maxLen=M batched=true)`
  and the status bar shows `Ready (XXXms)`.
- **Skill updated** (`~/.claude/skills/cleverkeys-site-deploy.md`)
  and **memory updated** with the new arch/knobs + the two-dictionary
  distinction + the CDN gzip false-alarm landmine.

## ✅ Web demo restored with Android ONNX arch (2026-04-18)

The /demo/ page was stuck on an "under construction" placeholder because
`web_demo/demo/index.html` was a stub while the full featured 3154-line
`web_demo/swipe-onnx.html` (swipe demo with beam search + custom
dictionary import + niche-words loader) had never been wired in, and
was still pointed at the old encoder/decoder ONNX files with the legacy
`src_mask` / `target_mask` boolean-tensor inputs.

The in-APK model switched to a new signature:
  encoder inputs  = (trajectory_features f32, nearest_keys i32, actual_length i32)
  decoder inputs  = (memory f32, target_tokens i32, actual_src_length i32)
  decoder output  = log_probs (pre-log-softmaxed)

Changes:
- Copied `src/main/assets/models/swipe_encoder_android.onnx` +
  `swipe_decoder_android.onnx` into `web_demo/` so the web demo runs
  the exact same weights the Android build ships.
- Removed the legacy `swipe_model_character_quant.onnx` /
  `swipe_decoder_character_quant.onnx` files from `web_demo/`.
- Rewrote the inference path in `web_demo/demo/index.html`
  (derived from the old `swipe-onnx.html`):
  - `nearest_keys` now int32 (was BigInt64).
  - Dropped `src_mask`; added `actual_length` int32 scalar.
  - Dropped `target_mask`; added `actual_src_length` int32 scalar.
  - Target tokens now int32 (was BigInt64); decoder output read as
    `log_probs` (not `logits`); beam scoring sums log-probs directly
    (no JS softmax pass).
- Rebuilt `web_demo/tokenizer_config.json` to keep both the
  web-demo's `char_to_idx`/expanded `special_tokens` schema and the
  Android tokenizer semantics.
- Deleted the now-superseded `web_demo/swipe-onnx.html` and tightened
  the deploy workflow's demo copy step (no more `elif` fallback).
- Smoke-tested the deploy tree locally: every asset
  (`swipe_encoder_android.onnx`, `swipe_decoder_android.onnx`,
  `swipe_vocabulary.json` (5.2 MB), support JS, tokenizer)
  resolves 200 under `/demo/`.

Preserved behaviour:
- Beam width 8, max length 35, vocabulary filter via
  `SwipeVocabulary.filterPredictions` with personal/custom dictionary
  boosts, niche-words loader, straight-line 2-char fallback, and all
  accessibility hooks.

## ✅ Site polish + F-Droid 1.3.0 metadata + doc skills (2026-04-18)

- **Obtainium restored as primary install CTA** on cleverkeys.app. Hero,
  header "Install" button, InstallTabs (now with an "Obtainium — Recommended"
  tab as default), and footer all lead with the Obtainium deep-link; F-Droid
  stays as secondary. Explanatory subcopy notes the 24–48 h F-Droid lag.
- **Diagnosed + fixed F-Droid 1.2.9 / 1.3.0 pickup regression.** Earlier
  guess (manual MR with Builds triplet) was wrong; my local staging
  `fdroiddata_temp/` was a year-stale snapshot. Real upstream has been
  auto-updating this whole time via `AutoUpdateMode: Version v%v` +
  `UpdateCheckMode: HTTP` that scrapes `releases/latest` HTML with
  regex `VersionCode:\s(\d+)|.|Version:\s([\d.]+)`. Commit
  `a4eaa7e541` (v1.2.9, 2026-01-27) replaced the colon-delimited
  `Version: x.y.z` / `VersionCode: N` lines in the release body with a
  pipe-delimited markdown table, plus removed the guardian comment —
  so the regex stopped matching, the bot couldn't detect new
  versions, and F-Droid froze at 1.2.8 / 102083. Fix landed in
  `.github/workflows/release.yml`: restored the colon-delimited lines
  (kept the human-friendly table below) and put a loud guardian
  comment back to stop it happening again. Replaced our tracked
  mirror `metadata/fdroid/tribixbite.cleverkeys.yml` with the real
  upstream content (36 Builds, bot-managed).
  **To unstick v1.3.0 right now** (future releases will self-fix via
  the workflow): edit the v1.3.0 release body on GitHub to prepend
  `Version: 1.3.0\nVersionCode: 10300`. F-Droid's next bot scan
  (≤24 h) will then auto-add the 103001/2/3 Builds entries. Skill
  doc has the exact `gh release edit` command.
- **README swipe-typing caveat** added next to the multi-language section,
  making clear that swipe currently needs QWERTY + Latin script, and
  pointing to the ROADMAP item ("Layout-Agnostic & Multi-Script Gesture
  Model — Q2–Q3 2026") that tracks the fix. ROADMAP entry expanded with
  explicit timeline + implementation plan.
- **New skill docs** (user-global `~/.claude/skills/`):
  - `cleverkeys-site-deploy.md` — Astro build, CI workflow, custom domain,
    Termux ARM64 native-binding install recipe, cache smoke tests.
  - `cleverkeys-wiki-authoring.md` — content collection layout, remark
    link rewriter, sidebar ordering, rename/delete protocol.
  - `cleverkeys-fdroid-release.md` — ABI-split versionCode math,
    metadata structure, failure modes, per-release checklist.

## ✅ Landing site rewrite: Astro 5 + Svelte 5 + Tailwind v4 (2026-04-17)

Fully replaced the old single-file `web_demo/index.html` with a proper Astro
project under `site/`. New landing matches `svelte-landing-page` + `impeccable`
skill guidance: dark-first purple brand, custom SVG phone mockup with animated
swipe-path demo as a Svelte island, stats ribbon, feature grid, install tabs
(copy-to-clipboard island), language grid, demo/docs CTAs.

Wiki (43 pages) migrated to Astro content collections sourced from
`docs/wiki/**/*.md`. Shared `WikiLayout` with section sidebar, breadcrumbs, new
prose styling. Custom remark plugin rewrites all `.md` cross-refs to clean
`/wiki/<slug>/` routes and redirects spec references to `/specs/…html`.

Custom domain: `site/public/CNAME = cleverkeys.app`. Workflow
(`.github/workflows/deploy-web-demo.yml`) rewritten to install deps with Bun,
run `astro build`, merge legacy `/demo/` and `/specs/` HTML + assets into
`site/dist/`, and emit redirect shims for any old `.html` wiki URLs so external
links don't 404. Fixed a broken wiki reference
(`customization/custom-layouts.md` → split into per-key-actions + custom-layouts).

- Site root: `site/` (Astro 5.18, Svelte 5.55, Tailwind 4.2, sitemap integration)
- Build: `cd site && bun install && bun run build` → `site/dist/`
- **Manual step**: Set "Custom domain" to `cleverkeys.app` in repo
  Settings → Pages (CNAME file handles the certificate).

## ✅ Memory/Performance Optimization (2026-04-09, continued 2026-04-10)

### VocabularyTrie Compact Nodes (f183e1515)
VocabularyTrie used `mutableMapOf<Char, TrieNode>()` (LinkedHashMap) per node.
For 50k English words (~180k nodes), each node cost ~250 bytes average due to
LinkedHashMap overhead (Entry objects, boxed Char keys, linked-list pointers).
Total: ~45MB per trie instance.

**Fix**: Replaced with compact parallel arrays (`CharArray` + `Array<TrieNode?>`).
Leaf nodes share static empty-array singletons (36 bytes each). Linear scan on
≤26 children is faster than HashMap due to CPU cache locality.

**Estimated savings**: ~34MB per trie (45MB → 11MB). ~68MB for bilingual users.

### Dictionary Manager Cache Eviction (b08c21859)
`MainDictionarySource.sharedCache` (companion object) held 50k-word lists + prefix
indices (~7MB per language) for the app's entire lifecycle. The Dictionary Manager
is rarely used after initial setup.

**Fix**: `DictionaryManagerActivity.onDestroy()` calls `MainDictionarySource.invalidateCache()`.

**Estimated savings**: ~7-14MB (1-2 cached languages freed on activity close).

### HashSet Prefix Indices (b08c21859)
`WordPredictor`, `BinaryDictionaryLoader`, and `AsyncDictionaryLoader` used
`mutableSetOf()` (LinkedHashSet) for prefix index values. The linked-list overhead
adds ~16 bytes per entry across ~250k entries.

**Fix**: Switched to `HashSet()` — same uniqueness guarantees, no linked-list overhead.

**Estimated savings**: ~4MB.

### VocabularyTrie Hot Path Allocation Fix (ac5066acd)
Gemini 3 Pro review found `hasPrefix()`, `containsWord()`, `getAllowedNextChars()`
each called `String.lowercase()`, allocating a new String per invocation. During beam
search (beam_width=6, max_length=20), that's ~120 String allocations per swipe — all
immediately GC-eligible.

**Fix**: Replaced with per-character `Char.lowercaseChar()` (primitive, zero-alloc).
Also switched `LinkedHashSet<Char>` to `HashSet<Char>` in `getAllowedNextChars()`.

### Clipboard Filter Icon Theme Fix (23881fe20)
Filter icon and filter dialog tag checkboxes used `android.R.attr.colorAccent` and
`android.R.attr.textColorPrimary` — framework attrs that don't resolve in IME theme
context. Fell back to hardcoded cyan `0xFF4FC3F7` in all themes.

**Fix**: Replaced with `R.attr.colorLabelActivated` and `R.attr.colorLabel` — custom
theme attrs defined by every keyboard theme. Also added `TodoEntry.VALID_STATUSES`
validation on clipboard import to guard against corrupted status values.

### Clipboard UX Fixes (2ba5831c5, f6208d28e)
Issues found during manual testing:

1. **Edit maxLines cap**: EditText had `maxLines="10"` — entries with 11+ lines were
   clipped during editing. Raised to 50.
2. **Todo/pin button feedback**: Toasts invisible in IME context (render behind keyboard).
   Replaced with tab icon pulse animation (`onItemAddedToTab` callback, scale 1.0→1.5→1.0).
   No text = no translations needed. Service `addToTodo()` returns Boolean for dedup detection.
3. **Expand state lost after actions**: `applyFilter()` unconditionally reset page and cleared
   `expandedStates` on every `loadDataAsync()` call. Entries collapsed after tapping any
   action button. Fixed via `applyFilter(resetView: Boolean)` — data reloads pass `false`.
4. **Filter dialog Match toggle overlap**: Switch `showText="true"` rendered "ANY"/"ALL" on
   the switch track, overflowing on narrow IME panels. Removed showText, added dynamic label
   "Match: Any" / "Match: All" updated via OnCheckedChangeListener. Tags header margin
   increased from 4dp to 12dp for clear visual separation.

### README Rewrite (013a0e265)
README over-emphasized "only open source swipe engine" — restructured to showcase full
feature set: clipboard system, multi-language hot-swap, GIF panel, TrackPoint cursor,
autocorrect with contractions, 208 short-swipe actions, tags, regex search, etc.

### Cross-Source Cache Coherence (b83109146)
Enabling words in Disabled tab didn't make them appear in Active tab. Root cause:
`DisabledDictionarySource.toggleWord()` updates SharedPreferences but `MainDictionarySource`
caches 50k DictionaryWord objects with stale `.enabled` flags.

**Fix**: Added `DictionaryDataSource.onRefresh()` interface method. `MainDictionarySource`
overrides to re-scan cached words against current disabled set. O(n) scan ~50k words <5ms.

### Coil Memory Cache Cap
Coil 2.x defaults to 25% of available RAM (~250MB) for memory cache. For an IME loading
80px WebP thumbnails (~5KB each), this was the primary contributor to the 500MB+ running
services footprint. Capped at 32MB — holds ~6000 thumbnails, 64x the 100-item page size.

**Fix (05404568e)**: `GifGridView.kt` — explicit `MemoryCache.Builder.maxSizeBytes(32MB)`.

### Predictor Eviction + ONNX Cleanup
`DictionaryManager.predictors` used `getOrPut()` but never removed entries. Each
WordPredictor holds ~5-10MB. Switching N languages leaked N×5-10MB for the keyboard's
lifetime. Additionally, `PredictionCoordinator.shutdown()` set `neuralEngine = null`
without calling `cleanup()`, leaking native OrtSession resources.

**Fix (220df6204, c985bf372)**:
- `DictionaryManager.setLanguage()` evicts predictors not in configured language set
- Configured set = up to 4 languages (primary, secondary, alt_primary, alt_secondary)
- `loadDictionaryAsync` callback guards against orphaned observer (`predictors[code] === this`)
- `DictionaryManager.cleanup()` releases all predictor instances on service destroy
- `PredictionCoordinator.shutdown()` calls `neuralEngine.cleanup()` + `dictionaryManager.cleanup()`
- Note: shutdown only fires on app update/disable, not during normal use

**Estimated savings**: ~220MB (Coil ~218MB + predictors ~5-10MB per unused language).

## ✅ Clipboard Edit Mode — Visibility Check Fix (2026-04-09)
Edit mode on pinned/todo tabs appeared to work (UI showed EditText) but typed keys had
no visible effect. Root cause: `activeEditingEditText` fast path checked `windowToken != null`
but NOT `visibility == VISIBLE`. When `loadDataAsync()` completed during edit mode (tab switch
race), `notifyDataSetChanged()` recycled the cached editField to a different position (GONE)
while it retained a valid windowToken. All setText() calls went to the invisible recycled view.

**Fix (6835ba57c)**: Added `et.visibility == VISIBLE` check to fast path. Falls through to
slow path (child search) when cached ref is recycled/GONE.

**Repro**: Edit + delete entry in history → switch to pinned → edit entry → type = no response.

## Clipboard Entry Duration Fix — Settings Bug + Stale Expiry Rescue (2026-03-31)
Entry Duration slider was missing from main SettingsActivity — only existed in dead
ClipboardSettingsActivity (not in manifest, never launched). Users could not configure
how long entries persist. Three root causes of silent entry deletion:

1. **Dead class**: Duration slider only in `ClipboardSettingsActivity` (unreachable)
2. **Default mismatch**: ClipboardSettingsActivity defaulted `clipboard_history_enabled`
   to `false` (hiding all config UI) while Config defaults to `true`
3. **Stale expiry**: Old entries carried 7-day TTL from before `-1` (never) default

**Fixes (ff6a03b, 03739d1)**:
- Added Entry Duration slider to SettingsActivity (9 presets: 1h→30d→Never)
- Added `clipboardHistoryDuration` state var + prefs loading + searchable setting
- Fixed ClipboardSettingsActivity defaults → use `Defaults.*` constants
- Added `ClipboardDatabase.rescueExpiredEntries()` — updates stale expiry→MAX_VALUE
- ClipboardHistoryService: rescue instead of delete when duration is "never"
- `clearExpiredAndGetHistory()`: skip time-based cleanup when TTL is infinite
- Warning text when count unlimited but duration finite

**Remaining**: Device testing — verify Duration slider visible in Clipboard settings section,
verify "Never expire" stops auto-deletion, verify old entries rescued after app restart.

## Clipboard UI Overhaul — Icons, Tap-to-Expand, Tags & Status (2026-03-28)
Replaced emoji tab icons (📋📌✓) with vector drawable ImageViews for consistent theming.
Restructured entry layout: vertical button column on right side (primary → secondary → edit
rows stacked). Reduces default button clutter from 6 to 3 buttons.

**Changes (4c273da, b7947f7)**:
- 6 new icons: ic_tab_history, ic_tab_pinned, ic_tab_todos, ic_tag, ic_unpin, ic_status_cycle
- 5 existing icons updated to outline style for visual consistency
- ClipboardEntry gains `tags: List<String>` + `todoStatus: String?` fields
- getPinnedEntries()/getTodoEntries() now SELECT tags/status columns
- ClipboardHistoryService wrappers: setPinnedTags, setTodoTags, getAllPinnedTags, getAllTodoTags
- Tab-aware secondary buttons: History(pin/todo), Pinned(unpin/todo/tags), Todos(done/status/tags)
- Delete button gated behind edit mode (edit_buttons row 3, under cancel)
- Done button for todos: one-tap toggle between active↔completed
- cycleTodoStatus(): active→planned→completed with [plan]/[done] prefix + strikethrough
- Non-breaking spaces in timestamps prevent date wrapping mid-unit
- ClipboardTagDialog: AlertDialog with FlowLayout chips, suggestions, new tag input
- ClipboardManager tab fields: TextView? → ImageView?
- Test fix: clipboard_entry_normal_buttons → primary_buttons (Espresso)

**Build**: compileDebugKotlin OK, 1041 pure tests pass, release APK builds.
**Device tested**: History tab verified — buttons stack vertically on right side, secondary row
reveals on expand with correct tab-specific icons, no whitespace issues, timestamps don't wrap.
**Additional fixes (9868e4c, b597b0f)**:
- Delete button isolated on own row (row 4) below save/cancel — prevents accidental presses
- Tag dialog constrained to 60% of panel height (max 320dp), positioned at top
- Tag input key routing: full chain KeyEventHandler→KeyboardReceiver→ClipboardManager→View
- Tag mode checked before edit mode in key routing priority

**Inline tag panel conversion (5f15ad5)**:
- Replaced AlertDialog with inline panel in clipboard_pane.xml (mutually exclusive with entry list)
- ClipboardTagDialog.kt → ClipboardTagPanel: populate() builds into provided LinearLayout
- Tag EditText ownership moved from ClipboardHistoryView to ClipboardManager
- ClipboardHistoryView.onTagPanelRequested callback replaces direct dialog call
- Header row with truncated entry preview + close button
- Theme-aware colors via resolveThemeColor (colorLabel, colorSubLabel, colorKey)
- Panel auto-hides on tab switch or pane close

**Skill files created (.claude/skills/)**:
- ime-key-routing.md — IME key routing chain pattern, priority order, how to add new modes
- clipboard-panel-architecture.md — Panel layout, tabs, modes, data flow, common gotchas

**Tag panel input fixes (90d95a6, 946ce9b, a3e5693)**:
- Fix 1: setText()+setSelection() pattern instead of append()/editable.replace() (IME-owned views)
- Fix 2: State machine mutual exclusion — exitEditMode()+clearSearch() on tag open, tag guards on
  tab clicks, edit mode callback closes tag panel, setTagModeLockUI() dims tabs during tagging
- Fix 3 (ROOT CAUSE): KeyEventReceiverBridge.kt was missing tag mode delegation methods
  (isClipboardTagMode, insertToClipboardTag, backspaceClipboardTag). KeyEventHandler.recv is the
  bridge, not KeyboardReceiver directly — calls fell through to IReceiver defaults (false/no-op).
  Same bug class as emoji search (#41 v7). Skill updated: .claude/skills/ime-key-routing/SKILL.md

**Filter dialog extension (023b5da)**:
- Renamed clipboard_date_filter_dialog → clipboard_filter_dialog (ScrollView-wrapped)
- TODOS tab: status checkboxes (Active/Planned/Completed) with apply guard
- PINNED+TODOS tabs: dynamic tag checkboxes with OR/AND match toggle
- HISTORY tab: date section only (tags/status sections hidden)
- Filter icon tints accent when any filter is active
- clearAllFilters() resets all dimensions, tag/status reset on tab switch

**Remaining (manual device verification)**:
- [ ] Filter dialog: HISTORY tab shows date section only
- [ ] Filter dialog: PINNED tab shows date + tags (no status)
- [ ] Filter dialog: TODOS tab shows date + status + tags
- [ ] Filter dialog: status checkboxes filter correctly
- [ ] Filter dialog: tag checkboxes filter correctly (OR + AND modes)
- [ ] Filter dialog: Clear resets all, icon tint resets
- [ ] Filter dialog: can't Apply with all status unchecked
- [ ] Tag panel: typing works into tag EditText (input captured, not sent to app)
- [ ] Tag panel: chip add/remove, close restores list
- [ ] Pinned tab: unpin/todo/tags buttons on expand
- [ ] Todos tab: done/status/tags buttons on expand
- [ ] Edit mode: delete on own row below save/cancel
- [x] Remove diagnostic Toast+Log after tag input confirmed — fixed in 18ec94094
- [x] Edit mode: arrow keys + Enter routed to inline EditText — fixed in 2da276127
- [x] Edit mode: full setText+setSelection rewrite (editable.replace/dispatchKeyEvent broken on IME EditText) — f1e80d0ff
- [x] Edit mode: TextWatcher cursor corruption fix (setText resets cursor to 0, TextWatcher captured wrong pos) — f1e80d0ff
- [x] Edit mode: delete_entry exits edit mode (prevents isEditing() blocking all buttons) — f1e80d0ff
- [x] Todo status filter: default (active only) was skipping filter pass, showing planned/completed — f1e80d0ff
- [x] Edit mode: inputType="none" → "textMultiLine" — 3f0a25c55 — REVERTED: textMultiLine causes restartInput() after newline
- [x] Edit mode: revert to inputType="none" (TYPE_NULL is IME-safe, Editable spans work regardless) — 03c0ab424
- [x] Edit mode: use editingCursorPosition as source of truth instead of et.selectionStart — 3f0a25c55
- [x] Edit mode: delete_entry always cancels edit mode (was only matching on content) — 3f0a25c55
- [x] Edit mode: reverse cursor priority — trust et.selectionStart first (textMultiLine makes it reliable), editingCursorPosition as view-recycling fallback — 824c3f764
- [x] Edit mode: restore selection handling in insertEditText (selectAll+type replaces) and backspaceEditText (selectAll+backspace clears) — 824c3f764
- [x] Edit mode: rescue cursor from active EditText in getView() to preserve tap-to-reposition — 0fa3f53c9 — REMOVED: unnecessary with scrap view guard
- [x] Edit mode: guard editingEditText against ListView scrap view theft — 4139fd00d
  Root cause: Enter → height change → measureHeightOfChildren() → getView(scrap) → editingEditText overwritten with invisible detached view → all subsequent input lost
- [x] Edit mode: dynamic activeEditingEditText property (windowToken + child search fallback) — 00d8b7381
  Belt+suspenders: guard prevents scrap theft, dynamic property recovers if reference goes stale.
  Also: direct editingInProgressText sync in insertEditText/backspaceEditText/cutFromEditText,
  save_edit() reads editingInProgressText instead of potentially-stale EditText widget.
- [x] Edit mode: restructure getView guard — cursor/listeners/TextWatcher outside guard — 002a89409
  Guard was too broad: setSelection, setOnClickListener, TextWatcher all inside guard.
  After ListView recycles view (Enter → height change), new view missed all setup.
  Bug 1: cursor jumped to 0 after Enter (setText resets, setSelection was guarded).
  Bug 2: save/cancel/delete buttons stopped working (new widget, no listeners).
  Bug 3: Enter appeared broken on pinned/todos (manifestation of bugs 1+2).
  Fix: guard only protects editingEditText=editField. All other setup runs every getView call.
  TextWatcher uses tag-based cleanup (getTag/setTag) to prevent accumulation.
  Documented in skills: ime-key-routing.md "ListView Scrap View Architecture".
- [x] Edit mode: Gemini review — TextWatcher cleanup in normal-mode, isEditing() guard, save_edit simplify — 3bff571f9
  Gemini 3 Pro confirmed: guard restructure correct, scrap windowToken=null (safe), architecture sound.
- [ ] Edit mode: verify Enter, arrows, paste, backspace, tap-to-reposition, save/cancel/delete work on all tabs

## Clipboard Regex Search — COMPLETE (2026-03-27)
VSCode-style `.*` toggle button in search bar. OFF = plain substring match (unchanged),
ON = regex with case-insensitive matching. Glob shorthand: bare `*` → `.*`, bare `?` → `.`.
Full regex power available (anchors, alternation, character classes, escape sequences).
Invalid regex shows red text, matches nothing, no crash. State resets on search clear.
**Files**: ClipboardSearchUtils.kt (pure Kotlin), ClipboardHistoryView.kt (filter logic),
ClipboardManager.kt (toggle wiring + error feedback), clipboard_pane.xml (toggle button).
**Tests (fe60dfc)**: 31 JVM tests — shorthand expansion (17), regex matching (10), error handling (4).
**Remaining**: Device testing — verify toggle appears, glob matching, `^http` anchoring, invalid regex red text.

## Inline Clipboard Editing — COMPLETE (2026-03-27)
Tap pencil icon on text entry → inline EditText with save/cancel. Key routing via IReceiver
pattern (same as search bar). Database: EditEntryResult + per-table update with dedup guard.
COPY semantics preserved across tabs. Mutual exclusion with search mode.
**Bug fixes (8413dc6)**: 3 user-reported bugs resolved with 10 regression tests:
1. Search/edit conflict — entering edit now clears search; routing order swapped (edit before search)
2. Cut drift — content-identity tracking replaces position-based (survives list shifts from cut)
3. Empty text breaks typing — editingInProgressText + TextWatcher + cursor clamping + reload suppression
**Tests (c7c7253, 76bdb2c, 57bfa8b)**: 45 instrumented tests total:
- 23 original (20 direct getView + 3 Activity-hosted Bug #3 lifecycle)
- 16 new: paste (4), cut (5), selectAll (4), save_edit (3) — discovered ClipboardManager name shadow bug
- 6 Espresso UI tests: tap edit/save/cancel buttons, verify view state transitions, media entry guard
All pass on Pixel7 API 34 via emulator.wtf.
**Bug fix (76bdb2c)**: ClipboardManager name shadow — Kotlin resolved same-package class instead of android.content.ClipboardManager, silently breaking paste/cut/long-press copy. Fixed with import alias.
**Bug fix (25f2584)**: Search filter preserved when entering edit mode — only disables search input routing, keeps filter visible.
**Bug fix (bbff54c)**: UI lockdown during edit mode — search bar, tabs, pagination, date filter, entry actions all blocked during edit. Save button disabled when content blank. Paste-from-clipboard-pane uses sendTextDirect() to bypass edit routing. onEditModeExited callback restores UI state.
**Feature tests (38a12ca)**: 55 ClipboardFeatureTest covering tags (16), todo status (7), text-only export (5), export/import roundtrip (5), COPY semantics (4), media model/ref tracking (8), config toggles (2), v2 compat (1), long-press media copy bug (2), export format (4), pinned position (1).
**Feature tests batch 2 (048670d)**: 48 ClipboardFeatureTest2 covering getFormattedText spans (4: strikethrough, prefix, color), toClipboardEntry conversions (3), getRelativeTime boundaries (8: 60s/60m/24h/yesterday/days/week/timestamp fields), formatDate consistency (1), isMedia on PinnedEntry/TodoEntry (2), tagsToJson roundtrip (2), StorageStats accuracy (4: empty/counts/size/expired), edit entry dedup/blank/trim/hash/preserve (8), empty DB export (2), import dedup (2), Unicode roundtrip (2), forward compat (1), entry ordering (3), large content 50KB (2).
**Known bugs documented in tests**:
- Long-press media entry copies filename as plain text instead of URI+image (ClipData.newPlainText vs newUri)
- SettingsActivity export only does JSON — ZIP export exists in BackupRestoreManager but isn't wired from settings
**Remaining**: Device testing — verify delete-until-empty + retype works, search tap blocked during edit, tab switch blocked.

## Content URI Support + Media Clipboard (v3→v4) — COMPLETE (2026-03-26)
All 9 phases implemented and compiling:
1. ✅ Schema v4 migration (mime_type, thumbnail_blob, media_path columns)
2. ✅ ClipboardMediaManager (MIME-aware storage, thumbnails, cleanup)
3. ✅ Content URI streaming in addCurrentClip (IO dispatch + Binder bypass)
4. ✅ MIME-agnostic media capture from system clipboard
5. ✅ Database CRUD for media-aware entries (enriched return types)
6. ✅ Media rendering in clipboard history view (thumbnails + MIME icons)
7. ✅ Media paste via commitContent + FileProvider (all MIME types)
8. ✅ Dual export format (JSON text-only + ZIP full backup with media)
9. ✅ Media clipboard settings + orphan cleanup

**Documentation**: All 8 docs updated for v4 (a8d5127) — spec rewrite, wiki guides, FAQ, privacy, backup-restore, TOC.
**Remaining**: Device testing — build release APK, install, test image/video/PDF copy-paste end-to-end.

## Open Issues — Corrected from GitHub (2026-02-25)

### Phase 1 — Simple Fixes (completed)
- ✅ **#51** KEYBOARD_OPACITY 81→100 (transparent background on first use)
- ✅ **#96** WordListFragment.refresh() preserves search/sort state
- ✅ **#50** Swedish language detection patterns added to LanguageDetector
- ✅ **IssueRegressionTest.kt** — 57 pure JVM tests covering all open bugs

### Phase 2 — Close Already-Completed Issues (user will close)
Issues already implemented, need user verification + close:
- **#21** Subkey system (long-press alternate chars) — already closed
- **#48** Context-aware predictions / inline autofill — already closed
- **#50** Swedish language detection — implemented, still open
- **#62** Password manager clipboard exclusion — already closed
- ✅ **#70** Scoped storage import fix — 6-step fallback + json_base64 bypass (6888f77f7)
- **#74** Haptic not disabled when Vibrate Feedback disabled — per-event controls exist
- **#81** Separate Long-Press Repeat for Backspace vs Character — config exists
- ✅ **#82** Auto-space before tapped suggestion — new `auto_space_before_suggestion` toggle (821f943fb)

### Bugs — Confirmed Real Issues
- **#30** Per-key short swipe customization to keyboard events does nothing
  - v1.1.7.8, Android 16. Customizing P/O/K/J short swipes to keyboard events
- ✅ **#35** Overly dark darkmode — fixed in commit 9213de835 (settings uses DayNight theme)
- **#55** Crashes on ancient phone — Nexus 6 / Android 11 / LineageOS
  - Keyboard exits immediately on use; likely ONNX or memory issue on old device
- **#71** Opening clipboard causes device freeze for 2-3 seconds — **FIX NEXT (priority 1)**
  - v1.2.5, Android 15. ClipboardHistoryView.init{} calls clearExpiredAndGetHistory() sync on UI thread
  - Fix: manual CoroutineScope(SupervisorJob()+Dispatchers.Main) in onAttachedToWindow, cancel in
    onDetachedFromWindow. Do NOT use findViewTreeLifecycleOwner (null in IME context).
  - Move db call to withContext(Dispatchers.IO), replace history reference atomically on Main thread
  - Register OnClipboardHistoryChange callback safely — handler must tolerate pre-load empty state
  - Risk: medium. Isolated to ClipboardHistoryView.kt. Gemini 3.1 Pro validated (2026-03-02)
- **#75** Swipe behaviour broken on Swiss French QWERTZ layout
  - Pixel 8a, Android 16 LineageOS. Swiping on QWERTZ layout misbehaves
- **#77** Cannot completely disable Greek/Math toggle in custom XML layout
  - v1.2.5, Android 15. bottom_row="false" custom layout, Greek/Math key persists
- **#78** Word prediction doesn't replace typed text (flicker issue) — **FIX LAST (priority 3, high risk)**
  - v1.2.5, Android 15. SuggestionHandler calls deleteSurroundingText then commitText
  - Root cause: two separate IPC calls cause visible flicker. Missing batch edit wrapping.
  - Phase 1 (safe): wrap NON-TERMUX path in beginBatchEdit/endBatchEdit. Skip Termux path
    (KEYCODE_DEL/DPAD_RIGHT bypass IC batching, wrapping is useless). Apps that ignore
    batch edit degrade gracefully to current behavior (no worse).
  - Phase 1 bonus: batch edit coalesces onUpdateSelection → contextTracker sees one update
    instead of intermediate "deleted but not replaced" state. Actually HELPS cursor sync.
  - Phase 2 (deferred): composing-aware replacement with setComposingRegion (risky, varies by app)
  - Do NOT call finishComposingText() before commitText (causes duplication)
  - Test in: Chrome URL bar (hardest), mid-word cursor replacement, Samsung OneUI
  - Risk: high (touches typing core). Gemini 3.1 Pro validated (2026-03-02)
- **#79** UI/Header flickering at top of screen during settings scrolling — **FIX SECOND (priority 2)**
  - v1.2.5, Android 15. AnimatedVisibility + expandVertically in 11+ CollapsibleSettingsSections
    inside Column+verticalScroll forces full remeasure on expand/collapse during scroll
  - Phase 1 (now): replace AnimatedVisibility with Modifier.animateContentSize() on inner Column.
    ~5 line change per section. animateContentSize handles conditional if(expanded) content fine.
    Memory concern (always-composed collapsed) is negligible for settings sections.
  - Phase 2 (deferred): LazyColumn migration. Only if scroll jump on collapse is unacceptable.
  - Known limitation: scroll position may jump slightly when section above viewport collapses.
    Only LazyColumn has proper scroll anchoring. Acceptable for Phase 1 (cosmetic fix for cosmetic bug).
  - Risk: low. Gemini 3.1 Pro validated (2026-03-02)
- **#83** "Keys per direction" not used on average length swipe
  - v1.2.5, Android 12. Short swipe keys inaccessible at normal swipe length
- ✅ **#92** Custom background color ignored in custom themes — fixed 737dd0c16
  - Theme.colorKeyboardBackground populated from scheme, Keyboard2View applies programmatically
- **#96** Dictionary search resets after dis/enabling a word
  - v1.2.8, Android 16. Already fixed (WordListFragment.refresh preserves state)
- ✅ **#104** Turning off compose key breaks touchpad/arrow keys — fixed 279890c43
  - Short swipe on null key0 now computes direction directly in deferred nav handler

### Features — Low/Medium Effort
- ✅ **#35** (already fixed) Settings dark mode follows system theme (DayNight)
- **#59** Clipboard delete option + individual item delete + copy timestamps
- **#67** Script error — build_all_languages.py references missing get_wordlist.py
  - `python3 build_all_languages.py --lang fr` fails; get_wordlist.py not in repo
- **#72** Capitalize suggestions for "I" and proper nouns
  - I and contractions (I'll, I'm, I'd) + names should retain capitalization
- **#84** Smart Punctuation with configurable time threshold
  - Only apply smart punctuation within a time interval; precise formatting needed
- **#87** Long swipes should map to short swipes when swipe typing disabled
  - Currently long swipes treated as taps when swipe typing off; should be short swipes
- **#93** Custom Themes: add hex color input field
  - Sliders are hard to use for precise color matching; hex input requested
- **#94** Copy version info on long press of Version Information modal
  - For easier bug reporting — long press to copy version to clipboard
- **#97** Request to disable/remove English dictionary
  - Polish user: English dictionary suggests wrong words; wants to disable it
- **#99** Unclear/outdated documentation of build_langpack.py
  - Hungarian user tried to build langpack; docs incomplete/outdated
- ✅ **#107** Clipboard: Long-press copies to system clipboard (c5e1eb6fc)
- ✅ **#108** Clipboard: Move re-copied text to top of list (72adabb9f)
- ✅ **#109** Improve the look of the autofill suggestion style (72adabb9f + display cutoff fix)
- ✅ **#113** Paste shortcut works in Termux — Ctrl+V fallback for terminal apps (72adabb9f + c5e1eb6fc short swipe fix)
- ✅ **#110** Backspace undo swipe (fixed bug) + backspace undo autocorrect (new feature)

### Features — High Effort / Community
- **#26** Docs: clarify language support + update README comparison table
  - README implies broader language support than actual; needs accuracy
- **#31** Next word prediction / Cyrillic layout prediction
  - T9/prediction only works for English; Cyrillic layouts get no suggestions
- **#49** Turkish language support — dictionary + keyboard layout
- **#52** MessageEase layout contribution + gesture tuning concepts
  - Community layout contribution; novel gesture/UX interaction patterns
- **#58** Scaling number keyboard — number pad wastes space, should resize
- **#61** Switch between more than 2 languages actively
- **#68** Greek dictionary — suggestion to use HeliBoard dictionaries
- **#69** Two finger swiping — unique feature request (Nintype-style)
- **#80** Clipboard Suggestion Strip + UI navigation improvements
- **#88** Arabic language support
- **#90** Custom size for keyboard/row — bottom_row="false" sizing bug
- **#101** Autocorrect/gesture recognition training game
  - FUTO-style training mode to improve neural model in safe environment
- **#111** Expanded comparison table for Urik keyboard

### Deferred
- **#89** Google Play Store Release — requires Play Store account + compliance

### GIF Panel — COMPLETE
- All 9 implementation steps done. File-picker import working.
  User has tested and confirmed GIF pack import/removal/display functional.

---

## Completed (2026-02-28)
- ✅ **Text limit raised + paste_pinned commands** (e78d1a47b):
  - Removed arbitrary 100-char limit on TEXT actions (now 4096, matching MAX_ACTION_LENGTH)
  - Added paste_pinned_1..5 commands to CommandRegistry (CLIPBOARD category)
  - CustomShortSwipeExecutor reads Nth pinned entry via ClipboardDatabase.getInstance()
  - Graceful error: toast "Pinned entry #N not found (X pinned)" when index exceeds pins
  - **ew-cli**: 14/14 PastePinnedCommandTest pass; full suite 789 tests, 788 pass, 1 flaky (VocabularyRankingTest)
  - Wiki/spec docs updated: per-key-actions.md, clipboard-history.md, short-swipe-customization.md
- ✅ **Paste in custom text input** (905bd8d2e):
  - Compose OutlinedTextField in Dialog doesn't receive performContextMenuAction(paste) from IME
  - Added trailing paste icon button using ClipboardManager.primaryClip directly
  - Auto-focuses text field on section open via FocusRequester + LaunchedEffect
- ✅ **#113 short swipe paste in Termux** (c5e1eb6fc):
  - CustomShortSwipeExecutor.handlePaste() sends Ctrl+V in terminal apps
  - Both AvailableCommand.PASTE and CommandRegistry "paste" paths fixed
  - Previously only KeyEventHandler.handlePaste() had terminal fallback
- ✅ **#107 clipboard long-press copy** (c5e1eb6fc):
  - Long-press on clipboard history entry copies text to system clipboard
  - Uses ClipboardManager.setPrimaryClip() with toast confirmation
- ✅ **ClipboardDatabaseTest dedup fix** (c5e1eb6fc):
  - Test expected `false` for duplicate add, but #108 changed to move-to-top (returns `true`)
  - Updated assertion: `assertFalse` → `assertTrue`, message updated

## Completed (2026-03-15)
- ✅ **Contraction suggestion flicker — pipeline symmetry fix** (f6584c33e, c021fc8dd):
  - **Root cause**: SuggestionHandler (typing path) and InputCoordinator (cursor sync path)
    posted different predictions to the same SuggestionBar. Cursor sync fires ~100ms after
    typing, overwriting with stale/different results → visible flicker
  - **Fix**: Made both pipelines produce identical output (paired/non-paired contractions,
    I-word capitalization, exact_add, prefix guard). SuggestionBar deduplicates identical content
  - **Paired contraction prefix guard** (ADR-009): `prefix.length >= 3` blocks single-char
    entries like "t"→"t's" from corrupting frequency ranking
  - **exact_add in cursor sync** (ADR-008): InputCoordinator now appends `exact_add:$word`
    for non-dictionary words, matching SuggestionHandler behavior
  - **Context clearance** (ADR-010): `contextTracker.clearAll()` in onFinishInputView()
    prevents cross-app text leaking
  - Handler.post() replaces View.post() for detached-view safety
- ✅ **Contraction flicker tests** (5960751d0, 0bb56b844):
  - ContractionFlickerTest: 20 instrumented tests (prefix guard, pipeline symmetry)
  - ContractionFlickerIntegrationTest: 7 instrumented tests (real component wiring)
  - JVM source-scanning tests verify both pipelines contain required logic
  - 987 JVM tests, 887 instrumented tests — all pass
- ✅ **Flaky SettingsSearchTest fix** (639c7b989):
  - "backspace" query returned 5 results overflowing 200dp search results card
  - Changed to "backspace undo" (2 results, both visible without scrolling)
- ✅ **Spec/doc updates** (9d730ac48):
  - ADR-008, ADR-009, ADR-010 in architectural-decisions.md
  - Dual pipeline section in core-keyboard-system.md
  - Cursor sync pipeline in cursor-aware-predictions.md
  - Updated test counts in testing-strategy.md, ew-cli skill, MEMORY.md

## Completed (2026-02-27)
- ✅ **#110 backspace undo swipe + autocorrect** (8d4bdf19f, 3a030003d):
  - **Bug fix 1**: swipe undo broken — `wasLastInputSwipe` cleared by `onSuggestionSelected()`
    before backspace handler could check it. Replaced with `lastAutocorrectOriginalWord` null-check
  - **Bug fix 2**: `KeyEventReceiverBridge` never delegated the 5 IReceiver backspace undo methods,
    so both features were dead code at runtime. Bridge now delegates to KeyboardReceiver.
  - **New feature**: GBoard-style backspace undo autocorrect — pressing backspace immediately
    after autocorrect reverts to original word. Does NOT add to dictionary (lighter than suggestion bar undo)
  - New `backspace_undo_autocorrect` toggle (default ON), gated by autocorrect_enabled
  - 26 source-scanning + context tracker tests (BackspaceUndoTest.kt)
- ✅ **#108 clipboard dedup reorder** (72adabb9f):
  - Duplicate clipboard entries now move to top instead of being silently ignored
  - Updates timestamp + expiry on existing row (no delete/reinsert)
- ✅ **#113 Termux paste** (72adabb9f):
  - Paste key sends Ctrl+V key event in terminal apps (Termux, ConnectBot, etc.)
  - Uses TerminalUtils.isTerminalApp() for detection
  - Added getCurrentEditorInfo() to KeyEventHandler.IReceiver interface
- ✅ **#109 autofill chip style + display cutoff** (72adabb9f + fix):
  - Larger text (14sp title, 11sp subtitle), 8dp horizontal padding
  - Max chip width uses display width (was hardcoded 740px)
  - Chip background: lighter gray (#353535), subtle border, 20dp corner radius
  - **Display cutoff fix**: SuggestionBar 8dp padding was stealing 16dp from 40dp container,
    leaving only 24dp for autofill chips. Padding now removed in password/autofill mode.
  - InlinePresentationSpec height aligned to actual 40dp container (was 44dp from resource)
  - Explicit `visibility = VISIBLE` in setInlineAutofillView() for safety
  - **ew-cli instrumented tests**: 15/15 pass on Pixel7 API 34 (SuggestionBarAutofillTest.kt)
- ✅ **#82 auto_space_before_suggestion** (823f2f16e):
  - New boolean toggle: controls leading space before tapped suggestions
  - When disabled: "this:" + tap "english" → "this:english" (no leading space)
  - Swipe auto-inserts always add leading space (preserves word separation)
  - Both code paths gated (SuggestionHandler.kt + InputCoordinator.kt)
  - Settings UI: toggle in Word Prediction section, searchable
- ✅ **GIF panel merged to main** (6d4e6ca6d):
  - Merged feature/gif-panel-clean branch (39 commits)
  - 866 pure JVM tests pass (790 main + 76 GIF)

## Completed (2026-02-25)
- ✅ **56 new instrumented tests** (5e4762c33):
  - TypingSimulationTest: +25 tests (REAL_WORD_CONTRACTION_BASES + extended autocorrect)
  - DictionaryDataSourceTest: +19 tests (disabled filtering, shared cache, toggle coherence)
  - VocabularyRankingTest: +12 tests (contraction scoring, trie, paired base handling)
  - TypingSimulationTest refactored to shared singleton predictor (OOM-resilient)
  - ew-cli: 650 tests, 2 OOM flakes (unrelated), 0 real failures
- ✅ **3 UX fixes** (b13402e88):
  - **Contraction swipe ranking**: Promoted contraction vocabulary entries from
    tier 1 (0.6f freq, 1.0× boost) to tier 2 (0.88f freq, 1.3× boost). Existing
    binary dict synthetic entries also upgraded. Variant fallback raised to 0.85f.
    Words like "don't", "doesn't", "she'll" now compete fairly with common words.
  - **Disabled words in ACTIVE tab**: Added `enabled == true` filter in
    `WordListFragment.loadWords()` and `filter()` for ACTIVE tab only.
    Disabled words now only appear in the DISABLED tab as expected.
  - **Dictionary Manager slow load**: Shared `MainDictionarySource` cache
    (50k words + prefix index) across instances via companion object static
    cache. First open still loads from disk; subsequent opens are instant.
    Added `invalidateCache()` method for language changes.
- ✅ **Prior session fix** (f29fa33eb): Replaced contraction_pairings.json
  file I/O with curated `REAL_WORD_CONTRACTION_BASES` constant set (11 words)
  to avoid false positives ("hes"/"shes"/"intl" are not real English words)

## Completed (2026-02-24)
- ✅ **5 prediction/dictionary bug fixes** (7c509a3d):
  - **Bug 4**: Dictionary Manager toggle not updating UI — stale `cachedWords` in
    `MainDictionarySource.getAllWords()`. Fix: `DictionaryWord.enabled` → `var`,
    update cache in-place on toggle (no 50k-word reload)
  - **Bug 5**: Contraction frequency N+1 perf regression in `OptimizedVocabulary.kt`
    — `getWordsWithPrefix()` called per contraction during scoring. Fix: build
    `contractionFrequencyCache` at load time, O(1) lookup in hot path
  - **Bug 21**: Custom word "Boston" overridden by disabled "boston" in tap typing —
    `isWordDisabled()` unconditional. Fix: track `customAndUserWords` set, exempt
    from disabled check (custom word wins over disabled)
  - **Bug 22**: Paired contractions missing for tap-typing (its → it's) —
    `SuggestionHandler` only called `getNonPairedMapping()`. Fix: add
    `pairedContractions` map to `ContractionManager`, inject paired variants
  - **Bug 23**: Autocorrect not applying contractions (im → I'm) — contraction
    aliases added to dictionary made `autoCorrect()` skip them. Fix: track
    `contractionAliases` map, check before dictionary containsKey
- ✅ **TypingSimulationTest.kt**: 37 instrumented end-to-end tests — ALL PASSING on ew-cli
  - Paired contraction lookup (its, well, were, hell)
  - Non-paired contraction mapping (dont, cant, im, wont)
  - Autocorrect contraction expansion with I-capitalization
  - Dictionary toggle cache coherence (toggle + re-fetch without reload)
  - Custom word override of disabled dictionary entries
  - End-to-end typing scenarios (contraction-heavy sentences)
  - Prediction pipeline integration (scores, ordering, empty input)
  - Verified: 675 total instrumented tests, 0 failures (Pixel7 API 34)
- ✅ **3 additional fixes discovered during ew-cli testing** (4ba4609, baedaea):
  - Test wiring: TypingSimulationTest missing `predictor.setConfig(config)` call
  - Contraction aliases: binary dict contains synthetic "dont"/"cant" entries —
    now uses `contraction_pairings.json` as real-word authority instead of dict check
  - Paired classification: `loadMappings()` now loads JSON paired data after binary
    to fix misclassification of "well"/"were"/"hell" in binary derivation

## Completed (2026-02-17)
- ✅ **Dictionary pipeline spec + skill**: Full architecture documentation
  - `docs/specs/english-dictionary-pipeline.md` — build flow, contraction system, quality issues
  - `.claude/skills/dictionary-pipeline/SKILL.md` — build commands, key files, pitfalls
  - Traced en_enhanced.bin lineage: V1 (upstream 49k) → V3 (curated 52k, 15 typos removed)
  - Identified remaining misspellings: teh, wich, hav still in V3 dictionary
  - Identified vestigial files: en_enhanced.txt (V1, not loaded), contractions_en.json (duplicate)
- ✅ **Docs fix**: README + wiki langpack commands were broken (missing --input/--dict)
  - Verified all 3 build commands actually run on Termux/ARM64
- ✅ **Misspelling detection pipeline**: `scripts/detect_misspellings.py`
  - Multi-stage: whitelist(NLTK 239k + pyspell 160k + hunspell + British + contractions + possessives)
    → edit-distance-1 matching → zipf frequency gap ≥1.5 → foreign language filter (15 langs)
  - V3 scan results: ~347 wrong plurals, ~592 review candidates in `scripts/misspelling_review.txt`
  - Consulted Gemini 2.5 Pro via PAL for approach guidance (phonetic + frequency + multi-source whitelist)
  - Updated spec and skill with pipeline documentation

## Completed (2026-02-11)
- ✅ **#48 autofill fix**: 3 changes for inline autofill on password fields
  - Removed password mode block in SuggestionBar.setInlineAutofillView() (was silently blocking all autofill)
  - Added android:supportsInlineSuggestions="true" to method.xml
  - Added error logging for null inflate results in InlineAutofillUtils.kt
- ✅ **#50 docs fix**: Fixed README.md and wiki language-packs.md (missing --name argument)
- ✅ **Comprehensive test expansion**: 132 new tests (4 files)
  - TerminalUtilsTest.kt: 28 MockK tests for #70 terminal app detection
  - KeyRepeatLogicTest.kt: 22 MockK tests for #81 backspace-only logic truth table
  - AutoSpaceLogicTest.kt: 25 pure JVM tests for #82 auto-space decision logic
  - IssueRegressionTest.kt: 57 pure JVM tests covering all open issue config defaults
  - Fix #51: KEYBOARD_OPACITY 81→100 (fully opaque default)
  - Fix #96: WordListFragment.refresh()/toggleWord()/deleteWord() preserve search state
  - Fix #50: Swedish character frequency + common word patterns in LanguageDetector
  - LanguageDetectorTest: 4 new Swedish detection instrumented tests
  - ConfigDefaultsTest updated for new opacity default
  - All 781 pure JVM + 176 MockK tests pass
  - **Total tests**: ~1,561 (781 pure + 176 mock + ~604 instrumented)
- ✅ **Persistent memory file**: memory/issue-action-plan.md with full phase plan
- ✅ **Tier 2 instrumented tests**: 58 new tests on emulator.wtf (542 → 600 total)
  - SwipeMLDataStoreTest (36): SQLite CRUD, async store/load, search, pagination, statistics,
    batch operations, SwipeMLData model (JSON round-trip, validation, dedup, normalization)
  - ClipboardDatabaseTest (39): add/retrieve, expiry, pin/todo management, size limits,
    export/import round-trip, ClipboardEntry model, ordering, storage stats
  - LanguageDetectorTest enhanced (18 → 30): detectLanguageWithConfidence,
    detectLanguageFromWordsWithConfidence, unsupported language checks, DetectionResult data class
- ✅ **Production bug fix**: PersonalizationManager.applyFrequencyDecay
  - Fixed ConcurrentHashMap.Entry.setValue UnsupportedOperationException on API 34
  - Replaced removeIf+setValue with explicit iterate+put/remove pattern
- ✅ **OOM test failures fixed**: WordPredictorTest + SwipePredictionTest (12 failures → 0)
  - WordPredictorTest: reflection-based 57-word test dictionary injection
  - SwipePredictionTest: OOM guard on NeuralSwipeTypingEngine construction
- **Total test coverage**: ~898 local (770 pure + 128 mock) + 600 instrumented = ~1,498 tests

## Completed (2026-02-10)
- ✅ **Major feature instrumented tests**: 94 new tests on emulator.wtf (427 → 521 total)
  - SuggestionRankerTest (20): scoring formula, ranking, merge/dedup, language context, prefix boost
  - PersonalizationManagerTest (23): word frequency, bigrams, predictions, decay bug documentation
  - ContractionManagerTest (23): binary/JSON loading, lookup, possessives, language contractions
  - EditorInfoHelperTest (22): action extraction, label/resource mapping, swap enter flag
  - UserAdaptationManagerTest (22): singleton, selection tracking, multipliers, persistence
  - BackupRestoreManagerTest (12): config/dict export-import round-trip, metadata, screen mismatch
- ✅ **Instrumented gap-fill tests**: 36 new tests on emulator.wtf (391 → 427 total)
  - PrivacyManagerInstrumentedTest (13): org.json audit trail, exportSettings JSON, full lifecycle
  - DirectBootInstrumentedTest (11): PreferenceManager paths, device-protected storage,
    copy_preferences all types, checkNeedMigration, DirectBootManager singleton/callback/cleanup
  - DebugLoggingManagerInstrumentedTest (12): BroadcastReceiver register/unregister, debug mode
    toggle via broadcast, sendDebugLog with real Intent, listener notification, full lifecycle
  - Fixed EmojiSearchTest: testGetEmojiNameForUnknownReturnsNull was wrong — isEmoticon heuristic
    classifies ASCII strings >2 chars as emoticons, returning "emoticon" not null
  - All 13 MockK-excluded paths now covered by instrumented tests on real Android
- ✅ **MockK-based test suite**: 128 tests for Android-dependent code (699 → 827 total)
  - PrivacyManagerTest (43): consent, data collection, anonymization, retention, audit trail
  - DirectBootManagerTest (15): singleton lifecycle, unlock detection, DE preferences
  - DirectBootAwarePreferencesTest (4): copy to protected storage, API level branching
  - DebugLoggingManagerTest (9): debug state, listener management, close safety
  - AutocapitalisationTest (12): state machine (started/typed/event_sent/selection/pause)
  - DictionaryManagerTest (14): user word CRUD, legacy migration, language switching, JSON format
  - VibratorCompatTest (11): master/per-event haptic toggles, feedback constants, vibrator fallback
  - SwipePrunerTest (20): already existed, moved from pure to mock runner
  - Added `runMockTests` Gradle task (JavaExec + android.jar on classpath)
  - Added `runAllTests` task combining pure (699) + MockK (128) = 827 total
  - Key techniques: Unsafe reflection for SDK_INT on Java 21, mockkStatic with function refs
    for @JvmStatic, direct field assignment for @JvmField var, Objenesis constructor bypass
  - Excluded paths (require Robolectric): BroadcastReceiver anonymous subclasses,
    Intent constructors, org.json stubs, PreferenceManager AAR dependency
- ✅ **Comprehensive test suite upgrade**: 5-agent team, 287 new tests (412 → 699 total)
  - GestureTest: state machine directions, edge cases
  - ModmapTest: modifier key mapping (Shift/Fn/Ctrl)
  - ComposeKeyPureTest: compose key sequence constants
  - KeyValueParserTest: 73 tests for key definition parsing (named keys, keyevents, macros, flags)
  - CoordinateNormalizerTest: coordinate normalization, key sequence extraction, QWERTY bounds
  - TrajectoryFeatureCalculatorTest: velocity/acceleration from trajectory points
  - NeuralPredictionPureTest: 32 tests salvaged from Robolectric (data classes, quality tiers)
  - IntegrationPureTest: 14 tests salvaged from Robolectric (pipeline integration)
  - onnx/PrefixBoostTrieTest: binary trie loading, prefix boost, failure links
  - onnx/BroadcastSupportTest: tensor shape broadcasting rules
  - SwipePrunerTest: written but excluded from pureTestClasses (requires android.util.Log + MockK)
  - Fixed 12 test failures: parser syntax mismatches, reflection exception wrapping, dedup logic
  - All 699 tests pass on ARM64 via `./gradlew runPureTests`

## Completed (2026-02-09)
- ✅ **Website, Wiki & CI review and fixes**: 3-agent review + 4-agent fix team
  - Wiki: Added 6 missing pages to wiki-config.json (FAQ, quick-settings, password-fields,
    smart-punctuation, user-dictionary, profiles)
  - Wiki: Created docs/wiki/layouts/profiles.md from orphaned HTML (was missing source)
  - Wiki: Regenerated all 42 wiki HTML pages + updated search-index.json (was 36, now 42)
  - Workflows: Deleted redundant setup-pages.yml (conflicted with deploy-web-demo.yml)
  - Workflows: Pinned aquasecurity/trivy-action@0.28.0 (was @master, security risk)
  - Workflows: Added permissions blocks to build.yml and build-apk.yml
  - Specs: Fixed generate-specs.js template (meta viewport, table rendering, code blocks)
  - Specs: Regenerated all 12 spec HTML pages with improved quality
  - Homepage: Synced content with README.md, improved demo placeholder
  - Deploy: Updated workflow to copy search-index.json and all wiki assets
- ✅ **Intent action type review fixes**: addressed 13 issues from 3-agent code review
  - CRITICAL: Fixed setData/setType mutual clearing → setDataAndType()
  - CRITICAL: Fixed executeCommand always returning true (discarded when result)
  - Added null-safe Gson deserialization (IntentDefinition.parseFromGson) for Unsafe bypass
  - Added INTENT_PREFIX constant to IntentDefinition (DRY with KeyValueParser)
  - Fixed URI validation: scheme check instead of useless try/catch on Uri.parse()
  - Extended package validation to SERVICE and BROADCAST targets
  - Fixed single-quote escaping in XmlAttributeMapper TEXT round-trip
  - Fixed CommandPaletteDialog label max (hardcoded 8 → MAX_DISPLAY_LENGTH=4)
  - IntentEditorDialog: removed unused imports, .values()→.entries, variable shadowing fix,
    added contentDescription for accessibility, deduplicate extras before add
  - Compilation verified on ARM64 Termux (1186 classes, 0 errors)
- ✅ **Intent feature unit tests**: comprehensive pure JVM test coverage
  - Created ShortSwipeIntentTest.kt with 55 tests covering all non-Android functionality
  - IntentDefinition.parseFromGson: null-safety, default values, malformed JSON handling
  - IntentDefinition.PRESETS: validation of all 11 preset intents
  - ActionType: fromString case-insensitivity, enum values, display info
  - ShortSwipeMapping: constants, factory methods, getIntentDefinition(), storage keys
  - XmlAttributeMapper.toXmlValue: TEXT quotes, COMMAND mapping, KEY_EVENT prefix, INTENT JSON escaping
  - ShortSwipeCustomizations: round-trip storage format conversion
  - AvailableCommand: fromString, groupedByCategory, display properties
  - All tests follow existing patterns (Truth assertions, @Test annotations, pure JVM)
  - Registered in build.gradle pureTestClasses list for ARM64 runner
- ✅ **Spec updated with INTENT action type**: `docs/specs/short-swipe-customization.md`
  - Added IntentDefinition data class, IntentTargetType enum, parseFromGson docs
  - Added intent validation rules (action/package, installed check, URI scheme)
  - Added execution flow (setDataAndType pitfall, dispatch by target type)
  - Added 11 intent presets table, XML round-trip format, factory/accessor methods
  - Updated architecture diagram, key files table, ActionType enum, storage format example
- ✅ **Cleanup**: restored squoosh submodule to committed pointer, added `.tmp-*.sh` to .gitignore

## Completed (2026-02-04)
- ✅ **Intent action type for short swipe customization**: complete feature implementation
  - Added ActionType.INTENT enum with full serialization support
  - IntentDefinition data class with 11 common presets (browser, share, dial, email, settings, camera, maps, search, termux command)
  - IntentEditorDialog with edit mode, preset selection via FlowRow chips
  - KeyValueParser intent: syntax for XML import/export round-trip
  - Intent validation: package existence check, URI validation, activity resolution
  - canExecuteIntent() for UI validation before saving
  - getIntentDefinition() helper on ShortSwipeMapping
  - XmlAttributeMapper uses quoted JSON: intent:'json'
  - All 357 tests pass

## Completed (2026-02-02)
- ✅ **BeamSearchEngine testability refactor**: extracted DecoderSessionInterface, OrtDecoderSession adapter
  - BeamSearchEngine now fully ONNX-free (all tensor ops behind interface)
  - Shared processLogitsForBeam() eliminates seq/batch duplication
  - Replaced android.util.Log with debugLogger callback
  - 12 beam search tests: scoring, trie masking, batched parity, temperature, dedup
- ✅ **calculateMatchQuality fix**: non-edit-distance mode now uses maxLen denominator
  - "cat" vs "caterpillar" was 1.0 (wrong), now 3/11 ≈ 0.27 (correct)
- ✅ **selectMiddleIndices exposed**: internal visibility + 5 weighted distribution tests
- ✅ **Pipeline integration tests**: 7 tests chaining SwipeResampler → BeamSearchEngine → VocabularyTrie → VocabularyUtils → AccentNormalizer
- ✅ **Gradle runPureTests task**: JavaExec-based JVM test runner, no proot needed
  - Usage: `./gradlew runPureTests [-PtestClass=ClassName]`
- ✅ **ONNX Runtime aarch64 native libs**: tested, blocked by glibc dependency (libdl.so.2 not available on Termux/bionic). Real inference benchmarks require Android instrumented tests.
- ✅ Test suite: 357 tests across 12 classes, all passing

## Completed (2026-01-29)
- ✅ Settings UI: moved Batch Processing, Greedy Search, ONNX Threads from main settings to NeuralSettingsActivity
- ✅ Settings UI: replaced Advanced Neural Settings expander with "Full Neural Settings" button
- ✅ Settings UI: replaced Reset Defaults with Cancel button in NeuralSettingsActivity
- ✅ Wiki audit: completed full pass of ALL ~35 wiki pages against source code
- ✅ Wiki audit: fixed ALL 39 HTML bottom nav buttons (broken relative paths)
- ✅ Wiki audit: fixed installation page (minSdk 21 not 26, ~25MB not 65MB, correct permissions)
- ✅ Wiki audit: added Obtainium and F-Droid installation instructions
- ✅ Wiki audit: fixed first-time-setup default height (30%/40% not 100%)
- ✅ Wiki audit: fixed neural-settings (ONNX threads default 2 not "auto", max length 20 not "varies")
- ✅ Wiki audit: fixed common-issues (removed nonexistent "Export Debug Info", removed "Android 16")
- ✅ Wiki audit: fixed basic-typing (suggestion bar best-match-on-left, removed nonexistent long-press)
- ✅ Wiki audit: fixed smart-punctuation (double-space location → Gesture Tuning)
- ✅ Wiki audit: updated neural-settings page for removed Advanced section → Full Neural Settings button
- ✅ Wiki audit: verified all remaining pages against source code (typing, gestures, customization, settings, clipboard, troubleshooting, layouts, FAQ)
- ✅ Spec files: created neural-settings-spec.md with source references
- ✅ Spec files: updated installation-spec, setup-spec, haptics-spec, appearance-spec with source location tables
- ✅ Deep line-by-line wiki audit (batches 7-10, 35+ pages re-verified):
  - swipe-typing.md: fixed suggestion bar layout (Center/Left/Right → left-to-right by confidence)
  - swipe-typing.md: fixed "Encoder-only" → "Encoder-decoder transformer"
  - autocorrect.md: removed fabricated "tap prediction twice to never autocorrect"
  - special-characters.md: major rewrite — removed fabricated long-press popup section entirely
  - emoji.md: fixed tooltip duration 2.5s → 2s (code: 2000ms)
  - short-swipes.md: fixed long press comparison ("Popup menu" → "Key repeat")
  - extra-keys.md: removed fabricated "Drag to reorder", "Key Order/Size" settings
  - per-key-actions.md: removed fabricated "Reset Customizations Only", "Export Profile"
  - neural-settings.md: fixed "Max Sequence Length" → "Max Word Length", encoder-decoder
  - clipboard-history.md: fixed Per-Key Customization path (added "Activities >")
  - shortcuts.md: removed fabricated "Long-press settings key", "Long-press paste", "Double-tap paste"
  - text-selection.md: fixed TrackPoint activation ("Long swipe from spacebar" → "Long-press nav key")
  - performance.md: removed fabricated "key popup" reference
  - backup-restore.md: fixed all paths to include "Activities >" prefix
  - reset-defaults.md: fixed "Export/Import Settings" → "Export/Import Config"
  - multi-language.md: removed "Long-press or" from subkey access

## Completed (2026-01-22)
- ✅ Emoji long-press tooltip (PopupWindow, positioned above pressed emoji)
- ✅ Emoji name lookup with Unicode fallback for unmapped emojis
- ✅ Emoticon search keywords (shrug, lenny, tableflip, kaomoji, etc)
- ✅ Emoticon grid overlap fix (padding, minHeight, grid spacing)
- ✅ Flag emoji name mappings (260+ countries, shows "japan" not "regional indicator")
- ✅ Emoticon name mappings (100+ smileys/kaomoji, shows "shrug" not "emoticon")
- ✅ Cleanup: removed debug logs from KeyboardReceiver, unused tooltip XML files
- ✅ Updated wiki (emoji.md) and spec (suggestion-bar-content-pane.md)
- ✅ Created skills: emoji-panel.md, content-pane-layout.md
- ✅ Created release-process.md skill (F-Droid API, fastlane changelogs, version codes)
- ✅ Released v1.2.6 - Emoji Panel Polish (tooltip, name mappings, gap fixes)
- ✅ Fixed clipboard history limit slider (0-500, 0 = unlimited) (#85)
- ✅ GitHub issues triage (memory/issue-triage-2026-01-22.md)
- ✅ Clipboard tabs: History (📋), Pinned (📌), Todos (✓) with icon-only UI
- ✅ Close buttons for emoji/clipboard panes (#80)
- ✅ Database migration v2: added is_todo column
- ✅ Backwards-compatible todo export/import (export_version 2)
- ✅ Fixed emoji close button triggering wrong event
- ✅ Clipboard pagination (100 items per page, search all items)
- ✅ Fixed clipboard import (fresh expiry, correct count indices)
- ✅ Option to disable auto-space after suggestion (#82)
- ✅ Separate backspace key repeat option (#81)
- ✅ Respect Greek/Math disabled in numeric layer (#77)
- ✅ Password manager clipboard exclusions: KeePassDX Libre, Chrome, Edge, Firefox (#86)
- ✅ Android 13+ IS_SENSITIVE flag support (user setting, defaults on) (#86)
- ✅ Created ew-cli testing skill (.claude/skills/ew-cli-testing/SKILL.md)
- ✅ Settings toggles now update Config immediately (fixes #81, #82 taking effect)
- ✅ Added SettingsToggleTest for #81, #82, #86 verification
- ✅ Fixed auto-space after tap suggestion (#82) - bug was in SuggestionHandler.kt
- ✅ Fixed autocapitalization toggle not updating Config immediately
- ✅ Added missing "Capitalize I Words" toggle UI (#72)
- ✅ Fixed swipe capitalization after period (_mods not updated in set_shift_state)
- ✅ Debug settings defaults: show_raw_output and show_raw_beam_predictions now OFF
- ✅ Fixed raw predictions appearing at front of suggestions (now stay at end)
- ✅ Added SettingsToggleTest tests for debug defaults, autocapitalization, I-words
- ✅ All ew-cli instrumented tests passing
- ✅ Fixed swipe predictions not applying user word case preservation (proper nouns)
- ✅ Created wiki-documentation.md skill for consistent docs
- ✅ Created user-dictionary wiki + spec pair (proper noun case preservation)
- ✅ Fixed Android user dictionary case preservation (both sync/async loading paths)
- ✅ Test keyboard fields use KeyboardCapitalization.Sentences (splash + settings)
- ✅ Splash screen animation pauses when keyboard opens (eliminates input lag)
- ✅ Smart punctuation respects manual spacebar (only attaches if space was auto-inserted)
- ✅ Created smart punctuation wiki + spec pair (user guide + technical spec)
- ✅ Fixed swipe capitalization at swipe START (captures shift state when swipe begins)
- ✅ Smart punct adds space after sentence-ending punct (. ! ?) for autocap trigger
- ✅ Fixed Capitalize I Words for swipe (use globalConfig in InputCoordinator/SuggestionHandler)
- ✅ Renamed "Prediction Tap" to "Suggestion Tap" in haptic settings
- ✅ Fixed master vibration toggle not updating Config.haptic_enabled immediately
- ✅ Added SWIPE_COMPLETE haptic trigger when swipe word is auto-inserted
- ✅ Moved vibration/haptic settings to Accessibility section
- ✅ Fixed vibration not triggering (vibrate_custom must be true for duration to work)
- ✅ v1.2.8 released (includes all v1.2.6 changes for F-Droid)
- ✅ Verified Direct Boot safety: swipe_on_password_fields, dictionary loading all use DirectBootAwarePreferences

## Completed (2026-01-27)
- ✅ Wiki hallucination fixes (batch 4 - 6 pages from subagent audit):
  - privacy.md: removed fabricated Personal Dictionary/Usage Patterns sections
  - privacy.md: fixed clipboard settings (50 items, not 24h duration)
  - language-packs.md: removed fabricated download UI and server browsing
  - language-packs.md: corrected to file import via Backup & Restore
  - autocorrect.md: fixed settings path to Word Prediction section
  - autocorrect.md: removed fabricated "Suggest Contact Names" setting
  - user-dictionary.md: removed fabricated "Long-Press on Suggestion" method
  - common-issues.md: fixed all settings paths to actual section names
  - common-issues.md: removed fabricated "Prediction Bar Height" setting
  - performance.md: removed fabricated "Background Processing" setting
  - performance.md: removed fabricated "Prediction Count" setting
- ✅ Final verification audit (batch 5 - 3 pages):
  - adding-layouts.md: removed fabricated "Language Packs" activity
  - per-key-actions.md: fixed path "Customization" → "Activities"
  - extra-keys.md: fixed path to "Activities > Extra Keys"
- ✅ Comprehensive line-by-line audit (batch 6 - 10 fixes from deep verification):
  - short-swipes.md: fixed path "Settings > Customization" → "Settings > Activities > Per-Key Customization"
  - short-swipes.md: fixed location "Input Behavior" → "Gesture Tuning" for Enable Short Swipes
  - clipboard-history.md: fixed default capacity "25 items" → "50 items"
  - timestamp-keys.md: fixed path "Settings → Layout → Extra Keys" → "Settings → Activities → Extra Keys"
  - timestamp-keys.md: fixed path "Settings → Per-Key Customization" → "Settings → Activities → Per-Key Customization"
  - language-packs.md: fixed 3 paths missing "Activities" level for Backup & Restore
  - adding-layouts.md: removed fabricated "Language Packs activity" reference
  - backup-restore.md: fixed fabricated "View Collected Data" path → "Privacy & Data section"
  - themes.md: fixed path "Settings > Backup & Restore" → "Settings > Activities > Backup & Restore"
- ✅ All 69 wiki pages audited, all settings paths verified against SettingsActivity.kt

## Completed (2026-01-26)
- ✅ Added "Calibrate Per-Key Gestures" as third setup box on launcher screen
- ✅ Updated calibration activity text: "trigger up to 8 subkey actions per key based on direction"
- ✅ Created FAQ document (docs/wiki/FAQ.md) covering common questions
- ✅ Added Help & FAQ section to Settings (bottom, collapsible with expandable FAQ items)
- ✅ Added "Open Full Wiki" button linking to https://tribixbite.github.io/CleverKeys/wiki
- ✅ Made FAQ searchable via Settings search
- ✅ Fixed 240px overflow in calibration slider (50dp → 60dp)
- ✅ Added shared PerKeyCustomizationButton composable (DRY between Settings/Calibration)
- ✅ Corrected FAQ content with verified code behavior:
  - Q subkey: NORTHEAST not north
  - Spacebar cursor: proportional to distance
  - TrackPoint: long-press nav keys, not spacebar
  - Emoji: switch_emoji event, layout-dependent
  - Removed non-existent long-press popup references
- ✅ Wiki audit: identified extensive hallucinations in multiple pages (accessibility, themes, backup-restore, layouts)
- ✅ Further FAQ corrections:
  - TrackPoint: only nav key (between spacebar and enter), not generic "nav keys"
  - Language switch: primary/secondary toggle, not switch_forward/switch_backward
  - Emoji: SW on Fn key, not Ctrl
  - Added clipboard FAQ (Fn swipe, History/Pinned/Todos tabs)
- ✅ Calibration step persistence: shows checked forever after first click
- ✅ Wiki hallucination fixes (batch 1 - 5 pages):
  - FAQ.md synced with SettingsActivity (DRY)
  - installation.md: Android 5.0 not 8.0
  - accessibility.md: rewrote with actual features (haptics/sound only)
  - backup-restore.md: removed fabricated auto-backup, QR, cloud features
  - themes.md: corrected to 35+ themes
- ✅ Wiki hallucination fixes (batch 2 - 7 pages):
  - appearance.md: removed fabricated presets, animation, pop-up settings
  - input-behavior.md: removed fabricated auto-cap modes, delete behavior
  - cursor-navigation.md: removed fabricated Home/End on 'A' key
  - first-time-setup.md: fixed Haptics→Accessibility, beam max 10→20
  - swipe-typing.md: removed Neural Profile, Prediction Count
  - custom-layouts.md: removed fabricated visual editor (it's text-based XML)
  - adding-layouts.md: removed fabricated "Programmer" layout
- ✅ Wiki hallucination fixes (batch 3 - 6 pages):
  - haptics.md: section name Haptics→Accessibility
  - neural-settings.md: removed Show Suggestions, Neural Profiles
  - trackpoint-mode.md: fixed trigger to nav key (not arrow keys)
  - emoji.md: removed fabricated long-press Enter/comma access
  - clipboard-history.md: fixed NW→SW, removed long-press features
  - short-swipes.md: fixed numbers direction N→NE

## Pre-Release Audit (v1.3.0-rc — feature/gif-panel-clean)

### Feature Changelog Since v1.2.9

**New Features:**
1. **GIF Panel (Offline)** — Full offline GIF system with no INTERNET permission
   - File-picker import of ZIP packs (SAF/ACTION_OPEN_DOCUMENT)
   - V4→V5 schema: FTS4 search, pack management, gif_pack_membership table
   - Category browsing (17 emotion categories + Recently Used + All)
   - GIF search via keyboard, compound word fallback (eyeroll → eye* roll*)
   - Tap inserts Giphy URL, long-press shows copy/share PopupWindow
   - Pagination (100 items/page) matching clipboard pattern
   - Settings UI: enable toggle, grid columns, import/remove/list packs
   - Share intent filter for ZIP files
   - 7 new source files: Gif, GifCategory, GifDatabase, GifAssetManager, GifPackManager, GifGridView, GifGroupButtonsBar
2. **Intent Action Type for Short Swipes** — Launch Android intents from swipe gestures
   - IntentDefinition data class with 12 presets (browser, share, termux, maps, etc.)
   - IntentEditorDialog with preset chips + full custom editing
   - Termux: background + visible tab presets with SESSION_ACTION
   - Toast feedback on all dispatch failures
   - KeyValueParser `intent:'json'` syntax for XML round-trip
3. **Discord GIF Pack Pipeline** — Build packs from real Discord usage data
   - build_discord_pack.py: metadata→convert→thumbnail→pack.db→ZIP
   - backfill_metadata.py: Tenor URL resolution + media_url slug parsing
   - Category-based pack builder (build_all_packs.py) with 7 groups
   - Byte-based splitting (~100 MB per pack for GitHub downloads)

**Bug Fixes:**
- Fix: Gif.matchesQuery() case-insensitive (was only lowering query, not searchText)
- Fix: PopupWindow isFocusable=false (prevents content pane disappearing on long-press)
- Fix: GIF search routing through KeyEventReceiverBridge
- Fix: FTS5→FTS4 migration (FTS5 not available on all Android builds)
- Fix: Termux intent SESSION_ACTION + background/visible presets
- Fix: Intent dispatch toast feedback on all failure paths

**Test Coverage:**
- 857 pure JVM tests (was ~781 at v1.2.9)
- 75 new GIF tests (GifTest: 43, GifCategoryTest: 32)
- ShortSwipeIntentTest updated for Termux preset changes
- All tests pass on ARM64 via `./gradlew runPureTests`
- All instrumented tests pass on emulator.wtf Pixel7 API 34
  - Run: `8ab94295-e067-4b42-919b-ccb51e1d6ec4`
  - https://emulator.wtf/o/64da92b3-67fb-427a-b56d-11e62fff8751/r/8ab94295-e067-4b42-919b-ccb51e1d6ec4

**Infrastructure:**
- BeamSearchEngine testability refactor (ONNX-free, DecoderSessionInterface)
- Pipeline integration tests with fake decoder
- calculateMatchQuality length mismatch fix

### Regression Risk Matrix (Manual Testing)

| Area | Risk | What to Test | Why |
|------|------|-------------|-----|
| **GIF panel open/close** | HIGH | Enable GIFs → tap GIF key → panel opens → tap again → closes | New panel may interfere with emoji/clipboard panel state |
| **GIF import** | HIGH | Settings → Import Pack → select ZIP → verify count | Core new feature, ATTACH DATABASE could fail on edge cases |
| **GIF search** | HIGH | Open GIF panel → type search → results update | New search routing through KeyEventReceiverBridge |
| **GIF long-press** | MED | Long-press GIF → popup menu → Copy/Share | PopupWindow focus steal fixed but needs device testing |
| **GIF pagination** | MED | Scroll to bottom → "Next" button → page 2 loads | Offset-based queries, boundary conditions |
| **GIF pack remove** | MED | Settings → remove pack → verify GIFs gone | DELETE + VACUUM + file cleanup chain |
| **Keyboard typing** | HIGH | Normal typing, swipe typing, autocorrect | Any regression in core typing is critical |
| **Short swipe intents** | MED | Configure Termux intent → swipe → command runs | New executor paths with toast feedback |
| **Emoji/clipboard panels** | MED | Open emoji → close → open clipboard → close | GIF panel shares ViewFlipper with these |
| **Content pane switching** | HIGH | GIF → emoji → clipboard → close → type → reopen | Panel state machine with 3 panels + keyboard |
| **Settings search** | LOW | Search "GIF" → settings appear | New searchable entries added |
| **Profile export/import** | LOW | Export profile → import on fresh install | Intent mappings in export format |
| **FTS4 search quality** | MED | Search "laughing" → relevant results | FTS4 compound word tokenization |
| **Pack ZIP validation** | LOW | Import corrupt/invalid ZIP → graceful error | Error handling in GifPackManager |
| **Memory under load** | MED | Import large pack (5000+ GIFs) → browse → type | Coil image loading + RecyclerView recycling |

### Test Commands
```bash
# Build and install release APK
cd ../cleverkeys-gif-module && ./build-on-termux.sh

# Run all pure JVM tests (857 tests)
./gradlew runPureTests

# Run single test class
./gradlew runPureTests -PtestClass=GifTest
```

---

## In Progress
- 🔄 Subkey System Unification (Option D) - awaiting user answers to clarifying questions
  - See: `memory/subkey-unification-research.md`
- 🔄 **GIF Panel (Offline)** — merged to main, pending device testing
  - Spec: `docs/specs/gif-panel-spec.md`
  - Release: https://github.com/tribixbite/CleverKeys/releases/tag/CleverKeys-GIF (prerelease)
  - Architecture: No INTERNET permission. ZIP pack import via file picker (SAF).
  - Schema: V5 with FTS4, gif_pack_membership table
  - All 9 implementation steps complete + bug fixes applied
  - Discord community pack: 6 ZIPs (575 MB, 5,232 GIFs) on GitHub pre-release
  - Remaining:
    - [ ] Test import of discord-community packs on device
    - [ ] Build release APK and install on device
    - [ ] Manual regression testing (see Regression Risk Matrix above)
    - [ ] Verify: search "eyeroll", long-press popup, pagination controls
    - [ ] Rebuild Giphy packs with updated pipeline (compound word indexing)
    - [ ] Publish packs to GitHub Releases
    - [ ] Legal review of GIF content redistribution

## Completed (2026-01-25)
- ✅ Subkey system investigation: XML subkeys, ShortSwipeCustomizationActivity, ExtraKeys
- ✅ Created research doc with Options A-D analysis
- ✅ Documented 5 clarifying questions for Option D implementation

## Completed (2026-01-24)
- ✅ French contraction frequency ordering (qu'est can now appear before quest if higher frequency)
- ✅ Full AndroidX migration (ExtraKeysPreference, ListGroupPreference)
- ✅ Added ONNX JVM runtime for unit tests (onnxruntime:1.20.0)

## Completed (2026-01-23)
- ✅ Fixed French contractions showing both forms (quest + qu'est)
- ✅ Fixed CI test failures (ComposeKeyTest, OnnxPredictionTest)
- ✅ Partial AndroidX migration (PreferenceManager classes)
- ✅ Fixed 3 broken wiki links

## Completed (2026-01-20)
- ✅ Swedish language pack (sv_enhanced.bin, sv.bin, sv_unigrams.txt)
- ✅ Emoticons category in emoji picker (#76) - 119 text emoticons
- ✅ Tests for resolved issues (#41 emoji search, #71 clipboard, #72 I-words)
- ✅ Tests for swipe sensitivity presets (Low/Medium/High/Custom)
- ✅ Emoticons display fix (length-based text scaling for kaomoji)
- ✅ Emoji/clipboard toggle behavior (tap to open/close)
- ✅ Gap fix: ViewFlipper swaps suggestion bar/content pane with dynamic height
- ✅ App-switch reset: Content pane state resets when keyboard hides

## Code TODOs

### SettingsActivity.kt:3434
**Error Reports toggle has no backend**
- Toggle is hidden in UI
- Need async file logging implementation
- Low priority

---

## Investigations

### English Words in French-Only Mode
- **Issue**: English words appear when Primary=French, Secondary=None
- **Diagnostic**: Logging added in commit 83ea45f7
- **Debug**: `adb logcat | grep "getVocabularyTrie\|loadPrimaryDictionary"`
- **Files**: `OptimizedVocabulary.kt`, `SwipePredictorOrchestrator.kt`

### Long Word Prediction
- **Fix applied**: Length normalization in beam search (22fc3279)
- **Verify**: Swipe "dangerously" in SwipeDebugActivity
- **Check**: Confidence values are length-normalized

---

## Features

### Settings UI Polish
- [ ] Standardize units across distance settings (px vs dp vs %)
- [x] Move Vibration settings to Accessibility section (v1.2.8)
- [ ] Move Smart Punctuation to Auto-Correction section

### Web Demo P2
- [ ] Lazy loading for 12.5MB models
- [ ] PWA/Service Worker for offline support

### Clipboard Performance (from post-v1.3.0 review)
- [ ] RecyclerView Migration: `ClipboardHistoryView` extends `NonScrollListView` — migrate to RecyclerView for scroll perf with many entries (ViewHolder, LayoutManager, drag/swipe/long-press callbacks)
- [ ] Explicit State Machine: Replace supplementary booleans in `KeyboardReceiver` + `ClipboardManager` (`isContentPaneShowing`, `gifSearchActive`, `searchMode`, `tagMode`, `isEditing()`) with single `ModalState` enum to prevent impossible state combinations

### Legacy Code Cleanup
- [x] Migrate deprecated `android.preference.*` to `androidx.preference.*` (v1.2.10)

### Documentation
- [ ] Consolidate duplicate specs (top-level → wiki/specs)
- [ ] See `docs/DOCS_AUDIT.md` for full analysis

---

## Reference

### Build
```bash
./build-on-termux.sh          # Full build + install
./gradlew compileDebugKotlin  # Compilation check
```

### Test
```bash
# Instrumented (emulator.wtf) — 1128 tests, 0 failures
ew-cli --app build/outputs/apk/debug/CleverKeys-v1.3.0-x86_64.apk \
       --test build/outputs/apk/androidTest/debug/CleverKeys-debug-androidTest.apk \
       --device model=Pixel7,version=34 --use-orchestrator --timeout 15m \
       --outputs-dir ~/ew-output

# Local JVM (Gradle — preferred)
./gradlew runPureTests                           # 1046 pure JVM tests
./gradlew runMockTests                           # 176 MockK tests (needs android.jar)
./gradlew runAllTests                            # all ~1222 tests
./gradlew runPureTests -PtestClass=ClassName     # single class (pure)
./gradlew runMockTests -PtestClass=ClassName     # single class (mock)
```

### Key Files
| Purpose | File |
|---------|------|
| Settings | `Config.kt` |
| Settings UI | `SettingsActivity.kt` |
| Swipe prediction | `SwipePredictorOrchestrator.kt` |
| Word prediction | `WordPredictor.kt` |
| Gesture handling | `Pointers.kt` |

---

*Archive: `memory/archive/todo/`*
*Docs: `docs/TABLE_OF_CONTENTS.md`*
