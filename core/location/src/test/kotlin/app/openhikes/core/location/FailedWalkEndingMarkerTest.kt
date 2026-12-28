package app.openhikes.core.location

import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FailedWalkEndingMarkerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun aFixOnTheStillActiveWalkCannotMoveTheMarkerOnTheEditedLine() = runTest {
        val clock = TestClock()
        val hike = PausedWalkFixture(clock).hike
        val library = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))
        val app = HikeReminderLaunch(StandardTestDispatcher(testScheduler), tempFolder.newFolder(), clock, library)
        val walk = app.walk
        suspend fun emitPoint(index: Int) {
            val point = TestFixtures.TRAIL_POINTS[index]
            clock.advanceBy(Duration.ofSeconds(2))
            app.engine.locationFeed.emitFix(
                LocationFix(point.latitude, point.longitude, clock.now().toEpochMilli(), horizontalAccuracyMeters = 6.0)
            )
            runCurrent()
        }

        try {
            app.openShell()
            walk.attachForegroundHike(hike, RouteProfile.from(hike.route))
            assertThat(walk.startByHand(hike.id)).isTrue()
            val key = checkNotNull(walk.sessionState.value.activeWalkKey)
            emitPoint(0)
            val firstDistance = checkNotNull(walk.progressState.value.followMarkerDistanceMeters)

            val edited = hike.copy(route = hike.route.reversed())
            library.replaceHikes(listOf(edited))
            library.refusesEndings = true
            walk.onHikeRouteChanged(hike.id, edited.route)
            walk.attachForegroundHike(edited, RouteProfile.from(edited.route))
            runCurrent()
            assertThat(walk.openedTrail.value?.hike).isEqualTo(edited)
            assertThat(walk.progressState.value.followMarkerDistanceMeters).isNull()

            emitPoint(1)
            assertThat(walk.sessionState.value.activeWalkKey).isEqualTo(key)
            val progress = walk.progressState.value
            assertThat(progress.lastMatchedDistanceMeters).isGreaterThan(firstDistance)
            assertThat(progress.followMarkerDistanceMeters).isNull()
            assertThat(progress.followMarkerHikeId).isNull()
            assertThat(progress.followMarkerRouteRevision).isNull()
        } finally {
            app.end()
        }
    }
}
