"""Mean ± half-range per case and build from runs/*/summary.json."""
import json, glob, statistics as st, re, collections
rows = collections.defaultdict(list)
for f in sorted(glob.glob("runs/*/summary.json")):
    s = json.load(open(f)); m = re.match(r"(\w+?)-(idle-shown|typing|hidden)-(\d+)$", s["name"])
    if m: rows[(m[1], m[2])].append(s)
keys = [("total",), ("display",), ("cpu",), ("gpu",), ("mem",), ("gmc",), ("ldo",), ("radio",)]
for (b, c), ss in sorted(rows.items(), key=lambda kv: (kv[0][1], kv[0][0])):
    def ms(vals):
        return f"{st.mean(vals):.1f}±{(max(vals)-min(vals))/2:.1f}"
    p = {k[0]: ms([s["power_mW"][k[0]] for s in ss]) for k in keys}
    print(f"{b:3s} {c:11s} n={len(ss)} " + " ".join(f"{k}={v}" for k, v in p.items()) +
          f" cpu_s={ms([s['cpu_s'] for s in ss])} pss={ms([s['pss_MB'] for s in ss])} gfx={ms([s['graphics_MB'] for s in ss])}"
          f" frames={ms([s['frames']['total'] for s in ss])} janky={ms([s['frames']['janky'] for s in ss])}")
