package tribixbite.cleverkeys

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.util.Log
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.prefs.ConfigSnapshot

/**
 * Android 17 memory plan, test F1 (2026-12-10): the draw operations of one swipe-trail frame, the
 * guard for the 2026-12-09 GPU-cache finding (`TrailGlow` KDoc: a `BlurMaskFilter` path and a long
 * stroked `Path` each render through a GPU mask the size of the path's bounds, a new size every
 * frame; the sparkle particles drew one blurred circle each). A frame must be:
 *  - exactly one `saveLayer` of the whole view (a fixed size, so its render target is reused),
 *    restored once;
 *  - the trail as line SEGMENTS: one `drawLines` for the core plus one per halo ring
 *    ([TrailGlow.PASSES]) for glow and sparkle, one for solid;
 *  - never a `drawPath`, `drawCircle` or `drawOval`;
 *  - sparkle particles as bitmap blits of the pre-blurred sprite, [SparkleParticles.PER_POINT]
 *    per trail point.
 * A paint carrying a mask filter cannot even be set up here: the test-classpath `Paint` has no
 * `setMaskFilter`, so a draw path that sets one fails with NoSuchMethodError (and
 * `PerFrameBlurDriftTest` bans constructing one outside the sprite).
 *
 * Mock tier: an Objenesis-built [Keyboard2View] spy with the trail fields seeded (field
 * initialisers do not run), a relaxed MockK [Canvas] recording the calls.
 */
class SwipeTrailDrawOpsTest {

    private val width = 1080
    private val height = 700
    private lateinit var view: Keyboard2View
    private lateinit var canvas: Canvas
    private val sprite = mockk<Bitmap>(relaxed = true)

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        view = spyk(ObjenesisStd().newInstance(Keyboard2View::class.java))
        every { view.width } returns width
        every { view.height } returns height
        canvas = mockk(relaxed = true)
    }

    @After
    fun tearDown() = unmockkAll()

    private fun field(name: String) =
        Keyboard2View::class.java.getDeclaredField(name).apply { isAccessible = true }

    /** The trail fields as `initSwipeTrailPaint` leaves them for [glowRadius] (0 = no halo). */
    private fun seed(alpha: Int, glowRadius: Float) {
        field("_swipeTrailPaint").set(view, Paint().apply { color = 0xFF4FC3F7.toInt(); this.alpha = alpha; strokeWidth = 8f })
        field("_trailGlowPaint").set(view, Paint(Paint.ANTI_ALIAS_FLAG))
        field("_trailGlowRadius").setFloat(view, glowRadius)
        field("_trailSegments").set(view, FloatArray(256))
        field("_sparklePaint").set(view, Paint())
        field("_sparkleDst").set(view, RectF())
        field("_sparkleParticle").set(view, SparkleParticles.Particle())
        // A sprite already built for this radius, so get() hands it out without Bitmap.createBitmap.
        field("_sparkleSprite").set(view, SparkleSprite().also { s ->
            SparkleSprite::class.java.getDeclaredField("bitmap").apply { isAccessible = true }.set(s, sprite)
            SparkleSprite::class.java.getDeclaredField("builtForGlow").apply { isAccessible = true }.setFloat(s, glowRadius)
        })
    }

    private fun drawFrame(effect: String, points: Int) {
        val snap = mockk<ConfigSnapshot>()
        every { snap.swipe_trail_effect } returns effect
        every { snap.swipe_trail_enabled } returns true
        val path = (0 until points).map { PointF(100f + it * 9f, 300f + (it % 7) * 5f) }
        Keyboard2View::class.java
            .getDeclaredMethod("drawSwipeTrail", Canvas::class.java, ConfigSnapshot::class.java, List::class.java)
            .apply { isAccessible = true }
            .invoke(view, canvas, snap, path)
    }

    private fun verifyNoMaskedShapes() {
        verify(exactly = 0) { canvas.drawPath(any(), any()) }
        verify(exactly = 0) { canvas.drawCircle(any(), any(), any(), any()) }
        verify(exactly = 0) { canvas.drawOval(any<RectF>(), any()) }
    }

    private fun verifyOneFullViewLayer() {
        verify(exactly = 1) { canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null) }
        verify(exactly = 1) { canvas.restoreToCount(any()) }
    }

    @Test
    fun aGlowFrameIsOneLayerOfSegmentsWithItsHaloRings() {
        seed(alpha = 240, glowRadius = 9f)
        drawFrame("glow", points = 120)
        verifyOneFullViewLayer()
        verify(exactly = TrailGlow.PASSES + 1) { canvas.drawLines(any(), 0, 119 * 4, any()) }
        verify(exactly = 0) { canvas.drawBitmap(any(), any<android.graphics.Rect>(), any<RectF>(), any()) }
        verifyNoMaskedShapes()
    }

    @Test
    fun aSparkleFrameBlitsTheSpriteForEveryParticle() {
        seed(alpha = 220, glowRadius = 9f)
        drawFrame("sparkle", points = 200)
        verifyOneFullViewLayer()
        verify(exactly = TrailGlow.PASSES + 1) { canvas.drawLines(any(), 0, 199 * 4, any()) }
        verify(exactly = 200 * SparkleParticles.PER_POINT) { canvas.drawBitmap(sprite, null, any<RectF>(), any()) }
        verifyNoMaskedShapes()
    }

    @Test
    fun aSolidFrameIsOneLayerAndOneSegmentBatch() {
        seed(alpha = 255, glowRadius = 0f)
        drawFrame("solid", points = 50)
        verifyOneFullViewLayer()
        verify(exactly = 1) { canvas.drawLines(any(), 0, 49 * 4, any()) }
        verifyNoMaskedShapes()
    }

    @Test
    fun theLayerIsTheViewSizeHoweverLongTheSwipe() {
        // The bug grew a mask with the path's bounds; the layer must not follow the path.
        seed(alpha = 240, glowRadius = 9f)
        for (points in intArrayOf(2, 40, 400)) drawFrame("glow", points)
        verify(exactly = 3) { canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null) }
        verify(exactly = 3) { canvas.saveLayer(any(), any(), any(), any(), any()) }
    }

    @Test
    fun aNoneTrailDrawsNothing() {
        seed(alpha = 0, glowRadius = 0f)
        drawFrame("none", points = 50)
        verify(exactly = 0) { canvas.saveLayer(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { canvas.drawLines(any(), any(), any(), any()) }
    }

    /**
     * Audit 2026-12-24, L-6: per-frame garbage of a word swipe. The rainbow trail made a new HSV
     * array each frame, and the draw copied the whole path although it only reads it.
     */
    @Test
    fun rainbowTrailReusesHsvBufferAndReadsZeroCopyPathView() {
        seed(alpha = 200, glowRadius = 9f)
        mockkStatic(android.graphics.Color::class)
        val buffers = mutableListOf<FloatArray>()
        every { android.graphics.Color.HSVToColor(any<Int>(), any<FloatArray>()) } answers {
            buffers += secondArg<FloatArray>()
            0xC8FF0000.toInt()
        }
        drawFrame("rainbow", points = 20)
        drawFrame("rainbow", points = 40)
        assertWithMessage("frames drawn").that(buffers).hasSize(2)
        assertWithMessage("one HSV buffer for all frames").that(buffers[1]).isSameInstanceAs(buffers[0])

        val recognizer = tribixbite.cleverkeys.ImprovedSwipeGestureRecognizer()
        assertWithMessage("the path view is the recognizer's own list, not a copy")
            .that(recognizer.getSwipePathView()).isSameInstanceAs(recognizer.getSwipePathView())
        val source = KotlinSourceScan.stripComments(java.io.File(KotlinSourceScan.sourceRoot, "Keyboard2View.kt").readText())
        assertWithMessage("the live trail draws from the view")
            .that(source).contains("drawSwipeTrail(canvas, snap, _swipeRecognizer!!.getSwipePathView())")
    }
}
