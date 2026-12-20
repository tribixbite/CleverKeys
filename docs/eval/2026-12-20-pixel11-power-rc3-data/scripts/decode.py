"""Decode the 12-09 typing.txt monkey script back to tap/swipe tokens (8 Pro key centres)."""
import re, sys
S = 1008 / 359
ROWS = {"qwertyuiop": (573, [22, 58, 92, 127, 162, 197, 232, 267, 302, 337]),
        "asdfghjkl": (628, [38, 73, 108, 143, 178, 213, 248, 285, 320]),
        "zxcvbnm": (683, [73, 108, 143, 178, 213, 248, 285])}
K = {}
for l, (y, xs) in ROWS.items():
    for c, x in zip(l, xs): K[(round(x*S), round(y*S))] = c
K[(round(180*S), round(735*S))] = " "; K[(round(330*S), round(683*S))] = "<"; K[(round(325*S), round(735*S))] = "\n"
ev = [l for l in open(sys.argv[1]) if l.startswith(("Disp", "User"))]
toks, i = [], 0
while i < len(ev):
    m = re.match(r"DispatchPointer\(0,0,(\d),(\d+),(\d+)", ev[i])
    if not m: 
        toks.append(("wait", ev[i].strip())); i += 1; continue
    a, x, y = int(m[1]), int(m[2]), int(m[3])
    if a == 0:
        # find up
        j = i + 1; moves = []
        while not ev[j].startswith("DispatchPointer(0,0,1"):
            mm = re.match(r"DispatchPointer\(0,0,2,(\d+),(\d+)", ev[j])
            if mm: moves.append((int(mm[1]), int(mm[2])))
            j += 1
        mu = re.match(r"DispatchPointer\(0,0,1,(\d+),(\d+)", ev[j])
        if not moves: toks.append(("tap", K[(x, y)]))
        else:
            word = K[(x, y)] + "".join(K[p] for p in moves if p in K)
            toks.append(("swipe", word))
        i = j + 1
    else: i += 1
# compress: consecutive taps -> tap:string
out = []; buf = ""
waits = {}
for k, v in toks:
    if k == "tap": buf += v
    else:
        if buf: out.append("tap:" + buf); buf = ""
        if k == "swipe": out.append("swipe:" + v)
        else: waits[v] = waits.get(v, 0) + 1
if buf: out.append("tap:" + buf)
print(out); print(waits)
