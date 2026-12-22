package app.openhikes.core.map

import app.openhikes.core.common.OpenHikesClock
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LiveMapTileRetriesTest {
    private fun TestScope.retries() = LiveMapTileRetries(
        object : OpenHikesClock {
            override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)
        }
    )

    @Test
    fun theDelayGrowsUpToFiveMinutes() = runTest {
        val retries = retries()
        backgroundScope.launch { retries.keepInSight() }
        val askedAt = mutableListOf<Long>()
        backgroundScope.launch {
            retries.untilReadable<Unit> {
                askedAt += testScheduler.currentTime / 1_000
                throw TileUnavailableException("busy")
            }
        }

        testScheduler.advanceTimeBy(20.minutes)

        assertThat(askedAt.zipWithNext { earlier, later -> later - earlier })
            .containsExactly(61L, 122L, 244L, 300L, 300L).inOrder()
        assertThat(askedAt.first()).isEqualTo(0L)
    }

    @Test
    fun aTileTurnedAwayByItsServersPauseIsAskedForWhenThatEndsAndHasNotFailed() = runTest {
        val retries = retries()
        backgroundScope.launch { retries.keepInSight() }
        val askedAt = mutableListOf<Long>()
        val hadFailed = mutableListOf<Boolean>()
        backgroundScope.launch {
            retries.untilReadable<Unit> { hasFailed ->
                askedAt += testScheduler.currentTime / 1_000
                hadFailed += hasFailed
                throw TileUnavailableException("busy", pausedForMillis = 4_000L.takeIf { askedAt.size == 2 })
            }
        }

        testScheduler.advanceTimeBy(4.minutes)

        assertThat(askedAt).containsExactly(0L, 61L, 66L, 188L).inOrder()
        assertThat(hadFailed).containsExactly(false, true, true, true).inOrder()
    }

    @Test
    fun aTileOnlyTurnedAwayByAPauseHasNotFailedYet() = runTest {
        val retries = retries()
        backgroundScope.launch { retries.keepInSight() }
        val hadFailed = mutableListOf<Boolean>()
        backgroundScope.launch {
            retries.untilReadable<Unit> { hasFailed ->
                hadFailed += hasFailed
                throw TileUnavailableException("busy", pausedForMillis = 4_000L.takeIf { hadFailed.size == 1 })
            }
        }

        testScheduler.advanceTimeBy(1.minutes + 10.seconds)

        assertThat(hadFailed).containsExactly(false, false, true).inOrder()
    }

    @Test
    fun aTileWhoseTurnPassedOutOfSightIsAskedForAtOnceOnReturn() = runTest {
        val retries = retries()
        val shown = backgroundScope.launch { retries.keepInSight() }
        var asked = 0
        backgroundScope.launch {
            retries.untilReadable<Unit> {
                asked++
                throw TileUnavailableException("busy")
            }
        }
        testScheduler.advanceTimeBy(30.seconds)
        shown.cancel()
        testScheduler.advanceTimeBy(3.hours)
        assertThat(asked).isEqualTo(1)

        backgroundScope.launch { retries.keepInSight() }
        testScheduler.runCurrent()

        assertThat(asked).isEqualTo(2)
    }

    @Test
    fun aMapStaysInSightWhileAnotherLeaves() = runTest {
        val retries = retries()
        val leaving = backgroundScope.launch { retries.keepInSight() }
        testScheduler.runCurrent()
        backgroundScope.launch { retries.keepInSight() }
        leaving.cancel()
        var runs = 0
        backgroundScope.launch { retries.whileInSight { runs++ } }

        testScheduler.runCurrent()

        assertThat(runs).isEqualTo(1)
    }

    @Test
    fun aTileThatFailedForWantOfAConnectionFailsAtOnce() = runTest {
        val retries = retries()

        val failure = runCatching {
            retries.untilReadable<Unit> { throw TileUnavailableException("offline", isOffline = true) }
        }.exceptionOrNull()

        assertThat(failure).isInstanceOf(TileUnavailableException::class.java)
    }
}
