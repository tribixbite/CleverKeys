package tribixbite.cleverkeys.customization

import tribixbite.cleverkeys.KeyValue
import tribixbite.cleverkeys.KeyboardData
import java.util.Locale

/**
 * The intents a layout's keys start (`label:intent:'json'`). A layout file can come from anybody
 * and a key shows only its label, so Layout Manager lists the intents a save would add and asks
 * first. Backup imports ask about the same keys ([tribixbite.cleverkeys.backup.ImportedIntents]).
 * Pure; pinned by `LayoutIntentsTest`.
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

    /** The intent definitions (JSON) [key] starts: itself, or as steps of a macro. */
    fun of(key: KeyValue): Set<String> = linkedSetOf<String>().also { collect(key, it) }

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
    fun inXml(xml: String): Set<String> = try {
        of(KeyboardData.load_string_exn(xml))
    } catch (e: Exception) {
        emptySet()
    }

    /**
     * One line saying what [json] starts: its name and every field that chooses the target, since
     * the name alone is whatever the file's author wrote (a service or a broadcast says so, neither
     * shows a screen), then the extras it sends (what a Termux
     * intent runs is in them). All of it is somebody else's text: each field has its own limit, so
     * a long name cannot push the target out of the line.
     */
    fun describe(json: String): String {
        val def = IntentDefinition.parseFromGson(json) ?: return shown(json, MAX_LINE)
        val extras = def.extras?.entries?.joinToString(", ") { (key, value) -> "$key=$value" }
        val kind = def.targetType.takeIf { it != IntentTargetType.ACTIVITY }?.name?.lowercase(Locale.ROOT)
        val target = listOf(kind, def.action, def.data, def.packageName, def.className, extras)
            .map { shown(it.orEmpty(), MAX_FIELD) }
        return (listOf(shown(def.name, MAX_NAME)) + target)
            .filter { it.isNotBlank() }.joinToString(" · ").ifEmpty { shown(json, MAX_LINE) }
    }

    /** [text] on one line of at most [max] characters, without characters that hide or reorder others. */
    private fun shown(text: String, max: Int): String {
        val clean = StringBuilder()
        for (c in text) {
            if (clean.length == max) return clean.dropLastWhile { it.isHighSurrogate() }.toString() + "…"
            when (c.category) {
                CharCategory.CONTROL, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR -> clean.append(' ')
                CharCategory.FORMAT, CharCategory.PRIVATE_USE, CharCategory.UNASSIGNED -> {}
                else -> clean.append(c)
            }
        }
        return clean.toString()
    }

    private const val MAX_LINE = 300
    private const val MAX_NAME = 60
    private const val MAX_FIELD = 120
}
