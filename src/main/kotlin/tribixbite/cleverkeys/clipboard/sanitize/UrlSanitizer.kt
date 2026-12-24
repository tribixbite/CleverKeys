package tribixbite.cleverkeys.clipboard.sanitize

/**
 * Stateless URL sanitization engine. Pure JVM — no Android deps.
 *
 * Scans input text for HTTP/HTTPS URLs, runs each through the matching
 * providers in the ruleset, and returns the input with each URL replaced
 * in-place.
 *
 * Idempotency: process(process(s)) == process(s) for any input s.
 */
internal interface UrlSanitizer {
    fun process(text: String): String
}

/**
 * Decide whether the cleaned text should also replace the Android *system* clipboard.
 *
 * By default the sanitizer only rewrites CleverKeys' own clipboard history (the read path
 * in [tribixbite.cleverkeys.ClipboardHistoryService.addClip]); the system clipboard keeps
 * the original, so a normal long-press→Paste in another app still leaks trackers. When the
 * user enables "Also clean system clipboard", we push the cleaned form back via
 * `ClipboardManager.setPrimaryClip`.
 *
 * Returns the string to write, or `null` to leave the system clipboard untouched.
 *
 * Pure (no Android deps) so the gating logic is unit-testable. Two guards:
 *  - [enabled]: the opt-in toggle (`clipboard_sanitize_system_clipboard`).
 *  - [processed] != [original]: nothing was stripped → don't churn the clipboard. This is
 *    also what terminates the re-entrant listener loop: `setPrimaryClip` re-fires the
 *    clipboard-changed listener, but re-sanitizing an already-clean value is idempotent
 *    (`original == processed`), so the second pass returns null and stops.
 */
internal fun systemClipboardRewrite(original: String, processed: String, enabled: Boolean): String? =
    if (enabled && processed != original) processed else null

internal class RulesetUrlSanitizer(private val ruleset: Ruleset) : UrlSanitizer {

    private companion object {
        // Hand-rolled URL regex: HTTP/HTTPS only, until first whitespace or string end.
        // Pure JVM-compatible — does NOT depend on android.util.Patterns.
        // A double-quote is allowed *inside* the URL (real-world links like AliExpress put
        // literal `"` in params such as pdp_ext_f={"order":...}; excluding it truncated the
        // URL and left the rest unsanitized) but is excluded as the FINAL char, together with
        // trailing punctuation/brackets (.,;:!?) and `)`, so a quoted URL in prose still trims:
        // `(see https://x.com)` -> closing paren dropped; `"https://x.com"` -> closing quote dropped.
        private val URL_PATTERN: java.util.regex.Pattern = java.util.regex.Pattern.compile(
            "https?://[^\\s<>]+[^\\s<>\".,;:!?)]"
        )

        /** How often the providers are gone over for one URL: a link wrapped in 4 redirectors. */
        private const val MAX_PASSES = 5
    }

    // Per-provider compiled rule patterns, fixed at construction.
    // ClearURLs `rules` entries are regex source strings (e.g. `(?:%3F)?spm`,
    // `utm(?:_[a-z_]*)?`), not literal param names. Each is compiled as anchored
    // case-insensitive regex matching the full param key. Malformed patterns
    // are dropped per-rule (mapNotNull) so one bad entry doesn't kill a provider.
    private val compiledRules: Map<Provider, List<Regex>> =
        ruleset.providers.values.associateWith { p ->
            p.rules.mapNotNull {
                try { Regex("^(?:$it)$", RegexOption.IGNORE_CASE) } catch (_: Exception) { null }
            }
        }

    override fun process(text: String): String {
        if (ruleset.providers.isEmpty() || text.isEmpty()) return text

        // One java.util.regex.Matcher over the whole clip, walked with an explicit find loop.
        // Kotlin's lambda form of Regex.replace advances through MatchResult's next match, which
        // builds a NEW Matcher over the whole input for every match; on ART each one is ICU4C with its
        // own native copy of the input, freed only when the GC runs its cleaner (CLAUDE.md
        // "Kotlin Regex and native memory on ART", a471782fd). A large clip with many links held
        // one native copy of the clip per link. Output is identical: each match is replaced by
        // its sanitized form and the text between matches is copied verbatim.
        val matcher = URL_PATTERN.matcher(text)
        if (!matcher.find()) return text
        val out = StringBuilder(text.length)
        var copiedUpTo = 0
        do {
            out.append(text, copiedUpTo, matcher.start())
            out.append(sanitizeOne(matcher.group()))
            copiedUpTo = matcher.end()
        } while (matcher.find())
        out.append(text, copiedUpTo, text.length)
        return out.toString()
    }

    /**
     * Clean one URL. A redirection puts another URL in its place, one that providers earlier in the
     * ruleset (globalRules' `utm_*` is the 10th of the 207 shipped, most redirectors come after it)
     * have not seen, so the providers are gone over again until no redirection applies, at most
     * [MAX_PASSES] times. Without that a wrapped link kept its target's trackers, and cleaning the
     * result again changed it.
     */
    private fun sanitizeOne(url: String): String {
        var current = url
        // A rewrite to a template is applied once per URL: its result may match its own pattern
        // (a custom "open through a proxy" rule) and would be wrapped again on every pass. An
        // unwrapped target is a part of the URL it came from, so that kind always comes to an end.
        val templatesUsed = HashSet<RedirectionRule>()

        for (pass in 1..MAX_PASSES) {
            var redirected = false

            // Iterate providers in declaration order. Each matching provider applies its full rule
            // set; we don't break — multiple providers can chain (matches ClearURLs upstream).
            for (provider in ruleset.providers.values) {
                if (!provider.urlPattern.containsMatchIn(current)) continue
                if (provider.exceptions.any { it.containsMatchIn(current) }) continue
                if (provider.completeProvider) continue   // explicit disable

                // Apply redirections first (host swap / chained redirect bypass)
                for (redir in provider.redirections) {
                    if (redir in templatesUsed) continue
                    val target = redirect(current, redir) ?: continue
                    if (redir.replacement != null) templatesUsed += redir
                    if (target != current) redirected = true
                    current = target
                }

                // Apply rawRules (regex strip from URL string)
                for (raw in provider.rawRules) {
                    current = raw.replace(current, "")
                }

                // Apply rules (regex-based query-param strip)
                val rulePatterns = compiledRules[provider] ?: emptyList()
                current = stripQueryParams(current, rulePatterns)
            }

            if (!redirected) break
        }

        return current
    }

    /** What [rule] makes of [url]; null when its pattern does not match or its template cannot run. */
    private fun redirect(url: String, rule: RedirectionRule): String? {
        val match = rule.pattern.find(url) ?: return null
        if (rule.replacement != null) {
            // Our extension: explicit replacement template. RulesetParser drops templates the regex
            // engine refuses; one that still fails must not take the keyboard down over a copy.
            return try {
                rule.pattern.replaceFirst(url, rule.replacement)
            } catch (_: Exception) {
                null
            }
        }
        // Upstream: group(1) is the new URL. The bundled rules capture percent-ENCODED targets
        // (e.g. facebook `u=(https?%3A%2F%2F[^&]*)`), so mirror upstream ClearURLs' decodeURL:
        // percent-decode until stable.
        return match.groupValues.getOrNull(1)?.takeIf { it.isNotEmpty() }?.let { percentDecodeUntilStable(it) }
    }

    /**
     * Percent-decode a captured redirect target until it stops changing, mirroring
     * upstream ClearURLs' decodeURL loop (which handles doubly-encoded wrappers).
     *
     * Differences from a bare URLDecoder.decode call, both deliberate:
     *  - `+` is pre-escaped to `%2B` each pass so literal plus signs survive
     *    (URLDecoder implements form-decoding, `+`→space; upstream uses
     *    decodeURIComponent, which leaves `+` alone).
     *  - Any malformed escape (e.g. `%zz`) aborts decoding and returns the raw
     *    capture verbatim — never throw on hostile clipboard content.
     */
    private fun percentDecodeUntilStable(captured: String): String {
        var current = captured
        return try {
            // Bounded: each decode strictly shrinks or reaches a fixpoint; the cap
            // guards pathological inputs where shrinkage could loop many times.
            repeat(5) {
                val decoded = java.net.URLDecoder.decode(current.replace("+", "%2B"), "UTF-8")
                if (decoded == current) return current
                current = decoded
            }
            current
        } catch (_: Exception) {
            captured
        }
    }

    private fun stripQueryParams(url: String, rulePatterns: List<Regex>): String {
        if (rulePatterns.isEmpty()) return url
        val qIdx = url.indexOf('?')
        if (qIdx < 0) return url

        // Split off the fragment (#anchor) — preserve verbatim.
        val fragIdx = url.indexOf('#', startIndex = qIdx)
        val fragment = if (fragIdx >= 0) url.substring(fragIdx) else ""
        val pathAndQuery = if (fragIdx >= 0) url.substring(0, fragIdx) else url

        val base = pathAndQuery.substring(0, qIdx)
        val query = pathAndQuery.substring(qIdx + 1)

        val keptParams = query.split('&').filter { kv ->
            val key = kv.substringBefore('=')
            key.isNotEmpty() && rulePatterns.none { it.matches(key) }
        }

        return when {
            keptParams.isEmpty() -> base + fragment
            else -> base + "?" + keptParams.joinToString("&") + fragment
        }
    }
}
