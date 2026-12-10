package tribixbite.cleverkeys.theme

/**
 * The frame loop of a moving backdrop ([BackdropDrawable]): when frames are scheduled, when the
 * system's permission ([gate]: battery saver, animations off, heat, a low battery) is asked, and
 * when the loop stops. The spec's power rules (`docs/specs/scene-backdrops-and-power.md` §2, §2.1)
 * live here, and nothing here draws.
 *
 * Moved out of `BackdropDrawable` (coverage audit 2026-12-09 row 7) because no test could
 * construct the drawable on the JVM (its Paints and main Handler are android.jar stubs there), so
 * nothing failed if a hidden or disallowed backdrop kept scheduling frames. Pure Kotlin: the
 * drawable supplies the scheduling and drawing through [Host]; `BackdropMotionLoopTest` drives it
 * with a fake host and a fake clock in `runPureTests`.
 *
 * Times are uptime milliseconds supplied by the caller.
 */
internal class BackdropMotionLoop(
    private val clock: AuroraMotionClock,
    /** Asked before each start and every [MotionAllowance.RECHECK_MS] while moving. */
    private val gate: () -> Boolean,
    private val host: Host,
) {
    /** What the loop asks of the drawable. */
    interface Host {
        /**
         * Post the first tick of a start through the main Handler (not the frame callback: on a
         * Galaxy Tab S11, Android 16, that first callback was never run, round 18 2026-11-12).
         */
        fun postFirstTick()

        /** Remove a posted first tick. */
        fun cancelFirstTick()

        /** Schedule the next tick at uptime [atMs] (the drawable's `scheduleSelf`). */
        fun scheduleTick(atMs: Long)

        /** Remove a scheduled tick (`unscheduleSelf`). */
        fun cancelTick()

        /** The time between motion frames now (the user's frame rate or the scene's). */
        val frameMs: Long

        /** Show the frame for the clock's current time, if it differs from the one shown. */
        fun frame()

        /** The loop started: bring back the display layers ([SceneOverlay]) it uses while moving. */
        fun started()

        /** The loop came to rest (idle, or the gate said no): release the display layers. */
        fun rested()
    }

    /** The user's "Animated scenes" (and not a Settings preview). Off: no frames, ever. */
    var enabled = false
        private set

    /** Frames are scheduled (or the first one is posted). */
    var ticking = false
        private set

    /** When [gate] was last asked while moving. */
    private var gateCheckedAt = 0L

    /** When [gate] last said no ([NEVER]: it has not, or said yes since). */
    private var gateDeniedAt = NEVER

    /**
     * Sets [enabled]; false stops the loop at once. Returns whether it changed (the drawable
     * then wakes, or redraws the still picture).
     */
    fun setEnabled(value: Boolean): Boolean {
        if (value == enabled) return false
        enabled = value
        if (!value) stop()
        return true
    }

    /**
     * The user is at the keyboard (it showed, or a touch): move for the clock's idle time.
     * Nothing while [enabled] is off or the drawable is not [visible]; only the clock wakes while
     * the painting is not [ready] yet (its delivery wakes the loop again).
     */
    fun wake(now: Long, visible: Boolean, ready: Boolean) {
        if (!enabled || !visible) return
        clock.wake(now)
        if (ready) start(now, throttled = false)
    }

    /**
     * A key press: the clock holds still while the user types. Starting is THROTTLED: a swipe
     * calls this for every move event, and while the gate says no it is asked again only every
     * [MotionAllowance.RECHECK_MS] (each ask is binder calls).
     */
    fun touch(now: Long, visible: Boolean, ready: Boolean) {
        if (!enabled || !visible) return
        clock.touch(now)
        if (ready) start(now, throttled = true)
    }

    /** Starts the frames if not ticking and the [gate] allows. */
    private fun start(now: Long, throttled: Boolean) {
        if (ticking) return
        if (throttled && gateDeniedAt != NEVER && now - gateDeniedAt < MotionAllowance.RECHECK_MS) return
        gateCheckedAt = now
        if (!gate()) {
            gateDeniedAt = now
            return
        }
        gateDeniedAt = NEVER
        ticking = true
        host.postFirstTick()
        // Every start brings the display layers back: they were released at rest.
        host.started()
    }

    /** Stops scheduling frames at once (hidden, switched off); the backdrop rests where it is. */
    fun stop() {
        if (ticking) {
            host.cancelTick()
            host.cancelFirstTick()
        }
        ticking = false
        clock.rest()
    }

    /** One tick at [now]: maybe a frame, then the next tick, a sleep through a typing hold, or rest. */
    fun tick(now: Long) {
        if (!ticking) return
        // Battery saver switched on, the phone warmed up or the battery ran low while moving:
        // rest where it is (asked every few seconds, not per frame).
        if (now - gateCheckedAt >= MotionAllowance.RECHECK_MS) {
            gateCheckedAt = now
            if (!gate()) {
                gateDeniedAt = now
                ticking = false
                clock.rest()
                host.rested()
                return
            }
        }
        val moving = clock.advance(now)
        host.frame()
        when {
            moving -> host.scheduleTick(now + host.frameMs)
            // Stopped by typing: nothing to draw until the hold ends, so sleep until then.
            clock.isHeld(now) -> host.scheduleTick(clock.holdEndsAt)
            // At rest: the window shows the still picture; the layers come back with the next wake.
            else -> {
                ticking = false
                host.rested()
            }
        }
    }

    private companion object {
        const val NEVER = Long.MIN_VALUE
    }
}
