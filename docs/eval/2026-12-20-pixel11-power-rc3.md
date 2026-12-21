# Power, CPU and memory on the Pixel 11 Pro: installed release vs v2.0.0-rc.3 (2026-12-20)

Status: **measured. B (rc.3) is the same as A (2.0.0) within noise in every case.** In typing,
CleverKeys CPU was 29.3 s per 90 s for both builds, phone total +5 mW (spread ±27), frames equal.
One phone, one evening session after a reboot; details and limits below.

Method: `docs/eval/2026-12-09-graphene-pixel-latency-power-ram.md` (Pixel 8 Pro), replicated as
closely as this phone allows. The deviations are listed under Setup.

## Timeline

| When (UTC) | What |
|---|---|
| 13:40–14:30 | **A, morning session:** 9 runs on 2.0.0. |
| 14:30–23:26 | Phone checked in, waiting for rc.3. |
| ~16:41 | Another session rebooted the phone to fastboot. Afterwards its `adb shell` failed (`exec '/system/bin/sh' failed: Permission denied`). |
| ~22:20 | rc.3 published. The first rc.3 run (`50622936009`) had been cancelled before signing; the rebuild was run `50640378529`. |
| ~23:20 | The maintainer rebooted the phone (power button); the shell worked again. |
| 23:56–00:58 | **A2:** 4 rounds on 2.0.0 after that reboot (drift check and new baseline). Then rc.3 installed: one **Bv** round as installed, then **B**: 3 rounds compiled. Then one closing hidden run (**End**). |

**The reboot moved the display rail, so the morning A is not B's baseline.**

- Display was ~65 mW lower in every case after the reboot, at the same brightness setting and
  with the same page:
  - 354 vs 422 mW shown idle;
  - 390 vs 452 mW typing;
  - 319 vs 383 mW hidden.
- Frames per typing run and CleverKeys' CPU were unchanged.
- No refresh-rate or display setting is overridden (`display-state-postreboot.txt`). The morning
  phone was also still carrying the other session's temporary root, which the reboot removed.

The cause isn't known. B is therefore compared with A2, the post-reboot A runs; the morning A
is kept as its own table.

## Setup

- **Phone:** Pixel 11 Pro, stock Android 17 (API 37, CP4A.261205.008.B2), 1080x2410.
  - Portrait, rotation locked for the runs.
  - Adaptive-refresh panel, 120 Hz peak.
- **Conditions:**
  - Power: on AC the whole time.
    - Morning: battery 90 %, charge-limited.
    - Evening: battery 100 %. Status mostly 4 ("not charging"), with occasional 2 (trickle
      top-up) in both A2 and B runs (per-run column below).
    - The rails read normally either way; battery-level deltas mean nothing here.
  - Brightness: manual 100 for every run (the phone was at manual 4; restored both times).
  - Thermal status 0 before every run.
  - Battery temperature: 26.5–27.9 °C in the morning, 29.0–30.1 °C in the evening (it plateaued
    at 29 °C after 20 min of cooling).
  - Phone load average: 0.4–1.7.
- **Build A:** the installed release `tribixbite.cleverkeys`:
  - versionName 2.0.0, versionCode 200002, lastUpdateTime 2026-12-11 16:31:41;
  - base.apk SHA-256 `c364949c…59a263cb`;
  - signer SHA-256 `3c70de88…aedfb97e` (CN=CleverKeys, O=tribixbite).
  - Its dexopt state wasn't recorded before it was replaced. Nine days after install it was most
    likely `speed-profile` from background dexopt, but that's an assumption.
- **Build B:** `CleverKeys-v2.0.0-rc.3-arm64-v8a.apk` from the GitHub pre-release:
  - SHA-256 `03939cc8…1cd6e4a8`; same signer as A; versionName 2.0.0-rc.3, versionCode 200002;
  - `adb install -r` over A, data kept. **rc.3 stays installed** as the phone's release copy.
  - As installed it was `status=verify` (JIT only). **Bv** is one round in that state.
  - Then `cmd package compile -m speed-profile`, with the profile from the Bv round, which is what
    background dexopt would do. The process was restarted to load the compiled code
    (`am force-stop`, then `ime set` back to CleverKeys; read back). **B** is the three rounds
    after that.
- **Both builds are quiet builds**, so their logcat gives no latency; this round measures none.
- **Field:** a new Chrome tab holding one textarea plus "clear" and "blur" buttons
  (`scripts/openpage.sh`).
  - Chrome blanks a `data:` URL sent by intent. So the intent only opens the tab; the URL is
    typed into the omnibox and the *navigate* suggestion tapped.
  - Pressing Enter runs a Google search on the URL text; that happened once in the morning.
  - A LAN-served page asks for Chrome's local-network permission. That prompt was dismissed
    and the approach dropped.
  - Each session's tab was closed with Ctrl+W after checking its URL. The tab count went back
    to the 10 found.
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
    "clear" button, `mInputShown=false`. Order per round: shown, typing, hidden
    (`scripts/series.sh`).
- **Power:** Perfetto `android.power` rails, `collect_power_rails`, no root, 1 s polling.
- **CPU:** CleverKeys' utime + stime from `/proc/<pid>/stat` over the window. The pid was
  unchanged within each phase (A, A2, Bv, B), so no run straddles a restart.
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
| GMC | `S8S_VDD_GMC` (GMC) | Not identified. It tracks CPU/mem load (21 → 71 mW idle → typing), so it's reported on its own rather than guessed into a group. |
| LDO | `S6M_LLDO1`, `S8M_LLDO2`, `S7S_MLDO`, `S6S_LLDO2`, `S3S_LLDO1` (LDO) | On the 8 Pro, `S6M_LLDO1` was a display rail. Here the LDO group rises with typing (+50 mW) and barely moves with the keyboard hidden. It is not mapped to display. |
| Radio | `VSYS_WLAN_BT_MMWAVE`, `VSYS_MODEM_G1/G2`, `VSYS_RFFE` (Cellular) | |

Other rails (AOSS, AMB, MIX, INFRA, multimedia, UFS, camera, speaker, TPU, AURORA) aren't in a
group. They are inside `VSYS_ALL`, and the per-run `rails.json` has them all.

**Baseline sanity check.** Another session sent modem queries (AT commands) before the morning
runs. It reported the radio state as it had found it, and nothing of it was left running (no
modem tool in `ps`). The radio group read 76–95 mW in every run, with the modem rails at
~18 mW. Mobile data was on and airplane mode off, as found; neither was touched.

## Results

### B vs A2 (post-reboot): mean ± half-range, n = 3 each

A2 uses rounds 2–4. A2 round 1 was a post-boot warm-up: it ran 30 min after boot, with CPU rails
98 mW idle and 266 mW typing against 38–40 and 193–204 afterwards. It is listed below but left
out of the means.

| Case | Build | Total mW | Display | CPU rails | GPU | Mem | GMC | LDO | Radio | CK CPU s | PSS MB | Graphics MB | Frames (janky) |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| keyboard shown, idle | A2 | 907 ± 1 | 354.7 ± 0.5 | 39.4 ± 1.2 | 0.4 | 9.8 ± 0.1 | 20.9 ± 0.6 | 203 ± 1 | 81 ± 1 | 0.01 | 119 ± 1 | 18 | 0 |
| | B | 919 ± 20 | 354.7 ± 0.4 | 43.8 ± 5.0 | 0.4 | 10.3 ± 0.6 | 22.0 ± 1.3 | 206 ± 3 | 79 ± 3 | 0.02 | 120 ± 3 | 18 | 0 |
| | **B − A2** | **+12** | 0.0 | +4.4 | 0 | +0.5 | +1.1 | +3 | −1 | 0 | +1 | 0 | 0 |
| typing | A2 | 1421 ± 29 | 390.3 ± 0.1 | 199 ± 6 | 8.7 | 29.4 ± 0.6 | 71.2 ± 1.2 | 254 ± 4 | 92 ± 4 | 29.3 ± 0.3 | 166 ± 3 | 53 ± 2 | 3108 ± 5 (9 ± 3) |
| | B | 1427 ± 27 | 390.0 ± 0.2 | 208 ± 11 | 8.8 | 29.7 ± 1.0 | 71.5 ± 2.2 | 255 ± 3 | 87 ± 1 | 29.3 ± 0.1 | 172 ± 5 | 51 ± 2 | 3107 ± 9 (11 ± 2) |
| | **B − A2** | **+5** | −0.3 | +9 | +0.1 | +0.2 | +0.3 | +0.4 | −5 | **0.0** | +6 | −1 | −1 (+2) |
| keyboard hidden | A2 | 852 ± 31 | 318.7 ± 0.3 | 38 ± 14 | 0 | 9.1 ± 1.6 | 18 ± 4 | 197 ± 4 | 81 ± 1 | 0.01 | 115 | 13 | 0 |
| | B | 826 ± 2 | 318.7 ± 0.4 | 30 ± 1 | 0 | 8.0 | 15.7 ± 0.3 | 194 ± 1 | 80 ± 1 | 0.01 | 117 | 13 | 0 |
| | **B − A2** | **−27** | 0.0 | −9 | 0 | −1 | −3 | −3 | −1 | 0 | +2 | 0 | 0 |

**Noise floor and verdict.**

- Each delta is set against the larger of the two builds' half-ranges.
- **Typing:**
  - Total +5 mW against ±29 mW.
  - CPU rails +9 against ±11.
  - CleverKeys CPU 29.30 against 29.27 s (±0.3).
  - PSS +6 MB against ±5.
  - Frames and janky frames equal.
  - No difference is resolved.
- **Shown idle:** +12 mW total and +4 on the CPU rails, both carried by B's first round, B-idle-shown-1:
  945 mW, CPU rails 50, the first run after the process restart. B's other two rounds read
  906/905, the same as A2's 905–908.
- **Hidden:** −27 mW, carried by A2's round-4 outlier (890 mW, CPU rails 56) while CleverKeys used
  0.00 s. Other processes, not the keyboard.
- The closing hidden run (End, after B) read 826 mW, the same as B's hidden runs and A2's first
  three (828–838), so there was no drift across the evening.
- **Verdict: rc.3 costs the same as 2.0.0 within this session's noise.** A difference smaller than
  ~30 mW of total phone power, ~10 mW on the CPU rails or ~0.3 s of CleverKeys CPU per 90 s of
  typing would not be visible here.

**rc.3 as installed (Bv, JIT only, n = 1):** typing 1436 mW, CPU rails 213, CleverKeys 29.8 s,
PSS 176 MB, 3111 frames (12 janky). That is within the B range on every column except CK CPU,
+0.5 s, about 2 %. Shown idle 909 mW, hidden 835. Day-one users before background dexopt pay at
most about that.

### Per run, evening (A2, Bv, B, End)

| Run | Total mW | Display | CPU rails | GPU | Mem | GMC | LDO | Radio | CK CPU s | PSS MB | Graphics MB | Frames (janky) | Battery status / °C |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| A2-idle-shown-1 (warm-up) | 1057 | 354 | 98 | 0.5 | 15 | 32 | 223 | 93 | 0.01 | 113 | 17 | 0 (0) | 4 / 29.0 |
| A2-idle-shown-2 | 905 | 355 | 40 | 0.4 | 10 | 21 | 204 | 80 | 0.01 | 119 | 18 | 0 (0) | 2 / 29.5 |
| A2-idle-shown-3 | 907 | 354 | 38 | 0.3 | 10 | 20 | 203 | 82 | 0.01 | 120 | 18 | 0 (0) | 2 / 29.6 |
| A2-idle-shown-4 | 908 | 355 | 40 | 0.4 | 10 | 21 | 204 | 80 | 0.01 | 119 | 18 | 0 (0) | 2 / 29.6 |
| A2-typing-1 (warm-up) | 1527 | 389 | 266 | 8.7 | 32 | 77 | 258 | 88 | 30.77 | 169 | 54 | 2060 (9) | 4 / 29.3 |
| A2-typing-2 | 1400 | 390 | 193 | 8.7 | 29 | 70 | 251 | 87 | 29.68 | 164 | 54 | 3111 (12) | 4 / 29.5 |
| A2-typing-3 | 1407 | 390 | 200 | 8.7 | 29 | 71 | 251 | 95 | 29.01 | 165 | 50 | 3102 (8) | 4 / 29.7 |
| A2-typing-4 | 1458 | 390 | 204 | 8.7 | 30 | 73 | 260 | 93 | 29.13 | 169 | 54 | 3111 (7) | 4 / 29.5 |
| A2-hidden-1 (warm-up) | 838 | 319 | 31 | 0.0 | 8 | 17 | 197 | 88 | 0.02 | 114 | 13 | 0 (0) | 4 / 29.6 |
| A2-hidden-2 | 838 | 319 | 29 | 0.0 | 8 | 15 | 194 | 81 | 0.03 | 115 | 13 | 0 (0) | 4 / 29.8 |
| A2-hidden-3 | 828 | 319 | 30 | 0.0 | 8 | 16 | 195 | 82 | 0.01 | 114 | 13 | 0 (0) | 4 / 29.8 |
| A2-hidden-4 | 890 | 318 | 56 | 0.0 | 11 | 23 | 202 | 79 | 0.00 | 115 | 13 | 0 (0) | 4 / 29.8 |
| Bv-idle-shown-1 | 909 | 354 | 39 | 0.3 | 10 | 21 | 204 | 79 | 0.02 | 114 | 17 | 0 (0) | 4 / 29.7 |
| Bv-typing-1 | 1436 | 389 | 213 | 8.8 | 30 | 72 | 256 | 87 | 29.82 | 176 | 54 | 3111 (12) | 4 / 29.6 |
| Bv-hidden-1 | 835 | 319 | 32 | 0.0 | 8 | 16 | 196 | 83 | 0.00 | 115 | 13 | 0 (0) | 4 / 29.8 |
| B-idle-shown-1 | 945 | 355 | 50 | 0.4 | 11 | 24 | 210 | 82 | 0.02 | 116 | 17 | 0 (0) | 4 / 29.7 |
| B-idle-shown-2 | 906 | 354 | 40 | 0.4 | 10 | 21 | 204 | 80 | 0.01 | 122 | 18 | 0 (0) | 4 / 29.9 |
| B-idle-shown-3 | 905 | 355 | 40 | 0.4 | 10 | 21 | 204 | 76 | 0.02 | 122 | 18 | 0 (0) | 4 / 29.7 |
| B-typing-1 | 1398 | 390 | 198 | 8.8 | 29 | 70 | 251 | 87 | 29.39 | 167 | 50 | 3115 (10) | 2 / 29.7 |
| B-typing-2 | 1451 | 390 | 219 | 8.9 | 31 | 74 | 258 | 85 | 29.15 | 174 | 50 | 3108 (13) | 4 / 29.8 |
| B-typing-3 | 1431 | 390 | 208 | 8.8 | 29 | 71 | 255 | 87 | 29.36 | 176 | 54 | 3097 (10) | 2 / 29.6 |
| B-hidden-1 | 826 | 318 | 28 | 0.0 | 8 | 15 | 194 | 81 | 0.01 | 116 | 13 | 0 (0) | 4 / 30.1 |
| B-hidden-2 | 828 | 318 | 31 | 0.0 | 8 | 16 | 195 | 78 | 0.00 | 117 | 13 | 0 (0) | 4 / 30.0 |
| B-hidden-3 | 823 | 319 | 29 | 0.0 | 8 | 16 | 194 | 79 | 0.01 | 117 | 13 | 0 (0) | 4 / 29.8 |
| End-hidden-1 | 826 | 318 | 31 | 0.0 | 8 | 16 | 195 | 78 | 0.02 | 116 | 13 | 0 (0) | 2 / 29.6 |

A2-typing-1 also drew a third fewer frames (2060) than every other typing run (3097–3126). It was
the first typing in a process started at boot; it is not used.

### Morning A (2.0.0, before the reboot): per run and mean ± half-range

| Run | Total mW | Display | CPU rails | GPU | Mem | GMC | LDO | Radio | CK CPU s | PSS MB | Graphics MB | Frames (janky) |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| A idle-shown 1 | 963 | 422 | 43 | 0.3 | 10 | 22 | 203 | 76 | 0.00 | 119 | 18 | 0 (0) |
| A idle-shown 2 | 976 | 422 | 46 | 0.4 | 10 | 22 | 205 | 76 | 0.01 | 121 | 18 | 0 (0) |
| A idle-shown 3 | 973 | 422 | 42 | 0.4 | 10 | 22 | 205 | 76 | 0.01 | 121 | 18 | 0 (0) |
| A typing 1 | 1474 | 452 | 215 | 8.5 | 30 | 66 | 251 | 80 | 29.70 | 170 | 54 | 3126 (18) |
| A typing 2 | 1485 | 452 | 225 | 8.5 | 30 | 66 | 251 | 88 | 29.78 | 170 | 54 | 3111 (21) |
| A typing 3 | 1490 | 453 | 221 | 8.6 | 30 | 65 | 252 | 84 | 29.64 | 175 | 54 | 3111 (13) |
| A hidden 1 | 872 | 382 | 27 | 0.0 | 7 | 15 | 193 | 77 | 0.00 | 115 | 13 | 0 (0) |
| A hidden 2 | 954 | 382 | 46 | 0.0 | 10 | 21 | 207 | 84 | 0.02 | 116 | 13 | 0 (0) |
| A hidden 3 | 908 | 384 | 37 | 0.0 | 9 | 19 | 198 | 77 | 0.02 | 116 | 13 | 0 (0) |
| **mean, shown idle** | 971 ± 6 | 422.1 ± 0.1 | 43 ± 2 | 0.4 | 10.1 | 21.9 | 204 ± 1 | 76 ± 1 | 0.01 | 120 ± 1 | 18 | 0 |
| **mean, typing** | 1483 ± 8 | 452.4 ± 0.3 | 220 ± 5 | 8.5 | 30.0 | 65.6 | 251 ± 1 | 84 ± 4 | 29.7 ± 0.1 | 172 ± 3 | 54 | 3116 ± 8 (17 ± 4) |
| **mean, hidden** | 912 ± 41 | 382.8 ± 0.7 | 37 ± 9 | 0.0 | 8.9 | 18 ± 3 | 200 ± 7 | 79 ± 3 | 0.01 | 116 | 13 | 0 |

Morning A against A2, the same APK: CK CPU 29.7 vs 29.3 s, PSS 172 vs 166 MB, frames equal; the
display rail −62 to −65 mW in every case (see Timeline).

## What the runs show

- **The keyboard's own cost** (A2 means):
  - Shown and idle: +55 mW over hidden, or +74 without the hidden mean's 890 mW outlier. Of that,
    display is +36 (the keyboard's pixels at brightness 100) and the CPU rails +1 to +9. CleverKeys used 0.01 s of CPU in 90 s and drew no frames.
  - Typing: +514 mW over idle-shown:
    - CPU rails +160, display +36, LDO +51, GMC +50, mem +20, radio +11, GPU +8;
    - the rest is spread over unmapped rails.
- **CleverKeys CPU while typing: ~29.3 s per 90 s** (0.33 of a core), repeatable to ±0.3 s across
  builds and sessions. The Pixel 8 Pro paid 51 s for a similar 90 s, though its script ran ~4.7
  passes against 6 here: ~2.2× less CPU per pass on this phone. One phone each, different SoCs
  and allocators: not a controlled comparison.
- **Memory:** 119–120 MB PSS shown idle and 166–176 MB after typing, for both builds.
  - Graphics goes 18 → 50–54 MB. It didn't grow over three typing runs (~130 swipes) in either
    build, consistent with the 12-09 swipe-trail fix (the 8 Pro reached ~290 MB before it).
- **Frames:** ~3,108 per 90 s typing (~35 fps of keyboard redraws), 7–13 janky (0.3 %), the same
  for both builds.

## Limits

- One phone. A and B weren't interleaved: B replaced A, so the comparison is sequential.
  - A2 and B ran back to back in one evening, 20–60 min after a reboot.
  - The closing hidden run shows no drift.
  - The reboot itself moved the display rail by ~65 mW, so the morning A is not usable as B's
    baseline.
- A's dexopt state wasn't recorded, so A's compiled state is assumed, not known. B was
  compiled to speed-profile to match the likely state. The one JIT-only B round (Bv) is within
  2 % on CK CPU.
- **n = 3** per cell. A difference smaller than the half-ranges above can't be seen. A2's
  warm-up round was excluded for a measured reason (post-boot CPU), stated above.
- **Battery:** 100 % and charge-held, with occasional trickle top-ups (status 2) in both builds'
  runs. Battery 29–30 °C in the evening against 26.5–28 °C in the morning.
- **Display:** its share depends on what's on screen; the page and keyboard were the same in
  every run.
- **Synthetic input:** the swipes are straight lines through key centres. They say nothing about
  accuracy.
- **Totals** are `VSYS_ALL`, the whole phone including Chrome and the radios. They can't be
  compared with the 12-09 totals, which summed all rails.
- **No latency** was measured: both builds are quiet builds.
- **Traces** (~80 KB each) stay on the host in `~/claudetmp/power11/runs/<run>/`. This directory
  keeps each run's `rails.json`, `summary.json`, `meminfo.txt`, `gfxinfo.txt` and `pre.txt`
  (conditions), plus the settings read before and after each session.

## Phone hygiene

- The phone was checked out and in through `/sdcard/agent-sharing.md` (STATUS line and log rows),
  once per session.
- Settings read back identical to the values recorded first (`settings-before-*.txt` and
  `settings-after-*.txt`):
  - default IME `tribixbite.cleverkeys/.CleverKeysService` and the enabled IMEs;
  - `accelerometer_rotation` 1, `user_rotation` 0;
  - `stay_on_while_plugged_in` 15;
  - brightness manual 4;
  - `screen_off_timeout` 300000;
  - `verifier_verify_adb_installs` 0 (as found; no install was blocked).
- The app in front was restored each time: Settings task #2416 in the morning, the launcher in
  the evening.
- The only lasting changes are intended:
  - `tribixbite.cleverkeys` is now v2.0.0-rc.3, compiled speed-profile, data kept;
  - one `am force-stop` of CleverKeys, followed by `ime set` back.
- Nothing radio-related was touched.
