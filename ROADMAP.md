# CleverKeys Roadmap

This document outlines the planned development path for CleverKeys, focusing on expanding device support, improving swipe prediction capabilities, and enhancing customization.

## ✅ Recently Completed (v1.2.x)

### v1.2.9
- [x] **Timestamp Keys** - Insert formatted date/time with custom patterns
- [x] **Pre-defined Timestamp Shortcuts** - 8 ready-to-use timestamp keys

### v1.2.8
- [x] **Quick Settings Tile** - Add keyboard to Android Quick Settings panel
- [x] **Password Manager Clipboard Exclusion** - Privacy for 1Password, Bitwarden, etc.
- [x] **Test Keyboard Field** - Built-in text field in Settings for testing
- [x] **Android 15 Edge-to-Edge Fix** - Navigation bar no longer covers keyboard
- [x] **Monet Theme Crash Fix** - Fixed dynamic color extraction on tablets

### v1.2.4
- [x] **Selection-Delete Mode** - Swipe-hold backspace to select and delete text
- [x] **TrackPoint Navigation** - Joystick-style cursor control on nav keys

### v1.2.0-1.2.3
- [x] **Space Key Repeat on Hold** - Long-press space now repeats like delete key
- [x] **Finger Occlusion Compensation** - Configurable Y-offset setting (0-50%)
- [x] **Per-Key Short Swipe Customization** - 204+ commands assignable to any key
- [x] **Multi-Language Swipe Typing** - 11 languages with accent recovery
- [x] **Language Quick Toggle** - Swap between primary/secondary languages instantly
- [x] **Profile System** - Layout import/export with gesture customizations
- [x] **New Website** - Tailwind dark-mode homepage with demo at `/demo/`
- [x] **User Guide Wiki** - comprehensive user documentation (38 pages then; 46 at v2.0.0)

## 🚀 Core Features & Stability

- [x] **Expanded Terminal Support** *(shipped in v2.0.0)*
    - `TerminalUtils` replaces the hardcoded `com.termux` checks.
    - Built-in detection covers Termius, JuiceSSH, ConnectBot, the Android Virtualization Framework terminal (`com.android.virtualization.terminal`) and others.
    - **Custom Package Config:** Settings → **Custom terminal packages** designates further apps by exact package name.

- [x] **Custom Word Handling** *(Completed v1.1.88)*
    - ~~On-the-fly Dictionary Addition~~ → Dictionary Manager with 3-tab UI
    - ~~Custom Dictionary Weighting~~ → Per-language beam search trie with priority

## 🧠 On-device model & Prediction

- [ ] **Vocabulary Expansion (Fine-tuning)**
    - Address gaps in current vocabulary (e.g., words like "popsicle", "narcissist").
    - Implement a federated-style on-device learning mechanism to fine-tune the ONNX model on user's typing history without data leaving the device.

- [x] **Layout-Agnostic & Multi-Script Gesture Model** *(shipped in v2.0.0)* — engine specs: [`docs/specs/ctc-swipe-engine.md`](docs/specs/ctc-swipe-engine.md), [`docs/specs/geometric-swipe-engine.md`](docs/specs/geometric-swipe-engine.md)
    - The QWERTY-only transformer was **removed** ([ADR-011](docs/specs/architectural-decisions.md); that removal resolves issue [#9](https://github.com/tribixbite/CleverKeys/issues/9): no layout is swipe-disabled any more). Two pipelines replace it:
    - **CTC** (default): one layout-agnostic encoder plus a dictionary trie beam, for the 7 bundled Latin languages on any Latin layout with all 26 letters (QWERTY, AZERTY, QWERTZ, Dvorak, Colemak, …), imported a–z-typeable packs, and Russian, Ukrainian, Bulgarian, Macedonian, Greek and Hebrew through the encoder their pack carries.
    - **Geometric**: a dictionary-driven path matcher (the [Urik](https://github.com/urikdev/Urik) / AnySoftKeyboard approach), no per-layout training. It serves Turkish, Persian and Arabic, and is the automatic fallback wherever CTC's prerequisites are missing.
    - **Still open:** per-language accuracy evidence. Only English, French, German and Spanish have a measured bar; Italian, Portuguese and Swedish are provisional, Russian validation-tier, and the other packs unmeasured (see the README's evidence tiers).

- [x] **Next-Word Prediction** *(shipped in v2.0.0)*
    - Settings → **Next-Word Prediction** suggests the next word before a letter is typed, from built-in common phrases plus learned phrases (Privacy & Data controls the learned part).
    - Built as compact static n-gram models (`.cklm`) rather than a distilled transformer; bundled for English, French, German, Italian, Portuguese and Swedish.
    - Still open: a Spanish model (`es.cklm`, planned for v2.1).

## 🛠 Customization & UI

- [ ] **Smart Profile System**
    - Auto-switch profiles based on active app (e.g., "Code" profile for Termux, "Chat" profile for WhatsApp).

- [ ] **Advanced Theme Engine**
    - Shareable JSON-based themes.
    - Dynamic wallpaper-based theming (Material You/Monet) expansion.

## 🤝 Community & Open Source

- [ ] **Dataset Contribution Pipeline:** Optional, privacy-preserving mechanism for users to donate anonymized swipe trajectories to improve the open-source model.
- [ ] **Documentation:** Comprehensive guides for creating custom layouts and retraining the model.
