package tribixbite.cleverkeys.swipe

import android.content.Context
import android.os.Handler
import io.mockk.every
import io.mockk.mockk
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.PredictionTaskRunner
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * A [CtcEngineAdapter] for mock-tier tests, allocated without its constructor (which builds a
 * main-looper Handler and the ORT environment) with only the fields the load latch and
 * [CtcEngineAdapter.decodeAsync] touch seeded. Everything else stays null, so a path that reaches
 * for another field fails loudly naming it. The decode worker is [worker] and main-thread posts
 * land in [main]; both run only when the test drains them.
 */
internal class CtcAdapterHarness(private val context: Context) {

    /** Runs queued tasks on the calling thread when asked; a cancelled FutureTask runs as a no-op. */
    class QueueExecutor : AbstractExecutorService() {
        val queue = ArrayList<Runnable>()
        private var shut = false
        override fun execute(command: Runnable) { queue += command }
        override fun shutdown() { shut = true }
        override fun shutdownNow(): MutableList<Runnable> { shut = true; return queue.toMutableList().also { queue.clear() } }
        override fun isShutdown() = shut
        override fun isTerminated() = shut && queue.isEmpty()
        override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
        fun runAll() { while (queue.isNotEmpty()) queue.removeAt(0).run() }
    }

    val worker = QueueExecutor()
    val main = ArrayList<Runnable>()

    fun drainMain() { while (main.isNotEmpty()) main.removeAt(0).run() }

    fun adapter(): CtcEngineAdapter {
        val a = ObjenesisStd().newInstance(CtcEngineAdapter::class.java)
        a.setField("context", context)
        // The access-ordered two-session map is an anonymous LinkedHashMap subclass.
        val modelsField = CtcEngineAdapter::class.java.getDeclaredField("emissionModels")
        val ctor = modelsField.type.declaredConstructors.single().apply { isAccessible = true }
        a.setField("emissionModels", if (ctor.parameterCount == 0) ctor.newInstance() else ctor.newInstance(a))
        a.setField("modelLoadAttempts", HashMap<String, Int>())
        a.setField("modelSourceIds", java.util.concurrent.ConcurrentHashMap<String, String>())
        a.setField("deadModelAssets", java.util.Collections.synchronizedSet(HashSet<String>()))
        a.setField("decodeGeneration", AtomicLong(0))
        a.setField("tasks", PredictionTaskRunner(worker))
        val handler = mockk<Handler>(relaxed = true)
        every { handler.post(any()) } answers { main += firstArg<Runnable>(); true }
        a.setField("mainHandler", handler)
        return a
    }

    companion object {
        /** One encoder load through the real private `modelOrNull` (the decode thread's call). */
        fun loadModel(adapter: CtcEngineAdapter, language: String): Any? =
            CtcEngineAdapter::class.java.getDeclaredMethod("modelOrNull", String::class.java)
                .apply { isAccessible = true }
                .invoke(adapter, language)

        fun Any.setField(name: String, value: Any?) {
            var cls: Class<*>? = javaClass
            while (cls != null) {
                val f = cls.declaredFields.firstOrNull { it.name == name }
                if (f != null) {
                    f.isAccessible = true
                    f.set(this, value)
                    return
                }
                cls = cls.superclass
            }
            error("no field $name on ${javaClass.name}")
        }
    }
}
