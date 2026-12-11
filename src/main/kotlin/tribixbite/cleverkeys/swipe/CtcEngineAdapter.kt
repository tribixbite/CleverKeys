package tribixbite.cleverkeys.swipe

import ai.onnxruntime.OrtEnvironment
import android.content.Context
import android.graphics.PointF
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import tribixbite.cleverkeys.BuildConfig
import tribixbite.cleverkeys.Config
import tribixbite.cleverkeys.ContractionManager
import tribixbite.cleverkeys.Defaults
import tribixbite.cleverkeys.DirectBootAwarePreferences
import tribixbite.cleverkeys.LanguagePrefs
import tribixbite.cleverkeys.SwissSpelling
import tribixbite.cleverkeys.KeyValue
import tribixbite.cleverkeys.KeyboardData
import tribixbite.cleverkeys.MemoryProbe
import tribixbite.cleverkeys.LanguagePreferenceKeys
import tribixbite.cleverkeys.PredictionResult
import tribixbite.cleverkeys.PredictionTaskRunner
import tribixbite.cleverkeys.SettingsRanges
import tribixbite.cleverkeys.SwipePriority
import tribixbite.cleverkeys.UserDictionaryWords
import tribixbite.cleverkeys.a11y.KeyboardGeometry
import tribixbite.cleverkeys.onnx.ModelLoader
import tribixbite.cleverkeys.swipe.ctc.CtcAlternateForm
import tribixbite.cleverkeys.swipe.ctc.CtcAzProjection
import tribixbite.cleverkeys.swipe.ctc.CtcBeamDecoder
import tribixbite.cleverkeys.swipe.ctc.CtcCandidate
import tribixbite.cleverkeys.swipe.ctc.CtcCkdtLexicon
import tribixbite.cleverkeys.swipe.ctc.CtcContractionKeys
import tribixbite.cleverkeys.swipe.ctc.CtcDecodedSlate
import tribixbite.cleverkeys.swipe.ctc.CtcEnLexiconJson
import tribixbite.cleverkeys.swipe.ctc.CtcFeaturizer
import tribixbite.cleverkeys.swipe.ctc.CtcFuzzyRescue
import tribixbite.cleverkeys.swipe.ctc.CtcImportedPackSupport
import tribixbite.cleverkeys.swipe.ctc.CtcLanguageSupport
import tribixbite.cleverkeys.swipe.ctc.CtcLayout
import tribixbite.cleverkeys.swipe.ctc.CtcPackModel
import tribixbite.cleverkeys.swipe.ctc.CtcPriorityBonus
import tribixbite.cleverkeys.swipe.ctc.CtcLexiconMerge
import tribixbite.cleverkeys.swipe.ctc.CtcLexiconTrie
import tribixbite.cleverkeys.swipe.ctc.CtcScoringParams
import tribixbite.cleverkeys.swipe.ctc.CtcScriptProjection
import tribixbite.cleverkeys.swipe.ctc.CtcScriptSupport
import tribixbite.cleverkeys.swipe.ctc.CtcSlateAssembly
import tribixbite.cleverkeys.swipe.ctc.CtcSurfaceForms
import tribixbite.cleverkeys.swipe.ctc.CtcUserWords
import tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * G5 — the impurity boundary between the Android IME and the pure-JVM CTC swipe
 * engine (`swipe.ctc`, spec `docs/specs/ctc-swipe-engine.md`). Mirrors
 * [GeometricEngineAdapter]'s duties for the `ctc` value of `swipe_engine_mode`:
 *
 *  1. [KeyboardData] → [CtcLayout] via [KeyboardGeometry.computeKeyRects]: the ACTIVE
 *     LANGUAGE'S alphabet keys' centers ([CtcScriptSupport] — a–z for the Latin family,
 *     a per-script codepoint-sorted string otherwise), normalized over the LETTER-KEY
 *     BOUNDING BOX (the model's [0,1] frame — the shipped encoder was trained on paths
 *     normalized over the letter area with centers passed as `layout_keys`, NOT on FUTO's
 *     4/3-aspect device frame; do not use [CtcFeaturizer.normalizeRawY] here).
 *     Memoized per immutable KeyboardData instance + frame + params + ALPHABET.
 *  2. `PointF` trace → normalized double arrays under the SAME letter-box affine.
 *  3. Dictionary → [CtcLexiconTrie], PER LANGUAGE ([CtcLanguageSupport]): en reads the
 *     bundled `dictionaries/en_enhanced.json` ({word: freq} on the AOSP-like 134..255
 *     scale the tuned λ=4.0 expects — spec NFR-4), a–z-STRIPPED (`don't`→`dont`);
 *     every other served language (fr/de/es and the provisional it/pt/sv) reads the
 *     bundled CKDT `dictionaries/<lang>_enhanced.bin` via the
 *     geometric engine's [CkdtDictionaryReader] at `freq = max(1, 255 − rank)`
 *     ([CtcCkdtLexicon]) and project it onto a–z ([CtcAzProjection]), keeping the
 *     canonical accented form for display. Both merge the language's USER WORDS — the
 *     `custom_words_<lang>` preference AND the platform `UserDictionary.Words` provider rows
 *     for that language (ARC-081; the preference wins a collision, see
 *     [UserDictionarySnapshot.mergeWithCustom]) — each freq clamped 1..255 with user words
 *     overriding disabled, minus its disabled words. Until 2026-08-29 only the preference was
 *     read, so a word added to the SYSTEM user dictionary completed on tap and could never be
 *     swiped. [LexiconContentVersion] `version` (plus the language) keys the memo, and the
 *     provider snapshot's fingerprint is one of its inputs, so any user-dictionary mutation
 *     rebuilds the trie without this class doing ContentObserver plumbing — re-warmed in the
 *     background by `SwipeRewarmScheduler` (ARC-082) instead of by the next swipe.
 *  4. ONNX session via the existing [ModelLoader] (XNNPACK-first,
 *     `onnx_xnnpack_threads` pref), built lazily on the decode thread, ONE PER MODEL ASSET
 *     ([modelAssetFor] — the Latin encoder plus any wired per-script graph);
 *     [warmUpAsync] front-loads session + trie + layout on layout/language switch. Since
 *     2026-09-10 a SCRIPT language's encoder comes out of its language pack rather than the
 *     APK — hash-pinned to the artifact the APK used to ship
 *     ([tribixbite.cleverkeys.swipe.ctc.CtcPackModel]), so the pack moved the bytes without
 *     giving ORT anything new to parse. The Latin encoder is still an asset.
 *  5. DISPLAY mapping of the a–z slate, before the shared pipeline: canonical accents
 *     ("cafe"→"café", CKDT languages) then contraction aliases ("dont"→"don't") via
 *     [ContractionOverlay] + the merged-lexicon frequency ordinals, mirroring
 *     [GeometricEngineAdapter]'s `applyContractionDisplay` (paired-first,
 *     real-word-ordinal-guarded).
 *
 * ## Concurrency contract (mirrors [GeometricEngineAdapter]'s WP9-audit-M-2 shape)
 *
 * All engine-side state (the ONNX session, the layout/trie/decoder memos, the
 * [ContractionManager]) is confined
 * to the single background thread of [tasks], so none of it needs synchronization:
 *
 *  - [decodeAsync] submits in the runner's FOREGROUND slot: a new swipe cancels the
 *    previous swipe's decode (last-swipe-wins) and any in-flight prewarm.
 *  - [warmUpAsync] submits in the BACKGROUND slot: a prewarm supersedes an older
 *    prewarm but NEVER cancels a decode (the `onStartInputView` prewarm must not be
 *    able to silently drop a swipe on a same-field restart).
 *
 * Result delivery is guarded by a monotonic decode generation rather than the
 * worker's interrupt flag: only the newest decode may post to the main thread, so a
 * superseded decode can never deliver stale suggestions even if its cancellation
 * interrupt is missed.
 *
 * Scores are engine-relative (softmax over final scores × 1000) — never compared
 * across engines (router KDoc contract).
 */
class CtcEngineAdapter(
    private val context: Context,
    /**
     * ARC-081 seam: the platform user-dictionary rows for a language. Injectable so a harness
     * can drive the merge with a fixed snapshot instead of whatever the device's real personal
     * dictionary happens to hold. Reads a ContentProvider, so it runs on the decode thread with
     * the rest of the lexicon load.
     */
    private val userDictionarySource: (String) -> UserDictionarySnapshot =
        { language -> UserDictionaryWords.snapshot(context, language) },
) {

    init {
        // Dynamic membership needs a device-side resolver behind the pure table
        // (CtcImportedPackSupport). Binding here as well as in CleverKeysService/SettingsActivity
        // covers the one caller that has neither: an instrumented test that constructs an adapter
        // directly. Idempotent. Pinned by CoreImeHygieneDriftTest.
        CtcInstalledPacks.bind(context)
    }

    companion object {
        private const val TAG = "CtcEngineAdapter"

        /**
         * Shipped CTC emission encoder for the LATIN family (CleverKeys-ML ctc/,
         * `phaseM_kd_fresh_w1` fp16w). Layout-agnostic — key geometry is a model input — so it
         * serves every a–z-complete Latin layout in every served language.
         *
         * It is no longer the only encoder in the APK: a language with a [CtcScriptSupport] row
         * loads that row's per-script graph instead. Resolve through [modelAssetFor], never by
         * reading this constant directly, or a script language silently decodes against the
         * Latin emission head.
         */
        const val MODEL_ASSET = "models/ctc_swipe_encoder.onnx"

        /**
         * The ONNX encoder asset [language] decodes against — this row's per-script graph when
         * one is wired, [MODEL_ASSET] otherwise.
         *
         * All six script graphs are 589,406 B and byte-size-identical to each other, so file
         * size can never discriminate them; only the sha256 recorded in each golden fixture can,
         * which is what `CtcParityTest` asserts per row.
         */
        fun modelAssetFor(language: String?): String =
            CtcScriptSupport.modelAssetFor(language, MODEL_ASSET)

        /**
         * True when the CTC engine serves [language] — the membership lives in
         * [CtcLanguageSupport.sourceFor]: the static table (en, the 2026-08-15 validated
         * additions fr/de/es, the 2026-08-18 provisional it/pt/sv, and ru since 2026-08-29)
         * PLUS, since 2026-08-29, any imported Latin language pack this device has measured as
         * a–z-typeable ([tribixbite.cleverkeys.swipe.ctc.CtcImportedPackSupport]). Never
         * hard-code the list here.
         *
         * **Not a constant any more.** It can flip from false to true for one language when a
         * pack is imported or when its background measurement lands, so callers must READ it at
         * the moment they need it rather than caching it at construction. It only ever moves in
         * the widening direction for a given pack file, and both `performCtcSwipeTyping` and the
         * prewarm already re-read it per swipe.
         *
         * [decodeAsync]/[warmUpAsync] gate on this as defense-in-depth; the PRIMARY gate
         * is upstream — `InputCoordinator.performCtcSwipeTyping` reads the active language
         * BEFORE dispatch and falls through to the geometric engine for an unserved one
         * (audit M1: ctc mode must never offer less coverage than geometric).
         */
        fun supportsLanguage(language: String?): Boolean = CtcLanguageSupport.isSupported(language)

        /**
         * `custom_words_<lang>` JSON → (word, stored frequency) pairs in file order. A non-integer
         * value reads as 1000 (saturates to the scale top in [CtcLexiconMerge]); malformed JSON
         * reads as no custom words (the JSONObject constructor is the only throwing step), logged,
         * never a failed decode.
         */
        internal fun customWordPairs(customJson: String, lang: String): List<Pair<String, Int>> {
            val customPairs = ArrayList<Pair<String, Int>>()
            if (customJson == "{}") return customPairs
            try {
                val obj = JSONObject(customJson)
                val it = obj.keys()
                while (it.hasNext()) {
                    val word = it.next()
                    customPairs.add(word to obj.optInt(word, 1000))
                }
            } catch (e: Exception) {
                Log.w(TAG, "Malformed custom-words JSON for '$lang' — ignoring", e)
            }
            return customPairs
        }

        /**
         * Emission-column alphabet for [language] — a–z for the Latin family, the per-script
         * codepoint-sorted string for a script language ([CtcScriptSupport]).
         *
         * **This array's ORDER is the model's emission slot order.** A permutation does not
         * throw; it silently permutes every decode, because `keyEmbed` is a function of the key
         * centre and never of the slot index. See [CtcScriptSupport]'s KDoc.
         */
        private fun alphabetFor(language: String?): CharArray =
            CtcScriptSupport.alphabetFor(language)

        /**
         * Slate size handed to the suggestion pipeline. The bar renders ~5 and the
         * pipeline augments possessives; contraction DISPLAY mapping happens in this
         * adapter ([applyContractionDisplay] — the pipeline does NOT map aliases, see
         * audit H1); beyond 8 the tail is noise. Candidates are free at decode time
         * (topK only truncates the final sort).
         */
        private const val TOP_K = 8

        /**
         * Audit L5: ONNX-session load failures retry up to this many times (a cold-boot
         * transient — e.g. a low-memory kill mid-extract — must not permanently disable
         * ctc for the IME's whole lifetime) before latching off for the session.
         */
        private const val MAX_MODEL_LOAD_ATTEMPTS = 3

        /**
         * How many ONNX sessions may be live at once. Two: the primary and secondary languages
         * can now resolve to DIFFERENT encoders (a Latin secondary alongside a script primary),
         * and both are needed for one dual-language decode. A third would only appear on a
         * language switch, which is exactly when the oldest should be released — an ORT session
         * is ~3 MB of native memory.
         */
        private const val MAX_LIVE_SESSIONS = 2

        /**
         * How long [shutdown] waits for the decode thread before giving up and leaking the ORT
         * session. Runs on the MAIN thread during IME teardown, so it must stay well inside any
         * ANR budget; a decode still running after this is already anomalous, and leaking beats
         * closing a session out from under a live native call.
         */
        private const val SHUTDOWN_AWAIT_MS = 250L
    }

    // Anything a task lets escape is logged rather than lost in an unread Future (review
    // 2026-11-14); a decode Error is answered by CtcDecodeDelivery's fallback route.
    private val tasks = PredictionTaskRunner(onTaskError = { Log.e(TAG, "CTC task failed", it) })
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ortEnvironment = OrtEnvironment.getEnvironment()

    /**
     * Monotonic decode counter — see the class KDoc. Incremented on the main thread by
     * every [decodeAsync]; a decode may only deliver while it holds the newest value.
     */
    private val decodeGeneration = AtomicLong(0)

    // ── ONNX emission models, ONE PER ASSET (decode thread only) ────────────────
    //
    // Was a single session + a single latch. Per-language model assets make both per-asset:
    // a script graph that fails to load must not disable CTC for English, which a global
    // latch would do (guide §2 flags exactly this — gate 4 is a single global latch and
    // "per-language assets need per-language failure semantics").
    //
    // Bounded: at most the primary and secondary languages' assets are live, and the two Latin
    // languages share one. Eviction closes the session it drops, on the decode thread that owns
    // it.
    private val emissionModels = object : LinkedHashMap<String, OnnxCtcEmissionModel>(2, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, OnnxCtcEmissionModel>?
        ): Boolean {
            if (size <= MAX_LIVE_SESSIONS) return false
            eldest?.value?.close()
            return true
        }
    }

    /** Failed load attempts so far, per asset (audit L5: bounded retry, then latch). */
    private val modelLoadAttempts = HashMap<String, Int>()

    /**
     * The model SOURCE the entries in [modelLoadAttempts]/[deadModelAssets] were counted
     * against, per asset — `absent` when nothing is installed, `<length>:<mtime>` otherwise.
     *
     * Needed since the six script encoders became pack-delivered (2026-09-10). A pack is
     * mutable on disk, so a user upgrading from a model-less pack fails three loads, latches,
     * and then imports the pack that WOULD work. Without this the latch would hold for the rest
     * of the IME process's life — swipe silently on geometric, nothing on screen to explain it,
     * and no user action able to fix it short of a reboot. Keying the failure to the bytes that
     * produced it means a re-import retries exactly once more, which is the same invalidation
     * event the lexicon memo already keys on ([CtcImportedPackSupport.packFingerprint]).
     *
     * Written on the decode thread, read on the MAIN thread by [isModelPermanentlyUnavailable],
     * hence concurrent.
     */
    private val modelSourceIds = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * Cheap identity (`stat`, no read) of the pack file that would supply [language]'s encoder —
     * `absent` for a Latin language, which pins no model and therefore can never be served one
     * by a pack. Same cost class as [hasLexiconSource], which the dispatcher already calls
     * beside this.
     */
    private fun modelSourceId(language: String?): String =
        CtcPackModel.sourceFingerprint(CtcPackModel.packModelFile(context.filesDir, language))

    /** Test census; call only after a decode callback, when the owned worker is idle. */
    internal fun liveModelAssetsForTest(): List<String> = emissionModels.keys.toList()

    /**
     * Assets whose ONNX session has permanently failed to load for this adapter
     * ([MAX_MODEL_LOAD_ATTEMPTS] exhausted).
     *
     * Written on the decode thread by [modelOrNull], read on the MAIN thread by the dispatcher,
     * so it is a synchronized set rather than a plain one.
     *
     * **The dispatcher MUST consult this before routing a swipe here.** Without a session the
     * decode can only produce an empty slate, and an empty slate is indistinguishable from "no
     * candidates" by the time it reaches the shared pipeline: the bar simply clears and swipe
     * appears to stop working, with no error surfaced and nothing for the user to act on.
     *
     * This became the app's only path to *no engine at all* on 2026-08-18. Before then the
     * default was `neural`, so a CTC load failure hit only opt-in users and a second ML engine
     * existed to land on. Now `ctc` is the default (`Config.SWIPE_ENGINE_MODE`), `Mode.fromPref`
     * funnels every unrecognised value here, and neural is deleted — while the language, layout
     * and router gates all hand off to geometric. Falling through to geometric on a dead session
     * keeps the same coverage promise those three gates already make.
     */
    private val deadModelAssets: MutableSet<String> = java.util.Collections.synchronizedSet(HashSet())

    /**
     * See [deadModelAssets]. Safe to call from the main thread; cheap enough for the
     * dispatch path (a set membership test plus one `stat`, on at most two entries).
     *
     * Per LANGUAGE, because per-language model assets mean a dead Cyrillic graph must not stop
     * an English swipe from decoding.
     *
     * A latch is only honoured while the model SOURCE is still the one that failed
     * ([modelSourceIds]): importing a different language pack replaces the bytes, and a failure
     * against bytes the device no longer has says nothing about the ones it now does.
     */
    fun isModelPermanentlyUnavailable(language: String?): Boolean =
        modelAssetFor(language) in deadModelAssets &&
            modelSourceIds[modelAssetFor(language)] == modelSourceId(language)

    private fun modelOrNull(language: String?): OnnxCtcEmissionModel? {
        val asset = modelAssetFor(language)
        emissionModels[asset]?.let { return it }
        // A pack import/re-import replaces the model bytes, so the previous failures were about
        // a file this device no longer has. Retry from scratch rather than staying latched.
        val sourceId = modelSourceId(language)
        if (modelSourceIds.put(asset, sourceId) != sourceId) {
            modelLoadAttempts.remove(asset)
            deadModelAssets.remove(asset)
        }
        // L5: bounded retry — each failed attempt is logged; after the budget is
        // exhausted the failure latches for the session (no per-swipe retry storm).
        val attempts = modelLoadAttempts[asset] ?: 0
        if (attempts >= MAX_MODEL_LOAD_ATTEMPTS) return null
        return try {
            val threads = try {
                Config.globalConfig().onnx_xnnpack_threads
            } catch (e: Exception) {
                Defaults.ONNX_XNNPACK_THREADS
            }.coerceIn(SettingsRanges.ONNX_XNNPACK_THREADS)
            // Resolution order: the language pack's own hash-verified encoder first, the APK
            // asset second. The six script graphs are pack-delivered and have no asset to fall
            // back to; the Latin encoder is an asset and pins nothing, so it never takes the
            // first branch. Verified BYTES (not a path) go to ORT — see CtcPackModel.
            val packModel = CtcPackModel.verifiedPackModel(context.filesDir, language)
            if (packModel == null) {
                // A pinned language has no APK asset to fall back to; say what is wrong with
                // its PACK file instead of letting the asset open fail and blame a file that
                // was removed on purpose (review 2026-11-14). Counted as a load attempt.
                CtcPackModel.refusalFor(context.filesDir, language)?.let { reason ->
                    throw IllegalStateException("CTC encoder for '$language' unavailable: $reason")
                }
            }
            val loader = ModelLoader(context, ortEnvironment)
            val loaded = if (packModel != null) {
                loader.loadModel(packModel, "CtcEncoder", true, threads)
            } else {
                loader.loadModel(asset, "CtcEncoder", true, threads)
            }
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                Log.d(TAG, "CTC encoder loaded: $asset (${loaded.executionProvider}, " +
                    "${loaded.modelSizeBytes} B, " +
                    "${if (packModel != null) "langpack" else "apk asset"})")
            }
            OnnxCtcEmissionModel(ortEnvironment, loaded.session).also { emissionModels[asset] = it }
        } catch (e: Exception) {
            val failed = attempts + 1
            modelLoadAttempts[asset] = failed
            val latched = failed >= MAX_MODEL_LOAD_ATTEMPTS
            if (latched) deadModelAssets.add(asset)
            Log.e(
                TAG,
                "CTC encoder load failed for $asset " +
                    "(attempt $failed/$MAX_MODEL_LOAD_ATTEMPTS)" +
                    // The previous wording claimed the mode had been switched off. Nothing did
                    // that — the decode simply returned an empty slate and the bar cleared, so
                    // readers went looking for a mode change that never happened. Say what the
                    // code now actually does.
                    if (latched) " — falling through to the geometric engine for this session"
                    else " — will retry",
                e
            )
            null
        }
    }

    // ── Layout memo (per immutable KeyboardData + frame + params + ALPHABET) ────

    /** [CtcLayout] plus the letter-box affine mapping view px → the model frame. */
    private class MappedLayout(
        val layout: CtcLayout,
        val padded: CtcFeaturizer.PaddedLayout,
        val originX: Float, val originY: Float,   // letter-box top-left, view px
        val invW: Float, val invH: Float,         // 1 / letter-box extent
        /**
         * Distinct keyboard rows the alphabet's keys occupy, counted from the built layout
         * rather than assumed. Feeds [FingerOcclusion]'s percent-of-one-key-row math; three for
         * every shipped a–z Latin layout AND for the ЙЦУКЕН/Greek boards, but reading it off the
         * geometry is what stops the constant being a Latin assumption baked into a
         * multi-script adapter. Inert at the shipped default offset of 0.
         */
        val letterRowCount: Int,
    )

    private class LayoutMemo(
        val source: WeakReference<KeyboardData>,
        val params: KeyboardGeometry.Params,
        val frameWidthPx: Float,
        val frameHeightPx: Float,
        /**
         * The alphabet the memoized layout was built over. Part of the memo IDENTITY: the same
         * `KeyboardData` at the same frame yields a DIFFERENT `CtcLayout` per alphabet, so
         * without this a language switch on one board would reuse the previous script's key
         * mapping — a silent, total decode corruption rather than a visible failure.
         */
        val alphabet: String,
        val mapped: MappedLayout?,
    )

    @Volatile
    private var layoutMemo: LayoutMemo? = null

    private fun layoutFor(
        keyboard: KeyboardData,
        params: KeyboardGeometry.Params,
        frameWidthPx: Float,
        frameHeightPx: Float,
        language: String?,
    ): MappedLayout? {
        val alphabet = alphabetFor(language)
        val alphabetKey = String(alphabet)
        layoutMemo?.let { memo ->
            if (memo.source.get() === keyboard && memo.params == params &&
                memo.frameWidthPx == frameWidthPx && memo.frameHeightPx == frameHeightPx &&
                memo.alphabet == alphabetKey
            ) {
                return memo.mapped
            }
        }
        val built = try {
            buildMappedLayout(keyboard, params, alphabet, aliasProjectionFor(language))
        } catch (e: Exception) {
            Log.e(TAG, "CtcLayout build failed", e)
            null
        }
        layoutMemo =
            LayoutMemo(WeakReference(keyboard), params, frameWidthPx, frameHeightPx, alphabetKey, built)
        return built
    }

    /**
     * True when this adapter can actually decode [language] on [keyboard] — i.e. the layout
     * exposes every letter of that language's emission alphabet as a CENTRE key value, so
     * [buildMappedLayout] yields a `CtcLayout`.
     *
     * The router's gate is layout-METADATA only (the `script` attribute, widened 2026-08-15 so
     * Dvorak/Colemak reach the layout-agnostic encoder and again for the wired scripts). A layout
     * can still be missing a letter — a custom/partial Latin layout, or a Cyrillic board that is
     * not the one the ru model's alphabet was drawn from — and for those the caller MUST fall
     * through to the geometric engine rather than dispatch here, or the user gets a dead
     * suggestion bar where they previously had working geometric swipe. Callers:
     * `InputCoordinator.performCtcSwipeTyping` (dispatch) and the prewarm switch.
     *
     * **[language] is required, not optional.** The alphabet is per language, so "can this
     * board be decoded" has no language-free answer: `cyrl_jcuken_ru` supports ru and not en,
     * `latn_qwerty_us` the reverse.
     *
     * Cheap: it reuses the same [layoutFor] memo the decode path fills, so a check
     * immediately followed by a decode costs one geometry build, not two. Safe to call from
     * the main thread (the underlying build is pure geometry — no ONNX, no dictionary I/O).
     */
    fun supportsLayout(
        keyboard: KeyboardData,
        params: KeyboardGeometry.Params,
        frameWidthPx: Float,
        frameHeightPx: Float,
        language: String?,
    ): Boolean {
        if (frameWidthPx <= 0f || frameHeightPx <= 0f) return false
        return layoutFor(keyboard, params, frameWidthPx, frameHeightPx, language) != null
    }

    // Centre-letter extraction lives in [KeyLetter.centreLetterOf] — the ONE implementation
    // shared with the settings card's fallback predicate (`SwipeEngineFallback`), so the card
    // can never disagree with this gate about which keys count. Pinned by
    // SwipeEngineFallbackTest's one-implementation scan.

    /**
     * The projection that turns an accented centre key into an alias of its base letter
     * ([CtcMappedLayoutBuilder]): the Latin family's a–z projection. Script languages build no
     * aliases — their alphabets were drawn from their own boards, and no script board has been
     * measured with alias slots.
     */
    private fun aliasProjectionFor(language: String?): ((String) -> String?)? =
        if (CtcScriptSupport.wiringFor(language) == null) CtcAzProjection::project else null

    /**
     * Builds the [CtcLayout] over [alphabet] from the final modified layout, or null when any
     * of its letters is missing from the board ([CtcMappedLayoutBuilder]). First occurrence of
     * a letter wins (deterministic row-major order). With [aliasProjection], accented centre
     * keys (bépo `é`, QWERTZ `ü`) become alias slots folded into their base letter, and their
     * rects join the normalization box; a board without such keys builds exactly the a–z
     * layout and frame it did before (`CtcParityTest`'s featurizer cases pin that frame;
     * `app_layout.py` reproduces `computeKeyRects` + this mapping from the app's own XML).
     */
    private fun buildMappedLayout(
        keyboard: KeyboardData,
        params: KeyboardGeometry.Params,
        alphabet: CharArray,
        aliasProjection: ((String) -> String?)?,
    ): MappedLayout? {
        val built = CtcMappedLayoutBuilder.build(
            KeyboardGeometry.computeKeyRects(keyboard, params), alphabet, aliasProjection
        ) ?: return null
        return MappedLayout(
            built.layout, CtcFeaturizer.buildPaddedLayout(built.layout),
            built.originX, built.originY, built.invW, built.invH, built.letterRowCount,
        )
    }

    // ── Lexicon trie memo (per language + user-dictionary content version) ─────

    /**
     * The merged lexicon trie for ONE language, plus the two overlay tables the decode
     * results are rewritten through:
     *
     *  - [ordinals] — lowercase word → frequency-ordinal rank, feeding
     *    [ContractionOverlay]'s real-word guard exactly like [GeometricEngineAdapter]'s
     *    `DictMemo.ordinals` (see [CtcLexiconMerge.ordinals] for the threshold-separation
     *    numbers on the shipped en asset);
     *  - [display] — a–z surface → canonical accented form, EMPTY for the en JSON source
     *    and populated for CKDT sources ([CtcAzProjection.projectLexicon]);
     *  - [pairingBaseFrequencies] — paired-contraction base → its lexicon frequency, feeding
     *    [ContractionOverlay]'s "variant ahead of base" comparison. Populated ONLY for the
     *    en JSON source, whose 134..255 scale is the one `contraction_pairings.json`'s
     *    `frequency` field is on; EMPTY for CKDT (`255 − rank`, not comparable — and those
     *    languages' pairs files carry no frequency anyway). Restricted to the ~1.7k bases
     *    with a known pairing frequency, so it costs nothing next to [ordinals].
     *  - [userPreferences] — decoded surface → the joiner user word (`she'd`, `l'une`,
     *    `co-op`) the user wants shown for it ([UserJoinerPreference]); empty for a user with
     *    no apostrophe/hyphen words, which is nearly everyone.
     *  - [priority] — decoded surface → the final-score bonus of a personal-dictionary word the
     *    user raised for swiping ([UserSwipePriorityBonus]); [CtcPriorityBonus.NONE] for a user
     *    who raised nothing, which keeps the decode byte-identical to the pre-priority one.
     *  - [userWords] — the disabled words the slate must never show and the user words' stored
     *    frequencies ([CtcUserWords]), from the same inputs as the merge; read by
     *    [CtcSlateAssembly] (Note10+ r20 F1/F3, 2026-11-26).
     *
     * [language] is part of the memo IDENTITY, not just the content hash: a language
     * switch must never reuse the previous language's trie (the content hash alone would
     * be a very unlikely but silent way to do so, and reading it as identity makes the
     * invariant explicit).
     */
    private class TrieMemo(
        val language: String,
        val trie: CtcLexiconTrie,
        val ordinals: HashMap<String, Int>,
        val display: Map<String, String>,
        /** Surface → its other canonical forms ([CtcSurfaceForms]); empty for the en JSON source. */
        val alternates: Map<String, Array<CtcAlternateForm>>,
        val fuzzyRescue: CtcFuzzyRescue,
        val version: Long,
        val pairingBaseFrequencies: Map<String, Int>,
        val userPreferences: Map<String, UserJoinerPreference.Preference>,
        val priority: CtcPriorityBonus,
        val userWords: CtcUserWords,
    )

    /**
     * Keep only the active primary/secondary tries; wider caching would retain ~19 MB each. A miss
     * releases the stale trie before [lexiconFor] builds its replacement, so a rebuild never holds
     * two of one language's tries ([LexiconMemo]).
     */
    private val trieMemos = LexiconMemo<TrieMemo>(capacity = 2)

    /**
     * The merged lexicon trie for [language] — see [lexiconFor]. `internal` so the
     * instrumented latency gate can build the production trie through the exact shipping
     * merge path.
     */
    internal fun trieFor(language: String): CtcLexiconTrie? = lexiconFor(language)?.trie

    /** Test census for the access-ordered two-entry trie memo. */
    internal fun trieLanguagesForTest(): List<String> = trieMemos.languages()

    /**
     * [language]'s bounded rescue index — see [applyFuzzyRescue]. `internal` for the same reason
     * as [trieFor]: the instrumented latency gate must time the SAME per-language work a real
     * swipe pays, and under `enable_multilang` that is one bounded rescue scan PER active
     * language on top of the two beam searches (CK-150-026). Measuring only the beams would
     * understate the dual-language cost by exactly the part the audit flagged.
     */
    internal fun fuzzyRescueFor(language: String): CtcFuzzyRescue? = lexiconFor(language)?.fuzzyRescue

    /**
     * The merged lexicon for [language] (bundled base + custom − disabled) plus the
     * contraction-guard ordinals and the accent-display map, memoized by
     * (language, content-hash version).
     *
     * SOURCE per language ([CtcLanguageSupport.SUPPORTED]):
     *
     *  - **en → `dictionaries/en_enhanced.json`** (audit L2 — deliberate, do NOT "unify"):
     *    `{word: freq}` whose frequencies are already on the AOSP-like 134..255 log scale
     *    the tuned λ=4.0 was fitted against (spec NFR-4), loaded a–z-STRIPPING without
     *    accent folding — byte-for-byte the vocabulary test-2400 validated. An installed
     *    en LANGPACK's CKDT `dictionary.bin` stores the INVERTED 255−rank scale that λ was
     *    NOT fitted for, so the langpack swap stays unsupported here (plan §7.1). Known
     *    limitation: the CTC en vocabulary can diverge from the source other engines see.
     *  - **fr/de/es/it/pt/sv → `dictionaries/<lang>_enhanced.bin`** (CKDT v2, the SAME asset the
     *    geometric engine reads, parsed by the SAME [CkdtDictionaryReader]) at
     *    `freq = max(1, 255 − rank)` and projected onto a–z with the canonical accented
     *    form kept for display. λ = 2.0 for that scale — see
     *    [CtcScoringParams.presetFor] and `docs/eval/2026-08-15-ctc-per-language-lambda.md`.
     *  - **a script language (ru) → `langpacks/<lang>/dictionary.bin`** in the files dir
     *    ([CtcLanguageSupport.LexiconSource.CKDT_LANGPACK]): the SAME CKDT v2 container and the
     *    SAME `255 − rank` scale, delivered by the user's language-pack import because the pack
     *    is not bundled. Projected onto the SCRIPT's alphabet by [CtcScriptProjection] — for ru
     *    that means character folds and explicitly NOT NFD, which would decompose `й`.
     *    **`langpack-ru.zip` is the exact lexicon every published ru number was measured on**
     *    (`eval_cyrillic.build_trie` reads that zip), so building the ru trie from any other
     *    word list would void 85.07 / 76.32.
     *  - **an imported LATIN pack (nl, id, …) → `langpacks/<lang>/dictionary.bin`**, the same
     *    constant and the same reader as ru, but admitted by MEASUREMENT rather than by a table
     *    row: [CtcImportedPackSupport] requires the pack's vocabulary to project onto a–z (head
     *    and tail) before [CtcLanguageSupport.sourceFor] reports it as CKDT_LANGPACK. Projected by
     *    [CtcAzProjection] like the bundled CKDT languages, decoded at the same λ = 2.0 CKDT
     *    preset — which it reaches through `presetFor`'s existing `sourceFor` lookup, with no
     *    imported-pack branch anywhere in the decoder.
     *
     * User custom/disabled words are read from the PER-LANGUAGE preference keys
     * ([LanguagePreferenceKeys.customWordsKey] / [LanguagePreferenceKeys.disabledWordsKey]),
     * so each language merges its own personal dictionary.
     */
    private fun lexiconFor(language: String): TrieMemo? {
        val lang = CtcLanguageSupport.normalize(language)
        // sourceFor, not SUPPORTED[…]: an imported Latin pack is CKDT_LANGPACK by measurement
        // rather than by table row, and every gate has to agree on ONE membership answer.
        val source = CtcLanguageSupport.sourceFor(lang)
        val asset = CtcLanguageSupport.assetFor(lang)
        val langpack = langpackFileFor(lang)
        if (source == null || (asset == null && langpack == null)) {
            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                Log.d(TAG, "No CTC lexicon for '$language' (source=$source)")
            }
            return null
        }
        val prefs = DirectBootAwarePreferences.get_shared_preferences(context)
        val inputs = UserLexiconInputs.read(prefs, lang)
        // D2: Swiss German spelling — the base list is respelled before the merge below, and the
        // choice is part of the memo key, so flipping the preference rebuilds this trie.
        val swissSpelling = SwissSpelling.appliesTo(LanguagePrefs.germanSwissSpelling(prefs), lang)
        val customJson = inputs.customJson
        // A `straße` disabled in Dictionary Manager disables the respelled `strasse` too.
        val disabled = SwissSpelling.foldDisabled(swissSpelling, inputs.disabled)
        val priorityJson = inputs.priorityJson
        // A langpack is mutable on disk (import/re-import/removal), so its identity carries
        // length + mtime the way GeometricEngineAdapter's does; a bundled asset is immutable
        // within an APK and needs only its path. The fingerprint is built by the SAME pure
        // helper the eligibility cache keys on ([CtcImportedPackSupport.packFingerprint]), so a
        // reimport invalidates the verdict and the trie together — a pack that is re-measured
        // and found ineligible can never keep serving a trie built from the previous file.
        val sourceId = if (langpack != null) {
            "langpack:${langpack.path}:" +
                CtcImportedPackSupport.packFingerprint(langpack.length(), langpack.lastModified())
        } else {
            "asset:$asset"
        }
        // ARC-081: the platform user dictionary is the SECOND user-word store and is mutable
        // outside this app entirely, so it is read per build and folded into the memo key.
        val userDictionary = userDictionarySource(lang)
        val version = LexiconContentVersion.of(
            sourceId, customJson, disabled, userDictionary.fingerprint, priorityJson,
            SwissSpelling.lexiconVariant(swissSpelling, lang),
        )
        // A miss drops the stale trie here, BEFORE the build below: the old English trie and its
        // ordinals/rescue index (28 MiB retained) are no longer live beside the new ones. Every
        // reader is on this worker thread, and a decode keeps its own reference to the memo it was
        // handed, so no decode can see the slot empty or half built (memory analysis 2026-11-26).
        trieMemos.current(lang) { it.language == lang && it.version == version }?.let { return it }

        val start = System.currentTimeMillis()

        // Parse the Android-side inputs into pure pair lists, then delegate the merge
        // policy (custom-first, stored-1..255 frequency calibrated onto the base scale
        // — wave U2, custom-overrides-disabled, case-folded dedupe — audit L3) to the
        // unit-tested [CtcLexiconMerge]. Insertion order only
        // affects beam tie-breaks; LinkedHashMap keeps it deterministic (en: asset JSON
        // order on Android's org.json; CKDT: rank ascending, file order as tie-break).
        val shippedPairs = try {
            when (source) {
                CtcLanguageSupport.LexiconSource.EN_JSON -> {
                    // Streamed: the whole file, its text and a 98k-entry map are never held at
                    // once (memory analysis 2026-11-26, candidate 2a). Same pairs, same order.
                    context.assets.open(asset!!).use { stream ->
                        CtcEnLexiconJson.readPairs(stream) {
                            if (Thread.currentThread().isInterrupted) throw InterruptedException("Lexicon load cancelled")
                        }
                    }
                }
                CtcLanguageSupport.LexiconSource.CKDT_BIN -> {
                    val entries = context.assets.open(asset!!)
                        .use { CkdtDictionaryReader.readEntries(it) }
                    CtcCkdtLexicon.frequencyPairs(entries)
                }
                CtcLanguageSupport.LexiconSource.CKDT_LANGPACK -> {
                    // Same container, same reader, same 255−rank scale as CKDT_BIN — only the
                    // delivery differs. The file's existence was checked above.
                    val entries = langpack!!.inputStream()
                        .use { CkdtDictionaryReader.readEntries(it) }
                    CtcCkdtLexicon.frequencyPairs(entries)
                }
            }
        } catch (e: InterruptedException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "No CTC lexicon source ($sourceId)", e)
            // The miss above already emptied this language's slot; the other one is kept.
            return null
        }

        // D2: `straße` → `strasse` on the shipped (or pack) list only, twins merged to the higher
        // frequency; the user's words below keep their own spelling.
        val basePairs = SwissSpelling.foldBaseLexicon(swissSpelling, shippedPairs)

        val customPairs = customWordPairs(customJson, lang)
        // ARC-081: the preference and the platform provider are ONE user-word list from here
        // on, so the provider's rows get exactly the treatment custom words already got —
        // the wave-U2 base-scale calibration of the observed 1..255 frequency, and
        // override-disabled semantics.
        val userWordPairs = UserDictionarySnapshot.mergeWithCustom(customPairs, userDictionary)
        // These three marks are deliberately UNSETTLED, unlike the startup ones. They run on
        // the CTC decode thread, and a settled mark costs 2 forced GCs plus 2x120 ms — roughly
        // 720 ms across the three, landing squarely inside the first decode. That inflates
        // every instrumented latency measurement taken from a LOCAL_BUILD build, which is the
        // only kind of build the probe reports from at all. Allocation deltas are the right
        // question on this path anyway: what matters here is how much the trie build churns,
        // not what it retains after collection.
        MemoryProbe.mark("ctc.baseParse") { "lang=$lang entries=${basePairs.size}" }

        if (Thread.currentThread().isInterrupted) throw InterruptedException("Lexicon load cancelled")
        val merged = CtcLexiconMerge.merge(basePairs, userWordPairs, disabled)
        val ordinals = CtcLexiconMerge.ordinals(merged)
        MemoryProbe.mark("ctc.mergeAndOrdinals") { "merged=${merged.size}" }

        val priorities = SwipePriority.parseMap(priorityJson)
        val trie: CtcLexiconTrie
        val priority: CtcPriorityBonus
        val display: Map<String, String>
        val alternates: Map<String, Array<CtcAlternateForm>>
        // Joiner user words ([UserJoinerPreference]) — keyed on the surface the overlay sees,
        // which is branch-specific (raw a–z strip for en, the accent-display form for CKDT).
        val userPreferences: Map<String, UserJoinerPreference.Preference>
        // The REAL word frequencies actually loaded into the trie — captured per branch because
        // the two sources differ (raw merged map vs the a-z projection). Used to derive the
        // contraction-injection floor from this lexicon's rarest real word.
        val lexiconFrequencies: Collection<Double>
        val rescueFrequencies: Map<String, Double>
        // The surface the trie files a word under (branch-specific, like the two above): what a
        // disabled paired key must still be spelled as to stay decodable ([DisabledPairedSurfaces]).
        val surfaceOf: (String) -> String?
        // The alphabet the trie, the rescue index and the projection all share. It MUST be the
        // same array the layout was built over — a trie on one alphabet and a layout on another
        // is a silent, total mismatch (every path simply fails to match).
        val alphabet = alphabetFor(lang)
        when (source) {
            CtcLanguageSupport.LexiconSource.EN_JSON -> {
                // STRIP loader: same non-alphabet policy as the offline tuning trie
                // (apostrophe forms reachable as their a-z surface). NO accent folding —
                // this is the exact vocabulary the shipped λ/model were validated on;
                // en contractions are restored by the ContractionOverlay instead.
                trie = CtcLexiconTrie.loadStrippingNonAlphabet(alphabet, merged)
                display = emptyMap()
                // No projection, so no surface collisions: apostrophe forms are the contraction
                // overlay's job, accented forms are kept as distinct (unreachable) surfaces.
                alternates = emptyMap()
                // The trie files a joiner user word under its stripped surface (raising it);
                // WHAT that surface shows is the user's form, via the overlay.
                val alphabetSet = alphabet.toHashSet()
                surfaceOf = { UserJoinerPreference.stripToAlphabet(it, alphabetSet) }
                userPreferences = UserJoinerPreference.build(
                    userWordPairs,
                    { UserJoinerPreference.stripToAlphabet(it, alphabetSet) },
                    { ordinals.containsKey(it) },
                )
                // Keyed on the same stripped surface the trie filed the user word under.
                priority = UserSwipePriorityBonus.ctcBySurface(
                    userWordPairs, priorities
                ) { UserJoinerPreference.stripToAlphabet(it, alphabetSet) }
                lexiconFrequencies = merged.values
                rescueFrequencies = merged
            }
            CtcLanguageSupport.LexiconSource.CKDT_BIN,
            CtcLanguageSupport.LexiconSource.CKDT_LANGPACK -> {
                // Latin: NFD → drop combining marks → a–z, with explicit expansions for common
                // fixed-head letters (ß→ss, œ→oe, æ→ae, ø→o) and canonical display preserved.
                // Script: the per-script rules in [CtcScriptProjection] — folds not NFD for
                // Cyrillic (NFD would decompose й), mark-stripping plus final-sigma repair for
                // Greek, ї/ґ rejection for Ukrainian.
                val project: (String) -> String? = if (CtcScriptSupport.wiringFor(lang) != null) {
                    CtcScriptProjection.projectorFor(lang, alphabet)
                } else {
                    CtcAzProjection::project
                }
                surfaceOf = project
                // Joiner USER words project separately: they raise their surface's frequency
                // but never take its display slot, which used to make a user `l'une` REPLACE
                // every decoded `lune` (contraction-system skill §2 casualty, per user).
                val projected = UserJoinerPreference.projectWithoutJoinerDisplay(
                    merged, userWordPairs, { CtcScriptProjection.projectLexicon(it, project) }, project
                )
                trie = CtcLexiconTrie.loadFromFrequencyMap(alphabet, projected.freqs)
                display = projected.display
                alternates = projected.alternates
                userPreferences = UserJoinerPreference.build(
                    userWordPairs,
                    { w -> project(w)?.let { projected.display[it] ?: it } },
                    { ordinals.containsKey(it) },
                )
                // The beam returns PROJECTED surfaces (display mapping happens afterwards), so
                // the bonus is keyed on the projection itself.
                priority = UserSwipePriorityBonus.ctcBySurface(userWordPairs, priorities, project)
                lexiconFrequencies = projected.freqs.values
                rescueFrequencies = projected.freqs
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                    Log.d(TAG, "CTC '$lang' projection: ${projected.records} records, " +
                        "${projected.untypeable} untypeable, ${projected.collisions} " +
                        "surface collisions, ${display.size} display forms, " +
                        "${alternates.size} surfaces with alternates")
                }
            }
        }
        // The slate's view of the same personal dictionary (F1/F3, 2026-11-26): the words the merge
        // dropped as disabled — the alias-key injection below can put a disabled contraction key
        // back into the trie, so the finished slate is filtered against them — the user words'
        // stored frequencies, which place a secondary-list word as the primary would, and the
        // joiner words the overlay shows for a decoded surface (audit C6). Built from the merge's
        // own inputs, re-read from the preferences on every decode above, so it is exactly as
        // fresh as the trie (the memo key hashes this disabled set).
        val userWords = CtcUserWords.of(
            userWordPairs, disabled, CtcLexiconMerge.baseFloor(basePairs),
            preferredForms = userPreferences.mapValues { it.value.form },
        )
        if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
            Log.d(TAG, "CTC trie[$lang]: ${trie.wordCount} words in " +
                "${System.currentTimeMillis() - start}ms (v=$version)")
        }
        // Make the contraction mapping table REACHABLE. The overlay can only rewrite a
        // surface the beam actually produced, and a productive elision (fr "dabaissement" →
        // "d'abaissement") is not a dictionary word, so without this the mapping is inert.
        // Injected at a floor frequency so a pseudo-word without a corpus attestation never
        // outranks real vocabulary — see [CtcContractionKeys].
        // Injected one below the lexicon's RAREST REAL WORD, not at the scale's bottom. For a key
        // WITHOUT an attested-frequency table entry the invariant holds: every real word strictly
        // outranks it on frequency. A key WITH a table entry (below) enters at its own written
        // frequency instead, and that may outrank rare real words: the French table (keys with
        // >= 3 corpus hits, `scripts/build_elision_frequencies.py` MIN_COUNT) puts 973 keys at 76
        // and 2,670 at <= 80, above the 7,098 real French words at 68-74 (pre-tag review
        // 2026-11-25). That is deliberate: an elision written that often is more likely than a
        // rare word. But injecting at 1.0 over-guarded the floor by an order of magnitude: the beam
        // score divides emission evidence by len^0.9 while the frequency bonus enters undivided,
        // so the ~8.5-nat gap to fr's rarest word demanded ~75 nats of raw evidence against the
        // 7-10 the shipped model actually produces. 49% of the fr alias table was unreachable as
        // a result. Derived per-lexicon because a constant cannot serve them all: the rarest real
        // word is 69 in fr but 12 in de, so any constant above 11 would break the invariant for
        // German. See [CtcContractionKeys.derivedFloor] and, for the table, [CtcContractionKeys.inject].
        val injectionFloor = CtcContractionKeys.derivedFloor(lexiconFrequencies)
        val contractions = contractionsFor(lang)
        // Case 10 (Saga r21, 2026-11-26): a disabled PAIRED key whose contraction is spelled on the
        // same path (`well` for `we'll`) keeps its surface at its own frequency, so the contraction
        // is still offered; the slate filter removes the disabled word itself. Before the injection
        // below, which would otherwise put the key back only at the floor, out of the slate.
        for ((surface, frequency) in DisabledPairedSurfaces.keep(
            userWords.excluded, basePairs, { contractions.getPairedContractions(it) }, surfaceOf,
        )) {
            trie.insert(surface, frequency)
        }
        // A gated language's elisions enter at how often each is written (`d'être` above
        // `d'été`); every other key, and every language without a table, stays at the floor.
        val injected = CtcContractionKeys.inject(
            trie, contractions.getAliasKeys(), injectionFloor, attestedContractionFrequencies(lang)
        )
        // Base frequencies for the overlay's promotion rule — see [TrieMemo]. Looked up in the
        // MERGED map, so a user word's calibrated frequency (wave U2) is what the variant is
        // compared against. [PairingBaseFrequencies] is the ONE derivation both engines use
        // (the geometric adapter reaches the same numbers via fromEnLexiconJson), so the
        // promotion rule cannot drift between them.
        val pairingBaseFrequencies: Map<String, Int> =
            if (source == CtcLanguageSupport.LexiconSource.EN_JSON) {
                PairingBaseFrequencies.select(merged, contractions.getPairedFrequencyBases())
            } else {
                emptyMap()
            }

        MemoryProbe.mark("ctc.trie") {
            "lang=$lang words=${trie.wordCount} nodes=${trie.nodeCount} " +
                "injectedAliases=$injected display=${display.size}"
        }
        val built = TrieMemo(
            lang, trie, ordinals, display, alternates,
            // Alphabet-scoped: on a a–z-only index a Cyrillic lexicon would filter to nothing
            // and rescue would be silently inert. See [CtcFuzzyRescue]'s class KDoc.
            CtcFuzzyRescue.fromFrequencies(rescueFrequencies, alphabet.toHashSet()),
            version,
            pairingBaseFrequencies,
            userPreferences,
            priority,
            userWords,
        )
        if (Thread.currentThread().isInterrupted) throw InterruptedException("Lexicon load cancelled")
        trieMemos[lang] = built
        return built
    }

    /**
     * The installed language pack dictionary [language] reads, or null when it does not read one
     * ([CtcLanguageSupport.LexiconSource.CKDT_LANGPACK] languages only) or the pack is not
     * installed. Same path `LanguagePackManager` writes and `GeometricEngineAdapter` reads.
     */
    private fun langpackFileFor(language: String): java.io.File? =
        CtcLanguageSupport.langpackRelativePath(language)
            ?.let { java.io.File(context.filesDir, it) }
            ?.takeIf { it.isFile }

    /**
     * True when [language]'s CTC lexicon SOURCE is actually present on this device.
     *
     * **The dispatcher must consult this before routing a swipe here**, for the same reason it
     * consults [isModelPermanentlyUnavailable]: without a lexicon the decode can only return an
     * empty slate, and an empty slate is indistinguishable from "no candidates" by the time it
     * reaches the shared pipeline — the bar clears and swipe appears to stop working.
     *
     * This could not happen while every supported language's lexicon was a bundled asset (an
     * asset is always present in its own APK). It can now: a
     * [CtcLanguageSupport.LexiconSource.CKDT_LANGPACK] language is served only while its pack is
     * installed, and `pref_primary_language` is a plain string a backup import can set to a
     * language whose pack was never imported.
     *
     * Cheap enough for the dispatch path: a table lookup for asset-backed languages and one
     * `stat` for a langpack-backed one.
     */
    fun hasLexiconSource(language: String?): Boolean {
        val lang = CtcLanguageSupport.normalize(language)
        return when (CtcLanguageSupport.sourceFor(lang)) {
            null -> false
            CtcLanguageSupport.LexiconSource.EN_JSON,
            CtcLanguageSupport.LexiconSource.CKDT_BIN -> true
            CtcLanguageSupport.LexiconSource.CKDT_LANGPACK -> langpackFileFor(lang) != null
        }
    }

    // ── Display overlays (audit H1 — parity with GeometricEngineAdapter) ─────────────
    //
    // The beam emits a-z SURFACES; two things have to be put back before the slate
    // reaches the pipeline, in this order:
    //
    //  1. ACCENTS (CKDT languages) — the trie path is the a-z projection of a canonical
    //     word, so "café" would commit as "cafe" without the per-lexicon display map.
    //  2. APOSTROPHES (contractions) — every dictionary stores contractions as
    //     apostrophe-free ALIASES because apostrophe is not a swipe key: en_enhanced.json
    //     has ZERO apostrophe words ("dont", "im", "theyd") and the CKDT dictionaries have
    //     zero as well (fr "jai"/"cest", de "dor"). The pure decision matrix (paired-first
    //     keep+variant, real-word ordinal guard, junk-alias replace) lives in
    //     [ContractionOverlay] and is unit-tested in runPureTests; this adapter supplies
    //     the active language's mappings + the merged-lexicon frequency ordinals
    //     ([CtcLexiconMerge.ordinals]) exactly like the geometric twin.
    //
    // Accents first: contraction keys are a-z aliases, so an accented display form never
    // matches one, while an un-accented alias is unaffected by step 1.
    private val contractionManagers = object : LinkedHashMap<String, ContractionManager>(2, 0.75f, true) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, ContractionManager>?
        ): Boolean = size > 2
    }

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
     * The manager instance is REUSED across language switches (the memo below is keyed by
     * [contractionLanguage]), so the loader must start from a cleared state on every switch
     * — it does, in both branches.
     *
     * [ContractionOverlay]'s real-word ordinal guard stays as defense in depth: it is still
     * load-bearing WITHIN a language, where a language's own file maps a key that is also
     * one of its common words (fr `la`→`l'a`, `les`→`l'es`, `ma`→`m'a`; de `im`). Those are
     * KEPT with the contraction merely appended, never substituted.
     */
    /**
     * `dictionaries/contraction_frequencies_<lang>.json`: alias key → the elision's measured
     * frequency ([CtcContractionKeys.inject]). Shipped only for languages that passed their
     * gate: French (the human swipe-corpus gate, `docs/eval/2026-11-25-elision-own-frequency.md`)
     * and English (`docs/eval/2026-11-25-english-contraction-frequencies.md`), both 2026-11-25;
     * empty for every other language. Read as a stream,
     * never through a regex: see [CtcContractionKeys.parseAttestedFrequencies] (native heap).
     */
    private fun attestedContractionFrequencies(lang: String): Map<String, Double> = try {
        context.assets.open("dictionaries/contraction_frequencies_$lang.json")
            .use { CtcContractionKeys.parseAttestedFrequencies(it) }
    } catch (_: java.io.IOException) {
        emptyMap()
    }

    private fun contractionsFor(language: String): ContractionManager {
        contractionManagers[language]?.let { return it }
        val cm = ContractionManager(context)
        cm.loadSwipeDisplayMappings(language)
        contractionManagers[language] = cm
        return cm
    }

    /**
     * Rewrites the beam's a-z surfaces to their canonical forms (`cafe` → `café`) and offers every
     * other canonical form of a decoded surface (`schon` → also `schön`, ranked by its own
     * frequency) — [CtcSurfaceForms.expand]. A no-op for the en JSON source (both maps empty).
     *
     * Runs on the beam's CANDIDATES, before the softmax and the fuzzy rescue (until 2026-11-18 it
     * ran on the finished slate): an alternate is scored from its winner's raw final score, and
     * once it is in the slate a bare-surface alternate (`ware` under `wäre`) cannot be told apart
     * from the winner's surface any more.
     */
    private fun applyCanonicalDisplay(
        candidates: List<CtcCandidate>,
        lexicon: TrieMemo,
        lambda: Double,
    ): List<CtcCandidate> =
        CtcSurfaceForms.expand(candidates, lexicon.display, lexicon.alternates, lambda, TOP_K)

    /**
     * Applies [ContractionOverlay] with [language]'s mappings + merged-lexicon ordinals, and
     * the pairing/base frequencies its paired-variant placement compares (see its KDoc).
     */
    private fun applyContractionDisplay(
        result: PredictionResult,
        language: String,
        ordinals: HashMap<String, Int>,
        pairingBaseFrequencies: Map<String, Int>,
        userPreferences: Map<String, UserJoinerPreference.Preference>,
        excluded: Set<String>,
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
            // A disabled base never carries its possessive into its own slot (case 10).
            isExcludedBase = { it in excluded },
        )
        return PredictionResult(words, scores)
    }

    /**
     * Both display overlays, in the order documented above, with the bounded fuzzy rescue
     * between them: canonical forms → softmax scores → rescue into spare slots → contractions.
     * Returns the display slate together with the expanded candidates its scores were normalised
     * over and the lexicon's [CtcUserWords], which is what [CtcSlateAssembly] needs from a decode.
     */
    private fun applyDisplay(
        candidates: List<CtcCandidate>,
        greedy: String,
        lexicon: TrieMemo,
        params: CtcScoringParams,
    ): CtcDecodedSlate {
        val expanded = applyCanonicalDisplay(candidates, lexicon, params.lambda)
        val display = applyContractionDisplay(
            applyFuzzyRescue(toPredictionResult(expanded), greedy, candidates, lexicon),
            lexicon.language,
            lexicon.ordinals,
            lexicon.pairingBaseFrequencies,
            lexicon.userPreferences,
            lexicon.userWords.excluded,
        )
        return CtcDecodedSlate(lexicon.language, expanded, display.words, display.scores, params, lexicon.userWords)
    }

    /**
     * Adds at most two bounded dictionary matches for the unconstrained greedy surface.
     *
     * The merge itself lives in [CtcFuzzyRescue.mergeIntoBeam] — pure, unit-tested and shared with
     * the pure-JVM replay engine. Rescued words are APPENDED BELOW the real beam into spare
     * [TOP_K] slots; they never displace or outrank a real beam word (CK-150-025). Empty beam
     * slates are still populated directly.
     *
     * [result] is already in display form, so the rescue excludes the beam's SURFACES
     * ([candidates]) and its matches are shown through the same display map.
     */
    private fun applyFuzzyRescue(
        result: PredictionResult,
        greedy: String,
        candidates: List<CtcCandidate>,
        lexicon: TrieMemo,
    ): PredictionResult {
        val surfaces = HashSet<String>(candidates.size * 2)
        for (c in candidates) surfaces.add(c.word)
        val rescued = lexicon.fuzzyRescue.find(greedy, surfaces).map { lexicon.display[it] ?: it }
        if (rescued.isEmpty()) return result
        val (words, scores) =
            CtcFuzzyRescue.mergeIntoBeam(result.words, result.scores, rescued, TOP_K)
        return PredictionResult(words, scores)
    }

    // ── Public surface (mirrors GeometricEngineAdapter) ─────────────────────────

    /**
     * Decode a completed swipe on the background thread and deliver a
     * [PredictionResult] to [onResult] ON THE MAIN THREAD. Empty result when the swipe is not
     * decodable at all — a degenerate trace, a zero-sized frame, or a [language] this engine
     * does not serve ([supportsLanguage]) — which the caller treats as a no-prediction swipe.
     *
     * A decode that FAILS is a different outcome and gets a different callback: [onDecodeFailure]
     * fires ON THE MAIN THREAD instead of [onResult] (ARC-083). See [CtcDecodeDelivery] for the
     * three-way classification and why an empty slate is the wrong answer to a failure — the
     * shared pipeline cannot tell it apart from "no candidates", so the bar simply clears while
     * the geometric engine sits idle. The failure is TRANSIENT by construction: nothing on this
     * path latches, so CTC is eligible again on the very next swipe (the only latch is
     * [modelOrNull]'s per-asset one, which the dispatcher consults before routing here).
     *
     * Runs in the runner's FOREGROUND slot: it supersedes both an older decode and
     * any in-flight prewarm, and only the newest decode may deliver (see the class
     * KDoc's concurrency contract). A superseded decode calls back NOT AT ALL — neither
     * callback — so callers must not treat "no callback" as an error.
     *
     * Must be called on the main thread (snapshots the mutable PointF trace before
     * hopping threads).
     *
     * @param onDecodeFailure invoked on the main thread when this swipe could not be decoded but
     *   another engine could serve it. Defaults to a no-op for callers with no fallback to offer
     *   (an instrumented harness); the production dispatcher always supplies one.
     */
    fun decodeAsync(
        keyboard: KeyboardData,
        params: KeyboardGeometry.Params,
        frameWidthPx: Float,
        frameHeightPx: Float,
        swipePath: List<PointF>,
        timestamps: List<Long>,
        language: String,
        secondaryLanguage: String? = null,
        onDecodeFailure: () -> Unit = {},
        onResult: (PredictionResult) -> Unit,
    ) {
        // A trace whose timestamps do not cover every point is degenerate too (review
        // 2026-11-14): zero-filled stamps would feed the featurizer a velocity profile the
        // user never drew.
        if (frameWidthPx <= 0f || frameHeightPx <= 0f ||
            !SwipeTraceInput.isDecodable(swipePath.size, timestamps.size) ||
            !supportsLanguage(language)
        ) {
            // Still claim a generation: this degenerate swipe is the newest one, so an
            // older decode already in flight must not land on the bar after our empty result.
            decodeGeneration.incrementAndGet()
            onResult(PredictionResult(emptyList(), emptyList()))
            return
        }
        // Snapshot the mutable PointF trace NOW (raw view px; normalized later
        // on the decode thread once the letter-box affine is known).
        val n = swipePath.size
        val rawX = FloatArray(n); val rawY = FloatArray(n); val rawT = LongArray(n)
        for (i in 0 until n) {
            rawX[i] = swipePath[i].x
            rawY[i] = swipePath[i].y
            rawT[i] = timestamps[i] // sizes equal: checked above
        }
        // Claim a generation BEFORE submitting: whichever decode holds the newest
        // generation when the work finishes is the only one allowed to post.
        val generation = decodeGeneration.incrementAndGet()
        tasks.cancelAndSubmit {
            CtcDecodeDelivery.deliver(
                decode = {
                    // Every input this decode needs. The dispatcher pre-checked all three
                    // (supportsLayout / hasLexiconSource / isModelPermanentlyUnavailable), so a
                    // miss here means the state moved under the swipe or a session load failed
                    // for the first time — transient, and the swipe belongs to geometric rather
                    // than to an empty bar (ARC-083).
                    val mapped = layoutFor(keyboard, params, frameWidthPx, frameHeightPx, language)
                        ?: throw CtcDecodeDelivery.DecodeInputsUnavailable("layout for '$language'")
                    val primaryLexicon = lexiconFor(language)
                        ?: throw CtcDecodeDelivery.DecodeInputsUnavailable("lexicon for '$language'")
                    val secondary = secondaryLanguage
                        ?.takeIf { it != "none" && it != language && supportsLanguage(it) }
                        // The encoder runs ONCE and both tries decode the SAME emission matrix,
                        // so a secondary language is only expressible when it shares the
                        // primary's emission alphabet — which also means it shares the primary's
                        // encoder. A Latin secondary alongside a Cyrillic primary is not a
                        // dual-language slate the app declined to build; it is a slate whose
                        // words have no keys on the board being swiped.
                        ?.takeIf { sharesEmissionAlphabet(it, language) }
                    // A missing SECONDARY lexicon is not a failure — the slate is simply
                    // single-language, which is what a user with no secondary gets anyway.
                    val secondaryLexicon = secondary?.let { lexiconFor(it) }
                    val model = modelOrNull(language)
                        ?: throw CtcDecodeDelivery.DecodeInputsUnavailable(
                            "ONNX session ${modelAssetFor(language)}"
                        )
                    // Finger-occlusion compensation, applied to RAW Y before the letter-box
                    // affine — the fingertip hides the target, so touches land above the key
                    // the user aimed at. The percent-of-one-key-row math lives in
                    // [FingerOcclusion] so the geometric adapter applies the IDENTICAL shift
                    // (ARC-005); `1/invH` is this layout's letter-box height in view px, and
                    // the row count is READ OFF the built layout rather than assumed to be the
                    // Latin 3 — the alphabet gate no longer implies a QWERTY-shaped board.
                    //
                    // Default 0: see Defaults.FINGER_OCCLUSION_OFFSET for why the neural
                    // engine's 12.5% is NOT carried over. At 0 this costs nothing.
                    val yShift = FingerOcclusion.yShiftPx(
                        Config.globalConfig().finger_occlusion_offset,
                        letterBoxHeightPx = 1f / mapped.invH,
                        letterRowCount = mapped.letterRowCount,
                    )

                    val px = DoubleArray(n) { ((rawX[it] - mapped.originX) * mapped.invW).toDouble() }
                    val py = DoubleArray(n) {
                        ((rawY[it] + yShift - mapped.originY) * mapped.invH).toDouble()
                    }
                    val pt = DoubleArray(n) { rawT[it].toDouble() }
                    val beamWidth = Config.globalConfig().ctc_beam_width.coerceIn(SettingsRanges.CTC_BEAM_WIDTH)
                    // Run the encoder ONCE, then decode each active language against its own
                    // trie/preset. Raw final scores use different frequency scales and are never
                    // compared; CtcRankMerger combines the displayed slates by rank. The one
                    // exception is a secondary-list USER word, re-scored on the primary's scale
                    // from its own emission evidence (CtcSlateAssembly.primaryEquivalentScore).
                    val features = CtcFeaturizer.featurize(px, py, pt)
                    val emissions = model.emit(features, mapped.padded)
                    val greedy = CtcBeamDecoder.greedy(emissions, mapped.layout.alphabet)
                    fun decodeLexicon(lexicon: TrieMemo): CtcDecodedSlate {
                        val params = CtcScoringParams.presetFor(
                            lexicon.language, beamWidth = beamWidth, topK = TOP_K
                        )
                        val candidates = CtcBeamDecoder.decode(
                            emissions,
                            lexicon.trie,
                            params,
                            priority = lexicon.priority,
                        )
                        return applyDisplay(candidates, greedy, lexicon, params)
                    }

                    val primaryResult = decodeLexicon(primaryLexicon)
                    val secondaryResult = secondaryLexicon?.let(::decodeLexicon)
                    if (secondaryResult == null) {
                        // F3 (2026-11-26): without a disabled word re-inserted as an alias key.
                        val (words, scores) = CtcSlateAssembly.single(primaryResult)
                        PredictionResult(words, scores)
                    } else {
                        // F1/F3 (2026-11-26): both slates filtered (a secondary one also against
                        // the primary's disabled words, the tap rule), then merged by rank with a
                        // secondary-list user word at the rank the primary list would give it.
                        val merged = CtcSlateAssembly.dual(primaryResult, secondaryResult, TOP_K)
                        // CK-150-024: carry each merged word's SOURCE LANGUAGE. The merged slate
                        // is the one place a single result mixes languages, and the shared
                        // pipeline's English-only possessive augmentation would otherwise append
                        // `'s` to French candidates (it gates on the PRIMARY language alone).
                        // Aligned 1:1 with words by construction — one Item per emitted word.
                        PredictionResult(
                            merged.map { it.word },
                            merged.map { it.score },
                            merged.map { it.language },
                        )
                    }
                },
                onSuccess = { result -> postIfNewest(generation, result, onResult) },
                onFallback = { e ->
                    // ARC-083: a TRANSIENT failure — an ORT fault, a decode racing a
                    // layout/trie swap, a first-time session load failure. Nothing latches, so
                    // CTC is eligible again on the next swipe; this swipe goes to the engine
                    // that can still serve it. Posting an empty slate here instead is what used
                    // to clear the bar, indistinguishably from "no candidates".
                    Log.e(TAG, "CTC decode failed — handing this swipe to the geometric engine", e)
                    postIfNewest(generation) { onDecodeFailure() }
                },
                // Superseded by a newer swipe: silence. A geometric re-decode of an abandoned
                // gesture would race the newer decode for the bar.
            )
        }
    }

    /**
     * Runs [action] on the main thread iff [generation] is still the newest decode — the
     * generation guard from the class KDoc, shared by slate delivery and by the ARC-083 failure
     * hand-off so a superseded decode can neither post nor trigger a fallback.
     */
    private fun postIfNewest(generation: Long, action: () -> Unit) {
        if (decodeGeneration.get() != generation) return
        mainHandler.post {
            // Re-check on the main thread: a newer swipe can land between the background
            // check and this runnable, and the newest decode always owns the bar.
            if (decodeGeneration.get() == generation) action()
        }
    }

    /** Posts [result] to the main thread iff [generation] is still the newest decode. */
    private fun postIfNewest(
        generation: Long,
        result: PredictionResult,
        onResult: (PredictionResult) -> Unit,
    ) = postIfNewest(generation) { onResult(result) }

    /** Engine-relative scores: softmax over final scores × 1000 (geometric parity). */
    private fun toPredictionResult(candidates: List<CtcCandidate>): PredictionResult {
        if (candidates.isEmpty()) return PredictionResult(emptyList(), emptyList())
        // One implementation with the slate assembly, which ranks a placed user word on this scale.
        return PredictionResult(
            candidates.map { it.word },
            CtcSlateAssembly.softmaxPermille(candidates.map { it.finalScore }),
        )
    }

    /**
     * Background warm-up: ONNX session + lexicon trie + layout mapping, so the
     * first real swipe decodes in warm-path time. Idempotent via the memos.
     *
     * Runs in the runner's BACKGROUND slot: a prewarm supersedes an older prewarm
     * but never cancels an in-flight [decodeAsync]. A decode may cancel THIS work —
     * that is intended (the user's swipe owns the thread; the decode then lazily
     * builds whatever the interrupted prewarm didn't finish).
     *
     * [supersedeSameLanguages] false (a keyboard show): an older prewarm for the SAME languages
     * still in flight is kept and this call does nothing. True (a re-warm after the lexicon or the
     * settings changed, [CleverKeysService.requestGeometricRewarm]): it is replaced, because the
     * running one may be building the previous lexicon version.
     */
    fun warmUpAsync(
        keyboard: KeyboardData,
        params: KeyboardGeometry.Params,
        frameWidthPx: Float,
        frameHeightPx: Float,
        language: String,
        secondaryLanguage: String? = null,
        supersedeSameLanguages: Boolean = true,
    ) {
        if (frameWidthPx <= 0f || frameHeightPx <= 0f) return
        if (!supportsLanguage(language)) return
        // A warm-up for the same languages already in flight keeps running: the trie and the ORT
        // session are what cost (0.5-0.7 s on the CI emulator), and a show/hide faster than that
        // restarted the build on every show, so it never finished (PredictionTaskRunner
        // .submitBackgroundUnlessRunning). A different keyboard or frame size in the meantime is
        // fine: the layout mapping is cheap, and the first swipe maps the live one (layoutFor).
        val key = WarmUpKey(CtcLanguageSupport.normalize(language), secondaryLanguage?.takeIf { it != "none" && it != language })
        val warmUp = Runnable {
            try {
                val mapped = layoutFor(keyboard, params, frameWidthPx, frameHeightPx, language)
                    ?: return@Runnable
                val trie = trieFor(language) ?: return@Runnable
                secondaryLanguage
                    ?.takeIf { it != "none" && it != language && supportsLanguage(it) }
                    ?.takeIf { sharesEmissionAlphabet(it, language) }
                    ?.let { trieFor(it) }
                modelOrNull(language) ?: return@Runnable
                if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                    Log.d(TAG, "warmUp: model+trie(${trie.wordCount})+layout ready " +
                        "(letters=${mapped.layout.alphabet.size})")
                }
            } catch (e: InterruptedException) {
                // Superseded — decode's lazy path covers it.
            } catch (e: Exception) {
                Log.e(TAG, "CTC warmUp failed", e)
            }
        }
        if (supersedeSameLanguages) {
            tasks.submitBackground(warmUp)
        } else if (!tasks.submitBackgroundUnlessRunning(key, warmUp) && BuildConfig.ENABLE_VERBOSE_LOGGING) {
            Log.d(TAG, "warmUp: $key already in flight, kept")
        }
    }

    /** What a [warmUpAsync] builds, for [PredictionTaskRunner.submitBackgroundUnlessRunning]. */
    private data class WarmUpKey(val language: String, val secondary: String?)

    /**
     * Cancels in-flight work, shuts the background thread down, and releases the ORT session
     * **only once that thread is confirmed dead** (IME teardown).
     *
     * The ordering is the whole point. `shutdownNow` interrupts the worker, but a task already
     * inside a native `session.run` keeps running until that call returns, and closing a session
     * mid-run is undefined behaviour in ORT. So the close is gated on
     * [PredictionTaskRunner.awaitTermination]: if the thread has not finished within
     * [SHUTDOWN_AWAIT_MS] the session is deliberately LEAKED to process death, because a leak is
     * strictly better than a native crash in a keyboard.
     *
     * Previously this method skipped the close entirely for that reason, which was safe but cost
     * ~3 MB of native memory per adapter lifecycle — and an adapter is rebuilt on IME teardown,
     * not just at process death. Waiting is the missing piece, not the close itself.
     *
     * The timeout is short: this runs on the main thread during teardown, and a decode that has
     * not returned in [SHUTDOWN_AWAIT_MS] is already anomalous.
     */
    fun shutdown() {
        tasks.shutdown()
        if (tasks.awaitTermination(SHUTDOWN_AWAIT_MS)) {
            for (model in emissionModels.values) model.close()
            emissionModels.clear()
        } else if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
            Log.w(TAG, "decode thread still running after ${SHUTDOWN_AWAIT_MS}ms — " +
                "leaking ${emissionModels.size} ORT session(s) rather than closing them " +
                "under a live session.run")
        }
    }

    /**
     * True when [candidate] decodes over the same emission alphabet — and therefore the same
     * encoder — as [primary]. See the secondary-language filter in [decodeAsync].
     */
    private fun sharesEmissionAlphabet(candidate: String, primary: String): Boolean =
        alphabetFor(candidate).contentEquals(alphabetFor(primary)) &&
            modelAssetFor(candidate) == modelAssetFor(primary)
}
