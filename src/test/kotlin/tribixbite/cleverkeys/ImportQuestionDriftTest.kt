package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * The two questions another app can put on the screen (a shared pack, a backup import that adds
 * intents): their Import button waits each time the dialog comes to the front, and nothing the
 * user agrees to is left out of the list (pre-tag audit 2026-12-27, 2.4 and 2.5). Source scan: the
 * dialogs are Compose, and `BackupRestoreActivityNewIntentsTest` drives one of them on a device.
 */
class ImportQuestionDriftTest {

    private fun source(path: String) = File("src/main/kotlin/tribixbite/cleverkeys/$path").readText()

    @Test
    fun bothQuestionsWaitEachTimeTheyComeToTheFront() {
        for (path in listOf("NewIntentsDialog.kt", "ui/settings/ExternalPackImportDialog.kt")) {
            assertWithMessage(path).that(source(path)).contains("by rememberReadable(")
            assertWithMessage("$path: no delay of its own").that(source(path)).doesNotContain("delay(")
        }
        assertThat(source("ReadingDelay.kt")).contains("repeatOnLifecycle(Lifecycle.State.RESUMED)")
    }

    @Test
    fun theIntentQuestionListsEveryIntent() {
        val dialog = source("NewIntentsDialog.kt")
        assertThat(dialog).contains("items(intents)")
        assertThat(dialog).doesNotContain(".take(")
    }
}
