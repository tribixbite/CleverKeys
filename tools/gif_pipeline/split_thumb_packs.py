#!/usr/bin/env python3
"""
Cut the published thumbnail packs into packs that CleverKeys 2.0.0 can import.

2.0.0 refuses a ZIP with more than 20,000 files (GH #152). manifest.json and pack.db count too,
so a pack holds at most 19,998 GIFs. This works from the published ZIPs alone; the original GIF
collection is not needed. Output packs get new pack ids: a reused id with other contents would
replace an installed pack and drop its GIFs.

Usage:
  split_thumb_packs.py --packs DIR --out DIR
DIR must hold thumbs-all-130k.zip, thumbs-positive.zip, thumbs-negative.zip, thumbs-popular-25k.zip.
Only the first is still published; the others were replaced by this output (2026-12-28), copies are
in ~/.cache/cleverkeys-test/gif-pack-sources on the dev phone.
"""

import argparse
import json
import sqlite3
import tempfile
import zipfile
from pathlib import Path
from typing import Dict, List, Set, Tuple

MAX_ENTRIES = 20_000
MAX_GIFS = MAX_ENTRIES - 2  # manifest.json and pack.db

# source pack -> ordered (suffix, title, category names); a GIF goes to the theme most of its
# labels fall in (the first on a tie) and one without any of these labels goes to "more".
THEMES: Dict[str, List[Tuple[str, str, Set[str]]]] = {
    "positive": [
        ("happy", "Happy, Excited", {"Happy", "Excited"}),
        ("love", "Love, Proud, Approve", {"Love", "Proud", "Approve"}),
    ],
    "negative": [
        ("sad", "Sad, Scared, Sorry", {"Sad", "Scared", "Sorry", "Ashamed"}),
        ("angry", "Angry, Disgusted", {"Angry", "Disgusted"}),
    ],
}


def thumb_ids(source: zipfile.ZipFile) -> List[int]:
    """GIF ids in ZIP order, which build_all_packs.py writes most popular first."""
    return [int(Path(n).stem) for n in source.namelist() if n.startswith("thumbs/") and n.endswith(".webp")]


def read_db(source: zipfile.ZipFile, work: Path) -> Path:
    """Extract the pack's database to a scratch file."""
    path = work / f"{Path(source.filename).stem}.db"
    path.write_bytes(source.read("pack.db"))
    return path


def write_pack(source: zipfile.ZipFile, db: Path, out: Path, pack_id: str, title: str, ids: List[int]) -> None:
    """Write one pack holding exactly `ids`, in the given order."""
    if not 0 < len(ids) <= MAX_GIFS:
        raise SystemExit(f"{pack_id}: {len(ids)} GIFs, allowed 1 to {MAX_GIFS}")
    with tempfile.TemporaryDirectory(dir=out) as tmp:
        part_db = Path(tmp) / "pack.db"
        part_db.write_bytes(db.read_bytes())
        con = sqlite3.connect(part_db)
        con.execute("CREATE TEMP TABLE keep(id INTEGER PRIMARY KEY)")
        con.executemany("INSERT INTO keep VALUES (?)", ((i,) for i in ids))
        con.execute("DELETE FROM gif_category_map WHERE gif_id NOT IN (SELECT id FROM keep)")
        con.execute("DELETE FROM gifs WHERE gif_id NOT IN (SELECT id FROM keep)")
        con.commit()
        rows = con.execute("SELECT COUNT(*) FROM gifs").fetchone()[0]
        con.execute("VACUUM")
        con.close()
        if rows != len(ids):
            raise SystemExit(f"{pack_id}: {len(ids)} thumbnails but {rows} database rows")
        manifest = {"pack_id": pack_id, "name": title, "version": 1, "gif_count": len(ids), "description": ""}
        target = out / f"{pack_id}.zip"
        with zipfile.ZipFile(target, "w", zipfile.ZIP_STORED) as z:
            z.writestr(zipfile.ZipInfo("manifest.json"), json.dumps(manifest, separators=(",", ":")))
            z.writestr(zipfile.ZipInfo("pack.db"), part_db.read_bytes())
            for i in ids:
                name = f"thumbs/{i // 1000:03d}/{i:06d}.webp"
                z.writestr(zipfile.ZipInfo(name), source.read(name))
        with zipfile.ZipFile(target) as z:
            entries = len(z.namelist())
        print(f"{target.name:28} {len(ids):6} GIFs {entries:6} files {target.stat().st_size / 1e6:6.1f} MB")


def split_by_theme(ids: List[int], db: Path, kind: str) -> List[Tuple[str, str, List[int]]]:
    """Sort a category pack's GIFs into its themes plus "more"."""
    con = sqlite3.connect(db)
    labels: Dict[int, Set[str]] = {}
    for gif, name in con.execute("SELECT gif_id, name FROM gif_category_map JOIN categories USING (category_id)"):
        labels.setdefault(gif, set()).add(name)
    con.close()
    themes = THEMES[kind]
    parts: Dict[str, List[int]] = {suffix: [] for suffix, _, _ in themes}
    parts["more"] = []
    for i in ids:
        hits = [len(labels.get(i, set()) & names) for _, _, names in themes]
        parts[themes[hits.index(max(hits))][0] if max(hits) else "more"].append(i)
    titles = {suffix: title for suffix, title, _ in themes}
    titles["more"] = f"More {kind.capitalize()}"
    return [(f"thumbs-{kind}-{s}", f"Thumbs {titles[s]}", p) for s, p in parts.items()]


def main() -> None:
    parser = argparse.ArgumentParser(description="Cut thumbnail packs to at most 20,000 files each")
    parser.add_argument("--packs", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.out) as tmp:
        work = Path(tmp)
        for kind in THEMES:
            with zipfile.ZipFile(args.packs / f"thumbs-{kind}.zip") as src:
                db, ids = read_db(src, work), thumb_ids(src)
                parts = split_by_theme(ids, db, kind)
                if sorted(i for _, _, p in parts for i in p) != sorted(ids):
                    raise SystemExit(f"{kind}: the parts do not add up to the source pack")
                for pack_id, title, part in parts:
                    write_pack(src, db, args.out, pack_id, title, part)
        with zipfile.ZipFile(args.packs / "thumbs-popular-25k.zip") as src:
            write_pack(src, read_db(src, work), args.out, "thumbs-popular", "Thumbs Popular", thumb_ids(src)[:MAX_GIFS])
        with zipfile.ZipFile(args.packs / "thumbs-all-130k.zip") as src:
            db, ids = read_db(src, work), sorted(thumb_ids(src))
            count = -(-len(ids) // MAX_GIFS)
            size = -(-len(ids) // count)
            for n in range(count):
                write_pack(src, db, args.out, f"thumbs-part-{n + 1}-of-{count}", f"Thumbs Part {n + 1} of {count}",
                           ids[n * size:(n + 1) * size])


if __name__ == "__main__":
    main()
