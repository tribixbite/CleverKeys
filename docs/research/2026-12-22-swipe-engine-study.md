# Engine study: what CleverKeys should take from other open keyboards (2026-12-22)

> **Follow-up, same day (row 1 measured).** Over the same 5,000 traces only **15 of 400 misses are
> search errors**, so row 1 is worth far less than its rank suggests. Width 300 gives top-1 91.78 % →
> 91.90 % on the confirm half (3 fixed, 0 broken; with sentence context 93.13 % → 93.29 %) for 2.7
> times the search time, and no prune key beat the shipped one. Numbers:
> [`2026-12-22-swipe-context-and-tolerance.md`](../eval/2026-12-22-swipe-context-and-tolerance.md)
> § Beam width. Rows 3 and 4 (joint re-tune, stronger context) are now the larger prize. The rest of
> the study is as its author (a Fable agent) wrote it; only row 1's constants and FUTO's width were re-checked.

Read-only study. Nothing was built, nothing ran on a phone, no repo was changed (one exception: two
model files were fetched with `git lfs pull` into `engine-research/futo-swipe`, as the brief allowed).
Our side was read at worktree `cleverkeys-wt/swipe-context` @ `1e44f65cc` (= origin/develop); "ours"
paths are under `src/main/kotlin/tribixbite/cleverkeys/` unless they start with `docs/`.

Tags: **[code]** read in source. **[claim]** a README, paper, metadata file or commit message says
so. **[measured]** computed today from our own files, command output pasted in section 2.
**[inference]** my reasoning. **[agent]** read by one of two sub-agents I briefed (HeliBoard / AOSP /
Urik / Floris / ASK, and WM Keyboard / small repos); I spot-checked the citations marked †.

## 1. Ranked table

| # | Idea | Source | Licence | What we do now | Expected benefit, evidence | Cost | Test with our replay tooling |
|---|---|---|---|---|---|---|---|
| 1 | **Fix beam search losses**: tune the prune key for recall first, then scoring (two stages), and/or decode the commit at width 300 | FUTO paper arXiv 2606.25247 §4.1 "Tuning" [claim]; app `SwipeDecoderDictionary.kt:323-328, 455-459` @ `1749202f9` (final beam 300, preview 32) [code] | paper + Source First: ideas only (the knobs are already ours) | Width 100 (`Config.kt:525`); prune key `score/depth^0.25 + 0.9882·depth`, final `ctc/len^0.9 + 0.25·len + 4·ln f` (`swipe/ctc/CtcScoringParams.kt:103-107`, `CtcBeamDecoder.kt:167, 182`). Our spec says this preset "has never been swept for this model family" | [measured] 103 of 400 misses have no target in the top 20. For the 14 of those where today's slates hold the target's exact score, **12 would rank inside the top 20 and 3 would be first** (`premium`, `adjustments`, `contributions`): the beam dropped a word its own scoring prefers. 4,670 of 23,629 geometric-only words score above the beam's 20th word. FUTO [claim]: top-10 98.60 → 99.02 → 99.19 at width 100 → 200 → 400 (paper Table 14) | No size. Latency scales with width (see #2). A preset change moves the golden fixture (fixture-and-preset rule) | In `SwipeSentenceContextEval` add the target to the `forced` list for every trace; count misses whose forced score beats the 20th and the 1st beam word. Then sweep width 100/200/300 and (γ_prune, β_prune) for recall@8/@20 on the tune half, read once on confirm |
| 2 | **Faster beam and a flat trie**: open-addressing dedup map cleared by generation counter, `nth_element` instead of a full sort, reused buffers; trie as flat arrays | FUTO `swipe-library/src/beam_search.cpp:40-112, 152-170, 379-386` @ `e8ade0e` [code]; glissando `crates/glissando-lang/src/dict.rs:1-27` (16 B per node) [agent] | GPLv3: copy / port OK | `LinkedHashMap<Long, Hyp>` allocated per frame, one `Hyp` object per hypothesis, stable full sort per frame (`CtcBeamDecoder.kt:125, 167`); object trie 230,445 nodes ≈ 11.5 MiB on ART (`CtcLexiconTrie.kt:40-43`) † | Ours: en gate median 20.6 ms; Pixel 8 Pro production path 53–65 ms (`docs/specs/ctc-architecture-and-multiscript-guide.md:974-978`). FUTO [claim]: whole pipeline 2.13 ms p50, Pixel 4 big cores, width 100 (paper Table 9, C++). [inference] this is what makes #1's width 300 affordable; flat trie ≈ 230,445 × 16 B = 3.7 MB off-heap | 3–5 days; `CtcParityTest` must stay bit-identical | `CtcParityTest`, `CtcLatencyGateTest`, `CtcOnnxLatencyBenchmarkTest`, `CtcTrieMemoryTest` [agent] |
| 3 | **Re-tune γ, β, λ together with the context weight**, and keep a second preset for "no context" | FUTO `futo-swipe/scoring.json` @ `0a9a44b` [code]: encoder only γ 0.4056 / λ 0.0176 / β 0.9866; with `chosen_planarian` γ 0.0422 / λ 0.0244 / β 3.049 / α 0.6638. Preset chosen per swipe by whether context exists (`engine.cpp:665-674`) [code] | values: ideas only; the method is ours to use | W = 0.2 picked with γ, β, λ frozen (`swipe/SwipeSentenceContext.kt:28`) | [inference] FUTO's own tune moves length handling a lot once context carries the lexical prior; three bench misses are length/frequency ties (`report → reporter`, `off → of`, `noon → non`, `docs/eval/2026-12-21-keyboard-bench.md:149-152`). [measured] adding ln P(w\|prev) instead of the ratio on the frozen preset is worse (92.64 vs 93.14 confirm), so the ratio form is right until λ is re-tuned with it | No size or latency. Fixture regeneration | Slates must carry `ctc`, `len`, `logFreq` per candidate (today only the final score). Sweep in `scripts/swipe_context_sweep.py`, tune half then one confirm read |
| 4 | **A stronger context model** (more than one previous word; candidates scored in the hundreds, not 8) | FUTO `context_lm.cpp:89-112, 178-212, 420-449`, `engine.cpp:734-792` [code]; `SwipeDecoderDictionary.kt:441-448` (last line of text, last 10 words) [code] | inference code GPLv3: OK. **Weights: FUTO Model Weights License** — visible "powered by FUTO Swipe" notice, and a model trained on their outputs is a Derivative Model. Use for evaluation only | Bigram ratio from 16.8 M tokens, 279,369 pairs, 1.0 MB (`assets/lm_swipe/en.json`), top 8, one previous word (`SuggestionHandler.kt:384-400`) | [measured] a perfect re-rank of our top 8 gives 97.32 % against 91.77 % top-1 (in-lexicon); the bigram's fixes saturate (33 → 46 as W goes 0.2 → 0.6 while breaks go 15 → 61). Bench: a context-using keyboard typed each of our 12 missed words on some phone, FUTO 6 of 12 (`2026-12-21-keyboard-bench.md:182-186`). **FUTO publishes no accuracy for its LM** (paper §4.1: "not evaluated in this paper"); WM's own neural context model gave +0.20 pt with a CI spanning zero on a large list [claim, agent] | FUTO's is 6,247,616 B fp32, 1.5 M parameters [claim], one forward per swipe. Our own: training corpus + ONNX export, weeks | First bound the prize: run FUTO's `targets/eval_accuracy.cpp --lm-model` on a desktop (needs ExecuTorch) over our slates' sentences, encoder-only vs +LM. Only then decide on training |
| 5 | **Previous-word term in tap autocorrect** | AOSP `native/jni/src/suggest/policyimpl/typing/typing_weighting.h:159-181`, `scoring_params.cpp:57` @ `127336e` [agent] | Apache-2.0: copy OK | `editCost + λ·rankSteps − aliasBonus`, unigram only (`autocorrect/ChannelRanking.kt:197-200`) † | Unmeasured for taps. The same ratio on swipes: 92.05 → 93.07. `StaticContextLm` already ships for six languages | Small: one term, memo key gains the previous word | `ChannelRankingEval` on typo pairs placed in their sentences; weight on dev, one test read; count breaks |
| 6 | **Re-read the last word when the next one lands** (offer a chip, never rewrite a swipe) | WM `SuggestionEngine.kt:587-590, 855-871, 4689-4703` @ `7461887b7` [agent] | MIT: copy OK | Left context only; no right-context code found [agent] | [claim, WM commit `e53a41073`] taps, 1,000 simulated sentences: fixed 62–126, broke 0–4. Not measured on swipes. [inference] `us → is`, `of → if`, `near → bear` are real-word errors the next word often settles | 2–3 days | `SwipeSentenceContextEval` with the following word added to each sampled context |
| 7 | **Missing-space / space-miss splitting** (`helloworld`, `hellobworld`) | AOSP `typing_traversal.h:76-120`, `scoring_params.cpp:52-53, 62`; ASK `dictionaries/SuggestImpl.java:475-531` @ `e74802231` [agent] | Apache-2.0: copy OK | None found [agent] | Unmeasured; AOSP, HeliBoard and ASK all handle it; our bench has no such item | Medium | Synthetic set from held-out sentences (delete a space, or replace it with c v b n m); fixes vs breaks on unlisted long words |
| 8 | **Offer what the stroke literally spells** for a word no list has (last slot, never auto-inserted) | WM `core/gesture/GlideLiteral.kt:37-100` [agent]; wisp `core/wisp-core/src/glide.rs:746-775` @ `9d2eb92` † | MIT / GPLv3: copy OK | The greedy CTC string only looks up dictionary words at edit distance 1–2 (`swipe/ctc/CtcFuzzyRescue.kt:26-58`) †; the string itself is never offered | [measured] 141 of 5,000 held-out targets are outside our list (mostly brand names). [claim, WM bench README:273-286 †] at their shipped threshold the literal is right on .155 of removed words and shows beside .073 of correct readings | 1–2 days | Remove each target from the lexicon in replay: how often greedy = target, and how often the chip would show beside a correct top-1 |
| 9 | **int8 encoder weights** | FUTO `honorable_sturgeon/metadata.json` `int8` block @ `0a9a44b` [claim]: 2,649,856 → 1,020,932 B; top-1 84.40 vs 84.36 on 10,000 swipes; 2.11 % of top-1 words changed; per-channel scales folded in, GPTQ rounding, 3,186 calibration swipes | method: idea only; our own weights | 3,052,318 B, 1,509,354 parameters, all FLOAT16 [measured with `onnx`]. Our ML notes already list an int8-weight member at 1,554,355 B (`docs/specs/ctc-swipe-engine.md:1248`) | About −1.5 MB per APK [inference]. No speed gain expected: our encoder is the "0.83 ms class" (`ctc-swipe-engine.md:1253`), the beam dominates | ML-repo work + new fixture + device parity | `CtcParityTest`, `CtcEmissionModelParityTest`, held-out replay top-1 with % of changed words, as FUTO reports |
| 10 | **Rebuild the geometric engine's prune and score** (only if the second opinion is wired) | glissando `crates/glissando-swipe/src/lib.rs:125-144, 337-366, 392-456` @ `378a20d` [agent] | GPLv3: port OK (Rust) | 75.2 % top-1, prune recall 93.0 % on 3,912 FUTO traces (`docs/specs/geometric-swipe-engine.md:664-711`) [agent] | [claim] 87.7 / 95.1 % top-1/top-3 on 3,000 in-vocabulary FUTO test words (`docs/ARCHITECTURE.md:138` †); different sample and list from ours | 3–5 days | `GeoRealCorpusReplayTest` A/B, then rerun today's second-opinion sweep |
| 11 | **Eval hygiene**: tag traces that do not follow the word | FUTO paper §3.4 [claim]: 0.4 % of swipes dropped for experiments | idea | Not filtered | [measured] 18 of 4,859 (0.37 %) have a ≥ 5-letter target and a ≤ 2-letter winner (`going → gg`, `database → dd`) | Hours | Report them as a separate row in `swipe_context_sweep.py` |
| 12 | **More and harder training data** | FUTO paper §3.7 [claim]: swipe-2 informal language 28,095; swipe-4 confusable word sets 50,300; hard-negative pool (`futo-org/swipe-negatives`). HeliBoard gesture data, CC BY-SA 4.0 (`codeberg.org/eclexic/heliboard-gesture-data`, cited in WM `native/bench/futo-swipe/README.md:66` †) | data licences need a check per set | Encoder trained on swipe.futo.org + How-We-Swipe (`ctc-swipe-engine.md:734`); which subsets: not verified | [inference] the sloppy-start misses (`food → did`) are encoder-level (ΔCTC −0.8 to −2.7 nats); only training or context moves them | ML-repo work | Held-out replay; non-English replay for the eight PROVISIONAL languages |
| 13 | Correct a valid but unlikely typed word | HeliBoard `latin/suggestions/Suggest.kt:211-221, 263-283` @ `10638635`; Urik `service/AutoCorrectionEngine.kt:51-77` @ `d096280` [agent] | GPLv3: copy OK | A dictionary word is never corrected (`docs/specs/autocorrect-ranking.md` §2 step 1) | Unmeasured; risk to our 330/330 "correct words left alone" | Medium, after #5 | Typo pairs whose typo is a listed word; pre-register 0 breaks on the correct-sentence set |
| 14 | Tap coordinates in the substitution cost; learned touch offset | AOSP `typing_weighting.h:75-127`; ASK `ime/touchoffset/BilinearOffsetModel.java:79-128` [agent]; WM `native/wm-engine/src/decoder.rs` (commit messages) [agent] | Apache-2.0 / MIT: copy OK | Letter-pair key distance only (`autocorrect/KeyAdjacency.kt:225`) | Unmeasured here; we have no tap corpus with coordinates | 1–2 weeks | Needs recorded taps first |

## 2. Our own numbers behind the ranking [measured]

Source: `build/swipe-context/slates.jsonl` (5,000 held-out FUTO val/test traces, shipped encoder,
width 100, top 20, written today by `SwipeSentenceContextEval`). Throwaway scripts, output pasted.

```
rows 5000   known(target in lexicon) 4859   unknown 141
recall@1 known: 91.77%  @3: 96.03%  @5: 96.75%  @8: 97.32%  @20: 97.88%
misses 400: target within top3 207 (51.8%), top8 270 (67.5%), top20 297 (74.2%); absent 103 (25.8%)
gap (final-score nats) top1 - target, present misses: n=297 median 0.66 p25 0.23 p75 1.22 p90 1.91
absent target len dist [(3, 9), (4, 11), (5, 15), (6, 14), (7, 21), (8, 8), (9, 9), (10, 9), (11, 4), (12, 2), (13, 1)]
absent with a <=2-letter winner for a >=5-letter target: 18
absent known targets 103 with a forced score 14 forced score would rank inside the top 20: 12
 (word, winner, top1 - forced, rank it would take): premium/permit -0.36 #0, adjustments/assessments -0.5 #0,
 contributions/continues -0.34 #0, refurbished 0.81 #1, suggest 0.0 #1, maritime 0.44 #2, company 0.4 #3,
 noodles 1.02 #5, lauren 1.17 #6, double 1.39 #8, shots 1.22 #16, emergency 1.34 #19, abb 3.2 #20, ethernet 2.36 #20
all forced (geometric-only) words: 23629 scoring above the 20th beam word: 4670
```

"Forced" is `CtcReplayEngine.forcedEmissions` (`src/test/.../swipe/CtcReplayEngine.kt:245-249`): the
same emissions and the same scoring over a trie holding only those words, so it is the score the
full beam would have given the word had it survived pruning. Today's eval only forces words the
geometric engine proposed, which is why 14 of the 103 have one. The 14 are not a random sample of
the 103 (the geometric engine liked them), so 12/14 is not an estimate for all 103; it is proof
that the loss exists.

Context sweep on the same slates with `lm_swipe/en.cklm` (4,733 traces with a context; tune 2,375,
confirm 2,358), "ratio" = what ships, "cond" = adding ln P(w|prev) itself as FUTO's α term does:

```
ratio TUNE  W=0.20 93.02 +33/-15   W=0.40 92.42 +41/-37   W=0.60 91.61 +46/-61
ratio best W 0.2 CONFIRM top20: 93.14 +26/-11 | top8: 93.13 +26/-11 | top3: 93.07 +24/-11 | none: 92.49
cond  TUNE  W=0.05 92.66 +21/-11   W=0.10 92.27 +29/-28   W=0.20 90.79 +40/-75
cond  best W 0.05 CONFIRM top20: 92.64 +14/-11 | none: 92.49
```

What follows [inference]:

- Ranking is the larger prize: 5.5 points between top-1 and top-8, of which context takes about
  0.65 today (92.49 → 93.14 on this confirm half).
- Depth beyond 8 does nothing for the bigram (93.13 vs 93.14); it would matter only for a much
  stronger model or after #1 brings pruned words back.
- Search loss is real and was not known: the bench diagnosis found none in its 12 words
  (`2026-12-21-keyboard-bench.md:180`), the larger sample finds it, mostly on long words.

## 3. Detail on the top items

### 3.1 FUTO's fusion, term by term (question 1)

All [code] unless marked. FUTO: `beam_search.cpp:140-150, 435-451`, `engine.cpp:734-792`,
`scoring.json`. Ours: `CtcBeamDecoder.kt:111-211`, `CtcScoringParams.kt:103-107`,
`SwipeSentenceContext.kt`.

| Term | FUTO (encoder + `chosen_planarian`) | FUTO (encoder only) | CleverKeys | Effect on our misses [inference] |
|---|---|---|---|---|
| Beam moves | blank / advance / repeat, Viterbi max-merge on (node, blankEnded) | same | same (a port; `swipe-library` has only a JNI and a CI commit since the copy we ported, `git diff --stat 1b13f2c HEAD`) | none |
| Prune key | `score / depth^0.2566 + 1.0054·depth`, no frequency, no LM | γp 0.4234, βp 1.0382 | γp 0.25, βp 0.9882 | Ours pairs a prune exponent of 0.25 with a final exponent of 0.9; FUTO's pair is 0.42 / 0.41. A long word is judged leniently at the end and harshly on the way: see #1 |
| Width | app: 300 at lift, 32 while moving; library default 100 | same | 100 | #1 |
| Length norm γ | 0.0422 (almost the raw path sum) | 0.4056 | 0.9 (almost a per-letter mean) | fitted to different encoders; not transferable, re-tune (#3) |
| Length bonus β | 3.049 per letter (× the dictionary's weight) | 0.9866 | 0.25 | same |
| Frequency λ | 0.0244 × f, f = the AOSP 0–255 byte [claim, paper §4.1]; `trie.cpp:374` stores it directly | 0.0176 | 4.0 × ln(f), f = 134..255 | Similar size in the top band: 55 steps of f are 1.34 nats there, 4·ln(255/200) = 0.97 here |
| Context | `+ 0.6638 × (h·emb(w) + bias(w))`: an unnormalised logit that already contains the word's unigram bias | none; also used when the context is empty | `+ 0.2 × ln(P(w\|prev)/P(w))`, unigram removed | [measured] adding the conditional without removing the unigram fails on our frozen preset; FUTO compensates by tuning all four together |
| Where | after the beam, over the top `max(top_k, 200)` complete words of the final beam; never inside the beam | – | after the beam, at commit, over the bar's 8 | The LM cannot bring back a pruned word in either engine. In-beam context is not something FUTO does |
| How much context | last line of the field, split on `[^\w']+`, last 10 words; LM off when multilingual typing is on; English only | – | one previous word, English only | #4 |
| Safety | the word with the best raw CTC score is forced into the last visible slot (`engine.cpp:776-793`) | – | we only reorder 8, so it stays visible | equal |

**Targets that never reach the top 20.** FUTO's LM would not help them either: it re-ranks what
the beam kept. What FUTO does differently for them is width 300 and a prune key tuned for recall.
Our 12/14 result says that is the place to look, before any model work.

### 3.2 Their context model (question 2)

- **Architecture** [code + strings in the `.pte`]: causal DFSMN, 12 blocks (`trunk_blocks_0..11`,
  each `project_down`, `memory`, `project_up`), `embed_proj`, `output_proj`. Input: word ids plus
  two hash-bucket ids per word. Output: one context vector; a candidate's score is a dot product
  with its embedding plus a bias, done in C++ (`context_lm.cpp:178-212`). Words outside the exact
  vocabulary get the sum of two hashed bucket embeddings (wyhash, `vocab_hash.hpp:110-122`), so
  every dictionary or user word has a score.
- **Vocabulary**: 32,768 lines in `chosen_planarian/vocab.txt`, cased, with apostrophes (`don't`
  is line 24).
- **Size**: 6,247,616 B fp32; "1.5M" parameters [claim, README]. Embedding width: not verified.
- **Latency**: not published. One backbone run plus up to 200 dot products per swipe [code].
- **Languages**: English only (`SwipeDecoderDictionary.kt:125-127`).
- **Training data**: not stated anywhere I read.
- **Accuracy**: not published (paper: "The LM is trained as a separate component and is not
  evaluated in this paper"). The only number is our bench: FUTO typed 79 % of the 30 replayed
  sentences against our 59 % before today's context step (22 of 30 = 73 % on the JVM with it).
- **Can we ship it?** Legally yes with a visible "powered by FUTO Swipe" notice, a copy of the
  terms, and ExecuTorch as a second runtime (the file is `.pte`, there is no ONNX). Our 2026-08-06
  decision against that still stands on the same grounds; nothing in the licence text changed.
- **Train our own?** The inference side is GPLv3 and small; the training code is not published.
  Before spending on it, measure FUTO's LM on our contexts (table row 4): that is the first
  evidence anyone would have of what a 10-word neural model buys over a bigram on swipes.
- **Count model inside the beam?** No evidence for it. FUTO does not do it, and the prune key in
  both engines carries no lexical term at all. The cheaper recall fix is #1.

Still valid from our 2026-08-06 FUTO study: no `.pte` → ONNX path, licence reading, beam port.
Out of date: it names `hungry_jellyfish` (removed upstream 2026-11-02, replaced by
`chosen_planarian`, α 0.6459 → 0.6638); it predates the int8 encoder; and its "port the context LM
into the eval" item (O4) was never done, so the LM's value is still unmeasured by us.

### 3.3 The int8 encoder (question 3)

- Ours is **not** FUTO's encoder. Same input/output contract (`features [1,2,64]`, `layout_keys
  [1,64,2]`, `layout_mask [1,64]` → `log_emissions [1,32,65]`, `coefficients`, `lambda`), different
  network: ours has 1,509,354 parameters in dense 192×192×5 convolutions [measured]; FUTO's has
  635,140 (hidden 128, kernel 7, dilations 1,2,3,5,8, expansion 4, squeeze-excite) [claim, metadata].
- Ours is quantised to fp16 weights (1,509,344 FLOAT16 values, cast up at run time), not int8.
- FUTO's int8 file quantises only the 1×1 convolutions and the adapter; 2.65 MB → 1.02 MB, accuracy
  unchanged within 0.04 pt [claim]. **The FUTO app does not ship it yet**: `1749202f9` still loads
  `model_fp32.pte` and pins the model repo at `f5ebe55`, one commit before the int8 file.
- For us it is a size item only (#9). FUTO's smaller network is a hint that a separable-convolution
  student could be smaller still; that is training work with no evidence yet.

### 3.4 How they handle the hard cases (question 4)

| Case | FUTO | Others worth noting | Ours |
|---|---|---|---|
| Sloppy start / end | Nothing in the decoder [code]. Context only: the same `food` trace gave `did` in one sentence and `food` in another on FUTO's keyboard (`2026-12-21-keyboard-bench.md:168`) | ASK and kotlalipopus add start/end proximity penalties: the tolerance we rejected [agent] | context (today) |
| Resampling | 60 Hz, then 64 points by index (`resampler.cpp`); Savitzky-Golay features inside the graph [claim] | – | same resampler (`swipe/ctc/CtcFeaturizer.kt:50-147`) |
| Fast swipes | No special path. A setting halves the gesture-start thresholds (app commit `86c85f710`) | – | not compared |
| Lift-off jitter | – | kotlalipopus trims up to 2 final samples on a short reversing tail (`GlideTyping.kt:461-490` †); unit test only | raw trace + one lift sample. Our encoder was trained untrimmed, so this may hurt: replay before believing it |
| Double letters | CTC repeat move, no blank required (`beam_search.cpp:241-242, 278-308`) | Urik scales a revisit without dwell by 0.40 (`ResidualScorer.kt:481-507`) [agent]; WM counts a loop as a double only between spellings with the same key order [agent] | same CTC move; `noon`, `off` are fixed by context in today's JVM replay |
| Unknown words | Not offered. The user-history dictionary is one of the tries (`DictionaryFacilitatorImpl.java:1136-1142`), so a tapped word becomes swipeable without a prompt | WM / wisp literal chip (#8) | explicit Add prompt (a 2026-11-29 decision); fuzzy rescue to listed words |
| Capitalisation | case-insensitive dedup of surfaces (`beam_search.cpp:465-481`); LM vocabulary is cased with a lowercase fallback (`context_lm.cpp:67-75`) | HeliBoard skips learning auto-capitalised words mid-sentence [agent] | shift/caps transform after the decode |
| Personal words | separate tries (main, user, history) each with a per-language weight that scales the length bonus (`beam_search.cpp:446`) | – | merged into one trie at stored frequency + swipe priority bonus up to 4.0 nats |
| Several languages | one beam per dictionary, weights per locale; LM and layout decoder switched off | WM per-language profiles, each shipped only on a CI above zero [agent] | one beam per active language, λ per lexicon scale |

### 3.5 Autocorrect and learning elsewhere (question 5)

- **Ours is ahead on the bench**: 34 of 40 real misspellings fixed, HeliBoard 32, FUTO 21, Gboard
  16–22 (`2026-12-21-keyboard-bench.md:90-92`). AOSP's threshold rule and FUTO's transformer
  autocorrect have nothing to give us.
- **Failure classes they cover and we do not** [agent]: a previous-word term in the correction cost
  (#5), a missing or mistyped space (#7), a typo that is itself a listed word (#13). All three are
  unmeasured on our corpora; #5 is the cheapest and a precondition for #13.
- **Learning**: HeliBoard delays learning 25 s and cancels on backspace; our receipt rollback undoes
  the exact increments, equal or better [agent]. HeliBoard's "prefer a learned next word within
  0.93× of the top swipe" is the learned-prior idea we already failed. Auto-promotion after N uses
  (HeliBoard > 3, ASK 9) contradicts our prompt-only decision; not proposed.
- **WM Keyboard** [agent] has changed most since our 2026-10-03 comparison: it now measures on FUTO
  traces, has an optional FUTO-encoder engine with its own Rust beam, its own 779,736-parameter
  encoder (not wired in), and the tap work behind #6 and #14. Many of its commit messages end
  "Kotlin uncompiled" or "not run on a device", so treat its figures as claims. Our CTC path has
  alias slots for accented and two-letter keys, which WM's notes list as a blocker for them.

## 4. Looked at, not worth it

- **FUTO fixed-layout decoder (`magic_macaw`)**: +0.55 / +0.76 pt top-1 [claim, paper Table 3], English QWERTY only, FUTO weights. Same idea as the decoder we removed.
- **FUTO two-finger decode, preview decode at width 32**: features, not accuracy.
- **FUTO tap transformer LM**: FUTO fixed 21 of 40 on our bench against our 34.
- **In-beam language model**: nobody does it; see 3.2.
- **FUTO-style conditional LM term on our current preset**: measured worse today (section 2).
- **HeliBoard gesture typing**: still the closed Google library, loaded by SHA-256 (`latin/utils/JniUtils.java:25-29, 67-95`) [agent].
- **FlorisBoard**: glide classifier commented out at HEAD, suggestion provider returns an empty list [agent]. Nothing for us.
- **AnySoftKeyboard gesture detector, next-word**: start/end penalties (rejected by us), bigram counts (behind ours) [agent].
- **Urik swipe scorer**: about 60 hand-set multipliers, no evaluation in the repo [agent].
- **AOSP forgetting curve**: comparable to our recency tiers [agent].
- **Glissando speed-at-letters term**: its own tuning left the weight at 0 [agent].
- **kotlalipopus**: models not reproducible from its training script; frequency look-ahead in pruning (`NeuralSwipe.kt:289`) has no measurement, revisit only if #1's sweep cannot close the gap [agent].
- **visiuun** (CC BY-NC 4.0), **markfoundry** (PolyForm Strict), **Yboard** (no licence): ideas only, and none worth taking: template matchers, or an LLM re-rank needing 241–397 MB of models [agent].
- **laghab_wisp**: DTW matcher validated on 66 swipes from one person [agent].
- **WM**: learned stroke shapes (.9562 → .9564), pause marks on a neural model (negative), early finish, tap CTC encoder (their verdict: short of the bar) [agent, claims].

## 5. Could not verify

- How many of the 103 absent targets are pruning losses: only 14 have a forced score. One eval change answers it (#1).
- Any accuracy or latency figure for FUTO's context model; its training data; its embedding width.
- Which git commit of swipe-library is Maven `org.futo.ml:swipe-library:0.5.2` (`futo/build.gradle:437`). The app passes `scoringPath` (commit `e9f169b2b`), which the library gained in `3907379`.
- How the FUTO app's native dictionary reports frequency to the beam (`BinaryDictionary.getITrie` is native code I did not read); the 0–255 reading is the paper's.
- Whether our encoder's training used FUTO's swipe-2..5 subsets or the hard-negative pool (the ML repo is not in this checkout), and the licence of each subset.
- Whether the HeliBoard gesture data is fully published: WM's bench README cites a Codeberg batch; HeliBoard's own strings say publication follows the end of gathering (2027-01-01 in code) [agent].
- Glissando's 87.7 % (its dictionaries are not committed) and every WM figure: none was reproduced.
- WM's `.9562` for the FUTO encoder is on a 17,306-word list; our "FUTO ceiling 84.83" is on 146,964 words. Not comparable as written.
- Not read on our side: auto-detect weighting against HeliBoard's per-language confidence, capitalisation learning, single-letter swipe demotion (HeliBoard `Suggest.kt:544-557`) [agent].
- The line numbers in `docs/specs/autocorrect-ranking.md` §1 are stale (`autoCorrect` is now near `WordPredictor.kt:4271`) [agent].
