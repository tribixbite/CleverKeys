---
title: Special Characters
description: Type symbols, accents, and currency
category: Typing
difficulty: intermediate
related_spec: ../specs/typing/special-characters-spec.md
---

# Special Characters

Access symbols, accented letters, diacritics, and currency symbols through long-press menus and short swipe gestures.

## Quick Summary

| What | Description |
|------|-------------|
| **Purpose** | Type characters not on main keyboard |
| **Access** | Short swipe on keys or symbol keyboard |
| **Types** | Symbols, accents, currency, punctuation |

## Methods to Access Special Characters

### Method 1: Short Swipe (Primary)

Quick flick gestures on keys to access subkeys:

1. **Touch** the key
2. **Flick** in the direction of the subkey
3. The character types immediately

Each key has up to 8 subkey positions (N, NE, E, SE, S, SW, W, NW). The available subkeys depend on the keyboard layout (QWERTY, AZERTY, etc.) and are defined in the layout XML files.

Example on 'e' key (QWERTY US):
- **Swipe NE**: Number (3)
- **Swipe NW**: `#`
- **Swipe SE**: `€` (shown when your language uses it)

Accented letters and accent dead keys are added to the layout by the languages you have enabled, or by hand in Extra Keys.

> [!NOTE]
> With **Settings > Gesture Tuning > Hold for Subkeys > Subkey popover on hold** turned on
> (the default), holding a character key opens a grid of the same subkeys;
> slide to one and let go to type it. With it off, a long press starts key repeat and special
> characters are reached by short swipes only. See [Subkey Popover](../gestures/subkey-popover.md).

### Method 2: Symbol Keyboard

For extensive symbols:

1. Swipe south-east on **Ctrl** (`123+`) to switch to the numeric keyboard
2. Swipe north-west on **Ctrl**, or tap the bottom-left key of the numeric keyboard, for the Greek & Math pane (shown when it is enabled in Extra Keys)
3. Tap **ABC** to return to letters

## Common Special Characters

### Punctuation

| Character | How to Type |
|-----------|-------------|
| **“ ”** (curly quotes) | **Fn**, then `(` or `)` |
| **—** (em dash) | **Fn**, then `_` |
| **–** (en dash) | **Fn**, then `-` |
| **…** (ellipsis) | **Fn**, then `.` |
| **¿** | **Fn**, then `?` |
| **¡** | **Fn**, then `!` |

### Currency Symbols

| Character | Location |
|-----------|----------|
| **$** | Swipe NW on **r** (QWERTY US), or NE on `+` on the numeric keyboard |
| **€** | Swipe SE on **e** where your language adds it, or **Fn**, then `e` |
| **£** | **Fn**, then `l` |
| **¥** | **Fn**, then `y` |
| **₹** | **Fn**, then `r` |

### Mathematical Symbols

| Character | Location |
|-----------|----------|
| **×** | Numeric keyboard: swipe NE on `*` |
| **÷** | Numeric keyboard: swipe SW on `/` |
| **±** | Numeric keyboard: swipe NW on Enter |
| **≠** | Greek & Math pane |
| **≤ ≥** | Greek & Math pane |

## Accented Characters (Diacritics)

For languages requiring diacritics:

### Acute Accent (é)
- Short swipe on the base letter in the appropriate direction

### Grave Accent (è)
- Short swipe on the base letter in the appropriate direction

### Circumflex (ê, î, ô, û, â)

**Method 1 - Subkey (all layouts):**
- Short swipe on the base letter (e, i, o, u, a) in the direction of the circumflex variant

**Method 2 - Dead key (AZERTY):**
- Swipe north-east on the **j** key for the circumflex dead key
- Then type the base letter (e, i, o, u, a)
- The combined character appears (ê, î, ô, û, â)

### Umlaut/Diaeresis (ë)
- Short swipe on the base letter in the appropriate direction

### Tilde (ñ)
- Short swipe on n or a/o

### Cedilla (ç)
- Short swipe on c

## Tips and Tricks

- **Learn subkeys**: Check which characters are in which direction
- **Speed**: Short swipes are faster than long-press once learned
- **Customize**: You can change subkey assignments in Settings
- **Language packs**: Some accents only appear with language pack installed
- **Dead keys (AZERTY)**: Use j north-east for the circumflex, j north-west for the diaeresis, d north-west for the grave and d south-west for the acute accent, then type the letter
- **All layouts supported**: short swipes and the subkey popover work on QWERTY, AZERTY, Dvorak, etc.

> [!TIP]
> If you frequently use certain special characters, consider customizing subkey positions to place them in easier-to-reach directions.

## Settings

| Setting | Location | Description |
|---------|----------|-------------|
| **Long Press Timeout** | Input Behavior | Time before key repeat or the subkey popover starts (default: 600ms) |
| **Short Gesture Min/Max Distance** | Gesture Tuning | How far a flick must travel, and where it stops being a short swipe |

## Related Features

- [Short Swipes](../gestures/short-swipes.md) - Gesture-based character access
- [Per-Key Actions](../customization/per-key-actions.md) - Customize subkeys
- [Emoji](emoji.md) - Emoji and emoticons

## Technical Details

See [Special Characters Technical Specification](../specs/typing/special-characters-spec.md).
