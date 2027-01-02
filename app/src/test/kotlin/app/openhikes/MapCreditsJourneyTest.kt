package app.openhikes

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.MapAttribution
import app.openhikes.core.model.MapStyleId
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Reading the map credits over an open hike at 200% text: every credit reachable, its link handed
 * to the system, and the hike, camera and sheet exactly as they were once the credits close.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w800dp-h400dp-land", fontScale = 2.0f)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MapCreditsJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun terrainCreditsInAShortLandscapeWindowReachWaymarkedTrailsAndKeepTheHikeOpen() {
        ActivityScenario.launch<MainActivity>(hikeIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            openThumseeHike()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SIDE_PANEL))

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_MODES_TITLE))
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_STYLE_ROW).performScrollToKey(MapStyleId.OPENHIKES_TERRAIN)
            composeRule.onNodeWithTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_TERRAIN)).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.mapStyleCard(MapStyleId.OPENHIKES_TERRAIN)) and isSelected(),
                timeoutMillis = JOURNEY_WAIT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_MODES_CLOSE).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN))
            composeRule.waitForIdle()
            val camera = renderer.lastCameraState.value
            assertThat(renderer.lastOverlayState.value?.routes?.any { it.isSelected }).isTrue()

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_ATTRIBUTION_DIALOG))
            val expected = MapAttribution.forOpenHikesTerrain(showsHikingRoutes = true).credits
            val rows = composeRule.onAllNodesWithTag(OpenHikesTestTags.MAP_ATTRIBUTION_CREDIT)
            assertThat(rows.fetchSemanticsNodes().map { it.config[SemanticsProperties.Text].first().text })
                .containsExactlyElementsIn(expected.map { it.plainText })
                .inOrder()

            // The last credit sits below the fold: scroll to it and follow its link.
            rows.onLast().performScrollTo().assertIsDisplayed().performClick()
            val opened = shadowOf(ApplicationProvider.getApplicationContext<Application>()).nextStartedActivity
            assertThat(opened.action).isEqualTo(Intent.ACTION_VIEW)
            assertThat(opened.dataString).isEqualTo("https://hiking.waymarkedtrails.org")

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION_CLOSE).assertIsDisplayed().performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_ATTRIBUTION_DIALOG))
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).assertIsDisplayed()
            assertThat(renderer.lastCameraState.value).isEqualTo(camera)
            assertThat(renderer.lastOverlayState.value?.routes?.any { it.isSelected }).isTrue()
        }
    }

    @Test
    @Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port", fontScale = 2.0f)
    fun systemBackClosesOnlyTheCreditsAndKeepsTheHikeAndSheetInPortrait() {
        ActivityScenario.launch<MainActivity>(hikeIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            openThumseeHike()
            composeRule.waitForIdle()
            val sheetTop = composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot().top
            val camera = renderer.lastCameraState.value

            composeRule.onNodeWithTag(OpenHikesTestTags.MAP_ATTRIBUTION).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_ATTRIBUTION_DIALOG))
            composeRule.onAllNodesWithTag(OpenHikesTestTags.MAP_ATTRIBUTION_CREDIT).onLast()
                .performScrollTo()
                .assertIsDisplayed()

            Espresso.pressBack()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.MAP_ATTRIBUTION_DIALOG))
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).assertIsDisplayed()
            assertThat(composeRule.onNodeWithTag(OpenHikesTestTags.MAP_SHEET).getUnclippedBoundsInRoot().top)
                .isEqualTo(sheetTop)
            assertThat(renderer.lastCameraState.value).isEqualTo(camera)
        }
    }

    private fun openThumseeHike() {
        composeRule.waitUntilAtLeastOneExists(
            hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
        composeRule.onNodeWithText(TestFixtures.THUMSEE_LOOP_FAST_TITLE).performClick()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
    }

    private fun hikeIntent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
        }
    }
}
