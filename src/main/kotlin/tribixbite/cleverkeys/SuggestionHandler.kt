package tribixbite.cleverkeys

import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import tribixbite.cleverkeys.ml.PlaygroundTraceRecorder
import tribixbite.cleverkeys.ml.SwipeMLData
import tribixbite.cleverkeys.autocorrect.AutocorrectContextGuard
import tribixbite.cleverkeys.autocorrect.AutocorrectMemo
import tribixbite.cleverkeys.autocorrect.AutocorrectSentenceContext
import tribixbite.cleverkeys.autocorrect.IWordCapital
import tribixbite.cleverkeys.autocorrect.AutocorrectTuning
import tribixbite.cleverkeys.autocorrect.BarHighlightPlanner
import tribixbite.cleverkeys.autocorrect.SpaceCommit
import tribixbite.cleverkeys.autocorrect.SpaceCommitResolver
import tribixbite.cleverkeys.swipe.ContractionContextChooser
import tribixbite.cleverkeys.swipe.SwipeContextRescorer
import tribixbite.cleverkeys.swipe.SwipeSentenceContext
import tribixbite.cleverkeys.swipe.SwipeContractionPolicy
import tribixbite.cleverkeys.swipe.ctc.CtcLanguageSupport

/**
 * Handles suggestion selection, prediction display, and text completion logic.
 *
 * This class centralizes all logic related to:
 * - Suggestion bar updates and auto-insertion
 * - Prediction results from the swipe/typing engines
 * - Autocorrect for typing and swipe predictions
 * - Context tracking updates
 * - Text replacement and deletion (Termux-aware)
 * - Regular typing prediction updates
 *
 * Responsibilities:
 * - Display predictions in suggestion bar
 * - Auto-insert top predictions after swipe
 * - Handle manual suggestion selection
 * - Apply autocorrect to typed/predicted words
 * - Manage word deletion and replacement
 * - Update context tracker with completed words
 * - Handle Termux mode special cases
 *
 * NOT included (remains in CleverKeysService):
 * - InputMethodService lifecycle methods
 * - View creation and inflation
 * - Configuration management
 *
 * This class is extracted from CleverKeysService.java for better separation of concerns
 * and testability (v1.32.361).
 */
class SuggestionHandler(
    private val context: Context,
    private var config: Config,
    private val contextTracker: PredictionContextTracker,
    private val predictionCoordinator: PredictionCoordinator,
    private val contractionManager: ContractionManager,
    private val keyeventhandler: KeyEventHandler
) : KeyEventHandler.LearningHooks {
    companion object {
        /** The bar generation recorded when no bar is attached (the echo skip compares it). */
        private const val NO_BAR_GENERATION = -1

        /** How long the empty-slate message ("No word found…", F12) stays in the bar, ms. */
        private const val NO_WORD_FOUND_MESSAGE_MS = 2000L

        /**
         * THE "typed contraction or elision of an active language" predicate (r37, extended by
         * audit A.4): the space commit, the bar injection and the add prompt all read it through
         * [isTypedKnownContraction]. A shipped contraction display form ([contractions], `’` read
         * as `'`), or an elision by rule ([Predictor.isKnownElision]).
         */
        internal fun typedFormIsKnownContraction(word: String, contractions: ContractionManager, predictor: Predictor?): Boolean {
            val normalized = word.replace('’', '\'')
            if ('\'' !in normalized) return false
            return contractions.isKnownContraction(normalized) || predictor?.isKnownElision(word) == true
        }

        /**
         * Is [word] known for the dictionary OFFERS — the "Add … to dictionary?" prompt after a
         * space and the bar's exact-add chip (audit A.5 invariants 1 and 2, 2026-11-30)? The
         * dictionary ([Predictor.isInDictionary], field flag for learned history), the exact-case
         * user word, a typed contraction or elision ([typedFormIsKnownContraction]), and the
         * learning gate ([Predictor.isInCombinedDictionary]): before the gate was asked, a word
         * the keyboard learns as known was still offered as unknown (`well-known` prompted and
         * chipped, `kids'` chipped, because the dictionary check has no compound or possessive
         * rule). No predictor yet → known (never offer), as before.
         */
        internal fun isKnownForDictionaryOffers(
            word: String,
            predictor: Predictor?,
            isUserWord: (String) -> Boolean,
            contractions: ContractionManager,
            fieldAllowsPersonalizedLearning: Boolean = true,
        ): Boolean {
            if (predictor == null) return true
            return predictor.isInDictionary(word, fieldAllowsPersonalizedLearning) ||
                isUserWord(word) ||
                typedFormIsKnownContraction(word, contractions, predictor) ||
                predictor.isInCombinedDictionary(word)
        }

        /** Apostrophes a word can carry (`cat's`, `cat’s`), for [wordStandsAtEnd]'s word run. */
        private val WORD_APOSTROPHES = charArrayOf('\'', '\u2019')
        private const val TAG = "SuggestionHandler"

        /** A suffix edit stamps at most: pre-edit caret, owned-tail selection, final caret. */
        private const val MAX_SUFFIX_CALLBACKS = 3

        /**
         * W7 (learning-system audit 2026-09-26): characters that JOIN two letter runs into one
         * word — apostrophes (`don't`, `l'homme`, curly `don’t`) and the hyphen (`co-op`). Same
         * set the #78 editor-scan fallback in [onSuggestionSelected] treats as word characters.
         * The typing tracker still resets its partial at a joiner (prediction behaviour is
         * unchanged); only what reaches the LEARN funnel is joined.
         */
        internal fun isIntraWordJoiner(c: Char): Boolean = c == '\'' || c == '’' || c == '-'

        /**
         * W7: the token to learn when a word was typed as `stem` (ending in a joiner, e.g.
         * `don'`) followed by the letter run [word]. Cursor-sync may already have merged the
         * two — it reads the editor, where `don't` is one word — in which case [word] already
         * starts with the stem and is returned as-is.
         */
        internal fun joinedLearnToken(stem: String?, word: String): String = when {
            stem == null -> word
            word.startsWith(stem) -> word
            else -> stem + word
        }

        /**
         * W7: a leading/trailing joiner is punctuation, not part of the word (`kids'` → `kids`).
         * A dangling Persian half-space is trimmed too (`می‌` + space learns `می`): at a word edge
         * U+200C never joins anything ([WordChars]). The same holds for a dangling Bengali ZWJ
         * (`র‍` + space learns `র`).
         */
        internal fun trimJoiners(token: String): String =
            token.trim { isIntraWordJoiner(it) || it == WordChars.ZWNJ || it == WordChars.ZWJ }

        /**
         * The Termux package retained for test/editor fixtures; live detection is shared
         * with clipboard handling through TerminalUtils. See [isTerminalEditor] for the ARC-007 decision record.
         */
        const val TERMUX_PACKAGE = "com.termux"

        /**
         * L5: how many chars to read before a parked cursor for next-word
         * context — enough for the [LearningGate.CONTEXT_WINDOW] trailing
         * words plus the sentence tail they sit in.
         */
        private const val EDITOR_PARK_CONTEXT_CHARS = 96

        /**
         * Characters on each side of the caret a dismissable bar prompt's anchor holds (D4). Wide
         * enough that a caret placed elsewhere in real text never shows the same surroundings.
         */
        private const val PROMPT_ANCHOR_CHARS = 48

        /**
         * Characters read before a word being added to the personal dictionary, beyond the word
         * itself, to find the sentence boundary in front of it ([userWordStorageForm]): room for
         * the separator typed after the word, the previous sentence's end and its spacing.
         */
        private const val USER_WORD_CASING_CONTEXT_CHARS = 48

        /**
         * Apply shift/caps-lock-at-swipe-start transformation to a prediction.
         *
         * v1.33.9: Used for both the auto-inserted top prediction and the alternates shown in
         * the suggestion bar so every entry shares the same casing.
         *
         * WP9 step 3 (2026-07-20): relocated verbatim from InputCoordinator.applyShiftTransformation.
         * SuggestionHandler now OWNS this transform; the swipe request carries the shift state
         * (threaded through handleSwipeTyping → AsyncPredictionHandler → handlePredictionResults)
         * instead of the transform reading InputCoordinator's private fields. Pure (no instance
         * state) so it is a companion function callable by both pipelines during the migration.
         *
         * Semantics (unchanged): caps-lock wins over shift; caps-lock uppercases the whole word;
         * shift capitalizes only the first letter (no-op if already uppercase); neither → verbatim.
         *
         * @param word Prediction word to transform.
         * @param shiftActive True if shift was latched (single tap) when the swipe started.
         * @param shiftLocked True if shift was LOCKED (caps lock) when the swipe started.
         */
        fun applyShiftTransformation(word: String, shiftActive: Boolean, shiftLocked: Boolean): String {
            return when {
                shiftLocked -> {
                    // Caps Lock: uppercase entire word
                    word.uppercase(java.util.Locale.getDefault())
                }
                shiftActive -> {
                    // Shift: capitalize first letter only
                    word.replaceFirstChar {
                        if (it.isLowerCase()) it.titlecase(java.util.Locale.getDefault()) else it.toString()
                    }
                }
                else -> word
            }
        }

        /**
         * Whether the swipe bar may be augmented with generated possessive forms, given the
         * ACTIVE dictionary language.
         *
         * ENGLISH ONLY: [ContractionManager.generatePossessive] applies English `'s` morphology.
         * Before the geometric engine, swipe was QWERTY-only and de-facto English-dominant, so
         * the augmentation ran unconditionally; on non-QWERTY layouts it fabricates junk like
         * "дом's" / "maison's". The gate (`b2d7b908`) therefore also removed possessives from
         * the swipe path for fr/es-on-QWERTY users — deliberate: those forms were wrong there
         * too (audit n-1).
         *
         * A null language (no DictionaryManager yet — early startup, unit contexts) is treated
         * as English, preserving the pre-gate behavior in en-only contexts.
         *
         * Pure + extracted so both sides of the gate are pinned by runPureTests
         * (`PipelineOracleJvmTest`) without standing up a DictionaryManager.
         */
        internal fun shouldAugmentPossessives(activeLanguage: String?): Boolean =
            (activeLanguage ?: "en") == "en"

        /**
         * Whether the candidate at [index] may receive an English possessive form, given the
         * PER-WORD source languages a dual-language decode attaches to its slate (CK-150-024).
         *
         * [shouldAugmentPossessives] answers the same question for a slate whose words all come
         * from one lexicon; it cannot answer it for a merged en+fr slate, where the two candidates
         * sitting side by side need OPPOSITE answers. With `enable_multilang` on, the
         * `CtcRankMerger` output is exactly that slate, and gating it on the primary language
         * gives every French word an English `'s` (en primary) or strips the English words of
         * theirs (fr primary) — both wrong, in the same slate.
         *
         * A null [languages] means "no per-word information", which is every single-language path:
         * the caller keeps using [shouldAugmentPossessives] and this function is not consulted.
         * A non-null but short list yields false for the missing tail — a slate whose language
         * labels ran out is not a slate to apply English morphology to on a guess.
         *
         * Codes are compared after [CtcLanguageSupport.normalize] so a region-tagged `en-GB`
         * still reads as English.
         */
        internal fun shouldAugmentPossessiveAt(languages: List<String>?, index: Int): Boolean {
            if (languages == null) return true
            return CtcLanguageSupport.normalize(languages.getOrNull(index)) == "en"
        }

        /**
         * Editor characters read for the `its` / `it's` chooser's previous word: enough to reach
         * back past one long word and its punctuation to the sentence-segment boundary.
         */
        private const val CONTRACTION_CONTEXT_CHARS = 64

        /** How many leading bar words the D1 possessive augment considers (clutter bound). */
        internal const val POSSESSIVE_AUGMENT_WINDOW = 3

        /** Score gap below its base at which a D1-generated possessive is appended. */
        internal const val POSSESSIVE_AUGMENT_SCORE_GAP = 10

        /**
         * The D1 possessive forms to APPEND to [predictions] — the pure core of
         * [augmentPredictionsWithPossessives], extracted so the swipe overlay's interaction
         * with it is pinned in `runPureTests` (`ContractionOverlayTest`).
         *
         * For each of the first [POSSESSIVE_AUGMENT_WINDOW] words eligible under
         * [shouldAugmentPossessiveAt], [generate] proposes a possessive; it is returned (score =
         * base − [POSSESSIVE_AUGMENT_SCORE_GAP]) only when no word ALREADY in [predictions]
         * equals it case-insensitively. That dedupe is what keeps a possessive the swipe
         * overlay spliced beside a confident base (`teams` → `team's` at slot 1, see
         * `ContractionOverlay`) from gaining a second copy when a later slot (`team`) generates
         * the same form — and because the result is only ever appended, the augment can never
         * move that spliced copy back to the tail either.
         *
         * @param generate the possessive rule, `ContractionManager.generatePossessive` in
         *   production (null = no possessive for this word).
         * @return (possessive, score) pairs in window order; empty when nothing is added.
         */
        internal fun possessiveAdditions(
            predictions: List<String>,
            scores: List<Int>,
            languages: List<String>?,
            generate: (String) -> String?,
        ): List<Pair<String, Int>> {
            if (predictions.isEmpty()) return emptyList()
            val additions = ArrayList<Pair<String, Int>>(POSSESSIVE_AUGMENT_WINDOW)
            for (i in 0 until minOf(POSSESSIVE_AUGMENT_WINDOW, predictions.size)) {
                // A non-English word in a merged slate must not grow an English `'s`
                // (CK-150-024). The loop CONTINUES rather than breaking: the window is about
                // clutter, and a French rank-1 must not cost the English rank-2 its possessive.
                if (!shouldAugmentPossessiveAt(languages, i)) continue
                val possessive = generate(predictions[i]) ?: continue
                // Checked against the ORIGINAL slate only — behavior-identical to the loop this
                // was extracted from. The slate is already case-insensitively unique (the swipe
                // overlay dedups on emit), so two window words cannot generate the same form.
                if (predictions.any { it.equals(possessive, ignoreCase = true) }) continue
                // Slightly lower score than the base word (the base word is more common).
                additions.add(possessive to scores.getOrElse(i) { 128 } - POSSESSIVE_AUGMENT_SCORE_GAP)
            }
            return additions
        }
    }

    /**
     * Issue #72: Capitalize "I" words if the setting is enabled.
     * Transforms "i" → "I", "i'm" → "I'm", "i'll" → "I'll", etc.
     *
     * @param word Word to potentially capitalize
     * @return Capitalized word if it's an I-word, otherwise unchanged
     */
    /**
     * Reorder the engine slate by learned context, or return it UNTOUCHED.
     *
     * Step 4 of `docs/specs/ctc-context-rescoring-and-tunables.md`. The §3 gates are evaluated
     * here, at the call site, exactly as the other learned-data read paths do:
     *
     *  1. **Feature pref** `swipe_context_rescoring` — default false.
     *  2. **M5 incognito field** — an `IME_FLAG_NO_PERSONALIZED_LEARNING` field must not have its
     *     ranking personalised either. Same contract as next-word.
     *  3. **The master + feature learning gate**, fail-closed on a null config (M2) — applied
     *     inside [WordPredictor.getSwipeContextEvidence], the class that owns the config.
     *  4. **Password fields**: `handleSwipePredictionResults` returns before this for them unless
     *     `swipe_on_password_fields` is on, and in that case it skips this call (audit W8,
     *     2026-09-26 — the earlier "covered structurally" claim missed the opt-in).
     *
     * **A failing gate means the rescorer is NOT CALLED** — not "called with weight zero". The
     * original list references flow onward, which is what makes the learning-OFF output
     * byte-identical to today's rather than merely equal by arithmetic.
     *
     * @param languages optional per-word source languages parallel to [words] (CK-150-024); it is
     *   permuted with them so the possessive gate downstream still reads each word's OWN label.
     * @return the (possibly reordered) words, their scores, their languages, and the index the
     *   promoted candidate came from when context moved rank 1 — null when rank 1 is unchanged.
     */
    private fun rescoreWithContext(
        words: List<String>,
        scores: List<Int>?,
        languages: List<String>?,
    ): RescoredSlate {
        val originalScores = scores ?: emptyList()
        val unchanged = RescoredSlate(words, originalScores, languages, null)

        if (!config.swipe_context_rescoring) return unchanged
        if (!fieldAllowsPersonalizedLearning) return unchanged // M5
        // Parallel lists are the precondition for reordering by permutation; a mismatch means
        // some upstream path built them independently, and silently reordering one would
        // misalign words from their scores.
        if (words.size < 2 || originalScores.size != words.size) return unchanged

        val predictor = predictionCoordinator.getWordPredictor() ?: return unchanged
        val contextWords = contextTracker.getContextWords().toList()
        // null = do not rescore (gate failed, or the stores are cold and a lookup would block the
        // main thread). A list containing `Evidence.NONE` entries means rescore — those candidates
        // simply had nothing learned. See the accessor's KDoc for why the two are distinct.
        val evidence = predictor.getSwipeContextEvidence(words, contextWords) ?: return unchanged

        val order = SwipeContextRescorer.rescoreOrder(originalScores, evidence)
        // The rescorer returns the identity permutation whenever nothing was learned, so this
        // check keeps the untouched-references guarantee without depending on that being true.
        if (order == words.indices.toList()) return unchanged

        vlog { "SWIPE context rescoring reordered the slate: $order" }
        return RescoredSlate(
            order.map { words[it] },
            order.map { originalScores[it] },
            // Same permutation, so word[i] and language[i] stay the same candidate. Only applied
            // when the label list actually covers the slate; a mismatched-length list is dropped
            // rather than silently re-associated (CK-150-024).
            languages?.takeIf { it.size == words.size }?.let { labels -> order.map { labels[it] } },
            order.first().takeIf { it != 0 },
        )
    }

    /**
     * [slate] re-ranked by how well each word follows the word before the cursor
     * ([SwipeSentenceContext]; shipped data only, so the learning gates do not apply), or [slate]
     * itself when nothing moves. It leaves the slate alone unless:
     *  - the CTC decoder produced it (the weight was measured on that decoder's scores);
     *  - it is a single-language slate (a merged one is ranked by position, not score) in a language
     *    that has a model ([SwipeSentenceContext.CORPUS_TOKENS]: English, German);
     *  - the field is an ordinary text editor, whose text before the cursor can be trusted;
     *  - slot 0 is not a user word, which is the user's explicit choice.
     * The caller skips it for password fields.
     */
    private fun rankBySentence(
        slate: RescoredSlate,
        ic: InputConnection?,
        editorInfo: EditorInfo?,
        origin: SuggestionOrigin?,
        activeLanguage: String?,
    ): RescoredSlate {
        if (origin != SuggestionOrigin.CTC || slate.languages != null || slate.words.size < 2) return slate
        val language = SwipeContractionPolicy.baseSubtag(activeLanguage)
        if (language !in SwipeSentenceContext.CORPUS_TOKENS) return slate
        if (TerminalUtils.editorKind(editorInfo, config.custom_terminal_packages) != TerminalUtils.EditorKind.TEXT) {
            return slate
        }
        val lm = BigramModel.getInstance(context).swipeLmFor(context, language) ?: return slate
        // Before the editor read, which costs a round-trip to the app on the main thread.
        if (predictionCoordinator.getDictionaryManager()?.isUserWordIgnoringCase(slate.words[0]) == true) return slate
        val previous = ContractionContextChooser.previousWord(editorTextBeforeCursor(ic, CONTRACTION_CONTEXT_CHARS))
            ?.takeIf(lm::hasContext) ?: return slate
        val order = SwipeSentenceContext.order(slate.words, slate.scores) { SwipeSentenceContext.ratio(lm, previous, it) }
            ?: return slate
        vlog { "SWIPE sentence context reordered the slate: $order" }
        return RescoredSlate(
            order.map { slate.words[it] },
            order.map { slate.scores[it] },
            null,
            // A learned promotion keeps its note only while it still holds rank 1.
            slate.promotedIndex.takeIf { order.first() == 0 },
        )
    }

    /**
     * [slate] with slots 0 and 1 swapped when they are `its` / `it's` and the previous word's
     * stored continuations prefer slot 1's form ([ContractionContextChooser] with
     * [ContractionContextChooser.SHIPPED]; eval doc `docs/eval/2026-10-07-apostrophe-context.md` §8).
     * Otherwise [slate] itself is returned, so a no-op leaves every reference untouched.
     *
     * The previous word is read from the EDITOR, sentence-segment aware
     * ([ContractionContextChooser.previousWord]): the context tracker does not reset at a sentence
     * boundary. The language is slot 0's own label on a dual-language slate (CK-150-024), and
     * both slots must carry the same label; otherwise it is the active dictionary language. The
     * chooser itself acts on English only and never overrides a user word in slot 0.
     */
    private fun chooseContractionForm(slate: RescoredSlate, ic: InputConnection?, activeLanguage: String?): RescoredSlate {
        if (slate.words.size < 2 || slate.scores.size != slate.words.size) return slate
        val labels = slate.languages
        if (labels != null && labels[0] != labels[1]) return slate
        val language = labels?.get(0) ?: activeLanguage
        if (SwipeContractionPolicy.baseSubtag(language) != SwipeContractionPolicy.ENGLISH) return slate
        // Cheap surface test first, so the editor read below happens only for an `its` pair.
        if (!ContractionContextChooser.sameSurface(slate.words[0], slate.words[1])) return slate
        val model = BigramModel.getInstance(context).staticLmFor(SwipeContractionPolicy.ENGLISH)
            ?.let(ContractionContextChooser::forStaticLm) ?: return slate
        val dictionaries = predictionCoordinator.getDictionaryManager()
        val (words, scores) = ContractionContextChooser.choose(
            slate.words,
            slate.scores,
            language,
            ContractionContextChooser.previousWord(editorTextBeforeCursor(ic, CONTRACTION_CONTEXT_CHARS)),
            model,
            { dictionaries?.isUserWordIgnoringCase(it) == true },
            ContractionContextChooser.SHIPPED,
        )
        if (words === slate.words) return slate
        vlog { "SWIPE contraction form chosen from context: ${slate.words[0]} -> ${words[0]}" }
        // Only slots 0 and 1 moved, so the labels (equal, checked above) need no swap; a
        // context-promoted rank 1 is no longer at rank 1, so its provenance note is dropped.
        return RescoredSlate(words, scores, labels, null)
    }

    /**
     * The slate as it leaves [rescoreWithContext] — words, scores and the optional per-word source
     * languages, all in the SAME order, plus the origin index of a context-promoted rank 1.
     *
     * [languages] rides along because the rescorer reorders by permutation: dropping it would
     * leave the possessive gate reading a French label against an English word two slots away
     * (CK-150-024). Null whenever the engine supplied no per-word languages.
     */
    private data class RescoredSlate(
        val words: List<String>,
        val scores: List<Int>,
        val languages: List<String>?,
        val promotedIndex: Int?,
    )

    /**
     * True when the editor takes terminal-style input per the shared detector
     * ([TerminalUtils.editorKind]): a terminal, or — since 2026-10-13 — a BLIND field that
     * forwards input to a remote screen (RustDesk, any TYPE_NULL editor). Both get the same
     * no-rewrite branches below (key-event deletion, no autocorrect or I-capitalization, typed
     * word ended by non-text keys); only delete-last-word differs ([handleDeleteLastWord]).
     *
     * ## ARC-007 — the Termux deletion strategy, DECIDED 2026-08-29: KEEP the key-event branches
     *
     * WP9 R-1 step 7 (`docs/history/audits/remediation/3-core-ime.md:157`) deferred a
     * keep-vs-unify decision: every other app has its typed text removed with
     * `InputConnection.deleteSurroundingText`, while sites in this class branch to key
     * events when this returns true — `KEYCODE_DEL` deletions ([onSuggestionSelected]'s
     * swipe-REPLACE branch, [handleAutocorrectUndo]) plus [handleDeleteLastWord]'s Ctrl+W.
     * Since 2026-10-15 the typed-partial tap and [handleExactWordAdd] delete NOTHING here: the
     * tracked word cannot be verified against the line, so a tap appends only what follows it
     * ([TerminalSuggestionPolicy] has the device evidence). The decision is **keep**, and the
     * reason is that the two cases are not the same operation wearing different clothes:
     *
     *  - A terminal has **no editable text buffer**. `deleteSurroundingText` is defined against a
     *    document with a cursor and surrounding characters; behind a pty there is no document to
     *    delete from — the "text" is whatever the foreground program echoed, and only that program
     *    (shell line editor, vim, less) decides what a deletion means. Termux synthesizes an
     *    InputConnection over that, so the surrounding-text contract is best-effort at most.
     *  - A `KEYCODE_DEL` event **is** the terminal's native vocabulary. It travels the same route
     *    as a hardware backspace, reaches the pty as the erase character, and the line editor
     *    applies it with the semantics the user already expects from that program.
     *
     * Unifying would therefore trade a path that works for one that is untested against every
     * program a user can run inside the terminal, for no user-visible benefit. The branches are
     * cheap (five `if`s over one detection point), self-contained, and now covered by
     * `TermuxDeletionInstrumentedTest`, which is the test step 7 demanded.
     *
     * **Reversible**: if a future Termux release documents real `deleteSurroundingText` support,
     * the decision can be revisited — the evidence needed is a Termux run showing the IC path
     * deleting correctly under a line editor, not just in the default shell prompt.
     *
     * The `try`/`catch` is retained from the six hand-rolled copies this replaced: [EditorInfo]
     * arrives from another process and a hostile/broken one must not take the IME down.
     */
    private fun isTerminalEditor(editorInfo: EditorInfo?): Boolean = try {
        TerminalUtils.isTerminalApp(editorInfo, config.custom_terminal_packages)
    } catch (e: Exception) {
        false
    }

    /**
     * The REPLACE-mode contraction for [word], or null when it must be left alone.
     *
     * REPLACE mode substitutes the display form and takes the word's slot, which is only safe
     * when the key has no reading of its own. Two things can make that false, and both are
     * checked here rather than at the call sites, because there are two call sites (the exact-
     * partial injection and the transform over every prediction) and a guard applied to only one
     * of them is a guard that does not hold:
     *
     *  1. **Another active LANGUAGE reads it.** Handled upstream and at load time by
     *     [ContractionCollisionDemotion], which moves such keys into the paired bucket so
     *     `getNonPairedMapping` no longer returns them at all. Nothing to do here.
     *  2. **The USER reads it.** A word in the personal dictionary was added by an explicit act
     *     — the strongest available signal that this string is wanted — and no shipped table can
     *     know it. `dangle`, `dalliance` and ~18k other French `d'X` aliases are ordinary strings
     *     someone may have added as a name or a term of art, and rewriting one to `d'angle`
     *     because a contraction file claims the bare form is meaningless is the same in-slot
     *     destruction the cross-language fix addresses, one scope further in.
     *
     * The lookup is a `Set` membership test on an already-resident set, so it costs nothing on
     * the hot path. A null [DictionaryManager] (prediction not yet initialised) falls through to
     * the unguarded behaviour, which is correct: with no personal dictionary loaded there are no
     * user words to protect.
     *
     * **Case: the guard is TOTAL, and the stored set is untouched.** It used to probe three
     * casings — the word, its lowercase, its capitalised form — against the exact-match
     * [DictionaryManager.isUserWord], so a word stored as `DONT` and predicted as `dont` matched
     * none of them and was rewritten anyway. [DictionaryManager.isUserWordIgnoringCase] closes
     * that with a **read-side** case fold; the persisted set keeps exact, case-sensitive
     * add/remove/dedup semantics, because it is user-owned data and a lookup bug is no reason to
     * redefine what someone's dictionary contains. `ContractionUserWordGuardTest` pins both
     * halves — the totality and the unchanged storage.
     */
    private fun replaceModeContractionFor(word: String): String? {
        val mapping = contractionManager.getNonPairedMapping(word) ?: return null
        val dictionaries = predictionCoordinator.getDictionaryManager() ?: return mapping
        return if (dictionaries.isUserWordIgnoringCase(word)) null else mapping
    }

    /**
     * Issue #72's English I-word capital, only while English is one of the user's languages
     * ([IWordCapital]: with only Italian active the article `i` stays `i`). v1.2.8: the setting is
     * read from globalConfig so it is always current.
     */
    private fun capitalizeIWord(word: String): String = IWordCapital.apply(
        word,
        Config.globalConfig().autocapitalize_i_words,
        predictionCoordinator.getWordPredictor()?.correctionLanguages() ?: emptySet(),
    )

    /**
     * Preserve the capitalization pattern from the original word in the corrected word.
     * Handles three cases:
     * 1. ALL CAPS: "TEH" → "THE"
     * 2. Title Case: "Teh" → "The"
     * 3. lowercase: "teh" → "the"
     *
     * @param original The word as typed by the user
     * @param corrected The autocorrected word (typically lowercase)
     * @return Corrected word with original's capitalization pattern applied
     */
    private fun preserveCapitalization(original: String, corrected: String): String =
        SpaceCommitResolver.preserveCapitalization(original, corrected)

    /**
     * Check if a capitalized word was intentionally capitalized (proper noun) vs auto-capitalized.
     * Returns true if:
     * 1. Word starts with uppercase
     * 2. Word appears mid-sentence (not after sentence-ending punctuation or at text start)
     *
     * This detects intentional proper nouns like "Boston" typed mid-sentence.
     *
     * @param ic InputConnection to check surrounding text
     * @param wordLength Length of the word just completed
     * @return true if the capitalization appears intentional (proper noun)
     */
    private fun isIntentionallyCapitalized(ic: android.view.inputmethod.InputConnection?, wordLength: Int): Boolean {
        if (ic == null || wordLength == 0) return false

        // Get text before the word (before the word + space that was just typed)
        // We need to look at what's before the word started
        val textBefore = ic.getTextBeforeCursor(wordLength + 5, 0) ?: return false
        if (textBefore.length <= wordLength) {
            // Word is at the very start of text - auto-cap position
            return false
        }

        // Get the character right before the word started
        val beforeWordIndex = textBefore.length - wordLength - 1
        if (beforeWordIndex < 0) return false

        val charBefore = textBefore[beforeWordIndex]

        // If preceded by sentence-ending punctuation, it's auto-cap position
        if (charBefore in ".!?\n") return false

        // If preceded by space, check what's before that space
        if (charBefore == ' ' && beforeWordIndex > 0) {
            val charBeforeSpace = textBefore[beforeWordIndex - 1]
            // If space follows sentence-ending punctuation, it's auto-cap
            if (charBeforeSpace in ".!?\n") return false
        }

        // Word is mid-sentence - capitalization was intentional
        return true
    }

    /**
     * Interface for sending debug logs to SwipeDebugActivity.
     * Implemented by CleverKeysService to bridge to its sendDebugLog method.
     */
    interface DebugLogger {
        fun sendDebugLog(message: String)
    }

    // Non-final - updated after creation
    private var suggestionBar: SuggestionBar? = null

    /**
     * The IME's inline field that owns typing now (clipboard entry editor, tag entry, clipboard
     * search, emoji / GIF search), or null when typing goes to the app. Wired by
     * KeyboardComponentGraph to [KeyEventHandler.activeInlineTarget]; null (tests, early
     * startup) keeps every swipe on the app path.
     */
    private var inlineTargetProvider: (() -> InlineTextTarget?)? = null

    /** The word last swiped into an inline field (bar replacement + backspace undo there). */
    private var inlineSwipeSession: InlineSwipeSession? = null
    private val inlineSwipe: InlineSwipeSession
        get() = inlineSwipeSession ?: InlineSwipeSession().also { inlineSwipeSession = it }

    fun setInlineTargetProvider(provider: (() -> InlineTextTarget?)?) {
        inlineTargetProvider = provider
    }

    /**
     * The bar content generation ([SuggestionBar.contentGeneration]) right after an inline swipe
     * put its slate on the bar, or null when the bar shows no inline slate. While the bar is still
     * at that generation the words on it belong to the inline field, not to the app.
     */
    private var inlineSlateGeneration: Int? = null

    /**
     * An inline field went away (the content pane closed, KeyboardReceiver's pane routing reset):
     * clears the bar if it still shows the slate a swipe into that field left (Saga r32
     * 2026-11-29: swipe `charlie` into the clipboard search, close the pane, and the main bar kept
     * `charlie | charlotte | charles`; a tap typed it into the app). Nothing changes while an
     * inline field still owns typing, or when the bar has shown other content since.
     */
    fun onInlineFieldsClosed() {
        if (inlineTargetProvider?.invoke() != null) return
        dropInlineSlate()
    }

    /**
     * Forget the inline slate and clear the bar if it still shows it. @return true when the bar
     * was showing the slate.
     */
    private fun dropInlineSlate(): Boolean {
        val generation = inlineSlateGeneration ?: return false
        inlineSlateGeneration = null
        inlineSwipe.clear()
        val bar = suggestionBar ?: return false
        if (bar.contentGeneration() != generation) return false
        bar.clearSuggestions()
        return true
    }

    /** True while one of the IME's inline fields owns typing (see [inlineTargetProvider]). */
    fun hasActiveInlineField(): Boolean = inlineTargetProvider?.invoke() != null

    // Debug mode for logging
    private var debugMode = false
    private var debugLogger: DebugLogger? = null

    // Async prediction execution. Nothing reads the task's Future, so without the sink an
    // exception in a prediction showed only as a bar that stopped updating.
    private val predictionTasks = PredictionTaskRunner(onTaskError = { e -> Log.e(TAG, "Prediction task failed", e) })

    /**
     * Bar highlight == space commit (2026-10-11): `autoCorrect(word)` computed by the bar's
     * prediction worker, reused by the bar post and the space path for the same word (see
     * [resolveSpaceCommit]). Cleared at every new typed word and every cursor-sync re-read.
     */
    private val autocorrectMemo = AutocorrectMemo()

    // Post to main thread explicitly — View.post() silently drops runnables for detached views
    private val mainHandler = Handler(Looper.getMainLooper())

    // WP9 R-1 step 6 (D5): single ML-capture implementation for the swipe auto-insert path —
    // the same collector SuggestionBridge uses for the tap path (privacy-gated internally).
    private val mlDataCollector = MLDataCollector(context)

    // v1.2.6: Flag to prevent async prediction task from overwriting special prompts
    // (autocorrect undo, add-to-dictionary). Every path that ends a prompt sets it false, and that
    // also forgets the dismissable prompt's anchor ([promptAnchor]), so the two never disagree.
    @Volatile
    private var specialPromptActive = false
        set(value) {
            field = value
            if (!value) promptAnchor = null
        }

    /**
     * The editor state a DISMISSABLE bar prompt was raised over (maintainer decision D4,
     * 2026-11-29): "Add “x” to dictionary?" (after a typed word or an autocorrect undo) and
     * "Prefer “x” when swiping?". Non-null exactly while one of them is on the bar. Any text or
     * selection event ends it ([dismissBarPrompt]); only a tap on the prompt acts on it. The
     * autocorrect undo pair (`wrold | world`) is not one of them: Backspace is its own undo key,
     * and a caret move already ends it ([endPromptForCaretMove]).
     *
     * @property ic the connection the prompt was raised in; a read of another one proves nothing
     * @property before / after up to [PROMPT_ANCHOR_CHARS] characters around the collapsed caret
     *   right after the write that raised it; null when the editor could not be read (then only
     *   the keyboard's own events and a non-empty selection end the prompt)
     * @property staleBefore [before] as an editor still answering from just before that write
     *   shows it (the typed-word prompt's word without its space): the R-7 race of WP9 step 5,
     *   a callback answered from that view must not end the prompt the write raised
     */
    private class PromptAnchor(
        val ic: InputConnection?, val before: String?, val after: String?, val staleBefore: String?,
    ) {
        /**
         * Raised by Backspace's own #110 autocorrect undo: KeyEventHandler reports that same key to
         * [handleBackspace] right after [onAutocorrectUndone], and that report must not end the
         * offer the key just raised. Consumed by it.
         */
        var raisedByThisBackspace = false
    }

    @Volatile
    private var promptAnchor: PromptAnchor? = null

    // Password mode tracking
    private var isPasswordMode = false

    // Next-word prediction (audit 2026-08-06 §4): true while the bar is showing
    // context-only next-word candidates (no partial typed). Lets backspace dismiss
    // them and lets onSuggestionSelected tag the commit PredictionSource.NEXT_WORD.
    @Volatile
    private var nextWordSuggestionsActive = false

    /**
     * The exact text the latest [onSuggestionSelected] commit wrote (`" hello "`, `"hello"`…),
     * null until a commit is acknowledged. The swipe auto-insert hands it to the context tracker
     * so a replacing tap deletes exactly that much ([SmartAutoSpace.swipeReplacement]).
     */
    private var lastSelectionCommitText: String? = null

    // M5 (review 2026-08-06): incognito-field contract. False while the active
    // editor sets IME_FLAG_NO_PERSONALIZED_LEARNING — suppresses the learn
    // funnel, selection-adaptation recording, and next-word surfacing for that
    // field. Set from CleverKeysService.onStartInputView; reset to true is the
    // safe default only because every consumer ANDs it with its own gates.
    @Volatile
    private var fieldAllowsPersonalizedLearning = true

    /**
     * The active field's [TerminalUtils.EditorKind], set at field start ([onInputFieldStarted]);
     * null (an ordinary editor) until a field starts, so an Objenesis-built test instance is in
     * its correct default state.
     */
    @Volatile
    private var fieldEditorKind: TerminalUtils.EditorKind? = null

    /**
     * The per-field WRITE gate ([LearningGate.fieldAllowsLearning]): the incognito bit AND an
     * ordinary editor. Terminals and blind REMOTE fields (RustDesk, any TYPE_NULL editor) learn
     * nothing (maintainer decision, final pre-tag audit 2026-11-28): a remote login password or
     * a shell command never reaches the vocabulary, the n-gram stores, selection adaptation, the
     * swipe-correction tracker or swipe-ML capture, and never enters the learn window
     * ([WordPredictor.addWordToContext] drops the window on a false value, as for incognito).
     * READ paths (next-word tiers, rescoring, the dictionary check) keep the incognito bit alone,
     * so typing, prediction and autocorrect in those fields are unchanged.
     */
    private val fieldAllowsLearning: Boolean
        get() = LearningGate.fieldAllowsLearning(
            fieldAllowsPersonalizedLearning, fieldEditorKind ?: TerminalUtils.EditorKind.TEXT,
            inputTypeAllowsLearning = !fieldInputTypeForbidsLearning,
        )

    /**
     * The negation of the active field's [LearningGate.inputTypeAllowsLearning] (Pixel r33,
     * 2026-11-29: Chrome's address bar, a URI field, taught `xhi`): true in URI and e-mail address
     * fields. Set at field start ([onInputFieldStarted]); false until a field starts. Stored
     * negated so its zero value is the default, as for an Objenesis-built test instance.
     */
    @Volatile
    private var fieldInputTypeForbidsLearning = false

    /**
     * May the bar offer to add a word to the dictionary in this field (maintainer decision D3,
     * 2026-11-29: the "Add “x” to dictionary?" prompt stayed on Chrome's address bar)? Not in a URI
     * or e-mail address field: the SAME rule that keeps those fields from learning
     * ([LearningGate.inputTypeAllowsLearning], 7ab34c9e9), since what is typed there is an
     * identifier, not vocabulary. Covers the typed-word prompt, the `+word` chip and the offer after
     * an autocorrect undo; the "Prefer “x” when swiping?" offer already needs [fieldAllowsLearning],
     * which carries the same rule. [editorInfo] when the caller has it, else the field-start state.
     */
    private fun fieldOffersDictionaryAdds(editorInfo: EditorInfo?): Boolean =
        editorInfo?.let { LearningGate.inputTypeAllowsLearning(it.inputType) } ?: !fieldInputTypeForbidsLearning

    // W5 (learning-system audit 2026-09-26): the tap-typed word that has NOT been through the
    // learn funnel yet. Space/punctuation completion learns it in handleRegularTyping; Enter,
    // the IME action and leaving the field do not pass through that path, so they flush it via
    // [flushPendingTypedWord]. Non-null only while the tracker's current word is the word the
    // user is typing right now — any commit/selection/cursor move elsewhere clears it, which is
    // what makes a flush unable to double-learn or learn a word the cursor merely parked in.
    // It is also THE "typed in this word" signal for autocorrect (r36, 2026-11-30): a word at
    // the caret with no pending typed word is RESUMED — pasted ([onTextPasted]) or read from the
    // editor by cursor sync after a caret move, a tap or an input restart — and space or a mark
    // after it never replaces it ([resolveSpaceCommit]); a letter typed or deleted in it makes it
    // the user's again (the letter branch of [handleRegularTyping], [handleBackspace]). AOSP
    // LatinIME's `WordComposer.isResumed()` / `Suggest` "never auto-correct when suggestions are
    // resumed" is the same rule.
    // Nullable (not a default-initialized collection) so an Objenesis-built test instance is
    // in its correct empty state.
    private var pendingTypedWord: String? = null

    // Cursor-sync echo skip (Pixel 8 Pro verbose log, 2026-12-09: every tap predicted 1.27 times,
    // the second run coming from the cursor sync ~120 ms after the tap with the same prefix and
    // the same result). The caret callback that echoes the keyboard's own typed letter makes
    // InputCoordinator re-read the editor and ask for predictions again; when the editor shows
    // exactly what the typing path already predicted for, nothing new can come out of it.
    // [handleCursorSyncPrediction] skips the run when all three hold:
    //  - every caret move since the last sync that re-read the editor was the echo of letters the
    //    typing path committed ([typedEchoAdvance], [caretSettledBySync]): a tap elsewhere, a
    //    selection, a deletion or any move we did not type clears [caretSettledBySync];
    //  - the request it would make equals the last settled one ([PrefixPredictionKey]);
    //  - the bar still shows what that request painted (SuggestionBar.contentGeneration).
    // Primitive / nullable on purpose: an Objenesis-built test instance starts in the safe state
    // (false = "re-predict").
    /** UTF-16 chars the typing path committed whose caret echo has not arrived yet. */
    private var typedEchoAdvance = 0
    /** No caret move other than a typed letter's echo since a sync last re-read the editor. */
    private var caretSettledBySync = false
    /** The newest prefix-prediction request (main thread); a settle for an older one is dropped. */
    private var latestPrefixRequest: PrefixPredictionKey? = null
    /** The newest request whose outcome reached the bar, with the bar generation after it. */
    private var settledPrefixPrediction: Pair<PrefixPredictionKey, Int>? = null

    // W7: the start of a word the user is typing across an intra-word joiner — "don'" while
    // "t" is still to come. The joiner used to END the word, learning "don" and later "t"
    // (plus the bigram don→t). Held here instead, and joined at completion.
    private var pendingJoinerStem: String? = null

    // Swipe-correction offer (learning-system audit 2026-09-26, Resolution). All three are
    // nullable and resolved lazily so an Objenesis-built test instance starts in its correct
    // empty state (same convention as the W5 fields above).
    /** Which word the user settled on after rejecting a swipe auto-insert. See [swipeCorrections]. */
    private var swipeCorrectionTracker: SwipeCorrectionTracker? = null

    /** Per-language correction counts + declines; null until first use. See [correctionStore]. */
    private var swipeCorrectionStore: SwipeCorrectionStore? = null

    /** The word the bar is currently offering to prefer, or null when no offer is showing. */
    private var swipePreferenceOffer: String? = null

    /**
     * An offer earned where the bar could not show it (a re-swipe settled by the next swipe,
     * Enter, leaving the field), waiting for the bar's next idle moment in the same language —
     * see [deferSwipeOffer] / [takeDeferredSwipeOffer]. In memory only: if the process dies
     * first, the persisted count (still at or above the threshold) re-offers at the word's next
     * correction, the pre-deferral behaviour.
     */
    private var deferredSwipeOffer: DeferredSwipeOffer? = null

    /**
     * Per-field incognito flag (M5): called from `onStartInputView` with
     * [LearningGate.fieldAllowsPersonalizedLearning] of the field's
     * `EditorInfo.imeOptions`. While false, nothing typed in this field is
     * learned and no personalized next-word candidates are surfaced.
     */
    fun setFieldPersonalizedLearningAllowed(allowed: Boolean) {
        fieldAllowsPersonalizedLearning = allowed
        if (!allowed) vlog { "Field requests no personalized learning (incognito)" }
        pushLearnedReadField()
    }

    /**
     * Tell the predictor the field facts its learned-data READ gate needs (G3, 2026-11-29;
     * [LearningGate.canReadLearned]): incognito and password. Called on both setters, which the
     * service runs at every field start (password first), so the predictor always holds the
     * live field's facts. [isPasswordMode] is set from `SuggestionBar.isPasswordField` there.
     */
    private fun pushLearnedReadField() {
        predictionCoordinator.getWordPredictor()?.setLearnedReadField(
            fieldAllowsPersonalizedLearning = fieldAllowsPersonalizedLearning,
            passwordField = isPasswordMode,
        )
    }

    /**
     * Whether anything typed in the current field may be learned: the incognito flag (see
     * [setFieldPersonalizedLearningAllowed]) and an ordinary editor ([fieldAllowsLearning]).
     * Its caller is the swipe-ML capture in `SuggestionBridge`, a write path.
     */
    fun allowsPersonalizedLearning(): Boolean = fieldAllowsLearning

    /**
     * Updates configuration.
     *
     * @param newConfig Updated configuration
     */
    fun setConfig(newConfig: Config) {
        config = newConfig
    }

    /**
     * Every setting `WordPredictor.autoCorrect` reads, so a settings change between the bar's
     * computation and the space press is a memo miss, never a stale correction.
     */
    private data class AutocorrectSettings(
        val enabled: Boolean,
        val minWordLength: Int,
        val charMatchThreshold: Float,
        val maxLengthDiff: Int,
        val minFrequency: Int,
        val prefixLength: Int,
        /** Every ranking weight and step switch (2026-10-18); an immutable data class. */
        val tuning: AutocorrectTuning,
        /**
         * The predictor's active languages IN ORDER, primary first: they decide which list words
         * are correction targets (`CorrectionTargets`), and the primary's list is the one swept,
         * so loading or dropping a secondary and swapping primary and secondary (en+fr → fr+en,
         * pre-tag audit P5: a set compared equal) are memo misses.
         */
        val languages: List<String>,
        /** [Predictor.correctionStateToken]: any dictionary load or secondary publish is a miss. */
        val correctionState: Any?,
        /** The previous word the correction was chosen after ([previousWordForAutocorrect]), or null. */
        val previousWord: String?,
    )

    private fun autocorrectSettings(predictor: Predictor, previousWord: String?) = AutocorrectSettings(
        config.autocorrect_enabled,
        config.autocorrect_min_word_length,
        config.autocorrect_char_match_threshold,
        config.autocorrect_max_length_diff,
        config.autocorrect_confidence_min_frequency,
        config.autocorrect_prefix_length,
        AutocorrectTuning.of(config),
        predictor.correctionLanguages().toList(),
        predictor.correctionStateToken(),
        previousWord,
    )

    /**
     * The previous word autocorrect may use for [word], or null for none: only where a correction
     * is possible, in an ordinary text editor whose text can be trusted, never in a password
     * field. Main thread (editor read, at most one per word: [PredictionContextTracker.wordBeforeTyped]).
     */
    private fun previousWordForAutocorrect(word: String, ic: InputConnection?, editorInfo: EditorInfo?): String? {
        if (!config.autocorrect_enabled || word.length < config.autocorrect_min_word_length) return null
        if (isPasswordMode || SuggestionBar.isPasswordField(editorInfo)) return null
        if (TerminalUtils.editorKind(editorInfo, config.custom_terminal_packages) != TerminalUtils.EditorKind.TEXT) return null
        val languages = predictionCoordinator.getWordPredictor()?.correctionLanguages() ?: return null
        if (languages.singleOrNull() != AutocorrectSentenceContext.LANGUAGE) return null
        return contextTracker.wordBeforeTyped {
            AutocorrectSentenceContext.previousWord(
                editorTextBeforeCursor(ic, CONTRACTION_CONTEXT_CHARS + word.length + 1), word
            )
        }.takeIf { it.isNotEmpty() }
    }

    /**
     * Forgets the correction computed for the word being typed and the word before it. Both hold
     * typed text, so neither may outlive its field, least of all into a password field.
     */
    private fun forgetAutocorrectContext() {
        autocorrectMemo.clear()
        contextTracker.forgetWordBeforeTyped()
    }

    /**
     * What pressing space commits for [word] — THE decision both the space path and the tap-typing
     * bar highlight use (2026-10-11). The predictor's correction comes from [autocorrectMemo], so
     * the space press reuses the sweep the bar already ran for the same word. Thread: any (the
     * memo is volatile-safe); [isNonProse] reads the editor and must be called on the main thread
     * by its owner, and only runs when a correction would otherwise fire.
     */
    private fun resolveSpaceCommit(
        word: String,
        inTerminal: Boolean,
        stemUnmerged: Boolean,
        resumed: Boolean,
        previousWord: String?,
        isNonProse: () -> Boolean,
    ): SpaceCommit {
        val predictor = predictionCoordinator.getWordPredictor()
        return SpaceCommitResolver.resolve(
            typed = word,
            autocorrectEnabled = config.autocorrect_enabled && predictor != null,
            inTerminal = inTerminal,
            stemUnmerged = stemUnmerged,
            resumed = resumed,
            capitalizeI = ::capitalizeIWord,
            isKnownContraction = ::isTypedKnownContraction,
            isNonProse = isNonProse,
            autoCorrect = { w -> memoizedAutoCorrect(predictor, w, previousWord) },
            // English `'s`: the same gate as the possessive suggestions. In any other typing
            // language a typed `she's` / `geht's` is not a possessive whose base may be corrected.
            possessiveLanguage = shouldAugmentPossessives(
                predictionCoordinator.getDictionaryManager()?.getCurrentLanguage()
            ),
            // A one-capital Roman ordinal (`Ier`) is French only (pre-tag audit P2).
            languages = predictor?.correctionLanguages() ?: emptySet(),
        )
    }

    /**
     * [word] is a contraction or elision of an active language typed in full, apostrophe and all
     * (`don't`, `c'est`, `qu'il`, `l'acqua`, `geht's`; the typographic `’` read as `'`): a word, not
     * a typo, whichever of the user's languages it belongs to (r37, Note10+ en+fr). Every
     * dictionary stores these apostrophe-free, and with English active `cest` and `jai` are English
     * list entries, so the autocorrect sweep committed `cest`; French as the primary only survived
     * through its alias re-route. The typing mappings hold all three sources (primary, secondary,
     * English base), the same set the swipe commit's "known contraction" skip reads. Since audit
     * A.4 (2026-11-30) a French / Italian elision outside those tables counts too when its clitic
     * is in the language's closed set and the rest is a word of that language (`qu'à`, `l'œil`;
     * [Predictor.isKnownElision]); [typedFormIsKnownContraction] is the rule.
     */
    private fun isTypedKnownContraction(word: String): Boolean =
        typedFormIsKnownContraction(word, contractionManager, predictionCoordinator.getWordPredictor())

    /** `autoCorrect(word)` through [autocorrectMemo]; the identity when no predictor is loaded. */
    private fun memoizedAutoCorrect(predictor: Predictor?, word: String, previousWord: String?): String =
        if (predictor == null) word
        else autocorrectMemo.get(word, predictor, autocorrectSettings(predictor, previousWord)) {
            if (previousWord == null) predictor.autoCorrect(it) else predictor.autoCorrectAfter(it, previousWord)
        }

    /** W7: [word] is only the tail after a held joiner stem ("don'" + "t"), not a whole word. */
    private fun isStemUnmerged(word: String): Boolean =
        pendingJoinerStem.let { it != null && !word.startsWith(it) }

    /** Verbose-only debug log; message lambda is not evaluated unless verbose logging is enabled. */
    private inline fun vlog(message: () -> String) { if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, message()) }

    /**
     * Shuts down the prediction executor (interrupting in-flight work) and clears main-thread
     * callbacks. Called during IME teardown so no prediction thread outlives the service.
     */
    fun shutdown() {
        predictionTasks.shutdown()
        mainHandler.removeCallbacksAndMessages(null)
        // Terminal (2026-11-26 memory analysis, defect 1): the framework can keep a retired service
        // and this handler reachable; the memo must not keep the retired predictor, and a bar fill
        // still in flight on the worker must not store one again.
        autocorrectMemo.close()
        // Nor the bar this handler, nor this handler the bar's view tree.
        setSuggestionBar(null)
    }

    /** True once the prediction executor has been shut down (test/diagnostic hook). */
    fun isPredictionExecutorShutdown(): Boolean = predictionTasks.isShutdown

    /**
     * Sets the suggestion bar reference and registers this handler as the
     * long-press provenance inspector (Task B — SuggestionHandler owns the
     * pipeline knowledge; the bar stays a dumb display surface).
     *
     * @param suggestionBar Suggestion bar for displaying predictions
     */
    fun setSuggestionBar(suggestionBar: SuggestionBar?) {
        val previous = this.suggestionBar
        if (previous !== suggestionBar) previous?.setOnSuggestionInspectedListener(null)
        this.suggestionBar = suggestionBar
        suggestionBar?.setOnSuggestionInspectedListener { index, word, meta ->
            inspectSuggestion(index, word, meta)
        }
    }

    /** Resolve every provenance-sheet label at the Android boundary (ARC-087). */
    private fun localizedProvenanceStrings(): ProvenanceFormatter.Strings {
        val configuration = context.resources.configuration
        @Suppress("DEPRECATION")
        val locale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            configuration.locales[0]
        } else {
            configuration.locale
        }
        fun text(id: Int): String = context.getString(id)
        return ProvenanceFormatter.Strings(
            locale = locale,
            // Built over EVERY origin through the exhaustive SuggestionOrigin.labelRes (shared
            // with the bar's origin-marker description), so a new origin cannot compile without
            // a label (the old hand-written mapOf could miss one and the long-press sheet then
            // threw on getValue).
            originLabels = SuggestionOrigin.entries.associateWith { text(it.labelRes()) },
            unknown = text(R.string.provenance_unknown),
            source = text(R.string.provenance_source),
            score = text(R.string.provenance_score),
            scoreComponents = text(R.string.provenance_score_components),
            prefixMatch = text(R.string.provenance_prefix_match),
            adaptation = text(R.string.provenance_adaptation),
            contextBuiltIn = text(R.string.provenance_context_built_in),
            contextLearned = text(R.string.provenance_context_learned),
            contextWinnerLearned = text(R.string.provenance_context_winner_learned),
            contextWinnerBuiltIn = text(R.string.provenance_context_winner_built_in),
            contextNoBoost = text(R.string.provenance_context_no_boost),
            contextBoostSetting = text(R.string.provenance_context_boost_setting),
            personalization = text(R.string.provenance_personalization),
            frequencyFactor = text(R.string.provenance_frequency_factor),
            finalScore = text(R.string.provenance_final_score),
            personalUsage = text(R.string.provenance_personal_usage),
            // ARC-109: quantity-aware — the plurals lookup happens here at the Android
            // boundary so the pure formatter never selects a CLDR plural form itself.
            usageCount = { n ->
                context.resources.getQuantityString(R.plurals.provenance_usage_count, n, n)
            },
            frequencyScore = text(R.string.provenance_frequency_score),
            recencyScore = text(R.string.provenance_recency_score),
            baseBoost = text(R.string.provenance_base_boost),
            aggression = text(R.string.provenance_aggression),
            finalBoost = text(R.string.provenance_final_boost),
            promotedByLearnedContext = text(R.string.provenance_note_promoted_learned),
            nextWordBuiltIn = text(R.string.provenance_note_next_built_in),
            nextWordLearned = text(R.string.provenance_note_next_learned),
            typedWordUndo = text(R.string.provenance_note_typed_undo),
            autocorrectedFrom = text(R.string.provenance_note_autocorrected_from),
            typoCorrectionOf = text(R.string.provenance_note_typo_correction_of)
        )
    }

    private fun localizedPersonalizationDetails(
        explanation: tribixbite.cleverkeys.personalization.BoostExplanation?
    ): PersonalizationDetails? {
        if (explanation?.inVocabulary != true) return null
        val aggressionLabel = when (explanation.aggression) {
            tribixbite.cleverkeys.personalization.PersonalizationEngine.LearningAggression.CONSERVATIVE ->
                context.getString(R.string.provenance_aggression_conservative)
            tribixbite.cleverkeys.personalization.PersonalizationEngine.LearningAggression.BALANCED ->
                context.getString(R.string.provenance_aggression_balanced)
            tribixbite.cleverkeys.personalization.PersonalizationEngine.LearningAggression.AGGRESSIVE ->
                context.getString(R.string.provenance_aggression_aggressive)
            null -> return null
        }
        return PersonalizationDetails(
            usageCount = explanation.usageCount,
            frequencyScore = explanation.frequencyScore,
            recencyScore = explanation.recencyScore,
            baseBoost = explanation.baseBoost,
            aggressionLabel = aggressionLabel,
            aggressionMultiplier = explanation.aggressionMultiplier,
            finalBoost = explanation.finalBoost
        )
    }

    /**
     * Task B Tier 1: compose and display the provenance sheet for a long-pressed
     * suggestion — which engine/source produced it plus its score components
     * (wires the previously dead `PersonalizationEngine.explainBoost()`).
     *
     * Available with all debug prefs off: inspection is on-demand and costs
     * nothing until invoked. When the at-generation breakdown is missing (e.g.
     * a restored bar without metas), it is lazily recomputed from the current
     * partial + context — the inputs are all still known (audit §2.3).
     */
    private fun inspectSuggestion(index: Int, word: String, meta: SuggestionMeta?) {
        val bar = suggestionBar ?: return

        // Special-suggestion wires (dict_add:/exact_add:) resolve to their word
        // for display; ordinary words pass through unchanged.
        val displayWord = when (val route = routeSuggestionSelection(word)) {
            is SelectionRoute.AddToDictionary -> route.word
            is SelectionRoute.ExactAdd -> route.word
            is SelectionRoute.PreferSwipeWord -> route.word
            is SelectionRoute.DeclineSwipePreference -> route.word
            is SelectionRoute.CommitWord -> route.wire.removePrefix("raw:")
        }

        val predictor = predictionCoordinator.getWordPredictor()

        // Lazily recompute the unified-score breakdown when absent and the word
        // came from the unified scorer's world (typed-path origins).
        val breakdown = meta?.breakdown ?: run {
            val partial = contextTracker.getCurrentWord()
            if (partial.isNotEmpty() &&
                (meta == null || meta.origin == SuggestionOrigin.DICTIONARY_PREFIX)
            ) {
                predictor?.explainScore(displayWord, partial, contextTracker.getContextWords().toList())
            } else {
                null
            }
        }
        val effectiveMeta = when {
            meta == null && breakdown != null ->
                SuggestionMeta(SuggestionOrigin.DICTIONARY_PREFIX, breakdown)
            meta != null && meta.breakdown == null && breakdown != null ->
                meta.copy(breakdown = breakdown)
            else -> meta
        }

        val text = ProvenanceFormatter.format(
            word = displayWord,
            meta = effectiveMeta,
            barScore = null, // breakdown carries the meaningful score; raw bar ints are debug-only
            personalization = localizedPersonalizationDetails(
                predictor?.explainPersonalization(displayWord)
            ),
            strings = localizedProvenanceStrings()
        )
        bar.showProvenancePopup(text)
    }

    /**
     * Sets debug mode and logger.
     *
     * @param enabled Whether debug mode is enabled
     * @param logger Debug logger implementation
     */
    fun setDebugMode(enabled: Boolean, logger: DebugLogger?) {
        debugMode = enabled
        debugLogger = logger
    }

    /**
     * Sets password mode.
     * When enabled, predictions are disabled and password text is tracked.
     *
     * @param enabled Whether password mode is enabled
     */
    fun setPasswordMode(enabled: Boolean) {
        isPasswordMode = enabled
        if (enabled) {
            // Clear predictions when entering password mode
            suggestionBar?.clearSuggestions()
            // H1 (review 2026-08-06): drop the learn-funnel's rolling word window
            // too — a bigram must never join pre-password context to whatever is
            // committed after the password field.
            predictionCoordinator.getWordPredictor()?.clearContext()
            // W5/W7: nothing typed before the password field may be flushed into it later.
            pendingTypedWord = null
            pendingJoinerStem = null
            forgetAutocorrectContext()
            // Swipe corrections: nothing observed before the password field may resolve in it.
            swipeCorrectionTracker?.clear()
        }
        vlog { "Password mode ${if (enabled) "enabled" else "disabled"}" }
        pushLearnedReadField()
    }

    /**
     * Check if currently in password mode.
     */
    fun isInPasswordMode(): Boolean = isPasswordMode

    /**
     * Handle a character typed in password field.
     * Syncs with actual field content to handle all edge cases.
     *
     * @param char The character that was typed
     */
    fun handlePasswordChar(char: Char) {
        if (!isPasswordMode) return
        // Sync with field to handle any edge cases (autocomplete, etc.)
        suggestionBar?.syncPasswordWithField()
    }

    /**
     * Handle a string typed in password field.
     * Syncs with actual field content to handle all edge cases.
     *
     * @param text The text that was typed
     */
    fun handlePasswordText(text: String) {
        if (!isPasswordMode) return
        // Sync with field to handle paste, autocomplete, etc.
        suggestionBar?.syncPasswordWithField()
    }

    /**
     * Handle backspace in password field.
     * Syncs with actual field content to handle select-all+delete, etc.
     */
    fun handlePasswordBackspace() {
        if (!isPasswordMode) return
        // Sync with field - handles select-all+delete, cursor position changes, etc.
        suggestionBar?.syncPasswordWithField()
    }

    /**
     * Sends a debug log message if debug mode is enabled.
     */
    private fun sendDebugLog(message: String) {
        if (debugMode && debugLogger != null) {
            debugLogger?.sendDebugLog(message)
        }
    }

    /**
     * WP9 R-1 steps 4+6 — THE swipe result path (single pipeline). Called unconditionally by
     * [InputCoordinator.handlePredictionResults] (step 6 removed the `unified_swipe_pipeline`
     * flag and the legacy IC-only path). Owns the BAR presentation (case preservation, shift/caps
     * transform, possessive augmentation D1, password guard D2) AND — since step 6 — the COMMIT,
     * which now runs through THIS class's [onSuggestionSelected] (isManualSelection=false), the
     * same engine the manual-tap path uses. InputCoordinator's divergent commit engine was deleted.
     *
     * This is also the seam the geometric engine feeds in R-1 steps 7-9 (see
     * `docs/history/audits/remediation/3-core-ime.md` Addendum 2026-07-21): any engine producing a
     * prediction list routes through here, inheriting the guard/augment/commit stack.
     *
     * Swipe-commit deltas landed by step 6 (deliberate, previously divergent from tap):
     *   - Termux REPLACE deletion now uses key events (this engine's Termux branches) — but the
     *     replace branch is unreachable on auto-insert (tracking is cleared just below), and
     *     production taps already used this engine, so no live behavior changed.
     *   - Mid-sentence swipe (space already after cursor) no longer double-spaces
     *     ([SmartAutoSpace.decideTrailingSpace] NO_SPACE_MID_SENTENCE now applies to swipe).
     *   - #151 sync-suppressed fields (URL/email) never get a leading space on swipe.
     *   - Final autocorrect on auto-insert now preserves capitalization
     *     ([preserveCapitalization]) and skips contraction KEYS (isContractionKey — parity
     *     with the deleted IC engine, oracle scenario 11).
     *   - auto_space_after_suggestion=false suppresses the swipe trailing space exactly as the
     *     production IC engine did (SmartAutoSpace branch 1 updated in the same commit).
     *   - D5 LANDED: swipe ML capture routes through [MLDataCollector] (single implementation).
     *     Gated on privacy consent ALONE since 2026-09-09 — the inherited
     *     `swipe_debug_detailed_logging` conjunct voided the user-facing collection toggle on
     *     this path; see the call site for the full rationale.
     *
     * @param inputCoordinator the delegating swipe front-end — supplies haptics, the latched-shift
     *   clear, keyboard height, and the captured swipe ML trace (IC remains the gesture/ML owner).
     * @param origin the [SuggestionOrigin] of the engine that ACTUALLY decoded this swipe,
     *   threaded from InputCoordinator's routing decision (audit M2: under ctc/hybrid modes the
     *   routed engine differs per layout/language, so deriving from the MODE mislabeled e.g. a
     *   Dvorak geometric decode as CTC). Null falls back to the legacy mode-derived
     *   approximation ([SuggestionOrigin.forSwipeEngineMode]).
     * @param languages CK-150-024 — optional per-word source languages parallel to [predictions],
     *   supplied ONLY by the dual-language CTC decode (the one slate that mixes lexicons). It
     *   drives the possessive gate per word; null keeps the language-wide gate
     *   ([shouldAugmentPossessives]) in charge, which is correct for every single-language path.
     */
    fun handleSwipePredictionResults(
        predictions: List<String>?,
        scores: List<Int>?,
        ic: InputConnection?,
        editorInfo: EditorInfo?,
        resources: Resources,
        shiftActive: Boolean,
        shiftLocked: Boolean,
        inputCoordinator: InputCoordinator,
        origin: SuggestionOrigin? = null,
        languages: List<String>? = null,
        commitGuard: EditorCommitGuard? = null
    ) {
        // Swipe results replace whatever the bar shows — any next-word display state ends here,
        // and so does any temporary message, undoable or plain (the user moved on; a plain one
        // would make the bar refuse the slate below, review 2026-11-14 M10).
        nextWordSuggestionsActive = false
        suggestionBar?.dismissTemporaryMessage()

        // An inline field (clipboard entry editor, tag entry, clipboard / emoji / GIF search)
        // owns typing: the swiped word goes THERE and nothing below — app reads, app commits,
        // learning, ML capture — may run (maintainer report 2026-10-20: swipes landed in the app
        // behind the clipboard editor). Checked before the password guard: that guard protects
        // the app's field, which this swipe never reaches.
        inlineTargetProvider?.invoke()?.let { target ->
            handleInlineSwipeResults(target, predictions, scores, shiftActive, shiftLocked, inputCoordinator, origin)
            return
        }

        // Dictation owns the field and the bar: its provisional text is the editor's composing
        // span, which a committed swipe word would replace. Before M10 such a swipe was dropped
        // only because the bar refused the slate and answered null; drop it on purpose
        // (follow-up review 2026-11-15). The user stops dictation (bar Cancel) to swipe.
        if (suggestionBar?.isInVoiceMode() == true) {
            sendDebugLog("SWIPE dropped: dictation is running\n")
            inputCoordinator.resetSwipeData()
            return
        }

        // D2: password-field guard. Detect from the tracked mode OR the live editor (the latter holds
        // in tests / before onStartInputView sets the mode). Unless the user opted in, the decoded
        // word never reaches the field or the bar; the swipe types its FIRST LETTER instead, as the
        // tap it now is in the touch layer (robustness audit 2026-12-10, F10: it used to type
        // nothing, one bullet too few in a masked field). Shift at the swipe's start capitalises it.
        val passwordField = isPasswordMode || SuggestionBar.isPasswordField(editorInfo)
        if (passwordField && !config.swipe_on_password_fields) {
            vlog { "SWIPE password field + swipe_on_password_fields=false — typing the first letter only" }
            sendDebugLog("SWIPE in password field (swipe_on_password_fields=false): first letter only\n")
            suggestionBar?.clearSuggestions()
            val first = predictions?.firstOrNull()?.takeIf { it.isNotEmpty() }
            if (first != null && ic != null) {
                val letter = first.substring(0, first.offsetByCodePoints(0, 1))
                    .let { if (shiftActive || shiftLocked) it.uppercase() else it }
                // A continuous phrase's guard refuses a field or caret that moved since the swipe,
                // here as on the word path (audit M-17).
                val typed = (commitGuard == null || commitGuard.prepare(ic)) && ic.commitText(letter, 1) &&
                    (commitGuard == null || commitGuard.accepted(ic, letter))
                if (!typed) clearRejectedCommitState()
            }
            return
        }

        if (predictions.isNullOrEmpty()) {
            // F12 (robustness audit 2026-12-10): both engines found no word for the path (the
            // router never dead-ends, so an empty slate means that). Say so in the bar instead of
            // clearing it silently. Nothing is typed: the gesture was a word attempt, so its first
            // letter would be one more thing to delete, and in a terminal or a remote session it
            // would go straight to the other side; a message costs nothing and tells the user to
            // swipe again or tap.
            sendDebugLog("SWIPE: engine returned no candidates — bar message\n")
            // A recorded session's press waits for its decode; this one has no word (audit L-12).
            if (debugMode) tribixbite.cleverkeys.ml.PlaygroundTraceRecorder.announceEmptyDecode(context)
            suggestionBar?.clearSuggestions()
            suggestionBar?.showTemporaryMessage(
                resources.getString(R.string.swipe_no_word_found), NO_WORD_FOUND_MESSAGE_MS, clearAfter = true
            )
            return
        }

        // Apply user word case preservation BEFORE shift transformation (proper nouns like "Boston"),
        // then the shift/caps-lock-at-swipe-start transform — IDENTICAL to the legacy IC path so
        // shift/caps casing (oracle 2/3) is unchanged.
        //
        // Sentence-start gap (device-confirmed): the swipe path's ONLY casing input was the
        // shift latch snapshotted at gesture START, and that snapshot goes stale across
        // autocap's 50ms delayed latch, suggestion commits Autocapitalisation's cursor
        // tracker never saw, and selection-update races — so a swiped "bowie" committed
        // lowercase where tap typing produced "Bowie". When no shift state was latched,
        // consult the SAME decision the tap path's autocap uses (setting + field CAP flags +
        // getCursorCapsMode), evaluated here at commit time. Explicit shift/caps-lock still
        // wins; this is NOT proper-noun casing. Pinned by SwipeAutocapCommitTest.
        val casedPredictions = predictionCoordinator.getWordPredictor()
            ?.applyUserWordCaseToList(predictions) ?: predictions
        val autocapAtCursor = !shiftActive && !shiftLocked &&
            Autocapitalisation.shouldCapitalizeAtCursor(ic, editorInfo, config.autocapitalisation)
        val transformedPredictions = casedPredictions.map {
            applyShiftTransformation(it, shiftActive || autocapAtCursor, shiftLocked)
        }

        // Step 4: context rescoring of the ENGINE slate, before the augment.
        //
        // Deliberately here and not later: possessives are appended by the augment below and are
        // not engine candidates, so rescoring after it would let a learned bigram reorder a form
        // the decoder never produced. Everything downstream — the bar, the auto-insert target,
        // the provenance metas — reads the order this returns.
        // CK-150-024: the per-word labels are only meaningful while they line up with the words.
        // Both transforms above are 1:1 maps (applyUserWordCaseToList / applyShiftTransformation),
        // so alignment survives them; the rescorer is a PERMUTATION and is therefore handed the
        // list so it can apply the same one. A caller-supplied list of the wrong length is dropped
        // here rather than propagated — the language-wide gate is the safe fallback.
        val engineLanguages = languages?.takeIf { it.size == predictions.size }
        // W8: a password field reaches here only with swipe_on_password_fields opted in. Its
        // candidates must not be reordered by learned typing history either.
        val rescored = if (passwordField) {
            RescoredSlate(transformedPredictions, scores ?: emptyList(), engineLanguages, null)
        } else {
            rescoreWithContext(transformedPredictions, scores, engineLanguages)
        }
        val activeLanguage = predictionCoordinator.getDictionaryManager()?.getCurrentLanguage()
        // `its` / `it's` from the previous word (round 3, eval doc §8): after the rescorer, so it
        // judges the slate's final top two; before the augment, so an appended possessive is
        // never a slot. Skipped for password fields, like the rescorer above.
        val chosen = if (passwordField) rescored else chooseContractionForm(
            rankBySentence(rescored, ic, editorInfo, origin, activeLanguage), ic, activeLanguage
        )
        val rescoredPredictions = chosen.words
        val rescoredScores = chosen.scores
        val promotedIndex = chosen.promotedIndex

        // D1: augment the bar list with possessive forms (transient-style augment reused from the tap
        // path). Kept aligned with scores; possessives appended at the end so the top prediction is
        // unchanged and the auto-insert target below is still the highest-scoring word.
        // ENGLISH ONLY (2026-07-23): see [shouldAugmentPossessives] for the rule and why the
        // gate deliberately covers the swipe path too (audit n-1).
        //
        // A dual-language slate (CK-150-024) carries per-word languages and is gated WORD BY WORD
        // instead — see [shouldAugmentPossessiveAt]. That path deliberately ignores the active
        // (primary) language: in a merged en+fr slate the primary tells you nothing about the
        // candidate in slot 2.
        // Every slot shows an I-word as it will be committed (`i've` → `I've`); the commit
        // engine capitalizes the word it commits, so only the bar lagged (Saga, 2026-11-25).
        val barWords = rescoredPredictions.mapTo(ArrayList(rescoredPredictions.size), ::capitalizeIWord)
        val barScores = rescoredScores.toMutableList()
        val engineWordCount = barWords.size
        val barLanguages = chosen.languages
        if (barLanguages != null) {
            augmentPredictionsWithPossessives(barWords, barScores, barLanguages)
        } else if (shouldAugmentPossessives(activeLanguage)) {
            augmentPredictionsWithPossessives(barWords, barScores, null)
        }

        // Task B: provenance metas — engine outputs first, then any appended
        // possessive forms (augment appends at the end, so index >= engineWordCount
        // means POSSESSIVE). M2: prefer the routed-engine origin threaded by the
        // caller; the mode-derived fallback only covers legacy callers.
        val swipeOrigin = origin ?: SuggestionOrigin.forSwipeEngineMode(config.swipe_engine_mode)
        val barMetas = MutableList(barWords.size) { i ->
            SuggestionMeta(if (i < engineWordCount) swipeOrigin else SuggestionOrigin.POSSESSIVE)
        }
        // §6.5: a context-promoted rank 1 carries a note, so a misbehaving promotion is
        // diagnosable from the long-press sheet instead of being invisible. The engine ORIGIN is
        // deliberately kept — the word still came from the decoder; context only moved it.
        if (promotedIndex != null && barMetas.isNotEmpty()) {
            barMetas[0] = barMetas[0].copy(note = ProvenanceNote.PromotedByLearnedContext)
        }

        suggestionBar?.let { bar ->
            bar.setShowScores(config.suggestion_bar_scores)
            bar.setShowOriginMarkers(config.suggestion_provenance_markers)
            bar.setSuggestionsWithScores(barWords, barScores, barMetas)

            // Auto-insert the top (highest-scoring) prediction through THE single commit engine
            // (step 6): haptic + manual-typing termination + tracking clear were absorbed verbatim
            // from the deleted InputCoordinator.autoInsertTopSuggestion. The slate's top word,
            // not the bar's: a bar that refused the update (a message still showing) answers
            // with stale or no content, and the swiped word was lost (review 2026-11-14 M10;
            // the inline path below does the same).
            barWords.firstOrNull()?.takeIf { it.isNotEmpty() }?.let autoInsert@ { topPrediction ->
                if (ic == null) {
                    clearRejectedCommitState()
                    inputCoordinator.resetSwipeData()
                    return@autoInsert
                }

                // If manual typing was in progress, terminate it with a space. The typed chars are
                // already committed via KeyEventHandler.send_text() — currentWord is only a tracking
                // buffer, so committing just the space preserves them ("i" + swipe "think" → "i think ").
                // W5 (audit 2026-09-26): the swipe ENDS whatever the user was typing (a word, or a
                // joiner stem like "kids'"), exactly as a typed space would — so it goes through the
                // learn funnel first, BEFORE the swiped word, and the context LM records
                // typed→swiped in order. Previously it was never learned. No-op when nothing is
                // pending. The typing-in-progress test is taken first: a successful flush clears
                // the tracker's word, and the terminating space below must still be committed.
                val typingInProgress = contextTracker.getCurrentWordLength() > 0 ||
                    pendingTypedWord != null || pendingJoinerStem != null
                // Verified at use (2026-11-09, Saga): the tracker can outlive the typed word. An
                // app-side select-all + delete collapses the selection to its START, so no
                // cursor-move sync runs (onUpdateSelection syncs only when the start moves) and a
                // swipe into the now-empty field began with a space (" Kids "). An ordinary
                // editor whose text no longer ends in the word gets no separator, and the gone
                // word is not learned; terminal and remote fields keep the old rule (their
                // readback cannot be trusted).
                val typedWordGone = typingInProgress &&
                    TerminalUtils.editorKind(editorInfo, config.custom_terminal_packages) ==
                    TerminalUtils.EditorKind.TEXT &&
                    (try { ic.getTextBeforeCursor(1, 0) } catch (_: Exception) { null })
                        ?.let { it.isEmpty() || it.last().isWhitespace() } == true
                if (typedWordGone) {
                    pendingTypedWord = null
                    pendingJoinerStem = null
                    contextTracker.clearCurrentWord()
                } else if (typingInProgress) {
                    // The separator is an editor write too: never learn the typed word
                    // or append a prediction when that boundary was rejected. Batch edits
                    // do not provide rollback for a provider that partially mutates text.
                    val accepted = try {
                        (commitGuard == null || commitGuard.prepare(ic)) && ic.commitText(" ", 1) &&
                            (commitGuard == null || commitGuard.accepted(ic, " "))
                    } catch (e: Exception) {
                        Log.w(TAG, "Swipe separator rejected (${e.javaClass.simpleName})")
                        false
                    }
                    if (!accepted) {
                        clearRejectedCommitState()
                        inputCoordinator.resetSwipeData()
                        return@autoInsert
                    }
                    flushPendingTypedWord(ic, editorSuffix = " ")
                    contextTracker.clearCurrentWord()
                    contextTracker.clearLastAutoInsertedWord()
                    contextTracker.setLastCommitSource(PredictionSource.USER_TYPED_TAP)
                }

                // A new swipe ends a dismissable prompt the bar was showing (D4): a swipe-correction
                // offer or an add-to-dictionary prompt.
                dismissBarPrompt()

                // Clear tracking BEFORE the commit so consecutive swipes APPEND (the replace branch
                // in onSuggestionSelected must not fire on an auto-insert).
                contextTracker.clearLastAutoInsertedWord()
                contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)

                // D5: snapshot swipe state before the commit resets wasLastInputSwipe.
                val wasSwipeAutoInsert = contextTracker.wasLastInputSwipe()
                val swipeData = inputCoordinator.getCurrentSwipeData()

                // Swipe Playground (2026-09-03): enrich the capture with the ranking the bar
                // displays and the swipe-end→results latency BEFORE either store runs, so
                // both the gated global row (MLDataCollector copies enrichment over) and the
                // playground row carry them. timestampUtc is set at capture time (swipe end),
                // so the delta here is decode + routing + presentation.
                swipeData?.let {
                    it.setCandidates(barWords, barScores)
                    it.setDecodeLatencyMs(System.currentTimeMillis() - it.timestampUtc)
                }

                val committedWord = onSuggestionSelected(
                    topPrediction, ic, editorInfo, resources, isManualSelection = false, commitGuard = commitGuard,
                    alternatives = barWords,
                )
                if (committedWord == null) {
                    clearRejectedCommitState()
                    inputCoordinator.resetSwipeData()
                    // The slate remains available for a deliberate candidate tap.
                    return@autoInsert
                }
                inputCoordinator.triggerSwipeCompleteHaptic()

                // D5 LANDED (step 6): swipe ML capture through MLDataCollector — the single
                // implementation the tap path (SuggestionBridge) already uses.
                //
                // 2026-09-09: the `&& config.swipe_debug_detailed_logging` conjunct was REMOVED
                // (maintainer report: "broken collection toggle"). It was inherited verbatim from
                // IC's old inline debug block, but it is a DEVELOPER flag: default-off, and only
                // rendered at all after Swipe Debug mode is switched on in the Advanced section.
                // Its presence here meant the documented privacy control governed nothing on the
                // auto-insert path — the dominant path for swipe input — so a user who enabled
                // "Swipe Pattern Data" and swiped normally stored zero rows while the section's
                // own empty state told them to "Enable collection above to start storing
                // patterns". The tap-a-suggestion path (SuggestionBridge) never carried the
                // conjunct, which is why collection looked half-alive rather than dead.
                //
                // Gating is now data availability only. Consent is NOT weakened: the collector
                // re-checks PrivacyManager.canCollectSwipeData() (the master on-device-learning
                // gate ANDed with privacy_collect_swipe, both default-safe) before touching the
                // store, and it owns the daily retention sweep + MAX_STORED_ROWS cap that keep
                // the database bounded now that the path is actually reachable.
                // W8 (audit 2026-09-26): a swipe trace in a password field IS the password — it is
                // never captured, whatever the collection consent says.
                // Feature B (swipe-correction resolution): keep the stored row's trace id so a
                // later correction of this swipe relabels exactly that row.
                // Review 2026-11-14 H2: nor in a field that asks for no personalized learning
                // (IME_FLAG_NO_PERSONALIZED_LEARNING: private tabs), like every learning path,
                // nor in a terminal or blind remote field (2026-11-28, [fieldAllowsLearning]).
                var storedTraceId: String? = null
                val storedGlobally =
                    if (wasSwipeAutoInsert && swipeData != null && !passwordField &&
                        fieldAllowsLearning
                    ) {
                        mlDataCollector.collectAndStoreSwipeData(
                            committedWord,
                            swipeData,
                            inputCoordinator.keyboardHeightPx(),
                            predictionCoordinator.getMlDataStore(),
                            onStored = { storedTraceId = it }
                        )
                    } else {
                        false
                    }

                // Swipe Playground: while the playground activity is open (debug mode on),
                // persist the enriched trace (skipped when the global path above already
                // stored this swipe — no duplicate rows) and push the live panel payload.
                // Explicit-session recording — see PlaygroundTraceRecorder's KDoc for why
                // this deliberately sits outside LearningGate.canCollectSwipeMl.
                if (debugMode && !passwordField) {
                    PlaygroundTraceRecorder.recordAndBroadcast(
                        context,
                        swipeData,
                        committedWord,
                        engineWordCount,
                        storedGlobally
                    )
                }
                inputCoordinator.resetSwipeData()

                // Clear the latched shift indicator after a shift+swipe commit; caps lock stays
                // until the user unlocks it (was IC.onSuggestionSelected's post-commit clearing).
                if (shiftActive && !shiftLocked) {
                    inputCoordinator.clearLatchedShiftAfterSwipe()
                }

                // Track the auto-inserted word so tapping an alternate replaces ONLY this word.
                // Resolved 2026-08-06 (was a TODO carried from the deleted IC engine): the word
                // actually sitting in the editor is onSuggestionSelected's RETURN — final
                // autocorrect and I-word handling may have rewritten the raw prediction, and the
                // REPLACE branch deletes lastAutoInsertedWord.length + 1 chars, so tracking the
                // raw word desynced deletion counts whenever the correction changed the length.
                // (The learn funnel was already correct either way: updateContext() inside
                // onSuggestionSelected records the post-autocorrect word.) A null return means
                // no acknowledged commit; it must never create replacement ownership.
                // The exact committed text rides along, so a replacing tap deletes exactly what
                // this swipe typed — never the space the user had typed before it (2026-10-25).
                contextTracker.setLastAutoInsertedWord(committedWord, lastSelectionCommitText)
                contextTracker.setLastCommitSource(PredictionSource.SWIPE)

                // Swipe-correction tracking: remember this auto-insert (the word in the editor,
                // the engine slate it came from, its ML row) so a bar tap or backspace undo that
                // rejects it can be recorded as a correction.
                noteSwipeAutoInsert(
                    committedWord,
                    rescoredPredictions, storedTraceId, ic, editorInfo
                )

                // Re-display the augmented+transformed correction list (D1: possessives persist in
                // the final swipe bar).
                bar.setSuggestionsWithScores(barWords, barScores, barMetas)

                // Next-word call-site 3 (audit §4.4): keep the swipe ALTERNATES
                // (the user may still correct the swipe) and APPEND up to
                // MAX_SWIPE_APPEND next-word candidates. Per-suggestion NEXT_WORD
                // metas make the tap path append-after (not replace) for these
                // entries. Generation runs on the predictionTasks executor (L3 —
                // the first lookup of a language lazily loads its persisted
                // n-gram blobs, which janked the UI thread when this ran inline).
                // W8: no next-word candidates in a password field (the tier gate only sees
                // the tracked mode, which lags the live EditorInfo before onStartInputView).
                if (!passwordField) {
                    appendNextWordToSwipeAlternates(bar, barWords, barScores, barMetas, editorInfo)
                }
            }
        }
    }

    /**
     * A swipe made while an inline field owns typing ([handleSwipePredictionResults]). Shows the
     * engine slate on the bar and inserts the top word into the field through [inlineSwipe]
     * (spacing read from the FIELD, see [InlineWordPlanner]); a bar tap then replaces it there
     * and backspace removes it ([undoInlineSwipe]).
     *
     * Deliberately NOT run: autocap from the app's cursor (only the shift latch at swipe start
     * cases the word), context rescoring, possessive augmentation, final autocorrect, next-word
     * appends, ML capture, swipe-correction records, and every learn funnel — tap typing into
     * these fields learns nothing either (KeyEventHandler.sendText returns before
     * handle_text_typed), so neither does a swipe. The app's InputConnection is never touched.
     */
    private fun handleInlineSwipeResults(
        target: InlineTextTarget,
        predictions: List<String>?,
        scores: List<Int>?,
        shiftActive: Boolean,
        shiftLocked: Boolean,
        inputCoordinator: InputCoordinator,
        origin: SuggestionOrigin?,
    ) {
        // The swipe is not an app swipe: no app undo ownership, no ML row for a later bar tap.
        contextTracker.setWasLastInputSwipe(false)
        inputCoordinator.resetSwipeData()
        if (predictions.isNullOrEmpty()) {
            inlineSwipe.clear()
            suggestionBar?.clearSuggestions()
            return
        }
        val cased = predictionCoordinator.getWordPredictor()?.applyUserWordCaseToList(predictions) ?: predictions
        val words = cased.map { capitalizeIWord(applyShiftTransformation(it, shiftActive, shiftLocked)) }
        val swipeOrigin = origin ?: SuggestionOrigin.forSwipeEngineMode(config.swipe_engine_mode)
        val metas = List(words.size) { SuggestionMeta(swipeOrigin) }
        val bar = suggestionBar
        bar?.setShowScores(config.suggestion_bar_scores)
        bar?.setShowOriginMarkers(config.suggestion_provenance_markers)
        val generationBefore = bar?.contentGeneration()
        bar?.setSuggestionsWithScores(words, scores?.takeIf { it.size == words.size }, metas)
        // These words belong to the field: dropped when it goes away (onInlineFieldsClosed). A bar
        // that refused the update (password mode, a temporary message) still shows other content.
        // It does not count a repeat of the slate it already shows, so the same word swiped twice
        // changes nothing and the slate keeps its owner (audit L-8).
        inlineSlateGeneration = bar?.contentGeneration()?.takeIf { it != generationBefore || it == inlineSlateGeneration }
        // The engine's top word, not the bar's: the bar refuses updates in some states (an app
        // password field, a temporary message) and would answer with stale content.
        val top = words.first().takeIf { it.isNotEmpty() } ?: return
        if (!inlineSwipe.insert(target, top)) return
        inputCoordinator.triggerSwipeCompleteHaptic()
        // Same latch rule as the app path: a latched shift is spent by the word; caps lock stays.
        if (shiftActive && !shiftLocked) inputCoordinator.clearLatchedShiftAfterSwipe()
    }

    /**
     * A bar tap while an inline field owns typing ([onSuggestionSelected]): replaces the word
     * just swiped into that field when it is untouched, else inserts [word] as a new word.
     * Special chips (add to dictionary, exact add, swipe-preference offers) act on the APP's
     * typed word, so they are refused here. Returns the committed word, or null.
     */
    private fun commitInlineSuggestionTap(target: InlineTextTarget, word: String): String? {
        nextWordSuggestionsActive = false
        if (routeSuggestionSelection(word) !is SelectionRoute.CommitWord) return null
        val committed = capitalizeIWord(word.removePrefix("raw:"))
        return committed.takeIf { inlineSwipe.commitTap(target, it) }
    }

    /**
     * [KeyEventHandler.LearningHooks.inlineSpaceBeforeTap]: the automatic space a swiped word
     * owes the next tapped letter in an inline field, under `auto_space_after_suggestion`.
     */
    override fun inlineSpaceBeforeTap(typed: CharSequence): String {
        val target = inlineTargetProvider?.invoke() ?: return ""
        return inlineSwipe.spaceBeforeTap(target, typed, config.auto_space_after_suggestion)
    }

    /** [KeyEventHandler.LearningHooks.undoInlineSwipe]: #110's swipe undo, in the inline field. */
    override fun undoInlineSwipe(): Boolean {
        if (!config.backspace_undo_swipe) return false
        val target = inlineTargetProvider?.invoke() ?: return false
        return inlineSwipe.undo(target)
    }

    /**
     * Next-word call-site 3 (audit §4.4 recommended composition): after a swipe
     * auto-insert, append up to [NextWordPredictor.MAX_SWIPE_APPEND] next-word
     * candidates (learned tier when open, shipped tier always) AFTER the swipe alternates. The alternates are kept
     * so swipe correction still works; the appended entries carry NEXT_WORD
     * metas, which [onSuggestionSelected] uses to APPEND the tapped word
     * instead of replacing the auto-inserted swipe word.
     *
     * L3 (review 2026-08-06): candidate generation runs on the shared
     * [predictionTasks] executor, not the UI thread — the first lookup of a
     * language lazily LOADS its persisted n-gram blobs, which caused
     * first-swipe jank inline. The append post is guarded by the bar
     * generation (M6): if the bar changed while queued (user typed, new swipe),
     * the stale append is dropped. Everything read from the tracker and the config is read HERE,
     * on the main thread, for the word this swipe typed: the worker used to read the tracker
     * again, by then possibly past the next word (audit L-7).
     */
    private fun appendNextWordToSwipeAlternates(
        bar: SuggestionBar,
        barWords: MutableList<String>,
        barScores: MutableList<Int>,
        barMetas: MutableList<SuggestionMeta>,
        editorInfo: EditorInfo?
    ) {
        val generationAtSubmit = bar.contentGeneration()
        val contextWords = contextTracker.getContextWords().toList()
        val tiers = nextWordTiers(editorInfo, hasContext = contextWords.isNotEmpty())
        val predictor = predictionCoordinator.getWordPredictor()
        // Submitted even with nothing to look up: it cancels the previous word's prediction.
        predictionTasks.cancelAndSubmit {
            if (Thread.currentThread().isInterrupted) return@cancelAndSubmit
            if (!tiers.showStatic || predictor == null) return@cancelAndSubmit
            // The learned stores are read only when the learned tier is open.
            val candidates = NextWordPredictor.candidatesFor(tiers, contextWords, predictor)

            val existingLower = barWords.map { it.lowercase() }.toHashSet()
            val appendWords = mutableListOf<String>()
            val appendScores = mutableListOf<Int>()
            val appendMetas = mutableListOf<SuggestionMeta>()
            for (candidate in candidates) {
                if (appendWords.size >= NextWordPredictor.MAX_SWIPE_APPEND) break
                if (candidate.word.lowercase() in existingLower) continue
                appendWords.add(capitalizeIWord(candidate.word))
                appendScores.add(candidate.score)
                appendMetas.add(
                    SuggestionMeta(
                        SuggestionOrigin.NEXT_WORD,
                        note = NextWordPredictor.provenanceNote(candidate, contextWords)
                    )
                )
            }
            if (appendWords.isEmpty() || Thread.currentThread().isInterrupted) return@cancelAndSubmit

            mainHandler.post {
                // M6: the swipe-alternates bar this append targets must still be
                // the live content — abort if anything replaced it while queued.
                if (bar.contentGeneration() != generationAtSubmit) return@post
                barWords.addAll(appendWords)
                barScores.addAll(appendScores)
                barMetas.addAll(appendMetas)
                bar.setSuggestionsWithScores(barWords, barScores, barMetas)
            }
        }
    }

    /**
     * The next-word tier decision for the live editor state (maintainer decision 2026-09-26):
     * the STATIC tier needs only the feature pref and the ordinary suggestion-bar guards; the
     * LEARNED tier additionally needs the next-word "use learned data" switch, and in a private
     * (incognito) field its private-field switch too (G3, 2026-11-29; not the learning master,
     * which gates writes). See [NextWordPredictor.decideTiers].
     */
    private fun nextWordTiers(editorInfo: EditorInfo?, hasContext: Boolean): NextWordPredictor.TierGate =
        NextWordPredictor.decideTiers(
            featureEnabled = config.next_word_prediction_enabled,
            wordPredictionEnabled = config.word_prediction_enabled,
            isPasswordMode = isPasswordMode,
            specialPromptActive = specialPromptActive,
            inTermuxApp = isTerminalEditor(editorInfo),
            hasContext = hasContext,
            nextWordUseLearned = config.next_word_use_learned,
            nextWordUseLearnedInIncognito = config.next_word_use_learned_incognito,
            fieldAllowsPersonalizedLearning = fieldAllowsPersonalizedLearning // M5
        )

    /**
     * [text] carrying [word]'s alternatives as a SuggestionSpan ([SuggestionSpanPolicy],
     * [SuggestionSpanCommit]), or [text] itself when there are none, the field does not take
     * suggestions, or it is [excluded] (password, terminal-style / blind editor).
     */
    private fun withSuggestionSpan(
        text: String,
        word: String,
        candidates: List<String>,
        editorInfo: EditorInfo?,
        excluded: Boolean,
    ): CharSequence {
        if (excluded || candidates.isEmpty() || editorInfo == null) return text
        if (isTerminalEditor(editorInfo) || !SuggestionSpanPolicy.fieldAccepts(editorInfo.inputType)) return text
        val plan = SuggestionSpanPolicy.plan(text, word, candidates) ?: return text
        // The keyboard language's locale; the platform default if it is unset or malformed.
        val locale = runCatching { java.util.Locale.forLanguageTag(config.primary_language) }.getOrNull()
            ?.takeIf { it.language.isNotEmpty() } ?: java.util.Locale.getDefault()
        return SuggestionSpanCommit.decorate(text, plan, locale)
    }

    /**
     * Called when user selects a suggestion from the suggestion bar.
     * Handles autocorrect, text replacement, and context updates.
     *
     * @param word Selected word
     * @param ic InputConnection for text manipulation
     * @param editorInfo Editor info for app detection
     * @param resources Resources for metrics
     * @param isManualSelection True if user explicitly tapped a suggestion (skip final autocorrect),
     *                          false for auto-insert after swipe (final autocorrect may apply)
     * @return the processed word that was committed (post autocorrect / I-word handling), or null
     *         when nothing was committed (blank input, special-suggestion routes, autocorrect undo,
     *         no InputConnection, or a rejected/throwing editor write). The swipe path uses
     *         this acknowledgement for ownership and ML capture; strict text ownership
     *         additionally requires editor readback.
     * @param alternatives the other candidates of a swipe commit (the bar's words); offered by
     *         the editor's Replace popup through a SuggestionSpan ([SuggestionSpanPolicy]).
     */
    fun onSuggestionSelected(
        word: String?,
        ic: InputConnection?,
        editorInfo: EditorInfo?,
        resources: Resources,
        isManualSelection: Boolean = false,
        commitGuard: EditorCommitGuard? = null,
        alternatives: List<String> = emptyList()
    ): String? {
        // Null/empty check
        if (word.isNullOrBlank()) return null

        // A suggestion tap supersedes an undoable "Added …" confirmation (none can be on screen
        // while a chip is tappable, but a programmatic selection must not leave one armed).
        suggestionBar?.dismissUndoableMessage()

        // A deliberate bar tap while an inline field owns typing goes to that field, never to
        // the app behind the panel (the swipe auto-insert reaches the field before this method).
        if (isManualSelection) {
            inlineTargetProvider?.invoke()?.let { target -> return commitInlineSuggestionTap(target, word) }
            // The field the bar's words were swiped into is gone (a close path that did not report
            // it): those words were never the app's, so the tap is refused and the bar cleared.
            if (dropInlineSlate()) return null
        }

        // Next-word tap (audit §4.4): a whole-bar next-word display OR (call-site
        // 3) a per-suggestion NEXT_WORD meta on a mixed swipe-alternates bar —
        // either way the commit is tagged NEXT_WORD below. Consumed either way —
        // any selection ends the next-word display state.
        val tappedOrigin = suggestionBar?.getMetaForSuggestion(word)?.origin
        val wasNextWordSelection =
            nextWordSuggestionsActive || tappedOrigin == SuggestionOrigin.NEXT_WORD
        nextWordSuggestionsActive = false

        // R3: Route the special-suggestion protocol through the shared typed
        // routing decision (single source of truth) instead of ad-hoc prefix
        // parsing. routeSuggestionSelection is pure and unit-tested.
        when (val route = routeSuggestionSelection(word)) {
            // "Add to dictionary?" tap → add the word to the user dictionary.
            is SelectionRoute.AddToDictionary -> {
                handleAddToDictionary(route.word, ic, editorInfo)
                return null
            }
            // #42: "+word" tap → commit the exact typed word and add to dictionary.
            is SelectionRoute.ExactAdd -> {
                handleExactWordAdd(route.word, ic, editorInfo)
                return null
            }
            // Swipe-correction offer (audit 2026-09-26): accept → personal dictionary.
            is SelectionRoute.PreferSwipeWord -> {
                handlePreferSwipeWord(route.word, ic, editorInfo)
                return null
            }
            // Swipe-correction offer: "Don't ask" → never offer this word again.
            is SelectionRoute.DeclineSwipePreference -> {
                handleDeclineSwipePreference(route.word)
                return null
            }
            // Ordinary word: fall through to autocorrect/commit handling below.
            is SelectionRoute.CommitWord -> Unit
        }

        // Check if this is an autocorrect undo (user tapped the original word after autocorrect)
        val lastAutocorrectOriginal = contextTracker.getLastAutocorrectOriginalWord()
        if (contextTracker.getLastCommitSource() == PredictionSource.AUTOCORRECT &&
            lastAutocorrectOriginal != null &&
            word.equals(lastAutocorrectOriginal, ignoreCase = true)
        ) {
            // A tap faster than the caret sync that drops the pair ([dropUndoPairTheCaretLeft]):
            // write nothing. An ordinary commit of the typo would replace the word at the caret.
            if (dropUndoPairTheCaretLeft(ic, editorInfo)) suggestionBar?.clearSuggestions()
            else handleAutocorrectUndo(word, lastAutocorrectOriginal, ic, editorInfo)
            return null
        }

        if (ic == null) {
            clearRejectedCommitState()
            return null
        }

        var processedWord = word

        // Check if this is a raw prediction (user explicitly selected raw decoder output)
        // Raw predictions should skip autocorrect
        val isRawPrediction = processedWord.startsWith("raw:")

        // Strip "raw:" prefix before processing (v1.33.7: fixed regex to match actual prefix format)
        // Prefix format: "raw:word" not " [raw:0.08]"
        processedWord = processedWord.replace(Regex("^raw:"), "")

        // Issue #72: Capitalize "I" words (i → I, i'm → I'm, i'll → I'll)
        processedWord = capitalizeIWord(processedWord)

        // Check if this is a known contraction (already has apostrophes from displayText)
        // If it is, skip autocorrect to prevent fuzzy matching to wrong words
        val isKnownContraction = contractionManager.isKnownContraction(processedWord)

        // v1.1.87 / step 6: also protect contraction KEYS (apostrophe-free forms like "dont",
        // "cest") — they must not be fuzzy-matched to similar words. Parity with the deleted
        // InputCoordinator engine; oracle scenario 11 pins "dont" committing verbatim.
        val isContractionKey = contractionManager.isContractionKey(processedWord)

        // Skip autocorrect for:
        // 1. Known contractions (prevent fuzzy matching)
        // 2. Contraction keys (apostrophe-free forms — same protection)
        // 3. Raw predictions (user explicitly selected this decoder output)
        // 4. Manual selections (user explicitly tapped a swipe prediction - issue #63 fix)
        if (isKnownContraction || isContractionKey || isRawPrediction || isManualSelection) {
            if (isKnownContraction) {
                vlog { "KNOWN CONTRACTION: \"$processedWord\" - skipping autocorrect" }
            }
            if (isContractionKey) {
                vlog { "CONTRACTION KEY: \"$processedWord\" - skipping autocorrect" }
            }
            if (isRawPrediction) {
                vlog { "RAW PREDICTION: \"$processedWord\" - skipping autocorrect" }
            }
            if (isManualSelection) {
                vlog { "MANUAL SELECTION: \"$processedWord\" - skipping autocorrect (user chose this word)" }
            }
        } else {
            // v1.33.7: Final autocorrect - second chance autocorrect after beam search
            // Applies when auto-inserting a prediction (even if beam autocorrect was OFF)
            // Useful for correcting vocabulary misses
            // SKIP for known contractions, raw predictions, and manual selections
            // Never in a terminal: a shell token is not prose (`ls` must not become `is`), the
            // same rule the typed-word autocorrect at the space already follows.
            if (config.swipe_final_autocorrect_enabled && predictionCoordinator.getWordPredictor() != null &&
                !isTerminalEditor(editorInfo)
            ) {
                var correctedWord = predictionCoordinator.getWordPredictor()?.autoCorrect(processedWord)

                // If autocorrect found a better match, use it
                if (correctedWord != null && correctedWord != processedWord) {
                    // Preserve capitalization from original prediction
                    correctedWord = preserveCapitalization(processedWord, correctedWord)
                    correctedWord = capitalizeIWord(correctedWord)
                    vlog { "FINAL AUTOCORRECT: \"$processedWord\" → \"$correctedWord\"" }
                    processedWord = correctedWord
                }
            }
        }

        // W8 (audit 2026-09-26): with swipe_on_password_fields opted in, swipe commits (and taps
        // on the swipe alternates) reach this method from a password field. The text is still
        // committed — the user asked for that — but NOTHING about it may be learned. Detected
        // from the tracked mode OR the live editor, same rule as the swipe entry's D2 guard.
        val inPasswordField = isPasswordMode || SuggestionBar.isPasswordField(editorInfo)

        // CRITICAL: Save swipe flag before resetting for use in spacing logic below
        val isSwipeAutoInsert = contextTracker.wasLastInputSwipe()

        // Store ML data if this was a swipe prediction selection
        // Note: ML data collection is handled by InputCoordinator, not here
        // This handler only deals with suggestion selection logic

        // Reset swipe tracking
        contextTracker.setWasLastInputSwipe(false)

        // Swipe-correction tracking: the auto-inserted swipe word this tap REPLACED, if any.
        var replacedSwipeWord: String? = null
        // The leading space of the swipe this tap replaces (null: no replacement, or unknown).
        var replacedLeadingSpace: Boolean? = null
        lastSelectionCommitText = null

        // Terminal-style editors: what a typed-word tap appends (it never deletes there —
        // [TerminalSuggestionPolicy]); null everywhere else and for swipe commits.
        var terminalAppend: TerminalSuggestionPolicy.TapPlan.Append? = null
        // True when that append continues a tracked word (no leading space may separate them).
        var terminalAppendsToTypedWord = false

        ic?.let { inputConnection ->
            try {
                // Detect if we're in Termux for special handling
                val inTermuxApp = isTerminalEditor(editorInfo)

                // #151: URI/email/password/number fields never get cursor-sync
                // (shouldSyncForInputType skips them), so deletion counts from the
                // tracker are always (0,0) there. Tapping a suggestion in a browser
                // URL bar must still replace the typed partial token — we detect
                // these fields up front and (a) force the editor-scan fallback,
                // (b) never inject a leading space (it would corrupt the value).
                val syncSuppressedField = !contextTracker.shouldSyncForInputType(editorInfo)

                // Next-word call-site 3 (audit §4.4): a NEXT_WORD candidate that
                // was APPENDED after swipe alternates must append after the
                // auto-inserted word — clearing the tracking here prevents the
                // REPLACE branch below from deleting the swiped word.
                if (wasNextWordSelection &&
                    contextTracker.getLastCommitSource() == PredictionSource.SWIPE
                ) {
                    contextTracker.clearLastAutoInsertedWord()
                    contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)
                }

                // IMPORTANT: _currentWord tracks typed characters, but they're already committed to input!
                // When typing normally (not swipe), each character is committed immediately via KeyEventHandler
                // So _currentWord is just for tracking - the text is already in the editor
                // We should NOT delete _currentWord characters here because:
                // 1. They're already committed and visible
                // 2. Swipe gesture detection happens AFTER typing completes
                // 3. User expects swipe to ADD a word, not delete what they typed
                //
                // Example bug scenario:
                // - User types "i" (committed to editor, _currentWord="i")
                // - User swipes "think" (without space after "i")
                // - Old code: deletes "i", adds " think " → result: " think " (lost the "i"!)
                // - New code: keeps "i", adds " think " → result: "i think " (correct!)
                //
                // The ONLY time we should delete is when replacing an auto-inserted prediction
                // (handled below via _lastAutoInsertedWord tracking)

                // CRITICAL: If we just auto-inserted a word from a swipe, delete it for replacement
                // This allows user to tap a different prediction instead of appending
                // Only delete if the last commit was from a swipe (not from other sources)
                // Verified at use (2026-11-26): the swipe must still end the text before the
                // cursor. The tracking survives cursor moves, so with the cursor moved back into
                // an earlier word ("fix got| something") the delete below removed the LAST
                // swipe's length there ("fix got" → "", the tap then gave "git something") and
                // rolled back the wrong word's learning. The typed-word branch below replaces the
                // word at the cursor instead. A terminal-style editor cannot be read: trusted.
                if (!contextTracker.getLastAutoInsertedWord().isNullOrEmpty() &&
                    contextTracker.getLastCommitSource() == PredictionSource.SWIPE &&
                    (inTermuxApp || swipeEndsTextBeforeCursor(inputConnection))
                ) {
                    vlog { "REPLACE: Deleting auto-inserted word: '${contextTracker.getLastAutoInsertedWord()}'" }
                    val rejectedWord = contextTracker.getLastAutoInsertedWord().orEmpty()

                    // Exactly what the swipe committed, spaces included ([SmartAutoSpace.swipeReplacement]).
                    // The old count assumed `word + " "` and, in a terminal-style editor, added a
                    // Backspace whenever the character before the cursor was a space — but that is
                    // the swipe's own TRAILING space, so the extra key event erased the space before
                    // the word (RustDesk, 2026-10-25), and with auto-space-after off the plain count
                    // already reached one character past the word.
                    val replacement = SmartAutoSpace.swipeReplacement(
                        rejectedWord, contextTracker.getLastAutoInsertedText()
                    )
                    val deleteCount = replacement.deleteCount
                    replacedLeadingSpace = replacement.leadingSpace

                    if (inTermuxApp) {
                        // TERMUX / blind field: Backspace key events instead of InputConnection
                        // methods (no editable buffer). Readback cannot tell how much the swipe typed:
                        // RustDesk's hidden field is unchanged by a key-event Backspace, so only the
                        // recorded commit text can.
                        vlog { "TERMUX: Using backspace key events to delete $deleteCount chars" }
                        repeat(deleteCount) {
                            keyeventhandler.send_key_down_up(KeyEvent.KEYCODE_DEL, 0)
                        }
                    } else {
                        // NORMAL APPS: Use InputConnection methods
                        if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                            val debugBefore = inputConnection.getTextBeforeCursor(50, 0)
                            Log.d(TAG, "REPLACE: Text before cursor (50 chars): '$debugBefore'")
                        }
                        vlog { "REPLACE: Delete count = $deleteCount" }

                        // Delete the auto-inserted word and its space
                        inputConnection.deleteSurroundingText(deleteCount, 0)

                        if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                            val debugAfter = inputConnection.getTextBeforeCursor(50, 0)
                            Log.d(TAG, "REPLACE: After deleting word, text before cursor: '$debugAfter'")
                        }

                        // Legacy tracking only (commit text unknown): a space before the word may
                        // have been the swipe's own, so delete it and let the leading-space rule
                        // below decide again. With the text known the deletion above was exact.
                        val textBefore = if (replacement.leadingSpace == null) {
                            inputConnection.getTextBeforeCursor(1, 0)
                        } else {
                            null
                        }
                        vlog { "REPLACE: Checking for leading space, got: '$textBefore'" }
                        if (textBefore != null && textBefore.isNotEmpty() && textBefore[0] == ' ') {
                            vlog { "REPLACE: Deleting leading space" }
                            // Delete the leading space too
                            inputConnection.deleteSurroundingText(1, 0)

                            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                                val debugFinal = inputConnection.getTextBeforeCursor(50, 0)
                                Log.d(TAG, "REPLACE: After deleting leading space: '$debugFinal'")
                            }
                        }
                    }

                    // W2 (audit 2026-09-26): the replaced swipe word was REJECTED. Its commit
                    // already ran the learn funnel (prev→rejected, window += rejected); roll that
                    // back before updateContext() below learns the replacement, so the context LM
                    // ends with prev→chosen and never rejected→chosen. Same API and gate contract
                    // as the bar-tap autocorrect undo ([handleAutocorrectUndo]).
                    // TODO: verify deletion and replace its learning through exact receipts;
                    // acknowledgement of the new commit does not make earlier edits atomic.
                    rollbackRejectedWord(rejectedWord)
                    replacedSwipeWord = rejectedWord

                    // Clear the tracking variables
                    contextTracker.clearLastAutoInsertedWord()
                    contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)
                }
                // Case 7 (Note10+ r21): the bar is still the last swipe's (its tracking stands) but
                // the swipe no longer ends the text before the caret: the caret moved before its
                // selection update arrived. Its alternate belongs to another word, so the tap
                // must not replace the word under the caret. Refused; the stale bar goes.
                else if (isManualSelection && !inTermuxApp &&
                    !contextTracker.getLastAutoInsertedWord().isNullOrEmpty() &&
                    contextTracker.getLastCommitSource() == PredictionSource.SWIPE
                ) {
                    vlog { "REPLACE refused: a tap on the last swipe's alternate with the caret elsewhere" }
                    contextTracker.clearLastAutoInsertedWord()
                    contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)
                    suggestionBar?.clearSuggestions()
                    return null
                }
                // ALSO: If user is selecting a prediction during regular typing, delete the partial word
                // This handles typing "hel" then selecting "hello" - we need to delete "hel" first
                // v1.2.6: Also handles cursor mid-word - need to delete BOTH prefix AND suffix
                // #78: Fall back to scanning the editor when ContextTracker has no composing-region
                // info (Termux/Fennec address bar/Google Keep commit chars without composing-text).
                else if (!isSwipeAutoInsert) {
                    // v1.2.6 FIX: Do immediate cursor sync to get accurate prefix/suffix
                    // The debounced sync may not have completed yet
                    // v1.2.7: CRITICAL - Clear expectingSelectionUpdate flag first!
                    // If a previous deletion set this flag and onUpdateSelection hasn't fired yet,
                    // the sync would be skipped, causing suffix deletion to fail (e.g., "ca|n't" → "canteen n't")
                    contextTracker.expectingSelectionUpdate = false
                    // A terminal-style editor exposes no readable text buffer (syncing against
                    // it reads "" and zeroes the word) and the app can change the line without the
                    // IME seeing it: Termux's toolbar TAB completed `ec` to `echo `, its toolbar
                    // CTRL turned a committed "c" into ^C and a fresh prompt (Saga, 2026-10-15).
                    // Deleting the tracked word's length there removed text that was not the
                    // word, so a tap only APPENDS what follows the tracked word, and a suggestion
                    // that would need a deletion is refused ([TerminalSuggestionPolicy]). The bar
                    // offers extensions only, so a refusal means the word changed under the chip.
                    if (inTermuxApp) {
                        val trackedWord = contextTracker.getCurrentWord()
                        when (val plan = TerminalSuggestionPolicy.planTap(trackedWord, processedWord)) {
                            is TerminalSuggestionPolicy.TapPlan.Append -> {
                                terminalAppend = plan
                                terminalAppendsToTypedWord = trackedWord.isNotEmpty()
                            }
                            TerminalSuggestionPolicy.TapPlan.Refuse -> {
                                vlog { "TERMINAL: tap does not extend the tracked word; nothing sent" }
                                return null
                            }
                        }
                    } else if (!wasNextWordSelection) {
                        contextTracker.synchronizeWithCursor(
                            inputConnection,
                            config.primary_language,
                            editorInfo
                        )
                    }

                    // A next-word candidate follows the word before the caret; it never replaces
                    // it. Next-word entries exist only while no new word has been started (a
                    // typed letter clears them), so whatever word touches the caret is a
                    // COMMITTED word: a sync here read it as a partial and deleted it whenever
                    // no space separated it from the caret (`I wan| to go` → tap "want" → tap
                    // next-word "to" → `I to`; or auto-space off; review 2026-11-14 H1). Nothing
                    // is deleted; the leading-space rule below supplies the separator.
                    var (prefixDelete, suffixDelete) = if (inTermuxApp || wasNextWordSelection) {
                        0 to 0
                    } else {
                        contextTracker.getCharsToDeleteForPrediction()
                    }

                    // #78 fallback: when ContextTracker reports 0 length, scan the editor
                    // for a partial word ending immediately before the cursor. Treats
                    // letters, digits, apostrophes, and hyphens as word characters so
                    // hyphenated typing ("co-o" → "co-op") works correctly.
                    // #151: also fall back when cursor-sync is suppressed for this input
                    // type (URL bars, email fields) — there currentWord IS tracked from
                    // typing (non-zero), but sync never populated the deletion counts,
                    // so without the scan the typed partial ("exa") was left behind and
                    // the tap produced "exa example ".
                    // Never in a terminal-style editor: there the tracker is the only record of
                    // the word, and a blind field's readback is not the user's text — RustDesk's
                    // hidden field starts as 1024 '1' characters, so the scan would read a
                    // 64-char "word" and send 64 Backspaces to the remote (2026-10-13).
                    if (prefixDelete == 0 && suffixDelete == 0 && !inTermuxApp && !wasNextWordSelection &&
                        (contextTracker.getCurrentWordLength() == 0 || syncSuppressedField)) {
                        try {
                            val before = inputConnection.getTextBeforeCursor(64, 0)?.toString() ?: ""
                            if (before.isNotEmpty()) {
                                // A Persian half-space is part of the partial between Arabic
                                // letters and at the cursor edge, and an Indic vowel sign or
                                // virama on its letter, or a ZWJ inside a Bengali word (also at
                                // the cursor edge), is part of it too (WordChars).
                                var wordStart = before.length
                                while (wordStart > 0) {
                                    val c = before[wordStart - 1]
                                    val inWord = c.isLetterOrDigit() || c == '\'' || c == '-' ||
                                        WordChars.isZwnjWordCharBeforeCursor(before, wordStart - 1, null) ||
                                        WordChars.isAttachedSpellingMarkAt(before, wordStart - 1) ||
                                        WordChars.isZwjWordCharBeforeCursor(before, wordStart - 1, null)
                                    if (!inWord) break
                                    wordStart--
                                }
                                val partialLen = before.length - wordStart
                                if (partialLen in 1..64) {
                                    prefixDelete = partialLen
                                    vlog { "TYPING PREDICTION (#78 fallback): scanned editor, prefixDelete=$partialLen" }
                                }
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "TYPING PREDICTION: editor-scan fallback failed", e)
                        }
                    }

                    if (prefixDelete == 0 && suffixDelete == 0) {
                        // Nothing to delete — neither composing-text nor a partial word at cursor.
                    } else {
                        vlog { "TYPING PREDICTION: Deleting partial word - prefix=$prefixDelete, suffix=$suffixDelete" }
                        // Ordinary editors only: a terminal-style editor never deletes here (above).
                        inputConnection.deleteSurroundingText(prefixDelete, suffixDelete)

                        if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                            val debugAfter = inputConnection.getTextBeforeCursor(50, 0)
                            Log.d(TAG, "TYPING PREDICTION: After deleting partial, text before cursor: '$debugAfter'")
                        }
                    }
                }

                // Add space before word if previous character isn't whitespace.
                // For tapped suggestions (not swipe), respect auto_space_before_suggestion setting.
                // Swipe auto-inserts always get the leading space since the swipe replaces no typed text.
                val needsSpaceBefore = if (replacedLeadingSpace != null) {
                    // A tap replacing a swipe takes exactly the swipe's place, leading space
                    // included — independent of the tapped-suggestion setting and of readback
                    // (a blind field's readback still shows the swiped word).
                    replacedLeadingSpace == true
                } else if (!isSwipeAutoInsert && !wasNextWordSelection && !config.auto_space_before_suggestion) {
                    // User disabled leading space before tapped suggestions. Not for a next-word
                    // candidate: it is a NEW word after a committed one, and without a separator
                    // it would glue onto it ("wantto").
                    false
                } else if (terminalAppendsToTypedWord) {
                    // The remainder continues the typed letters on the line (a blind field's
                    // readback — RustDesk's '1' placeholders — must not decide this).
                    false
                } else if (syncSuppressedField) {
                    // #151: never inject a leading space into URL/email/etc. fields —
                    // after replacing "exa" in "https://exa" the previous char is '/',
                    // and " example" would corrupt the URL.
                    false
                } else {
                    try {
                        // SAS-1: read TWO chars — straight quotes " and ' are opener vs
                        // possessive/closing depending on the char before them
                        val textBefore = inputConnection.getTextBeforeCursor(2, 0)
                        if (textBefore != null && textBefore.isNotEmpty()) {
                            val prevChar = textBefore.last()
                            val charBeforePrev =
                                if (textBefore.length >= 2) textBefore[textBefore.length - 2] else null
                            // SAS-1: no leading auto-space after opening punctuation
                            // ( [ { " ' “ ‘ ¿ ¡ — `("` + swipe "word" → `(word`, not `( word`
                            SmartAutoSpace.needsLeadingSpace(prevChar, charBeforePrev)
                        } else {
                            false
                        }
                    } catch (e: Exception) {
                        // If getTextBeforeCursor fails, assume we don't need space before
                        false
                    }
                }

                // v1.2.6 FIX: Check if there's already a space after cursor (mid-sentence replacement)
                // Don't add trailing space if one already exists to avoid double spaces
                val hasSpaceAfter = try {
                    val textAfter = inputConnection.getTextAfterCursor(1, 0)
                    textAfter != null && textAfter.isNotEmpty() && textAfter[0].isWhitespace()
                } catch (e: Exception) {
                    false
                }

                // Apply capitalization if user was typing with shift (first letter uppercase)
                val currentWord = contextTracker.getCurrentWord()
                val shouldCapitalize = currentWord.isNotEmpty() && currentWord[0].isUpperCase()
                val capitalizedWord = terminalAppend?.word ?: if (shouldCapitalize && processedWord.isNotEmpty()) {
                    processedWord.replaceFirstChar {
                        if (it.isLowerCase()) it.titlecase(java.util.Locale.getDefault()) else it.toString()
                    }
                } else {
                    processedWord
                }

                // Commit the selected word
                // #78: Only skip trailing space when:
                // 1. auto_space_after_suggestion is disabled (user preference #82)
                // 2. OR there's already a space after cursor (mid-sentence replacement)
                // The previous Termux-app override has been removed — Termux users who want
                // no trailing space should disable auto_space_after_suggestion.
                // The decision itself lives in SmartAutoSpace (pure, unit-tested) so it
                // can't drift from AutoSpaceLogicTest.
                val trailingSpaceMode = SmartAutoSpace.decideTrailingSpace(
                    autoSpaceAfterEnabled = config.auto_space_after_suggestion,
                    isSwipeAutoInsert = isSwipeAutoInsert,
                    hasSpaceAfter = hasSpaceAfter
                )
                // What goes on the line: the whole word, or in a terminal-style editor only what
                // follows the typed letters already there (the line then reads capitalizedWord).
                val insertedWord = terminalAppend?.suffix ?: capitalizedWord
                val insertMode: String
                val textToInsert = when (trailingSpaceMode) {
                    SmartAutoSpace.TrailingSpaceMode.NO_SPACE_USER_DISABLED -> {
                        // #82: User disabled auto-space after suggestion (tap selection only)
                        insertMode = "AUTO-SPACE DISABLED"
                        if (needsSpaceBefore) " $insertedWord" else insertedWord
                    }
                    SmartAutoSpace.TrailingSpaceMode.NO_SPACE_MID_SENTENCE -> {
                        // v1.2.6: Mid-sentence replacement - don't add trailing space (already exists)
                        insertMode = "MID-SENTENCE (hasSpaceAfter=true)"
                        if (needsSpaceBefore) " $insertedWord" else insertedWord
                    }
                    SmartAutoSpace.TrailingSpaceMode.TRAILING_SPACE -> {
                        // Normal apps (incl. Termux when user opts in) or swipe: Insert word with trailing space
                        insertMode = "NORMAL/SWIPE MODE (needsSpaceBefore=$needsSpaceBefore, isSwipe=$isSwipeAutoInsert, capitalize=$shouldCapitalize)"
                        if (needsSpaceBefore) " $insertedWord " else "$insertedWord "
                    }
                }
                vlog { "$insertMode: textToInsert len=${textToInsert.length}" }

                // v1.2.7: Mark space as auto-inserted for smart punctuation
                // #78: Trailing space is added when neither user-disabled nor mid-sentence applies
                val addedTrailingSpace =
                    trailingSpaceMode == SmartAutoSpace.TrailingSpaceMode.TRAILING_SPACE

                // SAS-1: capture the pre-commit cursor position so the pending
                // auto-space carries a position stamp (validated at punctuation time;
                // -1 when the editor doesn't support ExtractedText → legacy check)
                // Feature C: a word committed with no space after it because the user turned
                // the automatic space off ends where an opening mark gets a space before it.
                val endsWithoutSpace =
                    trailingSpaceMode == SmartAutoSpace.TrailingSpaceMode.NO_SPACE_USER_DISABLED
                val preCommitCursorPos = if (addedTrailingSpace || endsWithoutSpace) {
                    PredictionContextTracker.currentCursorPosition(inputConnection)
                } else {
                    -1
                }

                vlog { "Committing text: len=${textToInsert.length}" }
                // The other candidates ride along as a SuggestionSpan for the editor's Replace
                // popup: a swipe's bar words, or — for a tap that replaced a swiped word — that
                // word and the bar (research 2026-10-15 §1.2). Same characters either way, so
                // the commit guard's readback is unaffected.
                val spanCandidates = alternatives.ifEmpty {
                    replacedSwipeWord?.let { listOf(it) + (suggestionBar?.getCurrentSuggestions() ?: emptyList()) } ?: emptyList()
                }
                val committedText = withSuggestionSpan(
                    textToInsert, insertedWord, spanCandidates, editorInfo,
                    excluded = inTermuxApp || terminalAppend != null || inPasswordField,
                )
                if ((commitGuard != null && !commitGuard.prepare(inputConnection)) ||
                    !inputConnection.commitText(committedText, 1) ||
                    (commitGuard != null && !commitGuard.accepted(inputConnection, textToInsert))) {
                    clearRejectedCommitState()
                    return null
                }
                // Track the exact spelling acknowledged by the editor, including a
                // typed partial's capitalization, rather than the offered candidate.
                processedWord = capitalizedWord
                lastSelectionCommitText = textToInsert
                // This word is now the last commit, so an earlier autocorrect's undo record is
                // stale. The swipe auto-insert below records ITSELF as the last auto-insert, and
                // Backspace's #110 autocorrect undo paired that word with the old typo: `teh` →
                // `the`, swipe `world`, Backspace gave `the teh` and learned `teh` (Note10+ r32,
                // 2026-11-29). Every commit of this engine (swipe, continuous phrase word, bar
                // tap) ends the previous word's undo here.
                contextTracker.clearAutocorrectTracking()

                if (endsWithoutSpace && preCommitCursorPos >= 0) {
                    contextTracker.markWordEnd(preCommitCursorPos + textToInsert.length)
                } else {
                    contextTracker.invalidateWordEnd()
                }
                if (addedTrailingSpace) {
                    contextTracker.markAutoSpacePending(
                        if (preCommitCursorPos >= 0) preCommitCursorPos + textToInsert.length else -1
                    )
                    // #151 TSR: some composing-less editors (URL bars, GPTAssist-class
                    // fields) drop the trailing space of this commit app-side. Arm the
                    // trailing-space watch: the next cursor callback landing at stamp−1
                    // is the dropped-space signature, and the next alphanumeric
                    // keystroke then owes a leading space (KeyEventHandler.sendText).
                    contextTracker.markTrailingSpaceWatch(
                        if (preCommitCursorPos >= 0) preCommitCursorPos + textToInsert.length else -1,
                        textToInsert.dropLast(1)
                    )
                } else {
                    // SAS-1: a re-commit without a fresh trailing space makes any
                    // previously pending auto-space stale — invalidate it
                    contextTracker.invalidateAutoSpacePending()
                    // #151 TSR: same staleness rule for the trailing-space watch
                    contextTracker.clearTrailingSpaceWatch()
                }

                // Track that this commit was from candidate selection (manual tap)
                // Note: Auto-insertions set this separately to SWIPE
                if (contextTracker.getLastCommitSource() != PredictionSource.SWIPE) {
                    contextTracker.setLastCommitSource(
                        if (wasNextWordSelection) PredictionSource.NEXT_WORD
                        else PredictionSource.CANDIDATE_SELECTION
                    )
                }
            } catch (e: Exception) {
                // Log the failure (type/message only, never committed text) and reset the
                // selection-tracking state so a botched commit can't leave stale context
                // (hardening ported from the deleted InputCoordinator engine, step 6).
                Log.e(TAG, "Suggestion commit rejected (${e.javaClass.simpleName})")
                clearRejectedCommitState()
                return null
            }

            // Record user selection for adaptation learning — behind the MASTER
            // on-device-learning gate (Task A): UserAdaptationManager persists
            // selection counts to prefs and previously had NO preference gate.
            // M5: an incognito field (IME_FLAG_NO_PERSONALIZED_LEARNING) suppresses
            // this learning path too.
            // W1 (audit 2026-09-26): only a MANUAL selection (a bar tap) is a selection. The swipe
            // auto-insert also routes through here (isManualSelection=false); recording it taught
            // every mis-swipe as if the user had chosen it, and a corrective tap then only tied
            // the score. The auto-inserted word's other learning (context LM + vocabulary via
            // updateContext below) is kept, and rolled back if the user replaces or undoes it.
            // D5 (2026-11-29): only a word of the combined dictionary — a tap on the typed word
            // chip of an unknown word (or the autocorrect undo's original) records nothing.
            if (isManualSelection && !inPasswordField &&
                LearningGate.canLearnAdaptation(config.on_device_learning_enabled) &&
                fieldAllowsLearning &&
                predictionCoordinator.getWordPredictor()?.isInCombinedDictionary(processedWord.trim()) == true
            ) {
                predictionCoordinator.getAdaptationManager()?.recordSelection(processedWord.trim())
            }

            // The selection REPLACES any typed partial / joiner stem (W5/W7): the selected word
            // is what gets learned, so neither may be flushed later.
            pendingTypedWord = null
            pendingJoinerStem = null

            // Update context with the selected word — never from a password field (W8).
            if (!inPasswordField) updateContext(processedWord, inputConnection)

            // Clear current word
            // NOTE: Don't clear suggestions here - they're re-displayed after auto-insertion
            contextTracker.clearCurrentWord()

            // Swipe corrections: a bar tap over the auto-inserted swipe word IS a correction; any
            // other manual selection is the next committed word (it may resolve a backspace undo).
            // The swipe auto-insert itself (isManualSelection=false) is noted by the caller.
            // When this records the offer-triggering correction, the offer claims the bar and
            // the next-word call below stands down (it honours specialPromptActive).
            if (isManualSelection) {
                val replaced = replacedSwipeWord
                val correction = if (replaced != null) {
                    swipeCorrectionsOrClear(editorInfo)?.onSwipeReplacedFromBar(replaced, processedWord)
                } else {
                    swipeCorrectionsOrClear(editorInfo)?.onWordCommitted(
                        processedWord, editorBeforeCursorFor(inputConnection, processedWord)
                    )
                }
                (recordSwipeCorrection(correction, editorInfo) ?: takeDeferredSwipeOffer(editorInfo))
                    ?.let { showSwipePreferenceOffer(it, inputConnection) }
            }

            // Next-word prediction call-site 2 (audit §4.4): after a MANUAL tap
            // commit the context just grew — chain another round of context-only
            // candidates (this is what makes "want" → tap "to" → suggest
            // "go/see/be" flow). H2 (review 2026-08-06): gated on
            // isManualSelection — the swipe AUTO-INSERT also routes through this
            // method, and an ungated call here replaced the swipe-alternates bar
            // (breaking swipe correction); the auto-insert path composes
            // next-word candidates via call-site 3 (appendNextWordToSwipeAlternates)
            // instead, which APPENDS after the alternates.
            if (isManualSelection) {
                maybeShowNextWordPredictions(editorInfo)
            }
        }

        processedWord?.let { rememberVerifiedWord(ic, editorInfo, it, isSwipeAutoInsert = isSwipeAutoInsert) }
        return processedWord
    }

    /**
     * Editor ownership and the original commit source survive a suffix-only undo.
     * [commitCallbacks] holds the intermediate carets of the commit that produced [edit]
     * (before/after a separate separator or deletion write); they can be reported after
     * the receipt exists. Copies share it on purpose: a restamp keeps the late allowance.
     */
    private data class WordEditReceipt(
        val ic: InputConnection, val info: EditorInfo, val session: Long,
        val configVersion: Int, val language: String, val edit: VerifiedSuffixEdit,
        val learning: LearningCommit?, val originalSource: PredictionSource,
        val originalSwipeAutoInsert: Boolean,
        val commitCallbacks: OwnedSelectionLedger = OwnedSelectionLedger(0),
    )
    private class SuffixOperation(
        val id: Long, val receipt: WordEditReceipt,
        val callbacks: OwnedSelectionLedger = OwnedSelectionLedger(MAX_SUFFIX_CALLBACKS),
        var expected: EditorReadback? = null,
    )
    private var wordEditReceipt: WordEditReceipt? = null

    /**
     * The keyboard just pasted ([onTextPasted]) and the user has typed nothing since: the word at
     * the caret came from the paste, so the `+word` chip and the add prompt do not offer it.
     * Cleared by the next typed text, a Backspace and a field start.
     */
    private var pastedTextAtCaret = false
    private var suffixOperation: SuffixOperation? = null
    private var suffixOperationId = 0L
    private var wordEditSession = 0L
    private var lastLearningCommit: LearningCommit? = null

    /**
     * Where the newest learned word sits in the editor: [anchor] is the text before it (the
     * [SwipeCorrectionTracker.editorContinuesAnchor] contract: a whole-field prefix when shorter
     * than [SwipeCorrectionTracker.ANCHOR_WINDOW], else that window's suffix). Lets the next
     * commit prove that [word] was deleted or rewritten through ordinary editing and roll its
     * learn back (W2 follow-up 2026-11-26, [reconcileLearnWithEditor]); null [anchor] when the read
     * cannot prove the old word's place (the adjacency check still uses [word]).
     */
    private class LearnedPlacement(
        val commit: LearningCommit,
        val word: String,
        /** The text before [word] (a window suffix, or the whole field when shorter); "" for the field's first word. */
        val anchor: String,
        /** [anchor] is the whole field before the word (compared exactly, not as a suffix). */
        val wholeField: Boolean,
        /** [anchor] proves the place on its own: not blank, and the whole field or a full window. */
        val provable: Boolean,
        /** The separator run the editor showed after [word] at its commit (`" "`, `", "`, "" …). */
        val trailing: String,
        /** The text after the cursor at the commit (what followed [word] + [trailing]); null if unreadable. */
        val after: String?,
    ) {
        /** Set once an edit left the word's region: later edits do no editor reads for it. */
        var editChecksOff = false

        /**
         * Set when this placement is watched again because the word learned after it was removed
         * from the editor: what is left of that word (`to` of `toy`), which still sits after this
         * word's separator until it is deleted too. "" when nothing is left.
         */
        var remains = ""
    }

    /** One editor read around the caret: text before (null if unreadable) and after it. */
    private class CaretRead(val before: String?, val after: String?)

    /**
     * An IME deletion (Backspace, the editor's word delete sent by the keyboard) is on its way to
     * the editor: the next shrinking selection update was caused by the keyboard itself, which
     * is what lets a field's FIRST word (an empty anchor) be proven deleted (audit A3); an app
     * clearing its field after a send never sets it.
     */
    private var imeDeletionPending = false

    private var learnedPlacement: LearnedPlacement? = null

    /**
     * The placement of the word learned before [learnedPlacement] while the learn window still
     * ends with it, so that when the newest word is undone (the #110 Backspace undo, a proven
     * removal) the restored previous word is watched again (Saga r22: `so ` + swipe `well`, the
     * undo, `so` deleted by hand, then `fix` learned `so → fix`).
     */
    private var previousPlacement: LearnedPlacement? = null

    /**
     * A non-restart `onStartInput` came since the input view last started: the app bound another
     * editor (another field, a new browser tab, a recreated window), which may look exactly like
     * the last one. A hide and re-show of the same field (Back, then a tap) has none.
     */
    private var inputStartedSinceView = false

    /**
     * The learn window may hold another field's words: the view started after another editor was
     * bound ([inputStartedSinceView]) in a field that looks the same (Chrome's textareas all report
     * one package / field id / input type) and is not empty. The next commit keeps the window
     * only when the editor shows the window's last word at its recorded place (Fable review
     * 2026-11-27, #1: tab A `my diagnosis is`, tab B's draft ending in `is`, `great` learned
     * `diagnosis is great`).
     */
    private var windowNeedsProof = false

    /**
     * A restarting `onStartInput` came since the input view last started. Chrome (and Compose,
     * Flutter) move between the fields of one host view with `imm.restartInput`, so a restart
     * can be another field (Fable re-check 2026-11-27, #1); the IME's own configuration change
     * (a rotation) restarts the same one.
     */
    private var inputRestartedSinceView = false

    /**
     * While a proof is due: was the field, as last read BEFORE the newest deletion, exactly the
     * newest learned (blank-anchor) word with its separator (or the bare word), the caret at its
     * end? Read at the view start and at every selection update that is not a deletion, so a
     * Backspace or word delete is judged by the field before it (Fable check of dbe38d8be, #1: a read after the
     * deletion accepted "", `m` or `mo` for `mop `, so an emptied or one-letter look-alike
     * un-learned field A's word). Null when not tracked. Pixel / Saga r23 L2b: after a rotation (the keyboard's
     * config restart, then Chrome's re-bind on a tap, or a native field's window restore) neither
     * the EditorInfo nor a blank anchor proved the field's first word, so its deletion by the
     * keyboard's own Backspace took nothing back (`mop` 6 → 7, `got (1×)`).
     */
    private var fieldShowedOnlyTheFirstWord: Boolean? = null

    /** CleverKeysService.onStartInput: see [inputStartedSinceView] and [inputRestartedSinceView]. */
    fun onInputStarted(restarting: Boolean) {
        if (restarting) inputRestartedSinceView = true else inputStartedSinceView = true
    }

    /**
     * What makes a field the same field. The incognito bit is part of it (Fable review 2026-11-27,
     * #1): a private tab and an ordinary one that otherwise look the same are two fields.
     */
    private data class FieldIdentity(
        val packageName: String?, val fieldId: Int, val inputType: Int, val allowsLearning: Boolean,
    ) {
        /**
         * The same field across an input restart: only the input class and variation count
         * (Fable check of b12ff1d0c, #1). A restart that toggles flags (TextView.setInputType, a
         * Compose KeyboardOptions change, a page changing autocapitalize or inputmode:
         * CAP_SENTENCES, NO_SUGGESTIONS …) is still the field; text → email or password is not.
         */
        fun sameAcrossRestart(other: FieldIdentity): Boolean =
            packageName == other.packageName && fieldId == other.fieldId && allowsLearning == other.allowsLearning &&
                (inputType and CLASS_AND_VARIATION) == (other.inputType and CLASS_AND_VARIATION)

        companion object {
            private const val CLASS_AND_VARIATION = InputType.TYPE_MASK_CLASS or InputType.TYPE_MASK_VARIATION

            fun of(info: EditorInfo) = FieldIdentity(
                info.packageName, info.fieldId, info.inputType,
                LearningGate.fieldAllowsPersonalizedLearning(info.imeOptions),
            )
        }
    }

    /** The field the input view last started for; null before any. */
    private var startedFieldIdentity: FieldIdentity? = null

    /**
     * `CleverKeysService.onStartInputView`. Only a NEW field ends Auto-Detect's verdict and puts
     * next-word back in the primary language ([Predictor.onInputSessionChanged]): another app,
     * field or input type. A restart of the same editor (`restarting`: a rotation, a WebView or
     * chat app restarting its input) and a hide and re-show of the same field keep a correct
     * detection (Fable review 2026-11-26: each of them, and a dictation write, used to wipe it,
     * so Spanish needed five new words to come back).
     */
    fun onInputFieldStarted(info: EditorInfo?, restarting: Boolean, ic: InputConnection? = null) {
        // D4: another field (or the same one restarted) never keeps the old field's prompt.
        dismissBarPrompt()
        pastedTextAtCaret = false
        // TODO(Note10+ r23, kept): a word still being typed when an app moves to another of its
        // fields with an input restart (two textareas on one page) is not learned, so its pair
        // (`word → is`) is lost. A restart has no onFinishInputView, so
        // flushTypedWordOnFinishInput never runs, and the cursor sync in the new field abandons the
        // pending word. Safe (nothing wrong is learned); flushing here would need the old field's
        // text, which the new connection no longer shows.
        val identity = info?.let { FieldIdentity.of(it) }
        // The learning write gate's editor kind (2026-11-28): terminals and blind fields learn
        // nothing. A hostile EditorInfo that throws is treated as blind (fail closed); typing
        // behaviour asks isTerminalEditor separately and is unaffected.
        fieldEditorKind = info?.let {
            runCatching { TerminalUtils.editorKind(it, config.custom_terminal_packages) }
                .getOrDefault(TerminalUtils.EditorKind.REMOTE)
        }
        fieldInputTypeForbidsLearning = info?.let { !LearningGate.inputTypeAllowsLearning(it.inputType) } ?: false
        val boundAnotherEditor = inputStartedSinceView
        val restartedInput = restarting || inputRestartedSinceView
        inputStartedSinceView = false
        inputRestartedSinceView = false
        // A restart into a field of another identity is another field (#1: a text input after a
        // textarea in one WebView). With no field started yet there is nothing to compare.
        val started = startedFieldIdentity
        val identityChanged = if (restarting) {
            started != null && identity != null && !identity.sameAcrossRestart(started)
        } else {
            identity != startedFieldIdentity
        }
        // Note10+ r22: every Chrome textarea reports the same package / field id / input type, so
        // a new tab looked like the same field and kept the detected language. An EMPTY editor
        // right after the app bound another editor is a new field. Only then (Fable #3): Back and
        // a tap on a chat box emptied by sending binds nothing and keeps the detected language;
        // nor after a restart, which a rotation of that box also is.
        // A restart into an EMPTY editor while a non-empty whole-field placement is held is
        // another field too (Fable check of dbe38d8be, #1): the held word cannot be in it.
        val emptiedUnderPlacement = restarting && learnedPlacement?.wholeField == true &&
            info != null && ic != null && editorLooksEmpty(info, ic)
        val newField = identityChanged || emptiedUnderPlacement ||
            (!restarting && boundAnotherEditor && info != null && ic != null && editorLooksEmpty(info, ic))
        startedFieldIdentity = identity
        // A field that looks the same after another editor was bound, or after a restart (another
        // textarea of the same page, or the same field after a rotation): its next commit must
        // show the window's last word at its anchor. A field's first word (blank anchor) cannot,
        // so it loses its pair across a restart; a proven deletion lifts the requirement.
        // Sticky until proven (Fable check of dbe38d8be, #2): a plain hide and re-show after a
        // restart or bind into a look-alike binds nothing, and recomputing it here dropped it.
        windowNeedsProof = !newField && (windowNeedsProof || boundAnotherEditor || restartedInput)
        // A restart of the same field whose EditorInfo shows the newest learned word where it was
        // committed needs nothing more (Fable check of b12ff1d0c, #2: after a Chrome rotation a
        // field's first word was no longer taken back by Backspace, nor kept its pair).
        if (windowNeedsProof && restartedInput && !boundAnotherEditor && info != null &&
            learnedPlacement?.let { placementShownByEditorInfo(it, info) } == true
        ) {
            windowNeedsProof = false
        }
        // Final Fable audit M3 (2026-11-28): the last swipe's alternates and the autocorrect undo
        // belong to the field they were made in. After a bind or a restart into a field that is
        // new, or that looks the same but is unproven (another textarea of one WebView), a tap on
        // an alternate replaced the word at B's caret when B's text ended with it, and
        // rolled back A's kept word; the #110 Backspace undo reads the same tracking. Both end
        // here, with the bar that offered them. A proven restart (above) keeps them.
        val unprovenRebind = windowNeedsProof && (boundAnotherEditor || restartedInput)
        if (newField || unprovenRebind) dropUndoTargetsOfAnotherField()
        fieldShowedOnlyTheFirstWord = null
        if (ic != null) noteFieldBeforeDeletion(ic)
        if (newField) {
            val predictor = predictionCoordinator.getWordPredictor()
            // H1: the learn window ends with the field (moved here from onFinishInputView's flush,
            // which also ran for a hide and re-show of the same field, Pixel r22 R3).
            predictor?.clearContext()
            predictor?.onInputSessionChanged()
            // Another field's word is no proof about this one's text.
            learnedPlacement = null
            previousPlacement = null
        }
        // Nor do its words belong in this field: a tap wrote `hello`'s next word into an empty one
        // (rc.4, Pixels, 2026-12-26). A page moves between its fields with a restart that looks
        // like the same field's; an EMPTY editor there does not hold the text the words follow
        // (Pixel 11 Pro, 2026-12-26). Autofill chips are no words, so a bar they already fill stays.
        // TODO: a restart into a look-alike field WITH text keeps the old words until its caret is
        // read; telling it from a rotation of the same field needs that field's text.
        if (suggestionBar?.hasSuggestions() == true &&
            (newField || (unprovenRebind && info != null && ic != null && editorLooksEmpty(info, ic)))
        ) {
            clearBarOfAnotherField()
        }
    }

    /**
     * Empties the bar at a field change. The dismissable prompts are gone by then
     * ([dismissBarPrompt] runs first), so what still holds the bar ([specialPromptActive]) is the
     * old field's autocorrect undo pair: it stayed, and a tap on it wrote the typo into the new
     * field (both Pixels, 2026-12-26).
     */
    private fun clearBarOfAnotherField() {
        specialPromptActive = false
        suggestionBar?.clearSuggestions()
    }

    /**
     * M3: forget the swipe REPLACE target and the autocorrect undo of the previous field, and
     * clear the bar that offered them. A no-op without either, so a bar
     * this field filled (inline autofill chips) is left alone.
     */
    private fun dropUndoTargetsOfAnotherField() {
        val swiped = !contextTracker.getLastAutoInsertedWord().isNullOrEmpty()
        val corrected = contextTracker.getLastAutocorrectOriginalWord() != null
        if (!swiped && !corrected) return
        contextTracker.clearLastAutoInsertedWord()
        contextTracker.clearAutocorrectTracking()
        contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)
        clearBarOfAnotherField()
    }

    /**
     * At an input restart, without a call to the app: does [info] show [placed] where its commit
     * left it? API 30+: its initial text before the caret is the anchor, the word and its
     * separator (exactly, for a whole-field placement), and the text after the caret is the one
     * recorded. Below API 30: the caret of a whole-field placement is where its commit left it.
     */
    private fun placementShownByEditorInfo(placed: LearnedPlacement, info: EditorInfo): Boolean {
        val recordedAfter = placed.after ?: return false
        val tail = placed.word + placed.trailing
        val full = placed.anchor + tail
        if (!EditorInitialText.supported()) {
            // TODO(final Fable audit, low, 2026-11-28): below API 30 the EditorInfo carries no
            // initial text, so this proof is the caret offset alone: a look-alike field whose text
            // has the same length (`fix toy ` vs `abc def `) passes it and the learn window
            // continues there. A bounded getTextBeforeCursor read compared with the placement
            // would make it exact; not done for 2.0 (API 24-29 only).
            return placed.wholeField && info.initialSelStart == full.length && info.initialSelEnd == full.length
        }
        if (!placed.wholeField && !placed.provable) return false
        val window = SwipeCorrectionTracker.ANCHOR_WINDOW
        val (before, after) = EditorInitialText.around(info, maxOf(full.length + 1, window)) ?: return false
        val beforeShown = if (placed.wholeField) {
            before.length == full.length && before.startsWith(placed.anchor) &&
                before.regionMatches(placed.anchor.length, tail, 0, tail.length, ignoreCase = true)
        } else {
            before.length >= full.length &&
                before.regionMatches(before.length - full.length, placed.anchor, 0, placed.anchor.length) &&
                before.regionMatches(before.length - tail.length, tail, 0, tail.length, ignoreCase = true)
        }
        return beforeShown && after.take(window) == recordedAfter.take(window)
    }

    /**
     * The field is empty: its EditorInfo puts the caret at the start (a WebView may not have
     * synced its text to the connection yet, so a caret inside text wins over empty reads) and
     * both sides of the caret read back empty (null reads prove nothing).
     */
    private fun editorLooksEmpty(info: EditorInfo, ic: InputConnection): Boolean {
        if (info.initialSelStart > 0 || info.initialSelEnd > 0) return false
        val before = editorTextBeforeCursor(ic, 1) ?: return false
        val after = editorTextAfterCursor(ic, 1) ?: return false
        return before.isEmpty() && after.isEmpty()
    }

    /**
     * The suffix-edit session ends (a restarted input, a hidden keyboard, a dictation write). The
     * learned word's placement is NOT tied to it (audit A1, 2026-11-26): its proofs read the
     * editor, and the predictor's receipt decides whether a rollback may still run. Nulling it
     * here turned both rollbacks off while the learn window kept the word, so a restart followed
     * by deleting `got` and typing `git` learned got→git.
     */
    /**
     * N-f (Note10+ r41, 2026-11-30): the editor was shown again without a new input start (the
     * service's onShowInputRequested). When the word in progress ([PredictionContextTracker]
     * current word) is not what the editor holds before its caret ([TypedWordReconcile]), it never
     * reached the editor (a blurred Chrome page dropped every edit) or is gone: the word, its
     * receipts and the bar that offered it are dropped, so the next letter starts a new word.
     * Terminals and blind remote fields are left alone (their read-back is not the user's text,
     * see [PredictionContextTracker.synchronizeWithCursor]); a failed read decides nothing.
     *
     * @return true when the word was dropped (the caller asks auto-capitalisation again)
     */
    fun reconcileTypedWordWithEditor(ic: InputConnection?, info: EditorInfo?): Boolean {
        val word = contextTracker.getCurrentWord()
        if (word.isEmpty() || ic == null || isTerminalEditor(info)) return false
        val before = runCatching { ic.getTextBeforeCursor(TypedWordReconcile.readLength(word), 0) }.getOrNull()
        if (!TypedWordReconcile.editorLacksTypedWord(word, before)) return false
        return dropTrackedWord()
    }

    /**
     * Drops the word in progress, its receipts and its bar: the editor it was typed for never got
     * it. [reconcileTypedWordWithEditor] after a read proved it; the service's rotation probe when
     * the editor's connection was found gone (N1 residual, r42 2026-12-01: Chrome's blurred page).
     * Returns whether there was a word to drop.
     */
    fun dropTrackedWord(): Boolean {
        if (contextTracker.getCurrentWord().isEmpty()) return false
        contextTracker.clearCurrentWord()
        contextTracker.clearCurrentWordSuffix()
        onEditorSessionChanged()
        if (!specialPromptActive) suggestionBar?.clearSuggestions()
        return true
    }

    fun onEditorSessionChanged() {
        // D4: a hidden keyboard, a restarted input or a dictation (voice) write ends the prompt.
        dismissBarPrompt()
        wordEditSession++; wordEditReceipt = null; suffixOperation = null; lastLearningCommit = null
        // A new field (or a hidden keyboard): nothing predicted before speaks for its caret.
        resetEchoSkip()
        forgetAutocorrectContext()
    }

    /**
     * Receipt for a just-committed word: one editor readback (3 InputConnection reads; the
     * whole-word check reuses its guard text).
     *
     * TODO(perf, review 2026-10-07 #3): this still runs after every committed word and typed
     * space. Deferring it to command time was rejected: the receipt's caret and guard text are
     * what let a command prove the cursor never left the word (a move away and back, or a
     * coalesced/missing selection callback, is otherwise indistinguishable from staying), and
     * the plan requires verifying cursor location, not just matching text. A safe deferral
     * needs a commit-time caret source that costs no round-trip; none is available on the
     * InputConnection API.
     */
    private fun rememberVerifiedWord(ic: InputConnection?, info: EditorInfo?, word: String,
        ownsSpace: Boolean = contextTracker.lastSpaceWasAutoInserted, isSwipeAutoInsert: Boolean = false) {
        wordEditReceipt = null; suffixOperation = null
        if (ic == null || info == null || isPasswordMode || SuggestionBar.isPasswordField(info)) return
        val edit = runCatching { VerifiedSuffixEdit.capture(ic, word, ownsSpace) }.getOrNull() ?: return
        // A commit may be several writes (typed word's separator, partial deletion, then
        // "word "). Their intermediate carets precede the word and can be reported after
        // this receipt exists; allow exactly those two positions, readback-verified.
        val wordStart = edit.editor.start - word.length - edit.space.length
        val now = android.os.SystemClock.uptimeMillis()
        val commitCallbacks = OwnedSelectionLedger(2).apply {
            for (position in listOf(wordStart - 1, wordStart)) if (position >= 0) stamp(position, position, now)
        }
        wordEditReceipt = WordEditReceipt(ic, info, wordEditSession, config.snapshot.version,
            config.primary_language, edit, lastLearningCommit,
            if (isSwipeAutoInsert) PredictionSource.SWIPE else contextTracker.getLastCommitSource(), isSwipeAutoInsert,
            commitCallbacks)
    }
    private fun receiptSessionIsCurrent(receipt: WordEditReceipt): Boolean =
        receipt.session == wordEditSession && receipt.configVersion == config.snapshot.version &&
            receipt.language == config.primary_language && !isPasswordMode &&
            keyeventhandler.isCurrentEditor(receipt.ic, receipt.info)

    /**
     * A continuous-swipe boundary appended one verified separator after this word.
     * Preserve its exact learning handle; this is an editor receipt update, not a
     * second word commit or a second learning event.
     */
    fun onContinuousSeparatorAccepted(ic: InputConnection, info: EditorInfo, word: String): Boolean {
        val old = wordEditReceipt ?: return false
        if (old.ic !== ic || old.info !== info || !receiptSessionIsCurrent(old) ||
            old.edit.baseWord != word || old.edit.suffix.isNotEmpty() || old.edit.space.isNotEmpty() ||
            old.learning !== lastLearningCommit ||
            !EditorReadback.matchesReplacement(ic, old.edit.editor, " ", old.edit.editor.start + 1)) return false
        val edit = runCatching { VerifiedSuffixEdit.capture(ic, word, ownsSpace = true) }.getOrNull() ?: return false
        if (wordEditReceipt !== old || !receiptSessionIsCurrent(old)) return false
        wordEditReceipt = old.copy(edit = edit, originalSwipeAutoInsert = true)
        suffixOperation = null
        contextTracker.markAutoSpacePending(edit.editor.start)
        return true
    }

    /**
     * Append a deliberate continuous-swipe separator as one owned editor operation.
     * Guard composition, synchronous callbacks and the final readback before
     * restamping; keep the word's existing learning event and never retry a write.
     */
    fun appendContinuousSeparator(ic: InputConnection, info: EditorInfo, word: String,
        ownsSession: () -> Boolean): Boolean {
        val old = currentWordReceipt() ?: return false
        if (old.ic !== ic || old.info !== info || old.edit.baseWord != word ||
            old.edit.suffix.isNotEmpty() || old.edit.space.isNotEmpty()) return false
        val operation = startSuffixOperation(old)
        val accepted = runCatching {
            if (!ownsSession() || !prepareSuffixSelection(operation, old.edit.editor) ||
                !ic.finishComposingText() || !ownsSession() || !old.edit.matches(ic)) return@runCatching false
            val end = Math.addExact(old.edit.editor.start, 1)
            val expected = old.edit.editor.copy(start = end, end = end,
                before = (old.edit.editor.before + " ").takeLast(EditorReadback.GUARD_LENGTH))
            if (!prepareSuffixSelection(operation, expected) || !ic.commitText(" ", 1) ||
                !ownsSession() || suffixOperation !== operation || wordEditReceipt !== old ||
                !expected.matches(ic) || !onContinuousSeparatorAccepted(ic, info, word)) return@runCatching false
            // The restamp helper clears stale callback allowances. Retain only this
            // operation's bounded ledger; it expires by consumption or its time bound.
            suffixOperation = operation
            true
        }.getOrDefault(false)
        if (!accepted) rejectSuffixOperation(operation)
        return accepted
    }

    private fun currentWordReceipt(): WordEditReceipt? {
        val receipt = wordEditReceipt ?: return null
        if (!receiptSessionIsCurrent(receipt) || !runCatching { receipt.edit.matches(receipt.ic) }.getOrDefault(false)) {
            wordEditReceipt = null; suffixOperation = null; return null
        }
        return receipt
    }
    /**
     * Permit only callbacks stamped by the current bounded edit. Callback coordinates
     * alone are insufficient: current editor text, selection and session must match too.
     * Android supplies no operation IDs and may report a write several loop turns late,
     * so each allowance ([OwnedSelectionLedger]) expires by consumption, replacement or
     * its time bound — never by loop turn. Unmatched, expired or ambiguous callbacks
     * conservatively drop destructive ownership. Returns true only for owned callbacks;
     * those skip phrase cancellation and cursor tracking.
     */
    fun validateWordReceiptSelection(start: Int, end: Int): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        var operation = suffixOperation
        if (operation != null && operation.callbacks.isExpired(now)) { suffixOperation = null; operation = null }
        if (operation != null && operation.callbacks.contains(start, end, now) &&
            receiptSessionIsCurrent(operation.receipt) && operation.expected?.matches(operation.receipt.ic) == true) {
            // The operation object stays published: a synchronous editor reports its
            // final caret before finishSuffixEdit checks the operation's identity.
            operation.callbacks.consume(start, end, now)
            return true
        }
        // A fully consumed operation no longer explains anything; judge by the receipt.
        val active = operation?.takeUnless { it.callbacks.isEmpty }
        val receipt = wordEditReceipt ?: return false
        // Intermediate carets of the receipt's own commit can still arrive behind a later
        // separator operation (written after it); they are owned only on exact readback.
        if (start == end && receipt.commitCallbacks.contains(start, end, now) &&
            receiptSessionIsCurrent(receipt) && runCatching { receipt.edit.matches(receipt.ic) }.getOrDefault(false)) {
            receipt.commitCallbacks.consume(start, end, now)
            return true
        }
        if (active != null || start != receipt.edit.editor.start || end != receipt.edit.editor.end ||
            !receiptSessionIsCurrent(receipt)) {
            wordEditReceipt = null; suffixOperation = null
        } else if (receipt.edit.suffix.isNotEmpty()) {
            // Only a suffixed receipt is re-read here: a stale one must not swallow the next
            // Backspace. A plain word receipt is re-verified in full when a command uses it
            // (currentWordReceipt), so the callback after every word costs no round-trip.
            currentWordReceipt()
        }
        return false
    }

    /**
     * Share the owned-callback gate between the service and native integration
     * tests. Verified own edits must not also look like manual cursor movement
     * to phrase cancellation or automatic-space tracking. Selection UI still
     * receives every callback independently of this gate.
     */
    fun onEditorSelectionChanged(start: Int, end: Int, onUnownedSelection: () -> Unit) {
        // D4: before anything else reads the bar's state — an app-side edit (its own paste, a
        // cleared field, a caret the user placed) ends the prompt even though the keyboard sent
        // nothing. Owned callbacks included: the editor then still shows the prompt's own state.
        promptAnchor?.let { anchor -> if (!editorStillShows(anchor, start, end)) dismissBarPrompt() }
        if (!validateWordReceiptSelection(start, end)) onUnownedSelection()
    }

    private fun startSuffixOperation(receipt: WordEditReceipt): SuffixOperation =
        SuffixOperation(++suffixOperationId, receipt).also { suffixOperation = it }

    private fun prepareSuffixSelection(operation: SuffixOperation, expected: EditorReadback): Boolean {
        if (suffixOperation !== operation || !receiptSessionIsCurrent(operation.receipt) ||
            wordEditReceipt !== operation.receipt ||
            !operation.callbacks.stamp(expected.start, expected.end, android.os.SystemClock.uptimeMillis())) return false
        operation.expected = expected
        return true
    }

    private fun rejectSuffixOperation(operation: SuffixOperation) {
        // A reentrant field switch owns its own state; never clear that new session.
        if (receiptSessionIsCurrent(operation.receipt)) clearRejectedCommitState()
        if (suffixOperation === operation) suffixOperation = null
    }

    override fun appendSuffix(suffix: String): Boolean {
        val receipt = currentWordReceipt() ?: return false
        if (receipt.edit.suffix.isNotEmpty()) return false
        val predictor = predictionCoordinator.getWordPredictor()
        if (receipt.learning != null && predictor?.canReplaceLearningCommit(receipt.learning, fieldAllowsLearning) != true) {
            wordEditReceipt = null; suffixOperation = null; return false
        }
        val operation = startSuffixOperation(receipt)
        val edit = runCatching { receipt.edit.append(receipt.ic, suffix) { prepareSuffixSelection(operation, it) } }.getOrNull()
        if (edit == null) { rejectSuffixOperation(operation); return false }
        return finishSuffixEdit(operation, edit)
    }
    override fun undoSuffix(): Boolean {
        val receipt = wordEditReceipt?.takeIf { it.edit.suffix.isNotEmpty() } ?: return false
        // Once a suffix undo was requested, rejection must not fall through to a
        // normal Backspace or the whole-word swipe undo in this same key dispatch.
        if (currentWordReceipt() == null) { clearRejectedCommitState(); return true }
        val operation = startSuffixOperation(receipt)
        val edit = runCatching { receipt.edit.undo(receipt.ic) { prepareSuffixSelection(operation, it) } }.getOrNull()
        if (edit == null) { rejectSuffixOperation(operation); return true }
        finishSuffixEdit(operation, edit)
        return true
    }
    private fun finishSuffixEdit(operation: SuffixOperation, edit: VerifiedSuffixEdit): Boolean {
        val old = operation.receipt
        if (suffixOperation !== operation || wordEditReceipt !== old || !receiptSessionIsCurrent(old) ||
            !runCatching { edit.matches(old.ic) }.getOrDefault(false)) {
            rejectSuffixOperation(operation); return false
        }
        val oldWord = old.edit.baseWord + old.edit.suffix
        val newWord = edit.baseWord + edit.suffix
        val predictor = predictionCoordinator.getWordPredictor()
        val replacement = old.learning?.let { predictor?.replaceLearningCommit(it, newWord, fieldAllowsLearning) }
        val fresh = (replacement as? LearningCommitReplacement.Applied)?.commit
        if (old.learning != null && fresh == null) predictor?.clearContext()
        contextTracker.rollbackLastWord(oldWord)
        val restoringBase = edit.suffix.isEmpty()
        contextTracker.commitWord(newWord,
            if (restoringBase) old.originalSource else PredictionSource.CANDIDATE_SELECTION,
            restoringBase && old.originalSwipeAutoInsert)
        contextTracker.clearAutocorrectTracking()
        contextTracker.clearTrailingSpaceWatch(); contextTracker.invalidateAutoSpacePending()
        if (edit.space.isNotEmpty()) contextTracker.markAutoSpacePending(edit.editor.start)
        swipeCorrectionTracker?.clear(); suggestionBar?.clearSuggestions()
        wordEditReceipt = old.copy(edit = edit, learning = fresh)
        lastLearningCommit = fresh
        // The learned word is now [newWord]; the old placement no longer describes it. Watch the
        // new word where the editor now shows it, so a later deletion of `cat's` (or of `cat`
        // after the suffix undo) still takes its learning back (test-gap audit 2026-11-28, item 2:
        // a null placement left `fix → cat's` learned after the word was deleted). The word
        // before it keeps its own placement ([previousPlacement]); an unreadable editor watches nothing.
        learnedPlacement = fresh?.let { commit -> placementOf(newWord, commit, readAroundCaret(old.ic, newWord)) }
        // The operation's callback allowance stays until its own callbacks consume it,
        // a later operation replaces it, or its time bound passes (OwnedSelectionLedger).
        return true
    }

    private fun clearRejectedCommitState() {
        wordEditReceipt = null; suffixOperation = null; lastLearningCommit = null
        contextTracker.clearLastAutoInsertedWord()
        contextTracker.clearAutocorrectTracking()
        contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)
        contextTracker.setWasLastInputSwipe(false)
        contextTracker.invalidateAutoSpacePending()
        contextTracker.clearTrailingSpaceWatch()
        contextTracker.expectingSelectionUpdate = false
        contextTracker.clearCurrentWord()
        contextTracker.clearCurrentWordSuffix()
        pendingTypedWord = null
        pendingJoinerStem = null
        swipeCorrectionTracker?.clear()
    }

    /**
     * Next-word prediction (audit 2026-08-06 §4; `next_word_prediction_enabled`, default ON
     * since 2026-09-26): generate context-only candidates — the learned n-gram LM when the
     * learned tier is open, the shipped static LM always — and show them in the (otherwise
     * empty) suggestion bar.
     *
     * Pure gating + generation live in [NextWordPredictor] (unit-tested); this method
     * owns only the impure wiring — config/tracker reads, the shared
     * [predictionTasks] executor (same cancellation semantics as
     * [updatePredictionsForCurrentWord]), and the main-thread bar post. Runs the
     * store lookups off the UI thread.
     *
     * An empty candidate set leaves the bar untouched (empty) — showing nothing
     * is the designed common case (§4.2 confidence floor).
     *
     * @param contextOverride when non-null, use THESE words as the prediction
     *   context instead of the session's committed-word history — the
     *   cursor-park path (L5) supplies the words read from the editor text
     *   before the parked cursor. An EMPTY override means "parked at a
     *   sentence start / empty field": no candidates are generated (the
     *   session context must NOT be used as a fallback there, or parking in
     *   unrelated text would predict from stale session words).
     */
    private fun maybeShowNextWordPredictions(
        editorInfo: EditorInfo?,
        contextOverride: List<String>? = null
    ) {
        val contextWords = contextOverride ?: contextTracker.getContextWords().toList()
        val tiers = nextWordTiers(editorInfo, hasContext = contextWords.isNotEmpty())
        if (!tiers.showStatic) return
        val predictor = predictionCoordinator.getWordPredictor() ?: return

        // M6 (review 2026-08-06): snapshot the bar generation at submit time —
        // any bar-content change between now and the queued post (swipe results,
        // autocorrect prompt, another prediction pass) bumps it, and the post
        // aborts instead of overwriting the newer state.
        val generationAtSubmit = suggestionBar?.contentGeneration() ?: return

        predictionTasks.cancelAndSubmit {
            if (Thread.currentThread().isInterrupted) return@cancelAndSubmit

            // Learned tier only when `tiers.useLearned`; the shipped tier always (2026-09-26).
            val candidates = NextWordPredictor.candidatesFor(tiers, contextWords, predictor)
            if (candidates.isEmpty()) return@cancelAndSubmit

            // Presentation (§4.4): stored lowercase → restore "I" forms and
            // user-dictionary proper-noun case for display.
            val displayWords = predictor.applyUserWordCaseToList(
                candidates.map { capitalizeIWord(it.word) }
            )
            val scores = candidates.map { it.score }
            // Task B: NEXT_WORD metas with the learned statistics behind each
            // candidate (frequency + conditional probability) as the sheet note.
            val metas = candidates.map { candidate ->
                SuggestionMeta(
                    SuggestionOrigin.NEXT_WORD,
                    note = NextWordPredictor.provenanceNote(candidate, contextWords)
                )
            }

            if (Thread.currentThread().isInterrupted || specialPromptActive) return@cancelAndSubmit
            mainHandler.post {
                // Skip if state moved on while queued: special prompt appeared or the
                // user already started typing the next word.
                if (specialPromptActive || isPasswordMode) return@post
                if (contextTracker.getCurrentWordLength() > 0) return@post
                suggestionBar?.let { bar ->
                    // M6: abort when the bar changed since submit — this post is stale.
                    if (bar.contentGeneration() != generationAtSubmit) return@post
                    nextWordSuggestionsActive = true
                    bar.setShowScores(config.suggestion_bar_scores)
                    bar.setShowOriginMarkers(config.suggestion_provenance_markers)
                    bar.setSuggestionsWithScores(displayWords, scores, metas)
                }
            }
        }
    }

    /**
     * Next-word call-site 4 (audit §4.4): the cursor parked after existing text
     * with NO partial word under it — e.g. tapping at the end of a sentence.
     * InputCoordinator's empty-prefix cursor-sync branch routes here instead of
     * clearing the bar directly, so context-only candidates can surface exactly
     * like Gboard's tap-into-text behavior. Every next-word guard applies; when
     * the feature is off this degrades to the original clear.
     *
     * L5 (review 2026-08-06 — RESOLVED): candidates derive from the text
     * actually before the parked cursor. [readEditorParkContext] performs a
     * guarded, gate-checked `getTextBeforeCursor` read and tokenizes it via
     * the pure [NextWordPredictor.contextFromEditorText] (sentence-boundary
     * aware), so parking in an unrelated paragraph predicts from THAT
     * paragraph. When the editor cannot be read (no InputConnection, provider
     * failure) the session context is the fallback — the pre-fix behavior.
     */
    fun handleCursorParkPrediction(editorInfo: EditorInfo?, ic: InputConnection? = null) {
        // W5: no word before the cursor — nothing typed is pending any more. (A joiner stem
        // survives: right after typing "don'" the sync parks here too; completion re-checks the
        // stem against the editor before learning it.)
        pendingTypedWord = null
        // The sync re-read the editor here: a letter typed at this caret may skip its echo's sync.
        caretSettledBySync = true
        typedEchoAdvance = 0
        if (isPasswordMode) return
        // The cursor callback that follows the commit which raised a swipe-correction offer lands
        // here (no word at the cursor) — the offer must survive it, as the add-to-dictionary
        // prompt survives via InputCoordinator's preserve branch.
        if (swipePreferenceOffer != null && specialPromptActive) return
        suggestionBar?.clearSuggestions()
        // The bar is idle with nothing at the cursor — the moment for an offer deferred from
        // Enter / a field exit / a settled re-swipe (it replaces the next-word candidates).
        takeDeferredSwipeOffer(editorInfo)?.let {
            showSwipePreferenceOffer(it, ic)
            return
        }
        maybeShowNextWordPredictions(editorInfo, readEditorParkContext(ic, editorInfo))
    }

    /**
     * L5: read + tokenize the words before the parked cursor.
     *
     * Guarded on the CHEAP static-tier prerequisites (feature pref, word prediction,
     * password / special prompt / Termux) so a field that can never surface a next-word
     * candidate is never read. Returns null on any read failure so the caller falls back to
     * session context; an empty list is a REAL result ("parked at a sentence start — show
     * nothing").
     *
     * 2026-09-26: the learning gates (master, context-aware, incognito flag) no longer guard
     * this read. The static tier needs the previous word with learning off, and reading the
     * words before the cursor is what every ordinary prediction does in any field, incognito
     * included. The words are used for this one lookup and never recorded: nothing here
     * reaches the learn funnel, and the learned stores are consulted only when
     * [NextWordPredictor.TierGate.useLearned] is true.
     */
    private fun readEditorParkContext(ic: InputConnection?, editorInfo: EditorInfo?): List<String>? {
        if (ic == null) return null
        if (!nextWordTiers(editorInfo, hasContext = true).showStatic) return null
        return try {
            ic.getTextBeforeCursor(EDITOR_PARK_CONTEXT_CHARS, 0)
                ?.let { NextWordPredictor.contextFromEditorText(it) }
        } catch (e: Exception) {
            Log.w(TAG, "Cursor-park editor read failed; falling back to session context", e)
            null
        }
    }

    /**
     * Handle "Add to dictionary?" tap: add the word to user dictionary.
     * Does not modify the input text since the word is already committed.
     *
     * @param wordToAdd The word to add to dictionary (stored as [userWordStorageForm])
     */
    private fun handleAddToDictionary(wordToAdd: String, ic: InputConnection?, editorInfo: EditorInfo?) {
        if (wordToAdd.isEmpty()) {
            Log.w(TAG, "ADD TO DICTIONARY: Empty word, ignoring")
            return
        }

        vlog { "ADD TO DICTIONARY: Adding '$wordToAdd'" }

        // Add to user dictionary, without a capital auto-capitalisation put there
        val add = addWordFromBar(wordToAdd, ic, editorInfo)

        // Clear tracking
        contextTracker.clearAutocorrectTracking()
        // v1.2.6: Clear special prompt flag
        specialPromptActive = false

        // Tappable confirmation (bar clears after it instead of restoring the prompt)
        confirmDictionaryAdd(add.stored, add.outcome, R.string.suggestion_added_to_dictionary, add.list)
    }

    /** What a bar add stored, whether it was new, and the non-active list it went to (if any). */
    private data class BarAdd(val stored: String, val outcome: DictionaryManager.UserWordAdd, val list: String?)

    /**
     * THE personal-dictionary write of every bar add (the "Add to dictionary?" prompt, also
     * offered after an autocorrect undo, and the "+word" chip). Multi-language (2026-11-26): while Auto-Detect has
     * freshly switched the next-word language to the secondary
     * ([Predictor.autoDetectedSecondaryLanguage]) the word goes to the secondary's list;
     * otherwise to the primary's.
     *
     * Refreshing the primary's words is what makes the word appear in predictions at once. A
     * secondary-list write reaches its consumers without it: the service's preference listener
     * rebuilds the secondary tap dictionary with its custom words
     * (`PredictionCoordinator.onUserWordsChanged` → `WordPredictor.loadSecondaryDictionaryAsync`),
     * and the CTC engine resolves the secondary's lexicon on every decode
     * (`CtcEngineAdapter.decodeAsync` → `lexiconFor`, which re-reads `custom_words_<lang>` and
     * keys its memo on that content). The geometric engine decodes the primary only.
     */
    private fun addWordFromBar(word: String, ic: InputConnection?, editorInfo: EditorInfo?): BarAdd {
        val secondary = predictionCoordinator.getWordPredictor()?.autoDetectedSecondaryLanguage()
            ?.takeIf { it.isNotBlank() }
        val stored = userWordStorageForm(word, ic, editorInfo, secondary)
        val dictionary = predictionCoordinator.getDictionaryManager()
        val outcome = if (secondary != null) {
            dictionary?.addUserWordOutcome(stored, secondary)
        } else {
            dictionary?.addUserWordOutcome(stored)
        } ?: DictionaryManager.UserWordAdd.NOT_NEW
        predictionCoordinator.refreshCustomWords()
        return BarAdd(stored, outcome, secondary)
    }

    /**
     * The form every IME add path stores [word] in ([UserWordCasing.storageForm], 2026-11-25):
     * lowercase when its only capital is its first letter and it sits at a sentence start the
     * field auto-capitalises (never in a name field: CAP_WORDS only, or a person-name variation), so a word added at a field or sentence start (`Grüezi`, `Parcero`) does not
     * come out capitalised mid-sentence ever after; otherwise [word] as given.
     *
     * Read AFTER the word was committed: the editor text before the cursor must contain it, and
     * the text before it is what decides. A failed read means no evidence, and [word] is kept.
     * A word already stored in exactly this casing is kept too, so the add stays the no-op it was
     * rather than adding a second, lowercase entry. The confirmation and its undo use the
     * returned form, so the undo removes exactly what was stored.
     */
    private fun userWordStorageForm(
        word: String, ic: InputConnection?, editorInfo: EditorInfo?, list: String? = null
    ): String {
        if (!UserWordCasing.hasAutoCapitalShape(word)) return word
        val inputType = editorInfo?.inputType ?: 0
        val isText = inputType and android.text.InputType.TYPE_MASK_CLASS == android.text.InputType.TYPE_CLASS_TEXT
        val mode = UserWordCasing.AutoCapMode.of(
            autocapEnabled = config.autocapitalisation,
            capSentences = inputType and android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES != 0,
            personName = isText && inputType and android.text.InputType.TYPE_MASK_VARIATION ==
                android.text.InputType.TYPE_TEXT_VARIATION_PERSON_NAME,
        )
        // Only a sentence field folds; CAP_WORDS-only and person-name fields are name fields
        // (Fable audits 2026-11-26).
        if (mode != UserWordCasing.AutoCapMode.SENTENCES) return word
        val dictionary = predictionCoordinator.getDictionaryManager()
        val stored = if (list != null) dictionary?.isUserWord(word, list) else dictionary?.isUserWord(word)
        if (stored == true) return word
        val window = word.length + USER_WORD_CASING_CONTEXT_CHARS
        val before = try {
            ic?.getTextBeforeCursor(window, 0)?.toString()
        } catch (e: Exception) {
            Log.w(TAG, "Editor read for the stored word's casing failed; keeping it as typed", e)
            null
        }
        val locale = java.util.Locale.forLanguageTag(list ?: activeLanguageCode())
        return UserWordCasing.storageForm(word, before, mode, readWindowFilled = (before?.length ?: 0) >= window, locale = locale)
    }

    /**
     * The "Added “[word]” to dictionary" confirmation every IME add path shows (2026-09-26, user
     * request). When the add actually INSERTED ([DictionaryManager.addUserWord] = true) it is
     * the undoable bar message ([SuggestionBar.showUndoableMessage]): first tap arms "Tap again
     * to undo", second tap runs [undoDictionaryAdd]. A no-op add (the word was already stored)
     * gets the plain message — an undo there would delete a word the user already had.
     *
     * Not a Toast: Toasts render beneath the IME window (`ime-visual-feedback` skill) and cannot
     * be tapped; the bar is the one feedback surface the user can act on.
     *
     * @param messageRes the confirmation text, one `%1$s` for [word]
     * @param list the language list the add wrote to when it is not the active (primary) one
     *   ([DictionaryManager.addUserWord] with a language); the undo removes from that list
     */
    private fun confirmDictionaryAdd(
        word: String,
        outcome: DictionaryManager.UserWordAdd,
        messageRes: Int,
        list: String? = null,
    ) {
        // Pre-tag audit 2026-11-28 follow-up: the store refused the add (its stored list is
        // unreadable and was kept): say it failed, with nothing to undo.
        if (outcome == DictionaryManager.UserWordAdd.REFUSED_UNREADABLE_LIST) {
            val failed = context.getString(R.string.dict_error_add_word, word)
            suggestionBar?.showTemporaryMessage(failed, UndoableBarMessage.MESSAGE_DURATION_MS, clearAfter = true)
            return
        }
        val message = context.getString(messageRes, word)
        if (outcome != DictionaryManager.UserWordAdd.ADDED) {
            suggestionBar?.showTemporaryMessage(message, UndoableBarMessage.MESSAGE_DURATION_MS, clearAfter = true)
            return
        }
        val language = activeLanguageCode()
        suggestionBar?.showUndoableMessage(message, context.getString(R.string.suggestion_tap_again_to_undo)) {
            undoDictionaryAdd(word, language, list)
        }
    }

    /**
     * Second tap on an undoable "Added …" confirmation: take [word] back out of the personal
     * dictionary for [language] and refresh the predictors, which is everything the add changed
     * there — the tap predictor reloads its custom words, and the swipe engines key their
     * lexicon memo on the `custom_words_<lang>` content ([tribixbite.cleverkeys.swipe.LexiconContentVersion]),
     * so the next swipe no longer carries the user frequency. No text is touched: a word the
     * add path committed ("+word", autocorrect undo) stays in the field.
     *
     * Skipped when the active dictionary language changed since the add: the store is per
     * language, and removing [word] from another language's list could delete the user's own
     * entry there.
     */
    private fun undoDictionaryAdd(word: String, language: String, list: String? = null) {
        val dictionary = predictionCoordinator.getDictionaryManager() ?: return
        if (activeLanguageCode() != language) {
            Log.w(TAG, "Dictionary-add undo skipped: language changed since the add")
            return
        }
        vlog { "DICTIONARY UNDO: removing the word just added" }
        // The list the add wrote to, even when Auto-Detect has switched back since.
        if (list != null) dictionary.removeUserWord(word, list) else dictionary.removeUserWord(word)
        predictionCoordinator.refreshCustomWords()
        suggestionBar?.showTemporaryMessage(
            context.getString(R.string.suggestion_removed_from_dictionary, word), 1500L, clearAfter = true
        )
    }

    // ---------------------------------------------------------- swipe corrections (audit 2026-09-26)

    /**
     * May swipe corrections be observed and recorded right now? The master learning gate
     * ([LearningGate.canLearnSwipeCorrections]), a field that allows learning ([fieldAllowsLearning]:
     * not incognito, M5, nor a terminal or blind remote field), and never a password field (tracked mode or the live editor, as W8 does elsewhere).
     */
    private fun swipeCorrectionsAllowed(editorInfo: EditorInfo?): Boolean =
        LearningGate.canLearnSwipeCorrections(config.on_device_learning_enabled) &&
            fieldAllowsLearning &&
            !isPasswordMode &&
            !SuggestionBar.isPasswordField(editorInfo)

    /**
     * The tracker when [swipeCorrectionsAllowed], else null — and the tracker's state is dropped,
     * so nothing observed while a gate was closed can resolve later.
     */
    private fun swipeCorrectionsOrClear(editorInfo: EditorInfo?): SwipeCorrectionTracker? {
        if (swipeCorrectionsAllowed(editorInfo)) return swipeCorrections()
        swipeCorrectionTracker?.clear()
        return null
    }

    /** Text before the cursor, or null when the editor cannot be read. */
    private fun editorTextBeforeCursor(ic: InputConnection?, chars: Int): String? = try {
        ic?.getTextBeforeCursor(chars, 0)?.toString()
    } catch (e: Exception) {
        null
    }

    /** The window [SwipeCorrectionTracker] needs to judge whether [word] sits where an undo left off. */
    private fun editorBeforeCursorFor(ic: InputConnection?, word: String): String? =
        editorTextBeforeCursor(
            ic, SwipeCorrectionTracker.ANCHOR_WINDOW + word.length + SwipeCorrectionTracker.RESOLUTION_SLACK
        )

    /** A swipe auto-inserted [word] (after the commit; the bar shows its alternates). */
    private fun noteSwipeAutoInsert(
        word: String,
        slate: List<String>,
        traceId: String?,
        ic: InputConnection?,
        editorInfo: EditorInfo?
    ) {
        val tracker = swipeCorrectionsOrClear(editorInfo) ?: return
        val settled = tracker.onSwipeAutoInserted(
            SwipeCorrectionTracker.SwipeRecord(word, slate.toList(), traceId),
            editorBeforeCursorFor(ic, word)
        )
        // A re-swipe the user kept is recorded now. Its offer, if due, is NOT shown here: the bar
        // holds this swipe's alternates, which the user may still need to correct it. It is
        // deferred to the bar's next idle moment ([takeDeferredSwipeOffer]).
        recordSwipeCorrection(settled, editorInfo)?.let { deferSwipeOffer(it) }
    }

    /**
     * A swipe auto-insert was removed by backspace (#110 undo) or delete-last-word. [ic] is the
     * editor after the deletion: its text before the cursor is where the replacement must appear.
     */
    private fun noteSwipeUndone(word: String, ic: InputConnection?) {
        val tracker = swipeCorrectionsOrClear(null) ?: return
        tracker.onSwipeUndone(word, editorTextBeforeCursor(ic, SwipeCorrectionTracker.ANCHOR_WINDOW))
    }

    /**
     * A TYPED word was committed ([word] as completed; [ic] already shows its separator).
     * @return the offer word when this commit recorded the offer-triggering correction
     */
    private fun noteTypedWordCommitted(word: String, ic: InputConnection?, editorInfo: EditorInfo?): String? {
        val tracker = swipeCorrectionsOrClear(editorInfo) ?: return null
        return recordSwipeCorrection(tracker.onWordCommitted(word, editorBeforeCursorFor(ic, word)), editorInfo)
    }

    /**
     * A sentence boundary, Enter, leaving the field, or a commit that is not what the user typed
     * (autocorrect): an unanswered undo is dropped, a kept re-swipe settles.
     * @return the offer word when the settled re-swipe recorded the offer-triggering correction
     */
    private fun noteSwipeCorrectionBoundary(editorInfo: EditorInfo?): String? {
        val tracker = swipeCorrectionsOrClear(editorInfo) ?: return null
        return recordSwipeCorrection(tracker.settleOrClear(), editorInfo)
    }

    /**
     * Apply [SwipeCorrectionPolicy] to a reported correction and record what survives:
     * c(Y) and c(X → Y) in the per-language store (Feature A) and the relabel of each rejected
     * swipe's ML row (Feature B — only rows that exist, i.e. were stored under the swipe-data
     * consent; the store ignores unknown trace ids).
     *
     * @return the chosen word when [SwipeCorrectionPolicy.shouldOffer] says to offer it now
     */
    private fun recordSwipeCorrection(correction: SwipeCorrectionTracker.Correction?, editorInfo: EditorInfo?): String? {
        if (correction == null || !swipeCorrectionsAllowed(editorInfo)) return null
        val predictor = predictionCoordinator.getWordPredictor() ?: return null
        // A contraction display form (`she'd`) is a real word although every dictionary stores
        // it only apostrophe-free (`shed`) — the joiner case of SwipeCorrectionPolicy rule 3.
        // D5 (2026-11-29): the chosen word must be a word of the combined dictionary (or a shipped
        // contraction display form). A correction toward any other word is not learned; its typed
        // word gets the add-to-dictionary prompt instead (learned use alone used to qualify it,
        // and the "Prefer" offer then added it after repeated corrections).
        val rejected = SwipeCorrectionPolicy.plausibleRejections(correction) { w ->
            !predictor.isWordDisabled(w) &&
                (predictor.isInCombinedDictionary(w) || contractionManager.isKnownContraction(w))
        }
        if (rejected.isEmpty()) {
            vlog { "SWIPE CORRECTION: dropped as implausible (${correction.rejected.size} rejected)" }
            return null
        }
        val chosen = correction.chosen.lowercase(java.util.Locale.ROOT)
        val store = correctionStore() ?: return null
        val language = activeLanguageCode()
        val count = try {
            store.recordCorrection(language, chosen, rejected.map { it.word })
        } catch (e: Exception) {
            Log.w(TAG, "Swipe-correction store write failed", e)
            return null
        }
        vlog { "SWIPE CORRECTION: recorded (${rejected.size} rejected → chosen), c=$count" }

        // Feature B: the rows were labelled with the auto-inserted word; the user meant `chosen`.
        predictionCoordinator.getMlDataStore()?.let { mlStore ->
            for (swipe in rejected) swipe.traceId?.let { mlStore.relabelSwipe(it, chosen) }
        }

        val level = swipeOfferLevel(chosen)
        return chosen.takeIf {
            SwipeCorrectionPolicy.shouldOffer(count, level, store.isDeclined(language, chosen))
        }
    }

    /**
     * What accepting "Prefer “[word]” when swiping?" would do now ([SwipeCorrectionPolicy.offerLevel]):
     * [SwipePriority.NORMAL] = add [word] to the personal dictionary, [SwipePriority.HIGH] =
     * raise the user's existing entry, null = nothing to offer. Null too when [word] is not a
     * user word but its joiner-free surface is ([SwipeCorrectionPolicy.joinerSurface]): with
     * both readings claimed the swipe display keeps the traced literal, so accepting would
     * change nothing the user could see.
     */
    private fun swipeOfferLevel(word: String): SwipePriority? {
        val dictionary = predictionCoordinator.getDictionaryManager() ?: return null
        val current = dictionary.getSwipePriority(word)
        if (current == null) {
            val surface = SwipeCorrectionPolicy.joinerSurface(word)
            if (surface != null && dictionary.isUserWordIgnoringCase(surface)) return null
        }
        return SwipeCorrectionPolicy.offerLevel(current)
    }

    /**
     * Show "Prefer “[word]” when swiping?" + "Don't ask" in the bar — the same prompt surface as
     * the add-to-dictionary prompt, with the same [specialPromptActive] protection so an in-flight
     * prediction or next-word pass cannot overwrite it. It stays until the user taps it, types, or
     * swipes.
     */
    private fun showSwipePreferenceOffer(word: String, ic: InputConnection?) {
        predictionTasks.cancelCurrent()
        specialPromptActive = true
        nextWordSuggestionsActive = false
        swipePreferenceOffer = word
        anchorBarPrompt(ic)
        vlog { "SWIPE CORRECTION: offering to prefer the corrected word" }
        suggestionBar?.setSuggestionsWithScores(
            listOf(Suggestion.PreferSwipeWord(word).wire, Suggestion.DeclineSwipePreference(word).wire),
            listOf(0, 0)
        )
    }

    /**
     * Hold [word]'s offer for the bar's next idle moment ([takeDeferredSwipeOffer]) — earned at a
     * point where the bar is gone or busy: a re-swipe settled by the next swipe (the bar holds
     * that swipe's alternates), Enter / the IME action, leaving the field, an autocorrected
     * commit. Scoped to the active language; the newest earned offer wins.
     */
    private fun deferSwipeOffer(word: String) {
        deferredSwipeOffer = DeferredSwipeOffer(word, activeLanguageCode())
        vlog { "SWIPE CORRECTION: offer deferred to the next idle bar" }
    }

    /**
     * The deferred offer, if one is waiting and still due — consumed. Shown where offers already
     * appear (a typed word completed by space / sentence end, a bar tap) and at the cursor park
     * (the idle bar after Enter or in a newly focused field), in any field and session of the
     * SAME language while the learning gates pass.
     *
     * Re-validated against the store at show time, because much can happen in between: the word
     * may have been added to the dictionary or declined, "forget learned data" may have erased
     * the counts (count below the threshold ⇒ dropped). Kept, not consumed, while the language
     * differs or a gate is closed (an incognito/password field is not the user saying no).
     */
    private fun takeDeferredSwipeOffer(editorInfo: EditorInfo?): String? {
        val pending = deferredSwipeOffer ?: return null
        // A bar message (e.g. "Added … to dictionary") swallows bar writes; the offer would be
        // consumed without being seen. Wait for the next idle moment instead.
        if (suggestionBar?.isShowingMessage() == true) return null
        if (!swipeCorrectionsAllowed(editorInfo)) return null
        if (pending.language != activeLanguageCode()) return null
        deferredSwipeOffer = null
        val store = correctionStore() ?: return null
        val level = swipeOfferLevel(pending.word)
        val due = try {
            SwipeCorrectionPolicy.shouldOffer(
                store.correctionCount(pending.language, pending.word),
                level,
                store.isDeclined(pending.language, pending.word)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Swipe-correction store read failed", e)
            false
        }
        return pending.word.takeIf { due }
    }

    /** An offer waiting for the bar ([deferredSwipeOffer]): the word and the language it was earned in. */
    private data class DeferredSwipeOffer(val word: String, val language: String)

    /**
     * The user accepted "Prefer “[word]” when swiping?": add [word] to the personal dictionary
     * through the same API the add-to-dictionary prompt and the Dictionary Manager use. A new
     * entry gets [UserWordFrequency.DEFAULT] (255); the CTC lexicon memo keys on the
     * `custom_words_<lang>` content ([tribixbite.cleverkeys.swipe.LexiconContentVersion]), so
     * the next swipe decodes against a lexicon where the word carries the calibrated user
     * frequency (the scale ceiling — ahead of `got`/`for` for the reported `git`), and
     * [SwipeRewarmScheduler] rebuilds it in the background first. The word's correction counts
     * are then dropped: the dictionary entry is the durable record.
     *
     * Accepting is an explicit act on a prompt that only appears while the learning gates pass,
     * so it is not re-gated here (same as the add-to-dictionary prompt).
     */
    private fun handlePreferSwipeWord(word: String, ic: InputConnection?, editorInfo: EditorInfo?) {
        swipePreferenceOffer = null
        specialPromptActive = false
        if (word.isBlank()) return
        // Already the user's word at NORMAL and still corrected toward: the offer raises it to
        // HIGH (user swipe priority, 2026-10-08) instead of adding it again.
        if (swipeOfferLevel(word) == SwipePriority.HIGH) {
            raiseSwipePriority(word)
            return
        }
        vlog { "SWIPE PREFER: adding '$word' to the personal dictionary" }
        val stored = userWordStorageForm(word, ic, editorInfo)
        val outcome = predictionCoordinator.getDictionaryManager()?.addUserWordOutcome(stored)
            ?: DictionaryManager.UserWordAdd.NOT_NEW
        predictionCoordinator.refreshCustomWords()
        try {
            correctionStore()?.forgetWord(activeLanguageCode(), word)
        } catch (e: Exception) {
            Log.w(TAG, "Swipe-correction store update failed", e)
        }
        // Undo = the add never happened: the word leaves the dictionary, and its correction state
        // stays as accept left it — counts at 0 (forgotten above) and NOT declined. So it can be
        // offered again, but only after a fresh [SwipeCorrectionPolicy.OFFER_MIN_CORRECTIONS]
        // corrections: an undo says "not now", and re-offering on the very next slip would nag.
        confirmDictionaryAdd(stored, outcome, R.string.suggestion_prefer_when_swiping_added)
    }

    /**
     * The accepted offer for a personal-dictionary word at NORMAL: raise it to
     * [SwipePriority.HIGH]. The swipe engines key their lexicon memo on the
     * `swipe_priority_<lang>` content ([tribixbite.cleverkeys.swipe.LexiconContentVersion]), so
     * the next swipe decodes with the bonus, and [SwipeRewarmScheduler] rebuilds in the
     * background first. Correction counts are dropped as on an add, so a further step would
     * need fresh corrections — and there is none: the bar never offers HIGHEST.
     *
     * Undo (tap the confirmation again) puts the word back to NORMAL; the word itself stays.
     */
    private fun raiseSwipePriority(word: String) {
        val dictionary = predictionCoordinator.getDictionaryManager() ?: return
        val language = activeLanguageCode()
        vlog { "SWIPE PREFER: raising '$word' to HIGH swipe priority" }
        if (!dictionary.setSwipePriority(word, SwipePriority.HIGH)) return
        try {
            correctionStore()?.forgetWord(language, word)
        } catch (e: Exception) {
            Log.w(TAG, "Swipe-correction store update failed", e)
        }
        val message = context.getString(R.string.suggestion_prefer_when_swiping_raised, word)
        suggestionBar?.showUndoableMessage(message, context.getString(R.string.suggestion_tap_again_to_undo)) {
            // Language-scoped like the add undo: never touch another language's entry.
            if (activeLanguageCode() == language) dictionary.setSwipePriority(word, SwipePriority.NORMAL)
        }
    }

    /** The user declined the offer for [word]: remember it so it is never offered again. */
    private fun handleDeclineSwipePreference(word: String) {
        swipePreferenceOffer = null
        specialPromptActive = false
        try {
            correctionStore()?.decline(activeLanguageCode(), word)
        } catch (e: Exception) {
            Log.w(TAG, "Swipe-correction store update failed", e)
        }
        suggestionBar?.clearSuggestions()
    }

    /** The active dictionary language — the scope of the personal dictionary and the correction store. */
    private fun activeLanguageCode(): String =
        predictionCoordinator.getDictionaryManager()?.getCurrentLanguage() ?: "en"

    /**
     * The correction store, resolved on first use. Null when it cannot be opened (e.g. the
     * credential-encrypted preferences before the first unlock) — the offer then simply does
     * not run; typing is never affected.
     */
    private fun correctionStore(): SwipeCorrectionStore? = swipeCorrectionStore ?: try {
        SwipeCorrectionStore.getInstance(context).also { swipeCorrectionStore = it }
    } catch (e: Exception) {
        Log.w(TAG, "Swipe-correction store unavailable", e)
        null
    }

    /** The correction tracker, created on first use. */
    private fun swipeCorrections(): SwipeCorrectionTracker =
        swipeCorrectionTracker ?: SwipeCorrectionTracker().also { swipeCorrectionTracker = it }

    /**
     * #42: Handle exact typed word tap: commit the word, add to dictionary, and insert trailing space.
     * Unlike handleAddToDictionary, this is used during typing (not after word completion).
     *
     * @param exactWord The exact word user typed that they want to add
     * @param ic InputConnection for text manipulation
     * @param editorInfo Editor info for app detection
     */
    private fun handleExactWordAdd(exactWord: String, ic: InputConnection?, editorInfo: EditorInfo?) {
        if (exactWord.isEmpty()) {
            Log.w(TAG, "EXACT ADD: Empty word, ignoring")
            return
        }

        vlog { "EXACT ADD: Committing and adding '$exactWord' to dictionary" }

        // Ordinary editors: delete the typed partial and commit the exact word in its place.
        // Terminal-style editors: the tracked letters ARE the exact word and are already on the
        // line as far as the IME can know, and it cannot verify that they still are (Termux's
        // toolbar keys and CTRL act unseen — Saga 2026-10-15: `+foocbar` sent seven Backspaces
        // at a line showing `bar`). Delete nothing there; only the trailing space is committed
        // ([TerminalSuggestionPolicy]). The space follows the setting, as after every other
        // suggestion tap (audit L-9).
        val currentWord = contextTracker.getCurrentWord()
        val suffix = contextTracker.getCurrentWordSuffix()
        val trailingSpace = if (config.auto_space_after_suggestion) " " else ""
        if (isTerminalEditor(editorInfo)) {
            if (trailingSpace.isNotEmpty()) ic?.commitText(trailingSpace, 1)
        } else {
            // With the caret inside the word, the letters after it are part of what is replaced.
            if (currentWord.isNotEmpty() || suffix.isNotEmpty()) {
                ic?.deleteSurroundingText(currentWord.length, suffix.length)
            }
            ic?.commitText(exactWord + trailingSpace, 1)
        }

        // Add to user dictionary (the field keeps the letters as typed; only the stored form drops
        // a capital auto-capitalisation put there)
        val add = addWordFromBar(exactWord, ic, editorInfo)

        // Update context with the committed word (it replaces the typed partial, so the
        // partial must not be flushed again later — W5/W7)
        pendingTypedWord = null
        pendingJoinerStem = null
        updateContext(exactWord, ic)

        // Reset state
        contextTracker.clearCurrentWord()
        contextTracker.clearCurrentWordSuffix()
        predictionCoordinator.getWordPredictor()?.reset()
        suggestionBar?.clearSuggestions()

        // Tappable confirmation; its undo takes the word out of the dictionary, not the field.
        confirmDictionaryAdd(add.stored, add.outcome, R.string.suggestion_added_to_dictionary, add.list)
    }

    /**
     * Is the text the bar-tap autocorrect undo deletes (the corrected word and its separator) what
     * stands before the caret, with nothing selected? The undo used to delete that many characters
     * unseen: `One hello the `, `hello` selected, a tap on `teh` also took `One ` (both Pixels,
     * 2026-12-26). Terminals and blind fields, and a read that fails, prove nothing: true, as before.
     * So does "" from an editor that has no extracted text either; one that has some is at its start.
     */
    private fun correctionStandsBeforeCaret(ic: InputConnection?, editorInfo: EditorInfo?): Boolean {
        val corrected = contextTracker.getLastAutoInsertedWord()
        if (ic == null || corrected.isNullOrEmpty() || isTerminalEditor(editorInfo)) return true
        if (!runCatching { ic.getSelectedText(0) }.getOrNull().isNullOrEmpty()) return false
        val before = editorTextBeforeCursor(ic, corrected.length + 1) ?: return true
        if (before.isEmpty()) return !editorShowsItsText(ic)
        return before.length == corrected.length + 1 && before.startsWith(corrected, ignoreCase = true) &&
            !before.last().isLetterOrDigit()
    }

    /**
     * Whether [ic] shows its text at all, so that an empty read before the caret means "no text there":
     * text after the caret proves it; an editor may have that but no extracted text (API 31+ paths).
     */
    private fun editorShowsItsText(ic: InputConnection): Boolean = runCatching {
        !ic.getTextAfterCursor(1, 0).isNullOrEmpty()
    }.getOrDefault(false) || runCatching {
        ic.getExtractedText(EditorSelectionReader.newExtractedTextRequest().apply { hintMaxChars = 1 }, 0)?.text
    }.getOrNull() != null

    /**
     * Forgets the autocorrect undo pair (`teh | the`) once the correction no longer stands before
     * the caret, or text is selected; the bar kept it at every caret without a word before it.
     * Returns whether it was dropped: the caller then fills or clears the bar, which still shows it.
     */
    internal fun dropUndoPairTheCaretLeft(ic: InputConnection?, editorInfo: EditorInfo?): Boolean {
        if (contextTracker.getLastCommitSource() != PredictionSource.AUTOCORRECT ||
            contextTracker.getLastAutocorrectOriginalWord() == null ||
            correctionStandsBeforeCaret(ic, editorInfo)
        ) return false
        endPromptForCaretMove()
        return true
    }

    /**
     * Handle autocorrect undo: replace the autocorrected word with the original, then OFFER the
     * "Add “x” to dictionary?" prompt for it (learning-toggle audit G2, maintainer decision
     * 2026-11-29). The undo never adds by itself: the tap asked to restore a word, not to keep it
     * forever, every app and every backup included. Tapping the prompt is the add
     * ([handleAddToDictionary], with its stored-casing, secondary-list and undo rules). The
     * prompt follows the typed-word prompt's field rules: never in a password, terminal or blind
     * remote field; shown in an incognito field like that prompt, since the add stays an explicit
     * tap.
     *
     * @param tappedWord The word the user tapped (original word before autocorrect)
     * @param originalWord The original word that was autocorrected (for logging)
     * @param ic InputConnection for text manipulation
     * @param editorInfo Editor info for app detection
     */
    private fun handleAutocorrectUndo(
        tappedWord: String,
        originalWord: String,
        ic: InputConnection?,
        editorInfo: EditorInfo?
    ) {
        val correctedWord = contextTracker.getLastAutoInsertedWord()
        if (correctedWord.isNullOrEmpty()) {
            Log.w(TAG, "AUTOCORRECT UNDO: No corrected word tracked, falling back to normal selection")
            return
        }

        vlog { "AUTOCORRECT UNDO: Replacing '$correctedWord' with '$tappedWord'" }

        ic?.let { inputConnection ->
            // Detect Termux
            val inTermuxApp = isTerminalEditor(editorInfo)

            // Delete the autocorrected word + trailing space
            val deleteCount = correctedWord.length + 1 // Word + space

            if (inTermuxApp) {
                // Termux: Use backspace key events
                repeat(deleteCount) {
                    keyeventhandler.send_key_down_up(android.view.KeyEvent.KEYCODE_DEL, 0)
                }
            } else {
                inputConnection.deleteSurroundingText(deleteCount, 0)
            }

            // Insert the original word with trailing space
            inputConnection.commitText("$tappedWord ", 1)

            // Learning rollback (2026-08-06): the REJECTED correction was already
            // fed through the learn funnel when it was committed. Remove it from
            // the rolling window (so the replacement commit below can't learn a
            // bogus "rejected → original" pair) and decrement the n-grams its
            // commit recorded — the final committed word is the ORIGINAL, and
            // the learned stores must reflect that.
            rollbackRejectedWord(correctedWord)

            // Update context with the original word
            updateContext(tappedWord, inputConnection)

            // Clear autocorrect tracking
            contextTracker.clearAutocorrectTracking()
            contextTracker.clearLastAutoInsertedWord()
            contextTracker.setLastCommitSource(PredictionSource.CANDIDATE_SELECTION)

            // Offer the add instead of making it (G2).
            offerAddAfterAutocorrectUndo(tappedWord, editorInfo, inputConnection)
        }
    }

    /**
     * THE bar offer after an autocorrect undo, on every undo route (the bar tap of the original
     * word, [handleAutocorrectUndo]; Backspace's #110 undo, [onAutocorrectUndone]): "Add “[word]”
     * to dictionary?", never the add itself (learning-toggle audit G2; maintainer, Saga r33
     * 2026-11-29: "the add X to dictionary prompt in the bar for all cases"). The prompt's tap goes
     * through SelectionRoute.AddToDictionary → [handleAddToDictionary], which stores the word in
     * the list Auto-Detect's fresh verdict names (else the primary's) and confirms with undo.
     *
     * Field rules are the typed-word prompt's: never in a password, terminal or blind remote field
     * ([isTerminalEditor] covers both); shown in an incognito field, since the add stays an
     * explicit tap. Like that prompt, [word] is recorded as the last autocorrect original with the
     * commit source left as the caller set it (not AUTOCORRECT, so neither undo can fire again):
     * InputCoordinator's parked-caret sync keeps a bar that has one, and a sync that reads [word]
     * at the caret keeps the prompt ([syncedWordIsThePromptsWord]).
     */
    private fun offerAddAfterAutocorrectUndo(word: String, editorInfo: EditorInfo?, ic: InputConnection?) {
        // (D3: nor in a URI or e-mail address field, [fieldOffersDictionaryAdds].)
        val passwordField = isPasswordMode || SuggestionBar.isPasswordField(editorInfo)
        if (isTerminalEditor(editorInfo) || passwordField || !fieldOffersDictionaryAdds(editorInfo)) {
            specialPromptActive = false
            suggestionBar?.clearSuggestions()
            return
        }
        predictionTasks.cancelCurrent()
        specialPromptActive = true
        nextWordSuggestionsActive = false
        contextTracker.setLastAutocorrectOriginalWord(word)
        anchorBarPrompt(ic)
        suggestionBar?.setSuggestionsWithScores(
            listOf(Suggestion.AddToDictionary(word).wire),
            listOf(0)
        )
        vlog { "AUTOCORRECT UNDO: offering to add '$word' to the dictionary" }
    }

    /**
     * Update context with a completed word.
     *
     * NOTE: This is a legacy helper method. New code should use
     * _contextTracker.commitWord() directly with appropriate PredictionSource.
     *
     * @param word Completed word to add to context
     */
    fun updateContext(word: String?, ic: InputConnection? = null) {
        if (word.isNullOrEmpty()) return
        // One read around the caret serves the reconcile below and the placement after the learn
        // (audit A cost, 2026-11-26): the word is already in the editor, so both see the same text.
        val read = ic?.let { readAroundCaret(it, word) }
        // W2 follow-up: the previous learned word may have been deleted in the editor since, or
        // this word may be going in somewhere else (the cursor moved back to an earlier word).
        val prior = learnedPlacement
        val outcome = reconcileLearnWithEditor(word, ic, read)

        // Use the current source from tracker, or UNKNOWN if not set
        val source = contextTracker.getLastCommitSource() ?: PredictionSource.UNKNOWN

        // Commit word to context tracker (not auto-inserted since this is manual update)
        contextTracker.commitWord(word, source, false)

        // Add word to WordPredictor for language detection + the gated learn
        // funnel. The per-field write gate rides along so nothing typed in an
        // IME_FLAG_NO_PERSONALIZED_LEARNING field (M5), a terminal or a blind remote
        // field (2026-11-28) is learned, nor enters the learn window.
        predictionCoordinator.getWordPredictor()
            ?.addWordToContext(word, fieldAllowsLearning)
        lastLearningCommit = predictionCoordinator.getWordPredictor()?.latestLearningCommit()
        val placed = read?.let { placementOf(word, lastLearningCommit, it) }
        // The word before this one, while the learn window still ends with it: a removed prior
        // was replaced by this word, so ITS predecessor stays; a closed window keeps nothing.
        previousPlacement = when {
            placed == null -> null
            outcome == Reconciled.REMOVED -> previousPlacement
            outcome == Reconciled.KEPT -> prior
            else -> null
        }
        learnedPlacement = placed

        // ARC-006: the UnigramLanguageDetector feed that used to live here was deleted
        // 2026-08-28. It had been write-only since OptimizedVocabulary was removed — every
        // commit paid a lazy 5k-word-per-language asset load and a sliding-window update
        // whose scores nothing read. Re-adding it requires a real CONSUMER first (plus the
        // pure test ADR-011 §E promised), not just the feed.
    }

    /**
     * `CleverKeysService.onUpdateSelection`, for every unowned selection update, before the
     * cursor bookkeeping. A collapsed caret whose start OR end moved back may follow an edit that
     * removed text before it (audit A2, 2026-11-26): Backspace ((8,8)→(7,7)), but also deleting
     * a selection, which collapses it to its start ((4,7)→(4,4)), cut, and typing over a
     * selection ((4,7)→(5,5)). Only `newSelStart < oldSelStart` used to count.
     *
     * TODO(audit A6): a forward Delete keeps the caret where it is, so no shrinking update comes;
     * its rollback waits for the next commit's proof (which a partial forward delete of the word
     * does not meet).
     */
    fun onUnownedSelectionUpdate(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, ic: InputConnection?) {
        noteCaretMoveForEchoSkip(oldSelStart, oldSelEnd, newSelStart, newSelEnd)
        val imeDeletion = imeDeletionPending
        imeDeletionPending = false
        if (newSelStart != newSelEnd) return
        dropSwipeTrackingTheCaretLeft(ic)
        if (newSelStart >= oldSelStart && newSelEnd >= oldSelEnd) {
            // Not a deletion: the field as it stands before the next one.
            if (ic != null) noteFieldBeforeDeletion(ic)
            return
        }
        reconcileLearnAfterDeletion(ic, imeDeletion)
        // Every caret move back, not only the keyboard's own deletions (Saga r25: another
        // keyboard's Backspace, adb `input keyevent 67`, reaches us only as this update).
        if (ic != null) closeWindowWhoseLastWordIsGone(ic, dropBarContext = imeDeletion)
    }

    /**
     * Pixel r24 (2026-11-27): `blue car seat `, Backspace until the field was empty, `now `
     * learned `blue → now`. Only the newest word and the one watched before it are taken back;
     * an older word stayed in the learn window and paired with the next commit. After a deletion
     * by the keyboard, the window's last word must still stand before the caret (past its
     * separators, or before a word being typed after it); otherwise the window is closed, as at
     * a sentence boundary, and the bar's context drops the words the editor no longer shows.
     * The older word's +1 is not taken back (no receipt reaches it). Runs on every caret move
     * back (Saga r25: a hardware keyboard's Backspace is only a selection update to us), with one
     * bounded read and only while the window holds a word; a caret moved back into earlier text
     * closes it too, which loses at most the pair with the next word (the safe side). Typing and
     * the keyboard's own commits move the caret forward and never come here. The bar's context
     * is trimmed only after the keyboard's own deletions ([dropBarContext]): after a caret move
     * the cursor sync re-reads it.
     */
    private fun closeWindowWhoseLastWordIsGone(ic: InputConnection, dropBarContext: Boolean) {
        val predictor = predictionCoordinator.getWordPredictor() ?: return
        val last = predictor.learnWindowLastWord()
        if (last == null && !dropBarContext) return
        val before = editorTextBeforeCursor(ic, SwipeCorrectionTracker.ANCHOR_WINDOW) ?: return
        if (last != null && !wordStandsAtEnd(before, last)) {
            vlog { "LEARN WINDOW CLOSED: the window's last word is no longer before the caret" }
            predictor.onSentenceBoundary()
            lastLearningCommit = null
        }
        if (!dropBarContext) return
        var context = contextTracker.getContextWords()
        while (context.isNotEmpty() && !wordStandsAtEnd(before, context.last())) {
            if (!contextTracker.rollbackLastWord(context.last())) break
            context = contextTracker.getContextWords()
        }
    }

    /**
     * [word] ends [before] (past its trailing separators), or ends it before a run of word
     * characters typed after a separator (a word being typed or shortened after it). The run may
     * hold apostrophes: what is left of a possessive deleted letter by letter (`fix cat'` after
     * `cat's`) is still the word being shortened (test-gap audit 2026-11-28, item 2: the window
     * closed there and the next word lost its pair with `fix`).
     */
    private fun wordStandsAtEnd(before: String, word: String): Boolean {
        fun endsWithWord(text: String) =
            textBeforeTrailingWord(text, word)?.let { endsAtWordBoundary(it, word) } == true
        if (endsWithWord(before)) return true
        var i = before.length
        while (i > 0 && (WordChars.isWordCharAt(before, i - 1) || before[i - 1] in WORD_APOSTROPHES)) i--
        if (i == before.length || i == 0) return false
        return endsWithWord(before.substring(0, i))
    }

    /**
     * Note10+ r21 case 7 (2026-11-26): swipe `fix got something`, put the caret at the start of
     * `got`, tap a bar entry → `fix someone something`. With the caret at a word start the synced
     * prefix is empty, and InputCoordinator keeps the bar while the last commit is a swipe, so the
     * LAST swipe's alternates stayed; the tap's REPLACE was refused (the swipe no longer ends the
     * text before the caret) and the typed-word replace put `someone` over `got`. (A caret placed
     * inside `got` syncs a prefix and refreshes the bar, which is likely why the Saga, with a
     * different tap position, showed `got`'s own alternates.)
     *
     * Once the text before the caret no longer ends with the swiped word, the swipe's tracking
     * goes (its REPLACE target, its commit source) and so do its alternates in the bar; the
     * debounced cursor sync then treats the caret as any other. The word staying before the caret
     * with only its space deleted, or a `.` after it, keeps the #110 Backspace undo working.
     * An editor that reads back nothing (a terminal) is trusted, as at the tap.
     */
    private fun dropSwipeTrackingTheCaretLeft(ic: InputConnection?) {
        ic ?: return
        if (contextTracker.getLastCommitSource() != PredictionSource.SWIPE) return
        val word = contextTracker.getLastAutoInsertedWord()?.takeIf { it.isNotEmpty() } ?: return
        val before = editorTextBeforeCursor(ic, word.length + SwipeCorrectionTracker.RESOLUTION_SLACK)
        if (before.isNullOrEmpty() || textBeforeTrailingWord(before, word) != null) return
        contextTracker.clearLastAutoInsertedWord()
        contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)
        if (!specialPromptActive) suggestionBar?.clearSuggestions()
    }

    /** KeyEventHandler sent a deletion the editor applies next ([imeDeletionPending]). */
    override fun onImeDeletion() {
        imeDeletionPending = true
    }

    /**
     * Saga r20 F5 (2026-11-26): an EDIT removed or shortened the newest learned word — Backspace
     * letter by letter with "Backspace undoes swipe" off, the editor's own word delete (Ctrl+
     * Backspace), a deleted, cut or overtyped selection, a partial delete. Its learning is
     * reversed at once ([applyProvenRemoval]), instead of at the next commit: a user who deletes
     * the wrong word and then leaves the field kept `set → got` before. A word retyped there is
     * learned again at its commit.
     *
     * The proof: the text before the cursor is the word's anchor followed by a STRICT prefix of
     * the word (possibly empty), and the text after the cursor is what is left of the word and
     * its separator, followed by what followed them at the commit. So:
     *  - deleting only the trailing space leaves the whole word: nothing happens;
     *  - a cursor move deletes nothing (what is left equals what was there): nothing happens;
     *  - an empty anchor (the field's first word) proves nothing, unless the keyboard itself
     *    sent the deletion ([imeDeletion], audit A3): an app clearing its field after a send
     *    never takes a sent word's learning;
     *  - an editor that cannot be read decides nothing.
     * The first shrinking update outside the word's region stops further reads for it.
     */
    private fun reconcileLearnAfterDeletion(ic: InputConnection?, imeDeletion: Boolean) {
        ic ?: return
        val placed = learnedPlacement ?: return
        if (placed.editChecksOff || isPasswordMode) return
        // Not while the window may be another field's (Fable re-check #3): a blank anchor proves
        // nothing about which field the word was typed in.
        // Pixel / Saga r23 L2b: a field that, at the first deletion since the start, held nothing
        // but what is left of that word with the caret at its end proves it is the word's field.
        // A look-alike holding other text does not; one holding exactly that word is
        // indistinguishable and accepted (it only takes back this word's own learn).
        val firstWordByKeyboard = imeDeletion && placed.wholeField && placed.anchor.isBlank() &&
            (!windowNeedsProof || fieldShowedOnlyTheFirstWord == true)
        if (!placed.provable && !firstWordByKeyboard) return
        val recordedAfter = placed.after ?: return
        val word = placed.word
        val window = SwipeCorrectionTracker.ANCHOR_WINDOW + word.length + placed.trailing.length +
            SwipeCorrectionTracker.RESOLUTION_SLACK
        val before = editorTextBeforeCursor(ic, window) ?: return
        val kept = keptPrefixOfShortenedWord(placed.anchor, before, word)
        if (kept == null) {
            if (!inPlacementRegion(placed, before) && !inRemainsOfRemovedWord(placed, before)) placed.editChecksOff = true
            return
        }
        val afterNow = editorTextAfterCursor(ic, SwipeCorrectionTracker.ANCHOR_WINDOW) ?: return
        if (!afterShowsRemovedRest(placed, kept, afterNow, recordedAfter, ic)) return
        learnedPlacement = null
        applyProvenRemoval(placed)
        // The editor showed the removed word at its anchor: the window is this editor's.
        if (placed.provable) windowNeedsProof = false
        // The learn window ends with the previous word again: watch its place (Pixel r22, `fix `
        // + swipe `toy`, Backspace into `fix`, `lip`: `fix → filip`). The rest of the removed
        // word still stands after it until the next Backspaces take it. Its checks start again
        // (Fable #4): a caret move that left it while it was the newest word says nothing now.
        learnedPlacement = previousPlacement?.also { it.remains = kept; it.editChecksOff = false }
        previousPlacement = null
        vlog { "LEARN REMOVED: the newest learned word was deleted in the editor" }
        // What is left of the word is the word being typed now (Fable review 2026-11-26): the
        // debounced cursor sync may not have run yet, so `t` + space learned the fragment `t`,
        // and a space after `go` learned nothing. The tracker takes the editor's letters, and they
        // are pending like typed ones, so the commit learns the editor's word (`got` again, `go`).
        // Not when the following text glues onto it (then the sync decides what the word is).
        if (kept.isNotEmpty() && (afterNow.isEmpty() || !WordChars.isWordCharAt(afterNow, 0))) {
            contextTracker.clearCurrentWord()
            contextTracker.clearCurrentWordSuffix()
            contextTracker.appendToCurrentWord(kept)
            pendingTypedWord = kept
            pendingJoinerStem = null
        }
        // The word is gone, and with it what the bar and Backspace still offered for it: its swipe
        // alternates and REPLACE target, and an autocorrect undo of it.
        if (contextTracker.getLastAutoInsertedWord()?.equals(word, ignoreCase = true) == true) {
            contextTracker.clearLastAutoInsertedWord()
            contextTracker.clearAutocorrectTracking()
            contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)
            if (!specialPromptActive) suggestionBar?.clearSuggestions()
        }
    }

    /**
     * Reverse the learn of [placed], proven gone from the editor. Through its exact receipt when
     * the predictor still holds it. Otherwise (audits A4/A5, 2026-11-26): the receipt died at
     * sentence punctuation or a detected switch, so the one-slot commit record the #110
     * Backspace undo uses takes it back ([Predictor.rollbackCommittedWord], a no-op when that
     * record is another word's); and since a refused receipt can also mean a store changed (a
     * vocabulary cleanup, an import, a purge, a Settings delete), the learn window is closed so
     * that, whatever the stores allowed, no pair is learned with the removed word.
     */
    private fun applyProvenRemoval(placed: LearnedPlacement) {
        val predictor = predictionCoordinator.getWordPredictor() ?: return
        if (!predictor.rollbackLearningCommit(placed.commit, fieldAllowsLearning)) {
            // Taken from the live window (the word before an undone one, whose receipt the newer
            // commit replaced), the window is left as the editor's text before it and stays open,
            // so retyping it relearns its pair (Fable #5: `a fix toy`, delete to `a fi`, `x `).
            val fromWindow = predictor.learnWindowEndsWith(placed.word)
            // The one undo helper (RejectedWordRollbackTest pins that every undo path uses it).
            rollbackRejectedWord(placed.word)
            if (!fromWindow) predictor.onSentenceBoundary()
        }
        lastLearningCommit = null
        contextTracker.rollbackLastWord(placed.word)
    }

    /**
     * Updates [fieldShowedOnlyTheFirstWord] from the editor as it stands now, which the caller
     * knows is before the next deletion. Only while a proof is due for a blank-anchor placement.
     */
    private fun noteFieldBeforeDeletion(ic: InputConnection) {
        val placed = learnedPlacement
        if (!windowNeedsProof || placed == null || !placed.wholeField || placed.anchor.isNotBlank()) {
            fieldShowedOnlyTheFirstWord = null
            return
        }
        val full = placed.word + placed.trailing
        val before = editorTextBeforeCursor(ic, full.length + 1)
        fieldShowedOnlyTheFirstWord = before != null &&
            (before.equals(full, ignoreCase = true) || before.equals(placed.word, ignoreCase = true)) &&
            editorTextAfterCursor(ic, 1)?.isEmpty() == true && caretProvenAtFieldEnd(ic)
    }

    /**
     * Does [before] still end inside [placed]'s region: its anchor followed by a prefix of the
     * word and its separator (the caret is on the word, or just after a deleted space)? False once
     * the caret is elsewhere or the text before the anchor changed.
     */
    private fun inPlacementRegion(placed: LearnedPlacement, before: String): Boolean {
        val full = placed.word + placed.trailing
        val anchor = placed.anchor
        for (k in full.length downTo 0) {
            val need = anchor.length + k
            if (before.length < need || (placed.wholeField && before.length != need)) continue
            if (before.regionMatches(before.length - need, anchor, 0, anchor.length) &&
                before.regionMatches(before.length - k, full, 0, k, ignoreCase = true)
            ) return true
        }
        return false
    }

    /**
     * [placed] is watched again after the word learned behind it was removed, and [before] still
     * shows what is left of that word ([LearnedPlacement.remains], or a prefix of it) right after
     * [placed]'s whole word and separator: [placed] itself is untouched so far.
     */
    private fun inRemainsOfRemovedWord(placed: LearnedPlacement, before: String): Boolean {
        val remains = placed.remains
        val full = placed.word + placed.trailing
        val anchor = placed.anchor
        for (k in remains.length downTo 1) {
            val need = anchor.length + full.length + k
            if (before.length < need || (placed.wholeField && before.length != need)) continue
            if (before.regionMatches(before.length - k, remains, 0, k, ignoreCase = true) &&
                before.regionMatches(before.length - k - full.length, full, 0, full.length, ignoreCase = true) &&
                before.regionMatches(before.length - need, anchor, 0, anchor.length)
            ) return true
        }
        return false
    }

    /**
     * The text after the cursor at a removal: what is left of the word + separator ("" after a
     * Backspace from the end, `" "` after a deleted or overtyped selection, `t ` after deleting
     * the middle `o` of `got`), then [recordedAfter]. Something must be missing between [kept]
     * and that rest, or nothing was deleted (a caret move). An empty read counts only when the
     * editor also shows the caret at the end of its text ([caretProvenAtFieldEnd]).
     */
    private fun afterShowsRemovedRest(
        placed: LearnedPlacement, kept: String, afterNow: String, recordedAfter: String, ic: InputConnection
    ): Boolean {
        if (!afterNow.endsWith(recordedAfter)) return false
        val rest = afterNow.substring(0, afterNow.length - recordedAfter.length)
        val full = placed.word + placed.trailing
        if (kept.length + rest.length >= full.length) return false
        if (!full.regionMatches(full.length - rest.length, rest, 0, rest.length, ignoreCase = true)) return false
        return afterNow.isNotEmpty() || caretProvenAtFieldEnd(ic)
    }

    /**
     * Does [before] (text before the cursor) show [anchor] followed by a strict prefix of [word]?
     * A whole-field anchor (shorter than the window) must match from the field start; a window
     * anchor is matched as a suffix, and then refused when [before] could ALSO be the whole word
     * standing at an earlier copy of the same text (a run of one word, see [oldWordMayStillPrecede]).
     */
    private fun keptPrefixOfShortenedWord(anchor: String, before: String, word: String): String? {
        val wholeField = anchor.length < SwipeCorrectionTracker.ANCHOR_WINDOW
        for (kept in word.length - 1 downTo 0) {
            val prefix = word.substring(0, kept)
            val matches = if (wholeField) {
                before.length == anchor.length + kept && before.startsWith(anchor) &&
                    before.regionMatches(anchor.length, prefix, 0, kept, ignoreCase = true)
            } else {
                before.length >= anchor.length + kept &&
                    before.regionMatches(before.length - kept - anchor.length, anchor, 0, anchor.length) &&
                    before.regionMatches(before.length - kept, prefix, 0, kept, ignoreCase = true)
            }
            if (!matches) continue
            val editorPrefix = before.substring(before.length - kept)
            if (wholeField) return editorPrefix
            val stillStanding = textBeforeTrailingWord(before, word)
                ?.let { endsAtWordBoundary(it, word) && it.trimEnd().endsWith(anchor.trimEnd()) } == true
            return editorPrefix.takeIf { !stillStanding }
        }
        return null
    }

    /**
     * At a commit that replaces [placed] in its place: the text after the cursor is [placed]'s
     * recorded after-text, possibly behind what is left of its separator (a selected word typed
     * over keeps the space after it: `fix git| ` + the recorded ""). An empty read counts only
     * when the editor also shows the caret at the end of its text (Fable review 2026-11-26: an
     * editor answering "" after the cursor everywhere made a caret move look like a deletion).
     */
    private fun afterFitsReplacement(placed: LearnedPlacement, afterNow: String?, ic: InputConnection): Boolean {
        val recorded = placed.after ?: return false
        afterNow ?: return false
        if (!afterNow.endsWith(recorded)) return false
        val rest = afterNow.substring(0, afterNow.length - recorded.length)
        if (rest.length > placed.trailing.length || !placed.trailing.endsWith(rest)) return false
        return afterNow.isNotEmpty() || caretProvenAtFieldEnd(ic)
    }

    /**
     * Does the editor show a collapsed caret at the very end of its text, by a read other than
     * getTextAfterCursor? API 31+: `getSurroundingText` when the editor implements it (an absolute
     * offset; the platform default composes the same after-cursor read and reports -1). Otherwise
     * the extracted text. Any failure or inconsistency is "not proven".
     */
    @android.annotation.SuppressLint("NewApi") // guarded by EditorSelectionReader.platformSdk, which lint cannot see
    private fun caretProvenAtFieldEnd(ic: InputConnection): Boolean = try {
        val surrounding = if (EditorSelectionReader.platformSdk() >= android.os.Build.VERSION_CODES.S) {
            ic.getSurroundingText(0, 1, 0)?.takeIf { it.offset >= 0 }
        } else {
            null
        }
        if (surrounding != null) {
            surrounding.selectionStart == surrounding.selectionEnd && surrounding.selectionEnd == surrounding.text.length
        } else {
            val extracted = ic.getExtractedText(EditorSelectionReader.newExtractedTextRequest().apply { hintMaxChars = 0 }, 0)
            val text = extracted?.text
            extracted != null && text != null && extracted.selectionStart == extracted.selectionEnd &&
                extracted.selectionEnd == text.length
        }
    } catch (e: Exception) {
        false
    }

    /**
     * Does the newest swipe auto-insert still end the text before the cursor, exactly as it was
     * committed ([PredictionContextTracker.getLastAutoInsertedText], else the legacy `word + " "`)?
     * An editor that cannot be read (null, or "" as many app fields answer) gives no evidence
     * against it, so the tracking is trusted, as it was before this check existed — the rule
     * [editorEndsWithWholeToken] follows. The case is not compared: an editor may rewrite it (an
     * all-caps field shows `GOT ` for the committed `got `). Not with text selected: what a tap
     * writes would replace the selection too (pre-tag audit 2026-12-27, 3.1).
     */
    private fun swipeEndsTextBeforeCursor(ic: InputConnection): Boolean {
        if (!runCatching { ic.getSelectedText(0) }.getOrNull().isNullOrEmpty()) return false
        val word = contextTracker.getLastAutoInsertedWord() ?: return false
        val expected = contextTracker.getLastAutoInsertedText()?.takeIf { it.trim(' ') == word } ?: "$word "
        val before = editorTextBeforeCursor(ic, expected.length)
        if (before.isNullOrEmpty()) return true
        return before.equals(expected, ignoreCase = true)
    }

    /** Text after the cursor, or null when the editor cannot be read. */
    private fun editorTextAfterCursor(ic: InputConnection?, chars: Int): String? = try {
        ic?.getTextAfterCursor(chars, 0)?.toString()
    } catch (e: Exception) {
        null
    }

    /** The read [updateContext] shares between the reconcile and the placement of [word]. */
    /**
     * The read covers the anchor window, [word] and, when a learned word is watched, that word
     * too: [oldWordMayStillPrecede] needs the watched word's whole anchor in front of BOTH words.
     * One word's worth was too short for a run of one long word (Pixel r34, 2026-11-29: ten
     * `homeless ` counted seven uses, each extra one rolled back as "left the editor").
     */
    private fun readAroundCaret(ic: InputConnection, word: String): CaretRead = CaretRead(
        editorTextBeforeCursor(
            ic,
            SwipeCorrectionTracker.ANCHOR_WINDOW + word.length + SwipeCorrectionTracker.RESOLUTION_SLACK +
                (learnedPlacement?.word?.length?.plus(SwipeCorrectionTracker.RESOLUTION_SLACK) ?: 0),
        ),
        editorTextAfterCursor(ic, SwipeCorrectionTracker.ANCHOR_WINDOW),
    )

    /**
     * Where [word], just committed and learned as [commit], sits in the editor ([read], taken
     * after the commit); null when the editor cannot show it ends the text before the cursor.
     */
    private fun placementOf(word: String, commit: LearningCommit?, read: CaretRead): LearnedPlacement? {
        commit ?: return null
        val window = SwipeCorrectionTracker.ANCHOR_WINDOW + word.length + SwipeCorrectionTracker.RESOLUTION_SLACK
        val before = read.before ?: return null
        val rest = trimTrailingNonWordRun(before)
        if (!rest.endsWith(word, ignoreCase = true)) return null
        val anchor = rest.dropLast(word.length)
        // A full read is a window, not the field start: it must still hold a whole anchor window
        // to prove anything about the old word's place (the adjacency check needs only [word]).
        // An empty anchor proves nothing on its own either (Fable review 2026-11-26): the first
        // word of a field, and the app then clears the field without restarting input (a WebView
        // chat's send), puts the next word "where it was" while it was in fact sent.
        val provable = anchor.isNotBlank() && (before.length < window || anchor.length >= SwipeCorrectionTracker.ANCHOR_WINDOW)
        // The read reached the field start with a short anchor: compared exactly. A blank one
        // stays usable for the keyboard's own deletions (audit A3).
        val wholeField = before.length < window && anchor.length < SwipeCorrectionTracker.ANCHOR_WINDOW
        // The text AFTER the word is part of its place: a word typed in front of it (the cursor
        // moved between "fix " and "got") meets the same anchor, but "got" still follows it.
        return LearnedPlacement(
            commit, word, anchor.takeLast(SwipeCorrectionTracker.ANCHOR_WINDOW), wholeField, provable,
            before.substring(rest.length), read.after,
        )
    }

    /**
     * [editor] (text before the cursor) without its trailing [word] and whatever run of non-word
     * characters follows it (spaces, `", `, `), `, an emoji); null when [editor] does not end
     * with [word]. Fable review 2026-11-26: one punctuation character was all it skipped, so a
     * closing quote plus a comma, or an emoji, between two words read as "not next to each
     * other" and closed the learn window (clearing Auto-Detect's window with it).
     */
    private fun textBeforeTrailingWord(editor: String, word: String): String? {
        val rest = trimTrailingNonWordRun(editor)
        if (!rest.endsWith(word, ignoreCase = true)) return null
        return rest.dropLast(word.length)
    }

    /**
     * [text] without its trailing run of characters that are not part of a word, judged per code
     * point: a supplementary letter (its two UTF-16 halves are not letters on their own) ends the
     * run, an emoji does not; inside the BMP the word-character rule is [WordChars.isWordCharAt]
     * (an Indic mark on its letter, a joining half-space or ZWJ are word characters).
     */
    private fun trimTrailingNonWordRun(text: String): String {
        var end = text.length
        while (end > 0) {
            val codePoint = Character.codePointBefore(text, end)
            val width = Character.charCount(codePoint)
            val wordChar = if (width == 1) WordChars.isWordCharAt(text, end - 1) else Character.isLetterOrDigit(codePoint)
            if (wordChar) break
            end -= width
        }
        return text.substring(0, end)
    }

    /**
     * W2 follow-up (2026-11-26, maintainer question "are swipe corrections recorded as n-gram
     * pairs?"): [newWord] is about to be learned. Two editor facts decide what its learn may
     * pair it with:
     *
     * 1. It stands exactly where the newest learned word stood ([LearnedPlacement.anchor]
     *    followed by [newWord]): that word is gone, deleted letter by letter with "Backspace
     *    undoes swipe" off, removed by the editor's own word delete, or partly deleted and
     *    completed into another word. Its learn (prev→wrong, the trigram, the vocabulary +1) is
     *    reversed through its exact receipt, so the new word learns prev→new, never wrong→new.
     * 2. Otherwise, it does not follow the newest learned word at all (the cursor moved back to
     *    fix an earlier word): the learn window is closed first, as at a sentence boundary, so no
     *    pair is learned between two words that are not next to each other in the text.
     *
     * Never a false rollback: the receipt must still be the predictor's newest, untouched commit
     * (any later commit, boundary, language switch or store change expires it), the anchor is the
     * text before the old word and the text after the cursor must be what followed it, so the new
     * word can only sit there if the old one left. A word typed elsewhere, after the kept word,
     * in front of it, or after a deleted space alone fails one of them. An editor that cannot be
     * read decides nothing, and an empty anchor (the field's first word) proves nothing.
     */
    private fun reconcileLearnWithEditor(newWord: String, ic: InputConnection?, read: CaretRead?): Reconciled {
        // After another editor was bound, nothing unproven continues the window (#1).
        val proofRequired = windowNeedsProof
        windowNeedsProof = false
        val unproven = {
            if (proofRequired) closeLearnWindow("this editor does not show the window's last word", forget = true)
            else Reconciled.UNCHECKED
        }
        val placed = learnedPlacement ?: return unproven()
        learnedPlacement = null
        if (ic == null || read == null) return unproven()
        val editor = read.before ?: return unproven()
        predictionCoordinator.getWordPredictor() ?: return Reconciled.UNCHECKED
        // No identity check against [lastLearningCommit] (audit A1): an input restart or a
        // dictation write nulls it, and both checks below then never ran, while the learn window
        // kept the word. The receipt check in [applyProvenRemoval] is the predictor's.
        if (placed.provable && SwipeCorrectionTracker.editorContinuesAnchor(placed.anchor, editor, newWord) &&
            !oldWordMayStillPrecede(placed.anchor, editor, newWord, placed.word) &&
            afterFitsReplacement(placed, read.after, ic)
        ) {
            applyProvenRemoval(placed)
            vlog { "LEARN SUPERSEDED: the previous word left the editor before this commit" }
            return Reconciled.REMOVED
        }
        val beforeNew = textBeforeTrailingWord(editor, newWord) ?: return unproven()
        val beforeOld = textBeforeTrailingWord(beforeNew, placed.word)
        if (beforeOld?.let { endsAtWordBoundary(it, placed.word) } == true &&
            (!proofRequired || (placed.provable && anchorStandsBefore(placed, beforeOld)))
        ) {
            return Reconciled.KEPT
        }
        return closeLearnWindow("this word does not follow the previous one in the editor", forget = proofRequired)
    }

    /**
     * Close the learn window, as at a sentence boundary: the next word pairs with nothing. With
     * [forget] (a failed field proof: the window may be another field's) the commit records go
     * too, so no rollback here can reach that field's learning (Fable re-check #2).
     */
    private fun closeLearnWindow(why: String, forget: Boolean = false): Reconciled {
        vlog { "LEARN WINDOW CLOSED: $why" }
        val predictor = predictionCoordinator.getWordPredictor()
        if (forget) predictor?.forgetLearnWindow() else predictor?.onSentenceBoundary()
        lastLearningCommit = null
        return Reconciled.CLOSED
    }

    /**
     * [beforeOld], the editor's text before [placed]'s word, is its recorded anchor: the whole
     * field before it, or ends with its full window.
     */
    private fun anchorStandsBefore(placed: LearnedPlacement, beforeOld: String): Boolean =
        if (placed.wholeField) beforeOld == placed.anchor else beforeOld.endsWith(placed.anchor)

    /** What [reconcileLearnWithEditor] found about the newest learned word. */
    private enum class Reconciled {
        /** Nothing could be proven (no placement, or an unreadable editor). */
        UNCHECKED,
        /** It was gone; its learning was reversed and the new word takes its place. */
        REMOVED,
        /** It directly precedes the new word: the pair is learned. */
        KEPT,
        /** The new word does not follow it: the learn window was closed. */
        CLOSED,
    }

    /**
     * Is [editor] ALSO consistent with [oldWord] still standing at [anchor], right before
     * [newWord]? A full-window anchor is compared as a suffix, so in a run of one word longer
     * than the window ("la la la …", Fable review 2026-11-26) every new word "continues" the
     * previous word's anchor too. Then the editor does not prove the old word left, and nothing
     * is rolled back. (A shorter anchor is the whole field before the word: its length decides.)
     */
    private fun oldWordMayStillPrecede(anchor: String, editor: String, newWord: String, oldWord: String): Boolean {
        val beforeNew = textBeforeTrailingWord(editor, newWord) ?: return true
        val beforeOld = textBeforeTrailingWord(beforeNew, oldWord) ?: return false
        if (!endsAtWordBoundary(beforeOld, oldWord)) return false
        val expected = anchor.trimEnd()
        val before = beforeOld.trimEnd()
        if (anchor.length < SwipeCorrectionTracker.ANCHOR_WINDOW) return before == expected
        // A read too short to hold the whole anchor in front of the old word cannot prove it left:
        // whatever it shows is consistent with the old word still standing there (never a false
        // rollback; the read is sized for this, see [readAroundCaret]).
        if (before.length < expected.length) return expected.endsWith(before)
        return before.endsWith(expected)
    }

    /** True when the text [before] a word does not glue onto it ("fix" + "got" is not "fixgot"). */
    private fun endsAtWordBoundary(before: String, word: String): Boolean =
        before.isEmpty() || !WordChars.isWordCharAt(before + word, before.length - 1)

    /**
     * W2 (learning-system audit 2026-09-26): undo the learn a just-committed word performed,
     * because the user rejected it (tapped an alternate over it, or backspace-undid it).
     *
     * Delegates to [Predictor.rollbackCommittedWord], which removes the word from the rolling
     * learn window and decrements the newest bigram/trigram its commit recorded — under the
     * same gates the learn used, and only when [word] is still the newest window entry, so a
     * word whose learn was suppressed (password, incognito, master off) or already flushed out
     * of the window is never decremented.
     *
     * The predictor also rolls back the personalization-vocabulary +1 the commit recorded
     * (`UserVocabulary.unrecordWordUsage`). The prediction-context tracker drops the rejected
     * word too ([PredictionContextTracker.rollbackLastWord]) so next-word context after the
     * replacement is conditioned on what the user kept — that part is prediction state, not
     * learning, so it runs regardless of the learning gates.
     */
    private fun rollbackRejectedWord(word: String) {
        if (word.isBlank()) return
        predictionCoordinator.getWordPredictor()
            ?.rollbackCommittedWord(word, fieldAllowsLearning)
        contextTracker.rollbackLastWord(word)
        // Its learning is reversed already: its placement must not prove a "removal" again, which
        // would find the receipt gone and close the learn window the replacement learns with. The
        // window ends with the previous word again, so that word's place is watched (Saga r22).
        if (learnedPlacement?.word.equals(word, ignoreCase = true)) {
            learnedPlacement = previousPlacement?.also { it.remains = ""; it.editChecksOff = false }
            previousPlacement = null
        }
    }

    /**
     * W7: does the editor text before the cursor end with [token] + [suffix] as a WHOLE word?
     *
     * Only consulted when a joiner stem is being glued to a later letter run: that join is an
     * inference about the editor (the tracker reset its partial at the joiner), so it is checked
     * against the editor before anything is learned. An editor that reports nothing (no
     * connection, terminal emulators, providers that return null/empty) cannot contradict the
     * inference and is trusted — the pre-W7 path learned without asking the editor at all.
     */
    /**
     * [editorEndsWithWholeToken] for a flush ([flushPendingTypedWord]): an editor that answers
     * with NO text before the caret has no word there (a field the app emptied), where the
     * stem check reads an empty answer as "unreadable". Null (no connection, a provider that
     * refuses) is still no evidence either way.
     */
    private fun editorShowsTokenAtCaret(ic: InputConnection?, token: String, suffix: String): Boolean {
        val before = try {
            ic?.getTextBeforeCursor(1, 0)
        } catch (e: Exception) {
            null
        }
        if (before != null && before.isEmpty()) return (token + suffix).isEmpty()
        return editorEndsWithWholeToken(ic, token, suffix)
    }

    private fun editorEndsWithWholeToken(ic: InputConnection?, token: String, suffix: String): Boolean {
        val expected = token + suffix
        // A few characters beyond the one before the token: an Indic mark there is judged by the
        // letter it sits on (WordChars), which a 1-character read would cut off.
        val before = try {
            ic?.getTextBeforeCursor(expected.length + 1 + WordChars.MARK_BASE_LOOKBACK, 0)?.toString()
        } catch (e: Exception) {
            null
        }
        if (before.isNullOrEmpty()) return true
        if (!before.endsWith(expected)) return false
        val charIndex = before.length - expected.length - 1
        val charBefore = before.getOrNull(charIndex) ?: return true
        // A half-space joining an Arabic letter, an Indic mark on its letter or a ZWJ inside a
        // Bengali word before the token means the token is a word's tail.
        return !charBefore.isLetterOrDigit() && !isIntraWordJoiner(charBefore) &&
            !WordChars.isJoiningZwnjAt(before, charIndex) && !WordChars.isAttachedSpellingMarkAt(before, charIndex) &&
            !WordChars.isJoiningZwjAt(before, charIndex)
    }

    /**
     * W5 (learning-system audit 2026-09-26): send the typed-but-not-yet-learned word through
     * the ordinary learn funnel ([updateContext] → gated `addWordToContext`) and forget it.
     *
     * Called where a word ends WITHOUT passing through [handleRegularTyping]'s completion
     * branch: Enter / the IME action ([onEditorWordBoundary]), leaving the field
     * ([flushTypedWordOnFinishInput]) and a swipe that terminates manual typing. Every learn
     * gate still applies — the master pref, the per-field incognito flag (both inside the
     * predictor's funnel) and password mode (here). No autocorrect runs: Enter/finish must not
     * rewrite text, so the word is learned as typed, like a space-completed word autocorrect
     * left alone.
     *
     * Cannot double-learn: [pendingTypedWord] is cleared by every path that learned or replaced
     * the word, and the flush requires it to still equal the tracker's current word (a cursor
     * move elsewhere re-syncs the tracker to a different word — see [handleCursorSyncPrediction]).
     *
     * @return true when a word was learned
     */
    private fun flushPendingTypedWord(ic: InputConnection?, editorSuffix: String = ""): Boolean {
        val typed = pendingTypedWord
        val stem = pendingJoinerStem
        pendingTypedWord = null
        pendingJoinerStem = null
        if (isPasswordMode) return false

        val current = contextTracker.getCurrentWord()
        val rawToken = when {
            typed != null && current.isNotEmpty() && current == typed -> joinedLearnToken(stem, current)
            // "kids'" then Enter: the stem alone is the finished word.
            stem != null && current.isEmpty() -> stem
            else -> return false
        }
        // The editor must still show the word at the caret: an app that cleared the field (its
        // Clear button, setText("")) or put other text in removed the unfinished word, and it is
        // not learned (Pixel r32, 2026-11-29: `AbcdEfCdabC` learned after Settings search's X).
        // An editor that cannot be read gives no evidence against it (editorShowsTokenAtCaret).
        if (!editorShowsTokenAtCaret(ic, rawToken, editorSuffix)) return false
        val word = trimJoiners(rawToken)
        if (word.isEmpty()) return false

        vlog { "LEARN FLUSH: typed word completed without a space (len=${word.length})" }
        updateContext(capitalizeIWord(word), ic)
        contextTracker.clearCurrentWord()
        // The flushed word may answer a swipe undo. Enter / leaving the field / a swipe is not a
        // moment to put an offer in the bar — an earned offer waits for the next idle bar.
        noteTypedWordCommitted(word, ic, null)?.let { deferSwipeOffer(it) }
        return true
    }

    /**
     * W5: the input field is finishing (field switch, keyboard hidden). Called by
     * `CleverKeysService.onFinishInputView` BEFORE it clears the tracker and checkpoints the
     * learned stores, so the flushed word is persisted with the rest.
     */
    fun flushTypedWordOnFinishInput(ic: InputConnection?) {
        flushPendingTypedWord(ic)
        // Leaving the field ends every pending swipe correction (a kept re-swipe is recorded; its
        // offer, if earned, waits for the next field's idle bar).
        noteSwipeCorrectionBoundary(null)?.let { deferSwipeOffer(it) }
        swipeCorrectionTracker?.clear()
        swipePreferenceOffer = null
        suggestionBar?.dismissUndoableMessage()
    }

    // ---------------------------------------------------- KeyEventHandler.LearningHooks (W2/W5)

    /**
     * W5: Enter or the IME action is about to be sent. Neither reaches [handleRegularTyping]
     * (they are key events / editor actions, not typed text), so the word before them was never
     * learned. Flush it, then close the learn window: a newline or a "send" separates the text
     * the same way sentence-final punctuation does (audit §4.6 — no bigram across it).
     */
    override fun onExplicitEdit() {
        clearRejectedCommitState()
        predictionCoordinator.getWordPredictor()?.clearContext()
        suggestionBar?.clearSuggestions()
    }

    override fun onEditorWordBoundary(ic: InputConnection?) {
        flushPendingTypedWord(ic)
        predictionCoordinator.getWordPredictor()?.onSentenceBoundary()
        // Swipe corrections resolved here are recorded; the offer is not shown now (the editor is
        // about to take a newline / an action, and the bar is not the user's focus) but deferred
        // to the bar's next idle moment — typically the cursor park right after the Enter.
        noteSwipeCorrectionBoundary(null)?.let { deferSwipeOffer(it) }
    }

    /** W2: backspace deleted the just-swiped [word] (#110 swipe undo) — the user rejected it. */
    override fun onSwipeWordUndone(word: String, ic: InputConnection?) {
        rollbackRejectedWord(word)
        noteSwipeUndone(word, ic)
    }

    /**
     * W2: backspace reverted an autocorrect (#110): [correctedWord] was rejected in favour of
     * [originalWord]. Mirrors the bar-tap undo ([handleAutocorrectUndo]): roll the correction
     * out, then learn the original through the normal funnel — but only when the undo restored
     * a COMPLETED word ([originalCompleted], i.e. with its trailing space). Without the space
     * the user is still inside the word, and the typing path will learn it when it completes.
     * Like the bar-tap undo it then OFFERS "Add “x” to dictionary?" and adds nothing by itself
     * ([offerAddAfterAutocorrectUndo]; Saga r33 2026-11-29: Backspace left the bar on the old
     * `original | correction` pair). KeyEventHandler calls `handle_backspace` right after this;
     * with no word in the tracker that leaves the bar alone.
     */
    override fun onAutocorrectUndone(
        correctedWord: String, originalWord: String, originalCompleted: Boolean, ic: InputConnection?,
        editorInfo: EditorInfo?
    ) {
        rollbackRejectedWord(correctedWord)
        if (originalCompleted && !isPasswordMode) {
            // With the editor, the restored word gets a placement like any other learned word, so
            // deleting it by hand before the next word takes its learning back (Note10+ F4,
            // 2026-11-26: "tem" restored, deleted, "them" typed — tem kept its count and its
            // context entry).
            updateContext(originalWord, ic)
        }
        // The restored word is the user's typed word again, as the typed-word prompt records it.
        contextTracker.setLastCommitSource(PredictionSource.USER_TYPED_TAP)
        offerAddAfterAutocorrectUndo(originalWord, editorInfo, ic)
        // The Backspace that undid it reaches handleBackspace next; the offer survives it (D4).
        promptAnchor?.raisedByThisBackspace = true
    }

    /**
     * Handle regular typing predictions (non-swipe).
     * Updates predictions as user types each character.
     *
     * @param text Text being typed
     * @param ic InputConnection for text manipulation
     * @param editorInfo Editor info for app detection
     */
    fun handleRegularTyping(text: String, ic: InputConnection?, editorInfo: EditorInfo?) {
        // D4: every typed text ends a dismissable prompt first — a letter, space, punctuation, an
        // emoji, a pasted or macro string. A space that completes an unknown word raises a new
        // one further down.
        dismissBarPrompt()
        // r35: the word a paste left at the caret is offered to the dictionary only once the user
        // types onto it; a space or mark after it completes it unoffered (read below as
        // [completesPastedWord]), and the next word is the user's.
        val completesPastedWord = pastedTextAtCaret
        pastedTextAtCaret = false
        contextTracker.noteTypedText(text)
        wordEditReceipt = null
        imeDeletionPending = false
        // Any typing dismisses a bar message (an undoable "Added …" confirmation, "No word found
        // for that swipe") — BEFORE the prediction update below, which a showing bar message would
        // otherwise swallow.
        suggestionBar?.dismissMessageOnInput()

        // Handle password mode: update password display, skip predictions
        if (isPasswordMode) {
            handlePasswordText(text)
            return
        }

        if (!config.word_prediction_enabled || predictionCoordinator.getWordPredictor() == null || suggestionBar == null) {
            return
        }

        // Track current word being typed
        when {
            text.length == 1 && text[0].isLetter() -> {
                // A typed letter starts/extends a partial — next-word candidates (if
                // showing) are superseded by ordinary prefix predictions below.
                nextWordSuggestionsActive = false
                contextTracker.appendToCurrentWord(text)
                // If just started a new word (first letter), clear auto-insert and autocorrect tracking
                // This prevents incorrectly deleting a previously swiped word when
                // user types a new word then taps a prediction
                if (contextTracker.getCurrentWordLength() == 1) {
                    // A new word: whatever changed the dictionary since the last one (an
                    // add-to-dictionary, an autocorrect undo) must not be served from the memo.
                    autocorrectMemo.clear()
                    contextTracker.clearLastAutoInsertedWord()
                    contextTracker.clearAutocorrectTracking()
                    contextTracker.setLastCommitSource(PredictionSource.USER_TYPED_TAP)
                    // v1.2.6: Clear special prompt flag - user is typing a new word
                    specialPromptActive = false
                    swipePreferenceOffer = null
                }
                // W5: this word is now typed-but-unlearned until something completes it.
                pendingTypedWord = contextTracker.getCurrentWord()
                expectTypedEcho(text.length)
                updatePredictionsForCurrentWord(ic, editorInfo)
            }
            // Persian half-space (decision (b), 2026-10-23): U+200C typed after an Arabic-script
            // letter CONTINUES the word — `می‌شود` is one dictionary word, so the tracker, the bar
            // (`می‌ش` → `می‌شود`) and the learn funnel keep composing it. Unlike the apostrophe
            // below, nothing resets. After any other character it falls to the non-letter branch
            // and ends the word, as before.
            text.length == 1 && text[0] == WordChars.ZWNJ &&
                WordChars.isComposingZwnj(
                    WordChars.baseCharBefore(contextTracker.getCurrentWord(), contextTracker.getCurrentWordLength()),
                    null
                ) -> {
                nextWordSuggestionsActive = false
                contextTracker.appendToCurrentWord(text)
                pendingTypedWord = contextTracker.getCurrentWord()
                expectTypedEcho(text.length)
                updatePredictionsForCurrentWord(ic, editorInfo)
            }
            // ZWJ inside a Bengali word (2026-11-06, WordChars): U+200D typed after a Bengali
            // letter continues the word, so র + ZWJ + ্ + য composes `র‍্য` (the ra-phala of
            // `র‍্যাব`) instead of ending `র` at a non-letter. The hasanta that follows finds র as
            // its base across the ZWJ (branch below). Any other ZWJ (an emoji sequence, a Latin
            // word) falls to the non-letter branch and ends the word, as before.
            text.length == 1 && text[0] == WordChars.ZWJ &&
                WordChars.isComposingZwj(
                    WordChars.baseCharBefore(contextTracker.getCurrentWord(), contextTracker.getCurrentWordLength()),
                    null
                ) -> {
                nextWordSuggestionsActive = false
                contextTracker.appendToCurrentWord(text)
                pendingTypedWord = contextTracker.getCurrentWord()
                expectTypedEcho(text.length)
                updatePredictionsForCurrentWord(ic, editorInfo)
            }
            // Indic spelling mark (Bangla 2026-11-04; Devanagari, Gujarati, Kannada, Tamil and
            // Sinhala 2026-11-06, WordChars): a vowel sign, virama, nukta, candrabindu, anusvara
            // or visarga typed on a letter of its script CONTINUES the word, so `আম` + `ি`
            // composes `আমি` instead of ending `আম` at a non-letter. A mark with no composing
            // base (the word was just committed, or the cursor moved) falls through to the
            // non-letter branch, as before.
            text.length == 1 && WordChars.isSpellingMark(text[0]) &&
                contextTracker.getCurrentWordLength() > 0 &&
                WordChars.isAttachedSpellingMarkAt(contextTracker.getCurrentWord() + text, contextTracker.getCurrentWordLength()) -> {
                nextWordSuggestionsActive = false
                contextTracker.appendToCurrentWord(text)
                pendingTypedWord = contextTracker.getCurrentWord()
                expectTypedEcho(text.length)
                updatePredictionsForCurrentWord(ic, editorInfo)
            }
            // W7 (audit 2026-09-26): an apostrophe/hyphen INSIDE a word ("don'", "co-") does not
            // end the word for LEARNING. It used to fall into the branch below and learn "don",
            // then "t" at the space — a fragment unigram plus the bigram don→t. The tracker, the
            // bar and the predictor reset exactly as before (typing-prediction behaviour is
            // unchanged); only the stem is held so the completed token is learned whole.
            text.length == 1 && isIntraWordJoiner(text[0]) && contextTracker.getCurrentWordLength() > 0 -> {
                pendingJoinerStem = joinedLearnToken(pendingJoinerStem, contextTracker.getCurrentWord()) + text
                pendingTypedWord = null
                contextTracker.clearCurrentWord()
                predictionCoordinator.getWordPredictor()?.reset()
                nextWordSuggestionsActive = false
                suggestionBar?.clearSuggestions()
            }
            text.length == 1 && !text[0].isLetter() -> {
                // Any non-letter character - update context and reset current word

                // Swipe-correction offer earned by this completion (shown at the end of the branch).
                var swipeOffer: String? = null

                // W7: a joiner stem followed directly by a non-letter ("kids'" + space, "word--")
                // is a finished word — learn the stem without its trailing joiner.
                val danglingStem = pendingJoinerStem
                if (danglingStem != null && contextTracker.getCurrentWordLength() == 0) {
                    pendingJoinerStem = null
                    val stemWord = trimJoiners(danglingStem)
                    if (stemWord.isNotEmpty() && editorEndsWithWholeToken(ic, danglingStem, text)) {
                        updateContext(stemWord, ic)
                    }
                }

                // If we had a word being typed, add it to context before clearing
                if (contextTracker.getCurrentWordLength() > 0) {
                    val completedWord = contextTracker.getCurrentWord()

                    // W7: glue a pending joiner stem ("don'") to this letter run ("t"). When the
                    // stem is NOT already merged into the tracker word (cursor-sync merges it by
                    // reading the editor), the tracker word is only the tail after the joiner —
                    // a fragment that must be neither autocorrected nor I-capitalized on its own,
                    // and is learned only as the joined token, only if the editor confirms it.
                    val joinerStem = pendingJoinerStem
                    val stemUnmerged = joinerStem != null && !completedWord.startsWith(joinerStem)
                    val rawLearnToken = joinedLearnToken(joinerStem, completedWord)
                    pendingJoinerStem = null
                    // Learn-once (review of 59bd4159): only a word the user TYPED in this
                    // session is learned here. A word cursor-sync merely re-read from the editor
                    // (the user parked on it — e.g. came back to "hello|" after leaving the field,
                    // where the flush already learned it — and pressed space) was learned when it
                    // was typed; learning it again double-counts it. Typing onto a parked word
                    // makes it pending again (handleCursorSyncPrediction adopts the synced form),
                    // so "cat" + "s" still learns "cats". Text edits below (I-capitalization,
                    // autocorrect) still apply to a parked word; only the learning is skipped.
                    val typedThisSession = pendingTypedWord != null
                    // W5: this word is completed here — never flush it again.
                    pendingTypedWord = null

                    // Auto-correct the typed word if feature is enabled
                    // DISABLED in Termux app due to erratic behavior with terminal input
                    val inTermuxApp = isTerminalEditor(editorInfo)

                    // Non-prose guard (2026-07-13): the word tracker only sees
                    // LETTERS, so "teh" inside "foo.teh" / "user@teh" /
                    // "https://teh…" looks identical to prose "teh". The editor
                    // text reveals the real token — skip autocorrect when the
                    // cursor just left a URL/email/path-like token, otherwise
                    // domains and pasted-then-edited URLs get corrupted.
                    // Lazy: read only when a correction would fire or the add-to-dictionary
                    // check below needs it.
                    val inNonProseToken by lazy {
                        AutocorrectContextGuard.isNonProseContext(ic?.getTextBeforeCursor(72, 0))
                    }

                    // What space commits — the SAME decision the bar highlighted for this word
                    // (2026-10-11), reusing the bar's memoized correction when it is still valid.
                    // Issue #72 I-word capitalization comes first (works even with autocorrect
                    // off); autocorrect is skipped in terminals, non-prose tokens and joiner
                    // fragments. Only a space triggers either.
                    val spaceCommit = if (text == " ") {
                        // r36: a resumed word (pasted, or picked up at the caret) is the user's
                        // only once they typed or deleted a letter in it; until then it stays.
                        resolveSpaceCommit(
                            completedWord, inTermuxApp, stemUnmerged, resumed = !typedThisSession,
                            previousWord = previousWordForAutocorrect(completedWord, ic, editorInfo),
                        ) { inNonProseToken }
                    } else {
                        SpaceCommit(SpaceCommit.Kind.KEEP, completedWord)
                    }

                    if (spaceCommit.kind == SpaceCommit.Kind.CAPITALIZE_I) {
                        val capitalizedWord = spaceCommit.commit
                        ic?.let { inputConnection ->
                            // Delete the typed word + space (already committed)
                            inputConnection.deleteSurroundingText(completedWord.length + 1, 0)
                            // Insert the capitalized word with trailing space
                            inputConnection.commitText("$capitalizedWord ", 1)
                            if (typedThisSession) updateContext(capitalizedWord, inputConnection)
                            noteTypedWordCommitted(capitalizedWord, inputConnection, editorInfo)
                                ?.let { deferSwipeOffer(it) }
                            contextTracker.clearCurrentWord()
                            contextTracker.setLastCommitSource(PredictionSource.USER_TYPED_TAP)
                            vlog { "I-WORD CAPITALIZE: '$completedWord' → '$capitalizedWord'" }
                            predictionCoordinator.getWordPredictor()?.reset()
                            suggestionBar?.clearSuggestions()
                            return
                        }
                    }

                    if (spaceCommit.kind == SpaceCommit.Kind.AUTOCORRECT) {
                        // Capitalization pattern and I-word casing already applied by the resolver.
                        val correctedWord = spaceCommit.commit
                        ic?.let { inputConnection ->
                            // At this point:
                            // - The typed word "thid" has been committed via KeyEventHandler.send_text()
                            // - The space " " has ALSO been committed via handle_text_typed(" ")
                            // - Editor contains "thid "
                            // - We need to delete both the word AND the space, then insert corrected word + space

                            // Delete the typed word + space (already committed)
                            inputConnection.deleteSurroundingText(completedWord.length + 1, 0)

                            // Insert the corrected word WITH trailing space (normal apps only), the
                            // typed word offered back through the editor's Replace popup.
                            inputConnection.commitText(
                                withSuggestionSpan(
                                    "$correctedWord ", correctedWord, listOf(completedWord), editorInfo,
                                    excluded = isPasswordMode || SuggestionBar.isPasswordField(editorInfo),
                                ),
                                1,
                            )

                            // Update context with corrected word (learn-once: typed words only)
                            if (typedThisSession) updateContext(correctedWord, inputConnection)
                            // Swipe corrections: the committed word is autocorrect's, not the
                            // user's — it cannot answer a swipe undo. (A kept re-swipe settles;
                            // the bar is about to show the autocorrect undo, so its offer waits.)
                            noteSwipeCorrectionBoundary(editorInfo)?.let { deferSwipeOffer(it) }

                            // Clear current word
                            contextTracker.clearCurrentWord()

                            // Track autocorrect state for undo functionality
                            // When user taps original word in suggestions, we can detect and replace
                            contextTracker.setLastAutoInsertedWord(correctedWord)
                            contextTracker.setLastCommitSource(PredictionSource.AUTOCORRECT)
                            contextTracker.setLastAutocorrectOriginalWord(completedWord)

                            vlog { "AUTOCORRECT: '$completedWord' → '$correctedWord' (tracking for undo)" }

                            // v1.2.6 FIX: Cancel pending prediction task and set flag to prevent overwriting
                            predictionTasks.cancelCurrent()
                            specialPromptActive = true

                            // Show original word as first suggestion for easy undo
                            suggestionBar?.setSuggestionsWithScores(
                                listOf(completedWord, correctedWord), // Original word first for undo
                                listOf(0, 0),
                                listOf(
                                    SuggestionMeta(
                                        SuggestionOrigin.AUTOCORRECT,
                                        note = ProvenanceNote.TypedWordUndo
                                    ),
                                    SuggestionMeta(
                                        SuggestionOrigin.AUTOCORRECT,
                                        note = ProvenanceNote.AutocorrectedFrom(completedWord)
                                    )
                                )
                            )

                            // Reset prediction state
                            predictionCoordinator.getWordPredictor()?.reset()

                            return // Skip normal text processing - we've handled everything
                        }
                    }

                    // W7: learn the whole token ("don't", "co-op"), never the post-joiner tail.
                    // An unmerged join the editor contradicts is dropped rather than learned.
                    val learnWord = trimJoiners(rawLearnToken)
                    if (typedThisSession && learnWord.isNotEmpty() &&
                        (!stemUnmerged || editorEndsWithWholeToken(ic, rawLearnToken, text))
                    ) {
                        updateContext(learnWord, ic)
                        rememberVerifiedWord(ic, editorInfo, learnWord, ownsSpace = text == " ")
                    }

                    // Swipe corrections: a word typed this session may answer a swipe undo; one
                    // cursor-sync merely re-read cannot (it was not typed in reply to anything).
                    swipeOffer = if (typedThisSession && learnWord.isNotEmpty()) {
                        noteTypedWordCommitted(learnWord, ic, editorInfo)
                    } else {
                        noteSwipeCorrectionBoundary(editorInfo)
                    }

                    // Check if this word is NOT in dictionary - offer to add it
                    // Only prompt if:
                    // 1. Word was just completed with space (text == " ")
                    // 2. Word is at least 3 characters (avoid prompts for short words)
                    // 3. Word is not in dictionary
                    // 4. Not a valid possessive of a known word (UT-2) and not a
                    //    URL/email/path fragment (UT-3) — see
                    //    AutocorrectContextGuard.shouldOfferAddToDictionary.
                    // W7: never offer a post-joiner fragment ("roll" of "rock-n-roll") to the dictionary.
                    // Never in a terminal / blind field: the tracked word there is unverifiable
                    // (see the exact-add guard in updatePredictionsForCurrentWord).
                    // Nor in a URI or e-mail address field (D3): [fieldOffersDictionaryAdds].
                    if (text == " " && !stemUnmerged && swipeOffer == null && !isTerminalEditor(editorInfo) &&
                        fieldOffersDictionaryAdds(editorInfo) && !completesPastedWord
                    ) {
                        val wordPredictor = predictionCoordinator.getWordPredictor()
                        val dictionaryManager = predictionCoordinator.getDictionaryManager()
                        val shouldPrompt = AutocorrectContextGuard.shouldOfferAddToDictionary(
                            token = completedWord,
                            inNonProseToken = inNonProseToken,
                            /**
                             * ARC-101: this UI prompt intentionally asks the exact-case user-word
                             * view. A differently cased stored word may still offer an additive
                             * prompt; folding would change prompt timing, not protect any data.
                             */
                            // Predictor not ready → known (never prompt). The field flag keeps
                            // learned selection history out of this decision in an incognito
                            // field (M5). One rule with the exact-add chip (audit A.5).
                            isKnownWord = { w ->
                                isKnownForDictionaryOffers(
                                    w, wordPredictor, { dictionaryManager?.isUserWord(it) ?: false },
                                    contractionManager, fieldAllowsPersonalizedLearning,
                                )
                            },
                            isDisabledWord = { w -> wordPredictor?.isWordDisabled(w) ?: false }
                        )

                        if (shouldPrompt) {
                            // v1.2.6 FIX: Cancel pending prediction task and set flag to prevent overwriting
                            predictionTasks.cancelCurrent()
                            specialPromptActive = true

                            // Store word for add-to-dictionary handling
                            contextTracker.setLastAutocorrectOriginalWord(completedWord)
                            contextTracker.setLastCommitSource(PredictionSource.USER_TYPED_TAP)
                            // D4: the prompt holds while the editor shows `word |`; the space
                            // it raised on is the write a stale editor may not show yet.
                            anchorBarPrompt(ic, writtenTail = text)

                            // Show "Add to dictionary?" prompt. The wire string is
                            // produced by the shared typed model (single source of
                            // truth for the dict_add: protocol).
                            suggestionBar?.setSuggestionsWithScores(
                                listOf(Suggestion.AddToDictionary(completedWord).wire),
                                listOf(0)
                            )

                            vlog { "UNKNOWN WORD: '$completedWord' - showing add to dictionary prompt" }

                            // Skip clearing suggestions below
                            contextTracker.clearCurrentWord()
                            predictionCoordinator.getWordPredictor()?.reset()
                            return
                        }
                    }
                }

                // Sentence boundary (audit 2026-08-06 §4.6): after `.` `?` `!` — and the danda
                // `।` / double danda `॥` (2026-11-06) — the learned-context window resets so
                // recordSequence never learns bigrams spanning a sentence boundary (noise for
                // both context boosting and next-word generation). WordChars.isSentenceEnd is
                // the predicate NextWordPredictor.contextFromEditorText segments by, so the
                // learned and the editor-derived context agree.
                if (WordChars.isSentenceEnd(text[0])) {
                    predictionCoordinator.getWordPredictor()?.onSentenceBoundary()
                    // No word can answer a swipe undo across a sentence end; a kept re-swipe settles.
                    swipeOffer = swipeOffer ?: noteSwipeCorrectionBoundary(editorInfo)
                }

                // Reset current word
                contextTracker.clearCurrentWord()
                predictionCoordinator.getWordPredictor()?.reset()
                nextWordSuggestionsActive = false
                suggestionBar?.clearSuggestions()

                // Next-word prediction call-site 1 (audit §4.4): after a typed word
                // completes with a space, offer context-only candidates instead of
                // leaving the bar empty. Space only — after sentence-final punct the
                // context was just cleared, and other punctuation keeps the bar empty.
                // A swipe-correction offer earned by this word takes the bar instead — or, after a
                // space or sentence end, one deferred from a moment the bar could not show it.
                // (Not after other characters: a digit or a comma mid-token is no idle moment.)
                val offerNow = swipeOffer
                    ?: if (text == " " || WordChars.isSentenceEnd(text[0])) {
                        takeDeferredSwipeOffer(editorInfo)
                    } else {
                        null
                    }
                if (offerNow != null) {
                    showSwipePreferenceOffer(offerNow, ic)
                } else if (text == " ") {
                    maybeShowNextWordPredictions(editorInfo)
                }
            }
            text.length > 1 -> {
                // Multi-character input (paste, etc) - reset. The typed word / joiner stem it
                // interrupted is abandoned, not learned (W5/W7: when in doubt, don't learn).
                pendingTypedWord = null
                pendingJoinerStem = null
                contextTracker.clearCurrentWord()
                predictionCoordinator.getWordPredictor()?.reset()
                nextWordSuggestionsActive = false
                suggestionBar?.clearSuggestions()
            }
        }
    }

    /**
     * Handle backspace for prediction tracking.
     * Updates predictions as user deletes characters.
     */
    fun handleBackspace(ic: InputConnection? = null, editorInfo: EditorInfo? = null) {
        // D4: Backspace (and its repeat) ends a dismissable prompt — except the offer this very
        // Backspace raised through its #110 autocorrect undo ([onAutocorrectUndone] runs first).
        val anchor = promptAnchor
        if (anchor?.raisedByThisBackspace == true) anchor.raisedByThisBackspace = false else dismissBarPrompt()
        wordEditReceipt = null
        pastedTextAtCaret = false
        // The keyboard's own deletion: its selection update may prove a first word gone (A3).
        imeDeletionPending = true
        suggestionBar?.dismissMessageOnInput()

        // Handle password mode: update password display
        if (isPasswordMode) {
            handlePasswordBackspace()
            return
        }

        // Backspace dismisses next-word candidates (audit §4.4 replacement
        // semantics — the only new state next-word introduces).
        if (nextWordSuggestionsActive && contextTracker.getCurrentWordLength() == 0) {
            nextWordSuggestionsActive = false
            suggestionBar?.clearSuggestions()
            return
        }

        if (contextTracker.getCurrentWordLength() > 0) {
            contextTracker.deleteLastChar()
            // W5: the pending typed word shrinks with the tracker (and is gone once empty). A
            // resumed word (pasted, or read at the caret) the user deletes a letter of becomes
            // theirs, as typing a letter onto it does: autocorrect and learning treat it as typed
            // from here (r36, 2026-11-30).
            pendingTypedWord = contextTracker.getCurrentWord().ifEmpty { null }
            if (contextTracker.getCurrentWordLength() > 0) {
                updatePredictionsForCurrentWord(ic, editorInfo)
            } else {
                // The prediction still queued for the last letter describes a word that is gone.
                predictionTasks.cancelCurrent()
                suggestionBar?.clearSuggestions()
            }
        } else {
            // W7: with no partial, this backspace deleted the joiner (or text before it) — the
            // held stem no longer describes the editor. Abandon it unlearned.
            pendingJoinerStem = null
        }
    }

    /**
     * A key or command that is not typed text reached the editor: Enter, Tab, Esc, arrows,
     * Home/End, a Ctrl/Alt chord (Ctrl+C, Ctrl+U, Ctrl+W), the IME action, a cursor slider or an
     * editing command. Called by [KeyEventHandler] through `IReceiver.handle_non_text_input`.
     *
     * Only terminals act on it. A terminal exposes no readable buffer and sends no selection
     * update, so the keystroke tracker is the only record of the typed word — and after one of
     * these keys the shell may have submitted, cleared, completed, recalled or redrawn the line.
     * The tracker cannot know which, so the typed word ends here (Seeker/Termux 2026-10-07:
     * `ls` Enter `cd` was tracked as `lscd`; the bar corrected the phantom word and a tapped
     * suggestion deleted four characters). Ordinary editors are left alone: the selection
     * callback that follows the key re-syncs the tracker from their real text.
     */
    fun handleNonTextInput(editorInfo: EditorInfo?) {
        // D4: Enter, the IME action, arrows, the cursor slider, editing commands (paste, cut,
        // undo, select all, case cycle…) and committed media all end a dismissable prompt.
        dismissBarPrompt()
        if (!isTerminalEditor(editorInfo)) return
        endTerminalTypedWord()
    }

    /**
     * Ends the typed word in a terminal: the tracker, the swipe/autocorrect undo targets (a later
     * backspace-undo or tap must never delete characters on a line the shell has taken), the
     * pending learn of the word, any queued prediction for it, and the bar that shows it.
     * Learning the word at Enter already happened through `LearningHooks.onEditorWordBoundary`,
     * which [KeyEventHandler] reports before the key is sent.
     */
    private fun endTerminalTypedWord() {
        clearRejectedCommitState()
        predictionTasks.cancelCurrent()
        predictionCoordinator.getWordPredictor()?.reset()
        nextWordSuggestionsActive = false
        specialPromptActive = false
        suggestionBar?.clearSuggestions()
    }

    /**
     * THE dismissal of a dismissable bar prompt ([promptAnchor]: "Add “x” to dictionary?",
     * "Prefer “x” when swiping?"), maintainer decision D4 (2026-11-29: "the add-to-dict prompt
     * goes away on ANY typing/text event including cursor movement, backspace, paste, newline,
     * emoji"). Called by every keyboard route that writes or moves ([KeyEventHandler] reports its
     * keys, pastes and media commits through [KeyEventHandler.LearningHooks.dismissBarPrompt]), by
     * the typing, Backspace, word-delete, non-text, swipe, field-start and session-end entries here,
     * and by [onEditorSelectionChanged] when the editor no longer shows the state the prompt was
     * raised over. Only a tap on the prompt itself acts on it.
     *
     * Ends the prompt's state with it: the word recorded for it (as the last autocorrect original,
     * which InputCoordinator's parked-caret sync would otherwise keep the bar for) and a swipe
     * offer. The bar is cleared; the event that ended the prompt fills it again. A no-op without a
     * dismissable prompt, so the autocorrect undo pair and ordinary candidates are untouched.
     *
     * @return true when a prompt was dismissed
     */
    /**
     * The keyboard is pasting (the paste key, Ctrl+V, the clipboard pane): the word the paste
     * leaves at the caret is not the user's typing, so neither the `+word` chip nor the
     * add-to-dictionary prompt may name it ([pastedTextAtCaret]; Saga r35, 2026-11-30: pasting
     * `r35pastetext` left `+pastetext` on the bar). The prompt family itself is dismissed by the
     * same routes (D4).
     */
    override fun onTextPasted() {
        pastedTextAtCaret = true
        // The word the paste leaves at the caret was not typed: it is RESUMED (see
        // [pendingTypedWord]) — never autocorrected at the next space or mark, nor learned as typed
        // usage, until the user types or deletes a letter in it (Pixel r36: a pasted `zorpf` + space
        // became `corps`). Cursor sync usually drops the old typed word at the paste's selection
        // update already; this holds also when no sync follows (and when the paste happens to end
        // with the typed word, which the sync would keep).
        pendingTypedWord = null
        pendingJoinerStem = null
    }

    override fun dismissBarPrompt(): Boolean {
        if (promptAnchor == null) return false
        specialPromptActive = false
        swipePreferenceOffer = null
        contextTracker.clearAutocorrectTracking()
        predictionTasks.cancelCurrent()
        suggestionBar?.clearSuggestions()
        vlog { "Bar prompt dismissed" }
        return true
    }

    /**
     * Records the editor state the prompt just raised describes ([PromptAnchor]). [writtenTail] is
     * the text whose write raised it, when the editor might still answer without it.
     */
    private fun anchorBarPrompt(ic: InputConnection?, writtenTail: String? = null) {
        val before = editorTextBeforeCursor(ic, PROMPT_ANCHOR_CHARS)
        val after = editorTextAfterCursor(ic, PROMPT_ANCHOR_CHARS)
        val readable = before != null && after != null
        val stale = if (readable && !writtenTail.isNullOrEmpty() && before!!.endsWith(writtenTail)) {
            before.dropLast(writtenTail.length)
        } else {
            null
        }
        promptAnchor = PromptAnchor(ic, before?.takeIf { readable }, after?.takeIf { readable }, stale)
    }

    /**
     * Does the editor still show the state [anchor] was raised over, for a selection callback at
     * ([start], [end])? A selection (non-empty range) never does. An anchor or a read that could
     * not see the editor cannot prove a change, so it keeps the prompt (the keyboard's own events
     * still end it). The text around the caret must equal the anchor's, or show the state just
     * before the prompt's own write with the same text after the caret (a lagging editor).
     */
    private fun editorStillShows(anchor: PromptAnchor, start: Int, end: Int): Boolean {
        if (start != end) return false
        val anchoredBefore = anchor.before ?: return true
        val before = editorTextBeforeCursor(anchor.ic, PROMPT_ANCHOR_CHARS) ?: return true
        val after = editorTextAfterCursor(anchor.ic, PROMPT_ANCHOR_CHARS) ?: return true
        if (after != anchor.after) return false
        return before == anchoredBefore || before == anchor.staleBefore
    }

    /**
     * WP9 R-1 steps 5+6 — THE cursor-sync prediction entry. Called by
     * [InputCoordinator.onCursorMoved]'s debounced runnable (unconditionally since step 6), AFTER
     * InputCoordinator has done its cursor bookkeeping ([PredictionContextTracker.onCursorPositionChanged],
     * the 100ms debounce, and [PredictionContextTracker.synchronizeWithCursor] which populates
     * [PredictionContextTracker.currentWord] with the synced rawPrefix). This is the cursor-sync
     * sibling of the tap-path [handleRegularTyping] → it delegates straight into the SAME
     * [updatePredictionsForCurrentWord] pipeline the typing path uses, so cursor-sync now shares
     * ONE contraction-injection / exact-add / I-word-capitalization / capitalization-from-prefix
     * implementation — and, crucially, the [specialPromptActive] guard that lives inside it. That
     * guard is what structurally resolves R-7: a cursor-sync pass can no longer clobber an
     * autocorrect-undo / add-to-dictionary prompt owned by SH, because the SINGLE pipeline both
     * paths share checks the flag before submitting and inside the posted runnable.
     *
     * Structural note on the delegation split (R-1 step 5): InputCoordinator KEEPS
     *   - [PredictionContextTracker.onCursorPositionChanged] (SAS-1 auto-space invalidation),
     *   - the 100ms debounce (oracle scenario 27 pins that two rapid moves collapse to one pass),
     *   - [PredictionContextTracker.synchronizeWithCursor] with the caller's `language` param
     *     (CJK skip + input-type gating — the ONLY consumer of that param; both pipelines then use
     *     the SAME `predictionCoordinator.getWordPredictor()`, so predictor language is preserved),
     *   - the empty-prefix else-branch (preserve-vs-clear the bar on autocorrect-undo / swipe).
     * Only the prediction+post phase moves here — reached exactly when the synced prefix is non-empty,
     * so the empty-prefix branch never reaches SH and there is no double-clear race.
     *
     * Behavior deltas vs. the legacy [InputCoordinator.triggerPredictionsForPrefix] (intentional):
     *   - exact_add now surfaces for an unknown word even when the predictor returns ZERO
     *     predictions. The legacy IC path early-returned on `allResults.isEmpty()` BEFORE its
     *     exact-add branch and additionally post-guarded on `finalWords.isNotEmpty()`; SH's
     *     [updatePredictionsForCurrentWord] runs the exact-add branch on the empty list, so
     *     `finalWords = [exact_add wire]` is posted (oracle scenario 26 flip, step 5).
     *   - the [specialPromptActive] guard (see above) — R-7 resolved structurally.
     * Dictionary possessives are unaffected: they arrive as ordinary predictions on BOTH paths,
     * so there is no gateable possessive delta here (oracle scenario 25 stays as-is).
     */
    fun handleCursorSyncPrediction(ic: InputConnection? = null, editorInfo: EditorInfo? = null) {
        // Password mode: never surface predictions from a cursor move (matches the tap-path guard
        // in handleRegularTyping and handlePredictionResults). synchronizeWithCursor already skips
        // password input types, so currentWord is normally empty here — this is defence in depth.
        if (isPasswordMode) return
        // W5/W7: cursor-sync REPLACED the tracker word with the word at the cursor. Typing a
        // letter also moves the cursor, so a sync that shows the typed word (possibly with a
        // prefix the user typed onto, "abc" + "d" → "abcd") keeps it pending and adopts the
        // synced form; a sync onto a different word, or into the middle of one, means the
        // cursor moved away and the pending word is abandoned unlearned.
        val synced = contextTracker.getCurrentWord()
        pendingTypedWord = pendingTypedWord?.takeIf {
            contextTracker.getCurrentWordSuffixLength() == 0 && synced.endsWith(it)
        }?.let { synced }
        pendingJoinerStem = pendingJoinerStem?.takeIf { synced.startsWith(it) }
        // The echo of the keyboard's own letter: the editor shows what the typing path already
        // predicted for, and the bar still shows that result (see [typedEchoAdvance]). Running the
        // same request again was ~1 in 4 of all predictions on the Pixel (2026-12-09). The memo
        // stays: it was computed for this very word.
        if (isEchoOfSettledPrediction(prefixPredictionKey(ic, editorInfo))) {
            vlog { "Cursor sync: echo of the typed '$synced', prediction skipped" }
            return
        }
        // The editor was re-read at this caret. Echoes still owed are forgotten, so letters whose
        // callback never came (some editors drop them) cannot make a later real move look typed.
        caretSettledBySync = true
        typedEchoAdvance = 0
        // The editor was re-read: recompute the correction rather than trust an older memo.
        forgetAutocorrectContext()
        // The caret is on a word the bar's prompt is not about: the user moved it there (tapped
        // back into an earlier word to fix it), so the bar follows the caret (maintainer report
        // 2026-11-29, release 2.0.0). Since WP9 step 5 (63ebf231, 2026-07-20) cursor sync shares
        // the typing pipeline and its specialPromptActive guard, and that guard dropped every
        // cursor-sync result while an autocorrect undo, add-to-dictionary or prefer-when-swiping
        // prompt was up — from the first autocorrection until the next typed letter.
        // The caret is at the end of the corrected word (Backspace took the space after it, or the
        // user moved there): a tap on the undo offer finds nothing to replace and does nothing
        // (pre-tag audit 2026-12-27, 2.3). Only for the correction itself: a late read that still
        // shows the word as typed is the R-7 race of [syncedWordIsThePromptsWord].
        if (synced.equals(contextTracker.getLastAutoInsertedWord(), ignoreCase = true) &&
            dropUndoPairTheCaretLeft(ic, editorInfo)
        ) suggestionBar?.clearSuggestions()
        val syncIsAboutThePrompt = specialPromptActive && syncedWordIsThePromptsWord(synced)
        if (specialPromptActive && !syncIsAboutThePrompt) {
            endPromptForCaretMove()
            // At once, not when the new words arrive: a tap on the old prompt in between would be
            // an ordinary one and replace the word at the caret (Pixel 8 Pro, 2026-12-26).
            suggestionBar?.clearSuggestions()
        }
        // The caret moved (not the echo of a typed letter): predict from the words before it,
        // not from the words typed last (2026-12-09 finding: a tap into "brown" predicted with
        // [a, book]). The R-7 readback of the prompt's own word is the commit racing its sync,
        // not a move: the typed history is still right there.
        if (!syncIsAboutThePrompt) syncContextWordsWithEditor(ic, editorInfo, synced)
        updatePredictionsForCurrentWord(ic, editorInfo)
    }

    /**
     * Replaces the tracker's context words with the words the editor shows before [synced] (the
     * word at the caret that [PredictionContextTracker.synchronizeWithCursor] just read), using
     * the park path's sentence-aware tokenizer ([NextWordPredictor.contextFromEditorText]).
     *
     * Leaves the typed history alone when the editor cannot be trusted or read:
     *  - terminal and blind (REMOTE) fields: the readback is not the user's text and unseen text
     *    is never read (.claude/skills/ime-key-routing/SKILL.md; the sync itself skips them, so [synced] is the
     *    keystroke-tracked word there);
     *  - the word at the caret did not come from the sync, or the editor no longer shows it
     *    before the caret (it changed between the sync's read and this one);
     *  - the synced word is the word just committed (the newest context word, caret at its end):
     *    a sync that read the editor before the commit's own space landed, not a move;
     *  - no connection, or the read failed.
     */
    private fun syncContextWordsWithEditor(ic: InputConnection?, editorInfo: EditorInfo?, synced: String) {
        if (ic == null || isTerminalEditor(editorInfo)) return
        if (!contextTracker.wasSyncedFromCursor()) return
        if (contextTracker.getCurrentWordSuffixLength() == 0 &&
            contextTracker.getContextWords().lastOrNull() == synced.lowercase()
        ) return
        val before = try {
            ic.getTextBeforeCursor(EDITOR_PARK_CONTEXT_CHARS + synced.length, 0)
        } catch (e: Exception) {
            Log.w(TAG, "Cursor-sync context read failed; keeping the typed context", e)
            null
        } ?: return
        if (!before.endsWith(synced)) return
        val words = NextWordPredictor.contextFromEditorText(before.subSequence(0, before.length - synced.length))
        contextTracker.replaceContextWords(words)
        vlog { "Cursor sync: context from the editor $words" }
    }

    /**
     * Whether the word cursor sync read at the caret is the one the bar's prompt is about: the
     * autocorrected or unknown word as typed (`wrold`), its correction (`world`) or the offered
     * swipe word, with the caret at its end. This is the R-7 race of WP9 step 5: a sync that read
     * the editor before the keyboard's own commit landed still shows that word, and must not
     * replace the prompt the commit raised. (The commit's own callbacks after the space read an
     * empty prefix and take the park path, which keeps the prompt by itself.)
     */
    private fun syncedWordIsThePromptsWord(synced: String): Boolean {
        if (contextTracker.getCurrentWordSuffixLength() != 0) return false
        val promptWords = listOfNotNull(
            contextTracker.getLastAutocorrectOriginalWord(),
            contextTracker.getLastAutoInsertedWord()
                ?.takeIf { contextTracker.getLastCommitSource() == PredictionSource.AUTOCORRECT },
            swipePreferenceOffer,
        )
        return promptWords.any { it.equals(synced, ignoreCase = true) }
    }

    /**
     * Ends the bar's prompt because the user put the caret on another word. Its undo target goes
     * too, so a later tap replaces the word at the caret instead of reverting the old correction;
     * a prefer-when-swiping offer waits for the next idle bar ([deferSwipeOffer]).
     */
    private fun endPromptForCaretMove() {
        specialPromptActive = false
        swipePreferenceOffer?.let { deferSwipeOffer(it) }
        swipePreferenceOffer = null
        if (contextTracker.getLastCommitSource() == PredictionSource.AUTOCORRECT) {
            contextTracker.clearLastAutoInsertedWord()
            contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)
        }
        contextTracker.clearAutocorrectTracking()
        vlog { "Prompt ended: the caret moved to another word" }
    }

    /**
     * Everything [updatePredictionsForCurrentWord] reads besides the caret position: two equal
     * keys produce the same bar. References (predictor, config, connection, field) compare by
     * identity, so a reload, a settings change or a new field never matches an older key.
     */
    private data class PrefixPredictionKey(
        val partial: String,
        val contextWords: List<String>,
        val inTerminal: Boolean,
        val offersAdds: Boolean,
        val offersChipForCaretWord: Boolean,
        val resumed: Boolean,
        val promptActive: Boolean,
        val predictor: Predictor?,
        val config: Config,
        val ic: InputConnection?,
        val editorInfo: EditorInfo?,
    )

    private fun prefixPredictionKey(ic: InputConnection?, editorInfo: EditorInfo?) = PrefixPredictionKey(
        partial = contextTracker.getCurrentWord(),
        contextWords = contextTracker.getContextWords().toList(),
        inTerminal = isTerminalEditor(editorInfo),
        offersAdds = fieldOffersDictionaryAdds(editorInfo),
        offersChipForCaretWord = !pastedTextAtCaret && !contextTracker.caretInNonProseToken,
        resumed = pendingTypedWord == null,
        promptActive = specialPromptActive,
        predictor = predictionCoordinator.getWordPredictor(),
        config = config,
        ic = ic,
        editorInfo = editorInfo,
    )

    /**
     * The typing path committed [chars] UTF-16 chars of a word and asked for its predictions: the
     * caret echo that follows (one callback, or several an editor splits it into) is ours.
     */
    private fun expectTypedEcho(chars: Int) {
        typedEchoAdvance += chars
    }

    /**
     * Every unowned caret callback ([onUnownedSelectionUpdate]). A forward move covered by the
     * letters the typing path committed is their echo; anything else (a tap elsewhere, a
     * selection, a deletion, a commit we did not count) means the caret is no longer where the
     * last prediction was computed, so the next sync must re-predict.
     */
    private fun noteCaretMoveForEchoSkip(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int) {
        val advance = newSelStart - oldSelStart
        val isTypedEcho = oldSelStart == oldSelEnd && newSelStart == newSelEnd &&
            advance in 1..typedEchoAdvance
        if (isTypedEcho) {
            typedEchoAdvance -= advance
        } else {
            resetEchoSkip()
        }
    }

    private fun resetEchoSkip() {
        typedEchoAdvance = 0
        caretSettledBySync = false
        settledPrefixPrediction = null
    }

    /** See [typedEchoAdvance]: the sync would repeat the settled request on an unchanged bar. */
    private fun isEchoOfSettledPrediction(key: PrefixPredictionKey): Boolean {
        if (!caretSettledBySync || key.partial.isEmpty() || key.promptActive) return false
        if (contextTracker.getCurrentWordSuffixLength() != 0) return false
        val (settledKey, barGeneration) = settledPrefixPrediction ?: return false
        return settledKey == key && barGeneration == (suggestionBar?.contentGeneration() ?: NO_BAR_GENERATION)
    }

    /**
     * Main thread, after [key]'s outcome reached the bar (painted, cleared, or nothing to show).
     * Dropped when a newer request was made meanwhile.
     */
    private fun settlePrefixPrediction(key: PrefixPredictionKey) {
        if (latestPrefixRequest !== key) return
        settledPrefixPrediction = key to (suggestionBar?.contentGeneration() ?: NO_BAR_GENERATION)
    }

    /**
     * Update predictions based on current partial word.
     *
     * Shared by the typing path ([handleRegularTyping] / [handleBackspace]) and, since WP9 R-1
     * step 5, the cursor-sync path ([handleCursorSyncPrediction]). Reads the partial from
     * [PredictionContextTracker.currentWord], which typing populates letter-by-letter and cursor-sync
     * populates via [PredictionContextTracker.synchronizeWithCursor] (the synced rawPrefix, which may
     * contain an apostrophe — e.g. cursor after "don'"). The apostrophe-stripped secondary search
     * term below is a no-op for the typing path (typed partials are letters-only) and restores the
     * legacy IC cursor-sync's dual-search so contraction bases hidden behind an apostrophe still hit.
     */
    private fun updatePredictionsForCurrentWord(ic: InputConnection?, editorInfo: EditorInfo?) {
        if (contextTracker.getCurrentWordLength() > 0) {
            val partial = contextTracker.getCurrentWord()
            // Bar highlight == space commit (2026-10-11): read on the main thread, which owns them.
            val inTerminal = isTerminalEditor(editorInfo)
            // The `+word` chip is a dictionary offer too: never in a URI / e-mail field (D3).
            val offersAdds = fieldOffersDictionaryAdds(editorInfo)
            // Nor for a word a paste left at the caret, nor for a piece of a token with digits or
            // URL marks (`pastetext` of `r35pastetext`; Saga r35). Read here, on the main thread.
            val offersChipForCaretWord = !pastedTextAtCaret && !contextTracker.caretInNonProseToken

            // Check if first letter is uppercase (user typed with Shift, or cursor-synced from a
            // capitalized token). Mirrors the legacy IC cursor-sync rawPrefix capitalization check.
            val shouldCapitalize = partial.isNotEmpty() && partial[0].isUpperCase()

            // Copy context to be thread-safe
            val contextWords = contextTracker.getContextWords().toList()
            // What the correction below is chosen after; the space path resolves the same word.
            val previousWord = previousWordForAutocorrect(partial, ic, editorInfo)

            // The request as a whole, for the cursor-sync echo skip ([typedEchoAdvance]).
            val requestKey = prefixPredictionKey(ic, editorInfo)
            latestPrefixRequest = requestKey
            settledPrefixPrediction = null

            // Cancel previous task if running, then submit new prediction task
            predictionTasks.cancelAndSubmit {
                if (Thread.currentThread().isInterrupted) return@cancelAndSubmit

                // Use contextual prediction (Heavy operation). WP9 step 5: search the partial AND,
                // if it carries an apostrophe (cursor-synced mid-contraction, e.g. "don'"), the
                // apostrophe-free form too — restoring the legacy IC cursor-sync dual-search so a
                // contraction base hidden behind an apostrophe still hits. For the typing path the
                // partial is letters-only, so `noApostrophe == partial` and the second search is
                // skipped entirely (pure no-op — the tap path is byte-identical to before).
                var result = predictionCoordinator.getWordPredictor()?.predictWordsWithContext(partial, contextWords)
                val noApostrophe = partial.replace("'", "").replace("’", "")
                if (noApostrophe != partial && noApostrophe.isNotEmpty() &&
                    (result?.words?.isEmpty() != false)
                ) {
                    // Primary (apostrophe-carrying) search found nothing — retry apostrophe-free.
                    // Only overrides when the primary was empty, so the apostrophe form keeps its
                    // ranking whenever it does produce results.
                    predictionCoordinator.getWordPredictor()
                        ?.predictWordsWithContext(noApostrophe, contextWords)
                        ?.takeIf { it.words.isNotEmpty() }
                        ?.let { result = it }
                }

                // Bind a stable non-null local: `result` is a reassignable `var` captured by the
                // lambda (WP9 step 5 dual-search), so Kotlin can't smart-cast it after the guard.
                val prediction = result ?: return@cancelAndSubmit
                if (Thread.currentThread().isInterrupted) return@cancelAndSubmit

                // v1.2.0: Apply contraction transformation (e.g., "dont" -> "don't")
                // Check if the typed partial matches a contraction key
                val contractionWords = mutableListOf<String>()
                val contractionScores = mutableListOf<Int>()

                // Final-list dedup for the injection block. Every injected surface goes
                // through here, so no two injection routes can put the SAME user-visible
                // string in the bar twice. Keyed on the post-[capitalizeIWord] surface
                // (case-sensitive) because that is exactly what the user reads: `i'll` from
                // one route and `I'll` from another are one suggestion, not two. Distinct
                // words are untouched, so ordering semantics are unchanged.
                fun injectContraction(surface: String, score: Int) {
                    if (contractionWords.any { it == surface }) return
                    contractionWords.add(surface)
                    contractionScores.add(score)
                }

                // A contraction / elision typed in full (`c'est`) is itself the word: listed first,
                // where space commits it, as its apostrophe-free key would show it with that
                // language as the only one (r37: with English active `cest` is an English word, so
                // the bar showed `cest` and an add chip for `c'est`).
                if (isTypedKnownContraction(partial)) {
                    injectContraction(capitalizeIWord(partial), prediction.scores.firstOrNull()?.plus(1000) ?: 10000)
                }

                // Check if the exact partial is a non-paired contraction key (e.g., dont → don't)
                val contractionMapping = replaceModeContractionFor(partial)
                if (contractionMapping != null) {
                    // Add contraction as first suggestion with high score
                    // Issue #72: Also capitalize I-contractions (im → I'm, ill → I'll)
                    injectContraction(
                        capitalizeIWord(contractionMapping),
                        prediction.scores.firstOrNull()?.plus(1000) ?: 10000
                    )
                }

                // Check if the exact partial is a paired contraction base (e.g., its → it's).
                // Paired contractions are words where BOTH the base and the contraction are
                // valid, so the variants are APPENDED alongside the literal, never in place of
                // it. Which variants are eligible — and the length floor that keeps possessive
                // noise (t→t's, a→a's) and the high-frequency two-letter pronoun bases
                // (it/we/he/do) out of the bar, while letting `id → i'd` through — is
                // [ContractionInjectionPolicy]; read its KDoc before changing the rule.
                val pairedVariants = ContractionInjectionPolicy.injectableVariants(
                    partial, contractionManager.getPairedContractions(partial)
                )
                if (contractionMapping == null) {
                    // Add paired variants as high-priority suggestions alongside the base word
                    for (variant in pairedVariants) {
                        injectContraction(
                            capitalizeIWord(variant),
                            prediction.scores.firstOrNull()?.plus(500) ?: 5000
                        )
                    }
                }

                // v1.2.6 FIX: Transform ALL predictions through contraction manager
                // e.g., if predictor suggests "cant", transform to "can't"
                // Issue #72: Also capitalize I-words (i → I, i'm → I'm)
                val transformedPredictions = prediction.words.map { word ->
                    val contracted = replaceModeContractionFor(word) ?: word
                    capitalizeIWord(contracted)
                }

                // Merge contraction with predictions (contraction first, then transformed predictions)
                // Filter out duplicates (contraction/paired variants might already be in list).
                // Task B: aligned (word, score, meta) merge — filtering a dup out of the
                // middle keeps each score/meta attached to ITS word (the old
                // `scores.take(filteredCount)` could shift scores past a mid-list dup).
                val injectedLowerSet = contractionWords.map { it.lowercase() }.toSet()
                val mergedWords = contractionWords.toMutableList()
                val mergedScores = contractionScores.toMutableList()
                val mergedMetas = MutableList(contractionWords.size) {
                    SuggestionMeta(SuggestionOrigin.CONTRACTION)
                }
                transformedPredictions.forEachIndexed { i, transformed ->
                    if (transformed.lowercase() in injectedLowerSet) return@forEachIndexed
                    mergedWords.add(transformed)
                    mergedScores.add(prediction.scores.getOrElse(i) { 0 })
                    mergedMetas.add(
                        prediction.metas?.getOrNull(i)
                            ?: SuggestionMeta(SuggestionOrigin.DICTIONARY_PREFIX)
                    )
                }

                // Apply capitalization transformation if user started with uppercase
                val transformedWords = if (shouldCapitalize) {
                    mergedWords.map { word ->
                        word.replaceFirstChar {
                            if (it.isLowerCase()) it.titlecase(java.util.Locale.getDefault()) else it.toString()
                        }
                    }
                } else {
                    mergedWords
                }

                // #42: Add exact typed word option if enabled and word is not in predictions
                // This allows users to tap the exact typed word to add it to dictionary
                val finalWords: List<String>
                val finalScores: List<Int>
                val finalMetas: List<SuggestionMeta>
                // A terminal / blind field's tracked word cannot be verified (Termux toolbar keys,
                // shell completion and ^C change the line unseen — Saga 2026-10-17 offered
                // `+foocbar`), so it is never offered for the dictionary there.
                if (config.show_exact_typed_word && partial.length >= 2 && !inTerminal && offersAdds && offersChipForCaretWord) {
                    // Check if the exact partial (with capitalization) is already in predictions
                    val exactTyped = if (shouldCapitalize) {
                        partial.replaceFirstChar {
                            if (it.isLowerCase()) it.titlecase(java.util.Locale.getDefault()) else it.toString()
                        }
                    } else {
                        partial
                    }
                    val exactLower = exactTyped.lowercase()
                    val alreadyInPredictions = transformedWords.any { it.lowercase() == exactLower }
                    /**
                     * ARC-101: ExactAdd remains exact-case by design. Adding a second casing is
                     * additive and reversible; case-folding here would silently change when this
                     * explicit UI choice appears, rather than fixing a destructive collision.
                     */
                    val dictionaryManager = predictionCoordinator.getDictionaryManager()
                    // The prompt's rule (audit A.5): dictionary, exact-case user word, typed
                    // contraction, or the learning gate (`well-known`, `kids'` are no chip).
                    val isKnown = isKnownForDictionaryOffers(
                        exactTyped, predictionCoordinator.getWordPredictor(),
                        { dictionaryManager?.isUserWord(it) ?: false }, contractionManager,
                    )

                    if (!alreadyInPredictions && !isKnown) {
                        // Add exact typed word at the end as an ExactAdd suggestion.
                        // Wire string from the shared typed model (single source of
                        // truth for the exact_add: protocol). End position so it
                        // doesn't displace the best prediction.
                        finalWords = transformedWords + Suggestion.ExactAdd(exactTyped).wire
                        finalScores = mergedScores + 0  // Low score since it's at the end
                        finalMetas = mergedMetas + SuggestionMeta(SuggestionOrigin.EXACT_ADD)
                        vlog { "EXACT ADD: Added '$exactTyped' as tap-to-add option" }
                    } else {
                        finalWords = transformedWords
                        finalScores = mergedScores
                        finalMetas = mergedMetas
                    }
                } else {
                    finalWords = transformedWords
                    finalScores = mergedScores
                    finalMetas = mergedMetas
                }

                // Terminal-style editors: a tap there only appends what follows the tracked word
                // (it cannot verify the line — [TerminalSuggestionPolicy]), so offer only words
                // that extend it, spelled as the tap will leave them. With none, the bar is
                // cleared rather than left showing the previous word's chips.
                val barRows = TerminalSuggestionPolicy.BarRows(finalWords, finalScores, finalMetas).let {
                    if (inTerminal) TerminalSuggestionPolicy.restrictBar(partial, it) else it
                }
                if (inTerminal && barRows.words.isEmpty()) {
                    if (Thread.currentThread().isInterrupted) return@cancelAndSubmit
                    mainHandler.post {
                        if (contextTracker.getCurrentWord() == partial && !specialPromptActive) {
                            suggestionBar?.clearSuggestions()
                            settlePrefixPrediction(requestKey)
                        }
                    }
                    return@cancelAndSubmit
                }

                // Bar highlight == space commit (2026-10-11): run the dictionary-sweeping
                // correction HERE, on the worker, so the main-thread resolve in the post below
                // (and the space press) hits the memo. Its guards are evaluated there.
                val wouldCorrect = config.autocorrect_enabled && !inTerminal &&
                    memoizedAutoCorrect(predictionCoordinator.getWordPredictor(), partial, previousWord) != partial
                if (Thread.currentThread().isInterrupted) return@cancelAndSubmit

                // Post result to UI thread
                // v1.2.6 FIX: Check if task was cancelled or special prompt is active
                // (An empty prediction list still posts when space would correct the word, so the
                // bar can show the correction it is about to commit.)
                if (!Thread.currentThread().isInterrupted && !specialPromptActive &&
                    !((barRows.words.isNotEmpty() || wouldCorrect) && suggestionBar != null)) {
                    // Nothing to show: the bar keeps what it has, which is this request's outcome.
                    mainHandler.post { if (!specialPromptActive) settlePrefixPrediction(requestKey) }
                } else if ((barRows.words.isNotEmpty() || wouldCorrect) && suggestionBar != null &&
                    !Thread.currentThread().isInterrupted && !specialPromptActive) {
                    // Use Handler.post() instead of View.post() — View.post() silently
                    // drops runnables when the View is not attached to a window
                    mainHandler.post {
                        // v1.2.6: Skip if special prompt became active while queued
                        if (specialPromptActive) return@post
                        // A prediction is shown only for the word it was computed for. Backspace,
                        // a word boundary or a terminal key may have changed or emptied the tracked
                        // word while this was queued; painting it then is the stale bar the Termux
                        // report described (2026-10-07). Read on the main thread, which owns the tracker.
                        if (contextTracker.getCurrentWord() != partial) return@post

                        // The highlighted entry is exactly what space would commit now: same
                        // resolver, same guards, memo already warm. The non-prose read happens
                        // only when a correction would fire.
                        // A resumed word (no pending typed word) keeps its spelling at the space,
                        // so nothing is highlighted as its replacement either (r36).
                        val spaceCommit = resolveSpaceCommit(
                            partial, inTerminal, isStemUnmerged(partial), resumed = pendingTypedWord == null,
                            previousWord = previousWord,
                        ) {
                            AutocorrectContextGuard.isNonProseContext(editorTextBeforeCursor(ic, 72))
                        }
                        val plan = BarHighlightPlanner.plan(barRows.words, barRows.scores, barRows.metas, partial, spaceCommit)
                        if (plan.words.isEmpty()) {
                            settlePrefixPrediction(requestKey)
                            return@post
                        }

                        suggestionBar?.let { bar ->
                            // Prefix predictions supersede any next-word display state
                            // (covers the cursor-sync path; the typing path already
                            // cleared the flag in the letter branch).
                            nextWordSuggestionsActive = false
                            bar.setShowScores(config.suggestion_bar_scores)
                            bar.setShowOriginMarkers(config.suggestion_provenance_markers)
                            // v1.2.0: Use merged scores that include contraction scores
                            // The typed word only places the entries on a keyboard look's bar
                            // (centre = what space commits, typed word left of it).
                            bar.setSuggestionsWithScores(plan.words, plan.scores, plan.metas, plan.highlightIndex, partial)
                        }
                        settlePrefixPrediction(requestKey)
                    }
                }
            }
        }
    }

    /**
     * Smart delete last word - deletes the last auto-inserted word or last typed word.
     * Handles edge cases to avoid deleting too much text.
     *
     * @param ic InputConnection for text manipulation
     * @param editorInfo Editor info for app detection
     */
    fun handleDeleteLastWord(ic: InputConnection?, editorInfo: EditorInfo?) {
        dismissBarPrompt()
        suggestionBar?.dismissMessageOnInput()
        if (ic == null) return

        // Terminal editors use native control-key deletion rather than a document API.
        val inTermux = isTerminalEditor(editorInfo)

        // Ctrl+W is the shell line editor's native backward word-delete sequence.
        // Termux doesn't support InputConnection methods, but processes terminal control sequences
        // (ARC-007: this is the fifth key-event branch the KEEP decision covers — see
        // [isTerminalEditor]. Ctrl+W is the terminal's own kill-word, not an approximation of it.)
        // A BLIND remote field (RustDesk, VNC, TYPE_NULL) is not a shell: Ctrl+W there closes the
        // remote window or tab. Ctrl+Backspace is the GUI word-delete, and it is the same key
        // this function already falls back to when an editor exposes no text (2026-10-13).
        if (inTermux && TerminalUtils.editorKind(editorInfo, config.custom_terminal_packages) ==
            TerminalUtils.EditorKind.REMOTE
        ) {
            vlog { "DELETE_LAST_WORD: Ctrl+Backspace for a blind remote field" }
            keyeventhandler.send_key_down_up(
                KeyEvent.KEYCODE_DEL,
                KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            )
            endTerminalTypedWord()
            return
        }
        if (inTermux) {
            vlog { "DELETE_LAST_WORD: Using Ctrl+W (^W) for Termux" }
            // Send Ctrl+W which is the standard terminal "delete word backward" sequence
            keyeventhandler.send_key_down_up(
                KeyEvent.KEYCODE_W,
                KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            )
            // Ctrl+W removed whatever word the shell had; the tracked word is gone with it.
            endTerminalTypedWord()
            return
        }

        // First, try to delete the last auto-inserted word if it exists
        val lastAutoInserted = contextTracker.getLastAutoInsertedWord()
        if (!lastAutoInserted.isNullOrEmpty()) {
            vlog { "DELETE_LAST_WORD: Deleting auto-inserted word: '$lastAutoInserted'" }

            // Get text before cursor to verify
            val textBefore = ic.getTextBeforeCursor(100, 0)
            if (textBefore != null) {
                val beforeStr = textBefore.toString()

                // Check if the last auto-inserted word is actually at the end
                // Account for trailing space that swipe words have
                val hasTrailingSpace = beforeStr.endsWith(" ")
                val lastWord = if (hasTrailingSpace) {
                    beforeStr.substring(0, beforeStr.length - 1).trim()
                } else {
                    beforeStr.trim()
                }

                // Find last word in the text
                val lastSpaceIdx = lastWord.lastIndexOf(' ')
                val actualLastWord = if (lastSpaceIdx >= 0) {
                    lastWord.substring(lastSpaceIdx + 1)
                } else {
                    lastWord
                }

                // Verify this matches our tracked word (case-insensitive to be safe)
                if (actualLastWord.equals(lastAutoInserted, ignoreCase = true)) {
                    // Delete the word + trailing space if present
                    var deleteCount = lastAutoInserted.length
                    if (hasTrailingSpace) deleteCount += 1

                    ic.deleteSurroundingText(deleteCount, 0)
                    vlog { "DELETE_LAST_WORD: Deleted $deleteCount characters" }

                    // W2: deleting the just-inserted word rejects it, exactly like the
                    // backspace swipe-undo — roll its learn back.
                    rollbackRejectedWord(lastAutoInserted)
                    noteSwipeUndone(lastAutoInserted, ic)

                    // Clear tracking
                    contextTracker.clearLastAutoInsertedWord()
                    contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)
                    return
                }
            }

            // If verification failed, fall through to delete last word generically
            vlog { "DELETE_LAST_WORD: Auto-inserted word verification failed, using generic delete" }
        }

        // Text with key=value pairs (a link's query or not) loses exactly one pair
        // ([UrlQueryDelete], maintainer requests 2026-11-22), not a 50-character slice of a link.
        if (config.delete_word_url_pairs && EditorUrlQueryDelete.apply(ic)) {
            vlog { "DELETE_LAST_WORD: removed one URL query pair" }
            contextTracker.clearLastAutoInsertedWord()
            contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)
            return
        }

        // Fallback: Delete the last word before cursor (generic approach)
        val textBefore = ic.getTextBeforeCursor(100, 0)
        if (textBefore.isNullOrEmpty()) {
            vlog { "DELETE_LAST_WORD: No text before cursor, falling back to Ctrl+Backspace" }
            keyeventhandler.send_key_down_up(
                KeyEvent.KEYCODE_DEL,
                KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            )
            return
        }

        val beforeStr = textBefore.toString()
        var cursorPos = beforeStr.length

        // Skip trailing whitespace
        while (cursorPos > 0 && beforeStr[cursorPos - 1].isWhitespace()) {
            cursorPos--
        }

        if (cursorPos == 0) {
            vlog { "DELETE_LAST_WORD: Only whitespace before cursor" }
            return
        }

        // Find the start of the last word
        var wordStart = cursorPos
        while (wordStart > 0 && !beforeStr[wordStart - 1].isWhitespace()) {
            wordStart--
        }

        // Calculate delete count (word + any trailing spaces we skipped)
        var deleteCount = beforeStr.length - wordStart

        // Safety check: don't delete more than 50 characters at once
        if (deleteCount > 50) {
            vlog { "DELETE_LAST_WORD: Refusing to delete $deleteCount characters (safety limit)" }
            deleteCount = 50
        }

        vlog { "DELETE_LAST_WORD: Deleting last word (generic), count=$deleteCount" }
        if (!ic.deleteSurroundingText(deleteCount, 0)) {
            vlog { "DELETE_LAST_WORD: deleteSurroundingText failed, falling back to Ctrl+Backspace" }
            keyeventhandler.send_key_down_up(
                KeyEvent.KEYCODE_DEL,
                KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            )
        }

        // Clear tracking
        contextTracker.clearLastAutoInsertedWord()
        contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)
    }

    /**
     * Augment predictions with possessive forms.
     *
     * OPTIMIZATION v5 (perftodos5.md): Generate possessives dynamically instead of storing 1700+ entries.
     * For each top prediction (limit to first 3-5), generate possessive form if applicable.
     *
     * @param predictions List of predictions to augment (modified in-place)
     * @param scores List of scores corresponding to predictions (modified in-place)
     * @param languages CK-150-024 — per-word source languages parallel to [predictions] for a
     *   dual-language slate, gating each word individually via [shouldAugmentPossessiveAt]. Null
     *   means the caller already applied the language-wide gate and every word is eligible.
     */
    private fun augmentPredictionsWithPossessives(
        predictions: MutableList<String>,
        scores: MutableList<Int>,
        languages: List<String>?
    ) {
        // Top-3 window, dedupe and scoring live in the pure companion core (pinned by
        // ContractionOverlayTest together with the swipe overlay's possessive splice).
        val additions = possessiveAdditions(predictions, scores, languages) {
            contractionManager.generatePossessive(it)
        }

        // Add possessives to the end of predictions list
        if (additions.isNotEmpty()) {
            for ((possessive, score) in additions) {
                predictions.add(possessive)
                scores.add(score)
            }

            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                Log.d(TAG, "Added ${additions.size} possessive forms to predictions")
            }
        }
    }
}
