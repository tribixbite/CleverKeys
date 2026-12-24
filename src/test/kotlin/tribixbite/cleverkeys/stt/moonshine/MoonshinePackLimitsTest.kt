package tribixbite.cleverkeys.stt.moonshine

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertThrows
import org.junit.Test
import tribixbite.cleverkeys.stt.SpeechEngineException
import tribixbite.cleverkeys.stt.SpeechEngineOptions
import java.io.File
import java.nio.file.Files

/**
 * What a voice pack's own numbers may make the engine allocate, and who frees a decoder step's
 * native memory when the step fails (audit 2026-12-24, M-23 and M-24). No model needed: fake
 * resources stand in for ORT's.
 */
class MoonshinePackLimitsTest {

    /** The shape of the published tiny pack's `streaming_config.json`. */
    private fun config(change: JSONObject.() -> Unit = {}): JSONObject = JSONObject()
        .put("encoder_dim", 320).put("decoder_dim", 320).put("depth", 6).put("nheads", 8).put("head_dim", 40)
        .put("vocab_size", 32_768).put("bos_id", 1).put("eos_id", 2).put("total_lookahead", 16)
        .put(
            "frontend_state_shapes",
            JSONObject().put("sample_buffer", JSONArray(listOf(1, 79))).put("sample_len", JSONArray(listOf(1)))
                .put("conv1_buffer", JSONArray(listOf(1, 320, 4))).put("conv2_buffer", JSONArray(listOf(1, 640, 4)))
                .put("frame_count", JSONArray(listOf(1))),
        )
        .apply(change)

    private fun parse(change: JSONObject.() -> Unit = {}) = MoonshineV2StreamingEngine.MoonshineConfig.parse(config(change).toString())

    @Test
    fun aPublishedConfigIsAccepted() {
        assertWithMessage("absent max_seq_len").that(parse().maxSeqLen).isEqualTo(448)
        assertThat(parse { put("max_seq_len", 0) }.maxSeqLen).isEqualTo(448)
        assertThat(parse { put("max_seq_len", 1024) }.maxSeqLen).isEqualTo(1024)
    }

    /** Each dimension is plausible alone; together they are gigabytes, or overflow an Int. */
    @Test
    fun aStateLargerThanAnyRealFrontendIsRefused() {
        for (shape in listOf(listOf(4096, 4096, 4096), listOf(4096, 4096, 256), List(7) { 1 })) {
            assertThrows("$shape", IllegalArgumentException::class.java) {
                parse { getJSONObject("frontend_state_shapes").put("conv1_buffer", JSONArray(shape)) }
            }
        }
    }

    @Test
    fun tokenIdsOutsideTheVocabularyAndAnEndlessDecodeAreRefused() {
        val bad = mapOf<String, JSONObject.() -> Unit>(
            "bos past the vocabulary" to { put("bos_id", 32_768) },
            "negative eos" to { put("eos_id", -1) },
            "an unbounded decode" to { put("max_seq_len", 1_000_000) },
        )
        for ((what, change) in bad) assertThrows(what, IllegalArgumentException::class.java) { parse(change) }
    }

    /** The pack importer allows 128 MiB a file; a config or a tokenizer is never read whole at that size. */
    @Test
    fun anOversizedConfigOrTokenizerIsRefusedBeforeItIsParsed() {
        val dir = Files.createTempDirectory("ck-moonshine-limits").toFile()
        try {
            for (name in MoonshineV2StreamingEngine.REQUIRED_FILES) File(dir, name).writeText("x")
            val configFile = File(dir, MoonshineV2StreamingEngine.CONFIG_FILE)
            val tokenizer = File(dir, MoonshineV2StreamingEngine.TOKENIZER_FILE)

            configFile.writeText(config().toString() + " ".repeat(70_000))
            assertThat(loadFailure(dir)).contains(MoonshineV2StreamingEngine.CONFIG_FILE)

            configFile.writeText(config().toString())
            // Well-formed 127-byte records, few enough for the vocabulary bound.
            val record = ByteArray(128) { 'a'.code.toByte() }.also { it[0] = 127 }
            tokenizer.outputStream().buffered().use { out -> repeat(17 * 1024 * 8) { out.write(record) } }
            assertThat(loadFailure(dir)).contains(MoonshineV2StreamingEngine.TOKENIZER_FILE)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun loadFailure(dir: File): String =
        assertThrows(SpeechEngineException::class.java) {
            MoonshineV2StreamingEngine.Factory.load(dir, SpeechEngineOptions())
        }.message.orEmpty()

    // ── a decoder step's ownership ──────────────────────────────────────────────────────

    private class Native(val name: String, private val log: MutableList<String>) : AutoCloseable {
        override fun close() { log += name }
    }

    @Test
    fun aStepThatWorksClosesItsInputsAndHandsItsResultOver() {
        val closed = mutableListOf<String>()
        var kept: Native? = null
        val value = MoonshineV2StreamingEngine.runOwning(
            create = listOf({ Native("token", closed) }, { Native("cache", closed) }),
            run = { Native("result", closed) },
            read = { "logits" },
            keep = { kept = it },
        )
        assertThat(value).isEqualTo("logits")
        assertThat(kept?.name).isEqualTo("result")
        assertThat(closed).containsExactly("token", "cache")
    }

    @Test
    fun aFailedInputClosesTheOnesMadeBeforeIt() {
        val closed = mutableListOf<String>()
        assertThrows(IllegalStateException::class.java) {
            MoonshineV2StreamingEngine.runOwning(
                create = listOf({ Native("token", closed) }, { error("no memory") }),
                run = { Native("result", closed) }, read = {}, keep = {},
            )
        }
        assertThat(closed).containsExactly("token")
    }

    @Test
    fun aResultThatCannotBeReadIsClosedAndNotKept() {
        val closed = mutableListOf<String>()
        var kept: Native? = null
        assertThrows(IllegalStateException::class.java) {
            MoonshineV2StreamingEngine.runOwning(
                create = listOf { Native("token", closed) },
                run = { Native("result", closed) },
                read = { error("bad logits") },
                keep = { kept = it },
            )
        }
        assertThat(kept).isNull()
        assertThat(closed).containsExactly("token", "result")
    }
}
