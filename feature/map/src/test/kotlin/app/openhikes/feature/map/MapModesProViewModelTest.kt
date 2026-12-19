package app.openhikes.feature.map

import app.cash.turbine.test
import app.openhikes.core.map.MapBasemapCoordinator
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapProviderKeys
import app.openhikes.core.model.MapStyleCatalog
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.MapStyleTapAction
import app.openhikes.core.model.ProEntitlement
import app.openhikes.core.model.ProStatus
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.MainDispatcherRule
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeKeptTileStore
import app.openhikes.core.testing.android.FakeMapNetworkPolicy
import app.openhikes.core.testing.android.FakeMapStylePreviewProvider
import app.openhikes.core.testing.android.FakeMapTileRefusals
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeProEntitlementRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

/** Map Modes under OpenHikes Pro: locked, waiting and unlocked cards, and what a lapse does. */
@OptIn(ExperimentalCoroutinesApi::class)
class MapModesProViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val keys = MapProviderKeys(stadiaApiKey = "s-key", thunderforestApiKey = "t-key")

    @Test
    fun withoutProEveryProStyleIsLockedAndOpensThePaywallInsteadOfBeingChosen() = runTest {
        val settings = FakeUserSettingsRepository()
        val pro = FakeProEntitlementRepository(FakeProEntitlementRepository.notSubscribed())
        val viewModel = viewModel(settings, pro)

        viewModel.uiState.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            val locked = state.styles.filter { it.tapAction == MapStyleTapAction.UNLOCK }.map { it.style }
            assertThat(locked).containsExactlyElementsIn(MapStyleCatalog.proStyles(keys)).inOrder()
            assertThat(state.styles.filter { it.tapAction == MapStyleTapAction.WAIT }).isEmpty()
            assertThat(state.hasLockedStyles).isTrue()

            viewModel.onSelectStyle(MapStyleId.OPENHIKES_DARK)
            viewModel.onSelectStyle(MapStyleId.STADIA_OUTDOORS)
            advanceUntilIdle()
            assertThat(settings.currentSettings.mapStyleId).isEqualTo(MapStyleId.OPENHIKES)

            // The free styles stay as they were.
            viewModel.onSelectStyle(MapStyleId.OPENHIKES_TERRAIN)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedStyle).isEqualTo(MapStyleCatalog.openHikesTerrain)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun whilePlayHasNotAnsweredProCardsWaitAndNothingIsSold() = runTest {
        val settings = FakeUserSettingsRepository()
        val pro = FakeProEntitlementRepository(ProStatus())
        val viewModel = viewModel(settings, pro)

        viewModel.uiState.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            val waiting = state.styles.filter { it.tapAction == MapStyleTapAction.WAIT }.map { it.style }
            assertThat(waiting).containsExactlyElementsIn(MapStyleCatalog.proStyles(keys))
            assertThat(state.hasLockedStyles).isFalse()

            viewModel.onSelectStyle(MapStyleId.OPENHIKES_DARK)
            advanceUntilIdle()
            assertThat(settings.currentSettings.mapStyleId).isEqualTo(MapStyleId.OPENHIKES)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aSubscriberChoosesAnyStyleAndSeesNoLock() = runTest {
        val settings = FakeUserSettingsRepository()
        val viewModel = viewModel(settings, FakeProEntitlementRepository(FakeProEntitlementRepository.subscribed()))

        viewModel.uiState.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertThat(state.styles.map { it.tapAction }.toSet()).containsExactly(MapStyleTapAction.SELECT)
            assertThat(state.hasLockedStyles).isFalse()

            viewModel.onSelectStyle(MapStyleId.THUNDERFOREST_OUTDOORS)
            advanceUntilIdle()
            assertThat(expectMostRecentItem().selectedStyle).isEqualTo(MapStyleCatalog.thunderforestOutdoors)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aLapsedChoiceStaysTheHikersLockedAndSaysTheFreeMapIsDrawnUntilProReturns() = runTest {
        val settings = FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.OPENHIKES_TERRAIN_DARK))
        val pro = FakeProEntitlementRepository(FakeProEntitlementRepository.subscribed())
        val viewModel = viewModel(settings, pro)

        viewModel.uiState.test {
            advanceUntilIdle()
            val subscribed = expectMostRecentItem()
            assertThat(subscribed.selectedStyle).isEqualTo(MapStyleCatalog.openHikesTerrainDark)
            assertThat(subscribed.lockedChoice).isNull()

            pro.setEntitlement(ProEntitlement.NOT_ENTITLED)
            advanceUntilIdle()
            val lapsed = expectMostRecentItem()
            // The choice stays theirs, selected and locked; the free map's card makes no claim.
            assertThat(lapsed.selectedStyle).isEqualTo(MapStyleCatalog.openHikesTerrainDark)
            assertThat(lapsed.lockedChoice).isEqualTo(MapStyleCatalog.openHikesTerrainDark)
            val choiceCard = lapsed.styles.single { it.style.id == MapStyleId.OPENHIKES_TERRAIN_DARK }
            assertThat(choiceCard.isSelected).isTrue()
            assertThat(choiceCard.tapAction).isEqualTo(MapStyleTapAction.UNLOCK)
            assertThat(lapsed.styles.filter { it.isSelected }.map { it.style.id })
                .containsExactly(MapStyleId.OPENHIKES_TERRAIN_DARK)
            // The credits are those of the map drawn.
            assertThat(lapsed.attribution).isEqualTo(
                MapAttribution.forMapModes(
                    selected = MapStyleCatalog.openHikes,
                    showsHikingRoutes = lapsed.showsHikingRoutes,
                    picturedStyles = MapStyleCatalog.usableStyles(keys)
                )
            )
            assertThat(settings.currentSettings.mapStyleId).isEqualTo(MapStyleId.OPENHIKES_TERRAIN_DARK)

            pro.setEntitlement(ProEntitlement.ENTITLED)
            advanceUntilIdle()
            val back = expectMostRecentItem()
            assertThat(back.selectedStyle).isEqualTo(MapStyleCatalog.openHikesTerrainDark)
            assertThat(back.lockedChoice).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun choosingAFreeMapReplacesALockedChoice() = runTest {
        val settings = FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.STADIA_OUTDOORS))
        val viewModel = viewModel(settings, FakeProEntitlementRepository())

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(expectMostRecentItem().lockedChoice).isEqualTo(MapStyleCatalog.stadiaOutdoors)

            viewModel.onSelectStyle(MapStyleId.OPENHIKES)
            advanceUntilIdle()
            val chosen = expectMostRecentItem()
            assertThat(settings.currentSettings.mapStyleId).isEqualTo(MapStyleId.OPENHIKES)
            assertThat(chosen.selectedStyle).isEqualTo(MapStyleCatalog.openHikes)
            assertThat(chosen.lockedChoice).isNull()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aKeyedChoiceThisBuildCannotDrawIsNoLockedChoice() = runTest {
        val settings = FakeUserSettingsRepository(UserSettings(mapStyleId = MapStyleId.STADIA_OUTDOORS))
        val viewModel = viewModel(settings, FakeProEntitlementRepository(), keys = MapProviderKeys.Empty)

        viewModel.uiState.test {
            advanceUntilIdle()
            val state = expectMostRecentItem()
            assertThat(state.lockedChoice).isNull()
            assertThat(state.selectedStyle).isEqualTo(MapStyleCatalog.openHikes)
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun aProProvidersBilledPreviewLoadsOnlyOnceProIsUnlocked() = runTest {
        val pro = FakeProEntitlementRepository(FakeProEntitlementRepository.notSubscribed())
        val previews = FakeMapStylePreviewProvider()
        val viewModel = viewModel(FakeUserSettingsRepository(), pro, previews)

        viewModel.uiState.test {
            advanceUntilIdle()
            assertThat(previews.requests.map { it.first }).containsExactly(MapStyleId.OSM_RASTER)

            pro.setEntitlement(ProEntitlement.ENTITLED)
            advanceUntilIdle()
            assertThat(previews.requests.map { it.first }).containsExactly(
                MapStyleId.OSM_RASTER,
                MapStyleId.STADIA_OUTDOORS,
                MapStyleId.STAMEN_TERRAIN,
                MapStyleId.THUNDERFOREST_OUTDOORS
            )
            cancelAndIgnoreRemainingEvents()
        }
    }

    private fun TestScope.viewModel(
        settings: FakeUserSettingsRepository,
        pro: FakeProEntitlementRepository,
        previews: FakeMapStylePreviewProvider = FakeMapStylePreviewProvider(),
        keys: MapProviderKeys = this@MapModesProViewModelTest.keys
    ) = MapModesViewModel(
        userSettingsRepository = settings,
        offlineCountryRepository = FakeOfflineCountryRepository(),
        firstRunTipsRepository = FakeFirstRunTipsRepository(),
        mapProviderKeys = keys,
        previewProvider = previews,
        basemapCoordinator = MapBasemapCoordinator(
            userSettingsRepository = settings,
            offlineCountryRepository = FakeOfflineCountryRepository(),
            mapNetworkPolicy = FakeMapNetworkPolicy(),
            mapCameraTracker = MapCameraTracker(),
            keptTiles = FakeKeptTileStore(),
            mapProviderKeys = keys,
            proEntitlementRepository = pro,
            tileRefusals = FakeMapTileRefusals(),
            scope = backgroundScope,
            defaultDispatcher = mainDispatcherRule.testDispatcher
        ),
        proEntitlementRepository = pro,
        defaultDispatcher = mainDispatcherRule.testDispatcher
    )
}
