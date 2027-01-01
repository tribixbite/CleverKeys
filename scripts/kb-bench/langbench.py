#!/usr/bin/env python3
"""Keyboard bench for other languages and layouts (German QWERTZ, French AZERTY, English Colemak).

A layer over kbbench.py: same phones, host app, injector, focus/idle guards, log stream with
self-check and synthetic swipe generator. kbbench.py itself is not changed (its published English
QWERTY results must stay reproducible); this module replaces, in its own process only, the item
loader and the text normaliser, and has its own calibration for layouts whose rows are not
QWERTY's.

  langbench.py --phone pixel --layout de calibrate|verify|shot KB
  langbench.py --phone pixel --layout de cell KB [--limit N]     every set of one cell
  langbench.py check                                             fixture sanity (no phone)
  langbench.py score                                             tables from the result files

How accents and apostrophes are entered (the same rule for every keyboard): a letter that has its
own key in the layout of ALL five keyboards is typed and swiped on that key (German u-, o- and
a-umlaut); every other accented letter by its base letter (e-acute as `e`, c-cedilla as `c`, sharp s
as `ss`); an apostrophe is left out (`jaime`, `cest`). Restoring what was left out is the
keyboard's work. The set `umlautbase` (German only) repeats the sentences that hold an umlaut
with the base letters instead of the umlaut keys.
Scores: `exact` needs the accents and apostrophes (case and other punctuation ignored); `folded`
ignores them on both sides (did the right letters land).

Results: docs/eval/2026-12-22-keyboard-bench-languages-data/<layout>/<phone>/.
"""
from __future__ import annotations

import argparse
import difflib
import json
import random
import re
import statistics
import struct
import subprocess
import sys
import time
import unicodedata
from dataclasses import dataclass
from pathlib import Path
from typing import Dict, List, Optional, Sequence, Tuple

import kbbench as kb

OUT = kb.REPO / "docs/eval/2026-12-22-keyboard-bench-languages-data"


@dataclass(frozen=True)
class Layout:
    key: str
    label: str
    lang: str
    rows: Tuple[str, str, str]   # letter keys of the three rows, left to right, contiguous
    sentences: str
    typos: str
    native: str = ""             # accented letters with their own key on all five keyboards
    futo: str = ""               # FUTO dataset layout whose human traces are replayed


LAYOUTS: Dict[str, Layout] = {l.key: l for l in [
    Layout("de", "German, QWERTZ", "de", ("qwertzuiopü", "asdfghjklöä", "yxcvbnm"),
           "sentences_de.txt", "typos_de.tsv", "üöä", "german"),
    Layout("fr", "French, AZERTY", "fr", ("azertyuiop", "qsdfghjklm", "wxcvbn"),
           "sentences_fr.txt", "typos_fr.tsv", "", "azerty"),
    Layout("colemak", "English, Colemak", "en", ("qwfpgjluy", "arstdhneio", "zxcvbkm"),
           "sentences_en15.txt", "typos_en20.tsv"),
]}
# (mode, set, seconds the set may take: the Saga starts it only if it ends before Chrome opens)
SETS = (("tap", "typos", 115), ("tap", "sentences", 220), ("synth", "sentences", 250),
        ("replay", "traces", 130), ("tap", "umlautbase", 130), ("synth", "umlautbase", 150))
# The Saga has about 478 free seconds in every 600 (wait_slot): this order fills two of them with
# calibrate + verify + typos + replay and with the two sentence sets. No umlautbase there.
SAGA_ORDER = ((0, 3), (1, 2))

# ─────────────────────────────── text ──────────────────────────────────


def norm_text(s: str) -> str:
    """kbbench.norm_text for any Latin text: lower case, NFC, straight apostrophes, other
    punctuation dropped, spaces collapsed. Accents and sharp s are kept."""
    s = unicodedata.normalize("NFC", s.replace("’", "'").replace("‘", "'")).lower()
    return " ".join("".join(c if c.isalnum() or c in "' " else " " for c in s).split())


def fold(s: str) -> str:
    """Accent-insensitive form: diacritics and apostrophes removed, sharp s = ss."""
    s = norm_text(s).replace("ß", "ss").replace("œ", "oe").replace("æ", "ae").replace("'", "")
    return "".join(c for c in unicodedata.normalize("NFD", s) if not unicodedata.combining(c))


def letters_of(word: str, native: str = "") -> str:
    """The keys pressed for a word: base letters a-z, except the letters in `native`."""
    r = "".join(c if c in native else fold(c) for c in norm_text(word))
    if not re.fullmatch(f"[a-z{native}]+", r):
        raise ValueError(f"no key sequence for {word!r}")
    return r


def load_set(lay: Layout, name: str) -> List[kb.Item]:
    if name == "sentences":
        return [kb.Item(s, [letters_of(w, lay.native) for w in s.split()])
                for s in kb.read_list(lay.sentences)]
    if name == "umlautbase":
        return [kb.Item(s, [letters_of(w) for w in s.split()]) for s in kb.read_list(lay.sentences)
                if any(c in lay.native for c in s.lower())] if lay.native else []
    if name == "traces":
        return [kb.Item(w, [w]) for w in load_traces(lay)]
    if name == "typos":
        rows = [l.split("\t") for l in kb.read_list(lay.typos)]
        return [kb.Item(target, [typo.lower()], source=src) for typo, target, src in rows]
    raise SystemExit(f"unknown set {name}")


def load_traces(lay: Layout) -> Dict[str, dict]:
    if not lay.futo:
        return {}
    rows = [json.loads(l) for l in (kb.FIX / f"replay_{lay.lang}.jsonl").read_text().splitlines()]
    return {r["word"]: r for r in rows}


def futo_mapper(lay: Layout):
    """kbbench.map_futo_point for this layout: y piecewise linear through the three row centres, x
    per row by the least-squares line from FUTO's key centres to the measured ones, blended between
    rows. Same construction, other key table (the dataset's own layout file)."""
    path = kb.REPO / f"src/test/resources/layouts/futo_{lay.futo}.json"
    centre = {k["letter"]: (k["cx"], k["cy"]) for k in json.loads(path.read_text())["keys"]}
    fy = [centre[r[0]][1] for r in lay.rows]

    def to_px(g: kb.Geometry, nx: float, ny: float) -> Tuple[float, float]:
        seg = 0 if ny < fy[1] else 1
        frac = (ny - fy[seg]) / (fy[seg + 1] - fy[seg])
        y = g.rows_y[seg] + frac * (g.rows_y[seg + 1] - g.rows_y[seg])
        xs = []
        for row in lay.rows[seg:seg + 2]:
            fx, tx = [centre[c][0] for c in row], [g.keys[c][0] for c in row]
            mf, mt = statistics.mean(fx), statistics.mean(tx)
            k = sum((a - mf) * (b - mt) for a, b in zip(fx, tx)) / sum((a - mf) ** 2 for a in fx)
            xs.append(mt + k * (nx - mf))
        f = min(1.0, max(0.0, frac))
        return (1 - f) * xs[0] + f * xs[1], y
    return to_px


def bind(lay: Layout) -> None:
    """Point the imported harness at this layout's items, traces and accent-keeping normaliser."""
    kb.load_set = lambda name: load_set(lay, name)
    kb.norm_text = norm_text
    if lay.futo:
        kb.load_traces = lambda: load_traces(lay)
        kb.map_futo_point = futo_mapper(lay)


# ───────────────────────────── geometry ────────────────────────────────

def split(left: Sequence[float], right: Sequence[float]) -> float:
    """The x that best separates the taps read as the left key from those read as the right one.
    With a clean edge that is halfway between them; Gboard's edges move with what was typed
    before (its key areas follow its language model), so some taps near an edge read either way."""
    xs = sorted([*left, *right])
    cuts = [(a + b) / 2 for a, b in zip(xs, xs[1:])]
    wrong = [sum(x > c for x in left) + sum(x < c for x in right) for c in cuts]
    return statistics.mean(c for c, w in zip(cuts, wrong) if w == min(wrong))


def calibrate(ph: kb.Phone, kbd: str, lay: Layout) -> kb.Geometry:
    """kbbench.calibrate for any three-row layout: the same probes (vertical at 0.43 W, then W/64
    steps along each row, field cleared every 4 taps), rows recognised by the letters of `lay`,
    and one key pitch fitted PER ROW, because rows differ in key count and, on some keyboards, in
    key width (an 11-key row with umlauts above a 7-key row)."""
    w, h = ph.size()
    inset = kb.ime_inset(ph)
    if inset <= 0:
        raise RuntimeError("keyboard not shown (no IME inset)")
    ph.inject(f"tap prime {0.5 * w:.0f} {h - 0.45 * inset:.0f}\nsleep 600\n"
              f"exec c am broadcast -p {kb.HOST_PKG} -a org.kbbench.CLEAR\nsleep 600",
              f"probe-{kbd}-prime")
    inset = kb.ime_inset(ph)
    step_y, x0 = max(6.0, inset / 70), 0.43 * w

    def hits(ys: Sequence[float], labels: Sequence[str], ri: int) -> List[float]:
        return [y for y, l in zip(ys, labels) if len(l) == 1 and l in lay.rows[ri]]

    ys: List[float] = []
    y = h - getattr(ph, "nav_bar", 0) - 8.0      # above the navigation bar (Saga: Home button)
    while y > h - 0.66 * inset:
        ys.append(y)
        y -= step_y
    vlab = kb.run_probe(ph, [(x0, yy) for yy in ys], f"probe-{kbd}-vertical")
    a_ys = hits(ys, vlab, 1)
    if len(a_ys) < 2:
        raise RuntimeError(f"stage 1 found no middle row: {kb.runs(ys, vlab)}")
    # never above the top letter row: a strip or toolbar there may open dialogs
    limit = min(a_ys) - 1.25 * (max(a_ys) - min(a_ys) + step_y)
    ys2: List[float] = []
    while y > limit:
        ys2.append(y)
        y -= step_y
    if ys2:
        vlab += kb.run_probe(ph, [(x0, yy) for yy in ys2], f"probe-{kbd}-vertical2")
        ys += ys2
    spans: List[Tuple[int, int]] = []
    rows_y: List[float] = []
    for ri in range(3):
        r_ys = hits(ys, vlab, ri)
        if len(r_ys) < 2:
            raise RuntimeError(f"vertical probe: row {ri} not found: {kb.runs(ys, vlab)}")
        spans.append((int(min(r_ys)), int(max(r_ys))))
        rows_y.append(float(statistics.median(r_ys)))
    full = (spans[1][1] - spans[1][0] + spans[2][1] - spans[2][0]) / 2 + step_y
    if spans[0][1] - spans[0][0] + step_y < 0.85 * full:   # top row cut by `limit`
        rows_y[0] = spans[0][1] + step_y / 2 - full / 2
    space_ys = [yy for yy, l in zip(ys, vlab) if l == "SPACE" and yy > spans[2][1]]
    space_y = float(statistics.median(space_ys)) if space_ys else h - 0.12 * inset

    step_x = w / 64
    xs = [step_x / 2 + i * step_x for i in range(64)]
    keys: Dict[str, Tuple[float, float]] = {}
    pitches, notes = [], ""
    for ri, (row, ry) in enumerate(zip(lay.rows, rows_y)):
        lab = kb.run_probe(ph, [(xx, ry) for xx in xs], f"probe-{kbd}-row{ri}", clear_every=4)
        bounds: Dict[int, float] = {}
        for i in range(len(row) - 1):
            left = [xx for xx, l in zip(xs, lab) if l == row[i]]
            right = [xx for xx, l in zip(xs, lab) if l == row[i + 1]]
            if len(left) > 1 and len(right) > 1:
                bounds[i] = split(left, right)
        pts = [(i, (bounds[i - 1] + bounds[i]) / 2) for i in range(1, len(row) - 1)
               if i - 1 in bounds and i in bounds]
        if len(pts) < 3:
            raise RuntimeError(f"row {ri} ({row}): only {len(pts)} key centres: {kb.runs(xs, lab)}")
        mi, mx = statistics.mean(i for i, _ in pts), statistics.mean(x for _, x in pts)
        pitch = sum((i - mi) * (x - mx) for i, x in pts) / sum((i - mi) ** 2 for i, _ in pts)
        off = mx - pitch * mi
        resid = max(abs(off + pitch * i - x) for i, x in pts)
        others = sorted({l for l in lab if len(l) == 1 and l not in row})
        notes += (f" row{ri} '{row}': pitch {pitch:.1f} px, {len(pts)} centres, "
                  f"max residual {resid:.1f} px, other keys {''.join(others)!r};")
        pitches.append(pitch)
        for i, c in enumerate(row):
            keys[c] = (off + pitch * i, ry)
    g = kb.Geometry(kbd, ph.name, w, h, h - inset, rows_y, spans, keys, statistics.mean(pitches),
                    (w / 2, space_y), notes)
    g.save(kb.geom_path(ph, kbd))
    return g


def verify(ph: kb.Phone, kbd: str, lay: Layout) -> bool:
    """Tap every letter once in layout order: the field must read exactly those letters."""
    g = kb.Geometry.load(kb.geom_path(ph, kbd))
    alpha = "".join(lay.rows)
    script = [f"exec c am broadcast -p {kb.HOST_PKG} -a org.kbbench.CLEAR", "sleep 500"]
    script += kb.tap_script(g, alpha, "v", 200) + ["sleep 600", "mark end"]
    ph.logcat_clear()
    inj = kb.parse_inj(ph.inject("\n".join(script), f"verify-{kbd}"))
    lines = ph.logcat_kbb()
    (ph.out / "raw" / f"verify-{kbd}.kbb").write_text("\n".join(lines))
    texts, _ = kb.parse_kbb(lines)
    got = kb.text_at(texts, inj["MARK:end"][1]).lower()
    ok = got.replace(" ", "") == alpha
    print(f"verify {lay.key} {kbd}: {'OK' if ok else 'MISMATCH'} field={got!r}")
    return ok


# ─────────────────────────────── cells ─────────────────────────────────

def wait_slot(ph: kb.Phone, need_s: int) -> None:
    """Saga only: Chrome is opened there at about :x2:05 by the owner's poller and counts as user
    activity. Start only from 120 s after a launch, and only what ends before the next one."""
    if ph.name != "saga":
        return
    while True:
        t = time.localtime()
        into = (t.tm_min % 10 * 60 + t.tm_sec - 125) % 600
        if into >= 122 and 600 - into >= need_s:
            return
        time.sleep(3)


def cell(ph: kb.Phone, kbd: str, lay: Layout, limit: int, sets: Sequence[str]) -> bool:
    """Calibrate if needed, verify, screenshot, then every set of one keyboard x layout x phone.
    A set stopped by a guard (focus lost, keyboard hidden) writes no rows; it is run again whole."""
    def attempt(name: str, need_s: int, fn) -> bool:
        for k in range(4):
            wait_slot(ph, need_s)
            try:
                kb.setup(ph, kbd)
                if fn() is not False:
                    return True
                print(f"{name}: not OK (try {k + 1})", flush=True)
            except (RuntimeError, KeyError, subprocess.TimeoutExpired) as e:
                print(f"{name}: {e} (try {k + 1})", flush=True)
        print(f"{name}: GIVEN UP", flush=True)
        return False

    if not kb.geom_path(ph, kbd).exists() and \
            not attempt("calibrate", 200, lambda: print(calibrate(ph, kbd, lay).notes)):
        return False
    if not attempt("verify", 30, lambda: verify(ph, kbd, lay)):
        return False
    ph.screenshot(f"kb-{kbd}")
    done = True
    order = [SETS[i] for part in SAGA_ORDER for i in part] if ph.name == "saga" else SETS
    for mode, st, need in order:
        if (sets and f"{mode}-{st}" not in sets) or not load_set(lay, st):
            continue
        done &= attempt(f"{mode} {st}", need, lambda: kb.run_set(ph, kbd, mode, st, limit))
    return done


# ────────────────────────────── scoring ────────────────────────────────

def word_rows(target: str, field: str) -> List[Tuple[str, str, bool, bool, str]]:
    """Per target word: (word, class, exact, folded, what stands there). Words are aligned on
    their folded forms, so a missing accent is one word's error and not an alignment slip.
    class: apostrophe | accent | plain."""
    ref, hyp = norm_text(target).split(), norm_text(field).split()
    fr, fh = [fold(w) for w in ref], [fold(w) for w in hyp]
    out: List[Tuple[str, str, bool, bool, str]] = []
    for op, a0, a1, b0, b1 in difflib.SequenceMatcher(None, fr, fh, autojunk=False).get_opcodes():
        for k in range(a0, a1):
            w = ref[k]
            cls = "apostrophe" if "'" in w else "accent" if fold(w) != w else "plain"
            if op == "equal":
                got = hyp[b0 + k - a0]
                out.append((w, cls, got == w, True, got))
            else:
                got = " ".join(hyp[b0:b1]) if a1 - a0 != b1 - b0 else hyp[b0 + k - a0]
                out.append((w, cls, False, False, got))
    return out


def noun_case(target: str, field: str) -> Tuple[int, int]:
    """German nouns: (capitalised, landed) over the capitalised words after the first whose letters
    came out right. Case is ignored everywhere else, so this is a measure of its own."""
    def words(s: str) -> List[str]:
        return re.findall(r"[^\W\d_]+", unicodedata.normalize("NFC", s))
    ref, hyp = words(target), words(field)
    ok = n = 0
    sm = difflib.SequenceMatcher(None, [fold(w) for w in ref], [fold(w) for w in hyp], autojunk=False)
    for a, b, size in sm.get_matching_blocks():
        for k in range(size):
            if a + k and ref[a + k][0].isupper():
                n += 1
                ok += hyp[b + k][0].isupper()
    return ok, n


def load_rows(out: Path = OUT) -> Dict[Tuple[str, str, str, str, str], Dict[int, dict]]:
    """(layout, phone, keyboard, mode, set) -> item index -> last scored row."""
    d: Dict[Tuple[str, str, str, str, str], Dict[int, dict]] = {}
    for f in sorted(out.glob("*/*/results-*.jsonl")):
        for l in f.read_text().splitlines():
            r = json.loads(l)
            if "ok" in r and not kb.excluded(r):
                d.setdefault((f.parent.parent.name, r["phone"], r["keyboard"], r["mode"], r["set"]),
                             {})[r["i"]] = r
    return d


def item_counts(r: dict, metric: str) -> Tuple[int, int]:
    """(right, tries) of one item: words for a sentence, the word itself for a typo."""
    if metric == "nouncase":
        return noun_case(r["target"], r["field"])
    ws = word_rows(r["target"], r["field"])
    if metric in ("accent", "apostrophe", "plain"):
        ws = [w for w in ws if w[1] == metric]
        return sum(w[2] for w in ws), len(ws)
    if metric == "sentence":
        return int(norm_text(r["target"]) == norm_text(r["field"])), 1
    if metric == "sentence-folded":
        return int(fold(r["target"]) == fold(r["field"])), 1
    return sum(w[2 if metric == "exact" else 3] for w in ws), len(ws)


def boot(items: Dict[int, List[Tuple[int, int]]], reps: int = 10000) -> Tuple[float, float]:
    """95 % interval of a pooled rate, resampling ITEMS (sentences), each with all its phones:
    words of one sentence, and the same sentence on two phones, are not independent."""
    import numpy as np
    n = np.array([sum(a for a, _ in v) for v in items.values()], float)
    d = np.array([sum(b for _, b in v) for v in items.values()], float)
    idx = np.random.default_rng(kb.SEED).integers(0, len(n), (reps, len(n)))
    den = d[idx].sum(1)
    q = np.percentile(100 * n[idx].sum(1)[den > 0] / den[den > 0], [2.5, 97.5])
    return float(q[0]), float(q[1])


def wilson(k: int, n: int) -> Tuple[float, float]:
    z, p = 1.96, k / n
    c, h = p + z * z / (2 * n), z * ((p * (1 - p) + z * z / (4 * n)) / n) ** 0.5
    return max(0.0, 100 * (c - h) / (1 + z * z / n)), 100 * (c + h) / (1 + z * z / n)


def interval(items: Dict[int, List[Tuple[int, int]]]) -> Tuple[float, float]:
    """Bootstrap interval; where every item agrees (0 % or 100 %) the bootstrap collapses to a
    point, so give the Wilson interval on the number of ITEMS instead."""
    k, n = (sum(v[j] for x in items.values() for v in x) for j in (0, 1))
    if k in (0, n):
        return wilson(len(items) if k else 0, len(items))
    return boot(items)


METRICS = (("tap", "typos", "exact", "Tap: misspelled word corrected"),
           ("tap", "sentences", "exact", "Tap, sentences: words exact"),
           ("tap", "sentences", "folded", "Tap, sentences: words, accents ignored"),
           ("tap", "sentences", "accent", "Tap: accented words exact"),
           ("tap", "sentences", "apostrophe", "Tap: apostrophe words exact"),
           ("tap", "sentences", "nouncase", "Tap: nouns that landed, capitalised"),
           ("synth", "sentences", "exact", "Swipe, sentences: words exact"),
           ("synth", "sentences", "folded", "Swipe, sentences: words, accents ignored"),
           ("synth", "sentences", "accent", "Swipe: accented words exact"),
           ("synth", "sentences", "apostrophe", "Swipe: apostrophe words exact"),
           ("synth", "sentences", "nouncase", "Swipe: nouns that landed, capitalised"),
           ("synth", "sentences", "sentence", "Swipe: whole sentences exact"),
           ("synth", "sentences", "sentence-folded", "Swipe: whole sentences, accents ignored"),
           ("replay", "traces", "exact", "Swipe, replayed human traces: words exact"),
           ("replay", "traces", "folded", "Swipe, replayed human traces: words, accents ignored"),
           ("tap", "umlautbase", "accent", "Tap, umlauts typed as a/o/u: those words exact"),
           ("synth", "umlautbase", "accent", "Swipe, umlauts swiped as a/o/u: those words exact"),
           ("synth", "umlautbase", "folded", "Swipe, umlauts swiped as a/o/u: all words, accents ignored"))


def score() -> str:
    data = load_rows()
    phones = sorted({k[1] for k in data})
    lines = ["# Languages and layouts (generated by `langbench.py score`)", "",
             "right/tries, percent, [95 % interval]. Pooled over the phones; interval by resampling",
             "whole items (both phones of an item together).", ""]

    def collect(lay: str, kbd: str, mode: str, st: str, metric: str, phs: Sequence[str]
                ) -> Dict[int, List[Tuple[int, int]]]:
        items: Dict[int, List[Tuple[int, int]]] = {}
        for p in phs:
            for i, r in data.get((lay, p, kbd, mode, st), {}).items():
                c = item_counts(r, metric)
                if c[1]:
                    items.setdefault(i, []).append(c)
        return items

    for lay in LAYOUTS.values():
        for title, phs in [("pooled", phones)] + [(p, [p]) for p in phones]:
            if not any(k[0] == lay.key and k[1] in phs for k in data):
                continue
            lines += [f"## {lay.label}: {title}", "",
                      "| Test | " + " | ".join(k.name for k in kb.KEYBOARDS.values()) + " |",
                      "|---|" + "---|" * len(kb.KEYBOARDS)]
            for mode, st, metric, label in METRICS:
                cells = []
                for kbd in kb.KEYBOARDS:
                    it = {} if metric == "nouncase" and lay.lang != "de" else collect(
                        lay.key, kbd, mode, st, metric, phs)
                    if not it:
                        cells.append("-")
                        continue
                    a, b = (sum(v[j] for x in it.values() for v in x) for j in (0, 1))
                    lo, hi = interval(it)
                    cells.append(f"{a}/{b} {100 * a / b:.0f} % [{lo:.0f}-{hi:.0f}]")
                if any(c != "-" for c in cells):
                    lines.append(f"| {label} | " + " | ".join(cells) + " |")
            lines.append("")
        lines += paired(lay, phones, collect)
    text = "\n".join(lines) + "\n"
    (OUT / "summary.md").write_text(text)
    return text


def paired(lay: Layout, phones: Sequence[str], collect) -> List[str]:
    """CleverKeys minus each other keyboard, on the same items and phones (paired bootstrap)."""
    import numpy as np
    out = [f"## {lay.label}: CleverKeys minus the other keyboard, points [95 % interval]", "",
           "| Test | " + " | ".join(k.name for q, k in kb.KEYBOARDS.items() if q != "cleverkeys")
           + " |", "|---|" + "---|" * (len(kb.KEYBOARDS) - 1)]
    for mode, st, metric, label in METRICS:
        cells = []
        for kbd in kb.KEYBOARDS:
            if kbd == "cleverkeys":
                continue
            if metric == "nouncase":       # different denominators: no paired difference
                cells.append("-")
                continue
            both = [p for p in phones if collect(lay.key, kbd, mode, st, metric, [p])
                    and collect(lay.key, "cleverkeys", mode, st, metric, [p])]
            A, B = (collect(lay.key, k, mode, st, metric, both) for k in ("cleverkeys", kbd))
            ids = sorted(set(A) & set(B))
            if not ids:
                cells.append("-")
                continue
            m = np.array([[sum(c[0] for c in A[i]), sum(c[1] for c in A[i]),
                           sum(c[0] for c in B[i]), sum(c[1] for c in B[i])] for i in ids], float)
            idx = np.random.default_rng(kb.SEED).integers(0, len(ids), (10000, len(ids)))
            s = m[idx].sum(1)
            q = np.percentile(100 * (s[:, 0] / s[:, 1] - s[:, 2] / s[:, 3]), [2.5, 97.5])
            t = m.sum(0)
            cells.append(f"{100 * (t[0] / t[1] - t[2] / t[3]):+.0f} [{q[0]:+.0f}, {q[1]:+.0f}]")
        if any(c != "-" for c in cells):
            out.append(f"| {label} | " + " | ".join(cells) + " |")
    return out + [""]


def qwerty_reference() -> str:
    """The SAME English sentences and typos on QWERTY, from the published English bench (Pixel and
    Saga): the first 15 sentences and 20 typos of its sets. CleverKeys from the rerun of
    2026-12-22, which is the build measured here; the others from 2026-12-21 (same versions)."""
    old, ck = (kb.REPO / "docs/eval" / d for d in
               ("2026-12-21-keyboard-bench-data", "2026-12-22-ck-rerun-data/after"))
    lay, out = LAYOUTS["colemak"], ["| Test | " + " | ".join(k.name for k in kb.KEYBOARDS.values())
                                    + " |", "|---|" + "---|" * len(kb.KEYBOARDS)]
    now = load_rows()
    for mode, st, metric, label in (METRICS[0], *(m for m in METRICS if m[1] == "sentences"
                                                  and m[2] in ("exact", "sentence"))):
        want = [it.target for it in load_set(lay, st)]
        for name in ("QWERTY", "Colemak"):
            cells = []
            for kbd in kb.KEYBOARDS:
                items: Dict[int, List[Tuple[int, int]]] = {}
                for ph in ("pixel", "saga"):
                    if name == "Colemak":
                        rows = now.get(("colemak", ph, kbd, mode, st), {})
                    else:
                        f = (ck if kbd == "cleverkeys" else old) / ph / f"results-{kbd}-{mode}-{st}.jsonl"
                        rs = [json.loads(l) for l in f.read_text().splitlines()] if f.exists() else []
                        rows = {r["i"]: r for r in rs if "ok" in r and not kb.excluded(r)}
                    for i, t in enumerate(want):
                        if i in rows:
                            if norm_text(rows[i]["target"]) != norm_text(t):
                                raise ValueError(f"{name} {kbd} {ph} item {i}: other target")
                            items.setdefault(i, []).append(item_counts(rows[i], metric))
                if not items:
                    cells.append("-")
                    continue
                a, b = (sum(v[j] for x in items.values() for v in x) for j in (0, 1))
                lo, hi = interval(items)
                cells.append(f"{a}/{b} {100 * a / b:.0f} % [{lo:.0f}-{hi:.0f}]")
            out.append(f"| {label}, {name} | " + " | ".join(cells) + " |")
    return "\n".join(out)


def list_misses(only_kb: str = "") -> str:
    """Every wrong word: target -> what stands there, per keyboard, layout and mode."""
    lines = []
    for (lay, ph, kbd, mode, st), items in sorted(load_rows().items()):
        if only_kb and kbd != only_kb:
            continue
        bad = [f"{w}→{g or '(nothing)'}{'' if not f else ' (accent)'}" for i in sorted(items)
               for w, _, e, f, g in word_rows(items[i]["target"], items[i]["field"]) if not e]
        lines.append(f"{lay} {ph} {kbd} {mode} {st} n={len(items)}: " + "; ".join(bad))
    return "\n".join(lines)


# ─────────────────────────────── check ─────────────────────────────────

def ckdt_words(path: Path) -> set:
    """Canonical words of a CleverKeys V2 dictionary (`CKDT`, see scripts/build_dictionary.py)."""
    b = path.read_bytes()
    if b[:4] != b"CKDT":
        raise ValueError(f"{path}: not a CKDT file")
    count, off = struct.unpack_from("<II", b, 12)
    words, p = set(), off
    for _ in range(count):
        n = struct.unpack_from("<H", b, p)[0]
        words.add(b[p + 2:p + 2 + n].decode("utf-8"))
        p += 2 + n + 1
    return words


def check() -> None:
    d = kb.REPO / "src/main/assets/dictionaries"
    for lay in LAYOUTS.values():
        assert sorted("".join(lay.rows)) == sorted("abcdefghijklmnopqrstuvwxyz" + lay.native), lay.key
        s, t = load_set(lay, "sentences"), load_set(lay, "typos")
        ws = [(w, i) for it in s for w, i in zip(it.target.split(), it.letters)]
        words = {w.lower() for w in (json.loads((d / "en_enhanced.json").read_text())
                                     if lay.lang == "en" else ckdt_words(d / f"{lay.lang}_enhanced.bin"))}
        print(f"{lay.key}: {len(s)} sentences, {len(ws)} words, "
              f"{sum(fold(w) != norm_text(w) and chr(39) not in w for w, _ in ws)} accented, "
              f"{sum(chr(39) in w for w, _ in ws)} with an apostrophe; {len(t)} typos")
        print("  sentence words not in CleverKeys' dictionary:",
              sorted({w for w, _ in ws if norm_text(w) not in words}))
        print("  base letters that are another dictionary word:",
              sorted({f"{w}/{i}" for w, i in ws if i != norm_text(w) and i in words}))
        print("  typos that are dictionary words:", [it.letters[0] for it in t if it.letters[0] in words])
        print("  typo targets not in the dictionary:",
              [it.target for it in t if it.target.lower() not in words])


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawTextHelpFormatter)
    ap.add_argument("--phone", choices=("pixel", "saga", "note", "saga2"))
    ap.add_argument("--out", type=Path, default=OUT, help="results directory (default: the 2026-12-22 run)")
    ap.add_argument("--layout", choices=sorted(LAYOUTS))
    sub = ap.add_subparsers(dest="cmd", required=True)
    for n in ("check", "score", "qwerty"):
        sub.add_parser(n)
    s = sub.add_parser("misses")
    s.add_argument("kb", nargs="?", default="")
    for n in ("calibrate", "verify", "shot", "cell"):
        s = sub.add_parser(n)
        s.add_argument("kb", choices=sorted(kb.KEYBOARDS))
        if n == "cell":
            s.add_argument("--limit", type=int, default=0)
            s.add_argument("--sets", default="", help="e.g. tap-typos,synth-sentences")
    a = ap.parse_args()
    if a.cmd == "check":
        check()
    elif a.cmd == "score":
        print(score())
    elif a.cmd == "qwerty":
        print(qwerty_reference())
    elif a.cmd == "misses":
        print(list_misses(a.kb))
    else:
        if not a.phone or not a.layout:
            ap.error("--phone and --layout are required")
        lay = LAYOUTS[a.layout]
        bind(lay)
        ph = kb.Phone(a.phone, a.out.resolve() / lay.key)
        ph.push_injector()
        if a.cmd == "cell":
            sys.exit(0 if cell(ph, a.kb, lay, a.limit, [x for x in a.sets.split(",") if x]) else 1)
        kb.setup(ph, a.kb)
        if a.cmd == "calibrate":
            print(calibrate(ph, a.kb, lay).notes)
        elif a.cmd == "verify":
            sys.exit(0 if verify(ph, a.kb, lay) else 1)
        else:
            print(ph.screenshot(f"kb-{a.kb}"))


if __name__ == "__main__":
    main()
