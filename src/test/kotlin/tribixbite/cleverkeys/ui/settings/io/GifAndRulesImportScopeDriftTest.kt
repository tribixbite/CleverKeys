package tribixbite.cleverkeys.ui.settings.io

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * Three Settings file-operation leftovers of the S2 rotation work (2.1, todo 2026-11-26):
 * - the clipboard custom-rules import ran in the activity's `lifecycleScope`, so a rotation cut
 *   it between its writes (rules file copied but URI, status and the rules-changed broadcast
 *   skipped). It runs in [SettingsImports.clipboardRules] now, with every write and the
 *   broadcast inside the work and only the shown status in the follow-up;
 * - a second GIF pack import while one runs was refused with a log line only; the user is told
 *   (`gif_pack_busy`, which also covers the removals that now share the tracker, audit D3);
 * - the GIF "replace pack?" prompt was an `AlertDialog.Builder` on the activity, lost on a
 *   rotation. It is DATA in [tribixbite.cleverkeys.SettingsViewModel] (`pendingGifReplace`),
 *   rendered by the Settings content, like `BackupRestoreViewModel.pendingPassphraseImport`.
 *
 * Source scan, like [LanguagePackOperationScopeDriftTest]: the handlers are `SettingsActivity`
 * extensions over Android managers; the tracker itself is exercised by [ImportTrackerTest].
 */
class GifAndRulesImportScopeDriftTest {

    private fun read(path: String) = File("src/main/kotlin/tribixbite/cleverkeys/$path").readText()

    private val clipboard = read("ui/settings/io/SettingsClipboardHandlers.kt")
    private val gif = read("ui/settings/io/SettingsGifHandlers.kt")
    private val imports = read("ui/settings/io/SettingsImports.kt")
    private val activity = read("activities/SettingsActivity.kt")
    private val viewModel = read("SettingsViewModel.kt")

    /** The body of `fun SettingsActivity.<name>(` in [source] up to the next top-level declaration. */
    private fun body(source: String, name: String): String {
        val start = source.indexOf("fun SettingsActivity.$name(")
        check(start >= 0) { "$name not found" }
        val next = Regex("\n(internal |private )?(fun|val|sealed|class|object|data) ").find(source, start + 1)
        return source.substring(start, next?.range?.first ?: source.length)
    }

    /** [code] with every `followUp { … }` block cut out (brace-matched): what the work itself runs. */
    private fun withoutFollowUps(code: String): String {
        val out = StringBuilder()
        var i = 0
        while (true) {
            val at = code.indexOf("followUp {", i)
            if (at < 0) return out.append(code, i, code.length).toString()
            out.append(code, i, at)
            var depth = 0
            var j = code.indexOf('{', at)
            do {
                when (code[j]) { '{' -> depth++; '}' -> depth-- }
                j++
            } while (depth > 0)
            i = j
        }
    }

    @Test
    fun customRulesImportOutlivesTheActivity() {
        val picked = body(clipboard, "handleCustomRulesPicked")
        assertWithMessage("handleCustomRulesPicked must not run in lifecycleScope")
            .that(picked).doesNotContain("lifecycleScope")
        assertThat(picked).contains("SettingsImports.clipboardRules.start(")
        assertThat(picked).contains("catchingFailures(")
        // The work persists the URI and broadcasts the change itself: a follow-up is dropped when
        // the user has left Settings, and the service must still see the new rules.
        val work = withoutFollowUps(picked)
        assertWithMessage("the URI is stored by the work, not only by a follow-up")
            .that(work).contains("putString(\"clipboard_custom_rules_uri\"")
        assertWithMessage("the rules-changed broadcast is sent by the work")
            .that(work).contains("notifySanitizationRulesChanged()")
        // The tracker is registered with every Settings activity and its follow-up is delivered.
        assertThat(imports).contains("val clipboardRules = ImportTracker<Unit, SettingsFollowUp>()")
        assertThat(imports.substringAfter("private val all")).contains("clipboardRules")
        assertThat(imports.substringAfter("fun SettingsActivity.observeSettingsImports"))
            .contains("SettingsImports.clipboardRules.consumeEvent()")
    }

    /** Index just past the `}` closing the `{` at [open] in [code]. */
    private fun blockEnd(code: String, open: Int): Int {
        var depth = 0
        for (i in open until code.length) {
            when (code[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return i + 1
            }
        }
        return code.length
    }

    /**
     * The block run when the tracker refused to start ([code] holds `val started = …start(`):
     * `if (!started) { … }`, or the `else` of `if (started) { … }`. Scoped to that block, so a
     * string id elsewhere in the function cannot satisfy an assertion about the refusal.
     */
    private fun refusedBranch(code: String): String {
        val negative = code.indexOf("if (!started) {")
        if (negative >= 0) {
            val open = code.indexOf('{', negative)
            return code.substring(open, blockEnd(code, open))
        }
        val positive = code.indexOf("if (started) {")
        check(positive >= 0) { "no `started` branch" }
        val end = blockEnd(code, code.indexOf('{', positive))
        check(code.substring(end).trimStart().startsWith("else {")) { "no refusal branch after `if (started)`" }
        val open = code.indexOf('{', end)
        return code.substring(open, blockEnd(code, open))
    }

    @Test
    fun aRefusedSecondGifImportIsShownToTheUser() {
        assertWithMessage("performGifPackImport tells the user when another pack operation runs")
            .that(refusedBranch(body(gif, "performGifPackImport"))).contains("showGifPackBusy()")
        assertThat(body(gif, "showGifPackBusy")).contains("R.string.gif_pack_busy")
    }

    /**
     * Fable audit D3 (2026-11-26): the GIF pack removals ran in the activity's `lifecycleScope`
     * (a rotation cut them) and beside a running import. They go through [SettingsImports.gifPack]
     * like the import, one operation at a time, and a refused one says so.
     */
    @Test
    fun gifPackRemovalsOutliveTheActivityAndWaitForNoImport() {
        for (name in listOf("performGifRemovePack", "performGifRemoveAll")) {
            val removal = body(gif, name)
            assertWithMessage("$name must not run in lifecycleScope").that(removal).doesNotContain("lifecycleScope")
            assertWithMessage(name).that(removal).contains("SettingsImports.gifPack.start(")
            assertWithMessage("$name tells the user when another pack operation runs")
                .that(refusedBranch(removal)).contains("showGifPackBusy()")
        }
        assertWithMessage("Remove All turns the panel off in its work, not only in the follow-up")
            .that(withoutFollowUps(body(gif, "performGifRemoveAll"))).contains("putBoolean(\"gif_enabled\", false)")
    }

    @Test
    fun theReplacePromptSurvivesRotation() {
        val result = body(gif, "showGifPackImportResult")
        assertWithMessage("the replace prompt must not be an activity-owned AlertDialog.Builder")
            .that(result).doesNotContain("AlertDialog.Builder")
        assertThat(result).contains("pendingGifReplace = PendingGifReplace(")
        assertThat(viewModel).contains("var pendingGifReplace by mutableStateOf<")
        // Rendered by the Settings content (not the collapsible GIF section), confirm re-runs the
        // import as a replace, and every exit clears the pending prompt.
        val shown = activity.substringAfter("pendingGifReplace?.let", missingDelimiterValue = "")
        assertWithMessage("SettingsActivity renders pendingGifReplace").that(shown).isNotEmpty()
        val dialog = shown.substringBefore("BackupPassphrasePromptDialog(")
        assertThat(dialog).contains("performGifPackImport(")
        assertThat(dialog).contains("replaceExisting = true")
        // The document is read a second time: only the pack the prompt named may come out of it.
        assertThat(dialog).contains("expectedPackId = pending.packId")
        assertThat(dialog).contains("onDismissRequest = { pendingGifReplace = null }")
    }

    /**
     * Settings is exported, so any app can hand it a ZIP. Such a pack used to be installed (and to
     * replace an installed one) at once: nothing is imported before the user confirms, and a file
     * inside the app's own storage is refused. The in-app pickers import directly.
     */
    @Test
    fun aPackFromAnotherAppIsImportedOnlyAfterTheUserConfirms() {
        val importers = listOf("performGifPackImport(", "performLanguagePackImport(", "performVoicePackImport(")
        val shared = body(gif, "handleGifPackShareIntent")
        val inspect = body(gif, "inspectExternalPack")
        assertThat(shared).contains("externalTargetVerdict(")
        assertThat(shared).contains("inspectExternalPack(")
        for (importer in importers) {
            assertWithMessage("no import before the confirmation").that(shared).doesNotContain(importer)
            assertWithMessage("no import before the confirmation").that(inspect).doesNotContain(importer)
        }
        // The sender's URI is opened once, into the private copy; the prompt and the import use that.
        assertThat(inspect).contains("ExternalPackStaging.shared(appContext).receive(")
        assertThat(Regex("""openInputStream\(""").findAll(gif.substringAfter("private fun SettingsActivity.inspectExternalPack(")
            .substringBefore("internal fun SettingsActivity.performGifPackImport(")).count()).isEqualTo(1)
        assertThat(inspect).contains("ExternalPackOffer(")
        assertThat(viewModel).contains("var pendingExternalPackImport by mutableStateOf<")

        val dialog = read("ui/settings/ExternalPackImportDialog.kt")
        assertThat(dialog).contains("confirmExternalPackImport(")
        assertThat(dialog).contains("onDismissRequest = { settingsViewModel.dismissExternalPackImport() }")
        assertWithMessage("only the pack on screen can be confirmed")
            .that(dialog).contains("if (settingsViewModel.takeExternalPackImport(pending)) confirmExternalPackImport(pending)")
        assertThat(activity).contains("ExternalPackImportDialog()")
        // Every importer keeps its place behind the confirm, by the kind the prompt named: the
        // picker's import asks the file again what it is, which let it answer differently.
        val confirm = body(gif, "confirmExternalPackImport")
        for (importer in listOf("importConfirmedGifPack(", "importLanguagePackFile(", "importVoicePackFile(")) {
            assertThat(confirm).contains(importer)
        }
        for (code in listOf(confirm, body(gif, "importConfirmedGifPack"))) {
            for (again in listOf("performGifPackImport(", "PackArchiveKind.classify", "PackArchiveKind.inspect", "SharedPackStep", "uri")) {
                assertWithMessage("the confirmed import looks at the file's kind or source again")
                    .that(code).doesNotContain(again)
            }
        }
        assertThat(body(gif, "importConfirmedGifPack")).contains("expectedPackId = pending.id")
        assertWithMessage("a second operation is refused out loud")
            .that(refusedBranch(body(gif, "importConfirmedGifPack"))).contains("showGifPackBusy()")
    }

    /**
     * Reading the installed packs is a database query and a walk over every stored GIF file
     * (audit 2026-12-24, M-28): Settings did both on the main thread, at every launch and after
     * every pack operation. A removal reads them in its own work; everything else asks
     * `refreshInstalledGifPacks`, which reads on the IO dispatcher.
     */
    @Test
    fun theInstalledPacksAreNeverReadOnTheMainThread() {
        val refresh = body(gif, "refreshInstalledGifPacks")
        assertThat(refresh).contains("Dispatchers.IO")
        for (read in listOf("getInstalledPacks()", "getTotalStorageUsed()")) {
            assertWithMessage("refreshInstalledGifPacks reads directly").that(refresh).doesNotContain(read)
        }
        for (name in listOf("performGifRemovePack", "performGifRemoveAll")) {
            val removal = body(gif, name)
            assertWithMessage("$name reads what is left in its work").that(withoutFollowUps(removal)).contains("readGifPacks(")
            assertWithMessage("$name's follow-up reads nothing").that(removal).doesNotContain("refreshInstalledGifPacks()")
        }
    }
}
