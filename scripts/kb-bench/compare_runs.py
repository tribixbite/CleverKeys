#!/usr/bin/env python3
"""compare_runs.py NEW_DIR OLD_DIR [OLD_DIR...]: CleverKeys results, item by item, new against old.

For each set the old rows come from the first OLD_DIR that has the file. Rows without a verdict
(no swipe trace for the word) are left out. Fixed / broken counts the same item on the same phone.
"""
import json
import sys
from pathlib import Path

PHONES = ("note", "saga", "pixel", "p11")
POOL = ("note", "saga", "pixel")   # the bench's pooled phones; the Pixel 11 is reported apart


def load(path: Path) -> dict:
    rows = map(json.loads, path.read_text().splitlines()) if path.exists() else ()
    return {r["i"]: r for r in rows if "ok" in r and not r.get("lost_log")}


def main() -> None:
    new, olds = Path(sys.argv[1]), [Path(p) for p in sys.argv[2:]]
    prefix = "results-cleverkeys-"
    names = sorted({f.stem[len(prefix):] for p in PHONES for f in (new / p).glob(prefix + "*.jsonl")})
    print("| Set | " + " | ".join(PHONES) + " | pooled old | pooled new | fixed / broken |")
    print("|---|" + "---:|" * 7)
    for name in names:
        cells, pool, moved = [], [0, 0, 0, 0], [0, 0]
        for p in PHONES:
            f = f"{prefix}{name}.jsonl"
            n = load(new / p / f)
            o = next((d for d in (load(x / p / f) for x in olds) if d), {})
            both = n.keys() & o.keys()
            a, b = sum(bool(o[i]["ok"]) for i in both), sum(bool(n[i]["ok"]) for i in both)
            only = f"{sum(bool(r['ok']) for r in n.values())}/{len(n)} (no old)" if n else "pending"
            cells.append(f"{a} → {b} / {len(both)}" if both else only)
            if p in POOL and both:
                pool = [pool[0] + a, pool[1] + len(both), pool[2] + b, pool[3] + len(both)]
                moved[0] += sum(bool(n[i]["ok"]) and not o[i]["ok"] for i in both)
                moved[1] += sum(bool(o[i]["ok"]) and not n[i]["ok"] for i in both)
        pct = [f"{100 * pool[k] / pool[k + 1]:.1f} %" if pool[k + 1] else "–" for k in (0, 2)]
        print(f"| {name} | " + " | ".join(cells) + f" | {pct[0]} | {pct[1]} | {moved[0]} / {moved[1]} |")


if __name__ == "__main__":
    main()
