package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

/**
 * The header branches of the tap-dictionary parser ([BinaryDictionaryParser], the code both
 * `WordPredictor.loadDictionary` and `AsyncDictionaryLoader` parse through) and of its bounded
 * reader ([readBinaryAssetFully]): a wrong magic, a wrong version for either format, a word count
 * outside the reader's bound, a file too short for any header, and the V1 (`DICT`) body path that
 * no shipped asset uses any more (test-coverage audit 2026-12-09, row 29).
 *
 * Pure tier. The files are built here byte by byte to the format in [BinaryDictionaryLoader]'s
 * KDoc, so each case changes exactly one field of an otherwise valid file.
 */
class BinaryDictionaryHeaderTest {

    private fun v1File(
        words: List<String>,
        frequencies: List<Int>,
        prefixes: Map<String, List<Int>>,
        magic: Int = BinaryDictionaryParser.MAGIC_V1,
        version: Int = BinaryDictionaryParser.VERSION_V1,
    ) = DictionaryTestFiles.v1(words, frequencies, prefixes, magic, version)

    private fun v2File(
        lang: String,
        words: List<Pair<String, Int>>,
        magic: Int = BinaryDictionaryParser.MAGIC_V2,
        version: Int = BinaryDictionaryParser.VERSION_V2,
        count: Int = words.size,
    ) = DictionaryTestFiles.v2(lang, words, magic, version, count)

    private fun parse(bytes: ByteArray, dict: MutableMap<String, Int>, prefix: MutableMap<String, MutableSet<String>>) =
        BinaryDictionaryParser.parseWithPrefixIndex(
            readBinaryAssetFully(ByteArrayInputStream(bytes), "test.bin", MIN_BINARY_DICT_BYTES), dict, prefix,
        )

    /** Maps holding a previous load, which a rejected file must leave alone. */
    private fun previousLoad(): Pair<MutableMap<String, Int>, MutableMap<String, MutableSet<String>>> =
        hashMapOf("previous" to 7) to hashMapOf("p" to hashSetOf("previous"))

    // ------------------------------------------------------------------ rejections

    @Test
    fun aWrongMagicIsRejectedAndLeavesThePreviousLoadAlone() {
        val (dict, prefix) = previousLoad()
        val file = v2File("en", listOf("hello" to 0, "world" to 1), magic = 0x58585858)

        val result = parse(file, dict, prefix)

        assertThat(result).isInstanceOf(BinaryDictionaryParser.Result.Rejected::class.java)
        assertThat((result as BinaryDictionaryParser.Result.Rejected).reason).startsWith("Invalid magic number: 0x58585858")
        assertWithMessage("a rejected file clears nothing").that(dict).containsExactly("previous", 7)
        assertThat(prefix.keys).containsExactly("p")
    }

    @Test
    fun aV1FileWithAnotherVersionIsRejected() {
        val (dict, prefix) = previousLoad()
        val file = v1File(listOf("hello"), listOf(500), mapOf("h" to listOf(0)), version = 2)

        val result = parse(file, dict, prefix)

        assertThat(result).isEqualTo(BinaryDictionaryParser.Result.Rejected("Unsupported V1 version: 2 (expected 1)"))
        assertThat(dict).containsExactly("previous", 7)
    }

    @Test
    fun aV2FileWithAnotherVersionIsRejected() {
        val (dict, prefix) = previousLoad()
        val file = v2File("en", listOf("hello" to 0), version = 1)

        val result = parse(file, dict, prefix)

        assertThat(result).isEqualTo(BinaryDictionaryParser.Result.Rejected("Unsupported V2 version: 1 (expected 2)"))
        assertThat(dict).containsExactly("previous", 7)
    }

    @Test
    fun aV2WordCountAboveTheBoundIsRefusedBeforeAnyParse() {
        val file = v2File("en", listOf("hello" to 0), count = tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader.MAX_WORD_COUNT + 1)

        val error = assertThrows(IOException::class.java) {
            readBinaryAssetFully(ByteArrayInputStream(file), "big.bin", MIN_BINARY_DICT_BYTES)
        }
        assertThat(error).hasMessageThat().contains("Unsupported dictionary word count 100001")
    }

    @Test
    fun aNegativeV2WordCountIsRefused() {
        val file = v2File("en", listOf("hello" to 0), count = -1)

        val error = assertThrows(IOException::class.java) {
            readBinaryAssetFully(ByteArrayInputStream(file), "neg.bin", MIN_BINARY_DICT_BYTES)
        }
        assertThat(error).hasMessageThat().contains("Unsupported dictionary word count -1")
    }

    @Test
    fun aWordCountAtTheBoundIsAccepted() {
        // The bound itself is legal; only the reader's refusal is under test (the body is short).
        val file = v2File("en", listOf("hello" to 0), count = tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader.MAX_WORD_COUNT)

        val buffer = readBinaryAssetFully(ByteArrayInputStream(file), "edge.bin", MIN_BINARY_DICT_BYTES)

        assertThat(buffer.limit()).isEqualTo(file.size)
    }

    @Test
    fun aFileShorterThanAnyHeaderIsRefused() {
        val error = assertThrows(IOException::class.java) {
            readBinaryAssetFully(ByteArrayInputStream(ByteArray(MIN_BINARY_DICT_BYTES - 1)), "tiny.bin", MIN_BINARY_DICT_BYTES)
        }
        assertThat(error).hasMessageThat().contains("implausibly small (47 bytes < 48)")
    }

    // ------------------------------------------------------------------ the two body paths

    /** V1: frequencies are stored values, and the prefix index is the FILE's, not one rebuilt from the words. */
    @Test
    fun aV1FileLoadsItsFrequenciesAndItsOwnPrefixIndex() {
        val (dict, prefix) = previousLoad()
        val file = v1File(
            words = listOf("apple", "apply", "banana"),
            frequencies = listOf(9000, 8000, 7000),
            // "zz" maps to banana: a computed index could never hold it, so its presence proves
            // the V1 path reads the file's index.
            prefixes = linkedMapOf("ap" to listOf(0, 1), "zz" to listOf(2)),
        )

        val result = parse(file, dict, prefix)

        assertThat(result).isEqualTo(BinaryDictionaryParser.Result.Loaded(1, null, 3))
        assertWithMessage("a successful load replaces the previous one")
            .that(dict).containsExactly("apple", 9000, "apply", 8000, "banana", 7000)
        assertThat(prefix).containsExactly("ap", setOf("apple", "apply"), "zz", setOf("banana"))
    }

    /** V2: ranks become frequencies, the header's language is read, and the 1–3 letter index is built lowercased. */
    @Test
    fun aV2FileConvertsRanksAndBuildsItsPrefixIndex() {
        val (dict, prefix) = previousLoad()
        val file = v2File("fr", listOf("Été" to 0, "eau" to 255))

        val result = parse(file, dict, prefix)

        assertThat(result).isEqualTo(BinaryDictionaryParser.Result.Loaded(2, "fr", 2))
        assertThat(dict).containsExactly(
            "Été", BinaryDictionaryParser.frequencyForRank(0),
            "eau", BinaryDictionaryParser.frequencyForRank(255),
        )
        assertThat(BinaryDictionaryParser.frequencyForRank(255)).isEqualTo(5_500)
        assertThat(prefix).containsExactly(
            "é", setOf("Été"), "ét", setOf("Été"), "été", setOf("Été"),
            "e", setOf("eau"), "ea", setOf("eau"), "eau", setOf("eau"),
        )
    }

    // ------------------------------------------------------------------ Greek final sigma (audit H-16)

    @Test
    fun aGreekPackStoredWithAMedialSigmaAtTheEndLoadsCorrectlySpelled() {
        val (dict, prefix) = previousLoad()

        parse(v2File("el", listOf("λόγοσ" to 3, "θάλασσα" to 5, "ως" to 7)), dict, prefix)

        assertThat(dict.keys).containsExactly("λόγος", "θάλασσα", "ως")
        assertThat(prefix["λόγ"]).containsExactly("λόγος")
    }

    @Test
    fun aGreekPackHoldingBothSpellingsKeepsTheMoreCommonRank() {
        val (dict, prefix) = previousLoad()

        parse(v2File("el", listOf("λόγος" to 3, "λόγοσ" to 90)), dict, prefix)

        assertThat(dict).containsExactly("λόγος", BinaryDictionaryParser.frequencyForRank(3))
    }

    @Test
    fun anotherLanguagesWordsAreNeverRespelled() {
        val (dict, prefix) = previousLoad()

        parse(v2File("mk", listOf("λόγοσ" to 3)), dict, prefix)

        assertThat(dict.keys).containsExactly("λόγοσ")
    }
}
