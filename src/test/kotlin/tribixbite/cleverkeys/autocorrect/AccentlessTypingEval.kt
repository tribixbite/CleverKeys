package tribixbite.cleverkeys.autocorrect

import android.util.Xml
import io.mockk.every
import io.mockk.mockkStatic
import org.junit.AfterClass
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import org.kxml2.io.KXmlParser
import tribixbite.cleverkeys.AccentNormalizer
import tribixbite.cleverkeys.BinaryDictionaryLoader
import tribixbite.cleverkeys.KeyboardData
import tribixbite.cleverkeys.WordPredictor
import java.io.File
import java.util.zip.ZipFile

/**
 * Opt-in measurement (`CK_ACCENTLESS_EVAL=1`): what space-bar autocorrect makes of every accented
 * word of a bundled list typed WITHOUT its accents, with the stuck-key step (1.4) on and off.
 * One row per typed form in `build/eval/accentless/<lang>.tsv`: typed, its accented spellings
 * (most frequent first) with their frequency, the output, the output without step 1.4.
 */
class AccentlessTypingEval {

    companion object {
        @JvmStatic @BeforeClass fun setUpClass() = SecondaryBypassEval.setUpClass()
        @JvmStatic @AfterClass fun tearDownClass() = SecondaryBypassEval.tearDownClass()

        /** [lang]'s downloadable pack list as a primary map + prefix index, through the production loader. */
        fun packDictionary(lang: String): Pair<HashMap<String, Int>, HashMap<String, MutableSet<String>>> {
            val bin = File.createTempFile("langpack-$lang-dictionary", ".bin")
            try {
                ZipFile("scripts/dictionaries/langpack-$lang.zip").use { zip ->
                    zip.getInputStream(zip.getEntry("dictionary.bin")).use { input -> bin.outputStream().use { input.copyTo(it) } }
                }
                val dict = HashMap<String, Int>()
                val prefix = HashMap<String, MutableSet<String>>()
                check(BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile(bin, dict, prefix)) { "$lang pack did not load" }
                return dict to prefix
            } finally {
                bin.delete()
            }
        }

        /**
         * Publish the correction gate as a dictionary load does. The fixture predictor has none and
         * derives one per call, so its correction view and accent index would be rebuilt per word.
         */
        fun publishCorrectionGate(predictor: WordPredictor): WordPredictor = predictor.also {
            WordPredictor::class.java.getDeclaredMethod("refreshCorrectionGate").apply { isAccessible = true }.invoke(it)
        }

        /** The letter-key grid of the shipped layout [board]. Call after [setUpClass]. */
        fun layoutLetters(board: String): Map<Char, Pair<Float, Float>> {
            mockkStatic(Xml::class)
            every { Xml.newPullParser() } answers { KXmlParser() }
            return LayoutLetterGrid.of(KeyboardData.load_string_exn(File("src/main/layouts/$board.xml").readText()))
        }
    }

    @Test
    fun measure() {
        assumeTrue("set CK_ACCENTLESS_EVAL=1", System.getenv("CK_ACCENTLESS_EVAL") == "1")
        val out = File("build/eval/accentless").apply { mkdirs() }
        val limit = System.getenv("CK_ACCENTLESS_LIMIT")?.toInt() ?: Int.MAX_VALUE
        for (lang in listOf("fr", "de", "es", "it", "pt", "sv")) {
            val (dict, prefix) = SecondaryBypassEval.primaryDictionary(lang)
            val predictor = SecondaryBypassEval.predictor(lang, dict, prefix, emptyMap(), "none")
            val off = AutocorrectTuning.DEFAULT.copy(elongationCollapseEnabled = false)
            val forms = dict.keys.filter { AccentNormalizer.normalize(it).let { n -> n != it && n.length == it.length && n !in dict } }
                .groupBy { AccentNormalizer.normalize(it) }
                .mapValues { (_, v) -> v.sortedByDescending { dict[it] } }
                .entries.sortedByDescending { dict[it.value.first()] }.take(limit)
            File(out, "$lang.tsv").printWriter().use { w ->
                for ((typed, twins) in forms) {
                    val now = predictor.autoCorrect(typed, AutocorrectTuning.DEFAULT)
                    val without = predictor.autoCorrect(typed, off)
                    w.println(listOf(typed, twins.joinToString("/"), dict[twins.first()], now, dict[now.lowercase()] ?: 0,
                        without, dict[without.lowercase()] ?: 0).joinToString("\t"))
                }
            }
        }
    }

    /**
     * Pack languages, same switch: (1) neighbour-key typos whose wrong key is the NFD base of a letter
     * with its own key (`и`, `і`, `у`), in the 5,000 most frequent words, `CK_ACCENTLESS_LIMIT` words
     * where set: how many come back right, and how many become the twin (`неи` → `ней`); (2) the mean
     * time of one `autoCorrect` of an unknown 5-letter partial. `build/eval/accentless/packs.tsv`.
     */
    @Test
    fun measurePacks() {
        assumeTrue("set CK_ACCENTLESS_EVAL=1", System.getenv("CK_ACCENTLESS_EVAL") == "1")
        val out = File("build/eval/accentless").apply { mkdirs() }
        val limit = System.getenv("CK_ACCENTLESS_LIMIT")?.toInt() ?: 5000
        val slips = setOf('и', 'і', 'у')
        File(out, "packs.tsv").printWriter().use { w ->
            for ((lang, board) in listOf("ru" to "cyrl_jcuken_ru", "uk" to "cyrl_jcuken_uk", "el" to null, "he" to "hebr_1_il")) {
                val (dict, prefix) = packDictionary(lang)
                KeyAdjacency.setLayoutLetters(board?.let(::layoutLetters) ?: emptyMap())
                val predictor = publishCorrectionGate(SecondaryBypassEval.predictor(lang, dict, prefix, emptyMap(), "none"))
                val top = dict.keys.sortedWith(compareByDescending<String> { dict[it] }.thenBy { it }).take(limit)
                if (lang == "ru" || lang == "uk") {
                    var typos = 0; var right = 0; var twin = 0
                    for (word in top) for (i in word.indices) for (key in slips) {
                        if (word.length < 3 || word[i] == key || !KeyAdjacency.areNeighbors(word[i], key)) continue
                        val typed = word.replaceRange(i, i + 1, key.toString())
                        if (typed in dict) continue
                        typos++
                        val fixed = predictor.autoCorrect(typed, AutocorrectTuning.DEFAULT)
                        if (fixed == word) right++
                        else if (fixed != typed && AccentNormalizer.normalize(fixed) == AccentNormalizer.normalize(typed)) twin++
                    }
                    w.println("$lang\tneighbour typos\t$typos\tright\t$right\taccent twin instead\t$twin")
                }
                val partials = top.filter { it.length == 6 }.map { it.dropLast(1) }.filter { it !in dict }.distinct().take(300)
                repeat(2) { partials.forEach { predictor.autoCorrect(it, AutocorrectTuning.DEFAULT) } }
                val start = System.nanoTime()
                partials.forEach { predictor.autoCorrect(it, AutocorrectTuning.DEFAULT) }
                w.println("$lang\tautoCorrect mean ms\t%.2f\tover\t${partials.size}".format((System.nanoTime() - start) / 1e6 / partials.size))
            }
        }
        KeyAdjacency.setLayoutLetters(emptyMap())
    }
}
