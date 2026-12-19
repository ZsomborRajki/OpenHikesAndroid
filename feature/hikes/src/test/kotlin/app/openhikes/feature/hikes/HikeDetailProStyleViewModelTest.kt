package app.openhikes.feature.hikes

import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.MapChrome
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeRouteElevationSource
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.FakeTrailPointSource
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.EnglishPhotoPinWords
import app.openhikes.core.testing.android.FakeHikeCommonsPhotoSearch
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeProEntitlementRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWatchTrailSender
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * Hike Detail speaks of the map actually drawn: a Pro style the hiker no longer holds is drawn as
 * the OpenHikes map, so its downloaded countries count again and its light chrome is used, until
 * Pro returns.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HikeDetailProStyleViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun aLapsedProStyleCountsAsTheOpenHikesMapUntilProReturns() = runTest {
        val pro = FakeProEntitlementRepository(FakeProEntitlementRepository.notSubscribed())
        val viewModel = createViewModel(pro, MapStyleId.STADIA_OUTDOORS)

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().offlineCoverage.isOpenHikesMap).isTrue()

            pro.setEntitlement(ProEntitlement.ENTITLED)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().offlineCoverage.isOpenHikesMap).isFalse()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aLapsedDarkMapIsDrawnInTheFreeMapsLightChromeUntilProReturns() = runTest {
        val pro = FakeProEntitlementRepository(FakeProEntitlementRepository.notSubscribed())
        val viewModel = createViewModel(pro, MapStyleId.OPENHIKES_DARK)

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().mapChrome).isEqualTo(MapChrome.LIGHT)

            pro.setEntitlement(ProEntitlement.ENTITLED)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().mapChrome).isEqualTo(MapChrome.DARK)

            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun createViewModel(pro: FakeProEntitlementRepository, mapStyleId: String): HikeDetailViewModel {
        val hike = sampleHike()
        return HikeDetailViewModel(
            rawHikeId = hike.id.value,
            photoPinWords = EnglishPhotoPinWords,
            keptTileStore = FakeKeptTileStore(),
            hikeRepository = FakeHikeRepository(listOf(hike)),
            userSettingsRepository = FakeUserSettingsRepository(
                initialSettings = UserSettings(mapStyleId = mapStyleId)
            ),
            offlineCountryRepository = FakeOfflineCountryRepository(),
            trailWalkController = FakeTrailWalkController(),
            recordingController = FakeRecordingController(),
            mapClaimCoordinator = MapClaimCoordinator(),
            routeHighlightState = RouteHighlightState(),
            trailPlacesOverlayState = TrailPlacesOverlayState(),
            trailPhotosOverlayState = TrailPhotosOverlayState(),
            photoCaptureController = PhotoCaptureController(),
            addPlaceRequestRelay = AddPlaceRequestRelay(),
            trailPointSource = FakeTrailPointSource(),
            trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
            routeElevationSource = FakeRouteElevationSource(isAvailable = false),
            hikeCommonsPhotoSearch = FakeHikeCommonsPhotoSearch(isAvailable = false),
            appReviewPrompt = FakeAppReviewPrompt(),
            mapProviderKeys = MapProviderKeys(stadiaApiKey = "demo-key"),
            proEntitlementRepository = pro,
            launchConfigHolder = LaunchConfigHolder(LaunchConfig(enableSimulatedLocation = true)),
            defaultDispatcher = mainDispatcherRule.testDispatcher,
            applicationScope = TestScope(mainDispatcherRule.testDispatcher),
            watchTrailSender = FakeWatchTrailSender()
        )
    }

    private fun sampleHike(): Hike = Hike(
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
