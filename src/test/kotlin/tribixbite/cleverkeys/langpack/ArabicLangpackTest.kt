package tribixbite.cleverkeys.langpack

import android.os.Trace
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipFile
import org.json.JSONObject
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.ArabicScriptFold
import tribixbite.cleverkeys.BinaryDictionaryLoader
import tribixbite.cleverkeys.Config
import tribixbite.cleverkeys.Defaults
import tribixbite.cleverkeys.WordChars
import tribixbite.cleverkeys.WordPredictor
import tribixbite.cleverkeys.autocorrect.FrequencyFloor
import tribixbite.cleverkeys.autocorrect.KeyAdjacency
import tribixbite.cleverkeys.swipe.ctc.CtcImportedPackSupport
import tribixbite.cleverkeys.swipe.ctc.CtcLanguageSupport
import tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader
import tribixbite.cleverkeys.swipe.geometric.GeoLayoutFixtures
import tribixbite.cleverkeys.swipe.geometric.LayoutProjection

/**
 * The Arabic pack (`scripts/dictionaries/langpack-ar.zip`, 2026-12-06, GH #88/#195; method and
 * numbers in docs/eval/2026-12-06-arabic-langpack.md) through the app's real readers:
 *
 * - the import caps ([CkdtDictionaryReader]) and the manifest's licence metadata (the word data
 *   is CC BY-SA wordfreq and must carry its attribution);
 * - the tap path: [BinaryDictionaryLoader] fills the dictionary and its prefix index, and a
 *   [WordPredictor] over them offers the expected completions for typed prefixes;
 * - the alphabet: Arabic letters only (no Latin, digits, tatweel, harakat or Persian/Urdu
 *   letters), every letter a word character for [WordChars];
 * - no lookup fold: `ar` has no [ArabicScriptFold] table, hamza forms are distinct words, and a
 *   word typed without its hamza is NOT matched to the hamza spelling (a known limit, recorded
 *   in the eval doc; hamza-tolerant matching would be an app change);
 * - swipe: no CTC model for Arabic; the geometric engine templates every word on the shipped
 *   Arabic layouts.
 *
 * Mock tier: `Log`/`Trace` are android.jar stubs on the loader and predictor paths.
 */
class ArabicLangpackTest {

    companion object {
        private val PACK = File("scripts/dictionaries/langpack-ar.zip")

        /** U+0621..U+063A and U+0641..U+064A: the 28 letters, hamza and its carriers, ة and ى. */
        private val ARABIC_LETTERS: Set<Char> = (('ء'..'غ') + ('ف'..'ي')).toSet()

        private lateinit var dict: Map<String, Int>
        private lateinit var prefixIndex: Map<String, MutableSet<String>>
        private lateinit var bin: ByteArray
        private lateinit var predictor: WordPredictor

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            mockkStatic(Log::class, Trace::class)
            every { Log.d(any(), any()) } returns 0
            every { Log.d(any(), any(), any()) } returns 0
            every { Log.i(any(), any()) } returns 0
            every { Log.w(any(), any<String>()) } returns 0
            every { Log.e(any(), any()) } returns 0
            every { Log.e(any(), any(), any()) } returns 0
            every { Trace.beginSection(any()) } returns Unit
            every { Trace.endSection() } returns Unit
            KeyAdjacency.resetLayout()

            bin = ZipFile(PACK).use { zip ->
                zip.getInputStream(zip.getEntry("dictionary.bin")).use { it.readBytes() }
            }
            val file = File.createTempFile("langpack-ar-dictionary", ".bin").apply { deleteOnExit() }
            file.writeBytes(bin)
            val loaded = HashMap<String, Int>()
            val index = HashMap<String, MutableSet<String>>()
            check(BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile(file, loaded, index)) {
                "Arabic pack dictionary failed to load"
            }
            dict = loaded
            prefixIndex = index
            predictor = arabicPredictor(loaded, index)
        }

        @JvmStatic
        @AfterClass
        fun tearDownClass() = unmockkAll()

        /** A real predictor over the loaded pack for language `ar` (harness of WordPredictorHalfSpaceTest). */
        private fun arabicPredictor(
            words: HashMap<String, Int>,
            index: HashMap<String, MutableSet<String>>,
        ): WordPredictor {
            val objenesis = org.objenesis.ObjenesisStd()
            val config = objenesis.newInstance(Config::class.java).apply {
                prediction_frequency_scale = Defaults.PREDICTION_FREQUENCY_SCALE
                prediction_context_boost = Defaults.PREDICTION_CONTEXT_BOOST
                context_source = Defaults.CONTEXT_SOURCE
                personalization_weight = Defaults.PERSONALIZATION_WEIGHT
                secondary_prediction_weight = Defaults.SECONDARY_PREDICTION_WEIGHT
                autocorrect_enabled = true
                autocorrect_min_word_length = Defaults.AUTOCORRECT_MIN_WORD_LENGTH
                autocorrect_char_match_threshold = Defaults.AUTOCORRECT_CHAR_MATCH_THRESHOLD
                autocorrect_max_length_diff = Defaults.AUTOCORRECT_MAX_LENGTH_DIFF
                autocorrect_confidence_min_frequency = FrequencyFloor.SLIDER_MIN
                autocorrect_prefix_length = Defaults.AUTOCORRECT_PREFIX_LENGTH
                swipe_debug_detailed_logging = false
            }
            val p = objenesis.newInstance(WordPredictor::class.java)
            fun set(name: String, value: Any?) {
                val field = WordPredictor::class.java.getDeclaredField(name)
                field.isAccessible = true
                field.set(p, value)
            }
            set("dictionary", AtomicReference<MutableMap<String, Int>>(words))
            set("prefixIndex", AtomicReference<MutableMap<String, MutableSet<String>>>(index))
            set("contractionAliases", emptyMap<String, String>())
            set("customAndUserWords", emptySet<String>())
            set("disabledWords", mutableSetOf<String>())
            set("userWordOriginalCase", ConcurrentHashMap<String, String>())
            set("config", config)
            set("cachedMaxFreqForSize", -1)
            set("secondaryIndex", null)
            set("secondaryLanguageCode", "none")
            set("currentLanguage", "ar")
            return p
        }

        private fun bar(typed: String): List<String> = predictor.predictWordsWithContext(typed, emptyList()).words
    }

    @Test
    fun manifestMatchesTheDictionaryAndCarriesTheAttribution() {
        val (manifest, notice) = ZipFile(PACK).use { zip ->
            val m = zip.getInputStream(zip.getEntry("manifest.json")).use {
                JSONObject(it.readBytes().toString(Charsets.UTF_8))
            }
            val n = zip.getEntry("NOTICE.txt")?.let { e -> zip.getInputStream(e).use { it.readBytes().toString(Charsets.UTF_8) } }
            m to n
        }
        assertThat(manifest.getString("code")).isEqualTo("ar")
        assertThat(manifest.getInt("wordCount")).isEqualTo(dict.size)
        assertThat(manifest.has("model")).isFalse() // no CTC encoder: geometric only
        assertThat(manifest.optString("license")).isEqualTo("GPL-3.0-only")
        assertThat(manifest.optString("attribution")).contains("wordfreq")
        assertThat(manifest.optString("attribution")).contains("CC BY-SA 4.0")
        assertThat(manifest.optString("attribution")).contains("Ayaspell")
        assertThat(manifest.optString("source")).contains("https://github.com/rspeer/wordfreq")
        assertWithMessage("NOTICE.txt travels in the pack").that(notice).isNotNull()
        assertThat(notice).contains("Creative Commons Attribution-ShareAlike 4.0")
    }

    @Test
    fun theDictionaryLoadsWithinTheImportCaps() {
        assertThat(bin.size.toLong()).isAtMost(CkdtDictionaryReader.MAX_DICTIONARY_BYTES)
        val entries = CkdtDictionaryReader.readEntries(bin)
        assertThat(entries.size).isAtMost(CkdtDictionaryReader.MAX_WORD_COUNT)
        assertThat(entries.size).isEqualTo(dict.size)
        assertThat(dict.size).isEqualTo(50_000)
    }

    @Test
    fun everyWordIsSpelledWithArabicLettersOnly() {
        for (w in dict.keys) {
            assertWithMessage("'$w' (${w.map { "U+%04X".format(it.code) }}) letters")
                .that(w.all { it in ARABIC_LETTERS }).isTrue()
        }
        // What the gate removed from wordfreq's list: Latin (the, http), Persian/Urdu letters
        // (علی, فی with U+06CC; ڤي), tatweel.
        for (w in listOf("the", "http", "of", "علی", "فی", "إلی", "ڤي")) {
            assertWithMessage("'$w' must not be in the pack").that(dict).doesNotContainKey(w)
        }
        assertThat(dict.keys.none { w -> w.any { it in "یکگپچژڤٱـ" } }).isTrue()
        // One-letter words: only the conjunction و (allowlisted; informal typing detaches it).
        assertThat(dict.keys.filter { it.length == 1 }).containsExactly("و")
    }

    @Test
    fun profanityAndReviewedFragmentsAreDropped() {
        for (w in listOf("نيك", "كس", "طيز", "زب", "شرموطة", "قحبة", "ال", "لل", "هذ")) {
            assertWithMessage("'$w' must not be offered").that(dict).doesNotContainKey(w)
        }
        // Ordinary vocabulary that the same profanity source lists stays.
        for (w in listOf("فرج", "قضيب", "اغتصاب")) {
            assertWithMessage("'$w' is ordinary vocabulary").that(dict).containsKey(w)
        }
    }

    @Test
    fun coreWordsAreInThePackAndRankAtTheTop() {
        val top = dict.entries.sortedWith(compareBy({ -it.value }, { it.key })).take(40).map { it.key }
        for (w in listOf("في", "من", "على", "أن", "إلى", "الذي", "التي", "هذا")) {
            assertWithMessage("'$w' among the 40 most frequent").that(top).contains(w)
        }
    }

    @Test
    fun theLoaderPrefixIndexHoldsTheCompletions() {
        assertThat(prefixIndex["ال"]).containsAtLeast("الذي", "التي", "الله")
        assertThat(prefixIndex["ف"]).contains("في")
        assertThat(prefixIndex["م"]).contains("من")
        assertThat(prefixIndex["عل"]).contains("على")
    }

    @Test
    fun typedPrefixesOfferTheExpectedWords() {
        assertWithMessage("bar for ال").that(bar("ال")).containsAtLeast("التي", "الذي")
        assertWithMessage("bar for ف").that(bar("ف")).contains("في")
        assertWithMessage("bar for م").that(bar("م")).contains("من")
        assertWithMessage("bar for عل").that(bar("عل")).contains("على")
        assertWithMessage("bar for الذ").that(bar("الذ")).contains("الذي")
        assertWithMessage("bar for إل").that(bar("إل")).contains("إلى")
    }

    @Test
    fun arabicLettersAreWordCharactersAndArabicPunctuationIsNot() {
        for (w in dict.keys) {
            assertWithMessage("'$w' spelled with letters").that(WordChars.isSpelledWithLetters(w)).isTrue()
        }
        val text = "قال إن الكتاب، في المكتبة؟"
        for ((i, c) in text.withIndex()) {
            val expected = c in ARABIC_LETTERS
            assertWithMessage("'$c' at $i word char").that(WordChars.isWordCharAt(text, i)).isEqualTo(expected)
        }
    }

    @Test
    fun noLookupFoldAndHamzaFormsAreDistinctWords() {
        assertThat(ArabicScriptFold.isActive("ar")).isFalse()
        for (w in dict.keys) {
            assertWithMessage("'$w' unchanged by the ar fold").that(ArabicScriptFold.fold(w, "ar")).isSameInstanceAs(w)
        }
        // Both spellings people type are words of their own: hamza and hamza-less, ي- and ى-final.
        for (w in listOf("أن", "ان", "إلى", "الى", "أنا", "انا", "في", "فى", "الذي", "الذى")) {
            assertWithMessage("'$w' in the pack").that(predictor.isInDictionary(w)).isTrue()
        }
        // Known limit: a word typed without its hamza does not match the hamza spelling when the
        // hamza-less form is not itself a pack word (no hamza-tolerant matching yet).
        assertThat(dict).containsKey("وأضاف")
        assertThat(predictor.isInDictionary("واضاف")).isFalse()
        // Persian letters are a different word in ar (the fa fold does not apply).
        assertThat(predictor.isInDictionary("فی")).isFalse()
    }

    @Test
    fun swipeIsServedByTheGeometricEngineOnEveryArabicLayout() {
        assertWithMessage("no static CTC row for ar").that(CtcLanguageSupport.SUPPORTED).doesNotContainKey("ar")
        val ranked = CkdtDictionaryReader.readEntries(bin).map { it.word }
        assertWithMessage("an imported ar pack never qualifies for the a–z CTC encoder")
            .that(CtcImportedPackSupport.evaluate("ar", ranked).eligible).isFalse()

        fun untypeable(name: String): List<String> {
            val layout = GeoLayoutFixtures.load(
                File("src/main/layouts/$name.xml"),
                includeLocCorners = true, appendBottomRow = false, aspect = GeoLayoutFixtures.DEFAULT_ASPECT,
            )
            return ranked.filter { LayoutProjection.project(it, layout) == null }
        }
        // Arabic PC (and its Hindu-numeral twin) carry all 36 letters: آ إ أ as long-press symbols.
        for (name in listOf("arab_pc", "arab_pc_hindu")) {
            assertWithMessage("ar words the geometric engine cannot template on $name (first 20)")
                .that(untypeable(name).take(20)).isEmpty()
        }
        // Known layout gap (2026-12-06): Arabic Alt has no key or symbol for آ or إ, so exactly the
        // pack words spelled with one of them cannot be typed or swiped there. Adding them is a
        // layout (app) change; this pins the size of the gap until then.
        val withMaddaOrHamzaBelow = ranked.filter { w -> w.any { it == 'آ' || it == 'إ' } }
        assertThat(withMaddaOrHamzaBelow).hasSize(1_699)
        assertWithMessage("arab_alt: untypeable words are exactly those with آ or إ")
            .that(untypeable("arab_alt")).containsExactlyElementsIn(withMaddaOrHamzaBelow)
    }
}
