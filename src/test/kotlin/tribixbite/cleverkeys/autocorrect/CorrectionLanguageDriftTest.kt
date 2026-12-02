package tribixbite.cleverkeys.autocorrect

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.MultilingualTypingFixture
import tribixbite.cleverkeys.WordPredictor
import tribixbite.cleverkeys.autocorrect.CorrectionLanguageFixtures.BUNDLED
import tribixbite.cleverkeys.autocorrect.CorrectionLanguageFixtures.predictor
import tribixbite.cleverkeys.autocorrect.CorrectionLanguageFixtures.spaceCommit
import tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader
import java.io.File

/**
 * Corrections in a language the user has not enabled never reach them (`CorrectionTargets`,
 * r48 2026-12-02). Three guards, so the fix cannot erode quietly:
 *
 * (a) DATA: every `word_origins_<lang>.tsv` tag names a bundled language other than the list's own,
 *     tags a word of the list, and that word ranks better in its origin language's list (the rule
 *     `scripts/build_correction_origins.py` tagged it by). A regenerated list that drops or
 *     re-ranks a word shows up here; rerun the script.
 * (b) BEHAVIOUR: for each bundled language alone and each one beside English, typos of the most
 *     frequent words of every INACTIVE list go through the real space decision, and every
 *     correction committed comes from an active language or the user's own words. `TEH` with
 *     only French active is pinned by name (not `THE`).
 * (c) STRUCTURE: inside `WordPredictor.autoCorrect` and its target helpers no correction target is
 *     read from the dictionary except through the [CorrectionTargets] view (a new step that read
 *     `dictionary.get()` directly would reopen the leak for that step only).
 *
 * Mock tier (real predictors, Log/Trace mocked by [SecondaryBypassEval.setUpClass]).
 */
class CorrectionLanguageDriftTest {

    companion object {
        private const val ASSETS = "src/main/assets/dictionaries"
        private const val WORD_PREDICTOR = "src/main/kotlin/tribixbite/cleverkeys/WordPredictor.kt"

        /** Most frequent words taken from each inactive list for (b). */
        private const val TOP_WORDS = 40

        @JvmStatic
        @BeforeClass
        fun setUpClass() = SecondaryBypassEval.setUpClass()

        @JvmStatic
        @AfterClass
        fun tearDownClass() = SecondaryBypassEval.tearDownClass()

        /** Lowercase surface → best byte rank of [lang]'s bundled list. */
        private fun ranks(lang: String): Map<String, Int> {
            val entries = File("$ASSETS/${lang}_enhanced.bin").inputStream().use { CkdtDictionaryReader.readEntries(it) }
            val out = HashMap<String, Int>()
            for (e in entries) {
                val w = e.word.lowercase()
                if (e.rank < (out[w] ?: Int.MAX_VALUE)) out[w] = e.rank
            }
            return out
        }

        /**
         * The typos (b) feeds in for [word]: the swap of its first two inner letters, the swap of
         * its last two (`the` → `teh`, `with` → `wiht`), and its middle letter replaced by the
         * QWERTY key to its right (left at the row's end). Distinct, never [word] itself.
         */
        fun typos(word: String): List<String> {
            val out = LinkedHashSet<String>()
            fun swap(i: Int) {
                if (i < 0 || i + 1 >= word.length) return
                val c = word.toCharArray()
                val t = c[i]; c[i] = c[i + 1]; c[i + 1] = t
                out += String(c)
            }
            swap(1)
            swap(word.length - 2)
            val mid = word.length / 2
            neighbour(word[mid])?.let { out += word.substring(0, mid) + it + word.substring(mid + 1) }
            out -= word
            return out.toList()
        }

        private val ROWS = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")

        private fun neighbour(c: Char): Char? {
            for (row in ROWS) {
                val i = row.indexOf(c)
                if (i >= 0) return if (i + 1 < row.length) row[i + 1] else row[i - 1]
            }
            return null
        }
    }

    // ---------------------------------------------------------------- (a) data

    @Test
    fun everyTagNamesAnotherBundledLanguageThatRanksTheWordBetter() {
        val problems = ArrayList<String>()
        var tagged = 0
        val rankCache = HashMap<String, Map<String, Int>>()
        for (lang in BUNDLED) {
            val origins = CorrectionLanguageFixtures.origins(lang)
            if (origins.size == 0) continue
            val own = rankCache.getOrPut(lang) { ranks(lang) }
            for ((word, origin) in origins.entries()) {
                tagged++
                if (origin !in BUNDLED) { problems += "$lang `$word`: unknown origin `$origin`"; continue }
                if (origin == lang) { problems += "$lang `$word`: tagged with its own language"; continue }
                val ownRank = own[word]
                if (ownRank == null) { problems += "$lang `$word`: not in the $lang list (stale tag)"; continue }
                val originRank = rankCache.getOrPut(origin) { ranks(origin) }[word]
                if (originRank == null) problems += "$lang `$word`: not in the $origin list"
                else if (originRank >= ownRank) problems += "$lang `$word`: $origin rank $originRank is not better than $ownRank"
            }
        }
        assertWithMessage("origin tags (rerun scripts/build_correction_origins.py)").that(problems).isEmpty()
        // The tables exist and hold the device round's words.
        assertThat(tagged).isAtLeast(500)
        for (lang in listOf("fr", "es", "it", "pt")) {
            assertWithMessage("$lang tags `the`").that(CorrectionLanguageFixtures.origins(lang).originOf("the")).isEqualTo("en")
        }
    }

    @Test
    fun noTagFileForAnUnknownLanguageAndEveryFileParses() {
        val files = File(ASSETS).listFiles { f -> f.name.startsWith("word_origins_") }.orEmpty()
        assertThat(files).isNotEmpty()
        for (f in files) {
            val lang = f.name.removePrefix("word_origins_").removeSuffix(".tsv")
            assertWithMessage("${f.name}: a bundled language").that(lang).isIn(BUNDLED)
            // parse() throws on a malformed line.
            assertWithMessage("${f.name}: has tags").that(f.bufferedReader().use { WordOrigins.parse(it) }.size).isGreaterThan(0)
        }
    }

    // ---------------------------------------------------------------- (b) behaviour

    @Test
    fun noCommittedCorrectionComesFromAnInactiveLanguage() {
        val configs = BUNDLED.map { it to null } + BUNDLED.filter { it != "en" }.map { it to "en" }
        val tops = BUNDLED.associateWith { CorrectionLanguageFixtures.topWords(it, TOP_WORDS) }
        val leaks = ArrayList<String>()
        var corrections = 0
        var inputs = 0
        for ((primary, secondary) in configs) {
            val p = predictor(primary, secondary)
            val active = p.correctionLanguages()
            assertThat(active).isEqualTo(listOfNotNull(primary, secondary).toSet())
            for (inactive in BUNDLED.filter { it !in active }) {
                for (word in tops.getValue(inactive)) {
                    for (typo in typos(word)) {
                        inputs++
                        val commit = spaceCommit(p, typo)
                        if (commit.kind != SpaceCommit.Kind.AUTOCORRECT) continue
                        corrections++
                        val source = sourceOfCommit(p, primary, commit.commit)
                        val ok = source == CorrectionSource.UserData || source?.languageOrNull in active
                        if (!ok) leaks += "${active.joinToString("+")}: `$typo` (from $inactive `$word`) -> `${commit.commit}` source=$source"
                    }
                }
            }
        }
        println("CorrectionLanguageDrift (b): $inputs typos, $corrections corrections, ${leaks.size} from inactive languages")
        assertWithMessage("corrections committed from an inactive language").that(leaks).isEmpty()
        // Not vacuous: the sweep does correct many of these typos (to words of the active lists).
        assertThat(corrections).isGreaterThan(inputs / 10)

        // The device round's case, by name: French alone no longer commits THE.
        assertThat(spaceCommit(predictor("fr"), "TEH").commit).isNotEqualTo("THE")
    }

    /** Display form (`d'à`) → alias key (`da`) of each primary language's contraction table. */
    private val aliasKeys = HashMap<String, Map<String, String>>()

    /**
     * A committed correction's source; a contraction display form (`d'état`) is looked up by the
     * primary table's key that writes it (`detat`), since the list stores the key.
     */
    private fun sourceOfCommit(p: WordPredictor, primary: String, committed: String): CorrectionSource? {
        val lower = committed.lowercase()
        p.correctionSourceOf(lower)?.let { return it }
        val byDisplay = aliasKeys.getOrPut(primary) {
            MultilingualTypingFixture.aliases(primary).entries.associate { (key, display) -> display to key }
        }
        return byDisplay[lower]?.let { p.correctionSourceOf(it) }
    }

    // ---------------------------------------------------------------- (c) structure

    /** The text of the function starting at the first line containing [signature]. */
    private fun body(source: String, signature: String): String {
        val start = source.indexOf(signature)
        check(start >= 0) { "no `$signature` in $WORD_PREDICTOR" }
        // Functions in WordPredictor are members: the body ends at the first line that is exactly
        // four spaces and a closing brace.
        val end = source.indexOf("\n    }\n", start)
        check(end > start) { "no end of `$signature`" }
        return source.substring(start, end)
    }

    /** [text] without `//` comments (KDoc lines start with `*` and hold no code either). */
    private fun code(text: String): String = text.lines()
        .filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("/**") }
        .joinToString("\n") { it.substringBefore("//") }

    @Test
    fun autoCorrectReadsTargetsOnlyThroughTheView() {
        val source = File(WORD_PREDICTOR).readText()
        // Code only: comments may say "dictionary" freely.
        // The pipeline's body (`autoCorrect` runs it, then the apostrophe route on its result).
        val autoCorrect = code(body(source, "private fun autoCorrectWord("))
        // One view per call, built by the one builder.
        assertWithMessage("autoCorrect builds the view once").that(Regex("""correctionTargets\(\)""").findAll(autoCorrect).count()).isEqualTo(1)
        // The raw dictionary is read once: step 1's "the typed word is already a word" check.
        val rawReads = autoCorrect.lines().filter { "dictionary.get()" in it }
        assertWithMessage("raw dictionary reads in autoCorrect").that(rawReads).hasSize(1)
        assertThat(rawReads.single()).contains("containsKey(lowerTypedWord)")
        assertWithMessage("autoCorrect names a raw `dict`").that(Regex("""\bdict\b""").containsMatchIn(autoCorrect)).isFalse()
        assertWithMessage("autoCorrect reads dictMaxFrequency").that(autoCorrect).doesNotContain("dictMaxFrequency(")
        // Keep-decisions read the whole list by name, so a reader sees which reads are not targets.
        for (keep in listOf("targets.isListWord(it)", "targets.listFrequency(it)", "targets.isListWord(base)")) {
            assertWithMessage("keep-decision `$keep`").that(autoCorrect).contains(keep)
        }

        // Every helper that picks a target takes the view, and reads no raw dictionary.
        for (helper in listOf(
            "private fun gatedCandidates(",
            "private fun autocorrectSweep(",
            "private fun droppedDoubleTarget(",
            "private fun sharpSReading(",
        )) {
            val text = code(body(source, helper))
            val header = text.substringBefore("{")
            assertWithMessage("$helper takes the view").that(header).contains("targets: CorrectionTargets")
            assertWithMessage("$helper reads no raw dictionary").that(text).doesNotContain("dictionary.get()")
            assertWithMessage("$helper has no Map dictionary parameter").that(header).doesNotContain("Map<String, Int>")
        }
        // The full sweep reads the raw entries for speed and must ask the gate for each word it keeps.
        val sweep = code(body(source, "private fun gatedCandidates("))
        assertThat(sweep).contains("in targets.sweepEntries()")
        assertThat(sweep).contains("if (!targets.admits(dictWord)) continue")
        // The channel ranking's commit paths (the winner, rule C7's completion) use the same view.
        val decide = code(body(source, "internal fun channelDecide("))
        assertThat(decide.substringBefore("): String {")).contains("targets: CorrectionTargets")
        assertThat(decide).doesNotContain("dictionary.get()")
        val confident = body(source, "internal fun confidentCompletion(")
        assertThat(confident).contains("completionsOf(lowerTyped, targets)")
        assertThat(body(source, "internal fun completionsOf(")).contains("targets[word]")
    }
}
