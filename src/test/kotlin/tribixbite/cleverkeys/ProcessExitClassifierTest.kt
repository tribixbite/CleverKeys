package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import tribixbite.cleverkeys.ProcessExitClassifier as C

/**
 * The exit-reason mapping of the Android 17 memory-limit plan (§3.4 D1). Quoted rules (plan §1.1,
 * §1.5): on API 37.2+ a limiter kill is `REASON_MEMORY_LIMITER` (17); on 37.0/37.1 it is
 * `REASON_OTHER` with `"MemoryLimiter:AnonSwap"` in the description; an lmkd kill is
 * `REASON_LOW_MEMORY` where `isLowMemoryKillReportSupported()`, else `REASON_SIGNALED` + SIGKILL.
 */
class ProcessExitClassifierTest {

    private fun exit(reason: Int, status: Int = 0, description: String? = null) = ProcessExit(
        reason = reason, status = status, description = description,
        timestampMillis = 1_000_000L, importance = 125, pssKb = 150_000L, rssKb = 210_000L,
    )

    private fun category(e: ProcessExit, lmk: Boolean = true) = C.classify(e, lmk)

    @Test
    fun reason17IsTheLimiterWhateverTheDescription() {
        for (description in listOf(null, "", "something unrelated")) {
            assertWithMessage("reason 17, description=$description").that(category(exit(17, description = description)))
                .isEqualTo(ExitClassification(ExitCategory.MEMORY_LIMITER))
        }
    }

    @Test
    fun otherWithTheLimiterDescriptionIsTheLimiterOnAndroid17Point0() {
        assertWithMessage("17.0/17.1 form").that(category(exit(C.REASON_OTHER, 9, "MemoryLimiter:AnonSwap anon=1234 swap=5")))
            .isEqualTo(ExitClassification(ExitCategory.MEMORY_LIMITER))
        assertWithMessage("OTHER without the marker").that(category(exit(C.REASON_OTHER, 0, "killed for some reason")).category)
            .isEqualTo(ExitCategory.OTHER)
        assertWithMessage("OTHER with a null description").that(category(exit(C.REASON_OTHER)).category)
            .isEqualTo(ExitCategory.OTHER)
    }

    @Test
    fun theMarkerOutsideReasonOtherIsNotTheLimiter() {
        // A crash whose message happens to say MemoryLimiter is still a crash.
        assertWithMessage("crash").that(category(exit(C.REASON_CRASH, description = "MemoryLimiter")).category)
            .isEqualTo(ExitCategory.CRASH)
    }

    @Test
    fun lowMemoryIsLowMemoryAndASigkillIsLowMemoryOnlyWhereLmkCannotReport() {
        assertWithMessage("LOW_MEMORY").that(category(exit(C.REASON_LOW_MEMORY)))
            .isEqualTo(ExitClassification(ExitCategory.LOW_MEMORY))
        assertWithMessage("SIGKILL, lmk reports unsupported").that(category(exit(C.REASON_SIGNALED, C.SIGKILL), lmk = false))
            .isEqualTo(ExitClassification(ExitCategory.LOW_MEMORY, inferred = true))
        assertWithMessage("SIGKILL where lmk reports its kills: some other killer")
            .that(category(exit(C.REASON_SIGNALED, C.SIGKILL), lmk = true))
            .isEqualTo(ExitClassification(ExitCategory.SIGNALED))
        assertWithMessage("SIGTERM, lmk reports unsupported").that(category(exit(C.REASON_SIGNALED, 15), lmk = false).category)
            .isEqualTo(ExitCategory.SIGNALED)
    }

    @Test
    fun onlyTheTwoMemoryKillsCountAsMemoryPressure() {
        val memory = ExitCategory.values().filter { it.memoryPressure }
        assertWithMessage("memory-pressure categories").that(memory)
            .containsExactly(ExitCategory.MEMORY_LIMITER, ExitCategory.LOW_MEMORY)
    }

    @Test
    fun everyOtherReasonMapsToItsOwnCategory() {
        val expected = mapOf(
            C.REASON_UNKNOWN to ExitCategory.OTHER,
            C.REASON_EXIT_SELF to ExitCategory.EXIT_SELF,
            C.REASON_CRASH to ExitCategory.CRASH,
            C.REASON_CRASH_NATIVE to ExitCategory.CRASH_NATIVE,
            C.REASON_ANR to ExitCategory.ANR,
            C.REASON_INITIALIZATION_FAILURE to ExitCategory.INITIALIZATION_FAILURE,
            C.REASON_PERMISSION_CHANGE to ExitCategory.SYSTEM_LIFECYCLE,
            C.REASON_EXCESSIVE_RESOURCE_USAGE to ExitCategory.EXCESSIVE_RESOURCE_USAGE,
            C.REASON_USER_REQUESTED to ExitCategory.USER,
            C.REASON_USER_STOPPED to ExitCategory.USER,
            C.REASON_DEPENDENCY_DIED to ExitCategory.SYSTEM_LIFECYCLE,
            C.REASON_FREEZER to ExitCategory.FREEZER,
            C.REASON_PACKAGE_STATE_CHANGE to ExitCategory.SYSTEM_LIFECYCLE,
            C.REASON_PACKAGE_UPDATED to ExitCategory.SYSTEM_LIFECYCLE,
            99 to ExitCategory.OTHER,
            -1 to ExitCategory.OTHER,
        )
        for ((reason, want) in expected) {
            assertWithMessage("reason $reason").that(category(exit(reason)).category).isEqualTo(want)
            assertWithMessage("reason $reason is not inferred").that(category(exit(reason)).inferred).isFalse()
        }
    }

    @Test
    fun theSummaryLineCarriesTheNumbersAndNeverTheDescription() {
        val e = exit(C.REASON_OTHER, 9, "MemoryLimiter:AnonSwap typed=hunter2")
        val line = C.summary(e, C.classify(e, true), nowMillis = 1_042_500L)
        assertWithMessage("summary").that(line).isEqualTo(
            "category=MEMORY_LIMITER memory=true reason=13 status=9 importance=125 " +
                "pssKb=150000 rssKb=210000 at=1000000 ageS=42",
        )
        assertWithMessage("no description text").that(line).doesNotContain("hunter2")

        val inferred = exit(C.REASON_SIGNALED, C.SIGKILL)
        assertWithMessage("inferred is marked").that(C.summary(inferred, C.classify(inferred, false), 0L))
            .startsWith("category=LOW_MEMORY (inferred) memory=true")
    }
}
