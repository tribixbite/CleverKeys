package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import org.junit.Test
import tribixbite.cleverkeys.swipe.LayoutXmlRows

/** [KeyboardSplitter] on hand-made rows and on every layout that ships. */
class KeyboardSplitterTest {

    private fun key(c: Char?, width: Float = 1f, shift: Float = 0f) =
        KeyboardData.Key(List(9) { if (it == 0 && c != null) KeyValue.makeCharKey(c) else null }, null, 0, width, shift, null)

    private fun row(vararg keys: KeyboardData.Key) = KeyboardData.Row(keys.toList(), 1f, 0f)
    private fun row(letters: String, indent: Float = 0f) =
        row(*letters.mapIndexed { i, c -> key(c, shift = if (i == 0) indent else 0f) }.toTypedArray())

    /** Character (or null) to left edge and width, in keys. */
    private fun cells(row: KeyboardData.Row): List<Triple<Char?, Float, Float>> {
        var x = 0f
        return row.keys.map { k ->
            val left = x + k.shift
            x = left + k.width
            Triple(k.keys[0]?.getChar(), left, k.width)
        }
    }

    private fun widthOf(rows: List<KeyboardData.Row>) = rows.maxOf { it.keysWidth }

    /** Gboard-style QWERTY: Shift, Delete, ?123 and Enter are 1.5 wide and have no character here. */
    private val qwerty = listOf(
        row("qwertyuiop"),
        row("asdfghjkl", indent = 0.5f),
        row(key(null, 1.5f), key('z'), key('x'), key('c'), key('v'), key('b'), key('n'), key('m'), key(null, 1.5f)),
        row(key(null, 1.5f), key(','), key(null), key(' ', 4f), key('.'), key(null, 1.5f)),
    )

    private fun split(rows: List<KeyboardData.Row>, repeat: Boolean = true, at: Float? = null) =
        KeyboardSplitter.splitRows(rows, widthOf(rows), repeat, at)!!

    @Test
    fun qwertyKeepsItsKeySizesAndItsRowOffsets() {
        val s = split(qwerty)
        assertThat(s.width).isWithin(1e-4f).of(10f + 2.625f + 0.8f)
        assertThat(s.split.cut).isWithin(1e-4f).of(5.4f)
        assertThat(s.split.gap).isWithin(1e-4f).of(2.625f)
        val left = s.rows.flatMap { cells(it) }.groupBy({ it.first }, { it.second })
        // As on the keyboard in one piece: H and B half a key right of Y, G and V half a key right of T.
        for (c in "hb") assertThat(left[c]!!.single() - left['y']!!.single()).isWithin(1e-4f).of(0.5f)
        for (c in "gv") assertThat(left[c]!!.first() - left['t']!!.single()).isWithin(1e-4f).of(0.5f)
        for (c in "asdfghjklqwertyuiopzxcvbnm") assertWithMessage("$c").that(widthsOf(s, c).toSet()).containsExactly(1f)
    }

    private fun widthsOf(s: KeyboardSplitter.SplitRows, c: Char) =
        s.rows.flatMap { cells(it) }.filter { it.first == c }.map { it.third }

    @Test
    fun theKeysOnTheCutAreOnBothHalvesAndMoveNothingElse() {
        val with = split(qwerty, repeat = true)
        val without = split(qwerty, repeat = false)
        val twice = with.rows.flatMap { cells(it) }.groupingBy { it.first }.eachCount().filter { it.key != null && it.value == 2 }.keys
        assertThat(twice).containsExactly('g', 'v')
        // The second copies stand one key left of H and B; without them every other key is where it was.
        with.rows.zip(without.rows).forEach { (a, b) ->
            val extra = cells(a).filterNot { cell -> cells(b).any { near(it, cell) } }
            assertThat(cells(a)).hasSize(cells(b).size + extra.size)
            for (e in extra) {
                assertThat(e.first).isAnyOf('g', 'v')
                assertThat(cells(a).any { it.first in listOf('h', 'b') && kotlin.math.abs(it.second - e.second - 1f) < 1e-3f }).isTrue()
            }
        }
        // Off: they stay on the left half.
        val g = without.rows[1].let { cells(it) }.single { it.first == 'g' }
        assertThat(g.second + g.third / 2f).isLessThan(without.split.middle)
    }

    private fun near(a: Triple<Char?, Float, Float>, b: Triple<Char?, Float, Float>) =
        a.first == b.first && kotlin.math.abs(a.second - b.second) < 1e-3f && kotlin.math.abs(a.third - b.third) < 1e-3f

    @Test
    fun theSpaceBarStretchesOverTheGap() {
        val space = cells(split(qwerty).rows[3]).single { it.first == ' ' }
        assertThat(space.third).isWithin(1e-4f).of(4f + 2.625f)
        assertThat(space.second).isWithin(1e-4f).of(3.5f + 0.4f)
    }

    @Test
    fun aSymbolOnTheCutIsRepeatedLikeALetter() {
        // Gboard's first symbol page: the colon lies across the cut.
        val rows = listOf(row("1234567890"), row("*\"':;!?", indent = 1.5f))
        fun colons(repeat: Boolean) = split(rows, repeat).let { s -> cells(s.rows[1]).filter { it.first == ':' }.map { it.second } }
        assertThat(colons(true)).hasSize(2)
        assertThat(colons(true)[0]).isWithin(1e-4f).of(4.5f + 0.4f)
        assertThat(colons(true)[1]).isWithin(1e-4f).of(4.5f + 0.4f + 2.625f)
        // Off: on the left half only, where it is when the setting is on too.
        assertThat(colons(false)).isEqualTo(colons(true).take(1))
    }

    @Test
    fun aKeyThatTypesNothingIsNeverRepeated() {
        // Shift, Delete and the like have no character: one key, on the half it is more on.
        val rows = listOf(row("1234567890"), row(key('a', 4.5f), key(null), key('b', 4.5f)))
        val middle = cells(split(rows).rows[1]).filter { it.first == null }
        assertThat(middle).hasSize(1)
        assertThat(middle.single().second).isWithin(1e-4f).of(4.5f + 0.4f)
    }

    @Test
    fun aLayoutChoosesItsOwnCut() {
        // CleverKeys' number page: the digits stay together, on the right half.
        val rows = listOf(row(key('(', 0.75f), key(')', 0.75f), key('7'), key('8'), key('9'), key('*', 0.75f), key('/', 0.75f)))
        val c = cells(split(rows, at = 1.5f).rows[0])
        fun of(ch: Char) = c.single { it.first == ch }
        assertThat(of('8').second - of('7').second).isWithin(1e-4f).of(1f)
        assertThat(of('9').second - of('8').second).isWithin(1e-4f).of(1f)
        assertThat(of('7').second - (of(')').second + of(')').third)).isWithin(1e-4f).of(6f * KeyboardSplitter.GAP_SHARE)
        // Zero, or a cut outside the keyboard, keeps it whole.
        for (at in listOf(0f, -1f, 6f, 9f)) assertThat(KeyboardSplitter.splitRows(rows, 6f, true, at)).isNull()
    }

    @Test
    fun layoutsThatAreNotWorthSplittingStayWhole() {
        // A three-column keyboard, and one that is split by hand.
        assertThat(KeyboardSplitter.splitRows(listOf(row("abc"), row("def")), 3f, true, null)).isNull()
        val byHand = listOf(
            row(key('q'), key('w'), key('e'), key('y', shift = 2f), key('u'), key('i')),
            row(key('a'), key('s'), key('d'), key('h', shift = 2f), key('j'), key('k')),
            row(key(null, 2f), key(' ', 4f), key(null, 2f)),
        )
        assertThat(KeyboardSplitter.splitRows(byHand, 8f, true, null)).isNull()
        // An ordinary gap in one row does not count.
        assertThat(KeyboardSplitter.splitRows(byHand + row("12345678"), 8f, true, null)).isNotNull()
    }

    @Test
    fun aKeyAsWideAsASpaceBarIsStretchedAndNothingEverOverlaps() {
        val wide = listOf(row(key('a', 3f), key('b', 4f), key('c', 3f)))
        assertThat(cells(split(wide).rows[0]).single { it.first == 'b' }.third).isWithin(1e-4f).of(4f + 2.625f)
        // Two wide letters: no room for a second copy.
        val three = listOf(row(key('a', 3.4f), key('b', 2.4f), key('c', 3.4f)))
        assertThat(cells(split(three).rows[0]).count { it.first == 'b' }).isEqualTo(1)
    }

    // ── every shipped layout ─────────────────────────────────────────────────────────

    private val layouts = File("src/main/layouts").listFiles { f -> f.name.endsWith(".xml") }!!.sorted()

    /** The cut a shipped file declares; LayoutXmlRows reads rows only. */
    private fun ownCut(f: File) = Regex("""split_at="([\d.]+)"""").find(f.readText())?.groupValues?.get(1)?.toFloat()

    @Test
    fun everyShippedLayoutSplitsWithRoomBetweenTheHalves() {
        assertThat(layouts.size).isGreaterThan(80)
        for (f in layouts) for (repeat in listOf(false, true)) {
            val rows = LayoutXmlRows.parse(f)
            val s = KeyboardSplitter.splitRows(rows, widthOf(rows), repeat, ownCut(f))
            assertWithMessage("${f.name} splits").that(s).isNotNull()
            for ((r, row) in s!!.rows.withIndex()) {
                assertWithMessage("${f.name} row $r stays inside").that(row.keysWidth).isAtMost(s.width + 1e-3f)
                for (k in row.keys) assertWithMessage("${f.name} row $r, no overlap").that(k.shift).isAtLeast(-1e-3f)
                // A row with a space bar over the cut has no gap; every other one has.
                val c = cells(row)
                if (c.any { it.second < s.split.cut - 0.01f && it.second + it.third > s.split.cut + s.split.gap + 0.01f }) continue
                val leftEnd = c.filter { it.second + it.third / 2f < s.split.middle }.maxOf { it.second + it.third }
                val rightStart = c.filter { it.second + it.third / 2f > s.split.middle }.minOf { it.second }
                assertWithMessage("${f.name} row $r, empty strip in keys").that(rightStart - leftEnd).isAtLeast(0.5f)
            }
        }
    }

    @Test
    fun closingASplitLayoutGivesBackTheLayout() {
        for (f in layouts) {
            val rows = LayoutXmlRows.parse(f)
            val width = widthOf(rows)
            val s = KeyboardSplitter.splitRows(rows, width, true, ownCut(f))!!
            rows.zip(s.rows).forEachIndexed { r, (whole, halves) ->
                val margin = width * KeyboardSplitter.MARGIN_SHARE
                // LayoutXmlRows gives a named key (shift, space) no character; those may be stretched.
                val closed = cells(halves)
                    .map { Triple(it.first, s.split.close(it.second + it.third / 2f) - margin, it.third) }
                for ((c, left, w) in cells(whole).filter { it.first != null }) {
                    val here = closed.filter { it.first == c && kotlin.math.abs(it.second - left - w / 2f) < 1e-3f && kotlin.math.abs(it.third - w) < 1e-3f }
                    assertWithMessage("${f.name} row $r '$c' at $left").that(here).isNotEmpty()
                }
            }
        }
    }
}
