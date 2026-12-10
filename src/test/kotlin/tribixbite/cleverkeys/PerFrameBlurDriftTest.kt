package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * Android 17 memory plan, test F2 (2026-12-10). The largest memory regression CleverKeys ever
 * shipped was GPU memory: the swipe trail's `BlurMaskFilter` rendered every frame through an
 * offscreen mask the size of the growing path, and the sparkle particles drew one blurred circle
 * each (Pixel 8 Pro, 2026-12-09: 1,600 scratch surfaces, ~198 MB of HWUI cache after 15 swipes;
 * `TrailGlow`, `SparkleParticles`). The fix keeps exactly one blur in the app: the sparkle sprite,
 * rendered once on a software canvas. A blur constructed anywhere else is almost always on a draw
 * path, so any new one must be reviewed for the same fault before it joins [ALLOWED].
 *
 * A source scan by design: what it guards is a construction site, not a behaviour (the draw ops
 * themselves are pinned by `SwipeTrailDrawOpsTest`).
 */
class PerFrameBlurDriftTest {

    @Test
    fun theOnlyBlurMaskFilterIsTheSparkleSpriteBuiltOnce() {
        val root = File(SOURCE_ROOT)
        check(root.isDirectory) { "Drift test must run from the project root ($SOURCE_ROOT missing)" }
        val sites = root.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }
            .flatMap { file ->
                file.readLines().withIndex()
                    .filter { (_, line) -> BLUR_CONSTRUCTION.containsMatchIn(line.substringBefore("//")) }
                    .map { (i, _) -> "${file.path.removePrefix("$SOURCE_ROOT/")}:${i + 1}" }
            }.toList()
        assertWithMessage(
            "BlurMaskFilter is constructed only for the sparkle sprite (built once). A blur on a " +
                "draw path renders through a per-frame GPU mask and filled HWUI's cache " +
                "(TrailGlow / SparkleParticles KDoc). Sites found"
        ).that(sites.map { it.substringBeforeLast(':') }).containsExactlyElementsIn(ALLOWED)
    }

    private companion object {
        const val SOURCE_ROOT = "src/main"

        /** A construction, `BlurMaskFilter(`; imports and `BlurMaskFilter.Blur` do not match. */
        val BLUR_CONSTRUCTION = Regex("""\bBlurMaskFilter\s*\(""")

        /** One entry per allowed construction site (path relative to src/main). */
        val ALLOWED = listOf("kotlin/tribixbite/cleverkeys/SparkleParticles.kt")
    }
}
