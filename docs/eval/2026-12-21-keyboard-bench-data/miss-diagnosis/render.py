"""Figures and machine-readable table for CleverKeys' replay-sentence misses (bench phase 2).

Reads the JVM decodes written by `KbBenchMissDiagnosisTest`
(`build/kbbench-miss-diagnosis/decodes.jsonl`), each phone's injected traces
(`<phone>/misses/*.inj`, `<phone>/raw/*.inj` for reference items), `geometry-cleverkeys.json`,
the other keyboards' `results-<kb>-replay-sentences.jsonl` and the lexicon
`src/main/assets/dictionaries/en_enhanced.json`. Writes `diagnosis.json` and one PNG per word
(the three phones side by side) beside this file.

Run from the repo root: python3 -I docs/eval/2026-12-21-keyboard-bench-data/miss-diagnosis/render.py
"""
from __future__ import annotations

import json
import re
from pathlib import Path
from typing import Dict, List, Optional, Tuple

from PIL import Image, ImageDraw, ImageFont

HERE = Path(__file__).resolve().parent
DATA = HERE.parent
REPO = DATA.parents[2]
DECODES = REPO / "build/kbbench-miss-diagnosis/decodes.jsonl"
LEXICON = REPO / "src/main/assets/dictionaries/en_enhanced.json"
PHONES = ["note", "saga", "pixel"]
PHONE_NAMES = {"note": "Note10+", "saga": "Saga", "pixel": "Pixel 8 Pro"}
OTHERS = ["gboard", "swiftkey", "futo", "heliboard"]
ROWS = ["qwertyuiop", "asdfghjkl", "zxcvbnm"]

Pt = Tuple[int, float, float]  # (t ms, x px, y px)

# English CTC final score (CtcScoringParams.tunedV2): ctc / len^GAMMA + BETA * len + LAMBDA * ln(count)
GAMMA, BETA, LAMBDA = 0.9, 0.25, 4.0

# One-line cause per word, from the evidence in this file (start/end keys, the score split below,
# the other keyboards). Category first.
CAUSES = {
    "noon": "double-letter cue missing + lexicon frequency: CTC reads non (no hold on o), and non 209 > noon 187",
    "address": "the end runs on: the path returns s -> a and ends on a, read as area (FUTO also typed area)",
    "food": "trace starts on a neighbour: DOWN on d, 6 px (0.06 key) left of the d/f edge; turnaround is on o",
    "us": "trace starts on a neighbour: DOWN on the u/i edge, inside i",
    "know": "trace ends on a neighbour: the UP is on r, two keys short of w; equal frequencies (225)",
    "if": "trace starts on the i/o edge (0.43 key right of i's centre) + lexicon frequency of 249 > if 232",
    "try": "trace starts on a neighbour: DOWN on y (0.22 key left of y's centre), path y-t-r-e-r-t-y reads yet",
    "eight": "trace starts on the e/r edge (0.47 key right of e's centre) + lexicon frequency right 222 > eight 204",
    "near": "trace starts on a neighbour: DOWN on b (0.08 key from b's centre); frequency favours near (209 > 198)",
    "report": "the end runs on (t -> r -> e -> r); report has the better CTC and frequency, the per-letter length bonus makes it a tie",
    "off": "lexicon frequency: of 249 > off 221 is the larger term; the path slows at f (0.11 of its median speed) "
           "but the doubled f gets no extra hold, and the end runs on to g",
    "everything": "trace starts on the e/r edge and never reaches v, i or n; CTC cannot read it, the geometric engine can",
    "tomorrow": "not a decode miss: the JVM decodes tomorrow (904) on every phone and the Note10+ and Pixel committed it; "
                "the Saga logged no commit after the UP, cause not determined from the bench logs",
}


def split(forced: List[dict], word: str) -> Optional[Dict[str, float]]:
    """The final-score terms of [word] from the forced decode, or None if it was not scored."""
    f = next((x for x in forced if x["word"] == word), None)
    if f is None:
        return None
    n = max(len(word), 1)
    return {"ctc_term": f["ctc"] / n ** GAMMA, "length_term": BETA * len(word),
            "freq_term": LAMBDA * f["logFreq"], "final": f["final"]}


def read_traces(path: Path) -> Dict[Tuple[int, int], List[Pt]]:
    """`trace iN.wM T X Y ...` lines -> {(item, word): points}."""
    out: Dict[Tuple[int, int], List[Pt]] = {}
    for line in path.read_text().splitlines():
        if not line.startswith("trace "):
            continue
        p = line.split()
        i, w = p[1].split(".")
        vals = p[2:]
        out[(int(i[1:]), int(w[1:]))] = [
            (int(vals[k]), float(vals[k + 1]), float(vals[k + 2])) for k in range(0, len(vals), 3)]
    return out


class Board:
    """CleverKeys letter cells of one phone: x from the calibration, rows from the test's box."""

    def __init__(self, phone: str, box: List[float]):
        g = json.loads((DATA / phone / "geometry-cleverkeys.json").read_text())
        self.keys: Dict[str, Tuple[float, float]] = {k: tuple(v) for k, v in g["keys"].items()}
        self.kw: float = g["key_w"]
        self.left, self.right, self.top, self.row_h = box

    def row_of(self, y: float) -> int:
        return int((y - self.top) // self.row_h)

    def cell(self, c: str) -> Tuple[float, float, float, float]:
        r = next(i for i, row in enumerate(ROWS) if c in row)
        x = self.keys[c][0]
        return x - self.kw / 2, self.top + r * self.row_h, x + self.kw / 2, self.top + (r + 1) * self.row_h

    def key_at(self, x: float, y: float) -> str:
        """The letter under (x, y), or what lies there instead in brackets."""
        r = self.row_of(y)
        if r < 0:
            return "[above]"
        if r > 2:
            return "[space row]"
        row = ROWS[r]
        lo = self.keys[row[0]][0] - self.kw / 2
        hi = self.keys[row[-1]][0] + self.kw / 2
        if x < lo:
            return "[shift]" if r == 2 else "[edge]"
        if x >= hi:
            return "[backspace]" if r == 2 else "[edge]"
        return min(row, key=lambda c: abs(self.keys[c][0] - x))

    def path_keys(self, pts: List[Pt]) -> List[str]:
        out: List[str] = []
        for _, x, y in pts:
            k = self.key_at(x, y)
            if not out or out[-1] != k:
                out.append(k)
        return out


def align(field: str, n: int) -> Optional[List[str]]:
    words = [re.sub(r"[^\w']", "", w).lower() for w in field.split()]
    return words if len(words) == n else None


def other_outputs(phone: str, item: int, word: int, n_words: int) -> Dict[str, str]:
    out = {}
    for kb in OTHERS:
        f = DATA / phone / f"results-{kb}-replay-sentences.jsonl"
        if not f.is_file():
            continue
        # The last measured row: lost-log rows (`"lost_log": true`) were rerun and appended.
        row = next((r for r in reversed([json.loads(l) for l in f.read_text().splitlines() if l.strip()])
                    if r.get("i") == item and "field" in r and not r.get("lost_log")), None)
        if row is None:
            continue
        a = align(row["field"], n_words)
        name = "swiftkey*" if kb == "swiftkey" and phone == "note" else kb
        out[name] = a[word] if a else f"(sentence: {row['field'].strip()})"
    return out


def font(size: int) -> ImageFont.ImageFont:
    """DejaVu Sans when present (Termux), else Pillow's built-in bitmap font."""
    for f in (Path("/data/data/com.termux/files/usr/share/fonts/TTF/DejaVuSans.ttf"),
              Path("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf")):
        if f.is_file():
            return ImageFont.truetype(str(f), size)
    return ImageFont.load_default()


def draw_word(word_key: str, rows: List[dict], boards: Dict[str, Board], traces: Dict[Tuple[str, int, int], List[Pt]],
              out: Path) -> None:
    """2x2 grid: one panel per phone with the injected path over CleverKeys' letter cells, and a
    text cell with the decodes and the other keyboards' output."""
    scale = 0.42
    pad = 46  # title lines above each panel
    f_title, f_key, f_small = font(15), font(13), font(12)
    panels = []
    for row in rows:
        b = boards[row["phone"]]
        pts = traces[(row["phone"], row["item"], row["word"])]
        x0, x1 = b.left - 20, b.right + 20
        y0, y1 = b.top - 0.35 * b.row_h, b.top + 3.35 * b.row_h
        w, h = int((x1 - x0) * scale), int((y1 - y0) * scale) + pad
        im = Image.new("RGB", (w, h), (24, 20, 30))
        d = ImageDraw.Draw(im)

        def tx(x: float, y: float) -> Tuple[float, float]:
            return (x - x0) * scale, (y - y0) * scale + pad

        for c in "".join(ROWS):
            l, t, r, bt = b.cell(c)
            d.rectangle([*tx(l + 3, t + 3), *tx(r - 3, bt - 3)], outline=(110, 100, 130), fill=(44, 38, 54))
            cx, cy = tx(b.keys[c][0], (t + bt) / 2)
            d.text((cx, cy), c, fill=(150, 140, 170), font=f_key, anchor="mm")
        n = len(pts)
        for k in range(1, n):
            f = k / max(1, n - 1)
            col = (int(60 + 195 * f), int(160 - 40 * f), int(255 - 215 * f))
            d.line([*tx(pts[k - 1][1], pts[k - 1][2]), *tx(pts[k][1], pts[k][2])], fill=col, width=3)
        for _, x, y in pts:
            px, py = tx(x, y)
            d.ellipse([px - 1.5, py - 1.5, px + 1.5, py + 1.5], fill=(230, 230, 230))
        sx, sy = tx(pts[0][1], pts[0][2])
        d.ellipse([sx - 7, sy - 7, sx + 7, sy + 7], outline=(80, 230, 120), width=3)
        ex, ey = tx(pts[-1][1], pts[-1][2])
        d.rectangle([ex - 6, ey - 6, ex + 6, ey + 6], outline=(255, 80, 80), width=3)
        typed = row["committed"] if row["committed"] is not None else "(nothing)"
        d.text((8, 5), f"{PHONE_NAMES[row['phone']]}, item {row['item']}: {row['target']} -> {typed}",
               fill=(235, 235, 235), font=f_title)
        d.text((8, 25), f"start {row['start_key']}, end {row['end_key']}; CTC " + ", ".join(row["ctc_top3"]),
               fill=(210, 205, 150), font=f_small)
        panels.append(im)
    pw, ph = panels[0].width, max(p.height for p in panels)
    # text cell
    info = Image.new("RGB", (pw, ph), (18, 16, 22))
    d = ImageDraw.Draw(info)
    r0 = rows[0]
    lines = [f"'{r0['target']}' (item {r0['item']}, word {r0['word']})", ""]
    for row in rows:
        lines.append(f"{PHONE_NAMES[row['phone']]}: path " + " ".join(row["path_keys"]))
        lines.append(f"   geometric: " + ", ".join(row["geo_top3"]))
        oth = ", ".join(f"{k} {v}" for k, v in row["others"].items() if not v.startswith("(sentence"))
        lines.append(f"   others: {oth}")
    if any(r["phone"] == "note" for r in rows):
        lines.append("swiftkey* = the owner's signed-in, personalised SwiftKey (Note10+)")
    lines += ["", "green circle = DOWN, red square = UP,", "path blue -> orange in time, dots = injected samples"]
    y = 8
    for ln in lines:
        if not ln:
            y += 8
        while ln:
            # wrap at the cell width
            cut = len(ln)
            while d.textlength(ln[:cut], font=f_small) > pw - 16:
                cut -= 1
            d.text((8, y), ln[:cut], fill=(220, 220, 220), font=f_small)
            ln = ("     " + ln[cut:].lstrip()) if cut < len(ln) else ""
            y += 16
    cells = panels + [info]
    gap = 6
    fig = Image.new("RGB", (2 * pw + gap, 2 * ph + gap), (10, 8, 12))
    for k, im in enumerate(cells[:4]):
        fig.paste(im, ((k % 2) * (pw + gap), (k // 2) * (ph + gap)))
    assert max(fig.size) < 1000, fig.size
    fig.save(out, optimize=True)


def main() -> None:
    lex = json.loads(LEXICON.read_text())
    decodes = [json.loads(l) for l in DECODES.read_text().splitlines() if l.strip()]
    boards = {p: Board(p, next(d["box"] for d in decodes if d["phone"] == p)) for p in PHONES}
    traces: Dict[Tuple[str, int, int], List[Pt]] = {}
    for d in decodes:
        src = DATA / d["phone"] / d["source"]
        for (i, w), pts in read_traces(src).items():
            traces[(d["phone"], i, w)] = pts
    out_rows = []
    for d in decodes:
        n = None
        res = DATA / d["phone"] / "results-cleverkeys-replay-sentences.jsonl"
        row = next(r for r in map(json.loads, res.read_text().splitlines()) if r.get("i") == d["item"] and "field" in r)
        n = len(row["letters"].split())
        field_words = align(row["field"], n)
        if field_words is None:
            # The phone committed fewer words than were swiped: find the dropped one by order.
            typed = [re.sub(r"[^\w']", "", w).lower() for w in row["field"].split()]
            target = row["letters"].split()
            field_words = []
            k = 0
            for t in target:
                if k < len(typed) and typed[k] == t:
                    field_words.append(typed[k]); k += 1
                else:
                    field_words.append(None)
        committed = field_words[d["word"]]
        is_miss = committed != d["target"]
        pts = traces[(d["phone"], d["item"], d["word"])]
        b = boards[d["phone"]]
        keys = b.path_keys(pts)
        out_rows.append({
            "phone": d["phone"], "item": d["item"], "word": d["word"], "target": d["target"],
            "committed": committed, "miss_on_device": is_miss, "source": d["source"],
            "start_xy": [pts[0][1], pts[0][2]], "end_xy": [pts[-1][1], pts[-1][2]],
            "start_key": keys[0], "end_key": keys[-1], "path_keys": keys,
            "duration_ms": pts[-1][0] - pts[0][0], "points": len(pts),
            "ctc_top3": [f"{w} {s}" for w, s in zip(d["ctc_words"][:3], d["ctc_scores"][:3])],
            "ctc_greedy": d["greedy"],
            "ctc_forced": d["forced"],
            "geo_top3": [f"{w} {s}" for w, s in zip(d["geo_words"][:3], d["geo_scores"][:3])],
            "lexicon": {w: lex.get(w) for w in {d["target"], *(d["ctc_words"][:3]), *([committed] if committed else [])}},
            "others": other_outputs(d["phone"], d["item"], d["word"], n),
            "cause": CAUSES.get(d["target"], ""),
        })
        top = d["ctc_words"][0] if d["ctc_words"] else None
        t_s, w_s = split(d["forced"], d["target"]), split(d["forced"], top) if top else None
        if t_s and w_s and top != d["target"]:
            out_rows[-1]["score_gap_target_minus_top1"] = {
                "top1": top, **{k: round(t_s[k] - w_s[k], 3) for k in t_s}}
    misses = [r for r in out_rows if r["miss_on_device"]]
    miss_items = {(r["item"], r["word"]) for r in misses}
    keep = [r for r in out_rows if (r["item"], r["word"]) in miss_items]
    (HERE / "diagnosis.json").write_text(json.dumps(keep, indent=1, ensure_ascii=False) + "\n")
    by_word: Dict[str, List[dict]] = {}
    for r in keep:
        by_word.setdefault(f"{r['target']}-i{r['item']:02d}", []).append(r)
    for k, rows in sorted(by_word.items()):
        rows.sort(key=lambda r: PHONES.index(r["phone"]))
        draw_word(k, rows, boards, traces, HERE / f"{k}.png")
    for r in keep:
        print(r["phone"], r["item"], r["target"], "->", r["committed"], r["start_key"], r["end_key"],
              " ".join(r["path_keys"]), r["ctc_top3"], r["geo_top3"])


if __name__ == "__main__":
    main()
