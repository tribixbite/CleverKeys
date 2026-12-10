package tribixbite.cleverkeys

/**
 * Why the keyboard process last died, reduced to what a memory investigation needs
 * (Android 17 memory-limit plan `docs/plans/2026-12-09-android17-memory-limits-test-plan.md`
 * §3.4 D1 and §5 P1).
 *
 * Pure: it takes the fields of an `android.app.ApplicationExitInfo` as plain values
 * ([ProcessExit]), so the mapping is tested on the plain JVM (`ProcessExitClassifierTest`) and
 * [ProcessExitRecorder] is the only code that touches the platform class.
 *
 * The reason codes are written out here instead of referencing `ApplicationExitInfo.REASON_*`:
 * those fields are API 30+ (lint's InlinedApi), [REASON_MEMORY_LIMITER] is newer than this
 * project's compileSdk, and `ProcessExitRecorderTest` pins every value against the SDK's own
 * constant so a typo cannot hide.
 */
object ProcessExitClassifier {

    /** `ApplicationExitInfo.REASON_UNKNOWN`. */
    const val REASON_UNKNOWN = 0

    /** `REASON_EXIT_SELF`: the process called `System.exit`. */
    const val REASON_EXIT_SELF = 1

    /** `REASON_SIGNALED`: killed by an OS signal; [ProcessExit.status] holds the signal number. */
    const val REASON_SIGNALED = 2

    /** `REASON_LOW_MEMORY`: the low memory killer, reported only where the device supports it. */
    const val REASON_LOW_MEMORY = 3

    /** `REASON_CRASH`: an uncaught Java/Kotlin exception. */
    const val REASON_CRASH = 4

    /** `REASON_CRASH_NATIVE`: a native crash (ONNX Runtime, a codec). */
    const val REASON_CRASH_NATIVE = 5

    /** `REASON_ANR`. */
    const val REASON_ANR = 6

    /** `REASON_INITIALIZATION_FAILURE`. */
    const val REASON_INITIALIZATION_FAILURE = 7

    /** `REASON_PERMISSION_CHANGE`. */
    const val REASON_PERMISSION_CHANGE = 8

    /** `REASON_EXCESSIVE_RESOURCE_USAGE`: the system killed it for CPU or other resource abuse. */
    const val REASON_EXCESSIVE_RESOURCE_USAGE = 9

    /** `REASON_USER_REQUESTED` (force stop, a "clear data"). */
    const val REASON_USER_REQUESTED = 10

    /** `REASON_USER_STOPPED` (the user profile stopped). */
    const val REASON_USER_STOPPED = 11

    /** `REASON_DEPENDENCY_DIED` (a provider it depended on died). */
    const val REASON_DEPENDENCY_DIED = 12

    /** `REASON_OTHER`; on Android 17.0 and 17.1 the memory limiter's kill also reports this. */
    const val REASON_OTHER = 13

    /** `REASON_FREEZER` (API 33). */
    const val REASON_FREEZER = 14

    /** `REASON_PACKAGE_STATE_CHANGE` (API 34). */
    const val REASON_PACKAGE_STATE_CHANGE = 15

    /** `REASON_PACKAGE_UPDATED` (API 34): the app was updated. */
    const val REASON_PACKAGE_UPDATED = 16

    /**
     * `REASON_MEMORY_LIMITER` (API 37.2, Android 17 QPR2): "Application process was killed because
     * it exceeded the system memory limits." A raw value because compileSdk (34) has no such
     * field; the behaviour-changes page gives the number (plan §1.1).
     */
    const val REASON_MEMORY_LIMITER = 17

    /** `OsConstants.SIGKILL`: the signal both lmkd and the limiter use. */
    const val SIGKILL = 9

    /**
     * What the description of a 17.0/17.1 limiter kill contains (`"MemoryLimiter:AnonSwap"`, plan
     * §1.1). Matched as the prefix only: the page says the description carries "other information"
     * too, and its format is not guaranteed stable.
     */
    const val MEMORY_LIMITER_DESCRIPTION_MARKER = "MemoryLimiter"

    /**
     * Classify one exit.
     *
     * @param lowMemoryKillReportSupported `ActivityManager.isLowMemoryKillReportSupported()`:
     *   where it is false, an lmkd kill reaches the app as [REASON_SIGNALED] with [SIGKILL]
     *   instead of [REASON_LOW_MEMORY], so such an exit is classified [ExitCategory.LOW_MEMORY]
     *   with [ExitClassification.inferred] set.
     */
    fun classify(exit: ProcessExit, lowMemoryKillReportSupported: Boolean): ExitClassification =
        when (exit.reason) {
            REASON_MEMORY_LIMITER -> ExitClassification(ExitCategory.MEMORY_LIMITER)
            REASON_OTHER ->
                if (exit.description?.contains(MEMORY_LIMITER_DESCRIPTION_MARKER) == true) {
                    ExitClassification(ExitCategory.MEMORY_LIMITER)
                } else {
                    ExitClassification(ExitCategory.OTHER)
                }
            REASON_LOW_MEMORY -> ExitClassification(ExitCategory.LOW_MEMORY)
            REASON_SIGNALED ->
                if (exit.status == SIGKILL && !lowMemoryKillReportSupported) {
                    ExitClassification(ExitCategory.LOW_MEMORY, inferred = true)
                } else {
                    ExitClassification(ExitCategory.SIGNALED)
                }
            REASON_EXCESSIVE_RESOURCE_USAGE -> ExitClassification(ExitCategory.EXCESSIVE_RESOURCE_USAGE)
            REASON_CRASH -> ExitClassification(ExitCategory.CRASH)
            REASON_CRASH_NATIVE -> ExitClassification(ExitCategory.CRASH_NATIVE)
            REASON_ANR -> ExitClassification(ExitCategory.ANR)
            REASON_INITIALIZATION_FAILURE -> ExitClassification(ExitCategory.INITIALIZATION_FAILURE)
            REASON_EXIT_SELF -> ExitClassification(ExitCategory.EXIT_SELF)
            REASON_USER_REQUESTED, REASON_USER_STOPPED -> ExitClassification(ExitCategory.USER)
            REASON_PERMISSION_CHANGE, REASON_DEPENDENCY_DIED, REASON_PACKAGE_STATE_CHANGE,
            REASON_PACKAGE_UPDATED -> ExitClassification(ExitCategory.SYSTEM_LIFECYCLE)
            REASON_FREEZER -> ExitClassification(ExitCategory.FREEZER)
            else -> ExitClassification(ExitCategory.OTHER)
        }

    /**
     * The one log line for [exit]. Deliberately leaves out `getDescription()`: for a crash it can
     * carry an exception message, and an exception message can quote text the user typed. Only
     * whether the limiter marker was present is kept (it is folded into the category).
     *
     * @param nowMillis wall clock, for the "how long ago" figure.
     */
    fun summary(exit: ProcessExit, classification: ExitClassification, nowMillis: Long): String {
        val ageSeconds = ((nowMillis - exit.timestampMillis).coerceAtLeast(0L)) / 1000L
        val inferred = if (classification.inferred) " (inferred)" else ""
        return "category=${classification.category}$inferred memory=${classification.category.memoryPressure} " +
            "reason=${exit.reason} status=${exit.status} importance=${exit.importance} " +
            "pssKb=${exit.pssKb} rssKb=${exit.rssKb} at=${exit.timestampMillis} ageS=$ageSeconds"
    }
}

/**
 * The fields of an `ApplicationExitInfo` the classifier reads. The description is held only for
 * classification and never logged or stored (see [ProcessExitClassifier.summary]).
 */
data class ProcessExit(
    val reason: Int,
    /** Exit status for [ProcessExitClassifier.REASON_EXIT_SELF], the signal for SIGNALED. */
    val status: Int,
    val description: String?,
    val timestampMillis: Long,
    /** `getImportance()` at death: 100 foreground ... 400 cached. */
    val importance: Int,
    /** Last sampled PSS in KiB; the platform says it is not the exact figure at death. */
    val pssKb: Long,
    val rssKb: Long,
)

/** What an exit says about memory. [memoryPressure] marks the two kinds a memory leak can cause. */
enum class ExitCategory(val memoryPressure: Boolean) {
    /** Android 17's per-app memory limiter (REASON_MEMORY_LIMITER, or OTHER + "MemoryLimiter"). */
    MEMORY_LIMITER(true),

    /** The device-wide low memory killer (lmkd). */
    LOW_MEMORY(true),

    EXCESSIVE_RESOURCE_USAGE(false),
    CRASH(false),
    CRASH_NATIVE(false),
    ANR(false),
    INITIALIZATION_FAILURE(false),

    /** Killed by a signal other than an lmkd kill (e.g. `am kill`, `kill -9` from a shell). */
    SIGNALED(false),
    EXIT_SELF(false),

    /** Force stop or the user profile stopping. */
    USER(false),

    /** Package updated, permission changed, a dependency died: the system restarting the app. */
    SYSTEM_LIFECYCLE(false),

    /** Killed while frozen in the cached state (API 33+). */
    FREEZER(false),
    OTHER(false),
}

/**
 * @property inferred true when the category is a deduction rather than what the platform reported
 *   (an lmkd kill on a device that cannot report lmkd kills as such).
 */
data class ExitClassification(val category: ExitCategory, val inferred: Boolean = false)
