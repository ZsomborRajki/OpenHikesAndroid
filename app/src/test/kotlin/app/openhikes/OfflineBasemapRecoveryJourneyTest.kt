package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.OfflineCountriesLaunchScenarios
import app.openhikes.core.common.offline.OfflineCountryDigest
import app.openhikes.core.common.offline.OfflineCountryStore
import app.openhikes.core.common.pmtiles.PMTilesWriter
import app.openhikes.core.data.OfflineCountryArchives
import app.openhikes.core.data.OfflineCountryRepository
import app.openhikes.core.data.OfflineTileArchiveSource
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.InstalledCountryRecord
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.model.OfflineBounds
import app.openhikes.core.model.OfflineCountry
import app.openhikes.core.model.OfflineCountryFile
import app.openhikes.core.model.OfflineFileRole
import app.openhikes.core.model.TileAddress
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import javax.inject.Inject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * With no signal, a downloaded country under the map, and an online-only style chosen, the map
 * offers the downloaded map and draws it on request without touching the chosen style, the open
 * screen, or the camera.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class, qualifiers = "w411dp-h891dp-port")
class OfflineBasemapRecoveryJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var offlineCountryRepository: OfflineCountryRepository

    @Inject
    lateinit var offlineCountryStore: OfflineCountryStore

    @Inject
    lateinit var offlineTileArchiveSource: OfflineTileArchiveSource

    @Before
    fun setUp() {
        hiltRule.inject()
        seedGermanyOnDisk()
    }

    @After
    fun tearDown() {
        (offlineTileArchiveSource as? OfflineCountryArchives)?.close()
        offlineCountryStore.directory.deleteRecursively()
    }

    @Test
    fun anOnlineOnlyStyleChosenOfflineOffersTheDownloadedMapAndDrawsItInPlace() {
        ActivityScenario.launch<MainActivity>(noSignalIntent(mapStart = IN_GERMANY)).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            waitUntilCondition { "DE" in offlineCountryRepository.state.value.installed }
            // The OpenHikes map draws the download by itself: nothing to offer.
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_ACTION).assertDoesNotExist()

            chooseStyleInMapModes(MapStyleId.OPENFREEMAP)
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_ACTION),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithText("OpenFreeMap needs a connection").assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_ACTION)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            assertThat(renderer.lastOverlayState.value?.mapStyleId).isEqualTo(MapStyleId.OPENFREEMAP)
            val cameraBefore = renderer.lastCameraState.value
            val commandsBefore = renderer.handledCommands.value

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_ACTION).performClick()

            waitUntilCondition { renderer.lastOverlayState.value?.mapStyleId == MapStyleId.OPENHIKES }
            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_ACTION),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            // The credits name the map actually drawn, and the drawn map reads the local download.
            val overlay = requireNotNull(renderer.lastOverlayState.value)
            assertThat(
                overlay.attribution
            ).isEqualTo(MapAttribution.forStyle(MapStyleId.OPENHIKES, overlay.showsHikingRoutes))
            assertThat(offlineTileArchiveSource.readBasemapTile(DE_TILE_ADDRESS)).isEqualTo(DE_TILE_PAYLOAD)
            // The choice, the open screen, and the camera stay as they were.
            composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENFREEMAP)).assertIsSelected()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_SCREEN).performScrollToKey("downloaded-map-instead")
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_DOWNLOADED_MAP_NOTE).assertIsDisplayed()
            assertThat(renderer.lastCameraState.value).isEqualTo(cameraBefore)
            assertThat(renderer.handledCommands.value).isEqualTo(commandsBefore)

            // Another online style chosen offline is a fresh miss: offered again, and dismissable.
            chooseStyleInMapModes(MapStyleId.OSM_RASTER)
            composeRule.waitUntilExactlyOneExists(
                hasText("OpenStreetMap needs a connection"),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            assertThat(renderer.lastOverlayState.value?.mapStyleId).isEqualTo(MapStyleId.OSM_RASTER)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_DISMISS).performClick()
            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_ACTION),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            assertThat(renderer.lastOverlayState.value?.mapStyleId).isEqualTo(MapStyleId.OSM_RASTER)

            // Back to the first choice: its answer holds without asking again.
            chooseStyleInMapModes(MapStyleId.OPENFREEMAP)
            waitUntilCondition { renderer.lastOverlayState.value?.mapStyleId == MapStyleId.OPENHIKES }
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_ACTION).assertDoesNotExist()
        }
    }

    @Test
    fun withNoDownloadUnderTheMapNothingIsOffered() {
        ActivityScenario.launch<MainActivity>(noSignalIntent(mapStart = IN_SPAIN)).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            waitUntilCondition { "DE" in offlineCountryRepository.state.value.installed }
            chooseStyleInMapModes(MapStyleId.OPENFREEMAP)
            waitUntilCondition { renderer.lastOverlayState.value?.mapStyleId == MapStyleId.OPENFREEMAP }
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_ACTION).assertDoesNotExist()
        }
    }

    @Test
    fun anUnreadableDownloadListIsExplainedOnTheMapAndTheNoticeLeavesOnceItIsReadAgain() {
        val validIndexJson = offlineCountryStore.indexFile.readText()
        offlineCountryStore.indexFile.writeText("{corrupt-index")

        ActivityScenario.launch<MainActivity>(noSignalIntent(mapStart = IN_GERMANY)).use { _ ->
            composeRule.waitUntilExactlyOneExists(
                hasText("Your downloaded maps can’t be opened"),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_ACTION).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.OFFLINE_MAPS_HOLDINGS_ERROR),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )

            offlineCountryStore.indexFile.writeText(validIndexJson)
            composeRule.onNodeWithTag(OpenHikesTestTags.OFFLINE_MAPS_TRY_AGAIN).performClick()
            waitUntilCondition { "DE" in offlineCountryRepository.state.value.installed }
            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_ACTION),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
        }
    }

    private fun chooseStyleInMapModes(styleId: String) {
        if (composeRule.onAllNodesWithTagExists(OpenHikesTestTags.MAP_MODES_SCREEN).not()) {
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.MAP_MODES_TITLE),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_SCREEN).performScrollToKey("map-styles")
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(styleId)
        composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(styleId)).performClick()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.mapStyleCard(styleId)) and isSelected(),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
    }

    private fun androidx.compose.ui.test.junit4.ComposeTestRule.onAllNodesWithTagExists(tag: String): Boolean =
        onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    // Waits on repositories must also run the main looper, where their results are published.
    private fun waitUntilCondition(condition: () -> Boolean) {
        composeRule.waitUntil(timeoutMillis = JOURNEY_WAIT_MILLIS) {
            ShadowLooper.idleMainLooper()
            condition()
        }
    }

    private fun seedGermanyOnDisk() {
        offlineCountryStore.prepare()
        val bytes = PMTilesWriter.buildArchive(
            listOf(PMTilesWriter.TileSpec(DE_TILE_ADDRESS.z, DE_TILE_ADDRESS.x, DE_TILE_ADDRESS.y, DE_TILE_PAYLOAD))
        )
        val file = OfflineCountryFile(
            role = OfflineFileRole.BASEMAP,
            path = "countries/DE-$BUILD.pmtiles",
            byteCount = bytes.size.toLong(),
            sha256 = OfflineCountryDigest.sha256Hex(bytes),
            minimumZoom = 0,
            maximumZoom = 14
        )
        val germany = OfflineCountry(
            id = "DE",
            build = BUILD,
            schema = 4,
            bounds = OfflineBounds(west = 5.8, south = 47.2, east = 15.1, north = 55.1),
            files = listOf(file)
        )
        offlineCountryStore.fileFor(file).writeBytes(bytes)
        offlineCountryStore.writeInstalled(listOf(InstalledCountryRecord(germany, installedAtEpochMillis = 1_000L)))
    }

    private fun noSignalIntent(mapStart: String): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE_COUNTRIES, OfflineCountriesLaunchScenarios.NO_SIGNAL)
            putExtra(LaunchConfigReader.EXTRA_MAP_START, mapStart)
        }
    }

    private companion object {
        const val BUILD = "20261201"
        const val IN_GERMANY = "50.11,8.68"
        const val IN_SPAIN = "40.42,-3.70"
        val DE_TILE_ADDRESS = TileAddress(z = 14, x = 8_587, y = 5_548)
        val DE_TILE_PAYLOAD = "germany-z14-mvt".encodeToByteArray()
    }
}
