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

## Summary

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
- `docs/research/2026-12-29-tinyasr-benchmark.md` for every figure marked "first note".
