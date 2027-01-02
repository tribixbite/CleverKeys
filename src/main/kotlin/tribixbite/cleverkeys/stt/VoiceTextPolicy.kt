package tribixbite.cleverkeys.stt

/**
 * Where dictated text goes, as the voice controller classifies the focused editor.
 * Mirrors the keyboard's own routing rules (.claude/skills/ime-key-routing/SKILL.md).
 */
enum class VoiceFieldKind {
    /** An ordinary app editor: readable, composing text allowed. */
    TEXT,

    /**
     * A terminal or a blind REMOTE field (`TerminalUtils.editorKind` != TEXT): nothing may be
     * rewritten once sent, so only final words are appended and no composing span is used.
     */
    BLIND,

    /**
     * One of the keyboard's own inline fields (clipboard search/editor/tag, emoji or GIF
     * search). They have no composing spans; final words are inserted through the inline-field
     * path, partials are shown in the suggestion bar only.
     */
    INLINE,

    /** A password field: dictation is refused (speech is audible; the field is secret). */
    PASSWORD,
}

/** One edit the controller applies to the field, in order. */
sealed interface VoiceTextOp {
    /** Insert [text] permanently. In a TEXT field it replaces any composing span. */
    data class Commit(val text: String) : VoiceTextOp

    /** Show [text] as the (underlined, replaceable) composing span. TEXT fields only. */
    data class SetComposing(val text: String) : VoiceTextOp

    /** Remove the composing span's text without committing it (cancel, or empty final). */
    data object ClearComposing : VoiceTextOp

    /**
     * Keep the composing span's text as ordinary text (its underline goes). Never inserts or
     * deletes anything, so it is safe wherever the caret or the selection is by now.
     */
    data object FinishComposing : VoiceTextOp
}

/**
 * The final text of a segment that was cut at the engine's length limit while the speaker was
 * still speaking ([SegmentEvent.End.midSpeech]), not at a pause.
 *
 * An engine decodes each segment as a whole utterance and so ends it like a sentence; at such a
 * cut the speaker was in mid-sentence more often than not, and the text read "…at least had.
 * Been removed…" (Pixel 8 Pro, 2026-12-30, both engines). The closing `.`, `!`, `?` or `…` of
 * the last word is dropped; [VoiceTextPlanner] with `matchSentenceCase` (the keyboard always
 * sets it) then lowers the next segment's capital by its own rule, because the text before it
 * no longer ends a sentence. Commas and marks inside the segment stay. A last word the editor
 * already holds keeps its mark (committed words are never rewritten): the planner skips words
 * it has committed. A last word with a full stop inside it ("U.S.", "a.m.") is an abbreviation
 * and is left alone.
 *
 * The costs, accepted: a sentence that does end at the cut with the next one following at once
 * loses its full stop; "Dr." before the cut loses its dot; and a proper noun that opens the
 * next segment is lowered like any other capital (the planner spares only "I" and words such
 * as "iPhone"). Only a mark that is the word's last character is dropped (`had."` stays). The
 * marks are the ones the planner's own sentence rule knows ([SENTENCE_MARKS]), the fullwidth
 * 。！？ among them. Those are units of their own, so a run of them ("！？") goes as a whole.
 */
fun SpeechHypothesis.withoutClosingSentenceMark(): SpeechHypothesis {
    val kept = units.toMutableList()
    var changed = false
    while (kept.isNotEmpty()) {
        val last = kept.last()
        val trimmed = last.text.trimEnd { it in SENTENCE_MARKS }
        if (trimmed.length == last.text.length || '.' in trimmed) break
        changed = true
        kept.removeAt(kept.lastIndex)
        if (trimmed.isNotEmpty()) {
            kept += last.copy(text = trimmed)
            break
        }
        // A last "word" that was only marks ("…") goes entirely, and with it the marks it was
        // glued to; one that stood alone leaves the word before it as it is.
        if (last.spaceBefore) break
    }
    if (!changed) return this
    return SpeechHypothesis(SpeechUnits.join(kept), stableWordCount.coerceAtMost(kept.size), isFinal)
}

/** What ends a sentence, in Latin and in Chinese and Japanese text. */
private const val SENTENCE_MARKS = ".!?…。！？"

/**
 * Turns a listening period's hypotheses into editor operations for one field (pure;
 * `VoiceTextPolicyTest`).
 *
 * A period is one or more speech segments (FR-10): each segment's hypotheses come from a fresh
 * engine session and count words from zero; [onSegmentEnd] commits a finished segment and the
 * next starts at the end of what was written. The period's last segment ends with the final
 * hypothesis through [onHypothesis].
 *
 * Conventions applied, all read from the text before the cursor captured when listening
 * started ([textBefore]; null when unknown: BLIND fields, which are never read, and editors
 * that did not answer the read) followed by everything this planner committed since (the
 * keyboard knows its own text, even in a blind field):
 *  - **Spacing**: a leading space when the dictation would otherwise fuse with the preceding
 *    character; units of one segment are joined as the engine spaced them ([SpeechUnits]);
 *    [trailingSpace] (the user's "auto space after a suggestion") adds one after each segment's
 *    final text in TEXT fields, so the next segment needs no leading space and none is ever
 *    doubled. Chinese and Japanese put nothing between sentences: neither space is written between
 *    two of their characters or after one of their marks. Thai, Lao, Khmer and Burmese get both
 *    like Latin text: they write no space between words but one between clauses, and a segment
 *    (speech up to a pause) is nearest to a clause.
 *  - **Capitalisation**: engines capitalise each utterance's (so each segment's) first word.
 *    Mid-sentence (the text before does not end a sentence) that capital is undone when
 *    [matchSentenceCase] is on — except for "I"-forms and words that are not plain capitalised
 *    (acronyms, "iPhone"). At a sentence start (after the engine's own `.`, `?`, `!` too) the
 *    first letter is capitalised. A blind field's first segment keeps the engine's casing (no
 *    context); later segments follow the planner's own text. A first word glued to a script
 *    without case ("Tシャツ", "iPhoneを") is never changed: its capital is spelling.
 *  - **Stability**: stable words are committed as they arrive; in TEXT fields the pending tail
 *    is composing text. BLIND and INLINE fields receive stable words only (append-only).
 *  - **Cancel** drops the composing tail; committed words stay (they were the user's to keep).
 *  - **The user edits by hand** ([onManualEdit]): the composing tail becomes committed text, and the
 *    rest of the segment is appended word by word like in a blind field (a new composing span would
 *    be replaced by the user's next key). Spacing and case then follow the text as it is after the
 *    edit ([refreshContext]).
 */
class VoiceTextPlanner(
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

    /** The user edited the field: [segmentContext] no longer ends where the caret is. */
    var contextStale = false
        private set

    /** True while a composing span holds text. */
    private var composing = false

    /** Everything committed this period (the keyboard's own text after [textBefore]). */
    private val written = StringBuilder()

    /** The text before the current segment: null only for a blind field before any commit. */
    private var segmentContext: String? = textBefore

    /** Words of the phrase being spoken are in the field and more of it may follow. */
    val phraseOpen: Boolean get() = !finished && (committedWords > 0 || composing)

    /** True once the final hypothesis was applied; later calls are no-ops. */
    var finished = false
        private set

    /** The operations for [hypothesis] (a partial or the period's final result). */
    fun onHypothesis(hypothesis: SpeechHypothesis): List<VoiceTextOp> {
        if (finished || kind == VoiceFieldKind.PASSWORD) return emptyList()
        val words = casedUnits(hypothesis)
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
        val ops = finalOps(casedUnits(hypothesis))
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
        contextStale = kind != VoiceFieldKind.BLIND // a blind field is never read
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
        contextStale = false
        if (before == null) return
        textBefore = before
        written.setLength(0)
        segmentContext = before
        contextWord = committedWords
        segmentSent = false
    }

    /** The operations that abandon the session: the composing tail goes, commits stay. */
    fun onCancel(): List<VoiceTextOp> {
        finished = true
        if (!composing) return emptyList()
        composing = false
        return listOf(VoiceTextOp.ClearComposing)
    }

    private fun casedUnits(hypothesis: SpeechHypothesis): List<SpeechUnit> {
        val units = hypothesis.units
        val first = units.firstOrNull() ?: return units
        if (units.size > 1 && !units[1].spaceBefore) return units // glued: see the class comment
        // TODO: a hypothesis of "T" alone, committed in mid-sentence, is lowered here before the
        //  next pass says "Tシャツ", and "tシャツ" stays. Two passes must agree on the lone letter,
        //  so it takes a pause right after it. Holding such a unit back would delay every first
        //  word of dictated Latin text by a pass (test: knownLimitALatinLetterCommitted…).
        return listOf(first.copy(text = caseFirstWord(first.text))) + units.drop(1)
    }

    /** Commit every word of a segment's final, drop a leftover composing span, auto-space. */
    private fun finalOps(words: List<SpeechUnit>): List<VoiceTextOp> {
        val ops = ArrayList<VoiceTextOp>(3)
        commitThrough(words, words.size, ops)
        if (composing) {
            ops += VoiceTextOp.ClearComposing
            composing = false
        }
        // After Chinese or Japanese the next segment decides: a Latin one brings its own space.
        if (trailingSpace && kind == VoiceFieldKind.TEXT && segmentSent && !SpeechUnits.endsCjk(written)) commit(" ", ops)
        return ops
    }

    /** Commit words up to [stable] that are not committed yet. */
    private fun commitThrough(words: List<SpeechUnit>, stable: Int, ops: MutableList<VoiceTextOp>) {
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
     * Words [from, to) joined, with the separator the field needs before them: between this
     * segment's pieces the space the engine wrote, if any; before the piece that follows
     * [segmentContext] a space when that ends in a non-space character.
     */
    private fun joinFrom(words: List<SpeechUnit>, from: Int, to: Int): String {
        val space = if (from > contextWord) words[from].spaceBefore else needsLeadingSpace(words, from)
        return (if (space) " " else "") + SpeechUnits.join(words.subList(from, to))
    }

    private fun needsLeadingSpace(words: List<SpeechUnit>, from: Int): Boolean {
        val before = segmentContext ?: return false // BLIND, nothing written yet: never guessed
        if (before.isEmpty() || before.last().isWhitespace()) return false
        val next = words[from]
        if (SpeechUnits.meetWithoutSpace(before, next.text)) return false
        // After the user's edit the segment goes on in the middle: text the engine glued to the
        // word before it stays glued when such a character is still what stands there.
        if (from > 0 && !next.spaceBefore && SpeechUnits.endsSpaceless(before)) return false
        // Punctuation that attaches to the previous word ("." "," "?" …) takes no space.
        val first = next.text.codePointAt(0)
        return SpeechUnits.isLetterOrDigit(first) || OPENING.indexOf(next.text[0]) >= 0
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
        private val SENTENCE_START = Regex("(?:[$SENTENCE_MARKS]\\s*|\\n\\s*)$")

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
