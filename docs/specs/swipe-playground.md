# Swipe Playground (Swipe Debug Log)

## Feature Overview
**Feature Name**: Swipe Playground and its recorded gesture sessions
**Priority**: P2 (developer and data-collection tool)
**Status**: Playground implemented 2026-09-03; recorded sessions implemented 2026-12-13
**Target Version**: develop (after 2.0.0)

### Summary
`SwipeDebugActivity` (Settings > Advanced > Swipe Debug Log) is the swipe-testing surface: while it
is visible the IME runs in debug mode, shows each word swipe's candidate ranking, and records word
traces (`PlaygroundTraceRecorder`, `SwipeMLDataStore` source `playground`). Since 2026-12-13 an
**Activity** dropdown starts **recorded sessions**: guided prompts, one gesture each, with every
press of the session traced (taps, holds and flicks as well as word swipes) and exported as one
JSON file.

### Motivation
F2 (`docs/plans/2026-12-12-f2-north-subkey-plan.md`) needs real recordings of north / north-east
flicks, short word swipes, taps and holds to set the short/long boundary (`short_gesture_max_distance`)
and the short-swipe minimum. The plan's §D.4 protocol needed a verbose local build, adb and logcat;
a recorded session needs neither, and keeps the raw path of every press, which logcat never did.

## Requirements

### Functional Requirements
1. **FR-1**: An Activity dropdown lists `Free play` (default, the playground as before) and
   `Short/long swipe collisions`. Activities are `SessionActivity` entries; a new one is an entry
   plus its prompt builder.
2. **FR-2**: Choosing a recorded activity starts a session at once: one prompt at a time, block and
   progress (`Block N · 12 / 209`), Undo last, Skip, Abandon. Leaving it through the dropdown asks
   as Abandon does.
3. **FR-3**: The collision activity is F2 §D.4: blocks N (north flicks, 12 targets x 5), NE (north-east
   flicks, up to 7 targets x 5), W (`see by aw hi no we as it` x 8), T (40 taps in sentence order),
   H (10 holds that open the subkey popover). N, NE, W and H are shuffled with a recorded seed; T
   keeps sentence order. A wrong result is not retried.
4. **FR-4**: N/NE prompts come from the layout the keyboard shows (`CleverKeysService.currentLayoutOrNull`,
   read by `LayoutDescriptions`): up to 4 letter keys per row with a TEXT north subkey on the top 3
   such rows, spread evenly along the row; for NE, up to 4 on the top row plus up to 3 spread over
   the rows below. A slot the user remapped (custom short swipe) gets no prompt. Words and tap
   letters the layout cannot type are dropped. When the keyboard is not running the plan's lists
   are used (`2 5 8 0 @ & + ( _ " : /`, `% | ] {`) with no key named, and the screen says so.
5. **FR-5**: Every press of a session is traced (below), whatever the keyboard made of it.
6. **FR-6**: The session ends with a per-block summary (recorded, skipped, matched and its share of
   the recorded, median release distance in dp) and Export file / Copy JSON / Done. An abandoned
   session shows the same screen with what was recorded so far. Done asks first if neither export
   nor copy happened.

### Non-Functional Requirements
1. **NFR-1**: Outside a recorded window the hot path is unchanged: one `gestureTraceActive()` call per
   touch-down (debug mode off answers on its first test) and one null check per MOVE and per release.
2. **NFR-2**: Privacy (I-1, I-8): traces are made only while debug mode is on (the screen is visible:
   `onStart`/`onStop`) AND the bound editor is CleverKeys' own field, AND that field is neither a
   password field nor one that asks for no personalized learning (2026-12-24: CleverKeys' own
   settings can be edited beside this screen in split screen), checked at touch-down and again
   at release (`GestureTraceFence`; the swipe results and the debug log follow the same rule); the broadcast is package-scoped and received through `PrivateReceivers`. Nothing is
   persisted except the export the user asks for. Free play receives the traces and keeps none.
3. **NFR-3**: A recording fault never affects typing: the release runs first, the trace is handed over
   in `finally`, and `finishTrace` swallows its own exceptions.

## Technical Design

### Architecture
```
Keyboard2View.onTouch ──> Pointers.onTouchDown ── gestureTraceActive()? ──> Pointer.trace = GestureTrace
                          Pointers.onTouchMove / onTouchMoveHistorical ──> trace.addPoint(x, y, eventTime)
                          Pointers.onTouchUp ──> releasePointer(...)  (branches note outcome/route/emitted)
                                             └─ finally: finishTrace ──> handler.onGestureTraced(trace)
Keyboard2View.onGestureTraced ── + density, height %, orientation, layout ──> GestureTraceJson
    ──> GestureTraceChannel broadcast (package-scoped)
SwipeDebugActivity ──> GestureSession.record(gesture, field text, decoded word) ──> GestureSessionExport
```

### Component Breakdown
1. **`ml/gesture/GestureTrace.kt`**: one press: samples (x, y, ms since down), key, geometry,
   thresholds, release and classification. `GestureOutcome`: `tap`, `short_swipe`,
   `custom_short_swipe`, `popover`, `word_swipe`, `trackpoint`, `selection_delete`, `slider`,
   `ignored`, `cancelled`.
2. **`Pointers`**: allocates the trace at touch-down, appends every MOVE and historical sample and the
   UP point, and marks the deciding branch: `word_swipe` with route `latched_mid_move`, `classifier`,
   `shape`, `empty_sector` or `return_trip`; `short_swipe` (route `subkey`) with the emitted subkey;
   `custom_short_swipe`; `popover`; and the modes. A release no branch claims is a `tap` of the
   key's value. Direction, sector, word candidacy, the classifier verdict and, for word candidates,
   bend / overshoot / containment are recorded where the release computes them.
3. **`Keyboard2View`**: `gestureTraceActive`, `touchEventTimeMs` (the MotionEvent clock, historical
   samples included), `onGestureTraced` (adds the view context, re-checks the window, broadcasts).
4. **`CleverKeysService`**: `isGestureTraceRecording()`, `keyboardHeightPercentForTrace()`,
   `currentLayoutOrNull()`.
5. **`ml/gesture/GestureSession.kt`**: `SessionActivity`, `PromptBlock`, `Expectation`, `SessionPrompt`,
   `CollisionPrompts` (prompt building), `GestureSession` (cursor, record, skip, undo, abandon,
   summary), `RecordedGesture`.
6. **`ml/gesture/GestureSessionExport.kt`**: the export file and the summary text.
7. **`SwipeDebugActivity`**: dropdown, panels, settling and export. A press is recorded once the
   field shows its result: 300 ms after a tap/flick/hold; for a word swipe, 150 ms after the
   playground's decode result (or 2.5 s without one). The field is cleared after each prompt. A
   second press before that is stored as `extra_gestures` of the same prompt. The session survives
   rotation (process-scoped holder); a press pending during the rotation is dropped. Leaving the
   screen frees a session that was exported or copied, or holds no result yet; unsaved results are
   kept for the next visit. A decode that finds no word is announced too (`announceEmptyDecode`,
   an empty committed word) and answers its press.

## Recorded sessions

The contract of a session's results: the match rule and the two JSON schemas. The field names are
pinned by `GestureTraceJsonTest` and `GestureSessionExportTest`; a rename changes them and this
section together.

### Match rule
A prompt is `matched` when the classification is the one asked (`outcome_matched`: subkey =
`short_swipe` or `custom_short_swipe`, word = `word_swipe`, tap = `tap`, hold = `popover`) AND the text
is: subkeys exactly, words and letters case-insensitively, after trimming the field. A hold matches
on the popover opening, whatever the release chose.

### Gesture JSON (`GestureTraceJson`, `v` = 1)
- `key`: `label`, `subkeys` {`c`,`n`,`ne`,`e`,`se`,`s`,`sw`,`w`,`nw`: text or key name, occupied only},
  `width_px`, `height_px`, `diagonal_px`, `diagonal_dp`, `bounds` {`left`,`top`,`right`,`bottom`}.
- `down`: `x`, `y`, `t_uptime_ms`.
- `points`: `[[x, y, t_ms_since_down], ...]` from touch-down to release, px rounded to 0.1.
- `release`: `x`, `y`, `dx`, `dy`, `dist_px`, `dist_dp`, `dist_key_heights`, `angle_deg` (0 = north,
  clockwise), `path_px`, `farthest_px`, `duration_ms`.
- `thresholds`: `short_min_pct`, `short_max_pct`, `short_min_px`, `short_max_px`, `short_min_dp`,
  `short_max_dp`, `swipe_min_distance_pct`, `longpress_timeout_ms`, `hold_stillness_px`,
  `tap_duration_threshold_ms`, `short_gestures_enabled`, `short_swipes_only`, `swipe_typing_enabled`,
  `subkey_popover_enabled` (the pointer's captured snapshot, converted against the touched key).
- `classification`: `outcome`, `route`?, `emitted`?, `direction16`?, `sector`?, `word_candidate`?,
  `classifier`?, `classifier_effective`?, `bend`?, `overshoot`?, `inside_share`?, `left_start_key`,
  `long_press_fired`, `popover_opened`.
- `context`: `density_dpi`, `keyboard_height_pct`, `orientation`, `layout`?, `view_width_px`,
  `view_height_px`.

### Session export (`GestureSessionExport`, schema `cleverkeys.gesture_session` v1)
- `schema`, `schema_version`, `activity`.
- `app`: `version_name`, `version_code`, `application_id`, `build_type`, `local_build`, `apk_sha256`
  (SHA-256 of the installed APK; no git SHA is compiled into the app).
- `device`: `manufacturer`, `model`, `device`, `android_release`, `sdk_int`.
- `session`: `seed`, `status` (`completed` / `abandoned` / `in_progress`), `started_at` (ISO UTC),
  `started_at_ms`, `finished_at`?, `finished_at_ms`?, `prompt_source` (`layout` / `fallback`),
  `layout`?, `prompt_count`, `gesture_schema_version`.
- `summary[]`: `block`, `prompts`, `recorded`, `skipped`, `matched`, `matched_pct`?, `median_dist_dp`?.
- `prompts[]`: `index`, `block`, `expected`, `target`, `key`?, `direction`?, `context`?, `status`
  (`recorded` / `skipped` / `pending`), and when recorded: `at_ms`, `committed_text`,
  `decoded_word`?, `outcome`, `outcome_matched`, `matched`, `gesture` (the gesture JSON),
  `extra_gestures`?.

Export file: `getExternalFilesDir/swipe_ml_export/gesture_session_<activity>_<stamp>.json`, shared
through the FileProvider like the trace export. Copy JSON is refused above 250,000 characters (one
binder transaction); Export file is then the way.

## Testing Strategy
- `GestureSessionTest` (pure): prompt counts and order, layout-derived targets, word/tap filtering,
  seed determinism, skip / undo / abandon, match rule, summary arithmetic.
- `GestureTraceJsonTest` (pure): every gesture field, sample de-duplication, compass angles.
- `GestureSessionExportTest` (pure): header, prompt states, NaN-free summary.
- `LayoutDescriptionsTest` (mock): slots 7 / 2, letter keys only, text slots only, remapped slots.
- `PointersGestureTraceTest` (mock): a traced release types the same as an untraced one and reports
  its outcome (subkey, tap, word, cancel).
- On a phone (maintainer): run the session on the test phones, export, check the file.

## Open Questions
1. Block T asks for single letters with their sentence word shown; D.4's "typed as part of a
   sentence" rhythm is only approximated, since the field is cleared after each prompt.
2. A tap / flick / hold is recorded 300 ms after its release; a deliberate second press inside that
   window lands in `extra_gestures`.

---

**Created**: 2026-12-13
**Last Updated**: 2026-12-13
