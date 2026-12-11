package tribixbite.cleverkeys

import android.view.View
import android.view.ViewGroup

/**
 * Takes a retired keyboard service's input views apart (CleverKeysService.releaseRetiredViews).
 *
 * The framework keeps a destroyed InputMethodService reachable until system_server collects a
 * binder proxy (docs/audit/2026-09-10-memory-oom-root-cause.md), and through the service's own
 * `mInputFrame` / `mWindow` that kept the whole input view tree. Each view given here is removed
 * from its parent, and a view group also loses its children, so no view links the tree together
 * any more: once the service's fields are cleared, only what the service still names stays.
 *
 * Main thread only (view hierarchy). Null views and views without a parent are skipped.
 */
object RetiredViews {

    /** Detaches each of [views] from its parent and, for a group, its children from it. */
    fun detach(vararg views: View?) {
        for (view in views) {
            if (view == null) continue
            (view.parent as? ViewGroup)?.removeView(view)
            (view as? ViewGroup)?.removeAllViews()
        }
    }
}
