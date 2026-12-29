package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.google.gson.JsonParseException
import org.json.JSONException
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File

/** Failures of reading the user's JSON carry none of it (pre-tag audit 2026-12-27, 3.2). */
class PrivateJsonTest {

    private fun assertQuotesNothing(e: Throwable) {
        assertThat(e).hasMessageThat().isEqualTo(PrivateJson.UNREADABLE)
        assertThat(e.cause).isNull()
    }

    @Test
    fun aFailedParseQuotesNothing() {
        for (text in listOf("hunter2", """{"hunter2" "x"}""", """["hunter2"]""", "")) {
            assertQuotesNothing(assertThrows(JSONException::class.java) { PrivateJson.parse(text) })
            assertQuotesNothing(assertThrows(JsonParseException::class.java) { PrivateJson.parseGson(text) })
        }
    }

    @Test
    fun aValueOfTheWrongTypeIsNotQuoted() {
        val json = PrivateJson.parse("""{"active_entries":["hunter2"]}""")
        assertQuotesNothing(assertThrows(JSONException::class.java) {
            PrivateJson.withoutQuoting { json.getJSONArray("active_entries").getJSONObject(0) }
        })
    }

    @Test
    fun readableJsonIsRead() {
        assertThat(PrivateJson.parse("""{"a":1}""").getInt("a")).isEqualTo(1)
        assertThat(PrivateJson.parseGson("""{"a":1}""").get("a").asInt).isEqualTo(1)
    }

    /** The files that read the user's words, clipboard and swipes go through [PrivateJson]. */
    @Test
    fun theReadersOfUserTextUseIt() {
        for (path in listOf(
            "BackupRestoreManager", "swipe/CtcEngineAdapter", "swipe/GeometricEngineAdapter",
            "UserDictionaryObserver", "backup/DictImportPlanBuilder",
        )) {
            val source = File("src/main/kotlin/tribixbite/cleverkeys/$path.kt").readText()
            assertWithMessage("$path parses with JSONObject(text) itself")
                .that(Regex("""(?<![.\w])(org\.json\.)?JSONObject\([^)]""").containsMatchIn(source)).isFalse()
        }
        val store = File("src/main/kotlin/tribixbite/cleverkeys/ml/SwipeMLDataStore.kt").readText()
        assertThat(store).doesNotContain("SwipeMLData(JSONObject(")
        val predictor = File("src/main/kotlin/tribixbite/cleverkeys/WordPredictor.kt").readText()
        assertThat(predictor).doesNotContain("val jsonObj = JSONObject(customWordsJson)")
    }

    /** Not even the length of a password belongs in the log (pre-tag audit 2026-12-27, 3.6). */
    @Test
    fun theSuggestionBarDoesNotLogThePasswordsLength() {
        val bar = File("src/main/kotlin/tribixbite/cleverkeys/SuggestionBar.kt").readLines()
        assertThat(bar.filter { "Log." in it && "currentPasswordText" in it }).isEmpty()
    }
}
