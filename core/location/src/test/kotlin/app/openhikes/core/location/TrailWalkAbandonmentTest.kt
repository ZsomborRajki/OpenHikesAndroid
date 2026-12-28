package app.openhikes.core.location

import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkCoverage
import app.openhikes.core.model.TrailWalkEndReason
import app.openhikes.core.model.TrailWalkPhase
import app.openhikes.core.model.TrailWalkPolicy
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.TestClock
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A write failure cannot extend an abandoned walk past its last match or let a new walk replace it. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class TrailWalkAbandonmentTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()
    private val hike = PausedWalkFixture(clock).hike
    private val profile = RouteProfile.from(hike.route)
    private val hikeRepository = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))

    @Test
    fun aRefusedAbandonmentKeepsTheLastMatchBeforeTheGapOnRetry() = inApp { app ->
        val controller = app.walk
        controller.attachForegroundHike(hike, profile)
        assertThat(controller.startByHand(hike.id)).isTrue()
        for (meters in 0..200 step 40) {
            app.emitCoordinate(checkNotNull(profile.coordinateAt(meters.toDouble())), stepMillis = 30_000L)
        }
        val lastMatch = clock.now().toEpochMilli()
        val matchedMeters = checkNotNull(controller.progressState.value.lastMatchedDistanceMeters)
        hikeRepository.nextFinishFailure = IOException("Disk full")
        val gap = TrailWalkPolicy.ABANDON_AFTER_MILLIS + 1
        app.emitCoordinate(checkNotNull(profile.coordinateAt(280.0)), stepMillis = gap)
        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(hikeRepository.savedWalks()).isEmpty()

        app.emitCoordinate(checkNotNull(profile.coordinateAt(320.0)), stepMillis = 30_000L)

        val saved = hikeRepository.savedWalks().single()
        assertThat(saved.endReason).isEqualTo(TrailWalkEndReason.ABANDONED)
        assertThat(saved.endedAtEpochMillis).isEqualTo(lastMatch)
        assertThat(saved.furthestDistanceMeters).isEqualTo(matchedMeters)
        assertThat(controller.sessionState.value.lastEndedWalk).isNull()
    }

    @Test
    fun aRestartCannotReopenAWalkWhoseAbandonmentWasRefusedBeforeTheDayWasUp() = runTest {
        val lastMatch = clock.now().toEpochMilli()
        val walk = TrailWalkRecord(
            hikeId = hike.id.value,
            startedAtEpochMillis = lastMatch - 600_000L,
            lastMatchedAtEpochMillis = lastMatch,
            coverage = TrailWalkCoverage().withRecordedMatch(0.0).withRecordedMatch(200.0),
            routeDistanceMeters = hike.distanceMeters
        )
        hikeRepository.seedOpenWalk(walk)
        inProcess { app ->
            app.walk.restoreAtLaunch()
            assertThat(app.isFollowing).isTrue()
            hikeRepository.refusesEndings = true
            app.emitCoordinate(checkNotNull(profile.coordinateAt(280.0)), stepMillis = Duration.ofHours(7).toMillis())
            assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
            assertThat(hikeRepository.savedWalks()).isEmpty()
            assertThat(hikeRepository.getOpenWalksInProgress().getOrThrow().single().durableWalkId)
                .isEqualTo(walk.durableWalkId)
        }

        hikeRepository.refusesEndings = false
        inProcess { app ->
            app.walk.restoreAtLaunch()
            assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
            assertThat(app.engine.serviceBridge.isRunning).isFalse()
            assertThat(app.engine.locationFeed.activeProfile.value).isNull()
            val saved = hikeRepository.savedWalks().single()
            assertThat(saved.id).isEqualTo(walk.durableWalkId)
            assertThat(saved.endReason).isEqualTo(TrailWalkEndReason.ABANDONED)
            assertThat(saved.endedAtEpochMillis).isEqualTo(lastMatch)
        }
    }

    @Test
    fun aFailedEndingAfterWaitingForLocationIsStillAbandonedAfterRestart() = runTest {
        val lastMatch = clock.now().toEpochMilli()
        val walk = TrailWalkRecord(
            hikeId = hike.id.value,
            startedAtEpochMillis = lastMatch - 600_000L,
            lastMatchedAtEpochMillis = lastMatch,
            coverage = TrailWalkCoverage().withRecordedMatch(0.0).withRecordedMatch(200.0),
            routeDistanceMeters = hike.distanceMeters
        )
        hikeRepository.seedOpenWalk(walk)
        inProcess { app ->
            app.walk.restoreAtLaunch()
            app.engine.locationFeed.isLocationOn = false
            clock.advanceBy(Duration.ofSeconds(4))
            testScheduler.advanceTimeBy(4_000)
            testScheduler.runCurrent()
            assertThat(app.walk.sessionState.value.isLocationOff).isTrue()
            assertThat(hikeRepository.getOpenWalksInProgress().getOrThrow().single().phase)
                .isEqualTo(TrailWalkPhase.PAUSED)

            hikeRepository.refusesEndings = true
            clock.advanceBy(Duration.ofHours(7))
            app.engine.locationFeed.isLocationOn = true
            testScheduler.runCurrent()
            assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
            assertThat(hikeRepository.savedWalks()).isEmpty()
        }

        hikeRepository.refusesEndings = false
        inProcess { app ->
            app.walk.restoreAtLaunch()
            assertThat(app.walk.sessionState.value.isWalkActive).isFalse()
            val saved = hikeRepository.savedWalks().single()
            assertThat(saved.id).isEqualTo(walk.durableWalkId)
            assertThat(saved.endReason).isEqualTo(TrailWalkEndReason.ABANDONED)
            assertThat(saved.endedAtEpochMillis).isEqualTo(lastMatch)
        }
    }

    @Test
    fun aStalePausedWalkStaysClosedUntilItsAbandonmentCanBeStored() = inApp { app ->
        val lastMatch = clock.now().toEpochMilli() - TrailWalkPolicy.STALE_AT_LAUNCH_AFTER_MILLIS - 1
        val stale = TrailWalkRecord(
            hikeId = hike.id.value,
            startedAtEpochMillis = lastMatch - 600_000L,
            lastMatchedAtEpochMillis = lastMatch,
            coverage = TrailWalkCoverage().withRecordedMatch(0.0).withRecordedMatch(200.0),
            routeDistanceMeters = hike.distanceMeters
        ).pausedAt(lastMatch)
        hikeRepository.seedOpenWalk(stale)
        hikeRepository.refusesEndings = true
        val controller = app.walk
        controller.restoreAtLaunch()

        assertThat(controller.sessionState.value.isWalkActive).isFalse()
        assertThat(controller.startByHand(hike.id)).isFalse()
        assertThat(hikeRepository.savedWalks()).isEmpty()
        hikeRepository.refusesEndings = false
        controller.onAppForegrounded()

        val saved = hikeRepository.savedWalks().single()
        assertThat(saved.id).isEqualTo(stale.durableWalkId)
        assertThat(saved.endReason).isEqualTo(TrailWalkEndReason.ABANDONED)
        assertThat(saved.endedAtEpochMillis).isEqualTo(lastMatch)
        assertThat(controller.startByHand(hike.id)).isTrue()
    }

    private fun inApp(test: suspend (HikeReminderLaunch) -> Unit) = runTest { inProcess(test) }

    private suspend fun TestScope.inProcess(test: suspend (HikeReminderLaunch) -> Unit) {
        val app = HikeReminderLaunch(
            dispatcher = UnconfinedTestDispatcher(testScheduler),
            journalDir = tempFolder.newFolder(),
            clock = clock,
            library = hikeRepository
        )
        try {
            app.recording.recoverOpenSession()
            test(app)
        } finally {
            app.end()
        }
    }

    private suspend fun HikeReminderLaunch.emitCoordinate(coordinate: GeoCoordinate, stepMillis: Long) {
        clock.advanceBy(Duration.ofMillis(stepMillis))
        engine.locationFeed.emitFix(
            LocationFix(
                latitude = coordinate.latitude,
                longitude = coordinate.longitude,
                timestampEpochMillis = clock.now().toEpochMilli(),
                horizontalAccuracyMeters = 6.0,
                elevationMeters = 535.0,
                speedMps = 1.4
            )
        )
    }
}
