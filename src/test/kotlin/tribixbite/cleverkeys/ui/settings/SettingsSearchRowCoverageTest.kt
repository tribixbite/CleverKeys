package tribixbite.cleverkeys.ui.settings

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import tribixbite.cleverkeys.GENERATED_SEARCH_ENTRIES
import java.io.File

/**
 * Every user-visible row of the main Settings screen that is NOT a SettingsSwitch / SettingsSlider /
 * SettingsDropdown (those are indexed by scripts/generate_settings_search_index.py and checked by
 * `SettingsSearchCoverageTest`) has a hand-written search entry, or an explicit, justified
 * exclusion below. Same for every collapsible section and every screen Settings opens.
 *
 * Device finding (Saga, r32, 2026-11-29): search found neither the Open-source licenses screen,
 * the "Follow finger" selection option (a dropdown OPTION, GH #190), the swipe playground, nor the
 * macron-below / ring-below accents (Extra Keys), and "language packs" landed on a header that no
 * highlight marked. The generator sees only the three control types, so buttons, link texts,
 * clickable cards, raw `Switch` rows, section headers and subscreens fell out of search silently.
 *
 * Source scan (the rows are Compose functions on SettingsActivity, which pure JVM tests cannot
 * compose), a separate implementation from the generator, like the other SettingsSearch* tests.
 */
class SettingsSearchRowCoverageTest {

    private val activityFile = File("src/main/kotlin/tribixbite/cleverkeys/activities/SettingsActivity.kt")
    private val settingsDir = File("src/main/kotlin/tribixbite/cleverkeys/ui/settings")
    private val sectionsDir = File(settingsDir, "sections")

    /** The settings-screen sources whose rows are scanned. */
    private val rowSources: List<File> by lazy {
        (sectionsDir.listFiles { f -> f.extension == "kt" }?.toList().orEmpty() +
            File(settingsDir, "SettingsInfoCards.kt")).sortedBy { it.name }
    }

    /** One hand-written `searchEntry(...)` call of `SettingsActivity.searchableSettings`. */
    private data class HandEntry(
        val titleRes: String,
        val keywords: List<String>,
        val settingId: String?,
        val activityClass: String?,
        val gateIds: List<String>,
        val text: String,
    )

    /** Index just past the bracket closing the one at [open]. */
    private fun close(text: String, open: Int, o: Char, c: Char): Int {
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) {
                o -> depth++
                c -> if (--depth == 0) return i + 1
            }
        }
        return text.length
    }

    private fun skipSpace(text: String, from: Int): Int {
        var j = from
        while (j < text.length && text[j].isWhitespace()) j++
        return j
    }

    /** [start, end) of the call at [nameStart] (its arguments plus a trailing lambda, if any). */
    private fun callRange(text: String, paren: Int): IntRange {
        val argsEnd = close(text, paren, '(', ')')
        val brace = skipSpace(text, argsEnd)
        val end = if (brace < text.length && text[brace] == '{') close(text, brace, '{', '}') else argsEnd
        return paren until end
    }

    private val handEntries: List<HandEntry> by lazy {
        val src = activityFile.readText()
        val body = src.substringAfter("internal val searchableSettings: List<SearchableSetting> by lazy {")
        Regex("""\bsearchEntry\s*\(""").findAll(body).map { m ->
            val range = callRange(body, m.range.last)
            val call = body.substring(range.first, range.last + 1)
            HandEntry(
                titleRes = Regex("""R\.string\.(\w+)""").find(call)!!.groupValues[1],
                keywords = Regex("""listOf\(([^)]*)\)""").find(call)?.groupValues?.get(1)
                    ?.let { kw -> Regex("\"([^\"]*)\"").findAll(kw).map { it.groupValues[1] }.toList() }.orEmpty(),
                settingId = Regex("""settingId\s*=\s*"(\w+)"""").find(call)?.groupValues?.get(1),
                activityClass = Regex("""(\w+)::class\.java""").find(call)?.groupValues?.get(1),
                gateIds = Regex("""gateIds\s*=\s*listOf\(([^)]*)\)""").find(call)?.groupValues?.get(1)
                    ?.let { g -> Regex("\"(\\w+)\"").findAll(g).map { it.groupValues[1] }.toList() }.orEmpty(),
                text = call,
            )
        }.toList().also { check(it.size > 20) { "only ${it.size} hand entries found — the scanner is broken" } }
    }

    private val handTitles: Set<String> by lazy { handEntries.map { it.titleRes }.toSet() }
    private val handIds: Set<String> by lazy { handEntries.mapNotNull { it.settingId }.toSet() }
    private val handActivities: Set<String> by lazy { handEntries.mapNotNull { it.activityClass }.toSet() }

    // ── Screens ────────────────────────────────────────────────────────────────────────────

    /** Screens opened from Settings that search deliberately does not open, with the reason. */
    private val screensWithoutEntry = mapOf(
        // The inline Backup & Restore section is the settings surface ("backup_restore" entry);
        // the activity is the headless/legacy route (a stale launcher shortcut, automation).
        "BackupRestoreActivity" to "the inline Backup & Restore section is searched instead",
    )

    @Test
    fun everyScreenOpenedFromSettingsHasASearchEntry() {
        val launched = settingsDir.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> Regex("""\b(\w+Activity)::class\.java""").findAll(f.readText()).map { it.groupValues[1] } }
            .toSortedSet()
        check(launched.size >= 8) { "found only $launched — the scanner is broken" }
        val missing = launched - handActivities - screensWithoutEntry.keys
        assertWithMessage("screens opened from Settings with no search entry").that(missing).isEmpty()
    }

    // ── Sections ───────────────────────────────────────────────────────────────────────────

    @Test
    fun everySectionHasASearchEntryThatLandsOnItsHeader() {
        val sections = rowSources.flatMap { f ->
            val t = f.readText()
            Regex("""\bCollapsibleSettingsSection\s*\(""").findAll(t).map { m ->
                val args = t.substring(m.range.last, close(t, m.range.last, '(', ')'))
                val title = Regex("""title\s*=\s*stringResource\(R\.string\.(\w+)\)""").find(args)?.groupValues?.get(1)
                val id = Regex("""sectionId\s*=\s*"(\w+)"""").find(args)?.groupValues?.get(1)
                "${f.name}: $title" to id
            }.toList()
        }
        check(sections.size >= 17) { "found only ${sections.size} sections — the scanner is broken" }
        val noId = sections.filter { it.second == null }.map { it.first }
        assertWithMessage("sections with no sectionId (a search result cannot land on them)").that(noId).isEmpty()
        val noEntry = sections.filter { it.second != null && it.second !in handIds }.map { "${it.first} (${it.second})" }
        assertWithMessage("sections with no search entry").that(noEntry).isEmpty()
    }

    // ── Action rows ────────────────────────────────────────────────────────────────────────

    /**
     * Action rows covered by an entry titled differently (`File.kt/label` -> the entry's settingId
     * or activity class). The key is the row's first label resource, `#n` when the same label
     * occurs more than once in the file, `fn:Name` when the row has no label of its own.
     */
    private val coveredBy = mapOf(
        "InputBehaviorSection.kt/input_manage_layouts" to "LayoutManagerActivity",
        "InputBehaviorSection.kt/input_configure_extra_keys" to "ExtraKeysConfigActivity",
        "GestureTuningSection.kt/gesture_open_calibration" to "ShortSwipeCalibrationActivity",
        "MultiLanguageSection.kt/multilang_browse_packs" to "language_packs",
        "MultiLanguageSection.kt/multilang_import_pack" to "language_packs",
        "MultiLanguageSection.kt/multilang_manage" to "language_packs",
        "BackupRestoreSection.kt/backup_section_export_config" to "backup_configuration",
        "BackupRestoreSection.kt/backup_section_import_config" to "backup_configuration",
        "BackupRestoreSection.kt/backup_section_export_dict" to "backup_custom_dictionary",
        "BackupRestoreSection.kt/backup_section_import_dict" to "backup_custom_dictionary",
        "BackupRestoreSection.kt/backup_section_export_clip" to "backup_clipboard_history",
        "BackupRestoreSection.kt/backup_section_import_clip" to "backup_clipboard_history",
        "BackupRestoreSection.kt/backup_section_export_zip" to "backup_clipboard_history",
        "BackupRestoreSection.kt/backup_section_import_zip" to "backup_clipboard_history",
        "BackupRestoreSection.kt/backup_section_export_full" to "backup_full_backup",
        "BackupRestoreSection.kt/backup_section_import_full" to "backup_full_backup",
        "BackupRestoreSection.kt/backup_section_plaintext_armed" to "backup_plaintext_export",
        "BackupPasswordBlock.kt/backup_password_change" to "backup_password",
        "BackupPasswordBlock.kt/backup_password_remove" to "backup_password",
        // The raw Switch row's label is the Text beside it.
        "BackupPasswordBlock.kt/backup_password_allow_intent_title" to "backup_allow_intent_password",
        "PrivacySection.kt/privacy_learned_forget" to "privacy_learned_data",
        "PrivacySection.kt/privacy_export_json" to "privacy_collected_data",
        "PrivacySection.kt/privacy_export_ndjson" to "privacy_collected_data",
        "PrivacySection.kt/common_view#1" to "privacy_collected_data",
        "PrivacySection.kt/common_delete" to "privacy_collected_data",
        "PrivacySection.kt/common_view#2" to "privacy_performance_metrics",
        "PrivacySection.kt/common_export" to "privacy_performance_metrics",
        "GifPanelSection.kt/gif_importing" to "gif_import",
        "VoiceInputSection.kt/voice_importing" to "voice_import_pack",
        "VoiceInputSection.kt/voice_gemini_mode_smart" to "voice_gemini_mode_title",
        "VoiceInputSection.kt/voice_gemini_mode_verbatim" to "voice_gemini_mode_title",
        "ClipboardSection.kt/clipboard_custom_rules_browse" to "clipboard_custom_rules_file",
        "SettingsInfoCards.kt/fn:VersionInfoCard" to "settings_version",
        "SettingsInfoCards.kt/settings_github_repo_title" to "github_repository",
        "SettingsInfoCards.kt/fn:FAQItemCard" to "help_faq",
        // The Ko-fi and Liberapay rows of the Support CleverKeys card; search lands on the card.
        "SupportSection.kt/fn:SupportLinkRow" to "support_cleverkeys",
        "AdvancedSection.kt/advanced_open_debug_log" to "SwipeDebugActivity",
        "AdvancedSection.kt/fn:CustomTerminalPackagesSetting" to "custom_terminal_packages",
        "HelpSection.kt/licenses_title" to "OpenSourceLicensesActivity",
    )

    /** Action rows search deliberately does not reach, with the reason. */
    private val excluded = mapOf(
        "TestKeyboardSection.kt/common_clear" to "clears the test field; not a setting",
        "VoiceInputSection.kt/voice_open_app_settings" to
            "shown only while the microphone permission is blocked; the Voice input switch result lands above it",
        "VoiceInputSection.kt/voice_pack_notice" to "per installed voice pack; reached through the Voice input section",
        "VoiceInputSection.kt/common_remove" to "per installed voice pack; reached through the Voice input section",
        "MultiLanguageSection.kt/multilang_pack_view_notice" to "per pack, inside the Manage language packs dialog",
        "MultiLanguageSection.kt/multilang_pack_attribution_toggle" to "per pack, inside the Manage language packs dialog",
        // The pack's source links (label = the link text, no resource).
        "MultiLanguageSection.kt/fn:LanguagePackAttributionSection" to "per pack, inside the Manage language packs dialog",
    )

    /** A `*Dialog(` call or the body of a `fun …Dialog(` composable: content of a dialog. */
    private fun dialogRanges(text: String): List<IntRange> {
        val calls = Regex("""\b\w*Dialog\s*\(""").findAll(text)
            .filter { m -> !text.substring(maxOf(0, m.range.first - 30), m.range.first).contains("fun ") }
            .map { callRange(text, it.range.last) }
        val defs = Regex("""fun\s+(?:<[^>]+>\s+)?(?:SettingsActivity\.)?\w*Dialog\s*\(""").findAll(text).map { m ->
            val paramsEnd = close(text, m.range.last, '(', ')')
            val brace = text.indexOf('{', paramsEnd)
            brace until close(text, brace, '{', '}')
        }
        return (calls + defs).toList()
    }

    /** The innermost `fun SettingsActivity.Name(` / `fun Name(` around [pos]. */
    private fun enclosingFunction(text: String, pos: Int): String? =
        Regex("""fun\s+(?:<[^>]+>\s+)?(?:SettingsActivity\.)?(\w+)\s*\(""").findAll(text).mapNotNull { m ->
            val paramsEnd = close(text, m.range.last, '(', ')')
            val brace = text.indexOf('{', paramsEnd)
            if (brace < 0) return@mapNotNull null
            val end = close(text, brace, '{', '}')
            if (pos in brace until end) Triple(m.groupValues[1], brace, end) else null
        }.minByOrNull { it.third - it.second }?.first

    /**
     * The first label the user reads in [text]: a `stringResource(R.string.x)` /
     * `pluralStringResource(R.plurals.x` (or the first branch of `stringResource(if (…) R.string.x
     * else …)`) that is not an icon's `contentDescription` (toasts use `getString`: not labels).
     */
    private fun firstLabel(text: String): String? =
        Regex("""(contentDescription\s*=\s*)?(?:plural)?[sS]tringResource\(\s*(?:if\s*\([^)]*\)\s*)?R\.(?:string|plurals)\.(\w+)""").findAll(text)
            .firstOrNull { it.groupValues[1].isEmpty() }?.groupValues?.get(2)

    /** `File.kt/label` keys of every action row outside dialogs. */
    private fun actionRowKeys(): List<String> {
        val keys = mutableListOf<String>()
        for (file in rowSources) {
            val t = file.readText()
            val dialogs = dialogRanges(t)
            fun inDialog(pos: Int) = dialogs.any { pos in it }
            val raw = mutableListOf<Pair<Int, String?>>()
            // Buttons and raw switches. `material3.` qualified calls count; other `x.Button(` do not.
            for (m in Regex("""(?<![\w.])(?:androidx\.compose\.material3\.)?(Button|OutlinedButton|TextButton|FilledTonalButton|ElevatedButton|Switch)\s*\(""").findAll(t)) {
                if (inDialog(m.range.first)) continue
                val argsEnd = close(t, m.range.last, '(', ')')
                val range = callRange(t, m.range.last)
                // The content lambda first: the arguments hold onClick, whose toasts are not labels.
                var label = firstLabel(t.substring(argsEnd, range.last + 1)) ?: firstLabel(t.substring(range.first, argsEnd))
                if (label == null && m.groupValues[1] == "Switch") {
                    // A raw Switch row: its label is the Text in the enclosing Row.
                    val row = Regex("""\bRow\s*\(""").findAll(t.substring(0, m.range.first)).toList()
                        .map { callRange(t, it.range.last) }.lastOrNull { m.range.first in it }
                    label = row?.let { firstLabel(t.substring(it.first, it.last + 1)) }
                }
                raw += m.range.first to label
            }
            // Clickable rows: the composable whose modifier carries `.clickable` / `.combinedClickable`,
            // or reacts to a long press only (the version card).
            for (m in Regex("""\.(?:clickable|combinedClickable)\b|\bdetectTapGestures\b""").findAll(t)) {
                if (inDialog(m.range.first)) continue
                val owner = Regex("""(?<![\w.])([A-Z]\w*)\s*\(""").findAll(t.substring(0, m.range.first)).toList()
                    .map { it to callRange(t, it.range.last) }
                    .lastOrNull { (_, r) -> m.range.first in r } ?: continue
                val (_, r) = owner
                raw += m.range.first to firstLabel(t.substring(r.first, r.last + 1))
            }
            val counts = raw.groupingBy { it.second }.eachCount()
            val seen = mutableMapOf<String?, Int>()
            for ((pos, label) in raw.sortedBy { it.first }) {
                val n = (seen[label] ?: 0) + 1
                seen[label] = n
                keys += when {
                    label == null -> "${file.name}/fn:${enclosingFunction(t, pos)}"
                    (counts[label] ?: 0) > 1 -> "${file.name}/$label#$n"
                    else -> "${file.name}/$label"
                }
            }
        }
        return keys.distinct()
    }

    @Test
    fun everyActionRowHasASearchEntry() {
        val rows = actionRowKeys()
        check(rows.size > 40) { "found only ${rows.size} action rows — the scanner is broken" }
        val unreached = rows.filter { key ->
            val label = key.substringAfter('/').substringBefore('#')
            label !in handTitles && key !in coveredBy && key !in excluded
        }
        assertWithMessage("Settings rows that search cannot reach (add a searchEntry, or a justified exclusion)")
            .that(unreached).isEmpty()
        // The tables stay honest: every covering target exists, and no key is stale.
        val targets = handIds + handActivities
        assertWithMessage("coveredBy targets with no entry").that(coveredBy.values.filter { it !in targets }).isEmpty()
        assertWithMessage("stale coveredBy / excluded keys").that((coveredBy.keys + excluded.keys) - rows.toSet()).isEmpty()
    }

    // ── Landing ────────────────────────────────────────────────────────────────────────────

    /**
     * An in-page hand entry must land on a row that HIGHLIGHTS: registered through
     * `searchTarget("id")`, a section's `sectionId`, a switch's `highlightId` or a FAQ item. A bare
     * `recordSettingPosition("id", …)` scrolls to a row nothing marks (the Language Packs header,
     * device finding 2026-11-29).
     */
    @Test
    fun everyInPageEntryLandsOnAHighlightedRow() {
        val ui = settingsDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.joinToString("\n") { it.readText() }
        val highlighted = (
            Regex("""searchTarget\(\s*"(\w+)"\s*\)""").findAll(ui) +
                Regex("""sectionId\s*=\s*"(\w+)"""").findAll(ui) +
                Regex("""highlightId\s*=\s*"(\w+)"""").findAll(ui) +
                Regex("""FAQItem\([^)]*"(\w+)"\)""").findAll(ui)
            ).map { it.groupValues[1] }.toSet()
        val inPage = handEntries.filter { it.activityClass == null && it.settingId != null && it.settingId != "whats_new" }
        check(inPage.size > 20) { "only ${inPage.size} in-page entries — the scanner is broken" }
        val unmarked = inPage.mapNotNull { it.settingId }.filter { it !in highlighted }
        assertWithMessage("in-page entries whose row is not highlighted").that(unmarked).isEmpty()
        // A hand entry's gates are rows that register a position too, or the fallback lands nowhere.
        val generatedIds = GENERATED_SEARCH_ENTRIES.map { it.settingId }.toSet()
        val badGates = handEntries.flatMap { e -> e.gateIds.filter { it !in highlighted && it !in generatedIds }.map { "${e.settingId} -> $it" } }
        assertWithMessage("hand-entry gates that register no position").that(badGates).isEmpty()
    }

    // ── Device findings ────────────────────────────────────────────────────────────────────

    private fun englishStrings(): Map<String, String> {
        val xml = File("res/values/strings.xml").readText()
        return Regex("""<string name="([^"]+)"[^>]*>([^<]*)</string>""").findAll(xml)
            .associate { it.groupValues[1] to it.groupValues[2].replace("\\'", "'").replace("&amp;", "&") }
    }

    /** Resource name of an `R.string` id (the generated index stores ids). */
    private val resourceNames: Map<Int, String> by lazy {
        tribixbite.cleverkeys.R.string::class.java.fields.associate { it.getInt(null) to it.name }
    }

    @Test
    fun dropdownOptionLabelsAreSearchTerms() {
        val english = englishStrings()
        val mode = GENERATED_SEARCH_ENTRIES.single { it.settingId == "gesture_selection_delete_mode_title" }
        val options = mode.optionRes.map { resourceNames.getValue(it) }
        assertThat(options).containsExactly("gesture_selection_delete_mode_speed", "gesture_selection_delete_mode_follow").inOrder()
        val terms = options.map { english.getValue(it) }
        assertWithMessage("'follow finger' finds Selection Movement (GH #190)")
            .that(SettingsSearchMatch.matches("follow finger", mode.title, mode.title, mode.keywords + terms)).isTrue()
        // Every dropdown whose options are string resources carries them.
        assertThat(GENERATED_SEARCH_ENTRIES.count { it.optionRes.isNotEmpty() }).isAtLeast(8)
    }

    @Test
    fun extraKeysAreSearchable() {
        for ((query, key) in listOf("macron below" to "accent_macron_below", "ring below" to "accent_ring_below")) {
            assertWithMessage("'$query' finds the $key extra key")
                .that(SettingsSearchMatch.matches(query, "", "", ExtraKeySearch.keywords(key))).isTrue()
        }
        val src = activityFile.readText().substringAfter("internal val searchableSettings")
        assertWithMessage("every extra key is an entry opening Extra Keys on its row")
            .that(src).contains("ExtraKeysPreference.extraKeys.map { extraKeySearchEntry(it) }")
        val screen = File("src/main/kotlin/tribixbite/cleverkeys/activities/ExtraKeysConfigActivity.kt").readText()
        assertThat(screen).contains("ExtraKeySearch.EXTRA_FOCUS_KEY")
    }

    /**
     * Saga r33 (release 3b072b373): a result opened Extra Keys with the key's INTERNAL id in the
     * search box (`accent_macron`, `f12_placeholder`). The box starts with the title the row
     * shows (UI language), and the row stays highlighted while the box holds that title.
     */
    @Test
    fun extraKeysOpenFromSearchWithTheRowsTitleNotItsId() {
        val screen = File("src/main/kotlin/tribixbite/cleverkeys/activities/ExtraKeysConfigActivity.kt").readText()
        assertWithMessage("the search box is not seeded with the key id")
            .that(screen).doesNotContain("mutableStateOf(focusKey.orEmpty())")
        assertWithMessage("the highlight does not compare the box with the key id")
            .that(screen).doesNotContain("searchQuery == focusKey")
        assertThat(screen).contains("ExtraKeySearch.initialQuery(focusKey, titleOf)")
        assertThat(screen).contains("ExtraKeySearch.isFocusRow(keyName, focusKey, searchQuery, titleOf)")

        // The rows' titles as the screen shows them (ExtraKeysPreference.keyTitle, English).
        val titles = mapOf(
            "accent_macron" to "ˉ Macron", "f12_placeholder" to "F12", "f1" to "F1",
            "accent_macron_below" to "ˍ Macron below", "copy" to "Copy",
        )
        val titleOf = { key: String -> titles.getValue(key) }
        for ((key, title) in titles) {
            val query = ExtraKeySearch.initialQuery(key, titleOf)
            assertWithMessage("$key opens with its title").that(query).isEqualTo(title)
            assertWithMessage("$key's row stays in the list")
                .that(ExtraKeySearch.filter(titles.keys, query, titleOf) { null }).contains(key)
            assertWithMessage("$key's row is outlined").that(ExtraKeySearch.isFocusRow(key, key, query, titleOf)).isTrue()
        }
        assertThat(ExtraKeySearch.initialQuery(null, titleOf)).isEmpty()
        assertWithMessage("an edited box drops the outline")
            .that(ExtraKeySearch.isFocusRow("f12_placeholder", "f12_placeholder", "F1", titleOf)).isFalse()
        assertWithMessage("only the result's row is outlined")
            .that(ExtraKeySearch.isFocusRow("accent_macron_below", "accent_macron", "ˉ Macron", titleOf)).isFalse()
        assertWithMessage("the id still finds its row when typed")
            .that(ExtraKeySearch.filter(titles.keys, "placeholder", titleOf) { null }).containsExactly("f12_placeholder")
        assertThat(ExtraKeySearch.filter(titles.keys, " ", titleOf) { null }).hasSize(titles.size)
    }

    /**
     * Note10+ r33: "reset all" and "wiki" scrolled to the right row, which stayed under the soft
     * keyboard the search field had opened. Tapping a result releases the field's focus and
     * hides the keyboard before the result acts, for every result alike.
     */
    @Test
    fun aSearchResultHidesTheKeyboardBeforeItLands() {
        val screen = File(settingsDir, "SettingsScreen.kt").readText()
        val click = Regex("""\.clickable\s*\{([^}]*executeSearchAction\(setting\)[^}]*)\}""").find(screen)
        assertWithMessage("the result row's click").that(click).isNotNull()
        val body = click!!.groupValues[1]
        val act = body.indexOf("executeSearchAction(setting)")
        assertWithMessage("focus released first").that(body.indexOf("focusManager.clearFocus()")).isIn(0 until act)
        assertWithMessage("keyboard hidden first").that(body.indexOf("keyboardController?.hide()")).isIn(0 until act)
    }

    @Test
    fun theDeviceFindingsAreFindable() {
        fun entry(activity: String) = handEntries.single { it.activityClass == activity }
        assertThat(entry("OpenSourceLicensesActivity").keywords).containsAtLeast("license", "licence", "open source")
        assertThat(entry("SwipeDebugActivity").keywords).contains("playground")
        val packs = handEntries.single { it.settingId == "language_packs" }
        assertThat(packs.keywords).containsAtLeast("language", "pack", "packs")
    }

    /**
     * Saga r33 (release 3b072b373): "swipe playground" found nothing ("playground" alone did) and
     * "Learning Sources", a Privacy button, found nothing. The match took the whole query as ONE
     * substring of one field, so a phrase whose words sit in different keywords (or in the title
     * and a keyword) never matched; the button was only "covered" by the block entry, titled
     * "Learned Language Data".
     */
    @Test
    fun naturalPhrasesFindTheSwipePlaygroundAndLearningSources() {
        val english = englishStrings()
        fun finds(query: String, e: HandEntry): Boolean {
            val title = english.getValue(e.titleRes)
            return SettingsSearchMatch.matches(query, title, title, e.keywords)
        }
        val playground = handEntries.single { it.activityClass == "SwipeDebugActivity" }
        for (q in listOf("playground", "swipe playground", "Swipe Playground", "swipe test", "swipe debug", "debug log")) {
            assertWithMessage("'$q' finds the swipe playground").that(finds(q, playground)).isTrue()
        }
        assertWithMessage("every word must match").that(finds("swipe banana", playground)).isFalse()

        val sources = handEntries.singleOrNull { it.titleRes == "privacy_learned_manage" }
        assertWithMessage("the Learning Sources button has an entry of its own").that(sources).isNotNull()
        assertWithMessage("'learning sources'").that(finds("learning sources", sources!!)).isTrue()
        assertWithMessage("it lands on the button").that(sources.settingId).isEqualTo("privacy_learning_sources")
    }
}
