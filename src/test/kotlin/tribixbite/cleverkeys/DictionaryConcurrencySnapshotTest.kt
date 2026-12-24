package tribixbite.cleverkeys

import android.content.Context
import android.content.SharedPreferences
import android.content.res.AssetManager
import android.os.Trace
import android.util.Log
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.gson.Gson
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
import tribixbite.cleverkeys.langpack.LanguagePackManager
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * The prediction worker reads the serving dictionary, the user's words and the contraction tables
 * while the main thread changes them (a word added from the bar, a Dictionary Manager edit, a
 * language switch). Every change must therefore publish a NEW collection: one a reader already
 * holds never changes, and no reader sees a half-loaded table. The worker's exceptions were also
 * dropped unlogged, so a clash showed only as a missing prediction.
 *
 * Most tests observe the state from inside a load (an asset or provider read is the hook), which
 * needs no thread timing; one stress test runs real threads over [DictionaryManager].
 */
class DictionaryConcurrencySnapshotTest {

    private val objenesis = ObjenesisStd()
    private lateinit var context: Context
    private val stored = ConcurrentHashMap<String, String>()

    /** Runs whenever a shipped asset is opened: the state a reader would see mid-load. */
    private var onAssetOpen: (String) -> Unit = {}

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        mockkStatic(Trace::class)
        every { Trace.beginSection(any()) } just runs
        every { Trace.endSection() } just runs

        val assets = mockk<AssetManager>()
        every { assets.open(any()) } answers {
            onAssetOpen(firstArg())
            FileInputStream(File("src/main/assets", firstArg<String>()))
        }
        context = mockk(relaxed = true)
        every { context.assets } returns assets
        every { context.applicationContext } returns context
        val packs = mockk<LanguagePackManager>(relaxed = true)
        every { packs.getContractionsPath(any()) } returns null
        every { packs.getDictionaryPath(any()) } returns null
        mockkObject(LanguagePackManager.Companion)
        every { LanguagePackManager.getInstance(any()) } returns packs

        val prefs = mockk<SharedPreferences>(relaxed = true)
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { editor.putString(any(), any()) } answers { stored[firstArg()] = secondArg(); editor }
        every { editor.remove(any()) } answers { stored.remove(firstArg<String>()); editor }
        every { prefs.edit() } returns editor
        every { prefs.getString(any(), any()) } answers { stored[firstArg()] ?: secondArg() }
        every { prefs.getStringSet(any(), any()) } returns emptySet()
        mockkStatic(DirectBootAwarePreferences::get_shared_preferences)
        every { DirectBootAwarePreferences.get_shared_preferences(any()) } returns prefs
        mockkObject(UserDictionaryWords)
        every { UserDictionaryWords.read(any(), any()) } returns emptyList()
    }

    @After
    fun tearDown() = unmockkAll()

    // ------------------------------------------------------------------ WordPredictor

    private fun predictor(vararg words: Pair<String, Int>): WordPredictor {
        val p = objenesis.newInstance(WordPredictor::class.java)
        val dict = linkedMapOf(*words)
        val index = HashMap<String, MutableSet<String>>()
        for (word in dict.keys) for (n in 1..minOf(3, word.length)) index.getOrPut(word.take(n)) { HashSet() }.add(word)
        p.setField("dictionary", AtomicReference<MutableMap<String, Int>>(dict))
        p.setField("prefixIndex", AtomicReference<MutableMap<String, MutableSet<String>>>(index))
        p.setField("customAndUserWords", emptySet<String>())
        p.setField("disabledWords", mutableSetOf<String>())
        p.setField("userWordOriginalCase", ConcurrentHashMap<String, String>())
        p.setField("shadowedBaseFrequencies", ConcurrentHashMap<String, Int>())
        p.setField("currentLanguage", "en")
        p.setField("context", context)
        return p
    }

    @Suppress("UNCHECKED_CAST")
    private fun WordPredictor.dict() = (getField("dictionary") as AtomicReference<Map<String, Int>>).get()

    @Suppress("UNCHECKED_CAST")
    private fun WordPredictor.index() = (getField("prefixIndex") as AtomicReference<Map<String, Set<String>>>).get()

    private fun WordPredictor.incrementalUpdate(added: Map<String, Int>, removed: Set<String>) {
        WordPredictor::class.java.getDeclaredMethod("handleIncrementalUpdate", Map::class.java, Set::class.java)
            .apply { isAccessible = true }.invoke(this, added, removed)
    }

    /** A deep copy of what a reader holds, to compare with what it holds later. */
    private fun Map<String, Set<String>>.copy() = mapValues { (_, words) -> words.toSet() }

    @Test
    fun wordPredictorIncrementalUpdatesNeverMutatePreviouslyPublishedMap() {
        val p = predictor("the" to 1_000_000, "news" to 700_000, "zyzzyva" to 5_500)
        val before = p.dict()
        val indexBefore = p.index()
        val words = before.toMap()
        val buckets = indexBefore.copy()

        p.incrementalUpdate(mapOf("newterm" to 200), emptySet())

        assertWithMessage("the map a reader holds").that(before).isEqualTo(words)
        assertWithMessage("the index a reader holds").that(indexBefore).isEqualTo(buckets)
        assertThat(p.dict()).containsKey("newterm")
        assertThat(p.index()["new"]).containsExactly("news", "newterm")
        assertWithMessage("untouched buckets are shared, not copied").that(p.index()["the"]).isSameInstanceAs(indexBefore["the"])

        val added = p.dict()
        val addedIndex = p.index()
        p.incrementalUpdate(emptyMap(), setOf("newterm"))
        assertThat(added).containsKey("newterm")
        assertThat(addedIndex["new"]).containsExactly("news", "newterm")
        assertThat(p.dict()).isEqualTo(words)
        assertThat(p.index()).isEqualTo(buckets)
    }

    @Test
    fun aReloadPublishesNewMapsAndRebuildsNothingWhenNothingChanged() {
        val p = predictor("the" to 1_000_000, "news" to 700_000, "zyzzyva" to 5_500)
        val before = p.dict()
        val indexBefore = p.index()
        val words = before.toMap()
        val buckets = indexBefore.copy()
        stored["custom_words_en"] = """{"Newterm":200}"""

        p.reloadCustomAndUserWords()

        assertWithMessage("the map a reader holds").that(before).isEqualTo(words)
        assertWithMessage("the index a reader holds").that(indexBefore).isEqualTo(buckets)
        assertThat(p.dict()).containsKey("newterm")
        assertThat(p.index()["new"]).containsExactly("news", "newterm")
        assertThat(p.applyUserWordCase("newterm")).isEqualTo("Newterm")

        // The bar's add runs this on the main thread right after the preference listener applied
        // the same word: nothing is left to do, so nothing may be copied or rebuilt.
        val served = p.dict()
        val bucket = p.index()["the"]
        val userWords = p.getField("customAndUserWords")
        p.reloadCustomAndUserWords()
        assertThat(p.dict()).isSameInstanceAs(served)
        assertWithMessage("the prefix index is not rebuilt").that(p.index()["the"]).isSameInstanceAs(bucket)
        assertThat(p.getField("customAndUserWords")).isSameInstanceAs(userWords)
    }

    /** The reload reads the stores without a lock; an edit landing meanwhile must not be undone. */
    @Test
    fun aWordAddedWhileAReloadReadsTheStoresIsKept() {
        val p = predictor("the" to 1_000_000, "zyzzyva" to 5_500)
        var reads = 0
        every { UserDictionaryWords.read(any(), any()) } answers {
            if (reads++ == 0) {
                stored["custom_words_en"] = """{"Meanwhile":255}"""
                p.incrementalUpdate(mapOf("Meanwhile" to 255), emptySet())
            }
            emptyList()
        }

        p.reloadCustomAndUserWords()

        assertThat(p.dict()).containsKey("meanwhile")
        assertWithMessage("still the user's own word").that(p.getField("customAndUserWords") as Set<*>).contains("meanwhile")
        assertThat(p.applyUserWordCase("meanwhile")).isEqualTo("Meanwhile")
    }

    /** The synchronous fallback load serves the old list until the new one is complete. */
    @Test
    fun aSynchronousLoadServesTheOldDictionaryUntilTheNewOneIsComplete() {
        val p = predictor("previous" to 500)
        p.setField("asyncLoader", mockk<AsyncDictionaryLoader>(relaxed = true))
        p.setField("recentWords", mutableListOf<String>())
        val before = p.dict()
        val seen = ArrayList<Set<String>>()
        onAssetOpen = { seen += p.dict().keys.toSet() }

        p.loadDictionary(context, "sv")

        assertWithMessage("assets were read").that(seen).isNotEmpty()
        for (words in seen) assertWithMessage("served during the load").that(words).containsExactly("previous")
        assertWithMessage("the map a reader holds").that(before.keys).containsExactly("previous")
        assertThat(p.dict().size).isGreaterThan(10_000)
        assertThat(p.dict()).doesNotContainKey("previous")
        assertThat(p.index()["och"]).contains("och")
    }

    // -------------------------------------------------------------- DictionaryManager

    private fun dictionaryManager(): DictionaryManager = objenesis.newInstance(DictionaryManager::class.java).apply {
        setField("prefs", DirectBootAwarePreferences.get_shared_preferences(context))
        setField("gson", Gson())
        setField("userWords", mutableSetOf<String>())
        setField("currentLanguage", "en")
    }

    @Test
    fun dictionaryManagerPublishesANewSetForEveryChange() {
        val manager = dictionaryManager()
        manager.addUserWord("Alpha")
        val held = manager.getField("userWords") as Set<*>
        manager.addUserWord("Beta")
        assertWithMessage("the set a reader holds").that(held).containsExactly("Alpha")
        manager.clearUserDictionary()
        assertWithMessage("the set a reader holds").that(held).containsExactly("Alpha")
        assertThat(manager.isUserWord("Alpha")).isFalse()
    }

    @Test
    fun dictionaryManagerConcurrentReadAndMutateNeverThrowsCme() {
        val manager = dictionaryManager()
        // "Always" is stored throughout: no reader may miss it, whatever else changes.
        manager.addUserWord("Always")
        repeat(300) { manager.addUserWord("Word$it") }
        val failure = AtomicReference<Throwable>()
        val stop = AtomicBoolean(false)
        val readers = List(2) {
            thread {
                try {
                    while (!stop.get()) check(manager.isUserWordIgnoringCase("ALWAYS")) { "a stored word was missed" }
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                }
            }
        }
        repeat(500) {
            manager.addUserWord("Extra")
            manager.removeUserWord("Extra")
        }
        stop.set(true)
        readers.forEach { it.join() }
        assertWithMessage("reader failure").that(failure.get()).isNull()
        assertWithMessage("the folded view follows the last change").that(manager.isUserWordIgnoringCase("extra")).isFalse()
    }

    // ------------------------------------------------------------- ContractionManager

    @Test
    fun contractionManagerLoadAndReleasePublishesAtomicSnapshot() {
        val manager = ContractionManager(context).apply { loadTypingMappings("en", null) }
        val misses = ArrayList<String>()
        onAssetOpen = { asset ->
            if (manager.getNonPairedMapping("dont") != "don't") misses += "dont @ $asset"
            if (manager.getPairedContractions("well") != listOf("we'll")) misses += "well @ $asset"
            if (!manager.isKnownContraction("don't")) misses += "don't @ $asset"
        }
        manager.loadTypingMappings("en", "fr")
        assertWithMessage("the old tables serve until the new ones are complete").that(misses).isEmpty()
        onAssetOpen = {}
        assertThat(manager.isDemoted("dont")).isTrue()
        assertThat(manager.getNonPairedMapping("cest")).isEqualTo("c'est")

        // A list handed out earlier does not change under its reader.
        val variants = manager.getPairedContractions("dont")
        val copy = variants!!.toList()
        manager.loadSwipeDisplayMappings("fr")
        manager.loadLanguageContractions("en")
        assertThat(variants).isEqualTo(copy)
        manager.release()
        assertThat(variants).isEqualTo(copy)
        assertThat(manager.getAliasKeys()).isEmpty()
    }

    // -------------------------------------------------------------- SuggestionHandler

    /** A source pin: the runner is a private field built in the constructor of a view-bound class. */
    @Test
    fun suggestionHandlerPredictionTaskRunnerLogsTaskErrors() {
        val source = File("src/main/kotlin/tribixbite/cleverkeys/SuggestionHandler.kt").readText()
        val declaration = source.substringAfter("private val predictionTasks = ").substringBefore("\n\n")
        assertThat(declaration).containsMatch("""PredictionTaskRunner\(\s*onTaskError = \{[^}]*Log\.e\(TAG""")
    }

    // ------------------------------------------------------------------ reflection

    private fun Any.field(name: String): java.lang.reflect.Field =
        javaClass.getDeclaredField(name).apply { isAccessible = true }

    private fun Any.setField(name: String, value: Any?) = field(name).set(this, value)

    private fun Any.getField(name: String): Any? = field(name).get(this)
}
