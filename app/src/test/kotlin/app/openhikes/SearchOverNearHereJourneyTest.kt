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
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.common.MapSearchLaunchScenarios
import app.openhikes.core.data.CommunityScenarios
import app.openhikes.core.data.di.CuratedTrailSourceModule
import app.openhikes.core.model.CuratedTrailOutcome
import app.openhikes.core.model.CuratedTrailSource
import app.openhikes.core.model.CuratedTrailTitleAnswer
import app.openhikes.core.testing.CommunityTestFixtures
import app.openhikes.core.testing.FakeCuratedTrailSource
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.feature.community.CommunitySessionStore
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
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
import org.robolectric.annotation.Config

/**
 * A search typed with *Community trails* on, over more *Near Here* trails than fit on the screen:
 * what it finds is in sight in both layouts, however late it comes.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@UninstallModules(CuratedTrailSourceModule::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class SearchOverNearHereJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    private val nearbyTrails = List(20) { index ->
        CommunityTestFixtures.gruensteinTrail().copy(relationId = 1_000L + index, title = "Nearby Ridge $index")
    }
    private val trailsByName = CompletableDeferred<CuratedTrailTitleAnswer>()

    @BindValue
    @JvmField
    val curatedTrailSource: CuratedTrailSource =
        FakeCuratedTrailSource(trailsOutcome = CuratedTrailOutcome.Trails(nearbyTrails)).apply {
            titleAnswerProvider = { _, _, _ -> trailsByName.await() }
        }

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
    fun aSavedHikeIsInSightAsSoonAsItsNameIsTyped() {
        ActivityScenario.launch<MainActivity>(searchIntent(importGpx = TestFixtures.THUMSEE_LOOP_FAST_NAME)).use { _ ->
            composeRule.waitUntilAtLeastOneExists(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE), WAIT_MILLIS)
            turnCommunityTrailsOn()
            openSearch()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_RESULTS), WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH_NEAR_HERE_HEADER).assertIsDisplayed()

            assertTypingFindsTheSavedHike()
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun aSavedHikeIsInSightBesideTheMapToo() {
        ActivityScenario.launch<MainActivity>(searchIntent(importGpx = TestFixtures.THUMSEE_LOOP_FAST_NAME)).use { _ ->
            composeRule.waitUntilAtLeastOneExists(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE), WAIT_MILLIS)
            turnCommunityTrailsOn()

            assertTypingFindsTheSavedHike()
        }
    }

    @Test
    fun trailsFoundByNameAreInSightWhenTheyComeAfterThePlaces() {
        ActivityScenario.launch<MainActivity>(searchIntent()).use { _ ->
            turnCommunityTrailsOn()
            openSearch()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextReplacement("Thumsee")
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.mapPlaceSuggestion(0)), WAIT_MILLIS)

            val found = CommunityTestFixtures.almbachklammTrail().copy(title = "Thumsee Rundweg")
            trailsByName.complete(CuratedTrailTitleAnswer(listOf(found)))

            assertComesIntoSight(OpenHikesTestTags.MAP_SEARCH_COMMUNITY_HEADER)
        }
    }

    private fun turnCommunityTrailsOn() {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY), WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
        composeRule.waitUntilAtLeastOneExists(hasText(nearbyTrails.first().title), WAIT_MILLIS)
    }

    private fun openSearch() {
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK), WAIT_MILLIS)
    }

    private fun assertTypingFindsTheSavedHike() {
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextReplacement("Thumsee")
        assertComesIntoSight(OpenHikesTestTags.HIKE_SEARCH_SECTION_HEADER)
        composeRule.onNodeWithText(TestFixtures.THUMSEE_LOOP_FAST_TITLE).assertIsDisplayed()
    }

    /** The list has no row for what is out of sight, so that never comes to exist here either. */
    private fun assertComesIntoSight(tag: String) {
        composeRule.waitUntilExactlyOneExists(hasTestTag(tag), WAIT_MILLIS)
        composeRule.onNodeWithTag(tag).assertIsDisplayed()
    }

    private fun searchIntent(importGpx: String? = null): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_MAP_START, "47.674,13.019")
            putExtra(LaunchConfigReader.EXTRA_MAP_SEARCH, MapSearchLaunchScenarios.SEEDED)
            putExtra(LaunchConfigReader.EXTRA_COMMUNITY, CommunityScenarios.CURATED)
            if (importGpx != null) putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, importGpx)
        }

    private companion object {
        const val WAIT_MILLIS = JOURNEY_WAIT_MILLIS
    }
}
