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
 * r48 2026-12-02). Five guards, so the fix cannot erode quietly:
 *
 * (a) DATA: every `word_origins_<lang>.tsv` tag is English, a word of the list, and in English's
 *     top band or 64 byte steps more common in English (the rule `scripts/build_correction_origins.py`
 *     tags by); the audit's English words (D1) are tagged and no allowlisted native word is.
 * (b) BEHAVIOUR: for each bundled language alone and each one beside English, typos of the most
 *     frequent words of every INACTIVE list go through the real space decision, and every
 *     correction committed comes from an active language or the user's own words. `TEH` with
 *     only French active is pinned by name (not `THE`).
 * (c) STRUCTURE: inside `WordPredictor.autoCorrect` and its target helpers no correction target is
 *     read from the dictionary except through the [CorrectionTargets] view (a new step that read
 *     `dictionary.get()` directly would reopen the leak for that step only).
 * (d) ENGLISH IN THE FOREIGN LISTS: one non-English language alone, typos of every tagged word and
 *     of the audit's words never commit English (fr `hvae`, `wrold`, `tiem` by name).
 * (e) NATIVE REACH (the guard against over-tagging): typos of allowlisted natives and of each
 *     list's top words correct to them at least as often as with no origin table.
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

        /** The non-English bundled lists (the tables tag English words in them). */
        private val FOREIGN = BUNDLED.filter { it != "en" }

        /** The English top band of `scripts/build_correction_origins.py` (`EN_BAND`). */
        private const val EN_BAND = 5000

        /** The script's rank gap (`GAP`): a word this many byte steps more common in English is a candidate too. */
        private const val GAP = 64

        /** Most frequent words of a list whose typos (e) checks still reach them. */
        private const val NATIVE_TOP = 500

        /**
         * English words the pre-tag audit (D1, 2026-12-02) found untagged in each list, kept to
         * those that are no word of the language (checked by a reader and the review; de `still`,
         * `see`, sv `just`, `make`, `back`, `look`, pt `time`, it `look`, fr `off` ARE words of those
         * languages and stay native). Each must be
         * tagged English (a), and (d) never commits one with the language alone.
         */
        private val AUDIT_ENGLISH = mapOf(
            "fr" to setOf("new", "world", "love", "house", "big", "team", "free", "city", "play", "week", "white", "yes",
                "to", "is", "have", "he", "we", "can", "just", "good", "after", "back", "made", "life", "home", "tell", "small"),
            "de" to setOf("new", "day", "life", "that", "on", "be", "are", "at", "my", "we", "his", "like", "more", "than", "want"),
            "es" to setOf("new", "world", "love", "house", "to", "is", "was", "we", "when", "after", "see", "right", "down", "look"),
            "it" to setOf("time", "new", "day", "by", "my", "up", "out", "into", "know", "over", "made", "help"),
            "pt" to setOf("one", "new", "day", "life", "is", "he", "my", "like", "after", "make", "here", "say", "does", "give"),
            "sv" to setOf("day", "right", "have", "he", "my", "think", "said", "take", "feel", "put", "away"),
        )

        /**
         * The tagged English words among each list's [NATIVE_TOP] most frequent (a-z, 3+ letters):
         * every OTHER top word must stay reachable (e). A new tag in the top band shows up there
         * as a word that no longer reaches itself, so a reader decides: add it here, or keep it
         * native (`<lang>_origin_native.txt`).
         */
        private val TOP_ENGLISH: Map<String, Set<String>> = mapOf(
            "de" to setOf("the", "and"),
            "es" to setOf("the"),
            "fr" to setOf("the"),
            "it" to setOf("the"),
            "pt" to setOf("the", "and"),
            "sv" to setOf("the", "and", "new"),
        )

        /** Words of `scripts/dictionaries/<lang>/<lang>_origin_native.txt` (before `#`). */
        fun allowlist(lang: String): Set<String> =
            File("scripts/dictionaries/$lang/${lang}_origin_native.txt").readLines()
                .map { it.substringBefore('#').trim().lowercase() }
                .filter { it.isNotEmpty() }
                .toSet()

        /**
         * Lowercase surface → position in [lang]'s list (0 = most frequent): the entries sorted by
         * byte rank, ties in file order, as the build script orders them.
         */
        private fun positions(lang: String): Map<String, Int> {
            val entries = File("$ASSETS/${lang}_enhanced.bin").inputStream().use { CkdtDictionaryReader.readEntries(it) }
            val out = HashMap<String, Int>()
            entries.sortedBy { it.rank }.forEachIndexed { i, e -> out.putIfAbsent(e.word.lowercase(), i) }
            return out
        }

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

    /**
     * Every tag is an English top-band word of its list. The name is the v1 rule's ("ranks the word
     * better"), kept because `docs/RELEASE_RECORD.md` anchors it; the rule it checks is v2's.
     */
    @Test
    fun everyTagNamesAnotherBundledLanguageThatRanksTheWordBetter() {
        // The rule of `scripts/build_correction_origins.py`: an English word of English's top
        // EN_BAND, or one that ranks GAP steps better in English (months, countries).
        val problems = ArrayList<String>()
        var tagged = 0
        val enPositions = positions("en")
        val enRanks = ranks("en")
        for (lang in BUNDLED) {
            val origins = CorrectionLanguageFixtures.origins(lang)
            if (origins.size == 0) continue
            val own = ranks(lang)
            for ((word, origin) in origins.entries()) {
                tagged++
                if (origin !in BUNDLED) { problems += "$lang `$word`: unknown origin `$origin`"; continue }
                if (origin == lang) { problems += "$lang `$word`: tagged with its own language"; continue }
                if (origin != "en") { problems += "$lang `$word`: origin `$origin` (the rule tags English only)"; continue }
                if (own[word] == null) { problems += "$lang `$word`: not in the $lang list (stale tag)"; continue }
                val enPosition = enPositions[word]
                val enRank = enRanks[word]
                if (enPosition == null || enRank == null) problems += "$lang `$word`: not in the en list"
                else if (enPosition >= EN_BAND && enRank + GAP > own.getValue(word)) {
                    problems += "$lang `$word`: en position $enPosition is outside the top $EN_BAND and rank $enRank is not $GAP steps better"
                }
            }
        }
        assertWithMessage("origin tags (rerun scripts/build_correction_origins.py)").that(problems).isEmpty()
        // The tables exist and hold the device round's words and the audit's (D1).
        assertThat(tagged).isAtLeast(3000)
        for (lang in listOf("fr", "es", "it", "pt")) {
            assertWithMessage("$lang tags `the`").that(CorrectionLanguageFixtures.origins(lang).originOf("the")).isEqualTo("en")
        }
        for ((lang, words) in AUDIT_ENGLISH) {
            val origins = CorrectionLanguageFixtures.origins(lang)
            assertWithMessage("$lang: audit words not tagged English").that(words.filter { origins.originOf(it) != "en" }).isEmpty()
        }
    }

    /** No word a reader listed as native (`<lang>_origin_native.txt`) is tagged. */
    @Test
    fun noAllowlistedNativeWordIsTagged() {
        var listed = 0
        for (lang in FOREIGN) {
            val allow = allowlist(lang)
            listed += allow.size
            val origins = CorrectionLanguageFixtures.origins(lang)
            assertWithMessage("$lang: allowlisted words that are tagged").that(allow.filter { origins.originOf(it) != null }).isEmpty()
        }
        assertThat(listed).isAtLeast(300)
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

    /**
     * (d) The audit's case (D1): with one non-English language alone, typos of every tagged English
     * word and of the audit's English words are never corrected into English. French `hvae`,
     * `wrold`, `tiem` are pinned by name.
     */
    @Test
    fun typosOfEnglishTopBandWordsNeverCorrectIntoEnglishWithTheLanguageAlone() {
        val leaks = ArrayList<String>()
        var inputs = 0
        var corrections = 0
        for (lang in FOREIGN) {
            val p = predictor(lang)
            val audit = AUDIT_ENGLISH.getValue(lang)
            val words = (CorrectionLanguageFixtures.origins(lang).entries().filterValues { it == "en" }.keys + audit)
                .filter { it.length >= 3 && it.all { c -> c in 'a'..'z' } }
                .sorted()
            for (word in words) {
                for (typo in typos(word)) {
                    inputs++
                    val commit = spaceCommit(p, typo)
                    if (commit.kind != SpaceCommit.Kind.AUTOCORRECT) continue
                    corrections++
                    val source = sourceOfCommit(p, lang, commit.commit)
                    val native = source == CorrectionSource.UserData || source?.languageOrNull == lang
                    if (!native || commit.commit.lowercase() in audit) {
                        leaks += "$lang: `$typo` (from `$word`) -> `${commit.commit}` source=$source"
                    }
                }
            }
        }
        println("CorrectionLanguageDrift (d): $inputs typos, $corrections corrections, ${leaks.size} into English")
        assertWithMessage("corrections into English with one non-English language alone").that(leaks).isEmpty()
        assertThat(corrections).isGreaterThan(inputs / 10)
        val fr = predictor("fr")
        for ((typed, english) in listOf("hvae" to "have", "wrold" to "world", "tiem" to "time")) {
            assertWithMessage("fr only: `$typed` + space").that(spaceCommit(fr, typed).commit).isNotEqualTo(english)
        }
    }

    /**
     * (e) Native words stay reachable: with one non-English language alone, for the allowlisted
     * natives and the list's [NATIVE_TOP] most frequent words that are not tagged ([TOP_ENGLISH]),
     * each typo corrects to its word at least as often as with no origin table at all. A native
     * word tagged by mistake can no longer be reached and fails here. Prints the counts.
     */
    @Test
    fun typosOfNativeWordsStillReachThem() {
        val problems = ArrayList<String>()
        for (lang in FOREIGN) {
            val tagged = CorrectionLanguageFixtures.origins(lang)
            val gated = predictor(lang)
            val open = CorrectionLanguageFixtures.withOrigins(predictor(lang), WordOrigins.NONE)
            val top = CorrectionLanguageFixtures.topWords(lang, NATIVE_TOP).toSet() - TOP_ENGLISH[lang].orEmpty()
            val words = (allowlist(lang) + top).filter { it.length >= 3 && it.all { c -> c in 'a'..'z' } }.sorted()
            var inputs = 0
            var reachedGated = 0
            var reachedOpen = 0
            var taggedTop = 0
            for (word in words) {
                if (tagged.originOf(word) != null) { taggedTop++; problems += "$lang `$word`: tagged ${tagged.originOf(word)}"; continue }
                var g = 0
                var o = 0
                for (typo in typos(word)) {
                    inputs++
                    if (spaceCommit(gated, typo).commit.lowercase() == word) g++
                    if (spaceCommit(open, typo).commit.lowercase() == word) o++
                }
                reachedGated += g
                reachedOpen += o
                if (g < o) problems += "$lang `$word`: reached $g of its typos, $o without origin tags"
            }
            println("CorrectionLanguageDrift (e) $lang: ${words.size} native words, $inputs typos, reached $reachedGated (no tags: $reachedOpen), tagged $taggedTop")
        }
        assertWithMessage("native words that lost reach").that(problems).isEmpty()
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
        // FORK: the sweep walks its lazy length/first-char index over `targets.lexicon` instead of
        // `targets.sweepEntries()` (the 2026-08-30 fork optimization; the candidate set is the
        // same, the unrelated lengths are never visited). The gate must still be asked for every
        // candidate the index yields, and the no-index fallback must walk the target lexicon.
        val sweep = code(body(source, "private fun gatedCandidates("))
        assertThat(sweep).contains("val dict = targets.lexicon")
        assertThat(sweep).contains("autocorrectBucketsFor(dict)")
        assertThat(sweep).contains("if (!targets.admits(dictWord)) return")
        assertThat(sweep).contains("for ((word, frequency) in dict) consider(word, frequency)")
        // The channel ranking's commit paths (the winner, rule C7's completion) use the same view.
        val decide = code(body(source, "internal fun channelDecide("))
        assertThat(decide.substringBefore("): String {")).contains("targets: CorrectionTargets")
        assertThat(decide).doesNotContain("dictionary.get()")
        val confident = body(source, "internal fun confidentCompletion(")
        assertThat(confident).contains("completionsOf(lowerTyped, targets)")
        assertThat(body(source, "internal fun completionsOf(")).contains("targets[word]")
    }
}
