#!/usr/bin/env python3
"""Slice a CKDT language pack down to a bounded, rank-ordered vocabulary.

The Italian fork ships an oversized community pack (`langpack-it-plus.zip`,
985k words / 28.9 MiB) while upstream's loaders bound pack input at 100k
words / 16 MiB (GH #184: a 1M-word pack OOMed the keyboard). Raising the
loader bounds globally would reintroduce that crash; instead this script
rebuilds the pack at the fork's own 300k-word cap, preserving the most
common ranks and sampling within a tied rank block exactly like
`BinaryDictionaryLoader.RankCapPlan` used to do on device.

The output is a normal CKDT V2 dictionary plus the pack's optional members.
`contractions.json` and `prefix_boost.bin` are dropped by default:

- the pack's contraction file is an uncurated REPLACE-only map (it maps
  real Italian words such as `luna` -> `l'una`, `duomo` -> `d'uomo`), which
  would override the curated REPLACE/PAIRED split shipped by upstream;
- `prefix_boost.bin`'s only consumer was the neural engine deleted in
  ADR-011, so it is dead weight.

Usage:
  python3 scripts/slice_langpack.py \
      scripts/dictionaries/langpack-it-plus.zip \
      scripts/dictionaries/langpack-it-plus.zip \
      --limit 300000 --version 2 \
      --attribution-from scripts/dictionaries/langpack-it.zip
"""

import argparse
import collections
import io
import json
import struct
import zipfile

MAGIC = 0x54444B43  # "CKDT"
HEADER_SIZE = 48
DEFAULT_DROP = ("contractions.json", "prefix_boost.bin")


def parse_dictionary(data):
    magic, version = struct.unpack_from("<II", data, 0)
    if magic != MAGIC or version != 2:
        raise ValueError(f"not a CKDT v2 dictionary (magic={magic:#x}, version={version})")
    lang = data[8:12]
    word_count, canonical_offset, normalized_offset, accent_offset = struct.unpack_from(
        "<IIII", data, 12
    )

    pos = canonical_offset
    canonical = []
    for _ in range(word_count):
        length = struct.unpack_from("<H", data, pos)[0]
        pos += 2
        word = data[pos : pos + length]
        pos += length
        rank = data[pos]
        pos += 1
        canonical.append((word, rank))

    pos = normalized_offset
    normalized_count = struct.unpack_from("<I", data, pos)[0]
    pos += 4
    normalized = []
    for _ in range(normalized_count):
        length = struct.unpack_from("<H", data, pos)[0]
        pos += 2
        normalized.append(data[pos : pos + length])
        pos += length

    pos = accent_offset
    accents = []
    for _ in range(normalized_count):
        count = data[pos]
        pos += 1
        accents.append(list(struct.unpack_from(f"<{count}I", data, pos)))
        pos += 4 * count

    return lang, canonical, normalized, accents


def keep_indices(canonical, limit):
    """Keep the `limit` most common words (rank asc, file order tie-break).

    When the limit lands inside a rank block, sample that block evenly instead
    of keeping an alphabetically-biased prefix. This is the same policy the
    fork's on-device loader used for the 985k pack.
    """
    if limit <= 0 or limit >= len(canonical):
        return set(range(len(canonical)))

    ranks = collections.Counter(rank for _, rank in canonical)
    cumulative = 0
    cutoff = None
    keep_in_block = 0
    total_in_block = 0
    for rank in sorted(ranks):
        if cumulative + ranks[rank] > limit:
            cutoff = rank
            keep_in_block = limit - cumulative
            total_in_block = ranks[rank]
            break
        cumulative += ranks[rank]
        if cumulative == limit:
            cutoff = rank + 1
            keep_in_block = 0
            total_in_block = ranks.get(rank + 1, 1)
            break
    if cutoff is None:
        return set(range(len(canonical)))

    keep = set()
    seen = 0
    for index, (_, rank) in enumerate(canonical):
        if rank < cutoff:
            keep.add(index)
        elif rank == cutoff:
            before = seen * keep_in_block // total_in_block
            after = (seen + 1) * keep_in_block // total_in_block
            seen += 1
            if after > before:
                keep.add(index)
    return keep


def rebuild_dictionary(lang, canonical, normalized, accents, keep):
    canonical_bytes = bytearray()
    remap = {}
    for index, (word, rank) in enumerate(canonical):
        if index not in keep:
            continue
        remap[index] = len(remap)
        canonical_bytes += struct.pack("<H", len(word)) + word + bytes([rank])

    normalized_bytes = bytearray()
    accent_bytes = bytearray()
    kept_normalized = 0
    for form, indices in zip(normalized, accents):
        kept = [remap[index] for index in indices if index in keep]
        if not kept:
            continue
        kept_normalized += 1
        normalized_bytes += struct.pack("<H", len(form)) + form
        accent_bytes += bytes([len(kept)]) + b"".join(struct.pack("<I", i) for i in kept)

    canonical_offset = HEADER_SIZE
    normalized_offset = canonical_offset + len(canonical_bytes)
    accent_offset = normalized_offset + 4 + len(normalized_bytes)
    header = (
        struct.pack("<II", MAGIC, 2)
        + lang
        + struct.pack(
            "<IIII", len(remap), canonical_offset, normalized_offset, accent_offset
        )
        + b"\x00" * 20
    )
    return header + canonical_bytes + struct.pack("<I", kept_normalized) + normalized_bytes + accent_bytes


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("source")
    parser.add_argument("output")
    parser.add_argument("--limit", type=int, default=300_000, help="maximum words (0 = all)")
    parser.add_argument("--version", type=int, help="manifest version to write (default: keep + 1)")
    parser.add_argument(
        "--keep-member",
        action="append",
        default=[],
        help="member to keep even when it is normally dropped (repeatable)",
    )
    parser.add_argument(
        "--drop-member",
        action="append",
        default=[],
        help="extra member to drop (repeatable)",
    )
    parser.add_argument(
        "--attribution-from",
        help="pack whose manifest license/attribution/source and NOTICE.txt are copied "
        "(used when the source pack predates the data-licensing audit)",
    )
    args = parser.parse_args()

    with zipfile.ZipFile(args.source) as archive:
        source_names = archive.namelist()
        if "dictionary.bin" not in source_names:
            raise SystemExit("source pack has no dictionary.bin")
        data = archive.read("dictionary.bin")
        lang, canonical, normalized, accents = parse_dictionary(data)
        keep = keep_indices(canonical, args.limit)
        rebuilt = rebuild_dictionary(lang, canonical, normalized, accents, keep)
        if len(rebuilt) > 16 * 1024 * 1024:
            raise SystemExit(f"rebuilt dictionary is {len(rebuilt)} bytes, over the 16 MiB cap")

        manifest = json.loads(archive.read("manifest.json"))
        manifest["wordCount"] = len(keep)
        manifest["hasPrefixBoost"] = False
        if args.version is not None:
            manifest["version"] = args.version
        else:
            manifest["version"] = int(manifest.get("version", 1)) + 1

        notice = None
        if args.attribution_from:
            with zipfile.ZipFile(args.attribution_from) as ref:
                ref_manifest = json.loads(ref.read("manifest.json"))
                for key in ("license", "attribution", "source"):
                    if key in ref_manifest:
                        manifest[key] = ref_manifest[key]
                if "NOTICE.txt" in ref.namelist():
                    notice = ref.read("NOTICE.txt").decode("utf-8")
                    # The reference names its own zip; point the notice at this output.
                    notice = notice.replace(
                        f"langpack-{manifest['code']}.zip", args.output.rsplit("/", 1)[-1]
                    )
                    notice += (
                        "\n========================================================================\n"
                        "Fork note\n"
                        "========================================================================\n"
                        f"This pack was rebuilt by scripts/slice_langpack.py from the fork's\n"
                        f"original oversized {manifest['code']} pack: the {len(keep)} most common words\n"
                        "were kept, and the uncurated REPLACE-only contractions.json and the\n"
                        "dead prefix_boost.bin were dropped. The bundled CleverKeys Italian\n"
                        "contraction data (REPLACE/PAIRED split) is authoritative instead.\n"
                    )

        drop = set(DEFAULT_DROP) | set(args.drop_member)
        drop -= set(args.keep_member)
        if notice is not None and "NOTICE.txt" in source_names:
            # Replacing the reference notice with the sliced pack's own; without a
            # replacement the source pack's existing NOTICE must travel unchanged.
            drop.add("NOTICE.txt")

        with zipfile.ZipFile(args.output, "w", zipfile.ZIP_DEFLATED) as out:
            for name in source_names:
                info = zipfile.ZipInfo(name, date_time=(1980, 1, 1, 0, 0, 0))
                info.compress_type = zipfile.ZIP_DEFLATED
                if name == "dictionary.bin":
                    out.writestr(info, rebuilt)
                elif name == "manifest.json":
                    out.writestr(info, json.dumps(manifest, ensure_ascii=False, indent=2).encode() + b"\n")
                elif name not in drop:
                    out.writestr(info, archive.read(name))
            if notice is not None:
                info = zipfile.ZipInfo("NOTICE.txt", date_time=(1980, 1, 1, 0, 0, 0))
                info.compress_type = zipfile.ZIP_DEFLATED
                out.writestr(info, notice.encode("utf-8"))

    print(
        f"{args.output}: kept {len(keep)} of {len(canonical)} words, "
        f"dictionary {len(rebuilt) / 1048576:.2f} MiB, dropped {sorted(drop)}"
    )


if __name__ == "__main__":
    main()
