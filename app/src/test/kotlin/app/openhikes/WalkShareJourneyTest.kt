package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.model.WalkShareBoxStyle
import app.openhikes.core.model.WalkShareFormat
import app.openhikes.core.model.WalkShareWidget
import app.openhikes.core.testing.TestFixtures
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.launch.LaunchConfigReader
import app.openhikes.testing.JourneyApplication_Application
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlin.math.abs
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class WalkShareJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun shareWalkFlowOpensOnTheCardDragsStatsBoxTogglesControlsAndKeepsCardReadyToSend() {
        ActivityScenario.launch<MainActivity>(buildWalkShareIntent()).use { _ ->
            openWalkShareCard()

            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_PICTURES).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_MAP).assertIsDisplayed()
            clickFirstSeededPhoto()

            val statsTag = OpenHikesTestTags.walkShareBox(WalkShareWidget.STATS.rawValue)
            val routeTag = OpenHikesTestTags.walkShareBox(WalkShareWidget.ROUTE.rawValue)
            composeRule.waitUntilExactlyOneExists(hasTestTag(routeTag), WAIT_TIMEOUT_MILLIS)
            waitUntilSendEnabled()

            // Drag the figures up from their corner, away from every line they snap to. Their one row
            // spans nearly the card, so a sideways drag would only hold them against a margin.
            val before = composeRule.onNodeWithTag(statsTag).getUnclippedBoundsInRoot()
            val beforeMidX = (before.left.value + before.right.value) / 2f
            val beforeMidY = (before.top.value + before.bottom.value) / 2f
            composeRule.onNodeWithTag(statsTag).performTouchInput {
                val start = center
                val end = Offset(x = start.x, y = start.y - 180.dp.toPx())
                swipe(start = start, end = end, durationMillis = 250L)
            }
            composeRule.waitForIdle()
            val after = composeRule.onNodeWithTag(statsTag).getUnclippedBoundsInRoot()
            val afterMidX = (after.left.value + after.right.value) / 2f
            val afterMidY = (after.top.value + after.bottom.value) / 2f
            assertThat(abs(afterMidX - beforeMidX)).isLessThan(12f)
            assertThat(abs(afterMidY - (beforeMidY - 180f))).isLessThan(12f)

            // Dragging selects the box and stands its options beside it.
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WALK_SHARE_CONTROLS),
                WAIT_TIMEOUT_MILLIS
            )

            // Put the figures on a card, then tap them to hide the options and again to restore them.
            composeRule.onNodeWithTag(OpenHikesTestTags.walkShareStyleOption(WalkShareBoxStyle.CARD.rawValue))
                .performClick()
            composeRule.onNodeWithTag(statsTag).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.WALK_SHARE_CONTROLS), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(statsTag).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.WALK_SHARE_CONTROLS),
                WAIT_TIMEOUT_MILLIS
            )

            // A box with room beside it still moves sideways: the route, from its corner toward the middle.
            val routeBefore = composeRule.onNodeWithTag(routeTag).getUnclippedBoundsInRoot()
            composeRule.onNodeWithTag(routeTag).performTouchInput {
                swipe(start = center, end = Offset(x = center.x - 80.dp.toPx(), y = center.y), durationMillis = 250L)
            }
            composeRule.waitForIdle()
            val routeAfter = composeRule.onNodeWithTag(routeTag).getUnclippedBoundsInRoot()
            assertThat(routeBefore.left.value - routeAfter.left.value).isGreaterThan(50f)

            // A square card on the trail's map: the map draws the trail, so the route box goes.
            composeRule.onNodeWithTag(OpenHikesTestTags.walkShareFormat(WalkShareFormat.SQUARE.rawValue))
                .performClick()
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_MAP).performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(routeTag), WAIT_TIMEOUT_MILLIS)
            waitUntilSendEnabled()
            val card = composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_PHOTO_LAYER).getUnclippedBoundsInRoot()
            assertThat(abs(card.width.value - card.height.value)).isLessThan(1f)
        }
    }

    @Test
    fun walkShareCardSurvivesPortraitLandscapeRotationWithoutLosingItsPicture() {
        ActivityScenario.launch<MainActivity>(buildWalkShareIntent()).use { scenario ->
            openWalkShareCard()
            clickFirstSeededPhoto()
            waitUntilSendEnabled()

            // Rotate to landscape phone (891dp x 411dp): the card stays open, its strip down the side.
            RuntimeEnvironment.setQualifiers("w891dp-h411dp-land")
            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_SHARE_SEND), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_EDITOR_SCREEN).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.walkSharePhoto(0)).assertIsSelected()
            waitUntilSendEnabled()

            // Rotate back to portrait phone: the card remains on the chosen photo.
            RuntimeEnvironment.setQualifiers("w411dp-h891dp-port")
            scenario.recreate()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_SHARE_SEND), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_EDITOR_SCREEN).assertIsDisplayed()
            composeRule.onNodeWithTag(OpenHikesTestTags.walkSharePhoto(0)).assertIsSelected()
            waitUntilSendEnabled()
        }
    }

    @Test
    fun aHikeWithNoPhotosOpensItsCardOnTheTrailsMap() {
        ActivityScenario.launch<MainActivity>(buildWalkShareIntent(seedPhotos = false)).use { _ ->
            openWalkShareCard()

            composeRule.waitUntil(WAIT_TIMEOUT_MILLIS) {
                runCatching {
                    composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_MAP).assertIsSelected()
                    true
                }.getOrDefault(false)
            }
            composeRule.onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.ROUTE.rawValue))
                .assertDoesNotExist()
            composeRule.onNodeWithTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.STATS.rawValue))
                .assertIsDisplayed()
            waitUntilSendEnabled()
        }
    }

    @Test
    fun theHikesShareMenuOpensAPictureOfItsLatestWalkAndTheLayoutMenuAddsItsProfile() {
        ActivityScenario.launch<MainActivity>(buildWalkShareIntent(seedPhotos = false)).use { _ ->
            composeRule.waitUntilAtLeastOneExists(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithText(TestFixtures.THUMSEE_LOOP_FAST_TITLE).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_TIMEOUT_MILLIS)

            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("actions")
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_SHARE_MENU_BUTTON),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_MENU_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.HIKE_SHARE_PICTURE_BUTTON),
                WAIT_TIMEOUT_MILLIS
            )
            composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_SHARE_PICTURE_BUTTON).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.STATS.rawValue)),
                WAIT_TIMEOUT_MILLIS
            )

            // The fixture trail has heights: its profile is offered and goes on the card.
            val elevationTag = OpenHikesTestTags.walkShareBox(WalkShareWidget.ELEVATION.rawValue)
            val offered = OpenHikesTestTags.walkShareLayoutBox(WalkShareWidget.ELEVATION.rawValue)
            composeRule.onNodeWithTag(elevationTag).assertDoesNotExist()
            // The trail, its figures and its profile arrive together; the card can be sent once they have.
            waitUntilSendEnabled()
            composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_LAYOUT).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(offered), WAIT_TIMEOUT_MILLIS)
            composeRule.onNodeWithTag(offered).assertIsEnabled().performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(elevationTag), WAIT_TIMEOUT_MILLIS)
            waitUntilSendEnabled()
        }
    }

    private fun waitUntilSendEnabled() {
        composeRule.waitUntil(WAIT_TIMEOUT_MILLIS) {
            runCatching {
                composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE_SEND).assertIsEnabled()
                true
            }.getOrDefault(false)
        }
    }

    private fun openWalkShareCard() {
        composeRule.waitUntilAtLeastOneExists(hasText(TestFixtures.THUMSEE_LOOP_FAST_TITLE), WAIT_TIMEOUT_MILLIS)
        composeRule.onNodeWithText(TestFixtures.THUMSEE_LOOP_FAST_TITLE).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN), WAIT_TIMEOUT_MILLIS)

        composeRule.onNodeWithTag(OpenHikesTestTags.HIKE_DETAIL_SCREEN).performScrollToKey("segment_tabs")
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SEGMENT_HISTORY).performClick()
        composeRule.waitUntilAtLeastOneExists(hasTestTagPrefix(OpenHikesTestTags.WALK_ROW), WAIT_TIMEOUT_MILLIS)
        composeRule.onAllNodes(hasTestTagPrefix(OpenHikesTestTags.WALK_ROW))[0].performClick()

        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_SHARE), WAIT_TIMEOUT_MILLIS)
        composeRule.waitUntil(WAIT_TIMEOUT_MILLIS) {
            runCatching {
                composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE).assertIsEnabled()
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithTag(OpenHikesTestTags.WALK_SHARE).performClick()
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.WALK_SHARE_PICTURES), WAIT_TIMEOUT_MILLIS)
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.walkShareBox(WalkShareWidget.STATS.rawValue)),
            WAIT_TIMEOUT_MILLIS
        )
    }

    /** The pictures strip is there before the photos are: the launch adds them one by one, after the hike. */
    private fun clickFirstSeededPhoto() {
        val photo = OpenHikesTestTags.walkSharePhoto(0)
        composeRule.waitUntilExactlyOneExists(hasTestTag(photo), WAIT_TIMEOUT_MILLIS)
        composeRule.onNodeWithTag(photo).performClick()
    }

    private fun hasTestTagPrefix(prefix: String) = SemanticsMatcher("testTag starts with $prefix") {
        val tag = it.config.getOrNull(SemanticsProperties.TestTag)
        tag != null && tag.startsWith(prefix)
    }

    private fun buildWalkShareIntent(seedPhotos: Boolean = true): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_IMPORT_GPX, TestFixtures.THUMSEE_LOOP_FAST_NAME)
            putExtra(LaunchConfigReader.EXTRA_SEED_WALKS, "HalfLoop")
            if (seedPhotos) putExtra(LaunchConfigReader.EXTRA_SEED_PHOTO_COUNT, "2")
        }
    }

    private companion object {
        const val WAIT_TIMEOUT_MILLIS = JOURNEY_WAIT_MILLIS
    }
}
