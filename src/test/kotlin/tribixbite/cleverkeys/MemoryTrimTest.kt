package tribixbite.cleverkeys

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.AssetManager
import android.os.Handler
import android.util.Log
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.swipe.CtcEngineAdapter
import tribixbite.cleverkeys.swipe.GeometricEngineAdapter
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * What the keyboard releases when Android asks it to trim memory (2026-12-05 memory audit).
 *
 * Before: `CleverKeysService.onTrimMemory` dropped only the painted-backdrop cache, at
 * `TRIM_MEMORY_RUNNING_LOW` and above. The process kept, whatever the level:
 *  - the emoji keyword index, a process singleton loaded once the emoji pane has opened;
 *  - both swipe engines' lexicons (English: a 28 MiB CTC memo) and the CTC encoder's ONNX session.
 *
 * The levels mean different things for a keyboard:
 *  - `RUNNING_*` (pre-Android 14 only) arrive while the keyboard may be on screen: dropping the
 *    swipe lexicon then would make the next swipe rebuild it (1-3 s, and a 50-67 MiB peak) exactly
 *    when memory is short, and dropping the emoji index would blank a search being typed. Only the
 *    backdrop cache goes, as before.
 *  - `UI_HIDDEN`: nothing of the keyboard is on screen. The emoji index goes (the pane reloads it
 *    when it next opens; a query typed before then gets the name-table results).
 *  - `BACKGROUND` and above: the process is in the cached LRU list and the next kill candidate. The
 *    swipe engines go too; the next input view's prewarm rebuilds them before the first swipe.
 *
 * Mock tier: `Log`, mocked `Context`/`AssetManager`, Objenesis-built [InputCoordinator] (see
 * `ImeTeardownExecutorShutdownTest` for why it cannot be constructed).
 */
class MemoryTrimTest {

    private val objenesis = ObjenesisStd()

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.i(any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        EmojiKeywordIndex.release()
    }

    @After
    fun tearDown() {
        EmojiKeywordIndex.release()
        unmockkAll()
    }

    companion object {
        @JvmStatic
        @org.junit.AfterClass
        fun restoreFramework() = ImeServiceHarness.uninstallFramework()
    }

    // ------------------------------------------------------------------ policy

    @Test
    fun runningLevelsReleaseOnlyTheBackdropCache() {
        assertWithMessage("RUNNING_MODERATE").that(MemoryTrimPolicy.releasesFor(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
            .isEmpty()
        for (level in intArrayOf(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW, ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)) {
            assertWithMessage("level $level, keyboard possibly on screen")
                .that(MemoryTrimPolicy.releasesFor(level)).containsExactly(TrimRelease.BACKDROP_CACHE)
        }
    }

    @Test
    fun uiHiddenAlsoReleasesTheEmojiIndexAndAnIdleVoiceEngineButKeepsTheSwipeLexicons() {
        assertWithMessage("UI_HIDDEN").that(MemoryTrimPolicy.releasesFor(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
            .containsExactly(TrimRelease.BACKDROP_CACHE, TrimRelease.EMOJI_KEYWORDS, TrimRelease.VOICE_ENGINE)
    }

    /**
     * Android 17 memory plan P2 (2026-12-10): the voice engine (130-220 MB native) is not released
     * while the keyboard may be on screen, and is from UI_HIDDEN up (idle only; the controller
     * checks, `VoiceInputControllerTest#aTrimWhileListeningKeepsTheModel`).
     */
    @Test
    fun theVoiceEngineGoesFromUiHiddenUpAndNeverWhileTheKeyboardMayShow() {
        for (level in intArrayOf(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW, ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)) {
            assertWithMessage("level $level").that(MemoryTrimPolicy.releasesFor(level)).doesNotContain(TrimRelease.VOICE_ENGINE)
        }
        for (level in intArrayOf(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN, ComponentCallbacks2.TRIM_MEMORY_BACKGROUND, ComponentCallbacks2.TRIM_MEMORY_COMPLETE)) {
            assertWithMessage("level $level").that(MemoryTrimPolicy.releasesFor(level)).contains(TrimRelease.VOICE_ENGINE)
        }
    }

    @Test
    fun backgroundAndAboveReleaseEverythingRebuildable() {
        for (level in intArrayOf(
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
        )) {
            assertWithMessage("level $level").that(MemoryTrimPolicy.releasesFor(level))
                .containsExactlyElementsIn(TrimRelease.values())
        }
    }

    // ------------------------------------------------------- swipe engines

    @Test
    fun releasingTheSwipeEnginesShutsBothDownAndKeepsTheCoordinatorOpen() {
        val geometric = mockk<GeometricEngineAdapter>(relaxed = true)
        val ctc = mockk<CtcEngineAdapter>(relaxed = true)
        val coordinator = coordinator().apply {
            setField("geometricAdapter", geometric)
            setField("ctcAdapter", ctc)
        }

        coordinator.releaseSwipeEngines()

        verify(exactly = 1) { geometric.shutdown() }
        verify(exactly = 1) { ctc.shutdown() }
        assertWithMessage("CTC adapter detached, so its lexicons and session are collectable")
            .that(coordinator.getField("ctcAdapter")).isNull()
        assertWithMessage("geometric adapter detached").that(coordinator.getField("geometricAdapter")).isNull()
        assertWithMessage("the coordinator stays open: the next input view prewarms new adapters")
            .that(coordinator.getField("closed")).isEqualTo(false)

        coordinator.releaseSwipeEngines()
        verify(exactly = 1) { geometric.shutdown() }
        verify(exactly = 1) { ctc.shutdown() }
    }

    @Test
    fun releasingTheSwipeEnginesBeforeAnySwipeIsANoOp() {
        val coordinator = coordinator()
        coordinator.releaseSwipeEngines()
        assertWithMessage("still open").that(coordinator.getField("closed")).isEqualTo(false)
    }

    // ---------------------------------------------------- sentence models

    /**
     * The swipe sentence models (about 1.8 MB for English and German) stayed for the life of the
     * process. The use after a trim answers without one and loads it on the background loader.
     */
    @Test
    fun aBackgroundTrimDropsTheSentenceModelsAndTheNextUseLoadsThemOffTheCallersThread() {
        val bytes = StaticContextLmFixtures.encode(
            unigrams = mapOf("my" to 0.01, "life" to 0.001), table = mapOf("my" to mapOf("life" to 0.05)),
        )
        val loadedOn = java.util.Collections.synchronizedList(mutableListOf<String>())
        val assets = mockk<AssetManager>(relaxed = true)
        every { assets.open(any()) } answers {
            if (firstArg<String>() != "lm_swipe/en.cklm") throw java.io.IOException("not in this test")
            loadedOn += Thread.currentThread().name
            ByteArrayInputStream(bytes)
        }
        val context = mockk<Context>(relaxed = true)
        every { context.applicationContext } returns context
        every { context.assets } returns assets
        val model = BigramModel.getInstance(null)
        fun models() = model.getField("swipeLms") as MutableMap<*, *>
        fun attempts() = model.getField("swipeLoadAttempted") as MutableSet<*>
        fun await(what: String, condition: () -> Boolean) {
            val end = System.nanoTime() + 5_000_000_000
            while (!condition() && System.nanoTime() < end) Thread.sleep(10)
            assertWithMessage(what).that(condition()).isTrue()
        }
        models().clear(); attempts().clear()
        try {
            val service = ImeServiceHarness().service
            // The painted backdrops need a Looper this tier lacks; every other release is the real one.
            mockkObject(MemoryTrimPolicy)
            every { MemoryTrimPolicy.releasesFor(any()) } answers { callOriginal() - TrimRelease.BACKDROP_CACHE }
            model.swipeLmFor(context, "en")
            await("loaded") { models().containsKey("en") }

            service.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            Thread.sleep(100)
            assertWithMessage("a hidden keyboard keeps it").that(models().keys).containsExactly("en")

            service.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
            await("dropped in the background") { models().isEmpty() && attempts().isEmpty() }

            assertWithMessage("the first use after it has no model").that(model.swipeLmFor(context, "en")).isNull()
            await("loaded again") { models().containsKey("en") }
            assertWithMessage("one load per use that found none").that(loadedOn)
                .containsExactly("BigramSeedLoader", "BigramSeedLoader")
        } finally {
            models().clear(); attempts().clear()
            // The model load read the contractions through these assets: no later class may get that parse.
            EnglishContractionBase.clearForTest()
        }
    }

    // ---------------------------------------------------------- emoji index

    @Test
    fun releasingTheEmojiIndexDropsItAndTheNextPrewarmLoadsItAgain() {
        val (context, assets) = emojiContext { ByteArrayInputStream("fire\t🔥\nfish\t🐟\n".toByteArray()) }
        EmojiKeywordIndex.prewarm(context)
        awaitLoad()
        assertWithMessage("loaded").that(EmojiKeywordIndex.search("fi")).containsExactly("🔥", "🐟").inOrder()

        EmojiKeywordIndex.release()
        assertWithMessage("not ready after release").that(EmojiKeywordIndex.isReady()).isFalse()
        assertWithMessage("search after release").that(EmojiKeywordIndex.search("fi")).isEmpty()
        assertWithMessage("stats after release").that(EmojiKeywordIndex.getStats()).isEqualTo("Not loaded")

        EmojiKeywordIndex.prewarm(context)
        awaitLoad()
        assertWithMessage("reloaded").that(EmojiKeywordIndex.search("fi")).containsExactly("🔥", "🐟").inOrder()
        verify(exactly = 2) { assets.open(any()) }
    }

    @Test
    fun aLoadStillReadingWhenReleasedPublishesNothing() {
        val reading = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val (context, _) = emojiContext {
            object : InputStream() {
                private val bytes = ByteArrayInputStream("fire\t🔥\n".toByteArray())
                override fun read(): Int {
                    reading.countDown()
                    proceed.await(10, TimeUnit.SECONDS)
                    return bytes.read()
                }
            }
        }
        EmojiKeywordIndex.prewarm(context)
        assertWithMessage("the load started reading").that(reading.await(10, TimeUnit.SECONDS)).isTrue()

        EmojiKeywordIndex.release()
        proceed.countDown()
        // Give the cancelled loader time to finish its read and reach its publish step.
        Thread.sleep(300)

        assertWithMessage("a released load must not come back as ready").that(EmojiKeywordIndex.isReady()).isFalse()
        assertWithMessage("nor answer searches").that(EmojiKeywordIndex.search("fire")).isEmpty()
    }

    // ------------------------------------------------------------------ helpers

    private fun coordinator(): InputCoordinator =
        objenesis.newInstance(InputCoordinator::class.java).apply {
            setField("syncHandler", mockk<Handler>(relaxed = true))
        }

    private fun emojiContext(open: () -> InputStream): Pair<Context, AssetManager> {
        val assets = mockk<AssetManager>()
        every { assets.open(any()) } answers { open() }
        val context = mockk<Context>()
        every { context.applicationContext } returns context
        every { context.assets } returns assets
        return context to assets
    }

    private fun awaitLoad() = runBlocking { withTimeout(5_000) { EmojiKeywordIndex.awaitReady() } }

    private fun Any.field(name: String) = javaClass.declaredFields.firstOrNull { it.name == name }
        .also {
            assertWithMessage("field '$name' on ${javaClass.simpleName}; declared: ${javaClass.declaredFields.map { f -> f.name }}")
                .that(it).isNotNull()
        }!!.apply { isAccessible = true }

    private fun Any.setField(name: String, value: Any?) = field(name).set(this, value)

    private fun Any.getField(name: String): Any? = field(name).get(this)
}
