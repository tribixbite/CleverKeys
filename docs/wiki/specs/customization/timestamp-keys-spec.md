---
title: Timestamp Keys — Technical Specification
description: Customizable timestamp keys that insert formatted date/time strings via DateTimeFormatter patterns
status: implemented
version: v1.4.0
---

# Timestamp Keys

## Overview

Timestamp keys insert the current date and/or time formatted according to a user-specified pattern when pressed. This allows users to quickly insert dates, times, or combined datetime strings without typing them manually.

## Key Files

| File | Class/Function | Purpose |
|------|----------------|---------|
| `src/main/kotlin/tribixbite/cleverkeys/KeyValue.kt:176` | `Kind.Timestamp` | Enum value for timestamp keys |
| `src/main/kotlin/tribixbite/cleverkeys/KeyValue.kt:219-232` | `TimestampFormat` | Class holding pattern and symbol |
| `src/main/kotlin/tribixbite/cleverkeys/KeyValue.kt:562-566` | `makeTimestampKey()` | Factory method to create keys |
| `src/main/kotlin/tribixbite/cleverkeys/KeyValueParser.kt:160-163` | `parseTimestampKeydef()` | Parser for short syntax |
| `src/main/kotlin/tribixbite/cleverkeys/KeyEventHandler.kt:1774-1778` | `handleTimestampKey()` | Formats and inserts time |

## Architecture

```
Key Press (timestamp key)
       |
       v
+----------------------+
| KeyEventHandler      | -- Receives timestamp KeyValue
| (Kind.Timestamp)     |
+----------------------+
       |
       v
+----------------------+
| handleTimestampKey() | -- Extract pattern from KeyValue.timestampFormat
+----------------------+
       |
       v
+----------------------+
| TimestampFormatter   | -- Format current time with pattern
| .format()            |
+----------------------+
       |
       v
+----------------------+
| sendText()           | -- Commit formatted text
|                      |
+----------------------+
```

## Syntax

### Short Syntax

```
symbol:timestamp:'pattern'
```

Example: `📅:timestamp:'yyyy-MM-dd'` displays "📅" and inserts "2026-01-15"

### Long Syntax (Legacy)

```
:timestamp symbol='symbol':'pattern'
```

Example: `:timestamp symbol='📅':'yyyy-MM-dd HH:mm'`

## Pattern Format

Uses Java DateTimeFormatter patterns (see "The two formatters" below):

| Pattern | Description | Example |
|---------|-------------|---------|
| `yyyy` | 4-digit year | 2026 |
| `yy` | 2-digit year | 26 |
| `MM` | Month (01-12) | 01 |
| `MMM` | Month abbrev | Jan |
| `dd` | Day (01-31) | 15 |
| `HH` | Hour 24h (00-23) | 14 |
| `hh` | Hour 12h (01-12) | 02 |
| `mm` | Minute (00-59) | 30 |
| `ss` | Second (00-59) | 45 |
| `a` | AM/PM | PM |
| `E` | Day of week | Thu |
| `EEEE` | Full day name | Thursday |

## Pre-defined Timestamp Keys

Available without specifying patterns:

| Key Name | Symbol | Pattern | Output Example |
|----------|--------|---------|----------------|
| `timestamp_date` | 📅 | `yyyy-MM-dd` | 2026-01-15 |
| `timestamp_time` | 🕐 | `HH:mm` | 14:30 |
| `timestamp_datetime` | 📆 | `yyyy-MM-dd HH:mm` | 2026-01-15 14:30 |
| `timestamp_time_seconds` | ⏱ | `HH:mm:ss` | 14:30:45 |
| `timestamp_date_short` | 📅 | `MM/dd/yy` | 01/15/26 |
| `timestamp_date_long` | 🗓 | `EEEE, MMMM d, yyyy` | Thursday, January 15, 2026 |
| `timestamp_time_12h` | 🕐 | `h:mm a` | 2:30 PM |
| `timestamp_iso` | 📋 | `yyyy-MM-dd'T'HH:mm:ss` | 2026-01-15T14:30:45 |

## Implementation Details

### Data Class

```kotlin
// KeyValue.kt:219 (compareTo/equals/hashCode omitted)
class TimestampFormat(
    val pattern: String,
    private val _symbol: String
) : Comparable<TimestampFormat> {
    override fun toString(): String = _symbol
}
```

### Factory Method

```kotlin
// KeyValue.kt:562
fun makeTimestampKey(symbol: String, pattern: String, flags: Int = 0): KeyValue {
    var f = flags
    if (symbol.length > 1) f = f or FLAG_SMALLER_FONT
    return KeyValue(TimestampFormat(pattern, symbol), Kind.Timestamp, 0, f)
}
```

### Handler Implementation

```kotlin
// KeyEventHandler.kt:1774
private fun handleTimestampKey(format: KeyValue.TimestampFormat) {
    val text = tribixbite.cleverkeys.customization.TimestampFormatter.format(format.pattern)
    if (text == null) android.util.Log.w("KeyEventHandler", "Invalid timestamp format: ${format.pattern}")
    sendText(text ?: format.pattern) // show the pattern itself, so the user sees what is wrong
}
```

### Parser Implementation

`timestamp:` is one of the key-definition tokens of `KeyValueParser` (`KEYDEF_TOKEN`); the
quoted payload is the pattern. A `symbol:` prefix, handled by the general key-definition
parser, replaces the default symbol:

```kotlin
// KeyValueParser.kt:160
private fun parseTimestampKeydef(m: Matcher): KeyValue {
    val pattern = parseQuotedPayload(m)
    return KeyValue.makeTimestampKey("📅", pattern, 0)
}
```

The long syntax is parsed in the same file (`"timestamp" ->`, `KeyValueParser.kt:287`).

### The two formatters

`customization/TimestampFormatter.kt` is the only reader of timestamp patterns (since 2026-12-25,
audit M-45): timestamp keys, TIMESTAMP short swipes, the pattern dialog's preview and its check
before saving, and the popover's label all use it, so they agree.

- **Android 8 and later**: `java.time` (`DateTimeFormatter` with a `ZonedDateTime`, so zone letters
  work). A pattern it rejects goes to `java.text.SimpleDateFormat`, which alone knows `aa`, `HHH`,
  five or more `z`, and unquoted `{`, `}`, `#`.
- **Android 7**: `SimpleDateFormat` only.

Layout keys always read patterns this way. Short swipes used `SimpleDateFormat` alone before 2.0, so
on Android 8 and later a saved short swipe with one of these types something else now:

| Pattern | Before | Now |
|---------|--------|-----|
| `u` | weekday number (`4`) | year (`2026`) |
| `S`, `SS`, `SSSS` and longer | milliseconds (`123`, `0123`) | that many decimals of the second (`1`, `12`, `1230`); `SSS` is the same |
| `ZZZZ` | `+0100` | `GMT+01:00` |
| `ZZZZZ` | `+0100` | `+01:00` |
| `[HH:mm]` | `[14:05]` | `14:05`; quote the brackets to type them: `'['HH:mm']'` |
| digits in Arabic, Persian, Bangla and other languages with their own | that language's digits | `0`-`9` |

The built-in keys and the dialog's presets use none of these letters; the digits apply to them too.
Letters only `java.time` has (`Q`, `n`, `xxx`, `XXXX` and others) are now accepted for short swipes.

### Error Handling

If the pattern is invalid:
1. Logs warning: `"Invalid timestamp format: [pattern]"`
2. Falls back to inserting the pattern string itself
