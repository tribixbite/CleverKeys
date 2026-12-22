# Where the voice words were lost (2026-12-21)

Generated from the committed voice results and raw logs by `scripts/kb-bench/analysis/startend.py`
and `scripts/kb-bench/analysis/swiftrec.py`. Regenerate from the repository root:

```sh
{ for a in "pixel gboard" "pixel swiftkey" "p11 swiftkey"; do echo "## $a"; python3 -I scripts/kb-bench/analysis/startend.py $a; done
  echo "## pixel swiftkey: recogniser events (.rec.log), seconds after PLAY_START"
  python3 -I scripts/kb-bench/analysis/swiftrec.py; }
```

The raw logs (`*/raw/`) are in `raw.tar.xz`; unpack it in this folder first.

## pixel gboard
| clip | errors | lost at start | lost at end | other errors | first text − PLAY_START (s) | last text − PLAY_END (s) | recogniser log |
|---|---|---|---|---|---|---|---|
| 0 00-1320-122617-0000.wav | 0/19 | 0 | 0 | 0 | +1.6 | +0.4 | no .rec.log |
| 1 01-6930-75918-0004.wav | 5/31 | 0 | 5 | 0 | +1.5 | +10.5 | no .rec.log |
| 2 02-6930-81414-0004.wav | 1/28 | 0 | 0 | 1 | +1.4 | +0.5 | no .rec.log |
| 3 03-6930-76324-0011.wav | 26/27 | 24 | 2 | 0 | +1.4 | +2.4 | no .rec.log |
| 4 04-6930-75918-0009.wav | 22/24 | 7 | 15 | 0 | +1.1 | +6.3 | no .rec.log |
| 5 05-6930-81414-0013.wav | 1/24 | 0 | 0 | 1 | +1.1 | +0.5 | no .rec.log |
| 6 06-6930-76324-0021.wav | 21/21 | 21 | 0 | 0 | no text | - | no .rec.log |
| 7 07-6930-81414-0006.wav | 1/16 | 0 | 0 | 1 | +1.8 | +0.8 | no .rec.log |
| 8 08-6930-76324-0004.wav | 20/21 | 0 | 20 | 0 | +1.2 | +5.3 | no .rec.log |
| 9 09-6930-75918-0015.wav | 12/17 | 0 | 12 | 0 | +2.0 | +6.2 | no .rec.log |
| 10 s-6930-75918-0002.wav | 6/11 | 0 | 0 | 6 | +1.2 | +0.6 | no .rec.log |
| 11 s-6930-75918-0006.wav | 0/17 | 0 | 0 | 0 | +1.3 | +0.7 | no .rec.log |
| 12 s-6930-75918-0008.wav | 1/11 | 0 | 0 | 1 | +1.7 | +0.5 | no .rec.log |
| 13 s-6930-76324-0002.wav | 1/18 | 0 | 0 | 1 | +1.6 | +1.1 | no .rec.log |
| 14 s-6930-76324-0005.wav | 11/16 | 1 | 10 | 0 | +1.7 | +7.7 | no .rec.log |
| 15 s-6930-76324-0006.wav | 10/16 | 9 | 1 | 0 | +1.4 | +10.6 | no .rec.log |
| 16 s-6930-76324-0008.wav | 2/20 | 0 | 0 | 2 | +1.1 | +4.7 | no .rec.log |
| 17 s-6930-76324-0012.wav | 7/16 | 3 | 4 | 0 | +1.6 | +10.1 | no .rec.log |
| **total** | 147 | 65 | 69 | 13 | | | |
## pixel swiftkey
| clip | errors | lost at start | lost at end | other errors | first text − PLAY_START (s) | last text − PLAY_END (s) | recogniser log |
|---|---|---|---|---|---|---|---|
| 0 00-1320-122617-0000.wav | 8/19 | 8 | 0 | 0 | +2.6 | +0.6 | online; on-device finals 2 |
| 1 01-6930-75918-0004.wav | 7/31 | 0 | 7 | 0 | +2.5 | +9.9 | online (network error); on-device finals 2 |
| 2 02-6930-81414-0004.wav | 10/28 | 10 | 0 | 0 | +2.3 | +4.0 | online (network error); on-device finals 4 |
| 3 03-6930-76324-0011.wav | 4/27 | 0 | 2 | 2 | +2.8 | +1.8 | online (network error); on-device finals 2 |
| 4 04-6930-75918-0009.wav | 7/24 | 7 | 0 | 0 | +2.0 | +3.7 | online (network error); on-device finals 2 |
| 5 05-6930-81414-0013.wav | 1/24 | 0 | 0 | 1 | +1.8 | +0.7 | online (network error); on-device finals 2 |
| 6 06-6930-76324-0021.wav | 21/21 | 21 | 0 | 0 | no text | - | online (network error); on-device finals 4 |
| 7 07-6930-81414-0006.wav | 1/16 | 0 | 0 | 1 | +2.6 | +0.9 | online (network error); on-device finals 3 |
| 8 08-6930-76324-0004.wav | 21/21 | 21 | 0 | 0 | no text | - | online (network error); on-device finals 2 |
| 9 09-6930-75918-0015.wav | 14/17 | 0 | 14 | 0 | +2.8 | +0.8 | online (network error); on-device finals 2 |
| 10 s-6930-75918-0002.wav | 6/11 | 0 | 0 | 6 | +2.6 | +0.7 | online (network error); on-device finals 3 |
| 11 s-6930-75918-0006.wav | 0/17 | 0 | 0 | 0 | +2.3 | +0.9 | online (network error); on-device finals 3 |
| 12 s-6930-75918-0008.wav | 1/11 | 0 | 0 | 1 | +2.4 | +0.6 | online; on-device finals 2 |
| 13 s-6930-76324-0002.wav | 1/18 | 0 | 0 | 1 | +2.4 | +1.8 | online (network error); on-device finals 4 |
| 14 s-6930-76324-0005.wav | 16/16 | 16 | 0 | 0 | no text | - | online (network error); on-device finals 5 |
| 15 s-6930-76324-0006.wav | 10/16 | 0 | 9 | 1 | +2.8 | +1.0 | online (network error); on-device finals 2 |
| 16 s-6930-76324-0008.wav | 7/20 | 0 | 7 | 0 | +1.8 | +0.8 | online (network error); on-device finals 3 |
| 17 s-6930-76324-0012.wav | 16/16 | 16 | 0 | 0 | no text | - | online (network error); on-device finals 5 |
| **total** | 151 | 99 | 39 | 13 | | | |
## p11 swiftkey
| clip | errors | lost at start | lost at end | other errors | first text − PLAY_START (s) | last text − PLAY_END (s) | recogniser log |
|---|---|---|---|---|---|---|---|
| 0 00-1320-122617-0000.wav | 0/19 | 0 | 0 | 0 | +2.6 | +0.7 | no .rec.log |
| 1 01-6930-75918-0004.wav | 2/31 | 0 | 0 | 2 | +2.1 | +1.6 | no .rec.log |
| 2 02-6930-81414-0004.wav | 1/28 | 0 | 0 | 1 | +2.1 | +0.6 | no .rec.log |
| 3 03-6930-76324-0011.wav | 7/27 | 6 | 1 | 0 | +2.7 | +1.1 | no .rec.log |
| 4 04-6930-75918-0009.wav | 7/24 | 7 | 0 | 0 | +1.7 | +1.2 | no .rec.log |
| 5 05-6930-81414-0013.wav | 1/24 | 0 | 0 | 1 | +1.7 | +0.5 | no .rec.log |
| 6 06-6930-76324-0021.wav | 9/21 | 8 | 1 | 0 | +5.3 | +9.9 | no .rec.log |
| 7 07-6930-81414-0006.wav | 1/16 | 0 | 0 | 1 | +2.1 | +0.9 | no .rec.log |
| 8 08-6930-76324-0004.wav | 19/21 | 0 | 19 | 0 | +2.1 | +9.9 | no .rec.log |
| 9 09-6930-75918-0015.wav | 10/17 | 0 | 10 | 0 | +2.6 | +9.9 | no .rec.log |
| 10 s-6930-75918-0002.wav | 2/11 | 0 | 0 | 2 | +2.5 | +0.7 | no .rec.log |
| 11 s-6930-75918-0006.wav | 0/17 | 0 | 0 | 0 | +2.1 | +0.9 | no .rec.log |
| 12 s-6930-75918-0008.wav | 1/11 | 0 | 0 | 1 | +2.2 | +0.7 | no .rec.log |
| 13 s-6930-76324-0002.wav | 0/18 | 0 | 0 | 0 | +2.2 | +3.6 | no .rec.log |
| 14 s-6930-76324-0005.wav | 16/16 | 16 | 0 | 0 | no text | - | no .rec.log |
| 15 s-6930-76324-0006.wav | 10/16 | 9 | 1 | 0 | +2.2 | +0.9 | no .rec.log |
| 16 s-6930-76324-0008.wav | 0/20 | 0 | 0 | 0 | +1.7 | +1.5 | no .rec.log |
| 17 s-6930-76324-0012.wav | 16/16 | 16 | 0 | 0 | no text | - | no .rec.log |
| **total** | 102 | 62 | 32 | 8 | | | |

## pixel swiftkey: recogniser events (.rec.log), seconds after PLAY_START

| clip | errors | clip audio (s) | recogniser events, s after PLAY_START |
|---|---|---|---|
| 0 | 8/19 | 8.1 | start -3.2, online on -2.9, offline on -2.9, speech +0.7, speech +0.7, end-of-speech +8.7, end-of-speech +8.7, result +8.7 |
| 1 | 7/31 | 11.4 | start -3.4, online on -3.4, offline on -3.4, speech +1.2, speech +1.2, end-of-speech +12.1, end-of-speech +12.1 |
| 2 | 10/28 | 9.9 | start -3.3, online on -3.3, offline on -3.3, speech +1.2, speech +1.2, end-of-speech +10.6, end-of-speech +10.6, result +13.8, speech +17.5, speech +17.5, end-of-speech +18.2, end-of-speech +18.2, EMPTY result +18.2, result +18.2 |
| 3 | 4/27 | 9.6 | start -3.4, online on -3.4, offline on -3.4, speech -2.6, speech -2.6, end-of-speech -1.9, end-of-speech -1.9, EMPTY result -1.9, result -1.9, speech +0.9, speech +0.9, end-of-speech +10.5, end-of-speech +10.5, result +11.4 |
| 4 | 7/24 | 7.6 | start -3.2, online on -3.2, offline on -3.1, speech +0.8, speech +0.8, end-of-speech +8.3, end-of-speech +8.3, result +11.3 |
| 5 | 1/24 | 7.6 | start -3.3, online on -3.2, offline on -3.2, speech +1.1, speech +1.1, end-of-speech +8.3, end-of-speech +8.3, result +8.3 |
| 6 | 21/21 | 7.7 | start -3.3, online on -3.2, offline on -3.2, speech +1.1, speech +1.1, end-of-speech +8.4, end-of-speech +8.4, EMPTY result +8.4, result +8.4 |
| 7 | 1/16 | 7.2 | start -3.3, online on -3.2, offline on -3.2, speech +0.8, speech +0.8, end-of-speech +8.0, end-of-speech +8.0, result +8.0 |
| 8 | 21/21 | 6.5 | start -3.2, online on -3.2, offline on -3.2, speech +0.9, speech +0.9, end-of-speech +7.2, end-of-speech +7.2, EMPTY result +8.8, result +8.8 |
| 9 | 14/17 | 6.7 | start -3.3, online on -3.3, offline on -3.3, speech +1.2, speech +1.2, end-of-speech +7.5, end-of-speech +7.5, EMPTY result +7.5, result +7.5 |
| 10 | 6/11 | 5.4 | start -3.3, online on -3.2, offline on -3.2, speech +0.8, speech +0.8, end-of-speech +6.0, end-of-speech +6.0, result +6.0 |
| 11 | 0/17 | 6.2 | start -3.2, online on -3.2, offline on -3.2, speech +1.1, speech +1.1, end-of-speech +7.1, end-of-speech +7.1, EMPTY result +7.1, result +7.1 |
| 12 | 1/11 | 5.1 | start -3.3, online on -3.3, offline on -3.3, speech +0.7, speech +0.7, end-of-speech +5.7, end-of-speech +5.7, result +5.7 |
| 13 | 1/18 | 5.9 | start -3.3, online on -3.2, offline on -3.2, speech +0.7, speech +0.7, end-of-speech +7.0, end-of-speech +7.0, EMPTY result +7.8, result +7.8 |
| 14 | 16/16 | 5.4 | start -3.3, online on -3.2, offline on -3.2, speech +1.3, speech +1.3, end-of-speech +6.3, end-of-speech +6.3, EMPTY result +6.8, result +6.8 |
| 15 | 10/16 | 4.8 | start -3.4, online on -3.4, offline on -3.4, speech +0.9, speech +0.9, end-of-speech +5.7, end-of-speech +5.7, EMPTY result +6.5, result +6.5 |
| 16 | 7/20 | 5.5 | start -3.1, online on -3.1, offline on -3.1, speech +0.8, speech +0.8, end-of-speech +6.3, end-of-speech +6.3, EMPTY result +7.2, result +7.2 |
| 17 | 16/16 | 4.9 | start -3.2, online on -3.1, offline on -3.1, speech +0.8, speech +0.9, end-of-speech +5.8, end-of-speech +5.8, EMPTY result +5.8, result +5.8 |
