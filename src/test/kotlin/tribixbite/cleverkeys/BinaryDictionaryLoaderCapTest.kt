package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Regression tests for oversized language-pack loading (langpack-it-plus, 984,933
 * words). Loading that pack unbounded costs 220-300MB of heap and OOM-crashed the
 * keyboard within the default app heap; the loaders now (a) read fully despite
 * short channel reads, (b) validate V2 headers before parsing, (c) degrade
 * OutOfMemoryError to a failed load, and (d) rank-cap materialized words keeping
 * the most common ones (systematic sample within tied tail ranks).
 *
 * # Why a MockK-harness test (runMockTests, not runPureTests)
 *
 * The file-based loader entry points call `android.os.Trace` / `android.util.Log`
 * unconditionally; android.jar stubs throw "Stub!" and the pure runner has no
 * android.jar at all. MockK intercepts both before the stubs throw.
 */
class BinaryDictionaryLoaderCapTest {

    @Before
    fun setUpAndroidStubs() {
        mockkStatic(android.util.Log::class)
        every { android.util.Log.v(any(), any<String>()) } returns 0
        every { android.util.Log.d(any(), any<String>()) } returns 0
        every { android.util.Log.i(any(), any<String>()) } returns 0
        every { android.util.Log.w(any(), any<String>()) } returns 0
        every { android.util.Log.w(any(), any<String>(), any<Throwable>()) } returns 0
        every { android.util.Log.e(any(), any<String>()) } returns 0
        every { android.util.Log.e(any(), any<String>(), any<Throwable>()) } returns 0
        mockkStatic(android.os.Trace::class)
        every { android.os.Trace.beginSection(any<String>()) } returns Unit
        every { android.os.Trace.endSection() } returns Unit
    }

    @After
    fun tearDownAndroidStubs() {
        unmockkStatic(android.util.Log::class)
        unmockkStatic(android.os.Trace::class)
    }

    // ── Synthetic CKDT V2 builder ─────────────────────────────────────────────

    /**
     * Build a CKDT v2 binary from (word, rank) pairs. Normalized section mirrors
     * the canonical words (identity accent mapping); accent map gives each
     * normalized form exactly one canonical index.
     */
    private fun buildCkdt(words: List<Pair<String, Int>>, lang: String = "xx"): ByteArray {
        val canon = ByteArrayOutputStream()
        words.forEach { (w, rank) ->
            val bytes = w.toByteArray(Charsets.UTF_8)
            canon.write(bytes.size and 0xFF)
            canon.write((bytes.size shr 8) and 0xFF)
            canon.write(bytes)
            canon.write(rank) // rank byte
        }
        val norm = ByteArrayOutputStream()
        val normCount = words.map { it.first.lowercase() }.distinct()
        norm.writeLeInt(normCount.size)
        normCount.forEach { w ->
            val bytes = w.toByteArray(Charsets.UTF_8)
            norm.write(bytes.size and 0xFF)
            norm.write((bytes.size shr 8) and 0xFF)
            norm.write(bytes)
        }
        val accents = ByteArrayOutputStream()
        // parallel to normCount: one canonical index each (first matching word)
        normCount.forEach { w ->
            accents.write(1)
            accents.writeLeInt(words.indexOfFirst { it.first.lowercase() == w })
        }

        val out = ByteArrayOutputStream()
        out.writeLeInt(0x54444B43) // "CKDT"
        out.writeLeInt(2)          // version
        out.write(lang.toByteArray(Charsets.US_ASCII).copyOf(4))
        out.writeLeInt(words.size)
        out.writeLeInt(48)                              // canonical offset
        out.writeLeInt(48 + canon.size())               // normalized offset
        out.writeLeInt(48 + canon.size() + norm.size()) // accent map offset
        out.write(ByteArray(20))                        // reserved
        out.write(canon.toByteArray())
        out.write(norm.toByteArray())
        out.write(accents.toByteArray())
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeLeInt(v: Int) {
        write(v and 0xFF)
        write((v shr 8) and 0xFF)
        write((v shr 16) and 0xFF)
        write((v shr 24) and 0xFF)
    }

    /** 600 words: ranks 0..99 get 3 words each (300 common), ranks 100..255 share 300 tail words. */
    private fun syntheticWords(): List<Pair<String, Int>> {
        val words = mutableListOf<Pair<String, Int>>()
        for (rank in 0 until 100) {
            for (k in 0 until 3) words.add("com%03d%02d".format(rank, k) to rank)
        }
        for (k in 0 until 300) words.add("tail%04d".format(k) to (100 + k % 156))
        return words
    }

    private fun tempBin(name: String, bytes: ByteArray): File =
        File.createTempFile(name, ".bin").apply {
            deleteOnExit()
            writeBytes(bytes)
        }

    // ── Cap semantics ──────────────────────────────────────────────────────────

    @Test
    fun unlimitedLoad_returnsEveryWord() {
        val words = syntheticWords()
        val f = tempBin("unlimited", buildCkdt(words))
        val dict = mutableMapOf<String, Int>()
        val prefixes = mutableMapOf<String, MutableSet<String>>()
        assertWithMessage("unlimited load must succeed").that(
            BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile(f, dict, prefixes, maxWords = 0)
        ).isTrue()
        assertWithMessage("all 600 words must load uncapped").that(dict.size).isEqualTo(600)
    }

    @Test
    fun cappedLoad_keepsExactlyMaxWords_allBestRankWordsSurvive() {
        val words = syntheticWords()
        val f = tempBin("capped", buildCkdt(words))
        val dict = mutableMapOf<String, Int>()
        val prefixes = mutableMapOf<String, MutableSet<String>>()
        assertWithMessage("capped load must succeed").that(
            BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile(f, dict, prefixes, maxWords = 400)
        ).isTrue()
        assertWithMessage("cap must hold exactly").that(dict.size).isEqualTo(400)
        // Every word of the 100 best ranks (300 words) must survive the cap.
        val missing = words.filter { it.second < 100 && it.first !in dict }
        assertWithMessage("best-rank words dropped by cap: $missing").that(missing).isEmpty()
        // Prefix index must stay consistent with the capped dictionary.
        val prefixWords = prefixes.values.flatten().toSet()
        assertWithMessage("prefix index must cover exactly the capped dictionary")
            .that(prefixWords).isEqualTo(dict.keys)
    }

    @Test
    fun cappedLoad_isDeterministic_acrossReloads() {
        val f = tempBin("determinism", buildCkdt(syntheticWords()))
        val a = mutableMapOf<String, Int>()
        val b = mutableMapOf<String, Int>()
        BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile(f, a, mutableMapOf(), maxWords = 400)
        BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile(f, b, mutableMapOf(), maxWords = 400)
        assertWithMessage("systematic tie sampling must be deterministic")
            .that(a.keys).isEqualTo(b.keys)
    }

    @Test
    fun cappedNormalizedIndex_respectsCap_andKeepsAccentedForms() {
        // Accented canonical forms: normalization folds them onto ascii keys.
        val words = listOf("café" to 0, "casa" to 1, "città" to 2, "zanzara" to 255) +
                (0 until 200).map { "tail%04d".format(it) to 255 }
        val f = tempBin("npi", buildCkdt(words))
        val index = NormalizedPrefixIndex()
        assertWithMessage("NPI capped load must succeed").that(
            BinaryDictionaryLoader.loadIntoNormalizedIndexFromFile(f, index, maxWords = 100)
        ).isTrue()
        assertWithMessage("cap must hold in NormalizedPrefixIndex").that(index.size()).isAtMost(100)
        assertWithMessage("best-rank accented word must survive").that(index.contains("cafe")).isTrue()
        assertWithMessage("accent recovery must work post-cap")
            .that(index.getBestCanonical("citta")).isEqualTo("città")
    }

    // ── Robustness guards ──────────────────────────────────────────────────────

    @Test
    fun truncatedFile_failsGracefully_withEmptyOutputs() {
        val full = buildCkdt(syntheticWords())
        val f = tempBin("truncated", full.copyOf(full.size / 2))
        val dict = mutableMapOf<String, Int>("stale" to 1)
        val prefixes = mutableMapOf<String, MutableSet<String>>("st" to mutableSetOf("stale"))
        val ok = BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile(f, dict, prefixes)
        assertWithMessage("truncated dictionary must fail cleanly").that(ok).isFalse()
        assertWithMessage("outputs must not hold stale/partial data").that(dict).isEmpty()
        assertWithMessage("prefix outputs must not hold stale/partial data").that(prefixes).isEmpty()
    }

    @Test
    fun corruptHeaderOffsets_failGracefully() {
        val bytes = buildCkdt(syntheticWords())
        // Point canonicalOffset far past the end of the buffer.
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(16, Int.MAX_VALUE)
        val f = tempBin("corrupt", bytes)
        val dict = mutableMapOf<String, Int>()
        val ok = BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile(f, dict, mutableMapOf())
        assertWithMessage("corrupt header must fail cleanly").that(ok).isFalse()
        assertWithMessage("no partial parse on corrupt header").that(dict).isEmpty()
    }

    @Test
    fun badMagic_failsGracefully() {
        val bytes = buildCkdt(syntheticWords())
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(0, 0xDEADBEEF.toInt())
        val f = tempBin("badmagic", bytes)
        val dict = mutableMapOf<String, Int>()
        assertWithMessage("bad magic must fail cleanly").that(
            BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile(f, dict, mutableMapOf())
        ).isFalse()
    }

    // ── Real-world integration: the actual oversized pack ──────────────────────

    /** Extracts dictionary.bin from a langpack zip into a temp file. */
    private fun extractDictionary(zipPath: String): File {
        val outFile = File.createTempFile("itplus", ".bin").apply { deleteOnExit() }
        ZipFile(File(zipPath)).use { zf ->
            val entry = zf.getEntry("dictionary.bin")
            assertWithMessage("$zipPath must contain dictionary.bin").that(entry).isNotNull()
            zf.getInputStream(entry).use { input -> outFile.outputStream().use { input.copyTo(it) } }
        }
        return outFile
    }

    @Test
    fun itPlusPack_cappedLoad_staysWithinBudget_andKeepsCommonItalian() {
        val zip = File("scripts/dictionaries/langpack-it-plus.zip")
        if (!zip.exists()) return // pack not checked out; synthetic tests above still guard
        val bin = extractDictionary(zip.absolutePath)

        val dict = mutableMapOf<String, Int>()
        val prefixes = mutableMapOf<String, MutableSet<String>>()
        val t0 = System.currentTimeMillis()
        val ok = BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile(
            bin, dict, prefixes, BinaryDictionaryLoader.DEFAULT_MAX_WORDS
        )
        val elapsed = System.currentTimeMillis() - t0
        assertWithMessage("it-plus capped load must succeed").that(ok).isTrue()
        assertWithMessage("cap must hold on the real 985k-word pack")
            .that(dict.size).isAtMost(BinaryDictionaryLoader.DEFAULT_MAX_WORDS)
        assertWithMessage("common Italian words must survive the cap")
            .that(listOf("casa", "luna", "essere", "parola").all { it in dict }).isTrue()
        assertWithMessage("prefix index must be populated").that(prefixes.size).isGreaterThan(1000)
        assertWithMessage("capped load of 985k-word pack should take < 10s").that(elapsed).isLessThan(10_000)

        // The swipe path (NormalizedPrefixIndex) must also stay within budget.
        val index = NormalizedPrefixIndex()
        assertWithMessage("it-plus NPI capped load must succeed").that(
            BinaryDictionaryLoader.loadIntoNormalizedIndexFromFile(bin, index, BinaryDictionaryLoader.DEFAULT_MAX_WORDS)
        ).isTrue()
        assertWithMessage("NPI cap must hold").that(index.size()).isAtMost(BinaryDictionaryLoader.DEFAULT_MAX_WORDS)
        assertWithMessage("NPI accent lookup for a common word").that(index.contains("citta")).isTrue()

        // Determinism on the real pack: identical reload.
        val dict2 = mutableMapOf<String, Int>()
        BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile(
            bin, dict2, mutableMapOf(), BinaryDictionaryLoader.DEFAULT_MAX_WORDS
        )
        assertWithMessage("real-pack capping must be deterministic").that(dict.keys).isEqualTo(dict2.keys)
    }
}
