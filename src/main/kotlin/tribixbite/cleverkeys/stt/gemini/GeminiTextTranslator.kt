package tribixbite.cleverkeys.stt.gemini

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import java.net.URL
import java.nio.charset.StandardCharsets
import javax.net.ssl.HttpsURLConnection

/**
 * Pure-JVM REST client for Gemini text translation using the v1beta Interactions API
 * (`POST https://generativelanguage.googleapis.com/v1beta/interactions`).
 *
 * Used in **2-Step Accurate** voice translate mode:
 *   1. `gemini-transcribe-live-1` transcribes speech with Custom Dictionary bias.
 *   2. [translate] rewrites the transcript into the target language and chosen register
 *      (`CASUAL` / Santai or `FORMAL`), producing clearly distinct wording even for closely
 *      related pairs such as Bahasa Melayu ↔ Bahasa Indonesia.
 *
 * Zero extra dependencies: uses standard `HttpsURLConnection` and bundled Gson.
 */
object GeminiTextTranslator {

    private const val ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/interactions"
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 15_000

    /**
     * Build the target-language and register-specific system instruction.
     * Kept strict so the model returns only the final translated text (ready to commit directly).
     */
    fun buildSystemInstruction(targetLanguageCode: String, style: String): String {
        val code = targetLanguageCode.trim().lowercase().ifEmpty { GeminiVoiceConfig.DEFAULT_TRANSLATE_TARGET }
        val isFormal = style.equals(GeminiVoiceConfig.STYLE_FORMAL, ignoreCase = true)
        val targetName = GeminiVoiceConfig.TRANSLATE_TARGET_OPTIONS
            .firstOrNull { it.first.equals(code, ignoreCase = true) }
            ?.second?.substringBefore(" (") ?: code
        val registerGuidance = when (code) {
            "id" -> if (isFormal) {
                "Use standard, polite formal Bahasa Indonesia (KBBI). Actively replace Malaysian Malay phrasing with distinct Indonesian equivalents (e.g., nak→ingin, tak→tidak, dah→sudah, boleh→dapat, sangat/teruk→sangat/parah, awak→Anda, macam mana→bagaimana, kereta→mobil, bas→bus, handphone/fon→ponsel)."
            } else {
                "Use natural, everyday casual Indonesian (Bahasa Indonesia sehari-hari / santai). Even if the input is Malay, ALWAYS rewrite into clearly distinct casual Indonesian (e.g., saya→aku, awak/kamu→kamu, nak→mau, tak→nggak/enggak, dah→udah, sangat/betul→banget, boleh→bisa, macam mana→gimana, kereta→mobil, pergi→pergi/jalan, tunggu→tungguin)."
            }
            "ms" -> if (isFormal) {
                "Use standard, polite formal Bahasa Melayu (DBP Malaysia). Actively replace Indonesian phrasing with Malaysian Malay equivalents (e.g., ingin/mau→hendak/mahu, tidak/nggak→tidak, sudah/udah→telah/sudah, bisa→boleh/dapat, Anda→anda, bagaimana/gimana→bagaimana, mobil→kereta, ponsel→telefon bimbit)."
            } else {
                "Use natural, everyday casual Malaysian Malay (Bahasa Melayu santai). Even if the input is Indonesian, ALWAYS rewrite into clearly distinct Malaysian Malay (e.g., aku→saya/aku, mau→nak, nggak/enggak/tidak→tak, udah/sudah→dah, banget→gila/betul/sangat, bisa→boleh, gimana→macam mana, mobil→kereta)."
            }
            else -> if (isFormal) {
                "Use polite, formal, natural $targetName."
            } else {
                "Use natural, everyday casual $targetName."
            }
        }
        return "You are a voice keyboard translator. Translate the user's spoken text into $targetName. $registerGuidance Return ONLY the translated text without quotes, notes, labels, or explanations."
    }

    /** Build the JSON payload for `POST /v1beta/interactions`. */
    fun buildRequestBody(
        text: String,
        targetLanguageCode: String,
        style: String = GeminiVoiceConfig.STYLE_CASUAL,
        model: String = GeminiVoiceConfig.TEXT_TRANSLATE_MODEL,
    ): String {
        val genConfig = JsonObject().apply {
            addProperty("thinking_level", "minimal")
            addProperty("max_output_tokens", 512)
            addProperty("temperature", 0.2)
        }
        return JsonObject().apply {
            addProperty("model", model)
            addProperty("system_instruction", buildSystemInstruction(targetLanguageCode, style))
            addProperty("input", text)
            add("generation_config", genConfig)
            addProperty("store", false)
        }.toString()
    }

    /**
     * Extract translated text from a Gemini Interactions API response (or a `generateContent`
     * fallback payload if encountered). Returns blank string when no text block is present.
     */
    fun parseResponseText(json: String): String {
        val root = try {
            JsonParser.parseString(json).asJsonObject
        } catch (_: Exception) {
            return ""
        }
        // Primary v1beta Interactions API schema: steps[].content[].text
        val steps = root.get("steps")?.takeIf { it.isJsonArray }?.asJsonArray
        if (steps != null) {
            val sb = StringBuilder()
            for (stepEl in steps) {
                if (!stepEl.isJsonObject) continue
                val step = stepEl.asJsonObject
                val content = step.get("content")?.takeIf { it.isJsonArray }?.asJsonArray ?: continue
                for (blockEl in content) {
                    if (!blockEl.isJsonObject) continue
                    val block = blockEl.asJsonObject
                    val type = block.get("type")?.takeIf { !it.isJsonNull }?.asString
                    if (type == null || type == "text") {
                        val t = block.get("text")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                        if (t.isNotEmpty()) sb.append(t)
                    }
                }
            }
            val joined = sb.toString().trim()
            if (joined.isNotEmpty()) return joined
        }
        // Secondary compatibility: outputs[].text
        val outputs = root.get("outputs")?.takeIf { it.isJsonArray }?.asJsonArray
        if (outputs != null) {
            val sb = StringBuilder()
            for (outEl in outputs) {
                if (!outEl.isJsonObject) continue
                val out = outEl.asJsonObject
                val type = out.get("type")?.takeIf { !it.isJsonNull }?.asString
                if (type == null || type == "text") {
                    val t = out.get("text")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                    if (t.isNotEmpty()) sb.append(t)
                }
            }
            val joined = sb.toString().trim()
            if (joined.isNotEmpty()) return joined
        }
        // Fallback: candidates[0].content.parts[].text
        val candidates = root.get("candidates")?.takeIf { it.isJsonArray }?.asJsonArray
        if (candidates != null && candidates.size() > 0 && candidates[0].isJsonObject) {
            val parts = candidates[0].asJsonObject
                .get("content")?.takeIf { it.isJsonObject }?.asJsonObject
                ?.get("parts")?.takeIf { it.isJsonArray }?.asJsonArray
            if (parts != null) {
                val sb = StringBuilder()
                for (partEl in parts) {
                    if (!partEl.isJsonObject) continue
                    val t = partEl.asJsonObject.get("text")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                    if (t.isNotEmpty()) sb.append(t)
                }
                val joined = sb.toString().trim()
                if (joined.isNotEmpty()) return joined
            }
        }
        return ""
    }

    /**
     * Translate [text] into [targetLanguageCode] using [style] (`CASUAL` / `FORMAL`).
     * Throws [GeminiHttpException] on HTTP errors or [IOException] on network/empty failures.
     */
    fun translate(
        apiKey: String,
        text: String,
        targetLanguageCode: String,
        style: String = GeminiVoiceConfig.STYLE_CASUAL,
        model: String = GeminiVoiceConfig.TEXT_TRANSLATE_MODEL,
    ): String {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return ""
        val body = buildRequestBody(cleaned, targetLanguageCode, style, model)
            .toByteArray(StandardCharsets.UTF_8)
        val conn = (URL(ENDPOINT).openConnection() as HttpsURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("x-goog-api-key", apiKey)
            setFixedLengthStreamingMode(body.size)
        }
        return try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val payload = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw GeminiHttpException(code, "HTTP $code: ${payload.take(240)}")
            }
            parseResponseText(payload).ifEmpty {
                throw IOException("Empty translation response from Gemini")
            }
        } finally {
            conn.disconnect()
        }
    }
}
