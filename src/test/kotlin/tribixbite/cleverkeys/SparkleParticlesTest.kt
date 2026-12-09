package tribixbite.cleverkeys

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

/**
 * The sparkle particles moved out of `Keyboard2View.drawSwipeTrail` into [SparkleParticles] when
 * they stopped being blurred circles (GPU cache fill, 2026-12-09). Their placement, size and alpha
 * must be exactly what the trail drew before, so the look does not change.
 */
class SparkleParticlesTest {

    /** The loop body as it stood in Keyboard2View before the move (git 1e051eb53). */
    private fun original(i: Int, j: Int, time: Long): FloatArray {
        val maxSpread = 40
        val posSeed = (i * 31337) + (j * 719)
        val rX = ((posSeed % 200) - 100) / 100f
        val rY = (((posSeed / 100) % 200) - 100) / 100f
        val offsetX = rX * abs(rX) * maxSpread
        val offsetY = rY * abs(rY) * maxSpread
        val distFactor = (abs(rX) + abs(rY)) / 2f
        val pulseSpeed = 0.002f
        val pulsePhase = (i * 5 + j * 100).toFloat()
        val pulse = (sin(time * pulseSpeed + pulsePhase) + 1f) / 2f
        val baseSize = 2.8f * (1f - distFactor * 0.8f)
        val size = (baseSize * (0.7f + pulse * 0.6f)).coerceAtLeast(0.5f)
        val baseAlpha = 220 * (1f - distFactor)
        val alpha = (baseAlpha * (0.5f + pulse * 0.5f)).toInt().coerceIn(0, 255)
        return floatArrayOf(offsetX, offsetY, size, alpha.toFloat())
    }

    @Test
    fun particlesMatchTheTrailAsDrawnBefore() {
        val out = SparkleParticles.Particle()
        for (time in longArrayOf(0L, 1_234L, 1_765_000_000_000L)) {
            for (i in 0 until 300) {
                for (j in 0 until SparkleParticles.PER_POINT) {
                    val want = original(i, j, time)
                    SparkleParticles.particle(i, j, time, out)
                    val at = "i=$i j=$j t=$time"
                    assertEquals("dx $at", want[0], out.dx, 0f)
                    assertEquals("dy $at", want[1], out.dy, 0f)
                    assertEquals("radius $at", want[2], out.radius, 0f)
                    assertEquals("alpha $at", want[3].toInt(), out.alpha)
                }
            }
        }
    }

    @Test
    fun radiusNeverExceedsTheSpriteCore() {
        // The sprite is rendered at MAX_CORE_RADIUS and only ever scaled DOWN: a particle larger
        // than the core would be drawn from an upscaled, blurrier bitmap.
        val out = SparkleParticles.Particle()
        for (t in 0L until 6_000L step 7L) {
            for (i in 0 until 120) for (j in 0 until SparkleParticles.PER_POINT) {
                SparkleParticles.particle(i, j, t, out)
                assertTrue("radius ${out.radius}", out.radius in 0.5f..SparkleParticles.MAX_CORE_RADIUS)
                assertTrue("alpha ${out.alpha}", out.alpha in 0..255)
            }
        }
    }

    @Test
    fun drawExtentKeepsTheHaloInProportion() {
        val glow = 6.75f
        // A full-size particle is the sprite at 1:1: core plus the whole halo.
        assertEquals(
            SparkleParticles.MAX_CORE_RADIUS + glow,
            SparkleParticles.drawHalfExtent(SparkleParticles.MAX_CORE_RADIUS, glow), 1e-5f,
        )
        // Half the core, half the square.
        assertEquals(
            (SparkleParticles.MAX_CORE_RADIUS + glow) / 2f,
            SparkleParticles.drawHalfExtent(SparkleParticles.MAX_CORE_RADIUS / 2f, glow), 1e-5f,
        )
    }
}

/** The trail halo that replaced the blur mask filter (GPU cache fill, 2026-12-09). */
class TrailGlowTest {

    @Test
    fun outermostPassSpansTheWholeGlowRadius() {
        // The old SOLID blur reached glowRadius beyond the stroke on each side.
        assertEquals(8f + 2f * 6.75f, TrailGlow.passWidth(8f, 6.75f, TrailGlow.PASSES), 1e-5f)
    }

    @Test
    fun passesWidenOutwardsAndAllExceedTheCore() {
        var last = 8f
        for (k in 1..TrailGlow.PASSES) {
            val w = TrailGlow.passWidth(8f, 6.75f, k)
            assertTrue("pass $k width $w", w > last)
            last = w
        }
    }

    @Test
    fun haloBuildsTowardsTheCoreAndStaysVisibleAtTheEdge() {
        // Outermost ring is the faintest, each ring inwards stronger, all below the trail itself.
        val rings = (TrailGlow.PASSES downTo 1).map { TrailGlow.passAlpha(220, it) }
        assertTrue("edge alpha ${rings.first()}", rings.first() in 20..60)
        for (i in 1 until rings.size) assertTrue("rings $rings", rings[i] > rings[i - 1])
        assertTrue("inner ring ${rings.last()} under the core", rings.last() < 220)
        // The innermost ring has the cover four overlapping 16 % strokes used to build.
        assertEquals((220 * (1 - Math.pow(0.84, 4.0))).toInt(), rings.last())
        assertEquals(1, TrailGlow.passAlpha(0, 1))
    }
}
