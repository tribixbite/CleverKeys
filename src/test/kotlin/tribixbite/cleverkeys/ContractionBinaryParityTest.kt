package tribixbite.cleverkeys

import android.content.Context
import android.content.res.AssetManager
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.gson.JsonParser
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.FileInputStream

/**
 * `contractions.bin` says what the two JSON files say (audit 2026-12-02, H15).
 *
 * English contractions ship twice: the binary store the keyboard reads first
 * ([BinaryContractionLoader], through `EnglishContractionBase.binary`) and the JSON pair it falls
 * back to (`contractions_non_paired.json`, `contraction_pairings.json`), which is also what every
 * data test and the collision generator read. `scripts/generate_binary_contractions.py` derives the
 * binary from the JSON, by hand, after an edit. Forget it and the tests stay green on the JSON
 * while every device keeps the old binary: the edit never reaches a user. `BundledContraction-
 * DataTest` reads the binary for a handful of named keys (`etoo`, `lets`, `dart` …); this class
 * compares the whole of it, read by the production loader.
 *
 * It also pins the round trip the user sees for a REPLACE key: the display form carries an
 * apostrophe or hyphen (that is what the table is for), with the two recorded exceptions.
 *
 * Mock tier: the loader needs a `Context` and logs through `android.util.Log`.
 */
class ContractionBinaryParityTest {

    private val dictionaries = File("src/main/assets/dictionaries")
    private lateinit var context: Context

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        val assets = mockk<AssetManager>()
        every { assets.open(any()) } answers { FileInputStream(File("src/main/assets", firstArg<String>())) }
        context = mockk()
        every { context.assets } returns assets
    }

    @After
    fun tearDown() = unmockkAll()

    private fun binary(): BinaryContractionLoader.ContractionData {
        val data = BinaryContractionLoader.loadContractions(context, "dictionaries/contractions.bin")
        assertWithMessage("contractions.bin loads through the production loader").that(data).isNotNull()
        return data!!
    }

    /** `contractions_non_paired.json`: REPLACE key → display form, as written. */
    private fun nonPairedJson(): Map<String, String> =
        JsonParser.parseString(File(dictionaries, "contractions_non_paired.json").readText()).asJsonObject
            .entrySet().associate { it.key to it.value.asString }

    /** Every `contraction` value of `contraction_pairings.json`, lowercase as the binary stores them. */
    private fun pairingFormsJson(): Set<String> =
        JsonParser.parseString(File(dictionaries, "contraction_pairings.json").readText()).asJsonObject
            .entrySet().flatMapTo(HashSet()) { (_, variants) ->
                variants.asJsonArray.map { it.asJsonObject.get("contraction").asString.lowercase() }
            }

    @Test
    fun theBinaryReplaceMapIsTheJsonReplaceMap() {
        val fromBinary = binary().nonPairedContractions
        val fromJson = nonPairedJson()
        assertThat(fromJson.size).isAtLeast(100) // 115 on 2026-12-03
        val differing = (fromBinary.keys + fromJson.keys).filter { fromBinary[it] != fromJson[it] }
            .map { "$it: bin=${fromBinary[it]} json=${fromJson[it]}" }
        assertWithMessage(
            "REPLACE mappings that differ between contractions.bin and contractions_non_paired.json " +
                "(regenerate with scripts/generate_binary_contractions.py)",
        ).that(differing).isEmpty()
    }

    @Test
    fun theBinaryKnowsEveryDisplayFormOfBothJsonFiles() {
        val known = binary().knownContractions.mapTo(HashSet()) { it.lowercase() }
        val expected = nonPairedJson().values.mapTo(HashSet()) { it.lowercase() } + pairingFormsJson()
        assertThat(pairingFormsJson().size).isAtLeast(1_000) // 1,188 on 2026-12-03
        // `knownContractions` is how the keyboard recognises a contraction in a prediction and
        // keeps autocorrect off it: a form missing here is a contraction the app may "correct".
        assertWithMessage("display forms of the JSON files the binary does not know")
            .that((expected - known).sorted().take(10)).isEmpty()
        assertWithMessage("display forms the binary knows that no JSON file lists (a stale binary)")
            .that((known - expected).sorted().take(10)).isEmpty()
    }

    @Test
    fun everyReplaceKeyDisplaysWithAnApostropheOrHyphen() {
        val joiners = charArrayOf('\'', '’', '-')
        val plain = binary().nonPairedContractions.filterValues { value -> value.none { it in joiners } }
        // The table's job is to put back the mark a swipe or an apostrophe-free tap cannot type.
        // A mapping without one is a spelling correction hiding in the contraction table, applied
        // on every path with no autocorrect setting able to turn it off.
        assertWithMessage("REPLACE mappings whose display form has no apostrophe or hyphen")
            .that(plain).isEqualTo(PLAIN_SPELLING_MAPPINGS)
        for ((key, value) in binary().nonPairedContractions) {
            assertWithMessage("'$key' → '$value' must change the key").that(value).isNotEqualTo(key)
            assertWithMessage("'$key' is apostrophe-free: it is what an engine decodes").that(key.any { it == '\'' || it == '’' }).isFalse()
        }
    }

    private companion object {
        /**
         * The two rows of the shipped table that are spelling corrections, not contractions.
         * Recorded, not endorsed: the set may only shrink.
         */
        val PLAIN_SPELLING_MAPPINGS = mapOf("ashole" to "asshole", "assole" to "asshole")
    }
}
