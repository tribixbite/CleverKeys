package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-JVM tests for [PredictionTaskRunner], the executor wrapper that owns the single-threaded
 * prediction executor and its in-flight tasks. Verifies shutdown interrupts running work, cancels
 * previous tasks on resubmit, and silently drops submissions after shutdown.
 *
 * The `background*` tests pin the WP9 audit M-2 fix: a prewarm (background slot) must never
 * cancel an in-flight swipe decode (foreground slot), while a decode still supersedes both an
 * older decode and an in-flight prewarm. See `docs/history/audits/remediation/3-core-ime.md` M-2.
 */
class PredictionTaskRunnerTest {

    @Test
    fun shutdownMarksExecutorShutdown() {
        val runner = PredictionTaskRunner()
        assertThat(runner.isShutdown).isFalse()

        runner.shutdown()

        assertThat(runner.isShutdown).isTrue()
    }

    @Test
    fun shutdownInterruptsRunningTask() {
        val runner = PredictionTaskRunner()
        val started = CountDownLatch(1)
        val interrupted = AtomicBoolean(false)
        val finished = CountDownLatch(1)

        runner.cancelAndSubmit {
            started.countDown()
            try {
                // Block until interrupted by shutdownNow().
                Thread.sleep(10_000)
            } catch (e: InterruptedException) {
                interrupted.set(true)
            } finally {
                finished.countDown()
            }
        }

        // Wait until the task is actually running, then shut down.
        assertThat(started.await(1, TimeUnit.SECONDS)).isTrue()
        runner.shutdown()

        // The running task must observe the interrupt and finish within 1s.
        assertThat(finished.await(1, TimeUnit.SECONDS)).isTrue()
        assertThat(interrupted.get()).isTrue()
    }

    @Test
    fun cancelAndSubmitCancelsPrevious() {
        val runner = PredictionTaskRunner()
        val firstStarted = CountDownLatch(1)
        val firstInterrupted = AtomicBoolean(false)
        val firstDone = CountDownLatch(1)

        // Submit a long-running first task.
        runner.cancelAndSubmit {
            firstStarted.countDown()
            try {
                Thread.sleep(10_000)
            } catch (e: InterruptedException) {
                firstInterrupted.set(true)
            } finally {
                firstDone.countDown()
            }
        }

        assertThat(firstStarted.await(1, TimeUnit.SECONDS)).isTrue()

        // Submitting a second task must cancel (interrupt) the first.
        val secondRan = CountDownLatch(1)
        runner.cancelAndSubmit { secondRan.countDown() }

        assertThat(firstDone.await(1, TimeUnit.SECONDS)).isTrue()
        assertThat(firstInterrupted.get()).isTrue()
        // Second task still executes on the (single-threaded) executor.
        assertThat(secondRan.await(1, TimeUnit.SECONDS)).isTrue()

        runner.shutdown()
    }

    /**
     * Robustness audit 2026-12-10, F11: a queued foreground submission (a swipe decode) runs
     * AFTER the one before it instead of cancelling it, so every swipe is answered, in order.
     */
    @Test
    fun submitQueuedKeepsTheEarlierTaskAndRunsInOrder() {
        val runner = PredictionTaskRunner()
        val firstStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val firstInterrupted = AtomicBoolean(false)
        val order = java.util.Collections.synchronizedList(ArrayList<String>())
        val done = CountDownLatch(2)

        runner.submitQueued {
            firstStarted.countDown()
            try {
                release.await(5, TimeUnit.SECONDS)
                order += "first"
            } catch (e: InterruptedException) {
                firstInterrupted.set(true)
            } finally {
                done.countDown()
            }
        }
        assertThat(firstStarted.await(1, TimeUnit.SECONDS)).isTrue()
        runner.submitQueued { order += "second"; done.countDown() }
        release.countDown()

        assertThat(done.await(5, TimeUnit.SECONDS)).isTrue()
        assertThat(firstInterrupted.get()).isFalse()
        assertThat(order).containsExactly("first", "second").inOrder()
        runner.shutdown()
    }

    /** F11: a queued decode still takes the thread from an in-flight prewarm. */
    @Test
    fun submitQueuedCancelsAnInFlightBackgroundTask() {
        val runner = PredictionTaskRunner()
        val bgStarted = CountDownLatch(1)
        val bgInterrupted = AtomicBoolean(false)
        val bgDone = CountDownLatch(1)
        runner.submitBackground {
            bgStarted.countDown()
            try { Thread.sleep(10_000) } catch (e: InterruptedException) { bgInterrupted.set(true) } finally { bgDone.countDown() }
        }
        assertThat(bgStarted.await(1, TimeUnit.SECONDS)).isTrue()
        val ran = CountDownLatch(1)
        runner.submitQueued { ran.countDown() }
        assertThat(bgDone.await(1, TimeUnit.SECONDS)).isTrue()
        assertThat(bgInterrupted.get()).isTrue()
        assertThat(ran.await(1, TimeUnit.SECONDS)).isTrue()
        runner.shutdown()
    }

    /**
     * M-2 core pin: a background submission (prewarm) must NOT cancel the running foreground
     * task (swipe decode). Before the two-slot split this was a silent lost swipe.
     */
    @Test
    fun submitBackgroundDoesNotCancelRunningForegroundTask() {
        val runner = PredictionTaskRunner()
        val decodeStarted = CountDownLatch(1)
        val decodeInterrupted = AtomicBoolean(false)
        val decodeCompleted = AtomicBoolean(false)
        val decodeDone = CountDownLatch(1)
        val release = CountDownLatch(1)

        runner.cancelAndSubmit {
            decodeStarted.countDown()
            try {
                // Stand in for the decode's work; released by the test, not by a cancel.
                if (!release.await(5, TimeUnit.SECONDS)) throw IllegalStateException("not released")
                decodeCompleted.set(!Thread.currentThread().isInterrupted)
            } catch (e: InterruptedException) {
                decodeInterrupted.set(true)
            } finally {
                decodeDone.countDown()
            }
        }
        assertThat(decodeStarted.await(1, TimeUnit.SECONDS)).isTrue()

        // Prewarm arrives while the decode runs — it must queue, not cancel.
        val warmRan = CountDownLatch(1)
        runner.submitBackground { warmRan.countDown() }

        release.countDown()
        assertThat(decodeDone.await(2, TimeUnit.SECONDS)).isTrue()
        assertThat(decodeInterrupted.get()).isFalse()
        assertThat(decodeCompleted.get()).isTrue()
        // The prewarm still runs afterwards on the single thread.
        assertThat(warmRan.await(2, TimeUnit.SECONDS)).isTrue()

        runner.shutdown()
    }

    /** A newer prewarm supersedes an older prewarm (same slot). */
    @Test
    fun submitBackgroundCancelsPreviousBackgroundTask() {
        val runner = PredictionTaskRunner()
        val firstStarted = CountDownLatch(1)
        val firstInterrupted = AtomicBoolean(false)
        val firstDone = CountDownLatch(1)

        runner.submitBackground {
            firstStarted.countDown()
            try {
                Thread.sleep(10_000)
            } catch (e: InterruptedException) {
                firstInterrupted.set(true)
            } finally {
                firstDone.countDown()
            }
        }
        assertThat(firstStarted.await(1, TimeUnit.SECONDS)).isTrue()

        val secondRan = CountDownLatch(1)
        runner.submitBackground { secondRan.countDown() }

        assertThat(firstDone.await(1, TimeUnit.SECONDS)).isTrue()
        assertThat(firstInterrupted.get()).isTrue()
        assertThat(secondRan.await(1, TimeUnit.SECONDS)).isTrue()

        runner.shutdown()
    }

    /** The user's gesture wins the thread: a decode cancels an in-flight prewarm. */
    @Test
    fun cancelAndSubmitCancelsRunningBackgroundTask() {
        val runner = PredictionTaskRunner()
        val warmStarted = CountDownLatch(1)
        val warmInterrupted = AtomicBoolean(false)
        val warmDone = CountDownLatch(1)

        runner.submitBackground {
            warmStarted.countDown()
            try {
                Thread.sleep(10_000)
            } catch (e: InterruptedException) {
                warmInterrupted.set(true)
            } finally {
                warmDone.countDown()
            }
        }
        assertThat(warmStarted.await(1, TimeUnit.SECONDS)).isTrue()

        val decodeRan = CountDownLatch(1)
        runner.cancelAndSubmit { decodeRan.countDown() }

        assertThat(warmDone.await(1, TimeUnit.SECONDS)).isTrue()
        assertThat(warmInterrupted.get()).isTrue()
        assertThat(decodeRan.await(1, TimeUnit.SECONDS)).isTrue()

        runner.shutdown()
    }

    /**
     * A cancelled predecessor that never consumes its interrupt must not leak the flag into
     * the next task — tasks treat `isInterrupted` as "I was superseded, drop my result", so a
     * leaked flag is a silently discarded decode.
     */
    @Test
    fun interruptFromCancelledTaskDoesNotLeakIntoNextTask() {
        val runner = PredictionTaskRunner()
        val warmStarted = CountDownLatch(1)
        val warmRelease = CountDownLatch(1)
        val warmDone = CountDownLatch(1)

        // Busy task that IGNORES interrupts entirely (never blocks, never clears the flag).
        runner.submitBackground {
            warmStarted.countDown()
            while (warmRelease.count > 0L) { /* spin until released, ignoring interrupts */ }
            warmDone.countDown()
        }
        assertThat(warmStarted.await(1, TimeUnit.SECONDS)).isTrue()

        val sawInterrupt = AtomicBoolean(true)
        val decodeRan = CountDownLatch(1)
        runner.cancelAndSubmit {
            sawInterrupt.set(Thread.currentThread().isInterrupted)
            decodeRan.countDown()
        }
        // Let the interrupted-but-oblivious predecessor finish so the decode can start.
        warmRelease.countDown()
        assertThat(warmDone.await(2, TimeUnit.SECONDS)).isTrue()

        assertThat(decodeRan.await(2, TimeUnit.SECONDS)).isTrue()
        assertThat(sawInterrupt.get()).isFalse()

        runner.shutdown()
    }

    /**
     * Review 2026-11-14 (swipe, low): `ExecutorService.submit` stores whatever a task throws
     * in its Future, and nothing ever reads these Futures — so an Error thrown by a decode or
     * a prewarm vanished without a log line. The runner must hand every throwable a task lets
     * escape to its error sink (the adapters log it), for both slots.
     */
    @Test
    fun aThrowableEscapingATaskReachesTheErrorSink() {
        val reported = java.util.concurrent.LinkedBlockingQueue<Throwable>()
        val runner = PredictionTaskRunner(onTaskError = { reported.add(it) })
        val error = StackOverflowError("decode recursion")
        val failure = IllegalStateException("prewarm failed")

        runner.cancelAndSubmit { throw error }
        assertThat(reported.poll(2, TimeUnit.SECONDS)).isSameInstanceAs(error)
        runner.submitBackground { throw failure }
        assertThat(reported.poll(2, TimeUnit.SECONDS)).isSameInstanceAs(failure)

        // The worker survives: the next task still runs.
        val ran = CountDownLatch(1)
        runner.cancelAndSubmit { ran.countDown() }
        assertThat(ran.await(2, TimeUnit.SECONDS)).isTrue()
        runner.shutdown()
    }

    @Test
    fun submitAfterShutdownIsSilentlyDropped() {
        val runner = PredictionTaskRunner()
        runner.shutdown()

        val ran = AtomicBoolean(false)
        // Must not throw RejectedExecutionException; the task is simply dropped.
        runner.cancelAndSubmit { ran.set(true) }

        // Give any (erroneously) scheduled task a brief window; it should never run.
        Thread.sleep(50)
        assertThat(ran.get()).isFalse()
        assertThat(runner.isShutdown).isTrue()
    }

    // ── submitBackgroundUnlessRunning (2026-12-11): a keyboard show must not restart a warm-up ──

    /**
     * The CI emulator's show/hide loop: a second warm-up for the same key while the first is still
     * running is dropped, and the first runs to completion, uninterrupted.
     */
    @Test
    fun aSameKeyBackgroundTaskInFlightIsKeptAndTheNewOneDropped() {
        val runner = PredictionTaskRunner()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val completed = CountDownLatch(1)
        val firstInterrupted = AtomicBoolean(false)
        val secondRan = AtomicBoolean(false)
        try {
            assertThat(runner.submitBackgroundUnlessRunning("en") {
                started.countDown()
                try {
                    release.await()
                    completed.countDown()
                } catch (e: InterruptedException) {
                    firstInterrupted.set(true)
                }
            }).isTrue()
            assertThat(started.await(1, TimeUnit.SECONDS)).isTrue()
            assertThat(runner.submitBackgroundUnlessRunning("en") { secondRan.set(true) }).isFalse()
            release.countDown()
            assertThat(completed.await(1, TimeUnit.SECONDS)).isTrue()
            Thread.sleep(50)
        } finally {
            runner.shutdown()
        }
        assertThat(firstInterrupted.get()).isFalse()
        assertThat(secondRan.get()).isFalse()
    }

    /** A different key (another language pair) still supersedes the running warm-up. */
    @Test
    fun aDifferentKeySupersedesTheRunningBackgroundTask() {
        val runner = PredictionTaskRunner()
        val started = CountDownLatch(1)
        val firstInterrupted = CountDownLatch(1)
        val secondRan = CountDownLatch(1)
        try {
            runner.submitBackgroundUnlessRunning("en") {
                started.countDown()
                try {
                    Thread.sleep(10_000)
                } catch (e: InterruptedException) {
                    firstInterrupted.countDown()
                }
            }
            assertThat(started.await(1, TimeUnit.SECONDS)).isTrue()
            assertThat(runner.submitBackgroundUnlessRunning("de") { secondRan.countDown() }).isTrue()
            assertThat(firstInterrupted.await(1, TimeUnit.SECONDS)).isTrue()
            assertThat(secondRan.await(1, TimeUnit.SECONDS)).isTrue()
        } finally {
            runner.shutdown()
        }
    }

    /** Once the keyed task has finished, the same key is submitted again (a later show re-checks). */
    @Test
    fun aFinishedSameKeyTaskDoesNotBlockTheNextSubmission() {
        val runner = PredictionTaskRunner()
        try {
            val first = CountDownLatch(1)
            assertThat(runner.submitBackgroundUnlessRunning("en") { first.countDown() }).isTrue()
            assertThat(first.await(1, TimeUnit.SECONDS)).isTrue()
            // The Future is done shortly after the body returns.
            Thread.sleep(50)
            val second = CountDownLatch(1)
            assertThat(runner.submitBackgroundUnlessRunning("en") { second.countDown() }).isTrue()
            assertThat(second.await(1, TimeUnit.SECONDS)).isTrue()
        } finally {
            runner.shutdown()
        }
    }

    /**
     * Audit M-20: a queued decode leaves the background task that prepares what it needs, and only
     * that one; the interrupt of a cancelled one never reaches the decode.
     */
    @Test
    fun aQueuedTaskKeepsOnlyTheBackgroundTaskItNeeds() {
        for ((needs, kept) in listOf("en" to true, "de" to false, null to false)) {
            val runner = PredictionTaskRunner()
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val interrupted = AtomicBoolean(false)
            val decodeSawInterrupt = AtomicBoolean(true)
            val decoded = CountDownLatch(1)
            try {
                runner.submitBackground("en") {
                    started.countDown()
                    try {
                        release.await()
                    } catch (e: InterruptedException) {
                        interrupted.set(true)
                        Thread.currentThread().interrupt() // as a build that only checks the flag
                    }
                }
                assertThat(started.await(1, TimeUnit.SECONDS)).isTrue()
                runner.submitQueued(needs) {
                    decodeSawInterrupt.set(Thread.currentThread().isInterrupted)
                    decoded.countDown()
                }
                release.countDown()
                assertThat(decoded.await(1, TimeUnit.SECONDS)).isTrue()
            } finally {
                runner.shutdown()
            }
            // Not asserted for the cancelled ones: release and interrupt race there.
            if (kept) assertThat(interrupted.get()).isFalse()
            assertThat(decodeSawInterrupt.get()).isFalse()
        }
    }

    /** An unkeyed submitBackground (a re-warm) still replaces a keyed one in flight. */
    @Test
    fun anUnkeyedSubmissionReplacesAKeyedOneInFlight() {
        val runner = PredictionTaskRunner()
        val started = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val rewarm = CountDownLatch(1)
        try {
            runner.submitBackgroundUnlessRunning("en") {
                started.countDown()
                try {
                    Thread.sleep(10_000)
                } catch (e: InterruptedException) {
                    interrupted.countDown()
                }
            }
            assertThat(started.await(1, TimeUnit.SECONDS)).isTrue()
            runner.submitBackground { rewarm.countDown() }
            assertThat(interrupted.await(1, TimeUnit.SECONDS)).isTrue()
            assertThat(rewarm.await(1, TimeUnit.SECONDS)).isTrue()
        } finally {
            runner.shutdown()
        }
    }
}
