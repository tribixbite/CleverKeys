package tribixbite.cleverkeys

import android.content.ComponentCallbacks2

/** A rebuildable cache the keyboard process can drop when Android asks it to trim memory. */
enum class TrimRelease {
    /** The painted backdrops beyond the one in use ([tribixbite.cleverkeys.theme.BackdropDrawable.trimCache]). */
    BACKDROP_CACHE,

    /** The emoji keyword index ([EmojiKeywordIndex.release]); the emoji pane reloads it when it next opens. */
    EMOJI_KEYWORDS,

    /**
     * Both swipe engines: the CTC lexicon tries (English ~28 MiB), the CTC encoder's ONNX session
     * and the geometric index ([InputCoordinator.releaseSwipeEngines]). The next input view's
     * prewarm rebuilds them.
     */
    SWIPE_LEXICONS,

    /**
     * The sentence models of swipe ranking and space-bar autocorrect
     * ([BigramModel.releaseSwipeModels], about 1.8 MB for English and German). The next swipe or
     * correction queues the load in the background and is itself decided without one.
     */
    SENTENCE_MODELS,

    /**
     * The voice engine, when no dictation is in progress
     * ([tribixbite.cleverkeys.stt.VoiceInputController.releaseEngineIfIdle]): 130-220 MB of native
     * memory otherwise held until 60 s after the last dictation. The next voice key press loads
     * it again (a model load, as after the idle release).
     */
    VOICE_ENGINE,
}

/**
 * Which caches [CleverKeysService.onTrimMemory] releases for a trim level (2026-12-05 memory
 * audit; pinned by `MemoryTrimTest`).
 *
 * - `RUNNING_LOW` / `RUNNING_CRITICAL` (delivered before Android 14 only) can arrive while the
 *   keyboard is on screen. Only the backdrop cache goes: dropping the swipe lexicon would make the
 *   next swipe rebuild it (1-3 s, with a 50-67 MiB transient peak) exactly when memory is short,
 *   and dropping the emoji index would blank a search being typed in the emoji pane.
 * - `UI_HIDDEN`: nothing of the keyboard is on screen, so the emoji index goes as well, and so does
 *   an idle voice engine (Android 17 memory plan P2): it is the largest single consumer and a
 *   reload costs one model load on the next dictation, not a cost paid by every keystroke.
 * - `BACKGROUND` and above: the process sits in the cached LRU list, next in line for a kill; the
 *   swipe engines and the sentence models go as well. A live keyboard service is normally not in
 *   that state (its binding keeps the process up while it is the current input method), so this
 *   mostly frees memory in a process that would otherwise be killed with it.
 */
object MemoryTrimPolicy {

    private val ON_SCREEN_SAFE = setOf(TrimRelease.BACKDROP_CACHE)
    private val HIDDEN = setOf(TrimRelease.BACKDROP_CACHE, TrimRelease.EMOJI_KEYWORDS, TrimRelease.VOICE_ENGINE)
    private val CACHED = TrimRelease.values().toSet()

    /** The caches to release for the `ComponentCallbacks2` [level]. */
    fun releasesFor(level: Int): Set<TrimRelease> = when {
        level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> CACHED
        level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> HIDDEN
        level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> ON_SCREEN_SAFE
        else -> emptySet()
    }
}
