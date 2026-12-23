package tribixbite.cleverkeys.autocorrect

import org.junit.AfterClass
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.AccentNormalizer
import java.io.File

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
}
