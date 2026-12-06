"""rows.py PNG Y0 : print the key-row bands of the keyboard below Y0 (full-res px).
A key row is a run of y where many pixels differ from the keyboard background (the colour
most common in the bottom region's left edge column); gaps between rows are near-background."""
import sys
from PIL import Image
im = Image.open(sys.argv[1]).convert("RGB"); W, H = im.size; y0 = int(sys.argv[2])
px = im.load()
# background: most common colour in the gap column at x=1..3 over the keyboard region
from collections import Counter
bg = Counter(px[2, y] for y in range(y0, H - 150)).most_common(1)[0][0]
def far(c): return sum(abs(a - b) for a, b in zip(c, bg)) > 30
frac = []
for y in range(y0, H):
    n = sum(1 for x in range(0, W, 4) if far(px[x, y]))
    frac.append(n / (W / 4))
bands, inb, start = [], False, 0
for i, f in enumerate(frac):
    y = y0 + i
    if f > 0.35 and not inb: inb, start = True, y
    elif f <= 0.35 and inb:
        inb = False
        if y - start > 40: bands.append((start, y))
if inb and H - start > 40: bands.append((start, H))
print("bg", bg)
for a, b in bands: print(a, b, (a + b) // 2, b - a)
