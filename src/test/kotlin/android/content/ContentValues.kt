package android.content

/**
 * Test-classpath replacement for the SDK stub `android.content.ContentValues`, whose constructor
 * throws `RuntimeException("Stub!")` in `android.jar`; `mockkConstructor` cannot help, it still
 * runs the original constructor. A database write that builds its values in place (Pin, Add to
 * To-dos) could therefore not run in a JVM test.
 *
 * Works as `android/graphics/PointF.kt` does: the runners put the compiled test classes before
 * `android.jar`. It mirrors the AOSP class, a map from column name to value, as far as the
 * databases use it. Do not add behavior the on-device class does not have.
 */
class ContentValues() {
    private val values = LinkedHashMap<String, Any?>()

    fun put(key: String, value: String?) { values[key] = value }
    fun put(key: String, value: Int?) { values[key] = value }
    fun put(key: String, value: Long?) { values[key] = value }
    fun put(key: String, value: Double?) { values[key] = value }
    fun put(key: String, value: Float?) { values[key] = value }
    fun put(key: String, value: Boolean?) { values[key] = value }
    fun put(key: String, value: ByteArray?) { values[key] = value }
    fun putNull(key: String) { values[key] = null }

    fun get(key: String): Any? = values[key]
    fun containsKey(key: String): Boolean = values.containsKey(key)
    fun keySet(): Set<String> = values.keys
    fun size(): Int = values.size

    override fun toString(): String = values.entries.joinToString(" ") { "${it.key}=${it.value}" }
}
