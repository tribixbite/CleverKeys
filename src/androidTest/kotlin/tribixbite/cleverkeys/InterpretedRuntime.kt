package tribixbite.cleverkeys

import android.content.pm.ApplicationInfo
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse

/**
 * Whether the app under test runs its bytecode INTERPRETED: neither JIT-compiled nor AOT-compiled.
 *
 * That happens when the system has the JIT turned off (`dalvik.vm.usejit=false`) and the app is
 * debuggable, because ART never AOT-compiles a debuggable app (dexopt status `run-from-apk`).
 * GrapheneOS ships exactly that: no JIT, AOT at install, so the debug test app runs about 5x slower
 * than on stock Android on the same phone (Pixel 8 Pro, 2026-12-08: English dictionary load median
 * 2815 ms against 572 ms). A release install there is AOT-compiled and is not affected.
 *
 * A latency budget measured on such a runtime says nothing about the shipped app, so performance
 * gates skip there: a test that is only a budget through [assumeCompiled], a budget inside a
 * test that also checks behaviour through [assertBudget] (the behaviour checks still run).
 * Functional tests must not use this: they should wait on a condition with a deadline instead of
 * a fixed sleep, and pass on any venue.
 */
internal object InterpretedRuntime {

    /** Computed once per process: both inputs are fixed for the life of the run. */
    val isInterpreted: Boolean by lazy {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val debuggable = (target.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        // An unset property means the platform default, which is JIT on.
        val jitOff = ImeTestSupport.shell("getprop dalvik.vm.usejit").trim() == "false"
        debuggable && jitOff
    }

    /** Skips the calling test (JUnit assumption) when [isInterpreted]; [what] names the budget. */
    fun assumeCompiled(what: String) {
        assumeFalse(
            "$what: a latency budget is meaningless on an interpreted runtime " +
                "(debuggable app with dalvik.vm.usejit=false, e.g. GrapheneOS)",
            isInterpreted,
        )
    }

    /**
     * A latency gate: asserts [withinBudget] on a compiled runtime; on an interpreted one it only
     * logs a miss, so the test's functional checks keep running and reporting there.
     */
    fun assertBudget(message: String, withinBudget: Boolean) {
        if (!isInterpreted) {
            assertTrue(message, withinBudget)
        } else if (!withinBudget) {
            Log.w(TAG, "budget not enforced on an interpreted runtime: $message")
        }
    }

    private const val TAG = "InterpretedRuntime"
}
