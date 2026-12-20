"""Generate a monkey -f script that taps and swipes words on the CleverKeys QWERTY layout.

Key centres: Pixel 11 Pro 1080x2410, adapted from the 2026-12-09 Pixel 8 Pro generator. Usage:
  mkmonkey.py out.txt "tap:hello" "swipe:world" "key:space" "wait:500" ... [--repeat N]
"""
import sys

# Pixel 11 Pro (1080x2410), user's CleverKeys layout, keyboard in portrait (2026-12-20 screenshot)
ROWS = {
    "qwertyuiop": (1717, [63, 169, 275, 381, 487, 593, 699, 805, 910, 1016]),
    "asdfghjkl": (1881, [116, 222, 328, 434, 540, 646, 752, 857, 963]),
    "zxcvbnm": (2046, [222, 328, 434, 540, 646, 752, 857]),
}
KEYS = {}
for letters, (y, xs) in ROWS.items():
    for ch, x in zip(letters, xs):
        KEYS[ch] = (x, y)
KEYS["space"] = (540, 2206)
KEYS["back"] = (989, 2046)
KEYS["enter"] = (978, 2206)

out = []


def tap(x, y):
    out.append(f"DispatchPointer(0,0,0,{x},{y},1,1,0,1,1,0,0)")
    out.append("UserWait(40)")
    out.append(f"DispatchPointer(0,0,1,{x},{y},1,1,0,1,1,0,0)")
    out.append("UserWait(110)")


def swipe(word, step_px=18, frame_ms=8):
    pts = [KEYS[c] for c in word]
    x0, y0 = pts[0]
    out.append(f"DispatchPointer(0,0,0,{x0},{y0},1,1,0,1,1,0,0)")
    out.append("UserWait(30)")
    for (ax, ay), (bx, by) in zip(pts, pts[1:]):
        dist = max(abs(bx - ax), abs(by - ay))
        n = max(2, dist // step_px)
        for i in range(1, n + 1):
            x = ax + (bx - ax) * i / n
            y = ay + (by - ay) * i / n
            out.append(f"DispatchPointer(0,0,2,{x:.0f},{y:.0f},1,1,0,1,1,0,0)")
            out.append(f"UserWait({frame_ms})")
    xe, ye = pts[-1]
    out.append(f"DispatchPointer(0,0,1,{xe},{ye},1,1,0,1,1,0,0)")
    out.append("UserWait(350)")


args = sys.argv[2:]
repeat = 1
if "--repeat" in args:
    i = args.index("--repeat"); repeat = int(args[i + 1]); del args[i:i + 2]
for _ in range(repeat):
    for a in args:
        kind, _, val = a.partition(":")
        if kind == "tap":
            for c in val:
                tap(*KEYS[c])
        elif kind == "swipe":
            swipe(val)
        elif kind == "key":
            tap(*KEYS[val])
        elif kind == "wait":
            out.append(f"UserWait({int(val)})")
with open(sys.argv[1], "w") as f:
    f.write("type= raw events\ncount= 1\nspeed= 1.0\nstart data >>\n" + "\n".join(out) + "\n")
print(len(out), "events")
