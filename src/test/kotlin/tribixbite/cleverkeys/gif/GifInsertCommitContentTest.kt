package tribixbite.cleverkeys.gif

import android.content.ClipData
import android.content.Context
import android.net.Uri
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.CleverKeysService
import tribixbite.cleverkeys.KeyboardReceiver
import java.io.File

/**
 * The GIF tap on API 25+ in an editor that takes `image/webp` (coverage audit 2026-12-09 row 4):
 * `KeyboardReceiver.insertGif` offers the stored animation through `commitContent`
 * ([GifMediaCommit.commit]) and, when the editor refuses it at runtime, falls back to the URL text
 * or the clipboard. The decision table alone is `GifInsertPolicyTest`; `KeyboardReceiverPaneHostTest`
 * could only reach the below-API-25 outcomes, because android.jar's `SDK_INT` is 0 on the host.
 * Here the platform level comes from [GifMediaCommit.platformSdk] and the editor's MIME list from
 * `EditorInfoCompat`, so the media branch and its ladder run.
 *
 * The commit itself (FileProvider URI, MIME, read grant) runs against a real editor in
 * `GifMediaCommitInstrumentedTest`.
 */
class GifInsertCommitContentTest {

    private val objenesis = org.objenesis.ObjenesisStd()
    private val realSdk = GifMediaCommit.platformSdk

    private lateinit var root: File
    private lateinit var context: Context
    private lateinit var keyboard2: CleverKeysService
    private lateinit var ic: InputConnection
    private lateinit var editorInfo: EditorInfo
    private lateinit var clipboard: android.content.ClipboardManager
    private lateinit var receiver: KeyboardReceiver

    /** A GIF whose search text carries a Giphy id, so it has a URL. */
    private val withUrl = Gif(id = 4321, width = 1, height = 1, searchText = "happy dance gid:AbCdEf123")

    /** A GIF from a pack without ids: no URL. */
    private val withoutUrl = Gif(id = 4322, width = 1, height = 1, searchText = "happy dance")

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        root = File("build/test-work/gif-insert-commit").apply { deleteRecursively(); mkdirs() }
        clipboard = mockk(relaxed = true)
        context = mockk(relaxed = true)
        every { context.filesDir } returns root
        every { context.getSystemService(Context.CLIPBOARD_SERVICE) } returns clipboard
        keyboard2 = mockk(relaxed = true)
        ic = mockk(relaxed = true)
        editorInfo = mockk(relaxed = true)
        every { keyboard2.currentInputConnection } returns ic
        every { keyboard2.currentInputEditorInfo } returns editorInfo

        GifMediaCommit.platformSdk = { 34 }
        mockkStatic(EditorInfoCompat::class)
        every { EditorInfoCompat.getContentMimeTypes(editorInfo) } returns arrayOf("image/webp")
        mockkObject(GifMediaCommit)

        receiver = objenesis.newInstance(KeyboardReceiver::class.java)
        setField("context", context)
        setField("keyboard2", keyboard2)
    }

    @After
    fun tearDown() {
        unmockkAll()
        GifMediaCommit.platformSdk = realSdk
        root.deleteRecursively()
    }

    private fun setField(name: String, value: Any?) {
        KeyboardReceiver::class.java.getDeclaredField(name).apply { isAccessible = true }.set(receiver, value)
    }

    /** Store [gif]'s full animation where the receiver looks for it. */
    private fun storeMedia(gif: Gif): File =
        File(root, gif.getFullPath()).apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(0x52, 0x49, 0x46, 0x46)) }

    @Test
    fun anEditorTakingWebpGetsTheStoredAnimationAndNoText() {
        val media = storeMedia(withUrl)
        every { GifMediaCommit.commit(any(), any(), any(), any(), any()) } returns true

        receiver.insertGif(withUrl)

        verify(exactly = 1) { GifMediaCommit.commit(context, media, withUrl.getDisplayName(), ic, editorInfo) }
        verify(exactly = 0) { ic.commitText(any(), any()) }
        verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
        verify(exactly = 1) { keyboard2.handleNonTextInput() }
    }

    @Test
    fun anEditorThatRefusesTheMediaGetsTheUrlText() {
        storeMedia(withUrl)
        every { GifMediaCommit.commit(any(), any(), any(), any(), any()) } returns false

        receiver.insertGif(withUrl)

        verify(exactly = 1) { GifMediaCommit.commit(any(), any(), any(), any(), any()) }
        verify(exactly = 1) { ic.commitText("https://media.giphy.com/media/AbCdEf123/giphy.gif", 1) }
        verify(exactly = 0) { clipboard.setPrimaryClip(any()) }
    }

    @Test
    fun aRefusedGifWithoutAUrlGoesToTheClipboard() {
        val media = storeMedia(withoutUrl)
        every { GifMediaCommit.commit(any(), any(), any(), any(), any()) } returns false
        val uri = mockk<Uri>()
        val clip = mockk<ClipData>()
        mockkStatic(FileProvider::class)
        every { FileProvider.getUriForFile(context, any(), media) } returns uri
        mockkStatic(ClipData::class)
        every { ClipData.newUri(any(), any(), uri) } returns clip

        receiver.insertGif(withoutUrl)

        verify(exactly = 0) { ic.commitText(any(), any()) }
        verify(exactly = 1) { clipboard.setPrimaryClip(clip) }
    }

    @Test
    fun anEditorWithoutImageSupportGetsTheUrlWithoutACommitAttempt() {
        storeMedia(withUrl)
        every { EditorInfoCompat.getContentMimeTypes(editorInfo) } returns arrayOf("text/plain")

        receiver.insertGif(withUrl)

        verify(exactly = 0) { GifMediaCommit.commit(any(), any(), any(), any(), any()) }
        verify(exactly = 1) { ic.commitText("https://media.giphy.com/media/AbCdEf123/giphy.gif", 1) }
    }

    @Test
    fun belowApi25TheMediaIsNeverCommitted() {
        // commitContent does not exist before API 25 (InputConnectionCompat's pre-25 path needs
        // an editor-side compat listener most apps never install).
        GifMediaCommit.platformSdk = { 24 }
        storeMedia(withUrl)

        receiver.insertGif(withUrl)

        verify(exactly = 0) { GifMediaCommit.commit(any(), any(), any(), any(), any()) }
        verify(exactly = 1) { ic.commitText("https://media.giphy.com/media/AbCdEf123/giphy.gif", 1) }
    }

    @Test
    fun withoutTheStoredAnimationTheUrlIsCommitted() {
        // A thumbnails-only pack: nothing local to commit, whatever the editor takes.
        receiver.insertGif(withUrl)

        verify(exactly = 0) { GifMediaCommit.commit(any(), any(), any(), any(), any()) }
        verify(exactly = 1) { ic.commitText("https://media.giphy.com/media/AbCdEf123/giphy.gif", 1) }
    }
}
