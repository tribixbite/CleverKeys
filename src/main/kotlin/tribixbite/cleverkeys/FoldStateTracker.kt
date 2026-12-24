package tribixbite.cleverkeys

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.window.java.layout.WindowInfoTrackerCallbackAdapter
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo

class FoldStateTracker(context: Context) {
    private val windowInfoTracker: WindowInfoTrackerCallbackAdapter
    private val innerListener: Consumer<WindowLayoutInfo>

    /** Written on the main thread; [isUnfolded] may be asked from another one. */
    @Volatile private var foldingFeature: FoldingFeature? = null
    private var changedCallback: Runnable? = null

    init {
        windowInfoTracker = WindowInfoTrackerCallbackAdapter(WindowInfoTracker.getOrCreate(context))
        innerListener = LayoutStateChangeCallback()
        // The callback re-reads the Config and lays the keyboard out again: main thread only.
        windowInfoTracker.addWindowLayoutInfoListener(context, ContextCompat.getMainExecutor(context), innerListener)
    }

    fun isUnfolded(): Boolean {
        // FoldableFeature is only present when the device is unfolded. Otherwise, it's removed.
        // A weird decision from Google, but that's how it works:
        // https://cs.android.com/androidx/platform/frameworks/support/+/androidx-main:window/window/src/main/java/androidx/window/layout/adapter/sidecar/SidecarAdapter.kt;l=187?q=SidecarAdapter
        return foldingFeature != null
    }

    fun close() {
        changedCallback = null
        foldingFeature = null
        windowInfoTracker.removeWindowLayoutInfoListener(innerListener)
    }

    fun setChangedCallback(changedCallback: Runnable?) {
        this.changedCallback = changedCallback
    }

    inner class LayoutStateChangeCallback : Consumer<WindowLayoutInfo> {
        override fun accept(newLayoutInfo: WindowLayoutInfo) {
            val old = foldingFeature
            // One write: a reader on another thread must not see "folded" between two postures.
            foldingFeature = newLayoutInfo.displayFeatures.filterIsInstance<FoldingFeature>().lastOrNull()

            if (old != foldingFeature && changedCallback != null) {
                changedCallback?.run()
            }
        }
    }

    companion object {
        // FEATURE_SENSOR_HINGE_ANGLE is a String constant (public API 30) that is inlined
        // at compile time. hasSystemFeature() with an unknown feature string simply returns
        // false on API 24-29, so this safely reports "not foldable" on older devices.
        @SuppressLint("InlinedApi")
        @JvmStatic
        fun isFoldableDevice(context: Context): Boolean {
            return context.packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE)
        }
    }
}
