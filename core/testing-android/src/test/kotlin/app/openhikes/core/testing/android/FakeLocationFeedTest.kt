package app.openhikes.core.testing.android

import app.openhikes.core.model.LocationFix
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

/** [FakeLocationFeed.hasHandledEveryFix], which journeys wait on before they move the clock on. */
@OptIn(ExperimentalCoroutinesApi::class)
class FakeLocationFeedTest {
    private val feed = FakeLocationFeed()

    @Test
    fun aFixCountsAsHandledOnlyOnceEveryCollectorIsDoneWithIt() = runTest {
        val slowHandling = CompletableDeferred<Unit>()
        val handled = mutableListOf<LocationFix>()
        backgroundScope.launch { feed.fixes.collect { handled += it } }
        backgroundScope.launch { feed.fixes.collect { slowHandling.await() } }
        runCurrent()
        assertThat(feed.hasHandledEveryFix()).isTrue()

        feed.emitFix(FIX)
        runCurrent()
        assertThat(handled).containsExactly(FIX)
        assertThat(feed.hasHandledEveryFix()).isFalse()

        slowHandling.complete(Unit)
        runCurrent()
        assertThat(feed.hasHandledEveryFix()).isTrue()
    }

    @Test
    fun aCollectorThatStoppedIsNotWaitedFor() = runTest {
        val collecting = backgroundScope.launch { feed.fixes.collect { awaitCancellation() } }
        runCurrent()
        feed.emitFix(FIX)
        runCurrent()
        assertThat(feed.hasHandledEveryFix()).isFalse()

        collecting.cancel()
        runCurrent()
        assertThat(feed.hasHandledEveryFix()).isTrue()
    }

    @Test
    fun aCollectorThatStartsLaterWaitsOnlyForFixesEmittedSince() = runTest {
        feed.emitFix(FIX)
        backgroundScope.launch { feed.fixes.collect {} }
        runCurrent()

        assertThat(feed.hasHandledEveryFix()).isTrue()
    }

    private companion object {
        val FIX = LocationFix(
            latitude = 47.718,
            longitude = 12.83,
            timestampEpochMillis = 0L,
            horizontalAccuracyMeters = 5.0
        )
    }
}
