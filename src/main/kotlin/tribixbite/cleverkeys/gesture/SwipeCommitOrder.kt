package tribixbite.cleverkeys

import java.util.TreeMap

/**
 * Commits swipe results in the order the swipes were made (robustness audit 2026-12-10, F11).
 * Pure JVM; main thread only (`SwipeCommitOrderTest`).
 *
 * Each swipe [claim]s a number when it ends. Its decode, on whichever engine, later [deliver]s a
 * commit action or [abandon]s the swipe (nothing to commit: an empty or failed decode, a field
 * that changed). An action runs only once every earlier swipe has been resolved, so a slow first
 * decode (a cold model, a trie rebuild, a loaded phone: 1.0 to 4.6 s on emulators) delays the
 * second word instead of losing the first. Before, every engine callback dropped a result that
 * was no longer the newest swipe's (review 2026-11-14 M16, whose requirement was ORDER), so the
 * first of two quick words vanished.
 *
 * A swipe that is never resolved would hold every later word back, so one that has been at the
 * head longer than [staleAfterMs] when another swipe claims or delivers is abandoned. Every path
 * in `InputCoordinator` resolves its swipe; the limit only bounds the damage of a missed one.
 *
 * @param nowMs monotonic clock (ms); injectable for tests.
 */
class SwipeCommitOrder(
    private val staleAfterMs: Long = DEFAULT_STALE_AFTER_MS,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    /** A resolved swipe: its commit, or nothing. */
    private class Resolution(val action: (() -> Unit)?)

    private var lastClaimed = 0L
    private var nextToRun = 1L
    /** When the swipe now at the head became the head (for [staleAfterMs]). */
    private var headSinceMs = 0L
    private val resolved = TreeMap<Long, Resolution>()

    /** Claims the next swipe's place in the order. */
    fun claim(): Long {
        expireStaleHead()
        lastClaimed++
        if (lastClaimed == nextToRun) headSinceMs = nowMs()
        return lastClaimed
    }

    /** Swipe [sequence]'s commit: runs now if every earlier swipe is resolved, else when they are. */
    fun deliver(sequence: Long, action: () -> Unit) = resolve(sequence, Resolution(action))

    /** Swipe [sequence] has nothing to commit; later swipes need not wait for it. */
    fun abandon(sequence: Long) = resolve(sequence, Resolution(null))

    /** Whether [sequence] is claimed and not yet resolved. */
    fun isPending(sequence: Long): Boolean =
        sequence in nextToRun..lastClaimed && !resolved.containsKey(sequence)

    /** Drops every pending swipe and commit (the coordinator is closing). */
    fun clear() {
        resolved.clear()
        nextToRun = lastClaimed + 1
    }

    private fun resolve(sequence: Long, resolution: Resolution) {
        // A late answer for a swipe already abandoned (stale, or cleared) is dropped.
        if (sequence < nextToRun || sequence > lastClaimed || resolved.containsKey(sequence)) return
        resolved[sequence] = resolution
        expireStaleHead()
        drain()
    }

    /** Runs resolved swipes from the head of the order until one is still pending. */
    private fun drain() {
        while (true) {
            val head = resolved.remove(nextToRun) ?: return
            nextToRun++
            headSinceMs = nowMs()
            head.action?.invoke()
        }
    }

    /** Abandons the head when it has waited longer than [staleAfterMs] and others are queued. */
    private fun expireStaleHead() {
        if (nextToRun > lastClaimed || resolved.containsKey(nextToRun)) return
        if (nowMs() - headSinceMs <= staleAfterMs) return
        resolved[nextToRun] = Resolution(null)
        drain()
    }

    companion object {
        /** Longer than any cold decode measured (4.6 s on emulators). */
        const val DEFAULT_STALE_AFTER_MS = 10_000L
    }
}
