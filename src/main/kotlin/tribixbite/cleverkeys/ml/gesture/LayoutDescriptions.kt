package tribixbite.cleverkeys.ml.gesture

import tribixbite.cleverkeys.KeyValue
import tribixbite.cleverkeys.KeyboardData
import tribixbite.cleverkeys.swipe.KeyLetter

/**
 * Reads a [KeyboardData] into the [LayoutDescription] that [CollisionPrompts] builds subkey
 * prompts from: the running keyboard's own letters and north / north-east subkeys, instead of
 * the default layout's list in the F2 plan. Pinned by `LayoutDescriptionsTest`.
 */
object LayoutDescriptions {

    /** [KeyboardData.Key.keys] slots (`1 7 2 / 5 0 6 / 3 8 4`). */
    const val SLOT_NORTH = 7
    const val SLOT_NORTH_EAST = 2

    /**
     * @param customMapped whether the user mapped (letter, `n`|`ne`) to a custom action: such a
     *   slot types something other than the layout's subkey, so it gets no prompt
     */
    fun describe(
        layout: KeyboardData,
        customMapped: (letter: String, direction: String) -> Boolean = { _, _ -> false },
    ): LayoutDescription = describeRows(layout.name, layout.rows.map { it.keys }, customMapped)

    /** [describe] over bare rows of keys (top to bottom). */
    fun describeRows(
        name: String?,
        keyRows: List<List<KeyboardData.Key>>,
        customMapped: (letter: String, direction: String) -> Boolean = { _, _ -> false },
    ): LayoutDescription {
        val rows = keyRows.map { row ->
            row.mapNotNull { key ->
                val letter = KeyLetter.centreLetterOf(key.keys.getOrNull(0))?.toString() ?: return@mapNotNull null
                LayoutDescription.LayoutKey(
                    label = letter,
                    north = textOf(key.keys.getOrNull(SLOT_NORTH))?.takeUnless { customMapped(letter, "n") },
                    northEast = textOf(key.keys.getOrNull(SLOT_NORTH_EAST))?.takeUnless { customMapped(letter, "ne") },
                    hasSubkeys = (1 until key.keys.size).any { key.keys[it] != null },
                )
            }
        }.filter { it.isNotEmpty() }
        return LayoutDescription(name, rows)
    }

    /** The text a slot types, or null when it is empty or holds an action (arrow, modifier, ...). */
    fun textOf(kv: KeyValue?): String? = when (kv?.getKind()) {
        KeyValue.Kind.Char -> kv.getChar().toString()
        KeyValue.Kind.String -> kv.getString().ifEmpty { null }
        else -> null
    }
}
