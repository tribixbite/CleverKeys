package tribixbite.cleverkeys

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [ScreenHeightCache] (pre-tag latency audit 2026-12-02): the usable screen height is read (on
 * API 30+ a window-manager binder call) once per screen configuration, not on every layout pass
 * of the IME window.
 */
class ScreenHeightCacheTest {

    private val cache = ScreenHeightCache()
    private var reads = 0
    private var value = 2_200
    private val read: () -> Int = { reads++; value }

    private val portrait = ScreenHeightCache.Key(1, 411, 891, 420)
    private val landscape = ScreenHeightCache.Key(2, 891, 411, 420)

    @Test
    fun layoutPassesWithNothingChangedReadOnce() {
        repeat(50) { assertEquals(2_200, cache.get(portrait, read)) }
        assertEquals("one window-metrics read for 50 layout passes", 1, reads)
    }

    @Test
    fun anotherScreenConfigurationReadsAgain() {
        cache.get(portrait, read)
        value = 1_000
        assertEquals(1_000, cache.get(landscape, read))
        assertEquals(1_000, cache.get(landscape, read))
        assertEquals(2, reads)
        assertEquals("a density change is another screen", 1_000, cache.get(portrait.copy(densityDpi = 480), read))
        assertEquals(3, reads)
    }

    @Test
    fun aConfigurationChangeDropsTheCachedHeight() {
        cache.get(portrait, read)
        value = 2_100
        cache.invalidate()
        assertEquals("same key, read again after the change", 2_100, cache.get(portrait, read))
        assertEquals(2, reads)
    }

    @Test
    fun anUnknownHeightIsNotKept() {
        value = 0
        assertEquals(0, cache.get(portrait, read))
        value = 2_200
        assertEquals(2_200, cache.get(portrait, read))
        assertEquals(2, reads)
    }
}
