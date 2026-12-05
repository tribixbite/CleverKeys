package tribixbite.cleverkeys

import android.app.Instrumentation
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device pass 2026-12-04 (Saga, API 34): a tap on the centre of the launcher's Settings gear did
 * nothing. The scrolling content Column starts at a fixed `padding(top = 80.dp)` without the
 * status-bar inset, while the top bar sits below the status bar, so the Column's top edge lies
 * inside both top-bar buttons; being composed after the bar, the Column was on top and took the
 * tap. The bar is now composed last.
 *
 * Each test taps 2 px above the bottom edge of a button's drawn 40 dp circle. That point is at
 * status bar + 54 dp, below the Column's 80 dp top on any phone whose status bar is 24 dp or
 * taller, so the old order fails here whatever the emulator's status bar. Activity monitors
 * block the launches: nothing opens, the test only counts that the button asked for it.
 */
@RunWith(AndroidJUnit4::class)
class LauncherTopBarTapTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<LauncherActivity>()

    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    /** Taps just inside the bottom edge of the node described by [description]. */
    private fun tapNearBottomEdge(description: String) {
        // The sparkle background animates forever, so Compose never idles: drive the clock.
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.mainClock.advanceTimeBy(2_000)
        composeTestRule.onNodeWithContentDescription(description)
            .performTouchInput { click(Offset(centerX, bottom - 2f)) }
        composeTestRule.mainClock.advanceTimeBy(500)
        instrumentation.waitForIdleSync()
    }

    private fun assertOneLaunch(monitor: Instrumentation.ActivityMonitor, what: String) {
        try {
            assertEquals("$what: one launch expected from a tap on its lower half", 1, monitor.hits)
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    @Test
    fun theLowerHalfOfTheSettingsGearOpensSettings() {
        val monitor = instrumentation.addMonitor(SettingsActivity::class.java.name, null, true)
        tapNearBottomEdge(composeTestRule.activity.getString(R.string.key_descr_config))
        assertOneLaunch(monitor, "Settings gear")
    }

    @Test
    fun theLowerHalfOfTheGitHubButtonOpensTheRepository() {
        // The button sends ACTION_VIEW with an https URI; a filter without a data scheme only
        // matches intents that carry no data, so the scheme is part of the match.
        val filter = IntentFilter(Intent.ACTION_VIEW).apply { addDataScheme("https") }
        val monitor = instrumentation.addMonitor(filter, null, true)
        tapNearBottomEdge(composeTestRule.activity.getString(R.string.settings_github_repo_title))
        assertOneLaunch(monitor, "GitHub button")
    }
}
