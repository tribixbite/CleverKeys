# Voice input (on-device speech to text)

## Feature Overview
**Feature Name**: Voice input — offline dictation inside the keyboard
**Priority**: P1
**Status**: Implemented, ships in 2.0.0 (engine, pack format, import, IME wiring and settings
2026-10-29; the pack is on the `langpacks` release since 2026-10-29; endpointing 2026-10-31;
one field per period, threads and microphone ownership 2026-12-24). Device checks done are
recorded below; Phase 3 lists what was not checked on a device)
**Target Version**: 2.0.0 (maintainer decision 2026-10-29; first proposed for 2.1.0)

### Summary
A `voice_input` key/command records from the microphone while the keyboard is visible and types
what was said, using a speech model the user imports as a **voice pack** (a ZIP from the
`langpacks` GitHub release, imported with the file picker like a language pack). Recognition runs
on the ONNX Runtime the app already ships; no audio is stored and nothing leaves the device.

### Motivation
Users asked for dictation without switching to another voice IME. The research notes
`docs/research/2026-10-28-whistle-offline-stt.md` and
`docs/research/2026-10-28-stt-engine-deep-dive.md` measured three FLOSS engines on the app's exact
ORT 1.21.1 natives and recommended **Moonshine v2 tiny-streaming** (MIT weights and runtime,
incremental encoder, partial after 1.0 s, commit after 2.0 s, ~45 MB of official quantised
graphs, ~112 MB steady RSS with the ORT arena off — the app later turned the arena ON for speed,
see NFR-1 and research §6.7.1).

### Maintainer decisions (2026-10-29)
1. Engine: Moonshine v2 tiny-streaming.
2. The model is an **opt-in import** from the `langpacks` release; the app keeps **no INTERNET
   permission**.
3. **No microphone permission is requested** until the user turns voice input on or imports a
   voice pack. (`RECORD_AUDIO` is declared in the manifest — `<uses-permission>` is static — but
   a dangerous permission is only *granted* through a runtime request, which happens only then.)
4. The code is **modular**: the engine will be replaced (Moonshine v3 or a successor). Swapping
   it is a new engine class, one registry entry and a new pack — nothing else changes.

## Requirements

### Functional Requirements
1. **FR-1** Engine abstraction (`stt/SpeechEngine`): load from a pack directory, open sessions,
   accept 16 kHz mono float PCM, emit partial and final hypotheses with stability information,
   cancel, close, report memory.
2. **FR-2** `SpeechEngineRegistry` resolves a pack's manifest `engine.id` + `engine.version` to a
   factory. Unknown id or an engine version outside the supported range is refused with "This
   voice pack needs a newer version of CleverKeys".
3. **FR-3** Voice pack format (manifest v1, below), SAF import with streamed extraction, per-member
   and total size caps, sha256 of every declared file, atomic install/replace, rollback,
   crash recovery and localized refusal messages — reusing `LanguagePackSwap` and the shared
   bounded extraction of the language-pack importer.
4. **FR-4** `voice_input` key and command (command palette, Short Swipes, extra keys). Tapping it
   starts listening; tapping again (or the bar's ✕) stops. A partial hypothesis is shown as
   composing text, stable words are committed.
4a. **FR-4a** Voice keys (2026-10-30, maintainer report: with a pack installed the mic key
   still offered only Google's voice IME, and with that disabled said "No voice typing app
   installed"). One rule, `VoiceKeyRouting`, applied by `VoiceImeSwitcher.onVoiceTypingKey` /
   `onVoiceChooserKey` for both `voice_typing` (the mic key and default extra key) and
   `voice_typing_chooser` (its long press):
   - built-in **ready** = voice input switched on AND a usable pack installed (the microphone
     permission is not part of it; the built-in path asks for it);
   - `voice_typing`: built-in when ready; otherwise the remembered system voice IME (chooser on
     first use or when the IME set changed, as before); with neither, the built-in path, whose
     bar message says what is missing ("Voice input is off…" / "No voice pack installed…") and
     opens Settings → Voice input on a second tap — the old dead-end dialog is gone, and the mic
     key is no longer hidden after a failed press;
   - `voice_typing_chooser`: a chooser only when there are two or more entries — "CleverKeys
     voice (offline)" first when ready, then every system voice IME; a single entry is taken
     directly; none goes to the built-in path. Picking a system IME is remembered for
     `voice_typing` while the built-in engine is not ready.
   Tests: `VoiceKeyRoutingTest` (pure, every combination).
4b. **FR-4b** A voice key in a letter's corner must not hijack word swipes (2026-10-30: the
   default extra-key placement put the mic on `a`; `Pointers.onTouchMove` fired Event subkeys
   as soon as the finger moved `swipe_dist_px` toward them, so "acid"-shaped swipes became voice
   presses and, held, the chooser dialog, over a trail that was never cleared). A gesture that
   may still be a word swipe (letter start, swipe typing on, not "short swipes only") leaves
   Event subkeys to the release; the eager path that remains (space-bar switches) resets the
   recognizer; a first finger down drops any press whose release never arrived. Tests:
   `PointersEventSubkeyWordSwipeTest` (mock).
5. **FR-5** Field policy: ordinary editors get composing partials + committed finals with
   auto-space and sentence capitalisation; blind REMOTE and TERMINAL editors receive **append-only
   final text** (no composing span, no rewrite); the keyboard's own inline fields (clipboard
   search/editor/tag, emoji and GIF search) receive final text through the inline-field path;
   password fields refuse dictation.
6. **FR-6** Settings → Voice input (off by default): enable switch, import/remove pack, pack
   name, size, engine, languages and licence/NOTICE. Turning it on or importing a pack is the
   ONLY moment the microphone permission is requested, via a transparent activity.
7. **FR-7** Denied permission → voice stays off and the section/bar explains why; "don't ask
   again" → a button opens the app's system settings page. One policy for Settings and the
   keyboard (`MicPermissionGate`, 2026-10-30): `afterRequest(granted, rationaleBefore,
   rationaleAfter, rememberedBlocked)` (recorded by `MicPermissionAnswer`) reads every answer the
   same way (GRANTED turns voice on; DENIED toasts; BLOCKED → remember it and explain with "Open
   app settings"). BLOCKED is a rationale that was shown before the request and is gone after it,
   or no rationale either side while a block is already remembered; no rationale either side with
   nothing remembered is a prompt dismissed with Back, which Android does not record as a denial
   (2026-12-10; before that a Back after a pack import read as "blocked"). The Settings switch and a pack import
   ALWAYS ask Android, even when the app remembers a block — the remembered state goes stale when
   the user changes the permission in system settings (Saga 2026-10-30: the switch then neither
   prompted nor responded), and a real block is answered at once without a prompt, which opens
   the "Microphone access is blocked" dialog (App info → Permissions → Microphone → Allow). The
   switch stays off until the permission is granted; coming back from App info with it granted
   turns voice input on (`turnOnAfterAppSettings`), and a granted permission clears the
   remembered block. The keyboard's voice key keeps trusting the remembered block (asking would
   flash an activity over the app being typed in): it explains in the bar and a second press
   opens App info; when its own request is refused without a prompt, `MicPermissionActivity`
   shows the same dialog as Settings.
8. **FR-8** Capture only while listening; stop on keyboard hide, field change, editor switch,
   `onDestroy`, cancel; cancel (✕, keyboard hide) discards uncommitted (composing) text. A field
   change ends the period WITHOUT any text operation (`VoiceEvent.FieldChanged` →
   `VoiceAction.Release`): the old field already finished its own composition on blur (Chrome
   and EditText keep the underlined words; the keyboard cannot reach that field any more), and
   the connection now belongs to the new field, where a clear would replace its selection.
   - **One field** (2026-12-24): a period is bound to the field it starts in
     (`VoiceHost.fieldToken`: the connection plus the editor's package, field id and input type;
     for the keyboard's own fields, which field and which session of it). The token is compared
     before the microphone opens and before every write; another field ends the period with no
     write. `onStartInput` of a new editor ends it too, as an editor without an input view never
     reaches `onStartInputView`. `VoiceInputBridge.apply` also asks again on every write and never
     writes into a password field, nor into the app while an inline field owns typing.
   - **An inline field takes over** (clipboard search/edit/tag, emoji or GIF search opened): a
     dictation into the app ends and its underlined words stay as text. A dictation into an inline
     field ends when that field closes or another replaces it.
   - **The user edits while dictating** (a key, a paste, a swiped word, a custom short swipe): the
     underlined words become ordinary text *before* the edit (`VoiceTextOp.FinishComposing`; the
     edit would replace them) and the period goes on, also while it is finishing after a stop. For
     the rest of that segment only confirmed words are written, without a new underline; spacing
     and case follow the field's text read again after the edit.
   - **The user selects text** in the middle of a phrase, with the underline gone: the period ends
     without a write, since the next word (or a cancel's clear) would replace the selection.
9. **FR-9** TalkBack: the key's content description carries the state; start/stop/cancel and
   errors are announced; partials are not announced.
10. **FR-10** Endpointing (2026-10-31): a listening period is split into **speech segments** at
   pauses, each recognised by a fresh engine session and committed when it ends, so dictation is
   no longer cut at the engine's coherent length (Moonshine v2 tiny loops past ~40 s; the keyboard
   used to stop at 30 s) and the cost of a recognition pass no longer grows with the period.
   - Engine-neutral, in `stt/`: `SpeechSegmenter` (energy VAD) → `SegmentedRecognizer` (one
     `SpeechSession` per segment) → `VoiceEvent.SegmentFinal` → `VoiceTextPlanner.onSegmentEnd`.
     An engine only declares `SpeechEngine.maxSegmentSeconds` (default 30; Moonshine 20).
   - Approach of the official Moonshine runtime (`core/voice-activity-detector.cpp`, MIT):
     512-sample (32 ms) hops, a 0.512 s look-behind in front of each segment, a maximum segment
     length. That runtime scores hops with the Silero VAD model, which the pack format does not
     carry; here a hop is **voiced** when its RMS level is ≥ 12 dB above the noise floor and above
     −50 dBFS; the floor is the quietest hop of the last 3 s (minimum statistics; speech has quiet
     hops every few hundred ms, so the floor follows the room), primed at −60 dBFS so a user who
     talks at once is heard at once.
   - A segment **opens** when 4 of the last 8 hops are voiced (a click does not open one) and
     starts with the look-behind; it **ends** after 0.6 s (19 hops) without a voiced hop — the
     silent hops are included so the engine can finish the last word. Silence between segments
     reaches no engine (no cost, nothing to hallucinate on).
   - **Bound**: in the last 2 s before `maxSegmentSeconds`, hops are held back; a pause there
     ends the segment as usual; reaching the bound cuts it after the quietest held hop (level
     averaged over three hops) and the remaining held hops start the next segment at once
     when any of them is voiced. Only silence left over opens no segment (2026-12-24: it was decoded
     as one); it becomes the pre-roll, and one voiced hop within the hangover opens the next.
     Nothing said is lost or sent twice at a boundary (`SpeechSegmenterTest`). Partials pause for at
     most those 2 s, only in continuous speech approaching the bound.
   - **Text**: each segment's final is committed (TEXT fields: its composing tail becomes
     committed text); the next segment's spacing and capitalisation are decided from the text
     before the period plus everything the period committed — one space between segments, none
     doubled with "auto space after a suggestion" (that space follows each segment), a capital
     only after `.`/`?`/`!` (the engine punctuates), the engine's capital undone mid-sentence.
     Blind/remote fields still receive finals only, appended; the planner knows its own text there
     without reading the field, so segments are separated by one space.
   - **Limits** (`VoicePeriodLimits`): a period stops by itself after **5 minutes** or after
     **10 s without speech** (before the first word or since the last segment ended); the user's
     tap, cancel, keyboard hide and field change stop it as before. The buffered microphone ends
     the period if 70 s of audio are queued unread (a recogniser that is not catching up).

### Non-Functional Requirements
1. **NFR-1** Performance: ≤ 1 s chunks (1.0 s chunks proved the floor for two-pass agreement),
   decoding off the main thread, CPU EP with ORT's arena ON for the streaming sessions (since
   2026-11-05; it is freed when the idle engine is released; XNNPACK is not used, research §6.7.1), intra-op threads
   2. Session load from `.ort` files (0.3–0.8 s measured on the JVM).
2. **NFR-2** Privacy: no audio file is written; PCM lives in memory for the session only; the
   app has no network permission.
3. **NFR-3** Reliability: a pack can never be half-installed (manifest copied last, swap renames);
   an engine failure ends the session with a bar message, never a crash.
4. **NFR-4** APK size: the model is never in the APK (pinned by `SttArchitectureDriftTest`).

## Technical Design

### Architecture
```
 voice_input key / command
        │  KeyValue.Event.VOICE_INPUT → KeyboardReceiver → service.voiceInput
        ▼
 VoiceInputController (Android; stt/)
   ├─ MicPermissionGate (pure) ── MicPermissionActivity (transparent, requests RECORD_AUDIO)
   ├─ VoicePackManager (pure JVM over files/voicepacks/) ── VoicePackManifest (pure)
   ├─ SpeechEngineRegistry (pure) ──► SpeechEngineFactory ──► SpeechEngine ──► SpeechSession
   │                                    ├─ stt/moonshine/MoonshineV2StreamingEngine (ONLY place
   │                                    │  that knows Moonshine: five .ort graphs + tokenizer.bin)
   │                                    └─ stt/transducer/OfflineTransducerEngine (research branch,
   │                                       2026-12-30: three .onnx graphs + tokens.txt; pack built, not published)
   ├─ AudioCapture (AudioRecord, 16 kHz mono, VOICE_RECOGNITION) — only while listening
   ├─ VoiceSessionMachine (pure state machine)
   └─ VoiceTextPolicy (pure) ──► VoiceHost.apply (VoiceInputBridge): app InputConnection | inline field
 SuggestionBar voice mode: "Listening…" + partial text + ✕ cancel
```

### Swapping the engine (the modularity contract)
- `stt/` owns the interfaces, the registry, the pack format and every policy; it is
  engine-neutral.
- `stt/moonshine/` holds the only Moonshine code. `SttArchitectureDriftTest` fails when any file
  outside `stt/moonshine/` refers to `stt.moonshine` or `Moonshine`, except the one registration
  line in `stt/SpeechEngineRegistry.kt`.
- `stt/transducer/` is held to the same rule on the research branch
  (`theRegistryNamesTheTransducerEngineExactlyOnceInCode`).
- A new engine: add `stt/<engine>/<Engine>.kt` implementing `SpeechEngineFactory`, add one entry
  to `SpeechEngineRegistry.DEFAULT_FACTORIES`, publish a pack whose manifest names the new
  `engine.id`. Old packs keep working while their factory is registered; a pack for an engine
  this build does not know is refused with the "newer CleverKeys" message.

### Voice pack format (manifest v1)
```json
{
  "kind": "voice",
  "format": 1,
  "id": "en-moonshine2-tiny",
  "name": "English (Moonshine v2 tiny streaming)",
  "version": 1,
  "engine": { "id": "moonshine-v2-streaming", "version": 1 },
  "languages": ["en"],
  "sampleRate": 16000,
  "minAppVersionCode": 0,
  "files": [ { "path": "encoder.ort", "sha256": "…", "size": 7675440 }, … ],
  "license": "MIT",
  "attribution": "Moonshine v2 tiny-streaming © 2025 Useful Sensors, Inc. (dba Moonshine AI), MIT",
  "source": "https://huggingface.co/moonshine-ai/moonshine-voice-assets/tree/<rev>/model/tiny-streaming-en/quantized_26_08_21"
}
```
Plus `LICENSE` and `NOTICE.txt` members. Rules (`VoicePackManifest.parse`):
- `kind` must be `voice` (a language pack imported here is refused, and vice versa: the language
  importer requires `dictionary.bin`); `format` must be 1.
- `id` is the install directory and must match `LanguagePackSwap.VALID_PACK_CODE`.
- `files`: 1–32 entries, flat names (`[A-Za-z0-9._-]`, no leading dot), unique, lowercase hex
  sha256, positive size ≤ 128 MiB each; total ≤ 256 MiB. Every file must be present with the
  declared size and hash; undeclared members other than `manifest.json`, `LICENSE`,
  `NOTICE.txt` are dropped.
- `sampleRate` must be 16000 (the only capture rate). `minAppVersionCode` above the running
  version → "needs a newer CleverKeys".
- `license`/`attribution`/`source` are trimmed and capped at 2,000 chars; `NOTICE.txt` and
  `LICENSE` at 64 KiB.
- Archive: ≤ 48 entries, ≤ 300 MiB extracted, extraction streamed in 8 KiB chunks.

The engine checks its own files at load (Moonshine: the eight files below must be present and
`streaming_config.json` must parse); the integrity of every byte was established at import. The
importer's hashes say nothing about what the numbers in those files ask for, so the engine bounds
what they make it allocate (2026-12-24): config ≤ 64 KiB and `tokenizer.bin` ≤ 16 MiB, checked
before reading; ≤ 262,144 tokens, empty slots included; each frontend state of 1–6 dimensions and
≤ 16,777,216 values; `max_seq_len` ≤ 4,096; `bos_id`/`eos_id` inside the vocabulary. The published
packs are far below all of them (`MoonshinePackLimitsTest`). Running out of memory while loading is
"pack unreadable", in a recognition pass "engine error" and the model is freed.

**Security note.** Unlike the CTC swipe encoders (`CtcPackModel`), the voice-pack model hashes
are NOT pinned in the APK: the engine is meant to be swappable by pack, and a future model must
not need an app release. The trust decision is the user's (they choose the file); the pack's own
sha256 list proves integrity, not origin. ORT parses the graphs in-process; a hostile `.ort` is
the same attack surface as any ONNX model the user loads. Recorded as an open question.

### Moonshine v2 tiny-streaming pack (`voicepack-moonshine-v2-tiny-en.zip`)
Files, from `moonshine-ai/moonshine-voice-assets` revision
`0bf2f2e5aff22e6fbba4300b00a4e00bbc4f8aae`, `model/tiny-streaming-en/quantized_26_08_21/`:
`frontend.model.ort` (23,344 B) + `frontend.weights.ort` (2,093,464; its outputs are fed to the
frontend as extra inputs, as the official runtime does), `encoder.ort` (7,675,440),
`adapter.ort` (1,319,664), `cross_kv.ort` (1,287,544), `decoder_kv.ort` (32,583,720),
`tokenizer.bin` (249,974), `streaming_config.json` (509). Built by
`scripts/build_voice_pack.py` (hashes pinned in the script; output under `build/voicepacks/`).

Runtime (port of `core/moonshine-streaming-model.cpp`, MIT):
frontend (audio chunk + 5 carried states → 50 Hz features) → encoder over a sliding window of
`16·depth` past frames, keeping frames older than `total_lookahead` (16) as stable →
adapter (`pos_offset`) → memory → `cross_kv` → `decoder_kv` greedy decode with the previous
pass's tokens re-verified in one call (speculative prefix), `max_tokens = ceil(sec · 6.5)`.
The frontend graph rejects a chunk shorter than one 5 ms hop (80 samples). Only the final
pass can be that short (a stop flushes a partial segmenter hop), so `runFrontend` pads such a
chunk with silence (2026-11-05).
Stability: words two consecutive passes agree on are stable (`HypothesisStabilizer`, engine-
neutral); the final pass (stop) makes everything final.

### Moonshine v2 small-streaming pack (optional, `voicepack-moonshine-v2-small-en.zip`, 2026-11-05)
Same revision and runtime as tiny, `model/small-streaming-en/quantized_26_08_21/`, built with
`scripts/build_voice_pack.py --variant small`: `frontend.model.ort` (26,944 B),
`frontend.weights.ort` (7,769,464), `encoder.ort` (44,148,576), `adapter.ort` (2,870,368),
`cross_kv.ort` (5,356,536), `decoder_kv.ort` (81,878,600 = 78.1 MiB, the largest file),
`tokenizer.bin` (249,974, identical to tiny's), `streaming_config.json` (512: depth 10, encoder
620, decoder 512). 142,300,974 B of files (135.7 MiB, inside the 128 MiB per-file and 256 MiB
total caps); the ZIP is 142,193,602 B, sha256 `f75cd82a9b23f9f1545fdf651bdbe4bfd098524bdb869259d18bdbc9e8b29d74`
(reproducible; every file hash equals the Hub's LFS oid). `decoder_kv_with_attention.ort` is not
packed (alignment output, unused). No app code is specific to it: the engine sizes itself
from `streaming_config.json`. On the `langpacks` release since 2026-11-05 (with its `.sha256`;
the downloaded asset was re-hashed), marked experimental, tiny still the recommended default.
- JVM, app engine on ORT 1.21.1 (`MoonshineV2StreamingEngineTest -PvoicePack=<small zip>`): 8/8;
  WER 2/125 on the eight 5 s clips (tiny: 5/125), 7/228 on the 88 s long dictation through the
  segmenter, 0/57 on 24 s; load 686 ms. Pass times on this run are not usable (load ≈ 17).
- emulator.wtf Pixel 7 API 34 (x86_64 ORT), `VoiceInputInstrumentedTest
  -e voicePack voicepack-moonshine-v2-small-en.zip`: 4/4, 1/31 errors on the 11.1 s sample
  (tiny 1/31). Compute 11,244 ms for 11.1 s of audio fed at once (tiny 3,769 ms); load 7,973 ms
  (tiny 1,673). An emulator is not a phone; the phone figures are still owed.
- Device (Saga, 2026-11-05, below "Device test 2026-11-05"): 387 ms median pass as shipped (tiny
  168), 3 of 112 passes over 1 s; through a real microphone 9–10 errors in 228 words (tiny 18–19).
- With tiny and small both installed, `activePack` takes the first by NAME, i.e. small
  ("English — Moonshine v2 small…" sorts before "…tiny"). There is no choice in Settings; the
  user removes one to switch (Open Questions 4; roadmap: plan doc §3.2).

### Offline transducer engine (`stt/transducer/`, research branch 2026-12-30, no pack published)
A second engine, id `zipformer-transducer-offline`, for icefall/k2 Zipformer transducer exports
(built for Peel Listen 1: English, 46 MB, writes its own punctuation and capitals; since
2027-01-01 also for sherpa-onnx's exports of TinyASR, one language a pack). Not in a
release; registered on `agent/tinyasr-bench` only. Evidence and numbers:
`docs/research/2026-12-29-tinyasr-ecosystem-and-new-models.md` sections 11–14 and 16.

Pack files: `encoder.onnx`, `decoder.onnx`, `joiner.onnx`, `tokens.txt`, `transducer.json`
(`contextSize`, `vocabSize`, `inlineMarks`, `minSeconds`, `maxSegmentSeconds` 2–30 with 10 when
omitted, optional `features`; every number bounded in `TransducerConfig`). Three more fields, all
optional, choose the search loop; a file without them (Peel's) means what it always did:

| Field | Default | Meaning |
|---|---|---|
| `search` | `stateless` | `stateless`: `TransducerGreedySearch`. `tinyasr`: `TinyAsrGreedySearch`. Anything else is refused |
| `numDurations` | 0 | Duration logits the joiner returns after the `vocabSize` token logits: 0 or 2–32, only with `tinyasr` |
| `recurrentDecoder` | false | The decoder takes `state` and returns `next_state`; only with `tinyasr` |

The load holds the file to the graphs: context size, `vocabSize + numDurations` exactly, and whether
the decoder has a state input (read from the graph; a disagreement either way refuses the pack). The
encoder's metadata must say `model_type` `tiny_asr` for `search` `tinyasr` and must not for
`stateless` (any other value, or none, is accepted there): a mix-up can fit every shape.
The state's shape is the graph's, at most 16 layers of 4,096.

**Two search loops.** `TransducerGreedySearch` (Peel): history starts `[-1, …, -1, 0]`, at most one
token a frame, `<unk>` skipped. `TinyAsrGreedySearch`, a port of `greedy_search` in sherpa-onnx's
`scripts/tiny_asr/test_onnx.py`: history starts all blank; without durations (RNN-T) a token stays on
its frame and a blank advances one; with them (TDT) a token advances `argmax(durations)` frames and a
blank `1 + argmax(durations[1:])`; the third (RNN-T) or fifth (TDT) emission in a row that does not
advance moves one frame on, which also bounds the loop whatever the graphs return; `<unk>` is kept in the
history. The text of this loop leaves out every piece spelled `<…>` (`TokenTable.decodeWithoutSpecials`;
the tables hold 23 to 56 of them): a guard, none appeared in 80 Spanish and German clips through the
reference. `inlineMarks` is refused with it.

**Engine version.** The factory accepts versions 1 and 2. A pack for the `tinyasr` loop declares 2:
the version-1 engine ignores `search` and would decode the stateless exports with the wrong loop,
so it must refuse them, which the registry does at import ("needs a newer CleverKeys"). That engine
exists only as earlier commits of the branch this was written on; released builds refuse both kinds
because they have no engine of this id. Only the pack builder keeps the declared version and
`search` in step: `SpeechEngineFactory.load` is not given the version, so a pack that declares 1 and
asks for `tinyasr` loads here.

**TinyASR packs** (2027-01-01): `scripts/build_voice_pack.py --variant tinyasr-<language>` writes
`voicepack-tinyasr-<language>.zip` (id `<language>-tinyasr`, 69–92 MB) from
`csukuangfj/sherpa-onnx-tiny-asr-{zipformer,zapformer}-<language>-int8`; revision, size and sha256 of
every file are in `scripts/tinyasr_pins.json`; all 16 exports were downloaded and match. The build is
reproducible.
`minSeconds` is 0.5. `--fetch-export <language>` puts an export with its test clips into the
builder's cache, where the engine tests read them.

| Languages | Joiner | Decoder | Status |
|---|---|---|---|
| en, es, it, pt | RNN-T, 4,128 tokens | stateless, 2 tokens | builds |
| de, fr | TDT (5 durations), 2,080 tokens | recurrent (FP32), 2 tokens | builds |
| ko, kk, ky | TDT, 3,104 tokens | stateless, 6 tokens | builds |
| lt, lv | TDT, 2,080 tokens | stateless, 6 tokens | builds |
| ja | TDT, 4,128 tokens | stateless, 6 tokens | builds (no spaces, below) |
| th, lo | TDT, 2,080 tokens | stateless, 6 tokens | builds (no spaces, below) |
| zh-hans, zh-hant | TDT, 7,200 tokens | recurrent (FP32), 2 tokens | builds (no spaces, below); both declare `zh` |

"Builds" means: imported and transcribed in the app's engine on the JVM, within a
small tolerance of the reference decode's text for that export's own test clip (one clip a language,
`OfflineTransducerEngineTest`: two words; in Korean, Japanese, Chinese, Thai and Lao one character in ten). Not compared
exactly because the INT8 exports are unstable to tiny changes of their input: noise of 1e-6 on the
features changed the Japanese text in 4 of 4 runs, 1e-4 the German in 5 of 12. So the text of a clip
can also differ between CPUs and ONNX Runtime versions (app 1.21.1, reference 1.26). Accuracy
was measured outside the app and for three languages: Spanish and German (research note section 13),
English (sections 5, 9 and 10). On a
phone (Pixel 8 Pro): Spanish and German, 40 clips each, and one clip each of ja, zh-hans and th
(section 16).

Licence: the pack declares GPL-3.0 and carries two texts, `LICENSE` (GPL-3.0, the export
repository's own file) and `LICENSE-APACHE-2.0.txt` (the model authors' file), so it meets either.
The sources disagree: each export's `LICENSE` is the GPL-3.0 text, but its model card is tagged
Apache-2.0 and so is the encoder's metadata; the authors changed from GPL-3.0 to Apache-2.0 on
2026-12-29, for the same checkpoints the exports were made from. They name no copyright holder and
have no NOTICE file. `NOTICE.txt` in the pack says all of this.

**Scripts without spaces** (2027-01-02). Live text commits what two passes agree on, piece by piece,
and a piece used to be what stands between spaces: a Japanese segment was one piece, nothing was
committed while it grew and everything after its commit was lost. `SpeechUnits` is now the one split
and the one join of dictated text:

- A piece (`SpeechUnit`) is a word between spaces, or one character of Han, hiragana, katakana, Thai,
  Lao, Khmer, Burmese or CJK/fullwidth punctuation, with its combining marks. Runs of anything else
  (`iPhone`, `50`, `ＮＨＫ`) stay whole. Korean writes spaces and is split at them. Each piece
  knows whether whitespace stood before it, and the join puts a space exactly there, so the spaces
  the Thai and Lao models write survive. Text without such a character splits and joins as before.
- `stableWordCount` counts pieces. Where such text stands anywhere before the committed boundary,
  `HypothesisStabilizer` finds the boundary again in the next pass by up to six pieces within 2k + 1
  places for k pieces (text of words alone: two, within three), and leaves punctuation out of the
  comparison. A closing mark there may be a revision of the committed one; an opening bracket,
  opening quotation mark or currency sign belongs to what follows and is kept.
- `฿` and `៛` are in the Thai and Khmer blocks but count as currency signs do elsewhere: `฿100` is one
  piece.
- `VoiceTextPlanner` puts nothing between two Chinese or Japanese characters across segments, nor
  after one of their marks, and no automatic trailing space after them. Thai, Lao, Khmer and Burmese
  segments get a space between them, as those scripts put one between clauses. `。`, `！` and `？` end a
  sentence, and a forced cut drops them like `.`, `!` and `?`. A first word glued to such a script
  ("Tシャツ", "iPhoneを") keeps its case.

Limits: a space between Han and Latin that the model did not write is not added inside a segment,
while between two segments one is ("買う" then "50円" gives "買う 50円"; after `。` none). The quotation marks “ ”
and `…` are not counted as Chinese, so a segment that begins or ends with one may get a space. A commit can fall
inside a word, and a committed character that later passes revise stays, as a committed word does. Khmer
and Burmese have no model here; only the split was tested. The two Chinese packs both declare `zh`,
which is what `activePack` looks up: with both installed the first by id (`zh-hans-tinyasr`) is used.
A single Latin letter that two passes heard alone in mid-sentence is committed in lower case before
"Tシャツ" arrives (TODO in `VoiceTextPlanner`). No accuracy was measured for ja, zh, th or lo; on a phone ja,
zh-hans and th ran with one clip each, lo and zh-hant not at all (research note section 16).

Open for these packs: load time against CPU, a decision ("ONNX Runtime settings" below); German nouns (`caseFirstWord`
lowers a segment's first word in mid-sentence, which is wrong for a noun). TODO: the recurrent decoder (de, fr) is tested only where a pack or export is present, so
never on CI; that needs a small synthetic ONNX fixture with a `state` input.

Peel pack builder (2027-01-01): `scripts/build_voice_pack.py --variant peel-listen-1` writes
`voicepack-peel-listen-1-en.zip` (id `en-peel-listen-1`, 45,979,902 B, sha256 `bbf92eb6…`) from
`BananaPeelLabs/peel-listen-1` directory `46mb` at revision `e0b0d515…`, every file pinned by size
and sha256, with the upstream Apache-2.0 `LICENSE` and a `NOTICE.txt` that states the changes
(three graphs renamed, `transducer.json` added, nothing modified). The build is reproducible;
its five engine files are byte for byte those of the local test pack every measurement used
(`scripts/research/stt/build_transducer_test_pack.py`).
`OfflineTransducerEngineTest.thePublishedPackImportsResolvesToThisEngineAndTranscribes` takes
it through the importer and the registry when the zip is in `build/voicepacks/`. The pack is
built, not published: it is on no release or branch, and no released app can load it. With a
Moonshine pack also installed, `activePack` picks Moonshine (its name sorts first).

Runtime, all in the package: `KaldiFbank` (80-bin log-mel features, a port of kaldi-native-fbank
with its framing) → encoder over the whole open segment → the search loop (decoder + joiner, one
token at a time) → for Peel `InlineMarks` (the model's capital and punctuation marks into text).
 The model is not a streaming one, so live text comes from decoding the open segment again:
a pass runs once a second of new audio has arrived, and then waits for twice the last pass's
cost in new audio (at least 1 s, at most 4 s). Words two passes agree on are stable, as for
Moonshine. Feature frames that more audio cannot change are kept between passes.

ONNX Runtime settings: the CPU provider, `SpeechEngineOptions.threads` threads (two) for the
encoder and one for the decoder and joiner, arena on, no fixed memory pattern. Measured on a
Pixel 8 Pro: median pass 0.26–0.28 s over 4.5–11 s clips, none over a second, 0.60 CPU seconds
per second of audio (Moonshine tiny: 0.37 s and 0.83), peak process memory 547–552 MB against
Moonshine tiny's 638 MB, native heap back at its level before the load after every close.
The encoder session is created in parallel execution mode with two inter-op threads, because in
sequential mode ONNX Runtime's memory planner searches a growing list of free buffers for every node
output, which is quadratic on a TinyASR encoder (nearly 10,000 nodes: 9,867 in the zipformer ones, en
es it pt de fr zh, 9,687 in the zapformer ones, ja th lo among them) and took more than half of its
session creation. Parallel mode skips that search, and buffer reuse in place with it. On the CPU
provider the graph still runs as one task on the inter-op pool, and the calling thread waits for it in
a loop that spins: one more busy core for the whole encoder run. Text, pass time and peak memory are
the same; CPU time is not. `session.inter_op.allow_spinning=0` only makes the pool's own idle threads
sleep at once between passes. The decoder and joiner stay sequential: they are small, and run once a
token, where a hand-over between threads would be paid every time. The choice is a plain value
(`SessionSettings`), tested without a pack.

Pixel 8 Pro, 2027-01-02, Spanish pack, 40 Common Voice clips fed as files, a fresh process per row,
debug build (series 2 after inter-op spinning was switched off, with the phone at thermal status 1 and a
load average of about 5 from other work: compare within a series only):

| Series | Setting | load (ms) | median (ms) | cpuPerAudioS | peak (MB) | errors |
|---|---|---|---|---|---|---|
| 1 | default (parallel) | 5350 | 288 | 0.699 | 640 | 36/464 |
| 1 | `plan=reuse` | 9615 | 319 | 0.549 | 644 | 36/464 |
| 2 | default, first run | 5641 | 381 | 0.835 | 645 | 37/464 |
| 2 | `plan=reuse`, first run | 14390 | 382 | 0.632 | 632 | 37/464 |
| 2 | default, second run | 8152 | 384 | 0.854 | 639 | 37/464 |
| 2 | `plan=reuse`, second run | 14293 | 378 | 0.622 | 638 | 37/464 |

Parallel mode loads 4.3 to 8.7 s sooner with the same errors and about the same peak memory, and
costs 27 to 37 % more process CPU while dictating. **That is a trade, and the maintainer has not
decided it**: the default is parallel mode, `plan=reuse` is the other side. The direct fix, turning
the buffer search off in sequential mode (ONNX Runtime's `enable_mem_reuse`), is out of reach today:
it is neither in the Java API nor a configuration key. Research note section 16 has all figures.

Hints for comparisons only: `threads=one`, `arena=off`, `search=options` (the encoder's thread
count for decoder and joiner), `spin=off` (the intra-op threads; the encoder's idle inter-op
ones never spin, but the thread that waits for the encoder always does), `plan=reuse` (the encoder in sequential mode, one
inter-op thread), `opt=none|basic|extended` (the encoder's graph optimisation level; default all).

TinyASR packs on the same phone (2027-01-01, research note section 16; Spanish and German, 40
Common Voice clips each, fed as files): live text as accurate as the reference decode (33 of 432
and 54 of 431 word errors), median pass 299 and 222 ms with none over a second, but a load of
6.6–6.8 s (Peel: about 1 s; measured before the encoder's parallel execution mode, table above for
after) and a peak of
697–732 MB from 307 MB before the load.

Owed before this engine can ship: publishing the pack (the builder and pins exist), licence
entries for the four ports (kaldi-native-fbank, sherpa-onnx's greedy search and its TinyASR
`greedy_search`, `_tidy` of `peel_listen.py`; all Apache-2.0), a row in `docs/RELEASE_RECORD.md` superseding the
one that says only `stt/moonshine/` names an engine, a person speaking on the test phones, a
minified release build (a Galaxy S8+ with and without the debuggable flag: research note 14.9
and 14.10, a pass 468–649 ms, about one core per second of audio), and which pack wins when two are installed for one language
(Open Question 4).

### Forced cuts do not end a sentence (2026-12-30, research branch, both engines)
A segment cut at `maxSegmentSeconds` while the speaker goes on is a cut in mid-sentence, but
each segment is decoded alone, so both engines wrote a full stop there and a capital after it
("…at least had. Been removed…"). `SpeechSegmenter` now reports whether the speaker went on
(`SegmentEvent.End.midSpeech`: speech in the audio held back at the cut, or less than 0.26 s of
quiet before it), and `VoiceInputController` drops the closing `.`, `!`, `?` or `…` of such a
segment's last word (`withoutClosingSentenceMark`; a word with an inner dot such as "U.S." keeps
it). The planner then lowers the next segment's first capital as it always did after text that
does not end a sentence. Accepted costs: a real sentence end that coincides with such a cut loses
its stop, and a proper noun right after it is lowered. A word split by the cut stays split.

### Data Structures
```kotlin
data class SpeechHypothesis(val text: String, val stableWordCount: Int, val isFinal: Boolean)
enum class VoiceState { IDLE, PREPARING, LISTENING, FINISHING }
sealed interface VoiceTextOp { SetComposing, Commit, FinishComposing, ClearComposing }
enum class VoiceFieldKind { TEXT, BLIND, INLINE, PASSWORD }
```

### API/Interface Design
```kotlin
interface SpeechEngineFactory { val engineId: String; val versions: IntRange
    fun load(packDir: File, options: SpeechEngineOptions): SpeechEngine }
interface SpeechEngine : Closeable { val sampleRate: Int; fun newSession(): SpeechSession
    fun memoryReport(): SpeechMemoryReport; val maxSegmentSeconds: Int /* default 30 */ }
class SegmentedRecognizer(engine: SpeechEngine) { fun accept(pcm: FloatArray): List<Update>
    fun finish(): SpeechHypothesis; fun cancel() }   // Update = Partial | SegmentFinal
interface SpeechSession : Closeable { fun accept(pcm: FloatArray): SpeechHypothesis?
    fun finish(): SpeechHypothesis; fun cancel() }
```

### State Management
`VoiceSessionMachine`: IDLE → PREPARING (pack load, off main thread) → LISTENING → (partials,
segment finals) → FINISHING (stop: last audio flushed, final pass) → IDLE. A `SegmentFinal`
applies in LISTENING and FINISHING (one decoded just before stop arrives after it, ahead of the
period's `Final`). Cancel from any state → IDLE with the
composing text cleared; FieldChanged from any state → IDLE with no text operation (FR-8). Any
engine/capture error → IDLE after the bar message. Only the
`voice_input_enabled` preference persists; the active pack is the installed pack whose languages
contain the current language, else the first installed one.

LISTENING means the period was accepted, not yet that the microphone is on: the bar keeps
"Loading voice model…", and TalkBack stays silent, until the recorder has started.

### Threads and the microphone (2026-12-24)

| Thread | Does | Ends |
|---|---|---|
| main | `VoiceSessionMachine`, planner, bar, every editor write | – |
| `voice-input` (one per controller) | loads and releases the model | `release()` |
| `voice-capture` (one per period) | takes the microphone slot, opens the source, recognises, posts results | with its period |
| `voice-mic-reader` (one per open recorder) | drains `AudioRecord` into the queue, 100 ms at a time | when the source closes |
| `voice-mic-close` (one per ended period) | closes the period's source | at once |

- **A period owns its capture.** `CapturePeriod` holds that period's recogniser, source and stop
  flag; no flag is shared between periods, so starting one never revives another's thread. Results
  carry the period's generation and are dropped on the main thread once it has moved on.
- **One microphone.** A process-wide permit (`MIC_SLOT`, so it also covers a recreated keyboard
  service) is taken before the source opens and given back only after the recorder is released and
  the engine session closed. A period started while an abandoned one is still inside a pass waits
  for it; after 10 s it reports the microphone as unavailable. Stopped or cancelled while waiting,
  it never opens the microphone.
- **The model follows the pack.** It is reused only while the active pack's manifest is the one it
  was loaded from (a new build is installed in the same directory). `VoicePackManager` announces
  every import and removal; an idle controller then frees a model whose pack is gone or replaced.
- **Other sound and other recorders** (`MicEnvironment.kt`). An open recorder holds transient
  exclusive audio focus, so music pauses instead of being recognised; a refusal is ignored. When a
  call silences the recorder (API 29+, `isClientSilenced`) for more than 500 ms the stream ends:
  what was said is kept, or the message is "microphone unavailable" when nothing was heard. Neither
  needs a permission. One thread ends a recorder, in this order: recording callback removed,
  recorder stopped and released, audio focus given back.
- **Autofill chips wait.** Chips that arrive while the indicator is on the bar are shown when it
  leaves; they never cover the control that stops the microphone.
- **Ending closes the microphone now.** Stop, cancel, field change, failure and `release()` all set
  the period's stop flag and close its source from `voice-mic-close`, whatever the capture thread
  is doing (a pass can take a second, and a read can hang when a call or Bluetooth takes the
  device).
- **No words are lost at the end.** `BufferedPcmSource.close` lets the reader finish the block it
  is in (up to 500 ms for a stuck one), then releases the recorder; audio queued before that is
  still recognised after a stop. The stream then always ends, even if the reader never returns.
- **`PcmSource.close`** is safe from any thread, during a blocked read, more than once, and before
  or during `start()`, which then leaves nothing open.

## Implementation Plan

### Phase 1 — core (done 2026-10-29)
- [x] `stt/` interfaces, registry, manifest, stabilizer, session machine, text policy, permission gate
- [x] Voice pack import over `LanguagePackSwap` + shared bounded extraction
- [x] Moonshine engine on ORT 1.21.1; real-model JVM test gated on local files
- [x] `scripts/build_voice_pack.py`

### Phase 2 — IME (done 2026-10-29, device-unverified)
- [x] `voice_input` key/command/extra key, receiver routing, controller, AudioRecord capture
- [x] Transparent permission activity, Settings → Voice input, bar voice mode, TalkBack
- [x] Strings in 21 locales, wiki page, CHANGELOG (2.0.0; first drafted under Unreleased 2.1), NOTICE

### Phase 2b — voice keys (done 2026-10-30)
- [x] `voice_typing` / `voice_typing_chooser` route to the built-in engine (FR-4a)
- [x] Word swipes from a letter with the voice key in its corner stay words (FR-4b)

### Phase 3 — outstanding
- [ ] Device test (Saga/Pixel): permission flow, latency, RSS, composing behaviour in Chrome,
      Termux (append-only), RustDesk, inline fields, TalkBack
  Done 2026-10-29 on the second Saga (Android 13, release of this branch; the other Saga was off
  the network, the Pixel and RustDesk were not tested; TalkBack not driven): see below.
- [x] `voicepack-moonshine-v2-tiny-en.zip` + `.sha256` (sha256 `33ec8c87…`) are on the `langpacks`
      GitHub release since 2026-10-29, marked experimental; the release notes say "Requires
      CleverKeys 2.0 or later"
- [x] Voice activity detection / endpointing (FR-10, 2026-10-31): segments at pauses, a forced
      boundary at the engine's `maxSegmentSeconds`, 5-minute / 10-second-idle period limits.
      Device check outstanding (a real microphone's noise floor; speech-to-pause timing of a
      person rather than LibriSpeech)

### Device test 2026-10-29 (Saga, real microphone)
LibriSpeech test-clean clips played through the phone's own speaker from a Chrome tab while the
keyboard listened in another field (no audio file on the phone; acoustic path speaker → mic).
- Permission: `RECORD_AUDIO` declared, `granted=false` after install and after opening Settings;
  the prompt appears only on the switch (Settings' own request) or a key press (the transparent
  activity); deny keeps the switch off with a toast; "don't ask again" → the bar explains and a
  second press opens the app's system page. Import: 45 MB pack in ~3 s; a one-byte-changed
  `encoder.ort` is refused (checksum), an unknown engine id is refused ("needs a newer version").
- Tap → microphone open 0.25–0.33 s (engine load 112 ms); partials every ~1.0 s, the first
  ~0.2–1.4 s after speech starts; final ~1 s after stop. WER through the speaker: 0/12 (one
  clip), 1/57 and 14/68 (two 4-clip, ~24 s sessions) = 15/125 (12 %) vs 4.0 % on the clean JVM
  path — the loss is acoustic. Keyboard process RSS 350 MB idle with the model → 394 MB (7 s),
  484/524 MB (24 s); CPU ≈ 0.45–0.6 of one core while listening. The mic indicator turns off on
  stop, cancel, keyboard hide, field change and auto-stop (AudioService `rec stop` events).
- Fields: Chrome textarea (composing partials, committed finals); Termux (append-only, no
  composing, one clean line); CleverKeys clipboard search (inline; the app field untouched);
  Settings search. Password field: refused, no microphone.
- Bugs found and fixed on this branch: (1) a recognition pass on the capture thread overran the
  recorder's 4 s ring after ~35 s ("RecordThread: buffer overflow" ×5, sentences lost) →
  `BufferedPcmSource` + the engine decodes a backlog once; (2) beyond ~40 s Moonshine tiny loops
  ("some use of some use of…") → `SpeechEngine.maxUtteranceSeconds`, 30 s for Moonshine (34.7 s:
  2/89 errors; 46 s: 151/125) — replaced on 2026-10-31 by endpointing (FR-10,
  `maxSegmentSeconds`); (3) a long partial pushed the bar's ✕ off screen and long bar
  messages were cut off ("tap again" unreadable) → measured at the viewport, two lines;
  (4) the password refusal was silent (bar messages are ignored in password mode; a toast is
  dropped when notifications are off) → a notice in the password bar; (5) a pass that inserted
  a word before the committed boundary repeated the last committed word ("after all. all.") →
  `HypothesisStabilizer` aligns a pass's tail on the last committed words.
- Field change while words are underlined: Chrome keeps the composing words as typed text (it
  finishes the composition on blur, as for typed composing text). Until 2026-10-29 the keyboard
  then "cancelled" into the NEW field: `setComposingText("")` on the new connection deleted a
  focused input's selected value ("KEEP-ME-SELECTED" → empty, Saga, `deleteContentBackward`).
  Fixed by the FieldChanged/Release path (`VoiceSessionMachineTest`); re-checked on the Saga.

### Device test 2026-11-05 (Sagas + Pixel; tiny vs small; ORT settings)
Research §6.7 has the tables. Release build of `ee203b73` on the Saga `192.168.0.144` (Android 13):
- Import of both packs through Settings (small, 142 MB: ~10 s); the microphone prompt after the
  first import; small becomes active when both are installed (first by name); Settings → Remove
  switched back to tiny and the keyboard reloaded the engine by itself (no restart).
- Real microphone, the 10 long-set clips through the phone's speaker into Chrome (228 words), two
  runs each: tiny 19 and 18 errors, small 10 and 9; text shown a median 0.75 s (tiny) / 0.84 s
  (small) after each clip, max 1.58 s; keyboard RSS while listening 324–522 MB (tiny),
  459–698 MB (small); model load 117 / 286 ms.
- Engine benchmark (`VoiceEngineDeviceBenchmark`, debug + test APK): per-pass median tiny 168 ms,
  small 387 ms as shipped then (CPU EP, arena off); arena on or XNNPACK 1.7–1.8× faster for both.
  (History: the engine runs the arena ON since `a9d7b351`.)
- Android 14 Saga (`192.168.1.130`), same flow at 25/25 speaker volume: tiny 45 and 41 errors,
  small 23 and 22; lag median ~1.0–1.2 s; benchmark tiny 203 ms, small 369 ms per pass as shipped,
  ~2× faster with XNNPACK or the arena on. Its first runs gave no text only because
  `cmd media_session volume --set` does not change the volume on that phone (Volume Up keys while
  media plays do); not a product finding. Play Protect blocks the debug APK there unless
  ADB-install verification is off (turned off for the run, restored). The Pixel was not used
  (busy). Every phone was restored (packs removed, voice off, microphone revoked, volume, tabs,
  debug APKs uninstalled, verifier setting deleted); the release app was updated to `ee203b73` on
  the two Sagas and the Pixel.
- Found: Settings → Remove deletes a voice pack without a confirmation.
  Fixed 2026-12-24 (L-24): Remove asks first, naming the pack, and runs in `VoicePackImportTracker`, so
  a rotation cannot drop it and it cannot run beside an import (`VoicePackRemoveConfirmationTest`).

### Engine setting, long-period check (2026-11-05 evening, research §6.7.1)
- Both Sagas, `VoiceEngineDeviceBenchmark` with 6 rounds (12 min of audio), 20 reloads and
  14–19 s utterances: the CPU EP with the arena ON is as fast as XNNPACK (small 218–303 vs
  360–462 ms per pass with it off; 0–2 vs 4–9 passes over 1 s), uses less CPU per second of audio,
  stays flat over the rounds and leaves 6–11 MB of native heap after close. XNNPACK leaves 274 MB
  (tiny) / 540 MB (small) after close for the life of the process (ORT 1.21's process-wide XNNPACK
  arena). Errors identical in every setting. The engine now defaults to the arena on.
- In the keyboard (release build, Saga `.144`, small, speaker 18/25): the log reads
  `CPU EP, 2 threads, arena on`; 14 and 10 errors in 228 words (10 and 9 with the arena off on
  11-05; the benchmark text is identical for both settings, so this is speaker → microphone
  variance); lag median 0.79 / 0.83 s, max 1.37 / 1.24 s; keyboard RSS while listening 617–739 /
  689–840 MB (459–698 MB with the arena off); 60 s after the session ended the engine was released
  and the keyboard fell to 480 / 510 MB (529 MB after the arena-off runs). Tiny was not re-run
  through the microphone (same code path; benchmark only). Restored afterwards.
- Saga `.1.130`, now in a sound box like `.144`'s (release build, arena on, speaker 18/25): tiny 28
  and 28 errors in 228 words, small 12 and 15 (45/41 and 23/22 before the box); lag median
  0.77–0.95 s. Keyboard memory: PSS 140–152 MB / RSS 250–263 MB with voice unused; dictating PSS
  330–460 (tiny) / 553–731 MB (small); after the idle release PSS 237–261 MB — the extra ~90 MB is
  freed native memory the allocator keeps (live native bytes back at baseline; research §6.7.1).
  Restored afterwards (packs removed, voice off, microphone revoked, volume 9).
- Pixel 8 Pro (Android 17, release build, arena on, speaker 18/25, no enclosure): tiny 17 and 15
  errors in 228 words, small 5 and 6; lag median 0.62–0.86 s; keyboard PSS 169 MB idle, 254–398
  (tiny) / 482–641 MB (small) dictating, 220 MB after the idle release. The engine log reads
  `CPU EP, 2 threads, arena on`. Restored afterwards (packs removed, voice off, microphone
  revoked, volume 0).

## Testing Strategy

### Unit Tests (pure, `runPureTests`)
- `VoicePackManifestTest`: valid manifest; every refusal (kind, format, id, files, hashes,
  sizes, sample rate, newer app, engine missing).
- `SpeechEngineRegistryTest`: known id/version, unknown id, version out of range, duplicates.
- `VoicePackManagerTest`: import happy path; member/total caps; sha256 and size mismatch;
  missing declared file; traversal; replace keeps old pack on refused rename; rollback; recovery;
  removal.
- `SpeechUnitsTest`, `HypothesisStabilizerTest`, `VoiceSessionMachineTest`, `VoiceTextPolicyTest`,
  `MicPermissionGateTest`.
- `SpeechSegmenterTest` (synthetic audio: silence, quiet and loud noise, clicks, syllable-modulated
  tones; pre-roll and hangover lengths, split/no-split pauses, the learned noise floor, forced
  boundaries at the bound and at the quietest point, flush, chunking invariance),
  `SegmentedRecognizerTest` (a fresh session per segment, finals in order, silence never decoded,
  one accept per backlog, cancel), `BufferedPcmSourceTest#theBacklogIsBoundedSeparatelyFromTheSessionLength`.
- `VoiceInputControllerTest` (mock tier, fake host/engine/microphone, the real capture thread):
  the key-press gate and its explain-then-open second press, a dictation's commits and composing
  tail, stop, cancel, field change, a vanished field, an abandoned or stale model load, the bar
  message per failure, the idle stop, a microphone that ends by itself (2026-12-04 fix: the period
  ends with its final text instead of staying LISTENING), the model's reuse and idle release;
  since 2026-12-24 a stalled recorder, a pass in flight at stop, a quick restart (at most one
  microphone and one session open), a period ended before its microphone opened, another field's
  token, edits and selections by hand, inline fields.
- `VoiceInputBridgeTest` (tokens, refusals), `ServiceFieldStartTest` (the service's hooks),
  `MicPermissionActivityRecreationTest` (the "blocked" dialog across a rotation; on a device
  `MicPermissionActivityRotationInstrumentedTest`).
- `SttArchitectureDriftTest` (engine isolation; no model in APK assets).
- `MoonshineV2StreamingEngineTest`: real model on a LibriSpeech WAV when
  `~/.cache/cleverkeys-test/voicepack/` (or `-PvoicePackDir`) holds the pack; skipped otherwise.

Measured 2026-10-29 (pure JVM, the APK's ORT 1.21.1 bionic natives, box load ≈ 12–16): the
Kotlin engine, fed through an imported pack in 320 ms pieces, transcribed 8 LibriSpeech
test-clean clips (4.5–5.9 s, 125 words) at **5/125 = 4.0 % WER** with 4–5 partial passes each,
1.0–2.5 s compute per clip, engine load 225 ms. Pack: 45,126,272 B, sha256
`33ec8c87105f7adf40e6f284e21f3943b6497ba258dfeb6fc171855f49f61e19` (reproducible build).

Endpointing, measured 2026-10-31 (same setup, box load ≈ 14; `MoonshineV2StreamingEngineTest`,
ten further test-clean clips in `~/.cache/cleverkeys-test/voice-samples-long/` or
`-PvoiceLongSamples`, streamed in 320 ms pieces through `SegmentedRecognizer` and committed by
`VoiceTextPlanner` into a model editor):
- **Pauses** — 10 clips (79 s of speech) joined by 0.9/1.2 s of −65 dBFS noise, 88.3 s: 10
  segments, one per clip, all ended by the pause; WER **8/228 = 3.5 %** vs **9/228 = 3.9 %** for
  the same clips transcribed one by one; no repeated 4-gram; slowest pass per segment 403–1,118 ms
  (first three segments 501 ms on average, last three 600 ms) with no growth over the period;
  segment final 100–492 ms; 31 s of compute for 88 s of audio.
- **No pause** — 6 clips joined by 0.2 s gaps (below the hangover), 53.3 s: two boundaries
  forced at the 20 s bound (19.7 s and 19.3 s segments), WER **3/153 = 2.0 %** vs 7/153 per clip,
  no loop. Control, the same audio in ONE session (the pre-endpointing path without its 30 s
  stop): **169 errors for 153 words**, a loop ("it is you who are mistaken" ×14) and 260 s of
  compute.
- 23.6 s in one session (the bound test, now against `maxSegmentSeconds` = 20): 0/57.
- Saga (2026-10-31, release of `b243ce3d`, real microphone, the same 10 clips + 1 s gaps + 13 s
  of silence played through the phone's speaker into a Chrome textarea): 11 segments committed
  in order (one extra split at a pause inside the first clip), each 0.2–1.5 s after its clip
  ended; no loop; WER 45/228 = 19.7 % (acoustic path; the JVM path is 3.5 %); keyboard RSS
  345 MB idle, 346–461 MB while listening, back to 345 MB, flat over 104 s; the microphone
  closed by itself ~10 s after the last speech.
- Fail-first: `SegmentedRecognizerTest#theEngineBoundForcesANewSessionWithoutAPause` caught a
  segment 256 samples over a 10 s bound (not a whole number of 32 ms hops); the cut now happens
  before the next hop would cross the bound.

### Integration / UI
- `TranslationFormatParityTest`, `TranslationGlossaryTest`, `SettingsSearchCoverageTest`,
  `ExtraKeysPreference` catalog tests, `CommandRegistry` count tests.
- Device: see Phase 3.

## Dependencies
- Internal: `LanguagePackSwap`, `langpack/PackFiles`, `TerminalUtils.editorKind`,
  `InlineTextTarget`/`InlineWordPlanner`, `SuggestionBar`, `CommandRegistry`, `ExtraKeysPreference`.
- External: `com.microsoft.onnxruntime:onnxruntime-android:1.21.1` (already shipped).
- Breaking changes: none. New permission `RECORD_AUDIO` (declared; requested only on opt-in).

## Security Considerations
- Untrusted ZIP: caps enforced while extracting, traversal and duplicate names refused, the
  manifest id is a validated path component, staging is invisible until complete.
- Microphone: recording only between a user tap and stop/cancel/hide; Android shows its
  microphone indicator; no audio persisted.
- Model trust: see the security note above (no APK pin, by design).

## Error Handling
- No pack → bar message "Import a voice pack in Settings → Voice input" and the settings
  screen opens on a second tap.
- Permission missing → the transparent activity asks once per tap; denied → toast; refused
  without a prompt ("don't ask again") → the "Microphone access is blocked" dialog with "Open app
  settings" (FR-7).
- Pack refused at import → localized `VoicePackImportFailure`.
- Engine load/inference error → session ends, bar message, the composing tail is cleared.
- `AudioRecord` init failure (mic busy) → bar message, nothing recorded.

## Documentation Updates
- [x] This spec; wiki page `docs/wiki/typing/voice-input.md`
- [x] CHANGELOG 2.0.0 (moved from Unreleased 2.1.0 on 2026-10-29), fastlane 2.0.0 note,
      `docs/RELEASE_RECORD.md` v2.0.0 rows
- [x] NOTICE (Moonshine, MIT — only for the pack; nothing of Moonshine ships in the APK)

## Open Questions
1. Pin pack model hashes in the APK (like `CtcPackModel`) at the cost of an app release per model?
2. Default chunk size 1.0 s vs 0.5 s (0.5 s doubles retractions, research §5.2).
3. Languages: de/es/ja/zh/ar/vi/tl streaming tiny models exist upstream; one pack each.
   A second engine is the alternative for languages Moonshine lacks: TinyASR, measured
   2026-12-29 (`docs/research/2026-12-29-tinyasr-benchmark.md`); its ONNX exports and a new
   English ONNX model are in `docs/research/2026-12-29-tinyasr-ecosystem-and-new-models.md`.
   The English model has an engine on the research branch (section "Offline transducer
   engine" above), and since 2027-01-01 that engine also runs TinyASR packs for eleven
   languages; whether it lands on `develop` is not decided.
4. Two packs for one language (tiny + the optional small): today the first by name is used and
   the user removes one to switch (2026-11-05). Roadmap: a per-language pack choice for voice AND
   dictionary packs (`docs/plans/2026-10-05-recommended-features-and-gaps.md` §3.2, target 2.1).
5. ~~Engine setting~~ DECIDED 2026-11-05 (research §6.7.1): the CPU EP with the arena ON (1.6–2×
   faster per pass, less CPU, flat RSS over 12 min, freed on release). XNNPACK is equally fast
   but ORT 1.21's XNNPACK allocator is a process-wide arena that keeps 274–540 MB after close.

## Future Enhancements
- A model VAD (Silero, as the official runtime) carried by the pack, if the energy VAD proves
  weak in noisy rooms on devices; keyword biasing from the user dictionary; punctuation-free mode;
  a level meter.

---

**Created**: 2026-10-29
**Last Updated**: 2027-01-01
**Owner**: CleverKeys maintainers
