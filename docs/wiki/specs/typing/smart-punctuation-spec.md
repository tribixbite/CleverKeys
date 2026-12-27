---
title: Smart Punctuation - Technical Specification
description: Auto-space tracking, closing-punctuation space swallowing, and opening-punctuation leading-space suppression (SAS-1)
user_guide: /wiki/typing/smart-punctuation/
status: implemented
version: v2.0.0
---

# Smart Punctuation Technical Specification

## Overview

Smart punctuation automatically removes the space before closing punctuation so it attaches to the preceding word. As of v1.2.7 this only applies to spaces that were **auto-inserted** (swipe/suggestion commit) rather than manually typed. As of v1.2.8, sentence-ending punctuation (`.` `!` `?`) re-adds a trailing space to enable autocapitalization.

**SAS-1 (v1.5.0)** rebuilt the decision logic around a shared pure-Kotlin object, `SmartAutoSpace`, and added two refinements:

- **Feature A — leading-space suppression after opening punctuation**: a swiped word or tapped suggestion committed right after `( [ { “ ‘ ¿ ¡` (or a straight quote in opening position) gets no leading auto-space: `("` + swipe "word" → `(word`.
- **Feature B — position-stamped swallow verification**: the "pending automatic space" state now carries the absolute cursor position expected right after the commit. At punctuation time the swallow only fires if the flag is set, the char before the cursor is actually `' '`, and the cursor sits exactly at the stamp — verify-at-use, never trust-the-flag. The closer set was extended with `” ’ … '`, and the v1.2.7 chaining clobber (re-added sentence-ending space flag cleared before it could survive) was fixed.

No new setting: behavior is gated by the existing `smart_punctuation`, `auto_space_before_suggestion`, and `auto_space_after_suggestion` prefs.

## Key Components

| Component | File | Purpose |
|-----------|------|---------|
| SmartAutoSpace | `src/main/kotlin/tribixbite/cleverkeys/SmartAutoSpace.kt` | Pure decision logic: opener/closer sets, `needsLeadingSpace`, `isSwallowEligible` (runs under `runPureTests`) |
| KeyEventHandler | `src/main/kotlin/tribixbite/cleverkeys/KeyEventHandler.kt:559` (`sendText`) | Swallow execution in `sendText` + invalidation on other input/backspace |
| PredictionContextTracker | `src/main/kotlin/tribixbite/cleverkeys/PredictionContextTracker.kt:168-260` | Flag + position stamp state (`markAutoSpacePending` / `invalidateAutoSpacePending` / `onCursorPositionChanged`) |
| KeyEventReceiverBridge | `src/main/kotlin/tribixbite/cleverkeys/wiring/KeyEventReceiverBridge.kt:254-276` | IReceiver bridge to the tracker state |
| SuggestionHandler | `src/main/kotlin/tribixbite/cleverkeys/SuggestionHandler.kt:2354-2520` | Commit path for swiped words and tapped suggestions: Feature A check + stamp capture |
| InputCoordinator | `src/main/kotlin/tribixbite/cleverkeys/InputCoordinator.kt:411` | Cursor-move invalidation hook (the swipe commit itself runs through `SuggestionHandler`) |

## Architecture

```
Commit side (swipe / suggestion tap)                Punctuation side (typed char)
────────────────────────────────────                ──────────────────────────────
SuggestionHandler / InputCoordinator                KeyEventHandler.sendText()
  needsSpaceBefore ← SmartAutoSpace                   eligible ← SmartAutoSpace
    .needsLeadingSpace(prev, beforePrev)  [A]           .isSwallowEligible(flag, stamp,
  commitText(word + trailing space)                       actualPrevChar, actualPos)  [B]
  markAutoSpacePending(preCommitPos + len)            if closer && eligible:
         │                                              deleteSurroundingText(1, 0)
         ▼                                              sentence-ender? re-add " " and
PredictionContextTracker                                re-stamp AFTER commit (chaining)
  lastSpaceWasAutoInserted + stamp        ◄───────── invalidated by: any other input,
  onCursorPositionChanged(newPos)                    backspace (incl. #110 undos),
    (≠ stamp → invalidate)                           cursor move, field switch (clearAll)
```

## Feature A — Leading-Space Suppression

### Opener classification

```kotlin
// SmartAutoSpace.kt:26
private val UNAMBIGUOUS_OPENERS = setOf('(', '[', '{', '“', '‘', '¿', '¡')
```

```kotlin
// SmartAutoSpace.kt:58
fun isOpeningPunctuation(prevChar: Char, charBeforePrev: Char?): Boolean {
    if (prevChar in UNAMBIGUOUS_OPENERS) return true
    if (prevChar == '"' || prevChar == '\'') {
        return charBeforePrev == null ||
            charBeforePrev.isWhitespace() ||
            charBeforePrev in UNAMBIGUOUS_OPENERS
    }
    return false
}
```

Straight quotes are disambiguated by the char BEFORE the quote: start-of-field / whitespace / another opener → opening quote (suppress the space); letter, digit, or closer → possessive or closing quote (keep the space: `kids'` + swipe → `kids' toys`).

```kotlin
// SmartAutoSpace.kt:74
fun needsLeadingSpace(prevChar: Char, charBeforePrev: Char?): Boolean =
    !prevChar.isWhitespace() && !isOpeningPunctuation(prevChar, charBeforePrev)
```

### Call sites

The commit path reads TWO chars before the cursor (abridged; the current code has further branches around it):

```kotlin
// SuggestionHandler.kt:2354-2390
val needsSpaceBefore = if (!isSwipeAutoInsert && !config.auto_space_before_suggestion) {
    false  // User disabled leading space before tapped suggestions
} else if (syncSuppressedField) {
    // #151: never inject a leading space into URL/email/etc. fields —
    // after replacing "exa" in "https://exa" the previous char is '/',
    // and " example" would corrupt the URL.
    false
} else {
    try {
        // SAS-1: read TWO chars — straight quotes " and ' are opener vs
        // possessive/closing depending on the char before them
        val textBefore = inputConnection.getTextBeforeCursor(2, 0)
        if (textBefore != null && textBefore.isNotEmpty()) {
            val prevChar = textBefore.last()
            val charBeforePrev =
                if (textBefore.length >= 2) textBefore[textBefore.length - 2] else null
            // SAS-1: no leading auto-space after opening punctuation
            // ( [ { " ' “ ‘ ¿ ¡ — `("` + swipe "word" → `(word`, not `( word`
            SmartAutoSpace.needsLeadingSpace(prevChar, charBeforePrev)
        } else {
            false
        }
    } catch (e: Exception) {
        // If getTextBeforeCursor fails, assume we don't need space before
        false
    }
}
```

The `#151` `syncSuppressedField` URL-bar branch (`SuggestionHandler.kt:2368`) is untouched by SAS-1 and short-circuits before `SmartAutoSpace` is consulted.

## Feature B — Position-Stamped Space Swallowing

### State (PredictionContextTracker)

```kotlin
// PredictionContextTracker.kt:168
var lastSpaceWasAutoInserted: Boolean = false
```

```kotlin
// PredictionContextTracker.kt:177
var autoSpaceStampedPosition: Int = -1
    private set
```

```kotlin
// PredictionContextTracker.kt:225 (abridged: the transit position is described under Feature C)
fun markAutoSpacePending(expectedCursorPosition: Int, transitPosition: Int = -1) {
    lastSpaceWasAutoInserted = true
    autoSpaceStampedPosition = expectedCursorPosition
}
```

```kotlin
// PredictionContextTracker.kt:236
fun invalidateAutoSpacePending() {
    lastSpaceWasAutoInserted = false
    autoSpaceStampedPosition = -1
}
```

Absolute selection endpoints are read from one `ExtractedText` snapshot. Positions
are UTF-16 offsets, including `startOffset`; an unreadable editor returns null.

```kotlin
fun currentCursorPosition(ic: InputConnection?): Int {
    return currentSelection(ic)?.first ?: -1
}

/** Absolute UTF-16 selection endpoints, or null when the editor cannot report them. */
fun currentSelection(ic: InputConnection?): Pair<Int, Int>? {
    if (ic == null) return null
    return try {
        val extracted = ic.getExtractedText(
            android.view.inputmethod.ExtractedTextRequest(), 0
        ) ?: return null
        if (extracted.selectionStart < 0 || extracted.selectionEnd < 0 || extracted.startOffset < 0) null
        else (extracted.startOffset + extracted.selectionStart) to
            (extracted.startOffset + extracted.selectionEnd)
    } catch (e: Exception) {
        null
    }
}
```

### Stamp capture at commit

The commit path captures the pre-commit position and stamp `preCommit + textToInsert.length` when (and only when) a trailing space was actually added; a re-commit without a fresh trailing space invalidates any stale stamp:

```kotlin
// SuggestionHandler.kt:2462-2520 (abridged)
val preCommitCursorPos = if (addedTrailingSpace) {
    PredictionContextTracker.currentCursorPosition(inputConnection)
} else {
    -1
}

Log.d(TAG, "Committing text: '$textToInsert' (length=${textToInsert.length})")
inputConnection.commitText(textToInsert, 1)

if (addedTrailingSpace) {
    contextTracker.markAutoSpacePending(
        if (preCommitCursorPos >= 0) preCommitCursorPos + textToInsert.length else -1
    )
} else {
    // SAS-1: a re-commit without a fresh trailing space makes any
    // previously pending auto-space stale — invalidate it
    contextTracker.invalidateAutoSpacePending()
}
```

### Verify-at-use eligibility

```kotlin
// SmartAutoSpace.kt:176
fun isSwallowEligible(
    autoSpacePending: Boolean,
    stampedPosition: Int,
    actualPrevChar: Char?,
    actualPosition: Int
): Boolean {
    if (!autoSpacePending) return false
    if (actualPrevChar != ' ') return false
    // Position stamp check — only enforced when both sides are known
    return stampedPosition < 0 || actualPosition < 0 || actualPosition == stampedPosition
}
```

Only a plain `' '` qualifies (tabs/newlines are never eaten). When either position is unknown (`-1`, editors without ExtractedText), eligibility degrades to the legacy v1.2.7 flag-plus-space check rather than breaking those editors.

The caller additionally checks both selection endpoints. A selected range starting
at the old stamp cannot consume the space before that range. When extraction is
unavailable, the existing selected-text fallback remains; this is not the strict
ownership/readback used by explicit suffix commands.

### Swallow execution (KeyEventHandler.sendText)

```kotlin
// KeyEventHandler.sendText
val smartPuncEnabled = Config.globalConfig().smart_punctuation
val isPunctChar = isSmartPunctuationChar(char)
val isQuote = isQuoteChar(char)

if (smartPuncEnabled && (isPunctChar || isQuote)) {
    val textBefore = conn.getTextBeforeCursor(500, 0)  // Get enough context for quote counting
    val selection = PredictionContextTracker.currentSelection(conn)
    val collapsedSelection = if (selection != null) selection.first == selection.second
        else try { conn.getSelectedText(0).isNullOrEmpty() } catch (_: Exception) { false }
    val eligible = collapsedSelection && SmartAutoSpace.isSwallowEligible(
        autoSpacePending = recv.wasLastSpaceAutoInserted(),
        stampedPosition = recv.getAutoSpaceStampedPosition(),
        actualPrevChar = textBefore?.lastOrNull(),
        actualPosition = selection?.first ?: -1
    )

    if (isPunctChar && eligible) {
        // Closing punctuation: swallow the automatic space to attach to the word
        conn.deleteSurroundingText(1, 0)
        // v1.2.8: For sentence-ending punctuation, add space after so autocap triggers
        // "hello " + "." → "hello. " (enables getCursorCapsMode to detect sentence end)
        if (isSentenceEndingPunctuation(char)) {
            textToCommit = "$char "
            // SAS-1: re-mark the re-added space as auto-inserted (with a
            // fresh position stamp) AFTER the commit below — chaining.
            reMarkAutoSpaceAfterCommit = true
        }
    } else if (isQuote && eligible) {
        // Straight double quote: parity disambiguation — an odd count of
        // prior " means an unmatched opener, so this one is CLOSING.
        // (Apostrophes are handled by isSmartPunctuationChar above.)
        if (isClosingQuote(char, textBefore)) {
            // Closing quote: delete space to attach to word
            conn.deleteSurroundingText(1, 0)
        }
        // Opening quote: keep the space (do nothing)
    }
}
```

### Chaining (fix for the v1.2.7 clobber)

In v1.2.7-v1.4.x, the sentence-ending re-added space set the flag *before* the unconditional clear at the end of the punctuation branch, so it never survived and `word.` → `)` produced `word. )`. SAS-1 re-marks AFTER the commit with a fresh stamp:

```kotlin
// KeyEventHandler.kt, sendText (abridged; re-mark at :798)
// SAS-1: capture the pre-commit cursor position for the chaining stamp
// (after the swallow deletion above, right before the commit)
val preCommitPos =
    if (reMarkAutoSpaceAfterCommit) PredictionContextTracker.currentCursorPosition(conn)
    else -1
conn.commitText(textToCommit, 1)
if (reMarkAutoSpaceAfterCommit) {
    // SAS-1: fixes the v1.2.7 clobber where the chain flag was set BEFORE the
    // unconditional clear above and thus never survived — mark AFTER commit.
    recv.markAutoSpacePending(
        if (preCommitPos >= 0) preCommitPos + textToCommit.length else -1
    )
}
```

Result: `word` → `.` → `word. ` → `)` → `word.)` — one automatic-space deletion per closer.

### Invalidation matrix

| Trigger | Site |
|---------|------|
| Any other single-char input (cleared AFTER the swallow check) | `KeyEventHandler.kt:752` |
| Multi-char input (macros, emoji strings) | `KeyEventHandler.kt:757` |
| Backspace (plain) | `KeyEventHandler.kt:283` |
| Backspace undo of swiped word (#110) | `KeyEventHandler.kt:1034` |
| Backspace undo of autocorrect (#110) | `KeyEventHandler.kt:1080` |
| Cursor movement away from the stamp | `InputCoordinator.kt:411` → `PredictionContextTracker.onCursorPositionChanged` (`:250`) |
| Re-commit without a fresh trailing space | `SuggestionHandler.kt:2519` |
| Field switch | `PredictionContextTracker.clearAll()` (`:642`) |

The cursor-movement hook keeps the state alive when the commit's OWN selection callback reports exactly the stamped position:

```kotlin
// PredictionContextTracker.kt:250 (abridged: the current method also consumes the transit position)
fun onCursorPositionChanged(newPosition: Int) {
    if (lastSpaceWasAutoInserted &&
        autoSpaceStampedPosition >= 0 &&
        newPosition != autoSpaceStampedPosition
    ) {
        invalidateAutoSpacePending()
    }
}
```

## Feature C — A Space Before Opening Punctuation (2026-11-07)

Setting **Space before opening punctuation** (`space_before_opening_punctuation`, default on,
under Smart Punctuation). An opening mark typed straight after a word the keyboard committed
(a swipe or a chosen suggestion) gets a space before it; closing marks still attach (Feature B).

- **Where it fires.** Only at a *word-end stamp* (`PredictionContextTracker.wordEndStamp`): set by
  `SuggestionHandler` when a word is committed without a trailing space because the automatic
  space is off, and by `KeyEventHandler.sendText` after a closing mark attached to such a word
  (`hello ` + `,` → `hello,`, stamped after the comma; not after `.` `!` `?`, which re-add the
  automatic space). Verified at use against the editor's cursor; any other keystroke clears it.
  Typing `f(x)`, `user@mail` or `US$5` letter by letter never has a stamp, so it is unchanged.
  An editor that dropped the automatic space (#151 TSR) owes the space to an opener as well.
- **Openers** (`SmartAutoSpace.isSpacedOpener`): `( [ { “ ‘ ¿ ¡ $ € £ ¥ @ #`, a straight `"` that
  opens (even count before it), and a `'` whose `apostropheRole` is OPENING.
- **The apostrophe** (`SmartAutoSpace.apostropheRole`): after the automatic space (or at a word
  end) a `'` CLOSES when a single quote is still open (`said 'hello` + `'` → `said 'hello'`), is
  the plural POSSESSIVE after a word ending in s (`kids` + `'` → `kids'`), and otherwise OPENS a
  quote, keeping or getting its space (`said` + `'` → `said '`). A letter TAPPED right after a
  spaced `'` (the opening-apostrophe stamp) pulls it back onto the word: `John '` + `s` →
  `John's`; a swiped word there stays quoted. With the setting off, `'` after the automatic space
  always attaches, as before.
- Tests: `SmartAutoSpaceLogicTest` (pure: pairing, roles, the stamp rule) and
  `OpeningPunctuationSpacingTest` (mock, the real `sendText`: comma then opener, the automatic
  space off, both quote kinds closing, possessives, letter-by-letter typing, the setting off, and
  the ellipsis chain `wait` + `...` → `wait... `). The instrumented `SmartAutoSpaceTest` pins
  Features A/B with this setting off.

### The sentence-end chain on a real editor (fixed 2026-11-09)

A `.` `!` `?` that swallows the automatic space deletes it and then commits `. `, two editor
writes. The editor reports a selection callback for EACH, after `sendText` has already re-stamped
the new space; the first callback (the cursor after the deletion) read as a cursor move and
dropped the stamp, so on a Saga in Chrome `wait` + `...` gave `Wait. ..` (`?!` takes the same
path; pinned in the mock test, not run on the phone) — the maintainer's half-remembered "space
after a period" bug. The re-stamp now records
that intermediate position as a TRANSIT (`PredictionContextTracker.markAutoSpacePending(stamp,
transitPosition)`, via `IReceiver.markAutoSpacePendingAfterTransit`): its one callback is the
keyboard's own and is consumed; any other position still invalidates. Pinned with the real
tracker and late callbacks in `OpeningPunctuationSpacingTest.anEllipsisChainsWhenTheEditorReportsEveryStep`
and `aRealCursorMoveStillEndsTheChain`; device PASS after the fix in `memory/todo.md` item 36.

A swipe that starts while a typed word is tracked commits a separating space first (`i` + swipe
`think` → `i think `). That space is now verified at use (`SuggestionHandler`): in an ordinary
editor whose text before the cursor no longer ends in a word character it is skipped and the gone
word is not learned. An app-side select-all + delete collapses the selection to its START, which
`onUpdateSelection` never syncs, so a swipe into the emptied field began with a space (`" Kids "`,
Saga 2026-11-09). Terminal and remote fields keep the old rule. Pinned in
`LearningFunnelBookkeepingTest.aSwipeAfterTheTypedWordWasDeletedAppSideGetsNoSeparator`.

## Key Code Patterns

### Closer set

```kotlin
// SmartAutoSpace.kt:44-45
private val CLOSING_PUNCTUATION =
    setOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '”', '’', '…', '\'', '।', '॥')
```

```kotlin
// KeyEventHandler.kt:826
private fun isSmartPunctuationChar(c: Char): Boolean = SmartAutoSpace.isClosingPunctuation(c)
```

Straight double quote `"` is deliberately absent from the closer set — it is parity-resolved. Straight apostrophe `'` IS a closer: mid-word contractions (don't) never reach the swallow path because the char before the cursor there is a letter, not the pending auto-space, so an apostrophe typed right after an auto-space reads as possessive/closing (`kids ` + `'` → `kids'`).

### Quote detection

```kotlin
// KeyEventHandler.kt:847
private fun isClosingQuote(quote: Char, textBefore: CharSequence?): Boolean {
    if (quote != '"') return false
    if (textBefore.isNullOrEmpty()) return false

    // Count occurrences of this quote type in the text before cursor
    val quoteCount = textBefore.count { it == quote }

    // Odd count means there's an unmatched opening quote → this is closing
    // Even count (including 0) means no unmatched quote → this is opening
    return quoteCount % 2 == 1
}
```

```kotlin
// KeyEventHandler.kt:862
private fun isQuoteChar(c: Char): Boolean = c == '"'
```

(The pre-v1.5.0 `isLikelyApostrophe` helper is gone — `'` moved into the closer set, and curly quotes are unambiguous.)

### Sentence-ending punctuation

```kotlin
// KeyEventHandler.kt:829
private fun isSentenceEndingPunctuation(c: Char): Boolean {
    return when (c) {
        '.', '!', '?' -> true
        else -> false
    }
}
```

### Double-space to period

```kotlin
// KeyEventHandler.kt:621
if (config.double_space_to_period && !isKeyRepeat &&
    text.length == 1 && text[0] == ' ' && lastTypedChar == ' ' &&
    (currentTime - lastTypedTimestamp) < doubleSpaceThresholdMs) {
    // Only trigger if the character before the first space was alphanumeric
    // This prevents ". ." or ", ." sequences
    val textBefore = conn.getTextBeforeCursor(2, 0)
    val charBeforeSpace = textBefore?.getOrNull(0)
    if (charBeforeSpace != null && charBeforeSpace.isLetterOrDigit()) {
        // Delete the previous space and insert ". "
        conn.deleteSurroundingText(1, 0)
        textToCommit = ". "
        // Reset tracking to prevent triple-space weirdness
        lastTypedChar = '.'
    }
}
```

## IReceiver Interface

```kotlin
// KeyEventHandler.kt:2212-2217 (interface defaults; `markAutoSpacePendingAfterTransit` follows at :2220)
// v1.2.7: Smart punctuation - track if last space was auto-inserted
fun wasLastSpaceAutoInserted(): Boolean = false
fun setLastSpaceAutoInserted(value: Boolean) {}
// SAS-1: position-stamped auto-space pending state (see
// PredictionContextTracker.markAutoSpacePending / SmartAutoSpace)
fun getAutoSpaceStampedPosition(): Int = -1
fun markAutoSpacePending(expectedCursorPosition: Int) {}
```

### Bridge Implementation

```kotlin
// wiring/KeyEventReceiverBridge.kt:254-276
override fun wasLastSpaceAutoInserted(): Boolean {
    return contextTracker?.lastSpaceWasAutoInserted ?: false
}

override fun setLastSpaceAutoInserted(value: Boolean) {
    if (value) {
        contextTracker?.lastSpaceWasAutoInserted = true
    } else {
        // SAS-1: clearing the flag also drops the stale position stamp
        contextTracker?.invalidateAutoSpacePending()
    }
}

// SAS-1: position-stamped auto-space pending state
override fun getAutoSpaceStampedPosition(): Int {
    return contextTracker?.autoSpaceStampedPosition ?: -1
}

override fun markAutoSpacePending(expectedCursorPosition: Int) {
    contextTracker?.markAutoSpacePending(expectedCursorPosition)
}
```

## Configuration

| Setting | Config Key | Default | Source |
|---------|------------|---------|--------|
| Smart Punctuation | `smart_punctuation` | `true` | `Config.kt:1613` (default `Config.kt:140`) |
| Space before opening punctuation | `space_before_opening_punctuation` | `true` | `Defaults.SPACE_BEFORE_OPENING_PUNCTUATION` (Feature C) |
| Auto-space before suggestion | `auto_space_before_suggestion` | `true` | `Config.kt:1647` (default `Config.kt:544`) |
| Auto-space after suggestion | `auto_space_after_suggestion` | `true` | `Config.kt:1646` (default `Config.kt:543`) |
| Double Space Period | `double_space_to_period` | `true` | `Config.kt:1611` (default `Config.kt:152`) |
| Double Space Threshold | `double_space_threshold` | `500` ms | `Config.kt:1612` (default `Config.kt:153`) |

SAS-1 introduced no new preference keys; `space_before_opening_punctuation` came with Feature C.

## Test Coverage

| Suite | File | Cases |
|-------|------|-------|
| Pure JVM (`runPureTests`) | `src/test/kotlin/tribixbite/cleverkeys/SmartAutoSpaceLogicTest.kt` | 25 |
| Mock JVM | `src/test/kotlin/tribixbite/cleverkeys/OpeningPunctuationSpacingTest.kt` | 11 |
| Instrumented | `src/androidTest/kotlin/tribixbite/cleverkeys/SmartAutoSpaceTest.kt` | 75 |

The pure suite covers the opener/closer classification tables and every `isSwallowEligible` branch (no-flag, non-space prev char, empty field, position match/mismatch, unknown-stamp and unknown-position degradation, tab/newline rejection). The instrumented suite drives the real `KeyEventHandler` key path with a `TestInputConnection` implementing `ExtractedText`: opener suppression for swipe and tap commits, all closer swallows (incl. `”` `’` `…` `'`), possessive-apostrophe keep, manual-space preservation, cursor-move/backspace/field-switch invalidation, punctuation chaining, plain-typing regression, and a #151 URL-bar control. The October 6 additions cover literal curly apostrophe attachment, manual-space preservation, and replacing selected text without removing the preceding space. The selected-range regression failed before the fix and passed afterward. Current full-suite evidence is in the [testing strategy](https://github.com/tribixbite/CleverKeys/blob/main/docs/specs/testing-strategy.md); the older 1,371-test July result is historical.

## Related Specifications

- [Autocorrect Spec](autocorrect-spec.md) - Spelling correction
- [Swipe Typing Spec](swipe-typing-spec.md) - Gesture input
- [User Dictionary Spec](user-dictionary-spec.md) - Case preservation

## Version History

| Version | Change |
|---------|--------|
| v2.0.0 | Feature C: space before opening punctuation at a committed word's end (setting, default on); `'` opens / closes / possessive by context |
| v1.5.0 | SAS-1: shared `SmartAutoSpace` pure logic; leading-space suppression after opening punctuation; position-stamped verify-at-use swallow eligibility; closer set extended with `”` `’` `…` `'`; chaining clobber fixed |
| v1.2.8 | Auto-space after sentence-ending punctuation for autocap integration |
| v1.2.7 | Added auto-inserted space tracking for manual space preservation |
| v1.2.0 | Added quote handling (opening vs closing detection) |
| v1.1.0 | Initial smart punctuation implementation |
