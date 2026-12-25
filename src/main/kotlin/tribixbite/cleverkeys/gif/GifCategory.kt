package tribixbite.cleverkeys.gif

import androidx.annotation.StringRes
import tribixbite.cleverkeys.R

/**
 * GIF emotion categories based on GIFGIF+ research (17 emotions).
 * Maps to pre-indexed database categories for offline browsing.
 *
 * Reference: MIT Media Lab GIFGIF+ dataset
 *
 * @property displayName the English name: stored in the database and matched by [searchCategories],
 *   never shown
 * @property labelRes the name in the UI language, for anything shown or spoken
 */
enum class GifCategory(
    val id: Int,
    val displayName: String,
    @StringRes val labelRes: Int,
    val icon: String,
    val keywords: List<String>
) {
    RECENTLY_USED(0, "Recent", R.string.gif_category_recent, "\uD83D\uDD59", listOf("recent", "history")),
    ALL(-1, "All", R.string.gif_category_all, "\uD83C\uDF10", listOf("all", "everything", "browse")),
    AMUSEMENT(1, "Funny", R.string.gif_category_funny, "\uD83D\uDE02", listOf("laughing", "happy", "funny", "lol", "haha", "laugh")),
    ANGER(2, "Angry", R.string.gif_category_angry, "\uD83D\uDE20", listOf("angry", "frustrated", "rage", "mad", "upset", "furious")),
    CONTEMPT(3, "Smug", R.string.gif_category_smug, "\uD83D\uDE0F", listOf("eye roll", "unimpressed", "smug", "whatever", "annoyed")),
    CONTENTMENT(4, "Relaxed", R.string.gif_category_relaxed, "\uD83D\uDE0C", listOf("satisfied", "peaceful", "relaxed", "calm", "chill")),
    DISGUST(5, "Disgusted", R.string.gif_category_disgusted, "\uD83E\uDD22", listOf("gross", "ew", "disgusted", "yuck", "nope")),
    EMBARRASSMENT(6, "Awkward", R.string.gif_category_awkward, "\uD83D\uDE33", listOf("facepalm", "awkward", "cringe", "embarrassed", "oops")),
    EXCITEMENT(7, "Excited", R.string.gif_category_excited, "\uD83E\uDD29", listOf("excited", "yay", "celebration", "woohoo", "pumped")),
    FEAR(8, "Scared", R.string.gif_category_scared, "\uD83D\uDE28", listOf("scared", "terrified", "horror", "afraid", "panic")),
    GUILT(9, "Sorry", R.string.gif_category_sorry, "\uD83D\uDE14", listOf("sorry", "regret", "apologize", "my bad", "oops")),
    HAPPINESS(10, "Happy", R.string.gif_category_happy, "\uD83D\uDE0A", listOf("happy", "smile", "joy", "pleased", "cheerful")),
    LOVE(11, "Love", R.string.gif_category_love, "\uD83D\uDE0D", listOf("heart", "love", "romantic", "adore", "crush")),
    PRIDE(12, "Proud", R.string.gif_category_proud, "\uD83D\uDE24", listOf("proud", "victory", "flex", "winning", "boss")),
    RELIEF(13, "Relieved", R.string.gif_category_relieved, "\uD83D\uDE05", listOf("phew", "whew", "relieved", "close call", "safe")),
    SADNESS(14, "Sad", R.string.gif_category_sad, "\uD83D\uDE22", listOf("sad", "crying", "tears", "depressed", "upset")),
    SHAME(15, "Ashamed", R.string.gif_category_ashamed, "\uD83D\uDE1E", listOf("ashamed", "hide", "disappointed", "shame", "fail")),
    SURPRISE(16, "Surprised", R.string.gif_category_surprised, "\uD83D\uDE32", listOf("shocked", "omg", "surprised", "wow", "what")),
    APPROVAL(17, "Approve", R.string.gif_category_approve, "\uD83D\uDC4D", listOf("yes", "agree", "thumbs up", "ok", "nice", "good"));

    companion object {
        /**
         * Get category by ID, returns null if not found.
         */
        fun fromId(id: Int): GifCategory? = entries.find { it.id == id }

        /**
         * Get all browsable categories (excludes RECENTLY_USED which is dynamic).
         */
        fun browsableCategories(): List<GifCategory> = entries.filter { it != RECENTLY_USED && it != ALL }

        /**
         * Find categories matching a search query.
         */
        fun searchCategories(query: String): List<GifCategory> {
            val queryLower = query.lowercase().trim()
            return entries.filter { category ->
                category.displayName.lowercase().contains(queryLower) ||
                category.keywords.any { it.contains(queryLower) }
            }
        }
    }
}
