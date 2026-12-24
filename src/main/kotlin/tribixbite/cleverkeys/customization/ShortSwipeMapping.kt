package tribixbite.cleverkeys.customization

import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Represents a single short swipe mapping for a key in a specific direction.
 *
 * @property keyCode The key identifier (lowercase letter, e.g., "a", "b", or special keys like "space")
 * @property direction The swipe direction this mapping applies to
 * @property displayText The text shown on the key's sub-label (max 4 characters for display)
 * @property actionType The type of action to execute
 * @property actionValue The action data (text content, command name, key event code, or
 *     [SimpleDateFormat] pattern for [ActionType.TIMESTAMP])
 * @property useKeyFont Whether to render displayText with the special keyboard icon font
 */
data class ShortSwipeMapping(
    val keyCode: String,
    val direction: SwipeDirection,
    val displayText: String,
    val actionType: ActionType,
    val actionValue: String,
    val useKeyFont: Boolean = false
) {
    init {
        require(keyCode.isNotEmpty()) { "keyCode cannot be empty" }
        require(displayText.length <= MAX_DISPLAY_LENGTH) {
            "displayText must be at most $MAX_DISPLAY_LENGTH characters"
        }
        require(actionValue.length <= MAX_ACTION_LENGTH) {
            "actionValue must be at most $MAX_ACTION_LENGTH characters"
        }
        // For TIMESTAMP, validate the actionValue is a parseable SimpleDateFormat pattern.
        // SimpleDateFormat constructor throws IllegalArgumentException for malformed patterns
        // (e.g. unclosed quotes "abc'") but accepts unknown pattern letters as literals.
        if (actionType == ActionType.TIMESTAMP) {
            require(actionValue.isNotBlank()) { "TIMESTAMP actionValue (pattern) cannot be blank" }
            require(isValidTimestampPattern(actionValue)) {
                "TIMESTAMP actionValue must be a valid SimpleDateFormat pattern: '$actionValue'"
            }
        }
        if (actionType == ActionType.TEMPLATE) {
            require(DynamicTemplate.isValid(actionValue)) { "Invalid template" }
        }
        // Note: We no longer validate command names here because we support two systems:
        // 1. CommandRegistry (camelCase names like "selectAll") - new system with 143+ commands
        // 2. AvailableCommand enum (SCREAMING_SNAKE like "SELECT_ALL") - legacy system
        // The executor handles both naming conventions
    }

    companion object {
        /** Maximum characters for display text on key sub-label */
        const val MAX_DISPLAY_LENGTH = 4

        /** Maximum characters for action value (text input or serialized intent) */
        const val MAX_ACTION_LENGTH = 4096

        /**
         * The `removed` placeholder command (CommandRegistry "REMOVED/PLACEHOLDER KEYS"). A
         * mapping to it blanks its slot: it hides the layout's default subkey there (#171) and
         * does nothing when swiped. The subkey popover treats such a slot as empty.
         */
        const val REMOVED_COMMAND = "removed"

        /** A mapping that blanks [direction] on [keyCode] — see [REMOVED_COMMAND]. */
        fun removal(keyCode: String, direction: SwipeDirection): ShortSwipeMapping = ShortSwipeMapping(
            keyCode = keyCode.lowercase(),
            direction = direction,
            displayText = "",
            actionType = ActionType.COMMAND,
            actionValue = REMOVED_COMMAND
        )

        /**
         * Validate that [pattern] is a parseable [SimpleDateFormat] pattern.
         *
         * SimpleDateFormat's constructor throws [IllegalArgumentException] for unknown
         * pattern letters and unterminated quotes — both cases we want to reject.
         *
         * @return true if pattern is non-blank and can be used to construct a
         *         [SimpleDateFormat] without throwing; false otherwise.
         */
        @JvmStatic
        fun isValidTimestampPattern(pattern: String): Boolean {
            if (pattern.isBlank()) return false
            return try {
                SimpleDateFormat(pattern, Locale.getDefault())
                true
            } catch (_: IllegalArgumentException) {
                false
            } catch (_: NullPointerException) {
                // Defensive: shouldn't happen for non-null non-blank input
                false
            }
        }

        /**
         * Create a text input mapping.
         */
        fun textInput(
            keyCode: String,
            direction: SwipeDirection,
            displayText: String,
            text: String,
            useKeyFont: Boolean = false
        ): ShortSwipeMapping = ShortSwipeMapping(
            keyCode = keyCode.lowercase(),
            direction = direction,
            displayText = displayText.take(MAX_DISPLAY_LENGTH),
            actionType = ActionType.TEXT,
            actionValue = text.take(MAX_ACTION_LENGTH),
            useKeyFont = useKeyFont
        )

        /**
         * Create a command mapping.
         */
        fun command(
            keyCode: String,
            direction: SwipeDirection,
            displayText: String,
            command: AvailableCommand,
            useKeyFont: Boolean = false
        ): ShortSwipeMapping = ShortSwipeMapping(
            keyCode = keyCode.lowercase(),
            direction = direction,
            displayText = displayText.take(MAX_DISPLAY_LENGTH),
            actionType = ActionType.COMMAND,
            actionValue = command.name,
            useKeyFont = useKeyFont
        )

        /**
         * Create a key event mapping.
         */
        fun keyEvent(
            keyCode: String,
            direction: SwipeDirection,
            displayText: String,
            keyEventCode: Int,
            useKeyFont: Boolean = false
        ): ShortSwipeMapping = ShortSwipeMapping(
            keyCode = keyCode.lowercase(),
            direction = direction,
            displayText = displayText.take(MAX_DISPLAY_LENGTH),
            actionType = ActionType.KEY_EVENT,
            actionValue = keyEventCode.toString(),
            useKeyFont = useKeyFont
        )

        /**
         * Create an intent mapping.
         *
         * @throws IllegalArgumentException if [intentJson] is longer than [MAX_ACTION_LENGTH]: cut
         *         short it would no longer parse, and the swipe would do nothing.
         */
        fun intent(
            keyCode: String,
            direction: SwipeDirection,
            displayText: String,
            intentJson: String,
            useKeyFont: Boolean = false
        ): ShortSwipeMapping = ShortSwipeMapping(
            keyCode = keyCode.lowercase(),
            direction = direction,
            displayText = displayText.take(MAX_DISPLAY_LENGTH),
            actionType = ActionType.INTENT,
            actionValue = intentJson,
            useKeyFont = useKeyFont
        )

        /**
         * Create a timestamp mapping.
         *
         * The [pattern] is a [SimpleDateFormat] pattern (e.g. "yyyy-MM-dd HH:mm").
         * At execution time, the current Date is formatted with [Locale.getDefault]
         * and the result is committed as text via InputConnection.
         *
         * @throws IllegalArgumentException if [pattern] is not a valid SimpleDateFormat
         *         pattern (constructor would throw).
         */
        fun timestamp(
            keyCode: String,
            direction: SwipeDirection,
            displayText: String,
            pattern: String,
            useKeyFont: Boolean = false
        ): ShortSwipeMapping = ShortSwipeMapping(
            keyCode = keyCode.lowercase(),
            direction = direction,
            displayText = displayText.take(MAX_DISPLAY_LENGTH),
            actionType = ActionType.TIMESTAMP,
            actionValue = pattern.take(MAX_ACTION_LENGTH),
            useKeyFont = useKeyFont
        )
    }

    /** Whether this mapping blanks its slot rather than doing something (see [REMOVED_COMMAND]). */
    val isRemoval: Boolean
        get() = actionType == ActionType.COMMAND && actionValue == REMOVED_COMMAND

    /**
     * Get the command if this is a COMMAND type mapping.
     */
    fun getCommand(): AvailableCommand? {
        return if (actionType == ActionType.COMMAND) {
            AvailableCommand.fromString(actionValue)
        } else null
    }

    /**
     * Get the key event code if this is a KEY_EVENT type mapping.
     */
    fun getKeyEventCode(): Int? {
        return if (actionType == ActionType.KEY_EVENT) {
            actionValue.toIntOrNull()
        } else null
    }

    /**
     * Get the IntentDefinition if this is an INTENT type mapping.
     * Uses null-safe parsing to handle Gson's constructor bypass.
     * @return Parsed IntentDefinition or null if parsing fails or wrong type.
     */
    fun getIntentDefinition(): IntentDefinition? {
        return if (actionType == ActionType.INTENT) {
            IntentDefinition.parseFromGson(actionValue)
        } else null
    }

    /**
     * Get the timestamp pattern if this is a TIMESTAMP type mapping.
     * Validation already happened in [init], so the pattern is guaranteed parseable.
     * @return The [SimpleDateFormat] pattern, or null if not a TIMESTAMP mapping.
     */
    fun getTimestampPattern(): String? {
        return if (actionType == ActionType.TIMESTAMP) actionValue else null
    }

    /**
     * Create a unique key for HashMap storage.
     * Format: "keyCode:direction" e.g., "a:NE"
     */
    fun toStorageKey(): String = "${ShortSwipeKeyCodes.canonical(keyCode)}:${direction.name}"

    /** This mapping stored under the runtime key code ([ShortSwipeKeyCodes.canonical]). */
    fun withCanonicalKeyCode(): ShortSwipeMapping {
        val code = ShortSwipeKeyCodes.canonical(keyCode)
        return if (code == keyCode) this else copy(keyCode = code)
    }
}

/**
 * Storage model for JSON serialization.
 * Groups mappings by key code for efficient storage format.
 */
data class ShortSwipeCustomizations(
    val version: Int = CURRENT_VERSION,
    val mappings: Map<String, Map<String, DirectionMapping>> = emptyMap()
) {
    /**
     * Convert to flat list of ShortSwipeMapping objects, leaving out entries this version cannot
     * use ([mappingOf]): one of them must not cost the user the others (audit 2026-12-24 M-43).
     */
    fun toMappingList(): List<ShortSwipeMapping> {
        // Gson fills these fields without the constructor, so a damaged file leaves nulls in them.
        val stored: Map<String, Map<String, DirectionMapping?>?>? = mappings
        return stored.orEmpty().flatMap { (keyCode, directions) ->
            directions.orEmpty().mapNotNull { (directionName, mapping) -> mappingOf(keyCode, directionName, mapping) }
        }
    }

    companion object {
        const val CURRENT_VERSION = 2

        /**
         * The mapping stored as [stored] for [keyCode] and [directionName], or null when this
         * version cannot use it: an unknown direction, a missing field, or a value
         * [ShortSwipeMapping] refuses (a label or action too long, an invalid pattern or template).
         */
        internal fun mappingOf(keyCode: String, directionName: String, stored: DirectionMapping?): ShortSwipeMapping? {
            val direction = SwipeDirection.entries.find { it.name == directionName } ?: return null
            // Declared non-null, but Gson leaves a field missing from the JSON null.
            val storedLabel: String? = stored?.displayText
            val storedType: String? = stored?.actionType
            val storedValue: String? = stored?.actionValue
            if (stored == null || storedLabel == null || storedType == null || storedValue == null) return null
            val actionType = ActionType.fromString(storedType)
            // A command's old default label (e.g. Private Copy's "🔒⎘") becomes its
            // current default; user-typed labels are kept as saved.
            val upgraded = if (actionType == ActionType.COMMAND) {
                CommandRegistry.upgradeLegacyDefaultLabel(storedValue, storedLabel, stored.useKeyFont)
            } else null
            return try {
                ShortSwipeMapping(
                    // A saved "\n" / " " / "A" loads under the runtime code (ShortSwipeKeyCodes).
                    keyCode = ShortSwipeKeyCodes.canonical(keyCode),
                    direction = direction,
                    displayText = upgraded?.displayText ?: storedLabel,
                    actionType = actionType,
                    actionValue = storedValue,
                    useKeyFont = upgraded?.useKeyFont ?: stored.useKeyFont
                )
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        /**
         * Convert from flat list to storage format.
         */
        fun fromMappingList(mappings: List<ShortSwipeMapping>): ShortSwipeCustomizations {
            val grouped = mappings.groupBy { ShortSwipeKeyCodes.canonical(it.keyCode) }
                .mapValues { (_, keyMappings) ->
                    keyMappings.associate { mapping ->
                        mapping.direction.name to DirectionMapping(
                            displayText = mapping.displayText,
                            actionType = mapping.actionType.name,
                            actionValue = mapping.actionValue,
                            useKeyFont = mapping.useKeyFont
                        )
                    }
                }
            return ShortSwipeCustomizations(mappings = grouped)
        }
    }
}

/**
 * JSON-friendly model for a single direction mapping.
 * @property displayText The text/icon to display
 * @property actionType The action type (TEXT, COMMAND, KEY_EVENT, INTENT)
 * @property actionValue The action value (text, command name, keycode, or JSON intent)
 * @property useKeyFont Whether to use the special keyboard icon font for displayText
 */
data class DirectionMapping(
    val displayText: String,
    val actionType: String,
    val actionValue: String,
    val useKeyFont: Boolean = false
)
