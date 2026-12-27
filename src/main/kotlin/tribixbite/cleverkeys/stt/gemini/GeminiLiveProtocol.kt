package tribixbite.cleverkeys.stt.gemini

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlin.math.roundToInt

/**
 * Pure-JVM protocol helpers for Gemini Live Transcribe (`gemini-transcribe-live-1`) over
 * `BidiGenerateContent` v1beta WebSocket.
 *
 * Uses Gson (already bundled in CleverKeys) and a pure-Kotlin RFC 4648 Base64 encoder so it runs
 * identically on Android API 24+ and in pure-JVM unit tests (no `android.util.Base64` stubs and
 * no `java.util.Base64`, which requires API 26+).
 */
object GeminiLiveProtocol {

    const val WS_HOST = "generativelanguage.googleapis.com"
    const val WS_PORT = 443
    const val WS_PATH = "/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    /** Events decoded from a `BidiGenerateContentServerMessage` JSON payload. */
    sealed interface ServerEvent {
        data object SetupComplete : ServerEvent
        data class InterimTranscript(val text: String, val languageCode: String?) : ServerEvent
        data class FinalTranscript(val text: String, val languageCode: String?) : ServerEvent
        data class OutputTranscript(val text: String, val languageCode: String?) : ServerEvent
        data object TurnComplete : ServerEvent
        data class GoAway(val timeLeft: String?) : ServerEvent
        data class Error(val code: Int?, val message: String) : ServerEvent
        data object Other : ServerEvent
    }

    /**
     * Build the mandatory first `setup` message for `gemini-transcribe-live-1`.
     *
     * Note: `wordTimestamp` and `diarization` are intentionally omitted (unsupported on live
     * transcription). `mode` is `"SMART"` or `"VERBATIM"`.
     */
    fun buildSetupMessage(
        model: String = GeminiVoiceConfig.MODEL,
        mode: String = GeminiVoiceConfig.MODE_SMART,
        languageCode: String? = null,
        customVocabulary: List<String> = emptyList(),
    ): String {
        val transcription = JsonObject().apply {
            val normalizedMode = if (mode.equals(GeminiVoiceConfig.MODE_VERBATIM, ignoreCase = true)) {
                GeminiVoiceConfig.MODE_VERBATIM
            } else {
                GeminiVoiceConfig.MODE_SMART
            }
            addProperty("mode", normalizedMode)
            val lang = languageCode?.trim().orEmpty()
            if (lang.isNotEmpty()) {
                add("languageCodes", JsonArray().apply { add(lang) })
            }
            val vocab = customVocabulary
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(MAX_CUSTOM_VOCABULARY)
            if (vocab.isNotEmpty()) {
                add("customVocabulary", JsonArray().apply { vocab.forEach { add(it) } })
            }
        }
        val generationConfig = JsonObject().apply {
            add("responseModalities", JsonArray().apply { add("TEXT") })
        }
        val setup = JsonObject().apply {
            addProperty("model", if (model.startsWith("models/")) model else "models/$model")
            add("generationConfig", generationConfig)
            add("inputAudioTranscription", transcription)
        }
        return JsonObject().apply { add("setup", setup) }.toString()
    }

    const val MAX_CUSTOM_VOCABULARY = 1_000

    /**
     * Build the mandatory first `setup` message for `gemini-4-live-translate`.
     *
     * Matches the `BidiGenerateContent` raw WebSocket schema: `translationConfig` sits inside
     * `generationConfig` alongside `responseModalities: ["AUDIO"]`, and translated text arrives
     * in `serverContent.outputTranscription.text`.
     *
     * Sets `echoTargetLanguage: true` and a target-specific `systemInstruction` so closely related
     * language pairs (especially Bahasa Melayu ↔ Bahasa Indonesia) are never silently suppressed
     * or left untranslated.
     */
    fun buildTranslateSetupMessage(
        targetLanguageCode: String,
        model: String = GeminiVoiceConfig.TRANSLATE_MODEL,
    ): String {
        val target = targetLanguageCode.trim().ifEmpty { GeminiVoiceConfig.DEFAULT_TRANSLATE_TARGET }
        val targetName = GeminiVoiceConfig.TRANSLATE_TARGET_OPTIONS
            .firstOrNull { it.first.equals(target, ignoreCase = true) }
            ?.second?.substringBefore(" (") ?: target
        val instruction = when (target.lowercase()) {
            "id" -> "Translate all spoken input accurately into natural everyday Bahasa Indonesia (Indonesian). Even if the speaker sounds close to Malay, always rewrite into natural Indonesian wording (e.g., saya→aku/saya, awak/kamu→kamu, nak→mau, tak→tidak/enggak, dah→sudah, boleh→bisa)."
            "ms" -> "Translate all spoken input accurately into natural everyday Bahasa Melayu (Malaysian Malay). Even if the speaker sounds close to Indonesian, always rewrite into natural Malaysian Malay wording (e.g., mau→nak, bisa→boleh, enggak/tidak→tak, sudah→dah)."
            else -> "Translate all spoken input accurately into natural $targetName."
        }
        val translationConfig = JsonObject().apply {
            addProperty("targetLanguageCode", target)
            addProperty("echoTargetLanguage", true)
        }
        val generationConfig = JsonObject().apply {
            add("responseModalities", JsonArray().apply { add("AUDIO") })
            add("translationConfig", translationConfig)
        }
        val systemInstruction = JsonObject().apply {
            add("parts", JsonArray().apply {
                add(JsonObject().apply { addProperty("text", instruction) })
            })
        }
        val setup = JsonObject().apply {
            addProperty("model", if (model.startsWith("models/")) model else "models/$model")
            add("outputAudioTranscription", JsonObject())
            add("systemInstruction", systemInstruction)
            add("generationConfig", generationConfig)
        }
        return JsonObject().apply { add("setup", setup) }.toString()
    }

    /** Build a `realtimeInput.audio` message carrying 16-bit little-endian mono PCM bytes. */
    fun buildAudioChunkMessage(pcm16Le: ByteArray, sampleRate: Int = GeminiVoiceConfig.SAMPLE_RATE): String {
        val audio = JsonObject().apply {
            addProperty("data", base64Encode(pcm16Le))
            addProperty("mimeType", "audio/pcm;rate=$sampleRate")
        }
        val realtimeInput = JsonObject().apply { add("audio", audio) }
        return JsonObject().apply { add("realtimeInput", realtimeInput) }.toString()
    }

    /** Build `realtimeInput.audioStreamEnd: true` (Hybrid VAD flush on stop). */
    fun buildAudioStreamEndMessage(): String {
        val realtimeInput = JsonObject().apply { addProperty("audioStreamEnd", true) }
        return JsonObject().apply { add("realtimeInput", realtimeInput) }.toString()
    }

    /**
     * Parse one server JSON message into zero or more [ServerEvent]s (a single `serverContent`
     * frame may carry both a transcript and `generationComplete`/`turnComplete`).
     */
    fun parseServerMessage(json: String): List<ServerEvent> {
        val root = try {
            JsonParser.parseString(json).asJsonObject
        } catch (_: Exception) {
            return listOf(ServerEvent.Other)
        }
        val events = ArrayList<ServerEvent>(2)

        if (root.has("setupComplete")) {
            events += ServerEvent.SetupComplete
        }
        if (root.has("error") && root.get("error").isJsonObject) {
            val err = root.getAsJsonObject("error")
            val code = err.get("code")?.takeIf { !it.isJsonNull }?.asInt
            val msg = err.get("message")?.takeIf { !it.isJsonNull }?.asString ?: "Gemini API error"
            events += ServerEvent.Error(code, msg)
        }
        if (root.has("goAway") && root.get("goAway").isJsonObject) {
            val timeLeft = root.getAsJsonObject("goAway").get("timeLeft")?.takeIf { !it.isJsonNull }?.asString
            events += ServerEvent.GoAway(timeLeft)
        }
        if (root.has("serverContent") && root.get("serverContent").isJsonObject) {
            val sc = root.getAsJsonObject("serverContent")
            if (sc.has("interimInputTranscription") && sc.get("interimInputTranscription").isJsonObject) {
                val t = sc.getAsJsonObject("interimInputTranscription")
                val text = t.get("text")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                val lang = t.get("languageCode")?.takeIf { !it.isJsonNull }?.asString
                events += ServerEvent.InterimTranscript(text, lang)
            }
            if (sc.has("inputTranscription") && sc.get("inputTranscription").isJsonObject) {
                val t = sc.getAsJsonObject("inputTranscription")
                // SMART mode may omit `text` (e.g. "Delete everything"); treat as empty string.
                val text = t.get("text")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                val lang = t.get("languageCode")?.takeIf { !it.isJsonNull }?.asString
                events += ServerEvent.FinalTranscript(text, lang)
            }
            if (sc.has("outputTranscription") && sc.get("outputTranscription").isJsonObject) {
                val t = sc.getAsJsonObject("outputTranscription")
                val text = t.get("text")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                val lang = t.get("languageCode")?.takeIf { !it.isJsonNull }?.asString
                events += ServerEvent.OutputTranscript(text, lang)
            }
            val genDone = sc.get("generationComplete")?.takeIf { !it.isJsonNull }?.asBoolean == true
            val turnDone = sc.get("turnComplete")?.takeIf { !it.isJsonNull }?.asBoolean == true
            if (genDone || turnDone) {
                events += ServerEvent.TurnComplete
            }
        }
        if (events.isEmpty()) events += ServerEvent.Other
        return events
    }

    /** Convert normalized mono float PCM `[-1f, 1f]` into 16-bit signed little-endian PCM bytes. */
    fun floatPcmToLe16Bytes(pcm: FloatArray, offset: Int = 0, length: Int = pcm.size - offset): ByteArray {
        val out = ByteArray(length * 2)
        for (i in 0 until length) {
            val clamped = pcm[offset + i].coerceIn(-1f, 1f)
            val s = (clamped * 32767f).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
        }
        return out
    }

    private const val B64_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    /** Pure-Kotlin RFC 4648 standard Base64 encoder without line breaks (API 24+ and JVM). */
    internal fun base64Encode(data: ByteArray): String {
        if (data.isEmpty()) return ""
        val sb = StringBuilder(((data.size + 2) / 3) * 4)
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            sb.append(B64_CHARS[(triple ushr 18) and 0x3F])
            sb.append(B64_CHARS[(triple ushr 12) and 0x3F])
            sb.append(if (i + 1 < data.size) B64_CHARS[(triple ushr 6) and 0x3F] else '=')
            sb.append(if (i + 2 < data.size) B64_CHARS[triple and 0x3F] else '=')
            i += 3
        }
        return sb.toString()
    }
}
