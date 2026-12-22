package app.openhikes.wear.complication

import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchFollowReading
import app.openhikes.core.model.WatchGlanceAsk
import app.openhikes.core.model.WatchMirrorPublication
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.wear.follow.TrailFollowState
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.WatchRecordingFixtures
import app.openhikes.wear.record.WatchRecordingState
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchComplicationSyncTest {
    private val watch = MutableStateFlow<WatchRecordingState>(WatchRecordingState.Loading)
    private val following = MutableStateFlow<TrailFollowState?>(null)
    private var wallMovedBy = 0L
    private var requests = 0

    private fun TestScope.started(): PhoneRecordingRepository {
        val clock = object : OpenHikesClock {
            override fun now(): Instant =
                Instant.ofEpochMilli(WatchRecordingFixtures.START_MILLIS + testScheduler.currentTime + wallMovedBy)

            override fun monotonicMillis(): Long = testScheduler.currentTime
        }
        val repository = PhoneRecordingRepository(FakeWearableMessageLink(), clock, backgroundScope)
        val hikeClock = HikeClock(clock)
        WatchComplicationSync(
            glances = WatchGlances(repository, watch, following, hikeClock),
            refresher = { requests += 1 },
            timer = { delay(it) },
            clock = hikeClock,
            scope = backgroundScope
        ).start()
        runCurrent()
        return repository
    }

    private fun TestScope.requestsAfter(millis: Long): Int {
        advanceTimeBy(millis)
        runCurrent()
        return requests
    }

    private fun push(state: WatchPhoneRecordingState, elapsedSeconds: Double, at: Long) = WearableMessage(
        sourceNodeId = "phone",
        path = WatchLinkPaths.RECORDING,
        payload = WatchLinkCodec.encodeRecording(
            WatchPhoneRecording(
                state = state,
                elapsedSeconds = elapsedSeconds,
                distanceMeters = 1_500.0,
                updatedAtEpochMillis = at
            )
        )
    )

    /** After a restart, an update, or the death of the process the face may show what was. */
    @Test
    fun aProcessAsksOnceAsSoonAsItKnowsWhatIsUnderWay() = runTest {
        started()
        assertThat(requests).isEqualTo(0)

        watch.value = WatchRecordingState.Idle()
        runCurrent()
        assertThat(requests).isEqualTo(1)
        assertThat(requestsAfter(24 * 60 * MINUTE)).isEqualTo(1)
    }

    @Test
    fun startPauseResumeAndStopEachReachTheFaceAtOnce() = runTest {
        watch.value = WatchRecordingState.Idle()
        started()
        advanceTimeBy(MINUTE)

        for ((index, state) in listOf(
            WatchRecordingFixtures.active(activeMillis = 0L),
            WatchRecordingFixtures.active(activeMillis = 0L, isPaused = true),
            WatchRecordingFixtures.active(activeMillis = 0L),
            WatchRecordingState.Idle()
        ).withIndex()) {
            watch.value = state
            runCurrent()
            assertThat(requests).isEqualTo(index + 2)
            advanceTimeBy(WatchGlanceAsk.SETTLE_MILLIS)
        }
        assertThat(requestsAfter(60 * MINUTE)).isEqualTo(5)
    }

    /**
     * The system may get the answer to the pause after the one to the stop. One more request, with no
     * other near it, makes the last word the newest.
     */
    @Test
    fun aStopSoonAfterAPauseIsSaidOnceMore() = runTest {
        watch.value = WatchRecordingFixtures.active(activeMillis = 0L)
        started()
        advanceTimeBy(MINUTE)
        watch.value = WatchRecordingFixtures.active(activeMillis = MINUTE, isPaused = true)
        advanceTimeBy(2_000L)
        watch.value = WatchRecordingState.Idle()
        runCurrent()
        assertThat(requests).isEqualTo(3)

        assertThat(requestsAfter(WatchGlanceAsk.SETTLE_MILLIS)).isEqualTo(4)
        assertThat(requestsAfter(60 * MINUTE)).isEqualTo(4)
    }

    @Test
    fun aChangeToAnotherTrailReachesTheFaceAtOnce() = runTest {
        watch.value = WatchRecordingState.Idle()
        following.value = follow(reachedEnd = false)
        started()
        advanceTimeBy(MINUTE)

        // As far from its end as the first, and no moment without a trail between them.
        following.value = follow(reachedEnd = false).copy(hikeId = "hike-2", title = "Lake")
        runCurrent()

        assertThat(requests).isEqualTo(2)
    }

    @Test
    fun anHoursWalkAsksNoMoreThanEveryFiveMinutes() = runTest {
        watch.value = WatchRecordingFixtures.active(activeMillis = 0L)
        started()
        var asked = 1
        // A fix a second, at 5 km/h: 250 m take three minutes.
        repeat(60 * 60) { second ->
            watch.value = WatchRecordingFixtures.active(activeMillis = 0L, distanceMeters = second * 5.0 / 3.6)
            advanceTimeBy(1_000L)
            runCurrent()
            if (requests > asked) {
                assertThat(testScheduler.currentTime / (5 * MINUTE)).isAtLeast((requests - 1).toLong())
                asked = requests
            }
        }
        assertThat(requests).isIn(11..13)
    }

    @Test
    fun aHikerAtRestKeepsTheHikeOnTheFace() = runTest {
        watch.value = WatchRecordingFixtures.active(activeMillis = 0L)
        started()

        // Not one fix or other change: only the timer looks again, before the face's half hour is up.
        assertThat(requestsAfter(61 * MINUTE)).isEqualTo(1 + 5)
    }

    @Test
    fun aFollowReachesTheFaceAndLeavesItAtTheEndOfTheTrail() = runTest {
        watch.value = WatchRecordingState.Idle()
        started()

        following.value = follow(reachedEnd = false)
        runCurrent()
        assertThat(requests).isEqualTo(2)

        following.value = follow(reachedEnd = true)
        runCurrent()
        assertThat(requests).isEqualTo(3)
    }

    @Test
    fun thePhonesHikeIsRenewedByItsReadingsAndLeavesTheFaceWithThem() = runTest {
        watch.value = WatchRecordingState.Idle()
        val repository = started()
        advanceTimeBy(MINUTE)

        for (reading in 0..3) {
            val at = testScheduler.currentTime
            repository.receive(push(WatchPhoneRecordingState.RECORDING, elapsedSeconds = at / 1_000.0, at = at + 1))
            runCurrent()
            assertThat(requests).isEqualTo(2 + reading)
            advanceTimeBy(WatchMirrorPublication.KEEPALIVE_MILLIS)
        }
        // The phone went out of reach: the reading expires, on the face and here, and that is all.
        assertThat(requestsAfter(60 * MINUTE)).isEqualTo(6)
    }

    @Test
    fun aPhoneOutOfReachTakesItsHikeOffTheFaceAtOnce() = runTest {
        watch.value = WatchRecordingState.Idle()
        val repository = started()
        repository.receive(push(WatchPhoneRecordingState.RECORDING, elapsedSeconds = 0.0, at = 1L))
        runCurrent()

        repository.phoneReachabilityChanged(isReachable = false)
        runCurrent()

        assertThat(requests).isEqualTo(3)
    }

    @Test
    fun aHikeThatEndsOnThePhoneLeavesTheFaceAtOnce() = runTest {
        watch.value = WatchRecordingState.Idle()
        val repository = started()
        repository.receive(push(WatchPhoneRecordingState.RECORDING, elapsedSeconds = 0.0, at = 1L))
        runCurrent()

        repository.receive(push(WatchPhoneRecordingState.IDLE, elapsedSeconds = 0.0, at = 2L))
        runCurrent()

        assertThat(requests).isEqualTo(3)
    }

    @Test
    fun aWatchClockThatIsSetIsPutRightOnTheFaceWithTheNextFix() = runTest {
        // Paused, so the hike's own clock stands still and only the face's base has moved.
        watch.value = WatchRecordingFixtures.active(isPaused = true)
        started()
        wallMovedBy = 60 * MINUTE

        watch.value = WatchRecordingFixtures.active(isPaused = true, distanceMeters = 1.0)
        runCurrent()

        assertThat(requests).isEqualTo(2)
    }

    private fun follow(reachedEnd: Boolean) = TrailFollowState(
        hikeId = "hike-1",
        title = "Ridge",
        distanceUnit = DistanceUnit.METRIC,
        reading = WatchFollowReading(
            isOnTrail = true,
            coveredFraction = 0.6,
            metersLeft = 3_200.0,
            nextJunction = null,
            hasReachedEnd = reachedEnd
        )
    )

    private companion object {
        const val MINUTE = 60_000L
    }
}
