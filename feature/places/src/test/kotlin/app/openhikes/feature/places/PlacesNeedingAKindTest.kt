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
import app.openhikes.core.model.PlaceSearchOutage
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPointQuery
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.FakeWikidataPlaceSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * *Places Around Trail* and *Places Nearby* as every kind is switched off after a search, one that
 * answered and one that failed, and one is switched on again.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlacesNeedingAKindTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val settings = FakeUserSettingsRepository()
    private val repository = FakeHikeRepository(
        listOf(
            Hike(
                id = HIKE,
                title = "Ridge",
                distanceMeters = 1_000.0,
                dateEpochMillis = 10_000L,
                route = listOf(RouteCoordinate(47.7160, 12.8311), RouteCoordinate(47.7220, 12.8311))
            )
        )
    )

    @Test
    fun placesAroundNeedsAKindAfterASearchThatAnswered() = placesAround(outage = null)

    @Test
    fun placesAroundNeedsAKindAfterASearchThatFailed() = placesAround(PlaceSearchOutage.OFFLINE)

    @Test
    fun placesNearbyNeedsAKindAfterASearchThatAnswered() = placesNearby(outage = null)

    @Test
    fun placesNearbyNeedsAKindAfterASearchThatFailed() = placesNearby(PlaceSearchOutage.OFFLINE)

    private fun placesAround(outage: PlaceSearchOutage?) = runTest {
        val viewModel = PlacesAroundViewModel(
            rawHikeId = HIKE.value,
            savedState = SavedStateHandle(),
            hikeRepository = repository,
            userSettingsRepository = settings,
            trailPointSource = FakeTrailPointSource(nextOutage = outage),
            wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = MapCameraTracker(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
        viewModel.uiState.test {
            advanceUntilIdle()
            val searched = expectMostRecentItem()
            assertThat(searched.phase)
                .isEqualTo(if (outage == null) PlacesAroundPhase.FOUND else PlacesAroundPhase.FAILED)
            assertThat(searched.needsKind).isFalse()

            switchEveryKindOff()
            val allOff = expectMostRecentItem()
            assertThat(allOff.needsKind).isTrue()
            assertThat(allOff.listing.isEmpty).isTrue()

            switchSummitsOn()
            assertThat(expectMostRecentItem().needsKind).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun placesNearby(outage: PlaceSearchOutage?) = runTest {
        val viewModel = PlacesNearbyViewModel(
            savedState = SavedStateHandle(),
            rawHikeId = HIKE.value,
            initialLatitude = HERE.latitude,
            initialLongitude = HERE.longitude,
            hikeRepository = repository,
            userSettingsRepository = settings,
            recordingController = FakeRecordingController(),
            trailPointSource = FakeTrailPointSource(nextOutage = outage),
            wikidataPlaceLookup = WikidataPlaceLookup(FakeWikidataPlaceSource()),
            mapClaimCoordinator = MapClaimCoordinator(),
            mapCameraTracker = MapCameraTracker(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            photoCaptureController = PhotoCaptureController()
        )
        viewModel.uiState.test {
            advanceUntilIdle()
            val searched = expectMostRecentItem()
            assertThat(searched.outage).isEqualTo(outage)
            assertThat(searched.needsKind).isFalse()

            switchEveryKindOff()
            val allOff = expectMostRecentItem()
            assertThat(allOff.needsKind).isTrue()
            assertThat(allOff.entries).isEmpty()

            switchSummitsOn()
            assertThat(expectMostRecentItem().needsKind).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    private suspend fun TestScope.switchEveryKindOff() {
        TrailPointQuery.searchableSymbols.forEach { settings.setPlaceSymbolVisible(it, visible = false) }
        advanceUntilIdle()
    }

    private suspend fun TestScope.switchSummitsOn() {
        settings.setPlaceSymbolVisible(TrailPlaceSymbol.SUMMIT, visible = true)
        advanceUntilIdle()
    }

    private companion object {
        val HIKE = HikeId("h-ridge")
        val HERE = GeoCoordinate(47.7188, 12.8311)
    }
}
