package tribixbite.cleverkeys

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import kotlin.concurrent.thread

/**
 * Records why the keyboard process last died (Android 17 memory-limit plan §5 P1, test D1/D2).
 *
 * Before this, nothing in the app read `ActivityManager.getHistoricalProcessExitReasons`, so a
 * kill by Android 17's per-app memory limiter or by lmkd looked, from the app's own log, exactly
 * like a normal restart. On every service start (API 30+) [recordInBackground] reads the exits
 * the platform kept for this package, classifies each one not seen before with
 * [ProcessExitClassifier], and writes one line per exit under the `CleverKeys/Memory` tag that
 * `onTrimMemory` already uses, so a bug report's logcat shows the trim levels and the kill side
 * by side.
 *
 * Persistent record, small and private: a device-protected SharedPreferences file
 * ([PREFS_NAME]) holding the newest exit's timestamp (so each exit is logged once) and the summary
 * line of the newest exit and of the newest memory-pressure exit. A summary holds reason codes,
 * importance, PSS/RSS and timestamps; never the platform's description (a crash's description can
 * quote an exception message, and so typed text). The file is outside the Auto Backup allowlist
 * (`res/xml/backup_rules.xml`), and device-protected so it works before first unlock, when the
 * keyboard can already be running.
 *
 * TODO(memory-plan P1): show [lastMemoryExit] in a diagnostics surface (Settings → About or the
 * bug-report export) once one exists; today it reaches the user only through logcat.
 */
object ProcessExitRecorder {

    /** The tag `CleverKeysService.onTrimMemory` logs under. */
    const val TAG = "CleverKeys/Memory"

    /** Device-protected SharedPreferences file of the record. */
    const val PREFS_NAME = "process_exit_record"

    internal const val KEY_LAST_SEEN = "last_seen_timestamp_ms"
    internal const val KEY_LAST_EXIT = "last_exit"
    internal const val KEY_LAST_MEMORY_EXIT = "last_memory_exit"

    /** How many exits to ask the platform for; it keeps a bounded history per package anyway. */
    internal const val MAX_READ = 8

    /** At most this many lines per start (a first run after install sees the whole history). */
    internal const val MAX_LOGGED = 3

    /**
     * The platform API level. A seam, as in `SystemMotionAllowance.platformSdk`: android.jar stubs
     * leave `Build.VERSION.SDK_INT` at 0.
     */
    @Volatile
    internal var platformSdk: () -> Int = { Build.VERSION.SDK_INT }

    /** Android 11+, where `getHistoricalProcessExitReasons` exists. Annotated so lint sees the guard. */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.R)
    internal fun supported(): Boolean = platformSdk() >= Build.VERSION_CODES.R

    /**
     * Read and record on a short-lived background thread: the read is a binder call into
     * system_server and the record a disk write, neither of which belongs in `onCreate` on the
     * main thread. A failure is logged and dropped; diagnostics must never take the keyboard down.
     */
    fun recordInBackground(context: Context) {
        if (!supported()) return
        val app = context.applicationContext ?: context
        thread(name = "ck-exit-reasons", isDaemon = true) {
            try {
                record(app, System.currentTimeMillis())
            } catch (e: RuntimeException) {
                // SecurityException from a restricted profile, a dead binder, an unreadable prefs file.
                Log.w(TAG, "exit reasons not recorded: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Read, classify, log and store the exits newer than the last one recorded.
     *
     * @return the newly seen exits with their classification, newest first (empty below API 30).
     */
    internal fun record(context: Context, nowMillis: Long): List<Pair<ProcessExit, ExitClassification>> {
        if (!supported()) return emptyList()
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            ?: return emptyList()
        return recordFrom(context, activityManager, nowMillis)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun recordFrom(
        context: Context,
        activityManager: ActivityManager,
        nowMillis: Long,
    ): List<Pair<ProcessExit, ExitClassification>> {
        val prefs = prefs(context)
        val lastSeen = prefs.getLong(KEY_LAST_SEEN, 0L)
        val fresh = activityManager.getHistoricalProcessExitReasons(context.packageName, 0, MAX_READ)
            .map(::toProcessExit)
            .filter { it.timestampMillis > lastSeen }
            .sortedByDescending { it.timestampMillis }
        if (fresh.isEmpty()) return emptyList()

        val lmkReported = ActivityManager.isLowMemoryKillReportSupported()
        val classified = fresh.map { it to ProcessExitClassifier.classify(it, lmkReported) }
        classified.take(MAX_LOGGED).forEach { (exit, classification) ->
            Log.i(TAG, "process exit: ${ProcessExitClassifier.summary(exit, classification, nowMillis)}")
        }
        if (classified.size > MAX_LOGGED) {
            Log.i(TAG, "process exit: ${classified.size - MAX_LOGGED} older exits not logged")
        }

        val (newestExit, newestClass) = classified.first()
        val editor = prefs.edit()
            .putLong(KEY_LAST_SEEN, newestExit.timestampMillis)
            .putString(KEY_LAST_EXIT, ProcessExitClassifier.summary(newestExit, newestClass, newestExit.timestampMillis))
        classified.firstOrNull { it.second.category.memoryPressure }?.let { (exit, classification) ->
            // Age 0: a stored line is read later, so "seconds ago" would be wrong by then.
            editor.putString(KEY_LAST_MEMORY_EXIT, ProcessExitClassifier.summary(exit, classification, exit.timestampMillis))
        }
        editor.apply()
        return classified
    }

    /** The newest memory-pressure exit's summary line, or null if none was ever recorded. */
    fun lastMemoryExit(context: Context): String? = prefs(context).getString(KEY_LAST_MEMORY_EXIT, null)

    private fun prefs(context: Context): SharedPreferences =
        context.createDeviceProtectedStorageContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @RequiresApi(Build.VERSION_CODES.R)
    private fun toProcessExit(info: ApplicationExitInfo): ProcessExit = ProcessExit(
        reason = info.reason,
        status = info.status,
        description = info.description,
        timestampMillis = info.timestamp,
        importance = info.importance,
        pssKb = info.pss,
        rssKb = info.rss,
    )
}
