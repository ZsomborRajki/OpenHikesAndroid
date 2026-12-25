package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import app.openhikes.core.common.MapSearchLaunchScenarios
import app.openhikes.core.data.CommunityScenarios
import app.openhikes.core.data.di.CuratedTrailSourceModule
import app.openhikes.core.data.di.MapPlaceSearchModule
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.MapCameraTracker
import app.openhikes.core.model.CommunityIdentity
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.CuratedTrailSource
import app.openhikes.core.model.CuratedTrailTitleAnswer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.model.MapPlaceSearchSource
import app.openhikes.core.model.MapPlaceSuggestion
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCuratedTrailSource
import app.openhikes.core.testing.FakeMapPlaceSearchSource
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.community.CommunitySessionStore
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import javax.inject.Inject
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A search by trail name with *Community trails* on, whose window then changes shape: *Community
 * Hikes* stays among the results, and the trails are not asked for a second time.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@UninstallModules(CuratedTrailSourceModule::class, MapPlaceSearchModule::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = PORTRAIT)
class CommunitySearchResizeJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    /** Lists Grünstein nearby; both trails can be found by name. */
    private val trails = FakeCuratedTrailSource(
        trailsOutcome = CuratedTrailOutcome.Trails(listOf(CommunityTestFixtures.gruensteinTrail())),
        matchingTrails = listOf(CommunityTestFixtures.almbachklammTrail(), CommunityTestFixtures.gruensteinTrail())
    )

    @BindValue
    @JvmField
    val curatedTrailSource: CuratedTrailSource = trails

    private val places = FakeMapPlaceSearchSource(
        places = listOf(MapPlaceSuggestion(id = "ridge", title = "Ridge", coordinate = GeoCoordinate(47.55, 12.92)))
    )

    @BindValue
    @JvmField
    val placeSearchSource: MapPlaceSearchSource = places

    @Inject
    lateinit var communitySessionStore: CommunitySessionStore

    @Inject
    lateinit var mapCameraTracker: MapCameraTracker

    @Before
    fun setUp() {
        hiltRule.inject()
        // Outside touch mode, where Robolectric starts, the docked field would take focus by itself.
        InstrumentationRegistry.getInstrumentation().setInTouchMode(true)
    }

    @After
    fun tearDown() {
        communitySessionStore.stopBrowsing()
        communitySessionStore.clearTitleSearch()
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
    }

    @Test
    fun anOpenPlaceSearchSurvivesBothLayoutChangesAndATabletTurnWithoutAnotherRequest() {
        ActivityScenario.launch<MainActivity>(searchIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            openSearchAndType("Ridge")
            val suggestion = hasTestTag(OpenHikesTestTags.mapPlaceSuggestion(0))
            composeRule.waitUntilExactlyOneExists(suggestion, WAIT_MILLIS)

            for (window in listOf(UNFOLDED, "w1000dp-h800dp-land", PORTRAIT)) {
                mapCameraTracker.updateVisibleRegion(null)
                mapCameraTracker.update(MapCameraState(center = GeoCoordinate(47.1, 13.2), zoom = 12.0))
                RuntimeEnvironment.setQualifiers(window)
                scenario.recreate()
                composeRule.waitUntilExactlyOneExists(suggestion, WAIT_MILLIS)
                composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertIsFocused()
                assertThat(places.suggestRequests.map { it.first }).containsExactly("Ridge")
            }
        }
    }

    @Test
    @Config(qualifiers = UNFOLDED)
    fun returningFromAResultInTheSidePanelDoesNotReopenSearch() {
        ActivityScenario.launch<MainActivity>(searchIntent()).use {
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextReplacement("Almbach")
            waitForMatch(ALMBACHKLAMM)
            composeRule.onNodeWithTag(ALMBACHKLAMM).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMUNITY_PREVIEW_BACK), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PREVIEW_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertIsNotFocused()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_RESULTS).assertDoesNotExist()
        }
    }

    @Test
    fun turningThePhoneAndBackKeepsTheTrailsFoundByName() {
        ActivityScenario.launch<MainActivity>(searchIntent()).use { scenario ->
            turnCommunityTrailsOn()
            openSearchAndType("Almbach")
            waitForMatch(ALMBACHKLAMM)

            RuntimeEnvironment.setQualifiers(LANDSCAPE)
            scenario.recreate()
            assertSidePanelShowsMatch(ALMBACHKLAMM)

            RuntimeEnvironment.setQualifiers(PORTRAIT)
            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK), WAIT_MILLIS)
            waitForMatch(ALMBACHKLAMM)
            assertNamesAskedFor("Almbach")
        }
    }

    @Test
    fun aWindowWidenedInPlaceKeepsTheTrailsFoundByNameUntilAnotherNameIsTyped() {
        ActivityScenario.launch<MainActivity>(searchIntent()).use { _ ->
            turnCommunityTrailsOn()
            openSearchAndType("Almbach")
            waitForMatch(ALMBACHKLAMM)

            // As an unfolded phone or a split-screen divider does.
            RuntimeEnvironment.setQualifiers(UNFOLDED)
            assertSidePanelShowsMatch(ALMBACHKLAMM)
            assertNamesAskedFor("Almbach")

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextReplacement("Nowhere")
            composeRule.waitUntilDoesNotExist(hasTestTag(ALMBACHKLAMM), WAIT_MILLIS)
            assertNamesAskedFor("Almbach", "Nowhere")
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_COMMUNITY_HEADER).assertDoesNotExist()
        }
    }

    /** As with a hardware keyboard, which has Android focus the docked field before the shell asks it to. */
    @Test
    fun aSidePanelWhoseFieldAndroidFocusedAsksAgainOnlyOnceTheMapHasMoved() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        ActivityScenario.launch<MainActivity>(searchIntent()).use { _ ->
            turnCommunityTrailsOn()
            openSearchAndType("Almbach")
            waitForMatch(ALMBACHKLAMM)

            RuntimeEnvironment.setQualifiers(UNFOLDED)
            assertSidePanelShowsMatch(ALMBACHKLAMM)
            assertNamesAskedFor("Almbach")

            composeRule.onNodeWithTag(OpenHikesTestTags.SETTINGS_BUTTON).requestFocus()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertIsNotFocused()
            composeRule.runOnIdle {
                mapCameraTracker.updateVisibleRegion(null)
                mapCameraTracker.update(MapCameraState(center = GeoCoordinate(47.05, 12.2), zoom = 12.0))
            }
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performClick()
            assertSidePanelShowsMatch(ALMBACHKLAMM)
            assertNamesAskedFor("Almbach", "Almbach")
        }
    }

    @Test
    fun aSearchUnderWayGoesOnWhileThePhoneTurns() {
        val answer = CompletableDeferred<CuratedTrailTitleAnswer>()
        trails.titleAnswerProvider = { _, _, _ -> answer.await() }
        ActivityScenario.launch<MainActivity>(searchIntent()).use { scenario ->
            turnCommunityTrailsOn()
            openSearchAndType("Almbach")
            composeRule.waitUntilMainLooperShows(WAIT_MILLIS) { trails.requestedQueries.isNotEmpty() }

            RuntimeEnvironment.setQualifiers(LANDSCAPE)
            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_RESULTS), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertIsFocused()
            answer.complete(CuratedTrailTitleAnswer(listOf(CommunityTestFixtures.almbachklammTrail())))

            assertSidePanelShowsMatch(ALMBACHKLAMM)
            assertNamesAskedFor("Almbach")
        }
    }

    @Test
    fun turningCommunityTrailsOnAndOffKeepsTheTrailsFoundByName() {
        ActivityScenario.launch<MainActivity>(searchIntent()).use { _ ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH), WAIT_MILLIS)
            openSearchAndType("Almbach")
            waitForMatch(ALMBACHKLAMM)

            // Opening a result closes the search, and its words wait in the pill for the hiker's return.
            composeRule.onNodeWithTag(ALMBACHKLAMM).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMUNITY_PREVIEW_SCREEN), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_PREVIEW_BACK).performClick()

            turnCommunityTrailsOn()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_LIBRARY_TITLE), WAIT_MILLIS)
            assertNamesAskedFor("Almbach")
            assertThat(communitySessionStore.matchingListings.value.map { it.title })
                .containsExactly("Almbachklamm Trail")

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK), WAIT_MILLIS)
            waitForMatch(ALMBACHKLAMM)
        }
    }

    private fun turnCommunityTrailsOn() {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY), WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(GRUENSTEIN), WAIT_MILLIS)
    }

    private fun openSearchAndType(name: String) {
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK), WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextReplacement(name)
    }

    private fun waitForMatch(rowTag: String) {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_COMMUNITY_HEADER), WAIT_MILLIS)
        composeRule.waitUntilExactlyOneExists(hasTestTag(rowTag), WAIT_MILLIS)
    }

    private fun assertSidePanelShowsMatch(rowTag: String) {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL), WAIT_MILLIS)
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_RESULTS), WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).assertIsFocused()
        waitForMatch(rowTag)
    }

    /** A search says it is under way as soon as it starts, so none is missed by looking too early. */
    private fun assertNamesAskedFor(vararg names: String) {
        composeRule.waitUntilMainLooperShows(WAIT_MILLIS) {
            !communitySessionStore.isSearchingTitles.value && trails.requestedQueries.size >= names.size
        }
        assertThat(trails.requestedQueries).containsExactlyElementsIn(names).inOrder()
    }

    private fun searchIntent(): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_MAP_START, "47.674,13.019")
            putExtra(LaunchConfigReader.EXTRA_MAP_SEARCH, MapSearchLaunchScenarios.SEEDED)
            putExtra(LaunchConfigReader.EXTRA_COMMUNITY, CommunityScenarios.CURATED)
        }

    private companion object {
        const val WAIT_MILLIS = JOURNEY_WAIT_MILLIS
        val ALMBACHKLAMM = rowTagOf(CommunityTestFixtures.ALMBACHKLAMM_RELATION_ID)
        val GRUENSTEIN = rowTagOf(CommunityTestFixtures.GRUENSTEIN_RELATION_ID)

        fun rowTagOf(relationId: Long): String =
            OpenHikesTestTags.communityHikeRow(CommunityIdentity.curated(relationId))
    }
}

private const val PORTRAIT = "w411dp-h891dp-port"
private const val LANDSCAPE = "w800dp-h400dp-land"
private const val UNFOLDED = "w840dp-h900dp-port"
