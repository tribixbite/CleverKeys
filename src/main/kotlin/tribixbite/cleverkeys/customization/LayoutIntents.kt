package tribixbite.cleverkeys.customization

import tribixbite.cleverkeys.KeyValue
import tribixbite.cleverkeys.KeyboardData

/**
 * The intents a layout's keys start (`label:intent:'json'`). A layout file can come from anybody
 * and a key shows only its label, so Layout Manager lists the intents a save would add and asks
 * first. Pure; pinned by `LayoutIntentsTest`.
 */
internal object LayoutIntents {

    /** The intent definitions (JSON) of [layout]'s keys: every slot, macros and the modmap. */
    fun of(layout: KeyboardData): Set<String> {
        val found = linkedSetOf<String>()
        for (row in layout.rows) for (key in row.keys) {
            key.keys.forEach { collect(it, found) }
            collect(key.anticircle, found)
        }
        layout.modmap?.results()?.forEach { collect(it, found) }
        return found
    }

    private fun collect(key: KeyValue?, into: MutableSet<String>) {
        when (key?.getKind()) {
            KeyValue.Kind.Intent -> into += key.getIntentFormat().json
            KeyValue.Kind.Macro -> key.getMacro().forEach { collect(it, into) }
            else -> {}
        }
    }

    /** The intents of [xml] that [savedXml], the text the editor was opened with, does not have. */
    fun added(savedXml: String, xml: String): List<String> = (inXml(xml) - inXml(savedXml)).toList()

    /** A text that is not a layout has none: it cannot be saved either. */
    private fun inXml(xml: String): Set<String> = try {
        of(KeyboardData.load_string_exn(xml))
    } catch (e: Exception) {
        emptySet()
    }

    /**
     * One line saying what [json] starts: its name and every field that chooses the target, since
     * the name alone is whatever the file's author wrote.
     */
    fun describe(json: String): String {
        val def = IntentDefinition.parseFromGson(json) ?: return json.take(MAX_LINE)
        return listOfNotNull(def.name, def.action, def.data, def.packageName, def.className)
            .filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { json }.take(MAX_LINE)
    }

    private const val MAX_LINE = 300
}
