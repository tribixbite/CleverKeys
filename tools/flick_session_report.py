#!/usr/bin/env python3
"""Summarise a Swipe Debug "Short/long swipe collisions" export (schema cleverkeys.gesture_session v1).

Usage: python3 tools/flick_session_report.py <export.json> [<export.json> ...]

Prints, per session: the device and thresholds, a per-block table (prompts, matched, distance from
touch-down as % of the key diagonal, duration), every miss with its classification, and the release
angles of the flick blocks against the 22.5-degree sector edges. Distance is reported in % of the
key DIAGONAL because that is the unit of `short_gesture_max_distance` (spec
docs/specs/swipe-playground.md, F2 plan docs/plans/2026-12-12-f2-north-subkey-plan.md).
Angles are the trace's `release.angle_deg`: clockwise from north (0 = up, 90 = right).
"""
from __future__ import annotations

import json
import statistics
import sys
from typing import Any

Prompt = dict[str, Any]

# Blocks the session generator emits, in report order (spec: swipe-playground.md).
BLOCK_ORDER = ["N", "NE", "NW", "W", "T", "H"]
# A flick's intended direction, as the centre of its 45-degree sector (clockwise from north).
SECTOR_CENTRE_DEG = {"n": 0.0, "ne": 45.0, "e": 90.0, "se": 135.0, "s": 180.0, "sw": 225.0, "w": 270.0, "nw": 315.0}


def pct_of_diagonal(prompt: Prompt, field: str) -> float:
    """Release distance `field` (dist_px, farthest_px, path_px) as % of the start key's diagonal."""
    gesture = prompt["gesture"]
    return 100.0 * gesture["release"][field] / gesture["key"]["diagonal_px"]


def quantile(sorted_values: list[float], q: float) -> float:
    """Nearest-rank quantile of an already sorted, non-empty list."""
    return sorted_values[min(len(sorted_values) - 1, int(q * len(sorted_values)))]


def signed_offset_deg(angle: float, centre: float) -> float:
    """Signed angular offset of `angle` from `centre`, in (-180, 180]; negative = anticlockwise."""
    return (angle - centre + 180.0) % 360.0 - 180.0


def report(path: str) -> None:
    with open(path, encoding="utf-8") as f:
        data = json.load(f)
    session = data["session"]
    prompts: list[Prompt] = [p for p in data["prompts"] if p.get("status") == "recorded" and "gesture" in p]
    device = data["device"]
    print(f"== {path}")
    print(f"{device['manufacturer']} {device['model']} (Android {device['android_release']}), "
          f"layout {session['layout']}, {data['app']['build_type']} {data['app']['version_name']}, "
          f"seed {session['seed']}, status {session['status']}, {len(prompts)} recorded prompts")
    if prompts:
        t = prompts[0]["gesture"]["thresholds"]
        print(f"thresholds: short {t['short_min_pct']}-{t['short_max_pct']} % of diagonal, "
              f"long-press {t['longpress_timeout_ms']} ms")

    blocks = sorted({p["block"] for p in prompts}, key=lambda b: BLOCK_ORDER.index(b) if b in BLOCK_ORDER else 99)
    print(f"\n{'block':<6}{'n':>4}{'ok':>5}{'far % min/p10/med/p90/max':>30}{'ms med/max':>14}")
    for block in blocks:
        rows = [p for p in prompts if p["block"] == block]
        far = sorted(pct_of_diagonal(p, "farthest_px") for p in rows)
        dur = sorted(float(p["gesture"]["release"]["duration_ms"]) for p in rows)
        ok = sum(1 for p in rows if p["matched"])
        spread = "/".join(f"{v:.0f}" for v in (far[0], quantile(far, .1), statistics.median(far), quantile(far, .9), far[-1]))
        print(f"{block:<6}{len(rows):>4}{ok:>5}{spread:>30}{statistics.median(dur):>8.0f}/{dur[-1]:.0f}")

    print("\nmisses:")
    for p in prompts:
        if p["matched"]:
            continue
        g = p["gesture"]
        c = g["classification"]
        print(f"  {p['block']} target {p['target']!r} key {p.get('key')} -> {p['outcome']} {p['committed_text']!r}; "
              f"far {pct_of_diagonal(p, 'farthest_px'):.0f} %, angle {g['release']['angle_deg']:.0f}, "
              f"{g['release']['duration_ms']} ms, sector {c.get('sector')}, route {c.get('route')}, "
              f"word_candidate {c.get('word_candidate')}, start key {g['key']['label']!r}")

    for block in blocks:
        rows = [p for p in prompts if p["block"] == block and p.get("direction") in SECTOR_CENTRE_DEG]
        if not rows:
            continue
        centre = SECTOR_CENTRE_DEG[rows[0]["direction"]]
        offsets = sorted(signed_offset_deg(p["gesture"]["release"]["angle_deg"], centre) for p in rows)
        outside = sum(1 for o in offsets if abs(o) > 22.5)
        print(f"\n{block} release angle vs intended {centre:.0f} deg: offset median {statistics.median(offsets):+.0f}, "
              f"range {offsets[0]:+.0f}..{offsets[-1]:+.0f}; {outside}/{len(rows)} outside the intended 45-degree sector")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    for arg in sys.argv[1:]:
        report(arg)
