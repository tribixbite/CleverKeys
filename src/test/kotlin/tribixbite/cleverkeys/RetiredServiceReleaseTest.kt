package tribixbite.cleverkeys

import android.content.Context
import android.content.res.AssetManager
import android.util.Log
import android.view.View
import android.view.ViewGroup
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import tribixbite.cleverkeys.langpack.LanguagePackManager
import java.io.File
import java.io.FileInputStream

/**
 * What a retired keyboard service lets go of in `onDestroy` (2026-12-11, memory plan B9). The
 * framework keeps a destroyed InputMethodService reachable until system_server collects a binder
 * proxy (on the API 34 CI emulator all 10 services retired by a recreation loop stayed reachable),
 * so whatever the service still holds then is memory the keyboard pays per recreation. The dominator
 * tree of an emulator dump with two retired services (tools/hprof_retention.py) put 0.50 of each
 * one's 0.56 MiB in the [ContractionManager]'s maps; the rest was the input view tree.
 *
 * Behaviour here (mock tier: the managers and views it drives are real objects or MockK views);
 * the wiring in `CleverKeysService.onDestroy` and the destroyed-guards are pinned by
 * [RetiredServiceReleaseDriftTest].
 */
class RetiredServiceReleaseTest {

    private lateinit var context: Context

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        val assets = mockk<AssetManager>()
        every { assets.open(any()) } answers { FileInputStream(File("src/main/assets", firstArg<String>())) }
        context = mockk(relaxed = true)
        every { context.assets } returns assets
        every { context.applicationContext } returns context
        val packs = mockk<LanguagePackManager>(relaxed = true)
        every { packs.getContractionsPath(any()) } returns null
        mockkObject(LanguagePackManager.Companion)
        every { LanguagePackManager.getInstance(any()) } returns packs
    }

    @After
    fun teardown() = unmockkAll()

    @Test
    fun releaseEmptiesEveryContractionMapOfTheTypingManager() {
        val manager = ContractionManager(context).apply { loadTypingMappings("en", null) }
        assertWithMessage("loaded: known contractions").that(manager.getTotalKnownCount()).isGreaterThan(1000)
        assertWithMessage("loaded: dont").that(manager.getNonPairedMapping("dont")).isEqualTo("don't")
        assertWithMessage("loaded: well is paired").that(manager.getPairedContractions("well")).isNotEmpty()
        assertWithMessage("loaded: paired frequencies").that(manager.getPairedFrequencyBases()).isNotEmpty()

        manager.release()

        assertWithMessage("known contractions").that(manager.getTotalKnownCount()).isEqualTo(0)
        assertWithMessage("non-paired").that(manager.getNonPairedCount()).isEqualTo(0)
        assertWithMessage("dont").that(manager.getNonPairedMapping("dont")).isNull()
        assertWithMessage("well").that(manager.getPairedContractions("well")).isNull()
        assertWithMessage("paired frequencies").that(manager.getPairedFrequencyBases()).isEmpty()
        assertWithMessage("apostrophe forms").that(manager.apostropheForms()).isEmpty()
        assertWithMessage("a released manager answers like an empty one").that(manager.isKnownContraction("don't")).isFalse()
    }

    @Test
    fun releaseOfABilingualManagerAlsoDropsTheCrossLanguageTables() {
        val manager = ContractionManager(context).apply { loadTypingMappings("fr", "en") }
        assertWithMessage("loaded: fr + en apostrophe forms").that(manager.apostropheForms()).isNotEmpty()
        manager.release()
        assertWithMessage("apostrophe forms").that(manager.apostropheForms()).isEmpty()
        assertWithMessage("demotions").that(manager.isDemoted("dont")).isFalse()
    }

    @Test
    fun detachTakesEachViewOutOfItsParentAndEmptiesGroups() {
        val frame = mockk<ViewGroup>(relaxed = true)
        val container = mockk<ViewGroup>(relaxed = true)
        every { container.parent } returns frame
        val keyboard = mockk<View>(relaxed = true)
        every { keyboard.parent } returns container
        val orphan = mockk<View>(relaxed = true)
        every { orphan.parent } returns null

        RetiredViews.detach(container, null, keyboard, orphan)

        verify(exactly = 1) { frame.removeView(container) }
        verify(exactly = 1) { container.removeAllViews() }
        verify(exactly = 1) { container.removeView(keyboard) }
        // The orphan has no parent and is no group: nothing to call, and no failure.
    }

    /** The key handler outlives the service in the framework's hands; its bridge must not lead back. */
    @Test
    fun receiverBridgeClearReceiverDropsReceiverAndTracker() {
        val receiver = mockk<KeyboardReceiver>(relaxed = true)
        val tracker = mockk<PredictionContextTracker>(relaxed = true)
        val bridge = KeyEventReceiverBridge(mockk(relaxed = true), mockk(relaxed = true))
        bridge.setReceiver(receiver)
        bridge.setContextTracker(tracker)

        bridge.clearReceiver()
        bridge.handle_event_key(KeyValue.Event.CONFIG)

        verify(exactly = 0) { receiver.handle_event_key(any()) }
        for (name in listOf("receiver", "contextTracker")) {
            val held = KeyEventReceiverBridge::class.java.getDeclaredField(name).apply { isAccessible = true }.get(bridge)
            assertWithMessage(name).that(held).isNull()
        }
    }
}
