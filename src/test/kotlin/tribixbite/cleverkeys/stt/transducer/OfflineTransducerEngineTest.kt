package tribixbite.cleverkeys.stt.transducer

import ai.onnxruntime.OrtSession.SessionOptions.ExecutionMode
import ai.onnxruntime.OrtSession.SessionOptions.OptLevel
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.json.JSONObject
import org.junit.Assert.assertThrows
import org.junit.Assume.assumeTrue
import org.junit.Test
import tribixbite.cleverkeys.stt.SpeechEngine
import tribixbite.cleverkeys.stt.SpeechEngineException
import tribixbite.cleverkeys.stt.SpeechEngineFactory
import tribixbite.cleverkeys.stt.SpeechEngineOptions
import tribixbite.cleverkeys.stt.SpeechEngineRegistry
import tribixbite.cleverkeys.stt.SegmentedRecognizer
import tribixbite.cleverkeys.stt.SpeechHypothesis
import tribixbite.cleverkeys.stt.SpeechUnits
import tribixbite.cleverkeys.stt.VoicePackImportFailure
import tribixbite.cleverkeys.stt.VoiceFieldKind
import tribixbite.cleverkeys.stt.VoicePackManager
import tribixbite.cleverkeys.stt.VoiceTextOp
import tribixbite.cleverkeys.stt.VoiceTextPlanner
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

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
 * The TinyASR packs, `build/voicepacks/voicepack-tinyasr-<language>.zip` (`--variant
 * tinyasr-<language>`), likewise, each with its export's own test clip from the builder's download
 * cache (`~/.cache/cleverkeys-voice/sherpa-tiny-asr-<language>-<revision>/test_wavs/`), where
 * `--fetch-export <language>` puts it.
 * Audio for the rest: the LibriSpeech clips in `-PvoiceSamples=<dir>` or
 * `~/.cache/cleverkeys-test/voice-samples/` when present, else the tracked
 * `src/androidTestModels/assets/voicepack/sample.wav` (CC BY 4.0).
 *
 * TODO: nothing here covers a recurrent decoder (the German and French exports) where the packs are
 * absent, so on CI: that needs a small synthetic ONNX fixture with a `state` input.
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
        text.lowercase().replace(Regex("[^\\p{L}\\p{N}' ]"), " ").split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun wordErrors(reference: String, hypothesis: String): Int = edits(norm(reference), norm(hypothesis))

    /** Insertions, deletions and replacements that turn [r] into [h] (Levenshtein). */
    private fun edits(r: List<String>, h: List<String>): Int {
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
    fun thePlanAndOptimisationHintsChangeOnlyTheirOwnSetting() {
        fun hinted(key: String, value: String) =
            OfflineTransducerEngine.OrtSettings.of(SpeechEngineOptions(engineHints = mapOf(key to value)))
        val shipped = OfflineTransducerEngine.OrtSettings.of(SpeechEngineOptions())
        assertThat(shipped.planReuse).isFalse()
        assertThat(shipped.encoderOptimization).isNull()
        assertThat(hinted(OfflineTransducerEngine.HINT_PLAN, "reuse")).isEqualTo(shipped.copy(planReuse = true))
        val levels = mapOf("none" to OptLevel.NO_OPT, "basic" to OptLevel.BASIC_OPT, "extended" to OptLevel.EXTENDED_OPT)
        for ((value, level) in levels) {
            val settings = hinted(OfflineTransducerEngine.HINT_OPTIMIZATION, value)
            assertWithMessage(value).that(settings.encoderOptimization?.level).isEqualTo(level)
            assertWithMessage(value).that(settings.copy(encoderOptimization = null)).isEqualTo(shipped)
        }
        // A value no hint has is the default, as for the other hints.
        for (value in listOf("", "all", "parallel", "NONE")) {
            assertWithMessage("plan=$value").that(hinted(OfflineTransducerEngine.HINT_PLAN, value)).isEqualTo(shipped)
            assertWithMessage("opt=$value").that(hinted(OfflineTransducerEngine.HINT_OPTIMIZATION, value)).isEqualTo(shipped)
        }
    }

    /** What the three sessions are created with, for the default and for each hint. */
    @Test
    fun onlyTheEncoderSessionIsParallelAndOnlyWithoutPlanReuse() {
        fun settings(vararg hints: Pair<String, String>) =
            OfflineTransducerEngine.OrtSettings.of(SpeechEngineOptions(engineHints = mapOf(*hints)))
        val encoder = OfflineTransducerEngine.SessionSettings(
            executionMode = ExecutionMode.PARALLEL,
            intraOpThreads = 2,
            interOpThreads = 2, // with one, ONNX Runtime goes back to sequential mode
            arena = true,
            optimization = null,
            configEntries = mapOf("session.inter_op.allow_spinning" to "0"),
        )
        val search = OfflineTransducerEngine.SessionSettings(
            executionMode = ExecutionMode.SEQUENTIAL,
            intraOpThreads = 1,
            interOpThreads = 1,
            arena = true,
            optimization = null,
            configEntries = emptyMap(),
        )
        val noIntraOpSpin = mapOf("session.intra_op.allow_spinning" to "0")
        val cases = listOf(
            settings() to (encoder to search),
            settings(OfflineTransducerEngine.HINT_PLAN to "reuse") to
                (encoder.copy(executionMode = ExecutionMode.SEQUENTIAL, interOpThreads = 1, configEntries = emptyMap()) to search),
            settings(OfflineTransducerEngine.HINT_THREADS to "one") to (encoder.copy(intraOpThreads = 1) to search),
            settings(OfflineTransducerEngine.HINT_SEARCH_THREADS to "options") to (encoder to search.copy(intraOpThreads = 2)),
            settings(OfflineTransducerEngine.HINT_ARENA to "off") to (encoder.copy(arena = false) to search.copy(arena = false)),
            settings(OfflineTransducerEngine.HINT_SPIN to "off") to
                (encoder.copy(configEntries = encoder.configEntries + noIntraOpSpin) to search.copy(configEntries = noIntraOpSpin)),
            settings(OfflineTransducerEngine.HINT_OPTIMIZATION to "none") to (encoder.copy(optimization = OptLevel.NO_OPT) to search),
            settings(OfflineTransducerEngine.HINT_OPTIMIZATION to "basic") to (encoder.copy(optimization = OptLevel.BASIC_OPT) to search),
            settings(OfflineTransducerEngine.HINT_OPTIMIZATION to "extended") to (encoder.copy(optimization = OptLevel.EXTENDED_OPT) to search),
        )
        for ((given, sessions) in cases) {
            assertWithMessage("encoder under $given").that(given.encoderSession()).isEqualTo(sessions.first)
            assertWithMessage("search under $given").that(given.searchSession()).isEqualTo(sessions.second)
        }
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

    /**
     * One language's test clip and what the reference decode prints for it
     * (`scripts/research/stt/tinyasr_onnx_ref.py`, 2027-01-01: sherpa-onnx's own search loop on
     * onnxruntime 1.26 for Python, one thread, the whole clip). The mistakes are the model's.
     *
     * Not compared exactly: these INT8 encoders change their output with changes of their input far
     * below anything audible. Noise of 1e-6 on the features changed the Japanese text, 1e-4 the
     * German ("Kovlum", "Covlum", "Koblum") and Latvian ones, and the app's features differ from the
     * reference's by up to 3e-4 (two FFTs). Another CPU or ONNX Runtime build can do the same.
     *
     * [differences] ignores case and punctuation and counts words, at most two a clip; in Korean,
     * whose words are long, and in the scripts without spaces between words it counts characters
     * (Thai and Lao vowel signs and tone marks too), at most one in ten.
     * A wrong feature, history or duration gives garbage, far past either.
     */
    private inner class TinyAsrClip(val language: String, val wav: String, val text: String) {
        /** The language its pack declares: what the app looks it up by. */
        val packLanguage = language.substringBefore('-')
        private val byCharacter = packLanguage in setOf("ko", "ja", "zh", "th", "lo")
        private fun units(s: String): List<String> =
            if (byCharacter) {
                s.lowercase().codePoints().toArray().filter { SpeechUnits.isLetterOrDigit(it) || SpeechUnits.isMark(it) }.map { String(Character.toChars(it)) }
            } else {
                norm(s)
            }

        val unitCount: Int get() = units(text).size
        val allowed: Int get() = if (byCharacter) unitCount / 10 else 2
        fun differences(actual: String, reference: String = text): Int = edits(units(reference), units(actual))

        /** For the printed line: how far [actual] is from the reference, and of how much. */
        fun score(actual: String): String = "${differences(actual)}/$unitCount ${if (byCharacter) "characters" else "words"}"
    }

    private val tinyAsrClips = listOf(
        // RNN-T joiner, stateless decoder.
        TinyAsrClip("en", "0.wav", "However, due to the slow communication channels, styles in the West could lag behind by 25 to 30 years."),
        TinyAsrClip("es", "0.wav", "Se recomienda enfáticamente a los viajeros que se informen sobre cualquier riesgo del clima extremo en el área que visitan, dado que ello pueda afectar sus planes de viaje."),
        TinyAsrClip("it", "0.wav", "Il blog è uno strumento che si prefigge di incoraggiare la collaborazione e sviluppare l'apprendimento degli studenti ben oltre alla giornata scolastica normale."),
        TinyAsrClip("pt", "0.wav", "Segundo informações, ele estava na casa dos 20 anos. Em uma declaração, Biber disse que, embora eu não tivesse presente nem diretamente envolvido neste trágico incidente, meus pensamentos e orações estão com a família da vítima."),
        // TDT joiner, recurrent decoder.
        TinyAsrClip("de", "0.wav", "Für die besten Aussichten auf Hongkong sollten sie die Insel verlassen und zum gegenüberliegenden Ufer von Kovlum fahren."),
        TinyAsrClip("fr", "0.wav", "L'accident a eu lieu en terrain montagneux et il semblerait que cela ait été causé par un incendie malveillant."),
        // TDT joiner, stateless decoder that reads six tokens.
        TinyAsrClip("ko", "2.wav", "부모가 저지르는 큰 실수 중 하나는 자기 아이를 다른 집 아이와 비교하는 것이다."),
        TinyAsrClip("lt", "0.wav", "Ant piramidžių rodomos scenos, o skirtingos piramidės apšviečiamos.\""),
        TinyAsrClip("lv", "0.wav", "2002. gadā Gomu iznīcināja Lavana Ņiragongo vulkāna, kas apraka vairuma pilsētas ielu, jo īpaši tās centrā.\""),
        TinyAsrClip("kk", "0.wav", "АҚШ-тың гимнастика федерациясы АҚШ Олимпиада комитетінің хатын қолдайды және біздің барлық спортсмендер үшін қоршаған ортаның қауіпсіздігін арттырудың абсолютті қажеттілігін мойындайды.\""),
        TinyAsrClip("ky", "0.wav", "Спектрдин башка жагынан караганда адам жамаат жасап жаткан нерселердин баарын өзгөртүп, аны өзүнө ылайыкташтыруусу керек деп сезген таанылгыс инсанга айланат.\""),
        // Written without spaces between words: what live text commits is a character.
        TinyAsrClip("ja", "ja.wav", "うちの中学は弁当せいで持っていけない場合は50円の学校販売のパンを買う。"),
        TinyAsrClip("th", "0.wav", "แจเนียล เลนเชิญผู้เชี่ยวชาญด้านโรคภัยประจําสหประชาชาติแถลงว่าเป็นไปได้ที่การระบาดของโลกในครั้งนี้เกิดจากเจ้าหน้าที่รักษาความสงบ\""),
        TinyAsrClip("lo", "0.wav", "ຫຼັງຈາກທີ່ອ່ານຖືກສ້າງຂຶ້ນໃນປີ 1963 ນໍ້າຖ້ວມລະດູການທີ່ກະຈາຍຕາກ່ອນອອກໄປທົ່ວແມ່ນໍ້າກໍໄດ້ຢຸດລົງ\""),
        // …and these two with the recurrent decoder, at the largest vocabulary (7,200).
        TinyAsrClip("zh-hans", "0.wav", "这并不是告别，这是一个篇章的结束，也是新篇章的开始。"),
        TinyAsrClip("zh-hant", "0.wav", "這並不是告別，這是一個篇章的結束，也是新篇章的開始。"),
    )

    private fun tinyAsrZip(clip: TinyAsrClip) = File("build/voicepacks/voicepack-tinyasr-${clip.language}.zip")

    /** The builder's download directory of a language, at the revision it pins. */
    private fun tinyAsrDownload(language: String): File {
        val revision = JSONObject(File("scripts/tinyasr_pins.json").readText()).getJSONObject(language).getString("revision")
        return File("${System.getProperty("user.home")}/.cache/cleverkeys-voice/sherpa-tiny-asr-$language-$revision")
    }

    /** How to get what a skipped test misses. */
    private fun tinyAsrHint(languages: String, pack: Boolean = true): String =
        "for $languages run: python3 scripts/build_voice_pack.py --fetch-export <language>" +
            if (pack) "; python3 scripts/build_voice_pack.py --variant tinyasr-<language>" else ""

    private fun tinyAsrWav(clip: TinyAsrClip) = File(tinyAsrDownload(clip.language), "test_wavs/${clip.wav}")

    /** [clip]'s built pack, taken through the importer and the registry as a user's copy is, loaded. */
    private fun withImportedTinyAsrPack(clip: TinyAsrClip, block: (SpeechEngine) -> Unit) {
        val scratch = kotlin.io.path.createTempDirectory("ck-tinyasr-pack").toFile()
        try {
            val manager = VoicePackManager(File(scratch, "voicepacks"), File(scratch, "cache").apply { mkdirs() }, Int.MAX_VALUE)
            val imported = tinyAsrZip(clip).inputStream().use { manager.import(it) }
            assertWithMessage("import: $imported").that(imported).isInstanceOf(VoicePackManager.ImportResult.Success::class.java)
            val installed = manager.activePack(clip.packLanguage)!!
            assertThat(installed.manifest.id).isEqualTo("${clip.language}-tinyasr")
            assertThat(installed.manifest.languages).containsExactly(clip.packLanguage)
            assertThat(installed.manifest.engineId).isEqualTo(OfflineTransducerEngine.ENGINE_ID)
            // Conveyed under GPL-3.0 with that text; the Apache text of the model's authors is
            // installed beside it (it is a declared file: the importer drops undeclared ones).
            assertThat(installed.manifest.license).isEqualTo("GPL-3.0")
            assertThat(manager.readLicense(installed.manifest.id)).contains("GNU GENERAL PUBLIC LICENSE")
            val apache = File(installed.dir, "LICENSE-APACHE-2.0.txt")
            assertWithMessage("$apache").that(apache.isFile).isTrue()
            assertThat(apache.readText()).contains("Apache License")
            assertThat(apache.readText()).contains("Version 2.0, January 2004")
            val notice = manager.readNotice(installed.manifest.id)
            assertThat(notice).contains("encoder.int8.onnx  ->  encoder.onnx")
            assertThat(notice).contains("${OfflineTransducerEngine.CONFIG_FILE} is not an upstream file")
            assertThat(notice).contains("conveyed under it")
            assertThat(notice).contains("changed its licence\n  from GPL-3.0 to Apache-2.0 on 2026-12-29")
            assertThat(notice).contains("names no copyright holder")
            assertThat(notice).contains(apache.name)
            // A build whose engine has only the first loop must refuse the pack, not mistype it.
            val older = object : SpeechEngineFactory by OfflineTransducerEngine.Factory {
                override val versions: IntRange = 1..1
            }
            val refused = SpeechEngineRegistry(listOf(older)).resolve(installed.manifest)
            assertThat((refused as SpeechEngineRegistry.Resolution.Unsupported).failure)
                .isInstanceOf(VoicePackImportFailure.NeedsNewerApp::class.java)
            val resolution = SpeechEngineRegistry.DEFAULT.resolve(installed.manifest)
            assertWithMessage("resolution: $resolution").that(resolution).isInstanceOf(SpeechEngineRegistry.Resolution.Supported::class.java)
            (resolution as SpeechEngineRegistry.Resolution.Supported).factory.load(installed.dir, SpeechEngineOptions()).use(block)
        } finally {
            scratch.deleteRecursively()
        }
    }

    /** [pcm] in pieces (320 ms, like AudioRecord reads): the partial results and the final one. */
    private fun live(engine: SpeechEngine, pcm: FloatArray, piece: Int = 5_120): Pair<List<SpeechHypothesis>, SpeechHypothesis> =
        engine.newSession().use { session ->
            val partials = (pcm.indices step piece).mapNotNull { session.accept(pcm.copyOfRange(it, minOf(it + piece, pcm.size))) }
            partials to session.finish()
        }

    /** The port against the reference, one call and one pass: see [TinyAsrClip] for the tolerance. */
    @Test
    fun everyBuiltTinyAsrPackImportsAndGivesTheReferenceText() {
        val present = tinyAsrClips.filter { tinyAsrZip(it).isFile && tinyAsrWav(it).isFile }
        println("tinyasr packs present: ${present.map { it.language }}")
        assumeTrue("no TinyASR pack with its test clip; ${tinyAsrHint("any of ${tinyAsrClips.map { it.language }}")}", present.isNotEmpty())
        val wrong = ArrayList<String>()
        for (clip in present) {
            withImportedTinyAsrPack(clip) { engine ->
                val final = engine.newSession().use { session ->
                    session.accept(readWav(tinyAsrWav(clip)))
                    session.finish()
                }
                println("tinyasr ${clip.language} ${clip.score(final.text)}: ${final.text}")
                println("  ${engine.memoryReport()}")
                if (clip.differences(final.text) > clip.allowed) wrong += "${clip.language}: ${final.text}"
                // 0.3 s, as little as a segment can hold: padded to half a second, no text.
                engine.newSession().use { s ->
                    assertThat(s.accept(FloatArray(4_800))).isNull()
                    assertThat(s.finish().text).isEmpty()
                }
            }
        }
        assertWithMessage("texts too far from the reference").that(wrong).isEmpty()
    }

    /** Dictation as the keyboard runs it, for both joiner kinds: es is RNN-T, de TDT with a state. */
    @Test
    fun tinyAsrSpeechArrivesAsLiveTextThatEndsAsTheWholeClipText() {
        val present = tinyAsrClips.filter { it.language in setOf("es", "de") && tinyAsrZip(it).isFile && tinyAsrWav(it).isFile }
        assumeTrue("no TinyASR pack with its test clip; ${tinyAsrHint("es and de")}", present.isNotEmpty())
        for (clip in present) {
            withImportedTinyAsrPack(clip) { engine ->
                val (partials, final) = live(engine, readWav(tinyAsrWav(clip)))
                println("tinyasr live ${clip.language}: partials=${partials.size} committed early=${partials.maxOfOrNull { it.stableWordCount }} " +
                    "differences=${clip.score(final.text)} | ${final.text}")
                assertWithMessage("${clip.language} partials").that(partials.size).isAtLeast(3)
                // Words are committed while the speaker talks, and never change afterwards.
                assertWithMessage("${clip.language} early words").that(partials.last().stableWordCount).isGreaterThan(5)
                for (p in partials) assertThat(final.words.take(p.stableWordCount)).isEqualTo(p.stableWords)
                assertThat(final.isFinal).isTrue()
                // A word two early passes agreed on may still differ from the whole clip's.
                assertWithMessage("${clip.language}: ${final.text}").that(clip.differences(final.text)).isAtMost(clip.allowed)
            }
        }
    }

    /** [language]'s downloaded graphs under the engine's names, with [config] as transducer.json. */
    private fun withTinyAsrDirectory(language: String, config: String, block: (File) -> Unit) {
        val download = tinyAsrDownload(language)
        assumeTrue("no export in $download; ${tinyAsrHint(language, pack = false)}", File(download, "tokens.txt").isFile)
        val dir = kotlin.io.path.createTempDirectory("ck-tinyasr").toFile()
        try {
            for (stem in listOf("encoder", "decoder", "joiner")) {
                val graph = listOf("$stem.int8.onnx", "$stem.onnx").map { File(download, it) }.first { it.isFile }
                Files.createSymbolicLink(File(dir, "$stem.onnx").toPath(), graph.toPath())
            }
            Files.createSymbolicLink(File(dir, OfflineTransducerEngine.TOKENS_FILE).toPath(), File(download, "tokens.txt").toPath())
            File(dir, OfflineTransducerEngine.CONFIG_FILE).writeText(config)
            block(dir)
        } finally {
            dir.deleteRecursively() // removes the links, not what they point at
        }
    }

    @Test
    fun aConfigThatDoesNotDescribeTheGraphsIsRefused() {
        fun refusal(language: String, config: String): String? {
            var message: String? = null
            withTinyAsrDirectory(language, config) { dir ->
                message = assertThrows(config, SpeechEngineException::class.java) {
                    OfflineTransducerEngine.Factory.load(dir, SpeechEngineOptions()).close()
                }.message
            }
            return message
        }
        // de: TDT with a recurrent decoder. Each field wrong by itself.
        assertThat(refusal("de", """{"contextSize": 2, "vocabSize": 2080, "search": "tinyasr", "numDurations": 5}"""))
            .contains("recurrentDecoder false")
        assertThat(refusal("de", """{"contextSize": 2, "vocabSize": 2080, "search": "tinyasr", "numDurations": 4, "recurrentDecoder": true}"""))
            .contains("2085 logits for 2080 tokens and 4 durations")
        assertThat(refusal("de", """{"contextSize": 3, "vocabSize": 2080, "search": "tinyasr", "numDurations": 5, "recurrentDecoder": true}"""))
            .contains("decoder context 2")
        // A Peel-style file. For es every shape fits it, so only the encoder's metadata can tell.
        for ((language, vocab) in listOf("de" to 2080, "es" to 4128)) {
            assertThat(refusal(language, """{"contextSize": 2, "vocabSize": $vocab}"""))
                .contains("model_type \"tiny_asr\" with search \"stateless\"")
        }
        // es: a stateless decoder that the config calls recurrent.
        assertThat(refusal("es", """{"contextSize": 2, "vocabSize": 4128, "search": "tinyasr", "recurrentDecoder": true}"""))
            .contains("recurrentDecoder true")
    }

    /**
     * The encoder's execution mode decides how ONNX Runtime plans memory, never what it computes:
     * same natives, same features, so the text must be equal, not only close. Another optimisation
     * level runs other kernels, so that one gets the clip's tolerance. Load times are printed,
     * not asserted: they depend on what else the machine does.
     */
    @Test
    fun theEncodersMemoryPlanDoesNotChangeTheText() {
        val clip = tinyAsrClips.first { it.language == "es" }
        assumeTrue("no Spanish test clip; ${tinyAsrHint("es", pack = false)}", tinyAsrWav(clip).isFile)
        val config = """{"contextSize": 2, "vocabSize": 4128, "minSeconds": 0.5, "search": "tinyasr"}"""
        withTinyAsrDirectory(clip.language, config) { dir ->
            val pcm = readWav(tinyAsrWav(clip))
            /** The final text and the load report's settings under [hints]. */
            fun run(vararg hints: Pair<String, String>): Pair<String, String> =
                OfflineTransducerEngine.Factory.load(dir, SpeechEngineOptions(engineHints = mapOf(*hints))).use { engine ->
                    val loaded = engine.memoryReport()
                    val text = engine.newSession().use { it.accept(pcm); it.finish() }.text
                    println("tinyasr ${clip.language} hints=${hints.toMap()} load=${loaded.loadMillis}ms | $text")
                    println("  ${engine.memoryReport().detail}")
                    text to loaded.detail
                }
            val (text, detail) = run()
            val (reusedText, reusedDetail) = run(OfflineTransducerEngine.HINT_PLAN to "reuse")
            val (basicText, basicDetail) = run(OfflineTransducerEngine.HINT_OPTIMIZATION to "basic")
            assertWithMessage(text).that(clip.differences(text)).isAtMost(clip.allowed)
            assertThat(reusedText).isEqualTo(text)
            assertWithMessage(basicText).that(clip.differences(basicText)).isAtMost(clip.allowed)
            // The report always says which plan ran, and an optimisation level only when it is not the default.
            assertThat(detail).endsWith(", parallel plan")
            assertThat(reusedDetail).isEqualTo(detail.replace("parallel plan", "plan reuse"))
            assertThat(basicDetail).isEqualTo("$detail, opt basic")
        }
    }

    /** The other mix-up: Peel's graphs under a file that asks for the TinyASR loop. */
    @Test
    fun aStatelessExportIsNotRunWithTheTinyAsrLoop() {
        assumeTrue("no transducer pack in $pack", OfflineTransducerEngine.REQUIRED_FILES.all { File(pack, it).isFile })
        val config = TransducerConfig.parse(File(pack, OfflineTransducerEngine.CONFIG_FILE).readText())
        val dir = kotlin.io.path.createTempDirectory("ck-transducer-mixup").toFile()
        try {
            for (name in OfflineTransducerEngine.REQUIRED_FILES - OfflineTransducerEngine.CONFIG_FILE) {
                Files.createSymbolicLink(File(dir, name).toPath(), File(pack, name).absoluteFile.toPath())
            }
            File(dir, OfflineTransducerEngine.CONFIG_FILE)
                .writeText("""{"contextSize": ${config.contextSize}, "vocabSize": ${config.vocabSize}, "search": "tinyasr"}""")
            val refused = assertThrows(SpeechEngineException::class.java) {
                OfflineTransducerEngine.Factory.load(dir, SpeechEngineOptions()).close()
            }
            assertThat(refused.message).contains("with search \"tinyasr\"")
        } finally {
            dir.deleteRecursively()
        }
    }

    /** [clip]'s text when the engine hears [pcm] in one call. */
    private fun onePass(engine: SpeechEngine, pcm: FloatArray): String =
        engine.newSession().use { it.accept(pcm); it.finish() }.text

    /** Live text in the scripts without spaces: Japanese, Chinese (recurrent decoder), Thai and Lao. */
    @Test
    fun liveTextWithoutSpacesCommitsWhileTheSpeakerTalksAndEndsAsTheWholeClip() {
        val present = tinyAsrClips.filter { it.language in setOf("ja", "zh-hans", "zh-hant", "th", "lo") && tinyAsrZip(it).isFile && tinyAsrWav(it).isFile }
        assumeTrue("no TinyASR pack with its test clip; ${tinyAsrHint("ja, zh-hans, zh-hant, th and lo")}", present.isNotEmpty())
        for (clip in present) {
            withImportedTinyAsrPack(clip) { engine ->
                val pcm = readWav(tinyAsrWav(clip))
                val whole = onePass(engine, pcm)
                val (partials, final) = live(engine, pcm, piece = 16_000)
                println("tinyasr live ${clip.language}: stable=${partials.map { it.stableWordCount }} of ${final.words.size} " +
                    "differences from one pass=${clip.differences(final.text, whole)} | ${final.text}")
                for (p in partials) println("  ${SpeechUnits.join(p.units.take(p.stableWordCount))} | ${p.pendingText}")
                assertWithMessage("${clip.language}: ${final.text}").that(clip.differences(final.text, whole)).isAtMost(clip.allowed)
                // Before the last partial, not only in it: that one may hear the whole clip already.
                assertWithMessage("${clip.language} partials with committed characters before the last")
                    .that(partials.dropLast(1).count { it.stableWordCount > 0 }).isGreaterThan(0)
                // Only ever grows, its spacing included.
                var committed = ""
                for (h in partials + final) {
                    val stable = SpeechUnits.join(h.units.take(h.stableWordCount))
                    assertWithMessage("${clip.language}").that(stable).startsWith(committed)
                    committed = stable
                }
                assertThat(committed).isEqualTo(final.text)
            }
        }
    }

    /**
     * The Japanese clip, four seconds of silence and the clip again. In one session several passes
     * hear nothing new, so all of the first copy is committed before the second begins; through the
     * segmenter they are two segments. Neither may lose the second copy or part the two.
     */
    @Test
    fun aJapaneseClipSaidTwiceIsWrittenTwiceWithNoSpaceBetween() {
        val clip = tinyAsrClips.first { it.language == "ja" }
        assumeTrue("no Japanese test clip; ${tinyAsrHint("ja", pack = false)}", tinyAsrWav(clip).isFile)
        val config = """{"contextSize": 6, "vocabSize": 4128, "minSeconds": 0.5, "search": "tinyasr", "numDurations": 5}"""
        withTinyAsrDirectory(clip.language, config) { dir ->
            OfflineTransducerEngine.Factory.load(dir, SpeechEngineOptions()).use { engine ->
                val pcm = readWav(tinyAsrWav(clip))
                val silence = FloatArray(4 * 16_000)
                val twice = clip.text + clip.text
                val (partials, final) = live(engine, pcm + silence + pcm)
                println("tinyasr ja twice, one session: stable=${partials.map { it.stableWordCount }} " +
                    "differences=${clip.differences(final.text, twice)} | ${final.text}")
                println("  the same in one pass: ${onePass(engine, pcm + silence + pcm)}")
                assertWithMessage(final.text).that(clip.differences(final.text, twice)).isAtMost(2 * clip.allowed)

                val recognizer = SegmentedRecognizer(engine)
                val planner = VoiceTextPlanner(VoiceFieldKind.TEXT, textBefore = "", trailingSpace = true)
                val field = StringBuilder()
                var composing = ""
                fun write(ops: List<VoiceTextOp>) {
                    for (op in ops) when (op) {
                        is VoiceTextOp.Commit -> { field.append(op.text); composing = "" }
                        is VoiceTextOp.SetComposing -> composing = op.text
                        VoiceTextOp.ClearComposing -> composing = ""
                        VoiceTextOp.FinishComposing -> { field.append(composing); composing = "" }
                    }
                }
                val audio = pcm + silence + pcm
                for (off in audio.indices step 5_120) {
                    for (u in recognizer.accept(audio.copyOfRange(off, minOf(off + 5_120, audio.size)))) {
                        write(if (u is SegmentedRecognizer.Update.SegmentFinal) planner.onSegmentEnd(u.hypothesis) else planner.onHypothesis(u.hypothesis))
                    }
                }
                write(planner.onHypothesis(recognizer.finish()))
                recognizer.close()
                println("tinyasr ja twice, ${recognizer.segmentsFinished} segments: differences=${clip.differences("$field", twice)} | $field")
                assertThat(composing).isEmpty()
                assertThat(recognizer.segmentsFinished).isAtLeast(2)
                assertWithMessage("$field").that(field.none { it.isWhitespace() }).isTrue()
                assertWithMessage("$field").that(clip.differences("$field", twice)).isAtMost(2 * clip.allowed)
            }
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
