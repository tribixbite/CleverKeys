package android.util

/**
 * Test-classpath replacement for the SDK stub `android.util.LruCache` (the
 * `android.graphics.PointF` pattern: both custom runners put compiled test classes
 * BEFORE `android.jar`, so this functional access-ordered LRU wins at runtime).
 *
 * Needed so `LayoutModifier.modify_layout`'s cache (audit H-5: name-keyed collision)
 * can be exercised on the JVM instead of dying in the throwing stub constructor.
 * Mirrors the AOSP class as consumed by production code — synchronized get/put with
 * access-order eviction at [maxSize]. Do not add behaviour the on-device class does
 * not have.
 */
open class LruCache<K : Any, V : Any>(private val maxSize: Int) {

    private val map = LinkedHashMap<K, V>(0, 0.75f, true)

    /** The weight of one entry in the unit of [maxSize]; 1 unless overridden, as in AOSP. */
    protected open fun sizeOf(key: K, value: V): Int = 1

    private fun weight(): Int = map.entries.sumOf { sizeOf(it.key, it.value) }

    @Synchronized
    fun get(key: K): V? = map[key]

    @Synchronized
    fun put(key: K, value: V): V? {
        val previous = map.put(key, value)
        while (map.isNotEmpty() && weight() > maxSize) {
            val eldest = map.entries.iterator()
            eldest.next()
            eldest.remove()
        }
        return previous
    }

    @Synchronized
    fun remove(key: K): V? = map.remove(key)

    @Synchronized
    fun evictAll() {
        map.clear()
    }

    @Synchronized
    fun size(): Int = weight()

    @Synchronized
    fun snapshot(): Map<K, V> = LinkedHashMap(map)
}
