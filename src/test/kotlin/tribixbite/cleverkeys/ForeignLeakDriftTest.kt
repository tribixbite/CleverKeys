package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import com.google.gson.JsonParser
import org.junit.Test
import tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader
import java.io.File

/**
 * Another language's contraction keys stay out of the shipped dictionaries (maintainer decisions
 * D1/D2, 2026-12-01; review and evidence: `docs/eval/2026-12-01-foreign-leaks.md`).
 *
 * Web text in every language holds English, and wordfreq counts `I'm` typed without its
 * apostrophe as the token `im` (and the split-off tail of `don't` as `nt`). `build_wordlist.py`
 * kept such tokens in band 1, so the French, Spanish, Italian, Portuguese and Swedish lists all
 * held `im` (rank 140-151) and six lists held `nt`; the English list held French `cest`. Effects:
 *
 *  - the collision guard is membership-only (`ContractionCollisionDemotion`,
 *    `contraction_collisions_<lang>.json`): with English and French active a typed `im` was no
 *    longer rewritten to `I'm`, because `im` "was a French word";
 *  - the same entries were tap and swipe candidates of a language that has no such word.
 *
 * Two mechanisms, both pinned here over the SHIPPED files:
 *
 *  1. the reviewed drops in `scripts/dictionaries/<lang>/<lang>_junk_blocklist.txt` (en:
 *     `en_blocklist.txt`), read by this test, so an entry added there and not regenerated into
 *     the assets fails;
 *  2. the builder's ghost rule (`build_wordlist.py`, `GHOST_SOURCE`): an English REPLACE key
 *     with no strict attestation in the target language is dropped. [ENGLISH_KEYS_KEPT] is the
 *     complete list of English REPLACE keys each list may hold, each a word of that language, so
 *     a rebuild that admits a new one (`youre`, `thats`) fails by name.
 *
 * It also pins the words the review KEPT, so an over-eager rule or blocklist fails too.
 *
 * Pure JVM. Project root as CWD (same convention as [AccentSpellingDriftTest]).
 */
class ForeignLeakDriftTest {

    private companion object {
        const val DICT = "src/main/assets/dictionaries"

        /** The bundled non-English lists the review covered. */
        val LANGS = listOf("fr", "de", "es", "it", "pt", "sv")

        /** The reviewed drops, by name (the junk blocklists must hold at least these). */
        val DROPPED: Map<String, List<String>> = mapOf(
            "fr" to listOf("im", "nt", "ive"),
            "es" to listOf("im", "nt"),
            "it" to listOf("im", "nt"),
            "pt" to listOf("im", "nt"),
            "sv" to listOf("im"),
            // `ber` (2026-12-02, list-audit queue): über with its ü lost, hyphenation splits, `ber.`.
            // `warscheinlich` (2026-12-23, language bench): wahrscheinlich without its first h.
            "de" to listOf("nt", "ber", "warscheinlich"),
        )

        /**
         * Queue rows reviewed and KEPT on 2026-12-02 (`docs/eval/2026-12-01-foreign-leaks.md`,
         * "List-audit follow-up"). Italian `dell`, `dall`, `sull`, `nell`, `quell`, `quest` are the
         * clitics of the elided articulated prepositions and demonstratives (`ElisionRule`): a
         * swipe or bar tap of the clitic followed by the apostrophe key is how `dall'` is typed
         * without swiping the whole elision, and the French list keeps `jusqu`, `lorsqu`, `qu` the
         * same way. `piú` is the acute-accent house style (Einaudi), kept by the 2026-11-19 review.
         */
        val QUEUE_KEPT: Map<String, List<String>> = mapOf(
            "it" to listOf("dell", "dall", "sull", "nell", "quell", "quest", "piú", "più"),
            "fr" to listOf("jusqu", "lorsqu", "qu"),
        )

        /**
         * English REPLACE keys a list holds on purpose: each is a word of that language.
         * `dont` (whose), `entracte`; `im` (in dem), `destaing` (a German table key of its own);
         * `whats` (WhatsApp, everyday Brazilian Portuguese); `hed` (heath) and `nt` (chat
         * Swedish for `inte`).
         */
        val ENGLISH_KEYS_KEPT: Map<String, Set<String>> = mapOf(
            "fr" to setOf("dont", "entracte"),
            "de" to setOf("im", "destaing"),
            "es" to emptySet(),
            "it" to emptySet(),
            "pt" to setOf("whats"),
            "sv" to setOf("hed", "nt"),
        )

        /**
         * English words that are also PAIRED contraction bases (`he'll`, `we'll`, `she'll`,
         * `we're`). The ghost rule never judges them: whether a list should hold English words
         * is the separate, unapproved question "R2". Pinned so a later rule cannot drop them
         * unnoticed; each is in the named list at the 2026-12-01 build.
         */
        val PAIRED_BASES_KEPT: Map<String, List<String>> = mapOf(
            "fr" to listOf("hell", "shell"),
            "de" to listOf("hell", "shell", "well", "were"),
            "es" to listOf("shell"),
            "it" to listOf("shell", "well"),
            "pt" to listOf("hell", "shell", "well", "were"),
            "sv" to listOf("hell", "shell", "well", "were", "hes"),
        )

        fun lexicon(lang: String): Set<String> {
            val file = File("$DICT/${lang}_enhanced.bin")
            check(file.isFile) { "expected ${file.path} (run from project root)" }
            return file.inputStream().use { CkdtDictionaryReader.readEntries(it) }.mapTo(HashSet()) { it.word }
        }

        fun jsonObject(name: String): Map<String, String> =
            JsonParser.parseString(File("$DICT/$name").readText()).asJsonObject.entrySet()
                .associate { (k, v) -> k to (if (v.isJsonPrimitive) v.asString else v.toString()) }

        /** `word  # reason` lines of a curation file; `#` lines are comments. */
        fun curated(path: String): Map<String, String> {
            val file = File(path)
            check(file.isFile) { "expected $path (run from project root)" }
            return file.readLines().mapNotNull { line ->
                val word = line.substringBefore('#').trim()
                if (word.isEmpty()) null else word to line.substringAfter('#', "").trim()
            }.toMap()
        }

        /**
         * The English REPLACE keys as the app holds them: `contractions_non_paired.json` and
         * `contractions_en.json` entries whose display form has an apostrophe, minus every
         * pairing base (`ContractionManager.loadEnglishBase`; the builder's
         * `english_replace_keys`).
         */
        val englishReplaceKeys: Set<String> by lazy {
            val paired = jsonObject("contraction_pairings.json").keys.mapTo(HashSet()) { it.lowercase() }
            (jsonObject("contractions_non_paired.json") + jsonObject("contractions_en.json"))
                .filter { (key, form) -> '\'' in form && key.all { it.isLetter() } }
                .keys.mapTo(HashSet()) { it.lowercase() } - paired
        }
    }

    @Test
    fun `each junk blocklist names its reviewed drops, each with a reason`() {
        for (lang in LANGS) {
            val blocked = curated("scripts/dictionaries/$lang/${lang}_junk_blocklist.txt")
            assertWithMessage("$lang junk blocklist misses reviewed drops")
                .that(DROPPED.getValue(lang).filter { it !in blocked }).isEmpty()
            assertWithMessage("$lang junk blocklist entries without a reason")
                .that(blocked.filterValues { it.isEmpty() }.keys).isEmpty()
            // A word kept on review must not also be blocked.
            assertWithMessage("$lang junk blocklist drops a word the review kept")
                .that(blocked.keys.filter { it in ENGLISH_KEYS_KEPT.getValue(lang) }).isEmpty()
        }
        assertWithMessage("en_blocklist.txt names cest")
            .that(curated("scripts/dictionaries/en/en_blocklist.txt")).containsKey("cest")
    }

    @Test
    fun `no dictionary holds a word its junk blocklist drops`() {
        for (lang in LANGS) {
            val words = lexicon(lang)
            val blocked = curated("scripts/dictionaries/$lang/${lang}_junk_blocklist.txt").keys
            assertWithMessage("${lang}_enhanced.bin still holds junk-blocklisted words: re-run " +
                "`python3 scripts/build_wordlist.py --lang $lang --write`")
                .that(blocked.filter { it in words }).isEmpty()
        }
    }

    @Test
    fun `the English lists no longer hold French cest`() {
        val bin = lexicon("en")
        val json = JsonParser.parseString(File("$DICT/en_enhanced.json").readText()).asJsonObject.keySet()
        assertWithMessage("en_enhanced.bin").that(bin).doesNotContain("cest")
        assertWithMessage("en_enhanced.json").that(json).doesNotContain("cest")
        // The French list keeps its own key, which is what shows `c'est`.
        assertWithMessage("fr_enhanced.bin").that(lexicon("fr")).contains("cest")
        assertWithMessage("contractions_fr.json cest").that(jsonObject("contractions_fr.json")["cest"]).isEqualTo("c'est")
    }

    @Test
    fun `a list holds an English contraction key only when it is a word of that language`() {
        for (lang in LANGS) {
            val held = lexicon(lang).filterTo(sortedSetOf<String>()) { it in englishReplaceKeys }
            assertWithMessage("$lang: English REPLACE keys in ${lang}_enhanced.bin (a new one is a leak: " +
                "see the ghost rule in scripts/build_wordlist.py, or add the word to ENGLISH_KEYS_KEPT with its meaning)")
                .that(held).isEqualTo(ENGLISH_KEYS_KEPT.getValue(lang).toSortedSet())
        }
    }

    @Test
    fun `words the review kept are still there`() {
        val en = lexicon("en")
        // `jai`: the name Jai and jai alai (AOSP lists it); `ques`: hunspell en_US accepts it and
        // it is the informal short form of `questions`; `lamour`: a name (the builder's guard).
        assertWithMessage("English words kept on review").that(listOf("jai", "ques", "lamour", "im", "nt", "ive").filter { it !in en }).isEmpty()
        for (lang in LANGS) {
            val words = lexicon(lang)
            assertWithMessage("$lang: PAIRED English bases (not judged by the ghost rule)")
                .that(PAIRED_BASES_KEPT.getValue(lang).filter { it !in words }).isEmpty()
        }
    }

    @Test
    fun `queue rows the review kept are still list words and not blocked`() {
        for ((lang, words) in QUEUE_KEPT) {
            assertWithMessage("$lang: words the list-audit review kept").that(words.filter { it !in lexicon(lang) }).isEmpty()
            val blocked = curated("scripts/dictionaries/$lang/${lang}_junk_blocklist.txt").keys +
                curated("scripts/dictionaries/$lang/${lang}_blocklist.txt").keys
            assertWithMessage("$lang: kept words blocklisted").that(words.filter { it in blocked }).isEmpty()
        }
    }

    @Test
    fun `the collision sidecars follow the lists`() {
        val en = JsonParser.parseString(File("$DICT/contraction_collisions_en.json").readText()).asJsonObject
        // Only German holds `im` now, so only an English + German user keeps a typed `im`.
        assertWithMessage("collisions_en im").that(en.getAsJsonArray("im").map { it.asString }).containsExactly("de")
        // `nt` stays a word of Swedish alone.
        assertWithMessage("collisions_en nt").that(en.getAsJsonArray("nt").map { it.asString }).containsExactly("sv")
        assertWithMessage("collisions_en ive").that(en.has("ive")).isFalse()
        val fr = JsonParser.parseString(File("$DICT/contraction_collisions_fr.json").readText()).asJsonObject
        // English no longer holds `cest`: French + English rewrites it to `c'est` again.
        assertWithMessage("collisions_fr cest lists en")
            .that(fr.getAsJsonArray("cest")?.map { it.asString }.orEmpty()).doesNotContain("en")
    }

    @Test
    fun `no next-word model names a dropped word`() {
        for (lang in LANGS.filter { StaticLmLanguageData.asset(it).isFile }) {
            val lm = StaticContextLm.parse(StaticLmLanguageData.asset(lang).readBytes())
            val blocked = curated("scripts/dictionaries/$lang/${lang}_junk_blocklist.txt").keys
            assertWithMessage("$lang.cklm names junk-blocklisted words").that(blocked.filter { lm.contains(it) }).isEmpty()
        }
        assertWithMessage("en.cklm names cest")
            .that(StaticContextLm.parse(StaticLmLanguageData.asset("en").readBytes()).contains("cest")).isFalse()
    }
}
