#!/usr/bin/env python3
"""Typo pairs with the word before them, for `ContextAutocorrectEval`.

  gtc   real typos of the GitHub Typo Corpus (local, scripts elsewhere name its origin) with the
        previous word of the SAME line; DEV/TEST by the commit hash, as in the ranking eval
  slip  one keyboard slip (a neighbour key 60 %, swapped letters 20 %, a dropped letter 20 %) in a
        word of held-out conversational text; DEV/TEST by the word's hash

Writes TSV: split, set, previous word, typed, intended.
Usage: python3 scripts/tap_context_pairs.py OUT.tsv
"""
from __future__ import annotations

import gzip
import hashlib
import json
import random
import re
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO / "scripts"))
from build_static_lm import split_sentences, tokenize  # noqa: E402

CACHE = Path.home() / ".cache"
GTC = CACHE / "cleverkeys-test/misspell/github-typo-corpus.v1.0.0.jsonl.gz"
TEXTS = [CACHE / "cleverkeys-corpora/static-lm-eval" / n for n in ("ewt_train_en.txt", "ood_test_en.txt", "heldout_en.txt")]
ROWS = ("qwertyuiop", "asdfghjkl", "zxcvbnm")
SLIPS = 12_000
LETTERS = re.compile(r"^[a-z]+$")


def neighbours() -> dict[str, str]:
    at = {c: (x + r * 0.5, r) for r, row in enumerate(ROWS) for x, c in enumerate(row)}
    return {a: "".join(b for b in at if b != a and abs(at[a][0] - at[b][0]) <= 1 and abs(at[a][1] - at[b][1]) <= 1) for a in at}


def gtc_rows():
    seen = set()
    with gzip.open(GTC, "rt", encoding="utf-8") as fh:
        for line in fh:
            commit = json.loads(line)
            split = "DEV" if int(commit["commit"][-1], 16) % 2 == 0 else "TEST"
            for edit in commit["edits"]:
                if not edit.get("is_typo") or edit["src"].get("lang") != "eng":
                    continue
                for a, b in zip(split_sentences(edit["src"]["text"]), split_sentences(edit["tgt"]["text"])):
                    ta, tb = tokenize(a), tokenize(b)
                    if len(ta) != len(tb):
                        continue
                    diff = [i for i in range(len(ta)) if ta[i] != tb[i]]
                    if len(diff) != 1 or diff[0] == 0 or not ta[diff[0]] or not tb[diff[0]] or not tb[diff[0] - 1]:
                        continue
                    row = (split, "gtc", tb[diff[0] - 1], ta[diff[0]], tb[diff[0]])
                    if row not in seen and LETTERS.match(row[3]) and LETTERS.match(row[4]):
                        seen.add(row)
                        yield row


def slip_rows():
    rng, near = random.Random(20261222), neighbours()
    tokens = []
    for path in TEXTS:
        for line in path.read_text(encoding="utf-8").splitlines():
            for sentence in split_sentences(line):
                words = tokenize(sentence)
                tokens += [(p, w) for p, w in zip(words, words[1:]) if p and w and len(w) >= 3 and LETTERS.match(w)]
    for prev, word in rng.sample(tokens, SLIPS):
        i, kind = rng.randrange(len(word)), rng.random()
        if kind < 0.6:
            typed = word[:i] + rng.choice(near[word[i]]) + word[i + 1:]
        elif kind < 0.8:
            i = rng.randrange(len(word) - 1)
            typed = word[:i] + word[i + 1] + word[i] + word[i + 2:]
        else:
            typed = word[:i] + word[i + 1:]
        if typed != word:
            yield ("DEV" if hashlib.sha256(word.encode()).digest()[0] % 2 == 0 else "TEST", "slip", prev, typed, word)


def main() -> None:
    with open(sys.argv[1], "w", encoding="utf-8") as out:
        for name, rows in (("gtc", gtc_rows()), ("slip", slip_rows())):
            n = 0
            for row in rows:
                out.write("\t".join(row) + "\n")
                n += 1
            print(name, n)


if __name__ == "__main__":
    main()
