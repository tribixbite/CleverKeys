#!/usr/bin/env python3
"""Sweep the static-LM context weight and the geometric second opinion for swipes.

Input: build/swipe-context/slates.jsonl from SwipeSentenceContextEval (held-out FUTO val/test
swipes, bench traces excluded, each with up to 3 real sentence contexts), and a CKLM model.

Score of a candidate:  final + W * ln(contextRatio(prev, w)) + G * ln((geo + 1) / 1001)
`contextRatio` is StaticContextLm's: P(w|prev)/P(w), the backoff alpha(prev) for an unlisted or
unknown word, and 1 after a previous word without continuations.

Protocol: constants are picked on the TUNE half (trace-id hash) and read once on CONFIRM.
Traces are the unit: a trace's contexts are averaged, so repeated contexts add no weight. The
bench's own sentences are reported, never tuned on.

Usage: python3 -I scripts/swipe_context_sweep.py [--slates F] [--lm F]
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import struct
from collections import Counter
from pathlib import Path

WEIGHTS = [0.0, 0.1, 0.15, 0.2, 0.25, 0.3, 0.4]
GEO = [0.0, 0.05, 0.1, 0.2, 0.3, 0.5]


class Cklm:
    """Reader of the CKLM v1 layout documented in build_static_lm.py."""

    def __init__(self, path: Path, aliases: dict[str, str]):
        b = path.read_bytes()
        _, _, _, vocab, prevs, _, index, conts = struct.unpack_from("<HH4sIIIII", b, 4)
        self.b, self.index, self.conts = b, index, conts
        self.ids: dict[str, int] = {}
        self.uni: list[float] = []
        pos, last = 32, b""
        for i in range(vocab):
            common, n = b[pos], b[pos + 1]
            last = last[:common] + b[pos + 2 : pos + 2 + n]
            self.ids[last.decode()] = i
            self.uni.append(math.exp(-b[pos + 2 + n] / 16))
            pos += 3 + n
        self.rows = {}
        for i in range(prevs):
            wid, off, count = struct.unpack_from("<IIH", b, index + 10 * i)
            self.rows[wid] = (off, count)
        self.aliases = {k: v.lower() for k, v in aliases.items() if v.lower() in self.ids}
        self.cache: dict[int, tuple[dict[int, float], float] | None] = {}

    def word_id(self, w: str) -> int | None:
        return self.ids.get(self.aliases.get(w, w))

    def row(self, wid: int):
        if wid not in self.cache:
            entry = self.rows.get(wid)
            if entry is None:
                self.cache[wid] = None
            else:
                pos, word, probs = self.conts + entry[0], 0, {}
                for _ in range(entry[1]):
                    shift = delta = 0
                    while True:
                        byte = self.b[pos]
                        pos += 1
                        delta |= (byte & 0x7F) << shift
                        if not byte & 0x80:
                            break
                        shift += 7
                    word += delta
                    probs[word] = math.exp(-self.b[pos] / 16)
                    pos += 1
                num = max(1 - sum(probs.values()), 1e-3)
                den = max(1 - sum(self.uni[w] for w in probs), 1e-3)
                self.cache[wid] = (probs, num / den)
        return self.cache[wid]

    def ln_ratio(self, prev: str, w: str) -> float:
        pid = self.word_id(prev.lower()) if prev else None
        row = self.row(pid) if pid is not None else None
        if row is None:
            return 0.0
        wid = self.word_id(w)
        p = row[0].get(wid) if wid is not None else None
        return math.log(p / self.uni[wid]) if p is not None else math.log(row[1])


def load(path: Path, lm: Cklm) -> list[dict]:
    rows = []
    for line in path.open():
        r = json.loads(line)
        if not r["known"] or not r["ctx"]:
            continue
        s = r["slates"]
        geo = {w: math.log((x + 1) / 1001) for w, x in s.get("geo", [])}
        beam = [(w, x, geo.get(w, math.log(1 / 1001))) for w, x in s["base"]]
        extra = [(w, x, geo.get(w, math.log(1 / 1001))) for w, x in s.get("forced", [])]
        rows.append({
            "id": r["id"], "word": r["word"], "beam": beam, "extra": extra,
            "base": s["base"][0][0] if s["base"] else None,
            "tune": hashlib.sha256(r["id"].encode()).digest()[0] % 2 == 0,
            "ctx": [(c["prev"], {w: lm.ln_ratio(c["prev"], w) for w, _, _ in beam + extra}) for c in r["ctx"]],
        })
    return rows


def pick(r: dict, ratios: dict[str, float], w: float, g: float) -> str | None:
    # With g = 0 a geometric-only word must not compete: the shipped decode never held it.
    cands = r["beam"] + r["extra"] if g else r["beam"]
    return max(cands, key=lambda c: c[1] + w * ratios[c[0]] + g * c[2])[0] if cands else None


def evaluate(rows, w: float, g: float):
    hit = fixed = broken = 0.0
    ex_f, ex_b = Counter(), Counter()
    for r in rows:
        base = r["base"] == r["word"]
        for prev, ratios in r["ctx"]:
            got = pick(r, ratios, w, g)
            ok = got == r["word"]
            share = 1 / len(r["ctx"])
            hit += share * ok
            if ok and not base:
                fixed += share
                ex_f[f'{prev} {r["base"]}→{r["word"]}'] += 1
            if base and not ok:
                broken += share
                ex_b[f'{prev} {r["word"]}→{got}'] += 1
    return 100 * hit / len(rows), fixed, broken, ex_f, ex_b


def cell(rows, w, g):
    return "%6.2f +%.0f/-%.0f" % evaluate(rows, w, g)[:3]


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--slates", type=Path, default=Path("build/swipe-context/slates.jsonl"))
    ap.add_argument("--lm", type=Path, default=Path("src/main/assets/lm_swipe/en.cklm"))
    args = ap.parse_args()
    aliases = json.loads(Path("src/main/assets/dictionaries/contractions_non_paired.json").read_text())
    lm = Cklm(args.lm, {k: v for k, v in aliases.items() if isinstance(v, str)})
    rows = load(args.slates, lm)
    tune = [r for r in rows if r["tune"]]
    confirm = [r for r in rows if not r["tune"]]
    print(f"{args.lm}: {len(rows)} traces: tune {len(tune)}, confirm {len(confirm)}")
    has_geo = any(r["extra"] for r in rows)
    print("\nTUNE (rows W, columns G " + " ".join(map(str, GEO if has_geo else [0.0])) + ")")
    grid = []
    for w in WEIGHTS:
        line = []
        for g in GEO if has_geo else [0.0]:
            res = evaluate(tune, w, g)
            grid.append((res[0], -w, -g))
            line.append("%6.2f +%.0f/-%.0f" % res[:3])
        print(f"  W={w:<5}" + "   ".join(line))
    _, w, g = max(grid)
    w, g = -w, -g
    print(f"\nTUNE best: W={w} G={g}\nCONFIRM")
    best_w = -max(c for c in grid if c[2] == 0)[1]
    for name, a in (("shipped", (0.0, 0.0)), (f"context W={best_w}", (best_w, 0.0)), (f"best W={w} G={g}", (w, g))):
        print(f"  {name:22s} {cell(confirm, *a)}")
    *_, f, b = evaluate(confirm, w, g)
    print("\nfixed:", ", ".join(k for k, _ in f.most_common(30)))
    print("broken:", ", ".join(k for k, _ in b.most_common(30)))
    bench = args.slates.with_name("bench.jsonl")
    if bench.exists():
        items = load(bench, lm)
        print("\nBENCH sentences (report only)")
        for name, a in (("shipped", (0.0, 0.0)), (f"context W={best_w}", (best_w, 0.0)), (f"best W={w} G={g}", (w, g))):
            missed: dict[str, list[str]] = {}
            for r in items:
                got = pick(r, r["ctx"][0][1], *a)
                if got != r["word"]:
                    missed.setdefault(r["id"].split(":")[1].split(".")[0], []).append(f'{r["word"]}→{got}')
            print(f"  {name:22s} {30 - len(missed)}/30; missed: " + ", ".join(x for v in missed.values() for x in v))


if __name__ == "__main__":
    main()
