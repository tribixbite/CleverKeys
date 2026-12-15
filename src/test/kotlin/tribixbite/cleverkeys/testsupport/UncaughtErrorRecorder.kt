package tribixbite.cleverkeys.testsupport

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Replaces the JVM's default uncaught-exception handler for a test that lets an error escape
 * onto a background thread on purpose, records what arrives, and restores the previous handler
 * on [close].
 *
 * Why: such an error otherwise reaches the default handler, which prints
 * `Exception in thread "DefaultDispatcher-worker-N" …` to stderr. GitHub's Java problem matcher
 * turns that line into a red error annotation on a job that passed (Release run 49368235357,
 * 2026-12-14: three "simulated" annotations). Recording it also lets the test assert that the
 * error really escaped instead of being swallowed.
 *
 * Coroutines deliver an uncaught failure through the worker thread's handler, which (no
 * per-thread handler set) is its ThreadGroup, which forwards to the default handler set here.
 * On the pure JVM kotlinx-coroutines' Android pre-handler fails first (no `android.os.Build`),
 * so a second throwable, a RuntimeException carrying the original as suppressed, may arrive as
 * well: [awaitEscaped] matches the original anywhere in the cause/suppressed graph.
 *
 * Use with `use { }`; the handler is process-wide, so tests that use it must not run in parallel
 * with each other (runPureTests runs classes one at a time).
 */
class UncaughtErrorRecorder : AutoCloseable {
    private val previous: Thread.UncaughtExceptionHandler? = Thread.getDefaultUncaughtExceptionHandler()
    private val recorded = CopyOnWriteArrayList<Throwable>()
    private val monitor = Object()

    init {
        Thread.setDefaultUncaughtExceptionHandler { _, error ->
            recorded += error
            synchronized(monitor) { monitor.notifyAll() }
        }
    }

    /** Everything delivered to the handler so far. */
    val errors: List<Throwable> get() = recorded.toList()

    /**
     * Waits up to [timeoutMs] for [error] (by identity) to reach the handler, directly or as a
     * cause or suppressed exception of what arrived, and returns whether it did.
     */
    fun awaitEscaped(error: Throwable, timeoutMs: Long = 5_000): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        synchronized(monitor) {
            while (recorded.none { it.contains(error) }) {
                val leftMs = (deadline - System.nanoTime()) / 1_000_000
                if (leftMs <= 0) return false
                monitor.wait(leftMs)
            }
        }
        return true
    }

    override fun close() {
        Thread.setDefaultUncaughtExceptionHandler(previous)
    }

    private companion object {
        /** True when [target] is this throwable or sits anywhere in its cause/suppressed graph. */
        fun Throwable.contains(target: Throwable, seen: MutableSet<Throwable> = HashSet()): Boolean {
            if (this === target) return true
            if (!seen.add(this)) return false
            return (cause?.contains(target, seen) == true) || suppressed.any { it.contains(target, seen) }
        }
    }
}
