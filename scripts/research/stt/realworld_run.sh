#!/data/data/com.termux/files/usr/bin/bash
# realworld_run.sh TAG LISTS_DIR SET...   (2026-12-29)
# Decode clip lists (LISTS_DIR/<set>.tsv, `id TAB wav`) with the five engines compared in
# docs/research/2026-12-29-tinyasr-ecosystem-and-new-models.md section 10, one thread, whole
# clip at once: TinyASR's Rust runtime (greedy), Peel Listen 1 at 71 MB and 46 MB and sherpa-onnx's
# TinyASR English INT8 export (all three in sherpa-onnx, greedy), and the shipped Moonshine v2
# tiny-streaming engine (batch pass, the app's 6.5 tokens/s cap). Results: $TINY/results/rw/
# <TAG>_<engine>_<set>.jsonl in tinyasr_score.py's layout. TAG names the audio condition
# (direct = the files as published, mic = re-recorded by mic_rerecord.py).
#   TINY  scratch tree of tinyasr_run.sh (models/, target/release/tinyasr-bench, eco/m/, sherpa/)
#   STT   scratch tree of run_all.sh (models/moonshine-tiny-streaming-en)
set -u
TINY=${TINY:?set TINY}; STT=${STT:?set STT}
HERE=$(cd "$(dirname "$0")" && pwd)
TAG=$1; LISTS=$2; shift 2
N=$TINY/sherpa/nightly/sherpa-onnx-nightly-linux-arm64-shared; P=$TINY/eco/m
MOON=$STT/models/moonshine-tiny-streaming-en
R=$TINY/results/rw; mkdir -p "$R"
PY="python3 -W ignore"

sherpa() { # label kind dir set
  $PY "$HERE/sherpa_cli_bench.py" --sherpa "$N" --kind "$2" \
    --encoder "$P/$3/encoder.int8.onnx" --decoder "$P/$3/decoder.int8.onnx" --joiner "$P/$3/joiner.int8.onnx" \
    --tokens "$P/$3/tokens.txt" --model-type transducer --method greedy_search --provider "$5" --label "$1" \
    --list "$LISTS/$4.tsv" --out "$R/${TAG}_$1_$4.jsonl" > "$R/_last.log" 2>&1 \
    || { echo "FAILED $1 $4"; tail -5 "$R/_last.log"; }
}

for set in "$@"; do
  echo "== $TAG $set native $(date '+%T') $(uptime | sed 's/.*load average/load/')"
  "$TINY/target/release/tinyasr-bench" --asr "$TINY/models/en-es-it-pt.tzf" --vad "$TINY/models/silero_vad.onnx" \
    --lang en --list "$LISTS/$set.tsv" --out "$R/${TAG}_native_b1_$set.jsonl" --mode file --beam 1 --threads 1 \
    --repeat 1 > "$R/_last.log" 2>&1 || echo "FAILED native $set"
  echo "== $TAG $set peel71 $(date '+%T')"; sherpa peel71 peel peel71 "$set" "cpu:$P/peel46/low-memory.cfg"
  echo "== $TAG $set peel46 $(date '+%T')"; sherpa peel46 peel peel46 "$set" "cpu:$P/peel46/low-memory.cfg"
  echo "== $TAG $set tiny_en_int8 $(date '+%T')"; sherpa tiny_en_int8 tinyasr sh-en-int8 "$set" cpu
  echo "== $TAG $set moonshine $(date '+%T')"
  # Moonshine's harness reads a JSON manifest and scores by itself; give it empty references and
  # rewrite its output into the shared JSONL layout so one scorer handles every engine.
  $PY - "$LISTS/$set.tsv" "$R/_moon_manifest.json" <<'PYEOF'
import json, sys, wave
rows = []
for line in open(sys.argv[1]):
    if line.strip():
        cid, wav = line.rstrip("\n").split("\t")
        with wave.open(wav) as w:
            rows.append({"id": cid, "text": "", "seconds": round(w.getnframes() / w.getframerate(), 2), "wav": wav})
json.dump(rows, open(sys.argv[2], "w"))
PYEOF
  $PY "$HERE/moonshine_stream_ort.py" --model-dir "$MOON" --tokenizer "$MOON/masterx_tokenizer.json" --threads 1 \
    --tokens-per-s 6.5 bench "$R/_moon_manifest.json" --repeat 1 --out "$R/_moon.json" > "$R/_last.log" 2>&1 \
    || { echo "FAILED moonshine $set"; tail -5 "$R/_last.log"; }
  $PY - "$R/_moon.json" "$R/${TAG}_moonshine_$set.jsonl" <<'PYEOF'
import json, sys
d = json.load(open(sys.argv[1]))
with open(sys.argv[2], "w") as f:
    f.write(json.dumps({"kind": "run", "engine": d["engine"], "mode": "file", "threads": d["threads"],
                        "load_ms": d["load_ms"], "env": d.get("env")}) + "\n")
    for c in d["clips"]:
        f.write(json.dumps({"kind": "clip", "id": c["id"], "seconds": c["seconds"], "text": c["hyp"],
                            "total_ms": c["min_total_ms"], "rtf": c["rtf_min"]}) + "\n")
    f.write(json.dumps({"kind": "end", "rss_peak_kb": int(d["hwm_mb"] * 1024)}) + "\n")
PYEOF
  rm -f "$R/_moon.json" "$R/_moon_manifest.json"
done
echo "== $TAG done $(date '+%T') $(uptime | sed 's/.*load average/load/')"
