package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import app.openhikes.core.common.MapSearchLaunchScenarios
import app.openhikes.core.data.CommunityScenarios
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.community.CommunitySessionStore
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlin.math.abs
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A place picked from map search is pinned on the map and named in its own sheet, which offers its
 * weather and the trails around it, and closing it leaves no trace in the search pill.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class SearchedPlaceJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var communitySessionStore: CommunitySessionStore

    private val renderer: FakeTrailMapRenderer
        get() = trailMapRenderer as FakeTrailMapRenderer

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun aPickedPlaceIsPinnedAndNamedAndClosingItClearsTheSearch() {
        ActivityScenario.launch<MainActivity>(searchIntent()).use { _ ->
            pickKoenigssee()

            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)
            composeRule.onNodeWithText("Königssee").assertIsDisplayed()
            composeRule.onNodeWithTag(
                OpenHikesTestTags.SEARCHED_PLACE_COORDINATES
            ).assertTextContains("° N", substring = true)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_PLACE_MARKER), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_PLACE_MARKER).assertContentDescriptionEquals("Königssee")
            assertThat(renderer.lastPlaceMarker.value?.coordinate?.latitude).isWithin(0.02).of(KOENIGSSEE_LATITUDE)
            // Pushed screens keep the whole map, so the search pill steps aside for the place.
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertDoesNotExist()

            composeRule.onNodeWithTag(OpenHikesTestTags.SEARCHED_PLACE_CLOSE).performClick()

            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_PLACE_MARKER), WAIT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON).assertDoesNotExist()
            assertThat(renderer.lastPlaceMarker.value).isNull()
        }
    }

    @Test
    fun systemBackFromThePlaceAlsoClearsTheSearchAndThePin() {
        ActivityScenario.launch<MainActivity>(searchIntent()).use { _ ->
            pickKoenigssee()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)

            Espresso.pressBack()

            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON).assertDoesNotExist()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_PLACE_MARKER), WAIT_MILLIS)
        }
    }

    @Test
    fun thePlaceOffersItsWeatherAndTheTrailsAroundIt() {
        ActivityScenario.launch<MainActivity>(searchIntent(communityScenario = CommunityScenarios.CURATED)).use { _ ->
            pickKoenigssee()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)

            composeRule.onNodeWithTag(OpenHikesTestTags.SEARCHED_PLACE_WEATHER).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN), WAIT_MILLIS)
            // The forecast is the place's own, whatever the home sheet's weather chip is about.
            composeRule.waitUntilAtLeastOneExists(
                hasText("Königssee", substring = true) and
                    hasAnyAncestor(hasTestTag(OpenHikesTestTags.WEATHER_DETAIL_SCREEN)),
                WAIT_MILLIS
            )
            Espresso.pressBack()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)

            composeRule.onNodeWithTag(OpenHikesTestTags.SEARCHED_PLACE_TRAILS_NEARBY).performClick()

            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).assertIsSelected()
            composeRule.onNodeWithTag(OpenHikesTestTags.CLEAR_SEARCH_BUTTON).assertDoesNotExist()
        }
    }

    @Test
    fun trailsNearbySearchesAroundThePlaceWhenTrailsAreListedElsewhere() {
        ActivityScenario.launch<MainActivity>(searchIntent(communityScenario = CommunityScenarios.CURATED)).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
            composeRule.waitUntilMainLooperShows(WAIT_MILLIS) { searchedLatitude() != null }
            val firstLatitude = checkNotNull(searchedLatitude())
            assertThat(firstLatitude).isNotWithin(LATITUDE_TOLERANCE).of(KOENIGSSEE_LATITUDE)

            pickKoenigssee()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.SEARCHED_PLACE_TRAILS_NEARBY).performClick()

            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)
            composeRule.waitUntilMainLooperShows(WAIT_MILLIS) {
                searchedLatitude()?.let { abs(it - KOENIGSSEE_LATITUDE) < LATITUDE_TOLERANCE } == true
            }
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).assertIsSelected()
        }
    }

    @Test
    fun withoutCommunityTrailsThePlaceOffersOnlyItsWeather() {
        ActivityScenario.launch<MainActivity>(searchIntent()).use { _ ->
            pickKoenigssee()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.SEARCHED_PLACE_SCREEN), WAIT_MILLIS)

            composeRule.onNodeWithTag(OpenHikesTestTags.SEARCHED_PLACE_WEATHER).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.SEARCHED_PLACE_TRAILS_NEARBY).assertDoesNotExist()
        }
    }

    private fun searchedLatitude(): Double? = communitySessionStore.snapshot.value.searchedArea?.center?.latitude

    private fun pickKoenigssee() {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK), WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextReplacement("Konigssee")
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.mapPlaceSuggestion(0)), WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.mapPlaceSuggestion(0)).performClick()
    }

    private fun searchIntent(communityScenario: String? = null): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "false")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_MAP_SEARCH, MapSearchLaunchScenarios.SEEDED)
            if (communityScenario != null) putExtra(LaunchConfigReader.EXTRA_COMMUNITY, communityScenario)
        }

    private companion object {
        const val WAIT_MILLIS = JOURNEY_WAIT_MILLIS
        const val KOENIGSSEE_LATITUDE = 47.55
        const val LATITUDE_TOLERANCE = 0.01
    }
}
