#!/usr/bin/env python3
"""Emit the per-language word ORIGIN tables that gate autocorrect's correction targets.

Why this exists
---------------
Every bundled list holds other languages' common words, because the web text it was counted from
code-switches: the French, Spanish, Italian and Portuguese lists rank English `the` 64-89 (0 = the
most common, 255 the rarest), `you`, `with`, `this`, `that`, `and` close behind. With ONLY French
active, typed `teh` + space committed `the`: the correction target came from the French list
itself (r48, 2026-12-01). Removing those words from the lists ("R2") was measured and rejected:
people swipe them (`docs/eval/2026-12-01-foreign-leaks.md`, the R2 replay). So the lists, ranks,
swipe lexicons and completions stay exactly as they are; these tables only say which list words
are another language's, and `WordPredictor.autoCorrect` refuses to CORRECT to such a word unless
that language is active too (`autocorrect/CorrectionTargets.kt`).

What is emitted
---------------
`src/main/assets/dictionaries/word_origins_<lang>.tsv`: `word<TAB>origin` per line after `#`
comment lines, sorted by word. A word not listed is NATIVE. A language without the file (every
imported language pack) is all native.

The review table `docs/eval/2026-12-02-correction-origins.tsv` lists every CANDIDATE with its
evidence and the decision, for the maintainer: decision `TAG` (written to the asset), `NATIVE`
(evidence that it is a word of the list's language; never tagged) or `NATIVE-REVIEW` (no
evidence, judged native on review, reason in `note`).

How a word becomes a candidate (the R2 rank-gap rule)
-----------------------------------------------------
A word of list L that is also in the origin list O with O's rank at least `GAP` (64) steps
better. For the non-English lists O is English only.

The English list is NOT tagged yet (every English candidate is written to the review TSV as
`NATIVE-REVIEW`; `TODO` at `EN_NOTE`). Its candidates are the other lists' words (best-ranked
origin), limited to the origin's common band (rank below `EN_ORIGIN_BAND`; further down they are
mostly names people type in English: `helmut`, `paulo`, `janeiro`). Two things stop an automatic
tag: the kaikki.org English extract lists foreign words in its forms (`und`, `che`, `les`), so it
is no evidence for English, and most of the band are also English abbreviations, names or
particles (`un`, `eu`, `os`, `io`, `del`, `elle`, `von`, `de`, `nog`, `dal`). A missed tag there
costs a foreign correction for an English user (`qiu` -> `qui`); a wrong one blocks a real one.
Other pairs (French words in the Spanish list) are not tagged: their shared words are mostly real
words of both (`que`, `les`, `me`).

What excludes a candidate (keeps it NATIVE)
-------------------------------------------
A rank gap alone mis-tags real words: pt `some` (sumir), de `Not`, fr `sure` (sûr, fem.). Any of:
  - a hunspell dictionary of L accepts it in lowercase (for German also Capitalised: nouns);
  - the kaikki.org Wiktionary extract for L has it as a headword or listed form;
  - L's allowlist force-keeps it, or it is one of L's own contraction keys;
  - the review lists below (`NATIVE_BY_REVIEW`).
`<l>_words_pure.txt` (fr/it/pt/de, a gitignored build input) is shown in the review column but
decides nothing: it is contaminated by the same English text (fr `one`, `school`, `history`; it
`children`, `information`; de `years`, `water` all pure-list "words"), so as evidence it would keep
the very words this table exists for.
`FOREIGN_DESPITE_EVIDENCE` overrides the evidence for a handful of words whose only native
reading is an archaic or variant spelling while the list rank plainly comes from English text
(Italian and Swedish `the`, old spellings of `tè` / `te`). Unsure cases stay native: a missed tag
costs one foreign correction, a wrong tag blocks a real one.

Evidence sources are the caches `scripts/list_audit.py` builds (`~/.cache/cleverkeys-corpora/
hunspell/`, `.../kaikki/`); this script refuses to run without them rather than tag on rank alone.

Usage
-----
    python3 scripts/build_correction_origins.py            # write the assets and the review TSV
    python3 scripts/build_correction_origins.py --check    # verify the assets match; exit 1 on drift

After writing: `CorrectionLanguageDriftTest` checks every tag against the shipped bins.
"""
from __future__ import annotations

import argparse
import gzip
import json
import struct
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
ASSETS = REPO / "src" / "main" / "assets" / "dictionaries"
DICT_DIR = REPO / "scripts" / "dictionaries"
CACHE = Path.home() / ".cache" / "cleverkeys-corpora"
REVIEW_TSV = REPO / "docs" / "eval" / "2026-12-02-correction-origins.tsv"

#: Every language that bundles a lexicon.
BUNDLED = ("en", "de", "es", "fr", "it", "pt", "sv")

#: Rank-gap in byte-rank steps (0 = most common, 255 = rarest). 64 is the gap the 2026-11-30
#: overlap measurement used to sort the shared words "as a reader would" (dictionary-pipeline
#: skill, § Cross-language overlap).
GAP = 64

#: For the English list only: the origin word must rank below this in its own list (its common,
#: function-word band). See the module doc.
EN_ORIGIN_BAND = 64

#: hunspell dictionaries per language (cached LibreOffice dictionaries, see list_audit.py).
HUNSPELL = {
    "en": ("en_US", "en_GB"), "fr": ("fr_TV",), "de": ("de_DE_frami",),
    "es": ("es_ES", "es_MX", "es_AR"), "it": ("it_IT",), "pt": ("pt_BR", "pt_PT"), "sv": ("sv_SE",),
}

#: (list language, word) -> why the native evidence is overridden and the word IS tagged.
FOREIGN_DESPITE_EVIDENCE: dict[tuple[str, str], str] = {
    ("it", "the"): "Wiktionary lists `the` as a variant spelling of `tè` (tea); the list rank (80) is English text",
    ("sv", "the"): "Wiktionary lists `the` as an obsolete spelling of `te` (tea); the list rank is English text",
}

#: (list language, word) -> why a candidate with no evidence is kept native on review.
NATIVE_BY_REVIEW: dict[tuple[str, str], str] = {}

# TODO(maintainer review): tag the English list's clearly foreign function words (`qui`, `sur`,
# `wir`, `nach`, `comme`, `molto`, ...) once a reader has gone through the en rows of the review
# TSV; until then the English list is all native.
EN_NOTE = "en list not tagged yet: needs a reader (abbreviations, names, particles; module doc)"


@dataclass(frozen=True)
class Candidate:
    """One rank-gap candidate and what decided it."""
    lang: str
    word: str
    origin: str
    rank: int
    origin_rank: int
    evidence: tuple[str, ...]
    decision: str
    note: str


def read_ranks(lang: str) -> dict[str, int]:
    """Lowercased surface -> best byte rank in the bundled CKDT v2 `<lang>_enhanced.bin`.

    Header (little-endian): magic `CKDT`, version 2, language tag, word count at 12, canonical
    offset at 16; the canonical section is `uint16 len | utf-8 | uint8 rank` records.
    """
    buf = (ASSETS / f"{lang}_enhanced.bin").read_bytes()
    if buf[:4] != b"CKDT" or struct.unpack_from("<I", buf, 4)[0] != 2:
        sys.exit(f"{lang}_enhanced.bin: not CKDT v2")
    (count,) = struct.unpack_from("<I", buf, 12)
    (off,) = struct.unpack_from("<I", buf, 16)
    out: dict[str, int] = {}
    for _ in range(count):
        (n,) = struct.unpack_from("<H", buf, off)
        word = buf[off + 2:off + 2 + n].decode("utf-8").lower()
        rank = buf[off + 2 + n]
        off += n + 3
        if word not in out or rank < out[word]:
            out[word] = rank
    return out


def read_curation(path: Path) -> set[str]:
    """Words of an allow/blocklist (text before any `#`), empty when absent."""
    if not path.is_file():
        return set()
    return {w for w in (line.split("#", 1)[0].strip().lower()
                        for line in path.read_text(encoding="utf-8").splitlines()) if w}


def contraction_keys(lang: str) -> set[str]:
    """The language's own apostrophe-free alias keys (its contraction table)."""
    path = ASSETS / f"contractions_{lang}.json"
    return {k.lower() for k in json.loads(path.read_text(encoding="utf-8"))} if path.is_file() else set()


def hunspell_accepts(lang: str, tokens: list[str]) -> set[str]:
    """The tokens a cached hunspell dictionary of [lang] accepts; exits when none is cached."""
    # The cached LibreOffice dictionary first, then the system one (`$PREFIX/share/hunspell`),
    # the same lookup order as list_audit.py.
    system = Path(sys.prefix) / "share" / "hunspell"
    names = [d / n for n in HUNSPELL[lang] for d in (CACHE / "hunspell", system)]
    names = [n for n in names if n.with_suffix(".dic").is_file()]
    if not names:
        sys.exit(f"no hunspell dictionary for {lang} in {CACHE / 'hunspell'} or {system}")
    ok: set[str] = set()
    for name in names:
        run = subprocess.run(["hunspell", "-d", str(name), "-i", "UTF-8", "-G"],
                             input="\n".join(tokens), capture_output=True, text=True, check=True)
        ok.update(x for x in run.stdout.split("\n") if x)
    return ok


def kaikki(lang: str) -> set[str]:
    """Lowercased Wiktionary headwords and forms for [lang] (cached by list_audit.py)."""
    path = CACHE / "kaikki" / f"{lang}-words.txt.gz"
    if not path.is_file():
        sys.exit(f"no cached Wiktionary word set {path} (run scripts/list_audit.py --lang {lang} once)")
    with gzip.open(path, "rt", encoding="utf-8") as f:
        return {line.rstrip("\n") for line in f}


def candidates_for(lang: str, ranks: dict[str, dict[str, int]]) -> list[Candidate]:
    """Every rank-gap candidate of [lang]'s list with its evidence and decision."""
    sources = [o for o in BUNDLED if o != lang] if lang == "en" else ["en"]
    raw: dict[str, tuple[str, int]] = {}
    for word, rank in ranks[lang].items():
        best: tuple[str, int] | None = None
        for o in sources:
            r = ranks[o].get(word)
            if r is None or r + GAP > rank or (lang == "en" and r >= EN_ORIGIN_BAND):
                continue
            if best is None or r < best[1]:
                best = (o, r)
        if best is not None:
            raw[word] = best
    words = sorted(raw)
    hun = hunspell_accepts(lang, words)
    hun_cap = hunspell_accepts(lang, [w[:1].upper() + w[1:] for w in words]) if lang == "de" else set()
    # The English extract lists foreign words among its forms, so it is no evidence for English.
    wik = kaikki(lang) if lang != "en" else set()
    pure_path = DICT_DIR / lang / f"{lang}_words_pure.txt"
    pure = read_curation(pure_path)
    allow = read_curation(DICT_DIR / lang / f"{lang}_allowlist.txt")
    keys = contraction_keys(lang)
    out: list[Candidate] = []
    for word in words:
        origin, origin_rank = raw[word]
        ev = []
        if word in hun:
            ev.append("hunspell")
        if word[:1].upper() + word[1:] in hun_cap:
            ev.append("hunspell-Cap")
        if word in wik:
            ev.append("wiktionary")
        if word in allow:
            ev.append("allowlist")
        if word in keys:
            ev.append("contraction-key")
        key = (lang, word)
        if lang == "en":
            decision, note = "NATIVE-REVIEW", EN_NOTE
        elif key in FOREIGN_DESPITE_EVIDENCE:
            decision, note = "TAG", FOREIGN_DESPITE_EVIDENCE[key]
        elif ev:
            decision, note = "NATIVE", ""
        elif word in pure:
            # Shown, never deciding (module doc): the pure lists carry the same English text.
            decision, note = "TAG", "pure-list has it (contaminated, not evidence)"
        elif key in NATIVE_BY_REVIEW:
            decision, note = "NATIVE-REVIEW", NATIVE_BY_REVIEW[key]
        else:
            decision, note = "TAG", ""
        out.append(Candidate(lang, word, origin, ranks[lang][word], origin_rank, tuple(ev), decision, note))
    return out


def asset_text(lang: str, tags: list[Candidate]) -> str:
    """The shipped `word_origins_<lang>.tsv` body."""
    header = [
        f"# Words of the {lang} list that are another language's (origin), for autocorrect only:",
        "# a correction never TARGETS a word whose origin language is not active (the typed word is",
        "# still kept, swiped, completed and predicted as before). Generated by",
        "# scripts/build_correction_origins.py; review: docs/eval/2026-12-02-correction-origins.tsv.",
        "# Format: word<TAB>origin language. A word not listed is native.",
    ]
    rows = [f"{c.word}\t{c.origin}" for c in sorted(tags, key=lambda c: c.word)]
    return "\n".join(header + rows) + "\n"


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--check", action="store_true", help="verify the shipped assets; exit 1 on drift")
    args = ap.parse_args()

    ranks = {lang: read_ranks(lang) for lang in BUNDLED}
    review = ["lang\tword\torigin\tlist_rank\torigin_rank\tgap\tevidence\tdecision\tnote"]
    drift = False
    for lang in BUNDLED:
        cands = candidates_for(lang, ranks)
        tags = [c for c in cands if c.decision == "TAG"]
        for c in sorted(cands, key=lambda c: (c.decision, c.origin_rank, c.word)):
            review.append("\t".join([c.lang, c.word, c.origin, str(c.rank), str(c.origin_rank),
                                     str(c.rank - c.origin_rank), ",".join(c.evidence) or "-",
                                     c.decision, c.note or "-"]))
        path = ASSETS / f"word_origins_{lang}.tsv"
        text = asset_text(lang, tags)
        print(f"{lang}: {len(cands)} candidates, {len(tags)} tagged, {len(cands) - len(tags)} native", file=sys.stderr)
        if args.check:
            expected = text if tags else None
            actual = path.read_text(encoding="utf-8") if path.is_file() else None
            if actual != expected:
                print(f"DRIFT: {path.name}", file=sys.stderr)
                drift = True
        elif tags:
            path.write_text(text, encoding="utf-8")
        elif path.is_file():
            path.unlink()
    if args.check:
        return 1 if drift else 0
    REVIEW_TSV.write_text("\n".join(review) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
