package tribixbite.cleverkeys.backup

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.gson.JsonObject
import org.junit.Test

/**
 * Export then import is the identity, for EVERY exported setting (audit 2026-12-02, H15; the bug
 * class is that audit's D4 and D5).
 *
 * D4: the import range of `clipboard_max_item_size_kb` was narrowed and a value the app itself had
 * written was dropped without a row in the preview. D5: every export carried a default the import
 * then treated as the user's choice. Both were one key each, found by reading. The existing tests
 * (`SettingsImportPlanBuilderTest`, `SettingsRangeDriftTest`) pin the keys someone thought of; this
 * class walks the whole of [SETTINGS_DEFAULTS], so the next setting added with a default outside
 * its own range, a type its validator refuses, or an import range that rejects what its slider
 * writes is red without anyone having to think of it.
 *
 * What "export" means here: `BackupRestoreManager.exportConfig` seeds every [SETTINGS_DEFAULTS]
 * key (through [toExportableValue]) and overlays the stored prefs, then writes them with the same
 * scalar rules as [SettingsExporter.buildPreferencesJson]. The import is the real plan builder,
 * [SettingsImportPlanBuilder.fromJson]: what it puts in `changes` is what the applier writes, and
 * what it puts in `parseSkippedKeys` is what the user loses.
 *
 * Pure tier.
 */
class SettingsDefaultsImportIdentityTest {

    private val screen = ScreenMetrics(1080, 2400, 3.0f)

    /** The settings an export writes when nothing is stored: every default that is not bookkeeping. */
    private val exportedDefaults: Map<String, PrefValue> = SETTINGS_DEFAULTS.filterKeys {
        !SettingsValidation.isInternalPreference(it) &&
            !SettingsValidation.isDeprecatedPreference(it) &&
            !SettingsValidation.isDictionaryPreference(it)
    }

    /** A settings file holding exactly [values], in the exporter's own JSON encoding. */
    private fun backupOf(values: Map<String, PrefValue>): String {
        val (preferences, count) = SettingsExporter.buildPreferencesJson(values.mapValues { it.value.toExportableValue() })
        check(count == values.size) { "the exporter dropped ${values.size - count} of ${values.size} values" }
        return JsonObject().apply { add("preferences", preferences) }.toString()
    }

    /** A stored value of [default]'s storage type that differs from it (never validated: it is the device's). */
    private fun differentStoredValue(default: PrefValue): Any = when (default) {
        is PrefValue.Bool -> !default.v
        is PrefValue.IntV -> default.v + 1
        is PrefValue.FloatV -> default.v + 1f
        is PrefValue.Str -> default.v + "_other"
        is PrefValue.JsonBlob -> "[\"other\"]"
        is PrefValue.Unset -> error("a default is never Unset")
    }

    private fun invalid(plan: SettingsImportPlan): List<SkippedKey> =
        plan.parseSkippedKeys.filter { it.kind == SkipKind.INVALID_VALUE || it.kind == SkipKind.UNREADABLE }

    @Test
    fun theExportCoversTheDefaultsTable() {
        // Guard for every loop below: the filters must not have emptied the table.
        assertThat(exportedDefaults.size).isAtLeast(170)
        assertWithMessage("defaults that an export never writes because they are internal, deprecated or dictionary keys")
            .that(SETTINGS_DEFAULTS.keys - exportedDefaults.keys).isEmpty()
    }

    @Test
    fun everyDefaultPassesItsOwnImportValidation() {
        val refused = exportedDefaults.mapNotNull { (key, value) ->
            (SettingsValidation.validate(key, value) ?: SettingsValidation.storageTypeError(key, value))
                ?.let { "$key=${value.toExportableValue()}: $it" }
        }
        // A default its own validator refuses is dropped from every backup of a fresh install.
        assertWithMessage("defaults the import validation refuses").that(refused).isEmpty()
    }

    @Test
    fun importingAnExportOfDefaultsOntoAFreshInstallLosesAndChangesNothing() {
        val plan = SettingsImportPlanBuilder.fromJson(
            jsonString = backupOf(exportedDefaults),
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )
        assertWithMessage("exported defaults the import skips: ${plan.parseSkippedKeys.map { "${it.key} (${it.reason})" }}")
            .that(plan.parseSkippedKeys).isEmpty()
        // A key that is seeded on first use has no effective value while absent, so the file's
        // value is always written; every other default equals what the device already reads.
        assertWithMessage("rows a defaults-onto-defaults import shows: ${plan.changes.map { "${it.key}: ${it.current} → ${it.proposed}" }}")
            .that(plan.changes.map { it.key }.toSet() - SEEDED_WHEN_ABSENT_KEYS).isEmpty()
        assertThat(plan.internalRemoves).isEmpty()
    }

    @Test
    fun importingAnExportOfDefaultsOverOtherValuesRestoresEveryDefaultExactly() {
        val stored = exportedDefaults.mapValues { differentStoredValue(it.value) }
        val plan = SettingsImportPlanBuilder.fromJson(
            jsonString = backupOf(exportedDefaults),
            currentSnapshot = stored,
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )
        assertWithMessage("exported defaults the import refuses: ${invalid(plan).map { "${it.key} (${it.reason})" }}")
            .that(invalid(plan)).isEmpty()

        val proposed = plan.changes.associate { it.key to it.proposed }
        val notRestored = exportedDefaults.keys - proposed.keys
        assertWithMessage("settings whose exported default is not written back over a different stored value")
            .that(notRestored).isEmpty()
        // Value AND type: the applier calls putBoolean / putInt / putFloat / putString by the
        // PrefValue variant, and Config reads most keys with the raw typed getter.
        val altered = exportedDefaults.filter { (key, default) -> proposed[key] != default }
            .map { (key, default) -> "$key: exported $default, import writes ${proposed[key]}" }
        assertWithMessage("settings the round trip alters").that(altered).isEmpty()
        assertWithMessage("every row is a modification of a stored value")
            .that(plan.changes.map { it.type }.toSet()).containsExactly(ChangeType.MODIFIED)
    }

    @Test
    fun everyRangedIntegerSettingImportsBothEndsOfItsRangeAndNothingBeyond() {
        val ranged = exportedDefaults.filter { (key, default) ->
            default is PrefValue.IntV && SettingsValidation.intRangeFor(key) != null
        }
        assertThat(ranged.size).isAtLeast(30)
        for ((key, default) in ranged) {
            val range = SettingsValidation.intRangeFor(key)!!
            assertWithMessage("$key: default ${(default as PrefValue.IntV).v} lies in its import range $range")
                .that(default.v in range).isTrue()

            // Both ends are values the settings slider can store, so a backup may carry them.
            for (edge in listOf(range.first, range.last)) {
                val other = if (edge == range.first) range.last else range.first
                val plan = SettingsImportPlanBuilder.fromJson(
                    """{"preferences":{"$key":$edge}}""", mapOf(key to other), screen, SETTINGS_DEFAULTS,
                )
                if (edge == other) continue // a one-value range has nothing to change
                assertWithMessage("$key=$edge (an end of $range) must import as written; skipped: ${plan.parseSkippedKeys}")
                    .that(plan.changes.singleOrNull { it.key == key }?.proposed).isEqualTo(PrefValue.IntV(edge))
            }

            // One step outside: never stored as written. Refused with a visible row, or (a legacy
            // wider range) brought inside the range; what is forbidden is the out-of-range write.
            for (outside in listOf(range.first - 1, range.last + 1)) {
                val plan = SettingsImportPlanBuilder.fromJson(
                    """{"preferences":{"$key":$outside}}""", mapOf(key to default.v), screen, SETTINGS_DEFAULTS,
                )
                val written = (plan.changes.singleOrNull { it.key == key }?.proposed as? PrefValue.IntV)?.v
                assertWithMessage("$key=$outside is outside $range and must not be written as-is")
                    .that(written == null || written in range).isTrue()
                assertWithMessage("$key=$outside: the user is told (a skipped row) unless the value was brought into range")
                    .that(written != null || plan.parseSkippedKeys.any { it.key == key && it.kind == SkipKind.INVALID_VALUE })
                    .isTrue()
            }
        }
    }

    @Test
    fun integerSettingsWithoutAnImportRangeAreExactlyTheKnownOnes() {
        val unranged = exportedDefaults
            .filter { (key, default) -> default is PrefValue.IntV && SettingsValidation.intRangeFor(key) == null }
            .keys
        // A NEW integer setting must get an import range (SettingsValidation.INT_RANGES, from the
        // SettingsRanges constant its slider uses), not a line here. A key leaves this list when
        // it gains one.
        assertWithMessage(
            "integer settings an import accepts at ANY value. New here: add a range. Gone from " +
                "here: delete it from KNOWN_UNRANGED_INT_KEYS.",
        ).that(unranged).isEqualTo(KNOWN_UNRANGED_INT_KEYS)

        // What "no range" means for the user, pinned so the gap is a recorded fact: a hand-edited
        // or damaged file's value is written as it stands.
        for (key in KNOWN_UNRANGED_INT_KEYS) {
            val plan = SettingsImportPlanBuilder.fromJson(
                """{"preferences":{"$key":${Int.MIN_VALUE}}}""", emptyMap(), screen, SETTINGS_DEFAULTS,
            )
            assertWithMessage("$key: imports unchecked today").that(plan.changes.singleOrNull { it.key == key }?.proposed)
                .isEqualTo(PrefValue.IntV(Int.MIN_VALUE))
        }
    }

    private companion object {
        /**
         * Integer settings with a default but no import range (measured 2026-12-03). Only
         * `swipe_trail_color` is unbounded by nature (an ARGB colour uses all 32 bits).
         *
         * TODO(audit H15 follow-up, after the 2.0 tag): the other keys are read by `Config` with
         * `safeGetInt` and no clamp, so an imported `tap_duration_threshold: -1` or
         * `autocorrect_prefix_length: 100000` reaches the gesture and autocorrect code unchecked.
         * Give each the range its slider uses (and, per audit D4, the widest range any released
         * slider offered, clamped rather than refused).
         */
        val KNOWN_UNRANGED_INT_KEYS = setOf(
            "swipe_trail_color",
            "tap_duration_threshold",
            "double_space_threshold",
            "swipe_min_dwell_time",
            "subkey_popover_neutral_width",
            "subkey_popover_neutral_height",
            "selection_delete_vertical_threshold",
            "personalization_max_words",
            "autocorrect_max_length_diff",
            "autocorrect_prefix_length",
            "geo_max_results",
        )
    }
}
