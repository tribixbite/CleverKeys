---
title: Performance
description: Optimize keyboard speed and responsiveness
category: Troubleshooting
difficulty: intermediate
---

# Performance

Optimize CleverKeys for better speed, responsiveness, and battery efficiency.

## Quick Summary

| Issue | Common Cause | Solution |
|-------|--------------|----------|
| **Slow typing** | Swipe decoding | Switch the Prediction Engine to Geometric |
| **Lag on open** | Large clipboard | Reduce history limit |
| **Battery drain** | Haptics, animations | Reduce feedback |

## Typing Speed Issues

### Issue: Predictions appear slowly

**Causes:**

| Cause | Impact |
|-------|--------|
| High beam width | More processing |
| Many languages | Multiple dictionaries |
| Large vocabulary | Longer search |

**Solutions:**

1. **Reduce beam width**
   - Settings > Swipe Typing > Full CTC Settings > Beam Width
   - The default is 100 (range 10–300); try 50 and check that swipe accuracy is still acceptable

2. **Reduce languages**
   - Keep only languages you actively use
   - Each language adds processing overhead

### Issue: Key press feels delayed

**Solutions:**

1. **Check haptic timing**
   - Haptic feedback adds slight delay
   - Settings > Accessibility > Custom Duration (optional)
   - Try reducing or disabling

2. **Reduce visual feedback**
   - If your device has slow rendering
   - Disable key borders or reduce opacity in Appearance settings

## Startup Performance

### Issue: Keyboard slow to appear

**Solutions:**

1. **Reduce clipboard history**
   - Settings > Clipboard section > History Limit
   - History is unlimited by default (limit 0); set a limit such as 100 entries

2. **Delete old backups**
   - Backups are files you exported from the **Settings > Backup & Restore** section
   - Delete the ones you no longer need with a file manager

3. **Reduce installed layouts**
   - Settings > Activities > Layout Manager
   - Remove layouts you don't use

### Issue: First swipe word slow

**Explanation:**

The swipe model loads on first use. This is normal behavior.

**Why this happens:**
- The ONNX model is loaded into memory on first swipe
- Subsequent swipes are fast as the model is cached
- This is a one-time delay per keyboard session

## Memory Usage

### Factors Affecting Memory

| Factor | Memory Impact |
|--------|---------------|
| **Language dictionaries** | Grows with the number of languages loaded |
| **Clipboard history** | Varies with content |
| **Swipe model** | ~3 MB file (CTC encoder) |
| **Personal dictionary** | Usually < 1 MB |

### Reduce Memory Usage

1. **Remove unused language packs**
   - Settings > Multi-Language > Language Packs > **Manage**
   - Tap **Delete** on packs you do not use

2. **Reduce clipboard history**
   - Settings > Clipboard > History Limit
   - Smaller = less memory

3. **Clear cache periodically**
   - Android Settings > Apps > CleverKeys > Storage
   - Clear Cache

## Battery Optimization

### Battery Impact Factors

| Feature | Battery Impact |
|---------|----------------|
| **Haptics** | Medium |
| **Swipe predictions** | Medium |
| **Clipboard monitoring** | Low |

### Reduce Battery Usage

1. **Reduce haptics**
   - Settings > Accessibility > Custom Duration (optional)
   - Use lower duration or disable

2. **Disable unneeded haptic events**
   - Settings > Accessibility section
   - Turn off Key Press, Suggestion Tap, etc.

3. **Turn off animated scenes**
   - Settings > Appearance > **Animated scenes** (only the Scenes themes animate)

## Performance Settings

### Quick Performance Profile

For maximum speed on older devices:

| Setting | Value |
|---------|-------|
| Beam Width (Full CTC Settings) | Below the default 100 (range 10–300) |
| Vibration | Off, or a short Custom Duration |
| Clipboard Limit | 25 items |

### Quality vs Speed

| Priority | Settings |
|----------|----------|
| **Speed** | Lower beam width, fewer haptics |
| **Quality** | Beam width above the default 100 (up to 300; more CPU per swipe for marginal accuracy), full haptics |
| **Balanced** | Default settings |

## Device-Specific Tips

### Older Devices

- Use the Geometric engine, or a lower CTC Beam Width
- Disable haptics if laggy
- Keep fewer layouts installed
- Reduce clipboard history

### Low-Memory Devices

- Remove unused language packs
- Reduce clipboard history to 10-25 items
- Clear cache weekly

### High-Performance Devices

- Can use a wider CTC Beam Width (150-300)
- Enable all haptics
- Keep many languages

## Tips for Best Performance

- **Regular cleanup**: Clear cache monthly
- **Update regularly**: Updates often include performance improvements
- **Report issues**: Unexpected slowness may be a bug
- **Test changes**: After adjusting, test typing feel

> [!TIP]
> If keyboard suddenly becomes slow, try clearing cache first. Many issues resolve with a cache clear.

## Common Questions

### Q: Will disabling predictions make typing faster?

A: Yes, but you lose a key feature. Try reducing beam width instead of disabling.

### Q: Does keyboard size affect performance?

A: Minimally. Render time is slightly higher for larger keyboards.

### Q: Why is swipe typing slower than tap typing?

A: Swipe requires running a decoder over the whole gesture. This is expected behavior.

### Q: Should I use battery optimization for CleverKeys?

A: No. Battery optimization may cause keyboard to be killed, making it slow to appear.

## Related Topics

- [Swipe Typing](../typing/swipe-typing.md) - Prediction configuration
- [Haptics](../settings/haptics.md) - Vibration settings
- [Common Issues](common-issues.md) - General troubleshooting
