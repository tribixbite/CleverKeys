package tribixbite.cleverkeys

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.backup.BackupSourceInfo
import tribixbite.cleverkeys.backup.ChangeType
import tribixbite.cleverkeys.backup.DictImportPlan
import tribixbite.cleverkeys.backup.LangChanges
import tribixbite.cleverkeys.backup.LangWord
import tribixbite.cleverkeys.backup.LearnedDataImportPlan
import tribixbite.cleverkeys.backup.LegacyWordExclusions
import tribixbite.cleverkeys.backup.PrefValue
import tribixbite.cleverkeys.backup.ScreenMetrics
import tribixbite.cleverkeys.backup.SettingsChange
import tribixbite.cleverkeys.backup.SettingsImportPlan
import tribixbite.cleverkeys.backup.ShortSwipeImportMode
import tribixbite.cleverkeys.backup.SkipKind
import tribixbite.cleverkeys.backup.SkippedKey

/**
 * The parts of the import previews (`BackupRestorePreviewDialogs.kt`) that
 * [SettingsImportPreviewDialogComposeTest] and [DictionaryImportPreviewDialogComposeTest] leave
 * out, rendered on their own with plans built in the test.
 *
 * Pinned:
 *  - The settings preview's header names the file (encrypted with its export time, or the
 *    plaintext advisory), its version and both screens, and warns only when the screens differ.
 *  - Modified and added settings sit under their own counted headers.
 *  - A 1.x file's dictionary words: counted in Apply, a language's checkbox leaves all its
 *    words out, the swipe-priority row leaves the levels out, and Apply hands both choices on.
 *  - Custom themes: their count and a Skip / Merge / Replace choice handed to Apply, with the
 *    warning shown only for Replace.
 *  - Keys that cannot be imported are folded under a counted line that lists each with its kind.
 *  - The dictionary preview's learned-data card lists only the parts the file carries, and its
 *    Apply count includes them and the swipe priorities.
 */
@RunWith(AndroidJUnit4::class)
class BackupRestorePreviewSectionsComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun plural(id: Int, n: Int, vararg args: Any) = context.resources.getQuantityString(id, n, *args)

    private val phone = ScreenMetrics(1080, 2400, 3.0f)
    private val tablet = ScreenMetrics(1600, 2560, 2.0f)

    private fun plan(
        changes: List<SettingsChange> = emptyList(),
        source: BackupSourceInfo = BackupSourceInfo.PLAINTEXT,
        sourceScreen: ScreenMetrics = phone,
        skipped: List<SkippedKey> = emptyList(),
        customThemes: Int = 0,
        legacyDictionary: DictImportPlan? = null,
    ) = SettingsImportPlan(
        sourceVersion = "1.2.9",
        sourceScreen = sourceScreen,
        currentScreen = phone,
        changes = changes,
        parseSkippedKeys = skipped,
        internalRemoves = emptyList(),
        shortSwipeImportSize = 0,
        shortSwipeImportRawJson = null,
        source = source,
        customThemesImportSize = customThemes,
        legacyDictionary = legacyDictionary,
    )

    /** What the settings preview's Apply handed on. */
    private data class Applied(
        val excluded: Set<String>,
        val shortSwipe: ShortSwipeImportMode,
        val customThemes: ShortSwipeImportMode,
        val legacy: LegacyWordExclusions,
    )

    private fun showSettingsPreview(plan: SettingsImportPlan, onApply: (Applied) -> Unit = {}) {
        composeRule.setContent {
            MaterialTheme {
                Surface {
                    SettingsImportPreviewDialog(
                        plan = plan,
                        onCancel = {},
                        onApply = { excluded, ss, themes, legacy -> onApply(Applied(excluded, ss, themes, legacy)) },
                    )
                }
            }
        }
    }

    /** Bring a row of the preview's list into view (rows past the screen are not composed). */
    private fun scrollTo(value: String) {
        composeRule.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText(value))
    }

    @Test
    fun theHeaderNamesTheEncryptedFileItsVersionAndBothScreens() {
        val exported = 1_784_291_640_000L
        showSettingsPreview(plan(source = BackupSourceInfo.encrypted(exported), sourceScreen = tablet))

        composeRule.onNodeWithText(text(R.string.import_preview_source_encrypted_at, formatBackupTimestamp(exported)))
            .assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_source_version, "1.2.9")).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_source_screen, 1600, 2560, 2.0f)).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_current_screen, 1080, 2400, 3.0f)).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_screen_mismatch)).assertExists()
    }

    @Test
    fun aPlaintextFileFromTheSameScreenGetsTheAdvisoryAndNoMismatchWarning() {
        showSettingsPreview(plan())

        composeRule.onNodeWithText(text(R.string.import_preview_source_plaintext)).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_screen_mismatch)).assertDoesNotExist()
    }

    @Test
    fun modifiedAndAddedSettingsSitUnderTheirOwnCountedHeaders() {
        showSettingsPreview(
            plan(
                changes = listOf(
                    SettingsChange("keyboard_height", PrefValue.IntV(30), PrefValue.IntV(27), ChangeType.MODIFIED),
                    SettingsChange("theme", PrefValue.Str("dark"), PrefValue.Str("cobalt"), ChangeType.MODIFIED),
                    SettingsChange("pref_secondary_language", PrefValue.Unset, PrefValue.Str("de"), ChangeType.ADDED),
                )
            )
        )

        composeRule.onNodeWithText(text(R.string.import_preview_modified, 2)).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_added, 1)).assertExists()
        // Each row shows its change; the type chip names the proposed value's type.
        composeRule.onNodeWithText("30 → 27", substring = true).assertExists()
        composeRule.onNodeWithText("(none) → \"de\"", substring = true).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_apply, 3)).assertExists()
    }

    private val legacyWords = DictImportPlan(
        sourceVersion = "1.2.9",
        perLanguage = mapOf(
            "en" to LangChanges(newCustomWords = mapOf("foo" to 100, "bar" to 50), newDisabledWords = listOf("teh")),
        ),
        mergedCustomWordsByLang = emptyMap(),
        mergedDisabledWordsByLang = emptyMap(),
        newSwipePriorityCount = 2,
    )

    @Test
    fun aLegacyFilesWordsAndPrioritiesCanBeLeftOutBeforeApplying() {
        var applied: Applied? = null
        showSettingsPreview(
            plan(
                changes = listOf(SettingsChange("vibrate_custom", PrefValue.Bool(false), PrefValue.Bool(true), ChangeType.MODIFIED)),
                legacyDictionary = legacyWords,
            )
        ) { applied = it }

        composeRule.onNodeWithText(text(R.string.import_preview_legacy_words_header)).assertExists()
        // 1 setting + 3 words + 2 priority levels.
        composeRule.onNodeWithText(text(R.string.import_preview_apply, 6)).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_selected_count, 3, 3)).assertExists()

        scrollTo(text(R.string.import_preview_legacy_priorities, 2))
        composeRule.onNodeWithText(text(R.string.import_preview_legacy_priorities, 2)).assertIsOn().performClick()
        composeRule.onNodeWithText(text(R.string.import_preview_legacy_priorities, 2)).assertIsOff()
        composeRule.onNodeWithText(text(R.string.import_preview_apply, 4)).assertExists()

        // The language row's checkbox leaves every word of that language out.
        composeRule.onNodeWithText("EN").performClick()
        composeRule.onNodeWithText(text(R.string.import_preview_selected_count, 0, 3)).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_apply, 1)).performClick()

        val legacy = applied!!.legacy
        assertEquals(setOf(LangWord("en", "foo"), LangWord("en", "bar")), legacy.custom)
        assertEquals(setOf(LangWord("en", "teh")), legacy.disabled)
        assertEquals(false, legacy.includePriorities)
        assertEquals(emptySet<String>(), applied!!.excluded)
    }

    @Test
    fun aLegacyLanguageExpandsToItsWordsWithTheirFrequencies() {
        showSettingsPreview(plan(legacyDictionary = legacyWords))

        composeRule.onNodeWithText(text(R.string.import_preview_expand)).performClick()

        composeRule.onNodeWithText(text(R.string.import_preview_custom_words, 2)).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_disabled_words, 1)).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_word_freq, 100)).assertExists()
        // One word left out: the language is partly selected and Apply counts one fewer.
        composeRule.onNodeWithText("bar").performClick()
        composeRule.onNodeWithText(text(R.string.import_preview_selected_count, 2, 3)).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_apply, 4)).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_hide)).performClick()
        composeRule.onNodeWithText(text(R.string.import_preview_custom_words, 2)).assertDoesNotExist()
    }

    @Test
    fun customThemesOfferSkipMergeAndReplaceAndWarnOnlyForReplace() {
        var applied: Applied? = null
        showSettingsPreview(plan(customThemes = 3)) { applied = it }
        val warning = plural(R.plurals.import_preview_custom_themes_warning, 3, 3)

        composeRule.onNodeWithText(text(R.string.theme_section_custom)).assertExists()
        composeRule.onNodeWithText(plural(R.plurals.import_preview_custom_themes_count, 3, 3)).assertExists()
        composeRule.onNodeWithText(warning).assertDoesNotExist()

        composeRule.onNodeWithText(text(R.string.import_preview_custom_themes_replace)).performClick()
        composeRule.onNodeWithText(warning).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_short_swipe_skip)).performClick()
        composeRule.onNodeWithText(warning).assertDoesNotExist()
        composeRule.onNodeWithText(text(R.string.import_preview_apply, 0)).performClick()

        assertEquals(ShortSwipeImportMode.SKIP, applied!!.customThemes)
        assertEquals("short swipes keep their default", ShortSwipeImportMode.MERGE, applied!!.shortSwipe)
    }

    @Test
    fun keysThatCannotBeImportedAreFoldedUnderACountedLine() {
        showSettingsPreview(
            plan(
                skipped = listOf(
                    SkippedKey("keyboard_height", "out of range, got 400", SkipKind.INVALID_VALUE),
                    SkippedKey("neural_beam_width", "deprecated", SkipKind.DEPRECATED),
                )
            )
        )
        val collapsed = text(R.string.import_preview_skipped_expand, 2)
        scrollTo(collapsed)
        composeRule.onNodeWithText("neural_beam_width").assertDoesNotExist()

        composeRule.onNodeWithText(collapsed).performClick()

        composeRule.onNodeWithText(text(R.string.import_preview_skipped_collapse, 2)).assertExists()
        composeRule.onNodeWithText("neural_beam_width").assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_skip_deprecated)).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_skip_invalid_value)).assertExists()
        // The English detail is for logs only.
        composeRule.onAllNodesWithText("out of range", substring = true).fetchSemanticsNodes()
            .also { assertEquals(0, it.size) }
    }

    @Test
    fun theDictionaryPreviewListsTheLearnedDataTheFileCarriesAndCountsIt() {
        val plan = DictImportPlan(
            sourceVersion = "2.0.0",
            perLanguage = mapOf("en" to LangChanges(newCustomWords = mapOf("foo" to 100), newDisabledWords = emptyList())),
            mergedCustomWordsByLang = emptyMap(),
            mergedDisabledWordsByLang = emptyMap(),
            learnedData = LearnedDataImportPlan(
                bigramEntries = 4, trigramEntries = 0, vocabularyWords = 1, vocabularyPresent = true, rawJson = "{}",
            ),
            newSwipePriorityCount = 2,
        )
        composeRule.setContent {
            MaterialTheme { Surface { DictionaryImportPreviewDialog(plan = plan, onCancel = {}, onApply = { _, _ -> }) } }
        }

        composeRule.onNodeWithText(text(R.string.import_preview_dict_title)).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_source_plaintext)).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_learned_title)).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_learned_bigrams, 4)).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_learned_trigrams, 0)).assertDoesNotExist()
        composeRule.onNodeWithText(plural(R.plurals.import_preview_learned_vocabulary, 1, 1)).assertExists()
        composeRule.onNodeWithText(text(R.string.import_preview_legacy_priorities, 2)).assertExists()
        // 1 word + 4 pairs + 1 vocabulary word + 2 priority levels.
        composeRule.onNodeWithText(text(R.string.import_preview_apply, 8)).assertExists()
    }
}
