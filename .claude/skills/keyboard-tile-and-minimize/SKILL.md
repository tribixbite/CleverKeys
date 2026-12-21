---
name: keyboard-tile-and-minimize
description: "Use for the CleverKeys Quick Settings tile, showing or summoning the keyboard, minimizing to a bar or floating button, hide_keyboard, or the SYSTEM_ALERT_WINDOW overlay question."
---

# Quick Settings Tile and Minimize Skill

Use this skill for the Quick Settings tile, "show / summon the keyboard", minimize to a bar or
floating button (FAB), `hide_keyboard`, the overlay permission question (`SYSTEM_ALERT_WINDOW`),
gh #175 part 1 and roadmap 4.3. As built at HEAD, 2026-10-23. The full behaviour, device
evidence and the overlay research are in `docs/specs/keyboard-minimize.md`; this is the
working summary. (`docs/specs/quick-settings-tile.md` is a short summary rewritten 2026-10-23;
before that it still said "the tile opens the input-method picker".)

## Minimize (gh #175 part 1; `01b6212d`, `17db49da`)

- Commands (Events category, assignable to any short swipe, popover slot or layout key):
  `minimize_bar` → `Event.MINIMIZE_BAR`, `minimize_fab` → `Event.MINIMIZE_FAB`,
  `hide_keyboard` → `Event.HIDE_KEYBOARD`. `KeyboardReceiver.handle_event_key` routes the first
  two to `CleverKeysService.minimizeKeyboard(style)` and the third to `hideKeyboardByUser()`
  (= `noteUserDismiss()` + `requestHideSelf(0)`; a hide, not a minimized state).
- `minimize/KeyboardMinimizer<V>` (pure, generic over the view type): `resolve(requested)` wraps
  EVERY `setInputView`, remembers the newest full view and returns the minimized view while
  minimized; `minimize(style, prepare)` is ignored until a full view has been shown; `expand()`;
  `reset()` = `expand()`, called from `onFinishInputView`. (`lastStyle`, the tile's old minimize
  target, was removed on 2026-11-11 with the tile's minimize.)
- `minimize/MinimizedKeyboardView`: BAR = 30 dp full-width strip (the app is resized above it);
  FAB = 52 dp round button at the end side, 12 dp from the edges (the app gets the whole screen,
  touches outside the button pass through). Drawn straight from `Theme` colours, nothing
  allocated per frame; pads itself for the navigation bar; `touchableArea()` in window
  coordinates; TalkBack label `short_swipe_show_keyboard`.
- Insets: `MinimizedInsets.plan(style, attached, windowHeight)` (pure) — FAB only:
  `contentTopInsets` = `visibleTopInsets` = window height and `touchableInsets =
  TOUCHABLE_INSETS_REGION` with the button's rectangle; BAR and the full keyboard keep the
  platform defaults. Applied in `CleverKeysService.onComputeInsets`.
- Side: `FabSide.isRtl(context)` → `FabSidePolicy.isRtl` (pure): left when the IME service's
  configuration is RTL, OR the system locale is (`Resources.getSystem()`), OR CleverKeys' per-app
  locale is (API 33+), read lazily in that order. Three sources because neither the view's
  resolved direction nor the service configuration followed an Arabic system locale (no `ar`
  translation) or a Persian per-app locale on the Saga (2026-10-07).

## Quick Settings tile (`f47d5f3f`, `4f70eb7e`, 2026-10-20; show/hide since 2026-11-11)

- `KeyboardTileService` (manifest: `BIND_QUICK_SETTINGS_TILE`, exported, API 24+; the subtitle
  needs API 29). A tap computes `KeyboardTileDecision.actionFor(isCurrentIme,
  service?.tileSnapshot())` (pure) → `KeyboardTileAction`. Maintainer rule (2026-11-11): "show
  kb not open kb picker… if already shown then hide". The picker is ONLY for another keyboard
  selected; never re-add it as a fallback, and the tile no longer minimizes or restores.

  | CleverKeys selected? | window | action | subtitle |
  |---|---|---|---|
  | no, or service not running | any | `PICK_KEYBOARD` (`showInputMethodPicker`) | Switch keyboard |
  | yes | visible, full or minimized | `HIDE` → `hideFromTile()` → `hideKeyboardByUser()` | Toggle |
  | yes | hidden ≤ 10 s (`RECENT_HIDE_MS`), not by the user, over an editor, same app / unbound / SystemUI (`wasShownBeforeTheShade`) | `HIDE` → stays hidden, `markHiddenByUser()` so the next tap shows | Toggle |
  | yes | otherwise | `SHOW` → `showFromTile()` (deferred show, full) | Toggle |

- The tile keeps NO reference to the service between callbacks: it calls
  `CleverKeysService.getInstance()` (set in `onCreate`, cleared in `onDestroy`) each time.
  `tileStateFor` is a package-substring test on `DEFAULT_INPUT_METHOD` (weaker than
  `IMEStatusHelper.isDefaultIME`, on purpose). The tile re-reads itself 300 ms and 1 s after a
  tap and after `onStartListening` (`TILE_REFRESH_DELAYS_MS`).
- **Visible** = `onWindowShown`/`onWindowHidden` flag AND `isInputViewShown()`
  (`isTileWindowVisible`): on the Saga's home screen the platform reported
  `mIsInputViewShown=true` with `mDecorViewVisible=false`.
- **Real editor** (`EditorRef(packageName, fieldId, typeNull)`): any typed field, or a
  `TYPE_NULL` field (terminal, remote desktop) only when it is the field the keyboard was last
  shown over — Android 14 binds a `TYPE_NULL` fallback connection for windows without an editor
  (the launcher) and the EditorInfo cannot tell them apart. Since 2026-11-11 the deferred show
  is asked for with or without an editor (maintainer: show it anyway). A hide is the
  user's when Back was pressed while the keyboard showed (`onKeyDown`), `hide_keyboard` ran or
  the tile hid it.
- **Deferred show** (`TileShowSession`, pure, driven on the service's main `Handler`):
  `request(packageName, now)` arms a one-shot show; `tick(now, visible, editorReady)` runs at once
  and then every `RETRY_INTERVAL_MS` = 250 ms for `RETRY_WINDOW_MS` = 8 s, and `REQUEST_SHOW` sends
  `requestShowSelf(0)` (API 28+, `imm.showSoftInputFromInputMethod(token, 0)` below);
  `onWindowShown()` returns true once for the requested show (the service then `expand()`s).
  Cancelled by `onStartInput` for another package, any hardware key (`onUserInput`), a tile hide,
  `onDestroy`, and the deadline. The first show inside the window counts as the requested one
  (`requestShowSelf` carries no token).
- **The shade stays open** after a keyboard action: `startActivityAndCollapse` and `showDialog`
  take window focus from the app (its editor loses the keyboard), `StatusBarManager.collapsePanels`
  is hidden API behind `EXPAND_STATUS_BAR` and blocked for targetSdk 31+. The picker fallback
  (`ACTION_INPUT_METHOD_SETTINGS`) must use the `PendingIntent` overload on API 34+ — the
  `Intent` overload throws `UnsupportedOperationException` there.
- **Known limitation**: a web textarea in Chrome loses editor focus when the shade opens
  (Chrome hides its own IME, `ORIGIN_CLIENT_HIDE_SOFT_INPUT`); the deferred show lands and the
  system hides it ~0.3 s later (`HIDE_SAME_WINDOW_FOCUSED_WITHOUT_EDITOR`). Native editors,
  including Chrome's address bar, pass. Such fields need a tap after the shade closes.
- **Diagnostics**: verbose builds (`LOCAL_BUILD=true`) log every decision with its inputs, each
  retry and the window callbacks under `CleverKeys/Tile` (`adb logcat -s CleverKeys/Tile`).
  Device recipe: `cmd statusbar add-tile <component>` → `expand-settings` → `click-tile` →
  `collapse`; remove the tile afterwards (`sysui_qs_tiles` must be byte-identical — leave no trace).

## No overlay permission is needed to bring the keyboard back (2026-10-22, `be586c84`)

Question answered in `docs/specs/keyboard-minimize.md` "Overlay permission check" (AOSP source
via the LineageOS mirrors, Saga logs, a 2026-10-22 Saga run). The facts to carry:

- `requestShowSelf` → IMMS `showMySoftInput` checks only that the caller is the current IME
  (its token) and shows for the current client; `SYSTEM_ALERT_WINDOW` is checked only for
  alert-window types, never for `TYPE_INPUT_METHOD`.
- The expanded shade (`TYPE_NOTIFICATION_SHADE`, `FLAG_ALT_FOCUSABLE_IM`) never takes IME
  focus; the app stays `mCurClient`. The 2026-10-20 "the shade hides the keyboard" was Chrome's
  own hide; `requestShowSelf` sent under the open shade showed the keyboard in 7 ms. The retry
  loop exists for apps that hide their own keyboard, not for the shade.
- An overlay window (`TYPE_APPLICATION_OVERLAY`) sits BELOW the IME and the shade and cannot
  request a show for another app anyway. Hacker's Keyboard and Gboard request no overlay.
- Only something that stays on screen after the IME window is gone needs the permission: the
  roadmap **4.3 floating quick-action button** (`7e010989`; maintainer request 2026-10-22,
  docketed for a release after 2.0.0, not started). Its rule: OFF by default, ask for "Display
  over other apps" only when the user turns it on, no other feature may depend on it, and the
  setting turns itself off (and says why) if the permission is revoked.
- Therefore: do NOT add `SYSTEM_ALERT_WINDOW` to the manifest for the tile or the minimize
  button, and do not describe summon-after-hide as "needs the overlay permission" (older rows in
  `docs/audit/gh-issue-resolution.md` #175 and todo item 15 said so before this check).

## Keyboard kept up across a rotation (`af256e7d`, `e505d449`; 2026-11-19/20)

- `RotationShowGuard` (pure, `RotationShowGuardTest`) + the service's `_rotationGuard`,
  `_rotationShowTick`, `_rotationPane` / `reopenRotationPane`. Armed in `onConfigurationChanged`
  when the orientation changes with the window visible over an editor (`currentEditorRef()`);
  a non-user hide within `WINDOW_MS` (2 s) starts the tick, which calls `requestShowSelfCompat()`
  once the same app's editor is bound again. A user hide (`_tileShow.dismissedByUser`), a hardware
  key (`onKeyDown` → `onUserInput(HARDWARE_KEY)`), a submit (Enter to the app or the action key:
  `KeyEventHandler` / `KeyboardReceiver` → `onEditorSubmit` → `onUserInput(SUBMIT)`), input in
  another app or the TYPE_NULL fallback connection (unless the editor was TYPE_NULL, a terminal)
  never get a show. A soft-key touch (`onKeyboardTouched` → `onUserInput(KEY_TOUCH)`) does NOT
  disarm the show guard (typing while rotating still gets the keyboard back); it drops only the
  carried modifiers and the pane restore. S3 (`9426af0b`) had made every touch disarm; narrowed
  2026-11-25, `RotationShowGuardTest.typingWhileRotatingStillGetsTheKeyboardBack`.
- Two cases, told apart by `onStartInput(restarting = false)` after the rotation:
  - **Window recreated** (the Google app): the platform's `SHOW_RESTORE_IME_VISIBILITY` misses
    because CleverKeys' `RESET_NEW_CONFIGURATION` re-show comes 4 ms after the rotation
    (SwiftKey's 115 ms). Up to `MAX_RESTORES` = 2 requests.
  - **Window kept, the app hides the keyboard itself** (Discord, `HIDE_SOFT_INPUT_BY_INSETS_API`
    from the app's uid): its choice, so it stands, unless a content pane was open at the rotation
    (`paneOpen`). With a pane open, the keyboard was taller than the new screen at the moment of
    the rotation, and Discord hid it over its chat. In that case there is ONE request: Discord's
    wide layout (the Pixel at 360 dpi) leaves the chat and hides again, and that second hide stands.
- The open pane (`KeyboardReceiver.openPaneEvent()`) is closed by the new window's input start
  even when the system restores the keyboard; `reopenRotationPane` reopens it inside the window.
- Evidence and logs: `CleverKeys/Tile` lines `rotation: A -> B armed=`, `hidden N ms after it,
  restore=`, `requestShowSelf sent`, `loop done`; `dumpsys input_method` mImeTrackerService#History
  and mSoftInputShowHideHistory name who hid it. Reproduce another phone's case with `wm size` +
  `wm density` (then `reset`); Discord's layout follows dp width. Measure 10+ rotations per case
  with an old-build control: hide rates swung 0–9/10 between sessions. Stowing the pane during the
  rotation did NOT help (9/10 still hidden) — the IME learns of the rotation with the app.
- **Held modifiers across a rotation the app hides (2026-11-29).** `RotationModifierCarry`
  (pure, `RotationModifierCarryTest`; service `_rotationModifiers`) puts latched/locked Shift,
  Ctrl … back after each reset for the same field within `WINDOW_MS` (3 s). Chrome keeps its
  window and hides the keyboard at the rotation, so `_rotationGuard` leaves the hide alone and the
  user taps the field later (Pixel 8 Pro, r31: latch lost). Now `onWindowHidden` tells the carry
  (`_tileShow.dismissedByUser`): the first non-user hide inside the 3 s keeps it for
  `HIDDEN_WINDOW_MS` (60 s) until the next show; `onStartInputView` restores it, `onWindowShown`
  (`_viewEditor`) starts a fresh 3 s for that show's resets, or ends it over another field. User
  hide, a non-system hardware key (`onKeyDown`), another app's input or a touch end it; a
  configuration change while hidden leaves it alone. Wiring pinned by `RotationUserInputWiringTest`.
  Limit: Chrome's web fields share one `fieldId`, so another field on the same page counts as the
  same field.
- **Only the USER's modifiers rotate (2026-11-30, r37).** The carry takes
  `Keyboard2View.userHeldModifiers()` (`Pointers.userHeldModifiers`: `heldModifiers` minus
  auto-capitalisation's Shift, a FAKE unlocked Shift pointer). Caps lock and the Ctrl lock key
  (FAKE + LOCKED) and a Shift the user latched still rotate. Auto-capitalisation's Shift belongs to
  the caret it was computed for; the field's restart asks the editor again. Carried, it landed in
  the clipboard pane's restored search after every rotation (Saga .83, Note10+: `clip` + `x` typed
  `clipX`; logcat `modifiers=true`, `put back 1 held modifier(s)`). The other half of that bug was
  auto-capitalisation itself: the restart ran it for the APP's caret (Chrome at a sentence start)
  before the pane came back. While an inline field owns typing `KeyEventHandler`'s auto-cap callback
  never latches Shift and drops its own latch, and `onInlineFieldOpened` (pane reopen after a
  rotation, search tap, rotated search restore, edit start/resume) drops one already there; a
  user's Shift or caps lock stays (`set_fake_pointer_state` removes only a fake unlocked latch).
  Config refreshes (`resetKeepingHeldModifiers`) still keep auto-cap's Shift: same field, same caret.
  Pinned by `InlineFieldAutocapShiftTest` and `HeldModifierCarryTest`.
- **Window height after a rotation while hidden (2026-11-29, Saga r34).** Rotated to landscape
  (Chrome hides the keyboard), back to portrait while hidden, shown again: the window came up at the
  landscape height (760 px) around 886 px of portrait content, the bottom row off screen. The Config
  and the keyboard view were already portrait (164 px rows); only the WINDOW was stale. The IME
  window is `WRAP_CONTENT` (`WindowLayoutUtils.updateSoftInputWindowLayoutParams`; upstream Unexpected
  Keyboard and LatinIME use MATCH_PARENT, CleverKeys changed it for a white-bar artefact), so its
  height is its last laid-out one; ViewRootImpl's post-relayout measure (`getRootMeasureSpec(mHeight,
  …)`) clipped the content to it and nothing requested another layout until a hide/show.
  `WindowHeightRefit` (pure, `WindowHeightRefitTest`; service `_windowRefit`, a global-layout listener
  on the IME decor, wiring pinned by `WindowHeightRefitWiringTest`) is armed by every
  `onConfigurationChanged` and, on a shown layout whose window is shorter than the content (a
  vertical container: sum of its children), calls `requestLayout()`, at most `MAX_ATTEMPTS` = 2.
  Logs `CleverKeysService: Window N px for M px of content after a configuration change`. Tell a
  stale window from a stale config by `dumpsys window` `Requested h=` vs the row height in a
  screenshot. Instrumented: `KeyboardHeightAfterHiddenRotationInstrumentedTest`.
- **Shown in ANOTHER app after that rotation (2026-11-30, Saga r35, 6/31).** Same rotation while
  hidden, then the keyboard shown in Settings search: `dumpsys window` had the IME window right
  (`Requested h=886`, frame `[0,1514]`, buffer 1080x886) and the refit line was logged in good and bad
  trials alike, yet the keyboard was drawn 126 px low: SurfaceFlinger's `animation-leash of
  insets_animation` sat at y = 1640 = 2400 − 760. The system starts the IME show animation from the
  frame of the window's first draw (still 760 px); the refit's layout came a frame later, after the
  app had taken control of the IME leash (`InsetsController show(ime(), fromIme=true)` 11 ms after the
  refit line), and the leash kept the old position until the next hide/show. Fix: a configuration
  change made while HIDDEN (`_windowRefit.onConfigurationChanged(isTileWindowVisible())`) gets the
  window's height set before the window is shown: `onWindowShown` runs before `mWindow.show()`
  (AOSP `InputMethodService.showWindowInner`, lineage-22.2), and `setWindowHeightBeforeShow` measures
  the input column at the display width and sets the window's layout height to exactly that
  (`WindowHeightRefit.heightToSetBeforeShow`); the first shown layout (posted) and a hide give it back
  `WRAP_CONTENT` (`releaseHeightAfterLayout`, `releaseHeightOnHide`). Logs `Window N px (now K px) from
  before a configuration change made while hidden: setting M px before it is shown`; N is the window's
  last SHOWN height (`WindowHeightRefit.oldHeightForLog`) when the hidden decor reads 0, as it does on
  the Note10+ (r37 logged `Window 0 px`; the decision still uses the current K). Not in fullscreen mode
  or for the minimized key. Instrumented (compiles; device run pending):
  `KeyboardHeightAfterHiddenRotationInstrumentedTest.theWindowHoldsTheKeyboardWhenAnotherWindowShowsIt…`
  (a second activity shows it; checks the fit and that window's IME inset).
- **Chrome without a pane (Note10+ r35, 6/6): `restore=true` and no re-show is by design.** Chrome
  keeps its window on a rotation (no fresh `onStartInput`) and hides the keyboard itself, so the
  guard's check WAITs for a window recreation that never comes and gives up at `WINDOW_MS`: the
  app's own hide stands (the Discord rule above). `restore=true` in `rotation: hidden … ms after it`
  only means the check loop started; the loop's end line now says whether the app kept its window.
  With a pane open (`paneOpen`) the one kept-window request applies, which is why the pane case
  re-shows.

- **N1: Chrome's page blurred at a rotation (r40-r41, 2026-11-30; `af034b5fd`, `0508bfa38`).** The
  window manager lays the rotated screen out with the IME window at its last REQUESTED height (the
  portrait one, clipped to the landscape screen: Note10+ 1,432 → 1,017 px, all of it) before any IME
  callback, and keeps it until the IME's first rotated draw, which waited for the whole configuration
  message (super's restart + `refresh_config`, 50-80 ms). If Chrome laid out first, its page was 0 px
  (`chromium … Ignoring invalid surface size 2195x0`), it blurred it and deactivated the IC, and the
  guard's re-show put the keyboard over a page that drops every edit (keydown arrives, no input
  events). `RotationHeightClamp` (pure; `RotationHeightClampTest`, wiring `RotationHeightClampWiringTest`):
  `clampWindowForRotation` sets the window to at most the new screen's usable height minus
  max(96 dp, 25 %) and the restart + refresh are POSTED (`_pendingConfigChange`), so the clamp's
  traversal reaches the window manager first; `releaseRotationClamp` gives `WRAP_CONTENT` back after the
  restart; `checkWindowHeight` skips refit and pane cap while the clamp is on. An open pane is capped to
  what the keyboard leaves (`updatePaneHeightCap` → `KeyboardReceiver.setPaneHeightCap`, floor 96 dp,
  cleared at each rotation). N-f: `onShowInputRequested` for a shown view runs
  `SuggestionHandler.reconcileTypedWordWithEditor` (a tap after the blur sends nothing else).
- **N1 residual (r42, 2026-12-01).** `super.onConfigurationChanged`'s restart RESETS the window height:
  its window show runs `updateFullscreenMode` → `onConfigureWindow` (and our
  `updateSoftInputWindowLayoutParams`) → `WRAP_CONTENT`, and its input view start reopens the pane
  uncapped. `RotationClampHold` (pure; `RotationClampHoldTest`) puts the clamped height back after the
  restart and releases it only after the new keyboard's first shown layout has capped the pane (or on a
  hide / 1 s). The clamp also takes the open pane out of the layout (`suspendOpenPaneLayout`): the
  clamped traversal re-lays the OLD views out at the new width, and the emoji grid made it slow enough
  to lose the race (Saga 40-48 ms draws). Detection: `probeRotationConnection` reads one character after
  the restart and at the app's hide, only inside the guard's 2 s window (`isGuarding(now)`; `isArmed`
  stays true until something ends the guard, and r43 probed ordinary hides 16-28 s later); a null
  answer from a non-terminal editor (`RotationShowGuard.readSaysConnectionLost`: an inactive IC
  answers null, an empty field "") marks `onConnectionLost(now)`, the guard WAITs instead of
  re-showing (the app's hide stands); a fresh `onStartInput` (relaunch) clears it. The word in
  progress is dropped (`SuggestionHandler.dropTrackedWord`, tracking only: letters are committed as
  typed, so no editor text can go) only when the loop ends with the connection still lost
  (`lastHideWasForALostConnection`), never at the probe: a relaunching app (Settings, Google app)
  answers inactive from its OLD window while the new one keeps the text (r43 D: `te` → `tex`). Inactive reads were seen in 7/9 blurred rotations, 0/~54 clean. Residual: a blur whose IC stays
  active (Saga emo-17) is caught only if Chrome answers null there too (`# TODO(N1 residual, r42)`).
  The window manager's layout at the rotation instant (the IME's last requested frame and insets) can
  only be shortened, not prevented, from the IME.

## Traps

- `KeyboardTileService`'s lifecycle callbacks all begin with a `super` call into an
  unimplementable android.jar stub: keep every decision in `KeyboardTileDecision` /
  `TileShowSession` (pure) and test the service at source level (`KeyboardTileServiceTest`).
- `reset()` must put the FULL view back, not just clear the style — until 2026-10-08 the bar or
  button stayed the live view with nothing to expand, and a tap on it did nothing.
- A theme change re-inflates the key view while minimized: only `resolve()`'s remembered newest
  full view makes `expand()` restore the right one (`../content-pane-layout/SKILL.md`, `../theme-system/SKILL.md`).
- `tile.subtitle` is API 29+; guard it.
- Bar height includes the navigation inset under edge-to-edge
  (`Keyboard2ViewCustomMappingRenderTest`).

## File map

| File | Role |
|------|------|
| `KeyboardTileService.kt` | the `TileService`; picker fallback; refresh timing; `tileStateFor` |
| `KeyboardTileAction.kt` | `EditorRef`, `TileWindowSnapshot`, `KeyboardTileAction`, `KeyboardTileDecision`, `TileShowSession` (all pure) |
| `CleverKeysService.kt` (~990–1180) | `minimizeKeyboard`, `_tileShow`, `tileSnapshot`, `hideFromTile` / `showFromTile`, `requestShowFromTile`, `hideKeyboardByUser`, `onWindowShown` / `onWindowHidden` / `onKeyDown`, `logTileDecision`, `TILE_TAG` |
| `minimize/KeyboardMinimizer.kt`, `minimize/MinimizedKeyboardView.kt` (+ `FabSide`, `FabSidePolicy`, `MinimizedInsets`, `MinimizedStyle`) | the minimized state machine and view |
| `KeyboardReceiver.kt` (~560) | `MINIMIZE_BAR` / `MINIMIZE_FAB` / `HIDE_KEYBOARD` events |
| `AndroidManifest.xml` | the tile `<service>` |
| `res/values/strings.xml` `tile_subtitle_*`, `tile_descr_*`, `short_swipe_show_keyboard` | tile and view strings (all 21 locales) |
| `docs/specs/keyboard-minimize.md` | the spec, device evidence and the overlay research |
| `docs/plans/2026-10-05-recommended-features-and-gaps.md` §4.3 | the floating button roadmap entry |

## Tests

- Pure: `KeyboardTileActionTest` (every decision branch, the session state machine incl. the
  show with no editor, strings in all locales), `minimize/KeyboardMinimizerTest` (minimize/expand,
  remembered views, reset on hide, `FabSidePolicy`, `MinimizedInsets`), `CommandRoutingTest` (both
  commands have an execution path).
- Mock: `KeyboardTileServiceTest` (5, source-level `onClick` routing).
- Instrumented: `Keyboard2ViewCustomMappingRenderTest` (FAB bounds in LTR and RTL, outside
  touches rejected, one expansion per valid tap, bar height with the navigation inset).
- Device: Seeker bar/FAB minimize, expand and landscape pass-through PASS (2026-10-03..05); Saga
  tile in a native field and the home-screen picker PASS (2026-10-20); RTL FAB left for system
  `ar-XB` and per-app `fa` PASS (`c6fe3594`, 2026-10-07). Still owed: cross-app pass-through, the
  show/hide shade flow for shown / minimized / Back-dismissed / shade-hidden keyboards and the
  home-screen tap, the web-editor limitation on another browser.

## From CLAUDE.md (moved 2026-12-02)

## Keyboard hidden on rotation: compare IMEs before blaming the app (2026-11-19)

An app that recreates its activity on rotation (the Google app) needs the system's
`SHOW_RESTORE_IME_VISIBILITY`, which misses when the IME re-shows too early. The result was
CleverKeys 0/8, Gboard 3/8, SwiftKey 8/8 (Pixel 8 Pro). A single Gboard run "also hides" is not
evidence: run several trials per IME. `dumpsys input_method` mStartInputHistory (new target
window per rotation) and mSoftInputShowHideHistory show who hid it. Fixed by `RotationShowGuard`.
An app that keeps its window and calls `hide(ime())` itself (Discord) is the app's choice, with one
exception (2026-11-20): Discord also hid it over a chat still on screen when a content pane made
the keyboard taller than the new screen AT the rotation (0/20 without a pane, 0/5 with it closed
just before). Its layout depends on dp width: reproduce a phone's case with `wm size` + `wm density`
(then `reset`), and measure hide rates over 10+ trials with an old-build control; rates swung 0-9/10.
A rotation resets the keyboard view 2-3 times (the IME restart, the `refresh_config` after it, and a
recreated app's new input start), and each `Keyboard2View.reset` drops every modifier; held state
goes through `RotationModifierCarry` (2026-11-23). Every preference write refreshes the config and
resets the view twice (`ConfigPropagator.resetKeyboardView`, `PreferenceUIUpdateHandler`); on the main
thread `apply()` runs the listeners synchronously, so a layout switch's `current_layout_*` write
refreshes before its own `setKeyboard`. A reset that is not the user's layout or field choice must use
`resetKeepingHeldModifiers` / `setKeyboardKeepingHeldModifiers`. At a rotation the window manager lays the screen out
with the IME's last REQUESTED height and insets before the IME hears of it: the IME can only shorten
that (an exact height set in `onConfigurationChanged`), not prevent it, and `super.onConfigurationChanged`'s
restart resets the window to `WRAP_CONTENT` (`updateFullscreenMode` → `onConfigureWindow`), so a height
set before it must be put back after it (`RotationClampHold`, N1 r42 2026-12-01). A long press locks the PRESSING
pointer: with that key already latched, the release found the latch and removed both (fixed at the
hold, `Pointers.handleLongPress`). To tell whether a rotation recreated an app's
window, compare the `mCurrentFocus` `Window{hash}` before and after: the ActivityRecord id stays
the same across a relaunch. Real rotation in instrumented tests: `settings put system
accelerometer_rotation 0` then `user_rotation 1` rotates the emulator.wtf Pixel7 images (restore both).

At a rotation the window manager lays the app out under the IME window's LAST REQUESTED (old
orientation) height until the IME's first rotated draw; a window taller than the landscape screen gave
Chrome a 0 px page that it blurred for good (N1, r41). Clamp the window for the new screen and post the
restart so that layout goes first (`RotationHeightClamp`); grep Chrome's `invalid surface size …x0`.
