# Power, CPU and memory on the Pixel 11 Pro: installed release vs v2.0.0-rc.3 (2026-12-20)

Status: **A measured (9 runs); B not measured.**

- The first rc.3 release run (`50622936009`) was cancelled before its publish (signing) job.
- The rebuilt run (`50640378529`) published `v2.0.0-rc.3` at ~22:20Z.
- By then the phone could no longer run a shell over adb. Every `adb shell` fails with
  `exec '/system/bin/sh' failed: Permission denied`; file sync (`adb pull`) still works.
  - This followed another session's reboot to fastboot at 16:41Z (sharing log).
  - It blocks install, Perfetto, dumpsys and settings, so B could not run. The phone was not
    checked out again, and nothing was changed on it.
- The method below is ready for B: install, then the same series.

Method: `docs/eval/2026-12-09-graphene-pixel-latency-power-ram.md` (Pixel 8 Pro), replicated as
closely as this phone allows. The deviations are listed under Setup.

## Setup

- **Phone:** Pixel 11 Pro, stock Android 17 (API 37, CP4A.261205.008.B2), 1080x2410, portrait
  (rotation locked for the runs).
  - Power: on AC, but battery status 4 ("not charging": charge-limited at 90 %, level 90 the whole
    session). The rails read normally; battery-level deltas mean nothing here.
  - Brightness: manual 100 for the runs (the phone was at manual 4; restored).
  - Thermal status 0 before every run; battery 26.5–27.9 °C; phone load average 0.5–1.7.
- **Build A:** the installed release `tribixbite.cleverkeys`:
  - versionName 2.0.0, versionCode 200002, lastUpdateTime 2026-12-11 16:31:41;
  - base.apk SHA-256 `c364949c…59a263cb`;
  - signer SHA-256 `3c70de88…aedfb97e` (CN=CleverKeys, O=tribixbite).
  - It's a quiet build, so latency isn't in its logcat; this round measures no latency.
- **Build B:** `CleverKeys-v2.0.0-rc.3-arm64-v8a.apk` from the GitHub pre-release, to go
  `adb install -r` over A. **Not run.**
  - versionName 2.0.0-rc.3, versionCode 200002 (the same as A, so the data is kept).
  - SHA-256 `03939cc8…1cd6e4a8`.
  - Signer SHA-256 `3c70de88…aedfb97e`, the same as A's.
- **Field:** a new Chrome tab holding one textarea plus "clear" and "blur" buttons
  (`scripts/openpage.sh`).
  - Chrome on this phone shows a blank page for `data:` URLs sent by intent. The intent only opens
    the tab; the URL is then typed into the omnibox and the *navigate* suggestion is tapped.
    Pressing Enter runs a Google search on the URL text instead; this happened once.
  - A LAN-served page asks for Chrome's local-network permission. That prompt was dismissed and
    the approach dropped.
  - The tab was closed afterwards with Ctrl+W, and the tab count was back to the one found.
- **Keyboard:** the user's own layout and theme, as found:
  - QWERTY, no number row, a Ctrl/Fn bottom row, dark purple theme;
  - no animated scene: 0 frames in every idle run.

  So every typing run is also the "user's theme as-is" case; no theme setting was changed.
- **Input:** the 12-09 `monkey -f` script, regenerated for this screen.
  - The 12-09 generator's arguments weren't kept. They were recovered by decoding its
    `typing.txt` against the 8 Pro key centres (`scripts/decode.py`): `the␣ world␣ hello␣ people
    about keyboard␣ there would think␣ because something ⏎`.
    - That is 27 taps and 7 swipes per pass, with 300 ms after every swipe but the first.
    - Swipe moves are every 18 px / 8 ms.
  - Key centres come from a screenshot of this keyboard (`scripts/mkmonkey11.py`).
  - A pass takes 15.4 s here, so a 90 s run replays it 6 times: ~162 taps and 42 swipes.
  - One probe pass committed `the world  hello people about keyboard the would think because
    something`. "there" decoded as "the", the same kind of synthetic-swipe miss as 12-09's
    "typing"→"topping".
- **Each run** (`scripts/scenario.sh`, 90 s):
  - Before starting, it checks:
    - Chrome has focus, and focus is checked again before every monkey pass;
    - `mInputShown` matches the case;
    - the default IME is CleverKeys.
  - Then a 45 s settle.
  - `monkey` turns `accelerometer_rotation` on, so it's reset after every run.
  - Cases: (1) keyboard shown, idle; (2) typing; (3) keyboard hidden: the field blurred by the page's
    "clear" button, `mInputShown=false`. Order per round: shown, typing, hidden; 3 rounds.
- **Power:** Perfetto `android.power` rails, `collect_power_rails`, no root, 1 s polling.
- **CPU:** CleverKeys' utime + stime from `/proc/<pid>/stat` over the window. It was the same pid
  in every run, so the process never restarted.
- **Memory:** `dumpsys meminfo` at the end of the window. On stock Android, Native Heap is reported
  normally (unlike GrapheneOS's hardened_malloc). Graphics = GL + EGL mtrack.
- **Frames:** `dumpsys gfxinfo` after a reset at the window start.

## Rails on this phone

The Pixel 11 Pro reports 33 rails. They differ from the 8 Pro's: no `VSYS_PWR_DISPLAY`/`L22M_DISP`,
no MIF/CPUCL names. The full list from a 15 s idle trace is in `rails-list-probe.txt`.

| Group in the tables | Rails (subsystem) | Notes |
|---|---|---|
| **Total** | `VSYS_ALL` (Battery) | A whole-phone rail. Summing all rails, as the 8 Pro parser did, would double-count it. Totals here are `VSYS_ALL` alone, so they are not comparable with the 12-09 totals. |
| Display | `VSYS_DISPLAY` (Display) | One rail. The 8 Pro needed three. |
| CPU | `S13M_VDD_CPU0` (LITTLE), `S3M_VDD_CPU1` (MID), `S2M_VDD_CPU2` (BIG), `S5M_VDD_DSU` + `S11M_VDD_DSU_M` (DSU) | The DSU (cluster interconnect) is counted with the CPU. |
| GPU | `S2S_VDD_GPU` (GPU) | |
| Mem | `S4S_VDD2H_MEM` + `S5S_VDDQ_MEM` (DDR) | There is no MIF rail. |
| GMC | `S8S_VDD_GMC` (GMC) | Not identified. It tracks CPU/mem load (22 → 66 mW idle → typing), so it's reported on its own rather than guessed into a group. |
| LDO | `S6M_LLDO1`, `S8M_LLDO2`, `S7S_MLDO`, `S6S_LLDO2`, `S3S_LLDO1` (LDO) | On the 8 Pro, `S6M_LLDO1` was a display rail. Here the LDO group rises with typing (204 → 251 mW) and barely moves with the keyboard hidden (−4 mW). It is not mapped to display. |
| Radio | `VSYS_WLAN_BT_MMWAVE`, `VSYS_MODEM_G1/G2`, `VSYS_RFFE` (Cellular) | |

Other rails (AOSS, AMB, MIX, INFRA, multimedia, UFS, camera, speaker, TPU, AURORA) aren't in a
group. They are inside `VSYS_ALL`, and the per-run `rails.json` has them all.

**Baseline sanity check.** Another session had been sending modem queries (AT commands) just
before. It reported the radio state as it had found it, and nothing of it was left running
(no modem tool in `ps`; `/data/local/tmp` holds only old Wi-Fi UI dumps). The radio group read
76–88 mW in every run, with the modem rails at ~18 mW, and the idle total was steady at 963–976 mW.
Mobile data was on and airplane mode off, as found; neither was touched.

## Results

### Build A (installed 2.0.0, versionCode 200002): per run

| Run | s | Total mW | Display | CPU rails | GPU | Mem | GMC | LDO | Radio | CK CPU s | PSS MB | Graphics MB | Frames (janky) |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| A idle-shown 1 | 90 | 963 | 422 | 43 | 0.3 | 10 | 22 | 203 | 76 | 0.00 | 119 | 18 | 0 (0) |
| A idle-shown 2 | 90 | 976 | 422 | 46 | 0.4 | 10 | 22 | 205 | 76 | 0.01 | 121 | 18 | 0 (0) |
| A idle-shown 3 | 90 | 973 | 422 | 42 | 0.4 | 10 | 22 | 205 | 76 | 0.01 | 121 | 18 | 0 (0) |
| A typing 1 | 90 | 1474 | 452 | 215 | 8.5 | 30 | 66 | 251 | 80 | 29.70 | 170 | 54 | 3126 (18) |
| A typing 2 | 90 | 1485 | 452 | 225 | 8.5 | 30 | 66 | 251 | 88 | 29.78 | 170 | 54 | 3111 (21) |
| A typing 3 | 90 | 1490 | 453 | 221 | 8.6 | 30 | 65 | 252 | 84 | 29.64 | 175 | 54 | 3111 (13) |
| A hidden 1 | 90 | 872 | 382 | 27 | 0.0 | 7 | 15 | 193 | 77 | 0.00 | 115 | 13 | 0 (0) |
| A hidden 2 | 90 | 954 | 382 | 46 | 0.0 | 10 | 21 | 207 | 84 | 0.02 | 116 | 13 | 0 (0) |
| A hidden 3 | 90 | 908 | 384 | 37 | 0.0 | 9 | 19 | 198 | 77 | 0.02 | 116 | 13 | 0 (0) |

### Build A: mean ± half-range (n = 3)

| Case | Total mW | Display | CPU rails | GPU | Mem | GMC | LDO | Radio | CK CPU s | PSS MB | Graphics MB | Frames (janky) |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| keyboard shown, idle | 971 ± 6 | 422.1 ± 0.1 | 43 ± 2 | 0.4 | 10.1 ± 0.1 | 21.9 ± 0.3 | 204 ± 1 | 76 ± 1 | 0.01 | 120 ± 1 | 18 | 0 |
| typing | 1483 ± 8 | 452.4 ± 0.3 | 220 ± 5 | 8.5 | 30.0 ± 0.1 | 65.6 ± 0.4 | 251 ± 1 | 84 ± 4 | 29.7 ± 0.1 | 172 ± 3 | 54 | 3116 ± 8 (17 ± 4) |
| keyboard hidden | 912 ± 41 | 382.8 ± 0.7 | 37 ± 9 | 0.0 | 8.9 ± 1.5 | 18 ± 3 | 200 ± 7 | 79 ± 3 | 0.01 | 116 ± 1 | 13 | 0 |

### Build B (v2.0.0-rc.3)

Not measured: the phone's adb shell broke before the pre-release was published (see Status).
Once `adb shell` works again, the run is ready to start:

1. Check the phone out.
2. Repeat one A idle-shown and one hidden run to catch drift over the gap.
3. `adb install -r` the rc.3 arm64 APK, after checking its signer matches A's.
4. Run `scripts/series.sh B 3`.
5. Run a closing hidden-idle baseline.

## What A shows

- **The keyboard's own cost is small and stable.**
  - Showing it idle: +59 mW total over hidden, of which display +39 (the keyboard's pixels at
    brightness 100) and CPU +7. CleverKeys itself used 0.01 s of CPU in 90 s and drew no frames.
  - Typing: +512 mW over idle-shown:
    - CPU rails +177, GMC +44, LDO +47, display +30, mem +20, GPU +8;
    - the rest is spread over unmapped rails.
- **CleverKeys CPU while typing: 29.7 s per 90 s** (0.33 of a core), repeatable to ±0.1 s. The
  Pixel 8 Pro paid 51 s for a similar 90 s, though its script ran ~5 passes against 6 here. That
  makes this phone ~2× more efficient per pass, from a newer SoC and no hardened_malloc. One
  phone each, so this is not a controlled comparison.
- **Memory:** 120 MB PSS shown idle, 172 MB after typing; Graphics 18 → 54 MB, and still 54 MB after the
  third typing run (~130 swipes in all). That fits the 12-09 swipe-trail fix (the 8 Pro reached
  ~290 MB before it), but nobody checked whether this APK contains it.
- **Frames:** ~3,116 per 90 s typing (~35 fps of keyboard redraws), 13–21 janky (0.6 %).
- **Noise:** typing totals agree within ±8 mW (0.5 %) and CK CPU within ±0.1 s. The hidden-idle
  total swings ±41 mW, all in the CPU, GMC and LDO rails while CleverKeys used 0.0 s, i.e. other
  processes. A B-vs-A difference in typing smaller than ~20 mW total, or ~10 mW on the CPU rails,
  would be within this session's run-to-run spread.

## Limits

- One phone, one session.
- B is still to run, and its comparison will be across a time gap (A then B, not interleaved),
  with a drift check.
- The display share depends on what's on screen; the page and keyboard were the same in every
  run.
- The synthetic swipes are straight lines through key centres. They say nothing about accuracy.
- Totals are `VSYS_ALL`, the whole phone including Chrome and the radios, so they can't be
  compared with the 12-09 totals, which summed all rails.
- No latency was measured: both builds are quiet builds.
- Traces (~80 KB each) stay on the host in `~/claudetmp/power11/runs/<run>/`. This directory keeps
  each run's `rails.json`, `summary.json`, `meminfo.txt`, `gfxinfo.txt` and `pre.txt` (conditions).

## Phone hygiene

- The phone was checked out and in through `/sdcard/agent-sharing.md` (STATUS line and log rows).
- Settings read back identical to the values recorded first:
  - default IME `tribixbite.cleverkeys/.CleverKeysService` and the enabled IMEs;
  - `accelerometer_rotation` 1, `user_rotation` 0;
  - `stay_on_while_plugged_in` 15;
  - brightness manual 4;
  - `screen_off_timeout` 300000;
  - `verifier_verify_adb_installs` 0.
- Both Chrome tabs this session opened were closed; one was opened by mistake.
- The Settings task that was in front (#2416) was brought back.
- Nothing radio-related was touched.
