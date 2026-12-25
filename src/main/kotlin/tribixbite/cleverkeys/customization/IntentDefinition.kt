package tribixbite.cleverkeys.customization

import android.annotation.SuppressLint
import androidx.annotation.StringRes
import tribixbite.cleverkeys.R

/**
 * Definition of an intent to be executed.
 */
data class IntentDefinition(
    val name: String = "",
    val targetType: IntentTargetType = IntentTargetType.ACTIVITY,
    val action: String? = null,
    val data: String? = null, // URI
    val type: String? = null, // MIME type
    val packageName: String? = null,
    val className: String? = null,
    val extras: Map<String, String>? = null
) {
    /** This intent as the JSON a short swipe stores, or null when that is longer than [maxChars]. */
    fun serializedJsonOrNull(maxChars: Int = ShortSwipeMapping.MAX_ACTION_LENGTH): String? =
        toJson().takeIf { it.length <= maxChars }

    /** The JSON a short swipe stores for this intent. */
    fun toJson(): String = com.google.gson.Gson().toJson(this)

    companion object {
        /**
         * What marked an intent inside a text key before intents had a key kind of their own
         * ([tribixbite.cleverkeys.KeyValue.Kind.Intent]). Never saved or exported, and no longer
         * read: text starting with it is ordinary text, and the tests pin that it is only typed.
         */
        const val INTENT_PREFIX = "__intent__:"

        /**
         * Parse an IntentDefinition from JSON with null-safety.
         * Gson bypasses Kotlin constructors (uses Unsafe), so fields that are absent
         * in JSON become null rather than their Kotlin defaults. This method applies
         * fallback defaults for non-nullable fields.
         *
         * @return Parsed IntentDefinition with safe defaults, or null on parse failure.
         */
        fun parseFromGson(json: String): IntentDefinition? {
            return try {
                val raw = com.google.gson.Gson().fromJson(json, IntentDefinition::class.java)
                    ?: return null
                // Re-apply Kotlin defaults for fields Gson may have set to null
                IntentDefinition(
                    name = raw.name ?: "",
                    targetType = raw.targetType ?: IntentTargetType.ACTIVITY,
                    action = raw.action,
                    data = raw.data,
                    type = raw.type,
                    packageName = raw.packageName,
                    className = raw.className,
                    extras = raw.extras
                )
            } catch (e: Exception) {
                null
            }
        }

        /**
         * [value] as the type the receiving app reads for the extra [key]. Every extra is stored
         * as text and sent as a string, except the ones Termux's `RunCommandService` reads as a
         * string array or a boolean (a string there is ignored): its arguments are split at
         * commas, `\,` being a comma inside an argument, as `am --esa` writes them.
         */
        internal fun typedExtra(key: String, value: String): Any = when (key) {
            TERMUX_ARGUMENTS -> splitArguments(value)
            TERMUX_BACKGROUND, TERMUX_REPLACE_COMMAS -> value.trim().lowercase().toBooleanStrictOrNull() ?: value
            else -> value
        }

        private fun splitArguments(value: String): Array<String> =
            if (value.isEmpty()) emptyArray()
            else value.split(UNESCAPED_COMMA).map { it.replace("\\,", ",") }.toTypedArray()

        private val UNESCAPED_COMMA = Regex("""(?<!\\),""")

        /** The action Termux's `RunCommandService` answers, and the permission it asks its callers for. */
        internal const val TERMUX_RUN_COMMAND = "com.termux.RUN_COMMAND"
        internal const val TERMUX_PERMISSION = "com.termux.permission.RUN_COMMAND"

        private const val TERMUX_ARGUMENTS = "com.termux.RUN_COMMAND_ARGUMENTS"
        private const val TERMUX_BACKGROUND = "com.termux.RUN_COMMAND_BACKGROUND"
        private const val TERMUX_REPLACE_COMMAS =
            "com.termux.RUN_COMMAND_REPLACE_COMMA_ALTERNATIVE_CHARS_IN_ARGUMENTS"

        /**
         * Presets that run a Termux command. Not in [PRESET_ENTRIES]: Termux answers only an app
         * holding `com.termux.permission.RUN_COMMAND`, which this one does not request, so they can
         * only fail (audit H-29). To offer them once it does, append `+ TERMUX_PRESETS` to that list.
         */
        // The "/data/data/com.termux/files/usr/bin/echo" paths below are Termux's OWN
        // binary path (a foreign package), passed as the RUN_COMMAND_PATH extra to Termux's
        // RunCommandService. They are intentionally absolute Termux paths — NOT this app's
        // storage — so Context.getFilesDir() is inapplicable here.
        @SuppressLint("SdCardPath")
        internal val TERMUX_PRESETS: List<Preset> = listOf(
            // Termux background command (runs silently, no visible tab)
            Preset(
                R.string.intent_preset_termux_background,
                IntentDefinition(
                    name = "Termux Command (Background)",
                    targetType = IntentTargetType.SERVICE,
                    action = "com.termux.RUN_COMMAND",
                    packageName = "com.termux",
                    className = "com.termux.app.RunCommandService",
                    extras = mapOf(
                        "com.termux.RUN_COMMAND_PATH" to "/data/data/com.termux/files/usr/bin/echo",
                        "com.termux.RUN_COMMAND_ARGUMENTS" to "Hello from CleverKeys",
                        "com.termux.RUN_COMMAND_BACKGROUND" to "true",
                        // SESSION_ACTION=0 shows the terminal session tab (required when BACKGROUND=false)
                        // For background commands it's ignored, but included for documentation
                        "com.termux.RUN_COMMAND_SESSION_ACTION" to "0"
                    )
                )
            ),
            // Termux visible tab (opens terminal showing command output)
            Preset(
                R.string.intent_preset_termux_visible,
                IntentDefinition(
                    name = "Termux Tab (Visible)",
                    targetType = IntentTargetType.SERVICE,
                    action = "com.termux.RUN_COMMAND",
                    packageName = "com.termux",
                    className = "com.termux.app.RunCommandService",
                    extras = mapOf(
                        "com.termux.RUN_COMMAND_PATH" to "/data/data/com.termux/files/usr/bin/echo",
                        "com.termux.RUN_COMMAND_ARGUMENTS" to "Hello from CleverKeys",
                        "com.termux.RUN_COMMAND_BACKGROUND" to "false",
                        // SESSION_ACTION: 0=new tab, 1=new tab (switch), 2=attach to existing
                        "com.termux.RUN_COMMAND_SESSION_ACTION" to "0"
                    )
                )
            )
        )

        /**
         * Common intent presets for quick selection, each with its localized chip label.
         *
         * The preset's [IntentDefinition.name] stays the stable English identifier (tests and
         * logs refer to it); the editor shows [Preset.labelRes] and pre-fills the user-editable
         * name field with that localized label. Names already saved in a user's mappings are
         * never rewritten.
         */
        val PRESET_ENTRIES: List<Preset> = listOf(
            // Browser
            Preset(
                R.string.intent_preset_open_browser,
                IntentDefinition(
                    name = "Open Browser",
                    action = "android.intent.action.VIEW",
                    data = "https://google.com"
                )
            ),
            // Share text
            Preset(
                R.string.intent_preset_share_text,
                IntentDefinition(
                    name = "Share Text",
                    action = "android.intent.action.SEND",
                    type = "text/plain",
                    extras = mapOf("android.intent.extra.TEXT" to "")
                )
            ),
            // Dial phone
            Preset(
                R.string.intent_preset_dial_phone,
                IntentDefinition(
                    name = "Dial Phone",
                    action = "android.intent.action.DIAL",
                    data = "tel:"
                )
            ),
            // Send email
            Preset(
                R.string.intent_preset_send_email,
                IntentDefinition(
                    name = "Send Email",
                    action = "android.intent.action.SENDTO",
                    data = "mailto:"
                )
            ),
            // Open settings
            Preset(
                R.string.intent_preset_open_settings,
                IntentDefinition(
                    name = "Open Settings",
                    action = "android.settings.SETTINGS"
                )
            ),
            // Open Wi-Fi settings
            Preset(
                R.string.intent_preset_wifi_settings,
                IntentDefinition(
                    name = "Wi-Fi Settings",
                    action = "android.settings.WIFI_SETTINGS"
                )
            ),
            // Open Bluetooth settings
            Preset(
                R.string.intent_preset_bluetooth_settings,
                IntentDefinition(
                    name = "Bluetooth Settings",
                    action = "android.settings.BLUETOOTH_SETTINGS"
                )
            ),
            // Open camera
            Preset(
                R.string.intent_preset_open_camera,
                IntentDefinition(
                    name = "Open Camera",
                    action = "android.media.action.IMAGE_CAPTURE"
                )
            ),
            // Open maps location
            Preset(
                R.string.intent_preset_open_maps,
                IntentDefinition(
                    name = "Open Maps",
                    action = "android.intent.action.VIEW",
                    data = "geo:0,0?q="
                )
            ),
            // Search web
            Preset(
                R.string.intent_preset_web_search,
                IntentDefinition(
                    name = "Web Search",
                    action = "android.intent.action.WEB_SEARCH"
                )
            )
        )

        /** The preset intent definitions, in chip order. */
        val PRESETS: List<IntentDefinition> = PRESET_ENTRIES.map { it.definition }
    }

    /** One quick-selection preset: its localized chip label and the intent it fills in. */
    data class Preset(
        @StringRes val labelRes: Int,
        val definition: IntentDefinition
    )
}

/**
 * Type of intent target.
 */
enum class IntentTargetType {
    ACTIVITY,
    SERVICE,
    BROADCAST
}
