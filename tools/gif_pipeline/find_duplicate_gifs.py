#!/usr/bin/env python3
"""
Find the same GIF under different links by its pictures (Tenor, Klipy and uploads carry many twice).

Each GIF gets difference hashes of up to 24 frames. A GIF is a duplicate when most of its frames
nearly equal frames of another one: a published GIF, or a new one that is kept. The limits are strict
on purpose, so that the same scene with another caption stays (checked by eye on 64 pairs, 2026-12-30).

Usage:
  python find_duplicate_gifs.py --published old/*.zip --new new/*.zip \\
      --metadata processed/metadata --output duplicates.txt
"""

import argparse
import io
import json
import re
import zipfile
from collections import Counter, defaultdict
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path
from typing import Dict, List, Optional, Set, Tuple

import numpy as np
from PIL import Image

FRAMES = 24
MIN_CONTRAST = 8  # flatter frames (black, white, fades) look like each other
MAX_FRAME_DISTANCE = 44  # of 256 bits: worth counting at all
MAX_MEDIAN_DISTANCE = 12  # another caption already gives 14 to 26
MIN_SHARED = 0.7


def fingerprint(entry: Tuple[Path, str]) -> Optional[Tuple[int, np.ndarray]]:
    """(gif id, one 256-bit row per usable frame) of one picture in a pack; None when unreadable."""
    pack, name = entry
    try:
        with zipfile.ZipFile(pack) as z:
            image = Image.open(io.BytesIO(z.read(name)))
        count = getattr(image, "n_frames", 1)
        rows = []
        for index in sorted({round(x) for x in np.linspace(0, count - 1, min(count, FRAMES))}):
            image.seek(index)
            frame = image.convert("RGBA")
            flat = Image.new("RGBA", frame.size, (128, 128, 128, 255))
            flat.alpha_composite(frame)
            grey = np.asarray(flat.convert("L").resize((17, 16), Image.Resampling.BILINEAR), dtype=np.int16)
            if grey.std() >= MIN_CONTRAST:
                rows.append(np.packbits(grey[:, 1:] > grey[:, :-1]))
        match = re.search(r"(\d+)\.webp$", name)
        return int(match[1]), np.array(rows, dtype=np.uint8).reshape(-1, 32)
    except (OSError, ValueError, TypeError):
        return None


def fingerprints(packs: List[Path], workers: int) -> Tuple[np.ndarray, np.ndarray]:
    """All frames of [packs]: the GIF id of each, and its hash as four 64-bit words."""
    entries = [(p, n) for p in packs for n in zipfile.ZipFile(p).namelist() if re.match(r"full/\d+/\d+\.webp$", n)]
    with ProcessPoolExecutor(workers) as pool:
        found = [r for r in pool.map(fingerprint, entries, chunksize=16) if r and len(r[1])]
    ids = np.concatenate([np.full(len(h), i) for i, h in found])
    return ids, np.ascontiguousarray(np.concatenate([h for _, h in found])).view(np.uint64)


def closest_frames(args: Tuple[np.ndarray, np.ndarray, np.ndarray, int]) -> List[Tuple[int, int, int]]:
    """(frame index, other gif id, distance) for every near frame of one block of new frames."""
    block, all_ids, all_hashes, offset = args
    out = []
    for start in range(0, len(block), 64):
        part = block[start:start + 64]
        distance = np.zeros((len(part), len(all_hashes)), np.uint16)
        for word in range(4):
            distance += np.bitwise_count(part[:, word, None] ^ all_hashes[None, :, word])
        for row, column in zip(*np.nonzero(distance <= MAX_FRAME_DISTANCE)):
            out.append((offset + start + int(row), int(all_ids[column]), int(distance[row, column])))
    return out


def same_gifs(new_ids: np.ndarray, new: np.ndarray, all_ids: np.ndarray, all_hashes: np.ndarray,
              workers: int) -> Dict[int, Set[int]]:
    """For each new GIF the GIFs it equals, by the limits above."""
    near: Dict[Tuple[int, int], Dict[int, int]] = defaultdict(dict)
    blocks = [(new[i:i + 2000], all_ids, all_hashes, i) for i in range(0, len(new), 2000)]
    with ProcessPoolExecutor(workers) as pool:
        for part in pool.map(closest_frames, blocks):
            for frame, other, distance in part:
                gif = int(new_ids[frame])
                if gif != other:
                    seen = near[(gif, other)]
                    seen[frame] = min(distance, seen.get(frame, 256))
    frames = Counter(new_ids.tolist())
    same: Dict[int, Set[int]] = defaultdict(set)
    for (gif, other), seen in near.items():
        if len(seen) >= MIN_SHARED * frames[gif] and np.median(list(seen.values())) <= MAX_MEDIAN_DISTANCE:
            same[gif].add(other)
    return same


def main():
    parser = argparse.ArgumentParser(description="List new GIFs that repeat a published or another new one")
    parser.add_argument("--published", type=Path, nargs="+", required=True, help="Packs already published")
    parser.add_argument("--new", type=Path, nargs="+", required=True, help="Packs to check")
    parser.add_argument("--metadata", type=Path, required=True, help="metadata/ written by build_discord_pack.py")
    parser.add_argument("--output", type=Path, required=True, help="Links to leave out, one per line")
    parser.add_argument("--workers", type=int, default=4)
    args = parser.parse_args()

    old_ids, old = fingerprints(args.published, args.workers)
    new_ids, new = fingerprints(args.new, args.workers)
    same = same_gifs(new_ids, new, np.concatenate([old_ids, new_ids]), np.concatenate([old, new]), args.workers)

    published = set(old_ids.tolist())
    ids = sorted(set(new_ids.tolist()))
    meta = {i: json.loads((args.metadata / f"{i}.json").read_text()) for i in ids}
    linked = defaultdict(set)
    for gif, others in same.items():
        for other in others:
            linked[gif].add(other)
            linked[other].add(gif)

    # Of equal new GIFs the one with a searchable name stays, then the most posted.
    kept: Set[int] = set()
    drop: List[int] = []
    repeats_published = 0
    for gif in sorted(ids, key=lambda i: (not meta[i]["description"], -meta[i]["usage_count"], i)):
        if same.get(gif, set()) & published:
            repeats_published += 1
            drop.append(gif)
        elif linked[gif] & kept:
            drop.append(gif)
        else:
            kept.add(gif)
    args.output.write_text("".join(meta[i]["url"] + "\n" for i in sorted(drop)))
    print(f"{len(ids)} new GIFs: {repeats_published} repeat a published one, "
          f"{len(drop) - repeats_published} another new one, {len(kept)} stay")


if __name__ == "__main__":
    main()
