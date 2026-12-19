package app.openhikes.core.testing.recomposition

/**
 * The statement of a test that was under way when something ran: the method JUnit called on the
 * test class, and the line of that method's own body the thread had reached.
 */
data class TestStepFrame(val className: String, val methodName: String, val fileName: String?, val line: Int)

/**
 * Finds the test statement on a call stack, so a recomposition can be credited to the step that
 * caused it without the test saying where its steps begin.
 *
 * A Robolectric test runs on the main thread and Compose's test clock composes on the thread that
 * advances it, so the test method is on the stack of every composition its statements cause. JUnit
 * calls every `@Test`, `@Before` and `@After` method through `FrameworkMethod$1.runReflectiveCall`,
 * which makes the frame under that call the method, whatever rules and runners sit above it.
 *
 * The line is the innermost one that belongs to that method: its own frame, or a lambda written in
 * it (`runTest { … }`, `scenario.onActivity { … }`). A helper the method calls stays one step, at
 * the line that calls it, because that is the statement a reader of the test sees. Frames inside
 * the composition itself are not looked at: a content lambda written in the test
 * (`setContent { … }`) is what ran, not the statement that made it run.
 */
object TestStepLocator {
    private const val JUNIT_CALL_CLASS = "org.junit.runners.model.FrameworkMethod$1"
    private const val JUNIT_CALL_METHOD = "runReflectiveCall"
    private const val COMPOSE_RUNTIME = "androidx.compose.runtime."
    private val reflectionPackages = listOf("java.lang.reflect.", "jdk.internal.reflect.", "sun.reflect.")

    /** [stack] as `Throwable.getStackTrace` gives it, innermost frame first. Null when no test method is on it. */
    fun locate(stack: Array<StackTraceElement>): TestStepFrame? {
        val junitCall = stack.indexOfFirst { it.className == JUNIT_CALL_CLASS && it.methodName == JUNIT_CALL_METHOD }
        var index = junitCall - 1
        while (index >= 0 && reflectionPackages.any { stack[index].className.startsWith(it) }) index--
        if (index < 0) return null
        val method = stack[index]
        var composing = index
        while (composing >= 0 && !stack[composing].className.startsWith(COMPOSE_RUNTIME)) composing--
        val innermost = stack.slice(composing + 1..index).first { it.belongsTo(method) }
        return TestStepFrame(
            className = method.className,
            methodName = method.methodName,
            fileName = method.fileName,
            line = innermost.lineNumber
        )
    }

    /**
     * Whether this frame is [method] or a lambda written in it. Kotlin compiles a lambda to a
     * method of the same class named `method$lambda$0`, and a suspending one to a class named
     * `Outer$method$1`.
     */
    private fun StackTraceElement.belongsTo(method: StackTraceElement): Boolean {
        if (lineNumber <= 0 || fileName != method.fileName) return false
        val sameClass = className == method.className &&
            (methodName == method.methodName || methodName.startsWith(method.methodName + "\$lambda"))
        return sameClass || className.startsWith(method.className + "$" + method.methodName + "$")
    }
}
