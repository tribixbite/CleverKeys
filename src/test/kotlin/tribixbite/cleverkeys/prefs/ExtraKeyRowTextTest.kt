package tribixbite.cleverkeys.prefs

import android.content.res.Resources
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import org.junit.Test
import tribixbite.cleverkeys.R
import java.io.File

/**
 * Saga r34 (2026-11-29): the F12 row of Settings → Extra Keys read `f12_placeholder` under its
 * title. Every row printed its internal key id as a last line ("Show key name for
 * debugging/clarity"), which for F11/F12, the accents (`accent_macron_below`), the combining
 * marks (`combining_sukun`) and the camel-case commands (`pasteAsPlainText`) is code, not text.
 *
 * This pins, over the FULL catalogue (`ExtraKeysPreference.extraKeys`) with the real English
 * strings, that no line a row shows ([ExtraKeysPreference.rowLines], the lines `ExtraKeyItem`
 * renders) is or contains a raw id. A key whose id IS its glyph (`€`, `ß`) may show it: that is
 * the character itself, not an identifier.
 *
 * Mock tier: `Resources` is an android.jar type; it is mocked to answer from res/values/strings.xml
 * through `R.string`'s field names, so the titles and descriptions are the ones the screen shows.
 */
class ExtraKeyRowTextTest {

    /** res/values/strings.xml: resource name → value with the aapt2 escapes undone. */
    private val strings: Map<String, String> by lazy {
        val xml = File("res/values/strings.xml").readText()
        Regex("""<string name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml)
            .associate { m ->
                m.groupValues[1] to m.groupValues[2]
                    .replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n")
                    .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            }
    }

    /** `R.string` id → resource name, from the generated R class. */
    private val names: Map<Int, String> by lazy {
        R.string::class.java.fields.associate { it.getInt(null) to it.name }
    }

    private fun value(id: Int): String {
        val name = names[id] ?: error("no R.string field for id $id")
        return strings[name] ?: error("$name is not in res/values/strings.xml")
    }

    private val res: Resources = mockk<Resources>().also { res ->
        every { res.getString(any()) } answers { value(firstArg()) }
        every { res.getString(any(), *anyVararg()) } answers {
            @Suppress("UNCHECKED_CAST")
            val args = invocation.args[1] as Array<Any?>
            String.format(value(firstArg()), *args)
        }
    }

    /** An id that reads as code: snake_case or camelCase (`f12_placeholder`, `selectAll`). */
    private fun isCodeLike(id: String): Boolean =
        '_' in id || Regex("[a-z][A-Z]").containsMatchIn(id)

    @Test
    fun noExtraKeyRowShowsItsRawId() {
        val leaks = mutableListOf<String>()
        for (key in ExtraKeysPreference.extraKeys) {
            val lines = ExtraKeysPreference.rowLines(res, key)
            assertWithMessage("$key's row has a title").that(lines).isNotEmpty()
            for (line in lines) {
                val glyphId = key.none { it in 'a'..'z' || it in 'A'..'Z' }
                when {
                    line == key && !glyphId -> leaks += "$key: line '$line' is the id"
                    isCodeLike(key) && line.contains(key) -> leaks += "$key: line '$line' contains the id"
                    '_' in line -> leaks += "$key: line '$line' has an identifier underscore"
                }
            }
        }
        assertWithMessage("rows showing a raw key id").that(leaks).isEmpty()
    }

    /** The reported row: F12 shows its key-cap name and nothing that is an id. */
    @Test
    fun theF12RowReadsF12() {
        assertThat(ExtraKeysPreference.rowLines(res, "f12_placeholder")).containsExactly("F12")
        assertThat(ExtraKeysPreference.rowLines(res, "f11_placeholder")).containsExactly("F11")
    }

    /**
     * A combining mark that has a dead-key twin takes the twin's localized accent name
     * (`combining_aigu` was "Aigu", `combining_trema` "Trema": the French words in the ids).
     */
    @Test
    fun combiningMarksWithADeadKeyTwinUseTheAccentName() {
        for ((key, title) in listOf(
            "combining_aigu" to "Acute", "combining_trema" to "Umlaut",
            "combining_circonflexe" to "Circumflex", "combining_cedille" to "Cedilla",
            "combining_double_aigu" to "Double Acute", "combining_macron_below" to "Macron Below",
        )) {
            assertWithMessage(key).that(ExtraKeysPreference.keyTitle(res, key)).isEqualTo(title)
        }
    }

    /** The screen renders [ExtraKeysPreference.rowLines] and no separate id line. */
    @Test
    fun theScreenRendersOnlyTheRowLines() {
        val screen = File("src/main/kotlin/tribixbite/cleverkeys/activities/ExtraKeysConfigActivity.kt").readText()
        val item = screen.substringAfter("fun ExtraKeyItem(")
        assertThat(item).contains("ExtraKeysPreference.rowLines(context.resources, keyName)")
        assertWithMessage("no Text prints the key id").that(item).doesNotContain("text = keyName")
    }
}
