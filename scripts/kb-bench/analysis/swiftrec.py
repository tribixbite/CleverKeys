"""SwiftKey (Google recogniser) per clip: recogniser events relative to PLAY_START (phone wall
clock, aligned through the injector's wall/monotonic pair for the play command)."""
import json, re, sys, time, datetime as dt
from pathlib import Path as _P
sys.path.insert(0, str(_P(__file__).resolve().parents[1]))   # scripts/kb-bench
import kbbench as k
idx = {a: i for i, (a, _) in enumerate(k.voice_clips())}
D = k.OUT_DEFAULT / "pixel"
rows = {}
for l in (D / "voice-swiftkey.jsonl").read_text().splitlines():
    r = json.loads(l)
    if not r.get("discarded"):
        rows[r["clip"]] = r
EV = [("onStartListening", "start"), ("onReadyForSpeech", "ready"), ("onStartOfSpeech", "speech"),
      ("onEndOfSpeech", "end-of-speech"), ("onResults empty", "EMPTY result"), ("onResults withSpeech", "result"),
      ("Online recognizer - start listening", "online on"), ("Offline recognizer - start listening", "offline on")]
print("| clip | errors | clip audio (s) | recogniser events, s after PLAY_START |")
print("|---|---|---|---|")
for clip, r in sorted(rows.items(), key=lambda x: idx[x[0]]):
    ci = idx[clip]
    inj = {}
    for l in (D / "raw" / f"voice-swiftkey-{ci}.injout").read_text().splitlines():
        f = l.split()
        if len(f) >= 4: inj[f[1]] = (float(f[2]), int(f[3]))
    kbb = (D / "raw" / f"voice-swiftkey-{ci}.kbb").read_text().splitlines()
    ps = next(int(l.split()[1]) for l in kbb if l.startswith("PLAY_START"))
    pe = next(int(l.split()[1]) for l in kbb if l.startswith("PLAY_END"))
    w, m = inj[f"c{ci}.play"]
    ps_wall = w / 1000 + (ps - m) / 1e9
    evs = []
    for l in (D / "raw" / f"voice-swiftkey-{ci}.rec.log").read_text().splitlines():
        mt = re.match(r"(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d)\.(\d{3})", l)
        if not mt: continue
        t = time.mktime((2026, int(mt[1]), int(mt[2]), int(mt[3]), int(mt[4]), int(mt[5]), 0, 0, -1)) + int(mt[6]) / 1000
        for key, lab in EV:
            if key in l:
                evs.append(f"{lab} {t - ps_wall:+.1f}")
                break
    print(f"| {ci} | {r['word_err']}/{r['words']} | {(pe - ps) / 1e9:.1f} | {', '.join(evs)} |")
