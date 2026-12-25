# IndicSwipe-v2 and the 2026-12-25 research digest: review (2026-12-25)

Read-only review plus one timing run on the dev phone. No app code changed, nothing ran on a test
phone. Subject: the paper *IndicSwipe-v2* (arXiv 2612.32308v1, 2026-12-19, AI4Bharat / IIT Madras,
EACL 2027 demo track), its public repository, and a ChatGPT "research digest" that summarised the
paper and proposed three CleverKeys experiments.

Tags: **[paper]** the PDF says so. **[repo]** read in `github.com/AI4Bharat/Indic-Swipe-v2` at
`bfd2ec3` (last push 2026-07-13). **[measured]** computed today, output in section 7.
**[ours]** a CleverKeys doc on `develop` @ `4f140f878`, path given. **[inference]** my reasoning.

## 1. Short answers

1. **Are the digest's suggestions sound?** One of three is worth a small amount of work, and not
   for the reason given. The FP16 / execution-provider benchmark (its "very high" priority) aims at
   a part of our pipeline that takes 2 to 5 ms of a 30 to 60 ms swipe; we already ship FP16 weights.
   Confidence-adaptive decoding has a measured ceiling of +0.16 pt on our data. Spline augmentation
   would replace our learned trace generator with a far simpler one. Detail in section 5.
2. **How does CleverKeys compare with IndicSwipe-v2?** No shared test set exists, so no direct
   accuracy comparison can be made. On each project's own human traces: IndicSwipe reports 83.5 %
   **top-3** averaged over 22 languages (74.0 to 97.3) [paper]; CleverKeys reads 89.3 % top-1 /
   93.8 % top-3 on its sealed English split and 93.9 to 96.0 % top-3 on German, Spanish and French
   [ours]. Our model has 1.51 M parameters in 2.9 MB; theirs has 9.02 M in 36.6 MB as published
   [measured]. Section 4.
3. **Latency?** Same order of magnitude end to end, with different bottlenecks. IndicSwipe: 51 ms
   average on a Pixel 7 Pro, 24 to 120 ms by language [paper], nearly all of it model inference.
   CleverKeys: 31 to 36 ms median, 57 to 61 ms p95 from finger-up to commit on a Pixel 8 Pro [ours],
   of which the encoder is a few milliseconds and the Kotlin beam search is the rest. On the same
   phone today their published model took 113 to 144 ms per six-letter word against 2.0 to 2.3 ms
   for our encoder [measured, loaded box, relative only].
4. **Does CleverKeys support Latin text only?** No. The paper says so, and it was true of the 2025
   app it cites. Since 2026-09-03 six non-Latin swipe scripts are routed (Russian, Ukrainian,
   Bulgarian, Macedonian, Greek, Hebrew), each with its own encoder shipped in its language pack.
   No Indic language has swipe decoding. Section 3.
5. **What is worth doing?** In order: (a) a romanised-Hindi pack, which needs no app code;
   (b) native-script output through the display map we already use for accents; (c) a check of
   CPU against XNNPACK for our own encoder, prompted by today's timing; (d) a downward beam-width
   sweep. None of these outranks the open picks from the 2026-12-22 engine study. Section 6.

## 2. What the paper claims and what the repository shows

The digest relays the paper accurately in most places. The paper and its own repository disagree
in several, and the digest did not open the repository beyond its README.

| Topic | Paper | Repository / published model | Digest |
|---|---|---|---|
| Accuracy metric | Table 1 caption: "Top-3, Overall Average Speed" | – | Calls the same numbers "word-level accuracy" and "word accuracy". **Wrong: they are top-3** |
| Precision | "FP16 half-precision quantization", 9x over FP32 | `training/05_quantize_onnx.py` does **INT8 dynamic** quantisation; the app loads `*_quant.onnx` (`SwipeDecoder.kt:74-75`); the downloadable Hindi `encoder.onnx` / `decoder.onnx` hold only `FLOAT` (FP32) initialisers [measured] | Repeats FP16 as fact |
| Decoding | Greedy, argmax per step | `SwipeDecoder.kt:267` `beamWidth = 1`, then a dictionary re-rank over fuzzy matches of the greedy string with unigram and bigram scores (`:375-471`). README: "KenLM JNI ... on the decoder's beam outputs"; the Hindi archive carries a 53.6 MB `roman_lm.klm` | "Greedy" only |
| What the accuracy measures | Model accuracy | The app's output is the re-ranked dictionary word, and Appendix A calls the vocabulary "the reference lexicon for post-processing and decoding". The 100 test words per language are almost certainly in it [inference], so the figure is in-lexicon top-3 of model + lexicon + n-gram, over a 53,765-word Hindi list [measured] | Not noted |
| Model size | Not stated | 4,782,208 + 4,234,270 = **9,016,478 parameters**; 19.3 MB + 17.2 MB = **36.6 MB** FP32 per language [measured]. `training/configs/model_config.json` says `d_model 128`, 4 + 3 layers, 8,968,510 parameters, `word_accuracy 0.701`, which matches neither the code (256, 6 + 4) nor the paper | "Parameters: not verified", "Serialized size: not verified" |
| Graph optimisation | – | `training/04_optimize_onnx.py` imports the optimiser and then copies the file unchanged | Not noted |
| Autoregressive cost | "constant computational load" from resampling to 150 points | The decoder has no key/value cache: each generated letter re-runs all four layers over a fixed 20-token target with cross-attention to 150 frames (`03_export_onnx.py` `DecoderWrapper`, `SwipeDecoder.kt:293-359`). Cost grows with word length | Not noted |
| Latency spread | "remains stable" | Table 1 runs from 24.4 ms (Gujarati) to 119.6 ms (Tamil), a factor of 4.9 [measured from the table], which fits the per-letter decoder cost [inference] | Quotes six rows |
| Human benchmark | "we release it publicly" | Not in the repository tree; the language archives hold models, tokenizer, vocabulary and the n-gram model only [measured]. A web search found no dataset page. **Not located**, which is not proof it is unpublished | "Released" |
| Licence | Paper CC BY 4.0 | Repository: **MIT** (GitHub API and `LICENSE`). The model archives are hosted outside the repository and contain no licence file [measured]; their vocabulary derives from Aksharantar and Gemini-generated romanisations [paper] | "Not independently verified" |
| CleverKeys | "remain Latin-script only" | README lists CleverKeys as a reference | Not checked |
| User study | Satisfaction 7.5 / 10; 62.5 % and 75 % of users | Group size not given. Both percentages are multiples of one eighth, so eight users fits [inference] | Not relayed |

Statistical weight of Table 1 [measured from the table]: 300 gestures per language over 100 distinct
words. At 85 % the 95 % half-width is 4.0 pt treating gestures as independent and 7.0 pt treating
words as the unit. Most pairwise language differences in the table are inside that.

Other digest errors:

- **Its CleverKeys architecture columns ("Conformer CTC, 8 layers, hidden 256" and "Conformer
  RNN-T")** describe nothing that ships. The shipped encoder is a convolutional CTC model with
  1,509,354 parameters, FP16 weights, 3,052,318 B; there is no RNN-T and no autoregressive decoder
  [ours, `docs/specs/ctc-swipe-engine.md` "Shipped model + preset"; re-measured today]. The digest
  does label the columns "historical"; I could not check them against the ML repository, which is
  not in this checkout.
- **"The historical CTC width of 100"**: 100 is the width that ships today (`Defaults.CTC_BEAM_WIDTH`).
- **"Confidence: 94 %"** has no stated basis.
- **Relevance 9 / 10** is high. The paper's method (autoregressive transformer, spline synthetic
  data, hand-weighted re-rank) is behind what we ship; its value to us is the Indic lexicons and,
  if it can be found, the first human swipe set from Indian users.

Its "Benchmark limitations" paragraph is correct and worth keeping: small word sets, romanised
evaluation, offline beam search against production greedy.

## 3. Script coverage: CleverKeys is not Latin-only

[ours] `docs/specs/ctc-swipe-engine.md` "Per-language enablement" and
`docs/specs/ctc-architecture-and-multiscript-guide.md` §3–§4.7.

| Class | Languages | Swipe engine | Evidence tier |
|---|---|---|---|
| Latin, measured | en, fr, de, es | CTC, one shared 2.9 MB encoder | test-validated model |
| Latin, provisional | it, pt, sv, and any imported pack whose words are a–z typeable (nl, id, ms, sw, tl) | same encoder | no human corpus; no accuracy may be quoted |
| Latin, rejected for CTC | Turkish and others with letters that have no a–z form (`ı`, `ł`, `đ`) | geometric engine | – |
| Non-Latin, routed | ru, uk, bg, mk (Cyrillic), el (Greek), he (Hebrew) | CTC, one 589,406 B encoder per script inside its language pack, trained on synthetic traces only | ru: 85.07 % in-dictionary top-1 on real Russian swipes, validation tier; the other five have no human traces |
| Other scripts with layouts | Devanagari, Bengali, Arabic, Persian, Urdu and more | tap typing; no CTC swipe route | – |

So the paper's sentence was accurate for the 2025 release and is out of date. The two projects made
opposite choices for non-Latin scripts: IndicSwipe keeps the user on QWERTY and transliterates;
CleverKeys decodes on the script's own layout with a per-script encoder. For Indic scripts the
paper's argument for QWERTY (45+ base characters, conjuncts, small keys) is sound, and it points
at the cheapest way for us to serve those users (section 6, A and B).

## 4. Head to head

**No number in this table is on a shared test set. Read rows, not differences.**

| | IndicSwipe-v2 | CleverKeys (`develop`) |
|---|---|---|
| Model | Transformer encoder (6 layers, 8 heads, width 256) + autoregressive decoder (4 layers) [paper, repo] | Convolutional encoder to CTC emissions (64 points in, 32 frames out), then a trie beam search in Kotlin [ours] |
| Parameters | 9,016,478 [measured] | 1,509,354 [measured]: 6.0 times fewer |
| Model bytes | 36.6 MB FP32 as published; 18.7 MB after my FP16 conversion [measured]; one pair **per language** | 2.9 MB for every Latin language; 0.59 MB per non-Latin script |
| Other per-language assets | 53.6 MB KenLM file (Hindi), plus a 33.8 MB transliteration archive [measured] | dictionary; English adds a 1.0 MB bigram table |
| Lexicon constraint | None in the model: free letter string, then fuzzy dictionary match and hand-set weights (300 / 250 / 100 / 80 / 25, `SwipeDecoder.kt:411-468`), including first- and last-letter anchor penalties | Inside the search: only dictionary words can be emitted |
| Layout | QWERTY only; nearest-key id is a model input | Key geometry is a model input: QWERTY, QWERTZ, AZERTY, Dvorak, user layouts |
| Training traces | Synthetic only: key centres + Gaussian jitter (2.5 px on a 360 px board), Catmull-Rom, fixed 30 ms steps, doubled letters collapsed (`01_generate_dataset.py`) | Latin: human traces (FUTO, How-We-Swipe). Scripts: a learned flow-matching generator |
| Accuracy, own human data | top-3 83.5 % mean over 22 languages, 74.0 to 97.3; Hindi 90.9 [paper]. Top-1 not reported | English sealed split: 89.31 / 93.79 / 94.50 top-1/3/5 on a 98,081-word list. 5,000 held-out traces: 91.77 top-1, 96.03 top-3. Top-3: German 93.9, Spanish 96.0, French 95.7 |
| Speed robustness | "stable across speeds" [paper, Figure 5] | Flat from half to double duration on the phone bench (`docs/eval/2026-12-21-keyboard-bench.md` "Swipe speed") |
| Latency, phone | 51 ms mean on a Pixel 7 Pro, FP16, 4 threads; 437 ms FP32; what is timed is not defined [paper] | Pixel 8 Pro, finger-up to commit: p50 31–36 ms, p95 57–61 ms; with a second language 40 / 79 ms (`docs/eval/2026-12-09-graphene-pixel-latency-power-ram.md`) |
| Latency, same box today | 113–144 ms median per six-letter word, FP32, 4 threads [measured] | Encoder 2.0–2.3 ms, 4 threads [measured]; beam search median 46.9 ms on this phone, one thread (`docs/eval/2026-12-22-swipe-context-and-tolerance.md`) |
| Context | Bigram score in the re-rank | English: previous-word ratio at commit (German measured 2026-12-23) |
| Network | None | None; no INTERNET permission |

What can be said [inference]:

- On model economy CleverKeys is well ahead: a sixth of the parameters, a twelfth of the bytes per
  language, one model for all Latin layouts.
- On accuracy nothing can be claimed either way. Their figures are top-3 on 100 chosen words per
  language against small lexicons; ours are on thousands of traces against lexicons of 98,000 to
  147,000 words. A harder lexicon lowers accuracy, so the comparison if anything flatters them.
- On latency the two are in the same class on a phone, and ours is spent in search rather than in
  the network. The paper's headline (FP16 turned 437 ms into 51 ms) is a statement about a 9 M
  parameter model that re-runs its decoder per letter. It does not transfer to a 1.5 M parameter
  encoder that runs once.

## 5. The digest's three experiments

### 5.1 FP16 execution-provider benchmark ("very high" priority): mostly unsound for us

- We already ship FP16 weights (1,509,344 `FLOAT16` values cast up at load) [measured].
- The encoder is the "0.83 ms class" in our notes and 2.0 to 2.3 ms on the loaded dev phone today.
  A whole swipe is 31 to 36 ms on a Pixel 8 Pro. Removing the encoder entirely would save under a
  tenth of that. The digest's stated purpose, to "establish whether CleverKeys' current latency
  bottleneck is architectural or attributable to its inference runtime", is already answered: it
  is the Kotlin beam search (engine study row 2, `docs/research/2026-12-22-swipe-engine-study.md`).
- The 9x claim did not reproduce here. Converting their published FP32 model to FP16 and running
  both on this phone gave 163 ms against 144 ms at four threads and 233 ms against 171 ms at one
  [measured]. Caveats: Python onnxruntime 1.26 on Termux, not the Android build the app uses; load
  average 12 to 14; my own conversion, not theirs. It shows that FP16 is not a general win on an
  ARMv8.2 CPU with half-precision support, not that their number is wrong.
- NNAPI is not worth a cell. `ModelLoader` already puts it behind XNNPACK because of vendor driver
  failures, and the paper's own 800 ms is the usual outcome for a graph the driver only partly
  takes.
- INT8 is a size item for us, about 1.5 MB per APK, with no speed gain expected. Already recorded
  as study row 9.
- **What survives:** one cell of the matrix. In today's run our encoder was faster on the plain CPU
  provider (2.0 to 2.3 ms, four threads) than on XNNPACK with two threads (4.3 to 11.3 ms over four
  runs) [measured, same caveats]. The app attaches XNNPACK first. Worth one instrumented run
  (section 6, C).

### 5.2 Confidence-adaptive decoding: sound idea, already measured small

- The digest's widths (1, 4, 8, 16) are autoregressive-decoder widths. A CTC trie beam at width 16
  is a different object; our preview decode would be the closest analogue.
- Widening on low confidence has a known ceiling. Over 5,000 traces only 15 of 400 misses are
  search errors; width 100 → 600 moves top-1 from 91.78 % to 91.94 % for five times the search time
  (`docs/eval/2026-12-22-swipe-context-and-tolerance.md` "Beam width and prune key").
- Narrowing by default and widening on demand is the only version that could pay, as latency rather
  than accuracy. The sweep never went below 100. That is an hour on the existing harness
  (section 6, D). The larger latency gain is still the faster beam and flat trie (study row 2),
  which makes every width cheaper.

### 5.3 Spline-based rare-word augmentation: unsound as written

- IndicSwipe's generator is key centres plus Gaussian jitter joined by Catmull-Rom splines at a
  fixed time step, with doubled letters removed [repo]. It has no overshoot, corner cutting, dwell
  or tempo. Their own config file records a raw model word accuracy of 0.701 [repo].
- We have been through three generator generations, each measured on the same real Russian swipes
  (`docs/specs/ctc-architecture-and-multiscript-guide.md` §3.3): top-1 77.42 → 79.73 → 85.07 %,
  greedy 37.07 → 56.12 → 65.66 %, the last within 3.6 points of training on a million real
  swipes. The gains came from modelling what a trace is beyond its ideal path (dwell, overshoot,
  corner cutting, tempo), which is what a jittered spline leaves out. Integrating splines would be
  a step back.
- The digest's measures "personalisation performance after 10 / 50 / 100 corrections" assume a
  learned swipe prior. That line is closed (decisions of 2026-08-26 and 2026-09-26: learned
  priors failed their replay bars).
- **What survives:** the aim. Rare and out-of-list words are a real gap (141 of 5,000 held-out
  targets are outside our list; study rows 8 and 12). If synthetic traces are tried for English
  rare words, the tool is our own generator, and the test is frequency-stratified accuracy on
  held-out human traces.

## 6. Research directions worth the time

Ranked by value for cost. None should displace the open picks in `memory/todo.md` from the
2026-12-22 study: port the faster beam, then width 300; measure a 10-word context model before
training one.

| # | Direction | Why | Cost | Test | Blocker |
|---|---|---|---|---|---|
| A | **Romanised-Hindi ("Hinglish") language pack** | Our encoder never sees a language; a pack whose words are a–z typeable is admitted to CTC with no app change (`CtcImportedPackSupport`). Their Hindi list is 53,765 romanised words with counts [measured]. It opens the largest user group either project addresses, with zero model work | A day: build the pack from a romanised list with our own tooling; a code such as `hi-latn` passes `VALID_PACK_CODE`, how it pairs with a QWERTY layout in the language picker is to check | a–z projectability gate (expected 100 %); synthetic paths on the kb-bench harness; human traces if B's blocker clears | Licence of the list: the repository is MIT but the archive carries no licence and derives from Aksharantar and model-generated romanisations. Check before shipping, or build from Aksharantar directly under its own terms |
| B | **Native-script output as a display map** | We already rewrite a decoded a–z surface to its canonical form (`CtcAzProjection` display map, `CtcSurfaceForms.expand` for several forms per surface). Romanised → Devanagari is the same shape: many spellings to one word, sometimes one spelling to several words. It replaces their 33.8 MB transliteration model with a table in the pack, for words in the list | 3–5 days: pack builder, table size limit, alternates in the bar | Coverage of the table on a held-out romanised corpus; how often a surface has more than one native form | Out-of-list words get no transliteration. That is the case their model exists for; measure how often it occurs before judging |
| C | **CPU provider against XNNPACK for the CTC encoder** | Today's timing has XNNPACK two to five times slower than CPU for our graph. If that holds on a phone it is a free saving of a few milliseconds per swipe and a simpler session | An hour: one extra arm in `CtcOnnxLatencyBenchmarkTest` on a test phone | Median and p90 per provider, quiet phone, release build; `CtcEmissionModelParityTest` unchanged | None. Small prize: a few ms of 30–60 |
| D | **Beam width below 100** | The only untested half of the digest's adaptive-decoding idea. FUTO previews at width 32 | An hour on `SwipeSentenceContextEval` (`SWIPE_BEAM=1`): widths 16 / 32 / 50 | Top-1 and top-8 on the confirm half, median search time, and how well the top-1 margin predicts the traces that need width 100 | None. Superseded if study row 2 lands first |
| E | **Our encoder on their human benchmark** | It would be the first measurement of CleverKeys on swipes by Indian users, and the only fair accuracy comparison: same traces, same lexicon (their vocabulary as our trie), top-3 | Half a day once the data is in hand | Top-1 and top-3 per language against Table 1 | The benchmark was not found. Asking the authors is the maintainer's call; nothing was posted |
| F | **Per-script Indic encoders on native layouts** | Our recipe (word list + layout geometry → synthetic traces → 0.59 MB encoder) extends to any script | ML-repo work per script | – | Not recommended first: the paper's point about 45+ characters on small keys stands, and A + B reach the same users on QWERTY |

Not worth doing: the FP16 / NNAPI / INT8 latency matrix (5.1), Catmull-Rom augmentation (5.3), an
autoregressive decoder (the removed neural engine was one, at beam 6; ADR-011), hand-weighted
re-ranking with endpoint anchor penalties (the tolerance we measured and rejected on 2026-12-22).

## 7. Measurements made today

Script: [`2026-12-25-indicswipe-v2-data/bench.py`](2026-12-25-indicswipe-v2-data/bench.py). Dev
phone (Snapdragon 8 Elite), Python onnxruntime 1.26.0, random inputs, 25 rounds after 3 warm-up
rounds, every configuration run inside each round. One IndicSwipe "swipe" is one encoder run plus 7
decoder runs (a six-letter word and the end token), as `SwipeDecoder.decodeDetailed` does it.
**The phone was not quiet (load average 12 to 14 on 8 cores): use the ratios, not the levels.**

Published Hindi archive (`hindi.zip`, 67,745,629 B, dated 2026-11-07):

```
19332823 17693184 encoder.onnx
17240926 15672536 decoder.onnx
569 207 tokenizer_config.json
982 336 tokenizer.json
553488 198207 vocabulary.txt
53640364 34180459 roman_lm.klm
encoder.onnx 19332823 opset [14] producer pytorch 2.7.1
  initializer elements by dtype {'FLOAT': 4782208} total 4782208
  inputs [('trajectory_features', ['batch', 150, 6], 'FLOAT'), ('nearest_keys', ['batch', 150], 'INT64'), ('src_mask', ['batch', 150], 'BOOL')]
decoder.onnx 17240926 opset [14] producer pytorch 2.7.1
  initializer elements by dtype {'FLOAT': 4234270} total 4234270
  inputs [('memory', ['batch', 150, 256], 'FLOAT'), ('target_tokens', ['batch', 20], 'INT64'), ('src_mask', ['batch', 150], 'BOOL'), ('target_mask', ['batch', 20], 'BOOL')]
vocab lines 53765
cleverkeys encoder {'FLOAT16': 1509344, 'FLOAT': 10} total 1509354
```

Timing, last of four runs (the only one with a working FP16 conversion):

```
model ('fp32', 'encoder.onnx') 19332823 bytes
model ('fp16', 'encoder.onnx') 9849816 bytes
model ('fp32', 'decoder.onnx') 17240926 bytes
model ('fp16', 'decoder.onnx') 8885359 bytes
uptime: 10:50:30 up 12:12,  load average: 14.20, 11.91, 11.29
rounds 25, decoder steps per swipe 7; ms: encoder median | decoder-loop median | total median | total p90
indicswipe fp32 cpu t4              54.34 |    87.44 |   143.58 |   219.88
indicswipe fp32 cpu t1              71.22 |    99.81 |   171.17 |   192.74
indicswipe fp16 cpu t4              43.02 |   118.37 |   162.61 |   221.23
indicswipe fp16 cpu t1              91.65 |   141.70 |   232.56 |   262.49
cleverkeys encoder cpu t1            5.59 |     0.00 |     5.59 |     5.78
cleverkeys encoder cpu t4            2.23 |     0.00 |     2.23 |     3.40
cleverkeys encoder xnnpack t2        4.25 |     0.00 |     4.25 |    15.20
```

Total medians of the three earlier runs (FP32 and CleverKeys rows only), in ms:

| Configuration | run 1 | run 2 | run 3 |
|---|---:|---:|---:|
| indicswipe fp32 cpu t4 | 139.80 | 112.67 | 123.83 |
| indicswipe fp32 cpu t1 | 107.92 | 133.39 | 162.34 |
| cleverkeys encoder cpu t1 | 2.65 | 3.74 | 5.16 |
| cleverkeys encoder cpu t4 | 2.29 | 2.01 | 2.20 |
| cleverkeys encoder xnnpack t2 | 11.33 | 5.03 | 7.29 |

Summary statistics of the paper's Table 1:

```
n 22 22 top3 mean 83.48 min 74.0 max 97.3
latency mean 51.8 median 49.0 min 24.4 max 119.6 ratio 4.9
95% half-width at p=0.85, n=300: 4.0 pt
95% half-width at p=0.85, n=100: 7.0 pt
indic params 9016478 bytes fp32 36573749 fp16 18735175 ratio params 5.97
```

## 8. Limits of this review

- The timing ran on a loaded phone through Python onnxruntime, with random inputs and a fixed word
  length. It supports ratios of roughly 60 to 1 between their model and our encoder, and "FP16 was
  not faster here". It does not support any absolute latency, and it says nothing about the Android
  onnxruntime build, where half-precision kernels may differ.
- The FP16 file is my conversion (`onnxconverter-common` 1.16.0, with the exporter's internal
  `Cast` nodes retargeted to FLOAT16). The authors' FP16 export is not published, so their 51 ms
  was not tested.
- CleverKeys' side of the timing is the encoder only. The beam figure (46.9 ms) and the phone
  figures are quoted from earlier docs, not re-measured.
- No accuracy was measured. No IndicSwipe model was run on a real trace, and no CleverKeys decode
  was run on an Indic word.
- Only the Hindi archive was opened. The other 22 archives and the transliteration models were not.
- The human benchmark was searched for in the repository tree and with one web search. It may be
  published somewhere I did not look.
- The CleverKeys-ML repository is not in this checkout, so the digest's "historical" Conformer and
  RNN-T configurations were neither confirmed nor refuted; only what ships was checked.
- The eight-user reading of the pilot study is arithmetic on two percentages, not a stated fact.
- The xnnpack-against-CPU difference is three to four noisy runs on the dev phone. Treat it as a
  reason to measure (direction C), not as a finding.
