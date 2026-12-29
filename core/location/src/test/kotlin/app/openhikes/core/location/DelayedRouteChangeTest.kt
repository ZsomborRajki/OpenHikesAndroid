package app.openhikes.core.location

import app.openhikes.core.model.LocationFix
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.TestFixtures
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
class DelayedRouteChangeTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()
    private val hike = PausedWalkFixture(clock).hike
    private val incoming = hike.copy(route = hike.route.reversed())
    private val latest = hike.copy(route = hike.route.dropLast(1))
    private val library = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))

    @Test
    fun startUsesTheStoredLineWhileDriveIsStillUpdatingLocalMetrics() = inDetail { app ->
        library.commitRoute(incoming)

        assertThat(app.walk.startByHand(hike.id)).isTrue()
        assertThat(library.openWalk(hike.id)?.isAlong(incoming.route)).isTrue()
        val key = checkNotNull(app.walk.sessionState.value.activeWalkKey)
        app.walk.onHikeRouteChanged(hike.id, incoming.route)
        runCurrent()
        assertThat(app.walk.sessionState.value.activeWalkKey).isEqualTo(key)
    }

    @Test
    fun aLateDriveCallbackCannotRemoveANewerForegroundLine() = afterLocalEdit { app ->
        app.walk.onHikeRouteChanged(hike.id, incoming.route)
        runCurrent()

        val point = TestFixtures.TRAIL_POINTS.first()
        clock.advanceBy(Duration.ofSeconds(2))
        app.engine.locationFeed.emitFix(
            LocationFix(
                latitude = point.latitude,
                longitude = point.longitude,
                timestampEpochMillis = clock.now().toEpochMilli(),
                horizontalAccuracyMeters = 6.0,
                elevationMeters = 535.0,
                speedMps = 1.4
            )
        )
        runCurrent()
        assertThat(app.walk.progressState.value.followMarkerDistanceMeters).isNotNull()
        assertThat(app.walk.openedTrail.value?.hike).isEqualTo(latest)
    }

    @Test
    fun aLateDriveCallbackCannotEndAWalkOnANewerLine() = afterLocalEdit { app ->
        assertThat(app.walk.startByHand(hike.id)).isTrue()
        val key = checkNotNull(app.walk.sessionState.value.activeWalkKey)
        app.walk.onHikeRouteChanged(hike.id, incoming.route)
        runCurrent()

        assertThat(app.walk.sessionState.value.activeWalkKey).isEqualTo(key)
        assertThat(library.openWalk(hike.id)?.isAlong(latest.route)).isTrue()
    }

    @Test
    fun aRetainedDetailCannotUndoAStartWhileTheDriveEditIsStillBeingDelivered() = inDetail { app ->
        app.walk.detachForegroundHike(hike.id)
        runCurrent()
        library.commitRoute(incoming)
        assertThat(app.walk.startByHand(hike.id)).isTrue()
        val key = checkNotNull(app.walk.sessionState.value.activeWalkKey)
        app.walk.attachForegroundHike(hike, RouteProfile.from(hike.route))
        runCurrent()

        assertThat(app.walk.sessionState.value.activeWalkKey).isEqualTo(key)
        assertThat(app.walk.openedTrail.value?.hike).isEqualTo(incoming)
    }

    @Test
    fun aDuplicateStartDoesNotReadTheLibraryWhileAnActiveWalkNeedsTheLock() = inDetail { app ->
        assertThat(app.walk.startByHand(hike.id)).isTrue()
        val reads = library.hikeReads
        assertThat(app.walk.startByHand(hike.id)).isFalse()
        assertThat(library.hikeReads).isEqualTo(reads)
        assertThat(app.walk.pause()).isTrue()
    }

    private fun afterLocalEdit(test: suspend TestScope.(HikeReminderLaunch) -> Unit) = inDetail { app ->
        // The Drive transaction is complete. Its callback can wait for a separate, local write.
        library.commitRoute(incoming)
        library.commitRoute(latest)
        app.walk.onHikeRouteChanged(hike.id, latest.route)
        app.walk.attachForegroundHike(latest, RouteProfile.from(latest.route))
        runCurrent()
        assertThat(app.walk.openedTrail.value?.hike).isEqualTo(latest)
        test(app)
    }

    private fun inDetail(test: suspend TestScope.(HikeReminderLaunch) -> Unit) = runTest {
        val app = HikeReminderLaunch(StandardTestDispatcher(testScheduler), tempFolder.newFolder(), clock, library)
        try {
            app.openShell()
            app.walk.attachForegroundHike(hike, RouteProfile.from(hike.route))
            runCurrent()
            test(app)
        } finally {
            app.end()
        }
    }
}
