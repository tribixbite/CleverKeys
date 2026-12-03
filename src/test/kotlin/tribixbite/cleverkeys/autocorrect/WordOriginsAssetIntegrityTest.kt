package tribixbite.cleverkeys.autocorrect

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import tribixbite.cleverkeys.BinaryDictionaryParser
import tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader
import java.io.File

/**
 * The shipped word-origin tables (`assets/dictionaries/word_origins_<lang>.tsv`) as the autocorrect
 * gate reads them, on the pure tier (audit 2026-12-02, H15; the tables are audit item D1).
 *
 * The tables decide which words of a bundled list space may correct TO when their origin language
 * is not active: French alone must never turn `teh` into `the`, and must still turn `ets` into
 * `est`. `CorrectionLanguageDriftTest` proves that through the real predictor, but on the mock
 * tier, which CI does not run (`ci.yml` runs `runPureTests` only). This class pins the DATA through
 * the same parser ([WordOrigins.parse]) and the same choke point ([CorrectionGate],
 * [CorrectionTargets]) without an Android type, so a bad table edit is red in CI:
 *
 *  - a row the parser silently loses (a repeated word: the later row overwrites the earlier one,
 *    and when the two disagree the tag the reviewer wrote is gone);
 *  - a tag for a word the list does not hold, or naming a language whose list does not hold it
 *    (dead data, the sign of a table generated against another list version);
 *  - a common English-only word left untagged (D1: it becomes a correction target again);
 *  - a native word tagged foreign (the reverse failure: the language's own word can no longer be
 *    corrected to).
 */
class WordOriginsAssetIntegrityTest {

    private val assets = File("src/main/assets/dictionaries")

    /** Lists the APK bundles; a tag's origin must be one of them. */
    private val bundled = listOf("en", "de", "es", "fr", "it", "pt", "sv")

    /** Lists that ship a table: every bundled list but English (the origin language itself). */
    private val tagged = bundled - "en"

    private val lexicons: Map<String, Map<String, Int>> by lazy {
        bundled.associateWith { language ->
            CkdtDictionaryReader.readEntries(File(assets, "${language}_enhanced.bin").readBytes())
                .associate { it.word to BinaryDictionaryParser.frequencyForRank(it.rank) }
        }
    }

    private fun tableFile(language: String) = File("src/main/assets/${WordOrigins.assetName(language)}")

    private fun origins(language: String): WordOrigins =
        tableFile(language).bufferedReader().use { WordOrigins.parse(it) }

    /** The data rows of a table, read without the production parser: `word` to `origin`. */
    private fun rawRows(language: String): List<Pair<String, String>> =
        tableFile(language).readLines()
            .filter { it.isNotBlank() && !it.trimStart().startsWith("#") }
            .map { it.substringBefore('\t') to it.substringAfter('\t') }

    /** Words a reader listed as native (`scripts/dictionaries/<lang>/<lang>_origin_native.txt`). */
    private fun allowlist(language: String): Set<String> =
        File("scripts/dictionaries/$language/${language}_origin_native.txt").readLines()
            .map { it.substringBefore('#').trim().lowercase() }
            .filter { it.isNotEmpty() }
            .toSet()

    /** The correction targets of [language]'s list with exactly [active] enabled, no user words. */
    private fun targets(language: String, active: Set<String>): CorrectionTargets {
        val lexicon = lexicons.getValue(language)
        return CorrectionTargets(
            lexicon = lexicon,
            gate = CorrectionGate(language, origins(language), active),
            userWords = emptySet(),
            isAlias = { false },
            maxFrequencyOf = { lexicon.values.max() },
        )
    }

    @Test
    fun everyForeignListShipsATableAndEnglishShipsNone() {
        val onDisk = assets.listFiles { f -> f.name.startsWith("word_origins_") }
            .orEmpty().map { it.name.removePrefix("word_origins_").removeSuffix(".tsv") }.sorted()
        assertWithMessage("languages with a word-origin table").that(onDisk).isEqualTo(tagged.sorted())
    }

    @Test
    fun noRowIsLostBetweenTheFileAndTheLoadedTable() {
        for (language in tagged) {
            val rows = rawRows(language)
            val repeated = rows.groupingBy { it.first.trim().lowercase() }.eachCount().filterValues { it > 1 }.keys
            // WordOrigins.parse keeps the LAST row of a repeated word and reports nothing.
            assertWithMessage("$language: words listed more than once (the later row silently wins)")
                .that(repeated).isEmpty()
            assertWithMessage("$language: tags the gate holds against data rows in the file")
                .that(origins(language).size).isEqualTo(rows.size)
            val notCanonical = rows.map { it.first }.filter { it != it.trim().lowercase() }.take(5)
            // The gate is asked with the lowercase list word; a row spelled otherwise is found only
            // because the parser folds it, and hides a duplicate of its lowercase twin.
            assertWithMessage("$language: rows not written as the lowercase list word").that(notCanonical).isEmpty()
        }
    }

    @Test
    fun everyTagNamesAWordOfTheListAndOfItsOriginList() {
        for (language in tagged) {
            val own = lexicons.getValue(language)
            val table = origins(language).entries()
            assertWithMessage("$language: table is not empty").that(table).isNotEmpty()
            val unknownOrigins = table.values.toSet() - bundled.toSet() + table.values.filter { it == language }.toSet()
            assertWithMessage("$language: origins that are not another bundled language").that(unknownOrigins).isEmpty()
            val dead = table.keys.filter { it !in own }.take(10)
            assertWithMessage("$language: tagged words the $language list does not hold (table built for another list?)")
                .that(dead).isEmpty()
            val homeless = table.filter { (word, origin) -> word !in lexicons.getValue(origin) }.keys.take(10)
            assertWithMessage("$language: tagged words their origin list does not hold").that(homeless).isEmpty()
        }
    }

    @Test
    fun commonEnglishWordsAreNoCorrectionTargetWithOnlyTheForeignLanguageActive() {
        var checked = 0
        for (language in tagged) {
            val alone = targets(language, setOf(language))
            val withEnglish = targets(language, setOf(language, "en"))
            val exempt = NATIVE_HOMOGRAPHS.getValue(language).keys + allowlist(language)
            for (word in ENGLISH_CORE) {
                if (!alone.isListWord(word) || word in exempt) continue
                checked++
                assertWithMessage(
                    "$language alone: English '$word' must not be a correction target " +
                        "(tag it in word_origins_$language.tsv via scripts/build_correction_origins.py)",
                ).that(alone[word]).isNull()
                // The tag gates corrections only: with English enabled the word is a target again,
                // and the typed word is always kept as a list word.
                assertWithMessage("$language + en: '$word' is a correction target")
                    .that(withEnglish[word]).isEqualTo(alone.listFrequency(word))
                assertWithMessage("$language alone: typed '$word' is still a list word").that(alone.isListWord(word)).isTrue()
            }
        }
        // The loop must not pass by finding nothing: 6 lists × 24-28 present core words (measured 154).
        assertThat(checked).isAtLeast(140)
    }

    @Test
    fun nativeWordsStayCorrectionTargetsWithOnlyTheirLanguageActive() {
        var allowlisted = 0
        for (language in tagged) {
            val alone = targets(language, setOf(language))
            // (a) the spellings English shares with a native word of this language.
            for ((word, gloss) in NATIVE_HOMOGRAPHS.getValue(language)) {
                assertWithMessage("$language: '$word' ($gloss) is in the list").that(alone.isListWord(word)).isTrue()
                assertWithMessage("$language alone: native '$word' ($gloss) must stay a correction target")
                    .that(alone[word]).isNotNull()
            }
            // (b) every word a reader allowlisted as native (D1's allowlist invariant).
            val blockedNatives = allowlist(language).filter { alone.isListWord(it) && !alone.admits(it) }
            allowlisted += allowlist(language).count { alone.isListWord(it) }
            assertWithMessage("$language: allowlisted native words the gate blocks").that(blockedNatives).isEmpty()
            // (c) the list's own 200 commonest words: at most the pinned share may be foreign.
            val top = lexicons.getValue(language).entries.sortedByDescending { it.value }.take(200).map { it.key }
            val blockedTop = top.filterNot(alone::admits)
            assertWithMessage(
                "$language: of the list's 200 commonest words, those blocked as foreign ($blockedTop). " +
                    "A table that tags the language's own function words stops autocorrect reaching them.",
            ).that(blockedTop.size).isAtMost(MAX_BLOCKED_IN_TOP_200)
        }
        assertThat(allowlisted).isAtLeast(300)
    }

    private companion object {
        /**
         * English words of English's commonest few hundred that are no word of German, Spanish,
         * French, Italian, Portuguese or Swedish, apart from the homographs below. The audit's D1
         * examples (`new`, `world`, `love`, `time`, `all`, `to`, `is`, `have`, `that`, `on`, `are`,
         * `was`) and r48's (`the`, `with`, `and`) are all here.
         */
        val ENGLISH_CORE = listOf(
            "the", "and", "you", "with", "that", "this", "have", "world", "love", "new", "to", "is",
            "are", "was", "of", "for", "time", "all", "on", "what", "they", "your", "from", "would",
            "there", "their", "which", "about", "people", "because",
        )

        /**
         * Spellings of [ENGLISH_CORE] that are also an everyday native word, with the reading that
         * makes them native. They must stay correction targets; everything else in the core list
         * must be tagged or allowlisted.
         */
        val NATIVE_HOMOGRAPHS: Map<String, Map<String, String>> = mapOf(
            "de" to mapOf("was" to "what", "all" to "all, as in 'all die Jahre'"),
            "es" to emptyMap(),
            "fr" to mapOf("on" to "one / we"),
            "it" to emptyMap(),
            "pt" to mapOf("for" to "future subjunctive of ir / ser", "time" to "team"),
            "sv" to mapOf("for" to "past tense of fara", "all" to "all"),
        )

        /**
         * Measured 2026-12-03: only the pt list holds tagged words in its top 200 (`the`, `to`,
         * `of`); the other five hold none. A table that started tagging native function words
         * would pass every other check and blow through this.
         */
        const val MAX_BLOCKED_IN_TOP_200 = 8
    }
}
