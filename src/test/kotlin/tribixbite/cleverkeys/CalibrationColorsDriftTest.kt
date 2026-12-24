package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Audit 2026-12-24 M-48: Short Swipe Calibration drew its key label, tap colour, centre dot and
 * hint in white whatever the app theme, so in light mode they were white on a light surface.
 * A source scan: the colours are drawn on a Canvas, which has no semantics to read back.
 */
class CalibrationColorsDriftTest {

    @Test
    fun calibrationScreenUsesNoHardcodedWhiteOnLightSurface() {
        val src = SourceScan.read("src/main/kotlin/tribixbite/cleverkeys/activities/ShortSwipeCalibrationActivity.kt")
        assertWithMessage("use the theme's onSurface").that(src).doesNotContain("Color.White")
    }
}
