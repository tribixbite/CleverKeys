#!/usr/bin/env python3
"""Fetch small speech test sets that are NOT read audiobooks (2026-12-29).

LibriSpeech is clean read speech and one of the engines under test (Peel Listen 1) was trained on
it, so it cannot say how an engine behaves on ordinary speech. This script takes segments with
human transcripts from four public test splits through Hugging Face's dataset viewer API (no
token, no `datasets` package), and writes 16 kHz mono WAVs plus the list and reference files the
other STT research scripts read:

  podcast   fixie-ai/gigaspeech (xl/test), segments whose id starts with POD
  youtube   fixie-ai/gigaspeech (xl/test), segments whose id starts with YOU
  meeting   edinburghcstr/ami (ihm/test): headset microphones in project meetings
  earnings  distil-whisper/earnings22 (chunked/test): company earnings calls, many accents

and, for languages other than English (2026-12-30; not in the default --sets):

  mls-de, mls-es  facebook/multilingual_librispeech (german, spanish / test): read audiobooks
  cv-de, cv-es    fixie-ai/common_voice_17_0 (de, es / test): volunteers reading one sentence
                  into their own phone or computer microphone

  python3 fetch_realworld.py --out DIR [--per-set 40] [--sets podcast,meeting]

Output: DIR/wav/<set>/<id>.wav, DIR/lists/<set>.tsv (id TAB path), DIR/refs.json (id -> text),
DIR/picked.json (what was chosen and why it is reproducible).

Selection is fixed by the data, not by ear: rows are read in pages spread evenly over the split,
kept when they are 4-20 s long with at least 8 reference words and no non-speech tag, ordered by
the SHA-1 of their id, and taken in that order with at most two segments per recording (per
speaker for the meetings, which have only 16 recordings, for the audiobooks and for Common Voice).
Common Voice rows carry no duration, so there the length test is made on the downloaded clip,
in the same order, and a clip outside 4-20 s is deleted and the next one tried.
Needs ffmpeg on PATH.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import re
import subprocess
import sys
import time
import urllib.parse
import urllib.request
import wave
from dataclasses import dataclass
from pathlib import Path

API = "https://datasets-server.huggingface.co/rows"
PAGE = 100          # the viewer API's largest page
MIN_S, MAX_S = 4.0, 20.0
MIN_WORDS = 8
PER_RECORDING = 2

# GigaSpeech writes punctuation as tags; any other tag (<SIL>, <MUSIC>, <NOISE>, <OTHER>) marks a
# segment without a usable transcript.
GIGA_PUNCT = re.compile(r"<(COMMA|PERIOD|QUESTIONMARK|EXCLAMATIONPOINT)>")
ANY_TAG = re.compile(r"<[^>]+>")


@dataclass(frozen=True)
class Source:
    dataset: str
    config: str
    split: str
    text: str            # column holding the transcript
    begin: str           # "" when the rows carry no times: the downloaded clip is measured instead
    end: str
    id_cols: tuple[str, ...]
    group: str           # column naming the recording (or speaker) a segment was cut from
    id_prefix: str = ""  # keep only ids starting with this
    pages: int = 30
    id_is_path: bool = False  # the id column is a file path: use its name without the extension


SOURCES: dict[str, Source] = {
    "podcast": Source("fixie-ai/gigaspeech", "xl", "test", "text", "begin_time", "end_time",
                      ("segment_id",), "audio_id", "POD"),
    "youtube": Source("fixie-ai/gigaspeech", "xl", "test", "text", "begin_time", "end_time",
                      ("segment_id",), "audio_id", "YOU"),
    "meeting": Source("edinburghcstr/ami", "ihm", "test", "text", "begin_time", "end_time",
                      ("audio_id",), "speaker_id"),
    "earnings": Source("distil-whisper/earnings22", "chunked", "test", "transcription",
                       "start_ts", "end_ts", ("file_id", "segment_id"), "file_id"),
    "mls-de": Source("facebook/multilingual_librispeech", "german", "test", "transcript",
                     "begin_time", "end_time", ("id",), "speaker_id"),
    "mls-es": Source("facebook/multilingual_librispeech", "spanish", "test", "transcript",
                     "begin_time", "end_time", ("id",), "speaker_id"),
    "cv-de": Source("fixie-ai/common_voice_17_0", "de", "test", "sentence", "", "",
                    ("path",), "client_id", id_is_path=True),
    "cv-es": Source("fixie-ai/common_voice_17_0", "es", "test", "sentence", "", "",
                    ("path",), "client_id", id_is_path=True),
}
DEFAULT_SETS = ("podcast", "youtube", "meeting", "earnings")


def get_json(url: str, tries: int = 6) -> dict:
    """GET with retries: the viewer API answers 5xx while it warms a page up."""
    last: Exception | None = None
    for attempt in range(tries):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "python-urllib"})
            with urllib.request.urlopen(req, timeout=120) as r:
                return json.load(r)
        except Exception as e:  # noqa: BLE001 - network errors of every kind are retried
            last = e
            time.sleep(4 * (attempt + 1))
    raise RuntimeError(f"{url}: {last}")


def rows(src: Source, offset: int) -> dict:
    q = urllib.parse.urlencode({"dataset": src.dataset, "config": src.config, "split": src.split,
                                "offset": offset, "length": PAGE})
    return get_json(f"{API}?{q}")


def clean_text(src: Source, raw: str) -> str | None:
    """Reference text, or None when the segment has a non-speech tag."""
    t = GIGA_PUNCT.sub(" ", raw)
    if ANY_TAG.search(t):
        return None
    return " ".join(t.split())


def candidates(name: str, src: Source) -> tuple[list[dict], int]:
    total = rows(src, 0)["num_rows_total"]
    step = max(PAGE, (total - PAGE) // max(1, src.pages - 1))
    seen: dict[str, dict] = {}
    for p in range(src.pages):
        off = min(p * step, max(0, total - PAGE))
        for item in rows(src, off)["rows"]:
            r = item["row"]
            cid = "_".join(str(r[c]) for c in src.id_cols)
            if src.id_is_path:
                cid = Path(cid).stem
            if src.id_prefix and not cid.startswith(src.id_prefix):
                continue
            # None = not known yet; select() measures the clip after downloading it.
            seconds = float(r[src.end]) - float(r[src.begin]) if src.begin else None
            text = clean_text(src, r[src.text])
            if text is None or len(text.split()) < MIN_WORDS:
                continue
            if seconds is not None and not (MIN_S <= seconds <= MAX_S):
                continue
            seen[cid] = {"id": f"{name}-{cid}", "text": text,
                         "seconds": None if seconds is None else round(seconds, 2),
                         "group": str(r[src.group]), "src": r["audio"][0]["src"],
                         "offset": item["row_idx"]}
        print(f"  {name}: page {p + 1}/{src.pages}, {len(seen)} candidates", file=sys.stderr)
    return list(seen.values()), total


def wav_seconds(path: Path) -> float:
    with wave.open(str(path), "rb") as w:
        return w.getnframes() / w.getframerate()


def select(cands: list[dict], n: int, wav_dir: Path) -> list[dict]:
    """Take candidates in SHA-1 order, at most PER_RECORDING per group, and download each one.

    A candidate whose length the rows did not give is measured once downloaded; outside
    MIN_S..MAX_S it is deleted and does not count against its group.
    """
    order = sorted(cands, key=lambda c: hashlib.sha1(c["id"].encode()).hexdigest())
    per: dict[str, int] = {}
    out: list[dict] = []
    for c in order:
        if len(out) == n:
            break
        if per.get(c["group"], 0) >= PER_RECORDING:
            continue
        dest = wav_dir / f"{c['id']}.wav"
        if not dest.exists():
            # Convert next to the target and rename: a run killed mid-conversion must not leave
            # a short file that the next run trusts (and, for the sets measured here, rejects,
            # which would change the selection).
            part = dest.with_name(dest.stem + ".part.wav")
            download_wav(c["src"], part)
            part.replace(dest)
        if c["seconds"] is None:
            seconds = wav_seconds(dest)
            if not (MIN_S <= seconds <= MAX_S):
                dest.unlink()
                continue
            c = {**c, "seconds": round(seconds, 2)}
        per[c["group"]] = per.get(c["group"], 0) + 1
        out.append({**c, "wav": dest})
    return out


def download_wav(url: str, dest: Path) -> None:
    """Fetch one segment and convert it to 16 kHz mono 16-bit PCM."""
    raw = dest.with_suffix(".src")
    for attempt in range(5):
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "python-urllib"})
            with urllib.request.urlopen(req, timeout=120) as r:
                raw.write_bytes(r.read())
            break
        except Exception:  # noqa: BLE001
            if attempt == 4:
                raise
            time.sleep(3 * (attempt + 1))
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", str(raw), "-ac", "1", "-ar", "16000",
                    "-c:a", "pcm_s16le", str(dest)], check=True)
    raw.unlink()


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--out", required=True, type=Path)
    ap.add_argument("--per-set", type=int, default=40)
    ap.add_argument("--sets", default=",".join(DEFAULT_SETS))
    args = ap.parse_args()
    (args.out / "lists").mkdir(parents=True, exist_ok=True)
    refs_path = args.out / "refs.json"
    refs: dict[str, str] = json.loads(refs_path.read_text()) if refs_path.exists() else {}
    picked_path = args.out / "picked.json"
    picked: dict[str, dict] = json.loads(picked_path.read_text()) if picked_path.exists() else {}
    for name in args.sets.split(","):
        src = SOURCES[name]
        cands, total = candidates(name, src)
        wav_dir = args.out / "wav" / name
        wav_dir.mkdir(parents=True, exist_ok=True)
        chosen = select(cands, args.per_set, wav_dir)
        if len(chosen) < args.per_set:
            print(f"{name}: only {len(chosen)} of {args.per_set} segments passed", file=sys.stderr)
        lines = []
        for c in chosen:
            refs[c["id"]] = c["text"]
            lines.append(f"{c['id']}\t{c['wav'].resolve()}")
        (args.out / "lists" / f"{name}.tsv").write_text("\n".join(lines) + "\n")
        picked[name] = {
            "dataset": src.dataset, "config": src.config, "split": src.split, "rows_total": total,
            "candidates": len(cands), "audio_s": round(sum(c["seconds"] for c in chosen), 1),
            "ref_words": sum(len(c["text"].split()) for c in chosen),
            "recordings": len({c["group"] for c in chosen}),
            "segments": [{k: c[k] for k in ("id", "seconds", "group", "offset")} for c in chosen],
        }
        refs_path.write_text(json.dumps(refs, indent=0, ensure_ascii=False))
        picked_path.write_text(json.dumps(picked, indent=1))
        print(f"{name}: {len(chosen)} segments, {picked[name]['audio_s']} s, "
              f"{picked[name]['ref_words']} reference words, {picked[name]['recordings']} recordings")


if __name__ == "__main__":
    main()
