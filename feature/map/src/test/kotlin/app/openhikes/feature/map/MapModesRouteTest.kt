package app.openhikes.feature.map

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToKey
import app.openhikes.core.designsystem.theme.OpenHikesTheme
import app.openhikes.core.map.MapBasemapCoordinator
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.UserSettings
import app.openhikes.core.testing.android.FakeFirstRunTipsRepository
import app.openhikes.core.testing.android.FakeMapNetworkPolicy
import app.openhikes.core.testing.android.FakeMapStylePreviewProvider
import app.openhikes.core.testing.android.FakeMapTileRefusals
import app.openhikes.core.testing.android.FakeOfflineCountryRepository
import app.openhikes.core.testing.android.FakeUserSettingsRepository
import app.openhikes.core.ui.testing.OpenHikesTestTags
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Map Modes opened with another map stored than the one the app starts with, and Hiking Routes off. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class MapModesRouteTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val dispatcher = UnconfinedTestDispatcher()
    private val coordinatorScope = CoroutineScope(SupervisorJob() + dispatcher)
    private val storedSettings = CompletableDeferred<UserSettings>()

    @Before
    fun openMapModes() {
        val offlineCountries = FakeOfflineCountryRepository()
        val viewModel = MapModesViewModel(
            userSettingsRepository = FakeUserSettingsRepository(
                settingsFlowOverride = flow { emit(storedSettings.await()) }
            ),
            offlineCountryRepository = offlineCountries,
            firstRunTipsRepository = FakeFirstRunTipsRepository(),
            previewProvider = FakeMapStylePreviewProvider(),
            basemapCoordinator = MapBasemapCoordinator(
                userSettingsRepository = FakeUserSettingsRepository(),
                offlineCountryRepository = offlineCountries,
                mapNetworkPolicy = FakeMapNetworkPolicy(),
                mapCameraTracker = MapCameraTracker(),
                tileRefusals = FakeMapTileRefusals(),
                scope = coordinatorScope,
                defaultDispatcher = dispatcher
            ),
            defaultDispatcher = dispatcher
        )
        composeRule.setContent {
            OpenHikesTheme(dynamicColor = false) {
                MapModesRoute(onClose = {}, onOpenOfflineMaps = {}, viewModel = viewModel)
            }
        }
    }

    @After
    fun tearDown() {
        coordinatorScope.cancel()
    }

    @Test
    fun nothingIsShownAsChosenUntilTheStoredChoiceIsRead() {
        composeRule.waitForIdle()
        composeRule.onNode(isSelected()).assertDoesNotExist()

        readStoredSettings()

        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OSM_RASTER)).assertIsSelected()
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_SCREEN).performScrollToKey("hiking-routes")
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKING_ROUTES_OFF).assertIsSelected()
    }

    /** The last card, which the row shows only once scrolled to it. */
    @Test
    fun theRowOpensAtTheStoredMap() {
        readStoredSettings()

        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OSM_RASTER)).assertIsDisplayed()
    }

    private fun readStoredSettings() {
        composeRule.waitForIdle()
        storedSettings.complete(UserSettings(mapStyleId = MapStyleId.OSM_RASTER, showsHikingRoutes = false))
        composeRule.waitForIdle()
    }
}
