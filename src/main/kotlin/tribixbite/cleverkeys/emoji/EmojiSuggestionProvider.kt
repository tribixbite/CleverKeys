package tribixbite.cleverkeys

/**
 * Lightweight emoji suggestion lookup for the suggestion bar.
 *
 * Uses a fast built-in everyday Malay + English word map (zero I/O, zero startup memory cost,
 * curated best match first), and falls back to [EmojiKeywordIndex] when it is already loaded
 * (skipping ASCII kaomoji like `XD` or `(◕‿◕)`).
 */
object EmojiSuggestionProvider {

    /** SharedPreferences key for showing emoji chips inside the suggestion bar. */
    const val PREF_EMOJI_SUGGESTIONS = "suggestion_bar_emoji_suggestions"

    /** Default enabled so users see matching emojis immediately. */
    const val DEFAULT_ENABLED = true

    /** Maximum emoji chips inserted into a suggestion list (keeps word chips roomy). */
    const val MAX_EMOJI_SUGGESTIONS = 2

    /** 0-based insertion index for emoji suggestions (2 = column 3, visible without scrolling). */
    const val EMOJI_COLUMN_INDEX = 2

    private val BUILT_IN_MAP: Map<String, List<String>> = mapOf(
        // Greetings & polite phrases
        "hai" to listOf("👋", "😊"),
        "hi" to listOf("👋", "😊"),
        "hello" to listOf("👋", "😊"),
        "helo" to listOf("👋", "😊"),
        "salam" to listOf("🙏", "😊"),
        "assalamualaikum" to listOf("🙏", "✨"),
        "waalaikumussalam" to listOf("🙏", "✨"),
        "bye" to listOf("👋", "😊"),
        "terima" to listOf("🙏", "😊"),
        "kasih" to listOf("🙏", "❤️"),
        "tq" to listOf("🙏", "😊"),
        "thanks" to listOf("🙏", "😊"),
        "thank" to listOf("🙏", "😊"),
        "tahniah" to listOf("🎉", "👏"),
        "congrats" to listOf("🎉", "👏"),
        "maaf" to listOf("🙏", "😔"),
        "sorry" to listOf("🙏", "😔"),
        "amin" to listOf("🤲", "🙏"),
        "alhamdulillah" to listOf("🤲", "🙏"),
        "syukur" to listOf("🤲", "🙏"),
        "insyaallah" to listOf("🤲", "✨"),
        "masyaallah" to listOf("✨", "🤲"),
        "doa" to listOf("🤲", "🙏"),
        "solat" to listOf("🕌", "🤲"),

        // Feelings & reactions
        "gembira" to listOf("😀", "😄"),
        "seronok" to listOf("😄", "🎉"),
        "happy" to listOf("😀", "😄"),
        "senyum" to listOf("😊", "🙂"),
        "smile" to listOf("😊", "🙂"),
        "ketawa" to listOf("😂", "🤣"),
        "gelak" to listOf("😂", "🤣"),
        "lawak" to listOf("😂", "🤣"),
        "kelakar" to listOf("😂", "🤣"),
        "haha" to listOf("😂", "😄"),
        "hehe" to listOf("😄", "😁"),
        "lol" to listOf("😂", "🤣"),
        "laugh" to listOf("😂", "🤣"),
        "huhu" to listOf("😢", "😔"),
        "sedih" to listOf("😢", "😔"),
        "sad" to listOf("😢", "😔"),
        "menangis" to listOf("😭", "😢"),
        "nangis" to listOf("😭", "😢"),
        "cry" to listOf("😭", "😢"),
        "marah" to listOf("😡", "😠"),
        "geram" to listOf("😤", "😠"),
        "angry" to listOf("😡", "😠"),
        "sayang" to listOf("❤️", "🥰"),
        "cinta" to listOf("❤️", "😍"),
        "suka" to listOf("😊", "❤️"),
        "rindu" to listOf("🥺", "❤️"),
        "love" to listOf("❤️", "🥰"),
        "heart" to listOf("❤️", "💖"),
        "hati" to listOf("❤️", "💕"),
        "malu" to listOf("😳", "🙈"),
        "takut" to listOf("😨", "😱"),
        "terkejut" to listOf("😲", "😮"),
        "wow" to listOf("😮", "🤩"),
        "pening" to listOf("😵", "🤕"),
        "stress" to listOf("😩", "😫"),
        "penat" to listOf("😮‍💨", "😴"),
        "letih" to listOf("😮‍💨", "😴"),
        "tired" to listOf("😴", "😮‍💨"),
        "ngantuk" to listOf("😴", "🥱"),
        "tidur" to listOf("😴", "🛏️"),
        "sleep" to listOf("😴", "💤"),
        "sakit" to listOf("🤒", "🤕"),
        "demam" to listOf("🤒", "🤧"),
        "sick" to listOf("🤒", "🤕"),

        // Approval & slang
        "ok" to listOf("👌", "👍"),
        "okey" to listOf("👌", "👍"),
        "okay" to listOf("👌", "👍"),
        "baik" to listOf("👍", "😊"),
        "bagus" to listOf("👍", "👏"),
        "mantap" to listOf("🔥", "👍"),
        "hebat" to listOf("👏", "🔥"),
        "power" to listOf("💪", "🔥"),
        "terbaik" to listOf("👍", "🔥"),
        "best" to listOf("🔥", "👍"),
        "cool" to listOf("😎", "🔥"),
        "good" to listOf("👍", "😊"),
        "great" to listOf("👍", "🎉"),
        "nice" to listOf("👌", "😊"),
        "yes" to listOf("👍", "✅"),
        "ya" to listOf("👍", "✅"),
        "no" to listOf("👎", "❌"),
        "tidak" to listOf("❌", "🙏"),
        "cantik" to listOf("😍", "✨"),
        "comel" to listOf("🥰", "🥹"),
        "cute" to listOf("🥰", "🥹"),
        "yay" to listOf("🎉", "🙌"),
        "clap" to listOf("👏", "🎉"),
        "100" to listOf("💯"),
        "fire" to listOf("🔥"),
        "api" to listOf("🔥"),
        "rocket" to listOf("🚀"),

        // Food & drink
        "makan" to listOf("🍽️", "😋"),
        "lapar" to listOf("🤤", "🍽️"),
        "sedap" to listOf("😋", "🤤"),
        "food" to listOf("🍽️", "😋"),
        "minum" to listOf("🥤", "☕"),
        "kopi" to listOf("☕"),
        "coffee" to listOf("☕"),
        "teh" to listOf("🍵", "☕"),
        "tea" to listOf("🍵"),
        "nasi" to listOf("🍚", "🍛"),
        "kek" to listOf("🎂", "🍰"),
        "cake" to listOf("🎂", "🍰"),
        "pizza" to listOf("🍕"),
        "ayam" to listOf("🍗", "🐔"),
        "ikan" to listOf("🐟"),

        // Everyday life
        "kerja" to listOf("💼", "💻"),
        "work" to listOf("💼", "💻"),
        "belajar" to listOf("📚", "✍️"),
        "study" to listOf("📚", "✍️"),
        "duit" to listOf("💰", "💵"),
        "wang" to listOf("💰", "💵"),
        "gaji" to listOf("💰", "🎉"),
        "money" to listOf("💰", "💵"),
        "beli" to listOf("🛒", "🛍️"),
        "shopping" to listOf("🛍️", "🛒"),
        "hadiah" to listOf("🎁", "🎉"),
        "gift" to listOf("🎁", "🎉"),
        "rumah" to listOf("🏠"),
        "home" to listOf("🏠"),
        "kereta" to listOf("🚗"),
        "car" to listOf("🚗"),
        "motor" to listOf("🏍️"),
        "cuti" to listOf("🏖️", "✈️"),
        "holiday" to listOf("🏖️", "✈️"),
        "jalan" to listOf("🚶", "🚗"),
        "hujan" to listOf("🌧️", "☔"),
        "rain" to listOf("🌧️", "☔"),
        "panas" to listOf("🥵", "☀️"),
        "sejuk" to listOf("🥶", "❄️"),
        "sun" to listOf("☀️"),
        "moon" to listOf("🌙"),
        "bintang" to listOf("⭐", "✨"),
        "star" to listOf("⭐", "✨"),
        "bunga" to listOf("🌸", "💐"),
        "flower" to listOf("🌸", "💐"),
        "kucing" to listOf("🐱", "🐈"),
        "cat" to listOf("🐱", "🐈"),
        "anjing" to listOf("🐶"),
        "dog" to listOf("🐶"),
        "muzik" to listOf("🎵", "🎶"),
        "music" to listOf("🎵", "🎶"),
        "foto" to listOf("📷", "📸"),
        "gambar" to listOf("📷", "🖼️"),
        "video" to listOf("🎥", "📹"),
        "telefon" to listOf("📱", "📞"),
        "call" to listOf("📞", "📱"),
        "harijadi" to listOf("🎂", "🎉"),
        "birthday" to listOf("🎂", "🎉"),
        "party" to listOf("🎉", "🥳"),
    )

    /**
     * Return up to [limit] distinct emojis matching [word] (case-insensitive).
     * Strips any leading `raw:` marker and surrounding punctuation.
     */
    fun suggestForWord(word: String?, limit: Int = MAX_EMOJI_SUGGESTIONS): List<String> {
        if (word.isNullOrBlank() || limit <= 0) return emptyList()
        val key = word.removePrefix("raw:")
            .trim()
            .lowercase()
            .trim { !it.isLetterOrDigit() }
        if (key.length < 2) return emptyList()

        val results = LinkedHashSet<String>(limit)
        BUILT_IN_MAP[key]?.forEach { emoji ->
            if (results.size < limit) results.add(emoji)
        }
        if (results.size < limit && EmojiKeywordIndex.isReady()) {
            // Fall back to the full CLDR/Discord keyword trie when already loaded.
            for (candidate in EmojiKeywordIndex.search(key, limit * 4)) {
                if (isRealEmoji(candidate)) {
                    results.add(candidate)
                    if (results.size >= limit) break
                }
            }
        }
        return results.toList()
    }

    /**
     * Suggest emojis for a prediction slate: inspects [typedWord] first, then the top plain word
     * entry (never matching special chips like `dict_add:` or `exact_add:`).
     */
    fun suggestForSlate(
        typedWord: String?,
        suggestions: List<String>,
        limit: Int = MAX_EMOJI_SUGGESTIONS,
    ): List<String> {
        if (suggestions.isEmpty() || limit <= 0) return emptyList()
        val single = suggestions.singleOrNull()
        if (single != null && Suggestion.parse(single) is Suggestion.AddToDictionary) return emptyList()

        val fromTyped = suggestForWord(typedWord, limit)
        if (fromTyped.isNotEmpty()) return fromTyped

        val topPlain = suggestions
            .asSequence()
            .map { Suggestion.parse(it) }
            .filterIsInstance<Suggestion.Word>()
            .firstOrNull()
            ?.text
        return suggestForWord(topPlain, limit)
    }

    /** Result of splicing emoji chips into a word suggestion list. */
    data class InsertedSlate(
        val suggestions: List<String>,
        val insertIndex: Int,
        val insertedCount: Int,
        val highlightIndex: Int?,
    )

    /**
     * Insert [emojis] (wrapped with `emoji:` prefix) into [suggestions] at [targetIndex]
     * (default [EMOJI_COLUMN_INDEX] = 2, i.e. column 3 so they are visible without scrolling).
     * Shifts [highlightIndex] when it points at or after [insertIndex] so Space commits the same word.
     */
    fun insertAtColumn(
        suggestions: List<String>,
        emojis: List<String>,
        highlightIndex: Int?,
        targetIndex: Int = EMOJI_COLUMN_INDEX,
    ): InsertedSlate {
        if (emojis.isEmpty() || suggestions.isEmpty()) {
            return InsertedSlate(suggestions, insertIndex = -1, insertedCount = 0, highlightIndex = highlightIndex)
        }
        val insertAt = targetIndex.coerceIn(0, suggestions.size)
        val wires = emojis.map { Suggestion.Emoji(it).wire }
        val out = ArrayList<String>(suggestions.size + wires.size)
        out.addAll(suggestions.subList(0, insertAt))
        out.addAll(wires)
        out.addAll(suggestions.subList(insertAt, suggestions.size))
        val adjustedHighlight = if (highlightIndex != null && highlightIndex >= insertAt) {
            highlightIndex + wires.size
        } else {
            highlightIndex
        }
        return InsertedSlate(out, insertIndex = insertAt, insertedCount = wires.size, highlightIndex = adjustedHighlight)
    }

    /** True when [text] contains non-ASCII emoji symbols (filters out ASCII kaomoji like `XD`). */
    internal fun isRealEmoji(text: String): Boolean =
        text.isNotEmpty() && text.any { it.code > 0x7F && !it.isLetterOrDigit() }
}
