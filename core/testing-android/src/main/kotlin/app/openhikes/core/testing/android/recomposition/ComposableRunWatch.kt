package app.openhikes.core.testing.android.recomposition

import java.util.concurrent.CopyOnWriteArrayList

/**
 * Notes every composable under a package that runs while it is open, for a test that asserts a
 * change left part of the screen alone:
 *
 * ```
 * val shell = ComposableRunWatch.open("app.openhikes.shell.")
 * locationFeed.emit(fix)
 * composeRule.waitForIdle()
 * shell.close()
 * assertThat(shell.runs).isEmpty()
 * ```
 *
 * It counts bodies that ran, not ones Compose skipped, and it works alongside the recomposition
 * trace. Assert on an empty list only once the same assertion has been seen to fail.
 */
class ComposableRunWatch private constructor(private val packagePrefix: String) :
    AutoCloseable,
    ComposableTraceHub.Listener {
    private val noted = CopyOnWriteArrayList<String>()

    /** The composables that have run so far, each as `package.Function (File.kt:line)`. */
    val runs: List<String> get() = noted.toList()

    override fun composableStarted(name: String, dirty1: Int, dirty2: Int) {
        if (name.startsWith(packagePrefix)) noted += name
    }

    override fun composableEnded() = Unit

    override fun close() = ComposableTraceHub.remove(this)

    companion object {
        fun open(packagePrefix: String): ComposableRunWatch =
            ComposableRunWatch(packagePrefix).also(ComposableTraceHub::add)
    }
}
