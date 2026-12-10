package tribixbite.cleverkeys.theme

import android.animation.ValueAnimator
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.annotation.ChecksSdkIntAtLeast

/**
 * Reads the phone's state for [MotionAllowance]: the glue behind `BackdropDrawable`'s motion gate
 * (spec `docs/specs/scene-backdrops-and-power.md` §2.1). Android 10+ (`Keyboard2View` caches its
 * keys in a RenderNode on motion frames, an API 29 class), battery saver off, animations not
 * switched off in the developer or accessibility settings, the phone not warm and the battery not
 * low (unless charging).
 *
 * Its own object (it was `BackdropDrawable.systemAllowsMotion`, still the caller's entry point)
 * so the mock tier can drive it (`SystemMotionAllowanceTest`, coverage audit 2026-12-09 row 7):
 * the drawable's companion builds a main-thread Handler, which android.jar's stubs refuse.
 */
internal object SystemMotionAllowance {

    /**
     * The platform API level. A seam, as in `EditorSelectionReader.platformSdk`: android.jar stubs
     * leave `Build.VERSION.SDK_INT` at 0 and the JIT may fold a forced value.
     */
    @Volatile
    internal var platformSdk: () -> Int = { Build.VERSION.SDK_INT }

    /**
     * Android 10+ ([platformSdk]). Annotated so lint sees the guard: the seam hides the
     * `SDK_INT` comparison from its NewApi check, and [allows] calls API 26 and 29 methods.
     */
    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.Q)
    internal fun atLeastQ(): Boolean = platformSdk() >= Build.VERSION_CODES.Q

    fun allows(context: Context): Boolean {
        if (!atLeastQ()) return false
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val battery = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        return MotionAllowance.allows(
            powerSave = power?.isPowerSaveMode == true,
            animatorsEnabled = ValueAnimator.areAnimatorsEnabled(),
            thermalStatus = power?.currentThermalStatus ?: 0,
            // CAPACITY is a percentage; Integer.MIN_VALUE (or 0 on some emulators) = not reported.
            batteryPercent = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                ?.takeIf { it > 0 } ?: -1,
            charging = battery?.isCharging == true,
        )
    }
}
