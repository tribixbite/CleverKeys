package tribixbite.cleverkeys.testsupport

import net.bytebuddy.ByteBuddy
import net.bytebuddy.asm.AsmVisitorWrapper
import net.bytebuddy.dynamic.loading.ClassReloadingStrategy
import net.bytebuddy.implementation.MethodDelegation
import net.bytebuddy.implementation.bind.annotation.AllArguments
import net.bytebuddy.implementation.bind.annotation.Origin
import net.bytebuddy.implementation.bind.annotation.RuntimeType
import net.bytebuddy.implementation.bind.annotation.This
import net.bytebuddy.jar.asm.MethodVisitor
import net.bytebuddy.jar.asm.Opcodes
import net.bytebuddy.matcher.ElementMatchers.any
import net.bytebuddy.matcher.ElementMatchers.isAbstract
import net.bytebuddy.matcher.ElementMatchers.isDeclaredBy
import net.bytebuddy.matcher.ElementMatchers.isNative
import net.bytebuddy.matcher.ElementMatchers.isStatic
import net.bytebuddy.matcher.ElementMatchers.not
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Gives chosen android.jar stub classes working bodies, so the mock tier can run a framework
 * subclass's OWN code: `CleverKeysService`'s constructor (its field initialisers build the real
 * tile, rotation and minimize state machines) and its lifecycle overrides, every one of which
 * starts or ends with a `super` call into a stub that throws `RuntimeException("Stub!")`.
 *
 * What [install] does, per class, by redefining it in this JVM (byte-buddy, the agent MockK already
 * loads; `-XX:+EnableDynamicAgentLoading` is on the mock runner):
 *  - constructors: the stub's `throw new RuntimeException("Stub!")` after the super-constructor
 *    call is removed, so `CleverKeysService()` runs for real down to `Object()`;
 *  - instance methods declared by the class (with [delegateMethods]): recorded in [calls] and
 *    answered by [answer] if the test gave one, else the JVM default (null, 0, false), like AGP's
 *    `unitTests.returnDefaultValues`. That turns `super.onWindowHidden()` into a no-op and makes
 *    `isInputViewShown`, `currentInputConnection`, `requestHideSelf(0)` or `unregisterReceiver(r)`
 *    controllable and observable.
 *
 * MockK is unaffected: it still intercepts its own mocks (a later retransformation starts from the
 * redefined bytes). [uninstall] restores the original stub bytes, so the redefinition never leaks
 * into another test class in the same mock-tier JVM; call it from `@AfterClass`. Call [install]
 * again per test (the harness does): a MockK unmock of one of these classes reverts it.
 *
 * Single-threaded use only (the mock runner runs one test at a time).
 */
object FrameworkStubBodies {

    /** One call into a redefined framework method: its declaring class, name, receiver and arguments. */
    data class Call(val owner: Class<*>, val name: String, val self: Any?, val args: List<Any?>)

    /** Every call into a redefined method since the last [clear], in order. */
    val calls: MutableList<Call> = CopyOnWriteArrayList()

    private val answers = ConcurrentHashMap<String, (self: Any?, args: Array<Any?>) -> Any?>()
    private val installed = mutableListOf<Class<*>>()

    /**
     * Redefines [classes]: constructors always lose their throw; with [delegateMethods] every
     * non-abstract, non-native instance method declared there is routed through [calls]/[answer].
     */
    @Synchronized
    fun install(classes: List<Class<*>>, delegateMethods: Boolean = true) {
        // By reflection: install() returns java.lang.instrument.Instrumentation, which the unit-test
        // compile classpath (android.jar as the boot classpath) cannot see.
        Class.forName("net.bytebuddy.agent.ByteBuddyAgent").getMethod("install").invoke(null)
        // Redefined again on every call, not once: MockK un-mocking a class it retransformed (a
        // `mockk<Context>()` retransforms Context) puts back the stub bytes it started from.
        for (cls in classes) {
            var builder = ByteBuddy().redefine(cls)
                .visit(AsmVisitorWrapper.ForDeclaredMethods().constructor(any(), StubConstructorStripper))
            if (delegateMethods) {
                builder = builder
                    .method(isDeclaredBy<net.bytebuddy.description.method.MethodDescription>(cls)
                        .and(not(isAbstract())).and(not(isNative())).and(not(isStatic())))
                    .intercept(MethodDelegation.to(FrameworkStubDispatch::class.java))
            }
            builder.make().load(cls.classLoader, ClassReloadingStrategy.fromInstalledAgent())
            if (cls !in installed) installed += cls
        }
    }

    /** Puts back the original android.jar stub bytes of every class [install] redefined. */
    @Synchronized
    fun uninstall() {
        if (installed.isNotEmpty()) {
            ClassReloadingStrategy.fromInstalledAgent().reset(*installed.toTypedArray())
            installed.clear()
        }
        clear()
    }

    /** Forgets the recorded calls and the answers (between tests). */
    fun clear() {
        calls.clear()
        answers.clear()
    }

    /** Answers every call of a redefined method named [name] (any declaring class, any overload). */
    fun answer(name: String, fn: (self: Any?, args: Array<Any?>) -> Any?) {
        answers[name] = fn
    }

    /** The calls of the method named [name], in order. */
    fun callsOf(name: String): List<Call> = calls.filter { it.name == name }

    internal fun dispatch(self: Any?, method: Method, args: Array<Any?>): Any? {
        calls += Call(method.declaringClass, method.name, self, args.toList())
        answers[method.name]?.let { return it(self, args) }
        return defaultFor(method.returnType)
    }

    private fun defaultFor(type: Class<*>): Any? = when (type) {
        java.lang.Boolean.TYPE -> false
        java.lang.Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        java.lang.Short.TYPE -> 0.toShort()
        java.lang.Byte.TYPE -> 0.toByte()
        java.lang.Character.TYPE -> '\u0000'
        else -> null
    }

    /**
     * Drops `new RuntimeException("Stub!"); throw` from a stub constructor (it follows the
     * super-constructor call) and returns instead. A constructor with any other shape passes through.
     */
    private object StubConstructorStripper : AsmVisitorWrapper.ForDeclaredMethods.MethodVisitorWrapper {
        override fun wrap(
            instrumentedType: net.bytebuddy.description.type.TypeDescription,
            instrumentedMethod: net.bytebuddy.description.method.MethodDescription,
            methodVisitor: MethodVisitor,
            implementationContext: net.bytebuddy.implementation.Implementation.Context,
            typePool: net.bytebuddy.pool.TypePool,
            writerFlags: Int,
            readerFlags: Int,
        ): MethodVisitor = object : MethodVisitor(Opcodes.ASM9, methodVisitor) {
            /** Inside the `new RuntimeException("Stub!")` sequence: its instructions are dropped. */
            private var inStubThrow = false

            override fun visitTypeInsn(opcode: Int, type: String) {
                if (opcode == Opcodes.NEW && type == "java/lang/RuntimeException") inStubThrow = true
                else super.visitTypeInsn(opcode, type)
            }

            override fun visitInsn(opcode: Int) {
                when {
                    inStubThrow && opcode == Opcodes.DUP -> Unit
                    inStubThrow && opcode == Opcodes.ATHROW -> {
                        inStubThrow = false
                        super.visitInsn(Opcodes.RETURN)
                    }
                    else -> super.visitInsn(opcode)
                }
            }

            override fun visitLdcInsn(value: Any?) {
                if (!inStubThrow) super.visitLdcInsn(value)
            }

            override fun visitMethodInsn(opcode: Int, owner: String, name: String, descriptor: String, isInterface: Boolean) {
                if (inStubThrow && owner == "java/lang/RuntimeException") return
                super.visitMethodInsn(opcode, owner, name, descriptor, isInterface)
            }
        }
    }
}

/**
 * The byte-buddy delegation target of [FrameworkStubBodies]: one static method, so the binder has
 * exactly one candidate. `@Origin(cache = false)`: a cached Method would add a static field, which a
 * redefinition may not do.
 */
object FrameworkStubDispatch {
    @JvmStatic
    @RuntimeType
    fun dispatch(
        @This self: Any?,
        @Origin(cache = false) method: Method,
        @AllArguments args: Array<Any?>,
    ): Any? = FrameworkStubBodies.dispatch(self, method, args)
}
