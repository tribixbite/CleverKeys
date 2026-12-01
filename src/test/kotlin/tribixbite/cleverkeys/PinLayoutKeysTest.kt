package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The phone pad (`pin.xml`, Input Behavior → Pin Entry Layout, on by default) is what a phone,
 * number or date field opens; the 123+ pane (`numeric.xml`) is a different layout.
 *
 * Maintainer 2026-11-24: make it "have an ABC key instead of * (with * as a subkey for it)". Before,
 * the bottom-left key typed `*` and ABC was only its NW corner, so getting back to the letters took a
 * corner swipe. [NumpadKeySizeTest] pins the pad's shape: the 123+ grid since 2026-11-29.
 *
 * Project root as CWD (same convention as [BackspaceWordDeleteLayoutTest]).
 */
class PinLayoutKeysTest {

    private val pin = File("src/main/layouts/pin.xml")

    /** Attributes of every `<key>`, row by row. */
    private fun rows(): List<List<Map<String, String>>> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(pin)
        val rows = doc.getElementsByTagName("row")
        return (0 until rows.length).map { r ->
            val keys = (rows.item(r) as Element).getElementsByTagName("key")
            (0 until keys.length).map { k ->
                val attrs = (keys.item(k) as Element).attributes
                (0 until attrs.length).associate { attrs.item(it).nodeName to attrs.item(it).nodeValue }
            }
        }
    }

    /** `key1`…`key8`: what a short swipe or the subkey popover reaches. */
    private fun subkeys(key: Map<String, String>): List<String> =
        key.filterKeys { it.startsWith("key") && it != "key0" }.values.toList()

    @Test
    fun theBottomLeftKeyIsAbc_withStarAndTheNumberPaneAsSubkeys() {
        val bottomLeft = rows().last().first()

        assertWithMessage("a tap returns to the letters").that(bottomLeft["key0"]).isEqualTo("switch_text")
        assertThat(subkeys(bottomLeft)).containsAtLeast("*", "switch_numeric")
    }

    /** Every character a dialer needs stays on the pad: the digits, `*`, `#` and `+`. */
    @Test
    fun everyDialCharacterIsStillOnThePad() {
        val keys = rows().flatten()
        val reachable = keys.flatMap { listOfNotNull(it["key0"]) + subkeys(it) }
            .map { if (it == "\\#") "#" else it }

        for (c in (0..9).map(Int::toString) + listOf("*", "#", "+")) {
            assertWithMessage("'$c' on the phone pad").that(reachable).contains(c)
        }
        assertWithMessage("# keeps its own key").that(keys.map { it["key0"] }).contains("\\#")
    }

    /**
     * Maintainer 2026-11-29 ("Same grid as 123+, phone keys kept"): the phone extras fill the 123+
     * side columns as keys of their own, a tap away: `*`, `#`, `+`, `(`, `)`, the dialer's pause `,`
     * and wait `;` (Android's `DialerKeyListener` characters), Backspace, Enter, ABC.
     */
    @Test
    fun thePhoneExtrasHaveKeysOfTheirOwn() {
        val centres = rows().flatten().mapNotNull { it["key0"] }
        for (c in listOf("*", "\\#", "+", "(", ")", ",", ";", "-", "backspace", "enter", "switch_text")) {
            assertWithMessage("'$c' is a key's own value").that(centres).contains(c)
        }
    }

    /** The digits keep their T9 letters as small labels, as a phone's dial pad shows them. */
    @Test
    fun theDigitsKeepTheirLetters() {
        val letters = rows().flatten().filter { it["key0"]?.singleOrNull()?.isDigit() == true }
            .associate { it.getValue("key0") to it["indication"] }
        assertThat(letters).containsExactly(
            "0", null, "1", null, "2", "ABC", "3", "DEF", "4", "GHI", "5", "JKL",
            "6", "MNO", "7", "PQRS", "8", "TUV", "9", "WXYZ",
        )
    }

    /**
     * Every key and subkey the four-column pad offered (2026-11-24 to 2026-11-29) is still somewhere
     * on the pad: nothing was dropped when it took the 123+ grid.
     */
    @Test
    fun everythingTheFourColumnPadOfferedIsStillOnThePad() {
        val all = rows().flatten().flatMap { listOfNotNull(it["key0"]) + subkeys(it) }
        val before = listOf(
            "1", "2", "3", "backspace", "delete", "4", "5", "6", "(", "paste", "=", ":", "-",
            "7", "8", "9", ")", ",", "/", ".", "switch_text", "*", "switch_numeric", "0", "+",
            "space", "\\#", "up", "right", "left", "down", "enter", "action",
        )
        for (value in before) assertWithMessage("'$value' on the phone pad").that(all).contains(value)
    }

    @Test
    fun abcAppearsOnce() {
        val all = rows().flatten().flatMap { listOfNotNull(it["key0"]) + subkeys(it) }
        assertThat(all.count { it == "switch_text" }).isEqualTo(1)
    }
}
