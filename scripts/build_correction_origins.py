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
are English's, and `WordPredictor.autoCorrect` refuses to CORRECT to such a word unless English is
active too (`autocorrect/CorrectionTargets.kt`).

What is emitted
---------------
`src/main/assets/dictionaries/word_origins_<lang>.tsv`: `word<TAB>origin` per line after `#`
comment lines, sorted by word. A word not listed is NATIVE. A language without the file (every
imported language pack) is all native.

The review table `docs/eval/2026-12-02-correction-origins.tsv` lists every CANDIDATE with its
evidence and the decision: `TAG` (written to the asset), `NATIVE` (clean evidence that it is a
word of the list's language; never tagged) or `NATIVE-REVIEW` (the English list, not tagged yet).

How a word becomes a candidate (2026-12-02, second version)
-----------------------------------------------------------
A word of a non-English list L is a candidate when it is an English word of English's top band:
  - its position in the English list (by byte rank, then file order) is below `EN_BAND` (5,000);
  - it is a lowercase word in English text: at least two letters, at least `EN_MIN_LOWER`
    lowercase occurrences in the English Tatoeba sentences and at least `EN_LOWER_SHARE` (40 %) of
    its mid-sentence occurrences lowercase. Names (`paul`, `york`, `europe`), brands (`facebook`) and initialisms (`tv`, `ii`)
    are not English words for this purpose: a French user correcting to `Paul` gets a name, not
    English, so they stay untagged.
A word that ranks at least `GAP` (64) byte steps better in English than in L is a candidate too,
whatever its case (the first version's rule): English names and months that L spells differently
(`england`, `germany`, `march`, `christmas`) are English text in L's list, unlike `paul`, which L
writes the same. Otherwise the rank of the word in L does not matter. The first version required the word to rank 64+ byte
steps better in English (the R2 gap), which never looked at English words that are frequent in
the foreign list too: fr `new` (rank 100 in fr, 56 in en), `world`, `love`, pt `time`, it `all`
(pre-tag audit D1). Why 5,000: English positions 0-4,999 are byte ranks 0-133 (all its function
words and its common vocabulary) and cover 91.2 % of the lowercase tokens of the English Tatoeba
sentences (92.8 % of those that are list words); 1,000 positions cover 77.6 %, 3,000 88.1 %. Going
on to 7,000 would add 2.0 points of coverage for 90-300 more tags per language (measured
2026-12-02), and the band below holds ever more names and web words.

What keeps a candidate NATIVE (clean evidence only)
---------------------------------------------------
The first version took hunspell and kaikki.org Wiktionary as native evidence. Both are polluted by
English headwords (`fr_TV.dic`: good, made, home; `sv_SE.dic`: think, said; the kaikki German
set: that, are, as, his, more, than, want): of the candidates tagged here, hunspell AND kaikki
accept 57 (de) to 242 (sv), e.g. sv `the and is like`, fr `love man news people`. They are shown
in the review column and decide nothing. The deciding evidence is native running text, compared
with the word's English frequency so that quoted English does not count:
  - `tatoeba`: Tatoeba sentences of L (sentences written in L by its speakers), the word written
    in lowercase (hyphenated compounds kept whole, so `part-time` is no evidence for `time`):
    at least 3 occurrences and a per-million rate at least `TATOEBA_RATIO` (0.5 %) of its rate in
    the English sentences. English quotes in French sentences (`love hotel`, `I love you`) sit at
    0.1-0.2 % of the English rate.
  - `ud`: Universal Dependencies treebanks of L, the lowercase form with a part of speech other
    than PROPN/X/SYM/PUNCT/NUM and no `Foreign=Yes`: at least 3 occurrences and at least
    `UD_RATIO` (2 %) of the English rate (the PUD treebanks translate English news; untagged
    English titles leave `of`, `and` at about 1.5 %).
  - `news` (sv, pt, de): a Leipzig news corpus of L, lowercase: at least 5 occurrences and at least
    `NEWS_RATIO` (5 %) of the English rate (news quotes English titles: sv `love` 0.5 %, `world`
    0.6 %, `back` 1.5 %).
  - `noun` (de only): German nouns are Capitalised. The Capitalised form is accepted by the German
    hunspell AND occurs Capitalised mid-sentence in the German Tatoeba sentences, not followed by
    another Capitalised word (so `New York` is no evidence for `new`), with the Tatoeba thresholds.
  - `elision`: the word is one of L's contraction keys and the form it writes (`ten` -> `t'en`,
    `quest` -> `qu'est`) occurs at least 3 times in L's Tatoeba sentences. The generated French
    table also holds keys whose forms nobody writes (`love` -> `l'ove`, `day` -> `d'ay`); those
    are no evidence.
  - `allowlist`: `scripts/dictionaries/<lang>/<lang>_origin_native.txt`, words that ARE words of
    L though the corpora are too small or too conversational to show them (it `do` "I give",
    fr `instance`, es `naval`, German Anglicisms like `shop`, `story`, sv `kind` "cheek"), each
    with its gloss. Written by a reader, reviewed with Gemini (below).
`FOREIGN_DESPITE_EVIDENCE` tags a word whatever the evidence says (Italian and Swedish `the`:
archaic spellings of `tè` / `te`, rank from English text; corpus noise the review found).

Review
------
`scripts/data/correction-origins-review-2026-12-02.tsv` holds the independent Gemini review of
the short (<= 4 letters) and top-2,000 tagged words, the hunspell/kaikki-accepted tagged words,
the corpus-native short words and the allowlists, with the decision taken on every disagreement.
Its `note` is copied into the review table.

Sources and cache
-----------------
Corpora are the caches under `~/.cache/cleverkeys-corpora/` (`tatoeba/<iso3>_sentences.tsv.bz2`,
`ud/<lang>_*.conllu`, `leipzig/<corpus>.tar.gz`, `hunspell/`, `kaikki/`); this script refuses to
run without them rather than tag without evidence. Counting the corpora takes a few minutes; the
counts are cached in `~/.cache/cleverkeys-corpora/origin-evidence/` keyed by the source files'
sizes and modification times.

The English list is NOT tagged yet (every English candidate of the old rank-gap rule is written
to the review TSV as `NATIVE-REVIEW`; `TODO` at `EN_NOTE`).

Usage
-----
    python3 scripts/build_correction_origins.py            # write the assets and the review TSV
    python3 scripts/build_correction_origins.py --check    # verify the assets match; exit 1 on drift
    python3 scripts/build_correction_origins.py --dump-review out.json   # the Gemini review sets

After writing: `CorrectionLanguageDriftTest` checks every tag against the shipped bins.
"""
from __future__ import annotations

import argparse
import bz2
import collections
import csv
import gzip
import json
import re
import struct
import subprocess
import sys
import tarfile
from dataclasses import dataclass, field
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
ASSETS = REPO / "src" / "main" / "assets" / "dictionaries"
DICT_DIR = REPO / "scripts" / "dictionaries"
CACHE = Path.home() / ".cache" / "cleverkeys-corpora"
EVIDENCE_CACHE = CACHE / "origin-evidence"
REVIEW_TSV = REPO / "docs" / "eval" / "2026-12-02-correction-origins.tsv"
GEMINI_REVIEW = REPO / "scripts" / "data" / "correction-origins-review-2026-12-02.tsv"

#: Every language that bundles a lexicon.
BUNDLED = ("en", "de", "es", "fr", "it", "pt", "sv")
FOREIGN = tuple(lang for lang in BUNDLED if lang != "en")

#: Tatoeba's ISO 639-3 codes.
TATOEBA = {"en": "eng", "de": "deu", "es": "spa", "fr": "fra", "it": "ita", "pt": "por", "sv": "swe"}

#: Leipzig news corpora used as a third native source (the larger Tatoeba sets need none).
NEWS = {"sv": "swe_news_2023_300K", "pt": "por-br_newscrawl_2011_300K", "de": "deu_news_2023_10K"}

#: English top band: positions 0..EN_BAND-1 of the English list (module doc: why 5,000).
EN_BAND = 5000
#: An English word is written lowercase in English text this often (Tatoeba) ...
EN_MIN_LOWER = 20
#: ... and lowercase in at least this share of its mid-sentence occurrences (else a name). Not
#: 0.5: quoted replies are Capitalised mid-sentence (`he said, "Yes."`), which put `yes` at 0.44;
#: the names and initialisms sit below 0.2 (`paul` 0, `york` 0, `tv` 0.00, `el` 0.07).
EN_LOWER_SHARE = 0.4
#: Single letters are no candidates (`x`, `h`: initials and units, not English words).
EN_MIN_LENGTH = 2

#: Native-evidence thresholds (module doc). Counts are occurrences; ratios compare the per-million
#: rate in L's corpus with the rate in the English Tatoeba sentences.
TATOEBA_MIN, TATOEBA_RATIO = 3, 0.005
UD_MIN, UD_RATIO = 3, 0.02
NEWS_MIN, NEWS_RATIO = 5, 0.05

#: Short words and the foreign list's most frequent words go to the independent review.
REVIEW_MAX_LEN = 4
REVIEW_TOP = 2000

#: Rank gap in byte-rank steps: a word this much more common in English is a candidate whatever its
#: case (module doc); also the English list's review rows (not tagged; see EN_NOTE).
GAP = 64
EN_ORIGIN_BAND = 64

#: hunspell dictionaries per language (cached LibreOffice dictionaries, see list_audit.py).
HUNSPELL = {
    "en": ("en_US", "en_GB"), "fr": ("fr_TV",), "de": ("de_DE_frami",),
    "es": ("es_ES", "es_MX", "es_AR"), "it": ("it_IT",), "pt": ("pt_BR", "pt_PT"), "sv": ("sv_SE",),
}

#: (list language, word) -> why the word IS tagged although the corpus evidence says native.
FOREIGN_DESPITE_EVIDENCE: dict[tuple[str, str], str] = {
    ("it", "the"): "Wiktionary lists `the` as a variant spelling of `tè` (tea); the list rank (80) is English text",
    ("sv", "the"): "Wiktionary lists `the` as an obsolete spelling of `te` (tea); the list rank is English text",
    # Corpus evidence that the review found to be English phrases, names or elisions
    # (scripts/data/correction-origins-review-2026-12-02.tsv, list C):
    ("de", "blue"): "review: Pure English (German is blau); only in English names, titles, or phrases",
    ("de", "bush"): "review: Pure English (German is Busch); only in proper names or English quotes",
    ("de", "com"): "review: Not a German word; only appears in .com domains or English text",
    ("de", "league"): "review: Pure English (German is Liga); only in English league names or titles",
    ("de", "moon"): "review: Pure English (German is Mond); only in English titles, names, or quotes",
    ("es", "app"): "review: unadapted English clipping (application); not a standard Spanish word in DLE",
    ("es", "apps"): "review: English plural of app; not a standard Spanish word",
    ("es", "bug"): "review: unadapted English computing term; not a standard Spanish word",
    ("es", "com"): "review: not a Spanish word (appears in .com domains or foreign text)",
    ("es", "hot"): "review: pure English adjective; not a Spanish word",
    ("es", "link"): "review: unadapted English loanword (Spanish is enlace); not in DLE",
    ("es", "mail"): "review: unadapted English word (Spanish is correo); not in DLE",
    ("es", "online"): "review: unadapted English word (Spanish is en línea); not in DLE",
    ("es", "per"): "review: pure English preposition or Latin phrase element (Spanish uses por)",
    ("es", "super"): "review: English spelling; the standalone Spanish word requires an accent (súper)",
    ("fr", "ad"): "review: English noun (advertisement) or Latin preposition only in fixed Latin phrases",
    ("fr", "da"): "review: Not a standalone French word (only in hyphenated oui-da, Russian loan, or uppercase acronym)",
    ("fr", "dare"): "review: English word (French uses only hyphenated dare-dare)",
    ("fr", "deep"): "review: Pure English adjective/noun appearing in English compounds or names",
    ("fr", "edge"): "review: Pure English noun appearing in English phrases or names",
    ("fr", "er"): "review: Pure English hesitation/word, not a French word",
    ("fr", "roll"): "review: Pure English word appearing in English phrases or names",
    ("fr", "ya"): "review: Not a standard French word (English slang or informal contraction of il y a)",
    ("it", "all"): "review: pure English; Italian uses all' with an apostrophe",
    ("it", "art"): "review: pure English (Italian is arte); only in foreign phrases like pop art",
    ("it", "bell"): "review: pure English; Italian uses bel or bell' with an apostrophe",
    ("it", "blue"): "review: pure English (Italian is blu); only in English phrases or titles",
    ("it", "com"): "review: not an Italian word; occurs in .com domains or English text",
    ("it", "deep"): "review: pure English; only in English phrases like deep web or deep learning",
    ("it", "dog"): "review: pure English (Italian is cane); only in compounds like hot dog",
    ("it", "en"): "review: not an Italian word; French/English/Spanish word or foreign phrase",
    ("it", "fast"): "review: pure English; only in English phrases like fast food or fast fashion",
    ("it", "food"): "review: pure English (Italian is cibo); only in English phrases like street food",
    ("it", "pot"): "review: pure English; not a standalone Italian word",
    ("it", "roll"): "review: pure English; only in foreign phrases like rock and roll or sushi roll",
    ("it", "root"): "review: pure English; only in English IT jargon or titles",
    ("it", "sex"): "review: pure English (Italian is sesso); only in compounds like sex symbol",
    ("it", "shop"): "review: pure English (Italian is negozio); only in compounds like coffee shop",
    ("it", "slow"): "review: pure English; only in English phrases like slow food or slow motion",
    ("pt", "ad"): "review: English abbreviation or Latin preposition, not a Portuguese word",
    ("pt", "art"): "review: English; Portuguese is arte",
    ("pt", "arts"): "review: English; Portuguese is artes",
    ("pt", "bin"): "review: English word / foreign name element, not Portuguese",
    ("pt", "bull"): "review: English (only in phrases like pit bull, Red Bull); Portuguese is touro",
    ("pt", "en"): "review: Spanish/French/English preposition; Portuguese is em",
    ("pt", "fast"): "review: English (only in phrases like fast food)",
    ("pt", "food"): "review: English (only in phrases like fast food)",
    ("pt", "golf"): "review: English/car model; Portuguese spelling of the sport is golfe",
    ("pt", "hip"): "review: English (only in hip hop)",
    ("pt", "hop"): "review: English (only in hip hop)",
    ("pt", "hot"): "review: English (only in phrases like hot dog)",
    ("pt", "per"): "review: Latin/English preposition (only in Latin phrases like per capita); Portuguese is por",
    ("pt", "pit"): "review: English (only in phrases like pit bull, pit stop)",
    ("pt", "roll"): "review: English (only in phrases like rock and roll)",
    ("pt", "sex"): "review: English (only in phrases like sex shop); Portuguese is sexo",
    ("pt", "sir"): "review: English title, not a Portuguese word",
    ("pt", "tie"): "review: English (only in tie-break)",
    ("pt", "video"): "review: English or unaccented misspelling; Portuguese requires accent (vídeo)",
    ("sv", "fame"): "review: English word; Swedish uses 'berömmelse' or 'rykte'",
    ("sv", "fuck"): "review: English profanity; not a standard Swedish word",
    ("sv", "tech"): "review: English word; Swedish uses 'teknik'",
    ("sv", "wars"): "review: English plural; Swedish for war/wars is 'krig'",
    ("sv", "wild"): "review: English adjective; Swedish is 'vild'",
    ("sv", "zone"): "review: English spelling; Swedish is 'zon'",
}

# TODO(maintainer review): tag the English list's clearly foreign function words (`qui`, `sur`,
# `wir`, `nach`, `comme`, `molto`, ...) once a reader has gone through the en rows of the review
# TSV; until then the English list is all native.
EN_NOTE = "en list not tagged yet: needs a reader (abbreviations, names, particles; module doc)"

#: Words: letters, hyphenated compounds kept whole (`part-time` is not `time`).
TOKEN = re.compile(r"[^\W\d_]+(?:-[^\W\d_]+)*")
#: Elided forms (`t'en`, `qu'est`), apostrophe-normalised before counting.
ELIDED = re.compile(r"[^\W\d_]+['’][^\W\d_]+")


# ----------------------------------------------------------------------------- the lists

def read_entries(lang: str) -> list[tuple[str, int]]:
    """(surface, byte rank) in file order from the bundled CKDT v2 `<lang>_enhanced.bin`.

    Header (little-endian): magic `CKDT`, version 2, language tag, word count at 12, canonical
    offset at 16; the canonical section is `uint16 len | utf-8 | uint8 rank` records.
    """
    buf = (ASSETS / f"{lang}_enhanced.bin").read_bytes()
    if buf[:4] != b"CKDT" or struct.unpack_from("<I", buf, 4)[0] != 2:
        sys.exit(f"{lang}_enhanced.bin: not CKDT v2")
    (count,) = struct.unpack_from("<I", buf, 12)
    (off,) = struct.unpack_from("<I", buf, 16)
    out: list[tuple[str, int]] = []
    for _ in range(count):
        (n,) = struct.unpack_from("<H", buf, off)
        out.append((buf[off + 2:off + 2 + n].decode("utf-8"), buf[off + 2 + n]))
        off += n + 3
    return out


@dataclass(frozen=True)
class WordList:
    """One bundled list: best byte rank and position (0 = most frequent) per lowercase word."""
    ranks: dict[str, int]
    positions: dict[str, int]

    @staticmethod
    def load(lang: str) -> "WordList":
        entries = read_entries(lang)
        ranks: dict[str, int] = {}
        positions: dict[str, int] = {}
        # Position = index after a stable sort by byte rank (ties keep file order); the drift test
        # computes the same order from the same file.
        for pos, (word, rank) in enumerate(sorted(entries, key=lambda e: e[1])):
            w = word.lower()
            if w not in ranks or rank < ranks[w]:
                ranks[w] = rank
            positions.setdefault(w, pos)
        return WordList(ranks, positions)


def read_curation(path: Path) -> dict[str, str]:
    """Words of a curated list (text before `#`) -> the gloss after it; empty when absent."""
    if not path.is_file():
        return {}
    out: dict[str, str] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        word, _, gloss = line.partition("#")
        word = word.strip().lower()
        if word:
            out[word] = gloss.strip()
    return out


def contraction_forms(lang: str) -> dict[str, str]:
    """The language's apostrophe-free alias keys -> the form each writes (`ten` -> `t'en`)."""
    path = ASSETS / f"contractions_{lang}.json"
    if not path.is_file():
        return {}
    return {k.lower(): v.lower().replace("’", "'") for k, v in json.loads(path.read_text(encoding="utf-8")).items()}


# ----------------------------------------------------------------------------- corpus counts

def _require(path: Path) -> Path:
    if not path.exists():
        sys.exit(f"missing corpus {path} (see the module doc: Sources and cache)")
    return path


def _sources(lang: str) -> list[Path]:
    """Every corpus file [lang]'s counts are built from (for the cache key)."""
    out = [_require(CACHE / "tatoeba" / f"{TATOEBA[lang]}_sentences.tsv.bz2")]
    out += sorted((CACHE / "ud").glob(f"{lang}_*.conllu"))
    if lang in NEWS:
        out.append(_require(CACHE / "leipzig" / f"{NEWS[lang]}.tar.gz"))
    return out


def _count(lang: str) -> dict:
    """Count [lang]'s corpora (module doc: what each count means)."""
    lower: collections.Counter[str] = collections.Counter()
    cap_mid: collections.Counter[str] = collections.Counter()      # Capitalised, mid-sentence
    upper_mid: collections.Counter[str] = collections.Counter()    # ALL CAPS, mid-sentence
    noun: collections.Counter[str] = collections.Counter()         # de: Capitalised, next not Capitalised
    elided: collections.Counter[str] = collections.Counter()
    tokens = 0
    with bz2.open(CACHE / "tatoeba" / f"{TATOEBA[lang]}_sentences.tsv.bz2", "rt", encoding="utf-8") as f:
        for line in f:
            parts = line.rstrip("\n").split("\t")
            if len(parts) < 3:
                continue
            text = parts[2]
            toks = TOKEN.findall(text)
            tokens += len(toks)
            for i, t in enumerate(toks):
                if t.islower():
                    lower[t] += 1
                elif i > 0 and t.isupper() and len(t) > 1:
                    upper_mid[t.lower()] += 1
                elif i > 0 and t[:1].isupper():
                    cap_mid[t.lower()] += 1
                    nxt = toks[i + 1] if i + 1 < len(toks) else ""
                    if lang == "de" and t[1:].islower() and not nxt[:1].isupper():
                        noun[t.lower()] += 1
            for m in ELIDED.findall(text):
                m = m.replace("’", "'")
                if m.islower():
                    elided[m] += 1
    ud: collections.Counter[str] = collections.Counter()
    ud_tokens = 0
    for path in sorted((CACHE / "ud").glob(f"{lang}_*.conllu")):
        for line in path.open(encoding="utf-8"):
            if not line or line[0] in "#\n":
                continue
            c = line.split("\t")
            if len(c) < 6 or "-" in c[0] or "." in c[0]:
                continue
            ud_tokens += 1
            if c[3] in ("PROPN", "X", "SYM", "PUNCT", "NUM") or "Foreign=Yes" in c[5]:
                continue
            if c[1].islower():
                ud[c[1]] += 1
    news: collections.Counter[str] = collections.Counter()
    news_tokens = 0
    if lang in NEWS:
        with tarfile.open(CACHE / "leipzig" / f"{NEWS[lang]}.tar.gz") as t:
            member = next(m for m in t.getnames() if m.endswith("-words.txt"))
            for row in t.extractfile(member).read().decode("utf-8").splitlines():
                p = row.split("\t")
                if len(p) < 3:
                    continue
                n = int(p[2])
                news_tokens += n
                if p[1].islower() and TOKEN.fullmatch(p[1]):
                    news[p[1]] += n
    return {"tokens": tokens, "lower": lower, "cap_mid": cap_mid, "upper_mid": upper_mid, "noun": noun,
            "elided": elided, "ud_tokens": ud_tokens, "ud": ud, "news_tokens": news_tokens, "news": news}


def counts(lang: str) -> dict:
    """[lang]'s corpus counts, from the cache when its sources are unchanged."""
    key = [[p.name, p.stat().st_size, int(p.stat().st_mtime)] for p in _sources(lang)]
    path = EVIDENCE_CACHE / f"{lang}.json.gz"
    if path.is_file():
        with gzip.open(path, "rt", encoding="utf-8") as f:
            cached = json.load(f)
        if cached.get("key") == key:
            return cached["counts"]
    print(f"{lang}: counting corpora (cached afterwards in {EVIDENCE_CACHE})", file=sys.stderr)
    data = _count(lang)
    EVIDENCE_CACHE.mkdir(parents=True, exist_ok=True)
    with gzip.open(path, "wt", encoding="utf-8") as f:
        json.dump({"key": key, "counts": data}, f, ensure_ascii=False)
    return json.loads(json.dumps(data))


def per_million(n: int, total: int) -> float:
    return n * 1e6 / total if total else 0.0


# ----------------------------------------------------------------------------- dictionaries (display)

def hunspell_accepts(lang: str, tokens: list[str]) -> set[str]:
    """The tokens a cached hunspell dictionary of [lang] accepts; exits when none is cached."""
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


def gemini_review() -> dict[tuple[str, str], str]:
    """(lang, word) -> the review note (`scripts/data/correction-origins-review-*.tsv`)."""
    if not GEMINI_REVIEW.is_file():
        return {}
    with GEMINI_REVIEW.open(encoding="utf-8") as f:
        rows = csv.DictReader((line for line in f if not line.startswith("#")), delimiter="\t")
        return {(r["lang"], r["word"]): f"review: Gemini {r['gemini']}; {r['decision']} ({r['reason']})" for r in rows}


# ----------------------------------------------------------------------------- the decision

@dataclass(frozen=True)
class Candidate:
    """One candidate and what decided it."""
    lang: str
    word: str
    origin: str
    rank: int
    origin_rank: int
    position: int
    origin_position: int
    evidence: tuple[str, ...]
    display: tuple[str, ...]
    decision: str
    note: str


@dataclass
class Context:
    """Everything the decision reads, loaded once."""
    lists: dict[str, WordList] = field(default_factory=dict)
    counts: dict[str, dict] = field(default_factory=dict)
    review: dict[tuple[str, str], str] = field(default_factory=dict)

    @staticmethod
    def load() -> "Context":
        ctx = Context()
        ctx.lists = {lang: WordList.load(lang) for lang in BUNDLED}
        ctx.counts = {lang: counts(lang) for lang in BUNDLED}
        ctx.review = gemini_review()
        return ctx

    def english_rate(self, word: str) -> float:
        en = self.counts["en"]
        return per_million(en["lower"].get(word, 0), en["tokens"])

    def is_english_word(self, word: str) -> bool:
        """Written lowercase in English text: not a name, brand or initialism (module doc)."""
        en = self.counts["en"]
        low = en["lower"].get(word, 0)
        total = low + en["cap_mid"].get(word, 0) + en["upper_mid"].get(word, 0)
        return len(word) >= EN_MIN_LENGTH and low >= EN_MIN_LOWER and low >= EN_LOWER_SHARE * total


def native_evidence(ctx: Context, lang: str, word: str, de_nouns: set[str],
                    forms: dict[str, str], allow: dict[str, str]) -> list[str]:
    """The clean evidence that [word] is a word of [lang] (module doc), as `source:count` items."""
    c = ctx.counts[lang]
    en = ctx.english_rate(word)
    out: list[str] = []
    n = c["lower"].get(word, 0)
    if n >= TATOEBA_MIN and per_million(n, c["tokens"]) >= TATOEBA_RATIO * en:
        out.append(f"tatoeba:{n}")
    n = c["ud"].get(word, 0)
    if n >= UD_MIN and per_million(n, c["ud_tokens"]) >= UD_RATIO * en:
        out.append(f"ud:{n}")
    n = c["news"].get(word, 0)
    if n >= NEWS_MIN and per_million(n, c["news_tokens"]) >= NEWS_RATIO * en:
        out.append(f"news:{n}")
    if lang == "de":
        n = c["noun"].get(word, 0)
        if word in de_nouns and n >= TATOEBA_MIN and per_million(n, c["tokens"]) >= TATOEBA_RATIO * en:
            out.append(f"noun:{n}")
    form = forms.get(word)
    if form is not None and c["elided"].get(form, 0) >= TATOEBA_MIN:
        out.append(f"elision:{form}")
    if word in allow:
        out.append("allowlist")
    return out


def candidates_for(ctx: Context, lang: str) -> list[Candidate]:
    """Every English top-band word of [lang]'s list with its evidence and decision."""
    own, en = ctx.lists[lang], ctx.lists["en"]
    words = sorted(w for w in own.ranks if w in en.ranks and len(w) >= EN_MIN_LENGTH and (
        (en.positions[w] < EN_BAND and ctx.is_english_word(w)) or en.ranks[w] + GAP <= own.ranks[w]))
    capitalised = [w[:1].upper() + w[1:] for w in words]
    de_nouns = {w.lower() for w in hunspell_accepts(lang, capitalised)} if lang == "de" else set()
    hun = hunspell_accepts(lang, words)
    wik = kaikki(lang)
    forms = contraction_forms(lang)
    allow = read_curation(DICT_DIR / lang / f"{lang}_origin_native.txt")
    unknown = sorted(set(allow) - set(words))
    if unknown:
        sys.exit(f"{lang}_origin_native.txt: not candidates (stale or misspelt): {unknown}")
    out: list[Candidate] = []
    for word in words:
        ev = native_evidence(ctx, lang, word, de_nouns, forms, allow)
        display = tuple(x for x, ok in (("hunspell", word in hun), ("wiktionary", word in wik)) if ok)
        key = (lang, word)
        if key in FOREIGN_DESPITE_EVIDENCE:
            decision, note = "TAG", FOREIGN_DESPITE_EVIDENCE[key]
        elif ev:
            decision, note = "NATIVE", allow.get(word, "")
        else:
            decision, note = "TAG", ""
        review = ctx.review.get(key)
        if review:
            # A review-derived override already names its source; show the review row alone.
            note = review if note.startswith("review:") or not note else f"{note}; {review}"
        out.append(Candidate(lang, word, "en", own.ranks[word], en.ranks[word], own.positions[word],
                             en.positions[word], tuple(ev), display, decision, note))
    return out


def english_candidates(ctx: Context) -> list[Candidate]:
    """The English list's rank-gap rows (review only; the English list is not tagged)."""
    own = ctx.lists["en"]
    out: list[Candidate] = []
    for word in sorted(own.ranks):
        rank = own.ranks[word]
        best: tuple[str, int] | None = None
        for o in FOREIGN:
            r = ctx.lists[o].ranks.get(word)
            if r is None or r + GAP > rank or r >= EN_ORIGIN_BAND:
                continue
            if best is None or r < best[1]:
                best = (o, r)
        if best is not None:
            o, r = best
            out.append(Candidate("en", word, o, rank, r, own.positions[word], ctx.lists[o].positions[word],
                                 (), (), "NATIVE-REVIEW", EN_NOTE))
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


def review_sets(cands: list[Candidate]) -> dict[str, list[str]]:
    """What the independent review reads for one language (module doc: Review)."""
    short_or_top = lambda c: len(c.word) <= REVIEW_MAX_LEN or c.position < REVIEW_TOP  # noqa: E731
    return {
        "tagged": [c.word for c in cands if c.decision == "TAG" and (short_or_top(c) or c.display)],
        "allowlist": [c.word for c in cands if "allowlist" in c.evidence],
        "corpus_native": [c.word for c in cands
                          if c.decision == "NATIVE" and "allowlist" not in c.evidence and short_or_top(c)],
    }


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--check", action="store_true", help="verify the shipped assets; exit 1 on drift")
    ap.add_argument("--dump-review", type=Path, help="write the review sets (JSON) and exit")
    args = ap.parse_args()

    ctx = Context.load()
    review = ["lang\tword\torigin\tlist_rank\torigin_rank\tlist_pos\torigin_pos\tevidence\tdictionaries\tdecision\tnote"]
    for c in sorted(english_candidates(ctx), key=lambda c: (c.origin_rank, c.word)):
        review.append("\t".join([c.lang, c.word, c.origin, str(c.rank), str(c.origin_rank), str(c.position),
                                 str(c.origin_position), "-", "-", c.decision, c.note]))
    drift = False
    dump: dict[str, dict[str, list[str]]] = {}
    for lang in FOREIGN:
        cands = candidates_for(ctx, lang)
        dump[lang] = review_sets(cands)
        tags = [c for c in cands if c.decision == "TAG"]
        for c in sorted(cands, key=lambda c: (c.decision, c.origin_position, c.word)):
            review.append("\t".join([c.lang, c.word, c.origin, str(c.rank), str(c.origin_rank), str(c.position),
                                     str(c.origin_position), ",".join(c.evidence) or "-",
                                     ",".join(c.display) or "-", c.decision, c.note or "-"]))
        path = ASSETS / f"word_origins_{lang}.tsv"
        text = asset_text(lang, tags)
        print(f"{lang}: {len(cands)} candidates, {len(tags)} tagged, {len(cands) - len(tags)} native", file=sys.stderr)
        if args.dump_review or args.check:
            if args.check and (path.read_text(encoding="utf-8") if path.is_file() else None) != (text if tags else None):
                print(f"DRIFT: {path.name}", file=sys.stderr)
                drift = True
        elif tags:
            path.write_text(text, encoding="utf-8")
        elif path.is_file():
            path.unlink()
    if args.dump_review:
        args.dump_review.write_text(json.dumps(dump, ensure_ascii=False, indent=1), encoding="utf-8")
        return 0
    if args.check:
        return 1 if drift else 0
    REVIEW_TSV.write_text("\n".join(review) + "\n", encoding="utf-8")
    return 0


if __name__ == "__main__":
    sys.exit(main())
