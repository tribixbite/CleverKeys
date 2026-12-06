"""analyze.py BENCH_DIR OUT_DIR
Walks BENCH_DIR/<phone>/<build>/<config>/r<N>/ session folders (rep 0 = pilot, skipped) and writes:
  sessions.csv  one row per session: cold start, memory snapshots, gfxinfo, swipe/typo summaries
  events.csv    one row per measured event (each swipe word, each autocorrected word, cold swipe)
  summary.csv   phone x build x config x metric: n, median, p90, min, max (from the raw values)
Latency = page input-event time (performance.timeOrigin + now()) of the first field change after
the injector's UP time for that gesture (same wall clock, sub-ms)."""
import csv
import json
import os
import re
import statistics
import sys

BENCH, OUT = sys.argv[1], sys.argv[2]
EXPECT_TYPO = {"teh": "the", "adn": "and", "taht": "that", "recieve": "receive", "becuase": "because",
               "wiht": "with", "thier": "their", "definately": "definitely", "seperate": "separate",
               "freind": "friend"}


def read(p):
    try:
        with open(p, encoding="utf-8", errors="replace") as f:
            return f.read()
    except FileNotFoundError:
        return ""


def ups(path):
    """[(label, wall_ms)] from an injector output file."""
    out = []
    for line in read(path).splitlines():
        m = re.match(r"(UP|SHOWN|EXEC|EXECDONE|VIS) (\S+) ([\d.]+)", line)
        if m:
            out.append((m.group(1), m.group(2), float(m.group(3)), line))
    return out


def events(path):
    t = read(path).strip()
    if not t or t == "undefined":
        return []
    try:
        return json.loads(t) if t.startswith("[") else json.loads(json.loads(t))
    except Exception:
        return []


def meminfo(path):
    """App Summary PSS values (KiB) + Dalvik live alloc."""
    t = read(path)
    r = {}
    for key, rx in (("java_heap", r"Java Heap:\s+(\d+)"), ("native_heap", r"Native Heap:\s+(\d+)"),
                    ("graphics", r"Graphics:\s+(\d+)"), ("code", r"Code:\s+(\d+)"),
                    ("total_pss", r"TOTAL PSS:\s+(\d+)"), ("total_rss", r"TOTAL RSS:\s+(\d+)")):
        m = re.search(rx, t)
        r[key] = int(m.group(1)) if m else None
    # "Dalvik Heap   pss  privDirty ... HeapSize HeapAlloc HeapFree": the last three columns
    m = re.search(r"^\s*Dalvik Heap\s+([\d\s]+)$", t, re.M)
    if m:
        nums = [int(x) for x in m.group(1).split()]
        r["dalvik_alloc"] = nums[-2] if len(nums) >= 3 else None
    m = re.search(r"^\s*Native Heap\s+([\d\s]+)$", t, re.M)
    if m:
        nums = [int(x) for x in m.group(1).split()]
        r["native_alloc"] = nums[-2] if len(nums) >= 3 else None
    return r


def gfx(path):
    t = read(path)
    r = {}
    for key, rx in (("frames", r"Total frames rendered: (\d+)"), ("janky_pct", r"Janky frames: \d+ \(([\d.]+)%\)"),
                    ("p50", r"^50th percentile: (\d+)ms"), ("p90", r"^90th percentile: (\d+)ms"),
                    ("p99", r"^99th percentile: (\d+)ms")):
        m = re.search(rx, t, re.M)
        r[key] = float(m.group(1)) if m else None
    return r


def first_change_after(evs, t0, prev_value):
    for ts, kind, val in evs:
        if kind == "i" and ts > t0 and val != prev_value:
            return ts, val
    return None, None


def value_before(evs, t0):
    v = ""
    for ts, kind, val in evs:
        if ts <= t0:
            v = val
    return v


sessions, evrows = [], []
for phone in sorted(os.listdir(BENCH)):
    pdir = os.path.join(BENCH, phone)
    if not os.path.isdir(pdir) or phone in ("tools", "apk"):
        continue
    for build in sorted(os.listdir(pdir)):
        bdir = os.path.join(pdir, build)
        if not os.path.isdir(bdir) or build in ("shots",):
            continue
        for config in sorted(os.listdir(bdir)):
            cdir = os.path.join(bdir, config)
            if not os.path.isdir(cdir):
                continue
            for rep in sorted(os.listdir(cdir)):
                rdir = os.path.join(cdir, rep)
                if not rep.startswith("r") or rep == "r0" or not os.path.isdir(rdir):
                    continue
                base = dict(phone=phone, build=build, config=config, rep=rep[1:])
                row = dict(base)
                # cold start
                lc = read(os.path.join(rdir, "cold-logcat.txt"))
                m = re.search(r"^\s*([\d.]+) .*Start proc \d+:tribixbite\.cleverkeys/", lc, re.M)
                t_start = float(m.group(1)) * 1000 if m else None
                co = ups(os.path.join(rdir, "cold.out"))
                t_exec = next((w for k, l, w, _ in co if k == "EXEC"), None)
                shown_line = next((ln for k, l, w, ln in co if k == "SHOWN"), "")
                ms = re.search(r"SHOWN \S+ [\d.]+ \d+ ([\d.]+)", shown_line)
                t_shown = float(ms.group(1)) * 1000 if ms else None
                t_up = next((w for k, l, w, _ in co if k == "UP" and l.startswith("swipe:")), None)
                # first frame the keyboard process completed (gfxinfo framestats, CLOCK_MONOTONIC ns),
                # mapped to wall time through the injector's (wall, mono) pair printed at EXEC
                exec_line = next((ln for k, l, w, ln in co if k == "EXEC"), "")
                me = re.search(r"EXEC \S+ ([\d.]+) (\d+)", exec_line)
                fs = read(os.path.join(rdir, "cold-framestats.txt"))
                fc = []
                if "---PROFILEDATA---" in fs:
                    hdr = None
                    for line in fs.split("---PROFILEDATA---")[1].splitlines():
                        if line.startswith("Flags,"):
                            hdr = line.split(",")
                        elif hdr and re.match(r"^\d+,", line):
                            v = line.split(",")
                            fc.append(int(v[hdr.index("FrameCompleted")]))
                t_frame = None
                if me:
                    fc = [v for v in fc if v > int(me.group(2))]  # drop 0 / unset rows
                if me and fc:
                    t_frame = float(me.group(1)) + (min(fc) - int(me.group(2))) / 1e6
                cev = events(os.path.join(rdir, "cold-L.json"))
                tw, vw = first_change_after(cev, t_up or 0, "")
                row["cold_ime_set_to_start_ms"] = round(t_start - t_exec, 1) if t_start and t_exec else None
                row["cold_start_to_first_frame_ms"] = round(t_frame - t_start, 1) if t_frame and t_start else None
                row["cold_start_to_onshown_ms"] = round(t_shown - t_start, 1) if t_shown and t_start else None
                row["cold_start_to_first_word_ms"] = round(tw - t_start, 1) if tw and t_start else None
                row["cold_first_swipe_latency_ms"] = round(tw - t_up, 1) if tw and t_up else None
                row["cold_first_word"] = (vw or "").strip()
                if row["cold_first_swipe_latency_ms"] is not None:
                    evrows.append(dict(base, kind="cold_swipe", word="the", latency_ms=row["cold_first_swipe_latency_ms"],
                                       result=row["cold_first_word"], ok=row["cold_first_word"].lower() == "the"))
                # swipes
                sev = events(os.path.join(rdir, "swipe-L.json"))
                lat, ok = [], 0
                for k, label, w, _ in ups(os.path.join(rdir, "swipe.out")):
                    if k != "UP":
                        continue
                    word = label.split(":")[1]
                    prev = value_before(sev, w)
                    ts, val = first_change_after(sev, w, prev)
                    good = bool(val) and val.strip().lower().split()[-1:] == [word]
                    if ts:
                        lat.append(ts - w)
                    ok += good
                    evrows.append(dict(base, kind="swipe", word=word, latency_ms=round(ts - w, 1) if ts else None,
                                       result=(val or "").strip().split()[-1:] and (val or "").strip().split()[-1], ok=good))
                row["swipe_n"] = len(lat)
                row["swipe_correct"] = ok
                row["swipe_median_ms"] = round(statistics.median(lat), 1) if lat else None
                # typos: the space tap's UP -> first field change after it
                tev = events(os.path.join(rdir, "typo-L.json"))
                tl, corrected = [], 0
                tups = [(k, label, w) for k, label, w, _ in ups(os.path.join(rdir, "typo.out")) if k == "UP"]
                for i, (k, label, w) in enumerate(tups):
                    if not label.startswith("space:"):
                        continue
                    typo = label.split(":")[1]
                    want = EXPECT_TYPO[typo]
                    nxt = tups[i + 1][2] if i + 1 < len(tups) else float("inf")
                    # the space first commits the typed word + space; a correction then rewrites it.
                    # Latency = space UP -> first field state whose last word is the correction
                    # (looked for until the next key tap); not corrected -> no latency, ok=False.
                    hit, last = None, ""
                    for ts, kind, val in tev:
                        if kind == "i" and w < ts < nxt:
                            last = val
                            if val.lower().split()[-1:] == [want]:
                                hit = ts
                                break
                    good = hit is not None
                    if good:
                        tl.append(hit - w)
                    corrected += good
                    evrows.append(dict(base, kind="autocorrect", word=typo, latency_ms=round(hit - w, 1) if good else None,
                                       result=(last.lower().split() or [""])[-1], ok=good))
                row["autocorrect_n"] = len(tl)
                row["autocorrect_corrected"] = corrected
                row["autocorrect_median_ms"] = round(statistics.median(tl), 1) if tl else None
                for snap in ("shown-fresh", "shown-after", "hidden"):
                    for kk, vv in meminfo(os.path.join(rdir, f"mem-{snap}.txt")).items():
                        row[f"mem_{snap}_{kk}_kib"] = vv
                for kk, vv in gfx(os.path.join(rdir, "gfxinfo.txt")).items():
                    row[f"gfx_{kk}"] = vv
                sessions.append(row)

os.makedirs(OUT, exist_ok=True)


def write(name, rows):
    keys = []
    for r in rows:
        for k in r:
            if k not in keys:
                keys.append(k)
    with open(os.path.join(OUT, name), "w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=keys)
        w.writeheader()
        w.writerows(rows)


write("sessions.csv", sessions)
write("events.csv", evrows)


def pct(vals, q):
    v = sorted(vals)
    if not v:
        return None
    k = (len(v) - 1) * q
    lo, hi = int(k), min(int(k) + 1, len(v) - 1)
    return v[lo] + (v[hi] - v[lo]) * (k - lo)


summary = []
groups = {}
for s in sessions:
    groups.setdefault((s["phone"], s["build"], s["config"]), []).append(s)
evgroups = {}
for e in evrows:
    evgroups.setdefault((e["phone"], e["build"], e["config"], e["kind"]), []).append(e)
for (ph, b, c), rows in sorted(groups.items()):
    metrics = [k for k in rows[0] if k not in ("phone", "build", "config", "rep", "cold_first_word")]
    for k in metrics:
        vals = [r[k] for r in rows if isinstance(r.get(k), (int, float)) and r.get(k) is not None]
        if not vals:
            continue
        summary.append(dict(phone=ph, build=b, config=c, metric=k, n=len(vals), median=round(pct(vals, .5), 1),
                            p90=round(pct(vals, .9), 1), min=min(vals), max=max(vals)))
    for kind in ("swipe", "autocorrect"):
        ev = evgroups.get((ph, b, c, kind), [])
        vals = [e["latency_ms"] for e in ev if e["latency_ms"] is not None]
        if vals:
            summary.append(dict(phone=ph, build=b, config=c, metric=f"{kind}_latency_ms_all_events", n=len(vals),
                                median=round(pct(vals, .5), 1), p90=round(pct(vals, .9), 1),
                                min=round(min(vals), 1), max=round(max(vals), 1)))
            summary.append(dict(phone=ph, build=b, config=c, metric=f"{kind}_ok_fraction", n=len(ev),
                                median=round(sum(1 for e in ev if e["ok"]) / len(ev), 3), p90=None, min=None, max=None))
write("summary.csv", summary)
print(f"{len(sessions)} sessions, {len(evrows)} events -> {OUT}")


# ── clipboard imports and pane ──
cliprows, dictrows = [], []
for phone in sorted(os.listdir(BENCH)):
    pdir = os.path.join(BENCH, phone)
    if not os.path.isdir(pdir) or phone in ("tools", "apk", "clip", "out"):
        continue
    for build in sorted(os.listdir(pdir)):
        cdir = os.path.join(pdir, build, "clip")
        if os.path.isdir(cdir):
            for run in sorted(os.listdir(cdir)):
                m = re.fullmatch(r"(500k|5m)-r(\d+)", run)
                if not m:
                    continue
                rd = os.path.join(cdir, run)
                imp = read(os.path.join(rd, "import.csv")).strip()
                if not imp:
                    continue
                parts = imp.split(",", 2)
                txt = parts[2] if len(parts) > 2 else ""
                mi = re.search(r"Imported: (\d+)", txt)
                # pane timing from the framestats, measured from the gesture's DOWN (printed by the
                # injector since 18:56; older runs: UP - 80 ms, the fixed 7-step x 10 ms gesture)
                po = read(os.path.join(rd, "pane.out"))
                md = re.search(r"^DOWN \S+ [\d.]+ (\d+)", po, re.M)
                mu = re.search(r"^UP \S+ [\d.]+ (\d+)", po, re.M)
                fr = []
                if md or mu:
                    start = int(md.group(1)) if md else int(mu.group(1)) - 80_000_000
                    import subprocess
                    fr = subprocess.run([sys.executable, "-I", os.path.join(os.path.dirname(__file__), "framesafter.py"),
                                         os.path.join(rd, "pane-framestats.txt"), str(start)],
                                        capture_output=True, text=True).stdout.split()
                lg = read(os.path.join(rd, "import-logcat.txt"))
                t0 = re.search(r"t0_ns=(\d+)", lg)
                ll = re.findall(r"^\s*([\d.]+) .*Imported clipboard history", lg, re.M)
                row = dict(phone=phone, build=build, size=m.group(1), rep=m.group(2),
                           import_window_ms=None if parts[0] == "NA" else int(parts[0]),
                           import_text_seen_ms=None if len(parts) < 2 or parts[1] == "NA" else int(parts[1]),
                           import_app_log_ms=round(float(ll[-1]) * 1000 - int(t0.group(1)) / 1e6, 1) if (ll and t0) else None,
                           imported=int(mi.group(1)) if mi else None,
                           pane_frames=fr[0] if fr else None,
                           pane_first_frame_ms=None if len(fr) < 4 or fr[1] == "NA" else float(fr[1]),
                           pane_settle_ms=None if len(fr) < 4 or fr[2] == "NA" else float(fr[2]),
                           pane_max_frame_ms=None if len(fr) < 4 or fr[3] == "NA" else float(fr[3]))
                for snap in ("before-pane", "pane-open"):
                    for kk, vv in meminfo(os.path.join(rd, f"mem-{snap}.txt")).items():
                        row[f"mem_{snap}_{kk}_kib"] = vv
                cliprows.append(row)
        ddir = os.path.join(pdir, build, "B", "dictadd", "dictadd.csv")
        if os.path.isfile(ddir):
            with open(ddir) as f:
                for r in csv.DictReader(f):
                    w = r["word"]
                    tries = [(r.get(f"try{k}_latency"), (r.get(f"try{k}_result") or "").lower()) for k in (1, 2, 3)]
                    dictrows.append(dict(phone=phone, build=build, word=w,
                                         baseline=(r["baseline"].split("/") + [""])[1],
                                         listed_after_ms=r["listed_after_ms"],
                                         try1_ok=tries[0][1] == w, try1_latency_ms=tries[0][0],
                                         tries_ok=sum(1 for _, x in tries if x == w),
                                         results="/".join(x for _, x in tries)))
write("clip.csv", cliprows)
write("dictadd.csv", dictrows)
cg = {}
for r in cliprows:
    cg.setdefault((r["phone"], r["build"], r["size"]), []).append(r)
clipsum = []
for (ph, b, sz), rows in sorted(cg.items()):
    for k in ("import_window_ms", "import_app_log_ms", "imported", "pane_settle_ms", "pane_max_frame_ms",
              "mem_before-pane_total_pss_kib", "mem_pane-open_total_pss_kib", "mem_pane-open_dalvik_alloc_kib",
              "mem_pane-open_java_heap_kib", "mem_pane-open_native_heap_kib"):
        vals = [r[k] for r in rows if isinstance(r.get(k), (int, float))]
        if vals:
            clipsum.append(dict(phone=ph, build=b, size=sz, metric=k, n=len(vals), median=round(pct(vals, .5), 1),
                                p90=round(pct(vals, .9), 1), min=min(vals), max=max(vals)))
write("clip_summary.csv", clipsum)
print(f"{len(cliprows)} clip runs, {len(dictrows)} dictionary adds")
