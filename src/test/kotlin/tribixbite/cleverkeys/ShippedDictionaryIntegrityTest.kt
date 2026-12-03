package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer

/**
 * Every dictionary the APK ships, loaded with the code the keyboard runs, checked for the damage a
 * user would notice (audit 2026-12-02, H15).
 *
 * `DictionaryBinFormatTest` reads each header (magic, version, a word count above 20,000) and
 * `CkdtReaderTest` pins English alone. Neither would see a `fr_enhanced.bin` that was rebuilt from
 * the wrong list, lost its accents, carried the same word twice, or was left stale after its word
 * list changed. These tests read all seven bundled lists through BOTH production parsers:
 *
 *  - [BinaryDictionaryParser.parseWithPrefixIndex], the tap predictor's loader
 *    (`WordPredictor`, `DictionaryDataSource`);
 *  - [CkdtDictionaryReader.readEntries], the swipe engines' loader (CTC lexicon, geometric).
 *
 * The "manifest" of a bundled list is its tracked source, `scripts/dictionaries/<lang>/
 * <lang>_words.txt`, whose header records the kept word count (`keep=N`) and whose body is the
 * list in file order. `build_wordlist.py --write` writes both; a hand edit of one without the
 * other is exactly the drift this pins.
 *
 * Pure tier: no Android type is touched.
 */
class ShippedDictionaryIntegrityTest {

    private val assets = File("src/main/assets/dictionaries")
    private val sources = File("scripts/dictionaries")

    /** The seven lists `build.gradle` packages (docs: dictionary-pipeline skill, "Bundled in App"). */
    private val bundled = listOf("en", "de", "es", "fr", "it", "pt", "sv")

    /** One list as the tap predictor holds it after a load. */
    private class TapLoad(
        val result: BinaryDictionaryParser.Result,
        val frequencies: Map<String, Int>,
        val prefixIndex: Map<String, Set<String>>,
    )

    private fun binOf(language: String) = File(assets, "${language}_enhanced.bin")

    private fun tapLoad(language: String): TapLoad {
        val dictionary = HashMap<String, Int>()
        val index = HashMap<String, MutableSet<String>>()
        val buffer = ByteBuffer.wrap(binOf(language).readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val result = BinaryDictionaryParser.parseWithPrefixIndex(buffer, dictionary, index)
        return TapLoad(result, dictionary, index)
    }

    private fun swipeLoad(language: String): List<CkdtDictionaryReader.Entry> =
        CkdtDictionaryReader.readEntries(binOf(language).readBytes())

    /** Word count the V2 header declares (offset 12, little-endian). */
    private fun headerWordCount(language: String): Int =
        ByteBuffer.wrap(binOf(language).readBytes()).order(ByteOrder.LITTLE_ENDIAN).getInt(12)

    @Test
    fun theBundledSetIsExactlyTheSevenLists() {
        val onDisk = assets.listFiles { f -> f.name.endsWith("_enhanced.bin") }
            .orEmpty().map { it.name.removeSuffix("_enhanced.bin") }.sorted()
        // A list added or dropped without this test knowing would skip every check below for it.
        assertWithMessage("bundled *_enhanced.bin dictionaries").that(onDisk).isEqualTo(bundled.sorted())
    }

    @Test
    fun everyBundledListLoadsWholeAndBothLoadersHoldTheSameWords() {
        for (language in bundled) {
            val tap = tapLoad(language)
            assertWithMessage("$language: the tap loader must accept the shipped file")
                .that(tap.result).isInstanceOf(BinaryDictionaryParser.Result.Loaded::class.java)
            val loaded = tap.result as BinaryDictionaryParser.Result.Loaded
            // A file copied under the wrong name loads without error and serves one language's
            // words as another's: the header tag is the only thing that says which list it is.
            assertWithMessage("$language: header language tag").that(loaded.language).isEqualTo(language)

            val declared = headerWordCount(language)
            assertWithMessage("$language: words the tap loader reports").that(loaded.wordCount).isEqualTo(declared)
            // The tap map is keyed by word: a repeated entry collapses, so fewer keys than the
            // header declares means a duplicate took the slot of a word that is now missing.
            assertWithMessage("$language: distinct words in the tap dictionary (a duplicate entry loses a word)")
                .that(tap.frequencies.size).isEqualTo(declared)

            val swipe = swipeLoad(language)
            assertWithMessage("$language: words the swipe loader reads").that(swipe.size).isEqualTo(declared)
            val swipeWords = swipe.mapTo(HashSet()) { it.word }
            // A word tappable but not swipeable (or the reverse) is a word the user sees vanish
            // when they change input method mid-sentence.
            assertWithMessage("$language: swipe-only words").that(swipeWords - tap.frequencies.keys).isEmpty()
            assertWithMessage("$language: tap-only words").that(tap.frequencies.keys - swipeWords).isEmpty()

            // Both loaders must read the SAME rank for a word: the tap frequency is derived from
            // the byte the swipe lexicon scores with.
            val disagreeing = swipe.filter {
                tap.frequencies[it.word] != BinaryDictionaryParser.frequencyForRank(it.rank)
            }.take(5)
            assertWithMessage("$language: words whose tap frequency is not their swipe rank's").that(disagreeing).isEmpty()
        }
    }

    @Test
    fun everyBundledListIsTheWordListItWasBuiltFrom() {
        for (language in bundled) {
            val source = File(sources, "$language/${language}_words.txt")
            assertWithMessage("$language: tracked source list ${source.path}").that(source.isFile).isTrue()
            val lines = source.readLines()
            val header = lines.filter { it.startsWith("#") }
            // Body rows are `word` or `word<TAB>frequency share` (the ß/ss pairs of the de list).
            val body = lines.filter { it.isNotBlank() && !it.startsWith("#") }.map { it.substringBefore('\t').trim() }

            val keep = header.firstNotNullOfOrNull { Regex("""\bkeep=(\d+)""").find(it)?.groupValues?.get(1)?.toInt() }
            assertWithMessage("$language: the source header records its kept word count (keep=N)").that(keep).isNotNull()
            assertWithMessage("$language: source rows against the header's keep=N").that(body.size).isEqualTo(keep)

            val shipped = swipeLoad(language)
            assertWithMessage("$language: shipped word count against the source's keep=N")
                .that(shipped.size).isEqualTo(keep)
            // readEntries returns rank order with FILE order as the tie-break; the file order is
            // the source order, so sorting the source by the shipped rank must give the same list.
            val rankOf = shipped.associate { it.word to it.rank }
            val missing = body.filter { it !in rankOf }.take(10)
            assertWithMessage(
                "$language: words of ${source.name} the shipped .bin lacks (rebuild with " +
                    "scripts/build_wordlist.py --lang $language --write)",
            ).that(missing).isEmpty()
            val expectedOrder = body.withIndex().sortedWith(compareBy({ rankOf.getValue(it.value) }, { it.index })).map { it.value }
            assertWithMessage("$language: shipped words in rank order equal the source list ranked the same way")
                .that(shipped.map { it.word } == expectedOrder).isTrue()
        }
    }

    @Test
    fun everyBundledWordIsLowercaseLettersInComposedForm() {
        for (language in bundled) {
            val offenders = swipeLoad(language).map { it.word }.filter { word ->
                word.isEmpty() ||
                    word.length > MAX_WORD_LENGTH ||
                    // The keyboard commits the word as stored: a control character, a space, a
                    // digit or U+FFFD (a mis-decoded byte) would be typed into the user's text.
                    word.any { !it.isLetter() } ||
                    word != word.lowercase() ||
                    // A decomposed accent (e + U+0301) looks right and never equals the composed
                    // form a hardware key or another app produces.
                    Normalizer.normalize(word, Normalizer.Form.NFC) != word
            }.take(10)
            assertWithMessage("$language: words that are empty, over $MAX_WORD_LENGTH chars, not lowercase letters or not NFC")
                .that(offenders).isEmpty()
        }
    }

    @Test
    fun theCommonestWordsOfEachLanguageLeadItsList() {
        // Function words every speaker types constantly. If a rebuild scrambles the ranks (or
        // ships another language's ranks), autocorrect and the bar prefer rare words over these.
        val core = mapOf(
            "en" to listOf("the", "to", "and", "of"),
            "de" to listOf("der", "die", "und", "nicht"),
            "es" to listOf("de", "la", "que", "el"),
            "fr" to listOf("de", "la", "le", "et"),
            "it" to listOf("di", "che", "il", "non"),
            "pt" to listOf("de", "que", "não", "para"),
            "sv" to listOf("är", "det", "att", "och"),
        )
        for (language in bundled) {
            val frequencies = tapLoad(language).frequencies
            val median = frequencies.values.sorted()[frequencies.size / 2]
            for (word in core.getValue(language)) {
                val own = frequencies[word]
                assertWithMessage("$language: '$word' is in the list").that(own).isNotNull()
                val better = frequencies.values.count { it > own!! }
                assertWithMessage("$language: words that outrank '$word' (it must be among the ten commonest)")
                    .that(better).isLessThan(10)
                assertWithMessage("$language: '$word' frequency against the list's median word")
                    .that(own!!).isGreaterThan(median)
            }
            assertWithMessage("$language: every frequency is positive (rank 0..255 on the V2 scale)")
                .that(frequencies.values.min()).isAtLeast(BinaryDictionaryParser.frequencyForRank(255))
        }
    }

    @Test
    fun theAccentedLanguagesKeepTheirAccentedWords() {
        // word that must be present → lower bound of accented words in the list (measured
        // 2026-12-03: de 6,069, es 9,140, fr 11,139, it 999, pt 7,097, sv 11,085). An ASCII-folded
        // rebuild keeps every count and header valid and types `tres` for `très` forever.
        val expected = mapOf(
            "de" to ("für" to 5_000),
            "es" to ("más" to 8_000),
            "fr" to ("être" to 10_000),
            "it" to ("più" to 800),
            "pt" to ("não" to 6_000),
            "sv" to ("för" to 10_000),
        )
        for ((language, pin) in expected) {
            val (word, floor) = pin
            val words = tapLoad(language).frequencies.keys
            assertWithMessage("$language: '$word' keeps its accent").that(words).contains(word)
            assertWithMessage("$language: words carrying a non-ASCII letter")
                .that(words.count { w -> w.any { it.code > 127 } }).isAtLeast(floor)
        }
    }

    @Test
    fun everyWordIsReachableFromTheTapPrefixIndex() {
        // The bar completes a typed prefix from this index (1 to 3 letters): a word missing from
        // its own prefix bucket can never be offered while typing, although the list holds it.
        for (language in bundled) {
            val tap = tapLoad(language)
            val unreachable = tap.frequencies.keys.filter { word ->
                (1..minOf(3, word.length)).any { len ->
                    tap.prefixIndex[word.substring(0, len).lowercase()]?.contains(word) != true
                }
            }.take(10)
            assertWithMessage("$language: words missing from one of their own prefix buckets").that(unreachable).isEmpty()
            val strangers = tap.prefixIndex.values.asSequence().flatten().filter { it !in tap.frequencies }.take(5).toList()
            assertWithMessage("$language: prefix-index words the dictionary does not hold").that(strangers).isEmpty()
        }
    }

    private companion object {
        /** Longest word any bundled list holds is 25 letters (de, 2026-12-03). */
        const val MAX_WORD_LENGTH = 32
    }
}
