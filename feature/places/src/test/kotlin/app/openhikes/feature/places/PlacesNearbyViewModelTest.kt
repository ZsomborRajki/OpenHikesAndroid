package app.openhikes.feature.places

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.cash.turbine.test
import app.openhikes.core.data.WikidataPlaceLookup
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.MapVisibleRegion
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.map.projectCameraVisibleRegion
import app.openhikes.core.model.GeoBoundingBox
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.FakeWikidataPlaceSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.navigation.PlacesNearbyRoute
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlacesNearbyViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun searchesAroundInitialPositionAndAddsSelectedCandidate() = runTest {
        val hikeId = HikeId("rec-1")
        val here = GeoCoordinate(47.7188, 12.8311)
        val cameraTracker = MapCameraTracker().apply { update(MapCameraState(center = here, zoom = 15.0)) }
        val viewModel = PlacesNearbyViewModel(
            rawHikeId = hikeId.value,
            initialLatitude = here.latitude,
            initialLongitude = here.longitude,
            hikeRepository = FakeHikeRepository(
                listOf(Hike(id = hikeId, title = "Morning Walk", distanceMeters = 0.0, dateEpochMillis = 10_000L))
            ),
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailPointSource = FakeTrailPointSource(),
            wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = cameraTracker,
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            photoCaptureController = PhotoCaptureController()
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            assertThat(loaded.entries).isNotEmpty()
            val carPark = loaded.entries.first { it.entry.row.place.name == "Thumsee Car Park" }
            assertThat(carPark.entry.isAdded).isFalse()

            viewModel.onSelectPlace(carPark.id)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard?.isOnHike).isFalse()

            viewModel.onAddPlace(carPark.id)
            advanceUntilIdle()
            val afterAdd = expectMostRecentItem()
            assertThat(afterAdd.selectedCard?.isOnHike).isTrue()
            val savedEntry = afterAdd.entries.first { it.entry.row.place.name == "Thumsee Car Park" }
            assertThat(savedEntry.entry.isAdded).isTrue()
            assertThat(afterAdd.selectedCard?.row?.id).isEqualTo(savedEntry.id)
            assertThat(savedEntry.id).isNotEqualTo(carPark.id)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun refreshesSearchThisAreaPillAndZoomHintWhenZoomChanges() = runTest {
        val hikeId = HikeId("rec-2")
        val here = GeoCoordinate(47.7188, 12.8311)
        val cameraTracker = MapCameraTracker().apply { update(MapCameraState(center = here, zoom = 10.0)) }
        val overlayState = TrailPlacesOverlayState()
        val viewModel = PlacesNearbyViewModel(
            rawHikeId = hikeId.value,
            initialLatitude = here.latitude,
            initialLongitude = here.longitude,
            hikeRepository = FakeHikeRepository(
                listOf(Hike(id = hikeId, title = "Morning Walk", distanceMeters = 0.0, dateEpochMillis = 10_000L))
            ),
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailPointSource = FakeTrailPointSource(),
            wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = cameraTracker,
            trailPlacesOverlayState = overlayState,
            photoCaptureController = PhotoCaptureController()
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val zoomedOut = expectMostRecentItem()
            assertThat(zoomedOut.isZoomedOutTooFar).isTrue()
            assertThat(overlayState.claims.value.values.single().searchAreaPill?.isEnabled).isFalse()

            cameraTracker.update(MapCameraState(center = here, zoom = 16.0))
            advanceUntilIdle()
            val zoomedIn = expectMostRecentItem()
            assertThat(zoomedIn.isZoomedOutTooFar).isFalse()
            assertThat(overlayState.claims.value.values.single().searchAreaPill?.isEnabled).isTrue()

            cameraTracker.update(MapCameraState(center = here, zoom = 8.0))
            advanceUntilIdle()
            val zoomedBackOut = expectMostRecentItem()
            assertThat(zoomedBackOut.isZoomedOutTooFar).isTrue()
            assertThat(overlayState.claims.value.values.single().searchAreaPill?.isEnabled).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aRefusedSearchStandsInWithTheShownKindsAndTheListAndMapAgreeAsFiltersWiden() = runTest {
        val hikeId = HikeId("rec-3")
        val here = GeoCoordinate(47.62, 12.97)
        val cameraTracker = MapCameraTracker().apply { update(MapCameraState(center = here, zoom = 14.0)) }
        val overlayState = TrailPlacesOverlayState()
        val settings = FakeUserSettingsRepository()
        TrailPointQuery.searchableSymbols.filter { it != TrailPlaceSymbol.SUMMIT }.forEach { symbol ->
            settings.setPlaceSymbolVisible(symbol, visible = false)
        }
        val pointSource = FakeTrailPointSource(
            placesList = emptyList(),
            cachedList = FakeTrailPointSource.crowdedValley(center = here, summitNorthMeters = 800.0),
            nextOutage = PlaceSearchOutage.OFFLINE
        )
        val viewModel = PlacesNearbyViewModel(
            rawHikeId = hikeId.value,
            initialLatitude = here.latitude,
            initialLongitude = here.longitude,
            hikeRepository = FakeHikeRepository(
                listOf(Hike(id = hikeId, title = "Morning Walk", distanceMeters = 0.0, dateEpochMillis = 10_000L))
            ),
            userSettingsRepository = settings,
            recordingController = FakeRecordingController(),
            trailPointSource = pointSource,
            wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = cameraTracker,
            trailPlacesOverlayState = overlayState,
            photoCaptureController = PhotoCaptureController()
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            viewModel.onSearchVisibleArea()
            advanceUntilIdle()
            val summitsOnly = expectMostRecentItem()
            assertThat(pointSource.lastCachedSymbols).containsExactly(TrailPlaceSymbol.SUMMIT)
            assertThat(summitsOnly.entries.map { it.entry.row.place.name })
                .containsExactly(FakeTrailPointSource.CROWDED_VALLEY_SUMMIT_NAME)
            assertThat(summitsOnly.outage).isEqualTo(PlaceSearchOutage.OFFLINE)
            assertThat(candidatePinIds(overlayState)).containsExactlyElementsIn(summitsOnly.entries.map { it.id })

            // Switching car parks on asks again for both kinds; the summit found before stays.
            val readsBefore = pointSource.cachedReadCount
            settings.setPlaceSymbolVisible(TrailPlaceSymbol.PARKING, visible = true)
            advanceUntilIdle()
            val widened = expectMostRecentItem()
            assertThat(pointSource.cachedReadCount).isEqualTo(readsBefore + 1)
            assertThat(pointSource.lastCachedSymbols)
                .containsExactly(TrailPlaceSymbol.SUMMIT, TrailPlaceSymbol.PARKING)
            assertThat(widened.entries.map { it.entry.row.place.name })
                .contains(FakeTrailPointSource.CROWDED_VALLEY_SUMMIT_NAME)
            assertThat(widened.entries.size).isGreaterThan(TrailPointQuery.MAXIMUM_STORED_RESULTS)
            assertThat(widened.outage).isEqualTo(PlaceSearchOutage.OFFLINE)
            assertThat(candidatePinIds(overlayState)).containsExactlyElementsIn(widened.entries.map { it.id })
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun candidatePinIds(overlayState: TrailPlacesOverlayState): List<String> =
        overlayState.claims.value.values.single().overlay.candidates.map { it.id }

    @Test
    fun longPressWhileSettingsAreStillReadingIsKeptAndPinsFollowOnceRead() = runTest {
        val hikeId = HikeId("rec-3")
        val here = GeoCoordinate(47.7188, 12.8311)
        val heldSettings = MutableSharedFlow<UserSettings>(replay = 1)
        val overlayState = TrailPlacesOverlayState()
        val savedOwn = TrailPoint(id = "own-1", hikeId = hikeId, coordinate = here, name = "Boathouse")
        val viewModel = PlacesNearbyViewModel(
            rawHikeId = hikeId.value,
            initialLatitude = here.latitude,
            initialLongitude = here.longitude,
            hikeRepository = FakeHikeRepository(
                listOf(
                    Hike(
                        id = hikeId,
                        title = "Morning Walk",
                        distanceMeters = 0.0,
                        dateEpochMillis = 10_000L,
                        places = listOf(savedOwn)
                    )
                )
            ),
            userSettingsRepository = FakeUserSettingsRepository(settingsFlowOverride = heldSettings),
            recordingController = FakeRecordingController(),
            trailPointSource = FakeTrailPointSource(),
            wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = MapCameraTracker().apply { update(MapCameraState(center = here, zoom = 15.0)) },
            trailPlacesOverlayState = overlayState,
            photoCaptureController = PhotoCaptureController()
        )
        val routeKey = PlacesNearbyRoute(hikeId, here.latitude, here.longitude)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            // The settings have not been read yet, but the map already takes a long press here.
            val early = checkNotNull(overlayState.claimFor(routeKey))
            assertThat(early.overlay.allowLongPressDrop).isTrue()
            assertThat(early.overlay.pins).isEmpty()
            val dropped = GeoCoordinate(47.7200, 12.8330)
            checkNotNull(early.handler).onLongPressMap(dropped)

            heldSettings.emit(UserSettings())
            advanceUntilIdle()

            assertThat(expectMostRecentItem().pendingLongPressCoordinate).isEqualTo(dropped)
            val loaded = checkNotNull(overlayState.claimFor(routeKey))
            assertThat(loaded.overlay.pins.map { it.id }).containsExactly("own-1")
            assertThat(loaded.handler).isSameInstanceAs(early.handler)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun failedPlaceFilterSaveKeepsLastSavedFilterSkipsWidenedSearchAndRecoversOnRetry() = runTest {
        val hikeId = HikeId("rec-fail")
        val here = GeoCoordinate(47.7188, 12.8311)
        val settingsRepo = FakeUserSettingsRepository(
            initialSettings = UserSettings(hiddenPlaceSymbols = setOf(TrailPlaceSymbol.SUMMIT))
        )
        val pointSource = FakeTrailPointSource()
        val recordingController = FakeRecordingController()
        recordingController.start()
        val overlayState = TrailPlacesOverlayState()
        val viewModel = activeWalkViewModel(hikeId, here, settingsRepo, recordingController, pointSource, overlayState)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            // Search the visible area with the saved filter (SUMMIT hidden) so turning SUMMIT on widens it.
            viewModel.onSearchVisibleArea()
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            val searchesBefore = pointSource.searchCount
            val entriesBefore = loaded.entries.map { it.id }
            val pinsBefore = overlayState.claims.value.values.single().overlay.candidates.map { it.id }
            assertThat(loaded.shownSymbols).doesNotContain(TrailPlaceSymbol.SUMMIT)

            // Failing toggle to turn SUMMIT on: must not crash, must revert chip, must not widen search.
            settingsRepo.nextWriteFailure = IOException("storage full")
            viewModel.onToggleSymbol(TrailPlaceSymbol.SUMMIT, visible = true)
            advanceUntilIdle()

            val failed = expectMostRecentItem()
            assertThat(failed.failedFilterSymbols).containsExactly(TrailPlaceSymbol.SUMMIT)
            assertThat(failed.shownSymbols).doesNotContain(TrailPlaceSymbol.SUMMIT)
            assertThat(failed.entries.map { it.id }).isEqualTo(entriesBefore)
            assertThat(overlayState.claims.value.values.single().overlay.candidates.map { it.id }).isEqualTo(pinsBefore)
            assertThat(pointSource.searchCount).isEqualTo(searchesBefore)
            assertThat(recordingController.state.value.isActive).isTrue()

            // Retry saves SUMMIT, clears the failure, and only now triggers the widened search.
            viewModel.onRetryFilterSave()
            advanceUntilIdle()

            val retried = expectMostRecentItem()
            assertThat(retried.failedFilterSymbols).isEmpty()
            assertThat(retried.shownSymbols).contains(TrailPlaceSymbol.SUMMIT)
            assertThat(settingsRepo.currentSettings.shownSearchPlaceSymbols).contains(TrailPlaceSymbol.SUMMIT)
            assertThat(pointSource.searchCount).isGreaterThan(searchesBefore)

            // Dismiss clears a subsequent failure without changing saved settings.
            settingsRepo.nextWriteFailure = IOException("storage full")
            viewModel.onToggleSymbol(TrailPlaceSymbol.WATER, visible = false)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedFilterSymbols).containsExactly(TrailPlaceSymbol.WATER)

            viewModel.onDismissFilterSaveError()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedFilterSymbols).isEmpty()
            assertThat(settingsRepo.currentSettings.shownSearchPlaceSymbols).contains(TrailPlaceSymbol.WATER)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun activeWalkViewModel(
        hikeId: HikeId,
        here: GeoCoordinate,
        settingsRepo: FakeUserSettingsRepository,
        recordingController: FakeRecordingController,
        pointSource: FakeTrailPointSource,
        overlayState: TrailPlacesOverlayState
    ) = PlacesNearbyViewModel(
        rawHikeId = hikeId.value,
        initialLatitude = here.latitude,
        initialLongitude = here.longitude,
        hikeRepository = FakeHikeRepository(
            listOf(Hike(id = hikeId, title = "Active Walk", distanceMeters = 0.0, dateEpochMillis = 10_000L))
        ),
        userSettingsRepository = settingsRepo,
        recordingController = recordingController,
        trailPointSource = pointSource,
        wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
        mapClaimCoordinator = MapClaimCoordinator(),
        mapCameraTracker = MapCameraTracker().apply { update(MapCameraState(center = here, zoom = 15.0)) },
        trailPlacesOverlayState = overlayState,
        photoCaptureController = PhotoCaptureController()
    )

    @Test
    fun compactAndSidePanelAtSameZoomToggleZoomHintWithoutPanQueriesAndCornerPinMatchesOnlineAndOffline() = runTest {
        val hikeId = HikeId("rec-corner")
        val center = GeoCoordinate(47.62, 12.97)
        val camera = MapCameraState(center = center, zoom = 10.6)
        val compact = projectCameraVisibleRegion(
            camera = camera,
            viewportWidth = 411.dp,
            viewportHeight = 891.dp,
            usablePadding = PaddingValues(top = 80.dp, bottom = 450.dp),
            layoutDirection = LayoutDirection.Ltr
        )!!
        val sidePanel = projectCameraVisibleRegion(
            camera = camera,
            viewportWidth = 1_280.dp,
            viewportHeight = 800.dp,
            usablePadding = PaddingValues(start = 360.dp, top = 24.dp, bottom = 24.dp),
            layoutDirection = LayoutDirection.Ltr
        )!!

        val cornerBounds = GeoBoundingBox(
            southLat = 47.60889,
            westLon = 12.95352,
            northLat = 47.63111,
            eastLon = 12.98648
        )
        val cornerRegion = MapVisibleRegion(
            center = center,
            bounds = cornerBounds,
            latitudeDelta = cornerBounds.northLat - cornerBounds.southLat,
            longitudeDelta = cornerBounds.eastLon - cornerBounds.westLon
        )
        val edgePeak = TrailPoint(
            id = "osm-node-23",
            hikeId = hikeId,
            coordinate = GeoCoordinate(47.630008, 12.984848),
            name = "Edge",
            symbol = TrailPlaceSymbol.SUMMIT.rawValue
        )
        val cameraTracker = MapCameraTracker().apply {
            update(camera)
            updateVisibleRegion(compact)
        }
        val overlayState = TrailPlacesOverlayState()
        val pointSource = FakeTrailPointSource(placesList = listOf(edgePeak), cachedList = listOf(edgePeak))
        val viewModel = PlacesNearbyViewModel(
            rawHikeId = hikeId.value,
            initialLatitude = center.latitude,
            initialLongitude = center.longitude,
            hikeRepository = FakeHikeRepository(
                listOf(Hike(id = hikeId, title = "Corner Walk", distanceMeters = 0.0, dateEpochMillis = 10_000L))
            ),
            userSettingsRepository = FakeUserSettingsRepository(),
            recordingController = FakeRecordingController(),
            trailPointSource = pointSource,
            wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = cameraTracker,
            trailPlacesOverlayState = overlayState,
            photoCaptureController = PhotoCaptureController()
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val searchesAfterOpen = pointSource.searchCount
            assertThat(expectMostRecentItem().isZoomedOutTooFar).isFalse()
            assertThat(overlayState.claims.value.values.single().searchAreaPill?.isEnabled).isTrue()

            // Switching to side-panel geometry at the same zoom toggles the zoom-limit hint without querying.
            cameraTracker.updateVisibleRegion(sidePanel)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().isZoomedOutTooFar).isTrue()
            assertThat(overlayState.claims.value.values.single().searchAreaPill?.isEnabled).isFalse()

            // Panning / updating the visible region must never issue a search query on its own.
            cameraTracker.update(MapCameraState(center = center, zoom = 14.0))
            cameraTracker.updateVisibleRegion(cornerRegion)
            advanceUntilIdle()
            assertThat(pointSource.searchCount).isEqualTo(searchesAfterOpen)
            assertThat(expectMostRecentItem().isZoomedOutTooFar).isFalse()

            // Online Search This Area returns the corner peak and list & map pins agree.
            viewModel.onSearchVisibleArea()
            advanceUntilIdle()
            val online = expectMostRecentItem()
            assertThat(online.entries.map { it.entry.row.place.name }).containsExactly("Edge")
            assertThat(candidatePinIds(overlayState)).isEqualTo(online.entries.map { it.id })

            // Offline Search This Area for the exact same area falls back to cache and keeps list & pins equal.
            pointSource.nextOutage = PlaceSearchOutage.OFFLINE
            viewModel.onSearchVisibleArea()
            advanceUntilIdle()
            val offline = expectMostRecentItem()
            assertThat(offline.entries.map { it.entry.row.place.name }).containsExactly("Edge")
            assertThat(candidatePinIds(overlayState)).isEqualTo(offline.entries.map { it.id })
            cancelAndIgnoreRemainingEvents()
        }
    }
}
