package tribixbite.cleverkeys.stt.gemini

import com.google.common.truth.Truth.assertThat
import com.google.gson.JsonParser
import org.junit.Test

class GeminiTextTranslatorTest {

    @Test
    fun buildRequestBody_setsModelThinkingMinimalAndSystemInstruction() {
        val raw = GeminiTextTranslator.buildRequestBody(
            text = "Saya nak makan nasi sekarang",
            targetLanguageCode = "id",
            style = GeminiVoiceConfig.STYLE_CASUAL,
        )
        val obj = JsonParser.parseString(raw).asJsonObject
        assertThat(obj.get("model").asString).isEqualTo(GeminiVoiceConfig.TEXT_TRANSLATE_MODEL)
        assertThat(obj.get("input").asString).isEqualTo("Saya nak makan nasi sekarang")
        assertThat(obj.get("store").asBoolean).isFalse()
        assertThat(obj.getAsJsonObject("generation_config").get("thinking_level").asString).isEqualTo("minimal")
        assertThat(obj.get("system_instruction").asString).contains("casual Indonesian")
        assertThat(obj.get("system_instruction").asString).contains("nggak")
    }

    @Test
    fun buildSystemInstruction_formalIndonesianUsesStandardRegister() {
        val instr = GeminiTextTranslator.buildSystemInstruction("id", GeminiVoiceConfig.STYLE_FORMAL)
        assertThat(instr).contains("formal Bahasa Indonesia")
        assertThat(instr).contains("KBBI")
        assertThat(instr).contains("mobil")
    }

    @Test
    fun parseResponseText_readsInteractionsStepsContent() {
        val json = """
            {
              "id": "int_123",
              "status": "completed",
              "steps": [
                {
                  "type": "model_output",
                  "content": [
                    { "type": "thought", "text": "internal" },
                    { "type": "text", "text": "Aku mau makan " },
                    { "type": "text", "text": "nasi sekarang." }
                  ]
                }
              ]
            }
        """.trimIndent()
        assertThat(GeminiTextTranslator.parseResponseText(json)).isEqualTo("Aku mau makan nasi sekarang.")
    }

    @Test
    fun parseResponseText_supportsOutputsFallbackAndCandidatesFallback() {
        val outputsJson = """
            { "outputs": [ { "type": "text", "text": "Saya ingin makan." } ] }
        """.trimIndent()
        assertThat(GeminiTextTranslator.parseResponseText(outputsJson)).isEqualTo("Saya ingin makan.")

        val candidatesJson = """
            { "candidates": [ { "content": { "parts": [ { "text": "Hello!" } ] } } ] }
        """.trimIndent()
        assertThat(GeminiTextTranslator.parseResponseText(candidatesJson)).isEqualTo("Hello!")
    }

    @Test
    fun parseResponseText_returnsEmptyOnMalformedJson() {
        assertThat(GeminiTextTranslator.parseResponseText("not json")).isEmpty()
    }
}
