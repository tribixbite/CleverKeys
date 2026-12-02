package tribixbite.cleverkeys

/**
 * The usable screen height ([CleverKeysService]'s `usableScreenHeight`), read once per screen
 * configuration (pure). On API 30+ the read is `WindowManager.maximumWindowMetrics` and its
 * insets, a binder call to the window manager; the IME window's global-layout listener asked it
 * on every layout pass, before the pane cap's "unchanged" early-out (pre-tag latency audit
 * 2026-12-02).
 *
 * The value depends only on the display and the IME's configuration: a rotation, a display size
 * or density change, a fold, a move to another display all reach the IME as a configuration
 * change. So the cache is keyed by [Key] (read from `Resources.configuration`, no IPC) AND
 * dropped by [invalidate] on every `onConfigurationChanged`; a key that differs from the cached
 * one reads again even when an invalidation was missed. A read of 0 or less (unknown) is not kept.
 */
class ScreenHeightCache {

    /** The configuration fields the usable height depends on. */
    data class Key(val orientation: Int, val screenWidthDp: Int, val screenHeightDp: Int, val densityDpi: Int)

    private var key: Key? = null
    private var height = 0

    /** The height for [key]: the cached one, else [read]'s (kept when positive). */
    fun get(key: Key, read: () -> Int): Int {
        if (key == this.key) return height
        val value = read()
        if (value > 0) {
            this.key = key
            height = value
        } else {
            this.key = null
        }
        return value
    }

    /** Forget the cached height; the next [get] reads it again. */
    fun invalidate() {
        key = null
    }
}
