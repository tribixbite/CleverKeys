package tribixbite.cleverkeys.ml.gesture

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * A word decode that lands after its press timed out is that press's, never the next prompt's
 * ([LateDecodeFilter]; change audit 2026-12-18, nit on `SwipeDebugActivity`'s word timeout).
 * Pure tier: `scripts/gradle-guard.sh runPureTests -PtestClass=ml.gesture.LateDecodeFilterTest`.
 */
class LateDecodeFilterTest {

    @Test
    fun withNothingOwedADecodeIsNeverLate() {
        val f = LateDecodeFilter()
        assertThat(f.isLate("see", 1_000L)).isFalse()
        assertThat(f.lateCommit).isNull()
        assertThat(f.stripLateCommit("see ")).isEqualTo("see ")
    }

    @Test
    fun theFirstDecodeAfterATimedOutPressIsThatPressesAndIsStrippedFromTheNextRecord() {
        val f = LateDecodeFilter()
        f.pressTimedOut(10_000L)
        assertThat(f.isLate("see", 11_000L)).isTrue()
        assertThat(f.lateCommit).isEqualTo("see")
        // The next prompt (a north flick typing "5") reads the field with the late word in front.
        assertThat(f.stripLateCommit("see 5")).isEqualTo("5")
        // Only once: the prompt after it keeps the same word as its own answer.
        assertThat(f.stripLateCommit("see ")).isEqualTo("see ")
        // Paid: the following decode is the next press's again.
        assertThat(f.isLate("by", 12_000L)).isFalse()
    }

    @Test
    fun aRepeatedWordPromptKeepsItsOwnAnswerAfterTheLateOneIsStripped() {
        val f = LateDecodeFilter()
        f.pressTimedOut(0L)
        assertThat(f.isLate("see", 500L)).isTrue()
        assertThat(f.stripLateCommit("see see ")).isEqualTo("see ")
    }

    @Test
    fun aFieldWithoutTheLateTextIsLeftAlone() {
        val f = LateDecodeFilter()
        f.pressTimedOut(0L)
        assertThat(f.isLate("see", 500L)).isTrue()
        assertThat(f.stripLateCommit("5")).isEqualTo("5")
        assertThat(f.lateCommit).isNull()
    }

    @Test
    fun twoTimedOutPressesOweTwoDecodesInOrder() {
        val f = LateDecodeFilter()
        f.pressTimedOut(0L)
        f.pressTimedOut(3_000L)
        assertThat(f.isLate("see", 4_000L)).isTrue()
        assertThat(f.isLate("by", 4_100L)).isTrue()
        assertThat(f.isLate("we", 4_200L)).isFalse()
    }

    @Test
    fun aPressOwedLongerThanTheCommitOrdersStaleLimitIsNoLongerOwed() {
        val f = LateDecodeFilter(lateLimitMs = 10_000L)
        f.pressTimedOut(0L)
        assertThat(f.isLate("see", 10_001L)).isFalse()
        assertThat(LateDecodeFilter.DEFAULT_LATE_LIMIT_MS)
            .isEqualTo(tribixbite.cleverkeys.SwipeCommitOrder.DEFAULT_STALE_AFTER_MS)
    }

    @Test
    fun resetForgetsWhatWasOwed() {
        val f = LateDecodeFilter()
        f.pressTimedOut(0L)
        f.reset()
        assertThat(f.isLate("see", 100L)).isFalse()
    }

    /** Undo empties the field, so the same word typed again is the prompt's own answer (audit H-31). */
    @Test
    fun afterTheFieldIsClearedTheNextRecordIsNotStripped() {
        val f = LateDecodeFilter()
        f.pressTimedOut(0L)
        assertThat(f.isLate("see", 500L)).isTrue()
        f.fieldCleared()
        assertThat(f.stripLateCommit("see ")).isEqualTo("see ")
    }

    /**
     * L-12: a press that timed out and whose decode found no word still owed one, so the next
     * press's real word was taken for it. The empty result settles the debt and types nothing.
     */
    @Test
    fun emptyLateDecodeRetiresPendingTimeoutSlotWithoutDroppingNextValidWord() {
        val f = LateDecodeFilter()
        f.pressTimedOut(0L)
        assertThat(f.isLate("", 500L)).isTrue()
        assertThat(f.lateCommit).isNull()
        assertThat(f.isLate("we", 900L)).isFalse()

        // It does not hide an earlier late word that did reach the field.
        f.pressTimedOut(1_000L)
        f.pressTimedOut(1_100L)
        assertThat(f.isLate("see", 1_200L)).isTrue()
        assertThat(f.isLate("", 1_300L)).isTrue()
        assertThat(f.stripLateCommit("see by ")).isEqualTo("by ")
    }
}
