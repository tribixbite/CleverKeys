# Voice input test assets

Read by `VoiceInputInstrumentedTest` (and `VoiceEngineDeviceBenchmark`) when the test APK is built
with `-PtestVoicePack` (the tiny pack and the sample only) or `-PtestModels` (everything here).
Fetch the tiny pack with `bash scripts/fetch-test-voice-pack.sh` (docs/specs/testing-procedure.md §6.1).

| File | Tracked | Source |
|---|---|---|
| `sample.wav` | yes | LibriSpeech test-clean utterance `6930-75918-0004`, 16 kHz mono PCM16 |
| `sample.txt` | yes | its reference transcript, lower case, no punctuation |
| `voicepack-moonshine-v2-tiny-en.zip` | no | `scripts/build_voice_pack.py`, or the `langpacks` release asset (`scripts/fetch-test-voice-pack.sh`, which holds the sha256 pin; CI calls it) |
| `voicepack-moonshine-v2-small-en.zip` | no | `scripts/build_voice_pack.py --variant small`; chosen with `-e voicePack <file>` |

LibriSpeech: V. Panayotov, G. Chen, D. Povey, S. Khudanpur, "LibriSpeech: an ASR corpus based on
public domain audio books", ICASSP 2015. Licensed CC BY 4.0 (https://www.openslr.org/12).
