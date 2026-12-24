package tribixbite.cleverkeys.clipboard

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.ClipboardEntry
import tribixbite.cleverkeys.ClipboardTab
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executor

/**
 * Pure policy of persistent clipboard edits (maintainer 2026-11-29): which row a suspended draft
 * belongs to, its disk copy (round trip, paged drafts, the private-row rule, corruption), and the
 * keeper that reads the disk copy at most once per process.
 */
class ClipboardEditDraftTest {

    private lateinit var dir: File
    private lateinit var file: File
    private val direct = Executor { it.run() }

    @Before
    fun setup() {
        dir = Files.createTempDirectory("edit-draft").toFile()
        file = File(dir, ClipboardEditDraftStore.FILE_NAME)
    }

    @After
    fun teardown() {
        dir.deleteRecursively()
    }

    private fun draft(
        text: String = "hello there",
        original: String = "hello",
        rowId: Long = 4,
        private: Boolean = false,
        start: Int = 5,
        end: Int = 5,
        tab: ClipboardTab = ClipboardTab.PINNED,
    ) = ClipboardEditDraft(tab, rowId, original, private, text, start, end)

    // ---------------------------------------------------------------- locate

    @Test
    fun theRowIsFoundByIdEvenWhenItsTextChanged() {
        val rows = listOf(ClipboardEntry("other", 1, rowId = 1), ClipboardEntry("hello, newer", 2, rowId = 4))
        assertThat(draft().locate(rows)?.rowId).isEqualTo(4L)
    }

    @Test
    fun aRowReinsertedUnderANewIdIsFoundByTheOpenedText() {
        val rows = listOf(ClipboardEntry("hello", 2, rowId = 9))
        assertThat(draft().locate(rows)?.rowId).isEqualTo(9L)
    }

    @Test
    fun aGoneOrMediaRowIsNotFound() {
        assertThat(draft().locate(listOf(ClipboardEntry("unrelated", 1, rowId = 1)))).isNull()
        val media = ClipboardEntry("hello", 1, mimeType = "image/png", rowId = 4)
        assertWithMessage("media cannot be edited inline").that(draft().locate(listOf(media))).isNull()
    }

    // ---------------------------------------------------------------- store

    @Test
    fun aShortDraftRoundTrips() {
        val store = ClipboardEditDraftStore(file)
        val d = draft(text = "héllo 🎉 there", start = 2, end = 8)
        store.write(persisted(d), isPrivate = false)

        val back = store.read()!!.toDraft()

        assertThat(back.tab).isEqualTo(ClipboardTab.PINNED)
        assertThat(back.rowId).isEqualTo(4L)
        assertThat(back.originalContent).isEqualTo("hello")
        assertThat(back.fieldText).isEqualTo("héllo 🎉 there")
        assertThat(back.selectionStart).isEqualTo(2)
        assertThat(back.selectionEnd).isEqualTo(8)
        assertThat(back.pages).isNull()
        assertThat(back.isPrivate).isFalse()
    }

    @Test
    fun aPagedDraftComesBackOnThePageHoldingItsCaret() {
        val huge = "abcdefghij".repeat(10_000)  // 100,000 chars → 20,000-char pages
        val session = ClipboardEditPages.Session(huge)
        session.next(session.pageText())
        session.next(session.pageText())
        val page3 = session.pageText().replaceFirst("abc", "MID")
        val live = ClipboardEditDraft(ClipboardTab.HISTORY, 2, huge, false, page3, 10, 10, session)
        val store = ClipboardEditDraftStore(file)
        store.write(persisted(live), isPrivate = false)

        val back = store.read()!!.toDraft()

        assertThat(back.pages).isNotNull()
        assertThat(back.pages!!.pageIndex).isEqualTo(2)
        assertThat(back.fieldText).isEqualTo(page3)
        assertThat(back.selectionEnd).isEqualTo(10)
        assertWithMessage("Save writes the same full text as before the process died")
            .that(back.fullText()).isEqualTo(live.fullText())
    }

    @Test
    fun aPrivateDraftIsNeverWrittenAndRemovesAnOlderCopy() {
        val store = ClipboardEditDraftStore(file)
        store.write(persisted(draft()), isPrivate = false)
        assertThat(file.exists()).isTrue()

        store.write(persisted(draft(private = true)), isPrivate = true)

        assertThat(file.exists()).isFalse()
        assertThat(store.read()).isNull()
    }

    @Test
    fun aCorruptFileReadsAsNoDraftAndIsDeleted() {
        file.writeBytes(byteArrayOf(0x43, 0x4B, 0x45, 0x44, 0, 0, 0, 1, 0x7F, 0x7F, 0x7F, 0x7F))
        val store = ClipboardEditDraftStore(file)

        assertThat(store.read()).isNull()
        assertThat(file.exists()).isFalse()
    }

    @Test
    fun aTruncatedFileReadsAsNoDraft() {
        val store = ClipboardEditDraftStore(file)
        store.write(persisted(draft()), isPrivate = false)
        file.writeBytes(file.readBytes().copyOf(20))

        assertThat(store.read()).isNull()
    }

    // ---------------------------------------------------------------- keeper

    @Test
    fun theKeeperHoldsTheDraftAndWritesItsCopy() {
        val keeper = ClipboardEditDraftKeeper(ClipboardEditDraftStore(file), direct)
        val d = draft()

        keeper.keep(d)

        assertThat(keeper.current()).isSameInstanceAs(d)
        assertThat(ClipboardEditDraftStore(file).read()?.fullText).isEqualTo("hello there")
    }

    @Test
    fun aNewProcessReadsTheDiskCopyOnce() {
        ClipboardEditDraftKeeper(ClipboardEditDraftStore(file), direct).keep(draft())

        val next = ClipboardEditDraftKeeper(ClipboardEditDraftStore(file), direct)
        val first = next.current()
        assertThat(first?.fieldText).isEqualTo("hello there")
        assertThat(next.current()).isSameInstanceAs(first)
    }

    @Test
    fun discardForgetsTheDraftEverywhere() {
        val keeper = ClipboardEditDraftKeeper(ClipboardEditDraftStore(file), direct)
        keeper.keep(draft())

        keeper.discard()

        assertThat(keeper.current()).isNull()
        assertThat(file.exists()).isFalse()
        assertWithMessage("a new process finds nothing either")
            .that(ClipboardEditDraftKeeper(ClipboardEditDraftStore(file), direct).current()).isNull()
    }

    @Test
    fun aPrivateDraftLivesInMemoryOnly() {
        val keeper = ClipboardEditDraftKeeper(ClipboardEditDraftStore(file), direct)
        val d = draft(private = true)

        keeper.keep(d)

        assertThat(keeper.current()).isSameInstanceAs(d)
        assertThat(file.exists()).isFalse()
    }

    @Test
    fun aKeeperWithoutStorageStillHoldsTheDraft() {
        val keeper = ClipboardEditDraftKeeper(null, direct)
        val d = draft()
        keeper.keep(d)
        assertThat(keeper.current()).isSameInstanceAs(d)
        keeper.discard()
        assertThat(keeper.current()).isNull()
    }

    // ---------------------------------------------------------------- session restore

    @Test
    fun aRestoredSessionPutsTheCaretOnItsPage() {
        val text = "x".repeat(50_000)
        val session = ClipboardEditPages.Session(text)
        val caretInPage = session.restore(text, 45_000)
        assertThat(session.pageIndex).isEqualTo(2)
        assertThat(caretInPage).isEqualTo(5_000)
        assertThat(session.pageStart + caretInPage).isEqualTo(45_000)
    }

    private fun persisted(d: ClipboardEditDraft): ClipboardEditDraftStore.Persisted {
        val (s, e) = d.fullSelection()
        return ClipboardEditDraftStore.Persisted(d.tab, d.rowId, d.originalContent, d.fullText(), s, e)
    }

    /** v2.0 audit M-37: every keyboard service instance left a live writer thread behind. */
    @Test
    fun keeperShutdownOrSharedExecutorDoesNotSpawnUnboundedThreads() {
        repeat(5) {
            ClipboardEditDraftKeeper(ClipboardEditDraftStore(file)).keep(draft())
        }
        val writers = Thread.getAllStackTraces().keys.count { it.name == "clipboard-edit-draft" && it.isAlive }
        assertWithMessage("draft writer threads in the process").that(writers).isAtMost(1)
    }
}
