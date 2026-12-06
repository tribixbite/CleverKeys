"""genclip.py TARGET_BYTES OUT.json SEED
Fake clipboard history in the CleverKeys clipboard export format v4 (active_entries only):
deterministic pseudo-random English-like text, unique entries, lengths mixed 60 % short
(20-120 chars), 30 % medium (120-1200), 10 % long (1200-8000), until the JSON file reaches
TARGET_BYTES. Timestamps descend from 2026-12-05 12:00 UTC one minute apart."""
import json
import random
import sys

target, out, seed = int(sys.argv[1]), sys.argv[2], int(sys.argv[3])
rnd = random.Random(seed)
WORDS = ("the of and to in is you that it he was for on are as with his they at be this have from or one "
         "had by word but not what all were we when your can said there use an each which she do how their if "
         "will up other about out many then them these so some her would make like him into time has look two "
         "more write go see number no way could people my than first water been call who oil its now find long "
         "down day did get come made may part benchmark keyboard clipboard history entry fake sample text").split()
entries, size, i, t0 = [], 0, 0, 1796472000000
while size < target:
    r = rnd.random()
    n = rnd.randint(20, 120) if r < .6 else rnd.randint(120, 1200) if r < .9 else rnd.randint(1200, 8000)
    words = []
    while sum(len(w) + 1 for w in words) < n:
        words.append(rnd.choice(WORDS))
    text = f"[bench-fake {seed}-{i}] " + " ".join(words)[:n]
    entries.append({"content": text, "timestamp": t0 - i * 60000, "expiry_timestamp": t0 - i * 60000 + 86400000})
    size += len(json.dumps(entries[-1])) + 2
    i += 1
doc = {"active_entries": entries, "pinned_entries": [], "todo_entries": [], "export_version": 4,
       "export_date": "2026-12-05 12:00:00", "total_active": len(entries), "total_pinned": 0, "total_todo": 0}
with open(out, "w") as f:
    json.dump(doc, f)
import os
print(out, len(entries), "entries", os.path.getsize(out), "bytes")
