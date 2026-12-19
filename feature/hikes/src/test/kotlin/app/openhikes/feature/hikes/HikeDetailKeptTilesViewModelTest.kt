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
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.RouteCoordinate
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

/** The map tiles *Auto-Save Tiles* kept around a hike, as its Hike Detail screen shows them. */
@OptIn(ExperimentalCoroutinesApi::class)
class HikeDetailKeptTilesViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val hike = Hike(
        id = HikeId("h1"),
        title = "Thumsee Loop",
        distanceMeters = 1500.0,
        dateEpochMillis = 20_000L,
        route = listOf(
            RouteCoordinate(47.7180, 12.8300, elevationMeters = 530.0, timestampEpochMillis = 0L),
            RouteCoordinate(47.7200, 12.8320, elevationMeters = 560.0, timestampEpochMillis = 600_000L)
        )
    )

    @Test
    fun aHikeWithNothingKeptAndTheSwitchOffShowsNoRow() = runTest {
        val viewModel = createViewModel()

        viewModel.uiState.test {
            advanceUntilIdle()
            val keptTiles = expectMostRecentItem().keptTiles
            assertThat(keptTiles.tileCount).isEqualTo(0)
            assertThat(keptTiles.isSaving).isFalse()
            assertThat(keptTiles.isShown).isFalse()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun showsWhatTheHikeKeepsAndSaysMoreIsBeingKeptOnlyOnAMapThatKeepsTiles() = runTest {
        val settings = FakeUserSettingsRepository().apply { setAutoSaveTilesEnabled(true) }
        val store = FakeKeptTileStore()
        store.keep(hike.id, tile(x = 8_784), ByteArray(4_096))
        store.keep(hike.id, tile(x = 8_785), ByteArray(2_048))
        store.keep(HikeId("other"), tile(x = 9_000), ByteArray(1_000))
        val viewModel = createViewModel(settings = settings, store = store)

        viewModel.uiState.test {
            advanceUntilIdle()
            val kept = expectMostRecentItem().keptTiles
            assertThat(kept.tileCount).isEqualTo(2)
            assertThat(kept.bytes).isEqualTo(6_144L)
            assertThat(kept.isSaving).isTrue()
            assertThat(kept.isAtCap).isFalse()

            settings.setMapStyleId(MapStyleId.OSM_RASTER)
            advanceUntilIdle()
            val onOsm = expectMostRecentItem().keptTiles
            assertThat(onOsm.isSaving).isFalse()
            assertThat(onOsm.isShown).isTrue()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun deletingTheHikesTilesReleasesOnlyThisHike() = runTest {
        val store = FakeKeptTileStore()
        val shared = tile(x = 8_784)
        store.keep(hike.id, shared, ByteArray(4_096))
        store.keep(HikeId("other"), shared, null)
        val viewModel = createViewModel(store = store)

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().keptTiles.tileCount).isEqualTo(1)

            viewModel.onOfflineAction(HikeOfflineAction.DeleteKeptTiles)
            advanceUntilIdle()

            assertThat(expectMostRecentItem().keptTiles.tileCount).isEqualTo(0)
            cancelAndIgnoreRemainingEvents()
        }
        assertThat(store.releasedHikes).containsExactly(hike.id)
        assertThat(store.read(shared)).isNotNull()
    }

    @Test
    fun aDeleteThatFailedSaysSoAndKeepsTheTilesShown() = runTest {
        val store = FakeKeptTileStore()
        store.keep(hike.id, tile(x = 8_784), ByteArray(4_096))
        store.failsReleases = true
        val viewModel = createViewModel(store = store)

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().actionError).isNull()

            viewModel.onOfflineAction(HikeOfflineAction.DeleteKeptTiles)
            advanceUntilIdle()

            val state = expectMostRecentItem()
            assertThat(state.actionError).isEqualTo(HikeDetailError.KEPT_TILES_DELETE_FAILED)
            assertThat(state.keptTiles.tileCount).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun tile(x: Int): KeptTileKey = KeptTileKey(KeptTileSource.OPENHIKES_BASEMAP, z = 14, x = x, y = 5_748)

    private fun createViewModel(
        settings: FakeUserSettingsRepository = FakeUserSettingsRepository(),
        store: FakeKeptTileStore = FakeKeptTileStore()
    ): HikeDetailViewModel = HikeDetailViewModel(
        rawHikeId = hike.id.value,
        photoPinWords = EnglishPhotoPinWords,
        keptTileStore = store,
        proEntitlementRepository = FakeProEntitlementRepository(),
        appReviewPrompt = FakeAppReviewPrompt(),
        hikeRepository = FakeHikeRepository(listOf(hike)),
        userSettingsRepository = settings,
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
        mapProviderKeys = MapProviderKeys.Empty,
        launchConfigHolder = LaunchConfigHolder(LaunchConfig(enableSimulatedLocation = true)),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        applicationScope = TestScope(mainDispatcherRule.testDispatcher),
        watchTrailSender = FakeWatchTrailSender()
    )
}
