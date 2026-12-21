package app.openhikes.core.testing.android.recomposition

import app.openhikes.core.testing.recomposition.RecompositionTraceRow
import app.openhikes.core.testing.recomposition.TestStepFrame
import app.openhikes.core.testing.recomposition.TestStepLocator
import java.io.File
import java.util.UUID
import org.junit.Test

/**
 * Records which of the app's composables each statement of each Robolectric test made run, and
 * why, when a test JVM is started with [DIRECTORY_PROPERTY]. Without it nothing here is installed.
 *
 * This is the Android counterpart of the iOS app's `Scripts/render-trace.sh`, and it measures the
 * same thing from the same kind of source: markers the framework emits around every body it
 * evaluates. It needs no device, because the Robolectric tier composes the real screens, and no
 * change to a test, because [RecompositionTracePlugin] starts it before each one and the statement
 * that caused a composition is on the composing thread's stack ([TestStepLocator]).
 *
 * A JVM writes one file of [RecompositionTraceRow]s; `RecompositionTraceReport` in `:core:testing`
 * turns the files of a run into `report.md` and `recompositions.tsv`.
 */
object RecompositionTraceRecorder {
    /** System property naming the folder raw traces are written to. */
    const val DIRECTORY_PROPERTY = "openhikes.recompositionTrace.dir"
    private const val APP_PACKAGE = "app.openhikes."

    private var session: TraceSession? = null

    /** Called by [RecompositionTracePlugin] as Robolectric sets up each test. */
    @JvmStatic
    @Synchronized
    fun beginTest() {
        val directory = System.getProperty(DIRECTORY_PROPERTY)?.takeIf { it.isNotEmpty() } ?: return
        val current = session ?: TraceSession(File(directory), APP_PACKAGE).also { started ->
            session = started
            Runtime.getRuntime().addShutdownHook(Thread(started::finishTest))
        }
        current.beginTest()
    }
}

/** The trace of one test JVM: the test under way, the step it has reached, and the file they go to. */
internal class TraceSession(directory: File, packagePrefix: String) {
    private class Step(val frame: TestStepFrame?, val tallies: List<RunTally>)

    private val file = File(directory, "trace-${UUID.randomUUID()}.tsv")
    private val moduleDirectory = File("").absolutePath
    private val ledger = RunLedger(packagePrefix, ::passStarted)
    private val testMethods = HashMap<Pair<String, String>, Boolean>()

    private var testRun = 0
    private var testClass = ""
    private var testMethod = ""
    private val steps = ArrayList<Step>()
    private var frame: TestStepFrame? = null
    private var stepOpen = false

    @Synchronized
    fun beginTest() {
        finishTest()
        testRun++
        ledger.reset()
        CompositionWatches.add(ledger)
        ComposableTraceHub.add(ledger)
    }

    /** Stops following composition, once the last test has been written. */
    fun close() {
        finishTest()
        ComposableTraceHub.remove(ledger)
        CompositionWatches.remove(ledger)
    }

    /** Writes the test under way. Also the JVM's shutdown hook, for the last test it ran. */
    @Synchronized
    fun finishTest() {
        closeStep()
        if (steps.isEmpty()) return
        file.parentFile?.mkdirs()
        file.appendText(steps.withIndex().joinToString("") { (index, step) -> step.encode(index + 1) })
        steps.clear()
        testClass = ""
        testMethod = ""
    }

    /**
     * A composition pass is starting on this thread. Passes that start from the same statement of
     * the test are one step.
     */
    private fun passStarted() {
        CompositionWatches.attachToRunningRecomposers()
        val reached = TestStepLocator.locate(Thread.currentThread().stackTrace)
        synchronized(this) {
            if (stepOpen && reached == frame) return
            closeStep()
            frame = reached
            stepOpen = true
        }
    }

    private fun closeStep() {
        if (!stepOpen) return
        stepOpen = false
        val tallies = ledger.drain()
        if (tallies.isEmpty()) return
        steps += Step(frame, tallies)
        frame?.let(::nameTestBy)
    }

    /** The first statement names the class; the first inside a `@Test` method names the test. */
    private fun nameTestBy(reached: TestStepFrame) {
        if (testClass.isEmpty()) testClass = reached.className
        if (testMethod.isEmpty() && reached.isTestMethod()) {
            testClass = reached.className
            testMethod = reached.methodName
        }
    }

    /** `@Before` and `@After` methods are on the stack the same way; only a `@Test` names the test. */
    private fun TestStepFrame.isTestMethod(): Boolean = testMethods.getOrPut(className to methodName) {
        runCatching {
            Class.forName(className, false, Thread.currentThread().contextClassLoader)
                .declaredMethods.any { it.name == methodName && it.isAnnotationPresent(Test::class.java) }
        }.getOrDefault(false)
    }

    private fun Step.encode(index: Int): String = tallies.joinToString("") { tally ->
        RecompositionTraceRow(
            moduleDirectory = moduleDirectory,
            testClass = testClass,
            testMethod = testMethod,
            testRun = testRun,
            stepIndex = index,
            stepMethod = frame?.methodName.orEmpty(),
            fileName = frame?.sourcePath().orEmpty(),
            line = frame?.line ?: 0,
            composable = tally.composable,
            kind = tally.kind,
            cause = tally.cause,
            runs = tally.runs,
            instances = tally.instances,
            hottest = tally.hottest,
            arguments = tally.arguments,
            hottestForComposable = tally.hottestForComposable
        ).encode() + "\n"
    }

    /** The file as it sits under a source root: the class's package, then the name the compiler recorded. */
    private fun TestStepFrame.sourcePath(): String? = fileName?.let { name ->
        val packagePath = className.substringBeforeLast('.', "").replace('.', '/')
        if (packagePath.isEmpty()) name else "$packagePath/$name"
    }
}
