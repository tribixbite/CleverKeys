---
title: Cursor Navigation - Technical Specification
description: Spacebar-slider continuous cursor and discrete arrow-key navigation.
user_guide: /wiki/gestures/cursor-navigation/
status: implemented
version: v1.4.0
---

# Cursor Navigation Technical Specification

## Overview

CleverKeys provides two distinct cursor navigation mechanisms: slider-based cursor (spacebar) for continuous movement scaled by distance and speed, and arrow key navigation (dedicated nav key) for discrete single-character movement. Both are accessed via swipe gestures on bottom row keys, with fixed-interval key repeat when an arrow key is held.

## Key Components

| Component | File | Purpose |
|-----------|------|---------|
| Pointers | `src/main/kotlin/tribixbite/cleverkeys/Pointers.kt` | `Sliding` inner class — touch tracking and movement calculation |
| KeyValue | `src/main/kotlin/tribixbite/cleverkeys/KeyValue.kt` | `Slider` enum — cursor key definitions |
| KeyEventHandler | `src/main/kotlin/tribixbite/cleverkeys/KeyEventHandler.kt` | `handleSlider()`, `moveCursor()` — cursor movement execution |
| InputCoordinator | `src/main/kotlin/tribixbite/cleverkeys/InputCoordinator.kt` | Cursor-sync bookkeeping for predictions (`onCursorMoved`, debounced) |
| Config | `src/main/kotlin/tribixbite/cleverkeys/Config.kt` | `swipe_scaling`, `slide_step_px`, slider sensitivity / smoothing / max |
| Layout | `res/xml/bottom_row.xml` | Swipe direction mappings |

## Architecture

### Layout Configuration

From `res/xml/bottom_row.xml`:

```xml
<key width="4.4" key0="space" key7="loc switch_forward" key8="loc switch_backward" key5="cursor_left" key6="cursor_right"/>
<key width="1.1" key0="loc compose" key7="up" key6="right" key5="left" key8="down" key1="doc_home" key2="loc page_up" key3="doc_end" key4="loc page_down"/>
```

The first key is the spacebar (slider-based cursor, continuous); the second is the navigation
key (arrow keys, discrete).

**Swipe direction mapping:**
- `key5` = West (left swipe)
- `key6` = East (right swipe)
- `key7` = North (up swipe)
- `key8` = South (down swipe)

## Configuration

| Key | Type | Default | Description |
|-----|------|---------|-------------|
| `slider_sensitivity` | Int (% string) | 30 | Finger travel per cursor step, as a percent of `swipe_scaling`; clamped to 1–100 (lower = more sensitive) |
| `slider_speed_smoothing` | Float | 0.6 | Exponential smoothing factor (0.1–0.95) |
| `slider_speed_max` | Float | 6.0 | Maximum speed multiplier (1–10) |
| `SLIDING_SPEED_VERTICAL_MULT` | Float (const) | 0.5 | Vertical movement reduction factor |

> Defaults are `Defaults.SLIDER_SPEED_SMOOTHING = 0.6f` and `Defaults.SLIDER_SPEED_MAX = 6.0f`
> (`Config.kt:167-168`); the ranges are `SettingsRanges` in the same file; the vertical multiplier is `Pointers.kt:3423`. Both slider values
> travel with the sliding pointer's captured `ConfigSnapshot` (ARC-072), so a settings change
> cannot alter a slide's acceleration curve halfway through it.

## Implementation Details

### Slider Key Types

```kotlin
// KeyValue.kt
enum class Slider(val symbol: String) {
    Cursor_left("\uE008"),
    Cursor_right("\uE006"),
    Cursor_up("\uE005"),
    Cursor_down("\uE007"),
    Selection_cursor_left("\uE008"),   // Extends selection leftward
    Selection_cursor_right("\uE006");  // Extends selection rightward
}
```

### The `swipe_scaling` Calculation

Device-adaptive scaling ensures consistent behavior across different screen sizes:

```kotlin
// Config.kt:1744 (the parse-and-clamp of the stored string is abridged)
val dpi_ratio = maxOf(dm.xdpi, dm.ydpi) / minOf(dm.xdpi, dm.ydpi)
val swipe_scaling = minOf(dm.widthPixels, dm.heightPixels) / 10f * dpi_ratio

// slider_sensitivity = stored percent (default "30"), clamped to 1..100, / 100f
slide_step_px = slider_sensitivity * swipe_scaling
```

**Example calculations by device:**

| Device | Width | DPI Ratio | swipe_scaling | slide_step_px (30%) |
|--------|-------|-----------|---------------|---------------------|
| 1080p phone | 1080px | 1.0 | 108 | 32.4px |
| 1440p phone | 1440px | 1.0 | 144 | 43.2px |
| 720p phone | 720px | 1.0 | 72 | 21.6px |

### Sliding Algorithm

Located in `Pointers.kt:2941` (comments abridged). `snap` is the pointer's captured
`ConfigSnapshot`; `sliderNowMs()` is the clock:

```kotlin
inner class Sliding(
    x: Float,
    y: Float,
    val direction_x: Int,
    val direction_y: Int,
    val slider: KeyValue.Slider,
    val snap: ConfigSnapshot
) {
    var d = 0f
    var speed = 1.0f  // Start at full speed for responsive cursor movement
    var last_x = x
    var last_y = y
    var last_move_ms: Long = -1
    private var last_pos_ms: Long = sliderNowMs()

    internal fun onTouchMove(ptr: Pointer, x: Float, y: Float) {
        val travelled = abs(x - last_x) + abs(y - last_y)
        if (last_move_ms == -1L && travelled < snap.slide_step_px) {
            return
        }
        d += ((x - last_x) * speed * direction_x +
            (y - last_y) * speed * SLIDING_SPEED_VERTICAL_MULT * direction_y) /
            snap.slide_step_px
        update_speed(travelled, x, y)
        // Send an event when [abs(d)] exceeds [1].
        val d_ = d.toInt()
        if (d_ != 0) {
            d -= d_
            _handler.onPointerHold(KeyValue.sliderKey(slider, d_), ptr.modifiers)
        }
    }

    private fun update_speed(travelled: Float, x: Float, y: Float) {
        val now = sliderNowMs()
        val elapsedMs = (now - last_pos_ms).coerceAtLeast(1L)
        val instant_speed = min(snap.slider_speed_max, travelled / elapsedMs + 1f)
        speed = speed + (instant_speed - speed) * snap.slider_speed_smoothing
        last_move_ms = now
        last_pos_ms = now
        last_x = x
        last_y = y
    }
}
```

A slide is one slider key for its whole length; when the finger turns back past the start,
`d_` is negative and the handler moves the other way.

### Arrow Key Navigation

Discrete movement via DPAD key events:

```kotlin
// KeyValue.kt
"up" -> keyeventKey(0xE005, KeyEvent.KEYCODE_DPAD_UP, 0)
"right" -> keyeventKey(0xE006, KeyEvent.KEYCODE_DPAD_RIGHT, FLAG_SMALLER_FONT)
"down" -> keyeventKey(0xE007, KeyEvent.KEYCODE_DPAD_DOWN, 0)
"left" -> keyeventKey(0xE008, KeyEvent.KEYCODE_DPAD_LEFT, FLAG_SMALLER_FONT)
```

Each swipe triggers exactly ONE key event — no distance or speed scaling. `home` and `end` are
`KEYCODE_MOVE_HOME` / `KEYCODE_MOVE_END`; the navigation key's `doc_home` / `doc_end` send the same
key codes with Ctrl (`Editing.CURSOR_DOC_START` / `CURSOR_DOC_END`).

### Comparison Table

| Feature | Spacebar Slider | Nav Key Arrows |
|---------|-----------------|----------------|
| **Key values** | `cursor_left`, `cursor_right` | `left`, `right`, `up`, `down` |
| **Movement type** | Continuous (fractional accumulation) | Discrete (one per swipe; hold = TrackPoint) |
| **Speed-sensitive** | Yes (1x to `slider_speed_max`) | No |
| **Distance-sensitive** | Yes (proportional) | No |
| **Output method** | `InputConnection.setSelection()`, falling back to `KEYCODE_DPAD_*` | `KeyEvent.KEYCODE_DPAD_*` |
| **Use case** | Quick navigation through text | Precise single-char movement |

### Cursor Movement Execution

```kotlin
// KeyEventHandler.kt:1791 (the clipboard-editor and inline-field branches before this are omitted)
private fun handleSlider(s: KeyValue.Slider, r: Int, keyDown: Boolean) {
    // ...
    recv.handle_non_text_input()
    when (s) {
        KeyValue.Slider.Cursor_left -> moveCursor(-r)
        KeyValue.Slider.Cursor_right -> moveCursor(r)
        KeyValue.Slider.Cursor_up -> moveCursorVertical(-r)
        KeyValue.Slider.Cursor_down -> moveCursorVertical(r)
        KeyValue.Slider.Selection_cursor_left -> moveCursorSel(r, true, keyDown)
        KeyValue.Slider.Selection_cursor_right -> moveCursorSel(r, false, keyDown)
    }
}

// KeyEventHandler.kt:1844
private fun moveCursor(d: Int) {
    val conn = recv.getCurrentInputConnection() ?: return
    val et = getCursorPos(conn)

    if (et != null && canSetSelection(conn)) {
        var selStart = et.selectionStart
        var selEnd = et.selectionEnd

        // Continue expanding the selection even if shift is not pressed
        if (selEnd != selStart) {
            selEnd += d
            if (selEnd == selStart) { // Avoid making the selection empty
                selEnd += d
            }
        } else {
            selEnd += d
            // Leave 'selStart' where it is if shift is pressed
            if ((metaState and KeyEvent.META_SHIFT_ON) == 0) {
                selStart = selEnd
            }
        }

        if (conn.setSelection(selStart, selEnd)) {
            return // Fallback to sending key events if [setSelection] failed
        }
    }
    moveCursorFallback(d)
}
```

In the clipboard editor the slider sends one DPAD key per step to the editor's own field; in the
panel's search and tag fields it does nothing.

### Holding an Arrow Key — Repeat

When `keyrepeat_enabled` is set and the user holds a key whose own value is an arrow, the
long-press handler (`Pointers.handleLongPress`, `Pointers.kt:2292`) repeats it at a fixed interval:

- Initial delay: `longpress_timeout` (default 600 ms) before the first repeat fires
- Each subsequent tick: `longpress_interval` (default 25 ms, range 25–200); there is no acceleration
- Releasing the key clears the timer immediately

Arrow keys repeat with **Backspace Only Repeat** on or off. Holding a key that has arrow
**subkeys** (the default navigation key, the spacebar) instead engages
[TrackPoint Mode](trackpoint-mode-spec.md).

### Word Navigation

The `word_left` / `word_right` commands (`Editing.WORD_LEFT` / `WORD_RIGHT`, `KeyValue.kt:902`)
move by word through `KeyEventHandler.navigateEditor`. An arrow key pressed with Ctrl is sent
to the app as a DPAD key event with the Ctrl meta state; what it does is the app's choice.

### Key Events Sent

| Direction | KeyEvent | Android Constant |
|-----------|----------|------------------|
| **Left** | DPAD_LEFT | 21 |
| **Right** | DPAD_RIGHT | 22 |
| **Up** | DPAD_UP | 19 |
| **Down** | DPAD_DOWN | 20 |
| **Home** | MOVE_HOME | 122 |
| **End** | MOVE_END | 123 |

### InputConnection Methods

```kotlin
// Alternative to key events for precise control
ic.setSelection(newPosition, newPosition)  // Move cursor
ic.getTextBeforeCursor(n, 0)               // Get context
ic.getTextAfterCursor(n, 0)                // Get context
```

## Related Specifications

- [TrackPoint Mode](trackpoint-mode-spec.md) - Continuous cursor movement on nav keys with subkeys
- [Selection Delete](selection-delete-spec.md) - Cursor movement combined with text selection
