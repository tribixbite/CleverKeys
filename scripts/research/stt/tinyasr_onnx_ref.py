#!/usr/bin/env python3
"""Reference decode of a sherpa-onnx TinyASR export (encoder, decoder, joiner, tokens.txt).

The search loop is `greedy_search` of sherpa-onnx's `scripts/tiny_asr/test_onnx.py`
(Apache-2.0, commit 97df3ce0e78f33b742f9b309a669c6973e581484) with the features computed by
this directory's numpy Kaldi fbank (with Kaldi's own framing) instead of `kaldi-native-fbank`. It exists to give the
app's transducer engine (`stt/transducer/`) token ids and text to be tested against, and to
print what each export's graphs look like.

    python3 tinyasr_onnx_ref.py --model DIR [--describe] [--pad-to SECONDS] WAV [WAV ...]

DIR holds `encoder.int8.onnx` (or `encoder.onnx`), `decoder[.int8].onnx`, `joiner[.int8].onnx`
and `tokens.txt`. One JSON line per WAV: ids, text, encoder frames, seconds spent.
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import time

import numpy as np
import onnxruntime as ort

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from sherpa_zipformer_ort import KaldiFbank  # noqa: E402
from whistle_ort import RATE, read_wav  # noqa: E402


def pick(model: str, stem: str) -> str:
    """The quantised graph when the export has one (the German decoder stays FP32)."""
    for name in (f"{stem}.int8.onnx", f"{stem}.onnx"):
        path = os.path.join(model, name)
        if os.path.isfile(path):
            return path
    raise SystemExit(f"no {stem} graph in {model}")


def greedy_search(encoder_out, context_size, vocab_size, run_decoder, run_joiner, state=None):
    """As upstream: an all-blank start context, and a blank must advance time."""
    ids = [0] * context_size
    t = repeats = 0
    decoder_out, state = run_decoder(np.array([ids], dtype=np.int64), state)
    while t < len(encoder_out):
        logits = run_joiner(encoder_out[t][None], decoder_out)[0]
        token = int(logits[:vocab_size].argmax())
        durations = logits[vocab_size:]
        if not len(durations):
            step = int(token == 0)
        elif token == 0:
            step = 1 + int(durations[1:].argmax())
        else:
            step = int(durations.argmax())
        if token != 0:
            ids.append(token)
            decoder_out, state = run_decoder(np.array([ids[-context_size:]], dtype=np.int64), state)
        repeats = repeats + 1 if step == 0 else 0
        # Upstream caps TDT zero-duration runs at five and RNN-T emissions at three.
        if repeats == (5 if len(durations) else 3):
            step, repeats = 1, 0
        t += step
    return ids[context_size:]


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--model", required=True)
    ap.add_argument("--describe", action="store_true", help="print every graph's inputs, outputs and metadata")
    ap.add_argument("--pad-to", type=float, default=0.0, help="pad shorter audio with silence to this many seconds")
    ap.add_argument("--cut", type=float, action="append", default=[], help="also decode only the first N seconds (repeatable)")
    ap.add_argument("--threads", type=int, default=1)
    ap.add_argument("wavs", nargs="*")
    a = ap.parse_args()

    so = ort.SessionOptions()
    so.inter_op_num_threads = 1
    so.intra_op_num_threads = a.threads
    load = lambda stem: ort.InferenceSession(pick(a.model, stem), sess_options=so, providers=["CPUExecutionProvider"])  # noqa: E731
    encoder, decoder, joiner = load("encoder"), load("decoder"), load("joiner")
    meta = decoder.get_modelmeta().custom_metadata_map
    context_size, vocab_size = int(meta["context_size"]), int(meta["vocab_size"])

    if a.describe:
        for name, sess in (("encoder", encoder), ("decoder", decoder), ("joiner", joiner)):
            print(f"== {name}: {os.path.basename(pick(a.model, name))}")
            for i in sess.get_inputs():
                print(f"   in  {i.name} {i.type} {i.shape}")
            for o in sess.get_outputs():
                print(f"   out {o.name} {o.type} {o.shape}")
            print(f"   meta {json.dumps(sess.get_modelmeta().custom_metadata_map, ensure_ascii=False, sort_keys=True)}")

    id2token = {}
    with open(os.path.join(a.model, "tokens.txt"), encoding="utf-8") as f:
        for line in f:
            token, idx = line.rstrip("\n").rsplit(" ", 1)
            id2token[int(idx)] = token
    assert len(id2token) == vocab_size, (len(id2token), vocab_size)

    recurrent = len(decoder.get_inputs()) == 2

    def run_decoder(y, state):
        inputs = {"y": y}
        if state is not None:
            inputs["state"] = state
        out = decoder.run(None, inputs)
        return out[0], out[1] if state is not None else None

    def run_joiner(enc, dec):
        return joiner.run(None, {"encoder_out": enc, "decoder_out": dec})[0]

    fbank = KaldiFbank(kaldi_framing=True)
    for wav in a.wavs:
        whole = read_wav(wav)
        for cut in [0.0] + a.cut:
            audio = whole if cut <= 0 else whole[: int(cut * RATE)]
            if len(audio) < a.pad_to * RATE:
                audio = np.concatenate([audio, np.zeros(int(a.pad_to * RATE) - len(audio), np.float32)])
            started = time.perf_counter()
            features = fbank(audio)
            enc, lens = encoder.run(None, {"x": features[None], "x_lens": np.array([len(features)], dtype=np.int64)})
            state = np.zeros((1, *decoder.get_inputs()[1].shape[1:]), dtype=np.float32) if recurrent else None
            ids = greedy_search(enc[0, : lens[0]], context_size, vocab_size, run_decoder, run_joiner, state)
            print(json.dumps({
                "wav": os.path.basename(wav), "seconds": round(len(audio) / RATE, 3), "cut": cut,
                "frames": len(features), "encoder_frames": int(lens[0]),
                "durations": int(joiner.get_outputs()[0].shape[-1] - vocab_size) if isinstance(joiner.get_outputs()[0].shape[-1], int) else None,
                "ids": ids, "text": "".join(id2token[i] for i in ids).replace("\u2581", " ").strip(),
                "elapsed": round(time.perf_counter() - started, 3),
            }, ensure_ascii=False))


if __name__ == "__main__":
    main()
