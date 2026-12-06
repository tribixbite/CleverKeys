"""framesafter.py FRAMESTATS UP_MONO_NS : frames the app completed after a gesture.
Prints: n_frames, first_frame_done_ms (UP -> first FrameCompleted), settle_ms (UP -> last
frame of the burst, the burst ending at the first gap > 300 ms), max_frame_ms (longest single
frame, IntendedVsync -> FrameCompleted)."""
import re, sys
txt = open(sys.argv[1]).read(); up = int(sys.argv[2])
rows = []
for sec in txt.split("---PROFILEDATA---")[1::2]:
    hdr = None
    for line in sec.splitlines():
        if line.startswith("Flags,"):
            hdr = line.split(",")
        elif hdr and re.match(r"^\d+,", line):
            v = line.split(",")
            iv, fc = int(v[hdr.index("IntendedVsync")]), int(v[hdr.index("FrameCompleted")])
            if fc > up:
                rows.append((fc, fc - max(iv, 0)))
rows.sort()
if not rows:
    print("0 NA NA NA"); sys.exit()
last = rows[0][0]
for fc, d in rows:
    if fc - last > 300e6:
        break
    last = fc
print(len(rows), round((rows[0][0] - up) / 1e6, 1), round((last - up) / 1e6, 1), round(max(d for _, d in rows) / 1e6, 1))
