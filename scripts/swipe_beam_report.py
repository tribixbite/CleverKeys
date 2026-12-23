#!/usr/bin/env python3
"""Report on build/swipe-context/beam.jsonl (SwipeSentenceContextEval.beamSearch, SWIPE_BEAM=1).

Tune / confirm halves are split by a hash of the trace id, as in swipe_context_sweep.py.
A miss is a SEARCH error when the target, decoded alone, scores above the word that won.
"""
import hashlib
import json
import sys

rows = [json.loads(l) for l in open(sys.argv[1])]
known = [r for r in rows if r["known"]]
half = {r["id"]: hashlib.sha256(r["id"].encode()).digest()[0] % 2 for r in known}
print(f"{len(rows)} traces, {len(known)} with the target in the dictionary")

BASE = "w100"
miss = [r for r in known if r["runs"][BASE][0] != 0]
absent = [r for r in miss if r["runs"][BASE][0] < 0]
search = [r for r in miss if r["alone"] is not None and r["alone"] > r["runs"][BASE][2] + 1e-6]
print(f"shipped: {len(miss)} misses, {len(absent)} without the target in the top 20, "
      f"{len(search)} search errors (target alone outscores the winner)")
print("  search errors:", ", ".join(f"{r['word']}/{r['runs'][BASE][1]}" for r in search[:25]))

print(f"{'setting':14}" + "".join(f"{h+' '+c:>16}" for h in ("tune", "confirm")
                                  for c in ("top1", "top8", "top20", "context", "fix/break")))
for name in known[0]["runs"]:
    out = f"{name:14}"
    for h in (0, 1):
        s = [r for r in known if half[r["id"]] == h]
        rank = [r["runs"][name][0] for r in s]
        c = [r for r in s if r["contexts"]]
        ctx = sum(r["runs"][name][3] / r["contexts"] for r in c) / len(c)
        fix = sum(r["runs"][name][0] == 0 and r["runs"][BASE][0] != 0 for r in s)
        brk = sum(r["runs"][name][0] != 0 and r["runs"][BASE][0] == 0 for r in s)
        for v in (sum(k == 0 for k in rank), sum(0 <= k < 8 for k in rank), sum(k >= 0 for k in rank)):
            out += f"{100 * v / len(s):>15.2f}%"
        out += f"{100 * ctx:>15.2f}%" + f"{f'{fix}/{brk}':>16}"
    print(out)
