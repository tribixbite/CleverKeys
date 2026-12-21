---
name: language-model-and-swipe-evals
description: "Use for the CleverKeys static next-word LM (build_static_lm.py, *.cklm, ship gates) and short-word CTC or swipe-ranking experiments: what counts as evidence before a change ships."
---

# Language Model and Swipe Eval Skill

Use this skill for the static next-word LM (`build_static_lm.py`, `*.cklm`, pre-registered
ship gates) and for short-word CTC / swipe-ranking experiments: what counts as evidence and
which rules a change must clear before it ships.

<!-- moved verbatim from CLAUDE.md on 2026-11-14 -->
### Static LM language guard (2026-09-27)
- `build_static_lm.py --lang` accepts only languages with a `LangConfig` in `CONFIGS` (en es de fr it pt sv). A config is NOT a ship decision: each language ships only if it passes ITS OWN pre-registered S1 gate (maintainer rule, 2026-09-29). Shipped: en, de, fr, it (`4775300e`) and, after a pre-registered retry with new corpora, pt and sv (`807c56bd`; `src/main/assets/lm/{en,de,fr,it,pt,sv}.cklm` at HEAD); es failed twice (+4.96 vs +5) — do not retry without a new stated reason (`docs/eval/2026-09-29-static-lm-multilingual.md`). Build candidates with `--out-dir` outside `src/main/assets/lm` and evaluate with `STATIC_LM_MODEL_DIR=<dir>`, so no unevaluated model is ever packaged from the shared tree; a shipped language also needs its `scripts/data/tatoeba-contributors-<lang>.txt` (or Tatoeba weight 0) and a NOTICE line naming its Leipzig corpus — `StaticLmAssetDriftTest` enforces both. The `en` config keeps `nfc=False`/`exclude_eval_overlap=False` only to stay byte-identical — verify `en.cklm` sha256 after any builder change.
- **Rebuilding a shipped model (it.cklm, 2026-11-18, todo 35).** The builder is deterministic: first reproduce the shipped file byte-for-byte from its original inputs (`git show <ship-commit>:` the contraction files into a scratch copy of the repo layout — `REPO` is the script's parent dir — and `--out-dir`/`--eval-dir`/`--contributors` in scratch), THEN write the gate, then build the candidate. Corpora are on the dev box in `~/.cache/cleverkeys-corpora` (`--offline`; ~3 min for it); no RTX needed. The model's vocabulary is lexicon ∪ the contraction display forms OF THE DAY it was built, so a contraction-table fix can leave a model naming a spelling the table no longer has (`l'attivita`) — `StaticLmAssetDriftTest` then forces the generator to keep it. Fix chosen: rebuild from the current tables (not an alias at load), gate and result in the Italian `LangConfig` comment. Compare tap evals with `STATIC_LM_MODEL_DIR=<dir>` runs of the old and new model under the same alias tables. The lexicon's own accent misspellings (`perche`, `piu`, `citta`, `pò`, `perchè`; 78 words) were dropped 2026-11-19 through `scripts/dictionaries/it/it_blocklist.txt` and it.cklm rebuilt again under a new pre-registered gate (same Italian `LangConfig` comment; `docs/eval/2026-11-19-italian-accent-spellings.md`). A lexicon change moves the tap eval too (it reads `<lang>_enhanced.bin`), so gate end to end (new lexicon + new model vs the shipped pair) AND by attribution (both models under the new lexicon via `STATIC_LM_MODEL_DIR`). `StaticLmTapEvalTest` skips in milliseconds without `-PgeoFull=true` — an `OK (1 test)` in 17 s measured nothing. Very frequent lexicon words (it `e`/`è`/`a`/`o`/`i`, 2026-11-19 parked attempt) as continuations push every weight over the 512 KiB cap. Classifier and contraction generator feed each other (contraction keys are classifier evidence): rerun all three generators until nothing changes before building a model.
- The model names contractions by DISPLAY form (`don't`, `c'est`) while tap candidates are apostrophe-free keys: every lookup must go through a model built with `withReplaceAliases(<REPLACE bucket>)` (BigramModel does this at load; tests use `StaticLmLanguageData.replaceAliases`). A raw `StaticContextLm.parse` scores `dont` by backoff — the 2026-09-29 bug.

<!-- moved verbatim from CLAUDE.md on 2026-11-14 -->
- **Short-word CTC experiments (2026-10-05):** wet/wt have identical collinear geometric templates, so endpoint/path-only penalties cannot resolve them. Equal-duration letter timing fits the canonical generator by construction; synthetic 19/19 plus one human trace is not shipping evidence. Validate on separate human writers/sessions before changing shared ranking/model behavior.

<!-- moved verbatim from CLAUDE.md on 2026-11-14 -->
- **Human screen of synthetic ranking fixes (2026-10-05):** frozen geometry/timing weights reduced 93/100 correct to 83/100 and 61/100 on 100 real traces (92 words); reject both despite synthetic success. Keep distinct trace/word counts and do not retune against the screening set. Evidence in the October 5 roadmap and ignored probe logs.

<!-- moved verbatim from CLAUDE.md on 2026-11-14 -->
- **Short-word root cause, re-measured (2026-10-07):** `ad`→`as`/`wet`→`we` is the encoder's learned word prior at the trace END (last frame reads a stroke ending on `d`/`t` as an overshooting `as`/`we`; training has `we` 562× vs `wet` 4×) plus no emission for collinear pass-through letters. λ 4 is the dev optimum and endpoint rescoring is neutral on 4,000 held-out traces. Separately, the app featurizes the recognizer's SMOOTHED path with dwell samples dropped: raw input is +0.37 pt held-out top-1 (p 0.029). `docs/eval/2026-10-07-short-word-ctc.md`, `scripts/short_word_ctc_eval.py`.

## Corpus searches for contractions (2026-11-25)

FUTO (`futo-org/swipe.futo.org`) writes contractions WITHOUT the apostrophe (`theyre`, `Youre`, `Ive`). An
exact, case-sensitive, apostrophe-only filter returned 0 and was reported as "no corpus"; the HF
`/search` endpoint (case-insensitive) found 73 youre / 42 theyre / 61 ive / 214 dont across swipe-1/2/3.
Search case-insensitively and in every spelling before saying a corpus lacks a word.

- **`short_word_ctc_eval.py dump` rows: top-1 is `c[0][0]` (the beam), NOT `g`** (2026-11-25). `g` is the
  greedy CTC string; scoring on it made the base, shipped and candidate arms of the English
  contraction gate look identical. The harness reads `en_enhanced.json` relative to its own copy, so
  an arm is a copied tree with an edited lexicon.

## Continuous-swipe phrases end to end (2026-11-29)

`ContinuousSwipeTransitReplayTest` draws a whole phrase gesture (word → transit → 280 ms dwell
→ transit → next word) on `latn_qwerty_us` + bottom row (1000×500 px), feeds the REAL
`ContinuousSwipe` segmenter as `Keyboard2View` does, then decodes each segment with
`CtcReplayEngine` (letter-box normalized) and the geometric engine (raw px). Hold each engine to
its own no-transit control: straight-line synthetic `hello` decodes `help` on both even without
transit. A trace that jumps to the spacebar has no transit to trim; draw transits at the word's
own speed or the trim is not exercised.
