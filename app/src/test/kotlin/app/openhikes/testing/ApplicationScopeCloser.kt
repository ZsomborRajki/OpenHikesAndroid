package app.openhikes.testing

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.job

/**
 * Cancels the application coroutine scopes a Robolectric test created, and waits for their
 * children to finish while the test's Android environment still exists.
 *
 * The application scope's collectors register receivers, publish shortcuts, and read settings on
 * [kotlinx.coroutines.Dispatchers.Default]. Left running, one that starts or wakes up after
 * Robolectric has torn the environment down touches a dead `ActivityThread` and throws, and
 * kotlinx-coroutines-test reports that exception against whichever later test calls `runTest`.
 *
 * A scope whose children are already done returns at once, without running the main looper's
 * leftover work. Otherwise waiting runs [idleMainLooper] between checks, because a cancelled
 * child resuming on `Dispatchers.Main` needs the main looper this wait would otherwise block. The
 * wait cannot deadlock on the main thread, and it costs nothing once the children are done. A
 * child still running after [timeoutMillis] fails the test that started it, naming the child, instead of a later one.
 */
class ApplicationScopeCloser(
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
    private val idleMainLooper: () -> Unit
) {
    private val scopes = mutableListOf<CoroutineScope>()

    fun track(scope: CoroutineScope) {
        synchronized(scopes) { scopes += scope }
    }

    fun close() {
        val jobs = synchronized(scopes) { scopes.map { it.coroutineContext.job }.also { scopes.clear() } }
        jobs.forEach { it.cancel(CancellationException("The Robolectric test that owns this scope ended")) }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        jobs.forEach { awaitCompletion(it, deadline) }
    }

    private fun awaitCompletion(job: Job, deadline: Long) {
        val completed = CountDownLatch(1)
        job.invokeOnCompletion { completed.countDown() }
        while (!completed.await(0, TimeUnit.MILLISECONDS)) {
            idleMainLooper()
            if (completed.await(POLL_MILLIS, TimeUnit.MILLISECONDS)) return
            if (System.nanoTime() >= deadline) {
                throw AssertionError(
                    "The application scope still had running children ${timeoutMillis}ms after the test " +
                        "ended: ${job.children.toList()}${busyWorkerStacks()}"
                )
            }
        }
    }

    /**
     * A coroutine's own description names no code, so the failure also prints every coroutine
     * worker thread that is busy rather than parked: a child stuck in blocking code shows up there
     * with the call that holds it.
     */
    private fun busyWorkerStacks(): String = Thread.getAllStackTraces()
        .filter { (thread, stack) -> thread.name.startsWith(WORKER_PREFIX) && !isParked(stack) }
        .entries
        .joinToString(separator = "") { (thread, stack) ->
            "\n\n${thread.name}:" + stack.take(MAX_FRAMES).joinToString(separator = "") { "\n\tat $it" }
        }

    private fun isParked(stack: Array<StackTraceElement>): Boolean =
        stack.any { it.className.startsWith(SCHEDULER_PACKAGE) && it.methodName == "park" }

    private companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 10_000L
        const val POLL_MILLIS = 5L
        const val MAX_FRAMES = 20
        const val WORKER_PREFIX = "DefaultDispatcher-worker"
        const val SCHEDULER_PACKAGE = "kotlinx.coroutines.scheduling."
    }
}
