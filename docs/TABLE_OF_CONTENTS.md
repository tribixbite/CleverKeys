# CleverKeys Documentation - Table of Contents

**Last Updated**: 2026-12-27
Current feature guides and paired specs are maintained in `docs/wiki/`. Historical
review counts are not a current full-tree audit.

## 📋 Quick Navigation

### Essential Documents
- **Primary Instructions**: `CLAUDE.md` - Main development workflow and commands
- **Project Status**: `README.md` - Production status and overview
- **Release Record**: `docs/RELEASE_RECORD.md` - Append-only book of every published release-note
  claim, anchored to live code + pinning test; guarded by `ReleaseRecordDriftTest` (hash-pinned
  history, completeness forced from the fastlane changelog dir)
- **Current Tasks**: `memory/todo.md` - Active todo list
- **Feature Roadmap**: `docs/plans/2026-10-05-recommended-features-and-gaps.md`
- **Public Guides and Specs**: `docs/wiki/TABLE_OF_CONTENTS.md`
- **History**: `docs/history/session_log_dec_2025.md` - December 2025 work log (later work: `docs/history/todo-*.md` status files, `CHANGELOG.md`; closed task lists in `docs/history/task-lists/`; moved CLAUDE.md sections: `docs/history/claude-md-moved-sections.md`)

## 🗺️ Documentation Structure

### `/` Root Directory

#### Development Instructions
| File | Purpose | Status |
|------|---------|--------|
| `CLAUDE.md` | Main development guide | ✅ Active |
| `README.md` | Project overview | ✅ Active |
| `CONTRIBUTING.md` | Contribution guidelines | ✅ Active |

#### Build & Deployment
| File | Purpose | Status |
|------|---------|--------|
| `build-on-termux.sh` | Termux build script | ✅ Active |

#### Features & Issues
| File | Purpose | Status |
|------|---------|--------|
| `memory/todo.md` | **Active Task List** | ✅ Active |
| `docs/history/` | Historical logs and archives | 📚 Reference |

#### Model & Swipe Pipeline
| File | Purpose | Status |
|------|---------|--------|
| `docs/specs/ctc-swipe-engine.md` | CTC swipe engine spec | ✅ Active |
| `docs/specs/geometric-swipe-engine.md` | Geometric swipe engine spec | ✅ Active |
| `docs/history/neural-engine/` | The removed ONNX transformer engine (ADR-011) | 📚 Archived |
| `.claude/skills/ew-cli-testing/SKILL.md` | Pinned cloud testing workflow | ✅ Active |

#### Testing
| File | Purpose | Status |
|------|---------|--------|
| `docs/plans/v2.0.0-manual-test-checklist.md` | v2.0.0 manual test checklist (agents may edit it and run its items, `CLAUDE.md`) | ✅ Active |
| `docs/plans/2026-12-12-f2-north-subkey-plan.md` | F2 (north-subkey collision): gesture decision map, Min x Max / metric benchmark on 98,695 real swipes, figures (`assets/2026-12-12-f2/`), recommendation and flick recording protocol; no production change | 📋 Plan |
| `scripts/test-keyboard-automated.sh` | ADB testing script | ✅ Active |
| `docs/specs/testing-procedure.md` | Which test suite runs where and when (local, CI, GitHub emulators, emulator.wtf, phones), ew-cli frugality, pre-tag runs (2026-12-03) | ✅ Active |
| `docs/specs/testing-strategy.md` | Suite inventory and executed evidence (pure 4,537 / mock 3,170 / instrumented ~1,650 per API as of 2026-12-03) | ✅ Active |

### `/docs/specs/` Specifications
*Spec-driven development - All major systems documented*

| File | Purpose | Status |
|------|---------|--------|
| `README.md` | Master ToC for specs | ✅ Active |
| `SPEC_TEMPLATE.md` | Template for new specs | ✅ Active |
| `core-keyboard-system.md` | Core keyboard operations | ✅ Implemented |
| `suggestion-bar-content-pane.md` | Suggestion bar, emoji/clipboard content pane | ✅ Implemented |
| `gesture-system.md` | Gesture recognition | ✅ Implemented |
| `layout-system.md` | Layout & extra keys (incl. `numpad_height`, GH #90), per-layout language/theme bindings, modified-layout cache | ✅ Implemented |
| `foldable-keyboard-height.md` | Inner/outer-screen keyboard height on foldables | ✅ Implemented 2026-10-20 |
| `split-keyboard.md` | The keyboard in two halves on unfolded phones and tablets | ✅ Implemented 2026-12-30 |
| `scene-backdrops-and-power.md` | Scene backdrops (aurora, painted scenes): architecture, settings, every power/frame measurement, the cost model and estimates by scene / frame rate / path / brightness | ✅ Implemented 2026-11-12 |
| `settings-system.md` | Settings & preferences | ✅ Implemented |
| `settings-layout-integration.md` | Settings GUI mapping to the layout system | ✅ Implemented |
| `performance-optimization.md` | Performance targets and strategies; `CleanupHandler` (no monitoring system exists) | 📖 Reference |
| `testing-strategy.md` | Measured suites, full cloud evidence, and remaining manual coverage | ✅ Active |
| `ctc-swipe-engine.md` | CTC trie-beam swipe engine — the default `swipe_engine_mode`; bounded continuous gesture segments | ✅ Implemented |
| `ctc-architecture-and-multiscript-guide.md` | CTC graph contract, routing rule, multi-script recipe | 📖 Reference |
| `ctc-context-rescoring-and-tunables.md` | Bigram/trigram swipe rescoring (built, closed default-OFF 2026-08-26) and the decode-time tunables inventory | 📖 Reference |
| `geometric-swipe-engine.md` | Layout-agnostic geometric swipe decoder (standalone) | ✅ Implemented |
| `swipe-playground.md` | Swipe Debug Log / playground and its recorded gesture sessions (F2 short/long collision protocol, gesture and export JSON schemas) | ✅ Implemented 2026-12-13 |
| `context-learning-and-next-word.md` | Persistent context LM, master learning privacy gate, next-word prediction (on by default), suggestion provenance, learned-data manager | ✅ Implemented |
| `cursor-aware-predictions.md` | Cursor sync + cursor-park next-word integration | ✅ Implemented |
| `dictionary-and-language-system.md` | Dictionary lookup, ranking, user dictionary, import size limits | ✅ Implemented |
| `secondary-language-integration.md` | Multi-language typing, language detection | ✅ Implemented |
| `language-specific-dictionary-manager.md` | Per-language dictionary management | ✅ Implemented |
| `english-dictionary-pipeline.md` | Dictionary generation and quality pipeline | ✅ Complete |
| `autocorrect-ranking.md` | Tap autocorrect ranking: noisy-channel rule and weights, gates, κ/δ, prefix length, Persian half-space rule | ✅ Implemented (2026-10-23) |
| `typo-drop-rescue-pipeline.md` | Typo-drop rescue triage — superseded 2026-07-02 by `scripts/build_wordlist.py` | 🗄️ Superseded |
| `short-swipe-customization.md` | Short swipes, explicit templates and verified apostrophe suffixes | ✅ Implemented |
| `subkey-popover.md` | Hold-then-select subkey popover, assign/edit screens | ✅ Implemented |
| `per-layout-subkey-customization.md` | Per-layout subkey mappings — proposal, NOT built (mappings are global) | 📝 Proposal |
| `subkey-customization-current.md` | Current subkey implementation details | ✅ Implemented |
| `profile_system_restoration.md` | Profile Import/Export | ✅ Implemented |
| `keyboard-minimize.md` | Minimize to bar / floating button (GH #175) | ✅ Implemented |
| `clipboard-system.md` | Clipboard history, pinned, todos, media, tags | ✅ Implemented |
| `clipboard-privacy.md` | Password-manager exclusion and media privacy gating | ✅ Implemented |
| `gif-panel-spec.md` | Offline GIF panel and pack system | ✅ Implemented |
| `cursor-navigation-system.md` | Spacebar slider and arrow-key navigation | ✅ Implemented |
| `trackpoint-navigation-mode.md` | Joystick-style cursor control | ✅ Implemented |
| `selection-delete-mode.md` | Text selection via backspace gesture | ✅ Implemented |
| `password-field-mode.md` | Password field input handling | ✅ Implemented |
| `quick-settings-tile.md` | Shade tile: show / hide the keyboard; picker only when another keyboard is selected (2026-11-11) | ✅ Implemented |
| `timestamp-keys.md` | Date/time insertion keys | ✅ Implemented |
| `termux_integration.md` | Terminal keyboard behaviour and custom terminal packages | ✅ Implemented |
| `voice-input.md` | On-device voice input: engine-neutral `stt/`, voice pack format (manifest v1), Moonshine v2 pack, microphone opt-in; ships in 2.0.0 | ✅ Implemented 2026-10-29 |
| `architectural-decisions.md` | Architectural Decision Records | ✅ Active |

### `/docs/eval/` Decoder and typing evaluations (2026-07 → 12)
*CTC / geometric / FUTO-reference head-to-head evidence base, then the pre-registered
autocorrect / swipe-ranking measurements. "Not shipped" means the measured rule stays off.*

| File | Purpose | Status |
|------|---------|--------|
| `2026-07-24-test2400-head2head.md` | Same-split 2,400-row head-to-head (transformer/geo/FUTO floor+ceiling) + fusion go/no-go; held-out VAL (9,918) corroboration; **2026-08-08 addendum: shipped CTC engine (89.31 t1) now tops the table** | ✅ Complete |
| `2026-07-23-futo100k-head2head.md` | FUTO 100k corpus head-to-head | ✅ Complete |
| `2026-08-06-offline-decoder-speedup.md` | Offline ONNX decode speedup investigation — verdict: adopt neither (XNNPACK 0.80× slower; decoder already int8-dynamic-quantized) | ✅ Complete |
| `2026-07-24-harness-conversion-audit.md` | Eval harness conversion fixes | ✅ Complete |
| `2026-08-28-arc019-ctc-local-head2head.md` | CTC vs geometric same-inputs head-to-head (90.7 vs 63.0 top-1); UT-5/UT-7 closure record | ✅ Complete |
| `2026-07-24-swipedata-onnx-validation.md` | Swipedata → ONNX input validation | ✅ Complete |
| `futo-decoder-eval-notes.md` | FUTO reference decoder porting notes (floor + Viterbi-beam ceiling) | ✅ Complete |
| `COMPARISON_WITH_WMKEYBOARD.md` | Comprehensive architectural, accuracy, training, and security comparison vs WM Keyboard | ✅ Complete |
| `HANDOFF-futo-head2head.md` | Handoff notes for the FUTO head-to-head harness | ✅ Complete |
| `2026-08-15-ctc-per-language-lambda.md` | Per-language CTC λ (lexicon weight) presets | ✅ Complete |
| `2026-08-22-context-rescoring-first-replay.md` | Swipe context rescoring replay — failed the ship bar on both corpora; feature stays default-OFF | ⛔ Not shipped |
| `2026-09-02-wave-k-device-verification.md` | Wave K device-verification protocol and results (Pixel 8 Pro, Saga) | ✅ Complete |
| `2026-09-26-context-oracle-and-alternates-replay.md` | Context-oracle ceiling and alternates replay | ✅ Complete |
| `2026-09-26-learned-unigram-swipe-replay.md` | Usage-based learned swipe prior — failed the replay bar | ⛔ Not shipped |
| `2026-09-26-correction-driven-swipe-prior-replay.md` | Correction-driven swipe prior — failed the replay bar | ⛔ Not shipped |
| `2026-09-26-static-lm-replay.md` | Static context-LM next-word replay | ✅ Complete |
| `2026-09-29-static-lm-multilingual.md` | Per-language S1 gates for the static LM (en/de/fr/it shipped; es/pt/sv failed) | ✅ Complete |
| `2026-10-07-final-letter-drops.md` | Why `ad`/`wet` lose their last letter; device recipes for hard words | ✅ Complete |
| `2026-10-07-short-word-ctc.md` | Short-word CTC root cause (encoder word prior at the trace end), raw-path input contract | ✅ Complete |
| `2026-10-07-apostrophe-context.md` | its/it's context chooser — needs its own round on fresh data | ⛔ Not shipped |
| `2026-10-08-user-swipe-priority.md` | Per-word swipe priority (Normal/High/Highest): bonus per target, collateral per level, device results | ✅ Shipped |
| `2026-10-11-dropped-double-autocorrect.md` | Dropped-doubled-letter autocorrect, first rule — failed its gate | ⛔ Not shipped |
| `2026-10-11-dropped-double-margin.md` | DD-M frequency-margin rule (`helo` → `hello`), M=64 tuned and gated on the shipped `.bin` | ✅ Shipped |
| `2026-10-12-neighbour-substitution-tiebreak.md` | Neighbour-vs-distant substitution tiebreak — fixes תושה, fails DEV | ⛔ Not shipped |
| `2026-10-18-channel-autocorrect-ranking.md` | Noisy-channel tap autocorrect, rounds 1–5: rule C/C2, maintainer override making `channel` the default, δ (Hebrew-scoped), κ = 3.0 | ✅ Shipped |
| `2026-10-21-autocorrect-prefix-length.md` | Prefix length 1 vs 0 on the shipped tuning (descriptive; shipped 0 stands) | ✅ Complete |
| `2026-10-23-fa-wordlist.md` | Persian (`fa`) word list: Leipzig + wordfreq blend, Lilak oracle, half-space handling, coverage | ✅ Complete |
| `2026-10-25-ctc-accent-keys.md` | CTC alias slots for accented top-level keys (bépo `é`, QWERTZ `ü ö ä`, `å`, `ñ`): real German traces 81.46 → 83.75 % | ✅ Shipped |
| `2026-10-26-large-paste-chunk-size.md` | Large clipboard paste into Chrome: chunk size vs Chrome's own cost (newlines ≈ 350 s at any size; space-separated text 2× faster with 192 KiB wire-byte chunks) | ✅ Shipped |
| `2026-11-09-elision-base-frequency.md` (+ `.patch`) | Ranking a French/Italian elision by its base word (`d'être`): every margin costs real words; patch kept out of the tree, maintainer decision (todo item 35) | ⛔ Not shipped |
| `2026-11-12-scene-battery-day.md` | What an animated keyboard scene costs over a day on the Pixel 8 Pro (model from measured rounds 6–18) | ✅ Complete |
| `2026-11-19-italian-accent-spellings.md` | Italian accent misspellings (`perche`, `piu`) out of the dictionary and the next-word model | ✅ Shipped |
| `2026-11-20-accent-spellings.md` | The same for French, Spanish, Portuguese and German (1,145 spellings; fr/pt models rebuilt under gates) | ✅ Shipped |
| `2026-11-22-swedish-accent-spellings.md` | Swedish pass: 33 dropped, 56 kept by measured English/ASCII shares; sv.cklm rebuilt under its gate | ✅ Shipped |
| `2026-12-02-coverage-baseline.md` | First JaCoCo line/branch coverage of `src/main` from the pure and mock JVM tiers (49.8 % / 48.2 %), per package, top gaps, skipped tests, how to re-run | ✅ Complete |
| `2026-12-06-device-benchmarks-v150-premem-rc1.md` (+ `2026-12-06-device-benchmarks-data/`) | Memory, cold start, swipe/autocorrect latency, dictionary add and clipboard import on the Pixel 8 Pro, Saga and Note10+: v1.5.0 vs pre-memory (`220a5c0d1`) vs RC1 (`00d738c41`), English only and four languages | ✅ Complete |
| `2026-10-25-static-lm-es-prereg.md` | Spanish static next-word LM — third attempt: PRE-REGISTRATION (2026-10-25) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-10-25-static-lm-floor-one-prereg.md` | Static LM ratio shape: FLOOR_ONE vs RAW on fresh populations (pre-registration, 2026-10-25) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-11-24-autocorrect-gates.md` | Autocorrect candidate gates: 0.65 / 2 vs 0.6778 / 3 (2026-11-24) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-11-24-swipe-preprocessing-settings.md` | Swipe pre-processing settings: defaults vs the S25U's (2026-11-24) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-11-25-contraction-table-cleanup.md` | Contraction frequency tables: three corrections from the pre-tag review (2026-11-25) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-11-25-elision-own-frequency.md` | Elisions ranked by their own frequency (2026-11-25) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-11-25-english-contraction-frequencies.md` | English contraction aliases at the contraction's own frequency (2026-11-25) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-11-25-french-table-heldout-confirmation.md` | French contraction table: held-out confirmation (2026-11-25) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-11-25-german-lm-heldout-confirmation.md` | German next-word model: held-out confirmation (pre-registration, 2026-11-25) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-11-25-german-sharp-s.md` | German dictionary with ß (2026-11-25) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-11-26-auto-detect-threshold.md` | Auto-Detect Language: default sensitivity (pre-registration, 2026-11-26) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-11-26-secondary-bypass-gate.md` | Autocorrect: a secondary-language word bypasses only when it is not far rarer (pre-registration, 2026-11-26) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-11-28-auto-detect-comparative.md` | Auto-Detect Language: a comparative switch rule (pre-registration, 2026-11-28) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-11-28-auto-detect-comparative-english.md` | Auto-Detect Language: the comparative rule for English + Spanish, German or French (pre-registration, 2026-11-28) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-11-28-auto-detect-comparative-scoped.md` | Auto-Detect Language: the comparative rule for a fixed pair scope (pre-registration, 2026-11-28) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-12-01-foreign-leaks.md` | Other languages' contraction keys in the bundled dictionaries (2026-12-01) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-12-02-fix-test-map.md` | Fix → test map for the pre-tag fixes (2026-12-02) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-12-04-coverage-three-tier.md` | Coverage, three tiers (pure + mock + instrumented), 2026-12-04 | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-12-06-arabic-langpack.md` | Arabic (`ar`) language pack: sources, filtering and evaluation (2026-12-06) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-12-09-graphene-pixel-latency-power-ram.md` | Latency, power and RAM on the GrapheneOS Pixel 8 Pro (2026-12-09) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-12-14-flick-recording-note10plus.md` | First human flick recording: Note10+ (2026-12-14) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-12-20-bench-pilot-swipe-misses.md` | Bench pilot: why CleverKeys lost swipe items the other keyboards got (2026-12-20) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-12-20-pixel11-power-rc3.md` | Power, CPU and memory on the Pixel 11 Pro: installed release vs v2.0.0-rc.3 (2026-12-20) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-12-21-keyboard-bench.md` | Cross-keyboard benchmark: CleverKeys vs Gboard, SwiftKey, FUTO Keyboard and HeliBoard | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-12-22-ck-rerun.md` | CleverKeys bench rerun: 269 words and sentence context (2026-12-22) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-12-22-context-autocorrect.md` | The previous word in tap autocorrect (2026-12-22) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-12-22-keyboard-bench-languages.md` | Keyboard bench: German QWERTZ, French AZERTY, English Colemak (2026-12-22/23) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-12-22-swipe-context-and-tolerance.md` | Sentence context, sloppy endpoints and modern words for swipes (2026-12-22) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2027-01-01-keyboard-bench-v200.md` | Keyboard bench of the published 2.0.0: five keyboards on two Sagas and the Pixel 8 Pro, and what the others had learned | 📖 Reference; source of the README table |
| `2026-12-23-accentless-typing.md` | Accented words typed without their accents (2026-12-23) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |
| `2026-12-23-german-swipe-context.md` | German swipes: sentence context (2026-12-23) | 📖 Reference (row added 2026-12-27 from the document's title; outcome not re-read) |

### `/docs/research/` Research notes

| File | Purpose | Status |
|------|---------|--------|
| `README.md` + `*.csv` | Dictionary optimisation research outputs (AOSP comparison, typo candidates) | 📁 Reference |
| `2026-10-15-ime-editor-actions.md` | How Android editors (EditText, Chrome/WebView, Compose) handle IME context-menu ids, undo paths and process-text results; the source of the 2026-10-17 editor commands and the `textAssistMenu` removal | ✅ Complete |
| `2026-10-21-persian-zwnj.md` | Persian half-space (ZWNJ): how other keyboards type it, word-character rule, fold rules | ✅ Complete |
| `2026-10-27-familiar-keyboard-looks.md` | Default looks of iOS, Gboard, SwiftKey and Samsung Keyboard, input for the "-style" looks | ✅ Complete |
| `2026-12-22-swipe-engine-study.md` | What to take from FUTO, HeliBoard, WM Keyboard and others for swipe, context, autocorrect and learning; ranked, with licences | ✅ Complete |
| `2026-12-25-indicswipe-v2-and-digest-review.md` (+ `2026-12-25-indicswipe-v2-data/`) | IndicSwipe-v2 (arXiv 2612.32308) and a research digest's three proposed experiments: paper against repository, size and timing against our encoder, script coverage, ranked directions | ✅ Complete |
| `2026-12-28-gif-sources.md` | Where GIFs for packs may lawfully come from after Tenor closed: options ranked, provider terms, the hosted packs' position | ✅ Complete |
| `2026-12-27-feature-comparison.md` | Feature comparison with five open keyboards, read in their source, and swipe typing in Termux tried on a phone; backs the README table | ✅ Complete |
| `2026-10-28-stt-engine-deep-dive.md` | On-device speech-to-text engine comparison; recommends Moonshine v2 tiny-streaming on the app's ORT (the engine voice input ships with) | ✅ Complete |
| `2026-10-28-whistle-offline-stt.md` | Cactus Whistle as an optional offline STT plugin: weights fit the pack model, the prebuilt runtime does not | ✅ Complete |
| `2026-12-29-tinyasr-benchmark.md` | Telegram's TinyASR (GPL Rust runtime, 75 languages) measured against the shipped Moonshine engine on the same clips; candidate for non-English voice packs, not a replacement for the English default | ✅ Complete |

### `/docs/guides/` Guides

| File | Purpose | Status |
|------|---------|--------|
| `adding-a-new-language.md` | The complete procedure: langpack pipeline (incl. corpus-blend `fa`), layout, CTC wiring for a new script, gates | ✅ Active |
| `train-ctc-swipe-model.md` | From-scratch CTC training → ONNX recipe (2026-08-06); historical — the shipped encoders came from the CleverKeys-ML pipeline | 📚 Historical |

### `/docs/release-notes/` GitHub release bodies

| File | Purpose | Status |
|------|---------|--------|
| `v2.0.0.md` | Detailed GitHub release notes for v2.0.0, read by `release.yml` instead of the 500-character fastlane note | ✅ Active |

### `/docs/audit/` Live audit ledger

Only in-force audit records live here; everything superseded is under `docs/history/audits/`.

| File | Purpose | Status |
|------|---------|--------|
| `2026-08-25-remediation-verification.md` | Verification of the remediation wave; residual findings CK-150-019..036 | 🚧 Residuals open: CK-150-031 and the CK-150-026 latency figures (`2026-11-25-pre-tag-review.md` §4); CK-150-027/029 closed in `5fb58037` (checked 2026-11-25) |
| `2026-08-28-archive-verification.md` | Pre-archive verification of the July–August audit corpus; leaked-item ledger ARC-001..114 | 🚧 Open: maintainer-gated ARC-053/063, ML-side ARC-061 and ARC-060's ru probe; ARC-077 (CK-150-027/029) closed (checked 2026-11-25) |
| `2026-09-06-comprehensive-audit.md` | Comprehensive 9-subsystem audit — master todo | ✅ Complete |
| `2026-09-10-memory-oom-root-cause.md` | App switching, IME recreation, and heap exhaustion OOM root cause audit | ✅ Complete |
| `2026-09-26-data-licensing-audit.md` | Data licensing audit — word lists and language packs | ✅ Complete |
| `2026-09-26-learning-system-audit.md` | Learning-system audit | ✅ Complete |
| `2026-10-22-translation-audit.md` | Translation audit (21 locales, tool survey + findings) | 📚 Reference (tool matrix) |
| `2026-10-25-github-drafts.md` | 48 draft close comments and PR reviews; nothing posted | 🚧 Open queue (maintainer, after the tag; `memory/todo.md` item 14) |
| `2026-10-31-v2.0-release-readiness.md` | v2.0.0 release readiness, item by item; M4 tag sequence full text | 📚 Reference for the tag |
| `2026-11-14-post-v1.5-review.md` | Review of everything since v1.5.0 and the animated-theme audit | ✅ Complete (cited by the release record) |
| `2026-11-23-translation-*.md` (4 files) | Three AI reviews of the 2026-11 string sheets and the review of their edits | 📚 Reference for M2 (native review still open) |
| `2026-12-20-llm-translation-review.md` | Machine review of every translated string in the 21 locales (GPT, Mistral, Gemini, Fable): method, coverage per locale, 424 fixes in two passes, what was not applied and why, open glossary questions, TalkBack template check | 📚 Reference for M2 (two blind reads per string; native review still open) |
| `2026-12-24-v2.0-full-audit.md` | Read-only audit of everything between v1.5.0 and `50bc21c0d` by Gemini 4 Neon (xhigh effort): 126 findings. Tasks: `docs/plans/2026-12-24-v2.0-audit-remediation-plan.md` | 🔧 Remediation in progress |
| `2026-11-25-pre-tag-review.md` | Pre-tag review and remediation check of every audit since v1.5 | 🚧 §4 minors open (2.1 roadmap 14) |
| `2026-11-26-memory-analysis.md` | Memory analysis of the debug build on a Saga | ✅ Complete (cited by tests) |
| `2026-11-29-english-junk-words.md` | English dictionary junk-word pass: method, removals, kept borderline words | ✅ Complete (cited by `EnglishJunkWordDriftTest`) |
| `2026-12-02-pre-tag-audit.md` | Pre-tag audit of the 332 commits since the 11-25 review, with test coverage | 🚧 §2 open (2.1 roadmap 14); cited by the release record |
| `2026-12-02-repo-health-audit.md` | Repo health audit and its work queue H1–H26 | 🚧 Open queue (after the tag: H12, H13, H16–H18, H24, H25; maintainer H19, H21, H22) |
| `2026-12-03-final-pre-tag-checklist.md` | What was verified at the tag candidate, maintainer gates, tag steps, accepted gaps | ✅ Live until the tag |
| `2026-12-03-instrumented-test-audit-part0.md`, `-part1.md` | Audit of all 152 instrumented test files (tests that cannot fail, stale, CI fragility) | 🚧 Leftovers in `memory/todo.md` A7 |
| `2026-12-09-test-coverage-gaps.md` | Test coverage gaps, 2026-12-09 | 📖 Reference (row added 2026-12-27 from the document's title; status not re-read) |
| `2026-12-10-short-swipe-subkey-audit.md` | Short word swipes that end as a subkey: audit (2026-12-10) | 📖 Reference (row added 2026-12-27 from the document's title; status not re-read) |
| `2026-12-10-swipe-robustness-and-settings-audit.md` | Swipe robustness and settings adherence: audit (2026-12-10) | 📖 Reference (row added 2026-12-27 from the document's title; status not re-read) |
| `2026-12-18-develop-change-audit.md` | Change audit of `develop` since the 2026-12-10 audit (2026-12-18) | 📖 Reference (row added 2026-12-27 from the document's title; status not re-read) |
| `2026-12-18-pinyin-pr183-integration-audit.md` | PR #183 (Pinyin composing IME, gh #177): integration audit and decision report | 📖 Reference (row added 2026-12-27 from the document's title; status not re-read) |
| `2026-12-25-v2.0-remediation-verification.md` | CleverKeys 2.0 Audit Remediation Verification Report (2026-12-25) | 📖 Reference (row added 2026-12-27 from the document's title; status not re-read) |
| `2026-12-27-v2.0-pre-tag-audit.md` | CleverKeys 2.0 pre-tag audit (2026-12-27) | 📖 Reference (row added 2026-12-27 from the document's title; status not re-read) |
| `gh-issue-resolution.md` | GitHub issue resolution tracker (per-issue status: DONE / FIXED / …) | ✅ Live |

### `/docs/history/` History
| File | Purpose | Status |
|------|---------|--------|
| `session_log_dec_2025.md` | December 2025 Work Log | ✅ Archived |
| `neural-engine/` | The removed ONNX transformer engine: specs, decode pipeline, settings docs (ADR-011) | 📚 Archived |
| `audits/` | July–August 2026 audit corpus (15 audits + `remediation/` 1–6 + `remediation-plans/`), archived 2026-08-28 after line-by-line verification (`docs/audit/2026-08-28-archive-verification.md`). Notable: `2026-08-06-futo-decoder-integration-study.md` remains the CTC decode-port algorithm ground truth; `2026-08-06-futo-engine-integration-decision.md` §2 is the FUTO licensing analysis | 📚 Archived |
| `audits/2026-08-23-v1.5-delta-{audit,evidence,remediation}.md`, `audits/2026-12-02-unfinished-work.md` | Closed audits moved from `docs/audit/` on 2026-12-03 (the post-v1.5 delta trio, verified by `docs/audit/2026-08-25-remediation-verification.md`; the unfinished-work inventory, folded into `memory/todo.md`) | 📚 Archived |
| `todo-open-now-2026-12-03.md`, `handoff-as-of-2026-12-03.md` | `memory/todo.md` "Open now" and `memory/HANDOFF.md` as they read before the 2026-12-03 prune | 📚 Archived |
| `skills-archive-2026-12-03.md` | Earlier wording of the passages shortened in six `.claude/skills/` files on 2026-12-03 (dates, device rounds, counts) | 📚 Archived |

## 🔄 Consolidation Status

**Verification**:
- Legacy `migrate/todo` directory has been cleared/consolidated ✅
- `memory/todo.md` is the single source of truth for active tasks ✅
- Engineering specs re-verified against HEAD on 2026-10-23 (doc-freshness audit; rows for quick-settings tile, settings, content pane, selection-delete, TrackPoint, short swipes, layout, termux, dictionary/multi-language, pipeline, ADRs, rescoring, GIF, performance, profiles, testing counts, guides) ✅

## 🎯 Spec-Driven Development Workflow

### Adding New Features
1. **Define Spec**: Create `docs/specs/feature-name.md` using template
2. **Update TOC**: Add to this TABLE_OF_CONTENTS.md
3. **Plan Tasks**: Add tasks to spec file's TODO section or `memory/todo.md`
4. **Implement**: Follow spec requirements
5. **Move History**: Completed work → `docs/history/`
6. **Update Status**: Mark complete in spec

### Session Startup Protocol
1. `cd ~/git/swype/cleverkeys`
2. Check: `cat memory/todo.md` (current tasks)
3. Check: `cat docs/TABLE_OF_CONTENTS.md` (navigation)
4. Check relevant spec: `cat docs/specs/[feature].md`
