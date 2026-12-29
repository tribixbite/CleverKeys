package tribixbite.cleverkeys

/**
 * MASTER PRIVACY GATE for all on-device learning (audit follow-up 2026-08-06,
 * Task A). Single source of truth for the question "may this typing-derived
 * signal be recorded/persisted right now?".
 *
 * The `on_device_learning_enabled` preference (opt-IN on fresh installs since
 * v2.0 — default OFF; upgrading installs are seeded an explicit `true` by the
 * v4 migration so an update never silently changes behavior, see
 * [LearningMigration]) short-circuits EVERY learn path at the write layer:
 *
 * | Path | Store | Gated via |
 * |---|---|---|
 * | Context LM (bigrams + trigrams) | `BigramStore`/`TrigramStore` | [learnCommittedWord] → [canLearnContext] |
 * | Personalization vocabulary | `UserVocabulary` | [learnCommittedWord] → [canLearnPersonalization] (plus `PersonalizationEngine.setEnabled` sync in `WordPredictor.setConfig`) |
 * | Selection adaptation | `UserAdaptationManager` prefs | [canLearnAdaptation] (call site: `SuggestionHandler.onSuggestionSelected`) |
 * | Swipe-ML traces | `SwipeMLDataStore` | [canCollectSwipeMl] (call site: `PrivacyManager.canCollectSwipeData`, checked by `MLDataCollector` before storing) |
 * | Swipe corrections (the "Prefer “Y” when swiping?" offer + ML-row relabel) | `SwipeCorrectionStore` | [canLearnSwipeCorrections] + incognito + password (call site: `SuggestionHandler.swipeCorrectionsAllowed`) |
 *
 * Per FIELD, every write path above also needs [fieldAllowsLearning]: the incognito bit, an
 * ordinary editor (terminals and blind remote fields learn nothing, 2026-11-28) and an input
 * type whose content is language (URI and e-mail address fields learn nothing, 2026-11-29:
 * [inputTypeAllowsLearning]).
 *
 * READ paths that surface previously learned data have their OWN switches since 2026-11-29
 * (learning-toggle audit G3, maintainer decision): the master and the per-model learn switches
 * gate WRITES only, so a user who learned, then turned learning off, can keep using what was
 * learned. Every read goes through [canReadLearned]:
 *
 * | Read path | Source | Switch (+ private-field switch) |
 * |---|---|---|
 * | Completions: dynamic context boost, personalization boost, selection-history multiplier (prefix scoring, autocorrect's typed-word check, the add-prompt check), swipe rescoring evidence, the provenance sheet | `ContextModel`, `PersonalizationEngine`, `UserAdaptationManager` | `completions_use_learned` (+ `completions_use_learned_incognito`), in `WordPredictor` |
 * | Next-word LEARNED tier (n-gram continuations, personalization re-rank, learned-vocabulary allow-list) | `ContextModel`, `UserVocabulary` | `next_word_use_learned` (+ `next_word_use_learned_incognito`): [canUseLearnedNextWord] (call site: `NextWordPredictor.decideTiers` → `candidatesFor`) |
 * | Next-word STATIC tier (shipped context LM / curated bigram seed) | `BigramModel` asset — NOT learned | none of the learning gates, by design (maintainer decision 2026-09-26): feature pref + ordinary suggestion-bar guards only, see `NextWordPredictor.decideTiers` |
 *
 * A password field never reads learned data; a private (incognito) field reads it only with the
 * private-field switch on as well (both default off). A private field never WRITES learned data,
 * whatever the switches ([fieldAllowsLearning]).
 *
 * Accepting a next-word candidate is an ordinary bar selection: the committed word reaches
 * [learnCommittedWord] and `UserAdaptationManager` through the same gates as any other
 * commit, so with the master off it is not recorded anywhere.
 *
 * Everything here is pure JVM so the privacy contract is unit-testable
 * ([tribixbite.cleverkeys.OnDeviceLearningPrivacyTest] wires this funnel to the
 * real stores over in-memory storage and asserts nothing is recorded or
 * persisted with the master gate off).
 *
 * OUT OF SCOPE — deliberate (L7, review 2026-08-06; the settings toggle copy is
 * scoped to match): the master gate covers AUTOMATIC recording of typing
 * behavior. Data the user EXPLICITLY creates is governed by its own controls:
 * - `SwipePerformanceStats` — prediction latency/accuracy aggregates behind
 *   the separate performance-stats preference (no text content).
 * - Backup restore — importing a backup repopulates learned stores even with
 *   the master off; restoring one's own exported data is an explicit act.
 *
 * Corrected 2026-08-28: this list used to name `SwipeCalibrationActivity` traces as a
 * third exception. That activity was DELETED on 2026-08-18 with the neural engine.
 * (`ShortSwipeCalibrationActivity` still exists but is unrelated: short-swipe gesture
 * tuning, zero `SwipeMLDataStore` references.) `strings.xml`'s
 * `privacy_on_device_learning_desc` carried the same stale exception and was corrected
 * with it — see the translation-debt note there.
 *
 * Updated 2026-09-03 (Swipe Playground): a user-started trace-collection session exists
 * AGAIN. `SwipeMLDataStore` now has exactly TWO write paths:
 *  - `MLDataCollector` — AUTOMATIC collection during normal typing, INSIDE the master
 *    gate (`PrivacyManager.canCollectSwipeData` → [canCollectSwipeMl]);
 *  - `tribixbite.cleverkeys.ml.PlaygroundTraceRecorder` — records ONLY while the Swipe
 *    Playground (`SwipeDebugActivity`) is open, i.e. during an explicit user session on
 *    a screen whose stated purpose is recording swipes (the successor to the deleted
 *    calibration activity). Like the other explicit-act exceptions above it sits
 *    OUTSIDE the master gate; the playground UI discloses that traces contain typed
 *    content, and it never writes a row the automatic path already stored.
 */
object LearningGate {

    /** Longest word window handed to the context LM (trigram-ready, audit §1.3-D). */
    const val CONTEXT_WINDOW = 4

    /**
     * Mirror of `android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING`
     * (`0x1000000`, API 26+). Duplicated here so the incognito-field gate logic is
     * pure JVM and unit-testable without android.jar; [LearningGateTest] pins the
     * value against the platform constant.
     */
    const val IME_FLAG_NO_PERSONALIZED_LEARNING = 0x1000000

    /**
     * Incognito-keyboard contract (M5, review 2026-08-06): an editor that sets
     * `IME_FLAG_NO_PERSONALIZED_LEARNING` (e.g. a browser's private tab) asks the
     * IME not to learn from — or personalize based on — what is typed in it.
     *
     * @param imeOptions the raw `EditorInfo.imeOptions` bits for the active field
     * @return false when the field forbids personalized learning
     */
    fun fieldAllowsPersonalizedLearning(imeOptions: Int): Boolean =
        (imeOptions and IME_FLAG_NO_PERSONALIZED_LEARNING) == 0

    /**
     * May the panes remember that an emoji or a GIF was used here ("recently used")? Not in a
     * password field (an emoji can be part of one) and not in an incognito field.
     */
    fun fieldMayRecordUse(imeOptions: Int, passwordField: Boolean): Boolean =
        !passwordField && fieldAllowsPersonalizedLearning(imeOptions)

    /**
     * Blind and terminal fields learn nothing (maintainer decision, final pre-tag audit
     * 2026-11-28). What is typed into a REMOTE field (RustDesk, any `TYPE_NULL` editor) goes to
     * another machine and is often a login password there; what is typed into a TERMINAL is shell
     * commands, paths and arguments. Neither is the user's prose, so neither may reach any learned
     * store. Typing, prediction and autocorrect in those fields are unchanged (their READ paths
     * keep the incognito bit alone): this gates WRITES only.
     *
     * @param editorKind [TerminalUtils.editorKind] of the active field
     * @return true only for an ordinary text editor
     */
    fun editorKindAllowsLearning(editorKind: TerminalUtils.EditorKind): Boolean =
        editorKind == TerminalUtils.EditorKind.TEXT

    /**
     * May anything typed in the active field be learned (the per-field WRITE gate)? The incognito
     * bit ([fieldAllowsPersonalizedLearning]) AND an ordinary editor kind
     * ([editorKindAllowsLearning]). Every learn path in `SuggestionHandler` takes this one value:
     * the learn funnel, selection adaptation, swipe corrections and swipe-ML capture. A false
     * value also keeps the word out of the learn window, so no pair forms across it.
     */
    fun fieldAllowsLearning(
        fieldAllowsPersonalizedLearning: Boolean,
        editorKind: TerminalUtils.EditorKind,
        inputTypeAllowsLearning: Boolean = true,
    ): Boolean =
        fieldAllowsPersonalizedLearning && editorKindAllowsLearning(editorKind) && inputTypeAllowsLearning

    /** Mirrors of `android.text.InputType` bits ([LearningGateTest] pins them to the platform). */
    const val TYPE_MASK_CLASS = 0x0000000f
    const val TYPE_CLASS_TEXT = 0x00000001
    const val TYPE_MASK_VARIATION = 0x00000ff0
    const val TYPE_TEXT_VARIATION_URI = 0x00000010
    const val TYPE_TEXT_VARIATION_EMAIL_ADDRESS = 0x00000020
    const val TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS = 0x000000d0

    /**
     * May what is typed in a field of [inputType] be learned (Pixel r33, 2026-11-29)? Not in a
     * text field whose variation says its content is an IDENTIFIER rather than language: a URI
     * (Chrome's address bar: URLs, host names and the fragments of them typed on the way, `xhi`
     * was learned there) or an e-mail address (`TYPE_TEXT_VARIATION_EMAIL_ADDRESS`, `…_WEB_EMAIL_ADDRESS`).
     * Their words are not the user's vocabulary, and an address is personal data. Every other
     * field learns as before, including search boxes (`…_FILTER`, a web search field's plain
     * text) and fields that set `TYPE_TEXT_FLAG_NO_SUGGESTIONS` (many ordinary web inputs do). A
     * password field never learns either way. Writes only: typing, prediction and autocorrect in
     * these fields are unchanged.
     */
    fun inputTypeAllowsLearning(inputType: Int): Boolean {
        if ((inputType and TYPE_MASK_CLASS) != TYPE_CLASS_TEXT) return true
        return when (inputType and TYPE_MASK_VARIATION) {
            TYPE_TEXT_VARIATION_URI, TYPE_TEXT_VARIATION_EMAIL_ADDRESS, TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> false
            else -> true
        }
    }

    /** May the context LM (bigram/trigram stores) record new sequences? */
    fun canLearnContext(onDeviceLearningEnabled: Boolean, contextAwareEnabled: Boolean): Boolean =
        onDeviceLearningEnabled && contextAwareEnabled

    /** May the personalization vocabulary record word usage? */
    fun canLearnPersonalization(onDeviceLearningEnabled: Boolean, personalizedLearningEnabled: Boolean): Boolean =
        onDeviceLearningEnabled && personalizedLearningEnabled

    /**
     * May `UserAdaptationManager` record a suggestion selection?
     * (Pre-existing privacy gap: this store had NO preference gate at all — it
     * recorded and persisted selection counts unconditionally. The master gate
     * now covers it.)
     */
    fun canLearnAdaptation(onDeviceLearningEnabled: Boolean): Boolean = onDeviceLearningEnabled

    /**
     * May swipe corrections (a swipe auto-insert the user replaced or undid, and the word they
     * wanted) be recorded, and may the recorded counts drive the "Prefer “Y” when swiping?"
     * offer (learning-system audit 2026-09-26, Resolution)? Master gate only: the store feeds an
     * OFFER the user must accept, not a ranking signal, so no per-feature pref sits beside it.
     * The caller additionally requires a field that allows personalized learning and is not a
     * password field.
     */
    fun canLearnSwipeCorrections(onDeviceLearningEnabled: Boolean): Boolean = onDeviceLearningEnabled

    /** May swipe-ML trajectory data be collected/stored? */
    fun canCollectSwipeMl(onDeviceLearningEnabled: Boolean, collectSwipeEnabled: Boolean): Boolean =
        onDeviceLearningEnabled && collectSwipeEnabled

    /**
     * THE learned-data READ gate (learning-toggle audit G3, maintainer decisions 2026-11-29).
     * Independent of the master and the per-model learn switches, which gate writes only.
     *
     * @param useLearned the feature's switch (`next_word_use_learned` / `completions_use_learned`,
     *   default on)
     * @param useLearnedInIncognito its private-field switch (`*_incognito`, default off), which
     *   applies on top of [useLearned], never instead of it
     * @param fieldAllowsPersonalizedLearning false in a private (incognito) field
     *   ([fieldAllowsPersonalizedLearning] of its `imeOptions`)
     * @param passwordField a password field reads nothing learned, whatever the switches
     */
    fun canReadLearned(
        useLearned: Boolean,
        useLearnedInIncognito: Boolean,
        fieldAllowsPersonalizedLearning: Boolean,
        passwordField: Boolean,
    ): Boolean = !passwordField && useLearned && (fieldAllowsPersonalizedLearning || useLearnedInIncognito)

    /**
     * May next-word read its LEARNED tier (the user's n-gram continuations, the personalization
     * boost that re-ranks them, and the learned-vocabulary allow-list)? [canReadLearned] with the
     * next-word switches. Next-word never runs in a password field (`decideTiers`), so that
     * argument is false here.
     *
     * The static (shipped) tier is deliberately NOT behind this gate — see
     * `NextWordPredictor.decideTiers` for why no learning switch nor the incognito flag applies
     * to it.
     */
    fun canUseLearnedNextWord(
        nextWordUseLearned: Boolean,
        nextWordUseLearnedInIncognito: Boolean,
        fieldAllowsPersonalizedLearning: Boolean
    ): Boolean = canReadLearned(
        nextWordUseLearned, nextWordUseLearnedInIncognito, fieldAllowsPersonalizedLearning, passwordField = false
    )

    /**
     * THE learn funnel for a committed word (production caller:
     * `WordPredictor.addWordToContext`). Runs each learn path only when its
     * gate passes — with the master gate off (or the active field forbidding
     * personalized learning, M5), NEITHER lambda is invoked, so no in-RAM
     * state mutates and nothing can be persisted.
     *
     * The context sink receives the trailing [CONTEXT_WINDOW]-word window; the
     * production sink (`ContextModel.recordCommit`) records ONLY the NEWEST
     * bigram/trigram ending at [committedWord] (M3, review 2026-08-06 — the
     * previous full-window replay re-recorded earlier pairs on every commit,
     * so a single typing inflated frequencies past the "seen ≥2×" floor).
     *
     * Combined-dictionary write gate (D5, 2026-11-29; typo hygiene before it): both production
     * sinks apply [tribixbite.cleverkeys.LearnableWordPolicy]. The context sink records an n-gram
     * only when every word in it is in the combined dictionary; the personalization sink
     * (`WordPredictor.recordContextCommit`) records a usage only for such a word. An
     * out-of-dictionary word is learned by nothing, however often it is typed, until the user
     * adds it (the add-to-dictionary prompt asks each time); learning then starts from that
     * commit, with no backfill. Nothing already stored is ever removed for this reason.
     *
     * @param recentWords rolling committed-word window, most recent last,
     *   INCLUDING [committedWord]
     * @param committedWord the normalized word just committed
     * @param fieldAllowsPersonalizedLearning false when the active editor set
     *   `IME_FLAG_NO_PERSONALIZED_LEARNING` (incognito field) — suppresses
     *   BOTH learn paths regardless of user preferences
     * @param recordSequence context-LM sink (`ContextModel.recordCommit`)
     * @param recordWordUsage personalization sink (`PersonalizationEngine.recordWordTyped`)
     */
    fun learnCommittedWord(
        recentWords: List<String>,
        committedWord: String,
        onDeviceLearningEnabled: Boolean,
        contextAwareEnabled: Boolean,
        personalizedLearningEnabled: Boolean,
        recordSequence: (List<String>) -> Unit,
        recordWordUsage: (String) -> Unit,
        fieldAllowsPersonalizedLearning: Boolean = true
    ) {
        // M5: an incognito field's no-learning request outranks every user pref.
        val master = onDeviceLearningEnabled && fieldAllowsPersonalizedLearning
        // The vocabulary sink runs first, as it always has (it was once the repeat tally the
        // context sink read; since D5 neither depends on the other).
        if (canLearnPersonalization(master, personalizedLearningEnabled)) {
            recordWordUsage(committedWord)
        }
        if (canLearnContext(master, contextAwareEnabled) && recentWords.size >= 2) {
            val sequenceLength = kotlin.math.min(CONTEXT_WINDOW, recentWords.size)
            recordSequence(recentWords.takeLast(sequenceLength))
        }
    }
}
