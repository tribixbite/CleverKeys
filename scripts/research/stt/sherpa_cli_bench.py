#!/usr/bin/env python3
"""Benchmark an offline transducer in sherpa-onnx's own `sherpa-onnx-offline` program.

Research driver for docs/research/2026-12-29-tinyasr-ecosystem-and-new-models.md. It exists
because sherpa-onnx is the runtime Peel Listen 1 was published for (modified beam search, four
paths) and the one the per-language TinyASR exports target, and it has no Python wheel for Termux.
The Linux arm64 release build runs here under glibc-runner (`grun`), one process per decoded file:

    grun <dir>/bin/sherpa-onnx-offline --encoder=... --decoding-method=... clip.wav

With --adb the same program runs on a phone instead (sherpa-onnx's Termux build pushed to
/data/local/tmp, pinned with toybox taskset, memory from toybox `time -v`).

Per clip the driver records the program's own "Elapsed seconds" (decode only, model load
excluded; summed over a clip's pieces), "recognizer created in" (load) and the process's peak
resident memory, which includes the model load because each process loads it.
The fastest of --repeat runs is reported, as in onnx_port_bench.py, whose JSONL layout this
follows so tinyasr_score.py scores both.

--kind peel cuts recordings over 25 s at the quietest 0.2 s between 15 s and 25 s and rewrites the
inline marks (<cap>, <upp>, <.>, <,>, <?>), both copied from the model's peel_listen.py.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import shlex
import subprocess
import sys
import tempfile
import wave

import numpy as np

RATE = 16000


def read_wav(path: str) -> np.ndarray:
    """16 kHz mono 16-bit PCM as float32 in [-1, 1]."""
    with wave.open(path, "rb") as w:
        if (w.getframerate(), w.getnchannels(), w.getsampwidth()) != (RATE, 1, 2):
            raise ValueError(f"{path}: expected 16 kHz mono 16-bit PCM")
        return np.frombuffer(w.readframes(w.getnframes()), dtype="<i2").astype(np.float32) / 32768.0


def write_wav(path: str, audio: np.ndarray) -> None:
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes((np.clip(audio, -1.0, 1.0) * 32767.0).astype("<i2").tobytes())


def peel_pieces(audio: np.ndarray, shortest: int = 15, longest: int = 25):
    """peel_listen.py `_pieces`: the model skips words past 30 s, so cut at the quietest moment."""
    while len(audio) > longest * RATE:
        step = RATE // 5
        window = audio[shortest * RATE:longest * RATE]
        loud = [np.square(window[i:i + step]).mean() for i in range(0, len(window) - step, step // 2)]
        cut = shortest * RATE + int(np.argmin(loud)) * (step // 2) + step // 2
        yield audio[:cut]
        audio = audio[cut:]
    if len(audio):
        yield audio


def peel_tidy(text: str) -> str:
    """peel_listen.py `_tidy`: "hey <cap> peel <cap> <,>" becomes "Hey Peel,"."""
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


def run_once(cmd: list[str], env: dict[str, str]) -> tuple[list[str], float, float, int, str]:
    """Run the program once: (texts in file order, decode s, load s, peak RSS kB, raw output).

    Peak memory is the child's ru_maxrss here, or toybox `time -v`'s "Max RSS (KiB)" line when
    the program ran on a phone over adb (the local child is then only the adb client).
    """
    proc = subprocess.Popen(cmd, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    raw = proc.stdout.read().decode("utf-8", "replace")
    _, status, usage = os.wait4(proc.pid, 0)
    proc.returncode = os.waitstatus_to_exitcode(status)
    if proc.returncode != 0:
        raise RuntimeError(f"sherpa-onnx-offline exited {proc.returncode}:\n{raw[-2000:]}")
    remote_rss = re.search(r"Max RSS \(KiB\): (\d+)", raw)
    peak_kb = int(remote_rss[1]) if remote_rss else usage.ru_maxrss
    # The program logs each result as one JSON line but cuts log lines at 4,096 characters, so
    # long results are not valid JSON: read only the "text" string, which comes early in the line.
    texts = [json.loads('"' + m[1] + '"') for line in raw.splitlines() if line.startswith('{"lang"')
             for m in [re.search(r'"text": "((?:[^"\\]|\\.)*)"', line)] if m]
    elapsed = re.search(r"Elapsed seconds: ([0-9.]+) s", raw)
    load = re.search(r"recognizer created in ([0-9.]+) s", raw)
    if not elapsed or not texts:
        raise RuntimeError(f"unparsed output:\n{raw[-2000:]}")
    return texts, float(elapsed[1]), float(load[1]) if load else float("nan"), peak_kb, raw


def main() -> None:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--sherpa", required=True, help="unpacked sherpa-onnx release directory (bin/, lib/)")
    p.add_argument("--kind", choices=("tinyasr", "peel"), required=True)
    p.add_argument("--encoder", required=True)
    p.add_argument("--decoder", required=True)
    p.add_argument("--joiner", required=True)
    p.add_argument("--tokens", required=True)
    p.add_argument("--model-type", default="transducer")
    p.add_argument("--method", choices=("greedy_search", "modified_beam_search"), required=True)
    p.add_argument("--paths", type=int, default=4, help="max active paths for modified_beam_search")
    p.add_argument("--provider", default="cpu", help='e.g. "cpu:<session .cfg>" as peel_listen.py passes')
    p.add_argument("--threads", type=int, default=1)
    p.add_argument("--launcher", default="grun", help="glibc launcher; empty for a native build")
    p.add_argument("--adb", help="adb serial: run on that phone. --sherpa and the model paths are then "
                                 "paths on the phone, and clips are pushed to --remote-wav")
    p.add_argument("--remote-wav", default="/data/local/tmp/stt-bench/wav")
    p.add_argument("--taskset", help="CPU mask for toybox taskset on the phone, e.g. 100")
    p.add_argument("--label", required=True)
    p.add_argument("--list", required=True)
    p.add_argument("--out", required=True)
    p.add_argument("--repeat", type=int, default=2, help="runs per clip; the fastest is reported")
    a = p.parse_args()

    env = dict(os.environ) if a.adb else dict(os.environ, LD_LIBRARY_PATH=os.path.join(a.sherpa, "lib"))
    base = ([] if a.adb else [a.launcher] if a.launcher else []) + [
        os.path.join(a.sherpa, "bin", "sherpa-onnx-offline"),
        f"--encoder={a.encoder}", f"--decoder={a.decoder}", f"--joiner={a.joiner}", f"--tokens={a.tokens}",
        f"--model-type={a.model_type}", f"--num-threads={a.threads}", f"--decoding-method={a.method}",
        f"--max-active-paths={a.paths}", f"--provider={a.provider}"]
    beam = a.paths if a.method == "modified_beam_search" else 1
    pushed: set[str] = set()

    def command(files: list[str]) -> list[str]:
        """The local command line, or one `adb shell` line that runs the same program on the phone."""
        if not a.adb:
            return base + files
        remote = []
        for f in files:
            remote.append(f"{a.remote_wav}/{os.path.basename(f)}")
            if f not in pushed:
                subprocess.run(["adb", "-s", a.adb, "push", f, remote[-1]], check=True, capture_output=True)
                pushed.add(f)
        pin = f"toybox taskset {a.taskset} " if a.taskset else ""
        line = (f"LD_LIBRARY_PATH={a.sherpa}/lib toybox time -v {pin}"
                + " ".join(shlex.quote(x) for x in base + remote) + " 2>&1")
        return ["adb", "-s", a.adb, "shell", line]

    clips = [line.rstrip("\n").split("\t")[:2] for line in open(a.list, encoding="utf-8") if line.strip()]
    with open(a.out, "w", encoding="utf-8") as out, tempfile.TemporaryDirectory() as tmp:
        header_at = out.tell()
        loads: list[float] = []
        peak = 0
        records: list[dict] = []
        for clip_id, path in clips:
            audio = read_wav(path)
            if a.kind == "peel":
                files = []
                for i, part in enumerate(peel_pieces(audio)):
                    part = np.pad(part, (0, max(0, RATE - len(part))))  # the model needs one second
                    files.append(os.path.join(tmp, f"{clip_id}.{i}.wav"))
                    write_wav(files[-1], part)
            else:
                files = [path]
            best = None
            for _ in range(a.repeat):
                # One process per piece, as peel_listen.py decodes one stream per piece. Several
                # files in one run would also lose text: the program logs all results in one
                # message that it cuts at 4,096 characters.
                texts, elapsed, rss = [], 0.0, 0
                for f in files:
                    t, e, load, r, _raw = run_once(command([f]), env)
                    if len(t) != 1:
                        raise RuntimeError(f"{clip_id}: expected one result, got {len(t)}")
                    texts += t
                    elapsed += e
                    rss = max(rss, r)
                    loads.append(load)
                peak = max(peak, rss)
                if best is None or elapsed < best[1]:
                    best = (texts, elapsed, rss)
            texts = [peel_tidy(t) if a.kind == "peel" else t.strip() for t in best[0]]
            seconds = len(audio) / RATE
            records.append({"kind": "clip", "id": clip_id, "seconds": round(seconds, 3),
                            "text": " ".join(t for t in texts if t), "total_ms": round(best[1] * 1000, 1),
                            "rtf": round(best[1] / seconds, 5), "pieces": len(files), "rss_peak_kb": best[2]})
            print(records[-1]["id"], records[-1]["total_ms"], records[-1]["text"][:70], flush=True)
        out.seek(header_at)
        out.write(json.dumps({
            "kind": "run", "engine": f"sherpa-onnx-offline {a.label}", "port": a.kind, "asr": a.encoder,
            "quant": a.label, "mode": "file", "threads": a.threads, "beam": beam, "repeat": a.repeat,
            "method": a.method, "provider": a.provider,
            "device": a.adb or "local", "taskset": a.taskset,
            "load_ms": round(float(np.median(loads)) * 1000, 1), "one_process_per_clip": True}) + "\n")
        for r in records:
            out.write(json.dumps(r, ensure_ascii=False) + "\n")
        out.write(json.dumps({"kind": "end", "rss_peak_kb": peak}) + "\n")


if __name__ == "__main__":
    sys.exit(main())
