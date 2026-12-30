// Reference Kaldi filterbank features, as sherpa-onnx computes them for an offline transducer
// (sherpa-onnx/csrc/offline-stream.cc with FeatureExtractorConfig defaults, 2026-12-30):
// 16 kHz, 80 bins, 25 ms / 10 ms, povey window, DC removal, preemphasis 0.97, no dither,
// snip_edges false, low 20 Hz, high Nyquist - 400 Hz, samples in [-1, 1].
// usage: dump_fbank in.s16le out.f32le   (prints frames and dimension)
#include <cstdint>
#include <cstdio>
#include <vector>

#include "kaldi-native-fbank/csrc/online-feature.h"

int main(int argc, char **argv) {
  if (argc != 3) return 2;
  FILE *in = fopen(argv[1], "rb");
  if (!in) return 3;
  std::vector<int16_t> pcm;
  int16_t buf[4096];
  size_t n;
  while ((n = fread(buf, sizeof(int16_t), 4096, in)) > 0) pcm.insert(pcm.end(), buf, buf + n);
  fclose(in);
  std::vector<float> wave(pcm.size());
  for (size_t i = 0; i < pcm.size(); ++i) wave[i] = pcm[i] / 32768.0f;

  knf::FbankOptions opts;
  opts.frame_opts.dither = 0.0f;
  opts.frame_opts.snip_edges = false;
  opts.frame_opts.samp_freq = 16000;
  opts.frame_opts.frame_shift_ms = 10.0f;
  opts.frame_opts.frame_length_ms = 25.0f;
  opts.frame_opts.remove_dc_offset = true;
  opts.frame_opts.preemph_coeff = 0.97f;
  opts.frame_opts.window_type = "povey";
  opts.frame_opts.round_to_power_of_two = true;
  opts.mel_opts.num_bins = 80;
  opts.mel_opts.high_freq = -400.0f;
  opts.mel_opts.low_freq = 20.0f;
  opts.mel_opts.is_librosa = false;
  knf::OnlineFbank fbank(opts);
  fbank.AcceptWaveform(16000, wave.data(), static_cast<int32_t>(wave.size()));
  fbank.InputFinished();
  int32_t frames = fbank.NumFramesReady();
  FILE *out = fopen(argv[2], "wb");
  if (!out) return 4;
  for (int32_t i = 0; i < frames; ++i) fwrite(fbank.GetFrame(i), sizeof(float), 80, out);
  fclose(out);
  printf("%d frames x 80\n", frames);
  return 0;
}
