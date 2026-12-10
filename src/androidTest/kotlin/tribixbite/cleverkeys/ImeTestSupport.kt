package tribixbite.cleverkeys

import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.inputmethod.InputMethodManager
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage

/**
 * The shared way an instrumented test makes the debug CleverKeys the keyboard, waits for it to
 * show, and says what state the system was in when it did not (CI keyboard stall, 2026-12-03).
 *
 * ## Why one helper
 *
 * Eleven test classes each ran `ime enable` + `ime set` and threw the output away, then polled
 * `CleverKeysService.getInstance()` for 15 s. On the GitHub emulators and emulator.wtf two things
 * made that poll time out with the service NEVER created in the test process (`shown=null`,
 * `<no connection>`), which is not a CleverKeys code path at all:
 *
 *  1. **A stale binding.** When the debug CleverKeys was already the default IME, `ime set` to it
 *     changed nothing; the orchestrator force-stops the app process (the IME's process too) before
 *     each test, so the system held a binding to a dead process and the test field's first
 *     `startInput` got "waiting for connection" with nothing asking again. [selectCleverKeys]
 *     switches to another enabled IME first in that case, so every test binds afresh, as it does on
 *     a phone whose default is another keyboard.
 *  1b. **A selection the system undid.** The orchestrator clears the app's data before each test;
 *     the input method manager answers ACTION_PACKAGE_DATA_CLEARED by resetting the default IME,
 *     and when that broadcast landed after the test's `ime set` the field was served by the stock
 *     IME. [selectCleverKeys] drains broadcasts first and requires the selection to hold.
 *  2. **A show request lost before the IME process exists.** Seen as `ImeTracker … onFailed at
 *     PHASE_CLIENT_VIEW_SERVED` with the service still null. [awaitKeyboard] asks the focused field
 *     of this process for the keyboard ONCE more (restartInput + showSoftInput) when, and only when,
 *     the service has not been created by [REREQUEST_AFTER_MS].
 *
 * ## Why the single re-request cannot turn a real bug into a pass
 *
 * It fires only while `CleverKeysService.getInstance()` is null: the request never reached any
 * CleverKeys code, so there is no app behaviour for it to paper over (a user in that state taps the
 * field again). If the service exists but does not show its view, nothing is re-requested and the
 * caller's own condition decides. It is logged at warning level (tag [TAG]) so a run that needed it
 * can be counted, and the final assertion is the caller's unchanged condition with the same deadline.
 *
 * Every timeout message ends with [diagnostics]: the focused window and app, and the input method
 * manager's binding state, so a red run says which of the states above it was in.
 */
internal object ImeTestSupport {

    const val TAG = "ImeTestSupport"

    /** How long a field may wait for the keyboard service to exist before it asks once more. */
    const val REREQUEST_AFTER_MS = 4_000L

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    /** The debug CleverKeys IME component (`<applicationId>/<service class>`). */
    val component: String
        get() = "${instrumentation.targetContext.packageName}/tribixbite.cleverkeys.CleverKeysService"

    /** A shell command as the shell uid (UiAutomation), read to EOF so it has completed. */
    fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText().trim() }

    /** The secure-settings default IME, or "" when unset ("null"). */
    fun defaultIme(): String = shell("settings get secure default_input_method").let { if (it == "null") "" else it }

    /**
     * Makes CleverKeys the keyboard with a FRESH binding and returns the IME to give back to
     * [restoreIme]. When CleverKeys is already the default (a previous test died before its
     * tearDown, or a CI image left it selected), another enabled IME is selected first, so the
     * system drops its binding to the force-stopped process and binds anew (stall cause 1 above).
     * Fails when `ime set` does not report the selection, which every caller used to ignore.
     */
    fun selectCleverKeys(): String {
        val original = defaultIme()
        val enable = shell("ime enable $component")
        if (original == component) {
            val other = shell("ime list -s").lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && it != component }
            if (other != null) {
                val away = shell("ime set $other")
                Log.i(TAG, "CleverKeys was already the default; switched to $other first: $away")
            }
        }
        // The orchestrator clears the app's data before each test, and the input method manager
        // answers that package's ACTION_PACKAGE_DATA_CLEARED by resetting the selection to the
        // system default; delivered after our `ime set`, it silently undid it (run 47202372682,
        // API 34: the test window focused and served, `mCurMethodId=…LatinIME`, CleverKeys never
        // started). Let pending broadcasts drain first, then require the selection to HOLD.
        //
        // Emulators only (2026-12-07). On a real Samsung (Galaxy Tab S11, Android 16) MARs freezes
        // cached apps and the broadcasts queued for them are INFINITE_DEFER, so the queue never
        // goes idle and neither `wait-for-broadcast-idle` nor `wait-for-broadcast-barrier` returns:
        // the call hung a full device run for 9 h here. A client-side `timeout` does not help:
        // the wait runs inside system_server, which keeps the output pipe open (readText() blocks
        // on), and each abandoned wait stays there until reboot. The 3-attempt hold check below
        // is what catches a late reset on a real device.
        if (isEmulator()) shell("am wait-for-broadcast-idle")
        var out = ""
        var held = false
        for (attempt in 1..3) {
            out = shell("ime set $component")
            check("selected" in out) { "ime set $component did not select it: '$out' (ime enable: '$enable')" }
            held = selectionHolds()
            if (held) break
            Log.w(TAG, "ime set $component did not hold (attempt $attempt): default is '${defaultIme()}'")
        }
        check(held) { "default_input_method is '${defaultIme()}' after ime set $component (3 attempts)" }
        // Nothing to give back when CleverKeys was the original: it is selected again now.
        return if (original == component) "" else original
    }

    /** CI and emulator.wtf images (goldfish/ranchu); the broadcast drain is safe only there. */
    internal fun isEmulator(): Boolean =
        Build.HARDWARE in setOf("goldfish", "ranchu") || Build.FINGERPRINT.startsWith("generic") ||
            Build.PRODUCT.startsWith("sdk_") || Build.PRODUCT.contains("emulator")

    /** True when CleverKeys is the default within 3 s and still is 1 s later. */
    private fun selectionHolds(): Boolean {
        val deadline = SystemClock.uptimeMillis() + 3_000L
        while (defaultIme() != component && SystemClock.uptimeMillis() < deadline) Thread.sleep(50L)
        if (defaultIme() != component) return false
        Thread.sleep(1_000L)
        return defaultIme() == component
    }

    /** Puts back the IME [selectCleverKeys] returned; a blank value leaves the selection alone. */
    fun restoreIme(original: String) {
        if (original.isNotBlank() && original != "null") shell("ime set $original")
    }

    /** Lines of [text] that start (after indentation) with one of [keys]; the first [limit]. */
    private fun linesStartingWith(text: String, keys: List<String>, limit: Int): List<String> =
        text.lineSequence().map { it.trim() }.filter { line -> keys.any { line.startsWith(it) } }.distinct().take(limit).toList()

    /**
     * The focused window and app, and the input method manager's binding: enough to tell "no
     * window focus", "bound to another client" and "no connection to the IME process" apart.
     * Safe to call from any thread except the main thread (shell commands block).
     */
    fun diagnostics(): String = try {
        val window = linesStartingWith(
            shell("dumpsys window displays"),
            listOf("mCurrentFocus=", "mFocusedApp=", "mTopFocusedDisplayId="),
            limit = 4,
        )
        val ime = linesStartingWith(
            shell("dumpsys input_method"),
            listOf(
                "mCurMethodId=", "mCurId=", "mCurClient=", "mCurFocusedWindow=", "mCurFocusedWindowClient=",
                "mHasMainConnection=", "mHasVisibleConnection=", "mBoundToMethod=", "mLastBindTime=",
                "mInputShown=", "mVisibleBound=", "mCurToken=", "mIsInteractive=",
            ),
            limit = 14,
        )
        " [window: ${window.joinToString(" | ")}] [input_method: ${ime.joinToString(" | ")}]" +
            " [default=${defaultIme()}] [service=${CleverKeysService.getInstance() != null}]"
    } catch (e: Exception) {
        " [diagnostics unavailable: $e]"
    }

    /**
     * Asks the focused view of a resumed activity in THIS process for the keyboard once more:
     * restartInput then showSoftInput. Returns what it did, for the log. Main thread only.
     * Activities of another process (a WebView test process, the test APK's host) are out of
     * reach; for them this reports "no focused view here" and the wait goes on unchanged.
     */
    private fun rerequestOnMain(): String {
        val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).firstOrNull()
            ?: return "no resumed activity in this process"
        val view = activity.currentFocus ?: return "no focused view in ${activity.javaClass.simpleName}"
        val imm = activity.getSystemService(InputMethodManager::class.java)
        imm.restartInput(view)
        val accepted = imm.showSoftInput(view, 0)
        return "restartInput + showSoftInput on ${view.javaClass.simpleName} in ${activity.javaClass.simpleName} " +
            "(windowFocus=${activity.hasWindowFocus()}, accepted=$accepted)"
    }

    /**
     * Waits until the live keyboard's predictor has loaded its main dictionary; false at the
     * deadline. On a fresh install (CI clears the app's data before every test) the dictionary
     * loads in the background after the keyboard shows: 6.7 s on the GitHub API 34 emulator (run
     * 47194745260, `AsyncDictionaryLoader: Dictionary loaded in 6661ms`). Until then every typed
     * word is unknown (`dictSize=0`): it gets no suggestions and the learn funnel does not pair it,
     * so a test that types sooner reads an empty bar or an unlearned pair. A person types into a
     * keyboard whose dictionary is loaded; so do the tests. Call from the test thread.
     */
    fun awaitPredictorReady(timeoutMs: Long = 30_000L): Boolean {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (SystemClock.uptimeMillis() < deadline) {
            var ready = false
            instrumentation.runOnMainSync {
                val service = CleverKeysService.getInstance() ?: return@runOnMainSync
                val coordinator = CleverKeysService::class.java.getDeclaredField("_predictionCoordinator")
                    .apply { isAccessible = true }.get(service) as PredictionCoordinator?
                ready = (coordinator?.getWordPredictor() as? WordPredictor)?.isReady() == true
            }
            if (ready) return true
            Thread.sleep(100L)
        }
        return false
    }

    /**
     * Waits for [condition] through the caller's own poller [within] (each test class polls on the
     * main thread or the test thread as its readers need), for at most [timeoutMs]. If the keyboard
     * service still does not exist after [REREQUEST_AFTER_MS], the field is asked once more (see the
     * class KDoc for why that is safe); [rerequest] false (a wait that is not the first show of the
     * keyboard) never re-requests and only adds the diagnostics. On timeout throws an AssertionError naming [what], the
     * caller's [state] and [diagnostics]. Call from the test thread.
     */
    fun awaitKeyboard(
        what: String,
        timeoutMs: Long = 15_000L,
        within: (Long, () -> Boolean) -> Boolean,
        state: () -> String,
        rerequest: Boolean = true,
        condition: () -> Boolean,
    ) {
        val start = SystemClock.uptimeMillis()
        if (within(minOf(REREQUEST_AFTER_MS, timeoutMs), condition)) return
        var serviceExists = false
        instrumentation.runOnMainSync { serviceExists = CleverKeysService.getInstance() != null }
        if (rerequest && !serviceExists) {
            // Re-selected first when something reverted the selection after selectCleverKeys
            // (the system's own reset; a test never deselects mid-wait). Logged like the request.
            val selected = defaultIme()
            if (selected != component) {
                Log.w(TAG, "default IME is '$selected' ${SystemClock.uptimeMillis() - start} ms into '$what'; selecting CleverKeys again")
                shell("ime set $component")
            }
            var did = ""
            instrumentation.runOnMainSync { did = rerequestOnMain() }
            Log.w(TAG, "no keyboard service ${SystemClock.uptimeMillis() - start} ms into '$what'; re-requested once: $did;${diagnostics()}")
        }
        val left = timeoutMs - (SystemClock.uptimeMillis() - start)
        if (left > 0 && within(left, condition)) return
        throw AssertionError("timed out waiting for $what (${state()})${diagnostics()}")
    }
}
