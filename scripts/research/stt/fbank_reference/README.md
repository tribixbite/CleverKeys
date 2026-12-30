# Reference filterbank features

`dump_fbank.cc` writes the Kaldi log mel filterbank features of a raw 16 kHz mono 16-bit PCM
file with kaldi-native-fbank, configured as sherpa-onnx configures it for an offline transducer
(`sherpa-onnx/csrc/offline-stream.cc`, default `FeatureExtractorConfig`). Its output is the
reference `KaldiFbankTest` compares `stt/transducer/KaldiFbank.kt` with.

Build (Termux or any Linux with clang and cmake; nothing is installed):

```
git clone --depth 1 --branch v1.24.0 https://github.com/csukuangfj/kaldi-native-fbank.git
cmake -S kaldi-native-fbank -B kaldi-native-fbank/build -DCMAKE_BUILD_TYPE=Release \
    -DKALDI_NATIVE_FBANK_BUILD_TESTS=OFF -DKALDI_NATIVE_FBANK_BUILD_PYTHON=OFF -DBUILD_SHARED_LIBS=OFF
cmake --build kaldi-native-fbank/build -j2
clang++ -O2 -std=c++17 -I kaldi-native-fbank dump_fbank.cc \
    kaldi-native-fbank/build/lib/libkaldi-native-fbank-core.a \
    kaldi-native-fbank/build/lib/libkissfft-float.a -o dump_fbank   # on Termux add -llog
```

The fixtures in `src/test/resources/stt/fbank/` (2026-12-30, commit `35c3c6a` of
kaldi-native-fbank) are cut from `src/androidTestModels/assets/voicepack/sample.wav`
(LibriSpeech `6930-75918-0004`, CC BY 4.0):

| Fixture | Samples of `sample.wav` | Reference |
|---|---|---|
| `speech_20833.s16le` | 7,147 to 27,979 (the loudest 20,833-sample stretch) | `speech_20833.fbank80.f32le`, 130 frames |
| `short_250.s16le` | 11,147 to 11,396 | `short_250.fbank80.f32le`, 2 frames |

```
./dump_fbank speech_20833.s16le speech_20833.fbank80.f32le
./dump_fbank short_250.s16le short_250.fbank80.f32le
```

The `.f32le` files are little-endian float32, 80 values a frame.
