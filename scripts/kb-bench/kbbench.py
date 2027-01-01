#!/usr/bin/env python3
"""Cross-keyboard benchmark harness (CleverKeys vs Gboard vs SwiftKey vs FUTO vs HeliBoard).

Every keyboard types into the same host app (hostapp/, one plain EditText that logs every text
change, the IME insets and touches under logcat tag KBB with CLOCK_MONOTONIC nanoseconds). Input
is injected by one on-phone process per batch (injector/Inj.java through app_process, as the
shell user), so the timing of a whole swipe or word does not depend on adb round trips; the
injector prints the same monotonic clock, so tap/insets/text timings line up without the host.

Subcommands (all take --phone note|saga|pixel|p11|saga2):
  snapshot        record the settings the bench may change (json in the run dir)
  restore         put them back from the snapshot and read them back
  setup KB        launch the host app and select keyboard KB (ime enable + ime set)
  calibrate KB    probe-tap the keyboard to measure its key hit areas (geometry json)
  verify KB       tap a..z once with the measured geometry and check the field reads them
  load KB         cold and warm keyboard show latency (--reps)
  run KB MODE SET tap | synth | replay over contractions | long | short | sentences | typos
  voice KB        play the LibriSpeech clips through the speaker while KB dictates
  score           aggregate every results file of a run dir into CSV + a markdown table

Results go to --out (default docs/eval/2026-12-21-keyboard-bench-data/<phone>/). Raw logcat and
injector output for every batch are kept next to the parsed jsonl, so every number can be
re-derived. Coordinates are display pixels (the logical size `wm size` reports, which is also
what screencap and input injection use).
"""
from __future__ import annotations

import argparse
import atexit
import json
import math
import random
import re
import statistics
import subprocess
import sys
import time
from dataclasses import dataclass, field
from pathlib import Path
from typing import Dict, List, Optional, Sequence, Tuple

HERE = Path(__file__).resolve().parent
REPO = HERE.parent.parent
FIX = HERE / "fixtures"
OUT_DEFAULT = REPO / "docs/eval/2026-12-21-keyboard-bench-data"
HOST_PKG = "org.kbbench.host"
HOST_ACT = f"{HOST_PKG}/.MainActivity"
ADB_PORT = "5038"
SEED = 20261220

PHONES: Dict[str, str] = {
    "pixel": "192.168.0.253:5555",
    "note": "192.168.0.55:5555",
    "saga": "192.168.0.202:5555",
    "p11": "192.168.0.168:5555",  # Pixel 11 Pro (added 2026-12-21, maintainer)
    "saga2": "192.168.1.243:5555",  # rooted Saga, Android 13 (added 2027-01-01)
}
# Never touch these (other agents / the host dev phone / reserved phones).
FORBIDDEN = {"192.168.0.81", "127.0.0.1", "emulator-5554", "192.168.0.83", "192.168.0.68"}

# Someone else's hands on the phone (2026-12-21: the Pixel 8 Pro was in use by a family member
# while a voice run waited on focus alone): before any input the phone must have seen no user
# activity for USER_IDLE_S, except activity that is our own input. Android's PowerManager counts
# every touch and key, real or injected, so the harness records when its own input last ended
# (one file per phone, shared by every process of a run) and treats activity at or before that
# moment (+ USER_INPUT_SLACK_S for the adb round trip) as ours.
USER_IDLE_S = 120
USER_INPUT_SLACK_S = 5.0
USER_IDLE_MAX_WAIT_S = 3600
USER_IDLE_POLL_S = 30


@dataclass(frozen=True)
class Keyboard:
    key: str
    name: str
    pkg: str
    ime: str  # component for `ime set`


KEYBOARDS: Dict[str, Keyboard] = {k.key: k for k in [
    Keyboard("cleverkeys", "CleverKeys", "tribixbite.cleverkeys",
             "tribixbite.cleverkeys/.CleverKeysService"),
    Keyboard("gboard", "Gboard", "com.google.android.inputmethod.latin",
             "com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME"),
    Keyboard("swiftkey", "Microsoft SwiftKey", "com.touchtype.swiftkey",
             "com.touchtype.swiftkey/com.touchtype.KeyboardService"),
    Keyboard("futo", "FUTO Keyboard", "org.futo.inputmethod.latin",
             "org.futo.inputmethod.latin/.LatinIME"),
    Keyboard("heliboard", "HeliBoard", "helium314.keyboard", "helium314.keyboard/.latin.LatinIME"),
]}

# Settings the bench may touch; snapshot/restore covers all of them.
SETTINGS: List[Tuple[str, str]] = [
    ("secure", "default_input_method"), ("secure", "enabled_input_methods"),
    ("system", "accelerometer_rotation"), ("system", "user_rotation"),
    ("global", "stay_on_while_plugged_in"), ("global", "verifier_verify_adb_installs"),
    ("global", "window_animation_scale"), ("global", "transition_animation_scale"),
    ("global", "animator_duration_scale"), ("global", "zen_mode"),
    ("system", "screen_off_timeout"),   # raised for a run on battery (Pixel 8 Pro, 2026-12-21)
]
# Recorded but never written back: the bench does not change these, so a difference at restore
# time is the owner's doing (the Pixel 11's night-time Do Not Disturb came on during a run,
# 2026-12-22; writing the old 0 back would have overridden it). restore() reports them only.
OBSERVE_ONLY = {("global", "zen_mode")}


# ─────────────────────────────── device ────────────────────────────────

class Phone:
    """adb wrapper bound to one test phone (always -P 5038 -s SERIAL)."""

    def __init__(self, name: str, out: Path):
        if name not in PHONES:
            sys.exit(f"unknown phone {name}")
        self.name = name
        self.serial = PHONES[name]
        if self.serial.split(":")[0] in FORBIDDEN:
            sys.exit("refusing a forbidden device")
        self.out = out / name
        self.out.mkdir(parents=True, exist_ok=True)
        self._size: Optional[Tuple[int, int]] = None

    def adb(self, *args: str, timeout: float = 120, check: bool = False,
            binary: bool = False) -> subprocess.CompletedProcess:
        cmd = ["adb", "-P", ADB_PORT, "-s", self.serial, *args]
        r = subprocess.run(cmd, stdin=subprocess.DEVNULL, capture_output=True, timeout=timeout,
                           text=not binary)
        if check and r.returncode != 0:
            raise RuntimeError(f"adb {' '.join(args)} failed: {r.stderr}")
        return r

    def sh(self, cmd: str, timeout: float = 120) -> str:
        out = self.adb("shell", cmd, timeout=timeout).stdout.replace("\r", "")
        if re.match(r"\s*input\b", cmd) or "app_process" in cmd:
            self.mark_input()   # touches/keys we just sent: our own user activity
        return out

    # ── someone else using the phone ──

    @property
    def _input_mark(self) -> Path:
        return Path.home() / ".cache" / f"kb-bench-lastinput-{self.name}"

    def mark_input(self) -> None:
        """Record (host epoch) that our own input to this phone ended now."""
        self._input_mark.parent.mkdir(parents=True, exist_ok=True)
        self._input_mark.write_text(f"{time.time():.3f}\n")

    def user_activity_age(self) -> float:
        """Seconds since the phone's last user activity (PowerManager: any touch or key)."""
        out = self.adb("shell", "dumpsys power", timeout=60).stdout
        m = re.search(r"\blastUserActivityTime=\d+ \((\d+) ms ago\)", out)
        if not m:
            raise RuntimeError("dumpsys power has no lastUserActivityTime: cannot tell if in use")
        return int(m.group(1)) / 1000.0

    def foreign_activity_after(self, wall_ms: float) -> Optional[float]:
        """Phone wall-clock ms of the last user activity if it came more than
        USER_INPUT_SLACK_S after `wall_ms` (our own last injected event, phone clock), else None.
        Catches someone picking the phone up while a clip plays."""
        out = self.sh("date +%s%3N; dumpsys power | grep -m1 -E '^ *lastUserActivityTime='")
        m = re.search(r"^(\d{13})\s.*?\((\d+) ms ago\)", out, re.S)
        if not m:
            raise RuntimeError(f"cannot read user activity: {out!r}")
        act = int(m.group(1)) - int(m.group(2))
        return float(act) if act > wall_ms + USER_INPUT_SLACK_S * 1000 else None

    def screen_ready(self) -> bool:
        """True when the screen is on with no keyguard, waking the phone if it only dozes.
        `isKeyguardShowing=true` also means "screen off" on a phone with no lock screen
        (Pixel 8 Pro, 2026-12-21: the maintainer removed its lock); waking such a phone is not
        unlocking it. Wake only when `dumpsys trust` says deviceLocked=0 for the current user
        and `locksettings get-disabled` is true (lock screen None); refuse when the device is
        locked, and refuse if a keyguard is still there after waking (a credential or swipe
        prompt is never answered by the harness)."""
        if "isKeyguardShowing=true" not in self.sh("dumpsys window | grep -m1 isKeyguardShowing"):
            return True
        trust = self.sh("dumpsys trust | grep -m1 '(current)'")
        disabled = self.sh("locksettings get-disabled").strip() == "true"
        if "deviceLocked=0" not in trust or not disabled:
            return False
        self.sh("input keyevent KEYCODE_WAKEUP")
        time.sleep(1.5)
        return "isKeyguardShowing=true" not in self.sh("dumpsys window | grep -m1 isKeyguardShowing")

    def battery_ok(self, floor: int = 30) -> bool:
        """False when the phone runs on battery below `floor` % (pause and report)."""
        out = self.sh("dumpsys battery")
        powered = re.search(r"(AC|USB|Wireless) powered: true", out) is not None
        m = re.search(r"\blevel: (\d+)", out)
        return powered or (m is not None and int(m[1]) >= floor)

    def wait_user_idle(self) -> None:
        """Block until nobody but us has touched the phone for USER_IDLE_S (poll every
        USER_IDLE_POLL_S); give up with an error after USER_IDLE_MAX_WAIT_S."""
        deadline = time.time() + USER_IDLE_MAX_WAIT_S
        while True:
            age = self.user_activity_age()
            act_t = time.time() - age
            try:
                ours = float(self._input_mark.read_text())
            except (OSError, ValueError):
                ours = 0.0
            if age >= USER_IDLE_S or act_t <= ours + USER_INPUT_SLACK_S:
                return
            if time.time() > deadline:
                raise RuntimeError(f"phone in use for {USER_IDLE_MAX_WAIT_S} s: stop")
            print(f"{time.strftime('%F %T')} {self.name}: user activity {age:.0f} s ago "
                  f"(not ours): waiting", flush=True)
            time.sleep(USER_IDLE_POLL_S)

    def size(self) -> Tuple[int, int]:
        if self._size is None:
            out = self.sh("wm size")
            m = re.findall(r"(\d+)x(\d+)", out)
            w, h = map(int, m[-1])  # override size if present (last line)
            self._size = (w, h)
        return self._size

    def focus(self) -> str:
        for line in self.sh("dumpsys window | grep -m1 mCurrentFocus").splitlines():
            return line.strip()
        return ""

    def guard(self, want: str = HOST_PKG) -> None:
        """Refuse to inject unless `want` holds input focus (taps would land elsewhere). Called
        before every input, so it first waits until no one else has used the phone lately."""
        self.wait_user_idle()
        f = self.focus()
        if want not in f:
            raise RuntimeError(f"GUARD: focus is {f!r}, wanted {want}")

    def current_ime(self) -> str:
        return self.sh("settings get secure default_input_method").strip()

    def logcat_clear(self) -> None:
        """Start reading the host app's log (tag KBB) from now on, streamed to the host for the
        whole batch. Reading the ring buffer once after the batch (`logcat -d`, until
        2026-12-21) lost the first items of long Gboard batches on phones with a 256 KiB
        buffer: the buffer overran before it was read. The phone's buffer size is a device
        setting and is left alone. The main buffer is never cleared either (other evidence);
        the stream starts at the phone's current time (-T)."""
        self._lc_stop()
        self._lc_since = self.sh("date +%m-%d\\ %H:%M:%S.000").strip()
        d = self.out / "raw"
        d.mkdir(exist_ok=True)
        self._lc_path = d / ".kbb-stream"
        self._lc_fh = open(self._lc_path, "w")
        self._lc_proc = subprocess.Popen(
            ["adb", "-P", ADB_PORT, "-s", self.serial, "logcat", "-T", self._lc_since,
             "-v", "raw", "-s", "KBB:I"],
            stdin=subprocess.DEVNULL, stdout=self._lc_fh, stderr=subprocess.DEVNULL)
        # A batch that raises (keyboard not shown, focus lost) exits without reaching
        # logcat_kbb(); without this the adb stream outlived the process (17 orphans on the
        # Saga, 2026-12-22). register once per Phone; _lc_stop is a no-op when stopped.
        if not getattr(self, "_lc_atexit", False):
            atexit.register(self._lc_stop)
            self._lc_atexit = True

    def _lc_stop(self) -> None:
        proc = getattr(self, "_lc_proc", None)
        if proc is None:
            return
        # SIGKILL: signals other than KILL can be blocked in processes this runs under
        proc.kill()
        proc.wait(10)
        self._lc_fh.close()
        self._lc_proc = None

    def logcat_kbb(self) -> List[str]:
        """The host app's log lines since logcat_clear(): stop the stream (after a moment for
        the last events to arrive) and return it. Without a stream, read the buffer once."""
        if getattr(self, "_lc_proc", None) is not None:
            time.sleep(1.0)
            self._lc_stop()
            text = self._lc_path.read_text(errors="replace")
            self._lc_path.unlink()
        else:
            since = getattr(self, "_lc_since", None)
            args = ["logcat", "-d", "-v", "raw", "-s", "KBB:I"]
            if since:
                args[2:2] = ["-T", since]
            text = self.adb(*args, timeout=60).stdout
        return [l for l in text.replace("\r", "").splitlines()
                if l and not l.startswith("-----")]

    def broadcast(self, action: str, extra: str = "") -> None:
        self.sh(f"am broadcast -p {HOST_PKG} -a org.kbbench.{action} {extra}")

    def screenshot(self, name: str) -> Path:
        """Full-resolution PNG plus a <1000 px JPEG copy for viewing (< 2000 px, < 4 MB)."""
        d = self.out / "shots"
        d.mkdir(exist_ok=True)
        png = d / f"{name}.png"
        png.write_bytes(self.adb("exec-out", "screencap -p", binary=True).stdout)
        try:
            from PIL import Image
            im = Image.open(png)
            sc = min(1.0, 1000 / max(im.size))
            im.convert("RGB").resize((int(im.size[0] * sc), int(im.size[1] * sc))).save(
                d / f"{name}-s.jpg", quality=80)
        except ImportError:
            pass
        return png

    def push_injector(self) -> None:
        self.adb("push", str(HERE / "out/inj.dex"), "/data/local/tmp/kbb-inj.dex", check=True)

    def inject(self, script: str, tag: str, timeout: float = 600) -> List[str]:
        """Run an injector script on the phone; return its output lines (UP/DOWN/MARK...)."""
        local = self.out / "raw" / f"{tag}.inj"
        local.parent.mkdir(exist_ok=True)
        local.write_text(script)
        self.adb("push", str(local), "/data/local/tmp/kbb-script.txt", check=True)
        self.guard()
        out = self.sh("CLASSPATH=/data/local/tmp/kbb-inj.dex app_process / Inj "
                      "/data/local/tmp/kbb-script.txt", timeout=timeout)
        (self.out / "raw" / f"{tag}.injout").write_text(out)
        if "GUARDFAIL" in out:
            raise RuntimeError(f"injector stopped: focus left the host app ({tag}): "
                               + next(l for l in out.splitlines() if "GUARDFAIL" in l))
        return out.splitlines()


# ───────────────────────────── host app log ────────────────────────────

@dataclass
class TextEvent:
    t: int          # CLOCK_MONOTONIC ns
    comp: Tuple[int, int]
    text: str


def unescape(s: str) -> str:
    return re.sub(r"\\(.)", lambda m: {"n": "\n", "r": "\r", "t": "\t"}.get(m.group(1),
                                                                         m.group(1)), s)


def parse_kbb(lines: Sequence[str]) -> Tuple[List[TextEvent], List[Tuple[str, int, List[str]]]]:
    """-> (text events, other events (kind, t_ns, fields))."""
    texts, other = [], []
    for l in lines:
        if l.startswith("TXT "):
            m = re.match(r"TXT (\d+) (-?\d+) (-?\d+) (-?\d+) \|(.*)\|$", l, re.S)
            if m:
                texts.append(TextEvent(int(m.group(1)), (int(m.group(2)), int(m.group(3))),
                                       unescape(m.group(5))))
        else:
            f = l.split()
            if len(f) >= 2 and f[1].isdigit():
                other.append((f[0], int(f[1]), f[2:]))
    return texts, other


def text_at(texts: Sequence[TextEvent], t_ns: int, default: str = "") -> str:
    """Field text as of monotonic time t_ns (the last change at or before it)."""
    cur = default
    for e in texts:
        if e.t <= t_ns:
            cur = e.text
        else:
            break
    return cur


def excluded(r: dict) -> bool:
    """A result row that is no measurement: its log lines were lost (`lost_log`) or the
    keyboard was not taking input for its whole batch (`no_keyboard`)."""
    return bool(r.get("lost_log") or r.get("no_keyboard"))


def parse_inj(lines: Sequence[str]) -> Dict[str, Tuple[float, int]]:
    """'KIND LABEL wall mono' lines -> {KIND:LABEL: (wall_ms, mono_ns)} (last wins)."""
    d = {}
    for l in lines:
        f = l.split()
        if len(f) >= 4 and f[0] in ("UP", "DOWN", "MARK", "EXEC"):
            try:
                d[f"{f[0]}:{f[1]}"] = (float(f[2]), int(f[3]))
            except ValueError:
                pass
    return d


# ────────────────────────────── fixtures ───────────────────────────────

def read_list(name: str) -> List[str]:
    return [l.strip() for l in (FIX / name).read_text().splitlines()
            if l.strip() and not l.startswith("#")]


@dataclass
class Item:
    target: str        # what should land in the field
    letters: List[str]  # word(s) as typed/swiped: letters only, one entry per word
    ambiguous: bool = False
    source: str = ""


def load_set(name: str) -> List[Item]:
    if name == "contractions":
        out = []
        for l in read_list("contractions.tsv"):
            t, le, a = l.split("\t")
            out.append(Item(t, [le], a == "1"))
        return out
    if name in ("long", "short"):
        return [Item(w, [w]) for w in read_list(f"{name}.txt")]
    if name in ("sentences", "jargon", "jargon2"):
        return [Item(s, s.split()) for s in read_list(f"{name}.txt")]
    if name == "typos":
        out = []
        for l in read_list("typos.tsv"):
            typo, target, src = l.split("\t")
            out.append(Item(target, [typo], source=src))
        return out
    raise SystemExit(f"unknown set {name}")


def load_traces() -> Dict[str, dict]:
    d = {}
    for l in (FIX / "replay_traces.jsonl").read_text().splitlines():
        r = json.loads(l)
        d[r["word"]] = r
    return d


FUTO_LAYOUT = json.loads((REPO / "web_demo/demo/models/en_qwerty.json").read_text())
FUTO_CENTRE = {k["letter"]: (k["cx"], k["cy"]) for k in FUTO_LAYOUT["keys"]}
ROWS = ["qwertyuiop", "asdfghjkl", "zxcvbnm"]


# ───────────────────────────── geometry ────────────────────────────────

@dataclass
class Geometry:
    """Measured key hit areas of one keyboard on one phone (display px)."""
    keyboard: str
    phone: str
    width: int
    height: int
    kb_top: int                       # IME window top (from the host app's IME insets)
    rows_y: List[float]               # centre y of the q-row, a-row, z-row
    row_spans: List[Tuple[int, int]]  # y extent of each letter row's hit area
    keys: Dict[str, Tuple[float, float]] = field(default_factory=dict)  # letter -> centre
    key_w: float = 0.0
    space: Tuple[float, float] = (0.0, 0.0)
    notes: str = ""

    def save(self, path: Path) -> None:
        path.write_text(json.dumps(self.__dict__, indent=1))

    @staticmethod
    def load(path: Path) -> "Geometry":
        d = json.loads(path.read_text())
        d["keys"] = {k: tuple(v) for k, v in d["keys"].items()}
        d["row_spans"] = [tuple(s) for s in d["row_spans"]]
        d["space"] = tuple(d["space"])
        return Geometry(**d)


def geom_path(ph: Phone, kb: str) -> Path:
    return ph.out / f"geometry-{kb}.json"


def ime_inset(ph: Phone) -> int:
    """Current IME bottom inset (px) from the host app's last INS line."""
    ph.logcat_clear()
    ph.broadcast("DUMP")
    time.sleep(0.3)
    ins = [l.split() for l in ph.logcat_kbb() if l.startswith("INS ")]
    if ins and len(ins[-1]) >= 4 and ins[-1][2] == "1":
        ph.nav_bar = int(ins[-1][4]) if len(ins[-1]) >= 5 else 0
        return int(ins[-1][3])
    return 0


def diff_char(before: str, after: str) -> str:
    """Classify what one probe tap did to the field: a letter, 'SPACE', 'DEL', 'NONE', '?'."""
    if after == before:
        return "NONE"
    if len(after) < len(before) and before.startswith(after):
        return "DEL"
    if after.startswith(before):
        add = after[len(before):]
        if add.strip() == "":
            return "SPACE"
        a = add.strip()
        if len(a) == 1 and a.isalpha():
            return a.lower()
        return "?" + a
    # a rewrite (autocorrect of the composing word, or a capitalised first letter): use the
    # last character if the length grew by one
    if len(after) == len(before) + 1 and after[-1].isalpha():
        return after[-1].lower()
    return "?"


def run_probe(ph: Phone, points: List[Tuple[float, float]], tag: str,
              gap_ms: int = 260, clear_every: int = 25) -> List[str]:
    """Tap each point once (clearing the field every `clear_every` taps) and classify what
    each tap did to the field."""
    script = [f"exec clear0 am broadcast -p {HOST_PKG} -a org.kbbench.CLEAR", "sleep 500"]
    for i, (x, y) in enumerate(points):
        if i and i % clear_every == 0:
            script += [f"guard g{i} {HOST_PKG}",
                       f"exec clear{i} am broadcast -p {HOST_PKG} -a org.kbbench.CLEAR",
                       "sleep 500"]
        script += [f"tap p{i} {x:.0f} {y:.0f}", f"sleep {gap_ms}", f"mark e{i}"]
    ph.logcat_clear()
    inj = parse_inj(ph.inject("\n".join(script), tag))
    lines = ph.logcat_kbb()
    (ph.out / "raw" / f"{tag}.kbb").write_text("\n".join(lines))
    texts, _ = parse_kbb(lines)
    res = []
    for i in range(len(points)):
        if f"UP:p{i}" not in inj or f"MARK:e{i}" not in inj:
            res.append("?")
            continue
        down_ns = inj[f"UP:p{i}"][1] - 60_000_000  # just before this tap's DOWN
        before = text_at(texts, down_ns)
        after = text_at(texts, inj[f"MARK:e{i}"][1])
        res.append(diff_char(before, after))
    return res


def runs(xs: List[float], labels: List[str]) -> List[Tuple[str, float, float]]:
    """Group consecutive equal labels -> (label, first_x, last_x)."""
    out: List[Tuple[str, float, float]] = []
    for x, l in zip(xs, labels):
        if out and out[-1][0] == l:
            out[-1] = (l, out[-1][1], x)
        else:
            out.append((l, x, x))
    return out


def row_ys(ys: Sequence[float], labels: Sequence[str], ri: int) -> List[float]:
    """The probe y's whose tap typed a letter of QWERTY row `ri`."""
    return [y for y, l in zip(ys, labels) if len(l) == 1 and l in ROWS[ri]]


def calibrate(ph: Phone, kb: str) -> Geometry:
    """Measure the keyboard's letter hit areas by probe taps into the host app.

    1. The IME inset gives the keyboard's top edge. 2. A vertical probe at x = 0.43 W from the
    bottom up (first the lower 66 % of the keyboard, then only as high as the q-row can be, so
    the suggestion strip / toolbar on top is never tapped) finds the space bar and the three
    letter rows (t/f/c column on QWERTY).
    3. A horizontal probe across each row's centre line every W/96 px finds the boundaries
    between neighbouring letters; interior keys' centres (middle of their two boundaries) give
    one pitch fitted jointly over the three rows plus a per-row offset. Theme-independent: it
    reads what each tap typed.
    """
    w, h = ph.size()
    inset = ime_inset(ph)
    if inset <= 0:
        raise RuntimeError("keyboard not shown (no IME inset)")
    # Prime: one tap in the middle of the keyboard, so a suggestion bar that only appears
    # with the first input (CleverKeys) is up before anything is measured; then clear.
    ph.inject(f"tap prime {0.5 * w:.0f} {h - 0.45 * inset:.0f}\nsleep 600\n"
              f"exec c am broadcast -p {HOST_PKG} -a org.kbbench.CLEAR\nsleep 600",
              f"probe-{kb}-prime")
    inset = ime_inset(ph)
    kb_top = h - inset
    ph.screenshot(f"kb-{kb}")
    step_y = max(6.0, inset / 70)
    x0 = 0.43 * w
    # Stage 1: the lower two thirds of the keyboard (space bar, z-row, a-row).
    ys = []
    # start above the navigation bar (3-button nav on the Saga: a probe at the bottom edge hit
    # Home, 2026-12-20) and never below the space bar's own row
    nav = getattr(ph, "nav_bar", 0)
    y = h - nav - 8.0
    while y > h - 0.66 * inset:
        ys.append(y)
        y -= step_y
    vlab = run_probe(ph, [(x0, yy) for yy in ys], f"probe-{kb}-vertical")
    # Stage 2: upwards only as far as the q-row can be (a-row top minus 1.25 a-row heights),
    # so the suggestion strip / toolbar above it is never tapped (Gboard's toolbar opens
    # dialogs: a probe that reached it opened the Translate consent, 2026-12-20).
    a_ys = row_ys(ys, vlab, 1)
    if len(a_ys) < 2:
        raise RuntimeError(f"stage 1 found no a-row: {runs(ys, vlab)}")
    a_top, a_bottom = min(a_ys), max(a_ys)
    limit = a_top - 1.25 * (a_bottom - a_top + step_y)
    ys2 = []
    while y > limit:
        ys2.append(y)
        y -= step_y
    vlab += run_probe(ph, [(x0, yy) for yy in ys2], f"probe-{kb}-vertical2")
    ys += ys2
    vr = runs(ys, vlab)
    # Each letter row: the y's whose tap typed a letter of that row. Keyboards with an
    # adaptive touch model (Gboard) blur the edges (a tap between c and the space bar can type
    # a space after a letter), so take the median y of the row's hits as its centre and the
    # hit extent as its span.
    spans, rows_y = [], []
    for ri in range(3):
        r_ys = row_ys(ys, vlab, ri)
        if len(r_ys) < 2:
            raise RuntimeError(f"vertical probe: row {ri} not found: {vr}")
        spans.append((int(min(r_ys)), int(max(r_ys))))
        rows_y.append(float(statistics.median(r_ys)))
    # The probe stops below the strip, so the q-row's measured span can be cut at its top:
    # then centre it one full row height above its (measured) bottom edge.
    full = (spans[1][1] - spans[1][0] + spans[2][1] - spans[2][0]) / 2 + step_y
    if spans[0][1] - spans[0][0] + step_y < 0.85 * full:
        rows_y[0] = spans[0][1] + step_y / 2 - full / 2
    space_ys = [yy for yy, l in zip(ys, vlab) if l == "SPACE" and yy > spans[2][1]]
    space_y = float(statistics.median(space_ys)) if space_ys else h - 0.12 * inset

    # Horizontal probes every W/96 along each row's centre line. The field is cleared every 4
    # taps so a keyboard's language model sees only short prefixes (an adaptive touch model
    # leans ambiguous taps towards likely continuations of a long composing word). The
    # per-letter medians are kept in the notes for reference; the centres come from key edges.
    keys: Dict[str, Tuple[float, float]] = {}
    step_x = w / 96  # ~11 px on these phones
    xs = [step_x / 2 + i * step_x for i in range(96)]
    med: Dict[str, float] = {}
    row_labels: List[List[str]] = []
    for ri, ry in enumerate(rows_y):
        lab = run_probe(ph, [(xx, ry) for xx in xs], f"probe-{kb}-row{ri}", clear_every=4)
        row_labels.append(lab)
        for c in ROWS[ri]:
            hit = [xx for xx, l in zip(xs, lab) if l == c]
            if hit:
                med[c] = float(statistics.median(hit))
    missing = [c for r in ROWS for c in r if c not in med]
    notes = f"no probe hit: {''.join(missing)}" if missing else ""
    # Key centres from key EDGES: the boundary between two neighbouring letters is the midpoint
    # between the last probe x that typed the left one and the first that typed the right one;
    # an interior key's centre is the middle of its two boundaries. All QWERTY letter keys on
    # these keyboards share one width, so one pitch is fitted jointly over the three rows
    # (least squares, per-row offset): probe medians alone are quantised to W/72 and skewed by
    # the gap each key owns, which put a/l/z/m ~10 px off on the Note10+ (pilot).
    centres: List[Tuple[int, int, float]] = []  # (row, index in row, centre x)
    for ri, r in enumerate(ROWS):
        lab = row_labels[ri]
        bounds: Dict[int, float] = {}
        for i in range(len(r) - 1):
            left = [xx for xx, l in zip(xs, lab) if l == r[i]]
            right = [xx for xx, l in zip(xs, lab) if l == r[i + 1]]
            if left and right and max(left) < min(right):
                bounds[i] = (max(left) + min(right)) / 2
        for i in range(1, len(r) - 1):
            if i - 1 in bounds and i in bounds:
                centres.append((ri, i, (bounds[i - 1] + bounds[i]) / 2))
    if len({ri for ri, _, _ in centres}) < 3:
        raise RuntimeError(f"edge fit: rows missing, centres {centres}")
    # joint fit x = off_r + pitch * i
    by_row = {ri: [(i, x) for rr, i, x in centres if rr == ri] for ri in range(3)}
    num = den = 0.0
    for ri, pts in by_row.items():
        mi = sum(i for i, _ in pts) / len(pts)
        mx = sum(x for _, x in pts) / len(pts)
        num += sum((i - mi) * (x - mx) for i, x in pts)
        den += sum((i - mi) ** 2 for i, _ in pts)
    pitch = num / den
    for ri, r in enumerate(ROWS):
        pts = by_row[ri]
        off = sum(x - pitch * i for i, x in pts) / len(pts)
        resid = max(abs(off + pitch * i - x) for i, x in pts)
        notes += f" row{ri}: {len(pts)} edge centres, max |edge centre - fit| {resid:.1f} px;"
        for i, c in enumerate(r):
            keys[c] = (off + pitch * i, rows_y[ri])
    notes += f" joint pitch {pitch:.1f} px;"
    ys_note = f" probe medians: {json.dumps(med)}"
    notes += ys_note
    kw = (keys["p"][0] - keys["q"][0]) / 9
    g = Geometry(kb, ph.name, w, h, kb_top, rows_y, spans, keys, kw, (w / 2, space_y), notes)
    g.save(geom_path(ph, kb))
    return g


# ───────────────────────────── gestures ────────────────────────────────

def tap_script(g: Geometry, letters: str, label: str, gap: int = 140) -> List[str]:
    out = []
    for i, c in enumerate(letters):
        x, y = g.keys[c]
        out += [f"tap {label}.{i} {x:.0f} {y:.0f}", f"sleep {gap}"]
    return out


def map_futo_point(g: Geometry, nx: float, ny: float) -> Tuple[float, float]:
    """Map a FUTO-normalised point onto this keyboard. y: piecewise linear through the three
    row centres (FUTO 1/6, 1/2, 5/6 -> measured rows_y), extrapolated with the nearest segment.
    x: per row, the least-squares line from FUTO key centres to measured key centres; between
    rows the two adjacent rows' lines are blended by the y fraction. So a touch 30 % of a key
    left of 'g' on FUTO's canvas lands 30 % of a key left of 'g' here."""
    fy = [FUTO_CENTRE["q"][1], FUTO_CENTRE["a"][1], FUTO_CENTRE["z"][1]]
    ty = g.rows_y
    seg = 0 if ny < fy[1] else 1
    y = ty[seg] + (ny - fy[seg]) * (ty[seg + 1] - ty[seg]) / (fy[seg + 1] - fy[seg])
    lines = []
    for r in ROWS:
        fx = [FUTO_CENTRE[c][0] for c in r]
        tx = [g.keys[c][0] for c in r]
        n = len(fx)
        mx, my = sum(fx) / n, sum(tx) / n
        sxx = sum((a - mx) ** 2 for a in fx)
        sxy = sum((a - mx) * (b - my) for a, b in zip(fx, tx))
        k = sxy / sxx
        lines.append((k, my - k * mx))
    frac = min(1.0, max(0.0, (ny - fy[seg]) / (fy[seg + 1] - fy[seg])))
    (k0, b0), (k1, b1) = lines[seg], lines[seg + 1]
    x = (1 - frac) * (k0 * nx + b0) + frac * (k1 * nx + b1)
    return x, y


MAX_START_DWELL_MS = 150


def cap_start_dwell(raw: List[List[float]]) -> List[List[float]]:
    """Shorten a trace's initial stationary dwell to MAX_START_DWELL_MS.

    FUTO's collection keyboard had no long-press popups, so some writers rest on the first key
    for 300+ ms before moving. Replayed on a keyboard with a long-press delay that becomes an
    accent popup instead of a swipe (pilot: Gboard typed "ẞ" for "please"). Points before the
    finger first moves half a key (0.05 in FUTO x) are dropped except the DOWN, and the rest
    of the trace is moved earlier so the dwell is at most MAX_START_DWELL_MS."""
    x0, y0, t0 = raw[0]
    i = next((k for k, (x, y, _) in enumerate(raw)
              if math.hypot(x - x0, (y - y0) * 0.3) > 0.05), len(raw) - 1)
    lag = raw[i][2] - t0 - MAX_START_DWELL_MS
    if lag <= 0 or i == 0:
        return raw
    return [raw[0]] + [[x, y, t - lag] for x, y, t in raw[i:]]


def replay_trace(g: Geometry, tr: dict) -> List[Tuple[int, float, float]]:
    pts = [(int(round(t)), *map_futo_point(g, x, y)) for x, y, t in cap_start_dwell(tr["pts"])]
    # Keep y within 0.4 row of the outer letter-row centres: a FUTO point at the very top edge
    # of the q-row would otherwise land in whatever a keyboard has above it (CleverKeys: a 3 dp
    # margin, then the suggestion bar), i.e. on no key, differently per keyboard.
    row = (g.rows_y[2] - g.rows_y[0]) / 2
    y_lo, y_hi = g.rows_y[0] - 0.4 * row, g.rows_y[2] + 0.4 * row
    # keep strictly increasing times (the injector schedules on them)
    out: List[Tuple[int, float, float]] = []
    for t, x, y in pts:
        if out and t <= out[-1][0]:
            t = out[-1][0] + 1
        out.append((t, min(max(x, 1), g.width - 2), min(max(y, y_lo), y_hi)))
    return out


# Synthetic timing profile, fitted to the 198 held-out FUTO traces (mapped onto the Note10+
# geometry) with `kbbench.py fit-timing`, by a grid search over these four constants against
# five statistics measured the same way on both (timing_stats). FUTO / synth with these values:
# median speed 1.35 / 1.34 key widths per 100 ms; min speed within 0.3 key of an interior key
# 0.36 / 0.28 of the trace median; at a doubled letter 0.073 / 0.084; time within 0.3 key of an
# interior key 142 / 112 ms, of a doubled letter 251 / 304 ms. The floors are fractions of full
# speed (vmax); SLOW_RADIUS is the half-width of the slow zone around a key, in key widths.
SYNTH_VMAX_KW_PER_100MS = 2.2
SYNTH_FLOOR_INTERIOR = 0.20
SYNTH_FLOOR_DOUBLE = 0.04
SYNTH_SLOW_RADIUS = 0.6


def synth_trace(g: Geometry, word: str, rng: random.Random,
                cues: bool = True) -> List[Tuple[int, float, float]]:
    """Synthetic swipe through the key centres with human-like noise and timing.

    Anchors: each distinct consecutive letter's centre, jittered by N(0, 0.18 key) per axis
    (start and end N(0, 0.12)). The path is a Catmull-Rom spline through the anchors (corners
    are rounded as people do), sampled every 8 ms, with a 60 ms dwell at the start.
    Speed: ramps up from and down to 25 % of full speed over the first/last 1.2 keys.
    cues=True (the default "synth" mode): the speed also dips near every interior key to
    SYNTH_FLOOR_INTERIOR of full speed (SYNTH_FLOOR_DOUBLE at a doubled letter, so the finger
    stays about twice as long there), with a quadratic profile over SYNTH_SLOW_RADIUS keys.
    cues=False ("synthflat", the pilot's generator): no dips, a doubled letter is drawn like a
    single one. The random draws are the same in both, so the two paths are identical in space
    and differ only in timing."""
    letters = [c for i, c in enumerate(word) if i == 0 or c != word[i - 1]]
    doubled = [False] * len(letters)
    j = 0
    for i, c in enumerate(word):
        if i and c == word[i - 1]:
            doubled[j - 1] = True
        else:
            j += 1
    kw = g.key_w
    anchors = []
    for i, c in enumerate(letters):
        sd = 0.12 if i in (0, len(letters) - 1) else 0.18
        x, y = g.keys[c]
        anchors.append((x + rng.gauss(0, sd) * kw, y + rng.gauss(0, sd) * kw))
    single = len(anchors) == 1
    if single:
        anchors.append((anchors[0][0] + 0.25 * kw, anchors[0][1] + 0.05 * kw))
    P = [anchors[0]] + anchors + [anchors[-1]]
    dense: List[Tuple[float, float]] = []
    for i in range(1, len(P) - 2):
        p0, p1, p2, p3 = P[i - 1], P[i], P[i + 1], P[i + 2]
        for k in range(20):
            t = k / 20
            t2, t3 = t * t, t * t * t
            dense.append(tuple(0.5 * ((2 * p1[d]) + (-p0[d] + p2[d]) * t
                                      + (2 * p0[d] - 5 * p1[d] + 4 * p2[d] - p3[d]) * t2
                                      + (-p0[d] + 3 * p1[d] - 3 * p2[d] + p3[d]) * t3)
                               for d in range(2)))
    dense.append(anchors[-1])
    cum = [0.0]
    for a, b in zip(dense, dense[1:]):
        cum.append(cum[-1] + math.hypot(b[0] - a[0], b[1] - a[1]))
    total = cum[-1]
    # arc position of every anchor (anchor k is dense index 20 k) and its slow-down floor
    zones = []
    if cues:
        for k in range(1, len(anchors) - 1):
            zones.append((cum[20 * k], SYNTH_FLOOR_DOUBLE if doubled[k] else SYNTH_FLOOR_INTERIOR))
        if doubled[0] and not single:      # a doubled first or last letter: dwell there
            zones.append((0.0, SYNTH_FLOOR_DOUBLE))
        if doubled[-1] and not single:
            zones.append((total, SYNTH_FLOOR_DOUBLE))
    # px per ms; synthflat keeps the pilot's 2.0 kw/100 ms (mean ~1.4, the FUTO median speed)
    vmax = (SYNTH_VMAX_KW_PER_100MS if cues else 2.0) * kw / 100.0
    ramp = min(total / 2, 1.2 * kw)
    rad = SYNTH_SLOW_RADIUS * kw

    def speed(s: float) -> float:
        f = min(1.0, s / ramp if ramp else 1.0, (total - s) / ramp if ramp else 1.0)
        v = 0.25 + 0.75 * max(0.0, f)
        for zs, fl in zones:
            d = abs(s - zs) / rad
            if d < 1:
                v = min(v, fl + (1 - fl) * d * d)
        return vmax * v

    out = [(0, *dense[0]), (60, *dense[0])]
    t, s, idx = 60.0, 0.0, 0
    while s < total:
        s = min(total, s + speed(s) * 8)
        t += 8
        while idx < len(cum) - 2 and cum[idx + 1] < s:
            idx += 1
        seg = cum[idx + 1] - cum[idx]
        f = (s - cum[idx]) / seg if seg > 0 else 0
        a, b = dense[idx], dense[idx + 1]
        out.append((int(t), a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f))
    out.append((int(t) + 30, *out[-1][1:]))
    return out


def timing_stats(paths: List[Tuple[str, List[Tuple[float, float, float]]]],
                 g: Geometry) -> Dict[str, float]:
    """Timing cues of swipe paths in screen px: (word, [(t_ms, x, y)]).

    speed = 3-sample smoothed px/ms in key widths per 100 ms. For every interior letter (not
    first or last) the minimum speed within 0.3 key of its key centre, divided by the trace's
    median speed; reported as the median over all interior letters, split by whether the letter
    is doubled in the word. Also the median trace speed and the median time spent within 0.3 key
    of interior single vs doubled letters."""
    single_r, double_r, med_v, dwell_s, dwell_d = [], [], [], [], []
    kw = g.key_w
    for word, pts in paths:
        if len(pts) < 5:
            continue
        v = []
        for i in range(1, len(pts) - 1):
            dt = pts[i + 1][0] - pts[i - 1][0]
            dd = math.hypot(pts[i + 1][1] - pts[i - 1][1], pts[i + 1][2] - pts[i - 1][2])
            v.append((pts[i], dd / dt * 100 / kw if dt > 0 else None))
        vs = [x for _, x in v if x is not None]
        if not vs:
            continue
        mv = statistics.median(vs)
        if mv <= 0:
            continue
        med_v.append(mv)
        letters = [c for i, c in enumerate(word) if i == 0 or c != word[i - 1]]
        dbl = {i for i in range(len(letters)) if word.count(letters[i] * 2)}
        for k in range(1, len(letters) - 1):
            if letters[k] not in g.keys:
                continue
            cx, cy = g.keys[letters[k]]
            near = [(p, x) for p, x in v if x is not None
                    and math.hypot(p[1] - cx, p[2] - cy) < 0.3 * kw]
            if not near:
                continue
            ratio = min(x for _, x in near) / mv
            dwell = near[-1][0][0] - near[0][0][0]
            (double_r if k in dbl else single_r).append(ratio)
            (dwell_d if k in dbl else dwell_s).append(dwell)
    md = lambda xs: round(statistics.median(xs), 3) if xs else float("nan")
    return {"traces": len(med_v), "median_speed_kw_per_100ms": md(med_v),
            "interior_min_over_median": md(single_r), "n_interior": len(single_r),
            "doubled_min_over_median": md(double_r), "n_doubled": len(double_r),
            "interior_dwell_ms": md(dwell_s), "doubled_dwell_ms": md(dwell_d)}


def fit_timing(geom: Path) -> None:
    """Compare the timing cues of the held-out FUTO traces (mapped onto `geom`) with the
    synthetic generator's, with and without cues, over the same words."""
    g = Geometry.load(geom)
    traces = load_traces()
    futo = [(w, [(t, x, y) for t, x, y in replay_trace(g, tr)]) for w, tr in traces.items()]
    rng = random.Random(SEED)
    syn = [(w, synth_trace(g, w, rng)) for w in traces]
    rng = random.Random(SEED)
    flat = [(w, synth_trace(g, w, rng, cues=False)) for w in traces]
    for name, ps in (("FUTO held-out", futo), ("synth (cues)", syn), ("synthflat", flat)):
        print(f"{name:14s} {timing_stats(ps, g)}")


# Faster swipes (maintainer, 2026-12-21): the same paths as `synth` (timed, same random
# stream) or `replay`, with the whole timeline compressed by the factor (shape and pauses kept).
# The factor divides every time stamp: 1.5 / 2 = faster (duration x0.67 / x0.5), 1/1.5 and 1/2 =
# slower (duration x1.5 / x2).
SPEED_MODES: Dict[str, Tuple[str, float]] = {
    "synthfast15": ("synth", 1.5), "synthfast2": ("synth", 2.0),
    "replayfast15": ("replay", 1.5), "replayfast2": ("replay", 2.0),
    "synthslow15": ("synth", 1 / 1.5), "synthslow2": ("synth", 0.5),
    "replayslow15": ("replay", 1 / 1.5), "replayslow2": ("replay", 0.5),
}


def faster(pts: List[Tuple[int, float, float]], factor: float) -> List[Tuple[int, float, float]]:
    return [(int(round(t / factor)), x, y) for t, x, y in pts] if factor != 1.0 else pts


def trace_line(label: str, pts: List[Tuple[int, float, float]]) -> str:
    return f"trace {label} " + " ".join(f"{t} {x:.1f} {y:.1f}" for t, x, y in pts)


# ───────────────────────────── scoring ─────────────────────────────────

def norm_text(s: str) -> str:
    """Lower case, curly apostrophes straightened, punctuation except ' removed, spaces
    collapsed: what a reader would call the same words."""
    s = s.replace("’", "'").replace("‘", "'").lower()
    s = re.sub(r"[^a-z0-9' ]+", " ", s)
    return " ".join(s.split())


def word_errors(ref: str, hyp: str) -> Tuple[int, int]:
    """(word edit distance, reference word count)."""
    r, h = ref.split(), hyp.split()
    d = list(range(len(h) + 1))
    for i in range(1, len(r) + 1):
        prev, d[0] = d[0], i
        for j in range(1, len(h) + 1):
            cur = min(d[j] + 1, d[j - 1] + 1, prev + (r[i - 1] != h[j - 1]))
            prev, d[j] = d[j], cur
    return d[len(h)], len(r)


def char_errors(ref: str, hyp: str) -> Tuple[int, int]:
    d = list(range(len(hyp) + 1))
    for i in range(1, len(ref) + 1):
        prev, d[0] = d[0], i
        for j in range(1, len(hyp) + 1):
            cur = min(d[j] + 1, d[j - 1] + 1, prev + (ref[i - 1] != hyp[j - 1]))
            prev, d[j] = d[j], cur
    return d[len(hyp)], len(ref)


# ─────────────────────────────── modes ─────────────────────────────────

def ensure_host(ph: Phone) -> None:
    """Host app in front (the notification shade collapsed first: on the Pixel another session
    leaves it open, and it holds focus over the app). Nothing is done while someone else is
    using the phone (Phone.wait_user_idle)."""
    ph.wait_user_idle()
    if not ph.battery_ok():
        raise RuntimeError("battery below 30 % and not charging: pause and report")
    if not ph.screen_ready():
        raise RuntimeError("phone is locked: stop (never unlock it from the harness)")
    if "NotificationShade" in ph.focus():
        ph.sh("cmd statusbar collapse")
        time.sleep(1.0)
    if HOST_PKG not in ph.focus():
        ph.sh(f"am start -W -n {HOST_ACT}")
        time.sleep(1.5)
    ph.guard()


def focus_field(ph: Phone) -> None:
    """Tap the field (top of the screen) if the keyboard is not shown."""
    ensure_host(ph)
    if ime_inset(ph) <= 0:
        w, h = ph.size()
        # an empty field first: a tap on a word the spell checker underlined opens its
        # suggestion popup, which takes focus (Pixel 8 Pro, 2026-12-21: "spinoffed")
        ph.broadcast("CLEAR")
        time.sleep(0.5)
        ph.guard()
        ph.sh(f"input tap {w // 2} {int(h * 0.12)}")
        time.sleep(1.5)


def setup(ph: Phone, kb: str) -> None:
    k = KEYBOARDS[kb]
    ph.wait_user_idle()   # before switching the keyboard under someone's hands
    ph.sh(f"ime enable {k.ime}")
    ph.sh(f"ime set {k.ime}")
    time.sleep(1.0)
    cur = ph.current_ime()
    if cur != k.ime:
        raise RuntimeError(f"ime set failed: current {cur}")
    ensure_host(ph)
    ph.broadcast("HIDE")
    time.sleep(0.8)
    focus_field(ph)


def verify(ph: Phone, kb: str) -> bool:
    g = Geometry.load(geom_path(ph, kb))
    alpha = "".join(ROWS)
    script = [f"exec c am broadcast -p {HOST_PKG} -a org.kbbench.CLEAR", "sleep 500"]
    script += tap_script(g, alpha, "v", 200) + ["sleep 600", "mark end"]
    ph.logcat_clear()
    inj = parse_inj(ph.inject("\n".join(script), f"verify-{kb}"))
    lines = ph.logcat_kbb()
    (ph.out / "raw" / f"verify-{kb}.kbb").write_text("\n".join(lines))
    texts, _ = parse_kbb(lines)
    got = text_at(texts, inj["MARK:end"][1]).lower()
    ok = got.replace(" ", "") == alpha
    print(f"verify {kb}: {'OK' if ok else 'MISMATCH'} field={got!r}")
    return ok


def run_set(ph: Phone, kb: str, mode: str, set_name: str, limit: int = 0,
            offset: int = 0, only: Optional[Sequence[int]] = None,
            batch_size: int = 10) -> Path:
    """Type/swipe every item of a set; one injector batch per item group; jsonl results.
    `only`: rerun just these items, each in its own batch. The scripts of all items before
    them are still generated (not run), so the synthetic random paths are drawn exactly as in
    the full run and a rerun swipes the same path."""
    g = Geometry.load(geom_path(ph, kb))
    items = load_set(set_name)
    if set_name == "typos" and mode != "tap":
        raise SystemExit("typos are a tap test")
    base, factor = SPEED_MODES.get(mode, (mode, 1.0))
    traces = load_traces() if base == "replay" else {}
    # same noise for every keyboard; synth, synthflat and synthfast* share it (same paths,
    # other timing)
    rng = random.Random(f"{SEED}:{set_name}:{'synth' if base == 'synthflat' else base}")
    if only is not None:
        offset, limit, batch_size = 0, max(only) + 1, 1
    sel = items[offset: offset + limit] if limit else items[offset:]
    if offset:
        for _ in range(offset):  # keep the per-item random stream aligned with a full run
            rng.random()
    res_path = ph.out / f"results-{kb}-{mode}-{set_name}.jsonl"
    rows = []
    batch: List[str] = []
    meta: List[Tuple[int, Item, str]] = []
    for idx, it in enumerate(sel, start=offset):
        lab = f"i{idx}"
        b = [f"guard {lab}.guard {HOST_PKG}",
             f"exec {lab}.clear am broadcast -p {HOST_PKG} -a org.kbbench.CLEAR", "sleep 600",
             f"mark {lab}.start"]
        note = ""
        for wi, word in enumerate(it.letters):
            if mode == "tap" or len(word) == 1:
                b += tap_script(g, word, f"{lab}.w{wi}")
                if mode == "tap" or wi < len(it.letters) - 1:
                    b += [f"tap {lab}.sp{wi} {g.space[0]:.0f} {g.space[1]:.0f}", "sleep 250"]
            elif base in ("synth", "synthflat"):
                b += [trace_line(f"{lab}.w{wi}",
                                 faster(synth_trace(g, word, rng, base == "synth"), factor)),
                      "sleep 450"]
            else:  # replay
                tr = traces.get(word)
                if tr is None:
                    note = f"no held-out trace for {word}"
                    break
                b += [trace_line(f"{lab}.w{wi}", faster(replay_trace(g, tr), factor)), "sleep 450"]
        if note and (only is None or idx in only):
            rows.append({"i": idx, "target": it.target, "letters": " ".join(it.letters),
                         "skipped": note})
            continue
        b += ["sleep 1100", f"mark {lab}.end"]
        if only is not None and idx not in only:
            continue   # generated for the random stream only
        batch += b
        meta.append((idx, it, lab))
        if len(meta) == batch_size or idx == offset + len(sel) - 1:
            rows += _run_batch(ph, kb, mode, set_name, batch, meta)
            batch, meta = [], []
    if meta:
        rows += _run_batch(ph, kb, mode, set_name, batch, meta)
    with open(res_path, "a") as fh:
        for r in rows:
            fh.write(json.dumps(r) + "\n")
    scored = [r for r in rows if "ok" in r]
    if scored:
        print(f"{kb} {mode} {set_name}: {sum(r['ok'] for r in scored)}/{len(scored)} exact")
    return res_path


def _run_batch(ph: Phone, kb: str, mode: str, set_name: str, batch: List[str],
               meta: List[Tuple[int, Item, str]]) -> List[dict]:
    tag = f"{kb}-{mode}-{set_name}-{meta[0][0]:03d}"
    if ph.current_ime() != KEYBOARDS[kb].ime:
        raise RuntimeError(f"IME changed to {ph.current_ime()}")
    # The keyboard must be on screen: on the Saga (2026-12-21) whole synthflat batches ran into
    # a hidden keyboard after the previous run and every field stayed empty, scored as misses.
    focus_field(ph)
    if ime_inset(ph) <= 0:
        raise RuntimeError(f"keyboard not shown before batch {tag}")
    # Self-check: every item starts with CLEAR, which the host logs as an empty-text event
    # between the item's clear and start marks. A batch whose log lacks one is incomplete (the
    # log was not fully read): it is run again, and never scored; after 3 tries its items are
    # recorded as lost_log.
    missing: List[str] = []
    for attempt in range(3):
        with phone_lock(ph.name):
            ph.logcat_clear()
            inj = parse_inj(ph.inject("\n".join(batch), tag, timeout=900))
            lines = ph.logcat_kbb()
        (ph.out / "raw" / f"{tag}.kbb").write_text("\n".join(lines))
        texts, _ = parse_kbb(lines)
        missing = [lab for _, _, lab in meta if not batch_item_logged(texts, inj, lab)]
        # a batch in which no item produced any text at all: the keyboard did not take the
        # input (hidden, or another window on top); rerun, never score
        if not missing and not any(t.text for t in texts):
            missing = [lab for _, _, lab in meta]
            print(f"{tag}: no text from any item (keyboard not taking input?)", flush=True)
        if not missing:
            break
        print(f"{tag}: log lacks the start of {missing} (attempt {attempt + 1}): rerunning the batch",
              flush=True)
        ensure_host(ph)
    out = []
    for idx, it, lab in meta:
        end = inj.get(f"MARK:{lab}.end")
        got = text_at(texts, end[1]) if end else None
        rec = {"i": idx, "keyboard": kb, "phone": ph.name, "mode": mode, "set": set_name,
               "target": it.target, "letters": " ".join(it.letters), "ambiguous": it.ambiguous,
               "source": it.source, "field": got}
        if lab in missing:
            rec["lost_log"] = True
        elif got is not None:
            ref, hyp = norm_text(it.target), norm_text(got)
            we, wn = word_errors(ref, hyp)
            ce, cn = char_errors(ref, hyp)
            rec.update(ok=ref == hyp, word_err=we, words=wn, char_err=ce, chars=cn)
        out.append(rec)
    return out


def batch_item_logged(texts: Sequence[TextEvent], inj: Dict[str, Tuple[float, int]],
                      lab: str) -> bool:
    """True if the log holds the item's start: an empty-text event (the host's CLEAR) between
    the item's clear and start marks (monotonic ns)."""
    clr, st = inj.get(f"EXEC:{lab}.clear"), inj.get(f"MARK:{lab}.start")
    if not clr or not st:
        return False
    return any(clr[1] <= t.t <= st[1] and t.text == "" for t in texts)


def load_test(ph: Phone, kb: str, reps: int) -> Path:
    """Cold and warm keyboard-show latency in the host app.

    Android keeps the selected keyboard's process bound at all times: `am force-stop` of the
    current keyboard makes the system fall back to another one, and re-selecting it (`ime set`)
    starts its process at once, before any field is tapped (checked on the Note10+ and the
    Saga). Without root a "tap with no keyboard process" cannot be produced, and it is not what
    users meet either: when Android kills a keyboard it rebinds it at once. So:

    cold: host app sent to the background (launcher in front), `am force-stop` the keyboard,
          `ime set` it again (fresh process, nothing shown yet), 3 s, host app to the front,
          tap the field: the keyboard's first show in a new process (view inflation, first
          layout and draw, whatever the keyboard defers to its first show).
    warm: keyboard hidden for 1.5 s (field blurred by the host app), tap the field.

    Measured from the injected tap's UP (injector clock) to (a) the host app's first
    IME-insets-visible dispatch (the window manager reports the IME window drawn) and (b) the
    end of the IME insets animation (keyboard fully in place). Both sides read
    CLOCK_MONOTONIC on the phone, so no host round trip is in the measurement."""
    k = KEYBOARDS[kb]
    w, h = ph.size()
    path = ph.out / f"load-{kb}.jsonl"
    rows = []
    for rep in range(reps):
        for kind in ("cold", "warm"):
            ensure_host(ph)
            ph.broadcast("HIDE")
            time.sleep(1.5)
            if kind == "cold":
                ph.sh("input keyevent HOME")
                time.sleep(1.5)
                ph.sh(f"am force-stop {k.pkg}")
                time.sleep(1.0)
                ph.sh(f"ime set {k.ime}")
                time.sleep(3.0)
                ph.sh(f"am start -n {HOST_ACT}")
                time.sleep(1.5)
            ime_before = ph.current_ime()
            if ime_before != k.ime:
                raise RuntimeError(f"current IME is {ime_before}, not {k.ime}")
            pid_before = ph.sh(f"pidof {k.pkg}").strip()
            ph.logcat_clear()
            inj = parse_inj(ph.inject(
                f"tap field {w // 2} {int(h * 0.12)}\nsleep 4000\nmark end",
                f"load-{kb}-{kind}-{rep}"))
            lines = ph.logcat_kbb()
            (ph.out / "raw" / f"load-{kb}-{kind}-{rep}.kbb").write_text("\n".join(lines))
            _, other = parse_kbb(lines)
            up = inj["UP:field"][1]
            vis = next((t for kd, t, f in other if kd == "INS" and t > up - 100_000_000
                        and f and f[0] == "1"), None)
            aend = next((t for kd, t, f in other if kd == "ANIM_END" and t > up
                         and f and f[0] == "1"), None)
            rec = {"keyboard": kb, "phone": ph.name, "kind": kind, "rep": rep,
                   "pid_before_tap": pid_before, "pid_after": ph.sh(f"pidof {k.pkg}").strip(),
                   "shown_ms": round((vis - up) / 1e6, 1) if vis else None,
                   "anim_end_ms": round((aend - up) / 1e6, 1) if aend else None}
            print(rec)
            rows.append(rec)
    with open(path, "a") as fh:
        for r in rows:
            fh.write(json.dumps(r) + "\n")
    return path


# ─────────────────────────────── voice ─────────────────────────────────

VOICE_LOCK = Path.home() / ".cache" / "kb-bench-voice.lock"
# Phones allowed to play at the same time as each other (shared lock). Empty: every phone plays
# alone. The two Pixels shared the lock for a few hours on 2026-12-21 (sound chambers) until
# Gboard on the Pixel 11 Pro transcribed speech from some other device in the room; the
# maintainer then had all audio serialized again.
CHAMBERED_PHONES: set = set()


class voice_lock:
    """Host-wide lock (fcntl.flock, blocking) held while a phone plays a clip. A phone on the
    open bench takes it exclusively, so nothing else plays at the same time; a phone in a sound
    chamber takes it shared, so chambered phones play in parallel with each other but never
    while an open-bench phone plays."""

    def __init__(self, phone: str = ""):
        self.shared = phone in CHAMBERED_PHONES

    def __enter__(self) -> "voice_lock":
        import fcntl
        VOICE_LOCK.parent.mkdir(parents=True, exist_ok=True)
        self.fh = open(VOICE_LOCK, "w")
        fcntl.flock(self.fh, fcntl.LOCK_SH if self.shared else fcntl.LOCK_EX)
        return self

    def __exit__(self, *exc: object) -> None:
        import fcntl
        fcntl.flock(self.fh, fcntl.LOCK_UN)
        self.fh.close()


# Devices whose audio history is read (read-only `dumpsys audio`) after a voice set, to find
# clips that overlapped other sound: the bench phones and the household tablet (Tab S11, on
# the FORBIDDEN list for everything else; the maintainer allowed this read on 2026-12-21).
AUDIO_WATCH: Dict[str, str] = {**PHONES, "tab-s11": "192.168.0.68:46649"}
# Our own audio on the phone under test: host playback, the keyboards and the recogniser.
OWN_AUDIO = ("org.kbbench.host", "com.google.android.tts", "inputmethod", "touchtype",
             "futo", "cleverkeys", "helium314")


def audio_intervals(dev: str, text: str, now: float) -> List[Tuple[str, str, float, float]]:
    """(device, what, start, end) from a `dumpsys audio`: player started..stopped/released,
    audio focus request..abandon (a request never abandoned is skipped: focus passes on
    implicitly, so its end is unknown), and call-audio focus."""
    ts_re = re.compile(r"^\s*(\d\d)-(\d\d) (\d\d):(\d\d):(\d\d):(\d{3}) (.*)$")
    year = time.localtime(now).tm_year
    out: List[Tuple[str, str, float, float]] = []
    open_p: Dict[str, float] = {}
    open_f: Dict[str, Tuple[float, str, str]] = {}
    pkg: Dict[str, str] = {}
    for line in text.splitlines():
        m = ts_re.match(line)
        if not m:
            continue
        ts = time.mktime((year, int(m[1]), int(m[2]), int(m[3]), int(m[4]), int(m[5]), 0, 0, -1)) \
            + int(m[6]) / 1000
        rest = m[7]
        n = re.match(r"new player piid:(\d+) uid/pid:(\d+)\S*(?: package:([\w.]+))?", rest)
        if n:
            pkg[n[1]] = n[3] or f"uid {n[2]}"
        n = re.match(r"player piid:(\d+) event:started", rest)
        if n:
            open_p[n[1]] = ts
        n = re.match(r"(?:player piid:(\d+) event:(?:stopped|paused))|(?:releasing player piid:(\d+))", rest)
        if n and (n[1] or n[2]) in open_p:
            pid = n[1] or n[2]
            out.append((dev, f"playback {pkg.get(pid, '?')}", open_p.pop(pid), ts))
        n = re.match(r"requestAudioFocus\(\) .*?AA=(\S+) clientId=(\S+) callingPack=(\S+)", rest)
        if n:
            open_f[n[2]] = (ts, n[3], n[1])
        n = re.match(r"abandonAudioFocus\(\) .*?clientId=(\S+)", rest)
        if n and n[1] in open_f:
            s0, p0, aa = open_f.pop(n[1])
            out.append((dev, f"focus {p0} {aa}", s0, ts))
    for pid, s0 in open_p.items():
        out.append((dev, f"playback {pkg.get(pid, '?')} (playing at read-out)", s0, now))
    return out


def voice_overlaps(out: Path, phone: str, mark: bool,
                   inaudible_from: Optional[Dict[str, float]] = None,
                   dumps: Optional[Path] = None) -> None:
    """List (and with `mark`, discard) the phone's voice clips that overlapped other audio on
    any watched device, from one read-only `dumpsys audio` per device. Discarded rows keep
    the overlap; their clips are to be rerun (`voice --clips`).
    `inaudible_from` {device: epoch}: from that moment the device could not be heard by the
    phone (moved to another room): an overlap with it in a clip starting at or after that
    moment is recorded on the row as `overlap_not_audible`, not discarded. A clip starting
    before it is contaminated as usual.
    `dumps`: a directory of saved `dumpsys audio` texts (<device>.txt, with the read-out time
    as its first line). If it holds them they are used, so a later classification sees the
    same history; otherwise the devices are read and, if given, the texts saved there. The
    texts name household apps, so keep the directory outside the repository."""
    inaudible_from = inaudible_from or {}
    ivs: List[Tuple[str, str, float, float]] = []
    for dev, serial in AUDIO_WATCH.items():
        saved = dumps / f"{dev}.txt" if dumps else None
        if saved and saved.exists():
            read_at, text = saved.read_text().split("\n", 1)
            ivs += audio_intervals(dev, text, float(read_at))
            continue
        r = subprocess.run(["adb", "-P", ADB_PORT, "-s", serial, "shell", "dumpsys audio"],
                           stdin=subprocess.DEVNULL, capture_output=True, text=True, timeout=60)
        if r.returncode != 0 or not r.stdout:
            print(f"{dev}: no audio history ({r.stderr.strip()[:80]})")
            continue
        now = time.time()
        if saved:
            saved.parent.mkdir(parents=True, exist_ok=True)
            saved.write_text(f"{now}\n{r.stdout}")
        ivs += audio_intervals(dev, r.stdout, now)
    # older dumps name a player by uid only: map our own packages' uids on the phone
    own = list(OWN_AUDIO)
    pk = subprocess.run(["adb", "-P", ADB_PORT, "-s", PHONES[phone], "shell",
                         "pm list packages -U"], stdin=subprocess.DEVNULL, capture_output=True,
                        text=True, timeout=60).stdout
    for m in re.finditer(r"package:(\S+) uid:(\d+)", pk):
        if any(o in m[1] for o in OWN_AUDIO):
            own.append(f"uid {m[2]}")
    for f in sorted((out / phone).glob("voice-*.jsonl")):
        rows = [json.loads(l) for l in f.read_text().splitlines()]
        changed = False
        for r in rows:
            if r.get("discarded") or "host_t_start" not in r:
                continue
            a, b = r["host_t_start"], r["host_t_end"]
            hits = [iv for iv in ivs if iv[2] < b and iv[3] > a and not (
                iv[0] == phone and (any(o in iv[1] for o in own)
                                    # the clip itself, logged by uid of a since-removed host app:
                                    # it starts after the mic press and 3 s lead-in
                                    # (or with its package not resolved any more: "?")
                                    or ((iv[1].startswith("playback uid") or iv[1] == "playback ?")
                                        and a + 2 <= iv[2] <= a + 8)))]
            if not hits:
                continue

            def describe(hs: List[Tuple[str, str, float, float]]) -> List[str]:
                # household devices: which app played is not recorded, only that audio was active
                return [f"{d}: {w if d in PHONES else w.split()[0] + ' (an app)'} "
                        f"{time.strftime('%H:%M:%S', time.localtime(s0))}-"
                        f"{time.strftime('%H:%M:%S', time.localtime(e0))}" for d, w, s0, e0 in hs]
            harmless = [iv for iv in hits if iv[0] in inaudible_from and a >= inaudible_from[iv[0]]]
            bad = [iv for iv in hits if iv not in harmless]
            when = time.strftime('%H:%M:%S', time.localtime(a))
            if bad:
                print(f"{f.name} {r['clip']} {when}: CONTAMINATED: " + "; ".join(describe(bad)))
            if harmless:
                print(f"{f.name} {r['clip']} {when}: not audible: " + "; ".join(describe(harmless)))
            if mark:
                if bad:
                    r["discarded"], r["overlap"] = True, describe(bad)
                if harmless:
                    r["overlap_not_audible"] = describe(harmless)
                changed = True
        if changed:
            f.write_text("".join(json.dumps(r) + "\n" for r in rows))


class phone_lock:
    """Per-phone exclusive lock (fcntl.flock, blocking) held by a typing batch and by a voice
    clip, so voice never starts while a typing batch holds the phone (and the reverse), even
    when two runs are started for one phone by mistake."""

    def __init__(self, phone: str):
        self.path = Path.home() / ".cache" / f"kb-bench-phone-{phone}.lock"

    def __enter__(self) -> "phone_lock":
        import fcntl
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.fh = open(self.path, "w")
        fcntl.flock(self.fh, fcntl.LOCK_EX)
        return self

    def __exit__(self, *exc: object) -> None:
        import fcntl
        fcntl.flock(self.fh, fcntl.LOCK_UN)
        self.fh.close()


# Recogniser log tags streamed during every voice clip: Google's recogniser (online / on-device
# paths and the language pack it used), the platform recognition service, and the keyboards'
# own voice tags (CleverKeys: VoiceInput).
REC_LOG_TAGS = ("SodaSpeechRecognizer", "NetworkSpeechRecognizer", "RecognitionClient",
                "RecognitionServiceImpl", "GoogleTTSRecognitionSrv", "SodaLPDirGenerator",
                "IntentParsingUtil", "SpeechRecognitionManagerServiceImpl", "VoiceInput",
                "VoiceInputController", "LatinIME", "VoiceInputManager", "FUTO")


class rec_log:
    """Stream the recogniser tags (REC_LOG_TAGS) to `path` for the duration of a voice clip,
    started at the phone's current time, so the path a recogniser took (online / on-device) is
    on record for every clip, not only while the phone's ring buffer still holds it."""

    def __init__(self, ph: "Phone", path: Path):
        self.ph, self.path = ph, path

    def __enter__(self) -> "rec_log":
        since = self.ph.sh("date +%m-%d\\ %H:%M:%S.000").strip()
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self.fh = open(self.path, "w")
        self.proc = subprocess.Popen(
            ["adb", "-P", ADB_PORT, "-s", self.ph.serial, "logcat", "-T", since, "-v", "time",
             "-s", *[f"{t}:V" for t in REC_LOG_TAGS]],
            stdin=subprocess.DEVNULL, stdout=self.fh, stderr=subprocess.DEVNULL)
        return self

    def __exit__(self, *exc: object) -> None:
        time.sleep(1.0)
        self.proc.kill()   # SIGKILL: other signals can be blocked where this runs
        self.proc.wait(10)
        self.fh.close()


def voice_clips() -> List[Tuple[str, str]]:
    """(asset name, reference transcript) for the 18 LibriSpeech clips."""
    d = None
    for c in (REPO / "src/androidTestModels/assets/voicepack/bench",
              Path.home() / "git/swype/cleverkeys/src/androidTestModels/assets/voicepack/bench"):
        if c.is_dir():
            d = c
            break
    if d is None:
        raise SystemExit("voice bench clips not found")
    return [(f"voice/{p.stem}.wav", p.with_suffix(".txt").read_text().strip())
            for p in sorted(d.glob("*.wav"))]


def wav_seconds(name: str) -> float:
    for c in (REPO / "src/androidTestModels/assets/voicepack/bench",
              Path.home() / "git/swype/cleverkeys/src/androidTestModels/assets/voicepack/bench"):
        p = c / Path(name).name
        if p.exists():
            import wave
            with wave.open(str(p)) as w:
                return w.getnframes() / w.getframerate()
    return 10.0


def voice_test(ph: Phone, kb: str, mic: Tuple[int, int], clips: List[int],
               stop_tap: bool, hold_ms: int = 0, variant: str = "",
               mic_to: Optional[Tuple[int, int]] = None) -> Path:
    """For each clip: fresh keyboard process (see below), clear, tap the keyboard's microphone
    key at `mic`, wait 3 s (cloud recognisers need a moment to open), play the
    clip from the host app (phone loudspeaker), wait for it to end + 8 s (cloud recognisers
    commit their last words late: SwiftKey lost them at + 4 s in the pilot), read the field.
    `stop_tap`: tap the mic key again after the clip (keyboards that keep listening).
    `hold_ms`: long-press the key instead of tapping it (SwiftKey: voice is on the comma key's
    long press when its toolbar has no microphone).
    `mic_to`: swipe from `mic` to here instead (CleverKeys: voice is a short swipe to a key
    corner). `variant`: a label kept with every row (e.g. the CleverKeys voice pack)."""
    allc = voice_clips()
    path = ph.out / f"voice-{kb}{'-' + variant if variant else ''}.jsonl"
    rows = []
    for ci in clips:
        asset, ref = allc[ci]
        dur = wav_seconds(asset)
        lab = f"c{ci}"
        # host app focused before the clip and still focused after it (same rule as typing):
        # the injector stops at a failed guard and the clip is recorded as focus-lost
        script = [f"guard {lab}.pre {HOST_PKG}",
                  f"exec {lab}.clear am broadcast -p {HOST_PKG} -a org.kbbench.CLEAR",
                  "sleep 700",
                  (f"trace {lab}.mic 0 {mic[0]} {mic[1]} 40 {(mic[0] + mic_to[0]) / 2:.0f} "
                   f"{(mic[1] + mic_to[1]) / 2:.0f} 80 {mic_to[0]} {mic_to[1]} 100 {mic_to[0]} {mic_to[1]}"
                   if mic_to else
                   f"trace {lab}.mic 0 {mic[0]} {mic[1]} {hold_ms} {mic[0]} {mic[1]}" if hold_ms
                   else f"tap {lab}.mic {mic[0]} {mic[1]}"), "sleep 3000",
                  f"exec {lab}.play am broadcast -p {HOST_PKG} -a org.kbbench.PLAY --es asset {asset}",
                  f"sleep {int(dur * 1000) + 8000}"]
        if stop_tap:
            script += [f"tap {lab}.stop {mic[0]} {mic[1]}", "sleep 2500"]
        script += [f"guard {lab}.post {HOST_PKG}", f"mark {lab}.end"]
        # Every clip starts from a fresh keyboard process in typing mode: keyboards remember an
        # open voice session across hide/show (Gboard and SwiftKey reopened listening, so the
        # next mic tap turned it OFF: phase 2 Saga, clips 2-18 lost), so hide, force-stop,
        # re-select, wait, show.
        ensure_host(ph)
        ph.broadcast("HIDE")
        ph.sh(f"am force-stop {KEYBOARDS[kb].pkg}")
        time.sleep(1.0)
        ph.sh(f"ime set {KEYBOARDS[kb].ime}")
        time.sleep(3.0)
        focus_field(ph)
        time.sleep(1.5)
        ph.logcat_clear()
        # Open-bench phones play alone: they sit side by side, and each microphone heard the
        # other phone's loudspeaker when two voice runs overlapped (2026-12-20; those rows are in
        # voice-crosstalk-discarded/). The two Pixels, each in its own sound chamber, may play
        # together (voice_lock). The host-wide lock covers the mic tap, the 3 s lead-in,
        # the clip and the 8 s tail; the host times are kept in the row as proof.
        rec_path = ph.out / "raw" / f"voice-{kb}{'-' + variant if variant else ''}-{ci}.rec.log"
        with phone_lock(ph.name), voice_lock(ph.name), rec_log(ph, rec_path):
            t_lock = time.time()
            # Diagnostics (2026-12-21, Saga Gboard empties): a screenshot of the keyboard while
            # the clip plays (what the keyboard says: listening, error, offline) and the audio
            # recorder events of the clip, both kept with the row.
            shot_name = f"voice-{kb}{'-' + variant if variant else ''}-{ci}"
            import threading
            th = threading.Thread(target=lambda: (time.sleep(0.7 + 3.0 + dur * 0.5),
                                                  ph.screenshot(shot_name)), daemon=True)
            th.start()
            focus_lost = ""
            try:
                inj = parse_inj(ph.inject("\n".join(script), f"voice-{kb}-{ci}"))
            except RuntimeError as e:   # GUARDFAIL: focus left the host app before or during
                focus_lost = str(e)
                ph.broadcast("STOP")
                inj = {}
            if not focus_lost and HOST_PKG not in ph.focus():
                focus_lost = f"after the clip: {ph.focus()}"
            if not focus_lost:
                # someone touched the phone during the clip (after our last injected event)
                ours = max((w for key, (w, _) in inj.items()
                            if key.startswith(("DOWN:", "UP:"))), default=0.0)
                foreign = ph.foreign_activity_after(ours)
                if foreign:
                    focus_lost = (f"user activity during the clip at phone time {foreign:.0f} "
                                  f"(our last input {ours:.0f})")
            th.join(30)
            t_unlock = time.time()
            rec_events = [l.strip() for l in ph.sh(
                "dumpsys audio | grep -E 'rec (start|stop|update)'").splitlines()[-6:]]
            # keyboard process memory right after the clip, engine still loaded (TOTAL PSS /
            # RSS kB): read BEFORE the force-stop below. In the isolated Pixel voice runs
            # (2026-12-21) it was read after it, i.e. from the freshly rebound process.
            mem = ph.sh(f"dumpsys meminfo {KEYBOARDS[kb].pkg} | grep -m1 -E '^ *TOTAL'").split()
            # Close the keyboard's voice session before another phone may play: a recogniser
            # keeps its audio focus (and Gboard plays its end tone) for 2-3 s after the tail,
            # which overlapped the next clip on the other Pixel (2026-12-21).
            ph.broadcast("STOP")
            ph.broadcast("HIDE")
            # ... and end the keyboard's own audio: FUTO keeps an audio player started for
            # ~8 s after its session, which overlapped the other Pixel's next clip. The next
            # clip force-stops the keyboard anyway (fresh process per clip).
            ph.sh(f"am force-stop {KEYBOARDS[kb].pkg}")
            time.sleep(4.0)
        lines = ph.logcat_kbb()
        (ph.out / "raw" / f"voice-{kb}-{ci}.kbb").write_text("\n".join(lines))
        texts, other = parse_kbb(lines)
        if focus_lost:
            rec = {"keyboard": kb, "variant": variant, "phone": ph.name, "clip": asset,
                   "focus_lost": focus_lost, "discarded": True}
            print(f"{asset}: FOCUS LOST, discarded, stopping: {focus_lost}")
            rows.append(rec)
            break
        got = text_at(texts, inj[f"MARK:{lab}.end"][1])
        play_end = next((t for kd, t, f in other if kd == "PLAY_END"), None)
        last_change = texts[-1].t if texts else None
        ref_n, hyp_n = norm_text(ref), norm_text(got)
        we, wn = word_errors(ref_n, hyp_n)
        ce, cn = char_errors(ref_n, hyp_n)
        rec = {"keyboard": kb, "variant": variant, "phone": ph.name, "clip": asset, "ref": ref_n,
               "field": got, "host_t_start": round(t_lock, 3), "host_t_end": round(t_unlock, 3),
               "rec_events_tail": rec_events, "screenshot": f"shots/{shot_name}-s.jpg",
               "word_err": we, "words": wn, "char_err": ce, "chars": cn,
               "final_after_audio_ms": round((last_change - play_end) / 1e6)
               if play_end and last_change else None}
        rec["meminfo_total"] = mem[1:4] if len(mem) > 3 else mem
        print(f"{asset}: WER {we}/{wn} -> {got!r}")
        rows.append(rec)
        ph.broadcast("STOP")
        ph.broadcast("HIDE")
        time.sleep(1.0)
    with open(path, "a") as fh:
        for r in rows:
            fh.write(json.dumps(r) + "\n")
    return path


# ─────────────────────── onboarding UI helpers ─────────────────────────

def ui_nodes(ph: Phone) -> List[Tuple[str, str, str, Tuple[int, int, int, int], bool]]:
    """uiautomator dump of the screen -> (text, content-desc, resource-id, bounds, clickable)."""
    import xml.etree.ElementTree as ET
    ph.sh("uiautomator dump /data/local/tmp/kbb-ui.xml >/dev/null 2>&1")
    xml = ph.sh("cat /data/local/tmp/kbb-ui.xml")
    out = []
    try:
        root = ET.fromstring(xml[xml.find("<?xml"):] if "<?xml" in xml else xml)
    except ET.ParseError:
        return out
    for n in root.iter("node"):
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds", ""))
        if m:
            out.append((n.get("text", ""), n.get("content-desc", ""), n.get("resource-id", ""),
                        tuple(map(int, m.groups())), n.get("clickable") == "true"))
    return out


def ui_tap(ph: Phone, pattern: str, pkg: str) -> bool:
    """Tap the first node whose text or content-desc fully matches `pattern` (case-insensitive),
    only while `pkg` holds focus (used for the keyboards' own first-run screens)."""
    for t, d, rid, (x1, y1, x2, y2), _ in ui_nodes(ph):
        if re.fullmatch(pattern, t, re.I | re.S) or re.fullmatch(pattern, d, re.I | re.S):
            time.sleep(0.8)  # a tap right after a dump can be dropped
            ph.guard(pkg)
            ph.sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
            print(f"tapped {t or d!r} at {(x1 + x2) // 2},{(y1 + y2) // 2}")
            return True
    print(f"no node matches {pattern!r}")
    return False


# ──────────────────────── CleverKeys voice packs ───────────────────────

def import_voicepack(ph: Phone, zip_path: Path) -> bool:
    """Import a voice pack into the CleverKeys app under test (Settings → Voice input → Import
    voice pack → the system file picker). The pack is pushed to Download for the picker and
    deleted there afterwards; RECORD_AUDIO is granted for the import (it requests it) and left
    to the caller to revoke. Returns True when Settings lists the pack as installed."""
    name = zip_path.name
    ph.wait_user_idle()
    ph.adb("push", str(zip_path), f"/sdcard/Download/{name}", check=True, timeout=600)
    ph.sh("pm grant tribixbite.cleverkeys android.permission.RECORD_AUDIO")
    # -S: a fresh task, so Settings opens at its top (the search field), not at a page left open
    ph.sh("am start -S -n tribixbite.cleverkeys/.SettingsActivity")
    time.sleep(3)
    ui_tap(ph, "Search settings…", "tribixbite.cleverkeys")
    time.sleep(1.5)
    ph.guard("cleverkeys.SettingsActivity")
    ph.sh("input text voice")
    time.sleep(2)
    ui_tap(ph, "Import voice pack", "tribixbite.cleverkeys")   # the search hit
    time.sleep(3)
    ui_tap(ph, "Import voice pack", "tribixbite.cleverkeys")   # the button
    time.sleep(3)
    picked = ui_tap(ph, re.escape(name), "documentsui")
    if not picked:
        # the picker may open on "Recent": go to Downloads, else search for the file
        ui_tap(ph, "Show roots", "documentsui")
        time.sleep(1.5)
        ui_tap(ph, "Downloads", "documentsui")
        time.sleep(2.5)
        picked = ui_tap(ph, re.escape(name), "documentsui")
    if not picked:
        ui_tap(ph, "Search", "documentsui")
        time.sleep(1.5)
        ph.guard("documentsui")
        ph.sh(f"input text {name.split('.')[0]}")
        ph.sh("input keyevent ENTER")
        time.sleep(2.5)
        ui_tap(ph, re.escape(name), "documentsui")
    variant = "small" if "small" in name else "tiny"
    ok = False
    for _ in range(30):
        time.sleep(2)
        # the pack's own row ("English — Moonshine v2 small (streaming)"); the "Installed …"
        # header can be scrolled off on a short screen (Pixel)
        if any(re.search(rf"Moonshine v2 {variant}", t) for t, *_ in ui_nodes(ph)):
            ok = True
            break
    ph.sh(f"rm /sdcard/Download/{name}")
    print(f"import {name}: {'installed' if ok else 'NOT confirmed'}")
    return ok


def remove_voicepack(ph: Phone, variant: str) -> bool:
    """Remove one installed CleverKeys voice pack ("tiny" / "small") in Settings → Voice input
    (its row's Remove button; no confirmation). CleverKeys has no pack chooser: with both packs
    installed it uses the first by name (small), so a tiny run needs the small pack removed and
    re-imported afterwards. Returns True when the pack's row is gone."""
    ph.wait_user_idle()
    ph.sh("am start -S -n tribixbite.cleverkeys/.SettingsActivity")
    time.sleep(3)
    ui_tap(ph, "Search settings…", "tribixbite.cleverkeys")
    time.sleep(1.5)
    ph.guard("cleverkeys.SettingsActivity")
    ph.sh("input text voice")
    time.sleep(2)
    # a search hit opens the Voice input section; which hits are listed varies by screen size
    if not ui_tap(ph, "Import voice pack", "tribixbite.cleverkeys"):
        ui_tap(ph, "Enable voice input", "tribixbite.cleverkeys")
    time.sleep(3)
    nodes = ui_nodes(ph)
    texts = [t for t, *_ in nodes]
    if not any(t in ("Installed voice pack", "No voice pack installed.") for t in texts):
        print("the Voice input section's pack list is not on screen")
        return False
    row = next((b for t, _, _, b, _ in nodes if re.search(rf"Moonshine v2 {variant}\b", t)
                and not t.startswith("Installed")), None)
    if row is None:
        print(f"no {variant} pack listed")
        return True
    rm = sorted((b for t, _, _, b, _ in nodes if t == "Remove" and b[1] > row[1]),
                key=lambda b: b[1])
    if not rm:
        print("no Remove button below the pack (scrolled off?)")
        return False
    x1, y1, x2, y2 = rm[0]
    ph.guard("cleverkeys.SettingsActivity")
    ph.sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
    time.sleep(3)
    gone = not any(re.search(rf"Moonshine v2 {variant}\b", t) and not t.startswith("Installed")
                   for t, *_ in ui_nodes(ph))
    print(f"remove {variant} pack: {'removed' if gone else 'STILL LISTED'}")
    return gone


# ──────────────────────────── summary ──────────────────────────────────

def summarize(out: Path) -> None:
    """Aggregate every phone dir under `out` into summary.csv and summary.md.

    Accuracy rows: keyboard, phone, mode, set, n, exact (%), WER/CER (%); the contractions
    set is split into `contractions` (unambiguous, the headline) and `contractions-ambiguous`.
    A re-run of the same item (same keyboard/phone/mode/set/i) replaces the earlier row.
    Load rows: median and p90 of shown_ms / anim_end_ms per kind. Voice rows: total WER/CER."""
    import csv
    acc: Dict[Tuple[str, str, str, str], Dict[object, dict]] = {}
    loads: Dict[Tuple[str, str, str], List[dict]] = {}
    voice: Dict[Tuple[str, str], List[dict]] = {}
    for pdir in sorted(p for p in out.iterdir() if p.is_dir() and not p.name.startswith("pilot")):
        for f in sorted(pdir.glob("results-*.jsonl")):
            for l in f.read_text().splitlines():
                r = json.loads(l)
                # lost_log: the item's logcat lines were overwritten before they were read
                # (Pixel 11 Pro, 256 KiB buffer, Gboard sentences): no measurement, not a miss
                if "ok" not in r or excluded(r):
                    continue
                st = r["set"]
                if st == "contractions" and r.get("ambiguous"):
                    st = "contractions-ambiguous"
                acc.setdefault((r["keyboard"], r["phone"], r["mode"], st), {})[r["i"]] = r
                # words with a doubled letter, across the word sets, as their own group
                if st not in ("sentences", "typos", "jargon", "jargon2") and re.search(r"(.)\1", r["letters"]):
                    acc.setdefault((r["keyboard"], r["phone"], r["mode"], "double-letter words"),
                                   {})[f"{st}:{r['i']}"] = r
        for f in sorted(pdir.glob("load-*.jsonl")):
            for l in f.read_text().splitlines():
                r = json.loads(l)
                loads.setdefault((r["keyboard"], r["phone"], r["kind"]), []).append(r)
        for f in sorted(pdir.glob("voice-*.jsonl")):
            for l in f.read_text().splitlines():
                r = json.loads(l)
                # discarded clips, and side experiments that are not a keyboard's voice set
                # (saga/voice-gboard-aec-check.jsonl: clips played from another phone)
                if r.get("discarded") or "keyboard" not in r:
                    continue
                kbv = r["keyboard"] + (f"-{r['variant']}" if r.get("variant") else "")
                voice.setdefault((kbv, r["phone"]), []).append(r)

    def pct(a: float, b: float) -> str:
        return f"{100 * a / b:.1f}" if b else "-"

    def q(vals: List[float], f: float) -> str:
        v = sorted(x for x in vals if x is not None)
        if not v:
            return "-"
        return f"{v[min(len(v) - 1, int(round(f * (len(v) - 1))))]:.0f}"

    rows = []
    for (kb, ph, mode, st), d in sorted(acc.items()):
        rs = list(d.values())
        n = len(rs)
        rows.append({"kind": "accuracy", "keyboard": kb, "phone": ph, "mode": mode, "set": st,
                     "n": n, "exact_pct": pct(sum(r["ok"] for r in rs), n),
                     "wer_pct": pct(sum(r["word_err"] for r in rs), sum(r["words"] for r in rs)),
                     "cer_pct": pct(sum(r["char_err"] for r in rs), sum(r["chars"] for r in rs))})
    for (kb, ph, kind), rs in sorted(loads.items()):
        rows.append({"kind": f"load-{kind}", "keyboard": kb, "phone": ph, "n": len(rs),
                     "shown_ms_p50": q([r["shown_ms"] for r in rs], 0.5),
                     "shown_ms_p90": q([r["shown_ms"] for r in rs], 0.9),
                     "anim_end_ms_p50": q([r["anim_end_ms"] for r in rs], 0.5)})
    for (kb, ph), rs in sorted(voice.items()):
        rows.append({"kind": "voice", "keyboard": kb, "phone": ph, "n": len(rs),
                     "wer_pct": pct(sum(r["word_err"] for r in rs), sum(r["words"] for r in rs)),
                     "cer_pct": pct(sum(r["char_err"] for r in rs), sum(r["chars"] for r in rs))})
    keys = sorted({k for r in rows for k in r}, key=lambda k: (k not in ("kind", "keyboard",
                  "phone", "mode", "set", "n"), k))
    with open(out / "summary.csv", "w", newline="") as fh:
        w = csv.DictWriter(fh, fieldnames=keys)
        w.writeheader()
        w.writerows(rows)
    lines = ["| Phone | Test | " + " | ".join(KEYBOARDS[k].name for k in KEYBOARDS) + " |",
             "|---|---|" + "---|" * len(KEYBOARDS)]
    tests = sorted({(r["phone"], r["kind"], r.get("mode", ""), r.get("set", "")) for r in rows})
    for ph, kind, mode, st in tests:
        cells = []
        for kb in KEYBOARDS:
            r = next((x for x in rows if x["phone"] == ph and x["kind"] == kind
                      and x.get("mode", "") == mode and x.get("set", "") == st
                      and x["keyboard"] == kb), None)
            if r is None:
                cells.append("")
            elif kind == "accuracy":
                extra = f", WER {r['wer_pct']}" if st in ("sentences", "jargon", "jargon2") else ""
                cells.append(f"{r['exact_pct']} % (n={r['n']}{extra})")
            elif kind.startswith("load"):
                cells.append(f"{r['shown_ms_p50']} ms (p90 {r['shown_ms_p90']}, n={r['n']})")
            else:
                cells.append(f"WER {r['wer_pct']} % (n={r['n']})")
        label = f"{mode} {st}" if kind == "accuracy" else kind
        lines.append(f"| {ph} | {label} | " + " | ".join(cells) + " |")
    (out / "summary.md").write_text("\n".join(lines) + "\n")
    print("\n".join(lines))


# ───────────────────────── jargon word table ───────────────────────────

# Words of the jargon set scored one by one (maintainer, 2026-12-21).
JARGON_HARD = ("rebooted linux github bulbasaur pokemon chatgpt lowkey mid wifi laptop doordash "
               "rizz selfie instagram ubuntu nvidia spotify airpods bluetooth minecraft javascript "
               "openai kubernetes sus googled tiktok ghosted localhost pikachu zelda bussin tbh idk "
               "python pwned fortnite adulting repo youtube texted yeet config").split()
JARGON_MODES = ("tap", "synth", "synthflat")


def aligned_correct(ref: str, hyp: str) -> List[bool]:
    """Per reference word: did it come out exactly, at its place (difflib word alignment of the
    normalised texts)."""
    import difflib
    r, h = norm_text(ref).split(), norm_text(hyp).split()
    ok = [False] * len(r)
    for a, _, n in difflib.SequenceMatcher(None, r, h, autojunk=False).get_matching_blocks():
        for k in range(a, a + n):
            ok[k] = True
    return ok


def jargon_table(out: Path, phones: Sequence[str]) -> str:
    """Markdown for the jargon set over `phones`: sentence exact / WER per keyboard and mode
    (SwiftKey on the Note10+ apart, as everywhere), then each hard word right / tries over the
    phones and modes, with whether CleverKeys' English dictionary has the word."""
    rows: Dict[Tuple[str, str, str], Dict[int, dict]] = {}
    for ph in phones:
        for f in (out / ph).glob("results-*-jargon.jsonl"):
            for l in f.read_text().splitlines():
                r = json.loads(l)
                if "ok" not in r or excluded(r):
                    continue
                kb = "swiftkey@note" if (r["keyboard"], ph) in EXCLUDE_FROM_POOL else r["keyboard"]
                rows.setdefault((kb, ph, r["mode"]), {})[r["i"]] = r
    cols = [(k, KEYBOARDS[k].name) for k in KEYBOARDS]
    if any(k[0] == "swiftkey@note" for k in rows):
        cols.append(("swiftkey@note", "SwiftKey, signed in (Note10+)"))
    lines = ["| Jargon sentences | " + " | ".join(n for _, n in cols) + " |",
             "|---|" + "---|" * len(cols)]
    for mode in JARGON_MODES:
        cells = []
        for kb, _ in cols:
            rs = [r for (k, _, m), d in rows.items() if k == kb and m == mode for r in d.values()]
            if not rs:
                cells.append("-")
                continue
            n = sum(r["ok"] for r in rs)
            we, wn = sum(r["word_err"] for r in rs), sum(r["words"] for r in rs)
            cells.append(f"{100 * n / len(rs):.0f} % ({n}/{len(rs)}), WER {100 * we / wn:.1f} %")
        lines.append(f"| {mode}, whole sentence exact | " + " | ".join(cells) + " |")
    try:
        ck_dict = json.loads((REPO / "src/main/assets/dictionaries/en_enhanced.json").read_text())
    except OSError:
        ck_dict = {}
    hard: Dict[Tuple[str, str], List[bool]] = {}
    for (kb, _, _), d in rows.items():
        for r in d.values():
            for w, ok in zip(norm_text(r["target"]).split(), aligned_correct(r["target"], r["field"])):
                if w in JARGON_HARD:
                    hard.setdefault((w, kb), []).append(ok)
    lines += ["", "| Word | in CleverKeys' dictionary | " + " | ".join(n for _, n in cols) + " |",
              "|---|---|" + "---|" * len(cols)]
    totals: Dict[str, List[bool]] = {}
    for w in JARGON_HARD:
        cells = []
        for kb, _ in cols:
            v = hard.get((w, kb), [])
            totals.setdefault(kb, []).extend(v)
            cells.append(f"{sum(v)}/{len(v)}" if v else "-")
        lines.append(f"| {w} | {'yes' if w in ck_dict else '**no**'} | " + " | ".join(cells) + " |")
    lines.append("| **all hard words** | | " + " | ".join(
        f"{100 * sum(totals[k]) / len(totals[k]):.0f} % ({sum(totals[k])}/{len(totals[k])})"
        if totals.get(k) else "-" for k, _ in cols) + " |")
    return "\n".join(lines) + "\n"


# ───────────────────────────── speed curve ─────────────────────────────

# duration factor -> mode, per path kind (x1 = the normal timed run)
SPEED_CURVE = {
    "synth": [(0.5, "synthfast2"), (0.67, "synthfast15"), (1.0, "synth"),
              (1.5, "synthslow15"), (2.0, "synthslow2")],
    "replay": [(0.5, "replayfast2"), (0.67, "replayfast15"), (1.0, "replay"),
               (1.5, "replayslow15"), (2.0, "replayslow2")],
}


def speed_rows(out: Path, phones: Sequence[str], kind: str, set_name: str = "sentences"
               ) -> Dict[str, List[Optional[Tuple[float, float, int]]]]:
    """keyboard -> per duration factor (exact %, WER %, n) of `set_name` over `phones`, or None.
    SwiftKey on the Note10+ is left out (EXCLUDE_FROM_POOL)."""
    res: Dict[str, List[Optional[Tuple[float, float, int]]]] = {}
    for kb in KEYBOARDS:
        cells: List[Optional[Tuple[float, float, int]]] = []
        for _, mode in SPEED_CURVE[kind]:
            rs: List[dict] = []
            for ph in phones:
                if (kb, ph) in EXCLUDE_FROM_POOL:
                    continue
                f = out / ph / f"results-{kb}-{mode}-{set_name}.jsonl"
                if f.exists():
                    d = {}
                    for l in f.read_text().splitlines():
                        r = json.loads(l)
                        if "ok" in r and not excluded(r):
                            d[r["i"]] = r
                    rs += d.values()
            if rs:
                n = len(rs)
                cells.append((100 * sum(r["ok"] for r in rs) / n,
                              100 * sum(r["word_err"] for r in rs) / max(1, sum(r["words"] for r in rs)), n))
            else:
                cells.append(None)
        res[kb] = cells
    return res


def speed_table(out: Path, phones: Sequence[str]) -> str:
    lines = []
    for kind in SPEED_CURVE:
        lines += [f"| {kind} sentences, duration | " + " | ".join(f"x{f:g}" for f, _ in SPEED_CURVE[kind])
                  + " |", "|---|" + "---|" * len(SPEED_CURVE[kind])]
        for kb, cells in speed_rows(out, phones, kind).items():
            lines.append(f"| {KEYBOARDS[kb].name} | " + " | ".join(
                f"{c[0]:.0f} % / {c[1]:.1f} % (n={c[2]})" if c else "-" for c in cells) + " |")
        lines.append("")
    return "\n".join(lines)


def speed_chart(out: Path, phones: Sequence[str], png: Path) -> None:
    """Exact-sentence rate against swipe duration, one line per keyboard, synth and replay side
    by side; 960x420 px PNG (PIL; no plotting library on this host)."""
    from PIL import Image, ImageDraw
    W, H, pad = 960, 420, 50
    colors = {"cleverkeys": (124, 77, 255), "gboard": (66, 133, 244), "swiftkey": (0, 150, 136),
              "futo": (255, 152, 0), "heliboard": (233, 30, 99)}
    im = Image.new("RGB", (W, H), (18, 18, 22))
    d = ImageDraw.Draw(im)
    pw = (W - 3 * pad) // 2
    for pi, kind in enumerate(SPEED_CURVE):
        x0, y0, x1, y1 = pad + pi * (pw + pad), pad, pad + pi * (pw + pad) + pw, H - pad
        d.rectangle([x0, y0, x1, y1], outline=(90, 90, 100))
        d.text((x0, 15), f"{kind}: whole sentences exact vs duration", fill=(230, 230, 230))
        facs = [f for f, _ in SPEED_CURVE[kind]]
        fx = lambda f: x0 + (f - facs[0]) / (facs[-1] - facs[0]) * (x1 - x0)
        fy = lambda v: y1 - v / 100 * (y1 - y0)
        for v in (0, 50, 100):
            d.line([x0, fy(v), x1, fy(v)], fill=(50, 50, 58))
            d.text((x0 - 32, fy(v) - 6), f"{v}%", fill=(170, 170, 170))
        for f in facs:
            d.text((fx(f) - 10, y1 + 6), f"x{f:g}", fill=(170, 170, 170))
        for kb, cells in speed_rows(out, phones, kind).items():
            pts = [(fx(f), fy(c[0])) for f, c in zip(facs, cells) if c]
            if len(pts) > 1:
                d.line(pts, fill=colors[kb], width=3)
            for x, y in pts:
                d.ellipse([x - 3, y - 3, x + 3, y + 3], fill=colors[kb])
    for i, kb in enumerate(KEYBOARDS):
        d.text((pad + i * 170, H - 18), KEYBOARDS[kb].name, fill=colors[kb])
    im.save(png)


# ─────────────────────────── pooled table ──────────────────────────────

# Rows of the README / headline table: (label, mode, set) for accuracy rows.
HEADLINE_ACC = [
    ("Autocorrect: typed misspellings fixed (tap)", "tap", "typos"),
    ("Tap: contraction letters get the apostrophe", "tap", "contractions"),
    ("Tap: correct words and sentences left alone", "tap", "long+short+sentences"),
    ("Swipe, synthetic: contractions", "synth", "contractions"),
    ("Swipe, synthetic: long words (10+ letters)", "synth", "long"),
    ("Swipe, synthetic: short words (2-3 letters)", "synth", "short"),
    ("Swipe, synthetic: words with a doubled letter", "synth", "double-letter words"),
    ("Swipe, synthetic: whole sentences exact", "synth", "sentences"),
    ("Swipe, replayed human traces: contractions", "replay", "contractions"),
    ("Swipe, replayed human traces: long words", "replay", "long"),
    ("Swipe, replayed human traces: short words", "replay", "short"),
    ("Swipe, replayed human traces: whole sentences exact", "replay", "sentences"),
    ("Swipe, synthetic without timing cues: whole sentences exact", "synthflat", "sentences"),
]
# The Note10+'s SwiftKey is the maintainer's signed-in copy: shown apart, never pooled.
EXCLUDE_FROM_POOL = {("swiftkey", "note")}
# The headline pool: the three phones of the original bench. The Pixel 11 Pro (added
# 2026-12-21, after the headline had been published) gets its own table (pooled-p11.md) rather
# than shifting the pooled numbers.
POOL_PHONES = ("note", "saga", "pixel")


def pooled_table(out: Path, only: Sequence[str] = POOL_PHONES) -> str:
    """Markdown table pooled over the phones: item-level % exact (correct / items, all phones),
    sentence WER, median cold/warm show latency, voice WER. SwiftKey on the Note10+ is left out
    of the pool (EXCLUDE_FROM_POOL) and given as its own column."""
    rows: Dict[Tuple[str, str, str, str], Dict[object, dict]] = {}
    loads: Dict[Tuple[str, str], List[float]] = {}
    voice: Dict[str, List[dict]] = {}
    phones = sorted(p.name for p in out.iterdir() if p.is_dir() and p.name in only)
    for ph in phones:
        pdir = out / ph
        for f in pdir.glob("results-*.jsonl"):
            for l in f.read_text().splitlines():
                r = json.loads(l)
                # lost_log: the item's logcat lines were overwritten before they were read
                # (Pixel 11 Pro, 256 KiB buffer, Gboard sentences): no measurement, not a miss
                if "ok" not in r or excluded(r):
                    continue
                st = r["set"]
                if st == "contractions" and r.get("ambiguous"):
                    continue
                keys = [st]
                if st in ("long", "short", "sentences"):
                    keys.append("long+short+sentences")
                if st in ("contractions", "long", "short") and re.search(r"(.)\1", r["letters"]):
                    keys.append("double-letter words")
                for k in keys:
                    rows.setdefault((r["keyboard"], ph, r["mode"], k), {})[f"{st}:{r['i']}"] = r
        for f in pdir.glob("load-*.jsonl"):
            for l in f.read_text().splitlines():
                r = json.loads(l)
                if r.get("shown_ms") is not None:
                    loads.setdefault((r["keyboard"], ph, r["kind"]), []).append(r["shown_ms"])
        for f in pdir.glob("voice-*.jsonl"):
            for l in f.read_text().splitlines():
                r = json.loads(l)
                # discarded clips, and side experiments that are not a keyboard's voice set
                # (saga/voice-gboard-aec-check.jsonl: clips played from another phone)
                if r.get("discarded") or "keyboard" not in r:
                    continue
                kbv = r["keyboard"] + (f"-{r['variant']}" if r.get("variant") else "")
                voice.setdefault(f"{kbv}@{ph}", []).append(r)
    cols = [(k, KEYBOARDS[k].name) for k in KEYBOARDS]
    if "note" in phones:
        cols.append(("swiftkey@note", "SwiftKey, signed in (Note10+)"))

    def acc(kb: str, mode: str, st: str) -> str:
        sel_ph = ["note"] if kb == "swiftkey@note" else [p for p in phones if (kb, p) not in EXCLUDE_FROM_POOL]
        k = "swiftkey" if kb == "swiftkey@note" else kb
        rs = [r for p in sel_ph for r in rows.get((k, p, mode, st), {}).values()]
        if not rs:
            return "-"
        n = sum(r["ok"] for r in rs)
        cell = f"{100 * n / len(rs):.0f} % ({n}/{len(rs)})"
        if st == "sentences":
            we, wn = sum(r["word_err"] for r in rs), sum(r["words"] for r in rs)
            cell += f", WER {100 * we / wn:.1f} %"
        return cell

    def lat(kb: str, kind: str) -> str:
        sel_ph = ["note"] if kb == "swiftkey@note" else [p for p in phones if (kb, p) not in EXCLUDE_FROM_POOL]
        k = "swiftkey" if kb == "swiftkey@note" else kb
        v = sorted(x for p in sel_ph for x in loads.get((k, p, kind), []))
        return f"{statistics.median(v):.0f} ms" if v else "-"

    lines = ["| Test | " + " | ".join(n for _, n in cols) + " |", "|---|" + "---|" * len(cols)]
    for label, mode, st in HEADLINE_ACC:
        lines.append(f"| {label} | " + " | ".join(acc(k, mode, st) for k, _ in cols) + " |")
    for kind, label in (("cold", "Keyboard shown, cold (median)"), ("warm", "Keyboard shown, warm (median)")):
        lines.append(f"| {label} | " + " | ".join(lat(k, kind) for k, _ in cols) + " |")
    vkeys = sorted({k.split("@")[0] for k in voice})
    for vk in vkeys:
        rs = [r for k, v in voice.items() if k.split("@")[0] == vk for r in v
              if not (vk == "swiftkey" and k.endswith("@note"))]
        we, wn = sum(r["word_err"] for r in rs), sum(r["words"] for r in rs)
        ph_n = len({r["phone"] for r in rs})
        lines.append(f"| Voice WER, {vk} ({len(rs)} clips, {ph_n} phones) | "
                     + " | ".join((f"{100 * we / wn:.1f} %" if vk.split("-")[0] == k else "")
                                  for k, _ in cols) + " |")
    return "\n".join(lines) + "\n"


# ───────────────────────────── builds ──────────────────────────────────

def record_builds(ph: Phone) -> Path:
    """Exact build of every keyboard (and the host app) on the phone: versionName, versionCode,
    lastUpdateTime and the sha256 of each installed APK file, into <phone>/builds.json."""
    d = {"phone": ph.name, "model": ph.sh("getprop ro.product.model").strip(),
         "android": ph.sh("getprop ro.build.version.release").strip(),
         "sdk": ph.sh("getprop ro.build.version.sdk").strip(),
         "build": ph.sh("getprop ro.build.fingerprint").strip(),
         "recorded": time.strftime("%Y-%m-%dT%H:%M:%S%z"), "packages": {}}
    for pkg in [k.pkg for k in KEYBOARDS.values()] + [HOST_PKG]:
        dump = ph.sh(f"dumpsys package {pkg}")
        vn = re.search(r"versionName=(\S+)", dump)
        vc = re.search(r"versionCode=(\d+)", dump)
        lu = re.search(r"lastUpdateTime=(.+)", dump)
        apks = [l.split(":", 1)[1].strip() for l in ph.sh(f"pm path {pkg}").splitlines()
                if l.startswith("package:")]
        shas = {}
        for a in apks:
            o = ph.sh(f"sha256sum '{a}'").split()
            shas[a.rsplit("/", 1)[-1]] = o[0] if o else ""
        d["packages"][pkg] = {"versionName": vn.group(1) if vn else None,
                              "versionCode": vc.group(1) if vc else None,
                              "lastUpdateTime": lu.group(1).strip() if lu else None,
                              "apk_sha256": shas}
    p = ph.out / "builds.json"
    p.write_text(json.dumps(d, indent=1))
    print(json.dumps({k: (v["versionName"], v["versionCode"]) for k, v in d["packages"].items()}))
    return p


# ───────────────────────────── misses ──────────────────────────────────

def mark_lost_logs(out: Path) -> None:
    """Flag result rows whose measurement was lost, not missed: the batch's logcat (read once,
    after the batch) no longer held any of the item's lines, because the phone's log ring
    buffer overran during the batch (256 KiB `main` buffer; Gboard logs heavily, so its
    10-sentence batches lost their first items). Such an item's last text event is after its
    end mark, so its field reads back empty. The row gets "lost_log": true and is left out of
    scoring and miss export; rows already flagged stay flagged. Prints what it flagged."""
    for pdir in sorted(p for p in out.iterdir() if p.is_dir() and not p.name.startswith("pilot")):
        lost: Dict[str, set] = {}
        for kbb in sorted((pdir / "raw").glob("*-[0-9][0-9][0-9].kbb")):
            injout = kbb.with_suffix(".injout")
            if not injout.exists():
                continue
            texts = [int(l.split()[1]) for l in kbb.read_text().splitlines() if l.startswith("TXT ")]
            first = min(texts) if texts else None
            tag = kbb.stem.rsplit("-", 1)[0]          # <kb>-<mode>-<set>
            for l in injout.read_text().splitlines():
                f = l.split()
                if len(f) >= 4 and f[0] == "MARK" and re.fullmatch(r"i\d+\.end", f[1]):
                    if first is None or int(f[3]) < first:
                        lost.setdefault(tag, set()).add(int(f[1][1:-4]))
        for tag, idx in sorted(lost.items()):
            path = pdir / f"results-{tag}.jsonl"
            if not path.exists():
                continue
            rows = [json.loads(l) for l in path.read_text().splitlines()]
            flagged = []
            for r in rows:
                if r.get("i") in idx and "field" in r and not r["field"].strip():
                    if not r.get("lost_log"):
                        r["lost_log"] = True
                    flagged.append(r["i"])
            path.write_text("".join(json.dumps(r) + "\n" for r in rows))
            print(f"{pdir.name} {tag}: lost_log {sorted(flagged)}")


def export_misses(out: Path, keyboards: Sequence[str]) -> None:
    """For every missed item of `keyboards`, write <phone>/misses/<kb>-<mode>-<set>-i<N>.inj
    (the exact injector lines of that item: CLEAR, every tap/trace with its points and times)
    and a .json with the result row, so the item can be re-injected on its own:
      adb push X.inj /data/local/tmp/kbb-script.txt && adb shell CLASSPATH=... app_process / Inj ...
    The lines are cut from the batch's raw/<tag>.inj by the item label (i<N>.)."""
    for pdir in sorted(p for p in out.iterdir() if p.is_dir() and not p.name.startswith("pilot")):
        mdir = pdir / "misses"
        for f in sorted(pdir.glob("results-*.jsonl")):
            for l in f.read_text().splitlines():
                r = json.loads(l)
                if r.get("ok", True) or excluded(r) or r["keyboard"] not in keyboards:
                    continue
                tag = f"{r['keyboard']}-{r['mode']}-{r['set']}"
                lab = f"i{r['i']}."
                lines: List[str] = []
                for inj in sorted((pdir / "raw").glob(f"{tag}-*.inj")):
                    inside = False
                    for il in inj.read_text().splitlines():  # the block i<N>.clear .. i<N>.end
                        fld = il.split()
                        if len(fld) > 1 and fld[1] == f"{lab}clear":
                            inside = True
                        if inside:
                            lines.append(il)
                        if len(fld) > 1 and fld[1] == f"{lab}end":
                            inside = False
                if not lines:
                    continue
                mdir.mkdir(exist_ok=True)
                stem = mdir / f"{tag}-i{r['i']:03d}"
                stem.with_suffix(".inj").write_text("\n".join(lines) + "\n")
                stem.with_suffix(".json").write_text(json.dumps(r, indent=1))
        if mdir.exists():
            print(f"{pdir.name}: {len(list(mdir.glob('*.inj')))} miss scripts in {mdir}")


# ──────────────────────────── snapshot ─────────────────────────────────

def snapshot(ph: Phone) -> Path:
    d = {f"{ns} {k}": ph.sh(f"settings get {ns} {k}").strip() for ns, k in SETTINGS}
    d["volume_music"] = ph.sh("cmd media_session volume --stream 3 --get 2>/dev/null | tail -1")
    d["focus"] = ph.focus()
    m = re.search(r"u0 ([\w.]+)/", d["focus"])
    d["front_pkg"] = m.group(1) if m else ""
    p = ph.out / f"snapshot-{time.strftime('%Y%m%d-%H%M%S')}.json"
    p.write_text(json.dumps(d, indent=1))
    print(p)
    return p


def restore(ph: Phone, snap: Path) -> None:
    d = json.loads(snap.read_text())
    for ns, k in SETTINGS:
        if f"{ns} {k}" not in d:   # a snapshot from before the setting was tracked
            continue
        v = d[f"{ns} {k}"]
        if (ns, k) in OBSERVE_ONLY:
            continue
        if v == "null":
            ph.sh(f"settings delete {ns} {k}")
        else:
            ph.sh(f"settings put {ns} {k} '{v}'")
    ime = d["secure default_input_method"]
    ph.sh(f"ime set {ime}")
    bad = []
    for ns, k in SETTINGS:
        if f"{ns} {k}" not in d:
            continue
        now = ph.sh(f"settings get {ns} {k}").strip()
        if now != d[f"{ns} {k}"]:
            if (ns, k) in OBSERVE_ONLY:
                print(f"left as the owner set it: {ns} {k} {now!r} (was {d[f'{ns} {k}']!r})")
                continue
            bad.append(f"{ns} {k}: {now!r} != {d[f'{ns} {k}']!r}")
    print("restore read-back:", "all identical" if not bad else bad)


# ──────────────────────────────── cli ──────────────────────────────────

def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawTextHelpFormatter)
    ap.add_argument("--phone", choices=sorted(PHONES), help="required for every command but score")
    ap.add_argument("--out", type=Path, default=OUT_DEFAULT)
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("snapshot")
    sub.add_parser("wait-idle")   # block until 120 s without someone else's touch, no keyguard
    sub.add_parser("score")
    s = sub.add_parser("fit-timing")
    s.add_argument("geometry", type=Path)
    s = sub.add_parser("overlaps")   # voice clips that overlapped other audio (read-only)
    s.add_argument("--mark", action="store_true", help="discard the overlapping rows")
    s.add_argument("--inaudible-from", action="append", default=[], metavar="DEV=TIME",
                   help="device not audible from this local time on (HH:MM[:SS] today, or "
                        "YYYY-MM-DDTHH:MM[:SS]); repeatable")
    s.add_argument("--dumps", default="", help="directory of saved dumpsys audio texts "
                                               "(read if present, else written)")
    sub.add_parser("mark-lost")   # flag items whose logcat was overwritten (lost_log)
    s = sub.add_parser("misses")
    s.add_argument("keyboards", nargs="*", default=["cleverkeys"])
    sub.add_parser("ui-list")
    s = sub.add_parser("remove-voicepack")
    s.add_argument("variant", choices=["tiny", "small"])
    sub.add_parser("builds")
    s = sub.add_parser("import-voicepack")
    s.add_argument("zip", type=Path)
    s = sub.add_parser("ui-tap")
    s.add_argument("pattern")
    s.add_argument("pkg", help="package that must hold focus for the tap")
    r = sub.add_parser("restore")
    r.add_argument("snapshot", type=Path)
    for name in ("setup", "calibrate", "verify"):
        s = sub.add_parser(name)
        s.add_argument("kb", choices=sorted(KEYBOARDS))
    s = sub.add_parser("load")
    s.add_argument("kb", choices=sorted(KEYBOARDS))
    s.add_argument("--reps", type=int, default=5)
    s = sub.add_parser("run")
    s.add_argument("kb", choices=sorted(KEYBOARDS))
    s.add_argument("mode", choices=["tap", "synth", "synthflat", "replay", *SPEED_MODES])
    s.add_argument("set", choices=["contractions", "long", "short", "sentences", "typos", "jargon", "jargon2"])
    s.add_argument("--limit", type=int, default=0)
    s.add_argument("--offset", type=int, default=0)
    s.add_argument("--only", default="", help="comma-separated item indexes to rerun, one per batch")
    s = sub.add_parser("voice")
    s.add_argument("kb", choices=sorted(KEYBOARDS))
    s.add_argument("--mic", required=True, help="x,y of the keyboard's microphone key")
    s.add_argument("--clips", default="", help="comma-separated clip indexes (default all 18)")
    s.add_argument("--stop-tap", action="store_true")
    s.add_argument("--hold-ms", type=int, default=0, help="long-press the mic key this long")
    s.add_argument("--mic-to", default="", help="x,y: swipe from --mic to here instead of a tap")
    s.add_argument("--variant", default="", help="label for this run (e.g. tiny / small)")
    a = ap.parse_args()
    if a.cmd == "score":
        summarize(a.out)
        (a.out / "pooled.md").write_text(pooled_table(a.out))
        (a.out / "pooled-p11.md").write_text(pooled_table(a.out, ("p11",)))
        jl = ["# Jargon, slang and proper nouns (generated by `kbbench.py score`)", ""]
        for title, phs in (("Pooled: Note10+, Saga, Pixel 8 Pro", POOL_PHONES),
                           ("Note10+", ("note",)), ("Saga", ("saga",)),
                           ("Pixel 8 Pro", ("pixel",)), ("Pixel 11 Pro", ("p11",))):
            jl += [f"## {title}", "", jargon_table(a.out, phs)]
        (a.out / "jargon.md").write_text("\n".join(jl))
        sl = ["# Swipe speed: whole sentences exact / WER by duration (generated by `kbbench.py score`)",
              "", "x1 = the normal timed run; x0.5 = twice as fast; x2 = half as fast.", ""]
        for title, phs in (("Pooled: Note10+, Saga, Pixel 8 Pro", POOL_PHONES),
                           ("Pixel 11 Pro", ("p11",))):
            sl += [f"## {title}", "", speed_table(a.out, phs)]
        (a.out / "speed.md").write_text("\n".join(sl))
        speed_chart(a.out, POOL_PHONES, a.out / "speed-curve.png")
        print(pooled_table(a.out))
        return
    if a.cmd == "fit-timing":
        fit_timing(a.geometry)
        return
    if a.cmd == "misses":
        export_misses(a.out, a.keyboards)
        return
    if a.cmd == "overlaps":
        if not a.phone:
            ap.error("--phone is required")
        inaud: Dict[str, float] = {}
        for spec in a.inaudible_from:
            dev, _, t = spec.partition("=")
            if "T" not in t:
                t = time.strftime("%Y-%m-%dT") + t
            fmt = "%Y-%m-%dT%H:%M:%S" if t.count(":") == 2 else "%Y-%m-%dT%H:%M"
            inaud[dev] = time.mktime(time.strptime(t, fmt))
        voice_overlaps(a.out, a.phone, a.mark, inaud, Path(a.dumps) if a.dumps else None)
        return
    if a.cmd == "mark-lost":
        mark_lost_logs(a.out)
        return
    if not a.phone:
        ap.error("--phone is required")
    ph = Phone(a.phone, a.out)
    if a.cmd == "wait-idle":
        deadline = time.time() + USER_IDLE_MAX_WAIT_S
        while True:
            ph.wait_user_idle()
            if not ph.battery_ok():
                sys.exit("battery below 30 % and not charging: pause and report")
            if ph.screen_ready():
                break
            if time.time() > deadline:
                sys.exit("keyguard showing for too long")
            print(f"{time.strftime('%F %T')} {ph.name}: keyguard showing: waiting", flush=True)
            time.sleep(USER_IDLE_POLL_S)
        print(f"{time.strftime('%F %T')} {ph.name}: idle, unlocked")
        return
    if a.cmd == "snapshot":
        snapshot(ph)
    elif a.cmd == "remove-voicepack":
        sys.exit(0 if remove_voicepack(ph, a.variant) else 1)
    elif a.cmd == "import-voicepack":
        sys.exit(0 if import_voicepack(ph, a.zip) else 1)
    elif a.cmd == "builds":
        record_builds(ph)
    elif a.cmd == "ui-list":
        print(ph.focus())
        for t, d, rid, b, c in ui_nodes(ph):
            if t or d:
                print(f"{'*' if c else ' '} {b} {t!r} {d!r} {rid}")
    elif a.cmd == "ui-tap":
        ui_tap(ph, a.pattern, a.pkg)
    elif a.cmd == "restore":
        restore(ph, a.snapshot)
    else:
        ph.push_injector()
        if a.cmd == "setup":
            setup(ph, a.kb)
        elif a.cmd == "calibrate":
            setup(ph, a.kb)
            g = calibrate(ph, a.kb)
            print(json.dumps(g.__dict__))
        elif a.cmd == "verify":
            verify(ph, a.kb)
        elif a.cmd == "load":
            setup(ph, a.kb)
            load_test(ph, a.kb, a.reps)
        elif a.cmd == "run":
            run_set(ph, a.kb, a.mode, a.set, a.limit, a.offset,
                    [int(x) for x in a.only.split(",")] if a.only else None)
        elif a.cmd == "voice":
            x, y = map(int, a.mic.split(","))
            clips = [int(c) for c in a.clips.split(",")] if a.clips else list(range(18))
            to = tuple(map(int, a.mic_to.split(","))) if a.mic_to else None
            voice_test(ph, a.kb, (x, y), clips, a.stop_tap, a.hold_ms, a.variant, to)


if __name__ == "__main__":
    main()
