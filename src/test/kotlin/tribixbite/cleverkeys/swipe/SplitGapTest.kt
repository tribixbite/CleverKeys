package tribixbite.cleverkeys.swipe

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test
import tribixbite.cleverkeys.KeyboardSplit
import tribixbite.cleverkeys.KeyboardSplitter
import tribixbite.cleverkeys.a11y.KeyboardGeometry
import tribixbite.cleverkeys.swipe.ctc.CtcAzProjection

/** [SplitGap]: what the swipe engines make of a split keyboard. */
class SplitGapTest {

    private val gap = SplitGap(500f, 800f)
    private val params = KeyboardGeometry.Params(keyWidth = 100f, rowHeight = 160f, marginTop = 0f, marginLeft = 20f)

    @Test
    fun theGapIsPlacedLikeTheKeys() {
        assertThat(SplitGap.of(null, params)).isNull()
        val g = SplitGap.of(KeyboardSplit(cut = 5.4f, gap = 2.625f), params)!!
        assertThat(g.start).isWithin(1e-3f).of(560f)
        assertThat(g.end).isWithin(1e-3f).of(822.5f)
    }

    /** The CTC encoder and the geometric engine get the keys of the keyboard in one piece. */
    @Test
    fun aClosedKeyboardHasTheKeysOfTheWholeOne() {
        val az = CharArray(26) { 'a' + it }
        var checked = 0
        for (f in File("src/main/layouts").listFiles { f -> f.name.startsWith("latn_") }!!.sorted()) {
            val rows = LayoutXmlRows.parse(f)
            val whole = CtcMappedLayoutBuilder.build(KeyboardGeometry.computeKeyRects(rows, params), az, CtcAzProjection::project) ?: continue
            for (repeat in listOf(false, true)) {
                val s = KeyboardSplitter.splitRows(rows, rows.maxOf { it.keysWidth }, repeat, null)!!
                val shown = KeyboardGeometry.computeKeyRects(s.rows, params)
                val keys = SplitGap.of(s.split, params)!!.closeKeys(shown)
                assertWithMessage(f.name).that(keys).hasSize(shown.size)
                val closed = CtcMappedLayoutBuilder.build(keys.filterNotNull(), az, CtcAzProjection::project)!!
                for (i in az.indices) {
                    assertWithMessage("${f.name} ${az[i]} x").that(closed.layout.keyCentersX[i]).isWithin(1e-3f).of(whole.layout.keyCentersX[i])
                    assertWithMessage("${f.name} ${az[i]} y").that(closed.layout.keyCentersY[i]).isWithin(1e-3f).of(whole.layout.keyCentersY[i])
                }
                assertWithMessage(f.name).that(closed.layout.aliasTargets.toList()).isEqualTo(whole.layout.aliasTargets.toList())
                assertWithMessage(f.name).that(closed.letterRowCount).isEqualTo(whole.letterRowCount)
            }
            checked++
        }
        assertThat(checked).isGreaterThan(30)
    }

    @Test
    fun aCrossingLosesTheGapAndKeepsTheFingersSpeed() {
        // 1 px per ms, straight across: 450 → 850 in 400 ms, a sample every 50.
        val x = FloatArray(9) { 450f + 50f * it }
        val out = gap.closeTrace(x, FloatArray(9) { 100f }, LongArray(9) { 1000L + 50L * it })
        // 450, 500 on the left half, then 800, 850 on the right one, 300 px and 300 ms nearer.
        assertThat(out.x.toList()).containsExactly(450f, 500f, 500f, 550f).inOrder()
        assertThat(out.t.toList()).containsExactly(1000L, 1050L, 1051L, 1101L).inOrder()
        assertThat(out.y.toList()).containsExactly(100f, 100f, 100f, 100f)
    }

    @Test
    fun aCrossingBackIsCutToo() {
        val out = gap.closeTrace(floatArrayOf(900f, 850f, 650f, 450f, 400f), FloatArray(5), longArrayOf(0, 50, 250, 450, 500))
        assertThat(out.x.toList()).containsExactly(600f, 550f, 450f, 400f).inOrder()
        // The crossing was 400 px in 400 ms; 100 px of it are left.
        assertThat(out.t.toList()).containsExactly(0L, 50L, 150L, 200L).inOrder()
    }

    @Test
    fun aFingerThatStraysIntoTheGapStaysAtTheSeamWithItsTime() {
        val back = gap.closeTrace(floatArrayOf(480f, 530f, 490f), FloatArray(3), longArrayOf(0, 20, 40))
        assertThat(back.x.toList()).containsExactly(480f, 500f, 490f).inOrder()
        assertThat(back.t.toList()).containsExactly(0L, 20L, 40L).inOrder()
    }

    @Test
    fun aSwipeThatBeginsOrEndsOnALetterInTheGapCrossesFromThere() {
        // From the left G, which reaches past the cut, to the right half: G does not hold the finger.
        val fromG = gap.closeTrace(floatArrayOf(530f, 600f, 700f, 830f), FloatArray(4), longArrayOf(0, 70, 170, 300))
        assertThat(fromG.x.toList()).containsExactly(500f, 530f).inOrder()
        assertThat(fromG.t.toList()).containsExactly(0L, 30L).inOrder()
        // From the left half to the right V, which reaches out before the end of the gap.
        val toV = gap.closeTrace(floatArrayOf(400f, 600f, 780f), FloatArray(3), longArrayOf(0, 200, 380))
        assertThat(toV.x.toList()).containsExactly(400f, 500f).inOrder()
        assertThat(toV.t.toList()).containsExactly(0L, 100L).inOrder()
        // Never fewer than two samples, even over the gap alone, and time never runs back.
        val inside = gap.closeTrace(floatArrayOf(600f, 640f, 700f), FloatArray(3), longArrayOf(5, 5, 5))
        assertThat(inside.x.toList()).containsExactly(500f, 500f)
        assertThat(inside.t.toList()).containsExactly(5L, 5L)
    }
}
