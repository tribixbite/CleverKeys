# Language-Specific Dictionary Manager

## Overview

Per-language storage for custom and disabled words. Each language has its own word lists so that customizations in one language don't affect others.

## Key Files

| File | Class/Function | Purpose |
|------|----------------|---------|
| `src/main/kotlin/tribixbite/cleverkeys/WordPredictor.kt` | `loadDisabledWords()`, custom-word loading | Language-aware loading for tap prediction (`OptimizedVocabulary`, the neural-era consumer, was deleted 2026-08-18 — ADR-011) |
| `src/main/kotlin/tribixbite/cleverkeys/swipe/CtcEngineAdapter.kt` / `swipe/GeometricEngineAdapter.kt` | Lexicon merge (`CtcLexiconMerge`) | Swipe engines read the same per-language keys: custom words − disabled words |
| `src/main/kotlin/tribixbite/cleverkeys/LanguagePreferenceKeys.kt` | `customWordsKey()`, `disabledWordsKey()` | Key generation |
| `src/main/kotlin/tribixbite/cleverkeys/DictionaryDataSource.kt` | Constructor parameter | Language code support |
| `src/main/kotlin/tribixbite/cleverkeys/activities/DictionaryManagerActivity.kt` | Tab generation | Multi-language UI |

## Storage Format

### Current (Global)
```
custom_words = {"word1": freq, "word2": freq, ...}
disabled_words = ["word1", "word2", ...]
```

### New (Per-Language)
```
custom_words_en = {"word1": freq, ...}
custom_words_es = {"café": freq, ...}
disabled_words_en = ["word1", ...]
disabled_words_es = ["palabra", ...]
```

## Implementation

### Key Generation

```kotlin
object LanguagePreferenceKeys {   // LanguagePreferenceKeys.kt — codes are lower-cased
    fun customWordsKey(languageCode: String) = "custom_words_${languageCode.lowercase()}"
    fun disabledWordsKey(languageCode: String) = "disabled_words_${languageCode.lowercase()}"
    fun swipePriorityKey(languageCode: String) = "swipe_priority_${languageCode.lowercase()}"   // 2026-10-08

    // Copies the global keys to the "en" keys once; returns true when it ran.
    fun migrateToLanguageSpecific(prefs: SharedPreferences): Boolean {
        if (prefs.getInt("lang_pref_migration_version", 0) >= 1) return false

        val editor = prefs.edit()
        val globalCustom = prefs.getString("custom_words", null)
        if (globalCustom != null && globalCustom != "{}" && !prefs.contains(customWordsKey("en"))) {
            editor.putString(customWordsKey("en"), globalCustom)
        }
        val globalDisabled = prefs.getStringSet("disabled_words", null)
        if (globalDisabled != null && globalDisabled.isNotEmpty() && !prefs.contains(disabledWordsKey("en"))) {
            editor.putStringSet(disabledWordsKey("en"), globalDisabled)
        }
        editor.putInt("lang_pref_migration_version", 1)
        editor.apply()
        return true
    }
}
```

### Consumer Integration

`OptimizedVocabulary` (the original consumer of these keys) was deleted with the neural
engine on 2026-08-18 (ADR-011). The per-language keys are now read in two places:

```kotlin
// WordPredictor.kt (tap prediction) — language-specific keys since v1.1.92:
private fun loadDisabledWords() {
    val language = dictionaryLanguage
    val disabledWordsKey = LanguagePreferenceKeys.disabledWordsKey(language)
    val disabledSet = CtcGreekOrthography.withRepairedSpellings(
        language, prefs.getStringSet(disabledWordsKey, emptySet()) ?: emptySet(),
    )
    // ...
}
// custom words: prefs.getString(LanguagePreferenceKeys.customWordsKey(language), "{}")
```

The swipe engines consume the same keys through their lexicon merges: `CtcEngineAdapter`
builds `(bundled lexicon + custom words) − disabled words` per active language via
`swipe/ctc/CtcLexiconMerge.kt`; `GeometricEngineAdapter` (`userWordsOf` +
`swipe/geometric/GeometricUserWordMerge.kt`) prepends custom words (custom overrides
disabled, matching `WordPredictor` semantics) and filters disabled words; for bundled `en`
it also runs the CTC merge over `en_enhanced.json` for contraction base frequencies
(`swipe/PairingBaseFrequencies.kt`). Both rebuild on a content-hash change of (custom-words JSON, disabled set).

### DisabledDictionarySource

```kotlin
class DisabledDictionarySource(          // DictionaryDataSource.kt
    private val prefs: SharedPreferences,
    private val languageCode: String? = null  // null = legacy global key
) : DictionaryDataSource {
    private val disabledWordsKey: String
        get() = if (languageCode != null) {
            LanguagePreferenceKeys.disabledWordsKey(languageCode)
        } else {
            PREF_DISABLED_WORDS_LEGACY
        }

    fun getDisabledWords(): Set<String> =
        prefs.getStringSet(disabledWordsKey, emptySet()) ?: emptySet()
}
```

## UI - DictionaryManagerActivity

### Tab Generation

The tab order is `DictionaryTabPlan.plan(primary, secondary, bindings, installedPacks)` (a pure
object at the end of `DictionaryManagerActivity.kt`, pinned by `DictionaryTabPlanTest`):

- Single language: `Active`, `Disabled`, `User Dict`, `Custom` for the primary. The titles carry
  the language (`Active [Spanish]`) unless it is English.
- Multi-Language with a secondary: `Active [..]`, `Disabled [..]`, `Custom [..]` for the primary,
  then `User Dict`, then the same three for the secondary.
- Then `Active` / `Disabled` / `Custom` for every language a layout is bound to that is not
  already shown, in layout order.
- Then one `Custom` tab for each installed language pack not already shown.

### Implementation

`setupViewPager()` builds one `WordListFragment.newInstance(type, code)` per planned tab
(`TabType.ACTIVE` / `DISABLED` / `USER` / `CUSTOM`; `code` is null for User Dict), attaches the
titles with a `TabLayoutMediator`, and uses `TabLayout.MODE_SCROLLABLE` when there are more than
4 tabs (`MODE_FIXED` otherwise).

## Swipe priority and the legacy custom-word frequency (2026-10)

- **`swipe_priority_<lang>`** (JSON, `LanguagePreferenceKeys.swipePriorityKey`): per-word
  `SwipePriority { NORMAL(0), HIGH(1), HIGHEST(2) }` (`SwipePriority.kt`), read/written through
  `DictionaryManager.getSwipePriority(word)` / `setSwipePriority(word, priority)`
  (`DictionaryManager.kt:249-272`). The "Prefer … when swiping?" offer raises a word to HIGH first.
  Evidence and the bonus/collateral numbers: `docs/eval/2026-10-08-user-swipe-priority.md`.
- **`swipe/UserLexiconInputs`** (`read(prefs, lang)`) bundles the three per-language inputs the
  CTC lexicon merge consumes — `customJson` (`custom_words_<lang>`), `disabled`
  (`disabled_words_<lang>`) and `priorityJson` (`swipe_priority_<lang>`) — and
  `swipe/LexiconContentVersion` hashes them so raising/lowering a priority rebuilds the trie
  exactly like adding a word.
- **Legacy frequency 100**: every pre-2.0 writer stored custom words at frequency 100; the
  default is 255 since `4525eb9c`. `LegacyCustomWordFrequency` (pure) drives the Custom-tab
  offer, `CustomDictionarySource.raiseLegacyFrequencies` raises only words still at 100, and the
  dismissal is the per-language pref `legacy_custom_freq_offer_dismissed`
  (`.claude/skills/dictionary-pipeline/SKILL.md` "Legacy frequency 100").

## Data Sources

| Source | Description |
|--------|-------------|
| `MainDictionarySource` | Active words from vocabulary |
| `DisabledDictionarySource` | Words excluded from predictions |
| `CustomDictionarySource` | User-added words with frequencies |
| `UserDictionarySource` | Android system user dictionary (global) |

## Migration

- On first launch after update, `migrateToLanguageSpecific()` copies global data to "en" keys
- Uses `lang_pref_migration_version` flag to track migration status
- Android User Dictionary remains global (system-level)

## Backup/Restore

The dictionaries export (`BackupRestoreManager`) groups the per-language keys by language:
```json
{
  "custom_words_by_language": {"en": {...}, "es": {...}},
  "swipe_priority_by_language": {"en": {...}},
  "disabled_words_by_language": {"en": [...], "es": [...]}
}
```
A 1.x settings export that carries `custom_words_<lang>` / `disabled_words_<lang>` keys is still
read on import (`backup/SettingsImportPlanBuilder.kt`).
