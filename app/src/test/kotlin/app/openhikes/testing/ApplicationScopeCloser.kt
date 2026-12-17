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
 * Waiting runs [idleMainLooper] between checks, because a cancelled child resuming on
 * `Dispatchers.Main` needs the main looper this wait would otherwise block. A child still running
 * after [timeoutMillis] fails the test that started it, naming the child, instead of a later one.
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
        while (true) {
            idleMainLooper()
            if (completed.await(POLL_MILLIS, TimeUnit.MILLISECONDS)) return
            if (System.nanoTime() >= deadline) {
                throw AssertionError(
                    "The application scope still had running children ${timeoutMillis}ms after the test " +
                        "ended: ${job.children.toList()}"
                )
            }
        }
    }

    private companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 10_000L
        const val POLL_MILLIS = 5L
    }
}
