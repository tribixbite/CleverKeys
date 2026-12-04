package tribixbite.cleverkeys

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [DeferredBarNotice]: the process-text "copied to the clipboard" notice must survive the
 * returning field's own input-view start (it was shown and cleared within 1 ms on every
 * emulator, 2026-12-03), and must still reach the user when no input view starts.
 */
class DeferredBarNoticeTest {

    /** A fake main-thread scheduler plus a record of every output, in order. */
    private class Rig(keyboardOnScreen: Boolean) {
        val out = mutableListOf<String>()
        var onScreen = keyboardOnScreen
        private val queued = mutableListOf<Pair<Runnable, Long>>()

        val notice = DeferredBarNotice(
            schedule = { r, ms -> queued += r to ms },
            unschedule = { r -> queued.removeAll { it.first === r } },
            showOnBar = { m -> out += "bar($m)" },
            showOnBarIfShown = { m -> if (onScreen) { out += "bar($m)"; true } else false },
            toast = { m -> out += "toast($m)" },
            graceMs = 2_000L,
        )

        fun pendingDelays() = queued.map { it.second }

        /** Run every queued callback, as the handler would once its delay passed. */
        fun elapse() {
            val due = queued.toList()
            queued.clear()
            due.forEach { it.first.run() }
        }
    }

    @Test
    fun theNoticeShowsWhenTheFieldsInputViewStarts_notBefore() {
        val rig = Rig(keyboardOnScreen = true)
        rig.notice.show("copied")
        assertEquals("nothing is shown before the input view starts", emptyList<String>(), rig.out)
        rig.notice.onInputViewStarted()
        assertEquals(listOf("bar(copied)"), rig.out)
        rig.elapse()
        assertEquals("the fallback must not show it a second time", listOf("bar(copied)"), rig.out)
    }

    @Test
    fun withNoInputViewStart_theFallbackUsesTheBarWhileTheKeyboardIsOnScreen() {
        val rig = Rig(keyboardOnScreen = true)
        rig.notice.show("copied")
        assertEquals(listOf(2_000L), rig.pendingDelays())
        rig.elapse()
        assertEquals(listOf("bar(copied)"), rig.out)
    }

    @Test
    fun withTheKeyboardHidden_theFallbackIsAToast() {
        val rig = Rig(keyboardOnScreen = false)
        rig.notice.show("copied")
        rig.elapse()
        assertEquals(listOf("toast(copied)"), rig.out)
    }

    @Test
    fun anInputViewStartWithNothingPendingShowsNothing() {
        val rig = Rig(keyboardOnScreen = true)
        rig.notice.onInputViewStarted()
        rig.notice.show("copied")
        rig.notice.onInputViewStarted()
        rig.notice.onInputViewStarted()
        assertEquals("one notice, shown once", listOf("bar(copied)"), rig.out)
    }

    @Test
    fun aNewerNoticeReplacesOneNotYetShown_andKeepsOneFallback() {
        val rig = Rig(keyboardOnScreen = false)
        rig.notice.show("first")
        rig.notice.show("second")
        assertEquals("the first fallback is cancelled", listOf(2_000L), rig.pendingDelays())
        rig.elapse()
        assertEquals(listOf("toast(second)"), rig.out)
    }
}
