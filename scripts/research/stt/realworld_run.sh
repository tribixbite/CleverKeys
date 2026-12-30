#!/data/data/com.termux/files/usr/bin/bash
# realworld_run.sh TAG LISTS_DIR SET...   (2026-12-29; other languages 2026-12-30)
# Decode clip lists (LISTS_DIR/<set>.tsv, `id TAB wav`) with the engines compared in
# docs/research/2026-12-29-tinyasr-ecosystem-and-new-models.md, one thread, whole clip at once.
#
# RW_LANG=en (default), section 10: TinyASR's Rust runtime (greedy), Peel Listen 1 at 71 MB and
#   46 MB and sherpa-onnx's TinyASR English INT8 export (all three in sherpa-onnx, greedy), and the
#   shipped Moonshine v2 tiny-streaming engine (batch pass, the app's 6.5 tokens/s cap).
# RW_LANG=es or de, section 13: TinyASR's Rust runtime with the pack that holds the language,
#   sherpa-onnx's TinyASR INT8 export for it, and Moonshine's tiny and small streaming models for
#   it (batch pass, the same 6.5 tokens/s cap, the pack's own tokenizer.bin).
#
# Results: $TINY/results/rw/<TAG>_<engine>_<set>.jsonl in tinyasr_score.py's layout. TAG names the
# audio condition (direct = the files as published, mic = re-recorded by mic_rerecord.py).
#   TINY  scratch tree of tinyasr_run.sh (models/, target/release/tinyasr-bench, eco/m/, sherpa/)
#   STT   scratch tree of run_all.sh (models/moonshine-tiny-streaming-en; English only)
# A result file is removed before its engine runs, so a failed engine leaves no older result to
# be scored as this run's; the exit status is 1 when any engine failed.
set -u
TINY=${TINY:?set TINY}
RW_LANG=${RW_LANG:-en}
HERE=$(cd "$(dirname "$0")" && pwd)
TAG=$1; LISTS=$2; shift 2
# SHERPA: an unpacked sherpa-onnx Linux arm64 build. The German export needs one from
# 2026-12-30 or later (recurrent decoder, pull request 4641).
N=${SHERPA:-$TINY/sherpa/nightly/sherpa-onnx-nightly-linux-arm64-shared}; P=$TINY/eco/m
R=$TINY/results/rw; mkdir -p "$R"
# Scratch files of this run only: two runs at once (say es and de) must not share them.
W=$(mktemp -d "$R/_run.XXXXXX") || exit 1
trap 'rm -rf "$W"' EXIT
FAILED=0
failed() { echo "FAILED $1 $2"; tail -5 "$W/last.log"; rm -f "$3"; FAILED=1; }
PY="python3 -W ignore"

stamp() { echo "== $TAG $1 $2 $(date '+%T') $(uptime | sed 's/.*load average/load/')"; }

native() { # pack lang set
  stamp "$3" native_b1
  local out="$R/${TAG}_native_b1_$3.jsonl"; rm -f "$out"
  "$TINY/target/release/tinyasr-bench" --asr "$TINY/models/$1" --vad "$TINY/models/silero_vad.onnx" \
    --lang "$2" --list "$LISTS/$3.tsv" --out "$out" --mode file --beam 1 --threads 1 \
    --repeat 1 > "$W/last.log" 2>&1 || failed native_b1 "$3" "$out"
}

sherpa() { # label kind dir decoder-file set provider
  stamp "$5" "$1"
  local out="$R/${TAG}_$1_$5.jsonl"; rm -f "$out"
  $PY "$HERE/sherpa_cli_bench.py" --sherpa "$N" --kind "$2" \
    --encoder "$P/$3/encoder.int8.onnx" --decoder "$P/$3/$4" --joiner "$P/$3/joiner.int8.onnx" \
    --tokens "$P/$3/tokens.txt" --model-type transducer --method greedy_search --provider "$6" --label "$1" \
    --list "$LISTS/$5.tsv" --out "$out" > "$W/last.log" 2>&1 || failed "$1" "$5" "$out"
}

moonshine() { # label model-dir tokenizer-file set
  stamp "$4" "$1"
  local out="$R/${TAG}_$1_$4.jsonl"; rm -f "$out" "$W/moon.json" "$W/manifest.json"
  # Moonshine's harness reads a JSON manifest and scores by itself; give it empty references and
  # rewrite its output into the shared JSONL layout so one scorer handles every engine.
  $PY - "$LISTS/$4.tsv" "$W/manifest.json" > "$W/last.log" 2>&1 <<'PYEOF' || { failed "$1" "$4" "$out"; return; }
import json, sys, wave
rows = []
for line in open(sys.argv[1]):
    if line.strip():
        cid, wav = line.rstrip("\n").split("\t")
        with wave.open(wav) as w:
            rows.append({"id": cid, "text": "", "seconds": round(w.getnframes() / w.getframerate(), 2), "wav": wav})
json.dump(rows, open(sys.argv[2], "w"))
PYEOF
  $PY "$HERE/moonshine_stream_ort.py" --model-dir "$2" --tokenizer "$2/$3" --threads 1 \
    --tokens-per-s 6.5 bench "$W/manifest.json" --repeat 1 --out "$W/moon.json" > "$W/last.log" 2>&1 \
    || { failed "$1" "$4" "$out"; return; }
  $PY - "$W/moon.json" "$out" > "$W/last.log" 2>&1 <<'PYEOF' || failed "$1" "$4" "$out"
import json, sys
d = json.load(open(sys.argv[1]))
with open(sys.argv[2], "w") as f:
    f.write(json.dumps({"kind": "run", "engine": d["engine"], "mode": "file", "threads": d["threads"],
                        "load_ms": d["load_ms"], "env": d.get("env")}) + "\n")
    for c in d["clips"]:
        f.write(json.dumps({"kind": "clip", "id": c["id"], "seconds": c["seconds"], "text": c["hyp"],
                            "total_ms": c["min_total_ms"], "rtf": c["rtf_min"]}, ensure_ascii=False) + "\n")
    f.write(json.dumps({"kind": "end", "rss_peak_kb": int(d["hwm_mb"] * 1024)}) + "\n")
PYEOF
}

for set in "$@"; do
  case "$RW_LANG" in
    en)
      STT=${STT:?set STT}; MOON=$STT/models/moonshine-tiny-streaming-en
      native en-es-it-pt.tzf en "$set"
      sherpa peel71 peel peel71 decoder.int8.onnx "$set" "cpu:$P/peel46/low-memory.cfg"
      sherpa peel46 peel peel46 decoder.int8.onnx "$set" "cpu:$P/peel46/low-memory.cfg"
      sherpa tiny_en_int8 tinyasr sh-en-int8 decoder.int8.onnx "$set" cpu
      moonshine moonshine "$MOON" masterx_tokenizer.json "$set" ;;
    es)
      native en-es-it-pt.tzf es "$set"
      sherpa tiny_int8 tinyasr sh-es-int8 decoder.int8.onnx "$set" cpu
      moonshine moon_tiny "$P/moon-tiny-es" tokenizer.bin "$set"
      moonshine moon_small "$P/moon-small-es" tokenizer.bin "$set" ;;
    de)
      native fr-de.tzf de "$set"
      # The German export keeps its recurrent decoder in FP32 (its card): decoder.onnx.
      sherpa tiny_int8 tinyasr sh-de-int8 decoder.onnx "$set" cpu
      moonshine moon_tiny "$P/moon-tiny-de" tokenizer.bin "$set"
      moonshine moon_small "$P/moon-small-de" tokenizer.bin "$set" ;;
    *) echo "RW_LANG must be en, es or de"; exit 2 ;;
  esac
done
echo "== $TAG done $(date '+%T') $(uptime | sed 's/.*load average/load/')"
exit $FAILED
