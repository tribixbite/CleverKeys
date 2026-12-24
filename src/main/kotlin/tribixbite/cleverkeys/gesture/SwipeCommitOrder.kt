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
 * A swipe that is never resolved would hold every later word back, so one that has waited at the
 * head longer than [staleAfterMs] when another swipe claims or delivers is abandoned. Its wait
 * counts from its own claim, or from the last swipe that WAS resolved before it (a decode starts
 * when the previous one is done). An abandoned swipe gives the next no fresh limit, or a row of
 * lost swipes would hold a word back for one limit each (audit L-12). Every path
 * in `InputCoordinator` resolves its swipe; the limit only bounds the damage of a missed one.
 *
 * @param nowMs monotonic clock (ms); injectable for tests.
 */
class SwipeCommitOrder(
    private val staleAfterMs: Long = DEFAULT_STALE_AFTER_MS,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    /** A resolved swipe: its commit, or nothing; [stale] when it was given up on, not answered. */
    private class Resolution(val action: (() -> Unit)?, val stale: Boolean = false)

    private var lastClaimed = 0L
    private var nextToRun = 1L
    /** When each swipe not yet run was claimed (for [staleAfterMs]). */
    private val claimedAtMs = HashMap<Long, Long>()
    /** When a swipe was last resolved by its own answer. */
    private var lastAnswerMs = Long.MIN_VALUE
    private val resolved = TreeMap<Long, Resolution>()

    /** Claims the next swipe's place in the order. */
    fun claim(): Long {
        expireStaleHead()
        lastClaimed++
        claimedAtMs[lastClaimed] = nowMs()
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
        claimedAtMs.clear()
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
            claimedAtMs.remove(nextToRun)
            nextToRun++
            if (!head.stale) lastAnswerMs = nowMs()
            head.action?.invoke()
        }
    }

    /** Abandons every head in turn that has waited longer than [staleAfterMs]. */
    private fun expireStaleHead() {
        while (nextToRun <= lastClaimed && !resolved.containsKey(nextToRun)) {
            val claimed = claimedAtMs[nextToRun] ?: return
            if (nowMs() - maxOf(claimed, lastAnswerMs) <= staleAfterMs) return
            resolved[nextToRun] = Resolution(null, stale = true)
            drain()
        }
    }

    companion object {
        /** Longer than any cold decode measured (4.6 s on emulators). */
        const val DEFAULT_STALE_AFTER_MS = 10_000L
    }
}
