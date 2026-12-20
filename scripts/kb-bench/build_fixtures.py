#!/usr/bin/env python3
"""Build the generated keyboard-bench fixtures (deterministic, fixed seed).

Inputs (hand-written, in fixtures/): contractions.tsv, long.txt, short.txt, sentences.txt.
Outputs (fixtures/):
  typos.tsv            40 real misspellings for the tap-autocorrect test: 20 common "cognitive"
                       misspellings (Wikipedia's list) + 20 keyboard slips (GitHub Typo Corpus)
  replay_traces.jsonl  one held-out FUTO swipe trace per word the bench swipes (FUTO test split
                       first, else val; never the train split, which CleverKeys' CTC encoder was
                       trained on). Rows: {"word", "split", "id", "pts": [[x, y, t_ms], ...]}
                       with x, y normalised over FUTO's three letter rows (en_qwerty.json frame).
  futo_frame_check.txt the median first-touch point per first letter vs en_qwerty.json's key
                       centre: evidence that the normalised frame is the one we map from.

Usage: python3 -I scripts/kb-bench/build_fixtures.py [--swipedata DIR] [--misspell DIR]
       [--freq FILE]
"""
from __future__ import annotations

import argparse
import json
import random
import statistics
from collections import defaultdict
from pathlib import Path
from typing import Dict, List, Tuple

SEED = 20261220
HERE = Path(__file__).resolve().parent
FIX = HERE / "fixtures"
HOME = Path.home()


def read_list(path: Path) -> List[str]:
    """Non-comment, non-empty lines."""
    return [l.strip() for l in path.read_text().splitlines() if l.strip() and not l.startswith("#")]


def read_contractions() -> List[Tuple[str, str, int]]:
    rows = []
    for l in read_list(FIX / "contractions.tsv"):
        target, letters, amb = l.split("\t")
        rows.append((target, letters, int(amb)))
    return rows


def edit_distance(a: str, b: str) -> int:
    """Damerau-Levenshtein (optimal string alignment) distance."""
    d = [[0] * (len(b) + 1) for _ in range(len(a) + 1)]
    for i in range(len(a) + 1):
        d[i][0] = i
    for j in range(len(b) + 1):
        d[0][j] = j
    for i in range(1, len(a) + 1):
        for j in range(1, len(b) + 1):
            c = 0 if a[i - 1] == b[j - 1] else 1
            d[i][j] = min(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + c)
            if i > 1 and j > 1 and a[i - 1] == b[j - 2] and a[i - 2] == b[j - 1]:
                d[i][j] = min(d[i][j], d[i - 2][j - 2] + 1)
    return d[len(a)][len(b)]


def parse_dollar_file(path: Path) -> List[Tuple[str, str]]:
    """Birkbeck-style '$correct' then misspelling lines -> (misspelling, correct) pairs."""
    pairs, cur = [], None
    for line in path.read_text(errors="replace").splitlines():
        line = line.strip()
        if not line:
            continue
        if line.startswith("$"):
            cur = line[1:]
        elif cur:
            pairs.append((line.split()[0], cur))
    return pairs


def build_typos(misspell: Path, freq: Path) -> List[Tuple[str, str, str]]:
    """40 (typo, target, source) rows. Targets are among the 10,000 most frequent words; the
    typo is not itself one of the 25,000 most frequent words (a real word typed is no typo for
    a keyboard to fix), lower case a-z, 1-2 edits away, target length >= 4."""
    words = [w.strip() for w in freq.read_text().splitlines() if w.strip()]
    common = set(words[:10000])
    valid = set(words) | {w.strip().lower() for w in
                          (misspell / "words_alpha.txt").read_text().splitlines()}
    def ok(t: str, c: str) -> bool:
        return (t.isalpha() and c.isalpha() and t.islower() and c.islower() and t.isascii()
                and len(c) >= 4 and c in common and t not in valid and t != c
                and 1 <= edit_distance(t, c) <= 2)
    rng = random.Random(SEED)
    wiki = sorted({(t, c) for t, c in parse_dollar_file(misspell / "wikipedia.dat") if ok(t, c)})
    gtc = set()
    for line in (misspell / "gtc-pairs.tsv").read_text().splitlines()[1:]:
        f = line.split("\t")
        if len(f) >= 3 and ok(f[1], f[2]):
            gtc.add((f[1], f[2]))
    gtc_l = sorted(gtc)
    rng.shuffle(wiki)
    rng.shuffle(gtc_l)
    out, seen = [], set()
    for src, pool in (("wikipedia", wiki), ("github-typo-corpus", gtc_l)):
        n = 0
        for t, c in pool:
            if c in seen:
                continue
            d = edit_distance(t, c)
            if any(o != c and abs(len(o) - len(t)) <= d and edit_distance(t, o) <= d
                   for o in words[:10000]):
                continue
            seen.add(c)
            out.append((t, c, src))
            n += 1
            if n == 20:
                break
    return out


def load_futo(swipedata: Path) -> Dict[str, Dict[str, List[dict]]]:
    """split -> word -> rows, for the held-out splits only."""
    by: Dict[str, Dict[str, List[dict]]] = {}
    for split in ("test", "val"):
        d: Dict[str, List[dict]] = defaultdict(list)
        with open(swipedata / f"{split}_hwsfuto.jsonl") as fh:
            for line in fh:
                r = json.loads(line)
                if isinstance(r.get("word"), str) and len(r.get("points", [])) >= 3:
                    d[r["word"].lower()].append(r)
        by[split] = d
    return by


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--swipedata", type=Path, default=HOME / "storage/shared/swipedata")
    ap.add_argument("--misspell", type=Path, default=HOME / ".cache/cleverkeys-test/misspell")
    ap.add_argument("--freq", type=Path,
                    default=HOME / "git/swype/cleverkeys/scripts/en_wordfreq_words.txt")
    a = ap.parse_args()

    typos = build_typos(a.misspell, a.freq)
    with open(FIX / "typos.tsv", "w") as fh:
        fh.write(f"# typo\ttarget\tsource (seed {SEED}; scripts/kb-bench/build_fixtures.py)\n")
        for t, c, s in typos:
            fh.write(f"{t}\t{c}\t{s}\n")
    print(f"typos: {len(typos)}")

    futo = load_futo(a.swipedata)
    want = set(read_list(FIX / "long.txt")) | set(read_list(FIX / "short.txt"))
    want |= {letters for _, letters, _ in read_contractions()}
    for s in read_list(FIX / "sentences.txt"):
        want |= {w for w in s.split() if len(w) > 1}
    rng = random.Random(SEED)
    rows, missing = [], []
    for w in sorted(want):
        for split in ("test", "val"):
            cands = sorted(futo[split].get(w, []), key=lambda r: str(r.get("id")))
            if cands:
                r = rng.choice(cands)
                pts = [[round(p["x"], 5), round(p["y"], 5), round(p["t"] - r["points"][0]["t"], 1)]
                       for p in r["points"]]
                rows.append({"word": w, "split": split, "id": r.get("id"), "pts": pts})
                break
        else:
            missing.append(w)
    with open(FIX / "replay_traces.jsonl", "w") as fh:
        for r in rows:
            fh.write(json.dumps(r, separators=(",", ":")) + "\n")
    print(f"replay traces: {len(rows)} ({sum(r['split'] == 'test' for r in rows)} test), "
          f"no held-out trace: {len(missing)}: {' '.join(missing)}")

    # Frame check: where do held-out traces start, per first letter, vs en_qwerty.json?
    layout = json.loads((HERE / "../../web_demo/demo/models/en_qwerty.json").read_text())
    centre = {k["letter"]: (k["cx"], k["cy"]) for k in layout["keys"]}
    starts: Dict[str, List[Tuple[float, float]]] = defaultdict(list)
    for split in futo.values():
        for w, rs in split.items():
            if w and w[0] in centre:
                for r in rs:
                    starts[w[0]].append((r["points"][0]["x"], r["points"][0]["y"]))
    with open(FIX / "futo_frame_check.txt", "w") as fh:
        fh.write("# letter n median_first_x median_first_y en_qwerty_cx en_qwerty_cy\n")
        for c in sorted(starts):
            xs, ys = zip(*starts[c])
            fh.write(f"{c} {len(xs)} {statistics.median(xs):.3f} {statistics.median(ys):.3f} "
                     f"{centre[c][0]:.3f} {centre[c][1]:.3f}\n")
    print((FIX / "futo_frame_check.txt").read_text())


if __name__ == "__main__":
    main()
