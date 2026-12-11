package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * `swipe_min_distance_percent` (robustness audit 2026-12-10, F3): the word-candidacy path as a
 * share of a one-unit key's width, and the one-time conversion of the old raw-px value through
 * the reference 108 px key. Pure.
 */
class SwipeMinDistanceTest {

    @Test
    fun theOldDefault_becomesTheNewDefault() {
        assertThat(SwipeMinDistance.percentFromLegacyPx(72f)).isEqualTo(Defaults.SWIPE_MIN_DISTANCE_PERCENT)
    }

    @Test
    fun customisedValues_keepTheirSizeOnTheReferenceKey() {
        assertThat(SwipeMinDistance.percentFromLegacyPx(100f)).isEqualTo(93) // old slider top
        assertThat(SwipeMinDistance.percentFromLegacyPx(80f)).isEqualTo(74)  // the Low preset
        assertThat(SwipeMinDistance.percentFromLegacyPx(30f)).isEqualTo(28)  // the High preset
        assertThat(SwipeMinDistance.percentFromLegacyPx(20f)).isEqualTo(19)  // old slider bottom
    }

    @Test
    fun outOfRangeAndUnreadableValues_areClampedOrDefaulted() {
        // 300 px arrived only by import (S6): clamped to the range's top.
        assertThat(SwipeMinDistance.percentFromLegacyPx(300f)).isEqualTo(SettingsRanges.SWIPE_MIN_DISTANCE_PERCENT.last)
        assertThat(SwipeMinDistance.percentFromLegacyPx(-40f)).isEqualTo(SettingsRanges.SWIPE_MIN_DISTANCE_PERCENT.first)
        assertThat(SwipeMinDistance.percentFromLegacyPx(Float.NaN)).isEqualTo(Defaults.SWIPE_MIN_DISTANCE_PERCENT)
    }

    @Test
    fun thePathScalesWithTheKey() {
        // 67 % of a 72, 108 and 144 px key: the same share of the key on every phone.
        assertThat(SwipeMinDistance.toPx(67, 72f)).isWithin(0.01f).of(48.24f)
        assertThat(SwipeMinDistance.toPx(67, 108f)).isWithin(0.01f).of(72.36f)
        assertThat(SwipeMinDistance.toPx(67, 144f)).isWithin(0.01f).of(96.48f)
    }
}
