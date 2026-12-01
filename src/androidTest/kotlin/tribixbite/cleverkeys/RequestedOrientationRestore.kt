package tribixbite.cleverkeys

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.util.Log
import androidx.test.core.app.ActivityScenario

/**
 * Puts the screen back in the orientation a test started in after the test set its activity's
 * `requestedOrientation` (r37, Saga .144 lying flat with auto-rotate on): setting it back to
 * UNSPECIFIED alone leaves the display where the test turned it, because a phone lying flat
 * reports no orientation for the sensor to follow, so every later test ran in landscape (two
 * ExtraKeysConfigActivityComposeTest failures, six rotation cases skipped by
 * [UserRotation.requirePortrait]).
 *
 * Requests [startOrientation] (a `Configuration.ORIENTATION_*` read before the test rotated),
 * waits up to [timeoutMs] for the activity to report it, then hands the orientation back to the
 * system (UNSPECIFIED). An unknown start (square displays) only does the hand-back. Never throws
 * for a device that does not turn back: it logs at error level instead, so the test's own result
 * is the one reported. Call from the test thread, in a `finally` or an `@After`.
 */
internal fun <A : Activity> ActivityScenario<A>.restoreOrientation(
    startOrientation: Int,
    tag: String,
    timeoutMs: Long = 10_000L,
) {
    val requested = when (startOrientation) {
        Configuration.ORIENTATION_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        Configuration.ORIENTATION_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        else -> null
    }
    if (requested != null) {
        onActivity { it.requestedOrientation = requested }
        val deadline = System.currentTimeMillis() + timeoutMs
        var now = Configuration.ORIENTATION_UNDEFINED
        while (System.currentTimeMillis() < deadline) {
            onActivity { now = it.resources.configuration.orientation }
            if (now == startOrientation) break
            Thread.sleep(100)
        }
        if (now != startOrientation) {
            Log.e(tag, "orientation not restored: wanted $startOrientation, still $now after $timeoutMs ms")
        }
    }
    onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
}

/** The orientation the scenario's activity reports now (`Configuration.ORIENTATION_*`). */
internal fun <A : Activity> ActivityScenario<A>.currentOrientation(): Int {
    var orientation = Configuration.ORIENTATION_UNDEFINED
    onActivity { orientation = it.resources.configuration.orientation }
    return orientation
}
