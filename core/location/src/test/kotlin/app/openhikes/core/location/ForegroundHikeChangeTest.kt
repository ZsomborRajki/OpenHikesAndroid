package app.openhikes.core.location

import app.openhikes.core.model.HikePhoto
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
class ForegroundHikeChangeTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val clock = TestClock()
    private val hike = PausedWalkFixture(clock).hike
    private val profile = RouteProfile.from(hike.route)
    private val library = DefaultTrailWalkControllerTest.WalkTestHikeRepository(listOf(hike))

    @Test
    fun updatingPhotosKeepsTheVisitMarkerAndActiveWalk() = inDetail { app, _ ->
        val controller = app.walk
        assertThat(controller.startByHand(hike.id)).isTrue()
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
        val marker = checkNotNull(controller.progressState.value.followMarkerDistanceMeters)
        val key = checkNotNull(controller.sessionState.value.activeWalkKey)
        val visit = checkNotNull(controller.openedTrail.value).visit

        val photo = HikePhoto(id = "summit", hikeId = hike.id, capturedAtEpochMillis = clock.now().toEpochMilli())
        controller.attachForegroundHike(hike.copy(photos = listOf(photo)), profile)
        runCurrent()
        assertThat(controller.openedTrail.value?.hike?.photos).containsExactly(photo)
        assertThat(controller.openedTrail.value?.visit).isEqualTo(visit)
        assertThat(controller.progressState.value.followMarkerDistanceMeters).isEqualTo(marker)
        assertThat(controller.sessionState.value.activeWalkKey).isEqualTo(key)
    }

    @Test
    fun startAfterAnEditUsesTheSavedLineBeforeTheDetailCanAttachItsNewProfile() = inDetail { app, busy ->
        val controller = app.walk
        // Editing leaves the detail attached. Start reaches the engine before the edit callback
        // runs there, and the detail is still waiting for its read and profile.
        val edited = hike.copy(route = hike.route.dropLast(1))
        library.replaceHikes(listOf(edited))
        busy.isHolding = true
        controller.onHikeRouteChanged(hike.id, edited.route)
        busy.isHolding = false
        assertThat(controller.startByHand(hike.id)).isTrue()
        assertThat(library.openWalk(hike.id)?.isAlong(edited.route)).isTrue()
        val key = checkNotNull(controller.sessionState.value.activeWalkKey)

        busy.release()
        controller.attachForegroundHike(edited, RouteProfile.from(edited.route))
        runCurrent()
        assertThat(controller.sessionState.value.activeWalkKey).isEqualTo(key)
        assertThat(library.savedWalks()).isEmpty()
    }

    private fun inDetail(test: suspend TestScope.(HikeReminderLaunch, HoldingDispatcher) -> Unit) = runTest {
        val dispatcher = HoldingDispatcher(StandardTestDispatcher(testScheduler))
        val app = HikeReminderLaunch(dispatcher, tempFolder.newFolder(), clock, library)
        try {
            app.openShell()
            app.walk.attachForegroundHike(hike, profile)
            runCurrent()
            assertThat(app.walk.openedTrail.value?.hike).isEqualTo(hike)
            test(app, dispatcher)
        } finally {
            dispatcher.release()
            app.end()
        }
    }
}
