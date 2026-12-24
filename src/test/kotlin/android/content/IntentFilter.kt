package android.content

/**
 * Test-classpath replacement for the SDK stub `android.content.IntentFilter`, whose constructor
 * throws `RuntimeException("Stub!")` in `android.jar`: code that builds its filter in place (the
 * clipboard service's sanitization-rules receiver) could not reach `registerReceiver` in a JVM
 * test. Works as `android/content/ContentValues.kt` does. It mirrors the AOSP class's action
 * list, all the tests use. Do not add behavior the on-device class does not have.
 */
open class IntentFilter() {
    private val actions = ArrayList<String>()

    constructor(action: String) : this() {
        addAction(action)
    }

    fun addAction(action: String) {
        if (action !in actions) actions += action
    }

    fun hasAction(action: String?): Boolean = action in actions
    fun countActions(): Int = actions.size
    fun getAction(index: Int): String = actions[index]
}
