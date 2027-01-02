# TinyASR ports, derivatives and quantisations, and the speech models released since the October study (2026-12-29)

Follow-up to `2026-12-29-tinyasr-benchmark.md` (same day, same branch). That note measured
Telegram's TinyASR through its own Rust runtime. This one answers: who has ported or re-packaged
it, in which formats and precisions, which forks carry real changes, and which other on-device
speech models have appeared since `2026-10-28-stt-engine-deep-dive.md`.

Status: survey of GitHub and Hugging Face as they stood on 2026-12-29, plus one benchmark run on
the dev phone. No app code changed. Counts below are from API responses on that day and will
drift.

A second round the same day is in section 9: Peel with its published beam of 4 in its published
runtime (sherpa-onnx), the other TinyASR exports and precisions (INT8, FP32, two sherpa-onnx
exports), the arena-off memory figures, and a run on a Pixel 8 Pro. Where section 9 corrects an
earlier statement, the earlier text says so.

A third round the same day is in section 10: four sets of ordinary speech (podcasts, YouTube,
meetings, earnings calls) and all sets re-recorded through a Pixel 8 Pro's loudspeaker and
microphone, for the shipped Moonshine engine, TinyASR (two runtimes) and Peel. Section 11 is a
spike on live text from an offline model.
Section 12 is a survey of other engines and of options for languages other than English; nothing
in it was run.

## Summary

- **Live-text spike (section 11), the short version.** Re-decoding the open sentence every
  second turns Peel into a live engine at a cost of 28 extra errors in 3,869 words (429 against
  880 for the shipped engine's streaming mode on the same recordings), with fewer retracted
  words than Moonshine and the same delay to first text. It costs 2.2–2.6 times Moonshine's
  compute, and one pass takes about 55–75 ms per second of open sentence on a Pixel 8 Pro's
  fastest core, so the open sentence must be capped at about 10 s.

- **Third round (section 10), the short version.** On ordinary speech every engine is two to
  seven times worse than on LibriSpeech. Over four new sets (3,869 words) Peel made 366–375
  errors, TinyASR 502–557, the shipped Moonshine tiny 641. Re-recorded through a phone's
  loudspeaker and microphone the counts were 385–399, 554–614 and 826: the microphone costs Peel
  about 5 %, TinyASR about 10 % and Moonshine 29 %. Many of TinyASR's errors are dropped false
  starts and repeated words, which verbatim references count against it.

- **Second round (section 9), the short version.** Beam 4 did not lower Peel's error count on
  any set (ten pairs of runs: nine equal, one a word worse with the beam); it only cost time. sherpa-onnx documents
  greedy as the only decoder for TinyASR, and onnx-asr has no other. The INT8 exports of TinyASR
  are about 1.5× faster than INT4 under ONNX Runtime for one more error per set. On a quiet
  Pixel 8 Pro the Rust runtime was the fastest engine by a wide margin (177 ms median on 5 s
  clips against 276 ms for Peel 71 MB) and used a third of the memory, which reverses the speed
  order seen on the loaded dev phone.

- **TinyASR now runs on ONNX Runtime.** sherpa-onnx (its maintainer) and onnx-asr both published
  ONNX exports of TinyASR between 2026-12-26 and 2026-12-29, in FP32, FP16, INT8 and INT4. The
  app already ships ONNX Runtime, so a TinyASR voice pack no longer strictly needs the Rust
  library and a JNI bridge. Both ports are **offline and greedy only**: no live session, no
  end-of-turn head, no beam.
- **Measured here, the INT4 ONNX export gives the same accuracy as the Rust runtime's greedy
  decode** (14 and 10 errors against 14 and 12 on the 5 s and 15 s sets) at about 1.2–1.3× its
  time per clip, with a 40 s input limit and a much larger memory peak under default ORT
  settings.
- **A new English model beat everything measured so far on these clips.** Peel Listen 1
  (Apache-2.0, Zipformer transducer, ONNX, 46 MB and 71 MB versions, published 2026-12-28) made
  8 / 4 / 33 errors (46 MB) and 7 / 3 / 29 (71 MB) on the 5 s / 15 s / long sets, against
  14 / 12 / 57 for TinyASR greedy and 14 / 11 batch, 10 / 13 / 83 live for the shipped Moonshine
  tiny. It writes punctuation and capitals. It is English-only and offline (not streaming), and
  its training data includes LibriSpeech, the corpus these clips come from, so the margin here
  overstates what to expect elsewhere.
- **Several open-source Android keyboards already ship TinyASR** (eight found). The one inspected
  uses the Rust library and JNI; it (MIT app, GPLv3 when built with TinyASR) builds it reproducibly for arm64 with a
  16 KB page-size check; that is a worked example of the integration this project would need.
- **Upstream filed a live-session bug on 2026-12-29 that matters for a keyboard**: on a slow
  device the open sentence can grow without limit (issue 72).
- Other new small models (Earlybird, miskal-en, Phonon Nano, VoxNexus) were read, not run. Two
  are ruled out by licence; two need a runtime this project does not have.

Recommendation is unchanged for the English default, and changed in one place: before any
TinyASR spike through Rust and JNI, measure the ONNX route and Peel Listen 1 on a phone, because
both fit the existing voice-pack and ONNX Runtime path with no new native code.

---

## 1. Upstream state

| | 2026-12-29 morning (first note) | 2026-12-29 at this survey |
|---|---|---|
| GitHub stars / forks (`dkaraush/tinyasr`) | 3,843 / 312 | 4,253 / 344 |
| Open issues and pull requests | 31 | 36 |
| Hugging Face likes | 1,248 | 1,357 |
| Head commit | `8bdecc4d2` | `8bdecc4d2` (unchanged) |

New upstream items since the first note that bear on a keyboard:

- **Issue 72** (open, 2026-12-29): a live `Session` on a device that decodes slowly lets the open
  region grow without limit, because the wait before the next full re-decode is set from the
  time the last one took. The reporter's run reached a 138.6 s region and 1.17 GB peak memory
  after five minutes of continuous speech with the clock slowed four times. Speech with clear
  pauses was much less affected. The first note's live runs here stayed far from this (compute
  0.50–0.60 of audio), but a mid-range phone under thermal throttling is the case it describes.
- **Issue 38** (closed): a user's file-mode figures on a Snapdragon 680 phone (4× Cortex-A73,
  NEON only): real-time factor 0.099 on English with 4 threads and beam 4, about 180 MB after
  transcription. A third party's numbers, not verified here.
- Pull request 68 (beam width clamp) merged; pull requests 54 and 67 from the first note are
  still open.
- Several issues on 2026-12-27/28 asked for a commercial or closed-source licence for the weights;
  the owner's answer in issue 38 is that there are no exceptions and that redistributed models
  stay GPL. This does not affect CleverKeys (GPL-3.0).

## 2. Ports to other runtimes

| Port | Runtime | Precisions | Streaming | Notes |
|---|---|---|---|---|
| `csukuangfj/sherpa-onnx-tiny-asr-*` (Hugging Face, 32 repositories on 2026-12-29: 16 language groups, FP32 and INT8 each) | sherpa-onnx, ONNX Runtime | FP32, INT8 | No | By sherpa-onnx's maintainer. Runtime support merged in sherpa-onnx pull requests 4611 and 4641 (2026-12-26 and 12-28), after v2.0.4, so no tagged release has it yet. One repository per language and precision. English INT8 package: 65.9 MB. INT4 export is an open "help wanted" task (issue 4637). |
| `istupakov/tinyasr-onnx` | onnx-asr (Python, ONNX Runtime) | FP32, FP16, INT8, INT4 | No | Three packs only: `en-ru-uk`, `en-es-it-pt`, `fr-de`. INT4 `en-es-it-pt` is 44.9 MiB by its card. Needs onnx-asr 0.14.0, unreleased on 2026-12-29 (PyPI has 0.13.0). 40 s input limit. |
| `chaikas/tinyasr-winzap` | ONNX | INT4 | Not checked | Three other packs (`pl-cs-sk`, `id-ms`, `nl-sv-no-da-is-af`) plus the language identifier as INT8 ONNX. |
| `geobasinas/tinyasr-en-onnx`, `-el-onnx`; `JustACluelessKidAtSchool/TinyASR-en-sherpa-onnx` | ONNX | FP32; INT8 | No | Individual exports from 2026-12-17 and 12-26; superseded by the two above. |
| `amx-community/TinyASR-GGUF` | audio.cpp (GGUF) | F32, F16, Q8, Q4 | Not checked | 4,889 downloads, the most used derivative. `en-ru-uk` Q4: 42.7 MB. |
| `gguf-org/cantonese-tinyasr-gguf` | GGUF | F32, F16 | Not checked | Cantonese pack only. |
| `AMAImediacom/TinyASR-MLX-fp16` | Apple MLX | FP16 | Not checked | All packs; Apple silicon only. |
| `bitsbyteslab/TinyASR-CoreML` | Core ML | FP16, 8-bit weights | Yes, by its tags | `zh` and `en-ru-uk`; Apple only. No licence field on the card. |
| `pfrankov/tinyasr-gpu` (GitHub) | WebGPU, WASM, CUDA, Metal | — | Not checked | GPU batch transcription. |
| `yshalsager/tinyasr-python`, `e-is/capacitor-tinyasr`, `mirzawho/flutter_tinyasr`, `AI4ROS/tinyasr_ros`, `mamadsaeed/Telegram.TinyASR.Net` | bindings over the Rust library | upstream INT4 | As upstream | Python, Capacitor, Flutter, ROS 2, .NET. |

Every port that states a licence keeps GPL-3.0. The Rust runtime remains the only one found
with the live session (partials, end-of-turn commits, context biasing) and the upstream `.tzf`
INT4 files of 30–38 MiB.

On size: the upstream INT4 pack for `en-es-it-pt` is 36.9 MB unpacked and is kept packed in
memory. The ONNX INT4 export is 44.9 MiB, INT8 65.9–69.8 MB. All fit the voice-pack manifest
limit (128 MiB per file).

## 3. Forks, fine-tunes and re-trained models

- **Forks.** 344 forks. Of those pushed after their creation, 14 have commits ahead of upstream;
  the largest is `Artaherzadeh/TinyASR-for-Android` (15 ahead, 37 behind, 2 stars). No fork has
  more than 2 stars. Nothing found that supersedes upstream.
- **New language packs in upstream's format**, trained or fine-tuned by others:
  `Nukthean/TinyASR-Khmer` (English and Khmer, `.tzf` plus FP32 weights),
  `Andreiavadanei/ro-romgleza-v1` (Romanian with English code-switching),
  `inspirebek/tinyasr-uz-c99` (Uzbek), `asgharhosseini/tinyasr-fa-v1` (Persian). Not run.
- **Distillation.** `mmalicki/tinyasr-en500-split-kd`: small recurrent students distilled from
  TinyASR; research checkpoints, no licence stated.
- **Architecture upstream of TinyASR.** `pkufool/zapformer-preview-*` (2026-11-25, Apache-2.0,
  Chinese and English): previews of the Zapformer from the Zipformer authors, which the newer
  TinyASR packs use. sherpa-onnx added Zapformer support in pull request 4332.
- 42 Hugging Face models declare TinyASR as their base model; 311 GitHub repositories match
  "tinyasr".

### Android keyboards and apps built on it

| Project | Licence | What it is | Integration |
|---|---|---|---|
| `rustemar/voice-keyboard` (49 stars, v2.1.0 on 2026-12-29, 18.9 MB APK) | MIT; GPLv3 when built with TinyASR | Voice keyboard with gesture typing; also runs Whisper, GigaAM, Parakeet, Cohere Transcribe 2 Nano | Rust static library plus a C++ JNI bridge, arm64 and x86_64, sources pinned by SHA-256, 16 KB page alignment checked in the build script |
| `DezFix/Zefir` | GPL-3.0 | HeliBoard-family keyboard with TinyASR voice typing, no internet permission | Not inspected beyond the file list |
| `AlphaMiro9/Volla-Speech` | GPL-3.0 | Voice keyboard, `RecognizerIntent` and system recogniser | Kotlin with a Rust core |
| `ampl0/goftar`, `yaroslav-khomyak/tinyasr-keyboard`, `TNTinMinecraft/TgType`, `mahyar1w/sttKeyboard`, `kimcom2026-create/tinyASR-Keyboard` | GPL-3.0 | Persian/English or English/Ukrainian/Russian voice keyboards | Not inspected |

`voice-keyboard` puts TinyASR last among its non-Whisper models for English, German, Spanish,
Portuguese, French and Polish, and second for Italian, Greek, Russian, Japanese, Korean,
Chinese, Arabic and Belarusian (second of two for the last five). That is one developer's ordering, not a measurement, but it
matches the first note's conclusion: TinyASR's value is language coverage.

## 4. Models released since 2026-10-28

Selection: Hugging Face models tagged automatic-speech-recognition, created on or after
2026-10-28, sorted by likes, kept if they could plausibly run on a phone or change the
comparison. Figures in the "Published" column are the authors' own.

| Model | Released | Licence | Size | Languages | Runtime | Published accuracy | Verdict for CleverKeys |
|---|---|---|---|---|---|---|---|
| **Peel Listen 1** (`BananaPeelLabs/peel-listen-1`) | 2026-12-28 | Apache-2.0 | 46 MB (4-bit) / 71 MB (8-bit), 65 M parameters | English | ONNX (sherpa-onnx Zipformer transducer), offline | 6.83 % / 6.49 % mean on 7 Open ASR sets, beam 4 | **Measured below.** Fits the ONNX Runtime path. Not streaming. One day old. |
| SpeedASR-v1-65M (`SpeedAudio261119`) | 2026-11-19 | Apache-2.0 | 263 MB FP32 ONNX | English | ONNX, offline | 6.90 % on the same sets (Peel's card) | Peel's base model. Training data unpublished. Not run. |
| Earlybird-29M | 2026-11-07 | MIT | 16.8 MB (4-bit) | English | PyTorch, custom 4-bit loader | 12.6 % mean on 8 Open ASR sets; median word shown 90 ms before it ends | Fine-tuned from Moonshine tiny, the shipped model's family. No ONNX export. 1.3 rewrites per word on audiobooks by its own card, which the app's `HypothesisStabilizer` would have to absorb. Worth a look if an ONNX export appears. |
| miskal-en (Freya STT Nano) | 2026-12-15 | Apache-2.0 | 5.9 MB, 7.7 MB with language model | English | Own Rust engine | 11.34 % / 10.67 % mean on 7 Open ASR sets | Smallest by far, 14–37 MB peak memory on x86 by its card. No punctuation or capitals, numbers as words, offline. Needs its own native runtime, the same cost as TinyASR's. |
| Phonon Nano | 2026-12-10 | Fermion Community Licence 1.1 (revenue and funding limits) | 8.4 MB | English | Own SDK; pip package is Apple-only | 14.59 % mean on 7 Open ASR sets | Licence is not GPL-compatible. Ruled out. |
| VoxNexus-ASR-en-24M | 2026-11-27 | "voxnexus-asr-community-1.0", gated | 26–30 MB INT8 | English | ONNX and MNN, streaming Zipformer | 8.03 % on Peel's table (98 MB version) | Gated, custom licence, card not readable without an account. Ruled out unless the licence is read and cleared. |
| Cohere Transcribe 2 Nano | 2026-12-04 | Apache-2.0 | 912 MB safetensors, 450 M parameters | 14 | Transformers; community ONNX and INT8 LiteRT (English) | Leads open models under 1 B parameters by its card | Too large for a voice pack (256 MiB total). `voice-keyboard` ships it on phones. No native streaming. |
| GigaAM-v4, GigaAM-Multilingual-v2 (`ai-sage`) | 2026-11-26 | MIT | 486 MB / 1.57 GB safetensors | Russian and English / 14+ | Transformers; sherpa-onnx export exists | — | Strong for Russian by reputation; too large as published. Not examined further. |
| Kirinki-110M | 2026-12-18 | CC-BY-4.0 and Apache-2.0 | 172 MB INT8 encoder | English | ONNX, Core ML | — | A Parakeet-110M derivative; over the per-file pack limit. |
| Cohere Transcribe 2, SOV-Transcribe-1, fluid-speech-pro, dots.scribe-mini, Audar-ASR-V2-Edge | Nov–Dec 2026 | various | 1.8–51 GB | various | server or desktop | — | Out of scope for a phone keyboard. |

Nothing new from Moonshine since the October study: no new model repositories, and the library's
last release is v0.1.6 (2026-11-06).

Peel's card includes a row for TinyASR: 14.72 % mean on the seven sets against 6.83 % for its
46 MB version. That is Peel's authors measuring a competitor, on spontaneous and noisy speech
that this project's clips do not cover.

## 5. Benchmark of the ONNX route

### 5.1 Method

Same clips, references, scorer and normaliser as the first note (5 s: 21 clips, 280 words;
15 s: 7 clips, 308 words; long: 10 clips, 1,260 words; LibriSpeech test-clean). Dev phone,
Termux, Python 3.13, ONNX Runtime 1.26.0, CPU provider, one intra-op thread, arena on (ORT
default), fastest of two runs per clip, process confined to the 3.5 GHz cores as before. Load
average 12.8–15.7 during the run.

Driver: `scripts/research/stt/onnx_port_bench.py`, which uses onnx-asr at commit `306c9db` for
feature extraction and greedy transducer decoding and writes the JSONL that `tinyasr_score.py`
reads.

- TinyASR: `istupakov/tinyasr-onnx`, `en-es-it-pt`, INT4, language `en`.
- Peel Listen 1: the published `46mb` and `71mb` files, loaded as a Kaldi/icefall transducer.
  Two adaptations: the decoder takes three previous tokens (onnx-asr assumes two), and the
  model's inline marks (`<cap>`, `<.>` and so on) are applied with the rule from its
  `peel_listen.py`. Long clips are cut at the quietest point between 15 s and 25 s, also its
  own rule. Number-to-digit rewriting from that script was not applied.
- Reference in the same session: the Rust runtime, `Transcription`, beam 1, one thread.

### 5.2 Results

Errors · WER · median time per clip in ms (compute ÷ audio):

| Engine, 1 thread, batch | 5 s set | 15 s set | long set |
|---|---|---|---|
| TinyASR, Rust runtime, beam 1 (this session) | 14 · 5.00 % · 414 (0.085) | 12 · 3.90 % · 1,335 (0.068) | 57 · 4.52 % · 3,024 (0.079) |
| TinyASR, ONNX INT4, greedy | 14 · 5.00 % · 514 (0.111) | 10 · 3.25 % · 1,706 (0.117) | failed: 40 s input limit |
| Peel Listen 1, 46 MB, greedy | 8 · 2.86 % · 537 (0.112) | 4 · 1.30 % · 1,703 (0.113) | 33 · 2.62 % · 4,709 (0.116) |
| Peel Listen 1, 71 MB, greedy | 7 · 2.50 % · 306 (0.064) | 3 · 0.97 % · 794 (0.055) | 29 · 2.30 % · 2,644 (0.066) |
| Moonshine tiny, batch (first note, same day, load 11.9–18.3) | 14 · 479 (0.103) | 11 · 2,035 (0.136) | — |
| Moonshine tiny, 1 s pseudo-stream (first note) | 10 | 13 | 83 |

Memory and load (resident, MB; the Python interpreter with ONNX Runtime imported is 44–46 MB
before any model loads):

| Engine | Load time | After load | Peak, 5 s set | Peak, 15 s set | Peak, long set |
|---|---|---|---|---|---|
| TinyASR, Rust runtime | 454–533 ms | 53.4 | 72.7 | 90.3 | 101.6 |
| TinyASR, ONNX INT4 | 6.7–6.9 s | 158.6–158.8 | 255.7 | 557.4 | — |
| Peel Listen 1, 46 MB | 1.0–1.1 s | 144.4–145.0 | 241.7 | 550.2 | 584.1 |
| Peel Listen 1, 71 MB | 1.1–1.2 s | 163.9–164.5 | 261.1 | 569.5 | 607.3 |

### 5.3 Reading the results

- **The ONNX export is faithful.** INT4 on ONNX Runtime made the same number of errors as the
  Rust runtime's greedy decode on the 5 s set and two fewer on the 15 s set. Different
  quantisation and feature code, so word-for-word identity was not expected or checked.
- **It is slower than the Rust runtime and loads much more slowly**: 1.24× and 1.28× the median
  time per clip, and 6.7–6.9 s to load against about 0.5 s. The load time is Python ORT opening
  an INT4 graph; whether the app's ORT 1.21.1 handles the INT4 operators at all was not checked.
- **The memory peaks are an ORT arena effect, not the models' needs.** 550–600 MB on 15 s clips
  is the pattern the voice-engine skill records for ORT with the arena on. Peel ships a
  `low-memory.cfg` that turns the arena and memory patterns off and reports 191–199 MB above a
  bare Python process for a 10 s clip. The Rust runtime's 73–102 MB remains far lower, and
  that difference is real: it keeps INT4 weights packed, ORT expands them.
- **Peel Listen 1 is the most accurate engine measured on these clips, by a wide margin**:
  half of TinyASR's errors or fewer on the short sets, and on the long set 29–33 errors against
  57 for TinyASR and 83 for live Moonshine. The
  71 MB version is also the fastest batch engine here on one thread, and faster than its own
  46 MB version, as its card says.
- **Three reasons not to take that margin at face value.** Its training data includes
  LibriSpeech (training split) and Libriheavy, so read audiobook speech is its home ground.
  It is offline: a keyboard would re-run it over the growing sentence the way the app's
  pseudo-stream does today, and that cost was not measured. And it was published one day
  before this note, with 51 likes and 33 downloads; nobody else has reproduced its figures.
- Decoding was greedy for Peel; its card uses a beam of 4. Section 9 ran the beam: the error
  counts did not change, so "a floor" (this bullet's earlier wording) was wrong.

## 6. What this changes

1. **The integration-cost argument in the first note is weaker.** That note counted "a first
   project-owned native build (Rust for three ABIs, JNI shim, F-Droid recipe)" against TinyASR.
   An ONNX export removes that for batch use. What it does not give is the live session, and
   the app's own pseudo-streaming over an offline model is exactly what TinyASR's design
   replaces. So the ONNX route is a cheap way to test non-English quality on a phone, not
   obviously the final form.
2. **Peel Listen 1 is a new candidate for English**, through the path the app already has
   (ONNX Runtime, voice pack under the size limit, Apache-2.0 weights). It needs: a Kaldi fbank
   front end in Kotlin (80 bins, the app has none today), a transducer greedy loop, the
   five-token mark rule, and the same re-decode cadence the Moonshine engine uses. It should
   be judged on speech that is not audiobooks before anyone relies on the numbers above.
3. **TinyASR through Rust remains the only option found for live multi-language dictation**
   with punctuation, and issue 72 is a reason to wait for upstream to bound the open region
   before putting its live session in a keyboard.

Suggested order if the maintainer wants to continue, cheapest first:

1. Phone run of Peel Listen 1 (71 MB) and the TinyASR ONNX export under the app's ORT 1.21.1
   with the arena setting the app uses, on recorded microphone speech rather than LibriSpeech.
   This needs no Rust and no APK change beyond a test harness.
2. If Peel holds up: a `stt/` engine for offline Zipformer transducers, which would serve Peel
   and every TinyASR ONNX pack alike.
3. The Rust/JNI spike from the first note only if the live session proves necessary.

## 7. What this did not do

- No phone, microphone, noise or battery measurement; LibriSpeech test-clean only, English only.
- The ONNX ports ran under Python ONNX Runtime 1.26.0, not the app's 1.21.1, and with the arena
  on. Memory figures are therefore not what the app would see.
- TinyASR through onnx-asr on the long set was not run: that export rejects input over 40 s, and
  no cutting was added for it. (sherpa-onnx's export has no such limit; section 9 ran it.)
- Peel's digit rewriting was left off. (Its beam of 4 and sherpa-onnx's own exports and runtime,
  both missing from the first round, are in section 9.)
- The GGUF, MLX, Core ML and GPU ports, every fork, the third-party language packs, Earlybird,
  miskal-en, SpeedASR and the Android keyboards were read, not run.
- Hugging Face search was by name, base-model tag and likes; a model with no tag, few likes and
  an unrelated name would be missed. GitHub fork divergence was checked only for forks pushed
  after creation and only on their `main` branch.
- VoxNexus's card is gated and was not read.

## 8. Reproduce

```bash
# onnx-asr from source (TinyASR support is not in a release yet)
git clone https://github.com/istupakov/onnx-asr && git -C onnx-asr checkout 306c9db
# its Mel filterbank file is a build product; take the 0.13.0 wheel's copy and add the two
# Kaldi banks the newer code asks for (computed with the checkout's preprocessors/fbanks.py:
# 257 bins, 20 Hz to Nyquist-400 for "kaldi_vosk", to Nyquist for "kaldi_full_band")
pip download --no-deps -d wheel onnx-asr==0.13.0
#   unzip onnx_asr/preprocessors/data/* into onnx-asr/src/onnx_asr/preprocessors/data/

# models
#   istupakov/tinyasr-onnx: en-es-it-pt/{config.json,tokens.json,*.int4.onnx}
#   BananaPeelLabs/peel-listen-1: 46mb/* and 71mb/*, each placed as <dir>/am/*.int8.onnx
#   plus <dir>/am/tokens.txt (onnx-asr looks one folder down)

export PYTHONPATH=onnx-asr/src
python3 scripts/research/stt/onnx_port_bench.py --kind tinyasr --model tiny-onnx --quant int4 \
    --threads 1 --list 5s.tsv --out onnx_tiny_int4_t1_5s.jsonl
python3 scripts/research/stt/onnx_port_bench.py --kind peel --model peel71 --quant int8 \
    --threads 1 --list 5s.tsv --out onnx_peel71_t1_5s.jsonl
python3 scripts/research/stt/tinyasr_score.py --refs refs.json onnx_*.jsonl
```

Clip lists and `refs.json` come from `scripts/research/stt/tinyasr_run.sh lists`.

## 9. Second round: decoder settings, other exports, sherpa-onnx, Pixel 8 Pro

Asked for after the first round: run Peel as published (beam 4), try the other exports and
precisions, and put the most promising on a Pixel 8.

### 9.1 Decoder settings, from the runtimes' own documentation and source

| Model and runtime | Decoders | Source |
|---|---|---|
| Peel Listen 1, sherpa-onnx | `modified_beam_search`, `max_active_paths=4`, plus `provider="cpu:low-memory.cfg"` (ORT arena and memory pattern off), `model_type="transducer"`, optional hotwords | its `config.json` and `peel_listen.py` |
| TinyASR, sherpa-onnx | greedy only. `modified_beam_search` makes recogniser creation fail ("TDT and TinyASR models require greedy_search") | `sherpa-onnx/c-api/docs/offline-asr.dox` and `offline-recognizer-transducer-impl.h` at master, pull request 4641 |
| TinyASR, onnx-asr | greedy only; `max_tokens_per_step: 3` in the export's `config.json`. No beam option exists in the source | `onnx_asr/models/tinyasr.py` at `306c9db` |
| TinyASR, Rust runtime | beam width is a parameter (1 = greedy); the first note measured 1 and 4 | upstream |

The sherpa-onnx nightly used here (asset dated 2026-12-29 00:27 UTC) predates the merge of
pull request 4641, so it has no such guard: it loaded the TinyASR exports as plain transducers
and accepted beam 4. Those rows are marked "not supported upstream" below.

### 9.2 What the Hugging Face base-model listings show

Read in the phone's browser and through the API on 2026-12-29.

- `base_model:quantized:BananaPeelLabs/peel-listen-1`: one model, `yankexe/peel-listen-1-mlx`
  (Apple MLX, 22 downloads). No fine-tunes. The only ONNX files are the two the authors
  publish; both are named `*.int8.onnx`, the 46 MB one with 4-bit weights. There is no FP32
  export of Peel.
- `base_model:quantized:TelegramMessenger/TinyASR`: 41 models (32 from sherpa-onnx's maintainer,
  now one repository per language and precision, e.g. `sherpa-onnx-tiny-asr-zipformer-en` and
  `-en-int8`). New since the first round: `infosave/TinyASR-cmf` (all 38 packs and the language
  identifier re-packed for `cortiq`, another Rust engine; 32–39 MB per pack; not run).
  Fine-tunes: `Andreiavadanei/ro-romgleza-v1` and `nokkela-ai/TinyASR`.

### 9.3 Method

Same clips and scorer as section 5. One thread throughout. New driver
`scripts/research/stt/sherpa_cli_bench.py` runs sherpa-onnx's own `sherpa-onnx-offline` program,
one process per decoded file, and takes the program's "Elapsed seconds" (decode only) as the
time; fastest of two runs. Peak memory is the process's peak resident size, so it includes the
model load. Peel's long clips are cut by its own rule and each piece decoded in its own process.

- **Dev phone**: sherpa-onnx nightly, Linux arm64 build, ONNX Runtime 1.32.0, run under
  glibc-runner. Load average 10.1–15.2 during the run. onnx-asr rows as in section 5 (Python
  ONNX Runtime 1.26.0).
- **Pixel 8 Pro** (Tensor G3, Android 17, on charge, load average 0.5–1.6, battery 23.6 °C at
  the start and 36.7 °C at the highest reading): over `adb shell` from `/data/local/tmp`, no
  app, no microphone. sherpa-onnx v2.0.4 Termux build (ONNX Runtime 1.28.2) with Termux's
  libc++ 30 beside it (the build needs a symbol libc++ 29 lacks), and the Rust `tinyasr-bench`
  binary built on the dev phone. Pinned with `taskset` to the fastest core (2.91 GHz) or to one
  2.37 GHz core. The kit was deleted from the phone afterwards.
- v2.0.4 has no TinyASR support, so the sherpa-onnx exports of TinyASR could not run on the
  Pixel; `JustACluelessKidAtSchool/TinyASR-en-sherpa-onnx` could, because it presents the
  English part of the `en-ru-uk` pack as a NeMo-style transducer that v2.0.4 already reads.

### 9.4 Results on the dev phone

Errors · median time per clip in ms. "b4" is `modified_beam_search` with four paths.

| Engine, 1 thread, batch | 5 s set | 15 s set | long set |
|---|---|---|---|
| Peel 71 MB, sherpa-onnx, greedy | 7 · 297 | 4 · 830 | 30 · 3,118 |
| Peel 71 MB, sherpa-onnx, b4 (as published) | 7 · 296 | 4 · 1,066 | 30 · 3,347 |
| Peel 46 MB, sherpa-onnx, greedy | 8 · 289 | 6 · 1,105 | 31 · 3,322 |
| Peel 46 MB, sherpa-onnx, b4 (as published) | 8 · 365 | 6 · 1,205 | 31 · 3,651 |
| TinyASR `zipformer-en-int8`, sherpa-onnx, greedy | 14 · 346 | 11 · 1,096 | 50 · 3,690 |
| same, b4 (not supported upstream) | 15 · 385 | 11 · 1,233 | 48 · 4,151 |
| TinyASR `zipformer-en` FP32, sherpa-onnx, greedy | 14 · 542 | 10 · 1,911 | 51 · 5,916 |
| same, b4 (not supported upstream) | 14 · 693 | 10 · 2,191 | 46 · 7,248 |
| TinyASR English from `en-ru-uk`, INT8 (JustACluelessKidAtSchool), greedy | 17 · 581 | 7 · 1,789 | 49 · 5,864 |
| same, b4 (not supported upstream) | 17 · 878 | 7 · 2,776 | 43 · 8,480 |
| TinyASR `en-es-it-pt` INT8, onnx-asr, greedy | 15 · 341 | 11 · 1,073 | 40 s limit |
| TinyASR `en-es-it-pt` FP32, onnx-asr, greedy | 14 · 581 | 10 · 1,808 | 40 s limit |
| TinyASR `en-es-it-pt` INT4, onnx-asr, greedy (section 5) | 14 · 514 | 10 · 1,706 | 40 s limit |
| TinyASR INT4, onnx-asr, arena off | 14 · 852 | 10 · 2,774 | — |
| TinyASR INT8, onnx-asr, arena off | 15 · 506 | 11 · 1,780 | — |
| TinyASR, Rust runtime, beam 1 (this round) | 14 · 420 | 12 · 1,259 | 57 · 3,309 |
| TinyASR, Rust runtime, beam 4, batch | 14 · 429 | 22 · 1,365 | 65 · 3,452 |

Load time and peak resident memory (MB) on the 5 s / 15 s / long sets:

| Engine | Load | Peak |
|---|---|---|
| Peel 71 MB, sherpa-onnx, arena off | 0.56–0.62 s | 182 / 316 / 334 |
| Peel 46 MB, sherpa-onnx, arena off | 0.56–0.62 s | 148 / 279 / 303 |
| TinyASR `zipformer-en-int8`, sherpa-onnx | 1.75–1.82 s | 199 / 376 / 1,428 |
| TinyASR `zipformer-en` FP32, sherpa-onnx | 1.75–2.02 s | 416 / 590 / 1,642 |
| TinyASR INT8 (JustACluelessKidAtSchool), sherpa-onnx | 1.17–1.21 s | 185 / 312 / 1,421 |
| TinyASR INT8, onnx-asr, arena on / off | 5.5–5.8 s | 288 / 582 on; 216 / 324 off |
| TinyASR FP32, onnx-asr, arena on | 7.3–8.2 s | 450 / 752 |
| TinyASR INT4, onnx-asr, arena off | 6.6 s | 181 / 289 |
| TinyASR, Rust runtime | 0.47–0.54 s | 73 / 91 / 102 |

### 9.5 Results on the Pixel 8 Pro

Errors · median time per clip in ms, fastest core unless stated.

| Engine, 1 thread, batch | 5 s set | 15 s set | long set | Load | Peak MB |
|---|---|---|---|---|---|
| TinyASR, Rust runtime, beam 1 | 14 · 177 | 12 · 538 | 57 · 1,475 | 0.26–0.27 s | 88 / 105 / 119 |
| TinyASR, Rust runtime, beam 4 | 14 · 183 | 22 · 564 | 65 · 1,523 | 0.26–0.28 s | 90 / 108 / 120 |
| Peel 71 MB, greedy | 7 · 276 | 3 · 1,053 | 30 · 3,319 | 0.82–0.86 s | 212 / 319 / 327 |
| Peel 71 MB, b4 (as published) | 7 · 296 | 3 · 1,118 | 30 · 3,584 | 0.83–0.86 s | 211 / 319 / 328 |
| Peel 46 MB, greedy | 8 · 281 | 5 · 1,054 | 31 · 3,403 | 0.79–0.84 s | 193 / 300 / 308 |
| Peel 46 MB, b4 (as published) | 8 · 295 | 6 · 1,126 | 31 · 3,515 | 0.78–0.85 s | 192 / 300 / 308 |
| TinyASR English INT8 (JustACluelessKidAtSchool), sherpa-onnx 2.0.4, greedy | 17 · 388 | 8 · 1,182 | 48 · 3,726 | 3.1–3.2 s | 229 / 358 / 1,467 |
| Peel 71 MB, b4, one 2.37 GHz core | 7 · 551 | 3 · 2,082 | 30 · 6,011 | 1.3 s | 212 / 319 / 327 |
| TinyASR, Rust runtime, beam 4, one 2.37 GHz core | 14 · 368 | 22 · 1,092 | 65 · 2,914 | 0.41–0.44 s | 90 / 108 / 120 |

### 9.6 Reading the second round

- **Beam 4 bought Peel nothing on these clips.** Same error counts as greedy in every pair but
  one (46 MB, 15 s set on the Pixel: 5 greedy, 6 with the beam), for 0–28 % more time. The
  first round's greedy figures were therefore not an understatement. Under sherpa-onnx the
  counts differ by a word or two from onnx-asr's (71 MB: 7 / 4 / 30 against 7 / 3 / 29;
  46 MB: 8 / 6 / 31 against 8 / 4 / 33); the two runtimes compute features separately.
- **A wider beam hurts TinyASR's Rust runtime in batch on this set.** Beam 4 made 22 errors on
  the 15 s set against 12: in one clip it dropped the opening eleven words ("But, continued
  Raoul, not interrupted by this movement of his friend"). Elsewhere it mostly added commas.
  The same counts appeared on both phones.
- **INT8 is the precision to use under ONNX Runtime.** Through onnx-asr it took 341 and
  1,073 ms against 514 and 1,706 ms for INT4 and 581 and 1,808 ms for FP32, for one error more
  than either on each set (15 and 11). The sherpa-onnx INT8 export agrees (346 and 1,096 ms,
  14 and 11 errors). INT4 saves 25 MB of download and costs half again the time, because ORT
  unpacks 4-bit weights at run time; the Rust runtime computes on them directly.
- **Turning the arena off roughly halves ONNX Runtime's memory peak and costs a great deal of
  time in Python ORT 1.26**: INT4 went from 256 / 557 MB to 181 / 289 MB and from 514 / 1,706 ms
  to 852 / 2,774 ms. sherpa-onnx with the same INT8 weights sat at 199 / 376 MB at the faster
  speed, so the trade is not inherent to the model.
- **Full-context TinyASR exports need over 1.4 GB for a 47–60 s recording** in sherpa-onnx
  (attention memory grows with the square of the length; its documentation says to split long
  input). They also made fewer errors there than the Rust runtime, which cuts at pauses: 48–51
  against 57. A keyboard would cut at pauses anyway.
- **The two exports of TinyASR's English differ.** The one from the `en-ru-uk` pack (LSTM
  decoder with token durations) made 17 / 7 errors on the short sets and ran 1.6× slower than
  the one from `en-es-it-pt` (stateless decoder), which made 14 / 11.
- **The speed order depends on the phone.** On the Pixel 8 Pro, quiet and pinned to one core,
  the Rust runtime took 177 / 538 / 1,475 ms against 276 / 1,053 / 3,319 ms for Peel 71 MB
  greedy: 1.6 to 2.3 times faster, with 88–119 MB against 212–327 MB. On the dev phone the Rust
  runtime took 420 / 1,259 / 3,309 ms and Peel 297 / 830 / 3,118 ms. Peel's times are close on
  the two phones; the Rust runtime's are 2.2–2.4× apart. The dev phone ran at load 10–15 with
  a different ONNX Runtime build, so the Pixel figures are the cleaner ones. Why the Rust
  runtime suffers more from the dev phone's conditions was not investigated.
- **Accuracy did not depend on the phone**: every engine made the same error counts on both,
  within one word.

### 9.7 What the second round changes

1. Section 6's suggested first step is partly done: Peel and a TinyASR ONNX export have now
   run on a phone, though still on LibriSpeech clips through a command-line program, not on
   microphone speech in the app, and on ONNX Runtime 1.28.2 and 1.32.0, not the app's 1.21.1.
2. For an ONNX TinyASR pack, use INT8 and greedy. Nothing else is supported or faster.
3. For Peel, greedy is enough; the beam and its hotword list are optional extras.
4. The Pixel result is an argument for TinyASR's Rust runtime that the dev-phone numbers hid:
   lowest latency and lowest memory of everything run there, at the price of the native build
   the first note describes. Peel remains the most accurate on these clips (7 / 3 / 30 against
   14 / 12 / 57), with the LibriSpeech caveat of section 5.3 unchanged.

### 9.8 What the second round did not do

- Still no microphone, noise, far-field or non-English audio, and no measurement inside the app.
  (Section 10 adds ordinary speech and a loudspeaker-to-microphone path.)
- The app's ONNX Runtime 1.21.1 was not tried; whether it loads these graphs is still unknown.
- The sherpa-onnx TinyASR exports ran only on the dev phone (no Android build of sherpa-onnx
  with TinyASR support exists yet). FP16 was not run (its card recommends it for GPUs).
- Pixel runs used one pinned core; the app would let the scheduler choose. The Pixel's
  temperature rose 13 °C over the run and was not controlled.
- `infosave/TinyASR-cmf`, the GGUF and MLX ports were not run.
- Pseudo-streaming cost (re-decoding a growing sentence) was not measured for any offline model.
- Peel's first long-set results were wrong because the driver passed two pieces to one process
  and the program cuts its result log at 4,096 characters; the driver was fixed and those runs
  repeated. The figures above are from the repeats.

### 9.9 Reproduce the second round

```bash
# sherpa-onnx: k2-fsa/sherpa-onnx release "nightly", sherpa-onnx-nightly-linux-arm64-shared
# (dev phone, under glibc-runner) and release v2.0.4,
# sherpa-onnx-v2.0.4-android-aarch64-termux-shared (Pixel; put libc++_shared.so from Termux's
# libc++ 30 package in its lib/).
python3 scripts/research/stt/sherpa_cli_bench.py --sherpa <nightly dir> --kind peel \
    --encoder 71mb/encoder.int8.onnx --decoder 71mb/decoder.int8.onnx --joiner 71mb/joiner.int8.onnx \
    --tokens 71mb/tokens.txt --method modified_beam_search --provider cpu:low-memory.cfg \
    --label peel71 --list 5s.tsv --out sherpa_peel71_b4_t1_5s.jsonl
# TinyASR: --kind tinyasr with csukuangfj/sherpa-onnx-tiny-asr-zipformer-en[-int8]; add
# --model-type nemo_transducer for JustACluelessKidAtSchool/TinyASR-en-sherpa-onnx.
# On a phone: --adb <serial> --taskset 100 --launcher "" with --sherpa and the model paths
# pointing into /data/local/tmp/<dir> on the phone.
python3 scripts/research/stt/onnx_port_bench.py --kind tinyasr --model tiny-onnx --quant int8 \
    --no-arena --threads 1 --list 5s.tsv --out onnx_tiny_int8_noarena_t1_5s.jsonl   # or fp32
```

## 10. Third round: ordinary speech, and audio through a phone microphone

Same day. Sections 5 and 9 used LibriSpeech only: clean read audiobooks, which Peel Listen 1 was
trained on, fed to the engines as files. This round closes both gaps: four sets of ordinary
speech with human transcripts, and every set played through a phone's loudspeaker and recorded
by its microphone before decoding.

### 10.1 Audio

| Set | Source (test split) | Clips | Audio | Reference words | What it is |
|---|---|---|---|---|---|
| 5 s, 15 s | LibriSpeech test-clean, the sets of sections 5 and 9 | 21, 7 | 105 s, 99 s | 292, 308 | read audiobooks |
| podcast | `fixie-ai/gigaspeech` xl, ids starting `POD` | 40 from 24 shows | 378 s | 1,268 | podcasts, one or several speakers |
| youtube | `fixie-ai/gigaspeech` xl, ids starting `YOU` | 40 from 32 videos | 291 s | 999 | talks, vlogs, how-to videos |
| meeting | `edinburghcstr/ami` ihm | 32 from 16 speakers | 212 s | 644 | project meetings, headset microphones, many non-native speakers, false starts |
| earnings | `distil-whisper/earnings22` chunked | 40 from 24 calls | 391 s | 958 | company earnings calls, telephone quality, many accents, numbers |

`scripts/research/stt/fetch_realworld.py` picks the clips through Hugging Face's dataset viewer
API: pages spread evenly over each split, segments of 4–20 s with at least 8 reference words and
no non-speech tag, ordered by the SHA-1 of their id, at most two per recording (per speaker for
the meetings). Nothing was chosen by ear and no clip was dropped afterwards. Word counts are
after normalisation.

Scoring uses OpenAI Whisper's English normaliser (`whisper/normalizers/english.py` at
`86098128c0b4`), the Open ASR Leaderboard's convention: "twenty five million dollars" equals
"$25 million", fillers (um, uh) are dropped, contractions are expanded. `asr_metrics.py` picks it
up when it is importable; one change was needed there, because the normaliser kept a lone "."
for a hypothesis ending in "..." (TinyASR's runtime writes that) and nine phantom insertions
appeared on one set. With the repo's basic normaliser this round's LibriSpeech counts equal
section 9's exactly (Moonshine 14 / 11, TinyASR 14 / 12, Peel 7 / 4 and 8 / 6); with the Whisper
one they move by at most one word, so the two LibriSpeech columns below are not identical to
section 9's.

### 10.2 The microphone path

`scripts/research/stt/micrec/` is a 17 KB debug app built without Gradle. For each clip it opens
an `AudioRecord` exactly as CleverKeys' `AudioCapture` does (`VOICE_RECOGNITION`, 16 kHz, mono,
16-bit), starts recording, plays the clip on the media stream 0.5 s later and stops 0.7 s after
it ends. `mic_rerecord.py` pushes the clips, runs it, pulls the recordings and removes the app.
This is the acoustic path of the keyboard voice bench (`scripts/kb-bench`, the phone's own
loudspeaker into its own microphone) at the same media volume, 17 of 25, on the Pixel 8 Pro
(Android 17).

All 212 recordings completed, none has a clipped sample, and the app never lost the foreground.
Median peak level, of 32,767: LibriSpeech 11,281 and 11,032, podcast 11,255, youtube 6,902,
earnings 6,060, meeting 1,274. The meeting clips are quiet at the source, so a second copy of
that set was made with every clip scaled to a peak of 0.7 full scale before playback
("meeting, level-matched": median recorded peak 6,124).

What this path is and is not: real loudspeaker distortion, a real room, the phone's microphone
and capture chain. It is not a person speaking at arm's length, and a loudspeaker 10 cm from
the microphone gives a stronger signal than a far talker would.

### 10.3 Engines

One thread, the whole clip at once, on the dev phone (load average 10–15 throughout, so the
timings below are only comparable within this table):

- Moonshine v2 tiny-streaming, the shipped engine: `moonshine_stream_ort.py bench`, the app's
  6.5 tokens/s cap, arena on.
- TinyASR `en-es-it-pt`, Rust runtime, greedy (`--beam 1`), with its Silero VAD.
- TinyASR English INT8, sherpa-onnx's export, greedy, sherpa-onnx nightly (ORT 1.32.0).
- Peel Listen 1, 46 MB and 71 MB, sherpa-onnx, greedy (section 9 found the beam changes nothing).

### 10.4 Results

Word errors · WER %. "direct" is the published file, "mic" the Pixel's recording of it.

| Engine | Audio | 5 s | 15 s | podcast | youtube | meeting | earnings | four new sets |
|---|---|---|---|---|---|---|---|---|
| Moonshine tiny (shipped) | direct | 14 · 4.8 | 11 · 3.6 | 133 · 10.5 | 164 · 16.4 | 92 · 14.3 | 252 · 26.3 | 641 · 16.6 |
| | mic | 18 · 6.2 | 14 · 4.5 | 169 · 13.3 | 178 · 17.8 | 148 · 23.0 | 331 · 34.5 | 826 · 21.3 |
| TinyASR, Rust runtime | direct | 15 · 5.1 | 11 · 3.6 | 123 · 9.7 | 120 · 12.0 | 96 · 14.9 | 218 · 22.8 | 557 · 14.4 |
| | mic | 15 · 5.1 | 11 · 3.6 | 145 · 11.4 | 157 · 15.7 | 121 · 18.8 | 191 · 19.9 | 614 · 15.9 |
| TinyASR INT8, sherpa-onnx | direct | 14 · 4.8 | 10 · 3.2 | 117 · 9.2 | 118 · 11.8 | 90 · 14.0 | 177 · 18.5 | 502 · 13.0 |
| | mic | 16 · 5.5 | 10 · 3.2 | 133 · 10.5 | 126 · 12.6 | 106 · 16.5 | 189 · 19.7 | 554 · 14.3 |
| Peel 46 MB | direct | 9 · 3.1 | 6 · 1.9 | 94 · 7.4 | 102 · 10.2 | 50 · 7.8 | 129 · 13.5 | 375 · 9.7 |
| | mic | 9 · 3.1 | 6 · 1.9 | 103 · 8.1 | 105 · 10.5 | 56 · 8.7 | 135 · 14.1 | 399 · 10.3 |
| Peel 71 MB | direct | 7 · 2.4 | 4 · 1.3 | 96 · 7.6 | 102 · 10.2 | 50 · 7.8 | 118 · 12.3 | 366 · 9.5 |
| | mic | 10 · 3.4 | 3 · 1.0 | 102 · 8.0 | 98 · 9.8 | 53 · 8.2 | 132 · 13.8 | 385 · 10.0 |

Substitutions / deletions / insertions on the four new sets together:

| Engine | direct | mic |
|---|---|---|
| Moonshine tiny | 388 / 131 / 122 | 497 / 220 / 109 |
| TinyASR, Rust runtime | 215 / 270 / 72 | 227 / 341 / 46 |
| TinyASR INT8, sherpa-onnx | 228 / 221 / 53 | 247 / 253 / 54 |
| Peel 46 MB | 212 / 84 / 79 | 218 / 90 / 91 |
| Peel 71 MB | 205 / 84 / 77 | 220 / 79 / 86 |

Meeting set, level-matched before playback (644 reference words):

| Engine | direct | mic |
|---|---|---|
| Moonshine tiny | 95 · 14.8 | 120 · 18.6 |
| TinyASR, Rust runtime | 96 · 14.9 | 97 · 15.1 |
| TinyASR INT8, sherpa-onnx | 91 · 14.1 | 99 · 15.4 |
| Peel 46 MB | 48 · 7.5 | 50 · 7.8 |
| Peel 71 MB | 43 · 6.7 | 48 · 7.5 |

Median ms per clip, direct audio (peak resident MB in brackets):

| Engine | podcast | youtube | meeting | earnings |
|---|---|---|---|---|
| Moonshine tiny | 1,953 (410) | 855 (343) | 699 (332) | 1,261 (411) |
| TinyASR, Rust runtime | 629 (89) | 804 (82) | 638 (79) | 558 (89) |
| TinyASR INT8, sherpa-onnx | 562 (320) | 458 (268) | 392 (260) | 518 (317) |
| Peel 46 MB | 730 (222) | 488 (195) | 372 (189) | 614 (226) |
| Peel 71 MB | 734 (262) | 606 (231) | 362 (227) | 474 (262) |

### 10.5 Reading the third round

- **Every engine is two to seven times worse on ordinary speech than on LibriSpeech.** The
  shipped engine goes from 4–5 % to 10–26 % WER on the published files. The LibriSpeech figures
  of this and the October study describe a best case, not dictation.
- **Peel's lead is not a LibriSpeech artefact.** On the four new sets together it made 366–375
  errors (9.5–9.7 %) against 502–557 for TinyASR (13.0–14.4 %) and 641 for Moonshine (16.6 %):
  41–43 % fewer errors than the shipped engine, 25–34 % fewer than TinyASR. It leads on every
  set. The two Peel sizes are within 11 errors of each other on every set; the 71 MB file buys
  little here.
- **The microphone costs Peel about 5 %, TinyASR about 10 %, Moonshine 29 %** more errors (four
  new sets: Peel 71 MB 366 to 385, Peel 46 MB 375 to 399, TinyASR 557 to 614 and 502 to 554,
  Moonshine 641 to 826). Moonshine is the engine that suffers on recorded audio, and it is the
  one the app ships. On the LibriSpeech sets the microphone changed each engine by at most
  four words.
- **TinyASR against Moonshine**: level on LibriSpeech and on the published meeting audio, 8–30 %
  fewer errors on podcast, YouTube and earnings calls, and clearly better through the microphone
  on every new set (614 or 554 against 826).
- **TinyASR's errors are mostly deletions, and many of those are not mistakes for a keyboard.**
  Read against the references, it leaves out false starts and repeated words ("but I think I I
  think to sum it up" becomes "I think to sum it up") that a verbatim transcript keeps. Its
  substitution count on the new sets is the same as Peel's (215–228 against 205–212); the gap to
  Peel is in deletions (221–270 against 84). Not all deletions are of this kind: the Rust
  runtime returned nothing for two earnings clips, and the sherpa-onnx export, which has no VAD
  in front, deletes fewer words (221 against 270).
- **Quiet speech hurts Moonshine most.** Raising the meeting clips' level before playback took
  its microphone errors from 148 to 120, TinyASR's from 121 to 97 (Rust) and 106 to 99, Peel's
  from 53–56 to 48–50. Peel is nearly level-independent.
- One figure runs the other way: the Rust runtime made fewer errors on the recorded earnings
  calls (191) than on the files (218). The recording has half a second of room sound before the
  speech, which may suit its VAD; this was not investigated.
- Timings were taken under load and include no surprises: the three transducers are within
  about 1.8× of each other, Moonshine's batch pass is the slowest and largest on long clips, and
  the Rust runtime stays under 95 MB.

### 10.6 What the third round changes

- The case for Peel Listen 1 as an English voice pack is stronger: it is the most accurate
  engine on every kind of speech tried and the least affected by the microphone path. Its
  remaining unknown is that it is offline only, so live text needs re-decoding of the open
  sentence; its graphs load and run under the app's ONNX Runtime 1.21.1 (section 10.7).
- The case for TinyASR is also stronger than the LibriSpeech sets showed: it beats the shipped
  engine on ordinary and on recorded speech, in 75 languages, in under 95 MB.
- Any future voice comparison in this repo should include `fetch_realworld.py`'s sets and the
  microphone path; LibriSpeech alone ranks Moonshine and TinyASR as equal, and they are not.

### 10.7 What the third round did not do

- No human speaking to the phone, no far-field or noisy-room recording, one phone only.
- English only.
- Nothing ran inside the app; live (streaming) decoding was not measured on these sets, and the
  app's Moonshine path is live, not the batch pass used here.
- The app's ONNX Runtime 1.21.1 was checked afterwards for loading only: its Java API with the
  APK's arm64 library (`build/ort-native`) loaded the encoder, decoder and joiner of Peel 46 MB,
  Peel 71 MB and sherpa-onnx's TinyASR English INT8 export and ran each once on dummy input
  (2 s of features in, 48 frames of 512 out; Peel's decoder takes a context of 3 tokens and has
  500 output tokens, TinyASR's 2 and 4,128). No accuracy was measured under 1.21.1.
- The sets are small (32–40 clips, 644–1,268 words each): differences of a few errors within a
  set mean nothing; the totals over four sets are the figures to read.
- GigaSpeech and AMI references are verbatim, which penalises an engine that cleans up
  disfluencies; no second scoring against cleaned references was made.
- Decoding ran on the loaded dev phone, not the Pixel, so no new speed claims are made.

### 10.8 Reproduce the third round

```
python3 scripts/research/stt/fetch_realworld.py --out rw          # four sets, refs.json
bash scripts/research/stt/micrec/build.sh
python3 scripts/research/stt/mic_rerecord.py --adb <serial> --volume 17 --out mic \
    --list rw/lists/podcast.tsv --list rw/lists/youtube.tsv ...   # needs an awake, unlocked phone
# Whisper's normaliser: whisper/normalizers/{english.py,basic.py,english.json} as a package
# named whisper_normalizer, plus more-itertools, on PYTHONPATH
TINY=<scratch> STT=<scratch> bash scripts/research/stt/realworld_run.sh direct rw/lists podcast youtube meeting earnings
TINY=<scratch> STT=<scratch> bash scripts/research/stt/realworld_run.sh mic mic/lists podcast youtube meeting earnings
python3 scripts/research/stt/tinyasr_score.py --refs refs.json results/rw/*.jsonl
```

## 11. Live-text spike: an offline model re-decoded while the user speaks

Same day. Peel Listen 1 and the ONNX exports of TinyASR are offline: they take a finished piece
of audio. The keyboard shows words while the user speaks, so an offline engine has to decode the
open sentence again and again. This spike measures what that costs and how the text behaves.

### 11.1 Method

- `onnx_port_bench.py --live-chunk S`: every S seconds the whole audio received so far is decoded
  from scratch (onnx-asr, ONNX Runtime 1.26.0, one thread, dev phone). Words are committed by the
  rule the app's `HypothesisStabilizer` and `moonshine_stream_ort.py stream` use: a word is
  committed once two consecutive passes agree on it and on every word before it, and a committed
  word is never changed. A retraction is a shown, uncommitted word that the next pass changed or
  dropped.
- Audio: the four ordinary-speech sets of section 10 as recorded by the Pixel 8 Pro's microphone
  (152 clips of 4–20 s, 3,869 words). Each clip is one open sentence; nothing cuts it shorter.
- Comparison: the shipped Moonshine tiny in its real streaming mode on the same recordings
  (`stream --chunk 1.0 --max-segment 20 --tokens-per-s 6.5`), same day and machine.
- Pass time on a quiet phone: Peel 46 MB in sherpa-onnx 2.0.4 on the Pixel 8 Pro, decoding the
  first 2 to 18 s of four recorded clips of 18.5–19.8 s, twice each, at three thread settings.
  The dev phone's own timings were taken at load average 10–19 and are used only to compare the
  three engines with each other.

### 11.2 One decode against the length of the open sentence (Pixel 8 Pro, Peel 46 MB, ms)

| Open sentence | Fastest core, 1 thread | 2 threads, not pinned | 2.37 GHz core, 1 thread |
|---|---|---|---|
| 2 s | 103–115 | 171–217 | 190–198 |
| 4 s | 222–230 | 365–435 | 411–440 |
| 6 s | 351–357 | 516–634 | 631–649 |
| 8 s | 501–517 | 635–762 | 914–928 |
| 10 s | 658–675 | 848–878 | 1,154–1,197 |
| 12 s | 820–830 | 960–1,120 | 1,450–1,488 |
| 15 s | 1,072–1,090 | 1,268–1,489 | 1,866–1,917 |
| 18 s | 1,346–1,373 | 1,604–1,754 | 2,337–2,364 |

Battery temperature 23.6 °C before, 28.1 °C after.

### 11.3 Text behaviour (errors against the references; 1 s between passes unless stated)

| Engine | Set | Live errors | One batch pass | Retractions per 100 reference words | First text / first committed word (median, s of speech) |
|---|---|---|---|---|---|
| Peel 46 MB, re-decoded | podcast | 109 | 103 | 15.5 | 2.0 / 3.0 |
| | youtube | 104 | 105 | 9.4 | 2.0 / 3.0 |
| | meeting | 61 | 57 | 28.4 | 2.0 / 3.0 |
| | earnings | 155 | 136 | 49.3 | 2.0 / 3.0 |
| | all four | 429 | 401 | | |
| TinyASR INT8 (onnx-asr), re-decoded | podcast | 141 | 135 | 27.4 | 2.0 / 3.0 |
| | youtube | 150 | 139 | 22.3 | 2.0 / 3.0 |
| | meeting | 121 | 111 | 40.8 | 2.5 / 4.0 |
| | earnings | 214 | 220 | 42.6 | 2.0 / 3.0 |
| | all four | 626 | 605 | | |
| Moonshine tiny, streaming (shipped) | podcast | 195 | 169 | 45.1 | 2.0 / 3.0 |
| | youtube | 193 | 178 | 40.7 | 2.0 / 3.0 |
| | meeting | 149 | 148 | 86.8 | 2.0 / 3.0 |
| | earnings | 343 | 331 | 88.3 | 2.0 / 3.0 |
| | all four | 880 | 826 | | |

Peel 46 MB at other intervals (podcast / meeting):

| Interval | Live errors | Retractions per 100 words | First text / first commit (s) | Compute per second of speech, Pixel fastest core (modelled) |
|---|---|---|---|---|
| 0.5 s | 113 / 68 | 21.8 / 49.5 | 1.5 / 2.0 | 0.85 / 0.58 |
| 1 s | 109 / 61 | 15.5 / 28.4 | 2.0 / 3.0 | 0.46 / 0.33 |
| 2 s | 104 / 58 | 10.5 / 26.2 | 2.0 / 4.0 | 0.26 / 0.19 |

### 11.4 Compute

Seconds of compute per second of speech, the whole clip as one open sentence, 1 s interval:

| Engine | podcast | youtube | meeting | earnings | Where |
|---|---|---|---|---|---|
| Moonshine tiny, streaming | 0.35 | 0.27 | 0.27 | 0.35 | dev phone, loaded |
| TinyASR INT8, re-decoded | 0.50 | 0.39 | 0.37 | 0.50 | dev phone, loaded |
| Peel 46 MB, re-decoded | 0.90 | 0.62 | 0.61 | 0.77 | dev phone, loaded |
| Peel 46 MB, re-decoded | 0.46 | 0.34 | 0.33 | 0.49 | Pixel fastest core, modelled |
| Peel 46 MB, re-decoded | 0.82 | 0.62 | 0.59 | 0.87 | Pixel 2.37 GHz core, modelled |

"Modelled" means the simulation's pass schedule priced with the table in 11.2 (linear
interpolation), not a live run on the Pixel. The slowest single pass in that model is 1.5 s on
the fastest core and 2.6 s on the 2.37 GHz core (a 19.8 s sentence).

### 11.5 Reading the spike

- **Live text from Peel works and keeps its lead.** Committing words early cost it 28 errors
  over 3,869 words (429 against 401); it still makes about half the live errors of the shipped
  engine (880) and two thirds of TinyASR's (626). Words appear as early as Moonshine's: first
  text after 2 s of speech, first committed word after 3 s.
- **Peel's shown text is steadier than Moonshine's**: 9–49 retractions per 100 words against
  41–88, on every set.
- **The cost is the price.** On the same machine Peel re-decoded took 2.2–2.6 times Moonshine's
  streaming compute. One pass grows with the open sentence (about 55–75 ms per second of
  sentence on the Pixel's fastest core, about twice that on a 2.37 GHz core), so a pass every
  second keeps up only while the open sentence is shorter than about 12 s on the fastest core
  or about 8 s on the slower one.
- **Two unpinned threads were slower than one thread on the fastest core** (the scheduler used
  slower cores). The app's default of two threads cannot be assumed to help. (That was the
  simulation; in the app itself two threads were faster, sections 14.5 and 14.6.)
- **The interval is a real knob.** Passes every 2 s halve the compute, lose nothing in accuracy
  and retract less, at the price of the first committed word arriving a second later. Passes
  every 0.5 s nearly double the compute for half a second.
- TinyASR's export behaves like Peel under re-decoding (21 more errors than batch, 22–43
  retractions per 100 words) at lower cost; the Rust runtime's own live session was measured in
  the first note and is not repeated here.

### 11.6 What an engine built on this needs

1. Passes that follow the recogniser's pace, not a fixed clock: start the next pass when the
   last one ends, with a floor of about 1 s (the app's capture thread already queues audio for
   a slower recogniser).
2. A cap on the open sentence. `SpeechSegmenter` already ends a segment at a pause; a forced
   boundary at about 10 s bounds a pass at roughly 0.7 s on a fast core and 1.2 s on a mid one.
   What a forced cut does to Peel's accuracy was not measured here.
3. No two-thread default without a phone measurement.

### 11.7 What the spike did not do

- No run inside the app and no live run on a phone: the Pixel figures price a simulated schedule.
- The simulation assumes every pass finishes before the next is due. On a slow core late passes
  would be skipped, which changes when words appear; that was not simulated.
- Segment cutting was not simulated: every clip was one open sentence of at most 20 s, the worst
  case for cost and the best case for accuracy.
- Peel 71 MB, battery drain and heat over minutes of dictation were not measured.
- The agreement rule here is the research harness's; the app's stabiliser adds an anchor search
  after the committed words that the harness does not have.

### 11.8 Reproduce the spike

```
PYTHONPATH=<onnx-asr>/src python3 scripts/research/stt/onnx_port_bench.py --kind peel \
    --model <peel46 dir> --quant int8 --threads 1 --live-chunk 1.0 --list mic/lists/podcast.tsv \
    --out peel46_c1.0_podcast.jsonl
python3 scripts/research/stt/moonshine_stream_ort.py --model-dir <moonshine> --tokenizer <tok> \
    --threads 1 --tokens-per-s 6.5 stream manifest.json --chunk 1.0 --max-segment 20 --out m.json
# pass time by length: cut prefixes of a long clip, then sherpa_cli_bench.py --adb <serial>
#   --taskset 100 --threads 1 (or no --taskset with --threads 2) --kind peel --list prefixes.tsv
```

## 12. Other engines, and languages other than English (survey, 2026-12-29)

Question: is anything else worth measuring, and what are the options for other languages?
Read, not run. Sizes are file sizes from the Hugging Face API on 2026-12-29; accuracy figures
are the authors' own. "Fits" means the voice-pack limits (128 MiB per file, 256 MiB per pack)
and a licence that can ship with a GPL-3.0 app.

### 12.1 Languages other than English

| Candidate | Languages | Licence | Size | Live text | Runs on what the app has | Notes |
|---|---|---|---|---|---|---|
| **Moonshine v2 tiny streaming** (`moonshine-ai/moonshine-voice-assets`, `quantized_26_11_07`) | ar, de, es, ja, tl, vi, zh (one model each) | MIT | 32.2–32.3 MB, largest file 19.7 MB | Yes, the shipped engine's own | **Not as shipped** (corrected 2026-12-30, section 13): the same eight file names, but a newer export whose encoder takes a cache and whose decoder returns fewer outputs; the app's engine needs a small change to load it | Authors' scores, 400 clips each: es 6.2 %, vi 9.4 %, de 12.0 %, tl 14.9 %, ar 15.5 % WER; zh 16.1 %, ja 19.7 % character error. Their docs say scripts other than Latin need a token cap of 13 per second; the app's is a constant 6.5 (`MoonshineV2StreamingEngine.TOKENS_PER_SECOND`). No Korean or Ukrainian streaming model; the older ones for those are non-commercial. |
| Moonshine v2 small streaming | de, es, ja | MIT | 121.6 MB, largest file 61.3 MB | Yes | As the tiny ones | es 4.9 %, de 7.5 % WER, ja 17.2 % character error by the authors. |
| **TinyASR, sherpa-onnx INT8 exports** (`csukuangfj/sherpa-onnx-tiny-asr-*`) | 16 so far: en, es, it, pt, fr, de, zh (two scripts), ja, ko, th, lo, kk, ky, lt, lv | GPL-3.0 | encoder 63.8–67.3 MB | Only by re-decoding, as section 11 did for Peel | Graphs load in ORT 1.21.1 (English checked, section 10); would use the transducer engine proposed for Peel | The other 59 languages exist only as upstream packs for the Rust runtime. sherpa-onnx's `scripts/tiny_asr/export_onnx.py` is the exporter; not tried here. |
| TinyASR, Rust runtime | 75 | GPL-3.0 | 30–38 MiB | Yes, its own | No: Rust library and JNI | First note; unchanged. |
| Parakeet-EOU-120M (`soniqo/Parakeet-EOU-120M-ONNX-INT8`) | 25 European by its card | CC-BY-4.0 | about 132 + 16 + 6 MB by its card | Yes, cache-aware streaming in 320 ms steps | ONNX, but needs a 128-bin mel front end and a cache-carrying loop | The only true-streaming multi-language model found near the limits. The encoder is at the per-file limit. Its language list and stated base model (`nvidia/parakeet_realtime_eou_120m-v1`) were not verified. |
| Kirinki-Global (`FeanorLabs`) | 12: en, es, fr, de, it, pt, pl, zh, ja, ko, ar, vi | Apache-2.0 | 138.55 MB in one file | No (5 s chunks) | No: own C++ runtime with a JNI library; no ONNX export | 5.39 % mean on FLEURS for the 12 languages and 6.27 % on the English leaderboard sets by its README. Over the per-file limit as published. A second native runtime, the same class of cost as TinyASR's. |
| Vosk small streaming Zipformer (`alphacep`) | ru, bn, uz | Apache-2.0 | ru 26.2 MB INT8 encoder; bn, uz 91.0 MB FP32 | Yes, streaming transducer | ONNX; the streaming variant of the Peel engine's loop | Same family as the English streaming Zipformer measured in October. |
| Kroko community streaming (`Banafo/Kroko-ASR`) | en, fr, de, es, pt, it, nl, he | "other" | 155.8 MB per language | Yes | — | Over the per-file limit; licence not read. |
| Parakeet TDT 0.6B "redux" INT2 | 25 European | CC-BY-4.0 | 175.0 MB weights file | No | — | Over the per-file limit. |
| GigaAM-v4 ru-en with punctuation (sherpa-onnx INT8) | ru, en | MIT upstream | 240.1 MB encoder | No | — | Over the limit. `ai-babai/gigaam-onnx` lists INT4 exports; sizes not checked. |
| SenseVoice (zh, en, ja, ko, yue), Haas-ja v1.5 INT2, X-ASR zh-en | East Asian | mixed, some unstated | 237.1 / 233.4 / 161.7 MB | No | — | All over the per-file limit. |
| Whisper tiny, base (multilingual) | 99 | MIT | 32–60 MB | By re-decoding | whisper.cpp only so far | Measured for English in November: the least accurate English model of that study, with a fixed 30 s encoder cost. |

Against the keyboard's own languages: Moonshine covers es and de (plus ar, ja, zh, vi, tl).
TinyASR's ONNX exports add fr, it and pt today. For sv, ru, uk, el, bg, he, fa and bn the
choices are TinyASR (own export, or the Rust runtime), Parakeet-EOU for the European ones, or
Vosk for ru and bn.

### 12.2 English

Nothing found that fits the pack limits and should displace Peel on published figures.
Kirinki-Global claims 6.27 % on the leaderboard sets against Peel's 6.83 % (each by its own
authors), at three times the size and in a runtime the app does not have. Parakeet-EOU-120M is
the one new candidate with true streaming. Earlybird, miskal-en, Phonon Nano and VoxNexus stand
as in section 4.

### 12.3 Reading it

- **The cheapest step for other languages needs no new engine**: Moonshine publishes streaming
  tiny models for seven more languages under MIT, for the engine the app already has. Cost: a
  pack per language, a per-pack token cap for non-Latin scripts, and (found on 2026-12-30 when
  the models were first loaded, section 13) support for the newer export's encoder cache and
  decoder outputs; this bullet first said the shipped engine loads them as they are, which is
  wrong.
- **TinyASR is now the comparison, not the only option**, for es and de; for fr, it and pt it
  remains the only one found that fits. Both can be measured on the same clips with the
  harnesses in this directory.
- **The transducer engine proposed for Peel also opens the TinyASR INT8 packs** (same three
  graphs and loop), so building it serves other languages as well as English. Vosk's streaming
  models would need the streaming form of the same loop.

Suggested measurement, in order: (1) Moonshine tiny streaming against TinyASR INT8 for Spanish
and German, on FLEURS or Common Voice clips, direct and through the Pixel's microphone, as in
section 10; (2) the same for Japanese or Mandarin, scored by characters, to see what the token
cap does; (3) a desk run of Parakeet-EOU-120M to check its language list and cost.

### 12.4 What this survey did not do

- Nothing was run. No non-English audio has been measured in any of these notes.
- Licences were read from repository tags and READMEs only; Kroko's, VoxNexus's and the
  unstated ones were not read.
- Whether Moonshine's other-language models emit punctuation and capitals was not checked.
- Omnilingual ASR, Cohere Transcribe 2 Nano, Rumble-2-Flash and the 0.6 B Parakeet and Nemotron
  families were left out as too large without sizing each export.

## 13. Spanish and German measured (2026-12-30)

First measurement of section 12's candidates: Moonshine's tiny and small streaming models for
Spanish and German against TinyASR (its Rust runtime and sherpa-onnx's INT8 export), on this
phone's CPU, one thread, whole clip at once, plus Moonshine tiny in live mode (a pass every
second, the app's 6.5 tokens per second cap). Audio as published; the microphone re-recording
is still owed (section 13.5).

### 13.1 Correction to section 12: the Moonshine packs do not load in the shipped engine

Section 12 said the other-language Moonshine models use "the same eight files as the shipped
English pack" and so need only a build-script change. The file names are the same; the graphs
are not. The `quantized_26_11_07` export differs from the `quantized_26_08_21` one the app's
`MoonshineV2StreamingEngine` was written for:

| | Shipped English pack (26_08_21) | Other-language packs (26_11_07) |
|---|---|---|
| Encoder inputs | `features` | `features`, `cache` `[depth, 1, 16, dim]`, `cache_valid` `[16]` |
| Encoder outputs | `encoded` | `encoded`, `cache_out` |
| Decoder outputs | logits, self K/V, and the cross K/V passed through | logits and self K/V only |
| Vocabulary | 32,768 | 12,288 |
| Tokenizer file | `tokenizer.bin` (the app reads this one) | `tokenizer.bin` |

The harness failed on first load ("Required inputs ['cache', 'cache_valid'] are missing"). It
now implements the cached encoder as upstream's runtime does (`moonshine-ai/moonshine` branch
`dev-v0.1.7`, `core/moonshine-streaming-model.cpp`: `detect_encoder_kind`,
`run_encoder_cached`, `encode`; `main` does not have it), and reads `tokenizer.bin` (it read
only the English `tokenizer.json` before). Shipping these packs therefore needs the same
change in the app's engine (a second encoder path and the three-output decoder), a
pack-format note, and for non-Latin scripts the higher token cap. That is an engine change of moderate size, not a new engine.

The cache saves encoder work: on one 17 s German clip fed a second at a time the encoder took
495.8 ms with the cache and 1,519.1 ms with the full left context. The two do not compute the
same numbers on these quantised packs: a review measured 6.4–6.7 % RMS difference between the
cached and the masked path, below the 11 % by which the output moves when the same graph is
given a different window, so live and whole-clip text can differ for that reason alone.

### 13.2 Audio

Hugging Face dataset viewer rows, picked by `fetch_realworld.py` (SHA-1 order of the clip id,
4–20 s, at most two clips a speaker), 40 clips a set:

| Set | Source | Audio | Reference words | Speakers |
|---|---|---|---|---|
| `mls-de` | Multilingual LibriSpeech German, test (audiobooks, pre-reform spelling) | 602.1 s | 1,465 | 27 |
| `cv-de` | Common Voice 17 German, test (read sentences, volunteers' microphones) | 268.0 s | 431 | 40 |
| `mls-es` | Multilingual LibriSpeech Spanish, test | 610.0 s | 1,488 | 20 |
| `cv-es` | Common Voice 17 Spanish, test | 262.4 s | 432 | 40 |

FLEURS and VoxPopuli could not be read this way (the rows API refuses them: scan size limit),
so the figures in section 12 that quote FLEURS are still the authors' only. Scoring: the basic
normaliser (lower case, punctuation removed; never the English Whisper one), with "ß" folded
to "ss" so an engine is not charged for the old spelling "daß" in the audiobook references.
Digits against number words are not reconciled and count as errors.

### 13.3 Whole clip: word errors · WER

| Engine | Files | `mls-de` | `cv-de` | `mls-es` | `cv-es` |
|---|---|---|---|---|---|
| Moonshine tiny streaming | 32.2 MB | 155 · 10.6 % | 94 · 21.8 % | 80 · 5.4 % | 49 · 11.3 % |
| Moonshine small streaming | 121.6 MB | 110 · 7.5 % | 59 · 13.7 % | 73 · 4.9 % | 36 · 8.3 % |
| TinyASR, Rust runtime, greedy | pack for the language group | 142 · 9.7 % | 51 · 11.8 % | 110 · 7.4 % | 36 · 8.3 % |
| TinyASR, sherpa-onnx INT8 export, greedy | per language | 139 · 9.5 % | 54 · 12.5 % | 102 · 6.8 % | 33 · 7.6 % |

Substitutions/deletions/insertions:

| Engine | `mls-de` | `cv-de` | `mls-es` | `cv-es` |
|---|---|---|---|---|
| Moonshine tiny | 125/15/15 | 66/6/22 | 61/5/14 | 42/1/6 |
| Moonshine small | 80/23/7 | 43/6/10 | 50/9/14 | 33/1/2 |
| TinyASR Rust | 110/15/17 | 39/4/8 | 73/17/20 | 28/5/3 |
| TinyASR INT8 | 110/13/16 | 41/6/7 | 66/18/18 | 30/2/1 |

Reading it, with 40 clips a set (differences of a few errors are noise):

- **Audiobooks favour Moonshine, ordinary microphones favour TinyASR.** On Spanish audiobooks
  Moonshine tiny made the fewest errors of the small models (80 against 102–110); on Common
  Voice it made the most in both languages, and in German nearly twice TinyASR's (94 against
  51–54). Common Voice is the closer of the two to a person dictating into a phone.
- **Moonshine small is level with TinyASR on Common Voice and ahead on audiobooks**, at four
  times the tiny model's files.
- **Capitals and punctuation**: TinyASR wrote them in all 160 clips. Moonshine wrote them in
  every Common Voice clip but on audiobooks mostly produced lower-case text with no punctuation
  (tiny: capitals in 8 of 40 German and 1 of 40 Spanish clips; small: 5 and 1). The scorer
  ignores both, so this is not in the table; for a keyboard it matters, and which of the two
  behaviours long dictation gets is not known from these sets.
- The German INT8 export needs a sherpa-onnx build from 2026-12-30 or later (its recurrent
  decoder; the 12-28 nightly aborts with "Missing Input: state") and keeps that decoder in
  FP32. The German and Spanish exports are separate files; the Rust packs group languages.

**Timings were not kept.** The run shared the phone with a Gradle build and a review job
(load average 16–21 throughout), so its per-clip times and real-time factors are not
comparable with the earlier rounds and are not reported. Accuracy does not depend on load.

### 13.4 Moonshine tiny live (a pass every second)

| Set | Live errors · WER (S/D/I) | Whole-clip errors, same model | First partial, median | First committed word, median |
|---|---|---|---|---|
| `mls-de` | 174 · 11.9 % (127/23/24) | 155 | 1.0 s | 3.0 s |
| `cv-de` | 101 · 23.4 % (72/9/20) | 94 | 1.0 s | 3.0 s |
| `mls-es` | 103 · 6.9 % (73/13/17) | 80 | 2.0 s | 3.0 s |
| `cv-es` | 56 · 13.0 % (47/2/7) | 49 | 1.0 s | 3.0 s |

Live text costs 7 to 23 more errors a set than one pass over the whole clip, the same
direction as in English (section 11). In German the first pass sometimes invents an opening:
"Vielen Dank." began 3 of the 80 German live transcripts and was committed, because the next
pass agreed with it. In live mode the capitals also appear on audiobooks (36 of 40 German
clips have one), usually only in the first words, so one transcript can start "Gesetz steht
ein Türhüter." and continue in lower case.

### 13.5 What this changes, and what is still owed

- For Spanish and German the choice is not obvious the way section 12 assumed. Moonshine tiny
  is live and small but weakest on the set that most resembles dictation; TinyASR is the more
  accurate small model there but is offline, GPL-3.0 as a runtime (the INT8 exports' metadata
  also says GPL-3.0), and would arrive with the transducer engine being built for Peel.
  Moonshine small matches TinyASR at 121.6 MB.
- The microphone run (13.6) settles it for these two languages: through a phone microphone
  TinyASR is ahead of Moonshine tiny on all four sets (by 14–19 errors on Spanish audiobooks,
  by 23 to 146 on the others), and Moonshine tiny's live text is not usable as measured (an invented opening in 37 of 160
  clips).
- Owed: timings on a quiet phone; Japanese and Mandarin with the token cap at 13; a person
  speaking instead of a loudspeaker.
- Not done: FLEURS; any language beyond these two; the app-side engine change of 13.1.

### 13.6 The same clips through the Pixel 8 Pro's loudspeaker and microphone

All 160 clips were played by the Pixel 8 Pro's own loudspeaker (media volume 17) and
recorded by its microphone on 2026-12-30 from 04:11 EST, the method of section 10. Every
recording completed with no clipped sample and no pause (peaks 4,309–6,285 of 32,767 in the
first three). The recordings then went through the same four engines on the dev phone.
Afterwards the volume was back at 9, the recorder app uninstalled.

Whole clip, word errors · WER (direct figures from 13.3 in brackets):

| Engine | `mls-de` | `cv-de` | `mls-es` | `cv-es` |
|---|---|---|---|---|
| Moonshine tiny streaming | 285 · 19.4 % (155) | 157 · 36.4 % (94) | 150 · 10.1 % (80) | 60 · 13.9 % (49) |
| Moonshine small streaming | 187 · 12.8 % (110) | 100 · 23.2 % (59) | 105 · 7.1 % (73) | 70 · 16.2 % (36) |
| TinyASR, Rust runtime, greedy | 145 · 9.9 % (142) | 64 · 14.8 % (51) | 131 · 8.8 % (110) | 37 · 8.6 % (36) |
| TinyASR, sherpa-onnx INT8 export, greedy | 139 · 9.5 % (139) | 61 · 14.2 % (54) | 136 · 9.1 % (102) | 37 · 8.6 % (33) |

Substitutions/deletions/insertions:

| Engine | `mls-de` | `cv-de` | `mls-es` | `cv-es` |
|---|---|---|---|---|
| Moonshine tiny | 229/32/24 | 121/11/25 | 114/12/24 | 49/3/8 |
| Moonshine small | 153/16/18 | 76/4/20 | 81/12/12 | 53/3/14 |
| TinyASR Rust | 115/12/18 | 47/9/8 | 80/36/15 | 30/4/3 |
| TinyASR INT8 | 111/12/16 | 47/6/8 | 77/39/20 | 29/5/3 |

Moonshine tiny live on the recordings (a pass every second):

| Set | Live errors · WER (S/D/I) | Whole-clip errors, same run | First partial, median | First committed word, median |
|---|---|---|---|---|
| `mls-de` | 327 · 22.3 % (238/45/44) | 285 | 1.0 s | 3.0 s |
| `cv-de` | 183 · 42.5 % (144/8/31) | 157 | 1.0 s | 4.0 s |
| `mls-es` | 188 · 12.6 % (122/26/40) | 150 | 1.0 s | 3.0 s |
| `cv-es` | 118 · 27.3 % (107/2/9) | 60 | 1.0 s | 3.0 s |

Reading it:

- **The microphone costs Moonshine far more than TinyASR.** Over the four sets Moonshine tiny
  went from 378 to 652 errors and Moonshine small from 278 to 462; the TinyASR INT8 export
  from 328 to 373 and the Rust runtime from 339 to 377. In German TinyASR's audiobook count did
  not move at all (139 and 139). The same was seen in English in section 10.
- **Moonshine small loses its place.** Direct it was level with TinyASR; through the
  microphone it is behind on three sets and ahead only on Spanish audiobooks (105 against
  131–136). On Spanish Common Voice it made more errors than the tiny model (70 against 60).
- **Spanish audiobooks are the one set where TinyASR got clearly worse** (102–110 to 131–136),
  mostly by dropping words (deletions 17–18 to 36–39).
- **Live Moonshine invents an opening on microphone audio.** The live transcript began with
  "Vielen Dank" in 23 of the 80 German recordings (8 audiobook, 15 Common Voice) and with "El
  nombre es" in 14 of the 80 Spanish ones (2 and 12); direct, the counts were 3 and 0, and no
  whole-clip transcript of either kind begins that way. The first pass sees one second that is
  mostly room noise before the speech, writes a stock phrase, the next pass agrees, and the
  words are committed and can no longer change: "El nombre es el que más se ha visto en" was
  the whole live result for a clip the same model transcribed without an error in one pass.
  This is the research harness with the other-language packs, not the app: the app ships only
  the English pack, and whether its voice-activity gate would hold back that first second for
  these packs was not tested.

Timings are again not reported (load average 13–19 while decoding). Not checked: the
recordings by ear, and whether capitals and punctuation survive the microphone. When the run
ended the Pixel was showing a USB-debugging authorisation dialog that this run did not open;
it was left as found.

Review: the new and changed scripts and the first Kotlin file of the transducer engine were
reviewed by a second model on 2026-12-30. No fault in a default path; nine findings on
failure paths and unusual options, of which the seven with a code fix were applied (a stale
result file surviving a failed engine, scratch files shared between concurrent runs,
half-written WAV files trusted on a rerun, cache shape checks, decoder outputs taken by
position, forcing the basic normaliser with `ASR_NORMALISER=basic`, feature option bounds).
Two are recorded only: signed audio URLs may expire during a long selection, and a clip within
a few milliseconds of the 4 s or 20 s limit may be picked on one ffmpeg version and not another
(`picked.json` records the choice).

## 14. The transducer engine on a phone (2026-12-30)

`OfflineTransducerEngine` was added to the registry on this branch and run on the Pixel 8 Pro
(Android 17, battery 21.8–26.1 °C, nobody using it) with Peel Listen 1, 46 MB, as a local test
pack (`scripts/research/stt/build_transducer_test_pack.py`; not a publishable pack). The run is
`VoiceEngineDeviceBenchmark` in the debug app: the pack is imported by `VoicePackManager`,
the engine comes from the registry, and 18 LibriSpeech clips (119.5 s, 353 reference words,
4.5–11.1 s each) are fed as files. No sound is played. The shipped Moonshine tiny pack ran the
same way for comparison. Peel ran twice; the second run gave the same texts and error counts.

### 14.1 Clip by clip, a pass each second

| | Peel 46 MB, transducer engine | Moonshine tiny, shipped engine |
|---|---|---|
| Engine settings | CPU, 1 thread, arena off | CPU, 2 threads, arena on |
| Load | 1,232–1,270 ms | 448–476 ms |
| Word errors | 8 of 353 | 14 of 353 |
| Passes run | 78–79 | 112 |
| Pass, median · 90th percentile · longest | 596–607 · 1,044–1,063 · 1,698–1,742 ms | 366–376 · 509–513 · 757–779 ms |
| Passes longer than 1 s | 20–22 | 0 |
| Final pass, median | 1,167–1,239 ms | 358–367 ms |
| CPU seconds per second of audio | 0.571–0.581 | 0.823–0.843 |
| Process memory, peak | 457–458 MB | 624–655 MB |
| Process memory before load · after the clips | 279 · 384–417 MB | 279 · 564–571 MB |

- **A pass costs about twice what section 11 predicted.** That simulation gave 55–75 ms per
  second of open segment on the phone's fastest core; here the median pass over clips of
  4.5–11 s is 0.6 s and one pass in four takes more than a second. The engine's pacing then
  skips passes (78–79 ran where 112 one-second steps were offered), so live text updates less
  often than once a second on the longer clips. What the time goes to was not measured: the
  features are computed in Kotlin over the whole segment on every pass, and the thread is not
  pinned to the fastest core as it was in the simulation.
- **Accuracy holds**: 8 errors against Moonshine's 14 on the same clips.
- **Less memory and less CPU than the shipped engine**, at one thread against two.

### 14.2 What committing words early costs

Each clip was also decoded in one pass. Peel: 7 errors in one pass, 8 live; the text differs in
3 of 18 clips ("happen" for "happened", and a comma added or lost twice); punctuation marks
49 and 49, capitalised words 31 and 31. Moonshine: 13 and 14 errors, 4 clips differ, 46 and 49
marks. So on these clips no capital or full stop was lost to an early commit; one word ending
was.

### 14.3 One dictation through the segmenter

All clips joined into one 119.5 s stream and fed in 100 ms steps through `SegmentedRecognizer`:

| | Peel | Moonshine tiny |
|---|---|---|
| Segments (cap) | 14 (10 s): 13 forced cuts | 7 (20 s): 6 forced cuts |
| Word errors | 12 of 353 | 17 of 353 |
| Interim pass, median · 90th percentile · longest | 693–728 · 1,389–1,395 · 1,654–1,730 ms | 539 · 764 · 1,266 ms |
| Step that closes a segment, median · longest | 2,065–2,117 · 2,165–2,245 ms | 2,305 · 2,645 ms |

With one second of silence put between the clips (136.5 s): Peel 19 segments, 15 ended by the
pause and 3 forced, 9 errors, interim passes 628 ms median; Moonshine 18 segments, none forced,
14 errors, 351 ms median. (The silence is digital zeros, which lowers the segmenter's noise
floor in a way a microphone does not; read these as an upper bound on how well pauses are
found.)

- **A forced cut writes a full stop and a capital in the middle of a sentence.** The model
  ends every piece of audio as a sentence, so the committed text of the joined run reads
  "…where a brilliant future. Open for them.", "…at least had. Been removed…", and once splits
  a word: "large and shapely app? Appear distinctly…". The word error count barely shows it
  (12 against 8) because the scorer ignores marks. With a 10 s cap this happens every 8–10 s
  of unbroken speech; Moonshine's 20 s cap halves the number of cuts but its text has the same
  fault at each.
- **The step that closes a 10 s segment takes about 2.1 s**, during which no text appears.

### 14.4 What follows for the engine

1. Done the same day (14.5, 14.6): the time is the encoder's, the arena and thread settings
   decide it, the arena leaves nothing behind after close, and the default was changed.
2. Done the same day (14.5), engine-neutral: no sentence end at a forced cut in mid-speech.
   Open: the cost at real sentence ends with a person speaking; a word split by a cut.
3. Then the published pack (pinned upstream files, Apache-2.0 LICENSE and NOTICE), the spec,
   the licence list entries for the two ported pieces, and the release record row that still
   says only `stt/moonshine/` names an engine. Until then the registration stays on this
   branch: a test pack imported through Settings would sort ahead of the Moonshine pack and
   become the English dictation engine.

Not measured: a person speaking, long dictation memory (rounds, reloads), other phones, the
71 MB Peel model, any TinyASR export in this engine (its search is not ported).

Review: the registry change, the pack script and the benchmark additions were reviewed by a
second model before the run. One important finding (every one-second step was counted as a
pass, including the ones the engine skipped) and three smaller ones in the dictation run's
bookkeeping were fixed before the numbers above were taken.

### 14.5 Second run the same day: where a pass spends its time, and the forced-cut rule

Two changes went in after 14.1–14.4 and were measured on the same phone with the same clips:
the engine keeps the feature frames that more audio cannot change and reports where its
passes' time went, and a segment cut at the length limit while the speaker goes on loses its
closing sentence mark (`withoutClosingSentenceMark`; the segmenter now says whether the
speaker went on).

**Where the time goes** (clip-by-clip round, all passes of the run summed):

| Engine settings | Passes | Features | Encoder | Search | Pass median · 90th pct. · over 1 s | Peak memory |
|---|---|---|---|---|---|---|
| 1 thread, arena off (the engine's default) | 96–102 | 6.3 s | 52.2–55.9 s | 3.5–3.8 s | 494–502 · 1,017–1,052 ms · 10–13 | 458–466 MB |
| 2 threads, arena off | 104 | 6.3 s | 44.9–45.9 s | 4.3–4.4 s | 417–418 · 879–884 ms · 5 | 468–469 MB |
| 2 threads, arena on | 126 | 6.3 s | 30.8 s | 5.8 s | 308 · 468 ms · 0 | 541 MB |
| Moonshine tiny as shipped (2 threads, arena on) | — | — | — | — | 375 · 500 ms · 0 | 636 MB |

- **The encoder is 84 % of a pass at the default settings**, the features 10 %, the search 6 %.
  Keeping settled frames took the median pass from about 600 to about 500 ms (two thirds of
  the frames are now reused); what is left of the feature time is about 0.5 ms a frame in a
  debug build, which a real-input FFT would cut further but which is no longer the problem.
- **The settings are the problem.** With ONNX Runtime's arena on and two threads, which is
  how the app runs Moonshine, a pass is 308 ms at the median, none exceeds a second, and the
  step that closes a 10 s segment takes 829 ms at the median (1,014 ms at most) instead of
  about 1.7 s. That is faster than Moonshine tiny on the same clips, for 75 MB more peak
  memory than arena off and still 95 MB less than Moonshine. Word errors 9 of 353 in that run
  against 8 (the pass schedule differs, so different words are committed early).
- The run with the hints `threads=2` and `threads=4` changed nothing because the engine only
  understands `threads=options`; they are two more samples of the default.
- The default was changed after the memory run of 14.6 (the app's rule for Moonshine:
  `Debug.getNativeHeapAllocatedSize()` after close, not RSS).

**The forced-cut rule.** In the joined dictation (13 forced cuts, all with the speaker going
on) the field text went from 54 marks and 35 capitalised words to 43 and 24; word errors are
unchanged at 12. The nine cuts that fell inside a sentence now read as one: "…whether there
was not some truth in what had been said,", "Surface dust, at least had been removed…". The
four that fell on a real sentence end, with the next sentence following at once, lost their
full stop: "…the danger he was about to incur she taught her daughter…". With a second of
silence between the clips only 3 cuts are forced and 1 is mid-speech (marks 48, capitalised
33 to 31). So the rule trades a false sentence end at most forced cuts for a missing one at
some; joined audiobook sentences with no pause are the worst case for it, and how a person
dictating fares was not measured. The word split at a cut ("shapely app appear") stays.
Moonshine's field text changes the same way (51 marks to 45).

Review: a second model reviewed both changes before the run and found no important defect; it
checked by brute force over 56 frame geometries that no reused frame can differ from a
computed one. Its smaller findings gave the still-speaking flag, the exemption for
abbreviations ("U.S."), and a per-session reuse check in the engine test. A new segmenter
test then showed the flag was false when the cut fell on a short dip between words; a cut on
the newest audio now counts as mid-speech unless the quiet before it lasted 0.26 s.

### 14.6 Memory with the arena on, and the default

Same phone, same clips. Each run is one process: the 18 clips three times on one engine (a
long dictation), then five more cycles of load, one clip, close, then 30 s of rest.

| | Peel, 2 threads, arena on (two runs) | Peel, 2 threads, arena off | Moonshine tiny as shipped |
|---|---|---|---|
| Pass median, rounds 1 · 2 · 3 | 299–317 · 287–288 · 275–292 ms | 411 · 415 · 416 ms | 377 · 370 · 369 ms |
| Passes over 1 s, per round | 0 | 4–5 | 0 |
| Peak process memory, after round 1 · 3 | 543–548 · 555–556 MB | 468 · 479 MB | 628 · 638 MB |
| Process memory after each close (six) | 321–378 MB | 330–371 MB | 340–423 MB |
| Process memory after 30 s rest | 313–314 MB | 314 MB | 318 MB |
| Native heap allocated after every close | 8 MB | 8 MB | 8 MB |
| Process memory before the first load | 279 MB | 279 MB | 279 MB |

- **The arena leaves nothing behind.** The native heap is at 8 MB after every one of the six
  closes and after the rest, in all four runs, and the peak does not climb from round to
  round beyond 12 MB. Process memory after close swings by tens of megabytes in every
  configuration, Moonshine's included, which is why the app's rule is to read the native heap.
- **The default is now two threads with the arena on** (`SpeechEngineOptions.threads`, as for
  Moonshine); the hints `threads=one` and `arena=off` give the first default back. Against
  that first default it costs 75 to 100 MB of peak memory and about half again as much CPU
  (0.77 against 0.52–0.55 CPU seconds per second of audio in the clip-by-clip round), and no
  pass takes a second any more.
- The decoder and joiner sessions got the same two threads as the encoder although they are
  tiny graphs called once a token; measured and changed in 14.7.

### 14.7 Search threads, spinning, and the segment limit

Same phone and clips, the settings of 14.6 as the base; each of the first three rows ran twice.

| Setting | Pass median · 90th pct. | Passes over 1 s | CPU s per audio s | Encoder · search time, all passes |
|---|---|---|---|---|
| Base: 2 threads for all three sessions | 284–296 · 489–513 ms | 0 | 0.771–0.776 | 30.8–31.3 s · 5.8 s |
| One thread for decoder and joiner | 257–277 · 452–471 ms | 0 | 0.596 (both runs) | 30.0 s · 5.2 s (both) |
| Spinning off | 528–536 · 834–838 ms | 1–2 | 0.741–0.756 | 42.8–43.7 s · 6.1–6.5 s |
| Both | 536 · 833 ms | 1 | 0.749 | 44.8 s · 5.0 s |

- **One thread for the decoder and joiner is now the default**: 23 % less CPU (0.596 against
  0.771–0.776), a pass no slower, the same error counts (9 of 353 clip by clip, 12 in the joined
  dictation, in the two base runs and the two with one thread). The second thread of those two sessions only spun.
- **Spinning stays on.** With it off the encoder's time rises from 31 to 43–45 s although the
  engine makes fewer passes (97–99 against 126), a pass takes nearly twice as long, and the
  CPU time is about the same.

**The segment limit** (the pack's `maxSegmentSeconds`; base settings; joined dictation with
no gap between the clips unless said):

| Limit | Segments (forced) | Word errors | Interim pass median · 90th pct. · max | Closing step median · max | CPU s per audio s |
|---|---|---|---|---|---|
| 10 s (two runs) | 14 (13) | 12 | 367–381 · 546–557 · 604–613 ms | 825–862 · 930–955 ms | 0.753–0.760 |
| 15 s | 9 (8) | 10 | 479 · 823 · 948 ms | 1,187 · 1,282 ms | 0.890 |
| 20 s | 7 (6) | 12 | 553 · 1,131 · 1,313 ms | 1,550 · 1,612 ms | 1.010 |
| 20 s, 1 s gap between clips | 18 (0) | 8 | 348 · 549 · 851 ms | 491 · 780 ms | 0.769 |
| 10 s, 1 s gap (14.5, earlier settings) | 19 (3) | 9 | | | |

- A longer limit means fewer forced cuts but did not mean fewer errors (12, 10, 12), and it
  makes every pass on a long sentence slower: at 20 s one interim pass in ten is over 1.1 s
  and the closing step takes 1.5 s. With pauses in the speech the limit hardly matters (no
  forced cut at 20 s, three at 10 s, 8 against 9 errors).
- Not changed: the limit stays 10 s. 15 s is a candidate for a pack on fast phones only; the
  Sagas' slower cores and a person speaking would have to be measured first.
- One sample each for 15 s and 20 s, and the phone warmed from 22 to 29 °C over the series; the
  repeated rows were run at both ends of it and agree.

### 14.8 A second phone: Saga (Snapdragon 8+ Gen 1, Android 14)

The same APKs' successor (the defaults of 14.7), the same 18 clips, the Saga at `.202`, one
process per row, no audio played. Its fastest core runs at 3.19 GHz, so this is a second fast
phone and a second vendor, not a slow one. The phone warmed from 28 to 36 °C over the eight runs.

| | Peel, default (three runs) | Peel, first default (1 thread, arena off) | Moonshine tiny as shipped (two runs) |
|---|---|---|---|
| Word errors, clip by clip · joined dictation | 9 · 12 | 9 · 12 | 14 · 17 |
| Pass median · 90th pct. · max | 126–138 · 217–242 · 348–395 ms | 167 · 322 · 531 ms | 95–97 · 133–138 · 289–291 ms |
| Final pass of a clip, median | 200–216 ms | 305 ms | 74–81 ms |
| Joined dictation: interim pass median · max | 145–159 · 269–287 ms | 198 · 533 ms | 119–121 · 563–567 ms |
| Joined dictation: closing step median · max | 324–356 · 342–380 ms | 463 · 502 ms | 776–783 · 1,139–1,154 ms |
| CPU s per audio s, clip by clip | 0.292–0.326 | 0.217 | 0.222–0.226 |
| Peak process memory | 427–430 MB | 741 MB | 559–561 MB |
| Load | 528–542 ms | 516 ms | 161–163 ms |

- **The text is the same as on the Pixel**: 9 and 12 errors for Peel, 14 and 17 for Moonshine
  tiny, 13 forced cuts of which 13 in mid-speech, 44 marks and 24 capitals in the field.
- **No pass is near a second on this phone** for either engine. Moonshine tiny is the faster
  one per pass here (95–97 against 126–138 ms) and uses less CPU (0.22 against 0.29–0.33),
  the reverse of the Pixel; Peel is the faster one where a 10 s segment closes (324–356
  against 776–783 ms), as on the Pixel, and needs about 130 MB less memory.
- **Memory with the default**: three rounds of the clips peak at 431 MB in every round; native
  heap 11 MB after each of six closes and after 30 s rest (process 205 MB before the load, 301
  MB after the rest, the same as after a Moonshine run).
- **The first default is worse here too, and differently**: slower passes as on the Pixel, and
  a peak of 741 MB with 534 MB still in the process after close, against 468–479 MB peak on
  the Pixel with the arena off. One run; not explained (the two phones' system allocators
  differ). It is no longer the default, so it was not followed up.
- **Two search threads** made no measurable difference here: 0.340 CPU s per audio s against
  0.292–0.341 for one thread across four runs, the same pass times. The 23 % of 14.7 is the
  Pixel's.
- **Feature time is a debug-build artefact of the Pixel**: 0.2 s for 130 passes here against
  6.3 s for 126 on the Pixel, the same Kotlin code in the same debug APK. So the "features
  10 % of a pass" of 14.5 does not carry to other phones, and what a release build does on
  either was not measured.

Not measured in this run: a phone with slow cores (14.9), a release build, and a person speaking.
The Saga was put back as found: test app removed, its earlier debug build reinstalled (same
hash), install-verifier setting unset, default keyboard unchanged.

### 14.9 A slow phone: Galaxy S8+ (Snapdragon 835, Android 9, 3.4 GB)

The same APKs as 14.8, the same 18 clips, an SM-G955U from 2017 at `.152`, one process per row,
no audio played. Its fast cores run at 2.36 GHz and its slow ones at 1.90 GHz. 1.7 GB was
available before each run, with 1.3 GB already in swap. The phone warmed from 27.7 to 34.3 °C
over the eight runs, and the last Peel run was slower than the first (below).

| | Peel, default (four runs) | Peel, first default (1 thread, arena off) | Moonshine tiny as shipped (two runs) |
|---|---|---|---|
| Word errors, clip by clip · joined dictation | 8 · 12 | 7 · 12 | 14 · 17 |
| Pass median · 90th pct. · max | 471–649 · 927–1,129 · 1,662–2,107 ms | 636 · 2,036 · 3,263 ms | 539–578 · 717–768 · 1,387–1,504 ms |
| Passes over 1 s | 4, 4, 19, 24 of 80–86 | 18 of 65 | 5, 4 of 112 |
| Final pass of a clip, median | 1,001–1,134 ms | 1,524 ms | 450–496 ms |
| Joined dictation: interim pass median · 90th pct. · max | 647–774 · 1,082–1,444 · 1,220–1,552 ms | 837 · 1,726 · 1,899 ms | 653–687 · 1,125–1,179 · 2,483–2,625 ms |
| Joined dictation: closing step median · max | 1,506–2,039 · 1,648–2,240 ms | 2,438 · 2,499 ms | 3,956–4,192 · 4,817–5,270 ms |
| CPU s per audio s, clip by clip · joined | 0.974–1.148 · 1.044–1.234 | 0.748 · 0.714 | 1.237–1.316 · 1.767–1.816 |
| Peak process memory | 373–380 MB | 348 MB | 374–380 MB |
| Load | 1,422–1,952 ms | 1,633 ms | 564–764 ms |

- **Both engines run, and neither was killed.** Every run finished; the process peaked at
  348–380 MB, below the other two phones' figures for the same engines.
- **Both engines cost about a whole core here.** Peel 0.97–1.15 CPU s per second of audio clip
  by clip, Moonshine tiny 1.24–1.32, and 1.77–1.82 in the joined dictation against Peel's
  1.04–1.23. On the Saga both were at 0.22–0.33.
- **Pass times are level; the segment close is not.** Clip by clip the medians overlap
  (471–649 against 539–578 ms) and Moonshine's 90th percentile is lower (717–768 against
  927–1,129 ms). Closing a 10 s segment takes Peel 1.5–2.0 s and Moonshine tiny 4.0–4.2 s, and
  Moonshine's slowest interim pass is 2.5–2.6 s against Peel's 1.2–1.6 s.
- **The text**: Moonshine tiny 14 and 17 errors, as on both other phones. Peel 12 in the joined
  dictation, as on both, and 8 clip by clip in all six rounds of the default (7 with the first
  default) where the other phones gave 9; one-shot decoding of the same clips gives 7. With
  fewer, slower passes the live text commits later, so the live result moves towards the
  one-shot one. With 1 s gaps: 9 errors, 3 forced cuts, closing median 1,188 ms.
- **Memory with the default**: three rounds peak at 379–380 MB; native heap 11 MB after each of
  six closes and after 30 s rest (process 171 MB before the load, 344 MB after the rest).
- **The first default is the slower one here as well**: a 90th percentile of 2.0 s and a 3.3 s
  maximum with one encoder thread. It used less CPU (0.75) and 25–32 MB less memory at the
  peak, and left 258 MB in the process after close against 372–383 MB. The 741 MB peak of 14.8
  did not recur.
- **Two search threads**: search time 4,953 ms for 104 passes against 6,192–6,651 ms for
  101–102 with one, pass median 472 against 471–493 ms, CPU 1.081 against 0.974–0.998 in the two
  cool runs of the default. One run; the saving of one thread is of the Pixel's size in CPU and
  costs no pass time here either.
- **Features are 1 % of a pass** (536 ms of 60.8 s over 102 passes), as on the Saga.
- **Heat or background load moved the Peel figures between runs**: 471 ms median and 4 passes
  over a second in the first run (27.7 °C), 649 ms and 24 in the last (34.3 °C); the memory
  run's three rounds between them gave 626, 566 and 514 ms. Moonshine's two runs (30.6 and
  33.5 °C) do not show it: 578 then 539 ms. The cause was not isolated.

What this says about the pacing rule (a pass waits twice the last pass's cost, 1–4 s): the
rule thinned Peel's live text here. The 18 clips (119.5 s) got 80–86 passes with the default and
65 with one encoder thread, against 112 on the Saga in every configuration; Moonshine tiny got
112 on both phones.

Still not measured: a release build, a person speaking, and a phone of this class under memory
pressure from other apps. The S8+ was put back as found: both test packages removed (it had no
debug build before), the release keyboard still the default keyboard, no setting changed.
The per-run log streams of this run did not stop with their runs, so each file under
`results/s8_transducer` also holds later runs' lines; the figures above come from the one
complete stream split by each run's start time (one process id per window, checked).

### 14.10 The same phone without the debuggable flag, and Peel's licence

**Non-debuggable build.** The benchmark is an instrumented test and runs against the debug
variant, so a release APK cannot carry it. For this run the debug variant was built with
`debuggable false` (a local edit, not committed; still not minified, so not the release binary)
and the package flags on the phone did not list `DEBUGGABLE`. Galaxy S8+ as in 14.9, 26.9 °C at
the start, the two engines alternating, two runs each.

| | Peel, default | Moonshine tiny as shipped |
|---|---|---|
| Word errors, clip by clip · joined dictation | 8 · 12 | 14 · 17 |
| Pass median · 90th pct. · max | 468–473 · 883–928 · 1,584–1,656 ms | 563–599 · 747–786 · 1,416–1,504 ms |
| Passes over 1 s | 5, 5 of 89 | 5, 5 of 112 |
| Final pass of a clip, median | 907–946 ms | 493–531 ms |
| Joined dictation: interim pass median · 90th pct. · max | 643–682 · 1,093–1,141 · 1,240–1,382 ms | 624–628 · 1,081–1,105 · 2,443–2,597 ms |
| Joined dictation: closing step median · max | 1,485–1,652 · 1,671–1,799 ms | 3,817–3,878 · 4,736–4,749 ms |
| CPU s per audio s, clip by clip · joined | 0.971–0.989 · 1.057–1.097 | 1.291–1.375 · 1.701–1.721 |
| Peak process memory | 342–345 MB | 349–351 MB |
| Load | 1,423–1,448 ms | 495–561 ms |

- **The flag changes nothing that matters.** Peel's pass median is 468–473 ms here against 471
  and 493 ms in the two cool debuggable runs of 14.9, Moonshine's 563–599 against 539–578 ms,
  and the texts and error counts are the same.
- **Only the Kotlin part moved**: Peel's search took 5,279–5,424 ms for 104 passes against
  6,192–6,651 ms for 101–102, and the features 460–480 against 523–536 ms. The encoder, which
  is native code, took 54.5–55.5 s against 54.1–55.3 s.
- **The process is about 30 MB smaller**: 145–146 MB before the load against 168–169 MB, and a
  peak of 342–351 MB against 373–380 MB, for both engines.
- **The slowdown of 14.9 did not recur**: Peel's second run, at 31.2 °C, was as fast as its
  first. 14.9's slow runs were at 33.4 °C and above; whether heat or something else on the
  phone caused them is still open.

So the ranking of 14.9 stands for a build without the debuggable flag. A minified release build
was not measured; R8 touches the same Kotlin code that moved by a second in 60 here.

**Licence (read 2026-12-30).** `BananaPeelLabs/peel-listen-1` is tagged `license:apache-2.0`,
its `LICENSE` file is the unmodified Apache License 2.0 text, and the repository has no `NOTICE`
file. Its card says the model may be used, changed and sold under that licence. The base model
`SpeedAudio261119/SpeedASR-v1-65M` is tagged `license:apache-2.0` as well. Apache-2.0 material
may be distributed with a GPL-3.0 app. A published pack has to carry the licence text and state
what was changed (the pack renames the three model files and adds `transducer.json`). The card
lists the training speech as CC BY 3.0/4.0, CC0 and public domain, with transcripts written by
an Apache-2.0 model; crediting those sources in the pack is not required of a redistributor of
the weights and costs nothing. The bundled `silero_vad.onnx` (MIT) is not used by this engine
and would not be in the pack.

## 15. Upstream check, 2027-01-01

Read from the Hugging Face API and the GitHub API on 2027-01-01. Nothing was run.

**TinyASR (`TelegramMessenger/TinyASR`, revision `688bb321…`, 2027-01-01 11:37 UTC).**

- **Licence: now Apache-2.0.** The `LICENSE` was the GPL version 3 text up to commit `fd84d0d9…`
  (2026-12-28, with a `LICENSE-EXCEPTION.md` for app stores) and is the Apache License 2.0 text
  from commit `044d057f…` (2026-12-29 12:40 UTC), which also deleted the exception file. The card
  says `license: apache-2.0` and its License section covers the quantised models and the float32
  checkpoints. The runtime repository `dkaraush/tinyasr` reports Apache-2.0 too. Sections 2, 3
  and 12 of this note call TinyASR GPL-3.0; that was so when they were read and is no longer.
  For this project the change matters little (a GPL-3.0 app could take either licence).
- **Model files: unchanged.** `models/en-ru-uk.tzf.gz` (33,400,935 B, sha256 `5215d4e6…`) and
  `models/en-es-it-pt.tzf.gz` (32,201,841 B, `7f2dcfcf…`) are the files of the first release
  (2026-12-17), the ones measured here. Every accuracy figure in this note still describes the
  published model.
- **New documents.** `models.json` (every downloadable file with the lowest library version
  allowed to load it; all at version 10) and `INTEGRATION.md` (build the Rust library with its C
  API, call it on Android "through a small JNI bridge", download rules, language list, language
  detection thresholds, the live-session event list). It states a loaded model takes "around
  120 MiB of RAM". The README now links a per-language benchmark page for all 75 languages.
- **Training code.** One change, to the Zipformer trainer (`lang_dec` load, train and export).
- **Runtime.** `dkaraush/tinyasr` merged a batch of live-session fixes on 2027-01-01 (a dropped
  first word, a cut sentence, a silent open region, chunked file onsets). Issue 72, the one
  the Summary and section 6 flagged for a keyboard (the open sentence growing without limit on a slow device),
  was closed the same day by pull request 171. There is no tagged release. Not re-measured.

**Peel Listen 1 (`BananaPeelLabs/peel-listen-1`).** Still at revision `e0b0d515…` of 2026-12-28,
the revision `scripts/build_voice_pack.py` pins. No change.

**What this changes.** The case for Peel as this app's English engine did not rest on licence
and is not weakened: the model files and so the measured accuracy are the same. Two of TinyASR's
costs are lower than they were: the integration is now documented by its authors, and the
slow-device defect is fixed upstream (unverified here). What still stands against it for
English is accuracy (sections 9.4, 9.5, 10.4) and a second native library next to ONNX Runtime.
What still stands for it is every language other than English (section 12).

## 16. TinyASR in the app's transducer engine, 2027-01-01

Built: the second search loop (`TinyAsrGreedySearch`), three `transducer.json` fields, engine
version 2 and `build_voice_pack.py --variant tinyasr-<language>`. Design and language table:
`docs/specs/voice-input.md`, "Offline transducer engine". Everything below ran on the dev phone
(load average 12 to 18, so the times are upper bounds) except the Pixel 8 Pro run at the end.

**Text against the reference.** The eleven packs (en es it pt de fr ko lt lv kk ky) were imported
through `VoicePackManager` and each transcribed its export's own test clip in one pass. Ten gave the
text of `scripts/research/stt/tinyasr_onnx_ref.py` exactly; Latvian lacked a stray closing quotation
mark the reference prints. Japanese, run from the download without a pack, wrote 弁当性 where the
reference writes 弁当せい. One clip a language shows the port is right, not how accurate a language is.

**The INT8 exports are unstable to tiny changes of their input.** Noise of 1e-6 on the reference's
features changed the Japanese text in 4 of 4 runs, 1e-4 the German one in 5 of 12 (a second check;
in the first, 12 runs at 1e-4 gave German 8 "Kovlum", 3 "Covlum" and 1 "Koblum", and 12 equal
Spanish texts). The app's features differ from the reference's by up to 3e-4, and the ONNX Runtimes
differ (1.21.1 and 1.26). So the differences above say nothing about the port, a clip's text may
change with the CPU or the runtime, and the engine tests allow two words (Korean and Japanese: one
character in ten) instead of comparing exactly.

**Live text.** The clips in 320 ms pieces: Spanish 10 partial results, 0 errors in 29 words; German
14 partial results, 0 errors in 18 words, both against the whole-clip text.

**The reference's features were 5 ms early.** `sherpa_zipformer_ort.py`'s numpy filterbank starts
frame `f` at `f·160 − 200` samples, Kaldi at `f·160 − 120`. Against kaldi-native-fbank's own output
(the `KaldiFbankTest` fixture) it was off by up to 7.4; with Kaldi's framing by 0.00044. With
the early framing one clip's text differed in three of the twelve languages (German "Koblum" for
"Kovlum", Japanese, Latvian), the same three that noise changes. The app's Kotlin features were right.
`KaldiFbank` in that script now has Kaldi's framing by default; only its 20M-Zipformer stream asks
for the early one, so that the published baseline (the two older notes) can be reproduced.

**Cost, whole clip, two threads** (features + encoder + search): Spanish 12.84 s of audio
34 + 520 + 92 ms; German 17.94 s 48 + 713 + 39 ms; French 10.2 s 23 + 358 + 31 ms. **Loading** took
4.9 to 5.5 s a pack. The encoder is the cause: opened alone in Python (ONNX Runtime 1.26, load
average 18) the Spanish one took 7.8 s with every graph optimisation off and 8.8 s with all on,
Peel's 1.3 and 1.9 s. The cause is at the end of this section; it decides how long the first
dictation waits.

**Scripts without spaces.** The Japanese clip live: no partial result had a stable word. The clip,
4 s of silence and the clip again in one segment: the second copy was missing from the final text.
So ja, zh-hans, zh-hant, th and lo got no pack that day; the end of this section has what changed.

**On the Pixel 8 Pro** (Android 17, nobody using it, battery 22.4 °C before and 29.9 °C after the
first two runs; debug build of `1703843f3`, the packs as first built, whose model files are the ones
in today's packs). `VoiceEngineDeviceBenchmark` as in section 14: each pack imported by
`VoicePackManager`, 80 Common Voice clips fed as files a second at a time (section 13's `cv-es` and
`cv-de`, 40 each, 530.4 s; no sound played), two threads, arena on. Each pack decoded all 80 clips;
only its own language's 40 are scored, offline, from the logged texts with section 13's normaliser
(the benchmark's own count folds accents away and is not used). Pass times and CPU are over all 80.

| | Spanish pack | German pack |
|---|---|---|
| Live text, errors · WER (S/D/I) | 33 of 432 · 7.6 % (29/3/1) | 54 of 431 · 12.5 % (41/5/8) |
| Reference script on this phone's CPU, whole clip | 34 (30/2/2) | 50 (39/4/7) |
| sherpa-onnx, section 13.3 | 33 | 54 |
| Pass median · p90 · max | 299 · 472 · 695 ms | 222 · 348 · 483 ms |
| Passes over 1 s | 0 of 488 | 0 of 492 |
| CPU seconds per second of audio | 0.557 | 0.439 |
| Features · encoder · search, all passes | 28.0 · 112.8 · 44.5 s | 28.1 · 93.6 · 18.6 s |
| Load | 6,791 ms | 6,616 ms |
| Process memory before load · peak | 307 · 732 MB | 307 · 697 MB |

No text held a `<...>` piece (this build did not yet filter them). German's search is cheaper than
Spanish's although its decoder is the larger: the durations skip frames. With `arena=off` the
Spanish pack peaked at 662 MB, its median pass was 381 ms and 12 of 425 passes took over a second
(max 1,300 ms), load 6,683 ms. Against section 14.6 (other clips, so only roughly comparable): the
peak is about 390 to 425 MB over the level before the load, where Peel's was about 270 MB and
Moonshine tiny's about 350 MB.

**The load is slow on the phone too**, 6.6 to 6.8 s. On the dev phone in Python (ONNX Runtime 1.26,
two threads, load average 11) the Spanish encoder opened in 6.0 and 6.3 s; saved in ONNX Runtime's
own format it opened in 4.1 s, with or without graph optimisation (Peel's encoder: 1.1 s and 0.9 s).
So neither parsing nor optimising is most of it.

**Most of it is ONNX Runtime's memory planner.** In 1.21.1's `core/framework/allocation_planner.cc`,
`ComputeSingleStreamReusePlan` calls `FindReusableTensor` for each node output, which walks a list
of free buffers with a lookup by name per entry. The TinyASR encoders have nearly 10,000 nodes (9,867
in the zipformer ones: en, es, it, pt, de, fr, zh-*; 9,687 in the zapformer ones: ja, th, lo…), and outputs
with symbolic shapes never match, so the list only grows and the work is quadratic. The search is
skipped when the session's execution mode is parallel, which needs at least two inter-op threads
(with one there is no inter-op pool and `inference_session.cc` goes back to sequential). It skips
`FindReusableInput` too, so nodes do not work in place either. On the CPU provider a parallel session
still runs the whole graph as one task, on a thread of the inter-op pool, while the calling thread
waits for it in `StreamExecutionContext::WaitAll`, `while (remain_tasks_.Get()) SpinPause();`: it keeps
another core busy for as long as the encoder runs.

Session creation in Python (ONNX Runtime 1.26, dev phone under other load, CPU seconds):

| Encoder | Sequential | Parallel, two inter-op threads |
|---|---|---|
| TinyASR Spanish | 5.6 | 2.5 |
| Peel | 1.0 | 0.7 |

In parallel mode the Spanish encoder took 1.22 s with no graph optimisation, 2.17 basic, 2.63 extended
and 2.65 with all. The output bytes were identical in every case, wall time and peak memory the same
within noise; CPU time was not compared then. It differs: Spanish encoder, 800 frames, 4 runs, all
spinning options off (same setup), sequential 1.22 s wall and 2.08 s CPU, parallel 1.20 s and 3.21 s, with the same output
checksum. The app's engine now creates the encoder session in parallel mode; the hint
`plan=reuse` gives sequential mode back and `opt=none|basic|extended` sets the optimisation level,
for comparisons. In the engine itself (1.21.1, JVM test on the dev phone, one load each, wall time,
all three graphs, other load running) the Spanish export loaded in 2,190 ms by default, 4,576 ms with
`plan=reuse` and 2,561 ms with `opt=basic`, with the same text each time. The Pixel figures above are
from before this change; the next paragraphs have the ones with it.

**Parallel mode on the Pixel 8 Pro, 2027-01-02.** Spanish pack, 40 Common Voice clips fed as files, one
fresh process per setting, debug build. Series 1 is build `7f5e0469d` (inter-op spinning still on), series 2
build `87fc4632d` (off), run in the order default, reuse, default, reuse while the phone was at thermal
status 1 with a load average of about 5 from other work: compare within a series only. Errors here
are the benchmark's own count.

| Series | Setting | load (ms) | median (ms) | cpuPerAudioS | peak (MB) | errors |
|---|---|---|---|---|---|---|
| 1 | default (parallel) | 5350 | 288 | 0.699 | 640 | 36/464 |
| 1 | `plan=reuse` | 9615 | 319 | 0.549 | 644 | 36/464 |
| 2 | default, first run | 5641 | 381 | 0.835 | 645 | 37/464 |
| 2 | `plan=reuse`, first run | 14390 | 382 | 0.632 | 632 | 37/464 |
| 2 | default, second run | 8152 | 384 | 0.854 | 639 | 37/464 |
| 2 | `plan=reuse`, second run | 14293 | 378 | 0.622 | 638 | 37/464 |

Series 1 as printed, with the optimisation levels:

```
default     load=5350ms median=288ms p90=458ms max=930ms errors=36/464 cpuPerAudioS=0.699 peak=640MB
plan=reuse  load=9615ms median=319ms p90=491ms max=764ms errors=36/464 cpuPerAudioS=0.549 peak=644MB
opt=basic   load=5548ms median=384ms p90=634ms errors=37/464 cpuPerAudioS=0.860 peak=656MB
opt=none    load=3808ms median=409ms p90=731ms max=1032ms over1s=1 errors=37/464 cpuPerAudioS=0.928 peak=644MB
```

Parallel mode loads 4.3 to 8.7 s sooner with the same errors and about the same peak memory, and costs
27 to 37 % more process CPU while dictating, in both series. Switching inter-op spinning off did not
change that, which fits the busy wait in `WaitAll`: that option only reaches the pool's own idle
threads. 5.3 to 8.2 s of load remain, graph parsing and optimisation on every load; `opt=none` loads
sooner, but every pass is slower, so it is not used.

So the default, parallel mode, is a trade of load time against CPU while dictating. The maintainer has
not decided it; `plan=reuse` is the other side. The direct fix would be sequential mode without the
buffer search: ONNX Runtime has a session option for it, `enable_mem_reuse`, but it is neither in the
Java API nor a configuration key.

Not done on 2027-01-01: a person speaking, the packs through a microphone, a second phone, the Chinese, Thai and Lao exports,
accuracy beyond sections 5, 9, 10 and 13, and a test of the recurrent decoder that runs on CI.

**Licence, checked at the pinned revisions.** All 16 export repositories have the GPL-3.0 text as
`LICENSE` and the tag `apache-2.0` in their model card; the metadata of the 12 encoders read here says Apache-2.0. Each card
names the checkpoint it was made from, at `TelegramMessenger/TinyASR` revision `7a22af6e…`, which
was under GPL-3.0 then; the same files (equal sha256) are in revision `688bb321…`, whose `LICENSE`
is Apache-2.0. That repository has no NOTICE file and names no copyright holder. The packs declare
GPL-3.0 and carry both texts.

**Scripts without spaces, 2027-01-02.** Live text in Japanese, Chinese, Thai and Lao is now committed
character by character (`SpeechUnits`; design and limits in the spec), and the five packs build, each
twice with the same sha256:

| Pack | Zip bytes | sha256 |
|---|---|---|
| ja | 72,644,150 | `4fafbd2a…` |
| zh-hans | 92,409,137 | `f49ac470…` |
| zh-hant | 92,409,137 | `2d5ad9c5…` |
| th | 70,518,742 | `d6261370…` |
| lo | 70,518,738 | `f6aa150d…` |

On the dev phone's JVM, each pack imported and its export's one test clip in one pass, characters
different from the reference script's text (letters, digits, vowel signs and tone marks): ja 2 of
35, th 3 of 126, lo 0 of 89, zh-hans 0 of 23, zh-hant 0 of 23. The same clips live, a second at a time,
against the engine's own one-pass text: ja 1 character different, th 1, lo 2, zh-hans 0, zh-hant 0. Characters committed after
each pass: ja 0, 4, 9, 14, 20, 27, 34 (of 34); zh-hans 0, 0, 0, 5, 7, 13, 18, 23, 26, 26 (of 26); th 0, 0, 0,
30, 46, 59, 70, 79 (of 101, the rest with the final pass); lo 0, 5, 6, 20, 20, 23, 49 (of 61, likewise);
zh-hant 0, 0, 0, 5, 7, 11, 18, 23, 26, 26 (of 26). What was committed only ever grew.

The Japanese clip, 4 s of silence and the clip again: in one session both copies are in the final text (4 of
70 characters different from the reference text twice), through the segmenter and the planner
they are two segments, equal to the reference text in letters and digits, with no space between them.

Other scripts are unchanged: `SpacedTextUnchangedTest` runs the split, stabilizer and planner against
a frozen copy of what they were before this change. It prints
`spaced text unchanged: 8000 dictations, 97035 hypotheses, 29719 passes that committed words`:
generated Latin, Cyrillic, Greek and Hangul dictations with revisions, hesitations, forced cuts and
manual edits, in three kinds of field, every hypothesis and editor operation equal. Its class comment
names the four kinds of input where a difference is intended. Not done: a speaker, any accuracy
figure for these languages, a reader who knows them.

**The same packs on the Pixel 8 Pro** (2027-01-02, build `7089a734e`; ja, zh-hans and th). Three clips, each
export's own test clip, as one dictation with 2 s of digital silence between them, through
`SegmentedRecognizer` and the planner, and each clip alone in 1 s chunks:

- Chinese alone: `这并不是告别，这是一个篇章的结束，也是新篇章的开始。`, equal to the reference. In the dictation it was cut at
  its own pause into `这并不是告别。` and `这是一个篇章的结束，也是新篇章的开始。`; the field held them with no space between.
- Japanese alone: `うちの中学は弁当製で持っていけない場合は50円の学校販売のパンを買う。` The reference has `せい` where this has `製`
  (in the dictation `性`).
- Thai alone: `แจเนียล เลนชั้น ผู้เชี่ยวชาญด้านโรคภัยประจําสหประชาชาติแถลงว่าเป็นไปได้ที่การระบาดของโลกในครั้งนี้เกิดจากเจ้าหน้าที่รักษาความสงบ"` The
  reference has `เลนเชิญผู้` where this has `เลนชั้น ผู้`.

| | ja | zh-hans | th |
|---|---|---|---|
| Load | 7203 ms | 9055 ms | 8052 ms |
| Peak process memory | 582 MB | 622 MB | 593 MB |

No pass took over 1 s. Clips of the other two languages give nonsense in each pack, as expected. lo
and zh-hant were not run on the phone, and no accuracy was measured.

**Inter-op spinning.** The encoder's parallel mode gives its session a second pool that runs one task
a pass. Its idle threads no longer spin; the intra-op threads do as before. The thread that calls the
encoder still spins while it waits (above), which no option switches off.

**After an independent review, 2027-01-02.** A boundary behind Latin words or digits inside text without
spaces was searched as in text of words, three places at most: `昨日は大学で iPhone 15` committed and then heard as
`昨日は新しい市立大学で iPhone 15 を買った。` came out as `昨日は大学で iPhone 15大学で iPhone 15 を買った。`. What stands before the
boundary decides now. And `今日は。` followed by `今日は「雨」だ。` lost its opening bracket.

## Sources

- GitHub API, 2026-12-29: `dkaraush/tinyasr` (repository, forks, issues 38 and 72, compare
  against forks), repository search for "tinyasr", `k2-fsa/sherpa-onnx` issues 4607 and 4637 and
  pull requests 4610, 4611, 4638, 4641, `rustemar/voice-keyboard` (tree, `tools/local-asr/`,
  releases), `istupakov/onnx-asr`.
- Hugging Face API and model cards, 2026-12-29: `TelegramMessenger/TinyASR`, the models listing
  it as base model, `istupakov/tinyasr-onnx`, `csukuangfj/sherpa-onnx-tiny-asr-zipformer-en`
  and `-en-int8`, `amx-community/TinyASR-GGUF`, `BananaPeelLabs/peel-listen-1`,
  `SpeedAudio261119/SpeedASR-v1-65M`, `sahilmahendrakar/Earlybird-29M`, `freyavoice/miskal-en`,
  `FermionResearch/Phonon-Nano`, `voxnexusai/VoxNexus-ASR-en-24M-v1` (metadata only),
  `CohereLabs/cohere-transcribe-2.0-nano`, `ai-sage/GigaAM-v4`, `FeanorLabs/Kirinki-110M`.
- Second round: Hugging Face listings `models?other=base_model:quantized:…` for both base
  models (browser and API), cards of `JustACluelessKidAtSchool/TinyASR-en-sherpa-onnx`,
  `chaikas/tinyasr-winzap`, `infosave/TinyASR-cmf`; `k2-fsa/sherpa-onnx` master
  (`c-api/docs/offline-asr.dox`, `csrc/offline-recognizer-transducer-impl.h`), pull request
  4641, releases `nightly` and `v2.0.4`; Peel's `config.json`, `low-memory.cfg` and
  `peel_listen.py`.
- Section 15: Hugging Face API (model info, commit list, file tree, `LICENSE` at two revisions,
  `INTEGRATION.md`, `models.json`) for `TelegramMessenger/TinyASR` and `BananaPeelLabs/peel-listen-1`;
  GitHub API for `dkaraush/tinyasr` (licence, commits, issue 72, pull request 171), 2027-01-01.
- Section 16: `k2-fsa/sherpa-onnx` `scripts/tiny_asr/test_onnx.py` at commit
  `97df3ce0e78f33b742f9b309a669c6973e581484`; the export repositories and revisions in
  `scripts/tinyasr_pins.json`, 2027-01-01.
- Section 14.10: Hugging Face API for `BananaPeelLabs/peel-listen-1` and
  `SpeedAudio261119/SpeedASR-v1-65M` (licence tags, file lists), Peel's card and `LICENSE`,
  2026-12-30.
- `docs/research/2026-12-29-tinyasr-benchmark.md` for every figure marked "first note".
- Section 12: Hugging Face API (file sizes and tags) for `moonshine-ai/moonshine-voice-assets`,
  `csukuangfj` and `csukuangfj2` sherpa-onnx exports, `alphacep`, `Banafo/Kroko-ASR`; Moonshine's
  `docs/models/available-models.md`; README of `Feanor-Labs/kirinki`; card of
  `soniqo/Parakeet-EOU-120M-ONNX-INT8`.
