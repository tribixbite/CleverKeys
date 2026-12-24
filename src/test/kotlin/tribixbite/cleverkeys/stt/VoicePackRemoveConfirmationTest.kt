package tribixbite.cleverkeys.stt

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test

/**
 * Audit L-24: one tap on a voice pack's Remove deleted it (up to 200 MB to download again) with no
 * question, in the activity's scope, where a rotation skipped the list refresh and nothing kept it
 * from racing an import. Same rules as the language packs (`LanguagePackDeleteConfirmationTest`,
 * `LanguagePackOperationScopeDriftTest`).
 */
class VoicePackRemoveConfirmationTest {

    private val dir = "src/main/kotlin/tribixbite/cleverkeys/ui/settings"
    private val section = File("$dir/sections/VoiceInputSection.kt").readText()

    private fun removal(): String {
        val handlers = File("$dir/io/SettingsVoiceHandlers.kt").readText()
        val start = handlers.indexOf("fun removeVoicePack(")
        check(start >= 0) { "removeVoicePack not found" }
        return handlers.substring(start, handlers.indexOf("\n}\n", start))
    }

    @Test
    fun voicePackRemoveGoesThroughConfirmationDialog() {
        val calls = Regex("""\bremoveVoicePack\(""").findAll(section).map { it.range.first }.toList()
        assertThat(calls).hasSize(1)
        val dialog = section.indexOf("R.string.voice_pack_remove_title")
        assertWithMessage("the confirmation dialog is missing").that(dialog).isGreaterThan(0)
        assertThat(section).contains("R.string.voice_pack_remove_body")
        val confirm = section.indexOf("confirmButton", dialog)
        val dismiss = section.indexOf("dismissButton", confirm)
        assertThat(confirm).isGreaterThan(dialog)
        assertThat(dismiss).isGreaterThan(confirm)
        assertWithMessage("removeVoicePack is called from the confirm button").that(calls.single() in confirm until dismiss).isTrue()
    }

    @Test
    fun voicePackRemovalOutlivesActivityLifecycle() {
        val body = removal()
        assertWithMessage("the removal must not run in the activity's scope").that(body).doesNotContain("lifecycleScope")
        assertThat(body).contains("VoicePackImportTracker.shared.startRemoval")
    }

    @Test
    fun aRemovalRefusedByARunningImportSaysSo() {
        assertThat(removal()).contains("R.string.voice_pack_busy")
    }
}
