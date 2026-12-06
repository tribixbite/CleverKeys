package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import tribixbite.cleverkeys.backup.ChangeType
import tribixbite.cleverkeys.backup.DictImportPlan
import tribixbite.cleverkeys.backup.LangChanges
import tribixbite.cleverkeys.backup.LangWord
import tribixbite.cleverkeys.backup.LayoutThemeBindingDiff
import tribixbite.cleverkeys.backup.LegacyWordExclusions
import tribixbite.cleverkeys.backup.PrefValue
import tribixbite.cleverkeys.backup.SettingsChange

/**
 * Pure JVM tests for the import-preview helpers in `BackupRestorePreviewDialogs.kt` that
 * [BackupRestorePreviewRenderTest] leaves out: how a single value reads in a change row, the
 * per-layout theme and key-geometry lines, and the count on the settings preview's Apply button
 * for a 1.x file's dictionary words.
 *
 * Text resolves through [EnglishResourceText], so the English copy in `res/values` is pinned.
 *
 * Pinned:
 *  - Each [PrefValue] kind renders as the user reads it: strings quoted, numbers and booleans
 *    bare, an absent value as "(none)"; a change joins both sides with the resource arrow.
 *  - A theme line names the layout (or "System Settings" / "Custom Layout" when it has no name)
 *    and shows "Follow global theme" for an unbound side.
 *  - A key-geometry line lists the overridden XML attributes with their values (a border as
 *    true/false, whole numbers without a fraction) or "Global settings" for none.
 *  - A `layouts` blob whose entry count AND a geometry override change shows both.
 *  - The Apply count adds the words left in and the swipe priorities only while they are kept.
 */
class BackupRestorePreviewValueRenderTest {

    // ── renderPrefValue / renderDelta for plain values ───────────────────

    @Test
    fun eachValueKindRendersAsTheUserReadsIt() {
        assertThat(renderPrefValue(PrefValue.Unset, EnglishResourceText)).isEqualTo("(none)")
        assertThat(renderPrefValue(PrefValue.Bool(true), EnglishResourceText)).isEqualTo("true")
        assertThat(renderPrefValue(PrefValue.IntV(-3), EnglishResourceText)).isEqualTo("-3")
        assertThat(renderPrefValue(PrefValue.FloatV(0.75f), EnglishResourceText)).isEqualTo("0.75")
        assertThat(renderPrefValue(PrefValue.Str("de"), EnglishResourceText)).isEqualTo("\"de\"")
        assertThat(renderPrefValue(PrefValue.JsonBlob("""{"a":1}"""), EnglishResourceText))
            .isEqualTo("{1 key}")
    }

    @Test
    fun anAddedLanguageSlotReadsFromNone() {
        val change = SettingsChange(
            key = "pref_secondary_language",
            current = PrefValue.Unset,
            proposed = PrefValue.Str("de"),
            type = ChangeType.ADDED,
        )
        assertThat(renderDelta(change, EnglishResourceText)).isEqualTo("(none) → \"de\"")
    }

    @Test
    fun aBooleanAndAFloatChangeShowBothSides() {
        val bool = SettingsChange("vibrate_custom", PrefValue.Bool(false), PrefValue.Bool(true), ChangeType.MODIFIED)
        val float = SettingsChange("character_size", PrefValue.FloatV(1.15f), PrefValue.FloatV(0.9f), ChangeType.MODIFIED)
        assertThat(renderDelta(bool, EnglishResourceText)).isEqualTo("false → true")
        assertThat(renderDelta(float, EnglishResourceText)).isEqualTo("1.15 → 0.9")
    }

    @Test
    fun anAddedJsonBlobRendersItsSummaryFromNone() {
        // An unset key against a blob is not the structured two-blob diff: each side renders alone.
        val change = SettingsChange(
            key = "layouts",
            current = PrefValue.Unset,
            proposed = PrefValue.JsonBlob("""[{"name":"qwerty"},{"name":"dvorak"}]"""),
            type = ChangeType.ADDED,
        )
        assertThat(renderDelta(change, EnglishResourceText))
            .isEqualTo("(none) → [2 layouts: qwerty, dvorak]")
    }

    // ── renderLayoutThemeChange ──────────────────────────────────────────

    @Test
    fun aThemeLineNamesTheLayoutAndBothBindings() {
        val change = LayoutThemeBindingDiff.Change(LayoutThemeBindingDiff.Kind.NAMED, "latn_qwerty_us", "dark", "rosepine")
        assertThat(renderLayoutThemeChange(change, EnglishResourceText))
            .isEqualTo("latn_qwerty_us: theme dark → rosepine")
    }

    @Test
    fun anUnnamedEntryIsCalledByItsKindAndAnUnboundSideFollowsTheGlobalTheme() {
        val system = LayoutThemeBindingDiff.Change(LayoutThemeBindingDiff.Kind.SYSTEM, null, null, "cobalt")
        val custom = LayoutThemeBindingDiff.Change(LayoutThemeBindingDiff.Kind.CUSTOM, null, "cobalt", null)
        assertThat(renderLayoutThemeChange(system, EnglishResourceText))
            .isEqualTo("System Settings: theme Follow global theme → cobalt")
        assertThat(renderLayoutThemeChange(custom, EnglishResourceText))
            .isEqualTo("Custom Layout: theme cobalt → Follow global theme")
    }

    // ── renderLayoutGeometryChange ───────────────────────────────────────

    @Test
    fun aGeometryLineListsTheOverriddenAttributesWithTheirValues() {
        val change = LayoutThemeBindingDiff.GeometryChange(
            LayoutThemeBindingDiff.Kind.NAMED,
            "latn_qwerty_us",
            from = emptyMap(),
            to = linkedMapOf(
                KeyGeometryField.HORIZONTAL_GAP to 3f,
                KeyGeometryField.VERTICAL_GAP to 1.5f,
                KeyGeometryField.BORDER to 1f,
            ),
        )
        assertThat(renderLayoutGeometryChange(change, EnglishResourceText)).isEqualTo(
            "latn_qwerty_us: key spacing & borders Global settings → " +
                "key_horizontal_gap=3, key_vertical_gap=1.5, key_border=true"
        )
    }

    @Test
    fun aGeometryLineForAnUnnamedEntryGoingBackToGlobalSettings() {
        val custom = LayoutThemeBindingDiff.GeometryChange(
            LayoutThemeBindingDiff.Kind.CUSTOM, null,
            from = mapOf(KeyGeometryField.BORDER to 0f), to = emptyMap(),
        )
        val system = LayoutThemeBindingDiff.GeometryChange(
            LayoutThemeBindingDiff.Kind.SYSTEM, null,
            from = emptyMap(), to = mapOf(KeyGeometryField.HORIZONTAL_GAP to 2f),
        )
        assertThat(renderLayoutGeometryChange(custom, EnglishResourceText))
            .isEqualTo("Custom Layout: key spacing & borders key_border=false → Global settings")
        assertThat(renderLayoutGeometryChange(system, EnglishResourceText))
            .isEqualTo("System Settings: key spacing & borders Global settings → key_horizontal_gap=2")
    }

    @Test
    fun aLayoutsBlobWithAnAddedEntryAndAGeometryOverrideShowsBoth() {
        val cur = """[{"kind":"named","name":"latn_qwerty_us"}]"""
        val prop = """[{"kind":"named","name":"latn_qwerty_us","key_geometry":{"horizontal_gap":3}},""" +
            """{"kind":"system"}]"""
        assertThat(renderJsonBlobDelta(cur, prop, EnglishResourceText)).isEqualTo(
            "[1 → 2 items]  latn_qwerty_us: key spacing & borders Global settings → key_horizontal_gap=3"
        )
    }

    @Test
    fun aLayoutsBlobWhoseOnlyChangeIsGeometryHasNoCountLine() {
        val cur = """[{"kind":"named","name":"latn_qwerty_us","key_geometry":{"border":true}}]"""
        val prop = """[{"kind":"named","name":"latn_qwerty_us"}]"""
        assertThat(renderJsonBlobDelta(cur, prop, EnglishResourceText))
            .isEqualTo("latn_qwerty_us: key spacing & borders key_border=true → Global settings")
    }

    // ── selectedDictionaryChanges (Apply count of a 1.x file's words) ────

    private val legacyDictionary = DictImportPlan(
        sourceVersion = "1.2.3",
        perLanguage = mapOf(
            "en" to LangChanges(newCustomWords = mapOf("foo" to 100, "bar" to 50), newDisabledWords = listOf("teh")),
            "de" to LangChanges(newCustomWords = mapOf("Brot" to 80), newDisabledWords = emptyList()),
        ),
        mergedCustomWordsByLang = emptyMap(),
        mergedDisabledWordsByLang = emptyMap(),
        newSwipePriorityCount = 4,
    )

    @Test
    fun theApplyCountIsEveryWordPlusThePrioritiesWhenNothingIsLeftOut() {
        assertThat(selectedDictionaryChanges(legacyDictionary, LegacyWordExclusions.NONE)).isEqualTo(4 + 4)
    }

    @Test
    fun aWordLeftOutIsNotCountedAndOnlyInTheLanguageItWasLeftOutOf() {
        val exclusions = LegacyWordExclusions(
            // "foo" in German is not a word of the file: excluding it changes nothing.
            custom = setOf(LangWord("en", "foo"), LangWord("de", "foo")),
            disabled = setOf(LangWord("en", "teh")),
        )
        assertThat(selectedDictionaryChanges(legacyDictionary, exclusions)).isEqualTo(2 + 4)
    }

    @Test
    fun prioritiesLeftOutDropTheirLevelsFromTheCount() {
        val exclusions = LegacyWordExclusions(includePriorities = false)
        assertThat(selectedDictionaryChanges(legacyDictionary, exclusions)).isEqualTo(4)
    }
}
