package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Audit L-28: five small Settings and dictionary-manager faults, pinned at the wiring (Compose and
 * Activity code the pure JVM cannot drive).
 */
class SettingsUiLifecycleDriftTest {

    private val root = "src/main/kotlin/tribixbite/cleverkeys/"
    private val settings = SourceScan.read(root + "activities/SettingsActivity.kt")

    /** Only the drawing covered the screen: a tap on the dimmed controls still reached them. */
    @Test
    fun theProcessingOverlayTakesTheTouches() {
        val overlay = SourceScan.functionBody(settings, "if (backupRestoreViewModel.isProcessing)")
        assertThat(overlay).contains("pointerInput(")
    }

    /** A platform dialog built on the activity leaks its window and disappears on a rotation. */
    @Test
    fun theDestructiveConfirmationsAreComposeDialogsHeldInTheViewModel() {
        for (path in listOf("ui/settings/io/SettingsPrivacyDataHandlers.kt", "ui/settings/SettingsResetPresets.kt")) {
            assertWithMessage(path).that(SourceScan.read(root + path)).doesNotContain("AlertDialog.Builder(")
        }
        val viewModel = SourceScan.read(root + "SettingsViewModel.kt")
        for (flag in listOf("showDeleteCollectedDataDialog", "showResetAllSettingsDialog", "collectedRefreshKey")) {
            assertWithMessage(flag).that(viewModel).contains("var $flag by ")
        }
    }

    /** Layouts are edited in another activity, and packs come and go in another section. */
    @Test
    fun theSwipeEngineCardFollowsLayoutAndPackChanges() {
        val section = SourceScan.read(root + "ui/settings/sections/SwipeTypingSection.kt")
        val keys = Regex("""LaunchedEffect\((primaryLanguage,[^)]*)\)""").find(section)?.groupValues?.get(1)
        checkNotNull(keys) { "the CTC surface effect moved: re-point this test." }
        assertThat(keys).contains("installedLanguagePacks")
        assertThat(keys).contains("settingsResumeCount")
        assertThat(SourceScan.functionBody(settings, "override fun onResume")).contains("settingsResumeCount++")
    }

    @Test
    fun theToggleDescriptionsNameTheLanguages() {
        val section = SourceScan.read(root + "ui/settings/sections/MultiLanguageSection.kt")
        val calls = Regex("""R\.string\.multilang_toggle_between,\s*([^\n]*)""").findAll(section).map { it.groupValues[1] }.toList()
        assertThat(calls).hasSize(2)
        for (arguments in calls) {
            assertWithMessage("raw language codes shown: $arguments")
                .that(Regex("""getLanguageDisplayName\(""").findAll(arguments).count()).isEqualTo(2)
        }
    }

    @Test
    fun theDictionaryManagerDropsItsPendingSearchWhenDestroyed() {
        val activity = SourceScan.read(root + "activities/DictionaryManagerActivity.kt")
        val onDestroy = SourceScan.functionBody(activity, "override fun onDestroy")
        assertThat(onDestroy).contains("searchHandler.removeCallbacksAndMessages(null)")
    }
}
