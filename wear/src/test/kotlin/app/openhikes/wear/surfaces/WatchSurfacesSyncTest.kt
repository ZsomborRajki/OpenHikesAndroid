package app.openhikes.wear.surfaces

import app.openhikes.core.common.OpenHikesClock
import app.openhikes.core.common.watch.WatchLinkCodec
import app.openhikes.core.common.watch.WatchLinkPaths
import app.openhikes.core.common.watch.WearableMessage
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.WatchPhoneRecording
import app.openhikes.core.model.WatchPhoneRecordingDisplay
import app.openhikes.core.model.WatchPhoneRecordingState
import app.openhikes.core.testing.FakeWearableMessageLink
import app.openhikes.wear.link.PhoneRecordingRepository
import app.openhikes.wear.record.FakeWatchDistanceUnitSource
import app.openhikes.wear.record.WatchRecordingFixtures
import app.openhikes.wear.record.WatchRecordingState
import app.openhikes.wear.record.WatchStartRefusal
import app.openhikes.wear.record.WatchStopOutcome
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchSurfacesSyncTest {
    private val units = FakeWatchDistanceUnitSource()

    private class RecordingOngoingSurface : OngoingRecordingSurface {
        val shown = mutableListOf<WatchPhoneRecordingDisplay.Active>()
        val units = mutableListOf<DistanceUnit>()
        var hideCount = 0

        override fun show(active: WatchPhoneRecordingDisplay.Active, distanceUnit: DistanceUnit) {
            shown += active
            units += distanceUnit
        }

        override fun hide() {
            hideCount += 1
        }
    }

    private fun push(state: WatchPhoneRecordingState, at: Long) = WearableMessage(
        sourceNodeId = "phone",
        path = WatchLinkPaths.RECORDING,
        payload = WatchLinkCodec.encodeRecording(WatchPhoneRecording(state = state, updatedAtEpochMillis = at))
    )

    @Test
    fun theOngoingActivityIsUpExactlyWhileThePhonesHikeIsActive() = runTest {
        val clock = object : OpenHikesClock {
            override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)
        }
        val repository = PhoneRecordingRepository(FakeWearableMessageLink(), clock, backgroundScope)
        val ongoing = RecordingOngoingSurface()
        var tileRefreshes = 0
        val watch = MutableStateFlow<WatchRecordingState>(WatchRecordingState.Idle())
        WatchSurfacesSync(repository, watch, ongoing, FakeInterruptedHikeSurface(), units, {
            tileRefreshes += 1
        }, backgroundScope)
            .start()
        runCurrent()

        assertThat(ongoing.hideCount).isEqualTo(1)
        assertThat(tileRefreshes).isEqualTo(0)

        repository.receive(push(WatchPhoneRecordingState.RECORDING, at = 1L))
        runCurrent()
        assertThat(ongoing.shown.single().isPaused).isFalse()

        repository.receive(push(WatchPhoneRecordingState.PAUSED, at = 2L))
        runCurrent()
        assertThat(ongoing.shown.last().isPaused).isTrue()

        repository.receive(push(WatchPhoneRecordingState.IDLE, at = 3L))
        runCurrent()
        assertThat(ongoing.hideCount).isEqualTo(2)
        assertThat(tileRefreshes).isEqualTo(3)
    }

    @Test
    fun askingAPhoneThatRecordsNothingAgainDoesNotRedrawTheTile() = runTest {
        val clock = object : OpenHikesClock {
            override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)
        }
        val link = FakeWearableMessageLink().apply {
            setNearbyPeers(WatchLinkPaths.PHONE_CAPABILITY, listOf("phone"))
        }
        val repository = PhoneRecordingRepository(link, clock, backgroundScope)
        val watch = MutableStateFlow<WatchRecordingState>(WatchRecordingState.Idle())
        var tileRefreshes = 0
        WatchSurfacesSync(repository, watch, RecordingOngoingSurface(), FakeInterruptedHikeSurface(), units, {
            tileRefreshes += 1
        }, backgroundScope)
            .start()
        repository.requestReading()
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1)
        assertThat(repository.state.value.display).isEqualTo(WatchPhoneRecordingDisplay.NotRecording)
        val refreshesOnceSettled = tileRefreshes

        repository.requestReading()
        runCurrent()
        advanceTimeBy(PhoneRecordingRepository.SILENCE_TIMEOUT_MILLIS + 1)

        assertThat(link.sentTo(WatchLinkPaths.RECORDING_REQUEST)).hasSize(2)
        assertThat(tileRefreshes).isEqualTo(refreshesOnceSettled)
    }

    @Test
    fun theWatchsOwnHikeOutranksThePhonesOnTheWatchFace() = runTest {
        val clock = object : OpenHikesClock {
            override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)
        }
        val repository = PhoneRecordingRepository(FakeWearableMessageLink(), clock, backgroundScope)
        val watch = MutableStateFlow<WatchRecordingState>(WatchRecordingState.Idle())
        val ongoing = RecordingOngoingSurface()
        var tileRefreshes = 0
        WatchSurfacesSync(repository, watch, ongoing, FakeInterruptedHikeSurface(), units, {
            tileRefreshes += 1
        }, backgroundScope)
            .start()
        runCurrent()
        repository.receive(push(WatchPhoneRecordingState.RECORDING, at = 1L))
        runCurrent()
        assertThat(ongoing.shown).hasSize(1)
        val refreshesWithThePhone = tileRefreshes

        watch.value = WatchRecordingFixtures.active(walkId = "walk-1")
        runCurrent()
        assertThat(ongoing.hideCount).isEqualTo(2)
        assertThat(tileRefreshes).isEqualTo(refreshesWithThePhone + 1)

        // A new fix changes only the distance: the tile, which shows minutes, is not redrawn for it.
        watch.value = WatchRecordingFixtures.active(walkId = "walk-1", distanceMeters = 120.0)
        runCurrent()
        assertThat(tileRefreshes).isEqualTo(refreshesWithThePhone + 1)

        watch.value = WatchRecordingState.Idle()
        runCurrent()
        assertThat(ongoing.shown).hasSize(2)
        assertThat(tileRefreshes).isEqualTo(refreshesWithThePhone + 2)
    }

    @Test
    fun aNewUnitRedrawsThePhonesHikeOnTheWatchFaceAndTheTile() = runTest {
        val clock = object : OpenHikesClock {
            override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)
        }
        val repository = PhoneRecordingRepository(FakeWearableMessageLink(), clock, backgroundScope)
        val watch = MutableStateFlow<WatchRecordingState>(WatchRecordingState.Idle())
        val ongoing = RecordingOngoingSurface()
        var tileRefreshes = 0
        units.unit.value = null
        WatchSurfacesSync(repository, watch, ongoing, FakeInterruptedHikeSurface(), units, {
            tileRefreshes += 1
        }, backgroundScope)
            .start()
        repository.receive(push(WatchPhoneRecordingState.RECORDING, at = 1L))
        runCurrent()
        val refreshesWithThePhone = tileRefreshes
        assertWithMessage("drawn before the unit is known").that(ongoing.shown).isEmpty()

        // What this process kept of the phone's unit is read: the tile waited for it, and is up to date.
        units.unit.value = DistanceUnit.METRIC
        runCurrent()
        assertThat(ongoing.units).containsExactly(DistanceUnit.METRIC)
        assertThat(tileRefreshes).isEqualTo(refreshesWithThePhone)

        units.unit.value = DistanceUnit.IMPERIAL
        runCurrent()
        assertThat(ongoing.units).containsExactly(DistanceUnit.METRIC, DistanceUnit.IMPERIAL).inOrder()
        assertThat(ongoing.shown.distinct()).hasSize(1)
        assertThat(tileRefreshes).isEqualTo(refreshesWithThePhone + 1)
    }

    @Test
    fun aPausedWalkRedrawsTheTileWhenThereIsSpaceToResumeOnAgain() = runTest {
        val clock = object : OpenHikesClock {
            override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)
        }
        val repository = PhoneRecordingRepository(FakeWearableMessageLink(), clock, backgroundScope)
        val watch = MutableStateFlow<WatchRecordingState>(WatchRecordingFixtures.active())
        var tileRefreshes = 0
        WatchSurfacesSync(repository, watch, RecordingOngoingSurface(), FakeInterruptedHikeSurface(), units, {
            tileRefreshes += 1
        }, backgroundScope)
            .start()
        runCurrent()

        // Recording, the tile offers Pause with or without space.
        watch.value = WatchRecordingFixtures.active().copy(storageFull = true)
        runCurrent()
        assertThat(tileRefreshes).isEqualTo(0)

        val paused = WatchRecordingFixtures.active(isPaused = true)
        watch.value = paused.copy(storageFull = true)
        runCurrent()
        assertThat(tileRefreshes).isEqualTo(1)

        watch.value = paused
        runCurrent()
        assertThat(tileRefreshes).isEqualTo(2)
    }

    @Test
    fun aWalksOwnPauseThatBecomesTheHikersRedrawsTheTile() = runTest {
        val clock = object : OpenHikesClock {
            override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)
        }
        val repository = PhoneRecordingRepository(FakeWearableMessageLink(), clock, backgroundScope)
        val watch = MutableStateFlow<WatchRecordingState>(WatchRecordingFixtures.active(isAutoPaused = true))
        var tileRefreshes = 0
        WatchSurfacesSync(repository, watch, RecordingOngoingSurface(), FakeInterruptedHikeSurface(), units, {
            tileRefreshes += 1
        }, backgroundScope)
            .start()
        runCurrent()

        watch.value = WatchRecordingFixtures.active(isPaused = true)
        runCurrent()

        assertThat(tileRefreshes).isEqualTo(1)
    }

    @Test
    fun aWalkFoundInterruptedRedrawsTheTile() = runTest {
        val clock = object : OpenHikesClock {
            override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)
        }
        val repository = PhoneRecordingRepository(FakeWearableMessageLink(), clock, backgroundScope)
        val watch = MutableStateFlow<WatchRecordingState>(WatchRecordingState.Loading)
        var tileRefreshes = 0
        WatchSurfacesSync(repository, watch, RecordingOngoingSurface(), FakeInterruptedHikeSurface(), units, {
            tileRefreshes += 1
        }, backgroundScope)
            .start()
        runCurrent()

        // The process the app died in left a journal; this one reads it.
        watch.value = WatchRecordingState.Interrupted(1_000.0, 0L)
        runCurrent()
        assertThat(tileRefreshes).isEqualTo(1)

        watch.value = WatchRecordingState.Idle()
        runCurrent()
        assertThat(tileRefreshes).isEqualTo(2)
    }

    @Test
    fun aNotificationLeftByAnEarlierProcessStaysUntilTheJournalIsRead() = runTest {
        val watch = MutableStateFlow<WatchRecordingState>(WatchRecordingState.Loading)
        val interrupted = interruptedSurfaceKeptWith(watch)
        assertThat(interrupted.shown).isEmpty()
        assertThat(interrupted.hideCount).isEqualTo(0)

        // The hike was settled just before that process died.
        watch.value = WatchRecordingState.Idle()
        runCurrent()
        assertThat(interrupted.shown).isEmpty()
        assertThat(interrupted.hideCount).isEqualTo(1)
    }

    @Test
    fun aWalkThatWaitsOnTheHikerIsInANotificationUntilTheyHaveChosen() = runTest {
        val waiting = listOf(
            WatchRecordingState.Interrupted(1_000.0, 0L),
            WatchRecordingState.Unreadable(),
            WatchRecordingState.Unsaved(1_000.0)
        )
        val settled = listOf(
            WatchRecordingFixtures.active(),
            WatchRecordingState.Stopped(WatchStopOutcome.Kept("walk-1", 1_000.0)),
            WatchRecordingState.Stopped(WatchStopOutcome.TooShort),
            WatchRecordingState.Idle()
        )
        val watch = MutableStateFlow<WatchRecordingState>(WatchRecordingState.Loading)
        val interrupted = interruptedSurfaceKeptWith(watch)

        for (walk in waiting) {
            for (end in settled) {
                watch.value = walk
                runCurrent()
                assertWithMessage("$walk").that(interrupted.current).isEqualTo(walk)

                watch.value = end
                runCurrent()
                assertWithMessage("$walk, then $end").that(interrupted.current).isNull()
            }
        }
    }

    @Test
    fun aWalkTheServiceMayCarryOnIsToldOnlyOnceItDidNot() = runTest {
        val cutOff = WatchRecordingState.Interrupted(1_000.0, 0L, mayCarryOnByItself = true)
        val watch = MutableStateFlow<WatchRecordingState>(WatchRecordingState.Loading)
        val interrupted = interruptedSurfaceKeptWith(watch)

        // The service takes it up, and waits for the phone for longer than the moment it is given.
        watch.value = cutOff
        runCurrent()
        watch.value = cutOff.copy(isStarting = true)
        advanceTimeBy(WatchSurfacesSync.CARRY_ON_GRACE_MILLIS * 2)
        watch.value = WatchRecordingFixtures.active()
        runCurrent()
        assertThat(interrupted.shown).isEmpty()

        // No service comes.
        watch.value = cutOff
        runCurrent()
        assertThat(interrupted.shown).isEmpty()
        advanceTimeBy(WatchSurfacesSync.CARRY_ON_GRACE_MILLIS + 1)
        assertThat(interrupted.current).isEqualTo(cutOff)

        // The service could not.
        watch.value = WatchRecordingState.Idle()
        runCurrent()
        val refused = cutOff.copy(mayCarryOnByItself = false)
        watch.value = refused
        runCurrent()
        assertThat(interrupted.current).isEqualTo(refused)
    }

    @Test
    fun aChoiceThatDidNotGoThroughLeavesTheNotificationAsItIs() = runTest {
        val walk = WatchRecordingState.Interrupted(1_000.0, 0L)
        val watch = MutableStateFlow<WatchRecordingState>(walk)
        val interrupted = interruptedSurfaceKeptWith(watch)

        watch.value = walk.copy(isStarting = true)
        runCurrent()
        watch.value = walk.copy(refusal = WatchStartRefusal.PHONE_RECORDING)
        runCurrent()
        watch.value = walk.copy(discardFailed = true)
        runCurrent()
        assertThat(interrupted.shown).containsExactly(walk)
        assertThat(interrupted.hideCount).isEqualTo(0)

        // Save found no room for the hike: it still waits, in other words.
        val unsaved = WatchRecordingState.Unsaved(1_000.0)
        watch.value = unsaved
        runCurrent()
        assertThat(interrupted.shown).containsExactly(walk, unsaved).inOrder()
        assertThat(interrupted.hideCount).isEqualTo(0)
    }

    @Test
    fun allowingNotificationsPostsTheHikeThatStillWaitsOnce() = runTest {
        val walk = WatchRecordingState.Interrupted(1_000.0, 0L)
        val watch = MutableStateFlow<WatchRecordingState>(walk)
        val interrupted = FakeInterruptedHikeSurface().apply { isAllowed = false }
        val sync = syncKeeping(interrupted, watch)
        sync.retryNotification()
        runCurrent()
        assertThat(interrupted.shown).isEmpty()

        interrupted.isAllowed = true
        sync.retryNotification()
        runCurrent()
        assertThat(interrupted.current).isEqualTo(walk)

        // Swiped away since: opening the app again does not bring it back.
        sync.retryNotification()
        runCurrent()
        assertThat(interrupted.shown).containsExactly(walk)
    }

    @Test
    fun allowingNotificationsPostsNothingForAHikeSettledMeanwhileOrNotReadYet() = runTest {
        val watch = MutableStateFlow<WatchRecordingState>(WatchRecordingState.Loading)
        val interrupted = FakeInterruptedHikeSurface().apply { isAllowed = false }
        val sync = syncKeeping(interrupted, watch)
        sync.retryNotification()
        runCurrent()
        assertThat(interrupted.hideCount).isEqualTo(0)

        watch.value = WatchRecordingState.Interrupted(1_000.0, 0L)
        runCurrent()
        interrupted.isAllowed = true
        // The answer and the hiker's choice land together.
        sync.retryNotification()
        watch.value = WatchRecordingState.Stopped(WatchStopOutcome.TooShort)
        runCurrent()
        sync.retryNotification()
        runCurrent()

        assertThat(interrupted.shown).isEmpty()
    }

    @Test
    fun aHikeSettledWhileItsNotificationWaitsOnTheDiskIsNeverPosted() = runTest {
        val disk = CompletableDeferred<Unit>()
        val posted = FakeInterruptedHikeSurface()
        val slow = object : InterruptedHikeSurface by posted {
            override suspend fun show(waiting: WatchRecordingState): Boolean {
                disk.await()
                return posted.show(waiting)
            }
        }
        val watch = MutableStateFlow<WatchRecordingState>(
            WatchRecordingState.Interrupted(1_000.0, 0L)
        )
        syncKeeping(slow, watch)

        watch.value = WatchRecordingState.Idle()
        runCurrent()
        disk.complete(Unit)
        runCurrent()

        assertThat(posted.shown).isEmpty()
        assertThat(posted.hideCount).isEqualTo(1)
    }

    private fun TestScope.interruptedSurfaceKeptWith(
        watch: MutableStateFlow<WatchRecordingState>
    ): FakeInterruptedHikeSurface = FakeInterruptedHikeSurface().also { syncKeeping(it, watch) }

    private fun TestScope.syncKeeping(
        interrupted: InterruptedHikeSurface,
        watch: MutableStateFlow<WatchRecordingState>
    ): WatchSurfacesSync {
        val clock = object : OpenHikesClock {
            override fun now(): Instant = Instant.ofEpochMilli(testScheduler.currentTime)
        }
        val repository = PhoneRecordingRepository(FakeWearableMessageLink(), clock, backgroundScope)
        val sync =
            WatchSurfacesSync(repository, watch, RecordingOngoingSurface(), interrupted, units, {}, backgroundScope)
        sync.start()
        runCurrent()
        return sync
    }
}
