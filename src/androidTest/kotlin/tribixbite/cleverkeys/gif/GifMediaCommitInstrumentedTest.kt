package tribixbite.cleverkeys.gif

import android.content.Context
import android.net.Uri
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.EditText
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * A GIF tap's `commitContent` against a real editor (coverage audit 2026-12-09 row 4): an
 * EditText that declares `image/webp` the way messaging apps do (`EditorInfoCompat` content MIME
 * types plus an `InputConnectionCompat` listener) receives what [GifMediaCommit.commit] offers.
 *
 * Pinned:
 *  - the URI is a content URI of the app's FileProvider (`<package>.fileprovider`) for a file
 *    under `gifs/full/` (the path `res/xml/gif_file_paths.xml` must expose), and its bytes are
 *    the stored animation's;
 *  - the description says `image/webp` and the call carries the read grant flag, without which
 *    the receiving app cannot open the URI;
 *  - an editor that refuses returns false, which is what makes the receiver fall back to the URL
 *    text or the clipboard (that ladder: `GifInsertCommitContentTest`, mock tier);
 *  - a file the FileProvider does not expose is a refusal, not a crash in the keyboard.
 */
@RunWith(AndroidJUnit4::class)
class GifMediaCommitInstrumentedTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val gif = Gif(id = 990_001, width = 1, height = 1, searchText = "commit test")
    private lateinit var media: File
    private val payload = byteArrayOf(0x52, 0x49, 0x46, 0x46, 0x10, 0x20, 0x30, 0x40)

    /** What the editor's listener saw. */
    private data class Received(val uri: Uri, val mime: String, val flags: Int, val bytes: ByteArray?)

    /** An editor declaring image/webp, recording what it is offered and answering [accept]. */
    private inner class WebpEditor(private val accept: Boolean) : EditText(context) {
        val received = mutableListOf<Received>()

        @Suppress("DEPRECATION") // createWrapper: the listener form messaging apps still ship
        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
            val base = super.onCreateInputConnection(outAttrs)!!
            EditorInfoCompat.setContentMimeTypes(outAttrs, arrayOf(GifInsertPolicy.MIME_WEBP))
            return InputConnectionCompat.createWrapper(base, outAttrs) { info, flags, _ ->
                // Same process as the provider: the bytes are readable without the grant, so
                // reading them checks the URI resolves to the stored file.
                val bytes = context.contentResolver.openInputStream(info.contentUri)?.use { it.readBytes() }
                received += Received(info.contentUri, info.description.getMimeType(0), flags, bytes)
                accept
            }
        }
    }

    @Before
    fun setUp() {
        media = File(context.filesDir, gif.getFullPath()).apply {
            parentFile!!.mkdirs()
            writeBytes(payload)
        }
    }

    @After
    fun tearDown() {
        media.delete()
    }

    /** The editor's InputConnection and EditorInfo, made on the main thread. */
    private fun connect(editor: () -> WebpEditor): Triple<WebpEditor, InputConnection, EditorInfo> {
        lateinit var result: Triple<WebpEditor, InputConnection, EditorInfo>
        instrumentation.runOnMainSync {
            val view = editor()
            val info = EditorInfo()
            result = Triple(view, view.onCreateInputConnection(info), info)
        }
        return result
    }

    @Test
    fun anEditorTakingWebpReceivesTheStoredAnimationWithAReadGrant() {
        val (editor, ic, info) = connect { WebpEditor(accept = true) }
        assertTrue(
            "the test editor must declare image/webp, or the receiver would never offer media",
            GifInsertPolicy.editorAcceptsMime(EditorInfoCompat.getContentMimeTypes(info), GifInsertPolicy.MIME_WEBP)
        )

        val committed = GifMediaCommit.commit(context, media, gif.getDisplayName(), ic, info)

        assertTrue("an editor that accepts must report the commit", committed)
        assertEquals(1, editor.received.size)
        val got = editor.received.single()
        assertEquals("content", got.uri.scheme)
        assertEquals("${context.packageName}.fileprovider", got.uri.authority)
        assertEquals(GifInsertPolicy.MIME_WEBP, got.mime)
        assertTrue(
            "the read grant flag must be set (flags=${got.flags})",
            (got.flags and InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION) != 0
        )
        assertArrayEquals("the URI must open the stored animation", payload, got.bytes)
    }

    @Test
    fun anEditorRefusingTheMediaIsReportedSoTheReceiverFallsBack() {
        val (editor, ic, info) = connect { WebpEditor(accept = false) }

        val committed = GifMediaCommit.commit(context, media, gif.getDisplayName(), ic, info)

        assertFalse(committed)
        assertEquals("the editor was still offered the media once", 1, editor.received.size)
    }

    @Test
    fun aFileTheProviderDoesNotExposeIsARefusalNotACrash() {
        val (editor, ic, info) = connect { WebpEditor(accept = true) }
        val outside = File(context.filesDir, "not_shared_${System.nanoTime()}.webp").apply { writeBytes(payload) }
        try {
            assertFalse(GifMediaCommit.commit(context, outside, "x", ic, info))
            assertTrue("nothing may reach the editor", editor.received.isEmpty())
        } finally {
            outside.delete()
        }
    }
}
