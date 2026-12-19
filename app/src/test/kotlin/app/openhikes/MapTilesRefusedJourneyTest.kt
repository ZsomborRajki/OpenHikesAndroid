package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.UserSettingsRepository
import app.openhikes.core.map.MapNetworkPolicy
import app.openhikes.core.map.MapTileRefusals
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.map.di.MapNetworkPolicyModule
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.testing.android.FakeMapNetworkPolicy
import app.openhikes.core.testing.android.FakeMapTileRefusals
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Online, with a map whose server refuses its tiles: the map says, once and in plain words, that it
 * cannot load, and opens Map Modes to switch, without changing what is drawn or the choice saved.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@UninstallModules(MapNetworkPolicyModule::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class MapTilesRefusedJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    // Online, and deterministically so: a map that cannot ask its server is never told of as refused.
    @BindValue
    @JvmField
    val mapNetworkPolicy: MapNetworkPolicy = FakeMapNetworkPolicy(allowsRequests = true)

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var mapTileRefusals: MapTileRefusals

    @Inject
    lateinit var userSettingsRepository: UserSettingsRepository

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun aRefusedMapIsExplainedOnceAndItsActionOpensMapModes() {
        ActivityScenario.launch<MainActivity>(onlineIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            val refusals = mapTileRefusals as FakeMapTileRefusals
            chooseStyleInMapModes(MapStyleId.OSM_RASTER)
            closeMapModes()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_ACTION).assertDoesNotExist()

            refusals.refuse(MapStyleId.OSM_RASTER)

            composeRule.waitUntilExactlyOneExists(hasText(REFUSED_TITLE), timeoutMillis = JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithText(REFUSED_ACTION).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_ACTION)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_DISMISS).assertHeightIsAtLeast(48.dp)
            // Announced when it appears, as the other map notices are.
            composeRule.waitUntilExactlyOneExists(
                SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            // Nothing drawn or saved changes: the hiker makes the switch.
            assertThat(renderer.lastOverlayState.value?.mapStyleId).isEqualTo(MapStyleId.OSM_RASTER)

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_ACTION).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.MAP_MODES_TITLE),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            // The notice stays until the map loads or the hiker switches, and only ever opens Map Modes.
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_ACTION).performClick()
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_TITLE).assertIsDisplayed()
            assertThat(storedStyleId()).isEqualTo(MapStyleId.OSM_RASTER)
            assertThat(renderer.lastOverlayState.value?.mapStyleId).isEqualTo(MapStyleId.OSM_RASTER)

            // Another map chosen there is drawn, and the notice goes with the refused one.
            chooseStyleInMapModes(MapStyleId.OPENFREEMAP)
            composeRule.waitUntilDoesNotExist(hasText(REFUSED_TITLE), timeoutMillis = JOURNEY_WAIT_MILLIS)
            assertThat(renderer.lastOverlayState.value?.mapStyleId).isEqualTo(MapStyleId.OPENFREEMAP)
        }
    }

    @Test
    fun aClosedNoticeStaysClosedAndOneWhoseTilesComeThroughGoesByItself() {
        ActivityScenario.launch<MainActivity>(onlineIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            val refusals = mapTileRefusals as FakeMapTileRefusals
            chooseStyleInMapModes(MapStyleId.OSM_RASTER)
            refusals.refuse(MapStyleId.OSM_RASTER)
            composeRule.waitUntilExactlyOneExists(hasText(REFUSED_TITLE), timeoutMillis = JOURNEY_WAIT_MILLIS)

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_DISMISS).performClick()
            composeRule.waitUntilDoesNotExist(hasText(REFUSED_TITLE), timeoutMillis = JOURNEY_WAIT_MILLIS)

            // A second refused map is explained; its tiles coming through take the notice away.
            refusals.refuse(MapStyleId.OPENFREEMAP)
            chooseStyleInMapModes(MapStyleId.OPENFREEMAP)
            composeRule.waitUntilExactlyOneExists(hasText(REFUSED_TITLE), timeoutMillis = JOURNEY_WAIT_MILLIS)
            refusals.serve(MapStyleId.OPENFREEMAP)
            composeRule.waitUntilDoesNotExist(hasText(REFUSED_TITLE), timeoutMillis = JOURNEY_WAIT_MILLIS)

            // Back on the map the hiker closed it for, still refused: it stays closed this session.
            chooseStyleInMapModes(MapStyleId.OSM_RASTER)
            composeRule.waitUntilMainLooperShows {
                renderer.lastOverlayState.value?.mapStyleId == MapStyleId.OSM_RASTER
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_BASEMAP_NOTICE_ACTION).assertDoesNotExist()
        }
    }

    private fun chooseStyleInMapModes(styleId: String) {
        if (!composeRule.exists(OpenHikesTestTags.MAP_MODES_SCREEN)) {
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

    private fun closeMapModes() {
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).performClick()
        composeRule.waitUntilDoesNotExist(
            hasTestTag(OpenHikesTestTags.MAP_MODES_TITLE),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
    }

    private fun ComposeTestRule.exists(tag: String): Boolean =
        onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun storedStyleId(): String = runBlocking { userSettingsRepository.userSettings.first().mapStyleId }

    private fun onlineIntent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_MAP_START, IN_THE_ALPS)
        }
    }

    private companion object {
        const val IN_THE_ALPS = "46.56,8.56"
        const val REFUSED_TITLE = "This map can’t load right now"
        const val REFUSED_ACTION = "Switch Map"
    }
}
