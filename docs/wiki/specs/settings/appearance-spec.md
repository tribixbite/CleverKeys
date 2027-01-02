---
title: Appearance Settings - Technical Specification
user_guide: /wiki/settings/appearance/
status: implemented
version: v1.5.0
---

# Appearance Settings Technical Specification

## Source Location Reference

| Fact | Source File | Line(s) | Value |
|------|------------|---------|-------|
| Default theme | `Config.kt` | 29 | `THEME = KeyboardLooks.CLEVERKEYS` (`"look_cleverkeys"`, `theme/KeyboardLooks.kt:31`; `cleverkeysdark` until 2026-11-06) |
| Portrait height default | `Config.kt` | 32 | `KEYBOARD_HEIGHT_PORTRAIT = 27` (percent of screen height) |
| Landscape height default | `Config.kt` | 33 | `KEYBOARD_HEIGHT_LANDSCAPE = 40` |
| Border defaults | `Config.kt` | 58, 85-86 | `BORDER_CONFIG = false`, `CUSTOM_BORDER_RADIUS = 0`, `CUSTOM_BORDER_LINE_WIDTH = 0` |
| Preference reads | `Config.kt` | 1716-1838 | height, margins, opacities, border, label sizes |
| Row height + margins | `Theme.kt` | 612-645 | `Theme.Computed.init` |
| Per-key paints | `Theme.kt` | 836-888 | `Theme.Computed.Key.init` |
| Key frame drawing | `Keyboard2View.kt` | 2492-2510 | `drawKeyFrame` |
| Settings UI section | `ui/settings/sections/AppearanceSection.kt` | whole file | every control listed below |

## Overview

The appearance system manages keyboard dimensions, margins, key opacity/border styling and
label sizing. It has three layers:

1. **`Config`** reads the raw preferences and converts them into render-ready units —
   percentages become pixels, 0-100 opacities become 0-255 alphas, dp values become px.
2. **`Theme.Computed`** derives per-layout geometry (row height, key margins) and builds the
   `Paint` objects for each key role from the active theme plus those `Config` values.
3. **`Keyboard2View`** draws with them.

There is no separate dimension calculator, animation controller or prediction-bar view —
those are the responsibility of the three types above plus `SuggestionBar`. The key-press
preview of the looks is drawn by `theme/LookPopups.kt`.

## Key Components

| Component | File | Purpose |
|-----------|------|---------|
| `Keyboard2View` | `Keyboard2View.kt` | Main rendering (key frames, labels, swipe trail) |
| `Theme.Computed` | `Theme.kt` | Row/key geometry and per-role `Paint` construction |
| `Config` | `Config.kt` | Reads appearance preferences, converts to render units |
| `AppearanceSection` | `ui/settings/sections/AppearanceSection.kt` | The Settings UI |

## Dimension Calculation

### Height

Keyboard height is a **percentage of screen height**, not a preset enum. `Config` picks the
portrait or landscape key by orientation (and the `_unfolded` variant on a foldable that
reports itself unfolded):

```kotlin
// Config.kt:1719-1725
if (orientation_landscape) {
    if ("landscape" == show_numpad_s) show_numpad = true
    keyboardHeightPercent = KeyboardHeightPrefs.percent(_prefs, landscape = true, unfolded = this.foldable_unfolded)
    characterSizeScale = 1.25f
} else {
    keyboardHeightPercent = KeyboardHeightPrefs.percent(_prefs, landscape = false, unfolded = this.foldable_unfolded)
}
```

`KeyboardHeightPrefs` (`KeyboardHeightPrefs.kt`) names the four keys (`keyboard_height`,
`keyboard_height_landscape`, `keyboard_height_unfolded`, `keyboard_height_landscape_unfolded`),
lets an unset inner-screen key follow the outer one and clamps to `SettingsRanges.KEYBOARD_HEIGHT`.

Row height then divides that by a fixed `3.95` layout-unit constant, so a layout with more
rows makes the keyboard taller rather than squashing the rows — except for numeric layouts
with `scale_numpad_height` on and explicit XML `numpad_height="true"`, which divide
by the layout's own height so the rows stretch to fill (#58). Omitting the bottom row
does not opt a compact custom layout into numeric scaling (#90):

```kotlin
// Theme.kt:624-632
val heightDivisor = if (config.scale_numpad_height && layout.numpad_height) {
    layout.keysHeight
} else {
    3.95f
}
row_height = min(
    config.screenHeightPixels * config.keyboardHeightPercent / 100 / heightDivisor,
    config.screenHeightPixels / layout.keysHeight
)
```

### Margins

Outer margins are percentages of the screen dimension, resolved per orientation with the same
`_portrait`/`_landscape`/`_unfolded` suffix scheme (`Config.get_percent_pref_oriented_width`
and `..._height`, `Config.kt:2334-2370`). Bottom margins clamp to 0-30%, left/right to 0-45%
each; the Settings sliders additionally cap left+right at 90% combined so the keyboard can
never be squeezed to nothing.

Per-key margins are separate and multiplicative against the computed cell. The user's values
are the starting point; the active look and the layout's own key geometry can override them
(`KeyboardLookGeometry.resolve`, `LayoutKeyGeometry.applyTo`):

```kotlin
// Theme.kt:684-685 (geometryFor)
verticalMargin = config.key_vertical_margin * row_height,
horizontalMargin = config.key_horizontal_margin * keyWidth,

// Theme.kt:637-645
vertical_margin = geometry.verticalMargin
horizontal_margin = geometry.horizontalMargin
// ...
margin_top = config.marginTop + vertical_margin / 2
margin_left = horizontal_margin / 2
```

## Key Rendering

### Key frame

Every key is a rounded rect plus an optional border, from a per-role `Theme.Computed.Key`:

```kotlin
// Keyboard2View.kt:2492-2510 (the look's key shadow, drawn first, left out)
private fun drawKeyFrame(
    canvas: Canvas, x: Float, y: Float, keyW: Float, keyH: Float, tc: Theme.Computed.Key,
    r: Float = tc.border_radius,
) {
    val w = tc.border_width
    val padding = w / 2f
    _tmpRect.set(x + padding, y + padding, x + keyW - padding, y + keyH - padding)
    canvas.drawRoundRect(_tmpRect, r, r, tc.bg_paint)
    if (w > 0f) {
        canvas.drawRoundRect(_tmpRect, r, r, tc.border_paint)
    }
}
```

There is no key-shape preference. A look (the default CleverKeys look included) supplies its
own key geometry; otherwise the corner radius comes from the theme unless `border_config` is
on, in which case both radius and line width come from the two custom sliders — the radius
being a **fraction of key width** (the stored 0-100 int is divided by 100 at `Config.kt:1832`),
not a dp value:

```kotlin
// Theme.kt:843-875 (shadow and colour lines left out)
if (geometry != null) {
    border_radius = geometry.borderRadius
    border_width = if (activated) geometry.borderWidthActivated else geometry.borderWidth
} else if (config.borderConfig) {
    border_radius = config.customBorderRadius * keyWidth
    border_width = config.customBorderLineWidth
} else {
    border_radius = theme.keyBorderRadius
    border_width = if (activated) theme.keyBorderWidthActivated else theme.keyBorderWidth
}

// Fill and outline are separate (2026-11-10): the user's opacity times the theme's share
// (LookGeometry.keyFillOpacity / keyBorderOpacity, 1 unless a theme sets it); a pressed key
// keeps its whole fill.
val fillShare = if (activated) 1f else geometry?.fillOpacity ?: 1f
val fillAlpha = if (opaqueFill) 255f
    else (if (activated) config.keyActivatedOpacity else config.keyOpacity) * fillShare
bg_paint.alpha = fillAlpha.roundToInt()
// border_paint alpha:
(config.keyBorderOpacity * (geometry?.borderOpacity ?: 1f)).roundToInt()
```

`Theme.Computed.roleOf` (`Theme.kt:919` and `:941`, called at `Keyboard2View.kt:2273`) selects a
prebuilt frame by `KeyRole` — NORMAL, ACTIVATED, LOCKED, MODIFIER, SPECIAL, ENTER, ACTION,
LETTER, LATCHED, TOGGLED (`Theme.kt:771`) — from the key's value plus pointer state.

### Press feedback

Press feedback is a **frame swap, not an animation**: a held key renders with the ACTIVATED
frame, whose background alpha is `key_activated_opacity` (default 80%, deliberately below the
100% at-rest `key_opacity` so the state change reads as press feedback rather than a pure
colour shift — see the `KEY_ACTIVATED_OPACITY` comment at `Config.kt:37-40`). There is no
scale/highlight animation setting. The CleverKeys look and the iOS-, Gboard-, SwiftKey- and
Samsung-style looks also show the pressed character in a pop-up above the key while
`look_key_preview` is on (default; `theme/LookPopups.kt`); the other themes have none.

A toggled modifier is a state, not a press (2026-11-22): a latched one draws the TOGGLED frame
and a locked one the LOCKED frame, both opaque whatever `key_activated_opacity` says, with
colours from `Theme.toggledColors` (see the themes spec, "Toggled modifiers"). A low activated opacity
used to fade the CleverKeys look's Caps Lock fill away under its dark label.

### Opacity and label brightness

The five 0-100 percentage preferences are converted to 0-255 alpha once, at read time:

```kotlin
// Config.kt:1804-1813
labelBrightness = safeGetIntIn(_prefs, "label_brightness", Defaults.LABEL_BRIGHTNESS,
    SettingsRanges.OPACITY_PERCENT) * 255 / 100
keyboardOpacity = safeGetIntIn(_prefs, "keyboard_opacity", Defaults.KEYBOARD_OPACITY,
    SettingsRanges.OPACITY_PERCENT) * 255 / 100
keyOpacity = safeGetIntIn(_prefs, "key_opacity", Defaults.KEY_OPACITY,
    SettingsRanges.OPACITY_PERCENT) * 255 / 100
keyActivatedOpacity = safeGetIntIn(_prefs, "key_activated_opacity", Defaults.KEY_ACTIVATED_OPACITY,
    SettingsRanges.OPACITY_PERCENT) * 255 / 100
keyBorderOpacity = safeGetIntIn(_prefs, KeyBorderOpacityMigration.PREF_KEY, Defaults.KEY_BORDER_OPACITY,
    SettingsRanges.OPACITY_PERCENT) * 255 / 100
```

`key_border_opacity` (2026-11-10) is the key outline's; until then `key_opacity` drew fill and
outline alike, so the v6 config migration (`KeyBorderOpacityMigration`) starts an upgraded
install's border opacity at its key opacity.

`keyboardOpacity` is applied to the view background (`Keyboard2View.kt:2223`); the other
four land on the per-role paints (`Theme.kt:870`, `Theme.kt:874`, `Theme.kt:887`), with label brightness
packed into the label paint's alpha bits so it multiplies every label colour uniformly.

## Prediction Bar

The suggestion bar (`SuggestionBar.kt`) sizes itself from its content — its row height comes
from Android layout and fixed dp padding, **not** from a height preference, and the number of
visible suggestions is not capped by a preference either (the bar scrolls horizontally). Its
one appearance preference is opacity, and it lives in the Input Behavior section's Word
Prediction block rather than here:

- `suggestion_bar_opacity` (default `80`, range 0-100) — read at `Config.kt:1900`, applied
  via `PreferenceUIUpdateHandler.kt:75` / `PredictionViewSetup.kt:110`.

See [Input Behavior](./input-behavior-spec.md) for that control.

## Configuration

Every row below is a preference key the app actually reads. "Range" gives the Settings slider
bound; where the import validator (`backup/SettingsValidation.kt`) accepts a wider band, both
are shown.

| Setting | Key | Default | Range |
|---------|-----|---------|-------|
| **Theme** | `theme` | `look_cleverkeys` | theme id — see [Themes](../customization/themes-spec.md) |
| **Portrait Height** | `keyboard_height` | 27 | 20-60 (% of screen height); `SettingsRanges.KEYBOARD_HEIGHT` is shared by the slider, the reader and the import validator (audit M1, 2026-10-20) |
| **Landscape Height** | `keyboard_height_landscape` | 40 | 20-60, same shared range |
| **Keyboard Height (Inner Screen)** | `keyboard_height_unfolded` | follows Portrait Height until set | 20-60; slider enabled only when `FoldStateTracker.isFoldableDevice` (`AppearanceSection.kt:57`) |
| **Landscape Height (Inner Screen)** | `keyboard_height_landscape_unfolded` | follows Landscape Height until set | 20-60; same foldable gate (`AppearanceSection.kt:57`) |
| **Split keyboard** | `split_keyboard` | `foldables` | `never` / `foldables` / `foldables_tablets` (`SplitKeyboardMode`); two halves on those devices while the screen's smallest width is 600 dp or more ([spec](../../../specs/split-keyboard.md)); enabled on a foldable or a screen that wide |
| **Repeat middle keys when split** | `split_repeat_middle_keys` | true | bool; enabled while the row above covers this device |
| **Scale Numpad Height** | `scale_numpad_height` | true | bool — explicitly opted-in layouts (`numpad_height=true`) stretch rows to the full keyboard height; bottom-row-free compact layouts retain normal row height (consumer `Theme.kt`; #58/#90) |
| **Bottom Margin (Portrait)** | `margin_bottom_portrait` | 0 | 0-30 (% of screen height) |
| **Bottom Margin (Landscape)** | `margin_bottom_landscape` | 0 | 0-30 |
| **Left Margin (Portrait)** | `margin_left_portrait` | 1 | 0-45 (% of screen width); UI caps left+right at 90 combined |
| **Right Margin (Portrait)** | `margin_right_portrait` | 1 | 0-45, same combined cap |
| **Left Margin (Landscape)** | `margin_left_landscape` | 5 | 0-45, same combined cap |
| **Right Margin (Landscape)** | `margin_right_landscape` | 5 | 0-45, same combined cap |
| **Label Brightness** | `label_brightness` | 100 | 0-100% |
| **Keyboard Opacity** | `keyboard_opacity` | 100 | 0-100% |
| **Key Background Opacity** | `key_opacity` | 100 | 0-100% (the key fill) |
| **Key Border Opacity** | `key_border_opacity` | 100 | 0-100% (the key outline; an upgrade starts at its key opacity) |
| **Activated Key Opacity** | `key_activated_opacity` | 80 | 0-100% |
| **Character Size** | `character_size` | 1.18 | 0.5-2.0 (`SettingsRanges.CHARACTER_SIZE`; UI slider 50%-200%) |
| **Secondary Label Size** | `secondary_label_size_scale` | 1.0 (100% = unchanged) | 0.5-2.0 (UI slider 50%-200%) |
| **Key Vertical Margin** | `key_vertical_margin` | 1.5 | stored 0-5 (UI slider 0-500, divided by 100) |
| **Key Horizontal Margin** | `key_horizontal_margin` | 2.0 | stored 0-5 (UI slider 0-500, divided by 100) |
| **Show gesture hints on familiar looks** | `look_show_hints` | false | bool — off: the iOS-, Gboard-, SwiftKey- and Samsung-style looks hide corner hints; gestures work either way |
| **Key-press preview** | `look_key_preview` | true | bool — the CleverKeys look and those four looks show the pressed character in a pop-up above the key |
| **Language name on the space bar** | `look_space_language` | true | bool — the Samsung-style look prints the current language on the space bar |
| **Custom Border Config** | `border_config` | false | bool — gates the two rows below |
| **Border Radius** | `custom_border_radius` | 0 | slider 0-20; validator 0-100. Stored value / 100 = fraction of key width |
| **Border Line Width** | `custom_border_line_width` | 0 | 0-10 dp (`SettingsRanges.CUSTOM_BORDER_LINE_WIDTH`) |
| **Animated scenes** | `look_backdrop_motion` | true (the default theme is static, so it applies once a scene is chosen) | bool — the Scenes themes move (`AuroraMotion`, `SceneMotion`); gates the six sliders and the hardware-blend switch below |
| **Scene Speed** | `look_motion_speed` | 100 | 25-200% (`SettingsRanges.LOOK_MOTION_SPEED`): the pace of motion time (`AuroraMotionClock.rate`; a change does not jump) |
| **Scene Motion Intensity** | `look_motion_intensity` | 100 | 0-200% (`LOOK_MOTION_INTENSITY`): the drift and cross-fade of the aurora, stream and snow, the bend of grass and branches, the run of the waves; 0 = the still picture |
| **Twinkle** | `look_motion_twinkle` | 55 | 0-100% (`LOOK_MOTION_TWINKLE`): how far a twinkling star or particle dims (55 = to 45 % of its brightness) |
| **Pause While Typing** | `look_motion_resume_ms` | 1000 | 0-10000 ms in quarter seconds (`LOOK_MOTION_RESUME_MS`): a key press or swipe holds the scene still until this long after the last one (`AuroraMotionClock.holdMs`); 0 = typing never holds it |
| **Keep Moving For** | `look_motion_idle_s` | 20 | 5-600 s in fives (`LOOK_MOTION_IDLE_S`): the scene eases to rest this long after the last touch or the keyboard showing (`AuroraMotionClock.idleMs`) |
| **Frame Rate** | `look_motion_fps` | 0 (each scene's own: aurora 10, stream and snow 8, the swaying scenes theirs) | 0-15 fps (`LOOK_MOTION_FPS`): every scene's frames per second while moving (`SceneMotionTuning.frameMs`); each frame costs ~9.5 mJ of compute on a Pixel 8 Pro whatever the scene, so this is the battery lever |
| **Blend on Display Hardware** | `look_scene_overlay` | true | bool — Android 13+: the aurora's curtains and stars become `SurfaceControl` layers under the keyboard window, moved by transactions with no window redraw (`SceneOverlay`, eligibility in `SceneOverlayPlan.eligible`: moving, cross-fading, full keyboard opacity, no colour filter, static particles); off paints every frame in the window |
| **Sharp Scenes** | `look_scene_crisp` | false | bool — the aurora, stream and snow paint at full resolution instead of half (four times the pixels, about 7 MB more per size on a Pixel 8 Pro); applies to a still scene too |
| **True Black Scenes** | `look_scene_true_black` | false | bool — the aurora keeps its curtains over a black sky without the violet haze (it was near black: ~40 % less light, about 1 mW); the painted scenes are repainted as night views (`SceneTrueBlack`, per-scene `paramsFor`): broad even areas pure black, the brightest third (beach and snow: top 8 %) rescaled, local detail and (beach, snow) saturated colour kept, every pixel at most 85 % of its painted colour; applies to a still scene too |

On a foldable that reports itself unfolded, `Config` reads `_unfolded` variants of the height
and margin keys (`keyboard_height_unfolded`, `margin_left_portrait_unfolded`, …) with the same
defaults and ranges (`KeyboardHeightPrefs.kt`). The two inner-screen height
sliders above write the height keys (2026-10-20); they are visible but disabled on phones
without a fold, with the note "No foldable screen detected on this device." The `_unfolded`
margin keys still have no control and follow the outer-screen value unless a settings import
sets them.

### Secondary Label Size (#133, v1.5.0)

Independent scale for the small corner (short-swipe/flick) labels, decoupled from Character
Size. Default `SECONDARY_LABEL_SIZE_SCALE = 1.0f` (`Config.kt:53`); applied multiplicatively
against the theme's `SUBLABEL_TEXT_SIZE_FACTOR` in `Keyboard2View.kt:2023`:

```kotlin
_subLabelSize = labelBaseSize * snap.sublabelTextSize * snap.secondary_label_size_scale
```

Turn it down when a large Character Size makes sublabels crowd the main label.

## Related Specifications

- [Themes](../customization/themes-spec.md) - Color system
- [Settings System](https://github.com/tribixbite/CleverKeys/blob/main/docs/specs/settings-system.md) - Preferences
- [Layout System](https://github.com/tribixbite/CleverKeys/blob/main/docs/specs/layout-system.md) - Key layout
