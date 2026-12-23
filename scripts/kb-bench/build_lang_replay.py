#!/usr/bin/env python3
"""Draw the human swipe traces that langbench.py replays: fixtures/replay_{de,fr}.jsonl.

Source: FUTO swipe dataset (futo-org/swipe.futo.org, MIT), config swipe-5, layouts `german` and
`azerty`, from the local caches of scripts/fetch_futo_multilayout_sample.mjs (one finger, language
matched). Drawn from the SECOND half of each file by row order: CleverKeys' word-frequency weight
was chosen on the first half (docs/eval/2026-08-15-ctc-per-language-lambda.md). They are still not
blind for CleverKeys (its French contraction table was judged on every AZERTY row, its umlaut-key
handling on every German one) and FUTO publishes this corpus and may train on it.

30 distinct words per language, seeded; words of 2+ letters, no apostrophe (only some keyboards
have an apostrophe key next to n). No dictionary filter: rare names stay in.
"""
import gzip
import json
import random
from pathlib import Path

SEED, N = 20261223, 30
CACHE = Path.home() / ".cache/cleverkeys-test"
FIX = Path(__file__).resolve().parent / "fixtures"

for lang, layout in (("de", "german"), ("fr", "azerty")):
    with gzip.open(CACHE / f"futo_swipe5_{layout}.jsonl.gz", "rt", encoding="utf-8") as fh:
        rows = [json.loads(l) for l in fh]
    half = [(i, r) for i, r in enumerate(rows) if i >= len(rows) // 2 and len(r["word"]) > 1
            and r["word"].isalpha() and len(r["pts"]) >= 5]
    random.Random(f"{SEED}:{lang}").shuffle(half)
    seen, out = set(), []
    for i, r in half:
        if r["word"] not in seen and len(out) < N:
            seen.add(r["word"])
            out.append({"word": r["word"], "row": i, "pts": r["pts"]})
    (FIX / f"replay_{lang}.jsonl").write_text(
        "".join(json.dumps(o, ensure_ascii=False) + "\n" for o in out), encoding="utf-8")
    print(lang, len(half), "candidate rows;", " ".join(o["word"] for o in out))
