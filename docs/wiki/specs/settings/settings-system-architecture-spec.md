---
title: Settings System Architecture - Technical Specification
description: Architectural overview of the CleverKeys settings system — Defaults singleton, Config, ConfigurationManager, and Material 3 Compose UI.
status: implemented
version: v1.5.0
---

# Settings System Architecture

## Overview

The settings system manages user preferences through SharedPreferences, provides a Material 3 Compose UI for configuration, and applies settings at runtime via the `Config` singleton. All compile-time default values are centralized in the `Defaults` object inside `Config.kt` to prevent mismatches between UI display and actual behavior.

This document covers the cross-cutting architecture (defaults, Config singleton, ConfigurationManager, UI shell). Per-area details — labels, ranges, validation, and screenshots — live in the dedicated area specs (see [Per-Area Settings Specs](#per-area-settings-specs)).

## Key Components

| File | Class/Function | Purpose |
|------|----------------|---------|
| `src/main/kotlin/tribixbite/cleverkeys/Config.kt` | `Config`, `Defaults` | Global configuration class, centralized defaults |
| `src/main/kotlin/tribixbite/cleverkeys/activities/SettingsActivity.kt` | `SettingsActivity` | Settings shell — hosts the Compose screen, launchers, and search index |
| `src/main/kotlin/tribixbite/cleverkeys/ui/settings/` | `SettingsScreen`, `SettingsSearch`, controls/dialogs/persistence | Decomposed settings UI layer (v1.5.0 refactor) |
| `src/main/kotlin/tribixbite/cleverkeys/ui/settings/sections/` | 20 section composables (`AppearanceSection`, `ClipboardSection`, ...) | One file per collapsible section |
| `src/main/kotlin/tribixbite/cleverkeys/ConfigurationManager.kt` | `ConfigurationManager` | Owns Config + FoldStateTracker; observes prefs and notifies listeners |
| `src/main/kotlin/tribixbite/cleverkeys/DirectBootAwarePreferences.kt` | `DirectBootAwarePreferences` | Device-protected preferences for direct-boot scenarios |
| `src/main/kotlin/tribixbite/cleverkeys/theme/KeyboardTheme.kt` | `KeyboardTheme` | Theme data and application |
| `src/main/kotlin/tribixbite/cleverkeys/backup/SettingsDefaults.kt` | `SETTINGS_DEFAULTS` | Backup/restore default snapshot (derived from `Defaults` via `PrefValue.toExportableValue()`) |

## Architecture

```
SettingsActivity (Material 3 Compose)
    ├── SettingsScreen (one scrolling column of collapsible sections, in this order,
    │   ui/settings/SettingsScreen.kt)
    │   ├── Test Keyboard, Activities
    │   ├── Swipe Typing, Appearance, Swipe Trail
    │   ├── Input Behavior, Auto-Correction, Gesture Tuning
    │   ├── Accessibility, Clipboard, GIF Panel, Voice input
    │   ├── Backup & Restore, Multi-Language, Privacy & Data, Advanced
    │   └── Information & Actions, Help & FAQ, Support
    ├── Config (reads SharedPreferences)
    └── ConfigurationManager (observes prefs, notifies ConfigChangeListeners)

Defaults Architecture:
    └── Defaults object (Config.kt:24)
        ├── Single source of truth for all compile-time defaults
        ├── Referenced by Config refresh
        ├── Referenced by SettingsActivity loadCurrentSettings()
        └── Referenced by SETTINGS_DEFAULTS via PrefValue.toExportableValue()

Storage Strategy:
    ├── SharedPreferences (settings data)
    ├── DirectBootAwarePreferences (device-protected storage)
    ├── App-specific storage (getExternalFilesDir)
    └── Scoped storage (Android 11+)
```

## Configuration

### Defaults Object

The `Defaults` object (`Config.kt:24`) centralizes all app default values:

```kotlin
// Config.kt (abridged; line numbers per current source)
object Defaults {
    // Appearance
    const val THEME = tribixbite.cleverkeys.theme.KeyboardLooks.CLEVERKEYS // :29 ("look_cleverkeys")
    const val KEYBOARD_HEIGHT_PORTRAIT = 27    // :32
    const val KEYBOARD_HEIGHT_LANDSCAPE = 40   // :33
    const val KEY_OPACITY = 100                // :36

    // Input Behavior / Haptics
    const val LONGPRESS_TIMEOUT = 600          // :127
    const val HAPTIC_ENABLED = true            // :117
    const val VIBRATE_CUSTOM = false           // :114
    const val VIBRATE_DURATION = 20            // :115

    // Swipe decoding
    const val SWIPE_ENGINE_MODE = "ctc"        // :519
    const val CTC_BEAM_WIDTH = 100             // :529
    const val ONNX_XNNPACK_THREADS = 2         // :498
    const val SWIPE_TYPING_ENABLED = true      // :242

    // Gestures (units: % of key diagonal)
    const val SHORT_GESTURE_MIN_DISTANCE = 28  // :172
    const val SHORT_GESTURE_MAX_DISTANCE = 140 // :178
    const val TAP_DURATION_THRESHOLD = 150     // :151

    // Clipboard
    const val CLIPBOARD_HISTORY_ENABLED = true              // :367
    const val CLIPBOARD_HISTORY_LIMIT = "0"                 // :376 (unlimited)
    const val CLIPBOARD_EXCLUDE_PASSWORD_MANAGERS = true    // :388

    // ... the other constants, organized by category
}
```

For exact current values per area, see the per-area specs ([Appearance](appearance-spec.md), [Input Behavior](input-behavior-spec.md), [Haptics](haptics-spec.md)).

### Settings Categories

| Section | Key Settings |
|---------|--------------|
| Swipe Typing | `swipe_typing_enabled`, `swipe_engine_mode`, `swipe_on_password_fields`; `ctc_beam_width` is on the CTC settings screen (`CtcSettingsActivity`) |
| Appearance | `keyboard_height`, margins, opacities, borders, look and scene switches |
| Input Behavior | word prediction, `autocapitalisation`, `smart_punctuation`, `longpress_timeout`, key repeat, `number_row`, `show_numpad` |
| Gesture Tuning | `short_gesture_min_distance` / `short_gesture_max_distance`, `subkey_popover_enabled`, `double_space_to_period`, swipe-recognition floors, slider speed |
| Accessibility | `vibration_enabled`, `vibrate_custom`, `vibrate_duration`, five `haptic_*` switches |
| Clipboard | `clipboard_history_enabled`, `clipboard_history_limit`, exclusions, media |
| Privacy & Data | `on_device_learning_enabled`, the four use-learned-data switches, `privacy_collect_swipe`, `privacy_collect_performance` |
| Advanced | `custom_terminal_packages`, `ime_default_prompt_enabled`, `debug_enabled`, `swipe_show_debug_scores` |

The theme is chosen in Theme Manager and the layouts in Layout Manager (both opened from the
Activities section), not in a settings section.

## Settings Search

The settings screen has a search box that finds any control by title or keyword and scrolls to it:

- `SearchableSetting` (`ui/settings/SettingsSearch.kt:135`) carries `title`, `keywords`, `sectionName`, an `expandSection` lambda, and an optional `gatedBy` key (e.g. a setting hidden behind the swipe-typing toggle).
- The index is **generated from the actual control titles** — `scripts/generate_settings_search_index.py` scans the section composables so every rendered control is findable; a drift test keeps the index complete.
- Selecting a result expands the owning collapsible section and animates the scroll to the control's measured position (`SettingsSearch.kt:95`: `scrollState.animateScrollTo(maxOf(0, position - 16))`).
- Gated results (`gatedBy != null`) are handled at `SettingsSearch.kt:236-237`: when the gate is disabled, search navigates to the gate toggle instead of a hidden control.

## Public API

### Config

`Config` is constructed by `ConfigurationManager` and exposed as a global singleton via the companion object (`Config.kt:2397`, `globalConfig` at `:2516`; the snippet is abridged):

```kotlin
class Config private constructor(
    private val _prefs: SharedPreferences,
    res: Resources,
    @JvmField val handler: IKeyEventHandler?,
    foldableUnfolded: Boolean?
) {
    // From preferences
    @JvmField var layouts: List<KeyboardData?> = emptyList()
    @JvmField var show_numpad = false
    @JvmField var haptic_enabled = Defaults.HAPTIC_ENABLED
    // ... the other @JvmField vars sourced from Defaults

    companion object {
        private var _globalConfig: Config? = null

        fun globalConfig(): Config          // throws a descriptive error when not yet built
        fun globalConfigOrNull(): Config? = _globalConfig
        fun globalPrefs(): SharedPreferences = globalConfig()._prefs
    }
}
```

### ConfigurationManager

`ConfigurationManager` owns the `Config` instance, observes SharedPreferences, and uses the observer pattern to decouple config refresh from config propagation:

```kotlin
class ConfigurationManager(
    private val context: Context,
    private val config: Config,
    private val foldStateTracker: FoldStateTracker
) : SharedPreferences.OnSharedPreferenceChangeListener {

    private val listeners = mutableListOf<ConfigChangeListener>()

    init {
        foldStateTracker.setChangedCallback {
            refresh(context.resources)
        }
    }
    // refresh, addListener, onSharedPreferenceChanged, etc.
}
```

Components that need to respond to config changes implement `ConfigChangeListener` and register with `ConfigurationManager`.

### SettingsActivity

`SettingsActivity` is a `ComponentActivity` (and a
`SharedPreferences.OnSharedPreferenceChangeListener`) that uses Material 3 Compose. Its
`onCreate` calls `setContent { KeyboardTheme { SettingsScreen() … } }`
(`activities/SettingsActivity.kt:1045-1048`). `SettingsScreen` is an extension function on the
activity (`ui/settings/SettingsScreen.kt:73`): a `Column` with `verticalScroll` that calls each
section composable in turn (`TestKeyboardSection()`, `ActivitiesSection()`, … `SupportSection()`).
Each section is likewise an extension on `SettingsActivity`, which holds the expanded flags and
the setting values as state.

## Implementation Details

### Settings UI Components

```kotlin
// ui/settings/SettingsControls.kt:187 (signature; `enabled = false` draws it visible but inert)
@Composable
internal fun SettingsActivity.SettingsSwitch(
    title: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    highlightId: String? = null,
    enabled: Boolean = true
)

// ui/settings/SettingsControls.kt:250 (further optional parameters left out)
@Composable
internal fun SettingsActivity.SettingsSlider(
    title: String,
    description: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    /** Distance between two stops, in [value]'s unit; the Compose step count is derived from it. */
    increment: Float,
    onValueChange: (Float) -> Unit,
    displayValue: String,
    /** False = visible but inert and dimmed; see [SettingsSwitch]'s `enabled` for the rationale. */
    enabled: Boolean = true,
)
```

Callers pass an `increment`, never a raw Compose step count: Compose's `Slider(steps = n)`
counts the stops *between* the ends, so a 0..100 slider in 1s needs 99. The conversion is
`sliderSteps(range, increment)` in `Config.kt` (`((end − start) / increment).roundToInt() − 1`,
floored at 0); raw `Slider`s elsewhere must call it too (audit 2026-10-20: about 40 sliders had
passed the interval count and every stop fell between two values). Settings search addresses a
control by a locale-independent `settingId` (`settingIdsFor`, `SettingsSearch.kt`), not by its
title.

### Storage Permissions

`AndroidManifest.xml` declares **no** storage permission (`READ_/WRITE_EXTERNAL_STORAGE` are
absent, as is `INTERNET`). Backups, language packs, dictionaries and GIF packs are read and
written through the Storage Access Framework (document picker) and the app's own
`filesDir`, neither of which needs a permission on any supported API level.

### Theme Application

There is no `applyTheme()`. The `theme` preference is a theme id string; `Config.kt` resolves
it to an `R.style` (the `when (themeName)` table near `Config.kt:2789`: built-in ids such as
`light`, `dark`, `jewel`, `cleverkeysdark`; `monet*` ids fall back to `Light`/`Dark` without
Material You; `look_*` ids, the default `look_cleverkeys` included, take `CleverKeysLight` or
`CleverKeysDark` by the system mode; `decorative_*`/`custom_*` ids render through `ThemeProvider`, see
[Themes](../customization/themes-spec.md)). A change reaches the keyboard like every other
preference: `ConfigurationManager` observes `SharedPreferences`, refreshes `Config`, and the
registered `ConfigChangeListener`s rebuild their views.

### Settings Change Listener

`Config` reacts to preference changes through `ConfigurationManager`, which implements `SharedPreferences.OnSharedPreferenceChangeListener` and notifies registered `ConfigChangeListener` instances. Components that depend on a specific subset of preferences (theme, keyboard height, swipe-engine parameters, etc.) implement the listener interface rather than each reading SharedPreferences directly.

### Collapsible Sections Pattern

Settings UI uses collapsible sections (not hierarchical navigation):

```kotlin
// ui/settings/SettingsControls.kt:39 (signature; the body is a Card with a clickable header)
@Composable
internal fun SettingsActivity.CollapsibleSettingsSection(
    title: String,
    expanded: Boolean,
    onExpandChange: (Boolean) -> Unit,
    sectionId: String? = null,
    content: @Composable ColumnScope.() -> Unit
)
```

This pattern means settings paths are "Settings > [expand section] > [setting]" rather than hierarchical navigation like "Settings > Appearance > Theme".

## Per-Area Settings Specs

This architectural spec covers the shared scaffolding. For exact values, ranges, validation rules, and per-key behavior, refer to:

- [Appearance Settings](appearance-spec.md) — theme, keyboard height, opacity, borders, label brightness
- [Input Behavior Settings](input-behavior-spec.md) — long-press timeout, key repeat, swipe geometry
- [Haptics Settings](haptics-spec.md) — master haptic toggle and per-event vibration
- [CTC Swipe Engine](https://github.com/tribixbite/CleverKeys/blob/main/docs/specs/ctc-swipe-engine.md) — beam width and the ONNX-threads knob

For backup/restore and the import-preview pipeline (which exercises `SETTINGS_DEFAULTS`, `PrefValue`, and the diff engine), see the backup/restore specs.
