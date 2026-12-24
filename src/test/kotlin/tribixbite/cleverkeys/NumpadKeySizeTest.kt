package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.io.File
import java.io.StringReader
import org.kxml2.io.KXmlParser
import org.objenesis.ObjenesisStd
import org.xmlpull.v1.XmlPullParser
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Test
import org.w3c.dom.Element

/**
 * Pins the published "**Numpad/PIN Keyboard — 20% larger keys (#58)**" promise
 * (v1.2.6 and re-published in v1.2.8).
 *
 * ## Where the 20% actually comes from
 *
 * Two independent mechanisms were announced under one bullet; this test pins both:
 *
 * 1. **Width (at least the 20%).** `KeyboardData.parse_keyboard` uses the `<keyboard width=…>`
 *    attribute when it is non-zero and otherwise falls back to `compute_max_width(rows)` —
 *    the widest row's `Σ(key.width + key.shift)`. Commit *"fix: enlarge PIN keyboard keys by
 *    20% (#58)"* deleted `width="6.0"` from `pin.xml`, which made the keyboard 5.0 units wide:
 *    four keys plus the `shift="1.0"` each row's first key still carried. That shift was a
 *    one-unit gap on the LEFT, so the keyboard's left fifth stayed empty (seen on the Pixel
 *    2026-11-09; fixed 2026-11-18 by removing it). The pad was then 4.0 units: keys 1.5× the
 *    pre-#58 width. Since 2026-11-29 (maintainer: "Same grid as 123+, phone keys kept") the pad
 *    is the 123+ pane's 6.0-unit grid with every cell a key: its digits are the 123+ digit keys,
 *    which supersedes the #58 enlargement ([phonePad_digitsSitInThe123PlusDigitCells]).
 * 2. **Height.** `Theme.Computed` divides by `layout.keysHeight` instead of the usual 3.95
 *    when `config.scale_numpad_height && layout.numpad_height`, so a numeric keyboard fills the
 *    configured keyboard height instead of overflowing it. That branch is only reachable if
 *    the shipped numeric layouts opt in with `numpad_height="true"` and the default stays on.
 *    The real parser and Theme.Computed run in the mock tier with functional Paint support;
 *    custom bottom-row-free layouts retain normal height (GH #90).
 *
 * A regression in either direction — someone re-adding an explicit `width`, adding a key to a
 * PIN row, or flipping `SCALE_NUMPAD_HEIGHT` — silently shrinks the keys back and turns this
 * test red.
 */
class NumpadKeySizeTest {

    private companion object {
        val PIN = File("src/main/layouts/pin.xml")
        val NUMERIC = File("src/main/layouts/numeric.xml")

        /** The explicit width `pin.xml` carried before the #58 fix. */
        const val WIDTH_BEFORE_FIX = 6.0f

        /**
         * The width now (maintainer 2026-11-29, "Same grid as 123+, phone keys kept"): the phone
         * pad is the 123+ pane's seven-column grid, six units wide, so its digit keys are the
         * 123+ digit keys and the phone extras sit in the 123+ side columns.
         */
        const val WIDTH_123_PLUS_GRID = 6.0f
    }

    /** `<keyboard width=…>`, or 0 when absent — mirrors `attribute_float(parser, "width", 0f)`. */
    private fun declaredWidth(layout: File): Float {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(layout)
        val kb = doc.getElementsByTagName("keyboard").item(0) as Element
        return kb.getAttribute("width").toFloatOrNull() ?: 0f
    }

    private fun bottomRow(layout: File): Boolean {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(layout)
        val kb = doc.getElementsByTagName("keyboard").item(0) as Element
        // `attribute_bool(parser, "bottom_row", true)` — absent means true.
        return kb.getAttribute("bottom_row").let { if (it.isEmpty()) true else it.toBoolean() }
    }

    /** Mirrors `KeyboardData.compute_max_width`: widest row's `Σ(key.width + key.shift)`. */
    private fun computedWidth(layout: File): Float {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(layout)
        val rows = doc.getElementsByTagName("row")
        var widest = 0f
        for (r in 0 until rows.length) {
            val row = rows.item(r) as Element
            val keys = row.getElementsByTagName("key")
            var sum = 0f
            for (k in 0 until keys.length) {
                val key = keys.item(k) as Element
                sum += (key.getAttribute("width").toFloatOrNull() ?: 1f) +
                    (key.getAttribute("shift").toFloatOrNull() ?: 0f)
            }
            if (sum > widest) widest = sum
        }
        return widest
    }

    @Test
    fun pinLayout_declaresNoExplicitWidthSoItAutoSizesToItsContent() {
        // A non-zero `width` attribute wins over compute_max_width and would re-introduce the
        // dead right-hand column the #58 fix removed.
        assertThat(declaredWidth(PIN)).isEqualTo(0f)
        assertThat(computedWidth(PIN)).isEqualTo(WIDTH_123_PLUS_GRID)
    }

    /**
     * Name kept for `docs/RELEASE_RECORD.md`'s v1.2.6/v1.2.8 anchors. The #58 promise ("20% larger
     * PIN keys") is SUPERSEDED by the maintainer's 2026-11-29 decision that the phone pad uses the
     * 123+ grid: its keys are the 123+ keys now, so no row is wider than the 123+ pane's (a wider
     * row would shrink every key) and the pad has no dead column (the #58 bug). Before #58 the pad
     * was four keys in a six-unit keyboard; now all six units are keys. The superseding row is in
     * the record's 2.0.0 section ("the phone pad uses the 123+ grid").
     */
    @Test
    fun pinLayout_keysAreExactlyTwentyPercentLargerThanBeforeTheFix() {
        // Key width scales as screenWidth / keyboardUnits: the same units as 123+ give its key size.
        assertThat(computedWidth(PIN)).isEqualTo(computedWidth(NUMERIC))
        assertThat(computedWidth(PIN)).isEqualTo(WIDTH_BEFORE_FIX)
    }

    /** Every cell of the 123+ grid the pad's digits use: (row, left edge, width, row height). */
    private data class Cell(val row: Int, val x: Float, val width: Float, val height: Float)

    /** Each key's grid cell, by its centre value's name as the layout file writes it. */
    private fun cells(layout: KeyboardData): Map<KeyValue, Cell> {
        val out = LinkedHashMap<KeyValue, Cell>()
        layout.rows.forEachIndexed { r, row ->
            var x = row.shift
            for (key in row.keys) {
                x += key.shift
                key.getKeyValue(0)?.let { out[it] = Cell(r, x, key.width, row.height) }
                x += key.width
            }
        }
        return out
    }

    /**
     * Maintainer 2026-11-29: "use the 123+ key size and columns; digits 1–9 and 0 sit in exactly
     * the same places as on 123+, with the same widths and heights". The pad's digits run 1-2-3
     * from the top like a phone's, which is how 123+ shows them with Inverse Numpad ("Low First",
     * the maintainer's setting); `numeric.xml` itself writes 7-8-9 on top (the "High First"
     * default), so the comparison maps its digits the way that setting does.
     */
    @Test
    fun phonePad_digitsSitInThe123PlusDigitCells() {
        val pad = cells(parseLayout(PIN.readText()))
        val numeric = cells(parseLayout(NUMERIC.readText()))
        val lowFirst = mapOf('7' to '1', '8' to '2', '9' to '3', '1' to '7', '2' to '8', '3' to '9')
        for (d in '0'..'9') {
            val shownAs = lowFirst[d] ?: d
            assertWithMessage("phone pad digit $d").that(pad[KeyValue.makeCharKey(d)])
                .isEqualTo(numeric[KeyValue.makeCharKey(shownAs)])
        }
    }

    /** Same rows, same row heights, same height scaling: the pad is exactly as tall as 123+. */
    @Test
    fun phonePad_isAsTallAsThe123PlusPane() {
        val pad = parseLayout(PIN.readText())
        val numeric = parseLayout(NUMERIC.readText())
        assertThat(pad.rows.map { it.height }).containsExactlyElementsIn(numeric.rows.map { it.height }).inOrder()
        assertThat(pad.keysHeight).isEqualTo(numeric.keysHeight)
        assertThat(pad.numpad_height).isEqualTo(numeric.numpad_height)
    }

    /** Every 123+ cell holds a key on the pad: the same columns, nothing left empty. */
    @Test
    fun phonePad_fillsEvery123PlusColumn() {
        val pad = parseLayout(PIN.readText())
        val numeric = parseLayout(NUMERIC.readText())
        assertThat(pad.rows.map { row -> row.keys.map { it.width } })
            .isEqualTo(numeric.rows.map { row -> row.keys.map { it.width } })
        assertThat(pad.rows.flatMap { it.keys }.filter { it.getKeyValue(0) == null }).isEmpty()
    }

    /** No key or row is shifted: a shift is empty keyboard width beside the pad. */
    @Test
    fun pinLayout_leavesNoEmptyColumn() {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(PIN)
        val shifted = (0 until doc.getElementsByTagName("*").length)
            .map { doc.getElementsByTagName("*").item(it) as Element }
            .filter { (it.getAttribute("shift").toFloatOrNull() ?: 0f) != 0f }
        assertThat(shifted.map { it.tagName + " " + it.getAttribute("key0") }).isEmpty()
    }

    @Test
    fun pinLayout_everyRowIsAsWideAsThe123PlusRows() {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(PIN)
        val rows = doc.getElementsByTagName("row")
        assertThat(rows.length).isEqualTo(4)
        // compute_max_width takes the WIDEST row: a single over-wide row would silently shrink
        // every key on every other row back down.
        for (r in 0 until rows.length) {
            val row = rows.item(r) as Element
            val keys = row.getElementsByTagName("key")
            var sum = 0f
            for (k in 0 until keys.length) {
                val key = keys.item(k) as Element
                sum += (key.getAttribute("width").toFloatOrNull() ?: 1f) +
                    (key.getAttribute("shift").toFloatOrNull() ?: 0f)
            }
            assertThat(sum).isEqualTo(WIDTH_123_PLUS_GRID)
        }
    }

    @Test
    fun numericLayouts_keepTheHeightScalingBranchReachable() {
        // Theme.Computed: `if (config.scale_numpad_height && layout.numpad_height)` → divide by
        // the layout's own keysHeight so the rows fill the configured keyboard height.
        assertThat(Defaults.SCALE_NUMPAD_HEIGHT).isTrue()
        assertThat(bottomRow(PIN)).isFalse()
        assertThat(bottomRow(NUMERIC)).isFalse()
        assertThat(parseLayout(PIN.readText()).numpad_height).isTrue()
        assertThat(parseLayout(NUMERIC.readText()).numpad_height).isTrue()
    }

    /** GH #90: no bottom row means no appended row, not numeric-height scaling. */
    @Test
    fun customSingleRow_keepsNormalRowHeightWithNumpadScalingEnabled() {
        val layout = parseLayout(
            """<keyboard bottom_row="false"><row><key key0="a"/></row></keyboard>"""
        )
        assertThat(rowHeight(layout, scaleNumpad = true)).isWithin(1e-4f).of(400f / 3.95f)
    }

    @Test
    fun customRowHeightAndShift_keepTheirAuthoredProportions() {
        val layout = parseLayout(
            """<keyboard bottom_row="false"><row height="1.5" shift="0.25">
                <key key0="a"/></row></keyboard>"""
        )
        assertThat(layout.keysHeight).isEqualTo(1.75f)
        assertThat(layout.rows.single().height).isEqualTo(1.5f)
        assertThat(layout.rows.single().shift).isEqualTo(0.25f)
        assertThat(rowHeight(layout, scaleNumpad = true)).isWithin(1e-4f).of(400f / 3.95f)
    }

    @Test
    fun numpadHeightFlag_defaultsOffAndOnlyExplicitTrueOptsIn() {
        for ((attribute, expected) in listOf(
            "" to false, "numpad_height=\"false\"" to false, "numpad_height=\"true\"" to true
        )) {
            val layout = parseLayout(
                "<keyboard bottom_row=\"false\" $attribute><row><key key0=\"a\"/></row></keyboard>"
            )
            assertThat(layout.numpad_height).isEqualTo(expected)
        }
    }

    @Test
    fun numericAndPinLayouts_scaleToConfiguredHeightOnlyWhenEnabled() {
        for (file in listOf(NUMERIC, PIN)) {
            val layout = parseLayout(file.readText())
            assertThat(rowHeight(layout, scaleNumpad = true) * layout.keysHeight)
                .isWithin(1e-4f).of(400f)
            assertThat(rowHeight(layout, scaleNumpad = false))
                .isWithin(1e-4f).of(400f / 3.95f)
        }
    }

    @Test
    fun customOptIn_scalesAuthoredHeightAndShiftProportionally() {
        val layout = parseLayout(
            """<keyboard bottom_row="false" numpad_height="true">
                <row height="1.5" shift="0.25"><key key0="a"/></row></keyboard>"""
        )
        assertThat(rowHeight(layout, scaleNumpad = true) * layout.keysHeight)
            .isWithin(1e-4f).of(400f)
        assertThat(rowHeight(layout, scaleNumpad = false))
            .isWithin(1e-4f).of(400f / 3.95f)
    }

    @Test
    fun rowAndKeyTransformations_preserveTheSourceHeightPolicy() {
        val numpad = parseLayout(NUMERIC.readText())
        val compact = parseLayout(
            """<keyboard bottom_row="false"><row><key key0="a"/></row></keyboard>"""
        )
        for (layout in listOf(numpad, compact)) {
            val extraKeys = mapOf(
                KeyValue.makeCharKey('z') to KeyboardData.PreferredPos.ANYWHERE
            )
            val transformed = listOf(
                layout.mapKeys(KeyboardData.MapKey { it }),
                layout.insert_row(layout.rows.first(), 0),
                layout.addExtraKeys(extraKeys.entries.iterator()),
                layout.addNumPad(numpad),
            )
            for (result in transformed) {
                assertThat(result.numpad_height).isEqualTo(layout.numpad_height)
            }
        }
    }

    @Test
    fun tallCustomLayouts_stillFitWithinTheScreenHeight() {
        val rows = "<row><key key0=\"a\"/></row>".repeat(20)
        val layout = parseLayout("<keyboard bottom_row=\"false\">$rows</keyboard>")
        assertThat(rowHeight(layout, scaleNumpad = true) * layout.keysHeight)
            .isWithin(1e-4f).of(1600f)
    }

    /** Run production parsing with the functional pull parser on the test classpath. */
    private fun parseLayout(xml: String): KeyboardData {
        val parser = KXmlParser().apply { setInput(StringReader(xml)) }
        val method = KeyboardData.Companion::class.java.getDeclaredMethod(
            "parse_keyboard", XmlPullParser::class.java
        ).apply { isAccessible = true }
        return method.invoke(KeyboardData.Companion, parser) as KeyboardData
    }

    /** Exercise Theme.Computed itself; only constructors needing an Android Context are skipped. */
    private fun rowHeight(layout: KeyboardData, scaleNumpad: Boolean): Float {
        val objenesis = ObjenesisStd()
        val config = objenesis.newInstance(Config::class.java).apply {
            screenHeightPixels = 1600
            keyboardHeightPercent = 25
            scale_numpad_height = scaleNumpad
        }
        val theme = objenesis.newInstance(Theme::class.java)
        return Theme.Computed(theme, config, 100f, layout).row_height
    }

    @Test
    fun numericLayout_isSixUnitsWideAndUnaffectedByThePinFix() {
        // The #58 fix was PIN-only; numeric.xml's seven-key rows genuinely need 6.0 units.
        // Pinned so a future "make numeric match PIN" edit is a deliberate, visible change.
        assertThat(computedWidth(NUMERIC)).isEqualTo(6.0f)
    }

    /**
     * Audit 2026-12-24 L-21: `toFloat` accepts "NaN" and "Infinity", and a row of zero-width keys
     * with a `scale` divided by zero; the widths then poisoned every key's position.
     */
    @Test
    fun malformedFloatAttributesAndEmptyScaledRowsNeverProduceNaNOrInfinity() {
        for (bad in listOf("NaN", "Infinity", "-Infinity", "1e99")) {
            for (xml in listOf(
                "<keyboard width=\"$bad\"><row><key c=\"a\"/></row></keyboard>",
                "<keyboard><row height=\"$bad\"><key c=\"a\"/></row></keyboard>",
                "<keyboard><row scale=\"$bad\"><key c=\"a\"/></row></keyboard>",
                "<keyboard><row><key c=\"a\" width=\"$bad\"/></row></keyboard>",
                "<keyboard><row><key c=\"a\" shift=\"$bad\"/></row></keyboard>",
            )) {
                assertWithMessage(xml).that(runCatching { parseLayout(xml) }.isFailure).isTrue()
            }
        }
        for (xml in listOf(
            "<keyboard><row scale=\"10\"/></keyboard>",
            "<keyboard/>",
            "<keyboard><row scale=\"10\"><key c=\"a\" width=\"0\"/></row></keyboard>",
            "<keyboard><row height=\"0\"><key c=\"a\"/></row></keyboard>",
        )) {
            val parsed = parseLayout(xml)
            val same = object : KeyboardData.MapKey { override fun apply(k: KeyboardData.Key) = k }
            for (layout in listOf(parsed, parsed.mapKeys(same))) {
                val sizes = layout.rows.flatMap { row -> row.keys.flatMap { listOf(it.width, it.shift) } + row.height }
                assertWithMessage(xml).that(sizes.all { it.isFinite() }).isTrue()
                assertWithMessage("$xml: width").that(layout.keysWidth.isFinite() && layout.keysWidth > 0f).isTrue()
                assertWithMessage("$xml: height").that(layout.keysHeight.isFinite() && layout.keysHeight > 0f).isTrue()
            }
        }
    }
}
