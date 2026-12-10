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
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.langpack.LanguagePackManager
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * A failed primary dictionary load (test-coverage audit 2026-12-09, row 12): what the keyboard is
 * left with when the async load cannot finish.
 *
 * - A pack whose header is valid but whose body is damaged fails the async load (no bundled list
 *   to fall back to), and [WordPredictor]'s `onLoadFailed` runs the synchronous
 *   [WordPredictor.loadDictionary] chain, ends the loading state and runs the caller's callback.
 * - An `OutOfMemoryError` during the parse used to escape the loader's `catch (Exception)` into
 *   the worker's FutureTask, which kept it unread: neither callback fired and the predictor stayed
 *   "loading" with no new dictionary for the rest of the process. Now the failure callback fires,
 *   and the predictor does not repeat the allocation on the main thread; it keeps serving the
 *   dictionary it had.
 *
 * Mock tier. REAL: [AsyncDictionaryLoader.loadDictionaryAsync] (its probe order, its catches) on a
 * real single-thread worker, [DictionaryLoadRequests], the predictor's load callback. The loader
 * and predictor are Objenesis-allocated (their constructors build main-looper Handlers); a
 * published result runs on the worker thread instead of the main looper. The predictor is a spy
 * only so the synchronous [WordPredictor.loadDictionary] fallback is recorded rather than run
 * (it reads preferences, the user dictionary and the n-gram model).
 */
class AsyncDictionaryLoadFailureTest {

    private val objenesis = ObjenesisStd()
    private val context = mockk<Context>(relaxed = true)
    private lateinit var executor: ThreadPoolExecutor
    private lateinit var damagedPack: File

    @Before
    fun setup() {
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

        // An imported pack: the shipped list's header and first 4 KiB, so the word list runs out
        // mid-entry (header valid, body damaged).
        damagedPack = Files.createTempFile("ck-damaged", ".bin").toFile()
        damagedPack.writeBytes(File("src/main/assets/dictionaries/en_enhanced.bin").readBytes().copyOf(4096))
        val packs = mockk<LanguagePackManager>(relaxed = true)
        every { packs.getDictionaryPath("xx") } returns damagedPack
        mockkObject(LanguagePackManager.Companion)
        every { LanguagePackManager.getInstance(any()) } returns packs

        // A pack-only language: nothing bundled.
        val assets = mockk<AssetManager>()
        every { assets.open(any()) } answers { throw FileNotFoundException(firstArg<String>()) }
        every { context.assets } returns assets

        executor = ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue())
    }

    @After
    fun teardown() {
        executor.shutdownNow()
        damagedPack.delete()
        unmockkAll()
    }

    /** The real loader on [executor], publishing on the worker thread. */
    private fun loader(): AsyncDictionaryLoader = objenesis.newInstance(AsyncDictionaryLoader::class.java).also {
        it.setField("requests", DictionaryLoadRequests(executor, { _, action -> action.run() }, { }))
    }

    /** A predictor serving [previous] (the last dictionary that loaded), with a recording sync fallback. */
    private fun predictor(previous: Map<String, Int>): WordPredictor {
        val p = objenesis.newInstance(WordPredictor::class.java)
        p.setField("asyncLoader", loader())
        p.setField("dictionary", AtomicReference<MutableMap<String, Int>>(HashMap(previous)))
        p.setField("prefixIndex", AtomicReference<MutableMap<String, MutableSet<String>>>(HashMap()))
        val spy = spyk(p, recordPrivateCalls = true)
        every { spy.loadDictionary(any(), any()) } just runs
        return spy
    }

    private fun CountDownLatch.awaitOrFail(what: String) =
        assertWithMessage(what).that(await(10, TimeUnit.SECONDS)).isTrue()

    // ------------------------------------------------------------------ through the predictor

    @Test
    fun aDamagedPackBodyFailsTheAsyncLoadAndRunsTheSynchronousLoad() {
        val predictor = predictor(mapOf("previous" to 500))
        val done = CountDownLatch(1)

        predictor.loadDictionaryAsync(context, "xx", Runnable { done.countDown() })

        done.awaitOrFail("the caller's callback ran after the failed load")
        verify(exactly = 1) { predictor.loadDictionary(context, "xx") }
        assertWithMessage("no longer loading").that(predictor.isLoading()).isFalse()
    }

    @Test
    fun anOutOfMemoryParseEndsTheLoadWithoutAMainThreadRetry() {
        mockkObject(BinaryDictionaryLoader)
        every { BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile(any(), any(), any()) } throws
            OutOfMemoryError("test: Failed to allocate the word list")
        val predictor = predictor(mapOf("previous" to 500))
        val done = CountDownLatch(1)

        predictor.loadDictionaryAsync(context, "xx", Runnable { done.countDown() })

        done.awaitOrFail("the caller's callback ran after the out-of-memory load")
        assertWithMessage("no longer loading").that(predictor.isLoading()).isFalse()
        verify(exactly = 0) { predictor.loadDictionary(any(), any()) }
        @Suppress("UNCHECKED_CAST")
        val served = (predictor.getField("dictionary") as AtomicReference<MutableMap<String, Int>>).get()
        assertWithMessage("the dictionary that loaded last is still served").that(served).containsExactly("previous", 500)
    }

    // ------------------------------------------------------------------ the loader alone

    @Test
    fun theLoaderReportsAnOutOfMemoryParseAsAFailedLoad() {
        mockkObject(BinaryDictionaryLoader)
        every { BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile(any(), any(), any()) } throws
            OutOfMemoryError("test: Failed to allocate the word list")
        val failure = AtomicReference<Exception?>()
        var completed = false
        val done = CountDownLatch(1)

        loader().loadDictionaryAsync(context, "xx", object : AsyncDictionaryLoader.LoadCallback {
            override fun onLoadStarted(language: String) {}
            override fun onLoadCustomWords(
                context: Context,
                dictionary: MutableMap<String, Int>,
                prefixIndex: MutableMap<String, MutableSet<String>>,
            ): Set<String> = emptySet()
            override fun onLoadComplete(dictionary: Map<String, Int>, prefixIndex: Map<String, Set<String>>) {
                completed = true
                done.countDown()
            }
            override fun onLoadFailed(language: String, error: Exception) {
                failure.set(error)
                done.countDown()
            }
        })

        done.awaitOrFail("a callback fired")
        assertThat(completed).isFalse()
        assertThat(failure.get()).isInstanceOf(DictionaryLoadException::class.java)
        assertThat(failure.get()).hasCauseThat().isInstanceOf(OutOfMemoryError::class.java)
    }

    private fun Any.getField(name: String): Any? {
        var cls: Class<*>? = javaClass
        while (cls != null) {
            cls.declaredFields.firstOrNull { it.name == name }?.let { it.isAccessible = true; return it.get(this) }
            cls = cls.superclass
        }
        error("no field $name on ${javaClass.name}")
    }

    private fun Any.setField(name: String, value: Any?) {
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
