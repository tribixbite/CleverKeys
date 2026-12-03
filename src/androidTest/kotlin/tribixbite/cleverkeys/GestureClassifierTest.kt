package tribixbite.cleverkeys

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented tests for GestureClassifier.
 * Tests TAP vs SWIPE classification logic.
 */
@RunWith(AndroidJUnit4::class)
class GestureClassifierTest {

    private lateinit var context: Context
    private lateinit var classifier: GestureClassifier
    private lateinit var config: Config

    @Before
    fun setup() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        TestConfigHelper.ensureConfigInitialized(context)
        config = Config.globalConfig()
        classifier = GestureClassifier()
    }

    // =========================================================================
    // Basic TAP classification tests
    // =========================================================================

    @Test
    fun testShortTapClassifiedAsTap() {
        val gesture = GestureClassifier.GestureData(
            hasLeftStartingKey = false,
            totalDistance = 10f,
            timeElapsed = 50L,
            keyWidth = 100f
        )
        assertEquals("Short tap should be TAP", GestureClassifier.GestureType.TAP, classifier.classify(gesture, config.snapshot))
    }

    @Test
    fun testTapWithinKeyBoundary() {
        val gesture = GestureClassifier.GestureData(
            hasLeftStartingKey = false,
            totalDistance = 20f,
            timeElapsed = 100L,
            keyWidth = 100f
        )
        assertEquals("Tap within key should be TAP", GestureClassifier.GestureType.TAP, classifier.classify(gesture, config.snapshot))
    }

    @Test
    fun testZeroDistanceTap() {
        val gesture = GestureClassifier.GestureData(
            hasLeftStartingKey = false,
            totalDistance = 0f,
            timeElapsed = 10L,
            keyWidth = 100f
        )
        assertEquals("Zero distance should be TAP", GestureClassifier.GestureType.TAP, classifier.classify(gesture, config.snapshot))
    }

    @Test
    fun testZeroTimeGesture() {
        val gesture = GestureClassifier.GestureData(
            hasLeftStartingKey = false,
            totalDistance = 5f,
            timeElapsed = 0L,
            keyWidth = 100f
        )
        assertEquals("Zero time tap should be TAP", GestureClassifier.GestureType.TAP, classifier.classify(gesture, config.snapshot))
    }

    // =========================================================================
    // Basic SWIPE classification tests
    // =========================================================================

    @Test
    fun testLongDistanceSwipe() {
        val gesture = GestureClassifier.GestureData(
            hasLeftStartingKey = true,
            totalDistance = 200f,  // > keyWidth/2
            timeElapsed = 100L,
            keyWidth = 100f
        )
        assertEquals("Long distance should be SWIPE", GestureClassifier.GestureType.SWIPE, classifier.classify(gesture, config.snapshot))
    }

    @Test
    fun testSwipeExactlyAtThreshold() {
        val keyWidth = 100f
        val threshold = keyWidth / 2  // 50f
        val gesture = GestureClassifier.GestureData(
            hasLeftStartingKey = true,
            totalDistance = threshold,
            timeElapsed = 100L,
            keyWidth = keyWidth
        )
        assertEquals("Distance at threshold should be SWIPE", GestureClassifier.GestureType.SWIPE, classifier.classify(gesture, config.snapshot))
    }

    @Test
    fun testSwipeJustAboveThreshold() {
        val keyWidth = 100f
        val gesture = GestureClassifier.GestureData(
            hasLeftStartingKey = true,
            totalDistance = 51f,  // Just above keyWidth/2
            timeElapsed = 100L,
            keyWidth = keyWidth
        )
        assertEquals("Distance above threshold should be SWIPE", GestureClassifier.GestureType.SWIPE, classifier.classify(gesture, config.snapshot))
    }

    // =========================================================================
    // hasLeftStartingKey requirement tests
    // =========================================================================

    @Test
    fun testDistanceWithoutLeavingKey() {
        val gesture = GestureClassifier.GestureData(
            hasLeftStartingKey = false,  // Did not leave key
            totalDistance = 200f,
            timeElapsed = 100L,
            keyWidth = 100f
        )
        assertEquals("Long distance without leaving key should be TAP", GestureClassifier.GestureType.TAP, classifier.classify(gesture, config.snapshot))
    }

    @Test
    fun testLongTimeWithoutLeavingKey() {
        val gesture = GestureClassifier.GestureData(
            hasLeftStartingKey = false,
            totalDistance = 10f,
            timeElapsed = 5000L,  // Very long time
            keyWidth = 100f
        )
        assertEquals("Long time without leaving key should be TAP", GestureClassifier.GestureType.TAP, classifier.classify(gesture, config.snapshot))
    }

    // =========================================================================
    // Time-based classification tests
    // =========================================================================

    @Test
    fun testLongDurationBecomesSwipe() {
        val tapThreshold = config.tap_duration_threshold
        val gesture = GestureClassifier.GestureData(
            hasLeftStartingKey = true,
            totalDistance = 10f,  // Small distance
            timeElapsed = tapThreshold + 100,  // Exceeds tap duration
            keyWidth = 100f
        )
        assertEquals("Long duration should be SWIPE", GestureClassifier.GestureType.SWIPE, classifier.classify(gesture, config.snapshot))
    }

    @Test
    fun testShortDurationBelowTapThreshold() {
        val tapThreshold = config.tap_duration_threshold
        val gesture = GestureClassifier.GestureData(
            hasLeftStartingKey = true,
            totalDistance = 10f,  // Below distance threshold
            timeElapsed = tapThreshold / 2,  // Below time threshold
            keyWidth = 100f
        )
        // Short time AND small distance with left key = TAP
        assertEquals("Short duration with small distance should be TAP", GestureClassifier.GestureType.TAP, classifier.classify(gesture, config.snapshot))
    }

    // =========================================================================
    // Edge cases
    // =========================================================================

    @Test
    fun testVerySmallKeyWidth() {
        val gesture = GestureClassifier.GestureData(
            hasLeftStartingKey = true,
            totalDistance = 10f,
            timeElapsed = 100L,
            keyWidth = 10f  // Small key, threshold = 5f
        )
        assertEquals("10f distance with 5f threshold should be SWIPE", GestureClassifier.GestureType.SWIPE, classifier.classify(gesture, config.snapshot))
    }

    @Test
    fun testVeryLargeKeyWidth() {
        val gesture = GestureClassifier.GestureData(
            hasLeftStartingKey = true,
            totalDistance = 100f,
            timeElapsed = 100L,
            keyWidth = 500f  // Large key, threshold = 250f
        )
        assertEquals("100f distance with 250f threshold should be TAP", GestureClassifier.GestureType.TAP, classifier.classify(gesture, config.snapshot))
    }

    // =========================================================================
    // Config integration tests
    // =========================================================================

    @Test
    fun testTapDurationThresholdSeparatesTapFromSwipe() {
        // Left the key but moved less than half its width: only the time decides, and the
        // comparison is strict (time > threshold is a SWIPE, time == threshold is a TAP).
        val threshold = config.snapshot.tap_duration_threshold.toLong()
        assertTrue("Tap duration threshold should be positive", threshold > 0)
        fun at(time: Long) = classifier.classify(
            GestureClassifier.GestureData(
                hasLeftStartingKey = true,
                totalDistance = 10f,
                timeElapsed = time,
                keyWidth = 100f
            ),
            config.snapshot
        )
        assertEquals("time == threshold", GestureClassifier.GestureType.TAP, at(threshold))
        assertEquals("time == threshold + 1", GestureClassifier.GestureType.SWIPE, at(threshold + 1))
    }

    @Test
    fun testGestureTypesExist() {
        val tap = GestureClassifier.GestureType.TAP
        val swipe = GestureClassifier.GestureType.SWIPE
        assertNotEquals("TAP and SWIPE should be different", tap, swipe)
        // The classifier is binary by design — a new gesture type must
        // consciously update every exhaustive `when` over GestureType.
        assertEquals(
            "GestureType must stay exactly {TAP, SWIPE}",
            setOf(tap, swipe), GestureClassifier.GestureType.entries.toSet()
        )
    }
}
