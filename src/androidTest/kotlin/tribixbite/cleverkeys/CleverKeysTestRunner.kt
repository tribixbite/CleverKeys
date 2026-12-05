package tribixbite.cleverkeys

import android.app.ActivityManager
import android.content.Context
import android.os.Bundle
import android.util.Log
import androidx.test.runner.AndroidJUnitRunner

/**
 * The instrumentation runner for every androidTest (`testInstrumentationRunner` in build.gradle):
 * [AndroidJUnitRunner], plus one step when the instrumentation finishes. It removes the app's
 * own tasks, so none is left in recents for the next `pm clear` to remove.
 *
 * ## Why (CI runs 47443644377, 47454186502, 47460615620; 2026-12-04)
 *
 * Under the orchestrator with `clearPackageData`, a test's instrumentation process was killed
 * 33–50 ms after it forked, before it attached, and the run reported "Test instrumentation
 * process crashed" with no exception from the app. Each time, logcat showed:
 *
 * ```
 * ActivityTaskManager: Destroy timeout of remove-task, attempt to kill Task{… A=10192:tribixbite.cleverkeys.debug}
 * ActivityManager: Killing 15192:tribixbite.cleverkeys.debug/u0a192 (adj -10000): remove task
 * ActivityManager: Process ProcessRecord{… 15192:tribixbite.cleverkeys.debug/u0a192} failed to attach
 * ```
 *
 * The previous test had closed its activity (ActivityScenario saw DESTROYED), but the system
 * still held the finishing ActivityRecord in its task while the close transition ran. The
 * orchestrator then cleared the app's data, which calls `RecentTasks.removeTasksByPackageName`,
 * i.e. `removeTask(task, killProcess = true)`. On API 34, `ActivityTaskSupervisor.cleanUpRemovedTask`
 * defers that kill by `KILL_TASK_PROCESSES_TIMEOUT_MS` (1 s) when the top activity is finishing
 * but not yet stopped, and the timeout's `killTaskProcessesIfPossible` picks processes by
 * PACKAGE, not by the task's own pid. The orchestrator starts the next test about one second
 * after the clear; when that start came a few ms early, the new process was the one killed.
 *
 * `AppTask.finishAndRemoveTask` removes the task from recents with `killProcess = false`, so the
 * clear finds no task of ours and arms no kill. It runs here, after the last test of the
 * instrumentation, which under the orchestrator is after every test. Tasks of the test APK
 * (`InstrumentationActivityInvoker$EmptyActivity`) belong to another uid and cannot be removed
 * from this process; their timeout only kills test-APK processes, never the instrumentation.
 * `.github/scripts/emulator-ci.sh` fails a shard on any remove-task timeout of the app's tasks.
 */
class CleverKeysTestRunner : AndroidJUnitRunner() {

    override fun finish(resultCode: Int, results: Bundle?) {
        removeAppTasks()
        super.finish(resultCode, results)
    }

    /** Finishes and removes every task of the app under test; never throws. */
    private fun removeAppTasks() {
        try {
            val am = targetContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return
            val tasks = am.appTasks
            if (tasks.isNotEmpty()) Log.i(TAG, "removing ${tasks.size} app task(s) before finishing")
            for (task in tasks) {
                try {
                    task.finishAndRemoveTask()
                } catch (e: IllegalArgumentException) {
                    // Already gone between the listing and this call: nothing left to remove.
                    Log.d(TAG, "task already removed: ${e.message}")
                }
            }
        } catch (e: RuntimeException) {
            // A cleanup step must not turn a finished run into a crash; the CI logcat gate
            // still reports a task this missed.
            Log.w(TAG, "could not remove the app's tasks", e)
        }
    }

    private companion object {
        const val TAG = "CleverKeysTestRunner"
    }
}
