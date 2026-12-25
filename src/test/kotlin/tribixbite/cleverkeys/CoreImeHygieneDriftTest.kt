package tribixbite.cleverkeys

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Test
import java.io.File

/**
 * Drift detection for core-IME hygiene invariants introduced by the P1/P2 remediation:
 *
 *  1. The swipe-commit path (InputCoordinator) must not swallow exceptions silently — the
 *     former empty `catch { // Silently catch }` is replaced by an explicit error log +
 *     state reset. This test locks that in so a future edit can't reintroduce a silent catch.
 *  2. Hot-path debug logs that can carry user-typed text (SuggestionHandler, Pointers,
 *     Autocapitalisation) must be gated behind `BuildConfig.ENABLE_VERBOSE_LOGGING` so PII
 *     never reaches release logcat. Every `Log.d(` occurrence in those files must be gated.
 *  3. PredictionCoordinator must not busy-wait (`Thread.sleep`) on the main thread waiting
 *     for neural-engine init — the CountDownLatch gate replaced that loop.
 *
 * Runs from the project root and scans source text, like GesturePrefAccessDriftTest.
 */
class CoreImeHygieneDriftTest {

    private val mainKotlin = File("src/main/kotlin")

    private fun source(relative: String): String {
        val f = File(mainKotlin, relative)
        assertWithMessage("expected source file to exist: ${f.path} (run from project root)")
            .that(f.isFile).isTrue()
        return f.readText()
    }

    @Test
    fun noSilentCatchOnSwipeCommitPath() {
        // WP9 R-1 step 6: the commit engine (incl. the swipe auto-insert path) now lives
        // solely in SuggestionHandler.onSuggestionSelected; InputCoordinator's divergent
        // engine was deleted. The invariant follows the engine.
        val handler = source("tribixbite/cleverkeys/SuggestionHandler.kt")
        val coordinator = source("tribixbite/cleverkeys/InputCoordinator.kt")

        assertWithMessage(
            "The commit path must not silently swallow exceptions. The empty " +
                "'// Silently catch' handler was replaced with an explicit error " +
                "log + state reset; do not reintroduce it in either class."
        ).that(handler + coordinator).doesNotContain("Silently catch")

        val commit = handler.substringAfter("fun onSuggestionSelected(")
            .substringBefore("private fun clearRejectedCommitState()")
        val rejectionCatch = commit.substringAfterLast("} catch (e: Exception) {")
            .substringBefore("\n            }")
        assertWithMessage("The commit catch must log rejection without the offered text")
            .that(rejectionCatch).contains("Log.e(TAG,")
        assertWithMessage("The commit catch must clear failed ownership")
            .that(rejectionCatch).contains("clearRejectedCommitState()")
        assertWithMessage("The commit catch must not continue into learning")
            .that(rejectionCatch).contains("return null")
        val cleanup = handler.substringAfter("private fun clearRejectedCommitState()")
            .substringBefore("\n    }")
        assertWithMessage(
            "The commit-path catch must reset expectingSelectionUpdate so a botched " +
                "commit cannot leave stale context (hardening ported from InputCoordinator)."
        ).that(cleanup).contains("contextTracker.expectingSelectionUpdate = false")
        assertWithMessage("Failed ownership cannot authorize punctuation or replacement")
            .that(cleanup).contains("contextTracker.invalidateAutoSpacePending()")
        assertWithMessage("Failed prediction cannot authorize replacing a later word")
            .that(cleanup).contains("contextTracker.clearLastAutoInsertedWord()")
    }

    @Test
    fun hotPathDebugLogsAreGated() {
        // Files whose Log.d calls may carry user-typed text and therefore must all be gated.
        // Widened 2026-08-28 (ARC-003): the original list omitted the files the R3 PII fix
        // actually touched (ClipboardDatabase, Keyboard2View) plus six files with ungated
        // user-text sites (autocorrect verbatim words, emoji search queries, custom words,
        // macro text) — release builds ship with minify off, so these survive to logcat.
        val piiSensitiveFiles = listOf(
            "tribixbite/cleverkeys/SuggestionHandler.kt",
            "tribixbite/cleverkeys/Pointers.kt",
            "tribixbite/cleverkeys/Autocapitalisation.kt",
            "tribixbite/cleverkeys/WordPredictor.kt",
            "tribixbite/cleverkeys/clipboard/ClipboardDatabase.kt",
            "tribixbite/cleverkeys/Keyboard2View.kt",
            "tribixbite/cleverkeys/emoji/EmojiSearchManager.kt",
            "tribixbite/cleverkeys/DictionaryManager.kt",
            "tribixbite/cleverkeys/customization/CustomShortSwipeExecutor.kt",
            "tribixbite/cleverkeys/ml/SwipeMLDataStore.kt",
        )
        val gateToken = "ENABLE_VERBOSE_LOGGING"
        val logDPattern = Regex("""\bLog\.d\s*\(""")
        // How far back to look for an enclosing `if (BuildConfig.ENABLE_VERBOSE_LOGGING) {` gate.
        val lookBackLines = 2

        val violations = mutableListOf<String>()
        piiSensitiveFiles.forEach { relative ->
            val lines = source(relative).lines()
            lines.forEachIndexed { idx, line ->
                if (!logDPattern.containsMatchIn(line)) return@forEachIndexed
                // Compliant if the token is on the same line (inline gate or the vlog helper),
                // or on one of the immediately preceding lines (an enclosing if-gate block).
                val sameLine = line.contains(gateToken)
                val gatedByBlock = (1..lookBackLines).any { back ->
                    val prev = idx - back
                    prev >= 0 && lines[prev].contains(gateToken)
                }
                if (!sameLine && !gatedByBlock) {
                    violations.add("$relative:${idx + 1}: ${line.trim()}")
                }
            }
        }

        assertWithMessage(
            "Every Log.d in hot-path/PII-sensitive files must be gated behind " +
                "BuildConfig.ENABLE_VERBOSE_LOGGING (use the vlog helper or an enclosing " +
                "if-gate). Ungated Log.d sites:\n" + violations.joinToString("\n")
        ).that(violations).isEmpty()
    }

    /**
     * #148 / ARC-002: with word prediction AND swipe typing both disabled, the input view
     * must still be the container hierarchy (with the suggestion strip collapsed to 0 height)
     * — NOT the bare keyboard view. When `contentPaneContainer` is null, every pane opener in
     * KeyboardReceiver (SWITCH_EMOJI / SWITCH_CLIPBOARD / SWITCH_GIF) takes its
     * `setInputView(pane)` fallback and REPLACES the whole keyboard until the pane closes.
     * Behavioral coverage needs a real view hierarchy (instrumented); this pins the shape.
     */
    @Test
    fun predictionsDisabledStillBuildsTheContentPaneContainer() {
        val setup = source("tribixbite/cleverkeys/PredictionViewSetup.kt")

        assertWithMessage(
            "PredictionViewSetup's predictions-disabled branch must not return the bare " +
                "keyboard view with a null contentPaneContainer — that re-opens #148 " +
                "(panes replace the keyboard instead of overlaying above it)."
        ).that(setup).doesNotContain("SetupResult(keyboardView, null, null, null, null, null)")

        val disabledBranch = setup.substringAfterLast("} else {").substringBefore("companion object")
        assertWithMessage(
            "The disabled branch must build the same container hierarchy via " +
                "SuggestionBarPane.initialize (strip collapsed to 0 height)."
        ).that(disabledBranch).contains("SuggestionBarPane.initialize")
        assertWithMessage(
            "The disabled branch must propagate the container/heights to the receiver " +
                "(suggestionBarHeight = 0), or showContentPane/hideContentPane cannot work."
        ).that(disabledBranch).contains(".propagateAll(")
    }

    /**
     * #181 / theme switching (2026-10-07): `CleverKeysService.onThemeChanged` inflates a NEW
     * keyboard view, but the prediction container built around the OLD view persisted and was
     * reused, so the old-theme keyboard kept showing (Monet Auto never followed dark mode on
     * the Saga). Setup must rebuild when the container does not hold the current view, and
     * that guard must run before either branch reuses the existing views. Behavioural
     * coverage needs a live IME service (device-verified); this pins the guard.
     */
    @Test
    fun aContainerHoldingAStaleKeyboardViewIsRebuilt() {
        val setup = source("tribixbite/cleverkeys/PredictionViewSetup.kt")
        val body = setup.substringAfter("fun setupPredictionViews(")
        val guard = "keyboardView.parent !== existingInputViewContainer"
        assertWithMessage("setupPredictionViews must detect a container that holds a stale keyboard view")
            .that(body).contains(guard)
        assertWithMessage("…and rebuild the whole hierarchy from scratch")
            .that(body).contains("return setupPredictionViews(null, null, null, null, null)")
        assertWithMessage("the guard must run before the existing-views branches")
            .that(body.indexOf(guard)).isLessThan(body.indexOf("if (config.word_prediction_enabled"))
    }

    /**
     * Note10+ r18 (2026-11-26): an "Added to dictionary" confirmation outlived its field. The bar
     * refuses `clearSuggestions` while a temporary message shows, so a field change (a new editor,
     * or the keyboard hidden) must drop the live message FIRST, then clear. The bar half (the
     * cleared message view really leaves) is `SuggestionBarMessageTeardownTest`; this pins the
     * service's two call sites, which need a live IME to exercise.
     */
    @Test
    fun aFieldChangeDropsALiveBarMessageBeforeClearingTheBar() {
        val service = source("tribixbite/cleverkeys/CleverKeysService.kt")
        val onStart = service.substringAfter("override fun onStartInputView(").substringBefore("\n    override fun ")
        val onFinish = service.substringAfter("override fun onFinishInputView(").substringBefore("\n    override fun ")
        for ((name, body) in listOf("onStartInputView" to onStart, "onFinishInputView" to onFinish)) {
            val dismiss = body.indexOf("dismissTemporaryMessage()")
            assertWithMessage("$name drops a live bar message").that(dismiss).isAtLeast(0)
            assertWithMessage("$name clears the bar after dropping it")
                .that(body.indexOf("clearSuggestions()", dismiss)).isGreaterThan(dismiss)
        }
        assertWithMessage("a restart of the same field keeps its message")
            .that(onStart).containsMatch("""if \(!restarting\)[^\n]*\n?[^\n]*dismissTemporaryMessage\(\)""")
    }

    /**
     * Per-layout theme binding: a theme change can now arrive MID-TYPING (switching onto a layout
     * bound to another theme). `onThemeChanged` used to hand the bare new keyboard view to
     * `setInputView`, dropping the suggestion strip until the next field focus rebuilt the
     * container. While the input view is shown it must rebuild the whole input hierarchy through
     * the same prediction-view setup `onStartInputView` uses. Behavioural coverage needs a live IME
     * (device check); this pins the routing.
     */
    @Test
    fun aThemeChangeWhileTheKeyboardIsShownRebuildsTheWholeInputHierarchy() {
        val service = source("tribixbite/cleverkeys/CleverKeysService.kt")
        val onThemeChanged = service.substringAfter("override fun onThemeChanged(").substringBefore("\n    }\n")
        assertWithMessage("onThemeChanged must rebuild the input hierarchy when the keyboard is visible")
            .that(onThemeChanged).contains("installPredictionViews(")
        assertWithMessage("…only while the input view is shown (otherwise onStartInputView rebuilds it)")
            .that(onThemeChanged).contains("isInputViewShown")
        val onStart = service.substringAfter("override fun onStartInputView(").substringBefore("\n    override fun ")
        assertWithMessage("onStartInputView and onThemeChanged must share ONE prediction-view setup path")
            .that(onStart).contains("installPredictionViews(info)")
        // The stale-view check (theme NAME too, since runtime themes share a style id, and the
        // runtime colours) is KeyboardViewThemeTracker's; KeyboardViewThemeTrackerTest pins it.
        assertWithMessage("the stale-view check must go through KeyboardViewThemeTracker")
            .that(onStart).contains("_viewTheme.shouldRebuildOnShow()")
    }

    /**
     * Saga 2026-11-25 (`ModifierStateAcrossResetsInstrumentedTest`, dark-mode switch): a freshly
     * created keyboard service whose view went stale before its FIRST show crashed in
     * onStartInputView with `lateinit property _layoutBridge has not been initialized`. The
     * stale-view rebuild (`recreateThemedViews` → `current_layout()`) ran before the first-show
     * layout setup (`refreshSubtypeImm`, which creates the bridge). The layouts come first.
     */
    @Test
    fun theFirstShowSetsUpTheLayoutsBeforeAStaleViewIsRebuilt() {
        val service = source("tribixbite/cleverkeys/CleverKeysService.kt")
        val onStart = service.substringAfter("override fun onStartInputView(").substringBefore("\n    override fun ")
        val layouts = onStart.indexOf("refreshSubtypeImm()")
        val rebuild = onStart.indexOf("recreateThemedViews()")
        assertWithMessage("onStartInputView sets up the layouts").that(layouts).isAtLeast(0)
        assertWithMessage("onStartInputView rebuilds a stale view").that(rebuild).isAtLeast(0)
        assertWithMessage("the layout setup must precede the stale-view rebuild").that(layouts).isLessThan(rebuild)
    }

    /**
     * Per-layout theme binding: `Config.set_current_layout` must NOT resolve the theme itself.
     * ConfigurationManager decides whether to re-inflate by comparing the theme before and after
     * the refresh that the selection write triggers; resolving early would make that comparison
     * see no change, and the keyboard would keep the old theme.
     */
    @Test
    fun aLayoutSwitchLeavesThemeResolutionToTheRefresh() {
        val config = source("tribixbite/cleverkeys/Config.kt")
        val setCurrent = config.substringAfter("fun set_current_layout(").substringBefore("\n    fun ")
        assertThat(setCurrent).doesNotContain("recomputeActiveTheme")
        assertThat(setCurrent).doesNotContain("themeName")
        val refresh = config.substringAfter("fun refresh(res: Resources").substringBefore("publishSnapshot()")
        assertWithMessage("refresh resolves the effective theme from the current layout")
            .that(refresh).contains("recomputeActiveTheme")
    }

    /**
     * Per-layout theme binding: deleting a DIY theme that only a LAYOUT is bound to changes the
     * effective theme without touching the `theme` preference (the store is another prefs file),
     * so no config listener fires. The Theme Manager must tell the keyboard to re-resolve.
     */
    @Test
    fun deletingACustomThemeTellsTheKeyboardToReResolveLayoutBindings() {
        val manager = source("tribixbite/cleverkeys/activities/ThemeSettingsActivity.kt")
        val deleteBranch = manager.substringAfter("CustomThemePrefPolicy.deleteCustomTheme(").substringBefore("showDeleteConfirm = null")
        assertThat(deleteBranch).contains("notifyKeyboardThemeChanged(context)")
    }

    /**
     * #148 (2026-09-06, wave U3) — the other half of [predictionsDisabledStillBuildsTheContentPaneContainer]:
     * KeyboardReceiver's pane openers kept their `keyboard2.setInputView(<bare pane>)`
     * fallbacks after ARC-002 made the container unconditional. Dead in the normal
     * lifecycle, but they are exactly the #148 symptom (keyboard replaced by the pane,
     * pane behind the nav bar — the bare pane bypasses the aafec4da inset ladder) should
     * a propagation regression ever hand the receiver a null container again. A missing
     * container must REFUSE the pane open, never replace the input view.
     * Behavioral twin: KeyboardReceiverPaneHostTest (mock tier).
     */
    @Test
    fun keyboardReceiverNeverReplacesTheInputViewWithAPane() {
        // Strip comments first: the guards legitimately NAME the banned call while
        // explaining why it is banned (same idiom as the CTC 0.88 pin).
        val receiverCode = source("tribixbite/cleverkeys/KeyboardReceiver.kt")
            .lineSequence()
            .filterNot { val t = it.trim(); t.startsWith("//") || t.startsWith("*") || t.startsWith("/*") }
            .joinToString("\n")

        assertWithMessage(
            "KeyboardReceiver must not call setInputView at all — a pane open with no " +
                "container must refuse (log + return), and pane close must restore via " +
                "SuggestionBarPane, not by re-setting the input view. Any setInputView " +
                "here re-opens #148."
        ).that(receiverCode).doesNotContain("setInputView(")
    }

    /**
     * #156 §5.6 / ARC-001: a PRIVATE media entry must never reach the system-clipboard
     * fallback. commitContent is the only permitted delivery; when it fails (or on
     * API < 25) the paste must FAIL for private entries — `setPrimaryClip` would hand the
     * content to the foreground app, system processes and other clipboard managers, the
     * exact exposure private copy exists to prevent. Behavioral coverage needs a real
     * InputConnection (instrumented); this pins the guard's presence and ordering.
     */
    @Test
    fun privateMediaEntriesNeverReachTheSystemClipboardFallback() {
        val handler = source("tribixbite/cleverkeys/KeyEventHandler.kt")
        val body = handler
            .substringAfter("override fun paste_media_from_clipboard_pane(")
            .substringBefore("private fun updateMetaState(")

        val guardIdx = body.indexOf("if (isPrivate)")
        assertWithMessage(
            "paste_media_from_clipboard_pane must guard the fallback with `if (isPrivate)` " +
                "(returning false) — removing it re-opens the private-media clipboard leak."
        ).that(guardIdx).isAtLeast(0)
        val clipIdx = body.indexOf("setPrimaryClip")
        assertWithMessage(
            "the isPrivate guard must run BEFORE the setPrimaryClip fallback."
        ).that(clipIdx).isGreaterThan(guardIdx)

        val view = source("tribixbite/cleverkeys/clipboard/ClipboardHistoryView.kt")
        val pasteEntry = view.substringAfter("fun paste_entry(").substringBefore("\n    }")
        assertWithMessage(
            "paste_entry must thread entry.isPrivate into ClipboardHistoryService.pasteMedia " +
                "— dropping the argument silently restores the unconditional fallback."
        ).that(pasteEntry).contains("entry.isPrivate")
    }

    @Test
    fun noThreadSleepInPredictionCoordinator() {
        val text = source("tribixbite/cleverkeys/PredictionCoordinator.kt")

        assertWithMessage(
            "PredictionCoordinator must not busy-wait with Thread.sleep on the main thread; " +
                "the EngineInitGate CountDownLatch replaced the spin loop."
        ).that(text).doesNotContain("Thread.sleep")
    }

    /**
     * WP9 audit M-2 (2026-08-11): the geometric prewarm must stay in the runner's BACKGROUND
     * slot. If it regains `cancelAndSubmit`, an `onStartInputView` prewarm can once again
     * cancel an in-flight swipe decode — a silently lost swipe with no error path.
     */
    @Test
    fun geometricWarmUpUsesBackgroundTaskSlot() {
        val adapter = source("tribixbite/cleverkeys/swipe/GeometricEngineAdapter.kt")

        val warmUpBody = adapter.substringAfter("fun warmUpAsync(").substringBefore("fun shutdown(")
        assertWithMessage(
            "GeometricEngineAdapter.warmUpAsync must submit in the BACKGROUND slot " +
                "(tasks.submitBackground) so a prewarm can never cancel an in-flight decode."
        ).that(warmUpBody).contains("tasks.submitBackground")
        assertWithMessage(
            "warmUpAsync must NOT use the foreground cancelAndSubmit slot (audit M-2)."
        ).that(warmUpBody).doesNotContain("tasks.cancelAndSubmit")

        val decodeBody = adapter.substringAfter("fun decodeAsync(").substringBefore("fun postToMain(")
        assertWithMessage(
            "decodeAsync must QUEUE in the foreground slot (tasks.submitQueued): it supersedes " +
                "an in-flight prewarm but never an older decode (robustness audit 2026-12-10, F11: " +
                "last-swipe-wins dropped the first of two quick words)."
        ).that(decodeBody).contains("tasks.submitQueued")
        assertWithMessage("decodeAsync must not cancel an older decode (F11)")
            .that(decodeBody).doesNotContain("tasks.cancelAndSubmit")
    }

    /**
     * WP9 audit M-2 (b): the geometric decode callback replays the InputConnection/EditorInfo
     * captured at swipe time, so it must re-check that the field is still current before
     * committing — the same guard the geometric decode callback uses.
     */
    @Test
    fun geometricDecodeCallbackGuardsAgainstStaleInputField() {
        val coordinator = source("tribixbite/cleverkeys/InputCoordinator.kt")
        val geoPath = coordinator
            .substringAfter("private fun performGeometricSwipeTyping(")
            .substringBefore("fun prewarmGeometricEngine(")

        assertWithMessage(
            "performGeometricSwipeTyping's decode callback must guard with " +
                "isReplayInputStillCurrent before handing results to the commit pipeline; " +
                "without it a late decode commits into whatever field is focused now."
        ).that(geoPath).contains("isReplayInputStillCurrent(ic, editorInfo)")
    }

    // ── G5 CTC twins of the geometric pins (CTC integration audit, 2026-08-14) ──────────

    /**
     * CTC twin of [geometricWarmUpUsesBackgroundTaskSlot]: the CTC prewarm must stay in
     * the runner's BACKGROUND slot so an `onStartInputView` prewarm can never cancel an
     * in-flight decode; the decode queues in the foreground slot (every swipe is answered, F11).
     */
    @Test
    fun ctcWarmUpUsesBackgroundTaskSlot() {
        val adapter = source("tribixbite/cleverkeys/swipe/CtcEngineAdapter.kt")

        val warmUpBody = adapter.substringAfter("fun warmUpAsync(").substringBefore("fun shutdown(")
        assertWithMessage(
            "CtcEngineAdapter.warmUpAsync must submit in the BACKGROUND slot " +
                "(tasks.submitBackground) so a prewarm can never cancel an in-flight decode."
        ).that(warmUpBody).contains("tasks.submitBackground")
        assertWithMessage(
            "CtcEngineAdapter.warmUpAsync must NOT use the foreground cancelAndSubmit slot."
        ).that(warmUpBody).doesNotContain("tasks.cancelAndSubmit")

        val decodeBody = adapter.substringAfter("fun decodeAsync(").substringBefore("fun postToMain(")
        assertWithMessage(
            "CtcEngineAdapter.decodeAsync must QUEUE in the foreground slot (tasks.submitQueued): " +
                "it supersedes an in-flight prewarm but never an older decode (F11)."
        ).that(decodeBody).contains("tasks.submitQueued")
        assertWithMessage("CtcEngineAdapter.decodeAsync must not cancel an older decode (F11)")
            .that(decodeBody).doesNotContain("tasks.cancelAndSubmit")
    }

    /**
     * CTC twin of [geometricDecodeCallbackGuardsAgainstStaleInputField]: the CTC decode
     * callback replays captured input handles and must re-check field currency.
     */
    @Test
    fun ctcDecodeCallbackGuardsAgainstStaleInputField() {
        val coordinator = source("tribixbite/cleverkeys/InputCoordinator.kt")
        val ctcPath = coordinator
            .substringAfter("private fun performCtcSwipeTyping(")
            .substringBefore("fun prewarmGeometricEngine(")

        assertWithMessage(
            "performCtcSwipeTyping's decode callback must guard with " +
                "isReplayInputStillCurrent before handing results to the commit pipeline."
        ).that(ctcPath).contains("isReplayInputStillCurrent(ic, editorInfo)")
    }

    /**
     * Audit M1 (language-table since the fr/de/es enablement; unconditional since the neural
     * engine was removed on 2026-08-18): ctc mode must never leave a swipe undispatched.
     * performCtcSwipeTyping reads the active language BEFORE dispatch and, when CTC does not
     * support it, falls through to the geometric engine — which decodes ANY layout in ANY
     * language. This is the cell the maintainer's own device (Italian on QWERTY) lands in:
     * an early `return` here, or a fallthrough guarded by a layout predicate that no longer
     * exists, silently kills swipe typing for every non-en/fr/de/es user.
     */
    @Test
    fun ctcModeFallsThroughToGeometricForUnsupportedLanguage() {
        val coordinator = source("tribixbite/cleverkeys/InputCoordinator.kt")
        val ctcPath = coordinator
            .substringAfter("private fun performCtcSwipeTyping(")
            .substringBefore("fun prewarmGeometricEngine(")

        val gateIdx = ctcPath.indexOf("CtcEngineAdapter.supportsLanguage(")
        assertWithMessage(
            "performCtcSwipeTyping must gate on the adapter's language table " +
                "(CtcEngineAdapter.supportsLanguage) before dispatching to the CTC adapter " +
                "— a hard-coded language literal here would silently diverge from " +
                "CtcLanguageSupport.SUPPORTED."
        ).that(gateIdx).isAtLeast(0)
        val fallthroughIdx = ctcPath.indexOf("performGeometricSwipeTyping(")
        assertWithMessage(
            "performCtcSwipeTyping must fall through to performGeometricSwipeTyping for an " +
                "unsupported language. Geometric serves every layout and every language; " +
                "returning instead would remove swipe typing outright for those users."
        ).that(fallthroughIdx).isAtLeast(0)
        assertWithMessage(
            "The geometric fallthrough must sit right after the language gate, BEFORE any " +
                "CTC dispatch (the language read precedes engine dispatch)."
        ).that(fallthroughIdx).isGreaterThan(gateIdx)
        assertWithMessage(
            "The language gate must run before the CTC ML-trace capture, so a fallthrough " +
                "swipe is captured by the geometric path with its own engine tag."
        ).that(ctcPath.indexOf("beginSwipeCapture")).isGreaterThan(fallthroughIdx)
        assertWithMessage(
            "The neural engine was removed on 2026-08-18. No dispatch in performCtcSwipeTyping " +
                "may reference it — a resurrected neural fallthrough would call a dead engine."
        ).that(ctcPath).doesNotContain("dispatchNeuralSwipeTyping")
    }

    /**
     * Gate widening 2026-08-15 — missing-letter safety: the router now routes ANY
     * Latin-script layout to CTC under ctc mode, but a Latin layout lacking any a–z
     * letter cannot build a CtcLayout (the adapter would return an empty slate — a
     * coverage regression vs the geometric engine that served it before the widening).
     * performCtcSwipeTyping must therefore check CtcEngineAdapter.supportsLayout BEFORE
     * the CTC ML-trace capture and fall through to performGeometricSwipeTyping when it
     * is false.
     */
    @Test
    fun ctcModeFallsThroughToGeometricWhenLayoutIncomplete() {
        val coordinator = source("tribixbite/cleverkeys/InputCoordinator.kt")
        val ctcPath = coordinator
            .substringAfter("private fun performCtcSwipeTyping(")
            .substringBefore("fun prewarmGeometricEngine(")

        val supportsIdx = ctcPath.indexOf("supportsLayout(")
        assertWithMessage(
            "performCtcSwipeTyping must gate on CtcEngineAdapter.supportsLayout so a " +
                "letter-incomplete Latin layout never dead-ends in an empty CTC slate."
        ).that(supportsIdx).isAtLeast(0)
        val captureIdx = ctcPath.indexOf("beginSwipeCapture")
        assertWithMessage(
            "The supportsLayout gate must run BEFORE the CTC ML-trace capture (the " +
                "geometric fallthrough does its own ENGINE_GEOMETRIC capture)."
        ).that(supportsIdx).isLessThan(captureIdx)
        val geoAfterSupports = ctcPath.indexOf("performGeometricSwipeTyping(", supportsIdx)
        assertWithMessage(
            "A supportsLayout=false layout must fall through to performGeometricSwipeTyping."
        ).that(geoAfterSupports).isAtLeast(0)
        assertWithMessage(
            "The geometric fallthrough for an unsupported layout must precede the CTC " +
                "capture/dispatch."
        ).that(geoAfterSupports).isLessThan(captureIdx)
    }

    /**
     * Gate widening 2026-08-15 — the prewarm must warm the engine that will ACTUALLY
     * serve the next swipe, mirroring performCtcSwipeTyping's dispatch: CTC only when
     * the language is English AND supportsLayout holds; geometric when the serving
     * engine is geometric (en + letter-incomplete Latin layout, or non-en + non-QWERTY).
     */
    @Test
    fun ctcPrewarmWarmsTheServingEngine() {
        val coordinator = source("tribixbite/cleverkeys/InputCoordinator.kt")
        val prewarmBody = coordinator
            .substringAfter("fun prewarmGeometricEngine(")
            .substringBefore("private fun performSwipeTyping(")
        val ctcBranch = prewarmBody.substringAfter("Engine.CTC")

        assertWithMessage(
            "The prewarm's Engine.CTC branch must gate on supportsLayout — warming the " +
                "CTC adapter for a layout it cannot serve wastes the warm-up AND leaves " +
                "the actually-serving geometric engine cold."
        ).that(ctcBranch).contains("supportsLayout(")
        assertWithMessage(
            "The prewarm's Engine.CTC branch must gate on the adapter's language table " +
                "(unsupported language → CTC never serves), by the SAME predicate the " +
                "dispatch uses — otherwise prewarm and dispatch can disagree."
        ).that(ctcBranch).contains("CtcEngineAdapter.supportsLanguage(")
        assertWithMessage(
            "When CTC will not serve (letter-incomplete layout, or non-en on non-QWERTY), " +
                "the prewarm must warm the geometric engine instead."
        ).that(ctcBranch).contains("geometricAdapterOrCreate().warmUpAsync")
    }

    /**
     * Gate widening 2026-08-15 — supportsLayout must be the CHEAP memoized check: it
     * delegates to the same layoutFor memo the decode path uses (a reference-compare
     * after the first call), never a parallel rebuild path.
     */
    @Test
    fun ctcSupportsLayoutDelegatesToTheLayoutMemo() {
        val adapter = source("tribixbite/cleverkeys/swipe/CtcEngineAdapter.kt")

        val supportsIdx = adapter.indexOf("fun supportsLayout(")
        assertWithMessage(
            "CtcEngineAdapter must expose supportsLayout(keyboard, params, frameW, frameH, " +
                "language) for the dispatch-time gate."
        ).that(supportsIdx).isAtLeast(0)
        val body = adapter.substring(supportsIdx).substringBefore("private fun")
        assertWithMessage(
            "supportsLayout must take the LANGUAGE. The emission alphabet is per language " +
                "since the multi-script wiring, so 'can this board be decoded' has no " +
                "language-free answer: cyrl_jcuken_ru supports ru and not en, latn_qwerty_us " +
                "the reverse. A language-free overload would answer the wrong question silently."
        ).that(body).contains("language: String?")
        assertWithMessage(
            "supportsLayout must delegate to the memoized layoutFor (the layout memo " +
                "already computes exactly 'can a CtcLayout be built over this alphabet') — " +
                "not a fresh buildMappedLayout."
        ).that(body).contains("layoutFor(")
        assertWithMessage(
            "supportsLayout must NOT call buildMappedLayout directly (that would bypass " +
                "the memo and recompute key rects on every swipe)."
        ).that(body).doesNotContain("buildMappedLayout(")
    }

    /**
     * G5 defense-in-depth pins on CtcEngineAdapter.decodeAsync: the adapter keeps its own
     * language gate (upstream M1 fallthrough is the primary), and EVERY decodeAsync entry —
     * including the degenerate/unsupported-language early-return — claims a decode
     * generation so an older in-flight decode can never land on the bar after the newer
     * empty result.
     */
    @Test
    fun ctcDecodeKeepsLanguageGateAndAnswersEveryDecode() {
        val adapter = source("tribixbite/cleverkeys/swipe/CtcEngineAdapter.kt")
        val decodeBody = adapter.substringAfter("fun decodeAsync(").substringBefore("fun postToMain(")

        assertWithMessage(
            "decodeAsync must keep the language gate (defense-in-depth under the M1 " +
                "InputCoordinator fallthrough)."
        ).that(decodeBody).contains("supportsLanguage(language)")

        // Robustness audit 2026-12-10, F11: no decode generation any more. Every decode answers
        // (the early return with an empty result included) and InputCoordinator's
        // SwipeCommitOrder puts the answers in swipe order.
        val earlyReturn = decodeBody.substringBefore("tasks.submitQueued")
        assertWithMessage("decodeAsync's early-return branch must answer with the empty result")
            .that(earlyReturn).contains("onResult(PredictionResult(emptyList(), emptyList()))")
        assertWithMessage("no generation guard may drop an older decode's answer (F11)")
            .that(adapter).doesNotContain("decodeGeneration")
    }

    /**
     * Per-language enablement (2026-08-16, fr/de/es): the trie and the decoder are
     * LANGUAGE-KEYED. A language switch must rebuild both — reusing the previous
     * language's trie would decode against the wrong vocabulary, and reusing the previous
     * decoder would decode at the wrong λ (4.0 on the en JSON scale vs 2.0 on the CKDT
     * scale, `docs/eval/2026-08-15-ctc-per-language-lambda.md`). This is the audit's
     * stale-memo hazard; the memo keys are the only thing standing between a language
     * switch and a silently mis-scored slate.
     */
    @Test
    fun ctcMemosAreKeyedByLanguage() {
        val adapter = source("tribixbite/cleverkeys/swipe/CtcEngineAdapter.kt")

        val trieMemoCheck = adapter
            .substringAfter("private fun lexiconFor(")
            .substringBefore("private fun contentVersion(")
        assertWithMessage(
            "lexiconFor's memo hit must require the LANGUAGE to match, not just the " +
                "content-hash version — a language switch may never reuse the previous " +
                "language's trie."
        ).that(trieMemoCheck).contains("it.language == lang && it.version == version")
        assertWithMessage(
            "lexiconFor must resolve its asset/source through the CtcLanguageSupport " +
                "table (adding a language is a table entry, not an adapter edit)."
        ).that(trieMemoCheck).contains("CtcLanguageSupport.assetFor(")

        val decoderBody = adapter.substringAfter("fun decodeLexicon(")
            .substringBefore("val primaryResult")
        assertWithMessage(
            "Each language decode must select its preset from that lexicon's language."
        ).that(decoderBody).contains("CtcScoringParams.presetFor(")
        assertWithMessage("Preset selection must use the active lexicon language.")
            .that(decoderBody).contains("lexicon.language")
        assertWithMessage(
            "The decoder must NOT hard-code tunedV2 (that is the en-scale λ)."
        ).that(decoderBody).doesNotContain("CtcScoringParams.tunedV2(")
    }

    /**
     * Per-language enablement (2026-08-16): the decoded slate is a–z, so BOTH display
     * overlays must run inside the adapter before the shared pipeline — canonical accents
     * (CKDT languages: "cafe" → "café") and then contraction aliases ("dont" → "don't").
     * Dropping the accent overlay would commit unaccented words in fr/de/es; dropping the
     * contraction overlay would regress the en H1 fix.
     */
    @Test
    fun ctcAppliesAccentThenContractionDisplay() {
        val adapter = source("tribixbite/cleverkeys/swipe/CtcEngineAdapter.kt")

        assertWithMessage(
            "The adapter must expose an accent/canonical display overlay."
        ).that(adapter).contains("private fun applyCanonicalDisplay(")
        val composed = adapter.substringAfter("private fun applyDisplay(")
            .substringBefore("// ── Public surface")
        assertWithMessage(
            "applyDisplay must compose BOTH overlays with accents applied FIRST " +
                "(contraction keys are a–z aliases, so they must see the a–z surface " +
                "of any word the accent map did not rewrite)."
        ).that(composed).contains("applyCanonicalDisplay(")
        assertWithMessage("applyDisplay must still apply the contraction overlay.")
            .that(composed).contains("applyContractionDisplay(")

        val decodeBody = adapter.substringAfter("fun decodeAsync(").substringBefore("fun postIfNewest(")
        assertWithMessage(
            "decodeAsync must route its slate through applyDisplay before delivering it " +
                "to the shared pipeline (the pipeline does not map surfaces)."
        ).that(decodeBody).contains("applyDisplay(")
    }

    /**
     * Audit L5: an ONNX-session load failure must retry a bounded number of times before
     * latching off — the old `modelLoadFailed` boolean permanently disabled ctc for the
     * IME's whole lifetime on the first (possibly transient) failure.
     */
    @Test
    fun ctcModelLoadFailureRetriesBoundedThenLatches() {
        val adapter = source("tribixbite/cleverkeys/swipe/CtcEngineAdapter.kt")

        assertWithMessage(
            "CtcEngineAdapter must bound model-load retries via MAX_MODEL_LOAD_ATTEMPTS."
        ).that(adapter).contains("MAX_MODEL_LOAD_ATTEMPTS")
        assertWithMessage(
            "modelOrNull must stop attempting once the retry budget is exhausted. The counter " +
                "is per ASSET since per-language encoders landed, so a script graph's failures " +
                "cannot exhaust the Latin encoder's budget."
        ).that(adapter).contains("attempts >= MAX_MODEL_LOAD_ATTEMPTS")
        assertWithMessage(
            "the retry counter must be keyed by asset, not a single Int."
        ).that(adapter).contains("modelLoadAttempts[asset] = failed")
        assertWithMessage(
            "The permanent first-failure latch (modelLoadFailed) must not return."
        ).that(adapter).doesNotContain("modelLoadFailed")
    }

    /**
     * Contraction display must be scoped to the ACTIVE DECODE LANGUAGE (2026-08-16).
     *
     * Both swipe adapters used to load the bundled ENGLISH base (`contractions.bin` +
     * `contraction_pairings.json`) for EVERY language before the active language's file,
     * which injected English morphology into non-English slates — a `fr` decode of the real
     * French word `franco` also offered `franco's` (`CtcMultiLanguageInstrumentedTest`).
     * Code-switching is a bug, not a feature: the deleted vocabulary drew this line in v1.1.88
     * (`OptimizedVocabulary` clears the English contractions before loading the target
     * language's) and the shared pipeline already draws it for possessives
     * (`SuggestionHandler.shouldAugmentPossessives`).
     *
     * The policy therefore has exactly ONE implementation
     * ([tribixbite.cleverkeys.ContractionManager.loadSwipeDisplayMappings], gated by
     * `SwipeContractionPolicy`), and neither adapter may hand-roll its own load order again
     * — that is how the two drifted into mirroring each other's bug in the first place.
     * Behavior is covered by `SwipeContractionLanguageIsolationTest` (pure, real assets),
     * `ContractionManagerTest` (instrumented loader) and `CtcMultiLanguageInstrumentedTest`
     * (end-to-end slate).
     */
    @Test
    fun swipeAdaptersScopeContractionsToTheActiveLanguage() {
        val adapters = listOf(
            "tribixbite/cleverkeys/swipe/CtcEngineAdapter.kt",
            "tribixbite/cleverkeys/swipe/GeometricEngineAdapter.kt",
        )
        for (relative in adapters) {
            // The function BODY only (the KDoc above it legitimately names the old calls
            // while explaining what changed).
            val body = source(relative)
                .substringAfter("private fun contractionsFor(")
                .substringBefore("private fun apply")
            assertWithMessage(
                "$relative: contractionsFor must load through the single policy entry point " +
                    "ContractionManager.loadSwipeDisplayMappings(language)."
            ).that(body).contains("loadSwipeDisplayMappings(language)")
            assertWithMessage(
                "$relative: contractionsFor must NOT load the bundled English base itself — " +
                    "loadMappings() for a non-English language is exactly the leak that put " +
                    "\"franco's\" in a French slate."
            ).that(body).doesNotContain("loadMappings()")
            assertWithMessage(
                "$relative: contractionsFor must NOT hand-roll a per-language load order; " +
                    "the policy lives in ContractionManager/SwipeContractionPolicy."
            ).that(body).doesNotContain("loadLanguageContractions(")
        }

        // The loader itself: the non-English branch must DROP whatever was loaded before
        // (addLanguageContractions is earlier-wins and never clears, and the adapters reuse
        // ONE manager instance across language switches). Since 2026-12-24 it does so by filling
        // NEW tables, which hold every map, instead of clearing the served ones under a reader.
        val loader = source("tribixbite/cleverkeys/ContractionManager.kt")
            .substringAfter("fun loadSwipeDisplayMappings(")
            .substringBefore("fun loadLanguageContractions(")
        assertWithMessage(
            "loadSwipeDisplayMappings must decide via SwipeContractionPolicy (one rule, " +
                "shared with the pure tests), not an inline language literal."
        ).that(loader).contains("SwipeContractionPolicy.usesEnglishBase(")
        assertWithMessage(
            "loadSwipeDisplayMappings' non-English branch must load the active language's file " +
                "into empty tables, or the previous language's (English's) mappings survive the switch."
        ).that(loader).contains("Tables().apply { addLanguageContractions(langCode) }")
        assertWithMessage(
            "loadSwipeDisplayMappings must not add to (a copy of) the tables being served."
        ).that(loader).doesNotContain("tables.copy()")
    }

    /**
     * The 2026-08-17 fr/it contraction restore injected 17,931 fr / 21,214 it alias keys
     * (`dabaissement` for `d'abaissement`) into the prediction paths. Those keys are NOT words
     * of the language: they must be REACHABLE — so a swipe or a prefix search can surface the
     * apostrophe form — but must never OUTRANK a real word.
     *
     * There were three scoring sites. The two in `OptimizedVocabulary` died with the neural
     * engine on 2026-08-18; this test now pins the two that remain, because they are the ones
     * a future edit can quietly turn back into a boost:
     *
     *  - CTC swipe: `CtcContractionKeys.INJECTED_FREQUENCY` must be `CtcLexiconMerge.MIN_FREQ`.
     *    The beam adds `lambda * ln(freq + 1e-10)`; at MIN_FREQ that term is ~0, so an injected
     *    key gets no frequency bonus while every real word does. The neural vocabulary used
     *    `0.88f` / tier 2 here — a top-100 common-word boost — which is exactly the value this
     *    test exists to keep out.
     *  - Tap typing: `WordPredictor.CONTRACTION_ALIAS_RANK` must be 254, one above "absent" and
     *    the bottom of the range real dictionary words occupy. At the old hard-coded rank 50 all
     *    21k Italian aliases scored ~821k, above nearly every real word.
     *
     * Both must also SKIP a key the index/trie already holds, so a real word that happens to be
     * an alias key (fr `la` -> `l'a`) keeps its real frequency.
     */
    @Test
    fun contractionAliasKeysEnterAtTheFloorAtEveryScoringSite() {
        // ── Site 1: the CTC swipe lexicon ────────────────────────────────────────────
        val ctcRel = "tribixbite/cleverkeys/swipe/ctc/CtcContractionKeys.kt"
        val ctc = source(ctcRel)
        assertWithMessage(
            "$ctcRel: injected contraction keys must enter at CtcLexiconMerge.MIN_FREQ. Any " +
                "literal frequency here decouples the floor from the scale the tuned lambda " +
                "was fitted against."
        ).that(ctc).contains("const val INJECTED_FREQUENCY: Double = CtcLexiconMerge.MIN_FREQ")
        // Strip comments before the negative assertion: the KDoc deliberately NAMES the
        // rejected value so the next reader knows why the constant exists, and a raw text
        // search cannot tell that from a live boost.
        val ctcCode = ctc.lineSequence()
            .filterNot { val t = it.trim(); t.startsWith("//") || t.startsWith("*") || t.startsWith("/*") }
            .joinToString("\n")
        assertWithMessage(
            "$ctcRel must not reintroduce the neural vocabulary's 0.88f common-word boost."
        ).that(ctcCode).doesNotContain("0.88")
        // Injection moved from the constant INJECTED_FREQUENCY to a PER-LEXICON derived floor
        // on 2026-08-20, because the constant over-guarded: it left ~8.5 nats of frequency gap
        // which the beam's len^0.9 normalisation turns into ~75 nats of required emission
        // evidence, against the 7-10 the model produces. 49% of the fr alias table was
        // unreachable. What must NOT come back is a PER-WORD frequency — that is the boost this
        // guard was always really about.
        // 2026-11-25 (todo item 35): a key may be RAISED only by a measured, gated asset table
        // (contraction_frequencies_<lang>.json; ContractionFrequencyAssetDriftTest pins which languages
        // ship one), never lowered below the floor, and never by a value computed here.
        assertWithMessage(
            "$ctcRel must insert every key at the shared floor unless the gated asset table " +
                "raises it — never a frequency computed per word. A per-word frequency is the " +
                "boost that made 17,931 French pseudo-words outrank real vocabulary."
        ).that(ctc).contains("trie.insert(lowered, maxOf(frequency, attested[lowered] ?: frequency))")
        assertWithMessage(
            "$ctcRel must derive that value from the lexicon's rarest REAL word, so the " +
                "'never preferred' invariant holds by construction in every lexicon — including " +
                "German, whose rarest word is 12 and where any shared constant above 11 would " +
                "put pseudo-words above real words."
        ).that(ctc).contains("fun derivedFloor(")
        assertWithMessage(
            "$ctcRel's derived floor must be strictly below the rarest real word, and never " +
                "below the scale's own bottom."
        ).that(ctc).contains("maxOf(INJECTED_FREQUENCY, minReal - 1.0)")

        // ── Site 2: the tap-typing secondary prefix index ────────────────────────────
        val wpRel = "tribixbite/cleverkeys/WordPredictor.kt"
        val wp = source(wpRel)
        assertWithMessage(
            "$wpRel must declare CONTRACTION_ALIAS_RANK as the rank FLOOR (254 = one above " +
                "absent). A lower rank number is a HIGHER score: rank 50 scored ~821k and " +
                "buried real words under injected pseudo-words."
        ).that(wp).contains("private const val CONTRACTION_ALIAS_RANK = 254")
        assertWithMessage(
            "$wpRel must add a new alias key at CONTRACTION_ALIAS_RANK, never at a literal rank."
        ).that(wp).contains("index.addWord(withoutApostrophe, CONTRACTION_ALIAS_RANK)")
        assertWithMessage(
            "$wpRel must SKIP an alias key the index already holds, so a real word that is " +
                "also an alias key (fr `la` -> `l'a`) keeps its real frequency."
        ).that(wp).contains("!index.contains(normalized)")
    }

    /**
     * Both typing-side contraction load sites must go through the ONE policy method.
     *
     * ### The bug this pins
     *
     * `ManagerInitializer` (now the manager cluster in `wiring/KeyboardComponentGraph`) and
     * `PreferenceUIUpdateHandler` each hand-rolled the same sequence —
     * English base, then the primary language, then `loadLanguageContractions("en")` again,
     * unconditionally. Both loaders are earlier-wins, so English owned every colliding key:
     * a German user typing `im` was offered "I'm", a French user typing `dont` got "don't".
     *
     * Duplicating a policy across two call sites is what made it a two-place fix, and what
     * would make a partial revert silently reintroduce the leak in one language-change path
     * while the other stayed correct. `SwipeContractionLanguageIsolationTest` proves the POLICY
     * is right over the real assets; this proves the CODE uses it.
     *
     * GH #186/#61 (2026-10-07): the language-change reload moved out of
     * `PreferenceUIUpdateHandler` into [ActiveLanguageSync], whose sink is wired in
     * `KeyboardComponentGraph` next to the construction-time load — so both load sites now
     * live in that one file, and the handler must no longer load contractions at all.
     */
    @Test
    fun typingContractionLoadSitesUseTheSharedLanguageScopedPolicy() {
        val graph = source("tribixbite/cleverkeys/wiring/KeyboardComponentGraph.kt")
        assertWithMessage(
            "both typing contraction loads (construction and the ActiveLanguageSync sink) must " +
                "go through loadTypingMappings"
        ).that(Regex("""loadTypingMappings\(""").findAll(graph).count()).isAtLeast(2)
        assertWithMessage(
            "PreferenceUIUpdateHandler must not reload contractions any more — a second " +
                "language-change path is how the two diverged before"
        ).that(source("tribixbite/cleverkeys/PreferenceUIUpdateHandler.kt")).doesNotContain("loadTypingMappings(")
        for (relative in listOf(
            "tribixbite/cleverkeys/wiring/KeyboardComponentGraph.kt",
        )) {
            val src = source(relative)
            assertWithMessage(
                "$relative must load typing contractions via ContractionManager" +
                    ".loadTypingMappings(primary, secondary) — it owns the precedence rule " +
                    "(primary, then secondary, then the English base ONLY if English is one " +
                    "of the two)."
            ).that(src).contains("loadTypingMappings(")
            assertWithMessage(
                "$relative must NOT call loadMappings() directly: it loads the English base " +
                    "FIRST, and earlier-wins means English then owns every colliding key for " +
                    "every language. That is the exact defect."
            ).that(src).doesNotContain("loadMappings()")
            assertWithMessage(
                "$relative must NOT hard-code an unconditional English load — English is " +
                    "admitted only when the user selected it as primary or secondary."
            ).that(src).doesNotContain("loadLanguageContractions(\"en\")")
        }
    }

    /**
     * Audit M-20: once CTC serves the shown layout, a geometric warm-up of the previous one is
     * work nobody waits for.
     */
    @Test
    fun aLayoutServedByCtcCancelsTheGeometricWarmUp() {
        val prewarm = source("tribixbite/cleverkeys/InputCoordinator.kt").substringAfter("fun prewarmGeometricEngine(")
        assertThat(prewarm.substringAfter("ctcServes -> {").substringBefore("else ->"))
            .contains("geometricAdapter?.cancelWarmUp()")
    }

    /**
     * A dead ONNX session must route the swipe to geometric, not produce an empty bar.
     *
     * ### The bug this pins
     *
     * `CtcEngineAdapter.modelOrNull()` retries the load `MAX_MODEL_LOAD_ATTEMPTS` times then
     * latches. Before 2026-08-19 nothing consulted that latch: the decode returned
     * `PredictionResult(emptyList(), emptyList())`, which the shared pipeline renders exactly
     * like "no candidates". Swipe silently stopped working — no exception, no message, and no
     * way for the user to tell it apart from a bad gesture.
     *
     * It was survivable while `neural` was the default and a second ML engine existed. It stopped
     * being survivable on 2026-08-18: `ctc` became the default, `Mode.fromPref` funnels every
     * unrecognised value to it, and neural was deleted. The language, layout and router gates all
     * hand off to geometric, so this was the **only remaining path to no engine at all**.
     *
     * Pinned by source-scan because the failure needs a corrupt ONNX asset to reproduce, which no
     * unit test can stage — and an instrumented test that shipped a deliberately broken model
     * would be a packaging hazard of its own.
     */
    @Test
    fun aDeadCtcSessionFallsThroughToGeometricRatherThanClearingTheBar() {
        val adapter = source("tribixbite/cleverkeys/swipe/CtcEngineAdapter.kt")
        // Anchor moved forward 2026-08-29, not weakened: the latch is now PER MODEL ASSET and
        // therefore queried per language, because a language can resolve to a per-script
        // encoder. A single global latch would let one dead Cyrillic graph disable CTC for
        // English, which is the same "no engine at all" outcome this test exists to prevent.
        assertWithMessage(
            "CtcEngineAdapter must expose the latch, keyed by LANGUAGE. Without an accessor the " +
                "dispatcher cannot tell a dead session from a working one, and an empty decode " +
                "is indistinguishable from 'no candidates' downstream."
        ).that(adapter).contains("fun isModelPermanentlyUnavailable(language: String?)")
        assertWithMessage(
            "the latch must be shared safely across threads — it is written on the decode " +
                "thread and read on the main thread by the dispatcher"
        ).that(adapter).contains("java.util.Collections.synchronizedSet")
        assertWithMessage(
            "exhausting the retry budget must SET the latch, not merely log it"
        ).that(adapter).contains("if (latched) deadModelAssets.add(asset)")
        assertWithMessage(
            "the latch must be per ASSET, so a dead per-script encoder cannot disable the Latin " +
                "one (guide §2: per-language assets need per-language failure semantics)"
        ).that(adapter).contains("modelAssetFor(language) in deadModelAssets")
        assertWithMessage(
            "the log line must not claim 'ctc mode disabled this session' — nothing disables the " +
                "mode, and that wording sent readers looking for a mode change that never happens"
        ).that(adapter).doesNotContain("ctc mode disabled this session")

        val coordinator = source("tribixbite/cleverkeys/InputCoordinator.kt")
        val dispatch = coordinator
            .substringAfter("private fun performCtcSwipeTyping(")
            .substringBefore("fun prewarmGeometricEngine(")
        assertWithMessage(
            "the CTC dispatch guard must consult the latch BEFORE decoding, alongside the " +
                "existing supportsLayout check — both have the same remedy (hand to geometric)"
        ).that(dispatch).contains("isModelPermanentlyUnavailable(language)")
        assertWithMessage(
            "the CTC dispatch guard must also require the language's lexicon SOURCE to be " +
                "present. A langpack-sourced language (ru) is served only while its pack is " +
                "installed, and pref_primary_language is a plain string a backup import can set " +
                "to a language whose pack was never imported — same empty-bar failure as a dead " +
                "session, same remedy."
        ).that(dispatch).contains("hasLexiconSource(language)")

        val prewarm = coordinator
            .substringAfter("fun prewarmGeometricEngine(")
            .substringBefore("private fun performSwipeTyping(")
        assertWithMessage(
            "prewarm must apply the same condition, or it warms CTC while the next swipe goes " +
                "to a cold geometric engine"
        ).that(prewarm).contains("isModelPermanentlyUnavailable(language)")
        assertWithMessage(
            "prewarm must apply the lexicon-source condition too, for the same reason"
        ).that(prewarm).contains("hasLexiconSource(language)")
    }

    /**
     * ARC-083 — the TRANSIENT twin of
     * [aDeadCtcSessionFallsThroughToGeometricRatherThanClearingTheBar].
     *
     * That test pins the LATCHED failure: a session that exhausted its load budget is known
     * dead before dispatch, so the dispatcher never routes to CTC at all. The gap it leaves is
     * the failure that has NOT latched — an ORT hiccup inside `session.run`, a decode racing a
     * trie/layout swap, a load attempt that failed for the first time. Those throw (or leave the
     * decode inputs unassembled) INSIDE the submitted decode task, where the only fallback used
     * to be `PredictionResult(emptyList(), emptyList())` — an empty slate the shared pipeline
     * cannot distinguish from "no candidates", so the bar clears for that swipe while a working
     * geometric decoder sits idle.
     *
     * The fix routes a caught decode failure to the SAME remedy the three dispatch-time gates
     * already use: `performGeometricSwipeTyping`. Two halves, both pinned here:
     *
     *  1. the adapter must classify the outcome through the pure [CtcDecodeDelivery] seam and
     *     report a failure to the caller instead of posting an empty slate; and
     *  2. the dispatcher must supply a failure callback that dispatches geometric.
     *
     * The no-latch half matters as much as the fallback: a transient failure must leave CTC
     * eligible for the NEXT swipe, so nothing on this path may write the per-asset dead set.
     * Source-scanned for the same reason as its latched twin — reproducing an ORT fault in a
     * unit test would mean shipping a deliberately broken model.
     */
    @Test
    fun aTransientCtcDecodeFailureFallsBackToGeometricRatherThanClearingTheBar() {
        val adapter = source("tribixbite/cleverkeys/swipe/CtcEngineAdapter.kt")
        val decodeAsync = adapter
            .substringAfter("fun decodeAsync(")
            .substringBefore("fun postToMain(")
        // Everything the decode THREAD runs. The degenerate-input guard above it legitimately
        // still answers with an empty slate (it is the documented "not a decodable swipe"
        // contract and the dispatcher has already gated on the same conditions).
        val decodeTask = decodeAsync.substringAfter("tasks.submitQueued")

        assertWithMessage(
            "decodeAsync must accept a failure callback — without one the adapter has no way " +
                "to tell the dispatcher that this swipe needs the geometric engine, and an " +
                "empty slate is indistinguishable from 'no candidates' downstream."
        ).that(decodeAsync).contains("onDecodeFailure")
        assertWithMessage(
            "the decode task must classify its outcome through the pure CtcDecodeDelivery seam " +
                "(deliver / cancelled / fall back), which is where that decision is unit-tested."
        ).that(decodeTask).contains("CtcDecodeDelivery.deliver(")
        assertWithMessage(
            "no path inside the decode task may answer a failure with an empty slate any more " +
                "— that IS the cleared bar this test exists to prevent. Both the caught " +
                "exception and the unassembled-inputs branch must reach onDecodeFailure."
        ).that(decodeTask).doesNotContain("PredictionResult(emptyList(), emptyList())")
        assertWithMessage(
            "a TRANSIENT failure must not latch: the decode task may never write the per-asset " +
                "dead set, or one ORT hiccup would disable CTC for the rest of the session " +
                "(the latch is modelOrNull's alone, after MAX_MODEL_LOAD_ATTEMPTS)."
        ).that(decodeTask).doesNotContain("deadModelAssets")

        val coordinator = source("tribixbite/cleverkeys/InputCoordinator.kt")
        val dispatch = coordinator
            .substringAfter("private fun performCtcSwipeTyping(")
            .substringBefore("fun prewarmGeometricEngine(")
        val failureIdx = dispatch.indexOf("onDecodeFailure")
        assertWithMessage(
            "the CTC dispatch must pass a failure callback to decodeAsync; the adapter cannot " +
                "reach the geometric engine itself and must not try to."
        ).that(failureIdx).isAtLeast(0)
        assertWithMessage(
            "the failure callback must dispatch performGeometricSwipeTyping — the same remedy " +
                "the language/layout/latch gates already use. Anything else leaves the bar empty."
        ).that(dispatch.indexOf("performGeometricSwipeTyping(", failureIdx)).isAtLeast(0)
    }

    /**
     * Accuracy figures quoted in source must belong to the model we actually ship.
     *
     * ### The bug this pins
     *
     * `sw2345` is a superseded Phase-J model that was **never decoded on test**
     * (CleverKeys-ML `MODELS_TABLE.md:139`). Its alt-layout numbers — dvorak 89.87 /
     * dvorak-app 88.98, azerty 83.81, qwertz 83.01, german 80.64, spanish 88.45 — were quoted
     * throughout this codebase as though they described the shipped
     * `phaseM_kd_fresh_w1_s1234_fp16w`, whose real figures are HIGHER: dvorak 91.82 / 91.10,
     * azerty 84.53, qwertz 83.97, german 81.30, spanish 89.53 (`MODELS_TABLE.md:113`).
     *
     * They were corrected on 2026-08-18 — and then a KDoc rewrite during the neural-engine
     * removal silently reintroduced two of them, leaving `SwipeEngineRouter` quoting 91.82 in
     * one paragraph and the superseded 89.87 in two others. Nothing caught it, because a stale
     * compiles and passes every other gate. Hence this test.
     *
     * A negative assertion is the right shape here: the numbers are load-bearing only as
     * evidence, so what matters is that the WRONG set cannot reappear anywhere, not that any
     * particular file quotes the right one.
     */
    @Test
    fun sourceQuotesTheShippedModelsAccuracyNotItsSupersededPredecessors() {
        // sw2345's figures. Each is distinctive enough that a match is a real citation, not a
        // coincidental number — they are all 4-significant-figure percentages.
        val supersededFigures = listOf("89.87", "88.98", "83.81", "83.01", "80.64", "88.45")

        // A KDoc that RECORDS the correction has to restate the wrong numbers to be useful, so
        // allow a figure when `sw2345`/`superseded` appears within two lines of it — prose wraps,
        // and requiring the marker on the same line would force awkward line breaks. Two lines is
        // tight enough that it cannot accidentally licence an unrelated citation elsewhere.
        val markerWindow = 2
        fun isDeliberatelyHistorical(lines: List<String>, idx: Int): Boolean =
            (maxOf(0, idx - markerWindow)..minOf(lines.lastIndex, idx + markerWindow)).any {
                lines[it].contains("sw2345") || lines[it].contains("superseded")
            }

        // Scan the TEST sources too, not just `src/main`. The first version of this guard
        // looked only at `mainKotlin` and therefore could not see the copy sitting in
        // `SwipeEngineRouterTest` — a comment that had carried the wrong numbers the whole
        // time. A guard that cannot see half the places the mistake occurs is a false
        // reassurance, which is worse than no guard.
        val roots = listOf(mainKotlin, File("src/test/kotlin"), File("src/androidTest/kotlin"))
        val offenders = mutableListOf<String>()
        roots.filter { it.isDirectory }.flatMap { root ->
            root.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        }
            .forEach { file ->
                val lines = file.readLines()
                lines.forEachIndexed { idx, line ->
                    if (isDeliberatelyHistorical(lines, idx)) return@forEachIndexed
                    supersededFigures.firstOrNull { line.contains(it) }?.let { figure ->
                        offenders += "${file.path}:${idx + 1} quotes $figure"
                    }
                }
            }

        assertWithMessage(
            "These are `sw2345`'s numbers, not the shipped model's. Use dvorak 91.82 / " +
                "dvorak-app 91.10, azerty 84.53, qwertz 83.97, german 81.30, spanish 89.53 " +
                "(CleverKeys-ML MODELS_TABLE.md:113). If you are deliberately citing the " +
                "superseded model, name `sw2345` on the same line."
        ).that(offenders).isEmpty()
    }

    /**
     * Every REPLACE-mode contraction lookup in the typing path must go through
     * `replaceModeContractionFor`, which is where the user-dictionary guard lives.
     *
     * REPLACE mode substitutes the display form and takes the word's slot, so it is only safe
     * when nothing else reads that key. Two things can make it unsafe: another active LANGUAGE
     * (handled at load time by `ContractionCollisionDemotion`, so the map no longer holds those
     * keys at all) and the USER's own dictionary (handled only by that helper, because no
     * shipped table can know what someone added by hand).
     *
     * This is a source pin rather than a behavioural test because the realistic regression is
     * not the helper breaking — it is a THIRD call site appearing that calls the manager
     * directly and silently skips the guard. There were exactly two such sites when the guard
     * landed (the exact-partial injection and the transform over every prediction), and a guard
     * applied to only some call sites is a guard that does not hold.
     */
    @Test
    fun replaceModeContractionLookupsGoThroughTheUserWordGuard() {
        val handler = source("tribixbite/cleverkeys/SuggestionHandler.kt")

        val guard = "private fun replaceModeContractionFor("
        assertWithMessage(
            "the guard helper is gone from SuggestionHandler — if it was renamed, update this " +
                "test; if it was removed, a user's own custom word can be rewritten by a " +
                "contraction file again"
        ).that(handler).contains(guard)

        // Direct calls are legal ONLY inside the helper itself. Strip its body, then any
        // remaining direct call is an unguarded site.
        val helperBody = handler.substringAfter(guard).substringBefore("\n    private fun capitalizeIWord(")
        val outsideHelper = handler.replace(helperBody, "")
        val direct = Regex("""contractionManager\.getNonPairedMapping\(""")
            .findAll(outsideHelper).count()

        assertWithMessage(
            "found $direct direct `contractionManager.getNonPairedMapping(` call(s) in " +
                "SuggestionHandler outside `replaceModeContractionFor`. Route them through the " +
                "helper — a REPLACE substitution applied without the user-dictionary check " +
                "destroys a word the user explicitly added, in its own slot."
        ).that(direct).isEqualTo(0)

        // Strengthened 2026-08-29: the read must be the CASE-FOLDED one. The exact-match
        // `isUserWord` was probed in three casings (word / lowercase / capitalised), which a
        // word stored as `DONT` and predicted as `dont` matched none of — so the guard read as
        // present while a custom word was still destroyed in its own slot. Naming the total
        // accessor here means reverting to the exact one fails this test instead of silently
        // reopening the hole; it also still covers the original "the helper must actually
        // consult the user dictionary" property, since there is no way to call it and not.
        assertWithMessage(
            "the helper must consult the user dictionary through the case-folded " +
                "`isUserWordIgnoringCase` — with the exact-match `isUserWord` the guard is " +
                "case-partial and a custom word stored in any other casing is rewritten by a " +
                "contraction file (see DictionaryManager.isUserWordIgnoringCase for why the " +
                "fold is read-side and the stored set stays case-sensitive)"
        ).that(helperBody).contains("isUserWordIgnoringCase(")
    }

    /**
     * The swipe context-rescoring seam must keep ALL of its §3 gates.
     *
     * These are the gates that make the feature safe to exist while default-OFF, and each is one
     * deletable line. The privacy contract is specifically that a gated-off user gets today's
     * ordering because the rescorer is NOT INVOKED — so a gate silently dropping would not fail
     * any behavioural test that only checks the ON path.
     */
    @Test
    fun swipeContextRescoringKeepsItsPrivacyGates() {
        val handler = source("tribixbite/cleverkeys/SuggestionHandler.kt")
        val body = handler.substringAfter("private fun rescoreWithContext(")
            .substringBefore("\n    private fun ")

        assertWithMessage("the rescoring helper is gone from SuggestionHandler")
            .that(handler).contains("private fun rescoreWithContext(")
        assertWithMessage(
            "the feature pref gate is missing — the feature would be live for every user " +
                "regardless of the setting, and its default is OFF precisely because the " +
                "accuracy evidence does not exist yet"
        ).that(body).contains("config.swipe_context_rescoring")
        assertWithMessage(
            "the M5 incognito-field gate is missing — an IME_FLAG_NO_PERSONALIZED_LEARNING " +
                "field must not have its ranking personalised either, same contract as next-word"
        ).that(body).contains("fieldAllowsPersonalizedLearning")
        assertWithMessage(
            "the seam must route through the gated accessor, which is where the M2 fail-closed " +
                "master-gate check lives; calling the stores directly would bypass it"
        ).that(body).contains("getSwipeContextEvidence")
        assertWithMessage(
            "a failing gate must return the ORIGINAL list references, not a rescored-with-zero " +
                "copy — that is what makes the learning-OFF output byte-identical"
        ).that(body).contains("return unchanged")

        // The accessor's OWN M2 gate. The seam's gates precede it today, so deleting this one is
        // currently safe by accident — but `getSwipeContextEvidence` is documented as the place
        // the fail-closed master check lives, and it is the only thing protecting a FUTURE caller
        // that does not go through `rescoreWithContext`. An audit found that deleting it left
        // every test passing.
        val predictor = source("tribixbite/cleverkeys/WordPredictor.kt")
        val accessor = predictor.substringAfter("fun getSwipeContextEvidence(")
            .substringBefore("\n    fun ")
        assertWithMessage(
            "getSwipeContextEvidence must apply the completions read gate itself — it is " +
                "the documented owner of the M2 fail-closed check, and the only gate a future " +
                "caller bypassing the seam would still hit"
        ).that(accessor).contains("canReadLearnedForCompletions()")
        val gate = predictor.substringAfter("private fun canReadLearnedForCompletions(")
            .substringBefore("\n    }")
        assertWithMessage(
            "the read gate must fail CLOSED on a null config (M2)"
        ).that(gate).contains("val cfg = config ?: return false")
    }

    /**
     * Every language selector must re-scan for cross-language contraction collisions.
     *
     * Imported language packs cannot have a shipped collision sidecar — their contraction file
     * and dictionary arrive on the device long after the build — so the scan at language-selection
     * time is the ONLY thing that protects a pack user's other language. A selector that saves a
     * language without re-scanning leaves a stale cache, and
     * `ContractionCollisionScanner.cachedFor` then correctly refuses to apply it (it is scoped to
     * the language set it was computed for), so the failure mode is silent loss of protection
     * rather than a crash. That is exactly the kind of regression a source pin is for.
     *
     * The two ALTERNATES count as much as the main pair: a quick-toggle key swaps the active
     * language at runtime with no trip through Settings, so a combination only ever reached by
     * toggling would otherwise never be scanned at all.
     */
    @Test
    fun everyLanguageSelectorRescansForContractionCollisions() {
        val section = File(
            "src/main/kotlin/tribixbite/cleverkeys/ui/settings/sections/MultiLanguageSection.kt"
        )
        assertWithMessage("expected ${section.path} (run from project root)")
            .that(section.isFile).isTrue()
        val source = section.readText()

        // The selectors save through the LanguagePrefs constants (audit L13, 2026-10-21); the
        // constants' values are pinned so the scan still names the real preference keys.
        assertThat(LanguagePrefs.PRIMARY).isEqualTo("pref_primary_language")
        assertThat(LanguagePrefs.SECONDARY).isEqualTo("pref_secondary_language")
        assertThat(LanguagePrefs.PRIMARY_ALT).isEqualTo("pref_primary_language_alt")
        assertThat(LanguagePrefs.SECONDARY_ALT).isEqualTo("pref_secondary_language_alt")
        val selectors = listOf(
            "LanguagePrefs.PRIMARY",
            "LanguagePrefs.SECONDARY",
            "LanguagePrefs.PRIMARY_ALT",
            "LanguagePrefs.SECONDARY_ALT",
        )
        for (pref in selectors) {
            // `saveSetting(<pref>, …)` must be followed by the rescan before the lambda closes.
            val save = Regex("""saveSetting\(${Regex.escape(pref)},[^)]*\)""").find(source)
            assertWithMessage(
                "no `saveSetting($pref, …)` in MultiLanguageSection — if the selector moved, " +
                    "move this pin with it rather than deleting it"
            ).that(save).isNotNull()

            val after = source.substring(save!!.range.last + 1).substringBefore("\n                    }")
            assertWithMessage(
                "the '$pref' selector saves the language but does not call " +
                    "rescanContractionCollisions(). An imported pack's contractions would then " +
                    "keep rewriting real words of the other active language, because the cached " +
                    "scan is scoped to the OLD language set and will be ignored."
            ).that(after).contains("rescanContractionCollisions()")
        }

        val rescans = Regex("""rescanContractionCollisions\(\)""").findAll(source).count()
        assertWithMessage(
            "expected exactly ${selectors.size} rescan calls, one per language selector, but " +
                "found $rescans. A new selector needs one too; a removed one should drop its call."
        ).that(rescans).isEqualTo(selectors.size)
    }

    /**
     * ARC-005 — `finger_occlusion_offset` describes the FINGER, not a decoder, and its
     * slider says so ("Shifts where swipes are read relative to your fingertip"). Until
     * 2026-08-28 only the CTC adapter applied it, so the knob was dead for every
     * geometric-served cell: non-Latin script, letter-incomplete layout, CTC-unsupported
     * language, or `swipe_engine_mode=geometric`. A user who calibrated it on English
     * QWERTY lost the correction the moment they switched to a layout CTC cannot serve —
     * invisible, because both engines still return plausible words.
     *
     * Both adapters must therefore read the pref at ingest and route it through the shared
     * [tribixbite.cleverkeys.swipe.FingerOcclusion] math (unit-pinned in
     * `FingerOcclusionTest`); the pure engine packages must stay knob-free.
     */
    @Test
    fun fingerOcclusionIsAppliedByBothSwipeAdaptersThroughTheSharedMath() {
        for (relative in listOf(
            "tribixbite/cleverkeys/swipe/CtcEngineAdapter.kt",
            "tribixbite/cleverkeys/swipe/GeometricEngineAdapter.kt",
        )) {
            val decodeBody = source(relative)
                .substringAfter("fun decodeAsync(")
                .substringBefore("fun postIfNewest(")
            assertWithMessage(
                "$relative.decodeAsync must read Config.finger_occlusion_offset — the " +
                    "slider is engine-agnostic and an engine that ignores it is a dead knob " +
                    "for every cell it serves."
            ).that(decodeBody).contains("finger_occlusion_offset")
            assertWithMessage(
                "$relative.decodeAsync must convert the pref through " +
                    "FingerOcclusion.yShiftPx — a second hand-rolled percent-of-a-key-row " +
                    "formula is how one slider position becomes two different corrections."
            ).that(decodeBody).contains("FingerOcclusion.yShiftPx(")
        }

        // The knob crosses the impurity boundary at the adapter, exactly like the geometric
        // engine's other user knobs: the pure decoders never see a preference.
        for (pkg in listOf("swipe/geometric", "swipe/ctc")) {
            val dir = File(mainKotlin, "tribixbite/cleverkeys/$pkg")
            assertWithMessage("expected ${dir.path} (run from project root)")
                .that(dir.isDirectory).isTrue()
            val leaked = dir.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .filter { it.readText().contains("finger_occlusion") }
                .map { it.name }
                .toList()
            assertWithMessage(
                "the pure $pkg engine must stay knob-free — the occlusion shift is applied " +
                    "by the adapter before the trace is handed over. Leaked into: $leaked"
            ).that(leaked).isEmpty()
        }

        val helper = source("tribixbite/cleverkeys/swipe/FingerOcclusion.kt")
        assertWithMessage(
            "FingerOcclusion must stay pure (no android imports) so runPureTests can pin " +
                "the shared math both adapters depend on."
        ).that(helper).doesNotContain("import android.")
    }

    /**
     * Geometric twin of [ctcMemosAreKeyedByLanguage] (ARC-015).
     *
     * The dictionary memo was a SINGLE slot, so an en↔fr toggle re-read the CKDT
     * `dictionary.bin` and rebuilt the ordinal map on every switch — on the decode thread,
     * in front of the user's first swipe in the new language. Bilingual toggling is exactly
     * this adapter's traffic, so the memo mirrors `CtcEngineAdapter.trieMemos`: a two-slot
     * access-ordered LRU keyed by language, with a failed load evicting only its own slot.
     *
     * Pinned by source-scan because the adapter needs a `Context` (and real dictionary
     * assets) to exercise, which `runPureTests` cannot stage.
     */
    @Test
    fun geometricDictionaryMemoIsATwoSlotLruKeyedByLanguage() {
        val adapter = source("tribixbite/cleverkeys/swipe/GeometricEngineAdapter.kt")

        // The access order and the bound live in LexiconMemo since 2026-11-26 and are pinned
        // behaviourally there (LexiconMemoTest): least recently used evicted at capacity.
        assertWithMessage(
            "the dictionary memo must be the shared access-ordered LexiconMemo bounded at two " +
                "slots (the bilingual pair). Unbounded caching retains a merged word array plus " +
                "an ordinal map per language."
        ).that(adapter).contains("LexiconMemo<DictMemo>(capacity = 2)")

        assertWithMessage("dictionaryFor's section boundary must exist")
            .that(adapter).contains("private fun enPairingBaseFrequencies(")
        val dictBody = adapter
            .substringAfter("private fun dictionaryFor(")
            // The function that follows dictionaryFor (2026-09-26: was mergeUserWords, whose
            // absence would silently widen this body to the rest of the file).
            .substringBefore("private fun enPairingBaseFrequencies(")
        assertWithMessage(
            "the memo hit must require the LANGUAGE to match, not just the content-hash " +
                "version — a language switch may never reuse the previous language's words."
        ).that(dictBody).contains("memo.dictionary.language == lang")
        assertWithMessage(
            "the memo must be keyed by language on both read and write."
        ).that(dictBody).contains("dictionaryMemos[lang] = built")
        assertWithMessage(
            "the hit check must go through LexiconMemo.current, whose miss empties only this " +
                "language's slot before the rebuild (and so after a failed load); clearing the " +
                "whole memo throws away the other language for nothing."
        ).that(dictBody).contains("dictionaryMemos.current(lang)")
        assertWithMessage(
            "the single-slot field must be gone — leaving it would let a stale writer " +
                "resurrect the one-language-at-a-time behaviour."
        ).that(adapter).doesNotContain("var dictionaryMemo:")
    }

    /**
     * ARC-014 — a mid-session language switch must re-warm the swipe engine.
     *
     * `prewarmGeometricEngine` had exactly two triggers: `onStartInputView` and the Full
     * Geometric Settings knobs. Neither fires when the user toggles language from the
     * keyboard itself (`Keyboard2View.togglePrimaryLanguage` writes prefs; the settings
     * language selectors write the same prefs), so the engine kept the PREVIOUS language's
     * index and the first swipe after the toggle paid the 150-400 ms Tier-A build
     * synchronously on the decode thread — the exact cost the prewarm exists to remove.
     *
     * The hook belongs on the pref-change seam rather than in the toggle handlers: every
     * route to a language change goes through it, and it is the point where the tap
     * dictionaries have already been switched, so the prewarm reads the NEW language.
     */
    @Test
    fun aMidSessionLanguageSwitchRewarmsTheSwipeEngine() {
        // GH #186/#61 (2026-10-07): the re-warm moved with the reload into ActiveLanguageSync,
        // the one language-change path (a layout switch with a language binding changes the
        // language without touching any language preference, so a key-based hook missed it).
        val sync = source("tribixbite/cleverkeys/ActiveLanguageSync.kt")
        val body = sync.substringAfter("fun apply(target: ActiveLanguages)")

        val reloadIdx = body.indexOf("sink.reloadPrimary(")
        val rewarmIdx = body.indexOf("sink.rewarmSwipe()")
        assertWithMessage(
            "ActiveLanguageSync.apply must ask the swipe engine to re-warm after a language " +
                "change — otherwise the first swipe after a mid-session toggle rebuilds the " +
                "template index in front of the user."
        ).that(rewarmIdx).isAtLeast(0)
        assertWithMessage(
            "the re-warm must come AFTER the dictionary reload: reloadWordPredictorDictionary " +
                "sets DictionaryManager.currentLanguage synchronously and the prewarm reads " +
                "it — warming first would warm the language the user just left."
        ).that(rewarmIdx).isGreaterThan(reloadIdx)
        assertWithMessage("keep the ARC-014 marker beside the re-warm call")
            .that(body.substringBefore("sink.rewarmSwipe()")).contains("// ARC-014")

        val graph = source("tribixbite/cleverkeys/wiring/KeyboardComponentGraph.kt")
        assertWithMessage("the sync's rewarmSwipe must be the single re-warm entry point")
            .that(graph).contains("override fun rewarmSwipe() = CleverKeysService.requestGeometricRewarm()")
        assertWithMessage("the sync's primary reload must be the predictor dictionary reload")
            .that(graph).contains("coordinator.reloadWordPredictorDictionary(language)")

        // Every language input reaches the sync: Config resolves the ACTIVE languages from
        // these preferences (and the current layout's binding) on every refresh, and the
        // service hands them to the sync after every refresh.
        val config = source("tribixbite/cleverkeys/Config.kt")
        // Config reads them through the LanguagePrefs constants (audit L13).
        for ((pref, ref) in listOf(
            LanguagePrefs.PRIMARY to "LanguagePrefs.PRIMARY",
            LanguagePrefs.SECONDARY to "LanguagePrefs.SECONDARY",
            LanguagePrefs.MULTILANG to "LanguagePrefs.MULTILANG",
        )) {
            assertWithMessage(
                "Config must read '$pref' into the active-language resolution — it changes " +
                    "which (layout, language) pair the next swipe decodes against."
            ).that(Regex("""\b${Regex.escape(ref)}\b""").containsMatchIn(config)).isTrue()
        }

        val service = source("tribixbite/cleverkeys/CleverKeysService.kt")
        assertWithMessage("onConfigChanged must feed the active languages to the sync")
            .that(service.substringAfter("override fun onConfigChanged(newConfig: Config)").substringBefore("\n    }\n"))
            .contains("_activeLanguageSync?.apply(newConfig.activeLanguages())")
        assertWithMessage(
            "requestGeometricRewarm must remain the single entry point and must delegate to " +
                "InputCoordinator.prewarmGeometricEngine, which warms the SERVING engine " +
                "(ctcPrewarmWarmsTheServingEngine) in the adapter's BACKGROUND slot. A " +
                "direct warmUpAsync call here would bypass both properties. It passes " +
                "rewarm = true: a re-warm replaces a warm-up in flight, which may be building " +
                "the previous lexicon version (2026-12-11)."
        ).that(service).contains("instance._inputCoordinator.prewarmGeometricEngine(rewarm = true)")
    }

    /**
     * 2026-08-29 — imported Latin language packs are served by CTC only while a device-side
     * resolver is registered behind the pure table
     * ([tribixbite.cleverkeys.swipe.ctc.CtcImportedPackSupport]). The seam fails CLOSED (no
     * resolver ⇒ no pack language is served ⇒ geometric), which is safe but silent: a dropped
     * `bind` call would look exactly like "nobody imported a pack", with nothing logged.
     *
     * All three call sites are required and each covers a distinct entry into the process:
     *
     *  * `CleverKeysService.onCreate` — the IME. It must bind BEFORE the first swipe, because
     *    `performCtcSwipeTyping` asks `CtcEngineAdapter.supportsLanguage` before it ever creates
     *    the adapter.
     *  * `SettingsActivity` — settings can be the first component in the process, and the
     *    swipe-engine fallback card asks the same question.
     *  * `CtcEngineAdapter`'s constructor — the only caller with neither of the above is an
     *    instrumented test that builds an adapter directly.
     */
    @Test
    fun everyProcessEntryPointBindsTheImportedLanguagePackResolver() {
        val sites = mapOf(
            "tribixbite/cleverkeys/CleverKeysService.kt" to "the IME service",
            "tribixbite/cleverkeys/activities/SettingsActivity.kt" to "the settings activity",
            "tribixbite/cleverkeys/swipe/CtcEngineAdapter.kt" to "the CTC adapter's constructor",
        )
        for ((relative, what) in sites) {
            assertWithMessage(
                "$what must call CtcInstalledPacks.bind(...) — without it the pure CTC language " +
                    "table cannot see this device's imported packs, and every pack language " +
                    "silently falls back to the geometric engine with nothing logged."
            ).that(source(relative)).contains("CtcInstalledPacks.bind(")
        }
    }

    /**
     * One membership answer, one lookup. `CtcLanguageSupport.sourceFor` is where the static table
     * and the dynamic imported-pack path meet; a direct `SUPPORTED[…]` lookup in the adapter would
     * silently answer only the static half — the trie would refuse to build for a pack language
     * the dispatcher had already routed to CTC, and the user would get an empty suggestion bar
     * that the shared pipeline cannot distinguish from "no candidates".
     */
    @Test
    fun theCtcAdapterAsksSourceForRatherThanIndexingTheStaticTable() {
        val adapter = source("tribixbite/cleverkeys/swipe/CtcEngineAdapter.kt")
            // Strip KDoc/line comments: the table is legitimately NAMED in prose.
            .lines()
            .filterNot { it.trimStart().startsWith("*") || it.trimStart().startsWith("//") }
            .joinToString("\n")
        assertWithMessage(
            "CtcEngineAdapter must resolve membership through CtcLanguageSupport.sourceFor(), " +
                "never by indexing SUPPORTED directly — the imported-pack half of membership " +
                "does not live in that map."
        ).that(adapter).doesNotContain("CtcLanguageSupport.SUPPORTED[")
        for (expected in listOf("CtcLanguageSupport.sourceFor(lang)")) {
            assertWithMessage("expected the adapter to resolve membership via `$expected`")
                .that(adapter).contains(expected)
        }
    }

    /**
     * ARC-065 — restored packs must be measured before the user's first swipe rather than only
     * after that swipe has already fallen through to geometric.
     */
    @Test
    fun bindDiscoversInstalledPacksOffTheMainThread() {
        val installedPacks = source("tribixbite/cleverkeys/swipe/CtcInstalledPacks.kt")
        assertWithMessage("bind must schedule the one-per-process installed-pack scan")
            .that(installedPacks)
            .contains("scheduleInitialPackScan(context.applicationContext)")

        val scan = installedPacks
            .substringAfter("private fun scheduleInitialPackScan")
            .substringBefore("private fun scheduleEvaluation")
        assertWithMessage("manifest and dictionary discovery must run on the background evaluator")
            .that(scan).contains("evaluator.execute")
        assertWithMessage("startup discovery must enumerate packs restored outside this build")
            .that(scan).contains(".getInstalledPacks()")
        assertWithMessage(
            "startup discovery must reuse servesImportedPack so fingerprint caching and " +
                "in-flight dedup stay identical to the swipe path"
        ).that(scan).contains(".forEach(::servesImportedPack)")
    }

    /**
     * Saga 2026-10-07 / audit 2026-10-08: the clipboard catch-up runs only because
     * onStartInputView calls `ClipboardHistoryService.on_keyboard_shown()`. A copy made while no
     * listener was registered (process reaped, another keyboard selected) is otherwise lost,
     * and nothing else would notice the call disappearing.
     */
    @Test
    fun keyboardShownRunsTheClipboardCatchUp() {
        val service = source("tribixbite/cleverkeys/CleverKeysService.kt")
        val startInputView = service
            .substringAfter("override fun onStartInputView(info: EditorInfo, restarting: Boolean) {")
            .substringBefore("\n    override fun ")
        assertWithMessage("onStartInputView must run the clipboard catch-up")
            .that(startInputView).contains("ClipboardHistoryService.on_keyboard_shown()")
        val history = source("tribixbite/cleverkeys/clipboard/ClipboardHistoryService.kt")
        assertWithMessage("on_keyboard_shown must reach the instance catch-up")
            .that(history.substringAfter("fun on_keyboard_shown()").substringBefore("\n        }"))
            .contains("_service?.onKeyboardShown()")
    }
}
