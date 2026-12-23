"""Is a low synthetic swipe score the keyboard's or the stroke generator's? (no phone involved)

Runs the Python replica of CleverKeys' shipped CTC decoder (scripts/ctc_accent_key_eval.py, English
constants) on
  1. kbbench.synth_trace strokes for the 15 English bench sentences, on four layout grids;
  2. the same words on FUTO's Dvorak board, human traces against synthetic strokes.
There is no human Colemak corpus; Dvorak is the only other layout with home-row vowels.

Needs onnxruntime, numpy and ~/.cache/cleverkeys-test/futo_swipe5_dvorak.jsonl.gz (FUTO swipe-5, MIT).
Usage: python3 scripts/kb-bench/stroke_check.py
"""
import copy
import gzip
import json
import random
import re
import sys
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path[:0] = [str(ROOT / "scripts"), str(ROOT / "scripts/kb-bench")]
import numpy as np  # noqa: E402
import onnxruntime as ort  # noqa: E402

import ctc_accent_key_eval as ctc  # noqa: E402
import kbbench as kb  # noqa: E402
import langbench as lb  # noqa: E402

ALPHABET = [chr(97 + i) for i in range(26)]
# alpha/gamma, lambda, beta, ... as CtcScoringParams uses them for the bundled English dictionary.
ENGLISH = (0.9, 4.0, 0.25, 0.25, 0.9882)
WIDTH, KEY_W, TOP_ROW_Y, ROW_H = 1008, 100.8, 1600.75, 157.7  # CleverKeys on the Pixel 8 Pro
TOP = TOP_ROW_Y - ROW_H / 2
SYNTH_REPEATS = 20

session = ort.InferenceSession(str(ctc.MODEL), providers=["CPUExecutionProvider"])
trie = ctc.LexTrie()
for entry, freq in json.loads((ROOT / "src/main/assets/dictionaries/en_enhanced.json").read_text()).items():
    letters = re.sub("[^a-z]", "", entry.lower())
    if letters:
        trie.insert(letters, float(freq))


def decode(centres, xs, ys, ts) -> str:
    """Top word for one stroke; `centres` and the points are normalised to the letter box."""
    keys, mask = np.zeros((64, 2), np.float32), np.zeros(64, bool)
    for i, c in enumerate(ALPHABET):
        keys[i], mask[i] = centres[c], True
    out = session.run(["log_emissions"], {"features": ctc.featurize(xs, ys, ts)[None],
                                          "layout_keys": keys[None], "layout_mask": mask[None]})[0][0]
    log_probs = np.empty((out.shape[0], 27), np.float32)
    log_probs[:, :26], log_probs[:, 26] = out[:, :26], out[:, 64]
    beam = ctc.futo_viterbi_beam(log_probs, ALPHABET, 26, trie, 100, 8, *ENGLISH)
    return beam[0][0] if beam else ""


def grid(rows, offsets):
    return {c: (KEY_W * (off + i + 0.5), TOP_ROW_Y + r * ROW_H)
            for r, (row, off) in enumerate(zip(rows, offsets)) for i, c in enumerate(row)}


def synth(geometry, word: str, seed: str) -> str:
    centres = {k: (x / WIDTH, (y - TOP) / (3 * ROW_H)) for k, (x, y) in geometry.keys.items()}
    pts = kb.synth_trace(geometry, word, random.Random(seed))
    ts, xs, ys = zip(*[(p[0], p[1] / WIDTH, (p[2] - TOP) / (3 * ROW_H)) for p in pts])
    return decode(centres, list(xs), list(ys), list(ts))


def board(keys, key_w=KEY_W, rows_y=None):
    g = copy.deepcopy(kb.Geometry.load(lb.OUT / "colemak/pixel/geometry-cleverkeys.json"))
    g.keys, g.key_w = keys, key_w
    g.rows_y = rows_y or [TOP_ROW_Y + r * ROW_H for r in range(3)]
    return g


def main() -> None:
    words = [w for item in lb.load_set(lb.LAYOUTS["colemak"], "sentences") for w in item.letters]
    for name, keys in {
            "qwerty": grid(("qwertyuiop", "asdfghjkl", "zxcvbnm"), (0, 0.5, 1.5)),
            "azerty": grid(("azertyuiop", "qsdfghjklm", "wxcvbn"), (0, 0, 1.5)),
            "colemak": grid(("qwfpgjluy", "arstdhneio", "zxcvbkm"), (0, 0, 1.5))}.items():
        got = [(w, synth(board(keys), w, f"{kb.SEED}:{n}")) for n, w in enumerate(words)]
        bad = [f"{w}>{g}" for w, g in got if w != g]
        print(f"{name}: synthetic {len(got) - len(bad)}/{len(got)}  {' '.join(bad)}")

    spec = json.loads((ROOT / "src/test/resources/layouts/futo_dvorak.json").read_text())["keys"]
    centres = {k["letter"]: (k["cx"], k["cy"]) for k in spec if k["letter"] in ALPHABET}
    keys = {k: (x * WIDTH, TOP + y * 3 * ROW_H) for k, (x, y) in centres.items()}
    dvorak = board(keys, abs(keys["a"][0] - keys["o"][0]),
                   sorted({round(y, 1) for _, y in keys.values()})[:3])
    human = defaultdict(list)
    corpus = Path.home() / ".cache/cleverkeys-test/futo_swipe5_dvorak.jsonl.gz"
    for line in gzip.open(corpus, "rt"):
        row = json.loads(line)
        if row["word"] in set(words):
            xs, ys, ts = zip(*row["pts"])
            human[row["word"]].append(decode(centres, list(xs), list(ys), list(ts)))
    share_h = share_s = 0.0
    print("dvorak, same words: human traces / synthetic strokes (words where either is below 90 %)")
    for w, outs in sorted(human.items()):
        h = sum(o == w for o in outs)
        s = sum(synth(dvorak, w, f"s{n}") == w for n in range(SYNTH_REPEATS))
        share_h += h / len(outs)
        share_s += s / SYNTH_REPEATS
        if h / len(outs) < 0.9 or s / SYNTH_REPEATS < 0.9:
            print(f"  {w}: human {h}/{len(outs)}, synthetic {s}/{SYNTH_REPEATS}")
    print(f"mean over {len(human)} words: human {100 * share_h / len(human):.1f} %, "
          f"synthetic {100 * share_s / len(human):.1f} %")


if __name__ == "__main__":
    main()
