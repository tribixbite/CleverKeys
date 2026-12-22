"""Per-clip start/end analysis of voice rows: where the lost words are (start, end, spread),
first text event vs PLAY_START, last text change vs PLAY_END, and (with a .rec.log) which
recogniser path reported results or errors."""
import difflib, json, re, sys
from pathlib import Path
from pathlib import Path as _P
sys.path.insert(0, str(_P(__file__).resolve().parents[1]))   # scripts/kb-bench
import kbbench as k
idx = {a: i for i, (a, _) in enumerate(k.voice_clips())}
phone, kb = sys.argv[1], sys.argv[2]
D = k.OUT_DEFAULT / phone
rows = {}
for l in (D / f"voice-{kb}.jsonl").read_text().splitlines():
    r = json.loads(l)
    if not r.get("discarded"):
        rows[r["clip"]] = r
print("| clip | errors | lost at start | lost at end | other errors | first text − PLAY_START (s) | last text − PLAY_END (s) | recogniser log |")
print("|---|---|---|---|---|---|---|---|")
tot = [0, 0, 0, 0]
for clip, r in sorted(rows.items(), key=lambda x: idx[x[0]]):
    ci = idx[clip]
    ref, hyp = k.norm_text(r["ref"]).split(), k.norm_text(r["field"]).split()
    blocks = [b for b in difflib.SequenceMatcher(None, ref, hyp, autojunk=False).get_matching_blocks() if b.size]
    lead = blocks[0].a if blocks else len(ref)
    tail = (len(ref) - (blocks[-1].a + blocks[-1].size)) if blocks else 0
    other = r["word_err"] - lead - tail
    kbb = (D / "raw" / f"voice-{kb}-{ci}.kbb").read_text().splitlines()
    ps = next((int(l.split()[1]) for l in kbb if l.startswith("PLAY_START")), None)
    pe = next((int(l.split()[1]) for l in kbb if l.startswith("PLAY_END")), None)
    tx = [int(l.split()[1]) for l in kbb if l.startswith("TXT ") and not l.rstrip().endswith("||")]
    first = f"{(tx[0] - ps) / 1e9:+.1f}" if tx and ps else "no text"
    last = f"{(tx[-1] - pe) / 1e9:+.1f}" if tx and pe else "-"
    rl = D / "raw" / f"voice-{kb}-{ci}.rec.log"
    if rl.exists():
        t = rl.read_text()
        net_err = "network error" if re.search(r"GRPC_ERROR|Recognizer network error", t) else ""
        soda_final = len(re.findall(r"SodaSpeechRecognizer.*handleFinalResult", t))
        net_on = "online" if "Online recognizer - start listening" in t else ""
        log = f"{net_on}{' (' + net_err + ')' if net_err else ''}; on-device finals {soda_final}"
    else:
        log = "no .rec.log"
    tot[0] += r["word_err"]; tot[1] += lead; tot[2] += tail; tot[3] += other
    print(f"| {ci} {clip.split('/')[-1]} | {r['word_err']}/{r['words']} | {lead} | {tail} | {other} | {first} | {last} | {log} |")
print(f"| **total** | {tot[0]} | {tot[1]} | {tot[2]} | {tot[3]} | | | |")
