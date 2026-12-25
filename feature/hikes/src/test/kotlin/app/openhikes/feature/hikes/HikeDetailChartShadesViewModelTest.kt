package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.RouteShading
import app.openhikes.core.map.RouteShadingState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.ElevationChartShade
import app.openhikes.core.model.ElevationChartShading
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteColoring
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.RouteElevationRevision
import app.openhikes.core.model.RouteShade
import app.openhikes.core.model.RouteShadeStretch
import app.openhikes.core.model.RouteShape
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
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** The colors the map draws a hike's line in, as its Hike Detail screen hands them to the chart. */
@OptIn(ExperimentalCoroutinesApi::class)
class HikeDetailChartShadesViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val hike = Hike(
        id = HikeId("h1"),
        title = "Thumsee Ridge",
        distanceMeters = 270.0,
        dateEpochMillis = 20_000L,
        route = listOf(
            RouteCoordinate(47.7180, 12.8300, elevationMeters = 530.0),
            RouteCoordinate(47.7200, 12.8320, elevationMeters = 560.0)
        )
    )
    private val shading = RouteShading(
        hikeId = hike.id,
        routeRevision = TrailWalkRecord.routeRevision(hike.route),
        elevationRevision = RouteElevationRevision.of(hike.route),
        coloring = RouteColoring.DIFFICULTY,
        stretches = listOf(
            RouteShadeStretch(
                shade = RouteShade.EASY,
                coordinates = hike.route.map { it.coordinate },
                meters = 0.0..270.0
            )
        )
    )

    @Test
    fun takesTheMapsColorsForThisLineAndGivesThemUpWithTheMap() = runTest {
        val map = RouteShadingState()

        createViewModel(map).uiState.test {
            advanceUntilIdle()
            val plain = expectMostRecentItem()
            assertThat(plain.chartShading).isNull()
            assertThat(plain.shape).isEqualTo(RouteShape.of(hike.route))

            map.publish(shading)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().chartShading).isEqualTo(
                ElevationChartShading(
                    coloring = RouteColoring.DIFFICULTY,
                    shades = listOf(ElevationChartShade(meters = 0.0..270.0, shade = RouteShade.EASY))
                )
            )

            map.publish(null)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().chartShading).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun leavesColorsMeasuredAlongAnotherLine() = runTest {
        val others = listOf(
            shading.copy(hikeId = HikeId("other")),
            shading.copy(routeRevision = "before the edit"),
            shading.copy(elevationRevision = "before the heights")
        )
        for (other in others) {
            val map = RouteShadingState().apply { publish(other) }

            createViewModel(map).uiState.test {
                advanceUntilIdle()
                val state = expectMostRecentItem()
                assertThat(state.profile).isNotNull()
                assertThat(state.chartShading).isNull()
                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    private fun createViewModel(routeShadingState: RouteShadingState): HikeDetailViewModel = HikeDetailViewModel(
        savedState = SavedStateHandle(),
        rawHikeId = hike.id.value,
        photoPinWords = EnglishPhotoPinWords,
        keptTileStore = FakeKeptTileStore(),
        appReviewPrompt = FakeAppReviewPrompt(),
        hikeRepository = FakeHikeRepository(listOf(hike)),
        hikeLinks = FakeHikeLinkRepository(),
        userSettingsRepository = FakeUserSettingsRepository(),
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
        hikeCommonsPhotoSearch = FakeHikeCommonsPhotoSearch(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig(enableSimulatedLocation = true)),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        applicationScope = TestScope(mainDispatcherRule.testDispatcher),
        watchTrailSender = FakeWatchTrailSender(),
        routeShadingState = routeShadingState
    )
}
