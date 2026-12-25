package app.openhikes

import android.content.Context
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isNotSelected
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.openhikes.core.data.CommunityScenarios
import app.openhikes.core.map.MapCameraState
import app.openhikes.core.map.TrailMapRenderer
import app.openhikes.core.model.GeoCoordinate
import app.openhikes.core.testing.android.FakeTrailMapRenderer
import app.openhikes.core.ui.testing.OpenHikesTestTags
import app.openhikes.core.ui.testing.TrailPhotoTestTags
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
import org.robolectric.annotation.Config

/**
 * Photos in Trail Maker: Wikimedia Commons photos of the searched area put on the map only when the
 * hiker taps *Search This Area*, one pin per spot; a pin's card with the picture, its credit and
 * *Add Stop*, paging through the photos taken at one spot; and the *Photos* chip and leaving the
 * maker taking them off the map.
 */
@OptIn(ExperimentalTestApi::class)
@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
@Config(application = JourneyApplication_Application::class, qualifiers = "w411dp-h891dp-port")
class TrailMakerPhotosJourneyTest {
    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeRule = createEmptyComposeRule()

    @Inject
    lateinit var trailMapRenderer: TrailMapRenderer

    private val trailhead = GeoCoordinate(47.71842, 12.831774)
    private val northShore = GeoCoordinate(47.726675, 12.828372)

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun searchThisAreaPutsCommonsPhotosOnTheMapAndOneBecomesAStop() {
        ActivityScenario.launch<MainActivity>(baseIntent()).use { _ ->
            val renderer = trailMapRenderer as FakeTrailMapRenderer
            openTrailMaker()
            addStopViaMapDrop(renderer, trailhead)
            addStopViaMapDrop(renderer, northShore)
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.trailDraftPoint(2)))

            // Nothing is asked before the tap.
            assertThat(renderer.lastTrailDraftOverlay.value?.photoPins.orEmpty()).isEmpty()
            composeRule.onNodeWithTag(TrailPhotoTestTags.TRAIL_MAKER_PHOTOS_CHIP).performScrollTo().assertIsSelected()
            composeRule.runOnIdle {
                renderer.simulateCameraMove(MapCameraState(center = GeoCoordinate(47.7215, 12.8300), zoom = 14.0))
            }
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_SEARCH_AREA_BUTTON))
            composeRule.onNodeWithTag(
                OpenHikesTestTags.MAP_SEARCH_AREA_BUTTON
            ).performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntilMainLooperShows {
                renderer.lastTrailDraftOverlay.value?.photoPins?.size == 2
            }
            val pins = requireNotNull(renderer.lastTrailDraftOverlay.value?.photoPins)
            assertThat(pins.map { it.count }).containsExactly(1, 3)
            val group = pins.single { it.count == 3 }
            // Every pin has a row TalkBack can reach.
            composeRule.scrollTrailMakerToFoundRow(TrailPhotoTestTags.trailMakerFoundPhoto(group.groupId))

            // The pin's card: the picture with its credit, paging through the photos taken there.
            composeRule.runOnIdle { renderer.simulateTrailDraftPhotoPinTap(group.groupId) }
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP))
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_TITLE).assertTextEquals("Photo")
            composeRule.onNodeWithTag(TrailPhotoTestTags.TRAIL_PLACE_PHOTO_CREDIT, useUnmergedTree = true)
                .assertIsDisplayed()
            composeRule.waitUntilExactlyOneExists(hasTestTag(TrailPhotoTestTags.TRAIL_PLACE_PHOTO))
            composeRule.onNodeWithTag(TrailPhotoTestTags.TRAIL_PLACE_PHOTO)
                .assertContentDescriptionEquals("Photo")
            composeRule.onNodeWithTag(TrailPhotoTestTags.TRAIL_PLACE_PHOTO_NEXT).performClick()
            composeRule.waitUntilExactlyOneExists(hasText("Photo 2 of 3"))

            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP).performScrollTo().performClick()
            composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_SHEET))
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.trailDraftPoint(3)))
            // The photos stay on the map beside the new stop.
            assertThat(renderer.lastTrailDraftOverlay.value?.photoPins).hasSize(2)

            // The chip takes them off the map.
            composeRule.onNodeWithTag(TrailPhotoTestTags.TRAIL_MAKER_PHOTOS_CHIP).performScrollTo().performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(TrailPhotoTestTags.TRAIL_MAKER_PHOTOS_CHIP) and isNotSelected()
            )
            composeRule.waitUntilMainLooperShows {
                renderer.lastTrailDraftOverlay.value?.photoPins.isNullOrEmpty()
            }
            // The chip reflects a tap immediately. Only the saved preference changes what the
            // next search asks for. With photos as the only source, the button tells us when.
            val searchArea = hasTestTag(OpenHikesTestTags.MAP_SEARCH_AREA_BUTTON)
            composeRule.waitUntilDoesNotExist(searchArea, JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(TrailPhotoTestTags.TRAIL_MAKER_PHOTOS_CHIP).performClick()
            composeRule.waitUntilExactlyOneExists(
                hasTestTag(TrailPhotoTestTags.TRAIL_MAKER_PHOTOS_CHIP) and isSelected()
            )
            composeRule.waitUntilExactlyOneExists(searchArea, JOURNEY_WAIT_MILLIS)
            composeRule.onNodeWithTag(
                OpenHikesTestTags.MAP_SEARCH_AREA_BUTTON
            ).performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitUntilMainLooperShows { renderer.lastTrailDraftOverlay.value?.photoPins?.size == 2 }

            // Leaving the maker takes them off the map.
            composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_MAKER_BACK).performClick()
            composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON))
            composeRule.waitUntilMainLooperShows {
                renderer.lastTrailDraftOverlay.value?.photoPins.isNullOrEmpty()
            }
        }
    }

    private fun openTrailMaker() {
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
        composeRule.onNodeWithTag(OpenHikesTestTags.MAP_TRAIL_MAKER_BUTTON).performClick()
        composeRule.waitUntilExactlyOneExists(
            hasTestTag(OpenHikesTestTags.TRAIL_MAKER_SCREEN),
            timeoutMillis = JOURNEY_WAIT_MILLIS
        )
    }

    private fun addStopViaMapDrop(renderer: FakeTrailMapRenderer, coordinate: GeoCoordinate) {
        composeRule.runOnIdle { renderer.simulateTrailDraftLongPress(coordinate) }
        composeRule.waitUntilExactlyOneExists(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP), JOURNEY_WAIT_MILLIS)
        composeRule.onNodeWithTag(OpenHikesTestTags.TRAIL_PLACE_ADD_STOP).performClick()
        composeRule.waitUntilDoesNotExist(hasTestTag(OpenHikesTestTags.TRAIL_PLACE_SHEET), JOURNEY_WAIT_MILLIS)
    }

    private fun baseIntent(): Intent {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Intent(context, MainActivity::class.java).apply {
            putExtra(LaunchConfigReader.EXTRA_UI_TESTING, "true")
            putExtra(LaunchConfigReader.EXTRA_EXPANDED_SHEET, "true")
            putExtra(LaunchConfigReader.EXTRA_IN_MEMORY_DB, "true")
            putExtra(LaunchConfigReader.EXTRA_ISOLATED_DATASTORE, "true")
            putExtra(LaunchConfigReader.EXTRA_OFFLINE, "true")
            putExtra(LaunchConfigReader.EXTRA_COMMUNITY, CommunityScenarios.COMMONS)
        }
    }
}
