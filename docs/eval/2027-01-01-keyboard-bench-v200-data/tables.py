#!/usr/bin/env python3
"""tables.py: the pooled tables of docs/eval/2027-01-01-keyboard-bench-v200.md, from the result files.

Phones: the two Sagas and the Pixel 8 Pro, the three that have all five keyboards without the
owner's personalised SwiftKey (Note10+, shown apart). A file of this run is used if there is one,
else the same phone's file of 2026-12-21 (same versions of the other four keyboards).
"""
import json
import statistics
from pathlib import Path

NEW = Path(__file__).resolve().parent
OLD = NEW.parent / "2026-12-21-keyboard-bench-data"
KBS = ("cleverkeys", "gboard", "swiftkey", "futo", "heliboard")
POOL = ("saga", "pixel", "saga2")
SETS = (("typos", "tap"), ("contractions", "tap"), ("contractions", "synth"), ("contractions", "synthflat"),
        ("contractions", "replay"), ("jargon2", "tap"), ("jargon2", "synth"), ("jargon2", "synthflat"),
        ("sentences", "tap"), ("sentences", "synth"), ("sentences", "synthflat"), ("sentences", "replay"),
        ("sentences", "replayslow2"), ("short", "replay"), ("long", "replay"))


def rows(path: Path) -> dict:
    """item -> row; rows without a verdict (no human swipe for the word) or with a lost log are out."""
    got = map(json.loads, path.read_text().splitlines()) if path.exists() else ()
    return {r["i"]: r for r in got if "ok" in r and not r.get("lost_log")}


def pick(phone: str, name: str) -> Path:
    return p if (p := NEW / phone / name).exists() else OLD / phone / name


def main() -> None:
    print("| Set | " + " | ".join(KBS) + " |\n|---|" + "---|" * len(KBS))
    for st, mode in SETS:
        cells = []
        for kb in KBS:
            per = [rows(pick(p, f"results-{kb}-{mode}-{st}.jsonl")) for p in POOL]
            n, ok = sum(map(len, per)), [sum(bool(r["ok"]) for r in d.values()) for d in per]
            gap = "" if all(per) else ", not on every phone"
            cells.append(f"{100 * sum(ok) / n:.1f} % ({sum(ok)}/{n}: {' '.join(map(str, ok))}{gap})")
        print(f"| {st} {mode} | " + " | ".join(cells) + " |")
    for kind in ("cold", "warm"):
        cells = []
        for kb in KBS:
            v = [r["shown_ms"] for p in POOL for r in map(json.loads, pick(p, f"load-{kb}.jsonl").read_text().splitlines())
                 if r["kind"] == kind and r.get("shown_ms") is not None]
            cells.append(f"{statistics.median(v):.0f} ms ({len(v)})")
        print(f"| opens, {kind} | " + " | ".join(cells) + " |")
    print("\n| First slang list, swiped, fresh phone | " + " | ".join(KBS) + " |\n|---|" + "---|" * len(KBS))
    for label, d in (("before it was ever typed", NEW), ("after typing it once by tap", NEW / "learned")):
        c = [rows(d / "saga2" / f"results-{kb}-synth-jargon.jsonl") for kb in KBS]
        print(f"| {label} | " + " | ".join(f"{sum(bool(r['ok']) for r in x.values())}/{len(x)}" for x in c) + " |")


if __name__ == "__main__":
    main()
