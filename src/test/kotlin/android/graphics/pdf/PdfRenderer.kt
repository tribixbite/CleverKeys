package android.graphics.pdf

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.os.ParcelFileDescriptor

/**
 * Test-classpath replacement for the SDK stub `android.graphics.pdf.PdfRenderer`, whose
 * constructor throws `RuntimeException("Stub!")` in `android.jar` even under `mockkConstructor`
 * (which still runs it). The constructor here does nothing and every other member throws like
 * the stub, so a test must say what the renderer does (`mockkConstructor(PdfRenderer::class)`).
 */
class PdfRenderer(@Suppress("UNUSED_PARAMETER") fileDescriptor: ParcelFileDescriptor) : AutoCloseable {
    fun getPageCount(): Int = throw RuntimeException("Stub!")
    fun openPage(@Suppress("UNUSED_PARAMETER") index: Int): Page = throw RuntimeException("Stub!")
    override fun close(): Unit = throw RuntimeException("Stub!")

    class Page private constructor() : AutoCloseable {
        fun getWidth(): Int = throw RuntimeException("Stub!")
        fun getHeight(): Int = throw RuntimeException("Stub!")

        @Suppress("UNUSED_PARAMETER")
        fun render(destination: Bitmap, destClip: Rect?, transform: Matrix?, renderMode: Int): Unit =
            throw RuntimeException("Stub!")

        override fun close(): Unit = throw RuntimeException("Stub!")

        companion object {
            const val RENDER_MODE_FOR_DISPLAY = 1
        }
    }
}
