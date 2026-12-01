package tribixbite.cleverkeys

import android.util.Log
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.AfterClass
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.contextaware.BigramStore
import tribixbite.cleverkeys.contextaware.ContextModel
import tribixbite.cleverkeys.contextaware.TrigramStore
import tribixbite.cleverkeys.persist.InMemoryLearnedStorage
import tribixbite.cleverkeys.personalization.PersonalizationEngine
import tribixbite.cleverkeys.personalization.UserVocabulary
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * THE combined-dictionary gate across languages, contractions, accents, scripts and the user's
 * own dictionaries (maintainer decisions D2/D5, 2026-11-29; [LearnableWordPolicy]).
 *
 * Every case asserts BOTH gates over a real [WordPredictor] (Objenesis-allocated; the constructor
 * needs the main Looper) whose lexicons are loaded from the SHIPPED dictionary assets by the
 * production loaders ([BinaryDictionaryLoader], the secondary as a [NormalizedPrefixIndex]):
 *  - WRITE (learn time): the word typed through the real learn funnel
 *    ([WordPredictor.addWordToContext]) after a context word gets a vocabulary count and a learned
 *    pair only when it is in the combined dictionary;
 *  - USE (suggestion time): [WordPredictor.isInCombinedDictionary] and the learned next-word read
 *    ([WordPredictor.getNextWordCandidates]) offer a stored pair only while the word is in it —
 *    including a pair stored before the gate existed.
 *
 * Persian has no bundled dictionary (it ships as a language pack), so its lexicon is a fixture
 * keyed through the production ArabicScriptFold, as the pack loader keys it.
 *
 * Decisions this pins (documented in docs/specs/context-learning-and-next-word.md):
 *  - capitalisation folds (`Hello`, `HELLO`); the curly apostrophe is the ASCII one;
 *  - a contraction / elision is in the dictionary through its apostrophe-free key, as every
 *    bundled dictionary stores it (`don't` → `dont`, `c'est` → `cest`); the 41 junk keys removed
 *    from English (`youl`, `wel`, `hel`, `shel`, `wer`) are not words;
 *  - accents are NOT folded for the primary language beyond the dictionary's own entries: a
 *    spelling counts only when the dictionary holds it (`francais` is not `français`); the
 *    secondary language is matched by its exact spellings too;
 *  - `ß`: a typed `groß` counts against a list that spells `gross`;
 *  - a DISABLED bundled word is not in the combined dictionary (as the slates already skip it); a
 *    custom or user-dictionary word overrides a disable of the same word;
 *  - nothing stored is removed when a word leaves the dictionary; it is used again when it
 *    comes back.
 */
class CombinedDictionaryGateMatrixTest {

    companion object {
        private val scheduler = ScheduledThreadPoolExecutor(1)

        /** Primary maps loaded once per language from `src/main/assets/dictionaries`. */
        private val primaryCache = HashMap<String, Map<String, Int>>()
        private val secondaryCache = HashMap<String, NormalizedPrefixIndex>()

        @JvmStatic
        @AfterClass
        fun shutdown() {
            scheduler.shutdownNow()
            scheduler.awaitTermination(2, TimeUnit.SECONDS)
        }
    }

    private val objenesis = ObjenesisStd()
    private lateinit var config: Config
    private lateinit var vocabulary: UserVocabulary
    private lateinit var bigramStorage: InMemoryLearnedStorage
    private lateinit var trigramStorage: InMemoryLearnedStorage
    private lateinit var bigramStore: BigramStore
    private lateinit var predictor: WordPredictor
    private var primary = "en"

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        mockkStatic(android.os.Trace::class)
        every { android.os.Trace.beginSection(any()) } returns Unit
        every { android.os.Trace.endSection() } returns Unit

        config = mockk(relaxed = true)
        config.on_device_learning_enabled = true
        config.context_aware_predictions_enabled = true
        config.personalized_learning_enabled = true
        config.next_word_use_learned = true
        config.completions_use_learned = true
        config.learning_aggression = "BALANCED"
    }

    @After
    fun tearDown() = unmockkAll()

    // ------------------------------------------------------------------ fixtures

    private fun asset(language: String) = File("src/main/assets/dictionaries/${language}_enhanced.bin").also {
        check(it.isFile) { "expected ${it.path} (run from the project root)" }
    }

    /**
     * [language]'s primary lexicon as the production load publishes it: the shipped list, then the
     * contraction / elision keys of `contractions_<lang>.json` (`dont`, `lacqua`), which
     * `WordPredictor.loadContractionKeysIntoMaps` adds to the map beside their aliases.
     */
    private fun primaryMap(language: String): Map<String, Int> = primaryCache.getOrPut(language) {
        val map = HashMap<String, Int>()
        check(BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile(asset(language), map, HashMap())) {
            "loading $language"
        }
        aliasesOf(language).keys.forEach { map.putIfAbsent(it, 5000) }
        map
    }

    private val aliasCache = HashMap<String, Map<String, String>>()

    /** The shipped `contractions_<lang>.json` aliases (apostrophe-free key → display form). */
    private fun aliasesOf(language: String): Map<String, String> = aliasCache.getOrPut(language) {
        val file = File("src/main/assets/dictionaries/contractions_$language.json")
        val aliases = HashMap<String, String>()
        // Read with Gson's streaming reader: ContractionJsonReader's android.util.JsonReader is an
        // android.jar stub on the host. Same lowercasing as ContractionJsonReader.forEachEntry.
        if (file.isFile) com.google.gson.stream.JsonReader(file.reader(Charsets.UTF_8)).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                val key = reader.nextName().lowercase(java.util.Locale.ROOT)
                if (reader.peek() == com.google.gson.stream.JsonToken.STRING) {
                    aliases[key] = reader.nextString().lowercase(java.util.Locale.ROOT)
                } else {
                    reader.skipValue()
                }
            }
            reader.endObject()
        }
        aliases
    }

    /**
     * [language]'s SECONDARY index as `WordPredictor.buildSecondaryDictionary` publishes it: the
     * shipped list, then its contraction / elision keys by the production rule
     * (`addSecondaryContractionKey`: a key whose accent-free group is new, at the rank floor). The
     * keys are read with Gson here (ContractionJsonReader's android.util.JsonReader is a stub on the
     * host). Custom and user-dictionary words are pinned through the real loader in
     * [aSecondaryLanguagesUserDictionaryWordsAreInTheCombinedDictionary].
     */
    private fun secondaryIndex(language: String): NormalizedPrefixIndex = secondaryCache.getOrPut(language) {
        NormalizedPrefixIndex(language).also { index ->
            check(BinaryDictionaryLoader.loadIntoNormalizedIndexFromFile(asset(language), index)) { "loading $language" }
            for (key in aliasesOf(language).keys) {
                val normalized = index.normalizeKey(key)
                if (normalized.isNotEmpty() && !index.contains(normalized)) index.addWord(key, 254)
            }
        }
    }

    /**
     * A predictor with [language]'s shipped lexicon (or [fixture], keyed through the production
     * fold) as primary, [secondary]'s as the loaded bilingual index, [custom] merged in as the
     * custom/user-dictionary words, [disabled] as Dictionary Manager disables; real learned stores.
     */
    private fun lab(
        language: String,
        secondary: String? = null,
        custom: Set<String> = emptySet(),
        disabled: Set<String> = emptySet(),
        fixture: Map<String, Int>? = null,
    ): WordPredictor {
        primary = language
        val map = HashMap(fixture?.mapKeys { ArabicScriptFold.fold(it.key.lowercase(), language) } ?: primaryMap(language))
        custom.forEach { map[it.lowercase()] = 200 }
        bigramStorage = InMemoryLearnedStorage()
        trigramStorage = InMemoryLearnedStorage()
        bigramStore = BigramStore(bigramStorage, 60_000, 120_000, scheduler)
        val trigramStore = TrigramStore(trigramStorage, 60_000, 120_000, scheduler)
        vocabulary = UserVocabulary(InMemoryLearnedStorage(), 60_000, 120_000, scheduler)
        vocabulary.set("lastCleanup", System.currentTimeMillis())
        val engine = objenesis.newInstance(PersonalizationEngine::class.java)
        engine.set("vocabulary", vocabulary)
        engine.set("enabled", true)
        engine.set("prefs", mockk<android.content.SharedPreferences>(relaxed = true))
        val p = objenesis.newInstance(WordPredictor::class.java)
        p.set("recentWords", mutableListOf<String>())
        p.set("config", config)
        p.set("currentLanguage", language)
        p.set("dictionaryLanguageOrNull", language)
        p.set("dictionary", AtomicReference<MutableMap<String, Int>>(map))
        p.set("customAndUserWords", custom.map { it.lowercase() }.toSet())
        p.set("contractionAliases", if (fixture == null) aliasesOf(language) else emptyMap<String, String>())
        p.set("disabledWords", disabled.toMutableSet())
        p.set("secondaryDisabledWords", emptySet<String>())
        p.set("secondaryLanguageCode", secondary ?: "none")
        p.set("secondaryIndex", secondary?.let { secondaryIndex(it) })
        p.set("contextModel", ContextModel(bigramStore, trigramStore, language))
        p.set("personalizationEngine", engine)
        p.set("userWordOriginalCase", ConcurrentHashMap<String, String>())
        p.set("languageDetector", null)
        predictor = p
        return p
    }

    /** Types [context] then [word] [times] times through the real learn funnel (one sentence each). */
    private fun type(context: String, word: String, times: Int = 3) {
        repeat(times) {
            predictor.addWordToContext(context, fieldAllowsPersonalizedLearning = true)
            predictor.addWordToContext(word, fieldAllowsPersonalizedLearning = true)
            predictor.onSentenceBoundary()
        }
    }

    private fun normal(word: String) = word.lowercase().trim()
    private fun usage(word: String): Int = vocabulary.getWordUsage(normal(word))?.usageCount ?: 0
    private fun pair(context: String, word: String): Int =
        bigramStore.getAllBigrams(primary, normal(context)).firstOrNull { it.word2 == normal(word) }?.frequency ?: 0

    private fun nextWords(context: String): List<String> =
        predictor.getNextWordCandidates(listOf(normal(context)), 10).map { it.word }

    /**
     * Both gates for one case: [context] is a known word of the primary, [word] the case; [known]
     * the expected combined-dictionary answer.
     */
    private fun assertGates(case: String, context: String, word: String, known: Boolean) {
        assertWithMessage("$case: context '$context' must be a dictionary word")
            .that(predictor.isInCombinedDictionary(context)).isTrue()
        assertWithMessage("$case: isInCombinedDictionary('$word')").that(predictor.isInCombinedDictionary(word)).isEqualTo(known)
        type(context, word)
        assertWithMessage("$case: learned usage of '$word'").that(usage(word)).isEqualTo(if (known) 3 else 0)
        assertWithMessage("$case: learned pair '$context → $word'").that(pair(context, word)).isEqualTo(if (known) 3 else 0)
        // USE: a stored pair (learned, or old data from before the gate) shows only for a known word.
        repeat(3) { bigramStore.recordBigram(primary, normal(context), normal(word)) }
        val shown = nextWords(context).contains(normal(word))
        assertWithMessage("$case: next-word after '$context' offers '$word'").that(shown).isEqualTo(known)
    }

    // ------------------------------------------------------------------ 1. languages

    @Test
    fun aSecondaryLanguageWordIsLearnedAndUsed() {
        lab("en", secondary = "es")
        assertGates("en+es `gracias`", "the", "gracias", known = true)
        lab("en", secondary = "es")
        assertGates("en+es `mañana`", "the", "mañana", known = true)
        lab("en", secondary = "es")
        assertGates("a word of neither language", "the", "zorpf", known = false)
    }

    @Test
    fun aSurfaceValidInOneLanguageOnly() {
        lab("en")
        assertGates("`gracias` with English alone", "the", "gracias", known = false)
        lab("es")
        assertGates("`gracias` with Spanish primary", "de", "gracias", known = true)
    }

    @Test
    fun autoDetectSwitchingTheNextWordLanguageKeepsTheGate() {
        lab("en", secondary = "es")
        // Auto-Detect moves only the next-word language; the gate is the loaded lexicons'.
        predictor.set("currentLanguage", "es")
        assertWithMessage("secondary word, detected language").that(predictor.isInCombinedDictionary("gracias")).isTrue()
        assertWithMessage("primary word, detected language").that(predictor.isInCombinedDictionary("the")).isTrue()
        assertWithMessage("neither").that(predictor.isInCombinedDictionary("zorpf")).isFalse()
    }

    @Test
    fun aLanguagePackRemovedAndAddedBackKeepsItsLearningIntact() {
        lab("en", secondary = "es")
        type("the", "gracias")
        assertWithMessage("learned while bilingual").that(usage("gracias")).isEqualTo(3)
        val index = secondaryIndex("es")
        predictor.set("secondaryIndex", null)
        predictor.set("secondaryLanguageCode", "none")
        assertWithMessage("pack removed: not in the dictionary").that(predictor.isInCombinedDictionary("gracias")).isFalse()
        assertWithMessage("pack removed: not offered").that(nextWords("the")).doesNotContain("gracias")
        type("the", "gracias")
        assertWithMessage("pack removed: no new learning").that(usage("gracias")).isEqualTo(3)
        assertWithMessage("pack removed: stored pair intact").that(pair("the", "gracias")).isEqualTo(3)
        predictor.set("secondaryIndex", index)
        predictor.set("secondaryLanguageCode", "es")
        assertWithMessage("pack back: offered again").that(nextWords("the")).contains("gracias")
        assertWithMessage("pack back: same counts").that(usage("gracias")).isEqualTo(3)
    }

    /**
     * Coordinator follow-up 2026-11-30: a SECONDARY language gets the primary's treatment — case,
     * the curly apostrophe, its own contraction / elision keys, the same spelling rule (a spelling
     * counts when its list holds it) — so each word's verdict as the secondary equals its verdict
     * with that language as the primary (or the English primary's own), and both gates follow it.
     */
    private fun assertSecondaryMatchesPrimary(language: String, primaryContext: String, words: List<String>, mustKnow: Set<String>) {
        for (word in words) {
            lab(language)
            val asPrimary = predictor.isInCombinedDictionary(word)
            assertWithMessage("$language as the primary: context `$primaryContext`")
                .that(predictor.isInCombinedDictionary(primaryContext)).isTrue()
            if (word in mustKnow) assertWithMessage("$language as the primary must know `$word`").that(asPrimary).isTrue()
            // The English primary may hold the spelling itself (`chateau`, `manana` are English list entries).
            lab("en")
            val inEnglish = predictor.isInCombinedDictionary(word)
            lab("en", secondary = language)
            assertGates("$language as the secondary: `$word`", "the", word, known = asPrimary || inEnglish)
        }
    }

    @Test
    fun frenchAsTheSecondaryLanguageIsTreatedAsThePrimaryWouldBe() {
        assertSecondaryMatchesPrimary(
            "fr", "et",
            listOf("c'est", "c’est", "l'homme", "aujourd'hui", "Bonjour", "FRANÇAIS", "français", "francais", "Château", "chateau"),
            mustKnow = setOf("c'est", "c’est", "l'homme", "aujourd'hui", "Bonjour", "FRANÇAIS", "français", "Château"),
        )
    }

    @Test
    fun italianAndSpanishAsTheSecondaryLanguageAreTreatedAsThePrimaryWouldBe() {
        assertSecondaryMatchesPrimary(
            "it", "con", listOf("l'acqua", "dell'acqua", "Perché", "perche"), mustKnow = setOf("l'acqua", "dell'acqua", "Perché"),
        )
        assertSecondaryMatchesPrimary(
            "es", "de", listOf("mañana", "manana", "Gracias", "MAÑANA", "árbol", "arbol"), mustKnow = setOf("mañana", "Gracias", "MAÑANA", "árbol"),
        )
    }

    /**
     * The secondary language's Android user-dictionary words count, as the primary's do: the real
     * `buildSecondaryDictionary` over the shipped Spanish list, with the platform reads mocked.
     */
    @Test
    fun aSecondaryLanguagesUserDictionaryWordsAreInTheCombinedDictionary() {
        lab("en")
        io.mockk.mockkObject(tribixbite.cleverkeys.langpack.LanguagePackManager.Companion)
        val packs = mockk<tribixbite.cleverkeys.langpack.LanguagePackManager>(relaxed = true)
        every { tribixbite.cleverkeys.langpack.LanguagePackManager.getInstance(any()) } returns packs
        every { packs.getDictionaryPath("es") } returns asset("es")
        every { packs.getContractionsPath(any()) } returns null
        val prefs = mockk<android.content.SharedPreferences>(relaxed = true)
        every { prefs.getString(any(), any()) } returns "{}"
        mockkStatic(DirectBootAwarePreferences::get_shared_preferences)
        every { DirectBootAwarePreferences.get_shared_preferences(any()) } returns prefs
        io.mockk.mockkObject(UserDictionaryWords)
        every { UserDictionaryWords.read(any(), "es") } returns listOf("Zlatanería" to 200)
        val context = mockk<android.content.Context>(relaxed = true)
        every { context.assets.open(any()) } throws java.io.IOException("no asset on the host")
        predictor.set("context", context)
        val build = WordPredictor::class.java.getDeclaredMethod("buildSecondaryDictionary", String::class.java)
            .apply { isAccessible = true }
        val index = build.invoke(predictor, "es") as NormalizedPrefixIndex
        predictor.set("secondaryIndex", index)
        predictor.set("secondaryLanguageCode", "es")
        assertWithMessage("a shipped Spanish word").that(predictor.isInCombinedDictionary("gracias")).isTrue()
        assertGates("es secondary user-dictionary word", "the", "zlatanería", known = true)
    }

    // ------------------------------------------------------------------ 2. contractions and elisions

    @Test
    fun englishContractions() {
        for (word in listOf("don't", "I'm", "you'll", "we're", "don’t")) {
            lab("en")
            assertGates("en `$word`", "the", word, known = true)
        }
        lab("en")
        assertGates("the apostrophe-less typed form `dont`", "the", "dont", known = true)
    }

    @Test
    fun theRemovedJunkKeysAreNotWords() {
        for (word in listOf("youl", "wel", "hel", "shel", "wer")) {
            lab("en")
            assertGates("removed junk key `$word`", "the", word, known = false)
        }
    }

    @Test
    fun frenchElisions() {
        for (word in listOf("c'est", "l'homme", "aujourd'hui", "c’est")) {
            lab("fr")
            assertGates("fr `$word`", "et", word, known = true)
        }
    }

    @Test
    fun italianElisions() {
        for (word in listOf("l'acqua", "dell'acqua")) {
            lab("it")
            assertGates("it `$word`", "con", word, known = true)
        }
    }

    // ------------------------------------------------------------------ 3. accents, ß, case

    @Test
    fun accentsCountOnlyAsTheDictionarySpellsThem() {
        lab("fr")
        assertGates("fr `français`", "et", "français", known = true)
        lab("fr")
        assertGates("fr unaccented `francais`", "et", "francais", known = primaryMap("fr").containsKey("francais"))
        lab("en", secondary = "es")
        assertGates("es secondary unaccented `manana`", "the", "manana", known = primaryMap("en").containsKey("manana"))
        lab("en")
        assertGates("en `café`", "the", "café", known = primaryMap("en").containsKey("café"))
    }

    @Test
    fun germanSharpSAndUmlauts() {
        lab("de")
        assertGates("de `straße`", "und", "straße", known = true)
        lab("de")
        assertGates("de umlaut `schön`", "und", "schön", known = true)
        // A list spelling `ss` (Swiss) still knows a typed `ß`: the existing lookup ([sharpSDictionaryKey]).
        lab("de", fixture = mapOf("und" to 255, "gross" to 200))
        assertGates("de `groß` against a Swiss list", "und", "groß", known = true)
    }

    @Test
    fun capitalisation() {
        lab("en")
        assertGates("sentence-start `Hello`", "the", "Hello", known = true)
        lab("en")
        assertGates("ALL CAPS `HELLO`", "the", "HELLO", known = true)
        lab("en", custom = setOf("Boston"))
        assertGates("a proper noun stored capitalised", "the", "Boston", known = true)
    }

    // ------------------------------------------------------------------ 4. Persian / Arabic script

    @Test
    fun persianHalfSpaceAndTheArabicFold() {
        val fixture = mapOf("و" to 255, "می‌شود" to 200, "کتاب" to 180)
        lab("fa", fixture = fixture)
        assertGates("fa ZWNJ `می‌شود`", "و", "می‌شود", known = true)
        lab("fa", fixture = fixture)
        // The Arabic keyboard's kaf (ك) types the Persian keheh (ک): folded by the lookup.
        assertGates("fa through ArabicScriptFold `كتاب`", "و", "كتاب", known = true)
        lab("fa", fixture = fixture)
        assertGates("fa without the half-space", "و", "میشود", known = false)
    }

    // ------------------------------------------------------------------ 5. user words, disables

    @Test
    fun customAndUserDictionaryWordsCountAndDisabledWordsDoNot() {
        lab("en", custom = setOf("kubectl"))
        assertGates("a custom word", "the", "kubectl", known = true)
        lab("en", disabled = setOf("hello"))
        assertGates("a disabled bundled word", "the", "hello", known = false)
        lab("en", custom = setOf("hello"), disabled = setOf("hello"))
        assertGates("a custom word overrides its disable", "the", "hello", known = true)
    }

    /**
     * Maintainer, 2026-11-29: "if the user accidentally or purposefully temporarily removes a large
     * custom dictionary all related learning would be lost as soon as anything is typed." Removing
     * it, typing and saving several times, and adding it back leaves the counts identical and the
     * suggestions back; the stores are saved and reloaded from storage in between.
     */
    @Test
    fun learningForCustomWordsSurvivesRemovingAndReAddingTheCustomDictionary() {
        lab("en", custom = setOf("kubectl", "zkubelet"))
        assertWithMessage("fixture: neither word is a bundled English word")
            .that(listOf("kubectl", "zkubelet").filter { primaryMap("en").containsKey(it) }).isEmpty()
        type("the", "kubectl")
        type("the", "zkubelet")
        val before = listOf(usage("kubectl"), usage("zkubelet"), pair("the", "kubectl"), pair("the", "zkubelet"))
        assertWithMessage("learned").that(before).containsExactly(3, 3, 3, 3).inOrder()

        // The custom dictionary goes (a Dictionary Manager reload republishes the lexicon without it).
        val withCustom = HashMap(primaryMap("en")).apply { put("kubectl", 200); put("zkubelet", 200) }
        predictor.set("dictionary", AtomicReference<MutableMap<String, Int>>(HashMap(primaryMap("en"))))
        predictor.set("customAndUserWords", emptySet<String>())
        repeat(3) {
            type("the", "kubectl", times = 2)
            type("the", "zkubelet", times = 2)
            bigramStore.flush()
            vocabulary.flush()
        }
        assertWithMessage("removed: not offered").that(nextWords("the")).containsNoneOf("kubectl", "zkubelet")
        // A reload from storage (process restart) prunes nothing either.
        bigramStore = BigramStore(bigramStorage, 60_000, 120_000, scheduler)
        predictor.set("contextModel", ContextModel(bigramStore, TrigramStore(trigramStorage, 60_000, 120_000, scheduler), "en"))
        val during = listOf(usage("kubectl"), usage("zkubelet"), pair("the", "kubectl"), pair("the", "zkubelet"))
        assertWithMessage("removed: stored learning untouched").that(during).isEqualTo(before)

        predictor.set("dictionary", AtomicReference<MutableMap<String, Int>>(withCustom))
        predictor.set("customAndUserWords", setOf("kubectl", "zkubelet"))
        assertWithMessage("re-added: offered again").that(nextWords("the")).containsAtLeast("kubectl", "zkubelet")
        val after = listOf(usage("kubectl"), usage("zkubelet"), pair("the", "kubectl"), pair("the", "zkubelet"))
        assertWithMessage("re-added: counts identical").that(after).isEqualTo(before)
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
