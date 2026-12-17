package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.activity.BackEventCompat
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import app.openhikes.core.data.CommunityScenarios
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.CommunityIdentity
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
import org.robolectric.annotation.Config

/**
 * Back while Community rows are being reordered, in the real shell: the first Back puts the move
 * controls away and does nothing else, wherever the list sits, while a screen or search opened
 * above the list takes Back first.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class CommunityReorderJourneyTest {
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
    }

    @Test
    fun backLeavesReorderModeAndKeepsTheRaisedSheetWhereItIs() {
        ActivityScenario.launch<MainActivity>(communityIntent()).use { scenario ->
            enterReorderMode()
            val sheetTop = sheetTop()

            Espresso.pressBack()

            assertLeftReorderMode()
            assertThat(sheetTop()).isEqualTo(sheetTop)
            scenario.onActivity { activity -> assertThat(activity.isFinishing).isFalse() }
        }
    }

    @Test
    fun backLeavesReorderModeFirstAfterTheActivityIsRecreated() {
        ActivityScenario.launch<MainActivity>(communityIntent()).use { scenario ->
            enterReorderMode()
            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMUNITY_REORDER_DONE_BUTTON), WAIT)
            val sheetTop = sheetTop()

            Espresso.pressBack()

            assertLeftReorderMode()
            assertThat(sheetTop()).isEqualTo(sheetTop)
        }
    }

    @Test
    fun aPredictiveBackTakenBackKeepsReorderModeAndACompletedOneLeavesIt() {
        ActivityScenario.launch<MainActivity>(communityIntent()).use { scenario ->
            enterReorderMode()
            val sheetTop = sheetTop()

            scenario.onActivity { activity ->
                val dispatcher = activity.onBackPressedDispatcher
                dispatcher.dispatchOnBackStarted(backEvent(progress = 0f))
                dispatcher.dispatchOnBackProgressed(backEvent(progress = 0.5f))
                dispatcher.dispatchOnBackCancelled()
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_REORDER_DONE_BUTTON).assertExists()
            assertThat(sheetTop()).isEqualTo(sheetTop)

            scenario.onActivity { activity ->
                val dispatcher = activity.onBackPressedDispatcher
                dispatcher.dispatchOnBackStarted(backEvent(progress = 0f))
                dispatcher.dispatchOnBackProgressed(backEvent(progress = 0.5f))
                dispatcher.onBackPressed()
            }
            assertLeftReorderMode()
            assertThat(sheetTop()).isEqualTo(sheetTop)
        }
    }

    @Test
    fun aPreviewOpenedFromTheMapTakesBackBeforeReorderMode() {
        ActivityScenario.launch<MainActivity>(communityIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            enterReorderMode()

            renderer.simulateCommunityPinTap(RIDGE_ID)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMUNITY_PREVIEW_SCREEN), WAIT)

            Espresso.pressBack()

            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.COMMUNITY_PREVIEW_SCREEN), WAIT)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMUNITY_REORDER_DONE_BUTTON), WAIT)

            Espresso.pressBack()

            assertLeftReorderMode()
        }
    }

    @Test
    fun searchOpenedAboveTheListTakesBackBeforeReorderMode() {
        ActivityScenario.launch<MainActivity>(communityIntent()).use { _ ->
            enterReorderMode()

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK), WAIT)
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SEARCH).performTextInput("Lattenberg")

            Espresso.pressBack()

            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_SEARCH_BACK), WAIT)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMUNITY_REORDER_DONE_BUTTON), WAIT)

            Espresso.pressBack()

            assertLeftReorderMode()
        }
    }

    @Test
    @Config(qualifiers = "w800dp-h400dp-land")
    fun backLeavesReorderModeInTheSidePanelWithoutLeavingTheApp() {
        ActivityScenario.launch<MainActivity>(communityIntent()).use { scenario ->
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL), WAIT)
            enterReorderMode()

            Espresso.pressBack()

            assertLeftReorderMode()
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SIDE_PANEL).assertExists()
            scenario.onActivity { activity -> assertThat(activity.isFinishing).isFalse() }
        }
    }

    private fun enterReorderMode() {
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY), WAIT)
        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_LIST_TAB_COMMUNITY).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.communityHikeRow(RIDGE_ID)), WAIT)
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMUNITY_REORDER_BUTTON), WAIT)
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_REORDER_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.COMMUNITY_REORDER_DONE_BUTTON), WAIT)
    }

    private fun assertLeftReorderMode() {
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.COMMUNITY_REORDER_DONE_BUTTON), WAIT)
        composeRule.onNodeWithTag(OpenHikesTestTags.COMMUNITY_REORDER_BUTTON).assertExists()
        composeRule.onNodeWithTag(OpenHikesTestTags.communityHikeRow(RIDGE_ID)).assertExists()
    }

    private fun sheetTop(): Float = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET, useUnmergedTree = true)
        .getUnclippedBoundsInRoot().top.value

    private fun backEvent(progress: Float) = BackEventCompat(
        touchX = 0f,
        touchY = 0f,
        progress = progress,
        swipeEdge = BackEventCompat.EDGE_LEFT
    )

    private fun communityIntent(): Intent =
        Intent(ApplicationProvider.getApplicationContext<Context>(), MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, true)
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, true)
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, true)
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, true)
            putExtra(LaunchConfigReader.EXTRA_MAP_START, "47.7215,12.8250")
            putExtra(LaunchConfigReader.EXTRA_COMMUNITY, CommunityScenarios.CURATED)
        }

    private companion object {
        const val WAIT = JOURNEY_WAIT_MILLIS
        val RIDGE_ID = CommunityIdentity.curated(4_811_002L)
    }
}
