package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.MapSearchLaunchScenarios
import app.openhikes.core.common.WeatherLaunchScenarios
import app.openhikes.core.data.CommunityScenarios
import app.openhikes.core.map.MapCameraCommand
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.CommunityIdentity
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.community.CommunitySessionStore
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class UnifiedMapSearchJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var communitySessionStore: CommunitySessionStore

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        communitySessionStore.stopBrowsing()
        communitySessionStore.clearTitleSearch()
    }

    @Test
    fun searchesPersonalHikesCommunityTrailsWithoutOpeningCommunityTabAndFramesPlaces() {
        val intent = searchIntent(
            mapSearchScenario = MapSearchLaunchScenarios.SEEDED,
            communityScenario = CommunityScenarios.CURATED,
            weatherScenario = WeatherLaunchScenarios.SEEDED,
            importGpx = TestFixtures.THUMSEE_LOOP_FAST_NAME
        )
        ActivityScenario.launch<MainActivity>(intent).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            composeRule.waitUntilAtLeastOneExists(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE), 5_000L)

            // 1. Typing "Thumsee" matches both personal hike ("Your Hikes") and map place ("Maps").
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextReplacement("Thumsee")
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_SEARCH_SECTION_HEADER), 5_000L)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_PLACES_HEADER), 5_000L)
            composeRule.onNodeWithTag(OpenHikesTestTags.mapPlaceSuggestion(0)).assertIsDisplayed()

            // The full-screen search hides the whole map.
            assertThat(renderer.isMapCovered()).isTrue()

            // 2. Typing "Lattenberg" while still on My Hikes tab finds the OSM waymarked trail
            //    and opens its preview with its full route, leaving the query intact on back.
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextReplacement("Lattenberg")
            val loopId = CommunityIdentity.curated(4_811_001L)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_COMMUNITY_HEADER), 5_000L)
            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_OSM_CREDIT).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(loopId)).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMUNITY_PREVIEW_SCREEN), 5_000L)
            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PREVIEW_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON), 5_000L)

            // 3. Diacritic-folded place query ("Konigssee") finds "Königssee", frames the map,
            //    and closes the full-screen search onto the place's sheet and pin.
            val commandsBeforePlace = renderer.handledCommands.value.size
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextReplacement("Konigssee")
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.mapPlaceSuggestion(0)), 5_000L)
            composeRule.onNodeWithText("Königssee").assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.mapPlaceSuggestion(0)).performClick()

            composeRule.waitUntilMainLooperShows {
                renderer.handledCommands.value.drop(commandsBeforePlace).any { cmd ->
                    cmd is MapCameraCommand.MoveTo && cmd.center.latitude in 47.54..47.56
                }
            }
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK), 5_000L)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_RESULTS).assertDoesNotExist()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), 5_000L)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_PLACE_MARKER), 5_000L)
            assertThat(renderer.isMapCovered()).isFalse()
        }
    }

    @Test
    fun fallbackRowAndImeSubmitSurfaceOfflineErrorAndLandscapePanelFramesCityBounds() {
        ActivityScenario.launch<MainActivity>(
            searchIntent(mapSearchScenario = MapSearchLaunchScenarios.OFFLINE)
        ).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), 5_000L)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextReplacement("Budapest")
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_FALLBACK), 5_000L)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_FALLBACK).performClick()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_ERROR_DIALOG), 5_000L)
            composeRule.onNodeWithText("Couldn’t search for places.").assertIsDisplayed()
            composeRule.onNodeWithText(
                "You appear to be offline. Saved hikes and downloaded maps still work."
            ).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_ERROR_DISMISS).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_SEARCH_ERROR_DIALOG), 5_000L)
        }

        RuntimeEnvironment.setQualifiers("w800dp-h400dp-land")
        ActivityScenario.launch<MainActivity>(
            searchIntent(mapSearchScenario = MapSearchLaunchScenarios.SEEDED)
        ).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL), 5_000L)
            val beforeCount = renderer.handledCommands.value.size
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextReplacement("Budapest")
            // Searching in the side panel leaves the map beside it in sight.
            assertThat(renderer.isMapCovered()).isFalse()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performImeAction()

            composeRule.waitUntilMainLooperShows {
                renderer.handledCommands.value.drop(beforeCount).any { it is MapCameraCommand.FitBounds }
            }
            val fit = renderer.handledCommands.value.drop(beforeCount)
                .filterIsInstance<MapCameraCommand.FitBounds>()
                .last()
            assertThat(fit.bounds.center.latitude).isWithin(0.1).of(47.4979)
            assertThat(fit.bounds.center.longitude).isWithin(0.1).of(19.0402)
        }
    }

    private fun searchIntent(
        mapSearchScenario: String,
        communityScenario: String? = null,
        weatherScenario: String? = null,
        importGpx: String? = null
    ): Intent = Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
        putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
        putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
        putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
        putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
        putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
        putExtra(LaunchConfigReader.EXTRA_MAP_SEARCH, mapSearchScenario)
        if (communityScenario != null) putExtra(LaunchConfigReader.EXTRA_COMMUNITY, communityScenario)
        if (weatherScenario != null) putExtra(LaunchConfigReader.EXTRA_WEATHER, weatherScenario)
        if (importGpx != null) putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, importGpx)
    }
}
