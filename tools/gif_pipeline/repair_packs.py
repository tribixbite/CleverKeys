#!/usr/bin/env python3
"""
repair_packs.py — rewrite the metadata of already built packs, keeping their pictures.

The packs published in February 2026 carry wrong metadata although their pictures are fine:
every GIF is recorded as 200x200 with no duration, the search words contain the lowercased
Giphy id (a dead link, gh #149) and words glued to it, and categories were matched on parts of
words ("ok" in "pokemon" = Approve) with "Funny" for everything unmatched.

For each pack this reads the pictures in the ZIP and the pipeline's own records, builds a new
pack.db and writes a ZIP with the same pack_id, the same pictures byte for byte, and a higher
manifest version. Nothing is downloaded. --exclude takes GIFs out: their rows and their pictures.

Records (from the machine that ran the pipeline):
  --history  download_history.json        original-case Giphy ids, and the searched emotion
  --discord  discord_processed.jsonl      one discord_processed/metadata record per line

Usage:
    python repair_packs.py --packs published/ --output repaired/ \
        --history download_history.json --discord discord_processed.jsonl
"""

import argparse
import json
import re
import sqlite3
import struct
import sys
import tempfile
import zipfile
from collections import Counter
from pathlib import Path
from typing import Callable, Dict, Hashable, List, NamedTuple, Optional, Set
from urllib.parse import unquote, urlparse

sys.path.insert(0, str(Path(__file__).parent))
from build_database import CATEGORIES, STOP_WORDS

# Marks the case-preserved Giphy id inside search_text; the app reads it as Gif.GIPHY_ID_MARKER.
GIPHY_ID_MARKER = "gid:"

MAX_KEYWORDS = 25
MAX_CATEGORIES = 3

# Whole words (or phrases) that put a GIF in an emotion category. A GIF matching none gets no
# category: it stays in "All" and in search instead of being called funny.
CATEGORY_WORDS: Dict[int, str] = {
    1: "laugh laughs laughing laughed lol lmao lmfao rofl haha hahaha hahahaha funny hilarious comedy joke "
       "jokes joking humor humour giggle giggling giggles chuckle chuckling cackle cackling wheeze wheezing "
       "meme memes shitpost silly troll trolling trolled prank clown goofy",
    2: "angry anger mad rage raging furious pissed hate hatred triggered frustrated frustration annoyed "
       "annoying irritated grumpy rageface tantrum fury fuck stfu punch slap fight fighting|shut up|middle finger",
    3: "smug smirk smirking sarcastic sarcasm whatever eyeroll unimpressed dismissive condescending "
       "disdain stare staring glare|eye roll|eye rolling|rolling eyes|rolls eyes|side eye|judging you",
    4: "relaxed relax relaxing calm peaceful chill chilling chillin zen cozy comfy sleep sleeping sleepy nap "
       "asleep bed bedtime goodnight yawn yawning tired meditate meditation|good night",
    5: "disgusted disgusting disgust gross ew eww ewww yuck yucky nasty vomit vomiting puke puking barf "
       "revolting stinky smelly",
    6: "awkward embarrassed embarrassing cringe cringing facepalm oops uncomfortable shy blush blushing "
       "nervous sweating confused confusion confusing huh",
    7: "excited exciting excitement yay hype hyped hyping pumped stoked thrilled woohoo woo celebrate "
       "celebrating celebration party partying pog poggers pogchamp dance dancing dances jump jumping "
       "cheer cheering|lets go|let s go",
    8: "scared scary afraid terrified terrifying fear horror panic panicking spooky creepy nightmare scream "
       "screaming screams jumpscare hide hiding",
    9: "sorry apologize apology apologies apologise regret regrets guilt guilty forgive mybad|my bad",
    10: "happy happiness smile smiling smiles joy joyful cheerful pleased glad delighted wholesome grin "
        "grinning birthday",
    11: "love loves loved loving lovely heart hearts kiss kisses kissing kissy romantic romance crush hug hugs "
        "hugging cuddle cuddles cuddling affection adore adorable cute sweet kawaii aww awww snuggle "
        "headpat pat pats petting valentine valentines",
    12: "proud pride victory victorious win wins winner winning flex flexing champion champions boss nailed "
        "gigachad sigma triumph trophy|like a boss|nailed it",
    13: "relieved relief phew whew exhale finally|close call",
    14: "sad sadness cry crying cries cried tears tear depressed depressing depression heartbroken sob sobbing "
        "sobs devastated upset lonely rip pain|broken heart|miss you",
    15: "ashamed shame shameful fail fails failed failure mortified humiliated disappointed disappointing "
        "disappointment loser",
    16: "surprised surprise surprising shocked shocking shock omg wow whoa woah shook mindblown stunned amazed damn "
        "amazing gasp gasping wtf unexpected speechless|mind blown|jaw drop|oh my god|what the",
    17: "yes yep yeah yup agree agreed agrees approve approved approves approval ok okay thumbsup nod nodding "
        "nods correct exactly perfect applause clap clapping bravo salute nice great respect thanks|thank you|thumbs up|good job|well done|"
        "nice one|high five",
}


def _compile_categories() -> Dict[int, "tuple[Set[str], List[str]]"]:
    out = {}
    for cat, spec in CATEGORY_WORDS.items():
        words, *phrases = spec.split("|")
        out[cat] = (set(words.split()), [f" {p} " for p in phrases])
    return out


_CATEGORY_RULES = _compile_categories()


def tokens(text: str) -> List[str]:
    """Lowercase words of any script; punctuation, hyphens and underscores separate them."""
    return [w for w in re.split(r"[\W_]+", unquote(text or "").lower()) if w]


def is_id_like(word: str) -> bool:
    """A media id or hash rather than a word: a long number, or a long hex string with a digit."""
    return bool(re.fullmatch(r"\d{7,}|(?=.*\d)[0-9a-f]{16,}", word))


def search_words(words: List[str], drop: Optional[str] = None) -> List[str]:
    """Search terms: stop words, ids and [drop] removed, then joined neighbours ("mindblown")."""
    kept: List[str] = []
    for w in words:
        if w in STOP_WORDS or w in ("gifs", "tenor", "giphy") or w == drop or w in kept or is_id_like(w):
            continue
        if len(w) > 1 or not w.isascii():
            kept.append(w)
    joined = [a + b for a, b in zip(kept, kept[1:]) if len(a) >= 3 and len(b) >= 3 and a + b not in kept]
    return (kept + list(dict.fromkeys(joined)))[:MAX_KEYWORDS]


def with_common_words(found: List[str], words: List[str]) -> List[str]:
    """[found] and then the common words it left out: the app asks for every word typed ("thank you")."""
    if not found:
        return found
    rest = [w for w in dict.fromkeys(words) if w not in found and w in STOP_WORDS | {"t", "s", "re", "m"} and w not in ("gif", "image")]
    return found + rest


def categories_of(words: List[str], known: Optional[int] = None) -> List[int]:
    """Emotion categories by whole words; [known] (what the GIF was searched for) comes first."""
    have, line = set(words), " " + " ".join(words) + " "
    found = [known] if known else []
    for cat, (single, phrases) in _CATEGORY_RULES.items():
        if cat not in found and (have & single or any(p in line for p in phrases)):
            found.append(cat)
    return found[:MAX_CATEGORIES]


def load_tags(path: Path, key: Callable[[Dict], Hashable]) -> Dict[Hashable, List[str]]:
    """The phrases tag_gifs.py wrote for each GIF, best first, by [key] of its record."""
    tags = {}
    for line in path.read_text().splitlines():
        t = json.loads(line)
        phrases = t["reactions"] + [t["source"]] + t["subjects"] + t["actions"] + [t["text"]]
        tags[key(t)] = [p for p in phrases if p.strip()]
    return tags


def phrase_search_words(phrases: List[str]) -> List[str]:
    """Search terms of separate phrases: words are joined ("thumbsup") only within one phrase."""
    parts = [search_words(tokens(p)) for p in phrases]
    return list(dict.fromkeys(w for part in parts for w in part))[:MAX_KEYWORDS]


class Picture(NamedTuple):
    width: int
    height: int
    duration_ms: int
    size: int


def webp_info(data: bytes) -> Optional[Picture]:
    """Canvas size and total animation time of a WebP, from its RIFF chunks."""
    if data[:4] != b"RIFF" or data[8:12] != b"WEBP":
        return None
    pos, width, height, duration = 12, 0, 0, 0
    while pos + 8 <= len(data):
        kind, length = data[pos:pos + 4], struct.unpack("<I", data[pos + 4:pos + 8])[0]
        body = data[pos + 8:pos + 8 + length]
        if kind == b"VP8X":
            width = 1 + int.from_bytes(body[4:7], "little")
            height = 1 + int.from_bytes(body[7:10], "little")
        elif kind == b"ANMF":
            duration += int.from_bytes(body[12:15], "little")
        elif kind == b"VP8 " and not width:
            width, height = (v & 0x3FFF for v in struct.unpack("<HH", body[6:10]))
        elif kind == b"VP8L" and not width:
            bits = int.from_bytes(body[1:5], "little")
            width, height = 1 + (bits & 0x3FFF), 1 + ((bits >> 14) & 0x3FFF)
        pos += 8 + length + (length & 1)
    return Picture(width, height, duration, len(data)) if width and height else None


class Records:
    """The pipeline's own records, looked up per GIF."""

    def __init__(self, history: Optional[Path], discord: Optional[Path], tags: Optional[Path] = None):
        self.giphy_ids: Dict[str, str] = {}
        self.searched: Dict[str, int] = {}
        self.discord: Dict[int, Dict] = {}
        self.tags = load_tags(tags, lambda t: int(t["id"])) if tags else {}
        names = {c["name"].lower(): i for i, c in CATEGORIES.items()}
        names["laugh"] = names["funny"]
        if history:
            h = json.loads(history.read_text())
            for gid in h["downloaded_ids"]:
                if self.giphy_ids.setdefault(gid.lower(), gid) != gid:
                    raise SystemExit(f"two Giphy ids differ only in case: {gid}")
            for name, entry in h["categories"].items():
                for gid in entry.get("ids", []):
                    self.searched[gid] = names[name]
        if discord:
            for line in discord.read_text().splitlines():
                rec = json.loads(line)
                self.discord[int(rec["id"])] = rec

    def describe(self, gif_id: int, old_search: str) -> "tuple[str, List[int]]":
        """(search_text, categories) of a GIF; [old_search] is what the published pack holds."""
        rec = self.discord.get(gif_id)
        if rec:
            words = tokens(re.sub(r"-gif(-\d+)?$", "", rec["slug"])) + tokens(rec["description"])
            found = search_words(words)
            if not found and gif_id in self.tags:
                found = phrase_search_words(self.tags[gif_id])
                words = [w for p in self.tags[gif_id] for w in tokens(p)]
            return " ".join(with_common_words(found, words)), categories_of(words)
        old = [t for t in old_search.split() if not t.startswith(GIPHY_ID_MARKER)]
        low = next((t for t in old if t in self.giphy_ids), None)
        if low is None:
            return old_search, categories_of(old)
        # The published words are single words first, joined neighbours after them. The id was the
        # last single word, so everything behind it is a joined pair, rebuilt here without the id.
        words = old[:old.index(low)]
        gid = self.giphy_ids[low]
        text = " ".join(search_words(words, drop=low) + [GIPHY_ID_MARKER + gid])
        return text, categories_of(words, self.searched.get(gid))


def gif_key(url: str) -> str:
    """One key per GIF under different links; the same rules as gifKey in stoatcord-bot's gif-extract.ts."""
    u = urlparse(re.sub(r"[|*,.!?;:~`\\]+$", "", url))
    host = re.sub(r"^www\.", "", (u.hostname or ""))
    if host in ("cdn.discordapp.com", "media.discordapp.net"):
        return "discord:" + u.path
    if host == "tenor.com":
        m = re.match(r"^/(?:[a-z]{2}(?:-[a-z]{2})?/)?view/.*?(\d+)/?$", u.path, re.I)
        if m:
            return "tenor:" + m[1]
    if host.endswith("giphy.com"):
        m = re.search(r"/media/(?:v1\.[^/]+/)?([A-Za-z0-9]+)/", u.path) or re.match(r"^/gifs/(?:.*-)?([A-Za-z0-9]+)/?$", u.path)
        if m:
            return "giphy:" + m[1]
    return host + u.path.rstrip("/") + ("?" + u.query if u.query else "")


def excluded_ids(records: Records, lists: List[Path]) -> Set[int]:
    """Ids of the Discord GIFs whose links stand in [lists]; stops at a link no record has."""
    by_key: Dict[str, Set[int]] = {}
    for gif_id, rec in records.discord.items():
        by_key.setdefault(gif_key(rec["url"]), set()).add(gif_id)
    urls = [url for path in lists for url in path.read_text().split()]
    unknown = [url for url in urls if gif_key(url) not in by_key]
    if unknown:
        raise SystemExit(f"--exclude: {len(unknown)} links are not in --discord, the first is {unknown[0]}")
    return {gif_id for url in urls for gif_id in by_key[gif_key(url)]}


def repair(src: Path, dst: Path, records: Records, excluded: Set[int] = frozenset()) -> Counter:
    """Writes [src] with a rebuilt pack.db and without the [excluded] GIFs to [dst]."""
    stats: Counter = Counter()
    with tempfile.TemporaryDirectory() as tmp, zipfile.ZipFile(src) as zin:
        db_path = Path(tmp) / "pack.db"
        db_path.write_bytes(zin.read("pack.db"))
        manifest = json.loads(zin.read("manifest.json"))
        pictures: Dict[int, Picture] = {}
        for prefix in ("thumbs/", "full/"):  # the animation's own size and time win
            for name in zin.namelist():
                if name.startswith(prefix):
                    info = webp_info(zin.read(name))
                    if info:
                        pictures[int(Path(name).stem)] = info
        db = sqlite3.connect(db_path)
        rows = db.execute("SELECT gif_id, search_text FROM gifs").fetchall()
        db.execute("DELETE FROM gif_category_map")
        for gif_id, old in rows:
            if gif_id in excluded:
                db.execute("DELETE FROM gifs WHERE gif_id=?", (gif_id,))
                stats["left out"] += 1
                continue
            text, cats = records.describe(gif_id, old)
            pic = pictures.get(gif_id)
            stats["gifs"] += 1
            stats["without words"] += not text
            stats["with link"] += GIPHY_ID_MARKER in text
            stats["without category"] += not cats
            stats["without picture"] += pic is None
            if pic:
                db.execute("UPDATE gifs SET width=?, height=?, duration_ms=?, file_size=? WHERE gif_id=?", (*pic, gif_id))
            db.execute("UPDATE gifs SET search_text=? WHERE gif_id=?", (text, gif_id))
            db.executemany("INSERT INTO gif_category_map (category_id, gif_id) VALUES (?, ?)", [(c, gif_id) for c in cats])
        db.commit()
        db.execute("VACUUM")
        if db.execute("PRAGMA integrity_check").fetchone()[0] != "ok":
            raise SystemExit(f"{src.name}: the rebuilt database is damaged")
        db.close()
        manifest["version"] = int(manifest.get("version", 1)) + 1
        manifest["gif_count"] = stats["gifs"]
        with zipfile.ZipFile(dst, "w", compression=zipfile.ZIP_STORED) as zout:
            zout.writestr("manifest.json", json.dumps(manifest, separators=(",", ":")))
            zout.write(db_path, "pack.db")
            for item in zin.infolist():
                if item.filename in ("manifest.json", "pack.db"):
                    continue
                if not (item.filename.endswith(".webp") and int(Path(item.filename).stem) in excluded):
                    zout.writestr(item, zin.read(item))
    return stats


def main() -> None:
    parser = argparse.ArgumentParser(description="Rewrite the metadata of built packs, keeping their pictures")
    parser.add_argument("--packs", type=Path, required=True, help="Folder with the pack ZIPs")
    parser.add_argument("--output", type=Path, required=True, help="Folder for the repaired ZIPs")
    parser.add_argument("--history", type=Path, help="download_history.json of the Giphy pipeline")
    parser.add_argument("--discord", type=Path, help="Discord records, one JSON object per line")
    parser.add_argument("--tags", type=Path, help="Words for Discord GIFs that have none (tag_gifs.py writes them)")
    parser.add_argument("--exclude", type=Path, nargs="*", default=[],
                        help="Files with the links of Discord GIFs to take out, one per line (needs --discord)")
    parser.add_argument("--only", default="*.zip", help="Glob of pack files (default: all)")
    args = parser.parse_args()
    if args.output.resolve() == args.packs.resolve():
        raise SystemExit("--output must be another folder than --packs")
    args.output.mkdir(parents=True, exist_ok=True)
    records = Records(args.history, args.discord, args.tags)
    excluded = excluded_ids(records, args.exclude)
    for src in sorted(args.packs.glob(args.only)):
        print(src.name, dict(repair(src, args.output / src.name, records, excluded)), flush=True)


if __name__ == "__main__":
    main()
