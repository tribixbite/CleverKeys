#!/usr/bin/env python3
"""Score tinyasr-bench result files (2026-12-29) with the same WER code as every other engine in
docs/research/2026-10-28-stt-engine-deep-dive.md (`asr_metrics.py`, the basic normaliser).

  python3 tinyasr_score.py --refs refs.json [--show] [--json summary.json] result.jsonl...

`refs.json` maps clip id to its reference text. One summary line per result file; `--show`
also prints every clip whose hypothesis differs from its reference after normalisation.
"""
from __future__ import annotations

import argparse
import json
import os
import statistics
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from asr_metrics import NORMALISER_NAME, EditCounts, normalise, wer_of  # noqa: E402


def load(path: str) -> tuple[dict, list[dict], dict]:
    """Return (run header, clip records, end record) of one tinyasr-bench JSONL file."""
    run, clips, end = {}, [], {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            rec = json.loads(line)
            {"run": run, "end": end}.get(rec["kind"], {}).update(rec)
            if rec["kind"] == "clip":
                clips.append(rec)
    return run, clips, end


def summarise(path: str, refs: dict[str, str], show: bool) -> dict:
    run, clips, end = load(path)
    total = EditCounts(0, 0, 0, 0)
    wrong: list[tuple[str, EditCounts, str, str]] = []
    for c in clips:
        counts = wer_of(refs[c["id"]], c["text"])
        total = total + counts
        if counts.errors:
            wrong.append((c["id"], counts, refs[c["id"]], c["text"]))
    audio = sum(c["seconds"] for c in clips)
    out = {
        "file": os.path.basename(path),
        "mode": run.get("mode"), "threads": run.get("threads"), "beam": run.get("beam"),
        "chunk_ms": run.get("chunk_ms"), "low_cpu": run.get("low_cpu"),
        "clips": len(clips), "audio_s": round(audio, 1),
        "ref_words": total.reference_words, "errors": total.errors,
        "S": total.substitutions, "D": total.deletions, "I": total.insertions,
        "wer_pct": round(100 * total.wer, 2),
        "rtf_total": round(sum(c["total_ms"] for c in clips) / 1000 / audio, 4) if audio else None,
        "rtf_median": round(statistics.median(c["rtf"] for c in clips), 4) if clips else None,
        "load_ms": run.get("load_ms"),
        "rss_after_load_mb": round(run.get("rss_after_load_kb", 0) / 1024, 1),
        "rss_peak_mb": round(end.get("rss_peak_kb", 0) / 1024, 1),
    }
    if run.get("mode") == "file":
        out["clip_ms_median"] = statistics.median(c["total_ms"] for c in clips)
    else:
        out.update({
            "push_ms_median_of_medians": statistics.median(c["push_ms_median"] for c in clips),
            "push_ms_p95_median": statistics.median(c["push_ms_p95"] for c in clips),
            "push_ms_max": max(c["push_ms_max"] for c in clips),
            "finish_ms_median": statistics.median(c["finish_ms"] for c in clips),
            "finish_ms_max": max(c["finish_ms"] for c in clips),
            "final_after_stop_ms_median": statistics.median(c["final_after_stop_ms"] for c in clips),
            "final_after_stop_ms_max": max(c["final_after_stop_ms"] for c in clips),
            "lag_ms_max": max(c["lag_ms_max"] for c in clips),
            "lag_ms_mean": round(statistics.mean(c["lag_ms_mean"] for c in clips), 1),
            "first_text_s_median": statistics.median(c["first_text_s"] for c in clips if c["first_text_s"] is not None),
            "updates": sum(c["updates"] for c in clips),
            "retracted_words": sum(c["retracted_words"] for c in clips),
            "retracted_per_ref_word": round(sum(c["retracted_words"] for c in clips) / max(1, total.reference_words), 3),
        })
    print(json.dumps(out))
    if show:
        for cid, counts, ref, hyp in wrong:
            print(f"  {cid}: S{counts.substitutions} D{counts.deletions} I{counts.insertions}")
            print(f"    ref: {' '.join(normalise(ref))}")
            print(f"    hyp: {' '.join(normalise(hyp))}")
            print(f"    raw: {hyp}")
    return out


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--refs", required=True)
    ap.add_argument("--show", action="store_true")
    ap.add_argument("--json", help="write all summaries to this file")
    ap.add_argument("results", nargs="+")
    args = ap.parse_args()
    with open(args.refs, encoding="utf-8") as f:
        refs = json.load(f)
    print(f"# normaliser: {NORMALISER_NAME}")
    rows = [summarise(p, refs, args.show) for p in args.results]
    if args.json:
        with open(args.json, "w", encoding="utf-8") as f:
            json.dump(rows, f, indent=1)


if __name__ == "__main__":
    main()
