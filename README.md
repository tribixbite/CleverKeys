<div align="center">
</br>
<img src="./res/mipmap-xxxhdpi/ic_launcher.png" width="200" />

# CleverKeys

<img src="./art/banner/social_preview.jpg" width="100%" />

</div>

</br>

<p align="center">
  <img alt="API" src="https://img.shields.io/badge/Api%2024+-50f270?logo=android&logoColor=black&style=for-the-badge"/></a>
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-a503fc?logo=kotlin&logoColor=white&style=for-the-badge"/></a>
  <img alt="ONNX Runtime" src="https://img.shields.io/badge/ONNX-005CED?logo=onnx&logoColor=white&style=for-the-badge"/></a>
  <img alt="Material 3" src="https://custom-icon-badges.demolab.com/badge/material%20you-lightblue?style=for-the-badge&logoColor=333&logo=material-you"/></a>
  </br>
  </br>

<a href="https://github.com/tribixbite/CleverKeys/releases">
  <img src="https://img.shields.io/github/downloads/tribixbite/CleverKeys/total?color=ff9500&style=for-the-badge&logo=data:image/svg+xml;base64,PHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCAyNCAyNCI+PHRpdGxlPmRvd25sb2FkPC90aXRsZT48cGF0aCBkPSJNNSwyMEgxOVYxOEg1TTE5LDlIMTVWM0g5VjlINUwxMiwxNkwxOSw5WiIgZmlsbD0id2hpdGUiIC8+PC9zdmc+&labelColor=a6660d"/>
</a>

<a href="https://github.com/tribixbite/CleverKeys/stargazers">
  <img src="https://img.shields.io/github/stars/tribixbite/CleverKeys?color=ffff00&style=for-the-badge&labelColor=a1a116&logo=data:image/svg+xml;base64,PHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCAyNCAyNCI+PHRpdGxlPnN0YXI8L3RpdGxlPjxwYXRoIGQ9Ik0xMiwxNy4yN0wxOC4xOCwyMUwxNi41NCwxMy45N0wyMiw5LjI0TDE0LjgxLDguNjJMMTIsMkw5LjE5LDguNjJMMiw5LjI0TDcuNDUsMTMuOTdMNS44MiwyMUwxMiwxNy4yN1oiIGZpbGw9IndoaXRlIiAvPjwvc3ZnPg=="/>
</a>

</br>

<a href="https://github.com/tribixbite/CleverKeys/releases/latest">
  <img src="https://img.shields.io/github/v/release/tribixbite/CleverKeys?color=9b59b6&include_prereleases&logo=github&style=for-the-badge&labelColor=6b21a8"/>
</a>
<a href="https://f-droid.org/packages/tribixbite.cleverkeys">
  <img src="https://img.shields.io/f-droid/v/tribixbite.cleverkeys?style=for-the-badge&logo=f-droid&logoColor=white&color=1976D2&labelColor=0D47A1"/>
</a>

</br>
</br>

</p>

<div align="center">

# 🗺️ Project Overview

CleverKeys is a feature-rich open-source keyboard for Android. On-device swipe typing with autocorrect, multi-language hot-swap with per-language dictionaries, unlimited clipboard with pinning/todos/tags/regex search/inline editing, offline GIF packs, opt-in on-device voice input, 246 customizable short-swipe commands, TrackPoint cursor control, 35+ themes with DIY creator — all running 100% on-device with zero internet permissions.

</div>

<p align="middle">
    <img src="./docs/banners/feature_banner.png" width="99%" />
</p>

## Custom Updates — Version by Din (`v2.0.1`–`v2.0.15`)

> Fork ini mengekalkan semua fungsi asal **CleverKeys** dengan tambahan ciri harian berikut (terkini: **`v2.0.15`**):

- **Gemini Voice Input & Audio Visualizer** — Input suara masa nyata melalui `gemini-transcribe-live-1` (menyokong **Custom Dictionary**), auto-stop senyap 4 saat, butang **Stop & Save (`✓`)**, pemasa tempoh, dan visual audio 7 bar.
- **Dual Voice Translation** — Tekan-tahan butang **Mic 1 saat** (dengan getaran & ikon terjemahan) untuk menterjemah terus ke bahasa pilihan melalui penukar bahasa di bar suggestion (`EN ▾`, `ID ▾`, dsb.):
  - **Live Translate** (`gemini-4-live-translate`) — penstriman pantas terus.
  - **2-Step Accurate** (`gemini-transcribe-live-1` → `gemini-3.5-flash-lite`) — menyokong Custom Dictionary serta gaya **Santai / Formal** (lebih jelas untuk Melayu ↔ Indonesia).
- **Suggestion Bar Lebih Pintar** — Butang **Emoji** (kiri) & **Mic** (kanan) dengan getaran, **cip cadangan emoji di lajur ke-3** (Bahasa Melayu & Inggeris), serta **Clipboard Paste Pill gaya SwiftKey** (tempoh 5 minit, privasi teks sensitif/kata laluan terjaga), masing-masing boleh ON/OFF di Settings.
- **Backspace Hold Pintar** — Tekan-tahan memadam perkataan demi perkataan dengan getaran: padam perkataan pertama → jeda **450 ms** supaya tidak terlanjak → pecut berperingkat (`300 / 220 / 160 / 120 ms`).
- **Layout & Pintasan Harian** — Butang **`.`** sekali tekan di kanan spacebar, lapisan **Fn** lengkap (simbol matematik/mata wang/tanda + pintasan *Select All / Copy / Paste / Cut / Undo / Redo*), dan baiki Backspace ketika carian Emoji/GIF kosong.
- **Carian GIF Dalam Talian (GIPHY)** — Tambahan carian GIF online menggunakan kunci API GIPHY (disimpan selamat dengan Android Keystore AES-256-GCM).
- **Settings Lebih Kemas & Minimalis** — Disusun kepada 5 kategori tanpa emoji tajuk, seksyen **Translation** diasingkan daripada **Voice input**, kad **Support** boleh dilipat, pembaikan teks mod gelap, dan nota kaki `CleverKeys v2.0.x · Version by Din`.

<details>
<summary><b>Ringkasan mengikut versi (v2.0.1 – v2.0.15)</b></summary>

| Versi | Perubahan utama |
|-------|-----------------|
| `v2.0.15` | Tempoh clipboard paste pill dipendekkan kepada 5 minit; jeda 450 ms & pecutan berperingkat hold Backspace |
| `v2.0.14` | Clipboard paste pill gaya SwiftKey pada bar suggestion ketika papan kekunci dibuka |
| `v2.0.13` | Cip cadangan emoji dipindahkan ke lajur ke-3 (indeks 2) |
| `v2.0.12` | Baiki hasil 2-Step Translate tidak ditulis ke kotak teks, teks hitam mod gelap, dan asingkan seksyen **Translation** |
| `v2.0.11` | Dual translate (**Live** & **2-Step Santai/Formal**) dan cip cadangan emoji Melayu/Inggeris |
| `v2.0.10` | Susun semula Settings kepada 5 kategori minimalis & kad Support boleh dilipat |
| `v2.0.9` | Hold mic untuk terjemahan dipendekkan dari 2 saat ke 1 saat |
| `v2.0.8` | Ikon terjemahan, penukar bahasa di bar, sokongan Custom Dictionary & getaran hold Backspace |
| `v2.0.7` | Hold mic untuk Gemini Live Translate + pilihan bahasa di Settings |
| `v2.0.6` | Getaran haptik pada butang Emoji & Voice di bar suggestion |
| `v2.0.5` | Kompilasi penuh simbol lapisan Fn daripada `srcs/compose/fn.json` |
| `v2.0.4` | Baiki kepekaan sentuhan butang Emoji (z-order, 48dp, ripple, gesture exclusion) |
| `v2.0.3` | Carian GIPHY, pintasan Fn, butang/suis bar Emoji & Voice, buang teks *(Debug)* & footer *Version by Din* |
| `v2.0.2` | Hold Backspace untuk padam satu perkataan demi satu perkataan |
| `v2.0.1` | Sensitiviti visual audio dipertingkat & butang titik (`.`) di kanan spacebar |

</details>

> **Nota privasi:** Kunci API Gemini dan GIPHY adalah *opt-in*, disimpan secara tempatan dengan penyulitan Android Keystore AES-256-GCM, dan dikecualikan daripada Auto Backup serta eksport tetapan.

---

## What Makes CleverKeys Unique

### Open-Source Gesture Keyboard Comparison

| Feature | CleverKeys | HeliBoard | FUTO | FlorisBoard | AnySoftKeyboard | Urik |
|---------|:----------:|:---------:|:----:|:-----------:|:---------------:|:----:|
| **Gesture Typing in Termux** | ✅ | ⚠️ Corrupted⁴ | ❌ Broken | ⚠️ Disabled | ⚠️ Experimental | ❓ |
| **Gesture/Swipe Typing** | ✅ Stable | ✅ Stable | ⚠️ Alpha | ⚠️ Disabled⁵ | ⚠️ Experimental | ✅ Geometric¹⁰ |
| **Multi-Language Swipe**⁹ | ✅ 21 languages | ⚠️ Single | ✅ Multilingual (downloaded dictionaries) | ❌ | ❌ | ✅ Simultaneous |
| **Gesture Engine Open Source** | ✅ | ❌¹ | ✅² | ✅ | ✅ | ✅ |
| **ML Training Code Public** | ✅ | N/A | ✅⁶ | N/A³ | N/A³ | N/A¹⁰ |
| **Model Size** | 2.9MB | Proprietary | 62MB | N/A | N/A | N/A |
| **APK Size** | ~25MB¹² | ~45MB | ~200MB | ~15MB | ~25MB | ~40MB |
| **Clipboard History** | ✅ Unlimited | ⚠️ 10min default⁷ | ✅ 25 items | ✅ 20-100 items | ❌ 15s hint only | ✅ Encrypted |
| **Short-Swipe Actions**⁸ | ✅ 208 gestures | ⚠️ Limited | ❌ | ⚠️ Limited | ⚠️ Limited | ⚠️ Space/Del only¹¹ |
| **Per-Key Customization** | ✅ 246 commands | ❌ | ❌ | ❌ | ❌ | ✅ |
| **Custom Layouts** | ✅ XML (8 sublabels) | ✅ JSON | ✅ YAML | ⚠️ JSON (no editor) | ⚠️ Addon packs only | ✅ |
| **DIY Theme Creator** | ✅ | ✅ | ❌ (16 built-in) | ✅ Snygg v2 | ✅ | ✅ |
| **Word Suggestions** | ✅ | ✅ | ✅ | ❌ (v0.6 planned) | ✅ | ✅ |
| **No Internet Access** | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| **License** | GPL-3.0 | GPL-3.0 | Source-First² | Apache-2.0 | Apache-2.0 | GPL-3.0 |

<details>
<summary><b>Footnotes & Sources</b></summary>

¹ HeliBoard requires Google's proprietary `libjni_latinimegoogle.so` library for gesture typing ([source](https://github.com/Helium314/HeliBoard#gesture-typing))

² FUTO uses "Source First License 1.1" — source-available but restricts commercial use ([source](https://keyboard.futo.org/))

³ FlorisBoard and AnySoftKeyboard use algorithmic approaches (corner matching, template matching) — no ML training involved

⁴ HeliBoard has a [known bug](https://github.com/termux/termux-app/issues/3941) where swipe typing in Termux produces duplicated/corrupted output

⁵ FlorisBoard glide typing is disabled by default and labeled "alpha quality" — must be enabled manually in advanced settings

⁶ FUTO swipe training dataset is public on [HuggingFace](https://huggingface.co/datasets/futo-org/swipe.futo.org) with training code in their repo

⁷ HeliBoard clipboard retention defaults to 10 minutes but is configurable; items are not persisted across restarts by default

⁸ Short-swipe actions: 8 directions × 26 keys = 208 one-touch gestures for navigation (arrows, home/end), editing (select all, undo, cut/copy/paste), function keys (F1-F12), and more — no long-press menus needed

⁹ Multi-language swipe typing: CleverKeys uses one layout-agnostic CTC model for the languages it serves — dictionaries provide word candidates, not language-specific models. 7 languages bundled (en, es, fr, pt, it, de, sv), 14 downloadable (nl, ru, el, tr, id, ms, tl, sw, uk, bg, mk, he, fa, ar). Primary + secondary language support with automatic best-match selection.

¹⁰ Urik uses a geometric/template path matcher (no ML model, no training code applicable) — German-friendly QWERTZ-native with simultaneous multilingual spell-check. CleverKeys ships a complementary geometric decoder for the languages and scripts its CTC model does not serve, selectable via the Prediction Engine setting — see [ROADMAP.md](./ROADMAP.md#-on-device-model--prediction).

¹¹ Urik short-swipe is limited to Space (cursor movement) and Backspace (delete word) — no general short-swipe action mapping system.

¹² CleverKeys-v2.0.0-arm64-v8a.apk measured 25,286,923 bytes (25.3 MB) on the 2026-10-22 local release build; the armeabi-v7a and x86_64 splits are 24.7 MB and 26.5 MB.

</details>

### Measured against other keyboards (December 2026)

The same fixed words, sentences and real misspellings, injected the same way into the same text
field on three phones (Note10+ / Android 12, Saga / Android 14, Pixel 8 Pro / GrapheneOS
Android 17); CleverKeys v2.0.0-rc.3, Gboard 18.8.4, Microsoft SwiftKey 9.13.21.4, FUTO Keyboard
0.1.30, HeliBoard 4.2 (with the gesture library). Percent of items right, all phones pooled.
Method, every version and per-phone numbers: [docs/eval/2026-12-21-keyboard-bench.md](docs/eval/2026-12-21-keyboard-bench.md).

| Test | CleverKeys | Gboard | SwiftKey¹ | FUTO | HeliBoard |
|---|:---:|:---:|:---:|:---:|:---:|
| Typed misspellings corrected (40 per phone) | **85 %** | 48 % | 65 % | 52 % | 80 % |
| Contractions typed without the apostrophe get it | 100 % | 99 % | 100 % | 100 % | 100 % |
| Swipe, synthetic: long words (10+ letters) | 100 % | 100 % | 100 % | 100 % | 100 % |
| Swipe, synthetic: short words (2–3 letters) | 100 % | 98 % | 95 % | 100 % | 100 % |
| Swipe, synthetic: contractions | 89 % | **97 %** | 92 % | 89 % | 94 % |
| Swipe, synthetic: whole sentences exact | 93 % | **100 %** | 97 % | **100 %** | **100 %** |
| Swipe, real human traces²: long words | 90 % | **94 %** | 75 % | 90 % | 87 % |
| Swipe, real human traces²: short words | **98 %** | 93 % | 90 % | 95 % | 87 % |
| Swipe, real human traces²: contractions | 79 % | **100 %** | **100 %** | 83 % | **100 %** |
| Swipe, real human traces²: whole sentences exact | 59 % | 74 % | 67 % | **79 %** | 69 % |
| Swipe, real human traces², slowest swipes (twice the duration): whole sentences exact⁸ | 61 % | 34 % | 42 % | 54 % | 47 % |
| Swipe, synthetic: slang and tech sentences exact⁹ | 54 % | 89 % | **90 %** | 60 % | 30 % |
| Tap: slang and tech sentences exact⁹ | 83 % | **97 %** | 93 % | 93 % | 87 % |
| Keyboard shown, cold start (median) | **129 ms** | 319 ms | 231 ms | 185 ms | 181 ms |
| Keyboard shown, warm (median) | **76 ms** | 128 ms | 83 ms | 95 ms | 85 ms |
| Voice, word error rate³ (Note10+ / Saga / Pixel 8 Pro) | **5.1 % / 20.4 %** / 7.1 % tiny, **3.7 % / 12.2 % / 2.8 %** small | 14.4–26.9 % / 60.6–64.3 %⁵ / 41.6 % | 19.3 % / 62.9 % / 42.8 %⁶ | 20.7 % / 31.7 % / **5.1 %** | no voice input |
| Voice runs on | the phone | Google's servers⁴ | Google's servers | the phone | — |
| Pixel 11 Pro⁷: typed misspellings corrected | **85 %** | 50 % | 65 % | 60 % | 80 % |
| Pixel 11 Pro⁷: swipe, real human traces², whole sentences exact | 60 % | 77 % | 67 % | **80 %** | 70 % |
| Pixel 11 Pro⁷: keyboard shown, cold / warm (median) | **103 / 43 ms** | 144 / 94 ms | 152 / 65 ms | 130 / 78 ms | 138 / 71 ms |
| Pixel 11 Pro⁷: voice, word error rate | **3.1 %** tiny, **2.0 %** small | 4.0 %⁷ | 28.9 % | 3.7 % | no voice input |

<sub>¹ SwiftKey's typing numbers are the fresh copies on the Saga and the Pixel; the Note10+'s
copy was the owner's signed-in, personalised one (reported separately in the doc). ² Held-out
traces from the FUTO swipe dataset, which CleverKeys' model was trained on (other traces of it),
so this row favours CleverKeys; the synthetic rows are the neutral check. ³ 18 LibriSpeech clips
(353 words) played through the phone's own speaker, one phone at a time; the Saga's speaker and
microphone path is harder for every keyboard.
CleverKeys tiny / small = the 45 MB / 142 MB Moonshine voice pack. ⁴ Gboard shows no consent
screen; whether it transcribes on the phone or a server is Google's choice. ⁵ Two runs each on the
Note10+ and the Saga; on the Saga Gboard heard the audio (recorder active) but returned nothing
for 5–7 of 18 clips; SwiftKey, which dictates through Google's speech service, left 7 empty
there. The Pixel rows are full reruns after the two Pixels were moved apart (the earlier takes
overlapped other audio in the house; kept in the doc, not scored); Gboard and SwiftKey lost
words mostly at the start and end of clips. ⁶ The Pixel 8 Pro
(GrapheneOS, no Google account) had no system speech recogniser, which SwiftKey's voice needs:
Google's (`com.google.android.tts`) was installed and set as the default for its runs (two runs).
⁷ The maintainer's own phone (Android 17), added on 2026-12-21 and not pooled; its Gboard and
SwiftKey are its day-to-day copies. Its Gboard voice was measured after its new dictation sheet
was declined ("No thanks"). ⁸ The same paths drawn at half the speed; at normal speed the row
above. CleverKeys is level from twice as fast to twice as slow; the others drop on the slowest
swipes (doc: speed curve). ⁹ 30 sentences of tech words, slang and proper nouns (`chatgpt`,
`rizz`, `kubernetes`, …), Note10+ / Saga / Pixel 8 Pro pooled. 8 of the words are not in
CleverKeys' dictionary, and it never swiped them right; a slang and tech dictionary supplement
is an open item.</sub>

### Why CleverKeys?

Most keyboard apps do one thing well. CleverKeys does many things well:

- **Swipe + autocorrect + multi-language** — an on-device CTC decoder evaluates multiple language dictionaries per swipe, with contraction-aware autocorrect
- **Clipboard as a productivity tool** — not just history, but pinning, todos with status tracking, tags, inline editing, regex search, and media support (images/videos/PDFs)
- **Deep customization** — 208 short-swipe actions, Android intent launching, custom text macros, per-key gesture mapping, XML layout authoring
- **Power user essentials** — TrackPoint cursor, selection-delete, backspace undo, terminal key support, offline GIF packs
- **Auditable ML** — model architecture, training code, and datasets all public at [CleverKeys-ML](https://github.com/tribixbite/CleverKeys-ML)

### 📱 Works Everywhere — Including Termux
CleverKeys is the **only open-source keyboard with reliable swipe typing in Termux**. Other keyboards either disable gestures in terminals (FlorisBoard), produce corrupted output (HeliBoard), or don't work (FUTO). Commercial keyboards like Gboard and SwiftKey also disable swipe in Termux.

<div align="center">

# 📲 Install Options

<p align="middle">
    <a href="https://f-droid.org/packages/tribixbite.cleverkeys"><img alt="F-Droid" src="https://img.shields.io/badge/F--Droid-1976D2?style=for-the-badge&logo=f-droid&logoColor=white" height="60"/></a>
    <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22tribixbite.cleverkeys%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2Ftribixbite%2FCleverKeys%22%2C%22author%22%3A%22tribixbite%22%2C%22name%22%3A%22CleverKeys%22%2C%22preferredApkIndex%22%3A0%2C%22additionalSettings%22%3A%22%7B%5C%22includePrereleases%5C%22%3Afalse%2C%5C%22fallbackToOlderReleases%5C%22%3Atrue%2C%5C%22filterReleaseTitlesByRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22filterReleaseNotesByRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22verifyLatestTag%5C%22%3Atrue%2C%5C%22dontSortReleasesList%5C%22%3Afalse%2C%5C%22useLatestAssetDateAsReleaseDate%5C%22%3Afalse%2C%5C%22trackOnly%5C%22%3Afalse%2C%5C%22versionExtractionRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22matchGroupToUse%5C%22%3A%5C%22%5C%22%2C%5C%22versionDetection%5C%22%3Atrue%2C%5C%22releaseDateAsVersion%5C%22%3Afalse%2C%5C%22useVersionCodeAsOSVersion%5C%22%3Afalse%2C%5C%22apkFilterRegEx%5C%22%3A%5C%22%5C%22%2C%5C%22invertAPKFilter%5C%22%3Afalse%2C%5C%22autoApkFilterByArch%5C%22%3Atrue%2C%5C%22appName%5C%22%3A%5C%22CleverKeys%5C%22%2C%5C%22exemptFromBackgroundUpdates%5C%22%3Afalse%2C%5C%22skipUpdateNotifications%5C%22%3Afalse%2C%5C%22about%5C%22%3A%5C%22On-device%20gesture%20keyboard%20for%20Android%5C%22%7D%22%7D"><img alt="Obtainium" src="https://img.shields.io/badge/Obtainium*-0D47A1?style=for-the-badge&logo=data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAADAAAAAwCAYAAABXAvmHAAAACXBIWXMAAAsTAAALEwEAmpwYAAADHklEQVR4nO2ZzWsTQRjGf9GDiOLRkxcPgiehoHjxIHgQPPlx8SJ40NqD4EXwIPgH+Ad4EAQFPQiiB0FRET0IYgtFba3VNmljk93ZnZ3ZeWeyE9I0aZKd2drsh0+ysMO+z/vOzM7uzgYCBAi0fRUHpgE/cFygJrAMfAOuA4teBxDx9Z/5Qgf4ARwCfgHXgL/9CmLQw/OeFR6Ao8AqcBlY6zeCdoIoB5YB94EIcAX4028gmj2AWsBH4CmwF7gIbOy3ALT6Au8ALIDpwJLXIBptFqAK/AbmgCngKrDR6wAyXb7QB8BTYD9wDtjidQCZLl/oI+AZcAC4DGz2OoBMly/0CfAcOABcALZ5HUCmyxf6BHgJHATOA9u9DuD8s+X5wfcJ8Bo4BJwFdngdwP5ny/MX3ifAW+AwcArY7XUA588tz1+4jwE/gaPACeBwvwFYAbR7fgPtBN4Dh4HjwFGvA5gAbPf5GYo7Ae+AI8DxfgMwAFi+0M/QnQJ4DxwBjvUbgAHA8oW+g64dwAfgGHC83wAMAJYv9CN0JwE+AseBE/0GYACwfKGfoTsD8Ak4AZzoNwADgOUL/QLdKYCvwAngRL8BGAAsX+gX6M4CfAFOAif7DcAAYPlCv0N3DuAbcAI42W8ABgDLF/odunMA34GTwMl+AzAAWL7Qn9CdB/gBnAJO9RuAAcDyhf6C7gLAT+AUcKrfAAwAli/0N3QXAX4Bp4HT/QZgALB8ob+huwjwGzgNnO43AAOA5Qv9A90lgD/AaeB0vwEYACxf6F/oLgP8BU4Dp/sNwABg+UL/QXcZ4B9wGjjTbwAGAMsX+h+6KwD/gTPAmX4DMAAYX+hOAqwAZ4Ez/QZgfKE7BbAKnAXO9BuA8YXuNMA6cBY4028AxhfaU4DrAeeAc14HML7Q/Q9o7E8DngecAc55HcD4QjcBeA44B5z3OoDxhe4k4CLwHDgHnPc6gPGF7mTgJeA5cB644HUA4wvdKcArwAvgPHDB6wDGF7pTgdeAF8AF4KLXAYwvdKcBbwAvgQvARa8DGF/oTgfeAl4BF4BLXgcIEGB79Q8cPxXm8tdVtgAAAABJRU5ErkJggg==&logoColor=white" height="60"/></a>
    <a href="https://github.com/tribixbite/CleverKeys/releases/latest"><img alt="GitHub" src="https://img.shields.io/badge/GitHub_APK-238636?style=for-the-badge&logo=github&logoColor=white" height="60"/></a>
</p>

<sub>*Recommended — Obtainium pulls directly from GitHub releases, avoiding F-Droid's typical 24-48 hour update delay.</sub>

<sub>**Adding CleverKeys to Obtainium by hand** (instead of the badge): paste `https://github.com/tribixbite/CleverKeys` and switch on **"Verify the 'latest' tag"** before tapping Add. Without it Obtainium reads only the newest 100 GitHub releases, which are all development pre-releases, and reports "Could not find a suitable release".</sub>

<sub>**Verify your install.** Every channel (F-Droid, Obtainium, GitHub) ships the same APK, signed by one key. Its certificate SHA-256 is<br><code>3c70de8852fca5bb279c9998d558ea7606131f1f937af35cc943eee1aedfb97e</code><br>Check it once after the first install with <a href="https://github.com/soupslurpr/AppVerifier">AppVerifier</a> (package <code>tribixbite.cleverkeys</code>) or <code>apksigner verify --print-certs CleverKeys-*.apk</code>. Android then refuses any update signed by a different key.</sub>

# 🎨 Extensive Theme Engine

</div>

CleverKeys features one of the most powerful keyboard theme engines available:

### Built-in Themes (36: 18 classic + 18 decorative)
- **CleverKeys Dark** — Deep purple with silver accents (default)
- **CleverKeys Light** — Silver keys with purple accents
- **Neon Electric Blue / Hot Pink / Cyberpunk** — Vibrant neon aesthetic
- **ePaper / ePaper Black** — High contrast e-ink styles
- **Jungle** — Tropical teal theme
- **Everforest Light** — Soft green nature theme
- **Monet (Auto)** — Material You dynamic colors
- **Dark / Light / Black / Alt Black** — Classic options
- And many more...

### DIY Theme Creator
Build your own themes on-the-fly with full control over:
- **Key Colors** — Default, Activated, Locked, Modifier, Special
- **Label Colors** — Primary, Sub-label, Secondary labels
- **Border Colors** — Full border customization
- **Trail Effects** — Swipe trail color and style

<p align="center">
    <img src="./docs/screenshots/theme-manager.png" width="24%" />
    <img src="./docs/screenshots/theme-dark-selected.png" width="24%" />
    <img src="./docs/screenshots/Screenshot_20251205_063059_CleverKeys (Debug).jpg" width="24%" />
    <img src="./docs/screenshots/Screenshot_20251205_032954_Samsung Notes.jpg" width="24%" />
</p>

<div align="center">

# ✨ Features

</div>

### 🧠 Swipe Typing & Autocorrect
- **CleverKeys-trained CTC model** (2.9MB) trained from scratch on MIT-licensed real swipe data
- **Two selectable swipe engines** — CTC (default): the 7 bundled Latin languages on any full a–z Latin layout via a 2.9 MB CleverKeys-trained model scoring 89.3% top-1 on a 2,400-swipe held-out English benchmark, plus 6 non-Latin languages (ru, uk, bg, mk, el, he) on their own per-script encoders, plus any imported Latin pack that is a–z-typeable; and geometric (layout-agnostic, no ML model), used when CTC prerequisites are unavailable — including Turkish, whose dotless `ı` has no a–z spelling
- **Sub-200ms predictions** with XNNPACK hardware acceleration
- **Autocorrect with contraction support** — "dont" to "don't", "im" to "I'm"
- **Swiped contractions rank by how often they are written** — on real recorded swipes, they're comes first 22 of 39 times (was 4), and French elisions such as d'être, qu'il and l'état are offered beside their look-alikes
- **Full inference control** — beam width, length normalization, pruning, early stopping
- **Next-word prediction (on by default)** — built-in phrase suggestions before you type a letter, with optional personalized learning and tap-to-chain
- **Suggestion transparency** — long-press any suggestion to see which engine produced it and its full score breakdown; optional per-origin markers
- **100% on-device** — works in airplane mode, no cloud anything

Optional **continuous multiword swipe**: enable it in Swipe Typing settings, then dwell
inside the spacebar between words. It defaults off;
pending words stop when editor/session ownership changes. See the
[swipe guide](docs/wiki/typing/swipe-typing.md) and
[assignment guide](docs/wiki/customization/per-key-actions.md) for behavior and limits.

### 🌍 Multi-Language with Hot-Swap
- **21 swipe languages** — 7 bundled, 14 downloadable packs
- **Primary + secondary language** — both dictionaries are evaluated per swipe
- **Instant language switch** — toggle between languages without reloading
- **Per-language custom dictionaries** — add words, adjust frequency weights, disable entries
- **Smart contractions** — language-aware handling across English, French, and more
- **Swiss spelling for German** — an ss-for-ß switch for suggestions, swipes and Dictionary Manager

### 🎙️ Voice Input (on device, opt-in)
- **Offline dictation** — a Voice input key (Extra Keys) or the `voice_input` command types what you say; the newest words stay underlined until the model confirms them
- **Opt-in voice pack** — import `voicepack-moonshine-v2-tiny-en.zip` (English, Moonshine v2 tiny streaming, MIT, ~45 MB) or the more accurate `voicepack-moonshine-v2-small-en.zip` (~142 MB) once from the [`langpacks` release](https://github.com/tribixbite/CleverKeys/releases/tag/langpacks); nothing of the model ships in the APK
- **Microphone only when you turn it on** — the permission is requested only when you enable voice input or import a pack; audio is never stored and never leaves the device
- **Safe everywhere** — terminals and remote-desktop fields get confirmed words only, appended; password fields refuse voice input
- See the [voice input guide](docs/wiki/typing/voice-input.md)

### 📋 Clipboard System
As an IME, CleverKeys has legitimate clipboard access that other apps don't:
- **Unlimited history** — configurable by count or storage size, persistent across reboots
- **Pinned entries** — save important clips with drag-and-drop reordering
- **Built-in todo list** — track items with active/planned/completed status and tags
- **Inline editing** — edit any clipboard entry directly in the panel; an edit that matches another History entry merges into it, and text cut or copied while editing stays on the clipboard
- **Size limits** — a clip over the maximum item size is refused with a message naming its size
- **Regex search** — VSCode-style `.*` toggle, glob shorthand, full regex power
- **Media clipboard** — images, videos, PDFs with thumbnail previews
- **Tags** — organize pinned and todo entries with custom tag labels
- **Size filter** — filter history by entry size and delete all matching entries after a confirmation
- **Clear OS clipboard** — an assignable command that clears only Android's current clip; saved history stays (#168)
- **Export/Import** — JSON (text) or ZIP (full backup with media); a backup names any section it had to leave out

### 🎮 Offline GIF Panel
- **No internet permission** — GIF packs imported via file picker, not downloaded
- **FTS4 search** — find GIFs by keyword with compound word fallback
- **Category browsing** — 17 emotion categories + recently used
- **Community packs** — import ZIP packs from Discord or build your own

### 🎯 208 Short Swipe Actions
Assign custom actions to any key's 8 swipe directions:
- **246 built-in commands** — navigation, editing, clipboard, function keys, special chars
- **Custom text macros** — email addresses, signatures, code snippets, emoji sequences
- **Explicit dynamic templates** — clipboard, selection, UUID and cursor tokens in per-key or popover assignments; ordinary text stays literal
- **Verified apostrophe suffix commands** — append exact `'s` or `'` to the last verified word, with suffix-only undo and owned learning replacement
- **Android intents** — launch any app, system settings, maps, browser
- **Visual feedback** — custom icons displayed as sublabels on keys
- **Import/Export** — share customizations as JSON profiles
- **Subkey popover** — hold a text key to open a 3×3 grid of its subkeys, slide and release to type or run one; empty and assigned slots open assign/edit screens
- **Minimize** — `minimize_bar` and `minimize_fab` commands shrink the keyboard to a strip or a floating button (#175)

### 🖱️ Cursor & Text Control
- **TrackPoint navigation** — IBM/Lenovo-style joystick cursor on nav key (hold to activate)
- **Selection-Delete** — hold backspace + swipe to highlight text, release to delete
- **Backspace undo** — press backspace after autocorrect to revert to original word
- **Arrow keys** — full cursor control with shift-select support

### 🔒 Privacy First
- **Zero network permissions** — literally cannot phone home
- **Microphone only on opt-in** — voice input is off by default; the microphone is requested only when you turn it on, and audio is recognised on the device and never stored
- **No analytics, telemetry, or cloud sync**
- **One-switch learning control** — "Learn From My Typing" gates ALL on-device learning (phrases, word usage, selection adaptation, swipe traces); turning it off stops recording AND stops using what was learned, with a one-tap forget
- **Learned-data manager** — browse and delete individual learned phrases and words, per language
- **Incognito-field aware** — honors apps that request no personalized learning (e.g. browser private tabs), and no word pair is learned across apps, text boxes or private tabs
- **Corrections are unlearned** — a word you delete or retype takes its learning and word pairs with it
- **No learning in terminals or remote-desktop fields**
- **Password manager privacy** — exclude clipboard from 1Password, Bitwarden, KeePassDX, etc.
- **Open source = auditable**

### ⌨️ 88 Keyboard Layouts
- QWERTY, AZERTY, QWERTZ, Dvorak, Colemak, and programming layouts
- International layouts for 30+ languages
- Full XML customization with 8 sublabels per key
- Ctrl/Meta/Fn keys for Termux; terminal apps are detected automatically, and more can be added by package ID (Settings → Advanced)
- Swipe up on Shift for Caps Lock and on Ctrl to lock Ctrl; 123+ is on Ctrl's bottom-right corner
- Phone-number fields use the same compact grid as 123+

### 🎨 35+ Themes with DIY Creator
- Material You (Monet), Rose Pine, Everforest, Cobalt, ePaper, and more
- Full control: key colors, label colors, borders, swipe trail effects
- Dark and light variants for every theme

<div align="center">

# 🌍 Multi-Language Swipe Typing

</div>

CleverKeys supports swipe typing in **21 languages** with intelligent multi-language features:

> ℹ️ **Current swipe-typing scope** — The default **CTC** engine covers three
> groups:
>
> - the **7 bundled Latin languages** (English, French, German, Spanish,
>   Italian, Portuguese, Swedish) on any Latin layout that has all 26 letters
>   (QWERTY, AZERTY, QWERTZ, Dvorak, Colemak, …);
> - **6 non-Latin languages via script routing** — Russian, Ukrainian,
>   Bulgarian and Macedonian (Cyrillic), Greek, and Hebrew — each on its own
>   layout, alphabet and encoder, after you import that language's pack;
> - any **imported Latin pack whose vocabulary is a–z-typeable** (Dutch,
>   Indonesian, Malay, Tagalog and Swahili all measure 100% projectable).
>
> **Turkish is the deliberate exception**: dotless `ı` has no a–z spelling, so a
> quarter of the vocabulary — and a sixth of its thousand most frequent words —
> would be unswipeable under CTC. Turkish is served by the **geometric** engine
> instead, which decodes over the board's real keys. **Persian** (Arabic script,
> no per-script CTC encoder) is served by the geometric engine the same way on
> the Persian PC layout once `langpack-fa.zip` is imported, and **Arabic**
> (experimental) on the Arabic PC layout once `langpack-ar.zip` is imported. Geometric remains the
> automatic fallback when CTC prerequisites are unavailable. Successful decoding
> still requires a usable dictionary, supported letter geometry and a valid trace.
> The **Prediction Engine** setting chooses whether CTC is used. Tap typing
> remains available independently of swipe support.
>
> **Evidence tiers, stated honestly.** Only English, French, German and Spanish
> have their own measured accuracy bar. Italian, Portuguese and Swedish are
> *provisional* — enabled on the frequency-scale evidence they share with
> French/German/Spanish, never measured on their own. Russian is
> *validation-tier only*. Greek, Ukrainian, Bulgarian, Macedonian, Hebrew and
> every imported pack have **no real-swipe probe at any tier** — no accuracy
> number is quoted for them anywhere, and any figure you see for
> English/French/German/Spanish does not apply to them.
>
> The QWERTY-only ONNX transformer that used to be the default was removed in
> v2.0.0 (issue [#9](https://github.com/tribixbite/CleverKeys/issues/9) is
> resolved by that removal: no layout is swipe-disabled any more).

### Bundled Languages (7)
Included in the APK — no additional download required. All dictionaries are
built by the one-pass evidence classifier (`scripts/build_wordlist.py`):
frequency-ranked wordfreq candidates vetted by spellchecker/AOSP-LatinIME
oracles with typo/foreign-word negative filters (see the oracle-tier notes).

| Language | Code | Dictionary Size | Oracle tier |
|----------|:----:|---------------:|-------------|
| English | en | 98,140 words | A (hunspell + aspell + NLTK + pyspell + AOSP) |
| Spanish | es | 50,000 words | A (aspell + pyspell + AOSP) |
| French | fr | 40,000 words | A (hunspell + aspell + pyspell + AOSP) |
| Portuguese | pt | 40,000 words | B (pyspell + AOSP pt_BR∪pt_PT) |
| Italian | it | 40,000 words | B (pyspell + AOSP) |
| German | de | 40,000 words | A (aspell + pyspell + AOSP) |
| Swedish | sv | 40,000 words | C (AOSP only) |

### Downloadable Language Packs (24 packs, 21 languages)
Switch on **Settings → 🌐 Multi-Language → Enable Multi-Language** first (the
import button only shows while it is on), then import via **Import Pack**; download prebuilt
zips from the [langpacks release](https://github.com/tribixbite/CleverKeys/releases/tag/langpacks)
(the same files live in [`scripts/dictionaries/`](./scripts/dictionaries/)):

| Language | Code | Dictionary Size | Oracle tier / source |
|----------|:----:|---------------:|----------------------|
| Dutch | nl | 40,000 words | A (hunspell + pyspell + AOSP) |
| Russian | ru | 50,000 words | A (hunspell + pyspell + AOSP) |
| Ukrainian | uk | 50,000 words | D (negatives-only) |
| Greek | el | 39,860 words | C (AOSP only, curated down from 46,306) |
| Bulgarian | bg | 35,027 words | D (negatives-only; wordfreq corpus ceiling) |
| Macedonian | mk | 50,000 words | D (negatives-only) |
| Hebrew | he | 50,000 words | C (AOSP oracle) |
| Persian (experimental) | fa | 50,000 words | Leipzig + wordfreq blend, Lilak oracle (22 % half-space compounds); no native-speaker review yet |
| Arabic (experimental) | ar | 50,000 words | wordfreq, Ayaspell build-time oracle; geometric swipe only (like Persian), Arabic PC layout recommended; no native-speaker review yet ([eval](docs/eval/2026-12-06-arabic-langpack.md)) |
| Turkish | tr | 40,000 words | C (AOSP only) |
| Indonesian | id | 28,637 words | D (negatives-only; corpus ceiling ~31k) |
| Malay | ms | 25,861 words | D (negatives-only; corpus ceiling ~28k) |
| Tagalog | tl | 27,922 words | D (negatives-only; corpus ceiling ~30k) |
| Swahili | sw | 20,000 words | Swwiki — Swahili Wikipedia word list (no wordfreq data) |

Packs for the bundled languages (es fr de it pt sv) plus English corpus
variants (opensubtitles-full / opensubtitles-50k / wordfreq) are also
prebuilt alongside them — 24 zips in total. (The former `en-norvig-50k` variant
was withdrawn on 2026-09-26: its counts derive from Google Web 1T, which carries
no redistribution grant.)

**Data sources & licences.** Word lists are adapted from
[wordfreq](https://github.com/rspeer/wordfreq) (CC BY-SA 4.0; most packs),
[FrequencyWords](https://github.com/hermitdave/FrequencyWords) / OpenSubtitles
(CC BY-SA 4.0; the `en-opensubtitles*` variants) and
[Swwiki](https://kevindonnelly.org.uk/swahili/swwiki/) (CC BY-SA 3.0 → 4.0;
Swahili), Leipzig Corpora Collection counts (CC BY 4.0; Persian), with the AOSP
LatinIME word lists, Lilak (Apache-2.0; Persian) and the Ayaspell Arabic hunspell
dictionary (GPL-2.0+/LGPL-2.1+/MPL-1.1; Arabic, build-time only: no Ayaspell data is in the
pack) as inclusion oracles; the packs are distributed under GPL-3.0-only. Every zip carries a
`NOTICE.txt` and `license` / `attribution` / `source` manifest keys; full text
in [`NOTICE`](./NOTICE).

### Multi-Language Features

**Primary + Secondary Language**
- Set your primary language for main typing
- Add a secondary language for automatic detection
- Both dictionaries are evaluated simultaneously
- Best prediction selected automatically per swipe

**Smart Accent & Punctuation Insertion**
- Automatic accent marks for languages that need them (café, naïve, señor)
- Language-aware punctuation (Spanish ¿¡, French « », German „")
- Proper handling of contractions across languages

**Per-Language Dictionary Manager**
- Separate tabs for each active language
- View word frequencies and dictionary statistics
- Add custom words per language
- Import/export language-specific word lists

### Creating Custom Language Packs

You can create dictionaries for any language using the included Python scripts:

```bash
# Navigate to scripts directory
cd scripts/

# Install prerequisite
pip install wordfreq

# Option 1: Evidence-classifier build for a configured language (recommended)
python build_wordlist.py --lang fr          # report mode: classification + review files
python build_wordlist.py --lang fr --write  # regenerate fr_words.txt + CKDT binary
python build_all_languages.py --lang fr     # + unigrams + langpack zip

# Option 2: Raw wordfreq build for a language without a LANG_CONFIG entry.
# --input is a WORD LIST, one entry per line (optionally "word<TAB|SPACE|,>frequency");
# raw prose (e.g. a Wikipedia dump) is not tokenized — make a word list first.
python get_wordlist.py --lang xx --output xx_words.txt --count 50000
python build_langpack.py --lang xx --name "MyLang" --input xx_words.txt --use-wordfreq --output langpack-xx.zip

# Option 3: Build from your own word list: one entry per line, either "word",
# "word,frequency", "word<TAB>frequency" or "word frequency" (integer or decimal)
python build_dictionary.py --lang xx --input my_words.csv --output my_lang.bin
python build_langpack.py --lang xx --name "MyLang" --dict my_lang.bin --output langpack-xx.zip \
    --license CC-BY-4.0 --attribution "My corpus, (c) Me, CC BY 4.0" --source https://example.org
# (build_langpack.py refuses to build a pack whose data source it cannot name —
#  pass --data-source for a known upstream, or --attribution/--license/--source for your own)

# Option 4: Batch build every configured language (all except frozen en)
python build_all_languages.py
```

**Script Details:**
- `build_wordlist.py` — One-pass evidence classifier (all configured languages; per-language oracles/bands in its `LANG_CONFIG`)
- `build_all_languages.py` — Orchestrates classifier → unigrams → langpack per language
- `build_langpack.py` — Creates deterministic .zip language packs, with licence metadata + `NOTICE.txt` (`--repack` adds them to an existing pack without touching its payload)
- `build_dictionary.py` — Builds the CKDT V2 binary dictionary from word lists
- `get_wordlist.py` — Extracts top N words from wordfreq for a language

Language packs are simple .zip files containing:
- `dictionary.bin` — CKDT V2 binary dictionary (accent-normalization map + frequency ranks)
- `manifest.json` — Metadata (language code, name, version, word count, the model block below, and `license` / `attribution` / `source`)
- `NOTICE.txt` — Attribution, licence and change note for the pack's third-party word data
- `unigrams.txt` — Top-5k word list for automatic language detection
- `contractions.json` — Apostrophe/elision mappings (languages that use them)
- `model.onnx` — CTC swipe encoder, for the non-Latin scripts only (ru, el, uk, bg, mk, he)

(Older packs may also contain a `prefix_boost.bin`; the importer still accepts it, but nothing has read it since the neural engine was removed in v2.0.0, and new packs do not include one.)

The six script packs carry their own swipe model. Those languages can only swipe-decode with
their pack installed anyway, so shipping the graph in the APK cost every other user ~3 MB they
could never reach. The app pins each model's SHA-256 and refuses to load a pack model that is
not byte-identical to what it pins, so nothing untrusted is ever handed to the ONNX runtime; a
mismatch is treated as "no model" and swipe falls back to the geometric engine.

**Pre-built Language Packs:**
Download from the [langpacks release](https://github.com/tribixbite/CleverKeys/releases/tag/langpacks), or grab them from [`scripts/dictionaries/`](./scripts/dictionaries/) when working from a checkout.

<div align="center">

#

<img src="./docs/banners/social_preview.png" width="99%" />

# 📖 Documentation

</div>

- **[User Guide Wiki](https://tribixbite.github.io/CleverKeys/wiki/)** — 46-page comprehensive documentation
- **[Feature Specifications](./docs/specs/)** — Technical documentation for developers
- **[Changelog](./CHANGELOG.md)** — Version history and release notes
- **[Roadmap](./ROADMAP.md)** — Planned features and development path
- **[Translating](./TRANSLATING.md)** — Help translate the app: review your language or fix a string, no git needed

<div align="center">

# 📚 Tech Stack & Open-source Libraries

</div>

- Minimum SDK level 24 (Android 7.0+)
- [Kotlin](https://kotlinlang.org/) based — 100% Kotlin, zero Java
- [ONNX Runtime](https://onnxruntime.ai/) — Microsoft's cross-platform inference engine
- [Kotlin Coroutines](https://github.com/Kotlin/kotlinx.coroutines) — Asynchronous processing
- [Flow](https://kotlin.github.io/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines.flow/) — Reactive data streams
- [Material 3](https://m3.material.io/) — Google's latest design system

<div align="center">

# 🔧 Building from Source

</div>

### Requirements
- Android SDK Platform 34 (compileSdk 34; minSdk 24)
- Gradle 8.10.2 (repository wrapper)
- Kotlin 2.0.0
- JDK 17

### Commands
```bash
# Clone repository
git clone https://github.com/tribixbite/CleverKeys.git
cd CleverKeys

# Debug build
./scripts/gradle-guard.sh assembleDebug

# Run tests
./scripts/gradle-guard.sh runPureTests runMockTests

# APK location
# build/outputs/apk/debug/CleverKeys-v2.0.0-<abi>.apk
```

### Termux Users
Use the included build script which handles ARM64-specific AAPT2:
```bash
./build-on-termux.sh
```

<div align="center">

# 🧠 The ML Model

</div>

CleverKeys decodes swipes on-device with a CTC model:

| Component | Details |
|-----------|---------|
| Architecture | Convolutional/recurrent encoder emitting per-frame character distributions |
| Input | Swipe trajectory (x, y, velocity, acceleration) plus the live key geometry — the model is layout-agnostic |
| Decoding | Pure-JVM Viterbi trie beam over the merged per-language lexicon |
| Format | ONNX (cross-platform, optimized inference) |
| Runtime | ONNX Runtime 1.21.1 with XNNPACK acceleration |
| Total Size | 2.91 MB (encoder only — decoding is on the CPU, in Kotlin) |

A layout-agnostic geometric (SHARK2-style) decoder requires no ML model and is used
when CTC prerequisites are unavailable. Dictionary and letter-geometry requirements
still apply; Bangla tap layouts do not yet establish Bangla swipe support.

Training code, model architecture, and datasets: **[CleverKeys-ML](https://github.com/tribixbite/CleverKeys-ML)**

<div align="center">

# ☕ Buy me a coffee

This application is completely free and open source. If you want to support continued development, you can send a donation via the methods below (the app's Settings → Support CleverKeys card links the first two):

[![Ko-fi](https://img.shields.io/badge/Ko--fi-one--time_tip-FF5E5B?style=for-the-badge&logo=ko-fi&logoColor=white)](https://ko-fi.com/tribixbite)
[![Liberapay](https://img.shields.io/badge/Liberapay-recurring-F6C915?style=for-the-badge&logo=liberapay&logoColor=black)](https://liberapay.com/tribixbite)

| </br> ![Solana](https://img.shields.io/badge/Solana-9945FF?style=for-the-badge&logo=solana&logoColor=white) <br/> <br/> `triQem2gDXHXweNceTKWGfDfN6AnpCHmjR745LXcbix` <br/> <br/> |
|:--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------:|

</div>

<div align="center">

# ❤️ Credits & Acknowledgments

</div>

### Unexpected Keyboard
CleverKeys began as a fork of [Unexpected Keyboard](https://github.com/Julow/Unexpected-Keyboard) by Jules Aguillon ([@Julow](https://github.com/Julow)). The original is an excellent, highly customizable keyboard with support for 100+ layouts.

Our projects have since diverged significantly:
- Complete rewrite from Java to Kotlin with coroutines and Flow
- On-device gesture typing (CTC ONNX model + geometric decoder)
- Full clipboard system (unlimited history, pinning, todos, tags, inline editing, regex search, media)
- Offline GIF panel with FTS4 search
- Multi-language simultaneous prediction with per-language dictionary management
- Autocorrect with contraction support
- About 8,800 automated tests: 4,303 pure JVM and 2,787 MockK tests at `30f02f3f`, plus the 1,710-test instrumented suite, run 2026-11-28 on a Saga (API 34) at `46762093` (1,706 passed; the 4 failures were test-environment issues)

If you want a lightweight keyboard without gesture typing, we recommend the original Unexpected Keyboard.

### Swipe Model Research
- **[Neural Swipe Typing](https://github.com/proshian/neural-swipe-typing)** by [@proshian](https://github.com/proshian) — Initial architecture inspiration
- **[How We Swipe](https://github.com/nicosio2/how-we-swipe)** — Research paper and dataset on swipe behavior
- **[FUTO Swipe Dataset](https://huggingface.co/datasets/nicosio2/FUTO-swipe-dataset)** — Hugging Face dataset

<div align="center">

# ⭐ Star History

<a href="https://star-history.com/#tribixbite/CleverKeys&Date">
 <picture>
   <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=tribixbite/CleverKeys&type=Date&theme=dark" />
   <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/svg?repos=tribixbite/CleverKeys&type=Date" />
   <img alt="Star History Chart" src="https://api.star-history.com/svg?repos=tribixbite/CleverKeys&type=Date" />
 </picture>
</a>

# 📢 Support

</div>

- **Issues**: [GitHub Issues](https://github.com/tribixbite/CleverKeys/issues)
- **Discussions**: [GitHub Discussions](https://github.com/tribixbite/CleverKeys/discussions)
- **Security**: See [SECURITY.md](SECURITY.md)

<div align="center">

# ⚖️ License

```
CleverKeys - Gesture Keyboard for Android
Copyright (C) 2024-2026 tribixbite

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.
```

Third-party notices: [`NOTICE`](./NOTICE); the licence texts it cites: [`LICENSES/`](./LICENSES/).
Both are also in the app, under Settings → Help & FAQ → Open-source licenses.

</br>
</br>

<em>Built with Kotlin, ONNX, and a commitment to privacy.</em><br/>
<em>Developed in Termux on Android.</em><br/><br/>
🦝✨

</div>
