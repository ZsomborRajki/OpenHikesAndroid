package app.openhikes.feature.places

import androidx.lifecycle.SavedStateHandle
import app.openhikes.core.data.WikidataPlaceLookup
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.PlaceSearchArea
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.model.TrailPointSearchResult
import app.openhikes.core.model.TrailPointSource
import app.openhikes.core.testing.FakeWikidataPlaceSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** One request out at a time, and none for a choice of kinds the hiker has taken back. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlaceSearchesLeftBehindTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val source = HeldSource()
    private val settings = FakeUserSettingsRepository()

    @Test
    fun kindsSwitchedOnQuicklyAskTheAreaAndThenTheTrailOneRequestAtATime() = runTest {
        settings.setPlaceSymbolVisible(TrailPlaceSymbol.SUMMIT, visible = false)
        settings.setPlaceSymbolVisible(TrailPlaceSymbol.PARKING, visible = false)
        val viewModel = placesAround()
        source.isHeld.value = true
        viewModel.onSearchVisibleArea()
        advanceUntilIdle()
        assertThat(source.running).isEqualTo(1)

        source.asked.clear()
        viewModel.onToggleSymbol(TrailPlaceSymbol.SUMMIT, visible = true)
        advanceUntilIdle()
        viewModel.onToggleSymbol(TrailPlaceSymbol.PARKING, visible = true)
        advanceUntilIdle()
        assertThat(source.running).isEqualTo(1)
        assertThat(viewModel.uiState.value.phase).isEqualTo(PlacesAroundPhase.SEARCHING)

        source.isHeld.value = false
        advanceUntilIdle()
        assertThat(source.mostAtOnce).isEqualTo(1)
        val everyKind = TrailPointQuery.searchableSymbols.toSet()
        assertThat(source.asked.count { it == everyKind }).isEqualTo(2)
        assertThat(viewModel.uiState.value.phase).isEqualTo(PlacesAroundPhase.FOUND)
    }

    @Test
    fun theTrailStillBeingAskedAboutIsNotCalledDoneByTheAreasAnswer() = runTest {
        settings.setPlaceSymbolVisible(TrailPlaceSymbol.SUMMIT, visible = false)
        val viewModel = placesAround()
        viewModel.onSearchVisibleArea()
        advanceUntilIdle()

        source.answersBeforeHolding = 1
        source.isHeld.value = true
        viewModel.onToggleSymbol(TrailPlaceSymbol.SUMMIT, visible = true)
        advanceUntilIdle()

        assertThat(source.running).isEqualTo(1)
        assertThat(viewModel.uiState.value.phase).isEqualTo(PlacesAroundPhase.SEARCHING)
    }

    @Test
    fun switchingEveryKindOffAroundATrailWithdrawsTheAreaSearchAndOneSwitchedOnAsksAgain() = runTest {
        val overlayState = TrailPlacesOverlayState()
        val viewModel = placesAround(overlayState)
        source.isHeld.value = true
        viewModel.onSearchVisibleArea()
        advanceUntilIdle()
        assertThat(source.running).isEqualTo(1)

        showOnly(emptySet())
        assertThat(source.running).isEqualTo(0)
        assertThat(overlayState.claims.value.values.single().searchAreaPill?.isSearching).isFalse()

        source.isHeld.value = false
        source.asked.clear()
        showOnly(setOf(TrailPlaceSymbol.SUMMIT))
        assertThat(source.asked).contains(setOf(TrailPlaceSymbol.SUMMIT))
    }

    @Test
    fun switchingEveryKindOffNearbyWithdrawsTheSearchAndOneSwitchedOnAsksAgain() = runTest {
        source.isHeld.value = true
        val viewModel = placesNearby()
        assertThat(source.running).isEqualTo(1)
        assertThat(viewModel.uiState.value.isSearching).isTrue()

        showOnly(emptySet())
        assertThat(source.running).isEqualTo(0)
        assertThat(viewModel.uiState.value.isSearching).isFalse()

        source.asked.clear()
        showOnly(setOf(TrailPlaceSymbol.SUMMIT))
        assertThat(source.asked).containsExactly(setOf(TrailPlaceSymbol.SUMMIT))
        assertThat(source.running).isEqualTo(1)
    }

    private suspend fun TestScope.showOnly(shown: Set<TrailPlaceSymbol>) {
        TrailPointQuery.searchableSymbols.forEach { settings.setPlaceSymbolVisible(it, visible = it in shown) }
        advanceUntilIdle()
    }

    private fun TestScope.placesAround(
        overlayState: TrailPlacesOverlayState = TrailPlacesOverlayState()
    ): PlacesAroundViewModel {
        val viewModel = PlacesAroundViewModel(
            savedState = SavedStateHandle(),
            rawHikeId = HIKE.id.value,
            hikeRepository = FakeHikeRepository(listOf(HIKE)),
            userSettingsRepository = settings,
            trailPointSource = source,
            wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = cameraOverTheTrail(),
            trailPlacesOverlayState = overlayState,
            photoCaptureController = PhotoCaptureController(),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
        backgroundScope.launch { viewModel.uiState.collect {} }
        advanceUntilIdle()
        return viewModel
    }

    private fun TestScope.placesNearby(): PlacesNearbyViewModel {
        val viewModel = PlacesNearbyViewModel(
            savedState = SavedStateHandle(),
            rawHikeId = HIKE.id.value,
            initialLatitude = HERE.latitude,
            initialLongitude = HERE.longitude,
            hikeRepository = FakeHikeRepository(listOf(HIKE)),
            userSettingsRepository = settings,
            recordingController = FakeRecordingController(),
            trailPointSource = source,
            wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = cameraOverTheTrail(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            photoCaptureController = PhotoCaptureController()
        )
        backgroundScope.launch { viewModel.uiState.collect {} }
        advanceUntilIdle()
        return viewModel
    }

    private fun cameraOverTheTrail() = MapCameraTracker().apply {
        update(MapCameraState(center = HERE, zoom = 14.0))
    }

    /** Finds nothing anywhere, keeps each search waiting while [isHeld], and counts those out. */
    private class HeldSource : TrailPointSource {
        val isHeld = MutableStateFlow(false)
        val asked = mutableListOf<Set<TrailPlaceSymbol>>()
        var answersBeforeHolding = 0
        var running = 0
            private set
        var mostAtOnce = 0
            private set
        override val isAvailable: Boolean = true

        override suspend fun places(area: PlaceSearchArea, symbols: Set<TrailPlaceSymbol>): TrailPointSearchResult {
            asked.add(symbols)
            running += 1
            mostAtOnce = maxOf(mostAtOnce, running)
            try {
                if (answersBeforeHolding > 0) answersBeforeHolding -= 1 else isHeld.first { !it }
            } finally {
                running -= 1
            }
            return TrailPointSearchResult.Places(emptyList())
        }
    }

    private companion object {
        val HERE = GeoCoordinate(47.7190, 12.8310)

        /** Short enough to be asked about in one stretch. */
        val HIKE = Hike(
            id = HikeId("h-thumsee"),
            title = "Thumsee Loop",
            distanceMeters = 700.0,
            dateEpochMillis = 10_000L,
            route = listOf(RouteCoordinate(47.7184, 12.8318), RouteCoordinate(47.7240, 12.8291))
        )
    }
}
