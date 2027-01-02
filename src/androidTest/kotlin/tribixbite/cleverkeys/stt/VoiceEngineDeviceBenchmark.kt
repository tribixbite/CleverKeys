package tribixbite.cleverkeys.stt

import android.os.Debug
import android.os.Process
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tribixbite.cleverkeys.assumeLogged
import tribixbite.cleverkeys.stt.VoiceTestAudio.norm
import tribixbite.cleverkeys.stt.VoiceTestAudio.readWav
import tribixbite.cleverkeys.stt.VoiceTestAudio.wordErrors
import java.io.File

/**
 * On-device timing of a voice pack (research `docs/research/2026-10-28-stt-engine-deep-dive.md`
 * §6.7): every 1 s streaming pass of the real engine, as the keyboard runs it, on the phone's
 * own ORT. Opt-in, so it never slows an ordinary instrumented run:
 *
 * ```
 * adb shell am instrument -w -e class tribixbite.cleverkeys.stt.VoiceEngineDeviceBenchmark \
 *     -e voiceBench 1 -e voicePack voicepack-moonshine-v2-small-en.zip -e voiceBenchHints arena=off,ep=cpu \
 *     tribixbite.cleverkeys.debug.test/tribixbite.cleverkeys.CleverKeysTestRunner
 * ```
 * One pack and one engine setting per invocation: each runs in a fresh process, so the peak RSS
 * (`VmHWM`) belongs to that setting alone. `-e voiceBenchRounds N` repeats the clip set on one
 * engine (a long dictation; RSS per round must plateau) and `-e voiceBenchReloads K` then loads,
 * uses and closes the engine K times (the keyboard's idle release; RSS after close must not climb);
 * `-e voiceBenchSettleS S` then waits S seconds and logs RSS once more.
 *
 * Two opt-in comparisons for an engine that produces live text by decoding the open segment
 * again (`stt/transducer/`), both engine-neutral:
 * - `-e voiceBenchOneShot 1`: every clip is also decoded in ONE pass (the whole clip in one
 *   `accept`, then `finish`), outside the timed part. `VOICE_BENCH_ONESHOT` gives the word
 *   errors of both texts, in how many clips they differ, and the punctuation marks and
 *   capitalised words in each: what committing words early costs.
 * - `-e voiceBenchSegmented 1`: all clips as one dictation through [SegmentedRecognizer] in
 *   100 ms chunks, as the keyboard runs it (`-e voiceBenchGapMs N` puts N ms of silence
 *   between clips; 0 joins them). `VOICE_BENCH_SEGMENTED` gives the segments by end reason,
 *   the word errors of the committed text, its marks, and the cost of the interim passes and
 *   of the accepts that closed a segment; `VOICE_BENCH_SEGMENT` one line a segment,
 *   and `VOICE_BENCH_FIELD` the text a field would hold after the keyboard's planner (no
 *   sentence end at a forced cut). The mark
 *   counts are totals: a forced cut can add a capital or a full stop as well as lose one, so
 *   read the segment lines before calling a difference a loss. The gap is digital silence,
 *   which a microphone never gives: it drops the segmenter's noise floor for the next 3 s, so
 *   a run with a gap is not the same as real pauses. `cpuPerAudioS` there includes the gaps.
 *
 * Assets (androidTest APK only with `-PtestModels`, git-ignored, under
 * `src/androidTestModels/assets/`): `voicepack/<pack>.zip` and `voicepack/bench/<id>.wav`
 * + `<id>.txt` (16 kHz mono PCM16 LibriSpeech clips and their transcripts).
 *
 * Each clip is fed in 1 s chunks (one pass each, as audio arrives in the keyboard) and then
 * finished. Logged: `VOICE_BENCH` lines with load time, per-pass median / p90 / max, passes over
 * 1 s (the keyboard's cadence), the final pass, word errors and RSS.
 */
@RunWith(AndroidJUnit4::class)
class VoiceEngineDeviceBenchmark {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val appContext = instrumentation.targetContext
    private val testContext = instrumentation.context
    private val args = InstrumentationRegistry.getArguments()

    @Test
    fun timeEveryStreamingPassOnDevice() {
        assumeLogged(TAG, "opt-in: -e voiceBench 1", args.getString("voiceBench") == "1")
        val pack = args.getString("voicePack") ?: "voicepack-moonshine-v2-tiny-en.zip"
        // "arena=off,ep=xnnpack" → engine hints; the keyboard itself passes none. Each engine
        // documents its own (the transducer engine: threads=one, arena=off, search=options,
        // spin=off, plan=reuse, opt=none|basic|extended) and ignores the rest without a word: check the settings in the VOICE_BENCH line, not the hints.
        val hints = args.getString("voiceBenchHints").orEmpty().split(',').filter { '=' in it }
            .associate { it.substringBefore('=').trim() to it.substringAfter('=').trim() }
        val rounds = args.getString("voiceBenchRounds")?.toIntOrNull() ?: 1
        val reloads = args.getString("voiceBenchReloads")?.toIntOrNull() ?: 0
        val settleSeconds = args.getString("voiceBenchSettleS")?.toIntOrNull() ?: 0
        val oneShot = args.getString("voiceBenchOneShot") == "1"
        val segmented = args.getString("voiceBenchSegmented") == "1"
        val gapMillis = (args.getString("voiceBenchGapMs")?.toIntOrNull() ?: 0).coerceIn(0, 10_000)
        val assets = testContext.assets
        assumeLogged(TAG, "voice pack asset $pack absent", pack in assets.list("voicepack").orEmpty())
        val names = assets.list("voicepack/bench").orEmpty().filter { it.endsWith(".wav") }.sorted()
        assumeLogged(TAG, "no bench clips", names.isNotEmpty())
        val clips = joinClips(names.map(::readClip), args.getString("voiceBenchJoinS")?.toIntOrNull() ?: 0)

        val root = File(appContext.cacheDir, "voice-bench/voicepacks")
        val scratch = File(appContext.cacheDir, "voice-bench/scratch").apply { mkdirs() }
        try {
            val manager = VoicePackManager(root, scratch, Int.MAX_VALUE)
            val result = assets.open("voicepack/$pack").use { manager.import(it) }
            assertTrue("import: $result", result is VoicePackManager.ImportResult.Success)
            val installed = manager.activePack("en")!!
            val factory = (SpeechEngineRegistry.DEFAULT.resolve(installed.manifest) as SpeechEngineRegistry.Resolution.Supported).factory
            val rssBefore = statusKb("VmRSS")
            val options = SpeechEngineOptions(engineHints = hints)
            // The keyboard keeps one engine for a whole dictation (one session per segment) and
            // releases it when idle; rounds model a long dictation, reloads the idle release.
            factory.load(installed.dir, options).use { engine ->
                val report = engine.memoryReport()
                var first: RoundStats? = null
                for (round in 1..rounds) {
                    val s = runRound(engine, pack, clips, logClips = round == 1)
                    if (first == null) first = s
                    Log.i(
                        TAG,
                        "VOICE_BENCH_ROUND $pack hints=$hints round=$round/$rounds median=${s.median}ms p90=${s.p90}ms " +
                            "over1s=${s.over} errors=${s.errors}/${s.words} cpuPerAudioS=${"%.3f".format(s.cpuPerAudioSecond)} " +
                            "rss=${statusKb("VmRSS") / 1024}MB peak=${statusKb("VmHWM") / 1024}MB",
                    )
                }
                val s = first!!
                Log.i(
                    TAG,
                    "VOICE_BENCH $pack hints=$hints | ${report.detail} | load=${report.loadMillis}ms clips=${clips.size} audio=${"%.1f".format(s.audioSeconds)}s " +
                        "passes=${s.passes} median=${s.median}ms p90=${s.p90}ms max=${s.max}ms over1s=${s.over} " +
                        "finalMedian=${s.finalMedian}ms errors=${s.errors}/${s.words} cpuPerAudioS=${"%.3f".format(s.cpuPerAudioSecond)} " +
                        "rssBeforeLoad=${rssBefore / 1024}MB rssAfter=${statusKb("VmRSS") / 1024}MB peak=${statusKb("VmHWM") / 1024}MB",
                )
                // An engine may add where its passes' time went to its report once it has run.
                Log.i(TAG, "VOICE_BENCH_ENGINE $pack after the rounds | ${engine.memoryReport().detail}")
                if (oneShot) logOneShot(engine, pack, clips)
                if (segmented) logSegmented(engine, pack, clips, gapMillis)
                assertTrue("WER ${s.errors}/${s.words}", s.errors.toDouble() / s.words < 0.2)
            }
            logReload(pack, hints, 0)
            // Load, run one clip, close: RSS after each close must come back to the same level.
            for (cycle in 1..reloads) {
                factory.load(installed.dir, options).use { engine -> runRound(engine, pack, clips.take(1), logClips = false) }
                logReload(pack, hints, cycle)
            }
            // RSS after close includes memory the native allocator freed but has not yet returned
            // to the kernel; after a pause it shows what a released engine really leaves behind.
            if (settleSeconds > 0) {
                Runtime.getRuntime().gc()
                Thread.sleep(settleSeconds * 1000L)
                logReload(pack, hints, -1)
            }
        } finally {
            File(appContext.cacheDir, "voice-bench").deleteRecursively()
        }
    }

    /** cycle -1 = after the settle pause. nativeLive = bytes the native heap still has allocated. */
    private fun logReload(pack: String, hints: Map<String, String>, cycle: Int) = Log.i(
        TAG,
        "VOICE_BENCH_RELOAD $pack hints=$hints cycle=${if (cycle < 0) "settled" else cycle} " +
            "rssAfterClose=${statusKb("VmRSS") / 1024}MB nativeLive=${Debug.getNativeHeapAllocatedSize() shr 20}MB",
    )

    private class RoundStats(
        val passes: Int, val median: Long, val p90: Long, val max: Long, val over: Int,
        val finalMedian: Long, val errors: Int, val words: Int, val audioSeconds: Double, val cpuPerAudioSecond: Double,
    )

    /**
     * Every clip once, fed in 1 s chunks (one pass each, as audio arrives in the keyboard), then
     * finished. CPU time is the whole process's (all ORT/XNNPACK threads) per second of audio:
     * wall-clock speed alone hides thread-pool busy-waiting, which costs battery.
     */
    /** One utterance fed to one engine session. */
    private class Clip(val id: String, val pcm: FloatArray, val reference: String)

    private fun readClip(name: String): Clip {
        val assets = testContext.assets
        val pcm = assets.open("voicepack/bench/$name").use { readWav(it.readBytes()) }
        val reference = assets.open("voicepack/bench/${name.removeSuffix(".wav")}.txt").use { it.readBytes().toString(Charsets.UTF_8).trim() }
        return Clip(name.removeSuffix(".wav"), pcm, reference)
    }

    /**
     * `-e voiceBenchJoinS N`: consecutive clips joined into utterances of at most N seconds, so one
     * session sees a segment as long as the keyboard's cap (an arena sized by the longest input
     * shows its worst case only there). 0 keeps every clip on its own.
     */
    private fun joinClips(clips: List<Clip>, maxSeconds: Int): List<Clip> {
        if (maxSeconds <= 0) return clips
        val maxSamples = maxSeconds * 16_000
        val out = ArrayList<Clip>()
        var group = ArrayList<Clip>()
        fun flush() {
            if (group.isEmpty()) return
            val pcm = FloatArray(group.sumOf { it.pcm.size })
            var off = 0
            for (c in group) { c.pcm.copyInto(pcm, off); off += c.pcm.size }
            out += Clip(group.joinToString("+") { it.id }, pcm, group.joinToString(" ") { it.reference })
            group = ArrayList()
        }
        for (c in clips) {
            if (group.isNotEmpty() && group.sumOf { it.pcm.size } + c.pcm.size > maxSamples) flush()
            group += c
        }
        flush()
        return out
    }

    private fun runRound(engine: SpeechEngine, pack: String, clips: List<Clip>, logClips: Boolean): RoundStats {
        val passes = ArrayList<Long>()
        val finals = ArrayList<Long>()
        var errors = 0
        var words = 0
        var audioSeconds = 0.0
        var cpuMillis = 0L
        for (clip in clips) {
            val pcm = clip.pcm
            val reference = clip.reference
            val cpu0 = Process.getElapsedCpuTime()
            val session = engine.newSession()
            var off = 0
            while (off < pcm.size) {
                val n = minOf(CHUNK, pcm.size - off)
                val t0 = System.nanoTime()
                val partial = session.accept(pcm.copyOfRange(off, off + n))
                // Only an accept that returns a hypothesis ran a pass (the SpeechSession
                // contract): a short tail only buffers and finish() decodes it (timed below),
                // and an engine that paces its passes by their cost skips some full seconds.
                if (partial != null) passes += (System.nanoTime() - t0) / 1_000_000
                off += n
            }
            val t0 = System.nanoTime()
            val final = session.finish()
            finals += (System.nanoTime() - t0) / 1_000_000
            session.close()
            cpuMillis += Process.getElapsedCpuTime() - cpu0
            val e = wordErrors(reference, final.text)
            errors += e
            words += norm(reference).size
            audioSeconds += pcm.size / 16_000.0
            if (logClips) Log.i(TAG, "VOICE_BENCH_CLIP $pack ${clip.id} ${"%.1f".format(pcm.size / 16_000.0)}s errors=$e/${norm(reference).size} | ${final.text}")
        }
        val sorted = passes.sorted()
        fun pct(p: Double) = sorted[((sorted.size - 1) * p).toInt()]
        return RoundStats(
            passes = passes.size, median = pct(0.5), p90 = pct(0.9), max = sorted.last(), over = passes.count { it > 1_000 },
            finalMedian = finals.sorted()[finals.size / 2], errors = errors, words = words, audioSeconds = audioSeconds,
            cpuPerAudioSecond = cpuMillis / 1000.0 / audioSeconds,
        )
    }

    /** Punctuation marks and capitalised words in [text]: what a model's inline marks produced. */
    private class Marks(text: String) {
        val punctuation = text.count { it in ".,?!" }
        val capitalised = text.split(Regex("\\s+")).count { w -> w.firstOrNull { it.isLetterOrDigit() }?.isUpperCase() == true }
    }

    /**
     * Each clip twice on fresh sessions: in 1 s chunks (live, words committed as passes agree)
     * and in one pass. An engine whose committed words never change can lose a word ending or a
     * mark that only a later pass would have written; the difference between the two texts is
     * that loss. Not timed.
     */
    private fun logOneShot(engine: SpeechEngine, pack: String, clips: List<Clip>) {
        var liveErrors = 0
        var oneErrors = 0
        var words = 0
        var differ = 0
        var livePunct = 0
        var liveCaps = 0
        var onePunct = 0
        var oneCaps = 0
        for (clip in clips) {
            val live = engine.newSession().use { session ->
                var off = 0
                while (off < clip.pcm.size) {
                    val n = minOf(CHUNK, clip.pcm.size - off)
                    session.accept(clip.pcm.copyOfRange(off, off + n))
                    off += n
                }
                session.finish().text
            }
            val one = engine.newSession().use { session ->
                session.accept(clip.pcm)
                session.finish().text
            }
            liveErrors += wordErrors(clip.reference, live)
            oneErrors += wordErrors(clip.reference, one)
            words += norm(clip.reference).size
            Marks(live).let { livePunct += it.punctuation; liveCaps += it.capitalised }
            Marks(one).let { onePunct += it.punctuation; oneCaps += it.capitalised }
            if (live != one) {
                differ++
                Log.i(TAG, "VOICE_BENCH_ONESHOT_DIFF $pack ${clip.id} live | $live")
                Log.i(TAG, "VOICE_BENCH_ONESHOT_DIFF $pack ${clip.id} one  | $one")
            }
        }
        Log.i(
            TAG,
            "VOICE_BENCH_ONESHOT $pack clips=${clips.size} words=$words liveErrors=$liveErrors oneShotErrors=$oneErrors " +
                "textDiffers=$differ livePunctuation=$livePunct oneShotPunctuation=$onePunct " +
                "liveCapitalised=$liveCaps oneShotCapitalised=$oneCaps",
        )
    }

    /**
     * All [clips] as one listening period through [SegmentedRecognizer], fed in 100 ms chunks:
     * the segmenter cuts at pauses and at the engine's `maxSegmentSeconds`, each segment gets a
     * new session, and the committed text is the segments' finals joined. Audio is fed as fast
     * as the engine takes it, so an `accept` that includes a pass is timed alone; passes fall
     * where they would in real time because the engine counts audio, not the clock.
     */
    private fun logSegmented(engine: SpeechEngine, pack: String, clips: List<Clip>, gapMillis: Int) {
        val gap = gapMillis * 16
        val pcm = FloatArray(clips.sumOf { it.pcm.size } + gap * (clips.size - 1))
        var at = 0
        for ((i, c) in clips.withIndex()) {
            c.pcm.copyInto(pcm, at)
            at += c.pcm.size + if (i < clips.size - 1) gap else 0
        }
        val reference = clips.joinToString(" ") { it.reference }
        val interim = ArrayList<Long>()
        val closing = ArrayList<Long>()
        val finals = ArrayList<String>()
        val reasons = HashMap<SegmentEndReason, Int>()
        // The text an ordinary field would hold: the keyboard's planner, with its rule that a
        // cut at the length limit while the speaker goes on is not a sentence end
        // (`withoutClosingSentenceMark`). The planner sees only the segments' finals here, with
        // an empty field before and no automatic space; on the keyboard a last word that a
        // partial already committed keeps its mark, so this text shows the rule's full effect.
        val planner = VoiceTextPlanner(VoiceFieldKind.TEXT, "")
        val field = StringBuilder()
        var midSpeechCuts = 0
        fun write(ops: List<VoiceTextOp>) = ops.forEach { if (it is VoiceTextOp.Commit) field.append(it.text) }
        var accepts = 0
        var index = 0
        fun segmentDone(text: String, reason: SegmentEndReason, samples: Int) {
            finals += text
            reasons[reason] = (reasons[reason] ?: 0) + 1
            Log.i(TAG, "VOICE_BENCH_SEGMENT $pack ${index++} $reason ${"%.1f".format(samples / 16_000.0)}s | $text")
        }
        val cpu0 = Process.getElapsedCpuTime()
        SegmentedRecognizer(engine).use { recognizer ->
            var off = 0
            while (off < pcm.size) {
                val n = minOf(SEGMENTED_CHUNK, pcm.size - off)
                val t0 = System.nanoTime()
                val updates = recognizer.accept(pcm.copyOfRange(off, off + n))
                val millis = (System.nanoTime() - t0) / 1_000_000
                accepts++
                // No update: the audio was only buffered. An accept that ended a segment ran
                // that segment's final pass (and, after a forced cut, may also hold the next
                // segment's first pass), so it is timed apart from the interim passes.
                when {
                    updates.any { it is SegmentedRecognizer.Update.SegmentFinal } -> closing += millis
                    updates.isNotEmpty() -> interim += millis
                }
                for (u in updates) {
                    if (u is SegmentedRecognizer.Update.SegmentFinal) {
                        segmentDone(u.hypothesis.text, u.reason, u.samples)
                        if (u.midSpeech) midSpeechCuts++
                        write(planner.onSegmentEnd(if (u.midSpeech) u.hypothesis.withoutClosingSentenceMark() else u.hypothesis))
                    }
                }
                off += n
            }
            // The segmenter can report an open segment that no session ever received audio for,
            // so whether finish() closed one is read from the count of finished segments.
            val before = recognizer.segmentsFinished
            val t0 = System.nanoTime()
            val last = recognizer.finish()
            if (recognizer.segmentsFinished > before) {
                closing += (System.nanoTime() - t0) / 1_000_000
                segmentDone(last.text, SegmentEndReason.FLUSH, recognizer.lastSegmentSamples)
            }
            write(planner.onHypothesis(last))
        }
        val cpuMillis = Process.getElapsedCpuTime() - cpu0
        val text = finals.filter { it.isNotBlank() }.joinToString(" ")
        val marks = Marks(text)
        fun pct(list: List<Long>, p: Double) = list.sorted().let { if (it.isEmpty()) -1 else it[((it.size - 1) * p).toInt()] }
        val audioSeconds = pcm.size / 16_000.0
        Log.i(
            TAG,
            "VOICE_BENCH_SEGMENTED $pack gapMs=$gapMillis audio=${"%.1f".format(audioSeconds)}s segments=${finals.size} " +
                "byReason=${reasons.toSortedMap()} errors=${wordErrors(reference, text)}/${norm(reference).size} " +
                "punctuation=${marks.punctuation} capitalised=${marks.capitalised} accepts=$accepts " +
                "interimPasses=${interim.size} interimMedian=${pct(interim, 0.5)}ms interimP90=${pct(interim, 0.9)}ms interimMax=${pct(interim, 1.0)}ms " +
                "closingMedian=${pct(closing, 0.5)}ms closingMax=${pct(closing, 1.0)}ms " +
                "cpuPerAudioS=${"%.3f".format(cpuMillis / 1000.0 / audioSeconds)}",
        )
        val fieldMarks = Marks(field.toString())
        Log.i(
            TAG,
            "VOICE_BENCH_FIELD $pack gapMs=$gapMillis midSpeechCuts=$midSpeechCuts errors=${wordErrors(reference, field.toString())}/${norm(reference).size} " +
                "punctuation=${fieldMarks.punctuation} capitalised=${fieldMarks.capitalised}",
        )
        // Logcat cuts a line near 4,000 characters.
        field.chunked(3_000).forEachIndexed { i, part -> Log.i(TAG, "VOICE_BENCH_FIELD_TEXT $pack $i | $part") }
        Log.i(TAG, "VOICE_BENCH_ENGINE $pack after the dictation | ${engine.memoryReport().detail}")
    }

    private companion object {
        const val TAG = "VoiceBench"

        /** 100 ms of 16 kHz audio: the size of chunk the dictation run feeds the recogniser. */
        const val SEGMENTED_CHUNK = 1_600

        /** One second of 16 kHz audio: one engine pass, the keyboard's cadence. */
        const val CHUNK = 16_000

        /** A `/proc/self/status` field in kB (VmRSS, VmHWM), or -1. */
        fun statusKb(field: String): Long =
            File("/proc/self/status").readLines().firstOrNull { it.startsWith("$field:") }
                ?.substringAfter(':')?.trim()?.substringBefore(' ')?.toLongOrNull() ?: -1
    }
}
