package tribixbite.cleverkeys

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * [SettingsViewModel] keeps the Settings screen's transient UI state across
 * [ActivityScenario.recreate] (what a rotation or fold does to the activity).
 *
 * Without the ViewModel, the search query, a section's expansion and the test-keyboard text would
 * reset to their defaults on every rotation. The test sets three of them, recreates the activity,
 * and reads them back from the NEW instance, so it fails if any of them moves back onto the
 * activity (or the activity stops delegating to the ViewModel).
 *
 * Test audit 2026-12-03: this class used to read one default and recreate nothing; its KDoc also
 * described the removed beam-width slider.
 */
@RunWith(AndroidJUnit4::class)
class SettingsViewModelRotationTest {

    @Test
    fun transientStateSurvivesRecreate() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            var before: SettingsActivity? = null
            scenario.onActivity { activity ->
                // Defaults first, so the values read after recreate() can only come from the edit.
                assertEquals("", activity.settingsSearchQuery)
                assertFalse(activity.clipboardSectionExpanded)
                assertEquals("", activity.testKeyboardText)
                activity.settingsSearchQuery = "custom terminal"
                activity.clipboardSectionExpanded = true
                activity.testKeyboardText = "typed before rotating"
                before = activity
            }

            scenario.recreate()

            scenario.onActivity { activity ->
                assertNotSame("recreate() must build a new activity", before, activity)
                assertEquals("custom terminal", activity.settingsSearchQuery)
                assertTrue("section expansion survives", activity.clipboardSectionExpanded)
                assertEquals("typed before rotating", activity.testKeyboardText)
            }
        }
    }

    /**
     * Audit M-50: with the file picker open, a rotation dropped the "export unencrypted" choice,
     * and the export came back encrypted; the voice section and its "microphone blocked"
     * explanation closed.
     */
    @Test
    fun plaintextOptOutAndVoiceSectionStateSurviveRecreate() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertFalse(activity.pendingPlaintextExport)
                assertFalse(activity.voiceSectionExpanded)
                assertFalse(activity.voiceBlockedDialogShown)
                activity.pendingPlaintextExport = true
                activity.voiceSectionExpanded = true
                activity.voiceBlockedDialogShown = true
            }

            scenario.recreate()

            scenario.onActivity { activity ->
                assertTrue("the plaintext choice survives", activity.pendingPlaintextExport)
                assertTrue("the voice section stays open", activity.voiceSectionExpanded)
                assertTrue("the blocked explanation stays open", activity.voiceBlockedDialogShown)
                assertTrue("read and cleared once", activity.consumePlaintextOptOut())
                assertFalse(activity.consumePlaintextOptOut())
            }
        }
    }
}
