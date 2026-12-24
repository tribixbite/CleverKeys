package tribixbite.cleverkeys.ml.gesture

/**
 * Keeps a word decode that lands after its press was already recorded out of the NEXT prompt
 * (Swipe Debug screen's recorded sessions; change audit 2026-12-18, nit). A word press waits at
 * most the screen's word timeout for its decode; one that times out is recorded with the field
 * as it was ([pressTimedOut]). Its decode may still come: the IME delivers swipe results in
 * swipe order (`SwipeCommitOrder`), so the first decode to arrive after a timed-out press is
 * that press's, not the next one's ([isLate]). Its committed text also lands in the field the
 * next prompt reads, so the next record strips it ([stripLateCommit]).
 *
 * A timed-out press stops being owed a decode after [lateLimitMs]: `SwipeCommitOrder` abandons a
 * swipe after 10 s, so a later result is never committed. A decode that found no word arrives as
 * an empty one and settles the debt too (audit L-12); before, the next press's word was taken
 * for it. Pure, pinned by `LateDecodeFilterTest`.
 */
class LateDecodeFilter(private val lateLimitMs: Long = DEFAULT_LATE_LIMIT_MS) {

    /** Uptimes at which word presses were recorded without their decode, oldest first. */
    private val owed = ArrayDeque<Long>()

    /** The text of the last late decode, to strip from the next record's field; null when none. */
    var lateCommit: String? = null
        private set

    /** A word press was recorded (its timeout fired) or undone at [atUptimeMs] without its decode. */
    fun pressTimedOut(atUptimeMs: Long) {
        owed.addLast(atUptimeMs)
    }

    /**
     * A decode of [word] arrived at [atUptimeMs]. True when it belongs to a press already
     * recorded: the caller drops it, and [lateCommit] holds its text for the next record. An empty
     * [word] typed nothing, so an earlier late text still in the field stays the one to strip.
     */
    fun isLate(word: String, atUptimeMs: Long): Boolean {
        while (owed.isNotEmpty() && atUptimeMs - owed.first() > lateLimitMs) owed.removeFirst()
        if (owed.isEmpty()) return false
        owed.removeFirst()
        if (word.isNotEmpty()) lateCommit = word
        return true
    }

    /**
     * [committed] (the field at a record) without a late decode's text that landed in front of
     * this prompt's own output. Only the next record after a late decode is corrected; the late
     * text is forgotten either way, so a later prompt asking for the same word keeps its answer.
     */
    fun stripLateCommit(committed: String): String {
        val late = lateCommit ?: return committed
        lateCommit = null
        if (late.isEmpty()) return committed
        val text = committed.trimStart()
        return if (text.startsWith(late)) text.substring(late.length).trimStart() else committed
    }

    /** The field was emptied outside a record (undo): no late text is left in it to strip. */
    fun fieldCleared() {
        lateCommit = null
    }

    /** A new session: nothing owed. */
    fun reset() {
        owed.clear()
        lateCommit = null
    }

    companion object {
        /** `SwipeCommitOrder`'s stale limit: past it the IME commits no result for the swipe. */
        const val DEFAULT_LATE_LIMIT_MS = tribixbite.cleverkeys.SwipeCommitOrder.DEFAULT_STALE_AFTER_MS
    }
}
