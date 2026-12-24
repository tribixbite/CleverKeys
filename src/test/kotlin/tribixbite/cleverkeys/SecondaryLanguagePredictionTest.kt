package tribixbite.cleverkeys

import android.content.Context
import android.content.res.AssetManager
import android.os.Trace
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.autocorrect.KeyAdjacency
import tribixbite.cleverkeys.langpack.LanguagePackManager
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The secondary (bilingual) language in tap predictions (test-coverage audit 2026-12-09, row 23),
 * through the real [WordPredictor]:
 * - `secondary_prediction_weight` scales a secondary candidate's score: the same pair of words
 *   swaps places between the slider's ends (this replaces [SecondaryPredictionWeightTest]'s
 *   test-local multiplication);
 * - a word in both dictionaries is listed once;
 * - a pack with malformed bytes loads nothing, and a failed switch to ANOTHER language no longer
 *   leaves the previous secondary language serving (production fix in the same change);
 * - unloading removes the secondary words.
 *
 * Mock tier. The predictor is Objenesis-allocated with the fields prediction reads (as in
 * [LearnedDataUseGateTest]); the secondary loads run the real `loadSecondaryDictionaryAsync` →
 * `buildSecondaryDictionary` → [BinaryDictionaryLoader] over pack files written here
 * ([DictionaryTestFiles]), on a real loader worker whose results are published on that worker.
 */
class SecondaryLanguagePredictionTest {

    private val objenesis = ObjenesisStd()
    private lateinit var config: Config
    private lateinit var predictor: WordPredictor
    private lateinit var packDir: File
    private lateinit var executor: ThreadPoolExecutor
    private val packs = HashMap<String, File>()

    /** Primary English, binary-dictionary scale. `parade` and the French `parler` are rank 0-ish twins. */
    private val english = mapOf("parade" to 1_000_000, "the" to 900_000, "pardon" to 300_000)

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.d(any(), any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        mockkStatic(Trace::class)
        every { Trace.beginSection(any()) } just runs
        every { Trace.endSection() } just runs
        KeyAdjacency.resetLayout()

        config = objenesis.newInstance(Config::class.java)
        config.prediction_frequency_scale = Defaults.PREDICTION_FREQUENCY_SCALE
        config.prediction_context_boost = Defaults.PREDICTION_CONTEXT_BOOST
        config.context_source = Defaults.CONTEXT_SOURCE
        config.personalization_weight = Defaults.PERSONALIZATION_WEIGHT
        config.secondary_prediction_weight = Defaults.SECONDARY_PREDICTION_WEIGHT
        config.autocorrect_enabled = true
        config.on_device_learning_enabled = false

        // Packs: LanguagePackManager answers from [packs]; nothing is bundled.
        packDir = Files.createTempDirectory("ck-secondary").toFile()
        val manager = mockk<LanguagePackManager>(relaxed = true)
        every { manager.getDictionaryPath(any()) } answers { packs[firstArg()] }
        every { manager.getContractionsPath(any()) } returns null
        mockkObject(LanguagePackManager.Companion)
        every { LanguagePackManager.getInstance(any()) } returns manager
        val prefs = MockSharedPreferences()
        mockkStatic(DirectBootAwarePreferences::class)
        every { DirectBootAwarePreferences.get_shared_preferences(any()) } returns prefs
        val assets = mockk<AssetManager>()
        every { assets.open(any()) } answers { throw FileNotFoundException(firstArg<String>()) }
        val context = mockk<Context>(relaxed = true)
        every { context.assets } returns assets
        every { context.contentResolver } returns null

        executor = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue())
        val loader = objenesis.newInstance(AsyncDictionaryLoader::class.java)
        loader.set("requests", DictionaryLoadRequests(executor, { _, action -> action.run() }, { }))

        val dict = HashMap(english)
        val index = HashMap<String, MutableSet<String>>()
        for (w in dict.keys) for (len in 1..minOf(3, w.length)) index.getOrPut(w.substring(0, len)) { HashSet() }.add(w)
        predictor = objenesis.newInstance(WordPredictor::class.java)
        predictor.set("dictionary", AtomicReference<MutableMap<String, Int>>(dict))
        predictor.set("prefixIndex", AtomicReference<MutableMap<String, MutableSet<String>>>(index))
        predictor.set("contractionAliases", emptyMap<String, String>())
        predictor.set("customAndUserWords", emptySet<String>())
        predictor.set("disabledWords", mutableSetOf<String>())
        predictor.set("userWordOriginalCase", ConcurrentHashMap<String, String>())
        predictor.set("config", config)
        predictor.set("cachedMaxFreqForSize", -1)
        predictor.set("secondaryIndex", null)
        predictor.set("secondaryLanguageCode", "none")
        predictor.set("secondaryDisabledWords", emptySet<String>())
        predictor.set("primarySwissSpelling", false)
        predictor.set("currentLanguage", "en")
        predictor.set("dictionaryLanguageOrNull", "en")
        predictor.set("recentWords", mutableListOf<String>())
        predictor.set("languageDetector", null)
        predictor.set("context", context)
        predictor.set("asyncLoader", loader)
    }

    @After
    fun tearDown() {
        executor.shutdownNow()
        packDir.deleteRecursively()
        unmockkAll()
    }

    private fun installPack(language: String, bytes: ByteArray) {
        packs[language] = File(packDir, "$language.bin").apply { writeBytes(bytes) }
    }

    /** The production async load, waited for on its worker. */
    private fun loadSecondary(language: String) {
        val done = java.util.concurrent.CountDownLatch(1)
        predictor.loadSecondaryDictionaryAsync(language, Runnable { done.countDown() })
        assertWithMessage("the secondary load of '$language' finished").that(done.await(10, TimeUnit.SECONDS)).isTrue()
    }

    private fun bar(prefix: String) = predictor.predictWordsWithContext(prefix, emptyList()).words.map { it.lowercase() }

    private fun french() = DictionaryTestFiles.v2Pack("fr", listOf("parler" to 0, "parade" to 10, "pardonner" to 40))
    private fun spanish() = DictionaryTestFiles.v2Pack("es", listOf("partir" to 0))

    // ------------------------------------------------------------------ weight and merge

    @Test
    fun theSecondaryWeightDecidesWhetherASecondaryWordOutranksAnEquallyCommonPrimaryOne() {
        installPack("fr", french())
        loadSecondary("fr")

        config.secondary_prediction_weight = 1.5f
        val boosted = bar("par")
        config.secondary_prediction_weight = 0.5f
        val demoted = bar("par")

        assertWithMessage("1.5x: the French word leads ($boosted)").that(boosted.indexOf("parler")).isLessThan(boosted.indexOf("parade"))
        assertWithMessage("0.5x: the English word leads ($demoted)").that(demoted.indexOf("parler")).isGreaterThan(demoted.indexOf("parade"))
    }

    @Test
    fun aWordInBothDictionariesIsListedOnce() {
        installPack("fr", french())
        loadSecondary("fr")
        config.secondary_prediction_weight = 1.5f

        val words = bar("par")

        assertWithMessage("$words").that(words.count { it == "parade" }).isEqualTo(1)
        assertThat(words).contains("parler")
    }

    /**
     * M-9: the index finds `école` for typed `eco`, but the score compared the raw letters and
     * dropped every completion with an accent inside the typed part.
     */
    @Test
    fun secondaryAccentedPrefixCompletionsSurviveScoring() {
        installPack("fr", DictionaryTestFiles.v2Pack("fr", listOf("école" to 0, "économie" to 5, "écorce" to 30)))
        loadSecondary("fr")

        // Two letters: from three on, the typo search brought some of them back, below the typos'
        // penalty and only while the bar had room, which hid the loss.
        assertThat(bar("ec")).containsAtLeast("école", "économie", "écorce")
        assertThat(bar("eco")).containsAtLeast("école", "économie", "écorce")
        assertWithMessage("the whole word typed without its accent").that(bar("ecole")).contains("école")
        assertWithMessage("the accent typed").that(bar("éco")).containsAtLeast("école", "économie")
    }

    /** M-9's guard: an accent the user typed is not ignored. */
    @Test
    fun aTypedAccentDoesNotCompleteToAnUnaccentedSecondaryWord() {
        installPack("fr", DictionaryTestFiles.v2Pack("fr", listOf("ecclésiastique" to 0, "éclair" to 5)))
        loadSecondary("fr")

        val words = bar("éc")

        assertThat(words).contains("éclair")
        assertThat(words).doesNotContain("ecclésiastique")
    }

    // ------------------------------------------------------------------ failed loads and unload

    @Test
    fun aPackWithMalformedBytesLoadsNoSecondaryWords() {
        installPack("fr", ByteArray(200) { (it * 31).toByte() })

        loadSecondary("fr")

        assertThat(bar("par")).doesNotContain("parler")
        assertThat(predictor.isInDictionary("parler", false)).isFalse()
    }

    @Test
    fun aFailedSwitchToAnotherLanguageStopsServingThePreviousOne() {
        installPack("es", spanish())
        loadSecondary("es")
        assertWithMessage("precondition: Spanish is served").that(bar("par")).contains("partir")

        installPack("fr", ByteArray(200) { (it * 31).toByte() })
        loadSecondary("fr")

        assertWithMessage("the user left Spanish; a broken French pack must not keep it").that(bar("par")).doesNotContain("partir")
        assertThat(predictor.isInDictionary("partir", false)).isFalse()
    }

    /** Reloading the language already loaded (its custom words changed) with a now-unreadable pack keeps it. */
    @Test
    fun aFailedReloadOfTheLoadedLanguageKeepsIt() {
        installPack("fr", french())
        loadSecondary("fr")

        installPack("fr", ByteArray(200) { (it * 31).toByte() })
        loadSecondary("fr")

        assertThat(bar("par")).contains("parler")
    }

    @Test
    fun unloadingRemovesTheSecondaryWords() {
        installPack("fr", french())
        loadSecondary("fr")
        assertWithMessage("precondition").that(bar("par")).contains("parler")

        predictor.unloadSecondaryDictionary()

        assertThat(bar("par")).doesNotContain("parler")
        assertThat(predictor.isInDictionary("parler", false)).isFalse()
        assertWithMessage("the primary is untouched").that(bar("par")).contains("parade")
    }

    private fun Any.set(name: String, value: Any?) {
        var cls: Class<*>? = javaClass
        while (cls != null) {
            val f = cls.declaredFields.firstOrNull { it.name == name }
            if (f != null) {
                f.isAccessible = true
                f.set(this, value)
                return
            }
            cls = cls.superclass
        }
        error("no field $name on ${javaClass.name}")
    }
}
