package app.openhikes.shell

import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.CommunityOverlayState
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapPhotoPinItem
import app.openhikes.core.map.PhotoCaptureAlert
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPhotosMapInteractionHandler
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.map.WalkOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.PhotoMapPin
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteTint
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeHikerPositionFeed
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import app.openhikes.core.ui.haptics.InteractionHaptic
import app.openhikes.core.ui.navigation.CommunityTrailPreviewRoute
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.HikePlaceDetailRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.OpenHikesRoute
import app.openhikes.core.ui.navigation.RecordingRoute
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MapShellViewModelPhotoPreviewTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun aTapOnTheMapClosesAnOpenPhotoPreviewAndDoesNothingElseOnEveryScreenThatPinsPhotos() = runTest {
        val claimCoordinator = MapClaimCoordinator()
        val photosOverlayState = TrailPhotosOverlayState()
        val shellVm = shellBesideATrail(claimCoordinator, photosOverlayState)
        val screens = listOf(
            HikeDetailRoute(PHOTOS_HIKE),
            HikePlaceDetailRoute(PHOTOS_HIKE, placeId = "place"),
            CommunityTrailPreviewRoute(listingId = "listing"),
            RecordingRoute
        )

        screens.forEach { route ->
            openPhotoPreview(shellVm, claimCoordinator, photosOverlayState, route)
            val handedOnBefore = claimCoordinator.pendingMapTap.value

            val usedTap = shellVm.onMapTap(ON_TRAIL)

            advanceUntilIdle()
            assertWithMessage("$route uses the tap").that(usedTap).isTrue()
            assertWithMessage("$route keeps its pin").that(shellVm.trailPhotosOverlay.value?.pins).hasSize(1)
            assertWithMessage("$route closes").that(shellVm.trailPhotosOverlay.value?.selectedPinId).isNull()
            assertWithMessage("$route opens no trail").that(shellVm.openHikeFromMapRequest.value).isNull()
            assertWithMessage("$route hands no tap on")
                .that(claimCoordinator.pendingMapTap.value).isEqualTo(handedOnBefore)
            // The next tap on bare map means what it did before the preview opened.
            assertWithMessage("$route").that(shellVm.onMapTap(OFF_TRAIL)).isFalse()
        }
    }

    @Test
    fun onlyOpeningAPreviewByHandOrHittingATrailPlaysATapAndOnlyANewPhotoFailurePlaysARefusal() = runTest {
        val claims = MapClaimCoordinator()
        val photos = TrailPhotosOverlayState()
        val shell = shellBesideATrail(claims, photos)
        val route = HikeDetailRoute(PHOTOS_HIKE)
        shell.interactionHaptics.test {
            openPhotoPreview(shell, claims, photos, route)
            shell.onMapTap(ON_TRAIL) // Dismisses the programmatically opened preview.
            shell.onMapTap(OFF_TRAIL)
            advanceUntilIdle()
            expectNoEvents()

            photos.togglePin(route, "photo")
            assertThat(awaitItem()).isEqualTo(InteractionHaptic.TARGET_HIT)
            photos.togglePin(route, "photo")
            advanceUntilIdle()
            expectNoEvents()
            shell.onMapTap(ON_TRAIL)
            assertThat(awaitItem()).isEqualTo(InteractionHaptic.TARGET_HIT)
            shell.onConsumeOpenHikeFromMapRequest(requireNotNull(shell.openHikeFromMapRequest.value).first)

            shell.createPhotoCaptureCallbacks().onCameraCaptureFailed(PhotoCaptureAlert.CAMERA_SAVE_FAILED)
            assertThat(awaitItem()).isEqualTo(InteractionHaptic.FAILED)
            shell.createPhotoCaptureCallbacks().onDismissAlert()
            advanceUntilIdle()
            expectNoEvents()
        }
    }

    @Test
    fun theTapRightAfterTheOneThatClosedAPhotoPreviewOpensTheTrailItLandsOn() = runTest {
        val claimCoordinator = MapClaimCoordinator()
        val photosOverlayState = TrailPhotosOverlayState()
        val shellVm = shellBesideATrail(claimCoordinator, photosOverlayState)
        openPhotoPreview(shellVm, claimCoordinator, photosOverlayState, HikeDetailRoute(PHOTOS_HIKE))

        // Nothing runs between the two, so the map still draws the preview at the second.
        shellVm.onMapTap(OFF_TRAIL)
        val usedSecondTap = shellVm.onMapTap(ON_TRAIL)

        assertThat(usedSecondTap).isTrue()
        assertThat(shellVm.openHikeFromMapRequest.value?.second).isEqualTo(TRAIL_HIKE)
    }

    @Test
    fun aPhotoPreviewTakesNoTapOnceItsPhotoIsDeletedOrItsScreenIsLeft() = runTest {
        val claimCoordinator = MapClaimCoordinator()
        val photosOverlayState = TrailPhotosOverlayState()
        val shellVm = shellBesideATrail(claimCoordinator, photosOverlayState)
        val route = HikeDetailRoute(PHOTOS_HIKE)

        openPhotoPreview(shellVm, claimCoordinator, photosOverlayState, route)
        val handler = requireNotNull(shellVm.trailPhotosHandler())
        photosOverlayState.setPins(route, pins = emptyList(), handler = handler)
        shellVm.onMapTap(ON_TRAIL)
        val afterDeletion = requireNotNull(shellVm.openHikeFromMapRequest.value)
        assertThat(afterDeletion.second).isEqualTo(TRAIL_HIKE)

        openPhotoPreview(shellVm, claimCoordinator, photosOverlayState, route)
        shellVm.syncBackStack(listOf(MapHomeRoute))
        shellVm.onMapTap(ON_TRAIL)
        assertThat(shellVm.openHikeFromMapRequest.value).isEqualTo(afterDeletion.first + 1 to TRAIL_HIKE)
    }

    /** A shell whose map shows one finished trail, through [ON_TRAIL], at a zoom where a tap there hits it. */
    private fun TestScope.shellBesideATrail(
        claimCoordinator: MapClaimCoordinator,
        photosOverlayState: TrailPhotosOverlayState
    ): MapShellViewModel {
        val trail = Hike(
            id = TRAIL_HIKE,
            title = "Ridge Trail",
            distanceMeters = 500.0,
            dateEpochMillis = 10_000L,
            route = listOf(RouteCoordinate(47.750, 12.850), RouteCoordinate(47.755, 12.855))
        )
        val shellVm = createViewModel(trail, claimCoordinator, photosOverlayState)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { shellVm.chromeUiState.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { shellVm.trailPhotosOverlay.collect {} }
        shellVm.onCameraChanged(MapCameraState(center = ON_TRAIL, zoom = 14.0))
        return shellVm
    }

    private fun TestScope.openPhotoPreview(
        shellVm: MapShellViewModel,
        claimCoordinator: MapClaimCoordinator,
        photosOverlayState: TrailPhotosOverlayState,
        route: OpenHikesRoute
    ) {
        val photo = HikePhoto(
            id = "photo",
            hikeId = PHOTOS_HIKE,
            capturedAtEpochMillis = 1_000L,
            coordinate = GeoCoordinate(47.720, 12.830)
        )
        val pins = PhotoMapPin.pinsFor(listOf(photo)).map { pin ->
            MapPhotoPinItem(pin = pin, tintHex = RouteTint.DEFAULT_HEX, spokenLabel = "Photo")
        }
        shellVm.syncBackStack(listOf(MapHomeRoute, route))
        claimCoordinator.registerClaim(MapClaim(routeKey = route, depth = 1))
        photosOverlayState.setPins(route, pins, object : TrailPhotosMapInteractionHandler {})
        assertThat(photosOverlayState.openPhotoPin(route, photo.id, pin = null)).isTrue()
        advanceUntilIdle()
        assertThat(shellVm.trailPhotosOverlay.value?.selectedPin?.id).isEqualTo(photo.id)
    }

    private fun createViewModel(
        trail: Hike,
        claimCoordinator: MapClaimCoordinator,
        photosOverlayState: TrailPhotosOverlayState
    ): MapShellViewModel = MapShellViewModel(
        userSettingsRepository = FakeUserSettingsRepository(),
        hikeRepository = FakeHikeRepository(listOf(trail)),
        offlineCountryRepository = FakeOfflineCountryRepository(),
        firstRunTipsRepository = FakeFirstRunTipsRepository(),
        mapClaimCoordinator = claimCoordinator,
        recordingController = FakeRecordingController(),
        trailWalkController = FakeTrailWalkController(),
        routeHighlightState = RouteHighlightState(),
        walkOverlayState = WalkOverlayState(),
        routeEditOverlayState = RouteEditOverlayState(),
        trailDraftOverlayState = TrailDraftOverlayState(),
        mapCameraTracker = MapCameraTracker(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = photosOverlayState,
        communityOverlayState = CommunityOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        weatherRepository = FakeWeatherRepository(),
        locationFeed = FakeLocationFeed(),
        hikerPositionFeed = FakeHikerPositionFeed(),
        clock = TestClock(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        appReviewPrompt = FakeAppReviewPrompt()
    )

    private companion object {
        val TRAIL_HIKE = HikeId("h-trail")
        val PHOTOS_HIKE = HikeId("h-photos")
        val ON_TRAIL = GeoCoordinate(47.7525, 12.8525)
        val OFF_TRAIL = GeoCoordinate(47.7600, 12.8000)
    }
}
