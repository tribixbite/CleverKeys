---
title: Themes - Technical Specification
description: Built-in theme catalog, the custom-theme (DIY) pipeline, and how every Theme Creator field reaches the renderer.
user_guide: /wiki/customization/themes/
status: implemented
version: v1.6.0
---

# Themes Technical Specification

## Overview

The theme system resolves a theme id (preference key `theme`) into a runtime `Theme` object consumed by the keyboard view and suggestion bar. Built-in themes are XML styles; decorative and custom (DIY) themes are runtime `KeyboardColorScheme` values; keyboard looks (the default CleverKeys look, the familiar looks and the Scenes, `theme/KeyboardLooks.kt`) are runtime themes that also carry shapes and, for Scenes, a backdrop. Since the H-4 wiring (2026-09-08, commit `c9939571`), **all** Theme Creator fields — including per-role key backgrounds, the activated border, ripple, the three suggestion-bar colors, and the keyboard surface — persist, round-trip through JSON, and render; edits to the active theme apply live via broadcast, without a process restart.

## Key Components

| Component | File | Purpose |
|-----------|------|---------|
| Theme | `src/main/kotlin/tribixbite/cleverkeys/Theme.kt` | Runtime theme model + precomputed paints (`Theme.Computed`) |
| ThemeProvider | `src/main/kotlin/tribixbite/cleverkeys/theme/ThemeProvider.kt` | Resolves theme id → `Theme`; fallback on unknown/dangling ids |
| KeyboardColorScheme | `src/main/kotlin/tribixbite/cleverkeys/theme/KeyboardColorScheme.kt` | Immutable semantic color tokens (17 fields) for runtime themes |
| PredefinedThemes | `src/main/kotlin/tribixbite/cleverkeys/theme/PredefinedThemes.kt` | Decorative built-in scheme catalog (`ThemeInfo` entries) |
| CustomThemeManager | `src/main/kotlin/tribixbite/cleverkeys/theme/CustomThemeManager.kt` | Custom-theme CRUD, JSON persistence, reactive `StateFlow` list |
| CustomThemePrefPolicy | `src/main/kotlin/tribixbite/cleverkeys/theme/CustomThemePrefPolicy.kt` | Pref coherence on save/delete of custom themes (H-2/H-4) |
| ThemeSettingsActivity | `src/main/kotlin/tribixbite/cleverkeys/activities/ThemeSettingsActivity.kt` | Theme Manager UI + the DIY Theme Creator (Compose) |
| Keyboard2View | `src/main/kotlin/tribixbite/cleverkeys/Keyboard2View.kt` | Draw loop; selects per-role key frames |
| SuggestionBar | `src/main/kotlin/tribixbite/cleverkeys/SuggestionBar.kt` | Consumes suggestion text/background/high-confidence, ripple, surface |

## Data Model

### KeyboardColorScheme (runtime themes)

`KeyboardColorScheme` (`theme/KeyboardColorScheme.kt:21`) is an `@Immutable data class` of semantic color tokens:

- Key backgrounds: `keyDefault`, `keyActivated`, `keyLocked`, `keyModifier`, `keySpecial`
- Labels: `keyLabel`, `keySubLabel`, `keySecondaryLabel`
- Borders: `keyBorder`, `keyBorderActivated`
- Interactive: `swipeTrail`, `ripple`
- Suggestion bar: `suggestionText`, `suggestionBackground`, `suggestionHighConfidence`
- Container: `keyboardBackground`, `keyboardSurface`

`lightKeyboardColorScheme()` / `darkKeyboardColorScheme()` build the base palettes; Material You (Monet) themes feed dynamic primary/secondary colors into them.

### Theme (runtime model)

`Theme` (`Theme.kt:34`) has two constructors:

- **XML attrs** — built-in styles. The Theme-Creator fields default to the exact colors their consumers used before the wiring, so built-ins render pixel-identically (`Theme.kt:324-328`: `colorKeyLocked = colorKeyActivated`, `colorKeyModifier = colorKey`, `rippleColor = 0` meaning platform-default, etc.).
- **KeyboardColorScheme** — decorative and custom themes. Per-role key backgrounds are pre-composited over `keyDefault` (`Theme.kt:456-461`, `compositeOver`) because the shipped schemes express roles as translucent tints while the paint's alpha channel is owned by the user's key-opacity setting.

### Theme.Computed — per-role key frames

`Theme.Computed` (`Theme.kt:544`) precomputes a key frame (background + border paints) per `KeyRole`:

```kotlin
enum class KeyRole { NORMAL, ACTIVATED, LOCKED, MODIFIER, SPECIAL, ENTER, ACTION, LETTER, LATCHED, TOGGLED }
```

- **Toggled modifiers (2026-11-22).** A latched (one-shot) modifier at rest draws the TOGGLED
  frame and a locked one (Caps Lock, a locked Ctrl) the LOCKED frame. Both are drawn opaque,
  whatever the "pressed key opacity", with `Theme.toggledColors` (`ToggledKeyPalette`): the theme's
  own toggle colours when the fill stands apart from the key at rest (contrast ≥ 2:1) and the
  label reads on it (≥ 4.5:1), else the theme's state accents (XML themes: `colorLabelActivated`
  / `colorLabelLocked`; looks: a step from the key toward the Caps Lock fill), with a black or
  white label. A look's latched Shift keeps its LATCHED frame (its glyph shows the state); any
  other latched modifier takes TOGGLED. Corner labels on a toggle frame use its label colour.

- `keyForRole(role)` (`Theme.kt:774`) returns the frame; the ACTIVATED frame's border paint takes `keyBorderColorActivated`.
- `roleOf(kind, isKeyDown, isLocked)` (`Theme.kt:919`, with a look-aware overload at `:941`) is a pure mapping used by the draw loop (`Keyboard2View.kt:2273`).

### SuggestionBar consumers

`SuggestionBar` reads `suggestionTextColor` (`SuggestionBar.kt:242`), `suggestionBackgroundColor`, `suggestionHighConfidenceColor`, renders the provenance sheet on `colorKeyboardSurface` (`SuggestionBar.kt:732`), and applies a themed `RippleDrawable` from `rippleColor` to chips and icon buttons (`SuggestionBar.kt:246`, `:1821`). A `0` value keeps the platform/default behavior in every consumer.

## Custom Theme Storage

`CustomThemeManager` persists custom themes as a JSON array under key `themes` in the `custom_keyboard_themes` SharedPreferences file (`CustomThemeManager.kt:65-66`), using Device Encrypted storage on API 24+ for Direct Boot compatibility. Theme ids are `custom_<uuid>`; `getCustomTheme` accepts the id with or without the prefix (`CustomThemeManager.kt:128-130`). All editor fields serialize through the JSON round-trip (pinned by `ThemeCreatorFieldWiringTest`).

**Backup (since 2026-10-25).** The settings export (`config.json`, also inside the full backup ZIP) carries the store as a top-level `custom_themes` section, `{"version": 1, "themes": [<CustomTheme.toJson()>…]}` (`backup/CustomThemeBackup.kt`). Import validates every theme (id `[A-Za-z0-9_-]{1,64}`, non-blank name, 17 ARGB colours; invalid entries are listed as not importable), shows a per-theme diff and applies Skip / Merge / Replace like short swipes, through `CustomThemeStore` → `CustomThemeManager.replaceAllThemes` (all or nothing, `commit()`). The themes are written before the settings commit so `theme = custom_<id>` and per-layout bindings resolve on the first refresh; a Replace that removes the selected theme resets `theme` to the fallback (CustomThemePrefPolicy H-2). The full-backup rollback restores the themes too. Headless `importConfig` and the full backup use Replace for both collections. Previously no backup carried the store; that was a gap, not a decision (no size or privacy reason: at most 50 themes of colours and a name). `SettingsDefaultsDriftTest` now checks that every config section the exporter writes is one the importer reads.

### Pref coherence (CustomThemePrefPolicy)

The `theme` / `swipe_trail_color` prefs and the custom-theme store live in different pref files, so mutations route through `CustomThemePrefPolicy`:

- **Delete the active custom theme** → the `theme` pref is reset to `ThemeProvider.FALLBACK_THEME_ID` (`KeyboardLooks.CLEVERKEYS` = `"look_cleverkeys"`, `ThemeProvider.kt:621`) *before* the delete, so no dangling-id window exists (H-2; a dangling id previously crash-looped the IME).
- **Save the active custom theme** → `swipe_trail_color` is re-synced (H-4 mechanical half; previously edits to the active theme's trail were a silent no-op until re-selection).
- Writes use `commit()`, so a selection or deletion is on disk before the keyboard is told to rebuild.

## Theme Creator Preview (roadmap 4.1)

The creator dialog shows `ThemeKeyboardPreview(colors)` (`theme/ThemeEditorPreview.kt`), a Compose wrapper around `ThemeKeyboardPreviewView`. It reuses the real renderers instead of drawing look-alikes:

- **Renderer**: a `Keyboard2View` switched into preview mode with `enterThemePreviewMode()` — touch and per-key accessibility activation off, `Config.handler` callbacks suppressed (the settings activity runs in the IME's process), window insets and the `KeyAdjacency` layout push skipped — and a `SuggestionBar(context, theme)` stacked above it at the IME's 40dp bar height.
- **Theme**: `ThemeEditorPreview.themeFor(context, scheme)` is the same `Theme(context, scheme)` runtime constructor `ThemeProvider` uses for applied custom themes; `applyPreviewTheme` swaps it in and evicts the cached `Theme.Computed` frames. The trail colour uses `ThemeEditorPreview.trailColorFor`, the same conversion `CustomThemePrefPolicy` syncs into `swipe_trail_color`.
- **Layout and scale**: the user's first layout through `LayoutModifier.modify_layout` (bottom row, extra keys), laid out at the device width so key/label geometry, opacity and border settings match, then uniformly scaled to the dialog width and a height cap (40% of screen height, at most 260dp).
- **States** (`ThemePreviewScene`, pure): Shift latched → TOGGLED frame (a look's: LATCHED); the first of ctrl/fn/alt/meta locked → LOCKED frame; modifier and action keys at rest show MODIFIER/SPECIAL; a static trail through the first localized sample word's letter keys (left/middle/right fallback). A disabled or `none` trail is drawn `solid` so its colour stays judgeable.
- **Not visible statically**: ripple (press feedback) and keyboard surface (provenance popup).
- The compact `ThemePreview` sample remains on the theme-list cards.

## Live Apply

`ThemeSettingsActivity` mutates the `ThemeProvider`'s **own** `CustomThemeManager` instance (a private twin previously left the provider's in-memory store stale) and, when the save/delete touches the active theme, fires `CleverKeysService.ACTION_THEME_CHANGED` (package-restricted broadcast, `notifyKeyboardThemeChanged`, `ThemeSettingsActivity.kt:318-323`). The IME rebuilds its keyboard view on receipt, so every edited color applies immediately. Theme *selection* (`ThemeSettingsActivity.applyTheme`) writes the `theme` and `swipe_trail_color` prefs to both stores and sends the same broadcast.

## Configuration

| Setting | Key | Default | Source |
|---------|-----|---------|--------|
| **Theme** | `theme` | `"look_cleverkeys"` (the CleverKeys look) | `Defaults.THEME` (`Config.kt:29`); also `ThemeProvider.FALLBACK_THEME_ID` |
| **Swipe trail color** | `swipe_trail_color` | per-theme | synced by `CustomThemePrefPolicy` |

Opacity (keyboard/key/suggestion-bar) lives in the Appearance section, not the theme — see [Appearance](../settings/appearance-spec.md).

## Test Coverage

| Suite | File | Cases |
|-------|------|-------|
| Pure JVM | `src/test/kotlin/tribixbite/cleverkeys/theme/ThemeCreatorFieldWiringTest.kt` | 9 (field surfacing, composite blend, computed frames, role mapping, consumer wiring, JSON round-trip) |
| Pure JVM | `src/test/kotlin/tribixbite/cleverkeys/theme/CustomThemePrefPolicyTest.kt` | delete/save pref coherence |
| Pure JVM | `src/test/kotlin/tribixbite/cleverkeys/theme/ThemeProviderFallbackTest.kt` | dangling-id fallback |
| Pure JVM | `src/test/kotlin/tribixbite/cleverkeys/theme/MonetDynamicColorGateTest.kt` | Monet API gating |
| Mock JVM | `src/test/kotlin/tribixbite/cleverkeys/theme/ThemeEditorPreviewMappingTest.kt` | every editable colour reaches exactly its renderer field in the preview |
| Pure JVM | `src/test/kotlin/tribixbite/cleverkeys/theme/ThemePreviewSceneTest.kt` | preview trail effect, sample words, sample trail |
| Instrumented | `src/androidTest/kotlin/tribixbite/cleverkeys/theme/ThemeKeyboardPreviewViewTest.kt` | key/background pixels follow an edit; preview never calls the IME handler |

## Related Specifications

- [Appearance](../settings/appearance-spec.md) - Opacity, borders, sizing
