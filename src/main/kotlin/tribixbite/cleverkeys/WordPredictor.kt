package tribixbite.cleverkeys

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import tribixbite.cleverkeys.autocorrect.ApostropheContractionRoute
import tribixbite.cleverkeys.autocorrect.AutocorrectRanking
import tribixbite.cleverkeys.autocorrect.AutocorrectTuning
import tribixbite.cleverkeys.autocorrect.ChannelCandidate
import tribixbite.cleverkeys.autocorrect.ChannelEditCost
import tribixbite.cleverkeys.autocorrect.ChannelRanker
import tribixbite.cleverkeys.autocorrect.ChannelWeights
import tribixbite.cleverkeys.autocorrect.CorrectionGate
import tribixbite.cleverkeys.autocorrect.CorrectionLanguages
import tribixbite.cleverkeys.autocorrect.CorrectionSource
import tribixbite.cleverkeys.autocorrect.CorrectionTargets
import tribixbite.cleverkeys.autocorrect.WordOrigins
import tribixbite.cleverkeys.autocorrect.FrequencyFloor
import tribixbite.cleverkeys.autocorrect.FuzzyPrefixMatcher
import tribixbite.cleverkeys.autocorrect.isDoubleReduction
import tribixbite.cleverkeys.autocorrect.UnfinishedWordMode
import tribixbite.cleverkeys.autocorrect.KeyAdjacency
import tribixbite.cleverkeys.autocorrect.Morphology
import tribixbite.cleverkeys.swipe.SwipeContextRescorer
import tribixbite.cleverkeys.swipe.SwipeContractionPolicy
import tribixbite.cleverkeys.contextaware.ContextModel
import tribixbite.cleverkeys.langpack.LanguagePackManager
import tribixbite.cleverkeys.personalization.PersonalizationEngine
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.ln1p
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Word prediction engine that matches swipe patterns to dictionary words
 */
class WordPredictor : Predictor {
    companion object {
        private const val TAG = "WordPredictor"
        private const val MAX_PREDICTIONS_TYPING = 5
        private const val MAX_PREDICTIONS_SWIPE = 10

        /**
         * Frequency rank given to a contraction alias key that is NOT itself a word of the
         * secondary dictionary (`NormalizedPrefixIndex` ranks run 0 = most common …
         * 255 = least).
         *
         * 254 is the floor above "absent". The secondary path scores a hit as
         * `((255 - rank) * 4000) + 1000`, so this yields 5,000 — the same anchor
         * [loadPrimaryContractionKeys] already gives a new alias in the primary dictionary,
         * and the bottom of the range real dictionary words occupy. An alias is therefore
         * REACHABLE by prefix search but can never outrank a real word of the language.
         */
        private const val CONTRACTION_ALIAS_RANK = 254

        /**
         * One custom or Android user-dictionary word of the SECONDARY language into its index.
         * [frequency] is on the 1..255 user scale (UserWordFrequency); the index wants a RANK
         * (0 = most common), so 255 − stored maps the add-word default (255) to rank 0 (Wave U2:
         * the old `255 − freq/4000` assumed a ~1M scale and sent every value to rank ~255).
         */
        internal fun addSecondaryUserWord(index: NormalizedPrefixIndex, word: String, frequency: Int) {
            index.addWord(word, max(0, min(255, 255 - frequency.coerceIn(1, 255))))
        }

        /**
         * One apostrophe-free contraction / elision key (`cest`, `lacqua`) of the SECONDARY
         * language into its index, so prefix search reaches it and the combined dictionary knows
         * `c'est` through it (the primary's keys go into its map, `loadContractionKeysIntoMaps`).
         * Two rules, both load-bearing since the 2026-08-17 restore took the French/Italian files
         * from ~100 curated aliases to 18k/21k: SKIP a key the index already holds (every English
         * alias `dont`, `cant` is itself a dictionary entry: its real frequency stays, no
         * duplicate canonical), and add a NEW key at the RANK FLOOR, never as a common word (they
         * are mostly productive elisions; at the old rank 50 all 21k of them scored above nearly
         * every real word). Findable, never preferred, as [CtcContractionKeys] does on the swipe side.
         *
         * TODO(2026-11-30): "holds" is by accent-free group, so a key whose accent-free form already
         * names another spelling (an elision colliding with an accented twin) is not added, and the
         * combined dictionary does not know that one elision in the secondary. Not seen in the
         * shipped fr/it files' rows the matrix test samples; an exact-canonical check would add a
         * rank-floor twin to the slate.
         */
        internal fun addSecondaryContractionKey(index: NormalizedPrefixIndex, withoutApostrophe: String) {
            val normalized = index.normalizeKey(withoutApostrophe)
            if (normalized.isNotEmpty() && !index.contains(normalized)) {
                index.addWord(withoutApostrophe, CONTRACTION_ALIAS_RANK)
            }
        }

        /**
         * Autocorrect step 1's secondary-word margin, in byte-rank steps: a word of the secondary
         * language is kept as typed unless the primary correction is more than this many steps
         * more common ([secondaryWordYields]). [Int.MAX_VALUE] = always kept (the behaviour since
         * `aa9b57ba`). Chosen by docs/eval/2026-11-26-secondary-bypass-gate.md.
         */
        internal const val SECONDARY_BYPASS_MARGIN_STEPS = Int.MAX_VALUE

        /**
         * Autocorrect step 1.1's bound (multilingual lookup audit A.2, 2026-11-30), in byte-rank
         * steps, for a primary correction ONE edit from the typed word (a substitution, insertion,
         * deletion or adjacent swap: `thes`/`the`, `spe`/`sep`, `hor`/`for`): the secondary
         * language's accent twin yields when that correction is more common than the twin by more
         * than this ([secondaryWordYields]). 0 = the twin must be at least as common. Unbounded
         * (the step's first version, 90fe2306d) it rewrote any accent-free spelling of a rare
         * secondary word one edit from a common English one: en+fr `thes` → `thés`, `spe` →
         * `spé`, en+de `hor` → `hör`, en+it `ando` → `andò` (7,845 such keys for en+fr, 280 of
         * them one edit from an English word of rank ≤ 110). The r35 twins lead widely: `très` fr
         * 59 vs `trees` en 115, `también` es 60 vs `ambien` en 189.
         */
        internal const val SECONDARY_ACCENT_TWIN_MARGIN_STEPS = 0

        /**
         * Step 1.1's bound for a primary correction further than one edit away: it must outrank
         * the twin by more than this. en+fr `fenetre` → `centre` (two edits, en rank 105 vs
         * `fenêtre` fr 120) is no reason to drop `fenêtre`; 64 = a quarter of the scale, the gap
         * the cross-language overlap measurement uses to call a shared word one language's.
         */
        internal const val SECONDARY_ACCENT_TWIN_FAR_MARGIN_STEPS = 64

        /**
         * [a] and [b] differ by exactly one edit: one substitution, one insertion or deletion, or
         * one swap of two adjacent letters (Damerau; `spe`/`sep`). Equal strings are not one edit.
         */
        internal fun isOneEditApart(a: String, b: String): Boolean {
            if (a == b) return false
            val la = a.length
            val lb = b.length
            if (la == lb) {
                val diffs = a.indices.filter { a[it] != b[it] }
                return diffs.size == 1 ||
                    (diffs.size == 2 && diffs[1] == diffs[0] + 1 && a[diffs[0]] == b[diffs[1]] && a[diffs[1]] == b[diffs[0]])
            }
            if (kotlin.math.abs(la - lb) != 1) return false
            val (short, long) = if (la < lb) a to b else b to a
            var i = 0
            while (i < short.length && short[i] == long[i]) i++
            return short.substring(i) == long.substring(i + 1)
        }

        /**
         * [ngramLanguageOf]'s rank margin (audit A.3): a word both lists hold belongs to the one
         * that ranks it this many byte steps more common ([ContextModel.rankedMembership]). With
         * 64 the shared en/fr surfaces sort into 249 English, 837 French and 10,769 undecided.
         */
        internal const val PAIR_LANGUAGE_MARGIN_STEPS = 64

        /**
         * [disabled] (one language's `disabled_words_<lang>` set) lowercased, less the words of
         * that language's `custom_words_<lang>` JSON: a word added back as a custom word wins, as
         * [isWordDisabled] lets the primary language's do. Unreadable JSON leaves every disabled
         * word in.
         */
        internal fun secondaryDisabledSet(disabled: Set<String>, customWordsJson: String): Set<String> {
            if (disabled.isEmpty()) return emptySet()
            val custom = try {
                JSONObject(customWordsJson).keys().asSequence().mapTo(HashSet()) { it.lowercase() }
            } catch (e: JSONException) {
                emptySet<String>()
            }
            return disabled.mapTo(HashSet()) { it.lowercase() } - custom
        }

        // ── Autocorrect tuning constants ────────────────────────────
        // Used by the dual-gate scoring in `autoCorrect`. Constants
        // (not config knobs) because they're calibration values that
        // should NOT need per-user tuning — exposing them as config
        // would tempt users into breaking the gate semantics.

        /**
         * Same-length minimum-exact-match-ratio gate. At least half the
         * positions must literally match before we'll consider the
         * candidate, regardless of how adjacency-flattering the
         * substitutions look. Without this, every same-length word
         * scores 0.5+ via adjacency-similarity alone and the frequency
         * tiebreaker picks common-but-unrelated words (`questin →
         * without`).
         */
        internal const val MIN_SAME_LENGTH_EXACT_RATIO = 0.50f

        /**
         * Absolute cap on substituted positions for a same-length
         * correction candidate. Complements [MIN_SAME_LENGTH_EXACT_RATIO]:
         * the ratio gate scales with length (50% → ⌊L/2⌋ allowed subs), so
         * for a 7-letter word it still admits THREE wrong keys. That let
         * `broight` "correct" to `thought` (4/7 match, 3 subs `b→t r→h i→u`)
         * which then beat the real target `brought` (6/7 match, single
         * adjacent `i→u` typo) purely on a higher frequency inside
         * [SCORE_TIEBREAK_GAP].
         *
         * A correction that changes 3+ keys of a word is rarely a
         * fat-finger fix and is dangerous to apply silently. Capping at 2
         * substitutions removes those structurally-poor candidates BEFORE
         * the score/frequency tiebreaker, so the deliberate
         * frequency-breaks-near-ties behavior (`questin → question` over
         * `quentin`) is preserved while `broight → brought` is restored.
         * Binds only for length ≥ 6; shorter words remain governed by the
         * ratio gate.
         *
         * Verified accept: `broight → brought` (1 sub), `tge → the` (1),
         *   `donr → dont` (1), `thoight → thought` (1).
         * Verified reject: `broight → thought` (3 subs), `delight`/`troughs`
         *   (3 subs each) — all drop out, brought wins on score.
         */
        internal const val MAX_SAME_LENGTH_SUBSTITUTIONS = 2

        /**
         * Length-diff edit-distance budget — caps allowed substitution
         * cost ABOVE the literal length difference. Each insertion or
         * deletion costs 1.0 in our weighted Levenshtein; adjacent-key
         * substitutions cost ~0.137; distant subs cost up to 1.0.
         *
         * Calibrated through three iterations against the ew-cli dictionary:
         *   - 2.0 was way too loose (let unrelated `something` through)
         *   - 1.0 was still too loose (let `season` through at ed ≈ 2.95
         *     for `wuestion → season` lengthDiff=2 case)
         *   - 0.5 is tight enough: only adjacent-key subs fit beyond the
         *     length diff, so unrelated 2-length-diff candidates (which
         *     inevitably need ≥ 1 mid/distant sub in their best alignment)
         *     get rejected, while legitimate single-char-insertion typos
         *     (`questin → question`, ed=1.0) clear `1 + 0.5 = 1.5`.
         *
         * Verified accept:
         *   - `questin → question` (lenDiff=1, ed=1.0): 1.0 ≤ 1.5 ✓
         *   - `quuestion → question` (lenDiff=1, ed=1.0): 1.0 ≤ 1.5 ✓
         *
         * Verified reject:
         *   - `wuestion → season` (lenDiff=2, ed≈2.95): 2.95 > 2.5 ✗
         *   - `wuestion → wuthering` (lenDiff=1, ed≈2.79): 2.79 > 1.5 ✗
         *   - `wuestion → something` (lenDiff=1, ed≈2.71): 2.71 > 1.5 ✗
         */
        internal const val LENGTH_DIFF_ED_BUDGET = 0.5f

        // NOTE (2026-07-04): the old ALIAS_SCORE_BONUS (+0.15 to alias-key
        // candidates) is GONE. As a score bump it could beat candidates up to
        // 0.15 STRONGER than the alias — the very thing its own doc said it
        // shouldn't do ("thier" → "this'd" instead of "their"). Alias
        // preference is now a RULE in the tiebreaker: within the gap band an
        // alias wins against a non-alias only at equal-or-better RAW score.

        /**
         * Score-difference threshold for score-vs-frequency tiebreaker.
         * When two candidates differ by MORE than this in raw score, the
         * higher-scoring one wins regardless of frequency. When the gap is
         * within this band, structural rules (alias privilege, transposition
         * beats 2-sub) and then frequency decide.
         *
         * Why hybrid: same-length multi-substitution candidates have an
         * asymmetric scoring advantage over lengthDiff=1 candidates. A
         * user typing `quuestion` almost certainly meant `question`
         * (one extra letter, ed=1) not `quotation` (three subs, score
         * 0.938 vs 0.889 — tantalizingly close by score, semantically
         * miles apart). Pure score-primary picks `quotation`; pure
         * freq-primary picks `quentin` for `questin`. The 0.10 gap
         * threshold separates "clearly better" from "noise" — picks
         * `question` correctly via the freq fallback.
         *
         * Calibrated against (sim, 26/29 on the 98k dictionary, 2026-07-04):
         *   - `donr → don't` (dont/done raw-tied 0.972) → alias privilege
         *   - `thier → their` (transposition 0.97 > alias thisd 0.95) → raw
         *   - `thsi → this` (transposition beats 2-sub `that` in-band)
         *   - `tge → the` (gap 0.149 vs `weve`) → score wins (the)
         *   - `tfe → the` (gap 0.037 vs `tfw`) → freq wins (the)
         *   - `quuestion → question` (gap 0.049 vs `quotation`) → freq wins
         *   - `questin → question` (gap 0.052 vs `quentin`) → freq wins
         */
        internal const val SCORE_TIEBREAK_GAP = 0.10f

        // A "neighbour-key substitution beats a distant one" band rule was evaluated and kept
        // off (`docs/eval/2026-10-12-neighbour-substitution-tiebreak.md` §2: real distant
        // one-letter misspellings outnumber the neighbour slips it fixes); the setting and the
        // rule were deleted on 2026-10-26 (the default channel ranking makes it unnecessary).

        /**
         * Length-normalized score penalty for an adjacent-transposition
         * (Damerau) match in the same-length path: score = 1 − penalty/len.
         * Calibrated (0.25 → 0.15, 2026-07-04) so a transposition ranks
         * BETWEEN a single adjacent-key substitution and a 2-substitution
         * candidate — where one swap operation structurally belongs:
         *   "teh"→"the" 0.950 vs "ten" (1 sub) 0.959 → in-band, freq → the ✓
         *   "thier"→"their" 0.970 vs "thisd" (2 subs) 0.950 → raw win ✓
         * Verified accept: teh→the, hte→the, becuase→because, recieve→receive,
         * thsi→this, waht→what, taht→that, jsut→just, liek→like, onyl→only.
         * Note: transposition detection is positional, not keyboard-aware — a swap of
         * physically distant keys scores the same 1−0.15/len, and in rare short-word
         * cases a 1-substitution alias candidate at equal-or-better raw score can win
         * via alias privilege (e.g. hypothetical dnot→snot vs don't); accepted as an
         * edge (2026-07-13 review H4).
         */
        internal const val TRANSPOSITION_PENALTY = 0.15f

        /**
         * Step 1.45 (DD-M) margin, in steps of `maxFreq / 255` (on the shipped
         * `en_enhanced.bin`, one step ≈ one rank: 3,921.6 vs 3,900): a re-inserted
         * doubled letter ("helo" → "hello") beats the sweep's word only when it is at
         * most this many steps rarer. Tuned once on GitHub Typo Corpus DEV commits +
         * half of a synthetic adjacent-slip control, gated on the held-out half, ON THE
         * DEVICE DICTIONARY (docs/eval/2026-10-11-dropped-double-margin.md §5; the
         * earlier M = 32 was tuned on a JSON-derived scale the device never loads).
         * 64 keeps see/very/one/many/from/the against seed/berry/knee/nanny/groom/ghee
         * (66–191 steps) and gives hello over help (39 steps). The nearest, see/seed,
         * is only 2 steps outside the margin.
         */
        internal const val DROPPED_DOUBLE_MARGIN_STEPS = 64
        private const val MAX_EDIT_DISTANCE = 2
        private const val MAX_RECENT_WORDS = 20 // Keep last 20 words for language detection

        /** Detection windows of new words that return next-word to the primary below the sensitivity. */
        internal const val WEAK_RETURN_RUNS = 2

        /** Words [detectionWords] needs before Auto-Detect runs, and between two weak runs. */
        internal const val DETECTION_MIN_WORDS = 5

        /**
         * The most recent words Auto-Detect scores: the old learn-window cap. The detector's
         * common-word score grows with the number of words, so a shorter window would lower every
         * score against the user's sensitivity (8 words never cleared 0.6 on a Spanish sentence).
         */
        internal const val DETECTION_WINDOW = 20
        private const val PREFIX_INDEX_MAX_LENGTH = 3 // Index prefixes up to 3 chars

        // ── Prefix-score constants (calculatePrefixScore) ──────────────
        /** Prefix score of a word typed in full. */
        internal const val DIRECT_MATCH_PREFIX_SCORE = 1000
        /** Base prefix score of a completion of the typed prefix. */
        private const val COMPLETION_BASE_PREFIX_SCORE = 800
        /** Per typed letter bonus for a completion (a longer prefix is more specific). */
        private const val COMPLETION_PREFIX_BONUS_PER_CHAR = 50
        /** Completions longer than this many letters pay [COMPLETION_LENGTH_PENALTY_PER_CHAR]. */
        private const val COMPLETION_FREE_LENGTH = 6
        private const val COMPLETION_LENGTH_PENALTY_PER_CHAR = 10

        /**
         * Prefix score of a completion of [wordLength] letters for a typed prefix of
         * [typedLength] letters — the shared completion formula of [calculatePrefixScore]
         * and the fuzzy candidates (which score as the completion of the prefix they were
         * corrected to, then pay [fuzzyPrefixScore]'s penalty).
         */
        internal fun completionPrefixScore(wordLength: Int, typedLength: Int): Int =
            COMPLETION_BASE_PREFIX_SCORE + typedLength * COMPLETION_PREFIX_BONUS_PER_CHAR -
                max(0, (wordLength - COMPLETION_FREE_LENGTH) * COMPLETION_LENGTH_PENALTY_PER_CHAR)

        // ── Typo-tolerant bar candidates (2026-09-26 user report: "pka" → "play") ──

        /**
         * Fraction of the prefix score a fuzzy candidate loses per unit of
         * [FuzzyPrefixMatcher] cost: 25% per full edit, so a neighbouring-key slip
         * (cost 0.5) costs 12.5% and a swap (0.6) 15%. Because the penalty multiplies the
         * SAME prefix score an exact match of that shape would get, a fuzzy candidate always
         * ranks below an exact candidate of equal length and equal frequency/learning signals —
         * it can only overtake an exact completion that is materially rarer, shorter-scored,
         * or less boosted by context/personalization.
         */
        internal const val FUZZY_PENALTY_PER_EDIT = 0.25f

        /**
         * Fuzzy prefix score for a candidate reached at [cost]: [basePrefixScore] (what the
         * word would score if the user had typed the corrected prefix/word) reduced by
         * [FUZZY_PENALTY_PER_EDIT] per unit of cost, never below 1.
         */
        internal fun fuzzyPrefixScore(basePrefixScore: Int, cost: Float): Int =
            (basePrefixScore * (1f - FUZZY_PENALTY_PER_EDIT * cost)).roundToInt().coerceAtLeast(1)

        /**
         * Exact results are "strong" — and the fuzzy search is skipped — when the bar is
         * already full of exact completions AND the best of them is at least as frequent as
         * the word at this fraction of the dictionary's frequency ranking (top 5%: ≈4.9k of
         * the 98k English words, e.g. `play`, `question`; `thwart` is not). Rank-based, not
         * value-based, because the frequency SCALE differs by loader (binary 5.5k–1M, JSON
         * fallback 100–10k) and contraction aliases sit at a 5,000 floor that would skew a min/max span.
         */
        private const val FUZZY_STRONG_EXACT_TOP_FRACTION = 0.05f

        /**
         * Most fuzzy matches that go through full unified scoring. The matcher can return
         * thousands (a bucket like `pa*` at one deletion); they are pre-ranked by the
         * context-free part of the score (penalized prefix score × frequency factor) and only
         * this many are fully scored with context/adaptation/personalization — 10× the bar,
         * so the learned signals still reorder a deep pool.
         */
        private const val FUZZY_SCORING_POOL = 48

        /**
         * Bar slots guaranteed to the best typo-tolerant candidates whenever the fuzzy search
         * ran (i.e. the exact results were missing, too few, or all rare). Needed because the
         * unified score's frequency factor is log-compressed (`1 + ln1p(f/100)` is 5.0–10.2
         * across the whole binary-dictionary range), so a bar full of rare exact completions
         * whose frequencies are close to the correction's would otherwise hide the obvious
         * correction. (On the shipped `.bin`, `thw` → `the` already wins on raw score because
         * `thwart` is 176 ranks rarer; the reservation matters when the gap is smaller.) Reserved entries keep their score order: they take the
         * places of the lowest-scoring exact entries, never the lead.
         */
        internal const val FUZZY_RESERVED_SLOTS = 2

        // Real English words that also appear as contraction bases in contractions_en.json.
        // These must NOT be autocorrected (e.g., "well" should stay "well", not become "we'll").
        // Excludes "hes"/"shes"/"intl" which are NOT real words despite appearing in pairings data.
        // dart/sharia/shias/shiism/secy (2026-11-25, Saga r16: typed `dart` + space committed
        // `d'art`): PAIRED in the English base because the bare form is the word people mean;
        // contractions_en.json (generated) keeps the rows, so the alias must be skipped here.
        // `lets` stays OUT on purpose: typed `lets` + space still commits `let's`.
        // Pinned by BundledContractionDataTest (source scan) and AutoCorrectEndToEndTest.
        private val REAL_WORD_CONTRACTION_BASES = setOf(
            "well", "were", "hell", "shed", "shell", "wed",
            "editors", "girls", "readers", "states", "whore",
            "dart", "sharia", "shias", "shiism", "secy"
        )

        // Static flag to signal all WordPredictor instances need to reload custom/user/disabled words
        @Volatile
        private var needsReload = false

        /**
         * Signal all WordPredictor instances to reload custom/user/disabled words on next prediction
         * Called by Dictionary Manager when user makes changes
         */
        @JvmStatic
        fun signalReloadNeeded() {
            needsReload = true
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Reload signal set - all instances will reload on next prediction")
        }

        /**
         * Every spelling of [word] with one or more of its `ss` read as `ß`, [word] excluded
         * (`strasse` → `straße`; `schlossstrasse` reads its overlapping pairs both ways). The
         * same readings `scripts/sharp_s.py` builds the German list from.
         *
         * A run of n `s` has Fib(n + 1) readings, so the count is computed first and a word with
         * more than [MAX_SHARP_S_READINGS] spellings (its own included) has none: 25 `s` would
         * build 121,392 strings and about 35 ran the keyboard out of memory (pre-tag review
         * 2026-11-25 B1). Real words stay far below the cap (`schlossstrasse` has 6).
         */
        internal fun sharpSReadings(word: String): List<String> {
            if (!word.contains("ss")) return emptyList()
            if (sharpSSpellingCount(word) > MAX_SHARP_S_READINGS) return emptyList()
            val out = LinkedHashSet<String>()
            fun walk(i: Int, acc: StringBuilder) {
                if (i >= word.length) {
                    out.add(acc.toString())
                    return
                }
                if (word.startsWith("ss", i)) {
                    acc.append('ß')
                    walk(i + 2, acc)
                    acc.setLength(acc.length - 1)
                }
                acc.append(word[i])
                walk(i + 1, acc)
                acc.setLength(acc.length - 1)
            }
            walk(0, StringBuilder(word.length))
            out.remove(word)
            return out.toList()
        }

        /**
         * Upper bound on the spellings [sharpSReadings] may enumerate, the typed word included.
         * 64 covers six independent `ss` pairs; German words have at most three.
         */
        internal const val MAX_SHARP_S_READINGS = 64

        /**
         * How many spellings [sharpSReadings] would visit for [word], its own included, without
         * building them: the product over its runs of `s` of Fib(run + 1) (each `ss` of a run is
         * read as `ß` or not, and two chosen pairs never overlap). Stops counting past the cap.
         */
        private fun sharpSSpellingCount(word: String): Long {
            var total = 1L
            var i = 0
            while (i < word.length) {
                if (word[i] != 's') { i++; continue }
                var run = 0
                while (i < word.length && word[i] == 's') { run++; i++ }
                // Fib(run + 1) with Fib(1) = Fib(2) = 1: a run of 1 has one reading, 2 has two.
                var a = 1L
                var b = 1L
                repeat(run - 1) {
                    val next = a + b
                    a = b
                    b = next
                }
                total *= b
                if (total > MAX_SHARP_S_READINGS) return total
            }
            return total
        }
    }

    // OPTIMIZATION v4 (perftodos4.md): Use AtomicReference for lock-free atomic map swapping
    // Allows O(1) atomic swap instead of O(n) putAll() on main thread during async loading
    private val dictionary: AtomicReference<MutableMap<String, Int>> = AtomicReference(mutableMapOf())
    private val prefixIndex: AtomicReference<MutableMap<String, MutableSet<String>>> = AtomicReference(mutableMapOf())

    // Cached max dictionary frequency, used to scale the autocorrect frequency
    // floor (see FrequencyFloor). Recomputed lazily whenever the dictionary size
    // changes — covers initial load, language switch, and custom-word additions
    // without hooking every mutation site. Value changes that don't alter size
    // (e.g. DictionaryWord.enabled toggles) don't affect frequencies, so a
    // size-keyed cache is sufficient.
    @Volatile private var cachedMaxFreq: Int = 0
    @Volatile private var cachedMaxFreqForSize: Int = -1

    /**
     * Length → first character → words index for the autocorrect sweep (fork optimization,
     * 2026-08-30; ported onto upstream's rewrite). `gatedCandidates` only visits the length
     * band allowed by `autocorrect_max_length_diff`, so a 300k-word Italian pack no longer
     * pays a full-dictionary scan per correction: the same candidate set is scored, but the
     * unrelated lengths are never visited.
     *
     * Invalidation is explicit at every dictionary mutation site AND guarded by the map's
     * identity + size, because a replaced map of the same size must not serve the old index.
     * The map is held weakly (same reason as [halfSpaceVariants]) so a retired service cannot
     * pin an old dictionary through this cache.
     */
    @Volatile private var autocorrectBuckets: Map<Int, Map<Char, List<String>>>? = null
    @Volatile private var autocorrectBucketsDict: java.lang.ref.WeakReference<Map<String, Int>>? = null
    @Volatile private var autocorrectBucketsSize: Int = -1
    @Volatile private var autocorrectBucketsGeneration: Long = 0L
    private var autocorrectBucketsLock: Any? = Any()

    private fun invalidateAutocorrectBuckets() {
        autocorrectBucketsGeneration++
        autocorrectBuckets = null
        autocorrectBucketsDict = null
        autocorrectBucketsSize = -1
    }

    /**
     * The sweep index for [dict], rebuilt lazily after an invalidation or a map swap.
     * Returns null for an Objenesis-built test instance whose field initializers never ran;
     * callers then fall back to the legacy full-dictionary walk.
     */
    private fun autocorrectBucketsFor(dict: Map<String, Int>): Map<Int, Map<Char, List<String>>>? {
        // Same terminal-state rule as the other lazy caches: a retired service answers but
        // must not rebuild a 300k-word index it can never use again.
        if (closed) return null
        val generation = autocorrectBucketsGeneration
        val cached = autocorrectBuckets
        if (cached != null &&
            autocorrectBucketsGeneration == generation &&
            autocorrectBucketsDict?.get() === dict &&
            autocorrectBucketsSize == dict.size
        ) return cached

        val lock = autocorrectBucketsLock ?: return null
        synchronized(lock) {
            val lockedGeneration = autocorrectBucketsGeneration
            autocorrectBuckets?.let { current ->
                if (autocorrectBucketsGeneration == lockedGeneration &&
                    autocorrectBucketsDict?.get() === dict &&
                    autocorrectBucketsSize == dict.size
                ) {
                    return current
                }
            }
            val byLength = HashMap<Int, MutableMap<Char, MutableList<String>>>()
            for (word in dict.keys) {
                if (word.isEmpty()) continue
                byLength.getOrPut(word.length) { LinkedHashMap() }
                    .getOrPut(word[0]) { ArrayList() }
                    .add(word)
            }
            // A dictionary mutation during the build retires this generation. Do not publish
            // the stale index: the next sweep rebuilds from the new word set.
            if (lockedGeneration != autocorrectBucketsGeneration) return null
            autocorrectBuckets = byLength
            autocorrectBucketsDict = java.lang.ref.WeakReference(dict)
            autocorrectBucketsSize = dict.size
            return byLength
        }
    }

    // Persian half-space spellings of the CURRENT dictionary (decision (d), 2026-10-23), rebuilt
    // when the dictionary map or its size changes — see [halfSpaceVariantsFor]. Nullable so an
    // Objenesis-built test instance starts empty. The map is only an identity key, held WEAKLY
    // (2026-11-26 memory analysis, defect 1): a strong key kept a replaced dictionary (4.62 MiB
    // of English) alive after a reload, and after [shutdown] in a framework-retained service.
    @Volatile private var halfSpaceVariants: HalfSpaceVariants? = null
    @Volatile private var halfSpaceVariantsDict: java.lang.ref.WeakReference<Map<String, Int>>? = null
    @Volatile private var halfSpaceVariantsForSize: Int = -1
    private var bigramModel: BigramModel? = BigramModel.getInstance(null)
    private var contextModel: ContextModel? = null // Phase 7.1: Dynamic N-gram model
    private var personalizationEngine: PersonalizationEngine? = null // Phase 7.2: Personalized learning
    // C-8 (2026-09-06 audit): the PersonalizedScorer field that used to sit here was
    // assigned in setContext and never read — the real scoring path queries
    // personalizationEngine directly in resolveScoreBreakdown. Class deleted.
    // Auto-Detect's one detector. Audit B2 (2026-11-26): the MultiLanguageManager branch beside it
    // was never built in production (PredictionCoordinator calls setContext before setConfig, so
    // enable_multilang read as false) and is deleted with its class.
    private var languageDetector: LanguageDetector? = LanguageDetector()
    /**
     * The NEXT-WORD language: the bigram tables, the static continuations, the learned context
     * model and the learn receipts. [setLanguage] sets it with the dictionary; an Auto-Detect
     * switch ([switchNextWordLanguage]) moves it alone.
     */
    private var currentLanguage: String = "en" // Default to English

    /**
     * The language of the loaded PRIMARY dictionary, which owns the disabled words, the custom /
     * user words, the user-dictionary observer and the lookup fold. Set only by [setLanguage]
     * (every dictionary load calls it). Null until then, and in Objenesis-built test instances,
     * where [dictionaryLanguage] falls back to [currentLanguage].
     *
     * Fable audit 2026-11-26: a detected switch moved this state with the next-word language
     * while the primary dictionary stayed loaded, so German's disabled words replaced English's.
     */
    @Volatile private var dictionaryLanguageOrNull: String? = null
    private val dictionaryLanguage: String get() = dictionaryLanguageOrNull ?: currentLanguage
    private val recentWords: MutableList<String> = mutableListOf() // For language detection

    /**
     * One-slot record of the newest commit fed through the learn funnel: the word, the learn
     * window it was recorded with, and the language store it went to. [rollbackCommittedWord]
     * falls back to it when the window no longer ends with the rejected word — a sentence
     * boundary (`.`, Enter) clears the window, yet the #110 backspace undo still fires for the
     * word before it (review of 59bd4159: swipe "got", ".", backspace ×2 left fix→got and the
     * vocabulary +1 in place). Replaced by every commit, consumed by a rollback, dropped when
     * the window is cleared for a non-sentence reason (field/session/password boundary).
     * Nullable so an Objenesis-allocated test double starts in the correct empty state.
     */
    private var lastRecordedCommit: RecordedCommit? = null

    /**
     * The record [lastRecordedCommit] replaced: the commit before the newest. When the newest is
     * rolled back it becomes the newest record again, so the word before it can be taken back too
     * after a sentence boundary emptied the window (Fable review 2026-11-27, #5: `fix toy.`, then
     * deleting back through `fix` kept fix's +1). Dropped with [lastRecordedCommit].
     */
    private var priorRecordedCommit: RecordedCommit? = null

    /** Drop the learn window and both commit records (no pair may join what came before). */
    private fun dropLearnWindow() {
        recentWords.clear()
        lastRecordedCommit = null
        priorRecordedCommit = null
    }

    /**
     * [language] is the next-word language whose store the commit wrote to; [dictionaryLanguage]
     * the loaded primary dictionary whose lexicon judged learnability. A detected switch moves
     * only the former (2026-11-26), so a rollback after it still targets [language]'s store.
     */
    private class RecordedCommit(
        val word: String, val window: List<String>, val language: String, val dictionaryLanguage: String
    )

    private data class LearningGates(
        val master: Boolean, val context: Boolean, val vocabulary: Boolean,
        val configuredLanguage: String?
    )

    private class ExactLearningCommit(
        val handle: LearningCommit,
        val word: String,
        val windowBefore: List<String>,
        val language: String,
        val gates: LearningGates,
        val fieldAllowed: Boolean,
        val contextOwner: ContextModel?,
        val vocabularyOwner: PersonalizationEngine?,
        val contextReceipt: ContextModel.CommitReceipt?,
        val vocabularyReceipt: tribixbite.cleverkeys.personalization.UserVocabulary.IncrementReceipt?,
        val vocabularyVersion: Long?,
        val vocabularyEnabled: Boolean?
    )

    private var exactLearningCommit: ExactLearningCommit? = null
    private var learningCommitId = 0L
    private var learningEpoch = 0L
    // Config is mutable and often re-supplied as the SAME object: cache values, not its reference.
    private var lastLearningGates: LearningGates? = null

    private fun learningGates(value: Config? = config): LearningGates = LearningGates(
        value?.on_device_learning_enabled ?: false,
        value?.context_aware_predictions_enabled ?: false,
        value?.personalized_learning_enabled ?: false,
        value?.primary_language
    )

    private fun invalidateExactLearningCommit() {
        learningEpoch++
        exactLearningCommit = null
    }

    private fun refreshLearningEpoch(): LearningGates {
        val gates = learningGates()
        if (lastLearningGates != gates) {
            invalidateExactLearningCommit()
            // Fable review 2026-11-27 (#2): the window and the records also belong to the old
            // gates. Learning off, `my pin is`, learning on, `long` stored `pin is long`; and
            // deleting a word committed while learning was off decremented counts it never added.
            dropLearnWindow()
            lastLearningGates = gates
        }
        return gates
    }

    /** Fixed lock order is bigram → trigram → vocabulary; no InputConnection work belongs here. */
    private fun <T> withLearningStoreLocks(gates: LearningGates, fieldAllowed: Boolean, action: () -> T): T {
        val context = contextModel.takeIf { gates.master && gates.context && fieldAllowed }
        val vocabulary = personalizationEngine.takeIf { gates.master && gates.vocabulary && fieldAllowed }
        val underVocabulary = { if (vocabulary == null) action() else synchronized(vocabulary.learningLock(), action) }
        return if (context == null) underVocabulary() else context.withLearningLocks(underVocabulary)
    }

    private var config: Config? = null
    private var adaptationManager: UserAdaptationManager? = null
    private var context: Context? = null // For accessing SharedPreferences for disabled words
    // Cache of disabled words. Volatile: replaced on the main thread by [reloadDisabledWords] and
    // read by the swipe filter and the prediction executor.
    @Volatile private var disabledWords: MutableSet<String> = mutableSetOf()
    // Track custom/user-added words — these override disabled status (Issue #72: Boston bug)
    @Volatile
    private var customAndUserWords: Set<String> = emptySet()
    private var lastReloadTime: Long = 0

    // Issue #72: Track original case of user-added words (proper nouns)
    // Maps lowercase word to original case: "boston" -> "Boston"
    // v1.2.7: Use ConcurrentHashMap for thread-safety (accessed from async loader thread)
    private val userWordOriginalCase: MutableMap<String, String> = java.util.concurrent.ConcurrentHashMap()

    // C-3 (2026-09-06 audit): base-dictionary frequencies SHADOWED by a custom/user word.
    // Custom words overwrite the base entry in the ONE shared dictionary map, so deleting
    // a custom word that spells a bundled word ("hello" added to boost it) used to remove
    // the BASE word from predictions until a full reload. Every insert path that overwrites
    // a non-user entry records the base value here; the observer's removal path restores it
    // instead of removing. Cleared alongside [userWordOriginalCase] on full loads (C-9) but
    // NOT in reloadCustomAndUserWords — a reload runs over the serving map, where the
    // existing entry for an already-custom word is the CUSTOM value, not the base one.
    private val shadowedBaseFrequencies: MutableMap<String, Int> = java.util.concurrent.ConcurrentHashMap()

    // OPTIMIZATION: Async loading state
    @Volatile
    private var isLoadingState: Boolean = false
    private val asyncLoader: AsyncDictionaryLoader = AsyncDictionaryLoader()

    // OPTIMIZATION: UserDictionary and custom words observer
    private var dictionaryObserver: UserDictionaryObserver? = null
    private var observerActive: Boolean = false
    @Volatile private var closed = false

    // Track contraction aliases added to dictionary (e.g., "im" → "i'm", "dont" → "don't")
    // These are in the dictionary for prediction purposes but should still be autocorrected
    @Volatile
    private var contractionAliases: Map<String, String> = emptyMap()

    /**
     * Real words that an IMPORTED pack's uncurated `contractions.json` also files as REPLACE
     * keys (it `luna` -> `l'una`). The alias is NOT installed for them: the word keeps its
     * dictionary slot and the elision is offered as a variant by the bar/overlay
     * ([ContractionManager.packLanguageOf] + `ContractionOverlay`'s `realWord` predicate).
     *
     * Populated only from a pack and only for a non-English language: bundled files are
     * lexicon-classified at generation time (REPLACE/PAIRED split), and English's list
     * legitimately holds `dont`/`cest` spellings that must keep autocorrecting.
     */
    @Volatile
    private var realWordContractionKeys: Set<String> = emptySet()

    /**
     * The typing mappings' cross-language demotions ([ContractionManager], audit A.1). Null until
     * the composition root wires it, and in harnesses that build a predictor alone: every alias
     * of [contractionAliases] then stays REPLACE, as before.
     */
    @Volatile
    private var contractionDemotions: ContractionDemotions? = null

    /**
     * Let the typing mappings veto alias rewrites that collide with another active language: with
     * French primary and English secondary `my` is not `m'y` ([ContractionDemotions]). The ONE
     * contraction authority is [ContractionManager.loadTypingMappings]; this predictor's alias map
     * only supplies the display form of a key that authority still calls REPLACE.
     */
    override fun setContractionDemotions(demotions: ContractionDemotions?) {
        contractionDemotions = demotions
    }

    /**
     * The REPLACE display form for the alias key [key] (`dont` → `don't`), or null when [key] is
     * no alias or the typing mappings demoted it for the active languages (`im` with German
     * active, `my` with English active beside French). Steps 0 and 5 and the sweep's alias flag
     * all read this, so none of them can disagree with the bar.
     */
    private fun replaceAliasFor(key: String): String? {
        // A real word that only an IMPORTED pack files as REPLACE keeps its own spelling
        // (it `luna` -> `l'una`). `isCommonRealWord` checks the protected set first, so a
        // normal alias (`dont`) still rewrites and the user-word guard below is unchanged.
        if (isCommonRealWord(key)) return null
        val target = contractionAliases[key] ?: return null
        @Suppress("UNNECESSARY_SAFE_CALL")
        return if (contractionDemotions?.isDemoted(key) == true) null else target
    }

    // v1.1.93: Secondary language dictionary for bilingual touch typing.
    // Async loads build on the shared worker and publish on main. The blocking loader can
    // still publish off-main; predictions read these fields across threads, so both remain
    // @Volatile — pinned by LangpackStartupOffMainDriftTest.
    @Volatile
    private var secondaryIndex: NormalizedPrefixIndex? = null
    @Volatile
    private var secondaryLanguageCode: String = "none"

    /**
     * The secondary language's disabled words ([secondaryDisabledSet]), published with
     * [secondaryIndex]. Its candidates used to be checked against the primary language's
     * disabled words only, so a word disabled in Dictionary Manager's tab for the secondary
     * language was still offered (Pixel, 2026-11-24).
     */
    @Volatile
    private var secondaryDisabledWords: Set<String> = emptySet()

    /**
     * The primary list's word origins ([WordOrigins], `assets/dictionaries/word_origins_<lang>.tsv`),
     * published with the dictionary. [autoCorrect] corrects only to words whose origin language is
     * active ([correctionTargets]). Nullable: an Objenesis-built test double never ran this
     * initializer, and null reads as [WordOrigins.NONE] (every word native).
     */
    @Volatile
    private var wordOrigins: WordOrigins? = WordOrigins.NONE

    /**
     * The blocked correction targets for the current origin table and language set, rebuilt only
     * by [refreshCorrectionGate] (dictionary load, secondary load/unload, shutdown), never per
     * keystroke. Until a load publishes origins it is [CorrectionGate.OPEN]: absent-until-loaded
     * reads as every word native, so a keystroke never waits on the table. Null only in an
     * Objenesis-built test double (initializer skipped); [currentCorrectionGate] then derives it.
     */
    @Volatile
    private var correctionGate: CorrectionGate? = CorrectionGate.OPEN

    /** The last [correctionTargets] view, reused while its lexicon, gate and user words are the same. */
    @Volatile
    private var correctionTargetsCache: CorrectionTargets? = null

    /**
     * THE combined-dictionary predicate (D2/D5, 2026-11-29) over the LIVE lexicons — see
     * [LearnableWordPolicy] for the definition, the token rules and the table of consumers.
     */
    private val learnableWordPolicy: LearnableWordPolicy
        // Built on first use rather than in an initializer: test doubles that allocate a
        // predictor without running its constructor (Objenesis-backed mocks/spies) would
        // otherwise see a null field. The lambda reads live state, so one instance suffices.
        get() = learnableWordPolicyCache ?: LearnableWordPolicy(isKnownWord = ::isCombinedDictionaryToken)
            .also { learnableWordPolicyCache = it }

    /**
     * One lowercase token of the combined dictionary ([LearnableWordPolicy] applies the apostrophe
     * and hyphen rules around it): the primary lexicon under the existing lookup fold (fa/ckb
     * ArabicScriptFold, review 2026-11-14 M11; `groß` for a list spelling `gross`) or the tracked
     * custom/user-word set, unless disabled in the primary; or one of the secondary lexicon's exact
     * spellings, unless disabled there.
     */
    private fun isCombinedDictionaryToken(w: String): Boolean {
        val key = lookupKey(w)
        val lexicon = liveLexicon()
        val inPrimary = lexicon.containsKey(key) || key in liveUserWords() ||
            ('ß' in key && !lexicon.containsKey(key) && lexicon.containsKey(key.replace("ß", "ss")))
        if (inPrimary && !(disabledWordsOrEmpty().isNotEmpty() && isWordDisabled(key))) return true
        return isInSecondaryLexiconExactly(w) && !isSecondaryWordDisabled(w)
    }

    /**
     * Is [word] in the combined dictionary right now (D2/D5)? The ONE predicate every learn path
     * (write gate) and every reader of learned data (use gate) asks; see [LearnableWordPolicy].
     */
    override fun isInCombinedDictionary(word: String): Boolean = learnableWordPolicy.isKnown(word)

    /**
     * True when [word] is a word of the ACTIVE dictionary (primary lexicon or the user's list),
     * used to decide whether an IMPORTED pack's uncurated REPLACE mapping may take its slot.
     *
     * Deliberately ignores disabled words: a word disabled in Dictionary Manager is not a
     * correction target, but it is still a spelling the user may type, so a pack alias must not
     * silently rewrite it either. The contraction-alias set is excluded here because aliases are
     * in the dictionary only to make them reachable for prediction — they are not words. (A
     * pack key protected at load time is never in that set, so `luna` passes.)
     */
    fun isCommonRealWord(word: String): Boolean {
        if (word.isEmpty()) return false
        val lower = word.lowercase(java.util.Locale.ROOT)
        // Null-tolerant: an Objenesis-allocated test double never ran the field initializers.
        @Suppress("USELESS_ELVIS", "UNNECESSARY_SAFE_CALL")
        val protected = realWordContractionKeys ?: emptySet()
        @Suppress("USELESS_ELVIS", "UNNECESSARY_SAFE_CALL")
        val aliases = contractionAliases ?: emptyMap()
        if (lower in protected) return true
        if (lower in aliases) return false
        return dictionary.get().containsKey(lower) || lower in liveUserWords()
    }

    /**
     * [context] trimmed to its longest tail of combined-dictionary words: the words a learned
     * pair or triple may be keyed on (D2 use gate, next-word and completions). An out-of-dictionary
     * word in the middle cuts the context there, so no learned n-gram through it is read.
     */
    private fun learnedContextOf(context: List<String>): List<String> {
        var start = context.size
        while (start > 0 && isInCombinedDictionary(context[start - 1])) start--
        return if (start == 0) context else context.subList(start, context.size)
    }

    @Volatile
    private var learnableWordPolicyCache: LearnableWordPolicy? = null

    // Null-tolerant reads for the policy: in an Objenesis-allocated test double the field
    // initializers never ran, so these "non-null" fields are null at runtime. An empty
    // lexicon makes the policy fail OPEN (learn as before), which is the safe default.
    @Suppress("UNNECESSARY_SAFE_CALL", "USELESS_ELVIS")
    private fun liveLexicon(): Map<String, Int> = dictionary?.get() ?: emptyMap()

    @Suppress("UNNECESSARY_SAFE_CALL", "USELESS_ELVIS")
    private fun liveUserWords(): Set<String> = customAndUserWords ?: emptySet()

    @Suppress("UNNECESSARY_SAFE_CALL", "USELESS_ELVIS")
    private fun disabledWordsOrEmpty(): Set<String> = disabledWords ?: emptySet()

    /**
     * Set context for accessing disabled words from SharedPreferences
     */
    fun setContext(context: Context) {
        this.context = context
        loadDisabledWords()

        // ARC-010: the shipped static bigram asset for the active language is
        // the next-word cold-start seed. Loaded off the main thread — until it
        // lands, BigramModel serves its hardcoded pairs, so there is no state
        // to wait on. Idempotent per language.
        bigramModel?.loadStaticContinuationsAsync(context, currentLanguage)

        // Phase 7.1: Initialize ContextModel for dynamic N-gram predictions
        // (language-keyed view over the singleton BigramStore — 2026-08-06 persistence fix)
        if (contextModel == null) {
            contextModel = ContextModel(context, currentLanguage).also {
                it.ngramLanguage = ::ngramLanguageOf
                it.ngramLanguages = ::ngramStoreLanguages
            }
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "ContextModel initialized for dynamic N-gram predictions (lang=$currentLanguage)")
        }

        // Phase 7.2: Initialize PersonalizationEngine for personalized learning
        if (personalizationEngine == null) {
            personalizationEngine = PersonalizationEngine(context)
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "PersonalizationEngine initialized for adaptive predictions")
        }

        // TODO(init order): PredictionCoordinator calls setContext before setConfig, so anything
        // built here from [config] sees null/defaults. It kept the MultiLanguageManager (deleted
        // 2026-11-26, audit B2) from ever being built; do not add config-dependent setup here.

        // Initialize dictionary observer for automatic updates
        if (dictionaryObserver == null) {
            dictionaryObserver = UserDictionaryObserver(context).apply {
                setChangeListener(object : UserDictionaryObserver.ChangeListener {
                    override fun onUserDictionaryChanged(addedWords: Map<String, Int>, removedWords: Set<String>) {
                        handleIncrementalUpdate(addedWords, removedWords)
                        // ARC-081/ARC-082: since the platform user dictionary now also feeds the
                        // SWIPE lexicons, a provider change invalidates their memoized trie /
                        // template index too. This listener is the only place the ContentObserver
                        // surfaces, so it owns that trigger; the custom-words half is owned by the
                        // preference seam (PreferenceUIUpdateHandler), and the scheduler coalesces
                        // the two so a single "add word" that writes both costs one rebuild.
                        SwipeRewarmScheduler.requestRewarm()
                    }

                    override fun onCustomWordsChanged(addedOrModified: Map<String, Int>, removed: Set<String>) {
                        handleIncrementalUpdate(addedOrModified, removed)
                    }
                })
            }
        }
    }

    /**
     * Start observing UserDictionary and custom words for changes.
     *
     * OPTIMIZATION: Enables automatic incremental updates without polling.
     * Call this after dictionary is loaded to receive change notifications.
     */
    fun startObservingDictionaryChanges() {
        if (closed) return
        dictionaryObserver?.let {
            if (!observerActive) {
                it.start()
                observerActive = true
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                    Log.d(TAG, "Started observing dictionary changes")
                }
            }
        }
    }

    /**
     * Stop observing dictionary changes.
     * Call this when WordPredictor is no longer needed.
     */
    override fun stopObservingDictionaryChanges() {
        dictionaryObserver?.let {
            if (observerActive) {
                it.stop()
                observerActive = false
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                    Log.d(TAG, "Stopped observing dictionary changes")
                }
            }
        }
    }

    /** Stop owned work before releasing dictionaries; late loader results are discarded. */
    override fun shutdown() {
        if (closed) return
        closed = true
        asyncLoader.close()
        stopObservingDictionaryChanges()
        dictionary.set(mutableMapOf())
        prefixIndex.set(mutableMapOf())
        publishSecondary(null, "none", emptySet())
        isLoadingState = false
        customAndUserWords = emptySet()
        contractionAliases = emptyMap()
        realWordContractionKeys = emptySet()
        wordOrigins = WordOrigins.NONE
        correctionGate = CorrectionGate.OPEN
        correctionTargetsCache = null
        userWordOriginalCase.clear()
        shadowedBaseFrequencies.clear()
        disabledWords = mutableSetOf()
        // Every lazily built lookup cache (2026-11-26 memory analysis, defect 1). The framework can
        // keep a retired service — and through its SuggestionHandler this predictor — reachable;
        // these caches outlive the map swap above unless they are dropped too. [closed] keeps a
        // late lookup from rebuilding them (see [halfSpaceVariantsFor], [primaryFuzzyAlphabet]).
        halfSpaceVariants = null
        halfSpaceVariantsDict = null
        halfSpaceVariantsForSize = -1
        fuzzyAlphabetCache = null
        fuzzyAlphabetIndexRef = null
        fuzzyAlphabetIndexSize = -1
        cachedMaxFreqForSize = -1
        cachedStrongExactForSize = -1
        invalidateAutocorrectBuckets()
    }

    /**
     * Handle incremental dictionary updates.
     *
     * OPTIMIZATION: Updates dictionary and prefix index without full rebuild.
     *
     * @param addedOrModified Words to add or update (word -> frequency)
     * @param removed Words to remove
     */
    private fun handleIncrementalUpdate(addedOrModified: Map<String, Int>, removed: Set<String>) {
        var hasChanges = false
        val dict = dictionary.get()

        // Remove words. C-3: a custom word that shadowed a base entry restores the base
        // value instead of deleting it — the bundled word must survive the custom word.
        if (removed.isNotEmpty()) {
            val droppedOutright = mutableSetOf<String>()
            for (word in removed) {
                val lower = lookupKey(word)
                val shadowedBase = shadowedBaseFrequencies.remove(lower)
                if (shadowedBase != null) {
                    dict[lower] = shadowedBase // stays prefix-reachable
                } else {
                    dict.remove(lower)
                    droppedOutright.add(lower)
                }
                userWordOriginalCase.remove(lower)
            }
            if (droppedOutright.isNotEmpty()) {
                removeFromPrefixIndex(droppedOutright)
            }
            customAndUserWords = customAndUserWords - removed.map { lookupKey(it) }.toSet()
            hasChanges = true
        }

        // Add or modify words. C-2: the observer delivers STORED 1..255 values verbatim
        // (provider FREQUENCY column / the pref value), so they must go through the same
        // wave-U2 calibration as the three full-load paths — raw, they rank below the
        // entire base dictionary. C-3: record a base entry we are about to overwrite.
        // The words also join [customAndUserWords] so the disabled-word override and the
        // autocorrect floor exemption see them without waiting for a full reload.
        if (addedOrModified.isNotEmpty()) {
            val (scaleFloor, scaleCeil) = baseFrequencySpanOf(dict)
            val calibrated = HashMap<String, Int>(addedOrModified.size * 2)
            for ((word, storedFreq) in addedOrModified) {
                val lower = lookupKey(word)
                val existing = dict[lower]
                if (existing != null && lower !in customAndUserWords) {
                    shadowedBaseFrequencies.putIfAbsent(lower, existing)
                }
                calibrated[lower] =
                    UserWordFrequency.scaleOnto(storedFreq, scaleFloor, scaleCeil).roundToInt()
                // Issue #72 mirror of the full-load paths: the observer delivers the spelling
                // AS STORED, so a cased word serves its casing immediately instead of
                // lowercase-until-the-next-full-load; a lowercase (re-)add clears any stale
                // mapping, exactly as a full load's cleared map would leave it absent.
                if (word != lower) {
                    userWordOriginalCase[lower] = word
                } else {
                    userWordOriginalCase.remove(lower)
                }
            }
            dict.putAll(calibrated)
            addToPrefixIndex(calibrated.keys)
            customAndUserWords = customAndUserWords + calibrated.keys
            hasChanges = true
        }

        if (hasChanges) {
            // The sweep visited the old word set; a custom-word add/remove must be visible
            // immediately even when the net size is unchanged (the identity/size guard alone
            // cannot tell an in-place edit from the same map).
            invalidateAutocorrectBuckets()
            Log.i(TAG, "Incremental dictionary update: +${addedOrModified.size} words, -${removed.size} words")
        }
    }

    /**
     * Load disabled words from SharedPreferences
     *
     * v1.1.92: Use language-specific key (disabled_words_${lang}) instead of legacy global key
     */
    private fun loadDisabledWords() {
        if (context == null) {
            disabledWords = mutableSetOf()
            return
        }

        val ctx = context
        if (ctx == null) {
            disabledWords = mutableSetOf()
            return
        }
        val prefs = DirectBootAwarePreferences.get_shared_preferences(ctx)
        // v1.1.92: Use language-specific disabled words key
        val language = dictionaryLanguage
        val disabledWordsKey = LanguagePreferenceKeys.disabledWordsKey(language)
        val disabledSet = prefs.getStringSet(disabledWordsKey, emptySet()) ?: emptySet()
        // Create a new HashSet to avoid modifying the original. D2: with Swiss spelling the list
        // holds `strasse` for the `straße` Dictionary Manager disables ([SwissSpelling.foldDisabled]).
        disabledWords = SwissSpelling.foldDisabled(swissSpellingFor(ctx, language), disabledSet).toMutableSet()
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Loaded ${disabledWords.size} disabled words for '$language'")
    }

    /**
     * Check if a word is disabled.
     * Public (2026-07-15): the add-to-dictionary prompt guard (UT-2) needs it
     * so a possessive of a DISABLED base is not suppressed as "known".
     */
    override fun isWordDisabled(word: String): Boolean {
        val lower = word.lowercase()
        // Custom/user-added words override disabled status — if user explicitly added
        // "Boston" after disabling "boston", the custom word wins
        return disabledWords.contains(lower) && !customAndUserWords.contains(lower)
    }

    /**
     * Reload disabled words (called when Dictionary Manager updates the list).
     *
     * Saga r20 F6 (2026-11-26): the service's preference listener calls this for every
     * `disabled_words_<lang>` change, so a word disabled in Dictionary Manager is filtered from
     * the very next swipe; before, the sets reloaded only at the next TAP prediction
     * ([checkAndReload]), after a swipe had already inserted the word. The loaded secondary's set
     * is re-read too (a pref read; its index is not rebuilt for a disabled-word change), so both
     * languages' sets that [isWordDisabled] reads are live.
     */
    override fun reloadDisabledWords() {
        loadDisabledWords()
        // A Dictionary Manager edit may have changed the detected next-word language's list too.
        detectedDisabledCache = null
        // secondaryLanguageCode is "none" unless a secondary index was published with it. The
        // read happens outside the lock; the write only if that language is still the published
        // one, so a secondary load that published another language meanwhile keeps its own list.
        val secondary = secondaryLanguageCode
        if (secondary == "none") return
        val fresh = readSecondaryDisabledWords(secondary)
        synchronized(this) { if (secondaryLanguageCode == secondary) secondaryDisabledWords = fresh }
    }

    /**
     * Publish the secondary index, its language and its disabled list as one step, under the lock
     * [reloadDisabledWords] writes under (Fable review 2026-11-26: a reload that read the old
     * language and wrote after a new load published would have kept the old list).
     */
    private fun publishSecondary(index: NormalizedPrefixIndex?, language: String, disabled: Set<String>) {
        synchronized(this) {
            secondaryIndex = index
            secondaryLanguageCode = language
            secondaryDisabledWords = disabled
            refreshCorrectionGate()
        }
    }

    /**
     * [isWordDisabled] for a word of [language], for a caller that knows a candidate's language.
     * No production caller yet (audit B4, 2026-11-26): the swipe lexicons read the disabled list
     * from the preference themselves (`UserLexiconInputs`). The primary's set for the loaded dictionary's language,
     * [isSecondaryWordDisabled] for the loaded secondary, and for any other language the
     * primary's set plus that language's stored list (read once, kept until the next reload).
     */
    override fun isWordDisabled(word: String, language: String): Boolean = when (language) {
        dictionaryLanguage -> isWordDisabled(word)
        secondaryLanguageCode -> isSecondaryWordDisabled(word)
        else -> isWordDisabled(word) || word.lowercase() in storedDisabledWords(language)
    }

    /** [language]'s stored disabled list, cached in [detectedDisabledCache]'s slot. */
    private fun storedDisabledWords(language: String): Set<String> {
        detectedDisabledCache?.let { (cachedLanguage, words) -> if (cachedLanguage == language) return words }
        return readSecondaryDisabledWords(language).also { detectedDisabledCache = language to it }
    }

    /**
     * Reload custom words and user dictionary (called when Dictionary Manager makes changes)
     * PERFORMANCE: Only reloads small dynamic sets, overwrites existing entries
     * Also rebuilds prefix index to include new words
     *
     * v1.1.90: Filters UserDictionary by locale — the loaded dictionary's language
     * ([dictionaryLanguage]), not the Auto-Detect next-word language (Fable audit 2026-11-26).
     */
    override fun reloadCustomAndUserWords() {
        val language = dictionaryLanguage
        context?.let {
            // Issue #72: Clear proper noun case map before reloading
            userWordOriginalCase.clear()
            // v1.1.90: Pass the dictionary's language to filter by locale
            val customWords = loadCustomAndUserWords(it, language)
            // Persian/Kurdish lookup fold, as on the full-load paths: the reload wrote the user's
            // words under their raw keys, so after a Dictionary Manager edit a fa/ckb user word
            // typed with the other yeh/kaf was "unknown" until the next full load (follow-up
            // review 2026-11-15). A no-op for every other language.
            foldLoadedKeys(dictionary.get(), prefixIndex.get(), language)
            // Track for disabled-word override check
            customAndUserWords = customWords.mapTo(HashSet()) { w -> ArabicScriptFold.fold(w, language) }
            // NOTE: Full rebuild needed here because we don't track which words were removed
            // Future optimization: track previous custom words to compute diff (added/removed)
            buildPrefixIndex()
            invalidateAutocorrectBuckets()
            lastReloadTime = System.currentTimeMillis()
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                Log.d(TAG, "Reloaded ${customWords.size} custom/user words for '$language' + rebuilt prefix index")
            }
        }
    }

    /**
     * Check if reload is needed and perform it
     * Called at start of prediction
     */
    private fun checkAndReload() {
        if (needsReload && context != null) {
            // C-1 (2026-09-06 audit): consume the signal BEFORE reloading — one Dictionary
            // Manager edit costs exactly ONE reload, not a full prefix-index rebuild plus a
            // provider query on EVERY prediction for the rest of the process lifetime. The
            // old "don't clear, let all instances reload" rationale died with ARC-079:
            // exactly one WordPredictor exists per process. Clearing first (not after)
            // means a signal raised DURING the reload is kept for the next prediction
            // instead of being swallowed.
            needsReload = false
            reloadDisabledWords()
            reloadCustomAndUserWords()
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Auto-reloaded dictionaries due to signal")
        }
    }

    /**
     * Set the config for weight access
     */
    override fun setConfig(config: Config) {
        this.config = config
        refreshLearningEpoch()
        // Auto-Detect off, Multi-Language off or another secondary: a detected language ends now.
        returnNextWordLanguageToPrimaryUnlessDetecting()

        // H3 (review 2026-08-06): keep the selection-adaptation store's enabled
        // flag synced to the master gate so its multiplier READS are inert with
        // the master off — belt-and-braces alongside the canUseAdaptation guard
        // at every read site below.
        syncAdaptationEnabled()

        // Phase 7.2: Update personalization engine settings when config changes.
        // Task A (2026-08-06): the MASTER on-device-learning gate ANDs into the
        // engine's enabled state, so with the master off the engine neither
        // records (recordWordTyped no-ops) nor boosts (getPersonalizationBoost
        // returns 0) — the learned vocabulary becomes fully inert.
        personalizationEngine?.let { engine ->
            engine.setEnabled(
                LearningGate.canLearnPersonalization(
                    config.on_device_learning_enabled,
                    config.personalized_learning_enabled
                )
            )
            // G3 (2026-11-29): the boost is a READ, under the two "use learned data" switches;
            // each call site applies its own switch and the field on top.
            engine.setBoostEnabled(config.next_word_use_learned || config.completions_use_learned)

            // Parse learning aggression from config
            val aggression = try {
                PersonalizationEngine.LearningAggression.valueOf(config.learning_aggression)
            } catch (e: IllegalArgumentException) {
                PersonalizationEngine.LearningAggression.BALANCED // Default if invalid
            }
            engine.setLearningAggression(aggression)
        }
    }

    /**
     * Set the user adaptation manager for frequency adjustment
     */
    fun setUserAdaptationManager(adaptationManager: UserAdaptationManager) {
        this.adaptationManager = adaptationManager
        // H3: setConfig may already have run — sync the read gate now.
        syncAdaptationEnabled()
    }

    /**
     * The active field's facts for the learned-data READ gate, pushed by `SuggestionHandler` at
     * each field start ([setLearnedReadField]). Null = no push yet (an ordinary field), which is
     * also the Objenesis-built test state.
     */
    private data class LearnedReadField(val fieldAllowsPersonalizedLearning: Boolean, val passwordField: Boolean)

    @Volatile
    private var learnedReadField: LearnedReadField? = null

    override fun setLearnedReadField(fieldAllowsPersonalizedLearning: Boolean, passwordField: Boolean) {
        learnedReadField = LearnedReadField(fieldAllowsPersonalizedLearning, passwordField)
    }

    /**
     * May the COMPLETION paths read learned data right now (learning-toggle audit G3,
     * 2026-11-29)? `completions_use_learned` (+ its private-field switch in an incognito field),
     * never in a password field: [LearningGate.canReadLearned]. Covers the learned context boost,
     * the personalization boost, the selection-history multiplier (prefix scoring, autocorrect's
     * typed-word check, the add-prompt check), the swipe rescoring evidence and the provenance
     * sheet. The learning master and the per-model learn switches gate WRITES only. A missing
     * config fails CLOSED (M2).
     */
    private fun canReadLearnedForCompletions(): Boolean {
        val cfg = config ?: return false
        val field = learnedReadField
        return LearningGate.canReadLearned(
            cfg.completions_use_learned, cfg.completions_use_learned_incognito,
            field?.fieldAllowsPersonalizedLearning ?: true, field?.passwordField ?: false,
        )
    }

    /** Same for the next-word learned tier's reads (`next_word_use_learned` + its private-field switch). */
    private fun canReadLearnedForNextWord(): Boolean {
        val cfg = config ?: return false
        val field = learnedReadField
        return LearningGate.canReadLearned(
            cfg.next_word_use_learned, cfg.next_word_use_learned_incognito,
            field?.fieldAllowsPersonalizedLearning ?: true, field?.passwordField ?: false,
        )
    }

    /**
     * H3 (review 2026-08-06), re-scoped by G3 (2026-11-29): may the learned selection history be
     * read right now? It is a completion signal, so [canReadLearnedForCompletions] decides.
     */
    private fun canUseAdaptation(): Boolean = canReadLearnedForCompletions()

    /**
     * The adaptation store's own enabled flag (belt-and-braces): on while it may be written
     * (the master) or read (the completions switch), so with both off the store is inert.
     */
    private fun syncAdaptationEnabled() {
        config?.let { cfg ->
            adaptationManager?.setEnabled(
                LearningGate.canLearnAdaptation(cfg.on_device_learning_enabled) || cfg.completions_use_learned
            )
        }
    }

    /**
     * Set the active language for N-gram predictions
     *
     * v1.1.91: Also updates UserDictionaryObserver to filter by new language.
     * v1.1.92: Reloads disabled words for language-specific key.
     * This is the DICTIONARY language switch (every dictionary load calls it): it sets the
     * next-word language too ([switchNextWordLanguage]). An Auto-Detect switch calls only
     * [switchNextWordLanguage], because the primary dictionary stays loaded (Fable audit
     * 2026-11-26; pinned by `LearningFunnelBookkeepingTest`).
     */
    fun setLanguage(language: String) {
        dictionaryLanguageOrNull = language
        refreshCorrectionGate()
        switchNextWordLanguage(language)

        // v1.1.91: Update observer to filter by new language
        dictionaryObserver?.setLanguage(language)

        // v1.1.92: Reload disabled words for language-specific key
        loadDisabledWords()
    }

    /**
     * Move the NEXT-WORD language alone: the bigram tables, that language's static
     * continuations (`.cklm`, parsed on the seed loader's thread, never on the commit path)
     * and the learned context model. The dictionary's disabled
     * words, custom words and user-dictionary observer stay with [dictionaryLanguage]; the
     * secondary language's lexicon state belongs to the secondary path.
     *
     * Before the 2026-11-26 fix (`4f034ac03`) a detected switch went through [setLanguage]
     * and replaced the primary's disabled words with the detected language's, ran the
     * observer's ContentResolver query on the commit path and then ignored the primary's
     * custom-word changes.
     */
    private fun switchNextWordLanguage(language: String) {
        // L6 (review 2026-08-06): the rolling learn window must not straddle a
        // language switch — otherwise the first commits after the switch record
        // mixed-language pairs into the NEW language's store.
        if (language != currentLanguage) {
            invalidateExactLearningCommit()
            secondaryVerdictFresh = false
            resetWeakReturn()
            recentWords.clear()
            // Fresh evidence for the new state: the switch's own window does not count again.
            detectionWords?.clear()
            detectedDisabledCache = null
        }
        currentLanguage = language
        bigramModel?.let {
            it.setLanguage(language)
            // ARC-010: pull in the new language's shipped static bigram asset
            // (async). No-op when it has already been attempted.
            context?.let { ctx -> it.loadStaticContinuationsAsync(ctx, language) }
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "N-gram language set to: $language")
        }

        // Keep the learned context LM language-isolated (2026-08-06 keying fix)
        contextModel?.language = language
    }

    /**
     * Get the current active language
     */
    fun getCurrentLanguage(): String {
        return bigramModel?.getCurrentLanguage() ?: "en"
    }

    /**
     * Check if a language is supported by the N-gram model
     */
    fun isLanguageSupported(language: String): Boolean {
        return bigramModel?.isLanguageSupported(language) ?: false
    }

    /**
     * Check if a word exists in the dictionary.
     * Used for determining whether to offer "Add to dictionary?" prompt.
     *
     * @param word The word to check (case-insensitive)
     * @return true if word is in dictionary, false otherwise
     */
    override fun isInDictionary(word: String): Boolean =
        isInDictionary(word, fieldAllowsPersonalizedLearning = true)

    /**
     * [isInDictionary] for a caller that knows the active field's incognito flag. The
     * dictionary itself is always consulted; the learned selection-adaptation history (which
     * can also admit a word) is read only when the master learning gate is on AND the field
     * allows personalized learning — an `IME_FLAG_NO_PERSONALIZED_LEARNING` field must not be
     * personalized by learned data, reads included (next-word static tier, 2026-09-26).
     *
     * @param fieldAllowsPersonalizedLearning false when the active editor set
     *   `IME_FLAG_NO_PERSONALIZED_LEARNING` (see [LearningGate.fieldAllowsPersonalizedLearning])
     */
    /**
     * The store language of the learned n-gram (or next-word context) [words]: the language whose
     * dictionary holds them ([ContextModel.languageFor]; Note10+ r35, French pairs with English
     * primary were filed as `en`). Null without a secondary language, or when the words do not
     * decide, and the context model then uses the active next-word language.
     */
    internal fun ngramLanguageOf(words: List<String>): String? {
        val secondary = secondaryLanguageCode.takeIf { secondaryIndex != null && it != "none" } ?: return null
        // Audit A.3: membership by rank, an apostrophe form through its key (one pass per word).
        val primaryLanguage = SwipeContractionPolicy.baseSubtag(dictionaryLanguage)
        val membership = words.associateWith { w ->
            // An elision typed exactly belongs to the language whose rule reads it (`c'est`: the
            // clitic is French and `est` a French word), whatever the lists' junk says (the English
            // list holds `cest` at rank 199, right at the margin from French's 135).
            val elision = elisionMatch(w)?.takeIf { it.second == w }?.first
            when {
                elision != null -> (elision == primaryLanguage) to (elision != primaryLanguage)
                else -> ContextModel.rankedMembership(primaryByteOf(w), secondaryByteOf(w), PAIR_LANGUAGE_MARGIN_STEPS)
            }
        }
        return ContextModel.languageFor(
            words,
            primary = dictionaryLanguage,
            secondary = secondary,
            inPrimary = { membership.getValue(it).first },
            inSecondary = { membership.getValue(it).second },
        )
    }

    /**
     * Every language [ngramLanguageOf] can return right now: the dictionary's and, when one is
     * loaded, the secondary's. `ContextModel.contextBoostFor` reads only these stores (and the
     * active one) to find a context's learned followers once per prediction.
     */
    internal fun ngramStoreLanguages(): List<String> {
        val secondary = secondaryLanguageCode.takeIf { secondaryIndex != null && it != "none" }
        return if (secondary == null) listOf(dictionaryLanguage) else listOf(dictionaryLanguage, secondary)
    }

    /**
     * The lookup spellings of [word] for a list membership test, in order: the word itself, then
     * (an apostrophe form, `’` read as `'`) its apostrophe-free key, as every bundled list stores
     * contractions and elisions (`c'est` → `cest`) — the rule [LearnableWordPolicy] applies.
     */
    private fun membershipSpellings(word: String): List<String> {
        val w = LearnableWordPolicy.normalize(word)
        return if ('\'' in w) listOf(w, w.replace("'", "")) else listOf(w)
    }

    /** [word]'s 0..255 byte frequency in the primary map (`freq · 255 / max`), or null when absent. */
    private fun primaryByteOf(word: String): Int? {
        val dict = dictionary.get()
        val maxFreq = dictMaxFrequency(dict)
        if (maxFreq <= 0) return null
        for (spelling in membershipSpellings(word)) {
            val key = lookupKey(spelling)
            val freq = dict[key] ?: sharpSDictionaryKey(key)?.let { dict[it] } ?: continue
            return (freq.toLong() * 255 / maxFreq).toInt()
        }
        return null
    }

    /**
     * [word] read as an elision of an ACTIVE language ([ElisionRule], audit A.4): [word] itself
     * when its clitic belongs to that language and the remainder is one of its words (`qu'à`,
     * `l'œil`, `s'y`, `dell'anno`), the accented spelling when the remainder is only the
     * accent-free form of one (`l'ecole` → `l'école`, `c'etait` → `c'était`), else null. The
     * clitic, the typed apostrophe (`'` or `’`) and the remainder's capitalisation are kept.
     *
     * Primary language first: its remainder is a word of the primary map (custom and user words
     * included, disabled words not) other than an apostrophe-free alias key, and its accent twin is
     * the display form the primary's own contraction table gives the whole key (`lecole` →
     * `l'école`; the primary map has no accent index). Secondary language: an exact spelling of
     * its index, and [secondaryAccentTwin] for the twin.
     *
     * TODO(2.1, WordIdentity): the secondary index also holds its contraction keys at the rank
     * floor ([addSecondaryContractionKey]), so a remainder that happens to spell one (an Italian
     * key `unaltra` after `l'`) reads as a word; no such typed form was seen in the matrix rows.
     */
    internal fun elisionReading(word: String): String? = elisionMatch(word)?.second

    /**
     * [elisionReading] with the language (base subtag) whose rule read [word]: (language,
     * reading). The pair-language filing uses the language of a word typed exactly ([ngramLanguageOf]).
     */
    private fun elisionMatch(word: String): Pair<String, String>? {
        val primaryLanguage = SwipeContractionPolicy.baseSubtag(dictionaryLanguage)
        ElisionRule.split(word, primaryLanguage)?.let { parts ->
            val remainder = lookupKey(parts.remainder)
            val dict = dictionary.get()
            val isWord = ElisionRule.isOneLetterWord(remainder, primaryLanguage) ||
                ((dict.containsKey(remainder) || remainder in liveUserWords()) &&
                    remainder !in contractionAliases &&
                    !(disabledWords.isNotEmpty() && isWordDisabled(remainder)))
            if (isWord) return primaryLanguage to word
            primaryElisionTwin(parts)?.let { return primaryLanguage to it }
        }
        val secondary = secondaryLanguageCode.takeIf { secondaryIndex != null && it != "none" } ?: return null
        val secondaryLanguage = SwipeContractionPolicy.baseSubtag(secondary)
        val parts = ElisionRule.split(word, secondaryLanguage) ?: return null
        val remainder = parts.remainder.lowercase()
        if (ElisionRule.isOneLetterWord(remainder, secondaryLanguage) ||
            (isInSecondaryLexiconExactly(remainder) && !isSecondaryWordDisabled(remainder))
        ) return secondaryLanguage to word
        val twin = secondaryAccentTwin(remainder) ?: return null
        return secondaryLanguage to parts.prefix + preserveCapitalization(parts.remainder, twin)
    }

    /**
     * The primary contraction table's display form for [parts]' whole apostrophe-free key when it
     * is the same clitic with an accented spelling of the same remainder (`l` + `ecole` → key
     * `lecole` → `l'école`), rebuilt on the typed prefix; null otherwise. Reads the raw alias map:
     * a cross-language demotion concerns the bare KEY typed as a word (`detre`), not the elision.
     */
    private fun primaryElisionTwin(parts: ElisionRule.Parts): String? {
        val display = contractionAliases[parts.clitic + AccentNormalizer.normalize(parts.remainder)] ?: return null
        val at = display.indexOf('\'')
        if (at < 0 || display.substring(0, at) != parts.clitic) return null
        val twin = display.substring(at + 1)
        if (twin == parts.remainder.lowercase()) return null
        if (AccentNormalizer.normalize(twin) != AccentNormalizer.normalize(parts.remainder)) return null
        return parts.prefix + preserveCapitalization(parts.remainder, twin)
    }

    /** [word] is an elision of an active language exactly as typed (audit A.4; [elisionReading]). */
    override fun isKnownElision(word: String): Boolean = elisionReading(word) == word

    /** [word]'s 0..255 byte frequency (`255 − rank`) in the secondary index, or null when absent. */
    private fun secondaryByteOf(word: String): Int? {
        for (spelling in membershipSpellings(word)) {
            secondaryExactRank(spelling)?.let { return 255 - it }
        }
        return null
    }

    /** [word] is one of the secondary lexicon's spellings (case-insensitive, fa/ckb folded). */
    private fun isInSecondaryLexiconExactly(word: String): Boolean {
        val index = secondaryIndex ?: return false
        val language = secondaryLanguageCode
        val wanted = ArabicScriptFold.fold(word.lowercase(), language)
        return index.lookup(index.normalizeKey(word))?.canonicals
            ?.any { ArabicScriptFold.fold(it.lowercase(), language) == wanted } == true
    }

    /**
     * The secondary lexicon's most common spelling that differs from [lowerTypedWord] only in its
     * accents (`tambien` → `también`, `fenetre` → `fenêtre`), or null when there is none or the
     * typed spelling is itself one of the group's (the exact bypass covers that). Disabled words
     * are skipped. The group's canonicals come sorted by frequency (NormalizedPrefixIndex).
     */
    private fun secondaryAccentTwin(lowerTypedWord: String): String? {
        val index = secondaryIndex ?: return null
        val language = secondaryLanguageCode
        val wanted = ArabicScriptFold.fold(lowerTypedWord, language)
        val canonicals = index.lookup(index.normalizeKey(lowerTypedWord))?.canonicals ?: return null
        if (canonicals.any { ArabicScriptFold.fold(it.lowercase(), language) == wanted }) return null
        return canonicals.firstOrNull { !isSecondaryWordDisabled(it) }?.lowercase()
    }

    /**
     * The secondary index's 0–255 frequency rank (0 = most common) of the accent-free group that
     * holds [word]'s exact spelling, or null when [word] is not one of its spellings (same match as
     * [isInSecondaryLexiconExactly]). The index exposes the group's best rank only, so a rarer
     * accent twin (`como` beside `cómo`) is credited with the group's most common rank: the error
     * keeps more secondary words, never fewer.
     */
    private fun secondaryExactRank(word: String): Int? {
        val index = secondaryIndex ?: return null
        val language = secondaryLanguageCode
        val wanted = ArabicScriptFold.fold(word.lowercase(), language)
        val found = index.lookup(index.normalizeKey(word)) ?: return null
        if (found.canonicals.none { ArabicScriptFold.fold(it.lowercase(), language) == wanted }) return null
        return found.bestFrequencyRank
    }

    /**
     * Whether the secondary-language word [secondaryWord] gives way to the primary-language
     * correction [correction] (autocorrect step 1, docs/eval/2026-11-26-secondary-bypass-gate.md):
     * the correction's byte frequency `freq · 255 / maxFreq` exceeds the word's `255 − rank` by more
     * than [marginSteps]. A correction with no primary frequency (none found under its lookup key,
     * its apostrophe-free key or its `ß` key) never wins.
     */
    internal fun secondaryWordYields(secondaryWord: String, correction: String, marginSteps: Int): Boolean {
        val rank = secondaryExactRank(secondaryWord) ?: return false
        val dict = dictionary.get()
        val maxFreq = dictMaxFrequency(dict)
        if (maxFreq <= 0) return false
        val key = lookupKey(correction)
        val freq = dict[key]
            ?: NextWordPredictor.apostropheFreeKey(key)?.let { dict[it] }
            ?: sharpSDictionaryKey(key)?.let { dict[it] }
            ?: return false
        val correctionByte = freq.toLong() * 255 / maxFreq
        val secondaryByte = (255 - rank).toLong()
        return correctionByte - secondaryByte > marginSteps
    }

    override fun isInDictionary(word: String, fieldAllowsPersonalizedLearning: Boolean): Boolean {
        if (word.isEmpty()) return false
        val lowerWord = lookupKey(word)
        // Check main dictionary, `groß` included where it spells `gross` ([sharpSDictionaryKey])
        if (dictionary.get().containsKey(lowerWord) || sharpSDictionaryKey(lowerWord) != null) {
            return true
        }
        // The secondary (bilingual) lexicon, as the Predictor contract states and as the
        // learning write gate ([learnableWordPolicy]) already counts it. Without this the
        // next-word filter dropped every learned continuation in the secondary language until
        // it had been seen three times, and never showed it with personalization off
        // (review 2026-11-14). Exact, like the primary check: the index is keyed accent-free, so
        // the word must equal one of the canonical spellings filed under its key — `ecole` is not
        // `école`, and stays offered for Add to dictionary / ExactAdd (follow-up review).
        if (isInSecondaryLexiconExactly(word)) {
            return true
        }
        // D2 (2026-11-29): learned data never makes a word "in the dictionary". Selection history
        // used to admit any word chosen from the bar once (SelectionHistory's multiplier), which
        // hid the add prompt and let that word through the next-word filter: a learned-only word
        // gets the add prompt every time instead.
        return false
    }

    /**
     * Issue #72: Apply original case from user dictionary to a word.
     * If user added "Boston" to dictionary, this transforms "boston" → "Boston".
     *
     * @param word Word to potentially restore case for (should be lowercase)
     * @return Word with original case if found in user dictionary, otherwise unchanged
     */
    fun applyUserWordCase(word: String): String {
        val lowerWord = word.lowercase()
        return userWordOriginalCase[lowerWord] ?: word
    }

    /**
     * Issue #72: Apply original case to a list of predictions.
     *
     * @param words List of predicted words
     * @return List with proper noun case restored where applicable
     */
    override fun applyUserWordCaseToList(words: List<String>): List<String> {
        return words.map { applyUserWordCase(it) }
    }

    /**
     * Add a word to the recent words list for language detection and run the
     * gated learn funnel.
     *
     * @param fieldAllowsPersonalizedLearning false when the active editor set
     *   `IME_FLAG_NO_PERSONALIZED_LEARNING` (M5 incognito contract) — the
     *   language-detection window still updates (detection is not learning),
     *   but NO learn path runs.
     */
    override fun addWordToContext(word: String?, fieldAllowsPersonalizedLearning: Boolean) {
        if (word.isNullOrBlank()) return
        val gates = refreshLearningEpoch()
        if (fieldAllowsPersonalizedLearning) {
            withLearningStoreLocks(gates, fieldAllowsPersonalizedLearning) {
                recordContextCommit(word, gates, fieldAllowsPersonalizedLearning)
            }
        } else {
            // M5 + Fable review 2026-11-27 (#1): an incognito word never enters the learn window,
            // where it would become the context of the next word learned in an ordinary field;
            // and the words before it do not pair across it.
            invalidateExactLearningCommit()
            dropLearnWindow()
        }
        // Auto-Detect reads its own window (audit B1): the field's last words, across sentence
        // boundaries, which empty the learn window. Detection needed five words in the LEARN
        // window, so short sentences ("Ok. See you soon. Thanks!") never ran it.
        val window = detectionWords ?: ArrayList<String>().also { detectionWords = it }
        window.add(word.lowercase().trim())
        while (window.size > DETECTION_WINDOW) window.removeAt(0)
        wordsSinceWeakRun++
        if (window.size >= DETECTION_MIN_WORDS) {
            tryAutoLanguageDetection()
        } else {
            // A detection window is still filling (it is cleared at every switch): a layout bound
            // to the already-loaded primary must still return the next-word language to it.
            returnNextWordLanguageToPrimaryUnlessDetecting()
        }
    }

    /** Caller holds the participating store locks. Receipts describe actual writes, not gate guesses. */
    private fun recordContextCommit(
        word: String, gates: LearningGates, fieldAllowed: Boolean
    ): LearningCommit {
        val normalizedWord = word.lowercase().trim()
        val windowBefore = recentWords.toList()
        recentWords.add(normalizedWord)
        while (recentWords.size > MAX_RECENT_WORDS) recentWords.removeAt(0)
        priorRecordedCommit = lastRecordedCommit
        lastRecordedCommit = RecordedCommit(
            normalizedWord, recentWords.takeLast(LearningGate.CONTEXT_WINDOW), currentLanguage, dictionaryLanguage
        )
        // Supersede the previous identity BEFORE any sink can throw or be interrupted.
        exactLearningCommit = null
        val contextOwner = contextModel.takeIf { gates.master && gates.context && fieldAllowed }
        // D5 (2026-11-29): a word outside the combined dictionary gets no usage count. It still
        // joins the learn window, so no pair forms across it (its own pairs fail the n-gram gate).
        val vocabularyOwner = personalizationEngine.takeIf {
            gates.master && gates.vocabulary && fieldAllowed && learnableWordPolicy.isLearnable(normalizedWord)
        }
        var contextReceipt: ContextModel.CommitReceipt? = null
        var vocabularyReceipt: tribixbite.cleverkeys.personalization.UserVocabulary.IncrementReceipt? = null
        LearningGate.learnCommittedWord(
            recentWords = recentWords,
            committedWord = normalizedWord,
            onDeviceLearningEnabled = gates.master,
            contextAwareEnabled = gates.context,
            personalizedLearningEnabled = gates.vocabulary,
            recordSequence = { sequence ->
                contextReceipt = contextOwner?.recordCommitWithReceipt(sequence, learnableWordPolicy::isLearnable)
            },
            recordWordUsage = { committed ->
                vocabularyOwner?.recordWordTyped(committed)
                vocabularyReceipt = vocabularyOwner?.latestIncrementReceipt()
            },
            fieldAllowsPersonalizedLearning = fieldAllowed
        )
        // Even a one-word or self-reference commit owns a version snapshot, so a reset while
        // its suffix action is pending cannot resurrect context into a newly emptied store.
        if (contextReceipt == null) contextReceipt = contextOwner?.recordCommitWithReceipt(emptyList())
        val handle = LearningCommit(this, ++learningCommitId, learningEpoch)
        exactLearningCommit = ExactLearningCommit(
            handle, normalizedWord, windowBefore, currentLanguage, gates, fieldAllowed,
            contextOwner, vocabularyOwner, contextReceipt, vocabularyReceipt,
            vocabularyOwner?.receiptVersion(), vocabularyOwner?.isEnabled()
        )
        return handle
    }

    override fun latestLearningCommit(): LearningCommit? {
        refreshLearningEpoch()
        return exactLearningCommit?.takeIf { it.language == currentLanguage }?.handle
    }

    private fun matchingLearningCommit(
        handle: LearningCommit, gates: LearningGates, fieldAllowed: Boolean
    ): ExactLearningCommit? {
        val recorded = exactLearningCommit ?: return null
        if (recorded.handle !== handle || handle.owner !== this || handle.epoch != learningEpoch) return null
        // An observed permission boundary expires this identity permanently. A later call
        // from an allowed field must not revive the old field's same-spelled commit.
        if (recorded.fieldAllowed != fieldAllowed) {
            invalidateExactLearningCommit()
            return null
        }
        return recorded.takeIf {
            it.language == currentLanguage && it.gates == gates && it.word == recentWords.lastOrNull() &&
                it.contextOwner === contextModel.takeIf { gates.master && gates.context && fieldAllowed } &&
                it.vocabularyOwner === personalizationEngine.takeIf { gates.master && gates.vocabulary && fieldAllowed }
        }
    }

    private fun receiptsAreCurrent(commit: ExactLearningCommit): Boolean =
        (commit.contextReceipt?.let { commit.contextOwner?.isReceiptCurrent(it) == true } ?: true) &&
            (commit.vocabularyOwner?.let { owner ->
                owner.receiptVersion() == commit.vocabularyVersion &&
                    owner.isEnabled() == commit.vocabularyEnabled &&
                    (commit.vocabularyReceipt?.let(owner::isReceiptCurrent) ?: true)
            } ?: true)

    override fun canReplaceLearningCommit(commit: LearningCommit, fieldAllowsPersonalizedLearning: Boolean): Boolean {
        val gates = refreshLearningEpoch()
        val recorded = matchingLearningCommit(commit, gates, fieldAllowsPersonalizedLearning) ?: return false
        return withLearningStoreLocks(gates, fieldAllowsPersonalizedLearning) { receiptsAreCurrent(recorded) }
    }

    override fun replaceLearningCommit(
        commit: LearningCommit, replacement: String, fieldAllowsPersonalizedLearning: Boolean
    ): LearningCommitReplacement {
        if (replacement.isBlank()) return LearningCommitReplacement.Invalidated
        return reverseLearningCommit(commit, fieldAllowsPersonalizedLearning) { gates ->
            LearningCommitReplacement.Applied(recordContextCommit(replacement, gates, fieldAllowsPersonalizedLearning))
        } ?: LearningCommitReplacement.Invalidated
    }

    /**
     * W2 follow-up (2026-11-26): the word [commit] learned left the editor through ordinary
     * editing (Backspace letter by letter, the editor's own word delete) and a different word
     * now stands in its place. Same exact-receipt contract as [replaceLearningCommit], without
     * recording a replacement: the caller's next [addWordToContext] learns what the user kept.
     */
    override fun rollbackLearningCommit(commit: LearningCommit, fieldAllowsPersonalizedLearning: Boolean): Boolean =
        reverseLearningCommit(commit, fieldAllowsPersonalizedLearning) { true } == true

    /**
     * Reverse the exact latest commit's increments once and restore its learn window, then run
     * [afterRollback] under the same learning-store locks. Null when [commit] is not the newest
     * commit, a store changed since, or a store refused the decrement (ownership is dropped then).
     */
    private fun <T : Any> reverseLearningCommit(
        commit: LearningCommit, fieldAllowed: Boolean, afterRollback: (LearningGates) -> T
    ): T? {
        val gates = refreshLearningEpoch()
        if (matchingLearningCommit(commit, gates, fieldAllowed) == null) return null
        return withLearningStoreLocks(gates, fieldAllowed) {
            val recorded = matchingLearningCommit(commit, gates, fieldAllowed)
                ?: return@withLearningStoreLocks null
            if (!receiptsAreCurrent(recorded)) {
                invalidateExactLearningCommit()
                return@withLearningStoreLocks null
            }
            // Consume before mutation; a failed operation is never retried against an older
            // same-spelled word. All validation precedes the first decrement under these locks.
            // The commit before it is the newest record again (#5).
            exactLearningCommit = null
            lastRecordedCommit = priorRecordedCommit
            priorRecordedCommit = null
            try {
                val contextUndone = recorded.contextReceipt?.let {
                    recorded.contextOwner?.rollbackReceipt(it) == true
                } ?: true
                val vocabularyUndone = recorded.vocabularyReceipt?.let {
                    recorded.vocabularyOwner?.rollbackReceipt(it) == true
                } ?: true
                recentWords.clear()
                if (!contextUndone || !vocabularyUndone) return@withLearningStoreLocks null
                recentWords.addAll(recorded.windowBefore)
                afterRollback(gates)
            } catch (error: Exception) {
                // Store/persistence failures are not an atomic rollback guarantee. Abandon
                // transient ownership; do not replay writes or reconstruct forgotten data.
                invalidateExactLearningCommit()
                dropLearnWindow()
                Log.w(TAG, "Learning rollback failed; commit ownership invalidated", error)
                null
            }
        }
    }

    /**
     * The two languages Auto-Detect chooses between, or null when detection is not running:
     *  - Auto-Detect is off (Phase 8.3);
     *  - the layout binds a language (GH #186/#61): it decides the language, and detection must
     *    not switch the n-gram/context models away from it mid-sentence;
     *  - there is no active secondary language (2026-11-25): with Multi-Language off, where the
     *    toggle is not even shown, the fallback detector used to run on every commit and could
     *    move the next-word and learned-context models to any of its six languages; with one it
     *    could still pick a language the user never chose.
     */
    private fun detectionPair(): Set<String>? {
        val cfg = config ?: return null
        if (!cfg.auto_detect_language) return null
        if (cfg.layout_bound_language != null) return null
        val secondary = cfg.active_secondary_language ?: return null
        // Safe call kept: an Objenesis/relaxed test Config leaves the non-null field null.
        return setOf(config?.primary_language ?: currentLanguage, secondary)
    }

    /**
     * True while the newest detection verdict named the next-word language, the active secondary,
     * and the window that produced it has not ended. Set by [noteDetectionVerdict]; cleared by a
     * switch, a sentence boundary ([onSentenceBoundary]), a context clear ([clearContext]) and a
     * new input session ([onInputSessionChanged]).
     */
    @Volatile private var secondaryVerdictFresh = false

    /** A detection run named [language] (a switch to it, or a confirmation of it). */
    private fun noteDetectionVerdict(language: String) {
        secondaryVerdictFresh = language == currentLanguage && language != dictionaryLanguage &&
            language == config?.active_secondary_language
    }

    /**
     * 2026-11-26 (Pixel: `parcero` added from the bar while typing Spanish in en+es went to the
     * English list): the active secondary language when a detected switch moved the next-word
     * language to it ([switchNextWordLanguage]) and detection still applies; null otherwise,
     * including before any dictionary load ([dictionaryLanguageOrNull] unset).
     *
     * Fresh evidence only (Fable review of 7d1275a67): detection runs once five words fill a
     * window, and a switch otherwise sticks, so short English messages after a Spanish paragraph
     * still read as Spanish. The verdict counts in the window that produced it (the switch's own
     * window included) and in the input session it was made in; after that the answer is null,
     * i.e. the primary, until detection names the secondary again.
     */
    override fun autoDetectedSecondaryLanguage(): String? {
        if (dictionaryLanguageOrNull == null || !secondaryVerdictFresh) return null
        val next = currentLanguage
        if (next == dictionaryLanguage) return null
        val pair = detectionPair() ?: return null
        return next.takeIf { it in pair && it == config?.active_secondary_language }
    }

    /**
     * Detection runs in a row whose window favoured the primary, below the user's sensitivity,
     * while next-word was on the secondary. [WEAK_RETURN_RUNS] of them switch back (Fable review
     * 2026-11-26): one at any margin used to, so mixed text could flap, and every flap cleared
     * the window and the learn receipt the deletion rollbacks rely on. Reset by a switch, a
     * window clear and any run that does not favour the primary.
     */
    private var weakPrimaryRuns = 0

    /**
     * Commits since the last weak run counted toward [weakPrimaryRuns] (audit B6): a run counts
     * only once [DETECTION_MIN_WORDS] new words came after the previous one, so the two windows
     * of a weak return share no evidence. Two consecutive commits (windows sharing all but one
     * word) were close to one decision.
     */
    private var wordsSinceWeakRun = 0

    /**
     * The field's last committed words, oldest first, for Auto-Detect only (audit B1): it keeps
     * words across sentence boundaries, which empty the learn window; a new field, a context clear
     * and a language switch empty it. Null in an Objenesis-built test double until first used.
     */
    private var detectionWords: MutableList<String>? = null

    private fun resetWeakReturn() {
        weakPrimaryRuns = 0
        wordsSinceWeakRun = 0
    }

    /**
     * A new input FIELD (another app, field or input type; not a restart or a re-show of the same
     * one, see `SuggestionHandler.onInputFieldStarted`): Auto-Detect's
     * verdict from the previous one no longer counts, and next-word starts in the primary's
     * language again; detection switches it from fresh evidence. Note10+ 2026-11-26 (F2):
     * Spanish detected in a Chrome textarea kept a Samsung Notes field predicting in Spanish (an
     * empty bar for English) until a language change in Settings.
     */
    override fun onInputSessionChanged() {
        secondaryVerdictFresh = false
        detectionWords?.clear()
        resetWeakReturn()
        if (dictionaryLanguageOrNull != null && currentLanguage != dictionaryLanguage) {
            switchNextWordLanguage(dictionaryLanguage)
        }
    }

    /**
     * Move the next-word language back to the loaded dictionary's ([dictionaryLanguage]) when a
     * detected language no longer applies: detection stopped ([detectionPair] null) or the
     * detected language is no longer one of the chosen pair (the secondary was replaced).
     * Fable review 2026-11-26: only [setLanguage] and detection itself moved it, so turning
     * Auto-Detect or Multi-Language off, removing the secondary language, or switching to a
     * layout bound to the already-loaded primary (no dictionary load follows) left next-word
     * predictions in the secondary language. A no-op while the two languages agree.
     */
    private fun returnNextWordLanguageToPrimaryUnlessDetecting() {
        val primary = dictionaryLanguage
        if (currentLanguage == primary) return
        val pair = detectionPair()
        if (pair != null && currentLanguage in pair) return
        switchNextWordLanguage(primary)
    }

    /**
     * Try to automatically detect and switch language based on recent words
     */
    private fun tryAutoLanguageDetection() {
        val chosen = detectionPair() ?: run {
            returnNextWordLanguageToPrimaryUnlessDetecting()
            return
        }

        val sensitivity = config?.language_detection_sensitivity ?: Defaults.LANGUAGE_DETECTION_SENSITIVITY

        // The chosen pair only (a pair the detector cannot score switches nothing, as Settings
        // says), at the user's sensitivity.
        val detector = languageDetector ?: return
        if (!LanguageDetector.canChooseBetween(chosen)) return
        val window = detectionWords ?: return
        val result = detector.detectLanguageFromWordsWithConfidence(window, chosen) ?: return
        val detectedLanguage = result.language
        // TODO(Note10+ r23 L4, 2026-11-27): the confidence is an absolute score (60% letter
        // frequencies, 40% share of the language's common-word list covered), so it grows with
        // the window: `el perro de la casa es muy` scores es 0.31 / en 0.13, and 18 clearly
        // Spanish words reach only 0.48, below the default 0.6. r22 switched at `muy` only because
        // the field reset did not see a new Chrome tab and the window still held earlier Spanish.
        // A relative rule (the top language leading the other by a margin and a ratio,
        // LanguageDetector.leadsClearly) was measured on 2026-11-28 and FAILED its pre-registered
        // gate on the DEV half (docs/eval/2026-11-28-auto-detect-comparative.md): it met every
        // cell in en+es, en+de and en+fr (median 6–9 words, at most 0.10 false switches per
        // 1,000), but es+pt stayed slow (the detector cannot tell them apart) and en+sv switched
        // the wrong way on mixed text too often. A second registration that left those two pairs
        // on the absolute rule (…-comparative-scoped.md) failed on TEST by a little: en+pt 3.17
        // wrong-way switches per 1,000 mixed words (cap 3.0), fr+es a median of 12 words (limit
        // 10); en+es, en+de and en+fr passed. A third, for English + es / de / fr only, on other
        // text (…-comparative-english.md) failed one cell: en+de 3.33 wrong-way switches per 1,000
        // mixed words (cap 3.0), with switches at a median of 7–9 words and at most 0.39 false
        // switches per 1,000. So this stays the absolute rule for 2.0 (no further try). TODO(2.1):
        // set the mixed-text cap from a measured cost, then confirm on new text.
        val confident = result.confidence >= sensitivity
        val onSecondary = dictionaryLanguageOrNull != null && currentLanguage != dictionaryLanguage
        // Back to the primary needs no threshold, but [WEAK_RETURN_RUNS] windows of NEW words
        // (audit B6); away from it, the user's sensitivity.
        val weakBackToPrimary = !confident && onSecondary && detectedLanguage == dictionaryLanguage
        if (weakBackToPrimary) {
            // A return is under way: the secondary's verdict is no longer fresh (a bar add now
            // goes to the primary's list), whether or not this window counts.
            secondaryVerdictFresh = false
            if (weakPrimaryRuns == 0 || wordsSinceWeakRun >= DETECTION_MIN_WORDS) {
                weakPrimaryRuns++
                wordsSinceWeakRun = 0
            }
        } else {
            resetWeakReturn()
        }
        if ((confident || weakPrimaryRuns >= WEAK_RETURN_RUNS) && detectedLanguage in chosen) {
            if (detectedLanguage != currentLanguage && bigramModel?.isLanguageSupported(detectedLanguage) == true) {
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                    Log.d(TAG, "Auto-detected language change from $currentLanguage to $detectedLanguage")
                }
                // A detected switch moves the next-word language only (Fable audit 2026-11-26):
                // the new language's `.cklm` loads off the main thread, the learn window is
                // cleared (L6) and the exact learn receipt expires; the primary dictionary and
                // its disabled / custom words stay.
                // TODO(detection lag, Pixel r22 2026-11-27; seen again on r23: `see → you`, `i → am`
                // learned under es): the pairs learned while the detector
                // still said the old language (up to DETECTION_MIN_WORDS words, `see → you` in es)
                // stay in the old language's store. Re-filing them exactly needs a receipt per
                // commit in the detection window (only the newest commit holds one), so it is not
                // done; the old store's counts for those pairs are what is left over.
                // Since r35 (2026-11-30) that is only pairs whose words both dictionaries hold, or
                // mixed pairs: an n-gram one dictionary alone holds goes to that language's store
                // whatever the detector says ([ngramLanguageOf], ContextModel.languageFor).
                switchNextWordLanguage(detectedLanguage)
            }
            noteDetectionVerdict(detectedLanguage)
        }
    }

    /**
     * Manually detect language from a text sample
     */
    fun detectLanguage(text: String): String? {
        return languageDetector?.detectLanguage(text)
    }

    /**
     * Get the list of recent words used for language detection
     */
    fun getRecentWords(): List<String> {
        return recentWords.toList()
    }

    /**
     * Clear the recent words context
     */
    override fun clearContext() {
        invalidateExactLearningCommit()
        secondaryVerdictFresh = false
        resetWeakReturn()
        // The field ends (flushLearnedData at onFinishInputView) or an explicit edit rewrote it.
        detectionWords?.clear()
        dropLearnWindow()
    }

    override fun learnWindowLastWord(): String? {
        refreshLearningEpoch()
        return recentWords.lastOrNull()
    }

    override fun learnWindowEndsWith(word: String): Boolean {
        refreshLearningEpoch()
        return recentWords.lastOrNull() == word.lowercase().trim()
    }

    /**
     * Autocorrect-undo rollback (2026-08-06): the user REJECTED an autocorrect
     * whose result had already been fed through the learn funnel by
     * [addWordToContext]. Removes the rejected word from the rolling learn
     * window and decrements the n-grams its commit recorded, so:
     * - the undo's replacement commit cannot learn a bogus
     *   `rejected → original` pair (the rejected word is gone from the window),
     * - the `previous → rejected` pair's frequency returns to its pre-commit
     *   value (a once-mislearned pair stays below the ≥2 confidence floors).
     *
     * The store decrement runs only under the SAME gate conditions the learn
     * used ([LearningGate.canLearnContext] + the per-field incognito flag) —
     * if the original record was suppressed, nothing is decremented, so
     * legitimately-accumulated frequencies are never reduced.
     *
     * The personalization vocabulary's +1 for the rejected word is rolled back too,
     * under [LearningGate.canLearnPersonalization] (the gate its record used). This was
     * once left in place as "benign" because final autocorrect only produces dictionary
     * words — but a rejected SWIPE auto-insert ("got" when the user meant "git") is
     * exactly the case where the +1 is wrong, and the vocabulary count now also feeds
     * [LearnableWordPolicy]'s repeat tally. ORDER: the n-grams are un-recorded FIRST,
     * with the tally still including this commit, so the policy judges the rollback
     * exactly as it judged the record.
     *
     * Target: the newest window entry when it is [word]; otherwise the one-slot
     * [lastRecordedCommit] when it recorded [word] in the current language (a
     * sentence boundary cleared the window in between). No-op otherwise — e.g. a
     * session flush / password boundary ([clearContext]) or a newer commit, and
     * a second rollback of the same commit (the slot is consumed).
     *
     * @param word the autocorrected word being undone (as committed)
     * @param fieldAllowsPersonalizedLearning the active field's incognito flag,
     *   as passed to [addWordToContext] for the original commit
     */
    override fun rollbackCommittedWord(word: String, fieldAllowsPersonalizedLearning: Boolean) {
        // A gate change since the commit drops the window and the records first (#2).
        refreshLearningEpoch()
        invalidateExactLearningCommit()
        val normalized = word.lowercase().trim()
        val inWindow = recentWords.isNotEmpty() && recentWords.last() == normalized
        // Window cleared since the commit (a sentence boundary, or the detected language switch
        // this very commit triggered): undo from the one-slot record, in the store the commit
        // wrote to. Only while the same primary dictionary is loaded, so the learnability
        // predicate below is the one the record used.
        val recorded = lastRecordedCommit?.takeIf { it.word == normalized && it.dictionaryLanguage == dictionaryLanguage }
        // The store: the active one (null) for the live window, the commit's own for the record.
        val window: List<String>
        val storeLanguage: String?
        when {
            inWindow -> { window = recentWords.takeLast(LearningGate.CONTEXT_WINDOW); storeLanguage = null }
            recorded != null -> { window = recorded.window; storeLanguage = recorded.language }
            else -> return
        }
        // Consumed; the commit before it is the newest record again (#5) when this was the newest.
        lastRecordedCommit = priorRecordedCommit.takeIf { lastRecordedCommit?.word == normalized }
        priorRecordedCommit = null

        val master = (config?.on_device_learning_enabled ?: false) && fieldAllowsPersonalizedLearning
        val contextAware = config?.context_aware_predictions_enabled ?: false
        if (LearningGate.canLearnContext(master, contextAware) && window.size >= 2) {
            // Same predicate as the record, so a skipped (unlearnable) n-gram is not decremented.
            // Before 2026-11-26 a record from another next-word language was dropped: the wrong
            // word whose commit made Auto-Detect switch kept its pair in the old language's store.
            contextModel?.rollbackCommit(window, learnableWordPolicy::isLearnable, storeLanguage)
        }
        val personalized = config?.personalized_learning_enabled ?: false
        // Only a commit the write gate let record (D5): an out-of-dictionary word's stored count
        // (from before 2026-11-29, or from while its custom dictionary was present) is not this
        // commit's, and is never touched.
        if (LearningGate.canLearnPersonalization(master, personalized) && learnableWordPolicy.isLearnable(normalized)) {
            personalizationEngine?.unrecordWordTyped(normalized)
        }
        if (inWindow) recentWords.removeAt(recentWords.size - 1)
    }

    /**
     * Sentence boundary hook (2026-08-06, audit §4.6): called when the user types
     * sentence-final punctuation (`.` `?` `!`). Clears the learning window so
     * [addWordToContext]'s recordSequence never learns bigrams that span a
     * sentence boundary (cross-boundary pairs are noise for both context boosting
     * and next-word generation).
     */
    override fun onSentenceBoundary() {
        invalidateExactLearningCommit()
        // The verdict was the ended sentence's; the next commit re-detects over [detectionWords],
        // which a sentence boundary keeps (audit B1), as it keeps a weak return under way.
        secondaryVerdictFresh = false
        recentWords.clear()
    }

    /**
     * Fable re-check 2026-11-27 (#2): a failed field proof closed the window but kept both
     * records, so the next commit moved the old field's record to the prior slot, where rolling
     * the new word back revived it.
     */
    override fun forgetLearnWindow() {
        onSentenceBoundary()
        dropLearnWindow()
    }

    /**
     * Next-word prediction support (audit 2026-08-06 §4): learned continuations
     * for the given committed-word context, ranked by conditional probability.
     * Empty when the context LM is disabled or has no data for the context.
     */
    /**
     * Learned evidence for each word of a swipe slate, or **null** when rescoring must not run.
     *
     * Step 2 of `docs/specs/ctc-context-rescoring-and-tunables.md`. Mirrors
     * [getNextWordCandidates]: the M2 fail-closed gating lives HERE, in the class that owns the
     * config reference, so no caller can reach the learned stores without passing it.
     *
     * ## null vs a list of nulls — the distinction is load-bearing
     *
     * - **null** = do not rescore at all. The caller must pass its slate through untouched, by
     *   reference. Returned when the gate fails or the stores are not resident.
     * - **a list containing [SwipeContextRescorer.Evidence.NONE]** = rescore; these particular
     *   candidates simply had no confident learned continuation. That is the ordinary case, and
     *   an all-NONE list yields the identity ordering anyway, since every boost is then neutral.
     *
     * Collapsing the two would make "learning is off" indistinguishable from "learning is on but
     * knows nothing" — and the privacy contract is that the OFF output is byte-identical to
     * today's, produced by not running rather than by running to a no-op.
     *
     * ## Why the store-residency check is not merely an optimisation
     *
     * The first access to a language's n-gram tables builds them from persisted storage. This
     * runs on the MAIN THREAD during a swipe, where that load is the documented cause of
     * first-swipe jank, so a cold store means SKIP — never block. The next-word append path warms
     * the stores on the executor moments later, so the cost is at most one unrescored swipe.
     *
     * @param words the slate, already in display form (`"don't"`, `"café"`).
     * @param contextWords preceding words, oldest first, as the stores key them.
     */
    override fun getSwipeContextEvidence(
        words: List<String>,
        contextWords: List<String>,
    ): List<SwipeContextRescorer.Evidence>? {
        if (words.isEmpty() || contextWords.isEmpty()) return null

        // A completion read (G3, 2026-11-29): the completions switch, the field; null config
        // fails CLOSED (M2).
        if (!canReadLearnedForCompletions()) return null

        val model = contextModel ?: return null
        if (!model.isLoadedInMemory()) return null

        // D2 use gate: learned pairs count only between combined-dictionary words.
        val learnedContext = learnedContextOf(contextWords)
        if (learnedContext.isEmpty()) return words.map { SwipeContextRescorer.Evidence.NONE }
        return words.map { word ->
            if (!isInCombinedDictionary(word)) return@map SwipeContextRescorer.Evidence.NONE
            val continuation = model.getContextEvidence(word.lowercase(), learnedContext)
                ?: return@map SwipeContextRescorer.Evidence.NONE
            SwipeContextRescorer.Evidence(
                // The REAL boost function, not a local copy of `(1 + p)^2`: the formula, its
                // exponent and its clamp must have exactly one definition.
                boost = model.boostFor(continuation).toDouble(),
                frequency = continuation.frequency,
                probability = continuation.probability,
            )
        }
    }

    override fun getNextWordCandidates(
        contextWords: List<String>,
        maxResults: Int
    ): List<tribixbite.cleverkeys.contextaware.ContextContinuation> {
        // G3 (2026-11-29): the next-word switch (and in a private field its own switch) decides
        // this read, not the learning master. Null config fails CLOSED (M2).
        if (!canReadLearnedForNextWord()) return emptyList()
        // D2 use gate (2026-11-29): a learned pair/triple is read only through context words of
        // the combined dictionary, and offers only words of it (NextWordPredictor filters the
        // candidates by [isInDictionary] too). Evaluated live: nothing stored is removed.
        val learnedContext = learnedContextOf(contextWords)
        if (learnedContext.isEmpty()) return emptyList()
        val candidates = contextModel?.getNextWordCandidates(learnedContext, maxResults)
            ?.filter { isInCombinedDictionary(it.word) } ?: return emptyList()
        val disabled = detectedNextWordDisabled() ?: return candidates
        return candidates.filterNot { isDisabledIn(disabled, it.word) }
    }

    /**
     * The disabled words of the Auto-Detect NEXT-WORD language when it is not the loaded
     * dictionary's language, else null (2026-11-26). An Auto-Detect switch moves only the
     * next-word language ([switchNextWordLanguage]); [isWordDisabled], which the next-word filter
     * (`NextWordPredictor.candidatesFor`) asks, keeps reading the PRIMARY dictionary's list, so a
     * word disabled in the detected language's Dictionary Manager tab came back as its next-word
     * continuation. Back on the primary this is null and that filter alone applies, as before.
     *
     * The loaded secondary's list ([secondaryDisabledWords], published with its index) when the
     * detected language is the secondary; otherwise (its index not published yet) the stored list,
     * read once per language and kept until the next switch or Dictionary Manager reload.
     */
    private fun detectedNextWordDisabled(): Set<String>? {
        val language = currentLanguage
        if (language == dictionaryLanguage) return null
        if (language == secondaryLanguageCode) return secondaryDisabledWords
        detectedDisabledCache?.let { (cachedLanguage, words) -> if (cachedLanguage == language) return words }
        return readSecondaryDisabledWords(language).also { detectedDisabledCache = language to it }
    }

    /** [detectedNextWordDisabled]'s stored-list read for a language whose index is not loaded. */
    @Volatile
    private var detectedDisabledCache: Pair<String, Set<String>>? = null

    /**
     * [word] (lowercased) or its apostrophe-free key is in [disabled]: every bundled dictionary
     * stores a contraction apostrophe-free (`geht's` under `gehts`), and Dictionary Manager disables
     * that key, as `NextWordPredictor.candidatesFor` checks for the primary.
     */
    private fun isDisabledIn(disabled: Set<String>, word: String): Boolean {
        if (disabled.isEmpty()) return false
        val lower = word.lowercase()
        if (lower in disabled) return true
        val key = NextWordPredictor.apostropheFreeKey(lower) ?: return false
        return key in disabled
    }

    /**
     * ARC-020 cold start: the SHIPPED static continuations of the last context
     * word, used only to FILL next-word slots the learned store could not.
     *
     * Deliberately carries NO LearningGate check, unlike every read above it.
     * This is not learned or personal data — it is the same read-only asset for
     * every install, so gating it on the learning prefs would be theatre.
     *
     * Two-tier contract (2026-09-26): the seed is the next-word STATIC tier. Its
     * only reader is `NextWordPredictor.candidatesFor`, which calls it once
     * `NextWordPredictor.decideTiers` has opened `TierGate.showStatic` — the
     * feature pref, word prediction, and the suggestion-bar guards (not a
     * password field, no special prompt showing, not Termux, non-empty context).
     * It is deliberately read with on-device learning OFF, with context-aware
     * predictions OFF and in an incognito field, where it is the whole bar; only
     * the LEARNED tier (`TierGate.useLearned`) needs those. No call site reads it
     * directly — pinned by `LearningWiringDriftTest`.
     *
     * @return continuations ranked best-first; empty when the context is empty,
     *   the language has no static data, or the previous word is unknown
     */
    override fun getStaticNextWordSeed(
        contextWords: List<String>,
        maxResults: Int
    ): List<StaticBigramSeed.Continuation> {
        val prevWord = contextWords.lastOrNull() ?: return emptyList()
        val seed = bigramModel?.getPredictions(prevWord, maxResults) ?: emptyList()
        // D2: the model spells Germany's way (`straße`); with Swiss spelling the dictionary the
        // seed is checked against does not, so the continuations are shown respelled, a twin once.
        // By the NEXT-WORD language's flag (audit B3): a German next-word language detected over an
        // English primary was folded by English's (never), and next-word then dropped `straße`
        // because German's own lexicon holds `strasse`.
        val fold = if (currentLanguage == dictionaryLanguage) primarySwissSpelling else swissSpellingFor(context, currentLanguage)
        val shown = if (!fold) seed else SwissSpelling.foldDistinct(seed, { it.word }) { c, word -> c.copy(word = word) }
        // A detected next-word language's own disabled words (2026-11-26, [detectedNextWordDisabled]).
        val disabled = detectedNextWordDisabled() ?: return shown
        return shown.filterNot { isDisabledIn(disabled, it.word) }
    }

    /**
     * Personalization boost (0..6) for a word — 0 when the next-word "use learned data" switch
     * is off for this field (G3, 2026-11-29), or the word is unknown. Used by next-word
     * re-ranking only.
     */
    override fun getPersonalizationBoostFor(word: String): Float {
        // Null config fails CLOSED (M2).
        if (!canReadLearnedForNextWord()) return 0f
        // D2 use gate: an out-of-dictionary word's usage is no evidence.
        if (!isInCombinedDictionary(word)) return 0f
        return personalizationEngine?.getPersonalizationBoost(word) ?: 0f
    }

    /**
     * D2: whether the PUBLISHED primary lexicon was loaded with Swiss German spelling
     * ([SwissSpelling]: `ss` for `ß`). Set with the lexicon it describes (the sync load, and the
     * async load's main-thread swap), so the next-word seed is respelled exactly while the
     * dictionary it is checked against is.
     */
    @Volatile
    private var primarySwissSpelling: Boolean = false

    /**
     * Checkpoint all learned data (context LM bigrams + personalization vocabulary)
     * to persistent storage. Asynchronous flush of the debounced write-back stores;
     * cheap no-op when nothing is dirty.
     *
     * Called from the two lifecycle boundaries that remain after ARC-079 deleted
     * DictionaryManager's predictor cache: input-view finish (CleverKeysService →
     * PredictionCoordinator.flushLearnedData) and coordinator shutdown
     * (PredictionCoordinator.shutdown).
     */
    override fun persistLearnedData() {
        contextModel?.save()
        personalizationEngine?.persist()
    }

    /**
     * Load dictionary from language packs or assets.
     * v1.2.5 FIX: Also checks installed language packs (issue #63 root cause)
     */
    fun loadDictionary(context: Context, language: String) {
        if (closed) return
        asyncLoader.cancel()
        dictionary.get().clear()
        prefixIndex.get().clear()
        invalidateAutocorrectBuckets()
        // C-9 (2026-09-06 audit): the per-word user state describes the OUTGOING
        // dictionary. Without these clears, language A's proper-noun casing kept
        // rewriting language B's predictions (en "LaTeX" restyling fr "latex"), and
        // stale shadow entries could restore a wrong-language base value.
        userWordOriginalCase.clear()
        shadowedBaseFrequencies.clear()
        customAndUserWords = emptySet()
        realWordContractionKeys = emptySet()

        var loadedBinary = false

        // v1.2.5 FIX: First try loading from installed language packs
        // This fixes autocorrect for languages only available via language pack (e.g., Dutch)
        // Without this, WordPredictor's dictionary would be empty and autocorrect would
        // incorrectly "correct" valid swipe predictions (issue #63)
        try {
            val packManager = LanguagePackManager.getInstance(context)
            val dictFile = packManager.getDictionaryPath(language)
            if (dictFile != null) {
                loadedBinary = BinaryDictionaryLoader.loadDictionaryWithPrefixIndexFromFile(
                    dictFile, dictionary.get(), prefixIndex.get()
                )
                if (loadedBinary) {
                    Log.i(TAG, "Loaded dictionary from language pack: $language (${dictionary.get().size} words)")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to load from language pack: $language", e)
        }

        // Fall back to bundled assets if language pack not available
        if (!loadedBinary) {
            // OPTIMIZATION: Try binary format first (5-10x faster than JSON)
            // Binary format includes pre-built prefix index, eliminating runtime computation
            val binaryFilename = "dictionaries/${language}_enhanced.bin"
            loadedBinary = BinaryDictionaryLoader.loadDictionaryWithPrefixIndex(
                context, binaryFilename, dictionary.get(), prefixIndex.get()
            )

            if (loadedBinary) {
                Log.i(TAG, "Loaded binary dictionary from assets with ${dictionary.get().size} words and ${prefixIndex.get().size} prefixes")
            }
        }

        if (!loadedBinary) {
            // Fall back to JSON format if binary not available
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Binary dictionary not available, falling back to JSON")

            val jsonFilename = "dictionaries/${language}_enhanced.json"
            try {
                val reader = BufferedReader(InputStreamReader(context.assets.open(jsonFilename)))
                val jsonBuilder = StringBuilder()
                reader.useLines { lines ->
                    lines.forEach { jsonBuilder.append(it) }
                }

                // Parse JSON object
                val jsonDict = JSONObject(jsonBuilder.toString())
                val keys = jsonDict.keys()
                while (keys.hasNext()) {
                    val word = keys.next().lowercase()
                    val frequency = jsonDict.getInt(word)
                    // Frequency is 128-255, scale to 100-10000 range for better scoring
                    val scaledFreq = 100 + ((frequency - 128) / 127.0 * 9900).toInt()
                    dictionary.get()[word] = scaledFreq
                }
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Loaded JSON dictionary: $jsonFilename with ${dictionary.get().size} words")
            } catch (e: Exception) {
                // No JSON lexicon either — and there is no further fallback. The historical
                // "${language}_enhanced.txt" branch was dead code: no *_enhanced.txt asset ever
                // shipped, so it always threw straight into its own error log. Language-pack
                // and _enhanced.bin sources were already tried above.
                Log.e(TAG, "Failed to load dictionary for '$language': no bundled bin/json asset", e)
            }

            // Build prefix index for fast lookup (only needed if JSON/text was loaded)
            buildPrefixIndex()
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Built prefix index: ${prefixIndex.get().size} prefixes for ${dictionary.get().size} words")
        }

        // D2: Swiss German spelling, on the shipped list only — BEFORE the user's words join
        // the map, so a custom `Straße` keeps its ß.
        primarySwissSpelling = foldSwissSpelling(context, dictionary.get(), prefixIndex.get(), language)

        // Load custom words and user dictionary (additive to main dictionary)
        // OPTIMIZATION v2: Use incremental prefix index updates instead of full rebuild
        // v1.1.90: Pass language to filter UserDictionary by locale
        val customWords = loadCustomAndUserWords(context, language)
        customAndUserWords = customWords  // Track for disabled-word override check

        // Add custom words to prefix index (incremental update)
        if (customWords.isNotEmpty()) {
            if (loadedBinary) {
                // Binary format: prefix index is pre-built, just add custom words
                addToPrefixIndex(customWords)
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                    Log.d(TAG, "Added ${customWords.size} custom words to prefix index incrementally")
                }
            } else {
                // JSON/text format: prefix index needs full rebuild anyway (includes custom words)
                buildPrefixIndex()
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                    Log.d(TAG, "Built prefix index with custom words: ${prefixIndex.get().size} prefixes")
                }
            }
        }

        // v1.2.7: Load contraction keys (apostrophe-free forms) into primary dictionary
        // This allows typing "dont" or "cant" to find "don't" or "can't" in predictions
        val contractionKeysAdded = loadPrimaryContractionKeys(context, language)
        if (contractionKeysAdded > 0) {
            Log.i(TAG, "Added $contractionKeysAdded contraction keys to primary prefix index for '$language'")
        }

        // Persian/Kurdish lookup fold (decision (c)): keys are stored folded, like queries.
        foldLoadedKeys(dictionary.get(), prefixIndex.get(), language)
        customAndUserWords = customAndUserWords.mapTo(HashSet()) { ArabicScriptFold.fold(it, language) }

        // Which list words are another language's: autocorrect never corrects to them unless that
        // language is active too (CorrectionTargets).
        wordOrigins = readWordOrigins(context, language)

        // Set the N-gram model language to match the dictionary
        setLanguage(language)
    }

    /**
     * [language]'s bundled origin table, or [WordOrigins.NONE] when it ships none (every imported
     * language pack) or the asset cannot be read (logged: corrections then behave as before).
     */
    private fun readWordOrigins(context: Context, language: String): WordOrigins {
        val stream = try {
            context.assets.open(WordOrigins.assetName(language))
        } catch (e: java.io.FileNotFoundException) {
            return WordOrigins.NONE
        } catch (e: java.io.IOException) {
            Log.w(TAG, "Word origins for '$language' unreadable", e)
            return WordOrigins.NONE
        }
        return try {
            stream.bufferedReader().use { WordOrigins.parse(it) }
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Word origins for '$language' malformed; every word treated as native", e)
            WordOrigins.NONE
        }
    }

    /**
     * Load dictionary asynchronously on background thread.
     *
     * OPTIMIZATION: Prevents UI freezes during dictionary loading.
     * The callback will be invoked on the main thread when loading completes.
     *
     * @param context Android context for asset access
     * @param language Language code (e.g., "en")
     * @param callback Callback for load completion (optional, can be null)
     */
    override fun loadDictionaryAsync(context: Context, language: String, callback: Runnable?) {
        if (closed) return
        // v1.2.0: Don't ignore reload requests - AsyncDictionaryLoader will cancel previous task
        // This fixes language toggle not reloading dictionary when initial load is in progress
        if (isLoadingState) {
            Log.i(TAG, "Dictionary load in progress, will cancel and reload for '$language'")
        }

        isLoadingState = true
        asyncLoader.loadDictionaryAsync(context, language, object : AsyncDictionaryLoader.LoadCallback {
            // Build metadata beside the private dictionary. Cancelled work must never mutate
            // the serving language's case/alias/custom-word state before publication.
            private val loadedCase = mutableMapOf<String, String>()
            private val loadedBaseFrequencies = mutableMapOf<String, Int>()
            private val loadedAliases = mutableMapOf<String, String>()
            private val loadedRealWordAliases = mutableSetOf<String>()
            private var loadedCustomWords: Set<String> = emptySet()
            /** The list's word origins, read beside it and published with it ([wordOrigins]). */
            private var loadedOrigins: WordOrigins = WordOrigins.NONE
            /** D2: whether this load respelled the list ([primarySwissSpelling] once published). */
            private var loadedSwissSpelling = false

            override fun onLoadStarted(lang: String) {
                isLoadingState = true
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Started async dictionary load: $lang")
            }

            override fun onLoadCustomWords(
                ctx: Context,
                dictionary: MutableMap<String, Int>,
                prefixIndex: MutableMap<String, MutableSet<String>>
            ): Set<String> {
                // OPTIMIZATION v4 (perftodos4.md): This runs on BACKGROUND THREAD!
                // D2: Swiss German spelling, on the shipped list only — the maps hold nothing of
                // the user's yet, so a custom `Straße` keeps its ß.
                loadedSwissSpelling = foldSwissSpelling(ctx, dictionary, prefixIndex, language)

                // Load custom words into the maps before they're swapped on main thread
                // v1.1.90: Pass language to filter UserDictionary by locale
                val customWords = loadCustomAndUserWordsIntoMap(
                    ctx, dictionary, language, loadedCase, loadedBaseFrequencies
                )
                loadedCustomWords = customWords

                // Add custom words to prefix index
                if (customWords.isNotEmpty()) {
                    addToPrefixIndexForMap(customWords, prefixIndex)
                }

                // v1.2.7: Load contraction keys (apostrophe-free forms) for primary language
                // This allows typing "dont" or "cant" to find "don't" or "can't"
                val contractionKeys = loadContractionKeysIntoMaps(ctx, dictionary, prefixIndex, language, loadedAliases, loadedRealWordAliases)
                if (contractionKeys > 0) {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Added $contractionKeys contraction keys during async load for '$language'")
                }

                // Persian/Kurdish lookup fold (decision (c)), before publication.
                foldLoadedKeys(dictionary, prefixIndex, language)
                val foldedCustomWords = customWords.mapTo(HashSet()) { ArabicScriptFold.fold(it, language) }
                loadedCustomWords = foldedCustomWords
                loadedOrigins = readWordOrigins(ctx, language)

                return foldedCustomWords
            }

            override fun onLoadComplete(
                dictionary: Map<String, Int>,
                prefixIndex: Map<String, Set<String>>
            ) {
                // OPTIMIZATION v4 (perftodos4.md): ATOMIC SWAP on main thread
                // Dictionary parsing and indexing happened on the background thread. Swap
                // the large maps, then publish their accompanying user-word metadata.

                // Replace the complete dictionary/index references without copying their entries.
                @Suppress("UNCHECKED_CAST")
                this@WordPredictor.dictionary.set(dictionary as MutableMap<String, Int>)
                @Suppress("UNCHECKED_CAST")
                this@WordPredictor.prefixIndex.set(prefixIndex as MutableMap<String, MutableSet<String>>)
                invalidateAutocorrectBuckets()

                customAndUserWords = loadedCustomWords
                primarySwissSpelling = loadedSwissSpelling
                userWordOriginalCase.clear()
                userWordOriginalCase.putAll(loadedCase)
                shadowedBaseFrequencies.clear()
                shadowedBaseFrequencies.putAll(loadedBaseFrequencies)
                contractionAliases = loadedAliases
                realWordContractionKeys = loadedRealWordAliases
                wordOrigins = loadedOrigins

                // Set the N-gram model language
                setLanguage(language)

                isLoadingState = false
                // Counts only (learning-toggle audit G5, 2026-11-29): the map also holds custom and
                // user-dictionary words, so a sample of its keys could put a personal word in logcat.
                Log.i(TAG, "Async dictionary load complete for '$language': ${this@WordPredictor.dictionary.get().size} words, " +
                    "${this@WordPredictor.prefixIndex.get().size} prefixes")
                MemoryProbe.mark("primary.dictionary", settle = true) {
                    val idx = this@WordPredictor.prefixIndex.get()
                    "lang=$language words=${this@WordPredictor.dictionary.get().size} " +
                        "prefixes=${idx.size} setEntries=${idx.values.sumOf { it.size }}"
                }

                callback?.run()
            }

            override fun onLoadFailed(lang: String, error: Exception) {
                isLoadingState = false
                Log.e(TAG, "Async dictionary load failed: $lang", error)

                // Fall back to synchronous loading
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Falling back to synchronous dictionary load")
                loadDictionary(context, lang)

                callback?.run()
            }
        })
    }

    /**
     * Check if dictionary is currently loading.
     *
     * @return true if dictionary is loading asynchronously
     */
    override fun isLoading(): Boolean {
        return isLoadingState
    }

    /**
     * Check if dictionary is ready for predictions.
     *
     * @return true if dictionary is loaded and ready
     */
    fun isReady(): Boolean {
        return !isLoadingState && dictionary.get().isNotEmpty()
    }

    // ==================== v1.1.93: SECONDARY DICTIONARY SUPPORT ====================

    /**
     * Issue #179: schedule [loadSecondaryDictionary] on the shared dictionary-loader thread.
     *
     * This is the ONLY form the [Predictor] interface exposes, because every consumer
     * (`PredictionCoordinator`'s IME-create path and the multilang preference listeners) calls
     * from the MAIN thread — and for a user whose secondary language is an imported language
     * pack, the blocking load reads and indexes the whole pack, which used to happen inside
     * `onCreate` on every IME process create.
     *
     * `"none"`/empty unloads IMMEDIATELY on the caller's thread (a pair of field writes), so
     * toggling multilang off still takes effect for the very next keystroke. Until a real load
     * completes, predictions simply lack secondary words — exactly the pre-existing async
     * contract of the primary dictionary ([loadDictionaryAsync]).
     */
    override fun loadSecondaryDictionaryAsync(language: String, callback: Runnable?) {
        if (closed) return
        if (language == "none" || language.isEmpty()) {
            unloadSecondaryDictionary()
            callback?.run()
            return
        }
        asyncLoader.runOffMain {
            val index = buildSecondaryDictionary(language)
            Runnable {
                if (index != null) {
                    publishSecondary(index, language, readSecondaryDisabledWords(language))
                }
                callback?.run()
            }
        }
    }

    /** [language]'s disabled words for its candidates ([secondaryDisabledSet]); empty if unreadable. */
    private fun readSecondaryDisabledWords(language: String): Set<String> {
        val ctx = context ?: return emptySet()
        return try {
            val prefs = DirectBootAwarePreferences.get_shared_preferences(ctx)
            secondaryDisabledSet(
                // D2: a German secondary list respelled the Swiss way is disabled the same way.
                SwissSpelling.foldDisabled(
                    swissSpellingFor(ctx, language),
                    prefs.getStringSet(LanguagePreferenceKeys.disabledWordsKey(language), emptySet()) ?: emptySet(),
                ),
                prefs.getString(LanguagePreferenceKeys.customWordsKey(language), "{}") ?: "{}",
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to read the secondary language's disabled words: $language", e)
            emptySet()
        }
    }

    /**
     * Whether a secondary-language candidate is disabled: in the primary language, as before
     * ([isWordDisabled]), or in its own language ([secondaryDisabledWords]).
     */
    private fun isSecondaryWordDisabled(word: String): Boolean =
        (disabledWords.isNotEmpty() && isWordDisabled(word)) || word.lowercase() in secondaryDisabledWords

    /**
     * Load a secondary language dictionary for bilingual touch typing.
     *
     * Uses NormalizedPrefixIndex (V2 format) for accent-aware lookups.
     * Secondary dictionary words will be included in touch typing predictions.
     *
     * **Blocking and I/O-bound — reads the langpack/asset and builds the index on the calling
     * thread. Never call on the main thread; use [loadSecondaryDictionaryAsync]** (issue #179).
     *
     * @param language Language code (e.g., "es", "fr", "de")
     * @return true if loaded successfully
     */
    fun loadSecondaryDictionary(language: String): Boolean {
        if (language == "none" || language.isEmpty()) {
            unloadSecondaryDictionary()
            return true
        }

        if (closed) return false
        asyncLoader.cancelSecondary()
        val index = buildSecondaryDictionary(language) ?: return false
        publishSecondary(index, language, readSecondaryDisabledWords(language))
        return true
    }

    /** Build privately; only the request's guarded completion publishes async results. */
    private fun buildSecondaryDictionary(language: String): NormalizedPrefixIndex? {
        val ctx = context ?: return null

        try {
            Log.i(TAG, "Loading secondary dictionary for touch typing: $language")

            // Try language pack first, then bundled assets
            val packManager = LanguagePackManager.getInstance(ctx)
            val packPath: java.io.File? = packManager.getDictionaryPath(language)

            val index = NormalizedPrefixIndex(language)
            val loaded = if (packPath != null) {
                BinaryDictionaryLoader.loadIntoNormalizedIndexFromFile(packPath, index)
            } else {
                val filename = "dictionaries/${language}_enhanced.bin"
                BinaryDictionaryLoader.loadIntoNormalizedIndex(ctx, filename, index)
            }

            if (loaded && index.size() > 0) {
                MemoryProbe.mark("secondary.binaryIndex", settle = true) {
                    "lang=$language words=${index.size()} normalized=${index.normalizedCount()}"
                }

                // D2: Swiss German spelling for a German SECONDARY list, before the user's
                // words are added (theirs are never respelled).
                if (swissSpellingFor(ctx, language)) {
                    val respelled = index.respellCanonicals(SwissSpelling::fold)
                    Log.i(TAG, "Swiss spelling for secondary '$language': $respelled words respelled")
                }

                // v1.1.94: Also load custom words for secondary language
                val customWordsAdded = loadSecondaryCustomWords(ctx, index, language) +
                    // The Android user dictionary's words of that locale too, as the primary
                    // merges them (2026-11-30: the secondary is a full member of the combined
                    // dictionary, D2/D5). A failed read is empty, as for the primary.
                    (UserDictionaryWords.read(ctx, language).orEmpty().onEach { (word, frequency) ->
                        checkDictionaryLoadInterrupted()
                        addSecondaryUserWord(index, word, frequency)
                    }.size)

                // v1.2.6: Also add contraction keys (apostrophe-free forms) for secondary language
                // This allows typing "dont" to find "don't" in secondary English dictionary
                val contractionsAdded = loadSecondaryContractionKeys(ctx, index, language)
                MemoryProbe.mark("secondary.contractionKeys", settle = true) {
                    "lang=$language added=$contractionsAdded custom=$customWordsAdded"
                }

                Log.i(TAG, "Secondary dictionary loaded: $language (${index.size()} words, +$customWordsAdded custom, +$contractionsAdded contractions)")
                return index
            } else {
                Log.w(TAG, "Failed to load secondary dictionary: $language")
                return null
            }
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error loading secondary dictionary: $language", e)
            return null
        }
    }

    /**
     * Unload the secondary dictionary to free memory.
     */
    override fun unloadSecondaryDictionary() {
        asyncLoader.cancelSecondary()
        publishSecondary(null, "none", emptySet())
        Log.i(TAG, "Unloaded secondary dictionary for touch typing")
    }

    /**
     * v1.1.94: Load custom words for secondary language into NormalizedPrefixIndex.
     *
     * @param context Android context
     * @param index The NormalizedPrefixIndex to add words to
     * @param language Language code for custom words key
     * @return Number of custom words added
     */
    private fun loadSecondaryCustomWords(context: Context, index: NormalizedPrefixIndex, language: String): Int {
        var count = 0
        try {
            val prefs = DirectBootAwarePreferences.get_shared_preferences(context)
            val customWordsKey = LanguagePreferenceKeys.customWordsKey(language)
            val customWordsJson = prefs.getString(customWordsKey, "{}") ?: "{}"

            if (customWordsJson != "{}") {
                val jsonObj = JSONObject(customWordsJson)
                val keys = jsonObj.keys()

                while (keys.hasNext()) {
                    checkDictionaryLoadInterrupted()
                    val word = keys.next()
                    val frequency = jsonObj.optInt(word, 1000)
                    // Wave U2: the stored value is on the 1..255 user scale
                    // (UserWordFrequency), and the secondary index wants a RANK
                    // (0 = most common). 255 − stored maps the add-word default
                    // (255) to rank 0; the old `255 − freq/4000` assumed a ~1M
                    // scale and sent every stored value to rank ~255 (worst).
                    addSecondaryUserWord(index, word, frequency)
                    count++
                }

                if (count > 0) {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Added $count custom words to secondary index for '$language'")
                }
            }
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load secondary custom words for '$language'", e)
        }
        return count
    }

    /**
     * v1.2.7: Load contraction keys into provided maps (for async loading path).
     * This variant accepts maps as parameters instead of using instance fields.
     *
     * @param context Android context
     * @param targetDict Dictionary map to add contraction aliases to
     * @param targetPrefixIndex Prefix index to add lookup keys to
     * @param language Language code
     * @return Number of contraction keys added
     */
    private fun loadContractionKeysIntoMaps(
        context: Context,
        targetDict: MutableMap<String, Int>,
        targetPrefixIndex: MutableMap<String, MutableSet<String>>,
        language: String,
        aliases: MutableMap<String, String>,
        realWords: MutableSet<String>
    ): Int {
        var count = 0
        try {
            val packManager = LanguagePackManager.getInstance(context)
            val packFile = packManager.getContractionsPath(language)
            val fromPack = packFile != null

            val inputStream = if (packFile != null) {
                packFile.inputStream()
            } else {
                try {
                    context.assets.open("dictionaries/contractions_$language.json")
                } catch (e: java.util.concurrent.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return 0
                }
            }

            run {
                aliases.clear()

                // Streaming parse — see [ContractionJsonReader]. The restored fr/it files hold
                // ~18k/~21k mappings, so the old whole-file-into-String parse was a multi-MB
                // transient spike on every dictionary load.
                ContractionJsonReader.forEachEntry(inputStream) { withoutApostrophe, withApostrophe ->
                    checkDictionaryLoadInterrupted()
                    // Skip real English words that are also contraction bases
                    if (withoutApostrophe in REAL_WORD_CONTRACTION_BASES) return@forEachEntry

                    // An IMPORTED pack's contractions file is uncurated: a key that is a word
                    // of the pack's own (usually larger) dictionary is a real word, so keep it
                    // and skip the alias (it `luna` -> `l'una`). English is exempt: its list
                    // legitimately holds `dont`/`cest`, and REAL_WORD_CONTRACTION_BASES already
                    // covers its genuine bases.
                    if (fromPack && !language.equals("en", ignoreCase = true) &&
                        withoutApostrophe in targetDict
                    ) {
                        realWords.add(withoutApostrophe)
                        return@forEachEntry
                    }

                    // Base form is NOT a real word → create alias and add to dictionary.
                    // Preserve existing freq (same fix as `loadPrimaryContractionKeys`
                    // — see that function for rationale). The async loader path
                    // would otherwise silently downgrade bare-form contractions.
                    aliases[withoutApostrophe] = withApostrophe
                    targetDict[withoutApostrophe] = targetDict[withApostrophe]
                        ?: targetDict[withoutApostrophe]
                        ?: 5000

                    val maxLen = min(PREFIX_INDEX_MAX_LENGTH, withoutApostrophe.length)
                    for (len in 1..maxLen) {
                        val prefix = withoutApostrophe.substring(0, len)
                        targetPrefixIndex.getOrPut(prefix) { HashSet() }.add(withoutApostrophe)
                    }
                    count++
                }

            }
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load contraction keys for '$language' (async)", e)
        }
        return count
    }

    /**
     * v1.2.7: Load contraction keys (apostrophe-free forms) into PRIMARY dictionary's prefix index.
     * This allows typing "dont" or "cant" to find "don't" or "can't" in typing predictions.
     *
     * The dictionary stores words with apostrophes ("can't"), but the prefix index is keyed
     * by actual prefixes. When user types "cant", prefix lookup can't find "can't" because
     * "cant" is not a prefix of "can'" (the apostrophe breaks the match).
     *
     * This method adds the apostrophe-free form as an alias in the prefix index.
     *
     * @param context Android context
     * @param language Language code
     * @return Number of contraction keys added
     */
    private fun loadPrimaryContractionKeys(context: Context, language: String): Int {
        var count = 0
        try {
            // Try language pack first
            val packManager = LanguagePackManager.getInstance(context)
            val packFile = packManager.getContractionsPath(language)
            val fromPack = packFile != null

            val inputStream = if (packFile != null) {
                packFile.inputStream()
            } else {
                // Try bundled assets
                try {
                    context.assets.open("dictionaries/contractions_$language.json")
                } catch (e: Exception) {
                    // No contractions file for this language - that's OK
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "No contractions file for primary language '$language'")
                    return 0
                }
            }

            run {
                val currentDict = dictionary.get()
                val currentPrefixIndex = prefixIndex.get()
                val aliases = mutableMapOf<String, String>()
                val realWords = mutableSetOf<String>()

                // Streaming parse — see [ContractionJsonReader].
                ContractionJsonReader.forEachEntry(inputStream) { withoutApostrophe, withApostrophe ->
                    // Skip real English words that also happen to be contraction bases
                    // (e.g., "well" should stay "well", not autocorrect to "we'll")
                    if (withoutApostrophe in REAL_WORD_CONTRACTION_BASES) return@forEachEntry

                    // An IMPORTED pack's contractions file is uncurated: a key that is a word
                    // of the pack's own (usually larger) dictionary is a real word, so keep it
                    // and skip the alias (it `luna` -> `l'una`). English is exempt: its list
                    // legitimately holds `dont`/`cest`, and REAL_WORD_CONTRACTION_BASES already
                    // covers its genuine bases.
                    if (fromPack && !language.equals("en", ignoreCase = true) &&
                        currentDict.containsKey(withoutApostrophe)
                    ) {
                        realWords.add(withoutApostrophe)
                        return@forEachEntry
                    }

                    // Base form is NOT a real word (e.g., "dont", "im", "thats", "hes")
                    // → create autocorrect alias and add to dictionary for predictions.
                    //
                    // Preserve any pre-existing frequency for the bare form (loaded
                    // from the binary/JSON dict) rather than overwriting. The
                    // previous `?: 5000` form was destructive: a bare form like
                    // `hadnt` loaded from binary at ≈ 789K freq would be SILENTLY
                    // DOWNGRADED to 5000 (since `currentDict[withApostrophe]` is
                    // null — the apostrophe form is never in the dict). The fall-
                    // through order is now: apostrophe-form freq if present →
                    // existing bare-form freq if present → 5000 anchor. This
                    // preserves both the binary-loaded ranking signal and the
                    // beam-search ranking (OptimizedVocabulary normalizes to 0-1
                    // and multiplied it by a frequency weight, so
                    // higher input freq → slightly better ranking).
                    aliases[withoutApostrophe] = withApostrophe
                    currentDict[withoutApostrophe] = currentDict[withApostrophe]
                        ?: currentDict[withoutApostrophe]
                        ?: 5000

                    // Add to prefix index so typing "don" finds "dont" → "don't"
                    val maxLen = min(PREFIX_INDEX_MAX_LENGTH, withoutApostrophe.length)
                    for (len in 1..maxLen) {
                        val prefix = withoutApostrophe.substring(0, len)
                        currentPrefixIndex.getOrPut(prefix) { HashSet() }.add(withoutApostrophe)
                    }

                    count++
                }

                contractionAliases = aliases
                realWordContractionKeys = realWords
            }

            if (count > 0) {
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Added $count contraction keys to primary prefix index for '$language'")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load primary contraction keys for '$language'", e)
        }
        return count
    }

    /**
     * v1.2.6: Load contraction keys (apostrophe-free forms) into secondary dictionary.
     * This allows typing "dont" to find "don't" in secondary English dictionary.
     *
     * The NormalizedPrefixIndex stores words with apostrophes intact, so prefix search
     * for "dont" won't find "don't". By adding the apostrophe-free form as an alias,
     * both searches will work.
     *
     * @param context Android context
     * @param index The NormalizedPrefixIndex to add keys to
     * @param language Language code
     * @return Number of contraction keys added
     */
    private fun loadSecondaryContractionKeys(
        context: Context,
        index: NormalizedPrefixIndex,
        language: String
    ): Int {
        var count = 0
        try {
            // Try language pack first
            val packManager = LanguagePackManager.getInstance(context)
            val packFile = packManager.getContractionsPath(language)

            val inputStream = if (packFile != null) {
                packFile.inputStream()
            } else {
                // Try bundled assets
                try {
                    context.assets.open("dictionaries/contractions_$language.json")
                } catch (e: java.util.concurrent.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // No contractions file for this language - that's OK
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "No contractions file for secondary language '$language'")
                    return 0
                }
            }

            // Keys only: the display form is not needed here (the index stores the
            // apostrophe-free surface), and streaming avoids materializing the whole file —
            // this is the exact call that ran out of heap on a 256 MB device.
            count = ContractionJsonReader.forEachKey(inputStream) { withoutApostrophe ->
                checkDictionaryLoadInterrupted()
                // The apostrophe-free form as an alias (its two rules: [addSecondaryContractionKey]).
                addSecondaryContractionKey(index, withoutApostrophe)
            }

            if (count > 0) {
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Added $count contraction keys to secondary index for '$language'")
            }
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load secondary contraction keys for '$language'", e)
        }
        return count
    }

    /**
     * Check if a secondary dictionary is loaded.
     */
    fun hasSecondaryDictionary(): Boolean {
        return secondaryIndex != null
    }

    /**
     * Get the secondary language code.
     */
    fun getSecondaryLanguageCode(): String {
        return secondaryLanguageCode
    }

    /**
     * The languages a correction may come from: the loaded dictionary's and the loaded secondary's
     * (base subtags). [autoCorrect]'s targets and the I-word capital are gated on it, and it is part
     * of the space-commit memo's key.
     */
    override fun correctionLanguages(): Set<String> = currentCorrectionGate().activeLanguages

    /**
     * The published correction gate itself: [refreshCorrectionGate] builds a new one on every
     * dictionary load ([setLanguage], after the maps are published) and every secondary publish.
     * Null in a test double that never published one (it then derives a gate per call, and a
     * per-call identity would make every memo read a miss).
     */
    override fun correctionStateToken(): Any? = correctionGate

    /**
     * Rebuild [correctionGate] for the current origin table and language set. Runs on a dictionary
     * load ([setLanguage], after the origins are published) and on every secondary publish, so
     * the per-keystroke paths only read the field. Cost: one pass over the origin table (≤ 194
     * words).
     */
    private fun refreshCorrectionGate() {
        correctionGate = deriveCorrectionGate()
    }

    private fun deriveCorrectionGate(): CorrectionGate {
        // Both are null only in an Objenesis-built test double (initializers skipped): unknown.
        @Suppress("USELESS_ELVIS")
        val primary: String = dictionaryLanguageOrNull ?: currentLanguage ?: return CorrectionGate.OPEN
        @Suppress("UNNECESSARY_SAFE_CALL", "USELESS_ELVIS")
        val secondary = secondaryLanguageCode?.takeIf { secondaryIndex != null }
        val active = CorrectionLanguages.of(primary, secondary)
        @Suppress("USELESS_ELVIS")
        return CorrectionGate(CorrectionLanguages.base(primary), wordOrigins ?: WordOrigins.NONE, active)
    }

    /**
     * The published gate. A test double built by Objenesis never ran [setLanguage] (its fields are
     * set by reflection), so it derives one per call; production never takes that branch.
     */
    private fun currentCorrectionGate(): CorrectionGate = correctionGate ?: deriveCorrectionGate()

    /**
     * THE correction-target view for [autoCorrect] (see [CorrectionTargets]): the primary list,
     * admitting a word only when it is native, of an active origin language, or the user's. Reused
     * while the serving map, the gate and the user-word set are the same instances (each is
     * replaced, never mutated in place, when it changes), so a keystroke allocates nothing here.
     */
    private fun correctionTargets(): CorrectionTargets {
        val lexicon = dictionary.get()
        val gate = currentCorrectionGate()
        val userWords = liveUserWords()
        correctionTargetsCache?.let { cached ->
            if (cached.lexicon === lexicon && cached.gate === gate && cached.userWords === userWords) return cached
        }
        return CorrectionTargets(
            lexicon = lexicon,
            gate = gate,
            userWords = userWords,
            isAlias = { replaceAliasFor(it) != null },
            maxFrequencyOf = { dictMaxFrequency(lexicon) },
        ).also { correctionTargetsCache = it }
    }

    /**
     * Where a committed correction [word] comes from (`CorrectionLanguageDriftTest`): the primary
     * list through [correctionTargets], else the loaded secondary list. Null when neither holds it.
     */
    internal fun correctionSourceOf(word: String): CorrectionSource? {
        val key = lookupKey(word)
        correctionTargets().sourceOf(key)?.let { return it }
        return if (isInSecondaryLexiconExactly(key)) {
            CorrectionSource.Lexicon(CorrectionLanguages.base(secondaryLanguageCode))
        } else null
    }

    /**
     * Build prefix index for fast word lookup during predictions
     * Creates mapping from prefixes (1-3 chars) to sets of matching words
     * Performance: Reduces 50k iterations per keystroke to ~100-500
     */
    private fun buildPrefixIndex() {
        prefixIndex.get().clear()

        for (word in dictionary.get().keys) {
            // Index prefixes of length 1 to PREFIX_INDEX_MAX_LENGTH (3)
            val maxLen = min(PREFIX_INDEX_MAX_LENGTH, word.length)
            for (len in 1..maxLen) {
                val prefix = word.substring(0, len)
                prefixIndex.get().getOrPut(prefix) { HashSet() }.add(word)
            }
        }
    }

    /**
     * Add words to prefix index (for incremental updates)
     */
    private fun addToPrefixIndex(words: Set<String>) {
        for (word in words) {
            val maxLen = min(PREFIX_INDEX_MAX_LENGTH, word.length)
            for (len in 1..maxLen) {
                val prefix = word.substring(0, len)
                prefixIndex.get().getOrPut(prefix) { HashSet() }.add(word)
            }
        }
    }

    /**
     * Remove words from prefix index (for incremental updates)
     * OPTIMIZATION: Allows removing custom/user words without full rebuild
     */
    private fun removeFromPrefixIndex(words: Set<String>) {
        for (word in words) {
            val maxLen = min(PREFIX_INDEX_MAX_LENGTH, word.length)
            for (len in 1..maxLen) {
                val prefix = word.substring(0, len)
                val prefixWords = prefixIndex.get()[prefix]
                prefixWords?.let {
                    it.remove(word)
                    // Clean up empty prefix sets to save memory
                    if (it.isEmpty()) {
                        prefixIndex.get().remove(prefix)
                    }
                }
            }
        }
    }

    /**
     * Load custom and user words into a specific map instance.
     * Used during async loading to populate new map before atomic swap.
     *
     * OPTIMIZATION v4 (perftodos4.md): Allows loading into new map off main thread,
     * then swapping the entire map atomically instead of putAll() on main thread.
     *
     * v1.1.90: Added language parameter to filter UserDictionary by locale.
     * This prevents English words from appearing in French touch typing predictions.
     *
     * @param context Android context for accessing SharedPreferences and ContentProvider
     * @param targetMap The map to load words into (not dictionary)
     * @param language Language code to filter UserDictionary (e.g., "fr", "de")
     * @return Set of all words loaded (for incremental prefix index updates)
     */
    private fun loadCustomAndUserWordsIntoMap(context: Context, targetMap: MutableMap<String, Int>, language: String = "en"): Set<String> =
        loadCustomAndUserWordsIntoMap(context, targetMap, language, userWordOriginalCase, shadowedBaseFrequencies)

    private fun loadCustomAndUserWordsIntoMap(
        context: Context,
        targetMap: MutableMap<String, Int>,
        language: String,
        originalCase: MutableMap<String, String>,
        baseFrequencies: MutableMap<String, Int>
    ): Set<String> {
        val loadedWords = mutableSetOf<String>()
        // C-9: this is a FULL load into a fresh map (the async language-switch path) —
        // the previous language's case + shadowed-base state must not survive it.
        originalCase.clear()
        baseFrequencies.clear()
        // Wave U2: calibrate stored 1..255 user frequencies onto the base scale
        // already loaded into [targetMap] (see baseFrequencySpanOf).
        val (scaleFloor, scaleCeil) = baseFrequencySpanOf(targetMap)

        try {
            val prefs = DirectBootAwarePreferences.get_shared_preferences(context)

            // 1. Load custom words from SharedPreferences
            // v1.1.92: Use language-specific key (custom_words_${lang}) instead of legacy global key
            val customWordsKey = LanguagePreferenceKeys.customWordsKey(language)
            val customWordsJson = prefs.getString(customWordsKey, "{}") ?: "{}"
            if (customWordsJson != "{}") {
                try {
                    // Parse JSON map: {"word": frequency, ...}
                    val jsonObj = JSONObject(customWordsJson)
                    val keys = jsonObj.keys()
                    var customCount = 0
                    while (keys.hasNext()) {
                        checkDictionaryLoadInterrupted()
                        val originalWord = keys.next()
                        val lowerWord = originalWord.lowercase()
                        val frequency = jsonObj.optInt(originalWord, 1000)
                        // C-3: a custom word about to overwrite a BASE entry records the
                        // base value so deleting the custom word can restore it.
                        if (lowerWord !in loadedWords) {
                            targetMap[lowerWord]?.let { baseFrequencies.putIfAbsent(lowerWord, it) }
                        }
                        // Write the CALIBRATED value to the target map, not dictionary
                        targetMap[lowerWord] =
                            UserWordFrequency.scaleOnto(frequency, scaleFloor, scaleCeil).roundToInt()
                        loadedWords.add(lowerWord)
                        // v1.2.7: Preserve original case for proper nouns (Issue #72)
                        if (originalWord != lowerWord) {
                            originalCase[lowerWord] = originalWord
                        }
                        customCount++
                    }
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                        Log.d(TAG, "Loaded $customCount custom words for '$language' into new map")
                    }
                } catch (e: JSONException) {
                    Log.e(TAG, "Failed to parse custom words JSON", e)
                }
            }

            // 2. Load Android user dictionary
            // The locale-filtered read lives in UserDictionaryWords (ARC-081) — the same rows
            // the swipe adapters now merge into their lexicons, so tap and swipe can never
            // disagree about which personal words exist. Its KDoc owns the filter rationale.
            // A failed read is null; the tap path loads it as empty, as it always has.
            val userRows = UserDictionaryWords.read(context, language).orEmpty()
            for ((originalWord, frequency) in userRows) {
                checkDictionaryLoadInterrupted()
                val lowerWord = originalWord.lowercase()
                // C-3: same shadowed-base recording as the custom-words loop above.
                if (lowerWord !in loadedWords) {
                    targetMap[lowerWord]?.let { baseFrequencies.putIfAbsent(lowerWord, it) }
                }
                // Provider rows are 1..255 too — same calibration as the preference words.
                targetMap[lowerWord] =
                    UserWordFrequency.scaleOnto(frequency, scaleFloor, scaleCeil).roundToInt()
                loadedWords.add(lowerWord)
                // v1.2.7: Preserve original case for proper nouns (Issue #72)
                if (originalWord != lowerWord) {
                    originalCase[lowerWord] = originalWord
                }
            }
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                Log.d(TAG, "Loaded ${userRows.size} user dictionary words for locale '$language' into new map")
            }
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Error loading custom/user words into new map", e)
        }

        return loadedWords
    }

    /**
     * Add words to a specific prefix index map.
     * Used during async loading to populate new index before atomic swap.
     *
     * OPTIMIZATION v4 (perftodos4.md): Allows building prefix index off main thread,
     * then swapping the entire index atomically.
     *
     * @param words Words to add to prefix index
     * @param targetIndex The prefix index to add to (not prefixIndex)
     */
    private fun addToPrefixIndexForMap(words: Set<String>, targetIndex: MutableMap<String, MutableSet<String>>) {
        for (word in words) {
            val maxLen = min(PREFIX_INDEX_MAX_LENGTH, word.length)
            for (len in 1..maxLen) {
                val prefix = word.substring(0, len)
                targetIndex.getOrPut(prefix) { HashSet() }.add(word)
            }
        }
    }

    /**
     * Load custom words and Android user dictionary into predictions
     * Called during dictionary initialization for performance
     *
     * OPTIMIZATION v2: Returns the set of loaded words for incremental prefix index updates
     *
     * v1.1.90: Added language parameter to filter UserDictionary by locale.
     * This prevents English words from appearing in French touch typing predictions.
     *
     * @param context Android context for accessing preferences and content providers
     * @param language Language code to filter UserDictionary (e.g., "fr", "de")
     * @return Set of words that were added to the dictionary
     */
    private fun loadCustomAndUserWords(context: Context, language: String = "en"): Set<String> {
        val loadedWords = mutableSetOf<String>()
        // C-3: on a RELOAD over the serving map, an entry for an already-custom word holds
        // the CUSTOM value — never record that as a "base" frequency. Only a word that was
        // not custom before this call can be shadowing a genuine base entry. On the
        // loadDictionary path this set was reset to empty, so everything qualifies.
        val previousUserWords = customAndUserWords
        // Wave U2: calibrate stored 1..255 user frequencies onto the serving map's base
        // scale (stable across reloads — see baseFrequencySpanOf).
        val (scaleFloor, scaleCeil) = baseFrequencySpanOf(dictionary.get())

        try {
            val prefs = DirectBootAwarePreferences.get_shared_preferences(context)

            // 1. Load custom words from SharedPreferences
            // v1.1.92: Use language-specific key (custom_words_${lang}) instead of legacy global key
            val customWordsKey = LanguagePreferenceKeys.customWordsKey(language)
            val customWordsJson = prefs.getString(customWordsKey, "{}") ?: "{}"
            if (customWordsJson != "{}") {
                try {
                    // Parse JSON map: {"word": frequency, ...}
                    val jsonObj = JSONObject(customWordsJson)
                    val keys = jsonObj.keys()
                    var customCount = 0
                    while (keys.hasNext()) {
                        val originalWord = keys.next()
                        val lowerWord = originalWord.lowercase()
                        val frequency = jsonObj.optInt(originalWord, 1000)
                        // C-3: record a genuine base entry we are about to overwrite.
                        if (lowerWord !in loadedWords && lowerWord !in previousUserWords) {
                            dictionary.get()[lowerWord]?.let {
                                shadowedBaseFrequencies.putIfAbsent(lowerWord, it)
                            }
                        }
                        dictionary.get()[lowerWord] =
                            UserWordFrequency.scaleOnto(frequency, scaleFloor, scaleCeil).roundToInt()
                        loadedWords.add(lowerWord)  // Track loaded word
                        // Issue #72: Preserve original case for proper nouns
                        // Only store if word has uppercase (potential proper noun)
                        if (originalWord != lowerWord) {
                            userWordOriginalCase[lowerWord] = originalWord
                        }
                        customCount++
                    }
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                        Log.d(TAG, "Loaded $customCount custom words for '$language'")
                    }
                } catch (e: JSONException) {
                    Log.e(TAG, "Failed to parse custom words JSON", e)
                }
            }

            // 2. Load Android user dictionary
            // The locale-filtered read lives in UserDictionaryWords (ARC-081) — the same rows
            // the swipe adapters now merge into their lexicons, so tap and swipe can never
            // disagree about which personal words exist. Its KDoc owns the filter rationale.
            // A failed read is null; the tap path loads it as empty, as it always has.
            val userRows = UserDictionaryWords.read(context, language).orEmpty()
            for ((originalWord, frequency) in userRows) {
                val lowerWord = originalWord.lowercase()
                // C-3: same shadowed-base recording as the custom-words loop above.
                if (lowerWord !in loadedWords && lowerWord !in previousUserWords) {
                    dictionary.get()[lowerWord]?.let {
                        shadowedBaseFrequencies.putIfAbsent(lowerWord, it)
                    }
                }
                // Provider rows are 1..255 too — same calibration as the preference words.
                dictionary.get()[lowerWord] =
                    UserWordFrequency.scaleOnto(frequency, scaleFloor, scaleCeil).roundToInt()
                loadedWords.add(lowerWord)  // Track loaded word
                // v1.2.7: Preserve original case for proper nouns (Issue #72)
                if (originalWord != lowerWord) {
                    userWordOriginalCase[lowerWord] = originalWord
                }
            }
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                Log.d(TAG, "Loaded ${userRows.size} user dictionary words for locale '$language'")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error loading custom/user words", e)
        }

        return loadedWords
    }

    /**
     * Reset the predictor state - called after space/punctuation
     */
    override fun reset() {
        // This method will be called from CleverKeysService to reset state
        // Dictionary remains loaded, just clears any internal state if needed
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
            Log.d(TAG, "===== PREDICTOR RESET CALLED =====")
            Log.d(TAG, "Stack trace: ", Exception("Reset trace"))
        }
    }

    /**
     * The dictionary key for [word] in the dictionary's language ([dictionaryLanguage]): lowercase, then the Arabic-script
     * lookup fold ([ArabicScriptFold]: `fa` folds ي ك ى → ی ک ی and ۀ ة ە → ه, `ckb` only ي ك,
     * every other language nothing). Keys are folded the same way at load ([foldLoadedKeys]).
     */
    private fun lookupKey(word: String): String = ArabicScriptFold.fold(word.lowercase(), dictionaryLanguage)

    /**
     * The dictionary key of [lowerKey] spelled with `ss` for `ß`, when [lowerKey] has a `ß`, is
     * not itself a dictionary word, and its `ss` spelling is; else null. The bundled German list
     * comes from a casefolded corpus (wordfreq maps `ß` to `ss`, `scripts/build_wordlist.py`): it
     * holds `gross`, `strasse`, `weiss` and no `ß` at all, so a German typing `groß` got the
     * correction sweep, and space committed `gros` (Saga, 2026-11-25). Typed with `ß` it is the
     * same word in Germany's spelling: known, and kept as typed. Not a lookup fold
     * ([lookupKey] is length-preserving), and a list that spells `ß` is found by the plain lookup.
     */
    private fun sharpSDictionaryKey(lowerKey: String): String? {
        if ('ß' !in lowerKey) return null
        val dict = dictionary.get()
        if (dict.containsKey(lowerKey)) return null
        return lowerKey.replace("ß", "ss").takeIf { dict.containsKey(it) }
    }

    /**
     * The dictionary word that spells [lowerKey]'s `ss` as `ß` (`gross` → `groß`, `strasse` →
     * `straße`): the most frequent such reading that is a word and not disabled, or null. The
     * inverse of [sharpSDictionaryKey], for a list that spells `ß` (the bundled German one since
     * 2026-11-25). A list without `ß` words never matches, so no language check is needed.
     */
    private fun sharpSReading(lowerKey: String, targets: CorrectionTargets): String? {
        if (!lowerKey.contains("ss")) return null
        var best: String? = null
        var bestFreq = -1
        for (reading in sharpSReadings(lowerKey)) {
            val freq = targets[reading] ?: continue
            if (disabledWords.isNotEmpty() && isWordDisabled(reading)) continue
            if (freq > bestFreq) {
                best = reading
                bestFreq = freq
            }
        }
        return best
    }

    /**
     * D2: whether [language]'s lexicon is to be loaded with Swiss German spelling: it is German
     * and `pref_german_swiss_spelling` is on. Reads the STORED preference (a load can run off the
     * main thread, and before a Config exists); the Config value only without a context.
     */
    private fun swissSpellingFor(ctx: Context?, language: String): Boolean {
        if (!SwissSpelling.isGerman(language)) return false
        if (ctx == null) return config?.german_swiss_spelling ?: Defaults.GERMAN_SWISS_SPELLING
        return try {
            LanguagePrefs.germanSwissSpelling(DirectBootAwarePreferences.get_shared_preferences(ctx))
        } catch (e: Exception) {
            Log.w(TAG, "Swiss spelling preference unreadable; loading Germany's spelling", e)
            Defaults.GERMAN_SWISS_SPELLING
        }
    }

    /**
     * D2: respell a freshly loaded SHIPPED primary list the Swiss way when [swissSpellingFor]
     * says so ([SwissSpelling.foldDictionaryKeys]: keys and prefix index, twins merged to the
     * higher frequency). Must run before the user's words are merged into [dict].
     *
     * @return whether the list was respelled (the value to publish as [primarySwissSpelling])
     */
    private fun foldSwissSpelling(
        ctx: Context?,
        dict: MutableMap<String, Int>,
        index: MutableMap<String, MutableSet<String>>,
        language: String,
    ): Boolean {
        if (!swissSpellingFor(ctx, language)) return false
        val folded = SwissSpelling.foldDictionaryKeys(dict, index, PREFIX_INDEX_MAX_LENGTH)
        Log.i(TAG, "Swiss spelling for '$language': $folded keys respelled")
        return true
    }

    /** [ArabicScriptFold.foldDictionaryKeys] over a freshly loaded primary dictionary. */
    private fun foldLoadedKeys(
        dict: MutableMap<String, Int>,
        index: MutableMap<String, MutableSet<String>>,
        language: String,
    ) {
        val folded = ArabicScriptFold.foldDictionaryKeys(dict, index, PREFIX_INDEX_MAX_LENGTH, language)
        if (folded > 0) Log.i(TAG, "Lookup fold for '$language': $folded keys re-keyed")
    }

    /**
     * The half-space spelling index of [dict], cached until the map instance or its size
     * changes (the same invalidation [dictMaxFrequency] uses). O(n) on a change, O(1) otherwise;
     * empty — and therefore free at lookup — for a dictionary without Persian half-spaces.
     */
    private fun halfSpaceVariantsFor(dict: Map<String, Int>): HalfSpaceVariants {
        val cached = halfSpaceVariants
        if (cached != null && halfSpaceVariantsDict?.get() === dict && halfSpaceVariantsForSize == dict.size) return cached
        val built = HalfSpaceVariants.build(dict.keys)
        // A lookup after [shutdown] answers but caches nothing: shutdown is terminal.
        if (closed) return built
        halfSpaceVariants = built
        halfSpaceVariantsDict = java.lang.ref.WeakReference(dict)
        halfSpaceVariantsForSize = dict.size
        return built
    }

    /**
     * Decision (d): add the dictionary's other half-space spellings of [seq] as whole-word
     * candidates (direct-match prefix score, same unified scorer), skipping disabled words and
     * words already present.
     */
    private fun addHalfSpaceVariants(
        seq: String,
        context: List<String>,
        candidates: MutableList<WordCandidate>,
        scoring: CompletionScoring,
    ) {
        // TODO: offer half-space completions for a joined PREFIX (`میش` → `می‌شود`) and for the
        //  secondary dictionary; today only the whole typed word of the primary is matched.
        val dict = dictionary.get()
        val variants = halfSpaceVariantsFor(dict).variantsOf(seq) { dict.containsKey(it) }
        if (variants.isEmpty()) return
        val present = candidates.mapTo(HashSet()) { it.word }
        for (variant in variants) {
            if (variant in present || isWordDisabled(variant)) continue
            val frequency = dict[variant] ?: continue
            val score = resolveScoreBreakdown(variant, seq, frequency, context, DIRECT_MATCH_PREFIX_SCORE, scoring)?.finalScore ?: 0
            if (score > 0) candidates.add(WordCandidate(variant, score, prefixScoreOverride = DIRECT_MATCH_PREFIX_SCORE))
        }
    }

    /**
     * Get candidate words from prefix index
     * Returns all words starting with the given prefix
     * Performance: O(1) lookup instead of O(n) iteration
     */
    private fun getPrefixCandidates(prefix: String): Set<String> {
        if (prefix.isEmpty()) {
            // For empty prefix, return all words (fallback to full dictionary)
            return dictionary.get().keys
        }

        // Use prefix as-is if <= 3 chars, otherwise use first 3 chars
        val lookupPrefix = if (prefix.length <= PREFIX_INDEX_MAX_LENGTH) {
            prefix
        } else {
            prefix.substring(0, PREFIX_INDEX_MAX_LENGTH)
        }

        val candidates = prefixIndex.get()[lookupPrefix] ?: return emptySet()

        // If typed prefix is longer than indexed prefix, filter further
        if (prefix.length > PREFIX_INDEX_MAX_LENGTH) {
            return candidates.filter { it.startsWith(prefix) }.toSet()
        }

        return candidates
    }

    /**
     * Predict words based on the sequence of touched keys
     * Returns list of predictions (for backward compatibility)
     */
    fun predictWords(keySequence: String): List<String> {
        val result = predictWordsWithScores(keySequence)
        return result.words
    }

    /**
     * Predict words with context (PUBLIC API - delegates to internal unified method)
     */
    override fun predictWordsWithContext(keySequence: String, context: List<String>): PredictionResult {
        return predictInternal(keySequence, context)
    }

    /**
     * Predict words and return with their scores (no context)
     */
    fun predictWordsWithScores(keySequence: String): PredictionResult {
        return predictInternal(keySequence, emptyList())
    }

    /**
     * UNIFIED prediction logic with early fusion of all signals
     * Context is applied to ALL candidates BEFORE selecting top N
     */
    // The beginSection("WordPredictor.predictInternal") below IS balanced: it is immediately
    // followed by a try { ... } finally { Trace.endSection() } (see the finally near the end of
    // this method), so the section always closes on every path. Lint's early-return heuristic
    // can't see the pairing across the try/finally.
    @SuppressLint("UnclosedTrace")
    private fun predictInternal(keySequence: String, context: List<String>): PredictionResult {
        if (keySequence.isEmpty()) {
            return PredictionResult(emptyList(), emptyList())
        }

        // Check if dictionary changes require reload
        checkAndReload()

        // OPTIMIZATION v3 (perftodos3.md): Use android.os.Trace for system-level profiling
        android.os.Trace.beginSection("WordPredictor.predictInternal")
        try {
            // UNIFIED SCORING with EARLY FUSION
            // Context is applied to ALL candidates BEFORE selecting top N
            val candidates = mutableListOf<WordCandidate>()
            val lowerSequence = lookupKey(keySequence)

            // OPTIMIZATION: Verbose logging disabled in release builds for performance
            // v1.2.0: Always log prediction language for debugging language toggle issues
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "Predicting for: '$lowerSequence' (lang=$currentLanguage, dictSize=${dictionary.get().size})")
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                Log.d(TAG, "Predicting for: $lowerSequence (len=${lowerSequence.length}) with context: $context")
            }

            val maxPredictions = MAX_PREDICTIONS_TYPING

            // Find all words that could match the typed prefix using prefix index
            // PERFORMANCE: Prefix index reduces 50k iterations to ~100-500 (100x speedup)
            // Get candidate words from prefix index (only words starting with typed prefix)
            val candidateWords = getPrefixCandidates(lowerSequence)

            // The context's learned inputs, once for the whole pass (pre-tag audit P1).
            val scoring = completionScoring(context)

            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                Log.d(TAG, "Prefix index lookup: ${candidateWords.size} candidates for prefix '$lowerSequence'")
            }

            // Frequency of the most frequent exact candidate — the fuzzy trigger's
            // "are the exact results strong?" input (see shouldSearchFuzzy).
            var bestExactFrequency = Int.MIN_VALUE

            for (word in candidateWords) {
                // SKIP DISABLED WORDS - Filter out words disabled via Dictionary Manager
                if (isWordDisabled(word)) {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                        Log.d(TAG, "Skipping disabled word: $word")
                    }
                    continue
                }

                // Get frequency for scoring
                val frequency = dictionary.get()[word] ?: continue // Should not happen, but safe guard

                // UNIFIED SCORING: Combine ALL signals into one score BEFORE selection
                val score = calculateUnifiedScore(word, lowerSequence, frequency, context, scoring)

                if (score > 0) {
                    candidates.add(WordCandidate(word, score))
                    if (frequency > bestExactFrequency) bestExactFrequency = frequency
                }
            }

            // Persian half-space (decision (d), 2026-10-23): the other spellings of the typed word
            // — `می‌شود` for typed `میشود`, `میشود` for typed `می‌شود` — are offered as whole-word
            // matches. Autocorrect never commits them (see [gatedCandidates]); space keeps the
            // typed word, so these are bar candidates only.
            addHalfSpaceVariants(lowerSequence, context, candidates, scoring)

            // v1.1.93: SECONDARY DICTIONARY LOOKUP for bilingual touch typing
            val secIndex = secondaryIndex
            if (secIndex != null) {
                val primaryWords = candidates.map { it.word.lowercase() }.toSet()
                val secondaryResults = secIndex.getWordsWithPrefix(lowerSequence)

                for (result in secondaryResults) {
                    // Skip if already in primary dictionary
                    if (result.normalized in primaryWords || result.bestCanonical.lowercase() in primaryWords) {
                        continue
                    }

                    // Skip disabled words, the primary language's and its own
                    if (isSecondaryWordDisabled(result.bestCanonical)) {
                        continue
                    }

                    // Convert frequency rank (0-255) to frequency score
                    // Rank 0 = most common → high frequency; Rank 255 = rare → low frequency
                    val frequency = secondaryRankToFrequency(result.bestFrequencyRank)

                    // Calculate score with secondary penalty (configurable, default 0.9x)
                    val baseScore = calculateUnifiedScore(result.bestCanonical, lowerSequence, frequency, context, scoring)
                    val secondaryWeight = config?.secondary_prediction_weight ?: Defaults.SECONDARY_PREDICTION_WEIGHT
                    val score = (baseScore * secondaryWeight).toInt()

                    if (score > 0) {
                        candidates.add(WordCandidate(result.bestCanonical, score))
                    }
                }

                if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                    Log.d(TAG, "Secondary dictionary: ${secondaryResults.size} matches for '$lowerSequence' (lang=$secondaryLanguageCode)")
                }
            }

            // 2026-09-26 (user report "pka" → "play"): typo-tolerant candidates when the
            // exact prefix results are empty, too few to fill the bar, or all rare. Scored
            // by the same unified scorer with an explicit penalty, so they fill in BELOW
            // exact completions of similar frequency (see FUZZY_PENALTY_PER_EDIT).
            val fuzzySearched = shouldSearchFuzzy(lowerSequence, candidates.size, bestExactFrequency)
            if (fuzzySearched) {
                addFuzzyCandidates(lowerSequence, context, candidates, scoring)
            }

            // Sort all candidates by score (descending). Stable: on a score tie the exact
            // candidates, added first, stay ahead of fuzzy ones.
            candidates.sortByDescending { it.score }

            // Extract top N predictions (with the fuzzy slot reservation when it ran)
            val top = selectTopCandidates(candidates, maxPredictions, if (fuzzySearched) FUZZY_RESERVED_SLOTS else 0)
            val predictions = top.map { it.word }
            val scores = top.map { it.score }

            // Issue #72: Apply proper noun case from user dictionary
            val casedPredictions = applyUserWordCaseToList(predictions)

            // Task B transparency: provenance metas for the FINAL top-N only
            // (N ≤ MAX_PREDICTIONS_TYPING — a handful of cheap map lookups per
            // keystroke, NOT the per-candidate hot loop). Breakdown re-resolves
            // through the same UnifiedScore path that produced the score.
            val metas = top.map { candidate ->
                val lower = candidate.word.lowercase()
                val fuzzyPrefix = candidate.fuzzyPrefixScore
                if (fuzzyPrefix != null) {
                    // Typo-tolerant entry — prefix ("pka" → "play") and whole-word ("pkay"
                    // → "play") corrections alike: one FuzzyPrefixMatcher mechanism, and the
                    // breakdown's prefix score shows which shape it was. Its own origin, not
                    // AUTOCORRECT: nothing has been corrected yet, it is only offered.
                    // Breakdown only for primary-dictionary words — the secondary score is
                    // weighted outside the unified scorer, exactly like secondary prefix entries.
                    SuggestionMeta(
                        origin = SuggestionOrigin.TYPO_CORRECTION,
                        breakdown = if (candidate.fromSecondary) null else dictionary.get()[lower]?.let { freq ->
                            resolveScoreBreakdown(lower, lowerSequence, freq, context, fuzzyPrefix, scoring)
                        },
                        note = ProvenanceNote.TypoCorrectionOf(keySequence)
                    )
                } else {
                    SuggestionMeta(
                        origin = SuggestionOrigin.DICTIONARY_PREFIX,
                        breakdown = dictionary.get()[lower]?.let { freq ->
                            resolveScoreBreakdown(lower, lowerSequence, freq, context, candidate.prefixScoreOverride, scoring)
                        }
                    )
                }
            }

            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                Log.d(TAG, "Final predictions (${casedPredictions.size}): $casedPredictions")
                Log.d(TAG, "Scores: $scores")
            }

            return PredictionResult(casedPredictions, scores, metas)
        } finally {
            android.os.Trace.endSection()
        }
    }

    /**
     * UNIFIED SCORING - Combines all prediction signals (early fusion)
     *
     * Combines: prefix quality + frequency + user adaptation + context probability + personalization
     * Context is evaluated for ALL candidates, not just top N (key improvement)
     *
     * Phase 7.1: Includes dynamic N-gram boost from ContextModel alongside static BigramModel
     * Phase 7.2: Includes personalization boost from user's typing frequency and recency
     *
     * @param word The word being scored
     * @param keySequence The typed prefix
     * @param frequency Dictionary frequency (higher = more common)
     * @param context Previous words for contextual prediction (can be empty)
     * @return Combined score
     */
    private fun calculateUnifiedScore(
        word: String,
        keySequence: String,
        frequency: Int,
        context: List<String>,
        scoring: CompletionScoring,
    ): Int = resolveScoreBreakdown(word, keySequence, frequency, context, scoring = scoring)?.finalScore ?: 0

    /**
     * The context-dependent inputs of one completion pass, resolved ONCE per [predictInternal]
     * call rather than per candidate (pre-tag audit P1, 2026-12-02). They depend only on the
     * context and the read gate, which are the same for every candidate of the pass:
     *  - [canReadLearned]: the G3 completions read gate ([canReadLearnedForCompletions]);
     *  - [contextBoost]: the learned context boost for a candidate, over the context's
     *    combined-dictionary tail ([learnedContextOf]) through `ContextModel.contextBoostFor`, which
     *    finds the context's learned followers once, so a candidate with none (nearly all of a
     *    first-letter bucket) costs one set lookup instead of a language decision per n-gram.
     *    Null when nothing can be boosted (gate closed, no context, no model, no dictionary word
     *    in the context).
     */
    private class CompletionScoring(
        val canReadLearned: Boolean,
        val contextBoost: ((String) -> Float)?,
    )

    private fun completionScoring(context: List<String>): CompletionScoring {
        // The test reference resolves everything per candidate instead.
        if (perCandidateContextScoring) return CompletionScoring(false, null)
        val canRead = canReadLearnedForCompletions()
        val model = contextModel
        if (!canRead || model == null || context.isEmpty()) return CompletionScoring(canRead, null)
        val learnedContext = learnedContextOf(context)
        if (learnedContext.isEmpty()) return CompletionScoring(canRead, null)
        return CompletionScoring(canRead, model.contextBoostFor(learnedContext))
    }

    /**
     * Test reference: score every candidate the way it was scored before [CompletionScoring] (the
     * read gate, the learned context tail and `ContextModel.getContextBoost` per candidate), for
     * `CompletionScoringEquivalenceTest` and `CompletionScoringBenchmark`. Never set in production.
     */
    @androidx.annotation.VisibleForTesting
    internal var perCandidateContextScoring = false

    /** The per-candidate learned context boost of [perCandidateContextScoring]. */
    private fun perCandidateContextBoost(word: String, context: List<String>): Float {
        val learnedContext = if (context.isNotEmpty()) learnedContextOf(context) else emptyList()
        return if (contextModel != null && learnedContext.isNotEmpty()) {
            contextModel?.getContextBoost(word, learnedContext) ?: 1.0f
        } else {
            1.0f
        }
    }

    /**
     * Resolve every scoring signal for one candidate and combine them via the
     * pure [UnifiedScore] combiner — the SINGLE implementation shared by the
     * hot-path [calculateUnifiedScore], the top-N provenance metas in
     * [predictInternal], and the long-press [explainScore] sheet (Task B), so
     * the displayed breakdown can never drift from the real score.
     *
     * Signals resolved here:
     * 1. prefix-match quality; 2. selection-adaptation multiplier;
     * 3a. static BigramModel context multiplier; 3b. learned ContextModel boost
     * (per-feature toggle AND — Task A — the master on-device-learning gate:
     * with the master off, learned data is not read at all);
     * 3d. raw personalization boost (engine returns 0 when disabled, incl. via
     * the master-gate sync in [setConfig]).
     * The static-vs-learned combination (context_source, audit §3.2-2), the
     * personalization weight (§3.2-1), the log frequency damping, and the final
     * formula all live in [UnifiedScore.combine].
     *
     * @param prefixScoreOverride the prefix-match quality to use instead of
     *   [calculatePrefixScore] — the typo-tolerant path passes its penalized
     *   [fuzzyPrefixScore] (a fuzzy candidate does not prefix-match the sequence)
     * @param scoring the pass's context inputs ([completionScoring]), resolved once by
     *   [predictInternal] for all its candidates; a one-off caller ([explainScore]) resolves its own
     * @return null when the word does not prefix-match the sequence (score 0)
     */
    private fun resolveScoreBreakdown(
        word: String,
        keySequence: String,
        frequency: Int,
        context: List<String>,
        prefixScoreOverride: Int? = null,
        scoring: CompletionScoring = completionScoring(context),
    ): ScoreBreakdown? {
        val prefixScore = prefixScoreOverride ?: calculatePrefixScore(word, keySequence)
        if (prefixScore == 0) return null // Should not happen if caller does prefix check

        // H3/G3: the selection-adaptation multiplier is a READ of learned data — inert (1.0)
        // when the completions switch is closed for this field or config is absent.
        // D2 use gate (2026-11-29): learned data counts for a candidate only while it is a word
        // of the combined dictionary, and a learned pair only through such context words.
        // G3 (2026-11-29): one completions read gate (adaptation, the learned boosts below); null
        // config fails CLOSED (M2). The membership test only matters when the gate is open.
        val readGate = if (perCandidateContextScoring) canUseAdaptation() else scoring.canReadLearned
        val knownWord = readGate && isInCombinedDictionary(word)
        val adaptationMultiplier = if (knownWord) {
            adaptationManager?.getAdaptationMultiplier(word) ?: 1.0f
        } else {
            1.0f
        }

        val staticContextMultiplier = if (bigramModel != null && context.isNotEmpty()) {
            bigramModel?.getContextMultiplier(word, context) ?: 1.0f
        } else {
            1.0f
        }

        val canUseLearned = knownWord
        val dynamicContextBoost = when {
            !canUseLearned -> 1.0f
            perCandidateContextScoring -> perCandidateContextBoost(word, context)
            else -> scoring.contextBoost?.invoke(word) ?: 1.0f
        }

        val personalizationBoost = if (canUseLearned && personalizationEngine != null) {
            personalizationEngine?.getPersonalizationBoost(word) ?: 0.0f
        } else {
            0.0f
        }

        return UnifiedScore.combine(
            prefixScore = prefixScore,
            adaptationMultiplier = adaptationMultiplier,
            staticContextMultiplier = staticContextMultiplier,
            dynamicContextBoost = dynamicContextBoost,
            contextSource = config?.context_source ?: Defaults.CONTEXT_SOURCE,
            personalizationBoost = personalizationBoost,
            personalizationWeight = config?.personalization_weight ?: Defaults.PERSONALIZATION_WEIGHT,
            frequency = frequency,
            frequencyScale = config?.prediction_frequency_scale ?: Defaults.PREDICTION_FREQUENCY_SCALE,
            contextBoost = config?.prediction_context_boost ?: Defaults.PREDICTION_CONTEXT_BOOST
        )
    }

    /**
     * Transparency API (Task B): full per-signal breakdown for one candidate,
     * recomputed on demand (long-press provenance sheet). Returns null when the
     * word is not in the primary dictionary or does not match the sequence.
     */
    override fun explainScore(word: String, keySequence: String, context: List<String>): ScoreBreakdown? {
        val lower = word.lowercase()
        val frequency = dictionary.get()[lower] ?: return null
        return resolveScoreBreakdown(lower, keySequence.lowercase(), frequency, context)
    }

    /**
     * Transparency API (Task B): wires the previously dead
     * `PersonalizationEngine.explainBoost()` into the provenance sheet.
     */
    override fun explainPersonalization(word: String): tribixbite.cleverkeys.personalization.BoostExplanation? {
        // The sheet shows learned data: the completions read gate (G3, 2026-11-29).
        if (!canReadLearnedForCompletions()) return null
        return personalizationEngine?.explainBoost(word.lowercase())
    }

    // ── Typo-tolerant candidates ────────────────────────────────────────────

    /** Frequency at the [FUZZY_STRONG_EXACT_TOP_FRACTION] rank, cached per dictionary size. */
    @Volatile private var cachedStrongExactFrequency: Int = 0
    @Volatile private var cachedStrongExactForSize: Int = -1

    /**
     * Primary index alphabet (every letter of its keys), cached per index identity + size. The
     * index is only an identity key, held WEAKLY: a strong key kept a replaced or retired prefix
     * index (9.71 MiB of English) alive (2026-11-26 memory analysis, defect 1).
     */
    @Volatile private var fuzzyAlphabetCache: CharArray? = null
    @Volatile private var fuzzyAlphabetIndexRef: java.lang.ref.WeakReference<Any>? = null
    @Volatile private var fuzzyAlphabetIndexSize: Int = -1

    /**
     * Should the typo-tolerant search run for [seq]? Only for all-letter input (letters plus the
     * Indic spelling marks on them and a ZWJ inside a Bengali word, [WordChars.isSpelledWithLetters],
     * so a one-key typo of `কুকুর` or `किताब` gets fuzzy completion like a Latin word) whose length
     * [FuzzyPrefixMatcher.budgetFor] allows (3..24 letters), and only when the exact results
     * cannot fill the bar ([exactCount] < [MAX_PREDICTIONS_TYPING]) or even the most frequent
     * of them ([bestExactFrequency]) is outside the dictionary's top
     * [FUZZY_STRONG_EXACT_TOP_FRACTION]. Common prefixes ("pla", "the", "que") therefore pay
     * nothing for this feature. Apostrophes/digits skip it: the handler already retries an
     * apostrophe-free search, and digits have no typo neighbourhood worth guessing.
     */
    private fun shouldSearchFuzzy(seq: String, exactCount: Int, bestExactFrequency: Int): Boolean {
        if (FuzzyPrefixMatcher.budgetFor(seq.length) <= 0f) return false
        if (!WordChars.isSpelledWithLetters(seq)) return false
        if (exactCount < MAX_PREDICTIONS_TYPING) return true
        return bestExactFrequency < strongExactFrequency(dictionary.get())
    }

    /**
     * The frequency of the word at the [FUZZY_STRONG_EXACT_TOP_FRACTION] rank of [dict].
     * One O(n log n) pass per dictionary-size change (load, language switch, word add),
     * computed lazily the first time a full, possibly-weak exact result set needs judging.
     */
    private fun strongExactFrequency(dict: Map<String, Int>): Int {
        if (dict.size != cachedStrongExactForSize) {
            val values = dict.values.toIntArray()
            values.sort()
            val k = max(1, (values.size * FUZZY_STRONG_EXACT_TOP_FRACTION).toInt())
            cachedStrongExactFrequency = if (values.isEmpty()) 0 else values[max(0, values.size - k)]
            cachedStrongExactForSize = dict.size
        }
        return cachedStrongExactFrequency
    }

    /** [FuzzyPrefixMatcher.PrefixSource] over the primary prefix index (raw lowercase words). */
    private class PrimaryFuzzySource(
        private val index: Map<String, Set<String>>,
        private val chars: CharArray
    ) : FuzzyPrefixMatcher.PrefixSource {
        override val indexedDepth: Int get() = PREFIX_INDEX_MAX_LENGTH
        override fun wordsWithPrefix(prefix: String): Collection<String>? = index[prefix]
        override fun alphabet(): CharArray = chars
    }

    /** [FuzzyPrefixMatcher.PrefixSource] over the secondary index (accent-normalized words). */
    private class SecondaryFuzzySource(private val index: NormalizedPrefixIndex) : FuzzyPrefixMatcher.PrefixSource {
        override val indexedDepth: Int get() = index.indexedPrefixLength
        override fun wordsWithPrefix(prefix: String): Collection<String>? = index.wordsWithIndexedPrefix(prefix)
        override fun alphabet(): CharArray = index.indexedAlphabet()
    }

    private fun primaryFuzzyAlphabet(index: Map<String, Set<String>>): CharArray {
        val cached = fuzzyAlphabetCache
        if (cached != null && fuzzyAlphabetIndexRef?.get() === index && fuzzyAlphabetIndexSize == index.size) {
            return cached
        }
        val chars = FuzzyPrefixMatcher.alphabetOfKeys(index.keys)
        // A lookup after [shutdown] answers but caches nothing: shutdown is terminal.
        if (closed) return chars
        fuzzyAlphabetCache = chars
        fuzzyAlphabetIndexRef = java.lang.ref.WeakReference(index)
        fuzzyAlphabetIndexSize = index.size
        return chars
    }

    /**
     * Prefix score for a fuzzy candidate reached at [cost]: scored as a WHOLE-WORD match when
     * the entire word is within [cost] of what was typed ("pkay" → "play"), otherwise as a
     * completion of the corrected prefix ("pka" → "place"), then penalized.
     */
    private fun fuzzyPrefixScoreFor(typed: String, word: String, cost: Float, budget: Float): Int {
        val wholeWord = kotlin.math.abs(word.length - typed.length) <= budget &&
            FuzzyPrefixMatcher.distance(typed, word, cost) <= cost + 1e-4f
        val base = if (wholeWord) DIRECT_MATCH_PREFIX_SCORE else completionPrefixScore(word.length, typed.length)
        return fuzzyPrefixScore(base, cost)
    }

    /**
     * Pre-rank fuzzy [matches] by the context-free part of the unified score and keep the
     * best [FUZZY_SCORING_POOL] that are not already candidates and not disabled.
     */
    private fun poolFuzzyMatches(
        typedLength: Int,
        matches: Map<String, Float>,
        present: Set<String>,
        frequencyScale: Float,
        frequencyOf: (String) -> Int?
    ): List<Pair<String, Float>> {
        val ranked = ArrayList<Triple<String, Float, Double>>(matches.size)
        val checkDisabled = disabledWords.isNotEmpty()
        for ((word, cost) in matches) {
            if (word in present) continue
            if (checkDisabled && isWordDisabled(word)) continue
            val freq = frequencyOf(word) ?: continue
            val approx = fuzzyPrefixScore(completionPrefixScore(word.length, typedLength), cost) *
                (1.0 + ln1p(freq / frequencyScale.toDouble().coerceAtLeast(1e-6)))
            ranked.add(Triple(word, cost, approx))
        }
        ranked.sortByDescending { it.third }
        return ranked.asSequence().take(FUZZY_SCORING_POOL).map { it.first to it.second }.toList()
    }

    /**
     * Add typo-tolerant candidates for [seq] (lowercase) from the primary dictionary and, when
     * loaded, the secondary one — through the same unified scorer as exact candidates (so
     * frequency, adaptation, context and personalization all apply), with the penalized
     * prefix score in place of the exact prefix score. Words already among [candidates] are
     * skipped; disabled words are never offered.
     */
    private fun addFuzzyCandidates(
        seq: String,
        context: List<String>,
        candidates: MutableList<WordCandidate>,
        scoring: CompletionScoring,
    ) {
        val budget = FuzzyPrefixMatcher.budgetFor(seq.length)
        val present = HashSet<String>(candidates.size * 2 + 8)
        for (c in candidates) present.add(c.word.lowercase())
        val frequencyScale = config?.prediction_frequency_scale ?: Defaults.PREDICTION_FREQUENCY_SCALE

        // Primary dictionary.
        val dict = dictionary.get()
        val index = prefixIndex.get()
        val primaryMatches = FuzzyPrefixMatcher.findMatches(
            seq, PrimaryFuzzySource(index, primaryFuzzyAlphabet(index)), budget
        )
        for ((word, cost) in poolFuzzyMatches(seq.length, primaryMatches, present, frequencyScale) { dict[it] }) {
            val frequency = dict[word] ?: continue
            val prefixScore = fuzzyPrefixScoreFor(seq, word, cost, budget)
            val score = resolveScoreBreakdown(word, seq, frequency, context, prefixScore, scoring)?.finalScore ?: 0
            if (score > 0) {
                candidates.add(WordCandidate(word, score, fuzzyPrefixScore = prefixScore))
                present.add(word)
            }
        }

        // Secondary dictionary (bilingual typing) — matched on the accent-normalized forms,
        // scored exactly like secondary prefix hits (rank → frequency, × secondary weight).
        val secIndex = secondaryIndex ?: return
        val normalizedSeq = secIndex.normalizeKey(seq)
        val secondaryBudget = FuzzyPrefixMatcher.budgetFor(normalizedSeq.length)
        if (secondaryBudget <= 0f) return
        val secondaryMatches = FuzzyPrefixMatcher.findMatches(normalizedSeq, SecondaryFuzzySource(secIndex), secondaryBudget)
        val secondaryWeight = config?.secondary_prediction_weight ?: Defaults.SECONDARY_PREDICTION_WEIGHT
        val pooled = poolFuzzyMatches(normalizedSeq.length, secondaryMatches, present, frequencyScale) { normalized ->
            secIndex.lookup(normalized)?.let { secondaryRankToFrequency(it.bestFrequencyRank) }
        }
        for ((normalized, cost) in pooled) {
            val hit = secIndex.lookup(normalized) ?: continue
            val canonical = hit.bestCanonical
            if (canonical.lowercase() in present) continue
            if (isSecondaryWordDisabled(canonical)) continue
            val frequency = secondaryRankToFrequency(hit.bestFrequencyRank)
            val prefixScore = fuzzyPrefixScoreFor(normalizedSeq, normalized, cost, secondaryBudget)
            val base = resolveScoreBreakdown(canonical, seq, frequency, context, prefixScore, scoring)?.finalScore ?: 0
            val score = (base * secondaryWeight).toInt()
            if (score > 0) {
                candidates.add(WordCandidate(canonical, score, fuzzyPrefixScore = prefixScore, fromSecondary = true))
                present.add(canonical.lowercase())
            }
        }
    }

    /**
     * The top [limit] of score-sorted [sorted], guaranteeing up to [reservedFuzzy] places to
     * the best fuzzy candidates (see [FUZZY_RESERVED_SLOTS]): if fewer are already in the top,
     * the next-best fuzzy ones replace the lowest-scoring exact entries. The result stays in
     * score order.
     */
    private fun selectTopCandidates(sorted: List<WordCandidate>, limit: Int, reservedFuzzy: Int): List<WordCandidate> {
        val top = sorted.take(limit).toMutableList()
        if (reservedFuzzy <= 0 || top.size < limit) return top
        var missing = reservedFuzzy - top.count { it.fuzzyPrefixScore != null }
        if (missing <= 0) return top
        val extras = sorted.asSequence().drop(limit).filter { it.fuzzyPrefixScore != null }.take(missing).toList()
        for (extra in extras) {
            val victim = top.indexOfLast { it.fuzzyPrefixScore == null }
            if (victim < 0) break
            top.removeAt(victim)
            top.add(extra)
            missing--
        }
        // Stable: equal scores keep their current relative order.
        top.sortByDescending { it.score }
        return top
    }

    /**
     * Secondary-index rank (0 = most common … 255) → the frequency scale the secondary
     * prefix path scores with. Same formula as the exact secondary lookup in [predictInternal].
     */
    private fun secondaryRankToFrequency(rank: Int): Int = ((255 - rank) * 4000) + 1000

    /**
     * Calculate base score for prefix-based matching (used by unified scoring)
     */
    private fun calculatePrefixScore(word: String, keySequence: String): Int {
        // Direct match is highest score
        if (word == keySequence) return DIRECT_MATCH_PREFIX_SCORE

        // Word starts with sequence (guaranteed by caller): base + per-typed-letter bonus
        // (longer prefix = more specific) − a slight penalty for very long words so common
        // shorter completions lead. See [completionPrefixScore].
        if (word.startsWith(keySequence)) {
            return completionPrefixScore(word.length, keySequence.length)
        }

        return 0 // Should not reach here due to prefix check in caller
    }

    /**
     * Auto-correct a typed word after user presses space/punctuation.
     *
     * Finds dictionary words with:
     * - Same length
     * - Same first 2 letters
     * - High positional character match (default: 2/3 chars)
     *
     * Example: "teh" → "the", "Teh" → "The", "TEH" → "THE"
     *
     * @param typedWord The word user just finished typing
     * @return Corrected word, or original if no suitable correction found
     */
    /**
     * True iff [a] and [b] differ ONLY by one swap of two adjacent (distinct)
     * characters — the Damerau transposition typo ("teh"/"the", "becuase"/
     * "because"). Same-length inputs only; O(n), no allocation.
     */
    private fun isAdjacentTransposition(a: String, b: String): Boolean {
        if (a.length != b.length || a.length < 2) return false
        var i = 0
        while (i < a.length && a[i] == b[i]) i++
        if (i >= a.length - 1) return false           // identical or diff at last char only
        if (a[i] != b[i + 1] || a[i + 1] != b[i] || a[i] == a[i + 1]) return false
        for (j in i + 2 until a.length) if (a[j] != b[j]) return false
        return true
    }

    /**
     * Max frequency in the current dictionary, cached and recomputed only when
     * the dictionary size changes. Used by [FrequencyFloor] to scale the
     * autocorrect confidence floor to whatever frequency scale the dictionary
     * was loaded on. O(n) on a size change, O(1) otherwise.
     */
    private fun dictMaxFrequency(dict: Map<String, Int>): Int {
        if (dict.size != cachedMaxFreqForSize) {
            cachedMaxFreq = dict.values.maxOrNull() ?: 0
            cachedMaxFreqForSize = dict.size
        }
        return cachedMaxFreq
    }

    /**
     * Wave U2 — the `[floor..ceil]` frequency span of the CURRENT dictionary map, for
     * calibrating stored 1..255 user-word frequencies onto whatever scale the base
     * dictionary was loaded on via [UserWordFrequency.scaleOnto].
     *
     * The tap dictionary's scale varies by source — binary CKDT converts ranks to
     * `1000000 − rank·3900` (~5.5K..1M) while the JSON fallback scales bytes to
     * 100..10000 — and a RAW stored value (old default 100) sat at or below the floor
     * of BOTH, ranking a user's own word behind the entire base dictionary in
     * `UnifiedScore`'s `1 + ln1p(freq/scale)` factor. Mapping through the span keeps
     * the user's ordering, puts stored 255 (the add-word default) at the top of the
     * scale, and never buries a custom word below the rarest base word.
     *
     * Called BEFORE user words are inserted on a fresh map; on a reload the previously
     * calibrated user values already lie within the span, so the answer is stable.
     * An empty map (no base dictionary) yields the identity span 1..255.
     */
    private fun baseFrequencySpanOf(dict: Map<String, Int>): Pair<Double, Double> {
        var mn = Int.MAX_VALUE
        var mx = Int.MIN_VALUE
        for (v in dict.values) {
            if (v < mn) mn = v
            if (v > mx) mx = v
        }
        return if (mx < mn) {
            UserWordFrequency.MIN.toDouble() to UserWordFrequency.MAX.toDouble()
        } else {
            mn.toDouble() to mx.toDouble()
        }
    }

    override fun autoCorrect(typedWord: String): String =
        autoCorrect(typedWord, AutocorrectTuning.of(config))

    /**
     * [autoCorrect] under the BAND ranking with step 1.45's margin as a parameter — the
     * evaluation seam for `DroppedDoubleMarginEval`, which needs the
     * pre-DD-M behaviour ([droppedDoubleMarginSteps] = null: step 1.45 skipped entirely) and the
     * sweep's W without the step, on the dictionary the device actually loads. Every other
     * weight is the default; production goes through [autoCorrect] with the live tuning.
     */
    internal fun autoCorrect(
        typedWord: String,
        droppedDoubleMarginSteps: Int?
    ): String = autoCorrect(
        typedWord,
        AutocorrectTuning.DEFAULT.copy(
            ranking = AutocorrectRanking.BAND,
            droppedDoubleEnabled = droppedDoubleMarginSteps != null,
            droppedDoubleMarginSteps = droppedDoubleMarginSteps ?: DROPPED_DOUBLE_MARGIN_STEPS,
        )
    )

    /**
     * What rule C saw for one input, for `ChannelRankingEval`: the gated candidates (in the
     * order the sweep met them), the guard-G stem if step 1.5 deferred to the sweep, and the
     * frequency floor and dictionary maximum the decision used.
     */
    internal class ChannelProbe(
        val lowerTypedWord: String,
        val candidates: List<ChannelCandidate>,
        val guardStem: String?,
        val frequencyFloor: Int,
        val maxFrequency: Int,
    )

    /**
     * Space-bar autocorrect of [typedWord] under [tuning]. [probe], when given, receives the
     * channel ranking's inputs just before its decision (eval seam; never set in production).
     */
    internal fun autoCorrect(
        typedWord: String,
        tuning: AutocorrectTuning,
        secondaryBypassMargin: Int = SECONDARY_BYPASS_MARGIN_STEPS,
        probe: ((ChannelProbe) -> Unit)? = null,
    ): String {
        val result = autoCorrectWord(typedWord, tuning, secondaryBypassMargin, probe)
        // [Int.MIN_VALUE] is the eval's "no secondary step" (the recursive primary-only reading):
        // the apostrophe route is a multilingual step, so it is skipped there.
        if (secondaryBypassMargin == Int.MIN_VALUE) return result
        return apostropheContractionReading(typedWord, result) ?: result
    }

    /**
     * The other active language's contraction for a word typed WITH an apostrophe that the
     * pipeline left as typed or turned into a form [tribixbite.cleverkeys.autocorrect.TypedApostropheGuard]
     * refuses (no apostrophe): en + fr `dom't` → `don't`, `c'esst` → `c'est`
     * ([ApostropheContractionRoute]). Null when it does not apply. The common keystroke pays the
     * one apostrophe scan; the forms table is the typing mappings' snapshot, built per language
     * change and empty with one language active.
     */
    private fun apostropheContractionReading(typedWord: String, result: String): String? {
        val apostrophe = typedWord.indexOfFirst { it == '\'' || it == '’' }
        if (apostrophe < 0) return null
        if (config?.autocorrect_enabled != true) return null
        if (result != typedWord && result.any { it == '\'' || it == '’' }) return null
        @Suppress("UNNECESSARY_SAFE_CALL")
        val forms = contractionDemotions?.apostropheForms() ?: return null
        if (forms.isEmpty()) return null
        val lower = typedWord.lowercase()
        // The user's own word stands, as for every alias rewrite (C-5 guard #4).
        if (lower in customAndUserWords) return null
        val display = ApostropheContractionRoute.find(lower, forms) { key ->
            disabledWords.isNotEmpty() && isWordDisabled(key)
        } ?: return null
        val corrected = if (display.startsWith("i'")) display.replaceFirstChar { it.uppercase() }
            else preserveCapitalization(typedWord, display)
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "AUTO-CORRECT (apostrophe contraction): '$typedWord' → '$corrected'")
        return corrected
    }

    /** [autoCorrect]'s pipeline, steps 0–5 (the apostrophe route runs on its result). */
    private fun autoCorrectWord(
        typedWord: String,
        tuning: AutocorrectTuning,
        secondaryBypassMargin: Int,
        probe: ((ChannelProbe) -> Unit)?,
    ): String {
        if (config?.autocorrect_enabled != true || typedWord.isEmpty()) {
            return typedWord
        }

        // v1.1.89: Dictionary now loads primary language, so autocorrect uses correct vocabulary
        // The dictionary variable contains words from config.primary_language (loaded in PredictionCoordinator)
        // No need to skip autocorrect for non-English - it will match against the loaded dictionary

        // A dangling Persian half-space (`می‌` + space) is never part of a word: nothing to correct.
        if (WordChars.hasEdgeZwnj(typedWord)) return typedWord
        // Likewise a dangling Bengali ZWJ (`র‍` + space): an unfinished ra-phala, not a typo.
        if (WordChars.hasEdgeZwj(typedWord)) return typedWord

        // Lowercase + the language's Arabic-script lookup fold (fa/ckb; identity elsewhere). The
        // fold is length-preserving, so typedWord indices stay valid; a word whose folded key is
        // a dictionary word is returned AS TYPED below (the fold never rewrites the user's text).
        val lowerTypedWord = lookupKey(typedWord)

        // 0. Check for contraction aliases FIRST (e.g., "im" → "I'm", "dont" → "don't")
        // These are in the dictionary for prediction purposes but should still be autocorrected.
        // C-5 (2026-09-06 audit): contraction guard #4 (skill §5) applies HERE too — a
        // REPLACE-mode rewrite takes the typed word's slot, so it must never fire on a word
        // the user added by hand (fr "dangle" as a name → must not commit "d'angle").
        // customAndUserWords is the predictor's lowercase view of the personal dictionary
        // (custom prefs + platform provider), so the containment check is case-total. A
        // guarded word falls through to step 1's in-dictionary short-circuit and survives.
        // Audit A.1: a key the typing mappings demoted for the active languages is a word of the
        // other language (fr + en `my`, en + de `im`) and falls through to step 1 like one.
        val contractionTarget = replaceAliasFor(lowerTypedWord)
        if (contractionTarget != null && lowerTypedWord !in customAndUserWords) {
            // Capitalize I-contractions (im → I'm, ill → I'll, id → I'd)
            val corrected = if (contractionTarget.startsWith("i'")) {
                contractionTarget.replaceFirstChar { it.uppercase() }
            } else {
                preserveCapitalization(typedWord, contractionTarget)
            }
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "AUTO-CORRECT (contraction): '$typedWord' → '$corrected'")
            return corrected
        }

        // 0.5. A French / Italian elision (audit A.4): kept when its remainder is a word of the
        // clitic's language, put back to its accented spelling when only the accent was left out
        // (`l'ecole` → `l'école`). Before this the sweep read `l'ecole` as a typo and committed
        // the bare `ecole`, and `qu'à` (outside the tables) became `qua`.
        if (typedWord.any { it == '\'' || it == '’' }) {
            elisionReading(typedWord)?.let { reading ->
                if (reading != typedWord && BuildConfig.ENABLE_VERBOSE_LOGGING) {
                    Log.d(TAG, "AUTO-CORRECT (elision accent): '$typedWord' → '$reading'")
                }
                return reading
            }
        }

        // 1. Do not correct words already in dictionary or user's vocabulary.
        // A word the user DISABLED in Dictionary Manager is no longer valid
        // vocabulary, so it must NOT short-circuit here — typed "ans" with
        // "ans" disabled falls through to the sweep and corrects like any
        // typo (UT-8; "ans" IS a bundled dictionary word). The explicit
        // disable also outranks the implicit personalization multiplier;
        // custom/user words still override the disable inside isWordDisabled.
        // The `isNotEmpty` guard keeps the common no-disabled-words path free
        // of the extra lowercase-set lookup (same pattern as the sweep).
        // `groß` typed against a list that spells it `gross` is that word, disabled with it too.
        val sharpSKey = sharpSDictionaryKey(lowerTypedWord)
        val typedWordDisabled = disabledWords.isNotEmpty() &&
            (isWordDisabled(lowerTypedWord) || (sharpSKey != null && isWordDisabled(sharpSKey)))
        // D2 (2026-11-29): learned selection history is no evidence that a typed word is known; a
        // word the user chose from the bar but never added is corrected like any other, and the
        // add prompt is how it becomes a word.
        if (!typedWordDisabled &&
            (dictionary.get().containsKey(lowerTypedWord) || sharpSKey != null)
        ) {
            return typedWord
        }
        // A word of the user's other language is a word too, exactly as [isInDictionary] counts it
        // (pre-tag review 2026-11-25): with Spanish beside English, typed `como` became `come`, and
        // with English beside German `fuss` became `fuß`, because only the primary list was
        // consulted here. A word disabled in either language falls through and corrects.
        //
        // Not when the primary-language correction is far more common (2026-11-26,
        // docs/eval/2026-11-26-secondary-bypass-gate.md): the German and Spanish lists are built from
        // web text and carry English misspellings as rare entries (en+de `thier`, `wich`), which the
        // all-or-nothing bypass left uncorrected. [secondaryBypassMargin] = [Int.MAX_VALUE] always
        // bypasses, [Int.MIN_VALUE] never does (the rest of autocorrect decides).
        if (secondaryBypassMargin != Int.MIN_VALUE &&
            isInSecondaryLexiconExactly(lowerTypedWord) && !isSecondaryWordDisabled(lowerTypedWord)
        ) {
            if (secondaryBypassMargin == Int.MAX_VALUE) return typedWord
            val primaryCorrection = autoCorrect(typedWord, tuning, Int.MIN_VALUE, probe)
            if (primaryCorrection.equals(typedWord, ignoreCase = true)) return typedWord
            return if (secondaryWordYields(lowerTypedWord, primaryCorrection, secondaryBypassMargin)) {
                primaryCorrection
            } else {
                typedWord
            }
        }

        // 1.1. A word of the user's other language typed without its accents (r35, 2026-11-30:
        // en+es `tambien` became `ambien`, en+fr `tres` became `trees`, and `también` / `très` were
        // never offered). In the PRIMARY language the sweep below reads an accent variant as the
        // cheapest edit (FuzzyPrefixMatcher.ACCENT_VARIANT_COST; KeyAdjacency puts é on e), so es
        // primary corrects `tambien` to `también`; the secondary lexicon reached only the exact
        // bypass above. Its accent twin is now the secondary's word for this input, under the same
        // rule shape as the bypass, with its own bound (audit A.2): the twin is kept unless the
        // primary-only correction (the sweep with no secondary step) is more common — by more than
        // [SECONDARY_ACCENT_TWIN_MARGIN_STEPS] when it is one edit away, by more than
        // [SECONDARY_ACCENT_TWIN_FAR_MARGIN_STEPS] otherwise — so en+fr `thes` is `the`, not `thés`.
        // Same length gate as the sweep (step 4). The typed word is not a primary word (step 1
        // returned for those). [Int.MIN_VALUE] (the eval's "no secondary step") skips it.
        if (secondaryBypassMargin != Int.MIN_VALUE &&
            lowerTypedWord.length >= (config?.autocorrect_min_word_length ?: Defaults.AUTOCORRECT_MIN_WORD_LENGTH)
        ) {
            secondaryAccentTwin(lowerTypedWord)?.let { twin ->
                val corrected = preserveCapitalization(typedWord, twin)
                val primaryCorrection = autoCorrect(typedWord, tuning, Int.MIN_VALUE, probe)
                val margin = if (isOneEditApart(lowerTypedWord, primaryCorrection.lowercase())) {
                    SECONDARY_ACCENT_TWIN_MARGIN_STEPS
                } else {
                    SECONDARY_ACCENT_TWIN_FAR_MARGIN_STEPS
                }
                val result = if (!primaryCorrection.equals(typedWord, ignoreCase = true) &&
                    secondaryWordYields(twin, primaryCorrection, margin)
                ) primaryCorrection else corrected
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                    Log.d(TAG, "AUTO-CORRECT (secondary accent): '$typedWord' twin '$corrected', primary '$primaryCorrection' → '$result'")
                }
                return result
            }
        }

        // THE correction-target view (CorrectionTargets, r48 2026-12-02): every word a step below
        // may CORRECT TO is read through it, so a list word of an inactive language (`the` in the
        // French list) is never a target. Keep-decisions (steps 1.5, 1.6) read `isListWord`.
        // Pinned by CorrectionLanguageDriftTest's source scan.
        val targets = correctionTargets()

        // 1.3. `ss` typed for `ß` (the German list spells ß since 2026-11-25, scripts/sharp_s.py):
        // `gross`, `strasse` typed without a ß key are `groß`, `straße`, the same word as `fur` is
        // `für`. It runs before the collapse below, which reads that `ss` as a stuck key and
        // committed `gros`; same length gates as the collapse (this changes the length too).
        if (lowerTypedWord.length > (config?.autocorrect_min_word_length ?: Defaults.AUTOCORRECT_MIN_WORD_LENGTH) &&
            (config?.autocorrect_max_length_diff ?: Defaults.AUTOCORRECT_MAX_LENGTH_DIFF) >= 1
        ) {
            sharpSReading(lowerTypedWord, targets)?.let { reading ->
                val corrected = finalizeCorrection(typedWord, reading)
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "AUTO-CORRECT (ss as ß): '$typedWord' → '$corrected'")
                return corrected
            }
        }

        // 1.4. Doubled-letter elongation collapse ("gamees" → "games",
        // "embeer" → "ember"). Key auto-repeat / a lingering finger doubles a
        // letter; when removing one half of a doubled pair yields a dictionary
        // word, that word is a structurally near-certain intent — an exact
        // letter match at edit distance 1. It must run BEFORE the morphology
        // guard (which would misread "gamees" as a valid -es inflection of
        // "game" and freeze it) and before the sweep (whose adjacency scoring
        // prefers 1-substitution lookalikes: "gamees" would sweep to "gamers",
        // "embeer" to "embers"). Structural certainty exempts it from the
        // frequency floor — same rationale as the contraction path (step 0) —
        // but disabled words are still never offered. Gated on
        // autocorrect_max_length_diff >= 1: this IS a length-changing
        // correction, and a user who configured same-length-only corrections
        // keeps that guarantee. The collapsed word must still meet the
        // min-word-length bar (typed length must exceed it by the removed char).
        if (tuning.elongationCollapseEnabled &&
            lowerTypedWord.length > (config?.autocorrect_min_word_length ?: Defaults.AUTOCORRECT_MIN_WORD_LENGTH) &&
            (config?.autocorrect_max_length_diff ?: Defaults.AUTOCORRECT_MAX_LENGTH_DIFF) >= 1
        ) {
            var collapseBest: String? = null
            var collapseBestFreq = -1
            for (i in 0 until lowerTypedWord.length - 1) {
                // A doubled letter, or a doubled Indic vowel sign/virama on its letter (`আমিি`:
                // the same key repeat on a mark key; WordChars) — never a doubled digit/symbol.
                if (lowerTypedWord[i] != lowerTypedWord[i + 1] ||
                    !(lowerTypedWord[i].isLetter() || WordChars.isAttachedSpellingMarkAt(lowerTypedWord, i))
                ) continue
                val collapsed = lowerTypedWord.removeRange(i, i + 1)
                val freq = targets[collapsed] ?: continue
                if (disabledWords.isNotEmpty() && isWordDisabled(collapsed)) continue
                if (freq > collapseBestFreq) {
                    collapseBest = collapsed
                    collapseBestFreq = freq
                }
            }
            if (collapseBest != null) {
                // Re-route alias-keyed hits ("doont" → collapse "dont" →
                // "don't"), mirroring the sweep-winner re-route in step 5;
                // C-5 guard #4 symmetry lives in finalizeCorrection.
                val corrected = finalizeCorrection(typedWord, collapseBest)
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "AUTO-CORRECT (elongation collapse): '$typedWord' → '$corrected'")
                return corrected
            }
        }

        // Shared sweep inputs, hoisted so step 1.45 can run the same sweep as step 4.
        val configFloor = config?.autocorrect_confidence_min_frequency
            ?: Defaults.AUTOCORRECT_MIN_FREQUENCY
        val frequencyFloor = FrequencyFloor.effective(configFloor, targets.maxFrequency)
        val diagnosticsEnabled = config?.swipe_debug_detailed_logging == true
        val rejectionLog = mutableListOf<Pair<String, Float>>()  // (word, score) for top-N
        var sweepDone = false
        var sweepBest: AutocorrectCandidate? = null

        // 1.45. Dropped doubled letter, frequency margin (DD-M; eval
        // docs/eval/2026-10-11-dropped-double-margin.md). The mirror of 1.4:
        // "helo" → "hello", "tomorow" → "tomorrow", "begining" → "beginning".
        // Unlike the collapse, an insertion does NOT win outright — that version
        // hijacked one-key slips of common words ("bery" → berry, not very). The
        // inserted word D competes with the word W the normal sweep (step 4)
        // would commit, and wins only when it is at most
        // DROPPED_DOUBLE_MARGIN_STEPS byte-rank steps rarer than W (or when the
        // sweep commits nothing). W being the user's own word keeps W. Runs
        // before the morphology guard, which would freeze "begining" as begin +
        // -ing. If D loses, the input continues down the unchanged path and step
        // 4 reuses this sweep. BAND ranking only: the channel ranking prices a
        // re-doubled letter inside its edit cost (ChannelWeights.doubleCost).
        val channel = tuning.ranking == AutocorrectRanking.CHANNEL
        val droppedDoubleMarginSteps = tuning.droppedDoubleMarginSteps
        val insertion = if (!channel && tuning.droppedDoubleEnabled) {
            droppedDoubleTarget(lowerTypedWord, targets, frequencyFloor)
        } else null
        if (insertion != null) {
            sweepBest = autocorrectSweep(lowerTypedWord, targets, if (diagnosticsEnabled) rejectionLog else null, tuning)
            sweepDone = true
            val w = sweepBest?.takeIf { isCommittable(it, frequencyFloor) }
            val insertionFreq = targets[insertion] ?: 0
            val insertionWins = w == null ||
                (w.word !in customAndUserWords &&
                    insertionFreq.toLong() * 255 >=
                    w.frequency.toLong() * 255 - droppedDoubleMarginSteps.toLong() * targets.maxFrequency)
            if (insertionWins) {
                val corrected = finalizeCorrection(typedWord, insertion)
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "AUTO-CORRECT (dropped double): '$typedWord' → '$corrected' " +
                    "(insertion freq=$insertionFreq, sweep=${w?.word} freq=${w?.frequency})")
                return corrected
            }
        }

        // 1.5. Morphological guard (#B1): do NOT autocorrect a word that is a
        // regular inflection of a dictionary word. The bundled dictionary has
        // incomplete inflection coverage (e.g. "immunization" is present but
        // the valid plural "immunizations" is not), and without this guard the
        // missing inflection gets "corrected" to a distant same-length word
        // that happens to be in the dictionary ("organizations"), which is
        // worse than leaving it alone. Require stem length >= 4 so short,
        // ambiguous words (e.g. "thes") remain correctable — long technical
        // plurals/inflections (immunization, vaccination, realization, ...)
        // are the real failure mode.
        // UT-8: an explicitly-disabled typed word outranks the inflection
        // heuristic — the user said this exact token is not a word, so don't
        // freeze it just because a plausible stem exists.
        //
        // Guard G (channel ranking, eval 2026-10-18 §1.1): with a finite
        // inflection cost γ the guard does not return here. It records the most
        // frequent qualifying stem and lets the sweep's winner compete against it
        // after step 4 ("shated" = "shat" + -ed must lose to "shared").
        var guardStem: String? = null
        if (tuning.inflectionGuardEnabled && !typedWordDisabled) {
            val stem = Morphology.inflectionStems(lowerTypedWord)
                .filter { it.length >= tuning.inflectionGuardMinStem && targets.isListWord(it) }
                .maxByOrNull { targets.listFrequency(it) }
            if (stem != null) {
                if (!channel || tuning.channel.inflectionCost == Float.POSITIVE_INFINITY) {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "AUTO-CORRECT skip (valid inflection): '$typedWord'")
                    return typedWord
                }
                guardStem = stem
            }
        }

        // 1.6. Possessive guard + possessive-typo correction (AC-4). A
        // possessive of a known noun ("ember's", "dog's", "rivers'") is valid
        // English, but the possessive form itself is never stored in the
        // dictionary — so without this guard autocorrect treats it as a typo
        // and "corrects" it to a same-ish dictionary word ("ember's" →
        // "rivers", "dog's" → "does"). If the base (the text before the last
        // apostrophe) is a known word, accept the possessive as-is.
        // Covers singular ('s) and plural/already-ends-in-s (trailing ') forms;
        // suffixes other than "s"/"" (e.g. "'t", "'ll") are left to the
        // contraction-alias path. Both straight (') and curly (’) apostrophes.
        //
        // When the base is NOT a known word it's a typo'd possessive
        // ("embeer's"). Running the normal pipeline on the full token compares
        // it against apostrophe-free dictionary words and strips the suffix
        // ("embeer's" → "rivers") — so instead correct the BASE alone via a
        // recursive call (which reuses every guard: contraction aliases, min
        // length, morphology, disabled words, frequency floor, capitalization)
        // and re-append the suffix with its ORIGINAL apostrophe character.
        // If the base can't be corrected, return the token untouched — never
        // strip the suffix. Recursion terminates: the base is strictly
        // shorter, and a base whose own last apostrophe is at index < 2
        // (e.g. "o'clock") doesn't re-enter this block.
        val apostropheIdx = lowerTypedWord.indexOfLast { it == '\'' || it == '’' }
        if (apostropheIdx >= 2) {
            val base = lowerTypedWord.substring(0, apostropheIdx)
            val suffix = lowerTypedWord.substring(apostropheIdx + 1)
            if (suffix == "s" || suffix.isEmpty()) {
                // UT-8: a DISABLED base is no longer a known word, so its
                // possessive must not be accepted as-is — fall through to the
                // AC-4 base-correction path (whose recursive autoCorrect call
                // applies the disabled check again). isWordDisabled keeps the
                // custom-word override.
                val baseDisabled = disabledWords.isNotEmpty() && isWordDisabled(base)
                if (!baseDisabled &&
                    (targets.isListWord(base) || customAndUserWords.contains(base))
                ) {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "AUTO-CORRECT skip (possessive of '$base'): '$typedWord'")
                    return typedWord
                }
                // AC-4: base is a typo — correct it alone, keep the suffix.
                val originalBase = typedWord.substring(0, apostropheIdx)
                val correctedBase = autoCorrect(originalBase, tuning)
                if (correctedBase != originalBase) {
                    val corrected = correctedBase + typedWord.substring(apostropheIdx)
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "AUTO-CORRECT (possessive base): '$typedWord' → '$corrected'")
                    return corrected
                }
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "AUTO-CORRECT skip (uncorrectable possessive base): '$typedWord'")
                return typedWord
            }
        }

        // 2. Enforce minimum word length for correction
        if (lowerTypedWord.length < (config?.autocorrect_min_word_length ?: Defaults.AUTOCORRECT_MIN_WORD_LENGTH)) {
            return typedWord
        }

        // 3.–4. Channel ranking (rule C): gated candidates, minimum edit cost +
        // λ · rank, then guard G and the frequency floor (channelDecide).
        if (channel) {
            val candidates = gatedCandidates(lowerTypedWord, targets, if (diagnosticsEnabled) rejectionLog else null, tuning)
                .map { ChannelCandidate(it.word, it.frequency, it.isAlias) }
            val maxFrequency = targets.maxFrequency
            probe?.invoke(ChannelProbe(lowerTypedWord, candidates, guardStem, frequencyFloor, maxFrequency))
            val editCosts = FloatArray(candidates.size) {
                ChannelEditCost.cost(lowerTypedWord, candidates[it].word, tuning.channel)
            }
            return channelDecide(typedWord, candidates, editCosts, guardStem,
                tuning.channel, frequencyFloor, maxFrequency, targets)
        }

        // 3.–4. Candidate sweep (see autocorrectSweep); reuse step 1.45's run.
        val bestCandidate: AutocorrectCandidate? =
            if (sweepDone) sweepBest
            else autocorrectSweep(lowerTypedWord, targets, if (diagnosticsEnabled) rejectionLog else null, tuning)

        // 5. Apply correction only if confident candidate found.
        // Custom/user-added words are injected at a low placeholder frequency
        // (1000) far below the binary dict's runtime scale (5.5k..1M), so any
        // non-zero slider floor would silently exclude EVERY custom word as a
        // correction target. The user added them explicitly, so exempt them
        // from the floor — analogous to the custom-word override in
        // isWordDisabled. (AC-2, 2026-07.)
        if (bestCandidate != null && isCommittable(bestCandidate, frequencyFloor)) {
            // Re-route alias-keyed winners through contractionAliases so the
            // returned form is the apostrophe-bearing contraction. Without
            // this, `donr → dont` (the alias-key) would stop there; the
            // user-visible result must be `don't` (see finalizeCorrection).
            val corrected = finalizeCorrection(typedWord, bestCandidate.word)
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "AUTO-CORRECT: '$typedWord' → '$corrected' " +
                "(winner=${bestCandidate.word} score=${"%.3f".format(bestCandidate.score)} " +
                "freq=${bestCandidate.frequency} source=${bestCandidate.source})")
            return corrected
        }

        // Diagnostic logging on rejection. Symmetric with the success log so
        // "why didn't it correct X?" is answerable from logcat.
        if (diagnosticsEnabled) {
            val top = rejectionLog.sortedByDescending { it.second }.take(5)
                .joinToString(", ") { "${it.first}=${"%.3f".format(it.second)}" }
            val reason = when {
                bestCandidate == null ->
                    "no candidate above threshold ${config?.autocorrect_char_match_threshold ?: Defaults.AUTOCORRECT_CHAR_MATCH_THRESHOLD}"
                bestCandidate.frequency < frequencyFloor ->
                    "best='${bestCandidate.word}' freq=${bestCandidate.frequency} < floor=$frequencyFloor"
                else -> "?"
            }
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "AUTO-CORRECT-REJECT: '$typedWord' [$reason]  top=[$top]")
        }

        return typedWord // No suitable correction found
    }

    /**
     * Steps 3–4 of [autoCorrect] under the BAND ranking: the pairwise band fold over
     * [gatedCandidates], in the order the sweep met them. Returns the best candidate by the
     * score / structural / frequency tiebreak, or null when nothing clears
     * `autocorrect_char_match_threshold`. The frequency floor and custom-word exemption are NOT
     * applied here (see [isCommittable]). Shared by step 1.45 (dropped-double margin) and
     * step 5, so the two never disagree about W.
     */
    private fun autocorrectSweep(
        lowerTypedWord: String,
        targets: CorrectionTargets,
        diagnostics: MutableList<Pair<String, Float>>?,
        tuning: AutocorrectTuning
    ): AutocorrectCandidate? {
        var best: AutocorrectCandidate? = null
        for (c in gatedCandidates(lowerTypedWord, targets, diagnostics, tuning)) {
            if (bandBeats(c, best, tuning)) best = c
        }
        return best
    }

    /**
     * Steps 3–4's candidate set, shared by both rankings: every admitted target ([targets], the
     * active-language view of the dictionary) that passes the prefix, length, disabled-word and
     * dual gates and scores at least `autocorrect_char_match_threshold`, in dictionary iteration
     * order. When [diagnostics] is non-null, every candidate scoring >= 0.4 is appended for
     * rejection logging.
     */
    private fun gatedCandidates(
        lowerTypedWord: String,
        targets: CorrectionTargets,
        diagnostics: MutableList<Pair<String, Float>>?,
        tuning: AutocorrectTuning
    ): List<AutocorrectCandidate> {
        // 3. Required-prefix rule. Configurable via `autocorrect_prefix_length`:
        //   - >0: candidate must share that many leading chars with typed word
        //   - 0:  no prefix required — typo on first char (e.g. "wuestion" →
        //         "question") is correctable. Skips the prefix filter entirely
        //         so the candidate sweep also covers off-by-one-on-first-char.
        // Clamped to typed-word length so a misconfigured huge prefix doesn't
        // short-circuit. Was previously hard-coded to 2, ignoring config.
        val configPrefixLength = (config?.autocorrect_prefix_length ?: Defaults.AUTOCORRECT_PREFIX_LENGTH).coerceAtLeast(0)
        val effectivePrefixLength = minOf(configPrefixLength, lowerTypedWord.length)
        val prefix: String? =
            if (effectivePrefixLength > 0) lowerTypedWord.substring(0, effectivePrefixLength)
            else null

        val wordLength = lowerTypedWord.length
        val charMatchThreshold = config?.autocorrect_char_match_threshold ?: Defaults.AUTOCORRECT_CHAR_MATCH_THRESHOLD
        val maxLengthDiff = (config?.autocorrect_max_length_diff ?: Defaults.AUTOCORRECT_MAX_LENGTH_DIFF).coerceAtLeast(0)

        val gated = ArrayList<AutocorrectCandidate>()

        // 4. Iterate through dictionary to find candidates.
        //
        //    Same-length candidates are scored by KEYBOARD-ADJACENCY-WEIGHTED
        //    positional match: each position contributes `1.0` for a perfect
        //    match, `~0.86` for an adjacent-key substitution (e.g. `q↔w`),
        //    down to `0` for distant pairs. Sum / wordLength yields a
        //    score in [0, 1] comparable to the old positional-match ratio.
        //
        //    Different-length candidates (up to `autocorrect_max_length_diff`)
        //    are scored via KeyAdjacency.weightedEditDistance — substitution
        //    cost = keyDistance, insertion/deletion cost = 1.0. Score is
        //    `1 - editDistance / maxLength`.
        //
        //    Why two paths? Position-wise scoring is faster (linear in
        //    word length, no DP) and is the right model when the candidate
        //    aligns with the typed word index-by-index. Levenshtein handles
        //    the harder case where one is a one-off insertion or deletion.
        //
        //    PERFORMANCE (fork, 2026-08-30; ported onto upstream's CorrectionTargets view):
        //    the sweep only visits the length band `autocorrect_max_length_diff` permits, using
        //    the lazy length → first-char index [autocorrectBucketsFor] built from the target
        //    lexicon. When a prefix is configured, only that first-char group is walked. The
        //    scored candidate set is unchanged (same words, same lengthDiff, same prefix check,
        //    same `targets.admits` gate); only the unrelated lengths/groups are skipped. A null
        //    index (Objenesis test instance) falls back to the full walk.
        val dict = targets.lexicon
        val buckets = autocorrectBucketsFor(dict)
        val bandMin = (wordLength - maxLengthDiff).coerceAtLeast(1)
        val bandMax = wordLength + maxLengthDiff

        // Scratch rows for the ±length DP, reused for every candidate in this sweep. The DP
        // rewrites every cell it reads, so one allocation per keystroke replaces two per
        // candidate (the sweep used to allocate ~200k tiny arrays for a 300k-word pack).
        val editPrev = FloatArray(bandMax + 2)
        val editCurr = FloatArray(bandMax + 2)

        fun consider(dictWord: String, candidateFrequency: Int) {
            val lengthDiff = kotlin.math.abs(dictWord.length - wordLength)
            if (lengthDiff > maxLengthDiff) return

            // Prefix match (when required by config).
            if (prefix != null && !dictWord.startsWith(prefix)) return

            // THE target gate (CorrectionTargets): a word of an inactive language is no target.
            // Tested after the length and prefix gates above. At the default
            // `autocorrect_prefix_length` 0 only the length gate runs, so this is reached for
            // every word within `autocorrect_max_length_diff` letters of the typed word: most of
            // the list for a 3-8 letter word, not "a few thousand". It stays cheap: one isEmpty()
            // check when no word is blocked, else one HashSet lookup.
            if (!targets.admits(dictWord)) return

            // Never across the Persian half-space (decision (d), 2026-10-23): a candidate that
            // adds, removes or moves a U+200C is a different spelling, not a typo fix — the
            // joined forms are real words and `نامهای` cannot say where its split belongs. The
            // bar offers those spellings instead (predictInternal). No-op without a U+200C.
            if (WordChars.crossesHalfSpace(lowerTypedWord, dictWord)) return

            // Never offer a user-disabled word as a CORRECTION TARGET.
            // `autoCorrect` previously consulted `isWordDisabled` nowhere, so
            // disabling "boston" still let "bostom → boston", and bundled
            // corpus-noise the user disabled (teh, wich, hav, …) stayed
            // reachable as targets. The `isNotEmpty` guard skips the per-word
            // lowercase in `isWordDisabled` for the common no-disabled-words
            // case (the dictionary scan runs ~52k times per correction).
            if (disabledWords.isNotEmpty() && isWordDisabled(dictWord)) return

            // Dual-gate scoring. Adjacency-weighted scores reward typos on
            // physically-near keys, but applied naively they let unrelated
            // 7-char words like "without" clear a 0.65 threshold against
            // typed "questin" (every char-pair has SOME adjacency similarity).
            //
            // Same-length path:
            //   - GATE 1: at least 50% of positions must exactly match.
            //     Rejects unrelated same-length words wholesale ("questin"
            //     vs "without" has 0 exact matches → fails).
            //   - GATE 2: weighted score must clear `charMatchThreshold`.
            //     Picks adjacency-rich matches ("tge" vs "the" passes both
            //     because 2/3 exact AND weighted ≈ 0.95).
            //
            // Length-diff path:
            //   - Position-by-position exact-counting is unreliable here
            //     (insertion/deletion shifts the alignment). Instead use
            //     an ABSOLUTE edit-distance budget: `ed ≤ lengthDiff + 2`.
            //     Allows the legitimate-typo case (lengthDiff=1, ed≈1.0
            //     for `questin → question`) while rejecting weakly-aligned
            //     unrelated candidates (ed≈3+ for `wuestion → wuthering`).
            var isTransposition = false
            var isMultiSub = false
            val score: Float = if (lengthDiff == 0) {
                if (isAdjacentTransposition(lowerTypedWord, dictWord)) {
                    // Damerau transposition fast path ("teh" → "the", "becuase"
                    // → "because", "recieve" → "receive"). A swap typo has only
                    // wordLength−2 exact positions, so for short words it can
                    // NEVER pass the 50% exact-ratio gate ("teh" vs "the" is
                    // 1/3 exact) even though it's among the most common typo
                    // classes. Score it as a mild, length-normalized penalty —
                    // just below a single adjacent-key substitution, so a
                    // genuine 1-sub candidate still outranks it on score and
                    // the within-gap frequency tiebreak resolves the rest
                    // ("teh": ten scores 0.959 vs the 0.950, gap < 0.10 →
                    // freq picks "the").
                    isTransposition = true
                    1f - tuning.transpositionPenalty / wordLength
                } else {
                // Pass 1: cheap exact-match count only (`==`, no keyDistance).
                // GATE 1a (ratio) + GATE 1b (sub-cap) depend solely on this, so
                // words that fail the gate — the large majority of the 98k dict
                // for any typed word — skip the expensive adjacency-weighted
                // sum (a keyDistance/hypot per position) entirely.
                var exactCount = 0
                for (i in 0 until wordLength) {
                    if (lowerTypedWord[i] == dictWord[i]) exactCount++
                }
                val substitutions = wordLength - exactCount
                isMultiSub = substitutions >= 2
                if (exactCount.toFloat() / wordLength >= tuning.minExactRatio &&
                    substitutions <= tuning.maxSubstitutions
                ) {
                    // Pass 2: adjacency-weighted score, only for gate survivors.
                    var weightedSum = 0f
                    for (i in 0 until wordLength) {
                        weightedSum += KeyAdjacency.substitutionScore(lowerTypedWord[i], dictWord[i])
                    }
                    weightedSum / wordLength
                } else -1f
                }
            } else {
                val maxEd = lengthDiff + tuning.lengthEditBudget
                // Score can only pass while `ed ≤ (1 - threshold) · maxLen`; tighten the
                // early-abandon budget to that (sound: anything above is rejected below
                // anyway), which prunes the ±2 band for short words.
                val maxLen = maxOf(wordLength, dictWord.length).toFloat()
                val scoreBudget = (1f - charMatchThreshold) * maxLen
                val budget = minOf(maxEd, scoreBudget)
                if (budget < lengthDiff) {
                    -1f
                } else {
                    // Early-abandon budget: most dict words in the ±length band are
                    // unrelated and blow past the budget after 2-3 DP rows. When ed > budget
                    // the sweep rejects anyway, so a fast above-budget lower bound is
                    // equivalent and avoids the full n×m DP over ~50% of 98k words.
                    val ed = KeyAdjacency.weightedEditDistance(
                        lowerTypedWord, dictWord, budget, editPrev, editCurr,
                    )
                    if (ed <= budget) (1f - ed / maxLen).coerceAtLeast(0f) else -1f
                }
            }

            if (diagnostics != null && score >= 0.4f) {
                diagnostics += dictWord to score
            }

            if (score >= charMatchThreshold) {
                // One alias lookup for both the flag and the provenance (see
                // CorrectionTargets.sourceOf(word, isAlias)); it is a lowercase + two probes.
                val isAliasWord = replaceAliasFor(dictWord) != null
                gated += AutocorrectCandidate(
                    dictWord, score, candidateFrequency,
                    isAliasWord, isTransposition, isMultiSub,
                    // A shared instance (no allocation); a target here is admitted, so never null.
                    targets.sourceOf(dictWord, isAliasWord) ?: targets.gate.nativeSource,
                )
            }
        }

        // Walk the same groups in the same order as the old Sequence: lengths ascending, then
        // the per-first-character map's values. No coroutine state machine or Pair per word.
        if (buckets != null) {
            var length = bandMin
            while (length <= bandMax) {
                val byChar = buckets[length]
                if (byChar != null) {
                    if (prefix != null) {
                        val group = byChar[prefix[0]]
                        if (group != null) {
                            for (word in group) {
                                val frequency = dict[word]
                                if (frequency != null) consider(word, frequency)
                            }
                        }
                    } else {
                        for (group in byChar.values) {
                            for (word in group) {
                                val frequency = dict[word]
                                if (frequency != null) consider(word, frequency)
                            }
                        }
                    }
                }
                length++
            }
        } else {
            for ((word, frequency) in dict) consider(word, frequency)
        }

        return gated
    }

    /**
     * The band fold's pairwise rule: does gated candidate [c] replace [bestCandidate]?
     */
    private fun bandBeats(c: AutocorrectCandidate, bestCandidate: AutocorrectCandidate?, tuning: AutocorrectTuning): Boolean {
        // Tiebreaker — RAW-score dominance first, then structural
        // rules inside the ±SCORE_TIEBREAK_GAP band, then frequency:
        //   1. SCORE PRIMARY — a candidate more than the gap better
        //      wins outright (`wuestion → question` 0.986 beats the
        //      freq-popular but distant `within`).
        //   2. Within the band, ALIAS PRIVILEGE: a bare-contraction
        //      key wins against a non-alias ONLY at equal-or-better
        //      raw score. This flips true ties toward the contraction
        //      (`donr → don't`, dont/done both 0.972) but — unlike the
        //      old +0.15 score bonus, which could beat candidates up
        //      to 0.15 STRONGER — can no longer override a
        //      structurally better match (`thier → their`, not
        //      `this'd`: the transposition outscores the 2-sub alias).
        //   3. Within the band, TRANSPOSITION beats a 2-substitution
        //      candidate regardless of frequency: one swap is almost
        //      always the intent vs two independent wrong keys
        //      (`thsi → this`, not the more frequent `that`).
        //   4. FREQ — otherwise the more common word wins (the normal
        //      "several 1-sub candidates" case).
        // The gap is `tuning.bandGap` (default SCORE_TIEBREAK_GAP).
        val bestIsAlias = bestCandidate?.isAlias == true
        val isAlias = c.isAlias
        return when {
            bestCandidate == null -> true
            // Raw-score dominance beyond the gap.
            c.score > bestCandidate.score + tuning.bandGap -> true
            c.score < bestCandidate.score - tuning.bandGap -> false
            // Alias vs alias: structural closeness (raw score) wins,
            // NOT frequency — sibling contractions (`hadnt` vs `hasnt`)
            // sit at similar freqs and typing `hadnr` means `hadnt`.
            isAlias && bestIsAlias -> c.score > bestCandidate.score
            // Alias privilege: only at equal-or-better raw score.
            isAlias && !bestIsAlias -> c.score >= bestCandidate.score
            bestIsAlias && !isAlias -> c.score > bestCandidate.score
            // One Damerau swap beats two independent substitutions.
            c.isTransposition && bestCandidate.isMultiSub -> true
            bestCandidate.isTransposition && c.isMultiSub -> false
            // Within the band, normal case → frequency wins.
            c.frequency > bestCandidate.frequency -> true
            c.frequency < bestCandidate.frequency -> false
            // Score-close AND freq-tied → deterministic by score.
            else -> c.score > bestCandidate.score
        }
    }

    /**
     * The channel ranking's decision (rule C + guard G, eval 2026-10-18 §1.1), given the gated
     * [candidates] and each one's edit cost in [editCosts]: pick the minimum `E + λ · rank`;
     * when step 1.5 deferred with [guardStem], keep [typedWord] if `γ + λ · rank(stem)` is no
     * worse than the winner; then the frequency floor / custom-word exemption and the
     * alias/capitalization finalization, exactly as the band ranking applies them.
     *
     * Internal so `ChannelRankingEval` can replay a probed input under many weights with the
     * production decision; production calls it once per autocorrect.
     */
    internal fun channelDecide(
        typedWord: String,
        candidates: List<ChannelCandidate>,
        editCosts: FloatArray,
        guardStem: String?,
        weights: ChannelWeights,
        frequencyFloor: Int,
        maxFrequency: Int,
        targets: CorrectionTargets = correctionTargets(),
    ): String {
        var index = ChannelRanker.pick(candidates, editCosts, maxFrequency, weights.frequencyWeight, weights.aliasBonus)
        if (index < 0) {
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "AUTO-CORRECT-REJECT (channel): '$typedWord' [no candidate]")
            return completeUncorrected(typedWord, weights, frequencyFloor, maxFrequency, targets)
        }
        // The user's own word outranks a re-doubling guess — the band path's DD-M rule ("a W the
        // user added by hand keeps it"): with `help` added by hand, `helo` stays `help` rather
        // than becoming `hello`. When the winner only re-doubles letters and the best candidate
        // that does not is a custom/user word, that word wins. The eval corpora carry no user
        // words, so no measured outcome depends on this (eval doc §6).
        val lowerTyped = typedWord.lowercase()
        if (customAndUserWords.isNotEmpty() && candidates[index].word !in customAndUserWords &&
            isDoubleReduction(lowerTyped, candidates[index].word)
        ) {
            val others = candidates.indices.filter { !isDoubleReduction(lowerTyped, candidates[it].word) }
            val best = ChannelRanker.pick(
                others.map { candidates[it] }, FloatArray(others.size) { editCosts[others[it]] },
                maxFrequency, weights.frequencyWeight, weights.aliasBonus,
            )
            if (best >= 0 && candidates[others[best]].word in customAndUserWords) index = others[best]
        }
        val winner = candidates[index]
        val winnerCost = ChannelRanker.totalCost(editCosts[index], winner.frequency, maxFrequency,
            weights.frequencyWeight, winner.isAlias, weights.aliasBonus)
        // Rule C2 (eval doc §3.1): a re-doubling ("spaming" → "spamming") bypasses guard G, as
        // DD-M ran before the guard in the band path.
        if (guardStem != null && !isDoubleReduction(lowerTyped, winner.word)) {
            val stemFrequency = targets.listFrequency(guardStem)  // a keep-decision: the whole list
            val keepCost = weights.inflectionCost +
                weights.frequencyWeight * ChannelRanker.rankSteps(stemFrequency, maxFrequency)
            if (keepCost <= winnerCost) {
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "AUTO-CORRECT skip (inflection of '$guardStem', " +
                    "keep=${"%.3f".format(keepCost)} <= ${winner.word}=${"%.3f".format(winnerCost)}): '$typedWord'")
                return typedWord
            }
        }
        // ρ (round 6, eval doc §16): a typed word that is the start of a dictionary word may be
        // unfinished (`tomorr` → `tomorrow`, not `timor`). Keep it when believing so is no worse
        // than the winner, unless the winner itself completes the typed word (`thi` → `this`).
        // "Unfinished words" = Off (round 7, eval doc §19) skips this step: the stack before round 6.
        val winnerCompletes = winner.word.startsWith(lowerTyped)
        if (weights.unfinishedWordMode != UnfinishedWordMode.OFF &&
            weights.completionCost != Float.POSITIVE_INFINITY &&
            lowerTyped.length >= weights.completionMinLength &&
            !winnerCompletes
        ) {
            val completionFrequency = bestCompletionFrequency(lowerTyped)
            if (completionFrequency > 0) {
                val keepCost = weights.completionCost +
                    weights.frequencyWeight * ChannelRanker.rankSteps(completionFrequency, maxFrequency)
                if (keepCost <= winnerCost) {
                    if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "AUTO-CORRECT skip (unfinished word, " +
                        "keep=${"%.3f".format(keepCost)} <= ${winner.word}=${"%.3f".format(winnerCost)}): '$typedWord'")
                    // "Complete the word" (rule C7 case a): finish it when the completion is confident.
                    if (weights.unfinishedWordMode == UnfinishedWordMode.COMPLETE) {
                        confidentCompletion(lowerTyped, weights, frequencyFloor, maxFrequency, targets)?.let {
                            return finalizeCorrection(typedWord, it)
                        }
                    }
                    return typedWord
                }
            }
        }
        // κ (round 5, eval doc §13): a correction farther than the maximum cost is not made.
        if (editCosts[index] > weights.maxCorrectionCost) {
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "AUTO-CORRECT-REJECT (channel): '$typedWord' " +
                "[best='${winner.word}' edit=${"%.3f".format(editCosts[index])} > max=${weights.maxCorrectionCost}]")
            return completeUncorrected(typedWord, weights, frequencyFloor, maxFrequency, targets)
        }
        if (winner.frequency < frequencyFloor && winner.word !in customAndUserWords) {
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "AUTO-CORRECT-REJECT (channel): '$typedWord' " +
                "[best='${winner.word}' freq=${winner.frequency} < floor=$frequencyFloor]")
            return completeUncorrected(typedWord, weights, frequencyFloor, maxFrequency, targets)
        }
        // Rule C7 case c (flag W): the winner is a completion, but a confident, more frequent one wins.
        if (winnerCompletes && weights.unfinishedWordMode == UnfinishedWordMode.COMPLETE && weights.completeOverCompletion) {
            confidentCompletion(lowerTyped, weights, frequencyFloor, maxFrequency, targets)
                ?.takeIf { it != winner.word }
                ?.let { return finalizeCorrection(typedWord, it) }
        }
        val corrected = finalizeCorrection(typedWord, winner.word)
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "AUTO-CORRECT (channel): '$typedWord' → '$corrected' " +
            "(edit=${"%.3f".format(editCosts[index])} total=${"%.3f".format(winnerCost)} freq=${winner.frequency})")
        return corrected
    }

    /**
     * The frequency of the most frequent enabled dictionary word that strictly extends
     * [lowerTyped] (`tomorr` → tomorrow), or 0 when there is none — rule ρ's completion. Reads
     * the prefix index's bucket for the first [PREFIX_INDEX_MAX_LENGTH] letters; a predictor
     * without an index (test fixtures built by reflection) scans the dictionary.
     */
    internal fun bestCompletionFrequency(lowerTyped: String): Int = completionsOf(lowerTyped).bestFrequency

    /**
     * The two most frequent enabled dictionary words that strictly extend a typed word: [best]
     * (ties: the alphabetically first) with [bestFrequency], and the runner-up's
     * [secondFrequency] (0 when there is at most one completion). Rule ρ reads [bestFrequency];
     * rule C7 also reads [best] and the lead over [secondFrequency] (eval doc §19.1).
     */
    internal data class Completions(val best: String?, val bestFrequency: Int, val secondFrequency: Int)

    /**
     * [Completions] of [lowerTyped]. Reads the prefix index's bucket for the first
     * [PREFIX_INDEX_MAX_LENGTH] letters; a predictor without an index (test fixtures built by
     * reflection) scans the dictionary.
     */
    internal fun completionsOf(lowerTyped: String, targets: CorrectionTargets? = null): Completions {
        val dict = dictionary.get()
        // The field is null only on an Objenesis-built predictor (constructor skipped).
        @Suppress("USELESS_CAST")
        val index = (prefixIndex as AtomicReference<MutableMap<String, MutableSet<String>>>?)?.get()
        val bucket: Collection<String> =
            if (index.isNullOrEmpty()) dict.keys
            else index[lowerTyped.take(PREFIX_INDEX_MAX_LENGTH)] ?: return Completions(null, 0, 0)
        var best: String? = null
        var bestFreq = 0
        var second = 0
        for (word in bucket) {
            if (word.length <= lowerTyped.length || !word.startsWith(lowerTyped)) continue
            // A completion that is COMMITTED (rule C7) must be an admitted target; rule ρ's
            // keep-decision passes no view and counts every list word.
            val freq = (if (targets != null) targets[word] else dict[word]) ?: continue
            // Below the runner-up it can change nothing (skips the disabled-word lookup).
            if (freq <= 0 || freq < second) continue
            if (disabledWords.isNotEmpty() && isWordDisabled(word)) continue
            val current = best
            if (current == null || freq > bestFreq || (freq == bestFreq && word < current)) {
                if (current != null) second = bestFreq // the previous best becomes the runner-up
                best = word
                bestFreq = freq
            } else if (freq > second) {
                second = freq
            }
        }
        return Completions(best, bestFreq, second)
    }

    /**
     * Rule C7's completion (round 7, eval doc §19.1): the most frequent completion of
     * [lowerTyped] when it is confident — the typed word has at least `completeMinLength` letters,
     * the completion adds at most `completeMaxGap` letters, clears the frequency floor (or is the
     * user's own word) and leads the second completion by at least `completeMargin` rank steps.
     * Null otherwise.
     */
    internal fun confidentCompletion(
        lowerTyped: String,
        weights: ChannelWeights,
        frequencyFloor: Int,
        maxFrequency: Int,
        targets: CorrectionTargets = correctionTargets(),
    ): String? {
        if (lowerTyped.length < weights.completeMinLength) return null
        val c = completionsOf(lowerTyped, targets)
        val best = c.best ?: return null
        if (best.length - lowerTyped.length > weights.completeMaxGap) return null
        if (c.bestFrequency < frequencyFloor && best !in customAndUserWords) return null
        if (c.secondFrequency > 0 &&
            ChannelRanker.rankSteps(c.secondFrequency, maxFrequency) -
            ChannelRanker.rankSteps(c.bestFrequency, maxFrequency) < weights.completeMargin
        ) return null
        return best
    }

    /**
     * The channel path's "no correction" exit: the typed word, or under "Complete the word" with
     * flag B (rule C7 case b) its confident completion.
     */
    private fun completeUncorrected(
        typedWord: String,
        weights: ChannelWeights,
        frequencyFloor: Int,
        maxFrequency: Int,
        targets: CorrectionTargets,
    ): String {
        if (weights.unfinishedWordMode != UnfinishedWordMode.COMPLETE || !weights.completeWhenUncorrected) return typedWord
        val completion = confidentCompletion(typedWord.lowercase(), weights, frequencyFloor, maxFrequency, targets) ?: return typedWord
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, "AUTO-CORRECT (complete, uncorrected): '$typedWord' → '$completion'")
        return finalizeCorrection(typedWord, completion)
    }

    /** Step-5 commit test: clears the frequency floor, or is the user's own word (AC-2). */
    private fun isCommittable(candidate: AutocorrectCandidate, frequencyFloor: Int): Boolean =
        candidate.frequency >= frequencyFloor || customAndUserWords.contains(candidate.word)

    /**
     * Output form of an autocorrect target: alias keys are re-routed through
     * [contractionAliases] (`dont` → `don't`, I-contractions capitalised) unless
     * the key is the user's own word (C-5 guard #4), else the typed word's
     * capitalisation is preserved. Shared by steps 1.4, 1.45 and 5.
     */
    private fun finalizeCorrection(typedWord: String, word: String): String {
        val aliasTarget = if (word in customAndUserWords) null else replaceAliasFor(word)
        return if (aliasTarget != null && aliasTarget.startsWith("i'")) {
            aliasTarget.replaceFirstChar { it.uppercase() }
        } else {
            preserveCapitalization(typedWord, aliasTarget ?: word)
        }
    }

    /**
     * Step 1.45 candidate: the most frequent dictionary word made by doubling one
     * letter of [lowerTypedWord] in place ("helo" → "hello"), or null. Same gates
     * as the step-1.4 collapse (typed length above `autocorrect_min_word_length`,
     * `autocorrect_max_length_diff >= 1`); letters-only input ([WordChars.isSpelledWithLetters]:
     * Indic spelling marks on their letters count as letters, so a Bangla word is not skipped);
     * disabled words are never offered; the frequency floor applies except to the user's own
     * words. Only a LETTER is doubled: a doubled vowel sign or virama is never a spelling.
     * TODO: a Bangla doubled consonant is a conjunct (`ক্ক`, letter + hasanta + letter), not a
     * repeated letter; offering `পাকা` → `পাক্কা` needs its own insertion rule and an eval.
     */
    private fun droppedDoubleTarget(lowerTypedWord: String, targets: CorrectionTargets, frequencyFloor: Int): String? {
        if (lowerTypedWord.length <= (config?.autocorrect_min_word_length ?: Defaults.AUTOCORRECT_MIN_WORD_LENGTH) ||
            (config?.autocorrect_max_length_diff ?: Defaults.AUTOCORRECT_MAX_LENGTH_DIFF) < 1 ||
            !WordChars.isSpelledWithLetters(lowerTypedWord)
        ) return null
        var best: String? = null
        var bestFreq = -1
        for (i in lowerTypedWord.indices) {
            if (!lowerTypedWord[i].isLetter()) continue
            val inserted = StringBuilder(lowerTypedWord).insert(i, lowerTypedWord[i]).toString()
            val freq = targets[inserted] ?: continue
            if (disabledWords.isNotEmpty() && isWordDisabled(inserted)) continue
            if (freq < frequencyFloor && inserted !in customAndUserWords) continue
            if (freq > bestFreq) {
                best = inserted
                bestFreq = freq
            }
        }
        return best
    }

    /**
     * Preserve capitalization of original word when applying correction.
     *
     * Examples:
     * - "teh" + "the" → "the"
     * - "Teh" + "the" → "The"
     * - "TEH" + "the" → "THE"
     */
    private fun preserveCapitalization(originalWord: String, correctedWord: String): String {
        if (originalWord.isEmpty() || correctedWord.isEmpty()) {
            return correctedWord
        }

        // Check if ALL uppercase
        val isAllUpper = originalWord.all { it.isUpperCase() || !it.isLetter() }

        if (isAllUpper) {
            return correctedWord.uppercase()
        }

        // Check if first letter uppercase (Title Case)
        if (originalWord[0].isUpperCase()) {
            return correctedWord[0].uppercase() + correctedWord.substring(1)
        }

        return correctedWord
    }

    /**
     * Get dictionary size
     */
    fun getDictionarySize(): Int {
        return dictionary.get().size
    }

    /**
     * Helper class to store word candidates with scores (used by
     * `predictWords` — score is the unified ranking integer from
     * `calculateUnifiedScore`, NOT a [0,1] match score).
     */
    private data class WordCandidate(
        val word: String,
        val score: Int,
        /** Penalized prefix score when this is a typo-tolerant candidate; null for exact matches. */
        val fuzzyPrefixScore: Int? = null,
        /** Came from the secondary-language dictionary (scored outside the unified breakdown). */
        val fromSecondary: Boolean = false,
        /** Prefix score used instead of the prefix match (half-space spelling variants). */
        val prefixScoreOverride: Int? = null,
    )

    /**
     * Helper class to store autocorrect candidates.
     *
     * `score` is the RAW adjacency-weighted match quality in [0, 1] (no
     * bonuses — alias preference is a tiebreak RULE, not a score bump).
     * `frequency` is the raw dictionary frequency (scale varies by loader —
     * binary 5K-1M, JSON 100-10K). The structural flags feed the in-band
     * tiebreaker: alias privilege (equal-or-better raw only) and
     * transposition-beats-2-substitutions.
     *
     * Kept distinct from `WordCandidate` so the prediction path's
     * Int-score contract isn't conflated with the autocorrect path's
     * Float-score-+-Int-freq pair.
     */
    private data class AutocorrectCandidate(
        val word: String,
        val score: Float,
        val frequency: Int,
        val isAlias: Boolean,
        val isTransposition: Boolean,
        val isMultiSub: Boolean,
        /** Where the target comes from ([CorrectionTargets.sourceOf]); never an inactive language. */
        val source: CorrectionSource,
    )

    /**
     * Result class containing predictions and their scores
     */
    /**
     * @property metas per-suggestion provenance parallel to [words] (Task B
     *   transparency); null on legacy/empty paths. Origin is DICTIONARY_PREFIX
     *   for every unified-scorer word; breakdowns are present for primary-
     *   dictionary words (secondary-dictionary entries carry origin only).
     */
    data class PredictionResult(
        @JvmField val words: List<String>,
        @JvmField val scores: List<Int>,
        @JvmField val metas: List<SuggestionMeta>? = null
    )
}
