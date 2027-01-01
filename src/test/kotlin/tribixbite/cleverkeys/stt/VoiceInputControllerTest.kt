package tribixbite.cleverkeys.stt

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import com.google.common.truth.Truth.assertThat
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
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.R
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.sin

/**
 * [VoiceInputController]: the voice key → permission gate → model load → microphone →
 * recognition → editor loop (docs/specs/voice-input.md), driven end to end with a fake host,
 * a fake engine and a scripted microphone.
 *
 * Threads as in production, made observable: the controller's main-thread Handler queues its
 * posts and the test thread runs them (it is "the main thread"), the worker Handler runs model
 * loads at once, and each listening period's capture thread is the controller's own real thread
 * reading the scripted source.
 *
 * Mock tier: the controller builds `Handler(Looper.getMainLooper())` and a `HandlerThread` in
 * field initialisers, whose android.jar stub constructors throw "Stub!" and which MockK cannot
 * intercept; it is allocated with Objenesis and its fields set (the ImeTeardownExecutorShutdownTest
 * idiom). A renamed field fails loudly in [setField].
 */
class VoiceInputControllerTest {

    private val rate = 16_000

    // ── Fakes ───────────────────────────────────────────────────────────────────────────

    /** The field as the planner's operations leave it (commitText / setComposingText on a caret at the end). */
    private class Field {
        var committed = ""
        var composing = ""
        val text get() = committed + composing
        fun apply(ops: List<VoiceTextOp>) {
            for (op in ops) when (op) {
                is VoiceTextOp.Commit -> { committed += op.text; composing = "" }
                is VoiceTextOp.SetComposing -> composing = op.text
                VoiceTextOp.ClearComposing -> composing = ""
                VoiceTextOp.FinishComposing -> { committed += composing; composing = "" }
            }
        }
    }

    private inner class FakeHost : VoiceHost {
        override val context: Context = mockk<Context>(relaxed = true).also {
            every { it.getString(any()) } answers { str(firstArg()) }
        }
        override val prefs: SharedPreferences = mockk(relaxed = true)
        var kind = VoiceFieldKind.TEXT
        var before: String? = ""
        var fieldAlive = true
        val field = Field()
        val messages = ArrayList<String>()
        val announcements = ArrayList<String>()
        var listening = false
        var loadingShown = false
        var pendingShown = ""
        var editedExternally = 0
        var micRequests = 0
        var voiceSettingsOpened = 0
        var appSettingsOpened = 0
        val appliedKinds = ArrayList<VoiceFieldKind>()
        val ops = ArrayList<VoiceTextOp>()

        /** The field a write reaches now ([VoiceHost.fieldToken]). */
        var token: Any? = "field 1"

        override fun fieldKind() = kind
        override fun fieldToken(kind: VoiceFieldKind) = token
        override fun textBefore(kind: VoiceFieldKind) = before?.plus(field.committed)
        override fun trailingSpace() = false
        override fun apply(kind: VoiceFieldKind, ops: List<VoiceTextOp>): Boolean {
            if (!fieldAlive) return false
            appliedKinds += kind
            this.ops += ops
            field.apply(ops)
            return true
        }
        override fun showListening(loading: Boolean, pendingText: String, onStop: () -> Unit, onCancel: () -> Unit) {
            listening = true
            if (loading) loadingShown = true
            pendingShown = pendingText
        }
        override fun hideListening() { listening = false }
        override fun message(text: String) { messages += text }
        override fun announce(text: String) { announcements += text }
        override fun requestMicPermission() { micRequests++ }
        override fun openVoiceSettings() { voiceSettingsOpened++ }
        override fun openAppSystemSettings() { appSettingsOpened++ }
        override fun language() = "en"
        override fun onFieldEditedExternally() { editedExternally++ }
    }

    /** Partials say "hello world" with one stable word; a segment's final is all of it. */
    private inner class FakeEngine(val failAccept: Boolean = false, val acceptError: Error? = null) : SpeechEngine {
        override val sampleRate = 16_000
        var closed = false
        var sessions = 0
        override fun newSession(): SpeechSession {
            sessions++
            openSessions.opened()
            return object : SpeechSession {
                @Volatile private var cancelled = false
                override val isCancelled get() = cancelled
                override fun accept(pcm: FloatArray): SpeechHypothesis {
                    if (failAccept) throw SpeechEngineException("inference failed")
                    acceptError?.let { throw it }
                    onAccept()
                    return SpeechHypothesis("hello world", 1, isFinal = false)
                }
                override fun finish() = SpeechHypothesis(finalText, finalText.split(" ").size, isFinal = true)
                override fun cancel() { cancelled = true }
                private val open = AtomicBoolean(true)
                override fun close() { if (open.getAndSet(false)) openSessions.closed() }
            }
        }
        override fun memoryReport() = SpeechMemoryReport(0, 0, "fake")
        override fun close() { closed = true }
    }

    private inner class FakeFactory : SpeechEngineFactory {
        override val engineId = "fake-engine"
        override val versions = 1..2
        val loaded = ArrayList<FakeEngine>()
        var failLoad = false
        var failAccept = false
        var loadError: Error? = null
        var acceptError: Error? = null
        override fun load(packDir: File, options: SpeechEngineOptions): SpeechEngine {
            if (failLoad) throw SpeechEngineException("model file unreadable")
            loadError?.let { throw it }
            return FakeEngine(failAccept, acceptError).also { loaded += it }
        }
    }

    /**
     * A scripted microphone: the [script] chunks, then (when [live]) 10 ms of silence per read,
     * paced like a real recorder, until closed; then 0. [startFailure] makes start() refuse,
     * [errorAfterScript] ends with a device error (-1) instead.
     */
    private inner open class ScriptedMic(
        private val script: List<FloatArray>,
        private val live: Boolean,
        private val startFailure: Exception? = null,
        private val errorAfterScript: Boolean = false,
    ) : PcmSource {
        @Volatile var started = false
        @Volatile var closed = false
        private var next = 0
        override fun start() {
            startFailure?.let { throw it }
            started = true
            openMics.opened()
        }
        override fun read(buffer: FloatArray): Int {
            if (next < script.size) {
                val chunk = script[next++]
                System.arraycopy(chunk, 0, buffer, 0, chunk.size)
                return chunk.size
            }
            if (errorAfterScript) return -1
            if (!live || closed) return 0
            Thread.sleep(2)
            buffer.fill(0f, 0, 160)
            return 160
        }
        private val counted = AtomicBoolean(false)
        override fun close() {
            closed = true
            if (started && !counted.getAndSet(true)) openMics.closed()
        }
    }

    /** A recorder whose read never returns until it is closed (a call took the microphone, a Bluetooth stall). */
    private inner class StalledMic : ScriptedMic(emptyList(), live = true) {
        private val released = CountDownLatch(1)
        override fun read(buffer: FloatArray): Int {
            released.await()
            return 0
        }
        override fun close() {
            super.close()
            released.countDown()
        }
    }

    /** How many of something are open now, and the most there ever were. */
    private class Gauge {
        private var now = 0
        var max = 0
            private set
        @Synchronized fun opened() { now++; max = maxOf(max, now) }
        @Synchronized fun closed() { now-- }
    }

    private val openMics = Gauge()
    private val openSessions = Gauge()

    /** Runs inside every recognition pass, on the capture thread. */
    @Volatile private var onAccept: () -> Unit = {}

    /** What a segment's final says. */
    @Volatile private var finalText = "hello world"

    // ── Harness ─────────────────────────────────────────────────────────────────────────

    private val mainQueue = LinkedBlockingQueue<Runnable>()
    private val delayed = ArrayList<Pair<Runnable, Long>>()
    private lateinit var host: FakeHost
    private lateinit var factory: FakeFactory
    private lateinit var packs: VoicePackManager
    private val packListeners = ArrayList<() -> Unit>()
    private val mics = ArrayList<ScriptedMic>()
    private var nextMic: () -> ScriptedMic = { ScriptedMic(speechChunks(1.0), live = true) }
    private var facts = MicPermissionGate.Facts(voiceEnabled = true, packInstalled = true, permissionGranted = true, permissionBlocked = false)
    private lateinit var workerThread: HandlerThread
    private lateinit var controller: VoiceInputController

    private fun str(id: Int): String = when (id) {
        R.string.voice_msg_disabled -> "voice off"
        R.string.voice_msg_need_pack -> "need pack"
        R.string.voice_msg_blocked -> "mic blocked"
        R.string.voice_msg_password -> "password"
        R.string.voice_msg_tap_again -> "tap again"
        R.string.voice_msg_pack_unreadable -> "pack unreadable"
        R.string.voice_msg_engine_error -> "engine error"
        R.string.voice_msg_mic_unavailable -> "mic unavailable"
        R.string.voice_msg_permission -> "permission"
        R.string.voice_announce_listening -> "listening"
        R.string.voice_announce_stopped -> "stopped"
        R.string.voice_announce_cancelled -> "cancelled"
        else -> "string#$id"
    }

    @Before
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0
        // android.os.SystemClock is the test-classpath shadow (src/test/kotlin/android/os): the
        // stub's uptimeMillis() is native, which MockK cannot intercept.
        SystemClock.uptime = 100_000L
        mockkObject(VoicePacks)
        every { VoicePacks.facts(any(), any(), any()) } answers { facts.copy(fieldRefused = thirdArg()) }

        host = FakeHost()
        factory = FakeFactory()
        val manifest = VoicePackManifest(
            id = "en-fake", name = "English (fake)", version = 1, engineId = "fake-engine", engineVersion = 1,
            languages = listOf("en"), sampleRate = rate, minAppVersionCode = 0, files = emptyList(),
            license = null, attribution = null, source = null,
        )
        packs = mockk()
        every { packs.activePack(any()) } returns VoicePackManager.InstalledPack(manifest, File("/packs/en-fake"))
        every { packs.addChangeListener(any()) } answers { packListeners += firstArg<() -> Unit>() }
        every { packs.removeChangeListener(any()) } answers { packListeners -= firstArg<() -> Unit>() }

        val main = mockk<Handler>(relaxed = true)
        every { main.post(any()) } answers { mainQueue.add(firstArg()) }
        every { main.postDelayed(any(), any()) } answers {
            synchronized(delayed) { delayed += firstArg<Runnable>() to secondArg<Long>() }
            true
        }
        every { main.removeCallbacks(any<Runnable>()) } answers {
            synchronized(delayed) { delayed.removeAll { it.first === firstArg<Runnable>() } }
        }
        val worker = mockk<Handler>(relaxed = true)
        every { worker.post(any()) } answers { firstArg<Runnable>().run(); true }
        workerThread = mockk(relaxed = true)

        controller = ObjenesisStd().newInstance(VoiceInputController::class.java)
        controller.setField("host", host)
        controller.setField("registry", SpeechEngineRegistry(listOf(factory)))
        controller.setField("packs", { packs })
        controller.setField("capture", { _: Int -> nextMic().also { synchronized(mics) { mics += it } } })
        controller.setField("main", main)
        controller.setField("worker", worker)
        controller.setField("workerThread", workerThread)
        controller.setField("machine", VoiceSessionMachine())
        controller.setField("kind", VoiceFieldKind.TEXT)
        // The production runnable posts releaseEngine() to the worker; the same through reflection.
        val release = VoiceInputController::class.java.getDeclaredMethod("releaseEngine").apply { isAccessible = true }
        controller.setField("releaseIdleEngine", Runnable { worker.post { release.invoke(controller) } })
    }

    @After
    fun tearDown() {
        // Never leave a capture thread reading: cancel and let it end.
        runCatching { controller.cancel() }
        joinCaptureThreads()
        SystemClock.uptime = 0L
        unmockkAll()
    }

    private fun Any.setField(name: String, value: Any?) {
        val f = javaClass.getDeclaredField(name)
        f.isAccessible = true
        f.set(this, value)
    }

    private fun speechChunks(seconds: Double, piece: Int = 5_120): List<FloatArray> {
        val n = (seconds * rate).toInt()
        val pcm = FloatArray(n) { i ->
            val gate = if (i % (rate / 4) >= rate / 4 - 960) 0.01f else 1f
            gate * 0.14f * sin(2 * PI * 220 * i / rate).toFloat()
        }
        return (0 until n step piece).map { pcm.copyOfRange(it, minOf(n, it + piece)) }
    }

    private fun silenceChunks(seconds: Double, piece: Int = 5_120): List<FloatArray> =
        List(((seconds * rate) / piece).toInt()) { FloatArray(piece) }

    /** Run main-thread posts until [done] holds (or fail after [timeoutMs]). */
    private fun runMainUntil(timeoutMs: Long = 10_000, what: String, done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!done()) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) throw AssertionError("timed out waiting for: $what (state ${controller.state})")
            mainQueue.poll(minOf(left, 50), TimeUnit.MILLISECONDS)?.run()
        }
    }

    /** Run everything already queued on the main thread. */
    private fun drainMain() {
        while (true) (mainQueue.poll() ?: return).run()
    }

    private fun joinCaptureThreads() {
        Thread.getAllStackTraces().keys.filter { it.name == "voice-capture" }.forEach { it.join(5_000) }
    }

    /** Press the key, let the model load, and wait for the first words to reach the field. */
    private fun startListeningAndHearSpeech() {
        controller.onKeyPressed()
        runMainUntil(what = "words in the field") { host.field.text.isNotEmpty() }
        assertThat(controller.state).isEqualTo(VoiceState.LISTENING)
    }

    // ── The gate: what a key press does before anything listens ─────────────────────────

    /** Voice off: the first press explains in the bar, a second press soon after opens Settings. */
    @Test
    fun voiceOffExplainsFirstAndASecondPressOpensVoiceSettings() {
        facts = facts.copy(voiceEnabled = false)
        controller.onKeyPressed()
        assertThat(host.messages).containsExactly("voice off tap again")
        assertThat(host.announcements).containsExactly("voice off tap again")
        assertThat(host.voiceSettingsOpened).isEqualTo(0)

        SystemClock.uptime += 3_999
        controller.onKeyPressed()
        assertThat(host.voiceSettingsOpened).isEqualTo(1)
        assertThat(host.messages).hasSize(1)
        assertThat(controller.state).isEqualTo(VoiceState.IDLE)
        assertThat(host.listening).isFalse()
    }

    /** A second press after the message has gone explains again instead of opening a screen. */
    @Test
    fun aLatePressExplainsAgainRatherThanOpeningAScreen() {
        facts = facts.copy(packInstalled = false)
        controller.onKeyPressed()
        SystemClock.uptime += 4_000
        controller.onKeyPressed()
        assertThat(host.voiceSettingsOpened).isEqualTo(0)
        assertThat(host.messages).containsExactly("need pack tap again", "need pack tap again")
        // ...and a third press within the window now opens it.
        SystemClock.uptime += 100
        controller.onKeyPressed()
        assertThat(host.voiceSettingsOpened).isEqualTo(1)
    }

    /** "Don't ask again": the second press opens the app's system settings page, not Voice settings. */
    @Test
    fun aBlockedMicrophoneSendsTheSecondPressToTheSystemSettingsPage() {
        facts = facts.copy(permissionGranted = false, permissionBlocked = true)
        controller.onKeyPressed()
        assertThat(host.messages.single()).isEqualTo("mic blocked tap again")
        controller.onKeyPressed()
        assertThat(host.appSettingsOpened).isEqualTo(1)
        assertThat(host.voiceSettingsOpened).isEqualTo(0)
    }

    /** A different problem on the second press is explained, not "fixed" with the first one's screen. */
    @Test
    fun aDifferentProblemOnTheSecondPressIsExplainedNotOpened() {
        facts = facts.copy(voiceEnabled = false)
        controller.onKeyPressed()
        facts = facts.copy(voiceEnabled = true, packInstalled = false)
        controller.onKeyPressed()
        assertThat(host.voiceSettingsOpened).isEqualTo(0)
        assertThat(host.messages).containsExactly("voice off tap again", "need pack tap again").inOrder()
    }

    @Test
    fun aPasswordFieldRefusesDictation() {
        host.kind = VoiceFieldKind.PASSWORD
        controller.onKeyPressed()
        assertThat(host.messages).containsExactly("password")
        assertThat(host.listening).isFalse()
        assertThat(host.micRequests).isEqualTo(0)
        assertThat(factory.loaded).isEmpty()
    }

    @Test
    fun withoutThePermissionThePressAsksForIt() {
        facts = facts.copy(permissionGranted = false)
        controller.onKeyPressed()
        assertThat(host.micRequests).isEqualTo(1)
        assertThat(host.listening).isFalse()
        assertThat(controller.state).isEqualTo(VoiceState.IDLE)
    }

    // ── A listening period ──────────────────────────────────────────────────────────────

    /**
     * The whole loop: the indicator shows "loading" first, words arrive while listening (the
     * stable one committed, the tail composing), and the stop press commits the final text and
     * closes the microphone.
     */
    @Test
    fun aDictationWritesTheWordsAndStopCommitsTheRest() {
        startListeningAndHearSpeech()
        assertThat(host.loadingShown).isTrue()
        assertThat(host.announcements).contains("listening")
        assertThat(host.field.committed).isEqualTo("Hello")
        assertThat(host.field.composing).isEqualTo(" world")
        assertThat(host.editedExternally).isAtLeast(1)

        controller.onKeyPressed() // stop
        runMainUntil(what = "the period to end") { controller.state == VoiceState.IDLE }
        assertThat(host.field.committed).isEqualTo("Hello world")
        assertThat(host.field.composing).isEmpty()
        assertThat(host.listening).isFalse()
        assertThat(host.announcements.last()).isEqualTo("stopped")
        joinCaptureThreads()
        assertThat(mics.single().closed).isTrue()
    }

    /** ✕ while listening: the composing tail goes, committed words stay, the microphone closes. */
    @Test
    fun cancelDropsTheComposingTailAndKeepsCommittedWords() {
        startListeningAndHearSpeech()
        controller.cancel()
        assertThat(controller.state).isEqualTo(VoiceState.IDLE)
        assertThat(host.field.text).isEqualTo("Hello")
        assertThat(host.listening).isFalse()
        assertThat(host.announcements.last()).isEqualTo("cancelled")
        joinCaptureThreads()
        drainMain()
        // Nothing from the abandoned period reaches the field afterwards.
        assertThat(host.field.text).isEqualTo("Hello")
        assertThat(mics.single().closed).isTrue()
    }

    /** Another field took the input: the period ends without writing into the new field. */
    @Test
    fun aFieldChangeEndsThePeriodWithoutTouchingTheNewField() {
        startListeningAndHearSpeech()
        val writes = host.appliedKinds.size
        controller.onFieldChanged()
        joinCaptureThreads()
        drainMain()
        assertThat(controller.state).isEqualTo(VoiceState.IDLE)
        assertThat(host.appliedKinds).hasSize(writes)
        assertThat(host.listening).isFalse()
        assertThat(host.announcements.last()).isEqualTo("stopped")
    }

    /** The field went away under dictation (apply refused): listening stops by itself. */
    @Test
    fun aFieldThatIsGoneStopsListening() {
        host.fieldAlive = false
        controller.onKeyPressed()
        runMainUntil(what = "the period to end") { controller.state == VoiceState.IDLE && host.loadingShown }
        assertThat(host.listening).isFalse()
        assertThat(host.announcements.last()).isEqualTo("cancelled")
    }

    /**
     * A second press while the model is still loading abandons the start, and the load's late
     * "ready" opens no microphone.
     */
    @Test
    fun aPressWhileLoadingAbandonsTheStartAndTheLateReadyOpensNoMicrophone() {
        // Hold the load: the worker queues instead of running.
        val held = ArrayList<Runnable>()
        val worker = mockk<Handler>(relaxed = true)
        every { worker.post(any()) } answers { held += firstArg<Runnable>(); true }
        controller.setField("worker", worker)

        controller.onKeyPressed()
        assertThat(controller.state).isEqualTo(VoiceState.PREPARING)
        controller.onKeyPressed()
        assertThat(controller.state).isEqualTo(VoiceState.IDLE)
        assertThat(host.listening).isFalse()

        held.forEach { it.run() } // the model finishes loading now
        drainMain()
        assertThat(controller.state).isEqualTo(VoiceState.IDLE)
        assertThat(mics).isEmpty()
    }

    /**
     * An abandoned start's load that fails late (no pack then) must not end the start the user
     * made since: its result belongs to an old generation and is dropped.
     */
    @Test
    fun aStaleLoadFailureDoesNotKillTheNextStart() {
        val held = ArrayList<Runnable>()
        val worker = mockk<Handler>(relaxed = true)
        every { worker.post(any()) } answers { held += firstArg<Runnable>(); true }
        controller.setField("worker", worker)
        every { packs.activePack(any()) } returns null // the first load finds no pack...

        controller.onKeyPressed()
        controller.onKeyPressed() // abandoned while loading
        controller.onKeyPressed() // and started again
        assertThat(controller.state).isEqualTo(VoiceState.PREPARING)

        held[0].run() // ...and reports it only now
        drainMain()
        assertWithMessage("a stale failure ended the new start").that(controller.state).isEqualTo(VoiceState.PREPARING)
        assertThat(host.messages).isEmpty()
    }

    /**
     * The microphone source ends by itself while listening (the buffered recorder's backlog bound
     * or the device stream ending, `BufferedPcmSource`): the period must end, writing what was
     * heard, as if stop had been pressed. Otherwise the indicator stays up with no microphone
     * behind it, the final words are lost, and the next press leaves the machine stuck FINISHING.
     */
    @Test
    fun aMicrophoneThatEndsByItselfEndsThePeriodWithTheFinalText() {
        nextMic = { ScriptedMic(speechChunks(1.0), live = false) }
        controller.onKeyPressed()
        joinCaptureThreadsAfterStart()
        drainMain()
        assertWithMessage("state after the source ended").that(controller.state).isEqualTo(VoiceState.IDLE)
        assertThat(host.field.committed).isEqualTo("Hello world")
        assertThat(host.listening).isFalse()
    }

    /** After speech, ten seconds without any stops the period by itself, keeping the words. */
    @Test
    fun silenceAfterSpeechStopsThePeriodByItself() {
        nextMic = { ScriptedMic(speechChunks(1.0) + silenceChunks(11.0), live = true) }
        controller.onKeyPressed()
        runMainUntil(timeoutMs = 20_000, what = "the idle stop") { controller.state == VoiceState.IDLE && host.loadingShown }
        assertThat(host.field.committed).isEqualTo("Hello world")
        assertThat(host.announcements.last()).isEqualTo("stopped")
        joinCaptureThreads()
        assertThat(mics.single().closed).isTrue()
    }

    // ── Failures, each named in the bar ─────────────────────────────────────────────────

    private fun failureMessageFor(setup: () -> Unit): String {
        setup()
        controller.onKeyPressed()
        runMainUntil(what = "the failure") { host.messages.isNotEmpty() }
        assertThat(controller.state).isEqualTo(VoiceState.IDLE)
        assertThat(host.listening).isFalse()
        assertThat(host.announcements.last()).isEqualTo(host.messages.last())
        return host.messages.single()
    }

    @Test
    fun noPackForTheLanguageAtLoadTimeSaysSo() {
        assertThat(failureMessageFor { every { packs.activePack(any()) } returns null }).isEqualTo("need pack")
    }

    @Test
    fun aPackThatFailsToLoadIsReportedUnreadable() {
        assertThat(failureMessageFor { factory.failLoad = true }).isEqualTo("pack unreadable")
    }

    @Test
    fun aPackForAnEngineThisBuildLacksIsReportedUnreadable() {
        val other = VoicePackManifest(
            id = "en-new", name = "New", version = 1, engineId = "engine-from-the-future", engineVersion = 9,
            languages = listOf("en"), sampleRate = rate, minAppVersionCode = 0, files = emptyList(),
            license = null, attribution = null, source = null,
        )
        assertThat(failureMessageFor {
            every { packs.activePack(any()) } returns VoicePackManager.InstalledPack(other, File("/packs/en-new"))
        }).isEqualTo("pack unreadable")
        assertThat(factory.loaded).isEmpty()
    }

    @Test
    fun aBusyMicrophoneIsReported() {
        assertThat(failureMessageFor {
            nextMic = { ScriptedMic(emptyList(), live = true, startFailure = MicUnavailableException("in a call")) }
        }).isEqualTo("mic unavailable")
    }

    @Test
    fun aPermissionRevokedBeforeTheMicrophoneOpensIsReported() {
        assertThat(failureMessageFor {
            nextMic = { ScriptedMic(emptyList(), live = true, startFailure = SecurityException("revoked")) }
        }).isEqualTo("permission")
    }

    @Test
    fun aDeviceErrorMidStreamIsReportedAsMicrophoneUnavailable() {
        assertThat(failureMessageFor {
            nextMic = { ScriptedMic(speechChunks(0.3), live = false, errorAfterScript = true) }
        }).isEqualTo("mic unavailable")
    }

    @Test
    fun anInferenceFailureIsReportedAsAnEngineError() {
        assertThat(failureMessageFor { factory.failAccept = true }).isEqualTo("engine error")
    }

    // ── The model's lifetime ────────────────────────────────────────────────────────────

    /** The model loads once for back-to-back periods and is freed a minute after the last. */
    @Test
    fun theModelIsReusedAcrossPeriodsAndFreedWhenIdle() {
        startListeningAndHearSpeech()
        controller.cancel()
        joinCaptureThreads()
        drainMain()
        host.field.committed = ""
        startListeningAndHearSpeech()
        controller.cancel()
        joinCaptureThreads()
        drainMain()
        assertThat(factory.loaded).hasSize(1)

        val idle = synchronized(delayed) { delayed.single() }
        assertThat(idle.second).isEqualTo(60_000L)
        assertThat(factory.loaded.single().closed).isFalse()
        idle.first.run()
        assertThat(factory.loaded.single().closed).isTrue()

        // The next period loads it again.
        host.field.committed = ""
        startListeningAndHearSpeech()
        assertThat(factory.loaded).hasSize(2)
        // A pending idle release is cancelled when a period starts.
        assertThat(synchronized(delayed) { delayed.toList() }).isEmpty()
    }

    /**
     * Android 17 memory plan P2 (2026-12-10): a trim while no dictation runs frees the model at
     * once and cancels the minute's timer, and the next key press loads a NEW model (by behaviour:
     * the factory builds a second engine and the period hears speech with it).
     */
    @Test
    fun aTrimWhileIdleFreesTheModelAtOnceAndTheNextPressLoadsANewOne() {
        startListeningAndHearSpeech()
        controller.cancel()
        joinCaptureThreads()
        drainMain()
        assertWithMessage("the idle timer is armed").that(synchronized(delayed) { delayed.map { it.second } })
            .containsExactly(60_000L)
        val first = factory.loaded.single()
        assertWithMessage("loaded before the trim").that(first.closed).isFalse()

        assertWithMessage("released").that(controller.releaseEngineIfIdle()).isTrue()

        assertWithMessage("the model is freed now, not in a minute").that(first.closed).isTrue()
        assertWithMessage("the minute's timer is cancelled").that(synchronized(delayed) { delayed.toList() }).isEmpty()

        host.field.committed = ""
        startListeningAndHearSpeech()
        assertWithMessage("the next press loads a new model").that(factory.loaded).hasSize(2)
        assertWithMessage("and listens with it").that(factory.loaded[1].sessions).isAtLeast(1)
        assertWithMessage("the new model is open").that(factory.loaded[1].closed).isFalse()
    }

    /** A trim during a dictation leaves the model with the period, which goes on hearing speech. */
    @Test
    fun aTrimWhileListeningKeepsTheModel() {
        startListeningAndHearSpeech()
        assertWithMessage("not released mid-dictation").that(controller.releaseEngineIfIdle()).isFalse()
        assertWithMessage("model still open").that(factory.loaded.single().closed).isFalse()
        assertWithMessage("still listening").that(controller.state).isEqualTo(VoiceState.LISTENING)

        // The period's end arms the usual idle release.
        controller.cancel()
        joinCaptureThreads()
        drainMain()
        assertWithMessage("idle timer after the period").that(synchronized(delayed) { delayed.map { it.second } })
            .containsExactly(60_000L)
    }

    /** With no model ever loaded a trim is harmless and the first press still loads one. */
    @Test
    fun aTrimBeforeAnyDictationIsHarmless() {
        assertWithMessage("nothing to keep").that(controller.releaseEngineIfIdle()).isTrue()
        assertWithMessage("nothing loaded").that(factory.loaded).isEmpty()
        startListeningAndHearSpeech()
        assertWithMessage("first press loads").that(factory.loaded).hasSize(1)
    }

    /** The service going away ends the period, frees the model and quits the worker thread. */
    @Test
    fun releaseEndsThePeriodAndFreesTheModel() {
        startListeningAndHearSpeech()
        controller.release()
        assertThat(controller.state).isEqualTo(VoiceState.IDLE)
        assertThat(factory.loaded.single().closed).isTrue()
        verify(exactly = 1) { workerThread.quitSafely() }
    }

    /** Wait for the capture thread of a period whose source ends on its own. */
    private fun joinCaptureThreadsAfterStart() {
        runMainUntil(what = "the microphone to open") { synchronized(mics) { mics.isNotEmpty() } }
        joinCaptureThreads()
    }

    // ── The microphone's lifetime (audit 2026-12-24) ────────────────────────────────────

    private fun waitFor(what: String, timeoutMs: Long = 1_000, done: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!done()) {
            if (System.currentTimeMillis() > deadline) throw AssertionError("not within $timeoutMs ms: $what")
            Thread.sleep(5)
        }
    }

    /**
     * Start a period whose first recognition pass is held; returns the latch that lets it go on.
     * Later passes are not held.
     */
    private fun startWithAPassInFlight(): CountDownLatch {
        val entered = CountDownLatch(1)
        val go = CountDownLatch(1)
        onAccept = {
            entered.countDown()
            go.await(10, TimeUnit.SECONDS)
        }
        controller.onKeyPressed()
        runMainUntil(what = "a recognition pass") { entered.count == 0L }
        return go
    }

    /** A read that never returns: cancel must still close the recorder, and the capture thread must end. */
    @Test
    fun cancelClosesAStalledMicrophoneAtOnce() {
        nextMic = { StalledMic() }
        controller.onKeyPressed()
        runMainUntil(what = "the microphone to open") { synchronized(mics) { mics.any { it.started } } }
        controller.cancel()
        waitFor("the stalled recorder closed") { mics.single().closed }
        joinCaptureThreads()
        assertThat(Thread.getAllStackTraces().keys.none { it.name == "voice-capture" && it.isAlive }).isTrue()
    }

    /** The same when the service goes away: nothing else would ever close the recorder. */
    @Test
    fun releaseClosesAStalledMicrophone() {
        nextMic = { StalledMic() }
        controller.onKeyPressed()
        runMainUntil(what = "the microphone to open") { synchronized(mics) { mics.any { it.started } } }
        controller.release()
        waitFor("the stalled recorder closed") { mics.single().closed }
    }

    /** Stop closes the microphone when it is pressed, not when the pass in flight has finished. */
    @Test
    fun stopClosesTheMicrophoneWhileAPassIsStillRunning() {
        val go = startWithAPassInFlight()
        controller.onKeyPressed()
        try {
            waitFor("the recorder closed on stop") { mics.single().closed }
        } finally {
            go.countDown()
        }
        runMainUntil(what = "the period to end") { controller.state == VoiceState.IDLE }
        assertThat(host.field.committed).isEqualTo("Hello world")
    }

    /**
     * Cancel and start again while the abandoned period is still inside a pass: the second
     * microphone and session wait for the first to be gone, then hear speech.
     */
    @Test
    fun aQuickRestartNeverOverlapsTwoMicrophonesOrSessions() {
        val go = startWithAPassInFlight()
        controller.cancel()
        controller.onKeyPressed()
        runMainUntil(what = "the second period") { controller.state == VoiceState.LISTENING }
        Thread.sleep(150)
        go.countDown()
        runMainUntil(what = "words from the second period") { host.field.text.isNotEmpty() }
        assertWithMessage("microphones open at once").that(openMics.max).isEqualTo(1)
        assertWithMessage("sessions open at once").that(openSessions.max).isEqualTo(1)
        assertThat(synchronized(mics) { mics.size }).isEqualTo(2)
    }

    /** A period cancelled before its microphone opened never opens it, nor says it is listening. */
    @Test
    fun aPeriodCancelledBeforeTheMicrophoneOpensNeverOpensIt() {
        val go = startWithAPassInFlight()
        drainMain()
        controller.cancel()
        controller.onKeyPressed()
        runMainUntil(what = "the second period") { controller.state == VoiceState.LISTENING }
        Thread.sleep(150)
        controller.cancel()
        go.countDown()
        joinCaptureThreads()
        drainMain()
        assertWithMessage("the second microphone opened").that(mics[1].started).isFalse()
        assertWithMessage("announced listening with no microphone open")
            .that(host.announcements.count { it == "listening" }).isEqualTo(1)
    }

    /** Stop before the microphone opened ends the period (with nothing heard) without opening it. */
    @Test
    fun aPeriodStoppedBeforeTheMicrophoneOpensEndsWithoutOpeningIt() {
        val go = startWithAPassInFlight()
        controller.cancel()
        controller.onKeyPressed()
        runMainUntil(what = "the second period") { controller.state == VoiceState.LISTENING }
        Thread.sleep(150)
        controller.onKeyPressed()
        go.countDown()
        runMainUntil(what = "the second period to end") { controller.state == VoiceState.IDLE }
        joinCaptureThreads()
        assertWithMessage("the second microphone opened").that(mics[1].started).isFalse()
        assertThat(host.field.text).isEmpty()
        assertThat(host.listening).isFalse()
    }

    // ── Only the field the dictation started in (audit 2026-12-24) ──────────────────────

    /** The connection is another field's before anyone said so: a late result writes nothing there. */
    @Test
    fun aResultForAnotherFieldIsDroppedAndEndsThePeriod() {
        startListeningAndHearSpeech()
        val before = host.ops.size
        host.token = "field 2"
        runMainUntil(what = "the period to end") { controller.state == VoiceState.IDLE }
        joinCaptureThreads()
        drainMain()
        assertWithMessage("operations sent to the other field").that(host.ops.drop(before)).isEmpty()
        assertThat(host.listening).isFalse()
        assertThat(host.announcements.last()).isEqualTo("stopped")
    }

    /** The cross on another field: a clear there would delete that field's selection. */
    @Test
    fun cancelInAnotherFieldClearsNothingThere() {
        startListeningAndHearSpeech()
        val before = host.ops.size
        host.token = "field 2"
        controller.cancel()
        assertWithMessage("operations sent to the other field").that(host.ops.drop(before)).isEmpty()
        assertThat(controller.state).isEqualTo(VoiceState.IDLE)
    }

    /** The field changed while the model loaded: no microphone for a field nobody asked to dictate into. */
    @Test
    fun aFieldThatChangedWhileLoadingOpensNoMicrophone() {
        val held = ArrayList<Runnable>()
        val worker = mockk<Handler>(relaxed = true)
        every { worker.post(any()) } answers { held += firstArg<Runnable>(); true }
        controller.setField("worker", worker)
        controller.onKeyPressed()
        host.token = "field 2"
        held.forEach { it.run() }
        drainMain()
        assertThat(controller.state).isEqualTo(VoiceState.IDLE)
        assertThat(mics).isEmpty()
        assertThat(host.listening).isFalse()
    }

    /**
     * A key typed over the underlined words would replace them in the editor. They are kept as
     * text first, the dictation goes on after what was typed, and the cross removes nothing.
     */
    @Test
    fun aKeyTypedWhileListeningKeepsTheUnderlinedWords() {
        finalText = "hello world again"
        startListeningAndHearSpeech()
        controller.onManualEdit()
        host.field.apply(listOf(VoiceTextOp.Commit("."))) // the key: commitText replaces a composing span
        assertThat(host.field.text).isEqualTo("Hello world.")
        controller.onKeyPressed()
        runMainUntil(what = "the period to end") { controller.state == VoiceState.IDLE }
        assertThat(host.field.text).isEqualTo("Hello world. again")
    }

    /** The same while the last words are still being decoded after stop: none are lost or doubled. */
    @Test
    fun aKeyTypedRightAfterStopLosesNoWords() {
        finalText = "hello world again"
        startListeningAndHearSpeech()
        controller.onKeyPressed()
        controller.onManualEdit()
        host.field.apply(listOf(VoiceTextOp.Commit("!")))
        runMainUntil(what = "the period to end") { controller.state == VoiceState.IDLE }
        assertThat(host.field.text).isEqualTo("Hello world! again")
    }

    /**
     * The user selected text and the editor dropped the underline: the next words, or the clear
     * of a cancel, would replace the selection. The period ends with no operation at all.
     */
    @Test
    fun aSelectionMadeOverAnOpenTailEndsThePeriodWithoutAWrite() {
        startListeningAndHearSpeech()
        val before = host.ops.size
        controller.onSelectionChanged(2, 5, -1)
        assertThat(controller.state).isEqualTo(VoiceState.IDLE)
        joinCaptureThreads()
        drainMain()
        assertThat(host.ops.drop(before)).isEmpty()
        assertThat(host.announcements.last()).isEqualTo("stopped")
    }

    /** The dictation's own callbacks (a caret, or the editor still underlining the tail) end nothing. */
    @Test
    fun theDictationsOwnSelectionCallbacksDoNotEndIt() {
        startListeningAndHearSpeech()
        controller.onSelectionChanged(11, 11, 5)
        controller.onSelectionChanged(11, 11, -1)
        controller.onSelectionChanged(11, 14, 5)
        assertThat(controller.state).isEqualTo(VoiceState.LISTENING)
    }

    /** Opening the clipboard, emoji or GIF search ends a dictation into the app, keeping its words. */
    @Test
    fun anInlineFieldTakingTypingOverEndsAnAppDictationKeepingItsWords() {
        startListeningAndHearSpeech()
        controller.onInlineFieldsChanged() // a pane closed or opened with typing still in the app
        assertThat(controller.state).isEqualTo(VoiceState.LISTENING)
        host.kind = VoiceFieldKind.INLINE
        controller.onInlineFieldsChanged()
        assertThat(controller.state).isEqualTo(VoiceState.IDLE)
        assertThat(host.field.committed).isEqualTo("Hello world")
        assertThat(host.field.composing).isEmpty()
    }

    /** A dictation into one inline field ends when another takes over, and not while it stays. */
    @Test
    fun anInlineDictationEndsWhenItsFieldGoes() {
        host.kind = VoiceFieldKind.INLINE
        startListeningAndHearSpeech()
        controller.onInlineFieldsChanged()
        assertThat(controller.state).isEqualTo(VoiceState.LISTENING)
        host.token = "clipboard edit"
        val before = host.ops.size
        controller.onInlineFieldsChanged()
        assertThat(controller.state).isEqualTo(VoiceState.IDLE)
        assertThat(host.ops.drop(before)).isEmpty()
    }

    // ── A pack replaced or removed under a loaded model (audit 2026-12-24, M-25) ────────

    private fun installed(sha: String) = VoicePackManager.InstalledPack(
        VoicePackManifest(
            id = "en-fake", name = "English (fake)", version = 1, engineId = "fake-engine", engineVersion = 1,
            languages = listOf("en"), sampleRate = rate, minAppVersionCode = 0,
            files = listOf(VoicePackFile("encoder.ort", sha, 10)), license = null, attribution = null, source = null,
        ),
        File("/packs/en-fake"),
    )

    /** One dictation, started and cancelled. */
    private fun dictateOnce() {
        host.field.committed = ""
        startListeningAndHearSpeech()
        controller.cancel()
        joinCaptureThreads()
        drainMain()
    }

    /** A new build of the same pack lands in the same directory: the old model must not go on. */
    @Test
    fun aPackReplacedInPlaceIsLoadedAgain() {
        every { packs.activePack(any()) } returns installed("a".repeat(64))
        dictateOnce()
        dictateOnce()
        assertWithMessage("the same pack is loaded once").that(factory.loaded).hasSize(1)

        every { packs.activePack(any()) } returns installed("b".repeat(64))
        dictateOnce()
        assertThat(factory.loaded).hasSize(2)
        assertWithMessage("the old model is freed").that(factory.loaded[0].closed).isTrue()
    }

    /** The pack is gone: the press says so and frees its model. */
    @Test
    fun aRemovedPacksModelIsFreedByThePressThatFindsNone() {
        dictateOnce()
        every { packs.activePack(any()) } returns null
        controller.onKeyPressed()
        runMainUntil(what = "the failure") { host.messages.isNotEmpty() }
        assertThat(host.messages.single()).isEqualTo("need pack")
        assertThat(factory.loaded.single().closed).isTrue()
    }

    // ── Out of memory (M-23) ────────────────────────────────────────────────────────────

    /** An OutOfMemoryError is no Exception: it killed the keyboard instead of ending the load. */
    @Test
    fun runningOutOfMemoryWhileLoadingIsAFailedLoad() {
        assertThat(failureMessageFor { factory.loadError = OutOfMemoryError("test") }).isEqualTo("pack unreadable")
    }

    @Test
    fun runningOutOfMemoryInAPassIsAnEngineErrorAndFreesTheModel() {
        assertThat(failureMessageFor { factory.acceptError = OutOfMemoryError("test") }).isEqualTo("engine error")
        joinCaptureThreads()
        drainMain()
        assertThat(factory.loaded.single().closed).isTrue()
    }

    /** `finish()` counts the segment it closes; the log added one more. */
    @Test
    fun theLogCountsEachSegmentOnce() {
        nextMic = { ScriptedMic(speechChunks(1.0), live = false) }
        controller.onKeyPressed()
        joinCaptureThreadsAfterStart()
        drainMain()
        verify(exactly = 1) { Log.i(any(), match<String> { it.startsWith("Voice period: 1 segment(s)") }) }
    }

    /** Settings removes or replaces the pack while its model waits for the next press. */
    @Test
    fun aModelWhosePackIsGoneIsFreedWhenThePacksChange() {
        val pack = installed("a".repeat(64))
        every { packs.activePack(any()) } returns pack
        dictateOnce()

        every { packs.installedPacks() } returns listOf(pack)
        packListeners.single().invoke() // another pack was imported
        drainMain()
        assertThat(factory.loaded.single().closed).isFalse()

        every { packs.installedPacks() } returns emptyList()
        packListeners.single().invoke()
        drainMain()
        assertThat(factory.loaded.single().closed).isTrue()

        controller.release()
        assertWithMessage("the manager outlives the controller").that(packListeners).isEmpty()
    }

    /**
     * The user picks another installed pack in Settings (both stay installed): the waiting model
     * of the pack used before is freed at once, and the next dictation loads the chosen pack.
     */
    @Test
    fun choosingAnotherPackFreesTheWaitingModelAndTheNextDictationLoadsTheChosenOne() {
        val first = installed("a".repeat(64))
        val chosen = VoicePackManager.InstalledPack(first.manifest.copy(id = "en-other"), File("/packs/en-other"))
        every { packs.activePack(any()) } returns first
        every { packs.installedPacks() } returns listOf(first, chosen)
        dictateOnce()
        assertThat(factory.loaded.single().closed).isFalse()

        every { packs.activePack(any()) } returns chosen
        packListeners.single().invoke() // VoicePackManager.choose
        drainMain()
        assertWithMessage("the model of the pack used before is freed now").that(factory.loaded.single().closed).isTrue()
        verify { packs.activePack("en") }

        dictateOnce()
        assertWithMessage("the chosen pack's model is loaded").that(factory.loaded).hasSize(2)
        assertThat(factory.loaded[1].closed).isFalse()
    }

    /** Without the listener's call (a choice restored some other way) the next press still switches. */
    @Test
    fun aChoiceChangedBehindTheControllerIsFollowedByTheNextDictation() {
        val first = installed("a".repeat(64))
        val chosen = VoicePackManager.InstalledPack(first.manifest.copy(id = "en-other"), File("/packs/en-other"))
        every { packs.activePack(any()) } returns first
        dictateOnce()
        every { packs.activePack(any()) } returns chosen
        dictateOnce()
        assertThat(factory.loaded).hasSize(2)
        assertWithMessage("the old model is freed").that(factory.loaded[0].closed).isTrue()
    }

    /** A dictation under way keeps the model it started with. */
    @Test
    fun aPackChangeDoesNotTouchARunningDictation() {
        startListeningAndHearSpeech()
        every { packs.installedPacks() } returns emptyList()
        packListeners.single().invoke()
        drainMain()
        assertThat(factory.loaded.single().closed).isFalse()
    }
}
