package tribixbite.cleverkeys.customization

import android.util.Log
import android.util.Xml
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.kxml2.io.KXmlParser

/**
 * Which intents saving a layout would add ([LayoutIntents]): Layout Manager asks before it saves
 * keys that start other apps, wherever in the file they are. Mock tier for the XML parser, as in
 * [LayoutSubkeyBuiltInLayoutsTest].
 */
class LayoutIntentsTest {

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        mockkStatic(Xml::class)
        every { Xml.newPullParser() } answers { KXmlParser() }
    }

    @After
    fun teardown() = unmockkAll()

    private fun json(name: String) = """{"name":"$name","action":"android.intent.action.VIEW"}"""
    private fun value(name: String) = "go:intent:'${json(name)}'".replace("\"", "&quot;")
    private fun layout(row: String, extra: String = "") = "<keyboard><row>$row</row>$extra</keyboard>"
    private val plain = layout("""<key key0="a"/>""")

    @Test
    fun everyPlaceAKeyCanHoldAnIntentIsFound() {
        val xml = layout(
            """<key key0="a" ne="${value("subkey")}" anticircle="${value("anticircle")}"/>""" +
                """<key key0="m:'x',intent:'${json("macro").replace("\"", "&quot;")}'"/>""",
            """<modmap><shift a="a" b="${value("modmap")}"/></modmap>""",
        )
        assertThat(LayoutIntents.added(plain, xml))
            .containsExactly(json("subkey"), json("anticircle"), json("macro"), json("modmap"))
    }

    @Test
    fun intentsTheSavedLayoutAlreadyHasAreNotAskedAboutAgain() {
        val before = layout("""<key key0="a" ne="${value("old")}"/>""")
        val after = layout("""<key key0="b" sw="${value("old")}" ne="${value("new")}"/>""")
        assertThat(LayoutIntents.added(before, before)).isEmpty()
        assertThat(LayoutIntents.added(before, after)).containsExactly(json("new"))
    }

    @Test
    fun aLayoutWithoutIntentsAndANewLayoutsEmptyTextAddNothing() {
        assertThat(LayoutIntents.added("", plain)).isEmpty()
        assertThat(LayoutIntents.added("", layout("""<key key0="a" ne="t:'__intent__:{}'"/>"""))).isEmpty()
    }

    @Test
    fun theDescriptionShowsWhatChoosesTheTargetNotOnlyTheName() {
        assertThat(LayoutIntents.describe("""{"name":"Copy","action":"a.b.C","data":"tel:1","packageName":"x.y","className":"x.y.Z"}"""))
            .isEqualTo("Copy · a.b.C · tel:1 · x.y · x.y.Z")
        assertThat(LayoutIntents.describe("not json")).isEqualTo("not json")
    }

    /** What a Termux intent runs is in its extras, so they are shown too. */
    @Test
    fun theDescriptionShowsTheExtras() {
        assertThat(LayoutIntents.describe("""{"name":"T","packageName":"com.termux","extras":{"PATH":"/bin/rm","ARGS":"-r"}}"""))
            .isEqualTo("T · com.termux · PATH=/bin/rm, ARGS=-r")
    }

    /** The text is whoever wrote the file's: it can neither hide its target nor fill the screen. */
    @Test
    fun theDescriptionIsBoundedAndHidesNothing() {
        val long = LayoutIntents.describe("""{"name":"${"n".repeat(5_000)}","action":"a.b.C","data":"${"d".repeat(5_000)}","packageName":"x.y"}""")
        assertThat(long).contains(" · a.b.C · ")
        assertThat(long).endsWith("… · x.y")
        assertThat(long.length).isLessThan(250)
        assertThat(LayoutIntents.describe("""{"name":"a\nb\u202Ec\u200Bd","packageName":"x.y"}""")).isEqualTo("a bcd · x.y")
        assertThat(LayoutIntents.describe("x\n\u202E" + "y".repeat(5_000))).isEqualTo("x " + "y".repeat(298) + "…")
    }

    /** Pre-tag audit 2026-12-27, 2.5: a broadcast or a service read like an activity. */
    @Test
    fun theDescriptionNamesATargetThatIsNotAScreen() {
        assertThat(LayoutIntents.describe("""{"name":"T","targetType":"SERVICE","packageName":"x.y"}""")).isEqualTo("T · service · x.y")
        assertThat(LayoutIntents.describe("""{"name":"T","targetType":"BROADCAST","action":"a.b.C"}""")).isEqualTo("T · broadcast · a.b.C")
        assertThat(LayoutIntents.describe("""{"name":"T","targetType":"ACTIVITY","action":"a.b.C"}""")).isEqualTo("T · a.b.C")
    }
}
