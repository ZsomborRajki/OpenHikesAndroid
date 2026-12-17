package app.openhikes.testing

import com.google.common.truth.Truth.assertThat
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertThrows
import org.junit.Test

class ApplicationScopeCloserTest {
    @Test
    fun closeCancelsEveryTrackedScopeAndWaitsForItsChildren() {
        val closer = ApplicationScopeCloser(idleMainLooper = {})
        val first = newScope()
        val second = newScope()
        closer.track(first)
        closer.track(second)
        var cleanedUp = false
        val started = CompletableDeferred<Unit>()
        second.launch {
            try {
                started.complete(Unit)
                awaitCancellation()
            } finally {
                cleanedUp = true
            }
        }
        runBlocking { withTimeout(WAIT_MILLIS) { started.await() } }

        closer.close()

        assertThat(first.coroutineContext.job.isCompleted).isTrue()
        assertThat(second.coroutineContext.job.isCompleted).isTrue()
        assertThat(cleanedUp).isTrue()
    }

    @Test
    fun closeKeepsIdlingTheMainLooperUntilTheChildrenFinish() {
        val mainWork = CompletableDeferred<Unit>()
        var idles = 0
        val closer = ApplicationScopeCloser(idleMainLooper = {
            idles++
            mainWork.complete(Unit)
        })
        val scope = newScope().also(closer::track)
        val started = CompletableDeferred<Unit>()
        scope.launch {
            try {
                started.complete(Unit)
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { mainWork.await() }
            }
        }
        runBlocking { withTimeout(WAIT_MILLIS) { started.await() } }

        closer.close()

        assertThat(idles).isAtLeast(1)
        assertThat(scope.coroutineContext.job.isCompleted).isTrue()
    }

    @Test
    fun closeFailsWhenAChildOutlivesTheTimeLimit() {
        val closer = ApplicationScopeCloser(timeoutMillis = SHORT_TIMEOUT_MILLIS, idleMainLooper = {})
        val scope = newScope().also(closer::track)
        val release = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        scope.launch {
            withContext(NonCancellable) {
                started.complete(Unit)
                release.await()
            }
        }
        runBlocking { withTimeout(WAIT_MILLIS) { started.await() } }

        val failure = assertThrows(AssertionError::class.java) { closer.close() }

        assertThat(failure).hasMessageThat().contains("still had running children")
        release.complete(Unit)
    }

    @Test
    fun closeFailureShowsWhereABlockedChildIsStuck() {
        val closer = ApplicationScopeCloser(timeoutMillis = SHORT_TIMEOUT_MILLIS, idleMainLooper = {})
        val scope = newScope().also(closer::track)
        val release = CountDownLatch(1)
        val started = CompletableDeferred<Unit>()
        scope.launch {
            started.complete(Unit)
            blockUntil(release)
        }
        runBlocking { withTimeout(WAIT_MILLIS) { started.await() } }

        val failure = assertThrows(AssertionError::class.java) { closer.close() }

        release.countDown()
        assertThat(failure).hasMessageThat().contains("DefaultDispatcher-worker")
        assertThat(failure).hasMessageThat().contains("blockUntil")
    }

    @Test
    fun closeForgetsScopesItHasAlreadyEnded() {
        var idles = 0
        val closer = ApplicationScopeCloser(idleMainLooper = { idles++ })
        closer.track(newScope())
        closer.close()
        val idlesAfterFirstClose = idles

        closer.close()

        assertThat(idles).isEqualTo(idlesAfterFirstClose)
    }

    private fun blockUntil(release: CountDownLatch) {
        release.await(WAIT_MILLIS, TimeUnit.MILLISECONDS)
    }

    /** A real thread pool, like the application scope's: the closer must wait for work it cannot run itself. */
    @Suppress("InjectDispatcher")
    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private companion object {
        const val WAIT_MILLIS = 10_000L
        const val SHORT_TIMEOUT_MILLIS = 100L
    }
}
