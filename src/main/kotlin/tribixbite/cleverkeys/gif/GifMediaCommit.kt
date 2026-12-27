package tribixbite.cleverkeys.gif

import android.content.ClipDescription
import android.content.Context
import android.os.Build
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import java.io.File

/**
 * Commits a stored animated WebP to the editor through `commitContent`: what a GIF tap does in an
 * editor that declares `image/webp` (or an `image` wildcard) on API 25+ ([GifInsertPolicy.Action.COMMIT_MEDIA]).
 *
 * Moved out of `KeyboardReceiver.insertGif` (coverage audit 2026-12-09 row 4) so the commit itself
 * runs in an instrumented test against a real editor's InputConnection
 * (`GifMediaCommitInstrumentedTest`), and the receiver's fallback ladder around it in the mock tier
 * (`GifInsertCommitContentTest`).
 */
internal object GifMediaCommit {

    private const val TAG = "GifMediaCommit"

    /**
     * The platform API level [GifInsertPolicy.decide] is given. A seam, as in
     * `EditorSelectionReader.platformSdk`: android.jar stubs leave `Build.VERSION.SDK_INT` at 0,
     * and the JIT may fold a forced value, so host tests set this instead.
     */
    @Volatile
    internal var platformSdk: () -> Int = { Build.VERSION.SDK_INT }

    /** The FileProvider authority declared in AndroidManifest.xml (`${applicationId}.fileprovider`). */
    fun authority(context: Context): String = "${context.packageName}.fileprovider"

    /**
     * Offer [file] to the editor as [mimeType] content labelled [label], with a read grant on
     * its FileProvider URI. True when the editor took it; false when it refused, or when the URI
     * could not be made or the call threw (the caller then falls back to the URL or the clipboard).
     */
    fun commit(
        context: Context,
        file: File,
        label: String,
        ic: InputConnection,
        editorInfo: EditorInfo,
        mimeType: String = GifInsertPolicy.MIME_WEBP,
    ): Boolean =
        try {
            val contentUri = FileProvider.getUriForFile(context, authority(context), file)
            val description = ClipDescription(label, arrayOf(mimeType))
            val inputContentInfo = InputContentInfoCompat(contentUri, description, null)
            val committed = InputConnectionCompat.commitContent(
                ic, editorInfo, inputContentInfo, InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null
            )
            Log.d(TAG, "commitContent ($mimeType) result=$committed")
            committed
        } catch (e: Exception) {
            Log.w(TAG, "GIF commitContent failed: ${e.message}")
            false
        }
}
