package tribixbite.cleverkeys

import android.content.Context
import android.content.SharedPreferences
import android.content.res.AssetManager
import android.util.Log
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import tribixbite.cleverkeys.langpack.LanguagePackManager
import java.io.File
import java.io.FileInputStream

/**
 * [ContractionCollisionScanner] decides, when the user picks languages in Settings, which
 * contraction keys of an imported pack must not rewrite a real word of another active language
 * (`dont` is a French word; an English-only rule would turn it into `don't`). Its result is
 * cached and merged by `ContractionManager`. Coverage baseline 2026-12-02: `scan`, `cache` and
 * the mapping/lexicon readers were executed by no JVM test.
 *
 * Runs the real scanner over the real shipped assets (an AssetManager mock that serves
 * `src/main/assets`); language packs are files in a temporary folder.
 */
class ContractionCollisionScanTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var packs: LanguagePackManager
    private val storedPrefs = HashMap<String, String>()

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        val assets = mockk<AssetManager>()
        every { assets.open(any()) } answers { FileInputStream(File("src/main/assets", firstArg<String>())) }
        context = mockk(relaxed = true)
        every { context.assets } returns assets
        every { context.applicationContext } returns context

        // No pack installed unless a test installs one.
        packs = mockk()
        every { packs.getContractionsPath(any()) } returns null
        every { packs.getDictionaryPath(any()) } returns null
        mockkObject(LanguagePackManager.Companion)
        every { LanguagePackManager.getInstance(any()) } returns packs

        // The scanner's cache lives in the keyboard's preferences: a map behind the two calls it makes.
        val editor = mockk<SharedPreferences.Editor>()
        every { editor.putString(any(), any()) } answers { storedPrefs[firstArg()] = secondArg(); editor }
        every { editor.apply() } returns Unit
        val prefs = mockk<SharedPreferences>()
        every { prefs.getString(any(), any()) } answers { storedPrefs[firstArg()] ?: secondArg() }
        every { prefs.edit() } returns editor
        // @JvmStatic: the call compiles to a static method, which mockkObject does not intercept.
        mockkStatic(DirectBootAwarePreferences::get_shared_preferences)
        every { DirectBootAwarePreferences.get_shared_preferences(any()) } returns prefs
    }

    @After
    fun teardown() = unmockkAll()

    /** Installs a pack for [lang] whose contractions file is [mappings]. */
    private fun installPackContractions(lang: String, mappings: Map<String, String>) {
        val file = tmp.newFile("contractions_$lang.json")
        file.writeText(JSONObject(mappings).toString())
        every { packs.getContractionsPath(lang) } returns file
    }

    /** `key -> languages` of the shipped sidecar for [lang]. */
    private fun shippedSidecar(lang: String): Map<String, List<String>> {
        val obj = JSONObject(File("src/main/assets/dictionaries/contraction_collisions_$lang.json").readText())
        return obj.keys().asSequence().associateWith { key ->
            val langs = obj.getJSONArray(key)
            (0 until langs.length()).map(langs::getString)
        }
    }

    @Test
    fun `one language, or one language beside none, has nothing to collide with`() {
        val single = ContractionCollisionScanner.scan(context, setOf("en"))
        val withNone = ContractionCollisionScanner.scan(context, setOf("fr", "none", ""))

        assertEquals(ContractionCollisionScanner.Report(emptyMap(), 0, emptyList(), setOf("en")), single)
        assertEquals(ContractionCollisionScanner.Report(emptyMap(), 0, emptyList(), setOf("fr")), withNone)
        assertFalse(single.hasPackCollisions)
    }

    @Test
    fun `bundled French and English collide only where the shipped sidecars already say so`() {
        val report = ContractionCollisionScanner.scan(context, setOf("fr", "en"))

        // Nothing for the user to be warned about: no pack is installed, and every collision
        // between two bundled languages must already be in a shipped sidecar. A key here would
        // be a real word the runtime rewrites (the sidecar generator missed it).
        assertEquals("collisions the shipped sidecars miss", emptyMap<String, Set<String>>(), report.packCollisions)
        assertEquals(emptyList<Pair<String, String>>(), report.examples)
        assertEquals(setOf("fr", "en"), report.scannedLanguages)

        // And the sidecars carry no dead entry for this pair: each `fr`-sidecar key listing `en`
        // (and the reverse) is a collision the scanner still finds in the shipped data.
        val expected = shippedSidecar("fr").count { "en" in it.value } + shippedSidecar("en").count { "fr" in it.value }
        assertTrue("the shipped fr/en sidecars list collisions for this pair", expected > 0)
        assertEquals("collisions already covered by the shipped sidecars", expected, report.bundledCollisionCount)
    }

    @Test
    fun `region tags and case are folded before scanning`() {
        val report = ContractionCollisionScanner.scan(context, setOf("fr-CA", "EN"))

        assertEquals(setOf("fr", "en"), report.scannedLanguages)
        assertEquals(
            ContractionCollisionScanner.scan(context, setOf("fr", "en")).bundledCollisionCount,
            report.bundledCollisionCount,
        )
    }

    @Test
    fun `an imported pack's contraction that is an English word is reported for demotion`() {
        // A made-up pack language: `Table` (stored capitalised) is an English word, `zzqxv` is not.
        installPackContractions("xx", mapOf("Table" to "Ta'ble", "zzqxv" to "zz'qxv"))

        val report = ContractionCollisionScanner.scan(context, setOf("xx", "en"))

        assertEquals(mapOf("table" to setOf("en")), report.packCollisions)
        assertEquals(listOf("table" to "ta'ble"), report.examples)
        assertTrue(report.hasPackCollisions)
        // Nothing of `xx` is in a shipped sidecar, and it has no lexicon for English keys to hit.
        assertEquals(0, report.bundledCollisionCount)
    }

    @Test
    fun `a pack's contractions replace the bundled ones for its language`() {
        // The runtime loads a pack's contractions file INSTEAD of the bundled one. The French
        // pack here holds one key, so bundled French keys (`dont` among them) are not scanned.
        installPackContractions("fr", mapOf("table" to "ta'ble"))

        val report = ContractionCollisionScanner.scan(context, setOf("fr", "en"))

        assertEquals(mapOf("table" to setOf("en")), report.packCollisions)
        // Only the English keys that are French words remain covered by a sidecar.
        assertEquals(shippedSidecar("en").count { "fr" in it.value }, report.bundledCollisionCount)
    }

    @Test
    fun `at most five examples are kept, one per key`() {
        val words = listOf("table", "house", "water", "paper", "music", "river", "stone")
        installPackContractions("xx", words.associateWith { "$it'" })

        val report = ContractionCollisionScanner.scan(context, setOf("xx", "en", "fr"))

        assertEquals(words.toSet(), report.packCollisions.keys)
        assertEquals(5, report.examples.size)
        assertEquals("one example per key", 5, report.examples.map { it.first }.toSet().size)
        assertTrue(report.examples.all { (key, display) -> display == "$key'" })
        // `table` is a word of both other languages: both are recorded for it.
        assertEquals(setOf("en", "fr"), report.packCollisions["table"])
    }

    @Test
    fun `a cached scan is returned only for the language set it was computed for`() {
        installPackContractions("xx", mapOf("table" to "ta'ble"))
        val report = ContractionCollisionScanner.scan(context, setOf("xx", "en"))

        assertEquals(
            "nothing cached yet", emptyMap<String, Set<String>>(),
            ContractionCollisionScanner.cachedFor(context, setOf("xx", "en")),
        )

        ContractionCollisionScanner.cache(context, report)

        assertEquals(mapOf("table" to setOf("en")), ContractionCollisionScanner.cachedFor(context, setOf("xx", "en")))
        assertEquals(
            "order, case, a region tag and `none` do not change the language set",
            mapOf("table" to setOf("en")),
            ContractionCollisionScanner.cachedFor(context, setOf("EN", "none", "xx-YY")),
        )
        // The user switched the second language by a route that did not re-scan (a restored
        // backup): the cached table describes other languages and must not demote anything.
        assertEquals(emptyMap<String, Set<String>>(), ContractionCollisionScanner.cachedFor(context, setOf("xx", "de")))
        assertEquals(emptyMap<String, Set<String>>(), ContractionCollisionScanner.cachedFor(context, setOf("xx", "en", "fr")))
    }
}
