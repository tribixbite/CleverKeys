package tribixbite.cleverkeys.backup

import android.util.Log
import android.util.Xml
import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.kxml2.io.KXmlParser

/**
 * Which keys that start other apps a backup would add ([ImportedIntents]), through the real plan
 * builder: an import asks about exactly these. Mock tier for the layout XML parser, as in
 * `LayoutIntentsTest`.
 */
class ImportedIntentsTest {

    private val screen = ScreenMetrics(1080, 2400, 3.0f)

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        mockkStatic(Xml::class)
        every { Xml.newPullParser() } answers { KXmlParser() }
    }

    @After
    fun teardown() = unmockkAll()

    private fun json(name: String) = """{"name":"$name","action":"android.intent.action.VIEW"}"""
    private fun key(name: String) = "go:intent:'${json(name)}'"

    private fun layouts(vararg keys: String) = JsonArray().apply {
        add("latn_qwerty_us")
        keys.forEach { value ->
            add(JsonObject().apply {
                addProperty("kind", "custom")
                addProperty("xml", """<keyboard><row><key key0="a" ne="${value.replace("\"", "&quot;")}"/></row></keyboard>""")
            })
        }
    }

    private fun extraKeys(vararg keys: String) = JsonArray().apply { keys.forEach(::add) }

    /** Short swipes: direction to (action type, action value), all on "a". */
    private fun swipes(vararg entries: Triple<String, String, String>) = JsonObject().apply {
        addProperty("version", 2)
        add("mappings", JsonObject().apply {
            add("a", JsonObject().apply {
                entries.forEach { (direction, type, value) ->
                    add(direction, JsonObject().apply {
                        addProperty("displayText", "x")
                        addProperty("actionType", type)
                        addProperty("actionValue", value)
                    })
                }
            })
        })
    }

    private fun plan(
        layouts: JsonArray? = null,
        extraKeys: JsonArray? = null,
        swipes: JsonObject? = null,
        current: Map<String, Any?> = emptyMap(),
        currentSwipes: String? = null,
    ): SettingsImportPlan {
        val file = JsonObject().apply {
            add("preferences", JsonObject().apply {
                layouts?.let { add("layouts", it) }
                extraKeys?.let { add("custom_extra_keys", it) }
            })
            swipes?.let { add("short_swipe_customizations", it) }
        }
        return SettingsImportPlanBuilder.fromJson(
            file.toString(), current, screen, currentShortSwipeRawJson = currentSwipes,
        )
    }

    private fun SettingsImportPlan.asked(
        excluded: Set<String> = emptySet(),
        mode: ShortSwipeImportMode = ShortSwipeImportMode.REPLACE,
    ) = newIntents.written(excluded, mode).map { JsonParser.parseString(it).asJsonObject.get("name").asString }

    @Test
    fun aLayoutsIntentIsFound() {
        assertThat(plan(layouts = layouts(key("layout"))).asked()).containsExactly("layout")
    }

    @Test
    fun anExtraKeysIntentIsFoundAlsoInsideAMacro() {
        val keys = extraKeys("tab", key("extra"), "m:'x',intent:'${json("macro")}'")
        assertThat(plan(extraKeys = keys).asked()).containsExactly("extra", "macro")
    }

    /**
     * The one custom layout of configs before the layout list: on a new phone, where the keyboard
     * has not run yet, `Config.migrate` still turns it into a layout after the import.
     */
    @Test
    fun theOldCustomLayoutSettingIsReadToo() {
        val xml = layouts(key("old")).get(1).asJsonObject.get("xml")
        val file = JsonObject().apply { add("preferences", JsonObject().apply { add("custom_layout", xml) }) }
        val p = SettingsImportPlanBuilder.fromJson(file.toString(), emptyMap(), screen)
        assertThat(p.changes.map { it.key }).containsExactly("custom_layout")
        assertThat(p.asked()).containsExactly("old")
    }

    /** A COMMAND short swipe is pressed as the key it names, so a key definition starts an intent too. */
    @Test
    fun aShortSwipesIntentIsFoundAsAnActionAndInsideACommand() {
        val p = plan(swipes = swipes(
            Triple("N", "INTENT", json("action")),
            Triple("S", "COMMAND", key("command")),
            Triple("E", "COMMAND", "m:'x',intent:'${json("macro")}'"),
            Triple("W", "COMMAND", "copy"),
            Triple("NE", "TEXT", key("only typed")),
        ))
        assertThat(p.asked()).containsExactly("action", "command", "macro")
    }

    @Test
    fun whatThePhoneAlreadyHasIsNotNewWhereverItIs() {
        val same = arrayOf(key("one"), key("two"))
        val file = swipes(Triple("N", "INTENT", json("three")), Triple("S", "INTENT", json("four")))
        val p = plan(
            layouts = layouts(*same), swipes = file,
            current = mapOf("custom_extra_keys" to extraKeys(*same).toString()),
            currentSwipes = swipes(Triple("E", "INTENT", json("three"))).toString(),
        )
        assertThat(p.asked()).containsExactly("four")
    }

    /** The same intent written differently (spaces, field order) is not a new one. */
    @Test
    fun anIntentIsComparedByWhatItStartsNotByItsText() {
        val reordered = """{ "action":"android.intent.action.VIEW", "name":"one" }"""
        val p = plan(
            swipes = swipes(Triple("N", "INTENT", reordered)),
            currentSwipes = swipes(Triple("N", "INTENT", json("one"))).toString(),
        )
        assertThat(p.asked()).isEmpty()
    }

    @Test
    fun restoringTheSameSetupAsksNothing() {
        val installed = layouts(key("one"))
        val stored = swipes(Triple("N", "INTENT", json("two")))
        val p = plan(
            layouts = installed, extraKeys = extraKeys(key("three")), swipes = stored,
            current = mapOf(
                "layouts" to installed.toString(), "custom_extra_keys" to extraKeys(key("three")).toString(),
            ),
            currentSwipes = stored.toString(),
        )
        assertThat(p.asked()).isEmpty()
    }

    @Test
    fun unreadableShortSwipesOfThePhoneCountAsNone() {
        val p = plan(swipes = swipes(Triple("N", "INTENT", json("one"))), currentSwipes = "not json")
        assertThat(p.asked()).containsExactly("one")
    }

    @Test
    fun mergeAndReplaceWriteTheFilesShortSwipesAndSkipDoesNot() {
        val p = plan(layouts = layouts(key("layout")), swipes = swipes(Triple("N", "INTENT", json("swipe"))))
        assertThat(p.asked(mode = ShortSwipeImportMode.MERGE)).containsExactly("layout", "swipe")
        assertThat(p.asked(mode = ShortSwipeImportMode.REPLACE)).containsExactly("layout", "swipe")
        assertThat(p.asked(mode = ShortSwipeImportMode.SKIP)).containsExactly("layout")
    }

    @Test
    fun aSettingTheUserLeavesOutIsNotAskedAbout() {
        val p = plan(layouts = layouts(key("layout")), extraKeys = extraKeys(key("extra")))
        assertThat(p.asked(excluded = setOf("layouts"))).containsExactly("extra")
        assertThat(p.asked(excluded = setOf("layouts", "custom_extra_keys"))).isEmpty()
    }

    @Test
    fun anIntentInSeveralPlacesIsListedOnce() {
        val p = plan(
            layouts = layouts(key("one")), extraKeys = extraKeys(key("one")),
            swipes = swipes(Triple("N", "INTENT", json("one"))),
        )
        assertThat(p.asked()).containsExactly("one")
    }

    /**
     * What cannot be parsed is read by the same parsers when the keyboard runs, which make a key
     * that types, or nothing, of it: it starts no app, so it is not listed.
     */
    @Test
    fun whatTheKeyboardCannotUseStartsNothingAndIsNotListed() {
        val broken = JsonArray().apply {
            add(JsonObject().apply { addProperty("kind", "custom"); addProperty("xml", "<keyboard><row>") })
        }
        val p = plan(
            layouts = broken,
            extraKeys = extraKeys("go:intent:'", "go:intent:'not json'"),
            swipes = swipes(Triple("N", "INTENT", "not json"), Triple("S", "NO_SUCH_TYPE", json("x"))),
        )
        assertThat(p.asked()).isEmpty()
        assertThat(plan(swipes = swipes(Triple("NOWHERE", "INTENT", json("x")))).asked()).isEmpty()
    }
}
