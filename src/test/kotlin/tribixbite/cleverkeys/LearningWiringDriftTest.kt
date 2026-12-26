package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * Drift guards for the 2026-08-06 context-LM/learning/privacy review fixes
 * whose WIRING lives in Android-heavy classes that pure-JVM tests cannot
 * instantiate (`WordPredictor`, `SuggestionHandler`, `CleverKeysService`, …).
 * The BEHAVIOR of each fix is covered by real-store tests
 * ([ContextLearningBoundaryTest], [SelectionHistoryTest],
 * [tribixbite.cleverkeys.contextaware.LearnedStoreForgetRaceTest]); these scans
 * pin the production call sites so a refactor can't silently disconnect them.
 *
 * Same source-scan convention as [TestRunnerListDriftTest] / BackspaceUndoTest
 * (project root as CWD).
 */
class LearningWiringDriftTest {

    // ---------------------------------------------------------------- H1

    @Test
    fun `H1 - session boundaries clear the learn window`() {
        // A NEW field start clears the window (SuggestionHandler.onInputFieldStarted, since Pixel
        // r22 R3: onFinishInputView's flush also ran for a hide and re-show of the same field);
        // shutdown still clears it.
        val coordinator = readSource("PredictionCoordinator.kt")
        assertThat(coordinator).contains("wordPredictor?.clearContext()")
        val fieldStart = readSource("SuggestionHandler.kt").substringAfter("fun onInputFieldStarted(").substringBefore("\n    }\n")
        assertThat(fieldStart).contains("predictor?.clearContext()")

        val service = readSource("CleverKeysService.kt")
        assertThat(service).contains("_predictionCoordinator?.flushLearnedData()")

        // (Until ARC-079 this also checked DictionaryManager's per-language predictors. There
        // is only one predictor in the process now, and the line above is its window clear.)

        // Entering a password field drops the window immediately.
        val handler = readSource("SuggestionHandler.kt")
        assertThat(handler).contains("getWordPredictor()?.clearContext()")
    }

    // ---------------------------------------------------------------- H2

    @Test
    fun `H2 - next-word call-site 2 only runs on manual selection`() {
        // The swipe AUTO-INSERT routes through onSuggestionSelected with
        // isManualSelection=false; an ungated maybeShowNextWordPredictions there
        // replaced the swipe-alternates bar and broke swipe correction. The
        // auto-insert path composes candidates via appendNextWordToSwipeAlternates.
        val handler = readSource("SuggestionHandler.kt")
        assertThat(handler).contains(
            "if (isManualSelection) {\n                maybeShowNextWordPredictions(editorInfo)"
        )
    }

    // ---------------------------------------------------------------- H3 + M2

    @Test
    fun `H3 - adaptation multiplier reads are gated`() {
        val predictor = readSource("WordPredictor.kt")
        // The gate helper exists; since G3 (2026-11-29) it is the completions read gate, which
        // fails closed on a null config.
        assertThat(predictor).contains("private fun canUseAdaptation(): Boolean = canReadLearnedForCompletions()")
        // Every getAdaptationMultiplier READ site is inside a canUseAdaptation()
        // guard (the helper's own definition is the single ungated reference).
        val readSites = Regex("""adaptationManager\?\.getAdaptationMultiplier""").findAll(predictor).count()
        val guards = Regex("""canUseAdaptation\(\)""").findAll(predictor).count()
        // resolveScoreBreakdown only: since D2 (2026-11-29) selection history no longer admits a
        // word in isInDictionary nor makes a typed word "known" in autoCorrect.
        assertThat(readSites).isEqualTo(1)
        assertThat(guards).isAtLeast(1)
        // Belt-and-braces: the store's own enabled flag is synced from config.
        assertThat(predictor).contains("syncAdaptationEnabled()")
    }

    @Test
    fun `M2 - learning gate reads fail CLOSED on null config`() {
        val predictor = readSource("WordPredictor.kt")
        // No learning-gate pref may default to true when config is absent.
        for (pref in listOf(
            "on_device_learning_enabled",
            "context_aware_predictions_enabled",
            "personalized_learning_enabled",
            "next_word_use_learned",
            "completions_use_learned",
            "next_word_use_learned_incognito",
            "completions_use_learned_incognito",
        )) {
            assertThat(predictor).doesNotContain("$pref ?: true")
        }
    }

    /**
     * G3 (2026-11-29): the predictor's read gate needs the live field's incognito and password
     * facts, so both field setters push them; a password field with a stale "ordinary field"
     * would read learned data.
     */
    @Test
    fun `G3 - both field setters push the learned-read field facts to the predictor`() {
        val handler = readSource("SuggestionHandler.kt")
        val incognito = handler.substringAfter("fun setFieldPersonalizedLearningAllowed(").substringBefore("\n    }")
        val password = handler.substringAfter("fun setPasswordMode(enabled: Boolean) {").substringBefore("\n    }")
        assertThat(incognito).contains("pushLearnedReadField()")
        assertThat(password).contains("pushLearnedReadField()")
        assertThat(handler).contains("passwordField = isPasswordMode,")
    }

    @Test
    fun `M2 - the live predictor is constructed with the real Config`() {
        // M2's original subject was DictionaryManager's two predictor construction sites,
        // which threaded `Config.globalConfigOrNull()` in because a predictor without a config
        // fails its learning/read gates CLOSED. ARC-079 deleted both sites along with the
        // cache; the invariant now applies to the single predictor that remains, which gets
        // the coordinator's own live Config directly (no global fallback needed).
        val coordinator = readSource("PredictionCoordinator.kt")
        val init = coordinator.substringAfter("private fun initializeWordPredictor()")
            .substringBefore("fun setConfig(")
        assertThat(init).contains("wordPredictor = WordPredictor().apply {")
        assertThat(init).contains("setConfig(config)")
        // A config swap must reach it too, or the gates go stale after a settings change.
        assertThat(coordinator).contains("wordPredictor?.setConfig(config)")
    }

    // ------------------------------------------- ARC-021 (audit 2026-08-28)

    // ARC-021's two tests pinned the predictor-EVICTION flush inside
    // `DictionaryManager.setLanguage` and the three release paths that cache had
    // (eviction / flushLearnedData / cleanup). ARC-079 deleted the cache, so all three
    // release paths and the invariant they protected are gone with it — there is nothing
    // left in DictionaryManager that can strand unsaved learning, because it holds no
    // predictor. The surviving release path is the coordinator's, and its "persist before
    // release" ordering is pinned by
    // `the coordinator flushes its own predictor and delegates learning to no one` below
    // plus the behavioural `PredictionCoordinatorLifecycleTest`.

    // ------------------------------------------- ARC-079 (audit 2026-08-29)

    @Test
    fun `DictionaryManager owns no predictor - the coordinator's is the only one`() {
        // ARC-079: `DictionaryManager` used to keep a per-language `WordPredictor` cache that
        // RE-loaded the very dictionary `PredictionCoordinator` had already loaded — ~5-10 MB
        // of duplicate residency per configured language, for a cache with zero prediction
        // consumers (its only readers were isLoading/flushLearnedData/cleanup and a
        // zero-caller preloadLanguages). It is deleted; this pins the residency guarantee,
        // because nothing about the class NAME stops someone re-adding a predictor to it.
        val dictManager = readSource("DictionaryManager.kt")

        // Word-boundary anchored: a bare `contains("WordPredictor(")` also matches the
        // *method* name `getWordPredictor(` that this file's own KDoc cites, which would make
        // the pin fire on prose. `\b` requires a non-word char before the type name, so it
        // matches construction (`= WordPredictor()`) and not `getWordPredictor(`.
        assertWithMessage(
            "DictionaryManager must not CONSTRUCT a WordPredictor — the process holds exactly " +
                "one, built by PredictionCoordinator.initializeWordPredictor."
        ).that(dictManager).doesNotContainMatch("""\bWordPredictor\(""")

        for (token in listOf("WordPredictor>", "WordPredictor?")) {
            assertWithMessage(
                "DictionaryManager must not hold a WordPredictor-typed field. Found: $token"
            ).that(dictManager).doesNotContain(token)
        }
        // The cache's own API surface must be gone with it, not left as an empty shell.
        // `fun `-anchored for the same prose-safety reason as the regex above: the class
        // KDoc names these members to explain why they were deleted, so only a DECLARATION
        // may fail the pin. Predictor-driving calls (loadDictionaryAsync,
        // startObservingDictionaryChanges, persistLearnedData) need no separate check —
        // with no construction site and no predictor-typed field there is no receiver to
        // call them on.
        assertThat(dictManager).doesNotContain("fun preloadLanguages(")
        assertThat(dictManager).doesNotContain("fun isLoading(")
        assertThat(dictManager).doesNotContain("fun flushLearnedData(")
        assertThat(dictManager).doesNotContain("fun cleanup(")
    }

    @Test
    fun `the coordinator flushes its own predictor and delegates learning to no one`() {
        // The flip side of the pin above: with the manager's cache gone, every learned-data
        // path has to terminate on the coordinator's predictor. A leftover
        // `dictionaryManager?.flushLearnedData()` / `?.cleanup()` would not compile, but a
        // future re-introduction would — and would silently re-open ARC-079.
        val coordinator = readSource("PredictionCoordinator.kt")

        assertThat(coordinator).doesNotContain("dictionaryManager?.flushLearnedData()")
        assertThat(coordinator).doesNotContain("dictionaryManager?.cleanup()")

        // Teardown ordering: persist BEFORE the reference is dropped, or the flush runs
        // against an instance nothing can reach (same invariant the deleted eviction loop had).
        val shutdown = coordinator.substringAfter("fun shutdown()").substringBefore("fun getDebugState()")
        val flushIdx = shutdown.indexOf("flushLearnedData()")
        val releaseIdx = shutdown.indexOf("wordPredictor = null")
        assertThat(flushIdx).isGreaterThan(-1)
        assertThat(releaseIdx).isGreaterThan(-1)
        assertThat(flushIdx).isLessThan(releaseIdx)
        assertThat(shutdown).contains("wordPredictor?.shutdown()")
    }

    // ---------------------------------------------------------------- M5

    @Test
    fun `M5 - onStartInputView derives the incognito flag from imeOptions`() {
        val service = readSource("CleverKeysService.kt")
        assertThat(service).contains(
            "LearningGate.fieldAllowsPersonalizedLearning(info.imeOptions)"
        )

        val handler = readSource("SuggestionHandler.kt")
        // The flag rides into the learn funnel …
        assertThat(handler).contains("addWordToContext(word, fieldAllowsLearning)")
        // … gates adaptation recording …
        assertThat(handler).containsMatch(
            """LearningGate\.canLearnAdaptation\(config\.on_device_learning_enabled\)\s*&&\s*fieldAllowsLearning"""
        )
        // … and the single next-word tier decision (2026-09-26: `nextWordTiers` is the only
        // place SuggestionHandler builds a next-word gate, so wiring the flag there covers the
        // post-tap chain, the swipe append and the cursor park at once). The flag closes the
        // LEARNED tier only — NextWordPredictorTest / NextWordStaticTierTest pin the behaviour.
        val tiersFn = handler.substringAfter("private fun nextWordTiers(")
            .substringBefore("\n    /**")
        assertThat(tiersFn).contains("fieldAllowsPersonalizedLearning = fieldAllowsPersonalizedLearning")
        assertThat(Regex("""NextWordPredictor\.decideTiers\(""").findAll(handler).count()).isEqualTo(1)
    }

    @Test
    fun `M5 - the add-to-dictionary prompt's known-word check honours the incognito flag`() {
        // WordPredictor.isInDictionary(word) also admits a word through LEARNED selection
        // history; in an IME_FLAG_NO_PERSONALIZED_LEARNING field that read must not decide
        // whether the "Add to dictionary?" prompt appears (2026-09-26 cleanup follow-up).
        val handler = readSource("SuggestionHandler.kt")
        // Since audit A.5 (2026-11-30) the prompt and the exact-add chip share
        // SuggestionHandler.isKnownForDictionaryOffers: the prompt hands it the field flag, and the
        // helper passes it to isInDictionary.
        val promptCheck = handler.substringAfter("AutocorrectContextGuard.shouldOfferAddToDictionary(")
            .substringBefore("isDisabledWord =")
        assertThat(promptCheck).contains("isKnownForDictionaryOffers(")
        assertThat(promptCheck).contains("contractionManager, fieldAllowsPersonalizedLearning,")
        val offers = handler.substringAfter("internal fun isKnownForDictionaryOffers(").substringBefore("\n        }\n")
        assertThat(offers).contains("predictor.isInDictionary(word, fieldAllowsPersonalizedLearning)")
    }

    @Test
    fun `learning prefs reach the next-word tier decision but no longer guard the static tier`() {
        // Maintainer decision 2026-09-26: the master gate and the context-aware pref decide the
        // LEARNED tier only. They must still be wired into the one tier decision (dropping
        // either would open the learned stores) …
        val handler = readSource("SuggestionHandler.kt")
        val tiersFn = handler.substringAfter("private fun nextWordTiers(")
            .substringBefore("\n    /**")
        // G3 (2026-11-29): the learned tier follows its own read switches, not the learn switches.
        assertThat(tiersFn).contains("nextWordUseLearned = config.next_word_use_learned")
        assertThat(tiersFn).contains("nextWordUseLearnedInIncognito = config.next_word_use_learned_incognito")
        assertThat(tiersFn).doesNotContain("on_device_learning_enabled")
        assertThat(tiersFn).contains("featureEnabled = config.next_word_prediction_enabled")

        // … and the tier decision itself routes the learned tier through LearningGate's
        // single helper rather than re-deriving it.
        val predictor = readSource("NextWordPredictor.kt")
        val decide = predictor.substringAfter("fun decideTiers(").substringBefore("\n    }")
        assertThat(decide).contains("LearningGate.canUseLearnedNextWord(")
        assertThat(decide).doesNotContain("nextWordUseLearned &&")

        // The cursor-park editor read is guarded by the STATIC-tier prerequisites (feature,
        // word prediction, password/prompt/Termux) — not by the learning prefs, which would
        // make the shipped tier dead on park with learning off.
        val parkRead = handler.substringAfter("private fun readEditorParkContext")
            .substringBefore("getTextBeforeCursor")
        assertThat(parkRead).contains("nextWordTiers(editorInfo, hasContext = true).showStatic")
        assertThat(parkRead).doesNotContain("config.on_device_learning_enabled")
    }

    // ---------------------------------------------------------------- M6

    @Test
    fun `M6 - queued next-word posts carry a bar-generation guard`() {
        val handler = readSource("SuggestionHandler.kt")
        assertThat(handler).contains("val generationAtSubmit")
        val guarded = Regex("""contentGeneration\(\) != generationAtSubmit\) return@post""")
            .findAll(handler).count()
        assertThat(guarded).isEqualTo(2) // maybeShowNextWordPredictions + swipe append

        val bar = readSource("SuggestionBar.kt")
        assertThat(bar).contains("contentGeneration++")
    }

    // ---------------------------------------------------------------- M7

    @Test
    fun `M7 - UserAdaptationManager delegates to the pure SelectionHistory core`() {
        val manager = readSource("UserAdaptationManager.kt")
        assertThat(manager).contains("SelectionHistory(")
        // Pruned words' preference keys are deleted on save.
        assertThat(manager).contains("snapshot.removals")
        assertThat(manager).contains("remove(KEY_WORD_SELECTIONS + word)")
    }

    // ------------------------------------------ TODO-553 (resolved 2026-08-06)

    @Test
    fun `swipe auto-insert tracks the COMMITTED word, not the raw prediction`() {
        val handler = readSource("SuggestionHandler.kt")
        // Replacement tracking uses onSuggestionSelected's RETURN (post final
        // autocorrect + I-word handling) so REPLACE deletion counts match the
        // editor even when the correction changed the word's length.
        // Since 2026-10-25 the exact committed text rides along (a replacing tap deletes exactly it).
        assertThat(handler).containsMatch("""setLastAutoInsertedWord\(\s*committedWord\s*,\s*lastSelectionCommitText\s*\)""")
        assertThat(handler).doesNotContain("committedWord ?:")
        val rejectionIdx = handler.indexOf("if (committedWord == null)")
        assertThat(rejectionIdx).isGreaterThan(-1)
        assertThat(handler.indexOf("setLastAutoInsertedWord(committedWord, lastSelectionCommitText)"))
            .isGreaterThan(rejectionIdx)
        assertThat(handler.indexOf("mlDataCollector.collectAndStoreSwipeData("))
            .isGreaterThan(rejectionIdx)
        // And the learn funnel records the FINAL word: the final-autocorrect
        // rewrite (processedWord = correctedWord) happens BEFORE the single
        // updateContext(processedWord) learn call in onSuggestionSelected (it also passes the
        // editor since 2026-11-26, so the learn can check where the word landed).
        val rewriteIdx = handler.indexOf("processedWord = correctedWord")
        val learnIdx = handler.indexOf("updateContext(processedWord")
        assertThat(rewriteIdx).isGreaterThan(-1)
        assertThat(learnIdx).isGreaterThan(rewriteIdx)
        assertThat(handler.indexOf("updateContext(processedWord", learnIdx + 1)).isEqualTo(-1)
    }

    // -------------------------------------------- L5 (resolved 2026-08-06)

    @Test
    fun `L5 - cursor park predicts from the editor text before the cursor`() {
        // InputCoordinator threads the live InputConnection into the delegate.
        val ic = readSource("InputCoordinator.kt")
        assertThat(ic).contains("handleCursorParkPrediction(editorInfo, ic)")

        val handler = readSource("SuggestionHandler.kt")
        // The park path tokenizes real editor text via the pure helper …
        assertThat(handler).contains("NextWordPredictor.contextFromEditorText")
        // … and the editor read stays behind the cheap next-word prerequisites (the
        // static-tier guards, 2026-09-26) so fields that can never surface a candidate —
        // feature off, password, Termux — are never even read.
        assertThat(handler).containsMatch(
            """(?s)fun readEditorParkContext\(ic: InputConnection\?, editorInfo: EditorInfo\?\).{0,1200}nextWordTiers\(editorInfo, hasContext = true\)\.showStatic.{0,300}getTextBeforeCursor"""
        )
        assertThat(handler).contains("readEditorParkContext(ic, editorInfo)")
    }

    // ------------------------------------------- ARC-020 (2026-08-28)

    @Test
    fun `next-word stores are read only through the tier-gated candidatesFor path`() {
        // Maintainer decision 2026-09-26: the shipped seed carries no LearningGate check (it is
        // not learned data) and now runs with learning OFF; the learned reads — n-gram
        // continuations, personalization boost, learned-vocabulary allow-list — run only when
        // the tier gate says `useLearned`. Both properties live in ONE function,
        // NextWordPredictor.candidatesFor; SuggestionHandler must not read any of these
        // directly, or a call site could bypass the tier split.
        val handler = readSource("SuggestionHandler.kt")
        for (read in listOf(
            "predictor.getStaticNextWordSeed(",
            "predictor.getNextWordCandidates(",
            "predictor.getPersonalizationBoostFor(",
        )) {
            assertWithMessage("SuggestionHandler reads $read directly")
                .that(handler).doesNotContain(read)
        }

        // The append path returns from its worker task, having cancelled the previous word's one.
        for ((fn, stop) in listOf(
            "appendNextWordToSwipeAlternates" to "if (!tiers.showStatic || predictor == null) return@cancelAndSubmit",
            "maybeShowNextWordPredictions" to "if (!tiers.showStatic) return\n",
        )) {
            assertWithMessage("$fn exists").that(handler).contains("private fun $fn(")
            val body = handler.substringAfter("private fun $fn(")
                .substringBefore("NextWordPredictor.candidatesFor(")
            assertWithMessage("$fn must decide the tiers before generating")
                .that(body).contains("nextWordTiers(")
            assertWithMessage("$fn must stop when even the static tier is closed")
                .that(body).contains(stop)
        }

        val predictorSrc = readSource("NextWordPredictor.kt")
        val gated = predictorSrc.substringAfter("fun candidatesFor(").substringBefore("\n    }")
        assertThat(gated).contains("if (!gate.showStatic")
        assertThat(gated).containsMatch(
            """(?s)if \(useLearned\) \{\s*predictor\.getNextWordCandidates\("""
        )
        assertThat(gated).containsMatch(
            """(?s)if \(useLearned\) \{\s*\{ w -> predictor\.getPersonalizationBoostFor\(w\) \}"""
        )
        // D2 (2026-11-29): learned use admits no next-word candidate; the dictionary does.
        assertThat(gated).doesNotContain("isInUserVocabulary")

        // WordPredictor's accessor exists and does NOT re-derive a gate.
        val predictor = readSource("WordPredictor.kt")
        assertThat(predictor).contains("fun getStaticNextWordSeed(")
        val accessor = predictor.substringAfter("fun getStaticNextWordSeed(")
            .substringBefore("\n    }")
        assertThat(accessor).doesNotContain("LearningGate")
        assertThat(accessor).contains("bigramModel?.getPredictions(")
    }

    @Test
    fun `the shipped bigram assets are actually loaded (ARC-010)`() {
        // These six assets shipped in 2025-11 and were read by nothing until
        // ARC-010, because the only loader referencing them had zero callers.
        // Pin both trigger points so they cannot go dead again.
        val predictor = readSource("WordPredictor.kt")
        val loads = Regex("""loadStaticContinuationsAsync\(""").findAll(predictor).count()
        assertThat(loads).isEqualTo(2) // setContext + setLanguage

        val model = readSource("BigramModel.kt")
        assertThat(model).contains("""fun assetNameFor(language: String): String = "bigrams/${'$'}{language}_bigrams.json"""")
        // The asset must NOT reach the scoring tables: its values are curated
        // rank scores, and interpolating them in getContextualProbability would
        // pin getContextMultiplier at its 10x clamp for every listed pair.
        val loader = model.substringAfter("fun loadStaticContinuations(")
            .substringBefore("fun loadStaticContinuationsAsync")
        assertThat(loader).doesNotContain("languageUnigramProbs")
        assertThat(loader).contains("seedIndexes[language] = index")
    }

    // ------------------------------- autocorrect-undo learning rollback (2026-08-06)

    @Test
    fun `autocorrect undo rolls the rejected word back out of the learn funnel`() {
        // Behavior of the store-side inverse is covered by
        // [tribixbite.cleverkeys.contextaware.NgramRollbackTest]; this pins the
        // production wiring: undo → WordPredictor.rollbackCommittedWord →
        // ContextModel.rollbackCommit, with the field's incognito flag riding
        // along so a gate-suppressed learn is never decremented.
        val handler = readSource("SuggestionHandler.kt")
        // Every undo path funnels through the one helper (2026-09-26), which forwards the
        // incognito flag and also pops the rejected word off the context tracker.
        assertThat(handler).contains("rollbackRejectedWord(correctedWord)")
        assertThat(handler).contains(
            "rollbackCommittedWord(word, fieldAllowsLearning)"
        )

        val predictor = readSource("WordPredictor.kt")
        assertThat(predictor).contains("fun rollbackCommittedWord")
        assertThat(predictor).contains("contextModel?.rollbackCommit")
    }

    // ---------------------------------------------------------------- L1

    @Test
    fun `L1 - provenance popup dismissed on clear and temporary message`() {
        val bar = readSource("SuggestionBar.kt")
        // clearSuggestions dismisses BEFORE its early-return guards.
        assertThat(bar).containsMatch(
            """(?s)fun clearSuggestions\(\) \{.{0,400}dismissProvenancePopup\(\).{0,600}isShowingTemporaryMessage"""
        )
        // Both message entry points (plain and the 2026-09-26 undoable confirmation) render
        // through the one private showMessage, which dismisses the sheet.
        assertThat(bar).containsMatch(
            """(?s)fun showTemporaryMessage\(.{0,200}showMessage\("""
        )
        assertThat(bar).containsMatch(
            """(?s)fun showUndoableMessage\(.{0,200}showMessage\("""
        )
        assertThat(bar).containsMatch(
            """(?s)private fun showMessage\(.{0,700}dismissProvenancePopup\(\)"""
        )
    }

    /** Read a source file from the main source tree */
    // ------------------------------------------------- blind and terminal fields (2026-11-28)

    /**
     * Maintainer decision (final pre-tag audit): terminals and blind remote fields learn nothing.
     * Behaviour is pinned by `LearningFunnelBookkeepingTest` (space, Enter, a tap, leaving the
     * field); this pins that EVERY write site takes the combined gate and every read site keeps
     * the incognito bit alone, so prediction in those fields is unchanged.
     */
    @Test
    fun `every learn write takes the field gate that excludes terminals and blind fields`() {
        val handler = readSource("SuggestionHandler.kt")
        assertThat(handler).contains("LearningGate.fieldAllowsLearning(")
        val fieldStart = handler.substringAfter("fun onInputFieldStarted(").substringBefore("\n    /**")
        assertWithMessage("the editor kind is read at field start, the way incognito is")
            .that(fieldStart).contains("fieldEditorKind = info?.let")
        assertThat(fieldStart).contains("TerminalUtils.editorKind(it, config.custom_terminal_packages)")
        for (write in listOf(
            "addWordToContext(word, fieldAllowsLearning)",
            "rollbackCommittedWord(word, fieldAllowsLearning)",
            "rollbackLearningCommit(placed.commit, fieldAllowsLearning)",
            "canReplaceLearningCommit(receipt.learning, fieldAllowsLearning)",
            "replaceLearningCommit(it, newWord, fieldAllowsLearning)",
        )) assertWithMessage("write site uses the combined gate").that(handler).contains(write)
        val corrections = handler.substringAfter("private fun swipeCorrectionsAllowed(").substringBefore("\n    /**")
        assertWithMessage("swipe corrections").that(corrections).contains("fieldAllowsLearning")
        val mlCapture = handler.substringAfter("var storedTraceId: String? = null").substringBefore("collectAndStoreSwipeData(")
        assertWithMessage("swipe-ML capture on the auto-insert").that(mlCapture).contains("fieldAllowsLearning")
        assertWithMessage("SuggestionBridge's swipe-ML capture asks the combined gate")
            .that(handler).contains("fun allowsPersonalizedLearning(): Boolean = fieldAllowsLearning")
        // Reads keep the incognito bit alone: prediction in a terminal is not changed.
        assertThat(handler).contains("fieldAllowsPersonalizedLearning = fieldAllowsPersonalizedLearning // M5")
        assertThat(handler).contains("isInDictionary(word, fieldAllowsPersonalizedLearning)")
    }

    /**
     * Final pre-tag audit (2026-11-28, low): release logs carried user words — every bar message
     * (`Added "<word>" to dictionary`) and the emoji search status. Both are verbose-only now.
     */
    @Test
    fun `the suggestion bar logs its messages only in verbose builds`() {
        val bar = readSource("SuggestionBar.kt")
        for (marker in listOf("\"showTemporaryMessage: ", "\"showEmojiSearchStatus: ")) {
            val line = bar.lineSequence().first { marker in it }
            assertWithMessage(line).that(line).contains("BuildConfig.ENABLE_VERBOSE_LOGGING")
        }
    }

    /**
     * Learning-toggle audit G5 (2026-11-29): two more release-log lines. The primary-dictionary
     * load logged a five-key sample of a map that also holds custom and user-dictionary words, so
     * a personal word could land in logcat; Settings logged every saved value (custom terminal
     * package names among them). The load logs counts only; a saved or failed value is
     * verbose-only, the key alone is logged otherwise.
     */
    @Test
    fun `the dictionary load and settings saves log no words or values in release builds`() {
        val predictor = readSource("WordPredictor.kt")
        assertWithMessage("no dictionary key sample in the load log")
            .that(predictor).doesNotContain("dictionary.get().keys.take(")
        val persistence = readSource("ui/settings/SettingsPersistence.kt")
        // A value log is gated on its own line or by the `if` on the line above it.
        val lines = persistence.lines()
        val valueLogs = lines.indices.filter { "Log." in lines[it] && "\$value" in lines[it] }
        assertWithMessage("Settings logs a saved value somewhere").that(valueLogs).isNotEmpty()
        for (i in valueLogs) {
            val gate = lines[i] + lines.getOrElse(i - 1) { "" }
            assertWithMessage(lines[i]).that(gate).contains("BuildConfig.ENABLE_VERBOSE_LOGGING")
        }
    }

    /**
     * Pixel r33 (2026-11-29) saw `Added “zorpf” to dictionary` and the added word in logcat. Those
     * lines are verbose-only (`BuildConfig.ENABLE_VERBOSE_LOGGING`, which the test phones' builds
     * enable through `LOCAL_BUILD=true`); a release build without it logs neither. This pins that
     * for the typing, bar and dictionary paths: a log line that interpolates a word, the editor's
     * text or a bar message is gated on its own line or within the two lines above it (an
     * `if (BuildConfig.ENABLE_VERBOSE_LOGGING) {` block), or goes through `vlog`. Lengths and
     * sizes (`${text.length}`) are not words.
     */
    @Test
    fun `typing bar and dictionary logs carry no words in release builds`() {
        val wordValue = Regex("""\$\{?(word|text|message|original\w*|tapped\w*|stored|corrected\w*|typed\w*|prefix|suggestion\w*|debug\w+|completed\w*|lower\w*)\b(?!\.(length|size))""", RegexOption.IGNORE_CASE)
        val files = listOf(
            "SuggestionHandler.kt", "SuggestionBar.kt", "DictionaryManager.kt", "WordPredictor.kt",
            "PredictionContextTracker.kt", "InputCoordinator.kt", "KeyEventHandler.kt",
        )
        val ungated = files.flatMap { name ->
            val lines = readSource(name).lines()
            lines.indices.filter { i ->
                Regex("""\bLog\.[diwev]\(""").containsMatchIn(lines[i]) && wordValue.containsMatchIn(lines[i]) &&
                    (maxOf(0, i - 2)..i).none { "BuildConfig.ENABLE_VERBOSE_LOGGING" in lines[it] }
            }.map { "$name:${it + 1}: ${lines[it].trim()}" }
        }
        assertWithMessage("release-level logs that print a word or the editor's text").that(ungated).isEmpty()
        // The two lines the Pixel round saw stay verbose-only.
        assertThat(readSource("SuggestionBar.kt"))
            .contains("if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, \"showTemporaryMessage: '\$message'")
        assertThat(readSource("DictionaryManager.kt"))
            .contains("if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, \"Added '\$word' to custom words")
    }

    private fun readSource(filename: String): String {
        val projectDir = System.getProperty("user.dir") ?: "."
        val file = File(projectDir, "src/main/kotlin/tribixbite/cleverkeys/$filename")
        assertThat(file.exists()).isTrue()
        return file.readText()
    }

    /**
     * Saga r20 F5/F6 (2026-11-26): the service routes (a) every unowned selection update through
     * the edit-time learn check BEFORE the cursor bookkeeping, and (b) a disabled-words
     * preference change to the predictor's disabled sets at once.
     */
    @Test
    fun `the service checks edits for learned words and reloads disabled words on change`() {
        val service = readSource("CleverKeysService.kt")
        val selection = service.substringAfter("override fun onUpdateSelection(").substringBefore("override fun onFinishInputView")
        val check = selection.indexOf("_suggestionHandler.onUnownedSelectionUpdate(")
        assertThat(check).isGreaterThan(-1)
        assertThat(selection.indexOf("onCursorMoved(")).isGreaterThan(check)
        // A deleted selection collapses to its start; the shared rule counts it (rc.4, 2026-12-26).
        assertThat(selection).contains("InputCoordinator.leavesCaretToSync(oldSelStart, oldSelEnd, newSelStart, newSelEnd)")
        // onStartInput tells the handler that another editor was bound (Fable review 2026-11-27).
        val input = service.substringAfter("override fun onStartInput(").substringBefore("override fun ")
        assertThat(input).contains("_suggestionHandler.onInputStarted(restarting)")
        // Only onStartInputView tells a new field from a restart (Fable review 2026-11-26).
        val start = service.substringAfter("override fun onStartInputView(").substringBefore("override fun ")
        assertThat(start).contains("_suggestionHandler.onInputFieldStarted(info, restarting, currentInputConnection)")
        val listener = service.substringAfter("_preferenceUIUpdateHandler?.handlePreferenceChange(key)").substringBefore("override fun ")
        assertThat(listener).contains("languageFromDisabledWordsKey(key)")
        assertThat(listener).contains("reloadDisabledWords()")
    }


    /**
     * Coordinator item 7 (2026-11-26): the keyboard installs the language-availability check
     * before its first Config (only a process in which Settings had started had it).
     */
    @Test
    fun `the keyboard installs the language availability check before its first Config`() {
        val service = readSource("CleverKeysService.kt")
        val onCreate = service.substringAfter("override fun onCreate()").substringBefore("\n    override fun ")
        val ensure = onCreate.indexOf("Config.ensureLanguageAvailability(this)")
        assertThat(ensure).isGreaterThan(-1)
        assertThat(onCreate.indexOf("initGlobalConfig(")).isGreaterThan(ensure)
    }

    /** Item 8: a pack import or removal reaches the running keyboard at once. */
    @Test
    fun `a language pack operation makes the keyboard re-resolve its languages`() {
        val service = readSource("CleverKeysService.kt")
        val onCreate = service.substringAfter("override fun onCreate()").substringBefore("\n    override fun ")
        assertThat(onCreate).contains("IntentFilter(ACTION_LANGUAGE_PACKS_CHANGED)")
        val received = service.substringAfter("private fun onLanguagePacksChanged()").substringBefore("\n    }\n")
        assertThat(received).contains("_configManager.refresh(resources)")
        assertThat(received).contains("reloadWordPredictorSecondaryDictionary(")
        // Audit B5: the primary's own pack changing reloads the primary too.
        assertThat(received).contains("reloadWordPredictorDictionary(primary)")
        assertThat(service.substringAfter("override fun onDestroy()").substringBefore("\n    override fun "))
            .contains("_languagePacksReceiver")

        val handlers = readSource("ui/settings/io/SettingsLanguagePackHandlers.kt")
        val import = handlers.substringAfter("fun SettingsActivity.performLanguagePackImport(").substringBefore("\n}\n")
        assertThat(import).contains("CleverKeysService.notifyLanguagePacksChanged(appContext)")
        val delete = handlers.substringAfter("fun SettingsActivity.deleteLanguagePack(").substringBefore("\n}\n")
        assertThat(delete).contains("CleverKeysService.notifyLanguagePacksChanged(appContext)")
    }

}
