package tribixbite.cleverkeys.swipe.geometric

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test

/**
 * Phase-2 tests for the pure dictionary loaders ([CkdtDictionaryReader],
 * [FlatJsonDictionaryLoader], the ru-zip route): magic/version validation, the
 * pinned word counts (en = 98,367; ru ≥ 50,000), and the deterministic
 * descending-frequency ordinal ordering (index i == rank r(w)) the frequency prior
 * depends on. A CKDT-vs-JSON cross-check proves neither English loader reorders.
 */
class CkdtReaderTest {

    @Test
    fun interruptedReader_abortsBeforeAllocatingDictionary() {
        val bytes = java.io.File("src/main/assets/dictionaries/en_enhanced.bin").readBytes()
        try {
            Thread.currentThread().interrupt()
            try {
                CkdtDictionaryReader.readEntries(bytes)
                throw AssertionError("Cancelled reader returned a dictionary")
            } catch (_: InterruptedException) {
                assertThat(Thread.currentThread().isInterrupted).isTrue()
            }
        } finally {
            Thread.interrupted()
        }
        assertThat(CkdtDictionaryReader.readEntries(bytes)).isNotEmpty()
    }


    @Test
    fun oversizedCountIsRejectedBeforeWordArrayAllocation() {
        for (count in intArrayOf(100_001, 1_000_000, Int.MAX_VALUE, -1)) {
            val bytes = ByteArray(48)
            java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putInt(0, 0x54444B43).putInt(4, 2).putInt(12, count).putInt(16, 48)
            try {
                CkdtDictionaryReader.readEntries(bytes)
                throw AssertionError("Accepted oversized count $count")
            } catch (expected: IllegalArgumentException) {
                assertThat(expected.message).contains("wordCount")
            }
        }
    }

    @Test
    fun streamByteCapDoesNotTrustAvailable() {
        val input = object : java.io.InputStream() {
            var consumed = 0L
            override fun available() = 0
            override fun read(): Int = if (consumed++ <= CkdtDictionaryReader.MAX_DICTIONARY_BYTES) 0 else -1
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                val remaining = CkdtDictionaryReader.MAX_DICTIONARY_BYTES + 1 - consumed
                if (remaining <= 0) return -1
                val count = minOf(length.toLong(), remaining).toInt()
                bytes.fill(0, offset, offset + count)
                consumed += count
                return count
            }
        }
        try {
            CkdtDictionaryReader.readEntries(input)
            throw AssertionError("Accepted oversized stream")
        } catch (expected: java.io.IOException) {
            assertThat(expected.message).contains("16 MiB")
        }
    }


    @Test
    fun maximumWordCountRemainsReadable() {
        val count = CkdtDictionaryReader.MAX_WORD_COUNT
        val bytes = ByteArray(48 + count * 4)
        val buffer = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        buffer.putInt(0, 0x54444B43).putInt(4, 2).putInt(12, count).putInt(16, 48)
        buffer.position(48)
        repeat(count) { buffer.putShort(1).put(97.toByte()).put(0.toByte()) }
        assertThat(CkdtDictionaryReader.readEntries(bytes).size).isEqualTo(count)
    }

    // ── English CKDT ──────────────────────────────────────────────────────────

    @Test
    fun englishCkdt_hasExactly98367Words() {
        val dict = GeoTestFixtures.englishCkdt()
        // 98,140 until 2026-11-29, when 41 junk forms were blocklisted (EnglishJunkWordDriftTest);
        // 98,099 until 2026-12-01, when French `cest` left (ForeignLeakDriftTest).
        assertWithMessage("en_enhanced.bin (CKDT) must hold the shipped 98,367-word lexicon")
            .that(dict.size).isEqualTo(98367)
        assertThat(dict.language).isEqualTo("en")
    }

    @Test
    fun englishCkdt_ordinalOrder_isDescendingFrequency_deterministic() {
        val dict = GeoTestFixtures.englishCkdt()
        // Index 0 is the single most-frequent word; the common function words must sit
        // far ahead of a rare tail word (ordinal rank r asc == frequency desc).
        val words = (0 until dict.size).map { dict.word(it) }
        val rankOf = HashMap<String, Int>(words.size * 2)
        for ((i, w) in words.withIndex()) rankOf.putIfAbsent(w, i)

        // "the" is the most frequent English word; it must be in the very top band.
        val theRank = rankOf["the"]
        assertWithMessage("'the' must be present and near the top").that(theRank).isNotNull()
        assertThat(theRank!!).isLessThan(50)

        // A rare word must rank far below a common one.
        val commonRank = rankOf["and"] ?: Int.MAX_VALUE
        val rareRank = rankOf["aalborg"] ?: Int.MAX_VALUE
        assertWithMessage("'and' must outrank a rare proper noun")
            .that(commonRank).isLessThan(rareRank)
    }

    @Test
    fun englishCkdt_reload_isBitIdentical() {
        // Determinism (NFR-4): two independent reads produce the same ordering.
        val a = GeoTestFixtures.englishCkdt()
        val b = CkdtDictionaryReader.read(
            java.io.File("src/main/assets/dictionaries/en_enhanced.bin").inputStream(), "en"
        )
        assertThat(b.size).isEqualTo(a.size)
        // Sample across the range: same index → same word every run.
        for (i in intArrayOf(0, 1, 100, 5000, 50000, a.size - 1)) {
            assertWithMessage("index $i must be stable across reloads")
                .that(b.word(i)).isEqualTo(a.word(i))
        }
    }

    // ── English flat JSON cross-check ─────────────────────────────────────────

    @Test
    fun englishJson_hasSameWordSetAs_ckdt() {
        val ckdt = GeoTestFixtures.englishCkdt()
        val json = GeoTestFixtures.englishJson()
        assertWithMessage("JSON and CKDT cover the same 98,367-word lexicon")
            .that(json.size).isEqualTo(ckdt.size)
        val ckdtSet = (0 until ckdt.size).mapTo(HashSet()) { ckdt.word(it) }
        val jsonSet = (0 until json.size).mapTo(HashSet()) { json.word(it) }
        assertWithMessage("JSON and CKDT word SETS must be identical")
            .that(jsonSet).isEqualTo(ckdtSet)
    }

    @Test
    fun englishJson_ordinalOrder_isDescendingFrequency() {
        // Higher byte-score = more common ⇒ index 0 is highest-scoring.
        val json = GeoTestFixtures.englishJson()
        val rankOf = HashMap<String, Int>(json.size * 2)
        for (i in 0 until json.size) rankOf.putIfAbsent(json.word(i), i)
        val theRank = rankOf["the"] ?: Int.MAX_VALUE
        val rareRank = rankOf["aalborg"] ?: Int.MAX_VALUE
        assertWithMessage("'the' must outrank a rare word in the JSON ordering")
            .that(theRank).isLessThan(rareRank)
    }

    // ── Russian via the langpack zip ──────────────────────────────────────────

    @Test
    fun russianZip_hasAtLeast50kWords_notThe5kUnigramList() {
        val dict = GeoTestFixtures.russianCkdt()
        assertWithMessage(
            "langpack-ru.zip dictionary.bin (CKDT) must hold >= 50,000 words — a size " +
                "below this means the fixture silently regressed to the 5k unigrams.txt list"
        ).that(dict.size).isAtLeast(50_000)
        assertThat(dict.language).isEqualTo("ru")
        // Sanity: the words are Cyrillic (index 0 is the most frequent Russian word).
        val top = dict.word(0)
        assertWithMessage("top ru word '$top' must contain Cyrillic")
            .that(top.any { it.code in 0x0400..0x04FF }).isTrue()
    }

    // ── Format validation ─────────────────────────────────────────────────────

    @Test
    fun read_rejectsBadMagic() {
        // A byte buffer with a wrong magic must fail loudly, not silently mis-parse.
        val bogus = ByteArray(48) { 0 }
        bogus[0] = 'X'.code.toByte()
        val ex = runCatching { CkdtDictionaryReader.read(bogus, "en") }.exceptionOrNull()
        assertWithMessage("bad magic must throw IllegalArgumentException")
            .that(ex).isInstanceOf(IllegalArgumentException::class.java)
    }

    @Test
    fun flatJson_parsesEscapesAndPreservesOrderForTies() {
        // Two words share a score → file order breaks the tie deterministically.
        val json = """{ "zed": 200, "alpha": 200, "top": 255 }"""
        val dict = FlatJsonDictionaryLoader.read(json, "en")
        assertThat(dict.size).isEqualTo(3)
        assertWithMessage("highest score first").that(dict.word(0)).isEqualTo("top")
        // Tie (200 vs 200) keeps file order: "zed" appeared before "alpha".
        assertThat(dict.word(1)).isEqualTo("zed")
        assertThat(dict.word(2)).isEqualTo("alpha")
    }

    /** Audit H-16: the published Greek pack stores a word-final sigma as `σ`; `ς` is its own key. */
    @Test
    fun aGreekDictionaryReadsWithFinalSigmaAndOneEntryPerWord() {
        val bytes = tribixbite.cleverkeys.DictionaryTestFiles.v2(
            "el", listOf("λόγοσ" to 90, "κόσμοσ" to 10, "λόγος" to 3, "θάλασσα" to 5),
        )

        val entries = CkdtDictionaryReader.readEntries(bytes)

        assertThat(entries).containsExactly(
            CkdtDictionaryReader.Entry("λόγος", 3),
            CkdtDictionaryReader.Entry("θάλασσα", 5),
            CkdtDictionaryReader.Entry("κόσμος", 10),
        ).inOrder()
    }

    @Test
    fun thePublishedGreekPackHoldsNoWordEndingInMedialSigma() {
        val dictionary = java.util.zip.ZipFile("scripts/dictionaries/langpack-el.zip").use { zip ->
            zip.getInputStream(zip.getEntry("dictionary.bin")).readBytes()
        }

        val words = CkdtDictionaryReader.readEntries(dictionary).map { it.word }

        assertThat(words.count { it.endsWith('σ') }).isEqualTo(0)
        assertThat(words.count { it.endsWith('ς') }).isGreaterThan(9_000)
        assertThat(words.toSet()).hasSize(words.size)
    }
}
