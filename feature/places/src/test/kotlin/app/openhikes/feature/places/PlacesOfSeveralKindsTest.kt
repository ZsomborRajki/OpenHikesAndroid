package app.openhikes.feature.places

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.data.WikidataPlaceLookup
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPlaceOsm
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.FakeWikidataPlaceSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * A peak that is also a viewpoint, as the kinds are switched on and off over one answer, which came
 * live from Overpass or from the place squares on the device.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlacesOfSeveralKindsTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val overlay = TrailPlacesOverlayState()
    private val settings = FakeUserSettingsRepository()
    private val repository = FakeHikeRepository(
        listOf(
            Hike(
                id = HIKE,
                title = "Ridge",
                distanceMeters = 1_000.0,
                dateEpochMillis = 10_000L,
                route = listOf(RouteCoordinate(47.72, 12.83), RouteCoordinate(47.73, 12.83))
            )
        )
    )

    @Test
    fun placesAroundKeepsALivePeakAsAViewpointAndAddsItAsOne() = placesAround(source(stored = false))

    @Test
    fun placesAroundKeepsAPeakFromASquareAsAViewpointAndAddsItAsOne() = placesAround(source(stored = true))

    @Test
    fun placesNearbyKeepsALivePeakAsAViewpointAndAddsItAsOne() = placesNearby(source(stored = false))

    @Test
    fun placesNearbyKeepsAPeakFromASquareAsAViewpointAndAddsItAsOne() = placesNearby(source(stored = true))

    private fun placesAround(source: FakeTrailPointSource) = runTest {
        val viewModel = PlacesAroundViewModel(
            rawHikeId = HIKE.value,
            savedState = SavedStateHandle(),
            hikeRepository = repository,
            userSettingsRepository = settings,
            trailPointSource = source,
            wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = MapCameraTracker(),
            trailPlacesOverlayState = overlay,
            photoCaptureController = PhotoCaptureController(),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
        viewModel.uiState.test {
            advanceUntilIdle()
            val searches = source.searchCount
            assertThat(listedKinds(expectMostRecentItem())).containsExactly(TrailPlaceSymbol.SUMMIT)

            settings.setPlaceSymbolVisible(TrailPlaceSymbol.SUMMIT, visible = false)
            advanceUntilIdle()
            assertThat(listedKinds(expectMostRecentItem())).containsExactly(TrailPlaceSymbol.VIEWPOINT)
            assertThat(pinKinds()).containsExactly(TrailPlaceSymbol.VIEWPOINT)

            viewModel.onSelectPlace(PEAK.id)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedCard?.row?.place?.symbolKind)
                .isEqualTo(TrailPlaceSymbol.VIEWPOINT)

            settings.setPlaceSymbolVisible(TrailPlaceSymbol.VIEWPOINT, visible = false)
            advanceUntilIdle()
            assertThat(listedKinds(expectMostRecentItem())).isEmpty()

            settings.setPlaceSymbolVisible(TrailPlaceSymbol.VIEWPOINT, visible = true)
            advanceUntilIdle()
            viewModel.onAddPlace(PEAK.id)
            advanceUntilIdle()
            assertThat(storedKinds()).containsExactly(TrailPlaceSymbol.VIEWPOINT)
            assertThat(source.searchCount).isEqualTo(searches)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun placesNearby(source: FakeTrailPointSource) = runTest {
        val viewModel = PlacesNearbyViewModel(
            savedState = SavedStateHandle(),
            rawHikeId = HIKE.value,
            initialLatitude = PEAK.coordinate.latitude,
            initialLongitude = PEAK.coordinate.longitude,
            hikeRepository = repository,
            userSettingsRepository = settings,
            recordingController = FakeRecordingController(),
            trailPointSource = source,
            wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = MapCameraTracker(),
            trailPlacesOverlayState = overlay,
            photoCaptureController = PhotoCaptureController()
        )
        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().entries.map { it.entry.row.place.symbolKind })
                .containsExactly(TrailPlaceSymbol.SUMMIT)

            settings.setPlaceSymbolVisible(TrailPlaceSymbol.SUMMIT, visible = false)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().entries.map { it.entry.row.place.symbolKind })
                .containsExactly(TrailPlaceSymbol.VIEWPOINT)
            assertThat(pinKinds()).containsExactly(TrailPlaceSymbol.VIEWPOINT)

            viewModel.onAddPlace(PEAK.id)
            advanceUntilIdle()
            assertThat(storedKinds()).containsExactly(TrailPlaceSymbol.VIEWPOINT)
            assertThat(source.searchCount).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun source(stored: Boolean) = FakeTrailPointSource(
        placesList = if (stored) emptyList() else listOf(PEAK),
        cachedList = if (stored) listOf(PEAK) else emptyList()
    ).apply { useStoredSquares = stored }

    private fun listedKinds(state: PlacesAroundUiState): List<TrailPlaceSymbol?> =
        (state.listing.onTrail + state.listing.nearby).map { it.row.place.symbolKind }

    private fun pinKinds(): List<TrailPlaceSymbol?> =
        overlay.claims.value.values.single().overlay.candidates.map { it.symbol }

    private suspend fun storedKinds(): List<TrailPlaceSymbol?> =
        repository.observeHike(HIKE).first()?.places.orEmpty().map { it.symbolKind }

    private companion object {
        val HIKE = HikeId("h-ridge")
        val PEAK = TrailPoint(
            id = "osm-node-7",
            hikeId = HikeId("unassigned"),
            coordinate = GeoCoordinate(47.725, 12.83),
            name = "Ridge Top",
            symbol = TrailPlaceSymbol.SUMMIT.rawValue,
            osm = TrailPlaceOsm(elementType = "node", elementId = 7L),
            kinds = listOf(TrailPlaceSymbol.SUMMIT, TrailPlaceSymbol.VIEWPOINT)
        )
    }
}
