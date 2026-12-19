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
import app.openhikes.core.model.MapChrome
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountriesState
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineHoldingsState
import app.openhikes.core.model.ProEntitlement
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
import app.openhikes.core.testing.android.FakeMapTileRefusals
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeProEntitlementRepository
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
            FakeProEntitlementRepository(FakeProEntitlementRepository.subscribed()),
            MapProviderKeys(thunderforestApiKey = "test-key"),
            keptTiles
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
    fun aProStyleDrawsTheFreeMapWhileProIsLapsedAndComesBackWithPro() = runTest {
        val settings = FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.OPENHIKES_DARK))
        val pro = FakeProEntitlementRepository(FakeProEntitlementRepository.subscribed())
        val camera = MapCameraTracker()
        val shell = shellViewModel(
            settings,
            camera = camera,
            coordinator = basemapCoordinator(
                settings,
                FakeOfflineCountryRepository(),
                FakeMapNetworkPolicy(),
                camera,
                pro
            ),
            pro = pro
        )
        collectChrome(shell, FRANKFURT)
        assertThat(shell.chromeUiState.value.overlayState.mapStyleId).isEqualTo(MapStyleId.OPENHIKES_DARK)

        pro.setEntitlement(ProEntitlement.NOT_ENTITLED)
        settle()
        val lapsed = shell.chromeUiState.value.overlayState
        assertThat(lapsed.mapStyleId).isEqualTo(MapStyleId.OPENHIKES)
        assertThat(lapsed.attribution)
            .isEqualTo(MapAttribution.forStyle(MapStyleId.OPENHIKES, lapsed.showsHikingRoutes))
        assertThat(settings.currentSettings.mapStyleId).isEqualTo(MapStyleId.OPENHIKES_DARK)

        pro.setEntitlement(ProEntitlement.ENTITLED)
        settle()
        assertThat(shell.chromeUiState.value.overlayState.mapStyleId).isEqualTo(MapStyleId.OPENHIKES_DARK)
    }

    @Test
    fun keysWithoutProNeverHandTheMapAKeyedStyle() = runTest {
        for (styleId in KEYED_PRO_STYLES) {
            val drawn = drawnStyleIds(styleId, BOTH_KEYS, FakeProEntitlementRepository())
            assertThat(drawn).containsExactly(MapStyleId.OPENHIKES)
            assertThat(drawn.flatMap { keyedUrls(it, BOTH_KEYS) }).isEmpty()
        }
    }

    @Test
    fun proWithoutKeysAndNeitherNeverHandTheMapAKeyedStyle() = runTest {
        for (styleId in KEYED_PRO_STYLES) {
            for (status in listOf(
                FakeProEntitlementRepository.subscribed(),
                FakeProEntitlementRepository.notSubscribed()
            )) {
                val drawn = drawnStyleIds(styleId, MapProviderKeys.Empty, FakeProEntitlementRepository(status))
                assertThat(drawn).containsExactly(MapStyleId.OPENHIKES)
            }
        }
    }

    @Test
    fun aKeyedStyleStopsDrawingAsSoonAsPlaySaysNo() = runTest {
        // Until Play answers on a launch with no "no" remembered, a subscriber's choice draws; the
        // answer "no" takes the keyed map away, and nothing keyed is handed over after it.
        val pro =
            FakeProEntitlementRepository(
                FakeProEntitlementRepository.notSubscribed().copy(entitlement = ProEntitlement.UNKNOWN)
            )
        val settings = FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.STADIA_OUTDOORS))
        val camera = MapCameraTracker()
        val shell = shellViewModel(
            settings,
            camera = camera,
            coordinator = basemapCoordinator(
                settings,
                FakeOfflineCountryRepository(),
                FakeMapNetworkPolicy(),
                camera,
                pro,
                BOTH_KEYS
            ),
            pro = pro,
            keys = BOTH_KEYS
        )
        collectChrome(shell, FRANKFURT)
        assertThat(shell.chromeUiState.value.overlayState.mapStyleId).isEqualTo(MapStyleId.STADIA_OUTDOORS)

        val drawn = mutableListOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            shell.chromeUiState.collect { drawn += it.overlayState.mapStyleId }
        }
        pro.setEntitlement(ProEntitlement.NOT_ENTITLED)
        settle()

        val afterNo = drawn.drop(drawn.indexOf(MapStyleId.OPENHIKES))
        assertThat(drawn.first()).isEqualTo(MapStyleId.STADIA_OUTDOORS)
        assertThat(afterNo.toSet()).containsExactly(MapStyleId.OPENHIKES)
        assertThat(settings.currentSettings.mapStyleId).isEqualTo(MapStyleId.STADIA_OUTDOORS)
    }

    @Test
    fun aSubscriberWithKeysDrawsTheKeyedStyle() = runTest {
        val drawn = drawnStyleIds(
            MapStyleId.THUNDERFOREST_OUTDOORS,
            BOTH_KEYS,
            FakeProEntitlementRepository(FakeProEntitlementRepository.subscribed())
        )
        assertThat(drawn).contains(MapStyleId.THUNDERFOREST_OUTDOORS)
    }

    @Test
    fun aLockedDarkMapDrawsTheLightMapWithLightChrome() = runTest {
        // A phone in dark theme still gets the light map's chrome and outlines over the light map.
        for (styleId in listOf(MapStyleId.OPENHIKES_DARK, MapStyleId.OPENHIKES_TERRAIN_DARK)) {
            val drawn = drawnStyleIds(styleId, MapProviderKeys.Empty, FakeProEntitlementRepository())
            assertThat(drawn).containsExactly(MapStyleId.OPENHIKES)
            assertThat(MapStyleCatalog.style(drawn.single()).chrome).isEqualTo(MapChrome.LIGHT)
            assertThat(
                resolveStatusBarUsesLightIcons(
                    mapStyleId = drawn.single(),
                    shellLayout = ShellLayout.BOTTOM_SHEET,
                    sheetDetent = SheetDetent.PEEK,
                    fillsEntireWindow = false,
                    isPhotoViewerCoveringMap = false,
                    isSystemDark = true
                )
            ).isFalse()
        }
    }

    /** Every style the shell hands the map, from launch until it settles, for a stored [styleId]. */
    private fun TestScope.drawnStyleIds(
        styleId: String,
        keys: MapProviderKeys,
        pro: FakeProEntitlementRepository
    ): Set<String> {
        val settings = FakeUserSettingsRepository(UserSettings(mapStyleId = styleId))
        val camera = MapCameraTracker()
        val shell = shellViewModel(
            settings,
            camera = camera,
            coordinator = basemapCoordinator(
                settings,
                FakeOfflineCountryRepository(),
                FakeMapNetworkPolicy(),
                camera,
                pro,
                keys
            ),
            pro = pro,
            keys = keys
        )
        val drawn = mutableSetOf<String>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            shell.chromeUiState.collect { drawn += it.overlayState.mapStyleId }
        }
        collectChrome(shell, FRANKFURT)
        return drawn
    }

    /** The URLs the map would ask for to draw [styleId] that carry one of [keys]. */
    private fun keyedUrls(styleId: String, keys: MapProviderKeys): List<String> =
        listOfNotNull(MapStyleCatalog.style(styleId).resolvedUrl(keys)).filter { url ->
            listOfNotNull(keys.stadiaApiKey, keys.thunderforestApiKey).any { it in url }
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

    @Test
    fun aMapWhoseServerRefusesItIsExplainedWithTheSwitchAndNothingDrawnChanges() = runTest {
        val refusals = FakeMapTileRefusals()
        val settings = FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.OSM_RASTER))
        val camera = MapCameraTracker()
        val network = FakeMapNetworkPolicy()
        val shell = shellViewModel(
            settings,
            camera = camera,
            coordinator = basemapCoordinator(
                settings,
                FakeOfflineCountryRepository(),
                network,
                camera,
                refusals = refusals
            )
        )
        val notices = mutableListOf<MapBasemapNotice?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            shell.basemapNotice.collect { notices += it }
        }
        collectChrome(shell, FRANKFURT)
        assertThat(shell.basemapNotice.value).isNull()

        refusals.refuse(MapStyleId.OSM_RASTER)
        settle()
        assertThat(shell.basemapNotice.value).isEqualTo(MapBasemapNotice.TilesRefused(MapStyleId.OSM_RASTER))
        assertThat(shell.chromeUiState.value.overlayState.mapStyleId).isEqualTo(MapStyleId.OSM_RASTER)
        assertThat(settings.currentSettings.mapStyleId).isEqualTo(MapStyleId.OSM_RASTER)

        // Its tiles come through: the notice goes by itself, and does not come back while the map
        // stays on screen, though its server refuses it again.
        refusals.serve(MapStyleId.OSM_RASTER)
        settle()
        assertThat(shell.basemapNotice.value).isNull()
        refusals.refuse(MapStyleId.OSM_RASTER)
        settle()
        assertThat(shell.basemapNotice.value).isNull()
        assertThat(notices.filterNotNull()).hasSize(1)

        // The hiker switches to another map and back: a new showing, judged afresh.
        settings.setMapStyleId(MapStyleId.OPENFREEMAP)
        settle()
        settings.setMapStyleId(MapStyleId.OSM_RASTER)
        settle()
        assertThat(shell.basemapNotice.value).isEqualTo(MapBasemapNotice.TilesRefused(MapStyleId.OSM_RASTER))
        assertThat(notices.filterNotNull()).hasSize(2)
    }

    @Test
    fun aConnectionThatComesAndGoesNeverRepeatsTheRefusalNotice() = runTest {
        val refusals = FakeMapTileRefusals()
        val settings = FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.OSM_RASTER))
        val camera = MapCameraTracker()
        val network = FakeMapNetworkPolicy()
        val shell = shellViewModel(
            settings,
            camera = camera,
            coordinator = basemapCoordinator(
                settings,
                FakeOfflineCountryRepository(),
                network,
                camera,
                refusals = refusals
            )
        )
        val notices = mutableListOf<MapBasemapNotice?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            shell.basemapNotice.collect { notices += it }
        }
        collectChrome(shell, FRANKFURT)
        refusals.refuse(MapStyleId.OSM_RASTER)
        settle()
        assertThat(shell.basemapNotice.value).isEqualTo(MapBasemapNotice.TilesRefused(MapStyleId.OSM_RASTER))

        // On a trail with patchy signal: each loss withdraws it, and no return tells it again,
        // though the map, never drawn, is still refused each time it can ask.
        repeat(3) {
            network.allowsInteractiveMapRequests.value = false
            settle()
            assertThat(shell.basemapNotice.value).isNull()
            network.allowsInteractiveMapRequests.value = true
            settle()
            advanceTimeBy(MapBasemapCoordinator.RETURN_HOLD_MILLIS + 1)
            runCurrent()
            refusals.refuse(MapStyleId.OSM_RASTER)
            settle()
            assertThat(shell.basemapNotice.value).isNull()
        }
        assertThat(notices.filterNotNull()).hasSize(1)
        assertThat(settings.currentSettings.mapStyleId).isEqualTo(MapStyleId.OSM_RASTER)
    }

    @Test
    fun aKeptMapDrawingOfflineNeverSaysItCannotLoad() = runTest {
        val camera = MapCameraTracker()
        val keptTiles = FakeKeptTileStore()
        val ridge = KeptTileKey.containing(KeptTileSource.THUNDERFOREST_OUTDOORS, z = 12, coordinate = FRANKFURT)
        keptTiles.keep(HikeId("taunus"), ridge, ByteArray(1_024))
        val refusals = FakeMapTileRefusals()
        val network = FakeMapNetworkPolicy()
        val coordinator = basemapCoordinator(
            FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.THUNDERFOREST_OUTDOORS)),
            FakeOfflineCountryRepository(installedGermany),
            network,
            camera,
            FakeProEntitlementRepository(FakeProEntitlementRepository.subscribed()),
            MapProviderKeys(thunderforestApiKey = "test-key"),
            keptTiles,
            refusals
        )
        coordinator.onKeptStylesChanged(setOf(MapStyleId.THUNDERFOREST_OUTDOORS))
        val notices = mutableListOf<MapBasemapNotice?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            coordinator.decision.collect { notices += it.notice }
        }
        camera.update(MapCameraState(center = FRANKFURT, zoom = 12.0))
        settle()

        // Refused online, then the signal goes: the kept tiles draw, and nothing says they cannot.
        refusals.refuse(MapStyleId.THUNDERFOREST_OUTDOORS)
        settle()
        assertThat(coordinator.decision.value.notice)
            .isEqualTo(MapBasemapNotice.TilesRefused(MapStyleId.THUNDERFOREST_OUTDOORS))
        network.allowsInteractiveMapRequests.value = false
        settle()
        assertThat(coordinator.decision.value.notice).isNull()
        assertThat(coordinator.decision.value.displayedStyleId).isEqualTo(MapStyleId.THUNDERFOREST_OUTDOORS)

        // Back online and still refused: told once already.
        network.allowsInteractiveMapRequests.value = true
        advanceTimeBy(MapBasemapCoordinator.RETURN_HOLD_MILLIS + 1)
        settle()
        assertThat(coordinator.decision.value.notice).isNull()
        assertThat(notices.filterNotNull()).hasSize(1)
    }

    @Test
    fun aMapFirstHeardRefusedOnceTheSignalIsBackIsToldThen() = runTest {
        val refusals = FakeMapTileRefusals()
        val settings = FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.OSM_RASTER))
        val camera = MapCameraTracker()
        val network = FakeMapNetworkPolicy(allowsRequests = false)
        val shell = shellViewModel(
            settings,
            network = network,
            camera = camera,
            coordinator = basemapCoordinator(
                settings,
                FakeOfflineCountryRepository(),
                network,
                camera,
                refusals = refusals
            )
        )
        collectChrome(shell, FRANKFURT)
        assertThat(shell.basemapNotice.value).isNull()

        // Offline nothing is asked; back online its server refuses it, and that is told.
        network.allowsInteractiveMapRequests.value = true
        refusals.refuse(MapStyleId.OSM_RASTER)
        settle()
        advanceTimeBy(MapBasemapCoordinator.RETURN_HOLD_MILLIS + 1)
        settle()

        assertThat(shell.basemapNotice.value).isEqualTo(MapBasemapNotice.TilesRefused(MapStyleId.OSM_RASTER))
    }

    @Test
    fun aRefusedMapThatIsNotTheOneDrawnIsNeverExplained() = runTest {
        val refusals = FakeMapTileRefusals()
        refusals.refuse(MapStyleId.STADIA_OUTDOORS)
        // A locked Pro choice: the free map is drawn, the choice kept, and the free map loads.
        val settings = FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.STADIA_OUTDOORS))
        val camera = MapCameraTracker()
        val shell = shellViewModel(
            settings,
            camera = camera,
            coordinator = basemapCoordinator(
                settings,
                FakeOfflineCountryRepository(),
                FakeMapNetworkPolicy(),
                camera,
                keys = BOTH_KEYS,
                refusals = refusals
            ),
            keys = BOTH_KEYS
        )
        collectChrome(shell, FRANKFURT)

        assertThat(shell.chromeUiState.value.overlayState.mapStyleId).isEqualTo(MapStyleId.OPENHIKES)
        assertThat(shell.basemapNotice.value).isNull()
    }

    @Test
    fun theOfflineOfferGoesBeforeARefusal() = runTest {
        val refusals = FakeMapTileRefusals()
        refusals.refuse(MapStyleId.OSM_RASTER)
        val settings = FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.OSM_RASTER))
        val camera = MapCameraTracker()
        val network = FakeMapNetworkPolicy(allowsRequests = false)
        val offline = FakeOfflineCountryRepository(installedGermany)
        val shell = shellViewModel(
            settings,
            offline,
            network,
            camera,
            coordinator = basemapCoordinator(settings, offline, network, camera, refusals = refusals)
        )
        collectChrome(shell, FRANKFURT)

        assertThat(shell.basemapNotice.value).isEqualTo(MapBasemapNotice.OfferDownloadedMap(MapStyleId.OSM_RASTER))
    }

    @Test
    fun aClosedRefusalNoticeStaysClosedForThatMapThisSession() = runTest {
        val refusals = FakeMapTileRefusals()
        val settings = FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.OSM_RASTER))
        val camera = MapCameraTracker()
        val shell = shellViewModel(
            settings,
            camera = camera,
            coordinator = basemapCoordinator(
                settings,
                FakeOfflineCountryRepository(),
                FakeMapNetworkPolicy(),
                camera,
                refusals = refusals
            )
        )
        collectChrome(shell, FRANKFURT)
        refusals.refuse(MapStyleId.OSM_RASTER)
        settle()
        val notice = checkNotNull(shell.basemapNotice.value)

        shell.onDismissBasemapNotice(notice)
        settle()
        assertThat(shell.basemapNotice.value).isNull()

        // Its tiles come through and are refused again: closed is closed.
        refusals.serve(MapStyleId.OSM_RASTER)
        settle()
        refusals.refuse(MapStyleId.OSM_RASTER)
        settle()
        assertThat(shell.basemapNotice.value).isNull()

        // Another refused map is still explained.
        refusals.refuse(MapStyleId.OPENFREEMAP)
        settings.setMapStyleId(MapStyleId.OPENFREEMAP)
        settle()
        assertThat(shell.basemapNotice.value).isEqualTo(MapBasemapNotice.TilesRefused(MapStyleId.OPENFREEMAP))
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
        pro: FakeProEntitlementRepository = FakeProEntitlementRepository(),
        keys: MapProviderKeys = MapProviderKeys.Empty,
        keptTiles: FakeKeptTileStore = FakeKeptTileStore(),
        refusals: FakeMapTileRefusals = FakeMapTileRefusals()
    ): MapBasemapCoordinator = MapBasemapCoordinator(
        userSettingsRepository = settings,
        offlineCountryRepository = offline,
        mapNetworkPolicy = network,
        mapCameraTracker = camera,
        mapProviderKeys = keys,
        proEntitlementRepository = pro,
        keptTiles = keptTiles,
        tileRefusals = refusals,
        scope = backgroundScope,
        defaultDispatcher = mainDispatcherRule.testDispatcher
    )

    private fun TestScope.shellViewModel(
        settings: FakeUserSettingsRepository,
        offline: FakeOfflineCountryRepository = FakeOfflineCountryRepository(),
        network: FakeMapNetworkPolicy = FakeMapNetworkPolicy(),
        camera: MapCameraTracker = MapCameraTracker(),
        coordinator: MapBasemapCoordinator = basemapCoordinator(settings, offline, network, camera),
        pro: FakeProEntitlementRepository = FakeProEntitlementRepository(),
        keys: MapProviderKeys = MapProviderKeys.Empty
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
        mapProviderKeys = keys,
        weatherRepository = FakeWeatherRepository(),
        locationFeed = FakeLocationFeed(),
        hikerPositionFeed = FakeHikerPositionFeed(),
        clock = TestClock(),
        launchConfigHolder = LaunchConfigHolder(LaunchConfig.Production),
        defaultDispatcher = mainDispatcherRule.testDispatcher,
        appReviewPrompt = FakeAppReviewPrompt(),
        basemapCoordinator = coordinator,
        proEntitlementRepository = pro
    )

    private companion object {
        val FRANKFURT = GeoCoordinate(latitude = 50.11, longitude = 8.68)
        val MADRID = GeoCoordinate(latitude = 40.42, longitude = -3.70)
        val MUNICH = GeoCoordinate(latitude = 48.14, longitude = 11.58)
        val BOTH_KEYS = MapProviderKeys(stadiaApiKey = "stadia-secret", thunderforestApiKey = "thunder-secret")
        val KEYED_PRO_STYLES = listOf(
            MapStyleId.STADIA_OUTDOORS,
            MapStyleId.STAMEN_TERRAIN,
            MapStyleId.THUNDERFOREST_OUTDOORS
        )
    }
}
