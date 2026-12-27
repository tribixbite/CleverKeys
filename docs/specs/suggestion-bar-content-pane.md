# Suggestion Bar & Content Pane System

## Feature Overview
**Feature Name**: Suggestion Bar & Content Pane System
**Priority**: P0
**Status**: Complete
**Target Version**: v1.2.6

### Summary
The suggestion bar displays word predictions above the keyboard and can be replaced by emoji/clipboard panes using a simple view-swap mechanism in a topPane container.

### Motivation
Users need word suggestions while typing, and the ability to quickly access emoji and clipboard without leaving the keyboard. The content pane system provides a unified container that swaps between different content types.

## Architecture

### Device glyph support (GH #181, 2026-10-03)

`EmojiGridView` filters categories, recents and search through the same device-font
support check. Unicode emoji sequences must pass `Paint.hasGlyph` as a whole; a
decomposed unsupported ZWJ sequence is hidden as well as a missing single character.
The paint comes from an actual cell with `emojiGridButton` styling, so fallback fonts
match rendering. Answers are kept for the process (`EmojiGlyphCache`, 2026-12-24) and asked again
when the cell typeface or the load state of EmojiCompat's font changes. The category tabs use the
same check: a tab shows its group's first drawable emoji, and a group with none has no tab.

The final resource group is text emoticons/kaomoji. Those are checked per visible
codepoint instead of demanding a single ligature for an entire face. Whitespace,
format controls and variation selectors do not require standalone glyphs. Filtering
does not delete recent-use records or modify the emoji catalogue: a later font update
can make those entries visible again. Search's result count reflects the filtered list.
`Issue118EmojiOverflowTest` covers unsupported compound emoji, supported keycaps and
ZWJ sequences, ASCII/CJK text faces, and both presentation entry points.

See [Android's glyph-check contract](https://developer.android.com/reference/android/graphics/Paint#hasGlyph(java.lang.String)).

### View Hierarchy

```
inputViewContainer (LinearLayout, VERTICAL)
├── topPane (FrameLayout) - contains EITHER scrollView OR contentPaneContainer
│   └── scrollView (HorizontalScrollView) - default, contains SuggestionBar
│       └── SuggestionBar (LinearLayout)
│   OR
│   └── contentPaneContainer (FrameLayout) - when emoji/clipboard/GIF shown
│       └── [emoji_pane OR clipboard_pane OR gif_pane] (added dynamically)
└── keyboardView (Keyboard2View) - wrap_content height
```

### Simple TopPane Design

Uses simple FrameLayout swap instead of ViewFlipper for reliability:
- **topPane**: FrameLayout that holds ONE child at a time (either scrollView or contentPaneContainer), except while a message shows over an open pane (below)
- **View swap**: Child views are removed/added directly, no animation complexity
- **Height managed**: topPane's LayoutParams.height is updated when switching modes
- **No gap**: Direct LinearLayout stacking ensures no gap between topPane and keyboard

### Key Files

| File | Class/Function | Purpose |
|------|----------------|---------|
| `wiring/KeyboardComponentGraph.kt` | `object SuggestionBarPane` (formerly `SuggestionBarInitializer`, renamed v1.32.381) | `initialize(...)` builds the hierarchy; `switchToContentPaneMode` / `switchToSuggestionBarMode` swap; `calculateContentPaneHeight` |
| `SuggestionBar.kt` | `SuggestionBar` | Displays word suggestions |
| `SuggestionBarPropagator.kt` | `SuggestionBarPropagator` | Passes view references to managers |
| `PredictionViewSetup.kt` | `PredictionViewSetup` | Coordinates setup in onStartInputView |
| `KeyboardReceiver.kt` | `KeyboardReceiver` | Handles show/hide content pane |
| `CleverKeysService.kt` | `CleverKeysService` | Tracks view references across app switches |
| `res/layout/emoji_pane.xml` | - | Emoji picker layout |
| `res/layout/clipboard_pane.xml` | - | Clipboard manager layout |
| `res/layout/gif_pane.xml` | - | GIF panel layout (see `gif-panel-spec.md`) |
| `PaneHeaderLayout.kt` | `PaneHeaderLayout` | Emoji and GIF search over tabs; one row on a phone in landscape, so a whole emoji row fits the 96 dp pane |

### Component Responsibilities

- **SuggestionBarPane** (`wiring/KeyboardComponentGraph.kt`): Creates the complete view hierarchy (`initialize`). Provides `switchToContentPaneMode()` and `switchToSuggestionBarMode()` for swapping; callers are `PredictionViewSetup` (build + height) and `KeyboardReceiver` (pane/strip switching).

- **SuggestionBar**: Custom LinearLayout that displays word predictions. Supports multiple modes: suggestions, password, emoji search status.

- **topPane**: Simple FrameLayout that holds either scrollView (suggestion bar) or contentPaneContainer (emoji/clipboard). Views are swapped by removing one and adding the other.

- **KeyboardReceiver**: Manages content pane visibility via `showContentPane()` and `hideContentPane()`. Tracks state with `isContentPaneShowing` and `currentPaneType`.

- **PredictionViewSetup**: Orchestrates setup during `onStartInputView()`. Returns all view references in `SetupResult`.

- **CleverKeysService**: Persists view references (`_topPane`, `_scrollView`, `_contentPaneContainer`) across app switches.

## Technical Design

### View Swapping

When showing content pane:
```kotlin
// SuggestionBarPane.switchToContentPaneMode()  (wiring/KeyboardComponentGraph.kt)
fun switchToContentPaneMode(topPane: FrameLayout, contentPane: FrameLayout,
                            scrollView: HorizontalScrollView, height: Int) {
    // Remove scrollView if present
    if (scrollView.parent == topPane) {
        topPane.removeView(scrollView)
    }

    // Resize topPane
    topPane.layoutParams.height = height
    topPane.layoutParams = topPane.layoutParams

    // Add contentPane with explicit height
    contentPane.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, height)
    if (contentPane.parent != topPane) {
        (contentPane.parent as? ViewGroup)?.removeView(contentPane)
        topPane.addView(contentPane)
    }

    topPane.requestLayout()
}
```

When hiding content pane:
```kotlin
// SuggestionBarPane.switchToSuggestionBarMode()  (wiring/KeyboardComponentGraph.kt)
fun switchToSuggestionBarMode(topPane: FrameLayout, contentPane: FrameLayout,
                              scrollView: HorizontalScrollView, height: Int) {
    // Remove contentPane if present
    if (contentPane.parent == topPane) {
        topPane.removeView(contentPane)
    }

    // Resize topPane
    topPane.layoutParams.height = height
    topPane.layoutParams = topPane.layoutParams

    // Add scrollView with explicit height
    scrollView.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, height)
    if (scrollView.parent != topPane) {
        (scrollView.parent as? ViewGroup)?.removeView(scrollView)
        topPane.addView(scrollView)
    }

    topPane.requestLayout()
}
```

### Strip height

The strip is 40 dp (`SuggestionBarPane.stripHeightPx`). With word predictions and swipe typing both
off it rests at 0 px (#148) and opens to 40 dp only while inline autofill chips, a message or the
voice indicator are on the bar: `SuggestionBar.onInlineAutofillVisibilityChanged` →
`KeyboardReceiver.setInlineChipsShowing`, `onOverlayActiveChanged` → `setBarOverlayActive`. A pane
open at that moment keeps `topPane`; closing it (`hideContentPane`) goes to `restingStripHeight()`,
the same rule. `PredictionViewSetup` does not collapse the strip under any of them on a field restart.

### Messages and voice input over an open pane (2026-12-24)

The pane takes the bar's place, so a bar message and the voice indicator (with its stop and cancel)
were invisible while one was open. `SuggestionBar.onOverlayActiveChanged` reports when such content
starts and ends (`isShowingOverlayContent`: a message, the voice indicator, a password-field notice)
→ `KeyboardReceiver.setBarOverlayActive` → `SuggestionBarPane.setContentPaneBarOverlay`: the bar
becomes the first 40 dp of `topPane` and the pane is laid out below it. `topPane` keeps its height,
so the keyboard does not move. This is the one time `topPane` has two children. With no pane open,
the same signal opens a collapsed strip (above).

### Content Pane Addition

Emoji/clipboard panes are added dynamically:
```kotlin
// KeyboardReceiver.SWITCH_EMOJI
emojiPane = keyboard2.inflate_view(R.layout.emoji_pane) as ViewGroup
contentPaneContainer?.let { container ->
    container.removeAllViews()
    (pane?.parent as? ViewGroup)?.removeView(pane)
    pane?.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, contentPaneHeight)
    container.addView(pane)
    showContentPane()
}
currentPaneType = PaneType.EMOJI
```

## Configuration

| Key | Type | Default | Description |
|-----|------|---------|-------------|
| `suggestion_bar_opacity` | Int | 80 (`Defaults.SUGGESTION_BAR_OPACITY`) | Suggestion bar opacity (0-100) |
| `clipboard_pane_height_percent` | Int | 30 | Content pane height as % of screen |
| `word_prediction_enabled` | Boolean | true | Enable word predictions |
| `swipe_typing_enabled` | Boolean | true | Enable swipe typing |

## State Management

```kotlin
// KeyboardReceiver state
private var isContentPaneShowing: Boolean = false
private var currentPaneType: PaneType = PaneType.NONE

private enum class PaneType { NONE, EMOJI, CLIPBOARD, GIF }   // KeyboardReceiver.kt
```

### Critical: State Reset on App Switch

When the keyboard hides (app switch), state flags MUST be reset unconditionally:
```kotlin
// Called from CleverKeysService.onFinishInputView()
fun resetContentPaneState() {
    val wasShowing = isContentPaneShowing

    if (wasShowing) {
        hideContentPane()  // Resets isContentPaneShowing
    }

    // CRITICAL: Always reset pane type to prevent toggle issues
    currentPaneType = PaneType.NONE
    closeCurrentPaneRoutingState(byUser = false)  // clipboard search reset, emojiSearchManager.onPaneClosed(), …
}

private fun hideContentPane() {
    // CRITICAL: Reset state flag FIRST, before checking null views
    isContentPaneShowing = false

    val top = topPane
    val content = contentPaneContainer
    val scroll = scrollView

    if (top == null || content == null || scroll == null) {
        return  // Views null, but state already reset
    }

    SuggestionBarPane.switchToSuggestionBarMode(top, content, scroll, restingStripHeight())
}
```

### View Reference Persistence

View references must persist across `onStartInputView` calls:
```kotlin
// CleverKeysService fields
private var _topPane: FrameLayout? = null
private var _scrollView: HorizontalScrollView? = null
private var _contentPaneContainer: FrameLayout? = null

// Passed to setupPredictionViews and saved from result
val result = PredictionViewSetup.create(...).setupPredictionViews(
    _suggestionBar, _inputViewContainer, _contentPaneContainer, _topPane, _scrollView
)
_topPane = result.topPane
_scrollView = result.scrollView
```

## Bug Fixes History

### Gap Between Content Pane and Keyboard
**Fixed**: v1.2.5

**Root Cause**: ViewFlipper with MATCH_PARENT heights didn't measure correctly in IME window.

**Solution**: Replaced ViewFlipper with simple topPane FrameLayout. Views swapped directly with explicit heights.

### Panels Empty After App Switch
**Fixed**: v1.2.6

**Root Cause**: When extracting `scrollView` from hierarchy after content pane was showing, `topPane.getChildAt(0)` returned `contentPaneContainer` not `scrollView`, resulting in null `scrollView`. The `hideContentPane()` then returned early without resetting `isContentPaneShowing`, causing toggle logic to malfunction.

**Solution**:
1. Pass existing view references to `setupPredictionViews` instead of re-extracting from hierarchy
2. Reset `isContentPaneShowing = false` FIRST in `hideContentPane()`, before null checks
3. Always reset `currentPaneType = NONE` in `resetContentPaneState()` unconditionally

## Dependencies

### Internal Dependencies
- `Theme`: For suggestion bar styling
- `Config`: For opacity and height settings
- `emoji_pane.xml` / `clipboard_pane.xml` / `gif_pane.xml`: content views (inflated by `KeyboardReceiver`)

### Android Dependencies
- `LinearLayout`: Root container (vertical orientation)
- `FrameLayout`: topPane and contentPaneContainer
- `HorizontalScrollView`: Scrollable suggestions

## Recent Enhancements (v1.2.6)

### Emoji Long-Press Tooltip (Implemented)
Long-pressing an emoji displays its name in a PopupWindow positioned above the pressed cell:
- Uses `showAsDropDown()` for reliable IME positioning
- Programmatic view creation (no XML inflation issues)
- Auto-dismisses on scroll or after 2.5 seconds
- Shows Unicode names for unmapped emojis
- Shows country names for flag emojis (260+ mappings)
- Shows descriptive names for emoticons (100+ mappings)

Key files: `EmojiTooltipManager.kt`, `EmojiGridView.kt`, `Emoji.kt`

### Emoticons Category
Text emoticons added as final emoji category:
- 119 text emoticons (smileys, kaomoji)
- Searchable via keyword index ("shrug", "lenny", "tableflip")
- Length-based text scaling for proper cell fit
- Grid spacing prevents overlap

## Recent Enhancements (v1.2.7)

### Close Buttons for Content Panes
Both emoji and clipboard panes now have close buttons (▼ arrow) in their header row:

```kotlin
// KeyboardReceiver.kt (the callback setters are in EmojiSearchManager / ClipboardManager)
emojiSearchManager?.setOnCloseCallback {
    handle_event_key(KeyValue.Event.SWITCH_BACK_EMOJI)
}

clipboardManager.setOnCloseCallback {
    handle_event_key(KeyValue.Event.SWITCH_BACK_CLIPBOARD)
}
```

### Clipboard Tab System
The clipboard pane now organizes items into three tabs sharing the header row with search:

| Tab | Icon | Description |
|-----|------|-------------|
| History | 📋 | Recent clipboard history (default) |
| Pinned | 📌 | Pinned items |
| Todos | ✓ | To-do items |

Layout structure:
```
┌─────────────────────────────────────┐
│ 📋 📌 ✓  [Search...]  📅  [▼]       │ ← Header: Tabs + Search + Close
├─────────────────────────────────────┤
│ [Clipboard items...]                │ ← Content area
├─────────────────────────────────────┤
│ [◀]         1 / 3              [▶]  │ ← Pagination (if >100 items)
└─────────────────────────────────────┘
```

### Clipboard Pagination
For large histories (>100 items), pagination improves performance:
- Items displayed 100 per page
- Pagination bar appears at bottom when needed
- Search still filters ALL items across all pages
- Page navigation with ◀/▶ buttons

Key files: `ClipboardManager.kt`, `ClipboardHistoryView.kt`, `clipboard_pane.xml`

## Future Enhancements

1. **Animation**: Add smooth crossfade when swapping content.

2. **Gesture Navigation**: Swipe up/down to show/hide content pane.

3. **Emoji Favorites**: Pin frequently used emoji to a favorites bar.

---

**Created**: 2026-01-20
**Last Updated**: 2026-10-23 (names re-verified against HEAD: `SuggestionBarPane`, `PaneType.GIF`, opacity default 80)
**Owner**: tribixbite
