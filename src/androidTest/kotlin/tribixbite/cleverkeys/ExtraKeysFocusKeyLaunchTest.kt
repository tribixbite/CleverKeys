package tribixbite.cleverkeys

import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.text.AnnotatedString
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.prefs.ExtraKeysPreference
import tribixbite.cleverkeys.ui.settings.ExtraKeySearch

/**
 * Saga r33 (release 3b072b373, fixed in 07f5606bb): a Settings search result for one extra key
 * opens Extra Keys with [ExtraKeySearch.EXTRA_FOCUS_KEY] set to the key's id, and the screen
 * seeded its search box with that id (`accent_macron`, `f12_placeholder`). The box must start with
 * the title the key's row shows (`ExtraKeysPreference.keyTitle`, UI language), and that row must
 * be listed.
 *
 * The fix was pinned only by a source scan (SettingsSearchRowCoverageTest); this launches the real
 * activity with the extra, as `SettingsActivity`'s search result does, and reads the search
 * field's text from its semantics.
 */
@RunWith(AndroidJUnit4::class)
class ExtraKeysFocusKeyLaunchTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun aSearchResultOpensExtraKeysWithTheKeysTitleNotItsId() {
        for (key in listOf("accent_macron", "accent_macron_below")) {
            val title = ExtraKeysPreference.keyTitle(context.resources, key)
            assertNotEquals("the key has a displayed title distinct from its id", key, title)
            val intent = Intent(context, ExtraKeysConfigActivity::class.java)
                .putExtra(ExtraKeySearch.EXTRA_FOCUS_KEY, key)
            ActivityScenario.launch<ExtraKeysConfigActivity>(intent).use {
                compose.waitForIdle()
                val field = compose.onNode(hasSetTextAction())
                field.assert(
                    SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(title))
                )
                // The key's own row is listed under that query (the field holds the same text, so
                // more than one node carries it).
                val withTitle = compose.onAllNodesWithText(title).fetchSemanticsNodes()
                assertTrue("the row titled '$title' is listed (${withTitle.size} nodes)", withTitle.size >= 2)
                compose.onAllNodes(hasText(title) and !hasSetTextAction()).onFirst().assertIsDisplayed()
            }
        }
    }
}
