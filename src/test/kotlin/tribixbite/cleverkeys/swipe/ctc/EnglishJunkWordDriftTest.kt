package tribixbite.cleverkeys.swipe.ctc

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.gson.JsonParser
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.ContractionManager
import tribixbite.cleverkeys.StaticContextLm
import tribixbite.cleverkeys.swipe.ContractionOverlay
import tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader
import java.io.File

/**
 * Junk English words stay out of every shipped English lexicon (maintainer requests 2026-11-29:
 * remove `youl`, then `wel`/`hel`/`shel`/`wer` and a deeper pass over typo and dropped-letter
 * forms, [REMOVED]; the review and the borderline words kept are in
 * `docs/audit/2026-11-29-english-junk-words.md`).
 *
 * `youl` is not a word. wordfreq gives it zipf 1.93 (web text that dropped one `l` of `you'll`),
 * and the AOSP word list accepts it, so `build_wordlist.py` kept it in band 2. It then sat in the
 * tap dictionary (`en_enhanced.bin`) and the CTC swipe lexicon (`en_enhanced.json`): typed `youl`
 * was a dictionary word the bar showed and space kept, and on a swipe it competed with the
 * contraction key `youll` for the same y-o-u-l trace (a single swiped `l` is the same path).
 *
 * `youl` is NOT a contraction key: `you'll` is displayed from `youll` (`contractions_non_paired.json`,
 * `contractions_en.json`, attested at 208 in `contraction_frequencies_en.json`), so it was removed
 * as a word through `scripts/dictionaries/en/en_blocklist.txt` and the assets were regenerated
 * with `python3 scripts/build_wordlist.py --lang en --write`.
 *
 * This test reads the blocklist itself, so an entry added there and not regenerated into the
 * assets fails here (the same contract as `AccentSpellingDriftTest` for the other languages).
 * The tap side (typed `youl` offers `you'll`) is pinned in the mock tier by
 * `SpaceCommitPreviewTest`, which drives the real `WordPredictor`.
 *
 * Pure JVM: the CTC part decodes synthetic emissions over the REAL shipped trie (the EN_JSON
 * strip loader plus alias-key injection, as [tribixbite.cleverkeys.swipe.CtcReplayEngine] builds
 * it), the method of [CtcContractionRankingTest]. Project root as CWD.
 */
class EnglishJunkWordDriftTest {

    private companion object {
        const val DICT = "src/main/assets/dictionaries"
        const val BLOCKLIST = "scripts/dictionaries/en/en_blocklist.txt"
        const val LM = "src/main/assets/lm/en.cklm"
        val AZ = ('a'..'z').toList().toCharArray()

        /**
         * Every word the 2026-11-29 passes removed (98,140 → 98,099 with `youl`). Each is rejected by
         * hunspell en_US and aspell en_US/en_GB/en_CA/en_AU in every case form; none is a contraction
         * key, an allowlist word or a next-word model word.
         */
        val REMOVED = listOf(
            // Dropped letters of a contraction (you'll, he'll, she'll, we'll, we're, haven't).
            "youl", "hel", "shel", "wel", "wer", "havnt",
            // Misspellings whose correction is far more frequent.
            "accomodate", "accomodation", "adminstration", "anser", "ballance", "belive", "carful",
            "definetly", "embarassed", "embarassing", "equiped", "fransisco", "inadvertantly",
            "incidently", "occured", "occuring", "orignal", "pallette", "pannel", "prefered",
            "slighty", "sory", "stoping", "tommorow", "transfered", "tripple", "ukranian", "untill",
            "wierd",
            // Dropped- or swapped-letter fragments of frequent words.
            "coul", "fcat", "mazing", "nable", "stong", "wno",
        )

        /** The shipped CTC lexicon (`en_enhanced.json`), word → byte frequency. */
        lateinit var json: LinkedHashMap<String, Double>

        /** The shipped tap dictionary's words (`en_enhanced.bin`, CKDT). */
        lateinit var bin: Set<String>

        /** The shipped EN CTC trie after alias injection, as the adapter builds it. */
        lateinit var trie: CtcLexiconTrie

        /** REPLACE mappings (`contractions_non_paired.json`): alias key → display form. */
        lateinit var nonPaired: Map<String, String>

        /** Shipped pairings, parsed by the production parser. */
        lateinit var pairings: Map<String, List<ContractionManager.PairedVariant>>

        @BeforeClass
        @JvmStatic
        fun loadShippedAssets() {
            val jsonFile = File("$DICT/en_enhanced.json")
            check(jsonFile.isFile) { "expected ${jsonFile.path} (run from project root)" }
            json = LinkedHashMap()
            for ((w, f) in JsonParser.parseString(jsonFile.readText()).asJsonObject.entrySet()) {
                json[w] = f.asDouble
            }
            bin = File("$DICT/en_enhanced.bin").inputStream()
                .use { CkdtDictionaryReader.readEntries(it) }
                .mapTo(HashSet()) { it.word }

            nonPaired = objectOf("contractions_non_paired.json")
            pairings = ContractionManager.parsePairings(File("$DICT/contraction_pairings.json").readText())

            // The adapter's EN_JSON branch: strip loader, then every alias key injected one below
            // the rarest real word, raised to its attested frequency where the table has one.
            trie = CtcLexiconTrie.loadStrippingNonAlphabet(AZ, json)
            val aliasKeys = LinkedHashSet<String>()
            aliasKeys += objectOf("contractions_en.json").keys
            aliasKeys += nonPaired.keys
            aliasKeys += pairings.keys
            CtcContractionKeys.inject(
                trie, aliasKeys, CtcContractionKeys.derivedFloor(json.values),
                CtcContractionKeys.parseAttestedFrequencies(File("$DICT/contraction_frequencies_en.json").readText()),
            )
        }

        private fun objectOf(name: String): Map<String, String> =
            JsonParser.parseString(File("$DICT/$name").readText()).asJsonObject.entrySet()
                .associate { (k, v) -> k to v.asString }

        /** Log-emissions spelling [word] confidently, blank-separated (as `CtcContractionRankingTest`). */
        fun spell(word: String, confidence: Float = -0.05f, floor: Float = -9f): CtcEmissions {
            val blank = AZ.size
            val cols = AZ.size + 1
            val peaks = mutableListOf(blank)
            for (ch in word) {
                peaks += (ch - 'a')
                peaks += blank
            }
            val values = FloatArray(peaks.size * cols) { floor }
            peaks.forEachIndexed { t, peak -> values[t * cols + peak] = confidence }
            return CtcEmissions(values, peaks.size, cols)
        }

        fun decode(emissions: CtcEmissions): List<String> =
            CtcBeamDecoder.decode(emissions, trie, CtcScoringParams.presetFor("en", topK = 8)).map { it.word }

        /** The slate after the shipped English display overlay (REPLACE + paired). */
        fun displayed(slate: List<String>): List<String> {
            val ordinals = CtcLexiconMerge.ordinals(CtcLexiconMerge.merge(json.map { it.key to it.value }, emptyList(), emptySet()))
            return ContractionOverlay.apply(
                slate, slate.indices.map { 1000 - it * 10 },
                pairedVariants = { base -> pairings[base]?.map { it.contraction } },
                nonPairedMapping = { nonPaired[it] },
                wordOrdinal = { ordinals[it] },
                pairedVariantFrequency = { base, variant ->
                    pairings[base]?.firstOrNull { it.contraction == variant }?.frequency
                },
                baseFrequency = { json[it]?.toInt() },
            ).first
        }
    }

    /** Words of the en blocklist (`word  # reason` or bare; `#` lines are comments). */
    private val blocked: List<String> by lazy {
        File(BLOCKLIST).readLines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }
    }

    @Test
    fun `youl is blocklisted and absent from the tap dictionary, the CTC lexicon and the next-word model`() {
        assertWithMessage("en_blocklist.txt must name youl").that(blocked).contains("youl")
        assertWithMessage("en_enhanced.bin (tap dictionary)").that(bin).doesNotContain("youl")
        assertWithMessage("en_enhanced.json (CTC swipe lexicon)").that(json.keys).doesNotContain("youl")
        assertWithMessage("the CTC trie after alias injection").that(trie.contains("youl")).isFalse()
        assertWithMessage("en.cklm (next-word model)")
            .that(StaticContextLm.parse(File(LM).readBytes()).contains("youl")).isFalse()
    }

    @Test
    fun `every removed word is blocklisted and absent from both lexicons, the CTC trie and the model`() {
        val lm = StaticContextLm.parse(File(LM).readBytes())
        assertWithMessage("removed words missing from en_blocklist.txt").that(REMOVED.filter { it !in blocked }).isEmpty()
        assertWithMessage("removed words still in en_enhanced.bin").that(REMOVED.filter { it in bin }).isEmpty()
        assertWithMessage("removed words still in en_enhanced.json").that(REMOVED.filter { it in json }).isEmpty()
        assertWithMessage("removed words in the CTC trie after alias injection")
            .that(REMOVED.filter { trie.contains(it) }).isEmpty()
        assertWithMessage("removed words named by en.cklm").that(REMOVED.filter { lm.contains(it) }).isEmpty()
        assertWithMessage("a removed word is a contraction key")
            .that(REMOVED.filter { it in nonPaired || it in pairings }).isEmpty()
    }

    @Test
    fun `the corrections of the removed words stay`() {
        val kept = listOf(
            "you'll" to "youll", "he'll" to "hell", "she'll" to "shell", "we'll" to "well", "we're" to "were",
            "haven't" to "havent",
        )
        for ((_, key) in kept) assertWithMessage("alias key $key").that(bin).contains(key)
        assertWithMessage("real words next to the removed forms").that(
            listOf("accommodate", "believe", "definitely", "occurred", "until", "weird", "could", "strong", "fact")
                .filter { it !in bin },
        ).isEmpty()
    }

    @Test
    fun `a single-l swipe of we'll no longer decodes wel`() {
        val slate = decode(spell("wel"))
        assertWithMessage("decoded slate for w-e-l").that(slate).doesNotContain("wel")
        assertWithMessage("decoded slate for w-e-l").that(slate).contains("well")
    }

    @Test
    fun `no blocklisted word is in either shipped English lexicon`() {
        assertWithMessage("blocklisted words in en_enhanced.bin — re-run " +
            "`python3 scripts/build_wordlist.py --lang en --write`")
            .that(blocked.filter { it in bin }).isEmpty()
        assertWithMessage("blocklisted words in en_enhanced.json — re-run " +
            "`python3 scripts/build_wordlist.py --lang en --write`")
            .that(blocked.filter { it in json }).isEmpty()
        assertWithMessage("the two English lexicons hold the same words").that(bin).isEqualTo(json.keys)
    }

    @Test
    fun `you'll is still a contraction displayed from youll, and youll stays reachable`() {
        assertThat(nonPaired["youll"]).isEqualTo("you'll")
        assertThat(objectOf("contractions_en.json")["youll"]).isEqualTo("you'll")
        assertWithMessage("youll is a REPLACE key, not a pairing base").that(pairings).doesNotContainKey("youll")
        assertWithMessage("the tap dictionary still holds the alias key").that(bin).contains("youll")
        assertWithMessage("the CTC trie still holds the alias key").that(trie.contains("youll")).isTrue()
    }

    @Test
    fun `a swipe spelling you'll decodes youll and shows you'll first`() {
        val slate = decode(spell("youll"))
        assertWithMessage("decoded slate for y-o-u-l-l").that(slate.first()).isEqualTo("youll")
        assertThat(displayed(slate).first()).isEqualTo("you'll")
    }

    @Test
    fun `a single-l swipe no longer decodes youl and offers you'll`() {
        // A swipe over the l key once: the path of both `youl` and `youll`.
        val slate = decode(spell("youl"))
        assertWithMessage("decoded slate for y-o-u-l").that(slate).doesNotContain("youl")
        assertWithMessage("decoded slate for y-o-u-l").that(slate).contains("youll")
        assertThat(displayed(slate)).contains("you'll")
        assertThat(displayed(slate)).doesNotContain("youl")
    }
}
