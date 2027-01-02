package app.openhikes.shell

import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikerPosition
import app.openhikes.core.model.HikerTrackingMode
import app.openhikes.core.testing.android.FakeHikerPositionFeed
import app.openhikes.core.testing.android.FakeLocationFeed
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MyLocationCoordinatorTest {
    private val locationFeed = FakeLocationFeed()
    private val positionFeed = FakeHikerPositionFeed()
    private val cameraCommands = MutableStateFlow<MapCameraCommand?>(null)
    private val asked = mutableListOf<GeoCoordinate>()

    @Test
    fun firstTapFollowsAndLaterTapsToggleHeadingUpOnceAHeadingIsKnown() = runTest {
        val coordinator = coordinator()
        observe(coordinator)
        positionFeed.emit(hiker(headingDegrees = null))
        runCurrent()

        coordinator.onButtonTap()
        runCurrent()
        assertThat(coordinator.trackingMode.value).isEqualTo(HikerTrackingMode.FOLLOW)

        coordinator.onButtonTap()
        runCurrent()
        assertThat(coordinator.trackingMode.value).isEqualTo(HikerTrackingMode.FOLLOW)

        positionFeed.emit(hiker(headingDegrees = 90.0))
        runCurrent()
        coordinator.onButtonTap()
        runCurrent()
        assertThat(coordinator.trackingMode.value).isEqualTo(HikerTrackingMode.FOLLOW_HEADING)

        coordinator.onButtonTap()
        runCurrent()
        assertThat(coordinator.trackingMode.value).isEqualTo(HikerTrackingMode.FOLLOW)
    }

    @Test
    fun losingTheHeadingWhileHeadingUpFallsBackToNorthUpFollowing() = runTest {
        val coordinator = coordinator()
        observe(coordinator)
        positionFeed.emit(hiker(headingDegrees = 45.0))
        runCurrent()
        coordinator.onButtonTap()
        coordinator.onButtonTap()
        runCurrent()
        assertThat(coordinator.trackingMode.value).isEqualTo(HikerTrackingMode.FOLLOW_HEADING)

        positionFeed.emit(hiker(headingDegrees = null))
        runCurrent()

        assertThat(coordinator.trackingMode.value).isEqualTo(HikerTrackingMode.FOLLOW)
    }

    @Test
    fun movingTheMapByHandReleasesTheCamera() = runTest {
        val coordinator = coordinator()
        observe(coordinator)
        coordinator.onButtonTap()
        runCurrent()

        coordinator.onUserCameraGesture()
        runCurrent()

        assertThat(coordinator.trackingMode.value).isEqualTo(HikerTrackingMode.FREE)
    }

    @Test
    fun framingAnotherPlaceReleasesTheCameraButZoomAndCompassCommandsKeepFollowing() = runTest {
        val coordinator = coordinator()
        observe(coordinator)
        coordinator.onButtonTap()
        runCurrent()

        cameraCommands.value = MapCameraCommand.ZoomIn(id = 1L)
        runCurrent()
        cameraCommands.value = MapCameraCommand.ResetNorth(id = 2L)
        runCurrent()
        assertThat(coordinator.trackingMode.value).isEqualTo(HikerTrackingMode.FOLLOW)

        cameraCommands.value = MapCameraCommand.FitBounds(
            id = 3L,
            bounds = GeoBoundingBox(southLat = 47.0, westLon = 12.0, northLat = 48.0, eastLon = 13.0)
        )
        runCurrent()
        assertThat(coordinator.trackingMode.value).isEqualTo(HikerTrackingMode.FREE)

        coordinator.onButtonTap()
        runCurrent()
        cameraCommands.value = MapCameraCommand.MoveTo(id = 4L, center = GeoCoordinate(47.55, 12.97))
        runCurrent()
        assertThat(coordinator.trackingMode.value).isEqualTo(HikerTrackingMode.FREE)
    }

    @Test
    fun theRecordingScreenFollowingEachNewPointKeepsHeadingUpTracking() = runTest {
        val coordinator = coordinator()
        observe(coordinator)
        positionFeed.emit(hiker(headingDegrees = 120.0))
        runCurrent()
        coordinator.onButtonTap()
        coordinator.onButtonTap()
        runCurrent()

        cameraCommands.value = MapCameraCommand.MoveTo(
            id = 1L,
            center = GeoCoordinate(latitude = 47.7215, longitude = 12.825),
            zoom = 16.0,
            followsHiker = true
        )
        runCurrent()

        assertThat(coordinator.trackingMode.value).isEqualTo(HikerTrackingMode.FOLLOW_HEADING)
    }

    @Test
    fun tappingTheCompassWhileHeadingUpKeepsTheMapNorthUp() = runTest {
        val coordinator = coordinator()
        observe(coordinator)
        positionFeed.emit(hiker(headingDegrees = 120.0))
        runCurrent()
        coordinator.onButtonTap()
        coordinator.onButtonTap()
        runCurrent()
        assertThat(coordinator.trackingMode.value).isEqualTo(HikerTrackingMode.FOLLOW_HEADING)

        cameraCommands.value = MapCameraCommand.ResetNorth(id = 1L)
        runCurrent()
        positionFeed.emit(hiker(headingDegrees = 125.0))
        runCurrent()

        assertThat(coordinator.trackingMode.value).isEqualTo(HikerTrackingMode.FOLLOW)
    }

    @Test
    fun tapWithoutAccessAsksOnceAndStartsFollowingWhenGranted() = runTest {
        locationFeed.setPermission(LocationPermissionStatus.DENIED)
        val coordinator = coordinator()
        observe(coordinator)

        coordinator.onButtonTap()
        runCurrent()
        val token = checkNotNull(coordinator.permissionRequest.value)
        assertThat(coordinator.trackingMode.value).isEqualTo(HikerTrackingMode.FREE)

        coordinator.onPermissionPromptShown(token)
        assertThat(coordinator.permissionRequest.value).isNull()

        locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
        coordinator.onPermissionResult(granted = true)
        runCurrent()

        assertThat(coordinator.trackingMode.value).isEqualTo(HikerTrackingMode.FOLLOW)
        assertThat(coordinator.showDeniedNotice.value).isFalse()
    }

    @Test
    fun decliningThePromptExplainsWhyAndLeavesTheCameraFree() = runTest {
        locationFeed.setPermission(LocationPermissionStatus.DENIED)
        val coordinator = coordinator()
        observe(coordinator)
        coordinator.onButtonTap()
        runCurrent()

        coordinator.onPermissionResult(granted = false)
        runCurrent()

        assertThat(coordinator.trackingMode.value).isEqualTo(HikerTrackingMode.FREE)
        assertThat(coordinator.showDeniedNotice.value).isTrue()

        coordinator.onDismissDeniedNotice()
        assertThat(coordinator.showDeniedNotice.value).isFalse()
    }

    @Test
    fun positionListeningStopsOnceTheMapStopsObserving() = runTest {
        val coordinator = coordinator()
        assertThat(positionFeed.activeCollectorCount).isEqualTo(0)

        val observer = observe(coordinator)
        assertThat(positionFeed.activeCollectorCount).isEqualTo(1)
        positionFeed.emit(hiker(headingDegrees = 90.0))
        runCurrent()

        observer.cancel()
        runCurrent()
        assertThat(positionFeed.activeCollectorCount).isEqualTo(1)
        assertThat(coordinator.hikerPosition.value).isNotNull()
        advanceTimeBy(STOP_TIMEOUT_MILLIS + 1L)
        runCurrent()

        assertThat(positionFeed.activeCollectorCount).isEqualTo(0)
        // The position from before the map left is not replayed when it comes back.
        assertThat(coordinator.hikerPosition.value).isNull()
    }

    @Test
    fun turningFollowingOnAsksAboutTheHikerOnceWhereTheDotIs() = runTest {
        val coordinator = coordinator()
        observe(coordinator)
        positionFeed.emit(hiker(headingDegrees = 90.0))
        runCurrent()
        assertThat(asked).isEmpty()

        coordinator.onButtonTap()
        assertThat(asked).containsExactly(HERE)

        // Heading-up, north-up again, the compass, and walking on are still the same follow.
        repeat(3) {
            coordinator.onButtonTap()
            runCurrent()
        }
        cameraCommands.value = MapCameraCommand.ResetNorth(id = 1L)
        positionFeed.emit(hiker(headingDegrees = 90.0, coordinate = FARTHER_ON))
        runCurrent()
        assertThat(asked).containsExactly(HERE)

        coordinator.onUserCameraGesture()
        coordinator.onButtonTap()
        assertThat(asked).containsExactly(HERE, FARTHER_ON).inOrder()
    }

    @Test
    fun aTapAfterAnotherSubjectAsksAgainThoughTheMapStillFollows() = runTest {
        val coordinator = coordinator()
        observe(coordinator)
        positionFeed.emit(hiker(headingDegrees = 90.0))
        runCurrent()
        coordinator.onButtonTap()

        coordinator.onAnotherSubjectChosen()
        assertThat(asked).containsExactly(HERE)

        repeat(2) {
            coordinator.onButtonTap()
            runCurrent()
        }
        assertThat(asked).containsExactly(HERE, HERE)
    }

    @Test
    fun aTapBeforeTheFirstPositionAsksOnceItComes() = runTest {
        val coordinator = coordinator()
        observe(coordinator)
        coordinator.onButtonTap()
        runCurrent()
        assertThat(asked).isEmpty()

        positionFeed.emit(hiker(headingDegrees = null))
        runCurrent()
        positionFeed.emit(hiker(headingDegrees = null, coordinate = FARTHER_ON))
        runCurrent()

        assertThat(asked).containsExactly(HERE)
    }

    @Test
    fun grantingTheAccessATapAskedForAsksAboutTheHiker() = runTest {
        locationFeed.setPermission(LocationPermissionStatus.DENIED)
        val coordinator = coordinator()
        observe(coordinator)
        coordinator.onButtonTap()

        locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
        coordinator.onPermissionResult(granted = true)
        positionFeed.emit(hiker(headingDegrees = null))
        runCurrent()

        assertThat(asked).containsExactly(HERE)
    }

    @Test
    fun movingTheMapByHandBeforeTheFirstPositionAsksNothing() = runTest {
        assertNothingAskedAfter { onUserCameraGesture() }
    }

    @Test
    fun framingAnotherPlaceBeforeTheFirstPositionAsksNothing() = runTest {
        assertNothingAskedAfter {
            cameraCommands.value = MapCameraCommand.MoveTo(id = 1L, center = FARTHER_ON)
        }
    }

    @Test
    fun choosingAnotherSubjectBeforeTheFirstPositionAsksNothingAndKeepsFollowing() = runTest {
        val coordinator = assertNothingAskedAfter { onAnotherSubjectChosen() }
        assertThat(coordinator.trackingMode.value).isEqualTo(HikerTrackingMode.FOLLOW)
    }

    private fun TestScope.assertNothingAskedAfter(change: MyLocationCoordinator.() -> Unit): MyLocationCoordinator {
        val coordinator = coordinator()
        observe(coordinator)
        coordinator.onButtonTap()
        runCurrent()

        coordinator.change()
        runCurrent()
        positionFeed.emit(hiker(headingDegrees = null))
        runCurrent()

        assertThat(asked).isEmpty()
        return coordinator
    }

    private fun TestScope.coordinator(): MyLocationCoordinator = MyLocationCoordinator(
        hikerPositionFeed = positionFeed,
        locationFeed = locationFeed,
        pendingCameraCommand = cameraCommands,
        scope = backgroundScope,
        onHikerAsked = asked::add
    ).also { runCurrent() }

    /** Subscribes the way the map renderer and the button do while the app is in the foreground. */
    private fun TestScope.observe(coordinator: MyLocationCoordinator): Job {
        val job = backgroundScope.launch {
            launch { coordinator.hikerPosition.collect {} }
            coordinator.trackingMode.collect {}
        }
        runCurrent()
        return job
    }

    private fun hiker(headingDegrees: Double?, coordinate: GeoCoordinate = HERE): HikerPosition = HikerPosition(
        coordinate = coordinate,
        accuracyMeters = 8.0,
        headingDegrees = headingDegrees
    )

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        val HERE = GeoCoordinate(latitude = 47.7215, longitude = 12.825)
        val FARTHER_ON = GeoCoordinate(latitude = 47.7315, longitude = 12.825)
    }
}
