"""tables.py OUT_DIR : markdown tables (median / p90 per phone x build x config) from analyze.py's
summary.csv, clip_summary.csv and dictadd.csv, printed to stdout for the report."""
import csv
import os
import sys

OUT = sys.argv[1]
PHONES = [("pixel", "Pixel 8 Pro (A17)"), ("saga", "Saga (A13)"), ("note", "Note10+ (A12)")]
BUILDS = [("v150", "v1.5.0"), ("pre", "pre-memory"), ("rc1", "RC1")]


def load(name):
    p = os.path.join(OUT, name)
    return list(csv.DictReader(open(p))) if os.path.exists(p) else []


summ = {(r["phone"], r["build"], r["config"], r["metric"]): r for r in load("summary.csv")}
clip = {(r["phone"], r["build"], r["size"], r["metric"]): r for r in load("clip_summary.csv")}


def cell(r, scale=1.0, nd=0):
    if not r or r.get("median") in (None, ""):
        return "—"
    m = float(r["median"]) * scale
    p = r.get("p90")
    if p in (None, ""):
        return f"{m:.{nd}f}"
    return f"{m:.{nd}f} / {float(p) * scale:.{nd}f}"


def table(title, metric, scale=1.0, nd=0, configs=("A", "B"), note=""):
    print(f"\n#### {title}\n")
    if note:
        print(note + "\n")
    hdr = "| Phone | Config | " + " | ".join(b for _, b in BUILDS) + " |"
    print(hdr)
    print("|" + "---|" * (2 + len(BUILDS)))
    for ph, phn in PHONES:
        for c in configs:
            vals = [cell(summ.get((ph, b, c, metric)), scale, nd) for b, _ in BUILDS]
            print(f"| {phn} | {c} | " + " | ".join(vals) + " |")


def ctable(title, metric, scale=1.0, nd=0, note=""):
    print(f"\n#### {title}\n")
    if note:
        print(note + "\n")
    print("| Phone | History | " + " | ".join(b for _, b in BUILDS) + " |")
    print("|" + "---|" * (2 + len(BUILDS)))
    for ph, phn in PHONES:
        for sz in ("500k", "5m"):
            vals = [cell(clip.get((ph, b, sz, metric)), scale, nd) for b, _ in BUILDS]
            print(f"| {phn} | {sz} | " + " | ".join(vals) + " |")


MIB = 1 / 1024
print("Cells: median / p90 over the repetitions (n = 5 sessions unless stated).")
table("Total PSS, keyboard shown, fresh after cold start (MiB)", "mem_shown-fresh_total_pss_kib", MIB, 1)
table("Total PSS, keyboard shown, after the typing script (MiB)", "mem_shown-after_total_pss_kib", MIB, 1)
table("Total PSS, keyboard hidden + 30 s idle (MiB)", "mem_hidden_total_pss_kib", MIB, 1)
table("Java heap live (Dalvik Heap Alloc), after the script (MiB)", "mem_shown-after_dalvik_alloc_kib", MIB, 1)
table("Java heap live (Dalvik Heap Alloc), hidden + idle (MiB)", "mem_hidden_dalvik_alloc_kib", MIB, 1)
table("Java Heap PSS (App Summary), after the script (MiB)", "mem_shown-after_java_heap_kib", MIB, 1)
table("Native Heap PSS (App Summary), after the script (MiB)", "mem_shown-after_native_heap_kib", MIB, 1)
table("Native Heap PSS (App Summary), hidden + idle (MiB)", "mem_hidden_native_heap_kib", MIB, 1)
table("Graphics PSS (App Summary), after the script (MiB)", "mem_shown-after_graphics_kib", MIB, 1)
table("Cold start: process start -> first frame drawn by the keyboard (ms)", "cold_start_to_first_frame_ms")
table("Cold start: process start -> ImeTracker onShown (ms, Android 14+ only)", "cold_start_to_onshown_ms")
table("Cold start: process start -> first swiped word in the field (ms)", "cold_start_to_first_word_ms")
table("First swipe after cold start: touch-up -> word in field (ms)", "cold_first_swipe_latency_ms")
table("Swipe latency: touch-up -> word in field, all 100 swipes (ms)", "swipe_latency_ms_all_events", nd=1)
table("Swipe decode: fraction of the 100 swipes whose first output was the target word", "swipe_ok_fraction", nd=2)
table("Autocorrect latency: space touch-up -> corrected word in field, all corrected words (ms)",
      "autocorrect_latency_ms_all_events", nd=1)
table("Autocorrect: fraction of the 50 misspellings corrected", "autocorrect_ok_fraction", nd=2)
table("Jank while typing (gfxinfo janky frames %, whole script)", "gfx_janky_pct", nd=2)
table("Frame time p90 while typing (gfxinfo, ms)", "gfx_p90", nd=0)

ctable("Clipboard import: picker tap -> result dialog window (ms)", "import_window_ms")
ctable("Clipboard import: picker tap -> app's own 'Imported' log line (ms; v1.5.0 only, release 2.0 builds do not log it)",
       "import_app_log_ms")
ctable("Entries imported (of 661 / 5,850 in the file)", "imported")
ctable("Clipboard pane open: gesture DOWN -> last frame of the burst (ms; framestats)", "pane_settle_ms")
ctable("Clipboard pane open: longest single frame (ms)", "pane_max_frame_ms")
ctable("Total PSS with the pane open on the imported history (MiB)", "mem_pane-open_total_pss_kib", MIB, 1)
ctable("Java heap live with the pane open (MiB)", "mem_pane-open_dalvik_alloc_kib", MIB, 1)

d = load("dictadd.csv")
if d:
    print("\n#### Dictionary add (config B; 5 made-up words per phone x build)\n")
    print("| Phone | Build | Listed in Custom tab after ADD (ms, median) | Swipe decoded before add | "
          "Decoded on 1st swipe after add | 1st swipe latency (ms, median) | Results (word: 3 tries) |")
    print("|---|---|---|---|---|---|---|")
    import statistics
    for ph, phn in PHONES:
        for b, bn in BUILDS:
            rows = [r for r in d if r["phone"] == ph and r["build"] == b]
            if not rows:
                continue
            lst = [float(r["listed_after_ms"]) for r in rows if r["listed_after_ms"] not in ("", "NA")]
            lat = [float(r["try1_latency_ms"]) for r in rows if r["try1_latency_ms"] not in ("", "NA", None)]
            base = sum(1 for r in rows if r["baseline"].lower() == r["word"])
            ok1 = sum(1 for r in rows if r["try1_ok"] == "True")
            res = "; ".join(f"{r['word']}: {r['results']}" for r in rows)
            print(f"| {phn} | {bn} | {statistics.median(lst):.0f} | {base}/{len(rows)} | {ok1}/{len(rows)} | "
                  f"{statistics.median(lat) if lat else float('nan'):.0f} | {res} |")
