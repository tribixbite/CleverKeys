# Keyboard bench of the published 2.0.0 (2027-01-01)

Why: the README's table said "SwiftKey on two of them", carried an asterisk on slang, and its CleverKeys numbers came
from a build before 2.0.0. Method, sets and scoring: [2026-12-21](2026-12-21-keyboard-bench.md). Plans were fixed
before any result (`plan-*.txt`).

## What ran

| Phone | What |
|---|---|
| Rooted Saga (Android 13) | every README set on all five keyboards; SwiftKey, FUTO and HeliBoard newly installed, removed afterwards |
| Saga, Pixel 8 Pro | CleverKeys on every set; all five keyboards on the second slang list |
| Note10+ | the same, shown apart: its SwiftKey is the owner's personalised copy and was not wiped |

CleverKeys is the published 2.0.0 (arm64 sha256 `de76fed1…4a8c`). The other four have the versions of 2026-12-21, except
that the rooted Saga has Gboard 18.8.4 as release 176125094, not beta 176125102. For the sets not repeated on the Saga and the Pixel,
their results of 2026-12-21 are used.

## Results: two Sagas and the Pixel 8 Pro

Exact items, then per phone (Saga, Pixel, rooted Saga). `synth` = generated swipe with natural timing, `synthflat` =
the same at an even speed, `replay` = people's own swipes, `replayslow2` = those at half speed.

| Set | cleverkeys | gboard | swiftkey | futo | heliboard |
|---|---|---|---|---|---|
| typos tap | 85.0 % (102/120: 34 34 34) | 48.3 % (58/120: 16 22 20) | 66.7 % (80/120: 26 26 28) | 52.5 % (63/120: 21 21 21) | 80.0 % (96/120: 32 32 32) |
| contractions tap | 87.5 % (105/120: 35 35 35) | 94.2 % (113/120: 38 37 38) | 97.5 % (117/120: 39 39 39) | 92.5 % (111/120: 37 37 37) | 92.5 % (111/120: 37 37 37) |
| contractions synth | 80.0 % (96/120: 32 32 32) | 89.2 % (107/120: 37 36 34) | 89.2 % (107/120: 36 35 36) | 84.2 % (101/120: 34 34 33) | 90.8 % (109/120: 36 36 37) |
| contractions synthflat | 71.2 % (57/80: 29 28 0, not on every phone) | 91.2 % (73/80: 36 37 0, not on every phone) | 88.8 % (71/80: 35 36 0, not on every phone) | 73.8 % (59/80: 30 29 0, not on every phone) | 86.2 % (69/80: 33 36 0, not on every phone) |
| contractions replay | 64.1 % (25/39: 8 9 8) | 92.3 % (36/39: 12 12 12) | 92.3 % (36/39: 12 12 12) | 74.4 % (29/39: 10 9 10) | 84.6 % (33/39: 11 11 11) |
| jargon2 tap | 100.0 % (90/90: 30 30 30) | 91.1 % (82/90: 25 28 29) | 92.2 % (83/90: 28 27 28) | 94.4 % (85/90: 28 28 29) | 93.3 % (84/90: 28 28 28) |
| jargon2 synth | 83.3 % (75/90: 25 25 25) | 66.7 % (60/90: 21 19 20) | 60.0 % (54/90: 18 18 18) | 61.1 % (55/90: 18 19 18) | 60.0 % (54/90: 19 19 16) |
| jargon2 synthflat | 62.2 % (56/90: 18 19 19) | 67.8 % (61/90: 21 20 20) | 58.9 % (53/90: 18 17 18) | 48.9 % (44/90: 15 15 14) | 62.2 % (56/90: 18 19 19) |
| sentences tap | 100.0 % (90/90: 30 30 30) | 100.0 % (90/90: 30 30 30) | 100.0 % (90/90: 30 30 30) | 98.9 % (89/90: 29 30 30) | 100.0 % (90/90: 30 30 30) |
| sentences synth | 96.7 % (87/90: 29 29 29) | 98.9 % (89/90: 30 30 29) | 94.4 % (85/90: 29 29 27) | 100.0 % (90/90: 30 30 30) | 95.6 % (86/90: 30 30 26) |
| sentences synthflat | 83.3 % (75/90: 24 25 26) | 98.9 % (89/90: 30 30 29) | 92.2 % (83/90: 27 29 27) | 85.6 % (77/90: 27 24 26) | 94.4 % (85/90: 30 30 25) |
| sentences replay | 77.8 % (70/90: 23 23 24) | 73.3 % (66/90: 22 23 21) | 63.3 % (57/90: 20 20 17) | 77.8 % (70/90: 24 24 22) | 60.0 % (54/90: 21 21 12) |
| sentences replayslow2 | 78.9 % (71/90: 24 24 23) | 38.9 % (35/90: 11 11 13) | 33.3 % (30/90: 12 13 5) | 57.8 % (52/90: 16 18 18) | 38.9 % (35/90: 13 15 7) |
| short replay | 97.5 % (117/120: 39 39 39) | 93.3 % (112/120: 37 38 37) | 90.0 % (108/120: 36 36 36) | 95.0 % (114/120: 38 38 38) | 86.7 % (104/120: 35 35 34) |
| long replay | 90.0 % (108/120: 36 36 36) | 94.2 % (113/120: 37 38 38) | 75.0 % (90/120: 30 30 30) | 90.0 % (108/120: 36 36 36) | 85.8 % (103/120: 34 35 34) |
| opens, cold | 102 ms (15) | 161 ms (15) | 194 ms (15) | 149 ms (15) | 173 ms (15) |
| opens, warm | 54 ms (15) | 84 ms (15) | 67 ms (15) | 87 ms (15) | 79 ms (15) |

`contractions synthflat` did not run on the rooted Saga: its 80 items are from two phones. Recompute: `python3 -I 2027-01-01-keyboard-bench-v200-data/tables.py`.

- CleverKeys leads on typos, slang (tapped, and swiped with natural timing), half-speed swipes and opening; level with FUTO on everyday sentences swiped.
- **All four others are ahead on contractions**, tapped and swiped. The README did not mention the tapped ones before.
- Gboard is ahead on slang swiped at an even speed, and CleverKeys is last on everyday sentences swiped that way.
- Against the December build `fb04cfda1`, 2.0.0 lost a little on everyday sentences at an even speed: Note10+ 27 → 25,
  Saga 26 → 24, Pixel 26 → 25 of 30. Cause not looked into.

## The first slang list was not fair to CleverKeys

In December Gboard swiped 26-27 and SwiftKey 26-28 of its 30 sentences. On fresh copies they get 11 and 13. Swiped once more
after the list had been typed by tap:

| First slang list, swiped, fresh phone | cleverkeys | gboard | swiftkey | futo | heliboard |
|---|---|---|---|---|---|
| before it was ever typed | 20/30 | 11/30 | 13/30 | 7/30 | 7/30 |
| after typing it once by tap | 19/30 | 19/30 | 26/30 | 15/30 | 8/30 |

So Gboard, SwiftKey and FUTO had learned the words from earlier runs of the same sentences. Learning is a real advantage in daily use, but
the table compared keyboards that had seen the list with one that did not pick it up from typing alone. CleverKeys' own 20 is not blind either: the list
prompted some of its added words. The README now uses the second list: no dictionary change used it, and the other four had not typed it before.

CleverKeys in this check: **Learn From My Typing** was on (the phone upgraded from 1.x; new installs have it off). Nobody tapped any bar offer, in any
app. "Add to dictionary?" could not have helped here: every word of this list is already in CleverKeys' dictionary. It missed
words it knows (`repo → rep`, `tbh → The`, `yeet → Yet`). Not tested: picking the right word in the bar after a wrong swipe and
accepting "Prefer … when swiping?", which is how CleverKeys takes a correction. In the second list only `venusaur` and `venmoed` are not in the dictionary;
they were swiped before they were ever tapped, so no offer to add them had come up on the rooted Saga. All keyboards got the
same treatment. On the Saga and the Pixel, CleverKeys ran with the owner's own settings, not reset to defaults.

What this leaves open: the other sets also repeat their sentences, so the December results of the learning keyboards may be somewhat
high. On everyday sentences the fresh SwiftKey and HeliBoard did worse than in December (17 against 20, 12 against 21 of 30), Gboard and
FUTO about the same. HeliBoard barely moved on the slang list, so learning may not explain its gap; not looked into.

## German, French, Colemak

CleverKeys 2.0.0 on the rooted Saga only; the others are the 2026-12-22 results (Pixel / Saga,
[report](2026-12-22-keyboard-bench-languages.md)), not repeated because their versions did not change.

| Exact | CleverKeys, December | **2.0.0** | Gboard | SwiftKey | FUTO | HeliBoard |
|---|---|---|---|---|---|---|
| German typos /20 | 17 / 17 | **17** | 17 / 16 | 17 / 17 | 18 / 18 | 18 / 18 |
| German sentences tapped /15 | 15 / 15 | **15** | 15 / 15 | 14 / 14 | 13 / 13 | 13 / 13 |
| German sentences swiped /15 | 9 / 8 | **13** | 14 / 12 | 12 / 13 | 6 / 5 | 13 / 11 |
| German words, people's swipes /30 | 19 / 19 | **19** | 25 / 25 | 24 / 23 | 22 / 22 | 23 / 24 |
| French typos /20 | 20 / 20 | **20** | 18 / 17 | 20 / 20 | 20 / 20 | 20 / 20 |
| French sentences tapped /15 | 10 / 10 | **12** | 15 / 15 | 15 / 15 | 14 / 14 | 14 / 14 |
| French sentences swiped /15 | 11 / 11 | **11** | 15 / 15 | 12 / 12 | 11 / 11 | 14 / 14 |
| French words, people's swipes /30 | 19 / 20 | **19** | 20 / 21 | 20 / 20 | 22 / 23 | 25 / 25 |
| Colemak typos /20 | 17 / 17 | **17** | 13 / 9 | 14 / 11 | 16 / 16 | 16 / 16 |
| Colemak sentences swiped /15 | 3 / 4 | **2** | 15 / 15 | 14 / 13 | 12 / 12 | 15 / 14 |

- German sentence swipes improved, most likely from ranking by the previous word (`6190d9709`); level with Gboard there now.
- French tapping still misses `près → pres`, `J'aime → Jaime`, `clé → le`.
- Colemak: `the → tn` is in 9 of the 13 missed sentences. Generated strokes only; part of it is the bench's own strokes (see the December report).

## Dictation

Not measured again. The README's SwiftKey cell now includes the Note10+ of 2026-12-21 (68 of 353 words wrong; signed out, and Google does
the recognising, so the owner's learned words play no part): (222 + 151 + 68) / 1,059 = 41.6 %. Those three phones are the Note10+, the Saga and the Pixel 8 Pro.

## Limits

- 30 or 40 items per set, the same on each phone: not independent, a few points mean nothing.
- A Wi-Fi dropout at 03:40 stopped all runs; interrupted sets were run again whole.
