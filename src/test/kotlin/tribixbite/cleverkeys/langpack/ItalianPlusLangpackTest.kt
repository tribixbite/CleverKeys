package tribixbite.cleverkeys.langpack

import android.os.Trace
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import java.io.File
import java.util.zip.ZipFile
import org.json.JSONObject
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.BinaryDictionaryLoader
import tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader

/**
 * Smoke test of the Italian Plus pack (`scripts/dictionaries/langpack-it-plus.zip`) through the
 * app's real readers.
 *
 * The fork's pack is deliberately larger than upstream's 100k-word input bound, but bounded in
 * both dimensions the GH #184 fix cares about: `scripts/slice_langpack.py` keeps the 300,000 most
 * common words (the fork's own cap) and the rebuilt `dictionary.bin` is ~7.8 MiB, inside the
 * unchanged 16 MiB member cap. The pack also drops its uncurated REPLACE-only
 * `contractions.json` and the dead `prefix_boost.bin`, so the curated Italian REPLACE/PAIRED
 * split shipped in the APK stays authoritative (`luna` is a real word, `l'una` is its variant).
 *
 * Mock tier: `Log`/`Trace` are android.jar stubs on the loader path.
 */
class ItalianPlusLangpackTest {

    companion object {
        private val PACK = File("scripts/dictionaries/langpack-it-plus.zip")

        private lateinit var dict: Map<String, Int>
        private lateinit var bin: ByteArray

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            mockkStatic(Log::class, Trace::class)
            every { Log.d(any(), any()) } returns 0
            every { Log.i(any(), any()) } returns 0
            every { Log.w(any(), any<String>()) } returns 0
            every { Log.e(any(), any()) } returns 0
            every { Log.e(any(), any(), any()) } returns 0
            every { Trace.beginSection(any()) } returns Unit
            every { Trace.endSection() } returns Unit

            bin = ZipFile(PACK).use { zip ->
                zip.getInputStream(zip.getEntry("dictionary.bin")).use { it.readBytes() }
            }
            val file = File.createTempFile("langpack-it-plus-dictionary", ".bin").apply { deleteOnExit() }
            file.writeBytes(bin)
            val loaded = HashMap<String, Int>()
            check(BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile(file, loaded, HashMap())) {
                "Italian Plus pack dictionary failed to load"
            }
            dict = loaded
        }

        @JvmStatic
        @AfterClass
        fun tearDownClass() = unmockkAll()
    }

    @Test
    fun manifestMatchesTheDictionaryAndDropsUncuratedMembers() {
        val (manifest, members) = ZipFile(PACK).use { zip ->
            val json = zip.getInputStream(zip.getEntry("manifest.json"))
                .use { JSONObject(it.readBytes().toString(Charsets.UTF_8)) }
            json to zip.entries().asSequence().map { it.name }.toSet()
        }
        assertThat(manifest.getString("code")).isEqualTo("it")
        assertThat(manifest.getInt("wordCount")).isEqualTo(dict.size)
        assertThat(manifest.getBoolean("hasPrefixBoost")).isFalse()
        // The pack must not override the curated contraction data with its REPLACE-only map,
        // and prefix_boost's only consumer (the neural engine) was deleted in ADR-011.
        assertThat(members).containsExactly(
            "dictionary.bin", "manifest.json", "unigrams.txt", "NOTICE.txt"
        )
        assertThat(manifest.getString("license")).isEqualTo("GPL-3.0-only")
        assertThat(manifest.getString("attribution")).contains("CC BY-SA 4.0")
        assertThat(manifest.getString("attribution")).contains("Modified: converted to a CleverKeys frequency list.")
        assertThat(manifest.getString("source")).startsWith("https://")
    }

    @Test
    fun theDictionaryLoadsWithinTheImportCaps() {
        assertThat(bin.size.toLong()).isAtMost(CkdtDictionaryReader.MAX_DICTIONARY_BYTES)
        val entries = CkdtDictionaryReader.readEntries(bin)
        assertThat(entries.size).isAtMost(CkdtDictionaryReader.MAX_WORD_COUNT)
        assertThat(entries.size).isEqualTo(dict.size)
        assertThat(dict.size).isEqualTo(300_000)
    }

    @Test
    fun coreItalianWordsAndAccentsArePresent() {
        for (w in listOf(
            "che", "per", "non", "una", "ciao",
            "perché", "più", "è", // accented spelling is canonical
            "perche", "piu", // accent-free spellings stay usable
        )) {
            assertWithMessage("'$w' in the pack").that(dict).containsKey(w)
        }
    }

    @Test
    fun realElisionBasesAreInTheVocabulary() {
        // These are the words the old runtime guard existed to protect: they are genuine
        // Italian words, so the pack must carry them and the curated pairs table must offer
        // the elision alongside (never replace) them.
        for (w in listOf("luna", "lago", "duomo", "signora")) {
            assertWithMessage("'$w' in the pack").that(dict).containsKey(w)
        }
    }

    @Test
    fun theCuratedItalianPairsKeepElisionBasesOutOfReplaceMode() {
        val replace = File("src/main/assets/dictionaries/contractions_it.json")
            .readText(Charsets.UTF_8)
        val pairs = File("src/main/assets/dictionaries/contraction_pairs_it.json")
            .readText(Charsets.UTF_8)
        for (w in listOf("luna", "lago", "duomo", "signora")) {
            assertWithMessage("'$w' must not be REPLACE-mapped").that(replace).doesNotContain("\"$w\"")
            assertWithMessage("'$w' must be paired").that(pairs).contains("\"$w\"")
        }
    }
}
