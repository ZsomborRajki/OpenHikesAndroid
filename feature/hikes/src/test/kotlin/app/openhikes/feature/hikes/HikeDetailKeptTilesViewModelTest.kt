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
import app.openhikes.core.model.KeptTileQuota
import app.openhikes.core.model.KeptTileRoom
import app.openhikes.core.model.KeptTileShortfall
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.ProEntitlement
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

    @Test
    fun aHikeTheFullAllowanceRefusedSaysPartOfItsMapIsMissingAndOneKeptBeforeSaysNothing() = runTest {
        val settings = FakeUserSettingsRepository().apply {
            setAutoSaveTilesEnabled(true)
            setMapStyleId(MapStyleId.STADIA_OUTDOORS)
        }
        val store = FakeKeptTileStore(quotaLimit = { 2L * TILE_BYTES })
        store.keep(HikeId("other"), stadia(x = 1), ByteArray(TILE_BYTES))
        store.keep(HikeId("other"), stadia(x = 2), ByteArray(TILE_BYTES))
        store.keep(hike.id, stadia(x = 3), ByteArray(TILE_BYTES))
        val refused = createViewModel(settings = settings, store = store, keys = STADIA_KEYS, entitlement = entitled())
        val complete = createViewModel(
            settings = settings,
            store = store,
            keys = STADIA_KEYS,
            entitlement = entitled(),
            hikeId = HikeId("other")
        )

        refused.uiState.test {
            advanceUntilIdle()
            val kept = expectMostRecentItem().keptTiles
            assertThat(kept.shortfall).isEqualTo(
                KeptTileShortfall(KeptTileQuota.STADIA, tileCount = 1, room = KeptTileRoom.NONE)
            )
            // The map shown is Stadia's, so what this hike misses is not being saved.
            assertThat(kept.savingQuota).isEqualTo(KeptTileQuota.STADIA)
            assertThat(kept.isShown).isTrue()

            // On the OpenHikes map, tiles go on being saved under no allowance while Stadia's has no room.
            settings.setMapStyleId(MapStyleId.OPENHIKES)
            advanceUntilIdle()
            val onOpenHikes = expectMostRecentItem().keptTiles
            assertThat(onOpenHikes.isSaving).isTrue()
            assertThat(onOpenHikes.savingQuota).isNull()
            assertThat(onOpenHikes.shortfall?.room).isEqualTo(KeptTileRoom.NONE)
            cancelAndIgnoreRemainingEvents()
        }
        complete.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().keptTiles.shortfall).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun freeingRoomSaysThereIsRoomAgainAndKeepingTheTileEndsTheNotice() = runTest {
        val store = FakeKeptTileStore(quotaLimit = { TILE_BYTES.toLong() })
        store.keep(HikeId("other"), stadia(x = 1), ByteArray(TILE_BYTES))
        store.keep(hike.id, stadia(x = 2), ByteArray(TILE_BYTES))
        val viewModel = createViewModel(store = store, keys = STADIA_KEYS, entitlement = entitled())

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().keptTiles.shortfall?.room).isEqualTo(KeptTileRoom.NONE)

            store.releaseHike(HikeId("other"))
            advanceUntilIdle()
            val roomAgain = expectMostRecentItem().keptTiles.shortfall
            assertThat(roomAgain?.room).isEqualTo(KeptTileRoom.ALL)
            assertThat(roomAgain?.roomSources).containsExactly(KeptTileSource.STADIA_OUTDOORS)

            store.keep(hike.id, stadia(x = 2), ByteArray(TILE_BYTES))
            advanceUntilIdle()
            val kept = expectMostRecentItem().keptTiles
            assertThat(kept.shortfall).isNull()
            assertThat(kept.tileCount).isEqualTo(1)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aMapTheHikerCannotUseNowSaysNothingOfWhatItMisses() = runTest {
        val store = FakeKeptTileStore(quotaLimit = { TILE_BYTES.toLong() })
        store.keep(HikeId("other"), stadia(x = 1), ByteArray(TILE_BYTES))
        store.keep(hike.id, stadia(x = 2), ByteArray(TILE_BYTES))
        val pro = FakeProEntitlementRepository()
        val lapsed = createViewModel(store = store, keys = STADIA_KEYS, entitlement = pro)
        val keyless = createViewModel(store = store, keys = MapProviderKeys.Empty, entitlement = entitled())

        lapsed.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().keptTiles.shortfall).isNull()

            pro.setEntitlement(ProEntitlement.ENTITLED)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().keptTiles.shortfall).isNotNull()
            cancelAndIgnoreRemainingEvents()
        }
        keyless.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().keptTiles.shortfall).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun tile(x: Int): KeptTileKey = KeptTileKey(KeptTileSource.OPENHIKES_BASEMAP, z = 14, x = x, y = 5_748)

    private fun stadia(x: Int): KeptTileKey = KeptTileKey(KeptTileSource.STADIA_OUTDOORS, z = 15, x = x, y = 11_496)

    private fun entitled() = FakeProEntitlementRepository().apply { setEntitlement(ProEntitlement.ENTITLED) }

    private fun createViewModel(
        settings: FakeUserSettingsRepository = FakeUserSettingsRepository(),
        store: FakeKeptTileStore = FakeKeptTileStore(),
        keys: MapProviderKeys = MapProviderKeys.Empty,
        entitlement: FakeProEntitlementRepository = FakeProEntitlementRepository(),
        hikeId: HikeId = hike.id
    ): HikeDetailViewModel = HikeDetailViewModel(
        rawHikeId = hikeId.value,
        photoPinWords = EnglishPhotoPinWords,
        keptTileStore = store,
        proEntitlementRepository = entitlement,
        appReviewPrompt = FakeAppReviewPrompt(),
        hikeRepository = FakeHikeRepository(listOf(hike, hike.copy(id = HikeId("other"), title = "Ridge"))),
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
        mapProviderKeys = keys,
        launchConfigHolder = LaunchConfigHolder(LaunchConfig(enableSimulatedLocation = true)),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        applicationScope = TestScope(mainDispatcherRule.testDispatcher),
        watchTrailSender = FakeWatchTrailSender()
    )

    private companion object {
        const val TILE_BYTES = 4_096
        val STADIA_KEYS = MapProviderKeys(stadiaApiKey = "demo-key")
    }
}
