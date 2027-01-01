package tribixbite.cleverkeys.stt.transducer

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test
import tribixbite.cleverkeys.stt.SpeechEngineException
import tribixbite.cleverkeys.stt.SpeechEngineOptions
import tribixbite.cleverkeys.stt.SpeechEngineRegistry
import tribixbite.cleverkeys.stt.SpeechHypothesis
import tribixbite.cleverkeys.stt.VoicePackManager
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * [OfflineTransducerEngine] on the app's ONNX Runtime natives (pure JVM).
 *
 * The tests that need no model run everywhere. The rest run when a pack directory exists
 * locally and are skipped (Assume) otherwise, as the other engine test does; model weights are
 * never committed. The directory, `-PtransducerPack=<dir>` or
 * `~/.cache/cleverkeys-test/transducer-pack/`, holds `encoder.onnx`, `decoder.onnx`,
 * `joiner.onnx`, `tokens.txt` and `transducer.json` (for Peel Listen 1 at 46 MB:
 * `{"contextSize": 3, "vocabSize": 500, "inlineMarks": true, "minSeconds": 1.0}`).
 * The published pack, `-PtransducerPackZip=<zip>` or
 * `build/voicepacks/voicepack-peel-listen-1-en.zip` (`scripts/build_voice_pack.py --variant
 * peel-listen-1`), goes through the app's importer in its own test.
 * Audio: the LibriSpeech clips in `-PvoiceSamples=<dir>` or
 * `~/.cache/cleverkeys-test/voice-samples/` when present, else the tracked
 * `src/androidTestModels/assets/voicepack/sample.wav` (CC BY 4.0).
 */
class OfflineTransducerEngineTest {

    private val pack = File(
        System.getProperty("transducerPack") ?: "${System.getProperty("user.home")}/.cache/cleverkeys-test/transducer-pack"
    )
    private val publishedPack = File(
        System.getProperty("transducerPackZip") ?: "build/voicepacks/voicepack-peel-listen-1-en.zip"
    )
    private val samples = File(
        System.getProperty("voiceSamples") ?: "${System.getProperty("user.home")}/.cache/cleverkeys-test/voice-samples"
    )
    private val tracked = File("src/androidTestModels/assets/voicepack/sample.wav")

    private fun clips(): List<Pair<File, String>> {
        val local = samples.listFiles().orEmpty().filter { it.extension == "wav" }.sortedBy { it.name }
            .mapNotNull { wav -> File(wav.path.removeSuffix(".wav") + ".txt").takeIf { it.isFile }?.let { wav to it.readText().trim() } }
        return local.ifEmpty { listOf(tracked to File(tracked.path.removeSuffix(".wav") + ".txt").readText().trim()) }
    }

    /** Clips one session can hold: the pack tests feed a clip as one segment, as no caller would a long one. */
    private fun fits(wav: File, maxSegmentSeconds: Int): Boolean = readWav(wav).size <= maxSegmentSeconds * 2 * 16_000

    /** 16 kHz mono PCM16 WAV → float samples; the `data` chunk is found, not assumed at 44. */
    private fun readWav(file: File): FloatArray {
        val bytes = file.readBytes()
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var pos = 12
        while (pos + 8 <= bytes.size) {
            val id = String(bytes, pos, 4, Charsets.US_ASCII)
            val size = buf.getInt(pos + 4)
            if (id == "data") {
                val n = minOf(size, bytes.size - pos - 8) / 2
                return FloatArray(n) { buf.getShort(pos + 8 + 2 * it) / 32768f }
            }
            pos += 8 + size + (size and 1)
        }
        error("no data chunk in $file")
    }

    private fun norm(text: String): List<String> =
        text.lowercase().replace(Regex("[^a-z0-9' ]"), " ").split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun wordErrors(reference: String, hypothesis: String): Int {
        val r = norm(reference)
        val h = norm(hypothesis)
        var prev = IntArray(h.size + 1) { it }
        for (i in 1..r.size) {
            val cur = IntArray(h.size + 1)
            cur[0] = i
            for (j in 1..h.size) cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (r[i - 1] == h[j - 1]) 0 else 1)
            prev = cur
        }
        return prev[h.size]
    }

    @Test
    fun theDefaultSettingsNeedNoPack() {
        val shipped = OfflineTransducerEngine.OrtSettings.of(SpeechEngineOptions())
        // Two threads with the arena on is what was measured on a phone (research note 14.6);
        // a change of the app-wide thread default must be a decision for this engine too.
        assertWithMessage("keyboard default").that(shipped).isEqualTo(OfflineTransducerEngine.OrtSettings(threads = 2, arena = true))
        assertThat(OfflineTransducerEngine.OrtSettings.of(SpeechEngineOptions(threads = 3)))
            .isEqualTo(OfflineTransducerEngine.OrtSettings(threads = 3, arena = true))
        // A caller's thread count is bounded; the hints give the first default back.
        assertThat(OfflineTransducerEngine.OrtSettings.of(SpeechEngineOptions(threads = 64)).threads).isEqualTo(8)
        // Zero would tell ONNX Runtime to use every core.
        assertThat(OfflineTransducerEngine.OrtSettings.of(SpeechEngineOptions(threads = 0)).threads).isEqualTo(1)
        assertThat(OfflineTransducerEngine.OrtSettings.of(SpeechEngineOptions(threads = -3)).threads).isEqualTo(1)
        // Each hint alone, and the values of the first default's hints, which now mean nothing.
        fun hinted(key: String, value: String) = OfflineTransducerEngine.OrtSettings.of(SpeechEngineOptions(threads = 3, engineHints = mapOf(key to value)))
        assertThat(hinted(OfflineTransducerEngine.HINT_THREADS, "one")).isEqualTo(OfflineTransducerEngine.OrtSettings(threads = 1, arena = true))
        assertThat(hinted(OfflineTransducerEngine.HINT_ARENA, "off")).isEqualTo(OfflineTransducerEngine.OrtSettings(threads = 3, arena = false))
        assertThat(hinted(OfflineTransducerEngine.HINT_THREADS, "options")).isEqualTo(OfflineTransducerEngine.OrtSettings(threads = 3, arena = true))
        assertThat(hinted(OfflineTransducerEngine.HINT_ARENA, "on")).isEqualTo(OfflineTransducerEngine.OrtSettings(threads = 3, arena = true))
        // The two measurement hints; without them the search has one thread and spinning is on.
        assertThat(shipped.searchThreads).isEqualTo(1)
        assertThat(shipped.spin).isTrue()
        assertThat(hinted(OfflineTransducerEngine.HINT_SEARCH_THREADS, "options"))
            .isEqualTo(OfflineTransducerEngine.OrtSettings(threads = 3, arena = true, searchThreads = 3, spin = true))
        assertThat(hinted(OfflineTransducerEngine.HINT_SEARCH_THREADS, "one").searchThreads).isEqualTo(1)
        // "The encoder's count" follows the thread hint.
        assertThat(
            OfflineTransducerEngine.OrtSettings.of(
                SpeechEngineOptions(
                    threads = 3,
                    engineHints = mapOf(OfflineTransducerEngine.HINT_THREADS to "one", OfflineTransducerEngine.HINT_SEARCH_THREADS to "options"),
                )
            )
        ).isEqualTo(OfflineTransducerEngine.OrtSettings(threads = 1, arena = true, searchThreads = 1, spin = true))
        assertThat(hinted(OfflineTransducerEngine.HINT_SPIN, "off"))
            .isEqualTo(OfflineTransducerEngine.OrtSettings(threads = 3, arena = true, searchThreads = 1, spin = false))
        val hinted = OfflineTransducerEngine.OrtSettings.of(
            SpeechEngineOptions(
                threads = 3,
                engineHints = mapOf(OfflineTransducerEngine.HINT_THREADS to "one", OfflineTransducerEngine.HINT_ARENA to "off"),
            )
        )
        assertThat(hinted).isEqualTo(OfflineTransducerEngine.OrtSettings(threads = 1, arena = false))
    }

    @Test
    fun theNextPassWaitsForTwiceWhatTheLastOneCost() {
        // Fast passes: the one-second floor.
        assertThat(OfflineTransducerEngine.samplesBeforeNextPass(0)).isEqualTo(16_000)
        assertThat(OfflineTransducerEngine.samplesBeforeNextPass(500)).isEqualTo(16_000)
        // A 1.2 s pass: 2.4 s of new audio before the next.
        assertThat(OfflineTransducerEngine.samplesBeforeNextPass(1_200)).isEqualTo(38_400)
        // Capped at 4 s of audio however slow one pass was; a nonsense duration is the floor.
        assertThat(OfflineTransducerEngine.samplesBeforeNextPass(60_000)).isEqualTo(64_000)
        assertThat(OfflineTransducerEngine.samplesBeforeNextPass(-5)).isEqualTo(16_000)
    }

    @Test
    fun aDirectoryThatIsNotAPackIsRefusedBeforeAnyGraphLoads() {
        val dir = kotlin.io.path.createTempDirectory("ck-transducer").toFile()
        try {
            val missing = assertThrows(SpeechEngineException::class.java) {
                OfflineTransducerEngine.Factory.load(dir, SpeechEngineOptions())
            }
            assertThat(missing.message).contains("missing")
            for (name in OfflineTransducerEngine.REQUIRED_FILES) File(dir, name).writeText("x")
            val config = assertThrows(SpeechEngineException::class.java) {
                OfflineTransducerEngine.Factory.load(dir, SpeechEngineOptions())
            }
            assertThat(config.message).contains(OfflineTransducerEngine.CONFIG_FILE)
            // A token table of another size than the config declares.
            File(dir, OfflineTransducerEngine.CONFIG_FILE).writeText("""{"contextSize": 3, "vocabSize": 500}""")
            File(dir, OfflineTransducerEngine.TOKENS_FILE).writeText("<blk> 0\na 1\n")
            val tokens = assertThrows(SpeechEngineException::class.java) {
                OfflineTransducerEngine.Factory.load(dir, SpeechEngineOptions())
            }
            assertThat(tokens.message).contains("2 tokens")
            // Nested past any parser's stack or depth limit: a refusal, never a crash.
            File(dir, OfflineTransducerEngine.CONFIG_FILE).writeText("[".repeat(60_000))
            assertThrows(SpeechEngineException::class.java) { OfflineTransducerEngine.Factory.load(dir, SpeechEngineOptions()) }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun streamsSpeechAsLiveTextAndAFinalTranscript() {
        assumeTrue("no transducer pack in $pack", OfflineTransducerEngine.REQUIRED_FILES.all { File(pack, it).isFile })
        OfflineTransducerEngine.Factory.load(pack, SpeechEngineOptions()).use { engine ->
            println("transducer engine: ${engine.memoryReport()}")
            assertThat(engine.sampleRate).isEqualTo(16_000)
            var errors = 0
            var words = 0
            val whole = File(pack, "expected.tsv").takeIf { it.isFile }?.readLines().orEmpty()
                .filter { '\t' in it }.associate { it.substringBefore('\t') to it.substringAfter('\t') }
            var liveDiffers = 0
            for ((wav, reference) in clips().filter { fits(it.first, engine.maxSegmentSeconds) }) {
                val pcm = readWav(wav)
                val seconds = pcm.size / 16_000.0
                val t0 = System.nanoTime()
                val session = engine.newSession() as OfflineTransducerEngine.Session
                val partials = ArrayList<SpeechHypothesis>()
                // 320 ms pieces, like AudioRecord reads: exercises the engine's own 1 s pacing.
                var off = 0
                while (off < pcm.size) {
                    val n = minOf(5_120, pcm.size - off)
                    session.accept(pcm.copyOfRange(off, off + n))?.let { partials += it }
                    off += n
                }
                val final = session.finish()
                val ms = (System.nanoTime() - t0) / 1_000_000
                val e = wordErrors(reference, final.text)
                errors += e
                words += norm(reference).size
                println("${wav.name} ${seconds}s ${ms}ms passes=${session.passes} errors=$e/${norm(reference).size} | ${final.text}")
                // Scoring ignores case and punctuation, so say when live text differs from the
                // one-pass text in them too (a mark that arrived after its word was committed).
                whole[wav.nameWithoutExtension]?.let { if (it != final.text) { liveDiffers++; println("  one pass: $it") } }
                assertThat(final.isFinal).isTrue()
                assertThat(final.stableWordCount).isEqualTo(final.words.size)
                // At most a pass per whole second of audio received, and one for the remainder.
                assertThat(partials.size).isAtMost(seconds.toInt())
                assertThat(session.passes).isAtLeast(1)
                assertThat(session.passes).isAtMost(seconds.toInt() + 1)
                // Later passes take the settled feature frames from the pass before (this
                // session's own count), and the engine says where its time went.
                if (session.passes > 1) {
                    assertThat(session.reusedFrames).isGreaterThan(0)
                    assertThat(engine.memoryReport().detail).containsMatch("[1-9][0-9]* of [0-9]+ frames reused")
                }
                if (seconds > 2.5) assertWithMessage("a clip over 2.5 s yields partials").that(partials).isNotEmpty()
                // Committed words never change: each partial's stable words are a prefix of the final.
                for (p in partials) {
                    assertThat(p.isFinal).isFalse()
                    assertThat(final.words.take(p.stableWordCount)).isEqualTo(p.stableWords)
                }
                // finish() again changes nothing; audio after it is ignored.
                assertThat(session.finish().text).isEqualTo(final.text)
                assertThat(session.accept(FloatArray(16_000))).isNull()
                session.close()
            }
            println("transducer engine: $errors errors in $words words; live text differs from one pass in $liveDiffers clips")
            // Peel Listen 1 made 0–2 errors a clip on these in the desk runs; a wrong feature,
            // token or search port gives garbage, far past this bound.
            assertWithMessage("word errors over $words words").that(errors * 10).isAtMost(words)
        }
    }

    /**
     * The port against the reference runtime: with the whole clip handed over in one call there
     * is one pass and no live-text commitment, so the text must be what sherpa-onnx's greedy
     * search prints for the same graphs. The expectations are an optional `expected.tsv` in the
     * pack directory (`clip id TAB text`, made with `scripts/research/stt/sherpa_cli_bench.py
     * --method greedy_search`); clips without a line are only printed.
     */
    @Test
    fun aWholeClipInOneCallGivesTheReferenceRuntimesText() {
        assumeTrue("no transducer pack in $pack", OfflineTransducerEngine.REQUIRED_FILES.all { File(pack, it).isFile })
        val expectations = File(pack, "expected.tsv")
        assumeTrue("no $expectations", expectations.isFile)
        val expected = expectations.readLines().filter { '\t' in it }.associate { it.substringBefore('\t') to it.substringAfter('\t') }
        val audio = (clips().map { it.first } + tracked).distinct()
        var compared = 0
        OfflineTransducerEngine.Factory.load(pack, SpeechEngineOptions()).use { engine ->
            for (wav in audio.filter { fits(it, engine.maxSegmentSeconds) }) {
                val pcm = readWav(wav)
                val session = engine.newSession() as OfflineTransducerEngine.Session
                val partial = session.accept(pcm)
                val final = session.finish()
                session.close()
                assertThat(session.passes).isEqualTo(1)
                // Under a second the one pass is finish()'s, not accept()'s.
                if (pcm.size >= OfflineTransducerEngine.PASS_SAMPLES) assertThat(partial).isNotNull()
                println("whole ${wav.name} | ${final.text}")
                val want = expected[wav.nameWithoutExtension] ?: continue
                assertWithMessage(wav.name).that(final.text).isEqualTo(want)
                compared++
            }
        }
        assertWithMessage("clips with an expectation").that(compared).isGreaterThan(0)
    }

    /**
     * The pack `scripts/build_voice_pack.py --variant peel-listen-1` writes, taken the way a
     * user's copy is: through the importer (manifest, hashes, caps), found by language, resolved
     * to this engine by the registry and loaded from the installed directory.
     */
    @Test
    fun thePublishedPackImportsResolvesToThisEngineAndTranscribes() {
        assumeTrue("voice pack not built ($publishedPack)", publishedPack.isFile)
        val scratch = kotlin.io.path.createTempDirectory("ck-transducer-pack").toFile()
        try {
            val manager = VoicePackManager(File(scratch, "voicepacks"), File(scratch, "cache").apply { mkdirs() }, Int.MAX_VALUE)
            val imported = publishedPack.inputStream().use { manager.import(it) }
            assertWithMessage("import: $imported").that(imported).isInstanceOf(VoicePackManager.ImportResult.Success::class.java)
            val installed = manager.activePack("en")!!
            assertThat(installed.manifest.engineId).isEqualTo(OfflineTransducerEngine.ENGINE_ID)
            // activePack falls back to the only pack whatever its language, so say it is English.
            assertThat(installed.manifest.languages).containsExactly("en")
            // What a redistribution under the Apache License owes: the licence text and a
            // statement of what was changed, both readable from the installed pack.
            assertThat(installed.manifest.license).isEqualTo("Apache-2.0")
            assertThat(manager.readLicense(installed.manifest.id)).contains("Apache License")
            val notice = manager.readNotice(installed.manifest.id)
            assertThat(notice).contains("encoder.int8.onnx  ->  encoder.onnx")
            assertThat(notice).contains("${OfflineTransducerEngine.CONFIG_FILE} is not an upstream file")
            val resolution = SpeechEngineRegistry.DEFAULT.resolve(installed.manifest)
            assertWithMessage("resolution: $resolution").that(resolution).isInstanceOf(SpeechEngineRegistry.Resolution.Supported::class.java)
            (resolution as SpeechEngineRegistry.Resolution.Supported).factory.load(installed.dir, SpeechEngineOptions()).use { engine ->
                val reference = File(tracked.path.removeSuffix(".wav") + ".txt").readText().trim()
                val final = engine.newSession().use { session ->
                    session.accept(readWav(tracked))
                    session.finish()
                }
                println("published pack ${installed.manifest.id}: ${final.text}")
                assertWithMessage(final.text).that(wordErrors(reference, final.text) * 10).isAtMost(norm(reference).size)
                // The pack's transducer.json says the model writes marks: a capital and a comma.
                assertThat(final.text).startsWith("She taught her daughter,")
            }
        } finally {
            scratch.deleteRecursively()
        }
    }

    @Test
    fun shortSilentCancelledAndOverlongSessionsBehave() {
        assumeTrue("no transducer pack in $pack", OfflineTransducerEngine.REQUIRED_FILES.all { File(pack, it).isFile })
        val engine = OfflineTransducerEngine.Factory.load(pack, SpeechEngineOptions())
        try {
            // No audio at all.
            engine.newSession().use { s ->
                val h = s.finish()
                assertThat(h.isFinal).isTrue()
                assertThat(h.text).isEmpty()
            }
            // 0.3 s of silence: padded to the model's minimum, and nothing is recognised.
            engine.newSession().use { s ->
                assertThat(s.accept(FloatArray(4_800))).isNull()
                assertThat(s.finish().text).isEmpty()
            }
            // Cancelled: no more results.
            engine.newSession().use { s ->
                s.cancel()
                assertThat(s.isCancelled).isTrue()
                assertThat(s.accept(FloatArray(32_000))).isNull()
                assertThat(s.finish()).isEqualTo(SpeechHypothesis("", 0, isFinal = true))
            }
            // Far past the declared segment length: refused, not buffered without bound.
            engine.newSession().use { s ->
                val limit = (engine.maxSegmentSeconds + 30) * 16_000
                assertThrows(SpeechEngineException::class.java) { s.accept(FloatArray(limit + 1)) }
            }
            val open = engine.newSession()
            engine.close()
            // After close: empty results, no crash, and close is repeatable.
            assertThat(open.accept(FloatArray(32_000))).isNull()
            assertThat(open.finish()).isEqualTo(SpeechHypothesis("", 0, isFinal = true))
        } finally {
            engine.close()
        }
    }
}
