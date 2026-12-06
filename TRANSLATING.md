# Translating CleverKeys

CleverKeys' menus, settings and messages are translated into 21 languages. Almost all of that
text was written by a machine translator and then checked by AI models, not by people who speak
the language. It is probably understandable, but some of it will read wrong to a native speaker:
the wrong word for a phone feature, a stiff phrase, a sentence that is too long for its button.
If you speak one of these languages well, you can fix that. You do not need to be a developer.

## The languages

| Language | Code | Review sheets | Strings file |
|---|---|---|---|
| Chinese (Simplified) | `zh-rCN` | [sheets](docs/i18n/review/2026-11/zh-rCN/) | [strings.xml](res/values-zh-rCN/strings.xml) |
| Czech | `cs` | [sheets](docs/i18n/review/2026-11/cs/) | [strings.xml](res/values-cs/strings.xml) |
| Dutch | `nl` | [sheets](docs/i18n/review/2026-11/nl/) | [strings.xml](res/values-nl/strings.xml) |
| Filipino | `fil` | [sheets](docs/i18n/review/2026-11/fil/) | [strings.xml](res/values-fil/strings.xml) |
| French | `fr` | [sheets](docs/i18n/review/2026-11/fr/) | [strings.xml](res/values-fr/strings.xml) |
| German | `de` | [sheets](docs/i18n/review/2026-11/de/) | [strings.xml](res/values-de/strings.xml) |
| Hungarian | `hu` | [sheets](docs/i18n/review/2026-11/hu/) | [strings.xml](res/values-hu/strings.xml) |
| Indonesian | `in` | [sheets](docs/i18n/review/2026-11/in/) | [strings.xml](res/values-in/strings.xml) |
| Italian | `it` | [sheets](docs/i18n/review/2026-11/it/) | [strings.xml](res/values-it/strings.xml) |
| Japanese | `ja` | [sheets](docs/i18n/review/2026-11/ja/) | [strings.xml](res/values-ja/strings.xml) |
| Korean | `ko` | [sheets](docs/i18n/review/2026-11/ko/) | [strings.xml](res/values-ko/strings.xml) |
| Latvian | `lv` | [sheets](docs/i18n/review/2026-11/lv/) | [strings.xml](res/values-lv/strings.xml) |
| Persian | `fa` | [sheets](docs/i18n/review/2026-11/fa/) | [strings.xml](res/values-fa/strings.xml) |
| Polish | `pl` | [sheets](docs/i18n/review/2026-11/pl/) | [strings.xml](res/values-pl/strings.xml) |
| Portuguese | `pt` | [sheets](docs/i18n/review/2026-11/pt/) | [strings.xml](res/values-pt/strings.xml) |
| Romanian | `ro` | [sheets](docs/i18n/review/2026-11/ro/) | [strings.xml](res/values-ro/strings.xml) |
| Russian | `ru` | [sheets](docs/i18n/review/2026-11/ru/) | [strings.xml](res/values-ru/strings.xml) |
| Spanish | `es` | [sheets](docs/i18n/review/2026-11/es/) | [strings.xml](res/values-es/strings.xml) |
| Turkish | `tr` | [sheets](docs/i18n/review/2026-11/tr/) | [strings.xml](res/values-tr/strings.xml) |
| Ukrainian | `uk` | [sheets](docs/i18n/review/2026-11/uk/) | [strings.xml](res/values-uk/strings.xml) |
| Vietnamese | `vi` | [sheets](docs/i18n/review/2026-11/vi/) | [strings.xml](res/values-vi/strings.xml) |

The English original is [`res/values/strings.xml`](res/values/strings.xml). Indonesian uses the
old code `in`, not `id`; that is what Android expects for this app, so leave it as it is.

This page is about the app's own text. Typing in a language (keyboard layouts, word lists, swipe)
is separate: see "Multi-Language Swipe Typing" in the [README](README.md).

## Way 1: review your language's sheet (recommended)

Each language has a folder `docs/i18n/review/2026-11/<code>/` with up to three spreadsheets
(CSV files) holding the text that was added or changed since late September 2026:

1. `1-translate.csv`: text that is still in English. Write the translation in the
   `your_translation` column, or leave it empty if the English should stay (a name, or a word
   your language really uses).
2. `2-check.csv`: the open questions for native speakers. Each row has a question in the
   `why_check` column, for example "two spellings are used, pick one" or "the agreed word for
   *clipboard* is not used here, is that right?". Write the corrected text in `your_fix`, or leave
   it empty if the current text is right. This sheet is the most useful one to do.
3. `3-read-through.csv`: every other new or changed translation, with no known problem. Optional:
   fix anything that reads wrong in `your_fix`.

In every row, write the whole corrected text, not just the changed word, and leave the other
columns alone. The `where` column says where the text appears in the app, and `notes` lists the
placeholders and any length limit.

Open the file in LibreOffice, Excel or Google Sheets and save it as CSV with UTF-8 encoding, or
edit it on GitHub directly. Then open a pull request with the file, or attach it to a new
[issue](https://github.com/tribixbite/CleverKeys/issues). A developer imports it with
`scripts/export_translation_review.py --import`, which refuses any cell that breaks a placeholder.
More detail: [the sheets' README](docs/i18n/review/2026-11/README.md).

The sheets were made in November 2026. Text added after that is only in `strings.xml`.

## Way 2: fix a string directly

**Without git:** open an [issue](https://github.com/tribixbite/CleverKeys/issues) and give, for
each string:

- the language,
- the string's name if you know it (the `name="..."` in `strings.xml`, for example
  `clipboard_edit_error`), or where in the app you saw it,
- the current text,
- the better text.

**With git or the GitHub editor:** edit `res/values-<code>/strings.xml` (the file linked in the
table) and open a pull request. Change only the text between `>` and `</string>`. Never change a
`name`, and do not add strings that are not in the English file.

## Rules that keep the app working

These are checked automatically (`TranslationFormatParityTest`); a mistake can crash the app in
your language only, so the pull request will be stopped until it is fixed.

- **Placeholders stay.** `%1$s`, `%2$d`, `%s`, `%d` are replaced by a name or a number when the
  app runs. Keep every placeholder the English text has, with the same number and letter. You
  may move them inside the sentence (`%2$d of %1$s` is fine), but do not add, drop or change one.
- **A percent sign.** If the text has placeholders, a real percent sign is written `%%`
  (`Min: %1$d%%`). If it has none, a plain `%` is allowed only on a string that carries
  `formatted="false"`, and that attribute must stay; the English file shows which strings have it.
- **Apostrophes** are written `\'` (`l\'entrée`, `Pas d\'application`). A bare `'` breaks the
  build.
- **Straight double quotes** are written `\"`, or use your language's typographic quotes
  (“ ” „ « »). A bare `"` is silently removed from the text on the phone.
- **`\n`** is a line break. Keep it where the English has it.
- **Plurals.** Some entries are a `<plurals>` block with `<item quantity="one">`,
  `<item quantity="other">` and so on. Translate each item; the `other` item must keep all the
  English placeholders. Languages with more plural forms may add items such as `few` or `many`.
- **Length.** Button labels, setting titles and suggestion-bar text have little room. Titles may be
  at most about twice as long as the English, and suggestion-bar text at most 1.75 times
  (`TranslationLengthTest`). If your language needs more, a shorter word is better than a
  cut-off label.
- **Names stay.** Key names and codes such as Ctrl, Alt, Tab, ZWNJ and ISO 8601, and theme names
  such as Rosé Pine, are kept in English.

Word choices that the translations already agree on for each language (the words for swipe,
clipboard, layout and so on) are in [`docs/i18n/glossary.json`](docs/i18n/glossary.json). Follow
it unless it is wrong; if it is wrong, say so.

## Checking a translation on a phone

On Android 13 and later, pick the language under Settings → Apps → CleverKeys → Language (from
v2.0.0 the app lists its translations there); on older versions it follows the system language.
To see your translation:

1. Install CleverKeys (from [Releases](https://github.com/tribixbite/CleverKeys/releases) or
   F-Droid). A fix you made only shows after it is merged and a new version is built.
2. On Android 13 or later, choose your language under Settings → Apps → CleverKeys → Language.
   On older versions, go to Settings → System → Languages (the name varies by phone), add your
   language and move it to the top.
3. Open CleverKeys' settings and use the keyboard. Look for cut-off labels as well as wording.

Developers with adb can do the same from a computer on Android 13 or later:
`adb shell "cmd locale set-app-locales tribixbite.cleverkeys --user 0 --locales de"` (use your
code; `--locales ''` goes back to the system language).

## Adding a new language

Open an issue first and say which language. A new language needs a complete
`res/values-<code>/strings.xml` with every string of the English file, plus build and test changes
that a developer makes (the language list in `build.gradle` and the translation tests). You can
start from the English file and translate it; a machine-translated first version is acceptable if
you then review it.

Thank you.
