package app.openhikes.core.location

import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailWalkDirection
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.model.TrailWidgetPolicy
import app.openhikes.core.model.isWalkLiveAt
import app.openhikes.core.model.widgetPosition
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

class TrailWalkWidgetSyncTest {
    private val startInstant = Instant.ofEpochMilli(1_750_000_000_000L)

    @Test
    fun walkSnapshotCarriesTheMatchDirectionAndClimbStillAhead() = runTest {
        val clock = TestClock(startInstant)
        val store = SyncWidgetStore()
        val hike = sampleWalkHike(clock.nowEpochMillis())
        val repository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
        val sync = TrailWalkWidgetSync(
            trailWalkController = SyncWalkStub(),
            hikeRepository = repository,
            snapshotStore = store,
            updateDispatcher = SyncWidgetDispatcher(store),
            clock = clock,
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            applicationScope = backgroundScope
        )
        val walkSession = TrailWalkSessionState(
            walkedHikeId = hike.id,
            walkedHikeTitle = hike.title,
            phase = TrailWalkPhase.FOLLOWING,
            walkStartedAtEpochMillis = clock.nowEpochMillis()
        )
        val walkProgress = TrailWalkProgressState(
            hikeId = hike.id,
            coveredFraction = 0.5,
            metersLeft = 700.0,
            secondsLeft = 600.0,
            ascentLeftMeters = 80.0,
            lastMatchedDistanceMeters = 400.0,
            direction = TrailWalkDirection.TOWARDS_START,
            routeRevision = TrailWalkRecord.routeRevision(hike.route)
        )

        sync.handleUpdate(TrailWalkWidgetSync.WalkSyncInput(walkSession, walkProgress))

        val saved = checkNotNull(store.loadSelectedTrail())
        assertThat(saved.walk?.ascentLeftMeters).isEqualTo(80.0)
        assertThat(saved.elevationProfileMeters).isNotEmpty()
        assertThat(saved.widgetPosition?.direction).isEqualTo(TrailWalkDirection.TOWARDS_START)
        assertThat(saved.liveFix?.distanceAlongRouteMeters).isEqualTo(400.0)
        assertThat(saved.progressFraction).isEqualTo(0.5)

        // The library has committed a reversal but the controller still measures the original.
        val revised = hike.copy(route = hike.route.reversed())
        repository.replaceHikes(listOf(revised))
        clock.advanceBy(Duration.ofMinutes(1))
        sync.handleUpdate(TrailWalkWidgetSync.WalkSyncInput(walkSession, walkProgress))

        val refreshed = checkNotNull(store.loadSelectedTrail())
        assertThat(refreshed.polyline.first()).isEqualTo(revised.route.first().coordinate)
        assertThat(refreshed.widgetPosition).isNull()
        assertThat(refreshed.progressFraction).isEqualTo(saved.progressFraction)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun aWalkFollowedWhileTheHikerStandsStillIsWrittenAgainBeforeItWouldReadAsNotLive() = runTest {
        val clock = TestClock(startInstant)
        val store = SyncWidgetStore()
        val hike = sampleWalkHike(clock.nowEpochMillis())
        val walkController = SyncWalkStub()
        val sync = TrailWalkWidgetSync(
            trailWalkController = walkController,
            hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike)),
            snapshotStore = store,
            updateDispatcher = SyncWidgetDispatcher(store),
            clock = clock,
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            applicationScope = backgroundScope
        )
        val following = TrailWalkSessionState(
            walkedHikeId = hike.id,
            walkedHikeTitle = hike.title,
            phase = TrailWalkPhase.FOLLOWING,
            walkStartedAtEpochMillis = clock.nowEpochMillis()
        )
        walkController.progressState.value = TrailWalkProgressState(
            hikeId = hike.id,
            coveredFraction = 0.5,
            metersLeft = 700.0,
            secondsLeft = 600.0,
            lastMatchedDistanceMeters = 400.0
        )
        walkController.sessionState.value = following
        sync.start()
        runCurrent()
        val firstWrite = checkNotNull(store.loadSelectedTrail()).updatedAtEpochMillis

        // A lunch stop: the walk is still followed, but nothing about its progress changes.
        val beat = Duration.ofMillis(TrailWidgetPolicy.WALK_HEARTBEAT_MILLIS)
        repeat(4) {
            clock.advanceBy(beat)
            advanceTimeBy(beat.toMillis())
            runCurrent()
            val written = checkNotNull(store.loadSelectedTrail())
            assertThat(written.updatedAtEpochMillis).isEqualTo(clock.nowEpochMillis())
            assertThat(written.isWalkLiveAt(clock.nowEpochMillis() + beat.toMillis())).isTrue()
        }
        assertThat(store.loadSelectedTrail()?.updatedAtEpochMillis).isGreaterThan(firstWrite)

        // A paused walk runs nothing on with the clock, so nothing beats for it.
        walkController.sessionState.value = following.copy(phase = TrailWalkPhase.PAUSED)
        runCurrent()
        val pausedWrite = checkNotNull(store.loadSelectedTrail()).updatedAtEpochMillis
        clock.advanceBy(beat.multipliedBy(3))
        advanceTimeBy(beat.multipliedBy(3).toMillis())
        runCurrent()
        assertThat(store.loadSelectedTrail()?.updatedAtEpochMillis).isEqualTo(pausedWrite)
    }

    @Test
    fun aRedrawAfterTwentyMinutesAsleepChecksTheWalkWithoutWaitingForAHeartbeat() = runTest {
        val clock = TestClock(startInstant)
        val store = SyncWidgetStore()
        val hike = sampleWalkHike(clock.nowEpochMillis())
        val walk = SyncWalkStub()
        val sync = TrailWalkWidgetSync(
            trailWalkController = walk,
            hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike)),
            snapshotStore = store,
            updateDispatcher = SyncWidgetDispatcher(store),
            clock = clock,
            defaultDispatcher = StandardTestDispatcher(testScheduler),
            applicationScope = backgroundScope
        )
        val following = TrailWalkSessionState(
            walkedHikeId = hike.id,
            phase = TrailWalkPhase.FOLLOWING,
            isLocationConfirmed = true,
            walkStartedAtEpochMillis = clock.nowEpochMillis()
        )
        walk.sessionState.value = following
        val stored = checkNotNull(sync.buildSnapshotIfActiveWalk(hike, clock.nowEpochMillis()))
        // Elapsed realtime and wall time pass without running the coroutine clock.
        clock.advanceBy(Duration.ofMinutes(20))
        val now = clock.nowEpochMillis()
        assertThat(stored.isWalkLiveAt(now)).isFalse()
        assertThat(sync.forRedraw(stored, now).isWalkLiveAt(now)).isTrue()
        walk.sessionState.value = following.copy(walkStartedAtEpochMillis = now)
        assertThat(sync.forRedraw(stored, now).isWalkLiveAt(now)).isFalse()
        walk.sessionState.value = TrailWalkSessionState()
        assertThat(sync.forRedraw(stored, now).isWalkLiveAt(now)).isFalse()
    }
}

internal fun sampleWalkHike(nowEpochMillis: Long): Hike = Hike(
    id = HikeId("thumsee"),
    title = "Thumsee Loop",
    dateEpochMillis = nowEpochMillis,
    distanceMeters = 4_200.0,
    tintHex = "#34C759FF",
    route = listOf(
        RouteCoordinate(47.630, 12.860, elevationMeters = 530.0),
        RouteCoordinate(47.635, 12.865, elevationMeters = 620.0),
        RouteCoordinate(47.640, 12.870, elevationMeters = 700.0)
    )
)
