package tribixbite.cleverkeys

import android.content.Context
import android.graphics.PointF
import android.os.Handler
import android.os.Message
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import tribixbite.cleverkeys.customization.CommandRouting
import tribixbite.cleverkeys.customization.ShortSwipeCustomizationManager
import tribixbite.cleverkeys.customization.ShortSwipeMapping
import tribixbite.cleverkeys.customization.SwipeDirection
import tribixbite.cleverkeys.ml.gesture.GestureOutcome
import tribixbite.cleverkeys.ml.gesture.GestureTrace
import tribixbite.cleverkeys.popover.PopoverSlot
import tribixbite.cleverkeys.popover.SubkeyAssignRequest
import tribixbite.cleverkeys.popover.SubkeyPopoverGeometry
import tribixbite.cleverkeys.popover.SubkeyPopoverMetrics
import tribixbite.cleverkeys.popover.SubkeyPopoverSlots
import tribixbite.cleverkeys.popover.SubkeyPopoverState
import tribixbite.cleverkeys.prefs.ConfigSnapshot
import tribixbite.cleverkeys.swipe.KeyLetter
import java.util.NoSuchElementException
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Manage pointers (fingers) on the screen and long presses.
 * Call back to IPointerEventHandler.
 *
 * ## Gesture-scoped configuration (ARC-072)
 *
 * `Config.refresh()` rewrites 157 fields **in place**, one assignment at a time, on
 * whatever thread asked for the change — a settings edit, a fold, a rotation, a theme
 * broadcast. A gesture already in flight does not stop for that, so reading the live
 * config from `onTouchMove`/`onTouchUp` can decide the second half of a swipe against a
 * configuration the first half never saw (a min-distance from the old settings, a
 * max-distance from the new). Nothing crashes; the gesture is simply classified against a
 * state that never existed.
 *
 * So each [Pointer] captures the published [ConfigSnapshot] **once, when it is created**,
 * and every decision for that pointer — thresholds, key-repeat, long-press timing, short
 * gesture bounds, slide/swipe distances, selection-delete speed — reads that captured
 * copy. A refresh landing mid-gesture therefore applies from the NEXT pointer-down.
 *
 * **Multi-touch:** a second finger landing while another is down captures its OWN
 * snapshot rather than inheriting the first pointer's. Two reasons. Every
 * configuration-driven decision in this class is scoped to a single pointer's lifecycle,
 * so per-pointer capture already gives each gesture one internally consistent
 * configuration — there is no decision that mixes two pointers' config values. And
 * inheritance would have no bound: a latched modifier is a `Pointer` with `pointerId == -1`
 * that survives arbitrarily many config changes, so a Shift latched before a settings
 * change would freeze that setting for every key pressed afterwards until it was released.
 *
 * The live [_config] survives for exactly one purpose — taking the snapshot at capture
 * time. `ConfigSnapshotRatchetTest` pins that: `snapshot` is the only member of it this
 * file may touch.
 */
class Pointers(
    private val _handler: IPointerEventHandler,
    private val _config: Config,
    context: Context
) : Handler.Callback {

    private val _longpress_handler: Handler = Handler(this)
    private val _ptrs = ArrayList<Pointer>()
    private val _gestureClassifier = GestureClassifier()
    val _swipeRecognizer = EnhancedSwipeGestureRecognizer()

    /**
     * The pointer [_swipeRecognizer] belongs to; read it through [swipeOwner]. One recognizer
     * serves every finger, so it has exactly one owner: only that pointer feeds it, reads its
     * path and candidacy at release, and resets it (fix B, audit 2026-12-10).
     */
    private var _swipeOwner: Pointer? = null

    /** Custom short swipe manager for user-defined gesture mappings */
    private val _customSwipeManager = ShortSwipeCustomizationManager.getInstance(context)

    /**
     * Auto-capitalisation's Shift that a tap has just released, and when ([now]). A second tap on
     * Shift pressed within [DOUBLE_TAP_AFTER_AUTOCAP_MS] completes a double tap, so caps lock
     * (onTouchUp), as at a sentence start in other keyboards; any other key pressed first ends it.
     */
    private var autocapShiftRelease: Pair<KeyValue, Long>? = null

    /** Test seam for [now]; null (also when allocated without a constructor) is the real clock. */
    @JvmField
    internal var clockForTest: (() -> Long)? = null

    private fun now(): Long = clockForTest?.invoke() ?: SubkeyPopoverState.now()

    /**
     * Owned coroutine scope for this Pointers instance. A [SupervisorJob] child of
     * [Dispatchers.IO] so the one-shot startup load (below) can be cancelled when the
     * owning [Keyboard2View] is detached/recreated (theme change). Replaces the former
     * ad-hoc `CoroutineScope(Dispatchers.IO).launch{}` in `init`, which leaked a fresh
     * (never-cancelled) scope on every keyboard-view rebuild. See R-6 (core-ime audit).
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    init {
        // Load custom short swipe mappings on keyboard startup
        // This ensures user-defined per-key actions work immediately without
        // needing to open the customization activity first
        scope.launch {
            _customSwipeManager.loadMappings()
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Custom short swipe mappings loaded on startup")
        }
    }

    /**
     * The view left its window (detached, or replaced by a theme change). Idempotent. Called by
     * [Keyboard2View].
     *
     * Presses still down are dropped with their timers: no finger can finish them, and a hold's
     * pending long press or key repeat typed on into whatever field came next (audit 2026-12-24,
     * M-2). Latched and locked modifiers are kept ([dropStalePointers]), because minimizing the
     * keyboard and every `setInputView` detach a view that comes back.
     *
     * Also cancels this instance's [scope] so the startup-load coroutine scope is not leaked. Safe
     * even if the load already completed: cancelling a finished job is a no-op.
     */
    fun close() {
        dropStalePointers()
        _longpress_handler.removeCallbacksAndMessages(null)
        scope.cancel()
    }

    /** Verbose-only debug log; message lambda is not evaluated unless verbose logging is enabled. */
    private inline fun vlog(message: () -> String) { if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", message()) }

    /** Return the list of modifiers currently activated. */
    fun getModifiers(): Modifiers {
        return getModifiers(false)
    }

    /** When [skip_latched] is true, don't take flags of latched keys into account. */
    private fun getModifiers(skip_latched: Boolean): Modifiers {
        val n_ptrs = _ptrs.size
        val mods = Array<KeyValue?>(n_ptrs) { null }
        var n_mods = 0
        for (i in 0 until n_ptrs) {
            val p = _ptrs[i]
            if (p.value != null &&
                !(skip_latched && p.hasFlagsAny(FLAG_P_LATCHED) &&
                    (p.flags and FLAG_P_LOCKED) == 0)) {
                // v1.2.2 FIX: Don't include non-latched latchable keys (e.g., shift being swiped over)
                // A modifier should only be "active" if it's LATCHED or LOCKED, not just touched.
                // This prevents short swipes over shift from showing uppercase keyboard.
                val isLatchable = (p.flags and FLAG_P_LATCHABLE) != 0
                val isLatched = p.hasFlagsAny(FLAG_P_LATCHED)
                val isLocked = (p.flags and FLAG_P_LOCKED) != 0
                if (isLatchable && !isLatched && !isLocked) {
                    // Skip non-latched latchable keys - they're just being touched/swiped
                    continue
                }
                mods[n_mods++] = p.value
            }
        }
        // Auto-capitalisation's Shift is for letters, never part of a shortcut: with Ctrl, Alt,
        // Meta or Fn in the set it is left out (Pixel r32 2026-11-29: a locked Ctrl's Backspace
        // went out as Ctrl+Shift+Backspace and opened Chrome's "Delete browsing data").
        if (n_mods > 1 && (0 until n_mods).any { isChordModifier(mods[it]) }) {
            var kept = 0
            for (i in 0 until n_mods) {
                val v = mods[i]
                if (v?.getKind() == KeyValue.Kind.Modifier && v.getModifier() == KeyValue.Modifier.SHIFT &&
                    _ptrs.any { isAutocapShift(it) && it.value == v } &&
                    _ptrs.none { it.value == v && !isAutocapShift(it) } // a Shift the user holds or latched stays
                ) continue
                mods[kept++] = v
            }
            n_mods = kept
        }
        return Modifiers.ofArray(mods, n_mods)
    }

    fun clear() {
        var hadPopover = false
        for (p in _ptrs) {
            stopLongPress(p)
            p.popover?.let { _longpress_handler.removeMessages(it.dwellWhat); hadPopover = true }
        }
        _ptrs.clear()
        _swipeOwner = null
        if (hadPopover) _handler.onSubkeyPopoverDismiss()
    }

    /**
     * Called for a FIRST finger down (ACTION_DOWN), and by [close]: no finger can be on the keyboard, so a
     * pointer still bound to a finger (pointerId ≥ 0) is a press whose release never arrived.
     * Left in place it keeps its key drawn pressed (a look's key-press preview stays on screen)
     * and turns every later touch into a "second finger" (no word swipe, immediate key-down).
     * Latched and locked modifiers carry pointerId −1 / FLAG_P_LOCKED and are kept.
     * Returns whether anything was dropped (maintainer report 2026-10-30, stuck preview).
     */
    fun dropStalePointers(): Boolean {
        var dropped = false
        for (i in _ptrs.size - 1 downTo 0) {
            val p = _ptrs[i]
            if (p.pointerId < 0 || p.hasFlagsAny(FLAG_P_LATCHED or FLAG_P_LOCKED)) continue
            stopLongPress(p)
            if (p.hasFlagsAny(FLAG_P_TRACKPOINT_MODE)) stopTrackPointRepeat(p)
            if (p.hasFlagsAny(FLAG_P_SELECTION_DELETE_MODE)) stopSelectionDeleteRepeat(p)
            if (p.popover != null) closeSubkeyPopover(p)
            _ptrs.removeAt(i)
            dropped = true
        }
        if (dropped) {
            Log.w("Pointers", "dropStalePointers: a press never got its release; dropped it")
            _handler.onSwipeCancel()
            _swipeOwner = null
            _swipeRecognizer.reset()
            _handler.onPointerFlagsChanged(null)
        }
        return dropped
    }

    fun isKeyDown(k: KeyboardData.Key): Boolean {
        for (p in _ptrs) {
            if (p.key == k) {
                return true
            }
        }
        return false
    }

    /** See [FLAG_P_*] flags. Returns [-1] if the key is not pressed. */
    fun getKeyFlags(kv: KeyValue): Int {
        for (p in _ptrs) {
            if (p.value != null && p.value == kv) {
                return p.flags
            }
        }
        return -1
    }

    /** The key must not be already latched. */
    internal fun add_fake_pointer(key: KeyboardData.Key, kv: KeyValue, locked: Boolean) {
        // Not part of any gesture (auto-capitalisation synthesises this), so it captures the
        // configuration current at the moment it is added.
        val snap = _config.snapshot
        var flags = pointer_flags_of_kv(kv, snap) or FLAG_P_FAKE or FLAG_P_LATCHED
        if (locked) {
            flags = flags or FLAG_P_LOCKED
        }
        val ptr = Pointer(-1, key, kv, 0f, 0f, Modifiers.EMPTY, flags, snap)
        _ptrs.add(ptr)
        _handler.onPointerFlagsChanged(null)
    }

    /**
     * Locks the modifier [kv] on [key] (the Ctrl lock key, 2026-11-29): a latch already on the key,
     * the user's or auto-capitalisation's, becomes the lock, so no second pointer sits beside it;
     * otherwise a locked pointer is added, as caps lock does for Shift. A tap on the key releases
     * it ([onTouchUp], "already latched").
     */
    fun lockModifier(key: KeyboardData.Key, kv: KeyValue) {
        if (isChordModifier(kv)) dropAutocapShift()
        val latched = getLatched(key, kv)
        when {
            latched == null -> add_fake_pointer(key, kv, locked = true)
            (latched.flags and FLAG_P_LOCKED) == 0 -> lockPointer(latched)
            else -> {} // Already locked.
        }
    }

    /**
     * Whether Ctrl, Alt, Meta or Fn is latched or locked ([CHORD_MODIFIERS]): auto-capitalisation
     * then latches no Shift, as the next key is a shortcut or another layer, not a sentence's
     * first letter (Pixel r32 2026-11-29: Ctrl locked, Ctrl+A at a field start latched Shift and
     * the next Backspace went out as Ctrl+Shift+Backspace).
     */
    private fun holdsChordModifier(): Boolean =
        _ptrs.any { it.hasFlagsAny(FLAG_P_LATCHED or FLAG_P_LOCKED) && isChordModifier(it.value) }

    /** Auto-capitalisation's Shift: a latch [set_fake_pointer_state] added, not a lock (caps lock). */
    private fun isAutocapShift(p: Pointer): Boolean {
        val v = p.value ?: return false
        return isAutocapShiftState(v, p.flags)
    }

    /** [isAutocapShift] for a modifier [value] with pointer [flags] (a live pointer or a [HeldModifier]). */
    private fun isAutocapShiftState(value: KeyValue, flags: Int): Boolean =
        (flags and (FLAG_P_FAKE or FLAG_P_LOCKED)) == FLAG_P_FAKE &&
            value.getKind() == KeyValue.Kind.Modifier && value.getModifier() == KeyValue.Modifier.SHIFT

    /** Takes auto-capitalisation's Shift away when the user latches or locks a [CHORD_MODIFIERS] key. */
    private fun dropAutocapShift() {
        var dropped = false
        for (i in _ptrs.size - 1 downTo 0) {
            if (isAutocapShift(_ptrs[i])) {
                _ptrs.removeAt(i)
                dropped = true
            }
        }
        if (dropped) _handler.onPointerFlagsChanged(null)
    }

    /**
     * Set whether a key is latched or locked by adding a "fake" pointer, a
     * pointer that is not due to user interaction.
     * This is used by auto-capitalisation.
     *
     * When [lock] is true, [latched] control whether the modifier is locked or disabled.
     * When [lock] is false, an existing locked pointer is not affected.
     */
    fun set_fake_pointer_state(
        key: KeyboardData.Key,
        kv: KeyValue,
        latched: Boolean,
        lock: Boolean
    ) {
        val ptr = getLatched(key, kv)
        if (ptr == null) {
            // No existing pointer, latch the key; auto-capitalisation's latch not beside Ctrl, Alt,
            // Meta or Fn ([holdsChordModifier]). Caps lock ([lock]) is the user's and still applies.
            if (latched && (lock || !holdsChordModifier())) {
                add_fake_pointer(key, kv, lock)
                _handler.onPointerFlagsChanged(null)
            }
        } else if ((ptr.flags and FLAG_P_FAKE) == 0) {
            // Key already latched but not by a fake ptr, do nothing.
        } else if (lock) {
            // Acting on locked modifiers, replace the pointer each time.
            removePtr(ptr)
            if (latched) {
                add_fake_pointer(key, kv, lock)
            }
            _handler.onPointerFlagsChanged(null)
        } else if ((ptr.flags and FLAG_P_LOCKED) != 0) {
            // Existing ptr is locked but [lock] is false, do not continue.
        } else if (!latched) {
            // Key is latched by a fake ptr. Unlatch if requested.
            removePtr(ptr)
            _handler.onPointerFlagsChanged(null)
        }
    }

    /**
     * A latched or locked modifier as [heldModifiers] reports it: its value and the state bits of
     * its pointer that outlive the press ([HELD_STATE_FLAGS]). [restoreHeldModifiers] puts the
     * same modifier back on another layout instance with them, so the user's own latch stays
     * theirs (a tap toggles it as before), a lock stays a lock, and auto-capitalisation's Shift
     * stays auto-capitalisation's.
     */
    class HeldModifier internal constructor(val value: KeyValue, internal val flags: Int)

    /**
     * The modifiers latched or locked now, for carrying across a view reset (a rotation:
     * [RotationModifierCarry]). Not a key still under a finger, and not a modifier on no key
     * (selection mode), which the editor's own state sets again.
     */
    fun heldModifiers(): List<HeldModifier> = _ptrs.mapNotNull { p ->
        val value = p.value
        if (p.pointerId < 0 && value != null && p.key !== KeyboardData.Key.EMPTY && p.hasFlagsAny(FLAG_P_LATCHED)) {
            HeldModifier(value, p.flags and HELD_STATE_FLAGS)
        } else {
            null
        }
    }

    /**
     * [heldModifiers] without auto-capitalisation's Shift: what the USER latched or locked (a
     * Shift, caps lock, Ctrl, Alt, Fn, the Ctrl lock key). A rotation carries only these
     * ([RotationModifierCarry]): auto-capitalisation's Shift belongs to the caret it was computed
     * for, and the field's restart after the rotation asks the editor again. Carried, it was put
     * back into the clipboard pane's search or edit field, whose text has nothing to do with the
     * app's sentence start (r37, Saga .83 and Note10+: `clip` + `x` typed `clipX` after a rotation).
     */
    fun userHeldModifiers(): List<HeldModifier> = heldModifiers().filterNot { isAutocapShiftState(it.value, it.flags) }

    /**
     * Puts [held] back after a reset ([clear]) dropped it, each on the key [keyFor] finds for its
     * value on the layout shown now. One with no key there is dropped: a modifier the user cannot
     * see could never be released. A modifier the user latched or locked again since, or a lock,
     * stays as it is; auto-capitalisation's plain Shift, if it came back first, gives way to the
     * carried one. Returns how many were put back; the caller redraws once for all of them.
     */
    internal fun restoreHeldModifiers(held: List<HeldModifier>, keyFor: (KeyValue) -> KeyboardData.Key?): Int {
        val snap = _config.snapshot
        var restored = 0
        for (h in held) {
            val key = keyFor(h.value) ?: continue
            val existing = getLatched(key, h.value)
            if (existing != null) {
                val autocapShift = (existing.flags and FLAG_P_FAKE) != 0 && (existing.flags and FLAG_P_LOCKED) == 0
                if (!autocapShift) continue
                removePtr(existing)
            }
            _ptrs.add(Pointer(-1, key, h.value, 0f, 0f, Modifiers.EMPTY, h.flags, snap))
            restored++
        }
        return restored
    }

    // Recorded gesture sessions (Swipe Debug screen, docs/specs/swipe-playground.md)

    /** The event time of the touch being handled, on the MotionEvent clock (uptime ms). */
    private fun traceTimeMs(): Long =
        _handler.touchEventTimeMs().takeIf { it >= 0L } ?: (System.nanoTime() / 1_000_000L)

    /**
     * A new trace for [ptr]: the touched key, its geometry and the thresholds this gesture will
     * be decided under, all from the pointer's captured [snap] (ARC-072), converted to px the
     * way the release does ([shortGestureMinDistancePx], [ConfigSnapshot.shortGestureMaxDistancePx]).
     */
    private fun newTrace(ptr: Pointer, snap: ConfigSnapshot): GestureTrace {
        val key = ptr.key
        val diagonal = _handler.getKeyHypotenuse(key)
        val width = _handler.getKeyWidth(key)
        val bounds = _handler.keyBounds(key)
        val height = bounds?.let { it.bottom - it.top }
            ?: sqrt(maxOf(0f, diagonal * diagonal - width * width))
        val subkeys = LinkedHashMap<String, String>()
        for (i in key.keys.indices) {
            val kv = key.keys[i] ?: continue
            TRACE_SLOT_NAMES.getOrNull(i)?.let { subkeys[it] = traceText(kv) }
        }
        return GestureTrace(
            keyLabel = key.keys.getOrNull(0)?.let(::traceText) ?: "",
            subkeys = subkeys,
            downX = ptr.downX,
            downY = ptr.downY,
            downTimeMs = traceTimeMs(),
            geometry = GestureTrace.KeyGeometry(
                widthPx = width,
                heightPx = height,
                diagonalPx = diagonal,
                bounds = bounds?.let { GestureTrace.Bounds(it.left, it.top, it.right, it.bottom) },
            ),
            thresholds = GestureTrace.Thresholds(
                shortMinPercent = snap.short_gesture_min_distance.v,
                shortMaxPercent = snap.short_gesture_max_distance.v,
                shortMinPx = shortGestureMinDistancePx(key, snap),
                shortMaxPx = snap.shortGestureMaxDistancePx(diagonal),
                swipeMinDistancePercent = snap.swipe_min_distance_percent,
                longPressTimeoutMs = snap.longPressTimeout,
                holdStillnessPx = snap.hold_stillness_px,
                tapDurationThresholdMs = snap.tap_duration_threshold,
                shortGesturesEnabled = snap.short_gestures_enabled,
                shortSwipesOnly = snap.short_swipes_only,
                swipeTypingEnabled = snap.swipe_typing_enabled,
                subkeyPopoverEnabled = snap.subkey_popover_enabled,
            ),
        )
    }

    /**
     * Close [trace] for [ptr] and hand it to the handler. A release no branch claimed typed the
     * key itself: a TAP of [Pointer.value]. Never throws: a recording fault must not break typing.
     */
    private fun finishTrace(ptr: Pointer, trace: GestureTrace) {
        try {
            if (trace.outcome == null) {
                trace.resolve(GestureOutcome.TAP)
                if (trace.emitted == null) trace.emitted = ptr.value?.let(::traceText)
            }
            trace.hasLeftStartingKey = ptr.hasLeftStartingKey
            trace.farthestFromDownPx = maxOf(
                ptr.farthestFromDown, hypot(trace.releaseX - ptr.downX, trace.releaseY - ptr.downY)
            )
            _handler.onGestureTraced(trace)
        } catch (e: Exception) {
            Log.w("Pointers", "gesture trace dropped: ${e.message}")
        }
    }

    /** A key value as the text it types, or its name for keys that type none. */
    private fun traceText(kv: KeyValue): String = when (kv.getKind()) {
        KeyValue.Kind.Char -> kv.getChar().toString()
        KeyValue.Kind.String -> kv.getString()
        else -> kv.getString().ifEmpty { kv.toString() }
    }

    // Receiving events

    /**
     * @param liftX ACTION_UP x of this pointer; NaN (e.g. an accessibility tap, which has no
     *   motion event) falls back to the pointer's last MOVE position.
     * @param liftY ACTION_UP y, same fallback.
     */
    fun onTouchUp(pointerId: Int, liftX: Float = Float.NaN, liftY: Float = Float.NaN) {
        val ptr = getPtr(pointerId) ?: return
        // Recorded-session tracing (Swipe Debug screen only): null outside its window, so an
        // ordinary release pays this one check. The release's branches note what they decided on
        // `ptr.trace`; `finally` detaches it (a latchable key's pointer outlives its release) and
        // hands it over, whatever path the release took.
        val trace = ptr.trace ?: return releasePointer(ptr, pointerId, liftX, liftY)
        val releaseX = if (liftX.isFinite()) liftX else ptr.lastX
        val releaseY = if (liftY.isFinite()) liftY else ptr.lastY
        val releaseT = traceTimeMs()
        trace.addPoint(releaseX, releaseY, releaseT)
        trace.releaseX = releaseX
        trace.releaseY = releaseY
        trace.releaseTimeMs = releaseT
        try {
            releasePointer(ptr, pointerId, liftX, liftY)
        } finally {
            ptr.trace = null
            finishTrace(ptr, trace)
        }
    }

    /**
     * The release itself ([onTouchUp]). `ptr.trace` is non-null only during a recorded session;
     * every use of it is a `?.` write that records what the release decided and changes nothing.
     */
    private fun releasePointer(ptr: Pointer, pointerId: Int, liftX: Float, liftY: Float) {
        val trace = ptr.trace
        // Where the finger left the glass. Every short-swipe decision below (tap or swipe, and
        // which sector) measures the release to HERE, not to the last MOVE: the UP event can
        // carry movement no MOVE reported, and measuring to the last MOVE let a lift high on
        // the release key go unseen (audit 2026-12-10, fix D). An accessibility tap has no
        // motion event (NaN) and keeps the last MOVE position.
        val releaseX = if (liftX.isFinite()) liftX else ptr.lastX
        val releaseY = if (liftY.isFinite()) liftY else ptr.lastY
        // Every word-swipe end below goes through this, so the CTC trace gets exactly one
        // sample at the moment THIS pointer lifted (short-word fix, 2026-10-07). It is recorded
        // only where the swipe actually ends, never for another finger's release.
        fun endWordSwipe(route: String) {
            trace?.resolve(GestureOutcome.WORD_SWIPE, route)
            _swipeRecognizer.recordLift(releaseX, releaseY, _handler.touchPathTimeMs().takeIf { it >= 0L })
            _handler.onSwipeEnd(_swipeRecognizer)
        }

        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "=== onTouchUp START: ptr_value=${ptr.value}, flags=0x${ptr.flags.toString(16)}, pointerId=$pointerId ===")

        // ARC-072: the configuration this gesture began under, captured at its pointer-down.
        val snap = ptr.snap
        // Only the pointer that owns the recognizer reads it (fix B): another finger's release
        // must neither take this finger's word candidacy nor reset its path.
        val ownsPath = ownsSwipePath(ptr)
        // A lift past the short/long boundary counts like a MOVE past it (fix D).
        if (releaseX != ptr.lastX || releaseY != ptr.lastY) noteDistanceFromStart(ptr, releaseX, releaseY, snap)

        // Handle swipe typing completion
        if (snap.swipe_typing_enabled && ptr.hasFlagsAny(FLAG_P_SWIPE_TYPING)) {
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Path: SWIPE_TYPING completion")
            endWordSwipe("latched_mid_move")
            _swipeRecognizer.reset()
            removePtr(ptr)
            return
        }

        // Subkey popover: the release resolves whatever slot is selected (or nothing).
        if (ptr.hasFlagsAny(FLAG_P_POPOVER_MODE)) {
            trace?.resolve(GestureOutcome.POPOVER)
            finishSubkeyPopover(ptr, snap)
            return
        }

        // Handle TrackPoint mode completion
        if (ptr.hasFlagsAny(FLAG_P_TRACKPOINT_MODE)) {
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Path: TRACKPOINT completion")
            trace?.resolve(GestureOutcome.TRACKPOINT)
            stopTrackPointRepeat(ptr)
            removePtr(ptr)
            // Clear visual highlight
            _handler.onPointerFlagsChanged(null)
            return
        }

        // Handle selection-delete mode completion - delete selected text
        if (ptr.hasFlagsAny(FLAG_P_SELECTION_DELETE_MODE)) {
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Path: SELECTION_DELETE completion - deleting selected text")
            stopSelectionDeleteRepeat(ptr)
            trace?.resolve(GestureOutcome.SELECTION_DELETE)
            // Send DELETE key to delete the selected text
            val deleteKey = KeyValue.keyeventKey(0xE003, android.view.KeyEvent.KEYCODE_DEL, 0)
            _handler.onPointerDown(deleteKey, false)
            _handler.onPointerUp(deleteKey, ptr.modifiers)
            removePtr(ptr)
            // Clear visual highlight
            _handler.onPointerFlagsChanged(null)
            return
        }

        // Handle deferred nav-subkey key - check if it was a tap or a short swipe
        if (ptr.hasFlagsAny(FLAG_P_DEFERRED_DOWN) && hasNavigationSubkeys(ptr)) {
            // Check if user has moved enough for a short swipe
            val dx = releaseX - ptr.downX
            val dy = releaseY - ptr.downY
            val movementDist = sqrt(dx * dx + dy * dy)

            // If barely moved (tap), output the primary key
            // If moved significantly, fall through to gesture classification for short swipe
            // (short_gesture_min_distance is % of key diagonal — convert, don't compare raw)
            if (movementDist < shortGestureMinDistancePx(ptr.key, snap)) {
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Path: Deferred nav-subkey key TAP, outputting primary key")
                _handler.onPointerDown(ptr.value, false)
                ptr.flags = ptr.flags and FLAG_P_DEFERRED_DOWN.inv()
                // GH #188: Compose shares this key with navigation arrows. Its pending
                // prefix must use the common latch lifecycle below; emitting key-up and
                // clearing modifiers here immediately cancels the new compose state.
            } else {
                // User moved - clear deferred flag and classify the navigation gesture.
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Path: Deferred nav-subkey key SWIPE, distance=$movementDist")
                ptr.flags = ptr.flags and FLAG_P_DEFERRED_DOWN.inv()

                // FIX #104: A locale may remove key0, so gesture classification cannot
                // handle this pointer. Resolve its navigation subkey directly instead.
                if (ptr.value == null) {
                    val angle = atan2(dy.toDouble(), dx.toDouble()) + Math.PI
                    val direction = ((angle * 8 / Math.PI).toInt() + 12) % 16
                    val navKey = getNearestKeyAtDirection(ptr, direction)
                    if (navKey != null) {
                        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Path: Null-key0 nav swipe, direction=$direction, key=$navKey")
                        trace?.let { it.resolve(GestureOutcome.SHORT_SWIPE, "nav_null_key0"); it.direction16 = direction; it.emitted = traceText(navKey) }
                        _handler.onPointerDown(navKey, true)
                        clearLatched(notify = false) // the key's release redraws ([clearLatched])
                        removePtr(ptr)
                        _handler.onPointerUp(navKey, ptr.modifiers)
                        return
                    }
                }
            }
            // Non-null key0: let gesture classification handle it (existing path)
        }

        // Handle deferred backspace key - check if it was a tap or a short swipe
        // This ensures quick backspace taps work while allowing short swipe + release for subkeys
        if (ptr.hasFlagsAny(FLAG_P_DEFERRED_DOWN) && isBackspaceKey(ptr.value)) {
            val dx = releaseX - ptr.downX
            val dy = releaseY - ptr.downY
            val movementDist = sqrt(dx * dx + dy * dy)

            // If barely moved (tap), output the backspace key
            // If moved significantly, fall through to gesture classification for short swipe (e.g., delete_last_word)
            // (short_gesture_min_distance is % of key diagonal — convert, don't compare raw)
            if (movementDist < shortGestureMinDistancePx(ptr.key, snap)) {
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Path: Deferred backspace TAP, outputting backspace")
                _handler.onPointerDown(ptr.value, false)
                ptr.flags = ptr.flags and FLAG_P_DEFERRED_DOWN.inv()
                clearLatched(notify = false) // the key's release redraws ([clearLatched])
                removePtr(ptr)
                _handler.onPointerUp(ptr.value, ptr.modifiers)
                return
            }
            // User moved - clear deferred flag and let gesture classification handle it (for delete_last_word etc.)
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Path: Deferred backspace SWIPE, distance=$movementDist, falling through to gesture classification")
            ptr.flags = ptr.flags and FLAG_P_DEFERRED_DOWN.inv()
        }

        if (ptr.hasFlagsAny(FLAG_P_SLIDING)) {
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Path: SLIDING")
            trace?.resolve(GestureOutcome.SLIDER)
            clearLatched()
            ptr.sliding?.onTouchUp(ptr)
            return
        }
        stopLongPress(ptr)
        val ptr_value = ptr.value

        // UNIFIED GESTURE CLASSIFICATION: Use GestureClassifier to decide TAP vs SWIPE
        // This eliminates race conditions between multiple prediction systems
        // Allow entry if either Swipe Typing (Char keys) OR Short Gestures (Any key) is enabled
        val isCharKey = ptr_value != null && ptr_value.getKind() == KeyValue.Kind.Char
        // Word swipes START on a letter key (Seeker 2026-10-07: a swipe from Backspace across
        // m/n/b typed "mb"), or are promoted from a sloppy space/digit/punctuation start — see
        // mayBeWordSwipe. isCharKey alone is not the rule.
        // GH #147/#87: "short swipes only" excludes word swipes outright. Config.refresh already
        // folds the mode into swipe_typing_enabled; the explicit guard keeps this route closed
        // for any snapshot built without that fold.
        val canSwipeType = snap.swipe_typing_enabled && !snap.short_swipes_only && isCharKey &&
            mayBeWordSwipe(ptr)
        val canShortGesture = snap.short_gestures_enabled && ptr_value != null
        // Entry into the classification block keeps its historical Char-key rule so a
        // Space/punctuation gesture with short gestures OFF still reaches the TAP branch
        // (which emits its deferred key-down); only the word-swipe ROUTES need canSwipeType.
        val canClassify = (snap.swipe_typing_enabled && isCharKey) || canShortGesture

        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Gesture check: isCharKey=$isCharKey, canSwipeType=$canSwipeType, canShortGesture=$canShortGesture, " +
            "gesture=${ptr.gesture}, hasExcludedFlags=${ptr.hasFlagsAny(FLAG_P_SLIDING or FLAG_P_SWIPE_TYPING or FLAG_P_LATCHED)}, hasKey=${ptr.key != null}")

        // A press whose key repeat ran was a hold, wherever the finger is by now: its release is
        // that key's release. Read as a gesture, a thumb that rolled off a held Backspace deleted a
        // whole word more, and a letter that had repeated typed a word (audit 2026-12-24, M-1).
        val mayClassify = canClassify && ptr.gesture == null && !ptr.repeating &&
            !ptr.hasFlagsAny(FLAG_P_SLIDING or FLAG_P_SWIPE_TYPING or FLAG_P_LATCHED) &&
            ptr.key != null
        if (mayClassify) {
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "ENTERING gesture classification block")
        } else {
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "SKIPPING gesture block: canSwipe=$canSwipeType canShort=$canShortGesture " +
                "gesture=${ptr.gesture} excluded=${ptr.hasFlagsAny(FLAG_P_SLIDING or FLAG_P_SWIPE_TYPING or FLAG_P_LATCHED)} hasKey=${ptr.key != null}")
        }
        if (mayClassify) {
            // Collect gesture data for classification (a pointer without the path has none)
            val swipePath = if (ownsPath) _swipeRecognizer.getSwipePath() else null
            var totalDistance = 0.0f

            if (swipePath != null && swipePath.size > 1) {
                // Calculate total path distance
                for (i in 1 until swipePath.size) {
                    val p1 = swipePath[i - 1]
                    val p2 = swipePath[i]
                    val dx = p2.x - p1.x
                    val dy = p2.y - p1.y
                    totalDistance += sqrt(dx * dx + dy * dy)
                }
            }

            val timeElapsed = System.currentTimeMillis() - ptr.downTime
            val keyWidth = _handler.getKeyWidth(ptr.key)

            val gestureData = GestureClassifier.GestureData(
                ptr.hasLeftStartingKey,
                totalDistance,
                timeElapsed,
                keyWidth
            )

            // The classifier takes its thresholds from the snapshot this gesture captured
            // at pointer-DOWN, so a Config.refresh() mid-swipe cannot change the verdict for
            // a gesture that is already under way.
            val gestureType = _gestureClassifier.classify(gestureData, snap)

            // Only swipe-typing-eligible gestures may route to the swipe decoder:
            // - non-Char keys (like Backspace): a long gesture must still be treated as a
            //   TAP/Short Gesture to allow directional actions (e.g. Delete Word)
            // - swipe typing disabled: SWIPE must degrade to TAP so the gesture commits the
            //   starting key instead of hitting onSwipeEnd (a no-op without word candidacy)
            //   and silently dropping the letter.
            // - a Char key that is not a letter (space, digit, punctuation): swipe typing
            //   only starts on letters, so the gesture stays that key's tap/short swipe.
            // canSwipeType = swipe_typing_enabled && isCharKey && letter start covers all three.
            // - no word candidacy (fewer than two keys registered at the last sample: a flick
            //   whose second key fell within one frame, a swipe that left the keyboard): the
            //   decoder types nothing then. 5 of 100,000 FUTO traces did that (`he`, `was`, `on`,
            //   `in`, `a`; docs/eval/2026-11-24-swipe-preprocessing-settings.md); they type the
            //   starting key instead (2026-11-24).
            // TODO: decode such a swipe's path instead of tapping. CTC put `he` first and `was`,
            //   `on`, `in` in its top 3 (`a` not), but the recognizer's endSwipe() and
            //   Keyboard2View.onSwipeEnd only hand over a path that registered two keys.
            val effectiveGestureType = if (gestureType == GestureClassifier.GestureType.SWIPE &&
                (!canSwipeType || !ownsPath || !_swipeRecognizer.promoteWordCandidacy())
            ) {
                GestureClassifier.GestureType.TAP
            } else {
                gestureType
            }

            trace?.let { it.classifierVerdict = gestureType.name; it.classifierEffective = effectiveGestureType.name }
            vlog {
                "Gesture classified as: $gestureType (effective=$effectiveGestureType) " +
                    "(hasLeftKey=${ptr.hasLeftStartingKey} " +
                    "distance=$totalDistance " +
                    "time=${timeElapsed}ms)"
            }

            if (effectiveGestureType == GestureClassifier.GestureType.SWIPE) {
                // This is a swipe gesture - send to the swipe decoder
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Sending to swipe decoder")
                endWordSwipe("classifier")
                clearLatched() // Clear shift after swipe word completes
                _swipeRecognizer.reset()
                removePtr(ptr)
                return
            } else {
                // This is a TAP - check for short gesture (within-key directional swipe)
                vlog {
                    "TAP path: short_gestures=${snap.short_gestures_enabled} " +
                        "hasLeftKey=${ptr.hasLeftStartingKey} " +
                        "pathSize=${swipePath?.size ?: 0} " +
                        "modifiers=${ptr.modifiers.size()}"
                }

                // CRITICAL FIX v1.32.923: Changed from swipePath.size > 1 to >= 1
                // Some gestures only collect 1 point (downX,downY) before UP fires
                // We can still calculate direction from ptr.downX/downY to the last point
                //
                // v1.32.927: Short gestures now work with shift active
                // - Sublabels trigger regardless of shift state
                // - If sublabel is a word (letters/apostrophe only), capitalize first char when shift active
                // - Non-word sublabels (punctuation, symbols) output as-is

                // A non-character key (Backspace, Enter, Shift, the bottom-row keys) never starts a
                // word, so leaving its key does not disqualify a short swipe on it.
                val allowLeftKey = !isCharKey

                // The release position (UP, see releaseX above), not the swipe path, which is
                // filtered and smoothed.
                val dx = releaseX - ptr.downX
                val dy = releaseY - ptr.downY
                val distance = sqrt(dx * dx + dy * dy)

                // UPDATED v1.32.926: Check custom mappings BEFORE blocking check
                // Custom user-defined mappings should ALWAYS work, even with shift active
                // Only built-in sublabel gestures are blocked when modifiers are active on char keys
                // GH #147/#87 "short swipes only": leaving the starting key no longer disqualifies
                // a short swipe, so every gesture of at least the minimum distance gets here.
                val shortSwipesOnly = snap.short_swipes_only
                if (snap.short_gestures_enabled &&
                    (!ptr.hasLeftStartingKey || allowLeftKey || shortSwipesOnly) &&
                    distance > 0 // Basic check that we moved
                ) {
                    
                    val keyHypotenuse = _handler.getKeyHypotenuse(ptr.key)

                    // MIN threshold: percent-of-diagonal with the wide-key absolute cap —
                    // single source of truth shared with the deferred nav/backspace and
                    // selection-delete pre-checks.
                    val minDistance = shortGestureMinDistancePx(ptr.key, snap)

                    // v1.2.3 FIX: Restore max distance check that was removed in 7c2131f7
                    // The hasLeftStartingKey flag alone creates a gap where medium swipes (e.g., 140px)
                    // that don't exceed max_distance still trigger short gestures instead of a word swipe.
                    // By checking max explicitly here, swipes exceeding max fall through to word prediction.
                    //
                    // A non-character key gets the DEFAULT boundary of its own diagonal whatever
                    // the slider says (robustness audit 2026-12-10, F6): the slider describes
                    // where word swipes start, and at 50 % a 150 px delete-word flick on Backspace
                    // typed a plain Backspace. It keeps an upper bound, though: word traces that
                    // start sloppily on Backspace and run left over m/n/b (6 of the first 15,000
                    // real ones) would otherwise all delete the last word.
                    val maxDistance = if (isCharKey) snap.shortGestureMaxDistancePx(keyHypotenuse)
                        else NON_WORD_KEY_MAX_DISTANCE.toPx(keyHypotenuse)

                    vlog {
                        "Short gesture check: distance=$distance " +
                            "minDistance=$minDistance maxDistance=$maxDistance " +
                            "(min=${snap.short_gesture_min_distance} max=${snap.short_gesture_max_distance} of $keyHypotenuse) " +
                            "hasLeftKey=${ptr.hasLeftStartingKey}"
                    }

                    // The max boundary only separates short from long swipes; with short swipes
                    // only there is no long swipe, so any length at or past the minimum counts.
                    if (distance >= minDistance && (shortSwipesOnly || distance <= maxDistance)) {
                        // Trigger short gesture - calculate direction (same as original repo)
                        val a = atan2(dy, dx) + Math.PI
                        // a is between 0 and 2pi, 0 is pointing to the left
                        // add 12 to align 0 to the top
                        val direction = ((a * 8 / Math.PI).toInt() + 12) % 16

                        // Detailed logging for direction debugging
                        val angleDeg = Math.toDegrees(a)
                        val keyIndex = DIRECTION_TO_INDEX[direction]
                        val posNames = arrayOf("c", "nw", "ne", "sw", "se", "w", "e", "n", "s")
                        val posName = if (keyIndex in posNames.indices) posNames[keyIndex] else "?"

                        vlog {
                            String.format(
                                java.util.Locale.ROOT,
                                "SHORT_SWIPE: key=%s dx=%.1f dy=%.1f dist=%.1f angle=%.1f° dir=%d→idx=%d(%s)",
                                ptr.key.keys[0], dx, dy, distance, angleDeg, direction, keyIndex, posName
                            )
                        }

                        // Word candidacy (recognizer saw >=2 keys + min path), owner pointer only.
                        val isWordCandidate = canSwipeType && ownsPath && _swipeRecognizer.promoteWordCandidacy()
                        trace?.let {
                            it.direction16 = direction
                            it.sector = posName
                            it.wordCandidate = isWordCandidate
                        }

                        // PATH SHAPE (audit 2026-12-10, route 1): a word candidate whose path
                        // bends away from its down-to-release chord, or runs well past either
                        // end of it, is a word, whatever sector the release fell in and
                        // whatever that sector holds, a user's custom mapping included. Before
                        // this, "the" lifted a little high on `e` typed `t`'s north-west `%`,
                        // "were" tilted up typed `w`'s `2`, and "pool" typed a custom subkey in
                        // `p`'s south-west corner (maintainer, 2026-12-10). A deliberate corner
                        // flick is a straight stroke (bend near 0, overshoot only from a small
                        // hook), so it keeps its subkey and its custom mapping; two letters in
                        // a straight line toward an occupied corner ("lo" toward `(`) are the
                        // same stroke as an overshooting flick and keep the subkey too.
                        if (isWordCandidate) {
                            val shape = _swipeRecognizer.pathShape(ptr.downX, ptr.downY, ptr.downX + dx, ptr.downY + dy)
                            if (trace != null) {
                                // The same figures the verbose SHORT_SWIPE_SHAPE line logs, so a
                                // recorded session carries them without a verbose build (F2 §D.4).
                                trace.bend = shape.bend
                                trace.overshoot = shape.overshoot
                                _handler.keyBounds(ptr.key)?.let { b ->
                                    trace.insideShare = _swipeRecognizer.pathShareInside(
                                        b.left, b.top, b.right, b.bottom, 0f, ptr.downX + dx, ptr.downY + dy
                                    )
                                }
                            }
                            vlog {
                                // Path containment (F2): logged, not routed on. Recordings of real
                                // flicks from a debug build can settle a threshold (ShortSwipeContainment).
                                val bounds = _handler.keyBounds(ptr.key)
                                val keyWidth = _handler.getKeyWidth(ptr.key)
                                val inside = bounds?.let {
                                    _swipeRecognizer.pathShareInside(it.left, it.top, it.right, it.bottom, 0f, ptr.downX + dx, ptr.downY + dy)
                                } ?: Float.NaN
                                val insideMargin = bounds?.let {
                                    _swipeRecognizer.pathShareInside(it.left, it.top, it.right, it.bottom,
                                        ShortSwipeContainment.LOG_MARGIN_KEY_WIDTHS * keyWidth, ptr.downX + dx, ptr.downY + dy)
                                } ?: Float.NaN
                                String.format(
                                    java.util.Locale.ROOT,
                                    "SHORT_SWIPE_SHAPE: bend=%.2f overshoot=%.2f word=%b inside=%.2f inside+%.1fkey=%.2f",
                                    shape.bend, shape.overshoot, shape.isWordShaped,
                                    inside, ShortSwipeContainment.LOG_MARGIN_KEY_WIDTHS, insideMargin
                                )
                            }
                            if (shape.isWordShaped) {
                                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "SHORT_GESTURE->WORD: word-shaped path, committing word swipe")
                                endWordSwipe("shape")
                                clearLatched()
                                _swipeRecognizer.reset()
                                removePtr(ptr)
                                return
                            }
                        }

                        // CUSTOM MAPPING CHECK: user-defined mappings beat the layout's subkeys,
                        // and beat a STRAIGHT word candidate (customMapping_beatsAStraightWordCandidate_notAWordShapedOne),
                        // but no longer a word-shaped one (above).
                        // Convert 16-direction to 8-direction SwipeDirection
                        val swipeDir = directionToSwipeDirection(direction)
                        val keyCode = ptr.key.keys[0]?.getString() ?: ""
                        val customMapping = _customSwipeManager.getMapping(keyCode, swipeDir)

                        if (customMapping != null) {
                            // Custom mappings work even with shift active - this is intentional
                            executeCustomShortSwipe(ptr, customMapping)
                            return
                        }

                        // WORD-CANDIDATE vs FUZZ RESOLUTION: getNearestKeyAtDirection scans
                        // +/-1 of 16 directions so deliberate short swipes are forgiving of
                        // angle. But default layouts populate CORNERS densely (ne=digits,
                        // nw=symbols), so for a word-shaped gesture the fuzz almost always
                        // finds *something*: a "we" swipe tilted <22.5 degrees up reached
                        // ne="2", and a "the"-shaped gesture (end vector W) reached nw="%".
                        // Resolution: a word candidate (recognizer saw >=2 keys + min path)
                        // only accepts the EXACT-direction subkey (i=0); fuzz-only matches lose
                        // to the word fallback below. Non-candidates (single-key flicks,
                        // non-char keys e.g. backspace nw=delete_last_word) keep the full +/-1
                        // forgiveness. An "exact direction" is still a whole 45° sector, and
                        // the eight sectors cover the circle, so the shape test above has
                        // already sent every word-shaped candidate to the word.
                        var gestureValue = if (isWordCandidate) {
                            _handler.modifyKey(getKeyAtDirection(ptr.key, direction), ptr.modifiers)
                        } else {
                            // #171: the ±1 fuzz must consult the user's CUSTOM mapping at each
                            // scanned bin BEFORE that bin's default subkey. The exact-bin custom
                            // check above misses a flick whose angle noise lands one bin over
                            // (e.g. a NW flick read as W/N), and the default-only fuzz then
                            // resurrected the very default the user overrode — nondeterministic
                            // "~ or !" decided by a few degrees. Nearest bin still wins overall.
                            when (val resolved = resolveNearestShortSwipe(ptr, keyCode, direction)) {
                                is ShortSwipeResolution.Custom -> {
                                    executeCustomShortSwipe(ptr, resolved.mapping)
                                    return
                                }
                                is ShortSwipeResolution.Default -> resolved.value
                                null -> null
                            }
                        }

                        vlog {
                            String.format(
                                java.util.Locale.ROOT,
                                "SHORT_SWIPE_RESULT: dir=%d found=%s wordCandidate=%b",
                                direction, gestureValue?.toString() ?: "null", isWordCandidate
                            )
                        }

                        if (gestureValue != null) {
                            emitSubkeyValue(ptr, gestureValue, snap)
                            return
                        } else {
                            // No subkey accepted for the swipe direction (none assigned, or only a
                            // +/-1-fuzzed corner match which word candidates reject above). Fall
                            // back to a word swipe instead of dropping to a first-letter
                            // tap. This rescues compact words (e.g. "we", tilted "we", "the"-shaped
                            // gestures) swiped where no exact-direction sublabel exists. It cannot
                            // reintroduce the overshoot bug: an overshoot toward an exactly-aimed
                            // subkey takes the gestureValue != null branch above and emits the
                            // subkey. The fallback is bounded to the sub-boundary short zone
                            // because it lives inside distance <= maxDistance, and maxDistance is
                            // computed from the same short_gesture_max_distance that gates
                            // hasLeftStartingKey.
                            if (isWordCandidate) {
                                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "SHORT_GESTURE->WORD: no subkey in direction $direction, committing word swipe")
                                endWordSwipe("empty_sector")
                                clearLatched()
                                _swipeRecognizer.reset()
                                removePtr(ptr)
                                return
                            }
                            // GH #147/#87: with short swipes only, a deliberate swipe toward an
                            // empty direction of a key that HAS short swipes types nothing —
                            // typing the starting key there is exactly the "long swipe becomes
                            // a tap" complaint. A key with no short swipe at all keeps its tap,
                            // so a sloppy press on Enter or Shift is not dropped.
                            if (shortSwipesOnly && keyHasAnyShortSwipe(ptr, keyCode)) {
                                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "SHORT_SWIPES_ONLY: no subkey near direction $direction, gesture ignored")
                                trace?.resolve(GestureOutcome.IGNORED, "short_swipes_only_empty")
                                resetSwipePathFor(ptr)
                                removePtr(ptr)
                                _handler.onPointerFlagsChanged(null)
                                return
                            }
                            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "SHORT_GESTURE FAILED: getNearestKeyAtDirection returned null for direction $direction")
                        }
                    } else {
                        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "SHORT_GESTURE SKIP: distance $distance < minDistance $minDistance")
                    }
                } else {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "SHORT_GESTURE BLOCKED: short_gestures_enabled=${snap.short_gestures_enabled} " +
                        "hasLeftStartingKey=${ptr.hasLeftStartingKey} allowLeftKey=$allowLeftKey " +
                        "distance=$distance")
                }

                // RETURN-TRIP WORD RESCUE: a word whose path returns near its start ("pop",
                // "lol") ends with displacement below the short-swipe minimum, so it reaches
                // this plain-tap fallthrough even though the recognizer saw a full word path.
                // Rescue it as a word when the gesture is a word candidate (two letters
                // registered), traced at least one key width of path, and ends close to where it
                // started relative to that path. Straight gestures (taps, overshoots, flicks) have
                // displacement ~= path and can never satisfy the ratio; a tap's path is a few px
                // and fails the length test. No time threshold decides it (robustness audit
                // 2026-12-10, F4): the old `timeElapsed > tap_duration_threshold` typed `p` for a
                // "pop" drawn in under 150 ms, and for a 300 ms "pop" with the slider at 500 ms.
                if (canSwipeType && ownsPath && _swipeRecognizer.promoteWordCandidacy() &&
                    totalDistance >= keyWidth &&
                    distance < totalDistance / 2
                ) {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "RETURN_TRIP_WORD: disp=$distance path=$totalDistance time=${timeElapsed}ms -> word")
                    endWordSwipe("return_trip")
                    clearLatched()
                    _swipeRecognizer.reset()
                    removePtr(ptr)
                    return
                }

                // Regular TAP - output the key character only if it was deferred
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "TAP path: deferred=${ptr.hasFlagsAny(FLAG_P_DEFERRED_DOWN)}")
                if (ptr.hasFlagsAny(FLAG_P_DEFERRED_DOWN)) {
                    _handler.onPointerDown(ptr_value, false)
                }
                resetSwipePathFor(ptr)
            }
        }
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "After gesture block, proceeding to latched logic")
        // Log all current pointers to understand state
        val latchedPtrs = _ptrs.filter { it.hasFlagsAny(FLAG_P_LATCHED) }
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Current latched pointers: ${latchedPtrs.map { "${it.value}(flags=0x${it.flags.toString(16)})" }}")
        // REMOVED: Legacy gesture.pointer_up() call - curved gestures obsolete
        val latched = getLatched(ptr)
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "onTouchUp path: latched=$latched, ptr.flags=0x${ptr.flags.toString(16)}, isLatchable=${(ptr.flags and FLAG_P_LATCHABLE) != 0}")
        // A press that typed with another key (a chord, joinHeldModifiersToChord) is no tap on the
        // latch: it lets go of itself below, and a lock already there (caps lock) stays.
        if (latched != null && (ptr.flags and FLAG_P_LATCHABLE) != 0) { // Already latched
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Path: Already latched, latched.flags=0x${latched.flags.toString(16)}")
            removePtr(ptr) // Remove duplicate
            // Toggle lockable key, except if it's a fake pointer; a slow second tap releases it.
            if ((latched.flags and (FLAG_P_FAKE or FLAG_P_DOUBLE_TAP_LOCK)) == FLAG_P_DOUBLE_TAP_LOCK &&
                completesDoubleTap(ptr, latched)
            ) {
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Path: Locking pointer (double-tap)")
                lockPointer(latched)
            } else { // Otherwise, unlatch
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Path: Unlatching")
                // A tap on auto-capitalisation's Shift releases it, and may be the first of a
                // double tap for caps lock (completed in the branch below). A lock (the caps_lock
                // key, Ctrl lock) is a fake pointer too: a tap that releases one starts nothing.
                autocapShiftRelease = if ((latched.flags and (FLAG_P_FAKE or FLAG_P_LOCKED)) == FLAG_P_FAKE && ptr_value != null &&
                    ptr.hasFlagsAny(FLAG_P_DOUBLE_TAP_LOCK)
                ) ptr_value to now() else null
                removePtr(latched)
                _handler.onPointerUp(ptr_value, ptr.modifiers)
            }
        } else if ((ptr.flags and FLAG_P_LATCHABLE) != 0) {
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Path: Latchable key - will latch")
            // Latchable but non-special keys must clear latched.
            if ((ptr.flags and FLAG_P_CLEAR_LATCHED) != 0) {
                clearLatched()
            }
            ptr.flags = ptr.flags or FLAG_P_LATCHED
            ptr.pointerId = -1
            ptr.latchedAt = now()
            // The user's Ctrl/Alt/Meta/Fn: auto-capitalisation's Shift does not join it.
            if (isChordModifier(ptr_value)) dropAutocapShift()
            // The second tap of a double tap that began on auto-capitalisation's Shift: caps lock,
            // as a double tap on a Shift the user latched gives. Since 2026-11-23 holding Shift opens
            // its subkeys when the popover is on, so the double tap is how to lock it at a sentence
            // start (maintainer); a slower second tap is an ordinary one-shot Shift. Timed to the
            // second press, as [completesDoubleTap]; no accessibility exemption here: TalkBack and
            // Switch Access keep their old order there (off, one-shot, then a third tap locks).
            val release = autocapShiftRelease
            autocapShiftRelease = null
            if (release != null && release.first == ptr_value && ptr.hasFlagsAny(FLAG_P_DOUBLE_TAP_LOCK) &&
                ptr.pressedAt - release.second <= DOUBLE_TAP_AFTER_AUTOCAP_MS
            ) {
                lockPointer(ptr)
            } else {
                _handler.onPointerFlagsChanged(null)
            }
        } else {
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Regular key up: clearing latched, value=$ptr_value, ptrs_before=${_ptrs.size}")
            // A typed key spends the one-shot modifiers. A modifier only reaches here after a chord
            // (joinHeldModifiersToChord): the keys it typed with already spent theirs at their own
            // release, so a modifier tapped during the hold (hold Shift, tap Ctrl, lift Shift) is
            // still waiting for the next key; this release used to drop it.
            // Not announced: the release below redraws once the key has acted ([clearLatched]).
            if (ptr_value?.getKind() != KeyValue.Kind.Modifier) clearLatched(notify = false)
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "After clearLatched: ptrs_after=${_ptrs.size}")
            removePtr(ptr)
            _handler.onPointerUp(ptr_value, ptr.modifiers)
        }
    }

    fun onTouchCancel() {
        // A recorded session keeps cancelled gestures too: the cancel is data (F2 §D.4).
        for (p in _ptrs) {
            val trace = p.trace ?: continue
            p.trace = null
            trace.releaseX = p.lastX
            trace.releaseY = p.lastY
            trace.releaseTimeMs = traceTimeMs()
            trace.resolve(GestureOutcome.CANCELLED)
            finishTrace(p, trace)
        }
        _handler.onSwipeCancel()
        clear()
        // The cancelled gesture's path must not stay drawn as a trail (2026-10-30).
        _swipeRecognizer.reset()
        _handler.onPointerFlagsChanged(null)  // No haptic on cancel
    }

    /** Whether an other pointer is down on a non-special key. */
    private fun isOtherPointerDown(): Boolean {
        for (p in _ptrs) {
            val value = p.value
            if (!p.hasFlagsAny(FLAG_P_LATCHED) &&
                (value == null || !value.hasFlagsAny(KeyValue.FLAG_SPECIAL))
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Whether [ptr]'s gesture may be a word swipe, given the key it STARTED on.
     *
     * - A letter start always may ([Pointer.startsOnLetter], [KeyLetter.startsWordSwipe]).
     * - A non-letter CHARACTER start (space, digit, punctuation) is promoted only once the
     *   finger has left that key by more than `short_gesture_max_distance`
     *   ([Pointer.hasLeftStartingKey]) AND the recognizer has registered at least two letters
     *   ([ImprovedSwipeGestureRecognizer.isSwipeTyping]): the user aimed at the first letter
     *   and landed on its neighbour, so typing the space or digit instead of the word was the
     *   wrong answer (typing audit, 2026-10-08). A short flick on that key stays its subkey.
     * - Any other start never may: Backspace (the original "mb" bug), Shift and the other
     *   modifiers, Enter, Tab — they keep their own short swipes and taps.
     */
    /**
     * Whether a gesture may still turn into a word swipe while it moves: swipe typing is on,
     * "short swipes only" is off, and it started on a letter. Such a gesture never fires an
     * Event subkey mid-move (see onTouchMove); a non-letter start (space, punctuation) keeps the
     * immediate Event subkey, as only a letter start is a word swipe from its first move.
     */
    private fun mayBecomeWordSwipe(ptr: Pointer, snap: ConfigSnapshot): Boolean =
        snap.swipe_typing_enabled && !snap.short_swipes_only && ptr.startsOnLetter

    private fun mayBeWordSwipe(ptr: Pointer): Boolean {
        if (ptr.startsOnLetter) return true
        if (ptr.key.keys[0]?.getKind() != KeyValue.Kind.Char) return false
        return ptr.hasLeftStartingKey && ownsSwipePath(ptr) && _swipeRecognizer.isSwipeTyping()
    }

    /** Count active (non-latched) pointers for swipe detection. */
    private fun countActivePointers(): Int {
        var count = 0
        for (p in _ptrs) {
            if (!p.hasFlagsAny(FLAG_P_LATCHED)) {
                count++
            }
        }
        return count
    }

    fun onTouchDown(x: Float, y: Float, pointerId: Int, key: KeyboardData.Key) {
        // Ignore new presses while a sliding key is active. On some devices, ghost
        // touch events can happen while the pointer travels on top of other keys.
        if (isSliding()) {
            return
        }

        // A second finger closes an open subkey popover, as mainstream keyboards do (audit
        // 2026-10-08). Its pointer keeps FLAG_P_POPOVER_MODE with no state, so its moves select
        // nothing and its release is inert (finishSubkeyPopover with no slot: nothing typed,
        // no latch cleared). The new finger then behaves as a normal second pointer.
        for (p in _ptrs) if (p.popover != null) closeSubkeyPopover(p)

        // ARC-072 CAPTURE POINT. This is the one place a gesture reads the live config:
        // every later decision for this pointer — here, in onTouchMove, in onTouchUp and in
        // the long-press/repeat timers — reads this immutable copy, so a Config.refresh()
        // that lands mid-gesture applies from the next pointer-down instead of rewriting
        // the thresholds under a swipe already in progress. See the class KDoc for the
        // multi-touch rule (each finger captures at its own down).
        val snap = _config.snapshot
        if (countActivePointers() > 0) _handler.onSwipeCancel()

        // Initialize swipe recognizer if swipe typing OR short gestures enabled
        // Short gestures (e.g. arrow key SW/NW for home/end) also need path tracking.
        // The recognizer has ONE owner pointer (fix B, audit 2026-12-10): this pointer takes it
        // when nobody owns it, or when a letter lands while the owner is an idle character key
        // (the Space thumb of a two-thumb rollover that has not lifted yet). It used to start
        // only for the first active pointer, so such a swipe had no path at all: never a word
        // candidate, and "the" typed `%` or `t`.
        val takesSwipePath = (snap.swipe_typing_enabled || snap.short_gestures_enabled) && mayTakeSwipePath(key)
        if (takesSwipePath) {
            // v1.2.8: Capture shift state at swipe START for proper autocap after period
            // This must happen BEFORE the swipe, when autocap shift is still active
            val currentMods = getModifiers(isOtherPointerDown())
            val shiftActive = currentMods.has(KeyValue.Modifier.SHIFT)
            val shiftLocked = _handler.isShiftLocked()
            // The recognizer's thresholds for this gesture come from THIS pointer's snapshot
            // (robustness audit 2026-12-10, F8), like every other threshold of the gesture.
            _swipeRecognizer.setNextGestureThresholds(RecognizerThresholds.from(snap, unitKeyWidthPx(key)))
            _swipeRecognizer.startSwipe(
                x, y, key, shiftActive, shiftLocked,
                startTimeMs = _handler.touchPathTimeMs().takeIf { it >= 0L },
            )
            _handler.onSwipeStart(x, y, key, snap, _swipeRecognizer)
        }

        // A modifier another finger is holding applies to this key (Ctrl+C, Shift+letter).
        joinHeldModifiersToChord()

        // Don't take latched modifiers into account if an other key is pressed.
        // The other key already "own" the latched modifiers and will clear them.
        val mods = getModifiers(isOtherPointerDown())
        val value = _handler.modifyKey(key.keys[0], mods)
        // Any other key between the two taps ends a double tap begun on auto-capitalisation's Shift.
        if (autocapShiftRelease?.first != value) autocapShiftRelease = null
        val ptr = make_pointer(pointerId, key, value, x, y, mods, snap)
        ptr.pressedAt = now()
        _ptrs.add(ptr)
        // Recorded session only (Swipe Debug screen visible, its own field bound): one handler
        // call per press otherwise, which answers false.
        if (_handler.gestureTraceActive()) ptr.trace = newTrace(ptr, snap)
        if (takesSwipePath) _swipeOwner = ptr

        // CRITICAL FIX: Detect if this might be the start of a swipe gesture
        // Don't output character immediately, but DO start long press timer for key repeat
        // This allows holding space/letters to repeat while still supporting swipe typing
        // Only the recognizer's owner can become a swipe; another finger's key goes down at once.
        val firstKey = key?.keys?.get(0)
        val mightBeSwipe = snap.swipe_typing_enabled && takesSwipePath &&
            key != null && firstKey != null &&
            firstKey.getKind() == KeyValue.Kind.Char

        // Also check if this key has nav subkeys for potential TrackPoint mode
        val hasNavSubkeys = snap.keyrepeat_enabled && hasNavigationSubkeys(ptr)

        // Check if this is a backspace key for potential selection-delete mode
        val isBackspace = snap.keyrepeat_enabled && isBackspaceKey(value)

        if (mightBeSwipe || hasNavSubkeys || isBackspace) {
            ptr.flags = ptr.flags or FLAG_P_DEFERRED_DOWN
        }

        // Start long press timer for key repeat - even for potential swipe keys
        // The handleLongPress will check if swipe typing has been activated and skip repeat if so
        // This allows holding space/letters to trigger key repeat when not moving
        if (!(snap.swipe_typing_enabled && _swipeRecognizer.isSwipeTyping())) {
            startLongPress(ptr)
        }

        // Don't output character immediately when swipe typing might start,
        // when this key has nav subkeys (might enter TrackPoint mode),
        // or when this is a backspace key (might enter selection-delete mode)
        // The character/key will be output in onTouchUp if it turns out not to be a swipe/TrackPoint/selection
        // OR in handleLongPress if key repeat triggers
        if (!mightBeSwipe && !hasNavSubkeys && !isBackspace) {
            _handler.onPointerDown(value, false)
        }
    }

    /**
     * Minimum displacement (px) for a short swipe on [key] under the gesture's captured
     * [snap]. Resolves the key's actual diagonal through [_handler] and defers the
     * threshold arithmetic to [ConfigSnapshot.shortGestureMinDistancePx], which is the
     * single source of truth for every "did the finger move enough for a short swipe"
     * pre-check — three call sites previously compared px displacement against the raw
     * percent value (28 treated as 28px, ~half the intended threshold).
     */
    private fun shortGestureMinDistancePx(key: KeyboardData.Key, snap: ConfigSnapshot): Float {
        val diagonal = _handler.getKeyHypotenuse(key)
        return snap.shortGestureMinDistancePx(diagonal, oneUnitDiagonalPx(key, diagonal))
    }

    /**
     * The width (px) of a one-unit key on [key]'s keyboard: the reference of the word-candidacy
     * path `swipe_min_distance_percent` (F3). The reference key width when the handler cannot
     * measure (no layout yet).
     */
    private fun unitKeyWidthPx(key: KeyboardData.Key): Float {
        val widthPx = _handler.getKeyWidth(key)
        if (!(widthPx > 0f) || !(key.width > 0f)) return SwipeMinDistance.REFERENCE_KEY_WIDTH_PX
        return widthPx / key.width
    }

    /**
     * The diagonal [key] would have at one unit wide (same height): the reference a wide key's
     * short-swipe minimum is never capped below ([ConfigSnapshot.shortGestureMinDistancePx]).
     * A key of one unit or less, or one the handler cannot measure, is its own reference.
     */
    private fun oneUnitDiagonalPx(key: KeyboardData.Key, diagonal: Float): Float {
        if (!(key.width > 1f)) return diagonal
        val widthPx = _handler.getKeyWidth(key)
        if (!(widthPx > 0f) || !(diagonal > widthPx)) return diagonal
        val heightPx = sqrt(diagonal * diagonal - widthPx * widthPx)
        val unitWidthPx = widthPx / key.width
        return sqrt(unitWidthPx * unitWidthPx + heightPx * heightPx)
    }

    /**
     * [direction] is an int between [0] and [15] that represent 16 sections of a
     * circle, clockwise, starting at the top.
     */
    private fun getKeyAtDirection(k: KeyboardData.Key, direction: Int): KeyValue? {
        return k.keys[DIRECTION_TO_INDEX[direction]]
    }

    /**
     * Get the key nearest to [direction] that is not key0. Take care
     * of applying [_handler.modifyKey] to the selected key in the same
     * operation to be sure to treat removed keys correctly.
     * Return [null] if no key could be found in the given direction or
     * if the selected key didn't change.
     */
    private fun getNearestKeyAtDirection(ptr: Pointer, direction: Int): KeyValue? {
        // v1.2.2 FIX: Reduced from +/-3 to +/-1 (was scanning 43%, now 19% = ~67°)
        // This prevents horizontal swipes from accidentally triggering diagonal subkeys
        // when the exact direction doesn't have a key defined.
        // With ±2, direction 4 (E) - 2 = direction 2 (NE), causing 'we' swipe to trigger '2'
        // [i] is [0, -1, +1], scanning ~19% of the circle's area (3 directions = 67.5°)
        var i = 0
        while (i > -2) {  // Changed from -3 to -2 (±1 range)
            val d = (direction + i + 16) % 16
            // Don't make the difference between a key that doesn't exist and a key
            // that is removed by [_handler]. Triggers side effects.
            val k = _handler.modifyKey(getKeyAtDirection(ptr.key, d), ptr.modifiers)
            if (k != null) {
                // When the nearest key is a slider, it is only selected if it's placed
                // within 18% of the original swipe direction.
                // This reduces accidental swipes on the slider and allow typing circle
                // gestures without being interrupted by the slider.
                if (k.getKind() == KeyValue.Kind.Slider && abs(i) >= 2) {
                    i = (i.inv() shr 31) - i
                    continue
                }
                return k
            }
            i = (i.inv() shr 31) - i
        }
        return null
    }

    /**
     * Whether [ptr]'s key has a short swipe in ANY direction: a layout subkey in one of the
     * eight direction slots (after [IPointerEventHandler.modifyKey], so a subkey the handler
     * removes does not count) or a user custom mapping for [keyCode]. Used only by the
     * "short swipes only" mode (GH #147/#87) to decide between ignoring a swipe toward an
     * empty direction and keeping the tap of a key that has no short swipes at all.
     */
    private fun keyHasAnyShortSwipe(ptr: Pointer, keyCode: String): Boolean {
        for (i in 1 until ptr.key.keys.size) {
            if (_handler.modifyKey(ptr.key.keys[i], ptr.modifiers) != null) return true
        }
        return keyCode.isNotEmpty() && _customSwipeManager.getMappingsForKey(keyCode).isNotEmpty()
    }

    /**
     * Result of the fuzzed short-swipe resolution ([resolveNearestShortSwipe]): either a
     * user-defined custom mapping or a layout default subkey, whichever is nearest.
     */
    private sealed interface ShortSwipeResolution {
        class Custom(val mapping: ShortSwipeMapping) : ShortSwipeResolution
        class Default(val value: KeyValue) : ShortSwipeResolution
    }

    /**
     * Resolve a short swipe against BOTH sources with ONE scan (#171): at each of the
     * fuzzed 16-bins — exact first, then ±1, the same forgiveness and order as
     * [getNearestKeyAtDirection] — the user's custom mapping for that bin's
     * [SwipeDirection] is consulted BEFORE the layout's default subkey. Consequences:
     *  - a custom mapping always shadows the default occupying the same slot, even when
     *    angle noise put the release vector one bin over (the #171 nondeterminism);
     *  - an exact-bin default still beats a neighbor-bin custom mapping (nearest wins).
     *
     * Only used on the non-word-candidate path; word candidates keep their stricter
     * exact-bin-only resolution (see the call site).
     */
    private fun resolveNearestShortSwipe(
        ptr: Pointer,
        keyCode: String,
        direction: Int
    ): ShortSwipeResolution? {
        // Offset order 0, -1, +1 — identical to getNearestKeyAtDirection's scan.
        var i = 0
        while (i > -2) {
            val d = (direction + i + 16) % 16
            if (keyCode.isNotEmpty()) {
                val m = _customSwipeManager.getMapping(keyCode, directionToSwipeDirection(d))
                if (m != null) {
                    return ShortSwipeResolution.Custom(m)
                }
            }
            val k = _handler.modifyKey(getKeyAtDirection(ptr.key, d), ptr.modifiers)
            if (k != null) {
                // Slider distance guard kept in parity with getNearestKeyAtDirection —
                // vacuous at ±1 (abs(i) <= 1) but preserved so the two scans cannot drift
                // if the fuzz is ever widened.
                if (!(k.getKind() == KeyValue.Kind.Slider && abs(i) >= 2)) {
                    return ShortSwipeResolution.Default(k)
                }
            }
            i = (i.inv() shr 31) - i
        }
        return null
    }

    /**
     * Emit a matched custom short-swipe mapping and retire the gesture's pointer.
     * Shared by the exact-bin custom check and [resolveNearestShortSwipe]'s fuzzed match.
     */
    private fun executeCustomShortSwipe(ptr: Pointer, mapping: ShortSwipeMapping) {
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
            Log.d(
                "Pointers",
                "CUSTOM_SHORT_SWIPE: Found custom mapping for " +
                    "${mapping.keyCode}:${mapping.direction} -> ${mapping.actionType}:${mapping.actionValue}"
            )
        }
        ptr.trace?.let {
            it.resolve(GestureOutcome.CUSTOM_SHORT_SWIPE, "custom_mapping")
            it.emitted = "${mapping.actionType}:${mapping.actionValue}"
        }
        // Modifiers, dead keys, compose, timestamp/macro/slider keys only work when pressed
        // through the key pipeline (CommandRouting): emit them like a layout subkey.
        val pipelineValue = CommandRouting.keyPipelineValue(mapping)
        if (pipelineValue != null) {
            emitSubkeyValue(ptr, pipelineValue, ptr.snap)
            return
        }
        // The swipe spends the one-shot modifiers BEFORE its action, as a tap does ([onTouchUp]):
        // an action may latch Shift itself (a layout switch asks auto-capitalisation again), and
        // clearing afterwards took that Shift away. The action still gets the user's modifiers
        // through [mods], and spending them is not announced, as for a subkey ([emitSubkeyValue]):
        // announced, the app saw a latched Shift or Ctrl released before the key it applies to.
        // Auto-capitalisation's Shift is not the user's: it is released first and never turns a
        // custom Home into a selection or a custom Enter into Shift+Enter.
        val mods = userModifiers(ptr)
        clearLatched(notify = mods !== ptr.modifiers || _ptrs.any { isAutocapShift(it) })
        _handler.onCustomShortSwipe(mapping, mods)
        resetSwipePathFor(ptr)
        retireSwipedPointer(ptr)
    }

    /** [ptr]'s modifiers without a Shift that only auto-capitalisation holds. */
    private fun userModifiers(ptr: Pointer): Modifiers {
        if (!ptr.modifiers.has(KeyValue.Modifier.SHIFT)) return ptr.modifiers
        val fromUser = _ptrs.any {
            it !== ptr && !isAutocapShift(it) && it.value?.getKind() == KeyValue.Kind.Modifier &&
                it.value?.getModifier() == KeyValue.Modifier.SHIFT
        }
        return if (fromUser) ptr.modifiers else ptr.modifiers.without(KeyValue.Modifier.SHIFT)
    }

    /**
     * Remove the pointer a short swipe or popover slot was emitted from, then redraw from the
     * pointers left. [clearLatched] redraws while the swiped key is still down, and it has just
     * taken "latchable" off a pressed modifier, so a swipe on Fn with auto-capitalisation's Shift
     * latched left every key drawn in Fn's layer until the next key (Pixel, 2026-11-24).
     */
    private fun retireSwipedPointer(ptr: Pointer) {
        removePtr(ptr)
        _handler.onPointerFlagsChanged(null)
    }

    // ── Accessibility (TalkBack) short swipes ─────────────────────────────────

    /**
     * The eight short-swipe slots of [key] as a release on it would resolve them right now:
     * at each direction the user's custom mapping first (a `removed` mapping blanks the slot),
     * else the layout subkey with the current modifiers applied. This is the exact-bin rule of
     * [onTouchUp] for a single-key flick and the same [SubkeyPopoverSlots.resolve] the subkey
     * popover uses, so TalkBack's Actions menu, a real swipe and the popover always agree.
     *
     * Empty when short gestures are disabled — the actions honour that setting like swipes do.
     * Explore-by-touch consumes swipes, so these actions are a TalkBack user's only way to
     * reach them (maintainer report 2026-10-26: the clipboard pane, Ctrl south-west).
     */
    fun accessibilityShortSwipeSlots(key: KeyboardData.Key): List<PopoverSlot> {
        if (!_config.snapshot.short_gestures_enabled) return emptyList()
        return resolveShortSwipeSlots(key, getModifiers(isOtherPointerDown()))
    }

    /**
     * Run the short swipe of [key] toward [direction] for an accessibility action, as if a
     * finger had flicked that way: the slot is resolved by [accessibilityShortSwipeSlots]'s rule
     * and dispatched through the SAME [emitSubkeyValue] / [executeCustomShortSwipe] a released
     * flick uses — Shift capitalises word sublabels, latchable values latch, latched modifiers
     * are cleared afterwards, custom commands reach the executor. Only the touch tracking that
     * turns a finger path into a direction is skipped, because the direction is given.
     *
     * The synthetic pointer ([pointerId], at [x],[y]) is never added to the pointer list, so the
     * key itself is not pressed and nothing is left behind.
     *
     * @return false (nothing done) when short gestures are off, a slide is in progress, or the
     *   slot is empty.
     */
    fun performAccessibilityShortSwipe(
        key: KeyboardData.Key,
        direction: SwipeDirection,
        pointerId: Int,
        x: Float,
        y: Float,
    ): Boolean {
        if (isSliding()) return false
        val snap = _config.snapshot
        if (!snap.short_gestures_enabled) return false
        val mods = getModifiers(isOtherPointerDown())
        val slot = resolveShortSwipeSlots(key, mods).firstOrNull { it.direction == direction }
        vlog { "A11Y_SHORT_SWIPE: key=${key.keys[0]} dir=$direction slot=${slot?.let { it::class.simpleName }}" }
        val ptr = make_pointer(pointerId, key, _handler.modifyKey(key.keys[0], mods), x, y, mods, snap)
        when (slot) {
            is PopoverSlot.Default -> emitSubkeyValue(ptr, slot.value, snap)
            is PopoverSlot.Custom -> executeCustomShortSwipe(ptr, slot.mapping)
            is PopoverSlot.Empty, null -> return false
        }
        _handler.onPointerFlagsChanged(null)
        return true
    }

    /** Shared slot resolution for the accessibility listing and action (see [accessibilityShortSwipeSlots]). */
    private fun resolveShortSwipeSlots(key: KeyboardData.Key, mods: Modifiers): List<PopoverSlot> {
        // Same key code as onTouchUp's custom lookup (getMapping lowercases it).
        val keyCode = key.keys[0]?.getString() ?: ""
        return SubkeyPopoverSlots.resolve(
            defaultAt = { dir -> _handler.modifyKey(key.keys[dir.subLabelIndex], mods) },
            customAt = { dir -> if (keyCode.isEmpty()) null else _customSwipeManager.getMapping(keyCode, dir) },
        )
    }

    /**
     * Sets [Pointer.hasLeftStartingKey] once ([x], [y]) is farther than
     * `short_gesture_max_distance` (% of the key diagonal) from the TOUCH-DOWN point. It never
     * goes back to false. The boundary is a circle around wherever the finger landed, not the
     * key's edges: on a 1080 px phone it is 272 px, about 2.5 key widths, so most short words
     * ("the", "pool") never cross it and are decided at touch-up (audit 2026-12-10).
     * Called for every MOVE and for the UP position ([onTouchUp]).
     *
     * With short gestures OFF there is no short-swipe zone to protect, so the boundary is the
     * short-swipe MINIMUM instead (robustness audit 2026-12-10, F1). Before, the hidden Max
     * Distance still applied: a short word that stayed inside it ("we", "see", "pool") had no
     * word route left (the shape test and the empty-sector fallback live in the short-swipe
     * branch) and typed its first letter, 2.83 % of real word swipes at the default and 7.64 % with
     * Max Distance at 200 %. Now such a word leaves its key at the minimum and the latch (Path A)
     * or the touch-up classifier (Path B) commits it.
     */
    private fun noteDistanceFromStart(ptr: Pointer, x: Float, y: Float, snap: ConfigSnapshot) {
        if (ptr.hasLeftStartingKey) return
        val maxAllowedDistance = if (snap.short_gestures_enabled) {
            snap.shortGestureMaxDistancePx(_handler.getKeyHypotenuse(ptr.key))
        } else {
            shortGestureMinDistancePx(ptr.key, snap)
        }
        val dx = x - ptr.downX
        val dy = y - ptr.downY
        if (sqrt(dx * dx + dy * dy) > maxAllowedDistance) ptr.hasLeftStartingKey = true
    }

    fun onTouchMove(x: Float, y: Float, pointerId: Int) {
        val ptr = getPtr(pointerId) ?: return
        ptr.trace?.addPoint(x, y, traceTimeMs())

        // Update last known position
        ptr.lastX = x
        ptr.lastY = y
        ptr.farthestFromDown = maxOf(ptr.farthestFromDown, hypot(x - ptr.downX, y - ptr.downY))

        vlog {
            "onTouchMove: id=$pointerId pos=($x,$y) " +
                "hasLeftKey=${ptr.hasLeftStartingKey} " +
                "flags=${ptr.flags}"
        }

        // ARC-072: every decision below belongs to the gesture this pointer started, so it
        // reads the snapshot captured at that pointer's down event, never the live config.
        val snap = ptr.snap

        if (ptr.hasFlagsAny(FLAG_P_SLIDING)) {
            ptr.sliding?.onTouchMove(ptr, x, y)
            return
        }

        // Skip normal gesture processing if already confirmed as swipe typing
        if (ptr.hasFlagsAny(FLAG_P_SWIPE_TYPING)) {
            _handler.onSwipeMove(x, y, _swipeRecognizer)
            return
        }

        // Subkey popover: movement only moves the selection — no swipe path, slider or gesture.
        if (ptr.hasFlagsAny(FLAG_P_POPOVER_MODE)) {
            updateSubkeyPopover(ptr, x, y)
            return
        }

        // Handle TrackPoint mode: joystick-style - position tracked, timer handles repeating
        // Just update position, the handleTrackPointRepeat timer will use lastX/lastY
        if (ptr.hasFlagsAny(FLAG_P_TRACKPOINT_MODE)) {
            // Position already updated at start of onTouchMove (ptr.lastX/lastY)
            // The joystick timer continuously checks finger distance from key center
            return // Don't process other gesture logic in TrackPoint mode
        }

        // GH #190: follow-finger selection-delete — the selection is a function of where the
        // finger is, so it is recomputed here on every move. The speed-by-distance mode keeps
        // its historical path (its repeat timer reads lastX/lastY; the move falls through).
        if (ptr.hasFlagsAny(FLAG_P_SELECTION_DELETE_MODE) && snap.selection_delete_follow_finger) {
            updateFollowFingerSelection(ptr)
            return
        }

        // Track if pointer has left the starting key (for short gesture detection on UP)
        noteDistanceFromStart(ptr, x, y, snap)

        // SUBKEY CHECK: Must happen BEFORE swipe typing path collection
        // If user is swiping toward a slider or event key (e.g., cursor_left/right, switch_forward/backward),
        // handle it immediately instead of entering swipe typing mode.
        // The position in IME windows is clamped to view - adjust for edge swipes
        var adjustedY = y
        if (y == 0.0f) adjustedY = -400f
        val dx = x - ptr.downX
        val dy = adjustedY - ptr.downY
        val dist = abs(dx) + abs(dy)

        if (dist >= snap.swipe_dist_px && ptr.gesture == null) {
            // Pointer moved significantly - check for special key activation FIRST
            val a = atan2(dy, dx) + Math.PI
            val direction = ((a * 8 / Math.PI).toInt() + 12) % 16

            val subkeyValue = getNearestKeyAtDirection(ptr, direction)
            if (subkeyValue != null) {
                when (subkeyValue.getKind()) {
                    KeyValue.Kind.Slider -> {
                        // Slider key detected - enter sliding mode instead of swipe typing
                        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Slider detected at direction $direction, starting sliding mode")
                        ptr.gesture = Gesture(direction)
                        ptr.value = subkeyValue
                        ptr.flags = pointer_flags_of_kv(subkeyValue, snap)
                        startSliding(ptr, x, adjustedY, dx, dy, subkeyValue)
                        _handler.onPointerDown(subkeyValue, true)
                        return
                    }
                    // A gesture that may still be a WORD swipe (letter start, swipe typing on)
                    // leaves an Event subkey to the release, which applies the same short/long
                    // boundary as every character subkey. Firing it here hijacked words: the
                    // voice key in `a`'s corner turned every "acid"-shaped swipe into a voice
                    // press and, held, into the voice chooser dialog (maintainer 2026-10-30).
                    // A press that is repeating its key is a hold, not a gesture ([Pointer.repeating]).
                    KeyValue.Kind.Event -> if (!ptr.repeating && !mayBecomeWordSwipe(ptr, snap)) {
                        // Event key detected (e.g., switch_forward, switch_backward)
                        // Trigger immediately and prevent swipe typing from intercepting
                        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "Event key detected at direction $direction: ${subkeyValue.getEvent()}")
                        ptr.gesture = Gesture(direction)
                        ptr.value = subkeyValue
                        ptr.flags = pointer_flags_of_kv(subkeyValue, snap)
                        // The gesture is decided: drop the path so no swipe trail outlives it.
                        resetSwipePathFor(ptr)
                        _handler.onPointerDown(subkeyValue, true)
                        return
                    }
                    else -> {
                        // Other key types (including Keyevent nav keys) - let short gesture handling in onTouchUp handle them
                    }
                }
            }
        }

        // A repeating key's finger draws no path and latches no word (its slider, above, still
        // starts: that is how a held Space becomes the cursor slider with repeat for all keys).
        if (ptr.repeating) return

        // Path collection for the recognizer's owner (and the word latch), shared with the
        // MotionEvent history samples ([onTouchMoveHistorical]).
        if (collectSwipePath(ptr, x, y, snap)) {
            // Skip normal gesture processing while tracking potential swipe
            return
        }

        // SIMPLIFIED: Legacy curved gesture system removed.
        // Swipe-to-corner gestures now handled in onTouchUp for unified logic.
        // Slider mode handled earlier (before swipe typing path collection).
    }

    /**
     * Feeds ([x], [y]) to the swipe recognizer when [ptr] owns it and its gesture may still be a
     * word or a short swipe, and latches a confirmed word (Path A). Returns whether the sample was
     * collected. Shared by [onTouchMove] and [onTouchMoveHistorical].
     */
    private fun collectSwipePath(ptr: Pointer, x: Float, y: Float, snap: ConfigSnapshot): Boolean {
        // CRITICAL: For potential swipe typing, ALWAYS track path during movement
        // Short gesture detection should only happen on touch UP, not during MOVE
        // Also collect path for short gestures on non-Char keys (backspace, ctrl, etc.)
        // Use countActivePointers() to handle latched modifiers (Shift) correctly
        // NOTE: Keys with nav subkeys CAN have short gestures (e.g., SE for page_down)
        // TrackPoint mode only activates on HOLD, not short swipe
        val ptrValue = ptr.value
        // Only the recognizer's owner feeds it (fix B): a second finger going down no longer
        // stops the swiping finger's path, and a second finger's moves never join it.
        val ownsPath = ownsSwipePath(ptr)
        // Path collection follows the historical Char-key rule (space, digits and punctuation
        // included): the recognizer must see a sloppy non-letter start's path for it to be
        // promoted. The LATCH below applies the start-key rule (mayBeWordSwipe).
        val isSwipeTypingKey = snap.swipe_typing_enabled && ownsPath &&
            ptrValue != null && ptrValue.getKind() == KeyValue.Kind.Char
        val isShortGestureKey = snap.short_gestures_enabled && ownsPath && ptrValue != null
        // A gesture already decided as an Event subkey (ptr.gesture set above) collects nothing:
        // its path would only redraw a trail for a word that can no longer happen.
        val shouldCollectPath = (isSwipeTypingKey || isShortGestureKey) && ptr.gesture == null

        vlog {
            "Path collection check: " +
                "swipeEnabled=${snap.swipe_typing_enabled} " +
                "shortGesturesEnabled=${snap.short_gestures_enabled} " +
                "ptrsSize=${_ptrs.size} " +
                "hasValue=${ptrValue != null} " +
                "isChar=${ptrValue != null && ptrValue.getKind() == KeyValue.Kind.Char} " +
                "shouldCollect=$shouldCollectPath"
        }

        if (shouldCollectPath) {
            // Track swipe movement for path collection
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "onTouchMove: collecting point ($x, $y) for potential swipe")
            _handler.onSwipeMove(x, y, _swipeRecognizer)

            // Check if this has become a confirmed multi-key swipe typing gesture.
            // The recognizer's isSwipeTyping() only requires >=2 keys + swipe_min_distance
            // of PATH, which a short directional swipe that merely overshoots into an
            // adjacent letter can satisfy at ~half a key-width of displacement. Committing
            // to a word there bypassed the short/long boundary entirely (the overshoot bug).
            // Gate the commit on hasLeftStartingKey so Path A honors the SAME single
            // displacement threshold (short_gesture_max_distance, % of key diagonal) that
            // Path B's GestureClassifier uses. Sub-threshold overshoots fall through to the
            // touch-up short-gesture decision instead of latching a word mid-gesture.
            // swipe_typing_enabled must gate the latch too: the recognizer tracks paths
            // whenever short gestures are enabled, so without this check a letters gesture
            // could latch FLAG_P_SWIPE_TYPING with swipe typing OFF and then be excluded
            // from BOTH the completion path (:163 requires the setting) and the touch-up
            // gesture block (flag exclusion).
            // isSwipeTypingKey + mayBeWordSwipe gate it on the START key (Seeker 2026-10-07): a
            // short-gesture key such as Backspace also collects its path here, and the
            // recognizer reports isSwipeTyping() once the finger has crossed two letters —
            // without this check a swipe-left from Backspace over m/n/b typed "mb".
            if (isSwipeTypingKey && !snap.short_swipes_only && _swipeRecognizer.isSwipeTyping() &&
                ptr.hasLeftStartingKey && mayBeWordSwipe(ptr)
            ) {
                ptr.flags = ptr.flags or FLAG_P_SWIPE_TYPING
                stopLongPress(ptr)
            }

            return true
        }
        return false
    }

    /**
     * A HISTORICAL sample of [pointerId]'s current MOVE event (`MotionEvent.getHistoricalX/Y`,
     * robustness audit 2026-12-10, F13). Android batches touch samples to the display frame: a
     * 240 Hz panel on a 120 Hz display delivers half its samples as history, and after a
     * main-thread stall the missed samples arrive as the history of one event. They were dropped,
     * so the path cut corners and a key crossed during a stall never registered.
     *
     * Only path collection uses them (the recognizer owner's path, the farthest-distance record of
     * a hold, the short/long boundary and the word latch); the slider, the Event subkeys, the
     * popover and TrackPoint see the event's current sample only ([onTouchMove] follows). The
     * caller ([Keyboard2View]) gives the recognizer each sample's own time.
     */
    fun onTouchMoveHistorical(x: Float, y: Float, pointerId: Int) {
        val ptr = getPtr(pointerId) ?: return
        // Raw samples whatever the pointer's mode, so a recorded trace is the whole path.
        ptr.trace?.addPoint(x, y, traceTimeMs())
        if (ptr.hasFlagsAny(FLAG_P_SLIDING or FLAG_P_POPOVER_MODE or FLAG_P_TRACKPOINT_MODE or FLAG_P_SELECTION_DELETE_MODE)) return
        ptr.farthestFromDown = maxOf(ptr.farthestFromDown, hypot(x - ptr.downX, y - ptr.downY))
        if (!ownsSwipePath(ptr)) return
        val snap = ptr.snap
        if (ptr.hasFlagsAny(FLAG_P_SWIPE_TYPING)) {
            _handler.onSwipeMove(x, y, _swipeRecognizer)
            return
        }
        if (ptr.gesture != null || ptr.repeating) return
        noteDistanceFromStart(ptr, x, y, snap)
        collectSwipePath(ptr, x, y, snap)
    }

    // Pointers management

    private fun getPtr(pointerId: Int): Pointer? {
        for (p in _ptrs) {
            if (p.pointerId == pointerId) {
                return p
            }
        }
        return null
    }

    private fun removePtr(ptr: Pointer) {
        _ptrs.remove(ptr)
        if (ptr === _swipeOwner) _swipeOwner = null
    }

    /**
     * The pointer whose gesture the shared [_swipeRecognizer] is tracking (fix B, audit
     * 2026-12-10), or null when it is no longer down (removed, or latched: a tapped Shift stays
     * in [_ptrs] with pointerId -1).
     */
    private fun swipeOwner(): Pointer? {
        val owner = _swipeOwner ?: return null
        if (owner.hasFlagsAny(FLAG_P_LATCHED) || _ptrs.none { it === owner }) {
            _swipeOwner = null
            return null
        }
        return owner
    }

    /** Whether [ptr] owns the recognizer: only then may it read the path or its candidacy. */
    private fun ownsSwipePath(ptr: Pointer): Boolean = swipeOwner() === ptr

    /**
     * Resets the recognizer when [ptr] owns it, or nobody does. A finger that never owned it
     * (a tap while another finger swipes) must not wipe the other finger's path.
     */
    private fun resetSwipePathFor(ptr: Pointer) {
        val owner = swipeOwner()
        if (owner == null || owner === ptr) _swipeRecognizer.reset()
    }

    /**
     * Whether a pointer going down on [key] takes the recognizer. Always when nobody owns it.
     * Otherwise only a LETTER start may take it, and only from an owner that is idle: a
     * character key (Space, punctuation, a letter) not swipe typing, not decided as a gesture,
     * and still within the short-swipe minimum of where it landed. That is a thumb that tapped
     * and has not lifted yet; the new finger's swipe is the one that needs the path. An owner
     * that is moving, swipe typing, or a modifier/action key keeps it, so a finger that brushes
     * the keyboard mid-swipe cannot take the swipe's path and a held Shift+tap stays a chord.
     */
    private fun mayTakeSwipePath(key: KeyboardData.Key): Boolean {
        val owner = swipeOwner() ?: return true
        if (!KeyLetter.startsWordSwipe(key)) return false
        if (owner.value?.getKind() != KeyValue.Kind.Char) return false
        if (owner.gesture != null || owner.hasFlagsAny(FLAG_P_SWIPE_TYPING or FLAG_P_SLIDING or FLAG_P_POPOVER_MODE) ||
            _swipeRecognizer.isSwipeTyping()
        ) return false
        val dx = owner.lastX - owner.downX
        val dy = owner.lastY - owner.downY
        return sqrt(dx * dx + dy * dy) < shortGestureMinDistancePx(owner.key, owner.snap)
    }

    private fun getLatched(target: Pointer): Pointer? {
        return getLatched(target.key, target.value)
    }

    private fun getLatched(k: KeyboardData.Key, v: KeyValue?): Pointer? {
        if (v == null) {
            return null
        }
        for (p in _ptrs) {
            if (p.key == k && p.hasFlagsAny(FLAG_P_LATCHED) &&
                p.value != null && p.value == v
            ) {
                return p
            }
        }
        return null
    }

    /**
     * Clears all latched (but not locked) modifier pointers.
     * Called after swipe word insertion to clear shift state.
     * Internal visibility allows Keyboard2View to expose it.
     *
     * [notify] = false when the caller releases a key right after
     * ([IPointerEventHandler.onPointerUp], which updates the modifiers once the key has acted).
     * Announced before that release, the cleared modifiers reached the editor first: the view
     * sent a latched Ctrl's UP, then the key's own up pressed Ctrl again around itself, so Ctrl
     * then `a` gave the app Ctrl down, Ctrl UP, Ctrl DOWN, a down, a up, Ctrl up (r50 F7c, Chrome
     * key-event log, Saga 2026-12-03; LatchedModifierChordEventOrderTest).
     */
    internal fun clearLatched(notify: Boolean = true) {
        var clearedCount = 0
        for (i in _ptrs.size - 1 downTo 0) {
            val ptr = _ptrs[i]
            // Latched and not locked, remove
            if (ptr.hasFlagsAny(FLAG_P_LATCHED) && (ptr.flags and FLAG_P_LOCKED) == 0) {
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "clearLatched: removing latched key ${ptr.value} (flags=0x${ptr.flags.toString(16)})")
                _ptrs.removeAt(i)
                clearedCount++
            } else if ((ptr.flags and FLAG_P_LATCHABLE) != 0) {
                // Not latched but pressed, don't latch once released and stop long press.
                ptr.flags = ptr.flags and FLAG_P_LATCHABLE.inv()
            }
        }
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "clearLatched: cleared $clearedCount pointers, remaining=${_ptrs.size}")
        // Notify handler to update keyboard view when modifiers change
        if (notify && clearedCount > 0) {
            _handler.onPointerFlagsChanged(null)
        }
    }

    /**
     * Another key is going down: modifiers held down by other fingers (pressed, not latched) apply
     * to it and to every key pressed until they are lifted, as on a hardware keyboard (Ctrl+C,
     * Shift+letter, a fast typist's Shift still down as the next letter lands). Each joins the
     * chord: it is no longer latchable, so its release only lets go of it ([onTouchUp]); its hold
     * can no longer lock it or open its subkeys ([handleLongPress], [isSubkeyPopoverKey]); and
     * [getModifiers] counts it from now on (its v1.2.2 exclusion is for a modifier touched alone).
     * [clearLatched] does the same to a pressed modifier, but only at the chorded key's release,
     * too late for that key: holding a modifier while tapping another key skipped the first key
     * (maintainer 2026-11-23). Dead keys are modifiers too (hold ´ and tap e for é).
     */
    private fun joinHeldModifiersToChord() {
        var joined = false
        for (p in _ptrs) {
            if (p.pointerId < 0 || p.hasFlagsAny(FLAG_P_LATCHED) || (p.flags and FLAG_P_LATCHABLE) == 0) continue
            if (p.value?.getKind() != KeyValue.Kind.Modifier) continue
            p.flags = p.flags and FLAG_P_LATCHABLE.inv()
            stopLongPress(p)
            joined = true
        }
        // Redraw (capitals while Shift is held) and let the IME send the modifier's own key down now.
        if (joined) _handler.onPointerFlagsChanged(null)
    }

    /**
     * Whether [second], a tap on the modifier [latched] holds, completes a double tap: it was
     * pressed within [DOUBLE_TAP_LOCK_MS] of the tap that latched it, as in other keyboards. A
     * slower one releases the modifier (maintainer 2026-11-23: every second tap used to lock, so
     * cancelling a mistaken Ctrl took a third tap). Any second activation counts under TalkBack and
     * for an accessibility click ([ACCESSIBILITY_POINTER_ID]: TalkBack, Switch Access, Voice
     * Access), which cannot tap twice in a fraction of a second.
     */
    private fun completesDoubleTap(second: Pointer, latched: Pointer): Boolean =
        second.pointerId == ACCESSIBILITY_POINTER_ID || _handler.isTouchExplorationEnabled() ||
            second.pressedAt - latched.latchedAt <= DOUBLE_TAP_LOCK_MS

    /** Make a pointer into the locked state. */
    private fun lockPointer(ptr: Pointer, hapticEvent: HapticEvent? = null) {
        ptr.flags = (ptr.flags and FLAG_P_DOUBLE_TAP_LOCK.inv()) or FLAG_P_LOCKED
        _handler.onPointerFlagsChanged(hapticEvent)
    }

    internal fun isSliding(): Boolean {
        for (ptr in _ptrs) {
            if (ptr.hasFlagsAny(FLAG_P_SLIDING)) {
                return true
            }
        }
        return false
    }

    // Key repeat

    /** Message from [_longpress_handler]. */
    override fun handleMessage(msg: Message): Boolean {
        for (ptr in _ptrs) {
            if (ptr.timeoutWhat == msg.what) {
                handleLongPress(ptr)
                return true
            }
            // Handle TrackPoint joystick repeat
            if (ptr.trackpointWhat == msg.what) {
                handleTrackPointRepeat(ptr)
                return true
            }
            // Handle selection-delete repeat (Shift+Arrow for text selection)
            if (ptr.selectionDeleteWhat == msg.what) {
                handleSelectionDeleteRepeat(ptr)
                return true
            }
            // Subkey popover: the finger rested on one assigned slot for the dwell time
            val popover = ptr.popover
            if (popover != null && popover.dwellWhat == msg.what) {
                onSubkeyPopoverDwell(ptr, popover)
                return true
            }
        }
        return false
    }

    private fun startLongPress(ptr: Pointer) {
        val what = uniqueTimeoutWhat++
        ptr.timeoutWhat = what
        _longpress_handler.sendEmptyMessageDelayed(what, ptr.snap.longPressTimeout.toLong())
    }

    private fun stopLongPress(ptr: Pointer) {
        _longpress_handler.removeMessages(ptr.timeoutWhat)
    }

    private fun restartLongPress(ptr: Pointer) {
        stopLongPress(ptr)
        startLongPress(ptr)
    }

    // TrackPoint joystick repeat handling

    private fun startTrackPointRepeat(ptr: Pointer) {
        val what = uniqueTimeoutWhat++
        ptr.trackpointWhat = what
        // Start with a short initial delay
        _longpress_handler.sendEmptyMessageDelayed(what, TRACKPOINT_INITIAL_DELAY)
    }

    private fun stopTrackPointRepeat(ptr: Pointer) {
        _longpress_handler.removeMessages(ptr.trackpointWhat)
    }

    // Selection-delete mode timing functions

    private fun startSelectionDeleteRepeat(ptr: Pointer) {
        val what = uniqueTimeoutWhat++
        ptr.selectionDeleteWhat = what
        // Use same initial delay as TrackPoint for consistency
        _longpress_handler.sendEmptyMessageDelayed(what, TRACKPOINT_INITIAL_DELAY)
    }

    private fun stopSelectionDeleteRepeat(ptr: Pointer) {
        _longpress_handler.removeMessages(ptr.selectionDeleteWhat)
    }

    /** Handle selection-delete repeat - send Shift+Arrow keys to extend selection.
     *  Works like TrackPoint joystick: X and Y axes tracked independently.
     *  Supports diagonal selection (both horizontal and vertical in same cycle).
     *  Vertical movement has larger dead zone and slower speed (configurable).
     */
    private fun handleSelectionDeleteRepeat(ptr: Pointer) {
        if (!ptr.hasFlagsAny(FLAG_P_SELECTION_DELETE_MODE)) {
            return
        }

        // Calculate X and Y distances from activation center (like TrackPoint)
        val dx = ptr.lastX - ptr.keyCenterX
        val dy = ptr.lastY - ptr.keyCenterY
        val absDx = abs(dx)
        val absDy = abs(dy)

        // Get key dimensions for thresholds
        val keyHypotenuse = _handler.getKeyHypotenuse(ptr.key)
        // Approximate key height from hypotenuse (typical keyboard keys are wider than tall)
        val keyHeight = keyHypotenuse * 0.7f
        val maxDistance = keyHypotenuse * 0.5f

        // Vertical dead zone is configurable (% of key height)
        val verticalDeadZone = keyHeight * (ptr.snap.selection_delete_vertical_threshold / 100.0f)

        // Create modifiers with SHIFT for selection
        val shiftMod = KeyValue.makeInternalModifier(KeyValue.Modifier.SHIFT)
        val shiftedMods = ptr.modifiers.with_extra_mod(shiftMod)

        // Track movement for delay calculation
        var movedHorizontal = false
        var movedVertical = false
        var maxHorizNormalizedDist = 0f
        var maxVertNormalizedDist = 0f

        // Check horizontal movement (X axis) - select left/right
        // Uses standard TrackPoint dead zone for responsive horizontal selection
        if (absDx > TRACKPOINT_DEAD_ZONE) {
            val arrowKeyCode = if (dx > 0) {
                android.view.KeyEvent.KEYCODE_DPAD_RIGHT
            } else {
                android.view.KeyEvent.KEYCODE_DPAD_LEFT
            }
            // Symbol codes from KeyValue.kt: left=0xE008, right=0xE006
            val symbolCode = if (dx > 0) 0xE006 else 0xE008
            val arrowKey = KeyValue.keyeventKey(symbolCode, arrowKeyCode, 0)

            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "SELECTION_DELETE: X axis Shift+${if (dx > 0) "Right" else "Left"}, dx=$dx")

            _handler.onPointerDown(arrowKey, false)
            _handler.onPointerUp(arrowKey, shiftedMods)
            movedHorizontal = true
            maxHorizNormalizedDist = min(absDx / maxDistance, 1.0f)
        }

        // Check vertical movement (Y axis) - select up/down (line-by-line)
        // Uses larger configurable dead zone to prevent accidental line selection
        if (absDy > verticalDeadZone) {
            val arrowKeyCode = if (dy > 0) {
                android.view.KeyEvent.KEYCODE_DPAD_DOWN
            } else {
                android.view.KeyEvent.KEYCODE_DPAD_UP
            }
            // Symbol codes from KeyValue.kt: up=0xE005, down=0xE007
            val symbolCode = if (dy > 0) 0xE007 else 0xE005
            val arrowKey = KeyValue.keyeventKey(symbolCode, arrowKeyCode, 0)

            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "SELECTION_DELETE: Y axis Shift+${if (dy > 0) "Down" else "Up"}, dy=$dy (threshold=$verticalDeadZone)")

            _handler.onPointerDown(arrowKey, false)
            _handler.onPointerUp(arrowKey, shiftedMods)
            movedVertical = true
            maxVertNormalizedDist = min((absDy - verticalDeadZone) / (maxDistance - verticalDeadZone), 1.0f)
        }

        // Calculate repeat delay
        // Horizontal: standard speed based on distance
        // Vertical: slower speed using configurable multiplier
        val repeatDelay = when {
            movedHorizontal && movedVertical -> {
                // Both axes moved - use faster of the two (horizontal dominates)
                val horizDelay = TRACKPOINT_MAX_DELAY - (maxHorizNormalizedDist * (TRACKPOINT_MAX_DELAY - TRACKPOINT_MIN_DELAY))
                val vertDelay = (TRACKPOINT_MAX_DELAY - (maxVertNormalizedDist * (TRACKPOINT_MAX_DELAY - TRACKPOINT_MIN_DELAY))) / ptr.snap.selection_delete_vertical_speed
                minOf(horizDelay, vertDelay).toLong()
            }
            movedHorizontal -> {
                // Horizontal only - standard speed
                (TRACKPOINT_MAX_DELAY - (maxHorizNormalizedDist * (TRACKPOINT_MAX_DELAY - TRACKPOINT_MIN_DELAY))).toLong()
            }
            movedVertical -> {
                // Vertical only - slower speed using multiplier (lower multiplier = slower)
                ((TRACKPOINT_MAX_DELAY - (maxVertNormalizedDist * (TRACKPOINT_MAX_DELAY - TRACKPOINT_MIN_DELAY))) / ptr.snap.selection_delete_vertical_speed).toLong()
            }
            else -> {
                // Finger is in dead zone - check again after a short delay
                TRACKPOINT_MAX_DELAY
            }
        }

        // Schedule next repeat
        val what = uniqueTimeoutWhat++
        ptr.selectionDeleteWhat = what
        _longpress_handler.sendEmptyMessageDelayed(what, repeatDelay)
    }

    /**
     * GH #190: follow-finger (position-proportional) selection for backspace swipe+hold.
     *
     * The selection's extent is a pure function of the finger's offset from the activation
     * point ([Pointer.keyCenterX]/[Pointer.keyCenterY], set when selection mode began):
     *  - horizontal: `trunc(dx / step)` characters, signed (right positive), where `step` is
     *    [ConfigSnapshot.selection_delete_step_px];
     *  - vertical: zero inside the vertical dead zone (the same
     *    `selection_delete_vertical_threshold` % of key height the speed mode uses), then one
     *    line as soon as the finger leaves it and one more per further key height.
     *
     * The pointer remembers how many Shift+arrow steps it has already sent on each axis, so
     * only the difference to the new target is sent: moving further extends the selection,
     * moving back sends the opposite Shift+arrow and shrinks it. Release is unchanged from
     * the speed mode — [onTouchUp] sends one DEL, which deletes the selection.
     */
    private fun updateFollowFingerSelection(ptr: Pointer) {
        val snap = ptr.snap
        val keyHypotenuse = _handler.getKeyHypotenuse(ptr.key)
        // Same key-height approximation as handleSelectionDeleteRepeat.
        val keyHeight = keyHypotenuse * 0.7f
        val verticalDeadZone = keyHeight * (snap.selection_delete_vertical_threshold / 100.0f)

        val targetX = followFingerSteps(ptr.lastX - ptr.keyCenterX, snap.selection_delete_step_px)
        val dy = ptr.lastY - ptr.keyCenterY
        val targetY = followFingerLines(dy, verticalDeadZone, keyHeight)

        val shiftedMods = ptr.modifiers.with_extra_mod(
            KeyValue.makeInternalModifier(KeyValue.Modifier.SHIFT)
        )
        // Horizontal first: within one line the character steps are what the user watches.
        ptr.selectionStepsX = sendSelectionSteps(
            ptr.selectionStepsX, targetX, shiftedMods,
            positive = SELECTION_ARROW_RIGHT, negative = SELECTION_ARROW_LEFT
        )
        ptr.selectionStepsY = sendSelectionSteps(
            ptr.selectionStepsY, targetY, shiftedMods,
            positive = SELECTION_ARROW_DOWN, negative = SELECTION_ARROW_UP
        )
    }

    /**
     * Send `target - current` Shift+arrow presses (the [positive] arrow when the difference is
     * positive, [negative] otherwise) and return the new sent-step count, i.e. [target].
     */
    private fun sendSelectionSteps(
        current: Int,
        target: Int,
        shiftedMods: Modifiers,
        positive: KeyValue,
        negative: KeyValue
    ): Int {
        val delta = target - current
        if (delta == 0) return current
        val arrow = if (delta > 0) positive else negative
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "SELECTION_DELETE follow-finger: ${abs(delta)}x ${arrow.getKeyevent()} ($current -> $target)")
        repeat(abs(delta)) {
            _handler.onPointerDown(arrow, false)
            _handler.onPointerUp(arrow, shiftedMods)
        }
        return target
    }

    /** Handle TrackPoint joystick repeat - send nav keys based on X and Y distance from key center independently.
     *  Supports diagonal movement: if finger is in NE, both up AND right keys fire.
     *  Speed on each axis is proportional to distance on that axis.
     */
    private fun handleTrackPointRepeat(ptr: Pointer) {
        if (!ptr.hasFlagsAny(FLAG_P_TRACKPOINT_MODE)) {
            return
        }

        // Calculate X and Y distances from key center independently
        val dx = ptr.lastX - ptr.keyCenterX
        val dy = ptr.lastY - ptr.keyCenterY
        val absDx = abs(dx)
        val absDy = abs(dy)

        // Get key size for normalization
        val keyHypotenuse = _handler.getKeyHypotenuse(ptr.key)
        val maxDistance = keyHypotenuse * 0.5f  // Half of diagonal is edge from center

        // Track if any movement happened
        var moved = false
        var maxNormalizedDist = 0f

        // Check horizontal movement (X axis)
        if (absDx > TRACKPOINT_DEAD_ZONE) {
            // Get left or right nav key from subkeys
            val key = ptr.key
            val horizKey = if (dx > 0) {
                // Moving right - key[6] is East
                _handler.modifyKey(key.keys[6], ptr.modifiers)
            } else {
                // Moving left - key[5] is West
                _handler.modifyKey(key.keys[5], ptr.modifiers)
            }

            if (horizKey != null && isNavigationKey(horizKey)) {
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "TRACKPOINT: X move ${if (dx > 0) "right" else "left"}, dx=$dx")
                _handler.onPointerDown(horizKey, false)
                _handler.onPointerUp(horizKey, ptr.modifiers)
                moved = true
                maxNormalizedDist = maxOf(maxNormalizedDist, min(absDx / maxDistance, 1.0f))
            }
        }

        // Check vertical movement (Y axis)
        if (absDy > TRACKPOINT_DEAD_ZONE) {
            // Get up or down nav key from subkeys
            val key = ptr.key
            val vertKey = if (dy > 0) {
                // Moving down - key[8] is South
                _handler.modifyKey(key.keys[8], ptr.modifiers)
            } else {
                // Moving up - key[7] is North
                _handler.modifyKey(key.keys[7], ptr.modifiers)
            }

            if (vertKey != null && isNavigationKey(vertKey)) {
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "TRACKPOINT: Y move ${if (dy > 0) "down" else "up"}, dy=$dy")
                _handler.onPointerDown(vertKey, false)
                _handler.onPointerUp(vertKey, ptr.modifiers)
                moved = true
                maxNormalizedDist = maxOf(maxNormalizedDist, min(absDy / maxDistance, 1.0f))
            }
        }

        // Calculate repeat delay based on maximum displacement on either axis
        val repeatDelay = if (moved) {
            // Delay ranges from TRACKPOINT_MAX_DELAY (at dead zone) to TRACKPOINT_MIN_DELAY (at edge)
            (TRACKPOINT_MAX_DELAY - (maxNormalizedDist * (TRACKPOINT_MAX_DELAY - TRACKPOINT_MIN_DELAY))).toLong()
        } else {
            // Finger is in dead zone - check again after a short delay
            TRACKPOINT_MAX_DELAY
        }

        // Schedule next repeat
        val what = uniqueTimeoutWhat++
        ptr.trackpointWhat = what
        _longpress_handler.sendEmptyMessageDelayed(what, repeatDelay)
    }

    /** A pointer is long pressing. */
    private fun handleLongPress(ptr: Pointer) {
        ptr.trace?.longPressFired = true
        // Skip if already in TrackPoint mode (movement handled in onTouchMove)
        if (ptr.hasFlagsAny(FLAG_P_TRACKPOINT_MODE)) {
            return
        }

        // Skip if pointer entered swipe typing mode (moved significantly)
        if (ptr.hasFlagsAny(FLAG_P_SWIPE_TYPING)) {
            return
        }

        // For deferred keys (potential swipes), check if user has moved beyond small threshold
        val dx = ptr.lastX - ptr.downX
        val dy = ptr.lastY - ptr.downY
        val movementDist = kotlin.math.sqrt(dx * dx + dy * dy)

        // The repeat/TrackPoint/selection decisions belong to the press that is already in
        // flight, so they read the configuration captured when that press began.
        val snap = ptr.snap

        val isBackspace = isBackspaceKey(ptr.value)
        if (ptr.hasFlagsAny(FLAG_P_DEFERRED_DOWN)) {
            val hasNavSubkeys = hasNavigationSubkeys(ptr)

            // TrackPoint mode: If key has nav subkeys and long press fires, ALWAYS enter TrackPoint
            // This allows: quick swipe+release = short gesture, hold past longPressTimeout = TrackPoint
            // Movement doesn't prevent TrackPoint - user can move finger then hold to activate
            if (snap.keyrepeat_enabled && hasNavSubkeys) {
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "TRACKPOINT: Entering TrackPoint mode for key with nav subkeys ${ptr.value}, movement=$movementDist")
                ptr.flags = (ptr.flags and FLAG_P_DEFERRED_DOWN.inv()) or FLAG_P_TRACKPOINT_MODE
                // Store CURRENT finger position as joystick center (not initial touch point)
                // This allows user to move finger to comfortable position before TrackPoint activates
                ptr.keyCenterX = ptr.lastX
                ptr.keyCenterY = ptr.lastY
                // Vibrate to indicate TrackPoint mode activation
                _handler.onPointerFlagsChanged(HapticEvent.TRACKPOINT_ACTIVATE)
                // Start joystick repeat timer - will continuously check finger position
                startTrackPointRepeat(ptr)
                return
            }

            // Selection-delete mode: For backspace, check if user did a short swipe + hold
            // Short swipe + hold → selection mode (Shift+arrows)
            // No movement + hold → normal key repeat
            if (snap.keyrepeat_enabled && isBackspace) {
                // (short_gesture_min_distance is % of key diagonal — convert, don't compare raw)
                if (movementDist >= shortGestureMinDistancePx(ptr.key, snap)) {
                    // User did a short swipe then held - enter selection-delete mode
                    // Determine direction based on horizontal movement (left/right selection)
                    val direction = if (dx > 0) 1 else -1  // 1 = right, -1 = left
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "SELECTION_DELETE: Entering selection mode, direction=${if (direction > 0) "right" else "left"}, movement=$movementDist")
                    ptr.flags = (ptr.flags and FLAG_P_DEFERRED_DOWN.inv()) or FLAG_P_SELECTION_DELETE_MODE
                    ptr.selectionDirection = direction
                    // Store current position as reference for speed calculation
                    ptr.keyCenterX = ptr.lastX
                    ptr.keyCenterY = ptr.lastY
                    // Vibrate to indicate selection mode activation
                    _handler.onPointerFlagsChanged(HapticEvent.TRACKPOINT_ACTIVATE)
                    if (snap.selection_delete_follow_finger) {
                        // GH #190: follow-finger mode has no timer — every MOVE recomputes the
                        // selection from the finger's travel ([updateFollowFingerSelection]).
                        ptr.selectionStepsX = 0
                        ptr.selectionStepsY = 0
                    } else {
                        // Start selection repeat timer (speed-by-distance joystick)
                        startSelectionDeleteRepeat(ptr)
                    }
                    return
                }
                // No significant movement - fall through to normal key repeat handling below
            }

        }

        // ONE definition of a hold for every key (robustness audit 2026-12-10, F7): the finger
        // stayed within the stillness radius of the touch-down point for the whole timeout. The
        // timer used to look only at where the finger was when it fired, and only for deferred
        // keys: a slow return-trip word ("pop") back on `p` at 600 ms opened the popover over a
        // finished word path (or, with key repeat for all keys, typed `p`, repeated it, then the
        // word), and with swipe typing off a slow corner flick repeated its letter while the finger
        // travelled. A finger that moved and came back is a gesture, not a hold. Backspace keeps its
        // own rule (moved past the short-swipe minimum = selection mode, above; otherwise repeat),
        // as does TrackPoint (above), whose activation is about movement by design.
        // (The current position is folded in for a pointer whose moves were not seen.)
        // The test decides whether a press IS a hold; it does not end a repeat already running
        // (change audit 2026-12-18, finding 1: re-tested on every fire, a 1.3 mm finger roll
        // ended the repeat for good). A running repeat stops on a deliberate slide instead: the
        // finger now a short-swipe distance from where it landed.
        if (!isBackspace) {
            if (ptr.repeating) {
                if (movementDist >= shortGestureMinDistancePx(ptr.key, snap)) return
            } else if (maxOf(ptr.farthestFromDown, movementDist) > snap.hold_stillness_px) {
                return
            }
        }

        // GH #147/#87: with short swipes only, a finger that has travelled a short-swipe
        // distance is a short swipe in progress, resolved at release — holding it must not
        // lock, remap or key-repeat the starting key meanwhile.
        if (snap.short_swipes_only && movementDist >= shortGestureMinDistancePx(ptr.key, snap)) {
            return
        }

        // Hold-then-select subkey popover: replaces key repeat on the keys it applies to.
        // The stillness test above already holds for every key the popover opens on.
        if (snap.subkey_popover_enabled && tryOpenSubkeyPopover(ptr, snap)) {
            ptr.trace?.popoverOpened = true
            return
        }

        // Long press toggle lock on modifiers
        if ((ptr.flags and FLAG_P_LATCHABLE) != 0) {
            if (!ptr.hasFlagsAny(FLAG_P_CANT_LOCK)) {
                // The modifier may be latched already: auto-capitalisation's Shift at a sentence
                // start, or one the user tapped. Left in place, the release would find that latch
                // ("already latched" in onTouchUp) and take both away, so the hold turned caps
                // lock OFF (maintainer device check 2026-11-23). The hold supersedes the latch:
                // this press alone carries the lock, drawn locked while the finger is still down,
                // and its release latches it as the user's own. A modifier already locked keeps
                // its old hold (the release unlocks it).
                getLatched(ptr)?.takeIf { (it.flags and FLAG_P_LOCKED) == 0 }?.let(::removePtr)
                lockPointer(ptr, HapticEvent.LONG_PRESS)
            }
            return
        }
        // Latched key, no key
        val value = ptr.value
        if (ptr.hasFlagsAny(FLAG_P_LATCHED) || value == null) {
            return
        }
        // Key is long-pressable
        val kv = KeyModifier.modify_long_press(value)
        if (kv != value) {
            ptr.value = kv
            _handler.onPointerDown(kv, true)
            return
        }
        // Special keys
        if (kv.hasFlagsAny(KeyValue.FLAG_SPECIAL)) {
            return
        }
        // For every other keys, key-repeat
        // #81: If keyrepeat_backspace_only is enabled, skip repeat for non-backspace/nav keys.
        // Navigation is an arrow as the key's own value too (a custom layout's arrow key), not
        // only a key with arrow subkeys; before 2026-11-25 such an arrow acted once on a hold.
        val isBackspaceOrNav = isBackspaceKey(kv) || isNavigationKey(kv) || hasNavigationSubkeys(ptr)
        if (snap.keyrepeat_enabled && (!snap.keyrepeat_backspace_only || isBackspaceOrNav)) {
            val backspaceHold = isBackspaceKey(kv)
            // If this was a deferred down (potential swipe), output the initial character first
            // (for backspace hold, jump straight to word-by-word deletion instead).
            if (ptr.hasFlagsAny(FLAG_P_DEFERRED_DOWN)) {
                ptr.flags = ptr.flags and FLAG_P_DEFERRED_DOWN.inv()  // Clear deferred flag
                if (!backspaceHold) _handler.onPointerDown(kv, false)  // Output initial character
            }
            if (!ptr.repeating) {
                ptr.repeating = true
                ptr.backspaceRepeatCount = 0
                // From here this press is a hold: what it drew so far is no swipe (M-1).
                resetSwipePathFor(ptr)
            }
            if (backspaceHold) {
                val deleteWord = KeyValue.getKeyByName("delete_word") ?: kv
                _handler.onPointerHold(deleteWord, ptr.modifiers)
                val nextDelay = backspaceWordRepeatDelayMs(ptr.backspaceRepeatCount)
                ptr.backspaceRepeatCount++
                _longpress_handler.sendEmptyMessageDelayed(
                    ptr.timeoutWhat,
                    nextDelay
                )
            } else {
                _handler.onPointerHold(kv, ptr.modifiers)
                _longpress_handler.sendEmptyMessageDelayed(
                    ptr.timeoutWhat,
                    snap.longPressInterval.toLong()
                )
            }
        }
    }

    // Subkey popover (docs/specs/subkey-popover.md)

    /**
     * Whether holding [ptr]'s key may open the popover. Keys that already own the hold keep it:
     * keys with navigation subkeys (TrackPoint, the nav key between space and Enter), the dead keys
     * (latch), backspace (repeat/selection), keys `modify_long_press` remaps (voice/IME switch),
     * Enter and the editor action key, and the arrows and page/line jumps (repeat). Text keys
     * (Char/String), the lockable modifiers ([isPopoverModifier]) and the command keys
     * ([isPopoverCommandKey]) open it.
     */
    private fun isSubkeyPopoverKey(ptr: Pointer): Boolean {
        val value = ptr.value ?: return false
        // Maintainer 2026-11-23: "dont overwrite the trackpoint style nav for holding the nav key".
        if (hasNavigationSubkeys(ptr)) return false
        // Shift, Ctrl, Fn, Alt and Meta: holding one shows its subkeys (maintainer 2026-11-23: "make
        // it so holding ctrl and shift activate the subkey popup instead", then "shouldnt Fn key
        // follow suit?"), while a double tap locks it. Only with the double-tap lock on, so locking
        // stays reachable, and only for a press still on its own: one that has typed with another
        // key (a chord) is spent. One with nothing to show keeps its lock ([tryOpenSubkeyPopover]).
        if (isPopoverModifier(value)) {
            return ptr.snap.double_tap_lock_shift && (ptr.flags and FLAG_P_LATCHABLE) != 0 &&
                !ptr.hasFlagsAny(FLAG_P_LATCHED)
        }
        if (ptr.hasFlagsAny(FLAG_P_LATCHABLE or FLAG_P_LATCHED)) return false
        if (KeyModifier.modify_long_press(value) != value) return false
        if (isPopoverCommandKey(value)) return true
        if (value.hasFlagsAny(KeyValue.FLAG_SPECIAL)) return false
        if (value.getKind() != KeyValue.Kind.Char && value.getKind() != KeyValue.Kind.String) return false
        if (value.getString().isBlank()) return false
        return !isBackspaceKey(value)
    }

    /**
     * The modifiers a double tap locks ([KeyValue.FLAG_DOUBLE_TAP_LOCK]: Shift, Ctrl, Alt, Fn and
     * Meta), whose hold opens the popover when the double-tap lock is on (2026-11-23).
     */
    private fun isPopoverModifier(value: KeyValue): Boolean =
        value.getKind() == KeyValue.Kind.Modifier && value.hasFlagsAny(KeyValue.FLAG_DOUBLE_TAP_LOCK)

    /**
     * Command keys whose hold has no use of its own, so it shows their subkeys (maintainer
     * 2026-11-24: "shouldnt the esc and tab and ABC key show popup subkeys on long press too?"):
     * the Event keys (ABC, 123+, emoji, the pane and layout switches) and the editing commands,
     * which do nothing when held, and the key events nobody holds to repeat (Esc, Tab, Insert, the
     * F keys, play/pause). The editor action key and [KEYEVENTS_KEEPING_THEIR_HOLD] keep their
     * hold: a slow press of the key that sends must still send (a release in the popover's neutral
     * zone sends nothing), and the arrows, jumps, deletes and volume keys repeat. A command key
     * opens the popover only with something to show ([tryOpenSubkeyPopover]).
     */
    private fun isPopoverCommandKey(value: KeyValue): Boolean = when (value.getKind()) {
        KeyValue.Kind.Event -> value.getEvent() != KeyValue.Event.ACTION
        KeyValue.Kind.Editing -> true
        KeyValue.Kind.Keyevent -> value.getKeyevent() !in KEYEVENTS_KEEPING_THEIR_HOLD
        else -> false
    }

    /** Open the popover for [ptr] if it applies; false leaves the hold to the other behaviours. */
    private fun tryOpenSubkeyPopover(ptr: Pointer, snap: ConfigSnapshot): Boolean {
        // TalkBack / touch exploration: the popover is drawn only, with no accessibility nodes,
        // so a blind user would get a silent hold that types nothing. Keep the old hold
        // (key repeat) there (docs/specs/subkey-popover.md "Scope").
        if (_handler.isTouchExplorationEnabled()) return false
        if (!isSubkeyPopoverKey(ptr)) return false
        val metrics = _handler.subkeyPopoverMetrics(ptr.key) ?: return false
        val value = ptr.value ?: return false

        val rawCode = ptr.key.keys[0]?.getString()?.lowercase() ?: ""
        val keyCode = rawCode.takeIf { ShortSwipeCustomizationManager.isMappableKeyCode(it) }
        val slots = SubkeyPopoverSlots.resolve(
            defaultAt = { dir -> _handler.modifyKey(ptr.key.keys[dir.subLabelIndex], ptr.modifiers) },
            customAt = { dir -> keyCode?.let { _customSwipeManager.getMapping(it, dir) } },
        )
        // A key with nothing to show and nothing assignable keeps its old hold (repeat). A modifier
        // with nothing to show (an Alt or Meta key added to a layout) keeps its lock: an empty grid
        // in place of the hold that locks it would look like a hold that does nothing. A command
        // key with nothing to show keeps its hold too: on Esc or ABC an empty grid would only
        // swallow a slow press.
        if (slots.all { it is PopoverSlot.Empty } &&
            (keyCode == null || isPopoverModifier(value) || isPopoverCommandKey(value))) return false
        val state = SubkeyPopoverState(
            keyCode = keyCode,
            keyLabel = value.getString(),
            keyLabelUsesKeyFont = value.hasFlagsAny(KeyValue.FLAG_KEY_FONT),
            slots = slots,
            restX = ptr.lastX,
            restY = ptr.lastY,
            centreX = SubkeyPopoverGeometry.gridCentre(ptr.lastX, metrics.cellWidth, metrics.viewWidth),
            centreY = SubkeyPopoverGeometry.gridCentre(ptr.lastY, metrics.cellHeight, metrics.viewHeight),
            cellWidth = metrics.cellWidth,
            cellHeight = metrics.cellHeight,
            neutralWidthFraction = snap.subkey_popover_neutral_width / 100f,
            neutralHeightFraction = snap.subkey_popover_neutral_height / 100f,
            openedAt = SubkeyPopoverState.now(),
        )
        vlog { "SUBKEY_POPOVER: open key=${ptr.key.keys[0]} code=$keyCode slots=${slots.map { it::class.simpleName }}" }

        // The press is now a popover: never a tap, swipe word, or repeat.
        ptr.flags = (ptr.flags and FLAG_P_DEFERRED_DOWN.inv()) or FLAG_P_POPOVER_MODE
        ptr.popover = state
        if (snap.swipe_typing_enabled) resetSwipePathFor(ptr)
        _handler.onSubkeyPopoverShow(state)
        _handler.onPointerFlagsChanged(HapticEvent.LONG_PRESS)
        return true
    }

    private fun updateSubkeyPopover(ptr: Pointer, x: Float, y: Float) {
        val state = ptr.popover ?: return
        if (!state.track(x, y, SubkeyPopoverState.now())) return
        _longpress_handler.removeMessages(state.dwellWhat)
        state.dwellWhat = -1
        val slot = state.slot(state.active)
        if (slot != null && SubkeyPopoverSlots.isEditable(slot)) {
            state.dwellWhat = uniqueTimeoutWhat++
            _longpress_handler.sendEmptyMessageDelayed(state.dwellWhat, SubkeyPopoverState.DWELL_EDIT_MS)
        }
        _handler.onSubkeyPopoverUpdate(state)
        // A light tick per slot change (the key-press haptic toggle governs it).
        if (state.active != null) _handler.onPointerFlagsChanged(HapticEvent.KEY_PRESS)
    }

    /** The dwell timer fired on an assigned slot: close the popover and open its edit screen. */
    private fun onSubkeyPopoverDwell(ptr: Pointer, state: SubkeyPopoverState) {
        state.dwellWhat = -1
        val slot = state.slot(state.active) ?: return
        val keyCode = state.keyCode
        // The finger is still down. The pointer KEEPS FLAG_P_POPOVER_MODE with no state, so its
        // moves are ignored and its release lands in finishSubkeyPopover with no slot: nothing
        // is typed, and the ordinary up path (short swipe, tap) never sees this press.
        closeSubkeyPopover(ptr)
        if (keyCode == null) return  // default subkey on a key that cannot carry mappings
        _handler.onPointerFlagsChanged(HapticEvent.LONG_PRESS)
        _handler.onSubkeyAssignRequested(assignRequest(keyCode, slot, SubkeyAssignRequest.Mode.EDIT))
    }

    /** Release in popover mode: emit, execute, or ask for an assignment — or nothing. */
    private fun finishSubkeyPopover(ptr: Pointer, snap: ConfigSnapshot) {
        val state = ptr.popover
        closeSubkeyPopover(ptr)
        val slot = state?.slot(state.active)
        vlog { "SUBKEY_POPOVER: release slot=$slot" }
        when (slot) {
            null -> removePtr(ptr)  // neutral zone: nothing
            is PopoverSlot.Default -> emitSubkeyValue(ptr, slot.value, snap)
            is PopoverSlot.Custom -> executeCustomShortSwipe(ptr, slot.mapping)
            is PopoverSlot.Empty -> {
                removePtr(ptr)
                val keyCode = state.keyCode ?: return
                _handler.onSubkeyAssignRequested(assignRequest(keyCode, slot, SubkeyAssignRequest.Mode.ASSIGN))
            }
        }
        _handler.onPointerFlagsChanged(null)
    }

    /** Hide the popover and stop its dwell timer. [FLAG_P_POPOVER_MODE] stays until release. */
    private fun closeSubkeyPopover(ptr: Pointer) {
        val state = ptr.popover ?: return
        _longpress_handler.removeMessages(state.dwellWhat)
        ptr.popover = null
        _handler.onSubkeyPopoverDismiss()
    }

    private fun assignRequest(keyCode: String, slot: PopoverSlot, mode: SubkeyAssignRequest.Mode): SubkeyAssignRequest {
        val label = SubkeyPopoverSlots.labelOf(slot)
        return SubkeyAssignRequest(
            keyCode = keyCode,
            direction = slot.direction,
            mode = mode,
            hasDefault = when (slot) {
                is PopoverSlot.Default -> true
                is PopoverSlot.Custom -> slot.hidesDefault
                is PopoverSlot.Empty -> slot.hiddenDefault
            },
            isCustom = slot is PopoverSlot.Custom,
            currentLabel = label.text,
            labelUsesKeyFont = label.useKeyFont,
        )
    }

    /**
     * Emit a subkey [value] chosen by a short swipe or the popover, then retire [ptr].
     * Shift capitalises word sublabels (v1.32.927); latchable values (dead keys, modifiers)
     * latch instead of typing (v1.1.88).
     */
    private fun emitSubkeyValue(ptr: Pointer, value: KeyValue, snap: ConfigSnapshot) {
        var gestureValue = value
        // v1.32.927: Apply shift capitalization to word sublabels
        // If shift is active and sublabel is a word (letters/apostrophe only),
        // capitalize the first character
        val hasShift = ptr.modifiers.has(KeyValue.Modifier.SHIFT)
        if (hasShift && gestureValue.getKind() == KeyValue.Kind.Char) {
            val str = gestureValue.getString()
            if (str.isNotEmpty() && str.all { it.isLetter() || it == '\'' }) {
                // It's a word - capitalize first letter
                val capitalized = str.replaceFirstChar { it.uppercaseChar() }
                if (capitalized != str) {
                    gestureValue = if (capitalized.length == 1) {
                        KeyValue.makeCharKey(capitalized[0])
                    } else {
                        KeyValue.makeStringKey(capitalized)
                    }
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "SHORT_GESTURE: Shift active, capitalized word '$str' -> '$capitalized'")
                }
            }
        }

        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "SHORT_GESTURE SUCCESS: triggering ${gestureValue}")
        ptr.trace?.let {
            // A popover release already resolved POPOVER; a custom pipeline mapping CUSTOM_SHORT_SWIPE.
            it.resolve(GestureOutcome.SHORT_SWIPE, "subkey")
            it.emitted = traceText(gestureValue)
        }

        // v1.1.88: Handle latchable keys (modifiers/dead keys) correctly
        // Dead keys like accent_aigu should LATCH, not output immediately
        val gestureFlags = pointer_flags_of_kv(gestureValue, snap)
        if ((gestureFlags and FLAG_P_LATCHABLE) != 0) {
            // This is a latchable key (dead key/modifier) - create a latched pointer
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d("Pointers", "SHORT_GESTURE: Latchable key detected, creating latched pointer")
            // Clear existing latched modifiers if this is a non-special latchable key
            if ((gestureFlags and FLAG_P_CLEAR_LATCHED) != 0) {
                clearLatched()
            }
            // Create a new latched pointer for this modifier
            val latchedFlags = gestureFlags or FLAG_P_LATCHED
            // Synthesised BY this gesture: it carries the same snapshot,
            // so the flags above and the pointer that holds them agree.
            val latchedPtr = Pointer(-1, ptr.key, gestureValue, ptr.downX, ptr.downY, Modifiers.EMPTY, latchedFlags, snap)
            _ptrs.add(latchedPtr)
            resetSwipePathFor(ptr)
            retireSwipedPointer(ptr)
            return
        }

        // Non-latchable key - trigger normally
        // Note: Navigation keys are handled during onTouchMove (hold-to-repeat mode)
        // The one-shot modifiers are spent before the key acts, in a tap's order ([onTouchUp]):
        // the key still gets them through ptr.modifiers, and a Shift its action latches (a
        // swipe up on space to the next layout asks auto-capitalisation again) stays. Cleared
        // after, it took that Shift too: lowercase letters at a sentence start (Saga, 2026-11-25).
        // Spent after the key's DOWN and unannounced, as a tap's are ([clearLatched]): the DOWN
        // redraws with the modifiers, so announced before it they reached the app released.
        _handler.onPointerDown(gestureValue, false)
        clearLatched(notify = false)
        _handler.onPointerUp(gestureValue, ptr.modifiers)
        resetSwipePathFor(ptr)
        retireSwipedPointer(ptr)
    }

    // Sliding

    /**
     * When sliding is ongoing, key events are handled by the [Slider] class.
     * [kv] must be of kind [Slider].
     */
    private fun startSliding(ptr: Pointer, x: Float, y: Float, dx: Float, dy: Float, kv: KeyValue) {
        val r = kv.getSliderRepeat()
        val dirx = if (dx < 0) -r else r
        val diry = if (dy < 0) -r else r
        stopLongPress(ptr)
        ptr.flags = ptr.flags or FLAG_P_SLIDING
        ptr.sliding = Sliding(x, y, dirx, diry, kv.getSlider(), ptr.snap)
    }

    /**
     * Return the [FLAG_P_*] flags that correspond to pressing [kv] under the captured
     * [snap]. Taking the snapshot as a parameter (rather than reading the live config)
     * keeps a pointer's flags consistent with every other decision made for it.
     */
    internal fun pointer_flags_of_kv(kv: KeyValue, snap: ConfigSnapshot): Int {
        var flags = 0
        if (kv.hasFlagsAny(KeyValue.FLAG_LATCH)) {
            // Non-special latchable key must clear modifiers and can't be locked
            if (!kv.hasFlagsAny(KeyValue.FLAG_SPECIAL)) {
                flags = flags or FLAG_P_CLEAR_LATCHED or FLAG_P_CANT_LOCK
            }
            flags = flags or FLAG_P_LATCHABLE
        }
        if (snap.double_tap_lock_shift &&
            kv.hasFlagsAny(KeyValue.FLAG_DOUBLE_TAP_LOCK)
        ) {
            flags = flags or FLAG_P_DOUBLE_TAP_LOCK
        }
        return flags
    }

    /** Check if a KeyValue is a navigation key (arrow keys). */
    private fun isNavigationKey(kv: KeyValue?): Boolean {
        if (kv == null) return false
        if (kv.getKind() != KeyValue.Kind.Keyevent) return false
        return when (kv.getKeyevent()) {
            android.view.KeyEvent.KEYCODE_DPAD_UP,
            android.view.KeyEvent.KEYCODE_DPAD_DOWN,
            android.view.KeyEvent.KEYCODE_DPAD_LEFT,
            android.view.KeyEvent.KEYCODE_DPAD_RIGHT -> true
            else -> false
        }
    }

    /** Check if a KeyValue is a backspace/delete key. */
    private fun isBackspaceKey(kv: KeyValue?): Boolean {
        if (kv == null) return false
        if (kv.getKind() != KeyValue.Kind.Keyevent) return false
        return kv.getKeyevent() == android.view.KeyEvent.KEYCODE_DEL
    }

    /** Check if the pressed key is a navigation key (for TrackPoint mode). */
    private fun isNavKeyPressed(ptr: Pointer): Boolean {
        // Check if the primary key value is a navigation key
        return isNavigationKey(ptr.value)
    }

    /**
     * Check if the pressed key HAS navigation subkeys (arrow keys in positions 5-8).
     * This is used for TrackPoint mode - the key itself might be "compose" or other,
     * but if it has arrow subkeys, TrackPoint mode can be activated.
     * Subkey positions: 5=left(W), 6=right(E), 7=up(N), 8=down(S)
     */
    private fun hasNavigationSubkeys(ptr: Pointer): Boolean {
        val key = ptr.key ?: return false
        // Check subkeys at positions 5, 6, 7, 8 for navigation keys
        return isNavigationKey(key.keys[5]) ||  // West (left)
               isNavigationKey(key.keys[6]) ||  // East (right)
               isNavigationKey(key.keys[7]) ||  // North (up)
               isNavigationKey(key.keys[8])     // South (down)
    }

    /** Get any navigation key in the given direction - check subkeys first, then nearby keys. */
    private fun getNavKeyForDirection(ptr: Pointer, direction: Int): KeyValue? {
        // First check if there's a nav subkey in this direction
        val subkey = getNearestKeyAtDirection(ptr, direction)
        if (subkey != null && isNavigationKey(subkey)) {
            return subkey
        }
        // Map direction to a standard nav key if the pressed key itself is nav
        if (isNavigationKey(ptr.value)) {
            // Return the appropriate nav key based on direction
            // Directions: 0=N, 4=E, 8=S, 12=W
            // Uses symbol codes from KeyValue.kt: up=0xE005, right=0xE006, down=0xE007, left=0xE008
            return when {
                direction in 14..15 || direction in 0..2 ->
                    KeyValue.keyeventKey(0xE005, android.view.KeyEvent.KEYCODE_DPAD_UP, 0)  // N region
                direction in 2..6 ->
                    KeyValue.keyeventKey(0xE006, android.view.KeyEvent.KEYCODE_DPAD_RIGHT, 0)  // E region
                direction in 6..10 ->
                    KeyValue.keyeventKey(0xE007, android.view.KeyEvent.KEYCODE_DPAD_DOWN, 0)  // S region
                direction in 10..14 ->
                    KeyValue.keyeventKey(0xE008, android.view.KeyEvent.KEYCODE_DPAD_LEFT, 0)  // W region
                else -> null
            }
        }
        return null
    }

    // Gestures
    // REMOVED: apply_gesture() and modify_key_with_extra_modifier()
    // These methods supported curved gestures (Roundtrip, Circle, Anticircle)
    // which are now obsolete with the new swipe typing system.

    // Pointers

    private fun make_pointer(
        p: Int,
        k: KeyboardData.Key,
        v: KeyValue?,
        x: Float,
        y: Float,
        m: Modifiers,
        snap: ConfigSnapshot
    ): Pointer {
        val flags = if (v == null) 0 else pointer_flags_of_kv(v, snap)
        return Pointer(p, k, v, x, y, m, flags, snap)
    }

    internal class Pointer(
        /** -1 when latched. */
        var pointerId: Int,
        /** The Key pressed by this Pointer */
        val key: KeyboardData.Key,
        /** Selected value with [modifiers] applied. */
        var value: KeyValue?,
        var downX: Float,
        var downY: Float,
        /** Modifier flags at the time the key was pressed. */
        val modifiers: Modifiers,
        /** See [FLAG_P_*] flags. */
        var flags: Int,
        /**
         * The configuration this pointer was created under (ARC-072). Immutable and never
         * re-read from `Config`, so every decision from this pointer's down to its up sees
         * one coherent configuration even if `Config.refresh()` runs in between.
         */
        val snap: ConfigSnapshot
    ) {
        /** Last known X position. */
        var lastX: Float = downX
        /** Last known Y position. */
        var lastY: Float = downY

        /**
         * Farthest distance (px) the finger has been from the touch-down point so far
         * ([onTouchMove]). A hold is a finger that stayed within the stillness radius for the
         * WHOLE long-press timeout ([handleLongPress], robustness audit 2026-12-10, F7), not one
         * that happens to be near its start when the timer fires.
         */
        var farthestFromDown: Float = 0f

        /**
         * This press's key repeat has started ([handleLongPress]): later fires of the timer skip
         * the stillness test and stop only on a deliberate slide (change audit 2026-12-18). It stays
         * set to the release, so no swipe, word or Event subkey can come out of this press
         * (audit 2026-12-24, M-1); only a slider may still take it over.
         */
        var repeating: Boolean = false
        /** Number of words already deleted during the current Backspace hold. */
        var backspaceRepeatCount: Int = 0

        /** Gesture state, see [Gesture]. [null] means the pointer has not moved out of the center region. */
        var gesture: Gesture? = null

        /** Time when touch began (for gesture classification). */
        val downTime: Long = System.currentTimeMillis()

        /** When this press began, on [Pointers.now]: the second press of a double tap is timed by it. */
        var pressedAt: Long = 0L

        /** When a tap latched this pointer, on [Pointers.now]; 0 for a latch not made by a tap here. */
        var latchedAt: Long = 0L

        /** Identify timeout messages. */
        var timeoutWhat: Int = -1

        /** Identify TrackPoint repeat messages. */
        var trackpointWhat: Int = -1

        /** Key center X for TrackPoint joystick reference. */
        var keyCenterX: Float = downX

        /** Key center Y for TrackPoint joystick reference. */
        var keyCenterY: Float = downY

        /** Selection direction for selection-delete mode: -1 = left, 1 = right, 0 = undetermined. */
        var selectionDirection: Int = 0

        /** Timeout identifier for selection-delete repeat messages. */
        var selectionDeleteWhat: Int = -1

        /**
         * GH #190 follow-finger mode: net Shift+Right (positive) / Shift+Left (negative) presses
         * sent so far, i.e. the horizontal selection extent the editor currently holds.
         */
        var selectionStepsX: Int = 0

        /** GH #190 follow-finger mode: net Shift+Down (positive) / Shift+Up (negative) presses. */
        var selectionStepsY: Int = 0

        /** [null] when not in sliding mode. */
        var sliding: Sliding? = null

        /** Track if swipe has ever left the starting key's bounds (for short gesture detection). */
        var hasLeftStartingKey: Boolean = false

        /**
         * [KeyLetter.startsWordSwipe] for [key], resolved once at touch-down: the move path
         * consults it on every MOVE, and the predicate allocates (string + case fold).
         */
        @JvmField val startsOnLetter: Boolean = KeyLetter.startsWordSwipe(key)

        /**
         * The open subkey popover. Null with [FLAG_P_POPOVER_MODE] still set after the dwell
         * opened the edit screen: the press is spent and its release does nothing.
         */
        var popover: SubkeyPopoverState? = null

        /**
         * This press's recorded trace, only while the Swipe Debug screen records a session
         * ([IPointerEventHandler.gestureTraceActive] at touch-down); null otherwise.
         */
        var trace: GestureTrace? = null

        fun hasFlagsAny(has: Int): Boolean {
            return (flags and has) != 0
        }
    }

    inner class Sliding(
        x: Float,
        y: Float,
        /** Direction of the initial movement, positive if sliding to the right and
         * negative if sliding to the left. */
        val direction_x: Int,
        val direction_y: Int,
        /** The property which is being slided. */
        val slider: KeyValue.Slider,
        /** The owning pointer's captured configuration — a slide is one gesture. */
        val snap: ConfigSnapshot
    ) {
        /** Accumulated distance since last event. */
        var d = 0f

        /** The slider speed changes depending on the pointer speed. */
        var speed = 1.0f  // Start at full speed for responsive cursor movement

        /** Coordinate of the last move. */
        var last_x = x
        var last_y = y

        /**
         * [sliderNowMs] at the time of the last move. Equals to
         * [-1] when the sliding hasn't started yet.
         */
        var last_move_ms: Long = -1

        /**
         * [sliderNowMs] when the finger was at [last_x], [last_y]: the slide's start (this
         * object is made on the event that reached the slider subkey), then each counted move.
         * The first counted move measures its interval from here; it used to start the clock at
         * itself, measure 0 ms and run the next step near [ConfigSnapshot.slider_speed_max]
         * (coverage audit finding 2026-12-09, `PointersSliderTest`).
         */
        private var last_pos_ms: Long = sliderNowMs()

        internal fun onTouchMove(ptr: Pointer, x: Float, y: Float) {
            // Start sliding after minimal travel distance for responsive cursor control.
            // Using just slide_step_px (not swipe_dist_px + slide_step_px) makes it
            // much easier to initiate cursor movement.
            val travelled = abs(x - last_x) + abs(y - last_y)
            if (last_move_ms == -1L && travelled < snap.slide_step_px) {
                return
            }
            d += ((x - last_x) * speed * direction_x +
                (y - last_y) * speed * SLIDING_SPEED_VERTICAL_MULT * direction_y) /
                snap.slide_step_px
            update_speed(travelled, x, y)
            // Send an event when [abs(d)] exceeds [1].
            val d_ = d.toInt()
            if (d_ != 0) {
                d -= d_
                _handler.onPointerHold(KeyValue.sliderKey(slider, d_), ptr.modifiers)
            }
        }

        /**
         * Handle a sliding pointer going up. Latched modifiers are not
         * cleared to allow easy adjustments to the cursors. The pointer is
         * cancelled.
         */
        internal fun onTouchUp(ptr: Pointer) {
            removePtr(ptr)
            _handler.onPointerFlagsChanged(null)
        }

        /**
         * [speed] is computed from the elapsed time and distance traveled
         * since the finger was at [last_x], [last_y] ([last_pos_ms]). Exponential smoothing
         * is used to smooth out the noise. Sets [last_move_ms], [last_pos_ms] and the position.
         */
        private fun update_speed(travelled: Float, x: Float, y: Float) {
            val now = sliderNowMs()
            // Two events in the same millisecond count as 1 ms apart: a finite speed (the cap
            // applies) instead of a division by zero.
            val elapsedMs = (now - last_pos_ms).coerceAtLeast(1L)
            val instant_speed = min(snap.slider_speed_max, travelled / elapsedMs + 1f)
            speed = speed + (instant_speed - speed) * snap.slider_speed_smoothing
            last_move_ms = now
            last_pos_ms = now
            last_x = x
            last_y = y
        }
    }

    /**
     * Represent modifiers currently activated.
     * Sorted in the order they should be evaluated.
     */
    class Modifiers private constructor(
        private val _mods: Array<KeyValue?>,
        private val _size: Int
    ) {
        operator fun get(i: Int): KeyValue? = _mods[_size - 1 - i]
        fun size(): Int = _size

        fun has(m: KeyValue.Modifier): Boolean {
            for (i in 0 until _size) {
                val kv = _mods[i]
                when (kv?.getKind()) {
                    KeyValue.Kind.Modifier -> {
                        if (kv.getModifier() == m) {
                            return true
                        }
                    }
                    else -> {}
                }
            }
            return false
        }

        /** Return a copy of this object with an extra modifier added. */
        fun with_extra_mod(m: KeyValue): Modifiers {
            val newmods = _mods.copyOf(_size + 1)
            newmods[_size] = m
            return ofArray(newmods, newmods.size)
        }

        /** Return a copy of this object without the modifier [m]. */
        fun without(m: KeyValue.Modifier): Modifiers {
            val kept = _mods.copyOf(_size).filterNot { it?.getKind() == KeyValue.Kind.Modifier && it.getModifier() == m }
            return ofArray(kept.toTypedArray(), kept.size)
        }

        /** Returns the activated modifiers that are not in [m2]. */
        fun diff(m2: Modifiers): Iterator<KeyValue> {
            return ModifiersDiffIterator(this, m2)
        }

        // Over the first [_size] entries only (review 2026-11-14, low): `ofArray` dedupes in place,
        // so the backing array can carry stale entries past `_size`; comparing the whole array
        // made equal sets miss each other in KeyModifier's memo (extra sub-maps, never a wrong hit).
        override fun hashCode(): Int {
            var h = _size
            for (i in 0 until _size) h = 31 * h + (_mods[i]?.hashCode() ?: 0)
            return h
        }

        override fun equals(other: Any?): Boolean {
            if (other !is Modifiers || other._size != _size) return false
            for (i in 0 until _size) if (_mods[i] != other._mods[i]) return false
            return true
        }

        companion object {
            @JvmField
            val EMPTY = Modifiers(emptyArray(), 0)

            @JvmStatic
            fun ofArray(mods: Array<KeyValue?>, size: Int): Modifiers {
                var actualSize = size
                // Sort and remove duplicates and nulls.
                if (actualSize > 1) {
                    mods.sortWith(nullsLast(naturalOrder()), 0, actualSize)
                    var j = 0
                    for (i in 0 until actualSize) {
                        val m = mods[i]
                        if (m != null && (i + 1 >= actualSize || m != mods[i + 1])) {
                            mods[j] = m
                            j++
                        }
                    }
                    actualSize = j
                }
                return Modifiers(mods, actualSize)
            }
        }

        /** Returns modifiers that are in [m1_] but not in [m2_]. */
        private class ModifiersDiffIterator(
            private val m1: Modifiers,
            private val m2: Modifiers
        ) : Iterator<KeyValue> {
            private var i1 = 0
            private var i2 = 0

            init {
                advance()
            }

            override fun hasNext(): Boolean {
                return i1 < m1._size
            }

            override fun next(): KeyValue {
                if (i1 >= m1._size) {
                    throw NoSuchElementException()
                }
                val m = m1._mods[i1]!!
                i1++
                advance()
                return m
            }

            /**
             * Advance to the next element if [i1] is not a valid element. The end
             * is reached when [i1 = m1.size()].
             */
            private fun advance() {
                while (i1 < m1.size()) {
                    val m = m1._mods[i1]!!
                    while (true) {
                        if (i2 >= m2._size) {
                            return
                        }
                        val d = m.compareTo(m2._mods[i2]!!)
                        if (d < 0) {
                            return
                        }
                        i2++
                        if (d == 0) {
                            break
                        }
                    }
                    i1++
                }
            }
        }
    }

    interface IPointerEventHandler {
        /** Key can be modified or removed by returning [null]. */
        fun modifyKey(k: KeyValue?, mods: Modifiers): KeyValue?

        /**
         * A key is pressed. [getModifiers()] is uptodate. Might be called after a
         * press or a swipe to a different value. Down events are not paired with
         * up events.
         */
        fun onPointerDown(k: KeyValue?, isSwipe: Boolean)

        /**
         * Key is released. [k] is the key that was returned by
         * [modifySelectedKey] or [modifySelectedKey].
         */
        fun onPointerUp(k: KeyValue?, mods: Modifiers)

        /** Flags changed because latched or locked keys or cancelled pointers.
         *  @param hapticEvent The haptic event to trigger, or null for no haptic feedback. */
        fun onPointerFlagsChanged(hapticEvent: HapticEvent?)

        /** Key is repeating. */
        fun onPointerHold(k: KeyValue, mods: Modifiers)

        fun onSwipeStart(x: Float, y: Float, key: KeyboardData.Key, snapshot: ConfigSnapshot, recognizer: ImprovedSwipeGestureRecognizer) {}
        fun onSwipeCancel() {}

        /** Track swipe movement for swipe typing. */
        fun onSwipeMove(x: Float, y: Float, recognizer: ImprovedSwipeGestureRecognizer)

        /** Swipe typing gesture completed. */
        fun onSwipeEnd(recognizer: ImprovedSwipeGestureRecognizer)

        /** v1.2.8: Check if shift is currently locked (caps lock mode) */
        fun isShiftLocked(): Boolean

        /** Get the hypotenuse (diagonal length) of a key in pixels. */
        fun getKeyHypotenuse(key: KeyboardData.Key): Float

        /** Get the width of a key in pixels. */
        fun getKeyWidth(key: KeyboardData.Key): Float

        /** Execute a custom short swipe mapping defined by the user. */
        fun onCustomShortSwipe(mapping: ShortSwipeMapping)

        /**
         * [onCustomShortSwipe] with the modifiers the user holds, latched or locked, which a
         * mapping that presses a key applies as the layout's own key does.
         */
        fun onCustomShortSwipe(mapping: ShortSwipeMapping, mods: Modifiers): Unit = onCustomShortSwipe(mapping)

        // ---- Recorded gesture sessions (Swipe Debug screen). Defaults: never recording. ----

        /**
         * Whether the press starting now is to be traced: true only while the Swipe Debug
         * screen is visible (debug mode) and CleverKeys' own field is bound. Asked once per
         * touch-down.
         */
        fun gestureTraceActive(): Boolean = false

        /** A traced press resolved (released or cancelled); called on the UI thread. */
        fun onGestureTraced(trace: GestureTrace) {}

        /** The event time of the MotionEvent being handled (uptime ms), or -1 when unknown. */
        fun touchEventTimeMs(): Long = -1L

        /**
         * The sample being handled on the swipe path's wall clock (its own event time mapped onto
         * that clock), or -1 when unknown (the recognizer then reads its clock). The swipe's start,
         * every move sample and its lift share this clock (change audit 2026-12-18, finding 6).
         */
        fun touchPathTimeMs(): Long = -1L

        // ---- Subkey popover (docs/specs/subkey-popover.md). Defaults keep test fakes and any
        // host without a popover surface working: no metrics = the popover never opens. ----

        /** Cell and view sizes for a popover on [key], or null when it cannot be shown. */
        fun subkeyPopoverMetrics(key: KeyboardData.Key): SubkeyPopoverMetrics? = null

        /**
         * [key]'s bounds in view px, or null when unknown (test fakes): used only to log the
         * short-swipe containment measure in debug builds ([ShortSwipeContainment]).
         */
        fun keyBounds(key: KeyboardData.Key): tribixbite.cleverkeys.a11y.KeyboardGeometry.KeyBounds? = null

        /** A popover opened; draw [state] until [onSubkeyPopoverDismiss]. */
        fun onSubkeyPopoverShow(state: SubkeyPopoverState) {}

        /** The popover's selection changed; redraw. */
        fun onSubkeyPopoverUpdate(state: SubkeyPopoverState) {}

        /** The popover closed. */
        fun onSubkeyPopoverDismiss() {}

        /** Open the assign or edit screen for a popover slot. */
        fun onSubkeyAssignRequested(request: SubkeyAssignRequest) {}

        /**
         * Whether an accessibility service explores by touch (TalkBack). The popover has no
         * accessibility surface, so it never opens then. Default false for test fakes.
         */
        fun isTouchExplorationEnabled(): Boolean = false
    }

    companion object {
        const val FLAG_P_LATCHABLE = 1
        const val FLAG_P_LATCHED = 1 shl 1
        const val FLAG_P_FAKE = 1 shl 2
        const val FLAG_P_DOUBLE_TAP_LOCK = 1 shl 3
        const val FLAG_P_LOCKED = 1 shl 4
        const val FLAG_P_SLIDING = 1 shl 5

        /** Clear latched (only if also FLAG_P_LATCHABLE set). */
        const val FLAG_P_CLEAR_LATCHED = 1 shl 6

        /** Can't be locked, even when long pressing. */
        const val FLAG_P_CANT_LOCK = 1 shl 7

        /** Pointer is part of a swipe typing gesture. */
        const val FLAG_P_SWIPE_TYPING = 1 shl 8

        /** Key down event was deferred (waiting for gesture classification). */
        const val FLAG_P_DEFERRED_DOWN = 1 shl 9

        /** TrackPoint mode - hold on key with nav subkeys, then move finger to move cursor. */
        const val FLAG_P_TRACKPOINT_MODE = 1 shl 10

        /** Selection-delete mode - short swipe + hold on backspace to select text, delete on release. */
        const val FLAG_P_SELECTION_DELETE_MODE = 1 shl 11

        /** Hold-then-select subkey popover is open for this pointer (docs/specs/subkey-popover.md). */
        const val FLAG_P_POPOVER_MODE = 1 shl 12

        /**
         * The state bits of a latched or locked modifier that outlive its press, carried by
         * [HeldModifier]; the gesture bits (sliding, swipe typing, deferred down, TrackPoint,
         * selection delete, popover) belong to a finger and never carry.
         */
        private const val HELD_STATE_FLAGS = FLAG_P_LATCHABLE or FLAG_P_LATCHED or FLAG_P_FAKE or
            FLAG_P_DOUBLE_TAP_LOCK or FLAG_P_LOCKED or FLAG_P_CLEAR_LATCHED or FLAG_P_CANT_LOCK


        /**
         * The short/long boundary of a key that never starts a word ([onTouchUp]): the default
         * Max Distance, fixed, because the slider is about where word swipes begin.
         */
        private val NON_WORD_KEY_MAX_DISTANCE = PercentOfKey(Defaults.SHORT_GESTURE_MAX_DISTANCE)

        /**
         * Key events whose hold stays theirs ([isPopoverCommandKey]): the arrows, page and line
         * jumps, the two deletes and the volume, brightness, zoom and seek keys repeat, and Enter
         * is the key that sends.
         */
        private val KEYEVENTS_KEEPING_THEIR_HOLD = setOf(
            android.view.KeyEvent.KEYCODE_VOLUME_UP,
            android.view.KeyEvent.KEYCODE_VOLUME_DOWN,
            android.view.KeyEvent.KEYCODE_BRIGHTNESS_UP,
            android.view.KeyEvent.KEYCODE_BRIGHTNESS_DOWN,
            android.view.KeyEvent.KEYCODE_ZOOM_IN,
            android.view.KeyEvent.KEYCODE_ZOOM_OUT,
            android.view.KeyEvent.KEYCODE_MEDIA_REWIND,
            android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            android.view.KeyEvent.KEYCODE_DPAD_UP,
            android.view.KeyEvent.KEYCODE_DPAD_DOWN,
            android.view.KeyEvent.KEYCODE_DPAD_LEFT,
            android.view.KeyEvent.KEYCODE_DPAD_RIGHT,
            android.view.KeyEvent.KEYCODE_PAGE_UP,
            android.view.KeyEvent.KEYCODE_PAGE_DOWN,
            android.view.KeyEvent.KEYCODE_MOVE_HOME,
            android.view.KeyEvent.KEYCODE_MOVE_END,
            android.view.KeyEvent.KEYCODE_DEL,
            android.view.KeyEvent.KEYCODE_FORWARD_DEL,
            android.view.KeyEvent.KEYCODE_ENTER,
            android.view.KeyEvent.KEYCODE_NUMPAD_ENTER,
        )

        /**
         * A double tap on a lockable modifier: the second press starts within this of the first
         * tap's release ([completesDoubleTap]). Android's own double-tap timeout is 300 ms; a little
         * more here, as a modifier is tapped on its own rather than mid-word.
         */
        internal const val DOUBLE_TAP_LOCK_MS = 400L

        /**
         * The same window at a sentence start: a second tap on Shift pressed this soon after one
         * released auto-capitalisation's Shift is a double tap (caps lock).
         */
        internal const val DOUBLE_TAP_AFTER_AUTOCAP_MS = DOUBLE_TAP_LOCK_MS

        /**
         * The pointer id of a key activated through accessibility (ACTION_CLICK from TalkBack, Switch
         * Access, Voice Access; [Keyboard2View]'s activateKeyForAccessibility). Distinct from real
         * touch ids (≥ 0) and from the −1 a latched pointer takes.
         */
        internal const val ACCESSIBILITY_POINTER_ID = -2

        /** Minimum movement (px) to trigger nav event in TrackPoint mode. */
        const val TRACKPOINT_MOVEMENT_THRESHOLD = 15f

        /** Dead zone radius (px) for TrackPoint joystick - no movement if finger within this distance. */
        const val TRACKPOINT_DEAD_ZONE = 15f

        /** Initial delay (ms) before first TrackPoint repeat. */
        const val TRACKPOINT_INITIAL_DELAY = 50L
        /**
         * Delay (ms) before the next word deletion during a Backspace hold.
         * Gives a clear pause after the first word (450 ms) so users do not overshoot,
         * then ramps smoothly faster for subsequent words.
         */
        internal fun backspaceWordRepeatDelayMs(repeatCount: Int): Long = when {
            repeatCount <= 0 -> 450L
            repeatCount == 1 -> 300L
            repeatCount == 2 -> 220L
            repeatCount == 3 -> 160L
            else -> 120L
        }

        /** Minimum repeat delay (ms) when finger at edge of key (fastest movement). */
        const val TRACKPOINT_MIN_DELAY = 30L

        /** Maximum repeat delay (ms) when finger just outside dead zone (slowest movement). */
        const val TRACKPOINT_MAX_DELAY = 200L

        // GH #190: Shift+arrow keys used by follow-finger selection (symbol codes from KeyValue.kt,
        // identical to the ones handleSelectionDeleteRepeat builds per repeat).
        private val SELECTION_ARROW_LEFT = KeyValue.keyeventKey(0xE008, android.view.KeyEvent.KEYCODE_DPAD_LEFT, 0)
        private val SELECTION_ARROW_RIGHT = KeyValue.keyeventKey(0xE006, android.view.KeyEvent.KEYCODE_DPAD_RIGHT, 0)
        private val SELECTION_ARROW_UP = KeyValue.keyeventKey(0xE005, android.view.KeyEvent.KEYCODE_DPAD_UP, 0)
        private val SELECTION_ARROW_DOWN = KeyValue.keyeventKey(0xE007, android.view.KeyEvent.KEYCODE_DPAD_DOWN, 0)

        /**
         * GH #190: characters selected for a horizontal finger offset [dx] at [stepPx] per
         * character. Truncates toward zero, so the selection is symmetric about the activation
         * point and any return to within one step of it selects nothing. A non-positive or
         * non-finite step selects nothing rather than dividing by it.
         */
        @JvmStatic
        fun followFingerSteps(dx: Float, stepPx: Float): Int {
            if (!(stepPx > 0f) || !dx.isFinite()) return 0
            return (dx / stepPx).toInt()
        }

        /**
         * GH #190: lines selected for a vertical finger offset [dy]: 0 within [deadZonePx],
         * then 1 on leaving it plus one per further [linePx]. Signed like [dy] (down positive).
         */
        @JvmStatic
        fun followFingerLines(dy: Float, deadZonePx: Float, linePx: Float): Int {
            val absDy = abs(dy)
            if (!dy.isFinite() || absDy <= deadZonePx || !(linePx > 0f)) return 0
            val lines = 1 + ((absDy - deadZonePx) / linePx).toInt()
            return if (dy > 0) lines else -lines
        }

        private var uniqueTimeoutWhat = 0

        // Maps 16 directions (0-15) to 9 key positions (c=0, nw=1, ne=2, sw=3, se=4, w=5, e=6, n=7, s=8)
        // Direction wheel: 0=N, 4=E, 8=S, 12=W (each step is 22.5°)
        // v1.2.2 FIX: Restored dir 4 to E (was SE, causing horizontal swipes to trigger NE subkey)
        /** [KeyboardData.Key.keys] index -> compass name (`1 7 2 / 5 0 6 / 3 8 4`), for traces. */
        private val TRACE_SLOT_NAMES = arrayOf("c", "nw", "ne", "sw", "se", "w", "e", "n", "s")

        @JvmField
        val DIRECTION_TO_INDEX = intArrayOf(
            7, 2, 2, 6, 6, 4, 4, 8, 8, 3, 3, 5, 5, 1, 1, 7
        //  n ne ne  e  e se se  s  s sw sw  w  w nw nw  n
        //  0  1  2  3  4  5  6  7  8  9 10 11 12 13 14 15
        )

        // ARC-072: slider_speed_smoothing / slider_speed_max used to be read here straight
        // off the global on every move event. They now travel with the sliding pointer's
        // captured ConfigSnapshot (see Sliding.snap), so a settings change cannot alter a
        // slide's acceleration curve halfway through it.
        const val SLIDING_SPEED_VERTICAL_MULT = 0.5f

        /**
         * The space-bar slider's clock (ms; [Sliding] measures the finger's speed between moves).
         * A seam for `PointersSliderTest` (coverage audit 2026-12-09 row 25): with the wall clock
         * the speed smoothing could not be pinned.
         */
        @Volatile
        @JvmStatic
        internal var sliderNowMs: () -> Long = { System.currentTimeMillis() }

        /** Modifiers that make the next key a shortcut or another layer, unlike Shift. */
        private val CHORD_MODIFIERS = java.util.EnumSet.of(
            KeyValue.Modifier.CTRL, KeyValue.Modifier.ALT, KeyValue.Modifier.META, KeyValue.Modifier.FN,
        )

        /** Whether [kv] is one of [CHORD_MODIFIERS]. */
        internal fun isChordModifier(kv: KeyValue?): Boolean =
            kv != null && kv.getKind() == KeyValue.Kind.Modifier && kv.getModifier() in CHORD_MODIFIERS

        /**
         * Maps 16-direction index to 8-direction SwipeDirection.
         * The 16-direction system divides circle into 22.5° slices starting from top (N).
         * Direction 0 = top/north, direction 4 = right/east, etc.
         */
        @JvmField
        // v1.2.2 FIX: Aligned with DIRECTION_TO_INDEX - dir 4 is E not SE
        val DIRECTION_TO_SWIPE_DIRECTION = arrayOf(
            SwipeDirection.N,   // 0 - top
            SwipeDirection.NE,  // 1 - top-right (upper)
            SwipeDirection.NE,  // 2 - top-right (lower)
            SwipeDirection.E,   // 3 - right (upper)
            SwipeDirection.E,   // 4 - right (lower) - was SE, now E for consistency
            SwipeDirection.SE,  // 5 - bottom-right (upper)
            SwipeDirection.SE,  // 6 - bottom-right (lower)
            SwipeDirection.S,   // 7 - bottom (right)
            SwipeDirection.S,   // 8 - bottom (left)
            SwipeDirection.SW,  // 9 - bottom-left (upper)
            SwipeDirection.SW,  // 10 - bottom-left (lower)
            SwipeDirection.W,   // 11 - left (lower)
            SwipeDirection.W,   // 12 - left (upper)
            SwipeDirection.NW,  // 13 - top-left (lower)
            SwipeDirection.NW,  // 14 - top-left (upper)
            SwipeDirection.N    // 15 - top (left side)
        )

        /**
         * Convert 16-direction to SwipeDirection enum.
         */
        @JvmStatic
        fun directionToSwipeDirection(direction: Int): SwipeDirection {
            return DIRECTION_TO_SWIPE_DIRECTION[direction and 0x0F]
        }
    }
}
