---
title: Gesture System Overview - Technical Specification
description: Architectural overview of the multi-layered gesture recognition pipeline (short swipes, long swipes, sliders) and the hasLeftStartingKey routing gatekeeper
status: implemented
version: v1.4.0
---

# Gesture System Overview

## Overview

CleverKeys implements a multi-layered gesture recognition system that handles three gesture types: short swipes (directional swipes from a key for sublabels), long swipes (gestures across keys for word prediction), and slider gestures (continuous value adjustment). Circle/rotation gestures are not implemented (see below). The `hasLeftStartingKey` flag is the central decision point that routes touches to the appropriate handler.

This spec is the system-level overview. Per-gesture behavior is documented in the linked specifications under "Related Specifications".

## Key Files

| File | Class/Function | Purpose |
|------|----------------|---------|
| `src/main/kotlin/tribixbite/cleverkeys/Pointers.kt` | `Pointers` | Touch event handling, gesture pipeline routing (3477 lines) |
| `src/main/kotlin/tribixbite/cleverkeys/Pointers.kt` | `Pointers.Pointer` (internal class) | Per-pointer state including `hasLeftStartingKey` |
| `src/main/kotlin/tribixbite/cleverkeys/gesture/GestureClassifier.kt` | `GestureClassifier` | TAP vs SWIPE classification (62 lines; declares `package tribixbite.cleverkeys`) |
| `src/main/kotlin/tribixbite/cleverkeys/gesture/Gesture.kt` | `Gesture` | Rotation state machine inherited from Unexpected Keyboard; only used as a "subkey already taken" marker (116 lines, see below) |
| `src/main/kotlin/tribixbite/cleverkeys/customization/SwipeDirection.kt` | `SwipeDirection` | 8-direction enum for short swipes |
| `src/main/kotlin/tribixbite/cleverkeys/Config.kt` | Gesture settings | Configuration thresholds |
| `src/main/kotlin/tribixbite/cleverkeys/Keyboard2View.kt` | `getKeyHypotenuse()` | Key dimension calculation |

## Architecture

```
Touch Events (Keyboard2View.onTouchEvent)
           │
           ▼
      Pointers.kt
           │
     ┌─────┴─────┐
     │           │
  onTouchMove  onTouchUp
     │           │
     ▼           ▼
┌─────────┐  ┌──────────────────┐
│ Track   │  │ GestureClassifier │
│ hasLeft │  │    .classify()    │
│ Starting│  └────────┬─────────┘
│ Key     │           │
└─────────┘    ┌──────┴──────┐
               │             │
          SWIPE           TAP
               │             │
               ▼             ▼
        Swipe Decoder     Short Gesture
        (onSwipeEnd)      Handler
```

## Data Flow

### Touch Tracking

1. `onTouchDown`: Record start position, identify starting key
2. `onTouchMove`: Update position, check if left starting key
3. `onTouchUp`: Classify gesture, trigger appropriate handler

### The `hasLeftStartingKey` Gatekeeper

This boolean flag is the single decision point determining gesture type:

```kotlin
// Pointers.kt:1572, called for every MOVE and for the UP position
private fun noteDistanceFromStart(ptr: Pointer, x: Float, y: Float, snap: ConfigSnapshot) {
    if (ptr.hasLeftStartingKey) return
    val maxAllowedDistance = if (snap.short_gestures_enabled) {
        snap.shortGestureMaxDistancePx(_handler.getKeyHypotenuse(ptr.key))
    } else {
        shortGestureMinDistancePx(ptr.key, snap)
    }
    val dx = x - ptr.downX
    val dy = y - ptr.downY
    if (sqrt(dx * dx + dy * dy) > maxAllowedDistance) ptr.hasLeftStartingKey = true
}
```

The boundary is a circle around the touch-down point, not the key's edges, and the flag never
goes back to false. With short gestures off, the boundary is the short-swipe minimum instead.

## Configuration

| Key | Type | Default | Description |
|-----|------|---------|-------------|
| `short_gesture_min_distance` | Int | 28 | Min displacement to trigger a short swipe, as % of key diagonal (slider 10–60) |
| `short_gesture_max_distance` | Int | 140 | **The single short/long boundary** (slider 50–140). Max displacement-from-touch-down (% of key diagonal) a gesture may travel and still be a short swipe; beyond it the gesture is a long (word) swipe. Honored by **both** activation paths (see "Swipe Typing Activation"). The old "200 = disabled" label was never implemented in logic and has been retired — use the Enable Short Gestures toggle to disable short swipes. |
| `tap_duration_threshold` | Int | 150 | Max ms a gesture that already left the key may last and still be classified as a tap (touch-up path only) |
| `swipe_dist` (→ `swipe_dist_px`) | String/Int | 23 | Device-scaled distance with two live roles: mid-move slider/event subkey activation gate, and the absolute cap on the short-swipe minimum for wide keys |

> There is **no** `swipe_speed_threshold` / minimum-speed gate. (Older drafts of this spec listed one; it has never existed in code. Slow swipes are not rejected by speed — see the pause-recovery note in [Swipe Typing](../typing/swipe-typing-spec.md).)

> **Unit safety:** the two percent thresholds are typed as `PercentOfKey` (`Units.kt`, a `@JvmInline value class` like Compose's `Dp`). Consumers must convert via `.toPx(keyDiagonalPx)` — comparing them against raw px displacement no longer compiles. Raw `prefs.get*` reads of gesture keys outside Config/settings/backup layers are rejected by `GesturePrefAccessDriftTest`.

## Public API

### GestureClassifier

```kotlin
// gesture/GestureClassifier.kt (stateless; the ConfigSnapshot is a per-call argument)
class GestureClassifier {

    enum class GestureType {
        TAP,
        SWIPE
    }

    data class GestureData(
        @JvmField val hasLeftStartingKey: Boolean,
        @JvmField val totalDistance: Float,
        @JvmField val timeElapsed: Long,
        @JvmField val keyWidth: Float
    )

    fun classify(gesture: GestureData, config: ConfigSnapshot): GestureType {
        val minSwipeDistance = gesture.keyWidth / 2.0f

        return if (gesture.hasLeftStartingKey &&
            (gesture.totalDistance >= minSwipeDistance ||
             gesture.timeElapsed > config.tap_duration_threshold)) {
            GestureType.SWIPE
        } else {
            GestureType.TAP
        }
    }
}
```

### Pointers Touch Handlers

```kotlin
class Pointers(
    private val _handler: IPointerEventHandler,
    private val _config: Config,
    context: Context
) : Handler.Callback {
    // Called from Keyboard2View's touch dispatch
    fun onTouchDown(x: Float, y: Float, pointerId: Int, key: KeyboardData.Key)
    fun onTouchMove(x: Float, y: Float, pointerId: Int)
    fun onTouchMoveHistorical(x: Float, y: Float, pointerId: Int)
    fun onTouchUp(pointerId: Int, liftX: Float = Float.NaN, liftY: Float = Float.NaN)
    fun onTouchCancel()
}
```

Short-gesture and word routing happen inside `onTouchUp` and `onTouchMove`; there are no
separate `handleShortGesture` / `handleSwipeTyping` methods.

## Implementation Details

### Gesture Classification Logic

| hasLeftStartingKey | Distance | Time | Result |
|--------------------|----------|------|--------|
| FALSE | any | any | TAP |
| TRUE | < keyWidth/2 | <= tap_duration | TAP |
| TRUE | >= keyWidth/2 | any | SWIPE |
| TRUE | any | > tap_duration | SWIPE |

### Key Dimension Calculation

All thresholds use actual device pixels computed at runtime:

```kotlin
// Keyboard2View.kt:1170
override fun getKeyHypotenuse(key: KeyboardData.Key): Float {
    val keyboard = _keyboard ?: return 0f
    val tc = _tc ?: return 0f  // Need theme computed for actual pixel scaling

    // Find the row containing this key to get normalized height
    var normalizedRowHeight = 0f
    for (row in keyboard.rows) {
        for (k in row.keys) {
            if (k == key) {
                normalizedRowHeight = row.height
                break
            }
        }
        if (normalizedRowHeight > 0) break
    }

    if (normalizedRowHeight == 0f) return 0f

    // Convert to actual pixels: normalized * row_height scaling factor
    val keyHeightPx = normalizedRowHeight * tc.row_height
    val keyWidthPx = key.width * _keyWidth

    // Calculate hypotenuse in pixels: sqrt(width² + height²)
    // ...
}
```

### Short Swipe Direction Detection

Direction is calculated from the delta between the touch-down and release positions, as one
of 16 sectors (`Pointers.onTouchUp`, `Pointers.kt:842`):

```kotlin
val a = atan2(dy, dx) + Math.PI
// a is between 0 and 2pi, 0 is pointing to the left
// add 12 to align 0 to the top
val direction = ((a * 8 / Math.PI).toInt() + 12) % 16
```

`DIRECTION_TO_INDEX` maps the sector to a subkey slot and `DIRECTION_TO_SWIPE_DIRECTION`
(`Pointers.directionToSwipeDirection`) to the 8-way `SwipeDirection` used for custom mappings.
`SwipeDirection.fromDelta` / `fromAngle` give the same 8-way direction from a delta (45° per
direction, centred on it).

### No circle or round-trip gestures

CleverKeys does not implement Unexpected Keyboard's circle, anticircle or round-trip
gestures. `gesture/Gesture.kt` still contains the state type
(`Gesture.Name.{Swipe, Roundtrip, Circle, Anticircle}`), but `Pointers` only constructs it
as a marker when a slider or event subkey has been taken (`Pointers.kt:1660`, `:1677`). Its
driver `changed_direction()` was removed together with the `circle_sensitivity` setting
(robustness audit 2026-12-10); nothing calls `moved_to_center()` or `get_gesture()`. The
removed consumer is noted at `Pointers.kt:2813-2815` ("REMOVED: apply_gesture() ... obsolete
with the new swipe typing system"). There is no circle-gesture setting; a `circle_sensitivity`
key in an old backup is filtered out on import (`SettingsValidation.DEPRECATED_KEYS`).

### Swipe Typing Activation — two paths, one boundary

A letter-key gesture can be promoted to a word swipe through **two** code paths. Both are gated on the same single displacement boundary (`hasLeftStartingKey`, i.e. `short_gesture_max_distance`), so they agree on where short ends and long begins.

**Path A — mid-move latch** (`Pointers.kt:1767-1772`). While the finger moves, points feed `ImprovedSwipeGestureRecognizer`. When the recognizer reports `isSwipeTyping()` (>= 2 distinct letter keys **and** `swipe_min_distance` of accumulated path) **and** the finger has crossed the boundary (`ptr.hasLeftStartingKey`), the pointer latches `FLAG_P_SWIPE_TYPING`. Touch-up then completes the word via `onSwipeEnd` (`Pointers.kt:532`).

```kotlin
// Pointers.kt onTouchMove, after path collection
if (isSwipeTypingKey && !snap.short_swipes_only && _swipeRecognizer.isSwipeTyping() &&
    ptr.hasLeftStartingKey && mayBeWordSwipe(ptr)
) {
    ptr.flags = ptr.flags or FLAG_P_SWIPE_TYPING
    stopLongPress(ptr)
}
```

The `&& ptr.hasLeftStartingKey` conjunct is the fix for the **overshoot bug**: `isSwipeTyping()` alone can be satisfied at ~half a key-width when a short directional swipe overshoots into an adjacent letter, which previously committed a word mid-gesture and bypassed the short/long boundary. Gating on the boundary keeps sub-threshold overshoots out of Path A so they reach the touch-up short-gesture decision.

**Path B — touch-up classifier** (`Pointers.kt:663-760`), reached only when Path A did **not** latch. `GestureClassifier.classify()` (which also requires `hasLeftStartingKey`) decides TAP vs SWIPE; SWIPE on a char key calls `onSwipeEnd`, TAP falls to the short-gesture handler. In the short-gesture handler, a sub-boundary gesture that resolves to **no exact-direction subkey** but is a word candidate falls back to a word swipe — word candidates do not accept ±1-fuzzed corner matches (see [Short Swipes → No-Subkey Fallback](short-swipes-spec.md#no-subkey-fallback-to-word-swipe)).

Because both paths require `hasLeftStartingKey`, `short_gesture_max_distance` is the one knob that moves the short/long boundary for the whole system. (The no-subkey fallback is the deliberate sub-boundary exception — an intent signal, not a second threshold.)

`swipe_typing_enabled` gates **every** word route: the mid-move latch, Path B's classifier (a SWIPE classification is demoted to TAP when swipe typing is off — the gesture commits the starting key instead of silently dying in `onSwipeEnd`), the no-subkey fallback, and the return-trip rescue (both via the word-candidate check). See [Short Swipes](short-swipes-spec.md#no-subkey-fallback-to-word-swipe) for the latter two.

### Pointer State

The per-pointer state lives in the internal `Pointers.Pointer` class (`Pointers.kt:2832`). Its main fields (abridged):

```kotlin
internal class Pointer(
    var pointerId: Int,                // -1 when latched
    val key: KeyboardData.Key,         // Starting key
    var value: KeyValue?,              // Selected value with modifiers applied
    var downX: Float,                  // Initial touch X
    var downY: Float,                  // Initial touch Y
    val modifiers: Modifiers,
    var flags: Int,                    // FLAG_P_* (trackpoint, selection-delete, popover, ...)
    val snap: ConfigSnapshot           // Configuration captured at touch-down
) {
    var lastX: Float = downX
    var lastY: Float = downY
    val downTime: Long = System.currentTimeMillis()
    var hasLeftStartingKey: Boolean = false   // The gatekeeper flag
    var gesture: Gesture? = null
    var sliding: Sliding? = null
    var popover: SubkeyPopoverState? = null
}
```

The swipe path itself is held by the shared `ImprovedSwipeGestureRecognizer`, not the pointer.

## Related Specifications

- [Short Swipes](short-swipes-spec.md) - Per-key 8-direction sublabel gestures
- [Cursor Navigation](cursor-navigation-spec.md) - Spacebar swipe cursor movement
- [Selection / Delete](selection-delete-spec.md) - Backspace swipe word-delete and selection
- [Trackpoint Mode](trackpoint-mode-spec.md) - Continuous cursor control
- [Swipe Typing](../typing/swipe-typing-spec.md) - The long-swipe consumer
