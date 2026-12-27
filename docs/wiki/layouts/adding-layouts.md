---
title: Adding Layouts
description: Install and manage keyboard layouts
category: Layouts
difficulty: beginner
---

# Adding Layouts

Install new keyboard layouts to support different languages and keyboard styles.

## Quick Summary

| What | Description |
|------|-------------|
| **Purpose** | Add new keyboard layouts |
| **Access** | Settings > Activities > Layout Manager > Add Layout |
| **Options** | QWERTY variants, language-specific layouts |

## Built-in Layouts

CleverKeys includes 88 built-in layouts (Layout Manager > **Add Layout** > **Predefined**), among them:

| Layout | Description |
|--------|-------------|
| **QWERTY** | Standard US English layout |
| **AZERTY** | French keyboard layout |
| **QWERTZ** | German keyboard layout |
| **Dvorak** | Alternative English layout |
| **Colemak** | Ergonomic alternative layout |

### Familiar-style layouts

If you are coming from another phone keyboard, four US-English QWERTY layouts copy the
arrangement of its default letter pane, so your thumbs find keys where they expect them, and
each comes with that keyboard's **look** — colours, key shapes and gaps, in light and dark
following your system (see [Themes](../customization/themes.md#familiar-looks)). With several
of them enabled, swiping the space bar switches both the layout and the look.
Add one from **Settings > Layout Manager > Add Layout**.

| Layout | Number row | Letter hints | Bottom row (key widths) |
|--------|------------|--------------|-------------------------|
| **QWERTY (iOS-style)** | none | none | 123 (1.25) · emoji (1.25) · space (5) · return (2.5) |
| **QWERTY (Gboard-style)** | none | digits 1–0 on the top row | ?123 (1.5) · comma (1) · emoji (1) · space (4) · period (1) · enter (1.5) |
| **QWERTY (SwiftKey-style)** | none | digits 1–0 up on the top row (symbols `% ^ ~ \| [ ] < > { }` up-right), `@ # & * - + = ( )` and `_ $ " ' : ; /` up below — not drawn | 123 (1) · emoji (1) · comma, mic above (1) · space (4.5) · period, `? !` (1) · enter (1.5) |
| **QWERTY (Samsung-style)** | none | Samsung's alternative characters up-right on every letter except `n` (`+ × ÷ = / _ < > [ ]` on the top row) — not drawn | !#1 (1.5) · comma, emoji above (1) · space (5) · period (1) · enter (1.5) |

All four keep the half-key indent of the second row and have all 26 letters as keys, so
both swipe engines serve them as they serve standard QWERTY. Their own bottom row replaces
CleverKeys' standard one, so the standard row's keys moved to corners: Ctrl and Fn on the
123 key; settings, clipboard, GIF and the keyboard picker on the emoji key (Samsung-style: on
the comma); arrows, Home/End of document and dictation on enter (SwiftKey-style: dictation
on the comma); and the space bar still moves the cursor when you slide along it.

What they cannot copy:

- **Symbol pages.** 123 / ?123 opens CleverKeys' own number pane, not the other
  keyboard's symbol pages. Samsung-style is the exception: !#1 opens its own two symbol
  pages, and the number pane is a right swipe on !#1.
- **Press-and-hold menus.** Hints are swipe corners here: swipe toward the hint or, with
  the subkey popover on, hold the key. iOS-style accents come from your language's extra
  keys.
- **Keys drawn outside the keyboard**, such as the iPhone's globe and microphone buttons
  below the keys: these are the keyboard-picker and dictation corners instead.
- **Extra Keys.** Keys enabled under **Settings > Activities > Configure Extra Keys** (for example cut/copy/paste
  on Z/X/C/V) are still added as on every layout; turn them off there for a cleaner board.
- **Fonts, icons and see-through effects.** The looks use the phone's standard font and
  CleverKeys' own icons; iOS 26's translucent "glass" background is drawn as a flat colour,
  and Gboard's Material You colours use one fixed palette rather than your wallpaper's.

To keep your own theme on one of these layouts, set its **Theme** chip in Layout Manager to
**Follow global theme**. Their looks draw only the hints the real keyboards show (Gboard's
top-row digits; none on the others), but every corner still works when you swipe toward it;
**Settings > Appearance > Show gesture hints on familiar looks** draws them all.

These layouts and looks copy a key arrangement and a visual style only; they use no artwork,
icons or fonts from those keyboards. CleverKeys is not affiliated with or endorsed by Apple,
Google, Microsoft or Samsung; iOS, Gboard, SwiftKey and Samsung Keyboard are their owners'
trademarks.

## Adding Language Layouts

### Via Language Pack Import

To add layouts for other languages:

1. Build or obtain a language pack (see [Language Packs](language-packs.md))
2. Go to **Settings > 🌐 Multi-Language** and turn on **Enable Multi-Language**
3. Tap **Import Pack** and select the language pack `.zip`
4. The dictionary is installed and the language becomes selectable; add its layout in Layout Manager

See [Language Packs](language-packs.md) for details.

### Bundled Languages

Some languages come pre-bundled:

| Language | Layout | Dictionary |
|----------|--------|------------|
| English | QWERTY (US) | Included |
| Spanish | QWERTY (Español) | Included |
| French | AZERTY (Français) | Included |
| German | QWERTZ (Deutsch) | Included |
| Portuguese | QWERTY (Brasileiro) | Included |
| Italian | QWERTY (US) | Included |
| Swedish | QWERTY (Swedish) | Included |

## Managing Layouts

### View Available Layouts

Your enabled layouts are listed in Layout Manager:

1. Go to **Settings > Activities > Layout Manager**
2. The list shows the enabled layouts in switching order; drag a layout to reorder it
3. Tap **Add Layout** and pick from the **System**, **Predefined** or **Custom** tab

### Enabling Multiple Layouts

To switch between layouts:

1. Add each layout in **Layout Manager**
2. Swipe up or down on the space bar (`switch_forward` / `switch_backward`) to cycle
3. See [Switching Layouts](switching-layouts.md) for details

## Layout Types

### Language Layouts

Optimized for specific languages:

| Type | Examples |
|------|----------|
| **Latin** | QWERTY, AZERTY, QWERTZ |
| **Extended** | Nordic, Spanish, Portuguese accents |
| **Alternative** | Dvorak, Colemak |

### Specialized Layouts

For specific use cases:

| Layout | Use Case |
|--------|----------|
| **Number Pad** | Numeric input |
| **Emoji** | Emoji keyboard |

## Tips and Tricks

- **Start simple**: Enable 1-2 layouts maximum for easy switching
- **Match language**: Use layouts designed for your language's characters
- **Learn subkeys**: Each layout has character subkeys for accents and symbols
- **Multi-Language**: For bilingual typing, consider Multi-Language mode instead of switching

> [!TIP]
> You don't need separate layouts for bilingual typing. Enable Multi-Language mode to get predictions from both languages on one layout.

## Limitations

| Feature | Status |
|---------|--------|
| **Custom layout creation** | Available: add your own layout XML in Layout Manager, see [Custom Layouts](custom-layouts.md) |
| **Layout import** | Language packs bring dictionaries, not layouts; a layout is either built in or pasted as custom XML |
| **Per-app layouts** | Not supported |

## Common Questions

### Q: How do I get layouts for my language?

A: Build a language pack using the provided Python scripts, then import via Settings > 🌐 Multi-Language > Import Pack. The pack provides the dictionary; the matching layout must exist in the app's layout list or be added as a [custom layout](custom-layouts.md).

### Q: Can I create custom layouts?

A: Yes. In Layout Manager tap **Add Layout**, open the **Custom** tab and paste or import layout XML. See [Custom Layouts](custom-layouts.md).

### Q: Why can't I find my language's layout?

A: Look in Layout Manager > **Add Layout** > **Predefined**. If it is not there, add it as a [custom layout](custom-layouts.md) or request it via GitHub issues. Language packs add dictionaries, not layouts.

### Q: Do I need different layouts for different languages?

A: Not always. Many Latin-alphabet languages work on QWERTY with subkeys for accented characters. Multi-Language mode provides predictions for multiple languages on one layout.

## Related Features

- [Switching Layouts](switching-layouts.md) - Change between layouts
- [Language Packs](language-packs.md) - Import language dictionaries
- [Multi-Language](multi-language.md) - Type in multiple languages
- [Backup & Restore](../troubleshooting/backup-restore.md) - Save your configuration
