---
title: Special Characters - Technical Specification
user_guide: /wiki/typing/special-characters/
status: implemented
version: v2.0.0
---

# Special Characters Technical Specification

## Overview

Special character access through long-press popups, short swipe subkeys, and symbol keyboard layers.

## Key Components

| Component | File | Purpose |
|-----------|------|---------|
| KeyValue | `KeyValue.kt` | Character and action definitions |
| KeyModifier | `KeyModifier.kt` | Modifier state handling |
| Pointers | `Pointers.kt` (`handleLongPress`, `:2292`) | Long-press and swipe detection |
| KeyboardData | `KeyboardData.kt` | Layout and subkey definitions |
| Subkey popover | `popover/` (`SubkeyPopoverState.kt`, `SubkeyPopoverRenderer.kt`, ...) | Hold-for-subkeys popover |

## Subkey System

Each key can have up to 8 subkeys in cardinal and diagonal directions:

```kotlin
// KeyboardData.kt:313 - Key definition structure (abridged)
data class Key(
    /**
     *  1 7 2
     *  5 0 6
     *  3 8 4
     */
    val keys: List<KeyValue?>,   // index 0 = tap; 1 NW, 2 NE, 3 SW, 4 SE, 5 W, 6 E, 7 N, 8 S
    val anticircle: KeyValue?,   // anti-clockwise circle gesture
    ...
)
```

## Layout XML Format

Subkeys defined in layout XML files (`src/main/layouts/`; the bottom row, numpad and Greek & Math pane are in `res/xml/`). A key uses either `key0`…`key8` or the named form `c`, `nw`, `ne`, `sw`, `se`, `w`, `e`, `n`, `s`:

```xml
<!-- latn_qwerty_us.xml -->
<key c="e" ne="3" nw="\#" se="loc €"/>
<!-- latn_azerty_fr.xml -->
<key key0="d" key1="loc accent_grave" key2="é" key3="loc accent_aigu"/>
```

## Long-Press Detection

`Pointers.handleLongPress(ptr)` (`Pointers.kt:2292`) runs when the long-press timer fires. It
returns at once for a pointer already in TrackPoint or swipe-typing mode; otherwise it decides,
from the configuration captured when the press began, between TrackPoint mode (keys with
navigation subkeys), selection-delete (backspace), the subkey popover and key repeat.

## Character Categories

| Category | Unicode Range | Example |
|----------|---------------|---------|
| **Latin Extended** | U+00C0-U+00FF | àáâãäå |
| **Latin Extended-A** | U+0100-U+017F | āăą |
| **Currency** | U+20A0-U+20CF | €£¥₹ |
| **Math Operators** | U+2200-U+22FF | ×÷±≠ |
| **General Punctuation** | U+2000-U+206F | —–… |

## Configuration

| Setting | Key | Default |
|---------|-----|---------|
| **Long-Press Timeout** | `longpress_timeout` | 600ms |
| **Short Gesture Min** | `short_gesture_min_distance` | 28 |
| **Short Gesture Max** | `short_gesture_max_distance` | 140 (% of key diagonal) |

## Modifier Interaction

Special characters interact with shift/caps lock:

`KeyModifier.modify(k, mods)` (`KeyModifier.kt:82`) applies the active modifiers to a key value;
Shift, Fn (`srcs/compose/fn.json`) and the accent dead keys are compose tables under `srcs/compose/`.

## Related Specifications

- [Gesture System](https://github.com/tribixbite/CleverKeys/blob/main/docs/specs/gesture-system.md) - Swipe detection
- [Short Swipes Specification](../gestures/short-swipes-spec.md) - Subkey activation
- [Layout System](https://github.com/tribixbite/CleverKeys/blob/main/docs/specs/layout-system.md) - XML format
