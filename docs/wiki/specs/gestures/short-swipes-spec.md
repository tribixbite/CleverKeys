---
title: Short Swipes - Technical Specification
user_guide: /wiki/gestures/short-swipes/
status: implemented
version: v1.5.0
---

# Short Swipes Technical Specification

## Overview

Short swipe gesture detection for quick subkey access in 8 directions from any key.

## Key Components

| Component | File | Purpose |
|-----------|------|---------|
| Pointers | `Pointers.kt` (`onTouchMove` :1584, `getNearestKeyAtDirection` :1341, touch-up short-gesture branch in `onTouchUp` :491, `DIRECTION_TO_INDEX` :3413) | Swipe detection and direction |
| KeyboardData | `KeyboardData.kt` | Subkey definitions |
| Config | `Config.kt` | Distance thresholds |
| KeyValue | `KeyValue.kt` | Subkey values |

## Direction Calculation

Direction is a 16-sector index (22.5° slices, 0 = north, clockwise). The touch-up
short-gesture branch computes it from the release displacement (`Pointers.kt:842-845`), and
`Pointers.onTouchMove` computes it the same way for slider and event subkeys once the finger
has travelled `swipe_dist_px` from the touch-down point (`Pointers.kt:1649-1652`). There is no `getSwipeDirection()` and no `DIRECTION_*`
constant set:

```kotlin
if (dist >= snap.swipe_dist_px && ptr.gesture == null) {
    // Pointer moved significantly - check for special key activation FIRST
    val a = atan2(dy, dx) + Math.PI
    val direction = ((a * 8 / Math.PI).toInt() + 12) % 16
```

## Direction to Subkey Slot

The sector selects a layout slot through a lookup table; slot numbers are the layout XML's
`key1`…`key8` (`key1` NW, `key2` NE, `key3` SW, `key4` SE, `key5` W, `key6` E, `key7` N,
`key8` S):

```kotlin
// Pointers.kt:3413
val DIRECTION_TO_INDEX = intArrayOf(
    7, 2, 2, 6, 6, 4, 4, 8, 8, 3, 3, 5, 5, 1, 1, 7
//  n ne ne  e  e se se  s  s sw sw  w  w nw nw  n
//  0  1  2  3  4  5  6  7  8  9 10 11 12 13 14 15
)
```

`DIRECTION_TO_SWIPE_DIRECTION` (`Pointers.kt:3450`) maps the same 16 sectors onto the
8-value `SwipeDirection` enum that per-key customization stores.

## Distance Thresholds

```kotlin
// Config.kt
object Defaults {
    const val SHORT_GESTURE_MIN_DISTANCE = 28   // % of key DIAGONAL (hypotenuse)
    const val SHORT_GESTURE_MAX_DISTANCE = 140  // % of key DIAGONAL; also the short/long boundary
}
```

Distances are measured from the touch-down point and compared against a percentage of the key **diagonal** (`getKeyHypotenuse`), not the width. `short_gesture_max_distance` is the single short/long boundary: at or below it a gesture is a short swipe, above it a long (word) swipe.

### Threshold Logic

The live logic (`Pointers.onTouchUp`, the TAP branch) measures release displacement from the
touch-down point against the key **diagonal**. On a key wider than one unit the minimum is
capped so wide keys stay easy:

```kotlin
// Pointers.kt (touch-up short-gesture branch, abridged)
val dx = releaseX - ptr.downX
val dy = releaseY - ptr.downY
val distance = sqrt(dx * dx + dy * dy)
val keyHypotenuse = _handler.getKeyHypotenuse(ptr.key)
val minDistance = shortGestureMinDistancePx(ptr.key, snap)
val maxDistance = if (isCharKey) snap.shortGestureMaxDistancePx(keyHypotenuse)
    else NON_WORD_KEY_MAX_DISTANCE.toPx(keyHypotenuse)

if (distance >= minDistance && (shortSwipesOnly || distance <= maxDistance)) { /* short swipe */ }

// prefs/ConfigSnapshot.kt:191
fun shortGestureMinDistancePx(keyDiagonalPx: Float, oneUnitDiagonalPx: Float = keyDiagonalPx): Float {
    val percentMin = short_gesture_min_distance.toPx(keyDiagonalPx)
    if (!(keyDiagonalPx > oneUnitDiagonalPx)) return percentMin
    val oneUnitMin = short_gesture_min_distance.toPx(oneUnitDiagonalPx)
    val cap = if (swipe_dist_px > 0) maxOf(swipe_dist_px * 0.8f, oneUnitMin) else Float.MAX_VALUE
    return minOf(percentMin, cap)
}
```

- Keys of one unit or less (ordinary letter keys) always use the percentage.
- Wider keys (Backspace, Shift, Space, Enter) cap it at `swipe_dist_px * 0.8`, never below
  what a one-unit key of the same height asks for.
- A non-character key uses the default boundary (140 % of its own diagonal) as its maximum,
  whatever the Max Distance slider says (`NON_WORD_KEY_MAX_DISTANCE`, `Pointers.kt:3308`).

### Short Swipes Only (GH #147, #87)

`short_swipes_only` (default `false`, `Defaults.SHORT_SWIPES_ONLY`, `Config.kt:184`; Settings >
Gesture Tuning > **Short Swipes Only**; commit 918dc322) removes the upper bound: every swipe of
at least the minimum distance types the subkey in its direction however long it is, a swipe
toward a direction with no subkey types nothing, and swipe typing is off while it is on. The
effective flag is `short_gestures_enabled && short_swipes_only` (`Config.kt:1974-1975`), so it
needs short gestures enabled; the Swipe Typing toggle and the max-distance slider show
"Off while Short Swipes Only is on" / "Not used while Short Swipes Only is on" descriptions
(`strings.xml:838-839`).

## Subkey Resolution

A sector with no subkey borrows from its two neighbours (±1 sector, about 67° in total), so
a slightly off-axis flick still finds the intended subkey. `modifyKey` is applied in the same
step so a key removed by the active modifiers counts as absent:

```kotlin
// Pointers.kt:1330-1366 (comments abridged)
private fun getKeyAtDirection(k: KeyboardData.Key, direction: Int): KeyValue? {
    return k.keys[DIRECTION_TO_INDEX[direction]]
}

private fun getNearestKeyAtDirection(ptr: Pointer, direction: Int): KeyValue? {
    // [i] is [0, -1, +1], scanning ~19% of the circle's area (3 directions = 67.5°)
    var i = 0
    while (i > -2) {  // Changed from -3 to -2 (±1 range)
        val d = (direction + i + 16) % 16
        val k = _handler.modifyKey(getKeyAtDirection(ptr.key, d), ptr.modifiers)
        if (k != null) {
            if (k.getKind() == KeyValue.Kind.Slider && abs(i) >= 2) {
                i = (i.inv() shr 31) - i
                continue
            }
            return k
        }
        i = (i.inv() shr 31) - i
    }
    return null
}
```

## No-Subkey Fallback to Word Swipe

When a short swipe resolves to **no accepted subkey** in its direction but the gesture is a word candidate — the recognizer registered ≥2 distinct letter keys (including a key registered on the **final** sample, via `promoteWordCandidacy()`) and ≥`swipe_min_distance` of path — and swipe typing is enabled on a char key, the gesture is committed as a **word swipe** instead of falling through to a first-letter tap (`Pointers.kt`, the `gestureValue == null` branch).

**Exact-direction vs ±1 fuzz.** Subkey lookup normally scans ±1 of the 16 direction slots (`getNearestKeyAtDirection`) so deliberate flicks are forgiving of angle. Word candidates, however, only accept the **exact-direction** slot (i=0): default layouts populate corners densely (`ne`=digits, `nw`=symbols), so with the fuzz a word-shaped gesture almost always found *something* — a "we" swipe tilted <22.5° up reached `ne="2"`, and a "the"-shaped gesture (end vector W) reached `nw="%"`. A deliberate corner flick computes the corner's own direction (e.g. 45° → dir 2 → exact `ne`) and still wins even when the flick crossed into the adjacent key; fuzz-only matches lose to the word. Non-candidates (single-key flicks, non-char keys such as backspace `nw=delete_last_word`) keep the full ±1 forgiveness.

This lets compact words swiped toward a direction with no sublabel (e.g. "we") still produce a word, **without** weakening overshoot protection: an overshoot toward an *assigned* subkey takes the subkey branch above and never reaches this fallback. The fallback is bounded to the sub-boundary short zone (it lives inside `distance <= maxDistance`, where `maxDistance` uses the same `short_gesture_max_distance` that gates `hasLeftStartingKey`), so it never competes with clearly-long swipes — those have already committed via the mid-move latch.

Intent ordering at the boundary, for a gesture that registered ≥2 keys below the boundary:

| Subkey assigned in direction? | Outcome |
|---|---|
| Yes (exact direction) | Short swipe → emit subkey (overshoot tolerated) |
| No (or ±1-fuzz only) | Word candidate → word swipe; otherwise first-letter tap |

**Return-trip rescue.** A word whose path returns near its start ("pop", "lol") ends with displacement *below* the short-swipe minimum and would fall through to a first-letter tap. The plain-tap fallthrough rescues it as a word when the gesture is a word candidate, lasted longer than `tap_duration_threshold`, and the end displacement is under half the traced path. Straight gestures (taps, overshoots, flicks) have displacement ≈ path and can never match; fast grazes fail the duration check. This applies whether or not short gestures are enabled.

## Visual Feedback

The swipe trail is drawn by `Keyboard2View.drawSwipeTrail(canvas, snap, swipePath)`
(`Keyboard2View.kt:2403`) from the recognizer's path when `swipe_trail_enabled` is set; width,
colour and effect come from the Swipe Trail settings in the captured `ConfigSnapshot`.

## Configuration

| Setting | Key | Default | Range |
|---------|-----|---------|-------|
| **Min Distance** | `short_gesture_min_distance` | 28 (% of key diagonal) | 10-60 (`SettingsRanges.SHORT_GESTURE_MIN_DISTANCE`, `Config.kt:923`) |
| **Max Distance** (short/long boundary) | `short_gesture_max_distance` | 140 (% of key diagonal) | 50-140 (`SettingsRanges.SHORT_GESTURE_MAX_DISTANCE`, `Config.kt:932`); the range was 50-200 before 2026-12-13 |
| **Enable Short Gestures** | `short_gestures_enabled` | true | boolean (`Config.kt:171`) |
| **Short Swipes Only** | `short_swipes_only` | false | boolean (`Config.kt:184`) |

`short_gesture_max_distance` is the short/long boundary: displacement at or below it is a short swipe (subkey); beyond it the gesture continues as a word swipe. The old "200 = disabled" UI label was never implemented and has been retired (`Config.kt:1579`). Both distances are stored as `PercentOfKey` — a value class that makes raw-pixel vs percent confusion uncompilable (`Config.kt:1578-1579`).

## Calibration Activity

`ShortSwipeCalibrationActivity.kt` provides:

1. Visual tutorial with animated diagram
2. Slider controls for min distance and the short/long boundary — same `%`-of-key-diagonal units and ranges (10–60 / 50–140) as the Settings sliders; saving calls `Config.refresh()` so the engine picks the values up immediately
3. Interactive practice area — measured displacement is converted to % through a representative key diagonal (width = narrow-side/10, height from the configured keyboard height over 4 rows) so feedback matches the engine's interpretation; the real engine uses the touched key's actual diagonal
4. Real-time gesture type feedback (TAP / SHORT SWIPE / LONG SWIPE → word)

## Related Specifications

- [Gesture System](https://github.com/tribixbite/CleverKeys/blob/main/docs/specs/gesture-system.md) - Overall gesture handling
- [Special Characters Specification](../typing/special-characters-spec.md) - Subkey access
- [Per-Key Customization](https://github.com/tribixbite/CleverKeys/blob/main/docs/specs/short-swipe-customization.md) - Custom subkeys
