package tribixbite.cleverkeys.backup

import com.google.common.truth.Truth.assertWithMessage
import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonParser
import org.junit.Test

class SettingsImportPlanBuilderTest {

    @Test
    fun customTerminalPackages_validImportAndInvalidTypesAreValidated() {
        assertThat(SettingsValidation.validate("custom_terminal_packages", PrefValue.Str("org.custom.shell, com.example.Remote"))).isNull()
        assertThat(SettingsValidation.validate("custom_terminal_packages", PrefValue.Str(""))).isNull()
        assertThat(SettingsValidation.validate("custom_terminal_packages", PrefValue.Str("org.valid.app,com.*"))).isNotNull()
        assertThat(SettingsValidation.validate("custom_terminal_packages", PrefValue.Bool(true))).isNotNull()
        assertThat(SettingsValidation.validate("custom_terminal_packages", PrefValue.IntV(1))).isNotNull()
        assertThat(SettingsValidation.validate("custom_terminal_packages", PrefValue.FloatV(1f))).isNotNull()
        assertThat(SettingsValidation.validate("custom_terminal_packages", PrefValue.JsonBlob("[]"))).isNotNull()
        val json = """{"preferences":{"custom_terminal_packages":"org.custom.shell"}}"""
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)
        assertThat(plan.changes.single().proposed).isEqualTo(PrefValue.Str("org.custom.shell"))
        assertThat(plan.parseSkippedKeys).isEmpty()
        val invalid = SettingsImportPlanBuilder.fromJson(json.replace("org.custom.shell", "com.*"), emptyMap(), screen)
        assertThat(invalid.changes).isEmpty()
        assertThat(invalid.parseSkippedKeys.map { it.key }).contains("custom_terminal_packages")
    }

    /**
     * The three clipboard limits are stored as Int and exported in their text form (b20be6218).
     * Only `clipboard_history_limit` was checked; a non-numeric size or item limit imported
     * cleanly, was stored as that String and every reader fell back to its default without a word
     * (Fable review 2026-11-26). Each is now a number in its range, read trimmed like the applier.
     */
    @Test
    fun theClipboardLimitsImportOnlyAsNumbersInRange() {
        for (key in listOf("clipboard_history_limit", "clipboard_size_limit_mb", "clipboard_max_item_size_kb")) {
            assertThat(SettingsValidation.validate(key, PrefValue.Str("abc"))).isNotNull()
            assertThat(SettingsValidation.validate(key, PrefValue.Str(""))).isNotNull()
            assertThat(SettingsValidation.validate(key, PrefValue.Str("-5"))).isNotNull()
            assertThat(SettingsValidation.validate(key, PrefValue.Bool(true))).isNotNull()
        }
        assertThat(SettingsValidation.validate("clipboard_history_limit", PrefValue.Str(" 50 "))).isNull()
        assertThat(SettingsValidation.validate("clipboard_history_limit", PrefValue.Str("9999"))).isNotNull()
        assertThat(SettingsValidation.validate("clipboard_size_limit_mb", PrefValue.Str("5"))).isNull()
        assertThat(SettingsValidation.validate("clipboard_size_limit_mb", PrefValue.Str("0"))).isNull()
        assertThat(SettingsValidation.validate("clipboard_max_item_size_kb", PrefValue.Str("512"))).isNull()
        // The reader clamps an item size to 64..1024; the validator refuses anything outside it.
        // (A 1.0-1.3 backup's 1025..5000 never reaches it: the plan clamps that legacy range first,
        // see legacyClipboardItemSize_clampsIntoTheCurrentRange.)
        assertThat(SettingsValidation.validate("clipboard_max_item_size_kb", PrefValue.Str("8"))).isNotNull()
        // The Int form (a hand-edited file) is accepted inside the same ranges.
        assertThat(SettingsValidation.validate("clipboard_size_limit_mb", PrefValue.IntV(5))).isNull()
        assertThat(SettingsValidation.validate("clipboard_max_item_size_kb", PrefValue.IntV(5000))).isNotNull()
    }

    /**
     * Robustness audit 2026-12-10, F3: `swipe_min_distance` (raw px) became
     * `swipe_min_distance_percent` (% of a key's width). A backup from before converts through
     * the reference 108 px key, as Config.migrate does on the device; a backup carrying both
     * keeps the new one and drops the old.
     */
    @Test
    fun legacySwipeMinDistancePx_importsAsAPercentOfTheKeyWidth() {
        val plan = SettingsImportPlanBuilder.fromJson("""{"preferences":{"swipe_min_distance":100.0}}""", emptyMap(), screen)
        assertThat(plan.changes.single { it.key == "swipe_min_distance_percent" }.proposed).isEqualTo(PrefValue.IntV(93))
        assertThat(plan.changes.map { it.key }).doesNotContain("swipe_min_distance")
        assertThat(plan.internalRemoves).contains("swipe_min_distance")

        val both = SettingsImportPlanBuilder.fromJson(
            """{"preferences":{"swipe_min_distance":100.0,"swipe_min_distance_percent":40}}""", emptyMap(), screen
        )
        assertThat(both.changes.single { it.key == "swipe_min_distance_percent" }.proposed).isEqualTo(PrefValue.IntV(40))
        assertThat(both.changes.map { it.key }).doesNotContain("swipe_min_distance")
    }

    /**
     * Audit 2026-12-02 (regression from fda0160ae): v1.0-v1.3 offered a 100..5000 KB slider for
     * the largest clipping; v1.4 narrowed it to 64..1024 and migrated a stored value down when
     * Settings opened. A 1.x backup's 1100..5000 was then a skipped INVALID_VALUE row (and a full
     * restore shows no preview), so the user's raised limit fell back to the 512 default. Inside
     * that legacy range it now imports clamped, as v1.4 migrated it; outside it is still refused.
     */
    @Test
    fun legacyClipboardItemSize_clampsIntoTheCurrentRange() {
        val key = "clipboard_max_item_size_kb"
        fun plan(literal: String) =
            SettingsImportPlanBuilder.fromJson("""{"preferences":{"$key":$literal}}""", emptyMap(), screen)
        for (literal in listOf("\"5000\"", "\"1100\"", "5000")) {
            val p = plan(literal)
            assertThat(p.parseSkippedKeys.map { it.key }).doesNotContain(key)
            assertThat(p.changes.single().proposed).isEqualTo(PrefValue.Str("1024"))
        }
        // In range: unchanged. Outside the legacy range too: still refused.
        assertThat(plan("\"256\"").changes.single().proposed).isEqualTo(PrefValue.Str("256"))
        for (literal in listOf("\"8\"", "\"9000\"")) {
            val p = plan(literal)
            assertThat(p.changes).isEmpty()
            assertThat(p.parseSkippedKeys.single { it.key == key }.kind).isEqualTo(SkipKind.INVALID_VALUE)
        }
    }

    /**
     * F2 (maintainer, 2026-12-13): Max Distance's range became 50..140. A backup's 141..200 was
     * valid when exported, so it imports converted to 140 (as the v8 migration lowers a stored
     * value) instead of being skipped; outside the old 50..200 it is still refused.
     */
    @Test
    fun legacyMaxDistance_above140_importsAs140() {
        val key = "short_gesture_max_distance"
        fun plan(literal: String) =
            // The device holds 100, so the converted 140 is a change row (at the default 140 the
            // converted value would be no change at all, and the plan correctly shows none).
            SettingsImportPlanBuilder.fromJson("""{"preferences":{"$key":$literal}}""", mapOf(key to 100), screen)
        for (literal in listOf("200", "175", "141")) { // an Int pref: a quoted "175" is a type error, as for every Int key
            val p = plan(literal)
            assertThat(p.parseSkippedKeys.map { it.key }).doesNotContain(key)
            val proposed = p.changes.single { it.key == key }.proposed
            assertThat(proposed).isEqualTo(PrefValue.IntV(140))
        }
        // In range: unchanged (140 is the default, so it may be no change at all).
        assertThat(plan("120").changes.single { it.key == key }.proposed).isEqualTo(PrefValue.IntV(120))
        for (literal in listOf("201", "49")) {
            val p = plan(literal)
            assertThat(p.changes.map { it.key }).doesNotContain(key)
            assertThat(p.parseSkippedKeys.single { it.key == key }.kind).isEqualTo(SkipKind.INVALID_VALUE)
        }
    }

    private val screen = ScreenMetrics(width = 1080, height = 2400, density = 3.0f)

    // ── D2: Swiss German spelling (pref_german_swiss_spelling) ──────────────────────────────

    @Test
    fun germanSwissSpelling_backupRoundTripsBothChoices() {
        val key = tribixbite.cleverkeys.LanguagePrefs.GERMAN_SWISS_SPELLING
        assertThat(SETTINGS_DEFAULTS[key]).isEqualTo(PrefValue.Bool(false))
        for (choice in listOf(true, false)) {
            val (obj, count) = SettingsExporter.buildPreferencesJson(mapOf(key to choice))
            assertThat(count).isEqualTo(1)
            // Onto a device holding the other choice …
            val flipped = SettingsImportPlanBuilder.fromJson("""{"preferences":$obj}""", mapOf(key to !choice), screen)
            assertThat(flipped.changes.single().proposed).isEqualTo(PrefValue.Bool(choice))
            assertThat(flipped.changes.single().type).isEqualTo(ChangeType.MODIFIED)
            // … and onto one where the same choice is already stored: nothing to do.
            val same = SettingsImportPlanBuilder.fromJson("""{"preferences":$obj}""", mapOf(key to choice), screen)
            assertThat(same.changes).isEmpty()
            assertThat(flipped.parseSkippedKeys + same.parseSkippedKeys).isEmpty()
        }
    }

    @Test
    fun germanSwissSpelling_anExplicitChoiceIsWrittenOverAnAbsentKey() {
        // The key is absent until German is first served, then seeded from the system languages
        // (on for de-CH / de-LI). So an imported OFF is a change even though it equals the static
        // default: skipped, the next Swiss phone would seed the switch back on.
        val key = tribixbite.cleverkeys.LanguagePrefs.GERMAN_SWISS_SPELLING
        assertThat(SEEDED_WHEN_ABSENT_KEYS).contains(key)
        for (choice in listOf(false, true)) {
            val plan = SettingsImportPlanBuilder.fromJson("""{"preferences":{"$key":$choice}}""", emptyMap(), screen)
            val change = plan.changes.single()
            assertThat(change.key).isEqualTo(key)
            assertThat(change.type).isEqualTo(ChangeType.ADDED)
            assertThat(change.current).isEqualTo(PrefValue.Unset)
            assertThat(change.proposed).isEqualTo(PrefValue.Bool(choice))
        }
        // A backup that never served German carries no key, and writes none.
        val none = SettingsImportPlanBuilder.fromJson("""{"preferences":{"key_height":50}}""", mapOf("key_height" to 50), screen)
        assertThat(none.changes).isEmpty()
    }

    @Test
    fun germanSwissSpelling_aWrongTypedValueIsSkipped() {
        val key = tribixbite.cleverkeys.LanguagePrefs.GERMAN_SWISS_SPELLING
        for (bogus in listOf("\"yes\"", "1", "1.5")) {
            val plan = SettingsImportPlanBuilder.fromJson("""{"preferences":{"$key":$bogus}}""", emptyMap(), screen)
            assertThat(plan.changes).isEmpty()
            assertThat(plan.parseSkippedKeys.map { it.key }).contains(key)
        }
    }

    @Test
    fun germanSwissSpelling_aSettingsResetRemovesTheKeySoTheDeviceSeedsItAgain() {
        val key = tribixbite.cleverkeys.LanguagePrefs.GERMAN_SWISS_SPELLING
        val policy = tribixbite.cleverkeys.ui.settings.SettingsResetPolicy
        assertThat(policy.keysToRemove(setOf(key, "custom_words_de"))).containsExactly(key)
        assertThat(policy.seedValues().keys).doesNotContain(key)
    }

    @Test
    fun unfinishedWordMode_backupRoundTripsEveryOfferedChoiceAndRejectsOthers() {
        val key = tribixbite.cleverkeys.autocorrect.AutocorrectTuning.Keys.UNFINISHED_WORD_MODE.key
        assertThat(key).isEqualTo("autocorrect_unfinished_word_mode")
        assertThat(SETTINGS_DEFAULTS[key]).isEqualTo(PrefValue.Str("keep"))
        for (mode in tribixbite.cleverkeys.autocorrect.UnfinishedWordMode.OFFERED) {
            val (obj, _) = SettingsExporter.buildPreferencesJson(mapOf(key to mode.prefValue))
            // The device currently holds the other choice, so the import is a real change (an
            // absent key reads as the default "keep", which would make importing "keep" a no-op).
            val other = tribixbite.cleverkeys.autocorrect.UnfinishedWordMode.OFFERED.first { it != mode }.prefValue
            val plan = SettingsImportPlanBuilder.fromJson("""{"preferences":$obj}""", mapOf(key to other), screen)
            assertThat(plan.changes.single().proposed).isEqualTo(PrefValue.Str(mode.prefValue))
            assertThat(plan.parseSkippedKeys).isEmpty()
        }
        // "complete" (round 7, failed DEV — eval doc §19.5) is not offered, so a backup cannot set it.
        for (v in listOf("always", "complete")) {
            val bogus = SettingsImportPlanBuilder.fromJson("""{"preferences":{"$key":"$v"}}""", emptyMap(), screen)
            assertThat(bogus.changes).isEmpty()
            assertThat(bogus.parseSkippedKeys.map { it.key }).contains(key)
        }
        assertThat(SettingsValidation.validate(key, PrefValue.Bool(true))).isNotNull()
    }


    @Test
    fun sourceScreen_carriesTheFilesOwnDensity() {
        // Device test 2026-11-23: an S25U backup (screen_density 2.625) previewed on a Pixel 8 Pro
        // (2.25) read "Source screen: 1080×2118@2.25" — the builder copied THIS device's density.
        val json = """{"metadata":{"screen_width":1080,"screen_height":2118,"screen_density":2.625},"preferences":{}}"""
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)
        assertThat(plan.sourceScreen).isEqualTo(ScreenMetrics(1080, 2118, 2.625f))
        // The early return for a file without preferences reports the same source.
        val noPrefs = SettingsImportPlanBuilder.fromJson(json.substringBefore(",\"preferences\"") + "}", emptyMap(), screen)
        assertThat(noPrefs.sourceScreen.density).isEqualTo(2.625f)
        // A file written before the field existed shows this device's density, as before.
        val old = """{"metadata":{"screen_width":720,"screen_height":1280},"preferences":{}}"""
        assertThat(SettingsImportPlanBuilder.fromJson(old, emptyMap(), screen).sourceScreen.density)
            .isEqualTo(screen.density)
    }

    @Test
    fun emptyDelta_whenJsonMatchesCurrentSnapshot() {
        val json = """{"metadata":{"app_version":"1.4.0","screen_width":1080,"screen_height":2400},"preferences":{"key_height":50}}"""
        val current = mapOf<String, Any?>("key_height" to 50)

        val plan = SettingsImportPlanBuilder.fromJson(json, current, screen)

        assertThat(plan.changes).isEmpty()
        assertThat(plan.parseSkippedKeys).isEmpty()
        assertThat(plan.internalRemoves).isEmpty()
        assertThat(plan.sourceVersion).isEqualTo("1.4.0")
    }

    @Test
    fun modifiedKey_intValueChanged() {
        val json = """{"preferences":{"key_height":60}}"""

        val plan = SettingsImportPlanBuilder.fromJson(json, mapOf("key_height" to 50), screen)

        assertThat(plan.changes).hasSize(1)
        val c = plan.changes.single()
        assertThat(c.key).isEqualTo("key_height")
        assertThat(c.type).isEqualTo(ChangeType.MODIFIED)
        assertThat(c.current).isEqualTo(PrefValue.IntV(50))
        assertThat(c.proposed).isEqualTo(PrefValue.IntV(60))
    }

    @Test
    fun addedKey_absentInSnapshot() {
        val json = """{"preferences":{"new_key":"hello"}}"""

        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)

        assertThat(plan.changes).hasSize(1)
        val c = plan.changes.single()
        assertThat(c.type).isEqualTo(ChangeType.ADDED)
        assertThat(c.current).isEqualTo(PrefValue.Unset)
        assertThat(c.proposed).isEqualTo(PrefValue.Str("hello"))
    }

    @Test
    fun prefValueVariants_eachJsonTypeMaterializesCorrectly() {
        val json = """{
            "preferences":{
                "b":true, "i":42, "f":3.14, "s":"hi"
            }
        }""".trimIndent()

        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)
        val byKey = plan.changes.associateBy { it.key }

        assertThat(byKey["b"]!!.proposed).isEqualTo(PrefValue.Bool(true))
        assertThat(byKey["i"]!!.proposed).isEqualTo(PrefValue.IntV(42))
        // Gson treats 3.14 as Double — caller decides Float vs Double.
        // Settings uses Float; verify FloatV with the original literal.
        assertThat(byKey["f"]!!.proposed).isEqualTo(PrefValue.FloatV(3.14f))
        assertThat(byKey["s"]!!.proposed).isEqualTo(PrefValue.Str("hi"))
    }

    @Test
    fun jsonBlobPref_layoutsKey_classifiedAsJsonBlob() {
        val rawLayouts = """[{"name":"qwerty"},{"name":"dvorak"}]"""
        val json = """{"preferences":{"layouts":$rawLayouts}}"""

        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)

        val c = plan.changes.single { it.key == "layouts" }
        assertThat(c.proposed).isInstanceOf(PrefValue.JsonBlob::class.java)
        // Canonicalized via JsonParser → toString — round-trip equality is the contract.
        val canonical = JsonParser.parseString(rawLayouts).toString()
        assertThat((c.proposed as PrefValue.JsonBlob).raw).isEqualTo(canonical)
    }

    /**
     * Per-layout theme binding: the binding is a field inside the `layouts` entries, so it adds
     * no preference key to classify — it travels in the already-classified `layouts` JSON blob.
     * Pins that a backup differing ONLY in a theme binding is a reviewable MODIFIED row (not
     * silently "unchanged"), and that an identical blob produces no row.
     */
    @Test
    fun layoutsBlob_differingOnlyInAThemeBinding_isAModifiedChange() {
        val current = """["latn_qwerty_us",{"kind":"system"}]"""
        val bound = """[{"kind":"named","name":"latn_qwerty_us","theme":"custom_not-on-this-device"},{"kind":"system"}]"""

        val plan = SettingsImportPlanBuilder.fromJson(
            """{"preferences":{"layouts":$bound}}""", mapOf("layouts" to current), screen,
        )
        val c = plan.changes.single { it.key == "layouts" }
        assertThat(c.type).isEqualTo(ChangeType.MODIFIED)
        assertThat((c.proposed as PrefValue.JsonBlob).raw).isEqualTo(JsonParser.parseString(bound).toString())
        assertThat(plan.parseSkippedKeys).isEmpty()

        val same = SettingsImportPlanBuilder.fromJson(
            """{"preferences":{"layouts":$bound}}""", mapOf("layouts" to bound), screen,
        )
        assertThat(same.changes).isEmpty()
    }

    /**
     * Review 2026-11-14 H4: a value whose type differs from the key's default must be skipped.
     * `Config` reads these keys with raw `getBoolean`/`getInt`, so a stored Int under a Bool key
     * throws ClassCastException in the IME's `onCreate` on every bind: a crash loop until the
     * app's data is cleared.
     */
    @Test
    fun aFileCarryingOnlyDiyThemesIsNotNothingToImport() {
        // Review 2026-11-14 M8: the handler's "No changes" short-circuit ignored the DIY-theme
        // section, so a themes-only settings file could never be imported.
        val empty = SettingsImportPlanBuilder.fromJson("""{"preferences":{}}""", emptyMap(), screen)
        assertThat(empty.hasNothingToImport).isTrue()
        assertThat(empty.copy(customThemesImportSize = 2).hasNothingToImport).isFalse()
        assertThat(empty.copy(shortSwipeImportSize = 1).hasNothingToImport).isFalse()
    }

    @Test
    fun wrongTypedValuesForKnownKeysAreSkipped() {
        val json = """{"preferences":{
            "look_backdrop_motion": 1,
            "border_config": "true",
            "custom_border_radius": true,
            "swipe_trail_color": "#ff0000"
        }}"""
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)

        assertThat(plan.changes.map { it.key }).containsNoneOf(
            "look_backdrop_motion", "border_config", "custom_border_radius", "swipe_trail_color",
        )
        assertThat(plan.parseSkippedKeys.map { it.key }).containsAtLeast(
            "look_backdrop_motion", "border_config", "custom_border_radius", "swipe_trail_color",
        )
    }

    @Test
    fun wrongTypedValuesForKeysWithoutADefaultAreSkippedToo() {
        // Follow-up review 2026-11-15: keys with no SETTINGS_DEFAULTS entry were not type-checked.
        // The exporter writes them (prefs.all), so a hand edit reaches Config.refresh's readers.
        val json = """{"preferences":{
            "clipboard_custom_rules_uri": true,
            "extra_key_switch_clipboard": 1,
            "keyboard_height_unfolded": "40"
        }}"""
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)

        val keys = listOf("clipboard_custom_rules_uri", "extra_key_switch_clipboard", "keyboard_height_unfolded")
        assertThat(plan.changes.map { it.key }).containsNoneIn(keys)
        assertThat(plan.parseSkippedKeys.map { it.key }).containsAtLeastElementsIn(keys)

        val right = SettingsImportPlanBuilder.fromJson(
            """{"preferences":{"clipboard_custom_rules_uri":"content://x/rules.json","extra_key_switch_clipboard":true}}""",
            emptyMap(), screen,
        )
        assertThat(right.changes.map { it.key })
            .containsAtLeast("clipboard_custom_rules_uri", "extra_key_switch_clipboard")
    }

    @Test
    fun rightTypedValuesForTheSameKeysStillImport() {
        val json = """{"preferences":{"look_backdrop_motion": false, "custom_border_radius": 12}}"""
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)

        assertThat(plan.changes.map { it.key }).containsAtLeast("look_backdrop_motion", "custom_border_radius")
        assertThat(plan.parseSkippedKeys.map { it.key })
            .containsNoneOf("look_backdrop_motion", "custom_border_radius")
    }

    @Test
    fun everyFloatDefaultIsReadAsAFloatPreference() {
        // A JSON `5` for a Float key must stay a Float (`isFloatPreference` decides the parse);
        // the hand list missed keys added after it was written.
        val missing = SETTINGS_DEFAULTS.filterValues { it is PrefValue.FloatV }.keys
            .filterNot { SettingsValidation.isFloatPreference(it) }
        assertThat(missing).isEmpty()
    }

    @Test
    fun legacyHorizontalMargin_synthesizesNewKeysAndQueuesRemove() {
        val json = """{"preferences":{"horizontal_margin_portrait":24}}"""
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)

        // The legacy key never lands in `changes` (user wouldn't see "old key" rows).
        assertThat(plan.changes.map { it.key }).containsExactly("margin_left_portrait", "margin_right_portrait")
        // Both new keys are ADDED (snapshot is empty).
        assertThat(plan.changes.all { it.type == ChangeType.ADDED }).isTrue()
        // The legacy key's removal is queued so apply explicitly drops it from prefs.
        assertThat(plan.internalRemoves).containsExactly("horizontal_margin_portrait")
        // And it's listed in parseSkippedKeys so the user can audit what was dropped.
        assertThat(plan.parseSkippedKeys.map { it.key }).contains("horizontal_margin_portrait")
    }

    @Test
    fun legacyHorizontalMargins_allFourPairsConverted() {
        // Density 3.0, width 1080: 24dp * 3.0 = 72px ; 72/1080 = 0.0667 → 6%.
        val json = """{"preferences":{
            "horizontal_margin_portrait":24,
            "horizontal_margin_landscape":24,
            "horizontal_margin_portrait_unfolded":24,
            "horizontal_margin_landscape_unfolded":24
        }}""".trimIndent()
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)

        // Eight ADDED rows expected (left + right per orientation × 4).
        val addedKeys = plan.changes.filter { it.type == ChangeType.ADDED }.map { it.key }.toSet()
        assertThat(addedKeys).containsAtLeast(
            "margin_left_portrait", "margin_right_portrait",
            "margin_left_landscape", "margin_right_landscape",
            "margin_left_portrait_unfolded", "margin_right_portrait_unfolded",
            "margin_left_landscape_unfolded", "margin_right_landscape_unfolded",
        )
        // All four legacy keys queued for removal.
        assertThat(plan.internalRemoves.toSet()).containsExactly(
            "horizontal_margin_portrait",
            "horizontal_margin_landscape",
            "horizontal_margin_portrait_unfolded",
            "horizontal_margin_landscape_unfolded",
        )
    }

    @Test
    fun legacyBottomMargin_dpAboveThirty_convertedToPercent() {
        // 50dp * 3.0 / 2400 * 100 = 6.25 → 6%.
        val json = """{"preferences":{"margin_bottom_portrait":50}}"""
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)

        val change = plan.changes.single { it.key == "margin_bottom_portrait" }
        val proposed = change.proposed as PrefValue.IntV
        assertThat(proposed.v).isLessThan(30)
        assertThat(proposed.v).isAtLeast(1)
    }

    @Test
    fun legacyBottomMargin_valueAtOrBelowThirty_passesThrough() {
        // ≤30 may already be a percent — leave alone.
        val json = """{"preferences":{"margin_bottom_portrait":15}}"""
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)

        val change = plan.changes.single { it.key == "margin_bottom_portrait" }
        assertThat((change.proposed as PrefValue.IntV).v).isEqualTo(15)
    }

    @Test
    fun internalPreferenceKeys_landInSkippedNotChanges() {
        // All three internal keys from BackupRestoreManager.isInternalPreference.
        val json = """{"preferences":{
            "version":42,
            "current_layout_portrait":3,
            "current_layout_landscape":2
        }}""".trimIndent()
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)

        assertThat(plan.changes).isEmpty()
        assertThat(plan.parseSkippedKeys.map { it.key }).containsExactly(
            "version", "current_layout_portrait", "current_layout_landscape"
        )
        plan.parseSkippedKeys.forEach {
            assertThat(it.reason).isEqualTo("internal preference")
            // The preview shows the typed kind (localized), not the English reason.
            assertThat(it.kind).isEqualTo(SkipKind.INTERNAL)
        }
    }

    @Test
    fun floatKey_dispatchesToFloatVNotIntV_evenWhenJsonValueIsIntegerMultiple() {
        // Regression for the round-3 reviewer's correctness finding:
        // SharedPreferences throws ClassCastException if a key historically
        // stored as Float is overwritten with putInt. The dispatch is BY KEY.
        // swipe_trail_width is in isFloatPreference's allowlist; even when
        // the import JSON has 5.0 (no fractional part), it must produce
        // FloatV, NOT IntV.
        val json = """{"preferences":{"swipe_trail_width":5.0}}"""
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)
        val change = plan.changes.single { it.key == "swipe_trail_width" }
        assertThat(change.proposed).isInstanceOf(PrefValue.FloatV::class.java)
        assertThat((change.proposed as PrefValue.FloatV).v).isEqualTo(5.0f)
    }

    @Test
    fun nonFloatKey_dispatchesToIntVForIntegerJson() {
        val json = """{"preferences":{"key_height":50}}"""
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)
        val change = plan.changes.single { it.key == "key_height" }
        assertThat(change.proposed).isEqualTo(PrefValue.IntV(50))
    }

    @Test
    fun isFloatPreferenceParityWithLegacy() {
        // Spot-check the ported set covers the categories listed in the
        // legacy method's source comments. Update as the legacy method evolves.
        val expectedFloatKeys = listOf(
            "character_size", "swipe_trail_width", "swipe_trail_glow_radius",
            "swipe_min_key_distance", "prediction_context_boost",
            "autocorrect_char_match_threshold", "slider_speed_max",
        )
        expectedFloatKeys.forEach {
            assertThat(SettingsValidation.isFloatPreference(it)).isTrue()
        }
        val expectedNonFloatKeys = listOf("key_height", "version", "layouts", "primary_language")
        expectedNonFloatKeys.forEach {
            assertThat(SettingsValidation.isFloatPreference(it)).isFalse()
        }
    }

    @Test
    fun internalKeys_setMatchesLegacyMethod() {
        // Drift guard. INTERNAL_KEYS is the single source of truth for both
        // export-filter and import-filter (BackupRestoreManager.isInternalPreference
        // now delegates here). Hard-code the expected set explicitly so any
        // future addition is reviewed deliberately, not slipped in silently.
        val expected = setOf(
            "version",
            "current_layout_portrait",
            "current_layout_landscape",
            "margin_prefs_version",            // legacy backup pollution
            "need_migration",                  // DirectBoot prefs migration
            "lang_pref_migration_version",     // language-prefs migration
            "vibrate_custom_migration_v1",     // one-time #154 vibrate_custom cleanup
            "selection_history_reset_pending", // v4 learning-consent: one-time wipe request
            "voice_ime_known",                 // runtime IME state
            "voice_ime_last_used",             // runtime IME state
            "ime_prompt_shown_this_session",   // legacy pre-I-7 per-session flag (retired)
            "ime_prompt_last_boot_ms",         // I-7 (2026-09-08): boot instant of the last prompt, device-bound
            // 2026-11-23: its replacement, this device's Settings.Global.BOOT_COUNT at the last
            // prompt; a restore offered the source phone's count (161) as an "Added" row.
            "ime_prompt_last_boot_count",
            // Backup-encryption state (Stage B) — never exported (§8.2).
            "backup_passphrase_ciphertext",    // Keystore-wrapped passphrase
            "backup_passphrase_iv",            // GCM IV for the wrapped passphrase
            "backup_allow_intent_passphrase",  // headless --es passphrase opt-in
            "backup_last_headless_action_ms",  // in-prefs rate-limit timestamp
            // 2026-08-29: derived per-device cache of imported-langpack CTC eligibility,
            // fingerprinted by local file length+mtime — meaningless on any other device.
            "ctc_langpack_verdicts",
            // 2026-10-10: Dictionary Manager legacy-frequency offer dismissals — per-device UI
            // state, so a restore elsewhere re-offers imported old-default entries.
            "legacy_custom_freq_offer_dismissed",
            // 2026-10-29: voice input — this device's microphone opt-in and its "don't ask
            // again" state; a restore elsewhere must not turn voice input on.
            "voice_input_enabled",
            "voice_mic_permission_blocked",
            // The choice between THIS device's installed voice packs, by pack id; packs are
            // files no backup carries.
            "voice_active_packs",
        )
        assertThat(SettingsValidation.INTERNAL_KEYS).isEqualTo(expected)
    }

    @Test
    fun outOfRangeIntValue_landsInSkipped() {
        // keyboard_height has range 10..100 in BackupRestoreManager.validateIntPreference.
        val json = """{"preferences":{"keyboard_height":99999}}"""
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)

        val rejected = plan.parseSkippedKeys.singleOrNull { it.key == "keyboard_height" }
        assertThat(rejected).isNotNull()
        assertThat(rejected!!.reason).contains("out of range")
        assertThat(plan.changes.any { it.key == "keyboard_height" }).isFalse()
    }

    @Test
    fun typeMismatch_landsInSkipped() {
        // Int-typed key receives a string — must reject.
        val json = """{"preferences":{"keyboard_height":"definitely-not-a-number"}}"""
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)

        assertThat(plan.parseSkippedKeys.any { it.key == "keyboard_height" }).isTrue()
    }

    @Test
    fun shortSwipeSection_recordsSizeAndRawJson() {
        val ssJson = """{"q":{"up":"DEL"}}"""
        val json = """{"preferences":{}, "short_swipe_customizations":$ssJson}"""

        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)

        assertThat(plan.shortSwipeImportSize).isEqualTo(1)
        // G-2 (comprehensive audit 2026-09-06): the raw JSON handed to
        // ShortSwipeCustomizationManager.importFromJson must be the WRAPPED v2 shape its
        // Gson model parses. A flat section passed through verbatim previewed N mappings
        // but imported 0 (and REPLACE mode had already cleared the user's set) — so the
        // builder normalizes flat → {"version":2,"mappings":{…}}.
        val expected = JsonParser.parseString("""{"version":2,"mappings":$ssJson}""").toString()
        assertThat(plan.shortSwipeImportRawJson).isEqualTo(expected)
    }

    @Test
    fun shortSwipeSection_wrappedShapePassesThroughUntouched() {
        val ssJson = """{"mappings":{"q":{"up":"DEL"}},"version":2}"""
        val json = """{"preferences":{}, "short_swipe_customizations":$ssJson}"""

        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)

        assertThat(plan.shortSwipeImportSize).isEqualTo(1)
        assertThat(plan.shortSwipeImportRawJson).isEqualTo(JsonParser.parseString(ssJson).toString())
    }

    @Test
    fun shortSwipeSize_countsMappingsNotWrapperKeys() {
        // The v2 export shape wraps the mappings: {"mappings": {...}, "version": 2}. The
        // count shown in the import preview ("N short-swipe mappings in this backup") must
        // be the key×direction MAPPINGS — counting the wrapper's own keys reported "2
        // mappings" for a backup with none (found on-device, N-DEV 2026-09-03).
        val empty = """{"preferences":{}, "short_swipe_customizations":{"mappings":{},"version":2}}"""
        assertThat(
            SettingsImportPlanBuilder.fromJson(empty, emptyMap(), screen).shortSwipeImportSize
        ).isEqualTo(0)

        // Three mappings across two keys — the direction entries are the unit, not the keys.
        val three = """{"preferences":{}, "short_swipe_customizations":
            {"mappings":{"q":{"up":"DEL","down":"TAB"},"w":{"left":"ESC"}},"version":2}}"""
        assertThat(
            SettingsImportPlanBuilder.fromJson(three, emptyMap(), screen).shortSwipeImportSize
        ).isEqualTo(3)

        // Legacy flat shape (no wrapper): top-level keys are keyCodes; same unit applies.
        val legacyTwo = """{"preferences":{}, "short_swipe_customizations":
            {"q":{"up":"DEL","down":"TAB"}}}"""
        assertThat(
            SettingsImportPlanBuilder.fromJson(legacyTwo, emptyMap(), screen).shortSwipeImportSize
        ).isEqualTo(2)
    }

    @Test
    fun collidingShortSwipeImport_surfacesAsAChangedRowInThePreviewDiff() {
        // G-3 (maintainer decision 2026-09-08): MERGE collisions are import-wins, so the
        // preview MUST show which local mappings the import will overwrite BEFORE apply.
        // The preview dialog renders computeShortSwipeDiff(plan.currentShortSwipeRawJson,
        // plan.shortSwipeImportRawJson) — a colliding key+direction id must classify as a
        // CHANGED row, never pass silently.
        val current = """{"version":2,"mappings":
            {"a":{"NE":{"displayText":"@","actionType":"TEXT","actionValue":"@"}}}}"""
        val backup = """{"preferences":{}, "short_swipe_customizations":
            {"version":2,"mappings":{
                "a":{"NE":{"displayText":"%","actionType":"TEXT","actionValue":"%"}},
                "b":{"SW":{"displayText":"y","actionType":"TEXT","actionValue":"y"}}}}}"""

        val plan = SettingsImportPlanBuilder.fromJson(
            backup, emptyMap(), screen, currentShortSwipeRawJson = current)

        val diff = computeShortSwipeDiff(plan.currentShortSwipeRawJson, plan.shortSwipeImportRawJson)!!
        assertThat(diff.changed).containsExactly("a:NE")   // the collision the import wins
        assertThat(diff.added).containsExactly("b:SW")     // non-colliding file entry
        assertThat(diff.removed).containsExactly()          // nothing local disappears in MERGE
        // The dialog's visibility gate is `!diff.isEmpty` — a collision alone must keep
        // the diff summary rendered.
        assertThat(diff.isEmpty).isFalse()
    }

    @Test
    fun collidingFlatLegacyShortSwipeSection_stillClassifiesInThePreviewDiff() {
        // G-2 x G-3 interplay: a legacy FLAT section is normalized to the wrapped shape
        // before it lands in the plan, so the preview diff can classify its collisions
        // too — a flat backup must not dodge the collision surfacing.
        val current = """{"version":2,"mappings":
            {"q":{"N":{"displayText":"old","actionType":"TEXT","actionValue":"old"}}}}"""
        val backup = """{"preferences":{}, "short_swipe_customizations":
            {"q":{"N":{"displayText":"new","actionType":"TEXT","actionValue":"new"}}}}"""

        val plan = SettingsImportPlanBuilder.fromJson(
            backup, emptyMap(), screen, currentShortSwipeRawJson = current)

        val diff = computeShortSwipeDiff(plan.currentShortSwipeRawJson, plan.shortSwipeImportRawJson)!!
        assertThat(diff.changed).containsExactly("q:N")
        assertThat(diff.unchanged).isEqualTo(0)
    }

    @Test
    fun perRuleCategoryCoverage_intRangeFloatRangeStringAllowlist() {
        // One key per category:
        //   - keyboard_height (Int range 10..100 — out at 99999)
        //   - prediction_context_boost (Float range 0.5..5.0 — out at 99.0)
        //   - theme (String — empty rejected by isNotEmpty())
        val json = """{
            "preferences": {
                "keyboard_height": 99999,
                "prediction_context_boost": 99.0,
                "theme": ""
            }
        }""".trimIndent()
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)

        val rejectedKeys = plan.parseSkippedKeys.map { it.key }.toSet()
        assertThat(rejectedKeys).containsAtLeast(
            "keyboard_height", "prediction_context_boost", "theme"
        )
    }

    // ─────────────────────────────────────────────────────────────────────
    // Default-aware diff (added 2026-05-14 to fix fresh-install over-report
    // of changes). The user's complaint: importing a 150-key backup into a
    // fresh install showed 150 "changes" — but a row whose proposed value
    // equals the effective default is NOT a change the user can perceive.
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun freshInstall_proposedEqualsDefault_isNotEmittedAsChange() {
        // gif_enabled defaults to false. The import file also has false. On a
        // fresh install (current snapshot empty), the user sees NO change.
        val json = """{"preferences":{"gif_enabled":false}}"""
        val defaults = mapOf<String, PrefValue>("gif_enabled" to PrefValue.Bool(false))

        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = defaults,
        )

        assertThat(plan.changes).isEmpty()
    }

    @Test
    fun freshInstall_proposedDiffersFromDefault_showsDefaultAsCurrent() {
        // gif_enabled defaults to false; import wants true. User WILL see a
        // change: from default false → true. The `current` field is the
        // effective default (Bool(false)) so the preview row is meaningful,
        // not the inert `Unset` sentinel.
        val json = """{"preferences":{"gif_enabled":true}}"""
        val defaults = mapOf<String, PrefValue>("gif_enabled" to PrefValue.Bool(false))

        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = defaults,
        )

        assertThat(plan.changes).hasSize(1)
        val c = plan.changes.single()
        assertThat(c.key).isEqualTo("gif_enabled")
        assertThat(c.current).isEqualTo(PrefValue.Bool(false))   // not Unset
        assertThat(c.proposed).isEqualTo(PrefValue.Bool(true))
        assertThat(c.type).isEqualTo(ChangeType.ADDED)
    }

    @Test
    fun freshInstall_unknownKey_fallsBackToUnsetSentinel() {
        // For keys not in the defaults map (e.g. future prefs we don't yet
        // track), behavior is unchanged: ADDED row with current=Unset. This
        // preserves backward compatibility for the import side.
        val json = """{"preferences":{"future_key":"x"}}"""

        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = emptyMap(),
        )

        assertThat(plan.changes).hasSize(1)
        val c = plan.changes.single()
        assertThat(c.current).isEqualTo(PrefValue.Unset)
        assertThat(c.proposed).isEqualTo(PrefValue.Str("x"))
        assertThat(c.type).isEqualTo(ChangeType.ADDED)
    }

    @Test
    fun currentSet_diffsAgainstCurrentNotDefault() {
        // When prefs already have a non-default value, the diff is between
        // current and proposed — the default is irrelevant. This guards
        // against any regression where the defaults map shadows real user
        // values.
        val json = """{"preferences":{"gif_enabled":false}}"""
        val current = mapOf<String, Any?>("gif_enabled" to true)
        val defaults = mapOf<String, PrefValue>("gif_enabled" to PrefValue.Bool(false))

        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = current,
            screen = screen,
            defaultSnapshot = defaults,
        )

        assertThat(plan.changes).hasSize(1)
        val c = plan.changes.single()
        assertThat(c.current).isEqualTo(PrefValue.Bool(true))
        assertThat(c.proposed).isEqualTo(PrefValue.Bool(false))
        assertThat(c.type).isEqualTo(ChangeType.MODIFIED)
    }

    @Test
    fun bulkFreshInstall_onlyNonDefaultRowsEmitted() {
        // Simulates the user's actual scenario: import 5 keys into a fresh
        // install, 3 of which equal defaults. Only 2 changes should be
        // surfaced — the over-report this fix targets.
        val json = """{"preferences":{
            "gif_enabled":false,
            "swipe_typing_enabled":true,
            "autocorrect_enabled":true,
            "keyboard_opacity":75,
            "swipe_trail_width":12.0
        }}""".trimIndent()
        val defaults = mapOf<String, PrefValue>(
            "gif_enabled" to PrefValue.Bool(false),
            "swipe_typing_enabled" to PrefValue.Bool(true),
            "autocorrect_enabled" to PrefValue.Bool(true),
            "keyboard_opacity" to PrefValue.IntV(100),
            "swipe_trail_width" to PrefValue.FloatV(8.0f),
        )

        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = defaults,
        )

        // Three rows (gif_enabled, swipe_typing_enabled, autocorrect_enabled)
        // equal defaults → skipped. Two rows (keyboard_opacity, swipe_trail_width)
        // differ from defaults → emitted with default-as-current.
        assertThat(plan.changes.map { it.key }.toSet())
            .containsExactly("keyboard_opacity", "swipe_trail_width")
        val byKey = plan.changes.associateBy { it.key }
        assertThat(byKey["keyboard_opacity"]!!.current).isEqualTo(PrefValue.IntV(100))
        assertThat(byKey["swipe_trail_width"]!!.current).isEqualTo(PrefValue.FloatV(8.0f))
    }

    @Test
    fun deprecatedNeuralKeys_filteredFromThePreview() {
        // Neural-engine removal (2026-08-18). A v1.5.x backup still carries ~20 `neural_*`
        // keys plus the per-language prefix-boost variants. Nothing reads them now, so
        // surfacing them would be pure preview noise AND would write dead keys into prefs.
        // The per-language forms need PREFIX matching — DEPRECATED_KEYS is exact-match — so
        // they are the case most likely to regress; pin both forms plus a live control key
        // that must still come through.
        //
        // `finger_occlusion_offset` is deliberately in this payload as a SECOND live control.
        // It was deprecated by the 2026-08-18 sweep on the assumption that it was
        // engine-specific, and un-deprecated on 2026-08-19 once the audit established it shifts
        // RAW touch Y before any decoder — a property of the finger and the screen. It must now
        // come THROUGH the filter, so a v1.5.x user's calibrated value survives the upgrade
        // instead of being silently dropped. This assertion is what would catch it being
        // re-deprecated by name-matching in some future sweep.
        val json = """{"preferences":{
            "neural_temperature": 1.5,
            "neural_beam_width": 12,
            "neural_prefix_boost_multiplier_es": 2.5,
            "neural_prefix_boost_max_de": 7.0,
            "swipe_beam_autocorrect_enabled": false,
            "finger_occlusion_offset": 12,
            "keyboard_opacity": 55
        }}""".trimIndent()
        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )
        assertThat(plan.changes.map { it.key })
            .containsExactly("keyboard_opacity", "finger_occlusion_offset")
    }

    @Test
    fun theTestBuildsAnimatedScenesKey_isFilteredFromThePreview() {
        // Restore campaign 2026-11-24: the Pixel's export after the maintainer's 2.0 test-build
        // backups were restored held `look_aurora_motion`, which nothing reads: the public dev
        // build dev-c091598 wrote it and the next renamed it `look_backdrop_motion` (2026-11-10)
        // without a migration. An unknown key imports as an ADDED row, so it needs a tombstone;
        // the renamed key stays live. (Keys only pre-1.0.0 builds wrote get none: maintainer.)
        val json = """{"preferences":{
            "look_aurora_motion": true,
            "look_backdrop_motion": false
        }}""".trimIndent()
        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )
        assertThat(plan.changes.map { it.key }).containsExactly("look_backdrop_motion")
        assertThat(plan.parseSkippedKeys.filter { it.kind == SkipKind.DEPRECATED }.map { it.key })
            .containsExactly("look_aurora_motion")
    }

    @Test
    fun deprecatedPrefixMatchDoesNotSwallowLiveKeys() {
        // The prefix rule must not become a `startsWith("neural")` catch-all that also eats
        // an unrelated future key. Only the two documented per-language bases match.
        assertThat(SettingsValidation.isDeprecatedPreference("neural_prefix_boost_max_de")).isTrue()
        assertThat(SettingsValidation.isDeprecatedPreference("neural_prefix_boost_multiplier_es"))
            .isTrue()
        assertThat(SettingsValidation.isDeprecatedPreference("keyboard_opacity")).isFalse()
        assertThat(SettingsValidation.isDeprecatedPreference("swipe_engine_mode")).isFalse()
        assertThat(SettingsValidation.isDeprecatedPreference("ctc_beam_width")).isFalse()
        // Un-deprecated 2026-08-19: it shifts RAW touch Y before any decoder runs, so it is an
        // input-path setting, not an engine one. Pinned by name because the 2026-08-18 sweep
        // classified it by filename (it lived in NeuralLayoutHelper) rather than by what it did.
        assertThat(SettingsValidation.isDeprecatedPreference("finger_occlusion_offset")).isFalse()
    }

    @Test
    fun customWords_routedToDictionaryPreview_notSettingsPreview() {
        // `custom_words_fr` and `disabled_words_en` are per-language dictionary
        // entries handled by DictImportPlan. They appearing in the SETTINGS
        // preview as "(unset) → {huge JSON blob}" is a leak. Until 2026-11-24 the
        // filter sent them to parseSkippedKeys; they now travel to the dictionary
        // applier as legacyDictionaryJson (a 1.x settings file carries the dictionary).
        val json = """{"preferences":{
            "custom_words_fr": "{\"oui\":100}",
            "disabled_words_en": "[\"nope\"]",
            "keyboard_opacity": 55
        }}""".trimIndent()
        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )
        // Only keyboard_opacity in changes; dictionary keys go to the dictionary section.
        assertThat(plan.changes.map { it.key }).containsExactly("keyboard_opacity")
        val skippedKeys = plan.parseSkippedKeys.map { it.key }.toSet()
        assertThat(skippedKeys).containsNoneOf("custom_words_fr", "disabled_words_en")
        val dict = JsonParser.parseString(plan.legacyDictionaryJson!!).asJsonObject
        assertThat(dict.getAsJsonObject("custom_words_by_language").getAsJsonObject("fr").has("oui")).isTrue()
        assertThat(dict.getAsJsonObject("disabled_words_by_language").getAsJsonArray("en").map { it.asString })
            .containsExactly("nope")
    }

    @Test
    fun stringlyNumericKey_typeFlipDoesNotSurfaceAsChange() {
        // `clipboard_history_limit` is read via `safeGetString(…).toIntOrNull()`
        // but written via both `putString` (legacy slider) AND `putInt`
        // (Config setter). A backup made via the Int path stores `50`;
        // canonicalization normalizes both sides to Str("50") so the diff
        // sees no change.
        val json = """{"preferences":{"clipboard_history_limit": 50}}"""
        val current = mapOf<String, Any?>("clipboard_history_limit" to "50")  // String stored

        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = current,
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )

        // Same conceptual value, different types → suppressed.
        assertThat(plan.changes).isEmpty()
    }

    @Test
    fun stringlyNumericKey_realValueChangeStillSurfaces() {
        // Same key but proposed value is genuinely different from current.
        // Verify canonicalization didn't break the real-change path.
        val json = """{"preferences":{"clipboard_history_limit": 0}}"""
        val current = mapOf<String, Any?>("clipboard_history_limit" to "50")

        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = current,
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )

        assertThat(plan.changes).hasSize(1)
        val c = plan.changes.single()
        // Both sides canonicalized to Str.
        assertThat(c.current).isEqualTo(PrefValue.Str("50"))
        assertThat(c.proposed).isEqualTo(PrefValue.Str("0"))
        assertThat(c.type).isEqualTo(ChangeType.MODIFIED)
    }

    /**
     * `circle_sensitivity` was removed on 2026-12-10 (robustness audit S4: its slider changed
     * nothing). A backup that carries it imports cleanly and drops the key as deprecated.
     */
    @Test
    fun circleSensitivity_removed_isDroppedAsDeprecated() {
        val json = """{"preferences":{"circle_sensitivity": "3"}}"""
        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )
        assertThat(plan.changes.map { it.key }).doesNotContain("circle_sensitivity")
        assertThat(plan.parseSkippedKeys.single { it.key == "circle_sensitivity" }.kind).isEqualTo(SkipKind.DEPRECATED)
    }

    @Test
    fun clipboardHistoryLimit_stringValue_acceptedNotRejected() {
        // Same bug class as circle_sensitivity — `Defaults.CLIPBOARD_HISTORY_LIMIT = "50"`
        // is a String pref but `isIntKey()` wrongly listed it. A backup
        // with the value as String "100" would be dropped.
        val json = """{"preferences":{"clipboard_history_limit": "100"}}"""
        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )

        assertThat(plan.parseSkippedKeys.map { it.key })
            .doesNotContain("clipboard_history_limit")
        // Should appear in changes (Str("100") differs from default "50").
        assertThat(plan.changes.map { it.key }).contains("clipboard_history_limit")
    }

    // ── G5 ctc engine settings round-trip (CTC integration audit, missing-test 3) ─────

    @Test
    fun ctcEngineSettings_modeAndBeamWidth_surviveTheImportPlan() {
        // A backup that switches the engine mode to ctc and carries a non-default
        // beam width must surface BOTH as applyable changes.
        val json = """{"preferences":{"swipe_engine_mode":"ctc","ctc_beam_width":180}}"""
        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = mapOf("swipe_engine_mode" to "neural"),
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )

        val mode = plan.changes.single { it.key == "swipe_engine_mode" }
        assertThat(mode.type).isEqualTo(ChangeType.MODIFIED)
        assertThat(mode.current).isEqualTo(PrefValue.Str("neural"))
        assertThat(mode.proposed).isEqualTo(PrefValue.Str("ctc"))

        val beam = plan.changes.single { it.key == "ctc_beam_width" }
        assertThat(beam.type).isEqualTo(ChangeType.ADDED)
        // Effective current renders as the compile-time default (100), not Unset.
        assertThat(beam.current).isEqualTo(PrefValue.IntV(100))
        assertThat(beam.proposed).isEqualTo(PrefValue.IntV(180))
        assertThat(plan.parseSkippedKeys).isEmpty()
    }

    @Test
    fun ctcMode_uppercaseImport_canonicalizedToLowercase() {
        // Audit L1: an uppercase "CTC" from a hand-edited/foreign backup must apply in
        // the canonical lowercase form every reader (router, dropdown) expects.
        val json = """{"preferences":{"swipe_engine_mode":"CTC"}}"""
        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = mapOf("swipe_engine_mode" to "neural"),
            screen = screen,
        )

        val mode = plan.changes.single { it.key == "swipe_engine_mode" }
        assertThat(mode.proposed).isEqualTo(PrefValue.Str("ctc"))
    }

    @Test
    fun ctcMode_uppercaseImportMatchingStoredLowercase_isNoChange() {
        // Case-only difference must not surface as a change row (L1: both sides
        // canonicalize before the diff).
        val json = """{"preferences":{"swipe_engine_mode":"CTC"}}"""
        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = mapOf("swipe_engine_mode" to "ctc"),
            screen = screen,
        )

        assertThat(plan.changes).isEmpty()
    }

    @Test
    fun emptyDefaults_behavesAsBeforeFix() {
        // Backward-compat sanity: empty defaults map = pre-fix behavior.
        val json = """{"preferences":{"new_key":"hello"}}"""
        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = emptyMap(),
        )

        assertThat(plan.changes).hasSize(1)
        assertThat(plan.changes.single().current).isEqualTo(PrefValue.Unset)
        assertThat(plan.changes.single().type).isEqualTo(ChangeType.ADDED)
    }

    // ─────────────────────────────────────────────────────────────────────
    // ARC-093: legacy FRACTIONAL literals for int-typed preferences.
    //
    // v1.5.x wrote `finger_occlusion_offset` through a float slider, so every
    // backup from that era carries `12.5` / `40.0` where the current app reads
    // `safeGetInt`. Before the fix `parsePrefValue` dispatched such a literal
    // by JSON SHAPE — a fractional literal became `FloatV`, which
    // `validateFloat` waves through (`else -> true`), so the int guard
    // (`-25..25`) never saw the value and the wrong SharedPreferences TYPE was
    // written. `Config.safeGetInt` then papered over it by catching the
    // ClassCastException, truncating and clamping at READ time — invisible in
    // the preview and lossy (12.5 → 12).
    //
    // The fix treats a fractional literal for a key whose declared default is
    // `IntV` as a legacy-format migration: round, clamp into the key's own
    // validated range, emit a normal preview row. Same shape as
    // `applyLegacyMigration`'s dp→% conversion, which likewise rewrites the
    // value at build time and shows the converted number.
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun legacyFractionalIntPref_isCoercedToARoundedIntNotAFloat() {
        // A calibrated v1.5.x value: roundToInt() → 8 (half-up), NOT the 7 that Config's
        // read-time truncation produced. (This test used 12.5 until 2026-11-24, which is the
        // old neural DEFAULT rather than a calibration — see the next test.)
        val json = """{"preferences":{"finger_occlusion_offset":7.5}}"""
        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )

        assertThat(plan.parseSkippedKeys.map { it.key })
            .doesNotContain("finger_occlusion_offset")
        val change = plan.changes.single { it.key == "finger_occlusion_offset" }
        assertThat(change.proposed).isEqualTo(PrefValue.IntV(8))
        // Effective current renders as the compile-time default (0), not Unset.
        assertThat(change.current).isEqualTo(PrefValue.IntV(0))
        assertThat(change.type).isEqualTo(ChangeType.ADDED)
    }

    @Test
    fun legacyNeuralOcclusionDefault_becomesTodaysDefaultNotThirteen() {
        // 1.x exported every effective value, so a 1.4/1.5 backup carries 12.5 even when the
        // slider was never touched: 12.5 was the neural engine's default, never measured (see
        // Config's finger_occlusion_offset note). 2.0's default is 0 because CTC was trained on
        // uncorrected touches, and an in-place upgrade from 1.5 reads 0. Restoring such a backup
        // set 13 instead (Pixel and Note10+, 2026-11-24), so the old default maps to today's.
        val json = """{"preferences":{"finger_occlusion_offset":12.5}}"""
        val fresh = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )
        assertThat(fresh.changes.map { it.key }).doesNotContain("finger_occlusion_offset")
        assertThat(fresh.parseSkippedKeys.map { it.key }).doesNotContain("finger_occlusion_offset")

        // A phone tuned since then is set back to the default the backup meant.
        val tuned = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = mapOf("finger_occlusion_offset" to 6),
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )
        assertThat(tuned.changes.single { it.key == "finger_occlusion_offset" }.proposed)
            .isEqualTo(PrefValue.IntV(0))
    }

    private fun extraKeyPlan(appVersion: String, prefs: String) = SettingsImportPlanBuilder.fromJson(
        """{"metadata":{"app_version":"$appVersion"},"preferences":{$prefs}}""",
        currentSnapshot = emptyMap(), screen = screen, defaultSnapshot = SETTINGS_DEFAULTS,
    )

    /** 1.x stored false for the space-bar layout gestures and ignored it; 2.0 would hide them. */
    @Test
    fun a1xBackupDoesNotSwitchOffTheSpaceBarLayoutSwitches() {
        val prefs = """"extra_key_switch_forward":false,"extra_key_switch_backward":false,"extra_key_tab":true"""
        val old = extraKeyPlan("1.5.0", prefs)
        assertThat(old.changes.map { it.key }).containsExactly("extra_key_tab")
        // In a 2.0 backup the same value is the user's choice.
        val new = extraKeyPlan("2.0.0", prefs)
        assertThat(new.changes.map { it.key })
            .containsAtLeast("extra_key_switch_forward", "extra_key_switch_backward")
    }

    /** The Greek/Math tick was listed as never read, so a backup lost it. */
    @Test
    fun theGreekMathTickTravelsInABackup() {
        val plan = extraKeyPlan("2.0.0", """"extra_key_switch_greekmath":true""")
        assertThat(plan.changes.single().proposed).isEqualTo(PrefValue.Bool(true))
        assertThat(SettingsValidation.isDeprecatedPreference("extra_key_switch_greekmath")).isFalse()
    }

    @Test
    fun legacySettingsFileWords_areNotSkippedAsASeparateImport() {
        // 1.x settings exports carried the dictionary (`custom_words_<lang>` as a JSON string,
        // `disabled_words_<lang>` as a list). 2.0 skipped them as "restored by the dictionary
        // import", but that is a different file: restoring only a 1.2.9 settings file left 8 of
        // the maintainer's 141 custom words (Note10+, 2026-11-24).
        val json = """{"preferences":{"custom_words_en":"{\"Bostonian\":100}",""" +
            """"disabled_words_en":["teh"]}}"""
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)
        assertThat(plan.parseSkippedKeys.map { it.key })
            .containsNoneOf("custom_words_en", "disabled_words_en")
    }

    @Test
    fun legacySettingsFileWords_travelAsTheDictionaryFilesSections() {
        // Every shape the keys have had: custom words as a JSON string (1.x) or an object,
        // disabled words as a list or a JSON-string list, swipe priorities (2.0 dev exports
        // before 2026-11-15) as a JSON string.
        val json = """{"preferences":{
            "custom_words_en":"{\"Bostonian\":100,\"zazen\":120}",
            "custom_words_fr":{"pamplemousse":100},
            "disabled_words_en":["teh","wich"],
            "disabled_words_it":"[\"ciaoo\"]",
            "swipe_priority_en":"{\"zazen\":2}"
        }}"""
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)

        val dict = JsonParser.parseString(plan.legacyDictionaryJson!!).asJsonObject
        val custom = dict.getAsJsonObject("custom_words_by_language")
        assertThat(custom.getAsJsonObject("en")["Bostonian"].asInt).isEqualTo(100)
        assertThat(custom.getAsJsonObject("en")["zazen"].asInt).isEqualTo(120)
        assertThat(custom.getAsJsonObject("fr")["pamplemousse"].asInt).isEqualTo(100)
        val disabled = dict.getAsJsonObject("disabled_words_by_language")
        assertThat(disabled.getAsJsonArray("en").map { it.asString }).containsExactly("teh", "wich")
        assertThat(disabled.getAsJsonArray("it").map { it.asString }).containsExactly("ciaoo")
        val priorities = dict.getAsJsonObject(tribixbite.cleverkeys.SwipePriority.BACKUP_SECTION)
        assertThat(priorities.getAsJsonObject("en")["zazen"].asInt).isEqualTo(2)

        // The dictionary planner reads it like a dictionary file.
        val dictPlan = DictImportPlanBuilder.fromJson(plan.legacyDictionaryJson!!, emptyMap(), emptyMap())
        assertThat(dictPlan.mergedCustomWordsByLang["en"]!!.keys).containsExactly("Bostonian", "zazen")
        assertThat(dictPlan.mergedDisabledWordsByLang["it"]).containsExactly("ciaoo")
    }

    @Test
    fun aSettingsFileWithOnlyWords_isNotNothingToImport() {
        val json = """{"preferences":{"custom_words_en":"{\"Bostonian\":100}"}}"""
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)
        assertThat(plan.changes).isEmpty()
        assertThat(plan.hasNothingToImport).isFalse()
    }

    @Test
    fun aSettingsFileWithoutWords_hasNoDictionarySection() {
        val plan = SettingsImportPlanBuilder.fromJson("""{"preferences":{"vibrate_custom":true}}""", emptyMap(), screen)
        assertThat(plan.legacyDictionaryJson).isNull()
    }

    @Test
    fun anUnreadableLegacyWordsValue_isStillSkippedNotGuessed() {
        val json = """{"preferences":{"custom_words_en":"not json","disabled_words_en":42}}"""
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)
        assertThat(plan.legacyDictionaryJson).isNull()
        assertThat(plan.parseSkippedKeys.map { it.key }).containsExactly("custom_words_en", "disabled_words_en")
    }

    @Test
    fun legacyFractionalIntPref_negativeValueRoundsHalfUp() {
        // Kotlin's roundToInt is half-UP (toward +∞), so -12.5 → -12. Pinned
        // because the offset is SIGNED and a half-away-from-zero implementation
        // would silently shift every negative calibration by one percent.
        val json = """{"preferences":{"finger_occlusion_offset":-12.5}}"""
        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )

        val change = plan.changes.single { it.key == "finger_occlusion_offset" }
        assertThat(change.proposed).isEqualTo(PrefValue.IntV(-12))
    }

    @Test
    fun legacyFractionalIntPref_outOfRange_isClampedByTheKeysIntGuard() {
        // 40.0 previously slipped past `validateFloat` and landed in prefs as a
        // float, leaving Config's read-time coerceIn(-25, 25) as the only guard.
        // Now the int guard applies at BUILD time and the preview shows the
        // value that will actually be written.
        val json = """{"preferences":{"finger_occlusion_offset":40.0}}"""
        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )

        assertThat(plan.parseSkippedKeys.map { it.key })
            .doesNotContain("finger_occlusion_offset")
        val change = plan.changes.single { it.key == "finger_occlusion_offset" }
        assertThat(change.proposed).isEqualTo(PrefValue.IntV(25))
    }

    @Test
    fun integerLiteralOutOfRange_isStillRejectedNotClamped() {
        // The clamp is confined to the LEGACY FRACTIONAL path. A well-formed
        // integer literal out of range is a corrupt/hand-edited value, and keeps
        // its existing visible rejection — clamping it would be a new silent
        // value rewrite.
        val json = """{"preferences":{"finger_occlusion_offset":40}}"""
        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )

        assertThat(plan.changes.map { it.key }).doesNotContain("finger_occlusion_offset")
        val skipped = plan.parseSkippedKeys.single { it.key == "finger_occlusion_offset" }
        assertThat(skipped.reason).isEqualTo("out of range, got 40")
        assertThat(skipped.kind).isEqualTo(SkipKind.INVALID_VALUE)
    }

    @Test
    fun legacyFractionalIntPref_ruleIsGeneralNotOneKey() {
        // The rule keys off the DECLARED type in SETTINGS_DEFAULTS, so every
        // getInt-read pref is protected, not just the one ARC-093 reported.
        val json = """{"preferences":{"keyboard_height":33.4,"ctc_beam_width":180.6}}"""
        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )

        val byKey = plan.changes.associateBy { it.key }
        assertThat(byKey["keyboard_height"]!!.proposed).isEqualTo(PrefValue.IntV(33))
        assertThat(byKey["ctc_beam_width"]!!.proposed).isEqualTo(PrefValue.IntV(181))
    }

    @Test
    fun floatTypedPref_fractionalLiteral_isUnaffectedByTheIntCoercion() {
        // Guard against over-reach: `isFloatPreference` is consulted FIRST, so a
        // genuinely float-typed pref keeps its fractional value.
        val json = """{"preferences":{"character_size":1.25}}"""
        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )

        val change = plan.changes.single { it.key == "character_size" }
        assertThat(change.proposed).isEqualTo(PrefValue.FloatV(1.25f))
    }

    @Test
    fun unknownFractionalKey_stillFallsBackToJsonShape() {
        // No declared default → no type discipline to enforce → version-tolerant
        // shape dispatch, exactly as before.
        val json = """{"preferences":{"totally_unknown_key":3.14}}"""
        val plan = SettingsImportPlanBuilder.fromJson(
            json,
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )

        val change = plan.changes.single { it.key == "totally_unknown_key" }
        assertThat(change.proposed).isEqualTo(PrefValue.FloatV(3.14f))
    }

    @Test
    fun intRangeTable_matchesTheValidatorItBacks() {
        // The range table replaced an inline `when` block inside `validateInt`.
        // Spot-check that the extraction is faithful for the boundaries the
        // rest of this suite does NOT already cover, so a transcription slip
        // cannot pass silently.
        assertThat(SettingsValidation.intRangeFor("finger_occlusion_offset")).isEqualTo(-25..25)
        assertThat(SettingsValidation.intRangeFor("ctc_beam_width")).isEqualTo(10..300)
        assertThat(SettingsValidation.intRangeFor("longpress_timeout")).isEqualTo(50..2000)
        // All four heights share the sliders' range since 2026-10-20 (audit M1; was 20..65 / 10..100).
        assertThat(SettingsValidation.intRangeFor("keyboard_height_landscape")).isEqualTo(tribixbite.cleverkeys.SettingsRanges.KEYBOARD_HEIGHT)
        assertThat(SettingsValidation.intRangeFor("keyboard_height_unfolded")).isEqualTo(tribixbite.cleverkeys.SettingsRanges.KEYBOARD_HEIGHT)
        assertThat(SettingsValidation.intRangeFor("margin_left_portrait")).isEqualTo(0..45)
        assertThat(SettingsValidation.intRangeFor("horizontal_margin_portrait")).isEqualTo(0..200)
        assertThat(SettingsValidation.intRangeFor("autocorrect_confidence_min_frequency"))
            .isEqualTo(100..2000)
        // Unknown key → no range → version-tolerant accept in validateInt.
        assertThat(SettingsValidation.intRangeFor("totally_unknown_key")).isNull()
    }

    @Test
    fun absentLanguageSlots_importingLiveDefaults_areNotPreviewedAsAdditions() {
        val plan = SettingsImportPlanBuilder.fromJson(
            """{"preferences":{
                "pref_primary_language_alt":"es",
                "pref_secondary_language":"none",
                "pref_secondary_language_alt":"none"
            }}""".trimIndent(),
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )

        assertThat(plan.changes).isEmpty()
    }

    @Test
    fun absentSecondaryLanguage_importingDifferentValue_showsEffectiveCurrentDefault() {
        val plan = SettingsImportPlanBuilder.fromJson(
            """{"preferences":{"pref_secondary_language":"fr"}}""",
            currentSnapshot = emptyMap(),
            screen = screen,
            defaultSnapshot = SETTINGS_DEFAULTS,
        )

        val change = plan.changes.single()
        assertThat(change.current).isEqualTo(PrefValue.Str("none"))
        assertThat(change.proposed).isEqualTo(PrefValue.Str("fr"))
        assertThat(change.type).isEqualTo(ChangeType.ADDED)
    }

    // ── 1.x settings-file dictionary words are a previewed plan (review 2026-11-25 S9) ──────

    private val legacyWords = """{"preferences":{
        "custom_words_en":"{\"Bostonian\":100,\"zazen\":120}",
        "swipe_priority_en":"{\"zazen\":2}"
    }}"""

    @Test
    fun legacyWords_arePreviewedAsADictionaryPlanOfTheNewWordsOnly() {
        val plan = SettingsImportPlanBuilder.fromJson(
            legacyWords, emptyMap(), screen,
            currentCustomWordsByLang = mapOf("en" to mapOf("Bostonian" to 100)),
        )
        val dict = plan.legacyDictionary!!
        assertThat(dict.perLanguage["en"]!!.newCustomWords.keys).containsExactly("zazen")
        assertThat(dict.newSwipePriorityCount).isEqualTo(1)
        assertThat(plan.hasNothingToImport).isFalse()
    }

    @Test
    fun legacyWordsAndPrioritiesAllOnThePhone_offerNothing() {
        val plan = SettingsImportPlanBuilder.fromJson(
            legacyWords, emptyMap(), screen,
            currentCustomWordsByLang = mapOf("en" to mapOf("Bostonian" to 100, "zazen" to 120)),
            currentSwipePrioritiesByLang = mapOf("en" to mapOf("zazen" to tribixbite.cleverkeys.SwipePriority.HIGH)),
        )
        assertThat(plan.legacyDictionary).isNull()
        assertThat(plan.hasNothingToImport).isTrue()
    }

    @Test
    fun aPriorityOnlyLegacyChange_isStillOffered() {
        val plan = SettingsImportPlanBuilder.fromJson(
            legacyWords, emptyMap(), screen,
            currentCustomWordsByLang = mapOf("en" to mapOf("Bostonian" to 100, "zazen" to 120)),
        )
        val dict = plan.legacyDictionary!!
        assertThat(dict.perLanguage).isEmpty()
        assertThat(dict.newSwipePriorityCount).isEqualTo(1)
        assertThat(plan.hasNothingToImport).isFalse()
    }

    /** Over the per-language cap: listed as skipped in the preview, not a silent apply failure. */
    @Test
    fun anOverCapLegacyLanguage_isASkippedKeyNotAnApplyFailure() {
        val words = (0..DictImportPlanBuilder.MAX_WORDS_PER_LANGUAGE).joinToString(",") { "\"w$it\":1" }
        val json = """{"preferences":{"custom_words_en":{$words},"custom_words_fr":{"pamplemousse":100}}}"""
        val plan = SettingsImportPlanBuilder.fromJson(json, emptyMap(), screen)

        val skipped = plan.parseSkippedKeys.single { it.key == "custom_words_en" }
        assertThat(skipped.kind).isEqualTo(SkipKind.INVALID_VALUE)
        assertThat(plan.legacyDictionary!!.perLanguage.keys).containsExactly("fr")
    }

    // ── Structure of the JSON-list settings ──────────────────────────────────

    private fun planFor(key: String, rawValue: String, current: Map<String, Any?> = emptyMap()) =
        SettingsImportPlanBuilder.fromJson("""{"preferences":{"$key":$rawValue,"i":42}}""", current, screen)

    /**
     * `layouts` and `custom_extra_keys` were imported whatever they held; an element of the wrong
     * type then threw in the keyboard and in Settings on every start, so nothing in the app could
     * undo it. They are visible skipped rows now, and the rest of the file still imports.
     */
    @Test
    fun aMalformedLayoutOrExtraKeyListIsSkippedAndTheRestImports() {
        val malformed = listOf(
            "layouts" to "[123]", "layouts" to "[null]", "layouts" to "[true]", "layouts" to "[[]]",
            "layouts" to "[]", "layouts" to "[\"\"]", "layouts" to """{"not":"a list"}""",
            "layouts" to """["latn_qwerty_us",123]""",
            "layouts" to """[{"kind":7}]""", "layouts" to """[{"kind":"custom"}]""",
            "layouts" to """[{"kind":"custom","xml":null}]""", "layouts" to """[{"kind":"named","name":{}}]""",
            "layouts" to "\"[123]\"", "layouts" to "\"{not-json\"", "layouts" to "\"\"", "layouts" to "5",
            "custom_extra_keys" to "[123]", "custom_extra_keys" to "[null]", "custom_extra_keys" to "[{}]",
            "custom_extra_keys" to "\"{not-json\"", "custom_extra_keys" to "{}",
            "extra_keys" to "\"{not-json\"",
        )
        for ((key, raw) in malformed) {
            val plan = planFor(key, raw)
            assertWithMessage("$key=$raw").that(plan.changes.map { it.key }).containsExactly("i")
            val skip = plan.parseSkippedKeys.single { it.key == key }
            assertWithMessage("$key=$raw").that(skip.kind).isAnyOf(SkipKind.INVALID_VALUE, SkipKind.UNREADABLE)
        }
    }

    /** Every form the app has written, native or as a JSON string (old exports), still imports. */
    @Test
    fun everyLayoutAndExtraKeyFormTheAppWritesStillImports() {
        val valid = listOf(
            "layouts" to """["latn_qwerty_us","system"]""",
            "layouts" to """[{"kind":"system"}]""",
            "layouts" to """[{"kind":"custom","xml":"<keyboard/>","origin":"latn_qwerty_us"}]""",
            "layouts" to """[{"kind":"named","name":"latn_qwerty_us","language":7,"theme":{},"key_geometry":3}]""",
            // No kind: the reader falls back to the System layout, so nothing breaks.
            "layouts" to """[{"name":"latn_qwerty_us"}]""",
            // The reader shows a kind of a newer version as the System layout.
            "layouts" to """[{"kind":"some_future_kind"}]""",
            "layouts" to "\"[\\\"latn_qwerty_us\\\"]\"",
            "custom_extra_keys" to """["ctrl","é"]""", "custom_extra_keys" to "[]",
            "custom_extra_keys" to "\"[\\\"ctrl\\\"]\"",
            "extra_keys" to "{}", "extra_keys" to "[]",
        )
        for ((key, raw) in valid) {
            assertWithMessage("$key=$raw").that(planFor(key, raw).changes.map { it.key }).containsExactly(key, "i")
        }
    }

    /** A device whose stored list is already damaged must be able to import a good one over it. */
    @Test
    fun aDamagedStoredListDoesNotStopAnImportThatReplacesIt() {
        val plan = planFor("layouts", """["latn_qwerty_us"]""", current = mapOf("layouts" to "{not-json"))
        val change = plan.changes.single { it.key == "layouts" }
        assertThat(change.current).isEqualTo(PrefValue.JsonBlob("{not-json"))
        assertThat(change.type).isEqualTo(ChangeType.MODIFIED)
    }

    /** Pre-tag audit 2026-12-27, 3.8: an update from 1.x seeds both; a restored 1.x backup did not. */
    @Test
    fun a1xBackupSeedsWhatAnUpdateFrom1xSeeds() {
        fun proposed(version: String, prefs: String) = extraKeyPlan(version, prefs).changes.associate { it.key to it.proposed }
        val old = proposed("1.5.0", """"key_opacity":35,"context_aware_predictions_enabled":true,"personalized_learning_enabled":false""")
        assertThat(old["key_border_opacity"]).isEqualTo(PrefValue.IntV(35))
        assertThat(old["on_device_learning_enabled"]).isEqualTo(PrefValue.Bool(true))

        val off = proposed("1.5.0", """"context_aware_predictions_enabled":false,"personalized_learning_enabled":false""")
        assertWithMessage("both learning switches off").that(off).doesNotContainKey("on_device_learning_enabled")
        assertWithMessage("no key opacity in the file").that(off).doesNotContainKey("key_border_opacity")
        assertWithMessage("a file without the switches says nothing about learning")
            .that(proposed("1.5.0", """"key_opacity":35""")).doesNotContainKey("on_device_learning_enabled")

        val new = proposed("2.0.0", """"key_opacity":35,"context_aware_predictions_enabled":true""")
        assertThat(new).doesNotContainKey("key_border_opacity")
        assertThat(new).doesNotContainKey("on_device_learning_enabled")
    }
}
