## Why CleverKeys missed these sentences

CleverKeys missed 12 of the 30 replayed sentences on the Note10+ and the Pixel, and 13 on the
Saga. The same 12 items failed on all three phones, with the same wrong word each time. The Saga
also lost a 13th (`tomorrow`). Every injected gesture of those items was replayed through the shipped decoders on
the JVM by `KbBenchMissDiagnosisTest` (pure tier: the real ONNX encoder and trie beam through
`CtcReplayEngine`, plus the geometric engine). The test reads the committed
`<phone>/misses/cleverkeys-replay-sentences-iNNN.inj`. The x positions of CleverKeys' letter
cells come from each phone's `geometry-cleverkeys.json`. The row edges come from the bench
screenshot `shots/kb-cleverkeys.png`, because the calibration's row centres are probe-hit medians
and sit up to 10 px off the drawn rows on the Pixel. The recognizer's sample filter is applied as
on the phone.

For each word the test also scores the target and the winner on the same emissions with only
those words in the trie (`forcedDecode`). The final score is
`ctc / len^0.9 + 0.25 · len + 4 · ln(count)`. That shows which term lost each word: the path
(CTC), the length bonus, or the lexicon count. Figures (path over CleverKeys' keys, all three
phones): `miss-diagnosis/<word>-iNN.png`. Machine-readable rows: `miss-diagnosis/diagnosis.json`.

The JVM top 1 is the phone's commit for every decoded miss but one. On the Saga, `report` and
`reporter` tie at 239 and 237. All three phones ran the same FUTO trace for each word, so the
start, end and path keys agree across phones. The only exception is one key on the Saga's `near`
path (`d` for `e`). CTC scores below are the Note10+'s. The Saga's and the Pixel's are within 40 of them, with the
same top 1 except the `report` tie.

Columns: Gb = Gboard, SK = SwiftKey (on the Note10+ this is the owner's signed-in, personalised
copy; "–" = its sentence did not align word for word), FU = FUTO, HB = HeliBoard. ΔCTC and Δfreq
are the target's score terms minus the winner's (negative = the term favoured the winner).

| Word → typed | Phones | Start / end key, path keys | CTC top 3 (of 1000) | Geometric top 3 | Gb / SK / FU / HB | Cause |
|---|---|---|---|---|---|---|
| `food` → `did` (items 3 and 25, same trace) | all 3 | d / d: d f g y u i o i u y f d | did 347, dod 214, food 163 | **food** 230, fod 123, dodd 123 | food / food / item 3 did, item 25 food / food | **Trace starts on a neighbour.** The DOWN is on `d`, 6 px (0.06 key) from the d/f edge. ΔCTC −0.80, Δfreq −0.20 (did 222, food 211). |
| `near` → `bear` | all 3 | b / t: b g f r e w a s e r t | bear 388, beat 262, near 123 | beat 144, breast 140, beast 111 | near / near / near / near | **Trace starts on a neighbour.** The DOWN is on `b`, 0.08 key from b's centre, and the UP lands on `t` at the r/t edge. ΔCTC −1.37. Frequency favours near (209 > bear 198, +0.22). |
| `try` → `yet` | all 3 | y / y: y t r e r t y | yet 386, try 114, tet 112 | teddy 175, tweety 160, terry 144 | try / Note get, others try / yet / try | **Trace starts on a neighbour.** The DOWN is on `y`, 0.22 key inside it, and the path y-t-r-e-r-t-y reads as yet. ΔCTC −1.20, Δfreq −0.02. |
| `us` → `is` | all 3 | i / s: i u y t f d s | is 765, us 163, id 29 | is 170, us 148, its 144 | us / Saga us, others – / us / us | **Trace starts on a neighbour.** The DOWN is on the u/i edge, inside `i`. ΔCTC −1.22, Δfreq −0.33 (is 243, us 224). |
| `eight` → `right` | all 3 | e / t: e r t y u i u y g h g t | right 568, eight 286, tight 48 | right 352, **eight** 171, rift 115 | eight / – / Note right, Saga and Pixel eight / eight | **Trace starts at the e/r edge (0.47 key from e's centre) + lexicon frequency.** ΔCTC −0.35, Δfreq −0.34 (right 222 > eight 204). Either term alone would still lose the word. |
| `everything` → `every` | all 3 | r / h: r f g f d r e r t y u y u h g t y g h | every 183, event 174, everyone 167 | **everything** 199, edgeworth 180, referring 136 (Pixel: everything 2nd) | Note through, others they're / Note evergreen, others everything / event / Note through, others everything | **Trace starts at the e/r edge and never reaches v, i or n.** The path dips only to the f/g row and turns back at u/h. CTC cannot read it: everything's ΔCTC is −1.50 even after its +1.25 length bonus. The geometric engine reads it. |
| `know if` → `only of`: `know` | all 3 | k / r: k j n m k l o i u y t r | only 392, one 246, know 95 | input 282, ivor 145, knot 127 | know / Saga and Pixel knot / only / know | **Trace ends on a neighbour.** The UP is on `r`, two keys short of `w`. ΔCTC −1.42. The frequencies are equal (225, 225). |
| `know if` → `only of`: `if` | all 3 | i / f: i u y t g f | of 644, if 274, off 51 | of 173, if 165, off 127 | if / Saga and Pixel off / of / if | **Trace starts at the i/o edge (0.43 key from i's centre) + lexicon frequency.** ΔCTC −0.57, Δfreq −0.28 (of 249 > if 232). |
| `noon` → `non` | all 3 | n / n: n j k o p o i k j n | non 429, noon 247, bon 92 | **noon** 125, noob 124, boon 106 | noon / noon / noon / noon | **Double-letter cue missing + lexicon frequency.** At `o` the path runs at its median speed and does not slow down. ΔCTC −0.36, Δfreq −0.44 (non 209 > noon 187). |
| `off` → `of` | all 3 | o / g: o i u h g f g | of 477, off 298, og 89 | ough 201, pfg 133, org 111 | off / Note of, others off / off / off | **Lexicon frequency** (of 249 > off 221, Δfreq −0.48, the larger term). The path slows at `f` (0.11 of its median speed) but gets no longer hold for the doubled letter, and the end runs on to `g`. ΔCTC −0.24. |
| `report` → `reporter` | all 3 (JVM: Saga report 239 vs reporter 237) | r / r: r e r y i o p o i u y t r e r | reporter 238, report 236, reported 109 | reporter 167, report 133, trooper 117 | report / Saga and Pixel report / reporter / report | **The end runs on.** After `t` the path goes on to r → e → r. `report` has the better CTC term (+0.11) and frequency (+0.38, 210 > 191). The 0.25-per-letter length bonus (−0.50) brings it to a tie (−0.007). |
| `address` → `area` | all 3 | a / a: a s d r e w s a | area 506, are 140, areas 93 | **address** 125, astra 123, area 113 (Pixel: astra and address tie at 124) | address / Saga address / area / address | **The end runs on.** The path returns from `s` to `a` and ends there. ΔCTC −2.73. |
| `tomorrow` → (nothing) | Saga only | t / w: t y u i o k m k o i u y t r t r t y u i o i u y t r e w | **tomorrow** 904, tomorrows 55, torture 9 (all 3 phones) | **tomorrow** 927–932 | tomorrow on every phone | **Not a decode miss.** The JVM decodes the Saga gesture as tomorrow. The Note10+ and the Pixel committed tomorrow 40–55 ms after the UP. On the Saga the host app logged no text change after the UP, in the 1.55 s before the item ended. The bench logs hold no IME log, so the cause is not determined. |

**`food`: the DOWN is on `d`, confirmed on all three phones.** The replayed trace starts at
x 374.0 on the Note10+ and the Saga, where the calibrated d/f edge is 380.5. On the Pixel it
starts at x 350.5 against an edge at 356.5. That is 6–6.5 px inside `d`, 0.06 of a key. In FUTO's
own frame the start is x 0.344 against a d/f boundary at 0.350. The pilot's 371 vs 386 came from
screenshot geometry and the pilot's mapping, before the replay y clamp. From there the path rises
to the top row and turns on `o` (furthest right at x 906.9, `o`'s centre 912.1, 48 px past the i/o
edge). It then comes back down and ends on `d`. For `did` the path would turn on `i`. For `food` it
would start on `f`, where this path starts at f's edge. A person who drew this path meant `food`,
with a start a few pixels short of `f`. Read literally, the path is d-o-d: the CTC greedy string is
`dod`, and `dod` has the best path score of the three (−0.55, against did −1.99 and food −5.36).
`did` wins on frequency (222 vs dod 172). The start on `d` is what costs `food` its path score.
FUTO's own keyboard typed `did` in sentence 3 and `food` in sentence 25 from the same trace, on all
three phones. Its sentence context changed the result; CleverKeys' swipe decoder has no context.
Gboard, SwiftKey and HeliBoard typed `food` both times.

**Causes, one per word (13 words, `food` counted once):**

| Cause | Words |
|---|---|
| Trace starts on a neighbour key, or at its edge | 7: food, near, try, us, eight, if, everything (eight and if also lose on frequency; everything also skips v, i, n) |
| The end runs on past the last key, or stops a neighbour short | 3: address, report (with a length-bonus tie), know |
| Lexicon frequency as the larger term, no doubled-letter cue | 2: off (of 249 > off 221), noon (non 209 > noon 187; no slow-down at `o`) |
| Not a decode miss (no commit logged on the Saga) | 1: tomorrow |
| Decoder fault (target supported by its emissions but lost by the beam) | 0 |

No sentence context: for each of the 12 decoded misses, a keyboard that rescores swipes with
sentence context typed the target on at least one phone. Gboard did on 11 of them, HeliBoard on all 12
(`everything` only on the Saga and the Pixel), and FUTO on 6. CleverKeys'
swipe decoder scores each word without context, so on these traces it reads the path as drawn.
The geometric engine, a template matcher without context, would have typed 4 of the 12: `food`,
`noon`, `address` (Note10+, Saga) and `everything` (Note10+, Saga).
