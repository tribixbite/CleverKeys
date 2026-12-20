"""Summarise one scenario dir: power groups, PSS, CPU, frames, logcat latencies."""
import json, re, statistics as st, sys
from datetime import datetime
d = sys.argv[1]
meta = json.load(open(f"{d}/meta.json")); rails = json.load(open(f"{d}/rails.json"))
R = rails["rails"]
def grp(pred): return round(sum(v["mW"] for k, v in R.items() if pred(k, v["subsys"])), 1)
# Pixel 11 Pro rail map (subsystem names as the trace reports them). VSYS_ALL is the phone total;
# summing every rail would double-count it.
total_all = R.get("VSYS_ALL", {}).get("mW")
display = grp(lambda k, s: s == "Display")
cpu = grp(lambda k, s: s.startswith("CPU") or s == "DSU")
gpu = grp(lambda k, s: s == "GPU")
mem = grp(lambda k, s: s == "DDR")
gmc = grp(lambda k, s: s == "GMC")
ldo = grp(lambda k, s: s == "LDO")
radio = grp(lambda k, s: s in ("WLAN_BT_MMWAVE", "Modem", "Cellular"))
mi = open(f"{d}/meminfo.txt").read()
def mfield(label):
    m = re.search(rf"^\s*{label}\s+(\d+)", mi, re.M); return int(m.group(1)) // 1024 if m else None
tot = re.search(r"TOTAL PSS:\s+(\d+)", mi) or re.search(r"^\s*TOTAL\s+(\d+)", mi, re.M)
rss = re.search(r"TOTAL RSS:\s+(\d+)", mi)
summary = {
    "name": meta["name"], "secs": meta["secs"], "passes": meta.get("passes"), "pid": meta.get("pid"), "pid_end": meta.get("pid_end"), "ime_shown_end": meta.get("ime_shown_end"),
    "power_mW": {"total": total_all, "rail_sum_excl_vsys_all": round(rails["total_mW"] - (total_all or 0), 1), "display": display, "cpu": cpu, "gpu": gpu, "mem": mem, "gmc": gmc, "ldo": ldo, "radio": radio},
    "cpu_s": round(meta["cpu_ticks"] / 100, 2),
    "pss_MB": int(tot.group(1)) // 1024 if tot else None, "rss_MB": int(rss.group(1)) // 1024 if rss else None,
    "java_heap_MB": mfield("Java Heap:"), "native_heap_MB": mfield("Native Heap:"), "graphics_MB": mfield("Graphics:"),
}
g = open(f"{d}/gfxinfo.txt").read()
m = re.search(r"Total frames rendered: (\d+)", g); j = re.search(r"Janky frames: (\d+)", g)
p = {k: re.search(rf"{k} percentile: (\d+)ms", g) for k in ("50th", "90th", "95th", "99th")}
summary["frames"] = {"total": int(m.group(1)) if m else 0, "janky": int(j.group(1)) if j else 0,
                     **{k: int(v.group(1)) for k, v in p.items() if v}}
ts = lambda line: datetime.strptime("2026-" + line[:18], "%Y-%m-%d %H:%M:%S.%f")
swipe, tap, preds_after_tap, touchups = [], [], 0, 0
pend_swipe = pend_tap = None
import os
for line in (open(f"{d}/logcat.txt", errors="replace") if os.path.exists(f"{d}/logcat.txt") else []):
    if len(line) < 20 or not line[0].isdigit(): continue
    if "Path: SWIPE_TYPING completion" in line: pend_swipe = ts(line)
    elif "isSwipe=true" in line and "SuggestionHandler" in line and pend_swipe:
        swipe.append((ts(line) - pend_swipe).total_seconds() * 1000); pend_swipe = None
    elif "onTouchUp START" in line and "KeyValue Char" in line: pend_tap = ts(line); touchups += 1
    elif "WordPredictor: Final predictions" in line:
        preds_after_tap += 1
        if pend_tap: tap.append((ts(line) - pend_tap).total_seconds() * 1000); pend_tap = None
def stats(xs):
    if not xs: return None
    xs = sorted(xs); q = lambda p: xs[min(len(xs) - 1, int(p * len(xs)))]
    return {"n": len(xs), "p50": q(.5), "p90": q(.9), "p95": q(.95), "max": xs[-1]}
summary["latency_ms"] = {"swipe_up_to_commit": stats(swipe), "tap_up_to_predictions": stats(tap)}
summary["predictions_per_char_tap"] = round(preds_after_tap / touchups, 2) if touchups else None
json.dump(summary, open(f"{d}/summary.json", "w"), indent=1)
print(json.dumps(summary))
