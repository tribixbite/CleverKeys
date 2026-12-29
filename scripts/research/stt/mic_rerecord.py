#!/usr/bin/env python3
"""Re-record clip lists through a test phone's loudspeaker and microphone (2026-12-29).

  python3 mic_rerecord.py --adb SERIAL --volume 17 --out DIR --list a.tsv [--list b.tsv ...]

For every `id TAB wav` list it writes DIR/wav/<list name>/<id>.wav (what the phone's microphone
heard while the phone played the clip) and DIR/lists/<list name>.tsv with the same ids, so the
recordings are scored against the same references as the originals. DIR/mic.log keeps the
app's per-clip lines (peak level, clipped samples, whether the app lost the foreground).

The phone side is scripts/research/stt/micrec (build it first with its build.sh): an activity
that records with CleverKeys' recorder settings while it plays. This script follows the voice
rules of .claude/skills/device-testing: it waits until nobody has touched the phone for two
minutes, holds the host-wide voice lock while sound plays (~/.cache/kb-bench-voice.lock, shared
with scripts/kb-bench), and leaves nothing behind: the media volume is restored and read back,
RECORD_AUDIO revoked, the app uninstalled, the pushed archive deleted.
"""
from __future__ import annotations

import argparse
import fcntl
import io
import re
import subprocess
import sys
import tarfile
import time
from pathlib import Path

PKG = "org.sttbench.micrec"
REMOTE_TAR = "/data/local/tmp/micrec-in.tar"
VOICE_LOCK = Path.home() / ".cache" / "kb-bench-voice.lock"
IDLE_MS = 120_000


class Phone:
    def __init__(self, serial: str, port: int | None):
        self.base = ["adb"] + (["-P", str(port)] if port else []) + ["-s", serial]

    def adb(self, *args: str, data: bytes | None = None, check: bool = True) -> bytes:
        r = subprocess.run(self.base + list(args), input=data, capture_output=True,
                           stdin=None if data is not None else subprocess.DEVNULL)
        if check and r.returncode:
            raise RuntimeError(f"adb {' '.join(args)[:120]}: {r.stderr.decode(errors='replace')[:300]}")
        return r.stdout

    def sh(self, cmd: str, check: bool = True) -> str:
        return self.adb("shell", cmd, check=check).decode(errors="replace")

    def idle_ms(self) -> int:
        m = re.search(r"\blastUserActivityTime=\d+ \((\d+) ms ago\)", self.sh("dumpsys power"))
        if not m:
            raise RuntimeError("dumpsys power has no lastUserActivityTime: cannot tell if in use")
        return int(m.group(1))

    def volume(self) -> int:
        out = self.sh("cmd media_session volume --stream 3 --get")
        return int(re.search(r"volume is (\d+)", out).group(1))

    def set_volume(self, want: int) -> int:
        """Set the media volume and return what the phone then reports. `cmd media_session
        volume --set` is accepted and ignored on Android 17 (Pixel 8 Pro, 2026-12-29), so
        `cmd audio set-volume` is tried when the first command changed nothing."""
        self.sh(f"cmd media_session volume --stream 3 --set {want}")
        if self.volume() != want:
            self.sh(f"cmd audio set-volume 3 {want}", check=False)
        return self.volume()


def read_list(path: Path) -> list[tuple[str, Path]]:
    out = []
    for line in path.read_text().splitlines():
        if line.strip():
            cid, wav = line.split("\t")
            out.append((cid, Path(wav)))
    return out


def main() -> None:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--adb", required=True, help="adb serial of the test phone")
    ap.add_argument("--adb-port", type=int, help="adb server port, when not the default server")
    ap.add_argument("--apk", type=Path, default=Path(__file__).parent / "micrec" / "out" / "micrec.apk")
    ap.add_argument("--volume", type=int, required=True, help="media volume index while playing")
    ap.add_argument("--list", action="append", required=True, type=Path)
    ap.add_argument("--out", required=True, type=Path)
    ap.add_argument("--lead-ms", type=int, default=500)
    ap.add_argument("--tail-ms", type=int, default=700)
    args = ap.parse_args()

    ph = Phone(args.adb, args.adb_port)
    sets = {p.stem: read_list(p) for p in args.list}
    clips = [(name, cid, wav) for name, items in sets.items() for cid, wav in items]
    audio_s = sum(w.stat().st_size - 44 for _, _, w in clips) / 32_000
    print(f"{len(clips)} clips, {audio_s:.0f} s of audio, phone {ph.sh('getprop ro.product.model').strip()}")

    # 1. never under someone's hands, never on a locked or sleeping phone
    while (idle := ph.idle_ms()) < IDLE_MS:
        print(f"phone used {idle} ms ago: waiting")
        time.sleep(30)
    power = ph.sh("dumpsys power")
    if "mWakefulness=Awake" not in power:
        raise SystemExit("phone is not awake: wake and unlock it by hand, this script does not")
    if "isKeyguardShowing=true" in ph.sh("dumpsys window"):
        raise SystemExit("phone is locked")

    orig_volume = ph.volume()
    installed_before = PKG in ph.sh("pm list packages")
    (args.out / "lists").mkdir(parents=True, exist_ok=True)
    log_path = args.out / "mic.log"
    try:
        ph.adb("install", "-r", "--no-streaming", str(args.apk))
        ph.sh(f"pm grant {PKG} android.permission.RECORD_AUDIO")
        # 2. clips in: one tar through the shell into the app's private files (run-as, debuggable)
        buf = io.BytesIO()
        with tarfile.open(fileobj=buf, mode="w") as tar:
            for name, cid, wav in clips:
                tar.add(wav, arcname=f"{name}__{cid}.wav")
            listing = "".join(f"{name}__{cid}.wav\n" for name, cid, _ in clips).encode()
            info = tarfile.TarInfo("list.txt")
            info.size = len(listing)
            tar.addfile(info, io.BytesIO(listing))
        local_tar = args.out / "in.tar"
        local_tar.write_bytes(buf.getvalue())
        ph.adb("push", str(local_tar), REMOTE_TAR)
        local_tar.unlink()
        ph.sh(f"run-as {PKG} sh -c 'rm -rf files/in files/out; mkdir -p files/in files/out'")
        ph.sh(f"cat {REMOTE_TAR} | run-as {PKG} tar xf - -C files/in")
        ph.sh(f"rm -f {REMOTE_TAR}")

        # 3. play and record, alone on the air
        VOICE_LOCK.parent.mkdir(parents=True, exist_ok=True)
        with open(VOICE_LOCK, "w") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            got = ph.set_volume(args.volume)
            print(f"media volume {orig_volume} -> {got} (wanted {args.volume})")
            if got != args.volume:
                raise SystemExit("could not set the media volume")
            start = ph.sh("date '+%m-%d %H:%M:%S.000'").strip()
            ph.sh(f"am start -n {PKG}/.MainActivity --es list list.txt "
                  f"--ei lead_ms {args.lead_ms} --ei tail_ms {args.tail_ms}")
            logcat = subprocess.Popen(ph.base + ["logcat", "-T", start, "-s", "MICREC", "-v", "time"],
                                      stdout=subprocess.PIPE, stdin=subprocess.DEVNULL, text=True)
            deadline = time.time() + audio_s + len(clips) * 4 + 120
            lines: list[str] = []
            try:
                for line in logcat.stdout:  # type: ignore[union-attr]
                    if "MICREC" not in line:
                        continue
                    lines.append(line.rstrip())
                    print(line.rstrip(), flush=True)
                    if " done " in line or "error no RECORD_AUDIO" in line or "error list" in line:
                        break
                    if time.time() > deadline:
                        print("timed out waiting for the app", file=sys.stderr)
                        break
            finally:
                logcat.kill()
                log_path.write_text("\n".join(lines) + "\n")
                print(f"media volume restored to {ph.set_volume(orig_volume)} (was {orig_volume})")
                fcntl.flock(lock, fcntl.LOCK_UN)

        # 4. recordings out
        data = ph.adb("exec-out", f"run-as {PKG} tar cf - -C files/out .")
        with tarfile.open(fileobj=io.BytesIO(data)) as tar:
            members = {Path(m.name).name: m for m in tar.getmembers() if m.isfile()}
            for name, items in sets.items():
                d = args.out / "wav" / name
                d.mkdir(parents=True, exist_ok=True)
                rows = []
                for cid, _ in items:
                    m = members.get(f"{name}__{cid}.wav")
                    if m is None:
                        print(f"missing recording: {name} {cid}", file=sys.stderr)
                        continue
                    dest = d / f"{cid}.wav"
                    dest.write_bytes(tar.extractfile(m).read())  # type: ignore[union-attr]
                    rows.append(f"{cid}\t{dest.resolve()}")
                (args.out / "lists" / f"{name}.tsv").write_text("\n".join(rows) + "\n")
                print(f"{name}: {len(rows)}/{len(items)} recordings")
    finally:
        # 5. leave no trace
        ph.sh(f"am force-stop {PKG}", check=False)
        ph.sh(f"rm -f {REMOTE_TAR}", check=False)
        if ph.volume() != orig_volume:
            ph.set_volume(orig_volume)
        if not installed_before:
            ph.sh(f"pm revoke {PKG} android.permission.RECORD_AUDIO", check=False)
            ph.adb("uninstall", PKG, check=False)
        print(f"after: volume {ph.volume()} (before {orig_volume}), "
              f"app installed: {PKG in ph.sh('pm list packages')}, "
              f"focus: {ph.sh('dumpsys window | grep mCurrentFocus').strip()}")


if __name__ == "__main__":
    main()
