package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * [SwipeCommitOrder] (robustness audit 2026-12-10, F11): swipe results commit in swipe order,
 * nothing is dropped for being late, and a swipe that never answers cannot hold the rest back
 * for longer than the stale limit. Pure.
 */
class SwipeCommitOrderTest {

    private var now = 0L
    private val order = SwipeCommitOrder(staleAfterMs = 10_000L, nowMs = { now })
    private val committed = mutableListOf<String>()

    @Test
    fun resultsInOrder_commitAtOnce() {
        val a = order.claim(); val b = order.claim()
        order.deliver(a) { committed += "a" }
        assertThat(committed).containsExactly("a")
        order.deliver(b) { committed += "b" }
        assertThat(committed).containsExactly("a", "b").inOrder()
    }

    @Test
    fun aLaterResult_waitsForTheEarlierOne() {
        val a = order.claim(); val b = order.claim(); val c = order.claim()
        order.deliver(c) { committed += "c" }
        order.deliver(b) { committed += "b" }
        assertThat(committed).isEmpty()
        order.deliver(a) { committed += "a" }
        assertThat(committed).containsExactly("a", "b", "c").inOrder()
    }

    @Test
    fun anAbandonedSwipe_releasesTheOnesAfterIt() {
        val a = order.claim(); val b = order.claim()
        order.deliver(b) { committed += "b" }
        order.abandon(a)
        assertThat(committed).containsExactly("b")
        assertThat(order.isPending(a)).isFalse()
    }

    @Test
    fun aSecondAnswerForTheSameSwipe_isIgnored() {
        val a = order.claim()
        order.deliver(a) { committed += "a" }
        order.deliver(a) { committed += "again" }
        order.abandon(a)
        assertThat(committed).containsExactly("a")
    }

    @Test
    fun aSwipeThatNeverAnswers_isAbandonedAfterTheStaleLimit() {
        val a = order.claim()
        now += 5_000L
        val b = order.claim()
        order.deliver(b) { committed += "b" }
        assertThat(committed).isEmpty() // a has waited 5 s: still owed its word
        now += 6_000L
        val c = order.claim() // a has now waited 11 s at the head: abandoned
        assertThat(committed).containsExactly("b")
        assertThat(order.isPending(a)).isFalse()
        assertThat(order.isPending(c)).isTrue()
        order.deliver(a) { committed += "late a" } // an answer after that is dropped
        assertThat(committed).containsExactly("b")
    }

    @Test
    fun clear_dropsEverythingWaiting() {
        val a = order.claim(); val b = order.claim()
        order.deliver(b) { committed += "b" }
        order.clear()
        order.deliver(a) { committed += "a" }
        assertThat(committed).isEmpty()
        val c = order.claim()
        order.deliver(c) { committed += "c" }
        assertThat(committed).containsExactly("c")
    }

    /**
     * L-12: each abandoned head restarted the clock for the swipe behind it, so two lost swipes
     * held a third back for two stale limits.
     */
    @Test
    fun twoStaleSwipesBothExpireByTheirOwnClaimTimeWithoutRefreshingWindow() {
        val a = order.claim()
        now += 1_000L
        val b = order.claim()
        now += 11_000L
        val c = order.claim()
        assertThat(order.isPending(a)).isFalse()
        assertThat(order.isPending(b)).isFalse()
        order.deliver(c) { committed += "c" }
        assertThat(committed).containsExactly("c")
    }

    /** The second swipe keeps its own whole limit. */
    @Test
    fun aSwipeBehindAStaleOneIsNotAbandonedWithIt() {
        order.claim()
        now += 6_000L
        val b = order.claim()
        now += 5_000L
        val c = order.claim() // a waited 11 s, b only 5 s
        order.deliver(c) { committed += "c" }
        assertThat(committed).isEmpty()
        order.deliver(b) { committed += "b" }
        assertThat(committed).containsExactly("b", "c").inOrder()
    }
}
