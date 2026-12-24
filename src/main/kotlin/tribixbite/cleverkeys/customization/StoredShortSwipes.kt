package tribixbite.cleverkeys.customization

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser

/**
 * The stored short-swipe file read entry by entry, so that one damaged entry costs neither the
 * user's other mappings nor its own data (audit 2026-12-24 M-43: the file was decoded as one
 * object, a single bad entry failed the whole load, and the next edit then wrote a file holding
 * only itself). Pure JVM; [ShortSwipeCustomizationManager] does the file work.
 *
 * @property mappings the entries that can be used.
 * @property unusable the entries that cannot, as stored.
 * @property complete false when part of the text is in neither list (not JSON, or a shape without
 *   entries), so saving [mappings] and [unusable] would lose something.
 */
internal class StoredShortSwipes private constructor(
    val mappings: List<ShortSwipeMapping>,
    val unusable: List<Unusable>,
    val complete: Boolean,
) {
    /** One entry kept as stored: [json] at `mappings[keyCode][direction]`. */
    class Unusable(val keyCode: String, val direction: String, val json: JsonElement) {
        /** The slot it stands in, in [ShortSwipeMapping.toStorageKey]'s terms. */
        val storageKey: String get() = "${ShortSwipeKeyCodes.canonical(keyCode)}:$direction"
    }

    companion object {
        private const val MAPPINGS = "mappings"
        private val gson = Gson()

        fun parse(text: String): StoredShortSwipes {
            // An empty file holds nothing to lose.
            if (text.isBlank()) return StoredShortSwipes(emptyList(), emptyList(), complete = true)
            val root = try {
                JsonParser.parseString(text)
            } catch (_: JsonParseException) {
                null
            }
            val byKey = (root as? JsonObject)?.get(MAPPINGS) as? JsonObject
                ?: return StoredShortSwipes(emptyList(), emptyList(), complete = false)
            // By slot: "A" and "a" are one key at run time, the later entry wins.
            val usable = LinkedHashMap<String, ShortSwipeMapping>()
            val unusable = ArrayList<Unusable>()
            var complete = true
            for ((keyCode, byDirection) in byKey.entrySet()) {
                if (byDirection !is JsonObject) {
                    complete = false
                    continue
                }
                for ((direction, json) in byDirection.entrySet()) {
                    val mapping = ShortSwipeCustomizations.mappingOf(keyCode, direction, decode(json))
                    if (mapping != null) usable[mapping.toStorageKey()] = mapping
                    else unusable += Unusable(keyCode, direction, json)
                }
            }
            return StoredShortSwipes(usable.values.toList(), unusable, complete)
        }

        private fun decode(json: JsonElement): DirectionMapping? = try {
            gson.fromJson(json, DirectionMapping::class.java)
        } catch (_: JsonParseException) {
            null
        }

        /** [customizations] (a serialized [ShortSwipeCustomizations]) with [unusable] put back in place. */
        fun withUnusable(customizations: JsonElement, unusable: List<Unusable>): JsonElement {
            val byKey = customizations.asJsonObject.getAsJsonObject(MAPPINGS)
            for (entry in unusable) {
                val byDirection = byKey.getAsJsonObject(entry.keyCode)
                    ?: JsonObject().also { byKey.add(entry.keyCode, it) }
                byDirection.add(entry.direction, entry.json)
            }
            return customizations
        }
    }
}
