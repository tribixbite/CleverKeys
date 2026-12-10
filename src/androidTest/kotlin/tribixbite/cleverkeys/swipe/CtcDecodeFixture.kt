package tribixbite.cleverkeys.swipe

import android.content.Context
import android.graphics.PointF
import android.os.Handler
import android.os.Looper
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import tribixbite.cleverkeys.KeyValue
import tribixbite.cleverkeys.KeyboardData
import tribixbite.cleverkeys.PredictionResult
import tribixbite.cleverkeys.a11y.KeyboardGeometry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A synthetic word swipe decoded by a [CtcEngineAdapter] on a device, without the keyboard view:
 * the layout from the app's raw resources, a 1080 × 640 frame, and a trace through the word's key
 * centres (12 points of 16 ms per segment). Extracted from `CtcImportedPackInstrumentedTest`
 * (2026-12-10) when `memory.CtcSessionReleaseInstrumentedTest` needed the same decode.
 */
internal object CtcDecodeFixture {

    const val FRAME_WIDTH_PX = 1080f
    const val FRAME_HEIGHT_PX = 640f

    /** The keyboard layout raw resource [name] (e.g. `latn_qwerty_us`) of the app under test. */
    fun loadLayout(context: Context, name: String): KeyboardData {
        val id = context.resources.getIdentifier(name, "raw", context.packageName)
        assertTrue("layout resource missing: $name", id != 0)
        return KeyboardData.load(context.resources, id)
            ?: throw AssertionError("layout failed to parse: $name")
    }

    /** The layout spread over the fixed frame. */
    fun paramsFor(kd: KeyboardData) = KeyboardGeometry.Params(
        keyWidth = FRAME_WIDTH_PX / kd.keysWidth,
        rowHeight = FRAME_HEIGHT_PX / kd.keysHeight,
        marginTop = 0f,
        marginLeft = 0f,
    )

    /** Points and timestamps through the centres of [word]'s keys. */
    fun traceFor(kd: KeyboardData, params: KeyboardGeometry.Params, word: String): Pair<List<PointF>, List<Long>> {
        val rects = KeyboardGeometry.computeKeyRects(kd, params)
        val centers = word.map { wanted ->
            val rect = rects.firstOrNull {
                it.kv.getKind() == KeyValue.Kind.Char && it.kv.getChar().lowercaseChar() == wanted
            } ?: throw AssertionError("layout has no centre key for $wanted")
            PointF((rect.bounds.left + rect.bounds.right) / 2f, (rect.bounds.top + rect.bounds.bottom) / 2f)
        }
        val points = ArrayList<PointF>()
        val times = ArrayList<Long>()
        var time = 0L
        for (index in 0 until centers.lastIndex) {
            val start = centers[index]
            val end = centers[index + 1]
            repeat(12) { step ->
                val fraction = step / 12f
                points.add(PointF(start.x + (end.x - start.x) * fraction, start.y + (end.y - start.y) * fraction))
                times.add(time)
                time += 16L
            }
        }
        points.add(centers.last())
        times.add(time)
        return points to times
    }

    /**
     * Decodes [word]'s trace on [adapter] (posted on the main thread, as the keyboard does) and
     * waits up to 60 s for the result. Fails when the decode handed the trace to the geometric
     * fallback or delivered nothing.
     */
    fun decodeBlocking(
        adapter: CtcEngineAdapter,
        kd: KeyboardData,
        word: String,
        language: String,
        secondaryLanguage: String? = null,
    ): PredictionResult {
        val params = paramsFor(kd)
        val (path, times) = traceFor(kd, params, word)
        val latch = CountDownLatch(1)
        var result: PredictionResult? = null
        var failed = false
        Handler(Looper.getMainLooper()).post {
            adapter.decodeAsync(
                keyboard = kd,
                params = params,
                frameWidthPx = FRAME_WIDTH_PX,
                frameHeightPx = FRAME_HEIGHT_PX,
                swipePath = path,
                timestamps = times,
                language = language,
                secondaryLanguage = secondaryLanguage,
                onDecodeFailure = { failed = true; latch.countDown() },
                onResult = { result = it; latch.countDown() },
            )
        }
        assertTrue("decode timed out", latch.await(60, TimeUnit.SECONDS))
        assertFalse("CTC handed the fixture trace to geometric fallback", failed)
        return result ?: throw AssertionError("decode completed without a result")
    }
}
