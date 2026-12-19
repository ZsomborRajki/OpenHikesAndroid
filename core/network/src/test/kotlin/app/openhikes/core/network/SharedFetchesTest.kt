package app.openhikes.core.network

import com.google.common.truth.Truth.assertThat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SharedFetchesTest {
    private val scheduler = TestCoroutineScheduler()
    private val scope = CoroutineScope(Job() + StandardTestDispatcher(scheduler))
    private val inFlight = ConcurrentHashMap<String, Deferred<Int>>()
    private val runs = AtomicInteger(0)

    private fun lazyFetch(answer: Int): Deferred<Int> = scope.async(start = CoroutineStart.LAZY) {
        runs.incrementAndGet()
        answer
    }

    @Test
    fun callerWhoseRivalInsertedBetweenItsLookUpAndItsInsertJoinsTheRivalAndNeverRunsItsOwn() {
        val rival = CompletableDeferred<Int>()
        var own: Deferred<Int>? = null

        val joined = inFlight.joinOrStartSharedFetch("square") {
            // Another thread's caller wins the key after this caller's look-up missed it.
            inFlight["square"] = rival
            lazyFetch(answer = 2).also { own = it }
        }
        scheduler.advanceUntilIdle()

        assertThat(joined).isSameInstanceAs(rival)
        assertThat(inFlight["square"]).isSameInstanceAs(rival)
        assertThat(own?.isCancelled).isTrue()
        assertThat(runs.get()).isEqualTo(0)
    }

    @Test
    fun secondCallerJoinsTheFetchInFlightWhichLeavesTheMapWhenItCompletes() {
        val first = inFlight.joinOrStartSharedFetch("square") { lazyFetch(answer = 1) }
        val second = inFlight.joinOrStartSharedFetch("square") { lazyFetch(answer = 2) }

        assertThat(second).isSameInstanceAs(first)
        assertThat(inFlight["square"]).isSameInstanceAs(first)
        scheduler.advanceUntilIdle()

        assertThat(first.getCompleted()).isEqualTo(1)
        assertThat(runs.get()).isEqualTo(1)
        assertThat(inFlight).isEmpty()
    }

    @Test
    fun fetchThatCompletesLeavesALaterFetchForItsKeyInTheMap() {
        val first = inFlight.joinOrStartSharedFetch("square") { lazyFetch(answer = 1) }
        val later = CompletableDeferred<Int>()
        inFlight["square"] = later

        scheduler.advanceUntilIdle()

        assertThat(first.getCompleted()).isEqualTo(1)
        assertThat(inFlight["square"]).isSameInstanceAs(later)
    }
}
