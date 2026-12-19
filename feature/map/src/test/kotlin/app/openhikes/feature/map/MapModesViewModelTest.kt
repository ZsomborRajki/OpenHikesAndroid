package app.openhikes.feature.map

import app.cash.turbine.test
import app.openhikes.core.common.offline.OfflineCountryManifestParser
import app.openhikes.core.map.MapBasemapCoordinator
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.TilePreviewFrame
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeMapNetworkPolicy
import app.openhikes.core.testing.android.FakeMapStylePreviewProvider
import app.openhikes.core.testing.android.FakeMapTileRefusals
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeProEntitlementRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MapModesViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val seededCountries = OfflineCountryManifestParser
        .parseCatalog(TestFixtures.offlineCountriesSeedJson())
        .readableCountries

    @Test
    fun selectsUsableStylesTogglesHikingRoutesAndIgnoresKeylessCommercialStyles() = runTest {
        val settingsRepo = FakeUserSettingsRepository()
        val previewProvider = FakeMapStylePreviewProvider()
        val viewModel = MapModesViewModel(
            userSettingsRepository = settingsRepo,
            offlineCountryRepository = FakeOfflineCountryRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapProviderKeys = MapProviderKeys.Empty,
            previewProvider = previewProvider,
            basemapCoordinator = idleBasemapCoordinator(),
            // This hiker subscribes, so every style this build can draw can be chosen.
            proEntitlementRepository = FakeProEntitlementRepository(FakeProEntitlementRepository.subscribed()),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            val initial = expectMostRecentItem()
            assertThat(initial.selectedStyle).isEqualTo(MapStyleCatalog.openHikes)
            assertThat(initial.showsHikingRoutes).isTrue()
            assertThat(initial.hasMissingApiKeyStyles).isTrue()
            assertThat(initial.styles.first { it.style.id == MapStyleId.STADIA_OUTDOORS }.isUsable).isFalse()
            assertThat(previewProvider.requests.map { it.first }).containsExactly(MapStyleId.OSM_RASTER)
            assertThat(viewModel.previewFrame).isEqualTo(TilePreviewFrame.around(TilePreviewFrame.FALLBACK_COORDINATE))

            // Attempting to select an unusable key-gated style is ignored.
            viewModel.onSelectStyle(MapStyleId.STADIA_OUTDOORS)
            advanceUntilIdle()
            assertThat(settingsRepo.currentSettings.mapStyleId).isEqualTo(MapStyleId.OPENHIKES)

            // Selecting OpenHikes Dark, Terrain, Terrain Dark, and OpenFreeMap updates repository and UI state.
            viewModel.onSelectStyle(MapStyleId.OPENHIKES_DARK)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedStyle).isEqualTo(MapStyleCatalog.openHikesDark)

            viewModel.onSelectStyle(MapStyleId.OPENHIKES_TERRAIN)
            advanceUntilIdle()
            val terrainState = expectMostRecentItem()
            assertThat(terrainState.selectedStyle).isEqualTo(MapStyleCatalog.openHikesTerrain)
            assertThat(terrainState.attribution.credits.map { it.compactTitle }).contains("Copernicus")

            viewModel.onSelectStyle(MapStyleId.OPENHIKES_TERRAIN_DARK)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedStyle).isEqualTo(MapStyleCatalog.openHikesTerrainDark)

            viewModel.onSelectStyle(MapStyleId.OPENFREEMAP)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedStyle).isEqualTo(MapStyleCatalog.openFreeMap)
            assertThat(settingsRepo.currentSettings.mapStyleId).isEqualTo(MapStyleId.OPENFREEMAP)

            // Turning off Hiking Routes persists cleanly.
            viewModel.onSetShowsHikingRoutes(false)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().showsHikingRoutes).isFalse()
            assertThat(settingsRepo.currentSettings.showsHikingRoutes).isFalse()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun fallsBackToOpenHikesForUnusableStoredStyleAndFormatsInstalledCountries() = runTest {
        val austria = seededCountries.first { it.id == "AT" }
        val germany = seededCountries.first { it.id == "DE" }
        val installedMap = mapOf(
            "DE" to InstalledCountryRecord(country = germany, installedAtEpochMillis = 1L, hasDetail = false),
            "AT" to InstalledCountryRecord(country = austria, installedAtEpochMillis = 2L, hasDetail = true)
        )
        val settingsRepo = FakeUserSettingsRepository(
            initialSettings = UserSettings(mapStyleId = MapStyleId.STADIA_OUTDOORS)
        )
        val viewModel = MapModesViewModel(
            userSettingsRepository = settingsRepo,
            offlineCountryRepository = FakeOfflineCountryRepository(
                OfflineCountriesState(isPrepared = true, installed = installedMap)
            ),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapProviderKeys = MapProviderKeys.Empty,
            previewProvider = FakeMapStylePreviewProvider(),
            basemapCoordinator = idleBasemapCoordinator(),
            proEntitlementRepository = FakeProEntitlementRepository(),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertThat(state.selectedStyle).isEqualTo(MapStyleCatalog.openHikes)
            // Stored preference is never silently overwritten when a key is absent.
            assertThat(settingsRepo.currentSettings.mapStyleId).isEqualTo(MapStyleId.STADIA_OUTDOORS)
            assertThat(state.installedCountryNames).containsExactly("Austria", "Germany").inOrder()
            assertThat(state.installedByteCount).isEqualTo(
                installedMap.values.sumOf { it.byteCount }
            )
            assertThat(viewModel.previewFrame).isEqualTo(
                TilePreviewFrame.around(TilePreviewFrame.FALLBACK_COORDINATE)
            )

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun keysUnlockCommercialStylesAndWriteFailureSurfacesDismissibleBanner() = runTest {
        val settingsRepo = FakeUserSettingsRepository()
        val previewProvider = FakeMapStylePreviewProvider()
        val keys = MapProviderKeys(stadiaApiKey = "s-key", thunderforestApiKey = "t-key")
        val viewModel = MapModesViewModel(
            userSettingsRepository = settingsRepo,
            offlineCountryRepository = FakeOfflineCountryRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapProviderKeys = keys,
            previewProvider = previewProvider,
            basemapCoordinator = idleBasemapCoordinator(),
            // This hiker subscribes, so every style this build can draw can be chosen.
            proEntitlementRepository = FakeProEntitlementRepository(FakeProEntitlementRepository.subscribed()),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            val initial = expectMostRecentItem()
            assertThat(initial.hasMissingApiKeyStyles).isFalse()
            assertThat(initial.styles.all { it.isUsable }).isTrue()
            assertThat(previewProvider.requests.map { it.first }).containsExactly(
                MapStyleId.OSM_RASTER,
                MapStyleId.STADIA_OUTDOORS,
                MapStyleId.STAMEN_TERRAIN,
                MapStyleId.THUNDERFOREST_OUTDOORS
            )

            viewModel.onSelectStyle(MapStyleId.STADIA_OUTDOORS)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedStyle).isEqualTo(MapStyleCatalog.stadiaOutdoors)

            settingsRepo.nextWriteFailure = IOException("Disk full")
            viewModel.onSetShowsHikingRoutes(false)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().saveError).isTrue()

            viewModel.onDismissSaveError()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().saveError).isFalse()

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun offlineMapsTipShowsWhenDueAndRetiresOnDismissOrOpen() = runTest {
        val tipsRepo = FakeFirstRunTipsRepository(initialEnabled = true)
        val viewModel = MapModesViewModel(
            userSettingsRepository = FakeUserSettingsRepository(),
            offlineCountryRepository = FakeOfflineCountryRepository(),
            firstRunTipsRepository = tipsRepo,
            mapProviderKeys = MapProviderKeys.Empty,
            previewProvider = FakeMapStylePreviewProvider(),
            basemapCoordinator = idleBasemapCoordinator(),
            proEntitlementRepository = FakeProEntitlementRepository(),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().showOfflineMapsTip).isTrue()

            viewModel.onOfflineMapsOpened()
            advanceUntilIdle()
            assertThat(expectMostRecentItem().showOfflineMapsTip).isFalse()
            assertThat(tipsRepo.usedTips).containsExactly(FirstRunTip.OFFLINE_MAPS)

            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun explainsWhenTheDownloadedMapStandsInForTheSelectedStyleUntilItCanLoad() = runTest {
        val germany = seededCountries.first { it.id == "DE" }
        val settingsRepo = FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.OPENFREEMAP))
        val offlineRepo = FakeOfflineCountryRepository(
            OfflineCountriesState(
                isPrepared = true,
                installed = mapOf("DE" to InstalledCountryRecord(germany, installedAtEpochMillis = 1L))
            )
        )
        val network = FakeMapNetworkPolicy(allowsRequests = false)
        val camera = MapCameraTracker().apply {
            update(MapCameraState(center = GeoCoordinate(latitude = 50.11, longitude = 8.68), zoom = 10.0))
        }
        val basemap = MapBasemapCoordinator(
            userSettingsRepository = settingsRepo,
            offlineCountryRepository = offlineRepo,
            mapNetworkPolicy = network,
            mapCameraTracker = camera,
            keptTiles = FakeKeptTileStore(),
            mapProviderKeys = MapProviderKeys.Empty,
            proEntitlementRepository = FakeProEntitlementRepository(),
            tileRefusals = FakeMapTileRefusals(),
            scope = backgroundScope,
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
        val viewModel = MapModesViewModel(
            userSettingsRepository = settingsRepo,
            offlineCountryRepository = offlineRepo,
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            mapProviderKeys = MapProviderKeys.Empty,
            previewProvider = FakeMapStylePreviewProvider(),
            basemapCoordinator = basemap,
            proEntitlementRepository = FakeProEntitlementRepository(),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )

        viewModel.uiState.test {
            settle()
            // Offered on the map, not yet taken: Map Modes says nothing.
            assertThat(expectMostRecentItem().showsDownloadedMapInstead).isFalse()

            basemap.useDownloadedMap(MapStyleId.OPENFREEMAP)
            settle()
            val standingIn = expectMostRecentItem()
            assertThat(standingIn.showsDownloadedMapInstead).isTrue()
            // The hiker's choice stays selected and saved.
            assertThat(standingIn.selectedStyle).isEqualTo(MapStyleCatalog.openFreeMap)
            assertThat(settingsRepo.currentSettings.mapStyleId).isEqualTo(MapStyleId.OPENFREEMAP)

            // The note stays until the connection has held, then goes with the stand-in.
            network.allowsInteractiveMapRequests.value = true
            settle()
            advanceTimeBy(MapBasemapCoordinator.RETURN_HOLD_MILLIS + 1)
            runCurrent()
            assertThat(expectMostRecentItem().showsDownloadedMapInstead).isFalse()

            cancelAndIgnoreRemainingEvents()
        }
    }

    // The coordinator shares its decision from the background scope, which advanceUntilIdle leaves alone.
    // Coverage also waits for the camera to rest, on the same virtual clock.
    private fun TestScope.settle() {
        advanceUntilIdle()
        advanceTimeBy(MapBasemapCoordinator.COVERAGE_SETTLE_MILLIS + 1)
        runCurrent()
    }

    private fun TestScope.idleBasemapCoordinator(): MapBasemapCoordinator = MapBasemapCoordinator(
        userSettingsRepository = FakeUserSettingsRepository(),
        offlineCountryRepository = FakeOfflineCountryRepository(),
        mapNetworkPolicy = FakeMapNetworkPolicy(),
        mapCameraTracker = MapCameraTracker(),
        keptTiles = FakeKeptTileStore(),
        mapProviderKeys = MapProviderKeys.Empty,
        proEntitlementRepository = FakeProEntitlementRepository(),
        tileRefusals = FakeMapTileRefusals(),
        scope = backgroundScope,
        defaultDispatcher = mainDispatcherRule.testDispatcher
    )
}
