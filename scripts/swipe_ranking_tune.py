#!/usr/bin/env python3
"""Tune how length, frequency and sentence context are weighed for English swipes, together.

Input: build/swipe-context/ranking.jsonl (`SwipeSentenceContextEval.dumpRankingParts`): per trace
the surviving candidates with their raw CTC score and ln frequency, and up to three previous words.

  final   = ctc / len^GAMMA + BETA * len + LAMBDA * ln(freq)          (CtcScoringParams)
  ranked  = final + W * ln(r)  over the best 8 by `final`             (SwipeSentenceContext)
  r       = (seen + A) / (expected + A)

`expected` is how often the word would follow the previous one by chance (tokens(prev) * P(word)),
`seen` how often it did. An unlisted pair counts as seen `backoff * expected` times. A = 0 is the
plain ratio, with the backoff for every word the model does not name. With A > 0 a word too rare
to have been expected stays neutral.

Data: TUNE = the first 5,000 traces of the shuffle, which earlier rounds have read; FRESH = the
other held-out traces, first read here. The synthetic rare-word swipes are split by word. Constants
are picked on TUNE; FRESH is read for the picked ones only (--fresh).
Usage: python3 scripts/swipe_ranking_tune.py [--lm F] [--fresh]
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import random
from pathlib import Path

import numpy as np

from swipe_context_sweep import Cklm

SHIPPED = dict(gamma=0.9, beta=0.25, lam=4.0, w=0.2, a=0.0)
# Fixed on TUNE before FRESH was read (docs/eval/2026-12-22-swipe-context-and-tolerance.md).
RARE_AWARE = dict(SHIPPED, a=0.1, w=0.2)
JOINT = dict(gamma=0.7, beta=0.5, lam=5.5, w=0.4, a=1.0)
SEEN_TRACES = 5000
BAR = 8


class Data:
    """Candidates of every (trace, context) pair as padded matrices."""

    def __init__(self, rows: list[dict], lm: Cklm, tokens: float):
        width = max(len(r["c"]) for r in rows)
        n = len(rows)
        self.rows = rows
        self.ctc = np.full((n, width), -1e9)
        self.len = np.ones((n, width))
        self.lnf = np.zeros((n, width))
        self.hit = np.zeros((n, width), bool)
        self.owner, self.weight, seen, exp = [], [], [], []
        for i, r in enumerate(rows):
            for j, (w, c, f) in enumerate(r["c"]):
                self.ctc[i, j], self.len[i, j], self.lnf[i, j] = c, len(w), f
                self.hit[i, j] = w == r["word"]
            for prev in r["prev"] or [""]:
                self.owner.append(i)
                self.weight.append(1 / max(1, len(r["prev"])))
                s, e = np.zeros(width), np.zeros(width)
                pid = lm.word_id(prev.lower()) if prev else None
                row = lm.row(pid) if pid is not None else None
                if row is not None:
                    count = tokens * lm.uni[pid]
                    for j, (w, _, _) in enumerate(r["c"]):
                        wid = lm.word_id(w)
                        # An unnamed word: expected so rarely that only the prior speaks.
                        e[j] = count * lm.uni[wid] if wid is not None else 1e-6
                        p = row[0].get(wid) if wid is not None else None
                        s[j] = count * p if p is not None else row[1] * e[j]
                seen.append(s)
                exp.append(e)
        self.owner, self.weight = np.array(self.owner), np.array(self.weight)
        self.seen, self.exp = np.array(seen), np.array(exp)

    def correct(self, gamma: float, beta: float, lam: float, w: float, a: float) -> np.ndarray:
        """Per (trace, context): is the picked word the target?"""
        final = self.ctc / self.len ** gamma + beta * self.len + lam * self.lnf
        cut = np.sort(final, axis=1)[:, -min(BAR, final.shape[1])][:, None]
        final = np.where(final >= cut, final, -1e9)
        # The app reads the slate's rounded softmax permille, floored at 1.
        soft = np.exp(final - final.max(1, keepdims=True))
        score = np.log(np.maximum(np.rint(1000 * soft / soft.sum(1, keepdims=True)), 1))
        score = np.where(final > -1e8, score, -1e9)
        ratio = np.log((self.seen + a + 1e-9) / (self.exp + a + 1e-9)) if w else 0.0
        order = score[self.owner] + w * ratio + 1e-6 * np.clip(final[self.owner], -1e6, None)
        best = order.argmax(1)
        return self.hit[self.owner, best]

    def rate(self, ok: np.ndarray) -> float:
        return 100 * float((ok * self.weight).sum() / self.weight.sum())

    def versus(self, ok: np.ndarray, base: np.ndarray) -> tuple[float, float]:
        return float((self.weight * (ok & ~base)).sum()), float((self.weight * (~ok & base)).sum())

    def interval(self, ok: np.ndarray, base: np.ndarray) -> tuple[float, float]:
        """95 % bootstrap interval of the change in points, resampling traces."""
        diff = np.bincount(self.owner, self.weight * (ok.astype(float) - base), len(self.rows))
        rng = np.random.default_rng(1)
        means = [100 * diff[rng.integers(0, len(diff), len(diff))].mean() for _ in range(2000)]
        return float(np.percentile(means, 2.5)), float(np.percentile(means, 97.5))


def half(key: str) -> bool:
    return hashlib.sha256(key.encode()).digest()[0] % 2 == 0


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--lm", type=Path, default=Path("src/main/assets/lm_swipe/en.cklm"))
    ap.add_argument("--data", type=Path, default=Path("build/swipe-context/ranking.jsonl"))
    ap.add_argument("--fresh", action="store_true", help="score the fresh traces with the two fixed candidates, nothing else")
    args = ap.parse_args()
    aliases = json.loads(Path("src/main/assets/dictionaries/contractions_non_paired.json").read_text())
    lm = Cklm(args.lm, {k: v for k, v in aliases.items() if isinstance(v, str)})
    corpus = json.loads(args.lm.with_suffix(".json").read_text())["corpus"]
    tokens = sum(corpus["trainTokens"][k] * w for k, w in corpus["weights"].items())
    rows = [r for r in map(json.loads, args.data.open()) if r["known"] and r["c"]]
    human = [r for r in rows if r["id"].split(":")[0] in ("val", "test")]
    sets = {"tune": [r for r in human if r["n"] < SEEN_TRACES], "fresh": [r for r in human if r["n"] >= SEEN_TRACES]}
    for name in ("rare", "modern"):
        mine = [r for r in rows if r["id"].startswith(name + ":")]
        sets[name + "-tune"] = [r for r in mine if half(r["word"])]
        sets[name + "-fresh"] = [r for r in mine if not half(r["word"])]
    sets = {k: v for k, v in sets.items() if ("fresh" in k) == args.fresh}
    data = {k: Data(v, lm, tokens) for k, v in sets.items() if v}
    base = {k: d.correct(**SHIPPED) for k, d in data.items()}
    print(f"{args.lm}: {tokens:.0f} weighted tokens; " + ", ".join(f"{k} {len(d.rows)}" for k, d in data.items()))

    def show(name: str, p: dict) -> None:
        cells = []
        for k, d in data.items():
            ok = d.correct(**p)
            f, b = d.versus(ok, base[k])
            lo, hi = d.interval(ok, base[k])
            cells.append(f"{k} {d.rate(ok):.2f} (+{f:.0f}/-{b:.0f}; {lo:+.2f}..{hi:+.2f})")
        print(f"  {name:34s} " + "  ".join(cells))

    show("shipped", SHIPPED)
    if args.fresh:
        show("rare-aware", RARE_AWARE)
        show("joint", JOINT)
        base = {k: d.correct(**RARE_AWARE) for k, d in data.items()}
        show("joint against rare-aware", JOINT)
        return
    show("no context", {**SHIPPED, "w": 0.0})
    tune = data["tune"]
    print("\n1. how rare words are treated (A), context weight (W); other weights as shipped")
    grid = []
    for a in (0.0, 0.1, 0.3, 1.0, 3.0, 10.0):
        for w in (0.15, 0.2, 0.25, 0.3, 0.4):
            p = {**SHIPPED, "a": a, "w": w}
            grid.append((tune.rate(tune.correct(**p)), -w, a))
            show(f"A={a} W={w}", p)
    _, w, a = max(grid)
    step1 = {**SHIPPED, "a": a, "w": -w}
    print("\n2. all five together (coordinate search from random starts, tune only)")
    axes = {"gamma": np.arange(0.5, 1.21, 0.05), "beta": np.arange(-0.5, 1.51, 0.125), "lam": np.arange(1.0, 9.1, 0.5),
            "w": np.arange(0.05, 0.61, 0.05), "a": np.array([0.0, 0.1, 0.3, 1.0, 3.0, 10.0])}
    rng = random.Random(1)
    best = (tune.rate(tune.correct(**step1)), step1)
    for start in range(4):
        p = dict(step1) if start == 0 else {k: float(rng.choice(list(v))) for k, v in axes.items()}
        score = tune.rate(tune.correct(**p))
        while True:
            before = score
            for k, values in axes.items():
                for v in values:
                    s = tune.rate(tune.correct(**{**p, k: float(v)}))
                    if s > score + 1e-9:
                        score, p = s, {**p, k: float(v)}
            if score <= before + 1e-9:
                break
        print(f"  start {start}: {score:.3f} at " + " ".join(f"{k}={v:.3g}" for k, v in p.items()))
        best = max(best, (score, p), key=lambda x: x[0])
    print("\nPicked")
    show("shipped", SHIPPED)
    show("1 " + " ".join(f"{k}={v:.3g}" for k, v in step1.items() if k in "wa"), step1)
    show("2 joint", best[1])
    print("  joint:", {k: round(v, 3) for k, v in best[1].items()})


if __name__ == "__main__":
    main()
