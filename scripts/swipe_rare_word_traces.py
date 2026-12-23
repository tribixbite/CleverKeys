#!/usr/bin/env python3
"""Synthetic swipes of words the swipe language model knows little about, in real sentences.

The held-out human swipes hardly contain rare or recent words, so a change to how context treats
them cannot be judged there alone. This draws such words from held-out text, by occurrence, with
the word before them, and swipes each with the keyboard bench's generator (`kbbench.synth_trace`).

  modern  words of the English supplement and those the model's artefact filter dropped
  rare    any other dictionary word absent from the model

Synthetic paths are cleaner than human ones: use the result to compare settings, never as an
accuracy. Usage: python3 scripts/swipe_rare_word_traces.py OUT.jsonl TEXT...
"""
from __future__ import annotations

import json
import random
import sys
from collections import defaultdict
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
sys.path[:0] = [str(REPO / "scripts"), str(REPO / "scripts/kb-bench")]
from build_static_lm import split_sentences, tokenize  # noqa: E402
from kbbench import FUTO_CENTRE, Geometry, synth_trace  # noqa: E402
from swipe_context_sweep import Cklm  # noqa: E402

SEED = 20261222
RARE = 2500  # occurrences sampled
PER_MODERN_WORD = 6
W, H = 1000, 450  # a drawing canvas with a phone keyboard's letter-block shape


def main() -> None:
    out, texts = Path(sys.argv[1]), [Path(p) for p in sys.argv[2:]]
    assets = REPO / "src/main/assets"
    lexicon = {w for w in json.loads((assets / "dictionaries/en_enhanced.json").read_text()) if w.isascii() and w.isalpha()}
    lm = Cklm(assets / "lm_swipe/en.cklm", {})
    supplement = {line.split("\t")[0] for line in (REPO / "scripts/dictionaries/en/en_supplement.tsv").read_text().splitlines()
                  if line and not line.startswith("#")}
    dropped = json.loads((assets / "lm_swipe/en.json").read_text())["artefactFilter"]["dropped"]["leipzig"]
    modern = supplement | set(dropped)
    seen: dict[str, list[tuple[str, str]]] = defaultdict(list)
    for path in texts:
        for line in path.read_text(encoding="utf-8").splitlines():
            for sentence in split_sentences(line):
                tokens = tokenize(sentence)
                for prev, word in zip(tokens, tokens[1:]):
                    if prev and word and len(word) > 1 and word in lexicon and (word in modern or lm.word_id(word) is None):
                        seen["modern" if word in modern else "rare"].append((prev, word))
    rng = random.Random(SEED)
    picked = [("rare", p) for p in rng.sample(seen["rare"], min(RARE, len(seen["rare"])))]
    by_word: dict[str, list[str]] = defaultdict(list)
    for prev, word in seen["modern"]:
        by_word[word].append(prev)
    for word in sorted(by_word):
        prevs = by_word[word]
        picked += [("modern", (p, word)) for p in rng.sample(prevs, min(PER_MODERN_WORD, len(prevs)))]
    board = Geometry("futo", "canvas", W, H, 0, [], [], {c: (x * W, y * H) for c, (x, y) in FUTO_CENTRE.items()}, key_w=W / 10)
    with out.open("w") as fh:
        for i, (split, (prev, word)) in enumerate(picked):
            pts = [[round(x / W, 5), round(y / H, 5), float(t)] for t, x, y in synth_trace(board, word, rng)]
            fh.write(json.dumps({"word": word, "split": split, "id": i, "prev": [prev], "pts": pts}) + "\n")
    print({k: len(v) for k, v in seen.items()}, f"occurrences; {len(by_word)} modern words with text; {len(picked)} traces -> {out}")


if __name__ == "__main__":
    main()
