"""Average power per rail from a Perfetto trace with android.power power rails.

Pure-Python protobuf walk (no perfetto module on this box). Trace{1: TracePacket}; TracePacket
field 40 = PowerRails {1: RailDescriptor{1 index, 2 rail_name, 3 subsys_name, 4 sampling_rate},
2: EnergyData{1 index, 2 timestamp_ms, 3 energy (uWs, cumulative)}}.
Usage: rails.py trace.pftrace [--json]
"""
import json, sys
from collections import defaultdict


def varint(b, i):
    r = s = 0
    while True:
        c = b[i]; i += 1
        r |= (c & 0x7F) << s; s += 7
        if c < 0x80:
            return r, i


def fields(b):
    i, n = 0, len(b)
    while i < n:
        key, i = varint(b, i)
        f, wt = key >> 3, key & 7
        if wt == 0:
            v, i = varint(b, i)
        elif wt == 1:
            v = b[i:i + 8]; i += 8
        elif wt == 2:
            ln, i = varint(b, i); v = b[i:i + ln]; i += ln
        elif wt == 5:
            v = b[i:i + 4]; i += 4
        else:
            raise ValueError(f"wire type {wt}")
        yield f, v


names, samples = {}, defaultdict(list)
data = open(sys.argv[1], "rb").read()
for f, pkt in fields(data):
    if f != 1:
        continue
    for pf, pv in fields(pkt):
        if pf != 40:
            continue
        for rf, rv in fields(pv):
            if rf not in (1, 2) or not isinstance(rv, bytes):
                continue  # PowerRails also carries scalars (session id)
            d = dict()
            for k, v in fields(rv):
                d[k] = v
            if rf == 1:
                names[d.get(1, 0)] = (d.get(2, b"").decode(), d.get(3, b"").decode())
            elif rf == 2:
                samples[d.get(1, 0)].append((d.get(2, 0), d.get(3, 0)))
out = {}
for idx, s in samples.items():
    s.sort()
    if len(s) < 2:
        continue
    (t0, e0), (t1, e1) = s[0], s[-1]
    if t1 <= t0:
        continue
    name, sub = names.get(idx, (f"rail{idx}", ""))
    out[name] = {"subsys": sub, "mW": round((e1 - e0) / (t1 - t0), 1), "secs": round((t1 - t0) / 1000, 1)}
total = round(sum(v["mW"] for v in out.values()), 1)
if "--json" in sys.argv:
    print(json.dumps({"total_mW": total, "rails": out}))
else:
    for k, v in sorted(out.items(), key=lambda kv: -kv[1]["mW"]):
        print(f"{k:28s} {v['subsys']:12s} {v['mW']:8.1f} mW  ({v['secs']} s)")
    print(f"{'TOTAL':41s} {total:8.1f} mW")
