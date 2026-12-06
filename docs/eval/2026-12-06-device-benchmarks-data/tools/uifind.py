"""uifind.py DUMP REGEX [INDEX] -> prints "x y" (centre) of the INDEX-th node whose text or
content-desc fully matches REGEX (case-sensitive); exit 1 if none. With REGEX "--list",
prints every node's text/desc and bounds (for exploring a screen)."""
import re
import sys
import xml.etree.ElementTree as ET

# "--below TITLE REGEX": the first node matching REGEX whose top is below the node matching TITLE
path, pat = sys.argv[1], sys.argv[2]
below = None
if pat == "--below":
    below, pat = sys.argv[3], sys.argv[4]
    sys.argv = sys.argv[:3]
idx = int(sys.argv[3]) if len(sys.argv) > 3 else 0
root = ET.parse(path).getroot()
hits = []
nodes = []
for n in root.iter("node"):
    t, d, b = n.get("text", ""), n.get("content-desc", ""), n.get("bounds", "")
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", b)
    if not m:
        continue
    x1, y1, x2, y2 = map(int, m.groups())
    if pat == "--list":
        if t or d:
            print(f"{(x1+x2)//2:5d} {(y1+y2)//2:5d}  [{x1},{y1},{x2},{y2}]  {t!r} {d!r} {n.get('resource-id','')}")
        continue
    nodes.append((t, d, x1, y1, x2, y2))
    if below is None and (re.fullmatch(pat, t, re.S) or re.fullmatch(pat, d, re.S)):
        hits.append(((x1 + x2) // 2, (y1 + y2) // 2))
if below is not None:
    ty = next((y2 for t, d, x1, y1, x2, y2 in nodes if re.fullmatch(below, t, re.S) and y2 > 0), None)
    if ty is not None:
        cand = sorted((y1, (x1 + x2) // 2, (y1 + y2) // 2) for t, d, x1, y1, x2, y2 in nodes
                      if y1 >= ty and y2 > y1 and (re.fullmatch(pat, t, re.S) or re.fullmatch(pat, d, re.S)))
        hits = [(c[1], c[2]) for c in cand]
if pat != "--list":
    if len(hits) <= idx:
        sys.exit(1)
    print(*hits[idx])
