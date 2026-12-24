# Gesture Recognition System

> **Note:** As of v1.4.0, the canonical version of this specification lives at
> [`docs/wiki/specs/gestures/gesture-system-overview-spec.md`](../wiki/specs/gestures/gesture-system-overview-spec.md) and renders at <https://cleverkeys.app/specs/gestures/gesture-system-overview-spec/>.
> This file is preserved for cross-references but may not be kept in sync.

## Overview

CleverKeys implements a multi-layered gesture recognition system that handles four gesture types: short swipes (directional swipes within a key for sublabels), long swipes (gestures across keys for word prediction), circle/rotation gestures (for double letters), and slider gestures (continuous value adjustment). The `hasLeftStartingKey` flag is the central decision point that routes touches to the appropriate handler.

## Key Files

| File | Class/Function | Purpose |
|------|----------------|---------|
| `src/main/kotlin/tribixbite/cleverkeys/Pointers.kt` | `Pointers` | Touch event handling, gesture pipeline routing (~1100 lines) |
| `src/main/kotlin/tribixbite/cleverkeys/GestureClassifier.kt` | `GestureClassifier` | TAP vs SWIPE classification (65 lines) |
| `src/main/kotlin/tribixbite/cleverkeys/Gesture.kt` | `Gesture` | Circle/rotation state machine (141 lines) |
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
// Pointers.kt, onTouchMove handler
if (ptr.key != null && !ptr.hasLeftStartingKey) {
    val keyHypotenuse = _handler.getKeyHypotenuse(ptr.key)
    val maxAllowedDistance = keyHypotenuse * (config.short_gesture_max_distance / 100.0f)
    val distanceFromStart = sqrt((x - ptr.downX).pow(2) + (y - ptr.downY).pow(2))

    if (distanceFromStart > maxAllowedDistance) {
        ptr.hasLeftStartingKey = true  // Permanently set for this touch
    }
}
```

The boundary is a circle around the TOUCH-DOWN point, not the key's edges: at the default 140 %
it is 270 px (2.5 key widths) on a 1080 px phone, so 63 % of real "the" swipes never cross it
and are decided at touch-up by the short-swipe branch below. The UP position counts too: a lift
past the boundary sets the flag like a MOVE past it. Percentages are of the key DIAGONAL: a
same-row neighbour is 55 %, the neighbour one row up 87 %, `b` to `y` 168 % (table in the
robustness audit, section 12).

**With short gestures OFF** the boundary is the short-swipe MINIMUM instead (robustness audit
2026-12-10, F1): there is no short zone, so a word leaves its key as soon as it moves that far.
Max Distance has no effect then and is hidden; Min Distance stays visible.

### Short-swipe word routing at touch-up (2026-12-10)

Inside the boundary a letter-start gesture is either a word or a subkey. Rules, in order
(`Pointers.onTouchUp`; audit `docs/audit/2026-12-10-short-swipe-subkey-audit.md`):

1. **Release = the UP position** (`releaseX/releaseY`), not the last MOVE, for the minimum,
   the boundary and the sector. An accessibility tap (no motion event) keeps the last MOVE.
2. **Word candidate + word-shaped path = word** (`ShortSwipeShape`): bend (largest distance
   of a raw sample from the down-to-release chord / chord) >= 0.30, or overshoot (travel past
   either chord end / chord) >= 0.60. This runs BEFORE any lookup, so a user's custom mapping
   in the release sector does not take a word-shaped swipe either (maintainer 2026-12-10: "pool"
   typed a custom subkey in `p`'s south-west corner). A straight, bowed (<= 15 %) or slightly
   hooked (20 %) corner flick stays below both and keeps its subkey or mapping; two letters in
   a straight line toward an occupied corner ("lo" toward `(`) keep the subkey too.
3. **A custom mapping in the release sector** runs next, for a straight word candidate or any
   non-candidate (`customMapping_beatsAStraightWordCandidate_notAWordShapedOne`,
   `ShortWordSubkeyRouteTest.customMapping_*`, `pool_withACustomSouthWestSubkeyOnP_*`).
4. Word candidate, straight path: the exact-sector subkey if any, else the word.
5. Not a candidate: the sector or a neighbouring 22.5° bin (custom mapping before default).

**Word candidacy** needs two registered letter keys and `swipe_min_distance` of path. Key
registration (`SwipeKeyRegistrar`) refuses a fast-moving sample on a key the finger has been on
for less than `swipe_min_dwell_time` (7 ms); that time runs from the last sample NOT on the key,
using the `MotionEvent` event time, so a 165 Hz panel (samples 6 ms apart) registers keys like a
120 Hz one.

### Robustness rules (2026-12-10)

From `docs/audit/2026-12-10-swipe-robustness-and-settings-audit.md` (section 11 lists the
commits; guard `SwipeRobustnessTest`):

- **Non-character keys** (Backspace, Enter, Shift, bottom row) never start a word: leaving the
  key does not disqualify a short swipe, and their short/long boundary is the DEFAULT 140 % of
  their own diagonal whatever the Max Distance slider says (F6).
- **Short-swipe minimum** = Min Distance % of the key diagonal. Only on a key wider than one
  unit is it capped at `swipe_dist_px` x 0.8, and never below a one-unit key's minimum (F5).
- **Return-trip words** ("pop"): a word candidate with at least one key width of path that ends
  within half its path of its start is a word, whatever its duration (F4).
- **A hold** is a finger that stayed within 8 dp (`Config.HOLD_STILLNESS_DP`, the platform
  touch slop) of the touch-down point for the WHOLE long-press timeout
  (`Pointer.farthestFromDown`), for every key; Backspace's selection mode and TrackPoint keep
  their movement rules (F7, F9).
- **A press whose key repeat has run** (`Pointer.repeating`) stays a hold until it is released:
  no path, word, short swipe or Event subkey comes out of it, and the lift is that key's own
  release wherever the finger is by then. Only a slider subkey may still take it over (a held Space
  becoming the cursor slider). A deliberate slide ends the repeat of every key but Backspace
  (2026-12-24, M-1).
- **A detached keyboard view** (`Pointers.close()`) drops its pressed fingers and every pending
  long-press or repeat timer; latched and locked modifiers stay, because minimizing the keyboard and
  each `setInputView` detach the same view and attach it again (2026-12-24, M-2).
- **Recognizer thresholds** (`swipe_min_distance_percent`, key distance, dwell, noise,
  high-velocity, smoothing) are fixed per gesture from the owner pointer's snapshot
  (`RecognizerThresholds`); the coordinator does not re-read the live `swipe_typing_enabled` (F8).
- **Word-candidacy path** is `swipe_min_distance_percent` of a one-unit key's WIDTH (F3).
- **Password fields** without the opt-in: the snapshot has swipe typing off
  (`Config.snapshotSwipeTyping`), so a gesture there is a tap or short swipe; a swipe that still
  reaches the pipeline types its first letter (F10).
- **Order**: decodes queue (`PredictionTaskRunner.submitQueued`) and words commit in swipe order
  (`SwipeCommitOrder`); none is dropped for being late (F11).
- **Empty slate**: the bar says "No word found for that swipe" (F12).
- **MotionEvent history** feeds the owner's path (F13; see `Keyboard2View.onTouch`).
- **Settings**: `circle_sensitivity` removed (dead); the gesture floats, `swipe_dist` and
  `longpress_timeout` have one range each (slider = import = read clamp); Min Distance is
  never above Max Distance (S4-S6).
- **Path containment** (share of the path inside the starting key) is measured and logged in
  debug builds (`SHORT_SWIPE_SHAPE … inside=`) but decides nothing: it cannot tell a straight
  two-letter word from an overshooting flick (audit section 12).

**One owner pointer.** The recognizer belongs to one pointer (`Pointers._swipeOwner`). Only the
owner feeds it, reads its path and candidacy at release, and resets it. A pointer takes it at
touch-down when nobody owns it, or when a LETTER lands while the owner is an idle character key
(not moving past the short-swipe minimum, not swipe typing): the Space thumb of a two-thumb
rollover. A second finger landing or tapping mid-swipe neither stops nor resets the swiper's
path, and its release cannot commit the swiper's word. Modifier owners keep it (Shift held +
letter tap stays a chord).

## Configuration

| Key | Type | Default | Description |
|-----|------|---------|-------------|
| `short_gesture_min_distance` | Int | 28 | Min displacement to trigger a short swipe, as % of key diagonal |
| `short_gesture_max_distance` | Int | 140 | Short/long boundary for CHARACTER keys: max displacement (% of key diagonal, from the touch-down point) still treated as a short swipe; above = long (word) swipe. Honored by both the mid-move latch and the touch-up classifier. Slider and import range 50-140 since 2026-12-13 (F2: 140 is both the default and the top; the v8 migration lowers a stored 141-200 to 140 and a backup's 141-200 imports as 140). Non-character keys use the default 140 % whatever this says (F6); with short gestures off it has no effect (F1). |
| `short_swipes_only` | Boolean | false | GH #147/#87 "Short Swipes Only" (Gesture Tuning). Effective only with short gestures on. While on, every gesture whose displacement reaches the minimum resolves to its direction's subkey (custom mapping first, ±1-bin fuzz) whatever its length: `short_gesture_max_distance` and `hasLeftStartingKey` are ignored at touch-up, and a long hold after such a movement does not repeat or remap the key. A swipe toward an empty direction of a key that has any short swipe types nothing; a key with no short swipe at all keeps its tap. `Config.refresh` forces the live `swipe_typing_enabled` off while it is on (the stored preference is untouched; the Swipe Typing switch shows it disabled), and `Pointers` also refuses every word-swipe route for a snapshot with the mode on. Tests: `PointersShortSwipesOnlyTest`. |
| `tap_duration_threshold` | Long | 150 | Shown as "Short Two-Letter Swipe Time". Read only by `GestureClassifier`, whose time term decides only for a path under half a key width: reachable only with short gestures off and both Min Distance and Minimum Swipe Distance below half a key. Not used by the return-trip rescue since 2026-12-10 (F4). |
| `swipe_min_distance_percent` | Int | 67 | Word-candidacy path, % of a one-unit key's WIDTH (15..100). Replaced `swipe_min_distance` (raw px, 72) on 2026-12-10 (F3); `Config.migrate` v7 and the settings import convert old values through the reference 108 px key. |
| `swipe_dist` (→ `swipe_dist_px`) | String/Int | 23 | Device-scaled distance: slider/event subkey activation gate + cap on the short-swipe minimum of keys wider than one unit (never below a one-unit key's minimum) |

> No `swipe_speed_threshold` / minimum-speed gate exists (it was never in code). Word activation goes through two paths, both gated on `short_gesture_max_distance` — see the canonical [Gesture System Overview](../wiki/specs/gestures/gesture-system-overview-spec.md) "Swipe Typing Activation" section.

## Public API

### GestureClassifier

```kotlin
class GestureClassifier(private val context: Context) {

    enum class GestureType { TAP, SWIPE }

    data class GestureData(
        val hasLeftStartingKey: Boolean,
        val totalDistance: Float,
        val timeElapsed: Long,
        val keyWidth: Float
    )

    fun classify(gesture: GestureData): GestureType {
        val minSwipeDistance = gesture.keyWidth / 2.0f

        return if (gesture.hasLeftStartingKey &&
                   (gesture.totalDistance >= minSwipeDistance ||
                    gesture.timeElapsed > maxTapDurationMs)) {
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
    private val handler: Handler,
    private val config: Config
) {
    // Called from Keyboard2View.onTouchEvent
    fun onTouchEvent(event: MotionEvent): Boolean

    // Internal handlers
    private fun onTouchDown(ptr: Pointer, x: Float, y: Float)
    private fun onTouchMove(ptr: Pointer, x: Float, y: Float)
    private fun onTouchUp(ptr: Pointer)

    // Gesture routing
    private fun handleShortGesture(ptr: Pointer, direction: SwipeDirection)
    private fun handleSwipeTyping(ptr: Pointer)
}
```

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
// Keyboard2View.kt
override fun getKeyHypotenuse(key: KeyboardData.Key): Float {
    val tc = themeComputed ?: return 0f

    // Find row height from layout
    var normalizedRowHeight = 0f
    for (row in keyboard.rows) {
        for (k in row.keys) {
            if (k == key) {
                normalizedRowHeight = row.height
                break
            }
        }
    }

    // Convert to actual pixels
    val keyHeightPx = normalizedRowHeight * tc.row_height
    val keyWidthPx = key.width * keyWidth

    return sqrt(keyWidthPx.pow(2) + keyHeightPx.pow(2))  // Diagonal in pixels
}
```

### Short Swipe Direction Detection

Direction calculated from delta between start and end positions:

```kotlin
private fun calculateSwipeDirection(dx: Float, dy: Float): SwipeDirection {
    val angle = atan2(-dy.toDouble(), dx.toDouble())  // Negative Y because screen coords
    val degrees = Math.toDegrees(angle)

    return when {
        degrees in -22.5..22.5 -> SwipeDirection.E
        degrees in 22.5..67.5 -> SwipeDirection.NE
        degrees in 67.5..112.5 -> SwipeDirection.N
        degrees in 112.5..157.5 -> SwipeDirection.NW
        degrees > 157.5 || degrees < -157.5 -> SwipeDirection.W
        degrees in -157.5..-112.5 -> SwipeDirection.SW
        degrees in -112.5..-67.5 -> SwipeDirection.S
        degrees in -67.5..-22.5 -> SwipeDirection.SE
        else -> SwipeDirection.E
    }
}
```

### Circle Gesture Detection

Removed. The rotation state machine's driver (`Gesture.changed_direction`) had no caller and its
setting (`circle_sensitivity`) changed nothing; both were deleted on 2026-12-10 (robustness audit
S4). `Gesture` now only marks a pointer whose direction was decided mid-move (slider, Event
subkey).

### Swipe Typing Activation

Long swipes trigger word prediction when finger leaves starting key:

```kotlin
private fun onTouchUp(ptr: Pointer) {
    val gestureType = gestureClassifier.classify(GestureData(
        hasLeftStartingKey = ptr.hasLeftStartingKey,
        totalDistance = ptr.totalDistance,
        timeElapsed = ptr.timeElapsed,
        keyWidth = getKeyWidth(ptr.key)
    ))

    when (gestureType) {
        GestureType.SWIPE -> {
            if (ptr.hasLeftStartingKey) {
                // Long swipe - word prediction
                onSwipeEnd(ptr.swipePath)
            } else {
                // Short swipe - sublabel action
                val direction = calculateSwipeDirection(ptr.dx, ptr.dy)
                handleShortGesture(ptr, direction)
            }
        }
        GestureType.TAP -> {
            handleTap(ptr.key)
        }
    }
}
```

### Pointer State

```kotlin
data class Pointer(
    var key: KeyboardData.Key?,       // Starting key
    var downX: Float,                  // Initial touch X
    var downY: Float,                  // Initial touch Y
    var currentX: Float,               // Current X
    var currentY: Float,               // Current Y
    var downTime: Long,                // Touch start time
    var hasLeftStartingKey: Boolean,   // The gatekeeper flag
    var swipePath: MutableList<Point>, // Path for word prediction
    var flags: Int                     // State flags (trackpoint, selection-delete, etc.)
)
```
