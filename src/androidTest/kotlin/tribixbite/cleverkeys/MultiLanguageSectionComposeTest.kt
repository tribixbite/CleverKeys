package tribixbite.cleverkeys

import android.content.Context
import android.os.Build
import android.view.inspector.WindowInspector
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.langpack.LanguagePackManifest
import tribixbite.cleverkeys.ui.settings.io.LanguagePackImportStatus

/**
 * Settings → Multi-Language (`MultiLanguageSection`): which controls the section offers for the
 * chosen languages, what its switches store, and the language-pack management dialogs.
 *
 * The section reads the activity's language state; each test sets it on the UI thread (the
 * offered languages are fixed to Spanish, French and Italian, so no installed pack or bundled
 * dictionary decides what is shown) and reads the stored preferences back. The preferences a
 * test can write are put back afterwards. Pack cards use a manifest for a code no pack has
 * (`zz`), and no test confirms a delete, so no installed pack is touched.
 *
 * Pinned:
 *  - Off, the section offers only the switch; switching it on stores the preference and shows
 *    the language selectors and the pack controls.
 *  - The secondary-language block (weight, Auto-Detect) appears only for a real pair: not for
 *    "none", nor for a secondary that is not available. Auto-Detect is offered only when the
 *    detector knows both languages, else the section says why; its sensitivity only while on.
 *  - The Swiss-spelling switch appears only while German is served, and stores its choice.
 *  - The installed count, the empty management dialog, a pack card's stats and its "Source &
 *    license" section (licence, credit, source link, a notice that was not kept), and the delete
 *    confirmation whose Cancel keeps the pack.
 *  - The contraction-collision warning names the count, the languages and each example.
 *  - The last import's outcome is shown under the buttons.
 */
@RunWith(AndroidJUnit4::class)
class MultiLanguageSectionComposeTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<SettingsActivity>()

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun plural(id: Int, n: Int, vararg args: Any) = context.resources.getQuantityString(id, n, *args)

    /** Preference keys a test may write, with their values before it (null = absent). */
    private val touchedKeys = listOf(LanguagePrefs.MULTILANG, LanguagePrefs.GERMAN_SWISS_SPELLING)
    private val saved = HashMap<String, Any?>()

    @Before
    fun rememberPreferences() {
        val prefs = composeRule.activity.prefs
        touchedKeys.forEach { saved[it] = prefs.all[it] }
    }

    @After
    fun restorePreferences() {
        val editor = composeRule.activity.prefs.edit()
        for ((key, value) in saved) {
            when (value) {
                null -> editor.remove(key)
                is Boolean -> editor.putBoolean(key, value)
                is String -> editor.putString(key, value)
                else -> error("unexpected stored type for $key: $value")
            }
        }
        check(editor.commit())
    }

    /** Expand the section with a fixed language state. */
    private fun openSection(
        enabled: Boolean = true,
        primary: String = "en",
        secondary: String = "none",
        autoDetect: Boolean = false,
        packs: List<LanguagePackManifest> = emptyList(),
    ) {
        composeRule.runOnUiThread {
            composeRule.activity.apply {
                availableSecondaryLanguages = listOf("es", "fr", "it")
                boundLayoutLanguages = emptyList()
                installedLanguagePacks = packs
                languagePackProblems = emptyMap()
                languagePackImportStatus = null
                multiLangEnabled = enabled
                primaryLanguage = primary
                secondaryLanguage = secondary
                primaryLanguageAlt = "fr"
                secondaryLanguageAlt = "none"
                autoDetectLanguage = autoDetect
                multiLangSectionExpanded = true
            }
        }
        composeRule.onNodeWithText(text(R.string.multilang_enable_title)).performScrollTo()
    }

    private fun setState(block: SettingsActivity.() -> Unit) {
        composeRule.runOnUiThread { composeRule.activity.block() }
        composeRule.waitForIdle()
    }

    private fun exists(value: String) =
        composeRule.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()

    private fun assertShown(vararg ids: Int) = ids.forEach { composeRule.onNodeWithText(text(it)).assertExists() }
    private fun assertNotShown(vararg ids: Int) = ids.forEach { composeRule.onNodeWithText(text(it)).assertDoesNotExist() }

    private fun dialogNode(value: String) = composeRule.onNode(hasText(value) and hasAnyAncestor(isDialog()))

    /** The language's name as the section shows it, in the app's language. */
    private fun name(code: String): String =
        LanguageDisplayNames.displayName(code, composeRule.activity.resources.configuration.locales[0])

    private fun openManageDialog() {
        composeRule.onNodeWithText(text(R.string.multilang_manage)).performScrollTo().performClick()
        composeRule.onNodeWithText(text(R.string.multilang_packs_dialog_title)).assertExists()
    }

    @Test
    fun switchingMultiLanguageOnStoresItAndShowsTheLanguageSelectors() {
        check(composeRule.activity.prefs.edit().putBoolean(LanguagePrefs.MULTILANG, false).commit())
        openSection(enabled = false)
        assertNotShown(R.string.multilang_primary_title, R.string.multilang_secondary_title, R.string.multilang_packs_header)

        composeRule.onNodeWithText(text(R.string.multilang_enable_title)).performClick()

        composeRule.waitUntil(5_000) { composeRule.activity.prefs.getBoolean(LanguagePrefs.MULTILANG, false) }
        assertShown(
            R.string.multilang_primary_title, R.string.multilang_secondary_title,
            R.string.multilang_quick_toggle_header, R.string.multilang_packs_header,
        )
        // The selectors show the chosen languages, and the quick toggle names both of its ends.
        composeRule.onNodeWithText(text(R.string.multilang_toggle_between, name("en"), name("fr"))).assertExists()
    }

    @Test
    fun theSecondaryBlockNeedsARealPairAndAutoDetectNeedsLanguagesItKnows() {
        openSection(secondary = "none")
        assertNotShown(R.string.multilang_secondary_note, R.string.multilang_secondary_weight_title)

        // A secondary whose dictionary is not available is no pair either (Saga 2026-11-26).
        setState { secondaryLanguage = "de" }
        assertNotShown(R.string.multilang_secondary_note, R.string.multilang_auto_detect_title)

        setState { secondaryLanguage = "es" }
        assertShown(
            R.string.multilang_secondary_note, R.string.multilang_secondary_weight_title,
            R.string.multilang_auto_detect_title,
        )
        assertNotShown(R.string.multilang_auto_detect_unavailable, R.string.multilang_detection_sensitivity_title)

        setState { autoDetectLanguage = true }
        assertShown(R.string.multilang_detection_sensitivity_title)

        // The detector has no Italian profile: no switch, and the section says why.
        setState { secondaryLanguage = "it" }
        assertShown(R.string.multilang_secondary_weight_title, R.string.multilang_auto_detect_unavailable)
        assertNotShown(R.string.multilang_auto_detect_title, R.string.multilang_detection_sensitivity_title)
    }

    @Test
    fun swissSpellingIsOfferedOnlyWhileGermanIsServedAndStoresTheChoice() {
        // German as the secondary does not count while Multi-Language is off.
        openSection(enabled = false, secondary = "de")
        assertNotShown(R.string.multilang_swiss_spelling_title)

        setState { multiLangEnabled = true }
        assertShown(R.string.multilang_swiss_spelling_title)

        check(composeRule.activity.prefs.edit().putBoolean(LanguagePrefs.GERMAN_SWISS_SPELLING, false).commit())
        setState { multiLangEnabled = false; primaryLanguage = "de"; germanSwissSpelling = false }
        composeRule.onNodeWithText(text(R.string.multilang_swiss_spelling_title)).performScrollTo().performClick()
        composeRule.waitUntil(5_000) {
            composeRule.activity.prefs.getBoolean(LanguagePrefs.GERMAN_SWISS_SPELLING, false)
        }
    }

    @Test
    fun theManagementDialogSaysWhenNoPackIsInstalled() {
        openSection()
        composeRule.onNodeWithText(plural(R.plurals.multilang_installed_count, 0, 0)).performScrollTo()

        openManageDialog()
        dialogNode(text(R.string.multilang_packs_dialog_empty)).assertExists()
        dialogNode(text(R.string.common_close)).performClick()

        assertNotShown(R.string.multilang_packs_dialog_title)
    }

    @Test
    fun aPackCardShowsItsStatsAndSourceAndAsksBeforeDeleting() {
        val pack = LanguagePackManifest(
            code = "zz",
            name = "Zedish Test",
            wordCount = 1234,
            license = "GPL-3.0-only",
            attribution = "Word list by the Zedish corpus project, CC BY-SA 4.0, filtered",
            source = "https://example.org/zedish",
        )
        openSection(packs = listOf(pack))
        composeRule.onNodeWithText(plural(R.plurals.multilang_installed_count, 1, 1)).performScrollTo()

        openManageDialog()
        dialogNode("Zedish Test").assertExists()
        dialogNode(plural(R.plurals.multilang_pack_stats, 1234, "zz", 1234)).assertExists()

        // "Source & license" is collapsed until tapped.
        assertNotShown(R.string.multilang_pack_view_notice)
        dialogNode(text(R.string.multilang_pack_attribution_toggle)).performClick()
        dialogNode(text(R.string.multilang_pack_license, "GPL-3.0-only")).assertExists()
        dialogNode(pack.attribution!!).assertExists()
        dialogNode(text(R.string.multilang_pack_source_label)).assertExists()
        dialogNode("https://example.org/zedish").assertExists()

        // This pack kept no NOTICE.txt (no pack is installed under `zz`): the viewer says so.
        dialogNode(text(R.string.multilang_pack_view_notice)).performClick()
        composeRule.waitUntil(5_000) { exists(text(R.string.multilang_pack_notice_missing)) }
        dialogNode(text(R.string.multilang_pack_notice_title, "Zedish Test")).assertExists()
        // The viewer stacks over the management dialog (both have a Close): Back closes the top one.
        // Espresso picks a window once and waits only for that one: before the viewer has focus it
        // can pick the activity behind the dialogs, which never gets it (API 37.2, run 52031423519).
        // WindowInspector is API 29; older releases take the race.
        if (Build.VERSION.SDK_INT >= 29) composeRule.waitUntil(10_000) {
            composeRule.runOnUiThread { WindowInspector.getGlobalWindowViews().last().hasWindowFocus() }
        }
        Espresso.pressBack()
        assertNotShown(R.string.multilang_pack_notice_missing)
        composeRule.onNodeWithText(text(R.string.multilang_packs_dialog_title)).assertExists()

        // Delete asks first; Cancel returns to the list with the pack still in it.
        dialogNode(text(R.string.common_delete)).performClick()
        composeRule.onNodeWithText(text(R.string.multilang_pack_delete_title, "Zedish Test")).assertExists()
        composeRule.onNodeWithText(text(R.string.multilang_pack_delete_body)).assertExists()
        dialogNode(text(R.string.common_cancel)).performClick()

        composeRule.onNodeWithText(text(R.string.multilang_pack_delete_title, "Zedish Test")).assertDoesNotExist()
        dialogNode("Zedish Test").assertExists()
        check(composeRule.activity.installedLanguagePacks == listOf(pack)) { "Cancel must keep the pack" }
    }

    @Test
    fun aPackBuiltWithoutAttributionSaysSo() {
        openSection(packs = listOf(LanguagePackManifest(code = "zz", name = "Old Zedish", wordCount = 1)))
        openManageDialog()
        dialogNode(plural(R.plurals.multilang_pack_stats, 1, "zz", 1)).assertExists()

        dialogNode(text(R.string.multilang_pack_attribution_toggle)).performClick()

        dialogNode(text(R.string.multilang_pack_attribution_missing)).assertExists()
        assertNotShown(R.string.multilang_pack_view_notice)
    }

    @Test
    fun theCollisionWarningNamesTheCountTheLanguagesAndEachExample() {
        openSection()
        setState {
            collisionWarningKeyCount = 2
            collisionWarningLanguages = "English"
            collisionWarningExamples = listOf("cant" to "can't", "wont" to "won't")
            showCollisionWarningDialog = true
        }

        dialogNode(text(R.string.collision_warning_title)).assertExists()
        dialogNode(plural(R.plurals.collision_warning_body, 2, 2, "English")).assertExists()
        dialogNode(text(R.string.collision_warning_examples)).assertExists()
        dialogNode(text(R.string.multilang_collision_example, "cant", "can't")).assertExists()
        dialogNode(text(R.string.multilang_collision_example, "wont", "won't")).assertExists()

        dialogNode(context.getString(android.R.string.ok)).performClick()
        assertNotShown(R.string.collision_warning_title)
        check(!composeRule.activity.showCollisionWarningDialog)
    }

    @Test
    fun theLastImportOutcomeIsShownUnderTheButtons() {
        openSection()
        setState { languagePackImportStatus = LanguagePackImportStatus.Failed("Not a language pack: zedish.zip") }
        composeRule.onNodeWithText("Not a language pack: zedish.zip").performScrollTo().assertExists()

        setState { languagePackImportStatus = LanguagePackImportStatus.Imported("Imported Zedish (1,234 words)") }
        composeRule.onNodeWithText("Imported Zedish (1,234 words)").performScrollTo().assertExists()
        composeRule.onNodeWithText("Not a language pack: zedish.zip").assertDoesNotExist()
    }
}
