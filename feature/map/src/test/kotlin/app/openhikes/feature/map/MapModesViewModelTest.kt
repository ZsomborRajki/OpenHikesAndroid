package app.openhikes.feature.map

import app.cash.turbine.test
import app.openhikes.core.common.offline.OfflineCountryManifestParser
import app.openhikes.core.map.MapBasemapCoordinator
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.model.FirstRunTip
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.TilePreviewFrame
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeMapNetworkPolicy
import app.openhikes.core.testing.android.FakeMapStylePreviewProvider
import app.openhikes.core.testing.android.FakeMapTileRefusals
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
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
    fun offersSixMapsSelectsEachAndTogglesHikingRoutes() = runTest {
        val settingsRepo = FakeUserSettingsRepository()
        val previewProvider = FakeMapStylePreviewProvider()
        val viewModel = MapModesViewModel(
            userSettingsRepository = settingsRepo,
            offlineCountryRepository = FakeOfflineCountryRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            previewProvider = previewProvider,
            basemapCoordinator = idleBasemapCoordinator(),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            val initial = expectMostRecentItem()
            assertThat(initial.selectedStyle).isEqualTo(MapStyleCatalog.openHikes)
            assertThat(initial.showsHikingRoutes).isTrue()
            assertThat(initial.styles.map { it.style }).isEqualTo(MapStyleCatalog.all)
            assertThat(initial.styles).hasSize(6)
            assertThat(previewProvider.requests.map { it.first }).containsExactly(MapStyleId.OSM_RASTER)
            assertThat(viewModel.previewFrame).isEqualTo(TilePreviewFrame.around(TilePreviewFrame.FALLBACK_COORDINATE))

            // An id no card offers is ignored.
            viewModel.onSelectStyle("stadia_outdoors")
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
    fun fallsBackToOpenHikesForAStoredStyleNoLongerOfferedAndFormatsInstalledCountries() = runTest {
        val austria = seededCountries.first { it.id == "AT" }
        val germany = seededCountries.first { it.id == "DE" }
        val installedMap = mapOf(
            "DE" to InstalledCountryRecord(country = germany, installedAtEpochMillis = 1L, hasDetail = false),
            "AT" to InstalledCountryRecord(country = austria, installedAtEpochMillis = 2L, hasDetail = true)
        )
        val settingsRepo = FakeUserSettingsRepository(
            initialSettings = UserSettings(mapStyleId = "stadia_outdoors")
        )
        val viewModel = MapModesViewModel(
            userSettingsRepository = settingsRepo,
            offlineCountryRepository = FakeOfflineCountryRepository(
                OfflineCountriesState(isPrepared = true, installed = installedMap)
            ),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            previewProvider = FakeMapStylePreviewProvider(),
            basemapCoordinator = idleBasemapCoordinator(),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertThat(state.selectedStyle).isEqualTo(MapStyleCatalog.openHikes)
            // Opening Map Modes writes nothing: the stored id stays until the hiker picks a map.
            assertThat(settingsRepo.currentSettings.mapStyleId).isEqualTo("stadia_outdoors")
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
    fun writeFailureSurfacesDismissibleBanner() = runTest {
        val settingsRepo = FakeUserSettingsRepository()
        val previewProvider = FakeMapStylePreviewProvider()
        val viewModel = MapModesViewModel(
            userSettingsRepository = settingsRepo,
            offlineCountryRepository = FakeOfflineCountryRepository(),
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            previewProvider = previewProvider,
            basemapCoordinator = idleBasemapCoordinator(),
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )

        viewModel.uiState.test {
            advanceUntilIdle()
            val initial = expectMostRecentItem()
            assertThat(initial.saveError).isFalse()
            assertThat(previewProvider.requests.map { it.first }).containsExactly(MapStyleId.OSM_RASTER)

            settingsRepo.nextWriteFailure = IOException("Disk full")
            viewModel.onSetShowsHikingRoutes(false)
            advanceUntilIdle()
            val firstFailure = expectMostRecentItem()
            assertThat(firstFailure.saveError).isTrue()

            // The same error of another try is a failure of its own, for TalkBack to read out again.
            settingsRepo.nextWriteFailure = IOException("Disk full")
            viewModel.onSetShowsHikingRoutes(false)
            advanceUntilIdle()
            val secondFailure = expectMostRecentItem()
            assertThat(secondFailure.saveError).isTrue()
            assertThat(secondFailure.saveFailureCount).isEqualTo(firstFailure.saveFailureCount + 1)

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
            previewProvider = FakeMapStylePreviewProvider(),
            basemapCoordinator = idleBasemapCoordinator(),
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
            tileRefusals = FakeMapTileRefusals(),
            scope = backgroundScope,
            defaultDispatcher = mainDispatcherRule.testDispatcher
        )
        val viewModel = MapModesViewModel(
            userSettingsRepository = settingsRepo,
            offlineCountryRepository = offlineRepo,
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            previewProvider = FakeMapStylePreviewProvider(),
            basemapCoordinator = basemap,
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
        tileRefusals = FakeMapTileRefusals(),
        scope = backgroundScope,
        defaultDispatcher = mainDispatcherRule.testDispatcher
    )
}
