#!/usr/bin/env python3
"""Zip a local transducer model directory into a voice pack for TESTS ONLY.

    python3 scripts/research/stt/build_transducer_test_pack.py <model dir> <out.zip> \
        [--id en-transducer-test] [--language en] [--name "..."]

<model dir> holds what `OfflineTransducerEngine` loads: encoder.onnx, decoder.onnx,
joiner.onnx, tokens.txt and transducer.json (the layout of
`~/.cache/cleverkeys-test/transducer-pack/`; other files there are ignored).

The result is a format-1 voice pack (docs/specs/voice-input.md "Voice pack format") naming the
engine `zipformer-transducer-offline` version 1, for `VoiceEngineDeviceBenchmark -e voicePack`
on a test phone. It is NOT a publishable pack: it carries no upstream LICENSE, pins no upstream
revision and its NOTICE says so. The published packs come from `scripts/build_voice_pack.py`.

The publishable Peel pack (pinned upstream revision and hashes, Apache-2.0 LICENSE and NOTICE)
is `scripts/build_voice_pack.py --variant peel-listen-1`; its five engine files are byte for
byte the ones this script packs from `~/.cache/cleverkeys-test/transducer-pack/`.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import zipfile
from pathlib import Path

ENGINE_ID = "zipformer-transducer-offline"
ENGINE_VERSION = 1
MODEL_FILES = ("encoder.onnx", "decoder.onnx", "joiner.onnx", "tokens.txt", "transducer.json")

# The app's caps (VoicePackManifest): checked here so a pack the importer would refuse is
# refused before it is copied to a phone.
MAX_FILE_BYTES = 128 * 1024 * 1024
MAX_TOTAL_BYTES = 256 * 1024 * 1024
ZIP_TIME = (2026, 12, 30, 0, 0, 0)


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("model_dir", type=Path)
    ap.add_argument("out", type=Path)
    ap.add_argument("--id", default="en-transducer-test")
    ap.add_argument("--language", default="en")
    ap.add_argument("--name", default="English — transducer test pack (local, not for distribution)")
    args = ap.parse_args()

    missing = [n for n in MODEL_FILES if not (args.model_dir / n).is_file()]
    if missing:
        raise SystemExit(f"{args.model_dir} is missing {missing}")
    # Fail here, not on the phone, when the engine's own file is not JSON.
    json.loads((args.model_dir / "transducer.json").read_text(encoding="utf-8"))

    files = []
    for n in MODEL_FILES:
        p = args.model_dir / n
        size = p.stat().st_size
        if not 0 < size <= MAX_FILE_BYTES:
            raise SystemExit(f"{n}: {size:,} bytes is outside the importer's per-file cap")
        files.append({"path": n, "sha256": sha256(p), "size": size})
    total = sum(f["size"] for f in files)
    if total > MAX_TOTAL_BYTES:
        raise SystemExit(f"{total:,} bytes exceed the importer's total cap")

    manifest = {
        "kind": "voice",
        "format": 1,
        "id": args.id,
        "name": args.name,
        "version": 1,
        "engine": {"id": ENGINE_ID, "version": ENGINE_VERSION},
        "languages": [args.language],
        "sampleRate": 16000,
        "minAppVersionCode": 0,
        "files": files,
        "license": "see the model's upstream repository",
        "attribution": "Local test pack built from files on the developer's machine; not for distribution.",
        "source": "local",
    }
    notice = (
        "Local test pack for CleverKeys' transducer voice engine.\n"
        "Built by scripts/research/stt/build_transducer_test_pack.py from model files on the\n"
        "developer's machine. Not for distribution: it carries no upstream licence text.\n"
    )

    args.out.parent.mkdir(parents=True, exist_ok=True)
    tmp = args.out.with_suffix(".zip.part")
    with zipfile.ZipFile(tmp, "w") as z:
        members: list[tuple[str, bytes | Path]] = [
            ("manifest.json", (json.dumps(manifest, indent=2, ensure_ascii=False) + "\n").encode("utf-8")),
            ("NOTICE.txt", notice.encode("utf-8")),
        ] + [(n, args.model_dir / n) for n in MODEL_FILES]
        for name, content in members:
            info = zipfile.ZipInfo(name, date_time=ZIP_TIME)
            info.external_attr = 0o644 << 16
            # Quantised graphs barely deflate; text does.
            info.compress_type = zipfile.ZIP_STORED if name.endswith(".onnx") else zipfile.ZIP_DEFLATED
            z.writestr(info, content.read_bytes() if isinstance(content, Path) else content)
    os.replace(tmp, args.out)

    # Read it back the way the importer does: every listed file present with its size and hash.
    with zipfile.ZipFile(args.out) as z:
        m = json.loads(z.read("manifest.json"))
        for f in m["files"]:
            data = z.read(f["path"])
            assert len(data) == f["size"] and hashlib.sha256(data).hexdigest() == f["sha256"], f["path"]
    print(f"wrote {args.out} ({args.out.stat().st_size:,} B zip, {total:,} B of model files)")


if __name__ == "__main__":
    main()
