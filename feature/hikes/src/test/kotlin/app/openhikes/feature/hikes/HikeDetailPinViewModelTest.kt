package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.TrailWalkProgressState
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapPhotoPinItem
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteProfile
import app.openhikes.core.model.TrailWalkRecord
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeHikeCommonsPhotoSearch
import app.openhikes.core.testing.android.FakeHikeLinkRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWatchTrailSender
import app.openhikes.core.ui.navigation.HikeDetailRoute
import com.google.common.truth.Truth.assertThat
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Rule
import org.junit.Test

/**
 * The map's pin under the hike's graph tracker belongs to the hike's screen only while that screen
 * owns the map: a screen pushed over it (a walk's summary, a photo) has the map and its own pin, and
 * the hike's pin comes back when the hike's screen owns the map again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HikeDetailPinViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun pinStaysWithTheScreenOnTopAndComesBackUnderTheTrackerWhenTheScreenOwnsTheMapAgain() = runTest {
        val hike = sampleDetailHike()
        val coordinator = MapClaimCoordinator()
        val highlightState = RouteHighlightState()
        val walkController = FakeTrailWalkController()
        val viewModel = createViewModel(hike, walkController, coordinator, highlightState)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val profile = checkNotNull(expectMostRecentItem().profile)

            // Nothing stood the tracker yet, so owning the map places no pin.
            assertThat(highlightState.highlight.value).isNull()
            viewModel.onScrubDistance(profile.totalDistanceMeters * 0.7)
            val hikePin = checkNotNull(highlightState.highlight.value)
            val pushedRoute = "walk-summary"

            // A walk's summary pushed over the hike's screen takes the map and stands its own pin.
            coordinator.syncBackStack(listOf(HikeDetailRoute(hike.id), pushedRoute))
            coordinator.registerClaim(MapClaim(routeKey = pushedRoute, depth = 1, selectedHikeId = hike.id))
            val summaryPin = highlightState.pin()
            summaryPin.move(hikePin.copy(coordinate = checkNotNull(profile.coordinateAt(10.0))))
            advanceUntilIdle()

            // The follow marker moves the tracker, but the pin under the summary stays its own.
            walkController.setProgress(
                TrailWalkProgressState(
                    hikeId = hike.id,
                    followMarkerHikeId = hike.id,
                    followMarkerRouteRevision = TrailWalkRecord.routeRevision(hike.route),
                    followMarkerDistanceMeters = profile.totalDistanceMeters * 0.4
                )
            )
            advanceUntilIdle()
            assertThat(viewModel.scrubDistanceMeters.value).isWithin(1e-3).of(profile.totalDistanceMeters * 0.4)
            assertThat(highlightState.highlight.value?.coordinate).isEqualTo(profile.coordinateAt(10.0))

            // Popped: the hike's screen owns the map again and puts its pin back under its tracker
            // before the summary's ViewModel is cleared, which leaves that pin alone.
            coordinator.syncBackStack(listOf(HikeDetailRoute(hike.id)))
            advanceUntilIdle()
            summaryPin.clear()
            assertThat(highlightState.highlight.value?.coordinate)
                .isEqualTo(profile.coordinateAt(profile.totalDistanceMeters * 0.4))

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun followMarkerKeepsMovingThePinUnderAScreenThatPlacedNoPinOfItsOwn() = runTest {
        val hike = sampleDetailHike()
        val coordinator = MapClaimCoordinator()
        val highlightState = RouteHighlightState()
        val walkController = FakeTrailWalkController()
        val viewModel = createViewModel(hike, walkController, coordinator, highlightState)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val profile = checkNotNull(expectMostRecentItem().profile)
            walkController.setProgress(followMarkerAt(hike, profile.totalDistanceMeters * 0.2))
            advanceUntilIdle()
            assertThat(highlightState.highlight.value?.coordinate)
                .isEqualTo(profile.coordinateAt(profile.totalDistanceMeters * 0.2))

            // Record (or Edit Route, or a place) pushed over the hike's screen takes the map but
            // places no pin, so the walk's pin goes on following the hiker.
            val pushedRoute = "recording"
            coordinator.syncBackStack(listOf(HikeDetailRoute(hike.id), pushedRoute))
            coordinator.registerClaim(MapClaim(routeKey = pushedRoute, depth = 1))
            advanceUntilIdle()
            walkController.setProgress(followMarkerAt(hike, profile.totalDistanceMeters * 0.6))
            advanceUntilIdle()
            assertThat(highlightState.highlight.value?.coordinate)
                .isEqualTo(profile.coordinateAt(profile.totalDistanceMeters * 0.6))

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun clearingAFollowMarkerLeavesTheHikersOwnScrubPositionAlone() = runTest {
        val hike = sampleDetailHike()
        val highlight = RouteHighlightState()
        val controller = FakeTrailWalkController()
        val detail = createViewModel(hike, controller, MapClaimCoordinator(), highlight)
        advanceUntilIdle()
        controller.setProgress(followMarkerAt(hike, 55.0))
        advanceUntilIdle()
        detail.onScrubDistance(25.0)
        controller.setProgress(TrailWalkProgressState())
        advanceUntilIdle()
        assertThat(detail.scrubDistanceMeters.value).isEqualTo(25.0)
        assertThat(highlight.highlight.value?.coordinate).isEqualTo(RouteProfile.from(hike.route).coordinateAt(25.0))
    }

    @Test
    fun aVerifiedMarkerWaitsForTheMatchingLineAndThenMovesWithoutAnotherFix() = runTest {
        val hike = sampleDetailHike()
        val edited = hike.copy(route = hike.route.reversed())
        val repo = FakeHikeRepository(listOf(hike))
        val highlight = RouteHighlightState()
        val controller = FakeTrailWalkController()
        val detail = createViewModel(hike, controller, MapClaimCoordinator(), highlight, repo = repo)
        advanceUntilIdle()
        controller.setProgress(followMarkerAt(edited, 55.0))
        advanceUntilIdle()
        assertThat(highlight.highlight.value).isNull()
        assertThat(detail.scrubDistanceMeters.value).isEqualTo(0.0)

        repo.replaceRouteForTest(hike.id, edited.route)
        advanceUntilIdle()
        assertThat(detail.scrubDistanceMeters.value).isEqualTo(55.0)
        assertThat(highlight.highlight.value?.coordinate).isEqualTo(RouteProfile.from(edited.route).coordinateAt(55.0))
    }

    @Test
    fun photoPinsCanBeTappedAsSoonAsAnAlreadyLoadedHikeOpens() = runTest {
        val hike = sampleDetailHike()
        val photo = HikePhoto(
            id = "p1",
            hikeId = hike.id,
            capturedAtEpochMillis = 1_000L,
            coordinate = GeoCoordinate(47.7190, 12.8310)
        )
        val photosOverlay = TrailPhotosOverlayState()
        // Main.immediate can publish the first photo pins during ViewModel construction.
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            createViewModel(
                hike.copy(photos = listOf(photo)),
                FakeTrailWalkController(),
                MapClaimCoordinator(),
                RouteHighlightState(),
                photosOverlay
            )
        } finally {
            Dispatchers.setMain(mainDispatcherRule.testDispatcher)
        }

        val claim = checkNotNull(photosOverlay.claimFor(HikeDetailRoute(hike.id)))
        checkNotNull(claim.handler).onTapPhotoPin(claim.overlay.pins.single().id)
        assertThat(photosOverlay.claimFor(claim.routeKey)?.overlay?.selectedPinId).isEqualTo(photo.id)
    }

    @Test
    fun aSecondTapOnAPhotoPinClosesItsPreviewAndAnotherPinTakesItOver() = runTest {
        val hike = sampleDetailHike()
        val photos = listOf("p1" to 12.8310, "p2" to 12.8315).map { (id, longitude) ->
            HikePhoto(
                id = id,
                hikeId = hike.id,
                capturedAtEpochMillis = 1_000L,
                coordinate = GeoCoordinate(47.7190, longitude)
            )
        }
        val photosOverlay = TrailPhotosOverlayState()
        createViewModel(
            hike.copy(photos = photos),
            FakeTrailWalkController(),
            MapClaimCoordinator(),
            RouteHighlightState(),
            photosOverlay
        )
        advanceUntilIdle()
        val claim = checkNotNull(photosOverlay.claimFor(HikeDetailRoute(hike.id)))
        val handler = checkNotNull(claim.handler)
        fun openPin() = photosOverlay.claimFor(claim.routeKey)?.overlay?.selectedPinId

        handler.onTapPhotoPin("p1")
        handler.onTapPhotoPin("p2")
        assertThat(openPin()).isEqualTo("p2")

        handler.onTapPhotoPin("p2")
        assertThat(openPin()).isNull()
    }

    @Test
    fun photoPinAnnouncementsFollowAChangedClockSetting() = runTest {
        val capturedAt = ZonedDateTime.of(2026, 6, 15, 15, 5, 0, 0, ZoneId.systemDefault())
            .toInstant().toEpochMilli()
        val hike = sampleDetailHike().copy(
            photos = listOf(
                HikePhoto(
                    id = "p1",
                    hikeId = HikeId("h1"),
                    capturedAtEpochMillis = capturedAt,
                    coordinate = GeoCoordinate(47.7190, 12.8310)
                )
            )
        )
        val photosOverlay = TrailPhotosOverlayState()
        val viewModel = createViewModel(
            hike,
            FakeTrailWalkController(),
            MapClaimCoordinator(),
            RouteHighlightState(),
            photosOverlay
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            viewModel.onClockPreferenceChanged(false)
            advanceUntilIdle()
            val twelveHour = photosOverlay.pinFor(hike.id)
            assertThat(twelveHour.spokenLabel).contains("3:05")
            assertThat(twelveHour.spokenLabel).doesNotContain("15:05")
            assertThat(twelveHour.previewAccessibilityLabel).doesNotContain("15:05")

            val route = HikeDetailRoute(hike.id)
            requireNotNull(photosOverlay.claimFor(route)?.handler).onTapPhotoPin(twelveHour.id)
            viewModel.onClockPreferenceChanged(true)
            advanceUntilIdle()
            val twentyFourHour = requireNotNull(photosOverlay.claimFor(route)?.overlay?.selectedPin)
            assertThat(twentyFourHour.id).isEqualTo(twelveHour.id)
            assertThat(twentyFourHour.spokenLabel).contains("15:05")
            assertThat(twentyFourHour.previewAccessibilityLabel).contains("15:05")

            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun TrailPhotosOverlayState.pinFor(hikeId: HikeId): MapPhotoPinItem =
        checkNotNull(claimFor(HikeDetailRoute(hikeId))).overlay.pins.single()

    private fun followMarkerAt(hike: Hike, distanceMeters: Double) = TrailWalkProgressState(
        hikeId = hike.id,
        followMarkerHikeId = hike.id,
        followMarkerRouteRevision = TrailWalkRecord.routeRevision(hike.route),
        followMarkerDistanceMeters = distanceMeters
    )

    private fun createViewModel(
        hike: Hike,
        walkController: FakeTrailWalkController,
        coordinator: MapClaimCoordinator,
        highlightState: RouteHighlightState,
        photosOverlay: TrailPhotosOverlayState = TrailPhotosOverlayState(),
        repo: FakeHikeRepository = FakeHikeRepository(listOf(hike))
    ): HikeDetailViewModel = HikeDetailViewModel(
        savedState = SavedStateHandle(),
        rawHikeId = hike.id.value,
        photoPinWords = EnglishPhotoPinWords,
        hikeRepository = repo,
        userSettingsRepository = FakeUserSettingsRepository(),
        offlineCountryRepository = FakeOfflineCountryRepository(),
        trailWalkController = walkController,
        recordingController = FakeRecordingController(),
        mapClaimCoordinator = coordinator,
        routeHighlightState = highlightState,
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = photosOverlay,
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailPointSource = FakeTrailPointSource(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        routeElevationSource = FakeRouteElevationSource(isAvailable = false),
        hikeCommonsPhotoSearch = FakeHikeCommonsPhotoSearch(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig(enableSimulatedLocation = true)),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        applicationScope = TestScope(mainDispatcherRule.testDispatcher),
        hikeLinks = FakeHikeLinkRepository(),
        watchTrailSender = FakeWatchTrailSender(),
        appReviewPrompt = FakeAppReviewPrompt(),
        keptTileStore = FakeKeptTileStore()
    )

    private fun sampleDetailHike(): Hike = Hike(
        id = HikeId("h1"),
        title = "Thumsee Loop",
        distanceMeters = 1500.0,
        dateEpochMillis = 20_000L,
        route = listOf(
            RouteCoordinate(47.7180, 12.8300, elevationMeters = 530.0, timestampEpochMillis = 0L),
            RouteCoordinate(47.7200, 12.8320, elevationMeters = 560.0, timestampEpochMillis = 600_000L)
        )
    )
}
