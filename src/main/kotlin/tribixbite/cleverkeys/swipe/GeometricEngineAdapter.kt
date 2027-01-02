package tribixbite.cleverkeys.swipe

import android.content.Context
import android.graphics.PointF
import android.os.Handler
import android.os.Looper
import android.util.Log
import tribixbite.cleverkeys.BuildConfig
import tribixbite.cleverkeys.ContractionManager
import tribixbite.cleverkeys.DirectBootAwarePreferences
import tribixbite.cleverkeys.LanguagePrefs
import tribixbite.cleverkeys.PrivateJson
import tribixbite.cleverkeys.SwissSpelling
import tribixbite.cleverkeys.KeyValue
import tribixbite.cleverkeys.KeyboardData
import tribixbite.cleverkeys.PredictionResult
import tribixbite.cleverkeys.PredictionTaskRunner
import tribixbite.cleverkeys.SwipePriority
import tribixbite.cleverkeys.a11y.KeyboardGeometry
import tribixbite.cleverkeys.Config
import tribixbite.cleverkeys.GeoKnobRanges
import tribixbite.cleverkeys.UserDictionaryWords
import tribixbite.cleverkeys.swipe.ctc.CtcEnLexiconJson
import tribixbite.cleverkeys.swipe.ctc.CtcLanguageSupport
import tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader
import tribixbite.cleverkeys.swipe.geometric.GeometricDictionary
import tribixbite.cleverkeys.swipe.geometric.GeometricEngineConfig
import tribixbite.cleverkeys.swipe.geometric.GeometricSwipeEngine
import tribixbite.cleverkeys.swipe.geometric.GeometricSwipeRequest
import tribixbite.cleverkeys.swipe.geometric.GeometricUserWordMerge
import tribixbite.cleverkeys.swipe.geometric.LayoutGeometry
import tribixbite.cleverkeys.swipe.geometric.SwipeKey
import tribixbite.cleverkeys.swipe.geometric.TracePoint
import java.io.File
import java.lang.ref.WeakReference
import java.util.Locale

/**
 * WP9 R-1 step 8 — the impurity boundary between the Android IME and the pure-JVM
 * geometric swipe engine (`swipe.geometric`, spec `docs/specs/geometric-swipe-engine.md`).
 *
 * Responsibilities (each a spec-documented adapter duty):
 *  1. [KeyboardData] → [LayoutGeometry] via [KeyboardGeometry.computeKeyRects] — the proven
 *     rect math the a11y virtual-view tree and tap hit-testing already use — normalized over
 *     the SAME view-pixel frame the swipe trace is measured in. Memoized per immutable
 *     KeyboardData instance + frame; fingerprint churn on orientation change is by-design
 *     (a rotation genuinely changes geometry).
 *  2. `PointF` trace → [TracePoint] (key-area-local px + the frame extents), with the
 *     `finger_occlusion_offset` Y shift applied at ingest via the shared [FingerOcclusion]
 *     math so the engine-agnostic slider means the same thing here as on CTC (ARC-005).
 *  3. Dictionary words → [GeometricDictionary]: reads the SAME source the production
 *     dictionary pipeline uses (imported langpack `files/langpacks/{code}/dictionary.bin`,
 *     else the bundled `dictionaries/{code}_enhanced.bin` asset — both V2 CKDT), MERGES the
 *     user's words (prepended — user-added words get favorable frequency rank; user words
 *     override disabled, matching WordPredictor semantics) and FILTERS disabled words.
 *     "User words" means BOTH stores the tap path merges (ARC-081): the app's own
 *     `custom_words_<lang>` preference AND the platform `UserDictionary.Words` provider rows
 *     for this language, combined by [UserDictionarySnapshot.mergeWithCustom] with the
 *     preference winning a collision. Until 2026-08-29 only the preference was read, so a word
 *     added to the SYSTEM user dictionary completed on tap and could never be swiped.
 *     The `version` generation token is [LexiconContentVersion] over (source id, custom-words
 *     JSON, disabled set, provider-snapshot fingerprint), recomputed on every ensure — any
 *     custom/disabled/provider mutation therefore changes the engine cache key and forces a
 *     template-index rebuild without this class having to participate in the ContentObserver
 *     plumbing. That rebuild is re-warmed in the background by [SwipeRewarmScheduler]
 *     (ARC-082) rather than being paid by the next swipe.
 *  4. Background [warmUpAsync] on layout/language switch so the first swipe avoids the
 *     150-400 ms synchronous Tier-A build. Memory ceiling is the engine's own
 *     `indexCacheCapacity=3` (≤ ~7.5 MB, spec NFR-2).
 *
 * ## Concurrency contract (WP9 audit M-2, 2026-08-11)
 *
 * All engine-side state (`engineInstance`, the geometry/dictionary memos, the
 * [ContractionManager]) is confined to ONE background thread — the single thread of [tasks].
 * [decodeAsync] and [warmUpAsync] therefore never run concurrently, and none of that state
 * needs synchronization. What they do NOT share is cancellation:
 *
 *  - [decodeAsync] QUEUES in the runner's foreground slot ([PredictionTaskRunner.submitQueued]):
 *    decodes run in swipe order and every one is answered; a decode cancels an in-flight
 *    prewarm of ANOTHER layout, size or language, so the user's gesture gets the thread next,
 *    and lets one of its own finish, since it needs those templates. It never cancels an older
 *    decode (robustness audit 2026-12-10, F11: last-swipe-wins dropped the first of two quick
 *    words; `InputCoordinator` commits the results in swipe order).
 *  - A cancelled prewarm stops within a few hundred words of the template build
 *    ([tribixbite.cleverkeys.swipe.geometric.TemplateIndex.build], audit M-20). What cancels
 *    one: a warm-up for another layout, size (rotation) or language, a changed lexicon or
 *    setting, a layout CTC serves ([cancelWarmUp]), a decode as above, and [shutdown].
 *  - [warmUpAsync] submits in the BACKGROUND slot: a prewarm supersedes an older prewarm but
 *    NEVER cancels a decode. Before this split, the `onStartInputView` prewarm
 *    (`CleverKeysService` → `InputCoordinator.prewarmGeometricEngine`) could cancel an
 *    in-flight decode on a same-field restart, silently losing the swipe.
 *
 * Every decode posts its result to the main thread (an empty slate on failure); order across
 * swipes and engines is the caller's ([tribixbite.cleverkeys.SwipeCommitOrder]). Only
 * [shutdown] interrupts a decode, and an interrupted one answers nothing.
 *
 * Staleness of the *input field* is NOT this class's concern: the decode callback runs on the
 * main thread with the caller's captured InputConnection/EditorInfo, and the caller
 * (`InputCoordinator.performGeometricSwipeTyping`) re-checks
 * `InputCoordinator.isReplayInputStillCurrent` before committing.
 *
 * KeyboardData is immutable and safe to read off-main; the PointF trace is snapshotted
 * into pure [TracePoint]s on the caller thread before hopping.
 */
class GeometricEngineAdapter(
    private val context: Context,
    /**
     * ARC-081 seam: the platform user-dictionary rows for a language. Injectable so a harness
     * can drive the merge with a fixed snapshot instead of whatever the device's real personal
     * dictionary happens to hold. Reads a ContentProvider, so it runs on the adapter's
     * background thread with every other dictionary load.
     */
    private val userDictionarySource: (String) -> UserDictionarySnapshot =
        { language -> UserDictionaryWords.snapshot(context, language) },
) {

    companion object {
        private const val TAG = "GeometricEngineAdapter"

        /** Corner slots 1..8 of [KeyboardData.Key.keys] (0 is the center). */
        private const val FIRST_CORNER_SLOT = 1
        private const val LAST_CORNER_SLOT = 8
    }

    // Anything a task lets escape is logged rather than lost in an unread Future (review
    // 2026-11-14); decodeAsync's own catch already answers the swipe for a decode Error.
    private val tasks = PredictionTaskRunner(onTaskError = { Log.e(TAG, "Geometric task failed", it) })
    private val mainHandler = Handler(Looper.getMainLooper())


    // ── Engine (rebuilt when the user-tunable knobs change) ─────────────────────────
    // The three Full Geometric Settings knobs are baked into the immutable
    // GeometricEngineConfig, so a knob change requires a fresh engine (and with it a fresh
    // TemplateCache — the next decode/warmUp re-warms in background; settings changes are
    // rare, so the occasional rebuild is fine). All other knobs stay at the calibrated
    // defaults. Accessed only on the adapter's single background thread.
    private var engineInstance: GeometricSwipeEngine? = null
    private var engineKnobs: Triple<Int, Float, Float>? = null

    private fun engineFor(): GeometricSwipeEngine {
        val config = Config.globalConfig()
        // Clamp to the SAME ranges the Full Geometric Settings sliders expose
        // ([GeoKnobRanges] is the single source of truth both sides read). Config values can
        // arrive from a hand-edited or imported settings backup, which bypasses the sliders —
        // without this the engine could run knobs the UI cannot display or undo (audit m-2).
        val knobs = Triple(
            GeoKnobRanges.clampMaxResults(config.geo_max_results),
            GeoKnobRanges.clampFrequencyWeight(config.geo_frequency_weight),
            GeoKnobRanges.clampEndpointInsetKw(config.geo_endpoint_inset_kw),
        )
        engineInstance?.let { if (engineKnobs == knobs) return it }
        val built = GeometricSwipeEngine(
            GeometricEngineConfig(
                maxResults = knobs.first,
                frequencyWeight = knobs.second,
                endpointInsetKw = knobs.third,
            )
        )
        engineInstance = built
        engineKnobs = knobs
        return built
    }

    // ── Geometry memo (per immutable KeyboardData instance + frame + params) ────────

    /**
     * The pure [LayoutGeometry] plus the two VIEW-PIXEL facts the pure model deliberately
     * does not carry: the letter keys' bounding-box height and how many keyboard rows they
     * occupy. [FingerOcclusion] turns those into the ingest Y shift (ARC-005) — the same
     * pair [CtcEngineAdapter] derives from its letter-box affine, so one knob means one
     * thing on both engines.
     */
    private class MappedGeometry(
        val geometry: LayoutGeometry,
        val letterBoxHeightPx: Float,
        val letterRowCount: Int,
        /** A split keyboard's gap: [geometry] is the closed keyboard, so every trace is closed too. */
        val gap: SplitGap?,
        /** The width [geometry] and the trace are normalized over: the view's, less the gap. */
        val frameWidthPx: Float,
    )

    private class GeometryMemo(
        val source: WeakReference<KeyboardData>,
        val params: KeyboardGeometry.Params,
        val frameWidthPx: Float,
        val frameHeightPx: Float,
        val mapped: MappedGeometry?,
    )

    @Volatile
    private var geometryMemo: GeometryMemo? = null

    // ── Dictionary memo (per language + content-hash version) ───────────────────────
    /**
     * The merged dictionary plus the two overlay tables its decode results are rewritten
     * through:
     *
     *  - [ordinals] — lowercase word → ordinal rank, feeding [ContractionOverlay]'s real-word
     *    guard (see its KDoc for the audit numbers): an alias that ranks among the language's
     *    common words must never be replaced;
     *  - [pairingBaseFrequencies] — paired-contraction base → its `en_enhanced.json` byte
     *    frequency, feeding the overlay's "variant ahead of base" promotion rule. Populated
     *    ONLY for the bundled English dictionary (see [enPairingBaseFrequencies]); EMPTY
     *    otherwise, which the overlay reads as "never promote";
     *  - [userPreferences] — decoded word → the joiner user word (`she'd`, `l'une`) the user
     *    wants shown for it ([UserJoinerPreference]), keyed like CTC's so both engines honour
     *    the same entry alike. This engine cannot decode a surface that exists ONLY through a
     *    joiner user word (`xray` for `x-ray` — its templates skip the joiner form and nothing
     *    adds the stripped surface), so here the preference matters for surfaces that are
     *    dictionary words of their own (`shed`, `lune`, `coop`).
     */
    private class DictMemo(
        val dictionary: GeometricDictionary,
        val ordinals: HashMap<String, Int>,
        val pairingBaseFrequencies: Map<String, Int>,
        val userPreferences: Map<String, UserJoinerPreference.Preference>,
    )

    /**
     * Two slots, access-ordered — the same discipline (and the same shape) as
     * [CtcEngineAdapter]'s `trieMemos`, adopted 2026-08-28 (ARC-015).
     *
     * A single slot meant an en↔fr toggle re-read the CKDT `dictionary.bin` and rebuilt the
     * ordinal map on EVERY switch, on the decode thread, in front of the user's first swipe
     * in the new language — and bilingual toggling is exactly the traffic this adapter sees.
     * Two slots hold the pair a bilingual user actually alternates between; a third language
     * evicts the least recently used one, so the retained set stays bounded at the previous
     * language's merged word array plus its ordinal map. The engine's template index is
     * unaffected — that has its own `indexCacheCapacity=3` ceiling (spec NFR-2).
     *
     * Confined to the adapter's single background thread (class KDoc), like every other
     * memo here, so the map needs no synchronization; the field is `val` so its reference
     * is safely published.
     */
    private val dictionaryMemos = LexiconMemo<DictMemo>(capacity = 2)

    // ── Contraction display overlay (parity with the deleted vocabulary layer) ──────
    // Every dictionary stores contractions as apostrophe-free ALIASES ("theyd", "cest")
    // because the display forms are untypeable — apostrophe is not a swipe key
    // (LayoutProjection tier-5 skips them). The overlay mirrors the old emission logic
    // (paired-first, real-word-guarded replace-vs-variant); the pure decision matrix
    // lives in [ContractionOverlay] and is unit-tested in runPureTests.
    private var contractionManager: ContractionManager? = null
    private var contractionLanguage: String? = null

    /**
     * Lazily builds/reloads the contraction mapping for [language] (decode thread only).
     *
     * The mappings are scoped to the ACTIVE DECODE LANGUAGE
     * ([ContractionManager.loadSwipeDisplayMappings] executes the policy; the rule and its
     * rationale live in [SwipeContractionPolicy]): English keeps the bundled base set, every
     * other language gets ONLY its own file. Code-switching is a bug — English morphology
     * must not bleed into a sentence the user is typing in another language, which is the
     * same call `OptimizedVocabulary` made in v1.1.88 (clears the English
     * contractions before loading the target language's) and the same call the shared
     * pipeline already makes for possessives (`SuggestionHandler.shouldAugmentPossessives`).
     *
     * Until 2026-08-16 this adapter loaded the bundled ENGLISH base for EVERY language
     * (mirroring the typing pipeline's `PreferenceUIUpdateHandler`/`KeyboardComponentGraph`
     * order), which let an English pairing keyed on a word that also exists in the active
     * language inject an English variant — a `fr` decode of `franco` also offering
     * `franco's`, whose base `francos` is not a French word.
     *
     * The manager instance is REUSED across language switches (the memo below is keyed by
     * [contractionLanguage]), so the loader must start from a cleared state on every switch
     * — it does, in both branches.
     *
     * [ContractionOverlay]'s real-word ordinal guard stays as defense in depth: it is still
     * load-bearing WITHIN a language, where a language's own file maps a key that is also
     * one of its common words (fr `la`→`l'a`, `les`→`l'es`, `ma`→`m'a`; de `im`). Those are
     * KEPT with the contraction merely appended, never substituted.
     */
    private fun contractionsFor(language: String): ContractionManager {
        val existing = contractionManager
        if (existing != null && contractionLanguage == language) return existing
        val cm = existing ?: ContractionManager(context)
        cm.loadSwipeDisplayMappings(language)
        contractionManager = cm
        contractionLanguage = language
        return cm
    }

    /**
     * Applies [ContractionOverlay] with this language's mappings + dictionary ranks, and the
     * pairing/base frequencies its paired-variant placement compares — the SAME inputs the CTC
     * adapter passes, so both engines place `shed`/`she'd`, `id`/`i'd`, `its`/`it's` alike.
     *
     * The base frequency ([pairingBaseFrequencies]) is NOT this engine's CKDT rank — a rank is
     * not on the pairing file's byte scale — but `en_enhanced.json`'s byte for the base, merged
     * with the user's words exactly as CTC merges them ([PairingBaseFrequencies]). So an `id`
     * decoded at rank 0 yields `i'd` first here too (promotion parity, 2026-09-26). Empty for
     * every non-English dictionary and for an English language pack, which then splice but
     * never promote — the same outcome CTC gives its CKDT sources.
     */
    private fun applyContractionDisplay(
        result: PredictionResult,
        language: String,
        ordinals: HashMap<String, Int>,
        pairingBaseFrequencies: Map<String, Int>,
        userPreferences: Map<String, UserJoinerPreference.Preference>,
    ): PredictionResult {
        if (result.words.isEmpty()) return result
        val cm = contractionsFor(language)
        val (words, scores) = ContractionOverlay.apply(
            words = result.words,
            scores = result.scores,
            pairedVariants = { cm.getPairedContractions(it) },
            nonPairedMapping = { cm.getNonPairedMapping(it) },
            wordOrdinal = { ordinals[it] },
            pairedVariantFrequency = { base, variant -> cm.getPairedVariantFrequency(base, variant) },
            baseFrequency = { pairingBaseFrequencies[it] },
            userPreferredForm = { userPreferences[it] },
        )
        return PredictionResult(words, scores)
    }

    /**
     * Decode a completed swipe on a background thread and deliver the engine's
     * [PredictionResult] to [onResult] ON THE MAIN THREAD. Delivers an EMPTY result when
     * the layout yields no usable geometry or no dictionary exists for [language] — the
     * caller treats that exactly like a no-prediction swipe (bar cleared by the pipeline).
     *
     * Queued in the runner's foreground slot: it supersedes an in-flight prewarm of anything
     * else than this layout, size and language, never an older decode, and every decode calls
     * back exactly once (see the class KDoc's concurrency contract), except after [shutdown].
     *
     * Must be called on the main thread (reads live view-derived state; snapshots the
     * mutable PointF trace before hopping threads).
     */
    fun decodeAsync(
        keyboard: KeyboardData,
        params: KeyboardGeometry.Params,
        frameWidthPx: Float,
        frameHeightPx: Float,
        swipePath: List<PointF>,
        timestamps: List<Long>,
        language: String,
        onResult: (PredictionResult) -> Unit,
    ) {
        // A trace whose timestamps do not cover every point is degenerate too (review
        // 2026-11-14): the snapshot below would stamp the tail at t = 0.
        if (!SwipeTraceInput.isUsableFrame(frameWidthPx, frameHeightPx) ||
            !SwipeTraceInput.isDecodable(swipePath.size, timestamps.size)
        ) {
            onResult(PredictionResult(emptyList(), emptyList()))
            return
        }
        // Snapshot the trace into pure immutable points NOW (PointF is mutable).
        val points = ArrayList<TracePoint>(swipePath.size)
        for (i in swipePath.indices) {
            val p = swipePath[i]
            points.add(TracePoint(p.x, p.y, timestamps[i])) // sizes equal: checked above
        }
        val needs = WarmUpKey(language, swipeKeysOf(keyboard), params, frameWidthPx, frameHeightPx)
        tasks.submitQueued(keepBackgroundFor = needs) {
            try {
                val mapped = geometryFor(keyboard, params, frameWidthPx, frameHeightPx)
                val memo = if (mapped != null) dictionaryFor(language) else null
                val result = if (mapped == null || memo == null) {
                    PredictionResult(emptyList(), emptyList())
                } else {
                    // Finger-occlusion compensation at ingest, in RAW view px, before the
                    // pure engine normalizes over the frame — the same shift, from the same
                    // pref and the same letter-box math, that CtcEngineAdapter applies
                    // (ARC-005: the slider is engine-agnostic, so a geometric-served cell
                    // must not silently ignore it). Off by default, and at 0 the original
                    // trace list is passed through untouched.
                    val yShift = FingerOcclusion.yShiftPx(
                        Config.globalConfig().finger_occlusion_offset,
                        letterBoxHeightPx = mapped.letterBoxHeightPx,
                        letterRowCount = mapped.letterRowCount,
                    )
                    // A split keyboard's trace without the gap; any other as it is.
                    val closed = mapped.gap?.let { closeTrace(it, points) } ?: points
                    val trace = if (yShift == 0f) closed else {
                        ArrayList<TracePoint>(closed.size).also { shifted ->
                            for (p in closed) shifted.add(TracePoint(p.x, p.y + yShift, p.tMillis))
                        }
                    }
                    applyContractionDisplay(
                        engineFor().decode(
                            GeometricSwipeRequest(
                                trace, mapped.frameWidthPx, frameHeightPx, mapped.geometry, memo.dictionary
                            )
                        ),
                        language,
                        memo.ordinals,
                        memo.pairingBaseFrequencies,
                        memo.userPreferences,
                    )
                }
                postToMain(result, onResult)
            } catch (e: InterruptedException) {
                // Interrupted by [shutdown] (a newer swipe no longer cancels this) — drop silently.
            } catch (e: Throwable) {
                // Errors included (review 2026-11-14): a StackOverflowError/OOM escaping this
                // task vanished into the executor's unread Future, so the swipe was never
                // answered and a continuous phrase waiting for it stalled. This is the last
                // engine in the chain; an empty slate is its answer to any failure.
                Log.e(TAG, "Geometric decode failed", e)
                postToMain(PredictionResult(emptyList(), emptyList()), onResult)
            }
        }
    }

    /** Posts [result] to the main thread (see the class KDoc). */
    private fun postToMain(
        result: PredictionResult,
        onResult: (PredictionResult) -> Unit,
    ) {
        mainHandler.post { onResult(result) }
    }

    /**
     * Background warm-up: builds the layout geometry, the merged dictionary, and the
     * engine's Tier-A template index so the first real swipe decodes in warm-path time.
     * Idempotent — the engine's cache makes a repeat warmUp a no-op.
     *
     * Runs in the runner's BACKGROUND slot (audit M-2): a prewarm supersedes an older prewarm
     * but never cancels an in-flight [decodeAsync]. A decode cancels THIS work only when it is for
     * another layout, size or language (the user's swipe owns the thread).
     *
     * [supersedeSameKey] false (a keyboard show): a warm-up of the same layout, geometry and
     * language still in flight is kept and this call does nothing (audit M-20, as CTC since
     * 2026-12-11). True (the lexicon or a setting changed): it is replaced, because the running
     * one may be building the previous lexicon.
     */
    fun warmUpAsync(
        keyboard: KeyboardData,
        params: KeyboardGeometry.Params,
        frameWidthPx: Float,
        frameHeightPx: Float,
        language: String,
        supersedeSameKey: Boolean = true,
    ) {
        if (!SwipeTraceInput.isUsableFrame(frameWidthPx, frameHeightPx)) return
        val warmUp = Runnable {
            try {
                val mapped = geometryFor(keyboard, params, frameWidthPx, frameHeightPx)
                    ?: return@Runnable
                val memo = dictionaryFor(language) ?: return@Runnable
                val warm = engineFor().warmUp(mapped.geometry, memo.dictionary)
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                    Log.d(
                        TAG,
                        "warmUp($language): typeable=${warm.typeableWordCount} " +
                            "(${(warm.typeableFraction * 100).toInt()}%) in ${warm.buildMillis}ms" +
                            if (warm.deadLayout) " DEAD-LAYOUT" else ""
                    )
                }
            } catch (e: InterruptedException) {
                // Superseded — fine, decode's synchronous fallback covers it.
            } catch (e: Exception) {
                Log.e(TAG, "Geometric warmUp failed", e)
            }
        }
        val key = WarmUpKey(language, swipeKeysOf(keyboard), params, frameWidthPx, frameHeightPx)
        if (supersedeSameKey) {
            tasks.submitBackground(key, warmUp)
        } else if (!tasks.submitBackgroundUnlessRunning(key, warmUp) && BuildConfig.ENABLE_VERBOSE_LOGGING) {
            Log.d(TAG, "warmUp($language): already in flight, kept")
        }
    }

    /**
     * What a [warmUpAsync] builds and a [decodeAsync] needs, for [PredictionTaskRunner]. The
     * templates follow the key positions, so another layout or size is another build.
     */
    private data class WarmUpKey(
        val language: String,
        val swipeKeys: String,
        val params: KeyboardGeometry.Params,
        val frameWidthPx: Float,
        val frameHeightPx: Float,
    )

    /** [swipeKeysOf]'s last answer. Main thread only, like its callers. */
    private var swipeKeysMemo: Pair<WeakReference<KeyboardData>, String>? = null

    /**
     * Everything of [keyboard] that [buildGeometry] reads, as text to compare. Not the instance:
     * any preference change, and another field's Enter label, makes a new [KeyboardData] of the
     * same swipe keys (`LayoutModifier`), and that must not restart a build it does not change.
     */
    private fun swipeKeysOf(keyboard: KeyboardData): String {
        swipeKeysMemo?.let { (source, keys) -> if (source.get() === keyboard) return keys }
        val keys = buildString {
            for (row in keyboard.rows) {
                append('\n').append(row.shift).append(' ').append(row.height)
                for (key in row.keys) {
                    append('|').append(key.shift).append(' ').append(key.width)
                    // A key without a centre value takes its space but is no node.
                    if (key.keys[0] == null) continue
                    for (slot in 0..LAST_CORNER_SLOT) {
                        append(',').append(key.keys.getOrNull(slot)?.let { letterLabelOf(it) } ?: "")
                    }
                }
            }
        }
        swipeKeysMemo = WeakReference(keyboard) to keys
        return keys
    }

    /** Cancels a warm-up in flight, never a decode: another engine serves the shown layout. */
    fun cancelWarmUp() = tasks.cancelBackground()

    /** Cancels in-flight work and shuts the background thread down (IME teardown). */
    fun shutdown() {
        tasks.shutdown()
        // A result posted before this would run its callback on a closed coordinator (L-13). Only
        // this adapter posts to the handler.
        mainHandler.removeCallbacksAndMessages(null)
    }

    // ═══════════════════════════ Geometry conversion ═══════════════════════════

    private fun geometryFor(
        keyboard: KeyboardData,
        params: KeyboardGeometry.Params,
        frameWidthPx: Float,
        frameHeightPx: Float,
    ): MappedGeometry? {
        geometryMemo?.let { memo ->
            if (memo.source.get() === keyboard && memo.params == params &&
                memo.frameWidthPx == frameWidthPx && memo.frameHeightPx == frameHeightPx
            ) {
                return memo.mapped
            }
        }
        val built = try {
            buildGeometry(keyboard, params, frameWidthPx, frameHeightPx)
        } catch (e: Exception) {
            Log.e(TAG, "LayoutGeometry build failed", e)
            null
        }
        geometryMemo = GeometryMemo(WeakReference(keyboard), params, frameWidthPx, frameHeightPx, built)
        return built
    }

    private fun closeTrace(gap: SplitGap, points: List<TracePoint>): List<TracePoint> {
        val n = points.size
        val closed = gap.closeTrace(
            FloatArray(n) { points[it].x }, FloatArray(n) { points[it].y }, LongArray(n) { points[it].tMillis },
        )
        return List(closed.x.size) { TracePoint(closed.x[it], closed.y[it], closed.t[it]) }
    }

    /**
     * Builds the pure geometry model from the FINAL modified layout, applying the spec's
     * key-classification rules (geometric-swipe-engine.md § Geometry & Script Abstraction):
     *  - letter node ⇔ center label is 1+ codepoints, all `Character.isLetter`;
     *  - alias-host node ⇔ non-letter center but ≥1 single-codepoint letter corner;
     *  - corner letters (slots 1-8) enter the codepoint → host-key alias table
     *    (multi-codepoint corner labels ignored in v1);
     *  - case folding per codepoint via [Locale.ROOT] lowercase.
     * `loc` resolution already happened upstream (the live KeyboardData is post
     * LayoutModifier.modify_layout), so surviving corners are real KeyValues here.
     *
     * Also measures the LETTER-KEY BOUNDING BOX in view px and the number of keyboard rows
     * its letter keys occupy — [FingerOcclusion]'s two inputs (ARC-005). Measured over the
     * same letter-node rects the geometry is built from, which is the union
     * [CtcEngineAdapter.buildMappedLayout] takes over its a–z keys, so both engines shift a
     * trace identically on any layout both can serve.
     *
     * A split keyboard is built closed ([SplitGap]), over a frame narrower by the gap: the model of
     * the keyboard in one piece.
     */
    private fun buildGeometry(
        keyboard: KeyboardData,
        params: KeyboardGeometry.Params,
        viewWidthPx: Float,
        frameHeightPx: Float,
    ): MappedGeometry? {
        val shown = KeyboardGeometry.computeKeyRects(keyboard, params)
        if (shown.isEmpty()) return null
        val gap = SplitGap.of(keyboard.split, params)
        val rects = gap?.closeKeys(shown) ?: shown
        val frameWidthPx = viewWidthPx - (gap?.width ?: 0f)

        val keys = ArrayList<SwipeKey>(rects.size)
        val chars = HashMap<Int, MutableList<Int>>()
        val aliases = HashMap<Int, Int>()
        var letterWidthSum = 0f
        var letterCount = 0
        // Letter-key bounding box in view px + the distinct rows those letters live in.
        var letterTopPx = Float.MAX_VALUE
        var letterBottomPx = -Float.MAX_VALUE
        val letterRows = HashSet<Int>(4)

        // computeKeyRects walks rows row-major, emitting one rect per key with a non-null
        // center (placeholders excluded). Recover (row, col) by walking the same order.
        var rectIdx = 0
        for ((rowIdx, row) in keyboard.rows.withIndex()) {
            var colIdx = -1
            for (key in row.keys) {
                if (key.keys[0] == null) continue
                colIdx++
                // Null: the second copy of a letter that a split keyboard has on both halves.
                val rect = rects[rectIdx++] ?: continue

                val centerLabel = letterLabelOf(rect.kv)
                val isLetterNode = centerLabel != null

                // Single-codepoint letter corners → alias table (multi-codepoint ignored, v1).
                val cornerAliases = ArrayList<Int>(2)
                for (slot in FIRST_CORNER_SLOT..LAST_CORNER_SLOT) {
                    val cornerKv = key.keys.getOrNull(slot) ?: continue
                    val cornerLabel = letterLabelOf(cornerKv) ?: continue
                    if (Character.charCount(cornerLabel.codePointAt(0)) == cornerLabel.length) {
                        cornerAliases.add(cornerLabel.codePointAt(0))
                    }
                }

                if (!isLetterNode && cornerAliases.isEmpty()) continue // not a swipe node

                val id = keys.size
                val wPx = rect.bounds.right - rect.bounds.left
                val hPx = rect.bounds.bottom - rect.bounds.top
                val wU = wPx / frameWidthPx
                keys.add(
                    SwipeKey(
                        id = id,
                        label = centerLabel ?: "",
                        cx = (rect.bounds.left + rect.bounds.right) / 2f / frameWidthPx,
                        cy = (rect.bounds.top + rect.bounds.bottom) / 2f / frameHeightPx,
                        w = wU,
                        h = hPx / frameHeightPx,
                        row = rowIdx,
                        col = colIdx,
                        isLetterNode = isLetterNode,
                    )
                )
                if (isLetterNode) {
                    letterWidthSum += wU
                    letterCount++
                    if (rect.bounds.top < letterTopPx) letterTopPx = rect.bounds.top
                    if (rect.bounds.bottom > letterBottomPx) letterBottomPx = rect.bounds.bottom
                    letterRows.add(rowIdx)
                    // chars: tier-1 (single-codepoint center) and tier-2 (multi-codepoint
                    // component fallback) entries both map each codepoint → this key.
                    var i = 0
                    while (i < centerLabel!!.length) {
                        val cp = centerLabel.codePointAt(i)
                        chars.getOrPut(cp) { ArrayList(1) }.add(id)
                        i += Character.charCount(cp)
                    }
                }
                for (cp in cornerAliases) {
                    // First host in row-major order wins (deterministic).
                    if (!aliases.containsKey(cp)) aliases[cp] = id
                }
            }
        }

        if (letterCount == 0) return null // nothing swipeable on this layout

        return MappedGeometry(
            geometry = LayoutGeometry(
                keys = keys,
                chars = chars.mapValues { (_, ids) -> ids.toIntArray() },
                aliases = aliases,
                aspect = frameWidthPx / frameHeightPx,
                meanKeyWidth = letterWidthSum / letterCount,
            ),
            letterBoxHeightPx = letterBottomPx - letterTopPx,
            letterRowCount = letterRows.size,
            gap = gap,
            frameWidthPx = frameWidthPx,
        )
    }

    /**
     * The case-folded label of [kv] iff it is an all-letter Char/String key, else null.
     * Non-printing kinds (Event, Keyevent, Modifier, …) and labels containing any
     * non-letter codepoint (digits, punctuation, Greek layout's `;`) yield null.
     */
    private fun letterLabelOf(kv: KeyValue): String? {
        val raw = when (kv.getKind()) {
            KeyValue.Kind.Char -> kv.getChar().toString()
            KeyValue.Kind.String -> kv.getString()
            else -> return null
        }
        if (raw.isEmpty()) return null
        val folded = raw.lowercase(Locale.ROOT)
        var i = 0
        while (i < folded.length) {
            val cp = folded.codePointAt(i)
            if (!Character.isLetter(cp)) return null
            i += Character.charCount(cp)
        }
        return folded
    }

    // ═══════════════════════════ Dictionary conversion ═══════════════════════════

    private fun dictionaryFor(language: String): DictMemo? {
        // TODO: this is the THIRD language-normalization in the swipe package and the only
        // one that does not strip a region subtag — `CtcLanguageSupport.normalize` and
        // `SwipeContractionPolicy.baseSubtag` (which delegates to it) both cut at `-`/`_`.
        // A region-bearing tag would therefore key this path's custom/disabled words to
        // `custom_words_fr-ca` while the CTC path uses `custom_words_fr`, silently splitting
        // one user's personal dictionary across two engines. Latent today, NOT a live bug:
        // every producer feeds a bare code (`Locale.getDefault().language`, and the
        // `pref_primary_language*` settings lists), and `DictionaryManager.setLanguage`
        // stores what it is given without normalizing. Fix by normalizing here too if a
        // region-bearing tag ever becomes reachable — do not add a fourth copy.
        val lang = language.lowercase(Locale.ROOT)
        // The same three personal-dictionary reads the CTC lexicon makes (audit L7); swipe
        // priority (2026-10-08) is part of the version, like the words themselves.
        val prefs = DirectBootAwarePreferences.get_shared_preferences(context)
        val (customJson, storedDisabled, priorityJson) = UserLexiconInputs.read(prefs, lang)
        // D2: Swiss German spelling, as in `CtcEngineAdapter.lexiconFor`: the base list is
        // respelled at read, the choice is part of the memo key, and a `straße` disabled in
        // Dictionary Manager disables the respelled `strasse` too.
        val swissSpelling = SwissSpelling.appliesTo(LanguagePrefs.germanSwissSpelling(prefs), lang)
        val disabled = SwissSpelling.foldDisabled(swissSpelling, storedDisabled)

        // ARC-081: the platform user dictionary is the SECOND user-word store, and it is
        // mutable outside this app entirely, so it has to be read here (not cached across
        // builds) and folded into the version below.
        val userDictionary = userDictionarySource(lang)

        val langpackFile = File(context.filesDir, "langpacks/$lang/dictionary.bin")
        val sourceId = if (langpackFile.isFile) {
            "langpack:${langpackFile.path}:${langpackFile.length()}:${langpackFile.lastModified()}"
        } else {
            "asset:dictionaries/${lang}_enhanced.bin"
        }
        val version = LexiconContentVersion.of(
            sourceId, customJson, disabled, userDictionary.fingerprint, priorityJson,
            SwissSpelling.lexiconVariant(swissSpelling, lang),
        )

        // The LANGUAGE is part of the memo identity, not just the content hash — the same
        // invariant `CtcEngineAdapter.lexiconFor` states: a language switch may never reuse
        // the previous language's dictionary, and reading the language explicitly (rather
        // than trusting the map key alone) keeps that legible at the hit site.
        //
        // A miss drops the stale memo before the rebuild below (memory analysis 2026-11-26, as in
        // `CtcEngineAdapter.lexiconFor`): its ordinal map and word array are not kept beside the
        // new ones, except while the template cache still holds that dictionary's index.
        dictionaryMemos.current(lang) { memo ->
            memo.dictionary.language == lang && memo.dictionary.version == version
        }?.let { return it }

        // Only the shipped (or pack) list is respelled; the user's words are merged below.
        val respell: ((List<String>) -> List<String>)? =
            if (swissSpelling) SwissSpelling::foldWords else null
        val base = try {
            if (langpackFile.isFile) {
                langpackFile.inputStream().use { CkdtDictionaryReader.read(it, lang, version, respell) }
            } else {
                context.assets.open("dictionaries/${lang}_enhanced.bin")
                    .use { CkdtDictionaryReader.read(it, lang, version, respell) }
            }
        } catch (e: InterruptedException) {
            // A cancellation (the CKDT reader checks the worker's interrupt flag), not a
            // missing dictionary: rethrow, as CtcEngineAdapter.lexiconFor does (review
            // 2026-11-14). Caught below, it was logged as "no dictionary source" and dropped
            // this language's memo slot, so the next swipe re-read the whole file.
            throw e
        } catch (e: Exception) {
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                Log.d(TAG, "No geometric dictionary source for '$lang': ${e.javaClass.simpleName}")
            }
            // Only THIS language's slot is empty (the miss above emptied it): the other slot may
            // still hold a perfectly good dictionary for the language the user toggles back to.
            return null
        }

        val userWords = userWordsOf(customJson, lang, userDictionary)
        // Raised personal-dictionary words carry an S(w) bonus on the merged dictionary
        // ([UserSwipePriorityBonus]); none raised → no bonus array, the pre-priority merge.
        val bonusByWord = UserSwipePriorityBonus.geometricBonusByWord(
            userWords, SwipePriority.parseMap(priorityJson)
        )
        // TODO: Saga r21 case 10 (2026-11-26) is fixed for CTC only. A disabled paired key (`well`)
        //  leaves this dictionary with its contraction (`we'll`), as it always has here. Keep it
        //  through `DisabledPairedSurfaces` (pass `disabled` minus the kept words to the merge),
        //  filter the slate after the overlay as `CtcSlateAssembly` does, and pass the overlay
        //  `isExcludedBase`. The current behaviour is pinned by GeoDisabledPairedKeyTest (test-gap
        //  audit 2026-11-28 item 9: three coordinated changes, left for 2.1); its second assertion
        //  flips when this lands.
        val merged = GeometricUserWordMerge.merge(base, userWords, disabled, lang, version, bonusByWord)
        // Lowercase word → ordinal rank, for ContractionOverlay's real-word guard. First
        // occurrence wins (ties can only come from case-variant duplicates).
        val ordinals = HashMap<String, Int>(merged.size * 2)
        for (i in 0 until merged.size) {
            // `containsKey` + set is a first-wins insert (single-threaded build, so no
            // atomicity is lost). The *default* `Map#putIfAbsent` (API 24) was avoided
            // while `minSdk` was 21; legal since ARC-113 raised the floor to 24 —
            // this spelling is retained as-is, behavior-identical.
            val key = merged.word(i).lowercase(Locale.ROOT)
            if (!ordinals.containsKey(key)) ordinals[key] = i
        }
        // Promotion parity with CTC — the bundled English dictionary only. An English language
        // pack is a different lexicon, so the JSON's bytes would not describe it; CTC likewise
        // compares only against its EN_JSON source.
        val pairingBaseFrequencies =
            if (lang == SwipeContractionPolicy.ENGLISH && !langpackFile.isFile) {
                enPairingBaseFrequencies(language, userWords, disabled)
            } else {
                emptyMap()
            }
        // Decoded words here are canonical dictionary forms, so the surface key is the user
        // word minus its joiners with accents kept ([UserJoinerPreference.joinerFree]).
        val userPreferences = UserJoinerPreference.build(
            userWords, UserJoinerPreference::joinerFree, { ordinals.containsKey(it) }
        )
        val built = DictMemo(merged, ordinals, pairingBaseFrequencies, userPreferences)
        dictionaryMemos[lang] = built
        return built
    }

    /**
     * `en_enhanced.json`'s byte frequency for every paired-contraction base with a known
     * pairing frequency, merged with [userWords] minus [disabled] exactly as the CTC lexicon
     * does — see [PairingBaseFrequencies] for why the CKDT rank this engine decodes with cannot
     * serve. Reads the same asset the CTC en lexicon is built from
     * ([CtcLanguageSupport.assetFor]), once per dictionary-memo version; retains only the
     * ~1.8k-entry result.
     *
     * Any failure degrades to an empty map — the overlay then splices without promoting, the
     * pre-parity behaviour — rather than failing the dictionary build the decode depends on.
     */
    private fun enPairingBaseFrequencies(
        language: String,
        userWords: List<Pair<String, Int>>,
        disabled: Set<String>,
    ): Map<String, Int> {
        val asset = CtcLanguageSupport.assetFor(SwipeContractionPolicy.ENGLISH) ?: return emptyMap()
        return try {
            // Streamed (Fable review 2026-11-26), like the CTC lexicon: the 1.75 MiB asset is
            // never decoded whole into a String; the reader holds one key at a time.
            val base = context.assets.open(asset).use { input ->
                CtcEnLexiconJson.readPairs(input) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException("Dictionary load cancelled")
                }
            }
            PairingBaseFrequencies.fromEnLexicon(
                base, userWords, disabled, contractionsFor(language).getPairedFrequencyBases()
            )
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "No pairing base frequencies for '$language' — promotion disabled", e)
            emptyMap()
        }
    }

    /**
     * The user-word list overlaid on the CKDT base. The Android half only: parse the
     * custom-words JSON and combine it with the platform provider snapshot (ARC-081); the
     * ordering and filtering policy lives in the pure [GeometricUserWordMerge], which is where
     * its rationale and its unit tests are. The same list feeds [enPairingBaseFrequencies].
     */
    private fun userWordsOf(
        customJson: String,
        language: String,
        userDictionary: UserDictionarySnapshot,
    ): List<Pair<String, Int>> {
        val custom = ArrayList<Pair<String, Int>>()
        if (customJson != "{}") {
            try {
                val obj = PrivateJson.parse(customJson)
                val it = obj.keys()
                while (it.hasNext()) {
                    val word = it.next()
                    if (word.isNotBlank()) custom.add(word to obj.optInt(word, 1000))
                }
            } catch (e: Exception) {
                Log.w(TAG, "Malformed custom-words JSON for '$language' — ignoring", e)
            }
        }
        return UserDictionarySnapshot.mergeWithCustom(custom, userDictionary)
    }
}
