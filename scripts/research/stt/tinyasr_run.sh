#!/data/data/com.termux/files/usr/bin/bash
# Benchmark queue of docs/research/2026-12-29-tinyasr-benchmark.md: tinyasr (tinyasr_bench/) and,
# for the same day and machine load, the shipped Moonshine v2 tiny-streaming engine and the sherpa
# Zipformer through the existing harnesses. One run at a time; `uptime` is stamped before each step
# because other sessions' work on this box qualifies every timing (as in run_all.sh).
#
#   STT=<scratch of the 2026-10-28 study: audio/ ids5.txt ids15.txt models/> \
#   TINY=<scratch with models/{en-es-it-pt,en-ru-uk}.tzf models/silero_vad.onnx> \
#   BENCH=<path to the built tinyasr-bench> scripts/research/stt/tinyasr_run.sh [step...]
#
# The .tzf and .onnx files are the gunzipped `models/*.gz` of the tinyasr repository. Results go to
# $TINY/results; score the tinyasr ones with tinyasr_score.py --refs $TINY/lists/refs.json.
# Steps: lists file file_greedy stream baselines stream_low stream_greedy file_ru stream_ru
#        file_t2 file_t4 stream_t2 file_dot file_neon
set -u
STT=${STT:?set STT}; TINY=${TINY:?set TINY}; BENCH=${BENCH:?set BENCH}
HERE=$(cd "$(dirname "$0")" && pwd)
M=$TINY/models; R=$TINY/results; L=$TINY/lists; V=$M/silero_vad.onnx
MAN=$STT/audio/manifest.json; LONG=$STT/audio/manifest_long.json
MOON=$STT/models/moonshine-tiny-streaming-en; TOK=$MOON/masterx_tokenizer.json
ZIP=$STT/models/sherpa/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17-mobile
PY="python3 -W ignore"
mkdir -p "$R" "$L"
STEPS=${*:-"lists file file_greedy stream baselines stream_low stream_greedy file_ru stream_ru file_t2 file_t4 stream_t2 file_dot file_neon"}

stamp() { echo; echo "### $1  $(date '+%F %T')  $(uptime | sed 's/.*load average/load average/')"; }

# run <tag> <model> <tinyasr-bench args...>: the three clip sets
run() {
  local tag=$1 model=$2 set; shift 2
  for set in 5s 15s long; do
    stamp "$tag $set"
    "$BENCH" --asr "$M/$model.tzf" --vad "$V" --lang en --list "$L/$set.tsv" --out "$R/${tag}_$set.jsonl" "$@" || echo "FAILED $tag $set: $?"
  done
}

# Clip lists (<id>\t<wav>) and refs.json from the 2026-10-28 study's manifests.
lists() {
  python3 - "$STT" "$L" <<'PY'
import json, sys
stt, out = sys.argv[1], sys.argv[2]
man = {m["id"]: m for m in json.load(open(f"{stt}/audio/manifest.json"))}
long_clips = json.load(open(f"{stt}/audio/manifest_long.json"))
refs = {}
for name in ("5s", "15s"):
    ids = open(f"{stt}/ids{name[:-1]}.txt").read().replace(",", " ").split()
    with open(f"{out}/{name}.tsv", "w") as f:
        for i in ids:
            f.write(f"{i}\t{man[i]['wav']}\n")
            refs[i] = man[i]["text"]
with open(f"{out}/long.tsv", "w") as f:
    for m in long_clips:
        f.write(f"{m['id']}\t{m['wav']}\n")
        refs[m["id"]] = m["text"]
json.dump(refs, open(f"{out}/refs.json", "w"))
PY
}

baselines() {
  local ids5 ids15 t moon
  ids5=$(cat "$STT/ids5.txt"); ids15=$(cat "$STT/ids15.txt")
  for t in 1 2; do
    moon="$PY $HERE/moonshine_stream_ort.py --model-dir $MOON --tokenizer $TOK --threads $t --tokens-per-s 6.5"
    stamp "moonshine t$t bench 5s";   $moon bench "$MAN" --ids "$ids5" --repeat 2 --out "$R/moonshine_t${t}_bench_5s.json"
    stamp "moonshine t$t bench 15s";  $moon bench "$MAN" --ids "$ids15" --repeat 2 --out "$R/moonshine_t${t}_bench_15s.json"
    stamp "moonshine t$t stream 5s";  $moon stream "$MAN" --ids "$ids5" --chunk 1.0 --max-segment 20 --out "$R/moonshine_t${t}_stream_5s.json"
    stamp "moonshine t$t stream 15s"; $moon stream "$MAN" --ids "$ids15" --chunk 1.0 --max-segment 20 --out "$R/moonshine_t${t}_stream_15s.json"
  done
  moon="$PY $HERE/moonshine_stream_ort.py --model-dir $MOON --tokenizer $TOK --threads 1 --tokens-per-s 6.5"
  stamp "moonshine t1 stream long"; $moon stream "$LONG" --chunk 1.0 --max-segment 20 --out "$R/moonshine_t1_stream_long.json"
  stamp "zipformer 5s";  $PY "$HERE/sherpa_zipformer_ort.py" --model-dir "$ZIP" "$MAN" --ids "$ids5" --repeat 2 --chunk 0.32 --out "$R/zipformer_5s.json"
  stamp "zipformer 15s"; $PY "$HERE/sherpa_zipformer_ort.py" --model-dir "$ZIP" "$MAN" --ids "$ids15" --repeat 2 --chunk 0.32 --out "$R/zipformer_15s.json"
}

for step in $STEPS; do
  case $step in
    lists)         lists ;;
    baselines)     baselines ;;
    file)          run file_b4_t1 en-es-it-pt --mode file --beam 4 --threads 1 --repeat 2 ;;
    file_greedy)   run file_b1_t1 en-es-it-pt --mode file --beam 1 --threads 1 --repeat 2 ;;
    file_t2)       run file_b4_t2 en-es-it-pt --mode file --beam 4 --threads 2 --repeat 2 ;;
    file_t4)       run file_b4_t4 en-es-it-pt --mode file --beam 4 --threads 4 --repeat 2 ;;
    file_ru)       run file_b4_t1_enruuk en-ru-uk --mode file --beam 4 --threads 1 --repeat 2 ;;
    file_dot)      TINYASR_KERNEL=dot run file_b4_t1_dot en-es-it-pt --mode file --beam 4 --threads 1 --repeat 2 ;;
    file_neon)     TINYASR_KERNEL=neon run file_b4_t1_neon en-es-it-pt --mode file --beam 4 --threads 1 --repeat 2 ;;
    stream)        run stream_b4_t1 en-es-it-pt --mode stream --chunk-ms 100 --beam 4 --threads 1 ;;
    stream_t2)     run stream_b4_t2 en-es-it-pt --mode stream --chunk-ms 100 --beam 4 --threads 2 ;;
    stream_low)    run stream_b4_t1_lowcpu en-es-it-pt --mode stream --chunk-ms 100 --beam 4 --threads 1 --low-cpu ;;
    stream_greedy) run stream_b1_t1 en-es-it-pt --mode stream --chunk-ms 100 --beam 1 --threads 1 ;;
    stream_ru)     run stream_b4_t1_enruuk en-ru-uk --mode stream --chunk-ms 100 --beam 4 --threads 1 ;;
    *) echo "unknown step $step" ;;
  esac
done
stamp "queue done"
