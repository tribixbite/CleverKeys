package tribixbite.cleverkeys.autocorrect

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.gson.JsonParser
import org.junit.Test
import java.io.File

/**
 * [ApostropheContractionRoute] over the shipped English and French REPLACE tables, merged as the
 * typing mappings hold them for en + fr (2026-12-02). Pure tier; project root as CWD.
 */
class ApostropheContractionRouteTest {

    private fun table(name: String): Map<String, String> =
        JsonParser.parseString(File("src/main/assets/dictionaries/$name").readText()).asJsonObject
            .entrySet().associate { (k, v) -> k to v.asString }

    /** Keys of `contraction_frequencies_<lang>.json`: the contractions the language attests. */
    private fun attested(lang: String): Set<String> {
        val file = File("src/main/assets/dictionaries/contraction_frequencies_$lang.json")
        return if (file.isFile) JsonParser.parseString(file.readText()).asJsonObject.keySet() else emptySet()
    }

    /**
     * en + fr as `ContractionManager.attestedApostropheForms` builds it: both REPLACE tables (taken
     * before the demotion), restricted to the attested keys.
     */
    private val enFr: Map<String, String> by lazy {
        val keys = attested("en") + attested("fr")
        HashMap<String, String>().apply {
            putAll(table("contractions_fr.json"))
            putAll(table("contractions_non_paired.json"))
            putAll(table("contractions_en.json"))
        }.filterKeys { it in keys }
    }

    private fun find(typed: String, forms: Map<String, String> = enFr, disabled: Set<String> = emptySet()) =
        ApostropheContractionRoute.find(typed, forms) { it in disabled }

    @Test
    fun theReportedTyposReachTheirContraction() {
        assertThat(find("dom't")).isEqualTo("don't")
        assertThat(find("c'esst")).isEqualTo("c'est")
        // Only the apostrophe misplaced.
        assertThat(find("do'nt")).isEqualTo("don't")
        // Curly apostrophe typed: matched the same way.
        assertThat(find("dom’t")).isEqualTo("don't")
    }

    @Test
    fun nothingWithoutAnActiveTableOrAnApostropheShape() {
        assertThat(find("dom't", forms = emptyMap())).isNull()
        assertThat(find("dont")).isNull()
        assertThat(find("'dont")).isNull()
        assertThat(find("dont'")).isNull()
        assertThat(find("rock'n'roll")).isNull()
        assertThat(find("do1't")).isNull()
        // Two edits away is no typo of a contraction here.
        assertThat(find("dpm't")).isNull()
    }

    /** An unattested table entry is no target: Italian `lhome` → `l'home` must not eat `l'homme`. */
    @Test
    fun anUnattestedTableEntryIsNoTarget() {
        // en + it: Italian ships no attestation table, so only English's attested keys remain.
        val enIt = (table("contractions_it.json") + table("contractions_non_paired.json") + table("contractions_en.json"))
            .filterKeys { it in attested("en") || it in attested("it") }
        assertThat(find("l'homme", forms = enIt)).isNull()
        // The raw Italian table would have taken it: the reason for the attestation filter.
        assertThat(find("l'homme", forms = table("contractions_it.json"))).isEqualTo("l'home")
    }

    @Test
    fun aDisabledKeyIsNoTarget() {
        assertThat(find("dom't", disabled = setOf("dont"))).isNull()
    }

    @Test
    fun theOtherSideOfTheApostropheMustBeTypedAsTheContractionHasIt() {
        // `c'esst`: the prefix `c` is intact; an edit that also changes the apostrophe's position
        // in the key (`ce'sst` → key `cesst`) is still the exact-key reading of nothing.
        assertThat(find("x'esst")).isNull()
        // Suffix `t` intact, prefix one substitution away.
        assertThat(find("cam't")).isEqualTo("can't")
    }

    /**
     * Latency: lookups only, no dictionary iteration. Measured per call over the attested
     * en + fr table; the bound is loose for a loaded CI host and still far below the
     * primary sweep's per-call cost (it walks the whole list).
     */
    @Test
    fun aCallCostsMicroseconds() {
        val inputs = listOf("dom't", "c'esst", "l'ecolle", "aujourd'hu", "wo'nt", "qu'ill")
        repeat(2_000) { for (w in inputs) find(w) } // warm-up
        val rounds = 5_000
        val start = System.nanoTime()
        repeat(rounds) { for (w in inputs) find(w) }
        val perCallUs = (System.nanoTime() - start) / 1_000.0 / (rounds * inputs.size)
        println("ApostropheContractionRoute: ${"%.2f".format(perCallUs)} µs per call (${enFr.size} keys)")
        assertWithMessage("µs per call").that(perCallUs).isLessThan(500.0)
    }
}
