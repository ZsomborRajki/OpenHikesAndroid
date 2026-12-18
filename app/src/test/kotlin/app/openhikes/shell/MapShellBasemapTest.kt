package app.openhikes.shell

import app.openhikes.core.common.LaunchConfig
import app.openhikes.core.common.LaunchConfigHolder
import app.openhikes.core.map.AddPlaceRequestRelay
import app.openhikes.core.map.MapBasemapCoordinator
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.map.MapClaimCoordinator
import app.openhikes.core.map.PhotoCaptureController
import app.openhikes.core.map.RouteEditOverlayState
import app.openhikes.core.map.RouteHighlightState
import app.openhikes.core.map.TrailDraftOverlayState
import app.openhikes.core.map.TrailPhotosOverlayState
import app.openhikes.core.map.TrailPlacesOverlayState
import app.openhikes.core.map.WalkOverlayState
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.HikeId
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.KeptTileKey
import app.openhikes.core.model.KeptTileSource
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapBasemapNotice
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineHoldingsState
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.FakeAppReviewPrompt
import app.openhikes.core.testing.FakeTrailGraphProvider
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.TestClock
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeHikeRepository
import app.openhikes.core.testing.android.FakeHikerPositionFeed
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeLocationFeed
import app.openhikes.core.testing.android.FakeMapNetworkPolicy
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeRecordingController
import app.openhikes.core.testing.android.FakeTrailWalkController
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.testing.android.FakeWeatherRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MapShellBasemapTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val germany = OfflineCountry(
        id = "DE",
        build = "20261201",
        schema = 4,
        bounds = OfflineBounds(west = 5.8, south = 47.2, east = 15.1, north = 55.1)
    )
    private val installedGermany = OfflineCountriesState(
        isPrepared = true,
        installed = mapOf("DE" to InstalledCountryRecord(germany, installedAtEpochMillis = 1L))
    )

    @Test
    fun coldOfflineLibertyOffersTheDownloadedMapAndCreditsTheMapActuallyDrawn() = runTest {
        val network = FakeMapNetworkPolicy(allowsRequests = false)
        val camera = MapCameraTracker()
        val settings = FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.OPENFREEMAP))
        val shell = shellViewModel(settings, FakeOfflineCountryRepository(installedGermany), network, camera)
        collectChrome(shell, FRANKFURT)

        assertThat(shell.basemapNotice.value).isEqualTo(MapBasemapNotice.OfferDownloadedMap(MapStyleId.OPENFREEMAP))
        assertThat(shell.chromeUiState.value.overlayState.mapStyleId).isEqualTo(MapStyleId.OPENFREEMAP)

        shell.onUseDownloadedMap()
        settle()
        val overlay = shell.chromeUiState.value.overlayState
        assertThat(overlay.mapStyleId).isEqualTo(MapStyleId.OPENHIKES)
        assertThat(
            overlay.attribution
        ).isEqualTo(MapAttribution.forStyle(MapStyleId.OPENHIKES, overlay.showsHikingRoutes))
        assertThat(shell.basemapNotice.value).isNull()
        assertThat(settings.currentSettings.mapStyleId).isEqualTo(MapStyleId.OPENFREEMAP)

        // A signal that flickers back for a few seconds keeps the downloaded map on screen.
        network.allowsInteractiveMapRequests.value = true
        settle()
        advanceTimeBy(MapBasemapCoordinator.RETURN_HOLD_MILLIS / 2)
        runCurrent()
        assertThat(shell.chromeUiState.value.overlayState.mapStyleId).isEqualTo(MapStyleId.OPENHIKES)
        network.allowsInteractiveMapRequests.value = false
        settle()
        assertThat(shell.chromeUiState.value.overlayState.mapStyleId).isEqualTo(MapStyleId.OPENHIKES)
        assertThat(shell.basemapNotice.value).isNull()

        // The connection comes back and holds: the chosen map returns with its own credits, unasked.
        network.allowsInteractiveMapRequests.value = true
        settle()
        advanceTimeBy(MapBasemapCoordinator.RETURN_HOLD_MILLIS + 1)
        runCurrent()
        val restored = shell.chromeUiState.value.overlayState
        assertThat(restored.mapStyleId).isEqualTo(MapStyleId.OPENFREEMAP)
        assertThat(restored.attribution)
            .isEqualTo(MapAttribution.forStyle(MapStyleId.OPENFREEMAP, restored.showsHikingRoutes))
        assertThat(shell.basemapNotice.value).isNull()
    }

    @Test
    fun aWarmStyleOutsideTheDownloadOrWithNoDownloadShowsNoNotice() = runTest {
        val camera = MapCameraTracker()
        val settings = FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.OPENFREEMAP))
        val coordinatorFactory = { offline: FakeOfflineCountryRepository ->
            basemapCoordinator(settings, offline, FakeMapNetworkPolicy(allowsRequests = false), camera)
        }

        val warm = coordinatorFactory(FakeOfflineCountryRepository(installedGermany))
        warm.onRemoteStyleDrawn(MapStyleId.OPENFREEMAP)
        val warmShell = shellViewModel(settings, camera = camera, coordinator = warm)
        collectChrome(warmShell, FRANKFURT)
        assertThat(warmShell.basemapNotice.value).isNull()
        assertThat(warmShell.chromeUiState.value.overlayState.mapStyleId).isEqualTo(MapStyleId.OPENFREEMAP)

        val nothingDownloaded = shellViewModel(
            settings,
            camera = camera,
            coordinator = coordinatorFactory(FakeOfflineCountryRepository())
        )
        collectChrome(nothingDownloaded, FRANKFURT)
        assertThat(nothingDownloaded.basemapNotice.value).isNull()

        val elsewhere = shellViewModel(
            settings,
            camera = camera,
            coordinator = coordinatorFactory(FakeOfflineCountryRepository(installedGermany))
        )
        collectChrome(elsewhere, MADRID)
        assertThat(elsewhere.basemapNotice.value).isNull()
    }

    @Test
    fun aKeptMapOffersTheDownloadOnlyWhereItKeptNothing() = runTest {
        val camera = MapCameraTracker()
        val keptTiles = FakeKeptTileStore()
        val ridge = KeptTileKey.containing(KeptTileSource.THUNDERFOREST_OUTDOORS, z = 12, coordinate = FRANKFURT)
        keptTiles.keep(HikeId("taunus"), ridge, ByteArray(1_024))
        val coordinator = basemapCoordinator(
            FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.THUNDERFOREST_OUTDOORS)),
            FakeOfflineCountryRepository(installedGermany),
            FakeMapNetworkPolicy(allowsRequests = false),
            camera,
            keptTiles,
            MapProviderKeys(thunderforestApiKey = "test-key")
        )
        coordinator.onKeptStylesChanged(setOf(MapStyleId.THUNDERFOREST_OUTDOORS))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { coordinator.decision.collect {} }

        // Over the kept tiles the chosen map draws them, unasked.
        camera.update(MapCameraState(center = FRANKFURT, zoom = 12.0))
        settle()
        assertThat(coordinator.decision.value.notice).isNull()
        assertThat(coordinator.decision.value.displayedStyleId).isEqualTo(MapStyleId.THUNDERFOREST_OUTDOORS)

        // Elsewhere in the download it kept nothing, so the downloaded map is offered.
        camera.update(MapCameraState(center = MUNICH, zoom = 12.0))
        settle()
        assertThat(coordinator.decision.value.notice)
            .isEqualTo(MapBasemapNotice.OfferDownloadedMap(MapStyleId.THUNDERFOREST_OUTDOORS))

        // Zoomed far out over the kept tiles, they are too fine to stand for the map.
        camera.update(MapCameraState(center = FRANKFURT, zoom = 6.0))
        settle()
        assertThat(coordinator.decision.value.notice)
            .isEqualTo(MapBasemapNotice.OfferDownloadedMap(MapStyleId.THUNDERFOREST_OUTDOORS))
    }

    @Test
    fun anUnreadableDownloadListIsExplainedOfflineAndGoesAwayOnceRead() = runTest {
        val offline = FakeOfflineCountryRepository(
            OfflineCountriesState(isAvailable = false, holdings = OfflineHoldingsState.UNREADABLE)
        )
        val shell = shellViewModel(
            FakeUserSettingsRepository(),
            offline,
            FakeMapNetworkPolicy(allowsRequests = false),
            MapCameraTracker()
        )
        collectChrome(shell, FRANKFURT)
        assertThat(shell.basemapNotice.value).isEqualTo(MapBasemapNotice.DownloadsUnreadable)

        offline.setState(installedGermany)
        settle()
        assertThat(shell.basemapNotice.value).isNull()
    }

    // The coordinator shares its decision from the background scope, which advanceUntilIdle leaves alone.
    // Coverage waits for the camera to rest, on the same virtual clock.
    private fun TestScope.settle() {
        advanceUntilIdle()
        advanceTimeBy(MapBasemapCoordinator.COVERAGE_SETTLE_MILLIS + 1)
        runCurrent()
    }

    /** Starts collecting as the map does, with the camera where the map reports it. */
    private fun TestScope.collectChrome(shell: MapShellViewModel, center: GeoCoordinate) {
        settle()
        shell.onCameraChanged(MapCameraState(center = center, zoom = 10.0))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { shell.chromeUiState.collect {} }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { shell.basemapNotice.collect {} }
        settle()
    }

    private fun TestScope.basemapCoordinator(
        settings: FakeUserSettingsRepository,
        offline: FakeOfflineCountryRepository,
        network: FakeMapNetworkPolicy,
        camera: MapCameraTracker,
        keptTiles: FakeKeptTileStore = FakeKeptTileStore(),
        keys: MapProviderKeys = MapProviderKeys.Empty
    ): MapBasemapCoordinator = MapBasemapCoordinator(
        userSettingsRepository = settings,
        offlineCountryRepository = offline,
        mapNetworkPolicy = network,
        mapCameraTracker = camera,
        keptTiles = keptTiles,
        mapProviderKeys = keys,
        scope = backgroundScope,
        defaultDispatcher = mainDispatcherRule.testDispatcher
    )

    private fun TestScope.shellViewModel(
        settings: FakeUserSettingsRepository,
        offline: FakeOfflineCountryRepository = FakeOfflineCountryRepository(),
        network: FakeMapNetworkPolicy = FakeMapNetworkPolicy(),
        camera: MapCameraTracker = MapCameraTracker(),
        coordinator: MapBasemapCoordinator = basemapCoordinator(settings, offline, network, camera)
    ): MapShellViewModel = MapShellViewModel(
        userSettingsRepository = settings,
        hikeRepository = FakeHikeRepository(),
        offlineCountryRepository = offline,
        firstRunTipsRepository = FakeFirstRunTipsRepository(),
        mapClaimCoordinator = MapClaimCoordinator(),
        recordingController = FakeRecordingController(),
        trailWalkController = FakeTrailWalkController(),
        routeHighlightState = RouteHighlightState(),
        walkOverlayState = WalkOverlayState(),
        routeEditOverlayState = RouteEditOverlayState(),
        trailDraftOverlayState = TrailDraftOverlayState(),
        mapCameraTracker = camera,
        trailPlacesOverlayState = TrailPlacesOverlayState(),
        trailPhotosOverlayState = TrailPhotosOverlayState(),
        communityOverlayState = app.openhikes.core.map.CommunityOverlayState(),
        photoCaptureController = PhotoCaptureController(),
        addPlaceRequestRelay = AddPlaceRequestRelay(),
        trailGraphProvider = FakeTrailGraphProvider(isAvailable = false),
        mapProviderKeys = MapProviderKeys.Empty,
        weatherRepository = FakeWeatherRepository(),
        locationFeed = FakeLocationFeed(),
        hikerPositionFeed = FakeHikerPositionFeed(),
        clock = TestClock(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        appReviewPrompt = FakeAppReviewPrompt(),
        basemapCoordinator = coordinator
    )

    private companion object {
        val FRANKFURT = GeoCoordinate(latitude = 50.11, longitude = 8.68)
        val MADRID = GeoCoordinate(latitude = 40.42, longitude = -3.70)
        val MUNICH = GeoCoordinate(latitude = 48.14, longitude = 11.58)
    }
}
