---
title: Haptics Settings - Technical Specification
description: Per-event haptic feedback via VibratorCompat — system performHapticFeedback by default, opt-in custom vibration duration, and the #154 one-time migration.
user_guide: /wiki/settings/haptics/
status: implemented
version: v1.5.0
---

# Haptics Settings Technical Specification

## Overview

Haptic feedback is centralized in `VibratorCompat`. By default, key presses use Android's `View.performHapticFeedback()` — the low-latency, OEM-tuned system effects — instead of driving the `Vibrator` service directly. A user who turns **Use System Vibration** off (or moves the **Custom Duration (optional)** slider) opts into the custom path (`vibrate_custom = true`), which vibrates for an explicit duration via the `Vibrator` API.

## Key Components

| Component | File | Purpose |
|-----------|------|---------|
| `VibratorCompat.vibrate` | `src/main/kotlin/tribixbite/cleverkeys/VibratorCompat.kt:56-90` | Single entry point: master gate → per-event gate → system-vs-custom dispatch |
| `HapticEvent` | `VibratorCompat.kt:20` | Enum: `KEY_PRESS`, `PREDICTION_TAP`, `TRACKPOINT_ACTIVATE`, `LONG_PRESS`, `SWIPE_COMPLETE` |
| Haptic defaults | `Config.kt:114-126` (`object Defaults`) | Compile-time defaults |
| `HapticsMigration` | `Config.kt:1285-1306` | Pure decision logic for the #154 one-time cleanup |
| `Config.migrateForcedVibrateCustom` | `Config.kt:2934-2955` | Pref wiring for the migration |
| Settings UI | `ui/settings/sections/AccessibilitySection.kt` | Master toggle, **Use System Vibration** switch, duration slider (slider write sets `vibrate_custom = true`), per-event switches |

## Dispatch Logic

```kotlin
// VibratorCompat.kt:56-90 (comments shortened)
fun vibrate(v: View, config: Config, event: HapticEvent = HapticEvent.KEY_PRESS) {
    // Master toggle - when disabled, no haptic feedback at all
    if (!config.haptic_enabled) {
        return
    }

    // Check if this specific event type is enabled in app settings
    if (!isEventEnabled(config, event)) {
        return
    }

    // Use custom duration if enabled, otherwise use system haptics
    if (config.vibrate_custom && config.vibrate_duration > 0) {
        // User wants custom vibration - use Vibrator directly
        vibratorVibrate(v, config.vibrate_duration)
    } else {
        // Use system haptic feedback - low latency, OEM optimized
        val hapticConstant = getHapticConstant(event)
        val flags = HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING or
                    HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING

        val performed = v.performHapticFeedback(hapticConstant, flags)

        // Fallback to manual vibration if performHapticFeedback fails
        if (!performed) {
            vibratorVibrate(v, getDefaultDuration(event))
        }
    }
}
```

Design points:

- **System path by default.** `vibrate_custom` defaults `false` (`Config.kt:114`), so keypresses hit `performHapticFeedback(KEYBOARD_TAP, ...)` — pre-loaded hardware effects with lower latency than a `Vibrator.vibrate()` round-trip (#154).
- **`FLAG_IGNORE_VIEW_SETTING or FLAG_IGNORE_GLOBAL_SETTING`** — the app's own per-event toggles are authoritative; intended so that users who disabled system-wide touch haptics can still opt into keyboard feedback.
- **Graceful fallback.** If the constant isn't supported (`performed == false`, e.g. older devices), a manual vibration of a per-event default duration fires instead (`VibratorCompat.kt:84-88`).
- **Per-event constants**: `KEY_PRESS` → `KEYBOARD_TAP` (API 27+, else `VIRTUAL_KEY`), `PREDICTION_TAP` → `TEXT_HANDLE_MOVE`, `TRACKPOINT_ACTIVATE` → `CLOCK_TICK`, `LONG_PRESS` → `LONG_PRESS`, `SWIPE_COMPLETE` → `GESTURE_END` (enum KDoc, `VibratorCompat.kt:20-31`; mapping in `getHapticConstant`, `VibratorCompat.kt:116`; `TEXT_HANDLE_MOVE` needs API 27 and `GESTURE_END` API 30, each falling back to `VIRTUAL_KEY`).

## The #154 One-Time Migration

Historically a settings-save bug wrote `vibrate_custom = true` whenever the master vibration toggle was saved, silently forcing every affected install onto the slower manual-vibration path. The forcing code is gone; `migrateForcedVibrateCustom` cleans up installs that still carry the bug-written flag:

```kotlin
// Config.kt:2934-2955 (comments and the log line left out)
fun migrateForcedVibrateCustom(prefs: SharedPreferences) {
    if (safeGetBoolean(prefs, HapticsMigration.MIGRATION_MARKER_KEY, false)) return

    val vibrateCustom = safeGetBoolean(prefs, "vibrate_custom", Defaults.VIBRATE_CUSTOM)
    val paramsAtDefaults =
        safeGetInt(prefs, "vibrate_duration", Defaults.VIBRATE_DURATION) == Defaults.VIBRATE_DURATION

    val e = prefs.edit()
    if (HapticsMigration.shouldClearForcedVibrateCustom(
            vibrateCustom = vibrateCustom,
            paramsAtDefaults = paramsAtDefaults
        )
    ) {
        e.putBoolean("vibrate_custom", false)
    }
    // Always mark migrated so this never runs again.
    e.putBoolean("vibrate_custom_migration_v1", true)
    e.apply()
}
```

- Clears the flag ONLY when `vibrate_duration` is still at its compile-time default (20 ms) — a user who actually moved the slider plausibly chose custom mode and keeps it.
- The marker `vibrate_custom_migration_v1` (`HapticsMigration.MIGRATION_MARKER_KEY`, `Config.kt:1287`) is persisted unconditionally, so the migration runs exactly once per install.
- Decision logic is a pure function (`HapticsMigration.shouldClearForcedVibrateCustom`) with JVM tests; the pref wiring is separate.

## Configuration

Real preference keys (read in `Config.refresh`, `Config.kt:1759-1768`):

| Setting | Key | Default | Source |
|---------|-----|---------|--------|
| **Master toggle** | `vibration_enabled` | `true` | `Config.kt:1762`, default `HAPTIC_ENABLED` `Config.kt:117` |
| **Key press** | `haptic_key_press` | `true` | `Config.kt:1764` / `Defaults:119` |
| **Suggestion tap** | `haptic_prediction_tap` | `true` | `Config.kt:1765` / `Defaults:120` |
| **TrackPoint activate** | `haptic_trackpoint_activate` | `true` | `Config.kt:1766` / `Defaults:121` |
| **Long press** | `haptic_long_press` | `true` | `Config.kt:1767` / `Defaults:122` |
| **Swipe complete** | `haptic_swipe_complete` | `true` (since 2026-05: confirms word recognition; disable per-user if distracting) | `Config.kt:1768` / `Defaults:126` |
| **Custom vibration mode** | `vibrate_custom` | `false` | `Config.kt:1759` / `Defaults:114` |
| **Custom duration (ms)** | `vibrate_duration` | `20` | `Config.kt:1760` / `Defaults:115` |

The Settings UI exposes, in the **Accessibility** section: the master toggle (**Vibration Feedback**), a **Use System Vibration** switch (on = `vibrate_custom = false`, the low-latency `performHapticFeedback` path; off = the `Vibrator` one-shot of the duration below), the **Custom Duration (optional)** slider (5–100 ms in 5 ms steps, `SettingsRanges.VIBRATE_DURATION`, enabled only while the switch is off; dragging it re-asserts `vibrate_custom = true`), and the five per-event switches (`AccessibilitySection.kt:52-171`, #154). The switch, the slider and the per-event switches are shown only while the master toggle is on. The master toggle itself never writes `vibrate_custom`.

`android.permission.VIBRATE` is declared in `AndroidManifest.xml`.

## Related Specifications

- [Settings System Architecture](./settings-system-architecture-spec.md) - Preference storage and refresh
- [Input Behavior](./input-behavior-spec.md) - Key event routing that triggers haptics
