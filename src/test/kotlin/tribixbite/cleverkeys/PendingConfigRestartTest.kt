package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * `9c061c11e` (pre-tag audit 2026-12-02): a later configuration change supersedes a clamped
 * rotation's posted input restart. Before the fix a second change before that restart ran left
 * both queued: the older one applied its stale configuration and restarted input once more, and
 * its run cleared the pending slot that named the newer restart, which onDestroy then could not
 * remove. Until 2026-12-05 this was pinned only by a scan of `CleverKeysService`'s source; the
 * bookkeeping is now [PendingConfigRestart], driven here exactly as the service drives it, with a
 * list standing in for the main-thread `Handler` queue.
 */
class PendingConfigRestartTest {

    /** The main looper's queue: post appends, removeCallbacks takes the runnable out. */
    private val queue = mutableListOf<Runnable>()

    private val restarts = PendingConfigRestart(post = { queue += it }, remove = { queue.remove(it) })

    /** Each restart that ran: (the change it belongs to, the clamped answer it was given). */
    private val ran = mutableListOf<Pair<String, Boolean>>()

    /** How many times a superseded clamp was ended. */
    private var endedClamps = 0

    /** One configuration change as `CleverKeysService.onConfigurationChanged` hands it over. */
    private fun change(name: String, rotated: Boolean, clamps: Boolean) {
        restarts.onConfigurationChanged(
            rotated = rotated,
            clamp = { clamps },
            endSupersededClamp = { endedClamps++ },
        ) { clamped -> ran += name to clamped }
    }

    /** The looper runs everything queued, in order. */
    private fun drain() {
        while (queue.isNotEmpty()) queue.removeAt(0).run()
    }

    @Test
    fun aChangeWithNoClampRestartsAtOnce() {
        change("rotation", rotated = true, clamps = false)
        assertThat(ran).containsExactly("rotation" to false)
        assertWithMessage("nothing posted").that(queue).isEmpty()
        assertThat(restarts.isPending).isFalse()
    }

    @Test
    fun aClampedRotationPostsItsRestart() {
        change("rotation", rotated = true, clamps = true)
        assertWithMessage("posted, not run inside the change").that(ran).isEmpty()
        assertThat(queue).hasSize(1)
        drain()
        assertThat(ran).containsExactly("rotation" to true)
        assertWithMessage("its run clears its own pending slot").that(restarts.isPending).isFalse()
    }

    /** A non-rotation change (dark mode, font size) before the clamped rotation's restart ran. */
    @Test
    fun aLaterChangeBeforeThePostedRestartRanSupersedesIt_andKeepsTheClamp() {
        change("rotation", rotated = true, clamps = true)
        change("dark mode", rotated = false, clamps = false)

        assertWithMessage("the superseded restart is out of the queue; only the later one waits")
            .that(queue).hasSize(1)
        drain()
        assertWithMessage("one input restart, with the later configuration, still clamped (the screen is the clamped one)")
            .that(ran).containsExactly("dark mode" to true)
        assertWithMessage("a non-rotation change keeps the superseded clamp hold").that(endedClamps).isEqualTo(0)
    }

    /** Rotated and rotated back before the first rotation's restart ran; the second needs no clamp. */
    @Test
    fun aLaterRotationThatNeedsNoClampEndsTheSupersededHold_andRestartsAtOnce() {
        change("to landscape", rotated = true, clamps = true)
        change("back to portrait", rotated = true, clamps = false)

        assertWithMessage("the superseded clamp is released").that(endedClamps).isEqualTo(1)
        assertWithMessage("the later rotation restarts at once, unclamped").that(ran).containsExactly("back to portrait" to false)
        drain()
        assertWithMessage("the stale landscape restart never runs").that(ran).containsExactly("back to portrait" to false)
        assertThat(restarts.isPending).isFalse()
    }

    @Test
    fun aLaterRotationThatClampsAgainTakesOverWithoutReleasingTheHold() {
        change("to landscape", rotated = true, clamps = true)
        change("to reverse landscape", rotated = true, clamps = true)

        assertThat(endedClamps).isEqualTo(0)
        drain()
        assertThat(ran).containsExactly("to reverse landscape" to true)
    }

    /**
     * A superseded restart that runs anyway (taken off the queue before the later change removed
     * it) must not clear the slot that names the later restart: onDestroy then still removes it.
     */
    @Test
    fun aSupersededRunLeavesTheLaterRestartsSlot_soOnDestroyStillRemovesIt() {
        change("first", rotated = true, clamps = true)
        val first = queue.removeAt(0)   // the looper has taken it, not yet run it
        change("second", rotated = false, clamps = false)
        first.run()

        assertWithMessage("the later restart is still pending").that(restarts.isPending).isTrue()
        restarts.cancel()
        assertWithMessage("onDestroy removed the later restart").that(queue).isEmpty()
        assertThat(ran).containsExactly("first" to true)
    }

    @Test
    fun aRestartStillPostedDiesWithTheService() {
        change("rotation", rotated = true, clamps = true)
        restarts.cancel()
        drain()
        assertWithMessage("no restart on a dead service").that(ran).isEmpty()
        assertThat(restarts.isPending).isFalse()
    }
}
