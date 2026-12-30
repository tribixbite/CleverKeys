---
title: Appearance Settings
description: Customize keyboard size, shape, and visual options
category: Settings
difficulty: beginner
---

# Appearance Settings

Configure how the keyboard looks on screen, including size, margins, and visual options.

## Quick Summary

| What | Description |
|------|-------------|
| **Purpose** | Customize keyboard appearance |
| **Access** | Settings > Appearance |
| **Options** | Height, margins, borders, opacity |

## Keyboard Height

Adjust the overall keyboard height:

| Setting | Description |
|---------|-------------|
| **Keyboard Height (Portrait)** | Height as a percentage of the screen in vertical orientation (20–60%, default 27%) |
| **Keyboard Height (Landscape)** | The same in horizontal orientation (20–60%, default 40%) |
| **Keyboard Height (Inner Screen)** / **Landscape Height (Inner Screen)** | Heights for the unfolded inner screen of a foldable; disabled on other devices |

### How to Change

1. Open **Settings**
2. Scroll to **Appearance** section
3. Adjust the **Keyboard Height (Portrait)** or **Keyboard Height (Landscape)** slider
4. Changes apply immediately

## Split Keyboard

On a wide screen (an unfolded phone or a tablet) the keyboard can show in two halves, one for each
thumb. It works with every layout, and the symbol and number pages are split too.

| Setting | Description |
|---------|-------------|
| **Split keyboard** | Where the keyboard splits: **Never**, **Foldable phones** (the default) or **Foldable phones and tablets** |
| **Repeat middle keys when split** | Keys in the middle (G and V on QWERTY, the colon on symbol pages) appear on both halves, so either thumb reaches them (on by default) |

- The keys keep their usual size and order, so they are where you expect them after unfolding.
- A folded phone, and a regular phone held sideways, keep the whole keyboard.
- While the numpad is shown beside the letters (**Input Behavior > Show Numpad**), the keyboard is not split.
- Swipe typing works across the gap.

## Margins

### Bottom Margin

Add space between keyboard and screen edge (**Bottom Margin (Portrait)** and **(Landscape)**, 0–30% of the screen height):

| Setting | Effect |
|---------|--------|
| **0** | Keyboard touches screen edge |
| **Higher values** | More gap (useful for gesture navigation) |

### Horizontal Margin

Add space on the left and right sides. **Left Margin** and **Right Margin** are separate sliders for
portrait and landscape (0–45% of the screen width each, at most 90% together; default 1% in
portrait and 5% in landscape):

| Setting | Use Case |
|---------|----------|
| **0** | Full-width keyboard |
| **Higher values** | Narrower keyboard (one-handed use) |

## Key Borders

Customize key outline appearance:

| Setting | Description |
|---------|-------------|
| **Key Border Opacity** | How visible the key outlines are (0–100%) |
| **Custom Border Config** | Replace the theme's key corners and outline width with the two sliders below (off by default) |
| **Border Radius** | Corner roundness (0 = square, higher = rounder) |
| **Border Line Width** | Thickness of key outlines |

## Opacity Settings

Control transparency levels:

| Setting | Range | Description |
|---------|-------|-------------|
| **Keyboard Opacity** | 0-100% | Overall keyboard transparency |
| **Key Background Opacity** | 0-100% | Transparency of key backgrounds |
| **Activated Key Opacity** | 0-100% | Transparency of a key's background while it is pressed (default 80%) |

## Other Appearance Settings

| Setting | Description |
|---------|-------------|
| **Character Size** | Font size of the primary key labels |
| **Secondary Label Size** | Size of the small corner (flick/short-swipe) labels, independent of Character Size — turn it down if larger Character Size makes them overlap (default 100% = unchanged) |
| **Label Brightness** | Visibility of key text |
| **Key Vertical Margin** / **Key Horizontal Margin** | Gap between keyboard rows and between keys in a row |
| **Scale numpad height** | Stretch PIN and numpad rows to fill the full keyboard height (default: on) |
| **Show gesture hints on familiar looks** | The iOS-, Gboard-, SwiftKey- and Samsung-style looks hide corner hints; turn on to show every hint (default: off) |
| **Key-press preview** | The CleverKeys look and those four looks show the pressed character in a pop-up above the key (default: on) |
| **Language name on the space bar** | The Samsung-style look shows the current language on the space bar (default: on) |
| **Animated scenes** | The scene themes move (default: on); speed, intensity, frame rate and related sliders appear below it. See [Themes](../customization/themes.md) |

These related settings are in the **Input Behavior** section, not in Appearance:

| Setting | Description |
|---------|-------------|
| **Number Row** | Hidden, Numbers Only or Numbers + Symbols (default: Hidden) |
| **Show Numpad** | Never, Landscape Only or Always (default: Never) |
| **Numpad Layout** | High First (7-8-9 on top) or Low First (1-2-3 on top) |

Custom layouts without a bottom row keep their normal row height. A custom numeric
layout can explicitly request scaling with XML `numpad_height="true"`.

## Tips and Tricks

- **Large screens**: Increase height percentage
- **Small screens**: Reduce margins
- **One-handed**: Raise **Left Margin** or **Right Margin** on one side
- **Gesture nav phones**: Add bottom margin

## Common Questions

### Q: How do I make the keyboard smaller?

A: Reduce keyboard height percentage and add horizontal margins for a narrower, shorter keyboard.

### Q: Can I have different sizes for portrait and landscape?

A: Yes, there are separate height sliders for portrait and landscape orientation.

### Q: The keyboard background is transparent!

A: Increase **Keyboard Opacity** in the Appearance section.

## Related Features

- [Themes](../customization/themes.md) - Colors and styling
- [Accessibility](accessibility.md) - Haptic feedback settings
