package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * The "Privacy & Data settings section does not describe the runtime" class
 * (maintainer report 2026-09-09: *"it lacks context/bigram/ngram stuff and
 * carries a broken collection toggle"*).
 *
 * Two distinct defects, pinned here because both are CALL-SITE / SURFACE facts
 * that no behavioural unit test can see:
 *
 *  - **P-1 (broken collection toggle).** `MLDataCollectionToggleTest` is green and
 *    stays green: it drives `MLDataCollector.collectAndStoreSwipeData` directly and
 *    proves the collector honours `privacy_collect_swipe`. What it cannot see is
 *    whether the production caller ever REACHES the collector. The auto-insert
 *    capture in `SuggestionHandler` was additionally gated on
 *    `config.swipe_debug_detailed_logging` — a developer flag that is default-off
 *    and only VISIBLE after enabling Swipe Debug mode in the Advanced section. A
 *    user who turned the documented privacy toggle on and swiped normally stored
 *    nothing, while `privacy_no_swipe_data` told them to "Enable collection above
 *    to start storing patterns". The tap-a-suggestion path (`SuggestionBridge`)
 *    was gated correctly, which is why the toggle looked half-alive.
 *
 *  - **P-2 (missing context/n-gram surface).** The section clears the context-LM
 *    stores from its master-gate dialog but never SHOWS them, so the largest body
 *    of learned text data on the device — bigrams, trigrams and the personalization
 *    vocabulary — had no counts and no independent control in the one section whose
 *    job is data transparency. The three learning-source toggles that decide what
 *    goes INTO those stores lived only in Input Behaviour, unrepresented here.
 *
 * Both are source-scan pins: they assert the wiring, not the copy, so they survive
 * rewording and fail the moment either regression returns.
 */
class PrivacyDataSurfaceDriftTest {

    private val srcRoot = File("src/main/kotlin/tribixbite/cleverkeys")
    private fun read(rel: String) = File(srcRoot, rel).readText()

    /**
     * The `if (…)` guard immediately preceding [callAnchor] in [text]. Slicing back
     * to the nearest `if (` is exact for both capture sites, which are each a single
     * guarded statement.
     */
    private fun guardBefore(text: String, callAnchor: String, where: String): String {
        val call = text.indexOf(callAnchor)
        check(call > 0) {
            "'$callAnchor' not found in $where — the capture site moved; re-point this " +
                "test, do not delete it."
        }
        val ifStart = text.lastIndexOf("if (", call)
        check(ifStart in 0 until call) { "No `if (` guard found before the capture in $where." }
        return text.substring(ifStart, call)
    }

    // ── P-1: the privacy toggle must be the thing that governs capture ──────────

    /**
     * Preference keys that must never appear in a swipe-ML capture guard. These are
     * developer-diagnostics switches; conditioning a user-facing privacy promise on
     * one makes the promise unkeepable without also finding the debug switch.
     */
    private val debugOnlyKeys = listOf(
        "swipe_debug_detailed_logging",
        "swipe_debug_enabled",
    )

    @Test
    fun theAutoInsertCaptureIsNotGatedOnADeveloperDebugFlag() {
        val guard = guardBefore(
            read("SuggestionHandler.kt"),
            "mlDataCollector.collectAndStoreSwipeData(",
            "SuggestionHandler.kt"
        )
        for (key in debugOnlyKeys) {
            assertWithMessage(
                "The auto-insert swipe capture is guarded by `$key`, a default-off developer " +
                    "flag hidden behind Swipe Debug mode. `privacy_collect_swipe` is the " +
                    "documented control; with the debug flag off, turning the privacy toggle " +
                    "on stores nothing on the dominant swipe path. Guard on data availability " +
                    "only and let MLDataCollector's privacy check decide.\nGuard was: $guard"
            ).that(guard).doesNotContain(key)
        }
    }

    /**
     * Ratchet over BOTH production capture sites, so the class cannot grow back on
     * whichever path happens to be edited next.
     */
    @Test
    fun noSwipeMlCaptureSiteIsGatedOnADeveloperDebugFlag() {
        val sites = mapOf(
            "SuggestionHandler.kt" to read("SuggestionHandler.kt"),
            "wiring/SuggestionBridge.kt" to read("wiring/SuggestionBridge.kt"),
        )
        val offenders = sites.mapNotNull { (where, text) ->
            val guard = guardBefore(text, "mlDataCollector.collectAndStoreSwipeData(", where)
            debugOnlyKeys.firstOrNull { it in guard }?.let { "$where guards capture on $it" }
        }
        assertWithMessage(
            "A swipe-ML capture site conditioned on a developer flag silently voids the " +
                "privacy_collect_swipe toggle for users who never enable Swipe Debug"
        ).that(offenders).isEmpty()
    }

    /**
     * Review 2026-11-14 H2: both capture sites must honour the field's
     * IME_FLAG_NO_PERSONALIZED_LEARNING (private tabs), like every other learning path. The
     * SuggestionHandler site is pinned by behaviour (SwipeCorrectionOfferTest); the bridge
     * site has no behavioural harness, so its guard is pinned here.
     */
    @Test
    fun everySwipeMlCaptureSiteHonoursTheFieldsLearningFlag() {
        val sites = mapOf(
            "SuggestionHandler.kt" to read("SuggestionHandler.kt"),
            "wiring/SuggestionBridge.kt" to read("wiring/SuggestionBridge.kt"),
        )
        val offenders = sites.mapNotNull { (where, text) ->
            val guard = guardBefore(text, "mlDataCollector.collectAndStoreSwipeData(", where)
            // SuggestionHandler's own site passes the combined write gate (incognito bit AND an
            // ordinary editor, 2026-11-28); SuggestionBridge asks it through allowsPersonalizedLearning().
            if ("llowsPersonalizedLearning" in guard || "fieldAllowsLearning" in guard) null else "$where: $guard"
        }
        assertWithMessage(
            "A swipe-ML capture site that ignores the field's no-personalized-learning flag " +
                "stores private-tab swipes"
        ).that(offenders).isEmpty()
    }

    /**
     * Review 2026-11-14 M1: release builds keep `Log.d` (no `-assumenosideeffects` for Log),
     * so a log line that interpolates clip text puts passwords and one-time codes in logcat.
     * Clipboard logs carry lengths and ids only; text may appear only behind
     * `BuildConfig.ENABLE_VERBOSE_LOGGING`.
     */
    @Test
    fun clipboardLogsNeverCarryClipText() {
        val textInterpolation = Regex("""\$\{[^}]*\b(content|text|contentKey|clip)\b(?![^}]*\.(length|size))[^}]*\}""")
        val offenders = File(srcRoot, "clipboard").walkTopDown().filter { it.extension == "kt" }
            .flatMap { file ->
                val lines = file.readLines()
                lines.withIndex().filter { (i, line) ->
                    "Log." in line && textInterpolation.containsMatchIn(line) &&
                        lines.subList(maxOf(0, i - 3), i).none { "ENABLE_VERBOSE_LOGGING" in it }
                }.map { (i, line) -> "${file.name}:${i + 1}: ${line.trim()}" }
            }.toList()
        assertWithMessage("clipboard log lines that print clip text in release builds")
            .that(offenders).isEmpty()
    }

    // ── P-2: the section must SHOW the context-learning stores it can erase ─────

    /**
     * The section's master-gate dialog already calls `clearAll()` on both n-gram
     * stores, so it destroys data it never displays. Surfacing means READING the
     * counts — a section that can only erase gives the user no way to know whether
     * erasing did anything, or how much is held.
     */
    @Test
    fun thePrivacySectionShowsWhatTheContextLearningStoresHold() {
        val section = read("ui/settings/sections/PrivacySection.kt")

        // Sanity: the section really does clear these stores today. If this ever
        // stops being true the pin below must be re-argued, not silently dropped.
        check("BigramStore" in section && "TrigramStore" in section) {
            "PrivacySection no longer references the n-gram stores — re-point this test."
        }

        val reads = mapOf(
            "learned phrase pairs (bigrams)" to "getTotalBigramCount(",
            "learned phrase triples (trigrams)" to "getTotalTrigramCount(",
            "personalization vocabulary" to "getStats(",
        )
        val unsurfaced = reads.filterValues { it !in section }.keys.toSortedSet()
        assertWithMessage(
            "Privacy & Data erases these stores but never shows them. Read and display the " +
                "counts so the user can see what is held and confirm that forgetting worked."
        ).that(unsurfaced).isEmpty()
    }

    /**
     * The preferences that decide what ENTERS the learned stores are pure privacy
     * controls, but they live only in Input Behaviour → Advanced Prediction. Privacy &
     * Data must at minimum name their current state, so the section is a truthful
     * account of what is being learned — and it must also name the master-gated stores
     * that have no toggle of their own (selection history, swipe corrections).
     */
    @Test
    fun thePrivacySectionRepresentsTheLearningSourceToggles() {
        val section = read("ui/settings/sections/PrivacySection.kt")
        val list = section.substringAfter("val sourceLabels = listOfNotNull(")
            .substringBefore("val recordingNow")
        check(list != section) { "sourceLabels list not found in PrivacySection.kt — re-point this test." }
        val sources = setOf(
            "contextAwarePredictionsEnabled",
            "personalizedLearningEnabled",
            "R.string.privacy_learned_source_selections",
            "R.string.privacy_learned_source_swipe_corrections",
        )
        val absent = sources.filterNot { it in list }.toSortedSet()
        assertWithMessage(
            "Privacy & Data does not represent every learning source, so the section " +
                "cannot tell the user what is currently being recorded"
        ).that(absent).isEmpty()
    }

    /**
     * Next-word prediction records nothing: it reads the shipped model and the phrases the
     * context-aware source recorded (2026-09-26 two-tier split). Listing it under "Currently
     * recording" told users a read-only feature was a learning source.
     */
    @Test
    fun nextWordIsNotListedAsARecordingSource() {
        val section = read("ui/settings/sections/PrivacySection.kt")
        val list = section.substringAfter("val sourceLabels = listOfNotNull(")
            .substringBefore("val recordingNow")
        assertWithMessage("next-word listed as a recording source")
            .that(list).doesNotContain("input_next_word_title")
        assertWithMessage("next-word listed as a recording source")
            .that(list).doesNotContain("nextWordPredictionEnabled")
    }

    /**
     * The erase runs in the ViewModel's scope, so a rotation leaves it running: what it shows when
     * it ends must not hold, or draw from, the destroyed activity.
     */
    @Test
    fun theEraseHoldsNoActivityWhileItRuns() {
        val erase = read("ui/settings/io/SettingsPrivacyDataHandlers.kt")
            .substringAfter("fun SettingsActivity.deleteCollectedData() {").substringBefore("\n}\n")
        val work = erase.substringAfter("viewModelScope.launch {")
        check(work != erase) { "deleteCollectedData no longer runs in viewModelScope — re-point this test." }
        // An unqualified member (settingsViewModel, ioFailureText) captures the activity as well.
        for (activity in listOf("_self", "this", "settingsViewModel", "ioFailureText(")) {
            assertWithMessage("the running erase captures the activity through $activity")
                .that(work).doesNotContain(activity)
        }
    }

    /**
     * The stats block is computed in a keyless `remember { }`, so the collected-swipe
     * count is frozen for the whole composition: deleting every row leaves the old
     * count and the export buttons on screen until the activity is recreated. A
     * refresh key is the minimum honest wiring for a viewer that also owns a Delete
     * button.
     */
    @Test
    fun theCollectedDataViewerRefreshesAfterItsOwnDeleteAction() {
        val section = read("ui/settings/sections/PrivacySection.kt")
        val statsRemember = Regex(
            """(?:remember|LaunchedEffect)\s*(\([^)]*\))?\s*\{[^}]*SwipeMLDataStore[\s\S]{0,200}?getStatistics\("""
        ).find(section)
        checkNotNull(statsRemember) {
            "Swipe-stats remember/LaunchedEffect block not found in PrivacySection.kt — re-point this test."
        }
        assertWithMessage(
            "getStatistics() is cached in a keyless remember{}, so the count and the " +
                "export/delete buttons never change after Delete empties the store"
        ).that(statsRemember.groupValues[1]).isNotEmpty()
    }

    // ── Copy honesty: the empty state must not promise what the toggle can't do ──

    @Test
    fun theSectionIntroDescribesARealDataPath() {
        val xml = File("res/values/strings.xml").readText()
        val intro = Regex("""<string name="privacy_section_intro">([^<]*)</string>""")
            .find(xml)?.groupValues?.get(1)
        checkNotNull(intro) { "privacy_section_intro missing — re-point this pin." }
        assertWithMessage(
            "The intro claims stored traces feed 'on-device model fine-tuning'. There is no " +
                "on-device training capability in the app or in onnxruntime-android, so the " +
                "only real path is the manual export. Describe the export, not training."
        ).that(intro.lowercase()).doesNotContain("on-device model fine-tuning")
        assertThat(intro.lowercase()).contains("export")
    }

    /**
     * Audit M-54: "Forget learned data" also clears the selection history and the swipe
     * corrections, but was enabled only by the three stores it counted, so with nothing else
     * learned those two could not be erased. And the learning-data manager listed the languages
     * of the pair store only, and dropped a row delete when its dialog closed at once.
     */
    @Test
    fun forgetButtonAccountsForSelectionHistoryAndSwipeCorrections() {
        val section = read("ui/settings/sections/PrivacySection.kt")
        val load = section.substringAfter("LaunchedEffect(learnedRefreshKey)").substringBefore("Text(")
        assertThat(load).contains("UserAdaptationManager.getInstance(")
        assertThat(load).contains("SwipeCorrectionStore.getInstance(")
        val isEmpty = section.substringAfter("val isEmpty").substringBefore("\n}")
        assertThat(isEmpty).contains("selections")
        assertThat(isEmpty).contains("swipeCorrections")

        val manager = read("ui/settings/sections/LearningDataSection.kt")
        assertWithMessage("the per-language summary covers a language with triples only")
            .that(manager.substringAfter("val perLang").substringBefore("mapNotNull"))
            .contains("trigrams.getKnownLanguages()")
        assertWithMessage("a row delete must finish after its dialog closes")
            .that(manager).doesNotContain("scope.launch(Dispatchers.IO) { delete(row) }")
    }
}
