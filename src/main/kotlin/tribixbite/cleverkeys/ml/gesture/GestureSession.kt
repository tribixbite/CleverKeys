package tribixbite.cleverkeys.ml.gesture

import org.json.JSONObject
import kotlin.random.Random

/**
 * Recorded gesture sessions of the Swipe Debug screen (2026-12-13): a guided list of prompts, one
 * gesture each, whose traces ([GestureTraceJson]) are kept with what the keyboard typed and
 * exported as one JSON file ([GestureSessionExport]). Pure Kotlin + org.json; pinned by
 * `GestureSessionTest`. Spec: `docs/specs/swipe-playground.md` § Recorded sessions.
 *
 * The first recorded activity is [SessionActivity.SHORT_LONG_COLLISIONS], the F2 plan's §D.4
 * protocol (`docs/plans/2026-12-12-f2-north-subkey-plan.md`): north flicks, north-east flicks,
 * short word swipes, taps and holds, so the short/long boundary can be set from real gestures.
 */
enum class SessionActivity(val id: String) {
    /** Today's playground: nothing guided, nothing kept in a session. */
    FREE_PLAY("free_play"),

    /** F2 §D.4: blocks N, NE, W, T, H. */
    SHORT_LONG_COLLISIONS("short_long_collisions");

    /** Whether choosing it starts a recorded session. */
    val recordsSession: Boolean get() = this != FREE_PLAY

    /** The prompts of one run of this activity; empty for [FREE_PLAY]. */
    fun buildPrompts(layout: LayoutDescription?, seed: Long): BuiltPrompts = when (this) {
        FREE_PLAY -> BuiltPrompts(emptyList(), PromptSource.NONE)
        SHORT_LONG_COLLISIONS -> CollisionPrompts.build(layout, seed)
    }
}

/** A block of prompts; the block is the label of every gesture recorded in it. */
enum class PromptBlock(val id: String) { N("N"), NE("NE"), W("W"), T("T"), H("H") }

/** What a prompt asks the keyboard to produce. [wire] matches [GestureOutcome.wire]. */
enum class Expectation(val wire: String) {
    SUBKEY("short_swipe"),
    WORD("word_swipe"),
    TAP("tap"),
    POPOVER("popover");

    /** Whether the keyboard's classification is the one this prompt asked for. */
    fun acceptsOutcome(outcome: GestureOutcome?): Boolean = when (this) {
        SUBKEY -> outcome == GestureOutcome.SHORT_SWIPE || outcome == GestureOutcome.CUSTOM_SHORT_SWIPE
        WORD -> outcome == GestureOutcome.WORD_SWIPE
        TAP -> outcome == GestureOutcome.TAP
        POPOVER -> outcome == GestureOutcome.POPOVER
    }
}

/**
 * One prompt: one gesture to perform.
 *
 * @property target the text the gesture should type (subkey, word, letter), or the held key's
 *   letter for [Expectation.POPOVER]
 * @property keyLabel the key to start on (subkey and hold prompts); null for words, and for
 *   fallback subkey prompts whose key could not be resolved
 * @property direction `n` / `ne` for subkey prompts
 * @property context the word of the tap sentence that holds this letter (block T)
 */
data class SessionPrompt(
    val index: Int,
    val block: PromptBlock,
    val expected: Expectation,
    val target: String,
    val keyLabel: String? = null,
    val direction: String? = null,
    val context: String? = null,
)

/** Where the subkey prompts came from: the running keyboard's layout, or the plan's list. */
enum class PromptSource(val wire: String) { LAYOUT("layout"), FALLBACK("fallback"), NONE("none") }

data class BuiltPrompts(val prompts: List<SessionPrompt>, val source: PromptSource)

/**
 * The letter keys of a layout, as far as prompt building needs them: rows top to bottom, each
 * key's centre letter and the TEXT it types in the north and north-east slots (null when the
 * slot is empty or holds a non-text action).
 */
data class LayoutDescription(val name: String?, val rows: List<List<LayoutKey>>) {
    data class LayoutKey(val label: String, val north: String?, val northEast: String?, val hasSubkeys: Boolean)

    val letters: Set<String> get() = rows.flatten().mapTo(HashSet()) { it.label }
}

/** F2 §D.4 prompt lists, from the layout when one is given (see [build]). */
object CollisionPrompts {

    /** Repetitions per D.4 block. */
    const val SUBKEY_REPS = 5
    const val WORD_REPS = 8
    const val TAP_COUNT = 40
    const val HOLD_COUNT = 10

    /** D.4 block N on the default layout, used when the running layout cannot be read. */
    val FALLBACK_NORTH = listOf("2", "5", "8", "0", "@", "&", "+", "(", "_", "\"", ":", "/")

    /** D.4 block NE on the default layout (the `t l m` corners need the layout). */
    val FALLBACK_NORTH_EAST = listOf("%", "|", "]", "{")

    /** D.4 block W: short words that collide with north/north-east flicks. */
    val WORDS = listOf("see", "by", "aw", "hi", "no", "we", "as", "it")

    /** D.4 block T: taps "typed as part of a sentence", in sentence order. */
    const val TAP_SENTENCE = "the quick brown fox jumps over the lazy dog while five boxing wizards jump"

    /** Hold targets when the layout cannot be read: common letters spread over the rows. */
    val FALLBACK_HOLDS = listOf("e", "t", "o", "a", "s", "d", "h", "k", "c", "n")

    /**
     * Build the five blocks. Blocks N, NE, W and H are shuffled with one [Random] seeded by
     * [seed] (so a seed reproduces the order); block T keeps sentence order (D.4: "typed as
     * part of a sentence").
     *
     * With a [layout]: N = up to 4 letter keys per row, for the top 3 rows that have a text north
     * subkey, spread evenly along the row; NE = up to 4 such keys on the top row plus up to 3
     * spread over the rows below; W keeps the words whose letters the layout has; T keeps the
     * sentence letters the layout has; H = 10 letter keys with subkeys spread over the layout.
     * Without one, the plan's lists ([FALLBACK_NORTH], ...), with no key named.
     */
    fun build(layout: LayoutDescription?, seed: Long): BuiltPrompts {
        val random = Random(seed)
        val source = if (layout != null && layout.rows.isNotEmpty()) PromptSource.LAYOUT else PromptSource.FALLBACK
        val north = mutableListOf<SessionPrompt>()
        val northEast = mutableListOf<SessionPrompt>()
        val words: List<String>
        val taps: List<Pair<String, String>>
        val holds: List<String>

        if (source == PromptSource.LAYOUT) {
            val rows = layout!!.rows
            val northRows = rows.map { row -> row.filter { it.north != null } }.filter { it.isNotEmpty() }.take(3)
            for (row in northRows) for (k in spread(row, 4)) repeat(SUBKEY_REPS) {
                north += SessionPrompt(0, PromptBlock.N, Expectation.SUBKEY, k.north!!, k.label, "n")
            }
            val neRows = rows.map { row -> row.filter { it.northEast != null } }.filter { it.isNotEmpty() }
            val neKeys = if (neRows.isEmpty()) emptyList()
                else spread(neRows.first(), 4) + spread(neRows.drop(1).flatten(), 3)
            for (k in neKeys) repeat(SUBKEY_REPS) {
                northEast += SessionPrompt(0, PromptBlock.NE, Expectation.SUBKEY, k.northEast!!, k.label, "ne")
            }
            val letters = layout.letters
            words = WORDS.filter { w -> w.all { it.toString() in letters } }
            taps = sentenceLetters().filter { it.first in letters }
            holds = spread(rows.flatten().filter { it.hasSubkeys }, HOLD_COUNT).map { it.label }
        } else {
            for (s in FALLBACK_NORTH) repeat(SUBKEY_REPS) {
                north += SessionPrompt(0, PromptBlock.N, Expectation.SUBKEY, s, null, "n")
            }
            for (s in FALLBACK_NORTH_EAST) repeat(SUBKEY_REPS) {
                northEast += SessionPrompt(0, PromptBlock.NE, Expectation.SUBKEY, s, null, "ne")
            }
            words = WORDS
            taps = sentenceLetters()
            holds = FALLBACK_HOLDS
        }

        val wordPrompts = words.flatMap { w -> List(WORD_REPS) { SessionPrompt(0, PromptBlock.W, Expectation.WORD, w) } }
        val tapPrompts = taps.take(TAP_COUNT).map { (letter, word) ->
            SessionPrompt(0, PromptBlock.T, Expectation.TAP, letter, letter, context = word)
        }
        val holdPrompts = holds.map { SessionPrompt(0, PromptBlock.H, Expectation.POPOVER, it, it) }

        val ordered = north.shuffled(random) + northEast.shuffled(random) + wordPrompts.shuffled(random) +
            tapPrompts + holdPrompts.shuffled(random)
        return BuiltPrompts(ordered.mapIndexed { i, p -> p.copy(index = i) }, source)
    }

    /** Each letter of [TAP_SENTENCE] with the word it belongs to. */
    private fun sentenceLetters(): List<Pair<String, String>> =
        TAP_SENTENCE.split(' ').flatMap { word -> word.map { it.toString() to word } }

    /**
     * Up to [n] items of [items], evenly spaced from the first to the last (all of them when there
     * are no more than [n]), so the prompts cover a row's ends and middle, not only its start.
     */
    internal fun <T> spread(items: List<T>, n: Int): List<T> {
        if (n <= 0 || items.isEmpty()) return emptyList()
        if (items.size <= n) return items
        if (n == 1) return listOf(items[items.size / 2])
        return List(n) { i -> items[Math.round(i * (items.size - 1) / (n - 1).toDouble()).toInt()] }
    }
}

/**
 * The parts of a gesture payload the session evaluates, with the payload itself kept for export.
 *
 * @property distDp release displacement from touch-down in dp (`release.dist_dp`)
 */
data class RecordedGesture(
    val payload: JSONObject,
    val outcome: GestureOutcome?,
    val emitted: String?,
    val distDp: Double,
) {
    companion object {
        /** Read a [GestureTraceJson] payload; missing fields read as unknown, never throw. */
        fun parse(payload: JSONObject): RecordedGesture {
            val cls = payload.optJSONObject("classification")
            return RecordedGesture(
                payload = payload,
                outcome = GestureOutcome.fromWire(cls?.optString("outcome", "")),
                emitted = cls?.takeIf { it.has("emitted") }?.optString("emitted"),
                distDp = payload.optJSONObject("release")?.optDouble("dist_dp", Double.NaN) ?: Double.NaN,
            )
        }
    }
}

/** The result of one prompt. */
sealed class PromptResult {
    abstract val atMs: Long

    /**
     * @property committed what the test field held once the gesture settled (trimmed)
     * @property decodedWord the word the swipe decoder committed, for word swipes (playground payload)
     * @property extras further gestures that arrived before this one settled (normally none)
     */
    data class Recorded(
        val gesture: RecordedGesture,
        val committed: String,
        val decodedWord: String?,
        val outcomeMatched: Boolean,
        val matched: Boolean,
        val extras: List<JSONObject>,
        override val atMs: Long,
    ) : PromptResult()

    data class Skipped(override val atMs: Long) : PromptResult()
}

/** Per-block figures of the completion screen and the export. */
data class BlockSummary(
    val block: PromptBlock,
    val prompts: Int,
    val recorded: Int,
    val skipped: Int,
    val matched: Int,
    /** Matched share of the RECORDED prompts, 0-100; NaN when none was recorded. */
    val matchedPercent: Double,
    /** Median release displacement of the recorded gestures, dp; NaN when none had one. */
    val medianDistDp: Double,
)

enum class SessionStatus(val wire: String) { IN_PROGRESS("in_progress"), COMPLETED("completed"), ABANDONED("abandoned") }

/**
 * One run of a recorded activity: the prompts, a cursor, and one result per prompt. A wrong
 * result is not retried (F2 §D.4: "the error is data"); [undo] exists for a gesture the user
 * did not mean to make (a stray touch), and [skip] for a prompt they cannot perform.
 */
class GestureSession(
    val activity: SessionActivity,
    val prompts: List<SessionPrompt>,
    val seed: Long,
    val promptSource: PromptSource,
    val layoutName: String?,
    val startedAtMs: Long,
) {
    private val results = arrayOfNulls<PromptResult>(prompts.size)

    /** Index of the prompt awaiting a gesture; == prompts.size once every prompt has a result. */
    var cursor: Int = 0
        private set

    var status: SessionStatus = SessionStatus.IN_PROGRESS
        private set

    var finishedAtMs: Long? = null
        private set

    init {
        // A layout that yields no prompt of any kind (change audit 2026-12-18, nit): nothing to
        // ask, so the run is complete at once and the screen shows its (empty) summary, not an
        // "in progress" panel whose only way out is Abandon.
        if (prompts.isEmpty()) {
            status = SessionStatus.COMPLETED
            finishedAtMs = startedAtMs
        }
    }

    val current: SessionPrompt? get() = prompts.getOrNull(cursor)

    val isFinished: Boolean get() = status != SessionStatus.IN_PROGRESS

    fun resultAt(index: Int): PromptResult? = results.getOrNull(index)

    /**
     * Record [gesture] for the current prompt and advance. [committed] is compared trimmed: a
     * word swipe's automatic trailing space is not part of the word. Returns the stored result,
     * or null when the session is finished.
     */
    fun record(
        gesture: RecordedGesture,
        committed: String,
        decodedWord: String?,
        extras: List<JSONObject>,
        nowMs: Long,
    ): PromptResult.Recorded? {
        val prompt = current ?: return null
        if (isFinished) return null
        val text = committed.trim()
        val outcomeMatched = prompt.expected.acceptsOutcome(gesture.outcome)
        val result = PromptResult.Recorded(
            gesture, text, decodedWord, outcomeMatched, matches(prompt, outcomeMatched, text), extras, nowMs
        )
        results[cursor] = result
        advance(nowMs)
        return result
    }

    /** Skip the current prompt. False when there is none. */
    fun skip(nowMs: Long): Boolean {
        if (current == null || isFinished) return false
        results[cursor] = PromptResult.Skipped(nowMs)
        advance(nowMs)
        return true
    }

    /**
     * Take back the last result (recorded or skipped) and make its prompt current again. Also
     * reopens a session that had just completed. False at the first prompt or once abandoned.
     */
    fun undo(): Boolean {
        if (cursor == 0 || status == SessionStatus.ABANDONED) return false
        cursor--
        results[cursor] = null
        status = SessionStatus.IN_PROGRESS
        finishedAtMs = null
        return true
    }

    /** Stop early; results so far stay and can still be exported. */
    fun abandon(nowMs: Long) {
        if (isFinished) return
        status = SessionStatus.ABANDONED
        finishedAtMs = nowMs
    }

    private fun advance(nowMs: Long) {
        cursor++
        if (cursor >= prompts.size) {
            status = SessionStatus.COMPLETED
            finishedAtMs = nowMs
        }
    }

    /**
     * This session as it is now, independent of what happens to it next: an export is built off
     * the main thread while the user may already undo, record or abandon (audit M-18).
     */
    fun snapshot(): GestureSession {
        val copy = GestureSession(activity, prompts, seed, promptSource, layoutName, startedAtMs)
        results.copyInto(copy.results)
        copy.cursor = cursor
        copy.status = status
        copy.finishedAtMs = finishedAtMs
        return copy
    }

    /** Per block, in prompt order: see [BlockSummary]. */
    fun summary(): List<BlockSummary> = prompts.groupBy { it.block }.map { (block, ps) ->
        val rs = ps.map { results[it.index] }
        val recorded = rs.filterIsInstance<PromptResult.Recorded>()
        BlockSummary(
            block = block,
            prompts = ps.size,
            recorded = recorded.size,
            skipped = rs.count { it is PromptResult.Skipped },
            matched = recorded.count { it.matched },
            matchedPercent = if (recorded.isEmpty()) Double.NaN else 100.0 * recorded.count { it.matched } / recorded.size,
            medianDistDp = median(recorded.map { it.gesture.distDp }.filter { !it.isNaN() }),
        )
    }

    companion object {
        /**
         * Whether a gesture did what its prompt asked: the right classification AND the right
         * text. Words and letters compare case-insensitively (a Shift the user did not intend
         * is not a collision); subkeys compare exactly. A hold matches when the popover opened,
         * whatever the release then chose.
         */
        fun matches(prompt: SessionPrompt, outcomeMatched: Boolean, committed: String): Boolean {
            if (!outcomeMatched) return false
            return when (prompt.expected) {
                Expectation.SUBKEY -> committed == prompt.target
                Expectation.WORD, Expectation.TAP -> committed.equals(prompt.target, ignoreCase = true)
                Expectation.POPOVER -> true
            }
        }

        fun median(values: List<Double>): Double {
            if (values.isEmpty()) return Double.NaN
            val s = values.sorted()
            val mid = s.size / 2
            return if (s.size % 2 == 1) s[mid] else (s[mid - 1] + s[mid]) / 2.0
        }
    }
}
