#!/usr/bin/env python3
"""Build a CleverKeys voice pack: Moonshine v2 streaming English (tiny, or the optional small),
or, for the offline transducer engine, Peel Listen 1 English or one language of TinyASR.

Output (never committed): build/voicepacks/voicepack-moonshine-v2-{tiny,small}-en.zip,
voicepack-peel-listen-1-en.zip or voicepack-tinyasr-<language>.zip, each with a .sha256.
Spec: docs/specs/voice-input.md ("Voice pack format", manifest format 1).

The text below describes the Moonshine packs; "Peel Listen 1" and "TinyASR"
further down say what differs.

What it does
------------
1. Downloads the official quantised ORT graphs of Moonshine v2 "<size>-streaming" English from the
   Moonshine Voice asset mirror on Hugging Face at a PINNED revision, plus the upstream LICENSE
   from the moonshine-ai/moonshine GitHub repository at a pinned commit (cache:
   ~/.cache/cleverkeys-voice/, override with --cache).
2. Verifies every file's size and sha256 against the values pinned below (an upstream change or
   a corrupt download stops the build; nothing is re-hashed "to whatever arrived").
3. Writes manifest.json (kind "voice", format 1, engine moonshine-v2-streaming v1, the files
   with sha256 + size), LICENSE (upstream text) and NOTICE.txt (provenance + MIT notice).
4. Zips them with deterministic member order and timestamps, so the same inputs give the same
   bytes and the same sha256.
5. Re-reads the ZIP and checks every member against the manifest (what the app's importer does).

The files are redistributed unmodified. The weights and the runtime they come from are MIT
(LICENSE section 1: "all streaming speech-to-text models ... are MIT"); CleverKeys' Kotlin
runtime (stt/moonshine/) is a port of the MIT runtime core/moonshine-streaming-model.cpp.

Peel Listen 1 (--variant peel-listen-1)
---------------------------------------
For the engine `zipformer-transducer-offline` (stt/transducer/), which is on a research branch and
in no release: no app that users have can load this pack yet. The three graphs and tokens.txt come
from the Hugging Face repository BananaPeelLabs/peel-listen-1 (directory 46mb) at a pinned
revision, with the repository's LICENSE (Apache License 2.0; it has no NOTICE file). Their bytes
are unchanged; the graphs are renamed (`encoder.int8.onnx` becomes `encoder.onnx`, and so on)
because the engine loads fixed names. `transducer.json` is written here: it is CleverKeys' own
description of the graphs, not an upstream file. NOTICE.txt states all of this, which is what
section 4 of the Apache License asks of a redistribution.

TinyASR (--variant tinyasr-<language>)
--------------------------------------
For version 2 of the same engine: these graphs need the search loop that version added, and an app
with version 1 refuses the pack. The graphs and tokens.txt come from sherpa-onnx's exports on
Hugging Face, `csukuangfj/sherpa-onnx-tiny-asr-{zipformer,zapformer}-<language>-int8`, one
repository and one pinned revision a language; every size and sha256 is in tinyasr_pins.json beside
this script, for all 16 exported languages. Renames and transducer.json as for Peel.

Licence: each repository's LICENSE file is the GPL-3.0 text, while its model card and the encoder's
own metadata say Apache-2.0, as the model's authors do since 2026-12-29. The pack declares GPL-3.0
and carries both texts (LICENSE, and LICENSE-APACHE-2.0.txt from the authors' repository), so it
meets either; NOTICE.txt says all of this.

Eleven languages build: en es it pt de fr ko lt lv kk ky. For each, the graphs' shapes were read
and the repository's own test clips decoded with scripts/research/stt/tinyasr_onnx_ref.py. Five do
not: ja, zh-hans, zh-hant, th, lo (see TINYASR_WITHOUT_WORD_SPACES).

--fetch-export <language> only fills the cache: every pinned file of one language's export, its
test clips included, size and sha256 checked. The engine tests read the clips (and the Japanese
graphs) from there; no pack ever holds a clip.

Usage
-----
    python3 scripts/build_voice_pack.py            # download (if needed), verify, build (tiny)
    python3 scripts/build_voice_pack.py --variant small   # the optional, more accurate pack
    python3 scripts/build_voice_pack.py --variant peel-listen-1   # Peel, for the transducer engine
    python3 scripts/build_voice_pack.py --variant tinyasr-es      # Spanish, for the same engine
    python3 scripts/build_voice_pack.py --fetch-export es         # its graphs and test clips, no pack
    python3 scripts/build_voice_pack.py --offline  # cache only; fail if a file is missing
    python3 scripts/build_voice_pack.py --from-dir <dir>  # take the files from a local dir
                                                   # (still verified against the pins; the
                                                   # transducer graphs under either name)
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
import time
import urllib.request
import zipfile
from dataclasses import dataclass, field
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent

# --- upstream pins (verified 2026-10-29) -------------------------------------------------------
HF_REPO = "moonshine-ai/moonshine-voice-assets"
HF_REVISION = "0bf2f2e5aff22e6fbba4300b00a4e00bbc4f8aae"  # main @ 2026-08-21T17:04:19Z
HF_TREE_BASE = f"https://huggingface.co/{HF_REPO}/tree/{HF_REVISION}"
HF_RESOLVE_BASE = f"https://huggingface.co/{HF_REPO}/resolve/{HF_REVISION}"

GH_REPO = "moonshine-ai/moonshine"
GH_COMMIT = "234f60faa0eb388b01cdf7e60aca232af37aefda"  # main @ 2026-08-24T21:24:51Z
LICENSE_URL = f"https://raw.githubusercontent.com/{GH_REPO}/{GH_COMMIT}/LICENSE"

# Upstream LICENSE at GH_COMMIT (GitHub blob 53cade1c…): MIT section 1 + the Community License
# section 2 that covers only legacy non-streaming non-English models.
LICENSE_SIZE = 14_180
LICENSE_SHA256 = "fa7d1174dd8af6a7cd280be20b80d10095ed4c19b5b20b61a7715c3ad790dc5f"

ENGINE_ID = "moonshine-v2-streaming"
ENGINE_VERSION = 1


@dataclass(frozen=True)
class Variant:
    """One Moonshine v2 streaming size: where its files live upstream and the pack it becomes."""

    size: str  # "tiny" / "small": the upstream directory and every name below derive from it
    copyright_year: int
    # name -> (size, sha256). LFS files' sha256 equal the Hub's LFS oid; the two small non-LFS
    # files (frontend.model.ort, streaming_config.json) are hashed from the download.
    files: dict[str, tuple[int, str]]
    zip_time: tuple[int, int, int, int, int, int]  # fixed member timestamp → reproducible bytes

    @property
    def subdir(self) -> str:
        return f"model/{self.size}-streaming-en/quantized_26_08_21"

    @property
    def tree_url(self) -> str:
        return f"{HF_TREE_BASE}/{self.subdir}"

    @property
    def pack_id(self) -> str:
        return f"en-moonshine2-{self.size}"

    @property
    def pack_name(self) -> str:
        return f"English — Moonshine v2 {self.size} (streaming)"

    @property
    def out_name(self) -> str:
        return f"voicepack-moonshine-v2-{self.size}-en.zip"

    @property
    def model_label(self) -> str:
        return f"Moonshine v2 {self.size}-streaming English"

    @property
    def attribution(self) -> str:
        return (
            f"{self.model_label}, (c) {self.copyright_year} Useful Sensors, Inc. (dba Moonshine AI), "
            "MIT License. Unmodified quantised ONNX Runtime graphs and tokenizer from the Moonshine "
            "Voice assets; see NOTICE.txt."
        )


VARIANTS: dict[str, Variant] = {
    # The shipped pack (verified 2026-10-29). Its zip sha256 33ec8c87… is pinned in
    # docs/specs/voice-input.md, so nothing here may change its bytes.
    "tiny": Variant(
        size="tiny",
        copyright_year=2025,
        files={
            "frontend.model.ort": (23_344, "5121b561417b638afce0c6c31b760e37c93cf97f80d9b0031aad1fe7b6f25d61"),
            "frontend.weights.ort": (2_093_464, "217da24ac6f522ebf02da8ef288e77d1ac68d50d4a6821433182e4fbf4204bbd"),
            "encoder.ort": (7_675_440, "a8414e1a5dedf9f2093d7680601dd8a9b0433e7020260eafe0e370ead91134ca"),
            "adapter.ort": (1_319_664, "22ecc949e146c49667fda28d102d4e30749a107dc88a396292aa8f277ef1347c"),
            "cross_kv.ort": (1_287_544, "143a36667b8d05fd9d04e8c337b7ee121f37ef299aea6b3d82bdb3d3401950b4"),
            "decoder_kv.ort": (32_583_720, "8852553f312adb6c9aa4d17418015049b30f412209ee569d336548c0044627de"),
            "tokenizer.bin": (249_974, "6884b35fd6377d4c4d32336a0bc152f36b64d1e45b6503683cdc238250a8472d"),
            "streaming_config.json": (509, "74fe5ddebd63b17caf59e8a3b18c17547ff7bce1642050edbb1c3962674f8950"),
        },
        zip_time=(2026, 10, 29, 0, 0, 0),
    ),
    # Optional "accurate" pack (verified 2026-11-05 against the Hub's tree API at HF_REVISION;
    # the decoder, 78.1 MiB, is the largest file and the total, 135.7 MiB (142,300,974 bytes), is within the caps).
    # Same tokenizer as tiny. decoder_kv_with_attention.ort is not packed: the runtime does not
    # use it (alignment output only).
    "small": Variant(
        size="small",
        copyright_year=2025,
        files={
            "frontend.model.ort": (26_944, "09b1210ae30dc5f0f3e45f0ebab914c254741323114f53fbbe5ae62cca35058f"),
            "frontend.weights.ort": (7_769_464, "7ef97521bd4bad3928f5bb6808586f4fcc6e92bd5990394112eed7d4052ec338"),
            "encoder.ort": (44_148_576, "2d4d973e91e8aca08c51e7e7efa28a46ab265b63d809d5294d18b86bcd85b993"),
            "adapter.ort": (2_870_368, "c665f742364febad597cc9ac1e0b341ffbee0e24a1466e2f3bde95e6e4771762"),
            "cross_kv.ort": (5_356_536, "e2d3417144e9514055ebfefe8dcc4c0a55a55adcb8530435844c75c53e352bf6"),
            "decoder_kv.ort": (81_878_600, "1a05465b1dd955858dfcbee039c0020fb5dd982b0f5094c34e61735d518d771b"),
            "tokenizer.bin": (249_974, "6884b35fd6377d4c4d32336a0bc152f36b64d1e45b6503683cdc238250a8472d"),
            "streaming_config.json": (512, "26f02b6afb22d60871a5efd85c3d38e569cc0ddb6c5eb6e93d3260152ae8a47a"),
        },
        zip_time=(2026, 11, 5, 0, 0, 0),
    ),
}

PACK_VERSION = 1

# --- Peel Listen 1: upstream pins (verified 2027-01-01 against the Hub's tree API) ---------------
PEEL_HF_REPO = "BananaPeelLabs/peel-listen-1"
PEEL_HF_REVISION = "e0b0d515b74bdc63f7ca8dd63a95493038d35392"  # main @ 2026-12-28T19:17:16Z
PEEL_SUBDIR = "46mb"  # the smaller of the two published sizes (4-bit weights)
PEEL_TREE_URL = f"https://huggingface.co/{PEEL_HF_REPO}/tree/{PEEL_HF_REVISION}/{PEEL_SUBDIR}"
PEEL_RESOLVE_BASE = f"https://huggingface.co/{PEEL_HF_REPO}/resolve/{PEEL_HF_REVISION}"
PEEL_LICENSE_URL = f"{PEEL_RESOLVE_BASE}/LICENSE"
# The repository's LICENSE is the Apache License 2.0 text with nothing added or removed.
PEEL_LICENSE_SIZE = 11_358
PEEL_LICENSE_SHA256 = "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30"
# The model this one was made from, as the Hub's base_model tag names it (also Apache-2.0 there).
PEEL_BASE_MODEL = "SpeedAudio261119/SpeedASR-v1-65M"

PEEL_ENGINE_ID = "zipformer-transducer-offline"
PEEL_ENGINE_VERSION = 1
PEEL_PACK_ID = "en-peel-listen-1"
PEEL_PACK_NAME = "English — Peel Listen 1 (offline)"
PEEL_OUT_NAME = "voicepack-peel-listen-1-en.zip"
PEEL_ZIP_TIME = (2027, 1, 1, 0, 0, 0)

# Name in the pack -> (name upstream under PEEL_SUBDIR, size, sha256). The graphs' sha256 equal
# the Hub's LFS oid; tokens.txt is not an LFS file and was hashed from the download. The order is
# the engine's (OfflineTransducerEngine: encoder, decoder, joiner, tokens).
PEEL_FILES: dict[str, tuple[str, int, str]] = {
    "encoder.onnx": ("encoder.int8.onnx", 44_590_377, "94665f39ec3bd5b4d25e01e2054250539d0ec85cf265872dc2a5ae8f68b8c9cd"),
    "decoder.onnx": ("decoder.int8.onnx", 1_217_088, "f53683efaa6e639af378234700859c0d3066d7ed769ca6fab170282b6ed5215d"),
    "joiner.onnx": ("joiner.int8.onnx", 162_913, "da05c1ba57f9959ff00f2460be7afda188c166d40380ffa6e7901536310c46ae"),
    "tokens.txt": ("tokens.txt", 5_180, "a238b7a0fa67aa6be998ca13dd129d69c50639970583e32232dd149e5448210a"),
}
PEEL_TOKENS_FILE = "tokens.txt"
PEEL_CONFIG_FILE = "transducer.json"
# What the engine must know about the graphs (stt/transducer/TransducerConfig.kt). These are the
# values of the pack every measurement in docs/research/2026-12-29-tinyasr-ecosystem-and-new-models.md
# sections 11-14 ran with. The engine checks contextSize and vocabSize against the graphs' own
# shapes when it loads; inlineMarks says the model writes its capitals and punctuation as marks.
PEEL_CONFIG: dict[str, int | float | bool] = {
    "contextSize": 3,
    "vocabSize": 500,
    "inlineMarks": True,
    "minSeconds": 1.0,
}

# --- TinyASR, as exported by sherpa-onnx -------------------------------------------------------
# {language: {repo, arch, revision, files: {name upstream: {size, sha256}}, upstream}}, read on
# 2027-01-01. Twelve languages were downloaded in full and match. For th, lo, zh-hans and zh-hant
# the graphs and clips were never downloaded here: their size and sha256 are the ones the Hugging
# Face API gives for LFS files, and only tokens.txt and LICENSE were fetched and hashed.
# test_wavs/ is pinned for the engine tests (--fetch-export) and never packed. `upstream` is the
# checkpoint the export was made from, as the export's model card states it.
TINYASR_PINS: dict[str, dict] = json.loads((Path(__file__).resolve().parent / "tinyasr_pins.json").read_text(encoding="utf-8"))
TINYASR_VARIANT_PREFIX = "tinyasr-"
TINYASR_UPSTREAM = "TelegramMessenger/TinyASR"
# The engine version that has the loop these graphs need (OfflineTransducerEngine.Factory.versions).
# Only this constant keeps it in step with the config's "search": the engine is not told the version.
TINYASR_ENGINE_VERSION = 2
TINYASR_ZIP_TIME = (2027, 1, 1, 0, 0, 0)
TINYASR_LICENSE_FILE = "LICENSE"
# The model authors' current licence, for the second licence text in the pack. Their repository has
# no NOTICE file (Apache License 2.0, section 4(d)), and their LICENSE leaves the appendix's
# copyright line unfilled.
TINYASR_UPSTREAM_REVISION = "688bb321efd4609a4ff1378647faba0a6ce4e48e"  # main @ 2027-01-01T11:37:33Z
TINYASR_APACHE_FILE = "LICENSE-APACHE-2.0.txt"
TINYASR_APACHE_PIN = (
    11_357,
    "58d1e17ffe5109a7ae296caafcadfdbe6a7d176f0bc4ab01e12a689b0499d8bd",
    f"https://huggingface.co/{TINYASR_UPSTREAM}/resolve/{TINYASR_UPSTREAM_REVISION}/LICENSE",
)


@dataclass(frozen=True)
class TinyAsrLanguage:
    """One buildable language: its name and what its graphs' shapes and metadata say."""

    label: str
    context_size: int  # decoder metadata context_size = width of its input `y`
    vocab_size: int  # decoder metadata vocab_size = lines of tokens.txt
    num_durations: int  # joiner metadata num_durations; its output is vocab_size + this wide
    recurrent: bool  # the decoder has a `state` input


# Read from each language's graphs on 2027-01-01 (tinyasr_onnx_ref.py --describe). The engine holds
# every value to the graphs again when it loads the pack.
TINYASR_LANGUAGES: dict[str, TinyAsrLanguage] = {
    "en": TinyAsrLanguage("English", 2, 4128, 0, False),
    "es": TinyAsrLanguage("Spanish", 2, 4128, 0, False),
    "it": TinyAsrLanguage("Italian", 2, 4128, 0, False),
    "pt": TinyAsrLanguage("Portuguese", 2, 4128, 0, False),
    "de": TinyAsrLanguage("German", 2, 2080, 5, True),
    "fr": TinyAsrLanguage("French", 2, 2080, 5, True),
    "ko": TinyAsrLanguage("Korean", 6, 3104, 5, False),
    "lt": TinyAsrLanguage("Lithuanian", 6, 2080, 5, False),
    "lv": TinyAsrLanguage("Latvian", 6, 2080, 5, False),
    "kk": TinyAsrLanguage("Kazakh", 6, 3104, 5, False),
    "ky": TinyAsrLanguage("Kyrgyz", 6, 3104, 5, False),
}

# TODO: not buildable. The app commits live text word by word, and a word is what stands between
# spaces (stt/HypothesisStabilizer.kt). In these scripts a whole segment is one "word": nothing is
# committed while it grows, and once two passes agree on it everything said after that in the same
# segment is lost (HypothesisStabilizerTest.textWithoutSpacesIsOneWordAndWhatFollowsItsCommitIsLost).
# They need a word split for such scripts first. A pack for either Chinese export would declare the
# language "zh": the app looks a pack up by the code before the hyphen.
TINYASR_WITHOUT_WORD_SPACES = frozenset({"ja", "zh-hans", "zh-hant", "th", "lo"})
assert TINYASR_LANGUAGES.keys() | TINYASR_WITHOUT_WORD_SPACES == TINYASR_PINS.keys()


@dataclass(frozen=True)
class PackPlan:
    """Everything `build` needs for one pack, whichever engine it is for."""

    label: str  # printed first
    cache: Path  # verified copies of this pack's upstream files, under their names in the pack
    from_dir: Path | None  # a local directory to take upstream files from (still verified)
    upstream: dict[str, tuple[int, str, str]]  # name in the pack -> (size, sha256, url)
    license_cache: Path  # directory the upstream LICENSE is cached in
    license_pin: tuple[int, str, str]  # (size, sha256, url)
    license_phrase: str  # words the licence text must contain, on top of the hash pin
    license_phrase_error: str
    manifest: dict
    notice: str
    out_name: str
    zip_time: tuple[int, int, int, int, int, int]
    # Members this script writes itself (name -> bytes); they are listed in the manifest too.
    generated: dict[str, bytes] = field(default_factory=dict)
    # name in the pack -> its other name upstream, also looked for in from_dir
    upstream_names: dict[str, str] = field(default_factory=dict)
    # True when the cache directory keeps the upstream names (a plain copy of the repository)
    cache_keeps_upstream_names: bool = False
    license_from_dir: Path | None = None  # also look for LICENSE in this local directory
    # A token list to hold to the config: (name in the pack, tokens it must have)
    token_count: tuple[str, int] | None = None
    # A second licence text: (name in the pack, its directory in the cache, (size, sha256, url)).
    # The importer keeps only LICENSE and NOTICE.txt by themselves, so the manifest lists this one.
    second_license: tuple[str, Path, tuple[int, str, str]] | None = None

# Mirrors of the importer's caps (src/main/kotlin/tribixbite/cleverkeys/stt/VoicePackManifest.kt,
# VoicePackManager.kt). Checked here so a pack the app would refuse is never written.
MAX_ENTRIES = 48
MAX_FILES = 32
MAX_FILE_BYTES = 128 * 1024 * 1024
MAX_TOTAL_BYTES = 256 * 1024 * 1024


def sha256_of(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            h.update(block)
    return h.hexdigest()


def fetch(url: str, dest: Path) -> None:
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_suffix(dest.suffix + ".part")
    t0 = time.time()
    with urllib.request.urlopen(url, timeout=120) as r, open(tmp, "wb") as f:
        while True:
            block = r.read(1 << 20)
            if not block:
                break
            f.write(block)
    os.replace(tmp, dest)
    print(f"  fetched {dest.name}: {dest.stat().st_size:,} B in {time.time() - t0:.1f}s")


def obtain(name: str, size: int, sha: str, url: str, cache: Path, from_dir: Path | None, offline: bool,
           other_name: str | None = None) -> Path:
    """Return a verified local copy of one upstream file, `cache`/`name`.

    `from_dir` may hold it under `name` or under `other_name`: the graphs are called one thing
    upstream and another in the pack, and either is accepted.
    """
    dest = cache / name
    if from_dir is not None and not dest.exists():
        candidates = [from_dir / n for n in (name, other_name) if n is not None]
        src = next((c for c in candidates if c.exists()), None)
        if src is not None:
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(src.read_bytes())
        else:
            print(f"  {' or '.join(c.name for c in candidates)} is not in {from_dir}")
    if dest.exists() and (dest.stat().st_size != size or sha256_of(dest) != sha):
        print(f"  cached {name} does not match the pin; re-fetching")
        dest.unlink()
    if not dest.exists():
        if offline:
            sys.exit(f"error: {name} is not cached and --offline was given")
        fetch(url, dest)
    got_size = dest.stat().st_size
    got_sha = sha256_of(dest)
    if got_size != size or got_sha != sha:
        sys.exit(f"error: {name} is {got_size} B sha256 {got_sha}; pinned {size} B {sha}")
    return dest


def notice_text(v: Variant, license_sha: str) -> str:
    lines = [
        f"CleverKeys voice pack: English, Moonshine v2 {v.size} (streaming)",
        "",
        f"This pack contains unmodified files of the Moonshine v2 \"{v.size}-streaming\" English",
        "speech-to-text model, redistributed under the MIT License.",
        "",
        f"  Copyright (c) {v.copyright_year} Useful Sensors, Inc. (dba Moonshine AI)",
        "  Licence: MIT (LICENSE, section 1: every streaming speech-to-text model is MIT)",
        "",
        "Source",
        f"  {v.tree_url}",
        f"  Hugging Face repository {HF_REPO}, revision {HF_REVISION}",
        f"  LICENSE: {LICENSE_URL} (sha256 {license_sha})",
        "  Model paper: Moonshine v2: Ergodic Streaming Encoder ASR for Latency-Critical Speech",
        "  Applications, arXiv:2602.12241",
        "",
        "Files (size in bytes, sha256)",
    ]
    for name, (size, sha) in v.files.items():
        lines.append(f"  {name}  {size}  {sha}")
    lines += [
        "",
        "How CleverKeys uses it",
        "  The keyboard runs these graphs on the ONNX Runtime it already ships, entirely on the",
        "  device. Audio is recorded only while voice input is listening, is never stored and",
        "  never leaves the device (CleverKeys has no network permission). The runtime code in",
        "  CleverKeys (stt/moonshine/) is a Kotlin port of the MIT-licensed",
        f"  core/moonshine-streaming-model.cpp of {GH_REPO} at commit {GH_COMMIT}.",
        "",
        "MIT License",
        "",
        f"Copyright (c) {v.copyright_year} Useful Sensors, Inc. (dba Moonshine AI)",
        "",
        "Permission is hereby granted, free of charge, to any person obtaining a copy",
        "of this software and associated documentation files (the \"Software\"), to deal",
        "in the Software without restriction, including without limitation the rights",
        "to use, copy, modify, merge, publish, distribute, sublicense, and/or sell",
        "copies of the Software, and to permit persons to whom the Software is",
        "furnished to do so, subject to the following conditions:",
        "",
        "The above copyright notice and this permission notice shall be included in all",
        "copies or substantial portions of the Software.",
        "",
        "THE SOFTWARE IS PROVIDED \"AS IS\", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR",
        "IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,",
        "FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE",
        "AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER",
        "LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,",
        "OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE",
        "SOFTWARE.",
        "",
    ]
    return "\n".join(lines)


def manifest(v: Variant) -> dict:
    return {
        "kind": "voice",
        "format": 1,
        "id": v.pack_id,
        "name": v.pack_name,
        "version": PACK_VERSION,
        "engine": {"id": ENGINE_ID, "version": ENGINE_VERSION},
        "languages": ["en"],
        "sampleRate": 16000,
        "minAppVersionCode": 0,
        "files": [{"path": n, "sha256": sha, "size": size} for n, (size, sha) in v.files.items()],
        "license": "MIT",
        "attribution": v.attribution,
        "source": v.tree_url,
    }


def write_zip(out: Path, members: list[tuple[str, bytes | Path]], zip_time: tuple[int, int, int, int, int, int]) -> None:
    out.parent.mkdir(parents=True, exist_ok=True)
    tmp = out.with_suffix(".zip.part")
    with zipfile.ZipFile(tmp, "w") as z:
        for name, content in members:
            info = zipfile.ZipInfo(name, date_time=zip_time)
            info.external_attr = 0o644 << 16
            # The graphs are already dense; deflate costs time for ~5 %. Text deflates well.
            info.compress_type = zipfile.ZIP_STORED if name.endswith((".ort", ".onnx")) else zipfile.ZIP_DEFLATED
            data = content.read_bytes() if isinstance(content, Path) else content
            z.writestr(info, data)
    os.replace(tmp, out)


def verify_zip(out: Path) -> None:
    with zipfile.ZipFile(out) as z:
        m = json.loads(z.read("manifest.json"))
        assert m["kind"] == "voice" and m["format"] == 1
        names = set(z.namelist())
        for f in m["files"]:
            data = z.read(f["path"])
            assert len(data) == f["size"], f["path"]
            assert hashlib.sha256(data).hexdigest() == f["sha256"], f["path"]
        assert {"LICENSE", "NOTICE.txt", "manifest.json"} <= names
        # The app's limits (VoicePackManifest.MAX_FILES / MAX_FILE_BYTES / MAX_TOTAL_BYTES,
        # VoicePackManager.MAX_ENTRIES): a pack over any of them is refused at import.
        assert len(names) <= MAX_ENTRIES
        assert len(m["files"]) <= MAX_FILES
        assert all(f["size"] <= MAX_FILE_BYTES for f in m["files"]), "a file exceeds the per-file cap"
        assert sum(f["size"] for f in m["files"]) <= MAX_TOTAL_BYTES, "the files exceed the total cap"


def config_bytes(config: dict[str, int | float | bool | str]) -> bytes:
    """The transducer.json of a pack."""
    return (json.dumps(config) + "\n").encode("utf-8")


def transducer_manifest(*, pack_id: str, name: str, engine_version: int, language: str,
                        upstream: dict[str, tuple[str, int, str]], config: bytes,
                        license_id: str, attribution: str, source: str,
                        second_license: tuple[str, int, str] | None = None) -> dict:
    """manifest.json of a pack for the offline transducer engine.

    `upstream` is shaped as PEEL_FILES; `second_license` is (name in the pack, size, sha256).
    """
    files = [{"path": n, "sha256": sha, "size": size} for n, (_, size, sha) in upstream.items()]
    files.append({"path": PEEL_CONFIG_FILE, "sha256": hashlib.sha256(config).hexdigest(), "size": len(config)})
    if second_license is not None:
        name_in_pack, size, sha = second_license
        files.append({"path": name_in_pack, "sha256": sha, "size": size})
    return {
        "kind": "voice",
        "format": 1,
        "id": pack_id,
        "name": name,
        "version": PACK_VERSION,
        "engine": {"id": PEEL_ENGINE_ID, "version": engine_version},
        "languages": [language],
        "sampleRate": 16000,
        "minAppVersionCode": 0,
        "files": files,
        "license": license_id,
        "attribution": attribution,
        "source": source,
    }


def peel_manifest() -> dict:
    return transducer_manifest(
        pack_id=PEEL_PACK_ID,
        name=PEEL_PACK_NAME,
        engine_version=PEEL_ENGINE_VERSION,
        language="en",
        upstream=PEEL_FILES,
        config=config_bytes(PEEL_CONFIG),
        license_id="Apache-2.0",
        attribution=(
            f"Peel Listen 1 ({PEEL_SUBDIR}) from the Hugging Face repository {PEEL_HF_REPO}, Apache License 2.0. "
            "Model graphs and token list unchanged, graphs renamed; transducer.json added by CleverKeys; "
            "see NOTICE.txt."
        ),
        source=PEEL_TREE_URL,
    )


def transducer_file_lines(upstream: dict[str, tuple[str, int, str]], config: bytes) -> list[str]:
    """The file table of a transducer pack's NOTICE.txt."""
    lines = ["Files (size in bytes, sha256)"]
    for name, (_, size, sha) in upstream.items():
        lines.append(f"  {name}  {size}  {sha}")
    lines.append(f"  {PEEL_CONFIG_FILE}  {len(config)}  {hashlib.sha256(config).hexdigest()}")
    return lines


TRANSDUCER_USE_LINES = [
    "How CleverKeys uses it",
    "  The keyboard runs these graphs on the ONNX Runtime it already ships, entirely on the",
    "  device. Audio is recorded only while voice input is listening, is never stored and",
    "  never leaves the device (CleverKeys has no network permission). The runtime code in",
    "  CleverKeys (stt/transducer/) is Kotlin: its audio features are a port of part of",
]


def peel_notice() -> str:
    config = config_bytes(PEEL_CONFIG)
    lines = [
        "CleverKeys voice pack: English, Peel Listen 1 (offline)",
        "",
        "This pack contains the speech-to-text model Peel Listen 1 (the 46 MB size), redistributed",
        "under the Apache License, Version 2.0. The full licence text is the file LICENSE in this",
        "pack. The upstream repository has no NOTICE file.",
        "",
        "Source",
        f"  {PEEL_TREE_URL}",
        f"  Hugging Face repository {PEEL_HF_REPO}, revision {PEEL_HF_REVISION}",
        f"  LICENSE: {PEEL_LICENSE_URL} (sha256 {PEEL_LICENSE_SHA256})",
        f"  The repository names {PEEL_BASE_MODEL} as its base model (also Apache-2.0).",
        "",
        "Changes made for this pack (Apache License 2.0, section 4)",
        "  No upstream file's contents were changed. Three files were renamed, because the",
        "  CleverKeys engine loads fixed names:",
    ]
    for name, (upstream, _, _) in PEEL_FILES.items():
        if name != upstream:
            lines.append(f"    {PEEL_SUBDIR}/{upstream}  ->  {name}")
    lines += [
        f"  {PEEL_CONFIG_FILE} is not an upstream file. CleverKeys' pack builder",
        "  (scripts/build_voice_pack.py) wrote it to tell the engine the decoder's context size,",
        "  the vocabulary size, that the model writes capitals and punctuation as marks, and the",
        "  shortest audio it is given.",
        "  manifest.json and this NOTICE.txt are also written by the pack builder.",
        "  Nothing else from the upstream repository is in the pack (left out are, among others,",
        "  its other model size, its voice-activity model, its Python code and its samples).",
        "",
        *transducer_file_lines(PEEL_FILES, config),
        "",
        *TRANSDUCER_USE_LINES,
        "  kaldi-native-fbank, its search a port of sherpa-onnx's offline transducer greedy search",
        f"  and its handling of the model's marks a port of `_tidy` in {PEEL_HF_REPO}'s",
        "  peel_listen.py (all three Apache-2.0).",
        "",
    ]
    return "\n".join(lines)


def tinyasr_files(lang: str) -> dict[str, tuple[str, int, str]]:
    """Name in the pack -> (name upstream, size, sha256), in the engine's order (as PEEL_FILES).

    The recurrent decoders are published as FP32 `decoder.onnx` only; every other graph is INT8.
    """
    pinned = TINYASR_PINS[lang]["files"]
    out = {}
    for stem in ("encoder", "decoder", "joiner"):
        upstream = next(n for n in (f"{stem}.int8.onnx", f"{stem}.onnx") if n in pinned)
        out[f"{stem}.onnx"] = (upstream, pinned[upstream]["size"], pinned[upstream]["sha256"])
    tokens = pinned[PEEL_TOKENS_FILE]
    out[PEEL_TOKENS_FILE] = (PEEL_TOKENS_FILE, tokens["size"], tokens["sha256"])
    return out


def tinyasr_config(lang: str) -> dict[str, int | float | bool | str]:
    """transducer.json (stt/transducer/TransducerConfig.kt) for one language."""
    v = TINYASR_LANGUAGES[lang]
    return {
        "contextSize": v.context_size,
        "vocabSize": v.vocab_size,
        "inlineMarks": False,  # the model writes capitals and punctuation as text
        "minSeconds": 0.5,  # the least the engine accepts; the reference decodes less unpadded
        "search": "tinyasr",
        "numDurations": v.num_durations,
        "recurrentDecoder": v.recurrent,
    }


def tinyasr_notice(lang: str) -> str:
    v, pin = TINYASR_LANGUAGES[lang], TINYASR_PINS[lang]
    repo, revision, files = pin["repo"], pin["revision"], tinyasr_files(lang)
    base = f"https://huggingface.co/{repo}"
    up = pin["upstream"]
    up_base = f"https://huggingface.co/{TINYASR_UPSTREAM}"
    apache_size, apache_sha, apache_url = TINYASR_APACHE_PIN
    lines = [
        f"CleverKeys voice pack: {v.label}, TinyASR (offline)",
        "",
        f"This pack contains the {v.label} speech-to-text model TinyASR in the ONNX export made by the",
        "sherpa-onnx project.",
        "",
        "Source",
        f"  {base}/tree/{revision}",
        f"  Hugging Face repository {repo}, revision {revision}",
        f"  LICENSE: {base}/resolve/{revision}/{TINYASR_LICENSE_FILE} (sha256 {pin['files'][TINYASR_LICENSE_FILE]['sha256']})",
        "",
        "Original model",
        f"  TinyASR, Hugging Face repository {TINYASR_UPSTREAM}. The export's model card says it",
        "  was made from this checkpoint of it, with sherpa-onnx's scripts/tiny_asr/export_onnx.py",
        "  (https://github.com/k2-fsa/sherpa-onnx):",
        f"  {up_base}/blob/{up['revision']}/{up['checkpoint']}",
        f"  (sha256 {up['sha256']})",
        f"  The same file is in the repository's revision {TINYASR_UPSTREAM_REVISION}.",
        "",
        "Attribution",
        "  The metadata inside the exported encoder gives: author TelegramMessenger, maintainer k2-fsa.",
        f"  {TINYASR_UPSTREAM} names no copyright holder: the copyright line in the appendix of",
        "  its LICENSE is not filled in, and it has no NOTICE file. Its model card says the models",
        "  were trained primarily on YODAS v3 (ESPnet, CC BY 3.0).",
        "",
        "Licence",
        "  This pack declares the GNU General Public License, version 3, and is conveyed under it;",
        "  the text is the file LICENSE. The reason: that text is the LICENSE file of the export",
        "  repository, and the original model was under the GPL version 3 at the revision the export",
        "  was made from.",
        "  Other statements say Apache License 2.0: the model card of the export repository, the",
        f"  metadata inside the encoder, and {TINYASR_UPSTREAM} itself, which changed its licence",
        "  from GPL-3.0 to Apache-2.0 on 2026-12-29 for all its models and checkpoints.",
        f"  That text is the file {TINYASR_APACHE_FILE}, from",
        f"  {apache_url}",
        "  Both texts are included so that the pack meets the terms of either.",
        "",
        "Changes made for this pack (2027-01-01)",
        "  No upstream file's contents were changed. The graphs were renamed where the CleverKeys",
        "  engine loads another name:",
        *[f"    {upstream}  ->  {name}" for name, (upstream, _, _) in files.items() if name != upstream],
        f"  {PEEL_CONFIG_FILE} is not an upstream file. CleverKeys' pack builder",
        "  (scripts/build_voice_pack.py) wrote it to tell the engine the decoder's context size,",
        "  whether it carries a state, the vocabulary size, the number of duration outputs, the",
        "  search loop to use and the shortest audio the model is given.",
        "  manifest.json and this NOTICE.txt are also written by the pack builder, and",
        f"  {TINYASR_APACHE_FILE} was added as said above.",
        "  Nothing else from the repository is in the pack; its test audio (test_wavs/) is not",
        "  included.",
        "",
        *transducer_file_lines(files, config_bytes(tinyasr_config(lang))),
        f"  {TINYASR_APACHE_FILE}  {apache_size}  {apache_sha}",
        "",
        *TRANSDUCER_USE_LINES,
        "  kaldi-native-fbank and its search a port of `greedy_search` in sherpa-onnx's",
        "  scripts/tiny_asr/test_onnx.py (both Apache-2.0).",
        "",
    ]
    return "\n".join(lines)


def tinyasr_cache(lang: str, cache_root: Path | None) -> Path:
    """Where one export's files are kept, under their upstream names."""
    base = cache_root if cache_root is not None else Path.home() / ".cache" / "cleverkeys-voice"
    return base / f"sherpa-tiny-asr-{lang}-{TINYASR_PINS[lang]['revision']}"


def plan_tinyasr(lang: str, cache_root: Path | None, from_dir: Path | None) -> PackPlan:
    v, pin = TINYASR_LANGUAGES[lang], TINYASR_PINS[lang]
    repo, revision, files = pin["repo"], pin["revision"], tinyasr_files(lang)
    resolve = f"https://huggingface.co/{repo}/resolve/{revision}"
    root = tinyasr_cache(lang, cache_root)
    license_pin = pin["files"][TINYASR_LICENSE_FILE]
    config = config_bytes(tinyasr_config(lang))
    return PackPlan(
        label=f"TinyASR {v.label} @ {repo}@{revision[:12]}",
        cache=root,
        from_dir=from_dir,
        upstream={n: (size, sha, f"{resolve}/{upstream}") for n, (upstream, size, sha) in files.items()},
        license_cache=root,
        license_pin=(license_pin["size"], license_pin["sha256"], f"{resolve}/{TINYASR_LICENSE_FILE}"),
        license_phrase="GNU GENERAL PUBLIC LICENSE Version 3, 29 June 2007",
        license_phrase_error="the export's LICENSE is not the GPL version 3 text; review before shipping",
        license_from_dir=from_dir,
        manifest=transducer_manifest(
            # Not "-int8": the de and fr decoders are FP32.
            pack_id=f"{lang}-tinyasr",
            name=f"{v.label} — TinyASR (offline)",
            engine_version=TINYASR_ENGINE_VERSION,
            language=lang,
            upstream=files,
            config=config,
            license_id="GPL-3.0",
            attribution=(
                f"TinyASR ({v.label}) by TelegramMessenger, exported to ONNX by sherpa-onnx: Hugging Face repository "
                f"{repo}. Conveyed under GPL-3.0; the Apache-2.0 text is included too. Model graphs and token list "
                "unchanged, graphs renamed; transducer.json added by CleverKeys; see NOTICE.txt."
            ),
            source=f"https://huggingface.co/{repo}/tree/{revision}",
            second_license=(TINYASR_APACHE_FILE, *TINYASR_APACHE_PIN[:2]),
        ),
        notice=tinyasr_notice(lang),
        out_name=f"voicepack-tinyasr-{lang}.zip",
        zip_time=TINYASR_ZIP_TIME,
        generated={PEEL_CONFIG_FILE: config},
        upstream_names={n: upstream for n, (upstream, _, _) in files.items() if n != upstream},
        cache_keeps_upstream_names=True,
        token_count=(PEEL_TOKENS_FILE, v.vocab_size),
        second_license=(TINYASR_APACHE_FILE, root.parent / f"tinyasr-upstream-{TINYASR_UPSTREAM_REVISION}", TINYASR_APACHE_PIN),
    )


def fetch_tinyasr_export(lang: str, cache_root: Path | None, from_dir: Path | None, offline: bool) -> None:
    """Put every pinned file of one export, test clips included, into the cache; build nothing."""
    pin = TINYASR_PINS[lang]
    root = tinyasr_cache(lang, cache_root)
    print(f"TinyASR export {lang} @ {pin['repo']}@{pin['revision'][:12]}")
    for name, file in pin["files"].items():
        url = f"https://huggingface.co/{pin['repo']}/resolve/{pin['revision']}/{name}"
        print(f"  {obtain(name, file['size'], file['sha256'], url, root, from_dir, offline)}")


def plan_moonshine(v: Variant, cache_root: Path | None, from_dir: Path | None) -> PackPlan:
    root = cache_root if cache_root is not None else Path.home() / ".cache" / "cleverkeys-voice" / HF_REVISION
    return PackPlan(
        label=f"{v.model_label} @ {HF_REPO}@{HF_REVISION[:12]}",
        cache=root / f"{v.size}-streaming-en",
        # Before 2026-11-05 the builder knew only tiny and cached its files flat in <cache>; reuse
        # them (still verified against the pins) rather than downloading them again.
        from_dir=from_dir if from_dir is not None else (root if v.size == "tiny" else None),
        upstream={n: (size, sha, f"{HF_RESOLVE_BASE}/{v.subdir}/{n}") for n, (size, sha) in v.files.items()},
        license_cache=root,
        license_pin=(LICENSE_SIZE, LICENSE_SHA256, LICENSE_URL),
        license_phrase="all streaming speech-to-text models",
        license_phrase_error="the upstream LICENSE no longer states that streaming models are MIT; review before shipping",
        manifest=manifest(v),
        notice=notice_text(v, LICENSE_SHA256),
        out_name=v.out_name,
        zip_time=v.zip_time,
    )


def plan_peel(cache_root: Path | None, from_dir: Path | None) -> PackPlan:
    # Its own directory under a given --cache as well: Moonshine keeps its LICENSE at the top of
    # that cache, and two licences under one name would each delete the other as "not the pin".
    base = cache_root if cache_root is not None else Path.home() / ".cache" / "cleverkeys-voice"
    root = base / f"peel-listen-1-{PEEL_HF_REVISION}"
    return PackPlan(
        label=f"Peel Listen 1 ({PEEL_SUBDIR}) English @ {PEEL_HF_REPO}@{PEEL_HF_REVISION[:12]}",
        cache=root,
        from_dir=from_dir,
        upstream={
            n: (size, sha, f"{PEEL_RESOLVE_BASE}/{PEEL_SUBDIR}/{upstream}")
            for n, (upstream, size, sha) in PEEL_FILES.items()
        },
        license_cache=root,
        license_pin=(PEEL_LICENSE_SIZE, PEEL_LICENSE_SHA256, PEEL_LICENSE_URL),
        license_phrase="Apache License Version 2.0, January 2004",
        license_phrase_error="the upstream LICENSE is not the Apache License 2.0 text; review before shipping",
        manifest=peel_manifest(),
        notice=peel_notice(),
        out_name=PEEL_OUT_NAME,
        zip_time=PEEL_ZIP_TIME,
        generated={PEEL_CONFIG_FILE: config_bytes(PEEL_CONFIG)},
        upstream_names={n: upstream for n, (upstream, _, _) in PEEL_FILES.items() if n != upstream},
        token_count=(PEEL_TOKENS_FILE, int(PEEL_CONFIG["vocabSize"])),
    )


def check_tokens(tokens: Path, expected: int) -> None:
    """The engine refuses a pack whose token list and transducer.json disagree; refuse it here."""
    # Split on "\n" only: a piece may be a character str.splitlines() takes for a line end.
    count = sum(1 for line in tokens.read_text(encoding="utf-8").split("\n") if line.strip())
    if count != expected:
        sys.exit(f"error: {tokens.name} has {count} tokens, {PEEL_CONFIG_FILE} says {expected}")


PEEL_VARIANT = "peel-listen-1"


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--variant", default="tiny",
                    choices=[*VARIANTS, PEEL_VARIANT, *(TINYASR_VARIANT_PREFIX + lang for lang in TINYASR_LANGUAGES)],
                    help="tiny (default, the shipped pack) or small: Moonshine v2; peel-listen-1 and "
                         "tinyasr-<language>: packs for the transducer engine")
    ap.add_argument("--cache", type=Path,
                    help="download cache. Moonshine: default ~/.cache/cleverkeys-voice/<upstream revision>, a "
                         "variant's files in <cache>/<size>-streaming-en/. Peel: default ~/.cache/cleverkeys-voice, "
                         "its files in <cache>/peel-listen-1-<upstream revision>/. TinyASR: the same default, "
                         "its files in <cache>/sherpa-tiny-asr-<language>-<upstream revision>/")
    ap.add_argument("--out-dir", type=Path, default=REPO_ROOT / "build" / "voicepacks")
    ap.add_argument("--from-dir", type=Path, help="take upstream files from this directory (verified)")
    ap.add_argument("--offline", action="store_true")
    ap.add_argument("--fetch-export", metavar="LANGUAGE", choices=sorted(TINYASR_PINS),
                    help="only download (and verify) one TinyASR export with its test clips into the cache; "
                         "builds no pack, --variant is ignored")
    args = ap.parse_args()
    if args.fetch_export is not None:
        fetch_tinyasr_export(args.fetch_export, args.cache, args.from_dir, args.offline)
        return
    if args.variant == PEEL_VARIANT:
        plan = plan_peel(args.cache, args.from_dir)
    elif args.variant.startswith(TINYASR_VARIANT_PREFIX):
        plan = plan_tinyasr(args.variant.removeprefix(TINYASR_VARIANT_PREFIX), args.cache, args.from_dir)
    else:
        plan = plan_moonshine(VARIANTS[args.variant], args.cache, args.from_dir)

    print(plan.label)
    paths = {}
    for name, (size, sha, url) in plan.upstream.items():
        cached_as, other = name, plan.upstream_names.get(name)
        if plan.cache_keeps_upstream_names and other is not None:
            cached_as, other = other, name
        paths[name] = obtain(cached_as, size, sha, url, plan.cache, plan.from_dir, args.offline, other)
    if plan.token_count is not None:
        tokens, expected = plan.token_count
        check_tokens(paths[tokens], expected)
    lic_size, lic_sha, lic_url = plan.license_pin
    lic = obtain("LICENSE", lic_size, lic_sha, lic_url, plan.license_cache, plan.license_from_dir, args.offline)
    lic_text = lic.read_text(encoding="utf-8")
    # Belt and braces on top of the hash pin: the licence grant this pack relies on.
    if plan.license_phrase not in " ".join(lic_text.split()):
        sys.exit(f"error: {plan.license_phrase_error}")

    extra: list[tuple[str, bytes | Path]] = []
    if plan.second_license is not None:
        name_in_pack, directory, (size, sha, url) = plan.second_license
        extra.append((name_in_pack, obtain("LICENSE", size, sha, url, directory, None, args.offline)))

    out = args.out_dir / plan.out_name
    members: list[tuple[str, bytes | Path]] = [
        ("manifest.json", (json.dumps(plan.manifest, indent=2, ensure_ascii=False) + "\n").encode("utf-8")),
        ("LICENSE", lic.read_bytes()),
        ("NOTICE.txt", plan.notice.encode("utf-8")),
    ] + [(name, paths[name]) for name in plan.upstream] + list(plan.generated.items()) + extra
    write_zip(out, members, plan.zip_time)
    verify_zip(out)
    digest = sha256_of(out)
    (out.parent / (out.name + ".sha256")).write_text(f"{digest}  {out.name}\n")
    total = sum(f["size"] for f in plan.manifest["files"])
    print(f"wrote {out} ({out.stat().st_size:,} B zip, {total:,} B of model files)")
    print(f"sha256 {digest}")
    print(f"LICENSE sha256 {lic_sha}")


if __name__ == "__main__":
    main()
