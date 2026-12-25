package app.openhikes.feature.hikes

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapClaim
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.Hike
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.RouteCoordinate
import app.openhikes.core.model.TrailPlaceSymbol
import app.openhikes.core.model.TrailPoint
import app.openhikes.core.model.UserSettings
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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/**
 * Hike Detail claims the map's long press as soon as the screen opens, before the hike's places and
 * the place-pin setting have been read, so a press made meanwhile still opens Add Place.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class HikeDetailPlacesClaimViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun longPressWhileSettingsAreStillReadingIsKeptAndPinsFollowOnceRead() = runTest {
        val hike = sampleHikeWithPlace()
        val heldSettings = MutableSharedFlow<UserSettings>(replay = 1)
        val placesOverlay = TrailPlacesOverlayState()
        val viewModel = createViewModel(
            hike = hike,
            settings = FakeUserSettingsRepository(settingsFlowOverride = heldSettings),
            placesOverlay = placesOverlay
        )
        val routeKey = HikeDetailRoute(hike.id)

        viewModel.uiState.test {
            awaitItem()
            advanceUntilIdle()

            // The settings have not been read yet, but the map already takes a long press here.
            val early = checkNotNull(placesOverlay.claimFor(routeKey))
            assertThat(early.overlay.allowLongPressDrop).isTrue()
            assertThat(early.overlay.pins).isEmpty()
            val dropped = GeoCoordinate(47.72111, 12.83222)
            checkNotNull(early.handler).onLongPressMap(dropped)

            heldSettings.emit(UserSettings())
            advanceUntilIdle()

            assertThat(expectMostRecentItem().pendingAddPlaceCoordinate).isEqualTo(dropped)
            val loaded = checkNotNull(placesOverlay.claimFor(routeKey))
            assertThat(loaded.overlay.pins.map { it.id }).containsExactly("spring")
            // An unnamed place stays unnamed here: the map names it by its kind, in the phone's language.
            assertThat(loaded.overlay.pins.single().name).isEmpty()
            assertThat(loaded.overlay.pins.single().symbol).isEqualTo(TrailPlaceSymbol.WATER)
            assertThat(loaded.overlay.allowLongPressDrop).isTrue()
            assertThat(loaded.handler).isSameInstanceAs(early.handler)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun earlyClaimNeverTakesTheMapFromADeeperScreen() = runTest {
        val hike = sampleHikeWithPlace()
        val coordinator = MapClaimCoordinator()
        val deeperKey = "deeper-screen"
        coordinator.syncBackStack(listOf(HikeDetailRoute(hike.id), deeperKey))
        coordinator.registerClaim(MapClaim(routeKey = deeperKey, depth = 1))
        val placesOverlay = TrailPlacesOverlayState()

        createViewModel(
            hike = hike,
            settings = FakeUserSettingsRepository(settingsFlowOverride = MutableSharedFlow(replay = 1)),
            placesOverlay = placesOverlay,
            coordinator = coordinator
        )
        advanceUntilIdle()

        assertThat(coordinator.activeClaim.value?.routeKey).isEqualTo(deeperKey)
        assertThat(placesOverlay.claimFor(coordinator.activeClaim.value?.routeKey)).isNull()
    }

    private fun createViewModel(
        hike: Hike,
        settings: FakeUserSettingsRepository,
        placesOverlay: TrailPlacesOverlayState,
        coordinator: MapClaimCoordinator = MapClaimCoordinator()
    ): HikeDetailViewModel = HikeDetailViewModel(
        savedState = SavedStateHandle(),
        rawHikeId = hike.id.value,
        photoPinWords = EnglishPhotoPinWords,
        appReviewPrompt = FakeAppReviewPrompt(),
        keptTileStore = FakeKeptTileStore(),
        hikeRepository = FakeHikeRepository(listOf(hike)),
        userSettingsRepository = settings,
        offlineCountryRepository = FakeOfflineCountryRepository(),
        trailWalkController = FakeTrailWalkController(),
        recordingController = FakeRecordingController(),
        mapClaimCoordinator = coordinator,
        routeHighlightState = RouteHighlightState(),
        trailPlacesOverlayState = placesOverlay,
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
        hikeLinks = FakeHikeLinkRepository(),
        watchTrailSender = FakeWatchTrailSender()
    )

    private fun sampleHikeWithPlace(): Hike {
        val id = HikeId("h1")
        return Hike(
            id = id,
            title = "Thumsee Loop",
            distanceMeters = 1500.0,
            dateEpochMillis = 20_000L,
            route = listOf(
                RouteCoordinate(47.7180, 12.8300, elevationMeters = 530.0, timestampEpochMillis = 0L),
                RouteCoordinate(47.7200, 12.8320, elevationMeters = 560.0, timestampEpochMillis = 600_000L)
            ),
            places = listOf(
                TrailPoint(id = "spring", hikeId = id, coordinate = GeoCoordinate(47.7190, 12.8310), symbol = "Water")
            )
        )
    }
}
