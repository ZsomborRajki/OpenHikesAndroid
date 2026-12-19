package app.openhikes.feature.places

import app.cash.turbine.test
import app.openhikes.core.data.WikidataPlaceLookup
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPlaceReach
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.FakeWikidataPlaceSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.navigation.PlacesAroundRoute
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlacesAroundViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun searchesCorridorNarrowsWithoutRequeryAndOpensWikidataCard() = runTest {
        val pointSource = FakeTrailPointSource()
        val viewModel = createViewModel(pointSource)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            assertThat(loaded.phase).isEqualTo(PlacesAroundPhase.FOUND)
            assertThat(loaded.listing.onTrail.map { it.row.place.name })
                .containsAtLeast("Thumsee Car Park", "Lakeshore Hut")
            assertThat(loaded.listing.nearby.map { it.row.place.name }).contains("Thumsee Kopf")
            val searchesAfterLoad = pointSource.searchCount
            assertThat(searchesAfterLoad).isGreaterThan(0)

            // Narrowing reach from AROUND (1 km) -> ON_TRAIL filters locally with zero new queries.
            viewModel.onSelectReach(TrailPlaceReach.ON_TRAIL)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().listing.nearby).isEmpty()
            assertThat(pointSource.searchCount).isEqualTo(searchesAfterLoad)

            // Widening back to NEARBY brings Thumsee Kopf back without re-asking.
            viewModel.onSelectReach(TrailPlaceReach.NEARBY)
            advanceUntilIdle()
            val summit = expectMostRecentItem().listing.nearby.first { it.row.place.name == "Thumsee Kopf" }
            assertThat(pointSource.searchCount).isEqualTo(searchesAfterLoad)

            // Selecting Thumsee Kopf opens card with Wikipedia summary + photo.
            viewModel.onSelectPlace(summit.id)
            advanceUntilIdle()
            val withCard = expectMostRecentItem()
            assertThat(withCard.selectedCard?.isOnHike).isFalse()
            assertThat(withCard.selectedCard?.wikidataPlace?.article?.title).isEqualTo("Thumsee Kopf")

            // Adding from card keeps card open and transitions it to the saved hike-scoped row.
            viewModel.onAddPlace(summit.id)
            advanceUntilIdle()
            val afterAdd = expectMostRecentItem()
            assertThat(afterAdd.selectedCard?.isOnHike).isTrue()
            assertThat(afterAdd.selectedCard?.row?.id).isNotEqualTo(summit.id)
            val savedSummit = afterAdd.listing.nearby.first { it.row.place.name == "Thumsee Kopf" }
            assertThat(savedSummit.isAdded).isTrue()
            assertThat(afterAdd.selectedCard?.row?.id).isEqualTo(savedSummit.id)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun settlesToIdleAndKeepsSavedPlacesWhenAllKindsHidden() = runTest {
        val pointSource = FakeTrailPointSource()
        val settingsRepo = FakeUserSettingsRepository()
        TrailPointQuery.searchableSymbols.forEach { symbol ->
            settingsRepo.setPlaceSymbolVisible(symbol, visible = false)
        }
        val savedOwn = TrailPoint(
            id = "own-1",
            hikeId = HikeId("h-thumsee"),
            coordinate = GeoCoordinate(47.7185, 12.8318),
            name = "Boathouse",
            symbol = TrailPlaceSymbol.SHELTER.rawValue
        )
        val viewModel = createViewModel(
            pointSource = pointSource,
            settingsRepository = settingsRepo,
            initialPlaces = listOf(savedOwn)
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val settled = expectMostRecentItem()
            assertThat(settled.phase).isEqualTo(PlacesAroundPhase.FOUND)
            assertThat(pointSource.searchCount).isEqualTo(0)
            assertThat(settled.listing.onTrail.map { it.row.place.name }).containsExactly("Boathouse")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun refreshesSearchThisAreaPillWhenZoomChanges() = runTest {
        val thumsee = GeoCoordinate(47.72, 12.83)
        val cameraTracker = MapCameraTracker().apply { update(MapCameraState(center = thumsee, zoom = 10.0)) }
        val overlayState = TrailPlacesOverlayState()
        val viewModel = createViewModel(
            pointSource = FakeTrailPointSource(),
            cameraTracker = cameraTracker,
            overlayState = overlayState
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            expectMostRecentItem()
            assertThat(overlayState.claims.value.values.single().searchAreaPill?.isEnabled).isFalse()

            cameraTracker.update(MapCameraState(center = thumsee, zoom = 16.0))
            advanceUntilIdle()
            assertThat(overlayState.claims.value.values.single().searchAreaPill?.isEnabled).isTrue()

            cameraTracker.update(MapCameraState(center = thumsee, zoom = 8.0))
            advanceUntilIdle()
            assertThat(overlayState.claims.value.values.single().searchAreaPill?.isEnabled).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun filtersCandidateSymbolsWhileKeepingAddedHikePlaces() = runTest {
        val viewModel = createViewModel(FakeTrailPointSource())

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            val summit = loaded.listing.nearby.first { it.row.place.name == "Thumsee Kopf" }

            // Hiding SUMMIT removes unheld candidate Thumsee Kopf.
            viewModel.onToggleSymbol(TrailPlaceSymbol.SUMMIT, visible = false)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().listing.nearby.map { it.row.place.name })
                .doesNotContain("Thumsee Kopf")

            // Re-enabling SUMMIT restores it; once added to the hike, hiding SUMMIT keeps held places.
            viewModel.onToggleSymbol(TrailPlaceSymbol.SUMMIT, visible = true)
            advanceUntilIdle()
            expectMostRecentItem()
            viewModel.onAddPlace(summit.id)
            advanceUntilIdle()
            expectMostRecentItem()

            viewModel.onToggleSymbol(TrailPlaceSymbol.SUMMIT, visible = false)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().listing.nearby.map { it.row.place.name }).contains("Thumsee Kopf")
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun refusedStretchesAndAreaSearchStandInWithTheShownKindsAndTheListAndMapAgree() = runTest {
        val valley = GeoCoordinate(47.62, 12.97)
        val places = FakeTrailPointSource.crowdedValley(center = valley, summitNorthMeters = 800.0)
        val summit = places.last()
        val pointSource = FakeTrailPointSource(
            placesList = emptyList(),
            cachedList = places,
            nextOutage = PlaceSearchOutage.OFFLINE
        )
        val settings = FakeUserSettingsRepository()
        TrailPointQuery.searchableSymbols.filter { it != TrailPlaceSymbol.SUMMIT }.forEach { symbol ->
            settings.setPlaceSymbolVisible(symbol, visible = false)
        }
        val overlayState = TrailPlacesOverlayState()
        val viewModel = createViewModel(
            pointSource = pointSource,
            settingsRepository = settings,
            cameraTracker = MapCameraTracker().apply { update(MapCameraState(center = valley, zoom = 14.0)) },
            overlayState = overlayState,
            route = listOf(
                RouteCoordinate(valley.latitude, valley.longitude),
                RouteCoordinate(summit.coordinate.latitude, summit.coordinate.longitude)
            )
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val corridor = expectMostRecentItem()
            assertThat(pointSource.lastCachedSymbols).containsExactly(TrailPlaceSymbol.SUMMIT)
            assertThat(corridor.phase).isEqualTo(PlacesAroundPhase.FOUND)
            assertThat(corridor.outage).isEqualTo(PlaceSearchOutage.OFFLINE)
            assertThat(listedNames(corridor)).containsExactly(FakeTrailPointSource.CROWDED_VALLEY_SUMMIT_NAME)
            assertThat(candidatePinIds(overlayState)).containsExactlyElementsIn(listedIds(corridor))

            // The area holds the same summit, so the answer leaves the state as it was.
            viewModel.onSearchVisibleArea()
            advanceUntilIdle()
            val area = viewModel.uiState.value
            assertThat(pointSource.lastCachedSymbols).containsExactly(TrailPlaceSymbol.SUMMIT)
            assertThat(listedNames(area)).containsExactly(FakeTrailPointSource.CROWDED_VALLEY_SUMMIT_NAME)
            assertThat(area.outage).isEqualTo(PlaceSearchOutage.OFFLINE)

            // Switching car parks on asks the trail's stretches and the searched area again.
            val readsBefore = pointSource.cachedReadCount
            settings.setPlaceSymbolVisible(TrailPlaceSymbol.PARKING, visible = true)
            advanceUntilIdle()
            val widened = expectMostRecentItem()
            assertThat(pointSource.cachedReadCount).isGreaterThan(readsBefore + 1)
            assertThat(pointSource.lastCachedSymbols)
                .containsExactly(TrailPlaceSymbol.SUMMIT, TrailPlaceSymbol.PARKING)
            assertThat(listedNames(widened)).contains(FakeTrailPointSource.CROWDED_VALLEY_SUMMIT_NAME)
            assertThat(listedNames(widened).size).isGreaterThan(1)
            assertThat(widened.outage).isEqualTo(PlaceSearchOutage.OFFLINE)
            assertThat(candidatePinIds(overlayState)).containsExactlyElementsIn(listedIds(widened))
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun longPressWhileSettingsAreStillReadingIsKeptAndPinsFollowOnceRead() = runTest {
        val heldSettings = MutableSharedFlow<UserSettings>(replay = 1)
        val overlayState = TrailPlacesOverlayState()
        val savedOwn = TrailPoint(
            id = "own-1",
            hikeId = HikeId("h-thumsee"),
            coordinate = GeoCoordinate(47.7185, 12.8318),
            name = "Boathouse"
        )
        val viewModel = createViewModel(
            pointSource = FakeTrailPointSource(),
            settingsRepository = FakeUserSettingsRepository(settingsFlowOverride = heldSettings),
            overlayState = overlayState,
            initialPlaces = listOf(savedOwn)
        )
        val routeKey = PlacesAroundRoute(HikeId("h-thumsee"))

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            // The settings have not been read yet, but the map already takes a long press here.
            val early = checkNotNull(overlayState.claimFor(routeKey))
            assertThat(early.overlay.allowLongPressDrop).isTrue()
            assertThat(early.overlay.pins).isEmpty()
            assertThat(early.searchAreaPill?.isVisible).isFalse()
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
        val pointSource = FakeTrailPointSource()
        val settingsRepo = FakeUserSettingsRepository(
            initialSettings = UserSettings(hiddenPlaceSymbols = setOf(TrailPlaceSymbol.SUMMIT))
        )
        val overlayState = TrailPlacesOverlayState()
        val viewModel = createViewModel(
            pointSource = pointSource,
            settingsRepository = settingsRepo,
            overlayState = overlayState
        )

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()
            val loaded = expectMostRecentItem()
            val searchesBefore = pointSource.searchCount
            val listedBefore = listedIds(loaded)
            val pinsBefore = candidatePinIds(overlayState)
            assertThat(loaded.shownSymbols).doesNotContain(TrailPlaceSymbol.SUMMIT)

            // Failing toggle to turn SUMMIT on keeps saved listing/pins and does not widen corridor search.
            settingsRepo.nextWriteFailure = IOException("disk full")
            viewModel.onToggleSymbol(TrailPlaceSymbol.SUMMIT, visible = true)
            advanceUntilIdle()

            val failed = expectMostRecentItem()
            assertThat(failed.failedFilterSymbols).containsExactly(TrailPlaceSymbol.SUMMIT)
            assertThat(failed.shownSymbols).doesNotContain(TrailPlaceSymbol.SUMMIT)
            assertThat(listedIds(failed)).isEqualTo(listedBefore)
            assertThat(candidatePinIds(overlayState)).isEqualTo(pinsBefore)
            assertThat(pointSource.searchCount).isEqualTo(searchesBefore)

            // Retry persists SUMMIT, clears the error, and triggers the widened search.
            viewModel.onRetryFilterSave()
            advanceUntilIdle()

            val retried = expectMostRecentItem()
            assertThat(retried.failedFilterSymbols).isEmpty()
            assertThat(retried.shownSymbols).contains(TrailPlaceSymbol.SUMMIT)
            assertThat(settingsRepo.currentSettings.shownSearchPlaceSymbols).contains(TrailPlaceSymbol.SUMMIT)
            assertThat(pointSource.searchCount).isGreaterThan(searchesBefore)

            // Dismiss clears a failure while leaving saved settings intact.
            settingsRepo.nextWriteFailure = IOException("disk full")
            viewModel.onToggleSymbol(TrailPlaceSymbol.SHELTER, visible = false)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedFilterSymbols).containsExactly(TrailPlaceSymbol.SHELTER)

            viewModel.onDismissFilterSaveError()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().failedFilterSymbols).isEmpty()
            assertThat(settingsRepo.currentSettings.shownSearchPlaceSymbols).contains(TrailPlaceSymbol.SHELTER)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun listedIds(state: PlacesAroundUiState): List<String> =
        (state.listing.onTrail + state.listing.nearby).map { it.id }

    private fun listedNames(state: PlacesAroundUiState): List<String> =
        (state.listing.onTrail + state.listing.nearby).map { it.row.place.name }

    private fun candidatePinIds(overlayState: TrailPlacesOverlayState): List<String> =
        overlayState.claims.value.values.single().overlay.candidates.map { it.id }

    private fun createViewModel(
        pointSource: FakeTrailPointSource,
        settingsRepository: FakeUserSettingsRepository = FakeUserSettingsRepository(),
        cameraTracker: MapCameraTracker = MapCameraTracker(),
        overlayState: TrailPlacesOverlayState = TrailPlacesOverlayState(),
        initialPlaces: List<TrailPoint> = emptyList(),
        route: List<RouteCoordinate> = THUMSEE_LOOP
    ): PlacesAroundViewModel {
        val hike = Hike(
            id = HikeId("h-thumsee"),
            title = "Thumsee Loop",
            distanceMeters = 2_000.0,
            dateEpochMillis = 10_000L,
            route = route,
            places = initialPlaces
        )
        return PlacesAroundViewModel(
            rawHikeId = hike.id.value,
            hikeRepository = FakeHikeRepository(listOf(hike)),
            userSettingsRepository = settingsRepository,
            trailPointSource = pointSource,
            wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = cameraTracker,
            trailPlacesOverlayState = overlayState,
            photoCaptureController = PhotoCaptureController(),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
    }

    private companion object {
        val THUMSEE_LOOP = listOf(
            RouteCoordinate(47.71842, 12.831774),
            RouteCoordinate(47.719219, 12.830877),
            RouteCoordinate(47.724008, 12.829098),
            RouteCoordinate(47.721500, 12.835700),
            RouteCoordinate(47.71842, 12.831774)
        )
    }
}
