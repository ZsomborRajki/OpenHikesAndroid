package app.openhikes.shell

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.location.LocationPermissionStatus
import app.openhikes.core.location.RecordingSessionState
import app.openhikes.core.location.TrailWalkProgressState
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapPhotoPinItem
import app.openhikes.core.map.MapRouteEditOverlay
import app.openhikes.core.map.MapTrailDraftOverlay
import app.openhikes.core.map.MapWalkTimeLeft
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteEditMapInteractionHandler
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailDraftMapInteractionHandler
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPhotosMapInteractionHandler
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.map.WalkOverlayState
import app.openhikes.core.model.DistanceUnit
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.HikePhoto
import app.openhikes.core.model.MapLaunchCamera
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.PhotoMapPin
import app.openhikes.core.model.RecordingPhase
import app.openhikes.core.model.RegionalUnits
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteShade
import app.openhikes.core.model.RouteTint
import app.openhikes.core.model.RouteTrimHandle
import app.openhikes.core.model.TemperatureUnit
import app.openhikes.core.model.TrailGraph
import app.openhikes.core.model.TrailGraphEdge
import app.openhikes.core.model.TrailGraphEdgeId
import app.openhikes.core.model.TrailGraphNode
import app.openhikes.core.model.TrailGraphProvider
import app.openhikes.core.model.TrailLegEnds
import app.openhikes.core.model.WalkTimeLeftMark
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
import app.openhikes.core.ui.navigation.CommunityTrailPreviewRoute
import app.openhikes.core.ui.navigation.HikeDetailRoute
import app.openhikes.core.ui.navigation.HikePlaceDetailRoute
import app.openhikes.core.ui.navigation.MapHomeRoute
import app.openhikes.core.ui.navigation.OpenHikesRoute
import app.openhikes.core.ui.navigation.RecordingRoute
import app.openhikes.core.ui.navigation.RouteEditRoute
import app.openhikes.core.ui.navigation.TrailMakerRoute
import app.openhikes.core.ui.navigation.WeatherDetailRoute
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MapShellViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun recordingRecoveryProceedsWithoutWaitingForOfflineMapStartupVerification() = runTest {
        val gate = CompletableDeferred<Unit>()
        val offlineRepo = FakeOfflineCountryRepository(OfflineCountriesState(isPrepared = false)).apply {
            startGate = gate
        }
        val recordingController = FakeRecordingController()
        val walkController = FakeTrailWalkController()

        MapShellViewModel(
            userSettingsRepository = FakeUserSettingsRepository(),
            hikeRepository = FakeHikeRepository(),
            offlineCountryRepository = offlineRepo,
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapClaimCoordinator = MapClaimCoordinator(),
            recordingController = recordingController,
            trailWalkController = walkController,
            routeHighlightState = RouteHighlightState(),
            walkOverlayState = WalkOverlayState(),
            routeEditOverlayState = RouteEditOverlayState(),
            trailDraftOverlayState = TrailDraftOverlayState(),
            mapCameraTracker = MapCameraTracker(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            communityOverlayState = app.openhikes.core.map.CommunityOverlayState(),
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

        advanceUntilIdle()
        assertThat(recordingController.recoverCount).isEqualTo(1)
        assertThat(walkController.restoreCalls).isEqualTo(1)
        assertThat(offlineRepo.state.value.isPrepared).isFalse()

        gate.complete(Unit)
        advanceUntilIdle()
        assertThat(offlineRepo.state.value.isPrepared).isTrue()
    }

    @Test
    fun routeEditOverlayAndHandlerHideWhenRecordingClaimsMapAndRestoreWhenPopped() = runTest {
        val hikeId = HikeId("h-edit")
        val a = GeoCoordinate(47.718, 12.831)
        val b = GeoCoordinate(47.720, 12.835)
        val claimCoordinator = MapClaimCoordinator()
        val editOverlayState = RouteEditOverlayState()
        val editOverlay = MapRouteEditOverlay(
            hikeId = hikeId,
            tintHex = RouteTint.DEFAULT_HEX,
            widthDp = 3f,
            keptWalkedSegments = listOf(listOf(a, b)),
            startHandle = a,
            endHandle = b
        )
        val handler = noOpRouteEditHandler()
        editOverlayState.show(editOverlay)
        editOverlayState.bindHandler(hikeId, handler)
        val shellVm = createShellViewModel(
            hikes = listOf(sampleHike(hikeId, a, b)),
            claimCoordinator = claimCoordinator,
            editOverlayState = editOverlayState
        )

        val chromeJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            shellVm.chromeUiState.collect {}
        }
        val editJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            shellVm.routeEditOverlay.collect {}
        }

        val editRoute = RouteEditRoute(hikeId)
        shellVm.syncBackStack(listOf(MapHomeRoute, editRoute))
        claimCoordinator.registerClaim(
            MapClaim(routeKey = editRoute, depth = 1, selectedHikeId = hikeId, hiddenRouteHikeId = hikeId)
        )
        advanceUntilIdle()
        assertThat(shellVm.chromeUiState.value.overlayState.routes.map { it.hikeId }).doesNotContain(hikeId)
        assertThat(shellVm.routeEditOverlay.value).isEqualTo(editOverlay)
        assertThat(shellVm.routeEditHandler()).isSameInstanceAs(handler)

        shellVm.syncBackStack(listOf(MapHomeRoute, editRoute, RecordingRoute))
        claimCoordinator.registerClaim(MapClaim(routeKey = RecordingRoute, depth = 2))
        advanceUntilIdle()
        assertThat(shellVm.chromeUiState.value.overlayState.routes).isEmpty()
        assertThat(shellVm.chromeUiState.value.overlayState.libraryLines.map { it.hikeId }).contains(hikeId)
        assertThat(shellVm.routeEditOverlay.value).isNull()
        assertThat(shellVm.routeEditHandler()).isNull()

        shellVm.syncBackStack(listOf(MapHomeRoute, editRoute))
        advanceUntilIdle()
        assertThat(shellVm.chromeUiState.value.overlayState.routes.map { it.hikeId }).doesNotContain(hikeId)
        assertThat(shellVm.routeEditOverlay.value).isEqualTo(editOverlay)
        assertThat(shellVm.routeEditHandler()).isSameInstanceAs(handler)

        chromeJob.cancel()
        editJob.cancel()
    }

    @Test
    fun trailDraftOverlayAndHandlerHideWhenRecordingClaimsMapAndRestoreWhenPopped() = runTest {
        val claimCoordinator = MapClaimCoordinator()
        val draftOverlayState = TrailDraftOverlayState()
        val draftOverlay = MapTrailDraftOverlay(snapsToPaths = true)
        val handler = noOpTrailDraftHandler()
        draftOverlayState.show(draftOverlay)
        draftOverlayState.bindHandler(handler)
        val shellVm = createShellViewModel(
            hikes = emptyList(),
            claimCoordinator = claimCoordinator,
            editOverlayState = RouteEditOverlayState(),
            draftOverlayState = draftOverlayState
        )

        val draftJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            shellVm.trailDraftOverlay.collect {}
        }

        shellVm.syncBackStack(listOf(MapHomeRoute, TrailMakerRoute))
        claimCoordinator.registerClaim(MapClaim(routeKey = TrailMakerRoute, depth = 1, selectedHikeId = null))
        advanceUntilIdle()
        assertThat(shellVm.trailDraftOverlay.value).isEqualTo(draftOverlay)
        assertThat(shellVm.trailDraftHandler()).isSameInstanceAs(handler)

        shellVm.syncBackStack(listOf(MapHomeRoute, TrailMakerRoute, RecordingRoute))
        claimCoordinator.registerClaim(MapClaim(routeKey = RecordingRoute, depth = 2))
        advanceUntilIdle()
        assertThat(shellVm.trailDraftOverlay.value).isNull()
        assertThat(shellVm.trailDraftHandler()).isNull()

        shellVm.syncBackStack(listOf(MapHomeRoute, TrailMakerRoute))
        advanceUntilIdle()
        assertThat(shellVm.trailDraftOverlay.value).isEqualTo(draftOverlay)
        assertThat(shellVm.trailDraftHandler()).isSameInstanceAs(handler)

        draftJob.cancel()
    }

    @Test
    fun libraryLinesExcludeSelectedAndHideDuringTrailMakerAndOpenOnMapTapUnlessRecording() = runTest {
        val firstId = HikeId("h-first")
        val secondId = HikeId("h-second")
        val firstA = GeoCoordinate(47.700, 12.800)
        val firstB = GeoCoordinate(47.705, 12.805)
        val secondA = GeoCoordinate(47.750, 12.850)
        val secondB = GeoCoordinate(47.755, 12.855)
        val claimCoordinator = MapClaimCoordinator()
        val recordingController = FakeRecordingController()
        val shellVm = createShellViewModel(
            hikes = listOf(sampleHike(firstId, firstA, firstB), sampleHike(secondId, secondA, secondB)),
            claimCoordinator = claimCoordinator,
            editOverlayState = RouteEditOverlayState(),
            recordingController = recordingController
        )

        val chromeJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            shellVm.chromeUiState.collect {}
        }
        advanceUntilIdle()

        // Home: both finished trails render as faint library lines, none as selected full routes.
        assertThat(shellVm.chromeUiState.value.overlayState.routes).isEmpty()
        assertThat(shellVm.chromeUiState.value.overlayState.libraryLines.map { it.hikeId })
            .containsExactly(firstId, secondId)

        // Tapping near first trail requests opening it.
        shellVm.onCameraChanged(MapCameraState(center = firstA, zoom = 14.0))
        val searchedBefore = shellVm.mapFocusGate.claim(underWay = null)
        shellVm.onMapTap(GeoCoordinate(47.7025, 12.8025))
        assertThat(shellVm.openHikeFromMapRequest.value?.second).isEqualTo(firstId)
        assertThat(shellVm.mapFocusGate.holds(searchedBefore, underWay = null)).isFalse()

        // Selecting first trail promotes it to routes and removes it from libraryLines.
        val detailRoute = HikeDetailRoute(firstId)
        shellVm.syncBackStack(listOf(MapHomeRoute, detailRoute))
        claimCoordinator.registerClaim(MapClaim(routeKey = detailRoute, depth = 1, selectedHikeId = firstId))
        advanceUntilIdle()
        assertThat(shellVm.chromeUiState.value.overlayState.routes.map { it.hikeId }).containsExactly(firstId)
        assertThat(shellVm.chromeUiState.value.overlayState.libraryLines.map { it.hikeId }).containsExactly(secondId)

        // Tapping selected trail does not fire another library-line open request.
        val countBeforeSelectedTap = shellVm.openHikeFromMapRequest.value?.first
        shellVm.onMapTap(GeoCoordinate(47.7025, 12.8025))
        assertThat(shellVm.openHikeFromMapRequest.value?.first).isEqualTo(countBeforeSelectedTap)

        // Tapping the unselected second trail opens it.
        shellVm.onMapTap(GeoCoordinate(47.7525, 12.8525))
        assertThat(shellVm.openHikeFromMapRequest.value?.second).isEqualTo(secondId)

        // Recording suppresses tapping library lines.
        val countBeforeRecordingTap = shellVm.openHikeFromMapRequest.value?.first
        recordingController.setSessionState(RecordingSessionState(sessionId = "rec", phase = RecordingPhase.RECORDING))
        shellVm.onMapTap(GeoCoordinate(47.7525, 12.8525))
        assertThat(shellVm.openHikeFromMapRequest.value?.first).isEqualTo(countBeforeRecordingTap)

        // Trail Maker hides all library lines and routes.
        shellVm.syncBackStack(listOf(MapHomeRoute, TrailMakerRoute))
        claimCoordinator.registerClaim(MapClaim(routeKey = TrailMakerRoute, depth = 1, selectedHikeId = null))
        advanceUntilIdle()
        assertThat(shellVm.chromeUiState.value.overlayState.routes).isEmpty()
        assertThat(shellVm.chromeUiState.value.overlayState.libraryLines).isEmpty()

        // Consuming a map open request clears only the matching token.
        val token = shellVm.openHikeFromMapRequest.value!!.first
        shellVm.onConsumeOpenHikeFromMapRequest(token - 1)
        assertThat(shellVm.openHikeFromMapRequest.value?.first).isEqualTo(token)
        shellVm.onConsumeOpenHikeFromMapRequest(token)
        assertThat(shellVm.openHikeFromMapRequest.value).isNull()

        chromeJob.cancel()
    }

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
        val trail = sampleHike(TRAIL_HIKE, GeoCoordinate(47.750, 12.850), GeoCoordinate(47.755, 12.855))
        val shellVm = createShellViewModel(
            hikes = listOf(trail),
            claimCoordinator = claimCoordinator,
            editOverlayState = RouteEditOverlayState(),
            trailPhotosOverlayState = photosOverlayState
        )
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

    @Test
    fun selectedRouteGuardUsesFullResolutionGeometryOnThinnedBendVertices() = runTest {
        val selectedId = HikeId("h-selected-dense")
        val crossingId = HikeId("h-crossing-faint")
        // Build 320-point route with 260 sharp oscillations followed by a smaller bend that thinning drops.
        val selectedRoute = buildList {
            for (step in 0 until 280) {
                val lat = 47.600 + step * 0.0001
                val lon = 12.900 + if (step % 2 == 0) 0.0004 else -0.0004
                add(RouteCoordinate(lat, lon))
            }
            add(RouteCoordinate(47.6285, 12.9000))
            add(RouteCoordinate(47.6290, 12.90025)) // Dropped bend (~18 m east of chord, > zoom-20 tolerance)
            add(RouteCoordinate(47.6295, 12.9000))
        }
        val droppedBend = GeoCoordinate(47.6290, 12.90025)
        val crossingHike = sampleHike(
            crossingId,
            GeoCoordinate(47.6290, 12.8998),
            GeoCoordinate(47.6290, 12.9008)
        )
        val claimCoordinator = MapClaimCoordinator()
        val shellVm = createShellViewModel(
            hikes = listOf(
                Hike(
                    id = selectedId,
                    title = "Dense Trail",
                    distanceMeters = 5_000.0,
                    dateEpochMillis = 20_000L,
                    route = selectedRoute
                ),
                crossingHike
            ),
            claimCoordinator = claimCoordinator,
            editOverlayState = RouteEditOverlayState()
        )
        val chromeJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            shellVm.chromeUiState.collect {}
        }

        val detailRoute = HikeDetailRoute(selectedId)
        shellVm.syncBackStack(listOf(MapHomeRoute, detailRoute))
        claimCoordinator.registerClaim(MapClaim(routeKey = detailRoute, depth = 1, selectedHikeId = selectedId))
        advanceUntilIdle()

        shellVm.onCameraChanged(MapCameraState(center = droppedBend, zoom = 20.0))
        shellVm.onMapTap(droppedBend)
        assertThat(shellVm.openHikeFromMapRequest.value).isNull()

        chromeJob.cancel()
    }

    @Test
    fun shadesSelectedRouteByElevationOrDifficultySkipsUngradedAndClearsWhenOff() = runTest {
        val (gradedHike, ungradedHike, graphProvider) = steepRidgeShadingFixture()
        val settingsRepo = FakeUserSettingsRepository()
        val claimCoordinator = MapClaimCoordinator()
        val shellVm = createShellViewModel(
            hikes = listOf(gradedHike, ungradedHike),
            claimCoordinator = claimCoordinator,
            editOverlayState = RouteEditOverlayState(),
            userSettingsRepository = settingsRepo,
            trailGraphProvider = graphProvider
        )
        val chromeJob = launch(UnconfinedTestDispatcher(testScheduler)) { shellVm.chromeUiState.collect {} }

        claimCoordinator.registerClaim(
            MapClaim(routeKey = HikeDetailRoute(gradedHike.id), depth = 1, selectedHikeId = gradedHike.id)
        )
        advanceUntilIdle()
        val elevationShades = shellVm.chromeUiState.value.overlayState.routes.single().shadedStretches.map { it.shade }
        assertThat(elevationShades).containsExactly(RouteShade.HARD)
        assertThat(graphProvider.assembledGraphCalls).isEqualTo(0)

        settingsRepo.setRouteColoring(RouteColoring.DIFFICULTY)
        advanceUntilIdle()
        val difficultyShades = shellVm.chromeUiState.value.overlayState.routes.single().shadedStretches.map { it.shade }
        assertThat(difficultyShades).containsExactly(RouteShade.HARD)
        assertThat(graphProvider.assembledGraphCalls).isEqualTo(1)

        claimCoordinator.registerClaim(
            MapClaim(routeKey = HikeDetailRoute(ungradedHike.id), depth = 2, selectedHikeId = ungradedHike.id)
        )
        advanceUntilIdle()
        assertThat(shellVm.chromeUiState.value.overlayState.routes.single().shadedStretches).isEmpty()
        assertThat(graphProvider.assembledGraphCalls).isEqualTo(1)

        claimCoordinator.releaseClaim(HikeDetailRoute(ungradedHike.id))
        settingsRepo.setRouteColoring(RouteColoring.OFF)
        advanceUntilIdle()
        assertThat(shellVm.chromeUiState.value.overlayState.routes.single().shadedStretches).isEmpty()

        chromeJob.cancel()
    }

    private fun steepRidgeShadingFixture(): Triple<Hike, Hike, FakeTrailGraphProvider> {
        val route = List(25) { index ->
            RouteCoordinate(
                latitude = 47.70 + (index * 25.0) / 111_320.0,
                longitude = 12.83,
                elevationMeters = 500.0 + index * 25.0 * 0.25
            )
        }
        val gradedHike = Hike(
            id = HikeId("h-shade"),
            title = "Steep Ridge",
            distanceMeters = 600.0,
            dateEpochMillis = 10_000L,
            route = route
        )
        val ungradedHike = gradedHike.copy(
            id = HikeId("h-ungraded"),
            title = "Ungraded Path",
            difficultyMetersByGrade = mapOf("unmapped" to 600.0)
        )
        val graph = TrailGraph(
            nodes = listOf(
                TrailGraphNode(1L, route.first().latitude, route.first().longitude),
                TrailGraphNode(2L, route.last().latitude, route.last().longitude)
            ),
            edges = listOf(
                TrailGraphEdge(
                    id = TrailGraphEdgeId(50L, 0),
                    fromNodeId = 1L,
                    toNodeId = 2L,
                    lengthMeters = 600.0,
                    highway = "path",
                    sacScale = "alpine_hiking"
                )
            )
        )
        return Triple(gradedHike, ungradedHike, FakeTrailGraphProvider(graph = graph, cachedGraph = graph))
    }

    @Test
    fun walkTimeLeftStandsOnlyOnTheDrawnWalkedHikeAndGivesWayToARecordingOrARouteEdit() = runTest {
        val walkedId = HikeId("h-walked")
        val otherId = HikeId("h-other")
        val claimCoordinator = MapClaimCoordinator()
        val recordingController = FakeRecordingController()
        val walkController = FakeTrailWalkController()
        val shellVm = createShellViewModel(
            hikes = listOf(
                sampleHike(walkedId, GeoCoordinate(47.700, 12.800), GeoCoordinate(47.705, 12.805)),
                sampleHike(otherId, GeoCoordinate(47.750, 12.850), GeoCoordinate(47.755, 12.855))
            ),
            claimCoordinator = claimCoordinator,
            editOverlayState = RouteEditOverlayState(),
            recordingController = recordingController,
            trailWalkController = walkController
        )
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { shellVm.mapWalkTimeLeft.collect {} }
        val midway = GeoCoordinate(47.7025, 12.8025)
        walkController.setProgress(
            TrailWalkProgressState(hikeId = walkedId, timeLeftMark = WalkTimeLeftMark(walkedId, midway, 85.4 * 60))
        )
        val shown = MapWalkTimeLeft(hikeId = walkedId, coordinate = midway, minutesLeft = 86)

        // Home draws no selected route, so the figure has no line to stand on.
        advanceUntilIdle()
        assertThat(shellVm.mapWalkTimeLeft.value).isNull()

        // Another hike's screen draws that hike's line, not the walked one.
        showHikeDetail(shellVm, claimCoordinator, otherId)
        assertThat(shellVm.mapWalkTimeLeft.value).isNull()

        showHikeDetail(shellVm, claimCoordinator, walkedId)
        assertThat(shellVm.mapWalkTimeLeft.value).isEqualTo(shown)

        // A recording outranks the walk, and the figure returns once it is gone.
        recordingController.setSessionState(RecordingSessionState(sessionId = "rec", phase = RecordingPhase.RECORDING))
        advanceUntilIdle()
        assertThat(shellVm.mapWalkTimeLeft.value).isNull()
        recordingController.setSessionState(RecordingSessionState())
        advanceUntilIdle()
        assertThat(shellVm.mapWalkTimeLeft.value).isEqualTo(shown)

        // A route edit hides the walked line, and the figure with it.
        val editRoute = RouteEditRoute(walkedId)
        shellVm.syncBackStack(listOf(MapHomeRoute, HikeDetailRoute(walkedId), editRoute))
        claimCoordinator.registerClaim(
            MapClaim(routeKey = editRoute, depth = 2, selectedHikeId = walkedId, hiddenRouteHikeId = walkedId)
        )
        advanceUntilIdle()
        assertThat(shellVm.mapWalkTimeLeft.value).isNull()
    }

    private fun TestScope.showHikeDetail(
        shellVm: MapShellViewModel,
        claimCoordinator: MapClaimCoordinator,
        hikeId: HikeId
    ) {
        val detailRoute = HikeDetailRoute(hikeId)
        shellVm.syncBackStack(listOf(MapHomeRoute, detailRoute))
        claimCoordinator.registerClaim(MapClaim(routeKey = detailRoute, depth = 1, selectedHikeId = hikeId))
        advanceUntilIdle()
    }

    private fun sampleHike(hikeId: HikeId, a: GeoCoordinate, b: GeoCoordinate): Hike = Hike(
        id = hikeId,
        title = "Edited Trail",
        distanceMeters = 500.0,
        dateEpochMillis = 10_000L,
        route = listOf(RouteCoordinate(a.latitude, a.longitude), RouteCoordinate(b.latitude, b.longitude))
    )

    private fun createShellViewModel(
        hikes: List<Hike>,
        claimCoordinator: MapClaimCoordinator,
        editOverlayState: RouteEditOverlayState,
        draftOverlayState: TrailDraftOverlayState = TrailDraftOverlayState(),
        recordingController: FakeRecordingController = FakeRecordingController(),
        trailWalkController: FakeTrailWalkController = FakeTrailWalkController(),
        userSettingsRepository: FakeUserSettingsRepository = FakeUserSettingsRepository(),
        hikeRepository: FakeHikeRepository = FakeHikeRepository(hikes),
        trailGraphProvider: TrailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        weatherRepository: FakeWeatherRepository = FakeWeatherRepository(),
        locationFeed: FakeLocationFeed = FakeLocationFeed(),
        firstRunTipsRepository: FakeFirstRunTipsRepository = FakeFirstRunTipsRepository(),
        trailPhotosOverlayState: TrailPhotosOverlayState = TrailPhotosOverlayState()
    ): MapShellViewModel = MapShellViewModel(
        userSettingsRepository = userSettingsRepository,
        hikeRepository = hikeRepository,
        offlineCountryRepository = FakeOfflineCountryRepository(),
        firstRunTipsRepository = firstRunTipsRepository,
        mapClaimCoordinator = claimCoordinator,
        recordingController = recordingController,
        trailWalkController = trailWalkController,
        routeHighlightState = RouteHighlightState(),
        walkOverlayState = WalkOverlayState(),
        routeEditOverlayState = editOverlayState,
        trailDraftOverlayState = draftOverlayState,
        mapCameraTracker = MapCameraTracker(),
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = trailPhotosOverlayState,
        communityOverlayState = app.openhikes.core.map.CommunityOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailGraphProvider = trailGraphProvider,
        weatherRepository = weatherRepository,
        locationFeed = locationFeed,
        hikerPositionFeed = FakeHikerPositionFeed(),
        clock = TestClock(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        appReviewPrompt = FakeAppReviewPrompt()
    )

    @Test
    fun chromeUiStatePropagatesTerrainAttributionAndDistanceUnit() = runTest {
        val settingsRepo = FakeUserSettingsRepository(
            initialSettings = app.openhikes.core.model.UserSettings(
                mapStyleId = app.openhikes.core.model.MapStyleId.OPENHIKES_TERRAIN_DARK,
                units = RegionalUnits(DistanceUnit.IMPERIAL, TemperatureUnit.CELSIUS),
                showsHikingRoutes = false
            )
        )
        val shellVm = createShellViewModel(
            hikes = emptyList(),
            claimCoordinator = MapClaimCoordinator(),
            editOverlayState = RouteEditOverlayState(),
            userSettingsRepository = settingsRepo
        )
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            shellVm.chromeUiState.collect {}
        }
        advanceUntilIdle()
        val overlay = shellVm.chromeUiState.value.overlayState
        assertThat(overlay.mapStyleId).isEqualTo(app.openhikes.core.model.MapStyleId.OPENHIKES_TERRAIN_DARK)
        assertThat(overlay.distanceUnit).isEqualTo(DistanceUnit.IMPERIAL)
        assertThat(shellVm.chromeUiState.value.temperatureUnit).isEqualTo(TemperatureUnit.CELSIUS)
        assertThat(overlay.attribution.compactText).isEqualTo("© OpenStreetMap, ESA WorldCover, Copernicus")

        settingsRepo.changeRegionalUnits(RegionalUnits(DistanceUnit.IMPERIAL, TemperatureUnit.FAHRENHEIT))
        advanceUntilIdle()
        assertThat(shellVm.chromeUiState.value.temperatureUnit).isEqualTo(TemperatureUnit.FAHRENHEIT)
        assertThat(shellVm.chromeUiState.value.overlayState.distanceUnit).isEqualTo(DistanceUnit.IMPERIAL)

        settingsRepo.changeRegionalUnits(RegionalUnits())
        advanceUntilIdle()
        assertThat(shellVm.chromeUiState.value.overlayState.distanceUnit).isEqualTo(DistanceUnit.METRIC)
        job.cancel()
    }

    @Test
    fun aForecastRestoredOverAHikeIsStillThatHikesBeforeItsScreenIsMadeAgain() = runTest {
        val hike = Hike(
            id = HikeId("restored"),
            title = "Thumsee Loop",
            route = listOf(RouteCoordinate(47.71, 12.81), RouteCoordinate(47.72, 12.83)),
            distanceMeters = 1_800.0,
            dateEpochMillis = 0L
        )
        val weatherRepo = FakeWeatherRepository()
        val shellVm = createShellViewModel(
            hikes = listOf(hike),
            claimCoordinator = MapClaimCoordinator(),
            editOverlayState = RouteEditOverlayState(),
            weatherRepository = weatherRepo
        )

        shellVm.syncBackStack(listOf(MapHomeRoute, HikeDetailRoute(hike.id), WeatherDetailRoute))
        advanceUntilIdle()

        assertThat(weatherRepo.focusedTrails.map { it.first }).containsExactly(hike.id)
    }

    @Test
    fun acquiresInitialBrowsingWeatherFixWhenLocationCacheIsEmpty() = runTest {
        val fetchedFix = GeoCoordinate(47.674, 13.019)
        val weatherRepo = FakeWeatherRepository()
        val locationFeed = FakeLocationFeed().apply {
            lastKnownCoordinateOverride = null
            currentCoordinateProvider = { fetchedFix }
        }

        createShellViewModel(
            hikes = emptyList(),
            claimCoordinator = MapClaimCoordinator(),
            editOverlayState = RouteEditOverlayState(),
            weatherRepository = weatherRepo,
            locationFeed = locationFeed
        )
        advanceUntilIdle()

        assertThat(locationFeed.currentCoordinateRequestCount).isEqualTo(1)
        assertThat(weatherRepo.defaultHikerCoordinates).containsExactly(fetchedFix)
    }

    @Test
    fun theLaunchFixAlsoGlidesTheMapToTheHikerWithoutASecondLookup() = runTest {
        val fetchedFix = GeoCoordinate(47.674, 13.019)
        val claimCoordinator = MapClaimCoordinator()
        val locationFeed = FakeLocationFeed().apply {
            lastKnownCoordinateOverride = null
            currentCoordinateProvider = { fetchedFix }
        }

        val shellVm = createShellViewModel(
            hikes = emptyList(),
            claimCoordinator = claimCoordinator,
            editOverlayState = RouteEditOverlayState(),
            weatherRepository = FakeWeatherRepository(),
            locationFeed = locationFeed
        )
        advanceUntilIdle()

        assertThat(shellVm.initialCameraState.value).isEqualTo(MapCameraState())
        val glide = claimCoordinator.pendingCameraCommand.value as MapCameraCommand.MoveTo
        assertThat(glide.center).isEqualTo(fetchedFix)
        assertThat(locationFeed.currentCoordinateRequestCount).isEqualTo(1)
    }

    @Test
    fun droppingAPinBeforeTheLaunchFixArrivesSpendsTheGlideToTheHiker() = runTest {
        val fetchedFix = GeoCoordinate(47.674, 13.019)
        val droppedSpot = GeoCoordinate(47.80, 12.70)
        val claimCoordinator = MapClaimCoordinator()
        val locationFeed = FakeLocationFeed().apply {
            setPermission(LocationPermissionStatus.DENIED)
            lastKnownCoordinateOverride = null
            currentCoordinateProvider = { fetchedFix }
        }

        val shellVm = createShellViewModel(
            hikes = emptyList(),
            claimCoordinator = claimCoordinator,
            editOverlayState = RouteEditOverlayState(),
            weatherRepository = FakeWeatherRepository(),
            locationFeed = locationFeed
        )
        advanceUntilIdle()

        shellVm.onPinDropped(droppedSpot, "Dropped pin")
        locationFeed.setPermission(LocationPermissionStatus.GRANTED_FINE)
        advanceUntilIdle()

        assertThat(claimCoordinator.pendingCameraCommand.value).isNull()
    }

    @Test
    fun aStaleCachedPositionNeitherOpensTheMapThereNorStopsAFreshLookup() = runTest {
        val stale = GeoCoordinate(46.5, 11.3)
        val fresh = GeoCoordinate(47.674, 13.019)
        val claimCoordinator = MapClaimCoordinator()
        val weatherRepo = FakeWeatherRepository()
        val locationFeed = FakeLocationFeed().apply {
            lastKnownCoordinateOverride = stale
            lastKnownIsFresh = false
            currentCoordinateProvider = { fresh }
        }

        val shellVm = createShellViewModel(
            hikes = emptyList(),
            claimCoordinator = claimCoordinator,
            editOverlayState = RouteEditOverlayState(),
            weatherRepository = weatherRepo,
            locationFeed = locationFeed
        )
        advanceUntilIdle()

        assertThat(shellVm.initialCameraState.value?.center).isNotEqualTo(stale)
        val glide = claimCoordinator.pendingCameraCommand.value as MapCameraCommand.MoveTo
        assertThat(glide.center).isEqualTo(fresh)
        assertThat(locationFeed.currentCoordinateRequestCount).isEqualTo(1)
        // The badge may start from the old position, and moves once the fresh fix arrives.
        assertThat(weatherRepo.defaultHikerCoordinates).containsExactly(stale)
        assertThat(weatherRepo.movedHikerCoordinates).contains(fresh)
    }

    @Test
    fun aCachedPositionOpensTheMapOnTheHiker() = runTest {
        val cached = GeoCoordinate(47.674, 13.019)
        val claimCoordinator = MapClaimCoordinator()
        val locationFeed = FakeLocationFeed().apply { lastKnownCoordinateOverride = cached }

        val shellVm = createShellViewModel(
            hikes = emptyList(),
            claimCoordinator = claimCoordinator,
            editOverlayState = RouteEditOverlayState(),
            weatherRepository = FakeWeatherRepository(),
            locationFeed = locationFeed
        )
        advanceUntilIdle()

        assertThat(shellVm.initialCameraState.value)
            .isEqualTo(MapCameraState(center = cached, zoom = MapLaunchCamera.HIKER_ZOOM))
        assertThat(shellVm.latestCameraState.value.center).isEqualTo(cached)
        assertThat(claimCoordinator.pendingCameraCommand.value).isNull()
        assertThat(locationFeed.currentCoordinateRequestCount).isEqualTo(0)
    }

    @Test
    fun acquiresInitialBrowsingWeatherFixAfterLocationPermissionIsGranted() = runTest {
        val fetchedFix = GeoCoordinate(47.674, 13.019)
        val weatherRepo = FakeWeatherRepository()
        val locationFeed = FakeLocationFeed().apply {
            setPermission(LocationPermissionStatus.DENIED)
            lastKnownCoordinateOverride = null
            currentCoordinateProvider = { fetchedFix }
        }

        createShellViewModel(
            hikes = emptyList(),
            claimCoordinator = MapClaimCoordinator(),
            editOverlayState = RouteEditOverlayState(),
            weatherRepository = weatherRepo,
            locationFeed = locationFeed
        )
        advanceUntilIdle()
        assertThat(locationFeed.currentCoordinateRequestCount).isEqualTo(0)
        assertThat(weatherRepo.defaultHikerCoordinates).isEmpty()

        locationFeed.setPermission(LocationPermissionStatus.GRANTED_COARSE)
        advanceUntilIdle()
        assertThat(locationFeed.currentCoordinateRequestCount).isEqualTo(1)
        assertThat(weatherRepo.defaultHikerCoordinates).containsExactly(fetchedFix)
    }

    private fun noOpTrailDraftHandler(): TrailDraftMapInteractionHandler = object : TrailDraftMapInteractionHandler {
        override fun onDropPin(coordinate: GeoCoordinate, legEnds: TrailLegEnds?) = Unit
        override fun onTapStopPin(waypointId: String) = Unit
        override fun onTapDroppedPin() = Unit
        override fun onChooseAlternative(legIndex: Int, alternativeIndex: Int) = Unit
        override fun onBeginPinDrag(index: Int): Boolean = false
        override fun onMovePinDrag(coordinate: GeoCoordinate) = Unit
        override fun onEndPinDrag() = Unit
        override fun onCancelPinDrag() = Unit
    }

    private fun noOpRouteEditHandler(): RouteEditMapInteractionHandler = object : RouteEditMapInteractionHandler {
        override fun onDragHandle(handle: RouteTrimHandle, towards: GeoCoordinate) = Unit
        override fun onAdjustHandle(handle: RouteTrimHandle, direction: Int) = Unit
        override fun onBeginPull(coordinate: GeoCoordinate, reachMeters: Double): Boolean = false
        override fun onMovePull(coordinate: GeoCoordinate) = Unit
        override fun onEndPull(coordinate: GeoCoordinate, movedEnough: Boolean) = Unit
        override fun onCancelPull() = Unit
    }

    private companion object {
        val TRAIL_HIKE = HikeId("h-trail")
        val PHOTOS_HIKE = HikeId("h-photos")
        val ON_TRAIL = GeoCoordinate(47.7525, 12.8525)
        val OFF_TRAIL = GeoCoordinate(47.7600, 12.8000)
    }
}
