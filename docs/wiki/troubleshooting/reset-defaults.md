---
title: Reset to Defaults
description: Restore keyboard to factory settings
category: Troubleshooting
difficulty: beginner
---

# Reset to Defaults

Restore CleverKeys settings to their original state when troubleshooting issues or wanting a fresh start.

## Quick Summary

| Reset Type | What's Affected |
|------------|-----------------|
| **Clear Cache** | Temporary data only |
| **Settings Reset** | Settings only (in the app: **Reset All**) |
| **Clear Dictionary** | Learned data and personal words |
| **Full Reset** | Everything (via app data clear) |

## Reset Options

### Option 1: Clear App Cache

Clears temporary data without affecting settings:

1. Go to **Android Settings > Apps > CleverKeys > Storage**
2. Tap **Clear Cache**
3. Keeps all settings and data

### Option 2: Clear Personal Dictionary

Removes what the keyboard learned from your typing:

1. Open CleverKeys **Settings**
2. Expand the **Privacy & Data** section
3. Tap **Forget Learned**
4. Confirm

This deletes learned phrases, word usage, suggestion selections and swipe corrections; dictionaries
and settings are not affected. Words you added yourself are deleted one at a time in
**Dictionary Manager** (the **Custom** tab).

### Option 3: Reset Per-Key Customizations

Restore default short swipe actions:

1. Open **Settings**
2. Tap **Short Swipe Calibration** in the Activities section, then **Customize Per-Key Actions**
3. Tap **Reset All** and confirm
4. Or reset each key by hand

### Option 4: Full Reset (Clear App Data)

Restores everything to factory state:

| Affected |
|----------|
| All settings |
| All customizations |
| Personal dictionary |
| Clipboard history |
| Learned patterns |

**How to:**

1. Go to **Android Settings > Apps > CleverKeys > Storage**
2. Tap **Clear Data** (or Clear Storage)
3. Confirm
4. Keyboard returns to factory state

> [!WARNING]
> Clear Data cannot be undone. Use Backup & Restore first if you want to restore later.

### Option 5: Reset All Settings (in the app)

Puts every setting back to its default without touching your data:

1. Open CleverKeys **Settings**
2. Expand the **Information & Actions** section
3. Tap **Reset All**, then **Reset**

Your custom dictionary, enabled layouts, extra keys, custom themes, backup password, clipboard
history and learned data are kept. The swipe engine choice and its tuning values are kept too.

## Before Resetting

### Backup First

Before any destructive reset, consider backing up:

1. Open CleverKeys **Settings**
2. Expand the **Backup & Restore** section
3. Tap **Export Config**
4. Save the backup file

See [Backup & Restore](backup-restore.md) for details.

### Try Less Drastic Options

Before full reset:

1. **Clear app cache** first (doesn't delete settings)
2. **Force stop** the app
   - Android Settings > Apps > CleverKeys > Force Stop
3. **Restart device**

## After Resetting

### First-Time Setup

After reset, go through setup:

1. **Enable keyboard** in Android system settings
2. **Set as default** keyboard when prompted
3. **Configure settings** as desired

See [First-Time Setup](../getting-started/first-time-setup.md) for guidance.

### Restore from Backup

If you exported a backup:

1. Open CleverKeys **Settings**
2. Expand the **Backup & Restore** section
3. Tap **Import Config**
4. Select your backup file
5. Settings are restored

## Reset for Specific Issues

| Issue | Recommended Reset |
|-------|-------------------|
| **Wrong predictions** | Clear Personal Dictionary |
| **Gesture issues** | Reset Per-Key Customizations |
| **Visual glitches** | Clear Cache, then Clear Data |
| **Keyboard not appearing** | Clear Data + re-enable in Android Settings |
| **General weirdness** | Full Reset (Clear Data) |

## Common Questions

### Q: Will reset delete my imported language packs?

A: Clear Cache doesn't. Clear Data will reset to bundled languages only.

### Q: Can I undo a reset?

A: No, but you can restore from a Backup & Restore backup file if you made one beforehand.

### Q: Will reset fix my keyboard not appearing?

A: Clear Data might help. After clearing, you'll need to re-enable the keyboard in Android Settings > System > Languages & input > On-screen keyboard.

### Q: Does uninstalling and reinstalling do the same thing?

A: Yes, but reinstalling is slower and requires you to re-enable the keyboard in system settings.

### Q: What's the difference between Clear Cache and Clear Data?

A: **Clear Cache** removes temporary files only - your settings stay. **Clear Data** removes everything including settings, like a fresh install.

## Related Topics

- [Backup & Restore](backup-restore.md) - Save before reset
- [Common Issues](common-issues.md) - Try fixes first
- [First-Time Setup](../getting-started/first-time-setup.md) - Setup after reset
