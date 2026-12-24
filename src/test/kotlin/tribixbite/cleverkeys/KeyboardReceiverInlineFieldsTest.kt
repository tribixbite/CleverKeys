package tribixbite.cleverkeys

import android.content.ClipData
import android.content.Context
import android.net.Uri
import android.text.Editable
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputConnection
import android.widget.EditText
import android.widget.FrameLayout
import androidx.core.content.FileProvider
import com.google.common.truth.Truth.assertThat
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.gif.Gif

/**
 * The typing routes [KeyboardReceiver] owns itself, and its GIF delivery fallbacks:
 *  - the GIF search box (tap typing, backspace, the swipe pipeline's append-only state and
 *    replacement) and the emoji search box seen through [InlineField];
 *  - the swipe / autocorrect undo bookkeeping the backspace key reads (with a real
 *    [PredictionContextTracker], so the asserted state is the tracker's, not a mock's);
 *  - a tapped GIF that cannot be written to the editor goes to the clipboard, and only a GIF
 *    written to the editor ends a dismissable bar prompt.
 *
 * Mock tier, harness as in [KeyboardReceiverPaneHostTest].
 */
class KeyboardReceiverInlineFieldsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val objenesis = ObjenesisStd()

    private lateinit var context: Context
    private lateinit var service: CleverKeysService
    private lateinit var tracker: PredictionContextTracker
    private lateinit var inputCoordinator: InputCoordinator
    private lateinit var receiver: KeyboardReceiver
    private lateinit var gifPane: ViewGroup

    /** The GIF search EditText's text and caret (a stateful double: setText/setSelection write here). */
    private var gifText = ""
    private var gifCaret = -1
    private lateinit var gifInput: EditText

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        context = mockk(relaxed = true)
        service = mockk(relaxed = true)
        tracker = PredictionContextTracker()
        inputCoordinator = mockk(relaxed = true)

        mockkObject(Config.Companion)
        val config = mockk<Config>(relaxed = true)
        every { Config.globalConfig() } returns config
        config.gif_enabled = true
        config.gif_thumbnail_columns = 3

        mockkStatic(SuggestionBarPane::class)
        every { SuggestionBarPane.switchToContentPaneMode(any(), any(), any(), any()) } just Runs
        every { SuggestionBarPane.switchToSuggestionBarMode(any(), any(), any(), any()) } just Runs
        mockkObject(KeyboardReceiver.Companion)
        every { KeyboardReceiver.paneLayoutParams(any()) } returns mockk(relaxed = true)

        gifInput = mockk(relaxed = true)
        every { gifInput.text } answers { editable(gifText) }
        every { gifInput.setText(any<CharSequence>()) } answers { gifText = firstArg<CharSequence>().toString() }
        every { gifInput.setSelection(any<Int>()) } answers { gifCaret = firstArg() }
        gifPane = mockk(relaxed = true)
        every { gifPane.parent } returns null
        every { gifPane.findViewById<View>(any()) } returns null
        every { gifPane.findViewById<EditText>(R.id.gif_search_input) } returns gifInput
        every { service.inflate_view(R.layout.gif_pane) } returns gifPane

        receiver = objenesis.newInstance(KeyboardReceiver::class.java)
        receiver.setField("context", context)
        receiver.setField("keyboard2", service)
        receiver.setField("clipboardManager", mockk<ClipboardManager>(relaxed = true))
        receiver.setField("contextTracker", tracker)
        receiver.setField("inputCoordinator", inputCoordinator)
        val paneType = KeyboardReceiver::class.java.getDeclaredField("currentPaneType").apply { isAccessible = true }
        paneType.set(receiver, paneType.type.enumConstants!!.first { (it as Enum<*>).name == "NONE" })
        receiver.setViewReferences(
            mockk(relaxed = true), mockk<FrameLayout>(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), 0, 400
        )
    }

    @After
    fun tearDown() = unmockkAll()

    private fun editable(text: String): Editable = mockk<Editable>(relaxed = true).also {
        every { it.toString() } returns text
    }

    private fun openGifPane() = receiver.handle_event_key(KeyValue.Event.SWITCH_GIF)

    // ── GIF search box ──────────────────────────────────────────────────────────────────

    @Test
    fun typingGoesIntoTheGifSearchBoxWithTheCaretAtItsEnd() {
        openGifPane()
        assertThat(receiver.isGifPaneOpen()).isTrue()
        receiver.appendToGifSearch("ca")
        receiver.appendToGifSearch("t")
        assertThat(gifText).isEqualTo("cat")
        assertThat(gifCaret).isEqualTo(3)
    }

    @Test
    fun backspaceInTheGifSearchBoxDropsOneCharacterAndStopsAtEmpty() {
        openGifPane()
        gifText = "ok"
        receiver.backspaceGifSearch()
        assertThat(gifText).isEqualTo("o")
        assertThat(gifCaret).isEqualTo(1)
        receiver.backspaceGifSearch()
        receiver.backspaceGifSearch()
        assertThat(gifText).isEmpty()
        // The empty box was not rewritten by the extra press.
        verify(exactly = 2) { gifInput.setText(any<CharSequence>()) }
    }

    /** A text box whose content follows setText, for the managers' own fields. */
    private fun statefulBox(initial: String): Pair<EditText, () -> String> {
        var text = initial
        val box = mockk<EditText>(relaxed = true)
        every { box.text } answers { editable(text) }
        every { box.setText(any<CharSequence>()) } answers { text = firstArg<CharSequence>().toString() }
        return box to { text }
    }

    /** v2.0 audit M-36: every inline field's backspace took half of an emoji's surrogate pair. */
    @Test
    fun inlineSearchAndTagBackspaceRemovesWholeSurrogatePair() {
        val typed = "cat\uD83D\uDE00"

        openGifPane()
        gifText = typed
        receiver.backspaceGifSearch()
        assertThat(gifText).isEqualTo("cat")

        val (emojiBox, emojiText) = statefulBox(typed)
        val emoji = objenesis.newInstance(EmojiSearchManager::class.java)
        emoji.setField("searchInput", emojiBox)
        emoji.backspaceSearch()
        assertThat(emojiText()).isEqualTo("cat")

        val clipboard = objenesis.newInstance(ClipboardManager::class.java)
        val (tagBox, tagText) = statefulBox(typed)
        clipboard.setField("tagEditText", tagBox)
        clipboard.backspaceFromTag()
        assertThat(tagText()).isEqualTo("cat")

        val searchBox = mockk<android.widget.TextView>(relaxed = true)
        var searchText = typed
        every { searchBox.text } answers { searchText }
        every { searchBox.text = any() } answers { searchText = firstArg<CharSequence>().toString() }
        clipboard.setField("clipboardSearchBox", searchBox)
        clipboard.setField("clipboardHistoryView", mockk<ClipboardHistoryView>(relaxed = true))
        clipboard.deleteFromSearch()
        assertThat(searchText).isEqualTo("cat")
    }

    /** Closing the GIF pane ends its routing: typing no longer lands in the detached box. */
    @Test
    fun afterTheGifPaneClosesItsSearchBoxTakesNoTyping() {
        openGifPane()
        receiver.handle_event_key(KeyValue.Event.SWITCH_BACK_GIF)
        assertThat(receiver.isGifPaneOpen()).isFalse()
        receiver.appendToGifSearch("x")
        receiver.backspaceGifSearch()
        assertThat(receiver.inlineFieldState(InlineField.GIF_SEARCH)).isNull()
        assertThat(receiver.replaceInInlineField(InlineField.GIF_SEARCH, 0, 0, "x")).isFalse()
        verify(exactly = 0) { gifInput.setText(any<CharSequence>()) }
    }

    /** The swipe pipeline sees the GIF box as append-only: its text with the caret at the end. */
    @Test
    fun theGifSearchBoxIsAnAppendOnlyFieldForSwipes() {
        openGifPane()
        gifText = "funny "
        val state = receiver.inlineFieldState(InlineField.GIF_SEARCH)!!
        assertThat(state.text).isEqualTo("funny ")
        assertThat(state.selectionStart).isEqualTo(6)
        assertThat(state.selectionEnd).isEqualTo(6)

        // Replacing the tail (a swipe's word) works...
        assertThat(receiver.replaceInInlineField(InlineField.GIF_SEARCH, 6, 6, "cat")).isTrue()
        assertThat(gifText).isEqualTo("funny cat")
        assertThat(gifCaret).isEqualTo(9)
        // ...a range that does not end at the box's end is refused and changes nothing.
        assertThat(receiver.replaceInInlineField(InlineField.GIF_SEARCH, 0, 5, "silly")).isFalse()
        assertThat(gifText).isEqualTo("funny cat")
    }

    // ── Emoji search box through InlineField ────────────────────────────────────────────

    @Test
    fun theEmojiSearchBoxIsOnlyAFieldWhileTheEmojiPaneIsOpen() {
        val emoji = mockk<EmojiSearchManager>(relaxed = true)
        var open = false
        every { emoji.isEmojiPaneOpen() } answers { open }
        val state = InlineFieldState("smi", 3, 3, 7L)
        every { emoji.searchFieldState() } returns state
        every { emoji.replaceSearchText(0, 3, "smile") } returns true
        receiver.setEmojiSearchManager(emoji)

        assertThat(receiver.isEmojiPaneOpen()).isFalse()
        assertThat(receiver.inlineFieldState(InlineField.EMOJI_SEARCH)).isNull()
        assertThat(receiver.replaceInInlineField(InlineField.EMOJI_SEARCH, 0, 3, "smile")).isFalse()
        verify(exactly = 0) { emoji.replaceSearchText(any(), any(), any()) }

        open = true
        assertThat(receiver.isEmojiPaneOpen()).isTrue()
        assertThat(receiver.inlineFieldState(InlineField.EMOJI_SEARCH)).isEqualTo(state)
        assertThat(receiver.replaceInInlineField(InlineField.EMOJI_SEARCH, 0, 3, "smile")).isTrue()
    }

    @Test
    fun withoutAnEmojiSearchManagerTheEmojiRoutesAreInert() {
        assertThat(receiver.isEmojiPaneOpen()).isFalse()
        assertThat(receiver.inlineFieldState(InlineField.EMOJI_SEARCH)).isNull()
        assertThat(receiver.replaceInInlineField(InlineField.EMOJI_SEARCH, 0, 0, "x")).isFalse()
        receiver.appendToEmojiSearch("x") // no manager: nothing to crash on
        receiver.backspaceEmojiSearch()
    }

    // ── Swipe / autocorrect undo bookkeeping ────────────────────────────────────────────

    /** A tapped character ends "the last input was a swipe", so backspace no longer undoes a swipe. */
    @Test
    fun typedTextEndsTheSwipeStateAndReachesTheService() {
        tracker.setWasLastInputSwipe(true)
        assertThat(receiver.wasLastInputSwipe()).isTrue()
        receiver.handle_text_typed("a")
        assertThat(receiver.wasLastInputSwipe()).isFalse()
        verify(exactly = 1) { inputCoordinator.resetSwipeData() }
        verify(exactly = 1) { service.cancelContinuousSwipe() }
        verify(exactly = 1) { service.handleRegularTyping("a") }
    }

    /** Clearing the swipe undo drops the swipe flag and the auto-inserted word, not autocorrect's. */
    @Test
    fun clearingTheSwipeUndoLeavesTheAutocorrectUndoAlone() {
        tracker.setWasLastInputSwipe(true)
        tracker.setLastAutoInsertedWord("hello")
        tracker.setLastAutocorrectOriginalWord("helo")
        tracker.setLastCommitSource(PredictionSource.AUTOCORRECT)
        assertThat(receiver.getLastAutoInsertedWord()).isEqualTo("hello")
        assertThat(receiver.getLastAutocorrectOriginalWord()).isEqualTo("helo")

        receiver.clearSwipeUndoState()
        assertThat(receiver.wasLastInputSwipe()).isFalse()
        assertThat(receiver.getLastAutoInsertedWord()).isNull()
        assertThat(receiver.getLastAutocorrectOriginalWord()).isEqualTo("helo")
        verify(exactly = 1) { inputCoordinator.resetSwipeData() }
    }

    /** Clearing the autocorrect undo drops its original and the auto-inserted word, not the swipe flag. */
    @Test
    fun clearingTheAutocorrectUndoLeavesTheSwipeFlagAlone() {
        tracker.setWasLastInputSwipe(true)
        tracker.setLastAutoInsertedWord("hello")
        tracker.setLastAutocorrectOriginalWord("helo")
        tracker.setLastCommitSource(PredictionSource.AUTOCORRECT)

        receiver.clearAutocorrectUndoState()
        assertThat(receiver.getLastAutocorrectOriginalWord()).isNull()
        assertThat(receiver.getLastAutoInsertedWord()).isNull()
        assertThat(receiver.wasLastInputSwipe()).isTrue()
    }

    /** Backspace offers the autocorrect undo only while the autocorrect is still the last commit. */
    @Test
    fun theAutocorrectUndoIsOfferedOnlyWhileItIsTheLastCommit() {
        tracker.setLastAutocorrectOriginalWord("teh")
        tracker.setLastCommitSource(PredictionSource.AUTOCORRECT)
        assertThat(receiver.getLastAutocorrectOriginalWord()).isEqualTo("teh")
        tracker.setLastCommitSource(PredictionSource.USER_TYPED_TAP)
        assertThat(receiver.getLastAutocorrectOriginalWord()).isNull()
    }

    // ── GIF delivery fallbacks (#149) ───────────────────────────────────────────────────

    private fun gif(url: String?, fullPath: String = "gifs/full/a.webp"): Gif = mockk<Gif>(relaxed = true).also {
        every { it.getGiphyUrl() } returns url
        every { it.getFullPath() } returns fullPath
        every { it.getDisplayName() } returns "a cat"
    }

    private fun systemClipboard(): android.content.ClipboardManager {
        val cm = mockk<android.content.ClipboardManager>(relaxed = true)
        every { context.getSystemService(Context.CLIPBOARD_SERVICE) } returns cm
        return cm
    }

    /**
     * No editor connection and no local media: the URL goes to the clipboard with a bar message,
     * and a dismissable bar prompt is left alone (nothing was written to the editor).
     */
    @Test
    fun withoutAnEditorTheGifUrlIsCopiedAndTheBarSaysSo() {
        every { service.currentInputConnection } returns null
        every { context.filesDir } returns tmp.root
        every { context.getString(R.string.gif_msg_url_copied) } returns "URL copied"
        val cm = systemClipboard()
        mockkStatic(ClipData::class)
        val clip = mockk<ClipData>()
        every { ClipData.newPlainText("GIF URL", "https://media.giphy.com/media/AbC/giphy.gif") } returns clip

        receiver.insertGif(gif("https://media.giphy.com/media/AbC/giphy.gif"))

        verify(exactly = 1) { cm.setPrimaryClip(clip) }
        verify(exactly = 1) { service.showSuggestionBarMessage("URL copied") }
        verify(exactly = 0) { service.handleNonTextInput() }
    }

    /** Local media but an editor that takes no images (stub SDK 0 < 25): the GIF file is copied. */
    @Test
    fun localMediaTheEditorCannotTakeIsCopiedAsTheGifFile() {
        every { service.currentInputConnection } returns null
        every { context.filesDir } returns tmp.root
        every { context.packageName } returns "tribixbite.cleverkeys"
        every { context.getString(R.string.gif_msg_gif_copied) } returns "GIF copied"
        val media = java.io.File(tmp.root, "gifs/full/a.webp").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(64) { 1 }) }
        val cm = systemClipboard()
        val uri = mockk<Uri>()
        mockkStatic(FileProvider::class)
        every { FileProvider.getUriForFile(context, "tribixbite.cleverkeys.fileprovider", media) } returns uri
        mockkStatic(ClipData::class)
        val clip = mockk<ClipData>()
        every { ClipData.newUri(any(), "a cat", uri) } returns clip

        receiver.insertGif(gif(url = null))

        verify(exactly = 1) { cm.setPrimaryClip(clip) }
        verify(exactly = 1) { service.showSuggestionBarMessage("GIF copied") }
        verify(exactly = 0) { service.handleNonTextInput() }
    }

    /** A URL written into the editor is an edit: the dismissable bar prompt ends first. */
    @Test
    fun aGifUrlWrittenToTheEditorEndsTheBarPromptFirst() {
        val ic = mockk<InputConnection>(relaxed = true)
        every { service.currentInputConnection } returns ic
        every { service.currentInputEditorInfo } returns null
        every { context.filesDir } returns tmp.root
        val url = "https://media.giphy.com/media/AbC/giphy.gif"

        receiver.insertGif(gif(url))

        io.mockk.verifyOrder {
            service.handleNonTextInput()
            ic.commitText(url, 1)
        }
    }

    /** A zero-byte media file (an interrupted import) counts as no media. */
    @Test
    fun anEmptyMediaFileIsNotOfferedAsTheGif() {
        every { service.currentInputConnection } returns null
        every { context.filesDir } returns tmp.root
        java.io.File(tmp.root, "gifs/full/a.webp").apply { parentFile!!.mkdirs(); writeBytes(ByteArray(0)) }
        every { context.getString(R.string.gif_msg_media_unavailable) } returns "unavailable"
        // Stubbed so a regression that offers the empty file fails on the assertion below instead
        // of running androidx's real path-strategy parse over relaxed mocks (it never ends).
        mockkStatic(FileProvider::class)
        every { FileProvider.getUriForFile(any(), any(), any()) } returns mockk()
        systemClipboard()

        receiver.insertGif(gif(url = null))

        verify(exactly = 0) { FileProvider.getUriForFile(any(), any(), any()) }
        verify(exactly = 1) { service.showSuggestionBarMessage("unavailable") }
    }

    // ── Plumbing ────────────────────────────────────────────────────────────────────────

    private fun Any.setField(name: String, value: Any?) {
        val field = javaClass.getDeclaredField(name)
        field.isAccessible = true
        field.set(this, value)
    }
}
