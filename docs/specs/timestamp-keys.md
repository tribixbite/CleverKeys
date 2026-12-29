# Timestamp Keys

> **Note:** As of v1.4.0, the canonical version of this specification lives at
> [`docs/wiki/specs/customization/timestamp-keys-spec.md`](../wiki/specs/customization/timestamp-keys-spec.md)
> and renders at <https://cleverkeys.app/specs/customization/timestamp-keys-spec/>.
> This file is preserved for cross-references but may not be kept in sync.

## Overview

Timestamp keys insert the current date and/or time formatted according to a user-specified pattern when pressed. This allows users to quickly insert dates, times, or combined datetime strings without typing them manually.

## Key Files

| File | Class/Function | Purpose |
|------|----------------|---------|
| `src/main/kotlin/tribixbite/cleverkeys/KeyValue.kt:176` | `Kind.Timestamp` | Enum value for timestamp keys |
| `src/main/kotlin/tribixbite/cleverkeys/KeyValue.kt:219-232` | `TimestampFormat` | Class holding pattern and symbol |
| `src/main/kotlin/tribixbite/cleverkeys/KeyValue.kt:562-566` | `makeTimestampKey()` | Factory method to create keys |
| `src/main/kotlin/tribixbite/cleverkeys/KeyValueParser.kt:160-163` | `parseTimestampKeydef()` | Parser for short syntax (long syntax: the `"timestamp"` branch at `:287-293`) |
| `src/main/kotlin/tribixbite/cleverkeys/KeyEventHandler.kt:1774-1778` | `handleTimestampKey()` | Formats and inserts time |

## Architecture

```
Key Press (timestamp key)
       |
       v
+----------------------+
| KeyEventHandler      | -- Receives timestamp KeyValue
| key_up()             |
+----------------------+
       |
       v
+----------------------+
| handleTimestampKey() | -- Pattern from KeyValue.getTimestampFormat()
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
| InputConnection      | -- Commit formatted text
| commitText()         |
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

Uses Java DateTimeFormatter patterns:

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
class TimestampFormat(
    val pattern: String,
    private val _symbol: String
) : Comparable<TimestampFormat>   // toString() returns the symbol
```

### Factory Method

```kotlin
fun makeTimestampKey(symbol: String, pattern: String, flags: Int = 0): KeyValue {
    var f = flags
    if (symbol.length > 1) f = f or FLAG_SMALLER_FONT
    return KeyValue(TimestampFormat(pattern, symbol), Kind.Timestamp, 0, f)
}
```

### Handler Implementation

```kotlin
private fun handleTimestampKey(format: KeyValue.TimestampFormat) {
    val text = TimestampFormatter.format(format.pattern)
    if (text == null) Log.w("KeyEventHandler", "Invalid timestamp format: ${format.pattern}")
    sendText(text ?: format.pattern) // show the pattern itself, so the user sees what is wrong
}
```

### Parser Implementation

```kotlin
// KeyValueParser.kt: the key_action `timestamp:'pattern'` of the short syntax
// `symbol:timestamp:'pattern'`; the symbol before the colon is applied by the caller.
private fun parseTimestampKeydef(m: Matcher): KeyValue {
    val pattern = parseQuotedPayload(m)
    return KeyValue.makeTimestampKey("📅", pattern, 0)
}
```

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
| `c` | short weekday name (`Wed`) | weekday number, counted from the region's first day of the week (`4`) |
| `F` | which one of its weekday in the month (`2` for the second Wednesday) | on Android versions with an older `java.time`: the day within a 7-day block of the month (`1`-`7`) |
| `DD` | day of the year, two digits or more (`07`, `123`) | the same; where `java.time` cannot print day 100 and later in two digits, the older formatter does |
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
