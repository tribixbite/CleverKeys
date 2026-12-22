"""Move the per-clip voice screenshots out of the tree into shots.tar (maintainer, 2026-12-21:
the data folder had grown to 33 MB). Kept in the tree: the keyboard, setup, consent-sheet and
popup screenshots (names not starting with `voice-`), and the voice-clip screenshots of the
scored rows that document a failure (empty field or focus lost). Everything else under
*/shots/ and */*/shots/ (JPEG copies; full-size PNGs are never tracked) goes into shots.tar,
built deterministically (sorted names, fixed mtime, owner 0); JPEG does not compress, so plain
tar. Superseded (2026-12-21, coordinator): no tar; the moved shots are kept outside the
repository with a sha256 manifest, and the kept ones are downscaled. Usage, from the data folder: python3 -I ../../../scripts/kb-bench/analysis/pack_shots.py [--apply]
Without --apply it only prints what it would do."""
import json, subprocess, sys
from pathlib import Path

apply = "--apply" in sys.argv
data = Path.cwd()
keep, move = [], []
failures = set()
for ph in sorted(p for p in data.iterdir() if p.is_dir()):
    for f in ph.glob("voice-*.jsonl"):
        for l in f.read_text().splitlines():
            r = json.loads(l)
            if "screenshot" in r and (r.get("focus_lost") or ("field" in r and not r["field"].strip())):
                failures.add(str(Path(ph.name) / r["screenshot"]))
for jpg in sorted(list(data.glob("*/shots/*.jpg")) + list(data.glob("*/*/shots/*.jpg"))):
    rel = jpg.relative_to(data)
    top_level = len(rel.parts) == 3                      # <phone>/shots/<file>
    if top_level and (not rel.name.startswith("voice-") or str(rel) in failures):
        keep.append(rel)
    else:
        move.append(rel)
print(f"keep {len(keep)} ({sum((data / r).stat().st_size for r in keep) / 1e6:.1f} MB), "
      f"move out of the repository {len(move)} ({sum((data / r).stat().st_size for r in move) / 1e6:.1f} MB)")
ARCHIVE = Path.home() / "archive/cleverkeys-bench/2026-12-21"
if apply:
    import hashlib, shutil
    from PIL import Image
    # 1) the moved shots leave the repository: copied to ARCHIVE (outside the repo), then
    #    removed here; shots-manifest.txt (path, size, sha256) is what stays in the repo
    lines = []
    for rel in move:
        src = data / rel
        b = src.read_bytes()
        dst = ARCHIVE / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        dst.write_bytes(b)
        lines.append(f"{rel}\t{len(b)}\t{hashlib.sha256(b).hexdigest()}")
        src.unlink()
    man = data / "shots-manifest.txt"
    old = man.read_text().splitlines()[3:] if man.exists() else []
    allines = sorted(set(old) | set(lines))
    man.write_text("# Screenshots kept outside the repository (path, bytes, sha256), relative to this folder.\n"
                   f"# Full set: {ARCHIVE} on the bench host (2026-12-21). Verify a copy with\n"
                   "#   awk -F'\\t' '!/^#/{print $3\"  \"$1}' shots-manifest.txt | sha256sum -c\n"
                   + "\n".join(allines) + "\n")
    shutil.copy2(man, ARCHIVE / "shots-manifest.txt")
    # 2) the kept shots: at most 720 px on the long side, JPEG quality 70, only when smaller
    before = after = 0
    for rel in keep:
        f = data / rel
        before += f.stat().st_size
        im = Image.open(f)
        sc = min(1.0, 720 / max(im.size))
        tmp = f.with_suffix(".tmp.jpg")
        im.convert("RGB").resize((round(im.size[0] * sc), round(im.size[1] * sc))).save(tmp, quality=70)
        if tmp.stat().st_size < f.stat().st_size:
            tmp.replace(f)
        else:
            tmp.unlink()
        after += f.stat().st_size
    print(f"moved {len(move)} to {ARCHIVE}; kept {len(keep)} downscaled: {before / 1e6:.2f} MB -> {after / 1e6:.2f} MB")
