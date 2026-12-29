#!/usr/bin/env python3
"""Batch benchmark of ONNX transducer ports on ONNX Runtime (2026-12-29).

Runs one model over a clip list (id<TAB>wav) and writes the JSONL shape that
`tinyasr_score.py` reads (run / clip / end records), so the ONNX ports are scored with the
same WER code and normaliser as the native TinyASR runs and the shipped engine.

  PYTHONPATH=<onnx-asr checkout>/src python3 onnx_port_bench.py \
      --kind tinyasr|peel --model DIR --quant int4|int8 --threads 1 --list L.tsv --out R.jsonl

Decoding is onnx-asr's greedy transducer search for both kinds (its only mode); the Peel
model card's own figures use sherpa-onnx with a beam of 4, so Peel is under-served here.
"""
from __future__ import annotations

import argparse
import importlib.metadata as md
import json
import re
import time
import wave

import numpy as np

# onnx-asr reads its version from package metadata; it is used here from a source checkout.
_version = md.version
md.version = lambda name: "0.14.0.dev0" if name == "onnx-asr" else _version(name)

import onnx_asr  # noqa: E402
import onnxruntime as rt  # noqa: E402

RATE = 16000
PEEL_PIECE_MIN_S, PEEL_PIECE_MAX_S = 15, 25  # the model card's own cut rule (peel_listen.py)


def rss_kb(field: str) -> int:
    with open("/proc/self/status", encoding="ascii") as f:
        for line in f:
            if line.startswith(field + ":"):
                return int(line.split()[1])
    return 0


def read_wav(path: str) -> np.ndarray:
    with wave.open(path, "rb") as w:
        assert w.getframerate() == RATE and w.getnchannels() == 1 and w.getsampwidth() == 2, path
        pcm = np.frombuffer(w.readframes(w.getnframes()), dtype=np.int16)
    return pcm.astype(np.float32) / 32768.0


def peel_pieces(audio: np.ndarray):
    """Cut long audio at its quietest 0.2 s between 15 s and 25 s, as peel_listen.py does."""
    while len(audio) > PEEL_PIECE_MAX_S * RATE:
        step = RATE // 5
        window = audio[PEEL_PIECE_MIN_S * RATE:PEEL_PIECE_MAX_S * RATE]
        loud = [np.square(window[i:i + step]).mean() for i in range(0, len(window) - step, step // 2)]
        cut = PEEL_PIECE_MIN_S * RATE + int(np.argmin(loud)) * (step // 2) + step // 2
        yield audio[:cut]
        audio = audio[cut:]
    if len(audio):
        yield audio


def peel_tidy(text: str) -> str:
    """Apply the model's inline marks: "hey <cap> peel <cap> <,>" becomes "Hey Peel,"."""
    out: list[str] = []
    for w in re.sub(r"(<[^<> ]+>)", r" \1 ", text).split():
        if w == "<cap>" and out:
            out[-1] = re.sub(r"[a-z]", lambda m: m[0].upper(), out[-1], count=1)
        elif w == "<upp>" and out:
            out[-1] = out[-1].upper()
        elif w in ("<.>", "<,>", "<?>"):
            if out:
                out[-1] += w[1]
        elif w not in ("<unk>", "<cap>", "<upp>"):
            out.append(w)
    return " ".join(out)


def main() -> None:
    p = argparse.ArgumentParser()
    p.add_argument("--kind", choices=("tinyasr", "peel"), required=True)
    p.add_argument("--model", required=True)
    p.add_argument("--quant", required=True)
    p.add_argument("--threads", type=int, default=1)
    p.add_argument("--list", required=True)
    p.add_argument("--out", required=True)
    p.add_argument("--repeat", type=int, default=2, help="runs per clip; the fastest is reported")
    p.add_argument("--no-arena", action="store_true",
                   help="ORT CPU arena and memory pattern off, as Peel's low-memory.cfg sets them")
    p.add_argument("--live-chunk", type=float, default=0.0,
                   help="simulate live text: re-decode the audio received so far every this many "
                        "seconds (two-pass word agreement, as moonshine_stream_ort.py stream)")
    a = p.parse_args()

    so = rt.SessionOptions()
    so.intra_op_num_threads = a.threads
    so.inter_op_num_threads = 1
    if a.no_arena:
        so.enable_cpu_mem_arena = False
        so.enable_mem_pattern = False
    if a.kind == "peel":
        # Peel's stateless decoder takes 3 previous tokens; onnx-asr's Kaldi class assumes 2.
        # Icefall's start context is [-1] * (context - 1) + [blank]; onnx-asr builds it for a
        # context of 2 only, and Peel's stateless decoder takes 3 previous tokens.
        from onnx_asr.models.kaldi import KaldiTransducer
        original_decode = KaldiTransducer._decode

        def decode_with_context_3(self, tokens, states, encoder_out):
            # Left-padding the history to 3 makes the original's "(-1, blank, *ids[-3:])[-3:]"
            # yield (-1, -1, blank), (-1, blank, t1), (blank, t1, t2) for the first three steps.
            padded = [([-1, -1, self._blank_idx] + list(ids))[-3:] for ids in tokens]
            return original_decode(self, padded, states, encoder_out)

        KaldiTransducer.CONTEXT_SIZE = 3
        KaldiTransducer._decode = decode_with_context_3
    rss_before = rss_kb("VmRSS")
    t0 = time.perf_counter()
    model = onnx_asr.load_model(
        "tinyasr" if a.kind == "tinyasr" else "kaldi-rnnt", a.model, quantization=None if a.quant == "fp32" else a.quant,
        sess_options=so, providers=["CPUExecutionProvider"])
    load_ms = (time.perf_counter() - t0) * 1000

    def transcribe(audio: np.ndarray) -> tuple[str, int]:
        if a.kind == "tinyasr":
            return model.recognize(audio, sample_rate=RATE, language="en"), 1
        parts = list(peel_pieces(audio))
        texts = [peel_tidy(model.recognize(np.pad(x, (0, max(0, RATE - len(x)))), sample_rate=RATE))
                 for x in parts]
        return " ".join(t for t in texts if t), len(parts)

    def norm_word(w: str) -> str:
        return "".join(ch for ch in w.lower() if ch.isalnum() or ch == "'")

    def live(audio: np.ndarray) -> dict:
        """An offline model as a live one: every `--live-chunk` seconds the whole audio so far
        is decoded again. A word is committed once two consecutive passes agree on it and on
        every word before it; committed words are never changed (the editor holds them), so the
        final text can differ from one batch pass. Retractions count shown, uncommitted words
        that the next pass changed or dropped."""
        chunk = int(round(a.live_chunk * RATE))
        passes, prev, committed = [], [], []
        retractions, first_text_s, first_commit_s = 0, None, None
        received = 0
        while received < len(audio):
            received = min(len(audio), received + chunk)
            t = time.perf_counter()
            text, _ = transcribe(audio[:received])
            ms = (time.perf_counter() - t) * 1000
            words = text.split()
            norm, prev_norm = [norm_word(w) for w in words], [norm_word(w) for w in prev]
            agree = 0
            while agree < min(len(norm), len(prev_norm)) and norm[agree] == prev_norm[agree]:
                agree += 1
            newly = words[len(committed):agree] if agree > len(committed) else []
            committed += newly
            if words and first_text_s is None:
                first_text_s = received / RATE
            if newly and first_commit_s is None:
                first_commit_s = received / RATE
            pend_prev, pend_now = prev_norm[len(committed) - len(newly):], norm[len(committed) - len(newly):]
            retractions += sum(1 for x, y in zip(pend_prev, pend_now) if x != y) + max(0, len(pend_prev) - len(pend_now))
            passes.append([round(received / RATE, 2), round(ms, 1), len(words)])
            prev = words
        return {"text": " ".join(committed + prev[len(committed):]), "batch_text": " ".join(prev),
                "passes": passes, "sum_pass_ms": round(sum(x[1] for x in passes), 1),
                "max_pass_ms": max(x[1] for x in passes), "first_text_s": first_text_s,
                "first_commit_s": first_commit_s, "retractions": retractions,
                "committed_before_final": len(committed)}

    with open(a.list, encoding="utf-8") as f:
        clips = [line.rstrip("\n").split("\t") for line in f if line.strip()]
    transcribe(read_wav(clips[0][1])[:RATE * 2])  # warm-up, not timed
    with open(a.out, "w", encoding="utf-8") as out:
        out.write(json.dumps({
            "kind": "run", "engine": "onnx-asr@306c9db greedy", "ort": rt.__version__, "port": a.kind,
            "asr": a.model, "quant": a.quant, "mode": "live-sim" if a.live_chunk else "file",
            "live_chunk_s": a.live_chunk, "threads": a.threads, "beam": 1,
            "repeat": a.repeat, "arena": not a.no_arena, "load_ms": round(load_ms, 2),
            "rss_before_load_kb": rss_before, "rss_after_load_kb": rss_kb("VmRSS")}) + "\n")
        for clip_id, path in clips:
            audio = read_wav(path)
            if a.live_chunk:
                r = live(audio)
                seconds = len(audio) / RATE
                out.write(json.dumps({"kind": "clip", "id": clip_id, "seconds": round(seconds, 3),
                                      "total_ms": r["sum_pass_ms"],
                                      "rtf": round(r["sum_pass_ms"] / 1000 / seconds, 5), **r},
                                     ensure_ascii=False) + "\n")
                out.flush()
                continue
            best, text, pieces = None, "", 0
            for _ in range(a.repeat):
                t = time.perf_counter()
                text, pieces = transcribe(audio)
                ms = (time.perf_counter() - t) * 1000
                best = ms if best is None else min(best, ms)
            seconds = len(audio) / RATE
            out.write(json.dumps({
                "kind": "clip", "id": clip_id, "seconds": round(seconds, 3), "text": text,
                "total_ms": round(best, 2), "rtf": round(best / 1000 / seconds, 5),
                "pieces": pieces}, ensure_ascii=False) + "\n")
            out.flush()
        out.write(json.dumps({"kind": "end", "rss_peak_kb": rss_kb("VmHWM")}) + "\n")


if __name__ == "__main__":
    main()
