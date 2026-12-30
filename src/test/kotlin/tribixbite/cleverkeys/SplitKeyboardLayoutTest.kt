package tribixbite.cleverkeys

import android.util.Log
import android.util.Xml
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import java.io.File
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.kxml2.io.KXmlParser
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.autocorrect.LayoutLetterGrid

/**
 * The split keyboard through the real parser and [LayoutModifier], as the keyboard view gets it:
 * which keyboards are split, that the added rows and the panes are split with them, and what the
 * result says about itself.
 */
class SplitKeyboardLayoutTest {

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>()) } returns 0
        mockkStatic(Xml::class)
        every { Xml.newPullParser() } answers { KXmlParser() }
        set("number_row_no_symbols", KeyboardData.load_string_exn("<keyboard>${File("res/xml/number_row_no_symbols.xml").readText().substringAfter("?>")}</keyboard>").rows[0])
        set("bottom_row", KeyboardData.load_string_exn("<keyboard>${File("res/xml/bottom_row.xml").readText().substringAfter("?>")}</keyboard>").rows[0])
        set("num_pad", KeyboardData.load_string_exn(File("res/xml/numpad.xml").readText()))
    }

    @After
    fun teardown() {
        set("globalConfig", null)
        unmockkAll()
    }

    private fun set(field: String, value: Any?) =
        LayoutModifier::class.java.getDeclaredField(field).apply { isAccessible = true }.set(LayoutModifier, value)

    private fun config(version: Int, split: Boolean, edit: Config.() -> Unit = {}) {
        val c = ObjenesisStd().newInstance(Config::class.java)
        c.version = version
        c.layouts = emptyList()
        c.extra_keys_param = emptyMap()
        c.extra_keys_custom = emptyMap()
        c.split_active = split
        c.split_repeat_middle_keys = true
        c.edit()
        set("globalConfig", c)
    }

    private fun layout(id: String) = KeyboardData.load_string_exn(File("src/main/layouts/$id.xml").readText())

    /** By character: the space key has display flags a plain character key lacks. */
    private fun KeyboardData.Key.types(c: Char) = keys[0]?.let { it.getKind() == KeyValue.Kind.Char && it.getChar() == c } == true

    private fun KeyboardData.count(c: Char) = rows.sumOf { r -> r.keys.count { it.types(c) } }

    private fun KeyboardData.leftOf(c: Char): List<Float> = rows.flatMap { r ->
        var x = 0f
        r.keys.mapNotNull { k -> val left = x + k.shift; x = left + k.width; left.takeIf { k.types(c) } }
    }

    @Test
    fun theTextKeyboardIsSplitWithItsNumberRowAndBottomRow() {
        config(1, split = true) { add_number_row = true }
        val kw = LayoutModifier.modify_layout(layout("latn_qwerty_us"))
        val split = kw.split!!
        assertThat(kw.rows).hasSize(5)
        assertThat(kw.keysWidth).isWithin(1e-3f).of(13.425f)
        for (c in "gv") assertWithMessage("$c").that(kw.count(c)).isEqualTo(2)
        for (c in "asdfhjklqwertyuiopzxcbnm1234567890") assertWithMessage("$c").that(kw.count(c)).isEqualTo(1)
        assertThat(kw.leftOf('5').single() + 1f).isWithin(1e-3f).of(split.cut)
        assertThat(kw.leftOf('6').single()).isWithin(1e-3f).of(split.cut + split.gap)
        // The space bar is one key over the gap.
        assertThat(kw.count(' ')).isEqualTo(1)
        assertThat(kw.leftOf(' ').single()).isLessThan(split.cut)
        // Adding no key and no row changes the split (a later mapKeys keeps the margins and the cut).
        val copy = kw.mapKeys { it }
        assertThat(copy.split).isEqualTo(split)
        assertThat(copy.keysWidth).isEqualTo(kw.keysWidth)
    }

    @Test
    fun withTheSettingOffNothingChanges() {
        config(2, split = false)
        val kw = LayoutModifier.modify_layout(layout("latn_qwerty_us"))
        assertThat(kw.split).isNull()
        assertThat(kw.keysWidth).isEqualTo(10f)
        assertThat(kw.count('g')).isEqualTo(1)
    }

    @Test
    fun thePagesAreSplitWithTheLettersAndTheNumberPadKeepsItsDigitsTogether() {
        config(3, split = true)
        val text = layout("latn_qwerty_us_samsung_style")
        val symbols = LayoutModifier.modify_symbols(layout("symbols_samsung_1"), text)
        assertThat(symbols.split).isNotNull()
        assertThat(symbols.leftOf('6').single() - symbols.leftOf('5').single()).isWithin(1e-3f).of(1f + symbols.split!!.gap)
        // The colon lies across the cut: on both halves, as letters are.
        assertThat(symbols.count(':')).isEqualTo(2)
        for (page in listOf(LayoutModifier.modify_numpad(layout("numeric"), text), LayoutModifier.modify_pinentry(layout("pin"), text))) {
            assertThat(page.split).isNotNull()
            for ((a, b) in listOf('1' to '2', '2' to '3', '4' to '5', '5' to '6', '7' to '8', '8' to '9')) {
                assertWithMessage("$a beside $b").that(page.leftOf(b).single() - page.leftOf(a).single()).isWithin(1e-3f).of(1f)
            }
            assertThat(page.leftOf('4').single()).isAtLeast(page.split!!.cut + page.split!!.gap - 1e-3f)
        }
    }

    @Test
    fun splitAtIsReadFromTheLayout() {
        fun parsed(attribute: String) = KeyboardData.load_string_exn("<keyboard bottom_row=\"false\" $attribute><row><key c=\"a\"/></row></keyboard>").split_at
        assertThat(parsed("")).isNull()
        assertThat(parsed("split_at=\"1.5\"")).isEqualTo(1.5f)
        assertThat(parsed("split_at=\"0\"")).isEqualTo(0f)
        for (bad in listOf("middle", "", "NaN")) assertWithMessage("'$bad'").that(parsed("split_at=\"$bad\"")).isNull()
        val whole = KeyboardData.load_string_exn("<keyboard bottom_row=\"false\" split_at=\"0\"><row>${"<key c=\"a\"/>".repeat(10)}</row></keyboard>")
        assertThat(KeyboardSplitter.split(whole, true)).isSameInstanceAs(whole)
    }

    @Test
    fun aLayoutsOwnWidthSurvivesModification() {
        config(4, split = false)
        val declared = KeyboardData.load_string_exn("<keyboard bottom_row=\"false\" width=\"6\"><row>${"<key c=\"a\"/>".repeat(5)}</row></keyboard>")
        assertThat(declared.keysWidth).isEqualTo(6f)
        assertThat(LayoutModifier.modify_layout(declared).keysWidth).isEqualTo(6f)
    }

    @Test
    fun autocorrectSeesTheSameNeighboursOnBothScreens() {
        val whole = layout("cyrl_jcuken_ru")
        val split = KeyboardSplitter.split(whole, true)
        assertThat(split.split).isNotNull()
        val a = LayoutLetterGrid.of(whole)
        val b = LayoutLetterGrid.of(split)
        assertThat(b.keys).isEqualTo(a.keys)
        val dx = b.getValue('й').first - a.getValue('й').first // the side margin
        for ((c, p) in a) {
            assertWithMessage("$c").that(b.getValue(c).first - dx).isWithin(1e-3f).of(p.first)
            assertWithMessage("$c").that(b.getValue(c).second).isEqualTo(p.second)
        }
    }
}
