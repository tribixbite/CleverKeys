package tribixbite.cleverkeys.autocorrect

import tribixbite.cleverkeys.ProvenanceNote
import tribixbite.cleverkeys.Suggestion
import tribixbite.cleverkeys.SuggestionMeta
import tribixbite.cleverkeys.SuggestionOrigin
import java.lang.ref.WeakReference

/**
 * What pressing SPACE will commit for the tap-typed word being composed (Pixel report
 * 2026-10-11: typing `Helo` highlighted `Hello` in the bar, and space committed `Help`).
 *
 * The suggestion bar used to highlight its first entry — whatever the prediction ranker put
 * there — while space ran a different ranker (`WordPredictor.autoCorrect`). On 2,780 real
 * misspellings the two disagreed 2,053 times (`docs/eval/2026-10-11-dropped-double-autocorrect.md`
 * §2.5). Maintainer decision: the highlighted entry IS what space commits. So both the bar and
 * the space path ask [SpaceCommitResolver.resolve] — one function, one set of guards — and the
 * bar arranges itself around the answer with [BarHighlightPlanner.plan].
 */
data class SpaceCommit(val kind: Kind, val commit: String) {
    enum class Kind {
        /** Space commits the typed word unchanged. */
        KEEP,

        /** Issue #72: an I-word ("i", "im") is re-cased to "I"/"I'm" — checked before autocorrect. */
        CAPITALIZE_I,

        /** Autocorrect replaces the typed word with [commit]. */
        AUTOCORRECT,
    }

    /** True when space will write something other than the typed text. */
    val replaces: Boolean get() = kind != Kind.KEEP
}

/**
 * The single decision for "what does space commit for [typed]". Pure: every editor/predictor
 * dependency is injected, so the bar (worker thread, per keystroke) and the space path (main
 * thread) evaluate exactly the same rule, and JVM tests can drive it with the real dictionary.
 *
 * Guard order mirrors the space path in `SuggestionHandler.handleRegularTyping` as it was
 * before this extraction: I-word capitalization first (works even with autocorrect off), then
 * autocorrect gated on the setting, the terminal-editor exclusion, the non-prose token guard
 * and the unmerged-joiner-stem fragment guard. A RESUMED word (one the user did not type: pasted,
 * or picked up at the caret after a caret move or an input restart) is never replaced, I-casing
 * included (maintainer rule 2026-11-30, after Pixel r36 turned a pasted `zorpf` into `corps`; AOSP
 * LatinIME `Suggest` likewise never auto-corrects while `WordComposer.isResumed()`). The
 * predictor's own guards (min length, already-valid word, frequency floor, disabled/custom words,
 * morphology, possessives) live inside `autoCorrect` and are not duplicated here. One guard on the
 * RESULT does live here, because it needs the contraction predicate the predictor does not have:
 * a typed apostrophe word keeps its apostrophe ([TypedApostropheGuard]).
 */
object SpaceCommitResolver {

    /**
     * @param typed the tracked word exactly as typed (case preserved).
     * @param autocorrectEnabled `config.autocorrect_enabled`.
     * @param inTerminal the editor is a terminal (autocorrect and I-capitalization are off there).
     * @param stemUnmerged the word is only the tail after an apostrophe/hyphen joiner (W7):
     *   a fragment that must be neither autocorrected nor I-capitalized on its own.
     * @param resumed the word at the caret was not typed in this word by the user (pasted, or read
     *   from the editor after a caret move / input restart): space commits it unchanged. A letter
     *   typed or deleted in it makes it the user's (`SuggestionHandler.pendingTypedWord`).
     * @param capitalizeI the I-word re-caser (identity when the setting is off).
     * @param isKnownContraction whether [typed] is a contraction or elision of an active language
     *   typed in full with its apostrophe (`don't`, `c'est`, `l'acqua`: `ContractionManager`'s
     *   typing mappings, primary, secondary and English base). Such a word is kept, as the swipe
     *   commit path already keeps it (r37, Note10+ en+fr: `c'est` became the English list's
     *   `cest`). The I-words still get their capital first (`i'm` → `I'm`).
     *   Also asked of a CORRECTION: an apostrophe word that is not known is only replaced by one
     *   that is, or by its own possessive with the base corrected ([TypedApostropheGuard],
     *   2026-12-01: French only `i'm` became `ibm`, English only `c'est` became `best`).
     * @param isNonProse lazily reads the editor token at the cursor and reports a URL/email/path
     *   context ([AutocorrectContextGuard.isNonProseContext]). Only invoked when autocorrect
     *   would otherwise replace the word, so the common no-correction keystroke does no editor
     *   read.
     * @param autoCorrect the predictor's correction (returns its input when it would not correct).
     * @param possessiveLanguage the typing language forms possessives with `'s` (English), so a
     *   typed possessive may have its base corrected (`embeer's` → `ember's`,
     *   [TypedApostropheGuard] rule 2). The default is the behaviour before the guard; the
     *   handler passes the same English gate as its possessive suggestions.
     * @param languages the active languages as base subtags (`Predictor.correctionLanguages`): a
     *   one-capital Roman ordinal (`Ier`, `Ve`) is French only ([RomanNumeralWord]). Empty is "not
     *   known", the behaviour before languages were consulted.
     */
    fun resolve(
        typed: String,
        autocorrectEnabled: Boolean,
        inTerminal: Boolean,
        stemUnmerged: Boolean,
        resumed: Boolean,
        capitalizeI: (String) -> String,
        isKnownContraction: (String) -> Boolean,
        isNonProse: () -> Boolean,
        autoCorrect: (String) -> String,
        possessiveLanguage: Boolean = true,
        languages: Set<String> = emptySet(),
    ): SpaceCommit {
        if (typed.isEmpty() || inTerminal || stemUnmerged || resumed) return SpaceCommit(SpaceCommit.Kind.KEEP, typed)

        val iWord = capitalizeI(typed)
        if (iWord != typed) return SpaceCommit(SpaceCommit.Kind.CAPITALIZE_I, iWord)

        // An upper-case Roman numeral or ordinal (`XIX`, `IVe`) and a two-letter acronym (`NT`,
        // `TV`) are typed on purpose ([RomanNumeralWord], [TwoLetterAcronym]).
        if (autocorrectEnabled && !isKnownContraction(typed) && !RomanNumeralWord.matches(typed, languages) && !TwoLetterAcronym.matches(typed)) {
            val corrected = autoCorrect(typed)
            // A typed apostrophe word that is no contraction of an active language (`i'm` with
            // only French, `c'est` with only English) is left as typed unless the correction is
            // itself such a contraction or only repairs a possessive's base ([TypedApostropheGuard]).
            if (corrected != typed && TypedApostropheGuard.allows(typed, corrected, possessiveLanguage, isKnownContraction) && !isNonProse()) {
                // Same post-processing the space path always applied to a correction.
                val committed = capitalizeI(preserveCapitalization(typed, corrected))
                return SpaceCommit(SpaceCommit.Kind.AUTOCORRECT, committed)
            }
        }
        return SpaceCommit(SpaceCommit.Kind.KEEP, typed)
    }

    /**
     * Carry the typed word's capitalization pattern onto a correction: ALL CAPS ("TEH" → "THE"),
     * Title Case ("Teh" → "The"), otherwise the correction as given.
     */
    fun preserveCapitalization(original: String, corrected: String): String {
        if (original.isEmpty() || corrected.isEmpty()) return corrected
        return when {
            original.all { !it.isLetter() || it.isUpperCase() } -> corrected.uppercase()
            original[0].isUpperCase() -> corrected.replaceFirstChar { it.uppercaseChar() }
            else -> corrected
        }
    }
}

/**
 * Arranges the tap-typing bar so its highlighted entry is what space will commit.
 *
 * - A replacement ([SpaceCommit.replaces]) goes to slot 0 and is highlighted: an entry already
 *   listed under any casing is MOVED (keeping its score and provenance) and shown exactly as it
 *   will be committed; an absent one is INSERTED with a [SuggestionOrigin.TYPO_CORRECTION] meta
 *   naming the typed text. Nothing else is reordered or dropped — the prediction ranking is
 *   untouched, only the commit target is pulled forward.
 * - No replacement: the highlight goes to the entry that IS the typed word (exact text), wherever
 *   the ranker put it, or to nothing when the typed word is not listed. A completion such as
 *   `hello` for typed `hel` is never highlighted, because space would not commit it.
 */
object BarHighlightPlanner {

    data class Plan(
        val words: List<String>,
        val scores: List<Int>,
        val metas: List<SuggestionMeta>,
        /** Index of the entry rendered as the "space commits this" item, or null for none. */
        val highlightIndex: Int?,
    )

    /**
     * @param words/scores/metas the bar lists, aligned (same size).
     * @param typed the typed word as tracked (case preserved).
     * @param commit the [SpaceCommitResolver] answer for [typed].
     */
    fun plan(
        words: List<String>,
        scores: List<Int>,
        metas: List<SuggestionMeta>,
        typed: String,
        commit: SpaceCommit,
    ): Plan {
        require(words.size == scores.size && words.size == metas.size) {
            "bar lists must be aligned (words=${words.size} scores=${scores.size} metas=${metas.size})"
        }
        if (!commit.replaces) {
            val idx = words.indexOfFirst { it == typed && isPlainWord(it) }
            return Plan(words, scores, metas, idx.takeIf { it >= 0 })
        }

        val target = commit.commit
        val existing = words.indexOfFirst { isPlainWord(it) && it.equals(target, ignoreCase = true) }
        val outWords = words.toMutableList()
        val outScores = scores.toMutableList()
        val outMetas = metas.toMutableList()
        if (existing >= 0) {
            outWords.removeAt(existing)
            val score = outScores.removeAt(existing)
            val meta = outMetas.removeAt(existing)
            outWords.add(0, target)
            outScores.add(0, score)
            outMetas.add(0, meta)
        } else {
            outWords.add(0, target)
            // Never outranked on the debug-score display by an entry it is placed before.
            outScores.add(0, scores.maxOrNull() ?: 0)
            outMetas.add(
                0,
                if (commit.kind == SpaceCommit.Kind.AUTOCORRECT) {
                    SuggestionMeta(SuggestionOrigin.TYPO_CORRECTION, note = ProvenanceNote.TypoCorrectionOf(typed))
                } else {
                    SuggestionMeta(SuggestionOrigin.DICTIONARY_PREFIX)
                }
            )
        }
        return Plan(outWords, outScores, outMetas, 0)
    }

    /** Protocol entries (add-to-dictionary, exact-add, swipe preference) are never commit targets. */
    private fun isPlainWord(wire: String): Boolean = Suggestion.parse(wire) is Suggestion.Word
}

/**
 * Memo of `autoCorrect(word)` so the space path reuses the result the bar computed for the same
 * word instead of sweeping the dictionary a second time (and so the two cannot diverge through a
 * second evaluation). Keyed on the exact word, the predictor instance and a [fingerprint] of every
 * setting `autoCorrect` reads; any mismatch recomputes. Dictionary edits are covered by the
 * caller clearing the memo at every new word and at every cursor-sync re-read ([clear]).
 *
 * Thread-safe: the bar fills it on the prediction worker, the space path reads it on the main
 * thread; the single entry is an immutable snapshot behind a volatile reference.
 *
 * Ownership (2026-11-26 memory analysis, defect 1): the owner is only an identity key and is held
 * WEAKLY. A framework JNI global keeps a retired service reachable, and a strong owner here kept
 * the retired predictor and its dictionary (18 MiB of English on the Saga) alive with it. [close]
 * is the owner's terminal shutdown: the memo empties and a late fill stores nothing.
 */
class AutocorrectMemo {
    private class Entry(
        val word: String,
        val owner: WeakReference<Any>,
        val fingerprint: Any,
        val result: String,
    )

    @Volatile private var entry: Entry? = null
    @Volatile private var closed = false

    /** Returns the memoized correction for [word], computing (and storing) it on a miss. */
    fun get(word: String, owner: Any, fingerprint: Any, compute: (String) -> String): String {
        entry?.let { e ->
            if (e.word == word && e.owner.get() === owner && e.fingerprint == fingerprint) return e.result
        }
        val result = compute(word)
        if (!closed) {
            entry = Entry(word, WeakReference(owner), fingerprint, result)
            // A close() between the check and the write must still win.
            if (closed) entry = null
        }
        return result
    }

    fun clear() {
        entry = null
    }

    /** Terminal: empties the memo and stops it storing (the owning handler's shutdown). */
    fun close() {
        closed = true
        entry = null
    }

    /** True while no correction is memoized (test hook). */
    @androidx.annotation.VisibleForTesting
    internal val isEmpty: Boolean get() = entry == null
}
