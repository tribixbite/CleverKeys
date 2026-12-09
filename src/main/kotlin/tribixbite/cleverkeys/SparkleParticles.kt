package tribixbite.cleverkeys

import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sin

/**
 * The "sparkle" swipe trail's particles ("twinkly fairy dust"): three per trail point, placed
 * from the point's index so they stick to the trail, concentrated on it, pulsing in size and alpha.
 *
 * The particles used to be drawn as circles with the trail's own paint, which carries the glow's
 * [BlurMaskFilter]. On the GPU every blurred circle renders through its own offscreen mask, and
 * as the pulse changes the size every frame no mask is ever reused: 15 swipes left 6754 scratch
 * surfaces, ~199 MB, in HWUI's GPU cache (Pixel 8 Pro, 2026-12-09; the cache stops only at its
 * budget, ~193 MB on that screen), against 19 surfaces with the trail off. They are now one
 * pre-blurred sprite ([SparkleSprite]) drawn scaled with a paint that has no mask filter; the
 * trail line's own blur went the same way ([TrailGlow]).
 *
 * [particle] is pure so the placement is pinned by JVM tests; the view only draws.
 */
internal object SparkleParticles {

    /** Particles per trail point. */
    const val PER_POINT = 3

    /** How far, in px, a particle may sit from its point (heavily concentrated at the centre). */
    private const val MAX_SPREAD = 40f

    /** Largest core radius, px: the base size at the centre (2.8) at the top of the pulse (x1.3). */
    const val MAX_CORE_RADIUS = 2.8f * 1.3f

    private const val PULSE_SPEED = 0.002f

    /**
     * One particle: offset from its trail point, core radius (px) and alpha (0-255). Mutable and
     * reused: a long swipe draws ~360 particles per frame, which must not allocate.
     */
    class Particle {
        var dx = 0f
        var dy = 0f
        var radius = 0f
        var alpha = 0
    }

    /** Writes the [j]th particle (0 until [PER_POINT]) of trail point [i] at [timeMs] into [out]. */
    fun particle(i: Int, j: Int, timeMs: Long, out: Particle): Particle {
        // Stable position from the index so the particles stick to the trail.
        val posSeed = (i * 31337) + (j * 719)
        // Pseudo-random -1.0..1.0.
        val rX = ((posSeed % 200) - 100) / 100f
        val rY = (((posSeed / 100) % 200) - 100) / 100f
        // Signed square: pushes values towards 0, so particles mostly sit on the trail with
        // occasional outliers.
        out.dx = rX * abs(rX) * MAX_SPREAD
        out.dy = rY * abs(rY) * MAX_SPREAD
        // 0.0 at the centre, 1.0 at the edge.
        val distFactor = (abs(rX) + abs(rY)) / 2f
        val pulsePhase = (i * 5 + j * 100).toFloat()
        val pulse = (sin(timeMs * PULSE_SPEED + pulsePhase) + 1f) / 2f
        // Larger at the centre (up to ~3.6 px), tiny at the edges (~0.5 px).
        val baseSize = 2.8f * (1f - distFactor * 0.8f)
        out.radius = (baseSize * (0.7f + pulse * 0.6f)).coerceAtLeast(0.5f)
        // High alpha at the core, fading at the edges so the trail has no heavy footprint.
        val baseAlpha = 220 * (1f - distFactor)
        out.alpha = (baseAlpha * (0.5f + pulse * 0.5f)).toInt().coerceIn(0, 255)
        return out
    }

    /**
     * Half the side, px, of the square a particle of core [radius] is drawn into: the sprite is a
     * core of [MAX_CORE_RADIUS] plus a [glowRadius] halo, scaled so its core matches [radius].
     */
    fun drawHalfExtent(radius: Float, glowRadius: Float): Float =
        (MAX_CORE_RADIUS + glowRadius) * (radius / MAX_CORE_RADIUS)
}

/**
 * One white dot of core [SparkleParticles.MAX_CORE_RADIUS] with a SOLID blur halo, rendered once
 * on the CPU and cached per glow radius. Drawing it scaled costs a textured quad per particle
 * and no offscreen mask, however many particles a frame has.
 */
internal class SparkleSprite {
    private var bitmap: Bitmap? = null
    private var builtForGlow = Float.NaN

    /** The sprite for [glowRadius] px of halo, rebuilt only when the radius changes. */
    fun get(glowRadius: Float): Bitmap {
        val cached = bitmap
        if (cached != null && glowRadius == builtForGlow) return cached
        cached?.recycle()
        val half = SparkleParticles.MAX_CORE_RADIUS + glowRadius
        val side = ceil(half * 2f).toInt().coerceAtLeast(1)
        val built = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
            // The same SOLID blur the trail paint gave each circle, applied once here (software
            // canvas, no GPU mask).
            if (glowRadius >= 1f) maskFilter = BlurMaskFilter(glowRadius, BlurMaskFilter.Blur.SOLID)
        }
        Canvas(built).drawCircle(side / 2f, side / 2f, SparkleParticles.MAX_CORE_RADIUS, paint)
        bitmap = built
        builtForGlow = glowRadius
        return built
    }

    /** Frees the bitmap (view detached); [get] builds it again when needed. */
    fun release() {
        bitmap?.recycle()
        bitmap = null
        builtForGlow = Float.NaN
    }
}
