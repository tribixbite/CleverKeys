package tribixbite.cleverkeys.theme

import android.animation.ValueAnimator
import android.content.Context
import android.os.BatteryManager
import android.os.PowerManager
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * The glue that reads the phone's state for the animated backdrop's gate
 * ([SystemMotionAllowance], what `BackdropDrawable.systemAllowsMotion` returns): each signal the
 * spec names (§2.1) must reach [MotionAllowance] the right way round. The rule table itself is
 * `AuroraMotionTest`; nothing checked that this glue reads battery saver, the animator setting,
 * the thermal status and the battery as it should (coverage audit 2026-12-09 row 7).
 *
 * Mock tier: PowerManager, BatteryManager and `ValueAnimator.areAnimatorsEnabled` are mocked on a
 * phone that allows motion; each test changes one thing.
 */
class SystemMotionAllowanceTest {

    private val realSdk = SystemMotionAllowance.platformSdk
    private lateinit var context: Context
    private lateinit var power: PowerManager
    private lateinit var battery: BatteryManager

    @Before
    fun setUp() {
        power = mockk()
        battery = mockk()
        context = mockk()
        every { context.getSystemService(Context.POWER_SERVICE) } returns power
        every { context.getSystemService(Context.BATTERY_SERVICE) } returns battery
        every { power.isPowerSaveMode } returns false
        every { power.currentThermalStatus } returns 0
        every { battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) } returns 80
        every { battery.isCharging } returns false
        mockkStatic(ValueAnimator::class)
        every { ValueAnimator.areAnimatorsEnabled() } returns true
        SystemMotionAllowance.platformSdk = { 34 }
    }

    @After
    fun tearDown() {
        SystemMotionAllowance.platformSdk = realSdk
        unmockkAll()
    }

    private fun allows() = SystemMotionAllowance.allows(context)

    @Test
    fun anOrdinaryPhoneAllowsMotion() {
        assertWithMessage("baseline").that(allows()).isTrue()
    }

    @Test
    fun batterySaverStopsIt() {
        every { power.isPowerSaveMode } returns true
        assertWithMessage("battery saver on").that(allows()).isFalse()
    }

    @Test
    fun animationsSwitchedOffStopIt() {
        // Developer options' animator scale 0, or the accessibility "Remove animations".
        every { ValueAnimator.areAnimatorsEnabled() } returns false
        assertWithMessage("animators off").that(allows()).isFalse()
    }

    @Test
    fun aHotPhoneStopsItAtSevereButNotModerate() {
        every { power.currentThermalStatus } returns PowerManager.THERMAL_STATUS_SEVERE
        assertWithMessage("thermal SEVERE").that(allows()).isFalse()
        every { power.currentThermalStatus } returns PowerManager.THERMAL_STATUS_MODERATE
        assertWithMessage("thermal MODERATE (an S25 Ultra under ordinary load)").that(allows()).isTrue()
    }

    @Test
    fun aLowBatteryStopsItUnlessCharging() {
        every { battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) } returns MotionAllowance.LOW_BATTERY_PERCENT
        assertWithMessage("low battery, not charging").that(allows()).isFalse()
        every { battery.isCharging } returns true
        assertWithMessage("low battery, charging").that(allows()).isTrue()
    }

    @Test
    fun anUnreportedBatteryLevelDoesNotLimit() {
        // Integer.MIN_VALUE: the property is not supported; 0 on some emulators.
        every { battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) } returns Int.MIN_VALUE
        assertWithMessage("capacity not reported").that(allows()).isTrue()
        every { battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) } returns 0
        assertWithMessage("capacity 0").that(allows()).isTrue()
    }

    @Test
    fun belowAndroid10ItNeverMoves() {
        SystemMotionAllowance.platformSdk = { 28 }
        assertWithMessage("API 28").that(allows()).isFalse()
    }
}
