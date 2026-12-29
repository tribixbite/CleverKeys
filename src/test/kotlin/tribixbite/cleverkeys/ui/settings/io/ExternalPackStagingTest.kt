package tribixbite.cleverkeys.ui.settings.io

import androidx.lifecycle.ViewModelStore
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.ClassifiedIoException
import tribixbite.cleverkeys.IoFailureReason
import tribixbite.cleverkeys.PackImportFailure
import tribixbite.cleverkeys.PendingExternalPackImport
import tribixbite.cleverkeys.SettingsViewModel
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * [ExternalPackStaging]: what the user agrees to is what is imported (audit 2026-12-25, H-1), and no
 * copy outlives its use. That each importer refuses a pack with another id than the confirmed one is
 * in its own test; that the handlers go through here is in [GifAndRulesImportScopeDriftTest].
 */
class ExternalPackStagingTest {

    private lateinit var scratch: File
    private lateinit var dir: File
    private lateinit var staging: ExternalPackStaging

    @Before
    fun setUp() {
        scratch = Files.createTempDirectory("ck-external-pack").toFile()
        dir = File(scratch, "external_packs")
        staging = ExternalPackStaging(dir, maxBytes = 4096) { Long.MAX_VALUE }
    }

    @After
    fun tearDown() {
        scratch.deleteRecursively()
    }

    private fun zip(manifest: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(manifest.toByteArray())
            zos.closeEntry()
        }
        return out.toByteArray()
    }

    private val gif = zip("""{"pack_id":"cats","name":"Cats"}""")
    private val language = zip("""{"code":"de","name":"Deutsch"}""")

    private fun copies(): List<File> = dir.listFiles().orEmpty().toList()

    private fun receive(bytes: ByteArray, installedName: String? = null, by: ExternalPackStaging = staging) =
        by.receive({ ByteArrayInputStream(bytes) }) { installedName }

    private fun offered(bytes: ByteArray = gif): PendingExternalPackImport =
        (receive(bytes) as ExternalPackStaging.Receipt.Offered).pending

    /** The attack: a harmless pack while the user is asked, another one when it is imported. */
    @Test
    fun theSenderIsReadOnceAndTheImportReadsWhatWasShown() {
        var opens = 0
        val sender = { opens++; ByteArrayInputStream(if (opens == 1) gif else language) }
        val receipt = staging.receive(sender) { found -> "Installed ${found.id}" }

        val pending = (receipt as ExternalPackStaging.Receipt.Offered).pending
        assertThat(pending).isEqualTo(
            PendingExternalPackImport(pending.staged, PackArchiveKind.GIF, "cats", "Cats", "Installed cats")
        )
        assertThat(PackSource.Confirmed(pending).expectedId).isEqualTo("cats")
        repeat(2) { assertThat(pending.staged.open().use { it.readBytes() }).isEqualTo(gif) }
        assertWithMessage("times the sender's URI was opened").that(opens).isEqualTo(1)
    }

    @Test
    fun aFileThatIsNoPackIsRefusedAndNotKept() {
        val receipt = receive("not a zip".toByteArray()) as ExternalPackStaging.Receipt.Refused
        assertThat(receipt.step.result.failure).isEqualTo(PackImportFailure.MissingMember("manifest.json"))
        assertThat(copies()).isEmpty()
    }

    @Test
    fun aCopyThatFailsLeavesNothing() {
        assertThrows(FileNotFoundException::class.java) { staging.receive({ null }) { null } }
        val breaking = object : InputStream() {
            private var left = 100
            override fun read(): Int = if (left-- > 0) 1 else throw IOException("write failed: ENOSPC")
        }
        assertThrows(IOException::class.java) { staging.receive({ breaking }) { null } }
        assertThrows(IllegalStateException::class.java) {
            staging.receive({ ByteArrayInputStream(gif) }) { error("the pack list could not be read") }
        }
        assertThat(copies()).isEmpty()
    }

    /** The sender decides the size, before the user is asked anything. */
    @Test
    fun aHugeFileOrAFullPhoneStopsTheCopy() {
        fun reasonFor(by: ExternalPackStaging, bytes: Int) =
            assertThrows(ClassifiedIoException::class.java) { receive(ByteArray(bytes), by = by) }.reason

        assertThat(reasonFor(staging, 4097)).isEqualTo(IoFailureReason.TOO_LARGE)
        val almostFull = ExternalPackStaging(dir, maxBytes = 4096) { ExternalPackStaging.FREE_SPACE_MARGIN + 1000 }
        assertThat(reasonFor(almostFull, 1001)).isEqualTo(IoFailureReason.OUT_OF_SPACE)
        val full = ExternalPackStaging(dir, maxBytes = 4096) { 0L }
        assertThat(reasonFor(full, 1)).isEqualTo(IoFailureReason.OUT_OF_SPACE)
        assertThat(copies()).isEmpty()
        assertThat(receive(gif, by = almostFull)).isInstanceOf(ExternalPackStaging.Receipt.Offered::class.java)
    }

    /** The process died with a prompt open or an import running: the next one deletes its copies. */
    @Test
    fun leftoversOfADeadProcessGoAndCopiesInUseStay() {
        dir.mkdirs()
        File(dir, "1.zip").writeText("leftover")
        val first = offered()
        assertThat(copies()).containsExactly(first.staged.file)
        val second = offered(language)
        staging.sweep()
        assertThat(copies()).containsExactly(first.staged.file, second.staged.file)

        first.staged.close()
        first.staged.close()
        assertThat(copies()).containsExactly(second.staged.file)
    }

    @Test
    fun thePromptOwnsTheCopyUntilTheUserAgrees() {
        val viewModel = SettingsViewModel()
        val store = ViewModelStore().apply { put("settings", viewModel) }

        val first = offered()
        viewModel.offerExternalPackImport(first)
        val second = offered(language)
        viewModel.offerExternalPackImport(second)
        assertWithMessage("a second share replaces the first").that(copies()).containsExactly(second.staged.file)
        assertWithMessage("a tap on the prompt just replaced").that(viewModel.takeExternalPackImport(first)).isFalse()
        assertThat(viewModel.pendingExternalPackImport).isSameInstanceAs(second)

        assertThat(viewModel.takeExternalPackImport(second)).isTrue()
        assertWithMessage("a second tap").that(viewModel.takeExternalPackImport(second)).isFalse()
        store.clear()
        assertWithMessage("the running import still reads it").that(copies()).containsExactly(second.staged.file)
        second.staged.close()

        val dismissed = SettingsViewModel().apply { offerExternalPackImport(offered()) }
        dismissed.dismissExternalPackImport()
        assertThat(dismissed.pendingExternalPackImport).isNull()
        assertThat(copies()).isEmpty()

        val left = SettingsViewModel().apply { offerExternalPackImport(offered()) }
        ViewModelStore().apply { put("settings", left) }.clear()
        assertWithMessage("Settings was left with the prompt open").that(copies()).isEmpty()
    }

    /** Settings was left before the prompt could show: its follow-up never runs. */
    @Test
    fun aPromptThatNeverShowsDeletesItsCopy() {
        val tracker = ImportTracker<Unit, SettingsFollowUp>(Dispatchers.Unconfined)
        val settings = Any()

        tracker.attach(settings)
        tracker.start(null) { ImportTracker.Outcome(null, ExternalPackOffer(offered())) }
        assertThat(copies()).hasSize(1)
        tracker.detach(settings, finishing = true)
        assertWithMessage("left after the file was read").that(copies()).isEmpty()

        val reading = CompletableDeferred<Unit>()
        tracker.attach(settings)
        tracker.start(null) {
            reading.await()
            ImportTracker.Outcome(null, ExternalPackOffer(offered()))
        }
        tracker.detach(settings, finishing = true)
        reading.complete(Unit)
        assertWithMessage("left while the file was read").that(copies()).isEmpty()
        assertThat(tracker.state.value.inProgress).isFalse()
    }

    /** Pre-tag audit 2026-12-27, 3.3: a pack called "Emoji fun" for `en` replaced English unannounced. */
    @Test
    fun aLanguagePackSaysWhichLanguageItReplaces() {
        val ui = java.util.Locale.ENGLISH
        assertThat(replacedLanguage("en", null, bundled = true, uiLocale = ui)).isEqualTo("English (en)")
        assertThat(replacedLanguage("de", "Deutsch", bundled = false, uiLocale = ui)).isEqualTo("Deutsch (de)")
        assertThat(replacedLanguage("nl", null, bundled = false, uiLocale = ui)).isNull()
    }
}
