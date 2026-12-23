#!/usr/bin/env python3
"""Sentence context for swipes in a CKDT language, on human traces in their real sentence order.

FUTO swipe-5 rows follow the prompted sentences, so the word before a trace is the row before it.
Protocol and result: docs/eval/2026-12-23-german-swipe-context.md.

  dump   decode every trace with the shipped encoder, list and preset (ctc_accent_key_eval's copy of
         the decoder; accented keys folded, as the app does) and write the top 8 with final scores;
  score  re-rank them as SwipeSentenceContext does and compare.

Usage (python3 with onnxruntime + numpy, and ~/git/swype/CleverKeys-ML/ctc):
    python3 scripts/swipe_context_lang_eval.py dump  de german build/swipe-context/de-german.jsonl
    python3 scripts/swipe_context_lang_eval.py score de MODEL.cklm build/swipe-context/de-*.jsonl
"""
from __future__ import annotations

import gzip
import json
import math
import os
import random
import sys
from collections import Counter
from multiprocessing import Pool
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))

WEIGHT, PRIOR, TOP = 0.2, 0.1, 8  # SwipeSentenceContext.WEIGHT / PRIOR, the bar's slate size
PENALTIES = [0.25, 0.5, 1.0, 2.0]
AZ = [chr(97 + i) for i in range(26)]
_state: dict = {}


def _init(lang: str, layout: str) -> None:
    import numpy as np
    import onnxruntime as ort
    import ctc_accent_key_eval as ctc
    ctc.APP = ROOT  # the lists and model of this checkout
    options = ort.SessionOptions()
    options.intra_op_num_threads = 1
    keys = {k["letter"]: k for k in
            json.loads((ROOT / f"src/test/resources/layouts/futo_{layout}.json").read_text())["keys"]}
    extra = [c for c in keys if c not in AZ and ctc.project(c) and len(ctc.project(c)) == 1]
    slots, mask = np.zeros((64, 2), np.float32), np.zeros(64, bool)
    for i, c in enumerate(AZ + extra):
        slots[i], mask[i] = (keys[c]["cx"], keys[c]["cy"]), True
    _state.update(np=np, ctc=ctc, slots=slots, mask=mask, extra=extra, trie=ctc.trie_for(lang),
                  session=ort.InferenceSession(str(ROOT / "src/main/assets/models/ctc_swipe_encoder.onnx"),
                                               options, providers=["CPUExecutionProvider"]))


def _decode(row: dict) -> dict:
    np, ctc = _state["np"], _state["ctc"]
    xs, ys, ts = (list(c) for c in zip(*row["pts"]))
    full = _state["session"].run(["log_emissions"], {
        "features": ctc.featurize(xs, ys, ts)[None],
        "layout_keys": _state["slots"][None], "layout_mask": _state["mask"][None]})[0][0]
    log_probs = np.empty((full.shape[0], 27), np.float32)
    log_probs[:, :26], log_probs[:, 26] = full[:, :26], full[:, 64]
    for j, c in enumerate(_state["extra"]):
        base = ord(ctc.project(c)) - 97
        log_probs[:, base] = np.logaddexp(log_probs[:, base], full[:, 26 + j])
    beam = ctc.futo_viterbi_beam(log_probs, AZ, 26, _state["trie"], 100, TOP, *ctc.PRESET)
    target = ctc.project(row["word"])
    return {"word": row["word"], "target": target, "known": bool(target and _state["trie"].contains(target)),
            "slate": [[w, round(float(s), 5)] for w, s in beam]}


def dump(lang: str, layout: str, out: Path) -> None:
    with gzip.open(Path.home() / f".cache/cleverkeys-test/futo_swipe5_{layout}.jsonl.gz", "rt") as f:
        rows = [json.loads(line) for line in f]
    # Not a `with` block: Pool.terminate() hangs on Android once ONNX Runtime has run in the workers.
    pool = Pool(4, _init, (lang, layout))
    with out.open("w") as w:
        for n, (row, got) in enumerate(zip(rows, pool.imap(_decode, rows, chunksize=20))):
            got.update(n=n, prev=rows[n - 1]["word"].lower() if n else "")
            w.write(json.dumps(got, ensure_ascii=False) + "\n")
            if n % 500 == 0:
                print(layout, n, len(rows), flush=True)
    for worker in pool._pool:
        worker.kill()
    os._exit(0)


def load_forms(lang: str) -> dict[str, str]:
    """Letter surface -> its most frequent spelling, the one the bar shows first."""
    import ctc_accent_key_eval as ctc
    best: dict[str, tuple[int, str]] = {}
    for word, rank in ctc.read_ckdt_v2(ROOT / f"src/main/assets/dictionaries/{lang}_enhanced.bin"):
        key = ctc.project(word)
        if key and (key not in best or rank < best[key][0]):
            best[key] = (rank, word)
    return {k: w for k, (_, w) in best.items()}


def score(lang: str, model: Path, files: list[Path]) -> None:
    from swipe_context_sweep import Cklm
    corpus = json.loads(model.with_suffix(".json").read_text())["corpus"]
    tokens = sum(n * corpus["weights"][k] for k, n in corpus["trainTokens"].items())
    aliases = json.loads((ROOT / f"src/main/assets/dictionaries/contractions_{lang}.json").read_text())
    lm = Cklm(model, {k: v for k, v in aliases.items() if isinstance(v, str)})
    forms = load_forms(lang)
    english = {line.split("\t")[0] for line in
               (ROOT / f"src/main/assets/dictionaries/word_origins_{lang}.tsv").read_text().splitlines()
               if line and not line.startswith("#")}

    def unigram(word: str) -> float:
        wid = lm.word_id(word)
        return lm.uni[wid] if wid is not None else math.exp(-255 / 16)

    def ln_ratio(prev: str, word: str) -> float:  # StaticContextLm.evidenceRatio
        pid = lm.word_id(prev)
        if pid is None or lm.row(pid) is None:
            return 0.0
        expected = tokens * lm.uni[pid] * unigram(word)
        return math.log((math.exp(lm.ln_ratio(prev, word)) * expected + PRIOR) / (expected + PRIOR))

    def pick(r: dict, weight: float, penalty: float) -> str:
        if not r["slate"]:
            return ""
        top = r["slate"][0][1]
        z = sum(math.exp(s - top) for _, s in r["slate"])
        best, best_score = "", -math.inf
        for surface, s in r["slate"]:
            form = forms[surface]
            permille = max(round(1000 * math.exp(s - top) / z), 1)  # the app keeps integer scores
            value = math.log(permille) + (weight * ln_ratio(r["prev"], form) if weight else 0.0)
            value -= penalty * (form in english)
            if value > best_score:
                best, best_score = surface, value
        return best

    rows = []
    for path in files:
        part = [json.loads(line) for line in path.open()]
        rows += [dict(r, file=path.stem, half=r["n"] * 2 // len(part)) for r in part if r["known"]]
    for r in rows:
        r["got"] = {(w, d): pick(r, w, d) == r["target"] for w in (0.0, WEIGHT) for d in [0.0, *PENALTIES]}
        r["base"], r["ctx"] = pick(r, 0.0, 0.0), pick(r, WEIGHT, 0.0)

    def compare(name: str, sel: list[dict], a, b) -> None:
        fixed = sum(r["got"][b] and not r["got"][a] for r in sel)
        broken = sum(r["got"][a] and not r["got"][b] for r in sel)
        blocks: dict[tuple, list[int]] = {}
        for r in sel:
            block = blocks.setdefault((r["file"], r["n"] // 20), [0, 0])
            block[0] += r["got"][b] - r["got"][a]
            block[1] += 1
        pairs, rng, deltas = list(blocks.values()), random.Random(20261223), []
        for _ in range(10000):
            draw = rng.choices(pairs, k=len(pairs))
            deltas.append(100 * sum(d for d, _ in draw) / sum(n for _, n in draw))
        deltas.sort()
        n = len(sel)
        print(f"{name:34s} n {n:5d}  {100 * sum(r['got'][a] for r in sel) / n:6.2f} -> "
              f"{100 * sum(r['got'][b] for r in sel) / n:6.2f}  +{fixed}/-{broken}  "
              f"[{deltas[250]:+.3f}, {deltas[9749]:+.3f}]")

    none, ctx = (0.0, 0.0), (WEIGHT, 0.0)
    compare("context, all", rows, none, ctx)
    for name in sorted({r["file"] for r in rows}):
        compare(f"context, {name}", [r for r in rows if r["file"] == name], none, ctx)
    tune, confirm = [r for r in rows if r["half"] == 0], [r for r in rows if r["half"] == 1]
    for w in (0.0, WEIGHT):
        for d in PENALTIES:
            compare(f"tune: penalty {d}, W {w}", tune, (w, 0.0), (w, d))
        best = max(PENALTIES, key=lambda d: sum(r["got"][(w, d)] for r in tune))
        compare(f"CONFIRM: penalty {best}, W {w}", confirm, (w, 0.0), (w, best))
    to_english = [r for r in rows if r["base"] != r["target"] and forms.get(r["base"]) in english]
    print(f"misses whose winner is tagged English: {len(to_english)} of "
          f"{sum(r['base'] != r['target'] for r in rows)}; fixed by context "
          f"{sum(r['ctx'] == r['target'] for r in to_english)}")
    for label, sel in (("fixed", [r for r in rows if r["ctx"] == r["target"] != r["base"]]),
                       ("broken", [r for r in rows if r["base"] == r["target"] != r["ctx"]])):
        print(f"{label}:", ", ".join(k for k, _ in Counter(
            f"{r['prev']} {r['base'] if label == 'fixed' else r['target']}→"
            f"{r['target'] if label == 'fixed' else r['ctx']}" for r in sel).most_common(45)))


if __name__ == "__main__":
    if sys.argv[1] == "dump":
        dump(sys.argv[2], sys.argv[3], Path(sys.argv[4]))
    else:
        score(sys.argv[2], Path(sys.argv[3]), [Path(p) for p in sys.argv[4:]])
