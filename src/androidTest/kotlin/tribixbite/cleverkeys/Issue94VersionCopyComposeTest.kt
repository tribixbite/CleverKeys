package tribixbite.cleverkeys

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** #94: long-pressing the version card copies the version info to the system clipboard. */
@RunWith(AndroidJUnit4::class)
class Issue94VersionCopyComposeTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<SettingsActivity>()

    /**
     * Expand the "Information & Actions" CollapsibleSettingsSection so its
     * children (VersionInfoCard, etc.) enter the semantics tree. The section
     * header text contains "Information" — scroll to it and click to expand.
     */
    private fun expandInfoSection() {
        val header = composeTestRule.onNodeWithText("Information", substring = true)
        header.performScrollTo()
        header.performClick()
    }

    @Test
    fun versionInfoCard_longPressCopiesVersionInfo() {
        expandInfoSection()
        val activity = composeTestRule.activity
        val card = composeTestRule.onNodeWithContentDescription("Copy version info")
        card.performScrollTo()
        card.performTouchInput { longClick() }
        composeTestRule.waitForIdle()

        var label: CharSequence? = null
        var text: CharSequence? = null
        composeTestRule.runOnUiThread {
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val clip = cm.primaryClip
            label = clip?.description?.label
            text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text
        }
        assertEquals("CleverKeys version", label?.toString())
        assertNotNull("copied text", text)
        val title = activity.getString(R.string.settings_version_title)
        val buildPrefix = activity.getString(R.string.settings_version_build, "")
        assertTrue("payload starts with the title: $text", text.toString().startsWith(title))
        assertTrue("payload carries the build line: $text", text.toString().contains(buildPrefix))
    }

    @Test
    fun versionInfoCard_isVisible() {
        expandInfoSection()
        val versionRow = composeTestRule.onNodeWithText("Version", substring = true)
        versionRow.performScrollTo()
        versionRow.assertIsDisplayed()
    }
}
