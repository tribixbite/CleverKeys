package tribixbite.cleverkeys.stt

/*
 * FROZEN REFERENCE, not app code: how dictated text was split, joined, stabilised and planned at
 * commit 7f5e0469d, the state before 32c64e915 introduced SpeechUnits for scripts written without
 * spaces. SpacedTextUnchangedTest compares the app against it. Copied verbatim, less the members the
 * comparison never calls. Do not fix or improve anything here: a deliberate change of the app's
 * behaviour for spaced text is a change of that test's inputs, or the end of it.
 */

private val LEGACY_WHITESPACE = Regex("\\s+")

/** `SpeechHypothesis.splitWords` as it was. */
internal fun legacySplitWords(text: String): List<String> = text.split(LEGACY_WHITESPACE).filter { it.isNotEmpty() }

/** `HypothesisStabilizer` as it was. */
internal class LegacyHypothesisStabilizer {

    private val committed = ArrayList<String>()
    private var previous: List<String> = emptyList()

    /**
     * Fold one recognition pass. [passText] is the engine's whole transcript for the audio so
     * far; [isFinal] marks the last pass, which makes every word stable.
     */
    fun update(passText: String, isFinal: Boolean): SpeechHypothesis {
        val words = legacySplitWords(passText)
        val tail = tailAfterCommitted(words)
        if (isFinal) {
            committed += tail
            previous = words
            return SpeechHypothesis(committed.joinToString(" "), committed.size, isFinal = true)
        }
        // Agreement is measured past the committed boundary only: the committed words are
        // fixed whatever a pass says about them, so a pass that flips an early (committed)
        // word must not block the words after it from stabilising.
        val agree = agreedPrefix(tailAfterCommitted(previous), tail)
        if (agree > 0) committed += tail.subList(0, agree)
        previous = words
        val display = committed + tail.drop(agree)
        return SpeechHypothesis(display.joinToString(" "), committed.size, isFinal = false)
    }

    /**
     * The words of [words] that come after the committed ones. Taken by POSITION, a pass that
     * inserted or dropped a word before the boundary shifted the tail by one: the last committed
     * word came back ("after all. all.", Saga 2026-10-29) or the next word was lost. So the tail
     * starts after the pass's own copy of the last committed words (two, else one) when it is
     * found within [MAX_SHIFT] of the boundary; otherwise by position as before.
     */
    private fun tailAfterCommitted(words: List<String>): List<String> {
        val c = committed.size
        if (c == 0) return words
        for (k in minOf(ANCHOR_WORDS, c) downTo 1) {
            val anchor = committed.subList(c - k, c).map(::normalise)
            var best = -1
            for (end in maxOf(k, c - MAX_SHIFT)..minOf(words.size, c + MAX_SHIFT)) {
                if ((0 until k).all { normalise(words[end - k + it]) == anchor[it] }) {
                    if (best < 0 || kotlin.math.abs(end - c) < kotlin.math.abs(best - c)) best = end
                }
            }
            if (best >= 0) return words.drop(best)
        }
        return words.drop(c)
    }

    companion object {
        /** Committed words matched to find where a pass's tail starts ([tailAfterCommitted]). */
        private const val ANCHOR_WORDS = 2

        /** How far (words) a pass may have shifted the committed boundary and still be aligned. */
        private const val MAX_SHIFT = 3

        /** Number of leading words [a] and [b] share under [normalise]. */
        fun agreedPrefix(a: List<String>, b: List<String>): Int {
            val n = minOf(a.size, b.size)
            var i = 0
            while (i < n && normalise(a[i]) == normalise(b[i])) i++
            return i
        }

        /**
         * The comparison form of a word: lower case, with leading/trailing characters that are
         * neither letters nor digits removed ("World," → "world", "'tis" → "tis"). Inner
         * apostrophes and hyphens stay ("don't", "e-mail").
         */
        fun normalise(word: String): String =
            word.lowercase().trim { !it.isLetterOrDigit() }
    }
}

/** `withoutClosingSentenceMark` as it was. */
internal fun SpeechHypothesis.legacyWithoutClosingSentenceMark(): SpeechHypothesis {
    val all = legacySplitWords(text)
    val last = all.lastOrNull() ?: return this
    val trimmed = last.trimEnd { it in CLOSING_SENTENCE_MARKS }
    if (trimmed.length == last.length || '.' in trimmed) return this
    // A last "word" that was only marks ("…") goes entirely.
    val kept = if (trimmed.isEmpty()) all.dropLast(1) else all.dropLast(1) + trimmed
    return SpeechHypothesis(kept.joinToString(" "), stableWordCount.coerceAtMost(kept.size), isFinal)
}

private const val CLOSING_SENTENCE_MARKS = ".!?…"

/** `VoiceTextPlanner` as it was. */
internal class LegacyVoiceTextPlanner(
    private val kind: VoiceFieldKind,
    private var textBefore: String?,
    private val matchSentenceCase: Boolean = true,
    private val trailingSpace: Boolean = false,
) {
    /** Words of the current segment's hypothesis already committed to the field. */
    private var committedWords = 0

    /** The word of the current segment that follows [segmentContext] directly. */
    private var contextWord = 0

    /** Words shown in the composing span: the segment's words from [committedWords] on. */
    private var composingText = ""
    private var composingWords = 0

    /** True once words were committed after [segmentContext] (in this segment, since the last edit). */
    private var segmentSent = false

    /** The user edited the field in this segment: no composing span until the next one. */
    private var appendOnly = false

    /** True while a composing span holds text. */
    private var composing = false

    /** Everything committed this period (the keyboard's own text after [textBefore]). */
    private val written = StringBuilder()

    /** The text before the current segment: null only for a blind field before any commit. */
    private var segmentContext: String? = textBefore

    /** True once the final hypothesis was applied; later calls are no-ops. */
    var finished = false
        private set

    /** The operations for [hypothesis] (a partial or the period's final result). */
    fun onHypothesis(hypothesis: SpeechHypothesis): List<VoiceTextOp> {
        if (finished || kind == VoiceFieldKind.PASSWORD) return emptyList()
        val words = casedWords(hypothesis)
        if (hypothesis.isFinal) {
            finished = true
            return finalOps(words)
        }
        val stable = hypothesis.stableWordCount.coerceIn(0, words.size)
        val ops = ArrayList<VoiceTextOp>(3)
        commitThrough(words, stable, ops)
        if (kind == VoiceFieldKind.TEXT && !appendOnly) {
            val pending = words.size - committedWords
            if (pending > 0) {
                composingText = joinFrom(words, committedWords, words.size)
                composingWords = pending
                ops += VoiceTextOp.SetComposing(composingText)
                composing = true
            } else if (composing) {
                ops += VoiceTextOp.ClearComposing
                composing = false
            }
        }
        return ops
    }

    /**
     * A segment ended with [hypothesis] (every word final) and the period goes on: commit it,
     * then start the next segment after it.
     */
    fun onSegmentEnd(hypothesis: SpeechHypothesis): List<VoiceTextOp> {
        if (finished || kind == VoiceFieldKind.PASSWORD) return emptyList()
        val ops = finalOps(casedWords(hypothesis))
        committedWords = 0
        contextWord = 0
        segmentSent = false
        appendOnly = false
        segmentContext = if (textBefore == null && written.isEmpty()) null else (textBefore ?: "") + written
        return ops
    }

    /**
     * The user is about to edit the field: the operations that keep the composing tail as ordinary
     * text. Its words count as committed from here on, so they are never written twice.
     */
    fun onManualEdit(): List<VoiceTextOp> {
        if (finished || kind == VoiceFieldKind.PASSWORD) return emptyList()
        appendOnly = true
        if (!composing) return emptyList()
        written.append(composingText)
        committedWords += composingWords
        segmentSent = true
        composing = false
        return listOf(VoiceTextOp.FinishComposing)
    }

    /**
     * After [onManualEdit]: [before] is the field's text before the caret now, or null when the
     * editor did not answer (the planner then goes on from its own text).
     */
    fun refreshContext(before: String?) {
        if (before == null) return
        textBefore = before
        written.setLength(0)
        segmentContext = before
        contextWord = committedWords
        segmentSent = false
    }

    private fun casedWords(hypothesis: SpeechHypothesis): MutableList<String> {
        val words = legacySplitWords(hypothesis.text).toMutableList()
        if (words.isNotEmpty()) words[0] = caseFirstWord(words[0])
        return words
    }

    /** Commit every word of a segment's final, drop a leftover composing span, auto-space. */
    private fun finalOps(words: List<String>): List<VoiceTextOp> {
        val ops = ArrayList<VoiceTextOp>(3)
        commitThrough(words, words.size, ops)
        if (composing) {
            ops += VoiceTextOp.ClearComposing
            composing = false
        }
        if (trailingSpace && kind == VoiceFieldKind.TEXT && segmentSent) commit(" ", ops)
        return ops
    }

    /** Commit words up to [stable] that are not committed yet. */
    private fun commitThrough(words: List<String>, stable: Int, ops: MutableList<VoiceTextOp>) {
        if (stable <= committedWords) return
        commit(joinFrom(words, committedWords, stable), ops)
        committedWords = stable
        segmentSent = true
        composing = false
    }

    private fun commit(text: String, ops: MutableList<VoiceTextOp>) {
        ops += VoiceTextOp.Commit(text)
        written.append(text)
    }

    /**
     * Words [from, to) joined with spaces, with the separator the field needs before them:
     * a space between this segment's pieces, or before the piece that follows [segmentContext]
     * when that ends in a non-space character.
     */
    private fun joinFrom(words: List<String>, from: Int, to: Int): String {
        val body = words.subList(from, to).joinToString(" ")
        val lead = when {
            from > contextWord -> " "
            needsLeadingSpace(body) -> " "
            else -> ""
        }
        return lead + body
    }

    private fun needsLeadingSpace(body: String): Boolean {
        val before = segmentContext ?: return false // BLIND, nothing written yet: never guessed
        if (before.isEmpty() || before.last().isWhitespace()) return false
        // Punctuation that attaches to the previous word ("." "," "?" …) takes no space.
        return body.firstOrNull()?.let { it.isLetterOrDigit() || it in OPENING } ?: false
    }

    private fun caseFirstWord(word: String): String {
        val before = segmentContext ?: return word // BLIND, nothing written yet: keep the engine's casing
        val sentenceStart = SENTENCE_START.containsMatchIn(before) || before.isBlank()
        return when {
            sentenceStart -> word.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            !matchSentenceCase -> word
            isPlainCapitalised(word) && !isFirstPersonI(word) -> word.replaceFirstChar { it.lowercase() }
            else -> word
        }
    }

    companion object {
        /** Characters that open a token and so take a space before them. */
        private const val OPENING = "\"'“‘([{¿¡"

        /** Text before the cursor that ends a sentence (or a line) — capitalise after it. */
        private val SENTENCE_START = Regex("(?:[.!?…]\\s*|\\n\\s*)$")

        /** "Hello", "Hello,", "A" — one leading capital then only non-uppercase letters. */
        fun isPlainCapitalised(word: String): Boolean {
            val letters = word.filter { it.isLetter() }
            return letters.isNotEmpty() && letters[0].isUpperCase() && letters.drop(1).none { it.isUpperCase() }
        }

        /** "I", "I'm", "I'll", "I've", "I'd" (straight or curly apostrophe). */
        fun isFirstPersonI(word: String): Boolean {
            val core = word.trim { !it.isLetterOrDigit() && it != '\'' && it != '’' }
            return core == "I" || Regex("^I['’](m|ll|ve|d)$").matches(core)
        }
    }
}
