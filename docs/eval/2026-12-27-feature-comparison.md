# Feature comparison with other keyboards (2026-12-27)

Backs the feature table in the README. Two parts: what each project's source says, and a test of swipe
typing in Termux on a phone.

## Swipe typing in Termux, tried on a phone

Solana Saga, Android 14, Termux 0.118.3 with its default settings. The same five generated swipes (hello,
keyboard, water, people, the), first in an ordinary text field, then at an empty Termux prompt. One run each:
this shows whether it works, not how accurate it is.

| Keyboard | Ordinary field | Termux | The prompt after five swipes in a row |
|---|---|---|---|
| CleverKeys 2.0.0 (build `43b1a71d6`) | 4/5 (`help` for hello) | 4/5 (same miss) | `help keyboard water people the `: each word at once, with its space |
| FUTO Keyboard 0.1.30 | 4/5 (`help` for hello) | 4/5 (same miss) | `helpkeyboardwaterpeoplethe`: at once, no spaces |
| HeliBoard 4.2 with Google's gesture library | 5/5 | 5/5, the last one late | `hellokeyboardwaterpeople`: no spaces; the last word is invisible until the next swipe or space |
| AnySoftKeyboard 1.14-r1, gesture typing switched on | 5/5 | 5/5, the last one late | ` hello keyboard water people `: spaced; the last word is invisible until the next swipe or space |
| Gboard 18.8.4 | 5/5 | 0/5 | `odree`: one letter per swipe |
| FlorisBoard 0.5.2 | 0/5 | not run | Its settings say glide typing "is currently not available" |

- Unexpected Keyboard has no swipe typing. SwiftKey was not tested.
- HeliBoard needs the user to load a closed library file; AnySoftKeyboard needs "Enable gesture-typing [BETA]".
- The README used to say that CleverKeys is the only open-source keyboard with reliable swiping in Termux,
  citing [termux-app #3941](https://github.com/termux/termux-app/issues/3941). That issue names no keyboard, and
  the repeated word it describes did not appear with any of these. What only CleverKeys did here is insert every
  word at once and spaced.

## Features, from the source

Read at the commits below; permissions were read from the release APKs. "No" means no such code was found in the
relevant files or by search. The cells for Gboard and SwiftKey come from help pages and press only, so the README
leaves those two out of the feature table.

| Repo | Commit read | Latest release |
|---|---|---|
| HeliBorg/HeliBoard | 106386356f0ff5b13ab6617bca4d1cea4d9513e6 (2026-11-15) | v4.2 |
| futo-org/android-keyboard | 0e0389a7959de1de8ab21baf5bd316be4d8c3056 (2026-12-24) | 0.1.30 |
| florisboard/florisboard | 9093de6d931686152ad0570b82fe5cbde10bd8cb (2026-12-22) | v0.5.2 stable, v0.6.0-alpha02 |
| AnySoftKeyboard/AnySoftKeyboard | 97d9e0e2f38d57286a1c1406aaf8961c88050e47 (2026-12-25) | 1.14-r1 |
| Julow/Unexpected-Keyboard | 6397c98f87cb264d866cc56ab988b62c443c4d36 (2026-12-27) | 2.2.1 |


Path prefixes: H=heliboard/app/src/main/java/helium314/keyboard, F=futo/java/src/org/futo/inputmethod,
K=floris/app/src/main/kotlin/dev/patrickgold/florisboard, A=ask/ime/app/src/main/java/com/anysoftkeyboard, S=uk/srcs/juloo.keyboard2


| Feature | HeliBoard | FUTO | FlorisBoard | AnySoftKeyboard | Unexpected | Gboard [D] | SwiftKey [D] |
|---|---|---|---|---|---|---|---|
| 1b Swipe in visible-password text fields | no | no | unknown | partial: detector may stay loaded | no | unknown | no in fields without predictions |
| 2 GIF panel | no | no | no | partial: key opens another app's picker | no | yes | yes |
| 2b GIF offline | no | no | no | no | no | unknown (search presumably online) | unknown (search presumably online) |
| 3 Clip history / pins | yes | yes | yes | partial: history, no pins | yes | yes | yes |
| 3 Clip search | no | yes | partial: type filter only | no | no | unknown | unknown (third-party claim only) |
| 3 Regex search | no | no | no | no | no | unknown | unknown |
| 3 Edit entry in panel | no | no | no | no | no | unknown | partial: shortcut field editable |
| 3 Merge entries / tags / to-do | no | no | no | no | no | unknown | unknown; a Microsoft To Do toolbar button shipped in 2021, not on today's toolbar help page |
| 3 Images / video / PDF | yes: any file type | partial: images | partial: images+video | no | no | partial: images | partial: images |
| 3 Copy bypassing Android clipboard | no | no | yes: internal clipboard option (default off) | no | no | unknown | unknown |
| 3 Limits | age setting up to unlimited; size cap | 25 items / 72 h / 40 MB default, adjustable | 20 items / 20 min auto-clean defaults, adjustable | ~15 | 6 items, 5 min default | 1 h unpinned (longer in beta) | 1 h unpinned |
| 4 Text macro on a key | partial: text only, layout editor | partial: text only, YAML | unknown | partial: pre-written text popups | yes: text and key sequences | unknown | unknown |
| 4b Typed shortcuts | yes | yes | partial: stored, but no suggestions produced | yes: abbreviations | no | yes | yes: from clipboard |
| 5 Rebind per-key swipe/long-press in app UI | partial: layout text editor, toolbar keys | partial: long-press order, YAML | partial: board-wide swipes, Fn key | partial: board-wide gestures | partial: paste XML; "add keys" list | unknown | unknown |
| 5b Rebind from keyboard while typing | no | no | no (toolbar buttons only) | no | no | unknown (toolbar order only seen) | unknown (toolbar order only seen) |
| 6 Commands on keys | yes: undo, select word, word move; UI for toolbar, codes for keys | partial: action key/toolbar UI; YAML for keys | partial: gestures, toolbar | partial: gestures | yes: XML or add-key list | unknown | unknown |
| 6b Launch app / intent | partial: 3 fixed broadcasts | no | no | no | no | unknown | unknown |
| 7 Per-key swipe characters | no (long-press) | partial: 8 directions, layout file only | partial: flick work on main, not in a release | no (long-press) | yes: 8 directions | partial: down only (Flick keys) | unknown |
| 8 Animated background | no | partial: engine only, no import route found | yes: GIF background via theme | no | no | unknown | unknown (iOS yes) |
| 8b In-app theme editor | yes | yes | yes | no | no | partial: photo/colour | partial: photo |
| 9 Tunable autocorrect | yes: confidence | yes: LM strength + threshold | no autocorrect | yes: aggressiveness levels | partial: on/off | unknown | unknown |
| 9b Explains a suggestion | partial: debug mode shows dictionary/scores | no | no | no | no | unknown | unknown |
| 10 Backup | yes | yes | yes | yes | no | partial: dictionary export | partial: cloud, learned words + themes; not settings/clipboard |
| 10b Encrypted backup | no | no | no | no | no | unknown | partial: account service described as encrypted |
| 11 Offline dictation built in | no | yes | no | no | no | yes: language download | unknown (sent to Microsoft by default) |
| 12 TalkBack for keys | yes | yes | unknown: no explicit support | no (open bug: keys unusable) | no | yes | yes (Explore by Touch) |
| 13 Swipe on non-QWERTY | yes, closed Google library user must add | yes, English only | partial: v0.5.2 yes; off on main | yes | no swipe typing | unknown | unknown |
| 13b Engine source / training code | closed / none | source-available, non-commercial / training code not found; dataset and paper public | open / statistical, none needed | open / algorithmic, none needed | n/a | closed | closed |
| 14 One-handed / split / floating | yes / yes / yes (4.0+) | yes / yes / yes | yes / no / alpha only | yes / yes / no | no / yes / no | yes / yes (large or landscape) / yes | yes / yes / yes |
| 14b Minimise to floating button | no | no | no | no | no (Quick Settings tile exists) | unknown | unknown |
| 15 INTERNET permission in release | no | no | no | no | YES in 2.2.1; removed on main | yes (Exodus) | yes (Microsoft page) |
| 16 Space-bar cursor | yes, + touchpad mode | yes | yes | yes | yes | yes | yes |
| 16b Trackpoint/joystick | partial: touchpad mode, D-pad | partial: arrow panel | no | no | no | unknown (teardown only) | unknown |


### Swipe typing in terminals: what the code decides
Termux sends TYPE_NULL (0). With `enforce-char-based-input` it sends VISIBLE_PASSWORD|NO_SUGGESTIONS with no text class.
- HeliBoard: H/keyboard/internal/GestureEnabler.java:18-23 (main dictionary, field not password, user setting, no touch exploration). Password test H/latin/utils/InputTypeUtils.java:47-61 needs TYPE_CLASS_TEXT, so neither Termux mode matches. NO_SUGGESTIONS alone does not block.
- FUTO: same gate, F/keyboard/internal/GestureEnabler.java:28-33, F/keyboard/KeyboardId.java:181-184. Termux is special-cased only to turn off composition and suggestions: F/latin/InputAttributes.java:377-398.
- HeliBoard gate files are identical at v4.2; FUTO gate files identical at 0.1.30.
- FlorisBoard: K/ime/text/keyboard/TextKeyboardLayout.kt:335 needs `isRichInputEditor` (type not NULL, K/ime/editor/FlorisEditorInfo.kt:29-33). Intentional: issues #1009, #1247. On main, glide is off everywhere (K/ime/text/gestures/GlideTypingManager.kt:46).
- AnySoftKeyboard: gate has no input-type check (A/ime/AnySoftKeyboardWithGestureTyping.java:183-187, 419-424). Dictionaries load when predictions are on, and TYPE_NULL leaves them on (A/ime/AnySoftKeyboardSuggestions.java ~365). Off in password classes (343-349) and honoured NO_SUGGESTIONS (377-380). Open issues #4298, #4395, #4470, #4675: text appears in Termux only after space.
- Unexpected: swipe typing is an open request, discussion/issue #484.
- SwiftKey: Flow is unavailable where predictions are not offered: https://support.microsoft.com/en-US/swiftkey-keyboard/what-is-flow-and-how-do-i-enable-it-with-microsoft-swiftkey-keyboard ; terminals not named.

### Sources for the other cells
2. FUTO "not on our roadmap": https://docs.keyboard.futo.tech/troubleshooting/faq.html#when-will-gif-search-be-added . FlorisBoard: ROADMAP.md backlog, issues #53, #2485 open. AnySoftKeyboard: A/ime/AnySoftKeyboardMediaInsertion.java:61-78. HeliBoard, Unexpected: search found nothing.
3. HeliBoard: H/keyboard/clipboard/ClipboardHistoryView.kt, ClipboardAdapter.kt, H/latin/database/ClipboardDao.kt:74-96,160,197; edit is open request #2875. FUTO: F/latin/uix/actions/clipboard/ClipboardHistoryAction.kt:134-148 (limits), 512-572 (images), 1019-1051 (plain substring search). FlorisBoard: K/ime/clipboard/ClipboardInputLayout.kt:439-449 (type filter), 514-538 (pin/delete/paste only); internal clipboard K/ime/clipboard/ClipboardManager.kt:146-166, K/app/settings/clipboard/ClipboardScreen.kt:50. AnySoftKeyboard: A/ime/AnySoftKeyboardClipboard.java:272-314, A/devicespecific/ClipboardV11.java:29; pins are open request #1912. Unexpected: S/ClipboardHistoryService.java, S/ClipboardPinView.java. SwiftKey: https://support.microsoft.com/en-us/swiftkey-keyboard/how-does-the-clipboard-work-with-microsoft-swiftkey-keyboard ; To Do: https://techcommunity.microsoft.com/blog/to-doblog/add-tasks-to-your-to-do-list-right-in-the-swiftkey-keyboard/3143221 . Gboard: https://androidauthority.com/gboard-beta-clipboard-history-24-hours-3737622 , images https://9to5google.com/2020/01/22/gboard-image-clipboard-manager/
4. HeliBoard: layouts.md, H/settings/screens/PersonalDictionaryScreen.kt:153. FUTO: LayoutSpec.md:782-787 (futo-keyboard-layouts), F/latin/uix/settings/pages/pdict/PersonalDictionary.kt:87-115; macros open #985. FlorisBoard: shortcut column UserDictionary.kt:79,97 but `suggest()` returns an empty list in K/ime/nlp/latin/LatinLanguageProvider.kt (also v0.5.2:101-108). AnySoftKeyboard: A/ui/settings/wordseditor/AbbreviationDictionaryEditorFragment.java. Unexpected: doc/Possible-key-values.md, S/prefs/CustomExtraKeysPreference.java; text expansion open #657. Gboard (community answer): https://support.google.com/pixelphone/thread/199398479
5/6. HeliBoard: H/settings/dialogs/ToolbarKeysCustomizer.kt, H/latin/utils/ToolbarUtils.kt:64-124, intents KeyCode.kt:192-194 + IntentUtils.kt:15-23. FUTO: F/latin/uix/actions/Registry.kt, F/latin/uix/settings/pages/Typing.kt:416, word moves via Ctrl in F/latin/uix/actions/TextEditAction.kt:345-363. FlorisBoard: GesturesScreen.kt, FnKeyScreen.kt, K/ime/text/gestures/SwipeAction.kt, QuickActionsEditorPanel.kt. AnySoftKeyboard: res/xml/prefs_gestures_prefs.xml:21-131, res/values/arrays.xml:103-125. Unexpected: doc/Custom-layouts.md; only launches its own activities (S/Keyboard2.java:381).
7. FUTO: F/v2keyboard/FlickKey.kt (8 named directions). FlorisBoard: keyboard3 FlickKeyHintPlacement.kt, PR #3340 merged 2026-09-27; direction count not checked. Unexpected: doc/Custom-layouts.md:75-102, S/Pointers.java:218-229. Gboard: https://9to5google.com/guides/gboard/
8. FUTO: F/latin/uix/theme/ShaderRenderer.kt:301-325, but imported themes set `backgroundShader = null` (Toml.kt:352). FlorisBoard: theme PR #2855 states GIFs are supported; coil-gif is in v0.5.2 and main (lib/snygg/build.gradle.kts), drawn by SnyggBox.kt AsyncImage; not run. HeliBoard: static bitmap, H/settings/preferences/BackgroundImagePreference.kt:117-122. AnySoftKeyboard: themes are add-ons (A/ui/settings/KeyboardThemeSelectorFragment.kt). Unexpected: fixed themes, creator open #222. SwiftKey: https://support.microsoft.com/en-us/swiftkey-keyboard/which-themes-are-available-for-my-microsoft-swiftkey-keyboard . Gboard: https://support.google.com/gboard/answer/6102154
9. HeliBoard wiki "9. Hidden features". FUTO: F/latin/uix/settings/pages/AdvancedParameters.kt:28-66. AnySoftKeyboard: strings.xml:303-307. FlorisBoard: suggest() empty, see 4.
10. No cipher code in: H/settings/preferences/BackupRestorePreference.kt:71-143, F/latin/uix/SettingsExporter.kt:188-283, FlorisBoard BackupScreen/RestoreScreen, A/prefs/GlobalPrefsBackup.java. Unexpected: none, open #577, #856, #1437. SwiftKey: https://support.microsoft.com/en-us/swiftkey-keyboard/what-is-the-microsoft-swiftkey-account . Gboard export (community): https://support.google.com/android/thread/195155580
11. No RECORD_AUDIO in the release APKs of HeliBoard, FlorisBoard, AnySoftKeyboard, Unexpected; they hand over to another voice app. SwiftKey: https://support.microsoft.com/en-us/swiftkey-keyboard/how-do-i-use-voice-to-text-with-microsoft-swiftkey-keyboard . Gboard: https://support.google.com/gboard/answer/11197787 , https://support.google.com/gboard/answer/17468539
12. HeliBoard: H/accessibility/KeyboardAccessibilityNodeProvider.kt. FUTO: F/accessibility/KeyboardAccessibilityDelegate.java:73,144-206. FlorisBoard: no semantics code; touch goes through pointerInteropFilter (TextKeyboardLayout.kt:82), key text may still be read out. AnySoftKeyboard: open #2316. Unexpected: search found nothing. SwiftKey: https://support.microsoft.com/en-us/topic/accessibility-in-microsoft-swiftkey-keyboard-a3b12d18-61ba-4e2c-82bc-c42e8f12c62c . Gboard: https://support.google.com/accessibility/android/answer/6006598
13. HeliBoard README (library not bundled). FUTO: FUTO Source First License 1.1; paper arXiv 2606.25247. FlorisBoard: StatisticalGlideTypingClassifier. AnySoftKeyboard: A/gesturetyping/GestureTypingDetector.java.
14. FlorisBoard: K/ime/window/ImeWindowMode.kt, v0.6.0-alpha01 release notes. AnySoftKeyboard: arrays.xml:120-123, floating open #1952. Unexpected: floating open #1031, width margins only (res/xml/settings.xml:59-63). Minimise: search for overlay permission, bubble and minimise in all five found nothing. SwiftKey: https://support.microsoft.com/en-au/topic/how-to-change-your-keyboard-mode-on-microsoft-swiftkey-keyboard-e3feab3a-80c7-4a76-8ea7-4249c96ec3b1 . Gboard: https://support.google.com/googlepixeltablet/answer/13555948 (one-handed: community answers only)
15. `aapt dump permissions` on HeliBoard 4.2, FUTO 0.1.30, FlorisBoard 0.5.2, AnySoftKeyboard 1.14-r1, Unexpected 2.2.1. Unexpected discussion: issue #1358, PR #1510; main AndroidManifest.xml:3-4. SwiftKey: https://support.microsoft.com/en-us/topic/what-permissions-are-requested-during-the-installation-of-my-microsoft-swiftkey-keyboard-75dafa06-9901-40d9-be43-81f409d718bc . Gboard: https://reports.exodus-privacy.eu.org/en/reports/346050
16. HeliBoard: strings.xml:930-938 (space swipe options incl. touchpad). FUTO: F/keyboard/PointerTracker.java:974-999. FlorisBoard: SwipeAction.kt. AnySoftKeyboard: prefs_gestures_prefs.xml:66. Gboard: https://support.google.com/gboard/answer/2842292 ; joystick-like cursor mode is teardown only. SwiftKey: https://support.microsoft.com/en-us/swiftkey-keyboard/how-to-use-the-microsoft-swiftkey-keyboard
