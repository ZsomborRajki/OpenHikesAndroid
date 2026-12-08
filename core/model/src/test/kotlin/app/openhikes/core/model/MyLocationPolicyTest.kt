package app.openhikes.core.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class MyLocationPolicyTest {
    @Test
    fun tapWithoutLocationAccessAsksForPermissionFromEveryMode() {
        HikerTrackingMode.entries.forEach { mode ->
            assertThat(tap(mode, hasLocationAccess = false, hasHeading = true))
                .isEqualTo(MyLocationTapOutcome.RequestPermission)
        }
    }

    @Test
    fun firstTapCentersAndFollowsNorthUp() {
        assertThat(tap(HikerTrackingMode.FREE, hasHeading = true))
            .isEqualTo(MyLocationTapOutcome.Track(HikerTrackingMode.FOLLOW))
    }

    @Test
    fun secondTapTurnsTheMapToTheHeadingAndThirdTapReturnsNorthUp() {
        assertThat(tap(HikerTrackingMode.FOLLOW, hasHeading = true))
            .isEqualTo(MyLocationTapOutcome.Track(HikerTrackingMode.FOLLOW_HEADING))
        assertThat(tap(HikerTrackingMode.FOLLOW_HEADING, hasHeading = true))
            .isEqualTo(MyLocationTapOutcome.Track(HikerTrackingMode.FOLLOW))
    }

    @Test
    fun withoutAHeadingTappingWhileFollowingKeepsFollowing() {
        assertThat(tap(HikerTrackingMode.FOLLOW, hasHeading = false))
            .isEqualTo(MyLocationTapOutcome.Track(HikerTrackingMode.FOLLOW))
    }

    @Test
    fun movingTheMapByHandAlwaysReleasesTheCamera() {
        assertThat(MyLocationPolicy.onMapGesture()).isEqualTo(HikerTrackingMode.FREE)
    }

    @Test
    fun theCameraFollowsTheHeadingOnlyWhileHeadingUp() {
        val position = HikerPosition(
            coordinate = GeoCoordinate(latitude = 47.71842, longitude = 12.83177),
            accuracyMeters = 6.0,
            headingDegrees = 120.0
        )

        assertThat(MyLocationPolicy.cameraSubject(HikerTrackingMode.FOLLOW, position))
            .isEqualTo(HikerPosition(coordinate = position.coordinate))
        assertThat(MyLocationPolicy.cameraSubject(HikerTrackingMode.FOLLOW_HEADING, position))
            .isEqualTo(HikerPosition(coordinate = position.coordinate, headingDegrees = 120.0))
        // A compass tick while following north-up leaves the subject, and so the camera, unchanged.
        assertThat(MyLocationPolicy.cameraSubject(HikerTrackingMode.FOLLOW, position.copy(headingDegrees = 150.0)))
            .isEqualTo(MyLocationPolicy.cameraSubject(HikerTrackingMode.FOLLOW, position))
    }

    @Test
    fun tappingTheCompassLeavesHeadingUpButKeepsFollowing() {
        assertThat(MyLocationPolicy.onResetNorth(HikerTrackingMode.FOLLOW_HEADING)).isEqualTo(HikerTrackingMode.FOLLOW)
        assertThat(MyLocationPolicy.onResetNorth(HikerTrackingMode.FOLLOW)).isEqualTo(HikerTrackingMode.FOLLOW)
        assertThat(MyLocationPolicy.onResetNorth(HikerTrackingMode.FREE)).isEqualTo(HikerTrackingMode.FREE)
    }

    @Test
    fun permissionAnswerStartsFollowingOnlyWhenGranted() {
        assertThat(MyLocationPolicy.onPermissionResult(granted = true)).isEqualTo(HikerTrackingMode.FOLLOW)
        assertThat(MyLocationPolicy.onPermissionResult(granted = false)).isEqualTo(HikerTrackingMode.FREE)
    }

    @Test
    fun losingTheHeadingDropsHeadingUpBackToNorthUpFollowing() {
        assertThat(MyLocationPolicy.reconcile(HikerTrackingMode.FOLLOW_HEADING, hasHeading = false))
            .isEqualTo(HikerTrackingMode.FOLLOW)
        assertThat(MyLocationPolicy.reconcile(HikerTrackingMode.FOLLOW_HEADING, hasHeading = true))
            .isEqualTo(HikerTrackingMode.FOLLOW_HEADING)
        assertThat(MyLocationPolicy.reconcile(HikerTrackingMode.FREE, hasHeading = false))
            .isEqualTo(HikerTrackingMode.FREE)
    }

    @Test
    fun followZoomsInToTheMinimumButNeverZoomsOut() {
        assertThat(MyLocationPolicy.zoomForFollow(currentZoom = 9.0))
            .isEqualTo(MyLocationPolicy.FOLLOW_MINIMUM_ZOOM)
        assertThat(MyLocationPolicy.zoomForFollow(currentZoom = 17.5)).isEqualTo(17.5)
    }

    @Test
    fun freeCameraIsNeverMoved() {
        assertThat(target(HikerTrackingMode.FREE, lastApplied = HikerTrackingMode.FOLLOW)).isNull()
    }

    @Test
    fun firstFollowMoveCentersAndZoomsInWhileKeepingAHandChosenRotation() {
        assertThat(target(HikerTrackingMode.FOLLOW, lastApplied = HikerTrackingMode.FREE, currentZoom = 9.0))
            .isEqualTo(HikerCameraTarget(center = hiker.coordinate, zoom = MyLocationPolicy.FOLLOW_MINIMUM_ZOOM))
    }

    @Test
    fun laterFollowMovesOnlyRecenterSoAHandChosenZoomSurvives() {
        assertThat(target(HikerTrackingMode.FOLLOW, lastApplied = HikerTrackingMode.FOLLOW, currentZoom = 9.0))
            .isEqualTo(HikerCameraTarget(center = hiker.coordinate))
    }

    @Test
    fun headingUpTurnsTheMapToTheHeadingAndLeavingItRestoresNorthUp() {
        assertThat(target(HikerTrackingMode.FOLLOW_HEADING, lastApplied = HikerTrackingMode.FOLLOW))
            .isEqualTo(HikerCameraTarget(center = hiker.coordinate, bearing = 135.0))
        assertThat(target(HikerTrackingMode.FOLLOW, lastApplied = HikerTrackingMode.FOLLOW_HEADING))
            .isEqualTo(HikerCameraTarget(center = hiker.coordinate, bearing = 0.0))
    }

    @Test
    fun headingUpWithoutAHeadingLeavesTheBearingAlone() {
        val target = MyLocationPolicy.cameraTarget(
            mode = HikerTrackingMode.FOLLOW_HEADING,
            lastAppliedMode = HikerTrackingMode.FOLLOW_HEADING,
            position = hiker.copy(headingDegrees = null),
            currentZoom = 16.0
        )
        assertThat(target).isEqualTo(HikerCameraTarget(center = hiker.coordinate))
    }

    private val hiker = HikerPosition(
        coordinate = GeoCoordinate(latitude = 47.7215, longitude = 12.825),
        accuracyMeters = 8.0,
        headingDegrees = 135.0
    )

    private fun target(
        mode: HikerTrackingMode,
        lastApplied: HikerTrackingMode,
        currentZoom: Double = 16.0
    ): HikerCameraTarget? = MyLocationPolicy.cameraTarget(mode, lastApplied, hiker, currentZoom)

    private fun tap(
        mode: HikerTrackingMode,
        hasLocationAccess: Boolean = true,
        hasHeading: Boolean
    ): MyLocationTapOutcome = MyLocationPolicy.onButtonTap(mode, hasLocationAccess, hasHeading)
}
