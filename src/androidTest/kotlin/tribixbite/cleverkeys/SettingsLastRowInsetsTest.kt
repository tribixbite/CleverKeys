package tribixbite.cleverkeys

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.launch
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Settings leaves the room for the system bars to `settingsTheme`'s `fitsSystemWindows` alone (see
 * [SettingsThemeInsetsInstrumentedTest]): scrolled to its end, the page must stop above the
 * navigation bar. Run on API 34 and on 35 or later.
 */
@RunWith(AndroidJUnit4::class)
class SettingsLastRowInsetsTest {

    @get:Rule
    val compose = createAndroidComposeRule<SettingsActivity>()

    @Test
    fun theLastSettingsRowClearsTheNavigationBar() {
        compose.waitForIdle()
        compose.runOnUiThread {
            val page = compose.activity.mainScrollState!!
            compose.activity.composeScope!!.launch { page.scrollTo(page.maxValue) }
        }
        compose.waitForIdle()

        var navigationBar = 0
        var windowHeight = 0
        compose.runOnUiThread {
            val decor = compose.activity.window.decorView
            navigationBar = ViewCompat.getRootWindowInsets(decor)!!
                .getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            windowHeight = decor.height
            val page = compose.activity.mainScrollState!!
            assertTrue("the page scrolls and is at its end", page.maxValue > 0 && page.value == page.maxValue)
        }
        assertTrue("a navigation bar to keep clear of", navigationBar > 0)

        // The whole of the last text, not only the part its scroller lets through.
        val (text, bottom) = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .map { it.config.getOrNull(SemanticsProperties.Text)!!.joinToString() to it.positionInWindow.y + it.size.height }
            .maxBy { it.second }
        val limit = windowHeight - navigationBar
        android.util.Log.i("SettingsLastRow", "last text '$text' ends at $bottom, navigation bar from $limit of $windowHeight")
        assertTrue("the last text '$text' ($bottom) ends above the navigation bar ($limit)", bottom <= limit)
        assertTrue("the last text '$text' ($bottom) is at the page's end ($limit)", bottom > windowHeight / 2)
    }
}
