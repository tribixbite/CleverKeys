package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertWithMessage
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Test
import tribixbite.cleverkeys.autocorrect.AutocorrectContextGuard
import tribixbite.cleverkeys.autocorrect.SecondaryBypassEval
import tribixbite.cleverkeys.autocorrect.SpaceCommitResolver
import java.io.File

/**
 * Multilingual lookup audit A.5 (2026-11-30): ONE table of "what is this token" answers, per
 * language setup, so the eight lookup predicates can no longer drift apart unseen. Every input of
 * the audit's §1.4 disagreement list is a row; the setups are en, fr, en+fr, fr+en, en+es, en+de,
 * en+it (primary+secondary), each a [WordPredictor] over the SHIPPED dictionaries wired to the
 * typing [ContractionManager] as the device wires them ([MultilingualTypingFixture]).
 *
 * Columns, computed through the production code paths:
 *  - **commit**: what space commits — [SpaceCommitResolver.resolve] with the real known-contraction
 *    predicate ([SuggestionHandler.typedFormIsKnownContraction]) and [WordPredictor.autoCorrect];
 *  - **dict**: [WordPredictor.isInDictionary]; **gate**: [WordPredictor.isInCombinedDictionary];
 *  - **known**: the typed known-contraction predicate (table forms + the elision rule);
 *  - **prompt**: "Add … to dictionary?" after a KEPT word — [AutocorrectContextGuard.shouldOfferAddToDictionary]
 *    with SuggestionHandler's own rule [SuggestionHandler.isKnownForDictionaryOffers] (user words are
 *    empty here);
 *  - **chip**: the bar's exact-add chip for the typed word under the same rule, assuming the word is
 *    not already on the slate (a known contraction is put there by the injection block);
 *  - **pair**: [WordPredictor.ngramLanguageOf] of the word alone (null = the active language).
 *
 * Not modelled here, and why: the I-word capital (`i` → `I`) is SuggestionHandler's own step before
 * autocorrect (identity here; pinned by `TypedContractionKeptTest` and the I-word tests); the bar's
 * prefix slate (the chip column assumes the typed word is not already one of its entries, which
 * holds for every unknown row); user words, disabled words and language packs (none installed); the
 * swipe path (P4/P9). Those need the handler or the engine harnesses.
 *
 * Invariants asserted over every row and setup (audit §4.A.5):
 *  1. a token the learning gate calls known never gets an add prompt;
 *  2. a token kept at space is never offered as unknown (prompt or chip) unless the gate does not
 *     know it either;
 *  3. the typed key and the typed display form of one contraction commit the same text in a setup,
 *     or [KEY_FORM_EXCEPTIONS] says why not, or the form is no contraction of the setup's
 *     languages and is left as typed (then the key is an unrelated word there: French only,
 *     `im` → `il` while `i'm` stays);
 *  4. swapping primary and secondary (en+fr ↔ fr+en) never changes whether an elision is a word.
 *  5. a word typed with an apostrophe keeps it: committed as typed, as a contraction/elision the
 *     setup knows, or (English primary) as its possessive with the base corrected (2026-12-01).
 *
 * The whole table is written to `build/eval/word-identity-matrix.tsv` for review.
 *
 * Mock tier (android.util.Log), real shipped assets.
 */
class WordIdentityMatrixTest {

    /** One setup's answers for one input. */
    private data class Cell(
        val commit: String,
        val dict: Boolean,
        val gate: Boolean,
        val known: Boolean,
        val prompt: Boolean?,
        val chip: Boolean,
        val pair: String?,
        /** The committed text is itself a known contraction/elision in the setup (not a TSV column). */
        val commitKnown: Boolean,
    )

    companion object {
        /** primary to secondary (null = monolingual), in table order. */
        private val SETUPS: List<Pair<String, String?>> = listOf(
            "en" to null, "fr" to null, "en" to "fr", "fr" to "en", "en" to "es", "en" to "de", "en" to "it",
        )

        /** The rows: every §1.4 input plus the controls each one needs. */
        private val INPUTS: List<String> = listOf(
            // English words, typos and contractions (both spellings)
            "the", "house", "well", "its", "trees", "teh", "thier",
            "dont", "don't", "im", "i'm", "cant", "can't", "lets", "let's",
            // French elisions as shipped (REPLACE and PAIRED forms), typed in full and as keys
            "c'est", "cest", "j'ai", "jai", "qu'il", "l'homme", "aujourd'hui", "t'es", "m'a", "l'une", "qu'elle",
            // accent left out (D4, D13) and forms outside the tables (D5, D6 curly)
            "tres", "fenetre", "ecole", "meme", "deja", "l'ecole", "c'etait", "d'etre",
            "qu'à", "l'œil", "s'y", "n'y", "c’est", "d'accord",
            // French REPLACE keys that are words of another language (D1, D2)
            "my", "love", "day", "men", "los", "del", "das", "den",
            // rare accent twins one edit from a common English word (D14)
            "thes", "spe", "hor", "ubt", "ando",
            // Spanish, German, Italian
            "tambien", "también", "como", "fuss", "geht's", "l'acqua", "dell'acqua", "l'universita",
            // possessive and compound (D8)
            "kids'", "well-known",
            // 2026-12-01, a typed apostrophe word keeps its apostrophe: typos around the apostrophe
            // of a known contraction, a possessive with a typo'd base, English `'s` forms
            "dom't", "do'nt", "c'esst", "embeer's", "that's", "it's", "she's", "what's",
        )

        /**
         * Expected space commits that the audit, the r35-r37 reports or this change decided,
         * keyed by `input` → (setup label → commit). A setup not listed is reported, not asserted.
         */
        private val EXPECTED_COMMIT: Map<String, Map<String, String>> = mapOf(
            // French alone: `the` is an English word of the French list and no correction target
            // without English (CorrectionTargets, 2026-12-02); the French elision key `ten` (h→n) is.
            "teh" to all("the") + mapOf("fr" to "t'en"),
            "the" to all("the"),
            "dont" to mapOf("en" to "don't", "en+es" to "don't", "en+de" to "don't", "en+it" to "don't", "en+fr" to "dont"),
            "don't" to all("don't"),
            // `im` is a list word of de (rank 24) only. Until 2026-12-01 the fr/es/it lists held it too
            // (148/150/140, the English key as web-text noise; ForeignLeakDriftTest), and the sidecar
            // demoted it whenever any of them was active (collisions_en).
            "im" to mapOf("en" to "I'm", "en+fr" to "I'm", "en+es" to "I'm", "en+it" to "I'm", "en+de" to "im", "fr" to "il"),
            "c'est" to all("c'est"),
            // The English list held `cest` until 2026-12-01, which demoted the French key for fr+en.
            "cest" to mapOf("fr" to "c'est", "fr+en" to "c'est"),
            "j'ai" to all("j'ai"),
            "qu'il" to all("qu'il"),
            "t'es" to all("t'es"),
            "l'une" to all("l'une"),
            "tres" to mapOf("en+fr" to "très", "fr" to "très", "fr+en" to "très"),
            "fenetre" to mapOf("en+fr" to "fenêtre", "fr" to "fenêtre", "fr+en" to "fenêtre"),
            "l'ecole" to mapOf("fr" to "l'école", "en+fr" to "l'école", "fr+en" to "l'école"),
            "c'etait" to mapOf("fr" to "c'était", "en+fr" to "c'était", "fr+en" to "c'était"),
            "qu'à" to all("qu'à"),
            "l'œil" to mapOf("fr" to "l'œil", "en+fr" to "l'œil", "fr+en" to "l'œil"),
            "c’est" to all("c’est"),
            "my" to mapOf("fr" to "m'y", "fr+en" to "my", "en" to "my", "en+fr" to "my"),
            "love" to mapOf("fr+en" to "love", "en+fr" to "love"),
            "day" to mapOf("fr+en" to "day"),
            "men" to mapOf("fr+en" to "men"),
            "thes" to mapOf("en+fr" to "the"),
            "tambien" to mapOf("en+es" to "también"),
            "l'acqua" to mapOf("en+it" to "l'acqua"),
            "dell'acqua" to mapOf("en+it" to "dell'acqua"),
            "l'universita" to mapOf("en+it" to "l'università"),
            // German only knows `geht's` with German active. French only it is left as typed (a final
            // `'s` is no possessive there; it was `gent's`). English only it reads as the possessive
            // of a typo and the base is corrected, suffix kept: the documented residue of
            // TypedApostropheGuard rule 2.
            "geht's" to mapOf("en+de" to "geht's", "fr" to "geht's", "fr+en" to "geht's", "en" to "get's"),
            "fuss" to mapOf("en+de" to "fuss"),
            // 2026-12-01: a typed apostrophe word that is no contraction of an active language is
            // left as typed (TypedApostropheGuard). Each was a neighbour of its apostrophe-free
            // spelling, or that spelling: fr `i'm` → `ibm`, `can't` → `tant`; en `qu'il` → `quill`,
            // `l'homme` → `homme`, `t'es` → `yes`, `d'accord` → `accord`, `qu'elle` → `quells`.
            // (`c'est`, `j'ai`, `don't`, `c’est` carry their new cells in their rows above.)
            "i'm" to mapOf("fr" to "i'm"),
            "can't" to mapOf("fr" to "can't", "en" to "can't"),
            "l'homme" to mapOf("en" to "l'homme", "en+es" to "l'homme", "en+de" to "l'homme", "en+it" to "l'homme", "fr" to "l'homme"),
            "d'accord" to mapOf("en" to "d'accord", "en+es" to "d'accord", "en+de" to "d'accord", "en+it" to "d'accord"),
            "qu'elle" to mapOf("en" to "qu'elle", "en+es" to "qu'elle", "en+de" to "qu'elle", "en+it" to "qu'elle"),
            "m'a" to mapOf("en" to "m'a"),
            "s'y" to mapOf("en" to "s'y"),
            // The apostrophe-free `im` typed with French alone is an ordinary typo (it left the
            // French list on 2026-12-01): corrected to `il`, as any two-letter slip is.
            // A typo AROUND the apostrophe reaches the contraction of either active language
            // (2026-12-02, ApostropheContractionRoute): en+fr `dont` is French *whose* and `cest`
            // a key of the secondary only, which left both as typed before. With the contraction's
            // language inactive it stays as typed.
            "dom't" to mapOf("en" to "don't", "en+es" to "don't", "en+de" to "don't", "en+it" to "don't", "en+fr" to "don't", "fr" to "dom't", "fr+en" to "don't"),
            "do'nt" to mapOf("en" to "don't", "en+fr" to "don't", "fr" to "do'nt"),
            "c'esst" to mapOf("fr" to "c'est", "fr+en" to "c'est", "en" to "c'esst", "en+fr" to "c'est"),
            // A possessive's base is corrected where `'s` is a possessive (English primary) only.
            "embeer's" to mapOf("en" to "ember's", "en+fr" to "ember's", "fr" to "embeer's", "fr+en" to "embeer's"),
            "she's" to mapOf("en" to "she's", "fr" to "she's", "fr+en" to "she's"),
            "that's" to all("that's"),
            "it's" to all("it's"),
        )

        /** Expected known-contraction answers for elision rows, per setup (absent = not asserted). */
        private val EXPECTED_KNOWN: Map<String, Map<String, Boolean>> = mapOf(
            "qu'à" to mapOf("en" to false, "fr" to true, "en+fr" to true, "fr+en" to true, "en+es" to false),
            "l'œil" to mapOf("en" to false, "fr" to true, "en+fr" to true, "fr+en" to true),
            "s'y" to mapOf("fr" to true, "en+fr" to true, "fr+en" to true),
            "c’est" to mapOf("fr" to true, "en+fr" to true, "fr+en" to true, "en" to false),
            "l'ecole" to mapOf("fr" to false, "en+fr" to false, "fr+en" to false),
            "dell'acqua" to mapOf("en+it" to true, "en+fr" to false),
        )

        /** Single-word pair language (null = the active one), per setup (absent = not asserted). */
        private val EXPECTED_PAIR: Map<String, Map<String, String?>> = mapOf(
            "the" to mapOf("en+fr" to "en", "fr+en" to "en", "en+es" to "en"),
            "c'est" to mapOf("en+fr" to "fr", "fr+en" to "fr"),
            "fenetre" to mapOf("en+fr" to null),
            // `house` is in the French list too, within the margin: undecided alone (a pair with `the` is English).
            "house" to mapOf("en+fr" to null, "fr+en" to null),
        )

        /**
         * Invariant 3's documented exceptions: (setup, key, display form) → why the two spellings
         * commit different text there.
         */
        private val KEY_FORM_EXCEPTIONS: Map<Triple<String, String, String>, String> = mapOf(
            Triple("en+fr", "dont", "don't") to "French `dont` (whose) is a word of the active secondary: the key is demoted (audit A.1)",
            Triple("en+de", "im", "i'm") to "German `im` is a word of the active secondary: the key is demoted (A.1); the I-word capital of `i'm` is the handler's",
            Triple("en", "im", "i'm") to "`i'm` gets its capital from the handler's I-word step, not modelled here",
            Triple("en+fr", "im", "i'm") to "as English alone since `im` left the French list (2026-12-01): the I-word capital is the handler's",
            Triple("en+es", "im", "i'm") to "as English alone since `im` left the Spanish list (2026-12-01)",
            Triple("en+it", "im", "i'm") to "as English alone since `im` left the Italian list (2026-12-01)",
            Triple("fr+en", "dont", "don't") to "French `dont` is a French word; English is the secondary, whose keys have no display forms on the tap path (D3; 2.1 WordIdentity)",
            Triple("fr+en", "im", "i'm") to "English secondary: no display forms for its keys (D3), so the English list word `im` is kept as typed",
            Triple("fr+en", "cant", "can't") to "English secondary: no display forms for its keys (D3); `cant` is a French list word",
            Triple("fr+en", "lets", "let's") to "English secondary: no display forms for its keys (D3)",
            Triple("en+it", "cest", "c'est") to "the Italian list holds `est` (rank 103), so `c'est` reads as an Italian elision; `cest` is a word of neither list (English held it until 2026-12-01) and is corrected",
            Triple("en+fr", "cest", "c'est") to "`cest` is a French list word and a secondary has no display forms (audit D3), so the key is kept as typed",
            Triple("en+fr", "jai", "j'ai") to "the English list holds `jai` (rank 165) and a secondary has no display forms (D3)",
            Triple("fr+en", "jai", "j'ai") to "`jai` collides with the English list (collisions_fr lists `en`: the name Jai, kept on review 2026-12-01), so with English active it is PAIRED: kept, `j'ai` on the bar (A.1)",
        )

        /** Contraction (key, display form) pairs for invariant 3. */
        private val KEY_FORMS = listOf("dont" to "don't", "im" to "i'm", "cant" to "can't", "lets" to "let's", "cest" to "c'est", "jai" to "j'ai")

        private fun all(commit: String): Map<String, String> = SETUPS.associate { label(it) to commit }
        private fun label(s: Pair<String, String?>) = if (s.second == null) s.first else "${s.first}+${s.second}"

        private lateinit var table: Map<String, Map<String, Cell>>

        @JvmStatic
        @BeforeClass
        fun setUpClass() {
            SecondaryBypassEval.setUpClass()
            val rows = LinkedHashMap<String, LinkedHashMap<String, Cell>>()
            for (setup in SETUPS) {
                val s = MultilingualTypingFixture.wired(setup.first, setup.second)
                for (input in INPUTS) rows.getOrPut(input) { LinkedHashMap() }[s.label] = cell(s, input)
            }
            table = rows
            File("build/eval").mkdirs()
            File("build/eval/word-identity-matrix.tsv").writeText(buildString {
                append("input\tsetup\tcommit\tdict\tgate\tknown\tprompt\tchip\tpair\n")
                for ((input, cells) in rows) for ((setup, c) in cells) {
                    append("$input\t$setup\t${c.commit}\t${c.dict}\t${c.gate}\t${c.known}\t${c.prompt ?: "-"}\t${c.chip}\t${c.pair ?: "-"}\n")
                }
            })
        }

        @JvmStatic
        @AfterClass
        fun tearDownClass() = SecondaryBypassEval.tearDownClass()

        /** Every column for [input] in setup [s], through the production predicates. */
        private fun cell(s: MultilingualTypingFixture.Setup, input: String): Cell {
            val p = s.predictor
            val known = SuggestionHandler.typedFormIsKnownContraction(input, s.contractions, p)
            val commit = SpaceCommitResolver.resolve(
                typed = input,
                autocorrectEnabled = true,
                inTerminal = false,
                stemUnmerged = false,
                resumed = false,
                capitalizeI = { it },
                isKnownContraction = { SuggestionHandler.typedFormIsKnownContraction(it, s.contractions, p) },
                isNonProse = { false },
                autoCorrect = { p.autoCorrect(it) },
                possessiveLanguage = SuggestionHandler.shouldAugmentPossessives(s.primary),
            ).commit
            val dict = p.isInDictionary(input)
            val offersKnow = { w: String -> SuggestionHandler.isKnownForDictionaryOffers(w, p, { false }, s.contractions) }
            val prompt = if (commit != input) null else AutocorrectContextGuard.shouldOfferAddToDictionary(
                token = input,
                inNonProseToken = false,
                isKnownWord = offersKnow,
                isDisabledWord = { w -> p.isWordDisabled(w) },
            )
            return Cell(
                commit = commit,
                dict = dict,
                gate = p.isInCombinedDictionary(input),
                known = known,
                prompt = prompt,
                chip = input.length >= 2 && !known && !offersKnow(input),
                pair = p.ngramLanguageOf(listOf(input)),
                commitKnown = SuggestionHandler.typedFormIsKnownContraction(commit, s.contractions, p),
            )
        }
    }

    private fun cell(input: String, setup: String): Cell = table.getValue(input).getValue(setup)

    @Test
    fun spaceCommitsAreTheDecidedOnes() {
        for ((input, bySetup) in EXPECTED_COMMIT) for ((setup, expected) in bySetup) {
            assertWithMessage("$setup: `$input` + space").that(cell(input, setup).commit).isEqualTo(expected)
        }
    }

    @Test
    fun elisionsAreKnownByRuleInTheirLanguageOnly() {
        for ((input, bySetup) in EXPECTED_KNOWN) for ((setup, expected) in bySetup) {
            assertWithMessage("$setup: `$input` is a known contraction/elision").that(cell(input, setup).known).isEqualTo(expected)
        }
    }

    @Test
    fun pairLanguagesAreTheDecidedOnes() {
        for ((input, bySetup) in EXPECTED_PAIR) for ((setup, expected) in bySetup) {
            assertWithMessage("$setup: pair language of `$input`").that(cell(input, setup).pair).isEqualTo(expected)
        }
    }

    /** Invariant 1: what the learning gate knows is never prompted for. */
    @Test
    fun aTokenTheGateKnowsIsNeverPrompted() {
        val bad = table.flatMap { (input, cells) ->
            cells.filter { (_, c) -> c.gate && c.prompt == true }.map { (setup, _) -> "$setup `$input`" }
        }
        assertWithMessage("known to the gate yet prompted").that(bad).isEmpty()
    }

    /** Invariant 2: a kept token is offered as unknown (prompt or chip) only when the gate agrees. */
    @Test
    fun aKeptTokenIsOfferedAsUnknownOnlyWhenTheGateAgrees() {
        val bad = table.flatMap { (input, cells) ->
            cells.filter { (_, c) -> c.commit == input && (c.prompt == true || c.chip) && c.gate }
                .map { (setup, c) -> "$setup `$input` (prompt=${c.prompt} chip=${c.chip})" }
        }
        assertWithMessage("kept, known to the gate, yet offered as unknown").that(bad).isEmpty()
    }

    /** Invariant 3: a contraction's key and display form commit the same text, or the table says why not. */
    @Test
    fun aContractionKeyAndItsDisplayFormCommitTheSameText() {
        val bad = ArrayList<String>()
        for (setup in SETUPS.map { label(it) }) for ((key, form) in KEY_FORMS) {
            val a = cell(key, setup).commit
            val b = cell(form, setup).commit
            if (a.equals(b, ignoreCase = true)) continue
            // The form is no contraction of the setup's languages: since 2026-12-01 it is left as
            // typed (TypedApostropheGuard), and the key is an unrelated word or typo there.
            if (!cell(form, setup).known && b == form) continue
            if (Triple(setup, key, form) in KEY_FORM_EXCEPTIONS) continue
            bad += "$setup: `$key` → `$a` but `$form` → `$b`"
        }
        assertWithMessage("undocumented key/form disagreements").that(bad).isEmpty()
    }

    /**
     * Invariant 5 (2026-12-01): a word typed with an apostrophe keeps it. Space commits it as
     * typed, or as a contraction/elision the setup knows (a typo of one: `dom't`, `l'ecole`), or
     * with English as the primary as its own possessive with the base corrected and the suffix
     * kept (`embeer's` → `ember's`). Before, a
     * contraction of a language that was not active became a neighbour of its apostrophe-free
     * spelling: fr `i'm` → `ibm`, `can't` → `tant`; en `c'est` → `best`, `j'ai` → `jai`.
     */
    @Test
    fun aTypedApostropheWordKeepsItsApostrophe() {
        fun tail(w: String) = w.substring(w.indexOfLast { it == '\'' || it == '’' })
        val bad = ArrayList<String>()
        for ((input, cells) in table) {
            if ('\'' !in input && '’' !in input) continue
            for ((setup, c) in cells) {
                if (c.commit == input) continue
                val hasApostrophe = '\'' in c.commit || '’' in c.commit
                val possessive = hasApostrophe && setup.substringBefore('+') == "en" &&
                    tail(input).lowercase().let { it.length == 1 || it.drop(1) == "s" } &&
                    tail(input).equals(tail(c.commit), ignoreCase = true)
                if (hasApostrophe && (c.commitKnown || possessive)) continue
                bad += "$setup: `$input` → `${c.commit}`"
            }
        }
        assertWithMessage("a typed apostrophe word rewritten into another word, or stripped").that(bad).isEmpty()
    }

    /** Invariant 4: the primary/secondary order ranks; it never decides whether an elision is a word. */
    @Test
    fun swappingPrimaryAndSecondaryNeverChangesWhetherAnElisionIsAWord() {
        val bad = INPUTS.filter { ElisionRule.split(it, "fr") != null || '\'' in it || '’' in it }
            .filter { cell(it, "en+fr").known != cell(it, "fr+en").known }
            .map { "`$it`: en+fr known=${cell(it, "en+fr").known}, fr+en known=${cell(it, "fr+en").known}" }
        assertWithMessage("elision status depends on the language order").that(bad).isEmpty()
    }
}
