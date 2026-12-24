# LLM translation review (2026-12-20)

**This is a machine review, not a native-speaker review.** Every reviewer, the arbiter and the
coordinator were language models. No native speaker read any string. `memory/todo.md` M2 (ship
with AI-reviewed strings, or wait for a native review) stays the maintainer's decision.

Scope: `res/values-<locale>/strings.xml` for the 21 locales (cs de es fa fil fr hu in it ja ko lv
nl pl pt ro ru tr uk vi zh-rCN) against `res/values/strings.xml`: every translatable `<string>`
and every `<plurals>` item, 55,788 items in total. English was not changed; no key was added.

## 1. Result

- **Second pass, same day (§11):** the 16 locales below got their second complete blind read
  (Gemini 4 Neon through the Antigravity CLI, Claude Opus 5.5 as arbiter): 236 more corrections
  in `3d8dae44b`, **424 in total**. Every string in all 21 locales has now been read blind by
  two models of different families. The bullets below describe the first pass.
- **188 corrections in 21 locales**, in three commits on `develop`: `bbb260652` (12, strings new
  since 2026-11-23), `f752d0b0a` (103, de lv nl pl pt ro ru tr uk vi zh-rCN) and `146c91ed5`
  (73, cs es fa fil fr hu in it ja ko).
- **Coverage is uneven, and short of the goal for 16 locales.** The goal was two independent
  models reading every string. That was met for cs, de, hu, pl and zh-rCN, and for the 1,393
  items added or changed since 2026-11-23 in all 21 locales. In the other 16 locales every older
  string was read blind by one model in this pass; the second model (the arbiter) saw only the
  strings the first one flagged. §4 has the matrix and §9 the work that would close it.
- 94 proposals that two models accepted were not applied after a consistency check (§6.1), 19
  were held by rule (§6.2), and 71 strings that two or more models flagged were kept by the
  arbiter and are recorded as disputed (§6.3; two of the 71 had already been fixed in the first
  commit).

## 2. Method

1. **Extraction.** A script parsed each locale file as raw text (so escapes, entities and
   `formatted="false"` survive untouched) into items `{id, en, tr}`; a plural item is
   `name#quantity` with the English one/other forms as its source. `translatable="false"`
   entries were left out. An item is "new" when its text differs from `8325b953e` (the last
   commit of the 2026-11-23 AI reviews): 64 to 69 items per locale, 81 distinct keys.
2. **Blind reviewers.** Each reviewer read whole locales in chunks (220 items for the OpenRouter
   models, a third of a locale for the others) with the same instructions: report only real
   defects (wrong meaning, dropped or invented clause, untranslated English, grammar or plural
   error, wrong register, a term against `docs/i18n/glossary.json`, broken placeholder), give
   the complete corrected raw text, and do not report style. The prompt carried the locale's
   register and glossary stems, the Filipino Taglish policy, and the note that Czech `#many` and
   Polish/Russian/Ukrainian `#other` are fraction-only categories.
3. **Mechanical filter.** A proposal was dropped before anyone judged it if it changed the
   format-argument multiset, the `\n` count, a literal `%` in a `formatted="false"` string, an
   arrow or bidi control character (the Persian rules of the 2026-10-22 audit §6), introduced an
   unescaped quote or a bare `&`, or touched a fraction-only plural item. 126 proposals were
   dropped this way: 113 on fraction-only items (cs 79, pl 30, uk 3, ru 1: the models read the
   genitive singular after a fraction as an error), 9 for a changed `%` count, 1 for an arrow,
   3 identical to the current text.
4. **Arbiter.** Gemini 3.8 Flash judged every remaining candidate it had not proposed itself:
   keep, or accept one proposal. It was told the reviewers over-report. It accepted 289 of
   3,326 (8.7 %).
5. **Decision rules**, fixed before the results were read:
   - R1: apply only when two model families assert a defect and agree on the text (a blind
     reviewer plus the arbiter, or two blind reviewers with the same text).
   - R2: a terminology swap repeated across strings is applied only if the whole block was
     accepted.
   - R3: a plural changes only if every proposed quantity was accepted.
   - R4: text already changed by an earlier commit of this pass is skipped.
6. **Coordinator check.** The coordinating model (Fable 5.2) read all 289 accepted proposals and
   checked each against the file: the term the file already uses and how often, sibling strings
   (pairs such as add/remove, portrait/landscape, left/right), the length rule of
   `TranslationLengthTest`, and the call site where a reviewer claimed an invented clause. A
   proposal was dropped when it would make the file less consistent, when it rested on a claim
   that could not be verified, or when it was a preference. This step removed 94 proposals; §6.1
   lists each with its reason. It was added because agreement between two models was wrong
   several times during the run (§7).
7. **Verification.** After each batch: `GRADLE_GUARD_XMX=1536m GRADLE_GUARD_METASPACE=384m
   scripts/gradle-guard.sh runPureTests
   -PtestClass=TranslationFormatParityTest,TranslationGlossaryTest,TranslationCoverageDriftTest,TranslationLengthTest`
   → `OK (19 tests)`, 19 of 19 ran their assertions, three times (one per commit). The first
   attempt at the default 1 GiB heap died in `compileDebugKotlin` with `OutOfMemoryError` before
   any test ran, as `.claude/skills/build-and-tooling/SKILL.md` describes. `lintDebug` was not run
   (CI runs it).

The scripts (extract, review caller, merge, decide, apply) were throwaway files in the session
scratch directory and are not committed.

## 3. Models and services (all on 2026-12-20)

| Role | Model | Route | What it did |
|---|---|---|---|
| Blind reviewer | GPT-6.2 Sol (`openai/gpt-6.2-sol`) | OpenRouter | 138 of 262 chunks: cs de es fa fil fr hu in it ja ko complete, lv 2 of 13 |
| Blind reviewer | Mistral Large 4 (`mistralai/mistral-large-4-0`) | OpenRouter | 77 of 262 chunks: cs de hu pl zh-rCN complete; es 7/13, fr 3/13, nl 2/12, vi 3/12 |
| Blind reviewer | Fable 5.2, one reviewer agent per locale | subagents | lv nl pl pt ro ru tr uk vi zh-rCN, every item |
| Blind reviewer | Gemini 3.8 Flash (`gemini-3.8-flash`) | PAL MCP | the 1,393 new items in all 21 locales (3 calls); a third of cs, fa, hu, ja, lv and pt (6 calls) |
| Arbiter | Gemini 3.8 Flash | PAL MCP | 31 calls: 3,326 candidates of the full pass, 248 of the new strings |
| Coordinator | Fable 5.2 | this session | rules, consistency checks, final decisions |

- No translation service was used. No DeepL, Azure or Google Translate key was identified in
  the environment.
- **OpenRouter ran out of credit mid-run.** Both reviewers were stopped by HTTP 402 with 124
  (GPT) and 185 (Mistral) chunks unread; that is why ten locales were read by Fable agents
  instead. The run spent about $20.7 (account usage 78.50 → 99.17 against 98 of credit, leaving
  the balance about $1.17 negative), more than the few dollars estimated: Mistral returned about
  17,000 completion tokens per chunk. The figure includes 60-string timing probes of four other
  models, of which only Qwen4 Max completed; none of their output was used.
- **PAL serves one request at a time.** Fourteen subagents were first asked to run Gemini blind
  passes in parallel; the calls queued, hit the client's 30-minute idle timeout and their answers
  were lost, which is why Gemini's blind full pass covers only 6 of 63 parts. To clear the
  backlog the coordinator killed the session's PAL server process (`SIGTERM`, then `SIGKILL`),
  which it should not have done: the process belonged to the main session. The harness
  reconnected it on the next call; any PAL conversation state held in that process was lost. All
  later calls were made one at a time. Roughly 40 Gemini answers were used and about 20 lost.

## 4. Coverage

"Blind full reads" names the models that read every item of the locale in this pass without
seeing another model's opinion.

| locale | items checked | of which new since 11-23 | blind full reads this pass | candidates | arbiter accepted | fixed | accepted, not applied | held | disputed |
|---|---|---|---|---|---|---|---|---|---|
| cs | 2787 | 69 | GPT + Mistral (partial: Gemini 1/3) | 275 | 14 | 8 | 6 | 0 | 19 |
| de | 2621 | 65 | GPT + Mistral | 226 | 12 | 4 | 8 | 0 | 7 |
| es | 2704 | 67 | GPT (partial: Mistral 7/13) | 198 | 16 | 14 | 2 | 0 | 12 |
| fa | 2621 | 69 | GPT (partial: Gemini 1/3) | 276 | 11 | 3 | 8 | 0 | 4 |
| fil | 2621 | 66 | GPT | 287 | 21 | 4 | 17 | 0 | 0 |
| fr | 2704 | 64 | GPT (partial: Mistral 3/13) | 259 | 24 | 12 | 12 | 0 | 2 |
| hu | 2621 | 65 | GPT + Mistral (partial: Gemini 1/3) | 395 | 7 | 8 | 0 | 1 | 15 |
| in | 2538 | 66 | GPT | 352 | 15 | 11 | 4 | 0 | 1 |
| it | 2704 | 66 | GPT | 227 | 16 | 6 | 10 | 0 | 0 |
| ja | 2538 | 65 | GPT (partial: Gemini 1/3) | 170 | 2 | 3 | 0 | 0 | 1 |
| ko | 2538 | 65 | GPT | 255 | 9 | 8 | 1 | 1 | 0 |
| lv | 2704 | 69 | Fable (partial: GPT 2/13, Gemini 1/3) | 98 | 23 | 11 | 5 | 7 | 2 |
| nl | 2621 | 64 | Fable (partial: Mistral 2/12) | 53 | 22 | 21 | 1 | 1 | 0 |
| pl | 2787 | 68 | Mistral + Fable | 55 | 15 | 9 | 7 | 1 | 6 |
| pt | 2704 | 66 | Fable (partial: Gemini 1/3) | 25 | 16 | 16 | 0 | 0 | 2 |
| ro | 2704 | 67 | Fable | 26 | 11 | 10 | 1 | 2 | 0 |
| ru | 2787 | 68 | Fable | 19 | 9 | 9 | 0 | 0 | 0 |
| tr | 2621 | 67 | Fable | 52 | 14 | 8 | 3 | 4 | 0 |
| uk | 2787 | 67 | Fable | 23 | 12 | 8 | 4 | 0 | 0 |
| vi | 2538 | 66 | Fable (partial: Mistral 3/12) | 32 | 12 | 8 | 4 | 1 | 0 |
| zh-rCN | 2538 | 64 | Mistral + Fable | 23 | 8 | 7 | 1 | 1 | 0 |
| **total** | **55788** | **1393** | | **3326** | **289** | **188** | **94** | **19** | **71** |

Reading the columns: "fixed" counts all three commits. For the full pass, arbiter accepted (289)
= fixed (176) + accepted but not applied (94) + held (19); the other 12 fixes are the commit for
the new strings, 9 of which the full pass accepted again and R4 then skipped.

- **Two complete blind reads:** cs, de, hu (GPT + Mistral); pl, zh-rCN (Mistral + Fable).
- **One complete blind read plus the arbiter on flagged strings only:** es, fa, fil, fr, in, it,
  ja, ko (GPT); lv, nl, pt, ro, ru, tr, uk, vi (Fable). The partial second reads in the table
  cover between a sixth and a half of those locales.
- **Strings new since 2026-11-23, all 21 locales:** Gemini blind plus one of GPT or Fable blind.
- Earlier passes still stand behind the older strings: the three AI reviews of 2026-11-23
  (strings added since 2026-09-29), the LanguageTool passes (14 locales) and the 2026-10-22
  audit.

The yield differs sharply by reviewer. GPT flagged 9.9 % of the items it read (2,923 proposals)
and the arbiter accepted 4.1 % of those; Mistral flagged 1.3 % (208) with 19.7 % accepted; the
Fable agents flagged 1.1 % (304) with 42.4 % accepted. A reviewer that flags a tenth of a file
is mostly reporting preferences, so a low number of fixes in a GPT-only locale does not mean the
locale is clean.

## 5. What was fixed

The commit messages list the fixes by locale. The recurring ones:

- `collision_warning_body`: the clause "so both spellings remain available" was missing in 20
  locales (vi already had it) and is restored in 17: cs de es fil fr hu in it ja lv nl pl pt ro
  ru uk zh-rCN. It is still missing in fa, ko and tr (§6.1, §6.2). GPT, Mistral, Gemini and the
  Fable agents each found it independently.
- `theme_letter_emoji` said "drawn like a letter" instead of "like a letter key" in cs es fil
  fr it.
- "register" (a key, a movement) translated as *sign up* in vi and zh-rCN; "misfire" as weapon
  fire in hu; "timing data" as synchronisation data in ro; "aggression" as assault in fa;
  "Modern" as Art Nouveau in ru; "balloon" as ball in vi; "unpin" as unlock in it.
- Outliers brought to the file's own dominant term: pt European forms (padrão 36 against
  predefinido 4, mídia 27 against multimédia 4, and seven more pairs), es *multimedia* 21 against
  *medios* 9, ko *비공개 복사* 9 against *개인 복사* 2, nl *modificatietoets*, zh-rCN *剪贴项* 22
  against *剪辑* 2, in *gestur* 26 against *gesture* 1.
- Register: informal forms inside sentences in hu and ro.
- Grammar and spelling: Dutch compounds written apart, a truncated Hungarian word, agreement in
  fr, lv, ru and uk, reversed subject and object in cs and pl.

### Strings new since 2026-11-23

1,393 items; 266 candidates; 12 fixed in `bbb260652`, among them the label named in the brief:

- `settings_version_long_click_label` (added in `0210fd69b`): only tr changed (*kopyalama* →
  *kopyalamak*). TalkBack inserts the label into its own sentence, so its grammatical form
  depends on TalkBack's template in each language. Those templates were **not verified**: a
  search of the public TalkBack sources did not find the string. The tr change follows two blind
  reviewers who both rejected the old form; nl (*te kopiëren*), ro (*copiați*) and lv (*kopētu*)
  proposals rest on the same kind of claim and were left open. A TalkBack check of this label
  in each locale on a phone is the real test.
- Left open, one reviewer or a disagreement on the text: fa
  `autocorrect_short_deletion_scope_title` (two reviewers say the title is broken, with
  different replacements); lv `clipboard_backup_skipped_too_large#zero` (adjective number) and
  *dubultklikšķis* for a double tap in `input_double_tap_shift_title` and
  `gesture_subkey_popover_desc`; pl `input_personalized_learning_desc` (imperative that can read
  as addressed to the user); ro `private_share_expose_dialog_confirm` (button imperative, the
  ambiguity `docs/i18n/2026-09-29-register.md` describes); vi `input_space_slider_title`
  ("Space" left in English); de `gesture_max_distance_desc` (*Übersteuerungen* for overshoots:
  GPT and Mistral both object, the arbiter kept it); es `gesture_finger_occlusion_desc`; cs
  `swipe_context_rescoring_desc`.
- Rejected as wrong: ko `gif_key_panel_off` and `multilang_pack_busy` (two models wanted
  *-십시오*; the file uses *-세요* in 88 strings and *-십시오* in none); tr `cmd_ctrl_lock_desc`
  (the accusative is the object of *kilitle*, so the current text is right); uk
  `clipboard_backup_skipped_too_large#other` (fraction-only category).

## 6. Not applied

### 6.1 Accepted by two models, dropped by the consistency check (94)

| locale | key | proposed by | why it was not applied |
|---|---|---|---|
| cs | `key_action_go` | GPT | rests on an unverified claim about Android's Czech label for the Go action; open lead |
| cs | `cmd_combining_arabic_v` | GPT | consistency: combining-mark names follow the pattern 'Kombinující tečka nad' / '… pod' (10 titles); adding a complement to these breaks it |
| cs | `cmd_combining_arabic_v_desc` | GPT | consistency: combining-mark names follow the pattern 'Kombinující tečka nad' / '… pod' (10 titles); adding a complement to these breaks it |
| cs | `cmd_combining_arabic_inverted_v_desc` | GPT | consistency: combining-mark names follow the pattern 'Kombinující tečka nad' / '… pod' (10 titles); adding a complement to these breaks it |
| cs | `theme_bar_emphasis_commit` | GPT | style: the label mirrors the English toggle wording |
| cs | `clipboard_filter_match_any` | Mistral | the agreement claim misidentifies the referent: 'any' refers to the filters (sibling 'Shoda: vše'), not to 'Shoda' |
| de | `appearance_look_motion_idle_title` | GPT | style: the English title is the same dangling form, completed by the value |
| de | `appearance_look_motion_fps_scene` | GPT | style: 'Wie die Szene' is understandable for the same-as-scene option |
| de | `calibration_tap_swipe_desc` | GPT | consistency: 'Tipper' is the file's noun for a tap (also gesture_tuning_tip) |
| de | `cmd_bidi_brace_open` | GPT | replacement breaks the sibling pattern 'Bidi-Klammer auf' / 'Bidi-Eckklammer auf'; defect real, text open |
| de | `cmd_bidi_brace_close` | GPT | replacement breaks the sibling pattern 'Bidi-Klammer zu' / 'Bidi-Eckklammer zu'; defect real, text open |
| de | `theme_pill_enter` | GPT | terminology preference: 'als Pille' is understandable; open glossary question (Pille vs Kapselform) |
| de | `theme_pill_action` | GPT | terminology preference: open glossary question (Pille vs Kapselform) |
| de | `theme_pill_numbers` | GPT | terminology preference: open glossary question (Pille vs Kapselform) |
| es | `input_capitalize_i_title` | GPT | meaning lead is real ('words with I'), but the replacement is 42 characters and would fail TranslationLengthTest for a _title key; open |
| es | `clipboard_delete_selected_result#one` | Mistral | colon-count label; the right number depends on which argument selects the quantity; open |
| fa | `collision_warning_body#one` | GPT | the clause 'so both spellings remain available' is missing (real), but the replacement also rewrites the first sentence with a phrase not in the English; needs a Persian reader |
| fa | `collision_warning_body#other` | GPT | the clause 'so both spellings remain available' is missing (real), but the replacement also rewrites the first sentence with a phrase not in the English; needs a Persian reader |
| fa | `swipe_debug_trace_count#one` | GPT | consistency: 'زمین بازی' is the file's name for the Playground (session intro, 'Playground only' button); open glossary question |
| fa | `swipe_debug_trace_count#other` | GPT | consistency: 'زمین بازی' is the file's name for the Playground (session intro, 'Playground only' button); open glossary question |
| fa | `activities_whats_new_title` | GPT | style |
| fa | `autocorrect_typo_forgiveness_title` | GPT | style-level term change the coordinator cannot verify |
| fa | `cmd_combining_cedille` | GPT | partial: all five cedilla strings say 'سدی'; changing two would split the term. Open glossary question (سدی vs سدیل) |
| fa | `cmd_combining_cedille_desc` | GPT | partial: all five cedilla strings say 'سدی'; changing two would split the term. Open glossary question (سدی vs سدیل) |
| fil | `settings_section_input` | GPT | synonym preference (ugali/gawi) |
| fil | `activities_whats_new_title` | GPT | style |
| fil | `gesture_noise_filter_title` | GPT | reinterpreting rewrite the coordinator cannot verify; 'kilusan' vs 'galaw' is an open lead |
| fil | `gesture_noise_filter_desc` | GPT | reinterpreting rewrite the coordinator cannot verify; open lead |
| fil | `swipe_engine_mode_title` | GPT | terminology preference: 'makina' is the file's word for engine in prose too; not a defect under the Taglish policy |
| fil | `settings_faq_swipe_typing_a` | GPT | terminology preference: 'makina' is the file's word for engine in prose too; not a defect under the Taglish policy |
| fil | `voice_pack_engine` | GPT | terminology preference: 'makina' is the file's word for engine in prose too; not a defect under the Taglish policy |
| fil | `cmd_box` | GPT | preference under the Taglish policy |
| fil | `voice_msg_tap_again` | GPT | the reviewer's claim is wrong: the message is appended to 'Turn it on in Settings → Voice input', so 'it' is the settings screen, as de and es also say |
| fil | `cmd_accent_ring` | GPT | partial: 10 strings say 'singsing' for the ring diacritic and the proposals cover 8 (not the extra_key_accent_ring labels); open glossary question (Singsing vs Ring) |
| fil | `cmd_accent_ring_desc` | GPT | partial: 10 strings say 'singsing' for the ring diacritic and the proposals cover 8 (not the extra_key_accent_ring labels); open glossary question (Singsing vs Ring) |
| fil | `cmd_accent_ring_below` | GPT | partial: 10 strings say 'singsing' for the ring diacritic and the proposals cover 8 (not the extra_key_accent_ring labels); open glossary question (Singsing vs Ring) |
| fil | `cmd_accent_ring_below_desc` | GPT | partial: 10 strings say 'singsing' for the ring diacritic and the proposals cover 8 (not the extra_key_accent_ring labels); open glossary question (Singsing vs Ring) |
| fil | `cmd_combining_ring` | GPT | partial: 10 strings say 'singsing' for the ring diacritic and the proposals cover 8 (not the extra_key_accent_ring labels); open glossary question (Singsing vs Ring) |
| fil | `cmd_combining_ring_desc` | GPT | partial: 10 strings say 'singsing' for the ring diacritic and the proposals cover 8 (not the extra_key_accent_ring labels); open glossary question (Singsing vs Ring) |
| fil | `cmd_combining_ring_below` | GPT | partial: 10 strings say 'singsing' for the ring diacritic and the proposals cover 8 (not the extra_key_accent_ring labels); open glossary question (Singsing vs Ring) |
| fil | `cmd_combining_ring_below_desc` | GPT | partial: 10 strings say 'singsing' for the ring diacritic and the proposals cover 8 (not the extra_key_accent_ring labels); open glossary question (Singsing vs Ring) |
| fr | `pref_layout_e_system` | GPT | not a defect: singular 'Paramètre système' is acceptable for the option |
| fr | `privacy_learned_forget` | GPT | 'l'appris' is awkward (real lead), but 'Effacer' breaks the file's 'Oublier …' pattern for Forget (5 sibling strings); open |
| fr | `backup_section_export_dict` | GPT | the English label is itself abbreviated for button width ('Export Dict', 'Import Clip'); expanding it risks truncation |
| fr | `backup_section_import_dict` | GPT | the English label is itself abbreviated for button width ('Export Dict', 'Import Clip'); expanding it risks truncation |
| fr | `backup_section_export_clip` | GPT | the English label is itself abbreviated for button width ('Export Dict', 'Import Clip'); expanding it risks truncation |
| fr | `backup_section_import_clip` | GPT | the English label is itself abbreviated for button width ('Export Dict', 'Import Clip'); expanding it risks truncation |
| fr | `settings_support_recurring_title` | GPT | style; the replacement drops the 'become a supporter' sense |
| fr | `theme_category_gemstone` | GPT | meaning lead is real (stones vs gemstones), but the longer label sits on a category chip; open |
| fr | `cmd_show_text_menu_desc` | GPT | terminology could not be checked against the file (no other 'barre d'outils'); open lead |
| fr | `dict_legacy_freq_notice#one` | Mistral | the proposal also changes 'La passer' to 'Les passer', which is wrong: 'la' is the frequency ('Raise it'); 'perso' is a deliberate abbreviation used 3 times in the file |
| fr | `dict_legacy_freq_notice#many` | Mistral | the proposal also changes 'La passer' to 'Les passer', which is wrong: 'la' is the frequency ('Raise it'); 'perso' is a deliberate abbreviation used 3 times in the file |
| fr | `dict_legacy_freq_notice#other` | Mistral | the proposal also changes 'La passer' to 'Les passer', which is wrong: 'la' is the frequency ('Raise it'); 'perso' is a deliberate abbreviation used 3 times in the file |
| in | `key_action_go` | GPT | rests on an unverified claim about the usual Indonesian label for the Go action; open lead |
| in | `settings_faq_other_languages_q` | GPT | preference: 'menggeser' is the app's own swipe verb |
| in | `cmd_append_possessive_desc` | GPT | preference: 'Lampirkan' renders the English 'Attach'; the rewrite also rephrases the Backspace clause |
| in | `cmd_append_apostrophe_desc` | GPT | preference: see cmd_append_possessive_desc |
| it | `autocorrect_backspace_undo_desc` | GPT | style: the gerund construction is ordinary UI Italian |
| it | `theme_scenes_true_black_desc` | GPT | preference: singular 'consuma' can refer to the theme |
| it | `cmd_accent_breve_desc` | GPT | the gender of the diacritic name could not be verified; all four strings are consistently feminine today; open |
| it | `cmd_combining_breve_desc` | GPT | the gender of the diacritic name could not be verified; all four strings are consistently feminine today; open |
| it | `cmd_combining_inverted_breve` | GPT | the gender of the diacritic name could not be verified; all four strings are consistently feminine today; open |
| it | `cmd_combining_inverted_breve_desc` | GPT | the gender of the diacritic name could not be verified; all four strings are consistently feminine today; open |
| it | `cmd_blt` | GPT | style rewrite of a command name |
| it | `cmd_blt_desc` | GPT | style rewrite of a command name |
| it | `cmd_bgt` | GPT | style rewrite of a command name |
| it | `cmd_bgt_desc` | GPT | style rewrite of a command name |
| ko | `collision_warning_body#other` | GPT | clause missing and off-glossary '제안' are real, but the replacement introduces a third word for these shortcuts ('단축어') beside the title's '축약형' and the examples' '바로가기'; open glossary question |
| lv | `clipboard_entry_done_descr` | Fable | style rewrite the coordinator cannot verify |
| lv | `theme_color_lightness` | Fable | unverifiable term claim; no conflicting Brightness string in the file |
| lv | `input_auto_space_before_desc` | Fable | style rewrite the coordinator cannot verify |
| lv | `theme_hints_all` | Fable | gender depends on the referent noun, which could not be confirmed |
| lv | `theme_hints_none` | Fable | gender depends on the referent noun, which could not be confirmed |
| nl | `settings_version_long_click_label` | Fable | rests on a TalkBack Dutch sentence template that was not verified |
| pl | `extra_key_accent_double_grave` | Mistral | consistency: the file says 'akcent słaby' for grave in 8 strings and 'grawis' nowhere; open glossary question |
| pl | `appearance_bottom_margin_portrait_title` | Fable | consistency: would leave 'Wysokość klawiatury (pionowa)' beside '(pionowo)'; the adjective can agree with an implied 'orientacja' |
| pl | `appearance_bottom_margin_landscape_title` | Fable | consistency: see appearance_bottom_margin_portrait_title |
| pl | `appearance_left_margin_portrait_title` | Fable | consistency: see appearance_bottom_margin_portrait_title |
| pl | `appearance_left_margin_landscape_title` | Fable | consistency: see appearance_bottom_margin_portrait_title |
| pl | `appearance_right_margin_portrait_title` | Fable | consistency: see appearance_bottom_margin_portrait_title |
| pl | `appearance_right_margin_landscape_title` | Fable | consistency: see appearance_bottom_margin_portrait_title |
| ro | `key_action_go` | Fable | untranslated key label is a real lead, but the replacement 'Start' rests on an unverified claim about Romanian keyboards |
| tr | `clipboard_merge_result#one` | Fable | the History tab is labelled 'Son pano geçmişi', so the proposed proper name 'Geçmiş' matches no UI label; 'geçmişte' reading as 'in the past' stays an open lead |
| tr | `clipboard_merge_result#other` | Fable | the History tab is labelled 'Son pano geçmişi', so the proposed proper name 'Geçmiş' matches no UI label; 'geçmişte' reading as 'in the past' stays an open lead |
| tr | `clipboard_merge_message` | Fable | the History tab is labelled 'Son pano geçmişi', so the proposed proper name 'Geçmiş' matches no UI label; 'geçmişte' reading as 'in the past' stays an open lead |
| uk | `appearance_height_landscape_title` | Fable | consistency: portrait titles say '(портрет)'; changing only landscape breaks the pair. Open glossary question: портрет/пейзаж vs книжкова/альбомна (8 titles) |
| uk | `appearance_bottom_margin_landscape_title` | Fable | consistency: portrait titles say '(портрет)'; changing only landscape breaks the pair. Open glossary question: портрет/пейзаж vs книжкова/альбомна (8 titles) |
| uk | `appearance_left_margin_landscape_title` | Fable | consistency: portrait titles say '(портрет)'; changing only landscape breaks the pair. Open glossary question: портрет/пейзаж vs книжкова/альбомна (8 titles) |
| uk | `appearance_right_margin_landscape_title` | Fable | consistency: portrait titles say '(портрет)'; changing only landscape breaks the pair. Open glossary question: портрет/пейзаж vs книжкова/альбомна (8 titles) |
| vi | `input_swipe_distance_threshold_desc` | Mistral | 'vuốt nhanh' already means 'swipe faster' in this file, and the other '(flick)' gloss would stay; term not established |
| vi | `theme_scenes_desc` | Fable | subtle wording change the coordinator cannot verify |
| vi | `cmd_word_left` | Fable | style judgement ('hard to parse') the coordinator cannot verify; open lead |
| vi | `cmd_word_right` | Fable | style judgement ('hard to parse') the coordinator cannot verify; open lead |
| zh-rCN | `input_next_word_desc` | Mistral | style: the current sentence is stilted but grammatical; the proposal also adds end punctuation |

### 6.2 Held by rule (19)

Nine of these are fixes already made in `bbb260652` that the full pass accepted again.

| locale | key | proposed by | rule |
|---|---|---|---|
| hu | `backup_headless_private_target_refused` | GPT | current text changed since review (already fixed in the first commit) |
| ko | `private_share_expose_dialog_confirm` | GPT | current text changed since review (already fixed in the first commit) |
| lv | `clipboard_added_to_pinned_result#zero` | Fable | plural clipboard_added_to_pinned_result: arbiter accepted 1 of 3 proposed quantities |
| lv | `clipboard_added_to_todos_result#zero` | Fable | plural clipboard_added_to_todos_result: arbiter accepted 1 of 3 proposed quantities |
| lv | `clipboard_bulk_media_skipped#zero` | Fable | plural clipboard_bulk_media_skipped: arbiter accepted 1 of 3 proposed quantities |
| lv | `clipboard_merge_title#zero` | Fable | plural clipboard_merge_title: arbiter accepted 1 of 3 proposed quantities |
| lv | `clipboard_merge_result#zero` | Fable | plural clipboard_merge_result: arbiter accepted 1 of 3 proposed quantities |
| lv | `clipboard_clean_title#zero` | Fable | plural clipboard_clean_title: arbiter accepted 1 of 3 proposed quantities |
| lv | `clipboard_clean_result#zero` | Fable | plural clipboard_clean_result: arbiter accepted 1 of 3 proposed quantities |
| nl | `input_swipe_distance_threshold_desc` | Fable | current text changed since review (already fixed in the first commit) |
| pl | `privacy_use_learned_desc` | Mistral | current text changed since review (already fixed in the first commit) |
| ro | `gif_key_panel_off` | Fable | current text changed since review (already fixed in the first commit) |
| ro | `backup_headless_private_target_refused` | Fable | current text changed since review (already fixed in the first commit) |
| tr | `collision_warning_body#one` | Fable | glossary block sözcü->kelime: arbiter accepted 3 of 40 |
| tr | `collision_warning_body#other` | Fable | glossary block sözcü->kelime: arbiter accepted 3 of 40 |
| tr | `swipe_enable_desc` | Fable | glossary block sözcü->kelime: arbiter accepted 3 of 40 |
| tr | `settings_version_long_click_label` | Fable | current text changed since review (already fixed in the first commit) |
| vi | `gesture_min_swipe_distance_desc` | Fable | current text changed since review (already fixed in the first commit) |
| zh-rCN | `gesture_min_swipe_distance_desc` | Fable | current text changed since review (already fixed in the first commit) |

### 6.3 Disputed: flagged by two or more models, kept by the arbiter (71)

"Same text?" compares the first two proposals. In 23 rows two blind reviewers proposed the
identical text; a literal reading of "apply when two sources agree" would have applied them.
They were read one by one. One had already been applied on that rule in `bbb260652` (pl
`swipe_context_rescoring_desc`, the glossary stem for "suggestion") and stays. The other 22
were not applied: eight replace the local word for "and" (or a `≥`, or a bare `>`) with the
English source's `&amp;` or `&gt;=`, which is not a defect; the Spanish, Polish and
Czech swipe-term rows are partial swaps (§8); de `cmd_selection_cursor_right` and fr
`pref_layouts_remove_custom` would each break the pair with their left/add sibling; cs
`clipboard_remove_confirm` is acceptable as it stands.

Two rows of this table are strings that `bbb260652` did change, marked "fixed" below. For hu
`gesture_min_swipe_distance_desc` the arbiter chose GPT's text when it judged the new strings
and kept the old text when it met the same item in the full pass: the same model, two answers.
One arbiter verdict is weak evidence in either direction.

| locale | key | flagged by | same text? | reviewer's reason (first reviewer) |
|---|---|---|---|---|
| cs | `clipboard_remove_confirm` | Mistral + GPT | identical | The confirmation omits that this specific item is being removed. |
| cs | `input_context_source_desc` | Mistral + GPT | different | The list must name two models for oba to refer to; the current list mixes a model with patterns. |
| cs | `swipe_context_rescoring_desc` | Mistral + GPT | different | The Czech near-tie clause is unidiomatic, and the final clause leaves the learning construction incomplete. |
| cs | `autocorrect_min_word_frequency_desc` | Mistral + GPT | different | Restores the XML entity and makes the comparison grammatical. |
| cs | `clipboard_swipe_delete_title` | Mistral + GPT | identical | Uses the prescribed term for a swipe. |
| cs | `clipboard_swipe_delete_desc` | Mistral + GPT | different | Uses the prescribed swipe term and avoids an inflected unit that fails for some durations. |
| cs | `short_swipe_mappings_summary#one` | Mistral + GPT | different | The independent command count does not always take the genitive plural. |
| cs | `short_swipe_mappings_summary#few` | Mistral + GPT | different | The independent command count does not always take the genitive plural. |
| cs | `dict_word_too_long_for_swipe_msg#few` | Mistral + GPT | different | The required-step count is independent and does not always take the genitive plural. |
| cs | `ime_default_prompt_toast` | Mistral + GPT | identical | The source XML entity &amp; was not preserved. |
| cs | `command_category_system` | Mistral + GPT | identical | The source XML entity &amp; was not preserved. |
| cs | `command_category_spaces` | Mistral + GPT | identical | The source XML entity &amp; was not preserved. |
| cs | `cmd_paste_pinned_1` | Mistral + GPT | different | The bare adjective does not clearly identify the numbered pinned entry. |
| cs | `cmd_paste_pinned_2` | Mistral + GPT | different | The bare adjective does not clearly identify the numbered pinned entry. |
| cs | `cmd_paste_pinned_3` | Mistral + GPT | different | The bare adjective does not clearly identify the numbered pinned entry. |
| cs | `cmd_paste_pinned_4` | Mistral + GPT | different | The bare adjective does not clearly identify the numbered pinned entry. |
| cs | `cmd_paste_pinned_5` | Mistral + GPT | different | The bare adjective does not clearly identify the numbered pinned entry. |
| cs | `cmd_toggle_true_black_desc` | Mistral + GPT | different | Pure black applies to the background, not the entire scene. |
| cs | `settings_version_long_click_label` | Gemini + Mistral | – | UI label must start with a capital letter in Czech. |
| de | `autocorrect_min_word_frequency_desc` | Mistral + GPT | identical | The source XML entity and comparison operator were replaced with a Unicode symbol. |
| de | `gesture_max_distance_desc` | Mistral + GPT | different | Übersteuerungen means overload or clipping, not swipes that travel slightly too far. |
| de | `import_preview_short_swipe_merge` | Mistral + GPT | different | 'Übriges' does not specify that the existing nonconflicting mappings are retained. |
| de | `settings_faq_select_delete_a` | Mistral + GPT | different | 'Nach links Wischen auf der Rücktaste' is malformed in this sentence. |
| de | `theme_look_aurora_desc` | Mistral + GPT | different | The translation omits the curtain-like form of the aurora and awkwardly makes the outline draw the keys. |
| de | `input_swipe_distance_threshold_desc` | Mistral + GPT | different | Flicks is left in English despite referring to short swipe gestures. |
| de | `cmd_selection_cursor_right` | Mistral + GPT | identical | The label omits the action of extending the selection. |
| es | `advanced_ime_prompt_desc` | Mistral + GPT | different | The original does not grammatically connect the reminder to the action it prompts. |
| es | `ctc_settings_beam_width_desc` | Mistral + GPT | different | The original omits that 100 is the default and that the marginal gain is in accuracy; it also uses a generic term for swipe. |
| es | `geo_settings_max_suggestions_desc` | Mistral + GPT | identical | The limit applies per swipe, not per gesture in general. |
| es | `geo_settings_endpoint_desc` | Mistral + GPT | identical | The setting concerns swipe endpoints specifically, so it should use the glossary term for swipe. |
| es | `short_swipe_dialog_hint_no_layout` | Mistral + GPT | identical | The source identifies the configurable action as a gesture, for which the glossary specifies «gesto». |
| es | `gesture_finger_occlusion_desc` | Mistral + GPT | different | The setting applies to swipes, not gestures in general. |
| es | `swipe_engine_fallback_desc` | Mistral + GPT | identical | The fallback applies to swipes, not just one unspecified gesture. |
| es | `swipe_context_rescoring_title` | Mistral + GPT | different | The feature ranks suggestions from swipe typing, not gestures themselves. |
| es | `swipe_engine_layout_script_fallback` | Mistral + GPT | near | Script means writing system, and the fallback applies specifically to swipes. |
| es | `swipe_engine_layout_corner_fallback` | Mistral + GPT | identical | The fallback is for swipes, not gestures in general. |
| es | `swipe_engine_layout_incomplete_fallback` | Mistral + GPT | identical | The fallback is for swipes, not gestures in general. |
| es | `clipboard_respect_sensitive_desc` | Mistral + GPT | near | The flag applies to clipboard content, not to the clipboard itself. |
| fa | `clipboard_media_enabled_desc` | Gemini + GPT | – | Uses the required clipboard term and the actual name of the Text Only option. |
| fa | `clipboard_pinned_tab_desc` | Gemini + GPT | – | Here 'clips' are clipboard items, not video clips. |
| fa | `clipboard_todo_tab_desc` | Gemini + GPT | – | Here 'clips' are clipboard items, not video clips. |
| fa | `autocorrect_short_deletion_scope_title` | Gemini + GPT | – | The title ends in a dangling برای and does not clearly name the scope setting. |
| fr | `pref_layouts_add` | Mistral + GPT | different | The action adds a layout, not another keyboard. |
| fr | `pref_layouts_remove_custom` | Mistral + GPT | identical | The action removes a layout, not the keyboard. |
| hu | `learning_data_forget_phrases_body#one` | Mistral + GPT | different | The current wording makes the suggestions themselves relearn and uses a literal rendering of context awareness. |
| hu | `learning_data_forget_phrases_body#other` | Mistral + GPT | different | The current wording makes the suggestions themselves relearn; the revised wording also makes clear that the count covers pairs and triples together. |
| hu | `learning_data_forget_words_body#one` | Mistral + GPT | different | Here boosting means weighting words more heavily, not generic amplification. |
| hu | `learning_data_forget_words_body#other` | Mistral + GPT | different | Here boosting means weighting words more heavily, not generic amplification. |
| hu | `clipboard_respect_sensitive_title` | Mistral + GPT | different | The original describes the flag itself as sensitive and translates respect literally. |
| hu | `gesture_min_swipe_distance_desc` (**fixed** in `bbb260652`) | Gemini + GPT | – | Szóként tüzelnek is a literal rendering of misfire that is incomprehensible in this context. |
| hu | `input_swipe_distance_threshold_desc` | Mistral + GPT | different | The Backspace example is missing, the device-scaled units are unclear, and flick is left in English. |
| hu | `theme_color_high_confidence` | Mistral + GPT | different | Bizalom means trust, not confidence in a prediction. |
| hu | `theme_save_failed` | Mistral + GPT | different | Changes are not described as being 'open' in Hungarian; they remain available in the editor. |
| hu | `settings_faq_other_languages_q` | Mistral + GPT | different | The original literally asks about sliding in other languages without identifying typing as the action. |
| hu | `clipboard_entry_preview_truncated` | Mistral + GPT | different | The text refers to the entire clipboard entry, not to a cut operation or cutout. |
| hu | `layout_theme_xml_invalid` | Mistral + GPT | near | Témaazonosító is written as one word without a hyphen. |
| hu | `layout_key_geometry_chip` | Mistral + GPT | identical | The required &amp; entity was replaced with a word. |
| hu | `layout_key_geometry_title` | Mistral + GPT | identical | The required &amp; entity was replaced with a word. |
| hu | `import_preview_layout_geometry_change` | Mistral + GPT | identical | The required &amp; entity was replaced with a word. |
| in | `input_swipe_distance_threshold_desc` | Gemini + GPT | – | 'Subkey slider/peristiwa' is a mixed-language phrase that obscures the two types of subkey. |
| ja | `privacy_swipe_data_exported#other` | Gemini + GPT | – | で reads as the means or format of export rather than its destination. |
| lv | `clipboard_backup_skipped_too_large#zero` | Gemini + GPT | – | The singular adjective does not agree with the counted entries. |
| lv | `clipboard_delete_selected_result#one` | Gemini + GPT | – | Uses the clipboard entry term and avoids fixed plural agreement with the independent deleted count. |
| pl | `short_swipe_tap_hint` | Fable + Mistral | identical | Glossary forbids 'przesunięcie'; swipe must use stem 'gest'. |
| pl | `accessibility_swipe_complete_desc` | Fable + Mistral | identical | Glossary forbids 'przesuwanie'; swipe must use stem 'gest'. |
| pl | `advanced_swipe_debug_log_desc` | Fable + Mistral | identical | Glossary forbids 'przesuwanie'; swipe must use stem 'gest'. |
| pl | `swipe_context_rescoring_desc` (**fixed** in `bbb260652`) | Fable + Mistral | identical | Glossary requires the stem 'podpowi' for 'suggestion'; 'sugestia' is not allowed. |
| pl | `autocorrect_min_word_frequency_desc` | Fable + Mistral | identical | XML entity &gt; lost relative to English source. |
| pl | `clipboard_swipe_delete_title` | Fable + Mistral | identical | Glossary forbids stem 'przesunię' for swipe; use 'gest'. |
| pt | `swipe_engine_mode_desc` | Fable + Gemini | – | Glossary: layout must be 'layout', not 'disposição' |
| pt | `swipe_context_rescoring_title` | Fable + Gemini | – | Glossary: swipe must use the stem 'desliz', not 'gestos' |

## 7. Where model agreement was wrong

Recorded because the next pass will meet the same traps.

- **Fraction-only plural categories.** The reviewers proposed 79 "corrections" of Czech `#many`
  items to the genitive plural (Mistral 51, GPT 27, Gemini 1) and Gemini as arbiter accepted a
  run of them in a trial; Gemini made the same proposal for a Ukrainian `#other` item. The 2026-10-22 audit §6 item 4 already settled this. The filter now
  drops such proposals outright.
- **Register that the file does not use** (ko *-십시오*), accepted by reviewer and arbiter.
- **A grammar claim about the wrong referent**: cs `clipboard_filter_match_any` ("any" agrees
  with the filters, not with *Shoda*), fr `dict_legacy_freq_notice` (*La passer*: *la* is the
  frequency), tr `cmd_ctrl_lock_desc`.
- **An "invented clause" that the call site explains**: fil `voice_msg_tap_again` is appended to
  "Turn it on in Settings → Voice input", so "open the settings" is right.
- **Entities.** Reviewers asked for the English `&amp;` where the translation correctly uses the
  local word for "and".
- **Half a terminology change.** Most dropped proposals were correct in isolation and would have
  left a sibling or the rest of a block behind.

## 8. Glossary

Enforced in this pass (the file's dominant term, or `docs/i18n/glossary.json`):

| locale | concept | term applied | evidence |
|---|---|---|---|
| pl, uk | suggestion | *podpowiedź*, *підказка* | glossary stems; `collision_warning_body`, pl `swipe_context_rescoring_desc` |
| pt | default, media, password, save, record, decode | *padrão*, *mídia*, *senha*, *Salvar*, *registro*, *decodificar* | 7 to 46 uses each against 1 to 4 European outliers |
| pt | todo tab | *tarefas* | `cmd_clear_clipboard_desc` already says *tarefas*; the tab said *To-do* |
| es | media | *multimedia* | 21 against 9; one *medios* remains in `clipboard_filter_size_hint` |
| in | gesture, swipe data, non-breaking | *gestur*, *data geser*, *tak terputus* | glossary stems; all five *non-pecah* strings; one *gesekan* remains in `privacy_section_intro` |
| ko | private copy, ordinal indicator | *비공개 복사*, *서수 표시 기호* | the feature's own name in 9 strings; `cmd_ordinal` |
| nl | modifier, gesture tuning, pane | *modificatietoets*, *Gebaren afstellen*, *paneel* | 6 existing uses; both *Gebaarstemming* strings changed together |
| lv | haptic feedback, flick | *atgriezeniskā saite*, *īsais vilkums* | `accessibility_haptic_feedback_header`; 16 existing uses |
| zh-rCN | clip, register | *剪贴项*, *识别* / *计入* | 22 existing uses; all three *注册* strings |
| tr | Compose, ordinal indicator | *Compose*, *Sıra göstergesi* | `cmd_compose`, `cmd_ordinal` |

Open glossary questions, each a block that was deliberately not half-changed:

| locale | question | strings |
|---|---|---|
| tr | *sözcük* → *kelime* for "word": the glossary already prefers *kelime* (145 uses against 39). 40 proposals carry the swap; the arbiter accepted 3, which R2 then held, and two of those also carry the missing `collision_warning_body` clause | 40 |
| nl | *sleep* (16 strings) or *spoor* (6) for the swipe trail: the arbiter kept all 12 proposals to switch | 12 |
| de | *Pille* or *Kapselform* for the pill key shape; a consistent name for the bidi brace commands | 3 + 2 |
| pl | *akcent słaby* or *grawis* for grave; *gest krótkiego przesunięcia* against plain *gest* | 8 + 9 |
| uk | *портрет / пейзаж* or *книжкова / альбомна* in the orientation titles | 8 |
| fr | *clavier* or *disposition* in `pref_layouts_add` / `pref_layouts_remove_custom`; *Oublier* for `privacy_learned_forget` | 2 + 1 |
| es | *gesto* where the English says swipe | 9 |
| fa | *سدی* or *سدیل* for cedilla; the name of the Playground (*زمین بازی*) | 5 + 4 |
| fil | *Singsing* or *Ring* for the ring diacritic; *makina* or *engine* | 10 + 5 |
| ko | *축약형*, *바로가기* or *단축어* for the shortcuts of `collision_warning_*` | 3 |
| it | gender of *breve* (the four strings are feminine) | 4 |
| ru | *немая клавиша* for dead key (the Russian reviewer notes about 28 strings; the 2026-10-22 audit lists it too) | ~28 |
| cs, in, ro | the Go action key (`key_action_go`): *Spustit*, *Pergi*, and English "Go" in ro | 3 |

## 9. Not done

Items 1, 3 and 4 were done in the second pass (§11); the list is kept as written after the first.

1. **A second complete blind read for 16 locales** (es fa fil fr in it ja ko lv nl pt ro ru tr uk
   vi). It needs either OpenRouter credit (about 200 chunks) or about 44 Gemini calls through
   PAL, one at a time, at three to four minutes each.
2. The fraction-only plural items of `collision_warning_body` (cs `#many`; pl, ru, uk `#other`)
   were not given the restored clause. No integer count selects them.
3. `collision_warning_body` in fa, ko and tr still lacks the clause (fa and ko: §6.1; tr: §6.2,
   held with the *kelime* block).
4. TalkBack's sentence templates were not verified for `settings_version_long_click_label`.
5. `lintDebug` and any device check (truncation, RTL) were not run.
6. The 45 native-speaker questions of the 2026-11 review sheets were not revisited, and the
   sheets (`docs/i18n/review/2026-11/`) were not re-exported; they predate these edits.

## 10. Tests

| Commit | Command | Result |
|---|---|---|
| `bbb260652` | the four Translation* classes, `runPureTests` through `gradle-guard.sh` | `OK (19 tests)`, 19 of 19 ran |
| `f752d0b0a` | the same | `OK (19 tests)`, 19 of 19 ran |
| `146c91ed5` | the same | `OK (19 tests)`, 19 of 19 ran |

## 11. Second pass: second blind read of 16 locales (2026-12-20, later the same day)

The maintainer asked for the remaining reads to be finished with the Antigravity CLI (`agy`)
and the Codex CLI instead of OpenRouter. Codex could not be used: its login token was revoked
(HTTP 401) for the whole session. OpenRouter and PAL were not used again.

**Method.** The strings were extracted again from the tree after the first pass. Gemini 4 Neon
(`gemini-4-neon-high`, through `agy -p`, the whole prompt in one argument, no tools) read every
item of es fa fil fr in it ja ko lv nl pt ro ru tr uk vi blind, in six chunks per locale (96
calls, about 2.7 M input and 2.1 M output tokens, two processes at a time). Its 683 findings,
together with any earlier proposal for the same string, went to Claude Opus 5.5
(`claude-opus-5-5-high`, also through `agy`, 18 calls) as arbiter: Google proposes, Anthropic
confirms, and in 394 of the 683 an earlier reviewer (GPT, Mistral or Fable) had flagged the same
string. The same rules R1 to R4, the same mechanical filter and the same coordinator check
against the file followed. One guard was added: a Persian proposal may not lose zero-width
non-joiners (three accepted proposals had dropped all of theirs).

| locale | first blind read | second-read candidates | arbiter accepted | fixed | accepted, not applied | disputed |
|---|---|---|---|---|---|---|
| es | GPT-6.2 Sol | 37 | 12 | 8 | 4 | 17 |
| fa | GPT-6.2 Sol | 41 | 22 | 18 | 4 | 11 |
| fil | GPT-6.2 Sol | 58 | 28 | 17 | 11 | 28 |
| fr | GPT-6.2 Sol | 40 | 29 | 24 | 5 | 3 |
| in | GPT-6.2 Sol | 37 | 28 | 17 | 11 | 8 |
| it | GPT-6.2 Sol | 39 | 20 | 8 | 12 | 16 |
| ja | GPT-6.2 Sol | 22 | 8 | 7 | 1 | 13 |
| ko | GPT-6.2 Sol | 29 | 18 | 6 | 12 | 10 |
| lv | Fable 5.2 | 72 | 59 | 21 | 38 | 2 |
| nl | Fable 5.2 | 31 | 22 | 17 | 5 | 1 |
| pt | Fable 5.2 | 28 | 23 | 18 | 5 | 1 |
| ro | Fable 5.2 | 47 | 30 | 18 | 12 | 1 |
| ru | Fable 5.2 | 50 | 25 | 19 | 6 | 2 |
| tr | Fable 5.2 | 87 | 18 | 13 | 5 | 36 |
| uk | Fable 5.2 | 31 | 13 | 10 | 3 | 7 |
| vi | Fable 5.2 | 34 | 19 | 13 | 6 | 5 |
| **total** | | **683** | **374** | **234** | **140** | **161** |

The Opus arbiter accepted 55 % of what it was shown, against 8.7 % for Gemini Flash in the
first pass, so more of the filtering fell to the coordinator check: 140 accepted proposals
were dropped (the commit message says 139). Their reasons are the same classes as in §6.1:

- a partial terminology swap that would split a term the file uses consistently: lv *klips* →
  *ieraksts* (30 plural items; about 11 other strings keep *klips*), lv *playground*, ko
  full-width parentheses (11 of 39 strings), in *adegan* → *pemandangan* (2 of 20), in
  *joiner* / *superscript*, ro *combinat*, ro *sanitiz-*, uk *Комбіновані*, vi *ứng viên*;
- two different renderings proposed for one English word (es and it *flick*, ko and it "best
  effort", vi and ro *clips*);
- a claim that could not be verified: the Go / Next / Prev action-key labels in in, it, ja and
  ro; lv gender of "All / None"; nl *cyrillische*;
- button labels the English abbreviates on purpose (fr and pt Export/Import Clip);
- rewrites and preferences.

Keys, by locale:

| locale | keys |
|---|---|
| es | `appearance_secondary_label_size_desc`, `ctc_settings_beam_width_desc`, `theme_save_failed`, `input_swipe_distance_threshold_desc` |
| fa | `input_auto_space_before_desc`, `clipboard_sanitize_system_desc`, `import_preview_learned_trigrams`, `input_smart_punctuation_title` |
| fil | `settings_description`, `settings_section_input`, `dict_legacy_freq_dialog_message`, `input_learning_aggression_desc`, `input_context_boost_desc`, `input_frequency_scale_desc`, `autocorrect_activity_enable_desc`, `theme_shift_filled`, `autocorrect_char_match_threshold_title`, `privacy_on_device_learning_desc`, `import_preview_learned_desc` |
| fr | `gesture_max_speed_multiplier_desc`, `backup_section_export_clip`, `backup_section_import_clip`, `input_numpad_layout_high_first`, `input_numpad_layout_low_first` |
| in | `key_action_go`, `key_descr_superscript`, `key_descr_subscript`, `key_descr_zwnj`, `clipboard_sanitize_system_desc`, `input_swipe_distance_threshold_desc`, `theme_section_scenes`, `theme_scenes_desc`, `cmd_zwj_desc`, `cmd_zwnj_desc`, `settings_version_long_click_label` |
| it | `clipboard_exclude_password_managers_desc`, `input_swipe_distance_threshold_desc`, `clipboard_custom_rules_browse`, `theme_save_failed`, `clipboard_paste_incomplete`, `cmd_paste_pinned_1`, `cmd_paste_pinned_2`, `cmd_paste_pinned_3`, `cmd_paste_pinned_4`, `cmd_paste_pinned_5`, `voice_pack_error_sample_rate`, `key_action_next` |
| ja | `key_action_prev` |
| ko | `clipboard_exclude_password_managers_desc`, `accessibility_custom_duration_title`, `advanced_swipe_debug_log_desc`, `appearance_height_portrait_title`, `appearance_height_landscape_title`, `appearance_bottom_margin_portrait_title`, `appearance_bottom_margin_landscape_title`, `appearance_left_margin_portrait_title`, `appearance_right_margin_portrait_title`, `appearance_left_margin_landscape_title`, `appearance_right_margin_landscape_title`, `appearance_label_brightness_desc` |
| lv | `swipe_debug_trace_count`, `clipboard_delete_selected_title`, `clipboard_delete_selected_result`, `clipboard_added_to_pinned_result`, `clipboard_added_to_todos_result`, `clipboard_bulk_media_skipped`, `clipboard_merge_title`, `clipboard_merge_result`, `clipboard_clean_title`, `clipboard_clean_result`, `settings_version_long_click_label`, `theme_hints_all`, `theme_hints_none`, `theme_look_aurora_desc`, `clipboard_paste_incomplete`, `theme_pill_enter`, `theme_pill_action`, `theme_pill_numbers` |
| nl | `ctc_settings_intro`, `cmd_capslock_desc`, `cmd_backslash_n_desc`, `cmd_selection_mode_desc`, `theme_preview_bubble` |
| pt | `provenance_note_typo_correction_of`, `backup_section_export_clip`, `backup_section_import_clip`, `clipboard_todo_prefix_planned`, `backup_result_sections_missing` |
| ro | `key_action_go`, `clipboard_pinned_tab_desc`, `clipboard_backup_imported_entries`, `clipboard_backup_skipped_duplicates`, `key_descr_combining`, `settings_section_info`, `appearance_look_motion_fps_scene`, `clipboard_sanitize_links_title`, `clipboard_sanitize_system_desc`, `extra_keys_group_combining_characters`, `cmd_redo`, `cmd_redo_desc` |
| ru | `learning_data_forget_phrases_body`, `autocorrect_short_deletion_scope_title`, `backup_result_oversized_excluded`, `backup_password_weak_warning`, `theme_predefined_neon_electric_blue_desc`, `import_preview_skip_invalid_value` |
| tr | `clipboard_merge_result`, `clipboard_backup_skipped_too_large`, `appearance_label_brightness_desc` |
| uk | `backup_password_weak_warning`, `provenance_score_components`, `extra_keys_group_combining_characters` |
| vi | `input_swipe_distance_threshold_desc`, `clipboard_todo_tab_desc`, `key_descr_compose`, `clipboard_sanitize_system_desc`, `cmd_replace_text_menu_desc`, `clipboard_filter_size_hint` |

The 161 disputed rows of this pass (flagged by two families, kept by the arbiter) are mostly
GPT proposals from the first pass that Neon's reading of the same string happened to touch;
they are not listed again.

**The three items left open in §9.**

- `collision_warning_body` now carries the clause in fa, ko and tr. The fraction-only plural
  items (cs `#many`; pl, ru, uk `#other`) still do not.
- **TalkBack.** The template is `template_custom_hint_for_long_clickable_actions` in
  `strings_compositor.xml` of the public TalkBack sources (English: "%1$s and hold to %2$s";
  the label is %2$s). It was fetched for all 21 locales, and Gemini 4 Neon and Claude Opus 5.5
  were each asked whether the label is grammatical in its slot. Both, and the coordinator,
  agree on three changes: de *Kopieren der Versionsinformationen* ("Zum … doppeltippen und
  halten"), ja *バージョン情報をコピーする* ("…には"), ro *a copia informațiile despre versiune*
  ("pentru …"). tr *kopyalamak* ("… için") is confirmed. Open: nl (both models say the object
  cannot stand between "te" and the verb, with different fixes), cs (Opus only: a verbal noun
  after "K akci"), in (Neon only: *menyalin*). The lv proposal *kopētu* of the first pass was
  wrong: the Latvian template is "Ja vēlaties %2$s", which takes the infinitive. A check with
  TalkBack on a phone is still the real test.

| locale | TalkBack template | label after this pass |
|---|---|---|
| cs | K akci %2$s slouží %1$s a podržení | kopírovat informace o verzi |
| de | Zum %2$s %1$s und halten | Kopieren der Versionsinformationen |
| es | %1$s y mantén pulsado para %2$s | copiar información de versión |
| fa | برای %2$s، ‏%1$s و نگه دارید | کپی اطلاعات نسخه |
| fil | %1$s at mag-hold para %2$s | kopyahin ang impormasyon ng bersyon |
| fr | %1$s et maintenir enfoncé pour %2$s | copier les informations de version |
| hu | %1$s és tartsa lenyomva a következőhöz: %2$s | verzióinformáció másolása |
| in | %1$s dan tahan untuk %2$s | salin info versi |
| it | %1$s e tieni premuto per %2$s | copiare le informazioni sulla versione |
| ja | %2$sには%1$sして長押しします | バージョン情報をコピーする |
| ko | %2$s하려면 %1$s하고 유지하세요 | 버전 정보 복사 |
| lv | Ja vēlaties %2$s, %1$s un turiet | kopēt versijas informāciju |
| nl | %1$s en houd vast om te %2$s | versie-informatie kopiëren |
| pl | %1$s i przytrzymaj, aby %2$s | skopiować informacje o wersji |
| pt | %1$s e mantenha pressionado para %2$s | copiar informações da versão |
| ro | %1$s lung pentru %2$s | a copia informațiile despre versiune |
| ru | %1$s и удерживайте, чтобы %2$s | скопировать информацию о версии |
| tr | %2$s için %1$s ve basılı tutun | sürüm bilgisini kopyalamak |
| uk | %1$s і утримуйте, щоб %2$s | скопіювати інформацію про версію |
| vi | %1$s và giữ để %2$s | sao chép thông tin phiên bản |
| zh-rCN | %1$s并按住即可%2$s | 复制版本信息 |

**Glossary, second pass.** Enforced: fa *بریده‌دان* (all five remaining *کلیپ‌بورد*), in
*clipboard* (all five *papan klip*) and *data geser* (the last *gesekan*), pt *layout* (132
against 1) and *deslize rápido* for flick, fr *disposition* in the add/remove layout pair and
*glissé court* for flick, ro *decupaj* and *glisare scurtă*, ru *выделение* for text selection
(37 uses), *приватный*, *выученный*, *Комбинируемый*, uk *підказка*, lv *sediļa* (all five
cedilla strings), tr *kelime* in the four strings it fixed for other reasons, vi *đoạn cắt* and
*vuốt ngắn*. New open questions: lv *klips* or *ieraksts* for a clipping, and the `#zero` forms
of seven clipboard plurals (three model families say they need the genitive plural); lv and de
"pill" (*tablete*, *Pille*); ko full-width parentheses; in *adegan*; ru and uk
`input_suggestion_bar_opacity_title` still says "transparency".

**Tests.** The four Translation* classes: `OK (19 tests)`, 19 of 19 ran, before the rebase and again on the rebased tree.

**Still not done.** A native-speaker review; `lintDebug`; device checks; Codex as a third
reviewer (login revoked); the review sheets of `docs/i18n/review/2026-11/` were not re-exported.

## 12. Third round: cs, de, hu, pl, zh-rCN (2026-12-23)

**Why.** The maintainer asked whether a newer model justifies another pass. No published
per-language error-detection result exists for GPT-6.3/6.2 Astra or Gemini 4 Carbon, Neon or
Helium. Older models miss most errors: the best of over 50 reached an MCC of 0.36 at spotting
grammar errors ([M-GATE](https://arxiv.org/abs/2608.03803)), and fusing different models beats
repeated calls to one ([Beyond Prompts](https://arxiv.org/abs/2610.33741)). These five locales
were the ones no Gemini 4 model had read in full (§11 covered the other 16), so they got the same
treatment. The reason is a different vendor, not a newer model.

**Method.** As §11: `gemini-4-neon-high` read every item blind (30 calls), `claude-opus-5-5-high`
arbitrated (5 calls), both through `agy`; then rules R1 to R4 and the coordinator check. de and
zh-rCN ran first as a pilot; the rule for going on was at least 12 surviving fixes, 6 of them real
defects.

| locale | candidates | arbiter accepted | applied | matching strings also changed |
|---|---|---|---|---|
| de | 29 | 15 | 15 | 0 |
| zh-rCN | 21 | 5 | 5 | 1 |
| cs | 33 | 26 | 26 | 0 |
| hu | 44 | 22 | 17 | 1 |
| pl | 38 | 32 | 28 | 4 |
| **total** | **165** | **100** | **91** | **6** |

**Not applied (9), each a partial swap:** "&amp;" to "and" in the Backup & Restore name (hu, pl;
three strings each, while the section title and the plural items keep "&amp;"); hu *playground*
(two plural items; `swipe_debug_clear_traces_playground` keeps it); pl `theme_section_looks`
(*wyglądy* stays in three strings).

**Changed by the coordinator.** zh-rCN `gif_enable_desc` and
`autocorrect_short_deletion_scope_title` were reworded to the file's own terms (*GIF 表情*,
*删成短词*). Matching strings, so that a term does not split: zh-rCN `settings_faq_numbers_a` (the
renamed Activities section), hu `gif_enable_desc`, pl `cmd_combining_grave` and its `_desc` (all
grave accents are now *ciężki*; §6 had left this open) and the two keyboard-height titles (all
orientation labels are now adverbs).

Machine review, not a native-speaker review.

**Tests.** The four Translation* classes, `SettingsSearchLocalizationTest` and
`CommandCatalogLocalizationTest`: `OK (29 tests)`.
