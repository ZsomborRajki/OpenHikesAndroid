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
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityBlockListRepository
import app.openhikes.core.data.CommunityScenarios
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.CommunityIdentity
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.testing.PublishedHikeTestTags
import app.openhikes.feature.community.CommunitySessionStore
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Hikes other hikers published, end to end over the seeded published source: they are listed and
 * pinned beside the curated trails, open with who shared them, and Block takes a hiker's hikes off
 * this device's list and map.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class CommunityPublishedJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Inject
    lateinit var communitySessionStore: CommunitySessionStore

    @Inject
    lateinit var blockList: CommunityBlockListRepository

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        communitySessionStore.stopBrowsing()
    }

    @Test
    fun publishedHikesLeadTheCuratedTrailsOpenWithTheirSharerAndBlockHidesTheirHiker() {
        ActivityScenario.launch<MainActivity>(publishedIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            openCommunityTab()
            composeRule.waitUntilExactlyOneExists(hasTestTag(row(SUNRISE_ID)), JOURNEY_WAIT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(row(TWO_DAYS_ID)), JOURNEY_WAIT_MILLIS)
            composeRule.waitUntilExactlyOneExists(hasTestTag(row(LOOP_ID)), JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithText("by Anna", substring = true).assertIsDisplayed()
            composeRule.waitUntilMainLooperShows {
                renderer.lastCommunityOverlay.value?.pins?.map { it.listingId }?.contains(SUNRISE_ID) == true
            }

            composeRule.onNodeWithTag(row(SUNRISE_ID)).performClick()
            composeRule.waitUntilExactlyOneExists(hasText("Shared by Anna", substring = true), JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_OSM_ATTRIBUTION).assertDoesNotExist()

            composeRule.onNodeWithTag(PublishedHikeTestTags.COMMUNITY_PREVIEW_MORE).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(PublishedHikeTestTags.COMMUNITY_REPORT_BUTTON))
            composeRule.onNodeWithTag(PublishedHikeTestTags.COMMUNITY_BLOCK_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(PublishedHikeTestTags.COMMUNITY_BLOCK_CONFIRM))
            composeRule.onNodeWithTag(PublishedHikeTestTags.COMMUNITY_BLOCK_CONFIRM).performClick()

            composeRule.waitUntilDoesNotExist(
                hasTestTag(OpenHikesTestTags.COMMUNITY_PREVIEW_SCREEN),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.waitUntilExactlyOneExists(hasTestTag(row(TWO_DAYS_ID)), JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(row(SUNRISE_ID)).assertDoesNotExist()
            composeRule.waitUntilMainLooperShows {
                renderer.lastCommunityOverlay.value?.pins?.none { it.listingId == SUNRISE_ID } == true
            }
            val blocked = runBlocking { blockList.blockedHikers.first() }
            assertThat(blocked.map { it.authorId }).containsExactly(SUNRISE_AUTHOR_ID)
            assertThat(blocked.single().name).isEqualTo("Anna")
        }
    }

    private fun row(listingId: String): String = OpenHikesTestTags.communityHikeRow(listingId)

    private fun openCommunityTab() {
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
    }

    private fun publishedIntent(): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, true)
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, true)
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, true)
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, true)
            putExtra(LaunchConfigReader.EXTRA_MAP_START, "47.7215,12.8250")
            putExtra(LaunchConfigReader.EXTRA_COMMUNITY, CommunityScenarios.PUBLISHED)
        }

    private companion object {
        const val SUNRISE_ID = "seeded-community-hike-sunrise"
        const val TWO_DAYS_ID = "seeded-community-hike-two-days"
        const val SUNRISE_AUTHOR_ID = "_seeded-author-anna"
        val LOOP_ID = CommunityIdentity.curated(4_811_001L)
    }
}
