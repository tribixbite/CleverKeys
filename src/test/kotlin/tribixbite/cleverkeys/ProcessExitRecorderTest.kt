package tribixbite.cleverkeys

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.util.Log
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.ProcessExitClassifier as C

/**
 * The reader half of the Android 17 memory-limit plan's P1 (§5; test D1's mock companion): on
 * service start, `ProcessExitRecorder` reads `getHistoricalProcessExitReasons`, logs each exit not
 * seen before once, under `CleverKeys/Memory`, without the description, and keeps a small record.
 *
 * Mock tier: android.jar for `ApplicationExitInfo`/`ActivityManager`, MockK for the platform
 * objects, [TypedFakePreferences] for the record.
 */
class ProcessExitRecorderTest {

    private val logged = mutableListOf<String>()
    private val prefs = TypedFakePreferences()
    private val activityManager = mockk<ActivityManager>()
    private var history: List<ApplicationExitInfo> = emptyList()
    private lateinit var context: Context
    private val originalSdk = ProcessExitRecorder.platformSdk

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.i(ProcessExitRecorder.TAG, capture(logged)) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        mockkStatic(ActivityManager::class)
        every { ActivityManager.isLowMemoryKillReportSupported() } returns true
        every { activityManager.getHistoricalProcessExitReasons(PACKAGE, 0, ProcessExitRecorder.MAX_READ) } answers { history }

        val protectedContext = mockk<Context>()
        every { protectedContext.getSharedPreferences(ProcessExitRecorder.PREFS_NAME, Context.MODE_PRIVATE) } returns prefs
        context = mockk()
        every { context.packageName } returns PACKAGE
        every { context.getSystemService(Context.ACTIVITY_SERVICE) } returns activityManager
        every { context.createDeviceProtectedStorageContext() } returns protectedContext
        ProcessExitRecorder.platformSdk = { 34 }
    }

    @After
    fun tearDown() {
        ProcessExitRecorder.platformSdk = originalSdk
        unmockkAll()
    }

    @Test
    fun theClassifiersReasonCodesAreTheSdksOwn() {
        val pinned = mapOf(
            C.REASON_UNKNOWN to ApplicationExitInfo.REASON_UNKNOWN,
            C.REASON_EXIT_SELF to ApplicationExitInfo.REASON_EXIT_SELF,
            C.REASON_SIGNALED to ApplicationExitInfo.REASON_SIGNALED,
            C.REASON_LOW_MEMORY to ApplicationExitInfo.REASON_LOW_MEMORY,
            C.REASON_CRASH to ApplicationExitInfo.REASON_CRASH,
            C.REASON_CRASH_NATIVE to ApplicationExitInfo.REASON_CRASH_NATIVE,
            C.REASON_ANR to ApplicationExitInfo.REASON_ANR,
            C.REASON_INITIALIZATION_FAILURE to ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
            C.REASON_PERMISSION_CHANGE to ApplicationExitInfo.REASON_PERMISSION_CHANGE,
            C.REASON_EXCESSIVE_RESOURCE_USAGE to ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
            C.REASON_USER_REQUESTED to ApplicationExitInfo.REASON_USER_REQUESTED,
            C.REASON_USER_STOPPED to ApplicationExitInfo.REASON_USER_STOPPED,
            C.REASON_DEPENDENCY_DIED to ApplicationExitInfo.REASON_DEPENDENCY_DIED,
            C.REASON_OTHER to ApplicationExitInfo.REASON_OTHER,
            C.REASON_FREEZER to ApplicationExitInfo.REASON_FREEZER,
            C.REASON_PACKAGE_STATE_CHANGE to ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE,
            C.REASON_PACKAGE_UPDATED to ApplicationExitInfo.REASON_PACKAGE_UPDATED,
        )
        for ((ours, sdk) in pinned) assertWithMessage("code $sdk").that(ours).isEqualTo(sdk)
        assertWithMessage("REASON_MEMORY_LIMITER, API 37.2 (not in compileSdk 34)").that(C.REASON_MEMORY_LIMITER).isEqualTo(17)
        // OsConstants.SIGKILL is filled in by native code at runtime (0 in android.jar): POSIX's 9.
        assertWithMessage("SIGKILL").that(C.SIGKILL).isEqualTo(9)
    }

    @Test
    fun belowAndroid11NothingIsReadAndNothingStarts() {
        ProcessExitRecorder.platformSdk = { 29 }
        assertWithMessage("API 29").that(ProcessExitRecorder.record(context, NOW)).isEmpty()
        ProcessExitRecorder.recordInBackground(context)
        verify(exactly = 0) { context.getSystemService(any<String>()) }
        verify(exactly = 0) { context.applicationContext }
    }

    @Test
    fun aLimiterKillIsLoggedOnceWithoutItsDescriptionAndRecorded() {
        history = listOf(
            info(C.REASON_MEMORY_LIMITER, 9, "MemoryLimiter:AnonSwap secret-typed-text", at = NOW - 60_000),
            info(C.REASON_PACKAGE_UPDATED, 0, null, at = NOW - 3_600_000),
        )

        val first = ProcessExitRecorder.record(context, NOW)

        assertWithMessage("both exits, newest first").that(first.map { it.second.category })
            .containsExactly(ExitCategory.MEMORY_LIMITER, ExitCategory.SYSTEM_LIFECYCLE).inOrder()
        assertWithMessage("one line per exit").that(logged).hasSize(2)
        assertWithMessage("first line").that(logged[0])
            .isEqualTo("process exit: category=MEMORY_LIMITER memory=true reason=17 status=9 importance=125 " +
                "pssKb=150000 rssKb=210000 at=${NOW - 60_000} ageS=60")
        assertWithMessage("no description in any line").that(logged.joinToString()).doesNotContain("secret")
        assertWithMessage("last seen").that(prefs.values[ProcessExitRecorder.KEY_LAST_SEEN]).isEqualTo(NOW - 60_000)
        assertWithMessage("memory exit recorded").that(ProcessExitRecorder.lastMemoryExit(context))
            .startsWith("category=MEMORY_LIMITER memory=true reason=17")
        assertWithMessage("nothing private stored").that(prefs.values.values.joinToString()).doesNotContain("secret")

        logged.clear()
        assertWithMessage("second start, same history").that(ProcessExitRecorder.record(context, NOW + 1_000)).isEmpty()
        assertWithMessage("nothing logged twice").that(logged).isEmpty()

        history = listOf(info(C.REASON_CRASH, 0, "x", at = NOW + 5_000)) + history
        val third = ProcessExitRecorder.record(context, NOW + 10_000)
        assertWithMessage("only the new exit").that(third.map { it.second.category }).containsExactly(ExitCategory.CRASH)
        assertWithMessage("the memory record keeps the last memory kill")
            .that(ProcessExitRecorder.lastMemoryExit(context)).startsWith("category=MEMORY_LIMITER")
        assertWithMessage("last exit is the crash").that(prefs.values[ProcessExitRecorder.KEY_LAST_EXIT] as String)
            .startsWith("category=CRASH")
    }

    @Test
    fun anLmkdSigkillIsLowMemoryWhereTheDeviceCannotReportIt() {
        every { ActivityManager.isLowMemoryKillReportSupported() } returns false
        history = listOf(info(C.REASON_SIGNALED, 9, null, at = NOW - 1_000))
        val result = ProcessExitRecorder.record(context, NOW)
        assertWithMessage("inferred low memory").that(result.single().second)
            .isEqualTo(ExitClassification(ExitCategory.LOW_MEMORY, inferred = true))
        assertWithMessage("recorded").that(ProcessExitRecorder.lastMemoryExit(context)).startsWith("category=LOW_MEMORY (inferred)")
    }

    @Test
    fun aFirstRunLogsAtMostThreeLinesAndCountsTheRest() {
        history = (1..6).map { info(C.REASON_SIGNALED, 15, null, at = NOW - it * 1_000L) }
        assertWithMessage("all six returned").that(ProcessExitRecorder.record(context, NOW)).hasSize(6)
        assertWithMessage("lines").that(logged).hasSize(ProcessExitRecorder.MAX_LOGGED + 1)
        assertWithMessage("count line").that(logged.last()).isEqualTo("process exit: 3 older exits not logged")
        assertWithMessage("no memory exit").that(ProcessExitRecorder.lastMemoryExit(context)).isNull()
    }

    @Test
    fun noHistoryWritesNothing() {
        assertWithMessage("empty").that(ProcessExitRecorder.record(context, NOW)).isEmpty()
        assertWithMessage("no write").that(prefs.commits).isEqualTo(0)
        assertWithMessage("no log").that(logged).isEmpty()
    }

    private fun info(reason: Int, status: Int, description: String?, at: Long): ApplicationExitInfo {
        val info = mockk<ApplicationExitInfo>()
        every { info.reason } returns reason
        every { info.status } returns status
        every { info.description } returns description
        every { info.timestamp } returns at
        every { info.importance } returns 125
        every { info.pss } returns 150_000L
        every { info.rss } returns 210_000L
        return info
    }

    private companion object {
        const val PACKAGE = "tribixbite.cleverkeys"
        const val NOW = 1_800_000_000_000L
    }
}
