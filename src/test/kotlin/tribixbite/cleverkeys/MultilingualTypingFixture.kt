package tribixbite.cleverkeys

import android.content.Context
import android.content.res.AssetManager
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import tribixbite.cleverkeys.autocorrect.SecondaryBypassEval
import tribixbite.cleverkeys.autocorrect.WordOrigins
import tribixbite.cleverkeys.langpack.LanguagePackManager
import java.io.File
import java.io.FileInputStream

/**
 * The tap-typing language setups of the multilingual lookup audit (2026-11-30) over the SHIPPED
 * assets: a [WordPredictor] loaded as `PredictionCoordinator` loads it (primary dictionary with
 * its contraction alias keys merged as `loadContractionKeysIntoMaps` does, the secondary index
 * with its keys through [WordPredictor.addSecondaryContractionKey], the primary's word origins
 * from `word_origins_<lang>.tsv`) and the typing [ContractionManager] for the same pair, wired
 * together as `KeyboardComponentGraph` wires them.
 *
 * Mock tier: callers run [SecondaryBypassEval.setUpClass] first (android.util.Log, Trace, the
 * shared autocorrect Config) and [SecondaryBypassEval.tearDownClass] after; [contractionManager]
 * needs `mockkObject(LanguagePackManager.Companion)` active while it loads, which it sets up.
 */
internal object MultilingualTypingFixture {
    private const val DICT = "src/main/assets/dictionaries"

    /** The shipped `contractions_<lang>.json` (apostrophe-free key → display form), lowercased. */
    fun aliases(language: String): Map<String, String> {
        val file = File("$DICT/contractions_$language.json")
        if (!file.isFile) return emptyMap()
        val type = object : TypeToken<Map<String, String>>() {}.type
        val raw: Map<String, String> = file.reader(Charsets.UTF_8).use { Gson().fromJson(it, type) }
        return raw.entries.associate { it.key.lowercase() to it.value.lowercase() }
    }

    /** [language]'s primary map with its contraction keys merged as loadContractionKeysIntoMaps does. */
    fun primaryWithAliases(language: String): Triple<HashMap<String, Int>, HashMap<String, MutableSet<String>>, Map<String, String>> {
        if (language == "en") {
            val en = ShippedTapDictionary.withContractionAliases()
            return Triple(en.dictionary, en.prefixIndex, en.aliases)
        }
        val (dict, prefix) = SecondaryBypassEval.primaryDictionary(language)
        val realWordBases = ShippedTapDictionary.realWordContractionBases()
        val kept = LinkedHashMap<String, String>()
        for ((bare, apo) in aliases(language)) {
            if (bare in realWordBases) continue
            kept[bare] = apo
            dict[bare] = dict[apo] ?: dict[bare] ?: 5000
            for (len in 1..minOf(3, bare.length)) prefix.getOrPut(bare.substring(0, len)) { HashSet() }.add(bare)
        }
        return Triple(dict, prefix, kept)
    }

    /**
     * A predictor for [primary] with [secondary] (null: no secondary language), NOT yet wired to
     * a [ContractionManager] (see [wire]).
     */
    fun predictor(primary: String, secondary: String?): WordPredictor {
        val (dict, prefix, primaryAliases) = primaryWithAliases(primary)
        // SecondaryBypassEval.predictor always loads a secondary index; a monolingual setup
        // loads any one and then removes it, as unloadSecondaryDictionary leaves the fields.
        val p = SecondaryBypassEval.predictor(primary, dict, prefix, primaryAliases, secondary ?: "en")
        val indexField = WordPredictor::class.java.getDeclaredField("secondaryIndex").apply { isAccessible = true }
        if (secondary == null) {
            indexField.set(p, null)
            WordPredictor::class.java.getDeclaredField("secondaryLanguageCode").apply { isAccessible = true }.set(p, "none")
        } else {
            val index = indexField.get(p) as NormalizedPrefixIndex
            for (key in aliases(secondary).keys) WordPredictor.addSecondaryContractionKey(index, key)
        }
        // The primary list's origin table, as the dictionary load publishes it (readWordOrigins).
        WordPredictor::class.java.getDeclaredField("wordOrigins").apply { isAccessible = true }.set(p, origins(primary))
        // Publish the correction gate as setLanguage / publishSecondary do in production, so the
        // per-call path is the production one (cached gate and view), not the test-double fallback.
        WordPredictor::class.java.getDeclaredMethod("refreshCorrectionGate").apply { isAccessible = true }.invoke(p)
        return p
    }

    /** [language]'s shipped `word_origins_<lang>.tsv`, or [WordOrigins.NONE] when it ships none. */
    fun origins(language: String): WordOrigins {
        val file = File("$DICT/word_origins_$language.tsv")
        return if (file.isFile) file.bufferedReader().use { WordOrigins.parse(it) } else WordOrigins.NONE
    }

    /** The typing ContractionManager over the shipped files for [primary] + [secondary]. */
    fun contractionManager(primary: String, secondary: String?): ContractionManager {
        val assets = mockk<AssetManager>()
        every { assets.open(any()) } answers { FileInputStream(File("src/main/assets", firstArg<String>())) }
        val context = mockk<Context>(relaxed = true)
        every { context.assets } returns assets
        every { context.applicationContext } returns context
        val packs = mockk<LanguagePackManager>(relaxed = true)
        every { packs.getContractionsPath(any()) } returns null
        mockkObject(LanguagePackManager.Companion)
        every { LanguagePackManager.getInstance(any()) } returns packs
        return ContractionManager(context).also { it.loadTypingMappings(primary, secondary) }
    }

    /** One setup: the predictor and the typing mappings, wired as KeyboardComponentGraph wires them. */
    class Setup(val primary: String, val secondary: String?, val predictor: WordPredictor, val contractions: ContractionManager) {
        val label: String get() = if (secondary == null) primary else "$primary+$secondary"
    }

    /** [predictor] + [contractionManager] for one language pair, wired (`setContractionDemotions`). */
    fun wired(primary: String, secondary: String?): Setup {
        val p = predictor(primary, secondary)
        val c = contractionManager(primary, secondary)
        p.setContractionDemotions(c)
        return Setup(primary, secondary, p, c)
    }
}
