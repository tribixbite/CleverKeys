#!/usr/bin/env python3
"""Junk review queue for a language word list: words no spellchecker and no dictionary knows.

`build_wordlist.py` keeps band 1 of wordfreq's stream unless a negative fires, so a list can hold
tokens that are words of no language: fragments of English contractions (`nt`, `ll`, `didn`),
other languages' function words, dropped-letter forms, tokeniser debris. `accent_twin_audit.py`
finds one family (a word typed without its accent); this script queues the rest for review.

It decides nothing. A list word is QUEUED when both hold:

  1. no hunspell oracle of the language accepts it, neither in lowercase nor Capitalised
     (the Capitalised probe keeps names and German nouns out, as in `accent_twin_audit.py`);
  2. Wiktionary has no entry for it in that language: it is absent from the kaikki.org extract
     of the English Wiktionary's entries for the language (headwords plus every listed
     inflected form), compared lowercase.

The queue is ranked by the word's wordfreq zipf in the language, most frequent first, because a
frequent non-word costs the most (it is offered on taps and swipes). Measured on the first run
(2026-12-01): 1-4 % of a list's 5,000 most frequent words are queued and about half of those
are junk; the rest are abbreviations, brand names and slang that both sources miss. So every
row needs a reader. Reviewed drops go to `scripts/dictionaries/<lang>/<lang>_junk_blocklist.txt`
(en: `en_blocklist.txt`), each with its reason after `#`.

Columns of the TSV (`--out`):

  word, zipf (wordfreq, the list's language), position (1 = the list's most frequent word),
  zipf_en (the word's English frequency), notes

`notes` carries hints, never verdicts: `UPPER` (an oracle accepts the all-caps form: an
initialism), `en>` (English frequency at least one zipf above the language's: likely English
text inside the corpus), `en-key:<form>` (the apostrophe-free key of an English contraction),
`2char`, `allow` (the language's allowlist force-keeps it), `key` (a contraction key of the
language itself, kept by the classifier as a function word).

Oracles: hunspell dictionaries by path without extension (`--oracle`, repeatable). Without the
flag the per-language defaults are looked up in `~/.cache/cleverkeys-corpora/hunspell/` (the
LibreOffice dictionaries the accent audits used; see `docs/eval/2026-11-20-accent-spellings.md`
for where each comes from) and then among the system dictionaries.

Wiktionary: `https://kaikki.org/dictionary/<Language>/kaikki.org-dictionary-<Language>.jsonl.gz`
(CC BY-SA, evidence only, nothing from it is shipped). The first run for a language streams the
file once and caches the word set as `~/.cache/cleverkeys-corpora/kaikki/<lang>-words.txt.gz`
with a `.json` sidecar (URL, Last-Modified, sha256 of the download, counts). `--offline` refuses
to download.

Usage:
  python3 scripts/list_audit.py --lang fr --out build/eval/list-audit/fr.tsv
  python3 scripts/list_audit.py --lang sv --top 5000 --out sv-top5k.tsv
  python3 scripts/list_audit.py --lang de --words /scratch/de_words.txt --oracle /x/de_DE_frami --out de.tsv
"""
from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import subprocess
import sys
import urllib.request
from dataclasses import dataclass
from pathlib import Path

try:
    from wordfreq import zipf_frequency
except ImportError:
    sys.exit("Missing: pip install wordfreq")

REPO = Path(__file__).resolve().parent.parent
DICT_DIR = REPO / "scripts" / "dictionaries"
ASSETS = REPO / "src" / "main" / "assets" / "dictionaries"
CACHE = Path.home() / ".cache" / "cleverkeys-corpora"
HUNSPELL_CACHE = CACHE / "hunspell"
KAIKKI_CACHE = CACHE / "kaikki"
KAIKKI_URL = "https://kaikki.org/dictionary/{name}/kaikki.org-dictionary-{name}.jsonl.gz"

#: English frequency this far above the language's own marks a word as probably English text.
ENGLISH_GAP = 1.0


@dataclass(frozen=True)
class AuditLang:
    """One language's evidence sources.

    @property kaikki   the language's name in kaikki.org URLs.
    @property oracles  default hunspell dictionaries, looked up in [HUNSPELL_CACHE] first and
                       then by name among the system dictionaries; a union when several.
    """
    kaikki: str
    oracles: tuple[str, ...]


LANGS: dict[str, AuditLang] = {
    "en": AuditLang("English", ("en_US", "en_GB")),
    "fr": AuditLang("French", ("fr_TV",)),            # Grammalecte "toutes variantes"
    "de": AuditLang("German", ("de_DE_frami",)),
    "es": AuditLang("Spanish", ("es_ES", "es_MX", "es_AR")),
    "it": AuditLang("Italian", ("it_IT",)),
    "pt": AuditLang("Portuguese", ("pt_BR", "pt_PT")),
    "sv": AuditLang("Swedish", ("sv_SE",)),
    "nl": AuditLang("Dutch", ("nl_NL",)),
}


def read_words(path: Path) -> list[str]:
    """A word list: the first tab-separated column of each line, `#` comment lines skipped."""
    with path.open(encoding="utf-8") as f:
        return [s.split("\t", 1)[0] for s in (line.strip() for line in f) if s and not s.startswith("#")]


def read_curation(path: Path) -> set[str]:
    """The words of an allow/blocklist (text before any `#`), empty when the file is absent."""
    if not path.exists():
        return set()
    with path.open(encoding="utf-8") as f:
        return {w for w in (line.split("#", 1)[0].strip().lower() for line in f) if w}


def resolve_oracles(names: tuple[str, ...]) -> list[str]:
    """Hunspell `-d` arguments for [names]: the cached dictionary when present, else the name
    itself (a system dictionary). A name found in neither place is skipped with a warning; no
    oracle at all is a hard failure, because every word would then be queued."""
    system = subprocess.run(["hunspell", "-D"], input="", capture_output=True, text=True).stderr
    out: list[str] = []
    for name in names:
        cached = HUNSPELL_CACHE / f"{name}.dic"
        if cached.is_file() and cached.with_suffix(".aff").is_file():
            out.append(str(cached.with_suffix("")))
        elif f"/{name}\n" in system:
            out.append(name)
        else:
            print(f"warning: no hunspell dictionary {name!r} in {HUNSPELL_CACHE} or the system paths",
                  file=sys.stderr)
    if not out:
        sys.exit(f"no hunspell oracle available of {names}: pass --oracle <path without extension>")
    return out


def accepted(tokens: list[str], oracles: list[str]) -> set[str]:
    """The tokens at least one oracle accepts (`hunspell -G` echoes accepted words).

    Fails loudly when hunspell cannot run or accepts nothing: a silent empty set would queue
    the whole list.
    """
    ok: set[str] = set()
    for oracle in oracles:
        run = subprocess.run(
            ["hunspell", "-d", oracle, "-i", "UTF-8", "-G"], input="\n".join(tokens),
            capture_output=True, text=True, check=True,
        )
        ok.update(line for line in run.stdout.split("\n") if line)
    if not ok and len(tokens) >= 100:
        sys.exit(f"hunspell accepted nothing with {oracles}: check the dictionary paths")
    return ok


def kaikki_words(lang: str, offline: bool) -> set[str]:
    """Lowercased headwords and listed forms of the language's kaikki.org Wiktionary extract.

    Cached as a sorted one-word-per-line gzip; the download is streamed (never held whole) and
    only single-token strings are kept, since a list word never contains a space.
    """
    words_path = KAIKKI_CACHE / f"{lang}-words.txt.gz"
    if words_path.is_file():
        with gzip.open(words_path, "rt", encoding="utf-8") as f:
            return {line.rstrip("\n") for line in f}
    if offline:
        sys.exit(f"--offline and no cached Wiktionary word set at {words_path}")
    url = KAIKKI_URL.format(name=LANGS[lang].kaikki)
    print(f"fetching {url} (once; cached under {KAIKKI_CACHE})", file=sys.stderr)
    KAIKKI_CACHE.mkdir(parents=True, exist_ok=True)
    request = urllib.request.Request(url, headers={"User-Agent": "list-audit/1.0"})
    words: set[str] = set()
    entries = 0
    digest = hashlib.sha256()
    with urllib.request.urlopen(request, timeout=120) as response:
        modified = response.headers.get("Last-Modified", "")

        class Hashing:
            """Feeds the raw download through sha256 on its way into gzip."""
            def read(self, n: int = -1) -> bytes:
                chunk = response.read(n)
                digest.update(chunk)
                return chunk

        with gzip.open(Hashing(), "rt", encoding="utf-8") as lines:  # type: ignore[arg-type]
            for line in lines:
                if not line.strip():
                    continue
                entry = json.loads(line)
                entries += 1
                head = entry.get("word")
                if isinstance(head, str) and head and " " not in head:
                    words.add(head.lower())
                for form in entry.get("forms") or ():
                    text = form.get("form") if isinstance(form, dict) else None
                    if isinstance(text, str) and text and " " not in text:
                        words.add(text.lower())
    if entries < 1000:
        sys.exit(f"{url}: only {entries} entries parsed; refusing to cache a truncated extract")
    tmp = words_path.with_suffix(".tmp")
    with gzip.open(tmp, "wt", encoding="utf-8") as f:
        f.write("\n".join(sorted(words)) + "\n")
    tmp.replace(words_path)
    (KAIKKI_CACHE / f"{lang}-words.json").write_text(json.dumps({
        "url": url, "last_modified": modified, "download_sha256": digest.hexdigest(),
        "entries": entries, "words": len(words),
    }, indent=2) + "\n", encoding="utf-8")
    print(f"cached {len(words):,} word forms from {entries:,} entries", file=sys.stderr)
    return words


def english_keys() -> dict[str, str]:
    """Apostrophe-free key -> display form of the English contraction tables (hint column only)."""
    out: dict[str, str] = {}
    for name in ("contractions_en.json", "contractions_non_paired.json"):
        path = ASSETS / name
        if path.is_file():
            for key, form in json.loads(path.read_text(encoding="utf-8")).items():
                if "'" in form:
                    out[key.lower()] = form
    return out


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--lang", required=True, choices=sorted(LANGS))
    ap.add_argument("--words", type=Path, default=None,
                    help="word list (default scripts/dictionaries/<lang>/<lang>_words.txt)")
    ap.add_argument("--oracle", action="append", default=None,
                    help="hunspell dictionary path without extension (repeat for a union); "
                         "replaces the language's defaults")
    ap.add_argument("--top", type=int, default=0,
                    help="audit only the N most frequent list words (default 0 = the whole list)")
    ap.add_argument("--offline", action="store_true", help="never download the Wiktionary extract")
    ap.add_argument("--out", type=Path, required=True, help="review queue TSV")
    args = ap.parse_args()

    lang = args.lang
    words_path = args.words or DICT_DIR / lang / f"{lang}_words.txt"
    zipf = {w: zipf_frequency(w, lang) for w in read_words(words_path)}
    ranked = sorted(zipf, key=lambda w: (-zipf[w], w))
    position = {w: i + 1 for i, w in enumerate(ranked)}
    scope = ranked[: args.top] if args.top else ranked

    oracles = args.oracle or resolve_oracles(LANGS[lang].oracles)
    lower_ok = accepted(scope, oracles)
    cap_ok = accepted([w[:1].upper() + w[1:] for w in scope], oracles)
    rejected = [w for w in scope if w not in lower_ok and (w[:1].upper() + w[1:]) not in cap_ok]
    upper_ok = accepted([w.upper() for w in rejected], oracles) if rejected else set()
    wiktionary = kaikki_words(lang, args.offline)
    queued = [w for w in rejected if w not in wiktionary]

    allow = read_curation(DICT_DIR / lang / f"{lang}_allowlist.txt")
    en_keys = english_keys() if lang != "en" else {}
    own_path = ASSETS / ("contractions_non_paired.json" if lang == "en" else f"contractions_{lang}.json")
    own_keys = {k.lower() for k in json.loads(own_path.read_text(encoding="utf-8"))} if own_path.is_file() else set()

    args.out.parent.mkdir(parents=True, exist_ok=True)
    with args.out.open("w", encoding="utf-8") as f:
        f.write(f"# list_audit.py --lang {lang}: {len(queued)} of {len(scope)} words rejected by hunspell "
                f"({', '.join(Path(o).name for o in oracles)}; lowercase and Capitalised) and absent "
                f"from kaikki.org {LANGS[lang].kaikki}. A review queue, not a drop list.\n"
                "# word\tzipf\tposition\tzipf_en\tnotes\n")
        for w in queued:
            z_en = zipf_frequency(w, "en") if lang != "en" else zipf[w]
            notes = []
            if w.upper() in upper_ok:
                notes.append("UPPER")
            if lang != "en" and z_en >= zipf[w] + ENGLISH_GAP:
                notes.append("en>")
            if w in en_keys:
                notes.append(f"en-key:{en_keys[w]}")
            if len(w) == 2:
                notes.append("2char")
            if w in allow:
                notes.append("allow")
            if w in own_keys:
                notes.append("key")
            f.write(f"{w}\t{zipf[w]:.2f}\t{position[w]}\t{z_en:.2f}\t{' '.join(notes) or '-'}\n")  # '-': an empty last column is trailing whitespace (SourceTextHygieneTest)
    top5k = sum(1 for w in queued if position[w] <= 5000)
    print(f"{lang}: {len(scope):,} words audited, {len(rejected):,} rejected by hunspell, "
          f"{len(queued):,} also absent from Wiktionary ({top5k} among the 5,000 most frequent) "
          f"-> {args.out}")


if __name__ == "__main__":
    main()
