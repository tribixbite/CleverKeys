package tribixbite.cleverkeys.clipboard.sanitize

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive

/**
 * Pure JSON → Ruleset parser. ClearURLs format with our RedirectionRule
 * extension. No Android deps; suitable for pure JVM tests.
 *
 * Parsing rules (matches ClearURLs upstream behavior):
 *   - Missing field → use Provider's default (empty list / false)
 *   - Field present but malformed → skip just that entry, continue with rest
 *   - Top-level `providers` key MUST be present
 *   - "globalRules" treated as a normal provider entry (not a separate field)
 */
object RulesetParser {

    internal fun fromJson(jsonString: String): Ruleset {
        val root = JsonParser.parseString(jsonString).asJsonObject
        val providersObj = root.get("providers") as? JsonObject
            ?: return Ruleset(emptyMap())

        val out = LinkedHashMap<String, Provider>()
        for ((name, providerEl) in providersObj.entrySet()) {
            if (!providerEl.isJsonObject) continue
            val p = parseProvider(providerEl.asJsonObject) ?: continue
            out[name] = p
        }
        return Ruleset(out)
    }

    /**
     * This element's text when it is a string, number or boolean (a rule written `123` is the
     * parameter "123"); null when absent, JSON null, an object or an array, whose Gson accessors throw.
     */
    private fun JsonElement?.textOrNull(): String? = (this as? JsonPrimitive)?.asString

    /** The elements of the array [key]; none when it is absent, JSON null or no array. */
    private fun JsonObject.elements(key: String): Iterable<JsonElement> = get(key) as? JsonArray ?: emptyList()

    private fun parseProvider(obj: JsonObject): Provider? {
        val urlPatternStr = obj.get("urlPattern").textOrNull() ?: return null
        val urlPattern = try { Regex(urlPatternStr, RegexOption.IGNORE_CASE) }
            // Malformed urlPattern regex — drop entire provider; no useful matching possible.
            catch (_: Exception) { return null }

        val rules = obj.elements("rules").mapNotNull { it.textOrNull() }

        val rawRules = obj.elements("rawRules").mapNotNull {
            // Malformed rawRule regex — drop just this entry, keep the rest of the provider.
            try { it.textOrNull()?.let(::Regex) } catch (_: Exception) { null }
        }

        val redirections = obj.elements("redirections").mapNotNull {
            // Two encodings allowed: bare string (upstream) or {pattern, replacement}.
            when {
                it.isJsonPrimitive && it.asJsonPrimitive.isString ->
                    parseRedirection(it.asString, replacement = null)
                it.isJsonObject -> {
                    val redirObj = it.asJsonObject
                    parseRedirection(
                        pattern = redirObj.get("pattern").textOrNull() ?: return@mapNotNull null,
                        replacement = redirObj.get("replacement").textOrNull(),
                    )
                }
                else -> null
            }
        }

        val exceptions = obj.elements("exceptions").mapNotNull {
            // Malformed exception regex — drop just this entry, keep the rest of the provider.
            try { it.textOrNull()?.let { p -> Regex(p, RegexOption.IGNORE_CASE) } } catch (_: Exception) { null }
        }

        val completeProvider = (obj.get("completeProvider") as? JsonPrimitive)?.asBoolean ?: false

        return Provider(urlPattern, rules, rawRules, redirections, exceptions, completeProvider)
    }

    private fun parseRedirection(pattern: String, replacement: String?): RedirectionRule? {
        // Malformed redirection pattern — drop the rule, caller filters via mapNotNull.
        val regex = try { Regex(pattern, RegexOption.IGNORE_CASE) } catch (_: Exception) { return null }
        if (replacement != null && !isUsableTemplate(pattern, replacement)) return null
        return RedirectionRule(regex, replacement)
    }

    /**
     * Whether [replacement] is a template the regex engine accepts for [pattern]: a `$2` without a
     * second group, a bare `$` or a trailing backslash throws, but only once a URL matches. The
     * engine itself decides (its rules differ between platforms): the pattern gets an empty
     * alternative, so it matches the empty text and the template is run with every group unset.
     */
    private fun isUsableTemplate(pattern: String, replacement: String): Boolean = try {
        Regex("$pattern|").replaceFirst("", replacement)
        true
    } catch (_: Exception) {
        false
    }

    /**
     * Per-provider, field-level overlay. New providers in `overlay` are added
     * as-is; existing providers have their list fields appended.
     * `completeProvider: true` from overlay can disable a base provider; once
     * `true`, never reverts to false.
     */
    internal fun merge(base: Ruleset, overlay: Ruleset): Ruleset {
        val out = LinkedHashMap(base.providers)
        for ((name, op) in overlay.providers) {
            val bp = out[name]
            if (bp == null) {
                out[name] = op
                continue
            }
            out[name] = bp.copy(
                rules = bp.rules + op.rules,
                rawRules = bp.rawRules + op.rawRules,
                redirections = bp.redirections + op.redirections,
                exceptions = bp.exceptions + op.exceptions,
                completeProvider = bp.completeProvider || op.completeProvider,
                // urlPattern: overlay wins if its raw pattern was not the wildcard sentinel
                // (Regex equality is identity-only, so we compare via toString).
                urlPattern = if (op.urlPattern.pattern != bp.urlPattern.pattern)
                    op.urlPattern else bp.urlPattern,
            )
        }
        return Ruleset(out)
    }
}
