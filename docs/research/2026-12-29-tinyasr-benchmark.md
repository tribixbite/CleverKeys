# TinyASR (Telegram) investigated and benchmarked against the shipped voice engine (2026-12-29)

Subject: <https://huggingface.co/TelegramMessenger/TinyASR> and its runtime
<https://github.com/dkaraush/tinyasr>. Follow-up to
`docs/research/2026-10-28-stt-engine-deep-dive.md` (same clips, same WER code, same box), which
chose Moonshine v2 tiny-streaming for voice input.

## Summary

1. **What it is.** A dependency-free Rust speech recogniser (streaming Zipformer/"Zapformer"
   transducer, int4 weights kept packed in memory) with 38 model packs covering 75 languages at
   30–38 MiB each, plus Silero VAD, an end-of-turn head, punctuation and capitalisation, a spoken
   language identifier and a paragraph model. GPL-3.0-or-later for code and weights, with an
   app-store permission. CleverKeys is GPL-3.0, so the licence fits; the weights could ship as
   voice packs.
2. **English accuracy: level with Moonshine tiny on short clips, better on long dictation.** Live
   session, 1 thread: 13 / 12 / 58 errors on the 5 s / 15 s / long sets against 10 / 13 / 83 for
   the shipped engine run the same day. The second English pack (`en-ru-uk`) made 48 errors on the
   long set in batch mode. One word is 0.36 / 0.32 / 0.08 points, so the short sets do not separate
   the engines; the long set does.
3. **The default beam width dropped a clause.** With beam 3 or 4 (4 is the library default) one
   15 s clip lost its first 11 words in batch mode; beams 1, 2 and 8 kept them, and so did the live
   session. On these clips greedy decoding was never worse than beam 4 in batch mode.
4. **Cost.** Batch is fast: 0.06–0.09 of real time on one 3.5 GHz core under load, quicker than
   Moonshine's batch pass. A live session is the expensive part: it re-decodes the open sentence
   every 0.32 s and used 0.50–0.60 of a core (0.33–0.40 with `low_cpu`), against 0.21–0.36 for
   Moonshine's 1 s pseudo-stream on the same day. Memory is the clear win: 53 MB resident after
   load, 72–116 MB peak, in a 1.08 MB native library.
5. **Integration is real work.** The app has no native code of its own today. TinyASR needs a Rust
   build for three ABIs in `release.yml` and the F-Droid recipe, a JNI shim, and a new
   `stt/tinyasr/` engine. It brings its own VAD, segmentation and commit rule, which overlap
   `SpeechSegmenter` and `HypothesisStabilizer`.
6. **Recommendation.** Do not replace the English default on this evidence. TinyASR is the
   strongest candidate seen so far for **non-English voice packs** (Moonshine publishes seven
   non-English streaming models; TinyASR covers 75 languages with punctuation) and for low-memory
   devices. The next step, if the maintainer wants it, is a phone spike behind
   `SpeechEngineFactory` on a branch (§7). Nothing here was measured on a phone, through a
   microphone, in noise, or in any language but English.

Marking: **[U]** = not verified from a primary source or not measured here. Every other figure
was read from the sources named or printed by a run on 2026-12-29.

---

## 1. What was examined

| Item | Value |
| --- | --- |
| Hugging Face repo | `TelegramMessenger/TinyASR`, created 2026-12-17, last modified 2026-12-28, 1,248 likes; tags `int4`, `streaming`, `zipformer`, `zapformer` |
| Runtime repo | `dkaraush/tinyasr`, created 2026-11-09, 92 commits (2026-11-10 to 2026-12-28), 3,843 stars, 312 forks, 31 open issues and pull requests, no releases or tags |
| Commit measured | `8bdecc4d2bdd3eb53f3c7961372f8b102ea86dd0` ("license exception for app stores"); library version 10 |
| Licence | GPL-3.0-or-later for the library, the int4 models and the float32 checkpoints; `LICENSE-EXCEPTION.md` adds a GPL §7 permission to distribute through app stores whose terms conflict with the GPL |
| Training data | "primarily" YODAS v3 (CC BY 3.0, Creative Commons YouTube audio) per the model card |
| Code | Rust 2024, **no dependencies**, 17,134 lines including the two C headers; `#![deny(unsafe_code)]` at the crate root with `unsafe` allowed in the SIMD kernels, the thread pool, the C API and the `no_std` runtime |
| SIMD | aarch64 (`i8mm`, `dotprod`, NEON), 32-bit ARM, x86_64, wasm32 — all three ABIs the APK ships have kernels |
| Reference integration | Telegram-Android: `TMessagesProj/jni/tinyasr_jni.c`, a Rust bundle built by `jni/prebuild/build_rust_bundle.sh`, Java under `org/telegram/ui/Dictation/` |

### 1.1 Models

38 ASR packs (`models/<langs>.tzf.gz`, 30–38 MiB gzipped), `tinylid.bin.gz` (spoken language
identification, 78 languages), `tinypar.tpar.gz` (paragraph breaks) and `silero_vad.onnx.gz`. A
recognition runs in exactly one language, named by the caller; the library never guesses, and
`tinylid` exists to pick one beforehand. Float32 checkpoints and training code (icefall-based,
with quantisation-aware training and the `.tzf` exporters) are published for all 40 models, so the
models can be fine-tuned.

Files used here:

| File | gzipped bytes | unpacked bytes | sha256 of the `.gz` |
| --- | --- | --- | --- |
| `en-es-it-pt.tzf` | 32,201,841 | 36,923,569 | `7f2dcfcf16abd076769291aff538afa48ae08697c1ec69b90c7b9896f28b2e20` |
| `en-ru-uk.tzf` | 33,400,935 | 38,257,705 | `5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53` |
| `silero_vad.onnx` | 1,936,861 | 2,204,103 | — |
| `tinypar.tpar` (not benchmarked) | 714,826 | 809,036 | — |
| `tinylid.bin` (not benchmarked) | 3,877,996 | 4,443,098 | — |

`en-es-it-pt` per its `config.json`: format TZF3, architecture `zipformer`, six encoder stacks
(dimensions 192/256/384/512/384/256, 2+2+3+3+3+2 layers), a 512-wide decoder and joiner, a
4,128-entry vocabulary (32 shared tokens plus 1,024 per language), streaming chunk 16 frames =
320 ms, left context 128 frames. The newer packs use the "Zapformer v10" recipe. The project's
benchmark page gives ~60M parameters.

### 1.2 How it recognises

- **`Session` (live audio).** A greedy streaming pass in 320 ms chunks gives text as the user
  speaks. The open sentence is re-decoded with full context and beam search at every pause and
  every 0.32 s of new audio; after each re-decode the next waits for twice the time the last one
  took, so re-decodes stay under about a third of real time (a quarter with `low_cpu`). Silero VAD
  marks speech; the model's end-of-turn head is asked 0.24 s into a pause whether the speaker has
  finished. Events: `Commit` (final words, never changed), `Partial` (open words plus a streaming
  tail), `Eou`, and `Replace` when the paragraph model is loaded.
- **`Transcription` (a finished recording).** Only the full-context pass, over pieces cut at
  pauses, at most 20 s each, with a sliding window of audio.
- Output is written text: capitals, punctuation, quotes, and digits for numbers. A sentence the
  end-of-turn head judges unfinished ends in "..." (seen in §3.3).
- Context biasing from free text or explicit phrases is built in
  (`set_context`, `set_context_phrases`).

### 1.3 What the project publishes about accuracy

From the model card (full-context pass, beam 4) for English: FLEURS 7.8 % WER, Common Voice 17
13.5 %. The project's benchmark page (`benchmark.html` in the repository) lists these English rows
for its own model and the on-device models it compares with:

| Dataset | tinyasr | MLKit | "Moonshine" | Whisper tiny | Whisper base | Whisper small | Parakeet TDT 0.6B v3 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| FLEURS | 7.77 | 11.62 | 12.04 | 14.15 | 11.67 | 6.69 | 4.85 |
| Common Voice 17 | 13.48 | 22.32 | 19.10 | 29.44 | 21.66 | 14.89 | 6.66 |
| AMI (IHM) | 27.70 | 38.87 | 26.88 | 33.66 | 29.31 | 35.82 | 18.26 |
| LibriSpeech (other) | 8.30 | 18.11 | 7.54 | 16.22 | 11.50 | 7.02 | 3.47 |
| VoxPopuli | 9.49 | 16.79 | 11.26 | 12.76 | 10.43 | 8.91 | 6.41 |

The page gives "Moonshine" as 27–61M parameters and ~120 MB without naming the variant, so that
column is not the 45 MB tiny-streaming pack CleverKeys ships **[U]**. These are the project's own
figures; none was reproduced here.

---

## 2. Method

| Item | Value |
| --- | --- |
| Box | The dev phone of the earlier study (SM-S938U1, Termux). Process affinity mask `0x33` = CPUs 0, 1, 4, 5, each `cpu_capacity` 765 and 3.53 GHz. **The two 4.47 GHz prime cores (6, 7) are outside the mask**, so nothing here ran on them. CPU features include `asimddp` and `i8mm` |
| Load | `uptime` load average 11.9–18.3 during the runs (other sessions), stamped per step in the queue logs. Absolute times are pessimistic; compare within this note |
| Build | `cargo build --release` (rustc 1.95.0, host `aarch64-linux-android`), thin LTO, `panic = "abort"` |
| Driver | `scripts/research/stt/tinyasr_bench/` (Rust): `file` mode times `Transcription`, `stream` mode drives `Session` in 100 ms pushes |
| Audio | The earlier study's LibriSpeech test-clean sets, unchanged: **5 s** = 21 clips, 280 words, 100.8 s; **15 s** = 7 clips, 308 words, 113.5 s; **long** = 10 joined clips of 31–72 s, 1,260 words, 470 s |
| WER | `asr_metrics.py`, basic normaliser (lower-case, punctuation stripped; no number or spelling folds), via `tinyasr_score.py` |
| Baselines | Same day, same clips: Moonshine v2 tiny-streaming through `moonshine_stream_ort.py` (`--tokens-per-s 6.5`, `--max-segment 20`, CPU EP, arena on, 1 and 2 threads) and the sherpa Zipformer 20M through `sherpa_zipformer_ort.py`. Moonshine reproduced the earlier study's error counts exactly (14, 11 batch; 83 on the long set) |
| Queue | `scripts/research/stt/tinyasr_run.sh`, one run at a time |

**Simulated real time.** The stream mode pushes audio as fast as the machine allows and models
arrival instead of sleeping: push *i* arrives at the end time of its audio, starts at
`max(arrival, previous done)` and ends after its measured compute time; its lag is done minus
arrival. This is valid because the session uses its clock only to time its own re-decodes, never to
compare against the audio position (`session.rs`, `gap = 2 × secs`).

**Retracted words** counts, at each display change, the words that were on screen (committed +
open + tail) and are no longer at the same position. It includes the streaming tail, which the
library marks as "newest, least sure"; committed words never change.

---

## 3. Results

### 3.1 Batch (`Transcription`, `en-es-it-pt`, language `en`)

Errors / WER, then the median time per clip. Total compute over audio in brackets.

| Config | 5 s (280 words) | 15 s (308 words) | long (1,260 words) |
| --- | --- | --- | --- |
| beam 4, 1 thread (default beam) | 14 · 5.00 % · 430 ms (0.085) | 22 · 7.14 % · 1,261 ms (0.067) | 65 · 5.16 % · 2,893 ms (0.064) |
| beam 1 (greedy), 1 thread | 14 · 5.00 % · 391 ms (0.081) | 12 · 3.90 % · 1,126 ms (0.064) | 57 · 4.52 % · 2,851 ms (0.062) |
| beam 4, 2 threads | 14 · 5.00 % · 308 ms (0.060) | 22 · 7.14 % · 764 ms (0.040) | 65 · 5.16 % · 2,204 ms (0.050) |
| beam 4, 4 threads | 14 · 5.00 % · 174 ms (0.047) | 22 · 7.14 % · 517 ms (0.040) | 65 · 5.16 % · 2,171 ms (0.050) |
| beam 4, 1 thread, `TINYASR_KERNEL=dot` | 14 · 5.00 % · 476 ms (0.094) | 23 · 7.47 % · 1,483 ms (0.077) | 63 · 5.00 % · 3,424 ms (0.075) |
| beam 4, 1 thread, `TINYASR_KERNEL=neon` | 14 · 5.00 % · 1,085 ms (0.206) | 23 · 7.47 % · 1,938 ms (0.143) | 65 · 5.16 % · 6,717 ms (0.182) |
| `en-ru-uk`, beam 4, 1 thread | 16 · 5.71 % · 433 ms (0.090) | 10 · 3.25 % · 1,201 ms (0.072) | 48 · 3.81 % · 3,515 ms (0.079) |

- Thread counts gave identical transcripts, as the header promises. The forced kernels did not:
  `dot` and `neon` each differ from `i8mm` by one or two words, so the integer paths are not
  bit-identical to each other.
- The `dot` row is what a CPU with dotprod but without `i8mm` runs (11–18 % slower here); the
  `neon` row is a CPU with neither (1.5–2.5× slower). Which test phones fall where was not checked
  **[U]**.
- More threads help short clips most. These cores were shared with other work, so the thread
  scaling is a lower bound.

### 3.2 Live (`Session`, 100 ms pushes, `en-es-it-pt` unless noted)

| Config | 5 s | 15 s | long | compute / audio | final text after stop, median / max |
| --- | --- | --- | --- | --- | --- |
| beam 4, 1 thread | 13 · 4.64 % | 12 · 3.90 % | 58 · 4.60 % | 0.50 / 0.60 / 0.55 | 573 / 850 ms · 1,418 / 2,394 ms · 734 / 1,812 ms |
| beam 4, 1 thread, `low_cpu` | 13 · 4.64 % | 12 · 3.90 % | 54 · 4.29 % | 0.33 / 0.40 / 0.36 | 491 / 863 ms · 994 / 1,560 ms · 709 / 1,295 ms |
| beam 1, 1 thread | 14 · 5.00 % | 12 · 3.90 % | 64 · 5.08 % | 0.44 / 0.56 / 0.53 | 463 / 929 ms · 1,291 / 2,110 ms · 939 / 1,948 ms |
| beam 4, 2 threads | 16 · 5.71 % | 12 · 3.90 % | 57 · 4.52 % | 0.42 / 0.54 / 0.43 | 398 / 748 ms · 1,128 / 1,657 ms · 525 / 1,335 ms |
| `en-ru-uk`, beam 4, 1 thread | 17 · 6.07 % | 10 · 3.25 % | 53 · 4.21 % | 0.50 / 0.60 / 0.58 | 514 / 856 ms · 1,465 / 2,070 ms · 893 / 2,136 ms |

Further figures for the default row (beam 4, 1 thread), 5 s / 15 s / long:

- First text on screen (simulated wall time, median): 0.96 / 0.88 / 1.33 s.
- Lag behind the audio: mean 51 / 115 / 123 ms; worst single push 400 / 1,272 / 1,697 ms.
- 95th-percentile push (median over clips): 168 / 315 / 281 ms; most pushes do no model work
  (median push 14.4 / 0.7 / 0.7 ms).
- Retracted words per reference word: 1.26 / 1.34 / 1.66.

Observations:

- **Live results depend on timing.** Re-decodes are spaced by how long the previous one took, so
  the same audio gives slightly different text at a different speed: 13 errors at 1 thread and 16
  at 2 threads on the 5 s set. Expect run-to-run differences of a few words on a phone.
- **`low_cpu` cost nothing in accuracy here** and cut compute by about a third. It runs mid-sentence
  refreshes greedily and keeps the beam for sentence ends.
- The live session did not drop the clause that batch beam 4 dropped (§3.3).
- The tail retracts heavily: more than one displayed word changes per word spoken. The app
  commits only what the engine marks stable, so this is about what the suggestion bar's pending
  text would look like, not about committed text.

### 3.3 The dropped clause

Clip `6930-75918-0014` (15 s set) begins "But continued Raoul, not interrupted by this movement of
his friend, heaven be praised…". Batch results by beam width, `en-es-it-pt`:

| Beam | First words written |
| --- | --- |
| 1 | "But continued Rao, not interrupted by this movement of his friend, heaven be praised…" |
| 2 | "But continued Row, not interrupted by this movement of his friend, heaven be praised…" |
| 3 | "Heaven be praised the French who are pronounced…" |
| 4 (default) | "Heaven be praised the French who are pronounced…" |
| 8 | "But, continued Rao, not interrupted by this movement of his friend, heaven be praised…" |

`en-ru-uk` at beam 4 kept the clause. The drop is 11 of the 22 errors in the beam-4 15 s batch
row; without it that row would be 11 errors, the same as Moonshine. The long set shows the same
signature (12 deletions at beam 4, 2 at beam 1), though which words were not traced. This is one
clip: enough to say beam 4 is not safely better than greedy on this model, not enough to rank beam
widths. Upstream has open reports in the same family (pull request #54 "preserve first word after
sentence cuts"; issue #48 and the Italian report it cites, zeros dropped from spoken amounts).

Other error types on these clips are ordinary: proper names ("Kaffar" → "Caffer", "Bragelonne" →
"Bragalon"), near-homophones ("wrist" → "risk", "left" → "laughed"), and American spelling
("practiced") counted as an error by the basic normaliser.

### 3.4 Same-day baselines

| Engine | 5 s | 15 s | long | time |
| --- | --- | --- | --- | --- |
| Moonshine tiny, batch, 1 thread | 14 · 5.00 % | 11 · 3.57 % | — | clip median 479 / 2,035 ms (0.103 / 0.136) |
| Moonshine tiny, batch, 2 threads | 14 · 5.00 % | 11 · 3.57 % | — | clip median 312 / 1,560 ms (0.071 / 0.105) |
| Moonshine tiny, 1 s pseudo-stream, 1 thread | 10 · 3.57 % | 13 · 4.22 % | 83 · 6.59 % | median pass 192 / 281 / 263 ms; compute / audio 0.21 / 0.34 / 0.36; worst pass on the long set 2,464 ms |
| Moonshine tiny, 1 s pseudo-stream, 2 threads | 10 · 3.57 % | 13 · 4.22 % | — | median pass 137 / 176 ms; compute / audio 0.15 / 0.23 |
| sherpa Zipformer 20M int8 (4 threads) | 16 · 5.71 % | 3 · 0.97 % | — | 26.8 / 25.3 ms per 0.32 s step (0.091 / 0.086) |

(erratum 2027-01-01) The features of the sherpa Zipformer 20M row were framed 5 ms early: the numpy
filterbank of `sherpa_zipformer_ort.py` started each frame 80 samples before Kaldi's. The figures
stand as measured with that mistake and were not re-run; what the right framing would give is not
known. Details: `docs/research/2026-12-29-tinyasr-ecosystem-and-new-models.md` section 16.

Moonshine small-streaming was not re-run; the earlier study measured it at 10 / 6 / 43 errors on
these sets (its §6.6).

### 3.5 Memory, load time, binary size

- Resident memory of the benchmark process: 3.2 MB before load, **53.2–54.1 MB after load**, peak
  72–78 MB on the 5 s set, 90–109 MB on the 15 s set, 91–116 MB on the long set (the highest, 116
  MB, with 4 threads). The earlier study measured Moonshine tiny at 112 MB steady in a Python
  process with the arena off and more with it on; the two are not the same harness, so treat the
  gap as indicative.
- Model load: 400–550 ms from an unpacked `.tzf` on this box.
- The library as a shared object with its C API (`cargo rustc --features c-api --crate-type
  cdylib`, stripped): **1,083,272 bytes**, 39 exported functions, linked against `libc`, `libm`
  and `libdl` only. `libonnxruntime.so` in the APK is 17,908,496 bytes, but it stays either way:
  swipe typing needs it.

---

## 4. Against the shipped engine

| | Moonshine v2 tiny-streaming (shipped) | TinyASR `en-es-it-pt` |
| --- | --- | --- |
| Pack size | 45 MB, 8 files | 37 MB `.tzf` + 2.2 MB VAD (32 + 1.9 MB gzipped) |
| Languages in the pack | English | English, Spanish, Italian, Portuguese (one per recognition) |
| Languages available | English + 7 non-English streaming tiny models upstream | 75, in 38 packs |
| Licence | MIT weights and runtime | GPL-3.0-or-later weights and runtime |
| Runtime | ONNX Runtime already in the APK | New native library (Rust), 1.08 MB |
| Live errors, 5 s / 15 s / long | 10 / 13 / 83 | 13 / 12 / 58 (54 with `low_cpu`) |
| Live compute / audio, 1 thread | 0.21 / 0.34 / 0.36 at a 1 s cadence | 0.50 / 0.60 / 0.55 at a 0.32 s cadence; 0.33 / 0.40 / 0.36 with `low_cpu` |
| First text | 1.0 s of audio plus one pass (1 s chunks) | 0.9–1.3 s |
| Output | Lower-level text; the app adds its own policy | Capitals, punctuation, digits, "..." for a cut-off sentence |
| Segmentation | App: energy VAD, `SpeechSegmenter`, 20 s cap | Engine: Silero VAD, end-of-turn head, 20 s cap |
| Extras | — | Context biasing, language ID, paragraphs, word timestamps |

Two things the table does not show. First, TinyASR's long-set advantage is on joined read speech
with 0.3 s gaps, where its own pause handling and full-context re-decode help; real dictation
differs. Second, the Moonshine numbers come through a Python harness and TinyASR's through native
code, so the per-pass times favour TinyASR by the interpreter overhead, which the earlier study
did not quantify **[U]**.

---

## 5. Risks

- **Age and churn.** Seven weeks old, no tagged release, library version 10 and model format TZF7
  already. An integration would pin a commit and re-test on every bump.
- **`panic = "abort"` in an IME.** The crate aborts on panic, and a keyboard process that aborts
  takes typing down with it. Open upstream pull requests address panics reachable from input
  (#67 "Corrupt tensor shapes must error, not overflow-panic, in the loader", #68 "Clamp beam width
  to 256 so absurd values cannot abort the host"). Voice packs are user-chosen files, so a
  malformed `.tzf` is a realistic input. A JNI wrapper would need `catch_unwind` with unwinding
  enabled, or the engine in its own process.
- **Dropped words under the default beam** (§3.3) and dropped digits in amounts (upstream #48).
  Silent deletions are worse for dictation than visible substitutions.
- **Written-form output.** Digits and punctuation arrive from the model. `VoiceTextPolicy`, the
  spacing rules and the terminal/append-only paths were built around Moonshine's output and would
  need review.
- **Timing-dependent results** (§3.2) make exact-text device tests flaky by construction.
- **Build surface.** First project-owned native code: Rust toolchain in `release.yml` and in the
  F-Droid recipe, three ABIs, reproducibility of the `.so`.
- **Training data.** YODAS is YouTube speech; quality on a phone microphone at arm's length, in
  noise, was not measured here.

---

## 6. Integration cost in this codebase

Fits the modularity contract of `docs/specs/voice-input.md`:

- `stt/tinyasr/TinyAsrEngine.kt` implementing `SpeechEngineFactory`, one line in
  `SpeechEngineRegistry.DEFAULT_FACTORIES`, and a pack whose manifest names a new `engine.id`.
  `SttArchitectureDriftTest` already enforces the boundary.
- Pack: one `.tzf` (36.9 MB) and `silero_vad.onnx` (2.2 MB) fit the limits as coded (128 MiB per
  file, 256 MiB total). The manifest's `languages` array already allows several; the engine would
  need the keyboard's current language to choose one of them, which the contract does not pass
  today.
- Event mapping: `Commit` words → `stableWordCount`; `Partial` open + tail → the pending tail;
  `finish` → `isFinal`.
- Overlap to resolve: the engine segments and commits by itself. Either it declares a very long
  `maxSegmentSeconds` and the app lets it run, or the app keeps cutting and loses the end-of-turn
  head's context. `HypothesisStabilizer`'s two-pass agreement is redundant with `Commit`.
- New: a JNI shim over the C API (39 exported functions across `tinyasr.h` and `tinylid.h`; Telegram-Android's
  `tinyasr_jni.c` is the reference, under that project's own licence), the Rust build, and
  `proguard`/packaging entries for the `.so`.
- Free upgrades once integrated: context biasing from the user dictionary (listed under Future
  Enhancements in the voice spec), spoken language identification for multilingual users.

---

## 7. Recommendation and next step

> Follow-up the same day: `2026-12-29-tinyasr-ecosystem-and-new-models.md`. ONNX exports of
> TinyASR now exist, and a new English model (Peel Listen 1) made fewer errors on these clips
> than any engine in this note. Read its section 6 before starting the spike below.

Keep Moonshine v2 tiny-streaming as the English default. On these clips TinyASR is not more
accurate on short dictation, costs more CPU live, and adds a native build.

Treat TinyASR as the candidate for two gaps the current engine does not fill:

1. **Languages.** The voice spec's open question 3 lists seven Moonshine languages. TinyASR has
   packs for 75, several languages per pack, with punctuation. This is where it has no competitor
   among the engines measured so far.
2. **Memory and long dictation.** 53 MB resident and 58 against 83 errors on the long set.

If the maintainer wants to pursue it, the smallest useful spike is: build `libtinyasr.so` for
arm64, wrap it behind `SpeechEngineFactory` on a branch, run `VoiceEngineDeviceBenchmark` on a
Saga and the Pixel with the same clips, and dictate through a real microphone in English and one
non-English language a tester speaks. Use `low_cpu` and compare beam 1 against beam 4 there. That
spike answers the three things this note cannot: phone latency on real cores, behaviour through a
microphone, and non-English quality.

---

## 8. What this did not do

- No phone, no microphone, no noise, no battery or thermal measurement.
- English only. Spanish, Italian and Portuguese in the same pack, and every other pack, are
  untested here.
- `tinylid`, `tinypar` and context biasing were read, not run.
- No Android build: the library was built for `aarch64-linux-android` on Termux and run as a
  command-line process, not inside an APK. 32-bit ARM and x86_64 were not built.
- No quiet-box timings (load average 11.9–18.3) and none on the prime cores.
- 38 clips. One beam-width failure was found and explained on one clip; its frequency is unknown.
- The published FLEURS and Common Voice figures were not reproduced.

---

## 9. Reproduce

```bash
# 1. tinyasr and its models (the repository carries the models: 2.6 GB with history at depth 1)
git clone --depth 1 https://github.com/dkaraush/tinyasr.git $TINY/src/tinyasr
mkdir -p $TINY/models
for f in en-es-it-pt.tzf en-ru-uk.tzf silero_vad.onnx; do
  gzip -dc $TINY/src/tinyasr/models/$f.gz > $TINY/models/$f
done

# 2. the driver
ln -s $TINY/src/tinyasr scripts/research/stt/tinyasr_bench/tinyasr-src
CARGO_TARGET_DIR=$TINY/target cargo build --release \
    --manifest-path scripts/research/stt/tinyasr_bench/Cargo.toml

# 3. the queue ($STT = the 2026-10-28 study's scratch dir: audio/, ids5.txt, ids15.txt, models/)
STT=$STT TINY=$TINY BENCH=$TINY/target/release/tinyasr-bench scripts/research/stt/tinyasr_run.sh

# 4. scores
python3 scripts/research/stt/tinyasr_score.py --refs $TINY/lists/refs.json --show \
    $TINY/results/file_*.jsonl $TINY/results/stream_*.jsonl

# shared library size
cd $TINY/src/tinyasr && cargo rustc --release --features c-api --crate-type cdylib
```

Audio and the baseline models come from the earlier study
(`docs/research/2026-10-28-stt-engine-deep-dive.md` §8). Models, audio and result files live in
the session scratch directory, not in git.

## Sources

- Model card, file list and `checkpoints/README.md`, `train/README.md`, `train/recipes/*.json`,
  `checkpoints/float32/en-es-it-pt/config.json`: <https://huggingface.co/TelegramMessenger/TinyASR>
  (read 2026-12-29).
- Runtime source at commit `8bdecc4d`: `include/tinyasr.h`, `src/lib.rs`, `src/session.rs`,
  `src/file.rs`, `src/kernels.rs`, `Cargo.toml`, `LICENSE-EXCEPTION.md`, `benchmark.html`:
  <https://github.com/dkaraush/tinyasr>.
- Repository metadata, issues and pull requests through the GitHub API (2026-12-29).
- Telegram-Android file paths through GitHub code search (2026-12-29); the files themselves were
  not read.
