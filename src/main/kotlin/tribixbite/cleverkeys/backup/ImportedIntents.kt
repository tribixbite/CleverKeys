package tribixbite.cleverkeys.backup

import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import tribixbite.cleverkeys.KeyValue
import tribixbite.cleverkeys.customization.ActionType
import tribixbite.cleverkeys.customization.CommandRouting
import tribixbite.cleverkeys.customization.IntentDefinition
import tribixbite.cleverkeys.customization.LayoutIntents
import tribixbite.cleverkeys.customization.ShortSwipeMapping
import tribixbite.cleverkeys.customization.StoredShortSwipes

/**
 * The intents (as JSON) that a backup's keys start and that no key on this phone starts yet, kept
 * by where the file has them, because the user can leave a setting or the short swipes out.
 *
 * Every source is read by the code that reads it when the keyboard runs, down to
 * [IntentDefinition.parseFromGson]: what that code cannot use starts nothing, so it is not here,
 * and what it can use is. Restoring what the phone already has finds nothing new.
 *
 * The file is searched on the first [written], which parses every layout in it: call that off the
 * main thread.
 *
 * Pure; pinned by `ImportedIntentsTest`.
 */
data class ImportedIntents private constructor(
    /** The key sources of the file, by setting. */
    private val filePreferences: Map<String, String>,
    private val fileShortSwipes: String?,
    private val phonePreferences: Map<String, String>,
    private val phoneShortSwipes: String?,
) {
    private class Found(val byPreference: Map<String, List<String>>, val byShortSwipe: List<String>)

    private val found by lazy {
        val installed = phonePreferences.flatMap { (key, value) -> inPreference(key, value) }
            .plus(inShortSwipes(phoneShortSwipes))
            .mapNotNullTo(HashSet(), IntentDefinition::parseFromGson)
        fun added(intents: Collection<String>): List<String> =
            intents.filter { json -> IntentDefinition.parseFromGson(json)?.let { it !in installed } ?: false }

        Found(
            byPreference = filePreferences.mapValues { (key, value) -> added(inPreference(key, value)) },
            byShortSwipe = added(inShortSwipes(fileShortSwipes)),
        )
    }

    /**
     * The intents an import with these choices installs, each once. Merge and Replace write the
     * same short swipes of the file; they differ in what they keep of the phone's.
     */
    fun written(excludedKeys: Set<String>, shortSwipeMode: ShortSwipeImportMode): List<String> {
        val fromPreferences = found.byPreference.filterKeys { it !in excludedKeys }.values.flatten()
        val fromShortSwipes = if (shortSwipeMode == ShortSwipeImportMode.SKIP) emptyList() else found.byShortSwipe
        return (fromPreferences + fromShortSwipes).distinctBy(IntentDefinition::parseFromGson)
    }

    companion object {
        val NONE = ImportedIntents(emptyMap(), null, emptyMap(), null)

        private const val LAYOUTS = "layouts"
        private const val EXTRA_KEYS = "custom_extra_keys"

        /**
         * The one custom layout (XML) of configs before the layout list. On a new phone, where the
         * keyboard has not run yet, `Config.migrate` still makes a layout of it after the import.
         */
        private const val OLD_CUSTOM_LAYOUT = "custom_layout"

        private val SOURCES = listOf(LAYOUTS, EXTRA_KEYS, OLD_CUSTOM_LAYOUT)

        /**
         * @param changes the settings the import would write
         * @param shortSwipes the file's short swipes, null when it has none
         * @param currentPrefs this phone's settings
         * @param currentShortSwipes this phone's short swipes; when they could not be read (null),
         *   the file's all count as new
         */
        fun find(
            changes: List<SettingsChange>,
            shortSwipes: String?,
            currentPrefs: Map<String, Any?>,
            currentShortSwipes: String?,
        ) = ImportedIntents(
            filePreferences = changes.filter { it.key in SOURCES }.mapNotNull { change ->
                when (val value = change.proposed) {
                    is PrefValue.JsonBlob -> change.key to value.raw
                    is PrefValue.Str -> change.key to value.v
                    else -> null
                }
            }.toMap(),
            fileShortSwipes = shortSwipes,
            phonePreferences = SOURCES.mapNotNull { key -> (currentPrefs[key] as? String)?.let { key to it } }.toMap(),
            phoneShortSwipes = currentShortSwipes,
        )

        private fun inPreference(key: String, raw: String): Set<String> {
            if (key == OLD_CUSTOM_LAYOUT) return LayoutIntents.inXml(raw)
            val entries = try {
                JsonParser.parseString(raw).takeIf { it.isJsonArray }?.asJsonArray ?: return emptySet()
            } catch (e: JsonParseException) {
                return emptySet()
            }
            return entries.flatMapTo(LinkedHashSet()) { entry ->
                when (key) {
                    LAYOUTS -> customLayoutXml(entry)?.let(LayoutIntents::inXml).orEmpty()
                    EXTRA_KEYS -> string(entry)?.let { LayoutIntents.of(KeyValue.getKeyByName(it)) }.orEmpty()
                    else -> emptySet()
                }
            }
        }

        /** The XML of a custom entry of the layout list. The other kinds name the app's own layouts. */
        private fun customLayoutXml(entry: JsonElement): String? {
            if (!entry.isJsonObject) return null
            val layout = entry.asJsonObject
            return if (string(layout.get("kind")) == "custom") string(layout.get("xml")) else null
        }

        private fun string(e: JsonElement?): String? =
            e?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

        private fun inShortSwipes(json: String?): Set<String> =
            json?.let { StoredShortSwipes.parse(it).mappings }.orEmpty().flatMapTo(LinkedHashSet(), ::startedBy)

        /** An intent action, or a command that is a key definition: that is pressed as the key. */
        private fun startedBy(mapping: ShortSwipeMapping): Set<String> =
            if (mapping.actionType == ActionType.INTENT) setOf(mapping.actionValue)
            else CommandRouting.keyPipelineValue(mapping)?.let { LayoutIntents.of(it) }.orEmpty()
    }
}
