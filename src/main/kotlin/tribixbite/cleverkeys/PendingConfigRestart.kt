package tribixbite.cleverkeys

/**
 * The input restart + configuration refresh that `CleverKeysService.onConfigurationChanged` runs
 * for each configuration change, and the one a clamped rotation POSTS instead of running at once
 * (N1 r41: posted, it waits behind the layout traversal the clamp scheduled, so the short window
 * reaches the window manager first).
 *
 * A second configuration change before that posted restart ran supersedes it (`9c061c11e`, pre-tag
 * audit 2026-12-02): left queued as well, the older one applied its stale configuration and
 * restarted input once more, and its run cleared the pending slot that named the newer restart,
 * which onDestroy then could not remove. The superseded restart owned the clamp hold: a rotation
 * that needs no clamp ends it, any other change keeps it (the screen is still the clamped one) and
 * takes over its restart, posted like it.
 *
 * Pure (the service hands in its `Handler`'s post and remove), so the bookkeeping is tested on
 * the JVM ([PendingConfigRestartTest]); the service keeps the window, the clamp and the restart.
 * Main thread only, like the service callbacks that drive it.
 *
 * @param post queues a restart behind the work already queued (`Handler.post`).
 * @param remove takes a queued restart out (`Handler.removeCallbacks`).
 */
internal class PendingConfigRestart(
    private val post: (Runnable) -> Unit,
    private val remove: (Runnable) -> Unit,
) {
    /** The posted restart that has not run yet; null when none is queued. */
    private var pending: Runnable? = null

    /** True while a posted restart has not run (nor been superseded or cancelled). */
    val isPending: Boolean get() = pending != null

    /**
     * One configuration change, in the order the service always ran it: a restart still posted is
     * taken out of the queue; [clamp] runs only for a rotation ([rotated]) and says whether it
     * clamped the window; a superseded clamp is ended through [endSupersededClamp] when this
     * rotation needs none; then [restart] runs now, or is posted when a clamp holds the window
     * (this change's own, or the superseded one's that a non-rotation change keeps). [restart]
     * receives that "clamped" answer.
     */
    fun onConfigurationChanged(
        rotated: Boolean,
        clamp: () -> Boolean,
        endSupersededClamp: () -> Unit,
        restart: (clamped: Boolean) -> Unit,
    ) {
        val superseded = supersede()
        val clampedNow = rotated && clamp()
        if (superseded && rotated && !clampedNow) endSupersededClamp()
        val clamped = clampedNow || (superseded && !rotated)
        lateinit var run: Runnable
        run = Runnable {
            // Only this change's own posted restart: a later one replaced the slot.
            if (pending === run) pending = null
            restart(clamped)
        }
        if (clamped) {
            pending = run
            post(run)
        } else {
            run.run()
        }
    }

    /** A restart still posted must not run on a dead service (onDestroy). */
    fun cancel() {
        pending?.let(remove)
        pending = null
    }

    /** Takes a restart still posted out of the queue; true when there was one. */
    private fun supersede(): Boolean {
        val superseded = pending?.also(remove) != null
        pending = null
        return superseded
    }
}
