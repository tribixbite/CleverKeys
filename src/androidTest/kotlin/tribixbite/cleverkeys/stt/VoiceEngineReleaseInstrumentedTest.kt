package tribixbite.cleverkeys.stt

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.assumeLogged
import tribixbite.cleverkeys.logRan
import tribixbite.cleverkeys.stt.VoiceTestAudio.readWav
import java.io.File

/**
 * Android 17 memory plan, test E3 (2026-12-10): the voice engine gives its native memory back
 * when closed. The keyboard loads the engine for a dictation and closes it 60 s after the last
 * one, or at once on a trim (`VoiceInputController.releaseEngineIfIdle`); an engine whose close
 * leaves its inference arenas behind (the XNNPACK allocator measured 274-540 MB left over, voice
 * engine skill) would turn every dictation into a permanent increase of the process's charged
 * memory. `VoiceEngineDeviceBenchmark` logs this figure; this test asserts it.
 *
 * Five cycles of load → transcribe the sample → close, through the registry as the keyboard does.
 * Native live = `Debug.getNativeHeapAllocatedSize()` (not RSS, which swings with pages the
 * allocator has freed but not returned), read after a GC so finalizer-held natives are counted
 * out. Asserts: after every close native live is within [CLOSE_SLACK_MIB] of the pre-load
 * baseline, and from cycle 2 to 5 it grows by at most [GROWTH_SLACK_MIB] (a leak of one engine
 * per cycle would be ~130 MiB for the tiny pack).
 *
 * Needs the voice pack in the androidTest APK (`-PtestVoicePack`, which CI's instrumented workflow
 * builds, or `-PtestModels`); logs `RAN:` when it measures, and is skipped (logged `SKIPPED:`)
 * without it, and where the allocator reports no native heap
 * (GrapheneOS's hardened_malloc, plan §3.8 caveat 2).
 */
@RunWith(AndroidJUnit4::class)
class VoiceEngineReleaseInstrumentedTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val appContext = instrumentation.targetContext
    private val testContext = instrumentation.context
    private val pack: String = InstrumentationRegistry.getArguments().getString("voicePack") ?: DEFAULT_PACK

    @Test
    fun closingTheEngineReturnsItsNativeMemoryEveryCycle() {
        val assets = testContext.assets
        val names = runCatching { assets.list("voicepack")?.toList() }.getOrNull().orEmpty()
        assumeLogged(TAG, "voice pack asset $pack absent", pack in names && "sample.wav" in names)

        val root = File(appContext.cacheDir, "voice-release/voicepacks")
        val scratch = File(appContext.cacheDir, "voice-release/scratch").apply { mkdirs() }
        try {
            val manager = VoicePackManager(root, scratch, Int.MAX_VALUE)
            val result = assets.open("voicepack/$pack").use { manager.import(it) }
            assertTrue("import: $result", result is VoicePackManager.ImportResult.Success)
            val installed = manager.activePack("en")!!
            val factory = (SpeechEngineRegistry.DEFAULT.resolve(installed.manifest) as SpeechEngineRegistry.Resolution.Supported).factory
            val pcm = assets.open("voicepack/sample.wav").use { readWav(it.readBytes()) }

            val baseline = nativeLiveMib()
            assumeLogged(TAG, "native heap not reported by this allocator", baseline > 0)
            logRan(TAG, "VoiceEngineReleaseInstrumentedTest#closingTheEngineReturnsItsNativeMemoryEveryCycle $pack")
            val afterClose = ArrayList<Long>()
            for (cycle in 1..CYCLES) {
                var loaded = 0L
                factory.load(installed.dir, SpeechEngineOptions()).use { engine ->
                    val session = engine.newSession()
                    var off = 0
                    while (off < pcm.size) {
                        val n = minOf(CHUNK, pcm.size - off)
                        session.accept(pcm.copyOfRange(off, off + n))
                        off += n
                    }
                    val final = session.finish()
                    session.close()
                    assertTrue("cycle $cycle transcribed nothing", final.text.isNotBlank())
                    loaded = nativeLiveMib()
                }
                val closed = nativeLiveMib()
                afterClose += closed
                Log.i(TAG, "VOICE_RELEASE $pack cycle=$cycle baseline=${baseline}MiB loaded=${loaded}MiB afterClose=${closed}MiB")
                assertTrue(
                    "cycle $cycle: native live ${closed} MiB after close, baseline $baseline MiB (loaded: $loaded MiB)",
                    closed - baseline <= CLOSE_SLACK_MIB,
                )
            }
            val growth = afterClose.last() - afterClose[1]
            assertTrue("native live grew $growth MiB from cycle 2 to $CYCLES: $afterClose", growth <= GROWTH_SLACK_MIB)
        } finally {
            File(appContext.cacheDir, "voice-release").deleteRecursively()
        }
    }

    /** Native heap still allocated, in MiB, after two GC passes (finalizers run in between). */
    private fun nativeLiveMib(): Long {
        repeat(2) {
            Runtime.getRuntime().gc()
            System.runFinalization()
        }
        return Debug.getNativeHeapAllocatedSize() shr 20
    }

    private companion object {
        const val TAG = "VoiceRelease"
        const val DEFAULT_PACK = "voicepack-moonshine-v2-tiny-en.zip"
        const val CYCLES = 5

        /** Plan E3: "within 10 MiB of the pre-load baseline". */
        const val CLOSE_SLACK_MIB = 10L

        /** Allocator noise between cycles; one leaked tiny engine would be ~130 MiB. */
        const val GROWTH_SLACK_MIB = 4L

        /** Feed size of the keyboard's microphone reads (as `VoiceInputInstrumentedTest`). */
        const val CHUNK = 5_120
    }
}
