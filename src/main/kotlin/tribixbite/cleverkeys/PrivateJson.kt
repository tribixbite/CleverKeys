package tribixbite.cleverkeys

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.JsonSyntaxException
import org.json.JSONException
import org.json.JSONObject

/**
 * Reads JSON that holds the user's own text (clipboard history, personal words, swipes).
 *
 * A parser's exception quotes what it could not read: Android's `JSONException` puts the whole
 * value into its message, Gson the object or the path of names to it. Callers log these
 * exceptions, in release builds too, so the text reached logcat (pre-tag audit 2026-12-27, 3.2).
 * The exceptions thrown here keep their type and carry no input, neither message nor cause.
 */
internal object PrivateJson {

    /** [text] as an org.json object. */
    @Throws(JSONException::class)
    fun parse(text: String): JSONObject = withoutQuoting { JSONObject(text) }

    /** [text] as a Gson object. */
    @Throws(JsonParseException::class)
    fun parseGson(text: String): JsonObject {
        val root = try {
            JsonParser.parseString(text)
        } catch (e: JsonParseException) {
            throw JsonSyntaxException(UNREADABLE)
        }
        // Not `asJsonObject`: its failure message is the whole element.
        if (!root.isJsonObject) throw JsonSyntaxException(UNREADABLE)
        return root.asJsonObject
    }

    /** Runs [block], which reads values out of a parsed org.json object. */
    @Throws(JSONException::class)
    inline fun <T> withoutQuoting(block: () -> T): T = try {
        block()
    } catch (e: JSONException) {
        throw JSONException(UNREADABLE)
    }

    const val UNREADABLE = "The JSON cannot be read"
}
