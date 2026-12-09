package tribixbite.cleverkeys

/**
 * The halo of the "glow" and "sparkle" swipe trails: [PASSES] rings drawn under the core, outermost
 * first. Ring k (outermost = [PASSES]) is the core width plus 2·r·k/[PASSES] wide, at [passAlpha],
 * which steps up towards the core as 1-(1-f)^n for the n-th ring from the edge, so the halo fades
 * outwards like the SOLID blur it replaces.
 *
 * Why not a blur, and why not a Path (Pixel 8 Pro, 2026-12-09, HWUI GPU cache after 15 swipes):
 * a `BlurMaskFilter` path renders through an offscreen mask the size of the path's bounds, and the
 * path grows every frame (1600 scratch surfaces, ~198 MB). A long anti-aliased stroked Path is no
 * better: Skia rasterises it through a software mask of its bounds too (a plain "solid" trail left
 * 218 surfaces, five strokes 925, ~106 MB). The view therefore draws every pass as round-cap line
 * SEGMENTS (each convex: analytic anti-aliasing, no mask) into one full-view layer of a fixed size,
 * with SRC blending so a segment's overlap with its neighbour does not darken the joint; that is
 * also why each ring carries its final alpha rather than building it by overlap.
 */
internal object TrailGlow {

    /** Halo strokes per frame. Four keep the steps invisible at the default 6 dp radius. */
    const val PASSES = 4

    /** Share of the trail's alpha in the outermost ring; each ring inwards adds this share of the rest. */
    const val PASS_ALPHA_FRACTION = 0.16f

    /** Stroke width of halo pass [k] (1..[PASSES]) around a core of [coreWidth] px, halo [glowRadius] px. */
    fun passWidth(coreWidth: Float, glowRadius: Float, k: Int): Float =
        coreWidth + 2f * glowRadius * k / PASSES

    /** Alpha (0-255) of halo ring [k] (1..[PASSES], outermost = [PASSES]) for a trail at [trailAlpha]. */
    fun passAlpha(trailAlpha: Int, k: Int): Int {
        val fromEdge = PASSES - k + 1
        var keep = 1f
        repeat(fromEdge) { keep *= 1f - PASS_ALPHA_FRACTION }
        return (trailAlpha * (1f - keep)).toInt().coerceIn(1, 255)
    }
}
