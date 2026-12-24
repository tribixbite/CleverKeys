package tribixbite.cleverkeys.clipboard

import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.ClipboardHistoryView
import tribixbite.cleverkeys.TextActionLauncher
import tribixbite.cleverkeys.clipboard.ClipboardEditorRowFixture.Companion.entry
import tribixbite.cleverkeys.clipboard.ClipboardEditorRowFixture.Companion.setField

/**
 * What a cut or copy INSIDE the clipboard editor leaves on Android's clipboard after Save.
 *
 * Maintainer decision 2026-11-26 (on c9d61bcdd, which made Save replace such a fragment with the
 * edited entry): "the behavior I have installed on this device does it correctly - anything cut
 * or copied appears above the entry being edited. The bug I reported was unrelated and was simply
 * editing the entry." So a fragment cut or copied in the editor (Ctrl+X / Ctrl+C, the cut and copy
 * keys, the field's text toolbar) STAYS on Android's clipboard — the paste key gives it — and is
 * captured as a new History row above the entry being edited; Save never replaces it. An edit with
 * no cut or copy still follows when the row is the clip (EditedClipFollow rules 1–2).
 *
 * REAL view (getView, cut, typing, save) and REAL service (capture, follow decision, writes) over a
 * fake Android clipboard and a fake History table ([ClipboardServiceFixture]).
 */
class ClipboardEditCutFollowTest {

    private val url = "https://github.com/rustdesk/rustdesk-server"
    private val edited = "https://github.com/tribixbite/rustdesk-server"

    private lateinit var services: ClipboardServiceFixture
    private lateinit var rowFixture: ClipboardEditorRowFixture

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        ClipboardServiceFixture.mockStatics()
        services = ClipboardServiceFixture(initialHistory = listOf(url))
        rowFixture = ClipboardEditorRowFixture(listOf(entry(url)), service = services.service, context = services.context)
    }

    @After
    fun teardown() {
        rowFixture.clear()
        unmockkAll()
    }

    /**
     * Replace the row fixture's field with a [ClipboardEditField] mock over a row that is
     * [private] or not; returns its toolbar handler.
     */
    private fun withEditFieldMock(private: Boolean = false): () -> ((Int) -> Boolean)? {
        var handler: ((Int) -> Boolean)? = null
        val field = mockk<ClipboardEditField>(relaxed = true)
        every { field.textMenuHandler = any() } answers { handler = firstArg() }
        every { field.textMenuHandler } answers { handler }
        guardWrites.clear()
        every { field.guardsPrivateText = any() } answers { guardWrites += firstArg<Boolean>() }
        rowFixture.clear()
        rowFixture = ClipboardEditorRowFixture(
            listOf(entry(url, isPrivate = private)), service = services.service, field = field, context = services.context,
        )
        return { handler }
    }

    /** Every value the list wrote to the field's [ClipboardEditField.guardsPrivateText], in order. */
    private val guardWrites = mutableListOf<Boolean>()

    /** Open the URL row; select the first `rustdesk` (the org segment). */
    private fun openAndSelectTheOrg() {
        rowFixture.view.edit_entry(0)
        rowFixture.render()
        val org = url.indexOf("rustdesk")
        rowFixture.userPlacesCaret(org, org + "rustdesk".length)
    }

    @Test
    fun aFragmentCutInTheEditorStaysOnTheClipboardAboveTheEditedEntry() {
        services.systemClip = url  // just copied
        openAndSelectTheOrg()

        rowFixture.view.cutFromEditText()
        assertWithMessage("precondition: the cut put the fragment on Android's clipboard").that(services.systemClip).isEqualTo("rustdesk")
        rowFixture.view.insertEditText("tribixbite")
        rowFixture.view.save_edit()

        assertWithMessage("the paste key pastes Android's clipboard: it still holds the cut fragment")
            .that(services.systemClip).isEqualTo("rustdesk")
        assertWithMessage("the fragment is a History row above the edited entry")
            .that(services.history).containsExactly("rustdesk", edited).inOrder()
        assertThat(rowFixture.view.isEditing()).isFalse()
    }

    @Test
    fun aFragmentCopiedInTheEditorStaysOnTheClipboardAboveTheEditedEntry() {
        services.systemClip = url
        openAndSelectTheOrg()

        rowFixture.view.copyFromEditText()          // Ctrl+C on "rustdesk"
        rowFixture.view.insertEditText("tribixbite") // then type over the selection
        rowFixture.view.save_edit()

        assertWithMessage("copy then save: the copied fragment is what the paste gives")
            .that(services.systemClip).isEqualTo("rustdesk")
        assertThat(services.history).containsExactly("rustdesk", edited).inOrder()
    }

    @Test
    fun withoutACutTheClipBeingEditedFollowsAsBefore() {
        services.systemClip = url
        openAndSelectTheOrg()

        rowFixture.view.insertEditText("tribixbite")
        rowFixture.view.save_edit()

        assertWithMessage("the edited History row that is the clip replaces it (rule 1)").that(services.systemClip).isEqualTo(edited)
        assertWithMessage("and the service's own write adds no second row").that(services.history).containsExactly(edited)
    }

    @Test
    fun anOldRowsCutFragmentStaysOnTheClipboard() {
        services.systemClip = "meet at 5"  // the clip is another clipping; the URL row is an old one
        openAndSelectTheOrg()

        rowFixture.view.cutFromEditText()
        rowFixture.view.insertEditText("tribixbite")
        rowFixture.view.save_edit()

        assertWithMessage("an old row's edit never replaces the clip; the user's cut stays there")
            .that(services.systemClip).isEqualTo("rustdesk")
    }

    /**
     * The field's own text toolbar (long press or double tap on `rustdesk`, then Cut) runs the
     * editor's cut: the #156 private confirmation and the editor's undo history apply, and the
     * fragment stays on the clipboard after Save like any other cut in the editor.
     */
    @Test
    fun theTextToolbarsCutIsTheEditorsCut() {
        val handler = withEditFieldMock()
        services.systemClip = url
        openAndSelectTheOrg()

        val handled = handler()?.invoke(android.R.id.cut) ?: false
        assertWithMessage("the editor handles the toolbar's Cut").that(handled).isTrue()
        assertWithMessage("the fragment is on Android's clipboard").that(services.systemClip).isEqualTo("rustdesk")
        assertWithMessage("and out of the field").that(rowFixture.text).isEqualTo("https://github.com//rustdesk-server")
        rowFixture.view.insertEditText("tribixbite")
        rowFixture.view.save_edit()

        assertWithMessage("Save leaves the toolbar's cut on the clipboard").that(services.systemClip).isEqualTo("rustdesk")
        assertThat(services.history).containsExactly("rustdesk", edited).inOrder()
    }

    @Test
    fun theTextToolbarLeavesOtherActionsToThePlatform() {
        val handler = withEditFieldMock()
        openAndSelectTheOrg()

        assertWithMessage("select all is the platform's").that(handler()?.invoke(android.R.id.selectAll)).isFalse()
        assertWithMessage("share on an ordinary entry is the platform's").that(handler()?.invoke(android.R.id.shareText)).isFalse()
    }

    /**
     * #156: the toolbar's Share on a PRIVATE entry asks first. Before the fix the platform's Share
     * ran (the handler returned false) and the selection reached the share sheet unasked. The
     * confirmation dialog itself is stood in for (Android's AlertDialog is a stub on the JVM).
     */
    @Test
    fun theTextToolbarsShareOnAPrivateEntryAsksFirst() {
        val handler = withEditFieldMock(private = true)
        mockkObject(TextActionLauncher)
        every { TextActionLauncher.share(any(), any(), any()) } just Runs
        every { rowFixture.view.confirmPrivateShare(any()) } just Runs
        services.systemClip = "meet at 5"
        openAndSelectTheOrg()

        assertWithMessage("the editor takes the toolbar's Share on a private entry, so the platform's never runs")
            .that(handler()?.invoke(android.R.id.shareText)).isTrue()
        verify(exactly = 1) { rowFixture.view.confirmPrivateShare("rustdesk") }
        verify(exactly = 0) { TextActionLauncher.share(any(), any(), any()) }
        assertWithMessage("sharing never touches Android's clipboard").that(services.systemClip).isEqualTo("meet at 5")
    }

    /**
     * #156: the field of a PRIVATE entry being edited is told to guard its text (no text
     * classifier, no other app's toolbar action, no drag out: ClipboardEditField.guardsPrivateText),
     * and stops guarding when the row is bound outside the edit again. Before the fix the list
     * never told it, so the classifier's actions, PROCESS_TEXT items and a drag carried the
     * selection out without the confirmation Cut, Copy and Share ask for.
     */
    @Test
    fun aPrivateEntrysEditFieldGuardsItsTextUntilTheEditEnds() {
        withEditFieldMock(private = true)
        openAndSelectTheOrg()
        assertWithMessage("the edited private row's field guards its text").that(guardWrites.lastOrNull()).isTrue()

        rowFixture.view.cancelEdit()
        rowFixture.render()
        assertWithMessage("bound outside the edit, the recycled field guards nothing").that(guardWrites.lastOrNull()).isFalse()
    }

    /**
     * #156: after ✕ the field stays on screen, its toolbar maybe open, until the row is bound
     * again. The edit is over then, so the handler left the toolbar's Copy, Cut and Share to the
     * platform, which asks nothing.
     */
    @Test
    fun aPrivateFieldStillOnScreenAfterTheEditEndedGivesNothingAway() {
        val outbound = listOf(android.R.id.copy, android.R.id.cut, android.R.id.shareText, PrivateTextGuard.TEXT_ASSIST_ID)
        for (end in listOf<(ClipboardHistoryView) -> Unit>({ it.cancelEdit() }, { it.suspendEdit() })) {
            val handler = withEditFieldMock(private = true)
            services.systemClip = "meet at 5"
            openAndSelectTheOrg()
            end(rowFixture.view)  // the row is not bound again yet

            for (id in outbound) {
                assertWithMessage("action $id is taken from the platform").that(handler()?.invoke(id)).isTrue()
            }
            assertWithMessage("nothing reached Android's clipboard").that(services.systemClip).isEqualTo("meet at 5")
            assertWithMessage("no selection is left for the toolbar").that(rowFixture.selectionStart).isEqualTo(rowFixture.selectionEnd)
            assertWithMessage("the field still guards its text").that(guardWrites.last()).isTrue()
        }
    }

    /** The same when another, ordinary row's edit has begun before the private field was bound again. */
    @Test
    fun aPrivateFieldIsStillGuardedOnceAnOrdinaryRowIsEdited() {
        val handler = withEditFieldMock(private = true)
        openAndSelectTheOrg()
        rowFixture.view.cancelEdit()
        rowFixture.view.setField("paginatedHistory", listOf(entry("ordinary")))
        rowFixture.view.edit_entry(0)

        assertThat(handler()?.invoke(android.R.id.shareText)).isTrue()
    }

    /** ✕ puts the row back at once, not when the reload lands; Save waits for the reload's new text. */
    @Test
    fun cancelBindsTheRowAgainWithoutWaitingForTheReload() {
        rowFixture.view.edit_entry(0)
        rowFixture.render()
        val before = rowFixture.dataChanges
        rowFixture.view.cancelEdit()
        assertThat(rowFixture.dataChanges).isEqualTo(before + 1)
    }

    @Test
    fun anOrdinaryEntrysEditFieldKeepsThePlatformsBehaviour() {
        withEditFieldMock(private = false)
        openAndSelectTheOrg()
        assertWithMessage("an ordinary entry's field is never guarded").that(guardWrites).doesNotContain(true)
    }

    /**
     * #156: the text classifier's assist item (Call, Open, Translate) reaches the toolbar handler
     * on API 26–27; on a PRIVATE entry the editor swallows it, on an ordinary one it stays the
     * platform's.
     */
    @Test
    fun theClassifiersAssistItemOnAPrivateEntryIsSwallowed() {
        val handler = withEditFieldMock(private = true)
        openAndSelectTheOrg()
        assertWithMessage("a private entry's assist item never runs")
            .that(handler()?.invoke(PrivateTextGuard.TEXT_ASSIST_ID)).isTrue()

        val ordinary = withEditFieldMock(private = false)
        openAndSelectTheOrg()
        assertWithMessage("an ordinary entry's assist item is the platform's")
            .that(ordinary()?.invoke(PrivateTextGuard.TEXT_ASSIST_ID)).isFalse()
    }

    @Test
    fun aCopyMadeElsewhereAfterTheCutIsNeverOverwritten() {
        services.systemClip = url
        openAndSelectTheOrg()

        rowFixture.view.cutFromEditText()
        services.systemClip = "hunter2"  // another app copied meanwhile (a password manager, say)
        rowFixture.view.insertEditText("tribixbite")
        rowFixture.view.save_edit()

        assertWithMessage("a clip CleverKeys' editor did not put there is someone else's").that(services.systemClip).isEqualTo("hunter2")
    }
}
