"""gen.py GEOM KIND [args] -> injector script on stdout.
GEOM: "W r1 r2 r3 r4" (display width, the y centres of the 4 letter/bottom rows; space row = r4).
KIND swipe REP WORD...      : one swipe per word, LABEL swipe:WORD:REP, 1500 ms apart
KIND type  REP WORD...      : tap each letter (110 ms apart) then space, LABEL space:WORD:REP
KIND tapw WORD              : tap letters only (no space)
"""
import sys
W, r1, r2, r3, r4 = map(float, sys.argv[1].split())
kw = W / 10
pos = {}
for row, off, y in (("qwertyuiop", 0.0, r1), ("asdfghjkl", 0.5, r2), ("zxcvbnm", 1.5, r3)):
    for i, c in enumerate(row):
        pos[c] = ((off + i + 0.5) * kw, y)
space = (W * 0.5, r4)
kind = sys.argv[2]
out = []
if kind == "swipe":
    rep = sys.argv[3]
    for w in sys.argv[4:]:
        pts = []
        for c in w:
            p = pos[c]
            if not pts or pts[-1] != p:
                pts.append(p)
        if len(pts) == 1:
            pts.append((pts[0][0] + 1, pts[0][1] + 1))
        out.append(f"swipe swipe:{w}:{rep} 8 " + " ".join(f"{x:.0f} {y:.0f}" for x, y in pts))
        out.append("sleep 1500")
elif kind in ("type", "tapw"):
    rep = sys.argv[3] if kind == "type" else "0"
    words = sys.argv[4:] if kind == "type" else sys.argv[3:]
    for w in words:
        for c in w:
            x, y = pos[c]
            out.append(f"tap k:{c} {x:.0f} {y:.0f}")
            out.append("sleep 60")
        if kind == "type":
            out.append(f"tap space:{w}:{rep} {space[0]:.0f} {space[1]:.0f}")
            out.append("sleep 1200")
print("\n".join(out))
