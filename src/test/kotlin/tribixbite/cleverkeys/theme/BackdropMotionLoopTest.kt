package tribixbite.cleverkeys.theme

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * The animated backdrop's frame loop ([BackdropMotionLoop]) schedules frames only while the
 * scene may move (coverage audit 2026-12-09 row 7; spec `docs/specs/scene-backdrops-and-power.md`
 * §2, §2.1): never with "Animated scenes" off, never while hidden, never against a gate that
 * says no (battery saver, animations off, heat, a low battery), and not one more after a stop.
 *
 * A fake [BackdropMotionLoop.Host] records what the loop asks the drawable to do; the clock is
 * the real [AuroraMotionClock]; times are explicit uptime ms.
 */
class BackdropMotionLoopTest {

    private class FakeHost(override val frameMs: Long = 50L) : BackdropMotionLoop.Host {
        val events = mutableListOf<String>()
        val scheduled = mutableListOf<Long>()
        var frames = 0
        override fun postFirstTick() { events += "post" }
        override fun cancelFirstTick() { events += "cancelFirst" }
        override fun scheduleTick(atMs: Long) { events += "schedule"; scheduled += atMs }
        override fun cancelTick() { events += "cancel" }
        override fun frame() { frames++; events += "frame" }
        override fun started() { events += "started" }
        override fun rested() { events += "rested" }
    }

    private var allowed = true
    private var gateAsks = 0
    private val host = FakeHost()
    private val clock = AuroraMotionClock(idleMs = 1_000L, easeMs = 0L, holdMs = 300L, holdEaseMs = 0L)
    private val loop = BackdropMotionLoop(clock, { gateAsks++; allowed }, host)

    private fun started(at: Long = T0): BackdropMotionLoop {
        loop.setEnabled(true)
        loop.wake(at, visible = true, ready = true)
        assertThat(loop.ticking).isTrue()
        host.events.clear()
        return loop
    }

    @Test
    fun withAnimatedScenesOffNothingIsScheduledAndTheGateIsNotAsked() {
        loop.wake(T0, visible = true, ready = true)
        loop.touch(T0 + 10, visible = true, ready = true)
        loop.tick(T0 + 20)

        assertThat(loop.ticking).isFalse()
        assertThat(host.events).isEmpty()
        assertThat(gateAsks).isEqualTo(0)
    }

    @Test
    fun aHiddenBackdropSchedulesNothing() {
        loop.setEnabled(true)
        loop.wake(T0, visible = false, ready = true)
        loop.touch(T0 + 10, visible = false, ready = true)

        assertThat(loop.ticking).isFalse()
        assertThat(host.events).isEmpty()
    }

    @Test
    fun beforeThePaintingIsReadyOnlyTheClockWakes() {
        loop.setEnabled(true)
        loop.wake(T0, visible = true, ready = false)

        assertThat(host.events).isEmpty()
        assertThat(gateAsks).isEqualTo(0)
        // The painting's delivery wakes again, now ready.
        loop.wake(T0 + 5, visible = true, ready = true)
        assertThat(host.events).containsExactly("post", "started").inOrder()
    }

    @Test
    fun aStartPostsOneFirstTickAndEachTickSchedulesTheNextFrame() {
        loop.setEnabled(true)
        loop.wake(T0, visible = true, ready = true)
        assertThat(host.events).containsExactly("post", "started").inOrder()
        // A second wake while ticking starts nothing new.
        loop.wake(T0 + 1, visible = true, ready = true)
        assertThat(host.events).containsExactly("post", "started").inOrder()

        loop.tick(T0 + 2)
        assertThat(host.frames).isEqualTo(1)
        assertThat(host.scheduled).containsExactly(T0 + 2 + host.frameMs)
    }

    @Test
    fun aStopCancelsBothTicksAndALateTickDrawsNothing() {
        started()

        loop.stop()
        assertThat(host.events).containsExactly("cancel", "cancelFirst")
        assertThat(loop.ticking).isFalse()

        // The tick that was already in the queue when the window hid.
        loop.tick(T0 + 50)
        assertWithMessage("a stopped loop must neither draw nor schedule").that(host.events)
            .containsExactly("cancel", "cancelFirst")
    }

    @Test
    fun switchingAnimatedScenesOffStopsAtOnce() {
        started()

        assertThat(loop.setEnabled(false)).isTrue()
        assertThat(loop.ticking).isFalse()
        assertThat(host.events).containsExactly("cancel", "cancelFirst")
        loop.tick(T0 + 50)
        loop.wake(T0 + 60, visible = true, ready = true)
        assertThat(host.events).containsExactly("cancel", "cancelFirst")
        assertThat(loop.setEnabled(false)).isFalse()
    }

    @Test
    fun aDeniedGateStartsNothingAndTouchesAskAgainOnlyAfterTheRecheckInterval() {
        allowed = false
        loop.setEnabled(true)

        loop.wake(T0, visible = true, ready = true)
        assertThat(gateAsks).isEqualTo(1)
        assertThat(host.events).isEmpty()

        // A swipe: dozens of touches. Each ask is binder calls, so none until the interval.
        for (i in 1..20) loop.touch(T0 + i * 10L, visible = true, ready = true)
        assertThat(gateAsks).isEqualTo(1)

        loop.touch(T0 + MotionAllowance.RECHECK_MS, visible = true, ready = true)
        assertThat(gateAsks).isEqualTo(2)
        // The keyboard showing always asks.
        loop.wake(T0 + MotionAllowance.RECHECK_MS + 1, visible = true, ready = true)
        assertThat(gateAsks).isEqualTo(3)
        assertThat(host.events).isEmpty()

        // Once it allows, a touch starts the frames.
        allowed = true
        loop.touch(T0 + 2 * MotionAllowance.RECHECK_MS + 2, visible = true, ready = true)
        assertThat(host.events).containsExactly("post", "started").inOrder()
    }

    @Test
    fun aGateThatTurnsToNoWhileMovingRestsTheBackdropAtTheNextCheck() {
        started()
        // Keep the user "at the keyboard" so only the gate can stop it.
        var now = T0
        while (now < T0 + MotionAllowance.RECHECK_MS - host.frameMs) {
            now += host.frameMs
            clock.wake(now)
            loop.tick(now)
        }
        assertThat(gateAsks).isEqualTo(1)
        assertThat(loop.ticking).isTrue()

        allowed = false // battery saver on
        host.events.clear()
        loop.tick(T0 + MotionAllowance.RECHECK_MS)

        assertThat(gateAsks).isEqualTo(2)
        assertThat(loop.ticking).isFalse()
        assertWithMessage("no frame, no next tick: the layers are released").that(host.events).containsExactly("rested")
        loop.tick(T0 + MotionAllowance.RECHECK_MS + host.frameMs)
        assertThat(host.events).containsExactly("rested")
    }

    @Test
    fun anIdleKeyboardComesToRestAndStopsScheduling() {
        started()
        var now = T0
        var last = 0
        // idleMs = 1 s and no easing: the clock stops one tick after the idle time.
        while (loop.ticking && now < T0 + 10_000) {
            now += host.frameMs
            loop.tick(now)
            last = host.scheduled.size
        }
        assertThat(loop.ticking).isFalse()
        assertThat(now).isLessThan(T0 + 1_000 + 2 * host.frameMs)
        assertThat(host.events.last()).isEqualTo("rested")
        loop.tick(now + host.frameMs)
        assertThat(host.scheduled.size).isEqualTo(last)
    }

    @Test
    fun typingSleepsUntilTheHoldEndsInsteadOfTickingAtFrameRate() {
        started()
        loop.touch(T0 + 10, visible = true, ready = true)

        loop.tick(T0 + 20)

        assertThat(host.scheduled).containsExactly(clock.holdEndsAt)
        assertThat(clock.holdEndsAt).isEqualTo(T0 + 10 + 300)
    }

    private companion object {
        const val T0 = 1_000_000L
    }
}
