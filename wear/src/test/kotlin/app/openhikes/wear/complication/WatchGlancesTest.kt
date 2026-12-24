package app.openhikes.wear.complication

import app.openhikes.core.common.HikeClock
import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.HeldPhoneRecording
import app.openhikes.core.model.WatchFollowReading
import app.openhikes.core.model.WatchGlance
import app.openhikes.core.model.WatchGlancePhase
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.wear.follow.TrailFollowState
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.FakeWatchDistanceUnitSource
import app.openhikes.wear.record.WatchRecordingFixtures
import app.openhikes.wear.record.WatchRecordingState
import com.google.common.truth.Truth.assertThat
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchGlancesTest {
    private val watch = MutableStateFlow<WatchRecordingState>(WatchRecordingState.Idle())
    private val following = MutableStateFlow<TrailFollowState?>(null)
    private val units = FakeWatchDistanceUnitSource()
    private val link = FakeWearableMessageLink()

    private inner class World(scope: TestScope) {
        private val clock = object : OpenHikesClock {
            override fun now(): Instant =
                Instant.ofEpochMilli(WatchRecordingFixtures.START_MILLIS + scope.testScheduler.currentTime)

            override fun monotonicMillis(): Long = scope.testScheduler.currentTime
        }
        val repository = PhoneRecordingRepository(link, clock, scope.backgroundScope)
        val glances = WatchGlances(repository, watch, following, units, HikeClock(clock))

        fun push(state: WatchPhoneRecordingState) = repository.receive(
            WearableMessage(
                sourceNodeId = "phone",
                path = WatchLinkPaths.RECORDING,
                payload = WatchLinkCodec.encodeRecording(
                    WatchPhoneRecording(
                        state = state,
                        elapsedSeconds = 600.0,
                        distanceMeters = 1_500.0,
                        distanceUnit = DistanceUnit.IMPERIAL,
                        trailName = "Rinnkendlsteig",
                        updatedAtEpochMillis = clock.nowEpochMillis()
                    )
                )
            )
        )
    }

    private fun follow(reachedEnd: Boolean = false) = TrailFollowState(
        hikeId = "hike-1",
        title = "Ridge",
        reading = WatchFollowReading(
            isOnTrail = true,
            coveredFraction = 0.6,
            metersLeft = 3_200.0,
            nextJunction = null,
            hasReachedEnd = reachedEnd
        )
    )

    @Test
    fun theWatchsOwnHikeOutranksAllAndItsClockRunsOn() = runTest {
        val world = World(this)
        world.push(WatchPhoneRecordingState.RECORDING)
        runCurrent()
        following.value = follow()
        watch.value = WatchRecordingFixtures.active(distanceMeters = 5_430.0, activeMillis = 600_000L)
        advanceTimeBy(60_000L)

        assertThat(world.glances.current()).isEqualTo(
            WatchGlance.Recording(
                isOnPhone = false,
                phase = WatchGlancePhase.RECORDING,
                elapsedMillis = 660_000L,
                distanceMeters = 5_430.0,
                distanceUnit = DistanceUnit.METRIC,
                validForMillis = WatchGlance.UNDER_WAY_VALID_MILLIS
            )
        )
    }

    @Test
    fun theWatchsOwnPauseAndTheHikersAreToldApart() = runTest {
        val world = World(this)
        watch.value = WatchRecordingFixtures.active(isPaused = true).copy(isAutoPaused = true)
        val paused = world.glances.current() as WatchGlance.Recording
        assertThat(paused.phase).isEqualTo(WatchGlancePhase.AUTO_PAUSED)
        assertThat(paused.validForMillis).isEqualTo(WatchGlance.PAUSED_VALID_MILLIS)

        watch.value = WatchRecordingFixtures.active(isPaused = true)
        assertThat((world.glances.current() as WatchGlance.Recording).phase).isEqualTo(WatchGlancePhase.PAUSED)
    }

    @Test
    fun thePhonesHikeIsShownOnlyAsLongAsItsReadingIsBelieved() = runTest {
        val world = World(this)
        world.push(WatchPhoneRecordingState.PAUSED)
        runCurrent()
        following.value = follow()
        advanceTimeBy(60_000L)

        assertThat(world.glances.current()).isEqualTo(
            WatchGlance.Recording(
                isOnPhone = true,
                phase = WatchGlancePhase.PAUSED,
                elapsedMillis = 600_000L,
                distanceMeters = 1_500.0,
                distanceUnit = DistanceUnit.METRIC,
                validForMillis = HeldPhoneRecording.EXPIRY_MILLIS - 60_000L
            )
        )

        advanceTimeBy(HeldPhoneRecording.EXPIRY_MILLIS)
        following.value = null
        assertThat(world.glances.current()).isEqualTo(WatchGlance.Idle)
    }

    @Test
    fun aFollowIsShownUntilTheTrailEnds() = runTest {
        val world = World(this)
        watch.value = WatchRecordingState.Interrupted(900.0, WatchRecordingFixtures.START_MILLIS)
        following.value = follow()
        assertThat(world.glances.current())
            .isEqualTo(WatchGlance.Following("hike-1", 3_200.0, 0.6, DistanceUnit.METRIC))

        following.value = follow(reachedEnd = true)
        assertThat(world.glances.current()).isEqualTo(WatchGlance.Waiting(isUnsaved = false, distanceMeters = 900.0))
    }

    @Test
    fun aHikeThatWaitsOnTheHikerIsShown() = runTest {
        val world = World(this)
        watch.value = WatchRecordingState.Unsaved(900.0)
        assertThat(world.glances.current())
            .isEqualTo(WatchGlance.Waiting(isUnsaved = true, distanceMeters = 900.0, DistanceUnit.METRIC))

        watch.value = WatchRecordingState.Unreadable()
        assertThat(world.glances.current()).isEqualTo(WatchGlance.Waiting(isUnsaved = false))
    }

    /** One unit for every hike: neither the phone's reading nor a trail brings its own to the face. */
    @Test
    fun everyHikeIsInTheOneUnitWhateverUnitItCameWith() = runTest {
        val world = World(this)
        world.push(WatchPhoneRecordingState.RECORDING)
        runCurrent()
        assertThat((world.glances.current() as WatchGlance.Recording).distanceUnit).isEqualTo(DistanceUnit.METRIC)

        units.unit.value = DistanceUnit.IMPERIAL
        assertThat((world.glances.current() as WatchGlance.Recording).distanceUnit).isEqualTo(DistanceUnit.IMPERIAL)
        watch.value = WatchRecordingFixtures.active()
        assertThat((world.glances.current() as WatchGlance.Recording).distanceUnit).isEqualTo(DistanceUnit.IMPERIAL)
        watch.value = WatchRecordingState.Interrupted(900.0, WatchRecordingFixtures.START_MILLIS)
        world.push(WatchPhoneRecordingState.IDLE)
        runCurrent()
        assertThat((world.glances.current() as WatchGlance.Waiting).distanceUnit).isEqualTo(DistanceUnit.IMPERIAL)
        following.value = follow()
        assertThat((world.glances.current() as WatchGlance.Following).distanceUnit).isEqualTo(DistanceUnit.IMPERIAL)
    }

    @Test
    fun nothingIsSaidBeforeTheUnitThisProcessKeptIsRead() = runTest {
        val world = World(this)
        units.unit.value = null
        watch.value = WatchRecordingFixtures.active()
        assertThat(world.glances.current()).isNull()

        val settled = async { world.glances.settled() }
        runCurrent()
        assertThat(settled.isCompleted).isFalse()

        units.unit.value = DistanceUnit.IMPERIAL
        runCurrent()
        assertThat((settled.await() as WatchGlance.Recording).distanceUnit).isEqualTo(DistanceUnit.IMPERIAL)
        assertThat(currentTime).isEqualTo(0L)
    }

    @Test
    fun nothingIsSaidBeforeTheJournalIsRead() = runTest {
        val world = World(this)
        watch.value = WatchRecordingState.Loading
        assertThat(world.glances.current()).isNull()

        val settled = async { world.glances.settled() }
        runCurrent()
        assertThat(settled.isCompleted).isFalse()

        watch.value = WatchRecordingFixtures.active()
        runCurrent()
        assertThat(settled.await()).isInstanceOf(WatchGlance.Recording::class.java)
        assertThat(currentTime).isEqualTo(0L)
    }

    /** The system lets go of a provider that takes 20 seconds, and the face keeps what it had. */
    @Test
    fun aJournalThatDoesNotReadLeavesTheFaceNoOldHike() = runTest {
        val world = World(this)
        watch.value = WatchRecordingState.Loading

        assertThat(world.glances.settled()).isEqualTo(WatchGlance.Idle)
        assertThat(currentTime).isEqualTo(10_000L)
    }

    @Test
    fun aSlowJournalAndASilentPhoneShareTheTimeForTheAnswer() = runTest {
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
        val world = World(this)
        watch.value = WatchRecordingState.Loading

        val settled = async { world.glances.settled() }
        advanceTimeBy(8_000L)
        watch.value = WatchRecordingState.Unsaved(900.0)

        assertThat(settled.await()).isEqualTo(WatchGlance.Waiting(isUnsaved = true, distanceMeters = 900.0))
        assertThat(currentTime).isEqualTo(10_000L)
    }

    /** A face asking a process that died and came back must not lose the phone's hike for a moment. */
    @Test
    fun aProcessJustStartedAsksThePhoneBeforeItSaysNothingIsUnderWay() = runTest {
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
        val world = World(this)

        val settled = async { world.glances.settled() }
        runCurrent()
        assertThat(link.sent.map { it.path }).containsExactly(WatchLinkPaths.RECORDING_REQUEST)
        assertThat(settled.isCompleted).isFalse()

        world.push(WatchPhoneRecordingState.RECORDING)
        runCurrent()
        assertThat((settled.await() as WatchGlance.Recording).isOnPhone).isTrue()
    }

    @Test
    fun aSilentPhoneIsNotWaitedForLong() = runTest {
        link.setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
        val world = World(this)

        assertThat(world.glances.settled()).isEqualTo(WatchGlance.Idle)
        assertThat(currentTime).isAtMost(7_000L)
        assertThat(currentTime).isAtLeast(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS)
    }
}
